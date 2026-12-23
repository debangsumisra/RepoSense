package com.reposense.backend.assistant;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.errors.AnthropicException;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.MessageCreateParams;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Answers with Claude through the Anthropic Java SDK. Uses the beta endpoint for
 * server-side refusal fallbacks: if a safety classifier declines the request, the API
 * retries it on a fallback model instead of returning nothing.
 */
@Slf4j
@Component
@Conditional(AssistantProvider.Anthropic.class)
public class ClaudeAnswerGenerator implements AnswerGenerator {

    static final String DECLINED = "Sorry, I can't help with that question.";

    private final AnthropicClient client;
    private final String model;
    private final long maxTokens;
    private final BetaOutputConfig.Effort effort;

    public ClaudeAnswerGenerator(
            @Value("${reposense.assistant.claude.api-key:}") String apiKey,
            @Value("${reposense.assistant.claude.base-url:https://api.anthropic.com}") String baseUrl,
            @Value("${reposense.assistant.claude.model:claude-opus-5-5}") String model,
            @Value("${reposense.assistant.claude.max-tokens:8000}") long maxTokens,
            @Value("${reposense.assistant.claude.effort:medium}") String effort,
            @Value("${reposense.assistant.claude.timeout:60s}") Duration timeout) {

        if (StringUtils.hasText(apiKey)) {
            this.client = AnthropicOkHttpClient.builder()
                    .apiKey(apiKey)
                    .baseUrl(baseUrl)
                    .timeout(timeout)
                    .build();
        } else {
            log.warn("ANTHROPIC_API_KEY is not set: the README assistant is disabled");
            this.client = null;
        }
        this.model = model;
        this.maxTokens = maxTokens;
        this.effort = BetaOutputConfig.Effort.of(effort.toLowerCase(Locale.ROOT));
    }

    @Override
    public boolean isConfigured() {
        return client != null;
    }

    @Override
    public String answer(String question, List<Source> sources) {
        if (client == null) {
            throw new AssistantNotConfiguredException();
        }
        MessageCreateParams params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(maxTokens)
                .system(AnswerPrompt.SYSTEM)
                .addUserMessage(AnswerPrompt.userMessage(question, sources))
                // Opus 5.5 always thinks adaptively; effort sets how much (its default is medium).
                .outputConfig(BetaOutputConfig.builder().effort(effort).build())
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .fallbacksDefault()
                .build();

        BetaMessage response;
        try {
            response = client.beta().messages().create(params);
        } catch (AnthropicException e) {
            throw new AssistantException("Claude request failed: " + e.getMessage(), e);
        }

        BetaStopReason stop = response.stopReason().orElse(null);
        if (BetaStopReason.REFUSAL.equals(stop)) {
            return DECLINED;
        }
        String text = response.content().stream()
                .flatMap(block -> block.text().stream())
                .map(textBlock -> textBlock.text())
                .collect(Collectors.joining())
                .strip();
        if (text.isEmpty()) {
            throw new AssistantException("Claude returned no text (stop reason " + stop + ")");
        }
        if (BetaStopReason.MAX_TOKENS.equals(stop)) {
            log.warn("Assistant answer hit max_tokens ({}); returning it truncated", maxTokens);
            text += " …";
        }
        return text;
    }

    @PreDestroy
    void close() {
        if (client != null) {
            client.close();
        }
    }
}
