package com.reposense.backend.controller;

import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.service.RepositoryService;
import com.reposense.backend.service.SearchResult;
import com.reposense.backend.service.SearchSource;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;

@RestController
@RequestMapping("/api/repositories")
public class RepositoryController {

    public static final String SERVER_TIMING = "Server-Timing";
    public static final String X_CACHE = "X-Cache";

    private final RepositoryService repositoryService;

    public RepositoryController(RepositoryService repositoryService) {
        this.repositoryService = repositoryService;
    }

    @GetMapping
    public Page<RepositoryEntity> getRepositories(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size) {

        return repositoryService.getRepositories(page, size);
    }

    @GetMapping("/top")
    public List<RepositoryEntity> getTopRepositories() {
        return repositoryService.getTopRepositories();
    }

    @GetMapping("/ranked")
    public List<RepositoryEntity> getTopRankedRepositories() {
        return repositoryService.getTopRankedRepositories();
    }

    /**
     * Cache-first search: memory cache, then Postgres full-text search, then GitHub.
     * The response says which layer answered and how long it took, in the standard
     * {@code Server-Timing} header (shown in browser dev tools) and in {@code X-Cache}.
     */
    @GetMapping("/search")
    public ResponseEntity<List<RepositoryEntity>> searchRepositories(
            @RequestParam @NotBlank @Size(max = 256) String keyword) {

        SearchResult result = repositoryService.searchRepositories(keyword);
        return ResponseEntity.ok()
                .header(SERVER_TIMING, String.format(Locale.ROOT, "search;desc=\"%s\";dur=%.3f",
                        result.source().label(), result.durationMillis()))
                .header(X_CACHE, result.source() == SearchSource.CACHE ? "HIT" : "MISS")
                .body(result.repositories());
    }

}
