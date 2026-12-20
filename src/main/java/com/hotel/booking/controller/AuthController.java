package com.hotel.booking.controller;

import com.hotel.booking.security.AuthUser;
import com.hotel.booking.service.AuthService;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/auth")
public class AuthController {
    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    public Map<String, String> register(@RequestBody RegisterRequest request) {
        String userId = authService.register(request.name(), request.email(), request.password());
        return Map.of("message", "Đăng ký thành công", "userId", userId, "role", "CUSTOMER");
    }

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody LoginRequest request) {
        return authService.login(request.email(), request.password());
    }

    /** Thông tin tài khoản đang đăng nhập (kiểm tra token còn hiệu lực). */
    @GetMapping("/me")
    public Map<String, String> me(@RequestAttribute(AuthUser.ATTR) AuthUser auth) {
        return authService.profile(auth.userId());
    }

    /** Quên mật khẩu bước 1: tạo OTP lưu trong Redis (TTL 5 phút). */
    @PostMapping("/forgot-password")
    public Map<String, Object> forgotPassword(@RequestBody ForgotRequest request) {
        return authService.requestPasswordReset(request.email());
    }

    /** Quên mật khẩu bước 2: xác minh OTP và đặt mật khẩu mới (lưu hash BCrypt). */
    @PostMapping("/reset-password")
    public Map<String, String> resetPassword(@RequestBody ResetRequest request) {
        authService.resetPasswordWithOtp(request.email(), request.otp(), request.newPassword());
        return Map.of("message", "Đặt lại mật khẩu thành công, vui lòng đăng nhập");
    }

    public record RegisterRequest(String name, String email, String password) {
    }

    public record LoginRequest(String email, String password) {
    }

    public record ForgotRequest(String email) {
    }

    public record ResetRequest(String email, String otp, String newPassword) {
    }
}
