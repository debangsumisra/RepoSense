package com.reposense.backend.model;

import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;
import java.time.Instant;

@Entity
@Table(
        name = "repositories",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_repositories_owner_repo_name",
                columnNames = {"owner", "repo_name"}
        )
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RepositoryEntity implements Serializable {

    /** From a sequence in blocks of 50, so inserts can be batched (see V4 migration). */
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "repositories_seq")
    @SequenceGenerator(name = "repositories_seq", sequenceName = "repositories_seq", allocationSize = 50)
    private Long id;

    private String repoName;

    private String owner;

    @Column(length = 5000)
    private String description;

    private Integer stars;

    private Integer forks;

    private String language;

    @Column(length = 500)
    private String htmlUrl;

    private Instant pushedAt;

    private Double score;

    private Instant lastSyncedAt;

    /**
     * When the README was last embedded for the assistant; null if never (see V6 migration).
     * Written only by ReadmeChunkStore, so a GitHub refresh saving a stale copy of this
     * entity can never overwrite it.
     */
    @Column(insertable = false, updatable = false)
    private Instant readmeIndexedAt;
}
