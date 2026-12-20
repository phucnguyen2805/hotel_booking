package com.hotel.booking.controller;

import com.hotel.booking.security.AuthUser;
import com.hotel.booking.service.AuditService;
import com.hotel.booking.service.MaintenanceService;
import com.hotel.booking.service.UserService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Quyền ADMIN được AuthInterceptor kiểm tra cho mọi đường dẫn /admin/**.
 * Tham số userId cũ của giao diện vẫn được chấp nhận nhưng bị bỏ qua.
 */
@RestController
@RequestMapping("/admin/users")
public class AdminUserController {
    private final UserService userService;
    private final AuditService auditService;
    private final MaintenanceService maintenanceService;

    public AdminUserController(UserService userService, AuditService auditService, MaintenanceService maintenanceService) {
        this.userService = userService;
        this.auditService = auditService;
        this.maintenanceService = maintenanceService;
    }

    @GetMapping
    public List<Map<String, String>> listUsers() {
        return userService.listUsers();
    }

    @PutMapping("/{targetUserId}/status")
    public Map<String, String> updateStatus(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                            @PathVariable String targetUserId,
                                            @RequestParam String status) {
        userService.updateUserStatus(auth.userId(), targetUserId, status);
        auditService.log(auth.userId(), "USER_STATUS", targetUserId + " -> " + status);
        return Map.of("message", "Cập nhật trạng thái user thành công", "userId", targetUserId, "status", status);
    }

    @PutMapping("/{targetUserId}/role")
    public Map<String, String> updateRole(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                          @PathVariable String targetUserId,
                                          @RequestParam String role) {
        userService.updateUserRole(auth.userId(), targetUserId, role);
        auditService.log(auth.userId(), "USER_ROLE", targetUserId + " -> " + role);
        return Map.of("message", "Đã đổi vai trò", "userId", targetUserId, "role", role);
    }

    /** Đặt mật khẩu mới do quản trị viên nhập; lưu hash BCrypt. */
    @PutMapping("/{targetUserId}/reset-password")
    public Map<String, String> resetPassword(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                             @PathVariable String targetUserId,
                                             @RequestBody PasswordRequest request) {
        userService.resetPassword(targetUserId, request.newPassword());
        auditService.log(auth.userId(), "USER_RESET_PASSWORD", targetUserId);
        return Map.of("message", "Đã đặt lại mật khẩu", "userId", targetUserId);
    }

    /** Chuyển đổi dữ liệu cũ (idempotent): băm mật khẩu dạng rõ, tạo item EMAIL#, bổ sung GSI1 và khóa đêm. */
    @PostMapping("/migrate-legacy")
    public Map<String, Object> migrate(@RequestAttribute(AuthUser.ATTR) AuthUser auth) {
        Map<String, Object> report = maintenanceService.migrateLegacyData();
        auditService.log(auth.userId(), "MIGRATE_LEGACY", report.toString());
        return report;
    }

    public record PasswordRequest(String newPassword) {
    }
}
