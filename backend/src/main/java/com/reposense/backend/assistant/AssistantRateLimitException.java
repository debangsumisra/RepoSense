package com.reposense.backend.assistant;

/** Too many questions in the current window; protects the Claude and Voyage budgets. */
public class AssistantRateLimitException extends RuntimeException {

    private final long retryAfterSeconds;

    public AssistantRateLimitException(long retryAfterSeconds) {
        super("Too many assistant questions; retry in " + retryAfterSeconds + " s");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
