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
        long authorId;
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
        String visibility = "PUBLIC";
        Long orgId = null;

        StoredPlugin(String id, long authorId) {
            this.id = id;
            this.authorId = authorId;
        }
    }

    private static final class StoredRecipe {
        final String name;
        long authorId;
        String latestVersion;
        String description;
        List<String> plugins = List.of();
        final AtomicLong downloads = new AtomicLong();
        Instant updatedAt = Instant.now();
        final List<RecipeVersionInfo> versions = new ArrayList<>();
        String visibility = "PUBLIC";
        Long orgId = null;

        StoredRecipe(String name, long authorId) {
            this.name = name;
            this.authorId = authorId;
        }
    }

    private record DownloadEvent(String pluginId, String version, String country, String clientType, Instant createdAt) {}
    private record InstallerEvent(String kind, String country, String clientType, Instant createdAt) {}

    private final AtomicLong creatorSeq = new AtomicLong(1);
    private final Map<Long, Creator> creatorsById = new ConcurrentHashMap<>();
    private final Map<Long, Long> creatorIdByGithubId = new ConcurrentHashMap<>();
    private final Map<String, StoredPlugin> plugins = new ConcurrentHashMap<>();
    private final Map<String, StoredRecipe> recipes = new ConcurrentHashMap<>();
    private final List<DownloadEvent> downloadEvents = Collections.synchronizedList(new ArrayList<>());
    private final List<InstallerEvent> installerEvents = Collections.synchronizedList(new ArrayList<>());
    /** As the "retired" table: "kind/name/version" ("" version = the whole name) → who held it (or -1). */
    private final Map<String, Long> retired = new ConcurrentHashMap<>();

    private void retire(String kind, String name, String version, long authorId) {
        retired.putIfAbsent(kind + "/" + name + "/" + version, authorId);
    }

    @Override
    public boolean isRetiredVersion(String kind, String name, String version) {
        return retired.containsKey(kind + "/" + name + "/" + version);
    }

    @Override
    public Optional<Long> retiredOwner(String kind, String name) {
        return Optional.ofNullable(retired.get(kind + "/" + name + "/")).filter(a -> a >= 0);
    }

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
    public synchronized PluginPage searchPlugins(PluginFilter filter, Viewer viewer) {
        Comparator<StoredPlugin> cmp = "popular".equals(filter.sort())
                ? Comparator.comparingLong((StoredPlugin p) -> p.downloads.get()).reversed().thenComparing(p -> p.updatedAt, Comparator.reverseOrder())
                : Comparator.comparing((StoredPlugin p) -> p.updatedAt).reversed();

        List<PluginSummary> matching = plugins.values().stream()
                .filter(p -> viewer.sees(p.visibility, p.orgId))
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
            String changelog,
            String visibility,
            Long orgId
    ) {
        if (versionExists(id, version)) throw new IllegalStateException("Failed to publish plugin version");   // as Postgres does
        StoredPlugin p = plugins.computeIfAbsent(id, k -> {
            StoredPlugin first = new StoredPlugin(id, authorId);
            first.visibility = visibility;
            first.orgId = orgId;
            return first;
        });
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
    public synchronized List<RecipeSummary> searchRecipes(String query, Viewer viewer) {
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        return recipes.values().stream()
                .filter(r -> viewer.sees(r.visibility, r.orgId))
                .filter(r -> q.isEmpty() || r.name.contains(q) || r.description.toLowerCase(Locale.ROOT).contains(q))
                .sorted(Comparator.comparing((StoredRecipe r) -> r.updatedAt).reversed())
                .map(r -> new RecipeSummary(r.name, r.latestVersion, r.description, authorOf(r.authorId),
                        r.plugins, r.downloads.get(), r.updatedAt,
                        r.versions.stream().filter(v -> v.version().equals(r.latestVersion)).anyMatch(v -> v.readme() != null)))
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
    public synchronized void publishRecipeVersion(long authorId, String name, String version, String description, List<String> plugins, JsonNode recipe,
                                     String readme, String visibility, Long orgId) {
        StoredRecipe r = recipes.computeIfAbsent(name, k -> {
            StoredRecipe first = new StoredRecipe(name, authorId);
            first.visibility = visibility;
            first.orgId = orgId;
            return first;
        });
        r.latestVersion = version;
        r.description = description;
        r.plugins = List.copyOf(plugins);
        r.updatedAt = Instant.now();
        r.versions.add(0, new RecipeVersionInfo(version, recipe, Instant.now(), readme));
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
                clientType != null && !clientType.isBlank() ? clientType : "unknown",
                Instant.now()
        ));
    }

    @Override
    public DownloadStats getStats(String pluginId, Viewer viewer) {
        Map<String, StoredPlugin> counted = new LinkedHashMap<>();
        synchronized (this) {
            plugins.values().stream()
                    .filter(p -> pluginId == null || pluginId.equals(p.id))
                    .filter(p -> viewer.sees(p.visibility, p.orgId))
                    .forEach(p -> counted.put(p.id, p));
        }
        long totalPlugins = counted.size();
        long totalDownloads = counted.values().stream().mapToLong(p -> p.downloads.get()).sum();

        Map<String, Long> byCountry = new LinkedHashMap<>();
        Map<String, Long> byClient = new LinkedHashMap<>();
        synchronized (downloadEvents) {
            for (DownloadEvent ev : downloadEvents) {
                if (counted.containsKey(ev.pluginId())) {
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
                clientType != null && !clientType.isBlank() ? clientType : "unknown",
                Instant.now()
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

    // ── Admin Dashboard & CRUD ──────────────────────────────────────────────

    @Override
    public synchronized AdminDashboardStats getAdminDashboardStats() {
        long totalCreators = creatorsById.size();
        long totalPlugins = plugins.size();
        long totalPluginVersions = plugins.values().stream().mapToLong(p -> p.versions.size()).sum();
        long totalPluginDownloads = plugins.values().stream().mapToLong(p -> p.downloads.get()).sum();
        long verifiedPlugins = plugins.values().stream().filter(p -> p.verified).count();

        long totalRecipes = recipes.size();
        long totalRecipeVersions = recipes.values().stream().mapToLong(r -> r.versions.size()).sum();
        long totalRecipeDownloads = recipes.values().stream().mapToLong(r -> r.downloads.get()).sum();

        long activeTokens = tokens.values().stream().filter(t -> !t.revoked()).count();
        long revokedTokens = tokens.values().stream().filter(StoredToken::revoked).count();

        Map<String, Long> pluginsByType = new LinkedHashMap<>();
        for (StoredPlugin p : plugins.values()) {
            pluginsByType.merge(p.type, 1L, Long::sum);
        }

        Map<String, Long> installerByKind = new LinkedHashMap<>();
        Map<String, Long> downloadsByCountry = new LinkedHashMap<>();
        Map<String, Long> downloadsByClient = new LinkedHashMap<>();
        Map<String, Long> pluginDaily = new LinkedHashMap<>();
        Map<String, Long> installerDaily = new LinkedHashMap<>();
        List<RecentEvent> events = new ArrayList<>();

        synchronized (downloadEvents) {
            for (DownloadEvent ev : downloadEvents) {
                downloadsByCountry.merge(ev.country(), 1L, Long::sum);
                downloadsByClient.merge(ev.clientType(), 1L, Long::sum);
                String day = ev.createdAt().toString().substring(0, 10);
                pluginDaily.merge(day, 1L, Long::sum);
                events.add(new RecentEvent("plugin_download", ev.pluginId() + "@" + ev.version(), "Plugin download", ev.country(), ev.clientType(), ev.createdAt()));
            }
        }
        long totalInstallerDownloads;
        synchronized (installerEvents) {
            totalInstallerDownloads = installerEvents.size();
            for (InstallerEvent ev : installerEvents) {
                installerByKind.merge(ev.kind(), 1L, Long::sum);
                downloadsByCountry.merge(ev.country(), 1L, Long::sum);
                downloadsByClient.merge(ev.clientType(), 1L, Long::sum);
                String day = ev.createdAt().toString().substring(0, 10);
                installerDaily.merge(day, 1L, Long::sum);
                events.add(new RecentEvent("installer_download", "install." + ev.kind(), "Installer download", ev.country(), ev.clientType(), ev.createdAt()));
            }
        }

        List<PluginSummary> topPlugins = searchPlugins(PluginFilter.normalized(null, null, null, null, "popular", 1, 10)).items();
        List<RecipeSummary> topRecipes = searchRecipes(null).stream()
                .sorted(Comparator.comparingLong(RecipeSummary::downloads).reversed())
                .limit(10)
                .toList();

        List<DailyCount> dailyActivity = new ArrayList<>();
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        for (int i = 13; i >= 0; i--) {
            String day = today.minusDays(i).toString();
            dailyActivity.add(new DailyCount(day, pluginDaily.getOrDefault(day, 0L), installerDaily.getOrDefault(day, 0L)));
        }

        events.sort(Comparator.comparing(RecentEvent::createdAt).reversed());
        if (events.size() > 20) {
            events = new ArrayList<>(events.subList(0, 20));
        }

        return new AdminDashboardStats(
                totalCreators, totalPlugins, totalPluginVersions, totalPluginDownloads, verifiedPlugins,
                totalRecipes, totalRecipeVersions, totalRecipeDownloads,
                activeTokens, revokedTokens, totalInstallerDownloads,
                pluginsByType, installerByKind, downloadsByCountry, downloadsByClient,
                topPlugins, topRecipes, dailyActivity, events
        );
    }

    @Override
    public synchronized List<AdminCreatorView> listAllCreators() {
        return creatorsById.values().stream()
                .sorted(Comparator.comparingLong(Creator::id))
                .map(c -> new AdminCreatorView(
                        c.id(), c.githubId(), c.username(), c.displayName(), c.avatarUrl(), c.profileUrl(),
                        plugins.values().stream().filter(p -> p.authorId == c.id()).count(),
                        recipes.values().stream().filter(r -> r.authorId == c.id()).count(),
                        tokens.values().stream().filter(t -> t.creatorId() == c.id() && !t.revoked()).count(),
                        c.createdAt(), c.updatedAt()
                ))
                .toList();
    }

    @Override
    public synchronized Creator createCreatorAdmin(long githubId, String username, String displayName, String avatarUrl, String profileUrl) {
        if (creatorIdByGithubId.containsKey(githubId)) {
            throw new IllegalArgumentException("GitHub ID already exists");
        }
        boolean usernameTaken = creatorsById.values().stream().anyMatch(c -> c.username().equalsIgnoreCase(username));
        if (usernameTaken) {
            throw new IllegalArgumentException("Username already exists");
        }
        return upsertCreator(githubId, username, displayName, avatarUrl, profileUrl);
    }

    @Override
    public synchronized Optional<Creator> updateCreatorAdmin(long id, String username, String displayName, String avatarUrl, String profileUrl) {
        Creator prev = creatorsById.get(id);
        if (prev == null) return Optional.empty();
        boolean usernameTaken = creatorsById.values().stream()
                .anyMatch(c -> c.id() != id && c.username().equalsIgnoreCase(username));
        if (usernameTaken) {
            throw new IllegalArgumentException("Username already exists");
        }
        Creator updated = new Creator(id, prev.githubId(), username, displayName, avatarUrl, profileUrl, prev.createdAt(), Instant.now());
        creatorsById.put(id, updated);
        return Optional.of(updated);
    }

    @Override
    public synchronized boolean deleteCreatorAdmin(long id) {
        Creator prev = creatorsById.get(id);
        if (prev == null) return false;
        long ownedPlugins = plugins.values().stream().filter(p -> p.authorId == id).count();
        long ownedRecipes = recipes.values().stream().filter(r -> r.authorId == id).count();
        if (ownedPlugins > 0 || ownedRecipes > 0) {
            throw new IllegalStateException("Creator owns " + ownedPlugins + " plugin(s) and " + ownedRecipes + " recipe(s). Reassign or delete them first.");
        }
        tokens.values().removeIf(t -> t.creatorId() == id);
        creatorsById.remove(id);
        creatorIdByGithubId.remove(prev.githubId());
        return true;
    }

    @Override
    public synchronized boolean updatePluginAdmin(String id, long authorId, String type, String description, String repositoryUrl, boolean verified, List<String> tags, List<String> capabilities) {
        StoredPlugin p = plugins.get(id);
        if (p == null) return false;
        if (!creatorsById.containsKey(authorId)) {
            throw new IllegalArgumentException("Author not found: " + authorId);
        }
        p.authorId = authorId;
        p.type = type;
        p.description = description;
        p.repositoryUrl = repositoryUrl;
        p.verified = verified;
        p.tags = tags != null ? List.copyOf(tags) : List.of();
        p.capabilities = capabilities != null ? List.copyOf(capabilities) : List.of();
        p.updatedAt = Instant.now();
        return true;
    }

    @Override
    public synchronized List<String> deletePluginAdmin(String id) {
        StoredPlugin removed = plugins.remove(id);
        if (removed == null) return List.of();
        removed.versions.forEach(v -> retire("plugin", id, v.version(), -1));
        retire("plugin", id, "", removed.authorId);
        return removed.versions.stream().map(PluginVersionInfo::storageKey).toList();
    }

    @Override
    public synchronized Optional<String> deletePluginVersionAdmin(String pluginId, String version) {
        StoredPlugin p = plugins.get(pluginId);
        if (p == null) return Optional.empty();
        Optional<PluginVersionInfo> found = p.versions.stream().filter(v -> v.version().equals(version)).findFirst();
        if (found.isEmpty()) return Optional.empty();
        p.versions.removeIf(v -> v.version().equals(version));
        retire("plugin", pluginId, version, -1);
        if (p.versions.isEmpty()) {
            plugins.remove(pluginId);
            retire("plugin", pluginId, "", p.authorId);
        } else {
            p.latestVersion = p.versions.get(0).version();
            p.updatedAt = Instant.now();
        }
        return Optional.of(found.get().storageKey());
    }

    @Override
    public synchronized boolean updateRecipeAdmin(String name, long authorId, String description, List<String> recipePlugins, JsonNode latestRecipeJson) {
        StoredRecipe r = recipes.get(name);
        if (r == null) return false;
        if (!creatorsById.containsKey(authorId)) {
            throw new IllegalArgumentException("Author not found: " + authorId);
        }
        r.authorId = authorId;
        r.description = description;
        r.plugins = recipePlugins != null ? List.copyOf(recipePlugins) : List.of();
        if (latestRecipeJson != null && !r.versions.isEmpty()) {
            RecipeVersionInfo latest = r.versions.get(0);
            r.versions.set(0, new RecipeVersionInfo(latest.version(), latestRecipeJson, latest.createdAt(), latest.readme()));
        }
        r.updatedAt = Instant.now();
        return true;
    }

    @Override
    public synchronized boolean deleteRecipeAdmin(String name) {
        StoredRecipe removed = recipes.remove(name);
        if (removed == null) return false;
        removed.versions.forEach(v -> retire("recipe", name, v.version(), -1));
        retire("recipe", name, "", removed.authorId);
        return true;
    }

    @Override
    public synchronized boolean deleteRecipeVersionAdmin(String name, String version) {
        StoredRecipe r = recipes.get(name);
        if (r == null) return false;
        boolean removed = r.versions.removeIf(v -> v.version().equals(version));
        if (!removed) return false;
        retire("recipe", name, version, -1);
        if (r.versions.isEmpty()) {
            recipes.remove(name);
            retire("recipe", name, "", r.authorId);
        } else {
            r.latestVersion = r.versions.get(0).version();
            r.updatedAt = Instant.now();
        }
        return true;
    }

    @Override
    public synchronized List<AdminTokenView> listAllApiTokens() {
        return tokens.values().stream()
                .sorted(Comparator.comparing(StoredToken::createdAt).reversed().thenComparing(StoredToken::id, Comparator.reverseOrder()))
                .map(t -> {
                    Creator c = creatorsById.get(t.creatorId());
                    String username = c != null ? c.username() : "unknown";
                    return new AdminTokenView(t.id(), t.creatorId(), username, t.name(), t.prefix(), t.createdAt(), t.lastUsedAt(), t.revoked() ? t.createdAt() : null);
                })
                .toList();
    }

    @Override
    public synchronized boolean updateApiTokenAdmin(long tokenId, String name, boolean revoked) {
        StoredToken t = tokens.get(tokenId);
        if (t == null) return false;
        tokens.put(tokenId, new StoredToken(t.id(), t.creatorId(), name != null && !name.isBlank() ? name : t.name(), t.prefix(), t.hash(), t.createdAt(), t.lastUsedAt(), revoked));
        return true;
    }

    @Override
    public synchronized boolean deleteApiTokenAdmin(long tokenId) {
        return tokens.remove(tokenId) != null;
    }

    // ── Enterprise Private Registry ──────────────────────────────────────────

    private record StoredEnterpriseToken(
            long id, long orgId, String name, String prefix, String hash,
            Instant expiresAt, Instant createdAt, Instant lastUsedAt, Instant revokedAt
    ) {}

    private final AtomicLong enterpriseOrgSeq = new AtomicLong(1);
    private final AtomicLong enterpriseTokenSeq = new AtomicLong(1);
    private final Map<Long, EnterpriseOrg> enterpriseOrgs = new ConcurrentHashMap<>();
    private final Map<Long, StoredEnterpriseToken> enterpriseTokens = new ConcurrentHashMap<>();

    @Override
    public synchronized EnterpriseOrg createEnterpriseOrg(String slug, String name, String tier, Instant expiresAt) {
        String cleanSlug = slug.trim().toLowerCase(Locale.ROOT);
        boolean dup = enterpriseOrgs.values().stream().anyMatch(o -> o.slug().equalsIgnoreCase(cleanSlug));
        if (dup) throw new IllegalArgumentException("Organization slug already exists: " + cleanSlug);
        long id = enterpriseOrgSeq.getAndIncrement();
        EnterpriseOrg org = new EnterpriseOrg(id, cleanSlug, name.trim(),
                (tier == null || tier.isBlank()) ? "pilot" : tier.trim().toLowerCase(Locale.ROOT),
                "active", expiresAt, Instant.now());
        enterpriseOrgs.put(id, org);
        return org;
    }

    @Override
    public synchronized List<EnterpriseOrg> listEnterpriseOrgs() {
        return enterpriseOrgs.values().stream()
                .sorted(Comparator.comparing(EnterpriseOrg::createdAt).reversed())
                .toList();
    }

    @Override
    public synchronized Optional<EnterpriseOrg> findEnterpriseOrgById(long id) {
        return Optional.ofNullable(enterpriseOrgs.get(id));
    }

    @Override
    public synchronized boolean updateEnterpriseOrg(long id, String status, String tier, Instant expiresAt) {
        EnterpriseOrg cur = enterpriseOrgs.get(id);
        if (cur == null) return false;
        enterpriseOrgs.put(id, new EnterpriseOrg(
                cur.id(), cur.slug(), cur.name(),
                (tier != null && !tier.isBlank()) ? tier.trim().toLowerCase(Locale.ROOT) : cur.tier(),
                (status != null && !status.isBlank()) ? status.trim().toLowerCase(Locale.ROOT) : cur.status(),
                expiresAt != null ? expiresAt : cur.expiresAt(),
                cur.createdAt()));
        return true;
    }

    @Override
    public synchronized EnterpriseToken createEnterpriseToken(long orgId, String name, String prefix, String tokenHash, Instant expiresAt) {
        if (!enterpriseOrgs.containsKey(orgId)) throw new IllegalArgumentException("Unknown enterprise org: " + orgId);
        long id = enterpriseTokenSeq.getAndIncrement();
        Instant now = Instant.now();
        StoredEnterpriseToken t = new StoredEnterpriseToken(id, orgId, name.trim(), prefix, tokenHash, expiresAt, now, null, null);
        enterpriseTokens.put(id, t);
        return new EnterpriseToken(t.id(), t.orgId(), t.name(), t.prefix(), t.expiresAt(), t.createdAt(), t.lastUsedAt(), t.revokedAt());
    }

    @Override
    public synchronized List<EnterpriseToken> listEnterpriseTokens(long orgId) {
        return enterpriseTokens.values().stream()
                .filter(t -> t.orgId() == orgId)
                .sorted(Comparator.comparing(StoredEnterpriseToken::createdAt).reversed())
                .map(t -> new EnterpriseToken(t.id(), t.orgId(), t.name(), t.prefix(), t.expiresAt(), t.createdAt(), t.lastUsedAt(), t.revokedAt()))
                .toList();
    }

    @Override
    public synchronized boolean revokeEnterpriseToken(long tokenId) {
        StoredEnterpriseToken t = enterpriseTokens.get(tokenId);
        if (t == null || t.revokedAt() != null) return false;
        enterpriseTokens.put(tokenId, new StoredEnterpriseToken(
                t.id(), t.orgId(), t.name(), t.prefix(), t.hash(), t.expiresAt(), t.createdAt(), t.lastUsedAt(), Instant.now()));
        return true;
    }

    @Override
    public synchronized Optional<EnterpriseOrg> findActiveEnterpriseOrgByToken(String tokenHash) {
        Instant now = Instant.now();
        for (StoredEnterpriseToken t : enterpriseTokens.values()) {
            if (!t.hash().equals(tokenHash)) continue;
            if (t.revokedAt() != null) return Optional.empty();
            if (t.expiresAt() != null && !t.expiresAt().isAfter(now)) return Optional.empty();
            EnterpriseOrg org = enterpriseOrgs.get(t.orgId());
            if (org == null || !org.isActive()) return Optional.empty();
            enterpriseTokens.put(t.id(), new StoredEnterpriseToken(
                    t.id(), t.orgId(), t.name(), t.prefix(), t.hash(), t.expiresAt(), t.createdAt(), now, null));
            return Optional.of(org);
        }
        return Optional.empty();
    }

    @Override
    public synchronized boolean setPluginVisibility(String pluginId, String visibility, Long orgId) {
        StoredPlugin p = plugins.get(pluginId);
        if (p == null) return false;
        p.visibility = visibility == null || visibility.isBlank() ? "PUBLIC" : visibility.trim().toUpperCase(Locale.ROOT);
        p.orgId = orgId;
        return true;
    }

    @Override
    public synchronized String getPluginVisibility(String pluginId) {
        StoredPlugin p = plugins.get(pluginId);
        return p != null ? p.visibility : "PUBLIC";
    }

    @Override
    public synchronized Long getPluginOrgId(String pluginId) {
        StoredPlugin p = plugins.get(pluginId);
        return p != null ? p.orgId : null;
    }

    @Override
    public synchronized boolean setRecipeVisibility(String recipeName, String visibility, Long orgId) {
        StoredRecipe r = recipes.get(recipeName);
        if (r == null) return false;
        r.visibility = visibility == null || visibility.isBlank() ? "PUBLIC" : visibility.trim().toUpperCase(Locale.ROOT);
        r.orgId = orgId;
        return true;
    }

    @Override
    public synchronized String getRecipeVisibility(String recipeName) {
        StoredRecipe r = recipes.get(recipeName);
        return r != null ? r.visibility : "PUBLIC";
    }

    @Override
    public synchronized Long getRecipeOrgId(String recipeName) {
        StoredRecipe r = recipes.get(recipeName);
        return r != null ? r.orgId : null;
    }

    private final AtomicLong enterpriseMemberSeq = new AtomicLong(1);
    private final Map<Long, EnterpriseMember> enterpriseMembers = new ConcurrentHashMap<>();

    @Override
    public synchronized EnterpriseMember addEnterpriseMember(long orgId, String githubUsername, String email, String role) {
        if (!enterpriseOrgs.containsKey(orgId)) throw new IllegalArgumentException("Unknown enterprise org: " + orgId);
        long id = enterpriseMemberSeq.getAndIncrement();
        EnterpriseMember m = new EnterpriseMember(
                id, orgId,
                githubUsername == null || githubUsername.isBlank() ? null : githubUsername.trim(),
                email == null || email.isBlank() ? null : email.trim().toLowerCase(Locale.ROOT),
                role == null || role.isBlank() ? "member" : role.trim().toLowerCase(Locale.ROOT),
                Instant.now());
        enterpriseMembers.put(id, m);
        return m;
    }

    @Override
    public synchronized List<EnterpriseMember> listEnterpriseMembers(long orgId) {
        return enterpriseMembers.values().stream()
                .filter(m -> m.orgId() == orgId)
                .sorted(Comparator.comparing(EnterpriseMember::createdAt).reversed())
                .toList();
    }

    @Override
    public synchronized boolean removeEnterpriseMember(long memberId) {
        return enterpriseMembers.remove(memberId) != null;
    }

    @Override
    public synchronized Optional<EnterpriseOrg> findActiveEnterpriseOrgForUsername(String githubUsername) {
        if (githubUsername == null || githubUsername.isBlank()) return Optional.empty();
        for (EnterpriseMember m : enterpriseMembers.values()) {
            if (m.githubUsername() != null && m.githubUsername().equalsIgnoreCase(githubUsername.trim())) {
                EnterpriseOrg org = enterpriseOrgs.get(m.orgId());
                if (org != null && org.isActive()) return Optional.of(org);
            }
        }
        return Optional.empty();
    }
}
