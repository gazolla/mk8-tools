-- A recipe version may carry its manual (README.md, Markdown), published with it and never changed.
ALTER TABLE recipe_versions ADD COLUMN readme TEXT;
