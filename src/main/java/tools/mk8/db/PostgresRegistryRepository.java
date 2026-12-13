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
    public PluginPage searchPlugins(PluginFilter filter) {
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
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
            String changelog
    ) {
        String upsertPlugin = """
                INSERT INTO plugins (id, author_id, type, description, latest_version, repository_url, tags, capabilities)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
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
    public DownloadStats getStats(String pluginId) {
        String totalsSql = pluginId == null
                ? "SELECT COUNT(*), COALESCE(SUM(downloads), 0) FROM plugins"
                : "SELECT COUNT(*), COALESCE(SUM(downloads), 0) FROM plugins WHERE id = ?";
        String byCountrySql = pluginId == null
                ? "SELECT COALESCE(country, 'unknown') AS k, COUNT(*) AS c FROM plugin_downloads GROUP BY k ORDER BY c DESC LIMIT 20"
                : "SELECT COALESCE(country, 'unknown') AS k, COUNT(*) AS c FROM plugin_downloads WHERE plugin_id = ? GROUP BY k ORDER BY c DESC LIMIT 20";
        String byClientSql = pluginId == null
                ? "SELECT COALESCE(client_type, 'unknown') AS k, COUNT(*) AS c FROM plugin_downloads GROUP BY k ORDER BY c DESC LIMIT 10"
                : "SELECT COALESCE(client_type, 'unknown') AS k, COUNT(*) AS c FROM plugin_downloads WHERE plugin_id = ? GROUP BY k ORDER BY c DESC LIMIT 10";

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
    public List<RecipeSummary> searchRecipes(String query) {
        String q = query == null ? "" : query.strip().toLowerCase(java.util.Locale.ROOT);
        String sql = """
                SELECT r.name, r.latest_version, r.description, r.plugins, r.downloads, r.updated_at,
                       c.username, c.avatar_url, c.profile_url
                FROM recipes r
                JOIN creators c ON r.author_id = c.id
                WHERE ? = '' OR r.name LIKE ? OR LOWER(r.description) LIKE ?
                ORDER BY r.updated_at DESC
                LIMIT 200
                """;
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
                            rs.getTimestamp("updated_at").toInstant()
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
        String versionsSql = "SELECT version, recipe_json, created_at FROM recipe_versions WHERE recipe_name = ? ORDER BY created_at DESC";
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
                                mapper.readTree(rs.getString("recipe_json")), rs.getTimestamp("created_at").toInstant()));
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
    public void publishRecipeVersion(long authorId, String name, String version, String description, List<String> plugins, JsonNode recipe) {
        String upsert = """
                INSERT INTO recipes (name, author_id, description, latest_version, plugins)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (name) DO UPDATE SET
                    description = EXCLUDED.description,
                    latest_version = EXCLUDED.latest_version,
                    plugins = EXCLUDED.plugins,
                    updated_at = NOW()
                """;
        String insert = "INSERT INTO recipe_versions (recipe_name, version, recipe_json) VALUES (?, ?, ?::jsonb)";
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(upsert)) {
                    ps.setString(1, name);
                    ps.setLong(2, authorId);
                    ps.setString(3, description);
                    ps.setString(4, version);
                    ps.setArray(5, conn.createArrayOf("text", plugins.toArray(String[]::new)));
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement(insert)) {
                    ps.setString(1, name);
                    ps.setString(2, version);
                    ps.setString(3, mapper.writeValueAsString(recipe));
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
}
