package com.reposense.backend.exception;

import lombok.Getter;

/** GitHub refused the request because the API rate limit was hit. */
@Getter
public class GitHubRateLimitException extends RuntimeException {

    /** Seconds until the limit resets, or null when GitHub did not say. */
    private final Long retryAfterSeconds;

    public GitHubRateLimitException(Long retryAfterSeconds) {
        super("GitHub API rate limit exceeded");
        this.retryAfterSeconds = retryAfterSeconds;
    }
}
