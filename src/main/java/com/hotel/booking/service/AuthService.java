package com.hotel.booking.service;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import com.hotel.booking.security.PasswordService;
import com.hotel.booking.security.TokenService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.hotel.booking.common.DynamoUtils.s;
import static com.hotel.booking.common.DynamoUtils.str;

@Service
public class AuthService {
    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final String INVALID_LOGIN = "Email hoặc mật khẩu không đúng";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final DynamoDbClient dynamoDbClient;
    private final PasswordService passwordService;
    private final TokenService tokenService;
    private final RedisService redisService;
    private final UserService userService;
    private final boolean exposeOtp;

    public AuthService(DynamoDbClient dynamoDbClient, PasswordService passwordService, TokenService tokenService,
                       RedisService redisService, UserService userService,
                       @Value("${app.otp.expose-in-response:true}") boolean exposeOtp) {
        this.dynamoDbClient = dynamoDbClient;
        this.passwordService = passwordService;
        this.tokenService = tokenService;
        this.redisService = redisService;
        this.userService = userService;
        this.exposeOtp = exposeOtp;
    }

    public String register(String name, String email, String password) {
        return createUser(name, email, password, "CUSTOMER");
    }

    /** Tạo ADMIN ban đầu từ cấu hình; trả false nếu email đã tồn tại. */
    public boolean bootstrapAdmin(String name, String email, String password) {
        if (findUserIdByEmail(normalizeEmail(email)) != null) return false;
        createUser(name, email, password, "ADMIN");
        return true;
    }

    private String createUser(String name, String email, String password, String role) {
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty() || cleanName.length() > 100) {
            throw ApiException.badRequest("Họ tên không được trống và tối đa 100 ký tự");
        }
        String normEmail = normalizeEmail(email);
        String hash = passwordService.hash(password);
        String userId = "U" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        String now = Instant.now().toString();

        Map<String, AttributeValue> user = new HashMap<>();
        user.put("PK", s(Tables.userPk(userId)));
        user.put("SK", s("META"));
        user.put("entityType", s("USER"));
        user.put("name", s(cleanName));
        user.put("email", s(normEmail));
        user.put("passwordHash", s(hash));
        user.put("role", s(role));
        user.put("status", s("active"));
        user.put("createdAt", s(now));

        Map<String, AttributeValue> emailItem = Map.of(
                "PK", s(Tables.emailPk(normEmail)),
                "SK", s("META"),
                "entityType", s("EMAIL"),
                "userId", s(userId));

        // Hai thao tác cùng thành công hoặc cùng thất bại.
        // Item EMAIL#... đóng vai trò ràng buộc duy nhất cho email.
        try {
            dynamoDbClient.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(
                    TransactWriteItem.builder().put(Put.builder().tableName(Tables.TABLE).item(user)
                            .conditionExpression("attribute_not_exists(PK)").build()).build(),
                    TransactWriteItem.builder().put(Put.builder().tableName(Tables.TABLE).item(emailItem)
                            .conditionExpression("attribute_not_exists(PK)").build()).build()
            ).build());
        } catch (TransactionCanceledException e) {
            throw ApiException.conflict("Email đã được sử dụng");
        }
        return userId;
    }

    public Map<String, Object> login(String email, String password) {
        if (email == null || password == null || email.isBlank() || password.isEmpty()) {
            throw ApiException.badRequest("Vui lòng nhập email và mật khẩu");
        }
        String normEmail = email.trim().toLowerCase();
        Map<String, AttributeValue> user = null;

        String userId = findUserIdByEmail(normEmail);
        if (userId != null) {
            user = userService.findUser(userId).orElse(null);
            if (user != null && !passwordMatches(user, password)) user = null;
        } else {
            // Tài khoản tạo trước bản sửa lỗi: chưa có item EMAIL#, tìm theo email (Scan có phân trang)
            for (Map<String, AttributeValue> candidate : legacyUsersByEmail(normEmail)) {
                if (passwordMatches(candidate, password)) {
                    user = candidate;
                    break;
                }
            }
        }
        if (user == null) {
            throw ApiException.unauthorized(INVALID_LOGIN);
        }

        String status = str(user, "status");
        if ("locked".equalsIgnoreCase(status)) {
            throw ApiException.forbidden("Tài khoản của bạn đã bị khóa. Vui lòng liên hệ quản trị viên.");
        }

        String id = str(user, "PK").replace("USER#", "");
        upgradeLegacyAccount(user, id, normEmail, password);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userId", id);
        result.put("name", str(user, "name") == null ? "" : str(user, "name"));
        result.put("email", normEmail);
        result.put("role", str(user, "role") == null ? "CUSTOMER" : str(user, "role"));
        result.put("token", tokenService.issue(id));
        result.put("expiresIn", tokenService.ttlSeconds());
        return result;
    }

    public Map<String, String> profile(String userId) {
        Map<String, AttributeValue> u = userService.getUser(userId);
        Map<String, String> res = new LinkedHashMap<>();
        res.put("userId", userId);
        res.put("name", str(u, "name") == null ? "" : str(u, "name"));
        res.put("email", str(u, "email") == null ? "" : str(u, "email"));
        res.put("role", str(u, "role") == null ? "CUSTOMER" : str(u, "role"));
        res.put("status", str(u, "status") == null ? "active" : str(u, "status"));
        return res;
    }

    public Map<String, Object> requestPasswordReset(String email) {
        String normEmail = normalizeEmail(email);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("message", "Nếu email tồn tại, mã OTP đã được gửi (hiệu lực 5 phút)");
        String userId = findUserIdByEmail(normEmail);
        if (userId == null) {
            List<Map<String, AttributeValue>> legacy = legacyUsersByEmail(normEmail);
            if (!legacy.isEmpty()) userId = str(legacy.get(0), "PK").replace("USER#", "");
        }
        if (userId != null) {
            String otp = String.format("%06d", RANDOM.nextInt(1_000_000));
            redisService.saveResetOtp(normEmail, otp);
            if (exposeOtp) {
                res.put("otp", otp);
                res.put("note", "Chế độ demo: OTP được trả về vì hệ thống chưa tích hợp gửi email");
            }
        }
        return res;
    }

    public void resetPasswordWithOtp(String email, String otp, String newPassword) {
        String normEmail = normalizeEmail(email);
        PasswordService.validate(newPassword);
        if (!redisService.verifyResetOtp(normEmail, otp)) {
            throw ApiException.badRequest("OTP sai, đã dùng hoặc đã hết hạn");
        }
        String userId = findUserIdByEmail(normEmail);
        if (userId == null) {
            List<Map<String, AttributeValue>> legacy = legacyUsersByEmail(normEmail);
            if (legacy.isEmpty()) throw ApiException.notFound("Không tìm thấy tài khoản");
            userId = str(legacy.get(0), "PK").replace("USER#", "");
        }
        userService.resetPassword(userId, newPassword);
    }

    String findUserIdByEmail(String normEmail) {
        GetItemResponse r = dynamoDbClient.getItem(GetItemRequest.builder()
                .tableName(Tables.TABLE)
                .key(DynamoUtils.key(Tables.emailPk(normEmail), "META"))
                .build());
        return r.hasItem() ? str(r.item(), "userId") : null;
    }

    /** Tìm tài khoản cũ theo email (không phân biệt hoa thường). Chỉ dùng khi chưa có item EMAIL#. */
    private List<Map<String, AttributeValue>> legacyUsersByEmail(String normEmail) {
        return DynamoUtils.scanAll(dynamoDbClient, ScanRequest.builder()
                        .tableName(Tables.TABLE)
                        .filterExpression("begins_with(PK, :u) AND SK = :m")
                        .expressionAttributeValues(Map.of(":u", s("USER#"), ":m", s("META")))
                        .build())
                .stream()
                .filter(u -> str(u, "email") != null && str(u, "email").trim().equalsIgnoreCase(normEmail))
                .toList();
    }

    private boolean passwordMatches(Map<String, AttributeValue> user, String raw) {
        String hash = str(user, "passwordHash");
        if (hash != null) return passwordService.matches(raw, hash);
        String legacy = str(user, "password");
        if (legacy == null) return false;
        if (PasswordService.isBcryptHash(legacy)) return passwordService.matches(raw, legacy);
        // Dữ liệu cũ lưu dạng rõ: so sánh thời gian hằng, sau đó nâng cấp ngay sang hash
        return java.security.MessageDigest.isEqual(legacy.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** Nâng cấp tài khoản cũ sau khi đăng nhập đúng: băm mật khẩu, bỏ thuộc tính password, tạo item EMAIL#. */
    private void upgradeLegacyAccount(Map<String, AttributeValue> user, String userId, String normEmail, String raw) {
        try {
            if (str(user, "passwordHash") == null && raw.length() >= 1 && raw.length() <= PasswordService.MAX_LENGTH) {
                String hash = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(10).encode(raw);
                dynamoDbClient.updateItem(UpdateItemRequest.builder()
                        .tableName(Tables.TABLE)
                        .key(DynamoUtils.key(Tables.userPk(userId), "META"))
                        .updateExpression("SET passwordHash = :h, email = :e REMOVE password")
                        .expressionAttributeValues(Map.of(":h", s(hash), ":e", s(normEmail)))
                        .build());
            }
            dynamoDbClient.putItem(PutItemRequest.builder()
                    .tableName(Tables.TABLE)
                    .item(Map.of("PK", s(Tables.emailPk(normEmail)), "SK", s("META"),
                            "entityType", s("EMAIL"), "userId", s(userId)))
                    .conditionExpression("attribute_not_exists(PK)")
                    .build());
        } catch (ConditionalCheckFailedException ignored) {
        } catch (Exception e) {
            log.warn("Không nâng cấp được tài khoản cũ {}: {}", userId, e.getMessage());
        }
    }

    static String normalizeEmail(String email) {
        String e = email == null ? "" : email.trim().toLowerCase();
        if (e.length() > 254 || !EMAIL.matcher(e).matches()) {
            throw ApiException.badRequest("Email không hợp lệ");
        }
        return e;
    }
}
