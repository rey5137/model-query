package com.rey.modelquery.tck.harness;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class DifferentialDatabasesTest {
    @Test
    void ac_exe_18_container_initialization_error_releases_target_for_retry() {
        var target = TckTarget.postgresql("17");
        var initialization = new ExceptionInInitializerError("planted container setup failure");
        assertThatThrownBy(() -> DifferentialDatabases.openContainer(target, ignored -> { throw initialization; }))
                .isSameAs(initialization);
        var retry = new SQLException("planted retry failure");
        assertThatThrownBy(() -> DifferentialDatabases.openContainer(target, ignored -> { throw retry; }))
                .isSameAs(retry);
    }
}
