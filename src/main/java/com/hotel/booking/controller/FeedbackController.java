package com.hotel.booking.controller;

import com.hotel.booking.security.AuthUser;
import com.hotel.booking.service.AuditService;
import com.hotel.booking.service.FeedbackService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
public class FeedbackController {
    private final FeedbackService feedbackService;
    private final AuditService auditService;

    public FeedbackController(FeedbackService feedbackService, AuditService auditService) {
        this.feedbackService = feedbackService;
        this.auditService = auditService;
    }

    // Người gửi lấy từ token, không lấy userId/userName trong body
    @PostMapping("/feedbacks")
    public Map<String, String> add(@RequestAttribute(AuthUser.ATTR) AuthUser auth, @RequestBody FeedbackRequest req) {
        return feedbackService.addFeedback(auth, req.hotelId(), req.content());
    }

    // ADMIN xem danh sách, có thể lọc ?status=new|done
    @GetMapping("/admin/feedbacks")
    public List<Map<String, String>> list(@RequestParam(required = false) String status) {
        return feedbackService.listAll(status);
    }

    @PutMapping("/admin/feedbacks/{feedbackId}/status")
    public Map<String, String> updateStatus(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                            @PathVariable String feedbackId,
                                            @RequestParam String status) {
        feedbackService.updateStatus(feedbackId, status);
        auditService.log(auth.userId(), "FEEDBACK_STATUS", feedbackId + " -> " + status);
        return Map.of("message", "Đã cập nhật góp ý", "status", status);
    }

    @DeleteMapping("/admin/feedbacks/{feedbackId}")
    public Map<String, String> delete(@RequestAttribute(AuthUser.ATTR) AuthUser auth, @PathVariable String feedbackId) {
        feedbackService.delete(feedbackId);
        auditService.log(auth.userId(), "FEEDBACK_DELETE", feedbackId);
        return Map.of("message", "Đã xóa góp ý");
    }

    public record FeedbackRequest(String hotelId, String userId, String userName, String content) {
    }
}
