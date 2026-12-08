package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.tck.col.JoinTestSupport;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@Timeout(30)
class DifferentialContractTest {
    record Row(int id, String key) {}
    record Family(List<Row> children, Map<String, Row> keyed) {}
    record OptionalFamily(Optional<Row> child) {}

    @Test
    void ac_qa_06_optional_fields_preserve_empty_and_nested_values() {
        assertThat(DifferentialObservation.exact(new OptionalFamily(Optional.empty())))
                .isEqualTo(DifferentialObservation.exact(new OptionalFamily(Optional.empty())));
        var child = new OptionalFamily(Optional.of(new Row(1, "child")));
        assertThat(DifferentialObservation.exact(child))
                .isEqualTo(DifferentialObservation.exact(new OptionalFamily(Optional.of(new Row(1, "child")))))
                .isNotEqualTo(DifferentialObservation.exact(new OptionalFamily(Optional.empty())))
                .isNotEqualTo(DifferentialObservation.exact(new OptionalFamily(Optional.of(new Row(2, "child")))));
    }

    @Test
    void ac_qa_06_jdk_values_use_public_value_semantics_and_unsupported_types_fail_clearly() {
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
    void ac_qa_06_populated_pages_require_every_declared_enricher_on_each_leg() {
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
    void ac_qa_07_drifting_mismatch_values_are_not_reproduced() {
        var calls = new AtomicInteger(256);
        var reference = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK,
                () -> result(value("total", 256), true));
        var candidate = new DifferentialRunner.Path("candidate", DifferentialRunner.Expected.OPTIMISED,
                () -> result(value("total", calls.incrementAndGet()), false));
        assertThatThrownBy(() -> new DifferentialRunner().run("seed=29 scale=S",
                List.of(new DifferentialRunner.Case("drifting total", "synthetic input",
                        reference, List.of(candidate))), 29))
                .isInstanceOf(AssertionError.class).hasMessageContaining("not reproduced")
                .hasMessageContaining("257").hasMessageContaining("258");
    }

    @Test
    void ac_qa_06_success_requires_an_observation_but_accepts_recorded_empty_rows() throws Exception {
        var empty = new DifferentialObservation.Snapshot(Map.of(), null, Set.of(), 0, 0);
        var reference = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK,
                () -> result(value("rows", List.of()), true));
        var missing = new DifferentialRunner.Path("candidate", DifferentialRunner.Expected.OPTIMISED,
                () -> result(empty, false));
        assertThatThrownBy(() -> new DifferentialRunner().run("seed=29 scale=S",
                List.of(new DifferentialRunner.Case("missing observations", "synthetic input",
                        reference, List.of(missing))), 29))
                .isInstanceOf(AssertionError.class).hasMessageContaining("harness defect")
                .hasMessageContaining("candidate").hasMessageContaining("no observations recorded");
        var missingReference = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK,
                () -> result(empty, true));
        var recorded = new DifferentialRunner.Path("candidate", DifferentialRunner.Expected.OPTIMISED,
                () -> result(value("rows", List.of()), false));
        assertThatThrownBy(() -> new DifferentialRunner().run("seed=29 scale=S",
                List.of(new DifferentialRunner.Case("missing reference", "synthetic input",
                        missingReference, List.of(recorded))), 29))
                .isInstanceOf(AssertionError.class).hasMessageContaining("harness defect")
                .hasMessageContaining("reference").hasMessageContaining("no observations recorded");
        assertThat(mismatch(value("rows", List.of()), value("rows", List.of())).mismatches()).isEmpty();
    }

    @Test
    void ac_qa_06_values_preserve_runtime_type_decimal_scale_and_temporal_precision() {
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
    void ac_qa_06_ordered_map_entries_are_compared_in_encounter_order() throws Exception {
        var first = new LinkedHashMap<String, List<Integer>>();
        first.put("one", List.of(1));
        first.put("two", List.of(2));
        var reversed = new LinkedHashMap<String, List<Integer>>();
        reversed.put("two", List.of(2));
        reversed.put("one", List.of(1));

        assertThat(first).isEqualTo(reversed);
        assertThat(mismatch(value("rows", List.of(first)), value("rows", List.of(first))).mismatches()).isEmpty();
        assertMismatch(value("rows", List.of(first)), value("rows", List.of(reversed)), "value rows");
    }

    @Test
    void ac_qa_06_total_order_and_tie_bags_preserve_duplicates_and_group_sequence() {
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
    void ac_qa_06_nested_children_bags_map_keys_callbacks_and_partial_exports_are_compared() throws Exception {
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
    void ac_qa_06_failure_identity_includes_code_sqlstate_and_statement_phase() throws Exception {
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
    void ac_qa_06_aggregate_row_on_empty_input_does_not_exceed_reference_bound() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var empty = new DifferentialObservation(); var aggregate = new DifferentialObservation()) {
            empty.bounds(0, 0);
            aggregate.bounds(0, 0);
            read(empty, fixture, 0);
            var source = aggregate.dataSource(JoinTestSupport.dataSource(fixture.database()));
            try (var connection = source.getConnection(); var statement = connection.createStatement();
                    var rows = statement.executeQuery("select distinct count(*) from diff_order where 1 = 0")) {
                while (rows.next()) {
                    rows.getLong(1);
                }
            }
            empty.value("rows", List.of());
            aggregate.value("rows", List.of());
            assertThat(mismatch(empty.snapshot(), aggregate.snapshot()).mismatches()).isEmpty();
        }
    }

    @Test
    void ac_qa_06_data_statement_over_its_bound_fails_even_when_reference_reads_the_same() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var reference = new DifferentialObservation(); var candidate = new DifferentialObservation()) {
            reference.bounds(2, 2);
            candidate.bounds(2, 2);
            read(reference, fixture, 3);
            read(candidate, fixture, 3);
            reference.value("rows", List.of());
            candidate.value("rows", List.of());
            var report = mismatch(reference.snapshot(), candidate.snapshot());
            assertThat(report.mismatches()).hasSize(1);
            assertThat(report.mismatches().get(0).differences()).anyMatch(difference ->
                    difference.path().equals("candidate") && difference.field().equals("rows read per statement")
                            && difference.referenceValue().toString().contains("data bound=2")
                            && difference.candidateValue().equals(3));
        }
    }

    @Test
    void ac_qa_06_child_statement_rejects_a_row_from_an_unbound_key() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var reference = new DifferentialObservation(); var candidate = new DifferentialObservation()) {
            reference.childBound("from diff_item", fixture.childCounts("diff_item"), 1);
            candidate.childBound("from diff_item", fixture.childCounts("diff_item"), 1);
            readChildSql(reference, fixture, "select id from diff_item where order_id in (?)");
            readChildSql(candidate, fixture, "select id from diff_item where order_id in (?) or id = 2");
            reference.value("rows", List.of());
            candidate.value("rows", List.of());
            var report = mismatch(reference.snapshot(), candidate.snapshot());
            assertThat(report.mismatches()).hasSize(1);
            assertThat(report.mismatches().get(0).differences()).anyMatch(difference ->
                    difference.field().equals("rows read per statement")
                            && difference.referenceValue().toString().contains("child rows bound=1")
                            && difference.referenceValue().toString().contains("key limit=1")
                            && difference.candidateValue().equals(2));
        }
    }

    @Test
    void ac_qa_06_child_statement_rejects_excess_key_binds() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var observation = new DifferentialObservation()) {
            observation.childBound("from diff_item", fixture.childCounts("diff_item"), 1);
            var source = observation.dataSource(JoinTestSupport.dataSource(fixture.database()));
            try (var connection = source.getConnection();
                    var statement = connection.prepareStatement("select id from diff_item where order_id in (?, ?)")) {
                statement.setLong(1, 1L);
                statement.setLong(2, 2L);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) rows.getLong(1);
                }
            }
            assertThat(observation.snapshot().violations()).anySatisfy(violation -> {
                assertThat(violation.field()).isEqualTo("child key binds");
                assertThat(violation.bound()).contains("limit=1", "child rows bound=1");
                assertThat(violation.actual()).isEqualTo(2);
            });
        }
    }

    @Test
    void ac_qa_06_child_page_rejects_repeated_read() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var observation = new DifferentialObservation()) {
            observation.childBound("from diff_item", fixture.childCounts("diff_item"), 1);
            observation.beginPage(10, java.util.Set.of(2L));
            readChildSql(observation, fixture, "select id from diff_item where order_id in (?)");
            readChildSql(observation, fixture, "select id from diff_item where order_id in (?)");
            observation.endPage();
            assertThat(observation.snapshot().violations()).anySatisfy(violation -> {
                assertThat(violation.field()).isEqualTo("child rows read per page");
                assertThat(violation.bound()).contains("bound=1");
                assertThat(violation.actual()).isEqualTo(2);
            });
        }
    }

    @Test
    void ac_qa_06_child_key_column_selects_the_right_in_predicate() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var observation = new DifferentialObservation()) {
            observation.childBound("from diff_item", fixture.childCounts("diff_item"), 1);
            var source = observation.dataSource(JoinTestSupport.dataSource(fixture.database()));
            try (var connection = source.getConnection(); var statement = connection.prepareStatement(
                    "select id from diff_item where id in (?) and order_id in (?)")) {
                statement.setLong(1, 1L);
                statement.setLong(2, 2L);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) rows.getLong(1);
                }
            }
            assertThat(observation.snapshot().violations()).isEmpty();
        }
    }

    @Test
    void ac_fch_04_child_key_uses_joined_parent_id_when_provider_renders_it() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var observation = new DifferentialObservation()) {
            observation.childBound("from diff_order", fixture.childCounts("diff_order"), 1);
            var source = observation.dataSource(JoinTestSupport.dataSource(fixture.database()));
            try (var connection = source.getConnection(); var statement = connection.prepareStatement(
                    "select o.id from diff_order o join diff_customer c on c.id = o.customer_id "
                            + "where o.id in (?) and c.id in (?, ?)")) {
                statement.setLong(1, 1L);
                statement.setLong(2, 2L);
                statement.setLong(3, 3L);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) rows.getLong(1);
                }
            }
            assertThat(observation.snapshot().violations()).anySatisfy(violation -> {
                assertThat(violation.field()).isEqualTo("child key binds");
                assertThat(violation.actual()).isEqualTo(2);
                assertThat(violation.bound()).contains("[2]", "[3]").doesNotContain("[1]");
            });
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        " where exists (select 1 from diff_customer c where c.id in (?))",
        " + 1 where c.id in (?)"
    })
    void ac_fch_04_child_key_rejects_nested_parent_predicate_and_partial_join_equality(String suffix) throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var observation = new DifferentialObservation()) {
            observation.childBound("from diff_order", fixture.childCounts("diff_order"), 1);
            String join = "select o.id from diff_order o join diff_customer c on c.id = o.customer_id";
            assertThatThrownBy(() -> readChildSql(observation, fixture, join + suffix))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("no parameterised key list");
        }
    }

    @Test
    void ac_exe_08_stream_refusal_rejects_sql_even_after_earlier_page_sql() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var observation = new DifferentialObservation()) {
            readSql(observation, fixture, "select id from diff_order where id = 1");
            var refusal = new ModelQueryExecutionException(MqCode.MQ2101, "planted refusal");
            observation.expectStreamingRefusal(() -> { throw refusal; });
            assertThat(observation.snapshot().failure().code()).isEqualTo("MQ2101");
            var source = observation.dataSource(JoinTestSupport.dataSource(fixture.database()));
            try (var connection = source.getConnection(); var statement = connection.prepareStatement("select 1")) {
                assertThatThrownBy(() -> observation.expectStreamingRefusal(() -> {
                    try (var rows = statement.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                    } catch (java.sql.SQLException thrown) {
                        throw new AssertionError(thrown);
                    }
                    throw refusal;
                })).isInstanceOf(AssertionError.class).hasMessage("stream executed SQL before refusing with MQ2101");
            }
        }
    }

    @Test
    void ac_qa_06_composite_child_keys_decode_each_full_tuple() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var observation = new DifferentialObservation()) {
            observation.childBound("from diff_key", List.of("tenant", "code"),
                    Map.of(List.of(1L, "key-1"), 1, List.of(1L, "key-2"), 1), 1);
            var source = observation.dataSource(JoinTestSupport.dataSource(fixture.database()));
            try (var connection = source.getConnection(); var statement = connection.prepareStatement(
                    "select tenant from diff_key where (tenant, code) in ((?, ?), (?, ?))")) {
                statement.setLong(1, 1L);
                statement.setString(2, "key-1");
                statement.setLong(3, 1L);
                statement.setString(4, "key-2");
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) rows.getLong(1);
                }
            }
            assertThat(observation.snapshot().violations()).anySatisfy(violation -> {
                assertThat(violation.field()).isEqualTo("child key binds");
                assertThat(violation.bound()).contains("child rows bound=2", "key limit=1");
                assertThat(violation.actual()).isEqualTo(2);
            });
        }
    }

    private static void readChildSql(DifferentialObservation observation, GeneratedFixture fixture, String sql)
            throws Exception {
        var source = observation.dataSource(JoinTestSupport.dataSource(fixture.database()));
        try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql)) {
            statement.setLong(1, 2L);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) rows.getLong(1);
            }
        }
    }

    @Test
    void ac_qa_06_key_batch_statements_use_the_configured_batch_bound() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var reference = new DifferentialObservation(); var candidate = new DifferentialObservation()) {
            reference.bounds(4, 4, 2);
            candidate.bounds(4, 4, 2);
            readSql(reference, fixture, "select id from diff_order where id in (1, 2)");
            readSql(candidate, fixture, "select id from diff_order where id in (1, 2, 3)");
            reference.value("rows", List.of());
            candidate.value("rows", List.of());
            var report = mismatch(reference.snapshot(), candidate.snapshot());
            assertThat(report.mismatches()).hasSize(1);
            assertThat(report.mismatches().get(0).differences()).anyMatch(difference ->
                    difference.field().equals("rows read per statement")
                            && difference.referenceValue().toString().contains("key batch bound=2")
                            && difference.candidateValue().equals(3));
        }
    }

    @Test
    void ac_qa_06_datasource_proxy_enforces_rows_per_statement_and_page() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var two = new DifferentialObservation(); var three = new DifferentialObservation();
                var twoStatements = new DifferentialObservation()) {
            two.bounds(2, 2);
            three.bounds(2, 2);
            twoStatements.bounds(2, 2);
            two.beginPage(2);
            read(two, fixture, 2);
            two.endPage();
            three.beginPage(2);
            read(three, fixture, 3);
            three.endPage();
            twoStatements.beginPage(2);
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
            assertThat(mismatch(three.snapshot(), three.snapshot()).mismatches().get(0).differences())
                    .anyMatch(difference -> difference.path().equals("candidate")
                            && difference.field().equals("rows read per statement")
                            && difference.referenceValue().toString().contains("data bound=2")
                            && difference.candidateValue().equals(3));
        }
    }

    @Test
    void ac_qa_06_runner_compares_n_cold_paths_alternates_order_and_reruns_mismatches() throws Exception {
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
        var cases = List.of(new DifferentialRunner.Case("first", "synthetic input", referencePath, List.of(path, path)),
                new DifferentialRunner.Case("second", "synthetic input", referencePath, List.of(path)));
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
    void ac_qa_06_counts_declared_fallback_and_optimised_paths_with_evidence() throws Exception {
        var snapshot = value("rows", List.of(1));
        var reference = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK,
                () -> result(snapshot, true));
        var joined = new DifferentialRunner.Path("joined", DifferentialRunner.Expected.FALLBACK,
                () -> result(snapshot, true));
        var direct = new DifferentialRunner.Path("direct", DifferentialRunner.Expected.OPTIMISED,
                () -> result(snapshot, false));
        var report = new DifferentialRunner().run("declared paths", List.of(
                new DifferentialRunner.Case("both", "synthetic input", reference, List.of(joined, direct))), 29);
        assertThat(report.mismatches()).isEmpty();
        assertThat(report.optimised()).isEqualTo(1);
        assertThat(report.fallback()).isEqualTo(1);
        assertThat(report.optimisedShare()).isEqualTo(0.5);
        var missing = new DifferentialRunner.Path("missing", DifferentialRunner.Expected.OPTIMISED,
                () -> new DifferentialRunner.Result(snapshot, List.of()));
        var missingReport = new DifferentialRunner().run("declared paths",
                List.of(new DifferentialRunner.Case("missing", "synthetic input", reference, List.of(missing))), 29);
        assertThat(missingReport.mismatches()).singleElement().satisfies(mismatch ->
                assertThat(mismatch.differences()).anyMatch(difference -> difference.field().equals("execution path")));
    }

    @Test
    void ac_exe_03_each_grouped_count_call_requires_its_own_path_evidence() throws Exception {
        var snapshot = value("count", 1);
        var reference = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK,
                () -> new DifferentialRunner.Result(snapshot, List.of(true, true, true)));
        var candidate = new DifferentialRunner.Path("grouped", DifferentialRunner.Expected.OPTIMISED,
                () -> new DifferentialRunner.Result(snapshot, List.of(false, false, true)));
        var report = new DifferentialRunner().run("seed=29 scale=S",
                List.of(new DifferentialRunner.Case("count and two pages", "synthetic input",
                        reference, List.of(candidate))), 29);
        assertThat(report.mismatches()).singleElement().satisfies(mismatch ->
                assertThat(mismatch.differences()).contains(new DifferentialRunner.Difference(
                        "grouped", "execution path", DifferentialRunner.Expected.OPTIMISED,
                        List.of(false, false, true))));
    }

    @Test
    void ac_qa_06_empty_catalogues_wrong_paths_shared_failures_and_warning_asymmetry_fail() throws Exception {
        assertThatThrownBy(() -> new DifferentialRunner().run("seed=29 scale=S", List.of(), 29))
                .isInstanceOf(IllegalArgumentException.class);
        var reference = new DifferentialRunner.Path("reference", DifferentialRunner.Expected.FALLBACK,
                () -> result(value("rows", List.of()), true));
        var wrongPath = new DifferentialRunner.Path("optimised", DifferentialRunner.Expected.OPTIMISED,
                () -> result(value("rows", List.of()), true));
        var report = new DifferentialRunner().run("seed=29 scale=S",
                List.of(new DifferentialRunner.Case("wrong path", "synthetic input",
                        reference, List.of(wrongPath))), 29);
        assertThat(report.mismatches().get(0).differences()).contains(new DifferentialRunner.Difference(
                "optimised", "execution path", DifferentialRunner.Expected.OPTIMISED, List.of(true)));
        assertThatThrownBy(() -> new DifferentialRunner.Case("empty", "synthetic input", reference, List.of()))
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
        readSql(observation, fixture, "select id from diff_order order by id limit " + limit);
    }

    private static void readSql(DifferentialObservation observation, GeneratedFixture fixture, String sql)
            throws Exception {
        var source = observation.dataSource(JoinTestSupport.dataSource(fixture.database()));
        try (var connection = source.getConnection(); var statement = connection.createStatement();
                var rows = statement.executeQuery(sql)) {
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
                List.of(new DifferentialRunner.Case("contract", "synthetic input", baseline, List.of(path))), 29);
    }

    static void assertFaultDetected(DifferentialRunner.Report report, GeneratedFixture fixture) {
        assertThat(report.mismatches()).singleElement().satisfies(mismatch -> {
            assertThat(mismatch.definition()).isNotBlank().isNotEqualTo(mismatch.path());
            assertThat(mismatch.binding()).isNotBlank();
            assertThatThrownBy(report::requireEquivalent).isInstanceOf(AssertionError.class)
                    .hasMessageStartingWith(fixture.context() + " definition=" + mismatch.definition()
                            + " binding=" + mismatch.binding() + " path=" + mismatch.path() + " differences=");
        });
    }

    private static void assertMismatch(DifferentialObservation.Snapshot reference,
            DifferentialObservation.Snapshot candidate, String difference) throws Exception {
        assertThat(mismatch(reference, candidate).mismatches()).singleElement().satisfies(mismatch ->
                assertThat(mismatch.differences()).extracting(DifferentialRunner.Difference::field)
                        .contains(difference));
    }
}
