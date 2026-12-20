package com.hotel.booking.service;

import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Các cấu trúc Redis của hệ thống:
 * - cache:hotels:{khóa truy vấn}   String + TTL 5 phút: cache kết quả tìm kiếm khách sạn
 * - leaderboard:hotels             Sorted Set: số lượt đặt phòng theo khách sạn (ZINCRBY / ZREVRANGE)
 * - otp:reset:{email}              String + TTL 5 phút: OTP đặt lại mật khẩu
 * - otp:reset:attempts:{email}     String (INCR) + TTL: số lần nhập sai OTP
 * - otp:{email}                    String + TTL 5 phút: OTP của API demo /redis/otp
 */
@Service
public class RedisService {
    public static final String LEADERBOARD = "leaderboard:hotels";
    public static final String CACHE_PREFIX = "cache:hotels:";
    public static final Duration CACHE_TTL = Duration.ofMinutes(5);
    public static final Duration OTP_TTL = Duration.ofMinutes(5);
    private static final int MAX_OTP_ATTEMPTS = 5;

    private final StringRedisTemplate redis;

    public RedisService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void cacheHotels(String key, String json) {
        redis.opsForValue().set(CACHE_PREFIX + key, json, CACHE_TTL);
    }

    public String getCachedHotels(String key) {
        return redis.opsForValue().get(CACHE_PREFIX + key);
    }

    public Long cacheTtlSeconds(String key) {
        return redis.getExpire(CACHE_PREFIX + key, TimeUnit.SECONDS);
    }

    /** Xóa toàn bộ cache khách sạn khi dữ liệu khách sạn/phòng thay đổi (dùng SCAN, không dùng KEYS). */
    public int clearHotelCache() {
        List<String> keys = new ArrayList<>();
        try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions().match(CACHE_PREFIX + "*").count(200).build())) {
            cursor.forEachRemaining(keys::add);
        }
        if (!keys.isEmpty()) redis.delete(keys);
        return keys.size();
    }

    public void increaseHotelScore(String hotelId) {
        redis.opsForZSet().incrementScore(LEADERBOARD, hotelId, 1);
    }

    public void decreaseHotelScore(String hotelId) {
        Double score = redis.opsForZSet().incrementScore(LEADERBOARD, hotelId, -1);
        if (score != null && score <= 0) redis.opsForZSet().remove(LEADERBOARD, hotelId);
    }

    public Set<String> topHotels(int limit) {
        return redis.opsForZSet().reverseRange(LEADERBOARD, 0, limit - 1);
    }

    /** Top khách sạn kèm điểm, thứ tự giảm dần (ZREVRANGE ... WITHSCORES). */
    public Map<String, Double> topHotelsWithScores(int limit) {
        Map<String, Double> out = new LinkedHashMap<>();
        Set<ZSetOperations.TypedTuple<String>> tuples = redis.opsForZSet().reverseRangeWithScores(LEADERBOARD, 0, limit - 1);
        if (tuples != null) {
            for (ZSetOperations.TypedTuple<String> t : tuples) out.put(t.getValue(), t.getScore());
        }
        return out;
    }

    public Double getHotelScore(String hotelId) {
        return redis.opsForZSet().score(LEADERBOARD, hotelId);
    }

    public Map<String, Double> allScores() {
        return topHotelsWithScores(10_000);
    }

    public void replaceLeaderboard(Map<String, Double> scores) {
        redis.delete(LEADERBOARD);
        scores.forEach((k, v) -> redis.opsForZSet().add(LEADERBOARD, k, v));
    }

    public void saveResetOtp(String email, String otp) {
        redis.opsForValue().set("otp:reset:" + email, otp, OTP_TTL);
        redis.delete("otp:reset:attempts:" + email);
    }

    public boolean verifyResetOtp(String email, String otp) {
        String attemptsKey = "otp:reset:attempts:" + email;
        Long attempts = redis.opsForValue().increment(attemptsKey);
        redis.expire(attemptsKey, OTP_TTL);
        String saved = redis.opsForValue().get("otp:reset:" + email);
        if (saved == null) return false;
        if (attempts != null && attempts > MAX_OTP_ATTEMPTS) {
            redis.delete("otp:reset:" + email); // quá số lần thử: hủy OTP
            return false;
        }
        if (saved.equals(otp)) {
            redis.delete(List.of("otp:reset:" + email, attemptsKey)); // OTP chỉ dùng một lần
            return true;
        }
        return false;
    }

    public void saveOtp(String email, String otp) {
        redis.opsForValue().set("otp:" + email, otp, OTP_TTL);
    }

    public boolean verifyOtp(String email, String otp) {
        String saved = redis.opsForValue().get("otp:" + email);
        if (saved != null && saved.equals(otp)) {
            redis.delete("otp:" + email);
            return true;
        }
        return false;
    }

    public Long ttlSeconds(String key) {
        return redis.getExpire(key, TimeUnit.SECONDS);
    }
}
