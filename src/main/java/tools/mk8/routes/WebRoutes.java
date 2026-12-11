package tools.mk8.routes;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.Cookie;
import io.javalin.http.HttpStatus;
import io.javalin.http.SameSite;
import io.javalin.http.UploadedFile;
import tools.mk8.config.AppConfig;
import tools.mk8.model.Models.*;
import tools.mk8.service.BundleValidator;
import tools.mk8.service.PluginService;
import tools.mk8.service.SessionService;
import tools.mk8.ui.HtmlRenderer;
import tools.mk8.ui.HtmlRenderer.Lang;

import java.io.IOException;
import java.net.URI;
import java.util.Optional;

/**
 * Server-rendered HTML pages for mk8.tools.
 */
public class WebRoutes {

    public static final String LANG_COOKIE = "mk8_lang";

    private final AppConfig config;
    private final PluginService pluginService;
    private final AuthRoutes authRoutes;
    private final SessionService sessionService;
    private final HtmlRenderer renderer;

    public WebRoutes(
            AppConfig config,
            PluginService pluginService,
            AuthRoutes authRoutes,
            SessionService sessionService,
            HtmlRenderer renderer
    ) {
        this.config = config;
        this.pluginService = pluginService;
        this.authRoutes = authRoutes;
        this.sessionService = sessionService;
        this.renderer = renderer;
    }

    public void register(Javalin app) {
        app.get("/", this::home);
        app.get("/docs", this::docs);
        app.get("/create", this::createPage);
        app.get("/plugins", this::catalog);
        app.get("/plugins/{id}", this::pluginDetail);
        app.get("/publish", this::publishPage);
        app.post("/publish", this::handlePublishForm);
        app.get("/lang/{code}", this::switchLang);
    }

    private void switchLang(Context ctx) {
        String code = "pt".equalsIgnoreCase(ctx.pathParam("code")) ? "pt" : "en";
        Cookie cookie = new Cookie(LANG_COOKIE, code, "/", 365 * 24 * 3600, config.isHttps(), 0, true);
        cookie.setSameSite(SameSite.LAX);
        ctx.cookie(cookie);
        ctx.redirect(safeRedirectPath(ctx.header("Referer")));
    }

    private static Lang resolveLang(Context ctx) {
        String q = ctx.queryParam("lang");
        if (q != null && !q.isBlank()) {
            return Lang.parse(q);
        }
        return Lang.parse(ctx.cookie(LANG_COOKIE));
    }

    private static String safeRedirectPath(String referer) {
        if (referer == null || referer.isBlank()) {
            return "/";
        }
        try {
            URI uri = URI.create(referer);
            String path = uri.getRawPath();
            if (path == null || !path.startsWith("/") || path.startsWith("//")) {
                return "/";
            }
            return uri.getRawQuery() != null ? path + "?" + uri.getRawQuery() : path;
        } catch (IllegalArgumentException e) {
            return "/";
        }
    }

    private void home(Context ctx) {
        PluginPage recent = pluginService.search(PluginFilter.normalized(null, null, null, null, "recent", 1, 6));
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        ctx.html(renderer.renderHome(recent, user, resolveLang(ctx)));
    }

    private void docs(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        ctx.html(renderer.renderDocs(user, resolveLang(ctx)));
    }

    private void createPage(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        ctx.html(renderer.renderCreate(user, resolveLang(ctx)));
    }

    private void catalog(Context ctx) {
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
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        ctx.html(renderer.renderCatalog(page, filter, user, resolveLang(ctx)));
    }

    private void pluginDetail(Context ctx) {
        String id = ctx.pathParam("id");
        String version = ctx.queryParam("version");
        Optional<PluginDetail> detailOpt = pluginService.getDetail(id, version, true);
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        Lang lang = resolveLang(ctx);
        if (detailOpt.isEmpty()) {
            ctx.status(HttpStatus.NOT_FOUND).html(renderer.renderNotFound(id, user, lang));
            return;
        }
        ctx.html(renderer.renderPluginDetail(detailOpt.get(), config.baseUrl(), user, lang));
    }

    private void publishPage(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        String csrfToken = user != null ? sessionService.createCsrfToken(user.creatorId()) : null;
        ctx.html(renderer.renderPublish(user, csrfToken, null, config.hasGithubOAuth(), resolveLang(ctx)));
    }

    private void handlePublishForm(Context ctx) {
        Optional<SessionService.SessionUser> userOpt = authRoutes.currentUser(ctx);
        if (userOpt.isEmpty()) {
            ctx.redirect("/auth/github");
            return;
        }
        SessionService.SessionUser user = userOpt.get();
        String csrfToken = sessionService.createCsrfToken(user.creatorId());
        Lang lang = resolveLang(ctx);

        if (!AuthRoutes.isSameOrigin(ctx, config.baseUrl())
                || !sessionService.verifyCsrfToken(user.creatorId(), ctx.formParam("csrf_token"))) {
            String msg = lang == Lang.PT
                    ? "Sessão ou token CSRF inválido. Recarregue a página."
                    : "Invalid session or CSRF token. Please reload the page.";
            ctx.status(HttpStatus.FORBIDDEN).html(
                    renderer.renderPublish(user, csrfToken, msg, config.hasGithubOAuth(), lang)
            );
            return;
        }

        UploadedFile file = ctx.uploadedFile("bundle");
        if (file == null || file.size() == 0) {
            String msg = lang == Lang.PT
                    ? "Selecione um arquivo .zip válido do plugin."
                    : "Please select a valid plugin .zip file.";
            ctx.status(HttpStatus.BAD_REQUEST).html(
                    renderer.renderPublish(user, csrfToken, msg, config.hasGithubOAuth(), lang)
            );
            return;
        }
        if (file.size() > BundleValidator.MAX_ZIP_BYTES) {
            String msg = lang == Lang.PT
                    ? "O arquivo .zip excede o limite máximo de 5 MB."
                    : "The .zip file exceeds the 5 MB limit.";
            ctx.status(HttpStatus.BAD_REQUEST).html(
                    renderer.renderPublish(user, csrfToken, msg, config.hasGithubOAuth(), lang)
            );
            return;
        }

        try {
            byte[] zipBytes = file.content().readAllBytes();
            PluginService.PublishResult result = pluginService.publish(
                    user.creatorId(),
                    zipBytes,
                    ctx.formParam("repositoryUrl"),
                    ctx.formParam("changelog")
            );
            ctx.redirect(result.url());
        } catch (BundleValidator.ValidationException e) {
            ctx.status(HttpStatus.BAD_REQUEST).html(renderer.renderPublish(user, csrfToken, e.getMessage(), config.hasGithubOAuth(), lang));
        } catch (PluginService.ForbiddenException e) {
            ctx.status(HttpStatus.FORBIDDEN).html(renderer.renderPublish(user, csrfToken, e.getMessage(), config.hasGithubOAuth(), lang));
        } catch (PluginService.ConflictException e) {
            ctx.status(HttpStatus.CONFLICT).html(renderer.renderPublish(user, csrfToken, e.getMessage(), config.hasGithubOAuth(), lang));
        } catch (IOException e) {
            String msg = lang == Lang.PT ? "Erro ao ler o arquivo enviado." : "Failed to read uploaded file.";
            ctx.status(HttpStatus.BAD_REQUEST).html(renderer.renderPublish(user, csrfToken, msg, config.hasGithubOAuth(), lang));
        }
    }
}
