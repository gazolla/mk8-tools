package tools.mk8.service;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SessionServiceTest {

    private final SessionService service = new SessionService("0123456789abcdef0123456789abcdef");

    @Test
    void createsAndVerifiesSessionToken() {
        String token = service.createSessionToken(42L, "gazolla");
        Optional<SessionService.SessionUser> user = service.verifySessionToken(token);
        assertTrue(user.isPresent());
        assertEquals(42L, user.get().creatorId());
        assertEquals("gazolla", user.get().username());
    }

    @Test
    void rejectsTamperedToken() {
        String token = service.createSessionToken(42L, "gazolla");
        assertTrue(service.verifySessionToken(token + "tamper").isEmpty());
    }

    @Test
    void createsAndVerifiesCsrfToken() {
        String csrf = service.createCsrfToken(42L);
        assertTrue(service.verifyCsrfToken(42L, csrf));
        assertFalse(service.verifyCsrfToken(99L, csrf));
    }
}
