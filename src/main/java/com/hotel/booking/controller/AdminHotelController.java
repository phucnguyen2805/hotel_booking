package com.hotel.booking.controller;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import com.hotel.booking.security.AuthUser;
import com.hotel.booking.service.AuditService;
import com.hotel.booking.service.RedisService;
import org.springframework.web.bind.annotation.*;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.hotel.booking.common.DynamoUtils.n;
import static com.hotel.booking.common.DynamoUtils.s;

@RestController
@RequestMapping("/admin/hotels")
public class AdminHotelController {
    static final Pattern ID = Pattern.compile("^[A-Za-z0-9_-]{1,20}$");

    private final DynamoDbClient dynamoDbClient;
    private final AuditService auditService;
    private final RedisService redisService;

    public AdminHotelController(DynamoDbClient dynamoDbClient, AuditService auditService, RedisService redisService) {
        this.dynamoDbClient = dynamoDbClient;
        this.auditService = auditService;
        this.redisService = redisService;
    }

    // 1. THÊM KHÁCH SẠN: PutItem có điều kiện attribute_not_exists để không ghi đè khách sạn đã có
    @PostMapping
    public Map<String, String> createHotel(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                           @RequestBody HotelRequest request) {
        validate(request, true);
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("PK", s(Tables.hotelPk(request.hotelId())));
        item.put("SK", s("META"));
        item.put("entityType", s("HOTEL"));
        item.put("hotelId", s(request.hotelId()));
        item.put("name", s(request.name().trim()));
        item.put("city", s(request.city().trim()));
        item.put("address", s(request.address() == null ? "" : request.address().trim()));
        item.put("imageUrl", s(request.imageUrl() == null ? "" : request.imageUrl().trim()));
        item.put("stars", n(request.stars()));
        item.put("GSI1PK", s(Tables.cityGsi(request.city())));
        item.put("GSI1SK", s(Tables.hotelPk(request.hotelId())));
        try {
            dynamoDbClient.putItem(PutItemRequest.builder().tableName(Tables.TABLE).item(item)
                    .conditionExpression("attribute_not_exists(PK)").build());
        } catch (ConditionalCheckFailedException e) {
            throw ApiException.conflict("Mã khách sạn " + request.hotelId() + " đã tồn tại");
        }
        afterChange(auth, "HOTEL_CREATE", request.hotelId());
        return Map.of("message", "Thêm khách sạn thành công", "hotelId", request.hotelId());
    }

    // 2. SỬA KHÁCH SẠN: cập nhật cả GSI1PK khi đổi thành phố để truy vấn theo thành phố luôn đúng
    @PutMapping("/{hotelId}")
    public Map<String, String> updateHotel(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                           @PathVariable String hotelId,
                                           @RequestBody HotelRequest request) {
        validate(request, false);
        try {
            dynamoDbClient.updateItem(UpdateItemRequest.builder()
                    .tableName(Tables.TABLE)
                    .key(DynamoUtils.key(Tables.hotelPk(hotelId), "META"))
                    .updateExpression("SET #name = :name, city = :city, imageUrl = :imageUrl, address = :address, "
                            + "stars = :stars, GSI1PK = :gsi1pk, GSI1SK = :gsi1sk, hotelId = :id")
                    .conditionExpression("attribute_exists(PK)")
                    .expressionAttributeNames(Map.of("#name", "name"))
                    .expressionAttributeValues(Map.of(
                            ":name", s(request.name().trim()),
                            ":city", s(request.city().trim()),
                            ":imageUrl", s(request.imageUrl() == null ? "" : request.imageUrl().trim()),
                            ":address", s(request.address() == null ? "" : request.address().trim()),
                            ":stars", n(request.stars()),
                            ":gsi1pk", s(Tables.cityGsi(request.city())),
                            ":gsi1sk", s(Tables.hotelPk(hotelId)),
                            ":id", s(hotelId)))
                    .build());
        } catch (ConditionalCheckFailedException e) {
            throw ApiException.notFound("Không tìm thấy khách sạn " + hotelId);
        }
        afterChange(auth, "HOTEL_UPDATE", hotelId);
        return Map.of("message", "Cập nhật khách sạn thành công", "hotelId", hotelId);
    }

    // 3. XÓA KHÁCH SẠN: chặn nếu còn booking confirmed chưa kết thúc; xóa META và toàn bộ phòng
    @DeleteMapping("/{hotelId}")
    public Map<String, Object> deleteHotel(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                           @PathVariable String hotelId) {
        String today = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).toString();
        // Truy vấn GSI1 nạp chồng: GSI1PK = HOTEL#{id} chứa các booking của khách sạn
        List<Map<String, AttributeValue>> active = DynamoUtils.queryAll(dynamoDbClient, QueryRequest.builder()
                .tableName(Tables.TABLE)
                .indexName(Tables.GSI1)
                .keyConditionExpression("GSI1PK = :h AND begins_with(GSI1SK, :c)")
                .filterExpression("#st = :confirmed AND checkOut > :today")
                .expressionAttributeNames(Map.of("#st", "status"))
                .expressionAttributeValues(Map.of(":h", s(Tables.hotelPk(hotelId)), ":c", s("CHECKIN#"),
                        ":confirmed", s("confirmed"), ":today", s(today)))
                .build());
        if (!active.isEmpty()) {
            throw ApiException.conflict("Khách sạn còn " + active.size() + " booking chưa kết thúc, hãy xử lý trước khi xóa");
        }
        List<Map<String, AttributeValue>> items = DynamoUtils.queryAll(dynamoDbClient, QueryRequest.builder()
                .tableName(Tables.TABLE)
                .keyConditionExpression("PK = :pk")
                .expressionAttributeValues(Map.of(":pk", s(Tables.hotelPk(hotelId))))
                .build());
        if (items.isEmpty()) {
            throw ApiException.notFound("Không tìm thấy khách sạn " + hotelId);
        }
        for (Map<String, AttributeValue> it : items) {
            dynamoDbClient.deleteItem(DeleteItemRequest.builder().tableName(Tables.TABLE)
                    .key(Map.of("PK", it.get("PK"), "SK", it.get("SK"))).build());
        }
        afterChange(auth, "HOTEL_DELETE", hotelId + " (" + items.size() + " item)");
        return Map.of("message", "Xóa khách sạn thành công", "hotelId", hotelId, "deletedItems", items.size());
    }

    private void afterChange(AuthUser auth, String action, String detail) {
        auditService.log(auth.userId(), action, detail);
        try {
            redisService.clearHotelCache();
        } catch (Exception ignored) {
        }
    }

    private static void validate(HotelRequest r, boolean requireId) {
        if (r == null) throw ApiException.badRequest("Thiếu dữ liệu khách sạn");
        if (requireId && (r.hotelId() == null || !ID.matcher(r.hotelId()).matches())) {
            throw ApiException.badRequest("Mã khách sạn chỉ gồm chữ, số, '-', '_' (tối đa 20 ký tự)");
        }
        if (r.name() == null || r.name().isBlank()) throw ApiException.badRequest("Tên khách sạn không được trống");
        if (r.city() == null || r.city().isBlank()) throw ApiException.badRequest("Thành phố không được trống");
        if (r.stars() < 1 || r.stars() > 5) throw ApiException.badRequest("Số sao phải từ 1 đến 5");
    }

    public record HotelRequest(String hotelId, String name, String city, String imageUrl, String address, int stars) {
    }
}
