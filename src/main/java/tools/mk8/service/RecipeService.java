package tools.mk8.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import tools.mk8.db.RegistryRepository;
import tools.mk8.db.Viewer;
import tools.mk8.model.Models.PluginDetail;
import tools.mk8.model.Models.RecipeDetail;
import tools.mk8.model.Models.RecipeSummary;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Recipes: what an MK8 application is made of — which plugins, at which versions — as declarative
 * JSON. The same rules as the MK8 generator (helpers/Recipe.java), plus what only the registry can
 * check: every plugin@version is published here, and the front door is an agent among them.
 *
 * <pre>
 * { "recipe": "kiwi", "version": "1.0.0", "description": "…", "platform": ">=1.0.0",
 *   "plugins": ["vault@1.2.0", "assistant@1.1.0", …], "frontDoor": "assistant" }
 * </pre>
 *
 * A version may carry its manual — README.md, Markdown, published with the recipe (the API takes
 * both as multipart) and, like the recipe, never changed. The recipe JSON stays exactly what the
 * generator reads: the manual is never a field of it.
 *
 * Authorship as for plugins: the first to publish a name owns it; a published version never changes.
 */
public class RecipeService {

    public static final int MAX_BYTES = 64 * 1024;
    public static final int README_MAX_BYTES = 128 * 1024;
    static final Pattern NAME    = Pattern.compile("^[a-z0-9][a-z0-9-]{1,62}$");
    static final Pattern VERSION = Pattern.compile("^\\d+\\.\\d+\\.\\d+(-[0-9A-Za-z.-]+)?$");
    static final Pattern MINIMUM = Pattern.compile("^(>=)?\\s*\\d+\\.\\d+\\.\\d+(-[0-9A-Za-z.-]+)?$");
    static final Set<String> FIELDS = Set.of("recipe", "version", "description", "platform", "plugins", "frontDoor");
    static final int DESCRIPTION_MAX = 500;
    static final int PLUGINS_MAX = 200;

    public record PublishResult(String name, String version, String url) {}

    private final RegistryRepository repository;
    private final ObjectMapper mapper;

    public RecipeService(RegistryRepository repository, ObjectMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    public List<RecipeSummary> search(String query, Viewer viewer) {
        return repository.searchRecipes(query, viewer);
    }

    public Optional<RecipeDetail> find(String name, String version, Viewer viewer) {
        return repository.canSeeRecipe(name, viewer) ? repository.findRecipe(name, version) : Optional.empty();
    }

    /** The recipe at a version, counted as a download (what the generator fetches). */
    public Optional<JsonNode> download(String name, String version, Viewer viewer) {
        Optional<RecipeDetail> d = find(name, version, viewer);
        d.ifPresent(r -> repository.incrementRecipeDownloads(name));
        return d.map(r -> r.version().recipe());
    }

    public PublishResult publish(long authorId, byte[] body) {
        return publish(authorId, body, null);
    }

    /** A recipe and, when {@code readme} is not null, its manual (UTF-8 Markdown). */
    public PublishResult publish(long authorId, byte[] body, byte[] readme) {
        return publish(authorId, body, readme, null);
    }

    /** The same, with a {@code visibility} as in {@link PluginService#listing}. */
    public PublishResult publish(long authorId, byte[] body, byte[] readme, String visibility) {
        String manual = readme == null ? null : manual(readme);
        if (body == null || body.length == 0) throw new BundleValidator.ValidationException("The request body must be the recipe JSON.");
        if (body.length > MAX_BYTES) throw new BundleValidator.ValidationException("A recipe is at most " + MAX_BYTES / 1024 + " KB.");
        JsonNode r;
        try {
            r = mapper.readTree(body);
        } catch (Exception e) {
            throw new BundleValidator.ValidationException("The recipe is not valid JSON.");
        }
        List<String> problems = problems(r);
        if (!problems.isEmpty()) throw new BundleValidator.ValidationException("The recipe is not valid:\n- " + String.join("\n- ", problems));

        String name = r.path("recipe").asText(), version = r.path("version").asText();
        PluginService.requirePublishable(repository, "recipe", name, version, repository.findRecipeAuthorId(name), authorId);
        if (repository.recipeVersionExists(name, version))
            throw new PluginService.ConflictException("Version '" + version + "' already exists for recipe '" + name + "'.");

        PluginService.Listing listing = PluginService.listing(repository, "recipe", name, visibility,
                repository.findRecipeAuthorId(name).isPresent() ? repository.getRecipeVisibility(name) : null, authorId);
        List<String> plugins = new ArrayList<>();
        r.path("plugins").forEach(p -> plugins.add(p.asText()));
        repository.publishRecipeVersion(authorId, name, version, r.path("description").asText().strip(), plugins, r, manual,
                listing.visibility(), listing.orgId());
        return new PublishResult(name, version, "/recipes/" + name);
    }

    /** The manual as text: UTF-8, not empty, not too long. */
    static String manual(byte[] readme) {
        if (readme.length > README_MAX_BYTES)
            throw new BundleValidator.ValidationException("The README.md of a recipe is at most " + README_MAX_BYTES / 1024 + " KB.");
        String text;
        try {
            text = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(readme)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new BundleValidator.ValidationException("The README.md of a recipe must be UTF-8 text.");
        }
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        if (text.isBlank()) throw new BundleValidator.ValidationException("The README.md of a recipe is empty.");
        return text;
    }

    /** Every problem with a recipe, in plain words; empty when it can be published. */
    List<String> problems(JsonNode r) {
        List<String> p = new ArrayList<>();
        if (r == null || !r.isObject()) return List.of("a recipe is a JSON object");
        Set<String> unknown = new TreeSet<>();
        r.fieldNames().forEachRemaining(f -> { if (!FIELDS.contains(f)) unknown.add(f); });
        for (String f : unknown) p.add("unknown field '" + f + "' (a recipe holds only " + String.join(", ", new TreeSet<>(FIELDS)) + ")");
        if (!NAME.matcher(r.path("recipe").asText("")).matches()) p.add("recipe must be a name like 'kiwi' (lowercase letters, digits and '-')");
        if (!VERSION.matcher(r.path("version").asText("")).matches()) p.add("version must be like 1.0.0");
        String d = r.path("description").isTextual() ? r.path("description").asText().strip() : "";
        if (d.isEmpty()) p.add("description is required: what this application is for");
        else if (d.length() > DESCRIPTION_MAX) p.add("description is longer than " + DESCRIPTION_MAX + " characters");
        if (r.has("platform") && !MINIMUM.matcher(r.path("platform").asText("")).matches())
            p.add("platform must be a minimum version, e.g. \">=1.0.0\"");

        Map<String, String> plugins = new LinkedHashMap<>();
        JsonNode list = r.path("plugins");
        if (!list.isArray() || list.isEmpty()) p.add("plugins must list at least one \"id@version\"");
        else if (list.size() > PLUGINS_MAX) p.add("a recipe lists at most " + PLUGINS_MAX + " plugins");
        else {
            Set<String> seen = new HashSet<>();
            for (JsonNode n : list) {
                String s = n.isTextual() ? n.asText() : String.valueOf(n);
                int at = s.lastIndexOf('@');
                String id = at < 0 ? s : s.substring(0, at), v = at < 0 ? "" : s.substring(at + 1);
                if (!n.isTextual() || !NAME.matcher(id).matches() || !VERSION.matcher(v).matches()) {
                    p.add("'" + s + "' is not \"id@version\" (e.g. \"vault@1.0.0\")");
                    continue;
                }
                if (!seen.add(id)) { p.add(id + " is listed twice"); continue; }
                plugins.put(id, v);
            }
        }

        // What only the registry knows: every plugin@version is published here.
        Map<String, String> types = new LinkedHashMap<>();
        for (var e : plugins.entrySet()) {
            Optional<PluginDetail> pd = repository.findPluginDetail(e.getKey(), e.getValue());
            if (pd.isEmpty()) p.add(e.getKey() + "@" + e.getValue() + " is not published on mk8.tools");
            else types.put(e.getKey(), pd.get().type());
        }
        if (r.has("frontDoor")) {
            String door = r.path("frontDoor").asText("");
            if (!plugins.containsKey(door)) p.add("frontDoor '" + door + "' is not one of the recipe's plugins");
            else if (types.containsKey(door) && !"agent".equals(types.get(door)))
                p.add("frontDoor '" + door + "' is a " + types.get(door) + ", not an agent");
        }
        return p;
    }
}
