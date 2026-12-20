package com.hotel.booking.security;

/**
 * Người dùng đã xác thực của request hiện tại (do AuthInterceptor gắn vào request).
 */
public record AuthUser(String userId, String role, String name, String email) {
    public static final String ATTR = "authUser";

    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }
}
