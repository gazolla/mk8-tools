package tools.mk8;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.javalin.Javalin;
import io.javalin.http.staticfiles.Location;
import io.javalin.json.JavalinJackson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.mk8.config.AppConfig;
import tools.mk8.db.DatabaseConfig;
import tools.mk8.db.InMemoryRegistryRepository;
import tools.mk8.db.PostgresRegistryRepository;
import tools.mk8.db.RegistryRepository;
import tools.mk8.routes.AdminRoutes;
import tools.mk8.routes.ApiRoutes;
import tools.mk8.routes.AuthRoutes;
import tools.mk8.routes.EnterpriseRoutes;
import tools.mk8.routes.WebRoutes;
import tools.mk8.service.BundleValidator;
import tools.mk8.service.PluginService;
import tools.mk8.service.RecipeService;
import tools.mk8.service.RateLimiter;
import tools.mk8.service.SessionService;
import tools.mk8.storage.LocalStorageService;
import tools.mk8.storage.S3StorageService;
import tools.mk8.storage.StorageService;
import tools.mk8.ui.AdminHtmlRenderer;
import tools.mk8.ui.HtmlRenderer;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Main entrypoint for mk8-tools server.
 */
public class App {

    private static final Logger LOG = LoggerFactory.getLogger(App.class);
    private static final SecureRandom NONCE_RANDOM = new SecureRandom();

    public static void main(String[] args) {
        AppConfig config = AppConfig.fromEnv();
        ObjectMapper mapper = createObjectMapper();

        RegistryRepository repository;
        if (config.hasDatabase()) {
            DataSource ds = DatabaseConfig.createDataSource(config.databaseUrl());
            DatabaseConfig.migrate(ds);
            repository = new PostgresRegistryRepository(ds, mapper);
            LOG.info("Connected to PostgreSQL and applied Flyway migrations.");
        } else {
            repository = new InMemoryRegistryRepository();
            LOG.warn("DATABASE_URL not set; running with InMemoryRegistryRepository (dev mode only).");
        }

        StorageService storage;
        if (config.hasS3()) {
            storage = new S3StorageService(
                    config.s3Endpoint(),
                    config.s3Bucket(),
                    config.s3AccessKey(),
                    config.s3SecretKey(),
                    config.s3Region()
            );
            LOG.info("Using S3-compatible bucket storage.");
        } else {
            storage = new LocalStorageService(Path.of(config.localStorageDir()));
            LOG.info("Using local filesystem storage at {}", config.localStorageDir());
        }

        Javalin app = createJavalin(config, mapper, repository, storage);
        app.start(config.port());
        LOG.info("mk8-tools listening on port {}", config.port());
    }

    public static ObjectMapper createObjectMapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    public static Javalin createJavalin(
            AppConfig config,
            ObjectMapper mapper,
            RegistryRepository repository,
            StorageService storage
    ) {
        if (config.isHttps() && config.sessionSecret().length() < 32) {
            throw new IllegalStateException("SESSION_SECRET must be at least 32 characters in HTTPS production.");
        }
        SessionService sessionService = new SessionService(config.sessionSecret());
        BundleValidator validator = new BundleValidator(mapper);
        PluginService pluginService = new PluginService(repository, storage, validator);
        RecipeService recipeService = new RecipeService(repository, mapper);
        RateLimiter rateLimiter = new RateLimiter();
        HtmlRenderer renderer = new HtmlRenderer(mapper, config.enterpriseNavEnabled());
        AdminHtmlRenderer adminRenderer = new AdminHtmlRenderer(mapper);

        AuthRoutes authRoutes = new AuthRoutes(config, repository, sessionService, rateLimiter, mapper);
        ApiRoutes apiRoutes = new ApiRoutes(config, repository, storage, pluginService, recipeService, authRoutes, sessionService, rateLimiter);
        WebRoutes webRoutes = new WebRoutes(config, pluginService, recipeService, authRoutes, sessionService, rateLimiter, renderer, repository);
        AdminRoutes adminRoutes = new AdminRoutes(config, repository, storage, pluginService, recipeService, sessionService, rateLimiter, mapper, adminRenderer);
        EnterpriseRoutes enterpriseRoutes = new EnterpriseRoutes(config, repository, mapper, authRoutes, sessionService, pluginService, recipeService);

        Javalin app = Javalin.create(javalinConfig -> {
            javalinConfig.jsonMapper(new JavalinJackson(mapper, false));
            javalinConfig.staticFiles.add("/public", Location.CLASSPATH);
            javalinConfig.http.maxRequestSize = 6L * 1024 * 1024;
        });

        app.before(ctx -> {
            byte[] nonceBytes = new byte[16];
            NONCE_RANDOM.nextBytes(nonceBytes);
            String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes);
            ctx.attribute("cspNonce", nonce);

            ctx.header("X-Content-Type-Options", "nosniff");
            ctx.header("X-Frame-Options", "DENY");
            ctx.header("Referrer-Policy", "strict-origin-when-cross-origin");
            ctx.header("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
            String cfScript = config.hasCloudflareAnalytics() ? " https://static.cloudflareinsights.com" : "";
            String cfConnect = config.hasCloudflareAnalytics() ? " https://cloudflareinsights.com" : "";
            ctx.header("Content-Security-Policy",
                    "default-src 'self'; "
                    + "img-src 'self' https://avatars.githubusercontent.com data:; "
                    + "style-src 'self' 'unsafe-inline'; "
                    + "script-src 'self' 'nonce-" + nonce + "' https://unpkg.com" + cfScript + "; "
                    + "connect-src 'self'" + cfConnect + "; "
                    + "frame-ancestors 'none'; "
                    + "base-uri 'self'; "
                    + "form-action 'self' https://github.com");
            if (config.isHttps()) {
                ctx.header("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
            }
        });

        authRoutes.register(app);
        apiRoutes.register(app);
        webRoutes.register(app);
        adminRoutes.register(app);
        enterpriseRoutes.register(app);

        return app;
    }
}
