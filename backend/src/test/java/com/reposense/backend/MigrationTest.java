package com.reposense.backend;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Replays the upgrade the production database goes through: rows that already exist under
 * the old IDENTITY id, then the switch to a sequence. New ids must not collide.
 */
@Testcontainers(disabledWithoutDocker = true)
class MigrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void sequenceContinuesAfterExistingIds() throws SQLException {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());

        Flyway.configure().dataSource(dataSource).target("3").load().migrate();

        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {

            // Rows inserted while ids still came from the identity column.
            statement.execute("INSERT INTO repositories (owner, repo_name) VALUES ('a', 'one'), ('a', 'two')");
            statement.execute("INSERT INTO repositories (id, owner, repo_name) VALUES (137, 'a', 'three')");

            Flyway.configure().dataSource(dataSource).target("4").load().migrate();

            try (ResultSet next = statement.executeQuery("SELECT nextval('repositories_seq')")) {
                next.next();
                assertThat(next.getLong(1)).isEqualTo(138);
            }
            try (ResultSet increment = statement.executeQuery(
                    "SELECT increment_by FROM pg_sequences WHERE sequencename = 'repositories_seq'")) {
                increment.next();
                assertThat(increment.getLong(1)).isEqualTo(50);
            }
            try (ResultSet identity = statement.executeQuery(
                    "SELECT is_identity FROM information_schema.columns "
                            + "WHERE table_name = 'repositories' AND column_name = 'id'")) {
                identity.next();
                assertThat(identity.getString(1)).isEqualTo("NO");
            }
        }
    }

    @Test
    void legacyScoresAreRecomputedOnTheNewScale() throws SQLException {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        dataSource.setCurrentSchema("rescore");

        Flyway flyway4 = Flyway.configure().dataSource(dataSource).schemas("rescore").target("4").load();
        flyway4.migrate();

        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {

            // Old formula: stars * 0.7 (+1000 for Java); never synced since the new columns.
            statement.execute("INSERT INTO repositories (id, owner, repo_name, stars, language, score) "
                    + "VALUES (1, 'a', 'old', 99999, 'Java', 70999.3)");
            // Already on the new scale: must not change.
            statement.execute("INSERT INTO repositories (id, owner, repo_name, stars, forks, score, last_synced_at) "
                    + "VALUES (2, 'a', 'new', 9, 9, 42.5, now())");

            Flyway.configure().dataSource(dataSource).schemas("rescore").load().migrate();

            try (ResultSet rows = statement.executeQuery("SELECT id, score FROM repositories ORDER BY id")) {
                rows.next();
                double expected = com.reposense.backend.service.ScoreCalculator.calculate(99999, 0, null, java.time.Instant.now());
                assertThat(rows.getDouble("score")).isEqualTo(expected).isEqualTo(50.0);
                rows.next();
                assertThat(rows.getDouble("score")).isEqualTo(42.5);
            }
        }
    }
}
