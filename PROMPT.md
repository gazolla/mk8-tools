# MK8.TOOLS — Especificação & Prompt Completo do Projeto

> Use este documento como **prompt / skill inicial** ao abrir a pasta `C:\Java\mk8-tools` em uma nova conversa para implementar o projeto do zero.

---

## 1. O que é o `mk8-tools` e por que faremos ele

O **`mk8.tools`** é o portal oficial e **Plugin Registry (Marketplace)** do ecossistema **MK8** (microkernel Java/JBang orientado a eventos) e da sua distro principal, o **Kiwi**.

- **Fonte oficial de informações do MK8:** `https://github.com/gazolla/MK8` (usar o repositório oficial no GitHub — `README.md`, `docs/`, `projects/Kiwi/`, `kernel/`, `agent/` — como referência para textos da vitrine, arquitetura, exemplos e contratos de plugins do site).

Ele resolve duas necessidades em um único serviço:
1. **Vitrine e Documentação do MK8:** explicar o que é o MK8, sua arquitetura de barramento UDS + interceptors + contratos JSON, como rodar o Kiwi e como criar plugins (`tool`, `agent`, `system`).
2. **Repositório Central de Plugins (`mk8.tools`):** permitir que qualquer desenvolvedor publique plugins identificando o criador, e que instâncias MK8/Kiwi descubram, inspecionem e baixem plugins diretamente do site pela API pública (como uma loja de apps para o Kiwi).

---

## 2. Onde ficará (Infraestrutura, Repositório e Stack)

- **Pasta local:** `C:\Java\mk8-tools`
- **Repositório GitHub:** separado do `gazolla/MK8` (ex.: `gazolla/mk8-tools`), para ter ciclo de deploy e stack independentes.
- **Hospedagem:** **Railway** (domínio customizado `https://mk8.tools` com TLS automático).
- **Stack escolhida:**
  - **Backend + Web:** **Java 21 + Javalin 6** (leve, rápido, sem peso de framework pesado; HTML/templates server-side + API JSON no mesmo processo).
  - **Build e Deploy:** **Maven (`pom.xml` + Maven Wrapper `mvnw`)** e **`Dockerfile`** multi-stage (`maven:3.9-eclipse-temurin-21` → `eclipse-temurin:21-jre`) para build reproduzível no Railway e localmente.
  - **Banco de Dados:** **PostgreSQL** (gerenciado no Railway) para criadores, plugins, versões, tags e métricas.
  - **Armazenamento de Pacotes (`.zip`):** **Railway Bucket (S3-compatível)** em produção, com fallback transparente para diretório local (`./storage/`) em desenvolvimento/testes.
  - **Autenticação de Criadores:** **GitHub OAuth** (vincula cada plugin a um `@username` real do GitHub, evitando spam e garantindo autoria).

---

## 3. Como funcionará (Fluxos Principais)

### A. Fluxo Web (Humano / Criador)
1. **Home / Vitrine (`/`):** apresentação do MK8 e do Kiwi, comandos de início rápido e destaques do catálogo.
2. **Documentação (`/docs`):** guia rápido do contrato MK8 (`plugin.json`, `PluginBase`, `//SOURCES`, tipos `tool`/`agent`/`system`).
3. **Catálogo (`/plugins`):** busca por texto, filtro por `type` (`tool`, `agent`, `system`) e por `tags`, ordenação por recentes/populares.
4. **Página do Plugin (`/plugins/{id}`):** README/descrição, autor (`@github_login` + avatar), versão atual, capabilities (`inputSchema`/`outputSchema`), variáveis (`envMeta`) e segredos (`secrets`) declarados, `sha256`, link de download e comando de instalação no Kiwi.
5. **Login com GitHub (`/auth/github` → `/auth/github/callback`):** cria/atualiza o registro do criador com sessão assinada (cookie `HttpOnly`, `SameSite=Lax`).
6. **Publicação (`/publish`):** criador autenticado envia um `.zip` do plugin (ou nova versão). O servidor valida estrutura, `plugin.json`, `sha256`, calcula tamanho, salva o `.zip` no Bucket/storage e publica no PostgreSQL. Apenas o dono original do `plugin.id` pode publicar novas versões daquele `id`.

### B. Fluxo Programático (Kiwi / Instância MK8)
1. O Kiwi consulta `GET https://mk8.tools/api/plugins?q=...&type=...` para descobrir plugins disponíveis.
2. Lê os detalhes/metadados via `GET https://mk8.tools/api/plugins/{id}` (incluindo `sha256` e `downloadUrl`).
3. Baixa o pacote via `GET https://mk8.tools/api/plugins/{id}/download` (ou versão específica), confere o `sha256` localmente e entrega ao pipeline seguro do Kiwi (`PluginInstallerTool`: `staging` → `prebuild` → `smokeGate` em kernel isolado → aprovação explícita do dono antes de ativar).
4. **Segurança:** o `mk8.tools` valida o manifesto e exibe o código-fonte legível; a execução/compilação continua 100% sob o gate local de quem instala.

---

## 4. Contrato Mínimo do Registry

### 4.1 Formato do Pacote `.zip`
Um pacote válido de plugin MK8 contém os arquivos na **raiz** do `.zip` (ou dentro de uma única pasta `<plugin-id>/` na raiz, que o validador normaliza), sem path traversal (`..`), sem arquivos ocultos/binários/compilados (`.class`, `.jar`, `.db`, `.env`, `.key`, `.sqlite`):

- **Obrigatório para todos:**
  - `plugin.json` — manifesto válido no contrato MK8:
    - `id`: slug `[a-z0-9][a-z0-9-]{1,62}` (deve bater com o `id` publicado)
    - `type`: `"tool"` | `"agent"` | `"system"`
    - `version`: SemVer (ex. `"1.0.0"`)
    - `description`: texto não vazio
    - `launch.command`: array não vazio (ex. `["jbang", "MyTool.java"]` ou `["jbang", "../../../../agent/Agent.java", "."]`)
    - `capabilities`: array de capabilities (`name`, `description`, `inputSchema`, `outputSchema`, `tags`, `triggerEvent` para `tool`/`system`, proibido `triggerEvent` em `agent`)
- **Para `type: "tool"` ou `"system"`:**
  - Arquivo Java principal referenciado em `launch.command` (ex. `MyTool.java`)
  - Opcional: `regression.json`, `README.md`
- **Para `type: "agent"`:**
  - `persona.md` (obrigatório)
  - Opcional: outros `.md` / `refs/` / `templates/` referenciados pelos prompts, `README.md`
- **Regras de segurança no upload:**
  - Tamanho máximo do `.zip`: ex. **5 MB** (e limite de arquivos/descompressão anti Zip-Bomb).
  - Proibido conter segredos literais ou `.env` / `.key`.
  - Se `capabilities[].idempotent == true` e `secrets` não for vazio, exigir `cacheScope` (`"session"` ou `"global"`), espelhando a regra do `PluginInstallerTool`.

### 4.2 API JSON Pública (consumida pelo Kiwi e UI)

#### `GET /api/health`
Retorna `{ "ok": true, "db": "up", "storage": "s3|local" }`.

#### `GET /api/plugins`
Query params opcionais: `q` (busca em `id`, `description`, `capabilities`), `type` (`tool|agent|system`), `tag`, `author`, `page` (default `1`), `limit` (default `20`, max `100`).

Resposta `200 OK`:
```json
{
  "items": [
    {
      "id": "weather-tool",
      "type": "tool",
      "latestVersion": "1.2.0",
      "description": "Previsão do tempo via Open-Meteo.",
      "author": {
        "username": "gazolla",
        "avatarUrl": "https://avatars.githubusercontent.com/u/12345"
      },
      "tags": ["weather", "tool"],
      "capabilities": ["tool.weather.get"],
      "verified": true,
      "downloads": 142,
      "updatedAt": "2026-12-10T19:00:00Z"
    }
  ],
  "total": 1,
  "page": 1,
  "limit": 20
}
```

#### `GET /api/plugins/{id}`
Retorna detalhes completos da última versão + lista de versões:
```json
{
  "id": "weather-tool",
  "type": "tool",
  "latestVersion": "1.2.0",
  "description": "Previsão do tempo via Open-Meteo.",
  "repositoryUrl": "https://github.com/gazolla/mk8-weather-tool",
  "verified": true,
  "downloads": 142,
  "author": {
    "username": "gazolla",
    "avatarUrl": "https://avatars.githubusercontent.com/u/12345",
    "profileUrl": "https://github.com/gazolla"
  },
  "version": {
    "version": "1.2.0",
    "sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
    "sizeBytes": 4820,
    "downloadUrl": "https://mk8.tools/api/plugins/weather-tool/versions/1.2.0/download",
    "manifest": { "...": "conteúdo completo do plugin.json" },
    "files": ["plugin.json", "WeatherTool.java", "regression.json"],
    "createdAt": "2026-12-10T19:00:00Z"
  },
  "versions": [
    { "version": "1.2.0", "sha256": "...", "sizeBytes": 4820, "createdAt": "2026-12-10T19:00:00Z" }
  ]
}
```

#### `GET /api/plugins/{id}/download` e `GET /api/plugins/{id}/versions/{version}/download`
- Faz stream do `.zip` com `Content-Type: application/zip`, `Content-Disposition: attachment; filename="<id>-<version>.zip"` e header `X-Checksum-Sha256: <sha256>`.
- Incrementa o contador `downloads` (de forma assíncrona/segura).

#### `POST /api/plugins` (Autenticado — sessão GitHub OAuth)
- `multipart/form-data` com campo `bundle` (`.zip`) e opcionais `repositoryUrl`, `changelog`.
- Valida o `.zip` e `plugin.json`; verifica propriedade do `id` (novo `id` → registra `author_id`; `id` existente → exige `author_id == currentUser.id`; versão já existente → `409 Conflict`).
- Salva no Bucket/Storage e registra no PostgreSQL dentro de transação.
- Retorna `201 Created` com `{ "id": "...", "version": "...", "sha256": "...", "url": "/plugins/..." }`.

---

## 5. Modelo de Dados (PostgreSQL)

```sql
CREATE TABLE creators (
    id              BIGSERIAL PRIMARY KEY,
    github_id       BIGINT NOT NULL UNIQUE,
    username        TEXT NOT NULL UNIQUE,
    display_name    TEXT,
    avatar_url      TEXT,
    profile_url     TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE plugins (
    id              TEXT PRIMARY KEY,              -- ex: "weather-tool"
    author_id       BIGINT NOT NULL REFERENCES creators(id),
    type            TEXT NOT NULL CHECK (type IN ('tool', 'agent', 'system')),
    description     TEXT NOT NULL,
    latest_version  TEXT NOT NULL,
    repository_url  TEXT,
    verified        BOOLEAN NOT NULL DEFAULT FALSE,
    downloads       BIGINT NOT NULL DEFAULT 0,
    tags            TEXT[] NOT NULL DEFAULT '{}',
    capabilities    TEXT[] NOT NULL DEFAULT '{}',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_plugins_type ON plugins(type);
CREATE INDEX idx_plugins_tags ON plugins USING GIN(tags);
CREATE INDEX idx_plugins_caps ON plugins USING GIN(capabilities);

CREATE TABLE plugin_versions (
    id              BIGSERIAL PRIMARY KEY,
    plugin_id       TEXT NOT NULL REFERENCES plugins(id) ON DELETE CASCADE,
    version         TEXT NOT NULL,
    sha256          TEXT NOT NULL,
    size_bytes      BIGINT NOT NULL,
    storage_key     TEXT NOT NULL,                 -- ex: "plugins/weather-tool/1.2.0/weather-tool-1.2.0.zip"
    manifest_json   JSONB NOT NULL,
    files           TEXT[] NOT NULL DEFAULT '{}',
    changelog       TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (plugin_id, version)
);
```

---

## 6. Variáveis de Ambiente (Railway & Local)

| Variável | Obrigatória | Descrição |
|---|---|---|
| `PORT` | Não (default `8080`) | Porta HTTP injetada pelo Railway |
| `BASE_URL` | Sim em prod | `https://mk8.tools` (local: `http://localhost:8080`) |
| `DATABASE_URL` | Sim (em prod) | URL JDBC ou `postgres://user:pass@host:port/db` do Railway Postgres |
| `SESSION_SECRET` | Sim | Segredo HMAC-SHA256 (>= 32 chars) para assinar cookies de sessão |
| `GITHUB_CLIENT_ID` | Para login | Client ID do GitHub OAuth App |
| `GITHUB_CLIENT_SECRET` | Para login | Client Secret do GitHub OAuth App |
| `S3_ENDPOINT` / `BUCKET_*` | Em prod | Credenciais do Railway Bucket (quando ausentes, usa `./storage` local) |

---

## 7. Diretrizes de Implementação e Qualidade

1. **KISS e código limpo:** Javalin 6 com rotas organizadas por domínio (`WebRoutes`, `ApiRoutes`, `AuthRoutes`), SQL explícito via `HikariCP` + `Flyway` (ou migrations SQL versionadas), Jackson para JSON, AWS SDK v2 (`s3`) só para o Bucket.
2. **Frontend moderno e responsivo:** usar `modern-web-guidance` ao construir as telas HTML/CSS/JS (dark/light mode limpo, tabelas responsivas, formulários acessíveis, zero dependência pesada de build JS se mantivermos HTML+CSS+JS vanilla moderno).
3. **Segurança:**
   - Proteção contra Zip Slip e Zip Bomb na leitura do `.zip`.
   - CSRF token ou `SameSite=Lax` + validação de `Origin` nas rotas mutáveis.
   - Escape HTML estrito ao renderizar qualquer dado vindo de `plugin.json`, README ou perfil do usuário (anti-XSS).
   - `jdbc:` parsing compatível com `DATABASE_URL` no formato `postgres://` do Railway.
4. **Testes:** testes unitários e de integração (JUnit 5) cobrindo validação de `.zip`/`plugin.json`, cálculo de `sha256`, regras de autoria/conflito de versão e endpoints da API.
5. **Pronto para Railway:** incluir `Dockerfile`, `.dockerignore`, `railway.toml` (se útil) e `README.md` com passos de configuração local e no Railway (`railway up`, variáveis, Postgres, Bucket e domínio `mk8.tools`).

---

## 8. Como usar este arquivo como prompt na nova conversa

Ao abrir `C:\Java\mk8-tools`, peça:
> *"Leia `PROMPT.md` e implemente o MVP completo do `mk8-tools` seguindo a arquitetura, o contrato da API, o modelo de dados e os critérios de segurança definidos nele, com testes passando e pronto para deploy no Railway."*
