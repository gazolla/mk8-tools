package tools.mk8.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;

import javax.sql.DataSource;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * Parses Railway/standard PostgreSQL URLs and initializes HikariCP + Flyway.
 */
public final class DatabaseConfig {

    public record JdbcParams(String jdbcUrl, String username, String password) {}

    private DatabaseConfig() {}

    public static JdbcParams parseDatabaseUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("DATABASE_URL is blank");
        }
        String trimmed = rawUrl.trim();
        if (trimmed.startsWith("jdbc:")) {
            return new JdbcParams(trimmed, null, null);
        }
        if (!trimmed.startsWith("postgres://") && !trimmed.startsWith("postgresql://")) {
            throw new IllegalArgumentException("Unsupported DATABASE_URL scheme: " + trimmed);
        }

        URI uri = URI.create(trimmed);
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : 5432;
        String path = uri.getPath() != null && uri.getPath().length() > 1 ? uri.getPath() : "/postgres";
        String query = uri.getRawQuery();

        String username = null;
        String password = null;
        String userInfo = uri.getRawUserInfo();
        if (userInfo != null && !userInfo.isBlank()) {
            int colon = userInfo.indexOf(':');
            if (colon >= 0) {
                username = decode(userInfo.substring(0, colon));
                password = decode(userInfo.substring(colon + 1));
            } else {
                username = decode(userInfo);
            }
        }

        StringBuilder jdbc = new StringBuilder("jdbc:postgresql://")
                .append(host).append(':').append(port).append(path);
        if (query != null && !query.isBlank()) {
            jdbc.append('?').append(query);
        }
        return new JdbcParams(jdbc.toString(), username, password);
    }

    public static HikariDataSource createDataSource(String rawUrl) {
        JdbcParams params = parseDatabaseUrl(rawUrl);
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(params.jdbcUrl());
        if (params.username() != null) {
            config.setUsername(params.username());
        }
        if (params.password() != null) {
            config.setPassword(params.password());
        }
        config.setMaximumPoolSize(10);
        config.setMinimumIdle(2);
        config.setConnectionTimeout(10_000);
        return new HikariDataSource(config);
    }

    public static void migrate(DataSource dataSource) {
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
}
