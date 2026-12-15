package com.reposense.backend.repository;

import com.reposense.backend.model.RepositoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface RepositoryRepo extends JpaRepository<RepositoryEntity, Long> {

    List<RepositoryEntity> findByOwnerIn(Collection<String> owners);

    List<RepositoryEntity> findTop10ByOrderByStarsDesc();

    List<RepositoryEntity> findTop10ByOrderByScoreDesc();

    /**
     * Full-text search over name, description and language using the generated
     * search_vector column (GIN-indexed, see V3__full_text_search.sql).
     */
    @Query(value = """
            SELECT r.*
            FROM repositories r
            WHERE r.search_vector @@ plainto_tsquery('english', :keyword)
            ORDER BY ts_rank(r.search_vector, plainto_tsquery('english', :keyword)) DESC,
                     r.score DESC NULLS LAST
            LIMIT :limit
            """,
            nativeQuery = true)
    List<RepositoryEntity> searchRepositories(
            @Param("keyword") String keyword,
            @Param("limit") int limit
    );
}
