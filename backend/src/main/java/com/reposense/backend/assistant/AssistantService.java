package com.reposense.backend.assistant;

import com.reposense.backend.config.CacheConfig;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Retrieval-augmented answers over README chunks:
 * <ol>
 *   <li>embed the question (Gemini, or Voyage),</li>
 *   <li>find the nearest README chunks (pgvector) and drop weak matches,</li>
 *   <li>group them into one numbered source per repository,</li>
 *   <li>have the model (Gemini, or Claude) answer from those sources only, citing them as [n].</li>
 * </ol>
 * When nothing relevant is found, it says so without calling the model. See {@link AssistantProvider}.
 */
@Slf4j
@Service
public class AssistantService {

    static final String NO_MATCH = "I couldn't find a README that answers this yet. "
            + "Try searching for related repositories first: new search results are indexed "
            + "for the assistant within a few minutes.";
    static final String TIMER = "reposense.assistant";

    private static final Pattern CITATION = Pattern.compile("\\[(\\d{1,2})]");
    private static final int EXCERPT_CHARS = 280;

    private final EmbeddingClient embeddingClient;
    private final ReadmeChunkStore store;
    private final AnswerGenerator answerGenerator;
    private final Cache cache;
    private final Clock clock;
    private final MeterRegistry meterRegistry;
    private final int candidateChunks;
    private final int maxSources;
    private final int maxChunksPerSource;
    private final double minSimilarity;
    private final int maxQuestionsPerMinute;

    private long windowStartMinute = -1;
    private int questionsInWindow;

    public AssistantService(
            EmbeddingClient embeddingClient,
            ReadmeChunkStore store,
            AnswerGenerator answerGenerator,
            CacheManager cacheManager,
            Clock clock,
            MeterRegistry meterRegistry,
            @Value("${reposense.assistant.retrieval.candidate-chunks:20}") int candidateChunks,
            @Value("${reposense.assistant.retrieval.max-sources:5}") int maxSources,
            @Value("${reposense.assistant.retrieval.max-chunks-per-source:3}") int maxChunksPerSource,
            // Unset: the embedding model's own threshold (EmbeddingClient.minSimilarity()).
            @Value("${reposense.assistant.retrieval.min-similarity:#{null}}") Double minSimilarity,
            @Value("${reposense.assistant.max-questions-per-minute:20}") int maxQuestionsPerMinute) {

        this.embeddingClient = embeddingClient;
        this.store = store;
        this.answerGenerator = answerGenerator;
        this.cache = Objects.requireNonNull(cacheManager.getCache(CacheConfig.ASSISTANT_ANSWERS),
                "Cache '" + CacheConfig.ASSISTANT_ANSWERS + "' is not configured");
        this.clock = clock;
        this.meterRegistry = meterRegistry;
        this.candidateChunks = candidateChunks;
        this.maxSources = maxSources;
        this.maxChunksPerSource = maxChunksPerSource;
        this.minSimilarity = minSimilarity != null ? minSimilarity : embeddingClient.minSimilarity();
        this.maxQuestionsPerMinute = maxQuestionsPerMinute;
    }

    public boolean isEnabled() {
        return embeddingClient.isConfigured() && answerGenerator.isConfigured();
    }

    public long indexedChunks() {
        return store.countChunks();
    }

    public AssistantAnswer ask(String question) {
        if (!isEnabled()) {
            throw new AssistantNotConfiguredException();
        }
        String normalized = question.strip().replaceAll("\\s+", " ");
        String key = normalized.toLowerCase(Locale.ROOT);

        AssistantAnswer cached = cache.get(key, AssistantAnswer.class);
        if (cached != null) {
            record("cache", 0);
            return cached;
        }

        checkRateLimit();
        long start = System.nanoTime();
        AssistantAnswer answer = answer(normalized);
        record(answer.sources().isEmpty() ? "no_match" : "answered", System.nanoTime() - start);
        cache.put(key, answer);
        return answer;
    }

    private AssistantAnswer answer(String question) {
        float[] query = embeddingClient.embedQuery(question);
        List<ReadmeChunkStore.ChunkMatch> matches = store.search(query, candidateChunks).stream()
                .filter(match -> match.similarity() >= minSimilarity)
                .toList();
        if (matches.isEmpty()) {
            return new AssistantAnswer(NO_MATCH, List.of());
        }

        List<List<ReadmeChunkStore.ChunkMatch>> groups = groupByRepository(matches);
        List<AnswerGenerator.Source> sources = new ArrayList<>(groups.size());
        for (int i = 0; i < groups.size(); i++) {
            List<ReadmeChunkStore.ChunkMatch> group = groups.get(i);
            ReadmeChunkStore.ChunkMatch best = group.getFirst();
            String content = String.join("\n\n[…]\n\n", group.stream()
                    .sorted((a, b) -> Integer.compare(a.chunkIndex(), b.chunkIndex()))  // README order
                    .map(ReadmeChunkStore.ChunkMatch::content)
                    .toList());
            sources.add(new AnswerGenerator.Source(i + 1, best.fullName(), best.htmlUrl(), content));
        }

        String text = answerGenerator.answer(question, sources);
        Set<Integer> cited = citations(text, sources.size());

        List<AssistantAnswer.SourceLink> links = new ArrayList<>(groups.size());
        for (int i = 0; i < groups.size(); i++) {
            ReadmeChunkStore.ChunkMatch best = groups.get(i).getFirst();
            links.add(new AssistantAnswer.SourceLink(i + 1, best.fullName(), best.htmlUrl(), best.stars(),
                    Math.round(best.similarity() * 1000) / 1000.0, cited.contains(i + 1), excerpt(best.content())));
        }
        return new AssistantAnswer(text, links);
    }

    /** Groups chunks by repository, best repository first, keeping each repository's best chunks. */
    private List<List<ReadmeChunkStore.ChunkMatch>> groupByRepository(List<ReadmeChunkStore.ChunkMatch> matches) {
        Map<Long, List<ReadmeChunkStore.ChunkMatch>> groups = new LinkedHashMap<>();
        for (ReadmeChunkStore.ChunkMatch match : matches) {  // already sorted by similarity
            List<ReadmeChunkStore.ChunkMatch> group = groups.get(match.repositoryId());
            if (group == null) {
                if (groups.size() == maxSources) {
                    continue;
                }
                group = new ArrayList<>();
                groups.put(match.repositoryId(), group);
            }
            if (group.size() < maxChunksPerSource) {
                group.add(match);
            }
        }
        return new ArrayList<>(groups.values());
    }

    /** Source numbers the answer cites, ignoring numbers that are not real sources. */
    static Set<Integer> citations(String answer, int sourceCount) {
        Set<Integer> cited = new LinkedHashSet<>();
        Matcher matcher = CITATION.matcher(answer);
        while (matcher.find()) {
            int number = Integer.parseInt(matcher.group(1));
            if (number >= 1 && number <= sourceCount) {
                cited.add(number);
            }
        }
        return cited;
    }

    /** The chunk text without its "Repository/Section" header, cut at a word boundary. */
    static String excerpt(String chunk) {
        int body = chunk.indexOf("\n\n");
        String text = (body >= 0 ? chunk.substring(body + 2) : chunk).replaceAll("\\s+", " ").strip();
        if (text.length() <= EXCERPT_CHARS) {
            return text;
        }
        int cut = text.lastIndexOf(' ', EXCERPT_CHARS);
        return text.substring(0, cut > EXCERPT_CHARS / 2 ? cut : EXCERPT_CHARS) + " …";
    }

    /** A fixed one-minute window across all callers: simple, and cannot be dodged by changing IP. */
    private synchronized void checkRateLimit() {
        long nowMillis = clock.millis();
        long minute = nowMillis / 60_000;
        if (minute != windowStartMinute) {
            windowStartMinute = minute;
            questionsInWindow = 0;
        }
        if (questionsInWindow >= maxQuestionsPerMinute) {
            long retryAfter = Math.max(1, (minute + 1) * 60 - nowMillis / 1000);
            throw new AssistantRateLimitException(retryAfter);
        }
        questionsInWindow++;
    }

    private void record(String outcome, long nanos) {
        Timer.builder(TIMER)
                .description("Assistant answer latency by outcome")
                .tag("outcome", outcome)
                .publishPercentiles(0.5, 0.95)
                .register(meterRegistry)
                .record(nanos, TimeUnit.NANOSECONDS);
        log.debug("Assistant question answered: {} in {} ms", outcome, nanos / 1_000_000.0);
    }
}
