package tools.mk8.db;

import com.fasterxml.jackson.databind.JsonNode;
import tools.mk8.model.Models.*;

import java.util.List;
import java.util.Optional;

/**
 * Persistence contract for creators, plugins, and plugin versions.
 */
public interface RegistryRepository {

    boolean isHealthy();

    Creator upsertCreator(long githubId, String username, String displayName, String avatarUrl, String profileUrl);

    Optional<Creator> findCreatorById(long id);

    PluginPage searchPlugins(PluginFilter filter);

    Optional<PluginDetail> findPluginDetail(String id, String requestedVersion);

    Optional<Long> findPluginAuthorId(String id);

    boolean versionExists(String pluginId, String version);

    /** A deleted version ("plugin"/"recipe", name, version) never comes back: its number stays taken. */
    boolean isRetiredVersion(String kind, String name, String version);

    /** Who held a deleted plugin or recipe name; empty when it was never deleted. */
    Optional<Long> retiredOwner(String kind, String name);

    void publishPluginVersion(
            long authorId,
            String id,
            String type,
            String version,
            String description,
            String repositoryUrl,
            List<String> tags,
            List<String> capabilities,
            String sha256,
            long sizeBytes,
            String storageKey,
            JsonNode manifest,
            List<String> files,
            String changelog
    );

    void incrementDownloads(String pluginId);

    default void recordDownload(String pluginId, String version, String country, String region, String clientType) {
        incrementDownloads(pluginId);
    }

    DownloadStats getStats(String pluginId);

    default void recordInstallerDownload(String kind, String country, String region, String clientType) {}

    default InstallerStats getInstallerStats() {
        return new InstallerStats(0, java.util.Map.of(), java.util.Map.of(), java.util.Map.of());
    }

    // ── Recipes (what an MK8 application is made of) ────────────────────────

    /** Recipes whose name or description contains the query (all when blank), newest first. */
    List<RecipeSummary> searchRecipes(String query);

    /** A recipe at a version (its latest when {@code requestedVersion} is null). */
    Optional<RecipeDetail> findRecipe(String name, String requestedVersion);

    Optional<Long> findRecipeAuthorId(String name);

    boolean recipeVersionExists(String name, String version);

    void publishRecipeVersion(long authorId, String name, String version, String description, List<String> plugins, JsonNode recipe, String readme);

    void incrementRecipeDownloads(String name);

    // ── Publishing tokens (only their SHA-256 is stored) ─────────────────────

    ApiToken createApiToken(long creatorId, String name, String prefix, String tokenHash);

    /** The creator's tokens that are not revoked, newest first. */
    List<ApiToken> listApiTokens(long creatorId);

    /** Revokes one of the creator's tokens; false when it is not theirs or already revoked. */
    boolean revokeApiToken(long creatorId, long tokenId);

    /** The creator owning a live token with this hash (its last use is recorded). */
    Optional<Creator> findCreatorByApiToken(String tokenHash);

    // ── Admin Dashboard & CRUD ──────────────────────────────────────────────

    AdminDashboardStats getAdminDashboardStats();

    List<AdminCreatorView> listAllCreators();

    Creator createCreatorAdmin(long githubId, String username, String displayName, String avatarUrl, String profileUrl);

    Optional<Creator> updateCreatorAdmin(long id, String username, String displayName, String avatarUrl, String profileUrl);

    boolean deleteCreatorAdmin(long id);

    boolean updatePluginAdmin(String id, long authorId, String type, String description, String repositoryUrl, boolean verified, List<String> tags, List<String> capabilities);

    List<String> deletePluginAdmin(String id);

    Optional<String> deletePluginVersionAdmin(String pluginId, String version);

    boolean updateRecipeAdmin(String name, long authorId, String description, List<String> plugins, JsonNode latestRecipeJson);

    boolean deleteRecipeAdmin(String name);

    boolean deleteRecipeVersionAdmin(String name, String version);

    List<AdminTokenView> listAllApiTokens();

    boolean updateApiTokenAdmin(long tokenId, String name, boolean revoked);

    boolean deleteApiTokenAdmin(long tokenId);
}
