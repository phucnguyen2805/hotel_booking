package com.hotel.booking.security;

import com.hotel.booking.common.ApiException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Băm và kiểm tra mật khẩu bằng BCrypt (có salt ngẫu nhiên, cost 10).
 * Không dùng Base64 hay mã hóa hai chiều: hash không thể giải ngược ra mật khẩu.
 */
@Service
public class PasswordService {
    public static final int MIN_LENGTH = 6;
    public static final int MAX_LENGTH = 72; // giới hạn đầu vào của BCrypt

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(10);

    public String hash(String raw) {
        validate(raw);
        return encoder.encode(raw);
    }

    public boolean matches(String raw, String hash) {
        if (raw == null || hash == null || !isBcryptHash(hash)) return false;
        return encoder.matches(raw, hash);
    }

    public static boolean isBcryptHash(String value) {
        return value != null && value.length() == 60
                && (value.startsWith("$2a$") || value.startsWith("$2b$") || value.startsWith("$2y$"));
    }

    public static void validate(String raw) {
        if (raw == null || raw.length() < MIN_LENGTH) {
            throw ApiException.badRequest("Mật khẩu phải có ít nhất " + MIN_LENGTH + " ký tự");
        }
        if (raw.length() > MAX_LENGTH) {
            throw ApiException.badRequest("Mật khẩu tối đa " + MAX_LENGTH + " ký tự");
        }
    }
}
