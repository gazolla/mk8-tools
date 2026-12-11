package tools.mk8.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Publishing tokens: {@code mk8_} + 32 random bytes (base64url). The registry keeps only their
 * SHA-256, so a stolen database cannot publish; the token is shown once, when created.
 */
public final class ApiTokens {

    private static final SecureRandom RANDOM = new SecureRandom();
    public static final String PREFIX = "mk8_";
    public static final int MAX_PER_CREATOR = 10;

    private ApiTokens() {}

    public static String newToken() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** What a list shows of a token: its first characters only. */
    public static String displayPrefix(String token) {
        return token.substring(0, Math.min(token.length(), PREFIX.length() + 6));
    }

    public static boolean looksLikeToken(String s) {
        return s != null && s.startsWith(PREFIX) && s.length() >= PREFIX.length() + 40 && s.length() <= 80
                && s.substring(PREFIX.length()).matches("[A-Za-z0-9_-]+");
    }
}
