package com.hotel.booking.security;

import com.hotel.booking.common.ApiException;
import com.hotel.booking.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthInterceptorTest {
    private final TokenService tokens = new TokenService("interceptor-test-secret-0123456789abcdef", 60);
    private final UserService users = mock(UserService.class);
    private final AuthInterceptor interceptor = new AuthInterceptor(tokens, users);

    @Test
    void routeRulesMatchTheDesign() {
        assertEquals(AuthInterceptor.Level.ADMIN, AuthInterceptor.requiredLevel("GET", "/bookings"));
        assertEquals(AuthInterceptor.Level.ADMIN, AuthInterceptor.requiredLevel("PUT", "/bookings/B1/status"));
        assertEquals(AuthInterceptor.Level.ADMIN, AuthInterceptor.requiredLevel("POST", "/admin/seed"));
        assertEquals(AuthInterceptor.Level.ADMIN, AuthInterceptor.requiredLevel("GET", "/admin/audit"));
        assertEquals(AuthInterceptor.Level.ADMIN, AuthInterceptor.requiredLevel("POST", "/admin/upload-image"));
        assertEquals(AuthInterceptor.Level.ADMIN, AuthInterceptor.requiredLevel("PUT", "/admin/users/U1/role"));
        assertEquals(AuthInterceptor.Level.ADMIN, AuthInterceptor.requiredLevel("POST", "/redis/leaderboard/H01"));
        assertEquals(AuthInterceptor.Level.LOGIN, AuthInterceptor.requiredLevel("POST", "/bookings"));
        assertEquals(AuthInterceptor.Level.LOGIN, AuthInterceptor.requiredLevel("PUT", "/bookings/B1/pay"));
        assertEquals(AuthInterceptor.Level.LOGIN, AuthInterceptor.requiredLevel("PUT", "/bookings/B1/cancel"));
        assertEquals(AuthInterceptor.Level.LOGIN, AuthInterceptor.requiredLevel("GET", "/bookings/guest/U1"));
        assertEquals(AuthInterceptor.Level.LOGIN, AuthInterceptor.requiredLevel("POST", "/reviews"));
        assertNull(AuthInterceptor.requiredLevel("GET", "/hotels"));
        assertNull(AuthInterceptor.requiredLevel("GET", "/hotels/H01/rooms/available"));
        assertNull(AuthInterceptor.requiredLevel("GET", "/reviews/hotel/H01"));
        assertNull(AuthInterceptor.requiredLevel("POST", "/auth/login"));
        assertNull(AuthInterceptor.requiredLevel("GET", "/redis/leaderboard/top"));
    }

    @Test
    void missingTokenGives401() {
        ApiException e = assertThrows(ApiException.class, () -> interceptor.preHandle(req("GET", "/bookings", null), new MockHttpServletResponse(), null));
        assertEquals(HttpStatus.UNAUTHORIZED, e.getStatus());
    }

    @Test
    void customerOnAdminRouteGives403() {
        when(users.findUser("U1")).thenReturn(Optional.of(user("CUSTOMER", "active")));
        ApiException e = assertThrows(ApiException.class, () -> interceptor.preHandle(req("GET", "/bookings", tokens.issue("U1")), new MockHttpServletResponse(), null));
        assertEquals(HttpStatus.FORBIDDEN, e.getStatus());
    }

    @Test
    void roleIsReadFromDatabaseNotFromClient() {
        // người dùng từng là ADMIN nhưng đã bị hạ quyền: token cũ không còn quyền quản trị
        when(users.findUser("A1")).thenReturn(Optional.of(user("CUSTOMER", "active")));
        assertThrows(ApiException.class, () -> interceptor.preHandle(req("POST", "/admin/seed", tokens.issue("A1")), new MockHttpServletResponse(), null));
    }

    @Test
    void lockedAccountGives403EvenWithValidToken() {
        when(users.findUser("U2")).thenReturn(Optional.of(user("CUSTOMER", "locked")));
        ApiException e = assertThrows(ApiException.class, () -> interceptor.preHandle(req("POST", "/bookings", tokens.issue("U2")), new MockHttpServletResponse(), null));
        assertEquals(HttpStatus.FORBIDDEN, e.getStatus());
    }

    @Test
    void adminPassesAndAuthUserIsAttached() throws Exception {
        when(users.findUser("A1")).thenReturn(Optional.of(user("ADMIN", "active")));
        MockHttpServletRequest r = req("GET", "/bookings", tokens.issue("A1"));
        assertTrue(interceptor.preHandle(r, new MockHttpServletResponse(), null));
        AuthUser auth = (AuthUser) r.getAttribute(AuthUser.ATTR);
        assertEquals("A1", auth.userId());
        assertTrue(auth.isAdmin());
    }

    @Test
    void publicRouteNeedsNoToken() throws Exception {
        assertTrue(interceptor.preHandle(req("GET", "/hotels", null), new MockHttpServletResponse(), null));
        verifyNoInteractions(users);
    }

    private static MockHttpServletRequest req(String method, String uri, String token) {
        MockHttpServletRequest r = new MockHttpServletRequest(method, uri);
        if (token != null) r.addHeader("Authorization", "Bearer " + token);
        return r;
    }

    private static Map<String, AttributeValue> user(String role, String status) {
        return Map.of("role", AttributeValue.builder().s(role).build(),
                "status", AttributeValue.builder().s(status).build(),
                "name", AttributeValue.builder().s("Test").build(),
                "email", AttributeValue.builder().s("t@example.test").build());
    }
}
