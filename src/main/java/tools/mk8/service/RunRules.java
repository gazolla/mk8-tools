package tools.mk8.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What runs is what was published. A version's SHA-256 covers its files; a command or a JBang
 * directive that reaches outside them when the plugin is built or started (a URL, another Maven
 * repository, a version that moves) would run code nobody can check. The same rules as the MK8
 * platform's Plugins.runProblem, which applies them again when it installs: keep the two in step.
 */
public final class RunRules {

    private RunRules() {}

    private static final Pattern DIRECTIVE = Pattern.compile("(?m)^\\s*//(REPOS|DEPS|SOURCES|FILES|JAVAAGENT|JAVA_OPTIONS|RUNTIME_OPTIONS)\\b(.*)$");
    private static final Pattern MOVING_VERSION = Pattern.compile("(?i)LATEST|RELEASE|.*SNAPSHOT.*|.*[\\[\\](),+$].*");
    private static final Pattern GRAB = Pattern.compile("@(Grab|GrabResolver|Grapes)\\b");

    /** The first broken rule in a bundle (its plugin.json and its source files), null when none is. */
    public static String problem(JsonNode manifest, Map<String, byte[]> files) {
        String p = manifest.has("launch") ? commandProblem(manifest.path("launch").path("command")) : null;
        if (p == null && manifest.path("setup").isObject()) p = commandProblem(manifest.path("setup").path("command"));
        if (p != null) return "plugin.json: " + p;
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            if (!e.getKey().matches("(?i).*\\.(java|jsh|kt|groovy)$")) continue;
            String d = directiveProblem(new String(e.getValue(), StandardCharsets.UTF_8));
            if (d != null) return e.getKey() + ": " + d;
        }
        return null;
    }

    /** A launch or setup command: jbang (or java), then a .java file before any option; no URL. */
    static String commandProblem(JsonNode cmd) {
        if (cmd == null || !cmd.isArray() || cmd.size() < 2) return "a command is [\"jbang\", \"File.java\", …]";
        String exe = cmd.get(0).asText(""), target = cmd.get(1).asText("");
        if (!exe.equals("jbang") && !exe.equals("java")) return "a command runs jbang (or java), not '" + exe + "'";
        if (!target.endsWith(".java") || target.startsWith("-")) return "a command runs a .java file, not '" + target + "'";
        for (JsonNode a : cmd) if (a.asText("").contains("://")) return "a command fetches nothing from the network: " + a.asText();
        return null;
    }

    /** One source file's JBang directives: Maven Central only, fixed versions, nothing from the network. */
    static String directiveProblem(String source) {
        Matcher g = GRAB.matcher(source);
        if (g.find()) return g.group() + " is not allowed: name dependencies with //DEPS, at a fixed version";
        Matcher m = DIRECTIVE.matcher(source);
        while (m.find()) {
            String d = m.group(1), v = m.group(2).strip();
            if (v.contains("://")) return "//" + d + " fetches from the network: " + v;
            switch (d) {
                case "REPOS", "JAVAAGENT" -> { return "//" + d + " is not allowed (dependencies come from Maven Central only)"; }
                case "DEPS" -> {
                    for (String gav : v.split("[\\s,]+")) {
                        if (gav.isEmpty()) continue;
                        String[] parts = gav.split("@", 2)[0].split(":");
                        if (parts.length < 3 || parts[2].isBlank() || MOVING_VERSION.matcher(parts[2]).matches())
                            return "//DEPS needs a fixed version: " + gav;
                    }
                }
                case "SOURCES", "FILES" -> { }                   // local files: the URL check above is the rule
                default -> { if (v.matches("(?i).*-(javaagent|agentpath|agentlib).*")) return "//" + d + " loads no Java agent: " + v; }
            }
        }
        return null;
    }
}
