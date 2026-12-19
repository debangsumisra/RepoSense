package com.reposense.backend.assistant;

import java.io.Serializable;
import java.util.List;

/**
 * The assistant's reply: the answer text, which cites sources as [number], and the
 * repositories behind those numbers. {@code cited} says whether the answer refers to it.
 */
public record AssistantAnswer(String answer, List<SourceLink> sources) implements Serializable {

    public record SourceLink(int number, String repository, String url, Integer stars,
                             double similarity, boolean cited, String excerpt) implements Serializable {
    }
}
