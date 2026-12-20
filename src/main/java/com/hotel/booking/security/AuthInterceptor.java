package com.hotel.booking.security;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.util.List;
import java.util.Map;

/**
 * Xác thực và phân quyền phía server.
 * - Đọc "Authorization: Bearer {token}", kiểm tra chữ ký và hạn dùng.
 * - Nạp người dùng từ DynamoDB: phải tồn tại, không bị khóa; vai trò lấy từ CSDL, không lấy từ client.
 * - userId trong tham số request KHÔNG còn được dùng để phân quyền.
 * Kết quả: 401 khi thiếu/sai token, 403 khi không đủ quyền hoặc tài khoản bị khóa.
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {
    enum Level { ADMIN, LOGIN }

    record Rule(String method, PathPattern pattern, Level level) {
        boolean matches(String m, PathContainer path) {
            return ("*".equals(method) || method.equalsIgnoreCase(m)) && pattern.matches(path);
        }
    }

    private static final PathPatternParser PARSER = new PathPatternParser();

    private static final List<Rule> RULES = List.of(
            rule("*", "/admin/**", Level.ADMIN),
            rule("GET", "/bookings", Level.ADMIN),
            rule("PUT", "/bookings/{id}/status", Level.ADMIN),
            rule("POST", "/redis/leaderboard/{hotelId}", Level.ADMIN),
            rule("*", "/redis/cache", Level.ADMIN),
            rule("POST", "/bookings", Level.LOGIN),
            rule("GET", "/bookings/guest/{guestId}", Level.LOGIN),
            rule("PUT", "/bookings/{id}/cancel", Level.LOGIN),
            rule("PUT", "/bookings/{id}/pay", Level.LOGIN),
            rule("POST", "/reviews", Level.LOGIN),
            rule("POST", "/feedbacks", Level.LOGIN),
            rule("GET", "/auth/me", Level.LOGIN));

    private final TokenService tokenService;
    private final UserService userService;

    public AuthInterceptor(TokenService tokenService, UserService userService) {
        this.tokenService = tokenService;
        this.userService = userService;
    }

    private static Rule rule(String method, String pattern, Level level) {
        return new Rule(method, PARSER.parse(pattern), level);
    }

    static Level requiredLevel(String method, String path) {
        PathContainer pc = PathContainer.parsePath(path);
        for (Rule r : RULES) {
            if (r.matches(method, pc)) return r.level();
        }
        return null;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) return true;
        Level level = requiredLevel(request.getMethod(), request.getRequestURI());
        if (level == null) return true;

        String header = request.getHeader("Authorization");
        String token = header != null && header.startsWith("Bearer ") ? header.substring(7).trim() : null;
        String userId = tokenService.verify(token);

        Map<String, AttributeValue> user = userService.findUser(userId)
                .orElseThrow(() -> ApiException.unauthorized("Tài khoản không còn tồn tại, vui lòng đăng nhập lại"));
        String status = user.get("status") != null ? user.get("status").s() : "active";
        if ("locked".equalsIgnoreCase(status)) {
            throw ApiException.forbidden("Tài khoản đã bị khóa");
        }
        String role = user.get("role") != null ? user.get("role").s() : "CUSTOMER";
        AuthUser auth = new AuthUser(userId, role,
                user.get("name") != null ? user.get("name").s() : "",
                user.get("email") != null ? user.get("email").s() : "");
        if (level == Level.ADMIN && !auth.isAdmin()) {
            throw ApiException.forbidden("Bạn không có quyền quản trị");
        }
        request.setAttribute(AuthUser.ATTR, auth);
        return true;
    }
}
