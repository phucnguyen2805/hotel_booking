package com.hotel.booking.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanResponse;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * BUG-019: thẻ "Booking tháng" và "Doanh thu tháng" trên dashboard từng hiển thị số liệu toàn thời gian.
 * Số liệu tháng phải tính theo tháng nhận phòng hiện tại, bỏ booking đã hủy (cùng định nghĩa với /admin/revenue).
 */
class DashboardServiceTest {
    private static Map<String, AttributeValue> booking(String id, String checkIn, long total, String status, String payment) {
        return Map.of(
                "PK", AttributeValue.fromS("GUEST#U1"),
                "SK", AttributeValue.fromS("BOOKING#" + id),
                "checkIn", AttributeValue.fromS(checkIn),
                "total", AttributeValue.fromN(String.valueOf(total)),
                "status", AttributeValue.fromS(status),
                "paymentStatus", AttributeValue.fromS(payment));
    }

    @Test
    @DisplayName("BUG-019: số liệu tháng chỉ gồm booking nhận phòng trong tháng hiện tại, không gồm booking đã hủy")
    void monthFiguresUseCurrentCheckInMonthOnly() {
        LocalDate thisMonth = LocalDate.now().withDayOfMonth(1);
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.scan(any(ScanRequest.class))).thenReturn(ScanResponse.builder().items(List.of(
                Map.of("PK", AttributeValue.fromS("HOTEL#H1"), "SK", AttributeValue.fromS("META")),
                booking("B1", thisMonth.toString(), 1_000_000, "confirmed", "paid"),
                booking("B2", thisMonth.plusDays(1).toString(), 500_000, "confirmed", "unpaid"),
                booking("B3", thisMonth.plusDays(2).toString(), 700_000, "cancelled", "unpaid"),
                booking("B4", thisMonth.minusMonths(1).toString(), 2_000_000, "confirmed", "paid"),
                booking("B5", thisMonth.plusYears(1).toString(), 3_000_000, "confirmed", "unpaid")
        )).build());

        Map<String, Object> r = new DashboardService(client).overview();

        assertEquals(2, ((Number) r.get("monthBookings")).intValue());
        assertEquals(1_500_000L, ((Number) r.get("monthRevenue")).longValue());
        assertEquals(1_000_000L, ((Number) r.get("monthPaidRevenue")).longValue());
        assertEquals(thisMonth.toString().substring(0, 7), r.get("month"));
        // Số liệu toàn thời gian giữ nguyên để tương thích
        assertEquals(4, ((Number) r.get("bookings")).intValue());
        assertEquals(6_500_000L, ((Number) r.get("revenue")).longValue());
        assertEquals(1, ((Number) r.get("cancelled")).intValue());
        assertEquals(1, ((Number) r.get("hotels")).intValue());
    }
}
