package com.hotel.booking.security;

import com.hotel.booking.common.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;

/**
 * Token truy cập ký HMAC-SHA256: "v1.{payload base64url}.{chữ ký base64url}".
 * payload = "{userId}|{issuedAtEpoch}|{expiresAtEpoch}".
 * Máy khách không thể sửa userId hoặc thời hạn vì sẽ sai chữ ký.
 * Vai trò KHÔNG nằm trong token: server đọc vai trò hiện tại từ DynamoDB ở mỗi request,
 * nên việc đổi vai trò hoặc khóa tài khoản có hiệu lực ngay.
 */
@Service
public class TokenService {
    private static final Logger log = LoggerFactory.getLogger(TokenService.class);
    private static final String VERSION = "v1";
    private static final Base64.Encoder ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DEC = Base64.getUrlDecoder();

    private final byte[] secret;
    private final long ttlSeconds;
    private final Clock clock;

    @Autowired
    public TokenService(@Value("${app.auth.secret:}") String configuredSecret,
                        @Value("${app.auth.token-ttl-minutes:480}") long ttlMinutes) {
        this(configuredSecret, ttlMinutes, Clock.systemUTC());
    }

    TokenService(String configuredSecret, long ttlMinutes, Clock clock) {
        if (configuredSecret == null || configuredSecret.isBlank()) {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            this.secret = random;
            log.warn("APP_AUTH_SECRET chưa được đặt: dùng khóa ngẫu nhiên, token sẽ mất hiệu lực khi khởi động lại.");
        } else {
            if (configuredSecret.length() < 32) {
                throw new IllegalStateException("APP_AUTH_SECRET phải có ít nhất 32 ký tự");
            }
            this.secret = configuredSecret.getBytes(StandardCharsets.UTF_8);
        }
        this.ttlSeconds = ttlMinutes * 60;
        this.clock = clock;
    }

    public String issue(String userId) {
        long now = clock.instant().getEpochSecond();
        String payload = userId + "|" + now + "|" + (now + ttlSeconds);
        String p = ENC.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return VERSION + "." + p + "." + sign(VERSION + "." + p);
    }

    public long ttlSeconds() {
        return ttlSeconds;
    }

    /** Trả về userId nếu token hợp lệ và còn hạn; ngược lại ném 401. */
    public String verify(String token) {
        if (token == null || token.isBlank()) {
            throw ApiException.unauthorized("Vui lòng đăng nhập");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3 || !VERSION.equals(parts[0])) {
            throw ApiException.unauthorized("Phiên đăng nhập không hợp lệ, vui lòng đăng nhập lại");
        }
        String expected = sign(parts[0] + "." + parts[1]);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), parts[2].getBytes(StandardCharsets.US_ASCII))) {
            throw ApiException.unauthorized("Phiên đăng nhập không hợp lệ, vui lòng đăng nhập lại");
        }
        String payload;
        try {
            payload = new String(DEC.decode(parts[1]), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw ApiException.unauthorized("Phiên đăng nhập không hợp lệ, vui lòng đăng nhập lại");
        }
        String[] fields = payload.split("\\|");
        if (fields.length != 3) {
            throw ApiException.unauthorized("Phiên đăng nhập không hợp lệ, vui lòng đăng nhập lại");
        }
        long exp = Long.parseLong(fields[2]);
        if (clock.instant().getEpochSecond() >= exp) {
            throw ApiException.unauthorized("Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại");
        }
        return fields[0];
    }

    private String sign(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return ENC.encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Không ký được token", e);
        }
    }
}
