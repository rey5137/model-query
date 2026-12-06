package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.tck.col.JoinTestSupport;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@Tag("Differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@Timeout(30)
class DifferentialContractTest {
    record Row(int id, String key) {}
    record Family(List<Row> children, Map<String, Row> keyed) {}
    record OptionalFamily(Optional<Row> child) {}

    @Test
    void ac_exe_18_optional_fields_preserve_empty_and_nested_values() {
        assertThat(DifferentialObservation.exact(new OptionalFamily(Optional.empty())))
                .isEqualTo(DifferentialObservation.exact(new OptionalFamily(Optional.empty())));
        var child = new OptionalFamily(Optional.of(new Row(1, "child")));
        assertThat(DifferentialObservation.exact(child))
                .isEqualTo(DifferentialObservation.exact(new OptionalFamily(Optional.of(new Row(1, "child")))))
                .isNotEqualTo(DifferentialObservation.exact(new OptionalFamily(Optional.empty())))
                .isNotEqualTo(DifferentialObservation.exact(new OptionalFamily(Optional.of(new Row(2, "child")))));
    }

    @Test
    void ac_exe_18_jdk_values_use_public_value_semantics_and_unsupported_types_fail_clearly() {
        var values = List.of(java.util.OptionalInt.of(1), java.util.OptionalLong.of(1), java.util.OptionalDouble.of(1),
                java.util.UUID.fromString("00000000-0000-0000-0000-000000000001"), java.net.URI.create("urn:child:1"),
                java.util.Locale.ROOT, java.util.Currency.getInstance("USD"), java.time.ZoneId.of("UTC"),
                java.time.Duration.ofNanos(1), java.time.Period.ofDays(1));
        for (Object value : values) {
            assertThat(DifferentialObservation.exact(value).value()).isNotNull();
            assertThat(DifferentialObservation.exact(value)).isEqualTo(DifferentialObservation.exact(value));
        }
        assertThat(DifferentialObservation.exact(java.util.OptionalInt.empty()))
                .isNotEqualTo(DifferentialObservation.exact(java.util.OptionalInt.of(1)));
        assertThat(DifferentialObservation.exact(java.util.OptionalLong.empty()))
                .isNotEqualTo(DifferentialObservation.exact(java.util.OptionalLong.of(1)));
        assertThat(DifferentialObservation.exact(java.util.OptionalDouble.empty()))
                .isNotEqualTo(DifferentialObservation.exact(java.util.OptionalDouble.of(1)));
        assertThatThrownBy(() -> DifferentialObservation.exact(new StringBuilder("child")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unsupported JDK value")
                .hasMessageContaining("java.lang.StringBuilder");
    }

    @Test
    void ac_exe_18_populated_pages_require_every_declared_enricher_on_each_leg() {
        for (String leg : List.of("reference", "candidate")) {
            for (List<Object> events : List.<List<Object>>of(List.of(), List.of(List.of("enrich-1", List.of())),
                    List.of(List.of("enrich-2", List.of()), List.of("enrich-1", List.of())),
                    List.of(List.of("enrich-1", List.of()), List.of("enrich-1", List.of())))) {
                assertThatThrownBy(() -> InlineCountCatalogue.checkEnrichers(1, 2, events)).as(leg)
                        .isInstanceOf(AssertionError.class).hasMessageContaining("enricher declaration order");
            }
        }
        InlineCountCatalogue.checkEnrichers(1, 2,
                List.of(List.of("afterMap", new Row(1, "child")), List.of("enrich-1", List.of()),
                        List.of("enrich-2", List.of())));
        InlineCountCatalogue.checkEnrichers(0, 2, List.of());
        InlineCountCatalogue.checkEnrichers(1, 0, List.of());
    }

    @Test
    void ac_exe_18_drifting_mismatch_values_are_not_reproduced() {
        var calls = new AtomicInteger(256);
        var reference = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK,
                () -> result(value("total", 256), true));
        var candidate = new DifferentialRunner.Path("candidate", DifferentialRunner.Expected.OPTIMISED,
                () -> result(value("total", calls.incrementAndGet()), false));
        assertThatThrownBy(() -> new DifferentialRunner().run("seed=29 scale=S",
                List.of(new DifferentialRunner.Case("drifting total", reference, List.of(candidate))), 29))
                .isInstanceOf(AssertionError.class).hasMessageContaining("not reproduced")
                .hasMessageContaining("257").hasMessageContaining("258");
    }

    @Test
    void ac_exe_18_success_requires_an_observation_but_accepts_recorded_empty_rows() throws Exception {
        var empty = new DifferentialObservation.Snapshot(Map.of(), null, Set.of(), 0, 0);
        var reference = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK,
                () -> result(value("rows", List.of()), true));
        var missing = new DifferentialRunner.Path("candidate", DifferentialRunner.Expected.OPTIMISED,
                () -> result(empty, false));
        assertThatThrownBy(() -> new DifferentialRunner().run("seed=29 scale=S",
                List.of(new DifferentialRunner.Case("missing observations", reference, List.of(missing))), 29))
                .isInstanceOf(AssertionError.class).hasMessageContaining("harness defect")
                .hasMessageContaining("candidate").hasMessageContaining("no observations recorded");
        var missingReference = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK,
                () -> result(empty, true));
        var recorded = new DifferentialRunner.Path("candidate", DifferentialRunner.Expected.OPTIMISED,
                () -> result(value("rows", List.of()), false));
        assertThatThrownBy(() -> new DifferentialRunner().run("seed=29 scale=S",
                List.of(new DifferentialRunner.Case("missing reference", missingReference, List.of(recorded))), 29))
                .isInstanceOf(AssertionError.class).hasMessageContaining("harness defect")
                .hasMessageContaining("reference").hasMessageContaining("no observations recorded");
        assertThat(mismatch(value("rows", List.of()), value("rows", List.of())).mismatches()).isEmpty();
    }

    @Test
    void ac_exe_18_values_preserve_runtime_type_decimal_scale_and_temporal_precision() {
        assertThat(DifferentialObservation.exact(1)).isNotEqualTo(DifferentialObservation.exact(1L));
        assertThat(DifferentialObservation.exact(new BigDecimal("1.0")))
                .isNotEqualTo(DifferentialObservation.exact(new BigDecimal("1.00")));
        var time = LocalDateTime.of(2024, 1, 1, 0, 0, 0, 123_456_000);
        assertThat(DifferentialObservation.exact(time)).isNotEqualTo(DifferentialObservation.exact(time.plusNanos(1)));
        assertThat(DifferentialObservation.exact(java.sql.Timestamp.valueOf(time)))
                .isNotEqualTo(DifferentialObservation.exact(java.sql.Timestamp.valueOf(time.plusNanos(1))));
        assertThat(DifferentialObservation.exact(new Row(1, null)))
                .isEqualTo(DifferentialObservation.exact(new Row(1, null)));
        assertThat(DifferentialObservation.exact(new Row(1, "x")))
                .isNotEqualTo(DifferentialObservation.exact(new Object[] {1, "x"}));
        assertThat(DifferentialObservation.exact(new java.util.HashMap<>(Map.of("key", 1))))
                .isNotEqualTo(DifferentialObservation.exact(new java.util.LinkedHashMap<>(Map.of("key", 1))));
    }

    @Test
    void ac_exe_18_total_order_and_tie_bags_preserve_duplicates_and_group_sequence() {
        var a = new Row(1, "a");
        var b = new Row(2, "a");
        var c = new Row(3, "b");
        try (var first = new DifferentialObservation(); var reordered = new DifferentialObservation();
                var duplicateLost = new DifferentialObservation(); var groupsSwapped = new DifferentialObservation()) {
            first.rows("rows", List.of(a, b, a, c), Row::key);
            reordered.rows("rows", List.of(b, a, a, c), Row::key);
            duplicateLost.rows("rows", List.of(b, a, c), Row::key);
            groupsSwapped.rows("rows", List.of(c, a, b, a), Row::key);
            assertThat(first.snapshot().values()).isEqualTo(reordered.snapshot().values())
                    .isNotEqualTo(duplicateLost.snapshot().values()).isNotEqualTo(groupsSwapped.snapshot().values());
            first.rows("ordered", List.of(a, b), null);
            reordered.rows("ordered", List.of(b, a), null);
            assertThat(first.snapshot().values()).isNotEqualTo(reordered.snapshot().values());
        }
    }

    @Test
    void ac_exe_18_nested_children_bags_map_keys_callbacks_and_partial_exports_are_compared() throws Exception {
        var child = new Row(1, "a");
        var baseline = new Family(List.of(child, child), Map.of("first", child));
        var variants = List.of(new Family(List.of(child), baseline.keyed()),
                new Family(baseline.children(), Map.of("second", child)),
                new Family(List.of(new Row(2, "b"), child), baseline.keyed()));
        for (var changed : variants) {
            assertMismatch(value("fetch", baseline), value("fetch", changed), "value fetch");
        }
        for (String field : List.of("page-2.rows", "page-2.total", "page-2.hasNext", "group count",
                "afterMap", "enricher order", "export.visited", "export.handedOn")) {
            assertMismatch(value(field, List.of(1, 2)), value(field, List.of(2, 1)), "value " + field);
        }
    }

    @Test
    void ac_exe_18_failure_identity_includes_code_sqlstate_and_statement_phase() throws Exception {
        try (var first = new DifferentialObservation(); var second = new DifferentialObservation()) {
            first.failed(new IllegalStateException("MQ2206", new SQLException("first", "42000")));
            second.failed(new IllegalStateException("MQ2206", new SQLException("different message", "42P01")));
            assertThat(first.snapshot().failure()).isEqualTo(second.snapshot().failure());
            second.failed(new IllegalStateException("MQ1307", new SQLException("first", "42000")));
            assertThat(first.snapshot().failure()).isNotEqualTo(second.snapshot().failure());
            second.failed(new IllegalArgumentException("MQ2206", new SQLException("first", "42000")));
            assertThat(first.snapshot().failure()).isNotEqualTo(second.snapshot().failure());
            second.failed(new IllegalStateException("MQ2206", new SQLException("first", "23000")));
            assertThat(first.snapshot().failure()).isNotEqualTo(second.snapshot().failure());
        }
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var before = new DifferentialObservation(); var after = new DifferentialObservation()) {
            read(after, fixture, 1);
            before.failed(new IllegalStateException("MQ2206"));
            after.failed(new IllegalStateException("MQ2206"));
            assertThat(before.snapshot().failure().afterStatement()).as(fixture.context()).isFalse();
            assertThat(after.snapshot().failure().afterStatement()).as(fixture.context()).isTrue();
        }
    }

    @Test
    void ac_exe_18_datasource_proxy_enforces_rows_per_statement_and_page() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var two = new DifferentialObservation(); var three = new DifferentialObservation();
                var twoStatements = new DifferentialObservation()) {
            two.beginPage();
            read(two, fixture, 2);
            two.endPage();
            three.beginPage();
            read(three, fixture, 3);
            three.endPage();
            twoStatements.beginPage();
            read(twoStatements, fixture, 2);
            read(twoStatements, fixture, 2);
            twoStatements.endPage();
            assertThat(two.snapshot().maxRowsPerStatement()).as(fixture.context()).isEqualTo(2);
            assertThat(twoStatements.snapshot().maxRowsPerStatement()).as(fixture.context()).isEqualTo(2);
            assertThat(twoStatements.snapshot().maxRowsPerPage()).as(fixture.context()).isEqualTo(4);
            two.value("rows", List.of());
            three.value("rows", List.of());
            twoStatements.value("rows", List.of());
            assertMismatch(two.snapshot(), three.snapshot(), "rows read per statement");
            assertMismatch(two.snapshot(), twoStatements.snapshot(), "rows read per page");
        }
    }

    @Test
    void ac_exe_18_runner_compares_n_cold_paths_alternates_order_and_reruns_mismatches() throws Exception {
        var order = new ArrayList<String>();
        var creations = new AtomicInteger();
        DifferentialRunner.Run reference = () -> {
            order.add("reference");
            creations.incrementAndGet();
            return result(value("rows", List.of(1)), true);
        };
        var referencePath = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK, reference);
        DifferentialRunner.Run candidate = () -> {
            order.add("candidate");
            creations.incrementAndGet();
            return result(value("rows", List.of(1)), false);
        };
        var path = new DifferentialRunner.Path("candidate", DifferentialRunner.Expected.OPTIMISED, candidate);
        var cases = List.of(new DifferentialRunner.Case("first", referencePath, List.of(path, path)),
                new DifferentialRunner.Case("second", referencePath, List.of(path)));
        var report = new DifferentialRunner().run("seed=29 scale=S", cases, 29);
        assertThat(report.cases()).isEqualTo(3);
        assertThat(report.mismatches()).isEmpty();
        assertThat(creations).hasValue(6);
        assertThat(order).containsExactly("candidate", "reference", "candidate", "reference", "reference", "candidate");
        var mismatched = mismatch(value("total", 1), value("total", 2));
        assertThat(mismatched.mismatches().get(0).reproduced()).isEqualTo(3);
        assertThat(mismatched.mismatches().get(0).context()).contains("seed=29 scale=S");
        assertThat(mismatched.mismatches().get(0).differences()).containsExactly(new DifferentialRunner.Difference(
                "candidate", "value total", DifferentialObservation.exact(1), DifferentialObservation.exact(2)));
    }

    @Test
    void ac_exe_18_empty_catalogues_wrong_paths_shared_failures_and_warning_asymmetry_fail() throws Exception {
        assertThatThrownBy(() -> new DifferentialRunner().run("seed=29 scale=S", List.of(), 29))
                .isInstanceOf(IllegalArgumentException.class);
        var reference = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK,
                () -> result(value("rows", List.of()), true));
        var wrongPath = new DifferentialRunner.Path("optimised", DifferentialRunner.Expected.OPTIMISED,
                () -> result(value("rows", List.of()), true));
        var report = new DifferentialRunner().run("seed=29 scale=S",
                List.of(new DifferentialRunner.Case("wrong path", reference, List.of(wrongPath))), 29);
        assertThat(report.mismatches().get(0).differences()).contains(new DifferentialRunner.Difference(
                "optimised", "execution path", DifferentialRunner.Expected.OPTIMISED, List.of(true)));
        assertThatThrownBy(() -> new DifferentialRunner.Case("empty", reference, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        try (var observed = new DifferentialObservation()) {
            Logger.getLogger("com.rey.modelquery.jpa.DefaultModelQueryExecutor").warning("MQ2206 contract test");
            assertThat(observed.snapshot().warnings()).containsExactly("MQ2206");
            var warned = new DifferentialObservation.Snapshot(value("empty", 0).values(), null, Set.of("MQ2206"), 0, 0);
            assertMismatch(value("empty", 0), warned, "warn-once diagnostics");
            var failed = new DifferentialObservation.Snapshot(Map.of(),
                    new DifferentialObservation.Failure(IllegalStateException.class.getName(), null, null, false),
                    Set.of(), 0, 0);
            assertThat(mismatch(failed, failed).mismatches().get(0).differences())
                    .anyMatch(value -> value.path().equals("reference") && value.field().equals("success/failure"));
        }
    }

    private static void read(DifferentialObservation observation, GeneratedFixture fixture, int limit)
            throws Exception {
        var source = observation.dataSource(JoinTestSupport.dataSource(fixture.database()));
        try (var connection = source.getConnection(); var statement = connection.createStatement();
                var rows = statement.executeQuery("select id from diff_order order by id limit " + limit)) {
            while (rows.next()) {
                rows.getLong(1);
            }
        }
    }

    private static DifferentialObservation.Snapshot value(String name, Object value) {
        try (var observation = new DifferentialObservation()) {
            observation.value(name, value);
            return observation.snapshot();
        }
    }

    private static DifferentialRunner.Result result(DifferentialObservation.Snapshot snapshot, boolean fallback) {
        return new DifferentialRunner.Result(snapshot, List.of(fallback));
    }

    private static DifferentialRunner.Report mismatch(DifferentialObservation.Snapshot reference,
            DifferentialObservation.Snapshot candidate) throws Exception {
        var baseline = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK,
                () -> result(reference, true));
        var path = new DifferentialRunner.Path("candidate", DifferentialRunner.Expected.OPTIMISED,
                () -> result(candidate, false));
        return new DifferentialRunner().run("seed=29 scale=S",
                List.of(new DifferentialRunner.Case("contract", baseline, List.of(path))), 29);
    }

    private static void assertMismatch(DifferentialObservation.Snapshot reference,
            DifferentialObservation.Snapshot candidate, String difference) throws Exception {
        assertThat(mismatch(reference, candidate).mismatches().get(0).differences())
                .extracting(DifferentialRunner.Difference::field).contains(difference);
    }
}
