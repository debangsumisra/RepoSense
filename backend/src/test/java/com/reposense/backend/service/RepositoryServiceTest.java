package com.reposense.backend.service;

import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.repository.RepositoryRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.LongStream;

import static com.reposense.backend.TestData.NOW;
import static com.reposense.backend.TestData.entity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RepositoryServiceTest {

    private static final int MAX = 30;

    @Mock
    private RepositoryRepo repositoryRepo;

    @Mock
    private GitHubService gitHubService;

    private RepositoryService service;

    @BeforeEach
    void setUp() {
        service = new RepositoryService(repositoryRepo, gitHubService,
                Clock.fixed(NOW, ZoneOffset.UTC), MAX, 5, Duration.ofHours(24));
    }

    private static List<RepositoryEntity> results(int count, Instant syncedAt) {
        return LongStream.range(0, count)
                .mapToObj(i -> entity(i, "owner", "repo" + i, syncedAt))
                .toList();
    }

    @Test
    void servesFromDatabaseWhenEnoughFreshResults() {
        List<RepositoryEntity> local = results(5, NOW.minus(Duration.ofHours(1)));
        when(repositoryRepo.searchRepositories("react", MAX)).thenReturn(local);

        assertThat(service.searchRepositories("  react ")).isEqualTo(local);
        verify(gitHubService, never()).fetchAndSave(anyString());
    }

    @Test
    void fetchesFromGitHubWhenTooFewLocalResults() {
        List<RepositoryEntity> refreshed = results(8, NOW);
        when(repositoryRepo.searchRepositories("react", MAX))
                .thenReturn(results(2, NOW), refreshed);

        assertThat(service.searchRepositories("react")).isEqualTo(refreshed);
        verify(gitHubService).fetchAndSave("react");
    }

    @Test
    void fetchesFromGitHubWhenLocalResultsAreStale() {
        when(repositoryRepo.searchRepositories("react", MAX))
                .thenReturn(results(10, NOW.minus(Duration.ofDays(2))), results(10, NOW));

        service.searchRepositories("react");
        verify(gitHubService).fetchAndSave("react");
    }

    @Test
    void treatsNeverSyncedRowsAsStale() {
        when(repositoryRepo.searchRepositories("react", MAX))
                .thenReturn(results(10, null), results(10, NOW));

        service.searchRepositories("react");
        verify(gitHubService).fetchAndSave("react");
    }

    @Test
    void fallsBackToGitHubResultsWhenFullTextSearchStillFindsNothing() {
        List<RepositoryEntity> fetched = results(3, NOW);
        when(repositoryRepo.searchRepositories("zzz", MAX)).thenReturn(List.of());
        when(gitHubService.fetchAndSave("zzz")).thenReturn(fetched);

        assertThat(service.searchRepositories("zzz")).isEqualTo(fetched);
    }
}
