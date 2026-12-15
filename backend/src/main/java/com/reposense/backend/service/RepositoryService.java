package com.reposense.backend.service;

import com.reposense.backend.config.CacheConfig;
import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.repository.RepositoryRepo;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

@Slf4j
@Service
public class RepositoryService {

    private final RepositoryRepo repositoryRepo;
    private final GitHubService gitHubService;
    private final Clock clock;
    private final int maxResults;
    private final int minLocalResults;
    private final Duration staleAfter;

    public RepositoryService(
            RepositoryRepo repositoryRepo,
            GitHubService gitHubService,
            Clock clock,
            @Value("${reposense.search.max-results:30}") int maxResults,
            @Value("${reposense.search.min-local-results:5}") int minLocalResults,
            @Value("${reposense.search.stale-after:24h}") Duration staleAfter) {

        this.repositoryRepo = repositoryRepo;
        this.gitHubService = gitHubService;
        this.clock = clock;
        this.maxResults = maxResults;
        this.minLocalResults = minLocalResults;
        this.staleAfter = staleAfter;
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
     */
    @Cacheable(cacheNames = CacheConfig.REPO_SEARCH, key = "#keyword.trim().toLowerCase()")
    public List<RepositoryEntity> searchRepositories(String keyword) {
        String query = keyword.trim();

        List<RepositoryEntity> local = repositoryRepo.searchRepositories(query, maxResults);
        if (isGoodEnough(local)) {
            log.debug("Search '{}' served from database ({} results)", query, local.size());
            return local;
        }

        log.info("Search '{}': {} local results, refreshing from GitHub", query, local.size());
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
