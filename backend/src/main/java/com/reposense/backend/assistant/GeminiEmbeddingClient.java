package com.reposense.backend.assistant;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.List;

/**
 * Embeddings from the Gemini API (batchEmbedContents). The model's output is shortened to
 * {@code dimensions} (1024, to match the vector column); such vectors are not unit length, which
 * is fine because the store compares them by cosine distance.
 */
@Slf4j
@Component
@Conditional(AssistantProvider.Gemini.class)
public class GeminiEmbeddingClient implements EmbeddingClient {

    /** Gemini accepts at most 100 texts per batch request. */
    static final int BATCH_SIZE = 64;

    private final RestClient restClient;
    private final boolean configured;
    private final String model;
    private final int dimensions;
    private final double minSimilarity;

    public GeminiEmbeddingClient(
            RestClient.Builder builder,
            @Value("${reposense.assistant.gemini.api-url:https://generativelanguage.googleapis.com}") String apiUrl,
            @Value("${reposense.assistant.gemini.api-key:}") String apiKey,
            @Value("${reposense.assistant.gemini.embedding-model:gemini-embedding-001}") String model,
            @Value("${reposense.assistant.embedding.dimensions:1024}") int dimensions,
            @Value("${reposense.assistant.gemini.min-similarity:0.6}") double minSimilarity) {

        builder.baseUrl(apiUrl);
        this.configured = StringUtils.hasText(apiKey);
        if (configured) {
            builder.defaultHeader("x-goog-api-key", apiKey);
        } else {
            log.warn("GEMINI_API_KEY is not set: the README assistant is disabled");
        }
        this.restClient = builder.build();
        this.model = model;
        this.dimensions = dimensions;
        this.minSimilarity = minSimilarity;
    }

    /**
     * Gemini scores unrelated text higher than Voyage does: in a check on 2026-12-23, matching
     * README/question pairs scored 0.70-0.75 and unrelated pairs 0.41-0.58.
     */
    @Override
    public double minSimilarity() {
        return minSimilarity;
    }

    @Override
    public boolean isConfigured() {
        return configured;
    }

    @Override
    public List<float[]> embed(List<String> texts, InputType type) {
        if (!configured) {
            throw new AssistantNotConfiguredException();
        }
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (int start = 0; start < texts.size(); start += BATCH_SIZE) {
            vectors.addAll(embedBatch(texts.subList(start, Math.min(texts.size(), start + BATCH_SIZE)), type));
        }
        return vectors;
    }

    private List<float[]> embedBatch(List<String> texts, InputType type) {
        String taskType = type == InputType.QUERY ? "RETRIEVAL_QUERY" : "RETRIEVAL_DOCUMENT";
        List<EmbedRequest> requests = texts.stream()
                .map(text -> new EmbedRequest("models/" + model,
                        new Content(List.of(new Part(text))), taskType, dimensions))
                .toList();

        Response response;
        try {
            response = restClient.post()
                    .uri("/v1beta/models/{model}:batchEmbedContents", model)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new Request(requests))
                    .retrieve()
                    .onStatus(status -> status.isError(), (request, res) -> {
                        throw new AssistantException("Embedding request failed: " + res.getStatusCode());
                    })
                    .body(Response.class);
        } catch (RestClientException e) {
            throw new AssistantException("Embedding request failed", e);
        }

        if (response == null || response.embeddings() == null || response.embeddings().size() != texts.size()) {
            throw new AssistantException("Embedding response did not contain one vector per input");
        }
        // Gemini returns the embeddings in the order of the requests.
        return response.embeddings().stream()
                .map(embedding -> {
                    if (embedding == null || embedding.values() == null || embedding.values().length != dimensions) {
                        throw new AssistantException("Embedding has the wrong dimension (expected " + dimensions + ")");
                    }
                    return embedding.values();
                })
                .toList();
    }

    record Request(List<EmbedRequest> requests) {
    }

    record EmbedRequest(String model, Content content, String taskType, int outputDimensionality) {
    }

    record Content(List<Part> parts) {
    }

    record Part(String text) {
    }

    record Response(List<Embedding> embeddings) {
    }

    record Embedding(float[] values) {
    }
}
