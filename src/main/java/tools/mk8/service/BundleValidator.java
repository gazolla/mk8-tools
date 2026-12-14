package tools.mk8.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Validates MK8 plugin .zip bundles against security and manifest rules.
 */
public class BundleValidator {

    public static final int MAX_ZIP_BYTES = 5 * 1024 * 1024;
    public static final int MAX_UNCOMPRESSED_BYTES = 20 * 1024 * 1024;
    public static final int MAX_ENTRIES = 200;

    private static final Pattern ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{1,62}$");
    private static final Pattern PLATFORM_PATTERN = Pattern.compile("^(>=)?\\s*\\d+\\.\\d+\\.\\d+(-[0-9A-Za-z.-]+)?$");
    private static final Pattern SEMVER_PATTERN = Pattern.compile(
            "^(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?$"
    );
    private static final Set<String> VALID_TYPES = Set.of("tool", "agent", "system");
    private static final Set<String> FORBIDDEN_EXTENSIONS = Set.of(
            ".class", ".jar", ".db", ".env", ".key", ".sqlite", ".sqlite3", ".pem", ".p12", ".pfx", ".exe", ".dll", ".so",
            ".dylib", ".bat", ".cmd", ".ps1", ".sh"     // as the MK8 installer, which refuses them too
    );
    private static final List<Pattern> SECRET_PATTERNS = List.of(
            Pattern.compile("-----BEGIN (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----"),
            Pattern.compile("ghp_[A-Za-z0-9]{30,}"),
            Pattern.compile("github_pat_[A-Za-z0-9_]{30,}"),
            Pattern.compile("sk-[A-Za-z0-9]{24,}"),
            Pattern.compile("AKIA[0-9A-Z]{16}")
    );

    public record ValidatedBundle(
            String id,
            String type,
            String version,
            String description,
            List<String> tags,
            List<String> capabilities,
            JsonNode manifest,
            List<String> files,
            String sha256,
            long sizeBytes
    ) {}

    public static class ValidationException extends RuntimeException {
        public ValidationException(String message) {
            super(message);
        }
    }

    private final ObjectMapper mapper;

    public BundleValidator(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ValidatedBundle validate(byte[] zipBytes) {
        if (zipBytes == null || zipBytes.length == 0) {
            throw new ValidationException("Bundle .zip file is empty.");
        }
        if (zipBytes.length > MAX_ZIP_BYTES) {
            throw new ValidationException("Bundle exceeds maximum size of 5 MB.");
        }

        Map<String, byte[]> rawEntries = readZipSafely(zipBytes);
        Map<String, byte[]> files = normalizeRootFolder(rawEntries);

        validateFiles(files);

        byte[] manifestBytes = files.get("plugin.json");
        if (manifestBytes == null) {
            throw new ValidationException("Missing required plugin.json at bundle root.");
        }

        boolean hasReadme = files.entrySet().stream()
                .anyMatch(e -> "readme.md".equalsIgnoreCase(e.getKey())
                        && !new String(e.getValue(), StandardCharsets.UTF_8).isBlank());
        if (!hasReadme) {
            throw new ValidationException("Missing or empty required README.md (English documentation for mk8.tools).");
        }

        JsonNode manifest;
        try {
            manifest = mapper.readTree(manifestBytes);
        } catch (IOException e) {
            throw new ValidationException("Invalid JSON in plugin.json: " + e.getMessage());
        }

        if (!manifest.isObject()) {
            throw new ValidationException("plugin.json must be a JSON object.");
        }
        String runs = RunRules.problem(manifest, files);
        if (runs != null) {
            throw new ValidationException("The plugin would run code its SHA-256 does not cover — " + runs);
        }

        String id = requireText(manifest, "id");
        if (!ID_PATTERN.matcher(id).matches()) {
            throw new ValidationException("Invalid plugin id '" + id + "'. Must match [a-z0-9][a-z0-9-]{1,62}.");
        }

        String type = requireText(manifest, "type");
        if (!VALID_TYPES.contains(type)) {
            throw new ValidationException("Invalid plugin type '" + type + "'. Must be tool, agent, or system.");
        }

        String version = requireText(manifest, "version");
        if (!SEMVER_PATTERN.matcher(version).matches()) {
            throw new ValidationException("Invalid SemVer version '" + version + "'.");
        }

        String description = requireText(manifest, "description");

        JsonNode launch = manifest.get("launch");
        if (launch == null || !launch.isObject()) {
            throw new ValidationException("Missing required 'launch' object in plugin.json.");
        }
        JsonNode command = launch.get("command");
        if (command == null || !command.isArray() || command.isEmpty()) {
            throw new ValidationException("Missing non-empty 'launch.command' array in plugin.json.");
        }
        List<String> commandParts = new ArrayList<>();
        for (JsonNode part : command) {
            if (!part.isTextual() || part.asText().isBlank()) {
                throw new ValidationException("Each item in 'launch.command' must be a non-empty string.");
            }
            commandParts.add(part.asText());
        }

        if ("agent".equals(type)) {
            if (!files.containsKey("persona.md")) {
                throw new ValidationException("Agent plugins must include persona.md.");
            }
        } else {
            validateToolEntrypoint(commandParts, files.keySet());
        }

        boolean hasSecrets = hasNonEmptySecrets(manifest.get("secrets"));
        JsonNode capsNode = manifest.get("capabilities");
        // A system plugin may offer no capability: a channel (a terminal console), an observer
        // (a dashboard), a scheduler (a heartbeat). Tools and agents must offer at least one.
        boolean noneAllowed = "system".equals(type);
        if (capsNode == null || capsNode.isNull()) {
            if (!noneAllowed) throw new ValidationException("plugin.json must declare a non-empty 'capabilities' array (only a system plugin may offer none).");
            capsNode = JsonNodeFactory.instance.arrayNode();
        }
        if (!capsNode.isArray() || (capsNode.isEmpty() && !noneAllowed)) {
            throw new ValidationException("plugin.json must declare a non-empty 'capabilities' array"
                    + (noneAllowed ? "." : " (only a system plugin may offer none)."));
        }

        List<String> capNames = new ArrayList<>();
        Set<String> tagSet = new LinkedHashSet<>();
        if (manifest.has("tags") && manifest.get("tags").isArray()) {
            for (JsonNode t : manifest.get("tags")) {
                if (t.isTextual() && !t.asText().isBlank()) {
                    tagSet.add(t.asText().trim().toLowerCase(Locale.ROOT));
                }
            }
        }

        for (JsonNode cap : capsNode) {
            if (!cap.isObject()) {
                throw new ValidationException("Each capability must be an object.");
            }
            String capName = requireText(cap, "name");
            requireText(cap, "description");
            if (!cap.has("inputSchema") || !cap.get("inputSchema").isObject()) {
                throw new ValidationException("Capability '" + capName + "' must include an 'inputSchema' object.");
            }
            if (!cap.has("outputSchema") || !cap.get("outputSchema").isObject()) {
                throw new ValidationException("Capability '" + capName + "' must include an 'outputSchema' object.");
            }

            if ("agent".equals(type)) {
                if (cap.has("triggerEvent") && !cap.get("triggerEvent").isNull()) {
                    throw new ValidationException("Capability '" + capName + "' on agent plugins must not define 'triggerEvent'.");
                }
            } else {
                requireText(cap, "triggerEvent");
            }

            boolean capSecrets = hasSecrets || hasNonEmptySecrets(cap.get("secrets"));
            boolean idempotent = cap.has("idempotent") && cap.get("idempotent").asBoolean(false);
            if (idempotent && capSecrets) {
                String scope = cap.has("cacheScope") && cap.get("cacheScope").isTextual()
                        ? cap.get("cacheScope").asText()
                        : "";
                if (!"session".equals(scope) && !"global".equals(scope)) {
                    throw new ValidationException("Capability '" + capName + "' is idempotent with secrets and must declare cacheScope ('session' or 'global').");
                }
            }

            if (cap.has("tags") && cap.get("tags").isArray()) {
                for (JsonNode t : cap.get("tags")) {
                    if (t.isTextual() && !t.asText().isBlank()) {
                        tagSet.add(t.asText().trim().toLowerCase(Locale.ROOT));
                    }
                }
            }
            capNames.add(capName);
        }

        List<String> sortedFiles = files.keySet().stream().sorted().toList();
        validateRequires(manifest.get("requires"));
        validateDerivedFrom(manifest.get("derivedFrom"), id);
        String sha256 = sha256Hex(zipBytes);

        return new ValidatedBundle(
                id, type, version, description,
                List.copyOf(tagSet), List.copyOf(capNames),
                manifest, sortedFiles, sha256, zipBytes.length
        );
    }

    public static Optional<String> extractReadme(byte[] zipBytes) {
        if (zipBytes == null || zipBytes.length == 0) {
            return Optional.empty();
        }
        try {
            Map<String, byte[]> raw = readZipSafely(zipBytes);
            Map<String, byte[]> files = normalizeRootFolder(raw);
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                if ("readme.md".equalsIgnoreCase(entry.getKey())) {
                    return Optional.of(new String(entry.getValue(), StandardCharsets.UTF_8));
                }
            }
            return Optional.empty();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static Map<String, byte[]> readZipSafely(byte[] zipBytes) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        long totalUncompressed = 0;
        int entryCount = 0;

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ENTRIES) {
                    throw new ValidationException("Bundle contains too many entries (max " + MAX_ENTRIES + ").");
                }
                String name = sanitizeEntryName(entry.getName());
                if (entry.isDirectory()) {
                    continue;
                }

                ByteArrayOutputStream out = new ByteArrayOutputStream();
                int read;
                while ((read = zis.read(buffer)) != -1) {
                    totalUncompressed += read;
                    if (totalUncompressed > MAX_UNCOMPRESSED_BYTES) {
                        throw new ValidationException("Bundle uncompressed size exceeds 20 MB limit.");
                    }
                    out.write(buffer, 0, read);
                }
                if (entries.put(name, out.toByteArray()) != null) {
                    throw new ValidationException("Duplicate zip entry: " + name);
                }
            }
        } catch (ValidationException e) {
            throw e;
        } catch (IOException e) {
            throw new ValidationException("Corrupted or invalid .zip file.");
        }

        if (entries.isEmpty()) {
            throw new ValidationException("Bundle .zip contains no files.");
        }
        return entries;
    }

    private static String sanitizeEntryName(String raw) {
        if (raw == null || raw.isBlank() || raw.indexOf('\0') >= 0) {
            throw new ValidationException("Invalid zip entry name.");
        }
        String normalized = raw.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.contains("..") || normalized.matches("^[A-Za-z]:.*")) {
            throw new ValidationException("Unsafe path in zip entry: " + raw);
        }
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized;
    }

    private static Map<String, byte[]> normalizeRootFolder(Map<String, byte[]> rawEntries) {
        if (rawEntries.containsKey("plugin.json")) {
            return rawEntries;
        }
        Set<String> topDirs = new HashSet<>();
        for (String path : rawEntries.keySet()) {
            int slash = path.indexOf('/');
            if (slash <= 0) {
                return rawEntries;
            }
            topDirs.add(path.substring(0, slash));
        }
        if (topDirs.size() == 1) {
            String prefix = topDirs.iterator().next() + "/";
            Map<String, byte[]> stripped = new LinkedHashMap<>();
            for (Map.Entry<String, byte[]> entry : rawEntries.entrySet()) {
                stripped.put(entry.getKey().substring(prefix.length()), entry.getValue());
            }
            return stripped;
        }
        return rawEntries;
    }

    private static void validateFiles(Map<String, byte[]> files) {
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            String path = entry.getKey();
            for (String segment : path.split("/")) {
                if (segment.startsWith(".")) {
                    throw new ValidationException("Hidden files are not allowed in bundle: " + path);
                }
            }
            String lower = path.toLowerCase(Locale.ROOT);
            for (String ext : FORBIDDEN_EXTENSIONS) {
                if (lower.endsWith(ext)) {
                    throw new ValidationException("Forbidden file type in bundle: " + path);
                }
            }
            if (isTextLike(lower)) {
                String content = new String(entry.getValue(), StandardCharsets.UTF_8);
                for (Pattern p : SECRET_PATTERNS) {
                    if (p.matcher(content).find()) {
                        throw new ValidationException("Potential literal secret detected in file: " + path);
                    }
                }
            }
        }
    }

    private static boolean isTextLike(String lowerPath) {
        return lowerPath.endsWith(".java") || lowerPath.endsWith(".json") || lowerPath.endsWith(".md")
                || lowerPath.endsWith(".txt") || lowerPath.endsWith(".yaml") || lowerPath.endsWith(".yml")
                || lowerPath.endsWith(".sh") || lowerPath.endsWith(".properties");
    }

    private static void validateToolEntrypoint(List<String> commandParts, Set<String> fileNames) {
        Optional<String> javaArg = commandParts.stream()
                .filter(arg -> arg.endsWith(".java") && !arg.contains(".."))
                .findFirst();
        if (javaArg.isPresent()) {
            String expected = javaArg.get().startsWith("./") ? javaArg.get().substring(2) : javaArg.get();
            if (!fileNames.contains(expected)) {
                throw new ValidationException("Main Java file '" + expected + "' referenced in launch.command not found in bundle.");
            }
        } else {
            boolean anyJava = fileNames.stream().anyMatch(f -> f.endsWith(".java"));
            if (!anyJava) {
                throw new ValidationException("Tool/system plugins must include a .java source file.");
            }
        }
    }

    /**
     * A derivative names the plugin version it was made from: "researcher@1.2.0". It must be
     * another plugin (a new version of one's own plugin is not a derivative); that the original is
     * published is checked when publishing ({@link PluginService}).
     */
    private static void validateDerivedFrom(JsonNode derivedFrom, String id) {
        if (derivedFrom == null || derivedFrom.isNull()) {
            return;
        }
        String s = derivedFrom.isTextual() ? derivedFrom.asText().trim() : "";
        int at = s.lastIndexOf('@');
        String origin = at < 0 ? s : s.substring(0, at), version = at < 0 ? "" : s.substring(at + 1);
        if (!ID_PATTERN.matcher(origin).matches() || !SEMVER_PATTERN.matcher(version).matches()) {
            throw new ValidationException("'derivedFrom' in plugin.json must name the original as \"id@version\", e.g. \"researcher@1.2.0\".");
        }
        if (origin.equals(id)) {
            throw new ValidationException("'derivedFrom' names the plugin itself: a new version of a plugin is not a derivative of it.");
        }
    }

    private static void validateRequires(JsonNode requires) {
        if (requires == null || requires.isNull()) {
            return;
        }
        if (!requires.isObject()) {
            throw new ValidationException("'requires' in plugin.json must be an object with 'platform', 'plugins' and/or 'capabilities'.");
        }
        JsonNode platform = requires.get("platform");
        if (platform != null && !platform.isNull()
                && (!platform.isTextual() || !PLATFORM_PATTERN.matcher(platform.asText().trim()).matches())) {
            throw new ValidationException("'requires.platform' must be the minimum MK8 platform version, e.g. \">=1.0.0\".");
        }
        JsonNode plugins = requires.get("plugins");
        if (plugins != null && !plugins.isNull()) {
            if (!plugins.isArray()) {
                throw new ValidationException("'requires.plugins' must be an array of plugin IDs.");
            }
            for (JsonNode p : plugins) {
                if (!p.isTextual() || !ID_PATTERN.matcher(p.asText().trim()).matches()) {
                    throw new ValidationException("Invalid plugin id in 'requires.plugins': " + p.asText(""));
                }
            }
        }
        JsonNode caps = requires.get("capabilities");
        if (caps != null && !caps.isNull()) {
            if (!caps.isArray()) {
                throw new ValidationException("'requires.capabilities' must be an array of capability names.");
            }
            for (JsonNode c : caps) {
                if (!c.isTextual() || c.asText().isBlank()) {
                    throw new ValidationException("Each item in 'requires.capabilities' must be a non-empty string.");
                }
            }
        }
    }

    private static boolean hasNonEmptySecrets(JsonNode node) {
        if (node == null || node.isNull()) {
            return false;
        }
        if (node.isArray() || node.isObject()) {
            return !node.isEmpty();
        }
        return false;
    }

    private static String requireText(JsonNode obj, String field) {
        JsonNode node = obj.get(field);
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            throw new ValidationException("Missing or empty required field '" + field + "'.");
        }
        return node.asText().trim();
    }
}
