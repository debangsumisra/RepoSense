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

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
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
}
