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

    /** One page of what this viewer sees; the total counts only that. */
    PluginPage searchPlugins(PluginFilter filter, Viewer viewer);

    /** The whole catalog, hidden items included: for the administration only. */
    default PluginPage searchPlugins(PluginFilter filter) { return searchPlugins(filter, Viewer.ADMIN); }

    Optional<PluginDetail> findPluginDetail(String id, String requestedVersion);

    Optional<Long> findPluginAuthorId(String id);

    boolean versionExists(String pluginId, String version);

    /** A deleted version ("plugin"/"recipe", name, version) never comes back: its number stays taken. */
    boolean isRetiredVersion(String kind, String name, String version);

    /** Who held a deleted plugin or recipe name; empty when it was never deleted. */
    Optional<Long> retiredOwner(String kind, String name);

    /** A version; {@code visibility} and {@code orgId} count for the first one only: a later version keeps what the plugin has. */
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
            String changelog,
            String visibility,
            Long orgId
    );

    default void publishPluginVersion(long authorId, String id, String type, String version, String description, String repositoryUrl,
                                      List<String> tags, List<String> capabilities, String sha256, long sizeBytes, String storageKey,
                                      JsonNode manifest, List<String> files, String changelog) {
        publishPluginVersion(authorId, id, type, version, description, repositoryUrl, tags, capabilities, sha256, sizeBytes,
                storageKey, manifest, files, changelog, "PUBLIC", null);
    }

    void incrementDownloads(String pluginId);

    default void recordDownload(String pluginId, String version, String country, String region, String clientType) {
        incrementDownloads(pluginId);
    }

    /** Downloads of one plugin or, when null, of all that this viewer sees. */
    DownloadStats getStats(String pluginId, Viewer viewer);

    default void recordInstallerDownload(String kind, String country, String region, String clientType) {}

    default InstallerStats getInstallerStats() {
        return new InstallerStats(0, java.util.Map.of(), java.util.Map.of(), java.util.Map.of());
    }

    // ── Recipes (what an MK8 application is made of) ────────────────────────

    /** Recipes whose name or description contains the query (all when blank), newest first. */
    List<RecipeSummary> searchRecipes(String query, Viewer viewer);

    /** Every recipe, hidden ones included: for the administration only. */
    default List<RecipeSummary> searchRecipes(String query) { return searchRecipes(query, Viewer.ADMIN); }

    /** A recipe at a version (its latest when {@code requestedVersion} is null). */
    Optional<RecipeDetail> findRecipe(String name, String requestedVersion);

    Optional<Long> findRecipeAuthorId(String name);

    boolean recipeVersionExists(String name, String version);

    /** A version; {@code visibility} and {@code orgId} count for the first one only: a later version keeps what the recipe has. */
    void publishRecipeVersion(long authorId, String name, String version, String description, List<String> plugins, JsonNode recipe,
                              String readme, String visibility, Long orgId);

    default void publishRecipeVersion(long authorId, String name, String version, String description, List<String> plugins,
                                      JsonNode recipe, String readme) {
        publishRecipeVersion(authorId, name, version, description, plugins, recipe, readme, "PUBLIC", null);
    }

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

    // ── Enterprise Private Registry (orgs, mk8e_ tokens, visibility) ─────────

    default EnterpriseOrg createEnterpriseOrg(String slug, String name, String tier, java.time.Instant expiresAt) {
        throw new UnsupportedOperationException("Enterprise orgs not supported");
    }

    default List<EnterpriseOrg> listEnterpriseOrgs() { return List.of(); }

    default Optional<EnterpriseOrg> findEnterpriseOrgById(long id) { return Optional.empty(); }

    default boolean updateEnterpriseOrg(long id, String status, String tier, java.time.Instant expiresAt) { return false; }

    default EnterpriseToken createEnterpriseToken(long orgId, String name, String prefix, String tokenHash, java.time.Instant expiresAt) {
        throw new UnsupportedOperationException("Enterprise tokens not supported");
    }

    default List<EnterpriseToken> listEnterpriseTokens(long orgId) { return List.of(); }

    default boolean revokeEnterpriseToken(long tokenId) { return false; }

    /** Active organization owning a live, non-revoked, non-expired {@code mk8e_} token hash. */
    default Optional<EnterpriseOrg> findActiveEnterpriseOrgByToken(String tokenHash) { return Optional.empty(); }

    default boolean setPluginVisibility(String pluginId, String visibility, Long orgId) { return false; }

    default String getPluginVisibility(String pluginId) { return "PUBLIC"; }

    default Long getPluginOrgId(String pluginId) { return null; }

    default boolean setRecipeVisibility(String recipeName, String visibility, Long orgId) { return false; }

    default String getRecipeVisibility(String recipeName) { return "PUBLIC"; }

    default Long getRecipeOrgId(String recipeName) { return null; }

    default boolean canSeePlugin(String pluginId, Viewer viewer) {
        return viewer.sees(getPluginVisibility(pluginId), getPluginOrgId(pluginId));
    }

    default boolean canSeeRecipe(String recipeName, Viewer viewer) {
        return viewer.sees(getRecipeVisibility(recipeName), getRecipeOrgId(recipeName));
    }

    default EnterpriseMember addEnterpriseMember(long orgId, String githubUsername, String email, String role) {
        throw new UnsupportedOperationException("Enterprise members not supported");
    }

    default List<EnterpriseMember> listEnterpriseMembers(long orgId) { return List.of(); }

    default boolean removeEnterpriseMember(long memberId) { return false; }

    default Optional<EnterpriseOrg> findActiveEnterpriseOrgForUsername(String githubUsername) { return Optional.empty(); }
}
