-- Rows saved before V2 still carry the old score (stars * 0.7, +1000 for Java), which is on a
-- different scale from ScoreCalculator (max ~85), so they always outranked newer rows.
-- Recompute them with the same popularity formula. Their last push date was never stored,
-- so they get no freshness bonus until a search refreshes them from GitHub
-- (last_synced_at stays NULL, which the search treats as stale).
UPDATE repositories
SET score = round((10 * log(10, greatest(coalesce(stars, 0), 0) + 1)
                 + 5 * log(10, greatest(coalesce(forks, 0), 0) + 1))::numeric, 2)
WHERE last_synced_at IS NULL;
