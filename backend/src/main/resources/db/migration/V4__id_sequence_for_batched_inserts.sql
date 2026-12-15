-- IDENTITY ids make Hibernate send one INSERT per row (it needs each generated id back),
-- which costs a database round trip per repository. A sequence that hands out ids in
-- blocks of 50 lets Hibernate batch all inserts of a GitHub refresh into one statement.
ALTER TABLE repositories ALTER COLUMN id DROP IDENTITY IF EXISTS;
ALTER TABLE repositories ALTER COLUMN id DROP DEFAULT;

CREATE SEQUENCE IF NOT EXISTS repositories_seq INCREMENT BY 50;

-- Continue after the highest existing id. Hibernate uses the "pooled-lo" optimizer, so a
-- nextval() of N reserves ids N .. N+49.
SELECT setval('repositories_seq', COALESCE((SELECT MAX(id) FROM repositories), 0) + 1, false);
