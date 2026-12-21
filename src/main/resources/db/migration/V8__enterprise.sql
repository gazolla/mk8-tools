-- Enterprise Private Registry: visibility on plugins/recipes, organizations, and mk8e_ tokens.
ALTER TABLE plugins ADD COLUMN IF NOT EXISTS visibility TEXT NOT NULL DEFAULT 'PUBLIC';
ALTER TABLE plugins ADD COLUMN IF NOT EXISTS org_id BIGINT;

ALTER TABLE recipes ADD COLUMN IF NOT EXISTS visibility TEXT NOT NULL DEFAULT 'PUBLIC';
ALTER TABLE recipes ADD COLUMN IF NOT EXISTS org_id BIGINT;

CREATE TABLE IF NOT EXISTS enterprise_orgs (
    id         BIGSERIAL PRIMARY KEY,
    slug       TEXT NOT NULL UNIQUE,
    name       TEXT NOT NULL,
    tier       TEXT NOT NULL DEFAULT 'pilot',
    status     TEXT NOT NULL DEFAULT 'active',
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS enterprise_tokens (
    id           BIGSERIAL PRIMARY KEY,
    org_id       BIGINT NOT NULL REFERENCES enterprise_orgs(id) ON DELETE CASCADE,
    name         TEXT NOT NULL,
    prefix       TEXT NOT NULL,
    token_hash   TEXT NOT NULL UNIQUE,
    expires_at   TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_used_at TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_enterprise_tokens_org ON enterprise_tokens(org_id);
CREATE INDEX IF NOT EXISTS idx_plugins_visibility ON plugins(visibility);
CREATE INDEX IF NOT EXISTS idx_recipes_visibility ON recipes(visibility);
