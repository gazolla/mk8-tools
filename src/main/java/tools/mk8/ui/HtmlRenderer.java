package tools.mk8.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import tools.mk8.model.Models.*;
import tools.mk8.service.SessionService;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Server-side HTML renderer with strict XSS escaping and modern responsive semantics.
 */
public class HtmlRenderer {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    private final ObjectMapper mapper;
    private final Parser mdParser = Parser.builder().build();
    private final org.commonmark.renderer.html.HtmlRenderer mdHtml = org.commonmark.renderer.html.HtmlRenderer.builder()
            .escapeHtml(true)
            .sanitizeUrls(true)
            .build();

    public HtmlRenderer(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public String renderHome(PluginPage recent, SessionService.SessionUser user) {
        StringBuilder cards = new StringBuilder();
        if (recent.items().isEmpty()) {
            cards.append("""
                    <div class="card">
                      <h3>Nenhum plugin publicado ainda</h3>
                      <p class="lead">Seja o primeiro a publicar um plugin MK8/Kiwi usando sua conta GitHub.</p>
                      <div class="actions-row"><a class="btn btn-primary" href="/publish">Publicar plugin</a></div>
                    </div>
                    """);
        } else {
            cards.append("<div class=\"grid\">");
            for (PluginSummary p : recent.items()) {
                cards.append(renderPluginCard(p));
            }
            cards.append("</div>");
        }

        String body = """
                <section class="hero">
                  <div class="hero-pill">
                    <span aria-hidden="true">⚡</span>
                    <span>Microkernel Java 21+ / JBang orientado a eventos sobre UDS</span>
                  </div>
                  <h1>MK8 MicroKernel &amp;<br>Kiwi Plugin Registry</h1>
                  <p class="lead">
                    Processos independentes (<code>tool</code>, <code>agent</code> e <code>system</code>) descobrem e invocam
                    capabilities uns dos outros sobre <strong>Unix Domain Sockets (UDS)</strong> usando frames JSON &mdash;
                    sem dependências em tempo de compilação ou service registry externo.
                  </p>
                  <div class="actions-row">
                    <a class="btn btn-primary" href="/plugins">Explorar catálogo →</a>
                    <a class="btn btn-ghost" href="/docs">Arquitetura &amp; Docs</a>
                    <a class="btn btn-ghost" href="/publish">Publicar plugin</a>
                  </div>
                  <div class="hero-trust">
                    <span>✓ Frames UDS binários + JSON</span>
                    <span>·</span>
                    <span>✓ Cadeia de 5 Interceptors</span>
                    <span>·</span>
                    <span>✓ Verificação SHA-256 no Kiwi</span>
                  </div>
                </section>

                <section aria-labelledby="arch-heading" style="margin-block-end: 2rem;">
                  <h2 id="arch-heading">Como o MK8 funciona (3 Camadas)</h2>
                  <div class="arch-stack">
                    <div class="layer-card">
                      <h3>Camada 3 &mdash; Plugins &amp; Kiwi</h3>
                      <p>Processos isolados do SO (<code>tools</code>, <code>agents</code> em Markdown sem Java próprio, e serviços <code>system</code>). No <strong>Kiwi</strong>, agentes e ferramentas operam sobre o barramento com aprovação do dono, vault de segredos e workflows persistentes.</p>
                    </div>
                    <div class="layer-card">
                      <h3>Camada 2 &mdash; Cadeia de Interceptors</h3>
                      <p>Pipeline de inteligência no barramento: <code>IdempotencyInterceptor</code> (cache e colapso de chamadas), <code>CapabilityInterceptor</code> (catálogo e leilão), <code>PluginInterceptor</code> (spawn sob demanda), <code>BlackboardInterceptor</code> e <code>LogInterceptor</code>.</p>
                    </div>
                    <div class="layer-card">
                      <h3>Camada 1 &mdash; Kernel (Barramento UDS)</h3>
                      <p>Servidor UDS puro com tabelas de roteamento (<code>exactRoutes</code>, <code>prefixRoutes</code>, <code>byPluginId</code>, <code>pendingRoutes</code>) e frames binários com prefixo de 4 bytes + JSON <code>KernelEvent</code> UTF-8.</p>
                    </div>
                  </div>
                </section>

                <section aria-labelledby="quickstart-heading" style="margin-block-end: 2rem;">
                  <h2 id="quickstart-heading">Início rápido (MK8 + Kiwi)</h2>
                  <pre><code># Rodar o Kiwi localmente (Java 21+ &amp; JBang)
git clone https://github.com/gazolla/MK8.git
cd MK8/projects/Kiwi &amp;&amp; jbang Start.java

# Consultar catálogo público do mk8.tools via API
curl -s "https://mk8.tools/api/plugins?type=tool"

# Baixar pacote com verificação SHA-256
curl -fsSLO "https://mk8.tools/api/plugins/weather-tool/download"</code></pre>
                </section>

                <section aria-labelledby="recent-heading">
                  <h2 id="recent-heading">Publicações recentes</h2>
                  %s
                </section>
                """.formatted(cards.toString());

        return layout("mk8.tools — MK8 & Kiwi Plugin Registry", "/", user, body);
    }

    public String renderDocs(SessionService.SessionUser user) {
        String body = """
                <article>
                  <h1>Arquitetura MK8, Barramento UDS &amp; Contrato de Plugins</h1>
                  <p class="lead">
                    O MK8 segue uma arquitetura <strong>hub-and-spoke</strong>: o Kernel é o único ponto de encontro, e cada plugin
                    é um processo independente do sistema operacional. Toda comunicação passa pelo barramento em forma de eventos JSON.
                  </p>

                  <h2>1. Arquitetura em 3 Camadas</h2>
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

                  <h2>5. Kiwi &amp; Instalação Segura de Plugins</h2>
                  <p>
                    O <strong>Kiwi</strong> (<code>projects/Kiwi/</code>) é a distro multi-agente principal do MK8, composta por
                    <code>Boot.java</code>, <code>Onboard.java</code>, <code>Start.java</code>, serviços persistentes em <code>system/</code>
                    (<code>context</code>, <code>vault</code>, <code>workflows</code>, <code>dashboard</code>, <code>telegram</code>, <code>budget</code>)
                    e ferramentas em <code>tools/</code>. Ao instalar um plugin do <code>mk8.tools</code>, o <code>PluginInstallerTool</code>
                    executa <code>staging → prebuild → smokeGate</code> em um kernel isolado e exige aprovação explícita do dono antes de ativar.
                  </p>

                  <h2>6. Tipos de Plugin &amp; Contrato <code>plugin.json</code></h2>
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
                    <li>Limite máximo de <strong>5 MB</strong> por pacote <code>.zip</code> (proteção contra Zip Slip e Zip Bomb).</li>
                    <li>Arquivos ocultos, binários/compilados (<code>.class</code>, <code>.jar</code>, <code>.env</code>, <code>.key</code>, <code>.db</code>, <code>.sqlite</code>) e segredos literais são rejeitados.</li>
                    <li>Capabilities com <code>idempotent: true</code> e <code>secrets</code> não vazio exigem <code>cacheScope</code> (<code>"session"</code> ou <code>"global"</code>).</li>
                  </ul>

                  <p class="hint">
                    Referência oficial: <a href="https://github.com/gazolla/MK8" rel="noopener noreferrer">github.com/gazolla/MK8</a>
                  </p>
                </article>
                """;
        return layout("Documentação & Arquitetura — mk8.tools", "/docs", user, body);
    }

    public String renderCatalog(PluginPage page, PluginFilter filter, SessionService.SessionUser user) {
        String q = esc(filter.query() == null ? "" : filter.query());
        String type = filter.type() == null ? "" : filter.type();
        String tag = esc(filter.tag() == null ? "" : filter.tag());
        String sort = filter.sort() == null ? "recent" : filter.sort();

        StringBuilder listHtml = new StringBuilder();
        if (page.items().isEmpty()) {
            listHtml.append("<div class=\"card\"><p>Nenhum plugin encontrado para os filtros selecionados.</p></div>");
        } else {
            listHtml.append("<div class=\"grid\">");
            for (PluginSummary p : page.items()) {
                listHtml.append(renderPluginCard(p));
            }
            listHtml.append("</div>");
        }

        String body = """
                <h1>Catálogo de Plugins</h1>
                <search>
                  <form class="filter-form" action="/plugins" method="GET">
                    <div class="field">
                      <label for="q">Buscar</label>
                      <input type="search" id="q" name="q" value="%s" placeholder="id, descrição, capability..." autocorrect="off" autocapitalize="none" spellcheck="false">
                    </div>
                    <div class="field">
                      <label for="type">Tipo</label>
                      <select id="type" name="type">
                        <option value="">Todos</option>
                        <option value="tool"%s>tool</option>
                        <option value="agent"%s>agent</option>
                        <option value="system"%s>system</option>
                      </select>
                    </div>
                    <div class="field">
                      <label for="tag">Tag</label>
                      <input type="text" id="tag" name="tag" value="%s" placeholder="ex: weather" autocorrect="off" autocapitalize="none" spellcheck="false">
                    </div>
                    <div class="field">
                      <label for="sort">Ordenar</label>
                      <select id="sort" name="sort">
                        <option value="recent"%s>Recentes</option>
                        <option value="popular"%s>Populares</option>
                      </select>
                    </div>
                    <button class="btn btn-primary" type="submit">Filtrar</button>
                  </form>
                </search>
                <p class="hint" aria-live="polite">%d plugin(s) encontrado(s).</p>
                %s
                """.formatted(
                q,
                "tool".equals(type) ? " selected" : "",
                "agent".equals(type) ? " selected" : "",
                "system".equals(type) ? " selected" : "",
                tag,
                "recent".equals(sort) ? " selected" : "",
                "popular".equals(sort) ? " selected" : "",
                page.total(),
                listHtml.toString()
        );

        return layout("Catálogo — mk8.tools", "/plugins", user, body);
    }

    public String renderPluginDetail(PluginDetail d, String baseUrl, SessionService.SessionUser user) {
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
        for (PluginVersionInfo ver : d.versions()) {
            versionsRows.append("""
                    <tr>
                      <th><a href="/plugins/%s?version=%s"><code>%s</code></a></th>
                      <td data-label="Tamanho">%d B</td>
                      <td data-label="SHA-256"><code>%s</code></td>
                      <td data-label="Publicado">%s</td>
                    </tr>
                    """.formatted(
                    esc(d.id()), esc(ver.version()), esc(ver.version()),
                    ver.sizeBytes(), esc(ver.sha256()), DATE_FMT.format(ver.createdAt())
            ));
        }

        String readmeSection = d.readmeContent() != null && !d.readmeContent().isBlank()
                ? "<section style=\"margin-block: 1.5rem;\"><h2>README</h2><div class=\"card\">" + renderMarkdown(d.readmeContent()) + "</div></section>"
                : "";

        String envSection = (envMeta != null || secrets != null)
                ? "<section style=\"margin-block: 1.5rem;\"><h2>Variáveis &amp; Segredos</h2><pre><code>"
                  + (envMeta != null ? "envMeta:\n" + esc(envMeta) + "\n\n" : "")
                  + (secrets != null ? "secrets:\n" + esc(secrets) : "")
                  + "</code></pre></section>"
                : "";

        String repoLink = d.repositoryUrl() != null && !d.repositoryUrl().isBlank()
                ? "<a class=\"btn\" href=\"" + esc(d.repositoryUrl()) + "\" rel=\"noopener noreferrer\">Repositório</a>"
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
                      <span>SHA-256: <code>%s</code></span>
                    </div>
                    <div class="actions-row">
                      <a class="btn btn-primary" href="%s">Baixar .zip (v%s)</a>
                      %s
                    </div>
                  </div>

                  <section style="margin-block-end: 1.5rem;">
                    <h2>Instalação no Kiwi</h2>
                    <pre><code>curl -fsSLO "%s"</code></pre>
                  </section>

                  %s

                  <section style="margin-block-end: 1.5rem;">
                    <h2>Capabilities</h2>
                    %s
                  </section>

                  %s

                  <section>
                    <h2 id="versions-heading">Versões</h2>
                    <div tabindex="0" role="region" aria-labelledby="versions-heading" class="table-wrapper">
                      <table>
                        <thead>
                          <tr>
                            <th>Versão</th>
                            <th>Tamanho</th>
                            <th>SHA-256</th>
                            <th>Publicado</th>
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
                esc(d.author().profileUrl() != null ? d.author().profileUrl() : "#"),
                esc(d.author().username()),
                d.downloads(),
                esc(v.sha256()),
                downloadPath, esc(v.version()),
                repoLink,
                fullDownloadUrl,
                readmeSection,
                capsHtml.toString(),
                envSection,
                versionsRows.toString()
        );

        return layout(esc(d.id()) + " — mk8.tools", "/plugins", user, body);
    }

    public String renderPublish(SessionService.SessionUser user, String csrfToken, String errorMessage, boolean oauthConfigured) {
        String body;
        if (user == null) {
            String cta = oauthConfigured
                    ? "<a class=\"btn btn-primary\" href=\"/auth/github\">Entrar com GitHub</a>"
                    : "<p class=\"alert\">GitHub OAuth não configurado neste ambiente (defina <code>GITHUB_CLIENT_ID</code> e <code>GITHUB_CLIENT_SECRET</code>).</p>";
            body = """
                    <h1>Publicar Plugin</h1>
                    <div class="card">
                      <p class="lead">Faça login com sua conta GitHub para publicar plugins e garantir autoria do <code>plugin.id</code>.</p>
                      <div class="actions-row">%s</div>
                    </div>
                    """.formatted(cta);
        } else {
            String errorBanner = errorMessage != null && !errorMessage.isBlank()
                    ? "<div class=\"alert\" role=\"alert\" aria-live=\"assertive\">" + esc(errorMessage) + "</div>"
                    : "";
            body = """
                    <h1>Publicar Plugin</h1>
                    <p class="lead">Conectado como <strong>@%s</strong>. Envie um pacote <code>.zip</code> válido (máx. 5 MB).</p>
                    %s
                    <form id="publish-form" class="form-stack" action="/publish" method="POST" enctype="multipart/form-data">
                      <input type="hidden" name="csrf_token" value="%s">
                      <div class="field">
                        <label for="bundle">Pacote do plugin (.zip) <span aria-hidden="true">*</span></label>
                        <input type="file" id="bundle" name="bundle" accept=".zip,application/zip" required aria-describedby="bundle-help">
                        <span id="bundle-help" class="hint">Deve conter plugin.json válido e código-fonte sem binários ou segredos.</span>
                      </div>
                      <div class="field">
                        <label for="repositoryUrl">URL do repositório (opcional)</label>
                        <input type="url" id="repositoryUrl" name="repositoryUrl" placeholder="https://github.com/usuario/repo" autocorrect="off" autocapitalize="none" spellcheck="false">
                      </div>
                      <div class="field">
                        <label for="changelog">Changelog (opcional)</label>
                        <textarea id="changelog" name="changelog" rows="3" placeholder="Novidades desta versão..."></textarea>
                      </div>
                      <button id="publish-submit" class="btn btn-primary" type="submit">Publicar versão</button>
                    </form>
                    """.formatted(esc(user.username()), errorBanner, esc(csrfToken));
        }
        return layout("Publicar — mk8.tools", "/publish", user, body);
    }

    public String renderNotFound(String id, SessionService.SessionUser user) {
        String body = """
                <div class="card">
                  <h1>Plugin não encontrado</h1>
                  <p>O plugin <code>%s</code> não foi localizado no registry.</p>
                  <div class="actions-row"><a class="btn btn-primary" href="/plugins">Voltar ao catálogo</a></div>
                </div>
                """.formatted(esc(id));
        return layout("Não encontrado — mk8.tools", "/plugins", user, body);
    }

    private String renderPluginCard(PluginSummary p) {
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
                  </div>
                </article>
                """.formatted(
                esc(p.id()), esc(p.id()),
                esc(p.type()), esc(p.latestVersion()),
                esc(p.description()),
                tagsHtml.toString(),
                avatarImg(p.author().avatarUrl(), p.author().username()),
                esc(p.author().username()),
                p.downloads()
        );
    }

    private String layout(String title, String activePath, SessionService.SessionUser user, String mainContent) {
        String authItem = user != null
                ? "<li><form action=\"/auth/logout\" method=\"POST\" style=\"margin:0;\"><button class=\"nav-logout-btn\" type=\"submit\">Sair (@" + esc(user.username()) + ")</button></form></li>"
                : "<li><a href=\"/auth/github\">Entrar com GitHub</a></li>";

        return """
                <!DOCTYPE html>
                <html lang="pt-BR">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
                  <meta name="color-scheme" content="light dark">
                  <script>
                    try {
                      document.querySelector('meta[name="color-scheme"]').content = localStorage.getItem("color-scheme") ?? "light dark";
                    } catch (_) {}
                  </script>
                  <title>%s</title>
                  <link rel="stylesheet" href="/css/app.css">
                </head>
                <body>
                  <header class="site-header">
                    <div class="header-inner">
                      <a class="site-logo" href="/">
                        <span class="logo-badge">MK8</span>
                        <span>mk8.tools</span>
                      </a>
                      <div class="header-actions">
                        <nav class="site-nav" aria-label="Principal">
                          <button class="menu-button" type="button" popovertarget="site-menu" popovertargetaction="toggle" aria-controls="site-menu">
                            <span aria-hidden="true">☰</span>
                            <span>Menu</span>
                          </button>
                          <ul id="site-menu" class="site-menu" popover="auto">
                            <li><a href="/"%s>Início</a></li>
                            <li><a href="/plugins"%s>Plugins</a></li>
                            <li><a href="/docs"%s>Docs</a></li>
                            <li><a href="/publish"%s>Publicar</a></li>
                            %s
                          </ul>
                        </nav>
                        <button id="theme-toggle" class="theme-toggle" type="button" aria-label="Alternar tema claro/escuro">
                          <span class="theme-icon-light" aria-hidden="true">🌙</span>
                          <span class="theme-icon-dark" aria-hidden="true">☀️</span>
                          <span class="visually-hidden">Alternar tema</span>
                        </button>
                      </div>
                    </div>
                  </header>

                  <main class="container">
                    %s
                  </main>

                  <footer class="site-footer">
                    <div class="container footer-inner">
                      <span>mk8.tools — Plugin Registry oficial do ecossistema MK8 &amp; Kiwi</span>
                      <span><a href="/api/health">API Health</a> · <a href="/api/plugins">API JSON</a></span>
                    </div>
                  </footer>

                  <script src="/js/app.js" defer></script>
                </body>
                </html>
                """.formatted(
                title,
                currentAttr(activePath, "/"),
                currentAttr(activePath, "/plugins"),
                currentAttr(activePath, "/docs"),
                currentAttr(activePath, "/publish"),
                authItem,
                mainContent
        );
    }

    private static String currentAttr(String activePath, String target) {
        return target.equals(activePath) ? " aria-current=\"page\"" : "";
    }

    private static String avatarImg(String url, String username) {
        if (url == null || url.isBlank()) {
            return "";
        }
        return "<img class=\"avatar\" src=\"" + esc(url) + "\" alt=\"" + esc(username) + "\" width=\"20\" height=\"20\" loading=\"lazy\">";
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
