package tools.mk8.config;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Application configuration loaded from environment variables.
 */
public record AppConfig(
        int port,
        String baseUrl,
        String databaseUrl,
        String sessionSecret,
        String githubClientId,
        String githubClientSecret,
        String s3Endpoint,
        String s3Bucket,
        String s3AccessKey,
        String s3SecretKey,
        String s3Region,
        String localStorageDir,
        String cloudflareAnalyticsToken,
        String adminToken,
        String enterpriseBookingUrl,
        String enterpriseContactEmail,
        boolean enterpriseNavEnabled
) {
    private static final SecureRandom RANDOM = new SecureRandom();

    public AppConfig(
            int port,
            String baseUrl,
            String databaseUrl,
            String sessionSecret,
            String githubClientId,
            String githubClientSecret,
            String s3Endpoint,
            String s3Bucket,
            String s3AccessKey,
            String s3SecretKey,
            String s3Region,
            String localStorageDir,
            String cloudflareAnalyticsToken
    ) {
        this(port, baseUrl, databaseUrl, sessionSecret, githubClientId, githubClientSecret,
                s3Endpoint, s3Bucket, s3AccessKey, s3SecretKey, s3Region, localStorageDir,
                cloudflareAnalyticsToken, "", "", "", false);
    }

    public AppConfig(
            int port,
            String baseUrl,
            String databaseUrl,
            String sessionSecret,
            String githubClientId,
            String githubClientSecret,
            String s3Endpoint,
            String s3Bucket,
            String s3AccessKey,
            String s3SecretKey,
            String s3Region,
            String localStorageDir,
            String cloudflareAnalyticsToken,
            String adminToken
    ) {
        this(port, baseUrl, databaseUrl, sessionSecret, githubClientId, githubClientSecret,
                s3Endpoint, s3Bucket, s3AccessKey, s3SecretKey, s3Region, localStorageDir,
                cloudflareAnalyticsToken, adminToken, "", "", false);
    }

    public AppConfig(
            int port,
            String baseUrl,
            String databaseUrl,
            String sessionSecret,
            String githubClientId,
            String githubClientSecret,
            String s3Endpoint,
            String s3Bucket,
            String s3AccessKey,
            String s3SecretKey,
            String s3Region,
            String localStorageDir,
            String cloudflareAnalyticsToken,
            String adminToken,
            String enterpriseBookingUrl,
            String enterpriseContactEmail
    ) {
        this(port, baseUrl, databaseUrl, sessionSecret, githubClientId, githubClientSecret,
                s3Endpoint, s3Bucket, s3AccessKey, s3SecretKey, s3Region, localStorageDir,
                cloudflareAnalyticsToken, adminToken, enterpriseBookingUrl, enterpriseContactEmail, false);
    }

    public static AppConfig fromEnv() {
        int port = parsePort(env("PORT", "8080"));
        String baseUrl = trimTrailingSlash(env("BASE_URL", "http://localhost:" + port));
        String databaseUrl = env("DATABASE_URL", "");
        String sessionSecret = env("SESSION_SECRET", "");
        if (sessionSecret.isBlank()) {
            byte[] randomBytes = new byte[32];
            RANDOM.nextBytes(randomBytes);
            sessionSecret = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
        }

        String githubClientId = env("GITHUB_CLIENT_ID", "");
        String githubClientSecret = env("GITHUB_CLIENT_SECRET", "");

        String s3Endpoint = firstNonBlank(env("S3_ENDPOINT", ""), env("BUCKET_ENDPOINT", ""), env("AWS_ENDPOINT_URL", ""));
        String s3Bucket = firstNonBlank(env("BUCKET_NAME", ""), env("S3_BUCKET", ""), env("AWS_S3_BUCKET_NAME", ""));
        String s3AccessKey = firstNonBlank(env("BUCKET_ACCESS_KEY_ID", ""), env("S3_ACCESS_KEY_ID", ""), env("AWS_ACCESS_KEY_ID", ""));
        String s3SecretKey = firstNonBlank(env("BUCKET_SECRET_ACCESS_KEY", ""), env("S3_SECRET_ACCESS_KEY", ""), env("AWS_SECRET_ACCESS_KEY", ""));
        String s3Region = firstNonBlank(env("BUCKET_REGION", ""), env("S3_REGION", ""), env("AWS_REGION", ""), "us-east-1");
        String localStorageDir = env("LOCAL_STORAGE_DIR", "./storage");
        String cloudflareAnalyticsToken = env("CLOUDFLARE_ANALYTICS_TOKEN", "");
        String adminToken = env("ADMIN_TOKEN", "");
        String enterpriseBookingUrl = env("ENTERPRISE_BOOKING_URL", "");
        String enterpriseContactEmail = env("ENTERPRISE_CONTACT_EMAIL", "");
        boolean enterpriseNavEnabled = "true".equalsIgnoreCase(env("ENTERPRISE_NAV_ENABLED", "false"));

        return new AppConfig(
                port, baseUrl, databaseUrl, sessionSecret,
                githubClientId, githubClientSecret,
                s3Endpoint, s3Bucket, s3AccessKey, s3SecretKey, s3Region, localStorageDir,
                cloudflareAnalyticsToken, adminToken, enterpriseBookingUrl, enterpriseContactEmail, enterpriseNavEnabled
        );
    }

    public boolean hasAdminToken() {
        return adminToken != null && !adminToken.isBlank();
    }

    public boolean hasCloudflareAnalytics() {
        return cloudflareAnalyticsToken != null && !cloudflareAnalyticsToken.isBlank();
    }

    public boolean hasDatabase() {
        return databaseUrl != null && !databaseUrl.isBlank();
    }

    public boolean hasS3() {
        return s3Bucket != null && !s3Bucket.isBlank()
                && s3AccessKey != null && !s3AccessKey.isBlank()
                && s3SecretKey != null && !s3SecretKey.isBlank();
    }

    public boolean hasGithubOAuth() {
        return githubClientId != null && !githubClientId.isBlank()
                && githubClientSecret != null && !githubClientSecret.isBlank();
    }

    public boolean isHttps() {
        return baseUrl != null && baseUrl.startsWith("https://");
    }

    private static int parsePort(String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return 8080;
        }
    }

    private static String env(String key, String defaultVal) {
        String val = System.getenv(key);
        return val != null ? val.trim() : defaultVal;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    private static String trimTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
