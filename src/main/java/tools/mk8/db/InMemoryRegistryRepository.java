package tools.mk8.db;

import com.fasterxml.jackson.databind.JsonNode;
import tools.mk8.model.Models.*;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe in-memory {@link RegistryRepository} for tests and local no-DB development.
 */
public class InMemoryRegistryRepository implements RegistryRepository {

    private static final class StoredPlugin {
        final String id;
        final long authorId;
        String type;
        String latestVersion;
        String description;
        String repositoryUrl;
        boolean verified;
        final AtomicLong downloads = new AtomicLong();
        List<String> tags = List.of();
        List<String> capabilities = List.of();
        final Instant createdAt = Instant.now();
        Instant updatedAt = Instant.now();
        final List<PluginVersionInfo> versions = new ArrayList<>();

        StoredPlugin(String id, long authorId) {
            this.id = id;
            this.authorId = authorId;
        }
    }

    private static final class StoredRecipe {
        final String name;
        final long authorId;
        String latestVersion;
        String description;
        List<String> plugins = List.of();
        final AtomicLong downloads = new AtomicLong();
        Instant updatedAt = Instant.now();
        final List<RecipeVersionInfo> versions = new ArrayList<>();

        StoredRecipe(String name, long authorId) {
            this.name = name;
            this.authorId = authorId;
        }
    }

    private record DownloadEvent(String pluginId, String version, String country, String clientType) {}
    private record InstallerEvent(String kind, String country, String clientType) {}

    private final AtomicLong creatorSeq = new AtomicLong(1);
    private final Map<Long, Creator> creatorsById = new ConcurrentHashMap<>();
    private final Map<Long, Long> creatorIdByGithubId = new ConcurrentHashMap<>();
    private final Map<String, StoredPlugin> plugins = new ConcurrentHashMap<>();
    private final Map<String, StoredRecipe> recipes = new ConcurrentHashMap<>();
    private final List<DownloadEvent> downloadEvents = Collections.synchronizedList(new ArrayList<>());
    private final List<InstallerEvent> installerEvents = Collections.synchronizedList(new ArrayList<>());

    @Override
    public boolean isHealthy() {
        return true;
    }

    @Override
    public synchronized Creator upsertCreator(long githubId, String username, String displayName, String avatarUrl, String profileUrl) {
        Long existingId = creatorIdByGithubId.get(githubId);
        Instant now = Instant.now();
        if (existingId != null) {
            Creator prev = creatorsById.get(existingId);
            Creator updated = new Creator(existingId, githubId, username, displayName, avatarUrl, profileUrl, prev.createdAt(), now);
            creatorsById.put(existingId, updated);
            return updated;
        }
        long id = creatorSeq.getAndIncrement();
        Creator created = new Creator(id, githubId, username, displayName, avatarUrl, profileUrl, now, now);
        creatorsById.put(id, created);
        creatorIdByGithubId.put(githubId, id);
        return created;
    }

    @Override
    public Optional<Creator> findCreatorById(long id) {
        return Optional.ofNullable(creatorsById.get(id));
    }

    @Override
    public synchronized PluginPage searchPlugins(PluginFilter filter) {
        Comparator<StoredPlugin> cmp = "popular".equals(filter.sort())
                ? Comparator.comparingLong((StoredPlugin p) -> p.downloads.get()).reversed().thenComparing(p -> p.updatedAt, Comparator.reverseOrder())
                : Comparator.comparing((StoredPlugin p) -> p.updatedAt).reversed();

        List<PluginSummary> matching = plugins.values().stream()
                .filter(p -> filter.type() == null || filter.type().equals(p.type))
                .filter(p -> filter.tag() == null || p.tags.contains(filter.tag()))
                .filter(p -> {
                    if (filter.author() == null) return true;
                    Creator c = creatorsById.get(p.authorId);
                    return c != null && filter.author().equals(c.username());
                })
                .filter(p -> {
                    if (filter.query() == null) return true;
                    String q = filter.query().toLowerCase(Locale.ROOT);
                    return p.id.toLowerCase(Locale.ROOT).contains(q)
                            || p.description.toLowerCase(Locale.ROOT).contains(q)
                            || p.capabilities.stream().anyMatch(c -> c.toLowerCase(Locale.ROOT).contains(q))
                            || p.tags.stream().anyMatch(t -> t.toLowerCase(Locale.ROOT).contains(q));
                })
                .sorted(cmp)
                .map(p -> {
                    Creator c = creatorsById.get(p.authorId);
                    AuthorSummary author = c != null
                            ? new AuthorSummary(c.username(), c.avatarUrl(), c.profileUrl())
                            : new AuthorSummary("unknown", "", "");
                    return new PluginSummary(
                            p.id, p.type, p.latestVersion, p.description, author,
                            p.tags, p.capabilities, p.verified, p.downloads.get(), p.updatedAt
                    );
                })
                .toList();

        long total = matching.size();
        int from = Math.min((filter.page() - 1) * filter.limit(), matching.size());
        int to = Math.min(from + filter.limit(), matching.size());
        return new PluginPage(matching.subList(from, to), total, filter.page(), filter.limit());
    }

    @Override
    public synchronized Optional<PluginDetail> findPluginDetail(String id, String requestedVersion) {
        StoredPlugin p = plugins.get(id);
        if (p == null || p.versions.isEmpty()) {
            return Optional.empty();
        }
        String target = requestedVersion != null ? requestedVersion : p.latestVersion;
        PluginVersionInfo selected = p.versions.stream()
                .filter(v -> v.version().equals(target))
                .findFirst()
                .orElse(null);
        if (selected == null) {
            return Optional.empty();
        }
        Creator c = creatorsById.get(p.authorId);
        AuthorSummary author = c != null
                ? new AuthorSummary(c.username(), c.avatarUrl(), c.profileUrl())
                : new AuthorSummary("unknown", "", "");
        return Optional.of(new PluginDetail(
                p.id, p.type, p.latestVersion, p.description, p.repositoryUrl,
                p.verified, p.downloads.get(), author, selected, List.copyOf(p.versions), null
        ));
    }

    @Override
    public Optional<Long> findPluginAuthorId(String id) {
        StoredPlugin p = plugins.get(id);
        return p == null ? Optional.empty() : Optional.of(p.authorId);
    }

    @Override
    public synchronized boolean versionExists(String pluginId, String version) {
        StoredPlugin p = plugins.get(pluginId);
        return p != null && p.versions.stream().anyMatch(v -> v.version().equals(version));
    }

    @Override
    public synchronized void publishPluginVersion(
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
    ) {
        StoredPlugin p = plugins.computeIfAbsent(id, k -> new StoredPlugin(id, authorId));
        p.type = type;
        p.latestVersion = version;
        p.description = description;
        if (repositoryUrl != null && !repositoryUrl.isBlank()) {
            p.repositoryUrl = repositoryUrl;
        }
        p.tags = List.copyOf(tags);
        p.capabilities = List.copyOf(capabilities);
        p.updatedAt = Instant.now();

        PluginVersionInfo ver = new PluginVersionInfo(
                version, sha256, sizeBytes, storageKey, manifest, List.copyOf(files), changelog, Instant.now()
        );
        p.versions.add(0, ver);
    }

    private AuthorSummary authorOf(long authorId) {
        Creator c = creatorsById.get(authorId);
        return c != null ? new AuthorSummary(c.username(), c.avatarUrl(), c.profileUrl()) : new AuthorSummary("unknown", "", "");
    }

    @Override
    public synchronized List<RecipeSummary> searchRecipes(String query) {
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        return recipes.values().stream()
                .filter(r -> q.isEmpty() || r.name.contains(q) || r.description.toLowerCase(Locale.ROOT).contains(q))
                .sorted(Comparator.comparing((StoredRecipe r) -> r.updatedAt).reversed())
                .map(r -> new RecipeSummary(r.name, r.latestVersion, r.description, authorOf(r.authorId),
                        r.plugins, r.downloads.get(), r.updatedAt))
                .toList();
    }

    @Override
    public synchronized Optional<RecipeDetail> findRecipe(String name, String requestedVersion) {
        StoredRecipe r = recipes.get(name);
        if (r == null) return Optional.empty();
        String target = requestedVersion != null ? requestedVersion : r.latestVersion;
        return r.versions.stream().filter(v -> v.version().equals(target)).findFirst()
                .map(v -> new RecipeDetail(r.name, r.latestVersion, r.description, authorOf(r.authorId),
                        r.downloads.get(), v, List.copyOf(r.versions)));
    }

    @Override
    public Optional<Long> findRecipeAuthorId(String name) {
        StoredRecipe r = recipes.get(name);
        return r == null ? Optional.empty() : Optional.of(r.authorId);
    }

    @Override
    public synchronized boolean recipeVersionExists(String name, String version) {
        StoredRecipe r = recipes.get(name);
        return r != null && r.versions.stream().anyMatch(v -> v.version().equals(version));
    }

    @Override
    public synchronized void publishRecipeVersion(long authorId, String name, String version, String description, List<String> plugins, JsonNode recipe) {
        StoredRecipe r = recipes.computeIfAbsent(name, k -> new StoredRecipe(name, authorId));
        r.latestVersion = version;
        r.description = description;
        r.plugins = List.copyOf(plugins);
        r.updatedAt = Instant.now();
        r.versions.add(0, new RecipeVersionInfo(version, recipe, Instant.now()));
    }

    @Override
    public void incrementRecipeDownloads(String name) {
        StoredRecipe r = recipes.get(name);
        if (r != null) r.downloads.incrementAndGet();
    }

    @Override
    public void incrementDownloads(String pluginId) {
        StoredPlugin p = plugins.get(pluginId);
        if (p != null) {
            p.downloads.incrementAndGet();
        }
    }

    @Override
    public void recordDownload(String pluginId, String version, String country, String region, String clientType) {
        incrementDownloads(pluginId);
        downloadEvents.add(new DownloadEvent(
                pluginId,
                version,
                country != null && !country.isBlank() ? country : "unknown",
                clientType != null && !clientType.isBlank() ? clientType : "unknown"
        ));
    }

    @Override
    public DownloadStats getStats(String pluginId) {
        long totalPlugins = pluginId == null ? plugins.size() : (plugins.containsKey(pluginId) ? 1 : 0);
        long totalDownloads = plugins.values().stream()
                .filter(p -> pluginId == null || pluginId.equals(p.id))
                .mapToLong(p -> p.downloads.get())
                .sum();

        Map<String, Long> byCountry = new LinkedHashMap<>();
        Map<String, Long> byClient = new LinkedHashMap<>();
        synchronized (downloadEvents) {
            for (DownloadEvent ev : downloadEvents) {
                if (pluginId == null || pluginId.equals(ev.pluginId())) {
                    byCountry.merge(ev.country(), 1L, Long::sum);
                    byClient.merge(ev.clientType(), 1L, Long::sum);
                }
            }
        }
        return new DownloadStats(totalPlugins, totalDownloads, byCountry, byClient);
    }

    @Override
    public void recordInstallerDownload(String kind, String country, String region, String clientType) {
        installerEvents.add(new InstallerEvent(
                kind,
                country != null && !country.isBlank() ? country : "unknown",
                clientType != null && !clientType.isBlank() ? clientType : "unknown"
        ));
    }

    @Override
    public InstallerStats getInstallerStats() {
        Map<String, Long> byKind = new LinkedHashMap<>();
        Map<String, Long> byCountry = new LinkedHashMap<>();
        Map<String, Long> byClient = new LinkedHashMap<>();
        long total;
        synchronized (installerEvents) {
            total = installerEvents.size();
            for (InstallerEvent ev : installerEvents) {
                byKind.merge(ev.kind(), 1L, Long::sum);
                byCountry.merge(ev.country(), 1L, Long::sum);
                byClient.merge(ev.clientType(), 1L, Long::sum);
            }
        }
        return new InstallerStats(total, byKind, byCountry, byClient);
    }

    // ── Publishing tokens ────────────────────────────────────────────────────

    private record StoredToken(long id, long creatorId, String name, String prefix, String hash, Instant createdAt,
                               Instant lastUsedAt, boolean revoked) {}

    private final AtomicLong tokenSeq = new AtomicLong(1);
    private final Map<Long, StoredToken> tokens = new ConcurrentHashMap<>();

    @Override
    public synchronized ApiToken createApiToken(long creatorId, String name, String prefix, String tokenHash) {
        StoredToken t = new StoredToken(tokenSeq.getAndIncrement(), creatorId, name, prefix, tokenHash, Instant.now(), null, false);
        tokens.put(t.id(), t);
        return new ApiToken(t.id(), name, prefix, t.createdAt(), null);
    }

    @Override
    public List<ApiToken> listApiTokens(long creatorId) {
        return tokens.values().stream()
                .filter(t -> t.creatorId() == creatorId && !t.revoked())
                .sorted(Comparator.comparing(StoredToken::createdAt).reversed().thenComparing(StoredToken::id, Comparator.reverseOrder()))
                .map(t -> new ApiToken(t.id(), t.name(), t.prefix(), t.createdAt(), t.lastUsedAt()))
                .toList();
    }

    @Override
    public synchronized boolean revokeApiToken(long creatorId, long tokenId) {
        StoredToken t = tokens.get(tokenId);
        if (t == null || t.creatorId() != creatorId || t.revoked()) return false;
        tokens.put(tokenId, new StoredToken(t.id(), t.creatorId(), t.name(), t.prefix(), t.hash(), t.createdAt(), t.lastUsedAt(), true));
        return true;
    }

    @Override
    public synchronized Optional<Creator> findCreatorByApiToken(String tokenHash) {
        for (StoredToken t : tokens.values()) {
            if (!t.revoked() && t.hash().equals(tokenHash)) {
                tokens.put(t.id(), new StoredToken(t.id(), t.creatorId(), t.name(), t.prefix(), t.hash(), t.createdAt(), Instant.now(), false));
                return findCreatorById(t.creatorId());
            }
        }
        return Optional.empty();
    }
}
