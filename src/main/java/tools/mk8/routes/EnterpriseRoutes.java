package tools.mk8.routes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.Cookie;
import io.javalin.http.HttpStatus;
import io.javalin.http.SameSite;
import tools.mk8.config.AppConfig;
import tools.mk8.db.RegistryRepository;
import tools.mk8.model.Models.*;
import tools.mk8.service.ApiTokens;
import tools.mk8.service.PluginService;
import tools.mk8.service.RecipeService;
import tools.mk8.service.SessionService;
import tools.mk8.ui.HtmlRenderer;
import tools.mk8.ui.HtmlRenderer.Lang;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Enterprise public B2B sub-landing (/enterprise/*), authenticated Customer/Partner Portal
 * (/enterprise/portal/*), and ADMIN_TOKEN-protected Private Registry management API (/api/admin/enterprise/*).
 */
public class EnterpriseRoutes {

    public static final String ENT_SESSION_COOKIE = "mk8_ent_session";
    private static final String ENT_FLASH_TOKEN_COOKIE = "mk8_ent_flash_tok";

    private final AppConfig config;
    private final RegistryRepository repository;
    private final ObjectMapper mapper;
    private final AuthRoutes authRoutes;
    private final SessionService sessionService;
    private final PluginService pluginService;
    private final RecipeService recipeService;

    public EnterpriseRoutes(
            AppConfig config,
            RegistryRepository repository,
            ObjectMapper mapper,
            AuthRoutes authRoutes,
            SessionService sessionService,
            PluginService pluginService,
            RecipeService recipeService
    ) {
        this.config = config;
        this.repository = repository;
        this.mapper = mapper;
        this.authRoutes = authRoutes;
        this.sessionService = sessionService;
        this.pluginService = pluginService;
        this.recipeService = recipeService;
    }

    public void register(Javalin app) {
        // Public B2B sub-landing pages
        app.get("/enterprise", this::overviewPage);
        app.get("/enterprise/use-cases", this::useCasesPage);
        app.get("/enterprise/compliance", this::compliancePage);
        app.get("/enterprise/plans", this::plansPage);
        app.get("/enterprise/contact", this::contactPage);

        // Enterprise Portal auth & protected customer/partner pages
        app.before("/enterprise/portal", ctx -> { ctx.header("Cache-Control", "no-store"); ctx.header("Pragma", "no-cache"); });
        app.before("/enterprise/portal/*", ctx -> { ctx.header("Cache-Control", "no-store"); ctx.header("Pragma", "no-cache"); });
        app.get("/enterprise/login", this::portalLoginPage);
        app.post("/enterprise/login", this::handlePortalLogin);
        app.post("/enterprise/logout", this::handlePortalLogout);
        app.get("/enterprise/portal", this::portalDashboard);
        app.get("/enterprise/portal/modules", this::portalModules);
        app.get("/enterprise/portal/tokens", this::portalTokens);
        app.post("/enterprise/portal/tokens", this::portalCreateToken);
        app.post("/enterprise/portal/tokens/{id}/revoke", this::portalRevokeToken);
        app.get("/enterprise/portal/compliance-pack", this::portalCompliancePack);
        app.get("/enterprise/portal/academy", this::portalAcademy);

        // Admin API for Enterprise orgs, members, mk8e_ tokens, and visibility (ADMIN_TOKEN protected)
        app.before("/api/admin/enterprise/*", ctx -> {
            ctx.header("Cache-Control", "no-store");
            ctx.header("Pragma", "no-cache");
        });
        app.get("/api/admin/enterprise/orgs", this::listOrgs);
        app.post("/api/admin/enterprise/orgs", this::createOrg);
        app.put("/api/admin/enterprise/orgs/{id}", this::updateOrg);
        app.get("/api/admin/enterprise/orgs/{id}/members", this::listOrgMembers);
        app.post("/api/admin/enterprise/orgs/{id}/members", this::addOrgMember);
        app.delete("/api/admin/enterprise/members/{id}", this::removeOrgMember);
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
        String robotsMeta = config.enterpriseNavEnabled() ? "" : "<meta name=\"robots\" content=\"noindex, nofollow\">";
        if (!config.enterpriseNavEnabled()) {
            ctx.header("X-Robots-Tag", "noindex, nofollow");
        }
        String html = """
                <!DOCTYPE html>
                <html lang="%s">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
                  <meta name="color-scheme" content="light dark">
                  %s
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
                          <button class="menu-button" type="button" popovertarget="site-menu" popovertargetaction="toggle" aria-controls="site-menu">
                            <span aria-hidden="true">☰</span>
                            <span>Menu</span>
                          </button>
                          <ul id="site-menu" class="site-menu" popover="auto">
                            <li><a href="/enterprise"%s>%s</a></li>
                            <li><a href="/enterprise/use-cases"%s>%s</a></li>
                            <li><a href="/enterprise/compliance"%s>Compliance</a></li>
                            <li><a href="/enterprise/plans"%s>%s</a></li>
                            <li><a href="/enterprise/contact"%s>%s</a></li>
                            <li><a href="/enterprise/portal"%s>Portal</a></li>
                            <li><a href="/">OSS</a></li>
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
                      <span>MK8 Enterprise · Open Core (Apache 2.0 + Commercial Extensions)</span>
                      <span><a href="/security">%s</a> · <a href="/privacy">%s</a> · <a href="/terms">%s</a></span>
                    </div>
                  </footer>
                  <script src="/js/app.js?v=%s" defer></script>
                </body>
                </html>
                """.formatted(
                lang == Lang.PT ? "pt-BR" : "en",
                robotsMeta,
                HtmlRenderer.esc(nonce),
                HtmlRenderer.esc(title),
                HtmlRenderer.assetHash("/public/css/app.css"),
                current(activePath, "/enterprise"), t(lang, "Overview", "Visão Geral"),
                current(activePath, "/enterprise/use-cases"), t(lang, "Use Cases", "Casos de Uso"),
                current(activePath, "/enterprise/compliance"),
                current(activePath, "/enterprise/plans"), t(lang, "Plans", "Planos"),
                current(activePath, "/enterprise/contact"), t(lang, "Contact", "Contato"),
                current(activePath, "/enterprise/portal"),
                langSwitch,
                t(lang, "Toggle light/dark theme", "Alternar tema claro/escuro"),
                t(lang, "Toggle theme", "Alternar tema"),
                mainContent,
                t(lang, "Security", "Segurança"),
                t(lang, "Privacy", "Privacidade"),
                t(lang, "Terms", "Termos"),
                HtmlRenderer.assetHash("/public/js/app.js")
        );
        ctx.html(html);
    }

    // ── Enterprise Portal (Authenticated Customer/Partner Area) ──────────────

    private Optional<EnterpriseOrg> currentPortalOrg(Context ctx) {
        // 1. Check signed Enterprise session cookie (set via mk8e_ org token login)
        String rawCookie = ctx.cookie(ENT_SESSION_COOKIE);
        Long orgId = verifyOrgCookie(rawCookie);
        if (orgId != null) {
            Optional<EnterpriseOrg> org = repository.findEnterpriseOrgById(orgId).filter(EnterpriseOrg::isActive);
            if (org.isPresent()) return org;
        }
        // 2. Fallback: GitHub OAuth session mapped to an active EnterpriseOrg member
        if (authRoutes != null) {
            Optional<SessionService.SessionUser> user = authRoutes.currentUser(ctx);
            if (user.isPresent()) {
                return repository.findActiveEnterpriseOrgForUsername(user.get().username());
            }
        }
        return Optional.empty();
    }

    private void portalLoginPage(Context ctx) {
        if (currentPortalOrg(ctx).isPresent()) {
            ctx.redirect("/enterprise/portal");
            return;
        }
        Lang lang = resolveLang(ctx);
        String err = ctx.queryParam("error");
        String errHtml = (err != null && !err.isBlank())
                ? "<p class=\"card\" style=\"border-color:#dc2626;color:#dc2626;\">" + HtmlRenderer.esc(err) + "</p>"
                : "";
        String body = """
                <section style="max-width:520px;margin:2rem auto;">
                  <h1>%s</h1>
                  <p class="lead">%s</p>
                  %s
                  <form class="card" action="/enterprise/login" method="POST">
                    <label for="token"><strong>%s</strong></label>
                    <input id="token" name="token" type="password" required placeholder="mk8e_..." autocomplete="off"
                           style="width:100%%;padding:0.65rem;margin:0.5rem 0 1rem;box-sizing:border-box;">
                    <button class="btn btn-primary" type="submit">%s</button>
                  </form>
                  <p class="hint" style="margin-top:1rem;">%s <a href="/auth/github">%s</a>.</p>
                </section>
                """.formatted(
                t(lang, "MK8 Enterprise Portal Login", "Acesso ao Portal MK8 Enterprise"),
                t(lang, "Sign in with your organization's MK8_REGISTRY_TOKEN (mk8e_...) or a linked GitHub account.",
                        "Entre com o MK8_REGISTRY_TOKEN (mk8e_...) da sua organização ou uma conta GitHub vinculada."),
                errHtml,
                t(lang, "Organization Token (mk8e_...)", "Token da Organização (mk8e_...)"),
                t(lang, "Sign in to Enterprise Portal", "Entrar no Portal Enterprise"),
                t(lang, "Member registered via GitHub?", "Membro registrado via GitHub?"),
                t(lang, "Sign in with GitHub", "Entrar com GitHub")
        );
        renderEnterprise(ctx, t(lang, "Portal Login — MK8 Enterprise", "Login Portal — MK8 Enterprise"), "/enterprise/portal", lang, body);
    }

    private void handlePortalLogin(Context ctx) {
        String token = ctx.formParam("token");
        if (token == null) token = "";
        token = token.trim();
        Optional<EnterpriseOrg> org = ApiTokens.looksLikeEnterpriseToken(token)
                ? repository.findActiveEnterpriseOrgByToken(ApiTokens.hash(token))
                : Optional.empty();
        if (org.isEmpty()) {
            ctx.status(HttpStatus.UNAUTHORIZED).redirect("/enterprise/login?error=Invalid+or+expired+organization+token");
            return;
        }
        String signed = signOrgCookie(org.get().id());
        Cookie cookie = new Cookie(ENT_SESSION_COOKIE, signed, "/", 8 * 3600, config.isHttps(), 0, true);
        cookie.setSameSite(SameSite.LAX);
        ctx.cookie(cookie);
        ctx.redirect("/enterprise/portal");
    }

    private void handlePortalLogout(Context ctx) {
        ctx.removeCookie(ENT_SESSION_COOKIE, "/");
        ctx.redirect("/enterprise");
    }

    private void portalDashboard(Context ctx) {
        Optional<EnterpriseOrg> orgOpt = currentPortalOrg(ctx);
        if (orgOpt.isEmpty()) { ctx.redirect("/enterprise/login"); return; }
        EnterpriseOrg org = orgOpt.get();
        Lang lang = resolveLang(ctx);
        String exp = org.expiresAt() != null ? org.expiresAt().toString() : t(lang, "No expiration", "Sem expiração");
        String body = """
                <section>
                  <h1>%s — %s</h1>
                  <div class="grid">
                    <article class="card">
                      <h3>%s</h3>
                      <p><strong>Slug:</strong> <code>%s</code><br>
                         <strong>Tier:</strong> <code>%s</code><br>
                         <strong>Status:</strong> <code>%s</code><br>
                         <strong>%s:</strong> <code>%s</code></p>
                    </article>
                    <article class="card">
                      <h3>%s</h3>
                      <pre><code>export MK8_REGISTRY_URL=%s
export MK8_REGISTRY_TOKEN=mk8e_...
jbang mk8 recipes</code></pre>
                    </article>
                  </div>
                </section>
                """.formatted(
                t(lang, "Enterprise Portal", "Portal Enterprise"), HtmlRenderer.esc(org.name()),
                t(lang, "License &amp; Organization", "Licença e Organização"),
                HtmlRenderer.esc(org.slug()), HtmlRenderer.esc(org.tier()), HtmlRenderer.esc(org.status()),
                t(lang, "Valid until", "Válido até"), HtmlRenderer.esc(exp),
                t(lang, "Private Registry Quickstart", "Quickstart do Private Registry"),
                HtmlRenderer.esc(config.baseUrl())
        );
        renderPortal(ctx, org, t(lang, "Dashboard — MK8 Enterprise Portal", "Painel — Portal MK8 Enterprise"), "/enterprise/portal", lang, body);
    }

    private void portalModules(Context ctx) {
        Optional<EnterpriseOrg> orgOpt = currentPortalOrg(ctx);
        if (orgOpt.isEmpty()) { ctx.redirect("/enterprise/login"); return; }
        EnterpriseOrg org = orgOpt.get();
        Lang lang = resolveLang(ctx);

        List<PluginSummary> entPlugins = pluginService.search(PluginFilter.normalized(null, null, null, null, "recent", 1, 100)).items().stream()
                .filter(p -> !"PUBLIC".equalsIgnoreCase(repository.getPluginVisibility(p.id())))
                .filter(p -> RegistryRepository.isVisibleTo(repository.getPluginVisibility(p.id()), repository.getPluginOrgId(p.id()), orgOpt))
                .toList();
        List<RecipeSummary> entRecipes = recipeService.search(null).stream()
                .filter(r -> !"PUBLIC".equalsIgnoreCase(repository.getRecipeVisibility(r.name())))
                .filter(r -> RegistryRepository.isVisibleTo(repository.getRecipeVisibility(r.name()), repository.getRecipeOrgId(r.name()), orgOpt))
                .toList();

        StringBuilder pRows = new StringBuilder();
        for (PluginSummary p : entPlugins) {
            pRows.append("<tr><th><code>").append(HtmlRenderer.esc(p.id())).append("</code></th>")
                    .append("<td>").append(HtmlRenderer.esc(p.type())).append("</td>")
                    .append("<td><code>").append(HtmlRenderer.esc(p.latestVersion())).append("</code></td>")
                    .append("<td>").append(HtmlRenderer.esc(repository.getPluginVisibility(p.id()))).append("</td>")
                    .append("<td>").append(HtmlRenderer.esc(p.description())).append("</td></tr>");
        }
        if (pRows.isEmpty()) {
            pRows.append("<tr><td colspan=\"5\">").append(t(lang, "No private plugins published yet.", "Nenhum plugin privado publicado ainda.")).append("</td></tr>");
        }

        StringBuilder rRows = new StringBuilder();
        for (RecipeSummary r : entRecipes) {
            rRows.append("<tr><th><code>").append(HtmlRenderer.esc(r.name())).append("</code></th>")
                    .append("<td><code>").append(HtmlRenderer.esc(r.latestVersion())).append("</code></td>")
                    .append("<td>").append(HtmlRenderer.esc(repository.getRecipeVisibility(r.name()))).append("</td>")
                    .append("<td>").append(HtmlRenderer.esc(r.description())).append("</td></tr>");
        }
        if (rRows.isEmpty()) {
            rRows.append("<tr><td colspan=\"4\">").append(t(lang, "No private recipes published yet.", "Nenhuma receita privada publicada ainda.")).append("</td></tr>");
        }

        String body = """
                <section>
                  <h1>%s</h1>
                  <h2>%s</h2>
                  <div class="table-wrap"><table>
                    <thead><tr><th>ID</th><th>Type</th><th>Version</th><th>Visibility</th><th>Description</th></tr></thead>
                    <tbody>%s</tbody>
                  </table></div>
                  <h2 style="margin-top:1.5rem;">%s</h2>
                  <div class="table-wrap"><table>
                    <thead><tr><th>Recipe</th><th>Version</th><th>Visibility</th><th>Description</th></tr></thead>
                    <tbody>%s</tbody>
                  </table></div>
                </section>
                """.formatted(
                t(lang, "Private Enterprise Modules &amp; Recipes", "Módulos e Receitas Privadas Enterprise"),
                t(lang, "Enterprise Plugins", "Plugins Enterprise"), pRows.toString(),
                t(lang, "Enterprise Recipes", "Receitas Enterprise"), rRows.toString()
        );
        renderPortal(ctx, org, t(lang, "Modules — MK8 Enterprise Portal", "Módulos — Portal MK8 Enterprise"), "/enterprise/portal/modules", lang, body);
    }

    private void portalTokens(Context ctx) {
        Optional<EnterpriseOrg> orgOpt = currentPortalOrg(ctx);
        if (orgOpt.isEmpty()) { ctx.redirect("/enterprise/login"); return; }
        EnterpriseOrg org = orgOpt.get();
        Lang lang = resolveLang(ctx);
        // Single-use HttpOnly flash cookie: never expose raw mk8e_ tokens in URLs or proxy logs.
        String createdToken = ctx.cookie(ENT_FLASH_TOKEN_COOKIE);
        if (createdToken != null && !createdToken.isBlank()) {
            ctx.removeCookie(ENT_FLASH_TOKEN_COOKIE, "/enterprise/portal");
        }
        String banner = (createdToken != null && !createdToken.isBlank())
                ? "<article class=\"card\" style=\"border-color:#16a34a;\"><strong>"
                  + t(lang, "New token created (copy now — shown once):", "Novo token criado (copie agora — exibido uma única vez):")
                  + "</strong><pre><code>" + HtmlRenderer.esc(createdToken) + "</code></pre></article>"
                : "";
        StringBuilder rows = new StringBuilder();
        for (EnterpriseToken t : repository.listEnterpriseTokens(org.id())) {
            String status = t.revokedAt() != null ? "REVOKED" : "ACTIVE";
            String action = t.revokedAt() != null ? ""
                    : "<form action=\"/enterprise/portal/tokens/" + t.id() + "/revoke\" method=\"POST\" style=\"margin:0;\">"
                      + "<button class=\"btn\" type=\"submit\">Revoke</button></form>";
            rows.append("<tr><th>").append(HtmlRenderer.esc(t.name())).append("</th>")
                    .append("<td><code>").append(HtmlRenderer.esc(t.prefix())).append("...</code></td>")
                    .append("<td><code>").append(status).append("</code></td>")
                    .append("<td>").append(action).append("</td></tr>");
        }
        String body = """
                <section>
                  <h1>%s</h1>
                  %s
                  <form class="card" action="/enterprise/portal/tokens" method="POST" style="margin:1rem 0;">
                    <label for="name"><strong>%s</strong></label>
                    <input id="name" name="name" type="text" required placeholder="prod-k8s-eu" style="padding:0.5rem;margin:0 0.5rem;">
                    <button class="btn btn-primary" type="submit">%s</button>
                  </form>
                  <div class="table-wrap"><table>
                    <thead><tr><th>Name</th><th>Prefix</th><th>Status</th><th>Action</th></tr></thead>
                    <tbody>%s</tbody>
                  </table></div>
                </section>
                """.formatted(
                t(lang, "Organization Registry Tokens (mk8e_)", "Tokens do Private Registry (mk8e_)"),
                banner,
                t(lang, "Token label:", "Nome do token:"),
                t(lang, "Create Token", "Criar Token"),
                rows.toString()
        );
        renderPortal(ctx, org, t(lang, "Tokens — MK8 Enterprise Portal", "Tokens — Portal MK8 Enterprise"), "/enterprise/portal/tokens", lang, body);
    }

    private void portalCreateToken(Context ctx) {
        Optional<EnterpriseOrg> orgOpt = currentPortalOrg(ctx);
        if (orgOpt.isEmpty()) { ctx.redirect("/enterprise/login"); return; }
        String name = ctx.formParam("name");
        if (name == null || name.isBlank()) name = "portal-token";
        String raw = ApiTokens.newEnterpriseToken();
        repository.createEnterpriseToken(orgOpt.get().id(), name.trim(), ApiTokens.displayPrefix(raw), ApiTokens.hash(raw), orgOpt.get().expiresAt());
        Cookie flash = new Cookie(ENT_FLASH_TOKEN_COOKIE, raw, "/enterprise/portal", 60, config.isHttps(), 0, true);
        flash.setSameSite(SameSite.STRICT);
        ctx.cookie(flash);
        ctx.redirect("/enterprise/portal/tokens");
    }

    private void portalRevokeToken(Context ctx) {
        Optional<EnterpriseOrg> orgOpt = currentPortalOrg(ctx);
        if (orgOpt.isEmpty()) { ctx.redirect("/enterprise/login"); return; }
        long tokenId = Long.parseLong(ctx.pathParam("id"));
        boolean owns = repository.listEnterpriseTokens(orgOpt.get().id()).stream().anyMatch(t -> t.id() == tokenId);
        if (owns) repository.revokeEnterpriseToken(tokenId);
        ctx.redirect("/enterprise/portal/tokens");
    }

    private void portalCompliancePack(Context ctx) {
        Optional<EnterpriseOrg> orgOpt = currentPortalOrg(ctx);
        if (orgOpt.isEmpty()) { ctx.redirect("/enterprise/login"); return; }
        EnterpriseOrg org = orgOpt.get();
        Lang lang = resolveLang(ctx);
        String body = """
                <section>
                  <h1>%s</h1>
                  <p class="lead">%s</p>
                  <div class="grid">
                    <article class="card">
                      <h3>DORA &amp; EU AI Act Verification</h3>
                      <p>%s</p>
                      <pre><code>jbang scripts/VerifyAudit.java logs/audit-enterprise.jsonl</code></pre>
                    </article>
                    <article class="card">
                      <h3>Offline Ed25519 License</h3>
                      <p>%s</p>
                      <pre><code>export MK8_ENTERPRISE_LICENSE=/etc/mk8/license.json
export MK8_LICENSE_PUBKEY=&lt;base64-ed25519-pub&gt;</code></pre>
                    </article>
                  </div>
                </section>
                """.formatted(
                t(lang, "CISO / DPO Compliance Pack", "Pacote de Compliance CISO / DPO"),
                t(lang, "Technical controls and audit verification procedures for European regulatory review.",
                        "Controles técnicos e procedimentos de verificação para auditorias regulatórias europeias."),
                t(lang, "Verify tamper-evident SHA-256 hash-chain integrity offline at any time:",
                        "Verifique a integridade da hash-chain SHA-256 offline a qualquer momento:"),
                t(lang, "Air-gapped cryptographic license verification with zero outbound calls:",
                        "Validação criptográfica air-gapped sem chamadas externas:")
        );
        renderPortal(ctx, org, t(lang, "Compliance Pack — MK8 Enterprise Portal", "Compliance Pack — Portal MK8 Enterprise"), "/enterprise/portal/compliance-pack", lang, body);
    }

    private void portalAcademy(Context ctx) {
        Optional<EnterpriseOrg> orgOpt = currentPortalOrg(ctx);
        if (orgOpt.isEmpty()) { ctx.redirect("/enterprise/login"); return; }
        EnterpriseOrg org = orgOpt.get();
        Lang lang = resolveLang(ctx);
        String body = """
                <section>
                  <h1>MK8 Academy</h1>
                  <p class="lead">%s</p>
                  <div class="grid">
                    <article class="card"><h3>Track 1–5: MK8 Core &amp; Plugins (EN/PT)</h3><p>%s</p></article>
                    <article class="card"><h3>Track 6: MK8 Enterprise Architecture</h3><p>%s</p></article>
                  </div>
                </section>
                """.formatted(
                t(lang, "1-day enablement curriculum for enterprise Java teams and consultancy partners.",
                        "Trilha de habilitação de 1 dia para times Java corporativos e consultorias parceiras."),
                t(lang, "5 bilingual decks (118 slides) covering UDS microkernel, interceptors, Vault, recipes, and 99% zero-LLM patterns.",
                        "5 decks bilíngues (118 slides) cobrindo microkernel UDS, interceptors, Vault, receitas e padrões 99% zero-LLM."),
                t(lang, "No-fork EXTRA_SOURCES composition, Ed25519 licensing, AuditEnterprise hash-chain, and Private Registry operations.",
                        "Composição sem fork via EXTRA_SOURCES, licença Ed25519, hash-chain AuditEnterprise e operação do Private Registry.")
        );
        renderPortal(ctx, org, t(lang, "MK8 Academy — Enterprise Portal", "MK8 Academy — Portal Enterprise"), "/enterprise/portal/academy", lang, body);
    }

    private void renderPortal(Context ctx, EnterpriseOrg org, String title, String activePath, Lang lang, String mainContent) {
        String nonce = ctx.attribute("cspNonce");
        if (nonce == null) nonce = "";
        String langSwitch = lang == Lang.PT
                ? "<a class=\"lang-toggle\" href=\"/lang/en\" hreflang=\"en\" aria-label=\"Switch language to English\">EN</a>"
                : "<a class=\"lang-toggle\" href=\"/lang/pt\" hreflang=\"pt-BR\" aria-label=\"Mudar idioma para Português\">PT</a>";
        ctx.header("X-Robots-Tag", "noindex, nofollow");
        String html = """
                <!DOCTYPE html>
                <html lang="%s">
                <head>
                  <meta charset="utf-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
                  <meta name="color-scheme" content="light dark">
                  <meta name="robots" content="noindex, nofollow">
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
                      <a class="site-logo" href="/enterprise/portal">
                        <img class="logo-icon" src="/favicon.svg" alt="" width="28" height="28">
                        <span>Portal · <strong>%s</strong></span>
                      </a>
                      <div class="header-actions">
                        <nav class="site-nav" aria-label="Enterprise Portal">
                          <button class="menu-button" type="button" popovertarget="site-menu" popovertargetaction="toggle" aria-controls="site-menu">
                            <span aria-hidden="true">☰</span>
                            <span>Menu</span>
                          </button>
                          <ul id="site-menu" class="site-menu" popover="auto">
                            <li><a href="/enterprise/portal"%s>Dashboard</a></li>
                            <li><a href="/enterprise/portal/modules"%s>Modules</a></li>
                            <li><a href="/enterprise/portal/tokens"%s>Tokens</a></li>
                            <li><a href="/enterprise/portal/compliance-pack"%s>Compliance</a></li>
                            <li><a href="/enterprise/portal/academy"%s>Academy</a></li>
                            <li><form action="/enterprise/logout" method="POST" style="margin:0;"><button class="nav-logout-btn" type="submit">%s</button></form></li>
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
                  <main class="container">%s</main>
                  <footer class="site-footer">
                    <div class="container footer-inner">
                      <span>MK8 Enterprise Portal · %s</span>
                      <span><a href="/enterprise">Enterprise</a> · <a href="/">OSS Registry</a> · <a href="/security">%s</a></span>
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
                HtmlRenderer.esc(org.name()),
                current(activePath, "/enterprise/portal"),
                current(activePath, "/enterprise/portal/modules"),
                current(activePath, "/enterprise/portal/tokens"),
                current(activePath, "/enterprise/portal/compliance-pack"),
                current(activePath, "/enterprise/portal/academy"),
                t(lang, "Sign out", "Sair"),
                langSwitch,
                t(lang, "Toggle light/dark theme", "Alternar tema claro/escuro"),
                t(lang, "Toggle theme", "Alternar tema"),
                mainContent,
                HtmlRenderer.esc(org.name()),
                t(lang, "Security", "Segurança"),
                HtmlRenderer.assetHash("/public/js/app.js")
        );
        ctx.html(html);
    }

    private String signOrgCookie(long orgId) {
        String payload = orgId + "." + (Instant.now().getEpochSecond() + 8 * 3600);
        String sig = hmacSha256(payload, config.sessionSecret());
        return payload + "." + sig;
    }

    private Long verifyOrgCookie(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String[] parts = raw.split("\\.");
        if (parts.length != 3) return null;
        try {
            long orgId = Long.parseLong(parts[0]);
            long exp = Long.parseLong(parts[1]);
            if (exp < Instant.now().getEpochSecond()) return null;
            String expected = hmacSha256(parts[0] + "." + parts[1], config.sessionSecret());
            return constantTimeEquals(expected, parts[2]) ? orgId : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String hmacSha256(String data, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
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

    private void listOrgMembers(Context ctx) {
        if (!requireAdmin(ctx)) return;
        long orgId = Long.parseLong(ctx.pathParam("id"));
        ctx.json(Map.of("items", repository.listEnterpriseMembers(orgId)));
    }

    private void addOrgMember(Context ctx) {
        if (!requireAdmin(ctx)) return;
        try {
            long orgId = Long.parseLong(ctx.pathParam("id"));
            JsonNode body = mapper.readTree(ctx.body());
            String gh = body.path("githubUsername").asText("").trim();
            String email = body.path("email").asText("").trim();
            String role = body.path("role").asText("member").trim();
            if (gh.isEmpty() && email.isEmpty()) {
                ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "githubUsername or email is required"));
                return;
            }
            EnterpriseMember m = repository.addEnterpriseMember(orgId, gh, email, role);
            ctx.status(HttpStatus.CREATED).json(m);
        } catch (IllegalArgumentException e) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            ctx.status(HttpStatus.BAD_REQUEST).json(Map.of("error", "Invalid request"));
        }
    }

    private void removeOrgMember(Context ctx) {
        if (!requireAdmin(ctx)) return;
        long id = Long.parseLong(ctx.pathParam("id"));
        if (!repository.removeEnterpriseMember(id)) {
            ctx.status(HttpStatus.NOT_FOUND).json(Map.of("error", "Member not found"));
            return;
        }
        ctx.json(Map.of("deleted", true, "id", id));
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
