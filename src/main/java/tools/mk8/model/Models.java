package tools.mk8.model;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Domain records for mk8-tools registry.
 */
public final class Models {

    private Models() {}

    public record Creator(
            long id,
            long githubId,
            String username,
            String displayName,
            String avatarUrl,
            String profileUrl,
            Instant createdAt,
            Instant updatedAt
    ) {}

    /** A publishing token as listed to its owner (never the token itself). */
    public record ApiToken(
            long id,
            String name,
            String prefix,
            Instant createdAt,
            Instant lastUsedAt
    ) {}

    public record AuthorSummary(
            String username,
            String avatarUrl,
            String profileUrl
    ) {}

    public record PluginSummary(
            String id,
            String type,
            String latestVersion,
            String description,
            AuthorSummary author,
            List<String> tags,
            List<String> capabilities,
            boolean verified,
            long downloads,
            Instant updatedAt
    ) {}

    public record PluginVersionInfo(
            String version,
            String sha256,
            long sizeBytes,
            String storageKey,
            JsonNode manifest,
            List<String> files,
            String changelog,
            Instant createdAt
    ) {}

    public record PluginDetail(
            String id,
            String type,
            String latestVersion,
            String description,
            String repositoryUrl,
            boolean verified,
            long downloads,
            AuthorSummary author,
            PluginVersionInfo version,
            List<PluginVersionInfo> versions,
            String readmeContent
    ) {}

    /** A recipe as listed: its newest version's plugins ("id@version"). */
    public record RecipeSummary(
            String name,
            String latestVersion,
            String description,
            AuthorSummary author,
            List<String> plugins,
            long downloads,
            Instant updatedAt,
            boolean manual
    ) {}

    /** One published version of a recipe: the recipe JSON, whole, and its manual (README.md; null when none). */
    public record RecipeVersionInfo(
            String version,
            JsonNode recipe,
            Instant createdAt,
            String readme
    ) {}

    public record RecipeDetail(
            String name,
            String latestVersion,
            String description,
            AuthorSummary author,
            long downloads,
            RecipeVersionInfo version,
            List<RecipeVersionInfo> versions
    ) {}

    public record PluginPage(
            List<PluginSummary> items,
            long total,
            int page,
            int limit
    ) {}

    public record DownloadStats(
            long totalPlugins,
            long totalDownloads,
            Map<String, Long> byCountry,
            Map<String, Long> byClient
    ) {}

    public record InstallerStats(
            long total,
            Map<String, Long> byKind,
            Map<String, Long> byCountry,
            Map<String, Long> byClient
    ) {}

    public record AdminCreatorView(
            long id,
            long githubId,
            String username,
            String displayName,
            String avatarUrl,
            String profileUrl,
            long pluginCount,
            long recipeCount,
            long activeTokenCount,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record AdminTokenView(
            long id,
            long creatorId,
            String creatorUsername,
            String name,
            String prefix,
            Instant createdAt,
            Instant lastUsedAt,
            Instant revokedAt
    ) {}

    public record DailyCount(
            String date,
            long pluginDownloads,
            long installerDownloads
    ) {}

    public record RecentEvent(
            String kind,
            String target,
            String detail,
            String country,
            String clientType,
            Instant createdAt
    ) {}

    public record AdminDashboardStats(
            long totalCreators,
            long totalPlugins,
            long totalPluginVersions,
            long totalPluginDownloads,
            long verifiedPlugins,
            long totalRecipes,
            long totalRecipeVersions,
            long totalRecipeDownloads,
            long activeTokens,
            long revokedTokens,
            long totalInstallerDownloads,
            Map<String, Long> pluginsByType,
            Map<String, Long> installerByKind,
            Map<String, Long> downloadsByCountry,
            Map<String, Long> downloadsByClient,
            List<PluginSummary> topPlugins,
            List<RecipeSummary> topRecipes,
            List<DailyCount> dailyActivity,
            List<RecentEvent> recentEvents
    ) {}

    public record PluginFilter(
            String query,
            String type,
            String tag,
            String author,
            String sort,
            int page,
            int limit
    ) {
        public static PluginFilter normalized(String query, String type, String tag, String author, String sort, Integer page, Integer limit) {
            int p = page == null || page < 1 ? 1 : page;
            int l = limit == null || limit < 1 ? 20 : Math.min(limit, 100);
            String s = "popular".equalsIgnoreCase(sort) ? "popular" : "recent";
            return new PluginFilter(
                    blankToNull(query),
                    blankToNull(type),
                    blankToNull(tag),
                    blankToNull(author),
                    s,
                    p,
                    l
            );
        }

        private static String blankToNull(String val) {
            return val == null || val.isBlank() ? null : val.trim();
        }
    }

    /** Enterprise customer or partner organization for Private Registry access. */
    public record EnterpriseOrg(
            long id,
            String slug,
            String name,
            String tier,
            String status,
            Instant expiresAt,
            Instant createdAt
    ) {
        public boolean isActive() {
            return "active".equalsIgnoreCase(status)
                    && (expiresAt == null || expiresAt.isAfter(Instant.now()));
        }
    }

    /** Organization-scoped Bearer token ({@code mk8e_...}) metadata (never the raw secret). */
    public record EnterpriseToken(
            long id,
            long orgId,
            String name,
            String prefix,
            Instant expiresAt,
            Instant createdAt,
            Instant lastUsedAt,
            Instant revokedAt
    ) {}

    /** Human member authorized to access an organization's Enterprise Portal. */
    public record EnterpriseMember(
            long id,
            long orgId,
            String githubUsername,
            String email,
            String role,
            Instant createdAt
    ) {}
}
