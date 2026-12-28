# mk8-tools

Portal oficial e Plugin Registry (Marketplace) do ecossistema **MK8** e **Kiwi**.

## Stack

- **Java 26 + Javalin 6** (API JSON + HTML server-side no mesmo processo)
- **PostgreSQL** (HikariCP + Flyway)
- **Storage**: Railway Bucket S3-compatível em produção (`S3_*` / `BUCKET_*`), com fallback automático para `./storage/` em desenvolvimento
- **Auth**: GitHub OAuth com cookies assinados (`HttpOnly`, `SameSite=Lax`)

## Quem vê o quê

Todo plugin e receita tem uma visibilidade: `PUBLIC` (todos), `ENTERPRISE` (qualquer cliente ativo) ou `PRIVATE_ORG` (só a organização dona; sem organização, ninguém). A regra está em um só lugar, `db/Viewer.java`, e vale para listas, busca, totais, detalhes, estatísticas e downloads. Para quem não pode ver, o item não existe (`404`).

- **Páginas do site:** mostram só o que é público; os clientes veem os seus itens em `/enterprise/portal`.
- **API:** o token `mk8e_` diz de qual organização é quem pede; sem ele, só o que é público.
- **Publicação:** `POST /api/plugins` e `POST /api/recipes` aceitam `visibility=PUBLIC|PRIVATE_ORG`, como parâmetro da URL ou campo do formulário. Com `PRIVATE_ORG`, o item já nasce oculto: vai para a organização do autor ou, se ele não estiver em nenhuma, fica retido até o administrador liberar. Uma versão nova mantém a visibilidade que o item já tem.
- **Só o administrador** oferece um item a todos os clientes (`ENTERPRISE`) ou muda a visibilidade de um já publicado: `PUT /api/admin/enterprise/{plugins|recipes}/{nome}/visibility`.

## Publicação e limites

- **Uma versão, um arquivo:** o pacote é guardado com o SHA-256 no nome. De dois envios simultâneos da mesma versão, só um é publicado; o outro recebe `409`.
- **Limite de pedidos:** é contado por visitante (`service/ClientAddress.java`). Pela Cloudflare, vale o `CF-Connecting-IP`; em acesso direto, o endereço que a Railway informa no `X-Forwarded-For`. No IPv6, conta-se a rede `/64`. As faixas da Cloudflare estão em `src/main/resources/cloudflare-ips.txt`.
- **Fora da Railway**, o servidor precisa ficar atrás de um proxy que substitua o `X-Forwarded-For`; sem isso, o visitante escolhe o endereço contado.

## Testes

`mvn test`. As regras de visibilidade rodam também num PostgreSQL de verdade quando `MK8_TEST_DATABASE_URL` aponta para um (URL `jdbc:` com usuário e senha nos parâmetros); cada teste usa um schema próprio e o apaga no fim. O CI faz isso a cada push e pull request, num banco descartável; o deploy só acontece na `main`, depois dos testes.
