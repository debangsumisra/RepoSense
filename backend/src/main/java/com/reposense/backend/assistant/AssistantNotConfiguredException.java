package com.reposense.backend.assistant;

/** The assistant is switched off because its API keys are not set. */
public class AssistantNotConfiguredException extends RuntimeException {

    public AssistantNotConfiguredException() {
        super("The assistant is not configured: set GEMINI_API_KEY, or VOYAGE_API_KEY and ANTHROPIC_API_KEY");
    }
}
