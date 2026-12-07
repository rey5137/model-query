package com.rey.modelquery.tck.benchmarks;

import static org.assertj.core.api.Assertions.assertThat;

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
