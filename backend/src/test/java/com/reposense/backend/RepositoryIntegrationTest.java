package com.reposense.backend;

import com.reposense.backend.client.GitHubClient;
import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.repository.RepositoryRepo;
import com.reposense.backend.service.RepositoryService;
import com.reposense.backend.service.SearchSource;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.cache.CacheManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import static com.reposense.backend.TestData.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Runs against a real Postgres (Docker): checks the Flyway migrations, Hibernate schema
 * validation, the full-text search query and the unique key. Skipped when Docker is absent.
 */
@SpringBootTest(properties = {
        "reposense.search.min-local-results=1",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@Testcontainers(disabledWithoutDocker = true)
class RepositoryIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(TestData.POSTGRES_IMAGE);

    @MockitoBean
    private GitHubClient gitHubClient;

    @Autowired
    private RepositoryService repositoryService;

    @Autowired
    private RepositoryRepo repositoryRepo;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @BeforeEach
    void reset() {
        repositoryRepo.deleteAll();
        cacheManager.getCacheNames().forEach(name -> cacheManager.getCache(name).clear());
    }

    @Test
    void searchFetchesFromGitHubOnceThenServesFromDatabase() {
        when(gitHubClient.searchRepositories("parser")).thenReturn(List.of(
                item("acme", "fast-parser", 500),
                item("acme", "json-parser", 50)));

        List<RepositoryEntity> first = repositoryService.searchRepositories("parser").repositories();
        assertThat(first).extracting(RepositoryEntity::getRepoName)
                .containsExactlyInAnyOrder("fast-parser", "json-parser");
        assertThat(repositoryRepo.count()).isEqualTo(2);

        assertThat(repositoryService.searchRepositories("parser").source()).isEqualTo(SearchSource.CACHE);

        cacheManager.getCache("repoSearch").clear();
        assertThat(repositoryService.searchRepositories("parser").source()).isEqualTo(SearchSource.DATABASE);

        verify(gitHubClient, times(1)).searchRepositories(anyString());
    }

    @Test
    void fullTextSearchMatchesDescriptionAndStemsWords() {
        repositoryRepo.save(RepositoryEntity.builder()
                .owner("acme").repoName("tool")
                .description("Utilities for parsing configuration files")
                .score(1.0).lastSyncedAt(Instant.now()).build());

        assertThat(repositoryRepo.searchRepositories("parse", 10)).hasSize(1);
        assertThat(repositoryRepo.searchRepositories("configuration", 10)).hasSize(1);
        assertThat(repositoryRepo.searchRepositories("kubernetes", 10)).isEmpty();
    }

    @Test
    void refreshingUpdatesRowsInsteadOfDuplicating() {
        when(gitHubClient.searchRepositories("lib"))
                .thenReturn(List.of(item("acme", "lib", 10)))
                .thenReturn(List.of(item("acme", "lib", 999)));

        repositoryService.searchRepositories("lib");
        cacheManager.getCache("repoSearch").clear();
        repositoryRepo.findAll().forEach(r -> {
            r.setLastSyncedAt(Instant.EPOCH);  // force a refresh
            repositoryRepo.save(r);
        });
        repositoryService.searchRepositories("lib");

        assertThat(repositoryRepo.findAll()).singleElement()
                .extracting(RepositoryEntity::getStars).isEqualTo(999);
    }

    @Test
    void ownerAndNameAreUnique() {
        repositoryRepo.saveAndFlush(RepositoryEntity.builder().owner("a").repoName("b").build());

        assertThatThrownBy(() ->
                repositoryRepo.saveAndFlush(RepositoryEntity.builder().owner("a").repoName("b").build()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void gitHubRefreshWritesAllRowsInAFewStatements() {
        List<com.reposense.backend.dto.GitHubItemDTO> items = IntStream.range(0, 30)
                .mapToObj(i -> item("batch", "repo-" + i, i))
                .toList();
        when(gitHubClient.searchRepositories("library")).thenReturn(items);
        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();

        stats.clear();
        repositoryService.searchRepositories("library");

        assertThat(stats.getEntityInsertCount()).isEqualTo(30);
        // local search, owner lookup, one id block, one batched insert, search again.
        // Before batching this was over 30 statements.
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(6);
        assertThat(repositoryRepo.findAll()).extracting(RepositoryEntity::getId).doesNotHaveDuplicates();

        // A refresh of the same 30 repositories updates them in a batch as well.
        cacheManager.getCache("repoSearch").clear();
        repositoryRepo.saveAll(repositoryRepo.findAll().stream()
                .peek(r -> r.setLastSyncedAt(Instant.EPOCH)).toList());

        stats.clear();
        repositoryService.searchRepositories("library");

        assertThat(stats.getEntityUpdateCount()).isEqualTo(30);
        assertThat(stats.getEntityInsertCount()).isZero();
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(6);
    }
}
