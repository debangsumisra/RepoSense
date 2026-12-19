package com.reposense.backend.assistant;

import com.reposense.backend.config.CacheConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AssistantServiceTest {

    private static final float[] QUERY = {1f};

    private final EmbeddingClient embeddings = mock(EmbeddingClient.class);
    private final ReadmeChunkStore store = mock(ReadmeChunkStore.class);
    private final AnswerGenerator generator = mock(AnswerGenerator.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-03-01T10:00:10Z"));
    private final Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneId.of("UTC"); }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now.get(); }
    };

    private AssistantService service;

    @BeforeEach
    void setUp() {
        when(embeddings.isConfigured()).thenReturn(true);
        when(generator.isConfigured()).thenReturn(true);
        when(embeddings.embedQuery(anyString())).thenReturn(QUERY);
        service = service(3);
    }

    private AssistantService service(int maxPerMinute) {
        return new AssistantService(embeddings, store, generator,
                new ConcurrentMapCacheManager(CacheConfig.ASSISTANT_ANSWERS), clock, meters,
                20, 2, 2, 0.3, maxPerMinute);
    }

    private static ReadmeChunkStore.ChunkMatch match(long repo, String name, int chunk, String text, double similarity) {
        return new ReadmeChunkStore.ChunkMatch(repo, "acme", name, "https://github.com/acme/" + name, 100,
                chunk, "Repository: acme/" + name + "\nSection: S\n\n" + text, similarity);
    }

    @Test
    @SuppressWarnings("unchecked")
    void groupsChunksIntoOneSourcePerRepositoryAndMarksCitations() {
        when(store.search(QUERY, 20)).thenReturn(List.of(
                match(1, "parser", 3, "Streaming mode.", 0.82),
                match(2, "yaml", 0, "Parses YAML.", 0.75),
                match(1, "parser", 0, "Fast JSON parser.", 0.70),
                match(1, "parser", 5, "Third chunk, over the per-source limit.", 0.69),
                match(3, "third", 0, "Over the source limit.", 0.65)));
        when(generator.answer(anyString(), anyList())).thenReturn("Use acme/parser [1]. Not [7].");

        AssistantAnswer answer = service.ask("  Which   library parses JSON? ");

        ArgumentCaptor<List<AnswerGenerator.Source>> sources = ArgumentCaptor.forClass(List.class);
        verify(generator).answer(eq("Which library parses JSON?"), sources.capture());
        assertThat(sources.getValue()).hasSize(2);
        AnswerGenerator.Source first = sources.getValue().getFirst();
        assertThat(first.number()).isEqualTo(1);
        assertThat(first.repository()).isEqualTo("acme/parser");
        // The repository's best chunks, in README order.
        assertThat(first.content()).contains("Fast JSON parser.").contains("Streaming mode.")
                .doesNotContain("Third chunk");
        assertThat(first.content().indexOf("Fast JSON")).isLessThan(first.content().indexOf("Streaming"));
        assertThat(sources.getValue().get(1).repository()).isEqualTo("acme/yaml");

        assertThat(answer.answer()).isEqualTo("Use acme/parser [1]. Not [7].");
        assertThat(answer.sources()).extracting(AssistantAnswer.SourceLink::repository).containsExactly("acme/parser", "acme/yaml");
        assertThat(answer.sources()).extracting(AssistantAnswer.SourceLink::cited).containsExactly(true, false);
        AssistantAnswer.SourceLink link = answer.sources().getFirst();
        assertThat(link.url()).isEqualTo("https://github.com/acme/parser");
        assertThat(link.similarity()).isEqualTo(0.82);
        assertThat(link.excerpt()).isEqualTo("Streaming mode.");
        assertThat(link.stars()).isEqualTo(100);
    }

    @Test
    void weakMatchesAreDroppedAndNothingRelevantSkipsClaude() {
        when(store.search(QUERY, 20)).thenReturn(List.of(match(1, "far", 0, "Unrelated.", 0.12)));

        AssistantAnswer answer = service.ask("how do I bake bread?");

        assertThat(answer.answer()).isEqualTo(AssistantService.NO_MATCH);
        assertThat(answer.sources()).isEmpty();
        verify(generator, never()).answer(anyString(), anyList());
        assertThat(meters.timer(AssistantService.TIMER, "outcome", "no_match").count()).isEqualTo(1);
    }

    @Test
    void repeatedQuestionsAreServedFromCache() {
        when(store.search(QUERY, 20)).thenReturn(List.of(match(1, "p", 0, "x", 0.9)));
        when(generator.answer(anyString(), anyList())).thenReturn("A [1]");

        AssistantAnswer first = service.ask("What is P?");
        AssistantAnswer second = service.ask("  what   is p? ");

        assertThat(second).isEqualTo(first);
        verify(generator, times(1)).answer(anyString(), anyList());
        verify(embeddings, times(1)).embedQuery(anyString());
        assertThat(meters.timer(AssistantService.TIMER, "outcome", "cache").count()).isEqualTo(1);
        assertThat(meters.timer(AssistantService.TIMER, "outcome", "answered").count()).isEqualTo(1);
    }

    @Test
    void failuresAreNotCached() {
        when(store.search(QUERY, 20)).thenReturn(List.of(match(1, "p", 0, "x", 0.9)));
        when(generator.answer(anyString(), anyList()))
                .thenThrow(new AssistantException("down"))
                .thenReturn("Back [1]");

        assertThatThrownBy(() -> service.ask("q")).isInstanceOf(AssistantException.class);
        assertThat(service.ask("q").answer()).isEqualTo("Back [1]");
    }

    @Test
    void rateLimitCountsNewQuestionsPerMinuteButNotCacheHits() {
        when(store.search(QUERY, 20)).thenReturn(List.of());
        service.ask("q1");
        service.ask("q2");
        service.ask("q3");
        service.ask("q1");  // cached: free

        assertThatThrownBy(() -> service.ask("q4"))
                .isInstanceOf(AssistantRateLimitException.class)
                .extracting("retryAfterSeconds").isEqualTo(50L);

        now.set(Instant.parse("2026-03-01T10:01:00Z"));  // next minute
        assertThat(service.ask("q4").answer()).isEqualTo(AssistantService.NO_MATCH);
    }

    @Test
    void disabledWhenEitherKeyIsMissing() {
        when(generator.isConfigured()).thenReturn(false);

        assertThat(service.isEnabled()).isFalse();
        assertThatThrownBy(() -> service.ask("q")).isInstanceOf(AssistantNotConfiguredException.class);
        verifyNoInteractions(store);
        verify(embeddings, never()).embedQuery(any());
    }

    @Test
    void citationsIgnoreNumbersThatAreNotSources() {
        assertThat(AssistantService.citations("See [2] and [1][2], also [0], [9] and [12].", 3))
                .containsExactly(2, 1);
        assertThat(AssistantService.citations("No citations here.", 3)).isEmpty();
    }

    @Test
    void excerptDropsTheHeaderAndCutsAtAWord() {
        assertThat(AssistantService.excerpt("Repository: a/b\nSection: S\n\nShort  text\nhere."))
                .isEqualTo("Short text here.");
        String excerpt = AssistantService.excerpt("Repository: a/b\n\n" + "word ".repeat(100));
        assertThat(excerpt).endsWith("word …").hasSizeLessThanOrEqualTo(282);
    }

    @Test
    void indexedChunkCountComesFromTheStore() {
        when(store.countChunks()).thenReturn(42L);
        assertThat(service.indexedChunks()).isEqualTo(42);
        verify(store, never()).search(any(), anyInt());
    }
}
