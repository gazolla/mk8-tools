package tools.mk8.db;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import tools.mk8.model.Models.*;

import javax.sql.DataSource;
import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * PostgreSQL implementation of {@link RegistryRepository}.
 */
public class PostgresRegistryRepository implements RegistryRepository {

    private final DataSource dataSource;
    private final ObjectMapper mapper;

    public PostgresRegistryRepository(DataSource dataSource, ObjectMapper mapper) {
        this.dataSource = dataSource;
        this.mapper = mapper;
    }

    @Override
    public boolean isHealthy() {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT 1");
             ResultSet rs = ps.executeQuery()) {
            return rs.next();
        } catch (SQLException e) {
            return false;
        }
    }

    @Override
    public Creator upsertCreator(long githubId, String username, String displayName, String avatarUrl, String profileUrl) {
        String sql = """
                INSERT INTO creators (github_id, username, display_name, avatar_url, profile_url)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (github_id) DO UPDATE SET
                    username = EXCLUDED.username,
                    display_name = EXCLUDED.display_name,
                    avatar_url = EXCLUDED.avatar_url,
                    profile_url = EXCLUDED.profile_url,
                    updated_at = NOW()
                RETURNING id, github_id, username, display_name, avatar_url, profile_url, created_at, updated_at
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, githubId);
            ps.setString(2, username);
            ps.setString(3, displayName);
            ps.setString(4, avatarUrl);
            ps.setString(5, profileUrl);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapCreator(rs);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to upsert creator", e);
        }
    }

    @Override
    public Optional<Creator> findCreatorById(long id) {
        String sql = "SELECT id, github_id, username, display_name, avatar_url, profile_url, created_at, updated_at FROM creators WHERE id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapCreator(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to find creator", e);
        }
    }

    @Override
    public PluginPage searchPlugins(PluginFilter filter, Viewer viewer) {
        StringBuilder where = new StringBuilder(" WHERE ").append(viewer.sql("p"));
        List<Object> params = new ArrayList<>();

        if (filter.query() != null) {
            where.append(" AND (p.id ILIKE ? ESCAPE '\\' OR p.description ILIKE ? ESCAPE '\\' OR array_to_string(p.capabilities, ',') ILIKE ? ESCAPE '\\' OR array_to_string(p.tags, ',') ILIKE ? ESCAPE '\\') ");
            String escaped = filter.query()
                    .replace("\\", "\\\\")
                    .replace("%", "\\%")
                    .replace("_", "\\_");
            String like = "%" + escaped + "%";
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }
        if (filter.type() != null) {
            where.append(" AND p.type = ? ");
            params.add(filter.type());
        }
        if (filter.tag() != null) {
            where.append(" AND ? = ANY(p.tags) ");
            params.add(filter.tag());
        }
        if (filter.author() != null) {
            where.append(" AND c.username = ? ");
            params.add(filter.author());
        }

        String countSql = "SELECT COUNT(*) FROM plugins p JOIN creators c ON p.author_id = c.id " + where;
        String orderBy = "popular".equals(filter.sort()) ? "p.downloads DESC, p.updated_at DESC" : "p.updated_at DESC";
        String listSql = """
                SELECT p.id, p.type, p.latest_version, p.description, p.tags, p.capabilities,
                       p.verified, p.downloads, p.updated_at,
                       c.username, c.avatar_url, c.profile_url
                FROM plugins p
                JOIN creators c ON p.author_id = c.id
                """ + where + " ORDER BY " + orderBy + " LIMIT ? OFFSET ?";

        try (Connection conn = dataSource.getConnection()) {
            long total;
            try (PreparedStatement ps = conn.prepareStatement(countSql)) {
                bindParams(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    total = rs.getLong(1);
                }
            }

            List<PluginSummary> items = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(listSql)) {
                List<Object> listParams = new ArrayList<>(params);
                listParams.add(filter.limit());
                listParams.add((filter.page() - 1) * filter.limit());
                bindParams(ps, listParams);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        items.add(new PluginSummary(
                                rs.getString("id"),
                                rs.getString("type"),
                                rs.getString("latest_version"),
                                rs.getString("description"),
                                new AuthorSummary(
                                        rs.getString("username"),
                                        rs.getString("avatar_url"),
                                        rs.getString("profile_url")
                                ),
                                readTextArray(rs, "tags"),
                                readTextArray(rs, "capabilities"),
                                rs.getBoolean("verified"),
                                rs.getLong("downloads"),
                                rs.getTimestamp("updated_at").toInstant()
                        ));
                    }
                }
            }
            return new PluginPage(items, total, filter.page(), filter.limit());
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to search plugins", e);
        }
    }

    @Override
    public Optional<PluginDetail> findPluginDetail(String id, String requestedVersion) {
        String pluginSql = """
                SELECT p.id, p.type, p.latest_version, p.description, p.repository_url, p.verified, p.downloads,
                       c.username, c.avatar_url, c.profile_url
                FROM plugins p
                JOIN creators c ON p.author_id = c.id
                WHERE p.id = ?
                """;
        String versionsSql = """
                SELECT version, sha256, size_bytes, storage_key, manifest_json, files, changelog, created_at
                FROM plugin_versions
                WHERE plugin_id = ?
                ORDER BY created_at DESC
                """;

        try (Connection conn = dataSource.getConnection()) {
            String pId;
            String type;
            String latestVersion;
            String description;
            String repositoryUrl;
            boolean verified;
            long downloads;
            AuthorSummary author;

            try (PreparedStatement ps = conn.prepareStatement(pluginSql)) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    pId = rs.getString("id");
                    type = rs.getString("type");
                    latestVersion = rs.getString("latest_version");
                    description = rs.getString("description");
                    repositoryUrl = rs.getString("repository_url");
                    verified = rs.getBoolean("verified");
                    downloads = rs.getLong("downloads");
                    author = new AuthorSummary(
                            rs.getString("username"),
                            rs.getString("avatar_url"),
                            rs.getString("profile_url")
                    );
                }
            }

            List<PluginVersionInfo> versions = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(versionsSql)) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        JsonNode manifest = mapper.readTree(rs.getString("manifest_json"));
                        versions.add(new PluginVersionInfo(
                                rs.getString("version"),
                                rs.getString("sha256"),
                                rs.getLong("size_bytes"),
                                rs.getString("storage_key"),
                                manifest,
                                readTextArray(rs, "files"),
                                rs.getString("changelog"),
                                rs.getTimestamp("created_at").toInstant()
                        ));
                    }
                }
            }

            if (versions.isEmpty()) {
                return Optional.empty();
            }
            String target = requestedVersion != null ? requestedVersion : latestVersion;
            PluginVersionInfo selected = versions.stream()
                    .filter(v -> v.version().equals(target))
                    .findFirst()
                    .orElse(null);
            if (selected == null) {
                return Optional.empty();
            }

            return Optional.of(new PluginDetail(
                    pId, type, latestVersion, description, repositoryUrl,
                    verified, downloads, author, selected, versions, null
            ));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to fetch plugin detail", e);
        }
    }

    @Override
    public Optional<Long> findPluginAuthorId(String id) {
        String sql = "SELECT author_id FROM plugins WHERE id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getLong(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to check plugin author", e);
        }
    }

    @Override
    public boolean isRetiredVersion(String kind, String name, String version) {
        return queryExists("SELECT 1 FROM retired WHERE kind = ? AND name = ? AND version = ?", kind, name, version);
    }

    @Override
    public Optional<Long> retiredOwner(String kind, String name) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT author_id FROM retired WHERE kind = ? AND name = ? AND version = '' AND author_id IS NOT NULL")) {
            ps.setString(1, kind);
            ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getLong(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read retired names", e);
        }
    }

    private boolean queryExists(String sql, String... params) {
        try (Connection conn = dataSource.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) ps.setString(i + 1, params[i]);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to query " + sql, e);
        }
    }

    @Override
    public boolean versionExists(String pluginId, String version) {
        String sql = "SELECT 1 FROM plugin_versions WHERE plugin_id = ? AND version = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, pluginId);
            ps.setString(2, version);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to check plugin version", e);
        }
    }

    @Override
    public void publishPluginVersion(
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
        String upsertPlugin = """
                INSERT INTO plugins (id, author_id, type, description, latest_version, repository_url, tags, capabilities, visibility, org_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (id) DO UPDATE SET
                    type = EXCLUDED.type,
                    description = EXCLUDED.description,
                    latest_version = EXCLUDED.latest_version,
                    repository_url = COALESCE(EXCLUDED.repository_url, plugins.repository_url),
                    tags = EXCLUDED.tags,
                    capabilities = EXCLUDED.capabilities,
                    updated_at = NOW()
                """;
        String insertVersion = """
                INSERT INTO plugin_versions (plugin_id, version, sha256, size_bytes, storage_key, manifest_json, files, changelog)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?)
                """;

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(upsertPlugin)) {
                    ps.setString(1, id);
                    ps.setLong(2, authorId);
                    ps.setString(3, type);
                    ps.setString(4, description);
                    ps.setString(5, version);
                    ps.setString(6, repositoryUrl);
                    ps.setArray(7, conn.createArrayOf("text", tags.toArray(String[]::new)));
                    ps.setArray(8, conn.createArrayOf("text", capabilities.toArray(String[]::new)));
                    ps.setString(9, visibility);
                    ps.setObject(10, orgId, Types.BIGINT);
                    ps.executeUpdate();
                }

                try (PreparedStatement ps = conn.prepareStatement(insertVersion)) {
                    ps.setString(1, id);
                    ps.setString(2, version);
                    ps.setString(3, sha256);
                    ps.setLong(4, sizeBytes);
                    ps.setString(5, storageKey);
                    ps.setString(6, mapper.writeValueAsString(manifest));
                    ps.setArray(7, conn.createArrayOf("text", files.toArray(String[]::new)));
                    ps.setString(8, changelog);
                    ps.executeUpdate();
                }

                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to publish plugin version", e);
        }
    }

    @Override
    public void incrementDownloads(String pluginId) {
        String sql = "UPDATE plugins SET downloads = downloads + 1 WHERE id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, pluginId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to increment downloads", e);
        }
    }

    @Override
    public void recordDownload(String pluginId, String version, String country, String region, String clientType) {
        String updateSql = "UPDATE plugins SET downloads = downloads + 1 WHERE id = ?";
        String insertSql = "INSERT INTO plugin_downloads (plugin_id, version, country, region, client_type) VALUES (?, ?, ?, ?, ?)";
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(updateSql)) {
                    ps.setString(1, pluginId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                    ps.setString(1, pluginId);
                    ps.setString(2, version);
                    ps.setString(3, country);
                    ps.setString(4, region);
                    ps.setString(5, clientType);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to record download", e);
        }
    }

    @Override
    public DownloadStats getStats(String pluginId, Viewer viewer) {
        String where = " WHERE " + viewer.sql("p") + (pluginId == null ? "" : " AND p.id = ?");
        String events = " AS k, COUNT(*) AS c FROM plugin_downloads d JOIN plugins p ON p.id = d.plugin_id" + where + " GROUP BY k ORDER BY c DESC LIMIT ";
        String totalsSql = "SELECT COUNT(*), COALESCE(SUM(p.downloads), 0) FROM plugins p" + where;
        String byCountrySql = "SELECT COALESCE(d.country, 'unknown')" + events + "20";
        String byClientSql = "SELECT COALESCE(d.client_type, 'unknown')" + events + "10";

        try (Connection conn = dataSource.getConnection()) {
            long totalPlugins = 0;
            long totalDownloads = 0;
            try (PreparedStatement ps = conn.prepareStatement(totalsSql)) {
                if (pluginId != null) ps.setString(1, pluginId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        totalPlugins = rs.getLong(1);
                        totalDownloads = rs.getLong(2);
                    }
                }
            }
            Map<String, Long> byCountry = queryCounts(conn, byCountrySql, pluginId);
            Map<String, Long> byClient = queryCounts(conn, byClientSql, pluginId);
            return new DownloadStats(totalPlugins, totalDownloads, byCountry, byClient);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to fetch download stats", e);
        }
    }

    @Override
    public void recordInstallerDownload(String kind, String country, String region, String clientType) {
        String sql = "INSERT INTO installer_downloads (kind, country, region, client_type) VALUES (?, ?, ?, ?)";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, kind);
            ps.setString(2, country);
            ps.setString(3, region);
            ps.setString(4, clientType);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to record installer download", e);
        }
    }

    @Override
    public InstallerStats getInstallerStats() {
        try (Connection conn = dataSource.getConnection()) {
            long total = 0;
            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM installer_downloads");
                 ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    total = rs.getLong(1);
                }
            }
            Map<String, Long> byKind = queryCounts(conn, "SELECT kind AS k, COUNT(*) AS c FROM installer_downloads GROUP BY k ORDER BY c DESC", null);
            Map<String, Long> byCountry = queryCounts(conn, "SELECT COALESCE(country, 'unknown') AS k, COUNT(*) AS c FROM installer_downloads GROUP BY k ORDER BY c DESC LIMIT 20", null);
            Map<String, Long> byClient = queryCounts(conn, "SELECT COALESCE(client_type, 'unknown') AS k, COUNT(*) AS c FROM installer_downloads GROUP BY k ORDER BY c DESC LIMIT 10", null);
            return new InstallerStats(total, byKind, byCountry, byClient);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to fetch installer stats", e);
        }
    }

    private static Map<String, Long> queryCounts(Connection conn, String sql, String pluginId) throws SQLException {
        Map<String, Long> out = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (pluginId != null) ps.setString(1, pluginId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString("k"), rs.getLong("c"));
                }
            }
        }
        return out;
    }

    private static Creator mapCreator(ResultSet rs) throws SQLException {
        return new Creator(
                rs.getLong("id"),
                rs.getLong("github_id"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("avatar_url"),
                rs.getString("profile_url"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant()
        );
    }

    private static void bindParams(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    private static List<String> readTextArray(ResultSet rs, String col) throws SQLException {
        Array arr = rs.getArray(col);
        if (arr == null) {
            return List.of();
        }
        String[] values = (String[]) arr.getArray();
        return values == null ? List.of() : Arrays.asList(values);
    }

    // ── Recipes ──────────────────────────────────────────────────────────────

    @Override
    public List<RecipeSummary> searchRecipes(String query, Viewer viewer) {
        String q = query == null ? "" : query.strip().toLowerCase(java.util.Locale.ROOT);
        String sql = """
                SELECT r.name, r.latest_version, r.description, r.plugins, r.downloads, r.updated_at,
                       EXISTS (SELECT 1 FROM recipe_versions v WHERE v.recipe_name = r.name
                               AND v.version = r.latest_version AND v.readme IS NOT NULL) AS manual,
                       c.username, c.avatar_url, c.profile_url
                FROM recipes r
                JOIN creators c ON r.author_id = c.id
                WHERE %s AND (? = '' OR r.name LIKE ? OR LOWER(r.description) LIKE ?)
                ORDER BY r.updated_at DESC
                LIMIT 200
                """.formatted(viewer.sql("r"));
        String like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, q);
            ps.setString(2, like);
            ps.setString(3, like);
            List<RecipeSummary> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new RecipeSummary(
                            rs.getString("name"),
                            rs.getString("latest_version"),
                            rs.getString("description"),
                            new AuthorSummary(rs.getString("username"), rs.getString("avatar_url"), rs.getString("profile_url")),
                            readTextArray(rs, "plugins"),
                            rs.getLong("downloads"),
                            rs.getTimestamp("updated_at").toInstant(),
                            rs.getBoolean("manual")
                    ));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to search recipes", e);
        }
    }

    @Override
    public Optional<RecipeDetail> findRecipe(String name, String requestedVersion) {
        String recipeSql = """
                SELECT r.name, r.latest_version, r.description, r.downloads, c.username, c.avatar_url, c.profile_url
                FROM recipes r
                JOIN creators c ON r.author_id = c.id
                WHERE r.name = ?
                """;
        String versionsSql = "SELECT version, recipe_json, created_at, readme FROM recipe_versions WHERE recipe_name = ? ORDER BY created_at DESC";
        try (Connection conn = dataSource.getConnection()) {
            String latest, description;
            long downloads;
            AuthorSummary author;
            try (PreparedStatement ps = conn.prepareStatement(recipeSql)) {
                ps.setString(1, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    latest = rs.getString("latest_version");
                    description = rs.getString("description");
                    downloads = rs.getLong("downloads");
                    author = new AuthorSummary(rs.getString("username"), rs.getString("avatar_url"), rs.getString("profile_url"));
                }
            }
            List<RecipeVersionInfo> versions = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(versionsSql)) {
                ps.setString(1, name);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        versions.add(new RecipeVersionInfo(rs.getString("version"),
                                mapper.readTree(rs.getString("recipe_json")), rs.getTimestamp("created_at").toInstant(), rs.getString("readme")));
                    }
                }
            }
            String target = requestedVersion != null ? requestedVersion : latest;
            return versions.stream().filter(v -> v.version().equals(target)).findFirst()
                    .map(v -> new RecipeDetail(name, latest, description, author, downloads, v, versions));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to fetch recipe", e);
        }
    }

    @Override
    public Optional<Long> findRecipeAuthorId(String name) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT author_id FROM recipes WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getLong(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to check recipe author", e);
        }
    }

    @Override
    public boolean recipeVersionExists(String name, String version) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM recipe_versions WHERE recipe_name = ? AND version = ?")) {
            ps.setString(1, name);
            ps.setString(2, version);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to check recipe version", e);
        }
    }

    @Override
    public void publishRecipeVersion(long authorId, String name, String version, String description, List<String> plugins, JsonNode recipe,
                                     String readme, String visibility, Long orgId) {
        String upsert = """
                INSERT INTO recipes (name, author_id, description, latest_version, plugins, visibility, org_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (name) DO UPDATE SET
                    description = EXCLUDED.description,
                    latest_version = EXCLUDED.latest_version,
                    plugins = EXCLUDED.plugins,
                    updated_at = NOW()
                """;
        String insert = "INSERT INTO recipe_versions (recipe_name, version, recipe_json, readme) VALUES (?, ?, ?::jsonb, ?)";
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(upsert)) {
                    ps.setString(1, name);
                    ps.setLong(2, authorId);
                    ps.setString(3, description);
                    ps.setString(4, version);
                    ps.setArray(5, conn.createArrayOf("text", plugins.toArray(String[]::new)));
                    ps.setString(6, visibility);
                    ps.setObject(7, orgId, Types.BIGINT);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(insert)) {
                    ps.setString(1, name);
                    ps.setString(2, version);
                    ps.setString(3, mapper.writeValueAsString(recipe));
                    ps.setString(4, readme);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to publish recipe version", e);
        }
    }

    @Override
    public void incrementRecipeDownloads(String name) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE recipes SET downloads = downloads + 1 WHERE name = ?")) {
            ps.setString(1, name);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to count recipe download", e);
        }
    }

    // ── Publishing tokens ────────────────────────────────────────────────────

    @Override
    public ApiToken createApiToken(long creatorId, String name, String prefix, String tokenHash) {
        String sql = "INSERT INTO api_tokens (creator_id, name, prefix, token_hash) VALUES (?, ?, ?, ?) RETURNING id, created_at";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, creatorId);
            ps.setString(2, name);
            ps.setString(3, prefix);
            ps.setString(4, tokenHash);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new ApiToken(rs.getLong("id"), name, prefix, rs.getTimestamp("created_at").toInstant(), null);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to create token", e);
        }
    }

    @Override
    public List<ApiToken> listApiTokens(long creatorId) {
        String sql = "SELECT id, name, prefix, created_at, last_used_at FROM api_tokens"
                + " WHERE creator_id = ? AND revoked_at IS NULL ORDER BY created_at DESC, id DESC";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, creatorId);
            List<ApiToken> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.sql.Timestamp used = rs.getTimestamp("last_used_at");
                    out.add(new ApiToken(rs.getLong("id"), rs.getString("name"), rs.getString("prefix"),
                            rs.getTimestamp("created_at").toInstant(), used == null ? null : used.toInstant()));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list tokens", e);
        }
    }

    @Override
    public boolean revokeApiToken(long creatorId, long tokenId) {
        String sql = "UPDATE api_tokens SET revoked_at = NOW() WHERE id = ? AND creator_id = ? AND revoked_at IS NULL";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, tokenId);
            ps.setLong(2, creatorId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to revoke token", e);
        }
    }

    @Override
    public Optional<Creator> findCreatorByApiToken(String tokenHash) {
        String sql = "UPDATE api_tokens SET last_used_at = NOW() WHERE token_hash = ? AND revoked_at IS NULL RETURNING creator_id";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, tokenHash);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? findCreatorById(rs.getLong("creator_id")) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to check token", e);
        }
    }

    // ── Admin Dashboard & CRUD ──────────────────────────────────────────────

    @Override
    public AdminDashboardStats getAdminDashboardStats() {
        try (Connection conn = dataSource.getConnection()) {
            long totalCreators = queryLong(conn, "SELECT COUNT(*) FROM creators");
            long totalPlugins = queryLong(conn, "SELECT COUNT(*) FROM plugins");
            long totalPluginVersions = queryLong(conn, "SELECT COUNT(*) FROM plugin_versions");
            long totalPluginDownloads = queryLong(conn, "SELECT COALESCE(SUM(downloads), 0) FROM plugins");
            long verifiedPlugins = queryLong(conn, "SELECT COUNT(*) FROM plugins WHERE verified = TRUE");

            long totalRecipes = queryLong(conn, "SELECT COUNT(*) FROM recipes");
            long totalRecipeVersions = queryLong(conn, "SELECT COUNT(*) FROM recipe_versions");
            long totalRecipeDownloads = queryLong(conn, "SELECT COALESCE(SUM(downloads), 0) FROM recipes");

            long activeTokens = queryLong(conn, "SELECT COUNT(*) FROM api_tokens WHERE revoked_at IS NULL");
            long revokedTokens = queryLong(conn, "SELECT COUNT(*) FROM api_tokens WHERE revoked_at IS NOT NULL");
            long totalInstallerDownloads = queryLong(conn, "SELECT COUNT(*) FROM installer_downloads");

            Map<String, Long> pluginsByType = queryCounts(conn, "SELECT type, COUNT(*) FROM plugins GROUP BY type ORDER BY COUNT(*) DESC");
            Map<String, Long> installerByKind = queryCounts(conn, "SELECT kind, COUNT(*) FROM installer_downloads GROUP BY kind ORDER BY COUNT(*) DESC");
            Map<String, Long> downloadsByCountry = queryCounts(conn, """
                    SELECT k, SUM(cnt) FROM (
                        SELECT COALESCE(NULLIF(country, ''), 'unknown') AS k, COUNT(*) AS cnt FROM plugin_downloads GROUP BY 1
                        UNION ALL
                        SELECT COALESCE(NULLIF(country, ''), 'unknown') AS k, COUNT(*) AS cnt FROM installer_downloads GROUP BY 1
                    ) t GROUP BY k ORDER BY SUM(cnt) DESC LIMIT 20
                    """);
            Map<String, Long> downloadsByClient = queryCounts(conn, """
                    SELECT k, SUM(cnt) FROM (
                        SELECT COALESCE(NULLIF(client_type, ''), 'unknown') AS k, COUNT(*) AS cnt FROM plugin_downloads GROUP BY 1
                        UNION ALL
                        SELECT COALESCE(NULLIF(client_type, ''), 'unknown') AS k, COUNT(*) AS cnt FROM installer_downloads GROUP BY 1
                    ) t GROUP BY k ORDER BY SUM(cnt) DESC LIMIT 20
                    """);

            List<PluginSummary> topPlugins = searchPlugins(PluginFilter.normalized(null, null, null, null, "popular", 1, 10)).items();
            List<RecipeSummary> topRecipes = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT r.name, r.latest_version, r.description, r.plugins, r.downloads, r.updated_at,
                           EXISTS (SELECT 1 FROM recipe_versions v WHERE v.recipe_name = r.name
                                   AND v.version = r.latest_version AND v.readme IS NOT NULL) AS manual,
                           c.username, c.avatar_url, c.profile_url
                    FROM recipes r JOIN creators c ON r.author_id = c.id
                    ORDER BY r.downloads DESC, r.updated_at DESC LIMIT 10
                    """);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    topRecipes.add(new RecipeSummary(
                            rs.getString("name"),
                            rs.getString("latest_version"),
                            rs.getString("description"),
                            new AuthorSummary(rs.getString("username"), rs.getString("avatar_url"), rs.getString("profile_url")),
                            Arrays.asList((String[]) rs.getArray("plugins").getArray()),
                            rs.getLong("downloads"),
                            rs.getTimestamp("updated_at").toInstant(),
                            rs.getBoolean("manual")
                    ));
                }
            }

            Map<String, Long> pluginDaily = queryCounts(conn, """
                    SELECT TO_CHAR(created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD') AS d, COUNT(*)
                    FROM plugin_downloads
                    WHERE created_at >= NOW() - INTERVAL '14 days'
                    GROUP BY d
                    """);
            Map<String, Long> installerDaily = queryCounts(conn, """
                    SELECT TO_CHAR(created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD') AS d, COUNT(*)
                    FROM installer_downloads
                    WHERE created_at >= NOW() - INTERVAL '14 days'
                    GROUP BY d
                    """);
            List<DailyCount> dailyActivity = new ArrayList<>();
            java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
            for (int i = 13; i >= 0; i--) {
                String day = today.minusDays(i).toString();
                dailyActivity.add(new DailyCount(day, pluginDaily.getOrDefault(day, 0L), installerDaily.getOrDefault(day, 0L)));
            }

            List<RecentEvent> recentEvents = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT kind, target, detail, country, client_type, created_at FROM (
                        SELECT 'plugin_download' AS kind, plugin_id || '@' || version AS target, 'Plugin download' AS detail,
                               COALESCE(NULLIF(country, ''), 'unknown') AS country, COALESCE(NULLIF(client_type, ''), 'unknown') AS client_type, created_at
                        FROM plugin_downloads
                        UNION ALL
                        SELECT 'installer_download' AS kind, 'install.' || kind AS target, 'Installer download' AS detail,
                               COALESCE(NULLIF(country, ''), 'unknown') AS country, COALESCE(NULLIF(client_type, ''), 'unknown') AS client_type, created_at
                        FROM installer_downloads
                        UNION ALL
                        SELECT 'plugin_publish' AS kind, plugin_id || '@' || version AS target, 'Plugin published' AS detail,
                               '-' AS country, 'registry' AS client_type, created_at
                        FROM plugin_versions
                        UNION ALL
                        SELECT 'recipe_publish' AS kind, recipe_name || '@' || version AS target, 'Recipe published' AS detail,
                               '-' AS country, 'registry' AS client_type, created_at
                        FROM recipe_versions
                    ) ev ORDER BY created_at DESC LIMIT 20
                    """);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    recentEvents.add(new RecentEvent(
                            rs.getString("kind"),
                            rs.getString("target"),
                            rs.getString("detail"),
                            rs.getString("country"),
                            rs.getString("client_type"),
                            rs.getTimestamp("created_at").toInstant()
                    ));
                }
            }

            return new AdminDashboardStats(
                    totalCreators, totalPlugins, totalPluginVersions, totalPluginDownloads, verifiedPlugins,
                    totalRecipes, totalRecipeVersions, totalRecipeDownloads,
                    activeTokens, revokedTokens, totalInstallerDownloads,
                    pluginsByType, installerByKind, downloadsByCountry, downloadsByClient,
                    topPlugins, topRecipes, dailyActivity, recentEvents
            );
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load admin dashboard stats", e);
        }
    }

    @Override
    public List<AdminCreatorView> listAllCreators() {
        String sql = """
                SELECT c.id, c.github_id, c.username, c.display_name, c.avatar_url, c.profile_url, c.created_at, c.updated_at,
                       (SELECT COUNT(*) FROM plugins p WHERE p.author_id = c.id) AS plugin_count,
                       (SELECT COUNT(*) FROM recipes r WHERE r.author_id = c.id) AS recipe_count,
                       (SELECT COUNT(*) FROM api_tokens t WHERE t.creator_id = c.id AND t.revoked_at IS NULL) AS token_count
                FROM creators c
                ORDER BY c.id ASC
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<AdminCreatorView> out = new ArrayList<>();
            while (rs.next()) {
                out.add(new AdminCreatorView(
                        rs.getLong("id"),
                        rs.getLong("github_id"),
                        rs.getString("username"),
                        rs.getString("display_name"),
                        rs.getString("avatar_url"),
                        rs.getString("profile_url"),
                        rs.getLong("plugin_count"),
                        rs.getLong("recipe_count"),
                        rs.getLong("token_count"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("updated_at").toInstant()
                ));
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list creators", e);
        }
    }

    @Override
    public Creator createCreatorAdmin(long githubId, String username, String displayName, String avatarUrl, String profileUrl) {
        String sql = """
                INSERT INTO creators (github_id, username, display_name, avatar_url, profile_url)
                VALUES (?, ?, ?, ?, ?)
                RETURNING id, github_id, username, display_name, avatar_url, profile_url, created_at, updated_at
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, githubId);
            ps.setString(2, username);
            ps.setString(3, displayName);
            ps.setString(4, avatarUrl);
            ps.setString(5, profileUrl);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapCreator(rs);
            }
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new IllegalArgumentException("Creator with that GitHub ID or username already exists");
            }
            throw new IllegalStateException("Failed to create creator", e);
        }
    }

    @Override
    public Optional<Creator> updateCreatorAdmin(long id, String username, String displayName, String avatarUrl, String profileUrl) {
        String sql = """
                UPDATE creators
                SET username = ?, display_name = ?, avatar_url = ?, profile_url = ?, updated_at = NOW()
                WHERE id = ?
                RETURNING id, github_id, username, display_name, avatar_url, profile_url, created_at, updated_at
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            ps.setString(2, displayName);
            ps.setString(3, avatarUrl);
            ps.setString(4, profileUrl);
            ps.setLong(5, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapCreator(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new IllegalArgumentException("Username already exists");
            }
            throw new IllegalStateException("Failed to update creator", e);
        }
    }

    @Override
    public boolean deleteCreatorAdmin(long id) {
        try (Connection conn = dataSource.getConnection()) {
            long ownedPlugins = queryLongParam(conn, "SELECT COUNT(*) FROM plugins WHERE author_id = ?", id);
            long ownedRecipes = queryLongParam(conn, "SELECT COUNT(*) FROM recipes WHERE author_id = ?", id);
            if (ownedPlugins > 0 || ownedRecipes > 0) {
                throw new IllegalStateException("Creator owns " + ownedPlugins + " plugin(s) and " + ownedRecipes + " recipe(s). Reassign or delete them first.");
            }
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM creators WHERE id = ?")) {
                ps.setLong(1, id);
                return ps.executeUpdate() == 1;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to delete creator", e);
        }
    }

    @Override
    public boolean updatePluginAdmin(String id, long authorId, String type, String description, String repositoryUrl, boolean verified, List<String> tags, List<String> capabilities) {
        String sql = """
                UPDATE plugins
                SET author_id = ?, type = ?, description = ?, repository_url = ?, verified = ?, tags = ?, capabilities = ?, updated_at = NOW()
                WHERE id = ?
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, authorId);
            ps.setString(2, type);
            ps.setString(3, description);
            ps.setString(4, repositoryUrl);
            ps.setBoolean(5, verified);
            ps.setArray(6, conn.createArrayOf("text", (tags != null ? tags : List.<String>of()).toArray()));
            ps.setArray(7, conn.createArrayOf("text", (capabilities != null ? capabilities : List.<String>of()).toArray()));
            ps.setString(8, id);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            if ("23503".equals(e.getSQLState())) {
                throw new IllegalArgumentException("Author not found: " + authorId);
            }
            throw new IllegalStateException("Failed to update plugin", e);
        }
    }

    @Override
    public List<String> deletePluginAdmin(String id) {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                List<String> keys = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement("SELECT storage_key FROM plugin_versions WHERE plugin_id = ?")) {
                    ps.setString(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            keys.add(rs.getString("storage_key"));
                        }
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM plugins WHERE id = ?")) {
                    ps.setString(1, id);
                    ps.executeUpdate();
                }
                conn.commit();
                return keys;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to delete plugin", e);
        }
    }

    @Override
    public Optional<String> deletePluginVersionAdmin(String pluginId, String version) {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String storageKey = null;
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM plugin_versions WHERE plugin_id = ? AND version = ? RETURNING storage_key")) {
                    ps.setString(1, pluginId);
                    ps.setString(2, version);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            storageKey = rs.getString("storage_key");
                        }
                    }
                }
                if (storageKey == null) {
                    conn.rollback();
                    return Optional.empty();
                }
                String nextLatest = null;
                try (PreparedStatement ps = conn.prepareStatement("SELECT version FROM plugin_versions WHERE plugin_id = ? ORDER BY created_at DESC LIMIT 1")) {
                    ps.setString(1, pluginId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            nextLatest = rs.getString("version");
                        }
                    }
                }
                if (nextLatest == null) {
                    try (PreparedStatement ps = conn.prepareStatement("DELETE FROM plugins WHERE id = ?")) {
                        ps.setString(1, pluginId);
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = conn.prepareStatement("UPDATE plugins SET latest_version = ?, updated_at = NOW() WHERE id = ?")) {
                        ps.setString(1, nextLatest);
                        ps.setString(2, pluginId);
                        ps.executeUpdate();
                    }
                }
                conn.commit();
                return Optional.of(storageKey);
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to delete plugin version", e);
        }
    }

    @Override
    public boolean updateRecipeAdmin(String name, long authorId, String description, List<String> recipePlugins, JsonNode latestRecipeJson) {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                int updated;
                try (PreparedStatement ps = conn.prepareStatement("UPDATE recipes SET author_id = ?, description = ?, plugins = ?, updated_at = NOW() WHERE name = ?")) {
                    ps.setLong(1, authorId);
                    ps.setString(2, description);
                    ps.setArray(3, conn.createArrayOf("text", (recipePlugins != null ? recipePlugins : List.<String>of()).toArray()));
                    ps.setString(4, name);
                    updated = ps.executeUpdate();
                }
                if (updated == 0) {
                    conn.rollback();
                    return false;
                }
                if (latestRecipeJson != null) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            UPDATE recipe_versions SET recipe_json = ?::jsonb
                            WHERE recipe_name = ? AND version = (SELECT latest_version FROM recipes WHERE name = ?)
                            """)) {
                        ps.setString(1, latestRecipeJson.toString());
                        ps.setString(2, name);
                        ps.setString(3, name);
                        ps.executeUpdate();
                    }
                }
                conn.commit();
                return true;
            } catch (SQLException e) {
                conn.rollback();
                if ("23503".equals(e.getSQLState())) {
                    throw new IllegalArgumentException("Author not found: " + authorId);
                }
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to update recipe", e);
        }
    }

    @Override
    public boolean deleteRecipeAdmin(String name) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM recipes WHERE name = ?")) {
            ps.setString(1, name);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to delete recipe", e);
        }
    }

    @Override
    public boolean deleteRecipeVersionAdmin(String name, String version) {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                int deleted;
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM recipe_versions WHERE recipe_name = ? AND version = ?")) {
                    ps.setString(1, name);
                    ps.setString(2, version);
                    deleted = ps.executeUpdate();
                }
                if (deleted == 0) {
                    conn.rollback();
                    return false;
                }
                String nextLatest = null;
                try (PreparedStatement ps = conn.prepareStatement("SELECT version FROM recipe_versions WHERE recipe_name = ? ORDER BY created_at DESC LIMIT 1")) {
                    ps.setString(1, name);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            nextLatest = rs.getString("version");
                        }
                    }
                }
                if (nextLatest == null) {
                    try (PreparedStatement ps = conn.prepareStatement("DELETE FROM recipes WHERE name = ?")) {
                        ps.setString(1, name);
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = conn.prepareStatement("UPDATE recipes SET latest_version = ?, updated_at = NOW() WHERE name = ?")) {
                        ps.setString(1, nextLatest);
                        ps.setString(2, name);
                        ps.executeUpdate();
                    }
                }
                conn.commit();
                return true;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to delete recipe version", e);
        }
    }

    @Override
    public List<AdminTokenView> listAllApiTokens() {
        String sql = """
                SELECT t.id, t.creator_id, c.username AS creator_username, t.name, t.prefix, t.created_at, t.last_used_at, t.revoked_at
                FROM api_tokens t
                JOIN creators c ON t.creator_id = c.id
                ORDER BY t.created_at DESC, t.id DESC
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<AdminTokenView> out = new ArrayList<>();
            while (rs.next()) {
                Timestamp used = rs.getTimestamp("last_used_at");
                Timestamp revoked = rs.getTimestamp("revoked_at");
                out.add(new AdminTokenView(
                        rs.getLong("id"),
                        rs.getLong("creator_id"),
                        rs.getString("creator_username"),
                        rs.getString("name"),
                        rs.getString("prefix"),
                        rs.getTimestamp("created_at").toInstant(),
                        used == null ? null : used.toInstant(),
                        revoked == null ? null : revoked.toInstant()
                ));
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list all tokens", e);
        }
    }

    @Override
    public boolean updateApiTokenAdmin(long tokenId, String name, boolean revoked) {
        String sql = """
                UPDATE api_tokens
                SET name = COALESCE(NULLIF(?, ''), name),
                    revoked_at = CASE WHEN ? THEN COALESCE(revoked_at, NOW()) ELSE NULL END
                WHERE id = ?
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, name == null ? "" : name.trim());
            ps.setBoolean(2, revoked);
            ps.setLong(3, tokenId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to update token", e);
        }
    }

    @Override
    public boolean deleteApiTokenAdmin(long tokenId) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM api_tokens WHERE id = ?")) {
            ps.setLong(1, tokenId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to delete token", e);
        }
    }

    // ── Enterprise Private Registry ──────────────────────────────────────────

    @Override
    public EnterpriseOrg createEnterpriseOrg(String slug, String name, String tier, Instant expiresAt) {
        String sql = """
                INSERT INTO enterprise_orgs (slug, name, tier, status, expires_at)
                VALUES (?, ?, ?, 'active', ?)
                RETURNING id, slug, name, tier, status, expires_at, created_at
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, slug.trim().toLowerCase(java.util.Locale.ROOT));
            ps.setString(2, name.trim());
            ps.setString(3, (tier == null || tier.isBlank()) ? "pilot" : tier.trim().toLowerCase(java.util.Locale.ROOT));
            if (expiresAt != null) ps.setTimestamp(4, Timestamp.from(expiresAt)); else ps.setNull(4, Types.TIMESTAMP_WITH_TIMEZONE);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapEnterpriseOrg(rs);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to create enterprise org", e);
        }
    }

    @Override
    public List<EnterpriseOrg> listEnterpriseOrgs() {
        String sql = "SELECT id, slug, name, tier, status, expires_at, created_at FROM enterprise_orgs ORDER BY created_at DESC";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<EnterpriseOrg> out = new ArrayList<>();
            while (rs.next()) out.add(mapEnterpriseOrg(rs));
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list enterprise orgs", e);
        }
    }

    @Override
    public Optional<EnterpriseOrg> findEnterpriseOrgById(long id) {
        String sql = "SELECT id, slug, name, tier, status, expires_at, created_at FROM enterprise_orgs WHERE id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapEnterpriseOrg(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to find enterprise org", e);
        }
    }

    @Override
    public boolean updateEnterpriseOrg(long id, String status, String tier, Instant expiresAt) {
        String sql = """
                UPDATE enterprise_orgs
                SET status = COALESCE(NULLIF(?, ''), status),
                    tier = COALESCE(NULLIF(?, ''), tier),
                    expires_at = COALESCE(?, expires_at)
                WHERE id = ?
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status == null ? "" : status.trim().toLowerCase(java.util.Locale.ROOT));
            ps.setString(2, tier == null ? "" : tier.trim().toLowerCase(java.util.Locale.ROOT));
            if (expiresAt != null) ps.setTimestamp(3, Timestamp.from(expiresAt)); else ps.setNull(3, Types.TIMESTAMP_WITH_TIMEZONE);
            ps.setLong(4, id);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to update enterprise org", e);
        }
    }

    @Override
    public EnterpriseToken createEnterpriseToken(long orgId, String name, String prefix, String tokenHash, Instant expiresAt) {
        String sql = """
                INSERT INTO enterprise_tokens (org_id, name, prefix, token_hash, expires_at)
                VALUES (?, ?, ?, ?, ?)
                RETURNING id, org_id, name, prefix, expires_at, created_at, last_used_at, revoked_at
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, orgId);
            ps.setString(2, name.trim());
            ps.setString(3, prefix);
            ps.setString(4, tokenHash);
            if (expiresAt != null) ps.setTimestamp(5, Timestamp.from(expiresAt)); else ps.setNull(5, Types.TIMESTAMP_WITH_TIMEZONE);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapEnterpriseToken(rs);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to create enterprise token", e);
        }
    }

    @Override
    public List<EnterpriseToken> listEnterpriseTokens(long orgId) {
        String sql = "SELECT id, org_id, name, prefix, expires_at, created_at, last_used_at, revoked_at FROM enterprise_tokens WHERE org_id = ? ORDER BY created_at DESC";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, orgId);
            try (ResultSet rs = ps.executeQuery()) {
                List<EnterpriseToken> out = new ArrayList<>();
                while (rs.next()) out.add(mapEnterpriseToken(rs));
                return out;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list enterprise tokens", e);
        }
    }

    @Override
    public boolean revokeEnterpriseToken(long tokenId) {
        String sql = "UPDATE enterprise_tokens SET revoked_at = NOW() WHERE id = ? AND revoked_at IS NULL";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, tokenId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to revoke enterprise token", e);
        }
    }

    @Override
    public Optional<EnterpriseOrg> findActiveEnterpriseOrgByToken(String tokenHash) {
        String sql = """
                SELECT o.id, o.slug, o.name, o.tier, o.status, o.expires_at, o.created_at, t.id AS token_id
                FROM enterprise_tokens t
                JOIN enterprise_orgs o ON o.id = t.org_id
                WHERE t.token_hash = ?
                  AND t.revoked_at IS NULL
                  AND (t.expires_at IS NULL OR t.expires_at > NOW())
                  AND LOWER(o.status) = 'active'
                  AND (o.expires_at IS NULL OR o.expires_at > NOW())
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, tokenHash);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                EnterpriseOrg org = mapEnterpriseOrg(rs);
                long tid = rs.getLong("token_id");
                try (PreparedStatement upd = conn.prepareStatement("UPDATE enterprise_tokens SET last_used_at = NOW() WHERE id = ?")) {
                    upd.setLong(1, tid);
                    upd.executeUpdate();
                }
                return Optional.of(org);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to lookup enterprise token", e);
        }
    }

    @Override
    public boolean setPluginVisibility(String pluginId, String visibility, Long orgId) {
        String sql = "UPDATE plugins SET visibility = ?, org_id = ? WHERE id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, visibility == null || visibility.isBlank() ? "PUBLIC" : visibility.trim().toUpperCase(java.util.Locale.ROOT));
            if (orgId != null) ps.setLong(2, orgId); else ps.setNull(2, Types.BIGINT);
            ps.setString(3, pluginId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to update plugin visibility", e);
        }
    }

    @Override
    public String getPluginVisibility(String pluginId) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT visibility FROM plugins WHERE id = ?")) {
            ps.setString(1, pluginId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getString(1) != null ? rs.getString(1) : "PUBLIC";
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read visibility", e);
        }
    }

    @Override
    public Long getPluginOrgId(String pluginId) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT org_id FROM plugins WHERE id = ?")) {
            ps.setString(1, pluginId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                long v = rs.getLong(1);
                return rs.wasNull() ? null : v;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read visibility", e);
        }
    }

    @Override
    public boolean setRecipeVisibility(String recipeName, String visibility, Long orgId) {
        String sql = "UPDATE recipes SET visibility = ?, org_id = ? WHERE name = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, visibility == null || visibility.isBlank() ? "PUBLIC" : visibility.trim().toUpperCase(java.util.Locale.ROOT));
            if (orgId != null) ps.setLong(2, orgId); else ps.setNull(2, Types.BIGINT);
            ps.setString(3, recipeName);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to update recipe visibility", e);
        }
    }

    @Override
    public String getRecipeVisibility(String recipeName) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT visibility FROM recipes WHERE name = ?")) {
            ps.setString(1, recipeName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getString(1) != null ? rs.getString(1) : "PUBLIC";
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read visibility", e);
        }
    }

    @Override
    public Long getRecipeOrgId(String recipeName) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT org_id FROM recipes WHERE name = ?")) {
            ps.setString(1, recipeName);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                long v = rs.getLong(1);
                return rs.wasNull() ? null : v;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read visibility", e);
        }
    }

    @Override
    public EnterpriseMember addEnterpriseMember(long orgId, String githubUsername, String email, String role) {
        String sql = """
                INSERT INTO enterprise_members (org_id, github_username, email, role)
                VALUES (?, ?, ?, ?)
                RETURNING id, org_id, github_username, email, role, created_at
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, orgId);
            ps.setString(2, githubUsername == null || githubUsername.isBlank() ? null : githubUsername.trim());
            ps.setString(3, email == null || email.isBlank() ? null : email.trim().toLowerCase(java.util.Locale.ROOT));
            ps.setString(4, role == null || role.isBlank() ? "member" : role.trim().toLowerCase(java.util.Locale.ROOT));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return mapEnterpriseMember(rs);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to add enterprise member", e);
        }
    }

    @Override
    public List<EnterpriseMember> listEnterpriseMembers(long orgId) {
        String sql = "SELECT id, org_id, github_username, email, role, created_at FROM enterprise_members WHERE org_id = ? ORDER BY created_at DESC";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, orgId);
            try (ResultSet rs = ps.executeQuery()) {
                List<EnterpriseMember> out = new ArrayList<>();
                while (rs.next()) out.add(mapEnterpriseMember(rs));
                return out;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list enterprise members", e);
        }
    }

    @Override
    public boolean removeEnterpriseMember(long memberId) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM enterprise_members WHERE id = ?")) {
            ps.setLong(1, memberId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to remove enterprise member", e);
        }
    }

    @Override
    public Optional<EnterpriseOrg> findActiveEnterpriseOrgForUsername(String githubUsername) {
        if (githubUsername == null || githubUsername.isBlank()) return Optional.empty();
        String sql = """
                SELECT o.id, o.slug, o.name, o.tier, o.status, o.expires_at, o.created_at
                FROM enterprise_members m
                JOIN enterprise_orgs o ON o.id = m.org_id
                WHERE LOWER(m.github_username) = LOWER(?)
                  AND LOWER(o.status) = 'active'
                  AND (o.expires_at IS NULL OR o.expires_at > NOW())
                ORDER BY o.id ASC
                LIMIT 1
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, githubUsername.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapEnterpriseOrg(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to lookup enterprise org by username", e);
        }
    }

    private static EnterpriseMember mapEnterpriseMember(ResultSet rs) throws SQLException {
        Timestamp created = rs.getTimestamp("created_at");
        return new EnterpriseMember(
                rs.getLong("id"), rs.getLong("org_id"),
                rs.getString("github_username"), rs.getString("email"),
                rs.getString("role"),
                created != null ? created.toInstant() : Instant.now());
    }

    private static EnterpriseOrg mapEnterpriseOrg(ResultSet rs) throws SQLException {
        Timestamp exp = rs.getTimestamp("expires_at");
        Timestamp created = rs.getTimestamp("created_at");
        return new EnterpriseOrg(
                rs.getLong("id"), rs.getString("slug"), rs.getString("name"),
                rs.getString("tier"), rs.getString("status"),
                exp != null ? exp.toInstant() : null,
                created != null ? created.toInstant() : Instant.now());
    }

    private static EnterpriseToken mapEnterpriseToken(ResultSet rs) throws SQLException {
        Timestamp exp = rs.getTimestamp("expires_at");
        Timestamp created = rs.getTimestamp("created_at");
        Timestamp lastUsed = rs.getTimestamp("last_used_at");
        Timestamp revoked = rs.getTimestamp("revoked_at");
        return new EnterpriseToken(
                rs.getLong("id"), rs.getLong("org_id"), rs.getString("name"), rs.getString("prefix"),
                exp != null ? exp.toInstant() : null,
                created != null ? created.toInstant() : Instant.now(),
                lastUsed != null ? lastUsed.toInstant() : null,
                revoked != null ? revoked.toInstant() : null);
    }

    private static long queryLong(Connection conn, String sql) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private static long queryLongParam(Connection conn, String sql, long param) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static Map<String, Long> queryCounts(Connection conn, String sql) throws SQLException {
        Map<String, Long> out = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.put(rs.getString(1), rs.getLong(2));
            }
        }
        return out;
    }
}
