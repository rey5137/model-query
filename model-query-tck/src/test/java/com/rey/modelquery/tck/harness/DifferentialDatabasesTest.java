package com.rey.modelquery.tck.harness;

import static com.rey.modelquery.tck.harness.DifferentialDatabaseAssertions.assertReclaimed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class DifferentialDatabasesTest {
    @Test
    @org.junit.jupiter.api.condition.DisabledIfSystemProperty(named = "tck.h2-only", matches = "(?i)true")
    void ac_qa_08_create_failure_after_commit_reclaims_database() throws SQLException {
        var target = TckTarget.postgresql("17");
        var creation = new SQLException("planted failure after successful CREATE DATABASE");
        var database = new AtomicReference<TckDatabase>();
        try {
            assertThatThrownBy(() -> DifferentialDatabases.openContainerDatabase(target, (admin, name) -> {
                database.set(DifferentialDatabases.withDatabaseName(admin, name));
                DifferentialDatabases.createDatabase(admin, name);
                throw creation;
            })).isSameAs(creation).hasNoSuppressedExceptions();
            assertReclaimed(database.get(), "database created before a reported failure");
        } finally {
            dropIfAllocated(database.get());
        }
    }

    @Test
    @org.junit.jupiter.api.condition.DisabledIfSystemProperty(named = "tck.h2-only", matches = "(?i)true")
    void ac_qa_08_create_failure_preserves_cleanup_error() throws SQLException {
        var target = TckTarget.postgresql("17");
        var creation = new SQLException("planted failure after successful CREATE DATABASE");
        var database = new AtomicReference<TckDatabase>();
        var held = new AtomicReference<Connection>();
        try {
            assertThatThrownBy(() -> DifferentialDatabases.openContainerDatabase(target, (admin, name) -> {
                database.set(DifferentialDatabases.withDatabaseName(admin, name));
                DifferentialDatabases.createDatabase(admin, name);
                held.set(database.get().getConnection());
                throw creation;
            })).isSameAs(creation).satisfies(failure -> assertThat(failure.getSuppressed())
                    .singleElement().isInstanceOfSatisfying(SQLException.class,
                            cleanup -> assertThat(cleanup.getSQLState()).isEqualTo("55006")));
        } finally {
            try (var connection = held.get()) {
                // Release the session before the test reclaims the deliberately stranded database.
            } finally {
                dropIfAllocated(database.get());
            }
        }
    }

    @Test
    @org.junit.jupiter.api.condition.DisabledIfSystemProperty(named = "tck.h2-only", matches = "(?i)true")
    void ac_qa_08_close_retries_after_the_last_session_leaves() throws SQLException {
        try (var scratch = DifferentialDatabases.open(TckTarget.postgresql("17"))) {
            try (var connection = scratch.database().getConnection()) {
                assertThatThrownBy(scratch::close).isInstanceOfSatisfying(SQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("55006"));
                assertThat(connection.isValid(1)).isTrue();
            }
            scratch.close();
            assertReclaimed(scratch.database(), "retried PostgreSQL cleanup");
            scratch.close();
        }
    }

    @Test
    void ac_qa_08_h2_scratch_database_is_isolated_and_reclaimed_on_close() throws SQLException {
        var target = TckTarget.h2();
        TckDatabase database;
        try (var scratch = DifferentialDatabases.open(target);
                var other = DifferentialDatabases.open(target)) {
            database = scratch.database();
            try (var connection = database.getConnection(); var statement = connection.createStatement()) {
                statement.execute("create table scratch_marker (id integer)");
                statement.executeUpdate("insert into scratch_marker values (1)");
            }
            assertThat(markerRows(database)).isEqualTo(1);
            assertThatThrownBy(() -> markerRows(other.database())).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> markerRows(TckDatabases.get(target))).isInstanceOf(SQLException.class);
            scratch.close();
            scratch.close();
            assertThatThrownBy(() -> markerRows(database)).isInstanceOf(SQLException.class);
        }
    }

    private static int markerRows(TckDatabase database) throws SQLException {
        try (var connection = database.getConnection(); var statement = connection.createStatement();
                var rows = statement.executeQuery("select count(*) from scratch_marker")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static void dropIfAllocated(TckDatabase database) throws SQLException {
        if (database != null) {
            String url = database.jdbcUrl();
            String name = url.substring(url.lastIndexOf('/') + 1, url.indexOf('?'));
            DifferentialDatabases.dropDatabase(TckDatabases.get(database.target()), name);
        }
    }
}
