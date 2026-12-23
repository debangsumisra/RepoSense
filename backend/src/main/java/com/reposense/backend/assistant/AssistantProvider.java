package com.reposense.backend.assistant;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

import java.util.Locale;

/**
 * Which API pair the assistant uses: Gemini for both embeddings and answers, or Voyage
 * embeddings with Claude answers. Exactly one pair is created as beans, so each interface has
 * one implementation. {@code reposense.assistant.provider} is {@code gemini}, {@code anthropic}
 * or {@code auto} (the default): Gemini when GEMINI_API_KEY is set, otherwise Voyage + Claude.
 *
 * <p>Vectors from different embedding models cannot be compared, so after switching provider
 * the README index has to be rebuilt (empty the readme_chunks table).
 */
public final class AssistantProvider {

    static final String PROPERTY = "reposense.assistant.provider";
    static final String GEMINI_KEY_PROPERTY = "reposense.assistant.gemini.api-key";

    private AssistantProvider() {
    }

    static boolean usesGemini(Environment env) {
        String provider = env.getProperty(PROPERTY, "auto").strip().toLowerCase(Locale.ROOT);
        return switch (provider) {
            case "gemini" -> true;
            case "anthropic" -> false;
            case "auto", "" -> StringUtils.hasText(env.getProperty(GEMINI_KEY_PROPERTY));
            default -> throw new IllegalStateException(
                    PROPERTY + " must be auto, gemini or anthropic, not '" + provider + "'");
        };
    }

    /** Creates the Gemini beans. */
    public static class Gemini implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return usesGemini(context.getEnvironment());
        }
    }

    /** Creates the Voyage and Claude beans. */
    public static class Anthropic implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return !usesGemini(context.getEnvironment());
        }
    }
}
