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

    /** False when no API key is set: the assistant is then switched off. */
    boolean isConfigured();
}
