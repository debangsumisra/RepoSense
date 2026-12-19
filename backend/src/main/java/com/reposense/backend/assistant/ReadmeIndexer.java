package com.reposense.backend.assistant;

import com.reposense.backend.client.GitHubClient;
import com.reposense.backend.exception.GitHubApiException;
import com.reposense.backend.exception.GitHubRateLimitException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps README embeddings up to date. Every few minutes it takes a small batch of
 * repositories whose README is not indexed yet (or was pushed to since), most popular
 * first, and fetches, chunks, embeds and stores each README. Small batches keep it well
 * inside the GitHub and Voyage rate limits; the backlog drains over successive runs.
 */
@Slf4j
@Service
public class ReadmeIndexer {

    /** Outcome of one batch, for logs and tests. */
    public record Report(int indexed, int withoutReadme, int chunks, int failed) {
    }

    private final GitHubClient gitHubClient;
    private final EmbeddingClient embeddingClient;
    private final ReadmeChunkStore store;
    private final ReadmeChunker chunker;
    private final Clock clock;
    private final boolean enabled;
    private final int batchSize;
    private final ReentrantLock running = new ReentrantLock();

    public ReadmeIndexer(
            GitHubClient gitHubClient,
            EmbeddingClient embeddingClient,
            ReadmeChunkStore store,
            Clock clock,
            @Value("${reposense.assistant.indexer.enabled:true}") boolean enabled,
            @Value("${reposense.assistant.indexer.batch-size:10}") int batchSize,
            @Value("${reposense.assistant.chunk.max-chars:1500}") int maxChunkChars,
            @Value("${reposense.assistant.chunk.max-per-readme:20}") int maxChunksPerReadme) {

        this.gitHubClient = gitHubClient;
        this.embeddingClient = embeddingClient;
        this.store = store;
        this.clock = clock;
        this.enabled = enabled;
        this.batchSize = batchSize;
        this.chunker = new ReadmeChunker(maxChunkChars, maxChunksPerReadme);
    }

    @Scheduled(initialDelayString = "${reposense.assistant.indexer.initial-delay:30s}",
               fixedDelayString = "${reposense.assistant.indexer.interval:5m}")
    public void scheduledRun() {
        if (enabled && embeddingClient.isConfigured()) {
            Report report = indexPending();
            if (report.indexed() + report.withoutReadme() + report.failed() > 0) {
                log.info("README indexing: {}", report);
            }
        }
    }

    /** Indexes up to one batch of pending repositories. Concurrent calls are skipped. */
    public Report indexPending() {
        if (!running.tryLock()) {
            return new Report(0, 0, 0, 0);
        }
        try {
            return indexBatch(store.findPending(batchSize));
        } finally {
            running.unlock();
        }
    }

    private Report indexBatch(List<ReadmeChunkStore.PendingRepository> pending) {
        int indexed = 0, withoutReadme = 0, chunks = 0, failed = 0;

        for (ReadmeChunkStore.PendingRepository repo : pending) {
            Optional<String> readme;
            try {
                readme = gitHubClient.fetchReadme(repo.owner(), repo.name());
            } catch (GitHubRateLimitException e) {
                log.info("README indexing paused: GitHub rate limit reached");
                break;  // the rest of the batch would fail too; retry next run
            } catch (GitHubApiException e) {
                log.warn("Could not fetch README of {}: {}", repo.fullName(), e.getMessage());
                failed++;
                continue;
            }

            List<String> pieces = readme.map(text -> chunker.chunk(repo.fullName(), text)).orElse(List.of());
            if (pieces.isEmpty()) {
                // Mark it so it is not fetched again until the repository is pushed to.
                store.replaceChunks(repo.id(), List.of(), List.of(), clock.instant());
                withoutReadme++;
                continue;
            }

            List<float[]> vectors;
            try {
                vectors = embeddingClient.embed(pieces, EmbeddingClient.InputType.DOCUMENT);
            } catch (AssistantException e) {
                log.warn("README indexing paused: embedding failed for {}: {}", repo.fullName(), e.getMessage());
                failed++;
                break;  // likely an outage or rate limit on the embedding API
            }
            store.replaceChunks(repo.id(), pieces, vectors, clock.instant());
            indexed++;
            chunks += pieces.size();
        }
        return new Report(indexed, withoutReadme, chunks, failed);
    }
}
