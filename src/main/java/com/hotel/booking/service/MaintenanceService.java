package com.hotel.booking.service;

import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import com.hotel.booking.security.PasswordService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.hotel.booking.common.DynamoUtils.s;
import static com.hotel.booking.common.DynamoUtils.str;

/**
 * Chuyển đổi dữ liệu theo mô hình cũ (mật khẩu dạng rõ, cờ booked, thiếu item EMAIL#/GSI1) sang mô hình hiện tại.
 * Idempotent: chạy lại nhiều lần không tạo dữ liệu trùng, không xóa dữ liệu nghiệp vụ.
 */
@Service
public class MaintenanceService {
    private final DynamoDbClient dynamo;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(10);

    public MaintenanceService(DynamoDbClient dynamo) {
        this.dynamo = dynamo;
    }

    public Map<String, Object> migrateLegacyData() {
        int hashed = 0, emailItems = 0, hotelsGsi = 0, roomsReset = 0, bookingsGsi = 0, locks = 0;
        List<String> duplicateEmails = new ArrayList<>();
        List<String> lockConflicts = new ArrayList<>();

        List<Map<String, AttributeValue>> all = DynamoUtils.scanAll(dynamo, ScanRequest.builder().tableName(Tables.TABLE).build());
        for (Map<String, AttributeValue> item : all) {
            String pk = str(item, "PK");
            String sk = str(item, "SK");
            if (pk == null || sk == null) continue;

            if (pk.startsWith("USER#") && "META".equals(sk)) {
                String userId = pk.substring(5);
                String legacy = str(item, "password");
                if (legacy != null && str(item, "passwordHash") == null) {
                    String hash = PasswordService.isBcryptHash(legacy) ? legacy : encoder.encode(legacy);
                    update(pk, sk, "SET passwordHash = :h REMOVE password", Map.of(":h", s(hash)));
                    hashed++;
                } else if (legacy != null) {
                    update(pk, sk, "REMOVE password", Map.of());
                }
                String email = str(item, "email");
                if (email != null && !email.isBlank()) {
                    String norm = email.trim().toLowerCase();
                    try {
                        dynamo.putItem(PutItemRequest.builder().tableName(Tables.TABLE)
                                .item(Map.of("PK", s(Tables.emailPk(norm)), "SK", s("META"),
                                        "entityType", s("EMAIL"), "userId", s(userId)))
                                .conditionExpression("attribute_not_exists(PK) OR userId = :u")
                                .expressionAttributeValues(Map.of(":u", s(userId)))
                                .build());
                        emailItems++;
                    } catch (ConditionalCheckFailedException e) {
                        duplicateEmails.add(norm + " (" + userId + ")");
                    }
                }
            } else if (pk.startsWith("HOTEL#") && "META".equals(sk)) {
                String city = str(item, "city");
                if (str(item, "GSI1PK") == null && city != null && !city.isBlank()) {
                    update(pk, sk, "SET GSI1PK = :g, GSI1SK = :s, hotelId = :id",
                            Map.of(":g", s(Tables.cityGsi(city)), ":s", s(pk), ":id", s(pk.substring(6))));
                    hotelsGsi++;
                }
            } else if (pk.startsWith("HOTEL#") && sk.startsWith("ROOM#")) {
                if ("booked".equals(str(item, "status"))) {
                    // cờ "booked" toàn cục không còn dùng: tình trạng theo ngày do khóa đêm quyết định
                    update(pk, sk, "SET #st = :a", Map.of(":a", s("available")), Map.of("#st", "status"));
                    roomsReset++;
                }
            } else if (pk.startsWith("GUEST#") && sk.startsWith("BOOKING#")) {
                String bookingId = sk.substring(8);
                String hotelId = str(item, "hotelId");
                String roomId = str(item, "roomId");
                String in = str(item, "checkIn");
                String out = str(item, "checkOut");
                if (hotelId == null || roomId == null || in == null || out == null) continue;
                if (str(item, "GSI1PK") == null) {
                    update(pk, sk, "SET GSI1PK = :g, GSI1SK = :s",
                            Map.of(":g", s(Tables.hotelPk(hotelId)), ":s", s("CHECKIN#" + in + "#" + bookingId)));
                    bookingsGsi++;
                }
                if (!"confirmed".equals(str(item, "status"))) continue;
                LocalDate start, end;
                try {
                    start = LocalDate.parse(in);
                    end = LocalDate.parse(out);
                } catch (Exception e) {
                    continue;
                }
                for (LocalDate d = start; d.isBefore(end); d = d.plusDays(1)) {
                    try {
                        dynamo.putItem(PutItemRequest.builder().tableName(Tables.TABLE)
                                .item(BookingService.lockItem(hotelId, roomId, d, bookingId, pk.substring(6)))
                                .conditionExpression("attribute_not_exists(PK)")
                                .build());
                        locks++;
                    } catch (ConditionalCheckFailedException e) {
                        lockConflicts.add(bookingId + "@" + roomId + "/" + d);
                    }
                }
            }
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("passwordsHashed", hashed);
        report.put("emailItemsEnsured", emailItems);
        report.put("duplicateEmails", duplicateEmails);
        report.put("hotelsGsiAdded", hotelsGsi);
        report.put("roomsBookedFlagReset", roomsReset);
        report.put("bookingsGsiAdded", bookingsGsi);
        report.put("nightLocksCreated", locks);
        report.put("nightLockConflicts", lockConflicts);
        return report;
    }

    private void update(String pk, String sk, String expr, Map<String, AttributeValue> values) {
        update(pk, sk, expr, values, Map.of());
    }

    private void update(String pk, String sk, String expr, Map<String, AttributeValue> values, Map<String, String> names) {
        UpdateItemRequest.Builder b = UpdateItemRequest.builder().tableName(Tables.TABLE)
                .key(DynamoUtils.key(pk, sk)).updateExpression(expr);
        if (!values.isEmpty()) b.expressionAttributeValues(values);
        if (!names.isEmpty()) b.expressionAttributeNames(names);
        dynamo.updateItem(b.build());
    }
}
