package com.rey.modelquery.tck.sql;

import static com.rey.modelquery.tck.sql.SqlSnapshots.HIBERNATE7_DIR;
import static com.rey.modelquery.tck.sql.SqlSnapshots.HIBERNATE7_SNAPSHOT_VERSION;
import static com.rey.modelquery.tck.sql.SqlSnapshots.UPDATE_PROPERTY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqlSnapshotsVersionTest {

    private static final String OTHER_HIBERNATE7_VERSION = "7.4.11.Final";
    private static final String SNAPSHOT_NAME = "query.sql";
    private static final String SHARED_SQL = "select id from customers";
    private static final String VARIANT_SQL = "select name from customers";

    @Test
    void missing_snapshot_advice_depends_on_the_running_version(@TempDir Path directory) {
        Path shared = directory.resolve(SNAPSHOT_NAME);

        assertThatThrownBy(() -> SqlSnapshots.assertMatches(shared, List.of(SHARED_SQL), OTHER_HIBERNATE7_VERSION,
                false)).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("Missing SQL snapshot", "Re-record", HIBERNATE7_SNAPSHOT_VERSION,
                        OTHER_HIBERNATE7_VERSION)
                .hasMessageNotContaining("-D" + UPDATE_PROPERTY + "=true");
        assertThatThrownBy(() -> SqlSnapshots.assertMatches(shared, List.of(SHARED_SQL), HIBERNATE7_SNAPSHOT_VERSION,
                false)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("-D" + UPDATE_PROPERTY + "=true");
    }

    @Test
    void version_guard_reports_both_versions_only_for_unpinned_variant_readers() {
        assertThat(SqlSnapshots.hibernate7VersionMismatch(OTHER_HIBERNATE7_VERSION))
                .contains(HIBERNATE7_DIR + "/", HIBERNATE7_SNAPSHOT_VERSION, OTHER_HIBERNATE7_VERSION);
        assertThat(SqlSnapshots.hibernate7VersionMismatch(HIBERNATE7_SNAPSHOT_VERSION)).isEmpty();
        assertThat(SqlSnapshots.hibernate7VersionMismatch("6.6.58.Final")).isEmpty();
        assertThat(SqlSnapshots.hibernate7VersionMismatch("8.0.0.Final")).contains("8.0.0.Final");
    }

    @Test
    void unpinned_hibernate_compares_the_variant_and_explains_a_difference(@TempDir Path directory)
            throws IOException {
        Path shared = Files.writeString(directory.resolve(SNAPSHOT_NAME), SHARED_SQL);
        Path variant = Files.createDirectory(directory.resolve(HIBERNATE7_DIR)).resolve(SNAPSHOT_NAME);
        Files.writeString(variant, VARIANT_SQL);

        assertThat(SqlSnapshots.assertMatches(shared, List.of(VARIANT_SQL), OTHER_HIBERNATE7_VERSION, false))
                .containsExactly(VARIANT_SQL);
        assertThatThrownBy(() -> SqlSnapshots.assertMatches(shared, List.of(SHARED_SQL), OTHER_HIBERNATE7_VERSION,
                false)).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("SQL differs from snapshot", "- " + VARIANT_SQL, "+ " + SHARED_SQL,
                        HIBERNATE7_SNAPSHOT_VERSION, OTHER_HIBERNATE7_VERSION);
    }

    @Test
    void unpinned_hibernate_cannot_create_a_variant(@TempDir Path directory) throws IOException {
        Path shared = Files.writeString(directory.resolve(SNAPSHOT_NAME), SHARED_SQL);

        assertThatThrownBy(() -> SqlSnapshots.assertMatches(shared, List.of(VARIANT_SQL), OTHER_HIBERNATE7_VERSION,
                true)).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("Cannot update", HIBERNATE7_SNAPSHOT_VERSION, OTHER_HIBERNATE7_VERSION);
        assertThat(directory.resolve(HIBERNATE7_DIR)).doesNotExist();
        assertThat(shared).hasContent(SHARED_SQL);
    }

    @Test
    void unpinned_hibernate_cannot_delete_a_variant(@TempDir Path directory) throws IOException {
        Path shared = Files.writeString(directory.resolve(SNAPSHOT_NAME), SHARED_SQL);
        Path variant = Files.createDirectory(directory.resolve(HIBERNATE7_DIR)).resolve(SNAPSHOT_NAME);
        Files.writeString(variant, VARIANT_SQL);

        assertThatThrownBy(() -> SqlSnapshots.assertMatches(shared, List.of(SHARED_SQL), OTHER_HIBERNATE7_VERSION,
                true)).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("Cannot update", HIBERNATE7_SNAPSHOT_VERSION, OTHER_HIBERNATE7_VERSION);
        assertThat(variant).hasContent(VARIANT_SQL);
        assertThat(shared).hasContent(SHARED_SQL);
    }
}
