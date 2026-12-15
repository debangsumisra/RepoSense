package com.reposense.backend.service;

import com.reposense.backend.client.GitHubClient;
import com.reposense.backend.config.CacheConfig;
import com.reposense.backend.dto.GitHubItemDTO;
import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.repository.RepositoryRepo;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Fetches repositories from GitHub and upserts them into Postgres. */
@Slf4j
@Service
public class GitHubService {

    private final GitHubClient gitHubClient;
    private final RepositoryRepo repositoryRepo;
    private final Clock clock;

    public GitHubService(GitHubClient gitHubClient, RepositoryRepo repositoryRepo, Clock clock) {
        this.gitHubClient = gitHubClient;
        this.repositoryRepo = repositoryRepo;
        this.clock = clock;
    }

    /**
     * Searches GitHub and stores the results: new repositories are inserted and known
     * ones are refreshed (stars, forks, score...). Uses one lookup query for the whole
     * batch instead of two queries per repository.
     */
    @Transactional
    @CacheEvict(cacheNames = {CacheConfig.TOP_REPOSITORIES, CacheConfig.RANKED_REPOSITORIES}, allEntries = true)
    public List<RepositoryEntity> fetchAndSave(String query) {
        Map<String, GitHubItemDTO> items = gitHubClient.searchRepositories(query).stream()
                .filter(item -> item.getName() != null
                        && item.getOwner() != null
                        && item.getOwner().getLogin() != null)
                .collect(Collectors.toMap(
                        item -> key(item.getOwner().getLogin(), item.getName()),
                        Function.identity(),
                        (first, duplicate) -> first,
                        LinkedHashMap::new));

        if (items.isEmpty()) {
            return List.of();
        }

        Set<String> owners = items.values().stream()
                .map(item -> item.getOwner().getLogin())
                .collect(Collectors.toSet());

        Map<String, RepositoryEntity> existing = repositoryRepo.findByOwnerIn(owners).stream()
                .collect(Collectors.toMap(
                        repo -> key(repo.getOwner(), repo.getRepoName()),
                        Function.identity(),
                        (first, duplicate) -> first));

        Instant now = clock.instant();
        List<RepositoryEntity> toSave = items.entrySet().stream()
                .map(entry -> apply(existing.getOrDefault(entry.getKey(), new RepositoryEntity()),
                        entry.getValue(), now))
                .toList();

        log.info("GitHub search '{}': {} results ({} new, {} refreshed)", query, toSave.size(),
                toSave.stream().filter(r -> r.getId() == null).count(),
                toSave.stream().filter(r -> r.getId() != null).count());

        return repositoryRepo.saveAll(toSave);
    }

    private static RepositoryEntity apply(RepositoryEntity repo, GitHubItemDTO item, Instant now) {
        repo.setRepoName(item.getName());
        repo.setOwner(item.getOwner().getLogin());
        repo.setDescription(truncate(item.getDescription(), 5000));
        repo.setStars(item.getStars());
        repo.setForks(item.getForks());
        repo.setLanguage(item.getLanguage());
        repo.setHtmlUrl(truncate(item.getHtmlUrl(), 500));
        repo.setPushedAt(item.getPushedAt());
        repo.setScore(ScoreCalculator.calculate(item.getStars(), item.getForks(), item.getPushedAt(), now));
        repo.setLastSyncedAt(now);
        return repo;
    }

    private static String key(String owner, String name) {
        return owner + "/" + name;
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
