-- README chunks and their embeddings, for the RAG assistant (semantic search over READMEs).
-- pgvector is available on Neon and in the pgvector/pgvector Docker images. It is always
-- installed in "public" (on the default search_path), so its type and operators resolve
-- no matter which schema runs this migration or which schema created the extension first.
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;
SET LOCAL search_path TO "${flyway:defaultSchema}", public;

-- When the README was last embedded. NULL means "not indexed yet"; a push after this
-- time means the README may have changed and is indexed again.
ALTER TABLE repositories ADD COLUMN IF NOT EXISTS readme_indexed_at TIMESTAMP WITH TIME ZONE;

CREATE TABLE IF NOT EXISTS readme_chunks (
    id            BIGSERIAL PRIMARY KEY,
    repository_id BIGINT       NOT NULL REFERENCES repositories (id) ON DELETE CASCADE,
    chunk_index   INTEGER      NOT NULL,
    content       TEXT         NOT NULL,
    -- 1024 = output dimension of Voyage voyage-4 (reposense.assistant.embedding.dimensions).
    embedding     vector(1024) NOT NULL,
    CONSTRAINT uq_readme_chunks_repository_chunk UNIQUE (repository_id, chunk_index)
);

-- Approximate nearest-neighbour search by cosine distance (the <=> operator).
CREATE INDEX IF NOT EXISTS idx_readme_chunks_embedding
    ON readme_chunks USING hnsw (embedding vector_cosine_ops);

CREATE INDEX IF NOT EXISTS idx_repositories_readme_pending
    ON repositories (score DESC) WHERE readme_indexed_at IS NULL;
