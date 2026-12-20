package com.hotel.booking.service;

import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class DashboardService {
    private final DynamoDbClient dynamoDbClient;

    public DashboardService(DynamoDbClient dynamoDbClient) {
        this.dynamoDbClient = dynamoDbClient;
    }

    /** Tổng quan cho ADMIN (quyền đã được AuthInterceptor kiểm tra). Scan có phân trang toàn bảng. */
    public Map<String, Object> overview() {
        int hotels = 0, rooms = 0, users = 0;
        int bookings = 0, cancelled = 0, paid = 0, todayBookings = 0;
        long revenue = 0;
        // Số liệu tháng tính theo tháng nhận phòng hiện tại, bỏ booking đã hủy (cùng định nghĩa /admin/revenue)
        int monthBookings = 0;
        long monthRevenue = 0, monthPaidRevenue = 0;
        String today = LocalDate.now().toString();
        Map<String, Long> monthlyRevenue = new LinkedHashMap<>();
        YearMonth now = YearMonth.now();
        String currentMonth = now.toString();
        for (int i = 5; i >= 0; i--) {
            monthlyRevenue.put(now.minusMonths(i).toString(), 0L);
        }

        for (Map<String, AttributeValue> item : com.hotel.booking.common.DynamoUtils.scanAll(dynamoDbClient,
                ScanRequest.builder().tableName(com.hotel.booking.config.Tables.TABLE).build())) {
            String pk = s(item, "PK");
            String sk = s(item, "SK");
            if (pk == null || sk == null) continue;

            if (pk.startsWith("HOTEL#") && sk.equals("META")) hotels++;
            if (pk.startsWith("HOTEL#") && sk.startsWith("ROOM#")) rooms++;
            if (pk.startsWith("USER#") && sk.equals("META")) users++;

            if (sk.startsWith("BOOKING#")) {
                String status = s(item, "status");
                if ("cancelled".equals(status)) {
                    cancelled++;
                    continue;
                }
                bookings++;
                if ("paid".equals(s(item, "paymentStatus"))) paid++;
                String checkIn = s(item, "checkIn");
                if (today.equals(checkIn)) todayBookings++;
                long total = 0;
                if (item.get("total") != null && item.get("total").n() != null) {
                    total = Long.parseLong(item.get("total").n());
                    revenue += total;
                }
                if (checkIn != null && checkIn.length() >= 7) {
                    String ym = checkIn.substring(0, 7);
                    if (monthlyRevenue.containsKey(ym)) {
                        monthlyRevenue.put(ym, monthlyRevenue.get(ym) + total);
                    }
                    if (currentMonth.equals(ym)) {
                        monthBookings++;
                        monthRevenue += total;
                        if ("paid".equals(s(item, "paymentStatus"))) monthPaidRevenue += total;
                    }
                }
            }
        }

        List<Map<String, Object>> monthly = new ArrayList<>();
        monthlyRevenue.forEach((k, v) -> {
            Map<String, Object> row = new HashMap<>();
            row.put("month", k);
            row.put("revenue", v);
            monthly.add(row);
        });

        Map<String, Object> result = new HashMap<>();
        result.put("hotels", hotels);
        result.put("rooms", rooms);
        result.put("users", users);
        result.put("bookings", bookings);
        result.put("cancelled", cancelled);
        result.put("paid", paid);
        result.put("todayBookings", todayBookings);
        result.put("revenue", revenue);
        result.put("monthlyRevenue", monthly);
        result.put("month", currentMonth);
        result.put("monthBookings", monthBookings);
        result.put("monthRevenue", monthRevenue);
        result.put("monthPaidRevenue", monthPaidRevenue);
        result.put("notifications", List.of(
                Map.of("type", "info", "text", "Có " + todayBookings + " booking nhận phòng hôm nay"),
                Map.of("type", "warn", "text", "Có " + cancelled + " booking đã hủy")
        ));
        return result;
    }

    private String s(Map<String, AttributeValue> item, String key) {
        AttributeValue v = item.get(key);
        return v == null || v.s() == null ? null : v.s();
    }
}
