package com.hotel.booking.controller;

import com.hotel.booking.config.Tables;
import com.hotel.booking.security.AuthUser;
import com.hotel.booking.service.AuditService;
import com.hotel.booking.service.RedisService;
import org.springframework.web.bind.annotation.*;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

import java.util.HashMap;
import java.util.Map;

import static com.hotel.booking.common.DynamoUtils.n;
import static com.hotel.booking.common.DynamoUtils.s;

/**
 * Tạo dữ liệu mẫu tối thiểu (chỉ ADMIN). Không ghi đè item đã có:
 * mỗi PutItem dùng điều kiện attribute_not_exists(PK).
 * Khách sạn được ghi đủ GSI1PK/GSI1SK để tìm được theo thành phố.
 */
@RestController
@RequestMapping("/admin/seed")
public class SeedController {
    private final DynamoDbClient dynamoDbClient;
    private final AuditService auditService;
    private final RedisService redisService;

    public SeedController(DynamoDbClient dynamoDbClient, AuditService auditService, RedisService redisService) {
        this.dynamoDbClient = dynamoDbClient;
        this.auditService = auditService;
        this.redisService = redisService;
    }

    @PostMapping
    public Map<String, Object> seed(@RequestAttribute(AuthUser.ATTR) AuthUser auth) {
        int created = 0, skipped = 0;
        boolean[] r = {
                putHotel("H01", "Khách sạn Biển Xanh", "Đà Nẵng", "12 Trần Phú", 4, "https://picsum.photos/seed/H01/800/500"),
                putHotel("H02", "Grand Saigon", "Hồ Chí Minh", "01 Nguyễn Huệ", 5, "https://picsum.photos/seed/H02/800/500"),
                putRoom("H01", "R101", "Standard", 2, 800000),
                putRoom("H01", "R102", "Superior", 4, 1200000),
                putRoom("H02", "R201", "Deluxe", 3, 1500000)};
        for (boolean ok : r) {
            if (ok) created++;
            else skipped++;
        }
        auditService.log(auth.userId(), "SEED", "Seed dữ liệu mẫu: tạo " + created + ", bỏ qua " + skipped);
        try {
            redisService.clearHotelCache();
        } catch (Exception ignored) {
        }
        return Map.of("message", "Seed dữ liệu mẫu thành công", "created", created, "skippedExisting", skipped);
    }

    private boolean putHotel(String id, String name, String city, String address, int stars, String imageUrl) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("PK", s(Tables.hotelPk(id)));
        item.put("SK", s("META"));
        item.put("entityType", s("HOTEL"));
        item.put("hotelId", s(id));
        item.put("name", s(name));
        item.put("city", s(city));
        item.put("address", s(address));
        item.put("stars", n(stars));
        item.put("imageUrl", s(imageUrl));
        item.put("GSI1PK", s(Tables.cityGsi(city)));
        item.put("GSI1SK", s(Tables.hotelPk(id)));
        return putIfAbsent(item);
    }

    private boolean putRoom(String hotelId, String roomId, String type, int maxGuest, long price) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("PK", s(Tables.hotelPk(hotelId)));
        item.put("SK", s(Tables.roomSk(roomId)));
        item.put("entityType", s("ROOM"));
        item.put("roomId", s(roomId));
        item.put("hotelId", s(hotelId));
        item.put("type", s(type));
        item.put("maxGuest", n(maxGuest));
        item.put("price", n(price));
        item.put("status", s("available"));
        item.put("imageUrl", s("https://picsum.photos/seed/" + roomId + "/600/400"));
        return putIfAbsent(item);
    }

    private boolean putIfAbsent(Map<String, AttributeValue> item) {
        try {
            dynamoDbClient.putItem(PutItemRequest.builder().tableName(Tables.TABLE).item(item)
                    .conditionExpression("attribute_not_exists(PK)").build());
            return true;
        } catch (ConditionalCheckFailedException e) {
            return false;
        }
    }
}
