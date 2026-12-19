package com.reposense.backend.assistant;

import com.reposense.backend.TestData;
import com.reposense.backend.client.GitHubClient;
import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.repository.RepositoryRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The whole pipeline on a real Postgres with pgvector: README fetch, chunking, embedding,
 * storage, retrieval and the hand-off to the answer model. The embedding is a deterministic
 * bag-of-words hash, so texts sharing words are close, without calling Voyage. Claude is mocked.
 */
@SpringBootTest(properties = {
        "reposense.assistant.indexer.enabled=false",
        "reposense.assistant.retrieval.min-similarity=0.2"
})
@Testcontainers(disabledWithoutDocker = true)
class AssistantIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(TestData.POSTGRES_IMAGE);

    /** Words hashed into 1024 buckets: shared words give a high cosine similarity. */
    static class WordHashEmbeddings implements EmbeddingClient {
        @Override
        public List<float[]> embed(List<String> texts, InputType type) {
            return texts.stream().map(WordHashEmbeddings::vector).toList();
        }

        static float[] vector(String text) {
            float[] vector = new float[1024];
            for (String word : text.toLowerCase(Locale.ROOT).split("[^a-z]+")) {
                if (word.length() > 3) {  // skip short, common words
                    vector[Math.floorMod(word.hashCode(), 1024)] += 1f;
                }
            }
            return vector;
        }

        @Override
        public boolean isConfigured() {
            return true;
        }
    }

    @TestConfiguration
    static class FakeEmbeddings {
        @Bean
        @Primary
        EmbeddingClient wordHashEmbeddings() {
            return new WordHashEmbeddings();
        }
    }

    @MockitoBean
    private GitHubClient gitHubClient;

    @MockitoBean
    private AnswerGenerator answerGenerator;

    @Autowired
    private ReadmeIndexer indexer;

    @Autowired
    private AssistantService assistant;

    @Autowired
    private RepositoryRepo repositoryRepo;

    @Autowired
    private ReadmeChunkStore store;

    @Autowired
    private CacheManager cacheManager;

    @BeforeEach
    void seed() {
        repositoryRepo.deleteAll();
        cacheManager.getCacheNames().forEach(name -> cacheManager.getCache(name).clear());
        when(answerGenerator.isConfigured()).thenReturn(true);

        save("acme", "tinyjson", 90);
        save("acme", "kubewatch", 80);
        save("acme", "no-readme", 70);
        when(gitHubClient.fetchReadme("acme", "tinyjson")).thenReturn(Optional.of("""
                # tinyjson
                A small library for parsing and serializing JSON documents with streaming support.
                ## Install
                Add the dependency to your build.
                """));
        when(gitHubClient.fetchReadme("acme", "kubewatch")).thenReturn(Optional.of("""
                # kubewatch
                Watches Kubernetes clusters and sends alerts to Slack when deployments change.
                """));
        when(gitHubClient.fetchReadme("acme", "no-readme")).thenReturn(Optional.empty());
    }

    private void save(String owner, String name, double score) {
        repositoryRepo.save(RepositoryEntity.builder().owner(owner).repoName(name)
                .htmlUrl("https://github.com/" + owner + "/" + name).stars(500).score(score).build());
    }

    @Test
    @SuppressWarnings("unchecked")
    void indexesReadmesThenAnswersFromTheMostRelevantOne() {
        ReadmeIndexer.Report report = indexer.indexPending();

        assertThat(report).isEqualTo(new ReadmeIndexer.Report(2, 1, 3, 0));
        assertThat(store.countChunks()).isEqualTo(3);
        assertThat(store.findPending(10)).isEmpty();  // nothing left, including the repo without README

        when(answerGenerator.answer(anyString(), anyList())).thenReturn("Use acme/tinyjson [1].");

        AssistantAnswer answer = assistant.ask("Which library is good for parsing JSON documents?");

        ArgumentCaptor<List<AnswerGenerator.Source>> sources = ArgumentCaptor.forClass(List.class);
        verify(answerGenerator).answer(eq("Which library is good for parsing JSON documents?"), sources.capture());
        assertThat(sources.getValue()).first().satisfies(source -> {
            assertThat(source.repository()).isEqualTo("acme/tinyjson");
            assertThat(source.content()).contains("parsing and serializing JSON");
        });
        assertThat(sources.getValue()).extracting(AnswerGenerator.Source::repository).doesNotContain("acme/kubewatch");

        assertThat(answer.sources()).first().satisfies(link -> {
            assertThat(link.repository()).isEqualTo("acme/tinyjson");
            assertThat(link.url()).isEqualTo("https://github.com/acme/tinyjson");
            assertThat(link.cited()).isTrue();
        });
    }

    @Test
    void unrelatedQuestionsGetTheNoMatchAnswerWithoutCallingClaude() {
        indexer.indexPending();

        AssistantAnswer answer = assistant.ask("Recipes for sourdough bread baking?");

        assertThat(answer.answer()).isEqualTo(AssistantService.NO_MATCH);
        assertThat(answer.sources()).isEmpty();
        verify(answerGenerator, org.mockito.Mockito.never()).answer(anyString(), anyList());
    }
}
