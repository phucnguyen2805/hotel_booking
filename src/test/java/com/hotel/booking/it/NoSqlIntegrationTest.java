package com.hotel.booking.it;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hotel.booking.common.DynamoUtils;
import com.hotel.booking.config.Tables;
import org.bson.Document;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Kiểm thử tích hợp end-to-end qua HTTP trên CSDL thật, tách biệt với dữ liệu demo:
 * DynamoDB Local cổng 8001 (in-memory), MongoDB database hotel_booking_it, Redis database 1.
 * Chạy: docker compose --profile test up -d dynamodb-test mongo redis ; mvn test -Dit=true
 */
@EnabledIfSystemProperty(named = "it", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.dynamodb.endpoint=http://localhost:8001",
        "spring.mongodb.uri=mongodb://localhost:27018/hotel_booking_it",
        "spring.data.redis.database=1",
        "app.auth.secret=integration-test-secret-0123456789abcdefgh",
        "app.bootstrap.admin.email=it-admin@example.test",
        "app.bootstrap.admin.password=ItAdmin#2026",
        "app.bootstrap.admin.name=IT Admin",
        "app.backup.dir=target/it-backups",
        "app.otp.expose-in-response=true"})
class NoSqlIntegrationTest {
    @Value("${local.server.port}")
    int port;
    @Autowired
    DynamoDbClient dynamo;
    @Autowired
    MongoTemplate mongo;
    @Autowired
    StringRedisTemplate redis;

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();
    private String adminToken;
    private final String run = Long.toString(System.nanoTime(), 36);

    record Res(int status, String body) {
        Map<String, Object> map() {
            try {
                return new ObjectMapper().readValue(body, new TypeReference<>() { });
            } catch (Exception e) {
                throw new AssertionError("Không phải JSON object: " + body);
            }
        }

        List<Map<String, Object>> list() {
            try {
                return new ObjectMapper().readValue(body, new TypeReference<>() { });
            } catch (Exception e) {
                throw new AssertionError("Không phải JSON array: " + body);
            }
        }
    }

    @BeforeAll
    void setUp() throws Exception {
        adminToken = (String) login("it-admin@example.test", "ItAdmin#2026").get("token");
        assertNotNull(adminToken);
    }

    @Test
    @DisplayName("TC-035/037 + BUG-002: đăng ký lưu hash BCrypt, đăng nhập trả token, /auth/me")
    void registerStoresBcryptHash() throws Exception {
        String email = "reg" + run + "@example.test";
        Res r = post("/auth/register", Map.of("name", "Khách IT", "email", email, "password", "Khach#2026"), null);
        assertEquals(200, r.status(), r.body());
        String userId = (String) r.map().get("userId");

        Map<String, AttributeValue> item = get("USER#" + userId, "META");
        assertNull(item.get("password"), "không còn thuộc tính password dạng rõ");
        assertTrue(item.get("passwordHash").s().startsWith("$2"), "hash BCrypt");
        assertNotNull(get("EMAIL#" + email, "META"), "item ràng buộc email duy nhất");

        Map<String, Object> login = login(email, "Khach#2026");
        Res me = getReq("/auth/me", (String) login.get("token"));
        assertEquals(200, me.status());
        assertEquals(userId, me.map().get("userId"));
        assertFalse(r.body().contains("Khach#2026") || login.toString().contains("passwordHash"));
    }

    @Test
    @DisplayName("TC-036 + BUG-009: email trùng (khác hoa thường) bị từ chối 409")
    void duplicateEmailRejected() throws Exception {
        String email = "dup" + run + "@example.test";
        assertEquals(200, post("/auth/register", Map.of("name", "A", "email", email, "password", "Passw0rd!"), null).status());
        Res r = post("/auth/register", Map.of("name", "B", "email", email.toUpperCase(), "password", "Passw0rd!"), null);
        assertEquals(409, r.status(), r.body());
    }

    @Test
    @DisplayName("TC-038: sai mật khẩu 401; email sai định dạng 400")
    void wrongPassword() throws Exception {
        String email = "wp" + run + "@example.test";
        register(email, "Right#2026");
        assertEquals(401, post("/auth/login", Map.of("email", email, "password", "Wrong#2026"), null).status());
        assertEquals(400, post("/auth/register", Map.of("name", "x", "email", "khong-phai-email", "password", "Passw0rd!"), null).status());
        assertEquals(400, post("/auth/register", Map.of("name", "x", "email", "s" + email, "password", "123"), null).status());
    }

    @Test
    @DisplayName("TC-039/055: khóa tài khoản chặn đăng nhập và vô hiệu token đang dùng; mở khóa dùng lại được")
    void lockAndUnlock() throws Exception {
        String email = "lock" + run + "@example.test";
        String uid = register(email, "Lock#2026");
        String token = (String) login(email, "Lock#2026").get("token");

        assertEquals(200, put("/admin/users/" + uid + "/status?status=locked", null, adminToken).status());
        assertEquals("locked", get("USER#" + uid, "META").get("status").s());
        assertEquals(403, post("/auth/login", Map.of("email", email, "password", "Lock#2026"), null).status());
        assertEquals(403, getReq("/bookings/guest/" + uid, token).status(), "token cũ bị chặn ngay");

        assertEquals(200, put("/admin/users/" + uid + "/status?status=active", null, adminToken).status());
        assertEquals(200, post("/auth/login", Map.of("email", email, "password", "Lock#2026"), null).status());
    }

    @Test
    @DisplayName("FR-026/027: đổi vai trò có hiệu lực ngay; admin không tự khóa/hạ quyền; reset mật khẩu lưu hash")
    void roleAndAdminReset() throws Exception {
        String email = "role" + run + "@example.test";
        String uid = register(email, "Role#2026");
        String token = (String) login(email, "Role#2026").get("token");
        assertEquals(403, getReq("/admin/users", token).status());
        assertEquals(200, put("/admin/users/" + uid + "/role?role=ADMIN", null, adminToken).status());
        assertEquals(200, getReq("/admin/users", token).status(), "vai trò đọc từ CSDL, không cần đăng nhập lại");
        assertEquals(200, put("/admin/users/" + uid + "/role?role=CUSTOMER", null, adminToken).status());
        assertEquals(403, getReq("/admin/users", token).status());

        String adminId = (String) login("it-admin@example.test", "ItAdmin#2026").get("userId");
        assertEquals(400, put("/admin/users/" + adminId + "/status?status=locked", null, adminToken).status());
        assertEquals(400, put("/admin/users/" + adminId + "/role?role=CUSTOMER", null, adminToken).status());

        assertEquals(200, put("/admin/users/" + uid + "/reset-password", Map.of("newPassword", "NewRole#2026"), adminToken).status());
        assertEquals(401, post("/auth/login", Map.of("email", email, "password", "Role#2026"), null).status());
        assertEquals(200, post("/auth/login", Map.of("email", email, "password", "NewRole#2026"), null).status());
        assertTrue(get("USER#" + uid, "META").get("passwordHash").s().startsWith("$2"));
    }

    @Test
    @DisplayName("BUG-002: tài khoản cũ lưu mật khẩu dạng rõ được nâng cấp sang hash khi đăng nhập")
    void legacyPlaintextUpgradedOnLogin() throws Exception {
        String uid = "L" + run;
        String email = "legacy" + run + "@example.test";
        dynamo.putItem(PutItemRequest.builder().tableName(Tables.TABLE).item(Map.of(
                "PK", s("USER#" + uid), "SK", s("META"), "name", s("Legacy"), "email", s(email),
                "password", s("legacy-pass"), "role", s("CUSTOMER"))).build());
        assertEquals(200, post("/auth/login", Map.of("email", email, "password", "legacy-pass"), null).status());
        Map<String, AttributeValue> after = get("USER#" + uid, "META");
        assertNull(after.get("password"));
        assertTrue(after.get("passwordHash").s().startsWith("$2"));
        assertEquals(uid, get("EMAIL#" + email, "META").get("userId").s());
        assertEquals(200, post("/auth/login", Map.of("email", email, "password", "legacy-pass"), null).status());
    }

    @Test
    @DisplayName("FR-038 + Redis: quên mật khẩu bằng OTP (TTL 5 phút, dùng một lần)")
    void forgotPasswordWithOtp() throws Exception {
        String email = "otp" + run + "@example.test";
        register(email, "Old#20260");
        Res r = post("/auth/forgot-password", Map.of("email", email), null);
        assertEquals(200, r.status());
        String otp = (String) r.map().get("otp");
        Long ttl = redis.getExpire("otp:reset:" + email);
        assertTrue(ttl != null && ttl > 0 && ttl <= 300, "TTL OTP " + ttl);

        assertEquals(400, post("/auth/reset-password", Map.of("email", email, "otp", "000000".equals(otp) ? "111111" : "000000", "newPassword", "New#20260"), null).status());
        assertEquals(200, post("/auth/reset-password", Map.of("email", email, "otp", otp, "newPassword", "New#20260"), null).status());
        assertNull(redis.opsForValue().get("otp:reset:" + email), "OTP bị xóa sau khi dùng");
        assertEquals(400, post("/auth/reset-password", Map.of("email", email, "otp", otp, "newPassword", "Again#2026"), null).status());
        assertEquals(401, post("/auth/login", Map.of("email", email, "password", "Old#20260"), null).status());
        assertEquals(200, post("/auth/login", Map.of("email", email, "password", "New#20260"), null).status());
    }

    @Test
    @DisplayName("TC-052/057 + BUG-003/004: ma trận phân quyền 401/403")
    void authorizationMatrix() throws Exception {
        String email = "authz" + run + "@example.test";
        String uid = register(email, "Authz#2026");
        String customer = (String) login(email, "Authz#2026").get("token");
        String forgedLegacy = Base64.getEncoder().encodeToString("A001:ADMIN:1700000000000".getBytes());

        assertEquals(401, getReq("/bookings", null).status());
        assertEquals(401, getReq("/bookings", forgedLegacy).status(), "token Base64 kiểu cũ bị từ chối");
        assertEquals(403, getReq("/bookings", customer).status());
        assertEquals(200, getReq("/bookings", adminToken).status());
        assertEquals(401, put("/bookings/BX/status?guestId=" + uid + "&status=completed", null, null).status());
        assertEquals(403, put("/bookings/BX/status?guestId=" + uid + "&status=completed", null, customer).status());
        assertEquals(403, post("/admin/seed", Map.of(), customer).status());
        assertEquals(401, getReq("/admin/audit?userId=A001", null).status(), "userId trên URL không còn cấp quyền");
        assertEquals(403, getReq("/admin/users?userId=A001", customer).status());
        assertEquals(403, postMultipart("/admin/upload-image", "a.png", "image/png", new byte[]{1, 2}, customer).status());
        assertEquals(403, getReq("/bookings/guest/SOMEONE_ELSE", customer).status());
        assertEquals(401, post("/bookings", Map.of("hotelId", "H", "roomId", "R"), null).status());
        assertEquals(200, getReq("/hotels", null).status(), "API công khai vẫn mở");
    }

    @Test
    @DisplayName("TC-043 + BUG-010: tổng tiền tính tại server, khóa đêm được tạo, leaderboard tăng")
    void bookingTotalComputedOnServer() throws Exception {
        String h = hotel("HT" + run + "A", "Đà Nẵng");
        room(h, "R1", 800_000, 2);
        String email = "book" + run + "@example.test";
        String uid = register(email, "Book#2026");
        String token = (String) login(email, "Book#2026").get("token");
        LocalDate in = LocalDate.now().plusDays(20);

        Res r = post("/bookings", Map.of("guestId", uid, "hotelId", h, "roomId", "R1",
                "checkIn", in.toString(), "checkOut", in.plusDays(3).toString(), "total", 1, "guests", 2), token);
        assertEquals(200, r.status(), r.body());
        String bid = (String) r.map().get("bookingId");
        assertEquals(2_400_000, ((Number) r.map().get("total")).intValue());

        Map<String, AttributeValue> b = get("GUEST#" + uid, "BOOKING#" + bid);
        assertEquals("2400000", b.get("total").n());
        assertEquals("confirmed", b.get("status").s());
        assertEquals("unpaid", b.get("paymentStatus").s());
        assertEquals("HOTEL#" + h, b.get("GSI1PK").s());
        assertEquals(3, locks(h, "R1").size());
        assertEquals("available", get("HOTEL#" + h, "ROOM#R1").get("status").s(), "không còn cờ booked toàn cục");
        assertEquals(1.0, redis.opsForZSet().score("leaderboard:hotels", h));
    }

    @Test
    @DisplayName("TC-008/044 + BUG-005: chặn ngày chồng lấn; cho phép khoảng liền kề và khoảng sau đó")
    void overlapRules() throws Exception {
        String h = hotel("HT" + run + "B", "Hà Nội");
        room(h, "R1", 500_000, 2);
        String token = customerToken("ov");
        LocalDate d = LocalDate.now().plusDays(30);
        assertEquals(200, book(token, h, "R1", d, d.plusDays(3)).status());                     // 30..33
        assertEquals(409, book(token, h, "R1", d.plusDays(2), d.plusDays(4)).status());        // chồng 1 đêm
        assertEquals(409, book(token, h, "R1", d.minusDays(1), d.plusDays(1)).status());       // chồng đêm đầu
        assertEquals(409, book(token, h, "R1", d.plusDays(1), d.plusDays(2)).status());        // nằm trong
        assertEquals(200, book(token, h, "R1", d.plusDays(3), d.plusDays(5)).status(), "trả phòng ngày 33, nhận ngày 33");
        assertEquals(200, book(token, h, "R1", d.minusDays(2), d).status(), "liền kề phía trước");
        assertEquals(200, book(token, h, "R1", d.plusDays(10), d.plusDays(12)).status(), "B8: khoảng không trùng phải đặt được");
        assertEquals(400, book(token, h, "R1", d.plusDays(40), d.plusDays(40)).status());
        assertEquals(400, book(token, h, "R1", LocalDate.now().minusDays(1), LocalDate.now().plusDays(1)).status());
        assertEquals(404, book(token, h, "KHONG_CO", d, d.plusDays(1)).status());
    }

    @Test
    @DisplayName("TC-044: 10 yêu cầu đặt đồng thời cùng phòng/ngày: đúng 1 thành công")
    void concurrentBookingsOnlyOneWins() throws Exception {
        String h = hotel("HT" + run + "C", "Huế");
        room(h, "R1", 600_000, 2);
        LocalDate d = LocalDate.now().plusDays(50);
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < 10; i++) tokens.add(customerToken("cc" + i));

        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger(), conflict = new AtomicInteger(), other = new AtomicInteger();
        List<Future<?>> fs = new ArrayList<>();
        for (String t : tokens) {
            fs.add(pool.submit(() -> {
                start.await();
                int st = book(t, h, "R1", d, d.plusDays(2)).status();
                if (st == 200) ok.incrementAndGet();
                else if (st == 409) conflict.incrementAndGet();
                else other.incrementAndGet();
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : fs) f.get(60, TimeUnit.SECONDS);
        pool.shutdown();
        assertEquals(1, ok.get(), "đúng một booking thành công");
        assertEquals(9, conflict.get());
        assertEquals(0, other.get());
        assertEquals(2, locks(h, "R1").size());
        long confirmed = DynamoUtils.scanAll(dynamo, ScanRequest.builder().tableName(Tables.TABLE)
                .filterExpression("hotelId = :h AND begins_with(SK, :b)")
                .expressionAttributeValues(Map.of(":h", s(h), ":b", s("BOOKING#"))).build()).size();
        assertEquals(1, confirmed, "không có double-booking trong CSDL");
    }

    @Test
    @DisplayName("TC-042: phòng trống theo ngày dựa trên khóa đêm; phòng bảo trì bị loại")
    void availability() throws Exception {
        String h = hotel("HT" + run + "D", "Cần Thơ");
        room(h, "R1", 500_000, 2);
        room(h, "R2", 700_000, 3);
        room(h, "R3", 900_000, 4);
        assertEquals(200, put("/admin/hotels/" + h + "/rooms/R3", Map.of("type", "Suite", "price", 900000, "maxGuest", 4, "status", "maintenance"), adminToken).status());
        String token = customerToken("av");
        LocalDate d = LocalDate.now().plusDays(15);
        assertEquals(200, book(token, h, "R1", d, d.plusDays(2)).status());

        assertEquals(Set.of("R2"), roomIds(getReq("/hotels/" + h + "/rooms/available?checkIn=" + d + "&checkOut=" + d.plusDays(1), null)));
        assertEquals(Set.of("R1", "R2"), roomIds(getReq("/hotels/" + h + "/rooms/available?checkIn=" + d.plusDays(2) + "&checkOut=" + d.plusDays(4), null)));
        assertEquals(409, book(token, h, "R3", d.plusDays(5), d.plusDays(6)).status(), "phòng bảo trì không nhận đặt");
        assertEquals(400, getReq("/hotels/" + h + "/rooms/available?checkIn=" + d + "&checkOut=" + d, null).status());
    }

    @Test
    @DisplayName("TC-045/010 + BUG-001: thanh toán mô phỏng lưu paid, phương thức, thời điểm; chặn lặp/sai trạng thái")
    void payment() throws Exception {
        String h = hotel("HT" + run + "E", "Vũng Tàu");
        room(h, "R1", 1_000_000, 2);
        String email = "pay" + run + "@example.test";
        String uid = register(email, "Pay#20260");
        String token = (String) login(email, "Pay#20260").get("token");
        LocalDate d = LocalDate.now().plusDays(25);
        String bid = (String) book(token, h, "R1", d, d.plusDays(1)).map().get("bookingId");

        Res r = put("/bookings/" + bid + "/pay?guestId=" + uid + "&paymentMethod=transfer", null, token);
        assertEquals(200, r.status(), r.body());
        Map<String, AttributeValue> b = get("GUEST#" + uid, "BOOKING#" + bid);
        assertEquals("paid", b.get("paymentStatus").s());
        assertEquals("transfer", b.get("paymentMethod").s());
        assertNotNull(b.get("paidAt").s());

        assertEquals(409, put("/bookings/" + bid + "/pay?guestId=" + uid, null, token).status(), "thanh toán lặp");
        assertEquals(400, put("/bookings/" + bid + "/pay?guestId=" + uid + "&paymentMethod=bitcoin", null, token).status());
        assertEquals(404, put("/bookings/BKHONGCO/pay?guestId=" + uid, null, token).status());

        String bid2 = (String) book(token, h, "R1", d.plusDays(3), d.plusDays(4)).map().get("bookingId");
        assertEquals(200, put("/bookings/" + bid2 + "/cancel?guestId=" + uid, null, token).status());
        assertEquals(409, put("/bookings/" + bid2 + "/pay?guestId=" + uid, null, token).status(), "không thanh toán booking đã hủy");
        assertEquals(403, put("/bookings/" + bid + "/pay?guestId=" + uid, null, customerToken("other")).status());
    }

    @Test
    @DisplayName("TC-047 + BUG-006: hủy booking xóa khóa đêm trong cùng transaction; ngày được mở lại")
    void cancelReleasesNights() throws Exception {
        String h = hotel("HT" + run + "F", "Nha Trang");
        room(h, "R1", 500_000, 2);
        String email = "cxl" + run + "@example.test";
        String uid = register(email, "Cxl#20260");
        String token = (String) login(email, "Cxl#20260").get("token");
        LocalDate d = LocalDate.now().plusDays(40);
        String bid = (String) book(token, h, "R1", d, d.plusDays(2)).map().get("bookingId");
        assertEquals(2, locks(h, "R1").size());

        assertEquals(200, put("/bookings/" + bid + "/cancel?guestId=" + uid, null, token).status());
        assertEquals("cancelled", get("GUEST#" + uid, "BOOKING#" + bid).get("status").s());
        assertEquals(0, locks(h, "R1").size());
        assertEquals(409, put("/bookings/" + bid + "/cancel?guestId=" + uid, null, token).status(), "hủy lặp");
        assertEquals(200, book(customerToken("cxl2"), h, "R1", d, d.plusDays(2)).status(), "khách khác đặt lại được");
        assertEquals(403, put("/bookings/" + bid + "/cancel?guestId=" + uid, null, customerToken("cxl3")).status());
    }

    @Test
    @DisplayName("Hồi quy: hủy booking đã thanh toán chuyển sang chờ hoàn tiền; admin khôi phục thì trở lại paid")
    void cancelPaidBookingMarksRefundPending() throws Exception {
        String h = hotel("HT" + run + "P", "Bạc Liêu");
        room(h, "R1", 700_000, 2);
        String email = "rf" + run + "@example.test";
        String uid = register(email, "Refu#2026");
        String token = (String) login(email, "Refu#2026").get("token");
        LocalDate d = LocalDate.now().plusDays(45);
        String paid = (String) book(token, h, "R1", d, d.plusDays(1)).map().get("bookingId");
        String unpaid = (String) book(token, h, "R1", d.plusDays(3), d.plusDays(4)).map().get("bookingId");
        assertEquals(200, put("/bookings/" + paid + "/pay?guestId=" + uid + "&paymentMethod=card", null, token).status());

        assertEquals(200, put("/bookings/" + paid + "/cancel?guestId=" + uid, null, token).status());
        assertEquals(200, put("/bookings/" + unpaid + "/cancel?guestId=" + uid, null, token).status());
        Map<String, AttributeValue> b1 = get("GUEST#" + uid, "BOOKING#" + paid);
        assertEquals("cancelled", b1.get("status").s());
        assertEquals("refund_pending", b1.get("paymentStatus").s());
        assertEquals("unpaid", get("GUEST#" + uid, "BOOKING#" + unpaid).get("paymentStatus").s());

        Map<String, Object> rev = getReq("/admin/revenue?hotelId=" + h + "&month=" + d.toString().substring(0, 7), adminToken).map();
        assertEquals(0, ((Number) rev.get("paidRevenue")).intValue(), "booking chờ hoàn tiền không tính doanh thu đã thu");

        assertEquals(200, put("/bookings/" + paid + "/status?guestId=" + uid + "&status=confirmed", null, adminToken).status());
        Map<String, AttributeValue> back = get("GUEST#" + uid, "BOOKING#" + paid);
        assertEquals("confirmed", back.get("status").s());
        assertEquals("paid", back.get("paymentStatus").s());
    }

    @Test
    @DisplayName("TC-056: admin chuyển trạng thái hợp lệ; chặn chuyển trái quy tắc; khôi phục khi phòng đã có người đặt")
    void adminStatusTransitions() throws Exception {
        String h = hotel("HT" + run + "G", "Đà Lạt");
        room(h, "R1", 500_000, 2);
        String email = "st" + run + "@example.test";
        String uid = register(email, "Stat#2026");
        String token = (String) login(email, "Stat#2026").get("token");
        LocalDate d = LocalDate.now().plusDays(60);
        String b1 = (String) book(token, h, "R1", d, d.plusDays(1)).map().get("bookingId");
        String b2 = (String) book(token, h, "R1", d.plusDays(5), d.plusDays(6)).map().get("bookingId");

        assertEquals(400, put("/bookings/" + b1 + "/status?guestId=" + uid + "&status=bat_ky", null, adminToken).status());
        assertEquals(200, put("/bookings/" + b1 + "/status?guestId=" + uid + "&status=completed", null, adminToken).status());
        assertEquals(409, put("/bookings/" + b1 + "/status?guestId=" + uid + "&status=cancelled", null, adminToken).status());

        assertEquals(200, put("/bookings/" + b2 + "/status?guestId=" + uid + "&status=cancelled", null, adminToken).status());
        assertEquals(0, locks(h, "R1").stream().filter(l -> b2.equals(l.get("bookingId").s())).count());
        String other = customerToken("st2");
        assertEquals(200, book(other, h, "R1", d.plusDays(5), d.plusDays(6)).status());
        assertEquals(409, put("/bookings/" + b2 + "/status?guestId=" + uid + "&status=confirmed", null, adminToken).status(),
                "không khôi phục được vì ngày đã có người khác đặt");
        assertEquals(404, put("/bookings/BKHONG/status?guestId=" + uid + "&status=completed", null, adminToken).status());
    }

    @Test
    @DisplayName("TC-046: lịch sử đặt phòng chỉ của chính mình, mới nhất trước")
    void history() throws Exception {
        String h = hotel("HT" + run + "H", "Quy Nhơn");
        room(h, "R1", 500_000, 2);
        String email = "his" + run + "@example.test";
        String uid = register(email, "Hist#2026");
        String token = (String) login(email, "Hist#2026").get("token");
        LocalDate d = LocalDate.now().plusDays(70);
        book(token, h, "R1", d, d.plusDays(1));
        Thread.sleep(5);
        String last = (String) book(token, h, "R1", d.plusDays(2), d.plusDays(3)).map().get("bookingId");
        List<Map<String, Object>> list = getReq("/bookings/guest/" + uid, token).list();
        assertEquals(2, list.size());
        assertEquals(last, list.get(0).get("bookingId"));
        assertFalse(list.toString().contains("passwordHash"));
    }

    @Test
    @DisplayName("TC-063/006 + BUG-008: Seed chỉ ADMIN, ghi GSI1, tra được theo thành phố, không ghi đè")
    void seedWritesGsi() throws Exception {
        Res r = post("/admin/seed", Map.of(), adminToken);
        assertEquals(200, r.status());
        assertEquals("CITY#Đà Nẵng", get("HOTEL#H01", "META").get("GSI1PK").s());
        List<Map<String, Object>> dn = getReq("/hotels?city=" + enc("Đà Nẵng"), null).list();
        assertTrue(dn.stream().anyMatch(x -> "H01".equals(x.get("hotelId"))));
        Res again = post("/admin/seed", Map.of(), adminToken);
        assertEquals(0, ((Number) again.map().get("created")).intValue());
    }

    @Test
    @DisplayName("TC-051/053 + BUG-011: CRUD khách sạn/phòng, trùng mã 409, xóa bị chặn khi còn booking")
    void hotelAndRoomCrud() throws Exception {
        String h = "HT" + run + "I";
        assertEquals(200, post("/admin/hotels", hotelBody(h, "Phú Quốc"), adminToken).status());
        assertEquals(409, post("/admin/hotels", hotelBody(h, "Phú Quốc"), adminToken).status());
        assertEquals(400, post("/admin/hotels", Map.of("hotelId", "x y", "name", "", "city", "", "stars", 9), adminToken).status());
        Map<String, Object> upd = new HashMap<>(hotelBody(h, "Kiên Giang"));
        upd.put("name", "Tên mới");
        assertEquals(200, put("/admin/hotels/" + h, upd, adminToken).status());
        assertEquals("CITY#Kiên Giang", get("HOTEL#" + h, "META").get("GSI1PK").s());
        assertEquals(404, put("/admin/hotels/KHONGCO" + run, upd, adminToken).status());

        room(h, "R1", 500_000, 2);
        assertEquals(409, post("/admin/hotels/" + h + "/rooms", Map.of("roomId", "R1", "type", "Std", "price", 1, "maxGuest", 1), adminToken).status());
        assertEquals(400, post("/admin/hotels/" + h + "/rooms", Map.of("roomId", "R9", "type", "Std", "price", 0, "maxGuest", 1), adminToken).status());

        LocalDate d = LocalDate.now().plusDays(5);
        assertEquals(200, book(customerToken("crud"), h, "R1", d, d.plusDays(1)).status());
        assertEquals(409, delete("/admin/hotels/" + h + "/rooms/R1", adminToken).status(), "phòng còn booking sắp tới");
        assertEquals(409, delete("/admin/hotels/" + h, adminToken).status(), "khách sạn còn booking chưa kết thúc");

        String h2 = "HT" + run + "J";
        assertEquals(200, post("/admin/hotels", hotelBody(h2, "Phú Quốc"), adminToken).status());
        room(h2, "R1", 500_000, 2);
        room(h2, "R2", 500_000, 2);
        assertEquals(200, delete("/admin/hotels/" + h2 + "/rooms/R2", adminToken).status());
        Res del = delete("/admin/hotels/" + h2, adminToken);
        assertEquals(200, del.status());
        assertEquals(2, ((Number) del.map().get("deletedItems")).intValue(), "META + 1 phòng còn lại");
        assertEquals(404, getReq("/hotels/" + h2, null).status());
    }

    @Test
    @DisplayName("TC-040 + Redis cache: tìm kiếm nâng cao ghi cache TTL, admin sửa dữ liệu thì cache bị xóa")
    void searchUsesRedisCache() throws Exception {
        String city = "Thành phố IT " + run;
        String h = hotel("HT" + run + "K", city);
        room(h, "R1", 450_000, 2);
        String q = "/hotels/search?city=" + enc(city) + "&minStars=3&maxPrice=500000&roomType=Standard";
        List<Map<String, Object>> res = getReq(q, null).list();
        assertEquals(1, res.size());
        assertEquals(450000, ((Number) res.get(0).get("minPrice")).intValue());

        Set<String> keys = cacheKeys();
        assertTrue(keys.stream().anyMatch(k -> k.contains(city.toLowerCase())), keys.toString());
        String key = keys.stream().filter(k -> k.contains(city.toLowerCase())).findFirst().orElseThrow();
        Long ttl = redis.getExpire(key);
        assertTrue(ttl != null && ttl > 0 && ttl <= 300);

        assertEquals(0, getReq("/hotels/search?city=" + enc(city) + "&maxPrice=100000", null).list().size());
        assertEquals(200, put("/admin/hotels/" + h + "/rooms/R1", Map.of("type", "Standard", "price", 990000, "maxGuest", 2), adminToken).status());
        assertTrue(cacheKeys().isEmpty(), "cache bị xóa sau khi admin sửa phòng");
        assertEquals(0, getReq(q, null).list().size(), "kết quả mới phản ánh giá mới");
    }

    @Test
    @DisplayName("TC-048/049: đánh giá lưu MongoDB, chỉ khách đã đặt phòng; danh sách mới nhất trước; tổng hợp điểm")
    void reviews() throws Exception {
        String h = hotel("HT" + run + "L", "Sa Pa");
        room(h, "R1", 500_000, 2);
        String stranger = customerToken("rv0");
        assertEquals(403, post("/reviews", Map.of("hotelId", h, "stars", 5, "comment", "x"), stranger).status());

        String t1 = customerToken("rv1");
        String t2 = customerToken("rv2");
        LocalDate d = LocalDate.now().plusDays(80);
        book(t1, h, "R1", d, d.plusDays(1));
        book(t2, h, "R1", d.plusDays(2), d.plusDays(3));
        assertEquals(400, post("/reviews", Map.of("hotelId", h, "stars", 6, "comment", "x"), t1).status());
        assertEquals(200, post("/reviews", Map.of("hotelId", h, "stars", 5, "comment", "Rất sạch", "userId", "GIA_MAO"), t1).status());
        Thread.sleep(5);
        assertEquals(200, post("/reviews", Map.of("hotelId", h, "stars", 4, "comment", "Ổn"), t2).status());

        List<Document> docs = mongo.find(org.springframework.data.mongodb.core.query.Query.query(
                org.springframework.data.mongodb.core.query.Criteria.where("hotelId").is(h)), Document.class, "reviews");
        assertEquals(2, docs.size());
        assertTrue(docs.stream().noneMatch(x -> "GIA_MAO".equals(x.getString("userId"))), "userId lấy từ token");

        List<Map<String, Object>> list = getReq("/reviews/hotel/" + h, null).list();
        assertEquals("Ổn", list.get(0).get("comment"));
        Map<String, Object> sum = getReq("/reviews/hotel/" + h + "/summary", null).map();
        assertEquals(2, ((Number) sum.get("totalReviews")).intValue());
        assertEquals(4.5, ((Number) sum.get("averageStars")).doubleValue());
    }

    @Test
    @DisplayName("TC-050/058: góp ý lưu MongoDB; admin lọc, đổi trạng thái, xóa")
    void feedbacks() throws Exception {
        String t = customerToken("fb");
        String h = "HFB" + run;
        assertEquals(400, post("/feedbacks", Map.of("hotelId", h, "content", "ngắn"), t).status());
        Res r = post("/feedbacks", Map.of("hotelId", h, "content", "Wifi phòng hơi yếu " + run), t);
        assertEquals(200, r.status());
        String id = (String) r.map().get("feedbackId");
        Document doc = mongo.findById(new org.bson.types.ObjectId(id), Document.class, "hotel_feedbacks");
        assertEquals("new", doc.getString("status"));

        assertEquals(403, getReq("/admin/feedbacks", t).status());
        assertTrue(getReq("/admin/feedbacks?status=new", adminToken).list().stream().anyMatch(f -> id.equals(f.get("feedbackId"))));
        assertEquals(200, put("/admin/feedbacks/" + id + "/status?status=done", null, adminToken).status());
        assertEquals("done", mongo.findById(new org.bson.types.ObjectId(id), Document.class, "hotel_feedbacks").getString("status"));
        assertEquals(400, put("/admin/feedbacks/" + id + "/status?status=xyz", null, adminToken).status());
        assertEquals(200, delete("/admin/feedbacks/" + id, adminToken).status());
        assertNull(mongo.findById(new org.bson.types.ObjectId(id), Document.class, "hotel_feedbacks"));
        assertEquals(404, delete("/admin/feedbacks/" + id, adminToken).status());
    }

    @Test
    @DisplayName("MongoDB index: idx_hotel_createdAt và idx_status_createdAt được tạo")
    void mongoIndexes() {
        List<String> reviewIdx = mongo.getCollection("reviews").listIndexes().map(d -> d.getString("name")).into(new ArrayList<>());
        List<String> fbIdx = mongo.getCollection("hotel_feedbacks").listIndexes().map(d -> d.getString("name")).into(new ArrayList<>());
        assertTrue(reviewIdx.contains("idx_hotel_createdAt"), reviewIdx.toString());
        assertTrue(fbIdx.contains("idx_status_createdAt"), fbIdx.toString());
    }

    @Test
    @DisplayName("TC-059/060: dashboard và doanh thu tháng qua GSI1 đúng số liệu (gồm hồi quy BUG-019)")
    void dashboardAndRevenue() throws Exception {
        String h = hotel("HT" + run + "M", "Hạ Long");
        room(h, "R1", 1_000_000, 2);
        String email = "rev" + run + "@example.test";
        String uid = register(email, "Reve#2026");
        String token = (String) login(email, "Reve#2026").get("token");
        LocalDate base = LocalDate.now().plusMonths(3).withDayOfMonth(10);
        String b1 = (String) book(token, h, "R1", base, base.plusDays(2)).map().get("bookingId");        // 2tr, sẽ thanh toán
        book(token, h, "R1", base.plusDays(5), base.plusDays(6));                                         // 1tr
        String b3 = (String) book(token, h, "R1", base.plusDays(8), base.plusDays(9)).map().get("bookingId"); // hủy
        put("/bookings/" + b1 + "/pay?guestId=" + uid + "&paymentMethod=card", null, token);
        put("/bookings/" + b3 + "/cancel?guestId=" + uid, null, token);

        Map<String, Object> rev = getReq("/admin/revenue?hotelId=" + h + "&month=" + base.toString().substring(0, 7), adminToken).map();
        assertEquals("GSI1 Query", rev.get("source"));
        assertEquals(2, ((Number) rev.get("totalBookings")).intValue());
        assertEquals(3_000_000, ((Number) rev.get("totalRevenue")).intValue());
        assertEquals(1, ((Number) rev.get("paidBookings")).intValue());
        assertEquals(2_000_000, ((Number) rev.get("paidRevenue")).intValue());
        assertEquals(1, ((Number) rev.get("cancelledBookings")).intValue());
        assertEquals(400, getReq("/admin/revenue?hotelId=" + h + "&month=13-2026", adminToken).status());

        // BUG-019: booking nhận phòng hôm nay phải vào số liệu tháng; booking tháng +3 thì không
        Map<String, Object> before = getReq("/admin/dashboard", adminToken).map();
        book(token, h, "R1", LocalDate.now(), LocalDate.now().plusDays(1));
        Map<String, Object> dash = getReq("/admin/dashboard", adminToken).map();
        assertTrue(((Number) dash.get("hotels")).intValue() >= 1);
        assertTrue(((Number) dash.get("bookings")).intValue() >= 3);
        assertEquals(LocalDate.now().toString().substring(0, 7), dash.get("month"));
        assertEquals(((Number) before.get("monthBookings")).intValue() + 1, ((Number) dash.get("monthBookings")).intValue());
        assertEquals(((Number) before.get("monthRevenue")).longValue() + 1_000_000L, ((Number) dash.get("monthRevenue")).longValue());
        assertEquals(403, getReq("/admin/dashboard", token).status());
    }

    @Test
    @DisplayName("TC-064: nhật ký thao tác ghi khi admin thao tác, đọc bằng Query mới nhất trước")
    void auditLog() throws Exception {
        String h = "HT" + run + "N";
        post("/admin/hotels", hotelBody(h, "Bến Tre"), adminToken);
        List<Map<String, Object>> logs = getReq("/admin/audit?limit=5", adminToken).list();
        assertFalse(logs.isEmpty());
        assertTrue(logs.stream().anyMatch(l -> "HOTEL_CREATE".equals(l.get("action")) && String.valueOf(l.get("detail")).contains(h)));
        for (int i = 1; i < logs.size(); i++) {
            assertTrue(String.valueOf(logs.get(i - 1).get("createdAt")).compareTo(String.valueOf(logs.get(i).get("createdAt"))) >= 0);
        }
    }

    @Test
    @DisplayName("TC-061/062: sao lưu không chứa mật khẩu dạng rõ; khôi phục đưa item bị xóa trở lại, chạy lại không nhân bản")
    void backupAndRestore() throws Exception {
        String h = hotel("HT" + run + "O", "Cà Mau");
        room(h, "R1", 500_000, 2);
        String legacyUid = "BK" + run;
        dynamo.putItem(PutItemRequest.builder().tableName(Tables.TABLE).item(Map.of(
                "PK", s("USER#" + legacyUid), "SK", s("META"), "email", s("bk" + run + "@example.test"),
                "password", s("plain-secret-" + run), "role", s("CUSTOMER"), "name", s("BK"))).build());

        Res b = getReq("/admin/backup", adminToken);
        assertEquals(200, b.status(), b.body());
        String file = (String) b.map().get("file");
        String content = Files.readString(Path.of("target/it-backups", file), StandardCharsets.UTF_8);
        assertFalse(content.contains("plain-secret-" + run), "file sao lưu không chứa mật khẩu dạng rõ");
        assertTrue(content.contains("passwordHash"));
        assertTrue(content.contains("\"format\" : \"hotel-booking-backup/v2\""));
        int before = nonAuditCount();

        dynamo.deleteItem(DeleteItemRequest.builder().tableName(Tables.TABLE).key(DynamoUtils.key("HOTEL#" + h, "ROOM#R1")).build());
        assertNull(getOrNull("HOTEL#" + h, "ROOM#R1"));

        Res r = postMultipart("/admin/restore/upload", file, "application/json", content.getBytes(StandardCharsets.UTF_8), adminToken);
        assertEquals(200, r.status(), r.body());
        assertEquals("500000", get("HOTEL#" + h, "ROOM#R1").get("price").n(), "kiểu số được giữ nguyên");
        assertEquals(200, post("/admin/restore?file=" + file, Map.of(), adminToken).status());
        assertEquals(before, nonAuditCount(), "restore là upsert: số item nghiệp vụ bằng lúc sao lưu, không nhân bản");
        assertEquals(400, post("/admin/restore?file=..%2F..%2Fpom.xml", Map.of(), adminToken).status(), "chặn path traversal");
        assertEquals(200, getReq("/admin/backup/download?file=" + file, adminToken).status());
    }

    @Test
    @DisplayName("TC-065/066: leaderboard (chỉ admin được cộng điểm thủ công), OTP demo TTL và dùng một lần")
    void redisFeatures() throws Exception {
        String hid = "LB" + run;
        assertEquals(403, post("/redis/leaderboard/" + hid, Map.of(), customerToken("lb")).status());
        post("/redis/leaderboard/" + hid, Map.of(), adminToken);
        post("/redis/leaderboard/" + hid, Map.of(), adminToken);
        assertEquals(2.0, redis.opsForZSet().score("leaderboard:hotels", hid));
        Map<String, Object> top = getReq("/redis/leaderboard/top?limit=50", null).map();
        assertTrue(top.get("scores").toString().contains(hid));

        String email = "otpdemo" + run + "@example.test";
        Res sent = post("/redis/otp/send?email=" + enc(email), Map.of(), null);
        String otp = (String) sent.map().get("otp");
        Long ttl = redis.getExpire("otp:" + email);
        assertTrue(ttl > 0 && ttl <= 300);
        assertEquals(true, post("/redis/otp/verify?email=" + enc(email) + "&otp=" + otp, Map.of(), null).map().get("valid"));
        assertEquals(false, post("/redis/otp/verify?email=" + enc(email) + "&otp=" + otp, Map.of(), null).map().get("valid"));
    }

    @Test
    @DisplayName("BUG-007: Scan/Query đọc hết các trang theo LastEvaluatedKey")
    void paginationReadsAllPages() {
        String pk = "PAGETEST#" + run;
        for (int i = 0; i < 7; i++) {
            dynamo.putItem(PutItemRequest.builder().tableName(Tables.TABLE).item(Map.of("PK", s(pk), "SK", s("I#" + i))).build());
        }
        var q = QueryRequest.builder().tableName(Tables.TABLE).keyConditionExpression("PK = :p")
                .expressionAttributeValues(Map.of(":p", s(pk))).limit(2).build();
        assertEquals(2, dynamo.query(q).items().size(), "một trang chỉ có 2 item");
        assertEquals(7, DynamoUtils.queryAll(dynamo, q).size(), "queryAll đọc đủ 4 trang");
        var sc = ScanRequest.builder().tableName(Tables.TABLE).filterExpression("PK = :p")
                .expressionAttributeValues(Map.of(":p", s(pk))).limit(3).build();
        assertEquals(7, DynamoUtils.scanAll(dynamo, sc).size());
    }

    private String hotel(String id, String city) throws Exception {
        Res r = post("/admin/hotels", hotelBody(id, city), adminToken);
        assertEquals(200, r.status(), r.body());
        return id;
    }

    private static Map<String, Object> hotelBody(String id, String city) {
        return Map.of("hotelId", id, "name", "KS " + id, "city", city, "address", "1 Đường Test", "stars", 4, "imageUrl", "");
    }

    private void room(String hotelId, String roomId, long price, int maxGuest) throws Exception {
        Res r = post("/admin/hotels/" + hotelId + "/rooms",
                Map.of("roomId", roomId, "type", "Standard", "price", price, "maxGuest", maxGuest), adminToken);
        assertEquals(200, r.status(), r.body());
    }

    private Res book(String token, String hotelId, String roomId, LocalDate in, LocalDate out) throws Exception {
        return post("/bookings", Map.of("hotelId", hotelId, "roomId", roomId, "checkIn", in.toString(), "checkOut", out.toString()), token);
    }

    private String register(String email, String password) throws Exception {
        Res r = post("/auth/register", Map.of("name", "Khách " + email, "email", email, "password", password), null);
        assertEquals(200, r.status(), r.body());
        return (String) r.map().get("userId");
    }

    private String customerToken(String tag) throws Exception {
        String email = tag + "-" + run + "-" + UUID.randomUUID().toString().substring(0, 6) + "@example.test";
        register(email, "Cust#2026");
        return (String) login(email, "Cust#2026").get("token");
    }

    private Map<String, Object> login(String email, String password) throws Exception {
        Res r = post("/auth/login", Map.of("email", email, "password", password), null);
        assertEquals(200, r.status(), r.body());
        return r.map();
    }

    private List<Map<String, AttributeValue>> locks(String hotelId, String roomId) {
        return DynamoUtils.queryAll(dynamo, QueryRequest.builder().tableName(Tables.TABLE)
                .keyConditionExpression("PK = :p").expressionAttributeValues(Map.of(":p", s("ROOMLOCK#" + hotelId + "#" + roomId))).build());
    }

    private int nonAuditCount() {
        return DynamoUtils.scanAll(dynamo, ScanRequest.builder().tableName(Tables.TABLE)
                .filterExpression("PK <> :a").expressionAttributeValues(Map.of(":a", s("AUDIT"))).build()).size();
    }

    private Set<String> cacheKeys() {
        Set<String> keys = redis.keys("cache:hotels:*");
        return keys == null ? Set.of() : keys;
    }

    private static Set<String> roomIds(Res r) {
        assertEquals(200, r.status(), r.body());
        Set<String> ids = new TreeSet<>();
        for (Map<String, Object> m : r.list()) ids.add((String) m.get("roomId"));
        return ids;
    }

    private Map<String, AttributeValue> get(String pk, String sk) {
        Map<String, AttributeValue> item = getOrNull(pk, sk);
        assertNotNull(item, "Không có item " + pk + " / " + sk);
        return item;
    }

    private Map<String, AttributeValue> getOrNull(String pk, String sk) {
        var r = dynamo.getItem(GetItemRequest.builder().tableName(Tables.TABLE).key(DynamoUtils.key(pk, sk)).consistentRead(true).build());
        return r.hasItem() ? r.item() : null;
    }

    private static AttributeValue s(String v) {
        return AttributeValue.builder().s(v).build();
    }

    private static String enc(String v) {
        return java.net.URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    private Res send(HttpRequest.Builder b, String token) throws Exception {
        if (token != null) b.header("Authorization", "Bearer " + token);
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Res(r.statusCode(), r.body());
    }

    private HttpRequest.Builder req(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    private Res getReq(String path, String token) throws Exception {
        return send(req(path).GET(), token);
    }

    private Res post(String path, Object body, String token) throws Exception {
        return send(req(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8)), token);
    }

    private Res put(String path, Object body, String token) throws Exception {
        HttpRequest.BodyPublisher p = body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8);
        return send(req(path).header("Content-Type", "application/json").PUT(p), token);
    }

    private Res delete(String path, String token) throws Exception {
        return send(req(path).DELETE(), token);
    }

    private Res postMultipart(String path, String fileName, String type, byte[] data, String token) throws Exception {
        String boundary = "----it" + UUID.randomUUID();
        byte[] head = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + fileName
                + "\"\r\nContent-Type: " + type + "\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[head.length + data.length + tail.length];
        System.arraycopy(head, 0, all, 0, head.length);
        System.arraycopy(data, 0, all, head.length, data.length);
        System.arraycopy(tail, 0, all, head.length + data.length, tail.length);
        return send(req(path).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(all)), token);
    }
}
