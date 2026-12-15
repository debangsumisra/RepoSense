-- search_vector used to be created by hand outside the codebase. Recreate it as a
-- generated column so every environment gets it and it can never go out of sync.
-- Drop any hand-made triggers that maintained the old column first: they would
-- fail once search_vector becomes a generated column.
DO $$
DECLARE t record;
BEGIN
    FOR t IN
        SELECT tgname FROM pg_trigger
        WHERE tgrelid = 'repositories'::regclass AND NOT tgisinternal
    LOOP
        EXECUTE format('DROP TRIGGER IF EXISTS %I ON repositories', t.tgname);
    END LOOP;
END $$;

ALTER TABLE repositories DROP COLUMN IF EXISTS search_vector;

ALTER TABLE repositories ADD COLUMN search_vector tsvector
    GENERATED ALWAYS AS (
        setweight(to_tsvector('english', coalesce(repo_name, '')), 'A') ||
        setweight(to_tsvector('english', coalesce(description, '')), 'B') ||
        setweight(to_tsvector('english', coalesce(language, '')), 'C')
    ) STORED;

CREATE INDEX IF NOT EXISTS idx_repositories_search_vector
    ON repositories USING GIN (search_vector);
