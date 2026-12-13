package tools.mk8.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import tools.mk8.config.AppConfig;
import tools.mk8.model.Models.*;
import tools.mk8.storage.StorageService;
import tools.mk8.ui.HtmlRenderer.Lang;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * Server-rendered HTML views for the token-protected /admin console and dashboard.
 */
public class AdminHtmlRenderer {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private final ObjectMapper mapper;

    public AdminHtmlRenderer(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public String renderNotConfigured(Lang lang) {
        String body = """
                <div class="admin-auth-wrap">
                  <div class="card">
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
                  <div class="card">
                    <div class="hero-pill" style="margin-block-end:0.75rem;">
                      <span>%s</span>
                    </div>
                    <h1>%s</h1>
                    <p class="lead">%s</p>
                    %s
                    <form class="form-stack" action="/admin/login" method="POST">
                      <div class="field">
                        <label for="admin-token">%s</label>
                        <input type="password" id="admin-token" name="token" required autofocus autocomplete="current-password" placeholder="••••••••••••">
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
        main.append(renderHeaderBar(activeTab, csrfToken, lang));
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
            default -> main.append(renderOverviewTab(stats, dbHealthy, storage, config, lang));
        }

        return shell(t(lang, "Admin Console — mk8.tools", "Painel Admin — mk8.tools"), lang, main.toString());
    }

    private String renderHeaderBar(String activeTab, String csrfToken, Lang lang) {
        return """
                <header class="admin-bar">
                  <div class="container admin-bar-inner">
                    <div class="admin-brand">
                      <img src="/img/kiwi-hero.jpg" alt="" width="28" height="28" style="border-radius:6px;">
                      <strong>mk8.tools Admin</strong>
                    </div>
                    <nav class="admin-tabs" aria-label="%s">
                      <a href="/admin?tab=overview"%s>%s</a>
                      <a href="/admin?tab=plugins"%s>Plugins</a>
                      <a href="/admin?tab=recipes"%s>%s</a>
                      <a href="/admin?tab=tokens"%s>Tokens</a>
                      <a href="/admin?tab=users"%s>%s</a>
                    </nav>
                    <div class="admin-actions">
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
                tabAttr(activeTab, "plugins"),
                tabAttr(activeTab, "recipes"), t(lang, "Recipes", "Receitas"),
                tabAttr(activeTab, "tokens"),
                tabAttr(activeTab, "users"), t(lang, "Users", "Usuários"),
                t(lang, "Public Site", "Site Público"),
                esc(csrfToken),
                t(lang, "Sign out", "Sair")
        );
    }

    private String renderOverviewTab(AdminDashboardStats s, boolean dbHealthy, StorageService storage, AppConfig config, Lang lang) {
        StringBuilder sb = new StringBuilder();

        // 1. KPI Grid
        sb.append("<section aria-labelledby=\"kpi-heading\">");
        sb.append("<h1 id=\"kpi-heading\">").append(t(lang, "Registry &amp; Telemetry Dashboard", "Dashboard de Registro e Telemetria")).append("</h1>");
        sb.append("<div class=\"kpi-grid\">");
        sb.append(kpiCard(t(lang, "Users (Creators)", "Usuários (Criadores)"), String.valueOf(s.totalCreators()), t(lang, "GitHub accounts", "Contas GitHub")));
        sb.append(kpiCard("Plugins", String.valueOf(s.totalPlugins()), s.verifiedPlugins() + " " + t(lang, "verified", "verificados") + " · " + s.totalPluginVersions() + " " + t(lang, "versions", "versões")));
        sb.append(kpiCard(t(lang, "Plugin Downloads", "Downloads de Plugins"), String.valueOf(s.totalPluginDownloads()), t(lang, "Total bundle pulls", "Total de downloads")));
        sb.append(kpiCard(t(lang, "Recipes", "Receitas"), String.valueOf(s.totalRecipes()), s.totalRecipeVersions() + " " + t(lang, "versions", "versões") + " · " + s.totalRecipeDownloads() + " pulls"));
        sb.append(kpiCard(t(lang, "Installer Pulls", "Downloads do Instalador"), String.valueOf(s.totalInstallerDownloads()), "ps1 / sh / zip"));
        sb.append(kpiCard("API Tokens", String.valueOf(s.activeTokens()), s.revokedTokens() + " " + t(lang, "revoked", "revogados")));
        sb.append(kpiCard(t(lang, "Database", "Banco de Dados"), dbHealthy ? "UP" : "DOWN", config.hasDatabase() ? "PostgreSQL" : "In-Memory"));
        sb.append(kpiCard(t(lang, "Storage &amp; Auth", "Storage e Auth"), storage.type().toUpperCase(),
                (config.hasGithubOAuth() ? "OAuth ON" : "OAuth OFF") + " · " + (config.hasCloudflareAnalytics() ? "CF ON" : "CF OFF")));
        sb.append("</div></section>");

        // 2. 14-day Daily Activity Chart
        sb.append("<section class=\"card\" style=\"margin-block-start:1.5rem;\">");
        sb.append("<h2>").append(t(lang, "14-Day Download Activity (UTC)", "Atividade de Downloads — 14 Dias (UTC)")).append("</h2>");
        long maxDay = s.dailyActivity().stream()
                .mapToLong(d -> d.pluginDownloads() + d.installerDownloads())
                .max().orElse(1L);
        if (maxDay < 1) maxDay = 1;
        sb.append("<div class=\"chart-bars\">");
        for (DailyCount d : s.dailyActivity()) {
            long total = d.pluginDownloads() + d.installerDownloads();
            int pctPlugin = (int) Math.round(d.pluginDownloads() * 100.0 / maxDay);
            int pctInst = (int) Math.round(d.installerDownloads() * 100.0 / maxDay);
            sb.append("""
                    <div class="chart-col" title="%s: %d plugins, %d installers">
                      <div class="chart-stack">
                        <div class="chart-seg chart-seg-inst" style="height:%d%%"></div>
                        <div class="chart-seg chart-seg-plug" style="height:%d%%"></div>
                      </div>
                      <span class="chart-val">%d</span>
                      <span class="chart-lbl">%s</span>
                    </div>
                    """.formatted(esc(d.date()), d.pluginDownloads(), d.installerDownloads(), pctInst, pctPlugin, total, esc(d.date().substring(5))));
        }
        sb.append("</div>");
        sb.append("<p class=\"hint\" style=\"margin-block-start:0.5rem;\"><span class=\"legend-dot legend-plug\"></span> Plugins &nbsp; <span class=\"legend-dot legend-inst\"></span> Installers</p>");
        sb.append("</section>");

        // 3. Breakdowns (2x2 grid)
        sb.append("<div class=\"admin-split\" style=\"margin-block-start:1.5rem;\">");
        sb.append(barBreakdownCard(t(lang, "Plugins by Type", "Plugins por Tipo"), s.pluginsByType(), s.totalPlugins()));
        sb.append(barBreakdownCard(t(lang, "Installers by Kind", "Instaladores por Tipo"), s.installerByKind(), s.totalInstallerDownloads()));
        sb.append(barBreakdownCard(t(lang, "Downloads by Country", "Downloads por País"), s.downloadsByCountry(), sumValues(s.downloadsByCountry())));
        sb.append(barBreakdownCard(t(lang, "Downloads by Client", "Downloads por Cliente"), s.downloadsByClient(), sumValues(s.downloadsByClient())));
        sb.append("</div>");

        // 4. Top Plugins & Top Recipes
        sb.append("<div class=\"admin-split\" style=\"margin-block-start:1.5rem;\">");
        sb.append("<section class=\"card\"><h2>").append(t(lang, "Top 10 Plugins", "Top 10 Plugins")).append("</h2>");
        if (s.topPlugins().isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No plugins yet.", "Nenhum plugin ainda.")).append("</p>");
        } else {
            sb.append("<div class=\"table-wrapper\"><table><thead><tr><th>ID</th><th>Type</th><th>Author</th><th>Downloads</th></tr></thead><tbody>");
            for (PluginSummary p : s.topPlugins()) {
                sb.append("<tr><td><a href=\"/admin?tab=plugins&editPlugin=").append(esc(p.id())).append("\">").append(esc(p.id())).append("</a></td>")
                        .append("<td>").append(esc(p.type())).append("</td>")
                        .append("<td>@").append(esc(p.author().username())).append("</td>")
                        .append("<td><strong>").append(p.downloads()).append("</strong></td></tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</section>");

        sb.append("<section class=\"card\"><h2>").append(t(lang, "Top 10 Recipes", "Top 10 Receitas")).append("</h2>");
        if (s.topRecipes().isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No recipes yet.", "Nenhuma receita ainda.")).append("</p>");
        } else {
            sb.append("<div class=\"table-wrapper\"><table><thead><tr><th>Name</th><th>Version</th><th>Author</th><th>Downloads</th></tr></thead><tbody>");
            for (RecipeSummary r : s.topRecipes()) {
                sb.append("<tr><td><a href=\"/admin?tab=recipes&editRecipe=").append(esc(r.name())).append("\">").append(esc(r.name())).append("</a></td>")
                        .append("<td>").append(esc(r.latestVersion())).append("</td>")
                        .append("<td>@").append(esc(r.author().username())).append("</td>")
                        .append("<td><strong>").append(r.downloads()).append("</strong></td></tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</section></div>");

        // 5. Recent Events Feed
        sb.append("<section class=\"card\" style=\"margin-block-start:1.5rem;\">");
        sb.append("<h2>").append(t(lang, "Recent Activity Feed", "Feed de Atividade Recente")).append("</h2>");
        if (s.recentEvents().isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No events recorded yet.", "Nenhum evento registrado ainda.")).append("</p>");
        } else {
            sb.append("<div class=\"table-wrapper\"><table><thead><tr><th>Time (UTC)</th><th>Event</th><th>Target</th><th>Country</th><th>Client</th></tr></thead><tbody>");
            for (RecentEvent ev : s.recentEvents()) {
                sb.append("<tr><td><code>").append(TS_FMT.format(ev.createdAt())).append("</code></td>")
                        .append("<td><span class=\"badge\">").append(esc(ev.kind())).append("</span></td>")
                        .append("<td><code>").append(esc(ev.target())).append("</code></td>")
                        .append("<td>").append(esc(ev.country())).append("</td>")
                        .append("<td>").append(esc(ev.clientType())).append("</td></tr>");
            }
            sb.append("</tbody></table></div>");
        }
        sb.append("</section>");
        return sb.toString();
    }

    private String renderPluginsTab(String csrfToken, List<PluginSummary> plugins, List<AdminCreatorView> creators, PluginDetail editing, Lang lang) {
        StringBuilder sb = new StringBuilder();
        sb.append("<h1>").append(t(lang, "Manage Plugins", "Gerenciar Plugins")).append("</h1>");

        if (editing != null) {
            sb.append(renderPluginEditCard(csrfToken, editing, creators, lang));
        }

        // Create / Upload new plugin bundle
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

        // Plugins list
        sb.append("<section class=\"card\"><h2>").append(t(lang, "All Plugins", "Todos os Plugins")).append(" (").append(plugins.size()).append(")</h2>");
        if (plugins.isEmpty()) {
            sb.append("<p class=\"hint\">").append(t(lang, "No plugins registered.", "Nenhum plugin registrado.")).append("</p>");
        } else {
            sb.append("<div class=\"table-wrapper\"><table><thead><tr><th>ID</th><th>Type</th><th>Version</th><th>Author</th><th>Verified</th><th>Downloads</th><th>Actions</th></tr></thead><tbody>");
            for (PluginSummary p : plugins) {
                sb.append("<tr>")
                        .append("<td><strong>").append(esc(p.id())).append("</strong><div class=\"hint\">").append(esc(truncate(p.description(), 60))).append("</div></td>")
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

        StringBuilder versionsHtml = new StringBuilder("<div class=\"table-wrapper\" style=\"margin-block-start:1rem;\"><table><thead><tr><th>Version</th><th>Size</th><th>SHA-256</th><th>Actions</th></tr></thead><tbody>");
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
        sb.append("<h1>").append(t(lang, "Manage Recipes", "Gerenciar Receitas")).append("</h1>");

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
            sb.append("<div class=\"table-wrapper\"><table><thead><tr><th>Name</th><th>Version</th><th>Plugins</th><th>Author</th><th>Downloads</th><th>Actions</th></tr></thead><tbody>");
            for (RecipeSummary r : recipes) {
                sb.append("<tr>")
                        .append("<td><strong>").append(esc(r.name())).append("</strong><div class=\"hint\">").append(esc(truncate(r.description(), 60))).append("</div></td>")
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
        StringBuilder versionsHtml = new StringBuilder("<div class=\"table-wrapper\" style=\"margin-block-start:1rem;\"><table><thead><tr><th>Version</th><th>Created</th><th>Actions</th></tr></thead><tbody>");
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
        sb.append("<h1>").append(t(lang, "Manage Publishing Tokens", "Gerenciar Tokens de Publicação")).append("</h1>");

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
            sb.append("<div class=\"table-wrapper\"><table><thead><tr><th>ID</th><th>User</th><th>Prefix</th><th>Name</th><th>Status</th><th>Last Used</th><th>Actions</th></tr></thead><tbody>");
            for (AdminTokenView t : tokens) {
                boolean isRevoked = t.revokedAt() != null;
                sb.append("<tr>")
                        .append("<td>").append(t.id()).append("</td>")
                        .append("<td>@").append(esc(t.creatorUsername())).append("</td>")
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
        sb.append("<h1>").append(t(lang, "Manage Users (Creators)", "Gerenciar Usuários (Criadores)")).append("</h1>");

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
            sb.append("<div class=\"table-wrapper\"><table><thead><tr><th>ID</th><th>User</th><th>GitHub ID</th><th>Plugins</th><th>Recipes</th><th>Tokens</th><th>Created</th><th>Actions</th></tr></thead><tbody>");
            for (AdminCreatorView c : creators) {
                sb.append("<tr>")
                        .append("<td>").append(c.id()).append("</td>")
                        .append("<td><strong>@").append(esc(c.username())).append("</strong><div class=\"hint\">").append(esc(c.displayName() == null ? "" : c.displayName())).append("</div></td>")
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

    private String kpiCard(String label, String value, String sub) {
        return """
                <div class="kpi-card">
                  <span class="kpi-label">%s</span>
                  <strong class="kpi-value">%s</strong>
                  <span class="kpi-sub">%s</span>
                </div>
                """.formatted(label, esc(value), esc(sub));
    }

    private String barBreakdownCard(String title, Map<String, Long> data, long total) {
        StringBuilder sb = new StringBuilder("<section class=\"card\"><h2>").append(title).append("</h2>");
        if (data == null || data.isEmpty()) {
            sb.append("<p class=\"hint\">—</p>");
        } else {
            long denom = Math.max(total, 1L);
            sb.append("<div class=\"bar-list\">");
            for (Map.Entry<String, Long> e : data.entrySet()) {
                int pct = (int) Math.min(100, Math.round(e.getValue() * 100.0 / denom));
                sb.append("""
                        <div class="bar-row">
                          <div class="bar-meta"><span>%s</span><strong>%d</strong></div>
                          <div class="bar-track"><div class="bar-fill" style="width:%d%%"></div></div>
                        </div>
                        """.formatted(esc(e.getKey()), e.getValue(), pct));
            }
            sb.append("</div>");
        }
        sb.append("</section>");
        return sb.toString();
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
                  <link rel="stylesheet" href="/css/app.css">
                  <script nonce="__MK8_NONCE__">
                    (function(){try{var s=localStorage.getItem('color-scheme');if(s==='light'||s==='dark')document.querySelector('meta[name="color-scheme"]').content=s;}catch(_){}})();
                  </script>
                </head>
                <body>
                  <main class="container" style="padding-block: 1.5rem 3rem;">
                    %s
                  </main>
                  <script src="/js/app.js" defer></script>
                </body>
                </html>
                """.formatted(lang == Lang.PT ? "pt-BR" : "en", esc(title), mainContent);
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
