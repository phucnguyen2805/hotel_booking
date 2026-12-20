package com.hotel.booking.controller;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import com.hotel.booking.service.BookingService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static com.hotel.booking.common.DynamoUtils.s;

@RestController
public class HotelController {
    private final DynamoDbClient dynamoDbClient;
    private final BookingService bookingService;

    public HotelController(DynamoDbClient dynamoDbClient, BookingService bookingService) {
        this.dynamoDbClient = dynamoDbClient;
        this.bookingService = bookingService;
    }

    /** GetItem theo khóa chính PK=HOTEL#{id}, SK=META. */
    @GetMapping("/hotels/{hotelId}")
    public Map<String, String> getHotel(@PathVariable String hotelId) {
        GetItemResponse response = dynamoDbClient.getItem(GetItemRequest.builder()
                .tableName(Tables.TABLE)
                .key(DynamoUtils.key(Tables.hotelPk(hotelId), "META"))
                .build());
        if (!response.hasItem()) {
            throw ApiException.notFound("Không tìm thấy khách sạn " + hotelId);
        }
        Map<String, String> hotel = DynamoUtils.toStringMap(response.item());
        hotel.put("hotelId", hotelId);
        return hotel;
    }

    /** Query PK=HOTEL#{id} AND begins_with(SK, ROOM#): mọi phòng của khách sạn trong một partition. */
    @GetMapping("/hotels/{hotelId}/rooms")
    public List<Map<String, String>> getRooms(@PathVariable String hotelId) {
        List<Map<String, String>> rooms = new ArrayList<>();
        for (Map<String, AttributeValue> item : queryRooms(hotelId)) {
            rooms.add(toRoom(hotelId, item));
        }
        rooms.sort(Comparator.comparing(r -> r.getOrDefault("roomId", "")));
        return rooms;
    }

    /**
     * Có city: Query GSI1 với GSI1PK = CITY#{city}.
     * Không có city: Scan có phân trang, lọc HOTEL#.../META (dùng cho trang quản trị).
     */
    @GetMapping("/hotels")
    public List<Map<String, String>> getHotels(@RequestParam(required = false) String city) {
        List<Map<String, AttributeValue>> items;
        if (city != null && !city.trim().isEmpty()) {
            items = DynamoUtils.queryAll(dynamoDbClient, QueryRequest.builder()
                    .tableName(Tables.TABLE)
                    .indexName(Tables.GSI1)
                    .keyConditionExpression("GSI1PK = :city")
                    .expressionAttributeValues(Map.of(":city", s(Tables.cityGsi(city))))
                    .build());
        } else {
            items = DynamoUtils.scanAll(dynamoDbClient, ScanRequest.builder()
                    .tableName(Tables.TABLE)
                    .filterExpression("begins_with(PK, :hotelPrefix) AND SK = :meta")
                    .expressionAttributeValues(Map.of(":hotelPrefix", s("HOTEL#"), ":meta", s("META")))
                    .build());
        }
        List<Map<String, String>> hotels = new ArrayList<>();
        for (Map<String, AttributeValue> item : items) {
            Map<String, String> hotel = DynamoUtils.toStringMap(item);
            String pk = hotel.get("PK");
            if (pk != null && pk.startsWith("HOTEL#")) hotel.put("hotelId", pk.substring(6));
            hotels.add(hotel);
        }
        hotels.sort(Comparator.comparing(h -> h.getOrDefault("hotelId", "")));
        return hotels;
    }

    /**
     * Phòng trống trong [checkIn, checkOut): phòng không bảo trì và không có khóa đêm nào trong khoảng.
     * Mỗi phòng chỉ cần một Query trên partition ROOMLOCK#{hotel}#{room} với SK BETWEEN.
     */
    @GetMapping("/hotels/{hotelId}/rooms/available")
    public List<Map<String, String>> getAvailableRooms(@PathVariable String hotelId,
                                                       @RequestParam String checkIn,
                                                       @RequestParam String checkOut) {
        LocalDate in;
        LocalDate out;
        try {
            in = LocalDate.parse(checkIn);
            out = LocalDate.parse(checkOut);
        } catch (Exception e) {
            throw ApiException.badRequest("Ngày không hợp lệ, định dạng yyyy-MM-dd");
        }
        if (!in.isBefore(out)) {
            throw ApiException.badRequest("Ngày nhận phòng phải trước ngày trả phòng");
        }
        List<Map<String, String>> available = new ArrayList<>();
        for (Map<String, AttributeValue> item : queryRooms(hotelId)) {
            Map<String, String> room = toRoom(hotelId, item);
            if ("maintenance".equals(room.get("status"))) continue;
            if (bookingService.isRoomFree(hotelId, room.get("roomId"), in, out)) {
                available.add(room);
            }
        }
        available.sort(Comparator.comparing(r -> r.getOrDefault("roomId", "")));
        return available;
    }

    private List<Map<String, AttributeValue>> queryRooms(String hotelId) {
        return DynamoUtils.queryAll(dynamoDbClient, QueryRequest.builder()
                .tableName(Tables.TABLE)
                .keyConditionExpression("PK = :pk AND begins_with(SK, :sk)")
                .expressionAttributeValues(Map.of(":pk", s(Tables.hotelPk(hotelId)), ":sk", s("ROOM#")))
                .build());
    }

    private static Map<String, String> toRoom(String hotelId, Map<String, AttributeValue> item) {
        Map<String, String> room = DynamoUtils.toStringMap(item);
        room.put("hotelId", hotelId);
        String sk = room.get("SK");
        if (sk != null && sk.startsWith("ROOM#")) room.put("roomId", sk.substring(5));
        // trạng thái "booked" của dữ liệu cũ không còn ý nghĩa: tình trạng theo ngày do khóa đêm quyết định
        if (!"maintenance".equals(room.get("status"))) room.put("status", "available");
        return room;
    }
}
