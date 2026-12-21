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
import tools.mk8.service.RecipeService;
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
    private final RecipeService recipeService;
    private final AuthRoutes authRoutes;
    private final SessionService sessionService;
    private final RateLimiter rateLimiter;

    public ApiRoutes(
            AppConfig config,
            RegistryRepository repository,
            StorageService storage,
            PluginService pluginService,
            RecipeService recipeService,
            AuthRoutes authRoutes,
            SessionService sessionService,
            RateLimiter rateLimiter
    ) {
        this.config = config;
        this.repository = repository;
        this.storage = storage;
        this.pluginService = pluginService;
        this.recipeService = recipeService;
        this.authRoutes = authRoutes;
        this.sessionService = sessionService;
        this.rateLimiter = rateLimiter;
    }

    public void register(Javalin app) {
        app.get("/api/health", this::health);
        app.get("/api/stats", this::globalStats);
        app.get("/api/stats/installers", this::installerStats);
        app.get("/api/plugins", this::listPlugins);
        app.get("/api/plugins/{id}", this::getPlugin);
        app.get("/api/plugins/{id}/stats", this::pluginStats);
        app.get("/api/plugins/{id}/download", this::downloadLatest);
        app.get("/api/plugins/{id}/versions/{version}/download", this::downloadVersion);
        app.post("/api/plugins", this::publishPlugin);
        app.get("/api/recipes", this::listRecipes);
        app.get("/api/recipes/{name}", this::getRecipe);
        app.get("/api/recipes/{name}/versions/{version}", this::downloadRecipe);
        app.get("/api/recipes/{name}/versions/{version}/readme", this::recipeReadme);
        app.post("/api/recipes", this::publishRecipe);
        app.get("/api/me", this::me);
    }

    private Optional<EnterpriseOrg> enterpriseOrg(Context ctx) {
        String authorization = ctx.header("Authorization");
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) return Optional.empty();
        String token = authorization.substring(7).trim();
        if (!ApiTokens.looksLikeEnterpriseToken(token)) return Optional.empty();
        return repository.findActiveEnterpriseOrgByToken(ApiTokens.hash(token));
    }

    private boolean canSeePlugin(String pluginId, Optional<EnterpriseOrg> callerOrg) {
        return RegistryRepository.isVisibleTo(
                repository.getPluginVisibility(pluginId),
                repository.getPluginOrgId(pluginId),
                callerOrg);
    }

    private boolean canSeeRecipe(String recipeName, Optional<EnterpriseOrg> callerOrg) {
        return RegistryRepository.isVisibleTo(
                repository.getRecipeVisibility(recipeName),
                repository.getRecipeOrgId(recipeName),
                callerOrg);
    }

    // ── Recipes ──────────────────────────────────────────────────────────────

    private void listRecipes(Context ctx) {
        Optional<EnterpriseOrg> org = enterpriseOrg(ctx);
        List<Map<String, Object>> items = recipeService.search(ctx.queryParam("q")).stream()
                .filter(r -> canSeeRecipe(r.name(), org))
                .map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", r.name());
                    m.put("latestVersion", r.latestVersion());
                    m.put("description", r.description());
                    m.put("author", r.author());
                    m.put("plugins", r.plugins());
                    m.put("downloads", r.downloads());
                    m.put("updatedAt", r.updatedAt());
                    m.put("manual", r.manual());
                    return m;
                }).toList();
        ctx.json(Map.of("items", items, "total", items.size()));
    }

    private void getRecipe(Context ctx) {
        String name = ctx.pathParam("name");
        if (!canSeeRecipe(name, enterpriseOrg(ctx))) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Recipe not found"));
            return;
        }
        Optional<RecipeDetail> d = recipeService.find(name, ctx.queryParam("version"));
        if (d.isEmpty()) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Recipe not found"));
            return;
        }
        RecipeDetail r = d.get();
        Map<String, Object> version = new LinkedHashMap<>();
        version.put("version", r.version().version());
        version.put("recipe", r.version().recipe());
        version.put("recipeUrl", config.baseUrl() + "/api/recipes/" + r.name() + "/versions/" + r.version().version());
        version.put("createdAt", r.version().createdAt());
        if (r.version().readme() != null)
            version.put("readmeUrl", config.baseUrl() + "/api/recipes/" + r.name() + "/versions/" + r.version().version() + "/readme");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", r.name());
        out.put("latestVersion", r.latestVersion());
        out.put("description", r.description());
        out.put("author", r.author());
        out.put("downloads", r.downloads());
        out.put("version", version);
        out.put("versions", r.versions().stream().map(v -> Map.of("version", v.version(), "createdAt", v.createdAt())).toList());
        ctx.json(out);
    }

    /** A version's manual, as published (Markdown); 404 when it has none. Not counted as a download. */
    private void recipeReadme(Context ctx) {
        String name = ctx.pathParam("name");
        if (!canSeeRecipe(name, enterpriseOrg(ctx))) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "This recipe version has no manual"));
            return;
        }
        Optional<String> md = recipeService.find(name, ctx.pathParam("version"))
                .filter(d -> d.version().version().equals(ctx.pathParam("version")))
                .map(d -> d.version().readme());
        if (md.isEmpty()) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "This recipe version has no manual"));
            return;
        }
        ctx.contentType("text/markdown; charset=utf-8").result(md.get());
    }

    /** The recipe JSON itself, as published: what `jbang mk8 new <recipe>` fetches. */
    private void downloadRecipe(Context ctx) {
        String name = ctx.pathParam("name");
        if (!canSeeRecipe(name, enterpriseOrg(ctx))) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Recipe version not found"));
            return;
        }
        Optional<com.fasterxml.jackson.databind.JsonNode> r = recipeService.download(name, ctx.pathParam("version"));
        if (r.isEmpty()) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Recipe version not found"));
            return;
        }
        ctx.json(r.get());
    }

    private void publishRecipe(Context ctx) {
        if (!rateLimiter.allow("upload", RateLimiter.clientIp(ctx), 10, 60_000L)) {
            ctx.status(HttpStatus.TOO_MANY_REQUESTS).json(Map.of("error", "Upload rate limit exceeded"));
            return;
        }
        Optional<SessionService.SessionUser> user = writer(ctx);
        if (user.isEmpty()) return;
        try {
            // The recipe JSON as the body, or multipart: "recipe" (the JSON) and, optionally, "readme" (its manual).
            String type = ctx.contentType() == null ? "" : ctx.contentType().toLowerCase(java.util.Locale.ROOT);
            byte[] body, readme = null;
            if (type.startsWith("multipart/form-data")) {
                UploadedFile recipe = ctx.uploadedFile("recipe"), manual = ctx.uploadedFile("readme");
                if (recipe == null) {
                    ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "Missing 'recipe' (the recipe JSON)"));
                    return;
                }
                if (recipe.size() > RecipeService.MAX_BYTES || (manual != null && manual.size() > RecipeService.README_MAX_BYTES)) {
                    ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "A recipe is at most " + RecipeService.MAX_BYTES / 1024
                            + " KB and its README.md at most " + RecipeService.README_MAX_BYTES / 1024 + " KB."));
                    return;
                }
                body = recipe.content().readAllBytes();
                if (manual != null) readme = manual.content().readAllBytes();
            } else {
                body = ctx.bodyAsBytes();
            }
            ctx.status(HttpStatus.CREATED).json(recipeService.publish(user.get().creatorId(), body, readme));
        } catch (BundleValidator.ValidationException e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", e.getMessage()));
        } catch (PluginService.ForbiddenException e) {
            ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", e.getMessage()));
        } catch (PluginService.ConflictException e) {
            ctx.status(HttpStatus.CONFLICT).json(Map.of("error", e.getMessage()));
        } catch (java.io.IOException e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "Could not read the upload"));
        }
    }

    /** Who a publishing token (or the session) belongs to: an MK8 application checks authorship with it. */
    private void me(Context ctx) {
        Optional<SessionService.SessionUser> user = tokenUser(ctx);
        if (user == null) return;                                       // a bad token: already answered
        if (user.isEmpty()) user = authRoutes.currentUser(ctx);
        if (user.isEmpty()) {
            ctx.status(HttpStatus.UNAUTHORIZED).json(Map.of("error", "Authentication required"));
            return;
        }
        ctx.json(Map.of("username", user.get().username()));
    }

    /**
     * The creator behind a publishing token in the Authorization header: empty when there is none;
     * null when there is one and it is invalid (401 already answered).
     */
    private Optional<SessionService.SessionUser> tokenUser(Context ctx) {
        String authorization = ctx.header("Authorization");
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) return Optional.empty();
        String token = authorization.substring(7).trim();
        Optional<SessionService.SessionUser> u = ApiTokens.looksLikeToken(token)
                ? repository.findCreatorByApiToken(ApiTokens.hash(token)).map(c -> new SessionService.SessionUser(c.id(), c.username()))
                : Optional.empty();
        if (u.isEmpty()) {
            ctx.status(HttpStatus.UNAUTHORIZED).json(Map.of("error", "Invalid or revoked publishing token"));
            return null;
        }
        return u;
    }

    /**
     * The creator allowed to write: a publishing token (scripts, MK8 applications: no cookie, so no
     * CSRF), or the browser session with its CSRF token. Empty when the request was refused (answered).
     */
    private Optional<SessionService.SessionUser> writer(Context ctx) {
        Optional<SessionService.SessionUser> byToken = tokenUser(ctx);
        if (byToken == null) return Optional.empty();
        if (byToken.isPresent()) return byToken;

        Optional<SessionService.SessionUser> userOpt = authRoutes.currentUser(ctx);
        if (userOpt.isEmpty()) {
            ctx.status(HttpStatus.UNAUTHORIZED).json(Map.of("error", "Authentication required"));
            return Optional.empty();
        }
        if (!AuthRoutes.isSameOrigin(ctx, config.baseUrl())) {
            ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", "Cross-origin request rejected"));
            return Optional.empty();
        }
        SessionService.SessionUser user = userOpt.get();
        String csrf = ctx.header("X-CSRF-Token");
        if (csrf == null) {
            csrf = ctx.formParam("csrf_token");
        }
        boolean browserRequest = ctx.header("Origin") != null || ctx.header("Referer") != null || ctx.header("Sec-Fetch-Site") != null;
        if (browserRequest && !sessionService.verifyCsrfToken(user.creatorId(), csrf)) {
            ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", "Invalid or missing CSRF token"));
            return Optional.empty();
        }
        if (csrf != null && !sessionService.verifyCsrfToken(user.creatorId(), csrf)) {
            ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", "Invalid CSRF token"));
            return Optional.empty();
        }
        return Optional.of(user);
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
        Optional<EnterpriseOrg> org = enterpriseOrg(ctx);
        List<PluginSummary> visible = page.items().stream()
                .filter(p -> canSeePlugin(p.id(), org))
                .toList();
        if (visible.size() == page.items().size()) {
            ctx.json(page);
        } else {
            ctx.json(new PluginPage(visible, Math.max(visible.size(), page.total() - (page.items().size() - visible.size())), page.page(), page.limit()));
        }
    }

    private void getPlugin(Context ctx) {
        String id = ctx.pathParam("id");
        if (!canSeePlugin(id, enterpriseOrg(ctx))) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Plugin not found"));
            return;
        }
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
        if (v.manifest().path("derivedFrom").isTextual()) {
            response.put("derivedFrom", v.manifest().get("derivedFrom").asText());   // the original, "id@version"
        }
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

    private void installerStats(Context ctx) {
        ctx.json(pluginService.getInstallerStats());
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
        if (!canSeePlugin(id, enterpriseOrg(ctx))) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Plugin bundle not found"));
            return;
        }
        if (RequestMeta.isCrawler(ctx)) {
            ctx.status(HttpStatus.FORBIDDEN).json(Map.of("error", "Automated crawlers cannot download plugin bundles"));
            return;
        }
        if (!rateLimiter.allow("download", RateLimiter.clientIp(ctx), 60, 60_000L)) {
            ctx.status(HttpStatus.TOO_MANY_REQUESTS).json(Map.of("error", "Rate limit exceeded"));
            return;
        }
        String country = RequestMeta.country(ctx);
        String region = RequestMeta.region(ctx);
        String clientType = RequestMeta.clientType(ctx);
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
        writer(ctx).ifPresent(user -> publishAs(ctx, user));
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
}
