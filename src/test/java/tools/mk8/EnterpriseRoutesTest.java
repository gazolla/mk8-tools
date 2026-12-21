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
        assertTrue(contact.body().contains("https://cal.example.com/mk8"));
        assertTrue(contact.body().contains("enterprise@example.com"));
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
}
