package tools.mk8.routes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.Cookie;
import io.javalin.http.HttpStatus;
import io.javalin.http.SameSite;
import tools.mk8.config.AppConfig;
import tools.mk8.db.RegistryRepository;
import tools.mk8.model.Models.Creator;
import tools.mk8.service.RateLimiter;
import tools.mk8.service.SessionService;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;

/**
 * GitHub OAuth login, callback, and logout routes.
 */
public class AuthRoutes {

    private static final String OAUTH_STATE_COOKIE = "mk8_oauth_state";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AppConfig config;
    private final RegistryRepository repository;
    private final SessionService sessionService;
    private final RateLimiter rateLimiter;
    private final ObjectMapper mapper;
    private final HttpClient httpClient;

    public AuthRoutes(
            AppConfig config,
            RegistryRepository repository,
            SessionService sessionService,
            RateLimiter rateLimiter,
            ObjectMapper mapper
    ) {
        this.config = config;
        this.repository = repository;
        this.sessionService = sessionService;
        this.rateLimiter = rateLimiter;
        this.mapper = mapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public void register(Javalin app) {
        app.get("/auth/github", this::startGithubLogin);
        app.get("/auth/github/callback", this::handleGithubCallback);
        app.post("/auth/logout", this::handleLogout);
    }

    public Optional<SessionService.SessionUser> currentUser(Context ctx) {
        return sessionService.verifySessionToken(ctx.cookie(SessionService.SESSION_COOKIE));
    }

    private void startGithubLogin(Context ctx) {
        if (!rateLimiter.allow("auth", RateLimiter.clientIp(ctx), 20, 60_000L)) {
            ctx.status(HttpStatus.TOO_MANY_REQUESTS).result("Too many authentication attempts. Please try again shortly.");
            return;
        }
        if (!config.hasGithubOAuth()) {
            ctx.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .result("GitHub OAuth is not configured (set GITHUB_CLIENT_ID and GITHUB_CLIENT_SECRET).");
            return;
        }
        byte[] stateBytes = new byte[24];
        RANDOM.nextBytes(stateBytes);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(stateBytes);

        Cookie stateCookie = new Cookie(OAUTH_STATE_COOKIE, state, "/", 600, config.isHttps(), 0, true);
        stateCookie.setSameSite(SameSite.LAX);
        ctx.cookie(stateCookie);

        String redirectUri = config.baseUrl() + "/auth/github/callback";
        String authorizeUrl = "https://github.com/login/oauth/authorize"
                + "?client_id=" + encode(config.githubClientId())
                + "&redirect_uri=" + encode(redirectUri)
                + "&scope=" + encode("read:user")
                + "&state=" + encode(state);
        ctx.redirect(authorizeUrl);
    }

    private void handleGithubCallback(Context ctx) {
        if (!rateLimiter.allow("auth-cb", RateLimiter.clientIp(ctx), 20, 60_000L)) {
            ctx.status(HttpStatus.TOO_MANY_REQUESTS).result("Too many authentication attempts. Please try again shortly.");
            return;
        }
        if (!config.hasGithubOAuth()) {
            ctx.status(HttpStatus.SERVICE_UNAVAILABLE).result("GitHub OAuth is not configured.");
            return;
        }
        String code = ctx.queryParam("code");
        String state = ctx.queryParam("state");
        String expectedState = ctx.cookie(OAUTH_STATE_COOKIE);
        ctx.removeCookie(OAUTH_STATE_COOKIE, "/");

        if (code == null || code.isBlank() || state == null || !state.equals(expectedState)) {
            ctx.status(HttpStatus.BAD_REQUEST).result("Invalid OAuth state or missing code.");
            return;
        }

        try {
            String accessToken = exchangeCodeForToken(code);
            JsonNode userJson = fetchGithubUser(accessToken);

            long githubId = userJson.path("id").asLong(0);
            String login = userJson.path("login").asText("");
            if (githubId <= 0 || login.isBlank()) {
                ctx.status(HttpStatus.BAD_GATEWAY).result("Failed to read GitHub user profile.");
                return;
            }
            String displayName = userJson.path("name").isTextual() ? userJson.get("name").asText() : login;
            String avatarUrl = userJson.path("avatar_url").asText("");
            String profileUrl = userJson.path("html_url").asText("https://github.com/" + login);

            Creator creator = repository.upsertCreator(githubId, login, displayName, avatarUrl, profileUrl);
            String token = sessionService.createSessionToken(creator.id(), creator.username());

            Cookie sessionCookie = new Cookie(
                    SessionService.SESSION_COOKIE, token, "/", 7 * 24 * 3600, config.isHttps(), 0, true
            );
            sessionCookie.setSameSite(SameSite.LAX);
            ctx.cookie(sessionCookie);
            ctx.redirect("/publish");
        } catch (Exception e) {
            ctx.status(HttpStatus.BAD_GATEWAY).result("GitHub OAuth exchange failed.");
        }
    }

    private void handleLogout(Context ctx) {
        if (!isSameOrigin(ctx, config.baseUrl())) {
            ctx.status(HttpStatus.FORBIDDEN).result("Invalid origin.");
            return;
        }
        Optional<SessionService.SessionUser> userOpt = currentUser(ctx);
        if (userOpt.isPresent() && !sessionService.verifyCsrfToken(userOpt.get().creatorId(), ctx.formParam("csrf_token"))) {
            ctx.status(HttpStatus.FORBIDDEN).result("Invalid CSRF token.");
            return;
        }
        ctx.removeCookie(SessionService.SESSION_COOKIE, "/");
        ctx.redirect("/");
    }

    public static boolean isSameOrigin(Context ctx, String baseUrl) {
        String secFetchSite = ctx.header("Sec-Fetch-Site");
        if (secFetchSite != null && "cross-site".equalsIgnoreCase(secFetchSite.trim())) {
            return false;
        }
        boolean allowLocal = baseUrl != null && !baseUrl.startsWith("https://");
        String origin = ctx.header("Origin");
        if (origin != null && !origin.isBlank()) {
            return matchesAllowedOrigin(origin.trim(), baseUrl, allowLocal);
        }
        String referer = ctx.header("Referer");
        if (referer != null && !referer.isBlank()) {
            try {
                URI refUri = URI.create(referer.trim());
                String refOrigin = refUri.getScheme() + "://" + refUri.getAuthority();
                return matchesAllowedOrigin(refOrigin, baseUrl, allowLocal);
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesAllowedOrigin(String origin, String baseUrl, boolean allowLocal) {
        if (baseUrl != null && origin.equalsIgnoreCase(baseUrl)) {
            return true;
        }
        return allowLocal && (origin.startsWith("http://localhost:") || origin.startsWith("http://127.0.0.1:")
                || origin.equals("http://localhost") || origin.equals("http://127.0.0.1"));
    }

    private String exchangeCodeForToken(String code) throws Exception {
        String body = "client_id=" + encode(config.githubClientId())
                + "&client_secret=" + encode(config.githubClientSecret())
                + "&code=" + encode(code)
                + "&redirect_uri=" + encode(config.baseUrl() + "/auth/github/callback");

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://github.com/login/oauth/access_token"))
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        JsonNode json = mapper.readTree(resp.body());
        String token = json.path("access_token").asText("");
        if (token.isBlank()) {
            throw new IllegalStateException("No access_token in GitHub response");
        }
        return token;
    }

    private JsonNode fetchGithubUser(String accessToken) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://api.github.com/user"))
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer " + accessToken)
                .header("User-Agent", "mk8-tools")
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("GitHub user API returned " + resp.statusCode());
        }
        return mapper.readTree(resp.body());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
