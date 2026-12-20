package com.hotel.booking.service;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import com.hotel.booking.security.PasswordService;
import org.springframework.stereotype.Service;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.hotel.booking.common.DynamoUtils.s;

@Service
public class UserService {
    private final DynamoDbClient dynamoDbClient;
    private final PasswordService passwordService;

    public UserService(DynamoDbClient dynamoDbClient, PasswordService passwordService) {
        this.dynamoDbClient = dynamoDbClient;
        this.passwordService = passwordService;
    }

    public Optional<Map<String, AttributeValue>> findUser(String userId) {
        if (userId == null || userId.isBlank()) return Optional.empty();
        GetItemResponse response = dynamoDbClient.getItem(GetItemRequest.builder()
                .tableName(Tables.TABLE)
                .key(DynamoUtils.key(Tables.userPk(userId), "META"))
                .build());
        return response.hasItem() ? Optional.of(response.item()) : Optional.empty();
    }

    public Map<String, AttributeValue> getUser(String userId) {
        return findUser(userId).orElseThrow(() -> ApiException.notFound("Không tìm thấy người dùng"));
    }

    /** Danh sách người dùng cho trang quản trị (không trả mật khẩu/hash). */
    public List<Map<String, String>> listUsers() {
        List<Map<String, AttributeValue>> items = DynamoUtils.scanAll(dynamoDbClient, ScanRequest.builder()
                .tableName(Tables.TABLE)
                .filterExpression("begins_with(PK, :pk) AND SK = :sk")
                .expressionAttributeValues(Map.of(":pk", s("USER#"), ":sk", s("META")))
                .build());

        List<Map<String, String>> users = new ArrayList<>();
        for (Map<String, AttributeValue> item : items) {
            Map<String, String> row = new HashMap<>();
            String pk = DynamoUtils.str(item, "PK");
            row.put("userId", pk == null ? "" : pk.replace("USER#", ""));
            row.put("name", orEmpty(DynamoUtils.str(item, "name")));
            row.put("email", orEmpty(DynamoUtils.str(item, "email")));
            row.put("role", orEmpty(DynamoUtils.str(item, "role")));
            String st = DynamoUtils.str(item, "status");
            row.put("status", st == null ? "active" : st);
            users.add(row);
        }
        users.sort((a, b) -> a.get("email").compareToIgnoreCase(b.get("email")));
        return users;
    }

    public void updateUserRole(String actorId, String targetUserId, String role) {
        if (!"ADMIN".equals(role) && !"CUSTOMER".equals(role)) {
            throw ApiException.badRequest("Vai trò không hợp lệ (ADMIN hoặc CUSTOMER)");
        }
        if (actorId.equals(targetUserId) && !"ADMIN".equals(role)) {
            throw ApiException.badRequest("Không thể tự hạ quyền quản trị của chính mình");
        }
        updateExisting(targetUserId, "SET #r = :r", Map.of("#r", "role"), Map.of(":r", s(role)));
    }

    public void updateUserStatus(String actorId, String targetUserId, String status) {
        if (!"active".equals(status) && !"locked".equals(status)) {
            throw ApiException.badRequest("Trạng thái không hợp lệ (active hoặc locked)");
        }
        if (actorId.equals(targetUserId) && "locked".equals(status)) {
            throw ApiException.badRequest("Không thể tự khóa tài khoản của chính mình");
        }
        updateExisting(targetUserId, "SET #st = :st", Map.of("#st", "status"), Map.of(":st", s(status)));
    }

    /** Quản trị viên đặt mật khẩu mới cho người dùng: lưu hash BCrypt, xóa mật khẩu dạng rõ (nếu còn). */
    public void resetPassword(String targetUserId, String newPassword) {
        String hash = passwordService.hash(newPassword);
        updateExisting(targetUserId, "SET passwordHash = :h REMOVE password",
                Map.of(), Map.of(":h", s(hash)));
    }

    private void updateExisting(String userId, String expression, Map<String, String> names,
                                Map<String, AttributeValue> values) {
        UpdateItemRequest.Builder b = UpdateItemRequest.builder()
                .tableName(Tables.TABLE)
                .key(DynamoUtils.key(Tables.userPk(userId), "META"))
                .updateExpression(expression)
                .conditionExpression("attribute_exists(PK)")
                .expressionAttributeValues(values);
        if (!names.isEmpty()) b.expressionAttributeNames(names);
        try {
            dynamoDbClient.updateItem(b.build());
        } catch (ConditionalCheckFailedException e) {
            throw ApiException.notFound("Không tìm thấy người dùng " + userId);
        }
    }

    private static String orEmpty(String v) {
        return v == null ? "" : v;
    }
}
