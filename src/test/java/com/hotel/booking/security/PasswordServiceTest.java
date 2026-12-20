package com.hotel.booking.security;

import com.hotel.booking.common.ApiException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PasswordServiceTest {
    private final PasswordService ps = new PasswordService();

    @Test
    void hashIsBcryptAndNotThePlainPassword() {
        String hash = ps.hash("Secret#123");
        assertNotEquals("Secret#123", hash);
        assertTrue(PasswordService.isBcryptHash(hash));
        assertFalse(hash.contains("Secret#123"));
    }

    @Test
    void sameRawPasswordGivesDifferentHashes() {
        assertNotEquals(ps.hash("Secret#123"), ps.hash("Secret#123"));
    }

    @Test
    void matchesOnlyTheRightPassword() {
        String hash = ps.hash("Secret#123");
        assertTrue(ps.matches("Secret#123", hash));
        assertFalse(ps.matches("secret#123", hash));
        assertFalse(ps.matches("Secret#123", "Secret#123")); // giá trị dạng rõ không được coi là hash
    }

    @Test
    void passwordPolicyIsEnforced() {
        assertThrows(ApiException.class, () -> ps.hash("12345"));
        assertThrows(ApiException.class, () -> ps.hash(null));
        assertThrows(ApiException.class, () -> ps.hash("x".repeat(73)));
    }
}
