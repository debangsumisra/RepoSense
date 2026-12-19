package com.reposense.backend.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Configuration;

/**
 * Enables Spring's cache abstraction, backed by Caffeine. Sizes and TTLs are set by
 * spring.cache.* in application.properties.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    public static final String REPO_SEARCH = "repoSearch";
    public static final String TOP_REPOSITORIES = "topRepositories";
    public static final String RANKED_REPOSITORIES = "rankedRepositories";
    public static final String ASSISTANT_ANSWERS = "assistantAnswers";
}
