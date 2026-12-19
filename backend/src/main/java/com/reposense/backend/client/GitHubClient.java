package com.reposense.backend.client;

import com.reposense.backend.dto.GitHubItemDTO;
import com.reposense.backend.dto.GitHubSearchResponse;
import com.reposense.backend.exception.GitHubApiException;
import com.reposense.backend.exception.GitHubRateLimitException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

/** Thin HTTP client for the GitHub REST API. */
@Slf4j
@Component
public class GitHubClient {

    private final RestClient restClient;
    private final Clock clock;
    private final int perPage;

    public GitHubClient(
            RestClient.Builder builder,
            Clock clock,
            @Value("${github.api-url:https://api.github.com}") String apiUrl,
            @Value("${github.token:}") String token,
            @Value("${github.per-page:30}") int perPage) {

        builder.baseUrl(apiUrl)
                .defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28");

        if (StringUtils.hasText(token)) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        } else {
            log.warn("GITHUB_TOKEN is not set: GitHub search is limited to ~10 requests per minute");
        }

        this.restClient = builder.build();
        this.clock = clock;
        this.perPage = perPage;
    }

    public List<GitHubItemDTO> searchRepositories(String query) {
        try {
            // Passing the query as a URI variable makes Spring percent-encode it fully,
            // so queries such as "c++" or "spring boot" reach GitHub intact.
            GitHubSearchResponse response = restClient.get()
                    .uri("/search/repositories?q={q}&per_page={perPage}", query, perPage)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .onStatus(HttpStatus.FORBIDDEN::equals, (request, res) -> {
                        throwIfRateLimited(res.getHeaders());
                        throw new GitHubApiException("GitHub refused the request (403)");
                    })
                    .onStatus(HttpStatus.TOO_MANY_REQUESTS::equals, (request, res) -> {
                        throwIfRateLimited(res.getHeaders());
                        throw new GitHubRateLimitException(null);
                    })
                    .onStatus(status -> status.isError(), (request, res) -> {
                        throw new GitHubApiException("GitHub responded with " + res.getStatusCode());
                    })
                    .body(GitHubSearchResponse.class);

            if (response == null || response.getItems() == null) {
                return List.of();
            }
            return response.getItems();

        } catch (RestClientException e) {
            throw new GitHubApiException("GitHub request failed", e);
        }
    }

    /**
     * The repository's README as raw markdown, or empty if it has none. Uses the
     * {@code raw} media type, so GitHub returns the file itself instead of base64 JSON.
     */
    public Optional<String> fetchReadme(String owner, String repo) {
        try {
            String readme = restClient.get()
                    .uri("/repos/{owner}/{repo}/readme", owner, repo)
                    .accept(RAW)
                    .retrieve()
                    .onStatus(HttpStatus.NOT_FOUND::equals, (request, res) -> {
                        throw new ReadmeNotFound();
                    })
                    .onStatus(HttpStatus.FORBIDDEN::equals, (request, res) -> {
                        throwIfRateLimited(res.getHeaders());
                        throw new GitHubApiException("GitHub refused the README request (403)");
                    })
                    .onStatus(HttpStatus.TOO_MANY_REQUESTS::equals, (request, res) -> {
                        throwIfRateLimited(res.getHeaders());
                        throw new GitHubRateLimitException(null);
                    })
                    .onStatus(status -> status.isError(), (request, res) -> {
                        throw new GitHubApiException("GitHub responded with " + res.getStatusCode());
                    })
                    .body(String.class);
            return Optional.ofNullable(readme).filter(StringUtils::hasText);
        } catch (ReadmeNotFound e) {
            return Optional.empty();
        } catch (RestClientException e) {
            throw new GitHubApiException("GitHub README request failed", e);
        }
    }

    private static final MediaType RAW = MediaType.parseMediaType("application/vnd.github.raw+json");

    /** Internal signal for a 404, turned into {@link Optional#empty()}. */
    private static final class ReadmeNotFound extends RuntimeException {
        ReadmeNotFound() {
            super(null, null, false, false);
        }
    }

    private void throwIfRateLimited(HttpHeaders headers) throws IOException {
        String retryAfter = headers.getFirst(HttpHeaders.RETRY_AFTER);
        if (retryAfter != null) {
            throw new GitHubRateLimitException(parseLong(retryAfter));
        }
        if ("0".equals(headers.getFirst("x-ratelimit-remaining"))) {
            Long reset = parseLong(headers.getFirst("x-ratelimit-reset"));
            Long wait = reset == null ? null : Math.max(0, reset - clock.instant().getEpochSecond());
            throw new GitHubRateLimitException(wait);
        }
    }

    private static Long parseLong(String value) {
        try {
            return value == null ? null : Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
