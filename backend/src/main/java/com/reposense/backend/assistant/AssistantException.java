package com.reposense.backend.assistant;

/** An upstream AI service (embeddings or Claude) failed or returned something unusable. */
public class AssistantException extends RuntimeException {

    public AssistantException(String message) {
        super(message);
    }

    public AssistantException(String message, Throwable cause) {
        super(message, cause);
    }
}
