package com.hotel.booking.service;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.model.HotelFeedback;
import com.hotel.booking.repository.HotelFeedbackRepository;
import com.hotel.booking.security.AuthUser;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Góp ý của khách gửi cho khách sạn, lưu ở MongoDB collection hotel_feedbacks.
 * Người gửi lấy từ token; quyền ADMIN cho các thao tác quản trị do AuthInterceptor kiểm tra (/admin/**).
 */
@Service
public class FeedbackService {
    private final HotelFeedbackRepository feedbackRepository;

    public FeedbackService(HotelFeedbackRepository feedbackRepository) {
        this.feedbackRepository = feedbackRepository;
    }

    public Map<String, String> addFeedback(AuthUser auth, String hotelId, String content) {
        if (hotelId == null || hotelId.isBlank()) {
            throw ApiException.badRequest("Thiếu mã khách sạn");
        }
        String text = content == null ? "" : content.trim();
        if (text.length() < 5) {
            throw ApiException.badRequest("Góp ý quá ngắn (tối thiểu 5 ký tự)");
        }
        if (text.length() > 1000) {
            throw ApiException.badRequest("Góp ý tối đa 1000 ký tự");
        }
        HotelFeedback doc = new HotelFeedback();
        doc.setHotelId(hotelId);
        doc.setUserId(auth.userId());
        doc.setUserName(auth.name() == null || auth.name().isBlank() ? auth.userId() : auth.name());
        doc.setContent(text);
        feedbackRepository.save(doc);
        return Map.of("feedbackId", doc.getId(), "message", "Đã gửi góp ý");
    }

    /** Lọc theo trạng thái (new/done) nếu có, sắp xếp mới nhất trước: dùng index idx_status_createdAt. */
    public List<Map<String, String>> listAll(String status) {
        List<HotelFeedback> list = (status == null || status.isBlank())
                ? feedbackRepository.findAllByOrderByCreatedAtDesc()
                : feedbackRepository.findByStatusOrderByCreatedAtDesc(status);
        return list.stream().map(f -> {
            Map<String, String> row = new HashMap<>();
            row.put("feedbackId", f.getId());
            row.put("hotelId", f.getHotelId() == null ? "" : f.getHotelId());
            row.put("userId", f.getUserId() == null ? "" : f.getUserId());
            row.put("userName", f.getUserName() == null ? "" : f.getUserName());
            row.put("content", f.getContent() == null ? "" : f.getContent());
            row.put("status", f.getStatus() == null ? "new" : f.getStatus());
            row.put("createdAt", f.getCreatedAt() == null ? "" : f.getCreatedAt().toString());
            return row;
        }).collect(Collectors.toList());
    }

    public void updateStatus(String feedbackId, String status) {
        if (!"new".equals(status) && !"done".equals(status)) {
            throw ApiException.badRequest("Trạng thái không hợp lệ (new hoặc done)");
        }
        HotelFeedback f = feedbackRepository.findById(feedbackId)
                .orElseThrow(() -> ApiException.notFound("Không tìm thấy góp ý"));
        f.setStatus(status);
        feedbackRepository.save(f);
    }

    public void delete(String feedbackId) {
        if (!feedbackRepository.existsById(feedbackId)) {
            throw ApiException.notFound("Không tìm thấy góp ý");
        }
        feedbackRepository.deleteById(feedbackId);
    }
}
