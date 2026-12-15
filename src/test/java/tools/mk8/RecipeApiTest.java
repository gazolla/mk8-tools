package tools.mk8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.testtools.JavalinTest;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.mk8.config.AppConfig;
import tools.mk8.db.InMemoryRegistryRepository;
import tools.mk8.model.Models.Creator;
import tools.mk8.service.ApiTokens;
import tools.mk8.service.SessionService;
import tools.mk8.storage.LocalStorageService;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Recipes on mk8.tools: publish (token or session), validation against the catalog, ownership, API, pages, /api/me. */
class RecipeApiTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = App.createObjectMapper();
    private final String secret = "0123456789abcdef0123456789abcdef";

    private AppConfig testConfig() {
        return new AppConfig(0, "http://localhost:8080", "", secret,
                "cid", "csec", "", "", "", "", "us-east-1", tempDir.toString(), "");
    }

    /** Two published plugins to build recipes from: a tool and an agent (the front door). */
    private void seedPlugins(InMemoryRegistryRepository repo, long authorId) {
        for (String[] p : List.of(new String[]{"weather-tool", "tool"}, new String[]{"helper", "agent"})) {
            JsonNode manifest = mapper.createObjectNode().put("id", p[0]).put("type", p[1]).put("version", "1.0.0");
            repo.publishPluginVersion(authorId, p[0], p[1], "1.0.0", p[0] + " plugin", null, List.of(), List.of(),
                    "a".repeat(64), 10, "plugins/" + p[0], manifest, List.of("plugin.json"), null);
        }
    }

    private static String recipe(String name, String version, String plugins, String extra) {
        return "{\"recipe\":\"" + name + "\",\"version\":\"" + version + "\",\"description\":\"A test application\","
                + "\"platform\":\">=1.0.0\",\"plugins\":[" + plugins + "]" + extra + "}";
    }

    private static final String GOOD_PLUGINS = "\"weather-tool@1.0.0\",\"helper@1.0.0\"";

    private static okhttp3.Response post(io.javalin.testtools.HttpClient client, String json, String token) {
        return client.request("/api/recipes", req -> {
            req.post(RequestBody.create(json, MediaType.parse("application/json")));
            if (token != null) req.header("Authorization", "Bearer " + token);
        });
    }

    private static String token(InMemoryRegistryRepository repo, Creator c) {
        String t = ApiTokens.newToken();
        repo.createApiToken(c.id(), "test", ApiTokens.displayPrefix(t), ApiTokens.hash(t));
        return t;
    }

    @Test
    void publishFetchSearchAndOwnership() throws Exception {
        InMemoryRegistryRepository repo = new InMemoryRegistryRepository();
        Creator alice = repo.upsertCreator(1001L, "alice", "Alice", "https://example.com/a.png", "https://github.com/alice");
        Creator bob = repo.upsertCreator(1002L, "bob", "Bob", "https://example.com/b.png", "https://github.com/bob");
        seedPlugins(repo, alice.id());
        String aliceToken = token(repo, alice), bobToken = token(repo, bob);
        Javalin app = App.createJavalin(testConfig(), mapper, repo, new LocalStorageService(tempDir));

        JavalinTest.test(app, (server, client) -> {
            String v1 = recipe("mini", "1.0.0", GOOD_PLUGINS, ",\"frontDoor\":\"helper\"");
            try (var res = post(client, v1, null)) { assertEquals(401, res.code()); }
            try (var res = post(client, v1, "mk8_" + "x".repeat(43))) { assertEquals(401, res.code()); }

            try (var res = post(client, v1, aliceToken)) {
                assertEquals(201, res.code());
                JsonNode j = mapper.readTree(res.body().string());
                assertEquals("mini", j.get("name").asText());
                assertEquals("/recipes/mini", j.get("url").asText());
            }
            try (var res = post(client, v1, aliceToken)) { assertEquals(409, res.code(), "a published version never changes"); }
            try (var res = post(client, recipe("mini", "1.0.1", GOOD_PLUGINS, ""), bobToken)) {
                assertEquals(403, res.code(), "the name is alice's");
            }
            try (var res = post(client, recipe("mini", "1.1.0", "\"weather-tool@1.0.0\"", ""), aliceToken)) { assertEquals(201, res.code()); }

            // The API: list, search, detail (latest and a version), the recipe itself
            try (var res = client.get("/api/recipes")) {
                JsonNode j = mapper.readTree(res.body().string());
                assertEquals(1, j.get("total").asInt());
                assertEquals("1.1.0", j.get("items").get(0).get("latestVersion").asText());
                assertEquals("alice", j.get("items").get(0).get("author").get("username").asText());
            }
            try (var res = client.get("/api/recipes?q=test+app")) { assertEquals(1, mapper.readTree(res.body().string()).get("total").asInt()); }
            try (var res = client.get("/api/recipes?q=nothing-like-it")) { assertEquals(0, mapper.readTree(res.body().string()).get("total").asInt()); }
            try (var res = client.get("/api/recipes/mini")) {
                JsonNode j = mapper.readTree(res.body().string());
                assertEquals("1.1.0", j.get("version").get("version").asText());
                assertEquals(2, j.get("versions").size());
                assertTrue(j.get("version").get("recipeUrl").asText().endsWith("/api/recipes/mini/versions/1.1.0"));
            }
            try (var res = client.get("/api/recipes/mini?version=1.0.0")) {
                assertEquals("helper", mapper.readTree(res.body().string()).get("version").get("recipe").get("frontDoor").asText());
            }
            try (var res = client.get("/api/recipes/mini/versions/1.0.0")) {
                assertEquals(200, res.code());
                assertEquals(mapper.readTree(v1), mapper.readTree(res.body().string()), "served as published");
            }
            try (var res = client.get("/api/recipes/mini")) { assertEquals(1, mapper.readTree(res.body().string()).get("downloads").asInt()); }
            assertEquals(404, client.get("/api/recipes/nope").code());
            assertEquals(404, client.get("/api/recipes/mini/versions/9.9.9").code());

            // The pages
            try (var res = client.get("/recipes")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("/recipes/mini") && html.contains("A test application"));
                assertTrue(html.contains("Updated <time datetime=\""));
                assertTrue(html.contains("Pre-built Kiwi &amp; MK8 customizations") && html.contains("on the fly"));
            }
            try (var res = client.get("/recipes?lang=pt")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("Customizações prontas do Kiwi") && html.contains("on the fly"));
            }
            try (var res = client.get("/recipes/mini?version=1.0.0")) {
                assertEquals(200, res.code());
                String html = res.body().string();
                assertTrue(html.contains("jbang mk8 new mini"));
                assertTrue(html.contains("/plugins/helper?version=1.0.0") && html.contains("front door"));
                assertTrue(html.contains("Published <time datetime=\""));
            }
            assertEquals(404, client.get("/recipes/nope").code());
            try (var res = client.get("/")) {
                String html = res.body().string();
                assertTrue(html.contains("href=\"/recipes\""), "in the menu");
                assertTrue(html.contains("Catalog updated <time datetime=\""));
            }
        });
    }

    @Test
    void invalidRecipesAreRefusedWithEveryProblem() throws Exception {
        InMemoryRegistryRepository repo = new InMemoryRegistryRepository();
        Creator alice = repo.upsertCreator(1001L, "alice", "Alice", "", "");
        seedPlugins(repo, alice.id());
        String t = token(repo, alice);
        record Case(String json, String says) {}
        for (Case c : List.of(
                    new Case("not json", "not valid JSON"),
                    new Case("[]", "a JSON object"),
                    new Case(recipe("Bad Name", "1.0.0", GOOD_PLUGINS, ""), "recipe must be a name"),
                    new Case(recipe("mini", "1.0", GOOD_PLUGINS, ""), "version must be like"),
                    new Case(recipe("mini", "1.0.0", "", ""), "at least one"),
                    new Case(recipe("mini", "1.0.0", "\"weather-tool\"", ""), "'weather-tool' is not"),
                    new Case(recipe("mini", "1.0.0", "\"weather-tool@1.0.0\",\"weather-tool@1.0.0\"", ""), "listed twice"),
                    new Case(recipe("mini", "1.0.0", "\"ghost@1.0.0\"", ""), "ghost@1.0.0 is not published"),
                    new Case(recipe("mini", "1.0.0", "\"weather-tool@2.0.0\"", ""), "weather-tool@2.0.0 is not published"),
                    new Case(recipe("mini", "1.0.0", GOOD_PLUGINS, ",\"frontDoor\":\"other\""), "not one of the recipe's plugins"),
                    new Case(recipe("mini", "1.0.0", GOOD_PLUGINS, ",\"frontDoor\":\"weather-tool\""), "is a tool, not an agent"),
                    new Case(recipe("mini", "1.0.0", GOOD_PLUGINS, ",\"script\":\"rm -rf\""), "unknown field 'script'"),
                    new Case(recipe("mini", "1.0.0", GOOD_PLUGINS, "").replace(">=1.0.0", "latest"), "platform must be"),
                    new Case(recipe("mini", "1.0.0", GOOD_PLUGINS, "").replace("A test application", "x".repeat(501)), "longer than 500"))) {
            // A fresh app per case: publishing is rate limited (10 a minute, as for plugins).
            Javalin app = App.createJavalin(testConfig(), mapper, repo, new LocalStorageService(tempDir));
            JavalinTest.test(app, (server, client) -> {
                try (var res = post(client, c.json(), t)) {
                    String body = res.body().string();
                    assertEquals(400, res.code(), c.json());
                    assertTrue(body.contains(c.says()), c.says() + " ← " + body);
                }
            });
        }
        assertEquals(0, repo.searchRecipes("").size(), "nothing was published");
    }

    @Test
    void meNamesTheTokensOwner() throws Exception {
        InMemoryRegistryRepository repo = new InMemoryRegistryRepository();
        Creator alice = repo.upsertCreator(1001L, "alice", "Alice", "", "");
        String t = token(repo, alice);
        String cookie = SessionService.SESSION_COOKIE + "=" + new SessionService(secret).createSessionToken(alice.id(), alice.username());
        Javalin app = App.createJavalin(testConfig(), mapper, repo, new LocalStorageService(tempDir));

        JavalinTest.test(app, (server, client) -> {
            try (var res = client.request("/api/me", req -> req.header("Authorization", "Bearer " + t))) {
                assertEquals(200, res.code());
                assertEquals("alice", mapper.readTree(res.body().string()).get("username").asText());
            }
            try (var res = client.request("/api/me", req -> req.header("Cookie", cookie))) {
                assertEquals("alice", mapper.readTree(res.body().string()).get("username").asText());
            }
            assertEquals(401, client.get("/api/me").code());
            assertEquals(401, client.request("/api/me", req -> req.header("Authorization", "Bearer mk8_" + "y".repeat(43))).code());
        });
    }

    private static okhttp3.Response postWithManual(io.javalin.testtools.HttpClient client, String json, byte[] readme, String token) {
        var form = new okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
                .addFormDataPart("recipe", "recipe.json", RequestBody.create(json.getBytes(java.nio.charset.StandardCharsets.UTF_8), MediaType.parse("application/json")));
        if (readme != null) form.addFormDataPart("readme", "README.md", RequestBody.create(readme, MediaType.parse("text/markdown")));
        return client.request("/api/recipes", req -> {
            req.post(form.build());
            req.header("Authorization", "Bearer " + token);
        });
    }

    @Test
    void aManualTravelsWithItsVersion() throws Exception {
        InMemoryRegistryRepository repo = new InMemoryRegistryRepository();
        Creator alice = repo.upsertCreator(1001L, "alice", "Alice", "", "");
        seedPlugins(repo, alice.id());
        String t = token(repo, alice);
        Javalin app = App.createJavalin(testConfig(), mapper, repo, new LocalStorageService(tempDir));
        String md = """
                # Mini — user manual

                | Key | Needed? |
                |---|---|
                | `OPENROUTER_API_KEY` | **yes** |

                ```bash
                jbang mk8 new mini my-mini
                ```

                <script>alert(1)</script> [x](javascript:alert(1))
                """;

        JavalinTest.test(app, (server, client) -> {
            // Refused: no recipe part, an empty manual, a manual that is not UTF-8, one too long
            try (var res = client.request("/api/recipes", req -> {
                req.post(new okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
                        .addFormDataPart("readme", "README.md", RequestBody.create("# x".getBytes(), MediaType.parse("text/markdown"))).build());
                req.header("Authorization", "Bearer " + t);
            })) { assertEquals(400, res.code()); }
            String v1 = recipe("mini", "1.0.0", GOOD_PLUGINS, ",\"frontDoor\":\"helper\"");
            try (var res = postWithManual(client, v1, "  \n".getBytes(), t)) { assertEquals(400, res.code()); }
            try (var res = postWithManual(client, v1, new byte[]{(byte) 0xC3, (byte) 0x28}, t)) {
                assertEquals(400, res.code());
                assertTrue(res.body().string().contains("UTF-8"));
            }
            try (var res = postWithManual(client, v1, "a".repeat(129 * 1024).getBytes(), t)) { assertEquals(400, res.code()); }
            assertEquals(404, client.get("/api/recipes/mini").code(), "nothing was published by a refusal");

            // 1.0.0 without a manual (the JSON body, as before); 1.0.1 with one (multipart)
            try (var res = post(client, v1, t)) { assertEquals(201, res.code()); }
            String v2 = recipe("mini", "1.0.1", GOOD_PLUGINS, ",\"frontDoor\":\"helper\"");
            try (var res = postWithManual(client, v2, md.getBytes(java.nio.charset.StandardCharsets.UTF_8), t)) { assertEquals(201, res.code()); }

            // The recipe the generator fetches is unchanged: no manual field in it
            try (var res = client.get("/api/recipes/mini/versions/1.0.1")) {
                assertEquals(mapper.readTree(v2), mapper.readTree(res.body().string()));
            }
            // The manual, as published, per version
            try (var res = client.get("/api/recipes/mini/versions/1.0.1/readme")) {
                assertEquals(200, res.code());
                assertTrue(res.header("Content-Type").startsWith("text/markdown"));
                assertEquals(md, res.body().string());
            }
            assertEquals(404, client.get("/api/recipes/mini/versions/1.0.0/readme").code(), "1.0.0 has none");
            assertEquals(404, client.get("/api/recipes/mini/versions/9.9.9/readme").code());
            try (var res = client.get("/api/recipes/mini")) {
                JsonNode j = mapper.readTree(res.body().string());
                assertTrue(j.get("version").get("readmeUrl").asText().endsWith("/api/recipes/mini/versions/1.0.1/readme"));
                assertEquals(1, j.get("downloads").asInt(), "the recipe fetched once above; reading the manual is not a download");
            }
            try (var res = client.get("/api/recipes/mini?version=1.0.0")) {
                assertFalse(mapper.readTree(res.body().string()).get("version").has("readmeUrl"));
            }
            try (var res = client.get("/api/recipes")) {
                assertTrue(mapper.readTree(res.body().string()).get("items").get(0).get("manual").asBoolean());
            }

            // The pages: the card's Manual button; the manual rendered (tables), safe, with its reading window
            try (var res = client.get("/recipes")) {
                assertTrue(res.body().string().contains("href=\"/recipes/mini#manual\""));
            }
            try (var res = client.get("/recipes/mini")) {
                String html = res.body().string();
                assertTrue(html.contains("id=\"manual\"") && html.contains("data-manual-open") && html.contains("<dialog class=\"manual-dialog\""));
                assertTrue(html.contains("<table>") && html.contains("<code>OPENROUTER_API_KEY</code>"), "GitHub-style tables render");
                assertTrue(html.contains("jbang mk8 new mini my-mini"));
                assertFalse(html.contains("<script>alert(1)</script>"), "raw HTML is escaped");
                assertFalse(html.contains("href=\"javascript:"), "unsafe links are dropped");
                assertTrue(html.contains("/api/recipes/mini/versions/1.0.1/readme"));
            }
            try (var res = client.get("/recipes/mini?version=1.0.0")) {
                String html = res.body().string();
                assertFalse(html.contains("id=\"manual\"") || html.contains("data-manual-open"), "a version without a manual shows none");
            }
        });
    }
}
