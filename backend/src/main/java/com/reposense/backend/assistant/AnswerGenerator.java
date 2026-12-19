package com.reposense.backend.assistant;

import java.util.List;

/** Writes an answer to a question using only the given numbered README excerpts. */
public interface AnswerGenerator {

    /** A numbered README excerpt shown to the model; the answer cites it as [number]. */
    record Source(int number, String repository, String url, String content) {
    }

    String answer(String question, List<Source> sources);

    boolean isConfigured();
}
