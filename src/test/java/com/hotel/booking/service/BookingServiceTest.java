package com.hotel.booking.service;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.security.AuthUser;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Kiểm thử đơn vị BookingService với DynamoDbClient giả lập (Mockito). */
class BookingServiceTest {
    private final DynamoDbClient dynamo = mock(DynamoDbClient.class);
    private final BookingService service = new BookingService(dynamo, mock(RedisService.class), mock(AuditService.class));
    private final AuthUser customer = new AuthUser("U1", "CUSTOMER", "Khach", "k@example.test");

    @Test
    void payBookingDeclaresEveryPlaceholderUsedInExpressions() {
        when(dynamo.updateItem(any(UpdateItemRequest.class))).thenReturn(UpdateItemResponse.builder().build());
        service.payBooking(customer, "U1", "B1", "transfer");

        ArgumentCaptor<UpdateItemRequest> cap = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(dynamo).updateItem(cap.capture());
        UpdateItemRequest r = cap.getValue();
        Set<String> values = r.expressionAttributeValues().keySet();
        Set<String> names = r.expressionAttributeNames().keySet();
        for (String expr : List.of(r.updateExpression(), r.conditionExpression())) {
            Matcher m = Pattern.compile("[:#][A-Za-z0-9_]+").matcher(expr);
            while (m.find()) {
                String token = m.group();
                if (token.startsWith(":")) assertTrue(values.contains(token), "Thiếu giá trị cho " + token);
                else assertTrue(names.contains(token), "Thiếu tên cho " + token);
            }
        }
        assertEquals("transfer", r.expressionAttributeValues().get(":method").s());
        assertNotNull(r.expressionAttributeValues().get(":paidAt").s());
        assertTrue(r.conditionExpression().contains("paymentStatus <> :paid"), "phải chặn thanh toán lặp");
    }

    @Test
    void payBookingRejectsUnknownMethod() {
        ApiException e = assertThrows(ApiException.class, () -> service.payBooking(customer, "U1", "B1", "bitcoin"));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
        verifyNoInteractions(dynamo);
    }

    @Test
    void customerCannotPayAnotherGuestsBooking() {
        ApiException e = assertThrows(ApiException.class, () -> service.payBooking(customer, "U2", "B1", "cash"));
        assertEquals(HttpStatus.FORBIDDEN, e.getStatus());
        verifyNoInteractions(dynamo);
    }

    @Test
    void secondPaymentReportsAlreadyPaid() {
        when(dynamo.updateItem(any(UpdateItemRequest.class))).thenThrow(ConditionalCheckFailedException.builder().message("x").build());
        when(dynamo.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().item(Map.of(
                "status", s("confirmed"), "paymentStatus", s("paid"))).build());
        ApiException e = assertThrows(ApiException.class, () -> service.payBooking(customer, "U1", "B1", "cash"));
        assertEquals(HttpStatus.CONFLICT, e.getStatus());
        assertTrue(e.getMessage().contains("đã được thanh toán"));
    }

    @Test
    void payingCancelledBookingIsRejected() {
        when(dynamo.updateItem(any(UpdateItemRequest.class))).thenThrow(ConditionalCheckFailedException.builder().message("x").build());
        when(dynamo.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().item(Map.of(
                "status", s("cancelled"), "paymentStatus", s("unpaid"))).build());
        ApiException e = assertThrows(ApiException.class, () -> service.payBooking(customer, "U1", "B1", "cash"));
        assertEquals(HttpStatus.CONFLICT, e.getStatus());
    }

    @Test
    void stayValidation() {
        assertEquals(2, BookingService.parseStay("2027-01-10", "2027-01-12").nights().size());
        assertThrows(ApiException.class, () -> BookingService.parseStay("2027-01-12", "2027-01-12"));
        assertThrows(ApiException.class, () -> BookingService.parseStay("2027-01-12", "2027-01-10"));
        assertThrows(ApiException.class, () -> BookingService.parseStay("12/01/2027", "2027-01-14"));
        assertThrows(ApiException.class, () -> BookingService.parseStay("2027-01-01", "2027-02-15"));
    }

    @Test
    void pastCheckInIsRejected() {
        String y = LocalDate.now().minusDays(2).toString();
        String t = LocalDate.now().plusDays(1).toString();
        ApiException e = assertThrows(ApiException.class,
                () -> service.createBooking(customer, null, "H1", "R1", y, t, 1));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
    }

    @Test
    void createBookingComputesTotalOnServerAndLocksEachNight() {
        when(dynamo.getItem(any(GetItemRequest.class))).thenAnswer(inv -> {
            GetItemRequest r = inv.getArgument(0);
            String sk = r.key().get("SK").s();
            if (sk.startsWith("ROOM#")) {
                return GetItemResponse.builder().item(Map.of("price", n("800000"), "maxGuest", n("2"),
                        "type", s("Standard"), "status", s("available"))).build();
            }
            return GetItemResponse.builder().item(Map.of("name", s("Biển Xanh"))).build();
        });
        when(dynamo.transactWriteItems(any(TransactWriteItemsRequest.class))).thenReturn(TransactWriteItemsResponse.builder().build());

        String in = LocalDate.now().plusDays(10).toString();
        String out = LocalDate.now().plusDays(13).toString();
        Map<String, Object> res = service.createBooking(customer, "U1", "H1", "R1", in, out, 2);

        assertEquals(2_400_000L, res.get("total"));
        ArgumentCaptor<TransactWriteItemsRequest> cap = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(dynamo).transactWriteItems(cap.capture());
        List<TransactWriteItem> items = cap.getValue().transactItems();
        assertEquals(1 + 1 + 3, items.size(), "ConditionCheck phòng + booking + 3 khóa đêm");
        assertNotNull(items.get(0).conditionCheck());
        assertEquals("2400000", items.get(1).put().item().get("total").n());
        for (int i = 2; i < items.size(); i++) {
            Put lock = items.get(i).put();
            assertEquals("ROOMLOCK#H1#R1", lock.item().get("PK").s());
            assertEquals("attribute_not_exists(PK)", lock.conditionExpression());
        }
    }

    @Test
    void tooManyGuestsIsRejected() {
        when(dynamo.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().item(Map.of(
                "price", n("800000"), "maxGuest", n("2"), "status", s("available"), "name", s("x"))).build());
        String in = LocalDate.now().plusDays(3).toString();
        String out = LocalDate.now().plusDays(4).toString();
        assertThrows(ApiException.class, () -> service.createBooking(customer, null, "H1", "R1", in, out, 5));
    }

    @Test
    void overlappingNightGivesConflictMessage() {
        when(dynamo.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().item(Map.of(
                "price", n("500000"), "maxGuest", n("2"), "status", s("available"), "name", s("x"))).build());
        when(dynamo.transactWriteItems(any(TransactWriteItemsRequest.class))).thenThrow(TransactionCanceledException.builder()
                .cancellationReasons(reason("None"), reason("None"), reason("ConditionalCheckFailed")).message("x").build());
        String in = LocalDate.now().plusDays(3).toString();
        String out = LocalDate.now().plusDays(4).toString();
        ApiException e = assertThrows(ApiException.class, () -> service.createBooking(customer, null, "H1", "R1", in, out, 1));
        assertEquals(HttpStatus.CONFLICT, e.getStatus());
        assertEquals("Phòng đã được đặt trong khoảng ngày này", e.getMessage());
    }

    @Test
    void customerCannotBookForSomeoneElse() {
        String in = LocalDate.now().plusDays(3).toString();
        String out = LocalDate.now().plusDays(4).toString();
        ApiException e = assertThrows(ApiException.class, () -> service.createBooking(customer, "U9", "H1", "R1", in, out, 1));
        assertEquals(HttpStatus.FORBIDDEN, e.getStatus());
    }

    @Test
    void invalidAdminStatusIsRejected() {
        AuthUser admin = new AuthUser("A1", "ADMIN", "Admin", "a@example.test");
        ApiException e = assertThrows(ApiException.class, () -> service.adminUpdateBookingStatus(admin, "U1", "B1", "bat_ky"));
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
    }

    private static AttributeValue s(String v) {
        return AttributeValue.builder().s(v).build();
    }

    private static AttributeValue n(String v) {
        return AttributeValue.builder().n(v).build();
    }

    private static CancellationReason reason(String code) {
        return CancellationReason.builder().code(code).build();
    }
}
