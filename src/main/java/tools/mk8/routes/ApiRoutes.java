package tools.mk8.routes;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import io.javalin.http.UploadedFile;
import tools.mk8.config.AppConfig;
import tools.mk8.db.RegistryRepository;
import tools.mk8.model.Models.*;
import tools.mk8.service.ApiTokens;
import tools.mk8.service.BundleValidator;
import tools.mk8.service.PluginService;
import tools.mk8.service.RateLimiter;
import tools.mk8.service.SessionService;
import tools.mk8.storage.StorageService;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Public JSON API and authenticated publish endpoint consumed by Kiwi and the UI.
 */
public class ApiRoutes {

    private final AppConfig config;
    private final RegistryRepository repository;
    private final StorageService storage;
    private final PluginService pluginService;
    private final AuthRoutes authRoutes;
    private final SessionService sessionService;
    private final RateLimiter rateLimiter;

    public ApiRoutes(
            AppConfig config,
            RegistryRepository repository,
            StorageService storage,
            PluginService pluginService,
            AuthRoutes authRoutes,
            SessionService sessionService,
            RateLimiter rateLimiter
    ) {
        this.config = config;
        this.repository = repository;
        this.storage = storage;
        this.pluginService = pluginService;
        this.authRoutes = authRoutes;
        this.sessionService = sessionService;
        this.rateLimiter = rateLimiter;
    }

    public void register(Javalin app) {
        app.get("/api/health", this::health);
        app.get("/api/stats", this::globalStats);
        app.get("/api/plugins", this::listPlugins);
        app.get("/api/plugins/{id}", this::getPlugin);
        app.get("/api/plugins/{id}/stats", this::pluginStats);
        app.get("/api/plugins/{id}/download", this::downloadLatest);
        app.get("/api/plugins/{id}/versions/{version}/download", this::downloadVersion);
        app.post("/api/plugins", this::publishPlugin);
    }

    private void health(Context ctx) {
        boolean dbOk = repository.isHealthy();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", dbOk);
        body.put("db", dbOk ? "up" : "down");
        body.put("storage", storage.type());
        ctx.status(dbOk ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE).json(body);
    }

    private void listPlugins(Context ctx) {
        PluginFilter filter = PluginFilter.normalized(
                ctx.queryParam("q"),
                ctx.queryParam("type"),
                ctx.queryParam("tag"),
                ctx.queryParam("author"),
                ctx.queryParam("sort"),
                ctx.queryParamAsClass("page", Integer.class).getOrDefault(1),
                ctx.queryParamAsClass("limit", Integer.class).getOrDefault(20)
        );
        PluginPage page = pluginService.search(filter);
        ctx.json(page);
    }

    private void getPlugin(Context ctx) {
        String id = ctx.pathParam("id");
        String version = ctx.queryParam("version");
        Optional<PluginDetail> detailOpt = pluginService.getDetail(id, version, false);
        if (detailOpt.isEmpty()) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Plugin not found"));
            return;
        }
        PluginDetail d = detailOpt.get();
        PluginVersionInfo v = d.version();

        Map<String, Object> versionObj = new LinkedHashMap<>();
        versionObj.put("version", v.version());
        versionObj.put("sha256", v.sha256());
        versionObj.put("sizeBytes", v.sizeBytes());
        versionObj.put("downloadUrl", config.baseUrl() + "/api/plugins/" + d.id() + "/versions/" + v.version() + "/download");
        versionObj.put("manifest", v.manifest());
        versionObj.put("files", v.files());
        if (v.changelog() != null) {
            versionObj.put("changelog", v.changelog());
        }
        versionObj.put("createdAt", v.createdAt());

        List<Map<String, Object>> versionsList = d.versions().stream()
                .map(item -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("version", item.version());
                    m.put("sha256", item.sha256());
                    m.put("sizeBytes", item.sizeBytes());
                    m.put("createdAt", item.createdAt());
                    return m;
                })
                .toList();

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("id", d.id());
        response.put("type", d.type());
        response.put("latestVersion", d.latestVersion());
        response.put("description", d.description());
        response.put("repositoryUrl", d.repositoryUrl());
        response.put("verified", d.verified());
        response.put("downloads", d.downloads());
        response.put("author", d.author());
        response.put("version", versionObj);
        response.put("versions", versionsList);

        ctx.json(response);
    }

    private void downloadLatest(Context ctx) {
        serveDownload(ctx, ctx.pathParam("id"), null);
    }

    private void downloadVersion(Context ctx) {
        serveDownload(ctx, ctx.pathParam("id"), ctx.pathParam("version"));
    }

    private void globalStats(Context ctx) {
        ctx.json(pluginService.getStats(null));
    }

    private void pluginStats(Context ctx) {
        String id = ctx.pathParam("id");
        if (repository.findPluginDetail(id, null).isEmpty()) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Plugin not found"));
            return;
        }
        ctx.json(pluginService.getStats(id));
    }

    private void serveDownload(Context ctx, String id, String version) {
        if (!rateLimiter.allow("download", RateLimiter.clientIp(ctx), 60, 60_000L)) {
            ctx.status(HttpStatus.TOO_MANY_REQUESTS).json(Map.of("error", "Rate limit exceeded"));
            return;
        }
        String country = sanitizeHeaderTag(firstNonBlank(ctx.header("CF-IPCountry"), ctx.header("X-Country-Code")), 8);
        String region = sanitizeHeaderTag(firstNonBlank(ctx.header("CF-Region-Code"), ctx.header("CF-Region")), 32);
        String clientType = classifyClient(ctx.userAgent());
        Optional<PluginService.DownloadBundle> bundleOpt = pluginService.download(id, version, country, region, clientType);
        if (bundleOpt.isEmpty()) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Plugin bundle not found"));
            return;
        }
        PluginService.DownloadBundle b = bundleOpt.get();
        String safeFile = (b.pluginId() + "-" + b.version()).replaceAll("[^a-zA-Z0-9._-]", "_") + ".zip";
        ctx.contentType("application/zip")
                .header("Content-Disposition", "attachment; filename=\"" + safeFile + "\"")
                .header("X-Checksum-Sha256", b.sha256())
                .result(b.bytes());
    }

    private void publishPlugin(Context ctx) {
        if (!rateLimiter.allow("upload", RateLimiter.clientIp(ctx), 10, 60_000L)) {
            ctx.status(HttpStatus.TOO_MANY_REQUESTS).json(Map.of("error", "Upload rate limit exceeded"));
            return;
        }
        // A publishing token (scripts, MK8 applications): no cookie is involved, so no CSRF to check.
        String authorization = ctx.header("Authorization");
        if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String token = authorization.substring(7).trim();
            Optional<SessionService.SessionUser> tokenUser = ApiTokens.looksLikeToken(token)
                    ? repository.findCreatorByApiToken(ApiTokens.hash(token)).map(c -> new SessionService.SessionUser(c.id(), c.username()))
                    : Optional.empty();
            if (tokenUser.isEmpty()) {
                ctx.status(HttpStatus.UNAUTHORIZED).json(Map.of("error", "Invalid or revoked publishing token"));
                return;
            }
            publishAs(ctx, tokenUser.get());
            return;
        }

        Optional<SessionService.SessionUser> userOpt = authRoutes.currentUser(ctx);
        if (userOpt.isEmpty()) {
            ctx.status(HttpStatus.UNAUTHORIZED).json(Map.of("error", "Authentication required"));
            return;
        }
        if (!AuthRoutes.isSameOrigin(ctx, config.baseUrl())) {
            ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", "Cross-origin request rejected"));
            return;
        }

        SessionService.SessionUser user = userOpt.get();
        String csrf = ctx.header("X-CSRF-Token");
        if (csrf == null) {
            csrf = ctx.formParam("csrf_token");
        }
        boolean browserRequest = ctx.header("Origin") != null || ctx.header("Referer") != null || ctx.header("Sec-Fetch-Site") != null;
        if (browserRequest && !sessionService.verifyCsrfToken(user.creatorId(), csrf)) {
            ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", "Invalid or missing CSRF token"));
            return;
        }
        if (csrf != null && !sessionService.verifyCsrfToken(user.creatorId(), csrf)) {
            ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", "Invalid CSRF token"));
            return;
        }
        publishAs(ctx, user);
    }

    /** The upload itself, for a creator already authenticated (session or publishing token). */
    private void publishAs(Context ctx, SessionService.SessionUser user) {
        UploadedFile file = ctx.uploadedFile("bundle");
        if (file == null) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "Missing 'bundle' .zip file"));
            return;
        }
        if (file.size() > BundleValidator.MAX_ZIP_BYTES) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "Bundle exceeds 5 MB limit"));
            return;
        }

        try {
            byte[] zipBytes = file.content().readAllBytes();
            String repositoryUrl = ctx.formParam("repositoryUrl");
            String changelog = ctx.formParam("changelog");
            PluginService.PublishResult result = pluginService.publish(user.creatorId(), zipBytes, repositoryUrl, changelog);
            ctx.status(HttpStatus.CREATED).json(result);
        } catch (BundleValidator.ValidationException e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", e.getMessage()));
        } catch (PluginService.ForbiddenException e) {
            ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", e.getMessage()));
        } catch (PluginService.ConflictException e) {
            ctx.status(HttpStatus.CONFLICT).json(Map.of("error", e.getMessage()));
        } catch (IOException e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "Failed to read uploaded bundle"));
        }
    }

    private static String classifyClient(String ua) {
        if (ua == null || ua.isBlank()) return "unknown";
        String lower = ua.toLowerCase();
        if (lower.contains("kiwi") || lower.contains("mk8")) return "Kiwi";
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
