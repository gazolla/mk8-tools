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
import tools.mk8.service.ApiTokens;
import tools.mk8.service.BundleValidatorTest;
import tools.mk8.storage.LocalStorageService;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** derivedFrom: a plugin made from another one names it ("id@version"); the page links the original. */
class DerivedFromTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = App.createObjectMapper();

    private AppConfig testConfig() {
        return new AppConfig(0, "http://localhost:8080", "", "0123456789abcdef0123456789abcdef",
                "cid", "csec", "", "", "", "", "us-east-1", tempDir.toString(), "");
    }

    /** A tool bundle; {@code derivedFrom} as raw JSON (null: none). */
    private static byte[] bundle(String id, String version, String derivedFrom) throws Exception {
        String manifest = BundleValidatorTest.validToolManifest(id, version, false);
        if (derivedFrom != null) manifest = manifest.replace("\"type\": \"tool\",", "\"type\": \"tool\", \"derivedFrom\": " + derivedFrom + ",");
        return BundleValidatorTest.zipOf(Map.of("plugin.json", manifest, "WeatherTool.java", "public class WeatherTool {}", "README.md", "# " + id));
    }

    private static okhttp3.Response post(io.javalin.testtools.HttpClient client, byte[] zip, String token) {
        RequestBody body = new MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("bundle", "b.zip", RequestBody.create(zip, MediaType.parse("application/zip"))).build();
        return client.request("/api/plugins", req -> { req.post(body); req.header("Authorization", "Bearer " + token); });
    }

    private static String token(InMemoryRegistryRepository repo, Creator c) {
        String t = ApiTokens.newToken();
        repo.createApiToken(c.id(), "test", ApiTokens.displayPrefix(t), ApiTokens.hash(t));
        return t;
    }

    @Test
    void aDerivativeNamesAPublishedOriginalAndThePageLinksIt() throws Exception {
        InMemoryRegistryRepository repo = new InMemoryRegistryRepository();
        Creator alice = repo.upsertCreator(1001L, "alice", "Alice", "", "https://github.com/alice");
        Creator bob = repo.upsertCreator(1002L, "bob", "Bob", "", "https://github.com/bob");
        String aliceToken = token(repo, alice), bobToken = token(repo, bob);

        record Bad(byte[] zip, String says) {}
        List<Bad> bad = List.of(
                new Bad(bundle("bob-weather", "1.0.0", "\"weather-tool\""), "must name the original as"),
                new Bad(bundle("bob-weather", "1.0.0", "\"Weather@1.0.0\""), "must name the original as"),
                new Bad(bundle("bob-weather", "1.0.0", "\"weather-tool@latest\""), "must name the original as"),
                new Bad(bundle("bob-weather", "1.0.0", "42"), "must name the original as"),
                new Bad(bundle("bob-weather", "1.0.0", "\"bob-weather@1.0.0\""), "names the plugin itself"),
                new Bad(bundle("bob-weather", "1.0.0", "\"weather-tool@9.9.9\""), "weather-tool@9.9.9 is not published"),
                new Bad(bundle("bob-weather", "1.0.0", "\"ghost@1.0.0\""), "ghost@1.0.0 is not published"));

        Javalin app = App.createJavalin(testConfig(), mapper, repo, new LocalStorageService(tempDir));
        JavalinTest.test(app, (server, client) -> {
            try (var res = post(client, bundle("weather-tool", "1.0.0", null), aliceToken)) { assertEquals(201, res.code()); }
            for (Bad b : bad.subList(0, 5)) {
                try (var res = post(client, b.zip(), bobToken)) {
                    String body = res.body().string();
                    assertEquals(400, res.code(), body);
                    assertTrue(body.contains(b.says()), b.says() + " ← " + body);
                }
            }
        });
        // A fresh app: uploads are rate limited (10 a minute).
        Javalin app2 = App.createJavalin(testConfig(), mapper, repo, new LocalStorageService(tempDir));
        JavalinTest.test(app2, (server, client) -> {
            for (Bad b : bad.subList(5, bad.size())) {
                try (var res = post(client, b.zip(), bobToken)) {
                    String body = res.body().string();
                    assertEquals(400, res.code(), body);
                    assertTrue(body.contains(b.says()), b.says() + " ← " + body);
                }
            }
            assertTrue(repo.findPluginDetail("bob-weather", null).isEmpty(), "nothing was published");

            // Bob's derivative of alice's plugin: a new id, his own
            try (var res = post(client, bundle("bob-weather", "1.0.0", "\"weather-tool@1.0.0\""), bobToken)) { assertEquals(201, res.code()); }
            try (var res = client.get("/api/plugins/bob-weather")) {
                JsonNode j = mapper.readTree(res.body().string());
                assertEquals("weather-tool@1.0.0", j.get("derivedFrom").asText());
                assertEquals("bob", j.get("author").get("username").asText());
            }
            try (var res = client.get("/plugins/bob-weather")) {
                String html = res.body().string();
                assertTrue(html.contains("Derived from") && html.contains("href=\"/plugins/weather-tool?version=1.0.0\""), html);
            }
            try (var res = client.get("/plugins/bob-weather?lang=pt")) { assertTrue(res.body().string().contains("Derivado de")); }

            // A plugin of one's own has no such line, and no derivedFrom in the API
            try (var res = client.get("/plugins/weather-tool")) { assertFalse(res.body().string().contains("Derived from")); }
            try (var res = client.get("/api/plugins/weather-tool")) { assertFalse(mapper.readTree(res.body().string()).has("derivedFrom")); }

            // Still: alice's id cannot be published by bob, derivedFrom or not
            try (var res = post(client, bundle("weather-tool", "1.0.1", null), bobToken)) { assertEquals(403, res.code()); }
        });
    }
}
