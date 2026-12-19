package com.reposense.backend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

/** Scheduling runs the README indexer (see ReadmeIndexer). */
@Configuration
@EnableScheduling
public class AppConfig {

    /** Injected wherever "now" is needed, so tests can control time. */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
