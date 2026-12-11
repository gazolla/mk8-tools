package tools.mk8.routes;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import io.javalin.http.UploadedFile;
import tools.mk8.config.AppConfig;
import tools.mk8.model.Models.*;
import tools.mk8.service.BundleValidator;
import tools.mk8.service.PluginService;
import tools.mk8.service.SessionService;
import tools.mk8.ui.HtmlRenderer;

import java.io.IOException;
import java.util.Optional;

/**
 * Server-rendered HTML pages for mk8.tools.
 */
public class WebRoutes {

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
        app.get("/plugins", this::catalog);
        app.get("/plugins/{id}", this::pluginDetail);
        app.get("/publish", this::publishPage);
        app.post("/publish", this::handlePublishForm);
    }

    private void home(Context ctx) {
        PluginPage recent = pluginService.search(PluginFilter.normalized(null, null, null, null, "recent", 1, 6));
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        ctx.html(renderer.renderHome(recent, user));
    }

    private void docs(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        ctx.html(renderer.renderDocs(user));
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
        ctx.html(renderer.renderCatalog(page, filter, user));
    }

    private void pluginDetail(Context ctx) {
        String id = ctx.pathParam("id");
        String version = ctx.queryParam("version");
        Optional<PluginDetail> detailOpt = pluginService.getDetail(id, version, true);
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        if (detailOpt.isEmpty()) {
            ctx.status(HttpStatus.NOT_FOUND).html(renderer.renderNotFound(id, user));
            return;
        }
        ctx.html(renderer.renderPluginDetail(detailOpt.get(), config.baseUrl(), user));
    }

    private void publishPage(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        String csrfToken = user != null ? sessionService.createCsrfToken(user.creatorId()) : null;
        ctx.html(renderer.renderPublish(user, csrfToken, null, config.hasGithubOAuth()));
    }

    private void handlePublishForm(Context ctx) {
        Optional<SessionService.SessionUser> userOpt = authRoutes.currentUser(ctx);
        if (userOpt.isEmpty()) {
            ctx.redirect("/auth/github");
            return;
        }
        SessionService.SessionUser user = userOpt.get();
        String csrfToken = sessionService.createCsrfToken(user.creatorId());

        if (!AuthRoutes.isSameOrigin(ctx, config.baseUrl())
                || !sessionService.verifyCsrfToken(user.creatorId(), ctx.formParam("csrf_token"))) {
            ctx.status(HttpStatus.FORBIDDEN).html(
                    renderer.renderPublish(user, csrfToken, "Sessão ou token CSRF inválido. Recarregue a página.", config.hasGithubOAuth())
            );
            return;
        }

        UploadedFile file = ctx.uploadedFile("bundle");
        if (file == null || file.size() == 0) {
            ctx.status(HttpStatus.BAD_REQUEST).html(
                    renderer.renderPublish(user, csrfToken, "Selecione um arquivo .zip válido do plugin.", config.hasGithubOAuth())
            );
            return;
        }
        if (file.size() > BundleValidator.MAX_ZIP_BYTES) {
            ctx.status(HttpStatus.BAD_REQUEST).html(
                    renderer.renderPublish(user, csrfToken, "O arquivo .zip excede o limite máximo de 5 MB.", config.hasGithubOAuth())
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
            ctx.status(HttpStatus.BAD_REQUEST).html(renderer.renderPublish(user, csrfToken, e.getMessage(), config.hasGithubOAuth()));
        } catch (PluginService.ForbiddenException e) {
            ctx.status(HttpStatus.FORBIDDEN).html(renderer.renderPublish(user, csrfToken, e.getMessage(), config.hasGithubOAuth()));
        } catch (PluginService.ConflictException e) {
            ctx.status(HttpStatus.CONFLICT).html(renderer.renderPublish(user, csrfToken, e.getMessage(), config.hasGithubOAuth()));
        } catch (IOException e) {
            ctx.status(HttpStatus.BAD_REQUEST).html(renderer.renderPublish(user, csrfToken, "Erro ao ler o arquivo enviado.", config.hasGithubOAuth()));
        }
    }
}
