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

            Flyway.configure().dataSource(dataSource).load().migrate();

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
}
