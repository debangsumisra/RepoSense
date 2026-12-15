package com.reposense.backend.controller;

import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.service.RepositoryService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/repositories")
public class RepositoryController {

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

    /** Cache-first search: memory cache, then Postgres full-text search, then GitHub. */
    @GetMapping("/search")
    public List<RepositoryEntity> searchRepositories(
            @RequestParam @NotBlank @Size(max = 256) String keyword) {

        return repositoryService.searchRepositories(keyword);
    }
}
