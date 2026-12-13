package tools.mk8.routes;

import tools.mk8.service.ApiTokens;
import tools.mk8.db.RegistryRepository;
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
import tools.mk8.service.RecipeService;
import tools.mk8.service.RateLimiter;
import tools.mk8.service.SessionService;
import tools.mk8.ui.HtmlRenderer;
import tools.mk8.ui.HtmlRenderer.Lang;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Server-rendered HTML pages for mk8.tools.
 */
public class WebRoutes {

    public static final String LANG_COOKIE = "mk8_lang";

    private final AppConfig config;
    private final PluginService pluginService;
    private final RecipeService recipeService;
    private final AuthRoutes authRoutes;
    private final SessionService sessionService;
    private final RateLimiter rateLimiter;
    private final HtmlRenderer renderer;
    private final RegistryRepository repository;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    private volatile HtmlRenderer.AboutProfile cachedProfile;
    private volatile Instant profileCachedAt = Instant.EPOCH;

    public WebRoutes(
            AppConfig config,
            PluginService pluginService,
            RecipeService recipeService,
            AuthRoutes authRoutes,
            SessionService sessionService,
            RateLimiter rateLimiter,
            HtmlRenderer renderer,
            RegistryRepository repository
    ) {
        this.config = config;
        this.pluginService = pluginService;
        this.recipeService = recipeService;
        this.authRoutes = authRoutes;
        this.sessionService = sessionService;
        this.rateLimiter = rateLimiter;
        this.renderer = renderer;
        this.repository = repository;
    }

    public void register(Javalin app) {
        app.get("/", this::home);
        app.get("/install", this::installPage);
        app.get("/docs", this::docs);
        app.get("/create", this::createPage);
        app.get("/about", this::aboutPage);
        app.get("/terms", this::termsPage);
        app.get("/privacy", this::privacyPage);
        app.get("/security", this::securityPage);
        app.get("/plugins", this::catalog);
        app.get("/plugins/{id}", this::pluginDetail);
        app.get("/recipes", this::recipes);
        app.get("/recipes/{name}", this::recipeDetail);
        app.get("/publish", this::publishPage);
        app.post("/publish", this::handlePublishForm);
        app.get("/tokens", this::tokensPage);
        app.post("/tokens", this::createToken);
        app.post("/tokens/{id}/revoke", this::revokeToken);
        app.get("/lang/{code}", this::switchLang);
        app.get("/install.ps1", this::installPs1);
        app.get("/install.sh", this::installSh);
        app.get("/download/mk8-kiwi.zip", this::downloadKiwiZip);
    }

    private void downloadKiwiZip(Context ctx) {
        pluginService.recordInstallerDownload("zip", RequestMeta.country(ctx), RequestMeta.region(ctx), RequestMeta.clientType(ctx));
        ctx.redirect("https://github.com/gazolla/MK8/archive/refs/heads/main.zip");
    }

    private void installPs1(Context ctx) {
        pluginService.recordInstallerDownload("ps1", RequestMeta.country(ctx), RequestMeta.region(ctx), RequestMeta.clientType(ctx));
        ctx.contentType("text/plain; charset=utf-8").result("""
                $ErrorActionPreference = "Stop"
                Write-Host "Installing MK8 & Kiwi..." -ForegroundColor Cyan

                if (-not (Get-Command java -ErrorAction SilentlyContinue)) {
                    Write-Host "Java 21+ not found. Installing Eclipse Temurin 21 via winget..." -ForegroundColor Yellow
                    if (Get-Command winget -ErrorAction SilentlyContinue) {
                        winget install --id EclipseAdoptium.Temurin.21.JDK --accept-package-agreements --accept-source-agreements
                    } else {
                        throw "Please install JDK 21+ from https://adoptium.net/ and re-run."
                    }
                }

                if (-not (Get-Command jbang -ErrorAction SilentlyContinue)) {
                    Write-Host "Installing JBang..." -ForegroundColor Yellow
                    Invoke-Expression "& { $(Invoke-RestMethod https://ps.jbang.dev) } app setup"
                    $env:PATH = "$env:USERPROFILE\\.jbang\\bin;$env:PATH"
                }

                $mk8Dir = Join-Path $env:USERPROFILE ".mk8"
                if (Test-Path $mk8Dir) {
                    Write-Host "Updating existing MK8 installation at $mk8Dir..." -ForegroundColor Cyan
                    if (Test-Path (Join-Path $mk8Dir ".git")) {
                        git -C $mk8Dir pull --ff-only
                    }
                } elseif (Get-Command git -ErrorAction SilentlyContinue) {
                    git clone https://github.com/gazolla/MK8.git $mk8Dir
                } else {
                    $zipPath = Join-Path $env:TEMP "mk8-main.zip"
                    Invoke-WebRequest -Uri "https://github.com/gazolla/MK8/archive/refs/heads/main.zip" -OutFile $zipPath
                    Expand-Archive -Path $zipPath -DestinationPath $env:TEMP -Force
                    Move-Item (Join-Path $env:TEMP "MK8-main") $mk8Dir
                    Remove-Item $zipPath -Force
                }

                $binDir = Join-Path $env:USERPROFILE ".kiwi\\bin"
                New-Item -ItemType Directory -Force -Path $binDir | Out-Null
                $cmdPath = Join-Path $binDir "kiwi.cmd"
                "@echo off`r`njbang `"%USERPROFILE%\\.mk8\\projects\\Kiwi\\Start.java`" %*" | Set-Content -Path $cmdPath -Encoding ASCII

                $userPath = [Environment]::GetEnvironmentVariable("PATH", "User")
                if ($userPath -notlike "*$binDir*") {
                    [Environment]::SetEnvironmentVariable("PATH", "$binDir;$userPath", "User")
                    $env:PATH = "$binDir;$env:PATH"
                }

                Write-Host "Kiwi installed! Run 'kiwi' in a new terminal (or 'jbang $mk8Dir\\projects\\Kiwi\\Start.java' now)." -ForegroundColor Green
                """);
    }

    private void installSh(Context ctx) {
        pluginService.recordInstallerDownload("sh", RequestMeta.country(ctx), RequestMeta.region(ctx), RequestMeta.clientType(ctx));
        ctx.contentType("text/plain; charset=utf-8").result("""
                #!/usr/bin/env bash
                set -euo pipefail

                echo "Installing MK8 & Kiwi..."

                if ! command -v java >/dev/null 2>&1; then
                  echo "JDK 21+ is required. Install it from https://adoptium.net/ or your package manager and re-run." >&2
                  exit 1
                fi

                if ! command -v jbang >/dev/null 2>&1; then
                  echo "Installing JBang..."
                  curl -Ls https://sh.jbang.dev | bash -s - app setup
                  export PATH="$HOME/.jbang/bin:$PATH"
                fi

                MK8_DIR="$HOME/.mk8"
                if [ -d "$MK8_DIR/.git" ]; then
                  echo "Updating existing MK8 installation at $MK8_DIR..."
                  git -C "$MK8_DIR" pull --ff-only
                elif [ ! -d "$MK8_DIR" ]; then
                  if command -v git >/dev/null 2>&1; then
                    git clone https://github.com/gazolla/MK8.git "$MK8_DIR"
                  else
                    TMP_ZIP="$(mktemp -t mk8.XXXXXX.zip)"
                    curl -fsSL "https://github.com/gazolla/MK8/archive/refs/heads/main.zip" -o "$TMP_ZIP"
                    unzip -q "$TMP_ZIP" -d "$HOME"
                    mv "$HOME/MK8-main" "$MK8_DIR"
                    rm -f "$TMP_ZIP"
                  fi
                fi

                BIN_DIR="$HOME/.local/bin"
                mkdir -p "$BIN_DIR"
                cat > "$BIN_DIR/kiwi" <<'EOF'
                #!/usr/bin/env bash
                exec jbang "$HOME/.mk8/projects/Kiwi/Start.java" "$@"
                EOF
                chmod +x "$BIN_DIR/kiwi"

                echo "Kiwi installed! Run 'kiwi' (ensure $BIN_DIR is in your PATH)."
                """);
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

    private void sendHtml(Context ctx, SessionService.SessionUser user, String html) {
        String nonce = ctx.attribute("cspNonce");
        String csrf = user != null ? sessionService.createCsrfToken(user.creatorId()) : "";
        String cfTag = config.hasCloudflareAnalytics()
                ? "<script defer src=\"https://static.cloudflareinsights.com/beacon.min.js\" data-cf-beacon='{\"token\":\""
                  + HtmlRenderer.esc(config.cloudflareAnalyticsToken()) + "\"}'></script>"
                : "";
        String rendered = html
                .replace("__MK8_NONCE__", HtmlRenderer.esc(nonce != null ? nonce : ""))
                .replace("__MK8_LOGOUT_CSRF__", HtmlRenderer.esc(csrf))
                .replace("__MK8_CF_ANALYTICS__", cfTag);
        ctx.html(rendered);
    }

    private void home(Context ctx) {
        PluginPage recent = pluginService.search(PluginFilter.normalized(null, null, null, null, "recent", 1, 6));
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        sendHtml(ctx, user, renderer.renderHome(recent, user, resolveLang(ctx)));
    }

    private void installPage(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        sendHtml(ctx, user, renderer.renderInstall(user, resolveLang(ctx)));
    }

    private void docs(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        sendHtml(ctx, user, renderer.renderDocs(user, resolveLang(ctx)));
    }

    private void createPage(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        sendHtml(ctx, user, renderer.renderCreate(user, resolveLang(ctx)));
    }

    private void aboutPage(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        sendHtml(ctx, user, renderer.renderAbout(loadCreatorProfile(), user, resolveLang(ctx)));
    }

    private void termsPage(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        sendHtml(ctx, user, renderer.renderTerms(user, resolveLang(ctx)));
    }

    private void privacyPage(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        sendHtml(ctx, user, renderer.renderPrivacy(user, resolveLang(ctx)));
    }

    private void securityPage(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        sendHtml(ctx, user, renderer.renderSecurity(user, resolveLang(ctx)));
    }

    private HtmlRenderer.AboutProfile loadCreatorProfile() {
        Instant now = Instant.now();
        if (cachedProfile != null && now.isBefore(profileCachedAt.plus(Duration.ofHours(6)))) {
            return cachedProfile;
        }
        HtmlRenderer.AboutProfile fallback = new HtmlRenderer.AboutProfile(
                "gazolla",
                "Sebastiao Gazolla Jr",
                "Enzo's father, passion for technology, Software Engineer, iOS, MacOS and Java Developer.",
                "Brazil",
                "https://avatars.githubusercontent.com/u/83936?v=4",
                "https://github.com/gazolla",
                82
        );
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.github.com/users/gazolla"))
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "mk8-tools")
                    .timeout(Duration.ofSeconds(4))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                JsonNode n = mapper.readTree(resp.body());
                cachedProfile = new HtmlRenderer.AboutProfile(
                        n.path("login").asText(fallback.login()),
                        n.path("name").asText(fallback.name()),
                        n.path("bio").asText(fallback.bio()),
                        n.path("location").asText(fallback.location()),
                        n.path("avatar_url").asText(fallback.avatarUrl()),
                        n.path("html_url").asText(fallback.profileUrl()),
                        n.path("public_repos").asInt(fallback.publicRepos())
                );
                profileCachedAt = now;
                return cachedProfile;
            }
        } catch (Exception ignored) {
            // Fall back to baseline profile data if GitHub API is unreachable or rate-limited.
        }
        cachedProfile = fallback;
        profileCachedAt = now;
        return fallback;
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
        sendHtml(ctx, user, renderer.renderCatalog(page, filter, user, resolveLang(ctx)));
    }

    private void pluginDetail(Context ctx) {
        String id = ctx.pathParam("id");
        String version = ctx.queryParam("version");
        Optional<PluginDetail> detailOpt = pluginService.getDetail(id, version, true);
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        Lang lang = resolveLang(ctx);
        if (detailOpt.isEmpty()) {
            ctx.status(HttpStatus.NOT_FOUND);
            sendHtml(ctx, user, renderer.renderNotFound(id, user, lang));
            return;
        }
        sendHtml(ctx, user, renderer.renderPluginDetail(detailOpt.get(), config.baseUrl(), user, lang));
    }

    private void recipes(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        String q = ctx.queryParam("q");
        sendHtml(ctx, user, renderer.renderRecipes(recipeService.search(q), q, user, resolveLang(ctx)));
    }

    private void recipeDetail(Context ctx) {
        String name = ctx.pathParam("name");
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        Lang lang = resolveLang(ctx);
        Optional<RecipeDetail> d = recipeService.find(name, ctx.queryParam("version"));
        if (d.isEmpty()) {
            ctx.status(HttpStatus.NOT_FOUND);
            sendHtml(ctx, user, renderer.renderRecipeNotFound(name, user, lang));
            return;
        }
        sendHtml(ctx, user, renderer.renderRecipeDetail(d.get(), config.baseUrl(), user, lang));
    }

    private void publishPage(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        String csrfToken = user != null ? sessionService.createCsrfToken(user.creatorId()) : null;
        sendHtml(ctx, user, renderer.renderPublish(user, csrfToken, null, config.hasGithubOAuth(), resolveLang(ctx)));
    }

    private void handlePublishForm(Context ctx) {
        if (!rateLimiter.allow("upload", RateLimiter.clientIp(ctx), 10, 60_000L)) {
            ctx.status(HttpStatus.TOO_MANY_REQUESTS).result("Upload rate limit exceeded. Please try again later.");
            return;
        }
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
            ctx.status(HttpStatus.FORBIDDEN);
            sendHtml(ctx, user, renderer.renderPublish(user, csrfToken, msg, config.hasGithubOAuth(), lang));
            return;
        }

        UploadedFile file = ctx.uploadedFile("bundle");
        if (file == null || file.size() == 0) {
            String msg = lang == Lang.PT
                    ? "Selecione um arquivo .zip válido do plugin."
                    : "Please select a valid plugin .zip file.";
            ctx.status(HttpStatus.BAD_REQUEST);
            sendHtml(ctx, user, renderer.renderPublish(user, csrfToken, msg, config.hasGithubOAuth(), lang));
            return;
        }
        if (file.size() > BundleValidator.MAX_ZIP_BYTES) {
            String msg = lang == Lang.PT
                    ? "O arquivo .zip excede o limite máximo de 5 MB."
                    : "The .zip file exceeds the 5 MB limit.";
            ctx.status(HttpStatus.BAD_REQUEST);
            sendHtml(ctx, user, renderer.renderPublish(user, csrfToken, msg, config.hasGithubOAuth(), lang));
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
            ctx.status(HttpStatus.BAD_REQUEST);
            sendHtml(ctx, user, renderer.renderPublish(user, csrfToken, e.getMessage(), config.hasGithubOAuth(), lang));
        } catch (PluginService.ForbiddenException e) {
            ctx.status(HttpStatus.FORBIDDEN);
            sendHtml(ctx, user, renderer.renderPublish(user, csrfToken, e.getMessage(), config.hasGithubOAuth(), lang));
        } catch (PluginService.ConflictException e) {
            ctx.status(HttpStatus.CONFLICT);
            sendHtml(ctx, user, renderer.renderPublish(user, csrfToken, e.getMessage(), config.hasGithubOAuth(), lang));
        } catch (IOException e) {
            String msg = lang == Lang.PT ? "Erro ao ler o arquivo enviado." : "Failed to read uploaded file.";
            ctx.status(HttpStatus.BAD_REQUEST);
            sendHtml(ctx, user, renderer.renderPublish(user, csrfToken, msg, config.hasGithubOAuth(), lang));
        }
    }

    // ── Publishing tokens ────────────────────────────────────────────────────

    private void tokensPage(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        if (user == null) { ctx.redirect("/auth/github"); return; }
        showTokens(ctx, user, null, null);
    }

    private void showTokens(Context ctx, SessionService.SessionUser user, String newToken, String error) {
        sendHtml(ctx, user, renderer.renderTokens(user, sessionService.createCsrfToken(user.creatorId()),
                repository.listApiTokens(user.creatorId()), newToken, error, resolveLang(ctx)));
    }

    /** The checks every token form shares: signed in, same origin, valid CSRF token. */
    private SessionService.SessionUser tokenFormUser(Context ctx) {
        SessionService.SessionUser user = authRoutes.currentUser(ctx).orElse(null);
        if (user == null) { ctx.redirect("/auth/github"); return null; }
        if (!rateLimiter.allow("tokens", RateLimiter.clientIp(ctx), 20, 60_000L)) {
            ctx.status(HttpStatus.TOO_MANY_REQUESTS).result("Too many requests. Please try again shortly.");
            return null;
        }
        if (!AuthRoutes.isSameOrigin(ctx, config.baseUrl())
                || !sessionService.verifyCsrfToken(user.creatorId(), ctx.formParam("csrf_token"))) {
            ctx.status(HttpStatus.FORBIDDEN);
            showTokens(ctx, user, null, resolveLang(ctx) == Lang.PT
                    ? "Sessão ou token CSRF inválido. Recarregue a página." : "Invalid session or CSRF token. Please reload the page.");
            return null;
        }
        return user;
    }

    private void createToken(Context ctx) {
        SessionService.SessionUser user = tokenFormUser(ctx);
        if (user == null) return;
        Lang lang = resolveLang(ctx);
        if (repository.listApiTokens(user.creatorId()).size() >= ApiTokens.MAX_PER_CREATOR) {
            ctx.status(HttpStatus.BAD_REQUEST);
            showTokens(ctx, user, null, lang == Lang.PT
                    ? "Limite de " + ApiTokens.MAX_PER_CREATOR + " tokens: revogue um antes de criar outro."
                    : "Limit of " + ApiTokens.MAX_PER_CREATOR + " tokens: revoke one before creating another.");
            return;
        }
        String name = Optional.ofNullable(ctx.formParam("name")).orElse("").strip();
        if (name.isEmpty()) name = "Kiwi";
        if (name.length() > 60) name = name.substring(0, 60);
        String token = ApiTokens.newToken();
        repository.createApiToken(user.creatorId(), name, ApiTokens.displayPrefix(token), ApiTokens.hash(token));
        ctx.header("Cache-Control", "no-store");
        showTokens(ctx, user, token, null);
    }

    private void revokeToken(Context ctx) {
        SessionService.SessionUser user = tokenFormUser(ctx);
        if (user == null) return;
        long id;
        try { id = Long.parseLong(ctx.pathParam("id")); } catch (NumberFormatException e) { ctx.status(HttpStatus.NOT_FOUND); return; }
        repository.revokeApiToken(user.creatorId(), id);
        ctx.redirect("/tokens");
    }
}
