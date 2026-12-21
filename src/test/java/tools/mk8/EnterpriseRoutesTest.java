package tools.mk8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.mk8.config.AppConfig;
import tools.mk8.db.InMemoryRegistryRepository;
import tools.mk8.model.Models.Creator;
import tools.mk8.storage.LocalStorageService;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EnterpriseRoutesTest {

    @TempDir
    Path tempDir;

    private static final String ADMIN_TOKEN = "test-admin-secret-token-123456";

    private Javalin app;
    private String baseUrl;
    private InMemoryRegistryRepository repo;
    private final ObjectMapper mapper = App.createObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() {
        repo = new InMemoryRegistryRepository();
        AppConfig config = new AppConfig(
                0, "http://localhost", "", "test-session-secret-0123456789abcdef",
                "", "", "", "", "", "", "us-east-1", tempDir.toString(), "", ADMIN_TOKEN,
                "https://cal.example.com/mk8", "enterprise@example.com"
        );
        app = App.createJavalin(config, mapper, repo, new LocalStorageService(tempDir));
        app.start(0);
        baseUrl = "http://localhost:" + app.port();
    }

    @AfterEach
    void tearDown() {
        if (app != null) app.stop();
    }

    @Test
    void publicEnterprisePagesRenderInEnAndPt() throws Exception {
        for (String path : List.of("/enterprise", "/enterprise/use-cases", "/enterprise/compliance", "/enterprise/plans", "/enterprise/contact")) {
            HttpResponse<String> en = http.send(HttpRequest.newBuilder(URI.create(baseUrl + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, en.statusCode(), "EN " + path);
            assertTrue(en.body().contains("Enterprise"), "EN body " + path);

            HttpResponse<String> pt = http.send(HttpRequest.newBuilder(URI.create(baseUrl + path + "?lang=pt")).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, pt.statusCode(), "PT " + path);
        }
        HttpResponse<String> contact = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/enterprise/contact")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(contact.body().contains("https://cal.com") || contact.body().contains("https://cal.example.com/mk8"));
        assertTrue(contact.body().contains("enterprise@example.com"));

        // Default ENTERPRISE_NAV_ENABLED=false: hidden from home navbar & marked noindex for crawlers
        HttpResponse<String> home = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, home.statusCode());
        assertFalse(home.body().contains("href=\"/enterprise\""), "Enterprise link must be hidden from main navbar by default");

        HttpResponse<String> ent = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/enterprise")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, ent.statusCode());
        assertTrue(ent.body().contains("noindex, nofollow"), "Enterprise page must include noindex meta when nav is hidden");
        assertEquals("noindex, nofollow", ent.headers().firstValue("X-Robots-Tag").orElse(""));
    }

    @Test
    void privateRegistryHidesEnterprisePluginsAndRecipesWithoutValidToken() throws Exception {
        Creator author = repo.upsertCreator(1L, "mk8team", "MK8 Team", "", "");
        repo.publishPluginVersion(author.id(), "pub-tool", "tool", "1.0.0", "Public tool", "",
                List.of("public"), List.of("tool.pub"), "a".repeat(64), 100L, "pub.zip",
                mapper.readTree("{\"id\":\"pub-tool\"}"), List.of("plugin.json"), "");
        repo.publishPluginVersion(author.id(), "ent-audit", "system", "1.0.0", "Enterprise audit", "",
                List.of("enterprise"), List.of("system.audit.ent"), "b".repeat(64), 100L, "ent.zip",
                mapper.readTree("{\"id\":\"ent-audit\"}"), List.of("plugin.json"), "");

        // Admin creates org, issues mk8e_ token, and marks ent-audit as ENTERPRISE
        HttpResponse<String> orgRes = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/admin/enterprise/orgs"))
                .header("Authorization", "Bearer " + ADMIN_TOKEN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"slug\":\"acme-eu\",\"name\":\"Acme EU\",\"tier\":\"enterprise\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(201, orgRes.statusCode());
        long orgId = mapper.readTree(orgRes.body()).get("id").asLong();

        HttpResponse<String> tokRes = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/admin/enterprise/orgs/" + orgId + "/tokens"))
                .header("Authorization", "Bearer " + ADMIN_TOKEN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"prod-k8s\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(201, tokRes.statusCode());
        JsonNode tokJson = mapper.readTree(tokRes.body());
        String rawToken = tokJson.get("token").asText();
        long tokenId = tokJson.get("metadata").get("id").asLong();
        assertTrue(rawToken.startsWith("mk8e_"));

        HttpResponse<String> visRes = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/admin/enterprise/plugins/ent-audit/visibility"))
                .header("Authorization", "Bearer " + ADMIN_TOKEN)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"visibility\":\"ENTERPRISE\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, visRes.statusCode());

        // Anonymous request: sees pub-tool, does NOT see ent-audit
        HttpResponse<String> anonList = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/plugins")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, anonList.statusCode());
        assertTrue(anonList.body().contains("pub-tool"));
        assertFalse(anonList.body().contains("ent-audit"));

        HttpResponse<String> anonDetail = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/plugins/ent-audit")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(404, anonDetail.statusCode());

        // Enterprise token request: sees BOTH pub-tool and ent-audit
        HttpResponse<String> entList = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/plugins"))
                .header("Authorization", "Bearer " + rawToken).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, entList.statusCode());
        assertTrue(entList.body().contains("pub-tool"));
        assertTrue(entList.body().contains("ent-audit"));

        HttpResponse<String> entDetail = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/plugins/ent-audit"))
                .header("Authorization", "Bearer " + rawToken).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, entDetail.statusCode());

        // Revoke token -> ent-audit is hidden again
        HttpResponse<String> revRes = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/admin/enterprise/tokens/" + tokenId + "/revoke"))
                .header("Authorization", "Bearer " + ADMIN_TOKEN)
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, revRes.statusCode());

        HttpResponse<String> afterRevoke = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/plugins/ent-audit"))
                .header("Authorization", "Bearer " + rawToken).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(404, afterRevoke.statusCode());
    }

    @Test
    void enterprisePortalRequiresAuthAndShowsPrivateModulesAfterTokenLogin() throws Exception {
        Creator author = repo.upsertCreator(2L, "mk8team", "MK8 Team", "", "");
        repo.publishPluginVersion(author.id(), "ent-iam", "system", "1.0.0", "Enterprise IAM", "",
                List.of("enterprise"), List.of("system.iam"), "c".repeat(64), 100L, "iam.zip",
                mapper.readTree("{\"id\":\"ent-iam\"}"), List.of("plugin.json"), "");
        repo.setPluginVisibility("ent-iam", "ENTERPRISE", null);

        var org = repo.createEnterpriseOrg("bank-ie", "Bank IE", "enterprise", null);
        String rawToken = tools.mk8.service.ApiTokens.newEnterpriseToken();
        repo.createEnterpriseToken(org.id(), "portal-init", tools.mk8.service.ApiTokens.displayPrefix(rawToken),
                tools.mk8.service.ApiTokens.hash(rawToken), null);

        // Unauthenticated /enterprise/portal redirects to /enterprise/login
        HttpClient noRedirect = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        HttpResponse<String> unauth = noRedirect.send(HttpRequest.newBuilder(URI.create(baseUrl + "/enterprise/portal")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(302, unauth.statusCode());
        assertTrue(unauth.headers().firstValue("Location").orElse("").contains("/enterprise/login"));

        // Login with valid mk8e_ token sets signed session cookie
        HttpResponse<String> loginRes = noRedirect.send(HttpRequest.newBuilder(URI.create(baseUrl + "/enterprise/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("token=" + rawToken))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(302, loginRes.statusCode());
        String cookie = loginRes.headers().firstValue("Set-Cookie").orElse("");
        assertTrue(cookie.contains("mk8_ent_session="));
        String cookiePair = cookie.split(";", 2)[0];

        // Authenticated portal pages render and show private modules
        for (String path : List.of("/enterprise/portal", "/enterprise/portal/modules", "/enterprise/portal/tokens",
                "/enterprise/portal/compliance-pack", "/enterprise/portal/academy")) {
            HttpResponse<String> page = noRedirect.send(HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .header("Cookie", cookiePair).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, page.statusCode(), "Portal page " + path);
        }
        HttpResponse<String> mods = noRedirect.send(HttpRequest.newBuilder(URI.create(baseUrl + "/enterprise/portal/modules"))
                .header("Cookie", cookiePair).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(mods.body().contains("ent-iam"), "Private module visible in portal");

        // Creating a token via Portal POST must NEVER leak mk8e_ in Location URL (uses HttpOnly flash cookie)
        HttpResponse<String> createTok = noRedirect.send(HttpRequest.newBuilder(URI.create(baseUrl + "/enterprise/portal/tokens"))
                .header("Cookie", cookiePair)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("name=ci-runner"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(302, createTok.statusCode());
        String loc = createTok.headers().firstValue("Location").orElse("");
        assertEquals("/enterprise/portal/tokens", loc, "Token must NEVER appear in redirect URL");
        assertFalse(loc.contains("mk8e_"), "No mk8e_ secret in Location header");
        String flashCookie = createTok.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("mk8_ent_flash_tok=")).findFirst().orElse("");
        assertTrue(flashCookie.contains("HttpOnly"), "Flash cookie must be HttpOnly");

        // Admin member CRUD
        HttpResponse<String> addMem = http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/admin/enterprise/orgs/" + org.id() + "/members"))
                .header("Authorization", "Bearer " + ADMIN_TOKEN)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"githubUsername\":\"alice-ie\",\"email\":\"alice@bank.ie\",\"role\":\"admin\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(201, addMem.statusCode());
        assertTrue(repo.findActiveEnterpriseOrgForUsername("alice-ie").isPresent());
    }
}
