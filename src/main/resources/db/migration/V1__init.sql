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
    id              TEXT PRIMARY KEY,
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
CREATE INDEX idx_plugins_updated_at ON plugins(updated_at DESC);

CREATE TABLE plugin_versions (
    id              BIGSERIAL PRIMARY KEY,
    plugin_id       TEXT NOT NULL REFERENCES plugins(id) ON DELETE CASCADE,
    version         TEXT NOT NULL,
    sha256          TEXT NOT NULL,
    size_bytes      BIGINT NOT NULL,
    storage_key     TEXT NOT NULL,
    manifest_json   JSONB NOT NULL,
    files           TEXT[] NOT NULL DEFAULT '{}',
    changelog       TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (plugin_id, version)
);

CREATE INDEX idx_plugin_versions_plugin_id ON plugin_versions(plugin_id, created_at DESC);
