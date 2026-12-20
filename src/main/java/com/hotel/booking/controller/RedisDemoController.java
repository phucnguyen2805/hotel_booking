package com.hotel.booking.controller;

import com.hotel.booking.service.RedisService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

/**
 * API minh họa các cấu trúc Redis.
 * - GET /redis/leaderboard/top: công khai (bảng xếp hạng khách sạn được đặt nhiều nhất).
 * - POST /redis/leaderboard/{id} và /redis/cache: chỉ ADMIN (AuthInterceptor), tránh người ngoài làm sai bảng xếp hạng.
 * - /redis/otp/*: OTP demo độc lập; OTP nghiệp vụ thật nằm ở /auth/forgot-password.
 */
@RestController
@RequestMapping("/redis")
public class RedisDemoController {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final RedisService redisService;
    private final boolean exposeOtp;

    public RedisDemoController(RedisService redisService, @Value("${app.otp.expose-in-response:true}") boolean exposeOtp) {
        this.redisService = redisService;
        this.exposeOtp = exposeOtp;
    }

    @PostMapping("/leaderboard/{hotelId}")
    public Map<String, Object> increaseScore(@PathVariable String hotelId) {
        redisService.increaseHotelScore(hotelId);
        Map<String, Object> res = new HashMap<>();
        res.put("hotelId", hotelId);
        res.put("score", redisService.getHotelScore(hotelId));
        res.put("message", "Đã tăng điểm leaderboard");
        return res;
    }

    @GetMapping("/leaderboard/top")
    public Map<String, Object> topHotels(@RequestParam(defaultValue = "5") int limit) {
        int n = Math.max(1, Math.min(limit, 50));
        Map<String, Object> res = new HashMap<>();
        res.put("topHotels", redisService.topHotels(n));
        res.put("scores", redisService.topHotelsWithScores(n));
        return res;
    }

    @PostMapping("/otp/send")
    public Map<String, Object> sendOtp(@RequestParam String email) {
        String otp = String.format("%06d", RANDOM.nextInt(1_000_000));
        redisService.saveOtp(email, otp);
        Map<String, Object> res = new HashMap<>();
        res.put("email", email);
        res.put("ttlSeconds", redisService.ttlSeconds("otp:" + email));
        res.put("message", "OTP đã tạo, hết hạn sau 5 phút");
        if (exposeOtp) res.put("otp", otp);
        return res;
    }

    @PostMapping("/otp/verify")
    public Map<String, Object> verifyOtp(@RequestParam String email, @RequestParam String otp) {
        boolean ok = redisService.verifyOtp(email, otp);
        Map<String, Object> res = new HashMap<>();
        res.put("valid", ok);
        res.put("message", ok ? "OTP hợp lệ" : "OTP sai hoặc đã hết hạn");
        return res;
    }

    @PostMapping("/cache")
    public Map<String, Object> setCache(@RequestParam String key, @RequestParam String value) {
        redisService.cacheHotels(key, value);
        Map<String, Object> res = new HashMap<>();
        res.put("message", "Đã cache với TTL 5 phút");
        res.put("key", "cache:hotels:" + key);
        res.put("ttlSeconds", redisService.cacheTtlSeconds(key));
        return res;
    }

    @GetMapping("/cache")
    public Map<String, Object> getCache(@RequestParam String key) {
        String value = redisService.getCachedHotels(key);
        Map<String, Object> res = new HashMap<>();
        res.put("key", "cache:hotels:" + key);
        res.put("value", value == null ? "(empty or expired)" : value);
        res.put("ttlSeconds", redisService.cacheTtlSeconds(key));
        return res;
    }
}
