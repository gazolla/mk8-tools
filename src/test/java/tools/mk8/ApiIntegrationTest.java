package tools.mk8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.testtools.JavalinTest;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.mk8.config.AppConfig;
import tools.mk8.db.InMemoryRegistryRepository;
import tools.mk8.model.Models.Creator;
import tools.mk8.routes.AuthRoutes;
import tools.mk8.service.ApiTokens;
import tools.mk8.service.BundleValidatorTest;
import tools.mk8.service.RateLimiter;
import tools.mk8.service.SessionService;
import tools.mk8.storage.LocalStorageService;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ApiIntegrationTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = App.createObjectMapper();
    private final String secret = "0123456789abcdef0123456789abcdef";

    private AppConfig testConfig() {
        return new AppConfig(
                0, "http://localhost:8080", "", secret,
                "cid", "csec", "", "", "", "", "us-east-1", tempDir.toString(), ""
        );
    }

    @Test
    void healthAndWebPagesRespondOk() {
        InMemoryRegistryRepository repo = new InMemoryRegistryRepository();
        Javalin app = App.createJavalin(testConfig(), mapper, repo, new LocalStorageService(tempDir));

        JavalinTest.test(app, (server, client) -> {
            try (var res = client.get("/api/health")) {
                assertEquals(200, res.code());
                JsonNode json = mapper.readTree(res.body().string());
                assertTrue(json.get("ok").asBoolean());
                assertEquals("up", json.get("db").asText());
                assertEquals("local", json.get("storage").asText());
            }

            try (var res = client.get("/")) {
                assertEquals(200, res.code());
                assertNotNull(res.header("Content-Security-Policy"));
                assertNotNull(res.header("Permissions-Policy"));
                String html = res.body().string();
                assertTrue(html.contains("<html lang=\"en\">"));
                assertTrue(html.contains("Explore plugins"));
                assertTrue(html.contains("<h1>MK8 &amp; Kiwi</h1>"));
                assertTrue(html.contains("irm https://mk8.tools/install.ps1 | iex"));
                assertTrue(html.contains("curl -fsSL https://mk8.tools/install.sh | bash"));
                assertTrue(html.contains("jbang mk8 new kiwi kiwi"));
                assertTrue(html.contains("jbang mk8 onboard kiwi"));
                assertFalse(html.contains("Layered Architecture"));
                assertFalse(html.contains("Recent Publications"));
                assertFalse(html.contains("__MK8_NONCE__"));
                assertTrue(html.contains("hero-updated"));
                assertTrue(html.contains("Site updated "));
                assertTrue(html.contains("data-local-time=\"datetime\""));
                assertTrue(html.contains("<time datetime=\""));
                assertFalse(html.contains("Catalog updated "));
                assertFalse(html.contains("${maven.build.timestamp}"));
                assertTrue(html.contains("OpenRouter") && html.contains("OPENROUTER_API_KEY"));
                assertTrue(html.contains("Brave Search") && html.contains("BRAVE_API_KEY"));
                assertTrue(html.contains("Telegram") && html.contains("TELEGRAM_BOT_TOKEN"));
                assertTrue(html.contains("All control in your hands"));
                assertTrue(html.contains("href=\"/commands\""));
                assertTrue(html.contains("Recipes and runtime customization"));
            }
            try (var res = client.get("/commands")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("<html lang=\"en\">"));
                assertTrue(html.contains("All control in your hands"));
                assertTrue(html.contains("id=\"1-install-and-update\""));
                assertTrue(html.contains("id=\"2-the-mk8-command\""));
                assertTrue(html.contains("jbang mk8 new kiwi kiwi"));
                assertTrue(html.contains("href=\"/manual\""));
                assertTrue(html.contains("/lang/pt"));
            }
            try (var res = client.get("/manual")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("<html lang=\"en\">"));
                assertTrue(html.contains("MK8 &amp; Kiwi User Manual"));
                assertTrue(html.contains("id=\"1-what-mk8-and-kiwi-are\""));
                assertTrue(html.contains("href=\"/commands#in-the-console\""));
            }
            try (var res = client.get("/manual?lang=pt")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("<html lang=\"pt-BR\">"));
                assertTrue(html.contains("Manual de Uso do MK8 &amp; Kiwi"));
                assertTrue(html.contains("href=\"/commands"));
            }
            try (var res = client.get("/interface")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("<html lang=\"en\">"));
                assertTrue(html.contains("Dashboard &amp; MK8Builder"));
                assertTrue(html.contains("/img/dashboard-overview.png"));
                assertTrue(html.contains("/img/dashboard-workflows.png"));
                assertTrue(html.contains("/img/dashboard-traces.png"));
                assertTrue(html.contains("/img/builder-map.png"));
                assertTrue(html.contains("/img/builder-agents.png"));
                assertTrue(html.contains("/img/builder-keys.png"));
            }
            try (var res = client.get("/interface?lang=pt")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("<html lang=\"pt-BR\">"));
                assertTrue(html.contains("Dashboard do Kiwi"));
                assertTrue(html.contains("MK8Builder"));
            }
            try (var res = client.get("/commands?lang=pt")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("<html lang=\"pt-BR\">"));
                assertTrue(html.contains("Todo controle em suas mãos"));
                assertTrue(html.contains("id=\"1-instalar-e-atualizar\""));
                assertTrue(html.contains("/lang/en"));
            }
            try (var res = client.request("/lang/en", req -> req.get().header("Referer", "http://localhost:8080/commands?lang=pt&foo=bar"))) {
                assertEquals(200, res.code());
                // Redirect strips ?lang=pt so the newly set mk8_lang=en cookie takes effect while preserving other params
                assertEquals("/commands?foo=bar", res.request().url().encodedPath() + (res.request().url().encodedQuery() != null ? "?" + res.request().url().encodedQuery() : ""));
            }
            try (var res = client.get("/install")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("install.ps1"));
                assertTrue(html.contains("jbang mk8 onboard kiwi"));
                assertTrue(html.contains("~/.mk8/platform") && html.contains("Manual (git)"));
                assertTrue(html.contains("Installers updated "));
                assertFalse(html.contains("__MK8_INSTALL_META__"));
                assertFalse(html.contains("projects/Kiwi/Start.java") || html.contains("mk8-kiwi.zip"));
            }
            try (var res = client.get("/install?lang=pt")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("Instaladores atualizados em "));
                assertFalse(html.contains("__MK8_INSTALL_META__"));
            }
            try (var res = client.get("/download/mk8-kiwi.zip")) {           // the old archive link: the installers
                assertEquals(200, res.code());
                assertTrue(res.body().string().contains("install.ps1"));
            }
            try (var res = client.get("/?lang=pt")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("<html lang=\"pt-BR\">"));
                assertTrue(html.contains("Explorar plugins"));
                assertTrue(html.contains("Site atualizado em "));
                assertTrue(html.contains("Atualizado em <time"));
                assertTrue(html.contains("Todo controle em suas mãos"));
                assertTrue(html.contains("OpenRouter") && html.contains("Brave Search") && html.contains("Telegram"));
                assertTrue(html.contains("Receitas e customização em uso"));
            }
            try (var res = client.get("/install.ps1")) {
                assertEquals(200, res.code());
                assertTrue(res.body().string().contains("kiwi.cmd"));
            }
            try (var res = client.get("/install.sh")) {
                assertEquals(200, res.code());
                assertTrue(res.body().string().contains("jbang"));
            }
            try (var res = client.request("/install.sh", req -> req.get().header("User-Agent", "Mozilla/5.0 (compatible; GoogleOther)"))) {
                assertEquals(200, res.code());
            }
            try (var res = client.get("/robots.txt")) {
                assertEquals(200, res.code());
                String txt = res.body().string();
                assertTrue(txt.contains("Disallow: /admin")
                        && txt.contains("User-agent: Bytespider")
                        && txt.contains("User-agent: GoogleOther")
                        && txt.contains("Allow: /"));
            }
            try (var res = client.get("/api/stats/installers")) {
                assertEquals(200, res.code());
                JsonNode json = mapper.readTree(res.body().string());
                assertEquals(3, json.get("total").asLong());
                assertEquals(1, json.get("byKind").get("zip").asLong());
                assertEquals(1, json.get("byKind").get("ps1").asLong());
                assertEquals(1, json.get("byKind").get("sh").asLong());
            }
            try (var res = client.get("/docs")) {
                assertEquals(200, res.code());
            }
            try (var res = client.get("/about")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("Sebastiao Gazolla Jr"));
                assertTrue(html.contains("gazolla"));
                assertTrue(html.contains("Software engineer and backend architect based in Brasília"));
                assertTrue(html.contains("SouJava Brasília") && html.contains("Home Assistant"));
            }
            try (var res = client.get("/about?lang=pt")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("Engenheiro de software e arquiteto backend residente em Brasília"));
                assertTrue(html.contains("SouJava Brasília") && html.contains("Home Assistant"));
            }
            assertEquals(200, client.get("/terms").code());
            assertEquals(200, client.get("/privacy").code());
            try (var res = client.get("/security")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("What runs is what was published"));
                assertTrue(html.contains("MK8 1.0.2+"));
                assertFalse(html.contains("ghp_"));
                assertFalse(html.contains("/admin"));
            }
            try (var res = client.get("/security?lang=pt")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("O que roda é o que foi publicado"));
                assertFalse(html.contains("ghp_"));
            }
            assertEquals(200, client.get("/terms?lang=pt").code());
            try (var res = client.get("/create")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("copy-prompt-btn"));
                assertTrue(html.contains("ai-prompt"));
            }
            try (var res = client.get("/plugins")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("Browse tools, agents, and system plugins"));
                assertTrue(html.contains("tool") && html.contains("agent") && html.contains("system"));
                assertFalse(html.contains("Browse verified tools, agents, and system services"));
            }
            try (var res = client.get("/plugins?lang=pt")) {
                assertEquals(200, res.code());
                assertTrue(res.body().string().contains("Explore tools, agentes e serviços system"));
            }
            assertEquals(200, client.get("/publish").code());
        });
    }

    @Test
    void publishSearchDownloadAndOwnershipRulesWorkEndToEnd() throws Exception {
        InMemoryRegistryRepository repo = new InMemoryRegistryRepository();
        Creator alice = repo.upsertCreator(1001L, "alice", "Alice", "https://example.com/a.png", "https://github.com/alice");
        Creator bob = repo.upsertCreator(1002L, "bob", "Bob", "https://example.com/b.png", "https://github.com/bob");

        SessionService sessions = new SessionService(secret);
        String aliceCookie = SessionService.SESSION_COOKIE + "=" + sessions.createSessionToken(alice.id(), alice.username());
        String bobCookie = SessionService.SESSION_COOKIE + "=" + sessions.createSessionToken(bob.id(), bob.username());

        byte[] bundleV1 = BundleValidatorTest.zipOf(Map.of(
                "plugin.json", BundleValidatorTest.validToolManifest("weather-tool", "1.0.0", false),
                "WeatherTool.java", "public class WeatherTool {}",
                "README.md", "# Weather Tool\n\n<script>alert(1)</script>"
        ));

        Javalin app = App.createJavalin(testConfig(), mapper, repo, new LocalStorageService(tempDir));

        JavalinTest.test(app, (server, client) -> {
            // Unauthenticated publish -> 401
            try (var res = postBundle(client, bundleV1, null)) {
                assertEquals(401, res.code());
            }

            // Cross-site browser publish without CSRF -> 403
            try (var res = client.request("/api/plugins", req -> {
                RequestBody body = new MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart("bundle", "weather-tool.zip", RequestBody.create(bundleV1, MediaType.parse("application/zip")))
                        .build();
                req.post(body);
                req.header("Cookie", aliceCookie);
                req.header("Sec-Fetch-Site", "cross-site");
            })) {
                assertEquals(403, res.code());
            }

            // Logout without CSRF token -> 403
            try (var res = client.request("/auth/logout", req -> {
                req.post(RequestBody.create(new byte[0], null));
                req.header("Cookie", aliceCookie);
            })) {
                assertEquals(403, res.code());
            }

            // Authenticated publish -> 201
            String expectedSha;
            try (var res = postBundle(client, bundleV1, aliceCookie)) {
                assertEquals(201, res.code());
                JsonNode json = mapper.readTree(res.body().string());
                assertEquals("weather-tool", json.get("id").asText());
                assertEquals("1.0.0", json.get("version").asText());
                expectedSha = json.get("sha256").asText();
                assertEquals(64, expectedSha.length());
            }

            // Duplicate version -> 409 Conflict
            try (var res = postBundle(client, bundleV1, aliceCookie)) {
                assertEquals(409, res.code());
            }

            // Different author trying to publish v1.0.1 of alice's plugin -> 403 Forbidden
            byte[] bundleV2 = BundleValidatorTest.zipOf(Map.of(
                    "plugin.json", BundleValidatorTest.validToolManifest("weather-tool", "1.0.1", false),
                    "WeatherTool.java", "public class WeatherTool {}",
                    "README.md", "# Weather Tool v1.0.1"
            ));
            try (var res = postBundle(client, bundleV2, bobCookie)) {
                assertEquals(403, res.code());
            }

            // Search API
            try (var res = client.get("/api/plugins?q=weather&type=tool")) {
                assertEquals(200, res.code());
                JsonNode json = mapper.readTree(res.body().string());
                assertEquals(1, json.get("total").asLong());
                assertEquals("weather-tool", json.get("items").get(0).get("id").asText());
            }

            // Detail API
            try (var res = client.get("/api/plugins/weather-tool")) {
                assertEquals(200, res.code());
                JsonNode json = mapper.readTree(res.body().string());
                assertEquals("1.0.0", json.get("latestVersion").asText());
                assertEquals(expectedSha, json.get("version").get("sha256").asText());
            }

            // Download API + checksum header + download counter & region/client analytics
            try (var res = client.request("/api/plugins/weather-tool/download", req -> {
                req.get();
                req.header("CF-IPCountry", "BR");
                req.header("User-Agent", "Kiwi/1.0");
            })) {
                assertEquals(200, res.code());
                assertEquals("application/zip", res.header("Content-Type"));
                assertEquals(expectedSha, res.header("X-Checksum-Sha256"));
                assertArrayEquals(bundleV1, res.body().bytes());
            }

            try (var res = client.get("/api/plugins/weather-tool")) {
                JsonNode json = mapper.readTree(res.body().string());
                assertEquals(1, json.get("downloads").asLong());
            }

            try (var res = client.get("/api/plugins/weather-tool/stats")) {
                assertEquals(200, res.code());
                JsonNode json = mapper.readTree(res.body().string());
                assertEquals(1, json.get("totalDownloads").asLong());
                assertEquals(1, json.get("byCountry").get("BR").asLong());
                assertEquals(1, json.get("byClient").get("Kiwi").asLong());
            }

            try (var res = client.get("/api/stats")) {
                assertEquals(200, res.code());
                JsonNode json = mapper.readTree(res.body().string());
                assertEquals(1, json.get("totalPlugins").asLong());
                assertEquals(1, json.get("totalDownloads").asLong());
            }

            // Declared crawlers are refused bundle downloads without inflating telemetry; MK8 clients succeed
            try (var res = client.request("/api/plugins/weather-tool/download", req -> {
                req.get();
                req.header("User-Agent", "Mozilla/5.0 (compatible; Googlebot/2.1)");
            })) {
                assertEquals(403, res.code());
            }
            try (var res = client.request("/api/plugins/weather-tool/download", req -> {
                req.get();
                req.header("CF-IPCountry", "BR");
                req.header("User-Agent", "MK8 registry client");
            })) {
                assertEquals(200, res.code());
            }
            try (var res = client.get("/api/stats")) {
                assertEquals(200, res.code());
                assertEquals(2, mapper.readTree(res.body().string()).get("totalDownloads").asLong());
            }

            // Detail HTML page escapes raw <script> in README and renders timestamps
            try (var res = client.get("/plugins/weather-tool")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertFalse(html.contains("<script>alert(1)</script>"));
                assertTrue(html.contains("Published <time datetime=\""));
            }

            try (var res = client.get("/plugins")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("Updated <time datetime=\""));
            }

            try (var res = client.get("/")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("Site updated "));
                assertTrue(html.contains("Catalog updated <time datetime=\""));
            }

            try (var res = client.get("/?lang=pt")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("Site atualizado em "));
                assertTrue(html.contains("Catálogo atualizado em <time datetime=\""));
            }
        });
    }

    @Test
    void rateLimiterAndHttpsOriginChecksWork() {
        RateLimiter limiter = new RateLimiter();
        assertTrue(limiter.allow("test", "1.2.3.4", 2, 60_000L));
        assertTrue(limiter.allow("test", "1.2.3.4", 2, 60_000L));
        assertFalse(limiter.allow("test", "1.2.3.4", 2, 60_000L));
        assertTrue(limiter.allow("test", "5.6.7.8", 2, 60_000L));
    }

    /** Behind Cloudflare each visitor has a limit of its own; coming straight, nobody chooses the address counted. */
    @Test
    void theLimitCountsTheVisitorNotCloudflareNorAForgedAddress() {
        Javalin app = App.createJavalin(testConfig(), mapper, new InMemoryRegistryRepository(), new LocalStorageService(tempDir));
        JavalinTest.test(app, (server, client) -> {
            assertEquals(60, accepted(client, 61, i -> "172.68.1.1", i -> "203.0.113.7"));     // through Cloudflare
            assertEquals(1, accepted(client, 1, i -> "172.68.1.1", i -> "203.0.113.8"));       // another visitor, same Cloudflare address
            assertEquals(0, accepted(client, 1, i -> "162.158.9.9", i -> "203.0.113.7"));      // the first one, by another Cloudflare address
            assertEquals(60, accepted(client, 61, i -> "198.51.100.5", i -> "203.0.114." + i)); // not Cloudflare: its header is ignored
            assertEquals(60, accepted(client, 61, i -> "2606:4700::1", i -> "2001:db8:1:2::" + Integer.toHexString(i + 1))); // one IPv6 network, one visitor
        });
    }

    private static int accepted(io.javalin.testtools.HttpClient client, int times,
                                java.util.function.IntFunction<String> edge, java.util.function.IntFunction<String> visitor) {
        int ok = 0;
        for (int i = 0; i < times; i++) {
            int n = i;
            try (var res = client.request("/api/plugins/none/download",
                    req -> req.header("X-Forwarded-For", edge.apply(n)).header("CF-Connecting-IP", visitor.apply(n)))) {
                if (res.code() != 429) ok++;
            }
        }
        return ok;
    }

    @Test
    void publishingTokensPublishWithoutASessionAndCanBeRevoked() throws Exception {
        InMemoryRegistryRepository repo = new InMemoryRegistryRepository();
        Creator alice = repo.upsertCreator(1001L, "alice", "Alice", "https://example.com/a.png", "https://github.com/alice");
        SessionService sessions = new SessionService(secret);
        String aliceCookie = SessionService.SESSION_COOKIE + "=" + sessions.createSessionToken(alice.id(), alice.username());
        byte[] bundle = BundleValidatorTest.zipOf(Map.of(
                "plugin.json", BundleValidatorTest.validToolManifest("weather-tool", "1.0.0", false),
                "WeatherTool.java", "public class WeatherTool {}",
                "README.md", "# Weather Tool"));
        byte[] bundleV2 = BundleValidatorTest.zipOf(Map.of(
                "plugin.json", BundleValidatorTest.validToolManifest("weather-tool", "1.0.1", false),
                "WeatherTool.java", "public class WeatherTool {}",
                "README.md", "# Weather Tool"));

        Javalin app = App.createJavalin(testConfig(), mapper, repo, new LocalStorageService(tempDir));
        JavalinTest.test(app, (server, client) -> {
            // The tokens page needs a signed-in creator
            try (var res = client.request("/tokens", req -> req.get())) {
                assertTrue(res.code() == 302 || res.request().url().toString().contains("/auth/github") || res.code() == 200);
            }
            // Creating a token: CSRF required
            try (var res = client.request("/tokens", req -> {
                req.post(new okhttp3.FormBody.Builder().add("name", "Kiwi").build());
                req.header("Cookie", aliceCookie);
            })) {
                assertEquals(403, res.code());
            }
            String token;
            try (var res = client.request("/tokens", req -> {
                req.post(new okhttp3.FormBody.Builder().add("name", "Kiwi")
                        .add("csrf_token", sessions.createCsrfToken(alice.id())).build());
                req.header("Cookie", aliceCookie);
            })) {
                assertEquals(200, res.code());
                String html = res.body().string();
                var m = java.util.regex.Pattern.compile("mk8_[A-Za-z0-9_-]{40,}").matcher(html);
                assertTrue(m.find(), "the new token is shown once");
                token = m.group();
                assertEquals("no-store", res.header("Cache-Control"));
            }
            assertEquals(1, repo.listApiTokens(alice.id()).size());
            try (var res = client.request("/tokens", req -> req.header("Cookie", aliceCookie))) {
                String html = res.body().string();
                assertTrue(html.contains(ApiTokens.displayPrefix(token)) && !html.contains(token), "listed by prefix only");
                assertTrue(html.contains("How to use your token"));
                assertTrue(html.contains("MK8_TOOLS_TOKEN") && html.contains("POST /api/plugins")
                        && html.contains("POST /api/recipes") && html.contains("GET /api/me"));
            }
            try (var res = client.request("/tokens?lang=pt", req -> req.header("Cookie", aliceCookie))) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("Como usar seu token") && html.contains("POST /api/recipes"));
            }

            // Publishing with the token: no cookie, no CSRF
            try (var res = postWithToken(client, bundle, token)) {
                assertEquals(201, res.code());
                assertEquals("weather-tool", mapper.readTree(res.body().string()).get("id").asText());
            }
            assertNotNull(repo.listApiTokens(alice.id()).get(0).lastUsedAt(), "last use recorded");
            try (var res = postWithToken(client, bundle, "mk8_" + "x".repeat(43))) {
                assertEquals(401, res.code());
            }
            try (var res = postWithToken(client, bundle, "not-a-token")) {
                assertEquals(401, res.code());
            }

            // Revoked: it stops working at once
            long id = repo.listApiTokens(alice.id()).get(0).id();
            try (var res = client.request("/tokens/" + id + "/revoke", req -> {
                req.post(new okhttp3.FormBody.Builder().add("csrf_token", sessions.createCsrfToken(alice.id())).build());
                req.header("Cookie", aliceCookie);
            })) {
                assertTrue(res.code() == 302 || res.code() == 200);
            }
            assertTrue(repo.listApiTokens(alice.id()).isEmpty());
            try (var res = postWithToken(client, bundleV2, token)) {
                assertEquals(401, res.code());
            }
        });
    }

    private static okhttp3.Response postWithToken(io.javalin.testtools.HttpClient client, byte[] zipBytes, String token) {
        RequestBody body = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("bundle", "weather-tool.zip", RequestBody.create(zipBytes, MediaType.parse("application/zip")))
                .build();
        return client.request("/api/plugins", req -> {
            req.post(body);
            req.header("Authorization", "Bearer " + token);
        });
    }

    private static okhttp3.Response postBundle(io.javalin.testtools.HttpClient client, byte[] zipBytes, String cookieHeader) {
        RequestBody body = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("bundle", "weather-tool.zip", RequestBody.create(zipBytes, MediaType.parse("application/zip")))
                .build();
        return client.request("/api/plugins", req -> {
            req.post(body);
            if (cookieHeader != null) {
                req.header("Cookie", cookieHeader);
            }
        });
    }
}
