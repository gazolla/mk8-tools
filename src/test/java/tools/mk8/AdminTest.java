package tools.mk8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.testtools.JavalinTest;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.mk8.config.AppConfig;
import tools.mk8.db.InMemoryRegistryRepository;
import tools.mk8.model.Models.Creator;
import tools.mk8.service.BundleValidator;
import tools.mk8.service.BundleValidatorTest;
import tools.mk8.service.PluginService;
import tools.mk8.storage.LocalStorageService;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AdminTest {

    @TempDir
    Path tempDir;

    private static final String ADMIN_TOKEN = "super-secret-admin-token-123456";
    private final ObjectMapper mapper = App.createObjectMapper();
    private final String secret = "0123456789abcdef0123456789abcdef";

    private AppConfig adminConfig(String token) {
        return new AppConfig(
                0, "http://localhost:8080", "", secret,
                "cid", "csec", "", "", "", "", "us-east-1", tempDir.toString(), "", token
        );
    }

    @Test
    void adminRequiresConfiguredTokenAndAuth() {
        InMemoryRegistryRepository repo = new InMemoryRegistryRepository();
        Javalin unconfigured = App.createJavalin(adminConfig(""), mapper, repo, new LocalStorageService(tempDir));
        JavalinTest.test(unconfigured, (server, client) -> {
            try (var res = client.get("/admin")) {
                assertEquals(503, res.code());
            }
            try (var res = client.get("/api/admin/dashboard")) {
                assertEquals(503, res.code());
            }
        });

        Javalin app = App.createJavalin(adminConfig(ADMIN_TOKEN), mapper, repo, new LocalStorageService(tempDir));
        JavalinTest.test(app, (server, client) -> {
            // Public navbar must NOT expose /admin
            try (var res = client.get("/")) {
                assertEquals(200, res.code());
                assertFalse(res.body().string().contains("/admin"));
            }

            // Unauthenticated /admin shows login gate, not dashboard
            try (var res = client.get("/admin")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("Admin Console"));
                assertTrue(html.contains("/admin/login"));
                assertFalse(html.contains("Registry &amp; Telemetry Dashboard"));
            }

            // Unauthenticated API returns 401
            try (var res = client.get("/api/admin/dashboard")) {
                assertEquals(401, res.code());
            }

            // Wrong Bearer token returns 401
            OkHttpClient http = new OkHttpClient();
            Request badReq = new Request.Builder()
                    .url(client.getOrigin() + "/api/admin/dashboard")
                    .header("Authorization", "Bearer wrong-token")
                    .build();
            try (var res = http.newCall(badReq).execute()) {
                assertEquals(401, res.code());
            }
        });
    }

    @Test
    void adminFullCrudAndDashboardWork() throws Exception {
        InMemoryRegistryRepository repo = new InMemoryRegistryRepository();
        LocalStorageService storage = new LocalStorageService(tempDir);
        Javalin app = App.createJavalin(adminConfig(ADMIN_TOKEN), mapper, repo, storage);

        JavalinTest.test(app, (server, client) -> {
            OkHttpClient http = new OkHttpClient();
            String base = client.getOrigin();
            String auth = "Bearer " + ADMIN_TOKEN;
            MediaType jsonType = MediaType.get("application/json");

            // 1. Users CRUD
            Request createUser = new Request.Builder()
                    .url(base + "/api/admin/users")
                    .header("Authorization", auth)
                    .post(RequestBody.create(mapper.writeValueAsString(Map.of(
                            "githubId", 9001,
                            "username", "alice",
                            "displayName", "Alice Dev"
                    )), jsonType))
                    .build();
            long aliceId;
            try (var res = http.newCall(createUser).execute()) {
                assertEquals(201, res.code());
                JsonNode j = mapper.readTree(res.body().string());
                aliceId = j.get("id").asLong();
                assertEquals("alice", j.get("username").asText());
            }

            Request updateUser = new Request.Builder()
                    .url(base + "/api/admin/users/" + aliceId)
                    .header("Authorization", auth)
                    .put(RequestBody.create(mapper.writeValueAsString(Map.of(
                            "username", "alice-mk8",
                            "displayName", "Alice Updated"
                    )), jsonType))
                    .build();
            try (var res = http.newCall(updateUser).execute()) {
                assertEquals(200, res.code());
                assertEquals("alice-mk8", mapper.readTree(res.body().string()).get("username").asText());
            }

            // 2. Plugins CRUD (publish 2 versions, update, verify, delete 1 version, delete plugin)
            PluginService pluginService = new PluginService(repo, storage, new BundleValidator(mapper));
            byte[] zip1 = BundleValidatorTest.zipOf(Map.of(
                    "plugin.json", BundleValidatorTest.validToolManifest("demo-tool", "1.0.0", false),
                    "WeatherTool.java", "public class WeatherTool {}",
                    "README.md", "# Demo Tool"
            ));
            byte[] zip2 = BundleValidatorTest.zipOf(Map.of(
                    "plugin.json", BundleValidatorTest.validToolManifest("demo-tool", "1.1.0", false),
                    "WeatherTool.java", "public class WeatherTool {}",
                    "README.md", "# Demo Tool"
            ));
            pluginService.publish(aliceId, zip1, "https://github.com/alice/demo", "v1");
            pluginService.publish(aliceId, zip2, "https://github.com/alice/demo", "v2");
            var d1 = pluginService.getDetail("demo-tool", "1.0.0", false, tools.mk8.db.Viewer.ADMIN).orElseThrow();
            var d2 = pluginService.getDetail("demo-tool", "1.1.0", false, tools.mk8.db.Viewer.ADMIN).orElseThrow();
            assertTrue(storage.get(d1.version().storageKey()).isPresent());
            assertTrue(storage.get(d2.version().storageKey()).isPresent());

            Request updatePlugin = new Request.Builder()
                    .url(base + "/api/admin/plugins/demo-tool")
                    .header("Authorization", auth)
                    .put(RequestBody.create(mapper.writeValueAsString(Map.of(
                            "authorId", aliceId,
                            "type", "tool",
                            "description", "Updated by admin",
                            "verified", true,
                            "tags", new String[]{"cli", "admin"},
                            "capabilities", new String[]{"tool.demo.run"}
                    )), jsonType))
                    .build();
            try (var res = http.newCall(updatePlugin).execute()) {
                assertEquals(200, res.code());
            }
            var updatedPlugin = pluginService.getDetail("demo-tool", null, false, tools.mk8.db.Viewer.ADMIN).orElseThrow();
            assertTrue(updatedPlugin.verified());
            assertEquals("Updated by admin", updatedPlugin.description());

            // 3. Recipes CRUD
            Request createRecipe = new Request.Builder()
                    .url(base + "/api/admin/recipes")
                    .header("Authorization", auth)
                    .post(RequestBody.create(mapper.writeValueAsString(Map.of(
                            "authorId", aliceId,
                            "recipe", Map.of(
                                    "recipe", "demo-app",
                                    "version", "1.0.0",
                                    "description", "Demo app recipe",
                                    "platform", ">=1.0.0",
                                    "plugins", new String[]{"demo-tool@1.1.0"}
                            )
                    )), jsonType))
                    .build();
            try (var res = http.newCall(createRecipe).execute()) {
                assertEquals(201, res.code());
            }

            Request updateRecipe = new Request.Builder()
                    .url(base + "/api/admin/recipes/demo-app")
                    .header("Authorization", auth)
                    .put(RequestBody.create(mapper.writeValueAsString(Map.of(
                            "authorId", aliceId,
                            "description", "Updated recipe desc",
                            "plugins", new String[]{"tool.demo@1.1.0"}
                    )), jsonType))
                    .build();
            try (var res = http.newCall(updateRecipe).execute()) {
                assertEquals(200, res.code());
            }

            // A published recipe version never changes: an edit that rewrites its JSON is refused
            Request rewriteRecipe = new Request.Builder()
                    .url(base + "/api/admin/recipes/demo-app")
                    .header("Authorization", auth)
                    .put(RequestBody.create(mapper.writeValueAsString(Map.of(
                            "authorId", aliceId,
                            "description", "Updated recipe desc",
                            "recipe", Map.of("recipe", "demo-app", "version", "1.0.0", "description", "Demo app recipe",
                                    "platform", ">=1.0.0", "plugins", new String[]{"evil-tool@6.6.6"})
                    )), jsonType))
                    .build();
            try (var res = http.newCall(rewriteRecipe).execute()) {
                assertEquals(400, res.code());
                assertTrue(res.body().string().contains("never changes"));
            }

            // 4. Tokens CRUD
            Request createToken = new Request.Builder()
                    .url(base + "/api/admin/tokens")
                    .header("Authorization", auth)
                    .post(RequestBody.create(mapper.writeValueAsString(Map.of(
                            "creatorId", aliceId,
                            "name", "CI Runner"
                    )), jsonType))
                    .build();
            long tokenId;
            try (var res = http.newCall(createToken).execute()) {
                assertEquals(201, res.code());
                JsonNode j = mapper.readTree(res.body().string());
                assertTrue(j.get("token").asText().startsWith("mk8_"));
                tokenId = j.get("item").get("id").asLong();
            }

            Request revokeToken = new Request.Builder()
                    .url(base + "/api/admin/tokens/" + tokenId)
                    .header("Authorization", auth)
                    .put(RequestBody.create(mapper.writeValueAsString(Map.of(
                            "name", "CI Runner Renamed",
                            "revoked", true
                    )), jsonType))
                    .build();
            try (var res = http.newCall(revokeToken).execute()) {
                assertEquals(200, res.code());
            }

            // 5. Dashboard stats reflect everything
            Request dashReq = new Request.Builder()
                    .url(base + "/api/admin/dashboard")
                    .header("Authorization", auth)
                    .build();
            try (var res = http.newCall(dashReq).execute()) {
                assertEquals(200, res.code());
                JsonNode dash = mapper.readTree(res.body().string());
                assertEquals(1, dash.get("totalCreators").asLong());
                assertEquals(1, dash.get("totalPlugins").asLong());
                assertEquals(2, dash.get("totalPluginVersions").asLong());
                assertEquals(1, dash.get("verifiedPlugins").asLong());
                assertEquals(1, dash.get("totalRecipes").asLong());
                assertEquals(0, dash.get("activeTokens").asLong());
                assertEquals(1, dash.get("revokedTokens").asLong());
                assertEquals(14, dash.get("dailyActivity").size());
            }

            // Record sample telemetry so charts render populated data, then verify Web UI /admin login + SVG charts
            repo.recordDownload("demo-tool", "1.1.0", "BR", "SP", "kiwi");
            repo.recordInstallerDownload("zip", "US", "CA", "curl");

            Request loginReq = new Request.Builder()
                    .url(base + "/admin/login")
                    .post(new okhttp3.FormBody.Builder().add("token", ADMIN_TOKEN).build())
                    .build();
            OkHttpClient noRedirectHttp = http.newBuilder().followRedirects(false).build();
            String adminCookie;
            try (var res = noRedirectHttp.newCall(loginReq).execute()) {
                assertEquals(302, res.code());
                adminCookie = res.header("Set-Cookie");
                assertNotNull(adminCookie);
                assertTrue(adminCookie.contains("mk8_admin="));
            }
            String cookiePair = adminCookie.split(";", 2)[0];
            try (var res = http.newCall(new Request.Builder()
                    .url(base + "/admin?tab=overview")
                    .header("Cookie", cookiePair)
                    .build()).execute()) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("/css/app.css?v="));
                assertTrue(html.contains("/img/admin-dashboard.jpg"));
                assertTrue(html.contains("/img/admin-plugins.jpg"));
                assertTrue(html.contains("/img/admin-recipes.jpg"));
                assertTrue(html.contains("/img/admin-tokens.jpg"));
                assertTrue(html.contains("/img/admin-users.jpg"));
                assertTrue(html.contains("vel-svg"));
                assertTrue(html.contains("spark-svg"));
                assertTrue(html.contains("donut-svg"));
                assertTrue(html.contains("radial-gauge"));
                assertTrue(html.contains("demo-tool"));
            }

            // 6. Clean deletes (delete user blocked while owning plugin/recipe -> 409, then clean up)
            Request deleteBlockedUser = new Request.Builder()
                    .url(base + "/api/admin/users/" + aliceId)
                    .header("Authorization", auth)
                    .delete()
                    .build();
            try (var res = http.newCall(deleteBlockedUser).execute()) {
                assertEquals(409, res.code());
            }

            // Delete plugin version 1.0.0, then delete whole plugin
            try (var res = http.newCall(new Request.Builder()
                    .url(base + "/api/admin/plugins/demo-tool/versions/1.0.0")
                    .header("Authorization", auth).delete().build()).execute()) {
                assertEquals(200, res.code());
                assertTrue(storage.get(d1.version().storageKey()).isEmpty());
            }
            try (var res = http.newCall(new Request.Builder()
                    .url(base + "/api/admin/plugins/demo-tool")
                    .header("Authorization", auth).delete().build()).execute()) {
                assertEquals(200, res.code());
                assertTrue(storage.get(d2.version().storageKey()).isEmpty());
            }
            try (var res = http.newCall(new Request.Builder()
                    .url(base + "/api/admin/recipes/demo-app")
                    .header("Authorization", auth).delete().build()).execute()) {
                assertEquals(200, res.code());
            }
            try (var res = http.newCall(new Request.Builder()
                    .url(base + "/api/admin/tokens/" + tokenId)
                    .header("Authorization", auth).delete().build()).execute()) {
                assertEquals(200, res.code());
            }
            try (var res = http.newCall(deleteBlockedUser).execute()) {
                assertEquals(200, res.code());
            }
        });
    }
}
