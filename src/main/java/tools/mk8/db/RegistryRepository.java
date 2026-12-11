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
}
