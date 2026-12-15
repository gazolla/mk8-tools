package tools.mk8.routes;

import io.javalin.http.Context;

import java.util.List;
import java.util.Locale;

/**
 * Shared privacy-preserving request metadata helpers (no raw IP stored).
 */
public final class RequestMeta {

    private static final List<String> CRAWLER_SIGNATURES = List.of(
            "googlebot", "googleother", "bingbot", "applebot", "gptbot", "claudebot",
            "ccbot", "bytespider", "perplexitybot", "grok-agent", "manus-user",
            "webmcpindexbot", "meta-externalagent", "xdns-brand", "duckduckbot",
            "slurp", "yandex", "baiduspider", "ahrefsbot", "semrushbot",
            "crawler", "spider", "scraper"
    );

    private RequestMeta() {}

    public static boolean isCrawler(Context ctx) {
        String ua = ctx.userAgent();
        if (ua == null || ua.isBlank()) return false;
        String lower = ua.toLowerCase(Locale.ROOT);
        if (lower.contains("mk8") || lower.contains("kiwi")) return false;
        for (String sig : CRAWLER_SIGNATURES) {
            if (lower.contains(sig)) return true;
        }
        return false;
    }

    public static String country(Context ctx) {
        return sanitizeHeaderTag(firstNonBlank(ctx.header("CF-IPCountry"), ctx.header("X-Country-Code")), 8);
    }

    public static String region(Context ctx) {
        return sanitizeHeaderTag(firstNonBlank(ctx.header("CF-Region-Code"), ctx.header("CF-Region")), 32);
    }

    public static String clientType(Context ctx) {
        String ua = ctx.userAgent();
        if (ua == null || ua.isBlank()) return "unknown";
        String lower = ua.toLowerCase();
        if (lower.contains("kiwi") || lower.contains("mk8")) return "Kiwi";
        if (lower.contains("powershell")) return "PowerShell";
        if (lower.contains("curl")) return "curl";
        if (lower.contains("java")) return "Java";
        if (lower.contains("mozilla") || lower.contains("chrome") || lower.contains("safari") || lower.contains("firefox")) return "Browser";
        return "Other";
    }

    private static String sanitizeHeaderTag(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) return null;
        String clean = raw.trim().replaceAll("[^a-zA-Z0-9_-]", "");
        if (clean.isEmpty()) return null;
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b != null && !b.isBlank() ? b : null;
    }
}
