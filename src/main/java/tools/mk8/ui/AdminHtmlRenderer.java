package tools.mk8.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import tools.mk8.config.AppConfig;
import tools.mk8.model.Models.*;
import tools.mk8.storage.StorageService;
import tools.mk8.ui.HtmlRenderer.Lang;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Server-rendered executive dashboard & CRUD console for /admin.
 * Pure semantic HTML5, inline SVG visualizations (CSP-safe, high-DPI), container-aware tables,
 * and full light/dark theme parity.
 */
public class AdminHtmlRenderer {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);
    private static final String[] CHART_COLORS = {
            "var(--chart-1)", "var(--chart-2)", "var(--chart-3)", "var(--chart-4)", "var(--chart-5)", "var(--muted)"
    };

    private final ObjectMapper mapper;

    public AdminHtmlRenderer(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public String renderNotConfigured(Lang lang) {
        String body = """
                <div class="admin-auth-wrap">
                  <div class="card admin-login-card">
                    <h1>%s</h1>
                    <p class="lead">%s</p>
                    <p><a class="btn btn-ghost" href="/">%s</a></p>
                  </div>
                </div>
                """.formatted(
                t(lang, "Admin Console Disabled", "Painel Admin Desabilitado"),
                t(lang, "Set the <code>ADMIN_TOKEN</code> environment variable to enable the admin console.",
                        "Defina a variável de ambiente <code>ADMIN_TOKEN</code> para habilitar o painel administrativo."),
                t(lang, "Back to site", "Voltar ao site")
        );
        return shell(t(lang, "Admin — mk8.tools", "Admin — mk8.tools"), lang, body);
    }

    public String renderLogin(String errorMessage, Lang lang) {
        String err = errorMessage != null && !errorMessage.isBlank()
                ? "<div class=\"alert\" role=\"alert\">" + esc(errorMessage) + "</div>"
                : "";
        String body = """
                <div class="admin-auth-wrap">
                  <div class="card admin-login-card">
                    <div class="admin-login-brand">
                      <img src="/img/kiwi-hero.jpg" alt="" width="44" height="44" class="admin-avatar-lg">
                      <div>
                        <span class="badge badge-accent">%s</span>
                        <h1 style="margin:0.25rem 0 0;">%s</h1>
                      </div>
                    </div>
                    <p class="lead" style="margin-block-start:0.85rem;">%s</p>
                    %s
                    <form class="form-stack" action="/admin/login" method="POST">
                      <div class="field">
                        <label for="admin-token">%s</label>
                        <input type="password" id="admin-token" name="token" required autofocus autocomplete="current-password" placeholder="mk8_adm_••••••••••••">
                      </div>
                      <div class="actions-row">
                        <button class="btn btn-primary" type="submit">%s</button>
                        <a class="btn btn-ghost" href="/">%s</a>
                      </div>
                    </form>
                  </div>
                </div>
                """.formatted(
                t(lang, "Restricted Access", "Acesso Restrito"),
                t(lang, "Admin Console", "Painel Administrativo"),
                t(lang, "Enter your <code>ADMIN_TOKEN</code> to manage users, plugins, recipes, tokens, and telemetry.",
                        "Informe o <code>ADMIN_TOKEN</code> para gerenciar usuários, plugins, receitas, tokens e telemetria."),
                err,
                t(lang, "Admin Token", "Token Administrativo"),
                t(lang, "Unlock Admin", "Entrar no Admin"),
                t(lang, "Back to site", "Voltar ao site")
        );
        return shell(t(lang, "Admin Login — mk8.tools", "Login Admin — mk8.tools"), lang, body);
    }

    public String renderConsole(
            String tab,
            String csrfToken,
            String flash,
            String error,
            String newToken,
            AdminDashboardStats stats,
            List<AdminCreatorView> creators,
            List<PluginSummary> plugins,
            List<RecipeSummary> recipes,
            List<AdminTokenView> tokens,
            PluginDetail editingPlugin,
            RecipeDetail editingRecipe,
            AdminCreatorView editingUser,
            boolean dbHealthy,
            StorageService storage,
            AppConfig config,
            Lang lang
    ) {
        String activeTab = switch (tab == null ? "" : tab) {
            case "plugins", "recipes", "tokens", "users" -> tab;
            default -> "overview";
        };

        StringBuilder main = new StringBuilder();
        main.append(renderHeaderBar(activeTab, stats, csrfToken, lang));
        if (flash != null && !flash.isBlank()) {
            main.append("<div class=\"alert alert-ok\" role=\"status\">").append(esc(flash)).append("</div>");
        }
        if (error != null && !error.isBlank()) {
            main.append("<div class=\"alert\" role=\"alert\">").append(esc(error)).append("</div>");
        }
        if (newToken != null && !newToken.isBlank()) {
            main.append("""
                    <div class="card" style="border-color: var(--ok); margin-block-end: 1.25rem;">
                      <strong>%s</strong>
                      <p class="hint" style="margin:0.35rem 0;">%s</p>
                      <code style="user-select:all;word-break:break-all;">%s</code>
                    </div>
                    """.formatted(
                    t(lang, "New publishing token created", "Novo token de publicação criado"),
                    t(lang, "Copy it now — it will not be shown again.", "Copie agora — ele não será exibido novamente."),
                    esc(newToken)
            ));
        }

        switch (activeTab) {
            case "plugins" -> main.append(renderPluginsTab(csrfToken, plugins, creators, editingPlugin, lang));
            case "recipes" -> main.append(renderRecipesTab(csrfToken, recipes, creators, editingRecipe, lang));
            case "tokens" -> main.append(renderTokensTab(csrfToken, tokens, creators, lang));
            case "users" -> main.append(renderUsersTab(csrfToken, creators, editingUser, lang));
            default -> main.append(renderOverviewTab(stats, creators, dbHealthy, storage, config, lang));
        }

        return shell(t(lang, "Admin Console — mk8.tools", "Painel Admin — mk8.tools"), lang, main.toString());
    }

    private String renderHeaderBar(String activeTab, AdminDashboardStats s, String csrfToken, Lang lang) {
        String langSwitch = lang == Lang.PT
                ? "<a class=\"lang-toggle\" href=\"/lang/en\" hreflang=\"en\" aria-label=\"English\">EN</a>"
                : "<a class=\"lang-toggle\" href=\"/lang/pt\" hreflang=\"pt-BR\" aria-label=\"Português\">PT</a>";

        return """
                <header class="admin-bar">
                  <div class="admin-bar-inner">
                    <div class="admin-brand">
                      <img src="/img/kiwi-hero.jpg" alt="" width="34" height="34" class="admin-avatar">
                      <div>
                        <strong class="admin-brand-title">mk8.tools</strong>
                        <span class="badge badge-accent">ADMIN</span>
                      </div>
                    </div>
                    <nav class="admin-tabs" aria-label="%s">
                      <a href="/admin?tab=overview"%s><img class="admin-tab-img" src="/img/admin-dashboard.jpg" alt="" width="22" height="22"> %s</a>
                      <a href="/admin?tab=plugins"%s><img class="admin-tab-img" src="/img/admin-plugins.jpg" alt="" width="22" height="22"> Plugins <span class="count-pill">%d</span></a>
                      <a href="/admin?tab=recipes"%s><img class="admin-tab-img" src="/img/admin-recipes.jpg" alt="" width="22" height="22"> %s <span class="count-pill">%d</span></a>
                      <a href="/admin?tab=tokens"%s><img class="admin-tab-img" src="/img/admin-tokens.jpg" alt="" width="22" height="22"> Tokens <span class="count-pill">%d</span></a>
                      <a href="/admin?tab=users"%s><img class="admin-tab-img" src="/img/admin-users.jpg" alt="" width="22" height="22"> %s <span class="count-pill">%d</span></a>
                    </nav>
                    <div class="admin-actions">
                      %s
                      <button id="theme-toggle" class="theme-toggle" type="button" aria-label="%s">
                        <span class="theme-icon-light" aria-hidden="true">🌙</span>
                        <span class="theme-icon-dark" aria-hidden="true">☀️</span>
                      </button>
                      <a class="btn btn-ghost btn-sm" href="/">%s</a>
                      <form action="/admin/logout" method="POST" style="margin:0;">
                        <input type="hidden" name="csrf_token" value="%s">
                        <button class="btn btn-ghost btn-sm" type="submit">%s</button>
                      </form>
                    </div>
                  </div>
                </header>
                """.formatted(
                t(lang, "Admin sections", "Seções admin"),
                tabAttr(activeTab, "overview"), t(lang, "Dashboard", "Dashboard"),
                tabAttr(activeTab, "plugins"), s.totalPlugins(),
                tabAttr(activeTab, "recipes"), t(lang, "Recipes", "Receitas"), s.totalRecipes(),
                tabAttr(activeTab, "tokens"), s.activeTokens(),
                tabAttr(activeTab, "users"), t(lang, "Users", "Usuários"), s.totalCreators(),
                langSwitch,
                t(lang, "Toggle theme", "Alternar tema"),
                t(lang, "Public Site", "Site Público"),
                esc(csrfToken),
                t(lang, "Sign out", "Sair")
        );
    }

    private String renderOverviewTab(
            AdminDashboardStats s,
            List<AdminCreatorView> creators,
            boolean dbHealthy,
            StorageService storage,
            AppConfig config,
            Lang lang
    ) {
        StringBuilder sb = new StringBuilder();

        // 1. Page Title & Live Telemetry Pulse Strip
        String nowStr = TIME_FMT.format(Instant.now());
        sb.append("""
                <section class="dash-hero" aria-labelledby="kpi-heading">
                  <div class="dash-hero-head">
                    <div class="page-banner" style="margin:0;">
                      <img class="page-mascot" src="/img/admin-dashboard.jpg" alt="Kiwi admin dashboard mascot" width="80" height="80">
                      <div>
                        <h1 id="kpi-heading" style="margin-block-end:0.25rem;">%s</h1>
                        <p class="hint" style="margin:0;">%s</p>
                      </div>
                    </div>
                    <div class="status-strip">
                      <span class="status-pill %s"><span class="pulse-dot"></span>%s · %s</span>
                      <span class="status-pill status-info">%s · %s</span>
                      <span class="status-pill %s">OAuth · %s</span>
                      <span class="status-pill %s">CF Analytics · %s</span>
                      <a class="btn btn-ghost btn-sm" href="/admin?tab=overview" title="%s">↻ %s</a>
                    </div>
                  </div>
                """.formatted(
                t(lang, "Registry &amp; Telemetry Dashboard", "Dashboard de Registro &amp; Telemetria"),
                t(lang, "Real-time overview of plugins, recipes, installers, tokens, and global usage · Snapshot: ",
                        "Visão em tempo real de plugins, receitas, instaladores, tokens e tráfego global · Captura: ") + nowStr,
                dbHealthy ? "status-ok" : "status-danger",
                config.hasDatabase() ? "PostgreSQL" : "In-Memory",
                dbHealthy ? "UP" : "DOWN",
                t(lang, "Storage", "Storage"),
                storage.type().toUpperCase(Locale.ROOT),
                config.hasGithubOAuth() ? "status-ok" : "status-muted",
                config.hasGithubOAuth() ? "ON" : "OFF",
                config.hasCloudflareAnalytics() ? "status-ok" : "status-muted",
                config.hasCloudflareAnalytics() ? "ON" : "OFF",
                t(lang, "Refresh dashboard", "Atualizar dashboard"),
                t(lang, "Refresh", "Atualizar")
        ));

        // 2. Derived metrics for KPI cards
        List<Long> plugin14d = s.dailyActivity().stream().map(DailyCount::pluginDownloads).toList();
        List<Long> installer14d = s.dailyActivity().stream().map(DailyCount::installerDownloads).toList();
        long sumPlugin14d = plugin14d.stream().mapToLong(Long::longValue).sum();
        long sumInstaller14d = installer14d.stream().mapToLong(Long::longValue).sum();

        int verifiedPct = s.totalPlugins() > 0 ? (int) Math.round(s.verifiedPlugins() * 100.0 / s.totalPlugins()) : 0;
        long totalTokens = s.activeTokens() + s.revokedTokens();
        int activeTokenPct = totalTokens > 0 ? (int) Math.round(s.activeTokens() * 100.0 / totalTokens) : 100;
        double avgPluginsPerUser = s.totalCreators() > 0 ? (double) s.totalPlugins() / s.totalCreators() : 0.0;

        long totalCountryDl = sumValues(s.downloadsByCountry());
        var topCountryEntry = s.downloadsByCountry().entrySet().stream().findFirst().orElse(null);
        String topCountryText = topCountryEntry != null && totalCountryDl > 0
                ? countryFlag(topCountryEntry.getKey()) + " " + topCountryEntry.getKey() + " (" + pct(topCountryEntry.getValue(), totalCountryDl) + "%)"
                : t(lang, "No geo data yet", "Sem dados geo ainda");

        long totalClientDl = sumValues(s.downloadsByClient());
        var topClientEntry = s.downloadsByClient().entrySet().stream().findFirst().orElse(null);
        String topClientName = topClientEntry != null ? topClientEntry.getKey() : "—";
        String topClientSub = topClientEntry != null && totalClientDl > 0
                ? topClientEntry.getValue() + " pulls (" + pct(topClientEntry.getValue(), totalClientDl) + "%)"
                : t(lang, "No client telemetry", "Sem telemetria");

        // 3. 8 Visual KPI Cards with SVG Icons, Sparklines & Progress Bars
        sb.append("<div class=\"kpi-grid\">");
        sb.append(kpiSparkCard(
                t(lang, "Plugin Downloads", "Downloads de Plugins"),
                fmtNum(s.totalPluginDownloads()),
                "+" + fmtNum(sumPlugin14d) + " " + t(lang, "in 14d", "em 14d"),
                svgIcon("download"), "accent-cyan", plugin14d, "var(--chart-1)"
        ));
        sb.append(kpiSparkCard(
                t(lang, "Installer Pulls", "Instaladores"),
                fmtNum(s.totalInstallerDownloads()),
                "+" + fmtNum(sumInstaller14d) + " " + t(lang, "in 14d · zip/ps1/sh", "em 14d · zip/ps1/sh"),
                svgIcon("terminal"), "accent-emerald", installer14d, "var(--chart-2)"
        ));
        sb.append(kpiMeterCard(
                t(lang, "Plugins Catalog", "Catálogo de Plugins"),
                fmtNum(s.totalPlugins()),
                s.totalPluginVersions() + " " + t(lang, "versions", "versões") + " · " + s.verifiedPlugins() + " " + t(lang, "verified", "verificados"),
                svgIcon("box"), "accent-violet", verifiedPct, "var(--chart-3)"
        ));
        sb.append(kpiSimpleCard(
                t(lang, "Users (Creators)", "Usuários (Criadores)"),
                fmtNum(s.totalCreators()),
                String.format(Locale.US, "%.1f %s", avgPluginsPerUser, t(lang, "plugins/user avg", "plugins/usuário")),
                svgIcon("users"), "accent-amber"
        ));
        sb.append(kpiSimpleCard(
                t(lang, "Recipes", "Receitas"),
                fmtNum(s.totalRecipes()),
                s.totalRecipeVersions() + " " + t(lang, "versions", "versões") + " · " + s.totalRecipeDownloads() + " pulls",
                svgIcon("layers"), "accent-emerald"
        ));
        sb.append(kpiMeterCard(
                t(lang, "Active Tokens", "Tokens Ativos"),
                fmtNum(s.activeTokens()),
                s.revokedTokens() + " " + t(lang, "revoked", "revogados") + " (" + activeTokenPct + "% live)",
                svgIcon("key"), "accent-cyan", activeTokenPct, "var(--chart-2)"
        ));
        sb.append(kpiSimpleCard(
                t(lang, "Global Reach", "Alcance Global"),
                s.downloadsByCountry().size() + " " + t(lang, "regions", "países"),
                t(lang, "Top: ", "Líder: ") + topCountryText,
                svgIcon("globe"), "accent-violet"
        ));
        sb.append(kpiSimpleCard(
                t(lang, "Primary Client", "Cliente Principal"),
                topClientName,
                topClientSub,
                svgIcon("cpu"), "accent-rose"
        ));
        sb.append("</div></section>");

        // 4. Hero Chart Row: 14-Day Velocity SVG Chart (2fr) + Ecosystem Health Gauge (1fr)
        long peakVal = s.dailyActivity().stream().mapToLong(d -> d.pluginDownloads() + d.installerDownloads()).max().orElse(0L);
        String peakDay = s.dailyActivity().stream()
                .max(Comparator.comparingLong(d -> d.pluginDownloads() + d.installerDownloads()))
                .map(d -> d.date().substring(5) + " (" + (d.pluginDownloads() + d.installerDownloads()) + ")")
                .orElse("—");

        sb.append("<div class=\"dash-hero-row\" style=\"margin-block-start:1.5rem;\">");
        sb.append("""
                <section class="card chart-hero-card">
                  <div class="card-head-row">
                    <div>
                      <h2 style="margin:0;">%s</h2>
                      <p class="hint" style="margin:0.2rem 0 0;">%s</p>
                    </div>
                    <div class="chart-pills">
                      <span class="badge">%s: <strong>%d</strong></span>
                      <span class="badge">%s: <strong>%s</strong></span>
                    </div>
                  </div>
                  <div class="svg-chart-wrap">
                    %s
                  </div>
                  <div class="chart-legend-row">
                    <span><i class="legend-dot" style="background:var(--chart-1)"></i> %s (%d)</span>
                    <span><i class="legend-dot" style="background:var(--chart-2)"></i> %s (%d)</span>
                  </div>
                </section>
                """.formatted(
                t(lang, "14-Day Download Velocity (UTC)", "Velocidade de Downloads — 14 Dias (UTC)"),
                t(lang, "Combined plugin bundle pulls (area curve) and installer pulls (bars)",
                        "Downloads de plugins (curva/área) e instaladores (barras)"),
                t(lang, "14d Total", "Total 14d"), sumPlugin14d + sumInstaller14d,
                t(lang, "Peak", "Pico"), esc(peakDay),
                renderVelocitySvg(s.dailyActivity(), peakVal),
                t(lang, "Plugin Pulls", "Downloads de Plugins"), sumPlugin14d,
                t(lang, "Installer Pulls", "Instaladores"), sumInstaller14d
        ));

        // Health & Verification Gauge Card
        long avgVersions = s.totalPlugins() > 0 ? Math.round((double) s.totalPluginVersions() / s.totalPlugins() * 10.0) : 0;
        sb.append("""
                <section class="card">
                  <h2 style="margin-block-end:0.35rem;">%s</h2>
                  <p class="hint" style="margin:0 0 1rem;">%s</p>
                  <div class="gauge-row">
                    %s
                    <div class="gauge-stats">
                      <div class="gauge-stat-item">
                        <span class="hint">%s</span>
                        <strong>%d / %d</strong>
                      </div>
                      <div class="gauge-stat-item">
                        <span class="hint">%s</span>
                        <strong>%.1f</strong>
                      </div>
                      <div class="gauge-stat-item">
                        <span class="hint">%s</span>
                        <strong>%d / %d</strong>
                      </div>
                    </div>
                  </div>
                  <div class="health-list">
                    <div class="health-row"><span>%s</span><span class="badge %s">%s</span></div>
                    <div class="health-row"><span>%s</span><span class="badge badge-accent">%s</span></div>
                    <div class="health-row"><span>%s</span><span class="badge %s">%s</span></div>
                    <div class="health-row"><span>%s</span><span class="badge %s">%s</span></div>
                  </div>
                </section>
                """.formatted(
                t(lang, "Ecosystem Health", "Saúde do Ecossistema"),
                t(lang, "Verification, releases &amp; runtime checks", "Verificação, versões e serviços ativos"),
                renderRadialGauge(verifiedPct, t(lang, "Verified", "Verif.")),
                t(lang, "Verified Plugins", "Plugins Verificados"), s.verifiedPlugins(), s.totalPlugins(),
                t(lang, "Versions / Plugin", "Versões / Plugin"), avgVersions / 10.0,
                t(lang, "Live API Tokens", "Tokens Ativos"), s.activeTokens(), totalTokens,
                t(lang, "Database", "Banco de Dados"), dbHealthy ? "badge-ok" : "badge-danger", dbHealthy ? "PostgreSQL UP" : "DOWN",
                t(lang, "Blob Storage", "Armazenamento"), storage.type().toUpperCase(Locale.ROOT),
                t(lang, "GitHub OAuth", "GitHub OAuth"), config.hasGithubOAuth() ? "badge-ok" : "", config.hasGithubOAuth() ? "Enabled" : "Off",
                t(lang, "Cloudflare Insights", "Cloudflare Analytics"), config.hasCloudflareAnalytics() ? "badge-ok" : "", config.hasCloudflareAnalytics() ? "Enabled" : "Off"
        ));
        sb.append("</div>");

        // 5. Three SVG Donut Charts Row (Plugins by Type, Downloads by Client, Installers by Kind)
        sb.append("<div class=\"donut-grid\" style=\"margin-block-start:1.5rem;\">");
        sb.append(renderDonutChartCard(
                t(lang, "Plugins by Type", "Plugins por Tipo"),
                String.valueOf(s.totalPlugins()),
                t(lang, "plugins", "plugins"),
                s.pluginsByType(),
                lang
        ));
        sb.append(renderDonutChartCard(
                t(lang, "Traffic by Client", "Tráfego por Cliente"),
                fmtNum(totalClientDl),
                t(lang, "pulls", "pulls"),
                s.downloadsByClient(),
                lang
        ));
        sb.append(renderDonutChartCard(
                t(lang, "Installers by Format", "Instaladores por Formato"),
                fmtNum(s.totalInstallerDownloads()),
                t(lang, "installs", "instal."),
                s.installerByKind(),
                lang
        ));
        sb.append("</div>");

        // 6. Geography + Top 10 Plugins Leaderboard
        sb.append("<div class=\"admin-split\" style=\"margin-block-start:1.5rem;\">");
        sb.append(renderGeoCard(s.downloadsByCountry(), lang));
        sb.append(renderTopPluginsVisualCard(s.topPlugins(), lang));
        sb.append("</div>");

        // 7. Top Contributors (Creators) + Top Recipes
        sb.append("<div class=\"admin-split\" style=\"margin-block-start:1.5rem;\">");
        sb.append(renderCreatorsLeaderboardCard(creators, lang));
        sb.append(renderTopRecipesCard(s.topRecipes(), lang));
        sb.append("</div>");

        // 8. Live Activity Stream (Container-aware Sticky Responsive Table)
        sb.append("<section class=\"card\" style=\"margin-block-start:1.5rem;\">");
        sb.append("""
                <div class="card-head-row" style="margin-block-end:0.75rem;">
                  <div>
                    <h2 style="margin:0;">%s</h2>
                    <p class="hint" style="margin:0.15rem 0 0;">%s</p>
                  </div>
                  <span class="badge">%d %s</span>
                </div>
                """.formatted(
                t(lang, "Recent Activity Stream", "Fluxo de Atividade Recente"),
                t(lang, "Latest 20 downloads and registry publications across plugins, installers, and recipes",
                        "Últimos 20 downloads e publicações de plugins, instaladores e receitas"),
                s.recentEvents().size(), t(lang, "events", "eventos")
        ));
        if (s.recentEvents().isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No events recorded yet.", "Nenhum evento registrado ainda.")).append("</p>");
        } else {
            sb.append("<div tabindex=\"0\" role=\"region\" aria-labelledby=\"events-cap\" class=\"table-wrapper\"><table>");
            sb.append("<caption id=\"events-cap\" class=\"visually-hidden\">").append(t(lang, "Recent events", "Eventos recentes")).append("</caption>");
            sb.append("<thead><tr><th scope=\"col\">Time (UTC)</th><th scope=\"col\">Event</th><th scope=\"col\">Target</th><th scope=\"col\">Region</th><th scope=\"col\">Client</th></tr></thead><tbody>");
            for (RecentEvent ev : s.recentEvents()) {
                String badgeCls = switch (ev.kind()) {
                    case "installer_download" -> "badge-ok";
                    case "plugin_publish", "recipe_publish" -> "badge-accent";
                    default -> "";
                };
                String flag = countryFlag(ev.country());
                sb.append("<tr>")
                        .append("<td><code>").append(TS_FMT.format(ev.createdAt())).append("</code></td>")
                        .append("<td><span class=\"badge ").append(badgeCls).append("\">").append(esc(ev.kind())).append("</span></td>")
                        .append("<th scope=\"row\"><code>").append(esc(ev.target())).append("</code></th>")
                        .append("<td>").append(flag.isEmpty() ? "" : flag + " ").append("<span>").append(esc(ev.country())).append("</span></td>")
                        .append("<td><span class=\"badge\">").append(esc(ev.clientType())).append("</span></td>")
                        .append("</tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</section>");
        return sb.toString();
    }

    // ── Dashboard Graphic Helpers (Pure SVG & CSS) ───────────────────────────

    private String kpiSparkCard(String label, String value, String sub, String iconSvg, String accentCls, List<Long> series, String color) {
        return """
                <div class="kpi-card">
                  <div class="kpi-top">
                    <span class="kpi-label">%s</span>
                    <span class="kpi-icon %s" aria-hidden="true">%s</span>
                  </div>
                  <div class="kpi-body">
                    <strong class="kpi-value">%s</strong>
                    <div class="kpi-spark">%s</div>
                  </div>
                  <span class="kpi-sub">%s</span>
                </div>
                """.formatted(label, accentCls, iconSvg, esc(value), renderSparklineSvg(series, color), esc(sub));
    }

    private String kpiMeterCard(String label, String value, String sub, String iconSvg, String accentCls, int pct, String color) {
        return """
                <div class="kpi-card">
                  <div class="kpi-top">
                    <span class="kpi-label">%s</span>
                    <span class="kpi-icon %s" aria-hidden="true">%s</span>
                  </div>
                  <strong class="kpi-value">%s</strong>
                  <div class="mini-meter" title="%d%%"><div class="mini-meter-fill" style="width:%d%%;background:%s;"></div></div>
                  <span class="kpi-sub">%s</span>
                </div>
                """.formatted(label, accentCls, iconSvg, esc(value), pct, pct, color, esc(sub));
    }

    private String kpiSimpleCard(String label, String value, String sub, String iconSvg, String accentCls) {
        return """
                <div class="kpi-card">
                  <div class="kpi-top">
                    <span class="kpi-label">%s</span>
                    <span class="kpi-icon %s" aria-hidden="true">%s</span>
                  </div>
                  <strong class="kpi-value">%s</strong>
                  <span class="kpi-sub">%s</span>
                </div>
                """.formatted(label, accentCls, iconSvg, esc(value), esc(sub));
    }

    private String renderSparklineSvg(List<Long> values, String color) {
        if (values == null || values.isEmpty()) return "";
        int w = 104, h = 32, pad = 3;
        long max = Math.max(1L, values.stream().mapToLong(Long::longValue).max().orElse(1L));
        int n = values.size();
        StringBuilder pts = new StringBuilder();
        for (int i = 0; i < n; i++) {
            double x = n == 1 ? w / 2.0 : pad + (w - 2.0 * pad) * i / (n - 1);
            double y = (h - pad) - ((h - 2.0 * pad) * values.get(i) / (double) max);
            pts.append(String.format(Locale.US, "%.1f,%.1f ", x, y));
        }
        String areaPts = pad + "," + (h - pad) + " " + pts + (w - pad) + "," + (h - pad);
        return """
                <svg viewBox="0 0 %d %d" width="%d" height="%d" class="spark-svg" aria-hidden="true">
                  <polygon points="%s" fill="%s" fill-opacity="0.16"/>
                  <polyline points="%s" fill="none" stroke="%s" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>
                </svg>
                """.formatted(w, h, w, h, areaPts, color, pts.toString().trim(), color);
    }

    private String renderVelocitySvg(List<DailyCount> days, long rawPeak) {
        int vw = 760, vh = 230;
        int ml = 38, mr = 14, mt = 18, mb = 28;
        int cw = vw - ml - mr;
        int ch = vh - mt - mb;
        long max = Math.max(4L, rawPeak);
        // Round max nicely to a multiple of 4 for crisp integer grid ticks
        long yMax = ((max + 3) / 4) * 4;

        StringBuilder svg = new StringBuilder();
        svg.append("<svg viewBox=\"0 0 ").append(vw).append(' ').append(vh).append("\" class=\"vel-svg\" role=\"img\" aria-label=\"14-day download velocity chart\">");
        svg.append("<defs><linearGradient id=\"velGrad\" x1=\"0\" y1=\"0\" x2=\"0\" y2=\"1\">")
                .append("<stop offset=\"0%\" stop-color=\"var(--chart-1)\" stop-opacity=\"0.35\"/>")
                .append("<stop offset=\"100%\" stop-color=\"var(--chart-1)\" stop-opacity=\"0.02\"/>")
                .append("</linearGradient></defs>");

        // Horizontal gridlines & Y ticks
        for (int t = 0; t <= 4; t++) {
            double y = mt + ch - (ch * t / 4.0);
            long tickVal = yMax * t / 4;
            svg.append(String.format(Locale.US,
                    "<line x1=\"%d\" y1=\"%.1f\" x2=\"%d\" y2=\"%.1f\" stroke=\"var(--border)\" stroke-dasharray=\"%s\" stroke-opacity=\"0.7\"/>",
                    ml, y, ml + cw, y, t == 0 ? "none" : "4 4"));
            svg.append(String.format(Locale.US,
                    "<text x=\"%d\" y=\"%.1f\" text-anchor=\"end\" font-size=\"11\" fill=\"var(--muted)\">%d</text>",
                    ml - 6, y + 4, tickVal));
        }

        int n = Math.max(1, days.size());
        double step = (double) cw / n;
        StringBuilder poly = new StringBuilder();
        StringBuilder area = new StringBuilder();
        StringBuilder barsAndDots = new StringBuilder();

        for (int i = 0; i < days.size(); i++) {
            DailyCount d = days.get(i);
            double cx = ml + step * i + step / 2.0;
            double pY = mt + ch - (ch * (double) d.pluginDownloads() / yMax);
            double iH = ch * (double) d.installerDownloads() / yMax;
            double iY = mt + ch - iH;

            if (i == 0) {
                area.append(String.format(Locale.US, "M %.1f %.1f ", cx, (double) (mt + ch)));
            }
            area.append(String.format(Locale.US, "L %.1f %.1f ", cx, pY));
            poly.append(String.format(Locale.US, "%s %.1f %.1f ", i == 0 ? "M" : "L", cx, pY));

            if (d.installerDownloads() > 0) {
                double bw = Math.min(18.0, step * 0.42);
                barsAndDots.append(String.format(Locale.US,
                        "<rect x=\"%.1f\" y=\"%.1f\" width=\"%.1f\" height=\"%.1f\" rx=\"4\" fill=\"var(--chart-2)\" fill-opacity=\"0.85\"><title>%s: %d installers</title></rect>",
                        cx - bw / 2.0, iY, bw, Math.max(2.0, iH), esc(d.date()), d.installerDownloads()));
            }

            // Data circle + invisible wider hover target
            barsAndDots.append(String.format(Locale.US,
                    "<circle cx=\"%.1f\" cy=\"%.1f\" r=\"%.1f\" fill=\"var(--surface)\" stroke=\"var(--chart-1)\" stroke-width=\"2.5\"><title>%s: %d plugin pulls · %d installer pulls</title></circle>",
                    cx, pY, d.pluginDownloads() > 0 ? 4.2 : 2.5, esc(d.date()), d.pluginDownloads(), d.installerDownloads()));

            // X-axis label (show every 2nd or first/last on narrow crowding)
            if (i % 2 == 0 || i == days.size() - 1) {
                barsAndDots.append(String.format(Locale.US,
                        "<text x=\"%.1f\" y=\"%d\" text-anchor=\"middle\" font-size=\"10.5\" fill=\"var(--muted)\">%s</text>",
                        cx, vh - 8, esc(d.date().substring(5))));
            }
        }
        if (!days.isEmpty()) {
            double lastX = ml + step * (days.size() - 1) + step / 2.0;
            area.append(String.format(Locale.US, "L %.1f %.1f Z", lastX, (double) (mt + ch)));
            svg.append("<path d=\"").append(area).append("\" fill=\"url(#velGrad)\"/>");
            svg.append("<path d=\"").append(poly).append("\" fill=\"none\" stroke=\"var(--chart-1)\" stroke-width=\"2.75\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>");
        }
        svg.append(barsAndDots);
        svg.append("</svg>");
        return svg.toString();
    }

    private String renderRadialGauge(int pct, String label) {
        double r = 46;
        double circ = 2 * Math.PI * r;
        double dash = circ * Math.max(0, Math.min(100, pct)) / 100.0;
        return """
                <div class="radial-gauge">
                  <svg viewBox="0 0 120 120" width="120" height="120" role="img" aria-label="%d%% %s">
                    <circle cx="60" cy="60" r="%.1f" fill="none" stroke="var(--surface-alt)" stroke-width="12"/>
                    <circle cx="60" cy="60" r="%.1f" fill="none" stroke="var(--chart-2)" stroke-width="12"
                            stroke-linecap="round" stroke-dasharray="%.2f %.2f" transform="rotate(-90 60 60)"/>
                    <text x="60" y="57" text-anchor="middle" font-size="22" font-weight="800" fill="var(--text)">%d%%</text>
                    <text x="60" y="75" text-anchor="middle" font-size="11" fill="var(--muted)">%s</text>
                  </svg>
                </div>
                """.formatted(pct, esc(label), r, r, dash, circ, pct, esc(label));
    }

    private String renderDonutChartCard(String title, String centerVal, String centerSub, Map<String, Long> data, Lang lang) {
        StringBuilder sb = new StringBuilder("<section class=\"card donut-card\">");
        sb.append("<h2 style=\"margin-block-end:0.75rem;\">").append(title).append("</h2>");
        long total = sumValues(data);
        if (data == null || data.isEmpty() || total == 0) {
            sb.append("<p class=\"hint\">").append(t(lang, "No telemetry yet.", "Sem dados ainda.")).append("</p></section>");
            return sb.toString();
        }

        double r = 52;
        double circ = 2 * Math.PI * r;
        StringBuilder arcs = new StringBuilder();
        StringBuilder legend = new StringBuilder("<ul class=\"donut-legend\">");

        double offset = 0;
        int idx = 0;
        for (Map.Entry<String, Long> e : data.entrySet()) {
            String color = CHART_COLORS[idx % CHART_COLORS.length];
            double len = circ * e.getValue() / (double) total;
            arcs.append(String.format(Locale.US,
                    "<circle cx=\"70\" cy=\"70\" r=\"%.1f\" fill=\"none\" stroke=\"%s\" stroke-width=\"16\" stroke-dasharray=\"%.2f %.2f\" stroke-dashoffset=\"%.2f\" transform=\"rotate(-90 70 70)\"><title>%s: %d (%d%%)</title></circle>",
                    r, color, Math.max(0.5, len - 1.5), circ, -offset, esc(e.getKey()), e.getValue(), pct(e.getValue(), total)));
            offset += len;

            legend.append("""
                    <li>
                      <span class="legend-key"><i class="legend-dot" style="background:%s"></i>%s</span>
                      <span class="legend-val"><strong>%d</strong> <small class="hint">(%d%%)</small></span>
                    </li>
                    """.formatted(color, esc(e.getKey()), e.getValue(), pct(e.getValue(), total)));
            idx++;
        }
        legend.append("</ul>");

        sb.append("""
                <div class="donut-body">
                  <svg viewBox="0 0 140 140" width="140" height="140" class="donut-svg" role="img" aria-label="%s">
                    <circle cx="70" cy="70" r="%.1f" fill="none" stroke="var(--surface-alt)" stroke-width="16"/>
                    %s
                    <text x="70" y="68" text-anchor="middle" font-size="22" font-weight="800" fill="var(--text)">%s</text>
                    <text x="70" y="84" text-anchor="middle" font-size="11" fill="var(--muted)">%s</text>
                  </svg>
                  %s
                </div>
                </section>
                """.formatted(esc(title), r, arcs.toString(), esc(centerVal), esc(centerSub), legend.toString()));
        return sb.toString();
    }

    private String renderGeoCard(Map<String, Long> byCountry, Lang lang) {
        StringBuilder sb = new StringBuilder("<section class=\"card\">");
        sb.append("<div class=\"card-head-row\" style=\"margin-block-end:0.75rem;\"><h2 style=\"margin:0;\">")
                .append(t(lang, "Geographic Distribution", "Distribuição Geográfica")).append("</h2>")
                .append("<span class=\"badge\">").append(byCountry.size()).append(" ").append(t(lang, "regions", "regiões")).append("</span></div>");
        long total = sumValues(byCountry);
        if (byCountry.isEmpty() || total == 0) {
            sb.append("<p class=\"hint\">").append(t(lang, "No downloads recorded yet.", "Nenhum download ainda.")).append("</p></section>");
            return sb.toString();
        }
        long max = byCountry.values().stream().mapToLong(Long::longValue).max().orElse(1L);
        sb.append("<div class=\"bar-list\">");
        int idx = 0;
        for (Map.Entry<String, Long> e : byCountry.entrySet()) {
            int widthPct = (int) Math.max(3, Math.round(e.getValue() * 100.0 / max));
            int sharePct = pct(e.getValue(), total);
            String flag = countryFlag(e.getKey());
            String color = CHART_COLORS[idx % CHART_COLORS.length];
            sb.append("""
                    <div class="bar-row">
                      <div class="bar-meta">
                        <span>%s<strong>%s</strong></span>
                        <span><strong>%d</strong> <small class="hint">(%d%%)</small></span>
                      </div>
                      <div class="bar-track"><div class="bar-fill" style="width:%d%%;background:%s;"></div></div>
                    </div>
                    """.formatted(flag.isEmpty() ? "" : flag + " ", esc(e.getKey()), e.getValue(), sharePct, widthPct, color));
            idx++;
        }
        sb.append("</div></section>");
        return sb.toString();
    }

    private String renderTopPluginsVisualCard(List<PluginSummary> topPlugins, Lang lang) {
        StringBuilder sb = new StringBuilder("<section class=\"card\">");
        sb.append("<div class=\"card-head-row\" style=\"margin-block-end:0.75rem;\"><h2 style=\"margin:0;\">")
                .append(t(lang, "Top 10 Plugins Leaderboard", "Top 10 Plugins")).append("</h2>")
                .append("<a class=\"btn btn-ghost btn-sm\" href=\"/admin?tab=plugins\">").append(t(lang, "Manage", "Gerenciar")).append(" →</a></div>");
        if (topPlugins.isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No plugins yet.", "Nenhum plugin ainda.")).append("</p></section>");
            return sb.toString();
        }
        long maxDl = Math.max(1L, topPlugins.stream().mapToLong(PluginSummary::downloads).max().orElse(1L));
        sb.append("<div class=\"rank-list\">");
        for (int i = 0; i < topPlugins.size(); i++) {
            PluginSummary p = topPlugins.get(i);
            int widthPct = (int) Math.max(p.downloads() > 0 ? 4 : 0, Math.round(p.downloads() * 100.0 / maxDl));
            String rankCls = i == 0 ? "rank-1" : (i == 1 ? "rank-2" : (i == 2 ? "rank-3" : ""));
            sb.append("""
                    <div class="rank-row">
                      <span class="rank-num %s">#%d</span>
                      <div class="rank-main">
                        <div class="rank-head">
                          <a href="/admin?tab=plugins&editPlugin=%s"><strong>%s</strong></a>
                          <span class="rank-meta"><span class="badge">%s</span> · @%s · <strong>%d</strong></span>
                        </div>
                        <div class="bar-track"><div class="bar-fill" style="width:%d%%;background:var(--chart-1);"></div></div>
                      </div>
                    </div>
                    """.formatted(rankCls, i + 1, esc(p.id()), esc(p.id()), esc(p.type()), esc(p.author().username()), p.downloads(), widthPct));
        }
        sb.append("</div></section>");
        return sb.toString();
    }

    private String renderCreatorsLeaderboardCard(List<AdminCreatorView> creators, Lang lang) {
        StringBuilder sb = new StringBuilder("<section class=\"card\">");
        sb.append("<div class=\"card-head-row\" style=\"margin-block-end:0.75rem;\"><h2 style=\"margin:0;\">")
                .append(t(lang, "Top Contributors", "Principais Criadores")).append("</h2>")
                .append("<a class=\"btn btn-ghost btn-sm\" href=\"/admin?tab=users\">").append(t(lang, "Users", "Usuários")).append(" →</a></div>");
        if (creators.isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No users yet.", "Nenhum usuário ainda.")).append("</p></section>");
            return sb.toString();
        }
        List<AdminCreatorView> sorted = creators.stream()
                .sorted(Comparator.comparingLong((AdminCreatorView c) -> c.pluginCount() + c.recipeCount()).reversed()
                        .thenComparingLong(AdminCreatorView::id))
                .limit(8)
                .toList();
        sb.append("<div tabindex=\"0\" role=\"region\" aria-labelledby=\"creators-cap\" class=\"table-wrapper\"><table>");
        sb.append("<caption id=\"creators-cap\" class=\"visually-hidden\">Creators leaderboard</caption>");
        sb.append("<thead><tr><th scope=\"col\">Creator</th><th scope=\"col\">Plugins</th><th scope=\"col\">Recipes</th><th scope=\"col\">Tokens</th></tr></thead><tbody>");
        for (AdminCreatorView c : sorted) {
            String avatar = c.avatarUrl() != null && !c.avatarUrl().isBlank()
                    ? "<img src=\"" + esc(c.avatarUrl()) + "\" alt=\"\" width=\"24\" height=\"24\" class=\"mini-avatar\">"
                    : "<span class=\"mini-avatar-fallback\">" + esc(c.username().substring(0, 1).toUpperCase(Locale.ROOT)) + "</span>";
            sb.append("<tr><th scope=\"row\"><a class=\"user-cell\" href=\"/admin?tab=users&editUser=").append(c.id()).append("\">")
                    .append(avatar).append("<span>@").append(esc(c.username())).append("</span></a></th>")
                    .append("<td><span class=\"badge\">").append(c.pluginCount()).append("</span></td>")
                    .append("<td>").append(c.recipeCount()).append("</td>")
                    .append("<td>").append(c.activeTokenCount()).append("</td></tr>");
        }
        sb.append("</tbody></table></div></section>");
        return sb.toString();
    }

    private String renderTopRecipesCard(List<RecipeSummary> topRecipes, Lang lang) {
        StringBuilder sb = new StringBuilder("<section class=\"card\">");
        sb.append("<div class=\"card-head-row\" style=\"margin-block-end:0.75rem;\"><h2 style=\"margin:0;\">")
                .append(t(lang, "Top Recipes", "Top Receitas")).append("</h2>")
                .append("<a class=\"btn btn-ghost btn-sm\" href=\"/admin?tab=recipes\">").append(t(lang, "Manage", "Gerenciar")).append(" →</a></div>");
        if (topRecipes.isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No recipes yet.", "Nenhuma receita ainda.")).append("</p></section>");
            return sb.toString();
        }
        sb.append("<div tabindex=\"0\" role=\"region\" aria-labelledby=\"recipes-cap\" class=\"table-wrapper\"><table>");
        sb.append("<caption id=\"recipes-cap\" class=\"visually-hidden\">Top recipes</caption>");
        sb.append("<thead><tr><th scope=\"col\">Name</th><th scope=\"col\">Version</th><th scope=\"col\">Plugins</th><th scope=\"col\">Author</th><th scope=\"col\">Downloads</th></tr></thead><tbody>");
        for (RecipeSummary r : topRecipes) {
            sb.append("<tr><th scope=\"row\"><a href=\"/admin?tab=recipes&editRecipe=").append(esc(r.name())).append("\">").append(esc(r.name())).append("</a></th>")
                    .append("<td><code>").append(esc(r.latestVersion())).append("</code></td>")
                    .append("<td>").append(r.plugins().size()).append("</td>")
                    .append("<td>@").append(esc(r.author().username())).append("</td>")
                    .append("<td><strong>").append(r.downloads()).append("</strong></td></tr>");
        }
        sb.append("</tbody></table></div></section>");
        return sb.toString();
    }

    // ── CRUD Tabs ────────────────────────────────────────────────────────────

    private String renderPluginsTab(String csrfToken, List<PluginSummary> plugins, List<AdminCreatorView> creators, PluginDetail editing, Lang lang) {
        StringBuilder sb = new StringBuilder();
        sb.append(adminTabBanner("/img/admin-plugins.jpg", "Kiwi admin plugins mascot",
                t(lang, "Manage Plugins", "Gerenciar Plugins"),
                t(lang, "Publish bundles, assign owners, verify releases, or prune versions.",
                        "Publique pacotes, atribua autores, verifique releases ou remova versões.")));

        if (editing != null) {
            sb.append(renderPluginEditCard(csrfToken, editing, creators, lang));
        }

        sb.append("""
                <section class="card" style="margin-block-end:1.5rem;">
                  <h2>%s</h2>
                  <form class="form-stack" action="/admin/plugins/create" method="POST" enctype="multipart/form-data">
                    <input type="hidden" name="csrf_token" value="%s">
                    <div class="admin-split">
                      <div class="field">
                        <label for="plug-author">%s</label>
                        <select id="plug-author" name="authorId" required>%s</select>
                      </div>
                      <div class="field">
                        <label for="plug-bundle">%s</label>
                        <input type="file" id="plug-bundle" name="bundle" accept=".zip,application/zip" required>
                      </div>
                    </div>
                    <div class="admin-split">
                      <div class="field">
                        <label for="plug-repo">%s</label>
                        <input type="url" id="plug-repo" name="repositoryUrl" placeholder="https://github.com/user/repo">
                      </div>
                      <div class="field">
                        <label for="plug-changelog">%s</label>
                        <input type="text" id="plug-changelog" name="changelog" placeholder="Initial release">
                      </div>
                    </div>
                    <div class="actions-row"><button class="btn btn-primary" type="submit">%s</button></div>
                  </form>
                </section>
                """.formatted(
                t(lang, "Publish Plugin Bundle (.zip)", "Publicar Pacote de Plugin (.zip)"),
                esc(csrfToken),
                t(lang, "Owner (Creator)", "Autor (Criador)"),
                creatorOptions(creators, 0),
                t(lang, "Bundle (.zip)", "Pacote (.zip)"),
                t(lang, "Repository URL (optional)", "URL do Repositório (opcional)"),
                t(lang, "Changelog (optional)", "Changelog (opcional)"),
                t(lang, "Upload &amp; Publish", "Enviar e Publicar")
        ));

        sb.append("<section class=\"card\"><h2>").append(t(lang, "All Plugins", "Todos os Plugins")).append(" (").append(plugins.size()).append(")</h2>");
        if (plugins.isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No plugins registered.", "Nenhum plugin registrado.")).append("</p>");
        } else {
            sb.append("<div tabindex=\"0\" role=\"region\" aria-labelledby=\"plugins-cap\" class=\"table-wrapper\"><table>");
            sb.append("<caption id=\"plugins-cap\" class=\"visually-hidden\">All plugins</caption>");
            sb.append("<thead><tr><th scope=\"col\">ID</th><th scope=\"col\">Type</th><th scope=\"col\">Version</th><th scope=\"col\">Author</th><th scope=\"col\">Verified</th><th scope=\"col\">Downloads</th><th scope=\"col\">Actions</th></tr></thead><tbody>");
            for (PluginSummary p : plugins) {
                sb.append("<tr>")
                        .append("<th scope=\"row\"><strong>").append(esc(p.id())).append("</strong><div class=\"hint\">").append(esc(truncate(p.description(), 60))).append("</div></th>")
                        .append("<td><span class=\"badge\">").append(esc(p.type())).append("</span></td>")
                        .append("<td><code>").append(esc(p.latestVersion())).append("</code></td>")
                        .append("<td>@").append(esc(p.author().username())).append("</td>")
                        .append("<td>").append(p.verified() ? "<span class=\"badge badge-ok\">verified</span>" : "<span class=\"badge\">unverified</span>").append("</td>")
                        .append("<td>").append(p.downloads()).append("</td>")
                        .append("<td class=\"actions-cell\">")
                        .append("<a class=\"btn btn-ghost btn-sm\" href=\"/admin?tab=plugins&editPlugin=").append(esc(p.id())).append("\">").append(t(lang, "Edit", "Editar")).append("</a>")
                        .append("<form action=\"/admin/plugins/").append(esc(p.id())).append("/verify\" method=\"POST\" style=\"display:inline;\">")
                        .append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(esc(csrfToken)).append("\">")
                        .append("<input type=\"hidden\" name=\"verified\" value=\"").append(!p.verified()).append("\">")
                        .append("<button class=\"btn btn-ghost btn-sm\" type=\"submit\">").append(p.verified() ? t(lang, "Unverify", "Desverificar") : t(lang, "Verify", "Verificar")).append("</button></form>")
                        .append("<form action=\"/admin/plugins/").append(esc(p.id())).append("/delete\" method=\"POST\" style=\"display:inline;\">")
                        .append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(esc(csrfToken)).append("\">")
                        .append("<button class=\"btn btn-danger btn-sm\" type=\"submit\">").append(t(lang, "Delete", "Excluir")).append("</button></form>")
                        .append("</td></tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</section>");
        return sb.toString();
    }

    private String renderPluginEditCard(String csrfToken, PluginDetail p, List<AdminCreatorView> creators, Lang lang) {
        long currentAuthorId = creators.stream()
                .filter(c -> c.username().equals(p.author().username()))
                .mapToLong(AdminCreatorView::id).findFirst().orElse(0L);
        String tagsCsv = String.join(", ", p.version() != null && p.version().manifest() != null && p.version().manifest().has("tags")
                ? jsonArrayToList(p.version().manifest().get("tags")) : List.of());
        String capsCsv = String.join(", ", p.version() != null && p.version().manifest() != null && p.version().manifest().has("capabilities")
                ? jsonArrayToList(p.version().manifest().get("capabilities")) : List.of());

        StringBuilder versionsHtml = new StringBuilder("<div tabindex=\"0\" role=\"region\" aria-label=\"Versions\" class=\"table-wrapper\" style=\"margin-block-start:1rem;\"><table><thead><tr><th>Version</th><th>Size</th><th>SHA-256</th><th>Actions</th></tr></thead><tbody>");
        for (PluginVersionInfo v : p.versions()) {
            versionsHtml.append("<tr><td><code>").append(esc(v.version())).append("</code></td>")
                    .append("<td>").append(v.sizeBytes()).append(" B</td>")
                    .append("<td><code>").append(esc(truncate(v.sha256(), 16))).append("</code></td>")
                    .append("<td><form action=\"/admin/plugins/").append(esc(p.id())).append("/versions/").append(esc(v.version())).append("/delete\" method=\"POST\" style=\"display:inline;\">")
                    .append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(esc(csrfToken)).append("\">")
                    .append("<button class=\"btn btn-danger btn-sm\" type=\"submit\">").append(t(lang, "Delete Version", "Excluir Versão")).append("</button></form></td></tr>");
        }
        versionsHtml.append("</tbody></table></div>");

        return """
                <section class="card" style="border-color: var(--brand); margin-block-end:1.5rem;">
                  <h2>%s: <code>%s</code></h2>
                  <form class="form-stack" action="/admin/plugins/%s/update" method="POST">
                    <input type="hidden" name="csrf_token" value="%s">
                    <div class="admin-split">
                      <div class="field">
                        <label for="ep-author">%s</label>
                        <select id="ep-author" name="authorId" required>%s</select>
                      </div>
                      <div class="field">
                        <label for="ep-type">%s</label>
                        <select id="ep-type" name="type">
                          <option value="tool"%s>tool</option>
                          <option value="agent"%s>agent</option>
                          <option value="system"%s>system</option>
                        </select>
                      </div>
                    </div>
                    <div class="field">
                      <label for="ep-desc">%s</label>
                      <textarea id="ep-desc" name="description" rows="2" required>%s</textarea>
                    </div>
                    <div class="admin-split">
                      <div class="field">
                        <label for="ep-repo">%s</label>
                        <input type="url" id="ep-repo" name="repositoryUrl" value="%s">
                      </div>
                      <div class="field">
                        <label for="ep-verified" style="display:flex;align-items:center;gap:0.5rem;margin-top:1.75rem;">
                          <input type="checkbox" id="ep-verified" name="verified" value="true"%s style="width:auto;">
                          %s
                        </label>
                      </div>
                    </div>
                    <div class="admin-split">
                      <div class="field">
                        <label for="ep-tags">Tags (comma-separated)</label>
                        <input type="text" id="ep-tags" name="tags" value="%s">
                      </div>
                      <div class="field">
                        <label for="ep-caps">Capabilities (comma-separated)</label>
                        <input type="text" id="ep-caps" name="capabilities" value="%s">
                      </div>
                    </div>
                    <div class="actions-row">
                      <button class="btn btn-primary" type="submit">%s</button>
                      <a class="btn btn-ghost" href="/admin?tab=plugins">%s</a>
                    </div>
                  </form>
                  <h3 style="margin-block-start:1.25rem;">%s</h3>
                  %s
                </section>
                """.formatted(
                t(lang, "Edit Plugin", "Editar Plugin"), esc(p.id()),
                esc(p.id()), esc(csrfToken),
                t(lang, "Owner", "Autor"), creatorOptions(creators, currentAuthorId),
                t(lang, "Type", "Tipo"),
                "tool".equals(p.type()) ? " selected" : "",
                "agent".equals(p.type()) ? " selected" : "",
                "system".equals(p.type()) ? " selected" : "",
                t(lang, "Description", "Descrição"), esc(p.description()),
                t(lang, "Repository URL", "URL do Repositório"), esc(p.repositoryUrl() == null ? "" : p.repositoryUrl()),
                p.verified() ? " checked" : "",
                t(lang, "Verified plugin", "Plugin verificado"),
                esc(tagsCsv), esc(capsCsv),
                t(lang, "Save Changes", "Salvar Alterações"),
                t(lang, "Cancel", "Cancelar"),
                t(lang, "Versions", "Versões"),
                versionsHtml.toString()
        );
    }

    private String renderRecipesTab(String csrfToken, List<RecipeSummary> recipes, List<AdminCreatorView> creators, RecipeDetail editing, Lang lang) {
        StringBuilder sb = new StringBuilder();
        sb.append(adminTabBanner("/img/admin-recipes.jpg", "Kiwi admin recipes mascot",
                t(lang, "Manage Recipes", "Gerenciar Receitas"),
                t(lang, "Create, edit, reassign, or clean up MK8 application recipes and versions.",
                        "Crie, edite, reatribua ou limpe receitas e versões de aplicações MK8.")));

        if (editing != null) {
            sb.append(renderRecipeEditCard(csrfToken, editing, creators, lang));
        }

        sb.append("""
                <section class="card" style="margin-block-end:1.5rem;">
                  <h2>%s</h2>
                  <form class="form-stack" action="/admin/recipes/create" method="POST">
                    <input type="hidden" name="csrf_token" value="%s">
                    <div class="field">
                      <label for="rec-author">%s</label>
                      <select id="rec-author" name="authorId" required>%s</select>
                    </div>
                    <div class="field">
                      <label for="rec-json">%s</label>
                      <textarea id="rec-json" name="recipeJson" rows="6" required placeholder='{"recipe":"my-app","version":"1.0.0","description":"...","platform":">=1.0.0","plugins":["tool.echo@1.0.0"]}'></textarea>
                    </div>
                    <div class="actions-row"><button class="btn btn-primary" type="submit">%s</button></div>
                  </form>
                </section>
                """.formatted(
                t(lang, "Create / Publish Recipe", "Criar / Publicar Receita"),
                esc(csrfToken),
                t(lang, "Owner (Creator)", "Autor (Criador)"),
                creatorOptions(creators, 0),
                t(lang, "Recipe JSON", "JSON da Receita"),
                t(lang, "Save Recipe", "Salvar Receita")
        ));

        sb.append("<section class=\"card\"><h2>").append(t(lang, "All Recipes", "Todas as Receitas")).append(" (").append(recipes.size()).append(")</h2>");
        if (recipes.isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No recipes registered.", "Nenhuma receita registrada.")).append("</p>");
        } else {
            sb.append("<div tabindex=\"0\" role=\"region\" aria-label=\"All recipes\" class=\"table-wrapper\"><table><thead><tr><th scope=\"col\">Name</th><th scope=\"col\">Version</th><th scope=\"col\">Plugins</th><th scope=\"col\">Author</th><th scope=\"col\">Downloads</th><th scope=\"col\">Actions</th></tr></thead><tbody>");
            for (RecipeSummary r : recipes) {
                sb.append("<tr>")
                        .append("<th scope=\"row\"><strong>").append(esc(r.name())).append("</strong><div class=\"hint\">").append(esc(truncate(r.description(), 60))).append("</div></th>")
                        .append("<td><code>").append(esc(r.latestVersion())).append("</code></td>")
                        .append("<td>").append(r.plugins().size()).append("</td>")
                        .append("<td>@").append(esc(r.author().username())).append("</td>")
                        .append("<td>").append(r.downloads()).append("</td>")
                        .append("<td class=\"actions-cell\">")
                        .append("<a class=\"btn btn-ghost btn-sm\" href=\"/admin?tab=recipes&editRecipe=").append(esc(r.name())).append("\">").append(t(lang, "Edit", "Editar")).append("</a>")
                        .append("<form action=\"/admin/recipes/").append(esc(r.name())).append("/delete\" method=\"POST\" style=\"display:inline;\">")
                        .append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(esc(csrfToken)).append("\">")
                        .append("<button class=\"btn btn-danger btn-sm\" type=\"submit\">").append(t(lang, "Delete", "Excluir")).append("</button></form>")
                        .append("</td></tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</section>");
        return sb.toString();
    }

    private String renderRecipeEditCard(String csrfToken, RecipeDetail r, List<AdminCreatorView> creators, Lang lang) {
        long currentAuthorId = creators.stream()
                .filter(c -> c.username().equals(r.author().username()))
                .mapToLong(AdminCreatorView::id).findFirst().orElse(0L);
        String prettyJson = "";
        try {
            if (r.version() != null && r.version().recipe() != null) {
                prettyJson = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(r.version().recipe());
            }
        } catch (Exception ignored) {
            prettyJson = String.valueOf(r.version().recipe());
        }
        StringBuilder versionsHtml = new StringBuilder("<div tabindex=\"0\" role=\"region\" aria-label=\"Recipe versions\" class=\"table-wrapper\" style=\"margin-block-start:1rem;\"><table><thead><tr><th>Version</th><th>Created</th><th>Actions</th></tr></thead><tbody>");
        for (RecipeVersionInfo v : r.versions()) {
            versionsHtml.append("<tr><td><code>").append(esc(v.version())).append("</code></td>")
                    .append("<td>").append(TS_FMT.format(v.createdAt())).append("</td>")
                    .append("<td><form action=\"/admin/recipes/").append(esc(r.name())).append("/versions/").append(esc(v.version())).append("/delete\" method=\"POST\" style=\"display:inline;\">")
                    .append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(esc(csrfToken)).append("\">")
                    .append("<button class=\"btn btn-danger btn-sm\" type=\"submit\">").append(t(lang, "Delete Version", "Excluir Versão")).append("</button></form></td></tr>");
        }
        versionsHtml.append("</tbody></table></div>");

        return """
                <section class="card" style="border-color: var(--brand); margin-block-end:1.5rem;">
                  <h2>%s: <code>%s</code></h2>
                  <form class="form-stack" action="/admin/recipes/%s/update" method="POST">
                    <input type="hidden" name="csrf_token" value="%s">
                    <div class="admin-split">
                      <div class="field">
                        <label for="er-author">%s</label>
                        <select id="er-author" name="authorId" required>%s</select>
                      </div>
                      <div class="field">
                        <label for="er-desc">%s</label>
                        <input type="text" id="er-desc" name="description" required value="%s">
                      </div>
                    </div>
                    <div class="field">
                      <label for="er-json">%s</label>
                      <textarea id="er-json" name="recipeJson" rows="8" required>%s</textarea>
                    </div>
                    <div class="actions-row">
                      <button class="btn btn-primary" type="submit">%s</button>
                      <a class="btn btn-ghost" href="/admin?tab=recipes">%s</a>
                    </div>
                  </form>
                  <h3 style="margin-block-start:1.25rem;">%s</h3>
                  %s
                </section>
                """.formatted(
                t(lang, "Edit Recipe", "Editar Receita"), esc(r.name()),
                esc(r.name()), esc(csrfToken),
                t(lang, "Owner", "Autor"), creatorOptions(creators, currentAuthorId),
                t(lang, "Description", "Descrição"), esc(r.description()),
                t(lang, "Latest Version JSON", "JSON da Versão Atual"), esc(prettyJson),
                t(lang, "Save Changes", "Salvar Alterações"),
                t(lang, "Cancel", "Cancelar"),
                t(lang, "Versions", "Versões"),
                versionsHtml.toString()
        );
    }

    private String renderTokensTab(String csrfToken, List<AdminTokenView> tokens, List<AdminCreatorView> creators, Lang lang) {
        StringBuilder sb = new StringBuilder();
        sb.append(adminTabBanner("/img/admin-tokens.jpg", "Kiwi admin token vault mascot",
                t(lang, "Manage Publishing Tokens", "Gerenciar Tokens de Publicação"),
                t(lang, "Issue, rename, revoke, restore, or delete personal API publishing tokens.",
                        "Emita, renomeie, revogue, restaure ou exclua tokens de publicação da API.")));

        sb.append("""
                <section class="card" style="margin-block-end:1.5rem;">
                  <h2>%s</h2>
                  <form class="form-stack" action="/admin/tokens/create" method="POST">
                    <input type="hidden" name="csrf_token" value="%s">
                    <div class="admin-split">
                      <div class="field">
                        <label for="tok-creator">%s</label>
                        <select id="tok-creator" name="creatorId" required>%s</select>
                      </div>
                      <div class="field">
                        <label for="tok-name">%s</label>
                        <input type="text" id="tok-name" name="name" required maxlength="60" placeholder="CI / Kiwi">
                      </div>
                    </div>
                    <div class="actions-row"><button class="btn btn-primary" type="submit">%s</button></div>
                  </form>
                </section>
                """.formatted(
                t(lang, "Issue Token for User", "Emitir Token para Usuário"),
                esc(csrfToken),
                t(lang, "User (Creator)", "Usuário (Criador)"), creatorOptions(creators, 0),
                t(lang, "Token Name", "Nome do Token"),
                t(lang, "Create Token", "Criar Token")
        ));

        sb.append("<section class=\"card\"><h2>").append(t(lang, "All API Tokens", "Todos os Tokens")).append(" (").append(tokens.size()).append(")</h2>");
        if (tokens.isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No API tokens issued.", "Nenhum token emitido.")).append("</p>");
        } else {
            sb.append("<div tabindex=\"0\" role=\"region\" aria-label=\"All API tokens\" class=\"table-wrapper\"><table><thead><tr><th scope=\"col\">ID</th><th scope=\"col\">User</th><th scope=\"col\">Prefix</th><th scope=\"col\">Name</th><th scope=\"col\">Status</th><th scope=\"col\">Last Used</th><th scope=\"col\">Actions</th></tr></thead><tbody>");
            for (AdminTokenView t : tokens) {
                boolean isRevoked = t.revokedAt() != null;
                sb.append("<tr>")
                        .append("<td>").append(t.id()).append("</td>")
                        .append("<th scope=\"row\">@").append(esc(t.creatorUsername())).append("</th>")
                        .append("<td><code>").append(esc(t.prefix())).append("…</code></td>")
                        .append("<td>")
                        .append("<form action=\"/admin/tokens/").append(t.id()).append("/update\" method=\"POST\" style=\"display:flex;gap:0.4rem;align-items:center;\">")
                        .append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(esc(csrfToken)).append("\">")
                        .append("<input type=\"hidden\" name=\"revoked\" value=\"").append(isRevoked).append("\">")
                        .append("<input type=\"text\" name=\"name\" value=\"").append(esc(t.name())).append("\" style=\"min-width:9rem;padding:0.25rem 0.5rem;\">")
                        .append("<button class=\"btn btn-ghost btn-sm\" type=\"submit\">").append(t(lang, "Rename", "Renomear")).append("</button></form></td>")
                        .append("<td>").append(isRevoked ? "<span class=\"badge badge-danger\">revoked</span>" : "<span class=\"badge badge-ok\">active</span>").append("</td>")
                        .append("<td>").append(t.lastUsedAt() != null ? TS_FMT.format(t.lastUsedAt()) : "—").append("</td>")
                        .append("<td class=\"actions-cell\">")
                        .append("<form action=\"/admin/tokens/").append(t.id()).append("/update\" method=\"POST\" style=\"display:inline;\">")
                        .append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(esc(csrfToken)).append("\">")
                        .append("<input type=\"hidden\" name=\"name\" value=\"").append(esc(t.name())).append("\">")
                        .append("<input type=\"hidden\" name=\"revoked\" value=\"").append(!isRevoked).append("\">")
                        .append("<button class=\"btn btn-ghost btn-sm\" type=\"submit\">").append(isRevoked ? t(lang, "Restore", "Restaurar") : t(lang, "Revoke", "Revogar")).append("</button></form>")
                        .append("<form action=\"/admin/tokens/").append(t.id()).append("/delete\" method=\"POST\" style=\"display:inline;\">")
                        .append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(esc(csrfToken)).append("\">")
                        .append("<button class=\"btn btn-danger btn-sm\" type=\"submit\">").append(t(lang, "Delete", "Excluir")).append("</button></form>")
                        .append("</td></tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</section>");
        return sb.toString();
    }

    private String renderUsersTab(String csrfToken, List<AdminCreatorView> creators, AdminCreatorView editing, Lang lang) {
        StringBuilder sb = new StringBuilder();
        sb.append(adminTabBanner("/img/admin-users.jpg", "Kiwi admin users mascot",
                t(lang, "Manage Users (Creators)", "Gerenciar Usuários (Criadores)"),
                t(lang, "Create, edit, inspect contributions, and manage creator accounts.",
                        "Crie, edite, consulte contribuições e gerencie contas de criadores.")));

        if (editing != null) {
            sb.append("""
                    <section class="card" style="border-color: var(--brand); margin-block-end:1.5rem;">
                      <h2>%s: @%s</h2>
                      <form class="form-stack" action="/admin/users/%d/update" method="POST">
                        <input type="hidden" name="csrf_token" value="%s">
                        <div class="admin-split">
                          <div class="field">
                            <label for="eu-user">Username</label>
                            <input type="text" id="eu-user" name="username" required value="%s">
                          </div>
                          <div class="field">
                            <label for="eu-name">Display Name</label>
                            <input type="text" id="eu-name" name="displayName" value="%s">
                          </div>
                        </div>
                        <div class="admin-split">
                          <div class="field">
                            <label for="eu-avatar">Avatar URL</label>
                            <input type="url" id="eu-avatar" name="avatarUrl" value="%s">
                          </div>
                          <div class="field">
                            <label for="eu-profile">Profile URL</label>
                            <input type="url" id="eu-profile" name="profileUrl" value="%s">
                          </div>
                        </div>
                        <div class="actions-row">
                          <button class="btn btn-primary" type="submit">%s</button>
                          <a class="btn btn-ghost" href="/admin?tab=users">%s</a>
                        </div>
                      </form>
                    </section>
                    """.formatted(
                    t(lang, "Edit User", "Editar Usuário"), esc(editing.username()),
                    editing.id(), esc(csrfToken),
                    esc(editing.username()),
                    esc(editing.displayName() == null ? "" : editing.displayName()),
                    esc(editing.avatarUrl() == null ? "" : editing.avatarUrl()),
                    esc(editing.profileUrl() == null ? "" : editing.profileUrl()),
                    t(lang, "Save Changes", "Salvar Alterações"),
                    t(lang, "Cancel", "Cancelar")
            ));
        }

        sb.append("""
                <section class="card" style="margin-block-end:1.5rem;">
                  <h2>%s</h2>
                  <form class="form-stack" action="/admin/users/create" method="POST">
                    <input type="hidden" name="csrf_token" value="%s">
                    <div class="admin-split">
                      <div class="field">
                        <label for="cu-gh">GitHub ID</label>
                        <input type="number" id="cu-gh" name="githubId" required min="1" placeholder="123456">
                      </div>
                      <div class="field">
                        <label for="cu-user">Username</label>
                        <input type="text" id="cu-user" name="username" required placeholder="octocat">
                      </div>
                    </div>
                    <div class="admin-split">
                      <div class="field">
                        <label for="cu-name">Display Name</label>
                        <input type="text" id="cu-name" name="displayName" placeholder="The Octocat">
                      </div>
                      <div class="field">
                        <label for="cu-profile">Profile URL</label>
                        <input type="url" id="cu-profile" name="profileUrl" placeholder="https://github.com/octocat">
                      </div>
                    </div>
                    <div class="actions-row"><button class="btn btn-primary" type="submit">%s</button></div>
                  </form>
                </section>
                """.formatted(
                t(lang, "Create User", "Criar Usuário"),
                esc(csrfToken),
                t(lang, "Create User", "Criar Usuário")
        ));

        sb.append("<section class=\"card\"><h2>").append(t(lang, "All Users", "Todos os Usuários")).append(" (").append(creators.size()).append(")</h2>");
        if (creators.isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No users registered.", "Nenhum usuário registrado.")).append("</p>");
        } else {
            sb.append("<div tabindex=\"0\" role=\"region\" aria-label=\"All users\" class=\"table-wrapper\"><table><thead><tr><th scope=\"col\">ID</th><th scope=\"col\">User</th><th scope=\"col\">GitHub ID</th><th scope=\"col\">Plugins</th><th scope=\"col\">Recipes</th><th scope=\"col\">Tokens</th><th scope=\"col\">Created</th><th scope=\"col\">Actions</th></tr></thead><tbody>");
            for (AdminCreatorView c : creators) {
                sb.append("<tr>")
                        .append("<td>").append(c.id()).append("</td>")
                        .append("<th scope=\"row\"><strong>@").append(esc(c.username())).append("</strong><div class=\"hint\">").append(esc(c.displayName() == null ? "" : c.displayName())).append("</div></th>")
                        .append("<td><code>").append(c.githubId()).append("</code></td>")
                        .append("<td>").append(c.pluginCount()).append("</td>")
                        .append("<td>").append(c.recipeCount()).append("</td>")
                        .append("<td>").append(c.activeTokenCount()).append("</td>")
                        .append("<td>").append(TS_FMT.format(c.createdAt())).append("</td>")
                        .append("<td class=\"actions-cell\">")
                        .append("<a class=\"btn btn-ghost btn-sm\" href=\"/admin?tab=users&editUser=").append(c.id()).append("\">").append(t(lang, "Edit", "Editar")).append("</a>")
                        .append("<form action=\"/admin/users/").append(c.id()).append("/delete\" method=\"POST\" style=\"display:inline;\">")
                        .append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(esc(csrfToken)).append("\">")
                        .append("<button class=\"btn btn-danger btn-sm\" type=\"submit\">").append(t(lang, "Delete", "Excluir")).append("</button></form>")
                        .append("</td></tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</section>");
        return sb.toString();
    }

    // ── Small Pure Helpers ───────────────────────────────────────────────────

    private static String adminTabBanner(String imgPath, String alt, String title, String subtitle) {
        return """
                <div class="page-banner">
                  <img class="page-mascot" src="%s" alt="%s" width="80" height="80" loading="lazy">
                  <div>
                    <h1 style="margin-block-end:0.2rem;">%s</h1>
                    <p class="lead" style="margin:0;">%s</p>
                  </div>
                </div>
                """.formatted(imgPath, esc(alt), title, subtitle);
    }

    private static String svgIcon(String kind) {
        return switch (kind) {
            case "activity" -> "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polyline points=\"22 12 18 12 15 21 9 3 6 12 2 12\"/></svg>";
            case "download" -> "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4\"/><polyline points=\"7 10 12 15 17 10\"/><line x1=\"12\" y1=\"15\" x2=\"12\" y2=\"3\"/></svg>";
            case "terminal" -> "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polyline points=\"4 17 10 11 4 5\"/><line x1=\"12\" y1=\"19\" x2=\"20\" y2=\"19\"/></svg>";
            case "box" -> "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M21 16V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16z\"/><polyline points=\"3.27 6.96 12 12.01 20.73 6.96\"/><line x1=\"12\" y1=\"22.08\" x2=\"12\" y2=\"12\"/></svg>";
            case "layers" -> "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><polygon points=\"12 2 2 7 12 12 22 7 12 2\"/><polyline points=\"2 17 12 22 22 17\"/><polyline points=\"2 12 12 17 22 12\"/></svg>";
            case "key" -> "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"7.5\" cy=\"15.5\" r=\"5.5\"/><path d=\"m21 2-9.6 9.6\"/><path d=\"m15.5 7.5 3 3L22 7l-3-3\"/></svg>";
            case "users" -> "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2\"/><circle cx=\"9\" cy=\"7\" r=\"4\"/><path d=\"M22 21v-2a4 4 0 0 0-3-3.87\"/><path d=\"M16 3.13a4 4 0 0 1 0 7.75\"/></svg>";
            case "globe" -> "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><circle cx=\"12\" cy=\"12\" r=\"10\"/><line x1=\"2\" y1=\"12\" x2=\"22\" y2=\"12\"/><path d=\"M12 2a15.3 15.3 0 0 1 4 10 15.3 15.3 0 0 1-4 10 15.3 15.3 0 0 1-4-10 15.3 15.3 0 0 1 4-10z\"/></svg>";
            case "cpu" -> "<svg viewBox=\"0 0 24 24\" width=\"16\" height=\"16\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><rect x=\"4\" y=\"4\" width=\"16\" height=\"16\" rx=\"2\"/><rect x=\"9\" y=\"9\" width=\"6\" height=\"6\"/><line x1=\"9\" y1=\"1\" x2=\"9\" y2=\"4\"/><line x1=\"15\" y1=\"1\" x2=\"15\" y2=\"4\"/><line x1=\"9\" y1=\"20\" x2=\"9\" y2=\"23\"/><line x1=\"15\" y1=\"20\" x2=\"15\" y2=\"23\"/><line x1=\"20\" y1=\"9\" x2=\"23\" y2=\"9\"/><line x1=\"20\" y1=\"14\" x2=\"23\" y2=\"14\"/><line x1=\"1\" y1=\"9\" x2=\"4\" y2=\"9\"/><line x1=\"1\" y1=\"14\" x2=\"4\" y2=\"14\"/></svg>";
            default -> "";
        };
    }

    private static String countryFlag(String code) {
        if (code == null || code.length() != 2) return "";
        String u = code.toUpperCase(Locale.ROOT);
        if (u.charAt(0) < 'A' || u.charAt(0) > 'Z' || u.charAt(1) < 'A' || u.charAt(1) > 'Z') return "";
        int first = 0x1F1E6 + (u.charAt(0) - 'A');
        int second = 0x1F1E6 + (u.charAt(1) - 'A');
        return new String(Character.toChars(first)) + new String(Character.toChars(second));
    }

    private static int pct(long part, long total) {
        return total <= 0 ? 0 : (int) Math.round(part * 100.0 / total);
    }

    private static String fmtNum(long v) {
        return String.format(Locale.US, "%,d", v);
    }

    private static long sumValues(Map<String, Long> map) {
        if (map == null) return 0L;
        return map.values().stream().mapToLong(Long::longValue).sum();
    }

    private static String creatorOptions(List<AdminCreatorView> creators, long selectedId) {
        StringBuilder sb = new StringBuilder();
        for (AdminCreatorView c : creators) {
            sb.append("<option value=\"").append(c.id()).append("\"")
                    .append(c.id() == selectedId ? " selected" : "")
                    .append(">@").append(esc(c.username())).append(" (ID ").append(c.id()).append(")</option>");
        }
        return sb.toString();
    }

    private static List<String> jsonArrayToList(com.fasterxml.jackson.databind.JsonNode arr) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        if (arr != null && arr.isArray()) {
            arr.forEach(n -> out.add(n.asText()));
        }
        return out;
    }

    private static String tabAttr(String active, String target) {
        return active.equals(target) ? " class=\"is-active\" aria-current=\"page\"" : "";
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private String shell(String title, Lang lang, String mainContent) {
        return """
                <!DOCTYPE html>
                <html lang="%s">
                <head>
                  <meta charset="UTF-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1.0">
                  <meta name="color-scheme" content="light dark">
                  <meta name="robots" content="noindex, nofollow">
                  <title>%s</title>
                  <link rel="icon" type="image/svg+xml" href="/favicon.svg">
                  <link rel="stylesheet" href="/css/app.css?v=%s">
                  <script nonce="__MK8_NONCE__">
                    (function(){try{var s=localStorage.getItem('color-scheme');if(s==='light'||s==='dark')document.querySelector('meta[name="color-scheme"]').content=s;}catch(_){}})();
                  </script>
                </head>
                <body>
                  <main class="admin-shell">
                    %s
                  </main>
                  <script src="/js/app.js?v=%s" defer></script>
                </body>
                </html>
                """.formatted(
                lang == Lang.PT ? "pt-BR" : "en",
                esc(title),
                HtmlRenderer.assetHash("/public/css/app.css"),
                mainContent,
                HtmlRenderer.assetHash("/public/js/app.js")
        );
    }

    private static String t(Lang lang, String en, String pt) {
        return lang == Lang.PT ? pt : en;
    }

    private static String esc(String s) {
        return s == null ? "" : s
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
