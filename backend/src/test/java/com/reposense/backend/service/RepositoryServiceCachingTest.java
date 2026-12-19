package com.reposense.backend.service;

import com.reposense.backend.client.GitHubClient;
import com.reposense.backend.config.CacheConfig;
import com.reposense.backend.repository.RepositoryRepo;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.cache.CacheAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.LongStream;

import static com.reposense.backend.TestData.NOW;
import static com.reposense.backend.TestData.entity;
import static com.reposense.backend.TestData.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Checks the cache wiring from application.properties against real Spring proxies. */
@SpringBootTest(classes = {
        RepositoryService.class,
        GitHubService.class,
        CacheConfig.class,
        RepositoryServiceCachingTest.FixedClock.class
})
@ImportAutoConfiguration(CacheAutoConfiguration.class)
class RepositoryServiceCachingTest {

    @TestConfiguration
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    @MockitoBean
    private RepositoryRepo repositoryRepo;

    @MockitoBean
    private GitHubClient gitHubClient;

    @Autowired
    private RepositoryService repositoryService;

    @Autowired
    private GitHubService gitHubService;

    @Autowired
    private CacheManager cacheManager;

    @BeforeEach
    void clearCaches() {
        cacheManager.getCacheNames().forEach(name -> cacheManager.getCache(name).clear());
    }

    @Test
    void usesCaffeine() {
        assertThat(cacheManager).isInstanceOf(CaffeineCacheManager.class);
        assertThat(cacheManager.getCacheNames()).containsExactlyInAnyOrder(
                CacheConfig.REPO_SEARCH, CacheConfig.TOP_REPOSITORIES, CacheConfig.RANKED_REPOSITORIES,
                CacheConfig.ASSISTANT_ANSWERS);
    }

    @Test
    void repeatedSearchIsServedFromCacheIgnoringCaseAndWhitespace() {
        when(repositoryRepo.searchRepositories(anyString(), anyInt())).thenReturn(
                LongStream.range(0, 5).mapToObj(i -> entity(i, "o", "r" + i, NOW)).toList());

        assertThat(repositoryService.searchRepositories("React").source()).isEqualTo(SearchSource.DATABASE);
        assertThat(repositoryService.searchRepositories("react").source()).isEqualTo(SearchSource.CACHE);
        assertThat(repositoryService.searchRepositories("  REACT ").source()).isEqualTo(SearchSource.CACHE);

        verify(repositoryRepo, times(1)).searchRepositories("React", 30);
        verify(repositoryRepo, times(1)).searchRepositories(anyString(), anyInt());
    }

    @Test
    void differentKeywordsAreCachedSeparately() {
        when(repositoryRepo.searchRepositories(anyString(), anyInt())).thenReturn(
                LongStream.range(0, 5).mapToObj(i -> entity(i, "o", "r" + i, NOW)).toList());

        repositoryService.searchRepositories("react");
        repositoryService.searchRepositories("vue");

        verify(repositoryRepo, times(2)).searchRepositories(anyString(), anyInt());
    }

    @Test
    void failuresAreNotCached() {
        when(repositoryRepo.searchRepositories(anyString(), anyInt()))
                .thenThrow(new IllegalStateException("db down"))
                .thenReturn(LongStream.range(0, 5).mapToObj(i -> entity(i, "o", "r" + i, NOW)).toList());

        try {
            repositoryService.searchRepositories("react");
        } catch (IllegalStateException expected) {
            // first call fails
        }
        assertThat(repositoryService.searchRepositories("react").repositories()).hasSize(5);
    }

    @Test
    void leaderboardsAreCachedUntilNewDataArrivesFromGitHub() {
        when(repositoryRepo.findTop10ByOrderByScoreDesc()).thenReturn(List.of());
        when(repositoryRepo.findTop10ByOrderByStarsDesc()).thenReturn(List.of());

        repositoryService.getTopRankedRepositories();
        repositoryService.getTopRankedRepositories();
        repositoryService.getTopRepositories();
        repositoryService.getTopRepositories();
        verify(repositoryRepo, times(1)).findTop10ByOrderByScoreDesc();
        verify(repositoryRepo, times(1)).findTop10ByOrderByStarsDesc();

        when(gitHubClient.searchRepositories("new")).thenReturn(List.of(item("a", "b", 1)));
        when(repositoryRepo.findByOwnerIn(anyCollection())).thenReturn(List.of());
        when(repositoryRepo.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
        gitHubService.fetchAndSave("new");

        repositoryService.getTopRankedRepositories();
        repositoryService.getTopRepositories();
        verify(repositoryRepo, times(2)).findTop10ByOrderByScoreDesc();
        verify(repositoryRepo, times(2)).findTop10ByOrderByStarsDesc();
    }
}
