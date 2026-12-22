package tools.mk8.routes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.Cookie;
import io.javalin.http.SameSite;
import io.javalin.http.UploadedFile;
import tools.mk8.config.AppConfig;
import tools.mk8.db.RegistryRepository;
import tools.mk8.db.Viewer;
import tools.mk8.model.Models.*;
import tools.mk8.service.ApiTokens;
import tools.mk8.service.PluginService;
import tools.mk8.service.RateLimiter;
import tools.mk8.service.RecipeService;
import tools.mk8.service.SessionService;
import tools.mk8.storage.StorageService;
import tools.mk8.ui.AdminHtmlRenderer;
import tools.mk8.ui.HtmlRenderer.Lang;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Token-protected admin console (/admin) and JSON management API (/api/admin/*).
 */
public class AdminRoutes {

    private static final long LOGIN_WINDOW_MS = 5 * 60_000L;
    private static final int LOGIN_MAX_ATTEMPTS = 5;

    private final AppConfig config;
    private final RegistryRepository repository;
    private final StorageService storage;
    private final PluginService pluginService;
    private final RecipeService recipeService;
    private final SessionService sessionService;
    private final RateLimiter rateLimiter;
    private final ObjectMapper mapper;
    private final AdminHtmlRenderer renderer;

    public AdminRoutes(
            AppConfig config,
            RegistryRepository repository,
            StorageService storage,
            PluginService pluginService,
            RecipeService recipeService,
            SessionService sessionService,
            RateLimiter rateLimiter,
            ObjectMapper mapper,
            AdminHtmlRenderer renderer
    ) {
        this.config = config;
        this.repository = repository;
        this.storage = storage;
        this.pluginService = pluginService;
        this.recipeService = recipeService;
        this.sessionService = sessionService;
        this.rateLimiter = rateLimiter;
        this.mapper = mapper;
        this.renderer = renderer;
    }

    public void register(Javalin app) {
        app.before("/admin", this::setNoStoreHeaders);
        app.before("/admin/*", this::setNoStoreHeaders);
        app.before("/api/admin/*", this::setNoStoreHeaders);

        // Web UI
        app.get("/admin", this::showAdmin);
        app.post("/admin/login", this::login);
        app.post("/admin/logout", this::logout);

        app.post("/admin/users/create", this::webCreateUser);
        app.post("/admin/users/{id}/update", this::webUpdateUser);
        app.post("/admin/users/{id}/delete", this::webDeleteUser);

        app.post("/admin/plugins/create", this::webCreatePlugin);
        app.post("/admin/plugins/{id}/update", this::webUpdatePlugin);
        app.post("/admin/plugins/{id}/verify", this::webVerifyPlugin);
        app.post("/admin/plugins/{id}/delete", this::webDeletePlugin);
        app.post("/admin/plugins/{id}/versions/{version}/delete", this::webDeletePluginVersion);

        app.post("/admin/recipes/create", this::webCreateRecipe);
        app.post("/admin/recipes/{name}/update", this::webUpdateRecipe);
        app.post("/admin/recipes/{name}/delete", this::webDeleteRecipe);
        app.post("/admin/recipes/{name}/versions/{version}/delete", this::webDeleteRecipeVersion);

        app.post("/admin/tokens/create", this::webCreateToken);
        app.post("/admin/tokens/{id}/update", this::webUpdateToken);
        app.post("/admin/tokens/{id}/delete", this::webDeleteToken);

        // JSON API
        app.get("/api/admin/dashboard", this::apiDashboard);

        app.get("/api/admin/users", this::apiListUsers);
        app.post("/api/admin/users", this::apiCreateUser);
        app.put("/api/admin/users/{id}", this::apiUpdateUser);
        app.delete("/api/admin/users/{id}", this::apiDeleteUser);

        app.get("/api/admin/plugins", this::apiListPlugins);
        app.put("/api/admin/plugins/{id}", this::apiUpdatePlugin);
        app.delete("/api/admin/plugins/{id}", this::apiDeletePlugin);
        app.delete("/api/admin/plugins/{id}/versions/{version}", this::apiDeletePluginVersion);

        app.get("/api/admin/recipes", this::apiListRecipes);
        app.post("/api/admin/recipes", this::apiCreateRecipe);
        app.put("/api/admin/recipes/{name}", this::apiUpdateRecipe);
        app.delete("/api/admin/recipes/{name}", this::apiDeleteRecipe);
        app.delete("/api/admin/recipes/{name}/versions/{version}", this::apiDeleteRecipeVersion);

        app.get("/api/admin/tokens", this::apiListTokens);
        app.post("/api/admin/tokens", this::apiCreateToken);
        app.put("/api/admin/tokens/{id}", this::apiUpdateToken);
        app.delete("/api/admin/tokens/{id}", this::apiDeleteToken);
    }

    private void setNoStoreHeaders(Context ctx) {
        ctx.header("Cache-Control", "no-store");
        ctx.header("X-Robots-Tag", "noindex, nofollow");
    }

    // ── Web Auth ─────────────────────────────────────────────────────────────

    private void showAdmin(Context ctx) {
        Lang lang = resolveLang(ctx);
        if (!config.hasAdminToken()) {
            renderHtml(ctx, 503, renderer.renderNotConfigured(lang));
            return;
        }
        if (!isAdminSessionValid(ctx)) {
            renderHtml(ctx, 200, renderer.renderLogin(ctx.queryParam("error"), lang));
            return;
        }
        String tab = ctx.queryParam("tab");
        String editPlugin = ctx.queryParam("editPlugin");
        String editRecipe = ctx.queryParam("editRecipe");
        String editUser = ctx.queryParam("editUser");

        AdminDashboardStats stats = repository.getAdminDashboardStats();
        List<AdminCreatorView> creators = repository.listAllCreators();
        List<PluginSummary> plugins = repository.searchPlugins(PluginFilter.normalized(null, null, null, null, "recent", 1, 100)).items();
        List<RecipeSummary> recipes = repository.searchRecipes(null);
        List<AdminTokenView> tokens = repository.listAllApiTokens();

        PluginDetail editingPlugin = editPlugin != null && !editPlugin.isBlank()
                ? pluginService.getDetail(editPlugin, null, false, Viewer.ADMIN).orElse(null) : null;
        RecipeDetail editingRecipe = editRecipe != null && !editRecipe.isBlank()
                ? recipeService.find(editRecipe, null, Viewer.ADMIN).orElse(null) : null;
        AdminCreatorView editingUserView = null;
        if (editUser != null && !editUser.isBlank()) {
            try {
                long uid = Long.parseLong(editUser);
                editingUserView = creators.stream().filter(c -> c.id() == uid).findFirst().orElse(null);
            } catch (NumberFormatException ignored) {}
        }

        String html = renderer.renderConsole(
                tab,
                sessionService.createAdminCsrfToken(),
                ctx.queryParam("flash"),
                ctx.queryParam("error"),
                ctx.queryParam("newToken"),
                stats, creators, plugins, recipes, tokens,
                editingPlugin, editingRecipe, editingUserView,
                repository.isHealthy(), storage, config, lang
        );
        renderHtml(ctx, 200, html);
    }

    private void login(Context ctx) {
        Lang lang = resolveLang(ctx);
        if (!config.hasAdminToken()) {
            renderHtml(ctx, 503, renderer.renderNotConfigured(lang));
            return;
        }
        String ip = RateLimiter.clientIp(ctx);
        if (!rateLimiter.allow("admin-login", ip, LOGIN_MAX_ATTEMPTS, LOGIN_WINDOW_MS)) {
            renderHtml(ctx, 429, renderer.renderLogin(lang == Lang.PT
                    ? "Muitas tentativas. Aguarde alguns minutos."
                    : "Too many attempts. Please wait a few minutes.", lang));
            return;
        }
        String provided = ctx.formParam("token");
        if (!verifyAdminToken(provided)) {
            renderHtml(ctx, 401, renderer.renderLogin(lang == Lang.PT
                    ? "Token administrativo inválido."
                    : "Invalid admin token.", lang));
            return;
        }
        Cookie cookie = new Cookie(SessionService.ADMIN_COOKIE, sessionService.createAdminSessionToken());
        cookie.setPath("/admin");
        cookie.setHttpOnly(true);
        cookie.setSecure(config.isHttps());
        cookie.setSameSite(SameSite.STRICT);
        cookie.setMaxAge(12 * 3600);
        ctx.cookie(cookie);
        ctx.redirect("/admin");
    }

    private void logout(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        Cookie cookie = new Cookie(SessionService.ADMIN_COOKIE, "");
        cookie.setPath("/admin");
        cookie.setHttpOnly(true);
        cookie.setSecure(config.isHttps());
        cookie.setSameSite(SameSite.STRICT);
        cookie.setMaxAge(0);
        ctx.cookie(cookie);
        ctx.redirect("/admin");
    }

    // ── Web CRUD: Users ──────────────────────────────────────────────────────

    private void webCreateUser(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            long githubId = Long.parseLong(requireNonBlank(ctx.formParam("githubId"), "githubId"));
            String username = requireNonBlank(ctx.formParam("username"), "username");
            String displayName = emptyToNull(ctx.formParam("displayName"));
            String profileUrl = emptyToNull(ctx.formParam("profileUrl"));
            if (profileUrl == null) {
                profileUrl = "https://github.com/" + username;
            }
            repository.createCreatorAdmin(githubId, username, displayName, null, profileUrl);
            redirectFlash(ctx, "users", "User @" + username + " created.");
        } catch (Exception e) {
            redirectError(ctx, "users", e.getMessage());
        }
    }

    private void webUpdateUser(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            long id = Long.parseLong(ctx.pathParam("id"));
            String username = requireNonBlank(ctx.formParam("username"), "username");
            String displayName = emptyToNull(ctx.formParam("displayName"));
            String avatarUrl = emptyToNull(ctx.formParam("avatarUrl"));
            String profileUrl = emptyToNull(ctx.formParam("profileUrl"));
            if (repository.updateCreatorAdmin(id, username, displayName, avatarUrl, profileUrl).isEmpty()) {
                redirectError(ctx, "users", "User not found.");
                return;
            }
            redirectFlash(ctx, "users", "User @" + username + " updated.");
        } catch (Exception e) {
            redirectError(ctx, "users", e.getMessage());
        }
    }

    private void webDeleteUser(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            long id = Long.parseLong(ctx.pathParam("id"));
            if (!repository.deleteCreatorAdmin(id)) {
                redirectError(ctx, "users", "User not found.");
                return;
            }
            redirectFlash(ctx, "users", "User deleted.");
        } catch (Exception e) {
            redirectError(ctx, "users", e.getMessage());
        }
    }

    // ── Web CRUD: Plugins ────────────────────────────────────────────────────

    private void webCreatePlugin(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            long authorId = Long.parseLong(requireNonBlank(ctx.formParam("authorId"), "authorId"));
            Creator author = repository.findCreatorById(authorId)
                    .orElseThrow(() -> new IllegalArgumentException("Creator not found"));
            UploadedFile file = ctx.uploadedFile("bundle");
            if (file == null || file.size() == 0) {
                throw new IllegalArgumentException("Bundle .zip file is required");
            }
            byte[] bytes = file.content().readAllBytes();
            PluginService.PublishResult result = pluginService.publish(
                    author.id(),
                    bytes,
                    emptyToNull(ctx.formParam("repositoryUrl")),
                    emptyToNull(ctx.formParam("changelog"))
            );
            redirectFlash(ctx, "plugins", "Published " + result.id() + "@" + result.version() + ".");
        } catch (IOException | RuntimeException e) {
            redirectError(ctx, "plugins", e.getMessage());
        }
    }

    private void webUpdatePlugin(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            String id = ctx.pathParam("id");
            long authorId = Long.parseLong(requireNonBlank(ctx.formParam("authorId"), "authorId"));
            String type = requireNonBlank(ctx.formParam("type"), "type");
            String description = requireNonBlank(ctx.formParam("description"), "description");
            String repoUrl = emptyToNull(ctx.formParam("repositoryUrl"));
            boolean verified = "true".equalsIgnoreCase(ctx.formParam("verified"));
            List<String> tags = parseCsv(ctx.formParam("tags"));
            List<String> caps = parseCsv(ctx.formParam("capabilities"));
            if (!repository.updatePluginAdmin(id, authorId, type, description, repoUrl, verified, tags, caps)) {
                redirectError(ctx, "plugins", "Plugin not found.");
                return;
            }
            redirectFlash(ctx, "plugins", "Plugin " + id + " updated.");
        } catch (Exception e) {
            redirectError(ctx, "plugins", e.getMessage());
        }
    }

    private void webVerifyPlugin(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            String id = ctx.pathParam("id");
            boolean verified = Boolean.parseBoolean(ctx.formParam("verified"));
            PluginDetail detail = pluginService.getDetail(id, null, false, Viewer.ADMIN)
                    .orElseThrow(() -> new IllegalArgumentException("Plugin not found"));
            long authorId = repository.findPluginAuthorId(id)
                    .orElseThrow(() -> new IllegalArgumentException("Author not found"));
            List<String> tags = detail.version() != null && detail.version().manifest() != null
                    ? jsonList(detail.version().manifest().get("tags")) : List.of();
            List<String> caps = detail.version() != null && detail.version().manifest() != null
                    ? jsonList(detail.version().manifest().get("capabilities")) : List.of();
            repository.updatePluginAdmin(id, authorId, detail.type(), detail.description(), detail.repositoryUrl(), verified, tags, caps);
            redirectFlash(ctx, "plugins", id + (verified ? " verified." : " unverified."));
        } catch (Exception e) {
            redirectError(ctx, "plugins", e.getMessage());
        }
    }

    private void webDeletePlugin(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            String id = ctx.pathParam("id");
            List<String> keys = repository.deletePluginAdmin(id);
            keys.forEach(storage::delete);
            redirectFlash(ctx, "plugins", "Plugin " + id + " deleted.");
        } catch (Exception e) {
            redirectError(ctx, "plugins", e.getMessage());
        }
    }

    private void webDeletePluginVersion(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            String id = ctx.pathParam("id");
            String version = ctx.pathParam("version");
            Optional<String> key = repository.deletePluginVersionAdmin(id, version);
            if (key.isEmpty()) {
                redirectError(ctx, "plugins", "Plugin version not found.");
                return;
            }
            storage.delete(key.get());
            redirectFlash(ctx, "plugins", "Deleted " + id + "@" + version + ".");
        } catch (Exception e) {
            redirectError(ctx, "plugins", e.getMessage());
        }
    }

    // ── Web CRUD: Recipes ────────────────────────────────────────────────────

    private void webCreateRecipe(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            long authorId = Long.parseLong(requireNonBlank(ctx.formParam("authorId"), "authorId"));
            repository.findCreatorById(authorId)
                    .orElseThrow(() -> new IllegalArgumentException("Creator not found"));
            String json = requireNonBlank(ctx.formParam("recipeJson"), "recipeJson");
            RecipeService.PublishResult result = recipeService.publish(authorId, json.getBytes(StandardCharsets.UTF_8));
            redirectFlash(ctx, "recipes", "Recipe " + result.name() + "@" + result.version() + " saved.");
        } catch (Exception e) {
            redirectError(ctx, "recipes", e.getMessage());
        }
    }

    private void webUpdateRecipe(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            String name = ctx.pathParam("name");
            long authorId = Long.parseLong(requireNonBlank(ctx.formParam("authorId"), "authorId"));
            String description = requireNonBlank(ctx.formParam("description"), "description");
            String jsonRaw = requireNonBlank(ctx.formParam("recipeJson"), "recipeJson");
            JsonNode json = mapper.readTree(jsonRaw);
            List<String> plugins = jsonList(json.get("plugins"));
            requireSameRecipe(name, json);
            if (!repository.updateRecipeAdmin(name, authorId, description, plugins, json)) {
                redirectError(ctx, "recipes", "Recipe not found.");
                return;
            }
            redirectFlash(ctx, "recipes", "Recipe " + name + " updated.");
        } catch (Exception e) {
            redirectError(ctx, "recipes", e.getMessage());
        }
    }

    private void webDeleteRecipe(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            String name = ctx.pathParam("name");
            if (!repository.deleteRecipeAdmin(name)) {
                redirectError(ctx, "recipes", "Recipe not found.");
                return;
            }
            redirectFlash(ctx, "recipes", "Recipe " + name + " deleted.");
        } catch (Exception e) {
            redirectError(ctx, "recipes", e.getMessage());
        }
    }

    private void webDeleteRecipeVersion(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            String name = ctx.pathParam("name");
            String version = ctx.pathParam("version");
            if (!repository.deleteRecipeVersionAdmin(name, version)) {
                redirectError(ctx, "recipes", "Recipe version not found.");
                return;
            }
            redirectFlash(ctx, "recipes", "Deleted recipe " + name + "@" + version + ".");
        } catch (Exception e) {
            redirectError(ctx, "recipes", e.getMessage());
        }
    }

    // ── Web CRUD: Tokens ─────────────────────────────────────────────────────

    private void webCreateToken(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            long creatorId = Long.parseLong(requireNonBlank(ctx.formParam("creatorId"), "creatorId"));
            repository.findCreatorById(creatorId)
                    .orElseThrow(() -> new IllegalArgumentException("Creator not found"));
            String name = requireNonBlank(ctx.formParam("name"), "name");
            if (name.length() > 60) name = name.substring(0, 60);
            String plain = ApiTokens.newToken();
            repository.createApiToken(creatorId, name, ApiTokens.displayPrefix(plain), ApiTokens.hash(plain));
            ctx.redirect("/admin?tab=tokens&newToken=" + urlEncode(plain));
        } catch (Exception e) {
            redirectError(ctx, "tokens", e.getMessage());
        }
    }

    private void webUpdateToken(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            long id = Long.parseLong(ctx.pathParam("id"));
            String name = ctx.formParam("name");
            boolean revoked = Boolean.parseBoolean(ctx.formParam("revoked"));
            if (!repository.updateApiTokenAdmin(id, name, revoked)) {
                redirectError(ctx, "tokens", "Token not found.");
                return;
            }
            redirectFlash(ctx, "tokens", "Token updated.");
        } catch (Exception e) {
            redirectError(ctx, "tokens", e.getMessage());
        }
    }

    private void webDeleteToken(Context ctx) {
        if (!requireAdminWebPost(ctx)) return;
        try {
            long id = Long.parseLong(ctx.pathParam("id"));
            if (!repository.deleteApiTokenAdmin(id)) {
                redirectError(ctx, "tokens", "Token not found.");
                return;
            }
            redirectFlash(ctx, "tokens", "Token deleted.");
        } catch (Exception e) {
            redirectError(ctx, "tokens", e.getMessage());
        }
    }

    // ── JSON API ─────────────────────────────────────────────────────────────

    private void apiDashboard(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        ctx.json(repository.getAdminDashboardStats());
    }

    private void apiListUsers(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        ctx.json(Map.of("items", repository.listAllCreators()));
    }

    private void apiCreateUser(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        try {
            JsonNode body = mapper.readTree(ctx.body());
            long githubId = body.path("githubId").asLong(0);
            String username = body.path("username").asText("").trim();
            if (githubId <= 0 || username.isBlank()) {
                ctx.status(400).json(Map.of("error", "githubId (>0) and username are required"));
                return;
            }
            String displayName = emptyToNull(body.path("displayName").asText(null));
            String avatarUrl = emptyToNull(body.path("avatarUrl").asText(null));
            String profileUrl = emptyToNull(body.path("profileUrl").asText(null));
            if (profileUrl == null) profileUrl = "https://github.com/" + username;
            Creator created = repository.createCreatorAdmin(githubId, username, displayName, avatarUrl, profileUrl);
            ctx.status(201).json(created);
        } catch (IllegalArgumentException e) {
            ctx.status(409).json(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            ctx.status(400).json(Map.of("error", e.getMessage()));
        }
    }

    private void apiUpdateUser(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        try {
            long id = Long.parseLong(ctx.pathParam("id"));
            JsonNode body = mapper.readTree(ctx.body());
            String username = body.path("username").asText("").trim();
            if (username.isBlank()) {
                ctx.status(400).json(Map.of("error", "username is required"));
                return;
            }
            Optional<Creator> updated = repository.updateCreatorAdmin(
                    id, username,
                    emptyToNull(body.path("displayName").asText(null)),
                    emptyToNull(body.path("avatarUrl").asText(null)),
                    emptyToNull(body.path("profileUrl").asText(null))
            );
            if (updated.isEmpty()) {
                ctx.status(404).json(Map.of("error", "User not found"));
                return;
            }
            ctx.json(updated.get());
        } catch (IllegalArgumentException e) {
            ctx.status(409).json(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            ctx.status(400).json(Map.of("error", e.getMessage()));
        }
    }

    private void apiDeleteUser(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        try {
            long id = Long.parseLong(ctx.pathParam("id"));
            if (!repository.deleteCreatorAdmin(id)) {
                ctx.status(404).json(Map.of("error", "User not found"));
                return;
            }
            ctx.json(Map.of("ok", true));
        } catch (IllegalStateException e) {
            ctx.status(409).json(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            ctx.status(400).json(Map.of("error", e.getMessage()));
        }
    }

    private void apiListPlugins(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        ctx.json(repository.searchPlugins(PluginFilter.normalized(null, null, null, null, "recent", 1, 100)));
    }

    private void apiUpdatePlugin(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        try {
            String id = ctx.pathParam("id");
            JsonNode body = mapper.readTree(ctx.body());
            long authorId = body.path("authorId").asLong(0);
            String type = body.path("type").asText("").trim();
            String description = body.path("description").asText("").trim();
            if (authorId <= 0 || type.isBlank() || description.isBlank()) {
                ctx.status(400).json(Map.of("error", "authorId, type, and description are required"));
                return;
            }
            boolean ok = repository.updatePluginAdmin(
                    id, authorId, type, description,
                    emptyToNull(body.path("repositoryUrl").asText(null)),
                    body.path("verified").asBoolean(false),
                    jsonList(body.get("tags")),
                    jsonList(body.get("capabilities"))
            );
            if (!ok) {
                ctx.status(404).json(Map.of("error", "Plugin not found"));
                return;
            }
            ctx.json(Map.of("ok", true));
        } catch (Exception e) {
            ctx.status(400).json(Map.of("error", e.getMessage()));
        }
    }

    private void apiDeletePlugin(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        String id = ctx.pathParam("id");
        List<String> keys = repository.deletePluginAdmin(id);
        keys.forEach(storage::delete);
        ctx.json(Map.of("ok", true, "deletedBundles", keys.size()));
    }

    private void apiDeletePluginVersion(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        Optional<String> key = repository.deletePluginVersionAdmin(ctx.pathParam("id"), ctx.pathParam("version"));
        if (key.isEmpty()) {
            ctx.status(404).json(Map.of("error", "Plugin version not found"));
            return;
        }
        storage.delete(key.get());
        ctx.json(Map.of("ok", true));
    }

    private void apiListRecipes(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        ctx.json(Map.of("items", repository.searchRecipes(null)));
    }

    private void apiCreateRecipe(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        try {
            JsonNode body = mapper.readTree(ctx.body());
            long authorId = body.path("authorId").asLong(0);
            repository.findCreatorById(authorId)
                    .orElseThrow(() -> new IllegalArgumentException("Creator not found"));
            String recipeJson = body.has("recipe") ? body.get("recipe").toString() : ctx.body();
            RecipeService.PublishResult created = recipeService.publish(authorId, recipeJson.getBytes(StandardCharsets.UTF_8));
            ctx.status(201).json(created);
        } catch (Exception e) {
            ctx.status(400).json(Map.of("error", e.getMessage()));
        }
    }

    private void apiUpdateRecipe(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        try {
            String name = ctx.pathParam("name");
            JsonNode body = mapper.readTree(ctx.body());
            long authorId = body.path("authorId").asLong(0);
            String description = body.path("description").asText("").trim();
            JsonNode recipeNode = body.get("recipe");
            if (authorId <= 0 || description.isBlank()) {
                ctx.status(400).json(Map.of("error", "authorId and description are required"));
                return;
            }
            List<String> plugins = recipeNode != null ? jsonList(recipeNode.get("plugins")) : jsonList(body.get("plugins"));
            requireSameRecipe(name, recipeNode);
            if (!repository.updateRecipeAdmin(name, authorId, description, plugins, recipeNode)) {
                ctx.status(404).json(Map.of("error", "Recipe not found"));
                return;
            }
            ctx.json(Map.of("ok", true));
        } catch (Exception e) {
            ctx.status(400).json(Map.of("error", e.getMessage()));
        }
    }

    private void apiDeleteRecipe(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        if (!repository.deleteRecipeAdmin(ctx.pathParam("name"))) {
            ctx.status(404).json(Map.of("error", "Recipe not found"));
            return;
        }
        ctx.json(Map.of("ok", true));
    }

    private void apiDeleteRecipeVersion(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        if (!repository.deleteRecipeVersionAdmin(ctx.pathParam("name"), ctx.pathParam("version"))) {
            ctx.status(404).json(Map.of("error", "Recipe version not found"));
            return;
        }
        ctx.json(Map.of("ok", true));
    }

    private void apiListTokens(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        ctx.json(Map.of("items", repository.listAllApiTokens()));
    }

    private void apiCreateToken(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        try {
            JsonNode body = mapper.readTree(ctx.body());
            long creatorId = body.path("creatorId").asLong(0);
            String name = body.path("name").asText("").trim();
            if (creatorId <= 0 || name.isBlank()) {
                ctx.status(400).json(Map.of("error", "creatorId and name are required"));
                return;
            }
            if (repository.findCreatorById(creatorId).isEmpty()) {
                ctx.status(404).json(Map.of("error", "Creator not found"));
                return;
            }
            String plain = ApiTokens.newToken();
            ApiToken created = repository.createApiToken(creatorId, name, ApiTokens.displayPrefix(plain), ApiTokens.hash(plain));
            ctx.status(201).json(Map.of("token", plain, "item", created));
        } catch (Exception e) {
            ctx.status(400).json(Map.of("error", e.getMessage()));
        }
    }

    private void apiUpdateToken(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        try {
            long id = Long.parseLong(ctx.pathParam("id"));
            JsonNode body = mapper.readTree(ctx.body());
            String name = body.path("name").asText(null);
            boolean revoked = body.path("revoked").asBoolean(false);
            if (!repository.updateApiTokenAdmin(id, name, revoked)) {
                ctx.status(404).json(Map.of("error", "Token not found"));
                return;
            }
            ctx.json(Map.of("ok", true));
        } catch (Exception e) {
            ctx.status(400).json(Map.of("error", e.getMessage()));
        }
    }

    private void apiDeleteToken(Context ctx) {
        if (!requireAdminApi(ctx)) return;
        try {
            long id = Long.parseLong(ctx.pathParam("id"));
            if (!repository.deleteApiTokenAdmin(id)) {
                ctx.status(404).json(Map.of("error", "Token not found"));
                return;
            }
            ctx.json(Map.of("ok", true));
        } catch (Exception e) {
            ctx.status(400).json(Map.of("error", e.getMessage()));
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private boolean requireAdminWebPost(Context ctx) {
        if (!config.hasAdminToken()) {
            ctx.status(503).result("Admin token not configured");
            return false;
        }
        if (!isAdminSessionValid(ctx)) {
            ctx.redirect("/admin");
            return false;
        }
        if (!sessionService.verifyAdminCsrfToken(ctx.formParam("csrf_token"))) {
            ctx.status(403).result("Invalid CSRF token");
            return false;
        }
        return true;
    }

    private boolean requireAdminApi(Context ctx) {
        if (!config.hasAdminToken()) {
            ctx.status(503).json(Map.of("error", "ADMIN_TOKEN is not configured"));
            return false;
        }
        String auth = ctx.header("Authorization");
        String bearer = auth != null && auth.startsWith("Bearer ") ? auth.substring(7).trim() : null;
        String headerToken = bearer != null ? bearer : ctx.header("X-Admin-Token");
        if (headerToken != null) {
            if (!verifyAdminToken(headerToken)) {
                ctx.status(401).json(Map.of("error", "Invalid admin token"));
                return false;
            }
            return true;
        }
        if (isAdminSessionValid(ctx)) {
            return true;
        }
        ctx.status(401).json(Map.of("error", "Admin authentication required"));
        return false;
    }

    private boolean isAdminSessionValid(Context ctx) {
        return sessionService.verifyAdminSessionToken(ctx.cookie(SessionService.ADMIN_COOKIE));
    }

    private boolean verifyAdminToken(String provided) {
        if (!config.hasAdminToken() || provided == null || provided.isBlank()) {
            return false;
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] a = md.digest(config.adminToken().getBytes(StandardCharsets.UTF_8));
            byte[] b = md.digest(provided.trim().getBytes(StandardCharsets.UTF_8));
            return MessageDigest.isEqual(a, b);
        } catch (Exception e) {
            return false;
        }
    }

    private void renderHtml(Context ctx, int status, String html) {
        String nonce = ctx.attribute("cspNonce");
        if (nonce != null) {
            html = html.replace("__MK8_NONCE__", nonce);
        }
        ctx.status(status).html(html);
    }

    private static Lang resolveLang(Context ctx) {
        String q = ctx.queryParam("lang");
        if ("pt".equalsIgnoreCase(q)) return Lang.PT;
        String c = ctx.cookie("mk8_lang");
        return "pt".equalsIgnoreCase(c) ? Lang.PT : Lang.EN;
    }

    private static void redirectFlash(Context ctx, String tab, String msg) {
        ctx.redirect("/admin?tab=" + urlEncode(tab) + "&flash=" + urlEncode(msg));
    }

    private static void redirectError(Context ctx, String tab, String msg) {
        ctx.redirect("/admin?tab=" + urlEncode(tab) + "&error=" + urlEncode(msg == null ? "Operation failed" : msg));
    }

    private static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String requireNonBlank(String val, String field) {
        if (val == null || val.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return val.trim();
    }

    private static String emptyToNull(String val) {
        return val == null || val.isBlank() ? null : val.trim();
    }

    private static List<String> parseCsv(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .toList();
    }

    /**
     * A published recipe version never changes: whoever installed kiwi@1.0.0 and whoever installs it
     * next must get the same plugins. An edit keeps the version's JSON; a change is a new version.
     */
    private void requireSameRecipe(String name, JsonNode json) {
        if (json == null) return;
        repository.findRecipe(name, null).ifPresent(d -> {
            if (!d.version().recipe().equals(json))
                throw new IllegalArgumentException("Recipe " + name + "@" + d.version().version()
                        + " is published and never changes: publish a new version instead.");
        });
    }

    private static List<String> jsonList(JsonNode arr) {
        if (arr == null || !arr.isArray()) return List.of();
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        arr.forEach(n -> {
            String s = n.asText("").trim();
            if (!s.isBlank()) out.add(s);
        });
        return out;
    }
}
