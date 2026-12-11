# mk8-tools

Portal oficial e Plugin Registry (Marketplace) do ecossistema **MK8** e **Kiwi**.

## Stack

- **Java 21 + Javalin 6** (API JSON + HTML server-side no mesmo processo)
- **PostgreSQL** (HikariCP + Flyway)
- **Storage**: Railway Bucket S3-compatível em produção (`S3_*` / `BUCKET_*`), com fallback automático para `./storage/` em desenvolvimento
- **Auth**: GitHub OAuth com cookies assinados (`HttpOnly`, `SameSite=Lax`)

