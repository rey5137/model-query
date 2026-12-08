package com.rey.modelquery.tck.benchmarks;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.CHILD_KEY_WITHOUT_JOIN;
import static com.rey.modelquery.jpa.DifferentialHooks.Reference.FLAT_AND_DIRECT_MAPPING;
import static com.rey.modelquery.jpa.DifferentialHooks.Reference.PRIMARY_KEY_FIRST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.rey.modelquery.core.Limit;
import com.rey.modelquery.jpa.DifferentialHooks.Mapping;
import com.rey.modelquery.jpa.DifferentialHooks.Reference;
import com.rey.modelquery.tck.benchmarks.BenchmarkReferenceCheck.Observation;
import com.rey.modelquery.tck.benchmarks.BenchmarkDatabase.StatementCapture;
import com.rey.modelquery.tck.benchmarks.FetchPlanBenchmark.FpState;
import jakarta.persistence.metamodel.EntityType;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.apache.commons.logging.LogFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.openjdk.jmh.annotations.Benchmark;
import org.springframework.beans.BeansException;
import org.springframework.core.SpringVersion;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Run explicitly with {@code -Pbenchmarks -Dtest=BenchmarkHarnessChecks}. */
class BenchmarkHarnessChecks {
    private static final String FULL_WITH_LINES = "full_d_planWithLines";
    private static final Map<String, Set<Reference>> SUPPORTED_PAIRS = Map.of(
            "full_b_parentOnlyNoPlan", Set.of(FLAT_AND_DIRECT_MAPPING),
            "full_c_parentPlanNoChild", Set.of(FLAT_AND_DIRECT_MAPPING),
            FULL_WITH_LINES, Set.of(FLAT_AND_DIRECT_MAPPING, CHILD_KEY_WITHOUT_JOIN),
            "page_b_parentOnlyNoPlan", Set.of(FLAT_AND_DIRECT_MAPPING),
            "page_d_planWithLines", Set.of(FLAT_AND_DIRECT_MAPPING, CHILD_KEY_WITHOUT_JOIN));

    @Test
    void ac_qa_09_validates_every_benchmark_route_and_switch_without_a_database() {
        var routes = Arrays.stream(FetchPlanBenchmark.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(Benchmark.class)).map(Method::getName).toList();
        assertThat(routes).containsAll(SUPPORTED_PAIRS.keySet());
        Stream.concat(routes.stream(), Stream.of("unknown_route", "")).forEach(route -> {
            for (Reference reference : Reference.values()) {
                var switches = new Reference[]{reference};
                if (SUPPORTED_PAIRS.getOrDefault(route, Set.of()).contains(reference)) {
                    BenchmarkReferenceCheck.requireSupported(route, switches);
                } else {
                    assertThatIllegalArgumentException()
                            .isThrownBy(() -> BenchmarkReferenceCheck.requireSupported(route, switches))
                            .withMessage("Unsupported benchmark route/switch pair: " + route + " / " + reference);
                }
            }
        });
    }

    @Test
    void ac_qa_09_rejects_a_mixed_list_with_an_unsupported_switch() {
        var mixed = FetchPlanBenchmark.referenceSwitches("CHILD_KEY_WITHOUT_JOIN, PRIMARY_KEY_FIRST");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> BenchmarkReferenceCheck.requireSupported(FULL_WITH_LINES, mixed))
                .withMessageContaining(FULL_WITH_LINES)
                .withMessageContaining(PRIMARY_KEY_FIRST.name());
    }

    @Test
    void ac_qa_09_preflight_rejects_identical_sql_and_mapping_dispatch() {
        var samePath = new Observation(Mapping.DIRECT_FETCH, List.of("select id from sale_line where sale_id = ?"));
        for (Reference reference : SUPPORTED_PAIRS.get(FULL_WITH_LINES)) {
            assertThatIllegalStateException()
                    .isThrownBy(() -> BenchmarkReferenceCheck.verify(FULL_WITH_LINES, new Reference[]{reference},
                            switches -> samePath))
                    .withMessageContaining(FULL_WITH_LINES)
                    .withMessageContaining(reference.name());
        }
    }

    @Test
    void ac_qa_09_child_key_preflight_rejects_sql_changes_that_keep_the_parent_join() {
        String joinedChildSql = "select s.id from sale_line l join sale s on s.id = l.sale_id where l.sale_id in ";
        var reference = new Observation(Mapping.DIRECT_FETCH, List.of(joinedChildSql + "(?, ?)"));
        var enabled = new Observation(Mapping.DIRECT_FETCH, List.of(joinedChildSql + "(?)"));

        assertThatIllegalStateException()
                .isThrownBy(() -> BenchmarkReferenceCheck.verify(FULL_WITH_LINES,
                        new Reference[]{CHILD_KEY_WITHOUT_JOIN},
                        switches -> switches.length == 0 ? enabled : reference))
                .withMessageContaining(CHILD_KEY_WITHOUT_JOIN.name());
    }

    @Test
    void ac_qa_09_preflight_rejects_switches_that_restore_both_signals_together() {
        String joined = "select s.id from sale_line l join sale s on s.id = l.sale_id";
        String unjoined = "select l.sale_id from sale_line l";
        var restored = new Observation(Mapping.GENERAL_LIST, List.of(joined));
        var references = new Reference[]{FLAT_AND_DIRECT_MAPPING, CHILD_KEY_WITHOUT_JOIN};

        assertThatIllegalStateException()
                .isThrownBy(() -> BenchmarkReferenceCheck.verify(FULL_WITH_LINES, references, switches ->
                        switches.length != 1 ? restored : switch (switches[0]) {
                            case FLAT_AND_DIRECT_MAPPING -> new Observation(Mapping.GENERAL_LIST, List.of(unjoined));
                            case CHILD_KEY_WITHOUT_JOIN -> new Observation(Mapping.DIRECT_FETCH, List.of(joined));
                            default -> throw new AssertionError(switches[0]);
                        }))
                .withMessageContaining("all requested switches")
                .withMessageContaining(FULL_WITH_LINES);
    }

    @Test
    void ac_qa_09_preflight_runs_every_supported_pair_and_both_switches_together() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:fetch-plan-reference-check");
        var capture = new StatementCapture();
        try (var connection = source.getConnection()) {
            seedSaleWithLine(connection);
            try (var factory = BenchmarkDatabase.createSessionFactory(source, capture)) {
                for (var entry : SUPPORTED_PAIRS.entrySet()) {
                    for (Reference reference : entry.getValue()) {
                        assertThat(FetchPlanBenchmarkRunner.verifiedRouteArgument(entry.getKey(),
                                new Reference[]{reference}, factory, capture))
                                .isEqualTo(FetchPlanBenchmarkRunner.PREFLIGHT_ROUTE_ARG + entry.getKey());
                    }
                    if (entry.getValue().size() > 1) {
                        var both = entry.getValue().toArray(Reference[]::new);
                        BenchmarkReferenceCheck.requireSupported(entry.getKey(), both);
                        assertThat(FetchPlanBenchmarkRunner.verifiedRouteArgument(
                                entry.getKey(), both, factory, capture))
                                .isEqualTo(FetchPlanBenchmarkRunner.PREFLIGHT_ROUTE_ARG + entry.getKey());
                    }
                }
            }
        }
    }

    @Test
    void emptyReferenceSwitchesKeepOptimisationsAndNamesSelectReferences() {
        assertThat(FetchPlanBenchmark.referenceSwitches("")).isEmpty();
        assertThat(FetchPlanBenchmark.referenceSwitches(" KEY_GROUPS, INLINE_COUNT,KEY_GROUPS "))
                .containsExactlyInAnyOrder(Reference.KEY_GROUPS, Reference.INLINE_COUNT);
    }

    @Test
    void unknownReferenceSwitchListsValidNames() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> FetchPlanBenchmark.referenceSwitches("BOGUS"))
                .withMessageContaining("BOGUS")
                .withMessageContaining(Arrays.toString(Reference.values()));
    }

    @Test
    void capturedBaselineInputsStayFixedWhenTheReferenceChangesChildSql() throws Exception {
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:fetch-plan-benchmark-baselines");
        var capture = new StatementCapture();
        try (var connection = dataSource.getConnection()) {
            seedSaleWithLine(connection);
            try (var factory = BenchmarkDatabase.createSessionFactory(dataSource, capture)) {
                var optimised = new FpState(new Reference[0]);
                optimised.sessions = factory;
                optimised.captureBaseline(capture);
                var baselineSql = List.copyOf(capture.captured());
                assertThat(baselineSql).hasSize(2);
                assertThat(optimised.childChunk).isEqualTo(1);

                var reference = new FpState(CHILD_KEY_WITHOUT_JOIN);
                reference.sessions = factory;
                reference.captureBaseline(capture);
                assertThat(reference.parentSql).isEqualTo(optimised.parentSql);
                assertThat(reference.pageSql).isEqualTo(optimised.pageSql);
                assertThat(reference.childChunk).isEqualTo(optimised.childChunk);
                assertThat(capture.captured()).containsExactlyElementsOf(baselineSql);

                capture.clear();
                var rows = FetchPlanBenchmark.inTx(reference,
                        ex -> ex.list(FetchPlanQueries.PARENT_WITH_LINES, Limit.unlimited()));
                assertThat(rows).hasSize(1);
                assertThat(rows.get(0).lines()).hasSize(1);
                assertThat(capture.captured()).hasSize(2);
                assertThat(capture.last()).isNotEqualTo(baselineSql.get(1));
            }
        }
    }

    private static void seedSaleWithLine(Connection connection) throws SQLException {
        BenchmarkDatabase.createTables(connection);
        try (var insert = connection.createStatement()) {
            insert.executeUpdate("insert into store values (1, 'S1', 'Store')");
            insert.executeUpdate("insert into terminal values (1, 1, 'T1')");
            insert.executeUpdate("insert into cashier values (1, 1, 'C1', 'Cashier')");
            insert.executeUpdate("insert into sale values (1, 'R1', 1, 1, 1, "
                    + "timestamp '2025-01-01 00:00:00', 'COMPLETED', 10, 0, 0, null, 1)");
            insert.executeUpdate("insert into sale_line values (1, 1, 1, 'SKU', 1, 10, 10)");
        }
    }

    @Test
    void releaseAndInformationalRoutesAreDisjointAndCoverEveryBenchmark() {
        var methods = Arrays.stream(FetchPlanBenchmark.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(Benchmark.class))
                .map(method -> FetchPlanBenchmark.class.getName() + "." + method.getName())
                .toList();
        var release = methods.stream().filter(Pattern.compile(FetchPlanBenchmarkRunner.RELEASE_ROUTES)
                .asMatchPredicate()).toList();
        var informational = methods.stream().filter(Pattern.compile(FetchPlanBenchmarkRunner.INFORMATIONAL_ROUTES)
                .asMatchPredicate()).toList();
        assertThat(methods).hasSize(15);
        assertThat(release).hasSize(11).doesNotContainAnyElementsOf(informational);
        assertThat(informational).hasSize(4).allSatisfy(name ->
                assertThat(name).containsAnyOf("jpaEntitiesJoinFetch", "jpaProjectionTwoQueries"));
    }

    @Test
    void springJdbcDependenciesMatchTheReleaseHarness() {
        for (var type : List.of(JdbcTemplate.class, PlatformTransactionManager.class, BeansException.class,
                SpringVersion.class, LogFactory.class)) {
            assertThat(type.getPackage().getImplementationVersion()).as(type.getName()).isEqualTo("6.2.3");
        }
    }

    @Test
    void benchmarkPersistenceUnitRegistersOnlyItsFixtureEntities() {
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:fetch-plan-benchmark-metamodel");
        try (var factory = BenchmarkDatabase.createSessionFactory(dataSource, null)) {
            assertThat(factory.getMetamodel().getEntities())
                    .<Class<?>>extracting(EntityType::getJavaType)
                    .containsExactlyInAnyOrder(PosEntities.Store.class, PosEntities.Terminal.class,
                            PosEntities.Cashier.class, PosEntities.Sale.class, PosEntities.SaleLine.class);
        }
    }
}
