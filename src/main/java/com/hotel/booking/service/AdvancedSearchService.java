package com.hotel.booking.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.hotel.booking.common.DynamoUtils.s;
import static com.hotel.booking.common.DynamoUtils.str;

/**
 * Tìm kiếm khách sạn theo thành phố, số sao tối thiểu, giá tối đa, loại phòng.
 * 1) Đọc cache Redis (cache:hotels:search:...); có thì trả ngay.
 * 2) Có thành phố: Query GSI1 (CITY#...). Không có: Scan có phân trang các item HOTEL#/META.
 * 3) Phòng của từng khách sạn: Query PK = HOTEL#{id} AND begins_with(SK, ROOM#).
 * 4) Ghi kết quả vào cache với TTL 5 phút; cache bị xóa khi admin sửa khách sạn/phòng.
 */
@Service
public class AdvancedSearchService {
    private static final Logger log = LoggerFactory.getLogger(AdvancedSearchService.class);
    private final DynamoDbClient dynamoDbClient;
    private final RedisService redisService;
    private final ObjectMapper mapper = new ObjectMapper();

    public AdvancedSearchService(DynamoDbClient dynamoDbClient, RedisService redisService) {
        this.dynamoDbClient = dynamoDbClient;
        this.redisService = redisService;
    }

    public List<Map<String, Object>> searchHotels(String city, Integer minStars, Long maxPrice, String roomType) {
        String cacheKey = cacheKey(city, minStars, maxPrice, roomType);
        try {
            String cached = redisService.getCachedHotels(cacheKey);
            if (cached != null) {
                return mapper.readValue(cached, new TypeReference<List<Map<String, Object>>>() { });
            }
        } catch (Exception e) {
            log.debug("Bỏ qua cache Redis: {}", e.getMessage());
        }

        List<Map<String, Object>> result = searchInDynamo(city, minStars, maxPrice, roomType);

        try {
            redisService.cacheHotels(cacheKey, mapper.writeValueAsString(result));
        } catch (Exception e) {
            log.debug("Không ghi được cache Redis: {}", e.getMessage());
        }
        return result;
    }

    static String cacheKey(String city, Integer minStars, Long maxPrice, String roomType) {
        return "search:city=" + norm(city) + "|minStars=" + (minStars == null ? "" : minStars)
                + "|maxPrice=" + (maxPrice == null ? "" : maxPrice) + "|roomType=" + norm(roomType);
    }

    private static String norm(String v) {
        return v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
    }

    List<Map<String, Object>> searchInDynamo(String city, Integer minStars, Long maxPrice, String roomType) {
        List<Map<String, AttributeValue>> hotels;
        boolean hasCity = city != null && !city.isBlank();
        if (hasCity) {
            hotels = DynamoUtils.queryAll(dynamoDbClient, QueryRequest.builder()
                    .tableName(Tables.TABLE)
                    .indexName(Tables.GSI1)
                    .keyConditionExpression("GSI1PK = :c")
                    .expressionAttributeValues(Map.of(":c", s(Tables.cityGsi(city))))
                    .build());
            if (hotels.isEmpty()) {
                // người dùng gõ khác hoa/thường so với dữ liệu: so khớp không phân biệt hoa thường
                hotels = scanHotels().stream()
                        .filter(h -> str(h, "city") != null && str(h, "city").trim().equalsIgnoreCase(city.trim()))
                        .toList();
            }
        } else {
            hotels = scanHotels();
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, AttributeValue> item : hotels) {
            Long starsL = DynamoUtils.num(item, "stars");
            Integer stars = starsL == null ? null : starsL.intValue();
            if (minStars != null && (stars == null || stars < minStars)) continue;

            String pk = str(item, "PK");
            String hotelId = pk.substring("HOTEL#".length());
            boolean needRoomFilter = maxPrice != null || (roomType != null && !roomType.isBlank());
            Long minPrice = null;
            boolean matched = !needRoomFilter;
            for (Map<String, AttributeValue> room : rooms(hotelId)) {
                if ("maintenance".equals(str(room, "status"))) continue;
                Long price = DynamoUtils.num(room, "price");
                if (price != null && (minPrice == null || price < minPrice)) minPrice = price;
                if (roomType != null && !roomType.isBlank() && !roomType.equalsIgnoreCase(str(room, "type"))) continue;
                if (maxPrice != null && (price == null || price > maxPrice)) continue;
                matched = true;
            }
            if (!matched) continue;

            Map<String, Object> hotel = new HashMap<>();
            hotel.put("hotelId", hotelId);
            hotel.put("name", str(item, "name"));
            hotel.put("city", str(item, "city"));
            hotel.put("address", str(item, "address"));
            hotel.put("stars", stars);
            hotel.put("imageUrl", str(item, "imageUrl"));
            hotel.put("minPrice", minPrice);
            result.add(hotel);
        }
        result.sort(Comparator.comparing(h -> String.valueOf(h.get("hotelId"))));
        return result;
    }

    private List<Map<String, AttributeValue>> scanHotels() {
        return DynamoUtils.scanAll(dynamoDbClient, ScanRequest.builder()
                .tableName(Tables.TABLE)
                .filterExpression("begins_with(PK, :h) AND SK = :m")
                .expressionAttributeValues(Map.of(":h", s("HOTEL#"), ":m", s("META")))
                .build());
    }

    private List<Map<String, AttributeValue>> rooms(String hotelId) {
        return DynamoUtils.queryAll(dynamoDbClient, QueryRequest.builder()
                .tableName(Tables.TABLE)
                .keyConditionExpression("PK = :pk AND begins_with(SK, :r)")
                .expressionAttributeValues(Map.of(":pk", s(Tables.hotelPk(hotelId)), ":r", s("ROOM#")))
                .build());
    }
}
