package com.reposense.backend.client;

import com.reposense.backend.dto.GitHubItemDTO;
import com.reposense.backend.exception.GitHubApiException;
import com.reposense.backend.exception.GitHubRateLimitException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GitHubClientTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String BASE = "https://api.github.com/search/repositories";

    private static final String ONE_RESULT = """
            {"total_count": 1, "items": [{
              "name": "spring-boot",
              "description": "Spring Boot",
              "language": "Java",
              "stargazers_count": 75000,
              "forks_count": 40000,
              "html_url": "https://github.com/spring-projects/spring-boot",
              "pushed_at": "2025-12-31T12:00:00Z",
              "owner": {"login": "spring-projects"},
              "some_field_we_ignore": true
            }]}
            """;

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private GitHubClient client(String token) {
        return new GitHubClient(builder, clock, "https://api.github.com", token, 30);
    }

    @Test
    void parsesSearchResults() {
        GitHubClient client = client("");
        server.expect(requestTo(BASE + "?q=spring&per_page=30"))
                .andRespond(withSuccess(ONE_RESULT, MediaType.APPLICATION_JSON));

        List<GitHubItemDTO> items = client.searchRepositories("spring");

        assertThat(items).hasSize(1);
        GitHubItemDTO item = items.getFirst();
        assertThat(item.getName()).isEqualTo("spring-boot");
        assertThat(item.getOwner().getLogin()).isEqualTo("spring-projects");
        assertThat(item.getStars()).isEqualTo(75000);
        assertThat(item.getForks()).isEqualTo(40000);
        assertThat(item.getPushedAt()).isEqualTo(Instant.parse("2025-12-31T12:00:00Z"));
        server.verify();
    }

    @Test
    void encodesSpecialCharactersInQuery() {
        GitHubClient client = client("");
        server.expect(requestTo(BASE + "?q=c%2B%2B%20json&per_page=30"))
                .andRespond(withSuccess("{\"items\": []}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "?q=a%26per_page%3D100&per_page=30"))
                .andRespond(withSuccess("{\"items\": []}", MediaType.APPLICATION_JSON));

        assertThat(client.searchRepositories("c++ json")).isEmpty();
        assertThat(client.searchRepositories("a&per_page=100")).isEmpty();
        server.verify();
    }

    @Test
    void sendsTokenWhenConfigured() {
        GitHubClient client = client("secret-token");
        server.expect(requestTo(BASE + "?q=x&per_page=30"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer secret-token"))
                .andRespond(withSuccess("{\"items\": []}", MediaType.APPLICATION_JSON));

        client.searchRepositories("x");
        server.verify();
    }

    @Test
    void sendsNoAuthorizationHeaderWithoutToken() {
        GitHubClient client = client("");
        server.expect(requestTo(BASE + "?q=x&per_page=30"))
                .andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
                .andRespond(withSuccess("{\"items\": []}", MediaType.APPLICATION_JSON));

        client.searchRepositories("x");
        server.verify();
    }

    @Test
    void handlesMissingItems() {
        GitHubClient client = client("");
        server.expect(requestTo(BASE + "?q=x&per_page=30"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThat(client.searchRepositories("x")).isEmpty();
    }

    @Test
    void primaryRateLimitReportsSecondsUntilReset() {
        GitHubClient client = client("");
        HttpHeaders headers = new HttpHeaders();
        headers.add("x-ratelimit-remaining", "0");
        headers.add("x-ratelimit-reset", String.valueOf(NOW.getEpochSecond() + 42));
        server.expect(requestTo(BASE + "?q=x&per_page=30"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).headers(headers));

        assertThatThrownBy(() -> client.searchRepositories("x"))
                .isInstanceOf(GitHubRateLimitException.class)
                .extracting("retryAfterSeconds").isEqualTo(42L);
    }

    @Test
    void secondaryRateLimitUsesRetryAfter() {
        GitHubClient client = client("");
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.RETRY_AFTER, "30");
        server.expect(requestTo(BASE + "?q=x&per_page=30"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).headers(headers));

        assertThatThrownBy(() -> client.searchRepositories("x"))
                .isInstanceOf(GitHubRateLimitException.class)
                .extracting("retryAfterSeconds").isEqualTo(30L);
    }

    @Test
    void forbiddenWithoutRateLimitHeadersIsApiError() {
        GitHubClient client = client("");
        server.expect(requestTo(BASE + "?q=x&per_page=30"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> client.searchRepositories("x"))
                .isInstanceOf(GitHubApiException.class);
    }

    @Test
    void serverErrorIsApiError() {
        GitHubClient client = client("");
        server.expect(requestTo(BASE + "?q=x&per_page=30"))
                .andRespond(withServerError());

        assertThatThrownBy(() -> client.searchRepositories("x"))
                .isInstanceOf(GitHubApiException.class);
    }

    private static final String README = "https://api.github.com/repos/acme/tool/readme";

    @Test
    void fetchesRawReadme() {
        GitHubClient client = client("");
        server.expect(requestTo(README))
                .andExpect(header(HttpHeaders.ACCEPT, "application/vnd.github.raw+json"))
                .andRespond(withSuccess("# Tool\n\nParses things.", MediaType.TEXT_PLAIN));

        assertThat(client.fetchReadme("acme", "tool")).contains("# Tool\n\nParses things.");
        server.verify();
    }

    @Test
    void missingOrEmptyReadmeIsEmpty() {
        GitHubClient client = client("");
        server.expect(requestTo(README)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(README)).andRespond(withSuccess("  \n", MediaType.TEXT_PLAIN));

        assertThat(client.fetchReadme("acme", "tool")).isEmpty();
        assertThat(client.fetchReadme("acme", "tool")).isEmpty();
        server.verify();
    }

    @Test
    void readmeRequestEncodesPathSegments() {
        GitHubClient client = client("");
        server.expect(requestTo("https://api.github.com/repos/a%20b/c%2Fd/readme"))
                .andRespond(withSuccess("x", MediaType.TEXT_PLAIN));

        assertThat(client.fetchReadme("a b", "c/d")).contains("x");
        server.verify();
    }

    @Test
    void readmeRateLimitAndServerErrorsAreReported() {
        GitHubClient client = client("");
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.RETRY_AFTER, "7");
        server.expect(requestTo(README)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).headers(headers));
        server.expect(requestTo(README)).andRespond(withServerError());

        assertThatThrownBy(() -> client.fetchReadme("acme", "tool"))
                .isInstanceOf(GitHubRateLimitException.class)
                .extracting("retryAfterSeconds").isEqualTo(7L);
        assertThatThrownBy(() -> client.fetchReadme("acme", "tool"))
                .isInstanceOf(GitHubApiException.class);
    }
}
