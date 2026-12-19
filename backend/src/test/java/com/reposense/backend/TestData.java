package com.reposense.backend;

import com.reposense.backend.dto.GitHubItemDTO;
import com.reposense.backend.dto.OwnerDTO;
import com.reposense.backend.model.RepositoryEntity;

import java.time.Instant;

public final class TestData {

    public static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    /** Postgres 16 with the pgvector extension, which the V6 migration needs. */
    public static final org.testcontainers.utility.DockerImageName POSTGRES_IMAGE =
            org.testcontainers.utility.DockerImageName.parse("pgvector/pgvector:pg16")
                    .asCompatibleSubstituteFor("postgres");

    private TestData() {
    }

    public static GitHubItemDTO item(String owner, String name, int stars) {
        OwnerDTO ownerDto = new OwnerDTO();
        ownerDto.setLogin(owner);
        GitHubItemDTO item = new GitHubItemDTO();
        item.setOwner(ownerDto);
        item.setName(name);
        item.setDescription("A library called " + name);
        item.setLanguage("Java");
        item.setStars(stars);
        item.setForks(stars / 10);
        item.setHtmlUrl("https://github.com/" + owner + "/" + name);
        item.setPushedAt(NOW.minusSeconds(86_400));
        return item;
    }

    public static RepositoryEntity entity(Long id, String owner, String name, Instant lastSyncedAt) {
        return RepositoryEntity.builder()
                .id(id)
                .owner(owner)
                .repoName(name)
                .stars(10)
                .score(1.0)
                .lastSyncedAt(lastSyncedAt)
                .build();
    }
}
