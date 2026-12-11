CREATE TABLE plugin_downloads (
    id          BIGSERIAL PRIMARY KEY,
    plugin_id   TEXT NOT NULL REFERENCES plugins(id) ON DELETE CASCADE,
    version     TEXT NOT NULL,
    country     TEXT,
    region      TEXT,
    client_type TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_plugin_downloads_plugin_id ON plugin_downloads(plugin_id, created_at DESC);
CREATE INDEX idx_plugin_downloads_country ON plugin_downloads(country);
