package com.reposense.backend.controller;

import com.reposense.backend.exception.GitHubApiException;
import com.reposense.backend.exception.GitHubRateLimitException;
import com.reposense.backend.service.GitHubService;
import com.reposense.backend.service.RepositoryService;
import com.reposense.backend.service.SearchResult;
import com.reposense.backend.service.SearchSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static com.reposense.backend.TestData.NOW;
import static com.reposense.backend.TestData.entity;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {RepositoryController.class, GitHubController.class})
class ControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RepositoryService repositoryService;

    @MockitoBean
    private GitHubService gitHubService;

    @Test
    void searchReturnsRepositories() throws Exception {
        when(repositoryService.searchRepositories("react")).thenReturn(new SearchResult(
                List.of(entity(1L, "facebook", "react", NOW)), SearchSource.DATABASE, 12_345_678));

        mockMvc.perform(get("/api/repositories/search").param("keyword", "react"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].repoName").value("react"))
                .andExpect(jsonPath("$[0].owner").value("facebook"))
                .andExpect(header().string("Server-Timing", "search;desc=\"database\";dur=12.346"))
                .andExpect(header().string("X-Cache", "MISS"));
    }

    @Test
    void cacheHitIsReportedInHeaders() throws Exception {
        when(repositoryService.searchRepositories("react")).thenReturn(
                new SearchResult(List.of(), SearchSource.CACHE, 420_000));

        mockMvc.perform(get("/api/repositories/search").param("keyword", "react"))
                .andExpect(header().string("Server-Timing", "search;desc=\"cache\";dur=0.420"))
                .andExpect(header().string("X-Cache", "HIT"));
    }

    @Test
    void blankOrMissingKeywordIsBadRequest() throws Exception {
        mockMvc.perform(get("/api/repositories/search").param("keyword", "   "))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/repositories/search"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/github/search").param("query", ""))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/repositories/search").param("keyword", "x".repeat(257)))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(repositoryService, gitHubService);
    }

    @Test
    void pageSizeIsLimited() throws Exception {
        mockMvc.perform(get("/api/repositories").param("size", "500"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/repositories").param("page", "-1"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void pagesUseStableJsonShape() throws Exception {
        when(repositoryService.getRepositories(0, 10)).thenReturn(
                new PageImpl<>(List.of(entity(1L, "a", "b", NOW)), PageRequest.of(0, 10), 1));

        mockMvc.perform(get("/api/repositories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].repoName").value("b"))
                .andExpect(jsonPath("$.page.totalElements").value(1));
    }

    @Test
    void rateLimitIsServiceUnavailableWithRetryAfter() throws Exception {
        when(repositoryService.searchRepositories(anyString()))
                .thenThrow(new GitHubRateLimitException(42L));

        mockMvc.perform(get("/api/repositories/search").param("keyword", "react"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "42"))
                .andExpect(jsonPath("$.detail").exists());
    }

    @Test
    void gitHubFailureIsBadGateway() throws Exception {
        when(gitHubService.fetchAndSave(anyString())).thenThrow(new GitHubApiException("boom"));

        mockMvc.perform(get("/api/github/search").param("query", "react"))
                .andExpect(status().isBadGateway());
    }

    @Test
    void creatingRepositoriesIsNotAllowed() throws Exception {
        mockMvc.perform(post("/api/repositories").contentType("application/json").content("{}"))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    void corsAllowsConfiguredOriginOnly() throws Exception {
        when(repositoryService.searchRepositories("react")).thenReturn(
                new SearchResult(List.of(), SearchSource.CACHE, 1_000));

        mockMvc.perform(options("/api/repositories/search")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173"));

        String vercelDeployment = "https://reposense-frontend-m9zjn9dvv-debangsumisras-projects.vercel.app";
        mockMvc.perform(options("/api/repositories/search")
                        .header(HttpHeaders.ORIGIN, vercelDeployment)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, vercelDeployment));

        String vercelProduction = "https://reposense-frontend-debangsumisras-projects.vercel.app";
        mockMvc.perform(options("/api/repositories/search")
                        .header(HttpHeaders.ORIGIN, vercelProduction)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, vercelProduction));

        String vercelShortProduction = "https://reposense-frontend-phi.vercel.app";
        mockMvc.perform(options("/api/repositories/search")
                        .header(HttpHeaders.ORIGIN, vercelShortProduction)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, vercelShortProduction));

        // The short production name is allowed exactly, not as a prefix for other projects.
        mockMvc.perform(options("/api/repositories/search")
                        .header(HttpHeaders.ORIGIN, "https://reposense-frontend-phi2.vercel.app")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isForbidden());

        // An unrelated app on a similar Vercel domain must be rejected.
        mockMvc.perform(options("/api/repositories/search")
                        .header(HttpHeaders.ORIGIN, "https://reposense-frontend.vercel.app")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isForbidden());

        // Another team's Vercel project must not match the pattern.
        mockMvc.perform(options("/api/repositories/search")
                        .header(HttpHeaders.ORIGIN, "https://reposense-frontend-abc-someone-else.vercel.app")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isForbidden());

        // The browser may only read the timing headers if they are exposed.
        mockMvc.perform(get("/api/repositories/search").param("keyword", "react")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5173"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS,
                        org.hamcrest.Matchers.allOf(
                                org.hamcrest.Matchers.containsString("Server-Timing"),
                                org.hamcrest.Matchers.containsString("X-Cache"))));

        mockMvc.perform(options("/api/repositories/search")
                        .header(HttpHeaders.ORIGIN, "https://evil.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isForbidden());
    }
}
