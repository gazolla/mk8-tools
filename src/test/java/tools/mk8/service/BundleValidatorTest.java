package tools.mk8.service;

import org.junit.jupiter.api.Test;
import tools.mk8.App;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

public class BundleValidatorTest {

    private final BundleValidator validator = new BundleValidator(App.createObjectMapper());

    @Test
    void validatesValidToolBundleAtRoot() throws IOException {
        byte[] zip = zipOf(Map.of(
                "plugin.json", validToolManifest("weather-tool", "1.0.0", false),
                "WeatherTool.java", "public class WeatherTool {}",
                "README.md", "# Weather Tool"
        ));

        BundleValidator.ValidatedBundle result = validator.validate(zip);
        assertEquals("weather-tool", result.id());
        assertEquals("tool", result.type());
        assertEquals("1.0.0", result.version());
        assertEquals(64, result.sha256().length());
        assertTrue(result.capabilities().contains("tool.weather.get"));
        assertTrue(result.tags().contains("weather"));
    }

    @Test
    void normalizesSingleTopLevelDirectory() throws IOException {
        byte[] zip = zipOf(Map.of(
                "weather-tool/plugin.json", validToolManifest("weather-tool", "1.1.0", false),
                "weather-tool/WeatherTool.java", "public class WeatherTool {}",
                "weather-tool/README.md", "# Weather Tool"
        ));

        BundleValidator.ValidatedBundle result = validator.validate(zip);
        assertEquals("weather-tool", result.id());
        assertTrue(result.files().contains("plugin.json"));
        assertTrue(result.files().contains("WeatherTool.java"));
    }

    @Test
    void validatesAgentBundleWithoutTriggerEvent() throws IOException {
        String manifest = """
                {
                  "id": "reviewer-agent",
                  "type": "agent",
                  "version": "1.0.0",
                  "description": "Code reviewer agent",
                  "launch": { "command": ["jbang", "Agent.java", "."] },
                  "capabilities": [
                    {
                      "name": "agent.review",
                      "description": "Reviews code",
                      "inputSchema": { "type": "object" },
                      "outputSchema": { "type": "object" }
                    }
                  ]
                }
                """;
        byte[] zip = zipOf(Map.of(
                "plugin.json", manifest,
                "persona.md", "# Reviewer",
                "README.md", "# Reviewer Agent"
        ));

        BundleValidator.ValidatedBundle result = validator.validate(zip);
        assertEquals("agent", result.type());
    }

    @Test
    void validatesAndRejectsInvalidRequires() throws IOException {
        String validManifest = """
                {
                  "id": "planner",
                  "type": "agent",
                  "version": "1.0.0",
                  "description": "Planner agent",
                  "launch": { "command": ["jbang", "Agent.java", "."] },
                  "requires": {
                    "plugins": ["workflow-engine"],
                    "capabilities": ["system.workflow.submit"]
                  },
                  "capabilities": [
                    {
                      "name": "agent.plan",
                      "description": "Creates DAG",
                      "inputSchema": { "type": "object" },
                      "outputSchema": { "type": "object" }
                    }
                  ]
                }
                """;
        byte[] validZip = zipOf(Map.of(
                "plugin.json", validManifest,
                "persona.md", "# Planner",
                "README.md", "# Planner Agent"
        ));
        assertEquals("planner", validator.validate(validZip).id());

        String invalidManifest = validManifest.replace("\"workflow-engine\"", "\"INVALID_ID!\"");
        byte[] invalidZip = zipOf(Map.of(
                "plugin.json", invalidManifest,
                "persona.md", "# Planner",
                "README.md", "# Planner Agent"
        ));
        assertThrows(BundleValidator.ValidationException.class, () -> validator.validate(invalidZip));

        String withPlatform = validManifest.replace("\"requires\": {", "\"requires\": {\n    \"platform\": \">=1.0.0\",");
        assertEquals("planner", validator.validate(zipOf(Map.of(
                "plugin.json", withPlatform, "persona.md", "# Planner", "README.md", "# Planner Agent"))).id());
        String badPlatform = withPlatform.replace("\">=1.0.0\"", "\"latest\"");
        assertThrows(BundleValidator.ValidationException.class, () -> validator.validate(zipOf(Map.of(
                "plugin.json", badPlatform, "persona.md", "# Planner", "README.md", "# Planner Agent"))));
    }

    @Test
    void rejectsMissingOrEmptyReadme() throws IOException {
        byte[] missing = zipOf(Map.of(
                "plugin.json", validToolManifest("weather-tool", "1.0.0", false),
                "WeatherTool.java", "class WeatherTool {}"
        ));
        BundleValidator.ValidationException exMissing = assertThrows(
                BundleValidator.ValidationException.class,
                () -> validator.validate(missing)
        );
        assertTrue(exMissing.getMessage().contains("README.md"));

        byte[] empty = zipOf(Map.of(
                "plugin.json", validToolManifest("weather-tool", "1.0.0", false),
                "WeatherTool.java", "class WeatherTool {}",
                "README.md", "   \n"
        ));
        assertThrows(BundleValidator.ValidationException.class, () -> validator.validate(empty));
    }

    @Test
    void rejectsZipSlipPathTraversal() throws IOException {
        byte[] zip = zipOf(Map.of(
                "../evil.txt", "boom",
                "plugin.json", validToolManifest("weather-tool", "1.0.0", false),
                "WeatherTool.java", "class WeatherTool {}"
        ));
        assertThrows(BundleValidator.ValidationException.class, () -> validator.validate(zip));
    }

    @Test
    void rejectsHiddenAndForbiddenFiles() throws IOException {
        byte[] zipHidden = zipOf(Map.of(
                ".env", "SECRET=123",
                "plugin.json", validToolManifest("weather-tool", "1.0.0", false),
                "WeatherTool.java", "class WeatherTool {}"
        ));
        assertThrows(BundleValidator.ValidationException.class, () -> validator.validate(zipHidden));

        byte[] zipClass = zipOf(Map.of(
                "WeatherTool.class", "compiled",
                "plugin.json", validToolManifest("weather-tool", "1.0.0", false),
                "WeatherTool.java", "class WeatherTool {}"
        ));
        assertThrows(BundleValidator.ValidationException.class, () -> validator.validate(zipClass));
    }

    @Test
    void rejectsIdempotentWithSecretsWithoutCacheScope() throws IOException {
        byte[] zip = zipOf(Map.of(
                "plugin.json", validToolManifest("weather-tool", "1.0.0", true),
                "WeatherTool.java", "class WeatherTool {}",
                "README.md", "# Weather Tool"
        ));
        BundleValidator.ValidationException ex = assertThrows(
                BundleValidator.ValidationException.class,
                () -> validator.validate(zip)
        );
        assertTrue(ex.getMessage().contains("cacheScope"));
    }

    @Test
    void rejectsLiteralSecretsInSource() throws IOException {
        byte[] zip = zipOf(Map.of(
                "plugin.json", validToolManifest("weather-tool", "1.0.0", false),
                "WeatherTool.java", "String tok = \"ghp_1234567890abcdefghijklmnopqrstuvwxyz\";"
        ));
        assertThrows(BundleValidator.ValidationException.class, () -> validator.validate(zip));
    }

    @Test
    void acceptsSystemPluginWithoutCapabilitiesButNotATool() throws IOException {
        String observer = """
                {"id":"dashboard","type":"system","version":"1.0.0","description":"Watches the system.",
                 "launch":{"name":"Dashboard","command":["jbang","DashboardPlugin.java"]},"observe":true}""";
        byte[] zip = zipOf(Map.of(
                "plugin.json", observer,
                "DashboardPlugin.java", "public class DashboardPlugin {}",
                "README.md", "# Dashboard"
        ));
        BundleValidator.ValidatedBundle result = validator.validate(zip);
        assertEquals("system", result.type());
        assertTrue(result.capabilities().isEmpty());

        byte[] emptyArray = zipOf(Map.of(
                "plugin.json", observer.replace("\"observe\":true", "\"observe\":true,\"capabilities\":[]"),
                "DashboardPlugin.java", "public class DashboardPlugin {}",
                "README.md", "# Dashboard"
        ));
        assertTrue(validator.validate(emptyArray).capabilities().isEmpty());

        byte[] tool = zipOf(Map.of(
                "plugin.json", observer.replace("\"system\"", "\"tool\""),
                "DashboardPlugin.java", "public class DashboardPlugin {}",
                "README.md", "# Dashboard"
        ));
        var e = assertThrows(BundleValidator.ValidationException.class, () -> validator.validate(tool));
        assertTrue(e.getMessage().contains("only a system plugin may offer none"), e.getMessage());
    }

    public static String validToolManifest(String id, String version, boolean idempotentWithSecretsMissingScope) {
        String secretsBlock = idempotentWithSecretsMissingScope
                ? "\"secrets\": [\"API_KEY\"],"
                : "";
        String idempotentBlock = idempotentWithSecretsMissingScope
                ? "\"idempotent\": true,"
                : "";
        return """
                {
                  "id": "%s",
                  "type": "tool",
                  "version": "%s",
                  "description": "Weather forecast tool",
                  %s
                  "launch": { "command": ["jbang", "WeatherTool.java"] },
                  "capabilities": [
                    {
                      "name": "tool.weather.get",
                      "description": "Get forecast",
                      "triggerEvent": "tool.weather.get",
                      %s
                      "inputSchema": { "type": "object" },
                      "outputSchema": { "type": "object" },
                      "tags": ["weather"]
                    }
                  ]
                }
                """.formatted(id, version, secretsBlock, idempotentBlock);
    }

    public static byte[] zipOf(Map<String, String> entries) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }
}
