package com.hotel.booking.common;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanResponse;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tiện ích DynamoDB.
 * Scan/Query của DynamoDB trả tối đa 1MB mỗi lần; các hàm *All đọc tiếp theo
 * LastEvaluatedKey cho tới hết để không bỏ sót item khi dữ liệu lớn.
 */
public final class DynamoUtils {
    private DynamoUtils() {
    }

    public static AttributeValue s(String v) {
        return AttributeValue.builder().s(v).build();
    }

    public static AttributeValue n(long v) {
        return AttributeValue.builder().n(String.valueOf(v)).build();
    }

    public static Map<String, AttributeValue> key(String pk, String sk) {
        return Map.of("PK", s(pk), "SK", s(sk));
    }

    public static String str(Map<String, AttributeValue> item, String name) {
        AttributeValue v = item.get(name);
        return v == null ? null : v.s();
    }

    public static Long num(Map<String, AttributeValue> item, String name) {
        AttributeValue v = item.get(name);
        if (v == null || v.n() == null) return null;
        return Long.parseLong(v.n().contains(".") ? v.n().substring(0, v.n().indexOf('.')) : v.n());
    }

    /** Scan toàn bộ kết quả, tự phân trang theo LastEvaluatedKey. */
    public static List<Map<String, AttributeValue>> scanAll(DynamoDbClient client, ScanRequest request) {
        List<Map<String, AttributeValue>> all = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            ScanRequest page = startKey == null ? request : request.toBuilder().exclusiveStartKey(startKey).build();
            ScanResponse resp = client.scan(page);
            all.addAll(resp.items());
            startKey = resp.hasLastEvaluatedKey() && !resp.lastEvaluatedKey().isEmpty() ? resp.lastEvaluatedKey() : null;
        } while (startKey != null);
        return all;
    }

    /** Query toàn bộ kết quả, tự phân trang theo LastEvaluatedKey. */
    public static List<Map<String, AttributeValue>> queryAll(DynamoDbClient client, QueryRequest request) {
        List<Map<String, AttributeValue>> all = new ArrayList<>();
        Map<String, AttributeValue> startKey = null;
        do {
            QueryRequest page = startKey == null ? request : request.toBuilder().exclusiveStartKey(startKey).build();
            QueryResponse resp = client.query(page);
            all.addAll(resp.items());
            startKey = resp.hasLastEvaluatedKey() && !resp.lastEvaluatedKey().isEmpty() ? resp.lastEvaluatedKey() : null;
        } while (startKey != null);
        return all;
    }

    /** Chuyển item sang Map<String,String> cho API (bỏ thuộc tính nhạy cảm). */
    public static Map<String, String> toStringMap(Map<String, AttributeValue> item) {
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, AttributeValue> e : item.entrySet()) {
            String k = e.getKey();
            if (k.equals("password") || k.equals("passwordHash")) continue;
            AttributeValue v = e.getValue();
            if (v.s() != null) out.put(k, v.s());
            else if (v.n() != null) out.put(k, v.n());
            else if (v.bool() != null) out.put(k, String.valueOf(v.bool()));
        }
        return out;
    }
}
