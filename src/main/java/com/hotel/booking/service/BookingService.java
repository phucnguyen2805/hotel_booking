package com.hotel.booking.service;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import com.hotel.booking.security.AuthUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.ConditionCheck;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.Delete;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.hotel.booking.common.DynamoUtils.n;
import static com.hotel.booking.common.DynamoUtils.s;
import static com.hotel.booking.common.DynamoUtils.str;

/**
 * Nghiệp vụ đặt phòng trên DynamoDB.
 *
 * Chống đặt trùng: mỗi đêm của một phòng là một item khóa
 *   PK = ROOMLOCK#{hotelId}#{roomId}, SK = NIGHT#{yyyy-MM-dd}
 * được ghi cùng transaction với booking, kèm điều kiện attribute_not_exists(PK).
 * Hai booking chồng lấn dù chỉ một đêm sẽ tranh cùng một item khóa, nên DynamoDB
 * chỉ cho một transaction thành công kể cả khi gửi đồng thời.
 * Hủy booking xóa các khóa đêm trong cùng transaction với việc đổi trạng thái.
 */
@Service
public class BookingService {
    private static final Logger log = LoggerFactory.getLogger(BookingService.class);
    public static final int MAX_NIGHTS = 30;
    public static final Set<String> PAYMENT_METHODS = Set.of("cash", "transfer", "card");
    public static final Set<String> STATUSES = Set.of("confirmed", "cancelled", "completed");
    /** Trạng thái thanh toán khi hủy booking đã thanh toán mô phỏng. */
    public static final String REFUND_PENDING = "refund_pending";
    static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final DynamoDbClient dynamoDbClient;
    private final RedisService redisService;
    private final AuditService auditService;

    public BookingService(DynamoDbClient dynamoDbClient, RedisService redisService, AuditService auditService) {
        this.dynamoDbClient = dynamoDbClient;
        this.redisService = redisService;
        this.auditService = auditService;
    }

    public Map<String, Object> createBooking(AuthUser actor, String requestedGuestId, String hotelId, String roomId,
                                             String checkIn, String checkOut, Integer guests) {
        if (requestedGuestId != null && !requestedGuestId.isBlank()
                && !requestedGuestId.equals(actor.userId())) {
            throw ApiException.forbidden("Không thể đặt phòng thay cho tài khoản khác");
        }
        String guestId = actor.userId();
        if (isBlank(hotelId) || isBlank(roomId)) {
            throw ApiException.badRequest("Thiếu mã khách sạn hoặc mã phòng");
        }
        Stay stay = parseStay(checkIn, checkOut);
        if (stay.in().isBefore(LocalDate.now(ZONE))) {
            throw ApiException.badRequest("Ngày nhận phòng không được ở trong quá khứ");
        }

        Map<String, AttributeValue> room = getItem(Tables.hotelPk(hotelId), Tables.roomSk(roomId))
                .orElseThrow(() -> ApiException.notFound("Không tìm thấy phòng " + roomId + " của khách sạn " + hotelId));
        if ("maintenance".equals(str(room, "status"))) {
            throw ApiException.conflict("Phòng đang bảo trì, tạm ngưng nhận đặt");
        }
        Map<String, AttributeValue> hotel = getItem(Tables.hotelPk(hotelId), "META")
                .orElseThrow(() -> ApiException.notFound("Không tìm thấy khách sạn " + hotelId));

        Long price = DynamoUtils.num(room, "price");
        if (price == null || price <= 0) {
            throw ApiException.conflict("Phòng chưa có giá hợp lệ");
        }
        Long maxGuest = DynamoUtils.num(room, "maxGuest");
        if (guests != null && (guests < 1 || (maxGuest != null && guests > maxGuest))) {
            throw ApiException.badRequest("Số khách phải từ 1 đến " + (maxGuest == null ? "?" : maxGuest));
        }
        long total = price * stay.nights().size(); // tổng tiền tính tại server, không tin số client gửi

        String bookingId = "B" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        String now = Instant.now().toString();

        Map<String, AttributeValue> booking = new HashMap<>();
        booking.put("PK", s(Tables.guestPk(guestId)));
        booking.put("SK", s(Tables.bookingSk(bookingId)));
        booking.put("entityType", s("BOOKING"));
        booking.put("bookingId", s(bookingId));
        booking.put("guestId", s(guestId));
        booking.put("hotelId", s(hotelId));
        booking.put("roomId", s(roomId));
        booking.put("hotelName", s(nz(str(hotel, "name"))));
        booking.put("roomType", s(nz(str(room, "type"))));
        booking.put("checkIn", s(stay.in().toString()));
        booking.put("checkOut", s(stay.out().toString()));
        booking.put("nights", n(stay.nights().size()));
        booking.put("pricePerNight", n(price));
        booking.put("total", n(total));
        if (guests != null) booking.put("guests", n(guests));
        booking.put("status", s("confirmed"));
        booking.put("paymentStatus", s("unpaid"));
        booking.put("createdAt", s(now));
        // GSI1 nạp chồng: truy vấn booking theo khách sạn và ngày nhận phòng (doanh thu theo tháng)
        booking.put("GSI1PK", s(Tables.hotelPk(hotelId)));
        booking.put("GSI1SK", s("CHECKIN#" + stay.in() + "#" + bookingId));

        List<TransactWriteItem> items = new ArrayList<>();
        // [0] Phòng phải còn tồn tại và không bảo trì tại thời điểm ghi
        items.add(TransactWriteItem.builder().conditionCheck(ConditionCheck.builder()
                .tableName(Tables.TABLE)
                .key(DynamoUtils.key(Tables.hotelPk(hotelId), Tables.roomSk(roomId)))
                .conditionExpression("attribute_exists(PK) AND (attribute_not_exists(#st) OR #st <> :maint)")
                .expressionAttributeNames(Map.of("#st", "status"))
                .expressionAttributeValues(Map.of(":maint", s("maintenance")))
                .build()).build());
        items.add(TransactWriteItem.builder().put(Put.builder()
                .tableName(Tables.TABLE).item(booking)
                .conditionExpression("attribute_not_exists(PK)")
                .build()).build());
        for (LocalDate night : stay.nights()) {
            items.add(TransactWriteItem.builder().put(Put.builder()
                    .tableName(Tables.TABLE)
                    .item(lockItem(hotelId, roomId, night, bookingId, guestId))
                    .conditionExpression("attribute_not_exists(PK)")
                    .build()).build());
        }

        try {
            dynamoDbClient.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(items).build());
        } catch (TransactionCanceledException e) {
            throw explainBookingConflict(e);
        }

        try {
            redisService.increaseHotelScore(hotelId);
        } catch (Exception e) {
            log.warn("Không cập nhật được leaderboard Redis: {}", e.getMessage());
        }

        Map<String, Object> res = new HashMap<>();
        res.put("message", "Đặt phòng thành công");
        res.put("bookingId", bookingId);
        res.put("total", total);
        res.put("nights", stay.nights().size());
        res.put("pricePerNight", price);
        res.put("status", "confirmed");
        res.put("paymentStatus", "unpaid");
        return res;
    }

    private static ApiException explainBookingConflict(TransactionCanceledException e) {
        List<CancellationReason> reasons = e.cancellationReasons();
        if (reasons != null && !reasons.isEmpty()) {
            if ("ConditionalCheckFailed".equals(reasons.get(0).code())) {
                return ApiException.conflict("Phòng không còn nhận đặt (đã bị xóa hoặc đang bảo trì)");
            }
            for (int i = 2; i < reasons.size(); i++) {
                if ("ConditionalCheckFailed".equals(reasons.get(i).code())) {
                    return ApiException.conflict("Phòng đã được đặt trong khoảng ngày này");
                }
            }
            for (CancellationReason r : reasons) {
                if ("TransactionConflict".equals(r.code())) {
                    return ApiException.conflict("Có giao dịch khác đang đặt phòng này, vui lòng thử lại");
                }
            }
        }
        return ApiException.conflict("Không thể đặt phòng, vui lòng thử lại");
    }

    public List<Map<String, String>> getBookingsByGuest(AuthUser actor, String guestId) {
        requireOwnerOrAdmin(actor, guestId);
        List<Map<String, AttributeValue>> items = DynamoUtils.queryAll(dynamoDbClient, QueryRequest.builder()
                .tableName(Tables.TABLE)
                .keyConditionExpression("PK = :pk AND begins_with(SK, :sk)")
                .expressionAttributeValues(Map.of(":pk", s(Tables.guestPk(guestId)), ":sk", s("BOOKING#")))
                .build());
        List<Map<String, String>> bookings = new ArrayList<>();
        for (Map<String, AttributeValue> item : items) bookings.add(toBookingView(item));
        bookings.sort(Comparator.comparing((Map<String, String> b) -> nz(b.get("createdAt"))).reversed());
        return bookings;
    }

    public List<Map<String, String>> getAllBookings() {
        List<Map<String, AttributeValue>> items = DynamoUtils.scanAll(dynamoDbClient, ScanRequest.builder()
                .tableName(Tables.TABLE)
                .filterExpression("begins_with(SK, :sk)")
                .expressionAttributeValues(Map.of(":sk", s("BOOKING#")))
                .build());
        List<Map<String, String>> bookings = new ArrayList<>();
        for (Map<String, AttributeValue> item : items) bookings.add(toBookingView(item));
        bookings.sort(Comparator.comparing((Map<String, String> b) -> nz(b.get("createdAt"))).reversed());
        return bookings;
    }

    public void cancelBooking(AuthUser actor, String guestId, String bookingId) {
        requireOwnerOrAdmin(actor, guestId);
        Map<String, AttributeValue> booking = loadBooking(guestId, bookingId);
        String status = str(booking, "status");
        if ("cancelled".equals(status)) {
            throw ApiException.conflict("Booking này đã bị hủy trước đó");
        }
        if (!"confirmed".equals(status)) {
            throw ApiException.conflict("Chỉ hủy được booking đang ở trạng thái confirmed (hiện tại: " + status + ")");
        }
        if (!actor.isAdmin()) {
            LocalDate in = LocalDate.parse(str(booking, "checkIn"));
            if (!in.isAfter(LocalDate.now(ZONE))) {
                throw ApiException.conflict("Đã đến ngày nhận phòng, vui lòng liên hệ khách sạn để hủy");
            }
        }
        cancelInTransaction(booking, guestId, bookingId, actor.userId());
        try {
            redisService.decreaseHotelScore(str(booking, "hotelId"));
        } catch (Exception e) {
            log.warn("Không cập nhật được leaderboard Redis: {}", e.getMessage());
        }
    }

    /** Đổi trạng thái booking sang cancelled và xóa khóa đêm trong cùng một transaction. */
    private void cancelInTransaction(Map<String, AttributeValue> booking, String guestId, String bookingId, String actorId) {
        // Booking đã thanh toán mô phỏng thì chuyển sang chờ hoàn tiền; điều kiện gắn với trạng thái thanh toán
        // đã đọc để một lần thanh toán xen giữa không bị bỏ sót.
        boolean paid = "paid".equals(str(booking, "paymentStatus"));
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":cancelled", s("cancelled"));
        values.put(":confirmed", s("confirmed"));
        values.put(":now", s(Instant.now().toString()));
        values.put(":by", s(actorId));
        values.put(":paid", s("paid"));
        String update = "SET #st = :cancelled, cancelledAt = :now, cancelledBy = :by";
        String condition;
        if (paid) {
            update += ", paymentStatus = :refund";
            values.put(":refund", s(REFUND_PENDING));
            condition = "#st = :confirmed AND paymentStatus = :paid";
        } else {
            condition = "#st = :confirmed AND (attribute_not_exists(paymentStatus) OR paymentStatus <> :paid)";
        }
        List<TransactWriteItem> items = new ArrayList<>();
        items.add(TransactWriteItem.builder().update(Update.builder()
                .tableName(Tables.TABLE)
                .key(DynamoUtils.key(Tables.guestPk(guestId), Tables.bookingSk(bookingId)))
                .updateExpression(update)
                .conditionExpression(condition)
                .expressionAttributeNames(Map.of("#st", "status"))
                .expressionAttributeValues(values)
                .build()).build());
        String hotelId = str(booking, "hotelId");
        String roomId = str(booking, "roomId");
        for (LocalDate night : nightsOf(booking)) {
            items.add(TransactWriteItem.builder().delete(Delete.builder()
                    .tableName(Tables.TABLE)
                    .key(DynamoUtils.key(Tables.roomLockPk(hotelId, roomId), Tables.nightSk(night.toString())))
                    // chỉ xóa khóa của chính booking này (dữ liệu cũ có thể chưa có khóa)
                    .conditionExpression("attribute_not_exists(PK) OR bookingId = :bid")
                    .expressionAttributeValues(Map.of(":bid", s(bookingId)))
                    .build()).build());
        }
        try {
            dynamoDbClient.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(items).build());
        } catch (TransactionCanceledException e) {
            throw ApiException.conflict("Trạng thái booking vừa thay đổi, vui lòng tải lại");
        }
    }

    public Map<String, Object> payBooking(AuthUser actor, String guestId, String bookingId, String paymentMethod) {
        requireOwnerOrAdmin(actor, guestId);
        String method = isBlank(paymentMethod) ? "cash" : paymentMethod.trim().toLowerCase();
        if (!PAYMENT_METHODS.contains(method)) {
            throw ApiException.badRequest("Phương thức thanh toán không hợp lệ (cash, transfer, card)");
        }
        String paidAt = Instant.now().toString();

        UpdateItemRequest request = UpdateItemRequest.builder()
                .tableName(Tables.TABLE)
                .key(DynamoUtils.key(Tables.guestPk(guestId), Tables.bookingSk(bookingId)))
                .updateExpression("SET paymentStatus = :paid, paymentMethod = :method, paidAt = :paidAt")
                .conditionExpression("attribute_exists(PK) AND #st = :confirmed "
                        + "AND (attribute_not_exists(paymentStatus) OR paymentStatus <> :paid)")
                .expressionAttributeNames(Map.of("#st", "status"))
                .expressionAttributeValues(Map.of(
                        ":paid", s("paid"),
                        ":method", s(method),
                        ":paidAt", s(paidAt),
                        ":confirmed", s("confirmed")))
                .build();
        try {
            dynamoDbClient.updateItem(request);
        } catch (ConditionalCheckFailedException e) {
            Map<String, AttributeValue> b = loadBooking(guestId, bookingId); // 404 nếu không tồn tại
            if ("paid".equals(str(b, "paymentStatus"))) {
                throw ApiException.conflict("Booking đã được thanh toán trước đó");
            }
            throw ApiException.conflict("Chỉ thanh toán được booking đang confirmed (hiện tại: " + str(b, "status") + ")");
        }
        Map<String, Object> res = new HashMap<>();
        res.put("message", "Thanh toán thành công");
        res.put("bookingId", bookingId);
        res.put("paymentStatus", "paid");
        res.put("paymentMethod", method);
        res.put("paidAt", paidAt);
        return res;
    }

    public void adminUpdateBookingStatus(AuthUser admin, String guestId, String bookingId, String newStatus) {
        if (newStatus == null || !STATUSES.contains(newStatus)) {
            throw ApiException.badRequest("Trạng thái không hợp lệ (confirmed, cancelled, completed)");
        }
        Map<String, AttributeValue> booking = loadBooking(guestId, bookingId);
        String current = str(booking, "status");
        if (newStatus.equals(current)) return;

        switch (current + "->" + newStatus) {
            case "confirmed->cancelled" -> {
                cancelInTransaction(booking, guestId, bookingId, admin.userId());
                try {
                    redisService.decreaseHotelScore(str(booking, "hotelId"));
                } catch (Exception ignored) {
                }
            }
            case "confirmed->completed" -> {
                try {
                    dynamoDbClient.updateItem(UpdateItemRequest.builder()
                            .tableName(Tables.TABLE)
                            .key(DynamoUtils.key(Tables.guestPk(guestId), Tables.bookingSk(bookingId)))
                            .updateExpression("SET #st = :completed, completedAt = :now")
                            .conditionExpression("#st = :confirmed")
                            .expressionAttributeNames(Map.of("#st", "status"))
                            .expressionAttributeValues(Map.of(":completed", s("completed"),
                                    ":confirmed", s("confirmed"), ":now", s(Instant.now().toString())))
                            .build());
                } catch (ConditionalCheckFailedException e) {
                    throw ApiException.conflict("Trạng thái booking vừa thay đổi, vui lòng tải lại");
                }
            }
            case "cancelled->confirmed" -> reconfirm(booking, guestId, bookingId);
            default -> throw ApiException.conflict("Không cho phép chuyển trạng thái từ " + current + " sang " + newStatus);
        }
        auditService.log(admin.userId(), "BOOKING_STATUS",
                "Booking " + bookingId + " của " + guestId + ": " + current + " -> " + newStatus);
    }

    /** Khôi phục booking đã hủy: phải giành lại đủ khóa đêm, nếu phòng đã có người khác đặt thì từ chối. */
    private void reconfirm(Map<String, AttributeValue> booking, String guestId, String bookingId) {
        String hotelId = str(booking, "hotelId");
        String roomId = str(booking, "roomId");
        List<TransactWriteItem> items = new ArrayList<>();
        items.add(TransactWriteItem.builder().update(Update.builder()
                .tableName(Tables.TABLE)
                .key(DynamoUtils.key(Tables.guestPk(guestId), Tables.bookingSk(bookingId)))
                .updateExpression(REFUND_PENDING.equals(str(booking, "paymentStatus"))
                        ? "SET #st = :confirmed, paymentStatus = :paid REMOVE cancelledAt, cancelledBy"
                        : "SET #st = :confirmed REMOVE cancelledAt, cancelledBy")
                .conditionExpression("#st = :cancelled")
                .expressionAttributeNames(Map.of("#st", "status"))
                .expressionAttributeValues(REFUND_PENDING.equals(str(booking, "paymentStatus"))
                        ? Map.of(":confirmed", s("confirmed"), ":cancelled", s("cancelled"), ":paid", s("paid"))
                        : Map.of(":confirmed", s("confirmed"), ":cancelled", s("cancelled")))
                .build()).build());
        for (LocalDate night : nightsOf(booking)) {
            items.add(TransactWriteItem.builder().put(Put.builder()
                    .tableName(Tables.TABLE)
                    .item(lockItem(hotelId, roomId, night, bookingId, guestId))
                    .conditionExpression("attribute_not_exists(PK)")
                    .build()).build());
        }
        try {
            dynamoDbClient.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(items).build());
        } catch (TransactionCanceledException e) {
            throw ApiException.conflict("Không thể khôi phục: phòng đã có booking khác trong khoảng ngày này");
        }
        try {
            redisService.increaseHotelScore(hotelId);
        } catch (Exception ignored) {
        }
    }

    /** Phòng trống trong [checkIn, checkOut): không có khóa đêm nào trong khoảng (Query SK BETWEEN). */
    public boolean isRoomFree(String hotelId, String roomId, LocalDate in, LocalDate out) {
        var resp = dynamoDbClient.query(QueryRequest.builder()
                .tableName(Tables.TABLE)
                .keyConditionExpression("PK = :pk AND SK BETWEEN :from AND :to")
                .expressionAttributeValues(Map.of(
                        ":pk", s(Tables.roomLockPk(hotelId, roomId)),
                        ":from", s(Tables.nightSk(in.toString())),
                        ":to", s(Tables.nightSk(out.minusDays(1).toString()))))
                .limit(1)
                .build());
        return resp.items().isEmpty();
    }

    /** Có khóa đêm từ hôm nay trở đi (booking hiện tại/tương lai) cho phòng này hay không. */
    public boolean hasUpcomingLocks(String hotelId, String roomId) {
        var resp = dynamoDbClient.query(QueryRequest.builder()
                .tableName(Tables.TABLE)
                .keyConditionExpression("PK = :pk AND SK >= :from")
                .expressionAttributeValues(Map.of(
                        ":pk", s(Tables.roomLockPk(hotelId, roomId)),
                        ":from", s(Tables.nightSk(LocalDate.now(ZONE).toString()))))
                .limit(1)
                .build());
        return !resp.items().isEmpty();
    }

    record Stay(LocalDate in, LocalDate out, List<LocalDate> nights) {
    }

    static Stay parseStay(String checkIn, String checkOut) {
        LocalDate in;
        LocalDate out;
        try {
            in = LocalDate.parse(checkIn);
            out = LocalDate.parse(checkOut);
        } catch (DateTimeParseException | NullPointerException e) {
            throw ApiException.badRequest("Ngày không hợp lệ, định dạng yyyy-MM-dd");
        }
        if (!out.isAfter(in)) {
            throw ApiException.badRequest("Ngày trả phòng phải sau ngày nhận phòng");
        }
        long nights = ChronoUnit.DAYS.between(in, out);
        if (nights > MAX_NIGHTS) {
            throw ApiException.badRequest("Mỗi booking tối đa " + MAX_NIGHTS + " đêm");
        }
        List<LocalDate> list = new ArrayList<>();
        for (LocalDate d = in; d.isBefore(out); d = d.plusDays(1)) list.add(d);
        return new Stay(in, out, list);
    }

    static List<LocalDate> nightsOf(Map<String, AttributeValue> booking) {
        LocalDate in = LocalDate.parse(str(booking, "checkIn"));
        LocalDate out = LocalDate.parse(str(booking, "checkOut"));
        List<LocalDate> list = new ArrayList<>();
        // Transaction DynamoDB tối đa 100 item: 1 item booking + tối đa 99 khóa đêm
        for (LocalDate d = in; d.isBefore(out) && list.size() < 99; d = d.plusDays(1)) list.add(d);
        return list;
    }

    static Map<String, AttributeValue> lockItem(String hotelId, String roomId, LocalDate night, String bookingId, String guestId) {
        Map<String, AttributeValue> lock = new HashMap<>();
        lock.put("PK", s(Tables.roomLockPk(hotelId, roomId)));
        lock.put("SK", s(Tables.nightSk(night.toString())));
        lock.put("entityType", s("ROOMLOCK"));
        lock.put("bookingId", s(bookingId));
        lock.put("guestId", s(guestId));
        lock.put("hotelId", s(hotelId));
        lock.put("roomId", s(roomId));
        return lock;
    }

    private Map<String, AttributeValue> loadBooking(String guestId, String bookingId) {
        return getItem(Tables.guestPk(guestId), Tables.bookingSk(bookingId))
                .orElseThrow(() -> ApiException.notFound("Không tìm thấy booking " + bookingId));
    }

    private java.util.Optional<Map<String, AttributeValue>> getItem(String pk, String sk) {
        GetItemResponse r = dynamoDbClient.getItem(GetItemRequest.builder()
                .tableName(Tables.TABLE).key(DynamoUtils.key(pk, sk)).consistentRead(true).build());
        return r.hasItem() ? java.util.Optional.of(r.item()) : java.util.Optional.empty();
    }

    static void requireOwnerOrAdmin(AuthUser actor, String guestId) {
        if (isBlank(guestId)) throw ApiException.badRequest("Thiếu mã khách hàng");
        if (!actor.isAdmin() && !actor.userId().equals(guestId)) {
            throw ApiException.forbidden("Bạn chỉ được thao tác trên booking của chính mình");
        }
    }

    static Map<String, String> toBookingView(Map<String, AttributeValue> item) {
        Map<String, String> b = DynamoUtils.toStringMap(item);
        String sk = str(item, "SK");
        if (sk != null && sk.startsWith("BOOKING#")) b.put("bookingId", sk.substring("BOOKING#".length()));
        String pk = str(item, "PK");
        if (pk != null && pk.startsWith("GUEST#")) b.put("guestId", pk.substring("GUEST#".length()));
        b.putIfAbsent("paymentStatus", "unpaid");
        return b;
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }

    private static String nz(String v) {
        return v == null ? "" : v;
    }
}
