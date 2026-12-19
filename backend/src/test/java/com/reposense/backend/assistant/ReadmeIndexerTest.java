package com.reposense.backend.assistant;

import com.reposense.backend.client.GitHubClient;
import com.reposense.backend.exception.GitHubApiException;
import com.reposense.backend.exception.GitHubRateLimitException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReadmeIndexerTest {

    private static final Instant NOW = Instant.parse("2026-03-01T00:00:00Z");

    private final GitHubClient gitHub = mock(GitHubClient.class);
    private final EmbeddingClient embeddings = mock(EmbeddingClient.class);
    private final ReadmeChunkStore store = mock(ReadmeChunkStore.class);

    private ReadmeIndexer indexer(boolean enabled) {
        return new ReadmeIndexer(gitHub, embeddings, store, Clock.fixed(NOW, ZoneOffset.UTC),
                enabled, 10, 1500, 20);
    }

    private static ReadmeChunkStore.PendingRepository pending(long id, String name) {
        return new ReadmeChunkStore.PendingRepository(id, "acme", name);
    }

    @Test
    @SuppressWarnings("unchecked")
    void embedsEachReadmeAndStoresItsChunks() {
        when(store.findPending(10)).thenReturn(List.of(pending(1, "parser")));
        when(gitHub.fetchReadme("acme", "parser")).thenReturn(Optional.of("# Parser\nParses JSON.\n## Usage\nparse()"));
        when(embeddings.embed(anyList(), eq(EmbeddingClient.InputType.DOCUMENT)))
                .thenReturn(List.of(new float[]{1}, new float[]{2}));

        ReadmeIndexer.Report report = indexer(true).indexPending();

        assertThat(report).isEqualTo(new ReadmeIndexer.Report(1, 0, 2, 0));
        ArgumentCaptor<List<String>> chunks = ArgumentCaptor.forClass(List.class);
        verify(store).replaceChunks(eq(1L), chunks.capture(), anyList(), eq(NOW));
        assertThat(chunks.getValue()).containsExactly(
                "Repository: acme/parser\nSection: Parser\n\nParses JSON.",
                "Repository: acme/parser\nSection: Usage\n\nparse()");
    }

    @Test
    void repositoriesWithoutReadmeAreMarkedSoTheyAreNotFetchedAgain() {
        when(store.findPending(10)).thenReturn(List.of(pending(1, "a"), pending(2, "b")));
        when(gitHub.fetchReadme("acme", "a")).thenReturn(Optional.empty());
        when(gitHub.fetchReadme("acme", "b")).thenReturn(Optional.of("<!-- nothing but a comment -->"));

        ReadmeIndexer.Report report = indexer(true).indexPending();

        assertThat(report).isEqualTo(new ReadmeIndexer.Report(0, 2, 0, 0));
        verify(store).replaceChunks(1L, List.of(), List.of(), NOW);
        verify(store).replaceChunks(2L, List.of(), List.of(), NOW);
        verifyNoInteractions(embeddings);
    }

    @Test
    void gitHubRateLimitStopsTheBatchWithoutMarkingAnything() {
        when(store.findPending(10)).thenReturn(List.of(pending(1, "a"), pending(2, "b")));
        when(gitHub.fetchReadme("acme", "a")).thenThrow(new GitHubRateLimitException(60L));

        ReadmeIndexer.Report report = indexer(true).indexPending();

        assertThat(report).isEqualTo(new ReadmeIndexer.Report(0, 0, 0, 0));
        verify(gitHub, never()).fetchReadme("acme", "b");
        verify(store, never()).replaceChunks(anyLong(), anyList(), anyList(), any());
    }

    @Test
    void otherGitHubErrorsSkipOnlyThatRepository() {
        when(store.findPending(10)).thenReturn(List.of(pending(1, "a"), pending(2, "b")));
        when(gitHub.fetchReadme("acme", "a")).thenThrow(new GitHubApiException("boom"));
        when(gitHub.fetchReadme("acme", "b")).thenReturn(Optional.empty());

        assertThat(indexer(true).indexPending()).isEqualTo(new ReadmeIndexer.Report(0, 1, 0, 1));
        verify(store, never()).replaceChunks(eq(1L), anyList(), anyList(), any());
    }

    @Test
    void embeddingFailureStopsTheBatchAndLeavesTheRepositoryPending() {
        when(store.findPending(10)).thenReturn(List.of(pending(1, "a"), pending(2, "b")));
        when(gitHub.fetchReadme("acme", "a")).thenReturn(Optional.of("Some text"));
        when(embeddings.embed(anyList(), any())).thenThrow(new AssistantException("503"));

        assertThat(indexer(true).indexPending()).isEqualTo(new ReadmeIndexer.Report(0, 0, 0, 1));
        verify(gitHub, never()).fetchReadme("acme", "b");
        verify(store, never()).replaceChunks(anyLong(), anyList(), anyList(), any());
    }

    @Test
    void scheduledRunDoesNothingWhenDisabledOrUnconfigured() {
        when(embeddings.isConfigured()).thenReturn(true);
        indexer(false).scheduledRun();

        when(embeddings.isConfigured()).thenReturn(false);
        indexer(true).scheduledRun();

        verifyNoInteractions(store, gitHub);
    }

    @Test
    void scheduledRunIndexesWhenConfigured() {
        when(embeddings.isConfigured()).thenReturn(true);
        when(store.findPending(10)).thenReturn(List.of());

        indexer(true).scheduledRun();

        verify(store).findPending(10);
    }
}
