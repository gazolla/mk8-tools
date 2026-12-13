package tools.mk8.service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * Stateless HMAC-SHA256 session and CSRF token service.
 */
public class SessionService {

    public static final String SESSION_COOKIE = "mk8_session";
    public static final String ADMIN_COOKIE = "mk8_admin";
    private static final long SESSION_TTL_SECONDS = 7 * 24 * 3600L;
    private static final long ADMIN_TTL_SECONDS = 12 * 3600L;

    public record SessionUser(long creatorId, String username) {}

    private final byte[] secretBytes;

    public SessionService(String secret) {
        if (secret == null || secret.length() < 16) {
            throw new IllegalArgumentException("SESSION_SECRET must be at least 16 characters");
        }
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
    }

    public String createSessionToken(long creatorId, String username) {
        long expiresAt = Instant.now().getEpochSecond() + SESSION_TTL_SECONDS;
        String encodedUser = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(username.getBytes(StandardCharsets.UTF_8));
        String payload = creatorId + "." + encodedUser + "." + expiresAt;
        String sig = hmac(payload);
        return payload + "." + sig;
    }

    public Optional<SessionUser> verifySessionToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 4) {
            return Optional.empty();
        }
        String payload = parts[0] + "." + parts[1] + "." + parts[2];
        String expectedSig = hmac(payload);
        if (!constantTimeEquals(expectedSig, parts[3])) {
            return Optional.empty();
        }
        try {
            long creatorId = Long.parseLong(parts[0]);
            String username = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            long expiresAt = Long.parseLong(parts[2]);
            if (Instant.now().getEpochSecond() > expiresAt) {
                return Optional.empty();
            }
            return Optional.of(new SessionUser(creatorId, username));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public String createCsrfToken(long creatorId) {
        String payload = "csrf." + creatorId;
        return hmac(payload);
    }

    public boolean verifyCsrfToken(long creatorId, String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        return constantTimeEquals(createCsrfToken(creatorId), token);
    }

    public String createAdminSessionToken() {
        long expiresAt = Instant.now().getEpochSecond() + ADMIN_TTL_SECONDS;
        String payload = "admin." + expiresAt;
        return payload + "." + hmac(payload);
    }

    public boolean verifyAdminSessionToken(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3 || !"admin".equals(parts[0])) {
            return false;
        }
        String payload = parts[0] + "." + parts[1];
        if (!constantTimeEquals(hmac(payload), parts[2])) {
            return false;
        }
        try {
            long expiresAt = Long.parseLong(parts[1]);
            return Instant.now().getEpochSecond() <= expiresAt;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public String createAdminCsrfToken() {
        return hmac("csrf.admin");
    }

    public boolean verifyAdminCsrfToken(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        return constantTimeEquals(createAdminCsrfToken(), token);
    }

    private String hmac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secretBytes, "HmacSHA256"));
            byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 failure", e);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
