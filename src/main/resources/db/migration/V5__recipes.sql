-- Recipes: what an MK8 application is made of (which plugins, at which versions), as JSON.
-- Not a plugin package: no zip, no storage; the recipe itself is kept whole.
CREATE TABLE recipes (
    name            TEXT PRIMARY KEY,
    author_id       BIGINT NOT NULL REFERENCES creators(id),
    description     TEXT NOT NULL,
    latest_version  TEXT NOT NULL,
    plugins         TEXT[] NOT NULL DEFAULT '{}',
    downloads       BIGINT NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_recipes_updated_at ON recipes(updated_at DESC);

CREATE TABLE recipe_versions (
    id              BIGSERIAL PRIMARY KEY,
    recipe_name     TEXT NOT NULL REFERENCES recipes(name) ON DELETE CASCADE,
    version         TEXT NOT NULL,
    recipe_json     JSONB NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (recipe_name, version)
);

CREATE INDEX idx_recipe_versions_name ON recipe_versions(recipe_name, created_at DESC);
