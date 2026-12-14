package tools.mk8.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.mk8.App;
import tools.mk8.db.InMemoryRegistryRepository;
import tools.mk8.model.Models.Creator;
import tools.mk8.storage.LocalStorageService;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A published id@version is always the same bytes: deleting it never frees the number, nor the
 * name for another creator.
 */
class RegistrySecurityTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = App.createObjectMapper();

    private static byte[] tool(String id, String version, String source) throws Exception {
        return BundleValidatorTest.zipOf(Map.of("plugin.json", BundleValidatorTest.validToolManifest(id, version, false),
                "WeatherTool.java", source, "README.md", "# " + id));
    }

    @Test
    void aDeletedVersionOrNameIsNeverReused() throws Exception {
        InMemoryRegistryRepository repo = new InMemoryRegistryRepository();
        Creator alice = repo.upsertCreator(1001L, "alice", "Alice", "", "https://github.com/alice");
        Creator bob = repo.upsertCreator(1002L, "bob", "Bob", "", "https://github.com/bob");
        PluginService plugins = new PluginService(repo, new LocalStorageService(tempDir), new BundleValidator(mapper));
        String src = "public class WeatherTool {}";

        plugins.publish(alice.id(), tool("weather-tool", "1.0.0", src), null, null);
        plugins.publish(alice.id(), tool("weather-tool", "1.1.0", src), null, null);
        repo.deletePluginVersionAdmin("weather-tool", "1.1.0");
        var again = assertThrows(PluginService.ConflictException.class,
                () -> plugins.publish(alice.id(), tool("weather-tool", "1.1.0", src + " "), null, null));
        assertTrue(again.getMessage().contains("never reused"), again.getMessage());
        assertDoesNotThrow(() -> plugins.publish(alice.id(), tool("weather-tool", "1.2.0", src), null, null));

        repo.deletePluginAdmin("weather-tool");                       // the whole plugin goes
        assertThrows(PluginService.ForbiddenException.class,
                () -> plugins.publish(bob.id(), tool("weather-tool", "2.0.0", src), null, null), "the name stays alice's");
        assertThrows(PluginService.ConflictException.class,
                () -> plugins.publish(alice.id(), tool("weather-tool", "1.0.0", src), null, null), "its versions stay taken");
        assertDoesNotThrow(() -> plugins.publish(alice.id(), tool("weather-tool", "2.0.0", src), null, null));

        RecipeService recipes = new RecipeService(repo, mapper);
        String recipe = "{\"recipe\":\"demo\",\"version\":\"1.0.0\",\"description\":\"A test application\",\"platform\":\">=1.0.0\","
                + "\"plugins\":[\"weather-tool@2.0.0\"]}";
        recipes.publish(alice.id(), recipe.getBytes());
        repo.deleteRecipeVersionAdmin("demo", "1.0.0");
        assertThrows(PluginService.ConflictException.class, () -> recipes.publish(alice.id(), recipe.getBytes()));
        assertThrows(PluginService.ForbiddenException.class,
                () -> recipes.publish(bob.id(), recipe.replace("1.0.0\",\"desc", "2.0.0\",\"desc").getBytes()));
    }
}
