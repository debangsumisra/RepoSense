package com.reposense.backend.service;

import com.reposense.backend.config.CacheConfig;
import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.repository.RepositoryRepo;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@Service
public class RepositoryService {

    static final String SEARCH_TIMER = "reposense.search";

    private final RepositoryRepo repositoryRepo;
    private final GitHubService gitHubService;
    private final Cache searchCache;
    private final Clock clock;
    private final int maxResults;
    private final int minLocalResults;
    private final Duration staleAfter;
    private final Map<SearchSource, Timer> searchTimers = new EnumMap<>(SearchSource.class);

    public RepositoryService(
            RepositoryRepo repositoryRepo,
            GitHubService gitHubService,
            CacheManager cacheManager,
            MeterRegistry meterRegistry,
            Clock clock,
            @Value("${reposense.search.max-results:30}") int maxResults,
            @Value("${reposense.search.min-local-results:5}") int minLocalResults,
            @Value("${reposense.search.stale-after:24h}") Duration staleAfter) {

        this.repositoryRepo = repositoryRepo;
        this.gitHubService = gitHubService;
        this.searchCache = Objects.requireNonNull(cacheManager.getCache(CacheConfig.REPO_SEARCH),
                "Cache '" + CacheConfig.REPO_SEARCH + "' is not configured");
        this.clock = clock;
        this.maxResults = maxResults;
        this.minLocalResults = minLocalResults;
        this.staleAfter = staleAfter;

        for (SearchSource source : SearchSource.values()) {
            searchTimers.put(source, Timer.builder(SEARCH_TIMER)
                    .description("Server-side search latency by the layer that answered")
                    .tag("source", source.label())
                    .publishPercentiles(0.5, 0.95, 0.99)
                    .register(meterRegistry));
        }
    }

    public Page<RepositoryEntity> getRepositories(int page, int size) {
        return repositoryRepo.findAll(PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "score")));
    }

    @Cacheable(CacheConfig.TOP_REPOSITORIES)
    public List<RepositoryEntity> getTopRepositories() {
        return repositoryRepo.findTop10ByOrderByStarsDesc();
    }

    @Cacheable(CacheConfig.RANKED_REPOSITORIES)
    public List<RepositoryEntity> getTopRankedRepositories() {
        return repositoryRepo.findTop10ByOrderByScoreDesc();
    }

    /**
     * Cache-first search. Layers, fastest first:
     * <ol>
     *   <li>Caffeine cache (keyed by the normalized keyword)</li>
     *   <li>Postgres full-text search, if it has enough results synced recently</li>
     *   <li>GitHub API, whose results are saved to Postgres for next time</li>
     * </ol>
     * The cache is read in code rather than with {@code @Cacheable} so that every search,
     * including cache hits, is timed and tagged with the layer that answered. Loading goes
     * through {@link Cache#get(Object, java.util.concurrent.Callable)}, so concurrent
     * searches for the same keyword trigger only one GitHub request. Failures are not cached.
     */
    @SuppressWarnings("unchecked")
    public SearchResult searchRepositories(String keyword) {
        long start = System.nanoTime();
        String query = keyword.trim();
        String key = query.toLowerCase(Locale.ROOT);

        AtomicReference<SearchSource> source = new AtomicReference<>(SearchSource.CACHE);
        List<RepositoryEntity> repositories;
        try {
            repositories = searchCache.get(key, () -> load(query, source));
        } catch (Cache.ValueRetrievalException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }

        long duration = System.nanoTime() - start;
        searchTimers.get(source.get()).record(duration, TimeUnit.NANOSECONDS);
        log.debug("Search '{}' answered by {} in {} ms", query, source.get().label(), duration / 1_000_000.0);
        return new SearchResult(repositories, source.get(), duration);
    }

    private List<RepositoryEntity> load(String query, AtomicReference<SearchSource> source) {
        List<RepositoryEntity> local = repositoryRepo.searchRepositories(query, maxResults);
        if (isGoodEnough(local)) {
            source.set(SearchSource.DATABASE);
            return local;
        }

        log.info("Search '{}': {} local results, refreshing from GitHub", query, local.size());
        source.set(SearchSource.GITHUB);
        List<RepositoryEntity> fetched = gitHubService.fetchAndSave(query);

        List<RepositoryEntity> refreshed = repositoryRepo.searchRepositories(query, maxResults);
        // GitHub also matches READMEs and topics, which we do not store, so the
        // full-text query can miss what GitHub found: fall back to GitHub's results.
        return refreshed.isEmpty() ? fetched : refreshed;
    }

    private boolean isGoodEnough(List<RepositoryEntity> results) {
        if (results.size() < minLocalResults) {
            return false;
        }
        Instant newestSync = results.stream()
                .map(RepositoryEntity::getLastSyncedAt)
                .filter(Objects::nonNull)
                .max(Instant::compareTo)
                .orElse(Instant.EPOCH);
        return newestSync.isAfter(clock.instant().minus(staleAfter));
    }
}
