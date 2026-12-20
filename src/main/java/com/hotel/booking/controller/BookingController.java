package com.hotel.booking.controller;

import com.hotel.booking.security.AuthUser;
import com.hotel.booking.service.BookingService;

import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Định danh người thao tác lấy từ token (AuthUser), không lấy từ tham số client gửi.
 * guestId trên URL chỉ xác định booking; server kiểm tra guestId khớp người đăng nhập hoặc người đó là ADMIN.
 */
@RestController
@RequestMapping("/bookings")
public class BookingController {
    private final BookingService bookingService;

    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @PostMapping
    public Map<String, Object> createBooking(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                             @RequestBody BookingRequest request) {
        return bookingService.createBooking(auth, request.guestId(), request.hotelId(), request.roomId(),
                request.checkIn(), request.checkOut(), request.guests());
    }

    /**
     * total do client gửi không được dùng:
     * server tự tính tổng tiền = số đêm x giá phòng.
     */
    public record BookingRequest(String guestId, String hotelId, String roomId, String checkIn, String checkOut,
                                 Long total, Integer guests) {
    }

    @GetMapping("/guest/{guestId}")
    public List<Map<String, String>> getBookings(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                                 @PathVariable String guestId) {
        return bookingService.getBookingsByGuest(auth, guestId);
    }

    @PutMapping("/{bookingId}/cancel")
    public Map<String, String> cancelBooking(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                             @PathVariable String bookingId,
                                             @RequestParam String guestId) {
        bookingService.cancelBooking(auth, guestId, bookingId);
        return Map.of("message", "Hủy booking thành công", "bookingId", bookingId, "status", "cancelled");
    }

    @PutMapping("/{bookingId}/pay")
    public Map<String, Object> payBooking(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                          @PathVariable String bookingId,
                                          @RequestParam String guestId,
                                          @RequestParam(required = false) String paymentMethod) {
        return bookingService.payBooking(auth, guestId, bookingId, paymentMethod);
    }

    @GetMapping
    public List<Map<String, String>> getAllBookings() {
        return bookingService.getAllBookings();
    }

    @PutMapping("/{bookingId}/status")
    public Map<String, String> updateStatus(@RequestAttribute(AuthUser.ATTR) AuthUser auth,
                                            @PathVariable String bookingId,
                                            @RequestParam String guestId,
                                            @RequestParam String status) {
        bookingService.adminUpdateBookingStatus(auth, guestId, bookingId, status);
        return Map.of("message", "Cập nhật trạng thái thành công", "bookingId", bookingId, "status", status);
    }
}
