package tools.mk8.db;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseConfigTest {

    @Test
    void parsesPostgresUrlWithCredentials() {
        DatabaseConfig.JdbcParams p = DatabaseConfig.parseDatabaseUrl(
                "postgres://myuser:p%40ssword@db.railway.internal:5432/railway?sslmode=require"
        );
        assertEquals("jdbc:postgresql://db.railway.internal:5432/railway?sslmode=require", p.jdbcUrl());
        assertEquals("myuser", p.username());
        assertEquals("p@ssword", p.password());
    }

    @Test
    void passesThroughJdbcUrl() {
        DatabaseConfig.JdbcParams p = DatabaseConfig.parseDatabaseUrl("jdbc:postgresql://localhost:5432/mk8");
        assertEquals("jdbc:postgresql://localhost:5432/mk8", p.jdbcUrl());
        assertNull(p.username());
        assertNull(p.password());
    }
}
