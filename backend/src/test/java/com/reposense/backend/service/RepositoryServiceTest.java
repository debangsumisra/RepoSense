package com.reposense.backend.service;

import com.reposense.backend.config.CacheConfig;
import com.reposense.backend.exception.GitHubRateLimitException;
import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.repository.RepositoryRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.cache.caffeine.CaffeineCacheManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.LongStream;

import static com.reposense.backend.TestData.NOW;
import static com.reposense.backend.TestData.entity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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

    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        service = new RepositoryService(repositoryRepo, gitHubService,
                new CaffeineCacheManager(CacheConfig.REPO_SEARCH), meterRegistry,
                Clock.fixed(NOW, ZoneOffset.UTC), MAX, 5, Duration.ofHours(24));
    }

    private long timerCount(SearchSource source) {
        Timer timer = meterRegistry.find(RepositoryService.SEARCH_TIMER)
                .tag("source", source.label()).timer();
        return timer == null ? 0 : timer.count();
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

        SearchResult result = service.searchRepositories("  react ");
        assertThat(result.repositories()).isEqualTo(local);
        assertThat(result.source()).isEqualTo(SearchSource.DATABASE);
        verify(gitHubService, never()).fetchAndSave(anyString());
    }

    @Test
    void fetchesFromGitHubWhenTooFewLocalResults() {
        List<RepositoryEntity> refreshed = results(8, NOW);
        when(repositoryRepo.searchRepositories("react", MAX))
                .thenReturn(results(2, NOW), refreshed);

        SearchResult result = service.searchRepositories("react");
        assertThat(result.repositories()).isEqualTo(refreshed);
        assertThat(result.source()).isEqualTo(SearchSource.GITHUB);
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

        assertThat(service.searchRepositories("zzz").repositories()).isEqualTo(fetched);
    }

    @Test
    void repeatedSearchIsACacheHitAndEverySearchIsTimedBySource() {
        when(repositoryRepo.searchRepositories("react", MAX))
                .thenReturn(results(5, NOW.minus(Duration.ofHours(1))));

        SearchResult first = service.searchRepositories("react");
        SearchResult second = service.searchRepositories(" REACT ");
        SearchResult third = service.searchRepositories("react");

        assertThat(first.source()).isEqualTo(SearchSource.DATABASE);
        assertThat(second.source()).isEqualTo(SearchSource.CACHE);
        assertThat(third.source()).isEqualTo(SearchSource.CACHE);
        assertThat(second.repositories()).isEqualTo(first.repositories());
        assertThat(second.durationNanos()).isPositive();
        verify(repositoryRepo, times(1)).searchRepositories("react", MAX);

        assertThat(timerCount(SearchSource.DATABASE)).isEqualTo(1);
        assertThat(timerCount(SearchSource.CACHE)).isEqualTo(2);
        assertThat(timerCount(SearchSource.GITHUB)).isZero();
    }

    @Test
    void failedSearchIsNeitherCachedNorTimed() {
        when(repositoryRepo.searchRepositories("react", MAX)).thenReturn(List.of());
        when(gitHubService.fetchAndSave("react"))
                .thenThrow(new GitHubRateLimitException(10L))
                .thenReturn(results(3, NOW));

        assertThatThrownBy(() -> service.searchRepositories("react"))
                .isInstanceOf(GitHubRateLimitException.class);
        assertThat(timerCount(SearchSource.GITHUB)).isZero();

        SearchResult retry = service.searchRepositories("react");
        assertThat(retry.source()).isEqualTo(SearchSource.GITHUB);
        assertThat(timerCount(SearchSource.GITHUB)).isEqualTo(1);
    }
}
