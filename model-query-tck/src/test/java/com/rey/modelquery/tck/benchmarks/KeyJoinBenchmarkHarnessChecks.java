package com.rey.modelquery.tck.benchmarks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.tck.benchmarks.BenchmarkDatabase.StatementCapture;
import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Form;
import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Group;
import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Route;
import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Row;
import com.rey.modelquery.tck.harness.KeyJoinDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openjdk.jmh.annotations.Param;

class KeyJoinBenchmarkHarnessChecks {
    @Test
    void benchmark_runs_every_form_as_the_same_jmh_parameter() throws NoSuchFieldException {
        var parameter = KeyJoinBenchmark.KeyJoinState.class.getField("form").getAnnotation(Param.class);
        assertThat(parameter.value()).containsExactly(Form.GUARDED.name(), Form.PROVED.name());
    }

    @Test
    void preflight_checks_page_count_and_every_group_with_each_form() throws SQLException {
        var capture = new StatementCapture();
        try (var source = fixture(); var factory = KeyJoinDatabase.factory(source, capture)) {
            var scale = new KeyJoinDatabase.Scale(120, 50, true, false);
            var guarded = KeyJoinPreflight.verify(factory, capture, scale, false).guarded();
            assertThat(guarded).containsOnlyKeys(Route.values());
            var expected = LongStream.rangeClosed(1, KeyJoinRoutes.PAGE_SIZE)
                    .mapToObj(id -> new Row(id, id % 2 == 0 ? "Product 100" : "Product 101")).toList();
            for (var form : Form.values()) {
                var queries = KeyJoinRoutes.queries(form);
                assertThat(queries.page(factory).content()).containsExactlyElementsOf(expected);
                assertThat(queries.count(factory)).isEqualTo(120);
                assertThat(queries.inlineTotal(factory).total()).hasValue(120);
                assertThat(queries.groupedCount(factory)).isEqualTo(2);
                var groups = new ArrayList<Group>();
                assertThat(queries.export(factory, groups::add)).isEqualTo(2);
                assertThat(groups).containsExactly(new Group("Product 100", 60), new Group("Product 101", 60));
            }
        }
    }

    @Test
    void preflight_rejects_missing_checks_wrong_key_and_unlike_baselines() throws SQLException {
        var capture = new StatementCapture();
        try (var source = fixture(); var factory = KeyJoinDatabase.factory(source, capture)) {
            var scale = new KeyJoinDatabase.Scale(120, 50, true, false);
            var guarded = KeyJoinPreflight.verify(factory, capture, scale, false).guarded();
            capture.clear();
            KeyJoinRoutes.queries(Form.TRUSTED).page(factory);
            String trusted = capture.last();
            KeyJoinRoutes.queries(Form.ID).page(factory);
            String id = capture.last();
            assertThatThrownBy(() -> KeyJoinPreflight.verifySql(Route.PAGE, trusted, trusted, id))
                    .hasMessageContaining("missing projected correlation");
            assertThatThrownBy(() -> KeyJoinPreflight.verifySql(Route.PAGE, guarded.get(Route.PAGE).get(0),
                    trusted + " for update", id)).hasMessageContaining("differs from ID");

            KeyJoinRoutes.queries(Form.TRUSTED).count(factory);
            String trustedCount = capture.last();
            KeyJoinRoutes.queries(Form.ID).count(factory);
            String idCount = capture.last();
            assertThatThrownBy(() ->
                    KeyJoinPreflight.verifySql(Route.COUNT, trustedCount, trustedCount, idCount))
                    .hasMessageContaining("missing one-row check source");
            String checkedCount = guarded.get(Route.COUNT).get(0);
            String wrongPresence = checkedCount.replaceFirst("(select \\w+\\.\\w+,)\\w+\\.\\w+", "$1null");
            assertThat(wrongPresence).isNotEqualTo(checkedCount);
            assertThatThrownBy(() ->
                    KeyJoinPreflight.verifySql(Route.COUNT, wrongPresence, trustedCount, idCount))
                    .hasMessageContaining("wrong payload, presence or flag projection");
            String wrongKey = checkedCount.replaceFirst("(count\\(distinct \\w+\\.)code", "$1id");
            assertThat(wrongKey).isNotEqualTo(checkedCount);
            assertThatThrownBy(() -> KeyJoinPreflight.verifySql(Route.COUNT, wrongKey, trustedCount, idCount))
                    .hasMessageContaining("expected one target-only duplicate flag");
            String duplicateFlag = checkedCount.replaceFirst("(case when count.+? end)", "$1,$1");
            assertThat(duplicateFlag).isNotEqualTo(checkedCount);
            assertThatThrownBy(() ->
                    KeyJoinPreflight.verifySql(Route.COUNT, duplicateFlag, trustedCount, idCount))
                    .hasMessageContaining("expected one target-only duplicate flag");
        }
    }

    @Test
    void preflight_rejects_extra_guarded_join() throws SQLException {
        var capture = new StatementCapture();
        try (var source = fixture(); var factory = KeyJoinDatabase.factory(source, capture)) {
            var scale = new KeyJoinDatabase.Scale(120, 50, true, false);
            var guarded = KeyJoinPreflight.verify(factory, capture, scale, false).guarded();
            KeyJoinRoutes.queries(Form.TRUSTED).page(factory);
            String trusted = capture.last();
            KeyJoinRoutes.queries(Form.ID).page(factory);
            String id = capture.last();
            String extraJoin = guarded.get(Route.PAGE).get(0).replace(" order by ",
                    " cross join benchmark_key_sku extra order by ");
            assertThatThrownBy(() -> KeyJoinPreflight.verifySql(Route.PAGE, extraJoin, trusted, id))
                    .hasMessageContaining("GUARDED differs from TRUSTED");
            String differentOrder = guarded.get(Route.PAGE).get(0).replace(" order by 1", " order by 2");
            assertThatThrownBy(() -> KeyJoinPreflight.verifySql(Route.PAGE, differentOrder, trusted, id))
                    .hasMessageContaining("GUARDED differs from TRUSTED");
            String differentLimit = guarded.get(Route.PAGE).get(0).replaceFirst("\\?([^?]*)$", "20$1");
            assertThatThrownBy(() -> KeyJoinPreflight.verifySql(Route.PAGE, differentLimit, trusted, id))
                    .hasMessageContaining("GUARDED differs from TRUSTED");
            String reorderedPair = guarded.get(Route.PAGE).get(0).replaceFirst(
                    " on (\\w+\\.code)=(\\w+\\.sku_code)", " on $2=$1");
            assertThatThrownBy(() -> KeyJoinPreflight.verifySql(Route.PAGE, reorderedPair, trusted, id))
                    .hasMessageContaining("GUARDED differs from TRUSTED");
        }
    }

    @Test
    void uses_the_whole_resized_catalogue_and_checks_both_export_pages() throws SQLException {
        var capture = new StatementCapture();
        int skus = 1_001;
        var scale = new KeyJoinDatabase.Scale(1_200, skus, true, false);
        try (var source = fixture(scale); var factory = KeyJoinDatabase.factory(source, capture)) {
            var guarded = KeyJoinPreflight.verify(factory, capture, scale, false).guarded().get(Route.EXPORT);
            assertThat(guarded).hasSize(2)
                    .allSatisfy(sql -> assertThat(sql).containsIgnoringCase("case when count(distinct"));
            capture.clear();
            KeyJoinRoutes.queries(Form.TRUSTED, skus).export(factory, group -> { });
            var trusted = List.copyOf(capture.captured());
            assertThatThrownBy(() -> KeyJoinPreflight.verifyProofSql(Route.EXPORT, trusted,
                    List.of(trusted.get(0), guarded.get(1)), true))
                    .hasMessageContaining("EXPORT: CHECK SQL differs from TRUSTED");
            var groups = new ArrayList<Group>();
            assertThat(KeyJoinRoutes.queries(Form.GUARDED, skus).export(factory, groups::add)).isEqualTo(skus);
            assertThat(groups).extracting(Group::sku).containsExactlyInAnyOrderElementsOf(
                    LongStream.range(100, 100 + skus).mapToObj(id -> "Product " + id).toList());
        }
    }

    @Test
    void rejects_a_catalogue_size_outside_the_available_line_count() throws SQLException {
        try (var source = fixture(); var connection = source.getConnection()) {
            assertThatThrownBy(() -> KeyJoinDatabase.seedFromPosLines(connection, TckTarget.h2(), 0))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("must be positive");
            assertThatThrownBy(() -> KeyJoinDatabase.seedFromPosLines(connection, TckTarget.h2(), 121))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("exceeds the 120 seeded lines");
        }
    }

    @Test
    void rejects_an_invalid_target_constraint_property() throws SQLException {
        try (var source = fixture(); var connection = source.getConnection()) {
            assertThatThrownBy(() -> seedWithTargetConstraint(connection, TckTarget.h2(), "invalid"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(KeyJoinDatabase.TARGET_CONSTRAINT + " must be true or false");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"postgresql", "mysql"})
    void preflight_and_plans_cover_both_target_fixtures(String vendor) throws SQLException {
        var target = vendor.equals("postgresql") ? TckTarget.postgresql("17") : TckTarget.mysql("8.4");
        try (var database = KeyJoinDatabases.benchmarkContainer(target)) {
            database.start();
            try (var source = KeyJoinDatabase.dataSource(database.getJdbcUrl())) {
                try (var connection = source.getConnection(); var sql = connection.createStatement()) {
                    sql.execute("create table sale_line (id bigint primary key, product_sku varchar(100) not null)");
                    for (int id = 1; id <= 55; id++) {
                        sql.executeUpdate("insert into sale_line values (" + id + ", 'SKU-100')");
                    }
                }
                for (boolean constrained : new boolean[] {true, false}) {
                    KeyJoinDatabase.Scale scale;
                    try (var connection = source.getConnection()) {
                        scale = seedWithTargetConstraint(connection, target, constrained ? null : "false");
                        assertThat(scale.targetConstraint()).isEqualTo(constrained);
                        assertThat(connection.getAutoCommit()).isTrue();
                    }
                    var capture = new StatementCapture();
                    try (var factory = KeyJoinDatabase.factory(source, capture)) {
                        var verified = KeyJoinPreflight.verify(factory, capture, scale, constrained);
                        try (var connection = source.getConnection()) {
                            for (var statements : List.of(verified.guarded(), verified.proved())) {
                                assertThat(statements).containsOnlyKeys(Route.values());
                                var plans = new StringBuilder();
                                KeyJoinPlans.appendPlans(plans, connection, target, statements, scale.skus());
                                for (Route route : Route.values()) {
                                    assertThat(plans).contains("## " + route + " statement 1");
                                }
                            }
                        }
                    }
                    String duplicate = "insert into " + KeyJoinDatabase.SKU_TABLE
                            + " (id, code, label) values (1000, 'SKU-100', 'duplicate')";
                    try (var connection = source.getConnection(); var sql = connection.createStatement()) {
                        if (constrained) {
                            assertThatThrownBy(() -> sql.executeUpdate(duplicate))
                                    .isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getSQLState())
                                            .isEqualTo(KeyJoinDatabases.duplicateKeyState(target)));
                        } else {
                            assertThat(sql.executeUpdate(duplicate)).isEqualTo(1);
                        }
                        sql.execute("drop table " + KeyJoinDatabase.LINE_TABLE);
                        sql.execute("drop table " + KeyJoinDatabase.SKU_TABLE);
                    }
                }
            }
        }
    }

    private static KeyJoinDatabase.Scale seedWithTargetConstraint(Connection connection, TckTarget target,
            String value) throws SQLException {
        String property = KeyJoinDatabase.TARGET_CONSTRAINT;
        String previous = value == null ? System.clearProperty(property) : System.setProperty(property, value);
        try {
            return KeyJoinDatabase.seedFromPosLines(connection, target, 50);
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    private static HikariDataSource fixture() throws SQLException {
        return fixture(new KeyJoinDatabase.Scale(120, 50, true, false));
    }

    private static HikariDataSource fixture(KeyJoinDatabase.Scale scale) throws SQLException {
        var source = KeyJoinDatabase.dataSource("jdbc:h2:mem:" + UUID.randomUUID());
        try (var connection = source.getConnection(); var sql = connection.createStatement()) {
            sql.execute("create table sale_line (id bigint primary key, product_sku varchar(100) not null)");
            sql.executeUpdate("insert into sale_line select x, case when mod(x, 2) = 0 then 'SKU-100'"
                    + " else 'SKU-101' end from system_range(1, " + scale.lines() + ")");
            assertThat(KeyJoinDatabase.seedFromPosLines(connection, TckTarget.h2(), scale.skus(),
                    scale.targetConstraint())).isEqualTo(scale);
            return source;
        } catch (SQLException | RuntimeException | Error error) {
            source.close();
            throw error;
        }
    }
}
