package com.reposense.backend.controller;

import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.service.GitHubService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/github")
public class GitHubController {

    private final GitHubService gitHubService;

    public GitHubController(GitHubService gitHubService) {
        this.gitHubService = gitHubService;
    }

    /** Always queries GitHub live and refreshes the stored copies. */
    @GetMapping("/search")
    public List<RepositoryEntity> searchRepositories(
            @RequestParam @NotBlank @Size(max = 256) String query) {

        return gitHubService.fetchAndSave(query.trim());
    }
}
