package tools.mk8.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.commonmark.node.Code;
import org.commonmark.node.Heading;
import org.commonmark.node.Node;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import tools.mk8.model.Models.*;
import tools.mk8.service.SessionService;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side HTML renderer with strict XSS escaping, English default, and Portuguese toggle.
 */
public class HtmlRenderer {

    public enum Lang {
        EN, PT;

        public static Lang parse(String raw) {
            return "pt".equalsIgnoreCase(raw) ? PT : EN;
        }
    }

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter PT_DATE_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter EN_DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter PT_DATETIME_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    private static final Instant BOOT_TIME = Instant.now();
    private static final Instant SITE_UPDATED_AT = loadBuildTimestamp();
    private static final Map<String, String> ASSET_HASHES = new ConcurrentHashMap<>();

    private static Instant loadBuildTimestamp() {
        try (InputStream in = HtmlRenderer.class.getResourceAsStream("/build.properties")) {
            if (in != null) {
                Properties props = new Properties();
                props.load(in);
                String raw = props.getProperty("build.timestamp", "").trim();
                if (!raw.isEmpty() && !raw.startsWith("${")) {
                    return Instant.parse(raw);
                }
            }
        } catch (Exception ignored) {
            // Fall back to process startup timestamp when running unfiltered.
        }
        return BOOT_TIME;
    }

    /** Timestamp of the deployed build (or startup fallback in dev). */
    public static Instant siteUpdatedAt() {
        return SITE_UPDATED_AT;
    }

    private static String timeTag(Instant ts, Lang lang, boolean withTime) {
        if (ts == null) return "";
        DateTimeFormatter fmt = withTime
                ? (lang == Lang.PT ? PT_DATETIME_FMT : EN_DATETIME_FMT)
                : (lang == Lang.PT ? PT_DATE_FMT : DATE_FMT);
        String fallback = fmt.format(ts);
        return "<time datetime=\"" + esc(ts.toString()) + "\" title=\"" + esc(fallback) + "\" data-local-time=\""
                + (withTime ? "datetime" : "date") + "\">" + esc(fallback) + "</time>";
    }

    private static String formatHomeUpdatedMeta(Instant siteUpdated, Instant catalogUpdated, Lang lang) {
        String sitePart = t(lang, "Site updated ", "Site atualizado em ") + timeTag(siteUpdated, lang, true);
        if (catalogUpdated == null) {
            return sitePart;
        }
        return sitePart + " &middot; " + t(lang, "Catalog updated ", "Catálogo atualizado em ") + timeTag(catalogUpdated, lang, true);
    }

    private static String installMetaHtml(Lang lang) {
        String psHash = esc(assetHash("/install/install.ps1"));
        String shHash = esc(assetHash("/install/install.sh"));
        String title = t(lang, "SHA-256 prefix", "Prefixo SHA-256");
        return "<p class=\"hint\" style=\"margin-block: 0.9rem 0;\">"
                + t(lang, "Installers updated ", "Instaladores atualizados em ") + timeTag(SITE_UPDATED_AT, lang, true)
                + " &middot; <code>install.ps1</code> (<code title=\"" + title + "\">" + psHash + "</code>)"
                + " &middot; <code>install.sh</code> (<code title=\"" + title + "\">" + shHash + "</code>)"
                + "</p>";
    }

    /** Short content hash of a classpath static asset so CDN/browser caches bust automatically on deploy. */
    public static String assetHash(String resourcePath) {
        return ASSET_HASHES.computeIfAbsent(resourcePath, p -> {
            try (InputStream in = HtmlRenderer.class.getResourceAsStream(p)) {
                if (in == null) return "1";
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(in.readAllBytes());
                return HexFormat.of().formatHex(digest).substring(0, 10);
            } catch (Exception e) {
                return "1";
            }
        });
    }

    private final ObjectMapper mapper;
    private final boolean enterpriseNavEnabled;
    private static final String COMMANDS_MD_EN = loadClasspathResource("/docs/en/COMMANDS.md");
    private static final String COMMANDS_MD_PT = loadClasspathResource("/docs/pt/COMMANDS.md");
    private static final String USER_MANUAL_MD_EN = loadClasspathResource("/docs/en/USER_MANUAL.md");
    private static final String USER_MANUAL_MD_PT = loadClasspathResource("/docs/pt/USER_MANUAL.md");
    private static final List<org.commonmark.Extension> MD_EXTENSIONS =
            List.of(org.commonmark.ext.gfm.tables.TablesExtension.create());
    private final Parser mdParser = Parser.builder().extensions(MD_EXTENSIONS).build();
    private final org.commonmark.renderer.html.HtmlRenderer mdHtml = org.commonmark.renderer.html.HtmlRenderer.builder()
            .extensions(MD_EXTENSIONS)
            .attributeProviderFactory(ctx -> (node, tagName, attrs) -> {
                if (node instanceof Heading) {
                    String slug = headingSlug(node);
                    if (!slug.isEmpty()) {
                        attrs.put("id", slug);
                    }
                }
            })
            .escapeHtml(true)
            .sanitizeUrls(true)
            .build();

    private static String loadClasspathResource(String path) {
        try (InputStream in = HtmlRenderer.class.getResourceAsStream(path)) {
            if (in == null) return "";
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static String headingSlug(Node heading) {
        StringBuilder sb = new StringBuilder();
        collectHeadingText(heading, sb);
        String lower = sb.toString().trim().toLowerCase(Locale.ROOT);
        String cleaned = lower.replaceAll("[^\\p{L}\\p{N}\\s-]", "");
        return cleaned.replace(' ', '-');
    }

    private static void collectHeadingText(Node node, StringBuilder out) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof Text text) {
                out.append(text.getLiteral());
            } else if (child instanceof Code code) {
                out.append(code.getLiteral());
            } else {
                collectHeadingText(child, out);
            }
        }
    }

    public HtmlRenderer(ObjectMapper mapper) {
        this(mapper, false);
    }

    public HtmlRenderer(ObjectMapper mapper, boolean enterpriseNavEnabled) {
        this.mapper = mapper;
        this.enterpriseNavEnabled = enterpriseNavEnabled;
    }

    public String renderHome(PluginPage recent, SessionService.SessionUser user, Lang lang) {
        return renderHome(recent, null, user, lang);
    }

    public String renderHome(PluginPage recent, Instant latestCatalogUpdate, SessionService.SessionUser user, Lang lang) {
        String body = """
                <section class="hero">
                  <div class="hero-header">
                    <img class="hero-mascot" src="/img/kiwi-hero.jpg" alt="Kiwi mascot" width="84" height="84">
                    <div class="hero-pill">
                      <span>%s</span>
                    </div>
                    <h1>MK8 &amp; Kiwi</h1>
                    <p class="lead">%s</p>
                  </div>

                  <div class="hero-install" aria-label="%s">
                    <div class="tab-list hero-tabs" role="tablist" aria-label="%s">
                      <button id="home-tab-win" class="tab-btn" type="button" role="tab" aria-selected="true" aria-controls="home-panel-win" data-os="windows">Windows (PowerShell)</button>
                      <button id="home-tab-unix" class="tab-btn" type="button" role="tab" aria-selected="false" aria-controls="home-panel-unix" data-os="unix">macOS / Linux (Bash)</button>
                    </div>
                    <div id="home-panel-win" role="tabpanel" aria-labelledby="home-tab-win">
                      <div class="cmd-row">
                        <pre><code id="home-cmd-win">irm https://mk8.tools/install.ps1 | iex</code></pre>
                        <button class="btn btn-primary" type="button" data-copy-target="home-cmd-win" data-status-target="home-copy-status" data-default-label="%s" data-copied-label="%s">%s</button>
                      </div>
                    </div>
                    <div id="home-panel-unix" role="tabpanel" aria-labelledby="home-tab-unix" hidden>
                      <div class="cmd-row">
                        <pre><code id="home-cmd-unix">curl -fsSL https://mk8.tools/install.sh | bash</code></pre>
                        <button class="btn btn-primary" type="button" data-copy-target="home-cmd-unix" data-status-target="home-copy-status" data-default-label="%s" data-copied-label="%s">%s</button>
                      </div>
                    </div>
                    <span id="home-copy-status" class="visually-hidden" aria-live="polite"></span>
                  </div>

                  <div class="actions-row">
                    <a id="hero-install-cta" class="btn btn-primary" href="/install"
                       data-win-label="%s" data-unix-label="%s">%s</a>
                    <a class="btn btn-ghost" href="/plugins">%s</a>
                    <a class="btn btn-ghost" href="/recipes">%s</a>
                    <a class="btn btn-ghost" href="/docs">%s</a>
                  </div>
                  <p class="hero-meta">
                    <span id="hero-os-hint" data-win-hint="%s" data-unix-hint="%s">%s</span>
                    &middot; <a href="/install">%s</a>
                  </p>
                  <p class="hero-meta hero-updated">%s</p>
                </section>

                %s
                """.formatted(
                t(lang, "Apache 2.0 · Java 26+ · Unix Domain Sockets", "Apache 2.0 · Java 26+ · Unix Domain Sockets"),
                t(lang,
                        "<strong>MK8</strong> is an event-driven Java microkernel over Unix Domain Sockets. <strong>Kiwi</strong> is a multi-agent application built on MK8 that runs process-isolated tools and services on your machine.",
                        "O <strong>MK8</strong> é um microkernel orientado a eventos em Java sobre Unix Domain Sockets. O <strong>Kiwi</strong> é uma aplicação multi-agente sobre o MK8 que executa ferramentas e serviços em processos isolados na sua máquina."),
                t(lang, "Quick install", "Instalação rápida"),
                t(lang, "Installer options", "Opções do instalador"),
                t(lang, "Copy", "Copiar"), t(lang, "Copied!", "Copiado!"), t(lang, "Copy", "Copiar"),
                t(lang, "Copy", "Copiar"), t(lang, "Copied!", "Copiado!"), t(lang, "Copy", "Copiar"),
                t(lang, "Install guide (Windows)", "Guia de instalação (Windows)"),
                t(lang, "Install guide (macOS / Linux)", "Guia de instalação (macOS / Linux)"),
                t(lang, "Install guide", "Guia de instalação"),
                t(lang, "Explore plugins →", "Explorar plugins →"),
                t(lang, "Recipes", "Receitas"),
                t(lang, "Architecture", "Arquitetura"),
                t(lang, "Windows 10/11 · JDK 26+, git &amp; JBang", "Windows 10/11 · JDK 26+, git e JBang"),
                t(lang, "macOS / Linux · JDK 26+, git &amp; JBang", "macOS / Linux · JDK 26+, git e JBang"),
                t(lang, "Windows, macOS &amp; Linux · JDK 26+, git &amp; JBang", "Windows, macOS e Linux · JDK 26+, git e JBang"),
                t(lang, "Manual install &amp; checksums", "Instalação manual e checksums"),
                formatHomeUpdatedMeta(SITE_UPDATED_AT, latestCatalogUpdate, lang),
                homeOverviewSections(lang)
        );

        return layout("mk8.tools — MK8 & Kiwi Plugin Registry", "/", user, lang, body);
    }

    private static String homeOverviewSections(Lang lang) {
        if (lang == Lang.PT) {
            return """
                    <section class="home-section" aria-labelledby="deps-heading">
                      <div class="section-head">
                        <span class="section-kicker">01 · Dependências</span>
                        <h2 id="deps-heading">O que o Kiwi usa para rodar</h2>
                        <p class="lead">
                          O runtime roda localmente na sua máquina. Na receita padrão (<code>kiwi</code>), estas são as integrações externas:
                        </p>
                      </div>
                      <div class="deps-grid">
                        <div class="card dep-card">
                          <div class="dep-head">
                            <h3>OpenRouter</h3>
                            <span class="badge badge-accent">Obrigatória</span>
                          </div>
                          <p class="dep-var"><code>OPENROUTER_API_KEY</code></p>
                          <p>Acesso aos modelos de LLM usados pelos agentes na receita padrão. Outros provedores compatíveis com OpenAI ou Ollama local podem ser configurados por plugin.</p>
                          <a class="dep-link" href="https://openrouter.ai/keys" target="_blank" rel="noopener noreferrer">Obter chave no OpenRouter ↗</a>
                        </div>
                        <div class="card dep-card">
                          <div class="dep-head">
                            <h3>Brave Search</h3>
                            <span class="badge">Opcional</span>
                          </div>
                          <p class="dep-var"><code>BRAVE_API_KEY</code></p>
                          <p>Usada pelo plugin <code>tool-search</code> para pesquisas na web. Sem ela, ferramentas locais, arquivos, código e workflows continuam funcionando.</p>
                          <a class="dep-link" href="https://brave.com/search/api/" target="_blank" rel="noopener noreferrer">API do Brave Search ↗</a>
                        </div>
                        <div class="card dep-card">
                          <div class="dep-head">
                            <h3>Telegram</h3>
                            <span class="badge">Opcional</span>
                          </div>
                          <p class="dep-var"><code>TELEGRAM_BOT_TOKEN</code></p>
                          <p>Canal para conversar com o Kiwi fora do terminal, com pareamento por código (<code>/pair</code>). Configurado durante o <code>mk8 onboard</code>.</p>
                          <a class="dep-link" href="https://t.me/BotFather" target="_blank" rel="noopener noreferrer">Criar bot no BotFather ↗</a>
                        </div>
                      </div>
                      <p class="hint" style="margin-block: 0.9rem 0 0;">
                        Requisitos locais: JDK 26+, <code>git</code> e JBang (o instalador confere e instala o que puder). Automação de navegador e PDFs usam Edge/Chrome ou Chromium no onboarding.
                      </p>
                    </section>

                    <section class="home-section" aria-labelledby="control-heading">
                      <div class="card control-panel">
                        <div class="section-head" style="margin-block-end: 1.25rem;">
                          <span class="section-kicker">02 · Comandos</span>
                          <h2 id="control-heading">Todo controle em suas mãos</h2>
                          <p class="lead">
                            Operação da plataforma pela linha de comando, testes sem tela e comandos dentro da conversa no console ou no Telegram.
                          </p>
                        </div>
                        <div class="cmd-groups">
                          <div class="cmd-group">
                            <h3>Plataforma (<code>mk8</code>)</h3>
                            <pre><code>mk8 new kiwi kiwi
mk8 onboard kiwi --check
mk8 start kiwi
mk8 health kiwi
mk8 report kiwi
mk8 inspect kiwi
mk8 stop</code></pre>
                          </div>
                          <div class="cmd-group">
                            <h3>Sem tela (<code>mk8 dev</code>)</h3>
                            <pre><code>mk8 dev kiwi --wait-ready
mk8 dev kiwi --assert-capability chat.respond
mk8 dev kiwi --invoke tool.datetime.now
mk8 dev kiwi --prompt "capital do Peru?"</code></pre>
                          </div>
                          <div class="cmd-group">
                            <h3>Na conversa</h3>
                            <pre><code>/status   /agents   /tools
/invoke tool.weather.get {"city":"Recife"}
/budget   /dashboard open
/pair &lt;código&gt;   /reset</code></pre>
                          </div>
                        </div>
                        <div class="control-cta">
                          <a class="btn btn-primary" href="/commands">Manual completo de comandos →</a>
                          <a class="btn" href="/manual">Manual de uso</a>
                          <a class="btn" href="/interface">Dashboard &amp; Builder</a>
                          <span class="hint">Todos os comandos de <code>mk8</code>, <code>mk8 dev</code>, console, Telegram, demos e testes.</span>
                        </div>
                      </div>
                    </section>

                    <section class="home-section" aria-labelledby="quickstart-heading">
                      <div class="section-head">
                        <span class="section-kicker">03 · Fluxo manual</span>
                        <h2 id="quickstart-heading">Passo a passo sem o instalador</h2>
                        <p class="lead">
                          Com JDK 26+, <code>git</code> e JBang já instalados, você também pode clonar o repositório e montar o Kiwi manualmente.
                        </p>
                      </div>
                      <div class="arch-stack">
                        <div class="layer-card">
                          <h3>1. Clonar o MK8</h3>
                          <p>Baixe o núcleo do microkernel.</p>
                          <pre><code>git clone https://github.com/gazolla/MK8.git
cd MK8</code></pre>
                        </div>
                        <div class="layer-card">
                          <h3>2. Montar e iniciar o Kiwi</h3>
                          <p>Baixa e valida o SHA-256 dos plugins da receita <code>kiwi</code> antes de criar <code>projects/kiwi</code>.</p>
                          <pre><code>jbang mk8 new kiwi kiwi
jbang mk8 start kiwi</code></pre>
                        </div>
                        <div class="layer-card">
                          <h3>3. Configurar dependências</h3>
                          <p>Define chaves, variáveis de plugins, Telegram, Vault em <code>~/.kiwi/</code> e navegador.</p>
                          <pre><code>jbang mk8 onboard kiwi
jbang mk8 onboard kiwi --check</code></pre>
                        </div>
                      </div>
                    </section>

                    <section class="home-section" aria-labelledby="recipes-limits-heading">
                      <h2 id="recipes-limits-heading" class="visually-hidden">Receitas e limitações atuais</h2>
                      <div class="two-col">
                        <div class="card">
                          <span class="section-kicker">04 · Receitas &amp; Plugins</span>
                          <h3>Receitas e customização em uso</h3>
                          <p>
                            Uma <a href="/recipes">receita</a> define uma lista versionada de plugins do MK8 e do Kiwi. Você pode usar a receita padrão (<code>kiwi</code>), escolher outra do catálogo ou montar a sua.
                          </p>
                          <p style="margin-block-end: 0;">
                            Durante o uso, o Kiwi pode buscar e instalar plugins do registro, conectar servidores MCP ou gerar novas ferramentas — sempre com compilação, testes isolados e aprovação explícita do dono.
                          </p>
                        </div>
                        <div class="card">
                          <span class="section-kicker">05 · Limitações atuais</span>
                          <h3>O que considerar antes de instalar</h3>
                          <ul class="compact-list">
                            <li><strong>Um processo por plugin:</strong> cada plugin roda em um processo Java 26+ / JBang separado sobre Unix Domain Sockets. O primeiro boot baixa e compila dependências Maven e usa mais RAM que um binário único.</li>
                            <li><strong>Execução local, modelos remotos:</strong> arquivos, Vault e rotinas ficam na sua máquina; na configuração padrão o raciocínio exige internet para acessar os provedores de LLM.</li>
                            <li><strong>Em evolução contínua:</strong> receitas padrão, plugins e interfaces internas ainda recebem mudanças frequentes.</li>
                          </ul>
                        </div>
                      </div>
                    </section>
                    """;
        }
        return """
                <section class="home-section" aria-labelledby="deps-heading">
                  <div class="section-head">
                    <span class="section-kicker">01 · Dependencies</span>
                    <h2 id="deps-heading">What Kiwi needs to run</h2>
                    <p class="lead">
                      The runtime executes locally on your machine. The default <code>kiwi</code> recipe uses these external integrations:
                    </p>
                  </div>
                  <div class="deps-grid">
                    <div class="card dep-card">
                      <div class="dep-head">
                        <h3>OpenRouter</h3>
                        <span class="badge badge-accent">Required</span>
                      </div>
                      <p class="dep-var"><code>OPENROUTER_API_KEY</code></p>
                      <p>Provides access to the LLM models used by agents in the default recipe. Other OpenAI-compatible providers or local Ollama can be configured per plugin.</p>
                      <a class="dep-link" href="https://openrouter.ai/keys" target="_blank" rel="noopener noreferrer">Get an OpenRouter key ↗</a>
                    </div>
                    <div class="card dep-card">
                      <div class="dep-head">
                        <h3>Brave Search</h3>
                        <span class="badge">Optional</span>
                      </div>
                      <p class="dep-var"><code>BRAVE_API_KEY</code></p>
                      <p>Used by <code>tool-search</code> for web queries. Without it, local tools, files, code execution, and workflows continue to operate normally.</p>
                      <a class="dep-link" href="https://brave.com/search/api/" target="_blank" rel="noopener noreferrer">Brave Search API ↗</a>
                    </div>
                    <div class="card dep-card">
                      <div class="dep-head">
                        <h3>Telegram</h3>
                        <span class="badge">Optional</span>
                      </div>
                      <p class="dep-var"><code>TELEGRAM_BOT_TOKEN</code></p>
                      <p>Channel to talk to Kiwi outside the terminal, linked via pairing code (<code>/pair</code>). Configured during <code>mk8 onboard</code>.</p>
                      <a class="dep-link" href="https://t.me/BotFather" target="_blank" rel="noopener noreferrer">Create a bot with BotFather ↗</a>
                    </div>
                  </div>
                  <p class="hint" style="margin-block: 0.9rem 0 0;">
                    Local prerequisites: JDK 26+, <code>git</code>, and JBang (the installer checks and installs what it can). Browser automation and PDFs use Edge/Chrome or Chromium during onboarding.
                  </p>
                </section>

                <section class="home-section" aria-labelledby="control-heading">
                  <div class="card control-panel">
                    <div class="section-head" style="margin-block-end: 1.25rem;">
                      <span class="section-kicker">02 · Commands</span>
                      <h2 id="control-heading">All control in your hands</h2>
                      <p class="lead">
                        CLI commands to operate the platform, headless testing, and slash commands inside the console or Telegram.
                      </p>
                    </div>
                    <div class="cmd-groups">
                      <div class="cmd-group">
                        <h3>Platform (<code>mk8</code>)</h3>
                        <pre><code>mk8 new kiwi kiwi
mk8 onboard kiwi --check
mk8 start kiwi
mk8 health kiwi
mk8 report kiwi
mk8 inspect kiwi
mk8 stop</code></pre>
                      </div>
                      <div class="cmd-group">
                        <h3>Headless (<code>mk8 dev</code>)</h3>
                        <pre><code>mk8 dev kiwi --wait-ready
mk8 dev kiwi --assert-capability chat.respond
mk8 dev kiwi --invoke tool.datetime.now
mk8 dev kiwi --prompt "capital of Peru?"</code></pre>
                      </div>
                      <div class="cmd-group">
                        <h3>In conversation</h3>
                        <pre><code>/status   /agents   /tools
/invoke tool.weather.get {"city":"Recife"}
/budget   /dashboard open
/pair &lt;code&gt;   /reset</code></pre>
                      </div>
                    </div>
                    <div class="control-cta">
                      <a class="btn btn-primary" href="/commands">Full Command Manual →</a>
                      <a class="btn" href="/manual">User Manual</a>
                      <a class="btn" href="/interface">Dashboard &amp; Builder</a>
                      <span class="hint">Every <code>mk8</code>, <code>mk8 dev</code>, console, Telegram, demo, and test command.</span>
                    </div>
                  </div>
                </section>

                <section class="home-section" aria-labelledby="quickstart-heading">
                  <div class="section-head">
                    <span class="section-kicker">03 · Manual flow</span>
                    <h2 id="quickstart-heading">Step-by-step without the installer</h2>
                    <p class="lead">
                      With JDK 26+, <code>git</code>, and JBang already installed, you can clone the repository and assemble Kiwi manually.
                    </p>
                  </div>
                  <div class="arch-stack">
                    <div class="layer-card">
                      <h3>1. Clone MK8</h3>
                      <p>Get the microkernel repository.</p>
                      <pre><code>git clone https://github.com/gazolla/MK8.git
cd MK8</code></pre>
                    </div>
                    <div class="layer-card">
                      <h3>2. Assemble &amp; start Kiwi</h3>
                      <p>Downloads and SHA-256 verifies plugins from the <code>kiwi</code> recipe before creating <code>projects/kiwi</code>.</p>
                      <pre><code>jbang mk8 new kiwi kiwi
jbang mk8 start kiwi</code></pre>
                    </div>
                    <div class="layer-card">
                      <h3>3. Configure dependencies</h3>
                      <p>Sets API keys, plugin variables, Telegram, encrypted Vault in <code>~/.kiwi/</code>, and browser setup.</p>
                      <pre><code>jbang mk8 onboard kiwi
jbang mk8 onboard kiwi --check</code></pre>
                    </div>
                  </div>
                </section>

                <section class="home-section" aria-labelledby="recipes-limits-heading">
                  <h2 id="recipes-limits-heading" class="visually-hidden">Recipes and current limitations</h2>
                  <div class="two-col">
                    <div class="card">
                      <span class="section-kicker">04 · Recipes &amp; Plugins</span>
                      <h3>Recipes and runtime customization</h3>
                      <p>
                        A <a href="/recipes">recipe</a> defines a versioned set of MK8 and Kiwi plugins. You can start from the default <code>kiwi</code> recipe, pick another from the catalog, or assemble your own.
                      </p>
                      <p style="margin-block-end: 0;">
                        During use, Kiwi can search and install plugins from the registry, connect MCP servers, or generate new tools—backed by isolated builds, tests, and explicit owner approval.
                      </p>
                    </div>
                    <div class="card">
                      <span class="section-kicker">05 · Current limitations</span>
                      <h3>What to keep in mind before installing</h3>
                      <ul class="compact-list">
                        <li><strong>One process per plugin:</strong> each plugin runs in its own Java 26+ / JBang OS process over Unix Domain Sockets. The first launch downloads and compiles Maven dependencies and uses more RAM than a single binary.</li>
                        <li><strong>Local execution, remote models:</strong> files, Vault, and scheduled tasks stay on your machine; default reasoning requires internet access to remote LLM providers.</li>
                        <li><strong>Active development:</strong> default recipes, plugins, and internal interfaces still change frequently.</li>
                      </ul>
                    </div>
                  </div>
                </section>
                """;
    }

    public String renderCommands(SessionService.SessionUser user, Lang lang) {
        return renderDocPage(
                user, lang, "/commands",
                t(lang, "Commands — mk8.tools", "Comandos — mk8.tools"),
                t(lang, "All control in your hands", "Todo controle em suas mãos"),
                t(lang,
                        "Reference for every command in the MK8 ecosystem: CLI, headless dev mode, console, Telegram, demos, plugins, and tests.",
                        "Referência de todos os comandos do ecossistema MK8: CLI, modo dev sem tela, console, Telegram, demos, plugins e testes."),
                lang == Lang.PT ? COMMANDS_MD_PT : COMMANDS_MD_EN,
                "COMMANDS.md"
        );
    }

    public String renderManual(SessionService.SessionUser user, Lang lang) {
        return renderDocPage(
                user, lang, "/manual",
                t(lang, "User Manual — mk8.tools", "Manual de Uso — mk8.tools"),
                t(lang, "MK8 &amp; Kiwi User Manual", "Manual de Uso do MK8 &amp; Kiwi"),
                t(lang,
                        "Day-to-day operation of MK8 and Kiwi: installation, workspace, Vault secrets, approvals, budget, MCP servers, LLM providers, and troubleshooting.",
                        "Uso diário do MK8 e do Kiwi: instalação, workspace, segredos no Vault, aprovações, orçamento, servidores MCP, provedores de LLM e solução de problemas."),
                lang == Lang.PT ? USER_MANUAL_MD_PT : USER_MANUAL_MD_EN,
                "USER_MANUAL.md"
        );
    }

    public String renderInterface(SessionService.SessionUser user, Lang lang) {
        String body = lang == Lang.PT ? interfacePt() : interfaceEn();
        return layout(t(lang, "Dashboard & MK8Builder — mk8.tools", "Dashboard & MK8Builder — mk8.tools"), "/interface", user, lang, body);
    }

    private static String interfacePt() {
        return """
                <article>
                  <div class="page-banner" style="justify-content: space-between;">
                    <div style="display:flex; align-items:center; gap:1rem; flex: 1 1 22rem; min-width: 0;">
                      <img class="page-mascot" src="/img/kiwi-docs.jpg" alt="Kiwi mascot" width="80" height="80" loading="lazy">
                      <div style="flex: 1 1 16rem; min-width: 0;">
                        <h1>Dashboard &amp; MK8Builder</h1>
                        <p class="lead" style="margin:0;">
                          Duas interfaces locais incluídas no ecossistema: o <strong>Dashboard</strong> web para acompanhar o Kiwi em execução e o <strong>MK8Builder</strong> desktop para inspecionar e configurar a aplicação.
                        </p>
                      </div>
                    </div>
                    <div class="actions-row" style="margin:0;">
                      <a class="btn" href="#dashboard">Dashboard</a>
                      <a class="btn" href="#builder">MK8Builder</a>
                    </div>
                  </div>

                  <section id="dashboard" class="home-section" aria-labelledby="dashboard-heading">
                    <div class="section-head">
                      <span class="section-kicker">01 · Operação ao vivo</span>
                      <h2 id="dashboard-heading">Dashboard do Kiwi</h2>
                      <p class="lead">
                        Interface web servida localmente pelo plugin <code>dashboard</code> em <code>http://127.0.0.1:8080</code>. Abra pelo console com <code>/dashboard open</code>.
                      </p>
                    </div>

                    <div class="card" style="margin-block-end: 1.25rem;">
                      <ul class="compact-list">
                        <li><strong>Overview:</strong> indicadores (plugins, agentes ativos, missões, eventos, latência, erros), topologia de fluxo sobre o UDS Bus (clicar em um nó filtra os eventos), stream de eventos com busca, gráficos de throughput e latência, e quadro de Workflows DAG.</li>
                        <li><strong>Traces:</strong> linha do tempo (waterfall) dos spans de cada execução, mostrando chamadas de capacidades, leitura de blackboard e uso de LLM.</li>
                        <li><strong>Logs, Blackboard e Diagnostics:</strong> logs em tempo real, estado compartilhado do blackboard e tabelas de diagnóstico.</li>
                        <li><strong>Acesso:</strong> em <code>127.0.0.1</code> valida <code>Host</code>/<code>Origin</code>; fora de loopback (ou com <code>MK8_DASHBOARD_AUTH=required</code>) exige token efêmero gerado a cada boot.</li>
                      </ul>
                    </div>

                    <div class="shots-stack">
                      <figure class="shot-figure">
                        <a href="/img/dashboard-overview.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/dashboard-overview.png" alt="Dashboard do Kiwi — aba Overview com topologia UDS Bus, Event Stream e gráficos de throughput e latência" width="1440" height="900" loading="lazy">
                        </a>
                        <figcaption><strong>Overview (topo):</strong> KPIs, topologia de fluxo sobre o UDS Bus com 37 plugins, Event Stream ao vivo e gráficos de throughput e latência.</figcaption>
                      </figure>

                      <figure class="shot-figure">
                        <a href="/img/dashboard-workflows.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/dashboard-workflows.png" alt="Dashboard do Kiwi — lista de agentes, plugins com contadores e Workflows DAG" width="1440" height="900" loading="lazy">
                        </a>
                        <figcaption><strong>Overview (agentes e workflows):</strong> agentes com modelos e contagem de chamadas, plugins ativos e quadro de Workflows DAG recentes.</figcaption>
                      </figure>

                      <figure class="shot-figure">
                        <a href="/img/dashboard-traces.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/dashboard-traces.png" alt="Dashboard do Kiwi — aba Traces com waterfall de spans" width="1440" height="900" loading="lazy">
                        </a>
                        <figcaption><strong>Traces:</strong> lista de traces e waterfall completo dos spans (<code>blackboard.read</code>, <code>capability.invoke</code>, <code>llm.usage</code>, ferramentas).</figcaption>
                      </figure>
                    </div>
                  </section>

                  <section id="builder" class="home-section" aria-labelledby="builder-heading">
                    <div class="section-head">
                      <span class="section-kicker">02 · Configuração e mapa</span>
                      <h2 id="builder-heading">MK8Builder</h2>
                      <p class="lead">
                        Janela gráfica desktop em JavaFX aberta com <code>mk8 builder kiwi</code> (ou <code>jbang mk8 builder kiwi</code>). Funciona com a aplicação rodando ou parada.
                      </p>
                    </div>

                    <div class="card" style="margin-block-end: 1.25rem;">
                      <ul class="compact-list">
                        <li><strong>Mapa:</strong> mostra todos os plugins agrupados por tipo (<code>Agents</code>, <code>System</code>, <code>Tools</code>) com status (<code>ready</code> ou <code>needs a key</code>); clicar em um plugin exibe suas dependências.</li>
                        <li><strong>Agentes, System e Tools:</strong> edita modelo principal, modelos reserva, limite de tokens, prompts (com comparação contra o original do autor e botão para restaurar) e opções validadas com o README ao lado.</li>
                        <li><strong>Instalar:</strong> busca, instala, atualiza e remove plugins direto do <code>mk8.tools</code> (com a aplicação parada), compilando e testando em cópia isolada antes de aplicar.</li>
                        <li><strong>Chaves:</strong> mostra onde cada variável está definida (<code>.env</code>, Vault ou sistema), permite salvar/testar e nunca exibe o valor armazenado.</li>
                      </ul>
                    </div>

                    <div class="shots-stack">
                      <figure class="shot-figure">
                        <a href="/img/builder-map.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/builder-map.png" alt="MK8Builder — aba Map mostrando 40 plugins agrupados em Agents, System e Tools" width="1280" height="820" loading="lazy">
                        </a>
                        <figcaption><strong>Map:</strong> visão dos plugins instalados agrupados por categoria, versão e situação das chaves necessárias.</figcaption>
                      </figure>

                      <figure class="shot-figure">
                        <a href="/img/builder-agents.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/builder-agents.png" alt="MK8Builder — aba Agents com configuração de modelo, fallbacks, limite de tokens e prompt" width="1280" height="820" loading="lazy">
                        </a>
                        <figcaption><strong>Agents:</strong> edição de modelo, modelos reserva, limite de tokens, prompt e inspeção de capacidades e dependências do agente.</figcaption>
                      </figure>

                      <figure class="shot-figure">
                        <a href="/img/builder-keys.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/builder-keys.png" alt="MK8Builder — aba Keys listando variáveis, origem e plugins dependentes sem exibir valores" width="1280" height="820" loading="lazy">
                        </a>
                        <figcaption><strong>Keys:</strong> tabela de chaves e variáveis indicando onde cada uma está configurada e quais plugins a utilizam — sem nunca exibir o valor.</figcaption>
                      </figure>
                    </div>
                  </section>

                  <p class="hint">
                    Clique em qualquer imagem para abrir em tamanho real. Veja também o <a href="/commands">Manual de Comandos</a> e o <a href="/manual">Manual de Uso</a>.
                  </p>
                </article>
                """;
    }

    private static String interfaceEn() {
        return """
                <article>
                  <div class="page-banner" style="justify-content: space-between;">
                    <div style="display:flex; align-items:center; gap:1rem; flex: 1 1 22rem; min-width: 0;">
                      <img class="page-mascot" src="/img/kiwi-docs.jpg" alt="Kiwi mascot" width="80" height="80" loading="lazy">
                      <div style="flex: 1 1 16rem; min-width: 0;">
                        <h1>Dashboard &amp; MK8Builder</h1>
                        <p class="lead" style="margin:0;">
                          Two local interfaces shipped with the ecosystem: the web <strong>Dashboard</strong> for live telemetry and the desktop <strong>MK8Builder</strong> to inspect and configure an application.
                        </p>
                      </div>
                    </div>
                    <div class="actions-row" style="margin:0;">
                      <a class="btn" href="#dashboard">Dashboard</a>
                      <a class="btn" href="#builder">MK8Builder</a>
                    </div>
                  </div>

                  <section id="dashboard" class="home-section" aria-labelledby="dashboard-heading">
                    <div class="section-head">
                      <span class="section-kicker">01 · Live operation</span>
                      <h2 id="dashboard-heading">Kiwi Dashboard</h2>
                      <p class="lead">
                        Local web interface served by the <code>dashboard</code> plugin at <code>http://127.0.0.1:8080</code>. Open it from the console with <code>/dashboard open</code>.
                      </p>
                    </div>

                    <div class="card" style="margin-block-end: 1.25rem;">
                      <ul class="compact-list">
                        <li><strong>Overview:</strong> KPI bar (plugins, active agents, missions, events, latency, errors), interactive UDS Bus topology (clicking a node filters events), searchable event stream, throughput and latency charts, and a Workflows DAG board.</li>
                        <li><strong>Traces:</strong> span waterfall timeline per request showing capability invocations, blackboard reads, and LLM usage.</li>
                        <li><strong>Logs, Blackboard &amp; Diagnostics:</strong> live logs, shared blackboard state, and diagnostic summaries.</li>
                        <li><strong>Access control:</strong> validates <code>Host</code>/<code>Origin</code> on loopback; binding beyond <code>127.0.0.1</code> (or setting <code>MK8_DASHBOARD_AUTH=required</code>) enforces an ephemeral per-boot token.</li>
                      </ul>
                    </div>

                    <div class="shots-stack">
                      <figure class="shot-figure">
                        <a href="/img/dashboard-overview.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/dashboard-overview.png" alt="Kiwi Dashboard — Overview tab with UDS Bus topology, Event Stream, and throughput/latency charts" width="1440" height="900" loading="lazy">
                        </a>
                        <figcaption><strong>Overview (top):</strong> KPIs, UDS Bus flow topology across 37 plugins, live Event Stream, and throughput/latency charts.</figcaption>
                      </figure>

                      <figure class="shot-figure">
                        <a href="/img/dashboard-workflows.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/dashboard-workflows.png" alt="Kiwi Dashboard — agents, plugin call counters, and Workflows DAG board" width="1440" height="900" loading="lazy">
                        </a>
                        <figcaption><strong>Overview (agents &amp; workflows):</strong> agent cards with models and call counts, plugin counters, and recent Workflows DAG cards.</figcaption>
                      </figure>

                      <figure class="shot-figure">
                        <a href="/img/dashboard-traces.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/dashboard-traces.png" alt="Kiwi Dashboard — Traces tab with span waterfall" width="1440" height="900" loading="lazy">
                        </a>
                        <figcaption><strong>Traces:</strong> trace list and span waterfall (<code>blackboard.read</code>, <code>capability.invoke</code>, <code>llm.usage</code>, and tool calls).</figcaption>
                      </figure>
                    </div>
                  </section>

                  <section id="builder" class="home-section" aria-labelledby="builder-heading">
                    <div class="section-head">
                      <span class="section-kicker">02 · Configuration &amp; map</span>
                      <h2 id="builder-heading">MK8Builder</h2>
                      <p class="lead">
                        JavaFX desktop window launched with <code>mk8 builder kiwi</code> (or <code>jbang mk8 builder kiwi</code>). Works whether Kiwi is running or stopped.
                      </p>
                    </div>

                    <div class="card" style="margin-block-end: 1.25rem;">
                      <ul class="compact-list">
                        <li><strong>Map:</strong> displays every plugin grouped by type (<code>Agents</code>, <code>System</code>, <code>Tools</code>) with readiness status (<code>ready</code> or <code>needs a key</code>); clicking a box shows its dependencies.</li>
                        <li><strong>Agents, System &amp; Tools:</strong> edit primary model, fallback models, token limits, prompts (with diff against the author's original and restore), and validated options alongside the plugin README.</li>
                        <li><strong>Install:</strong> search, install, update, and remove plugins directly from <code>mk8.tools</code> (when the app is stopped), compiling and testing in an isolated copy before applying.</li>
                        <li><strong>Keys:</strong> shows where each variable lives (<code>.env</code>, Vault, or system env), allows saving and testing, and never displays stored values.</li>
                      </ul>
                    </div>

                    <div class="shots-stack">
                      <figure class="shot-figure">
                        <a href="/img/builder-map.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/builder-map.png" alt="MK8Builder — Map tab showing 40 plugins grouped into Agents, System, and Tools" width="1280" height="820" loading="lazy">
                        </a>
                        <figcaption><strong>Map:</strong> installed plugins grouped by category, version, and key readiness.</figcaption>
                      </figure>

                      <figure class="shot-figure">
                        <a href="/img/builder-agents.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/builder-agents.png" alt="MK8Builder — Agents tab showing model, fallback models, token limit, and prompt settings" width="1280" height="820" loading="lazy">
                        </a>
                        <figcaption><strong>Agents:</strong> model, fallback models, token limit, prompt selector, and capability/dependency details.</figcaption>
                      </figure>

                      <figure class="shot-figure">
                        <a href="/img/builder-keys.png" target="_blank" rel="noopener noreferrer">
                          <img src="/img/builder-keys.png" alt="MK8Builder — Keys tab listing variables, storage location, and dependent plugins without showing values" width="1280" height="820" loading="lazy">
                        </a>
                        <figcaption><strong>Keys:</strong> variables table showing storage location and dependent plugins without ever exposing secret values.</figcaption>
                      </figure>
                    </div>
                  </section>

                  <p class="hint">
                    Click any screenshot to open full size. See also the <a href="/commands">Command Manual</a> and <a href="/manual">User Manual</a>.
                  </p>
                </article>
                """;
    }

    private String renderDocPage(
            SessionService.SessionUser user,
            Lang lang,
            String activePath,
            String pageTitle,
            String heading,
            String subtitle,
            String rawMarkdown,
            String githubFile
    ) {
        String ghDir = lang == Lang.PT ? "pt" : "en";
        String ghDocsBase = "https://github.com/gazolla/MK8/blob/main/docs/" + ghDir + "/";
        String normalized = rawMarkdown
                .replace("](../pt/COMMANDS.md)", "](/lang/pt)")
                .replace("](../en/COMMANDS.md)", "](/lang/en)")
                .replace("](../pt/USER_MANUAL.md)", "](/lang/pt)")
                .replace("](../en/USER_MANUAL.md)", "](/lang/en)")
                .replace("](COMMANDS.md", "](/commands")
                .replace("](USER_MANUAL.md", "](/manual")
                .replace("](PLUGIN_MANUAL.md", "](" + ghDocsBase + "PLUGIN_MANUAL.md")
                .replace("](PROMPTS.md", "](" + ghDocsBase + "PROMPTS.md")
                .replace("](CAPABILITY_MAP.md", "](" + ghDocsBase + "CAPABILITY_MAP.md")
                .replace("](CREATE_INTERCEPTOR.md", "](" + ghDocsBase + "CREATE_INTERCEPTOR.md")
                .replace("](../../launcher/README.md)", "](https://github.com/gazolla/MK8/blob/main/launcher/README.md)");

        String body = """
                <article>
                  <div class="page-banner" style="justify-content: space-between;">
                    <div style="display:flex; align-items:center; gap:1rem; flex: 1 1 22rem; min-width: 0;">
                      <img class="page-mascot" src="/img/kiwi-docs.jpg" alt="Kiwi mascot reading manual" width="80" height="80" loading="lazy">
                      <div style="flex: 1 1 16rem; min-width: 0;">
                        <h1>%s</h1>
                        <p class="lead" style="margin:0;">%s</p>
                      </div>
                    </div>
                    <div class="actions-row" style="margin:0;">
                      <a class="btn" href="%s" target="_blank" rel="noopener noreferrer">%s</a>
                    </div>
                  </div>
                  <div class="card markdown-body commands-doc">
                    %s
                  </div>
                </article>
                """.formatted(
                heading,
                subtitle,
                ghDocsBase + githubFile,
                t(lang, "View on GitHub ↗", "Ver no GitHub ↗"),
                renderMarkdown(normalized)
        );
        return layout(pageTitle, activePath, user, lang, body);
    }

    public String renderInstall(SessionService.SessionUser user, Lang lang) {
        String body = (lang == Lang.PT ? installPt() : installEn()).replace("__MK8_INSTALL_META__", installMetaHtml(lang));
        return layout(t(lang, "Install & Quickstart — mk8.tools", "Instalação & Quickstart — mk8.tools"), "/install", user, lang, body);
    }

    public String renderDocs(SessionService.SessionUser user, Lang lang) {
        String body = lang == Lang.PT ? docsPt() : docsEn();
        return layout(t(lang, "Architecture & Docs — mk8.tools", "Arquitetura & Docs — mk8.tools"), "/docs", user, lang, body);
    }

    public String renderTerms(SessionService.SessionUser user, Lang lang) {
        String body = lang == Lang.PT ? termsPt() : termsEn();
        return layout(t(lang, "Terms of Use — mk8.tools", "Termos de Uso — mk8.tools"), "/terms", user, lang, body);
    }

    public String renderPrivacy(SessionService.SessionUser user, Lang lang) {
        String body = lang == Lang.PT ? privacyPt() : privacyEn();
        return layout(t(lang, "Privacy Policy — mk8.tools", "Política de Privacidade — mk8.tools"), "/privacy", user, lang, body);
    }

    public String renderSecurity(SessionService.SessionUser user, Lang lang) {
        String body = lang == Lang.PT ? securityPt() : securityEn();
        return layout(t(lang, "Security & Takedown — mk8.tools", "Segurança & Remoção — mk8.tools"), "/security", user, lang, body);
    }

    public record AboutProfile(
            String login,
            String name,
            String bio,
            String location,
            String avatarUrl,
            String profileUrl,
            int publicRepos
    ) {}

    public String renderAbout(AboutProfile profile, SessionService.SessionUser user, Lang lang) {
        String body = """
                <article>
                  <div class="page-banner">
                    <img class="page-mascot" src="/img/kiwi-about.jpg" alt="Kiwi mascot with headphones and coffee" width="80" height="80" loading="lazy">
                    <div>
                      <h1>%s</h1>
                      <p class="lead" style="margin:0;">%s</p>
                    </div>
                  </div>
                  <div class="card" style="margin-block-end: 1.5rem;">
                    <div class="page-banner" style="margin-block-end: 0.75rem;">
                      <img class="page-mascot" src="%s" alt="%s" width="80" height="80" style="border-radius: 999px;" loading="lazy">
                      <div>
                        <h2 style="margin-block-end: 0.2rem;">%s</h2>
                        <p class="hint" style="margin: 0;">@%s &middot; %s &middot; %d %s</p>
                      </div>
                    </div>
                    %s
                    <div class="actions-row">
                      <a class="btn btn-primary" href="%s" rel="noopener noreferrer">GitHub (@%s)</a>
                      <a class="btn" href="https://github.com/gazolla/MK8" rel="noopener noreferrer">gazolla/MK8</a>
                      <a class="btn" href="https://github.com/gazolla/mk8-tools" rel="noopener noreferrer">gazolla/mk8-tools</a>
                    </div>
                  </div>

                  <h2>%s</h2>
                  <div class="grid">
                    <div class="card">
                      <h3>MK8</h3>
                      <p>%s</p>
                    </div>
                    <div class="card">
                      <h3>Kiwi</h3>
                      <p>%s</p>
                    </div>
                    <div class="card">
                      <h3>mk8.tools</h3>
                      <p>%s</p>
                    </div>
                  </div>
                </article>
                """.formatted(
                t(lang, "About", "Sobre"),
                t(lang, "People &amp; architecture behind MK8, Kiwi, and mk8.tools.", "Autoria e ecossistema por trás do MK8, Kiwi e mk8.tools."),
                esc(profile.avatarUrl()),
                esc(profile.name()),
                esc(profile.name()),
                esc(profile.login()),
                esc(profile.location() == null || profile.location().isBlank() ? "Brasília, Brazil" : profile.location()),
                profile.publicRepos(),
                t(lang, "public repositories", "repositórios públicos"),
                aboutBioHtml(lang),
                esc(profile.profileUrl()),
                esc(profile.login()),
                t(lang, "Project Structure", "Estrutura dos Projetos"),
                t(lang,
                        "Structural event-driven microkernel layer in Java 26+ over Unix Domain Sockets, with an interceptor chain and plugin SDK.",
                        "Camada estrutural de microkernel orientado a eventos em Java 26+ sobre Unix Domain Sockets, com cadeia de interceptors e SDK de plugins."),
                t(lang,
                        "Multi-agent application built on top of MK8, combining OS-level tools, persistent system services, and remote LLM providers.",
                        "Aplicação multi-agente construída sobre o MK8, combinando ferramentas no sistema operacional, serviços persistentes e provedores remotos de LLM."),
                t(lang,
                        "Documentation portal and plugin registry where creators publish bundles and Kiwi instances discover and verify checksums.",
                        "Portal de documentação e registry de plugins onde criadores publicam pacotes e instâncias Kiwi descobrem e verificam checksums.")
        );
        return layout(t(lang, "About — mk8.tools", "Sobre — mk8.tools"), "/about", user, lang, body);
    }

    private static String aboutBioHtml(Lang lang) {
        if (lang == Lang.PT) {
            return """
                    <p>
                      Engenheiro de software e arquiteto backend residente em Brasília cuja trajetória é guiada pela curiosidade de
                      entender e construir sistemas desde a base, passou pelo Windows em Delphi, pelo Java, pelo iPhone e pelo Mac.
                      Em 2024 ele volta ao Java com foco em desenvolvimento com LLMs e mais recentemente com agentes de IA.
                    </p>
                    <p>
                      Fora do terminal, essa mesma mentalidade continua no mundo físico: ele projeta sua própria automação residencial
                      local-first com Home Assistant e Zigbee e testa modelos de linguagem rodando localmente em casa. Entre uma
                      palestra no SouJava Brasília e outra, equilibra o código com treinos de musculação, leituras de filosofia e
                      economia, filmes clássicos de ficção científica e viagens com a família.
                    </p>
                    <p>
                      Criador do microkernel <strong>MK8</strong>, da aplicação multi-agente <strong>Kiwi</strong> e do registry de plugins <strong>mk8.tools</strong>.
                    </p>
                    """;
        }
        return """
                <p>
                  Software engineer and backend architect based in Brasília whose path is driven by curiosity to understand and build
                  systems from the ground up, spanning Windows in Delphi, Java, iPhone, and Mac. In 2024 he returned to Java, focusing
                  on LLM development and, more recently, AI agents.
                </p>
                <p>
                  Outside the terminal, the same mindset continues in the physical world: he designs his own local-first home automation
                  with Home Assistant and Zigbee and tests language models running locally at home. Between talks at SouJava Brasília,
                  he balances code with strength training, reading philosophy and economics, classic sci-fi films, and traveling with his family.
                </p>
                <p>
                  Creator of the <strong>MK8</strong> microkernel, the <strong>Kiwi</strong> multi-agent application, and the <strong>mk8.tools</strong> plugin registry.
                </p>
                """;
    }

    public String renderCreate(SessionService.SessionUser user, Lang lang) {
        String body = lang == Lang.PT ? createPt() : createEn();
        return layout(t(lang, "Create Plugin — mk8.tools", "Criar Plugin — mk8.tools"), "/create", user, lang, body);
    }

    public String renderCatalog(PluginPage page, PluginFilter filter, SessionService.SessionUser user, Lang lang) {
        String q = esc(filter.query() == null ? "" : filter.query());
        String type = filter.type() == null ? "" : filter.type();
        String tag = esc(filter.tag() == null ? "" : filter.tag());
        String sort = filter.sort() == null ? "recent" : filter.sort();

        StringBuilder listHtml = new StringBuilder();
        if (page.items().isEmpty()) {
            listHtml.append("<div class=\"card\"><p>")
                    .append(t(lang, "No plugins found for the selected filters.", "Nenhum plugin encontrado para os filtros selecionados."))
                    .append("</p></div>");
        } else {
            listHtml.append("<div class=\"grid\">");
            for (PluginSummary p : page.items()) {
                listHtml.append(renderPluginCard(p, lang));
            }
            listHtml.append("</div>");
        }

        String body = """
                <div class="page-banner" style="justify-content: space-between;">
                  <div style="display:flex; align-items:center; gap:1rem; flex: 1 1 22rem; min-width: 0;">
                    <img class="page-mascot" src="/img/kiwi-plugins.jpg" alt="Kiwi mascot with toolbox" width="80" height="80" loading="lazy">
                    <div style="flex: 1 1 16rem; min-width: 0;">
                      <h1>%s</h1>
                      <p class="lead" style="margin:0;">%s</p>
                    </div>
                  </div>
                  <div class="actions-row" style="margin:0;">
                    <a class="btn" href="/create">%s</a>
                    <a class="btn btn-primary" href="/publish">%s</a>
                  </div>
                </div>
                <p class="hint" style="margin-block: -0.5rem 1.25rem;">%s</p>
                <search>
                  <form class="filter-form" action="/plugins" method="GET">
                    <div class="field">
                      <label for="q">%s</label>
                      <input type="search" id="q" name="q" value="%s" placeholder="%s" autocorrect="off" autocapitalize="none" spellcheck="false">
                    </div>
                    <div class="field">
                      <label for="type">%s</label>
                      <select id="type" name="type">
                        <option value="">%s</option>
                        <option value="tool"%s>tool</option>
                        <option value="agent"%s>agent</option>
                        <option value="system"%s>system</option>
                      </select>
                    </div>
                    <div class="field">
                      <label for="tag">Tag</label>
                      <input type="text" id="tag" name="tag" value="%s" placeholder="%s" autocorrect="off" autocapitalize="none" spellcheck="false">
                    </div>
                    <div class="field">
                      <label for="sort">%s</label>
                      <select id="sort" name="sort">
                        <option value="recent"%s>%s</option>
                        <option value="popular"%s>%s</option>
                      </select>
                    </div>
                    <button class="btn btn-primary" type="submit">%s</button>
                  </form>
                </search>
                <p class="hint" aria-live="polite">%d %s</p>
                %s
                """.formatted(
                t(lang, "Plugin Catalog", "Catálogo de Plugins"),
                t(lang, "Browse tools, agents, and system plugins published for MK8 &amp; Kiwi.", "Explore tools, agentes e serviços system publicados para MK8 &amp; Kiwi."),
                t(lang, "Create Plugin", "Criar Plugin"),
                t(lang, "Publish Plugin", "Publicar Plugin"),
                t(lang,
                        "<code>tool</code> plugins deliver on-demand capabilities, <code>agent</code> plugins run LLM specialists, and <code>system</code> plugins provide channels and core services. Ask Kiwi to search or install any plugin in chat (SHA-256 verified), or combine presets via <a href=\"/recipes\">recipes</a>. All uploads pass automated <a href=\"/security\">security checks</a>; curated entries carry the <code>verified</code> badge.",
                        "Plugins <code>tool</code> entregam ferramentas sob demanda, <code>agent</code> rodam especialistas com LLM e <code>system</code> fornecem serviços e canais. Peça ao Kiwi no chat para buscar ou instalar qualquer plugin (com conferência SHA-256), ou combine pacotes em <a href=\"/recipes\">receitas</a>. Todo envio passa pelas <a href=\"/security?lang=pt\">checagens automáticas</a>; pacotes auditados exibem o selo <code>verified</code>."),
                t(lang, "Search", "Buscar"),
                q,
                t(lang, "id, description, capability...", "id, descrição, capability..."),
                t(lang, "Type", "Tipo"),
                t(lang, "All", "Todos"),
                "tool".equals(type) ? " selected" : "",
                "agent".equals(type) ? " selected" : "",
                "system".equals(type) ? " selected" : "",
                tag,
                t(lang, "e.g. weather", "ex: weather"),
                t(lang, "Sort", "Ordenar"),
                "recent".equals(sort) ? " selected" : "",
                t(lang, "Recent", "Recentes"),
                "popular".equals(sort) ? " selected" : "",
                t(lang, "Popular", "Populares"),
                t(lang, "Filter", "Filtrar"),
                page.total(),
                t(lang, "plugin(s) found.", "plugin(s) encontrado(s)."),
                listHtml.toString()
        );

        return layout(t(lang, "Catalog — mk8.tools", "Catálogo — mk8.tools"), "/plugins", user, lang, body);
    }

    public String renderPluginDetail(PluginDetail d, String baseUrl, SessionService.SessionUser user, Lang lang) {
        PluginVersionInfo v = d.version();
        String downloadPath = "/api/plugins/" + esc(d.id()) + "/versions/" + esc(v.version()) + "/download";
        String fullDownloadUrl = esc(baseUrl) + downloadPath;

        StringBuilder capsHtml = new StringBuilder();
        JsonNode caps = v.manifest().get("capabilities");
        if (caps != null && caps.isArray()) {
            for (JsonNode cap : caps) {
                String name = esc(cap.path("name").asText(""));
                String desc = esc(cap.path("description").asText(""));
                String inSchema = prettyJson(cap.get("inputSchema"));
                String outSchema = prettyJson(cap.get("outputSchema"));
                capsHtml.append("""
                        <div class="card" style="margin-block-end: 1rem;">
                          <div class="card-header">
                            <code>%s</code>
                          </div>
                          <p>%s</p>
                          <details>
                            <summary>inputSchema / outputSchema</summary>
                            <pre><code>Input: %s

Output: %s</code></pre>
                          </details>
                        </div>
                        """.formatted(name, desc, esc(inSchema), esc(outSchema)));
            }
        }

        String envMeta = v.manifest().has("envMeta") ? prettyJson(v.manifest().get("envMeta")) : null;
        String secrets = v.manifest().has("secrets") ? prettyJson(v.manifest().get("secrets")) : null;

        StringBuilder versionsRows = new StringBuilder();
        String sizeLabel = t(lang, "Size", "Tamanho");
        String pubLabel = t(lang, "Published", "Publicado");
        for (PluginVersionInfo ver : d.versions()) {
            versionsRows.append("""
                    <tr>
                      <th><a href="/plugins/%s?version=%s"><code>%s</code></a></th>
                      <td data-label="%s">%d B</td>
                      <td data-label="SHA-256"><code>%s</code></td>
                      <td data-label="%s">%s</td>
                    </tr>
                    """.formatted(
                    esc(d.id()), esc(ver.version()), esc(ver.version()),
                    sizeLabel, ver.sizeBytes(), esc(ver.sha256()), pubLabel, timeTag(ver.createdAt(), lang, false)
            ));
        }

        String readmeSection = d.readmeContent() != null && !d.readmeContent().isBlank()
                ? "<section style=\"margin-block: 1.5rem;\"><h2>README</h2><div class=\"card\">" + renderMarkdown(d.readmeContent()) + "</div></section>"
                : "";

        String envSection = (envMeta != null || secrets != null)
                ? "<section style=\"margin-block: 1.5rem;\"><h2>" + t(lang, "Variables &amp; Secrets", "Variáveis &amp; Segredos") + "</h2><pre><code>"
                  + (envMeta != null ? "envMeta:\n" + esc(envMeta) + "\n\n" : "")
                  + (secrets != null ? "secrets:\n" + esc(secrets) : "")
                  + "</code></pre></section>"
                : "";

        String requiresSection = renderRequiresSection(v.manifest().get("requires"), lang);

        String repoLink = d.repositoryUrl() != null && !d.repositoryUrl().isBlank()
                ? "<a class=\"btn\" href=\"" + esc(safeHref(d.repositoryUrl())) + "\" rel=\"noopener noreferrer\">" + t(lang, "Repository", "Repositório") + "</a>"
                : "";

        String body = """
                <article>
                  <div class="card" style="margin-block-end: 1.5rem;">
                    <div class="card-header">
                      <h1>%s <span class="badge">%s</span></h1>
                      <span class="badge">v%s</span>
                    </div>
                    <p class="lead">%s</p>
                    <div class="meta-row">
                      <span class="author-chip">
                        %s
                        <a href="%s" rel="noopener noreferrer">@%s</a>
                      </span>
                      <span>%d downloads</span>
                      <span>%s %s</span>
                      <span>SHA-256: <code>%s</code></span>
                    </div>
                    %s
                    <div class="actions-row">
                      <a class="btn btn-primary" href="%s">%s (v%s)</a>
                      %s
                    </div>
                  </div>

                  <section style="margin-block-end: 1.5rem;">
                    <h2>%s</h2>
                    <pre><code>curl -fsSLO "%s"</code></pre>
                  </section>

                  %s

                  <section style="margin-block-end: 1.5rem;">
                    <h2>Capabilities</h2>
                    %s
                  </section>

                  %s

                  %s

                  <section>
                    <h2 id="versions-heading">%s</h2>
                    <div tabindex="0" role="region" aria-labelledby="versions-heading" class="table-wrapper">
                      <table>
                        <thead>
                          <tr>
                            <th>%s</th>
                            <th>%s</th>
                            <th>SHA-256</th>
                            <th>%s</th>
                          </tr>
                        </thead>
                        <tbody>
                          %s
                        </tbody>
                      </table>
                    </div>
                  </section>
                </article>
                """.formatted(
                esc(d.id()), esc(d.type()), esc(v.version()),
                esc(d.description()),
                avatarImg(d.author().avatarUrl(), d.author().username()),
                esc(safeHref(d.author().profileUrl())),
                esc(d.author().username()),
                d.downloads(),
                t(lang, "Published", "Publicado em"),
                timeTag(v.createdAt(), lang, true),
                esc(v.sha256()),
                derivedFromLine(v.manifest().get("derivedFrom"), lang),
                downloadPath, t(lang, "Download .zip", "Baixar .zip"), esc(v.version()),
                repoLink,
                t(lang, "Install in Kiwi", "Instalação no Kiwi"),
                fullDownloadUrl,
                readmeSection,
                capsHtml.toString(),
                envSection,
                requiresSection,
                t(lang, "Versions", "Versões"),
                t(lang, "Version", "Versão"),
                sizeLabel,
                pubLabel,
                versionsRows.toString()
        );

        return layout(esc(d.id()) + " — mk8.tools", "/plugins", user, lang, body);
    }

    /**
     * The creator's publishing tokens: create one (shown once, right here), list and revoke. A token
     * lets a script or an MK8 application (Kiwi: tool.registry.publish) publish as this creator.
     */
    public String renderTokens(SessionService.SessionUser user, String csrfToken, List<ApiToken> tokens, String newToken,
                               String errorMessage, Lang lang) {
        StringBuilder rows = new StringBuilder();
        for (ApiToken tk : tokens) {
            rows.append("<tr><td>").append(esc(tk.name())).append("</td><td><code>").append(esc(tk.prefix())).append("…</code></td><td>")
                .append(DATE_FMT.format(tk.createdAt())).append("</td><td>")
                .append(tk.lastUsedAt() == null ? t(lang, "never", "nunca") : DATE_FMT.format(tk.lastUsedAt()))
                .append("</td><td><form action=\"/tokens/").append(tk.id()).append("/revoke\" method=\"POST\" style=\"margin:0;\">")
                .append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(esc(csrfToken)).append("\">")
                .append("<button class=\"btn\" type=\"submit\">").append(t(lang, "Revoke", "Revogar")).append("</button></form></td></tr>");
        }
        String list = tokens.isEmpty()
                ? "<p class=\"hint\">" + t(lang, "No tokens yet.", "Nenhum token ainda.") + "</p>"
                : "<div tabindex=\"0\" class=\"table-wrapper\"><table><thead><tr><th>" + t(lang, "Name", "Nome") + "</th><th>Token</th><th>"
                  + t(lang, "Created", "Criado") + "</th><th>" + t(lang, "Last used", "Último uso") + "</th><th></th></tr></thead><tbody>"
                  + rows + "</tbody></table></div>";
        String created = newToken == null ? "" : """
                <div class="card" role="status" aria-live="polite">
                  <h2>%s</h2>
                  <p>%s</p>
                  <p><code id="new-token" style="user-select:all;word-break:break-all;">%s</code></p>
                </div>
                """.formatted(t(lang, "Your new token", "Seu novo token"),
                t(lang, "Copy it now: it is shown only once. Give it to Kiwi when it asks for <code>MK8_TOOLS_TOKEN</code>; it goes to the vault.",
                        "Copie agora: ele aparece só esta vez. Entregue ao Kiwi quando ele pedir o <code>MK8_TOOLS_TOKEN</code>; ele vai para o cofre."),
                esc(newToken));
        String error = errorMessage == null || errorMessage.isBlank() ? ""
                : "<div class=\"alert\" role=\"alert\" aria-live=\"assertive\">" + esc(errorMessage) + "</div>";
        String body = """
                <article>
                  <div class="page-banner">
                    <img class="page-mascot" src="/img/kiwi-tokens.jpg" alt="Kiwi mascot with digital access key" width="80" height="80" loading="lazy">
                    <div>
                      <h1>%s</h1>
                      <p class="lead" style="margin:0;">%s</p>
                    </div>
                  </div>
                  %s
                  %s
                  <form class="form-stack" action="/tokens" method="POST">
                    <input type="hidden" name="csrf_token" value="%s">
                    <label for="token-name">%s</label>
                    <input type="text" id="token-name" name="name" maxlength="60" placeholder="Kiwi" autocomplete="off">
                    <div class="actions-row"><button class="btn btn-primary" type="submit">%s</button></div>
                  </form>
                  <h2>%s</h2>
                  %s
                  %s
                </article>
                """.formatted(
                t(lang, "Publishing tokens", "Tokens de publicação"),
                t(lang, "A token lets a script or an MK8 application (for example Kiwi) publish plugins and recipes using your own GitHub account, without your browser session. Only its SHA-256 fingerprint is stored here.",
                        "Um token permite que um script ou uma aplicação MK8 (por exemplo, o Kiwi) publique plugins e receitas com a sua própria conta do GitHub, sem a sessão do navegador. Aqui fica guardada apenas a impressão digital SHA-256 dele."),
                error, created, esc(csrfToken),
                t(lang, "Name (where it will be used)", "Nome (onde ele será usado)"),
                t(lang, "Create token", "Criar token"),
                t(lang, "Your tokens", "Seus tokens"),
                list,
                tokenUsageGuide(lang));
        return layout(t(lang, "Tokens — mk8.tools", "Tokens — mk8.tools"), "/tokens", user, lang, body);
    }

    private static String tokenUsageGuide(Lang lang) {
        if (lang == Lang.PT) {
            return """
                    <section class="card" aria-labelledby="token-usage-heading" style="margin-block-start: 1.5rem;">
                      <h2 id="token-usage-heading">Como usar seu token</h2>
                      <ol>
                        <li><strong>Diretamente no Kiwi (<code>MK8_TOOLS_TOKEN</code>):</strong> ao pedir para o Kiwi publicar um plugin criado ou alterado (<code>tool.registry.publish</code>), informe o token quando ele solicitar <code>MK8_TOOLS_TOKEN</code> — ele será salvo no Vault criptografado local.</li>
                        <li><strong>Via terminal, scripts ou CI/CD (<code>Authorization: Bearer</code>):</strong> envie o token no cabeçalho <code>Authorization</code> para publicar plugins (<code>POST /api/plugins</code>), publicar receitas (<code>POST /api/recipes</code> — o JSON, ou multipart com <code>recipe</code> e o manual <code>readme</code>, um <code>README.md</code>) ou verificar a conta associada (<code>GET /api/me</code>):</li>
                      </ol>
                      <pre><code>curl -fsS -X POST https://mk8.tools/api/plugins \\
                      -H "Authorization: Bearer $MK8_TOOLS_TOKEN" \\
                      -F "bundle=@meu-plugin-1.0.0.zip"</code></pre>
                      <p class="hint" style="margin-block-end: 0;">
                        Cada token é exibido <strong>apenas uma vez</strong> na criação, publica sob a sua autoria no GitHub e para de funcionar imediatamente se revogado acima.
                        Crie um token separado por máquina ou pipeline e nunca salve tokens dentro de código-fonte ou arquivos <code>.zip</code>.
                      </p>
                    </section>
                    """;
        }
        return """
                <section class="card" aria-labelledby="token-usage-heading" style="margin-block-start: 1.5rem;">
                  <h2 id="token-usage-heading">How to use your token</h2>
                  <ol>
                    <li><strong>Inside Kiwi (<code>MK8_TOOLS_TOKEN</code>):</strong> when asking Kiwi to publish a plugin (<code>tool.registry.publish</code>), paste your token when prompted for <code>MK8_TOOLS_TOKEN</code> (or set it during onboarding); Kiwi stores it in your encrypted local Vault.</li>
                    <li><strong>From CLI, scripts, or CI/CD (<code>Authorization: Bearer</code>):</strong> pass your token in the <code>Authorization</code> header to publish plugins (<code>POST /api/plugins</code>), publish recipes (<code>POST /api/recipes</code> — the JSON, or multipart with <code>recipe</code> and its manual <code>readme</code>, a <code>README.md</code>), or verify token ownership (<code>GET /api/me</code>):</li>
                  </ol>
                  <pre><code>curl -fsS -X POST https://mk8.tools/api/plugins \\
                  -H "Authorization: Bearer $MK8_TOOLS_TOKEN" \\
                  -F "bundle=@my-plugin-1.0.0.zip"</code></pre>
                  <p class="hint" style="margin-block-end: 0;">
                    Each token is shown <strong>only once</strong> at creation, publishes under your GitHub account, and stops working immediately when revoked above.
                    Create a separate token per machine or workflow, and never embed tokens inside source files or <code>.zip</code> bundles.
                  </p>
                </section>
                """;
    }

    public String renderPublish(SessionService.SessionUser user, String csrfToken, String errorMessage, boolean oauthConfigured, Lang lang) {
        String body;
        if (user == null) {
            String cta = oauthConfigured
                    ? "<a class=\"btn btn-primary\" href=\"/auth/github\">" + t(lang, "Sign in with GitHub", "Entrar com GitHub") + "</a>"
                    : "<p class=\"alert\">" + t(lang,
                            "GitHub OAuth is not configured in this environment (set <code>GITHUB_CLIENT_ID</code> and <code>GITHUB_CLIENT_SECRET</code>).",
                            "GitHub OAuth não configurado neste ambiente (defina <code>GITHUB_CLIENT_ID</code> e <code>GITHUB_CLIENT_SECRET</code>).") + "</p>";
            body = """
                    <div class="page-banner">
                      <img class="page-mascot" src="/img/kiwi-publish.jpg" alt="Kiwi mascot with package" width="80" height="80" loading="lazy">
                      <div>
                        <h1>%s</h1>
                        <p class="lead" style="margin:0;">%s</p>
                      </div>
                    </div>
                    <div class="card">
                      <p class="lead">%s</p>
                      <div class="actions-row">%s</div>
                    </div>
                    """.formatted(
                    t(lang, "Publish Plugin", "Publicar Plugin"),
                    t(lang, "Share your MK8/Kiwi bundle with the ecosystem.", "Compartilhe seu pacote MK8/Kiwi com o ecossistema."),
                    t(lang, "Sign in with your GitHub account to publish plugins and verify ownership of <code>plugin.id</code>.",
                            "Faça login com sua conta GitHub para publicar plugins e garantir autoria do <code>plugin.id</code>."),
                    cta
            );
        } else {
            String errorBanner = errorMessage != null && !errorMessage.isBlank()
                    ? "<div class=\"alert\" role=\"alert\" aria-live=\"assertive\">" + esc(errorMessage) + "</div>"
                    : "";
            body = """
                    <div class="page-banner">
                      <img class="page-mascot" src="/img/kiwi-publish.jpg" alt="Kiwi mascot with package" width="80" height="80" loading="lazy">
                      <div>
                        <h1>%s</h1>
                        <p class="lead" style="margin:0;">%s <strong>@%s</strong>. %s</p>
                      </div>
                    </div>
                    %s
                    <form id="publish-form" class="form-stack" action="/publish" method="POST" enctype="multipart/form-data">
                      <input type="hidden" name="csrf_token" value="%s">
                      <div class="field">
                        <label for="bundle">%s <span aria-hidden="true">*</span></label>
                        <input type="file" id="bundle" name="bundle" accept=".zip,application/zip" required aria-describedby="bundle-help">
                        <span id="bundle-help" class="hint">%s</span>
                      </div>
                      <div class="field">
                        <label for="repositoryUrl">%s</label>
                        <input type="url" id="repositoryUrl" name="repositoryUrl" placeholder="https://github.com/user/repo" autocorrect="off" autocapitalize="none" spellcheck="false">
                      </div>
                      <div class="field">
                        <label for="changelog">%s</label>
                        <textarea id="changelog" name="changelog" rows="3" placeholder="%s"></textarea>
                      </div>
                      <button id="publish-submit" class="btn btn-primary" type="submit">%s</button>
                    </form>
                    """.formatted(
                    t(lang, "Publish Plugin", "Publicar Plugin"),
                    t(lang, "Signed in as", "Conectado como"),
                    esc(user.username()),
                    t(lang, "Upload a valid <code>.zip</code> bundle (max 5 MB).", "Envie um pacote <code>.zip</code> válido (máx. 5 MB)."),
                    errorBanner,
                    esc(csrfToken),
                    t(lang, "Plugin bundle (.zip)", "Pacote do plugin (.zip)"),
                    t(lang, "Must include a valid plugin.json, an English README.md, and readable source code without binaries or literal secrets.",
                            "Deve conter plugin.json válido, README.md em inglês e código-fonte sem binários ou segredos."),
                    t(lang, "Repository URL (optional)", "URL do repositório (opcional)"),
                    t(lang, "Changelog (optional)", "Changelog (opcional)"),
                    t(lang, "What's new in this release...", "Novidades desta versão..."),
                    t(lang, "Publish version", "Publicar versão")
            );
        }
        return layout(t(lang, "Publish — mk8.tools", "Publicar — mk8.tools"), "/publish", user, lang, body);
    }

    // ── Recipes ──────────────────────────────────────────────────────────────

    public String renderRecipes(List<RecipeSummary> recipes, String query, SessionService.SessionUser user, Lang lang) {
        StringBuilder list = new StringBuilder();
        if (recipes.isEmpty()) {
            list.append("<div class=\"card\"><p>")
                    .append(t(lang, "No recipes found.", "Nenhuma receita encontrada."))
                    .append("</p></div>");
        } else {
            list.append("<div class=\"grid\">");
            for (RecipeSummary r : recipes) {
                list.append("""
                        <article class="card">
                          <div class="card-header">
                            <a class="card-title" href="/recipes/%s">%s</a>
                            <span class="badge">recipe · v%s</span>
                          </div>
                          <p>%s</p>
                          <div class="meta-row">
                            <span class="author-chip">%s<span>@%s</span></span>
                            <span>%d %s</span>
                            <span>%d downloads</span>
                            <span>%s %s</span>
                          </div>
                          %s
                        </article>
                        """.formatted(esc(r.name()), esc(r.name()), esc(r.latestVersion()), esc(r.description()),
                        avatarImg(r.author().avatarUrl(), r.author().username()), esc(r.author().username()),
                        r.plugins().size(), t(lang, "plugins", "plugins"), r.downloads(),
                        t(lang, "Updated", "Atualizado em"), timeTag(r.updatedAt(), lang, false),
                        r.manual() ? "<div class=\"actions-row\"><a class=\"btn\" href=\"/recipes/" + esc(r.name()) + "#manual\">📖 "
                                + t(lang, "Manual", "Manual") + "</a></div>" : ""));
            }
            list.append("</div>");
        }
        String body = """
                <div class="page-banner">
                  <img class="page-mascot" src="/img/kiwi-recipes.jpg" alt="Kiwi chef mascot mixing a recipe" width="80" height="80" loading="lazy">
                  <div style="flex: 1 1 20rem; min-width: 0;">
                    <h1>%s</h1>
                    <p class="lead" style="margin:0;">%s</p>
                  </div>
                </div>
                <p class="hint" style="margin-block: -0.5rem 1.25rem;">%s</p>
                <search>
                  <form class="filter-form" action="/recipes" method="GET">
                    <div class="field">
                      <label for="q">%s</label>
                      <input type="search" id="q" name="q" value="%s" placeholder="%s" autocorrect="off" autocapitalize="none" spellcheck="false">
                    </div>
                    <button class="btn btn-primary" type="submit">%s</button>
                  </form>
                </search>
                <p class="hint" aria-live="polite">%d %s</p>
                %s
                """.formatted(
                t(lang, "Recipes", "Receitas"),
                t(lang, "Pre-built Kiwi &amp; MK8 customizations: versioned sets of agents, tools, and system plugins assembled in one command (<code>jbang mk8 new &lt;recipe&gt; &lt;name&gt;</code>).",
                        "Customizações prontas do Kiwi e de aplicações MK8: conjuntos versionados de agentes, ferramentas e serviços montados em um comando (<code>jbang mk8 new &lt;receita&gt; &lt;nome&gt;</code>)."),
                t(lang, "After install, any recipe remains flexible <strong>on the fly</strong> — Kiwi can search and install plugins from the <a href=\"/plugins\">catalog</a>, connect MCP servers, or create and adjust tools during use with isolated tests and owner approval.",
                        "Depois de instalada, a receita não trava a instância: durante o uso, o Kiwi continua personalizável <strong>on the fly</strong> — instalando plugins do <a href=\"/plugins\">catálogo</a>, conectando servidores MCP ou criando e ajustando ferramentas com testes isolados e aprovação do dono."),
                t(lang, "Search", "Buscar"),
                esc(query == null ? "" : query),
                t(lang, "name, description...", "nome, descrição..."),
                t(lang, "Search", "Buscar"),
                recipes.size(), t(lang, "recipe(s) found.", "receita(s) encontrada(s)."),
                list.toString());
        return layout(t(lang, "Recipes — mk8.tools", "Receitas — mk8.tools"), "/recipes", user, lang, body);
    }

    public String renderRecipeDetail(RecipeDetail d, String baseUrl, SessionService.SessionUser user, Lang lang) {
        JsonNode r = d.version().recipe();
        String door = r.path("frontDoor").asText("");
        StringBuilder plugins = new StringBuilder();
        for (JsonNode p : r.path("plugins")) {
            String s = p.asText();
            int at = s.lastIndexOf('@');
            String id = at < 0 ? s : s.substring(0, at), v = at < 0 ? "" : s.substring(at + 1);
            plugins.append("<tr><th><a href=\"/plugins/").append(esc(id)).append("?version=").append(esc(v)).append("\"><code>")
                    .append(esc(id)).append("</code></a>").append(id.equals(door) ? " <span class=\"badge\">" + t(lang, "front door", "porta de entrada") + "</span>" : "")
                    .append("</th><td><code>").append(esc(v)).append("</code></td></tr>");
        }
        StringBuilder versions = new StringBuilder();
        for (RecipeVersionInfo v : d.versions()) {
            versions.append("<tr><th><a href=\"/recipes/").append(esc(d.name())).append("?version=").append(esc(v.version()))
                    .append("\"><code>").append(esc(v.version())).append("</code></a></th><td>").append(timeTag(v.createdAt(), lang, false)).append("</td></tr>");
        }
        String platform = r.has("platform") ? "<span class=\"badge\">MK8 " + esc(r.path("platform").asText()) + "</span>" : "";
        String readme = d.version().readme();
        String manualButton = readme == null ? "" : "<p><a class=\"btn btn-primary\" href=\"#manual\" data-manual-open>📖 "
                + t(lang, "Read the manual", "Ler o manual") + "</a></p>";
        String manual = readme == null ? "" : """
                  <section id="manual" style="margin-block: 1.5rem;">
                    <h2>%s</h2>
                    <div class="card markdown-body" id="manual-body">%s</div>
                    <p class="hint">%s <a href="%s"><code>README.md</code></a></p>
                  </section>
                  <dialog class="manual-dialog" id="manual-dialog" aria-labelledby="manual-dialog-title">
                    <div class="manual-dialog-header">
                      <h2 id="manual-dialog-title">%s</h2>
                      <button class="btn" type="button" data-manual-close aria-label="%s">✕</button>
                    </div>
                    <div class="markdown-body manual-dialog-body"></div>
                  </dialog>
                """.formatted(t(lang, "Manual", "Manual"), renderMarkdown(readme),
                t(lang, "The manual as Markdown:", "O manual em Markdown:"),
                "/api/recipes/" + esc(d.name()) + "/versions/" + esc(d.version().version()) + "/readme",
                esc(d.name()) + " — " + t(lang, "manual", "manual"), t(lang, "Close", "Fechar"));
        String body = """
                <article>
                  <div class="card" style="margin-block-end: 1.5rem;">
                    <div class="card-header">
                      <h1>%s <span class="badge">recipe</span></h1>
                      <span class="badge">v%s</span>
                    </div>
                    <p class="lead">%s</p>
                    <div class="meta-row">
                      <span class="author-chip">%s<a href="%s" rel="noopener noreferrer">@%s</a></span>
                      %s
                      <span>%d downloads</span>
                      <span>%s %s</span>
                    </div>
                  </div>
                  <section style="margin-block: 1.5rem;">
                    <h2>%s</h2>
                    <pre><code>jbang mk8 new %s %s</code></pre>
                    <p class="hint">%s <a href="%s"><code>%s</code></a></p>
                    %s
                  </section>
                  <section style="margin-block: 1.5rem;">
                    <h2>%s (%d)</h2>
                    <table><tbody>%s</tbody></table>
                  </section>
                  <section style="margin-block: 1.5rem;">
                    <h2>%s</h2>
                    <table><tbody>%s</tbody></table>
                  </section>
                  %s
                </article>
                """.formatted(
                esc(d.name()), esc(d.version().version()), esc(d.description()),
                avatarImg(d.author().avatarUrl(), d.author().username()), esc(safeHref(d.author().profileUrl())), esc(d.author().username()),
                platform, d.downloads(),
                t(lang, "Published", "Publicado em"), timeTag(d.version().createdAt(), lang, true),
                t(lang, "Build it", "Monte"),
                esc(d.name()), t(lang, "my-app", "meu-app"),
                t(lang, "The recipe as JSON:", "A receita em JSON:"),
                "/api/recipes/" + esc(d.name()) + "/versions/" + esc(d.version().version()),
                "/api/recipes/" + esc(d.name()) + "/versions/" + esc(d.version().version()),
                manualButton,
                t(lang, "Plugins", "Plugins"), r.path("plugins").size(), plugins.toString(),
                t(lang, "Versions", "Versões"), versions.toString(), manual);
        return layout(esc(d.name()) + " — " + t(lang, "Recipes", "Receitas") + " — mk8.tools", "/recipes", user, lang, body);
    }

    public String renderRecipeNotFound(String name, SessionService.SessionUser user, Lang lang) {
        String body = """
                <div class="card">
                  <h1>%s</h1>
                  <p>%s</p>
                  <div class="actions-row"><a class="btn btn-primary" href="/recipes">%s</a></div>
                </div>
                """.formatted(
                t(lang, "Recipe not found", "Receita não encontrada"),
                t(lang, "Recipe <code>" + esc(name) + "</code> was not found in the registry.",
                        "A receita <code>" + esc(name) + "</code> não foi localizada no registry."),
                t(lang, "Back to recipes", "Voltar às receitas"));
        return layout(t(lang, "Not found — mk8.tools", "Não encontrado — mk8.tools"), "/recipes", user, lang, body);
    }

    public String renderNotFound(String id, SessionService.SessionUser user, Lang lang) {
        String body = """
                <div class="card">
                  <h1>%s</h1>
                  <p>%s</p>
                  <div class="actions-row"><a class="btn btn-primary" href="/plugins">%s</a></div>
                </div>
                """.formatted(
                t(lang, "Plugin not found", "Plugin não encontrado"),
                t(lang, "Plugin <code>" + esc(id) + "</code> was not found in the registry.",
                        "O plugin <code>" + esc(id) + "</code> não foi localizado no registry."),
                t(lang, "Back to catalog", "Voltar ao catálogo")
        );
        return layout(t(lang, "Not found — mk8.tools", "Não encontrado — mk8.tools"), "/plugins", user, lang, body);
    }

    private String renderPluginCard(PluginSummary p, Lang lang) {
        StringBuilder tagsHtml = new StringBuilder();
        for (String t : p.tags()) {
            tagsHtml.append("<span class=\"badge\">").append(esc(t)).append("</span> ");
        }
        return """
                <article class="card">
                  <div class="card-header">
                    <a class="card-title" href="/plugins/%s">%s</a>
                    <span class="badge">%s · v%s</span>
                  </div>
                  <p>%s</p>
                  <div>%s</div>
                  <div class="meta-row">
                    <span class="author-chip">
                      %s
                      <span>@%s</span>
                    </span>
                    <span>%d downloads</span>
                    <span>%s %s</span>
                  </div>
                </article>
                """.formatted(
                esc(p.id()), esc(p.id()),
                esc(p.type()), esc(p.latestVersion()),
                esc(p.description()),
                tagsHtml.toString(),
                avatarImg(p.author().avatarUrl(), p.author().username()),
                esc(p.author().username()),
                p.downloads(),
                t(lang, "Updated", "Atualizado em"),
                timeTag(p.updatedAt(), lang, false)
        );
    }

    private String layout(String title, String activePath, SessionService.SessionUser user, Lang lang, String mainContent) {
        String authItem = user != null
                ? "<li><a href=\"/tokens\"" + currentAttr(activePath, "/tokens") + ">" + t(lang, "Tokens", "Tokens") + "</a></li>"
                  + "<li><form action=\"/auth/logout\" method=\"POST\" style=\"margin:0;\">"
                  + "<input type=\"hidden\" name=\"csrf_token\" value=\"__MK8_LOGOUT_CSRF__\">"
                  + "<button class=\"nav-logout-btn\" type=\"submit\">"
                  + t(lang, "Sign out", "Sair") + " (@" + esc(user.username()) + ")</button></form></li>"
                : "<li><a href=\"/auth/github\">" + t(lang, "Sign in with GitHub", "Entrar com GitHub") + "</a></li>";

        String langSwitch = lang == Lang.PT
                ? "<a class=\"lang-toggle\" href=\"/lang/en\" hreflang=\"en\" aria-label=\"Switch language to English\">EN</a>"
                : "<a class=\"lang-toggle\" href=\"/lang/pt\" hreflang=\"pt-BR\" aria-label=\"Mudar idioma para Português\">PT</a>";

        return """
                <!DOCTYPE html>
                <html lang="%s">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
                  <meta name="color-scheme" content="light dark">
                  <script nonce="__MK8_NONCE__">
                    try {
                      document.querySelector('meta[name="color-scheme"]').content = localStorage.getItem("color-scheme") ?? "light dark";
                    } catch (_) {}
                  </script>
                  <title>%s</title>
                  <link rel="icon" type="image/svg+xml" href="/favicon.svg">
                  <link rel="stylesheet" href="/css/app.css?v=%s">
                </head>
                <body>
                  <header class="site-header">
                    <div class="header-inner">
                      <a class="site-logo" href="/">
                        <img class="logo-icon" src="/favicon.svg" alt="" width="28" height="28">
                        <span>mk8.tools</span>
                      </a>
                      <div class="header-actions">
                        <nav class="site-nav" aria-label="%s">
                          <button class="menu-button" type="button" popovertarget="site-menu" popovertargetaction="toggle" aria-controls="site-menu">
                            <span aria-hidden="true">☰</span>
                            <span>Menu</span>
                          </button>
                          <ul id="site-menu" class="site-menu" popover="auto">
                            <li><a href="/"%s>%s</a></li>
                            <li><a href="/install"%s>%s</a></li>
                            <li><a href="/plugins"%s>Plugins</a></li>
                            <li><a href="/recipes"%s>%s</a></li>
                            %s
                            %s
                            <li><a href="/about"%s>%s</a></li>
                          </ul>
                        </nav>
                        %s
                        <button id="theme-toggle" class="theme-toggle" type="button" aria-label="%s">
                          <span class="theme-icon-light" aria-hidden="true">🌙</span>
                          <span class="theme-icon-dark" aria-hidden="true">☀️</span>
                          <span class="visually-hidden">%s</span>
                        </button>
                      </div>
                    </div>
                  </header>

                  <main class="container">
                    %s
                  </main>

                  <footer class="site-footer">
                    <div class="container footer-inner">
                      <span>%s</span>
                      <span><a href="/manual">%s</a> · <a href="/commands">%s</a> · <a href="/interface">%s</a> · <a href="/docs">%s</a> · <a href="/terms">%s</a> · <a href="/privacy">%s</a> · <a href="/security">%s</a> · <a href="/api/health">API Health</a></span>
                    </div>
                  </footer>

                  <script src="/js/app.js?v=%s" defer></script>
                  __MK8_CF_ANALYTICS__
                </body>
                </html>
                """.formatted(
                lang == Lang.PT ? "pt-BR" : "en",
                title,
                assetHash("/public/css/app.css"),
                t(lang, "Primary", "Principal"),
                currentAttr(activePath, "/"), t(lang, "Home", "Início"),
                currentAttr(activePath, "/install"), t(lang, "Install", "Instalar"),
                currentAttr(activePath, "/plugins"),
                currentAttr(activePath, "/recipes"), t(lang, "Recipes", "Receitas"),
                enterpriseNavEnabled ? "<li><a href=\"/enterprise\"" + currentAttr(activePath, "/enterprise") + ">Enterprise</a></li>" : "",
                authItem,
                currentAttr(activePath, "/about"), t(lang, "About", "Sobre"),
                langSwitch,
                t(lang, "Toggle light/dark theme", "Alternar tema claro/escuro"),
                t(lang, "Toggle theme", "Alternar tema"),
                mainContent,
                t(lang, "mk8.tools — Official Plugin Registry for MK8 &amp; Kiwi", "mk8.tools — Plugin Registry oficial do ecossistema MK8 &amp; Kiwi")
                        + " &middot; " + t(lang, "Updated ", "Atualizado em ") + timeTag(SITE_UPDATED_AT, lang, true),
                t(lang, "Manual", "Manual"),
                t(lang, "Commands", "Comandos"),
                t(lang, "Dashboard &amp; Builder", "Dashboard &amp; Builder"),
                t(lang, "Architecture", "Arquitetura"),
                t(lang, "Terms", "Termos"),
                t(lang, "Privacy", "Privacidade"),
                t(lang, "Security", "Segurança"),
                assetHash("/public/js/app.js")
        );
    }

    /** "Derived from x@1.2.0", linked to the original's version; empty for a plugin of its own. */
    private static String derivedFromLine(JsonNode derivedFrom, Lang lang) {
        if (derivedFrom == null || !derivedFrom.isTextual() || derivedFrom.asText().lastIndexOf('@') < 1) {
            return "";
        }
        String s = derivedFrom.asText().trim();
        int at = s.lastIndexOf('@');
        return "<p class=\"derived-from\">" + t(lang, "Derived from", "Derivado de") + " <a href=\"/plugins/" + esc(s.substring(0, at))
                + "?version=" + esc(s.substring(at + 1)) + "\"><code>" + esc(s) + "</code></a></p>";
    }

    private static String renderRequiresSection(JsonNode requires, Lang lang) {
        if (requires == null || !requires.isObject() || requires.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("<section style=\"margin-block: 1.5rem;\"><h2>")
                .append(t(lang, "Required Plugins &amp; Capabilities", "Plugins &amp; Capabilities Requeridos"))
                .append("</h2><div class=\"card\">");
        JsonNode platform = requires.get("platform");
        if (platform != null && platform.isTextual() && !platform.asText().isBlank()) {
            String min = platform.asText().trim().replaceFirst("^>=\\s*", "");
            sb.append("<p><strong>").append(t(lang, "MK8 platform:", "Plataforma MK8:")).append("</strong> <code class=\"badge\">")
                    .append(esc(min)).append(t(lang, " or newer", " ou mais nova")).append("</code></p>");
        }
        JsonNode plugins = requires.get("plugins");
        if (plugins != null && plugins.isArray() && !plugins.isEmpty()) {
            sb.append("<p><strong>").append(t(lang, "Plugins:", "Plugins:")).append("</strong> ");
            for (JsonNode p : plugins) {
                String id = esc(p.asText(""));
                sb.append("<a class=\"badge\" href=\"/plugins/").append(id).append("\">").append(id).append("</a> ");
            }
            sb.append("</p>");
        }
        JsonNode caps = requires.get("capabilities");
        if (caps != null && caps.isArray() && !caps.isEmpty()) {
            sb.append("<p><strong>Capabilities:</strong> ");
            for (JsonNode c : caps) {
                sb.append("<code class=\"badge\">").append(esc(c.asText(""))).append("</code> ");
            }
            sb.append("</p>");
        }
        sb.append("</div></section>");
        return sb.toString();
    }

    private static String createEn() {
        return """
                <article>
                  <h1>Create an MK8 Plugin (Step by Step)</h1>
                  <p class="lead">
                    Build <code>tool</code>, <code>system</code>, or <code>agent</code> plugins for MK8 &amp; Kiwi, package them as a clean <code>.zip</code>,
                    and publish them to <code>mk8.tools</code> — or copy the AI prompt below to generate one automatically.
                  </p>

                  <h2>1. Choose the Right Plugin Type</h2>
                  <div class="grid" style="margin-block-end: 1.5rem;">
                    <div class="card">
                      <div class="card-header"><h3><code>tool</code></h3><span class="badge">On-demand</span></div>
                      <p>Stateless or on-demand Java/JBang capability extending <code>PluginBase</code> via <code>//SOURCES</code>.</p>
                      <ul>
                        <li>Required: <code>plugin.json</code>, <code>&lt;Name&gt;Tool.java</code>, English <code>README.md</code></li>
                        <li>Optional: <code>regression.json</code></li>
                        <li><code>triggerEvent</code> required on every capability</li>
                      </ul>
                    </div>
                    <div class="card">
                      <div class="card-header"><h3><code>system</code></h3><span class="badge">Persistent</span></div>
                      <p>Long-running background service on the UDS bus (e.g. scheduler, workflow engine, vault, channel).</p>
                      <ul>
                        <li>Required: <code>plugin.json</code>, <code>&lt;Name&gt;.java</code>, English <code>README.md</code></li>
                        <li><code>lifecycle.mode: "persistent"</code></li>
                        <li><code>triggerEvent</code> required on every capability</li>
                      </ul>
                    </div>
                    <div class="card">
                      <div class="card-header"><h3><code>agent</code></h3><span class="badge">LLM Persona</span></div>
                      <p>Autonomous agent driven by Markdown instructions using the shared <code>agent/Agent.java</code> runtime.</p>
                      <ul>
                        <li>Required: <code>plugin.json</code>, <code>persona.md</code>, English <code>README.md</code></li>
                        <li><code>triggerEvent</code> forbidden on capabilities</li>
                        <li>Use <code>"requires"</code> if it depends on a companion <code>system</code> plugin</li>
                      </ul>
                    </div>
                  </div>

                  <h2>2. Companion Plugins (<code>agent</code> + <code>system</code>)</h2>
                  <p>
                    Just like Kiwi's <code>planner</code> agent and <code>workflows</code> system service, publish each one as its own <code>.zip</code>
                    and link them in the agent's <code>plugin.json</code> using <code>requires</code>:
                  </p>
                  <pre><code>"requires": {
  "plugins": ["workflow-engine"],
  "capabilities": ["system.workflow.submit"]
}</code></pre>

                  <h2>3. Package &amp; Security Checklist</h2>
                  <ul>
                    <li>Include a non-empty <strong>English</strong> <code>README.md</code> (rendered on the plugin page).</li>
                    <li>Place files at the <code>.zip</code> root or inside a single <code>&lt;plugin-id&gt;/</code> directory (max 5 MB).</li>
                    <li>Never include hidden files (<code>.env</code>, <code>.git</code>), compiled/native binaries (<code>.class</code>, <code>.jar</code>, <code>.exe</code>, <code>.dll</code>, <code>.so</code>, <code>.dylib</code>), scripts (<code>.sh</code>, <code>.ps1</code>, <code>.bat</code>, <code>.cmd</code>), databases/keys (<code>.db</code>, <code>.sqlite</code>, <code>.key</code>), or literal secrets.</li>
                    <li>Keep execution self-contained: <code>launch.command</code> / <code>setup.command</code> must invoke a local <code>jbang &lt;file&gt;.java</code> (or <code>java</code>) without URLs; use fixed Maven Central versions in <code>//DEPS</code> and avoid <code>//REPOS</code>, remote <code>//SOURCES</code>/<code>//FILES</code>, JVM agents, and <code>@Grab</code>. See <a href="/security">Security</a>.</li>
                    <li>If <code>idempotent: true</code> and <code>secrets</code> is non-empty, declare <code>cacheScope</code> (<code>"session"</code> or <code>"global"</code>).</li>
                  </ul>

                  <section style="margin-block-start: 2rem;">
                    <div class="prompt-header">
                      <h2>4. Copy-Paste AI Prompt</h2>
                      <button id="copy-prompt-btn" class="btn btn-primary" type="button" data-copy-target="ai-prompt" data-status-target="copy-status" data-default-label="Copy prompt" data-copied-label="Copied!">Copy prompt</button>
                    </div>
                    <p class="hint">Paste this into your AI coding tool and fill in the <strong>Goal</strong> section.</p>
                    <span id="copy-status" class="visually-hidden" aria-live="polite"></span>
                    <pre><code id="ai-prompt">%s</code></pre>
                  </section>
                </article>
                """.formatted(esc(aiPromptText()));
    }

    private static String createPt() {
        return """
                <article>
                  <h1>Criar um Plugin MK8 (Passo a Passo)</h1>
                  <p class="lead">
                    Crie plugins <code>tool</code>, <code>system</code> ou <code>agent</code> para MK8 &amp; Kiwi, empacote em um <code>.zip</code> limpo
                    e publique no <code>mk8.tools</code> — ou copie o prompt de IA abaixo para gerar tudo automaticamente.
                  </p>

                  <h2>1. Escolha o Tipo de Plugin</h2>
                  <div class="grid" style="margin-block-end: 1.5rem;">
                    <div class="card">
                      <div class="card-header"><h3><code>tool</code></h3><span class="badge">Sob demanda</span></div>
                      <p>Capability Java/JBang sob demanda estendendo <code>PluginBase</code> via <code>//SOURCES</code>.</p>
                      <ul>
                        <li>Obrigatório: <code>plugin.json</code>, <code>&lt;Nome&gt;Tool.java</code>, <code>README.md</code> em inglês</li>
                        <li>Opcional: <code>regression.json</code></li>
                        <li><code>triggerEvent</code> obrigatório em cada capability</li>
                      </ul>
                    </div>
                    <div class="card">
                      <div class="card-header"><h3><code>system</code></h3><span class="badge">Persistente</span></div>
                      <p>Serviço contínuo no barramento UDS (ex.: workflow engine, vault, agendador, canal).</p>
                      <ul>
                        <li>Obrigatório: <code>plugin.json</code>, <code>&lt;Nome&gt;.java</code>, <code>README.md</code> em inglês</li>
                        <li><code>lifecycle.mode: "persistent"</code></li>
                        <li><code>triggerEvent</code> obrigatório em cada capability</li>
                      </ul>
                    </div>
                    <div class="card">
                      <div class="card-header"><h3><code>agent</code></h3><span class="badge">Persona LLM</span></div>
                      <p>Agente autônomo em Markdown executado pelo runtime compartilhado <code>agent/Agent.java</code>.</p>
                      <ul>
                        <li>Obrigatório: <code>plugin.json</code>, <code>persona.md</code>, <code>README.md</code> em inglês</li>
                        <li><code>triggerEvent</code> proibido nas capabilities</li>
                        <li>Use <code>"requires"</code> se depender de um plugin <code>system</code> associado</li>
                      </ul>
                    </div>
                  </div>

                  <h2>2. Plugins Associados (<code>agent</code> + <code>system</code>)</h2>
                  <p>
                    Assim como o agente <code>planner</code> e o serviço <code>workflows</code> no Kiwi, publique cada um em seu próprio <code>.zip</code>
                    e declare a dependência no <code>plugin.json</code> do agente usando <code>requires</code>:
                  </p>
                  <pre><code>"requires": {
  "plugins": ["workflow-engine"],
  "capabilities": ["system.workflow.submit"]
}</code></pre>

                  <h2>3. Checklist de Empacotamento &amp; Segurança</h2>
                  <ul>
                    <li>Inclua um <code>README.md</code> não vazio <strong>em inglês</strong> (exibido na página do plugin).</li>
                    <li>Coloque os arquivos na raiz do <code>.zip</code> ou em uma pasta única <code>&lt;plugin-id&gt;/</code> (máx. 5 MB).</li>
                    <li>Nunca inclua arquivos ocultos (<code>.env</code>, <code>.git</code>), binários/bibliotecas nativas (<code>.class</code>, <code>.jar</code>, <code>.exe</code>, <code>.dll</code>, <code>.so</code>, <code>.dylib</code>), scripts (<code>.sh</code>, <code>.ps1</code>, <code>.bat</code>, <code>.cmd</code>), bancos/chaves (<code>.db</code>, <code>.sqlite</code>, <code>.key</code>) ou segredos literais.</li>
                    <li>Mantenha a execução autocontida: <code>launch.command</code> e <code>setup.command</code> devem executar apenas <code>jbang &lt;arquivo&gt;.java</code> (ou <code>java</code>) local sem URLs; use versões fixas do Maven Central em <code>//DEPS</code> e não use <code>//REPOS</code>, URLs em <code>//SOURCES</code>/<code>//FILES</code>, agentes JVM ou <code>@Grab</code>. Veja <a href="/security?lang=pt">Segurança</a>.</li>
                    <li>Se <code>idempotent: true</code> e <code>secrets</code> não vazio, declare <code>cacheScope</code> (<code>"session"</code> ou <code>"global"</code>).</li>
                  </ul>

                  <section style="margin-block-start: 2rem;">
                    <div class="prompt-header">
                      <h2>4. Prompt Pronto para Copiar na IA</h2>
                      <button id="copy-prompt-btn" class="btn btn-primary" type="button" data-copy-target="ai-prompt" data-status-target="copy-status" data-default-label="Copiar prompt" data-copied-label="Copiado!">Copiar prompt</button>
                    </div>
                    <p class="hint">Cole na sua ferramenta de IA e preencha apenas a seção <strong>Goal</strong>.</p>
                    <span id="copy-status" class="visually-hidden" aria-live="polite"></span>
                    <pre><code id="ai-prompt">%s</code></pre>
                  </section>
                </article>
                """.formatted(esc(aiPromptText()));
    }

    private static String aiPromptText() {
        return """
                Create an MK8 MicroKernel plugin (Java 26+ / JBang) compatible with https://mk8.tools and package it as a ready-to-upload .zip bundle.

                ## Goal
                [DESCRIBE THE DESIRED PLUGIN FUNCTIONALITY HERE]

                ## Required Files inside <plugin-id>/
                1. `plugin.json`:
                   - `id`: slug `[a-z0-9][a-z0-9-]{1,62}` (e.g. `weather-tool`)
                   - `type`: `"tool"`, `"system"`, or `"agent"`
                   - `version`: SemVer (e.g. `"1.0.0"`)
                   - `description`: concise summary for the catalog card
                   - `launch.command`: e.g. `["jbang", "MyTool.java"]` (for `tool`/`system`) or `["jbang", "../../../../agent/Agent.java", "."]` (for `agent`)
                   - `capabilities`: non-empty array; each item must have `name`, `description`, `inputSchema` (object), `outputSchema` (object), `tags` (array)
                     - For `tool` or `system`: `triggerEvent` is REQUIRED (e.g. `"capability.<name>"`)
                     - For `agent`: `triggerEvent` is FORBIDDEN
                     - If `idempotent: true` and `secrets` is non-empty, `cacheScope` (`"session"` or `"global"`) is REQUIRED
                   - `requires` (optional, e.g. when an `agent` pairs with a `system` plugin):
                     `{ "plugins": ["<system-plugin-id>"], "capabilities": ["<capability-name>"] }`
                   - `secrets` (optional): declare keys/prompts only, NEVER literal secret values
                2. Implementation:
                   - For `tool` or `system`: `<MainClass>.java` referenced in `launch.command`:
                     - Kernel SDK `//SOURCES`: `../../../../kernel/KernelEvent.java`, `../../../../kernel/PluginBase.java`, `../../../../kernel/PluginConfig.java`, `../../../../kernel/Log.java`
                     - Kiwi helpers `//SOURCES` (when needed): `../../helpers/KernelClient.java` (call other capabilities), `../../helpers/SecretClient.java` (read vault secrets), `../../helpers/Net.java` (SSRF-safe HTTP), `../../helpers/Workspace.java` (workspace files)
                     - Invoke/reply contract: receive `{ "name": "<cap>", "input": {...} }`, reply **once** preserving `correlationId` with `capability.result` (`{"result": ...}`) or `capability.error` (`{"reason": "..."}`)
                   - For `agent`: `persona.md` (required) + optional prompt/ref `.md` files (no Java of its own)
                3. `README.md` (REQUIRED, in English):
                   - Clear overview, capabilities table, required env/secrets, companion `requires` plugins (if any), and usage examples
                4. `regression.json` (optional, recommended for `tool`)

                ## Security & Zip Rules
                - Max 5 MB `.zip`, files at `.zip` root or inside one `<plugin-id>/` folder
                - NO hidden files (`.env`, `.git`, `.DS_Store`), NO binaries or native libs (`.class`, `.jar`, `.exe`, `.dll`, `.so`, `.dylib`), NO scripts (`.sh`, `.ps1`, `.bat`, `.cmd`), NO databases/keys (`.db`, `.sqlite`, `.key`, `.pem`), NO literal API keys/tokens
                - What runs is what was published:
                  - `launch.command` (and optional `setup.command`) must be `["jbang", "<File>.java", ...]` (or `java`) with no URLs
                  - `//DEPS` must use fixed Maven Central versions (NO `LATEST`, `RELEASE`, `SNAPSHOT`, ranges, or `${...}`)
                  - NO `//REPOS`, NO URLs in `//SOURCES` or `//FILES`, NO `//JAVAAGENT`/`-javaagent`, and NO `@Grab`/`@GrabResolver`
                - Package command (PowerShell):
                  `Compress-Archive -Path .\\<plugin-id>\\* -DestinationPath .\\<plugin-id>-<version>.zip -Force`
                - Publish at https://mk8.tools/publish
                """.stripTrailing();
    }

    private static String termsEn() {
        return """
                <article>
                  <h1>Terms of Use &amp; Disclaimer of Liability</h1>
                  <p class="hint">Last updated: December 11, 2026</p>
                  <p class="lead">
                    By accessing or using <strong>mk8.tools</strong>, its API, installer scripts, or any plugin hosted in this registry,
                    you agree to these Terms of Use.
                  </p>

                  <h2>1. Service Provided "As Is"</h2>
                  <p>
                    The <strong>mk8.tools</strong> portal, API, MK8 software, and Kiwi software are provided strictly
                    <strong>"AS IS"</strong> and <strong>"AS AVAILABLE"</strong>, without warranties of any kind, express or implied,
                    including merchantability, fitness for a particular purpose, availability, accuracy, or non-infringement.
                  </p>

                  <h2>2. Third-Party Plugins &amp; Zero Endorsement</h2>
                  <p>
                    Plugins listed in the registry are created, uploaded, and maintained by independent third-party developers
                    (identified by their GitHub username). Automated upload checks (manifest validation, Zip Slip/Zip Bomb limits,
                    file extension filters, basic secret-pattern scanning, and SHA-256 hashing) are purely structural filters and
                    <strong>do not constitute a security audit, code review, certification, or endorsement</strong>.
                  </p>

                  <h2>3. Assumption of Risk</h2>
                  <p>
                    Downloading, inspecting, compiling, or executing any plugin, script, or software obtained through
                    <code>mk8.tools</code> is done <strong>entirely at your own risk</strong>. You are solely responsible for:
                  </p>
                  <ul>
                    <li>Reviewing plugin source code, permissions, and declared secrets before execution.</li>
                    <li>Securing your local environment, API keys, credentials, and network access.</li>
                    <li>Complying with all third-party LLM provider terms, quotas, and billing.</li>
                  </ul>

                  <h2>4. Limitation of Liability</h2>
                  <p>
                    To the maximum extent permitted by applicable law, the creator, maintainers, and contributors of
                    <strong>mk8.tools</strong>, <strong>MK8</strong>, and <strong>Kiwi</strong> shall not be liable for any direct,
                    indirect, incidental, special, consequential, or exemplary damages — including loss of data, profits,
                    credentials, or system downtime — arising from your use of or inability to use the service or any plugin.
                  </p>

                  <h2>5. Acceptable Use &amp; Removal</h2>
                  <p>
                    You may not upload malware, obfuscated/compiled binaries, stolen secrets, or unlawful content.
                    Maintainers reserve the right to remove any plugin, version, or account access at any time without prior notice.
                  </p>
                </article>
                """;
    }

    private static String termsPt() {
        return """
                <article>
                  <h1>Termos de Uso &amp; Isenção de Responsabilidade</h1>
                  <p class="hint">Última atualização: 11 de dezembro de 2026</p>
                  <p class="lead">
                    Ao acessar ou utilizar o <strong>mk8.tools</strong>, sua API, scripts de instalação ou qualquer plugin publicado
                    neste registry, você concorda com estes Termos de Uso.
                  </p>

                  <h2>1. Serviço Fornecido "No Estado em que se Encontra"</h2>
                  <p>
                    O portal <strong>mk8.tools</strong>, sua API, o software MK8 e a aplicação Kiwi são fornecidos estritamente
                    <strong>"COMO ESTÃO" (AS IS)</strong> e <strong>"CONFORME DISPONÍVEIS" (AS AVAILABLE)</strong>, sem garantias
                    de qualquer tipo, expressas ou implícitas, incluindo adequação a um propósito específico, disponibilidade ou ausência de falhas.
                  </p>

                  <h2>2. Plugins de Terceiros &amp; Ausência de Endosso</h2>
                  <p>
                    Os plugins listados no registry são criados, enviados e mantidos por desenvolvedores terceiros independentes
                    (identificados pelo usuário do GitHub). As verificações automáticas no upload (validação de manifesto, limites
                    anti-Zip Slip/Zip Bomb, bloqueio de binários, busca básica por segredos literais e cálculo de SHA-256) são
                    apenas filtros estruturais e <strong>não constituem auditoria de segurança, revisão de código ou certificação</strong>.
                  </p>

                  <h2>3. Assunção Integral de Risco</h2>
                  <p>
                    Baixar, compilar ou executar qualquer plugin, script ou software obtido por meio do <code>mk8.tools</code> é feito
                    <strong>inteiramente por sua conta e risco</strong>. Você é o único responsável por:
                  </p>
                  <ul>
                    <li>Revisar o código-fonte, permissões e segredos declarados antes de executar qualquer plugin.</li>
                    <li>Proteger seu ambiente local, chaves de API, credenciais e rede.</li>
                    <li>Cumprir os termos, limites e cobranças de provedores externos de LLM utilizados.</li>
                  </ul>

                  <h2>4. Limitação Total de Responsabilidade</h2>
                  <p>
                    Na máxima extensão permitida pela legislação aplicável, o criador, mantenedores e colaboradores do
                    <strong>mk8.tools</strong>, <strong>MK8</strong> e <strong>Kiwi</strong> não se responsabilizam por quaisquer danos
                    diretos, indiretos, incidentais, especiais ou consequenciais — incluindo perda de dados, lucros, credenciais ou
                    indisponibilidade — decorrentes do uso ou da impossibilidade de uso do site, da API ou de qualquer plugin.
                  </p>

                  <h2>5. Uso Aceitável &amp; Remoção</h2>
                  <p>
                    É proibido publicar malware, binários compilados/ofuscados, segredos vazados ou conteúdo ilícito. Os mantenedores
                    reservam-se o direito de remover qualquer plugin, versão ou acesso a qualquer momento, sem aviso prévio.
                  </p>
                </article>
                """;
    }

    private static String privacyEn() {
        return """
                <article>
                  <h1>Privacy Policy</h1>
                  <p class="hint">Last updated: December 11, 2026</p>
                  <p class="lead">
                    This Privacy Policy describes the minimal data processed by <strong>mk8.tools</strong>, and, in section 5, how <strong>Kiwi</strong> handles Google user data.
                  </p>

                  <h2>1. Data We Collect</h2>
                  <ul>
                    <li><strong>Public visitors:</strong> standard HTTP request metadata (IP address, user-agent, requested path) processed in server and edge logs for security and reliability. We do not run third-party advertising trackers.</li>
                    <li><strong>GitHub OAuth creators:</strong> when you sign in with GitHub to publish plugins, we store your public GitHub profile fields (<code>github_id</code>, <code>username</code>, <code>display_name</code>, <code>avatar_url</code>, <code>profile_url</code>) in PostgreSQL to attribute plugin authorship.</li>
                    <li><strong>Published bundles &amp; download metrics:</strong> uploaded <code>.zip</code> packages and manifests are stored in PostgreSQL and S3-compatible object storage. When a bundle is downloaded, we record aggregate counts along with plugin ID, version, country/region (from edge headers), and summarized client type (e.g. Kiwi, curl, Browser) without storing raw IP addresses.</li>
                    <li><strong>Site usage analytics:</strong> we may use cookieless Cloudflare Web Analytics to measure aggregate page views and performance without cross-site tracking or advertising cookies.</li>
                  </ul>

                  <h2>2. Cookies &amp; Local Storage</h2>
                  <p>We use only strictly functional cookies and browser storage:</p>
                  <ul>
                    <li><code>mk8_session</code> (<code>HttpOnly</code>, <code>SameSite=Lax</code>): signed session token for authenticated creators.</li>
                    <li><code>mk8_oauth_state</code> (<code>HttpOnly</code>): short-lived CSRF protection during GitHub OAuth login.</li>
                    <li><code>mk8_lang</code>: selected interface language (<code>en</code> or <code>pt</code>).</li>
                    <li><code>localStorage["color-scheme"]</code>: optional light/dark theme preference stored only in your browser.</li>
                  </ul>

                  <h2>3. Infrastructure Providers</h2>
                  <p>
                    The service runs on <strong>Railway</strong> (compute, PostgreSQL, S3-compatible Bucket), uses <strong>Cloudflare</strong>
                    for DNS, and authenticates creators via <strong>GitHub OAuth</strong>.
                  </p>

                  <h2>4. Data Removal</h2>
                  <p>
                    To request removal of a published plugin or your creator profile data, open an issue on
                    <a href="https://github.com/gazolla/mk8-tools/issues" rel="noopener noreferrer">github.com/gazolla/mk8-tools</a>.
                  </p>

                  <h2 id="kiwi-google">5. Kiwi and Google User Data</h2>
                  <p>
                    <strong>Kiwi</strong> is open-source software that each person runs on a computer or server they control (for example, their own VPS). Its optional
                    <strong>Google Calendar</strong> plugin asks for access to the scope
                    <code>https://www.googleapis.com/auth/calendar</code> only after you start the connection yourself.
                  </p>
                  <ul>
                    <li><strong>What it accesses:</strong> your calendars and their events (titles, times, places, guests, Meet links, your answers to invitations), and the free/busy times of the people you ask it to schedule with.</li>
                    <li><strong>How it uses it:</strong> only for the features you ask for: showing your agenda, creating, changing or deleting events, answering invitations, finding free time, and the reminders and morning agenda you can turn off.</li>
                    <li><strong>Where it is kept:</strong> only on the computer or server where you run Kiwi. The Google authorization (refresh token) is kept in Kiwi's local vault, encrypted with AES-256-GCM. Events are held in memory for a few minutes. A local file keeps your plugin settings and the event IDs and start times already reminded, so a reminder is not repeated after a restart; entries older than two days are dropped. <strong>Nothing is sent to mk8.tools or to the developer.</strong></li>
                    <li><strong>Who else sees it:</strong> to answer a request, Kiwi sends the parts of the calendar data that are needed to the AI model provider <em>you</em> configured (for example OpenRouter), and the answer is delivered to the chat channels <em>you</em> connected (for example Telegram). Kiwi does not use Google user data to develop, improve or train AI models. Choose a provider whose terms do not train on API data.</li>
                    <li><strong>Never:</strong> sold, used for advertising, or used to determine credit-worthiness or for lending purposes. No person reads it.</li>
                    <li><strong>Revoking and deleting:</strong> tell Kiwi "disconnect Google Calendar" (the authorization is revoked at Google and forgotten), or remove Kiwi at <a href="https://myaccount.google.com/permissions" rel="noopener noreferrer">myaccount.google.com/permissions</a>. Deleting Kiwi's data folder and vault removes everything it kept.</li>
                  </ul>
                  <p>
                    Kiwi's use and transfer of information received from Google APIs to any other app will adhere to the
                    <a href="https://developers.google.com/terms/api-services-user-data-policy" rel="noopener noreferrer">Google API Services User Data Policy</a>,
                    including the Limited Use requirements.
                  </p>

                  <h2>6. Contact</h2>
                  <p>
                    Questions about this policy: open an issue on
                    <a href="https://github.com/gazolla/mk8-tools/issues" rel="noopener noreferrer">github.com/gazolla/mk8-tools</a>.
                  </p>
                </article>
                """;
    }

    private static String privacyPt() {
        return """
                <article>
                  <h1>Política de Privacidade</h1>
                  <p class="hint">Última atualização: 11 de dezembro de 2026</p>
                  <p class="lead">
                    Esta Política de Privacidade descreve os dados mínimos tratados pelo <strong>mk8.tools</strong> e, na seção 5, como o <strong>Kiwi</strong> trata os dados do Google.
                  </p>

                  <h2>1. Dados Coletados</h2>
                  <ul>
                    <li><strong>Visitantes públicos:</strong> metadados padrão de requisição HTTP (endereço IP, user-agent, rota acessada) processados em logs de servidor e borda para segurança e operação. Não utilizamos rastreadores de publicidade.</li>
                    <li><strong>Criadores via GitHub OAuth:</strong> ao entrar com GitHub para publicar plugins, armazenamos apenas dados públicos do seu perfil (<code>github_id</code>, <code>username</code>, <code>display_name</code>, <code>avatar_url</code>, <code>profile_url</code>) no PostgreSQL para atribuir autoria aos plugins.</li>
                    <li><strong>Pacotes publicados &amp; métricas de download:</strong> arquivos <code>.zip</code> e manifestos são armazenados no PostgreSQL e em storage S3. Ao baixar um pacote, registramos contagens agregadas com ID do plugin, versão, país/região (via headers de borda) e tipo de cliente resumido (ex.: Kiwi, curl, Browser), sem armazenar o endereço IP completo.</li>
                    <li><strong>Analytics de uso do site:</strong> podemos utilizar Cloudflare Web Analytics (sem cookies) para medir visualizações agregadas e desempenho, sem rastreamento publicitário.</li>
                  </ul>

                  <h2>2. Cookies &amp; Armazenamento Local</h2>
                  <p>Utilizamos exclusivamente cookies e armazenamento estritamente funcionais:</p>
                  <ul>
                    <li><code>mk8_session</code> (<code>HttpOnly</code>, <code>SameSite=Lax</code>): token de sessão assinado para criadores autenticados.</li>
                    <li><code>mk8_oauth_state</code> (<code>HttpOnly</code>): proteção CSRF temporária durante o login GitHub OAuth.</li>
                    <li><code>mk8_lang</code>: preferência de idioma da interface (<code>en</code> ou <code>pt</code>).</li>
                    <li><code>localStorage["color-scheme"]</code>: preferência opcional de tema claro/escuro salva apenas no seu navegador.</li>
                  </ul>

                  <h2>3. Provedores de Infraestrutura</h2>
                  <p>
                    O serviço opera no <strong>Railway</strong> (aplicação, PostgreSQL e Bucket S3), utiliza <strong>Cloudflare</strong> para DNS
                    e autentica criadores via <strong>GitHub OAuth</strong>.
                  </p>

                  <h2>4. Remoção de Dados</h2>
                  <p>
                    Para solicitar a remoção de um plugin publicado ou dos dados do seu perfil de criador, abra uma issue em
                    <a href="https://github.com/gazolla/mk8-tools/issues" rel="noopener noreferrer">github.com/gazolla/mk8-tools</a>.
                  </p>

                  <h2 id="kiwi-google">5. Kiwi e os Dados do Google</h2>
                  <p>
                    O <strong>Kiwi</strong> é um software de código aberto que cada pessoa roda num computador ou servidor que ela controla (por exemplo, a própria VPS). O plugin opcional
                    do <strong>Google Agenda</strong> pede acesso ao escopo <code>https://www.googleapis.com/auth/calendar</code> somente
                    depois que você mesmo inicia a conexão.
                  </p>
                  <ul>
                    <li><strong>O que acessa:</strong> suas agendas e eventos (títulos, horários, locais, convidados, links do Meet, suas respostas a convites) e os horários livres/ocupados das pessoas com quem você pede para marcar.</li>
                    <li><strong>Como usa:</strong> apenas para as funções que você pede: mostrar a agenda, criar, alterar ou apagar eventos, responder convites, achar horários livres, e os lembretes e a agenda da manhã, que podem ser desligados.</li>
                    <li><strong>Onde fica:</strong> somente no computador ou servidor onde você roda o Kiwi. A autorização do Google (refresh token) fica no cofre local do Kiwi, criptografada com AES-256-GCM. Os eventos ficam alguns minutos na memória. Um arquivo local guarda as configurações do plugin e os IDs e horários dos eventos já lembrados, para não repetir um aviso após reiniciar; registros com mais de dois dias são apagados. <strong>Nada é enviado ao mk8.tools nem ao desenvolvedor.</strong></li>
                    <li><strong>Quem mais vê:</strong> para responder um pedido, o Kiwi envia as partes necessárias da agenda ao provedor de modelo de IA que <em>você</em> configurou (por exemplo, OpenRouter), e a resposta chega aos canais de conversa que <em>você</em> conectou (por exemplo, Telegram). O Kiwi não usa dados do Google para desenvolver, melhorar ou treinar modelos de IA. Prefira um provedor cujos termos não treinem com dados da API.</li>
                    <li><strong>Nunca:</strong> vendidos, usados para publicidade ou para avaliar crédito ou concessão de empréstimos. Nenhuma pessoa os lê.</li>
                    <li><strong>Revogar e apagar:</strong> diga ao Kiwi "desconectar o Google Calendar" (a autorização é revogada no Google e esquecida), ou remova o Kiwi em <a href="https://myaccount.google.com/permissions" rel="noopener noreferrer">myaccount.google.com/permissions</a>. Apagar a pasta de dados e o cofre do Kiwi remove tudo o que ele guardou.</li>
                  </ul>
                  <p>
                    O uso e a transferência, pelo Kiwi, de informações recebidas das APIs do Google para qualquer outro app seguirão a
                    <a href="https://developers.google.com/terms/api-services-user-data-policy" rel="noopener noreferrer">Política de Dados do Usuário dos Serviços de API do Google</a>,
                    incluindo os requisitos de Uso Limitado.
                  </p>

                  <h2>6. Contato</h2>
                  <p>
                    Dúvidas sobre esta política: abra uma issue em
                    <a href="https://github.com/gazolla/mk8-tools/issues" rel="noopener noreferrer">github.com/gazolla/mk8-tools</a>.
                  </p>
                </article>
                """;
    }

    private static String securityEn() {
        return """
                <article>
                  <h1>Security, Supply Chain &amp; Responsible Disclosure</h1>
                  <p class="lead">
                    How <strong>mk8.tools</strong> and the MK8 / Kiwi client verify published bundles and protect installations,
                    and how to report vulnerabilities or malicious plugins.
                  </p>

                  <h2>1. Automated Registry &amp; Bundle Rules</h2>
                  <ul>
                    <li><strong>Archive safety:</strong> Maximum 5 MB compressed size, 20 MB uncompressed limit, up to 200 entries (anti-Zip Bomb), and strict path normalization rejecting directory traversal (<code>..</code>, absolute paths, drive letters).</li>
                    <li><strong>Forbidden file types:</strong> Rejects hidden files (<code>.env</code>, <code>.git</code>), compiled and native binaries (<code>.class</code>, <code>.jar</code>, <code>.exe</code>, <code>.dll</code>, <code>.so</code>, <code>.dylib</code>), shell/OS scripts (<code>.sh</code>, <code>.ps1</code>, <code>.bat</code>, <code>.cmd</code>), and database, key, or certificate files (<code>.db</code>, <code>.sqlite</code>, <code>.key</code>, <code>.pem</code>, <code>.p12</code>, <code>.pfx</code>).</li>
                    <li><strong>Secret hygiene:</strong> Basic pattern screening against accidental literal API keys and private keys in uploaded bundles.</li>
                    <li><strong>What runs is what was published:</strong> <code>launch.command</code> and <code>setup.command</code> must invoke a local <code>jbang &lt;file&gt;.java</code> (or <code>java</code>) entrypoint with no URLs. Dependencies in <code>//DEPS</code> must resolve from Maven Central at fixed versions (no <code>LATEST</code>, <code>RELEASE</code>, <code>SNAPSHOT</code>, ranges, or placeholders); alternative repositories (<code>//REPOS</code>), network URLs in <code>//SOURCES</code> or <code>//FILES</code>, JVM agents (<code>//JAVAAGENT</code>, <code>-javaagent</code>), and <code>@Grab</code> directives are rejected.</li>
                    <li><strong>Immutable versions &amp; namespace protection:</strong> Every published <code>id@version</code> plugin or recipe commits to exact contents. Deleted versions and retired names cannot be republished with different bytes or claimed by another creator.</li>
                  </ul>

                  <h2>2. Client-Side Verification &amp; Isolation (MK8 1.0.2+)</h2>
                  <ul>
                    <li><strong>Dual enforcement:</strong> The MK8 / Kiwi client independently applies the same archive, file-type, and execution rules before unpacking packages to disk or running onboarding setup commands.</li>
                    <li><strong>Transport &amp; checksum integrity:</strong> Package downloads connect directly to <code>mk8.tools</code> over HTTPS without following HTTP redirects and verify <code>SHA-256</code> against the catalog metadata and the <code>X-Checksum-Sha256</code> header before extraction.</li>
                    <li><strong>Unambiguous capability resolution:</strong> When multiple published plugins offer a required capability, automatic dependency resolution refuses to pick one on your behalf and lists the candidates for explicit owner selection.</li>
                    <li><strong>Local runtime containment:</strong> Keep MK8 updated to version <code>1.0.2</code> or newer. Each plugin runs in its own isolated OS process with local safety gates, vault/environment isolation, and explicit owner approvals.</li>
                  </ul>

                  <h2>3. Scope &amp; Limitations</h2>
                  <p>
                    Automated checks enforce bundle structure, integrity, and execution boundaries, but they do not replace manual code review
                    and cannot audit arbitrary Java logic for malicious intent. Always inspect third-party plugin source code before running it.
                  </p>

                  <h2>4. Reporting Issues or Malicious Plugins</h2>
                  <p>
                    To report a security issue or a malicious bundle, please open a report at
                    <a href="https://github.com/gazolla/mk8-tools/security" rel="noopener noreferrer">github.com/gazolla/mk8-tools/security</a>
                    or <a href="https://github.com/gazolla/mk8-tools/issues" rel="noopener noreferrer">GitHub Issues</a>.
                    Confirmed malicious or compromised releases removed from the registry remain permanently retired so their version numbers cannot be reused.
                  </p>
                </article>
                """;
    }

    private static String securityPt() {
        return """
                <article>
                  <h1>Segurança, Cadeia de Suprimentos &amp; Divulgação Responsável</h1>
                  <p class="lead">
                    Como o <strong>mk8.tools</strong> e o cliente MK8 / Kiwi validam pacotes publicados e protegem instalações,
                    e como reportar vulnerabilidades ou plugins maliciosos.
                  </p>

                  <h2>1. Regras Automáticas no Registro e nos Pacotes</h2>
                  <ul>
                    <li><strong>Proteção do arquivo <code>.zip</code>:</strong> Limite de 5 MB comprimido, 20 MB descomprimido, até 200 entradas (anti-Zip Bomb) e normalização estrita de caminhos rejeitando directory traversal (<code>..</code>, caminhos absolutos, letras de drive).</li>
                    <li><strong>Tipos de arquivo bloqueados:</strong> Rejeita arquivos ocultos (<code>.env</code>, <code>.git</code>), binários compilados e bibliotecas nativas (<code>.class</code>, <code>.jar</code>, <code>.exe</code>, <code>.dll</code>, <code>.so</code>, <code>.dylib</code>), scripts de shell/SO (<code>.sh</code>, <code>.ps1</code>, <code>.bat</code>, <code>.cmd</code>) e arquivos de banco, chave ou certificado (<code>.db</code>, <code>.sqlite</code>, <code>.key</code>, <code>.pem</code>, <code>.p12</code>, <code>.pfx</code>).</li>
                    <li><strong>Higiene de segredos:</strong> Varredura básica contra vazamento acidental de chaves de API e chaves privadas literais nos arquivos enviados.</li>
                    <li><strong>O que roda é o que foi publicado:</strong> Comandos <code>launch.command</code> e <code>setup.command</code> só podem invocar um ponto de entrada local <code>jbang &lt;arquivo&gt;.java</code> (ou <code>java</code>) sem URLs. Dependências em <code>//DEPS</code> devem vir do Maven Central com versão fixa (sem <code>LATEST</code>, <code>RELEASE</code>, <code>SNAPSHOT</code>, faixas ou placeholders); repositórios alternativos (<code>//REPOS</code>), URLs em <code>//SOURCES</code> ou <code>//FILES</code>, agentes JVM (<code>//JAVAAGENT</code>, <code>-javaagent</code>) e diretivas <code>@Grab</code> são recusados.</li>
                    <li><strong>Imutabilidade de versões &amp; proteção de nomes:</strong> Todo <code>id@version</code> publicado (plugin ou receita) representa bytes exatos. Versões removidas e nomes aposentados não podem ser republicados com outro conteúdo nem assumidos por outro autor.</li>
                  </ul>

                  <h2>2. Verificação no Cliente &amp; Isolamento Local (MK8 1.0.2+)</h2>
                  <ul>
                    <li><strong>Validação dupla:</strong> O cliente MK8 / Kiwi aplica novamente, de forma independente, as mesmas regras de pacote, tipos de arquivo e execução antes de gravar no disco ou executar etapas de onboarding.</li>
                    <li><strong>Integridade no transporte e checksum:</strong> Os downloads conectam diretamente ao <code>mk8.tools</code> via HTTPS sem seguir redirecionamentos HTTP e conferem o <code>SHA-256</code> contra o catálogo e o cabeçalho <code>X-Checksum-Sha256</code> antes da extração.</li>
                    <li><strong>Resolução sem ambiguidade:</strong> Quando mais de um plugin no catálogo oferece a mesma capability, a resolução automática recusa escolher por conta própria e lista os candidatos para escolha explícita do dono.</li>
                    <li><strong>Contenção local em execução:</strong> Mantenha o MK8 atualizado na versão <code>1.0.2</code> ou superior. Cada plugin roda em processo isolado do sistema operacional, com barreiras locais de validação, isolamento de segredos e aprovações explícitas do proprietário.</li>
                  </ul>

                  <h2>3. Escopo &amp; Limitações</h2>
                  <p>
                    As verificações automáticas garantem estrutura, integridade e limites de carregamento, mas não substituem a revisão manual
                    do código nem auditam intenções maliciosas em código Java legítimo. Sempre inspecione o código-fonte de plugins de terceiros antes de executá-los.
                  </p>

                  <h2>4. Reportar Vulnerabilidades ou Plugins Maliciosos</h2>
                  <p>
                    Para reportar uma falha de segurança ou um pacote malicioso, utilize
                    <a href="https://github.com/gazolla/mk8-tools/security" rel="noopener noreferrer">github.com/gazolla/mk8-tools/security</a>
                    ou <a href="https://github.com/gazolla/mk8-tools/issues" rel="noopener noreferrer">GitHub Issues</a>.
                    Versões maliciosas ou comprometidas removidas do catálogo permanecem permanentemente aposentadas, impedindo qualquer reutilização do número de versão.
                  </p>
                </article>
                """;
    }

    private static String installEn() {
        return """
                <article>
                  <div class="page-banner">
                    <img class="page-mascot" src="/img/kiwi-install.jpg" alt="Kiwi builder mascot ready to install" width="80" height="80" loading="lazy">
                    <div>
                      <h1>Install MK8 &amp; Kiwi — Quickstart</h1>
                      <p class="lead" style="margin:0;">
                        Set up the MK8 microkernel and the Kiwi multi-agent application on Windows, macOS, or Linux.
                        Every plugin runs as its own OS process launched by <strong>JBang</strong> on Java 26+.
                      </p>
                    </div>
                  </div>

                  <h2>1. Prerequisites</h2>
                  <ul>
                    <li><strong>JDK 26 or newer</strong> (<code>java -version</code>) &mdash; auto-installed on Windows via <code>winget</code> if missing.</li>
                    <li><strong>JBang</strong> on your <code>PATH</code> (<code>jbang version</code>) &mdash; auto-installed by the setup script if missing.</li>
                    <li><strong>git</strong> (<code>git --version</code>) &mdash; auto-installed on Windows via <code>winget</code> if missing; on macOS/Linux install it first (<code>brew install git</code>, <code>apt install git</code>).</li>
                    <li><strong>LLM API key:</strong> Kiwi agents use OpenRouter by default (<code>OPENROUTER_API_KEY</code>) or any OpenAI-compatible provider.</li>
                    <li><strong>Optional:</strong> <code>BRAVE_API_KEY</code> (web search) and a Telegram Bot Token.</li>
                  </ul>

                  <section id="install" class="install-box" aria-labelledby="install-heading" style="margin-block: 1.5rem;">
                    <h2 id="install-heading">2. One-Command Install</h2>
                    <div class="tab-list" role="tablist" aria-label="Installer options">
                      <button id="tab-win" class="tab-btn" type="button" role="tab" aria-selected="true" aria-controls="panel-win" data-os="windows">Windows (PowerShell)</button>
                      <button id="tab-unix" class="tab-btn" type="button" role="tab" aria-selected="false" aria-controls="panel-unix" data-os="unix">macOS / Linux (Bash)</button>
                      <button id="tab-zip" class="tab-btn" type="button" role="tab" aria-selected="false" aria-controls="panel-zip" data-os="zip">Manual (git)</button>
                    </div>

                    <div id="panel-win" role="tabpanel" aria-labelledby="tab-win">
                      <div class="cmd-row">
                        <pre><code id="cmd-win">irm https://mk8.tools/install.ps1 | iex</code></pre>
                        <button class="btn btn-primary" type="button" data-copy-target="cmd-win" data-status-target="copy-install-status" data-default-label="Copy" data-copied-label="Copied!">Copy</button>
                      </div>
                    </div>

                    <div id="panel-unix" role="tabpanel" aria-labelledby="tab-unix" hidden>
                      <div class="cmd-row">
                        <pre><code id="cmd-unix">curl -fsSL https://mk8.tools/install.sh | bash</code></pre>
                        <button class="btn btn-primary" type="button" data-copy-target="cmd-unix" data-status-target="copy-install-status" data-default-label="Copy" data-copied-label="Copied!">Copy</button>
                      </div>
                    </div>

                    <div id="panel-zip" role="tabpanel" aria-labelledby="tab-zip" hidden>
                      <p>What the installer does, by hand: the platform at its latest release, then Kiwi from its recipe.</p>
                      <pre><code>git clone https://github.com/gazolla/MK8.git ~/.mk8/platform
cd ~/.mk8/platform
git checkout $(git describe --tags --abbrev=0)
jbang mk8 new kiwi kiwi
jbang mk8 start kiwi</code></pre>
                    </div>
                    <span id="copy-install-status" class="visually-hidden" aria-live="polite"></span>
                    __MK8_INSTALL_META__
                  </section>

                  <h2>3. What the Installer Does</h2>
                  <ol>
                    <li>Checks for JDK 26+, git and JBang (installing what it can if absent).</li>
                    <li>Puts the MK8 platform at its latest release (a tag <code>vX.Y.Z</code> of <code>https://github.com/gazolla/MK8.git</code>) in <code>~/.mk8/platform</code>, next to the package cache <code>~/.mk8/cache</code>.</li>
                    <li>Builds Kiwi from its recipe on mk8.tools (<code>jbang mk8 new kiwi kiwi</code>): every plugin downloaded and SHA-256 checked, compiled, booted and tested before <code>~/.mk8/platform/projects/kiwi</code> exists; then offers the onboarding.</li>
                    <li>Adds two commands in <code>%USERPROFILE%\\.kiwi\\bin</code> (Windows) or <code>~/.local/bin</code> (macOS/Linux): <code>kiwi</code> starts Kiwi, <code>mk8</code> runs any platform command from any folder.</li>
                    <li>Run it again to update MK8 to the newest release; Kiwi is kept as it is.</li>
                  </ol>

                  <h2>4. First Boot, Dependencies &amp; Onboarding</h2>
                  <p>Start Kiwi, and set up its dependencies (LLM API key, Vault secrets, Telegram, browser) whenever you want:</p>
                  <pre><code># Start Kiwi (with no keys yet, it offers the onboarding first)
kiwi

# Configure LLM key, plugin env vars, Telegram, Vault secrets &amp; browser
mk8 onboard kiwi
mk8 onboard kiwi --check

# Other applications from recipes on mk8.tools
mk8 recipes
mk8 apps</code></pre>
                  <p><code>mk8 &lt;command&gt;</code> is <code>jbang mk8 &lt;command&gt;</code> run inside <code>~/.mk8/platform</code> &mdash; there, <code>jbang mk8 onboard kiwi</code> does the same.</p>

                  <h2>5. MK8 Demo Projects</h2>
                  <p>Want to explore the structural MK8 microkernel layer before running the full Kiwi assistant? From <code>~/.mk8/platform</code>:</p>
                  <div tabindex="0" role="region" aria-labelledby="demos-caption" class="table-wrapper" style="margin-block-end: 1.5rem;">
                    <table>
                      <caption id="demos-caption" class="visually-hidden">MK8 demo projects</caption>
                      <thead>
                        <tr>
                          <th>Command</th>
                          <th>What it demonstrates</th>
                        </tr>
                      </thead>
                      <tbody>
                        <tr>
                          <th><code>jbang projects/SimpleProject/Start.java</code></th>
                          <td data-label="Demonstrates">Two raw plugins exchanging events over UDS</td>
                        </tr>
                        <tr>
                          <th><code>jbang projects/PluginProject/Start.java</code></th>
                          <td data-label="Demonstrates">Plugins built on the <code>PluginBase</code> SDK</td>
                        </tr>
                        <tr>
                          <th><code>jbang projects/InterceptorsProject/Start.java</code></th>
                          <td data-label="Demonstrates">Tool, agent, and idempotency caching/collapsing</td>
                        </tr>
                        <tr>
                          <th><code>jbang projects/BlackboardProject/Start.java</code></th>
                          <td data-label="Demonstrates">Plugins sharing state via the Blackboard</td>
                        </tr>
                        <tr>
                          <th><code>jbang projects/ChatAI/Start.java</code></th>
                          <td data-label="Demonstrates">Minimal terminal chat with an LLM</td>
                        </tr>
                      </tbody>
                    </table>
                  </div>

                  <h2>6. Troubleshooting</h2>
                  <ul>
                    <li><strong><code>kiwi</code> command not found on Windows:</strong> open a new PowerShell window so the updated User <code>PATH</code> takes effect.</li>
                    <li><strong><code>kiwi</code> command not found on macOS/Linux:</strong> add <code>~/.local/bin</code> to your <code>PATH</code>.</li>
                    <li><strong>Web pages, PDFs and charts:</strong> they need a browser (Edge/Chrome, or Chromium downloaded by the onboarding): run <code>mk8 onboard kiwi</code>.</li>
                    <li><strong>An older installation in <code>~/.mk8</code></strong> (MK8 and Kiwi in one folder): move it away, keeping what you want from its <code>projects/Kiwi</code>, and run the installer again.</li>
                    <li><strong>Slow first boot:</strong> JBang downloads Maven dependencies and caches compiled classes on the first run; subsequent starts are fast.</li>
                    <li><strong>Running multiple instances:</strong> set <code>MK8_SOCKET=/tmp/mk8/custom.sock</code> (or <code>-Dmk8.socket=...</code>) to isolate buses.</li>
                  </ul>
                </article>
                """;
    }

    private static String installPt() {
        return """
                <article>
                  <div class="page-banner">
                    <img class="page-mascot" src="/img/kiwi-install.jpg" alt="Mascote Kiwi pronto para instalar" width="80" height="80" loading="lazy">
                    <div>
                      <h1>Instalar MK8 &amp; Kiwi — Quickstart</h1>
                      <p class="lead" style="margin:0;">
                        Configure o microkernel MK8 e a aplicação multi-agente Kiwi no Windows, macOS ou Linux.
                        Cada plugin roda em seu próprio processo do SO via <strong>JBang</strong> sobre Java 26+.
                      </p>
                    </div>
                  </div>

                  <h2>1. Pré-requisitos</h2>
                  <ul>
                    <li><strong>JDK 26 ou superior</strong> (<code>java -version</code>) &mdash; instalado automaticamente no Windows via <code>winget</code> se faltar.</li>
                    <li><strong>JBang</strong> no <code>PATH</code> (<code>jbang version</code>) &mdash; instalado automaticamente pelo script se faltar.</li>
                    <li><strong>git</strong> (<code>git --version</code>) &mdash; instalado automaticamente no Windows via <code>winget</code> se faltar; no macOS/Linux, instale antes (<code>brew install git</code>, <code>apt install git</code>).</li>
                    <li><strong>Chave de LLM:</strong> os agentes do Kiwi usam OpenRouter por padrão (<code>OPENROUTER_API_KEY</code>) ou qualquer provedor compatível com OpenAI.</li>
                    <li><strong>Opcional:</strong> <code>BRAVE_API_KEY</code> (busca web) e Token de Bot do Telegram.</li>
                  </ul>

                  <section id="install" class="install-box" aria-labelledby="install-heading" style="margin-block: 1.5rem;">
                    <h2 id="install-heading">2. Instalação em Um Comando</h2>
                    <div class="tab-list" role="tablist" aria-label="Opções de instalação">
                      <button id="tab-win" class="tab-btn" type="button" role="tab" aria-selected="true" aria-controls="panel-win" data-os="windows">Windows (PowerShell)</button>
                      <button id="tab-unix" class="tab-btn" type="button" role="tab" aria-selected="false" aria-controls="panel-unix" data-os="unix">macOS / Linux (Bash)</button>
                      <button id="tab-zip" class="tab-btn" type="button" role="tab" aria-selected="false" aria-controls="panel-zip" data-os="zip">Manual (git)</button>
                    </div>

                    <div id="panel-win" role="tabpanel" aria-labelledby="tab-win">
                      <div class="cmd-row">
                        <pre><code id="cmd-win">irm https://mk8.tools/install.ps1 | iex</code></pre>
                        <button class="btn btn-primary" type="button" data-copy-target="cmd-win" data-status-target="copy-install-status" data-default-label="Copiar" data-copied-label="Copiado!">Copiar</button>
                      </div>
                    </div>

                    <div id="panel-unix" role="tabpanel" aria-labelledby="tab-unix" hidden>
                      <div class="cmd-row">
                        <pre><code id="cmd-unix">curl -fsSL https://mk8.tools/install.sh | bash</code></pre>
                        <button class="btn btn-primary" type="button" data-copy-target="cmd-unix" data-status-target="copy-install-status" data-default-label="Copiar" data-copied-label="Copiado!">Copiar</button>
                      </div>
                    </div>

                    <div id="panel-zip" role="tabpanel" aria-labelledby="tab-zip" hidden>
                      <p>O que o instalador faz, à mão: a plataforma na última versão, depois o Kiwi a partir da receita.</p>
                      <pre><code>git clone https://github.com/gazolla/MK8.git ~/.mk8/platform
cd ~/.mk8/platform
git checkout $(git describe --tags --abbrev=0)
jbang mk8 new kiwi kiwi
jbang mk8 start kiwi</code></pre>
                    </div>
                    <span id="copy-install-status" class="visually-hidden" aria-live="polite"></span>
                    __MK8_INSTALL_META__
                  </section>

                  <h2>3. O que o instalador faz</h2>
                  <ol>
                    <li>Verifica JDK 26+, git e JBang (instalando o que puder se faltar).</li>
                    <li>Põe a plataforma MK8 na última versão (uma tag <code>vX.Y.Z</code> de <code>https://github.com/gazolla/MK8.git</code>) em <code>~/.mk8/platform</code>, ao lado do cache de pacotes <code>~/.mk8/cache</code>.</li>
                    <li>Monta o Kiwi a partir da receita no mk8.tools (<code>jbang mk8 new kiwi kiwi</code>): cada plugin baixado e conferido pelo SHA-256, compilado, iniciado e testado antes de <code>~/.mk8/platform/projects/kiwi</code> existir; depois oferece o onboarding.</li>
                    <li>Cria dois comandos em <code>%USERPROFILE%\\.kiwi\\bin</code> (Windows) ou <code>~/.local/bin</code> (macOS/Linux): <code>kiwi</code> inicia o Kiwi, <code>mk8</code> roda qualquer comando da plataforma de qualquer pasta.</li>
                    <li>Rode de novo para atualizar o MK8 para a versão mais nova; o Kiwi fica como está.</li>
                  </ol>

                  <h2>4. Primeiro Boot, Dependências &amp; Onboarding</h2>
                  <p>Inicie o Kiwi e configure as dependências (chave de LLM, segredos do Vault, Telegram, navegador) quando quiser:</p>
                  <pre><code># Iniciar o Kiwi (sem chaves ainda, ele oferece o onboarding antes)
kiwi

# Configurar chave de LLM, variáveis dos plugins, Telegram, segredos do Vault e navegador
mk8 onboard kiwi
mk8 onboard kiwi --check

# Outras aplicações a partir de receitas do mk8.tools
mk8 recipes
mk8 apps</code></pre>
                  <p><code>mk8 &lt;comando&gt;</code> é o <code>jbang mk8 &lt;comando&gt;</code> rodado dentro de <code>~/.mk8/platform</code> &mdash; lá, <code>jbang mk8 onboard kiwi</code> faz o mesmo.</p>

                  <h2>5. Projetos Demo do MK8</h2>
                  <p>Quer testar a camada estrutural do microkernel MK8 antes de rodar o Kiwi completo? A partir de <code>~/.mk8/platform</code>:</p>
                  <div tabindex="0" role="region" aria-labelledby="demos-caption" class="table-wrapper" style="margin-block-end: 1.5rem;">
                    <table>
                      <caption id="demos-caption" class="visually-hidden">Projetos demo do MK8</caption>
                      <thead>
                        <tr>
                          <th>Comando</th>
                          <th>O que demonstra</th>
                        </tr>
                      </thead>
                      <tbody>
                        <tr>
                          <th><code>jbang projects/SimpleProject/Start.java</code></th>
                          <td data-label="Demonstra">Dois plugins trocando eventos puros via UDS</td>
                        </tr>
                        <tr>
                          <th><code>jbang projects/PluginProject/Start.java</code></th>
                          <td data-label="Demonstra">Plugins construídos sobre o SDK <code>PluginBase</code></td>
                        </tr>
                        <tr>
                          <th><code>jbang projects/InterceptorsProject/Start.java</code></th>
                          <td data-label="Demonstra">Tool, agente e cache/colapso de idempotência</td>
                        </tr>
                        <tr>
                          <th><code>jbang projects/BlackboardProject/Start.java</code></th>
                          <td data-label="Demonstra">Plugins compartilhando estado pelo Blackboard</td>
                        </tr>
                        <tr>
                          <th><code>jbang projects/ChatAI/Start.java</code></th>
                          <td data-label="Demonstra">Chat mínimo no terminal com LLM</td>
                        </tr>
                      </tbody>
                    </table>
                  </div>

                  <h2>6. Troubleshooting</h2>
                  <ul>
                    <li><strong>Comando <code>kiwi</code> não encontrado no Windows:</strong> abra uma nova janela do PowerShell para carregar o <code>PATH</code> atualizado.</li>
                    <li><strong>Comando <code>kiwi</code> não encontrado no macOS/Linux:</strong> adicione <code>~/.local/bin</code> ao seu <code>PATH</code>.</li>
                    <li><strong>Páginas web, PDFs e gráficos:</strong> precisam de um navegador (Edge/Chrome, ou o Chromium baixado pelo onboarding): rode <code>mk8 onboard kiwi</code>.</li>
                    <li><strong>Uma instalação antiga em <code>~/.mk8</code></strong> (MK8 e Kiwi numa pasta só): tire-a do caminho, guardando o que quiser do <code>projects/Kiwi</code>, e rode o instalador de novo.</li>
                    <li><strong>Primeira execução demorada:</strong> o JBang baixa dependências Maven e gera cache na primeira vez; os próximos boots são rápidos.</li>
                    <li><strong>Múltiplas instâncias:</strong> defina <code>MK8_SOCKET=/tmp/mk8/custom.sock</code> (ou <code>-Dmk8.socket=...</code>) para isolar barramentos.</li>
                  </ul>
                </article>
                """;
    }

    private static String docsEn() {
        return """
                <article>
                  <div class="page-banner">
                    <img class="page-mascot" src="/img/kiwi-docs.jpg" alt="Kiwi mascot reading manual" width="80" height="80" loading="lazy">
                    <div>
                      <h1>MK8 Architecture, UDS Bus &amp; Plugin Contract</h1>
                      <p class="lead" style="margin:0;">
                        MK8 follows a <strong>hub-and-spoke</strong> architecture: the Kernel is the single meeting point, and every plugin
                        is an independent OS process. All communication flows through the bus as JSON event frames.
                      </p>
                    </div>
                  </div>

                  <h2>1. Three-Layer Architecture</h2>
                  <figure class="docs-figure">
                    <img src="/img/docs-hub-spoke.jpg" alt="MK8 Architecture Hub-and-Spoke Blueprint: KERNEL and Interceptors connected to isolated PLUGINS" width="1280" height="720" loading="lazy">
                    <figcaption>Hub-and-spoke isolation: all inter-process communication passes through the minimal <code>KERNEL</code> bus; a crash in one plugin never takes down the others.</figcaption>
                  </figure>
                  <pre><code>┌──────────────────────────────────────────────────────────┐
│  LAYER 3 — PLUGINS (projects/Kiwi, tools, agents)        │
│  Independent OS processes with business logic.           │
├──────────────────────────────────────────────────────────┤
│  LAYER 2 — INTERCEPTORS                                  │
│  Idempotency, capability routing, bidding auctions,      │
│  lifecycle (spawn/kill), blackboard, and logs.           │
├──────────────────────────────────────────────────────────┤
│  LAYER 1 — KERNEL (UDS Bus)                              │
│  Accepts UDS connections, reads frames, routes by type.  │
└──────────────────────────────────────────────────────────┘</code></pre>
                  <p>
                    <strong>Decoupling rule:</strong> dependencies point down only. The Kernel holds no plugin or project IDs;
                    the shared agent runtime (<code>agent/</code>) discovers tools dynamically via <code>system.capability.list</code>;
                    plugins never read each other's files.
                  </p>

                  <h2>2. UDS Bus &amp; Length-Prefixed Framing</h2>
                  <p>
                    Physical transport uses <strong>Unix Domain Sockets (UDS)</strong> (<code>-Dmk8.socket</code>, <code>MK8_SOCKET</code>, or
                    <code>/tmp/mk8/kernel.sock</code>), bypassing TCP stack overhead. Every message travels as a length-prefixed frame:
                  </p>
                  <pre><code>[ Length Header: 4 bytes big-endian int32 ] [ Payload: N bytes UTF-8 JSON (KernelEvent) ]</code></pre>
                  <figure class="docs-figure">
                    <img src="/img/docs-uds-frame.jpg" alt="Plugin – Kernel UDS Communication: The Frame — 4-byte length prefix plus UTF-8 JSON payload for one KernelEvent" width="1280" height="720" loading="lazy">
                    <figcaption>Binary wire framing over UDS: each <code>KernelEvent</code> travels as a length-prefixed frame (<code>4 bytes length</code> + UTF-8 JSON payload) handled cleanly with Virtual Threads.</figcaption>
                  </figure>

                  <h2>3. Universal <code>KernelEvent</code> Envelope</h2>
                  <pre><code>{
  "id": "uuid",
  "type": "capability.invoke",
  "payload": "{\\"name\\":\\"tool.weather.get\\",\\"city\\":\\"New York\\"}",
  "source": "assistant",
  "correlationId": "abc-123",
  "sessionId": "session-1",
  "workflowId": "wf-456",
  "replyTo": null,
  "traceId": "trace-789",
  "spanId": "span-001",
  "timestamp": "2026-12-10T10:00:00.000"
}</code></pre>
                  <ul>
                    <li><strong>Exact &amp; prefix pub/sub:</strong> exact subscriptions (<code>exactRoutes</code>) or prefix wildcards (<code>logs.*</code>).</li>
                    <li><strong>Direct delivery:</strong> <code>message.&lt;pluginId&gt;</code> events route point-to-point without broadcast.</li>
                    <li><strong>Async replies:</strong> <code>pendingRoutes</code> maps <code>correlationId</code> back to the calling plugin.</li>
                  </ul>

                  <h2>4. Kernel Interceptor Chain</h2>
                  <figure class="docs-figure">
                    <img src="/img/docs-uds-pipeline.jpg" alt="MK8 UDS Binary Framing (4B + JSON) flowing through the 6 Kernel Interceptors" width="1280" height="720" loading="lazy">
                    <figcaption>Transport &amp; pipeline: independent JVMs exchange <code>4-byte length + JSON</code> frames over a Unix Domain Socket (no TCP ports) through 6 kernel interceptors.</figcaption>
                  </figure>
                  <div tabindex="0" role="region" aria-labelledby="interceptors-caption" class="table-wrapper" style="margin-block-end: 1.5rem;">
                    <table>
                      <caption id="interceptors-caption" class="visually-hidden">Core MK8 Interceptors</caption>
                      <thead>
                        <tr>
                          <th>Interceptor</th>
                          <th>Responsibility</th>
                        </tr>
                      </thead>
                      <tbody>
                        <tr>
                          <th><code>IdempotencyInterceptor</code></th>
                          <td data-label="Responsibility">Caches and collapses calls for tools with <code>"idempotent": true</code> (enforcing <code>cacheScope</code> when <code>secrets</code> are declared).</td>
                        </tr>
                        <tr>
                          <th><code>CapabilityInterceptor</code></th>
                          <td data-label="Responsibility">Maintains the capability catalog, resolves <code>capability.invoke</code>, and supports provider auctions.</td>
                        </tr>
                        <tr>
                          <th><code>PluginInterceptor</code></th>
                          <td data-label="Responsibility">Manages process lifecycle and spawns on-demand plugins declared in <code>plugin.json</code>.</td>
                        </tr>
                        <tr>
                          <th><code>BlackboardInterceptor</code></th>
                          <td data-label="Responsibility">Key-value store scoped by session, workflow, or globally.</td>
                        </tr>
                        <tr>
                          <th><code>LogInterceptor</code></th>
                          <td data-label="Responsibility">Captures and distributes diagnostic and audit events on the bus.</td>
                        </tr>
                      </tbody>
                    </table>
                  </div>

                  <h2>5. Plugin anatomy</h2>
                  <p>
                    No annotations, no framework: every MK8 plugin pairs a declarative <code>plugin.json</code> contract
                    with a standalone JVM handler wired through <code>PluginBase.run(...)</code>. The kernel discovers
                    the capability, starts the process <code>on-demand</code> over UDS, routes matching
                    <code>KernelEvent</code> messages, and stops it after <code>idleTimeoutSeconds</code> (5 idle minutes by default).
                  </p>
                  <figure class="docs-figure">
                    <img src="/img/docs-plugin-anatomy.jpg" alt="MK8 Plugin Anatomy: plugin.json declarative contract paired with WeatherTool.java UDS handler" width="1280" height="720" loading="lazy">
                    <figcaption>A real MK8 plugin: <code>plugin.json</code> declares lifecycle and capabilities while <code>WeatherTool.java</code> handles events via <code>PluginBase.run</code>.</figcaption>
                  </figure>

                  <h2>6. Kiwi &amp; Safe Plugin Installation</h2>
                  <p>
                    <strong>Kiwi</strong> (<code>projects/Kiwi/</code>) is MK8's flagship multi-agent system, featuring
                    <code>Boot.java</code>, <code>Onboard.java</code>, <code>Start.java</code>, persistent services in <code>system/</code>
                    (<code>context</code>, <code>vault</code>, <code>workflows</code>, <code>dashboard</code>, <code>telegram</code>, <code>budget</code>),
                    and tools in <code>tools/</code>. When installing from <code>mk8.tools</code>, Kiwi's <code>PluginInstallerTool</code>
                    runs <code>staging → prebuild → smokeGate</code> on an isolated kernel and requires explicit owner approval before activation.
                  </p>
                  <figure class="docs-figure">
                    <img src="/img/docs-kiwi-ecosystem.jpg" alt="Kiwi 28-Plugin Multi-Process Ecosystem around the MK8 Kernel: 8 Agents, 11 System Services, 9 Tools" width="1280" height="720" loading="lazy">
                    <figcaption>The Kiwi application built on MK8: 28 isolated plugin processes (8 Agents, 11 System services, 9 Tools), each connected via the same UDS kernel bus.</figcaption>
                  </figure>
                  <figure class="docs-figure">
                    <img src="/img/docs-r4-pipeline.jpg" alt="Kiwi R4 Self-Building Pipeline: Assistant, Creator, Coder, Review, Installer, and Catalog" width="1280" height="720" loading="lazy">
                    <figcaption>Self-extension &amp; safe installation pipeline (Route R4): natural-language request → Java code generation &amp; review → isolated smoke test → live capability catalog.</figcaption>
                  </figure>

                  <h2>7. Plugin Types &amp; <code>plugin.json</code> Contract</h2>
                  <div tabindex="0" role="region" aria-labelledby="types-caption" class="table-wrapper" style="margin-block-end: 1.5rem;">
                    <table>
                      <caption id="types-caption" class="visually-hidden">Supported MK8 plugin types</caption>
                      <thead>
                        <tr>
                          <th>Type</th>
                          <th>Required entry</th>
                          <th>triggerEvent rule</th>
                        </tr>
                      </thead>
                      <tbody>
                        <tr>
                          <th><code>tool</code></th>
                          <td data-label="Required entry"><code>.java</code> file in <code>launch.command</code> (extending <code>PluginBase</code> via <code>//SOURCES</code>)</td>
                          <td data-label="triggerEvent rule">Required on every capability</td>
                        </tr>
                        <tr>
                          <th><code>system</code></th>
                          <td data-label="Required entry"><code>.java</code> file in <code>launch.command</code> (persistent service)</td>
                          <td data-label="triggerEvent rule">Required on every capability</td>
                        </tr>
                        <tr>
                          <th><code>agent</code></th>
                          <td data-label="Required entry"><code>persona.md</code> (executed by shared <code>agent/Agent.java</code> runtime)</td>
                          <td data-label="triggerEvent rule">Forbidden on capabilities</td>
                        </tr>
                      </tbody>
                    </table>
                  </div>

                  <h3>Minimal <code>plugin.json</code> Example</h3>
                  <pre><code>{
  "id": "weather-tool",
  "type": "tool",
  "version": "1.0.0",
  "description": "Weather forecast via Open-Meteo.",
  "launch": {
    "command": ["jbang", "WeatherTool.java"]
  },
  "capabilities": [
    {
      "name": "tool.weather.get",
      "description": "Get forecast by city.",
      "triggerEvent": "tool.weather.get",
      "idempotent": true,
      "inputSchema": { "type": "object", "properties": { "city": { "type": "string" } } },
      "outputSchema": { "type": "object" },
      "tags": ["weather"]
    }
  ]
}</code></pre>

                  <h3>Upload Security Rules (<code>mk8.tools</code>)</h3>
                  <ul>
                    <li>Every bundle must include a non-empty <code>README.md</code> (in English), rendered on the plugin detail page.</li>
                    <li>Maximum bundle size of <strong>5 MB</strong> per <code>.zip</code> (protected against Zip Slip and Zip Bombs).</li>
                    <li>Hidden files, compiled/native binaries, shell/OS scripts, databases/keys, and literal secrets are rejected.</li>
                    <li>What runs is what was published: <code>launch.command</code> / <code>setup.command</code> must run local <code>jbang &lt;file&gt;.java</code> (or <code>java</code>) with no URLs, fixed Maven Central <code>//DEPS</code> only, and no <code>//REPOS</code>, remote <code>//SOURCES</code>/<code>//FILES</code>, JVM agents, or <code>@Grab</code>. See <a href="/security">Security</a>.</li>
                    <li>Capabilities with <code>idempotent: true</code> and non-empty <code>secrets</code> must declare <code>cacheScope</code> (<code>"session"</code> or <code>"global"</code>).</li>
                  </ul>

                  <p class="hint">
                    Official reference: <a href="https://github.com/gazolla/MK8" rel="noopener noreferrer">github.com/gazolla/MK8</a>
                  </p>
                </article>
                """;
    }

    private static String docsPt() {
        return """
                <article>
                  <div class="page-banner">
                    <img class="page-mascot" src="/img/kiwi-docs.jpg" alt="Mascote Kiwi lendo manual" width="80" height="80" loading="lazy">
                    <div>
                      <h1>Arquitetura MK8, Barramento UDS &amp; Contrato de Plugins</h1>
                      <p class="lead" style="margin:0;">
                        O MK8 segue uma arquitetura <strong>hub-and-spoke</strong>: o Kernel é o único ponto de encontro, e cada plugin
                        é um processo independente do sistema operacional. Toda comunicação passa pelo barramento em forma de eventos JSON.
                      </p>
                    </div>
                  </div>

                  <h2>1. Arquitetura em 3 Camadas</h2>
                  <figure class="docs-figure">
                    <img src="/img/docs-hub-spoke.jpg" alt="Blueprint da Arquitetura Hub-and-Spoke MK8: KERNEL e Interceptors conectados a PLUGINS isolados" width="1280" height="720" loading="lazy">
                    <figcaption>Isolamento hub-and-spoke: toda comunicação passa pelo barramento mínimo do <code>KERNEL</code>; a queda de um plugin não derruba os demais processos.</figcaption>
                  </figure>
                  <pre><code>┌──────────────────────────────────────────────────────────┐
│  CAMADA 3 — PLUGINS (projects/Kiwi, tools, agents)       │
│  Processos independentes com lógica de negócio.          │
├──────────────────────────────────────────────────────────┤
│  CAMADA 2 — INTERCEPTORS                                 │
│  Idempotência, roteamento de capabilities, leilão,       │
│  ciclo de vida (spawn/kill), blackboard e logs.          │
├──────────────────────────────────────────────────────────┤
│  CAMADA 1 — KERNEL (Barramento UDS)                      │
│  Aceita conexões UDS, lê frames e roteia por tipo.       │
└──────────────────────────────────────────────────────────┘</code></pre>
                  <p>
                    <strong>Regra de desacoplamento:</strong> dependências apontam apenas para baixo. O Kernel não conhece IDs de
                    projetos ou plugins; o runtime de agentes (<code>agent/</code>) descobre ferramentas dinamicamente via
                    <code>system.capability.list</code>; plugins nunca leem arquivos uns dos outros.
                  </p>

                  <h2>2. Barramento UDS &amp; Protocolo de Frames</h2>
                  <p>
                    A comunicação usa <strong>Unix Domain Sockets (UDS)</strong> (<code>-Dmk8.socket</code>, <code>MK8_SOCKET</code> ou
                    <code>/tmp/mk8/kernel.sock</code>), evitando a sobrecarga da pilha TCP. Cada mensagem trafega em um frame com
                    prefixo de tamanho:
                  </p>
                  <pre><code>[ Length Header: 4 bytes big-endian int32 ] [ Payload: N bytes JSON UTF-8 (KernelEvent) ]</code></pre>
                  <figure class="docs-figure">
                    <img src="/img/docs-uds-frame.jpg" alt="Comunicação Plugin – Kernel via UDS: O Frame — prefixo de 4 bytes com tamanho mais payload JSON UTF-8 de um KernelEvent" width="1280" height="720" loading="lazy">
                    <figcaption>Framing binário no UDS: cada <code>KernelEvent</code> trafega em um frame com prefixo de tamanho (<code>4 bytes length</code> + payload JSON UTF-8), tratado de forma simples com Virtual Threads.</figcaption>
                  </figure>

                  <h2>3. Envelope Universal <code>KernelEvent</code></h2>
                  <pre><code>{
  "id": "uuid",
  "type": "capability.invoke",
  "payload": "{\\"name\\":\\"tool.weather.get\\",\\"city\\":\\"São Paulo\\"}",
  "source": "assistant",
  "correlationId": "abc-123",
  "sessionId": "session-1",
  "workflowId": "wf-456",
  "replyTo": null,
  "traceId": "trace-789",
  "spanId": "span-001",
  "timestamp": "2026-12-10T10:00:00.000"
}</code></pre>
                  <ul>
                    <li><strong>Pub/Sub exato e por prefixo:</strong> assinaturas exatas (<code>exactRoutes</code>) ou curinga de prefixo (<code>logs.*</code>).</li>
                    <li><strong>Entrega direta:</strong> eventos <code>message.&lt;pluginId&gt;</code> entregam ponto a ponto sem broadcast.</li>
                    <li><strong>Resposta assíncrona:</strong> <code>pendingRoutes</code> mapeia <code>correlationId</code> ao plugin de origem.</li>
                  </ul>

                  <h2>4. Cadeia de Interceptors do Kernel</h2>
                  <figure class="docs-figure">
                    <img src="/img/docs-uds-pipeline.jpg" alt="Frames binários (4B + JSON) via Unix Domain Socket atravessando os 6 Interceptors do Kernel MK8" width="1280" height="720" loading="lazy">
                    <figcaption>Transporte e pipeline: JVMs independentes trocam frames <code>4 bytes + JSON</code> via Unix Domain Socket (sem portas TCP) passando pelos 6 interceptors do kernel.</figcaption>
                  </figure>
                  <div tabindex="0" role="region" aria-labelledby="interceptors-caption" class="table-wrapper" style="margin-block-end: 1.5rem;">
                    <table>
                      <caption id="interceptors-caption" class="visually-hidden">Interceptors principais do MK8</caption>
                      <thead>
                        <tr>
                          <th>Interceptor</th>
                          <th>Responsabilidade</th>
                        </tr>
                      </thead>
                      <tbody>
                        <tr>
                          <th><code>IdempotencyInterceptor</code></th>
                          <td data-label="Responsabilidade">Cache e colapso de chamadas para tools com <code>"idempotent": true</code> (respeitando <code>cacheScope</code> quando há <code>secrets</code>).</td>
                        </tr>
                        <tr>
                          <th><code>CapabilityInterceptor</code></th>
                          <td data-label="Responsabilidade">Mantém o catálogo de capabilities, resolve <code>capability.invoke</code> e suporta leilão entre provedores.</td>
                        </tr>
                        <tr>
                          <th><code>PluginInterceptor</code></th>
                          <td data-label="Responsabilidade">Gerencia ciclo de vida e faz spawn sob demanda de plugins declarados em <code>plugin.json</code>.</td>
                        </tr>
                        <tr>
                          <th><code>BlackboardInterceptor</code></th>
                          <td data-label="Responsabilidade">Armazenamento chave-valor compartilhado por sessão, workflow ou escopo global.</td>
                        </tr>
                        <tr>
                          <th><code>LogInterceptor</code></th>
                          <td data-label="Responsabilidade">Captura e distribui eventos de diagnóstico e auditoria no barramento.</td>
                        </tr>
                      </tbody>
                    </table>
                  </div>

                  <h2>5. Anatomia de um Plugin</h2>
                  <p>
                    Sem annotations e sem framework: cada plugin MK8 combina um contrato declarativo <code>plugin.json</code>
                    com um handler JVM independente conectado via <code>PluginBase.run(...)</code>. O kernel descobre
                    a capability, inicia o processo em modo <code>on-demand</code> sobre UDS, roteia mensagens
                    <code>KernelEvent</code> compatíveis e encerra o processo após <code>idleTimeoutSeconds</code> (5 minutos ociosos por padrão).
                  </p>
                  <figure class="docs-figure">
                    <img src="/img/docs-plugin-anatomy.jpg" alt="Anatomia de um Plugin MK8: contrato declarativo plugin.json pareado com o handler UDS WeatherTool.java" width="1280" height="720" loading="lazy">
                    <figcaption>Um plugin MK8 real: <code>plugin.json</code> declara ciclo de vida e capabilities enquanto <code>WeatherTool.java</code> trata eventos com <code>PluginBase.run</code>.</figcaption>
                  </figure>

                  <h2>6. Kiwi &amp; Instalação Segura de Plugins</h2>
                  <p>
                    O <strong>Kiwi</strong> (<code>projects/Kiwi/</code>) é a distro multi-agente principal do MK8, composta por
                    <code>Boot.java</code>, <code>Onboard.java</code>, <code>Start.java</code>, serviços persistentes em <code>system/</code>
                    (<code>context</code>, <code>vault</code>, <code>workflows</code>, <code>dashboard</code>, <code>telegram</code>, <code>budget</code>)
                    e ferramentas em <code>tools/</code>. Ao instalar um plugin do <code>mk8.tools</code>, o <code>PluginInstallerTool</code>
                    executa <code>staging → prebuild → smokeGate</code> em um kernel isolado e exige aprovação explícita do dono antes de ativar.
                  </p>
                  <figure class="docs-figure">
                    <img src="/img/docs-kiwi-ecosystem.jpg" alt="Ecossistema Multi-Processo do Kiwi com 28 Plugins sobre o MK8: 8 Agents, 11 System, 9 Tools" width="1280" height="720" loading="lazy">
                    <figcaption>A aplicação Kiwi construída sobre o MK8: 28 processos isolados (8 Agents, 11 serviços System e 9 Tools) roteados pelo mesmo barramento UDS.</figcaption>
                  </figure>
                  <figure class="docs-figure">
                    <img src="/img/docs-r4-pipeline.jpg" alt="Pipeline R4 de Autoinstalação do Kiwi: Assistant, Creator, Coder, Review, Installer e Catalog" width="1280" height="720" loading="lazy">
                    <figcaption>Ciclo de extensão segura (Rota R4): pedido em linguagem natural → geração e revisão do código Java → build e smoke test isolados → catálogo de capabilities.</figcaption>
                  </figure>

                  <h2>7. Tipos de Plugin &amp; Contrato <code>plugin.json</code></h2>
                  <div tabindex="0" role="region" aria-labelledby="types-caption" class="table-wrapper" style="margin-block-end: 1.5rem;">
                    <table>
                      <caption id="types-caption" class="visually-hidden">Tipos suportados de plugins MK8</caption>
                      <thead>
                        <tr>
                          <th>Tipo</th>
                          <th>Entrada obrigatória</th>
                          <th>Regra de triggerEvent</th>
                        </tr>
                      </thead>
                      <tbody>
                        <tr>
                          <th><code>tool</code></th>
                          <td data-label="Entrada">Arquivo <code>.java</code> em <code>launch.command</code> (estendendo <code>PluginBase</code> via <code>//SOURCES</code>)</td>
                          <td data-label="triggerEvent">Obrigatório em cada capability</td>
                        </tr>
                        <tr>
                          <th><code>system</code></th>
                          <td data-label="Entrada">Arquivo <code>.java</code> em <code>launch.command</code> (serviço persistente)</td>
                          <td data-label="triggerEvent">Obrigatório em cada capability</td>
                        </tr>
                        <tr>
                          <th><code>agent</code></th>
                          <td data-label="Entrada"><code>persona.md</code> (executado pelo runtime compartilhado <code>agent/Agent.java</code>)</td>
                          <td data-label="triggerEvent">Proibido em capabilities</td>
                        </tr>
                      </tbody>
                    </table>
                  </div>

                  <h3>Exemplo mínimo de <code>plugin.json</code></h3>
                  <pre><code>{
  "id": "weather-tool",
  "type": "tool",
  "version": "1.0.0",
  "description": "Previsão do tempo via Open-Meteo.",
  "launch": {
    "command": ["jbang", "WeatherTool.java"]
  },
  "capabilities": [
    {
      "name": "tool.weather.get",
      "description": "Consulta previsão por cidade.",
      "triggerEvent": "tool.weather.get",
      "idempotent": true,
      "inputSchema": { "type": "object", "properties": { "city": { "type": "string" } } },
      "outputSchema": { "type": "object" },
      "tags": ["weather"]
    }
  ]
}</code></pre>

                  <h3>Critérios de Segurança no Upload (<code>mk8.tools</code>)</h3>
                  <ul>
                    <li>Todo pacote deve incluir um <code>README.md</code> não vazio (em inglês), exibido na página do plugin.</li>
                    <li>Limite máximo de <strong>5 MB</strong> por pacote <code>.zip</code> (proteção contra Zip Slip e Zip Bomb).</li>
                    <li>Arquivos ocultos, binários/bibliotecas nativas, scripts de SO, bancos/chaves e segredos literais são rejeitados.</li>
                    <li>O que roda é o que foi publicado: <code>launch.command</code> e <code>setup.command</code> devem executar apenas <code>jbang &lt;arquivo&gt;.java</code> (ou <code>java</code>) local sem URLs, com <code>//DEPS</code> fixos no Maven Central e sem <code>//REPOS</code>, URLs em <code>//SOURCES</code>/<code>//FILES</code>, agentes JVM ou <code>@Grab</code>. Veja <a href="/security?lang=pt">Segurança</a>.</li>
                    <li>Capabilities com <code>idempotent: true</code> e <code>secrets</code> não vazio exigem <code>cacheScope</code> (<code>"session"</code> ou <code>"global"</code>).</li>
                  </ul>

                  <p class="hint">
                    Referência oficial: <a href="https://github.com/gazolla/MK8" rel="noopener noreferrer">github.com/gazolla/MK8</a>
                  </p>
                </article>
                """;
    }

    private static String t(Lang lang, String en, String pt) {
        return lang == Lang.PT ? pt : en;
    }

    private static String currentAttr(String activePath, String target) {
        return target.equals(activePath) ? " aria-current=\"page\"" : "";
    }

    private static String avatarImg(String url, String username) {
        String safe = safeImgSrc(url);
        if (safe.isEmpty()) {
            return "";
        }
        return "<img class=\"avatar\" src=\"" + esc(safe) + "\" alt=\"" + esc(username) + "\" width=\"20\" height=\"20\" loading=\"lazy\">";
    }

    private static String safeHref(String url) {
        if (url == null || url.isBlank()) {
            return "#";
        }
        String trimmed = url.trim();
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://") || trimmed.startsWith("/")) {
            return trimmed;
        }
        return "#";
    }

    private static String safeImgSrc(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        String trimmed = url.trim();
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://") || trimmed.startsWith("/")) {
            return trimmed;
        }
        return "";
    }

    private String renderMarkdown(String md) {
        Node doc = mdParser.parse(md);
        return mdHtml.render(doc);
    }

    private String prettyJson(JsonNode node) {
        if (node == null || node.isNull()) {
            return "{}";
        }
        try {
            return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(node);
        } catch (Exception e) {
            return node.toString();
        }
    }

    public static String esc(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
