package com.hotel.booking.security;

import com.hotel.booking.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class TokenServiceTest {
    private static final String SECRET = "unit-test-secret-0123456789abcdefghijkl";

    @Test
    void issuedTokenVerifiesToSameUser() {
        TokenService ts = new TokenService(SECRET, 60);
        assertEquals("U1234", ts.verify(ts.issue("U1234")));
    }

    @Test
    void tamperedPayloadIsRejected() {
        TokenService ts = new TokenService(SECRET, 60);
        String[] p = ts.issue("U1234").split("\\.");
        String forged = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("A001|" + Instant.now().getEpochSecond() + "|9999999999").getBytes());
        ApiException e = assertThrows(ApiException.class, () -> ts.verify(p[0] + "." + forged + "." + p[2]));
        assertEquals(HttpStatus.UNAUTHORIZED, e.getStatus());
    }

    @Test
    void tokenSignedWithAnotherSecretIsRejected() {
        String other = new TokenService("another-secret-0123456789abcdefghijklmn", 60).issue("U1");
        assertThrows(ApiException.class, () -> new TokenService(SECRET, 60).verify(other));
    }

    @Test
    void expiredTokenIsRejected() {
        Clock t0 = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        String token = new TokenService(SECRET, 30, t0).issue("U1");
        Clock later = Clock.fixed(Instant.parse("2026-12-01T00:31:00Z"), ZoneOffset.UTC);
        ApiException e = assertThrows(ApiException.class, () -> new TokenService(SECRET, 30, later).verify(token));
        assertTrue(e.getMessage().contains("hết hạn"));
    }

    @Test
    void legacyBase64TokenOfPreviousVersionIsRejected() {
        // token Base64("userId:role:time") không có chữ ký, ai cũng tự tạo được
        String legacy = Base64.getEncoder().encodeToString("A001:ADMIN:1700000000000".getBytes());
        assertThrows(ApiException.class, () -> new TokenService(SECRET, 60).verify(legacy));
    }

    @Test
    void missingTokenIsRejected() {
        assertThrows(ApiException.class, () -> new TokenService(SECRET, 60).verify(null));
        assertThrows(ApiException.class, () -> new TokenService(SECRET, 60).verify("abc"));
    }

    @Test
    void shortConfiguredSecretIsRefused() {
        assertThrows(IllegalStateException.class, () -> new TokenService("short", 60));
    }
}
