package com.reposense.backend.service;

/** The layer that answered a search. */
public enum SearchSource {
    CACHE,
    DATABASE,
    GITHUB;

    public String label() {
        return name().toLowerCase();
    }
}
