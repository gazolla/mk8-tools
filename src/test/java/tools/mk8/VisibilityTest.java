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
import tools.mk8.db.RegistryRepository;
import tools.mk8.model.Models.Creator;
import tools.mk8.model.Models.EnterpriseOrg;
import tools.mk8.service.ApiTokens;
import tools.mk8.storage.LocalStorageService;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** Who sees a plugin or recipe that is not public: the same answer on every page and every API route. */
class VisibilityTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = App.createObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private RegistryRepository repo;
    private Javalin app;
    private String base;
    private Creator author;
    private String acme, other;       // mk8e_ tokens of two customers

    /** The store under test; the Postgres run overrides it. */
    RegistryRepository newRepository() { return new InMemoryRegistryRepository(); }

    private AppConfig testConfig() {
        return new AppConfig(0, "http://localhost", "", "test-session-secret-0123456789abcdef",
                "", "", "", "", "", "", "us-east-1", tempDir.toString(), "", "test-admin-secret-token-123456", "", "");
    }

    @BeforeEach
    void setUp() throws Exception {
        repo = newRepository();
        app = App.createJavalin(testConfig(), mapper, repo, new LocalStorageService(tempDir));
        app.start(0);
        base = "http://localhost:" + app.port();

        author = repo.upsertCreator(1L, "mk8team", "MK8 Team", "", "");
        EnterpriseOrg a = repo.createEnterpriseOrg("acme", "Acme", "enterprise", null);
        EnterpriseOrg o = repo.createEnterpriseOrg("other", "Other", "enterprise", null);
        acme = customerToken(a);
        other = customerToken(o);

        plugin("open-tool");
        plugin("customers-tool");
        plugin("acme-tool");
        recipe("open-app");
        recipe("customers-app");
        recipe("acme-app");
        repo.setPluginVisibility("customers-tool", "ENTERPRISE", null);
        repo.setPluginVisibility("acme-tool", "PRIVATE_ORG", a.id());
        repo.setRecipeVisibility("customers-app", "ENTERPRISE", null);
        repo.setRecipeVisibility("acme-app", "PRIVATE_ORG", a.id());
        for (String id : List.of("open-tool", "customers-tool", "acme-tool")) repo.recordDownload(id, "1.0.0", "BR", null, "Kiwi");
    }

    @AfterEach
    void tearDown() {
        if (app != null) app.stop();
    }

    @Test
    void pagesShowOnlyWhatIsPublic() throws Exception {
        for (String path : List.of("/", "/plugins", "/plugins?q=tool", "/plugins?sort=popular", "/recipes", "/recipes?q=app")) {
            HttpResponse<String> r = get(path, null);
            assertEquals(200, r.statusCode(), path);
            for (String hidden : List.of("customers-tool", "acme-tool", "customers-app", "acme-app"))
                assertFalse(r.body().contains(hidden), path + " shows " + hidden);
        }
        assertTrue(get("/plugins", null).body().contains("open-tool"));
        assertTrue(get("/recipes", null).body().contains("open-app"));
    }

    @Test
    void aHiddenPageIsNotFoundLikeOneThatDoesNotExist() throws Exception {
        for (String path : List.of("/plugins/customers-tool", "/plugins/acme-tool", "/plugins/acme-tool?version=1.0.0",
                "/recipes/customers-app", "/recipes/acme-app", "/recipes/acme-app?version=1.0.0")) {
            HttpResponse<String> r = get(path, null);
            assertEquals(404, r.statusCode(), path);
            assertFalse(r.body().contains("secret description"), path);
        }
        assertEquals(200, get("/plugins/open-tool", null).statusCode());
        assertEquals(200, get("/recipes/open-app", null).statusCode());
    }

    @Test
    void theApiAnswersEachCallerByItsOrganization() throws Exception {
        assertEquals(List.of("open-tool"), names("/api/plugins", null, "id"));
        assertEquals(List.of("customers-tool", "open-tool"), names("/api/plugins", other, "id"));
        assertEquals(List.of("acme-tool", "customers-tool", "open-tool"), names("/api/plugins", acme, "id"));
        assertEquals(List.of("open-app"), names("/api/recipes", null, "name"));
        assertEquals(List.of("customers-app", "open-app"), names("/api/recipes", other, "name"));
        assertEquals(List.of("acme-app", "customers-app", "open-app"), names("/api/recipes", acme, "name"));

        for (String path : List.of("/api/plugins/acme-tool", "/api/plugins/acme-tool/stats", "/api/plugins/acme-tool/download",
                "/api/recipes/acme-app", "/api/recipes/acme-app/versions/1.0.0")) {
            assertEquals(404, get(path, null).statusCode(), path);
            assertEquals(404, get(path, other).statusCode(), path);
        }
        assertEquals(200, get("/api/plugins/acme-tool/stats", acme).statusCode());
        assertEquals(200, get("/api/recipes/acme-app", acme).statusCode());
    }

    @Test
    void totalsAndPagesCountOnlyWhatTheCallerSees() throws Exception {
        JsonNode visitor = json(get("/api/stats", null)), customer = json(get("/api/stats", acme));
        assertEquals(1, visitor.path("totalPlugins").asInt());
        assertEquals(1, visitor.path("totalDownloads").asInt());
        assertEquals(1, visitor.path("byCountry").path("BR").asInt());
        assertEquals(1, visitor.path("byClient").path("Kiwi").asInt());
        assertEquals(3, customer.path("totalPlugins").asInt());
        assertEquals(3, customer.path("byCountry").path("BR").asInt());

        // The hidden ones are newer: they must not take the places of the first page.
        JsonNode first = json(get("/api/plugins?limit=1&page=1", null));
        assertEquals(1, first.path("total").asInt());
        assertEquals("open-tool", first.path("items").path(0).path("id").asText());
    }

    @Test
    void anItemCanBePublishedAlreadyHidden() throws Exception {
        String publisher = publisherToken(author);
        assertEquals(201, publishRecipe("held-app", "1.0.0", "PRIVATE_ORG", publisher));
        assertEquals(201, publishPlugin("held-tool", "1.0.0", "private_org", publisher));
        for (String token : new String[]{null, acme, other}) {                 // its author is in no organization: nobody sees it yet
            assertEquals(404, get("/api/recipes/held-app", token).statusCode());
            assertEquals(404, get("/api/plugins/held-tool", token).statusCode());
        }
        assertEquals(201, publishRecipe("held-app", "1.0.1", null, publisher)); // a new version keeps it hidden
        assertEquals(201, publishPlugin("held-tool", "1.0.1", null, publisher));
        assertEquals(404, get("/recipes/held-app", null).statusCode());
        assertEquals(404, get("/plugins/held-tool", null).statusCode());

        repo.setRecipeVisibility("held-app", "ENTERPRISE", null);               // the administrator releases it
        assertEquals(200, get("/api/recipes/held-app", other).statusCode());
        assertEquals(404, get("/api/recipes/held-app", null).statusCode());
    }

    @Test
    void aMemberPublishesForItsOwnOrganization() throws Exception {
        Creator dev = repo.upsertCreator(2L, "acme-dev", "Acme Dev", "", "");
        repo.addEnterpriseMember(repo.findActiveEnterpriseOrgByToken(ApiTokens.hash(acme)).orElseThrow().id(), "acme-dev", "", "member");
        assertEquals(201, publishRecipe("team-app", "1.0.0", "PRIVATE_ORG", publisherToken(dev)));
        assertEquals(200, get("/api/recipes/team-app", acme).statusCode());
        assertEquals(404, get("/api/recipes/team-app", other).statusCode());
        assertEquals(404, get("/api/recipes/team-app", null).statusCode());
    }

    @Test
    void publishingRefusesAVisibilityItWouldNotHonour() throws Exception {
        String publisher = publisherToken(author);
        assertEquals(400, publishRecipe("typo-app", "1.0.0", "PRIVATE", publisher));
        assertEquals(403, publishRecipe("push-app", "1.0.0", "ENTERPRISE", publisher));  // only the administrator offers to every customer
        assertEquals(409, publishRecipe("open-app", "1.0.1", "PRIVATE_ORG", publisher)); // already public
        assertEquals(409, publishRecipe("acme-app", "1.0.1", "PUBLIC", publisher));      // publishing never releases
        assertEquals(400, publishPlugin("typo-tool", "1.0.0", "PRIVATE", publisher));
        for (String name : List.of("typo-app", "push-app")) assertTrue(repo.findRecipe(name, null).isEmpty(), name);
        assertFalse(repo.recipeVersionExists("open-app", "1.0.1"));
        assertTrue(repo.findPluginDetail("typo-tool", null).isEmpty());
    }

    /** The same version sent twice at once: one is published, with its own bytes; the other is told it exists. */
    @Test
    void ofTwoUploadsOfOneVersionOnlyOneIsPublished() throws Exception {
        CyclicBarrier bothChecked = new CyclicBarrier(2);
        AtomicInteger arrivals = new AtomicInteger();
        app.stop();
        app = App.createJavalin(testConfig(), mapper, repo, new LocalStorageService(tempDir) {
            @Override public void put(String key, byte[] data) {              // both passed the check; the second writes after the first is recorded
                try {
                    bothChecked.await(10, TimeUnit.SECONDS);
                    if (arrivals.incrementAndGet() == 2) Thread.sleep(500);
                } catch (Exception e) { throw new IllegalStateException(e); }
                super.put(key, data);
            }
        });
        app.start(0);
        base = "http://localhost:" + app.port();

        String publisher = publisherToken(author);
        List<Integer> answers = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> publishPlugin("race-tool", "1.0.0", null, publisher, "public class WeatherTool {}"));
            var two = pool.submit(() -> publishPlugin("race-tool", "1.0.0", null, publisher, "public class WeatherTool { int other; }"));
            answers.add(one.get());
            answers.add(two.get());
        }
        assertEquals(List.of(201, 409), answers.stream().sorted().toList());

        HttpResponse<byte[]> bundle = http.send(HttpRequest.newBuilder(URI.create(base + "/api/plugins/race-tool/download")).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, bundle.statusCode());
        assertEquals(bundle.headers().firstValue("X-Checksum-Sha256").orElseThrow(),
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bundle.body())));
        assertEquals(1, repo.findPluginDetail("race-tool", null).orElseThrow().versions().size());
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private void plugin(String id) throws Exception {
        repo.publishPluginVersion(author.id(), id, "tool", "1.0.0", "secret description", "", List.of(), List.of("tool." + id),
                "a".repeat(64), 10L, id + ".zip", mapper.readTree("{\"id\":\"" + id + "\"}"), List.of("plugin.json"), "");
    }

    private void recipe(String name) throws Exception {
        repo.publishRecipeVersion(author.id(), name, "1.0.0", "secret description", List.of("open-tool@1.0.0"),
                mapper.readTree(recipeJson(name, "1.0.0")), null);
    }

    private static String recipeJson(String name, String version) {
        return "{\"recipe\":\"" + name + "\",\"version\":\"" + version + "\",\"description\":\"An application\",\"plugins\":[\"open-tool@1.0.0\"]}";
    }

    private String customerToken(EnterpriseOrg org) {
        String raw = ApiTokens.newEnterpriseToken();
        repo.createEnterpriseToken(org.id(), "t", ApiTokens.displayPrefix(raw), ApiTokens.hash(raw), null);
        return raw;
    }

    private String publisherToken(Creator c) {
        String raw = ApiTokens.newToken();
        repo.createApiToken(c.id(), "t", ApiTokens.displayPrefix(raw), ApiTokens.hash(raw));
        return raw;
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path));
        if (token != null) b.header("Authorization", "Bearer " + token);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode json(HttpResponse<String> r) throws Exception { return mapper.readTree(r.body()); }

    private List<String> names(String path, String token, String field) throws Exception {
        return json(get(path, token)).path("items").findValuesAsText(field).stream().sorted().toList();
    }

    private int publishRecipe(String name, String version, String visibility, String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + "/api/recipes" + (visibility == null ? "" : "?visibility=" + visibility)))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(recipeJson(name, version))).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    /** The bundle as a multipart upload, with the visibility as a form field. */
    private int publishPlugin(String id, String version, String visibility, String token) throws Exception {
        return publishPlugin(id, version, visibility, token, "public class WeatherTool {}");
    }

    private int publishPlugin(String id, String version, String visibility, String token, String source) throws Exception {
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(zip)) {
            String manifest = tools.mk8.service.BundleValidatorTest.validToolManifest("weather-tool", version, false).replace("weather-tool", id);
            for (String[] f : new String[][]{{"plugin.json", manifest}, {"WeatherTool.java", source}, {"README.md", "# Tool"}}) {
                z.putNextEntry(new ZipEntry(f[0]));
                z.write(f[1].getBytes(StandardCharsets.UTF_8));
            }
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        if (visibility != null)
            body.writeBytes(("--B\r\nContent-Disposition: form-data; name=\"visibility\"\r\n\r\n" + visibility + "\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes("--B\r\nContent-Disposition: form-data; name=\"bundle\"; filename=\"b.zip\"\r\nContent-Type: application/zip\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        body.writeBytes(zip.toByteArray());
        body.writeBytes("\r\n--B--\r\n".getBytes(StandardCharsets.UTF_8));
        return http.send(HttpRequest.newBuilder(URI.create(base + "/api/plugins"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "multipart/form-data; boundary=B")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }
}
