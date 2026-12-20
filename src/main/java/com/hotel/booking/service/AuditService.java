package com.hotel.booking.service;

import com.hotel.booking.config.Tables;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.hotel.booking.common.DynamoUtils.s;

/**
 * Nhật ký thao tác quản trị: PK = AUDIT, SK = LOG#{ISO timestamp}#{id}.
 * SK chứa thời gian nên Query với ScanIndexForward=false trả về bản ghi mới nhất trước.
 */
@Service
public class AuditService {
    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    private final DynamoDbClient dynamoDbClient;

    public AuditService(DynamoDbClient dynamoDbClient) {
        this.dynamoDbClient = dynamoDbClient;
    }

    public void log(String actorId, String action, String detail) {
        try {
            String id = UUID.randomUUID().toString().substring(0, 8);
            String ts = Instant.now().toString();
            Map<String, AttributeValue> item = new HashMap<>();
            item.put("PK", s("AUDIT"));
            item.put("SK", s("LOG#" + ts + "#" + id));
            item.put("entityType", s("AUDIT"));
            item.put("actorId", s(actorId == null ? "system" : actorId));
            item.put("action", s(action));
            String d = detail == null ? "" : detail;
            item.put("detail", s(d.length() > 500 ? d.substring(0, 500) : d));
            item.put("createdAt", s(ts));
            dynamoDbClient.putItem(PutItemRequest.builder().tableName(Tables.TABLE).item(item).build());
        } catch (Exception e) {
            // nhật ký không được làm hỏng thao tác chính
            log.warn("Không ghi được audit log: {}", e.getMessage());
        }
    }

    public List<Map<String, String>> listRecent(int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        var resp = dynamoDbClient.query(QueryRequest.builder()
                .tableName(Tables.TABLE)
                .keyConditionExpression("PK = :pk AND begins_with(SK, :log)")
                .expressionAttributeValues(Map.of(":pk", s("AUDIT"), ":log", s("LOG#")))
                .scanIndexForward(false)
                .limit(size)
                .build());
        List<Map<String, String>> rows = new ArrayList<>();
        for (Map<String, AttributeValue> item : resp.items()) {
            Map<String, String> row = new HashMap<>();
            row.put("actorId", str(item, "actorId"));
            row.put("action", str(item, "action"));
            row.put("detail", str(item, "detail"));
            row.put("createdAt", str(item, "createdAt"));
            rows.add(row);
        }
        return rows;
    }

    private String str(Map<String, AttributeValue> item, String key) {
        AttributeValue v = item.get(key);
        return v == null || v.s() == null ? "" : v.s();
    }
}
