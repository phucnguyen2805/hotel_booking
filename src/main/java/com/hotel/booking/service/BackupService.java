package com.hotel.booking.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.hotel.booking.common.ApiException;
import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import org.bson.Document;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Sao lưu / khôi phục toàn bộ dữ liệu của ứng dụng vào một file JSON (định dạng hotel-booking-backup/v2):
 * - DynamoDB: mọi item của bảng HotelBooking, giữ nguyên kiểu (S, N, BOOL, L, M...).
 * - MongoDB: collection reviews và hotel_feedbacks (Extended JSON, giữ ObjectId và Date).
 * - Redis: sorted set leaderboard:hotels.
 * Thuộc tính "password" dạng rõ của dữ liệu cũ không bao giờ được ghi ra file; chỉ có passwordHash (BCrypt).
 * Khôi phục là upsert theo khóa: chạy lại nhiều lần không sinh bản ghi trùng.
 */
@Service
public class BackupService {
    public static final String FORMAT = "hotel-booking-backup/v2";
    private static final Pattern FILE_NAME = Pattern.compile("^hotel-booking-backup-\\d{8}-\\d{6}(-\\d+)?\\.json$");
    private static final List<String> MONGO_COLLECTIONS = List.of("reviews", "hotel_feedbacks");
    private static final JsonWriterSettings EXT_JSON = JsonWriterSettings.builder().outputMode(JsonMode.EXTENDED).build();

    private final DynamoDbClient dynamoDbClient;
    private final MongoTemplate mongoTemplate;
    private final RedisService redisService;
    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path dir;

    public BackupService(DynamoDbClient dynamoDbClient, MongoTemplate mongoTemplate, RedisService redisService,
                         @Value("${app.backup.dir:backups}") String dir) {
        this.dynamoDbClient = dynamoDbClient;
        this.mongoTemplate = mongoTemplate;
        this.redisService = redisService;
        // normalize: thư mục cấu hình có ".." (vd ../backups) vẫn so khớp được với đường dẫn file đã normalize
        this.dir = Path.of(dir).toAbsolutePath().normalize();
    }

    public Map<String, Object> backup() {
        List<Map<String, AttributeValue>> items = DynamoUtils.scanAll(dynamoDbClient,
                ScanRequest.builder().tableName(Tables.TABLE).build());

        List<Map<String, Object>> dynamoJson = new ArrayList<>();
        Map<String, Integer> byType = new TreeMap<>();
        for (Map<String, AttributeValue> item : items) {
            Map<String, Object> out = new LinkedHashMap<>();
            item.forEach((k, v) -> {
                if (!"password".equals(k)) out.put(k, toJson(v));
            });
            dynamoJson.add(out);
            byType.merge(entityOf(item), 1, Integer::sum);
        }
        dynamoJson.sort(Comparator.comparing((Map<String, Object> m) -> String.valueOf(m.get("PK")))
                .thenComparing(m -> String.valueOf(m.get("SK"))));

        Map<String, Object> mongo = new LinkedHashMap<>();
        Map<String, Integer> mongoCounts = new LinkedHashMap<>();
        for (String coll : MONGO_COLLECTIONS) {
            List<Object> docs = new ArrayList<>();
            for (Document d : mongoTemplate.findAll(Document.class, coll)) {
                docs.add(readTree(d.toJson(EXT_JSON)));
            }
            mongo.put(coll, docs);
            mongoCounts.put(coll, docs.size());
        }

        Map<String, Double> leaderboard;
        try {
            leaderboard = redisService.allScores();
        } catch (Exception e) {
            leaderboard = Map.of();
        }

        String created = LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh")).toString();
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", FORMAT);
        root.put("createdAt", created);
        root.put("dynamodb", Map.of("table", Tables.TABLE, "itemCount", dynamoJson.size(), "items", dynamoJson));
        root.put("mongodb", mongo);
        root.put("redis", Map.of("leaderboard:hotels", leaderboard));

        String fileName = newFileName();
        Path file = dir.resolve(fileName);
        try {
            Files.createDirectories(dir);
            mapper.writeValue(file.toFile(), root);
        } catch (IOException e) {
            throw new IllegalStateException("Không ghi được file sao lưu: " + e.getMessage(), e);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", "Backup thành công");
        result.put("file", fileName);
        result.put("totalItems", dynamoJson.size());
        result.put("dynamodbByEntity", byType);
        result.put("mongodb", mongoCounts);
        result.put("leaderboardEntries", leaderboard.size());
        result.put("sha256", sha256(file));
        result.put("sizeBytes", file.toFile().length());
        return result;
    }

    public List<Map<String, Object>> listBackups() {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> FILE_NAME.matcher(p.getFileName().toString()).matches())
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .map(p -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("file", p.getFileName().toString());
                        m.put("sizeBytes", p.toFile().length());
                        return m;
                    }).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    public Path resolveBackup(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            List<Map<String, Object>> all = listBackups();
            if (all.isEmpty()) throw ApiException.notFound("Chưa có file sao lưu nào");
            fileName = (String) all.get(0).get("file");
        }
        if (!FILE_NAME.matcher(fileName).matches()) {
            throw ApiException.badRequest("Tên file sao lưu không hợp lệ");
        }
        Path p = dir.resolve(fileName).normalize();
        if (!p.startsWith(dir) || !Files.exists(p)) throw ApiException.notFound("Không tìm thấy file " + fileName);
        return p;
    }

    public Map<String, Object> restoreFromFile(String fileName) {
        Path p = resolveBackup(fileName);
        try {
            Map<String, Object> result = restore(Files.readAllBytes(p));
            result.put("file", p.getFileName().toString());
            return result;
        } catch (IOException e) {
            throw ApiException.badRequest("Không đọc được file sao lưu");
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> restore(byte[] content) {
        Object parsed;
        try {
            parsed = mapper.readValue(content, Object.class);
        } catch (IOException e) {
            throw ApiException.badRequest("File sao lưu không phải JSON hợp lệ");
        }
        List<Map<String, Object>> dynamoItems;
        Map<String, Object> mongo = Map.of();
        Map<String, Object> redis = Map.of();
        boolean typed;
        if (parsed instanceof Map<?, ?> root && FORMAT.equals(root.get("format"))) {
            Map<String, Object> d = (Map<String, Object>) root.get("dynamodb");
            dynamoItems = d == null ? List.of() : (List<Map<String, Object>>) d.get("items");
            mongo = root.get("mongodb") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            redis = root.get("redis") instanceof Map<?, ?> r ? (Map<String, Object>) r : Map.of();
            typed = true;
        } else if (parsed instanceof List<?> legacy) {
            // định dạng v1: mảng item phẳng (chuỗi/số)
            dynamoItems = (List<Map<String, Object>>) legacy;
            typed = false;
        } else {
            throw ApiException.badRequest("Không nhận dạng được định dạng file sao lưu");
        }

        int restored = 0, invalid = 0;
        for (Map<String, Object> raw : dynamoItems) {
            Map<String, AttributeValue> item = new HashMap<>();
            for (Map.Entry<String, Object> e : raw.entrySet()) {
                if ("password".equals(e.getKey())) continue; // không khôi phục mật khẩu dạng rõ
                item.put(e.getKey(), typed ? fromJson(e.getValue()) : fromPlain(e.getValue()));
            }
            AttributeValue pk = item.get("PK");
            AttributeValue sk = item.get("SK");
            if (pk == null || sk == null || pk.s() == null || sk.s() == null) {
                invalid++;
                continue;
            }
            dynamoDbClient.putItem(PutItemRequest.builder().tableName(Tables.TABLE).item(item).build());
            restored++;
        }

        Map<String, Integer> mongoRestored = new LinkedHashMap<>();
        for (String coll : MONGO_COLLECTIONS) {
            Object docs = mongo.get(coll);
            int c = 0;
            if (docs instanceof List<?> list) {
                for (Object o : list) {
                    Document doc = Document.parse(writeJson(o));
                    mongoTemplate.save(doc, coll); // upsert theo _id
                    c++;
                }
            }
            mongoRestored.put(coll, c);
        }

        int lb = 0;
        Object board = redis.get("leaderboard:hotels");
        if (board instanceof Map<?, ?> scores && !scores.isEmpty()) {
            Map<String, Double> s = new LinkedHashMap<>();
            scores.forEach((k, v) -> s.put(String.valueOf(k), ((Number) v).doubleValue()));
            try {
                redisService.replaceLeaderboard(s);
                lb = s.size();
            } catch (Exception ignored) {
                // Redis không sẵn sàng: dữ liệu leaderboard có thể dựng lại từ booking
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", "Restore thành công");
        result.put("format", typed ? FORMAT : "legacy-flat");
        result.put("restoredItems", restored);
        result.put("skippedInvalidItems", invalid);
        result.put("mongodb", mongoRestored);
        result.put("leaderboardEntries", lb);
        return result;
    }

    static Object toJson(AttributeValue v) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (v.s() != null) m.put("S", v.s());
        else if (v.n() != null) m.put("N", v.n());
        else if (v.bool() != null) m.put("BOOL", v.bool());
        else if (Boolean.TRUE.equals(v.nul())) m.put("NULL", true);
        else if (v.hasSs()) m.put("SS", v.ss());
        else if (v.hasNs()) m.put("NS", v.ns());
        else if (v.hasL()) m.put("L", v.l().stream().map(BackupService::toJson).toList());
        else if (v.hasM()) {
            Map<String, Object> inner = new LinkedHashMap<>();
            v.m().forEach((k, x) -> inner.put(k, toJson(x)));
            m.put("M", inner);
        } else if (v.b() != null) m.put("B", Base64.getEncoder().encodeToString(v.b().asByteArray()));
        return m;
    }

    @SuppressWarnings("unchecked")
    static AttributeValue fromJson(Object o) {
        if (!(o instanceof Map<?, ?> m) || m.size() != 1) {
            throw ApiException.badRequest("Giá trị DynamoDB không hợp lệ trong file sao lưu");
        }
        Map.Entry<String, Object> e = ((Map<String, Object>) m).entrySet().iterator().next();
        Object v = e.getValue();
        return switch (e.getKey()) {
            case "S" -> AttributeValue.builder().s((String) v).build();
            case "N" -> AttributeValue.builder().n(String.valueOf(v)).build();
            case "BOOL" -> AttributeValue.builder().bool((Boolean) v).build();
            case "NULL" -> AttributeValue.builder().nul(true).build();
            case "SS" -> AttributeValue.builder().ss((List<String>) v).build();
            case "NS" -> AttributeValue.builder().ns(((List<Object>) v).stream().map(String::valueOf).toList()).build();
            case "L" -> AttributeValue.builder().l(((List<Object>) v).stream().map(BackupService::fromJson).toList()).build();
            case "M" -> {
                Map<String, AttributeValue> inner = new HashMap<>();
                ((Map<String, Object>) v).forEach((k, x) -> inner.put(k, fromJson(x)));
                yield AttributeValue.builder().m(inner).build();
            }
            case "B" -> AttributeValue.builder().b(SdkBytes.fromByteArray(Base64.getDecoder().decode((String) v))).build();
            default -> throw ApiException.badRequest("Kiểu DynamoDB không hỗ trợ: " + e.getKey());
        };
    }

    static AttributeValue fromPlain(Object v) {
        if (v instanceof Number num) return AttributeValue.builder().n(num.toString()).build();
        if (v instanceof Boolean b) return AttributeValue.builder().bool(b).build();
        return AttributeValue.builder().s(String.valueOf(v)).build();
    }

    private static String entityOf(Map<String, AttributeValue> item) {
        String pk = DynamoUtils.str(item, "PK");
        String sk = DynamoUtils.str(item, "SK");
        if (pk == null || sk == null) return "UNKNOWN";
        if (pk.startsWith("USER#")) return "USER";
        if (pk.startsWith("EMAIL#")) return "EMAIL";
        if (pk.startsWith("HOTEL#")) return "META".equals(sk) ? "HOTEL" : "ROOM";
        if (pk.startsWith("GUEST#")) return sk.startsWith("BOOKING#") ? "BOOKING" : "GUEST";
        if (pk.startsWith("ROOMLOCK#")) return "ROOMLOCK";
        if (pk.equals("AUDIT")) return "AUDIT";
        return "OTHER";
    }

    private Object readTree(String json) {
        try {
            return mapper.readValue(json, new TypeReference<Map<String, Object>>() { });
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private String writeJson(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private String newFileName() {
        String ts = LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh")).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        String name = "hotel-booking-backup-" + ts + ".json";
        int i = 1;
        while (Files.exists(dir.resolve(name))) {
            name = "hotel-booking-backup-" + ts + "-" + (i++) + ".json";
        }
        return name;
    }

    private static String sha256(Path p) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p));
            return HexFormat.of().formatHex(d);
        } catch (Exception e) {
            return "";
        }
    }
}
