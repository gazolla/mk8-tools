package tools.mk8;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.mk8.db.DatabaseConfig;
import tools.mk8.db.PostgresRegistryRepository;
import tools.mk8.db.RegistryRepository;

import java.sql.Connection;
import java.sql.Statement;
import java.util.UUID;

/** The same rules on a real Postgres, each test in a schema of its own (needs MK8_TEST_DATABASE_URL, a jdbc: URL with "?"). */
@EnabledIfEnvironmentVariable(named = "MK8_TEST_DATABASE_URL", matches = "jdbc:.*\\?.*")
class VisibilityPostgresTest extends VisibilityTest {

    private final String url = System.getenv("MK8_TEST_DATABASE_URL");
    private final String schema = "vis_" + UUID.randomUUID().toString().replace("-", "");
    private HikariDataSource db;

    @Override
    RegistryRepository newRepository() {
        run("CREATE SCHEMA " + schema);
        db = DatabaseConfig.createDataSource(url + "&currentSchema=" + schema);
        DatabaseConfig.migrate(db);
        return new PostgresRegistryRepository(db, App.createObjectMapper());
    }

    @AfterEach
    void dropSchema() {
        if (db != null) db.close();
        run("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
    }

    private void run(String sql) {
        try (HikariDataSource ds = DatabaseConfig.createDataSource(url); Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute(sql);
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
