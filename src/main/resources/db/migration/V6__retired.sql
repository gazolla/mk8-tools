-- What was published and then deleted. A published id@version is a promise: whoever installs it
-- gets those exact bytes. Deleting it must not free the number (or the name) for other bytes, so
-- every delete - by any route, cascades included - leaves a row here, and publishing checks it.
CREATE TABLE retired (
    kind        TEXT NOT NULL CHECK (kind IN ('plugin', 'recipe')),
    name        TEXT NOT NULL,
    version     TEXT NOT NULL DEFAULT '',          -- '' = the whole name
    author_id   BIGINT,                            -- who held the name (whole-name rows)
    retired_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (kind, name, version)
);

CREATE FUNCTION retire_plugin_version() RETURNS trigger AS $$
BEGIN
    INSERT INTO retired (kind, name, version) VALUES ('plugin', OLD.plugin_id, OLD.version) ON CONFLICT DO NOTHING;
    RETURN OLD;
END $$ LANGUAGE plpgsql;

CREATE FUNCTION retire_plugin() RETURNS trigger AS $$
BEGIN
    INSERT INTO retired (kind, name, author_id) VALUES ('plugin', OLD.id, OLD.author_id) ON CONFLICT DO NOTHING;
    RETURN OLD;
END $$ LANGUAGE plpgsql;

CREATE FUNCTION retire_recipe_version() RETURNS trigger AS $$
BEGIN
    INSERT INTO retired (kind, name, version) VALUES ('recipe', OLD.recipe_name, OLD.version) ON CONFLICT DO NOTHING;
    RETURN OLD;
END $$ LANGUAGE plpgsql;

CREATE FUNCTION retire_recipe() RETURNS trigger AS $$
BEGIN
    INSERT INTO retired (kind, name, author_id) VALUES ('recipe', OLD.name, OLD.author_id) ON CONFLICT DO NOTHING;
    RETURN OLD;
END $$ LANGUAGE plpgsql;

CREATE TRIGGER plugin_versions_retire BEFORE DELETE ON plugin_versions FOR EACH ROW EXECUTE FUNCTION retire_plugin_version();
CREATE TRIGGER plugins_retire BEFORE DELETE ON plugins FOR EACH ROW EXECUTE FUNCTION retire_plugin();
CREATE TRIGGER recipe_versions_retire BEFORE DELETE ON recipe_versions FOR EACH ROW EXECUTE FUNCTION retire_recipe_version();
CREATE TRIGGER recipes_retire BEFORE DELETE ON recipes FOR EACH ROW EXECUTE FUNCTION retire_recipe();
