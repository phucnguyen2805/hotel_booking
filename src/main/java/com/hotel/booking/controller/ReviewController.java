package com.hotel.booking.controller;

import com.hotel.booking.security.AuthUser;
import com.hotel.booking.service.ReviewService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/reviews")
public class ReviewController {
    private final ReviewService reviewService;

    public ReviewController(ReviewService reviewService) {
        this.reviewService = reviewService;
    }

    @GetMapping("/hotel/{hotelId}")
    public List<Map<String, String>> byHotel(@PathVariable String hotelId) {
        return reviewService.listByHotel(hotelId);
    }

    @GetMapping("/hotel/{hotelId}/summary")
    public Map<String, Object> summary(@PathVariable String hotelId) {
        return reviewService.summary(hotelId);
    }

    /** Người gửi lấy từ token, không lấy userId/userName trong body. */
    @PostMapping
    public Map<String, String> add(@RequestAttribute(AuthUser.ATTR) AuthUser auth, @RequestBody ReviewRequest req) {
        return reviewService.addReview(auth, req.hotelId(), req.stars(), req.comment());
    }

    public record ReviewRequest(String hotelId, String userId, String userName, int stars, String comment) {
    }
}
