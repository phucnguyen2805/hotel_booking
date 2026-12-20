package com.hotel.booking.config;

/**
 * Tên bảng và tiền tố khóa của thiết kế Single-Table HotelBooking.
 *
 * <pre>
 * Thực thể        PK                         SK                       GSI1PK / GSI1SK
 * User            USER#{userId}              META                     -
 * Email (unique)  EMAIL#{email thường}       META                     -
 * Hotel           HOTEL#{hotelId}            META                     CITY#{city} / HOTEL#{hotelId}
 * Room            HOTEL#{hotelId}            ROOM#{roomId}            -
 * Booking         GUEST#{userId}             BOOKING#{bookingId}      HOTEL#{hotelId} / CHECKIN#{date}#{bookingId}
 * Khóa đêm phòng  ROOMLOCK#{hotelId}#{roomId} NIGHT#{yyyy-MM-dd}      -
 * Audit           AUDIT                      LOG#{timestamp}#{id}     -
 * </pre>
 */
public final class Tables {
    public static final String TABLE = "HotelBooking";
    public static final String GSI1 = "GSI1";

    private Tables() {
    }

    public static String userPk(String userId) { return "USER#" + userId; }
    public static String emailPk(String email) { return "EMAIL#" + email.trim().toLowerCase(); }
    public static String hotelPk(String hotelId) { return "HOTEL#" + hotelId; }
    public static String roomSk(String roomId) { return "ROOM#" + roomId; }
    public static String guestPk(String userId) { return "GUEST#" + userId; }
    public static String bookingSk(String bookingId) { return "BOOKING#" + bookingId; }
    public static String roomLockPk(String hotelId, String roomId) { return "ROOMLOCK#" + hotelId + "#" + roomId; }
    public static String nightSk(String date) { return "NIGHT#" + date; }
    public static String cityGsi(String city) { return "CITY#" + city.trim(); }
}
