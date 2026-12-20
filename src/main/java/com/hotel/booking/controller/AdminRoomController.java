package com.hotel.booking.controller;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import com.hotel.booking.security.AuthUser;
import com.hotel.booking.service.AuditService;
import com.hotel.booking.service.BookingService;
import com.hotel.booking.service.RedisService;
import org.springframework.web.bind.annotation.*;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static com.hotel.booking.common.DynamoUtils.n;
import static com.hotel.booking.common.DynamoUtils.s;

@RestController
@RequestMapping("/admin/hotels/{hotelId}/rooms")
public class AdminRoomController {
    private static final Set<String> ROOM_STATUSES = Set.of("available", "maintenance");

    private final DynamoDbClient dynamoDbClient;
    private final BookingService bookingService;
    private final AuditService auditService;
    private final RedisService redisService;

    public AdminRoomController(DynamoDbClient dynamoDbClient, BookingService bookingService,
                               AuditService auditService, RedisService redisService) {
        this.dynamoDbClient = dynamoDbClient;
        this.bookingService = bookingService;
        this.auditService = auditService;
        this.redisService = redisService;
    }

    @PostMapping
    public Map<String, String> createRoom(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                          @PathVariable String hotelId,
                                          @RequestBody RoomRequest request) {
        validate(request, true);
        boolean hotelExists = dynamoDbClient.getItem(GetItemRequest.builder().tableName(Tables.TABLE)
                .key(DynamoUtils.key(Tables.hotelPk(hotelId), "META")).build()).hasItem();
        if (!hotelExists) throw ApiException.notFound("Không tìm thấy khách sạn " + hotelId);

        Map<String, AttributeValue> item = new HashMap<>();
        item.put("PK", s(Tables.hotelPk(hotelId)));
        item.put("SK", s(Tables.roomSk(request.roomId())));
        item.put("entityType", s("ROOM"));
        item.put("hotelId", s(hotelId));
        item.put("roomId", s(request.roomId()));
        item.put("type", s(request.type().trim()));
        item.put("price", n(request.price()));
        item.put("maxGuest", n(request.maxGuest()));
        item.put("status", s(request.status() == null ? "available" : request.status()));
        item.put("imageUrl", s(request.imageUrl() == null ? "" : request.imageUrl()));
        try {
            dynamoDbClient.putItem(PutItemRequest.builder().tableName(Tables.TABLE).item(item)
                    .conditionExpression("attribute_not_exists(PK)").build());
        } catch (ConditionalCheckFailedException e) {
            throw ApiException.conflict("Phòng " + request.roomId() + " đã tồn tại trong khách sạn " + hotelId);
        }
        afterChange(auth, "ROOM_CREATE", hotelId + "/" + request.roomId());
        return Map.of("message", "Thêm phòng thành công", "roomId", request.roomId(), "hotelId", hotelId);
    }

    @PutMapping("/{roomId}")
    public Map<String, String> updateRoom(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                          @PathVariable String hotelId,
                                          @PathVariable String roomId,
                                          @RequestBody RoomRequest request) {
        validate(request, false);
        Map<String, AttributeValue> values = new HashMap<>(Map.of(
                ":type", s(request.type().trim()),
                ":price", n(request.price()),
                ":maxGuest", n(request.maxGuest()),
                ":imageUrl", s(request.imageUrl() == null ? "" : request.imageUrl())));
        String expr = "SET #type = :type, price = :price, maxGuest = :maxGuest, imageUrl = :imageUrl";
        Map<String, String> names = new HashMap<>(Map.of("#type", "type"));
        if (request.status() != null) {
            expr += ", #st = :st";
            names.put("#st", "status");
            values.put(":st", s(request.status()));
        }
        try {
            dynamoDbClient.updateItem(UpdateItemRequest.builder()
                    .tableName(Tables.TABLE)
                    .key(DynamoUtils.key(Tables.hotelPk(hotelId), Tables.roomSk(roomId)))
                    .updateExpression(expr)
                    .conditionExpression("attribute_exists(PK)")
                    .expressionAttributeNames(names)
                    .expressionAttributeValues(values)
                    .build());
        } catch (ConditionalCheckFailedException e) {
            throw ApiException.notFound("Không tìm thấy phòng " + roomId);
        }
        afterChange(auth, "ROOM_UPDATE", hotelId + "/" + roomId);
        return Map.of("message", "Cập nhật phòng thành công", "roomId", roomId, "hotelId", hotelId);
    }

    @DeleteMapping("/{roomId}")
    public Map<String, String> deleteRoom(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                          @PathVariable String hotelId,
                                          @PathVariable String roomId) {
        if (bookingService.hasUpcomingLocks(hotelId, roomId)) {
            throw ApiException.conflict("Phòng còn booking từ hôm nay trở đi, không thể xóa");
        }
        try {
            dynamoDbClient.deleteItem(DeleteItemRequest.builder()
                    .tableName(Tables.TABLE)
                    .key(DynamoUtils.key(Tables.hotelPk(hotelId), Tables.roomSk(roomId)))
                    .conditionExpression("attribute_exists(PK)")
                    .build());
        } catch (ConditionalCheckFailedException e) {
            throw ApiException.notFound("Không tìm thấy phòng " + roomId);
        }
        afterChange(auth, "ROOM_DELETE", hotelId + "/" + roomId);
        return Map.of("message", "Xóa phòng thành công", "roomId", roomId, "hotelId", hotelId);
    }

    private void afterChange(AuthUser auth, String action, String detail) {
        auditService.log(auth.userId(), action, detail);
        try {
            redisService.clearHotelCache();
        } catch (Exception ignored) {
        }
    }

    private static void validate(RoomRequest r, boolean requireId) {
        if (r == null) throw ApiException.badRequest("Thiếu dữ liệu phòng");
        if (requireId && (r.roomId() == null || !AdminHotelController.ID.matcher(r.roomId()).matches())) {
            throw ApiException.badRequest("Mã phòng chỉ gồm chữ, số, '-', '_' (tối đa 20 ký tự)");
        }
        if (r.type() == null || r.type().isBlank()) throw ApiException.badRequest("Loại phòng không được trống");
        if (r.price() <= 0) throw ApiException.badRequest("Giá phòng phải lớn hơn 0");
        if (r.maxGuest() < 1 || r.maxGuest() > 20) throw ApiException.badRequest("Số khách tối đa từ 1 đến 20");
        if (r.status() != null && !ROOM_STATUSES.contains(r.status())) {
            throw ApiException.badRequest("Trạng thái phòng chỉ nhận available hoặc maintenance");
        }
    }

    public record RoomRequest(String roomId, String type, long price, int maxGuest, String imageUrl, String status) {
    }
}
