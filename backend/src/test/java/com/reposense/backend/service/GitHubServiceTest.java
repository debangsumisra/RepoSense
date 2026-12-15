package com.reposense.backend.service;

import com.reposense.backend.client.GitHubClient;
import com.reposense.backend.dto.GitHubItemDTO;
import com.reposense.backend.model.RepositoryEntity;
import com.reposense.backend.repository.RepositoryRepo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;

import static com.reposense.backend.TestData.NOW;
import static com.reposense.backend.TestData.entity;
import static com.reposense.backend.TestData.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GitHubServiceTest {

    @Mock
    private GitHubClient gitHubClient;

    @Mock
    private RepositoryRepo repositoryRepo;

    private GitHubService service;

    @BeforeEach
    void setUp() {
        service = new GitHubService(gitHubClient, repositoryRepo, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    @SuppressWarnings("unchecked")
    void insertsNewAndRefreshesExistingRepositoriesInOneBatch() {
        RepositoryEntity existing = entity(7L, "facebook", "react", NOW.minusSeconds(999_999));
        when(gitHubClient.searchRepositories("react")).thenReturn(List.of(
                item("facebook", "react", 230_000),
                item("vercel", "next.js", 125_000)));
        when(repositoryRepo.findByOwnerIn(anyCollection())).thenReturn(List.of(existing));
        when(repositoryRepo.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));

        List<RepositoryEntity> result = service.fetchAndSave("react");

        // One lookup for the whole batch, not one per repository.
        ArgumentCaptor<Collection<String>> owners = ArgumentCaptor.forClass(Collection.class);
        verify(repositoryRepo, times(1)).findByOwnerIn(owners.capture());
        assertThat(owners.getValue()).containsExactlyInAnyOrder("facebook", "vercel");

        assertThat(result).hasSize(2);

        RepositoryEntity react = result.get(0);
        assertThat(react).isSameAs(existing);
        assertThat(react.getId()).isEqualTo(7L);
        assertThat(react.getStars()).isEqualTo(230_000);          // refreshed, not stale
        assertThat(react.getLastSyncedAt()).isEqualTo(NOW);

        RepositoryEntity next = result.get(1);
        assertThat(next.getId()).isNull();                        // new row
        assertThat(next.getOwner()).isEqualTo("vercel");
        assertThat(next.getRepoName()).isEqualTo("next.js");
        assertThat(next.getHtmlUrl()).isEqualTo("https://github.com/vercel/next.js");
        assertThat(next.getScore()).isEqualTo(ScoreCalculator.calculate(
                125_000, 12_500, NOW.minusSeconds(86_400), NOW));
    }

    @Test
    void skipsItemsWithoutOwnerAndDuplicates() {
        GitHubItemDTO noOwner = item("x", "broken", 1);
        noOwner.setOwner(null);
        when(gitHubClient.searchRepositories("q")).thenReturn(List.of(
                item("a", "lib", 5), item("a", "lib", 5), noOwner));
        when(repositoryRepo.findByOwnerIn(anyCollection())).thenReturn(List.of());
        when(repositoryRepo.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.fetchAndSave("q")).hasSize(1);
    }

    @Test
    void doesNotTouchDatabaseWhenGitHubReturnsNothing() {
        when(gitHubClient.searchRepositories("nothing")).thenReturn(List.of());

        assertThat(service.fetchAndSave("nothing")).isEmpty();
        verifyNoInteractions(repositoryRepo);
    }

    @Test
    void truncatesOverlongDescription() {
        GitHubItemDTO item = item("a", "long", 1);
        item.setDescription("x".repeat(6000));
        when(gitHubClient.searchRepositories("long")).thenReturn(List.of(item));
        when(repositoryRepo.findByOwnerIn(anyCollection())).thenReturn(List.of());
        when(repositoryRepo.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.fetchAndSave("long").getFirst().getDescription()).hasSize(5000);
        verify(repositoryRepo, never()).save(any());
    }
}
