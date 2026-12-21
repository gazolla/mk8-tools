-- Enterprise Portal members (GitHub username or corporate email linked to an EnterpriseOrg).
CREATE TABLE IF NOT EXISTS enterprise_members (
    id              BIGSERIAL PRIMARY KEY,
    org_id          BIGINT NOT NULL REFERENCES enterprise_orgs(id) ON DELETE CASCADE,
    github_username TEXT,
    email           TEXT,
    role            TEXT NOT NULL DEFAULT 'member',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_enterprise_members_org ON enterprise_members(org_id);
CREATE INDEX IF NOT EXISTS idx_enterprise_members_github ON enterprise_members(LOWER(github_username));
CREATE INDEX IF NOT EXISTS idx_enterprise_members_email ON enterprise_members(LOWER(email));
