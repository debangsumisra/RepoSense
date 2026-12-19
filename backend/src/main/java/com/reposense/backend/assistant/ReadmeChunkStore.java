package com.reposense.backend.assistant;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * README chunks and their embeddings in Postgres (pgvector, see V6 migration). Plain JDBC
 * because Hibernate has no built-in mapping for the vector type.
 */
@Repository
public class ReadmeChunkStore {

    private final JdbcTemplate jdbc;

    public ReadmeChunkStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A repository whose README has not been embedded yet, or has been pushed to since. */
    public record PendingRepository(long id, String owner, String name) {

        public String fullName() {
            return owner + "/" + name;
        }
    }

    /** A chunk close to the query; similarity is cosine similarity, 1 = same direction. */
    public record ChunkMatch(long repositoryId, String owner, String name, String htmlUrl,
                             Integer stars, int chunkIndex, String content, double similarity) {

        public String fullName() {
            return owner + "/" + name;
        }
    }

    /** Most popular first, so the repositories people are most likely to ask about come first. */
    public List<PendingRepository> findPending(int limit) {
        return jdbc.query("""
                        SELECT id, owner, repo_name
                        FROM repositories
                        WHERE readme_indexed_at IS NULL
                           OR (pushed_at IS NOT NULL AND pushed_at > readme_indexed_at)
                        ORDER BY score DESC NULLS LAST, id
                        LIMIT ?
                        """,
                (rs, i) -> new PendingRepository(rs.getLong("id"), rs.getString("owner"), rs.getString("repo_name")),
                limit);
    }

    /** Replaces all chunks of a repository and records when it was indexed. */
    @Transactional
    public void replaceChunks(long repositoryId, List<String> contents, List<float[]> embeddings, Instant indexedAt) {
        if (contents.size() != embeddings.size()) {
            throw new IllegalArgumentException("Each chunk needs exactly one embedding");
        }
        jdbc.update("DELETE FROM readme_chunks WHERE repository_id = ?", repositoryId);

        List<Object[]> rows = new ArrayList<>(contents.size());
        for (int i = 0; i < contents.size(); i++) {
            rows.add(new Object[]{repositoryId, i, contents.get(i), toVectorLiteral(embeddings.get(i))});
        }
        if (!rows.isEmpty()) {
            jdbc.batchUpdate("""
                    INSERT INTO readme_chunks (repository_id, chunk_index, content, embedding)
                    VALUES (?, ?, ?, ?::vector)
                    """, rows);
        }
        jdbc.update("UPDATE repositories SET readme_indexed_at = ? WHERE id = ?",
                Timestamp.from(indexedAt), repositoryId);
    }

    /** Chunks nearest to the query vector by cosine distance, using the HNSW index. */
    public List<ChunkMatch> search(float[] query, int limit) {
        String vector = toVectorLiteral(query);
        return jdbc.query("""
                        SELECT r.id, r.owner, r.repo_name, r.html_url, r.stars,
                               c.chunk_index, c.content,
                               1 - (c.embedding <=> ?::vector) AS similarity
                        FROM readme_chunks c
                        JOIN repositories r ON r.id = c.repository_id
                        ORDER BY c.embedding <=> ?::vector
                        LIMIT ?
                        """,
                (rs, i) -> new ChunkMatch(
                        rs.getLong("id"), rs.getString("owner"), rs.getString("repo_name"),
                        rs.getString("html_url"), (Integer) rs.getObject("stars"),
                        rs.getInt("chunk_index"), rs.getString("content"), rs.getDouble("similarity")),
                vector, vector, limit);
    }

    public long countChunks() {
        Long count = jdbc.queryForObject("SELECT count(*) FROM readme_chunks", Long.class);
        return count == null ? 0 : count;
    }

    static String toVectorLiteral(float[] vector) {
        StringBuilder text = new StringBuilder(vector.length * 10).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                text.append(',');
            }
            if (!Float.isFinite(vector[i])) {
                throw new IllegalArgumentException("Embedding contains a non-finite value");
            }
            text.append(vector[i]);
        }
        return text.append(']').toString();
    }
}
