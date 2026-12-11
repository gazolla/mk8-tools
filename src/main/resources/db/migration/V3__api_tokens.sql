-- Publishing tokens: a creator publishes from a script or an MK8 application (e.g. Kiwi's
-- tool.registry.publish) with "Authorization: Bearer mk8_…". Only the SHA-256 of a token is kept.
CREATE TABLE api_tokens (
    id           BIGSERIAL PRIMARY KEY,
    creator_id   BIGINT NOT NULL REFERENCES creators(id) ON DELETE CASCADE,
    name         TEXT NOT NULL,
    prefix       TEXT NOT NULL,
    token_hash   TEXT NOT NULL UNIQUE,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_used_at TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ
);

CREATE INDEX idx_api_tokens_creator ON api_tokens(creator_id);
