package com.reposense.backend.assistant;

import java.util.List;

/** Turns text into vectors whose cosine similarity reflects similarity of meaning. */
public interface EmbeddingClient {

    /** Documents and search queries are embedded slightly differently for better retrieval. */
    enum InputType { DOCUMENT, QUERY }

    /** One vector per text, in the same order. */
    List<float[]> embed(List<String> texts, InputType type);

    default float[] embedQuery(String text) {
        return embed(List.of(text), InputType.QUERY).getFirst();
    }

    /**
     * Cosine similarity below which a chunk is too weak to use as a source. Each model spreads its
     * scores differently, so the threshold belongs to the model.
     */
    default double minSimilarity() {
        return 0.3;
    }

    /** False when no API key is set: the assistant is then switched off. */
    boolean isConfigured();
}
