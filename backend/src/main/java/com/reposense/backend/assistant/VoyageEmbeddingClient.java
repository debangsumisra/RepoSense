package com.reposense.backend.assistant;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Embeddings from the Voyage AI API (https://docs.voyageai.com/reference/embeddings-api). */
@Slf4j
@Component
@Conditional(AssistantProvider.Anthropic.class)
public class VoyageEmbeddingClient implements EmbeddingClient {

    /** Keeps each request far below Voyage's per-request item and token limits. */
    static final int BATCH_SIZE = 64;

    private final RestClient restClient;
    private final boolean configured;
    private final String model;
    private final int dimensions;

    public VoyageEmbeddingClient(
            RestClient.Builder builder,
            @Value("${reposense.assistant.embedding.api-url:https://api.voyageai.com}") String apiUrl,
            @Value("${reposense.assistant.embedding.api-key:}") String apiKey,
            @Value("${reposense.assistant.embedding.model:voyage-4}") String model,
            @Value("${reposense.assistant.embedding.dimensions:1024}") int dimensions) {

        builder.baseUrl(apiUrl);
        this.configured = StringUtils.hasText(apiKey);
        if (configured) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
        } else {
            log.warn("VOYAGE_API_KEY is not set: the README assistant is disabled");
        }
        this.restClient = builder.build();
        this.model = model;
        this.dimensions = dimensions;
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
        Response response;
        try {
            response = restClient.post()
                    .uri("/v1/embeddings")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new Request(texts, model, type.name().toLowerCase(Locale.ROOT), dimensions))
                    .retrieve()
                    .onStatus(status -> status.isError(), (request, res) -> {
                        throw new AssistantException("Embedding request failed: " + res.getStatusCode());
                    })
                    .body(Response.class);
        } catch (RestClientException e) {
            throw new AssistantException("Embedding request failed", e);
        }

        if (response == null || response.data() == null || response.data().size() != texts.size()) {
            throw new AssistantException("Embedding response did not contain one vector per input");
        }
        return response.data().stream()
                .sorted(Comparator.comparingInt(Item::index))
                .map(item -> {
                    if (item.embedding() == null || item.embedding().length != dimensions) {
                        throw new AssistantException("Embedding has the wrong dimension (expected " + dimensions + ")");
                    }
                    return item.embedding();
                })
                .toList();
    }

    record Request(List<String> input, String model,
                   @JsonProperty("input_type") String inputType,
                   @JsonProperty("output_dimension") int outputDimension) {
    }

    record Response(List<Item> data) {
    }

    record Item(int index, float[] embedding) {
    }
}
