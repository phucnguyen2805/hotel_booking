package com.hotel.booking.service;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.hotel.booking.common.DynamoUtils.s;
import static com.hotel.booking.common.DynamoUtils.str;

/**
 * Doanh thu theo khách sạn và tháng.
 * Có hotelId: Query GSI1 (GSI1PK = HOTEL#{id}, GSI1SK BETWEEN CHECKIN#{ngày đầu} AND CHECKIN#{ngày cuối}~),
 * chỉ đọc đúng các booking của khách sạn trong tháng.
 * Không có hotelId: Scan có phân trang, lọc booking theo khoảng ngày nhận phòng.
 */
@Service
public class RevenueService {
    private final DynamoDbClient dynamoDbClient;

    public RevenueService(DynamoDbClient dynamoDbClient) {
        this.dynamoDbClient = dynamoDbClient;
    }

    public Map<String, Object> getRevenue(String hotelId, String month) {
        YearMonth yearMonth;
        try {
            yearMonth = YearMonth.parse(month);
        } catch (DateTimeParseException | NullPointerException e) {
            throw ApiException.badRequest("Tháng không hợp lệ, định dạng yyyy-MM");
        }
        LocalDate startDate = yearMonth.atDay(1);
        LocalDate lastDate = yearMonth.atEndOfMonth();

        List<Map<String, AttributeValue>> bookings;
        String source;
        if (hotelId != null && !hotelId.isBlank()) {
            bookings = DynamoUtils.queryAll(dynamoDbClient, QueryRequest.builder()
                    .tableName(Tables.TABLE)
                    .indexName(Tables.GSI1)
                    .keyConditionExpression("GSI1PK = :h AND GSI1SK BETWEEN :from AND :to")
                    .expressionAttributeValues(Map.of(
                            ":h", s(Tables.hotelPk(hotelId)),
                            ":from", s("CHECKIN#" + startDate),
                            ":to", s("CHECKIN#" + lastDate + "~")))
                    .build());
            source = "GSI1 Query";
        } else {
            bookings = DynamoUtils.scanAll(dynamoDbClient, ScanRequest.builder()
                    .tableName(Tables.TABLE)
                    .filterExpression("begins_with(SK, :b) AND checkIn BETWEEN :from AND :to")
                    .expressionAttributeValues(Map.of(":b", s("BOOKING#"),
                            ":from", s(startDate.toString()), ":to", s(lastDate.toString())))
                    .build());
            source = "Scan";
        }

        int totalBookings = 0, paidBookings = 0, cancelledBookings = 0;
        long totalRevenue = 0, paidRevenue = 0;
        Map<String, Long> dailyRevenue = new LinkedHashMap<>();
        Map<String, Integer> dailyBookings = new LinkedHashMap<>();
        for (int d = 1; d <= yearMonth.lengthOfMonth(); d++) {
            String key = yearMonth.atDay(d).toString();
            dailyRevenue.put(key, 0L);
            dailyBookings.put(key, 0);
        }

        for (Map<String, AttributeValue> item : bookings) {
            String checkIn = str(item, "checkIn");
            if (checkIn == null || !dailyRevenue.containsKey(checkIn)) continue;
            if ("cancelled".equals(str(item, "status"))) {
                cancelledBookings++;
                continue;
            }
            totalBookings++;
            Long amount = DynamoUtils.num(item, "total");
            long a = amount == null ? 0 : amount;
            totalRevenue += a;
            dailyRevenue.merge(checkIn, a, Long::sum);
            dailyBookings.merge(checkIn, 1, Integer::sum);
            if ("paid".equals(str(item, "paymentStatus"))) {
                paidBookings++;
                paidRevenue += a;
            }
        }

        List<Map<String, Object>> daily = new ArrayList<>();
        for (String day : dailyRevenue.keySet()) {
            Map<String, Object> row = new HashMap<>();
            row.put("date", day);
            row.put("revenue", dailyRevenue.get(day));
            row.put("bookings", dailyBookings.get(day));
            daily.add(row);
        }

        Map<String, Object> result = new HashMap<>();
        result.put("hotelId", hotelId);
        result.put("month", month);
        result.put("totalBookings", totalBookings);
        result.put("totalRevenue", totalRevenue);
        result.put("paidBookings", paidBookings);
        result.put("paidRevenue", paidRevenue);
        result.put("cancelledBookings", cancelledBookings);
        result.put("daily", daily);
        result.put("source", source);
        return result;
    }
}
