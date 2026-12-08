package com.rey.modelquery.tck.benchmarks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.rey.modelquery.core.Limit;
import com.rey.modelquery.jpa.DifferentialHooks.Reference;
import com.rey.modelquery.tck.benchmarks.BenchmarkDatabase.StatementCapture;
import com.rey.modelquery.tck.benchmarks.FetchPlanBenchmark.FpState;
import jakarta.persistence.metamodel.EntityType;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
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
            BenchmarkDatabase.createTables(connection);
            try (var insert = connection.createStatement()) {
                insert.executeUpdate("insert into store values (1, 'S1', 'Store')");
                insert.executeUpdate("insert into terminal values (1, 1, 'T1')");
                insert.executeUpdate("insert into cashier values (1, 1, 'C1', 'Cashier')");
                insert.executeUpdate("insert into sale values (1, 'R1', 1, 1, 1, "
                        + "timestamp '2025-01-01 00:00:00', 'COMPLETED', 10, 0, 0, null, 1)");
                insert.executeUpdate("insert into sale_line values (1, 1, 1, 'SKU', 1, 10, 10)");
            }
            try (var factory = BenchmarkDatabase.createSessionFactory(dataSource, capture)) {
                var optimised = new FpState(new Reference[0]);
                optimised.sessions = factory;
                optimised.captureBaseline(capture);
                var baselineSql = List.copyOf(capture.captured());
                assertThat(baselineSql).hasSize(2);
                assertThat(optimised.childChunk).isEqualTo(1);

                var reference = new FpState(Reference.CHILD_KEY_WITHOUT_JOIN);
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
