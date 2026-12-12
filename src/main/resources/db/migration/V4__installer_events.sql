CREATE TABLE installer_downloads (
    id          BIGSERIAL PRIMARY KEY,
    kind        TEXT NOT NULL CHECK (kind IN ('ps1', 'sh', 'zip')),
    country     TEXT,
    region      TEXT,
    client_type TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_installer_downloads_kind ON installer_downloads(kind);
CREATE INDEX idx_installer_downloads_country ON installer_downloads(country);
