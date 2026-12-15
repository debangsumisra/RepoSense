ALTER TABLE repositories ADD COLUMN IF NOT EXISTS forks          INTEGER;
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS html_url       VARCHAR(500);
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS pushed_at      TIMESTAMP WITH TIME ZONE;
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS last_synced_at TIMESTAMP WITH TIME ZONE;

-- Remove duplicates created by concurrent inserts before enforcing uniqueness.
DELETE FROM repositories a
USING repositories b
WHERE a.owner = b.owner
  AND a.repo_name = b.repo_name
  AND a.id > b.id;

CREATE UNIQUE INDEX IF NOT EXISTS uq_repositories_owner_repo_name
    ON repositories (owner, repo_name);

CREATE INDEX IF NOT EXISTS idx_repositories_score ON repositories (score DESC);
CREATE INDEX IF NOT EXISTS idx_repositories_stars ON repositories (stars DESC);
