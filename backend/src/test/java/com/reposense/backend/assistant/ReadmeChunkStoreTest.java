package com.reposense.backend.assistant;

import com.reposense.backend.TestData;
import com.reposense.backend.client.GitHubClient;
import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.repository.RepositoryRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** pgvector storage and nearest-neighbour search against a real Postgres. */
@SpringBootTest(properties = "reposense.assistant.indexer.enabled=false")
@Testcontainers(disabledWithoutDocker = true)
class ReadmeChunkStoreTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(TestData.POSTGRES_IMAGE);

    @MockitoBean
    private GitHubClient gitHubClient;

    @Autowired
    private ReadmeChunkStore store;

    @Autowired
    private RepositoryRepo repositoryRepo;

    @BeforeEach
    void reset() {
        repositoryRepo.deleteAll();
    }

    /** A unit vector along one axis; vectors on different axes are unrelated (similarity 0). */
    static float[] axis(int axis) {
        float[] vector = new float[1024];
        vector[axis] = 1f;
        return vector;
    }

    static float[] between(int a, int b) {
        float[] vector = new float[1024];
        vector[a] = 0.9f;
        vector[b] = 0.1f;
        return vector;
    }

    private RepositoryEntity repo(String name, double score, Instant pushedAt) {
        return repositoryRepo.save(RepositoryEntity.builder()
                .owner("acme").repoName(name).htmlUrl("https://github.com/acme/" + name)
                .stars(10).score(score).pushedAt(pushedAt).build());
    }

    @Test
    void findsTheNearestChunksFirst() {
        RepositoryEntity parser = repo("parser", 1, null);
        RepositoryEntity http = repo("http", 1, null);
        store.replaceChunks(parser.getId(), List.of("parses json", "parses yaml"), List.of(axis(0), axis(1)), Instant.now());
        store.replaceChunks(http.getId(), List.of("http client"), List.of(axis(2)), Instant.now());

        List<ReadmeChunkStore.ChunkMatch> matches = store.search(between(2, 0), 2);

        assertThat(matches).extracting(ReadmeChunkStore.ChunkMatch::content).containsExactly("http client", "parses json");
        assertThat(matches.getFirst().fullName()).isEqualTo("acme/http");
        assertThat(matches.getFirst().htmlUrl()).isEqualTo("https://github.com/acme/http");
        assertThat(matches.getFirst().similarity()).isGreaterThan(matches.get(1).similarity());
        assertThat(matches.get(1).similarity()).isBetween(0.0, 1.0);
    }

    @Test
    void reindexingReplacesOldChunksAndRecordsTheTime() {
        RepositoryEntity repo = repo("tool", 1, null);
        store.replaceChunks(repo.getId(), List.of("a", "b", "c"), List.of(axis(0), axis(1), axis(2)), Instant.now());
        Instant later = Instant.parse("2030-01-01T00:00:00Z");

        store.replaceChunks(repo.getId(), List.of("new"), List.of(axis(3)), later);

        assertThat(store.countChunks()).isEqualTo(1);
        assertThat(store.search(axis(3), 5)).extracting(ReadmeChunkStore.ChunkMatch::content).containsExactly("new");
        assertThat(repositoryRepo.findById(repo.getId()).orElseThrow().getReadmeIndexedAt()).isEqualTo(later);
    }

    @Test
    void aRepositoryWithoutReadmeIsMarkedIndexedWithNoChunks() {
        RepositoryEntity repo = repo("empty", 1, null);

        store.replaceChunks(repo.getId(), List.of(), List.of(), Instant.now());

        assertThat(store.countChunks()).isZero();
        assertThat(store.findPending(10)).isEmpty();
    }

    @Test
    void pendingIsUnindexedOrPushedSinceIndexingMostPopularFirst() {
        Instant indexedAt = Instant.parse("2026-01-01T00:00:00Z");
        RepositoryEntity low = repo("low", 1, null);
        RepositoryEntity high = repo("high", 50, null);
        RepositoryEntity fresh = repo("fresh", 30, indexedAt.minusSeconds(60));
        RepositoryEntity pushedAgain = repo("pushed", 20, indexedAt.plusSeconds(60));
        store.replaceChunks(fresh.getId(), List.of(), List.of(), indexedAt);
        store.replaceChunks(pushedAgain.getId(), List.of(), List.of(), indexedAt);

        assertThat(store.findPending(10)).extracting(ReadmeChunkStore.PendingRepository::name)
                .containsExactly("high", "pushed", "low");
        assertThat(store.findPending(1)).extracting(ReadmeChunkStore.PendingRepository::id)
                .containsExactly(high.getId());
        assertThat(low.getId()).isNotNull();
    }

    @Test
    void savingTheEntityDoesNotOverwriteTheIndexTime() {
        RepositoryEntity repo = repo("tool", 1, null);
        RepositoryEntity staleCopy = repositoryRepo.findById(repo.getId()).orElseThrow();
        Instant indexedAt = Instant.parse("2026-06-01T00:00:00Z");
        store.replaceChunks(repo.getId(), List.of(), List.of(), indexedAt);

        staleCopy.setStars(999);
        repositoryRepo.save(staleCopy);  // what a concurrent GitHub refresh does

        RepositoryEntity reloaded = repositoryRepo.findById(repo.getId()).orElseThrow();
        assertThat(reloaded.getStars()).isEqualTo(999);
        assertThat(reloaded.getReadmeIndexedAt()).isEqualTo(indexedAt);
    }

    @Test
    void deletingARepositoryDeletesItsChunks() {
        RepositoryEntity repo = repo("tool", 1, null);
        store.replaceChunks(repo.getId(), List.of("a"), List.of(axis(0)), Instant.now());

        repositoryRepo.deleteById(repo.getId());

        assertThat(store.countChunks()).isZero();
    }

    @Test
    void rejectsMismatchedInputs() {
        // @Repository translates exceptions, so the argument check arrives wrapped.
        assertThatThrownBy(() -> store.replaceChunks(1L, List.of("a"), List.of(), Instant.now()))
                .hasRootCauseInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exactly one embedding");
        assertThatThrownBy(() -> ReadmeChunkStore.toVectorLiteral(new float[]{Float.NaN}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ReadmeChunkStore.toVectorLiteral(new float[]{1f, -0.5f})).isEqualTo("[1.0,-0.5]");
    }
}
