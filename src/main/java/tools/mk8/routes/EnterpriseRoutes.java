package tools.mk8.routes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import tools.mk8.config.AppConfig;
import tools.mk8.db.RegistryRepository;
import tools.mk8.model.Models.EnterpriseOrg;
import tools.mk8.model.Models.EnterpriseToken;
import tools.mk8.service.ApiTokens;
import tools.mk8.ui.HtmlRenderer;
import tools.mk8.ui.HtmlRenderer.Lang;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Enterprise public B2B sub-landing (/enterprise/*) and ADMIN_TOKEN-protected
 * Private Registry management API (/api/admin/enterprise/*).
 */
public class EnterpriseRoutes {

    private final AppConfig config;
    private final RegistryRepository repository;
    private final ObjectMapper mapper;

    public EnterpriseRoutes(AppConfig config, RegistryRepository repository, ObjectMapper mapper) {
        this.config = config;
        this.repository = repository;
        this.mapper = mapper;
    }

    public void register(Javalin app) {
        // Public B2B sub-landing pages
        app.get("/enterprise", this::overviewPage);
        app.get("/enterprise/use-cases", this::useCasesPage);
        app.get("/enterprise/compliance", this::compliancePage);
        app.get("/enterprise/plans", this::plansPage);
        app.get("/enterprise/contact", this::contactPage);

        // Admin API for Enterprise orgs, mk8e_ tokens, and visibility (ADMIN_TOKEN protected)
        app.before("/api/admin/enterprise/*", ctx -> {
            ctx.header("Cache-Control", "no-store");
            ctx.header("Pragma", "no-cache");
        });
        app.get("/api/admin/enterprise/orgs", this::listOrgs);
        app.post("/api/admin/enterprise/orgs", this::createOrg);
        app.put("/api/admin/enterprise/orgs/{id}", this::updateOrg);
        app.get("/api/admin/enterprise/orgs/{id}/tokens", this::listOrgTokens);
        app.post("/api/admin/enterprise/orgs/{id}/tokens", this::createOrgToken);
        app.post("/api/admin/enterprise/tokens/{id}/revoke", this::revokeOrgToken);
        app.put("/api/admin/enterprise/plugins/{id}/visibility", this::setPluginVisibility);
        app.put("/api/admin/enterprise/recipes/{name}/visibility", this::setRecipeVisibility);
    }

    // ── Public B2B Pages ─────────────────────────────────────────────────────

    private void overviewPage(Context ctx) {
        Lang lang = resolveLang(ctx);
        String body = """
                <section class="hero">
                  <p class="hint" style="text-transform:uppercase;letter-spacing:0.08em;">MK8 Enterprise · Pure Java 21+ On-Premise AI &amp; MCP Platform</p>
                  <h1>%s</h1>
                  <p class="lead">%s</p>
                  <div class="actions-row">
                    <a class="btn btn-primary" href="/enterprise/contact">%s</a>
                    <a class="btn" href="/enterprise/plans">%s</a>
                    <a class="btn" href="/enterprise/compliance">%s</a>
                  </div>
                </section>
                <section class="grid" style="margin-top:2rem;">
                  <article class="card">
                    <h3>%s</h3>
                    <p>%s</p>
                  </article>
                  <article class="card">
                    <h3>%s</h3>
                    <p>%s</p>
                  </article>
                  <article class="card">
                    <h3>%s</h3>
                    <p>%s</p>
                  </article>
                </section>
                """.formatted(
                t(lang,
                        "Run, govern, and audit AI agents and MCP servers on-premise.",
                        "Execute, governe e audite agentes de IA e servidores MCP on-premise."),
                t(lang,
                        "A lightweight Java 21+ microkernel over Unix Domain Sockets: isolated processes, zero secrets in the LLM, 99% deterministic zero-LLM workflows, declarative recipes without post-install scripts, and EU compliance readiness (DORA, EU AI Act, GDPR, ViDA).",
                        "Um microkernel leve em Java 21+ sobre Unix Domain Sockets: processos isolados, zero senhas no LLM, 99% de fluxos determinísticos sem custo de LLM, receitas declarativas sem scripts post-install e prontidão regulatória UE (DORA, EU AI Act, GDPR, ViDA)."),
                t(lang, "Book 15-min Architecture Walkthrough", "Agendar Walkthrough de 15 min"),
                t(lang, "Compare OSS vs. Enterprise", "Comparar OSS vs. Enterprise"),
                t(lang, "EU Compliance Matrix", "Matriz Regulatória UE"),
                t(lang, "Buyer-Based Open Core (Zero Fork)", "Open Core sem Fork"),
                t(lang, "Apache 2.0 core and community catalog. Commercial interceptors and private registry modules attach dynamically via EXTRA_SOURCES without modifying Kernel.java.",
                        "Núcleo e catálogo comunitário em Apache 2.0. Interceptors comerciais e módulos privados acoplam-se dinamicamente via EXTRA_SOURCES sem alterar Kernel.java."),
                t(lang, "99% Deterministic, Zero-LLM Cost", "99% Determinístico, Custo Zero de LLM"),
                t(lang, "Java system plugins and idempotent tools watch events in milliseconds at zero token cost; LLMs wake up only for real anomalies or human-approved actions.",
                        "Plugins Java contínuos e ferramentas idempotentes vigiam eventos em milissegundos a custo zero de tokens; LLMs acordam apenas em anomalias reais ou ações aprovadas."),
                t(lang, "Tamper-Evident Audit &amp; Air-Gap Ready", "Auditoria Imutável &amp; Pronto para Air-Gap"),
                t(lang, "Cryptographic SHA-256 hash-chain audit trails, Ed25519 offline license verification, human approval locks, and Private Registry support for sovereign environments.",
                        "Trilha de auditoria com hash-chain SHA-256, validação offline de licença Ed25519, travas de aprovação humana e Private Registry para ambientes soberanos.")
        );
        renderEnterprise(ctx, t(lang, "MK8 Enterprise — Governed Java AI & MCP Platform", "MK8 Enterprise — Plataforma Java Governada de IA & MCP"), "/enterprise", lang, body);
    }

    private void useCasesPage(Context ctx) {
        Lang lang = resolveLang(ctx);
        String body = """
                <section>
                  <h1>%s</h1>
                  <p class="lead">%s</p>
                  <div class="grid">
                    <article class="card">
                      <h3>1. %s</h3>
                      <p>%s</p>
                    </article>
                    <article class="card">
                      <h3>2. %s</h3>
                      <p>%s</p>
                    </article>
                    <article class="card">
                      <h3>3. %s</h3>
                      <p>%s</p>
                    </article>
                    <article class="card">
                      <h3>4. %s</h3>
                      <p>%s</p>
                    </article>
                  </div>
                </section>
                """.formatted(
                t(lang, "Enterprise Use Cases in Europe", "Casos de Uso Enterprise na Europa"),
                t(lang, "Concrete, production-oriented Java AI workflows designed for regulated teams.",
                        "Fluxos reais de IA em Java desenhados para equipes reguladas."),
                t(lang, "Secure AI &amp; MCP Gatekeeper", "Porteiro Seguro para IA &amp; MCP"),
                t(lang, "Isolate every MCP server and internal tool in its own process, keep credentials inside the Vault away from LLMs, and require human approval for write operations.",
                        "Isole cada servidor MCP e ferramenta interna em seu próprio processo, mantenha senhas no Vault longe do LLM e exija aprovação humana em operações sensíveis."),
                t(lang, "24/7 SRE &amp; Security Watch (99% Zero-LLM)", "Vigia 24/7 SRE &amp; Segurança (99% Zero-LLM)"),
                t(lang, "Continuous Java monitors handle 99% of telemetry at zero token cost; specialist agents investigate only real anomalies under hard FinOps token caps.",
                        "Monitores Java contínuos tratam 99% da telemetria a custo zero; agentes especialistas investigam apenas anomalias reais sob teto rígido de FinOps."),
                t(lang, "EU E-Invoicing Reconciliation (EN 16931)", "Conferência de Faturas Eletrônicas UE (EN 16931)"),
                t(lang, "Extract PDFs and structured XML (ZUGFeRD / Factur-X), compute 100% of math in exact Java BigDecimal, detect duplicates, and enforce manager PAdES approval.",
                        "Extraia PDFs e XML estruturado (ZUGFeRD / Factur-X), faça 100% dos cálculos em Java BigDecimal exato, detecte duplicidades e exija aprovação PAdES."),
                t(lang, "Java Consultancy Enablement (B2B2B)", "Acelerador para Consultorias Java (B2B2B)"),
                t(lang, "Ship governed, auditable AI projects in banks and enterprises using Apache 2.0 core, a 5-deck English enablement track, and Private Registry namespaces.",
                        "Entregue projetos de IA governados e auditáveis em bancos e grandes empresas usando o núcleo Apache 2.0, trilha de 5 decks e namespaces privados.")
        );
        renderEnterprise(ctx, t(lang, "Use Cases — MK8 Enterprise", "Casos de Uso — MK8 Enterprise"), "/enterprise/use-cases", lang, body);
    }

    private void compliancePage(Context ctx) {
        Lang lang = resolveLang(ctx);
        String body = """
                <section>
                  <h1>%s</h1>
                  <p class="lead">%s</p>
                  <div class="table-wrap">
                    <table>
                      <thead>
                        <tr><th>%s</th><th>%s</th><th>%s</th></tr>
                      </thead>
                      <tbody>
                        <tr>
                          <th>DORA</th>
                          <td>%s</td>
                          <td>%s</td>
                        </tr>
                        <tr>
                          <th>EU AI Act</th>
                          <td>%s</td>
                          <td>%s</td>
                        </tr>
                        <tr>
                          <th>GDPR (Art. 22)</th>
                          <td>%s</td>
                          <td>%s</td>
                        </tr>
                        <tr>
                          <th>ViDA / EN 16931</th>
                          <td>%s</td>
                          <td>%s</td>
                        </tr>
                      </tbody>
                    </table>
                  </div>
                </section>
                """.formatted(
                t(lang, "EU Regulatory &amp; Security Readiness", "Prontidão Regulatória e Segurança UE"),
                t(lang, "Built from day one for InfoSec, CISO, and DPO review.",
                        "Construído desde o início para aprovação de InfoSec, CISO e DPO."),
                t(lang, "Regulation", "Regulação"),
                t(lang, "Key Requirement", "Exigência Principal"),
                t(lang, "MK8 Structural Control", "Controle Estrutural no MK8"),
                t(lang, "Operational resilience, fault isolation, incident traceability.",
                        "Resiliência operacional, isolamento de falhas e rastreabilidade de incidentes."),
                t(lang, "Process-isolated UDS plugins, supervision, triage, tamper-evident audit chain.",
                        "Plugins isolados por processo sobre UDS, supervisão, triage e trilha de auditoria imutável."),
                t(lang, "Effective human oversight, technical documentation, immutable logs.",
                        "Supervisão humana efetiva, documentação técnica e logs imutáveis."),
                t(lang, "Hash-locked human approvals, AuditEnterprise hash-chain + Ed25519 checkpoints, declarative recipes.",
                        "Aprovação humana travada por hash, hash-chain + checkpoints Ed25519 no AuditEnterprise e receitas declarativas."),
                t(lang, "Human review on automated decisions, data minimization, sovereignty.",
                        "Revisão humana em decisões automatizadas, minimização e soberania de dados."),
                t(lang, "On-premise / --offline mode, Vault secrets outside LLM, secret redaction and PII controls.",
                        "Modo on-premise / --offline, segredos no Vault fora do LLM, redação automática e controles de PII."),
                t(lang, "Structured e-invoicing, exact accounting math, anti-fraud controls.",
                        "Fatura eletrônica estruturada, cálculo exato e controle antifraude."),
                t(lang, "Exact BigDecimal math in Java, deduplication, manager approval + PAdES signature.",
                        "Matemática exata em Java BigDecimal, deduplicação e aprovação gerencial + assinatura PAdES.")
        );
        renderEnterprise(ctx, t(lang, "Compliance — MK8 Enterprise", "Compliance — MK8 Enterprise"), "/enterprise/compliance", lang, body);
    }

    private void plansPage(Context ctx) {
        Lang lang = resolveLang(ctx);
        String body = """
                <section>
                  <h1>%s</h1>
                  <p class="lead">%s</p>
                  <div class="table-wrap">
                    <table>
                      <thead>
                        <tr>
                          <th>%s</th>
                          <th>Community OSS</th>
                          <th>Pilot / Workshop</th>
                          <th>Enterprise</th>
                          <th>Partner</th>
                        </tr>
                      </thead>
                      <tbody>
                        <tr><th>%s</th><td>Apache 2.0 (€0)</td><td>€5k–€15k</td><td>€18k–€75k/yr</td><td>%s</td></tr>
                        <tr><th>MK8 Core + 53 Plugins</th><td>✅</td><td>✅</td><td>✅</td><td>✅</td></tr>
                        <tr><th>AuditInterceptor (Lossless JSONL)</th><td>✅</td><td>✅</td><td>✅</td><td>✅</td></tr>
                        <tr><th>AuditEnterprise (Hash-Chain + Ed25519 + SIEM)</th><td>—</td><td>✅</td><td>✅</td><td>✅</td></tr>
                        <tr><th>Private Registry (<code>MK8_REGISTRY_TOKEN</code>)</th><td>—</td><td>✅</td><td>✅</td><td>✅</td></tr>
                        <tr><th>Enterprise IAM (OIDC/RBAC) &amp; FinOps Guard</th><td>—</td><td>%s</td><td>✅</td><td>✅</td></tr>
                        <tr><th>Air-Gapped Docker, Helm K8s &amp; SBOM</th><td>—</td><td>—</td><td>✅</td><td>✅</td></tr>
                        <tr><th>MK8 Academy (5 Decks EN/PT + Workshop)</th><td>%s</td><td>✅</td><td>✅</td><td>✅</td></tr>
                      </tbody>
                    </table>
                  </div>
                  <div class="actions-row" style="margin-top:1.5rem;">
                    <a class="btn btn-primary" href="/enterprise/contact">%s</a>
                  </div>
                </section>
                """.formatted(
                t(lang, "Plans &amp; Licensing", "Planos e Licenciamento"),
                t(lang, "Transparent Open Core: audit the Apache 2.0 kernel freely, upgrade for enterprise governance, private registry, and SLA.",
                        "Open Core transparente: audite o núcleo Apache 2.0 livremente e evolua para governança enterprise, private registry e SLA."),
                t(lang, "Capability", "Capacidade"),
                t(lang, "Commercial Model", "Modelo Comercial"),
                t(lang, "Co-sell / Revshare", "Co-venda / Parceiro"),
                t(lang, "Pilot scope", "Escopo piloto"),
                t(lang, "Public overview", "Resumo público"),
                t(lang, "Request a Paid Pilot or Architecture Walkthrough", "Solicitar Piloto Pago ou Walkthrough")
        );
        renderEnterprise(ctx, t(lang, "Plans — MK8 Enterprise", "Planos — MK8 Enterprise"), "/enterprise/plans", lang, body);
    }

    private void contactPage(Context ctx) {
        Lang lang = resolveLang(ctx);
        String booking = config.enterpriseBookingUrl();
        String email = config.enterpriseContactEmail();
        StringBuilder cta = new StringBuilder();
        if (booking != null && !booking.isBlank()) {
            cta.append("<a class=\"btn btn-primary\" href=\"").append(HtmlRenderer.esc(booking))
                    .append("\" rel=\"noopener noreferrer\">")
                    .append(t(lang, "Schedule 15-min Walkthrough", "Agendar Walkthrough de 15 min"))
                    .append("</a> ");
        }
        if (email != null && !email.isBlank()) {
            cta.append("<a class=\"btn\" href=\"mailto:").append(HtmlRenderer.esc(email)).append("\">")
                    .append(HtmlRenderer.esc(email)).append("</a>");
        }
        if (cta.isEmpty()) {
            cta.append("<p class=\"hint\">")
                    .append(t(lang,
                            "Configure ENTERPRISE_BOOKING_URL or ENTERPRISE_CONTACT_EMAIL to display direct scheduling links.",
                            "Configure ENTERPRISE_BOOKING_URL ou ENTERPRISE_CONTACT_EMAIL para exibir links diretos de agendamento."))
                    .append("</p>");
        }
        String body = """
                <section>
                  <h1>%s</h1>
                  <p class="lead">%s</p>
                  <article class="card">
                    <h3>%s</h3>
                    <p>%s</p>
                    <div class="actions-row">%s</div>
                  </article>
                  <article class="card" style="margin-top:1.2rem;">
                    <h3>%s</h3>
                    <pre><code>export MK8_REGISTRY_URL=%s
export MK8_REGISTRY_TOKEN=mk8e_your_org_token
jbang mk8 recipes</code></pre>
                  </article>
                </section>
                """.formatted(
                t(lang, "Talk to MK8 Enterprise", "Fale com o MK8 Enterprise"),
                t(lang, "Start with a 15-minute architecture walkthrough or a scoped 4-week Paid Pilot.",
                        "Comece com um walkthrough arquitetural de 15 minutos ou um Piloto Pago de 4 semanas."),
                t(lang, "Direct Contact", "Contato Direto"),
                t(lang, "Ideal for Java engineering leaders, CISOs, and Java consultancies in Europe.",
                        "Ideal para líderes de engenharia Java, CISOs e consultorias Java na Europa."),
                cta.toString(),
                t(lang, "Already an Enterprise Pilot or Customer?", "Já é cliente ou piloto Enterprise?"),
                HtmlRenderer.esc(config.baseUrl())
        );
        renderEnterprise(ctx, t(lang, "Contact — MK8 Enterprise", "Contato — MK8 Enterprise"), "/enterprise/contact", lang, body);
    }

    private void renderEnterprise(Context ctx, String title, String activePath, Lang lang, String mainContent) {
        String nonce = ctx.attribute("cspNonce");
        if (nonce == null) nonce = "";
        String langSwitch = lang == Lang.PT
                ? "<a class=\"lang-toggle\" href=\"/lang/en\" hreflang=\"en\">EN</a>"
                : "<a class=\"lang-toggle\" href=\"/lang/pt\" hreflang=\"pt-BR\">PT</a>";
        String html = """
                <!DOCTYPE html>
                <html lang="%s">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
                  <meta name="color-scheme" content="light dark">
                  <script nonce="%s">
                    try { document.querySelector('meta[name="color-scheme"]').content = localStorage.getItem("color-scheme") ?? "light dark"; } catch (_) {}
                  </script>
                  <title>%s</title>
                  <link rel="icon" type="image/svg+xml" href="/favicon.svg">
                  <link rel="stylesheet" href="/css/app.css?v=%s">
                </head>
                <body>
                  <header class="site-header">
                    <div class="header-inner">
                      <a class="site-logo" href="/enterprise">
                        <img class="logo-icon" src="/favicon.svg" alt="" width="28" height="28">
                        <span>mk8.tools <strong>Enterprise</strong></span>
                      </a>
                      <div class="header-actions">
                        <nav class="site-nav" aria-label="Enterprise">
                          <ul class="site-menu" style="display:flex;gap:1rem;list-style:none;margin:0;padding:0;">
                            <li><a href="/enterprise"%s>%s</a></li>
                            <li><a href="/enterprise/use-cases"%s>%s</a></li>
                            <li><a href="/enterprise/compliance"%s>Compliance</a></li>
                            <li><a href="/enterprise/plans"%s>%s</a></li>
                            <li><a href="/enterprise/contact"%s>%s</a></li>
                            <li><a href="/">← OSS Registry</a></li>
                          </ul>
                        </nav>
                        %s
                      </div>
                    </div>
                  </header>
                  <main class="container">
                    %s
                  </main>
                  <footer class="site-footer">
                    <div class="container footer-inner">
                      <span>MK8 Enterprise · Open Core (Apache 2.0 + Commercial Extensions)</span>
                      <span><a href="/security">%s</a> · <a href="/privacy">%s</a> · <a href="/terms">%s</a></span>
                    </div>
                  </footer>
                  <script src="/js/app.js?v=%s" defer></script>
                </body>
                </html>
                """.formatted(
                lang == Lang.PT ? "pt-BR" : "en",
                HtmlRenderer.esc(nonce),
                HtmlRenderer.esc(title),
                HtmlRenderer.assetHash("/public/css/app.css"),
                current(activePath, "/enterprise"), t(lang, "Overview", "Visão Geral"),
                current(activePath, "/enterprise/use-cases"), t(lang, "Use Cases", "Casos de Uso"),
                current(activePath, "/enterprise/compliance"),
                current(activePath, "/enterprise/plans"), t(lang, "Plans", "Planos"),
                current(activePath, "/enterprise/contact"), t(lang, "Contact", "Contato"),
                langSwitch,
                mainContent,
                t(lang, "Security", "Segurança"),
                t(lang, "Privacy", "Privacidade"),
                t(lang, "Terms", "Termos"),
                HtmlRenderer.assetHash("/public/js/app.js")
        );
        ctx.html(html);
    }

    // ── Admin Enterprise JSON API (ADMIN_TOKEN protected) ────────────────────

    private boolean requireAdmin(Context ctx) {
        if (!config.hasAdminToken()) {
            ctx.status(HttpStatus.SERVICE_UNAVAILABLE).json(Map.of("error", "ADMIN_TOKEN is not configured"));
            return false;
        }
        String auth = ctx.header("Authorization");
        String provided = (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7))
                ? auth.substring(7).trim()
                : "";
        if (!constantTimeEquals(config.adminToken(), provided)) {
            ctx.status(HttpStatus.UNAUTHORIZED).json(Map.of("error", "Admin authentication required"));
            return false;
        }
        return true;
    }

    private void listOrgs(Context ctx) {
        if (!requireAdmin(ctx)) return;
        ctx.json(Map.of("items", repository.listEnterpriseOrgs()));
    }

    private void createOrg(Context ctx) {
        if (!requireAdmin(ctx)) return;
        try {
            JsonNode body = mapper.readTree(ctx.body());
            String slug = body.path("slug").asText("").trim();
            String name = body.path("name").asText("").trim();
            String tier = body.path("tier").asText("pilot").trim();
            Instant expiresAt = parseInstantOrNull(body.path("expiresAt").asText(""));
            if (slug.isEmpty() || name.isEmpty()) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "slug and name are required"));
                return;
            }
            EnterpriseOrg org = repository.createEnterpriseOrg(slug, name, tier, expiresAt);
            ctx.status(HttpStatus.CREATED).json(org);
        } catch (IllegalArgumentException e) {
            ctx.status(HttpStatus.CONFLICT).json(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "Invalid JSON payload"));
        }
    }

    private void updateOrg(Context ctx) {
        if (!requireAdmin(ctx)) return;
        try {
            long id = Long.parseLong(ctx.pathParam("id"));
            JsonNode body = mapper.readTree(ctx.body());
            String status = body.path("status").asText("");
            String tier = body.path("tier").asText("");
            Instant expiresAt = parseInstantOrNull(body.path("expiresAt").asText(""));
            boolean ok = repository.updateEnterpriseOrg(id, status, tier, expiresAt);
            if (!ok) {
                ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Organization not found"));
                return;
            }
            ctx.json(repository.findEnterpriseOrgById(id).orElseThrow());
        } catch (Exception e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "Invalid request"));
        }
    }

    private void listOrgTokens(Context ctx) {
        if (!requireAdmin(ctx)) return;
        long orgId = Long.parseLong(ctx.pathParam("id"));
        ctx.json(Map.of("items", repository.listEnterpriseTokens(orgId)));
    }

    private void createOrgToken(Context ctx) {
        if (!requireAdmin(ctx)) return;
        try {
            long orgId = Long.parseLong(ctx.pathParam("id"));
            JsonNode body = ctx.body().isBlank() ? mapper.createObjectNode() : mapper.readTree(ctx.body());
            String name = body.path("name").asText("default").trim();
            Instant expiresAt = parseInstantOrNull(body.path("expiresAt").asText(""));
            String rawToken = ApiTokens.newEnterpriseToken();
            EnterpriseToken created = repository.createEnterpriseToken(
                    orgId, name.isEmpty() ? "default" : name,
                    ApiTokens.displayPrefix(rawToken), ApiTokens.hash(rawToken), expiresAt);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("token", rawToken); // shown once
            out.put("metadata", created);
            ctx.status(HttpStatus.CREATED).json(out);
        } catch (IllegalArgumentException e) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "Invalid request"));
        }
    }

    private void revokeOrgToken(Context ctx) {
        if (!requireAdmin(ctx)) return;
        long id = Long.parseLong(ctx.pathParam("id"));
        boolean ok = repository.revokeEnterpriseToken(id);
        if (!ok) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Token not found or already revoked"));
            return;
        }
        ctx.json(Map.of("revoked", true, "id", id));
    }

    private void setPluginVisibility(Context ctx) {
        if (!requireAdmin(ctx)) return;
        try {
            String id = ctx.pathParam("id");
            JsonNode body = mapper.readTree(ctx.body());
            String visibility = body.path("visibility").asText("PUBLIC").trim().toUpperCase(java.util.Locale.ROOT);
            Long orgId = body.hasNonNull("orgId") ? body.get("orgId").asLong() : null;
            if (!visibility.equals("PUBLIC") && !visibility.equals("ENTERPRISE") && !visibility.equals("PRIVATE_ORG")) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "visibility must be PUBLIC, ENTERPRISE, or PRIVATE_ORG"));
                return;
            }
            if (!repository.setPluginVisibility(id, visibility, orgId)) {
                ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Plugin not found"));
                return;
            }
            ctx.json(Map.of("id", id, "visibility", visibility, "orgId", orgId == null ? "" : orgId));
        } catch (Exception e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "Invalid request"));
        }
    }

    private void setRecipeVisibility(Context ctx) {
        if (!requireAdmin(ctx)) return;
        try {
            String name = ctx.pathParam("name");
            JsonNode body = mapper.readTree(ctx.body());
            String visibility = body.path("visibility").asText("PUBLIC").trim().toUpperCase(java.util.Locale.ROOT);
            Long orgId = body.hasNonNull("orgId") ? body.get("orgId").asLong() : null;
            if (!visibility.equals("PUBLIC") && !visibility.equals("ENTERPRISE") && !visibility.equals("PRIVATE_ORG")) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "visibility must be PUBLIC, ENTERPRISE, or PRIVATE_ORG"));
                return;
            }
            if (!repository.setRecipeVisibility(name, visibility, orgId)) {
                ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Recipe not found"));
                return;
            }
            ctx.json(Map.of("name", name, "visibility", visibility, "orgId", orgId == null ? "" : orgId));
        } catch (Exception e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "Invalid request"));
        }
    }

    private static Lang resolveLang(Context ctx) {
        String q = ctx.queryParam("lang");
        if (q != null && !q.isBlank()) return Lang.parse(q);
        return Lang.parse(ctx.cookie(WebRoutes.LANG_COOKIE));
    }

    private static String t(Lang lang, String en, String pt) {
        return lang == Lang.PT ? pt : en;
    }

    private static String current(String active, String target) {
        return target.equals(active) ? " aria-current=\"page\"" : "";
    }

    private static Instant parseInstantOrNull(String raw) {
        return (raw == null || raw.isBlank()) ? null : Instant.parse(raw.trim());
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
