# mk8-tools

Portal oficial e Plugin Registry (Marketplace) do ecossistema **MK8** e **Kiwi**.

## Stack

- **Java 21 + Javalin 6** (API JSON + HTML server-side no mesmo processo)
- **PostgreSQL** (HikariCP + Flyway)
- **Storage**: Railway Bucket S3-compatível em produção (`S3_*` / `BUCKET_*`), com fallback automático para `./storage/` em desenvolvimento
- **Auth**: GitHub OAuth com cookies assinados (`HttpOnly`, `SameSite=Lax`)

## Desenvolvimento Local

```bash
mvn test
mvn package
java -jar target/mk8-tools.jar
```

Sem `DATABASE_URL`, o servidor sobe em modo dev com repositório em memória e armazenamento local em `./storage/`.

## Deploy no Railway

1. Crie o projeto e faça o primeiro deploy:
   ```bash
   railway up
   ```
2. Adicione os serviços no mesmo projeto Railway:
   - **PostgreSQL** (injeta `DATABASE_URL`)
   - **Bucket** (injeta `BUCKET_ENDPOINT`, `BUCKET_NAME`, `BUCKET_ACCESS_KEY_ID`, `BUCKET_SECRET_ACCESS_KEY`, `BUCKET_REGION`)
3. Configure as variáveis de ambiente no serviço web:
   - `BASE_URL=https://mk8.tools`
   - `SESSION_SECRET=<segredo-aleatorio-32+-chars>`
   - `GITHUB_CLIENT_ID=<client-id>`
   - `GITHUB_CLIENT_SECRET=<client-secret>`
4. No GitHub OAuth App, defina a Callback URL para `https://mk8.tools/auth/github/callback`.
5. Associe o domínio customizado `mk8.tools` nas configurações do serviço no Railway.
