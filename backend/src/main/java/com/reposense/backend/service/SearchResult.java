package com.reposense.backend.service;

import com.reposense.backend.model.RepositoryEntity;

import java.util.List;

/**
 * Search results plus where they came from and how long the search took on the server.
 */
public record SearchResult(
        List<RepositoryEntity> repositories,
        SearchSource source,
        long durationNanos) {

    public double durationMillis() {
        return durationNanos / 1_000_000.0;
    }
}
