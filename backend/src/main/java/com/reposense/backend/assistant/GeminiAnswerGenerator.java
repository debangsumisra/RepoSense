package com.reposense.backend.assistant;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Answers with a Gemini model through the generateContent REST endpoint. */
@Slf4j
@Component
@Conditional(AssistantProvider.Gemini.class)
public class GeminiAnswerGenerator implements AnswerGenerator {

    static final String DECLINED = "Sorry, I can't help with that question.";

    /** Finish reasons meaning the model or a safety filter declined to answer. */
    private static final Set<String> BLOCKED = Set.of(
            "SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY");

    /** Busy or overloaded: worth one more try before giving up. */
    private static final Set<Integer> RETRYABLE = Set.of(
            HttpStatus.SERVICE_UNAVAILABLE.value(), HttpStatus.INTERNAL_SERVER_ERROR.value());

    private final RestClient restClient;
    private final boolean configured;
    private final String model;
    private final int maxTokens;

    public GeminiAnswerGenerator(
            RestClient.Builder builder,
            @Value("${reposense.assistant.gemini.api-url:https://generativelanguage.googleapis.com}") String apiUrl,
            @Value("${reposense.assistant.gemini.api-key:}") String apiKey,
            @Value("${reposense.assistant.gemini.model:gemini-3.5-flash}") String model,
            @Value("${reposense.assistant.gemini.max-tokens:8000}") int maxTokens) {

        builder.baseUrl(apiUrl);
        this.configured = StringUtils.hasText(apiKey);
        if (configured) {
            builder.defaultHeader("x-goog-api-key", apiKey);
        }
        this.restClient = builder.build();
        this.model = model;
        this.maxTokens = maxTokens;
    }

    @Override
    public boolean isConfigured() {
        return configured;
    }

    @Override
    public String answer(String question, List<Source> sources) {
        if (!configured) {
            throw new AssistantNotConfiguredException();
        }
        Request request = new Request(
                new Content(null, List.of(new Part(AnswerPrompt.SYSTEM, null))),
                List.of(new Content("user", List.of(new Part(AnswerPrompt.userMessage(question, sources), null)))),
                new GenerationConfig(maxTokens));

        Response response = send(request, true);

        if (response.candidates() == null || response.candidates().isEmpty()) {
            // The prompt itself was blocked (promptFeedback.blockReason).
            return DECLINED;
        }
        Candidate candidate = response.candidates().getFirst();
        String finish = candidate.finishReason();
        if (finish != null && BLOCKED.contains(finish)) {
            return DECLINED;
        }
        String text = candidate.content() == null || candidate.content().parts() == null ? "" :
                candidate.content().parts().stream()
                        .filter(part -> !Boolean.TRUE.equals(part.thought()) && part.text() != null)
                        .map(Part::text)
                        .collect(Collectors.joining())
                        .strip();
        if (text.isEmpty()) {
            throw new AssistantException("Gemini returned no text (finish reason " + finish + ")");
        }
        if ("MAX_TOKENS".equals(finish)) {
            log.warn("Assistant answer hit maxOutputTokens ({}); returning it truncated", maxTokens);
            text += " …";
        }
        return text;
    }

    private Response send(Request request, boolean retry) {
        try {
            Response response = restClient.post()
                    .uri("/v1beta/models/{model}:generateContent", model)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(status -> status.isError(), (req, res) -> {
                        throw new GeminiHttpException(res.getStatusCode().value());
                    })
                    .body(Response.class);
            if (response == null) {
                throw new AssistantException("Gemini returned an empty response");
            }
            return response;
        } catch (GeminiHttpException e) {
            if (retry && RETRYABLE.contains(e.status)) {
                log.info("Gemini answered {}; retrying once", e.status);
                return send(request, false);
            }
            throw new AssistantException("Gemini request failed: " + e.status, e);
        } catch (RestClientException e) {
            throw new AssistantException("Gemini request failed", e);
        }
    }

    private static final class GeminiHttpException extends RuntimeException {
        private final int status;

        GeminiHttpException(int status) {
            super("HTTP " + status);
            this.status = status;
        }
    }

    record Request(Content systemInstruction, List<Content> contents, GenerationConfig generationConfig) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Content(String role, List<Part> parts) {
    }

    /** {@code thought} is true for the model's thinking summary, which is never shown. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Part(String text, Boolean thought) {
    }

    record GenerationConfig(int maxOutputTokens) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Response(List<Candidate> candidates) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Candidate(Content content, String finishReason) {
    }
}
