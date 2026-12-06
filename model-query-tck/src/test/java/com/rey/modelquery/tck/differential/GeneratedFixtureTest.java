package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("Differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@Timeout(30)
class GeneratedFixtureTest {
    static LongStream seeds() {
        String single = System.getProperty("tck.differential.seed");
        return single == null ? LongStream.of(GeneratedFixture.PR_SEEDS) : LongStream.of(Long.parseLong(single));
    }

    @ParameterizedTest(name = "seed={0} scale=S")
    @MethodSource("seeds")
    void ac_exe_18_generated_shapes_are_present(long seed) throws Exception {
        try (var fixture = GeneratedFixture.of(seed, GeneratedFixture.Scale.S)) {
            var counts = fixture.census();
            counts.forEach((shape, count) -> {
                if (!shape.equals("absent subtype") && !shape.equals("groups after impossible having")) {
                    assertThat(count).as("%s shape=%s", fixture.context(), shape).isPositive();
                }
            });
            assertThat(counts.get("items")).as(fixture.context()).isEqualTo(2_400);
            assertThat(counts.get("ties")).as(fixture.context()).isGreaterThan(128);
            assertThat(counts.get("long tail")).as(fixture.context()).isGreaterThanOrEqualTo(2_048);
            for (String table : java.util.List.of("diff_customer", "diff_key")) {
                assertThat(counts.get(table + " case twins")).as(fixture.context()).isEqualTo(2);
                assertThat(counts.get(table + " trailing twins")).as(fixture.context()).isEqualTo(2);
                assertThat(counts.get(table + " wildcards")).as(fixture.context()).isEqualTo(3);
            }
            assertThat(counts.get("present subtypes")).as(fixture.context()).isEqualTo(2);
            assertThat(counts.get("absent subtype")).as(fixture.context()).isZero();
            assertThat(counts.get("groups after impossible having")).as(fixture.context()).isZero();
            try (var factory = fixture.sessionFactory()) {
                factory.inSession(session -> {
                    assertThat(session.createQuery("from DifferentialAbsent", GeneratedEntities.Absent.class).list())
                            .as(fixture.context()).isEmpty();
                    assertThat(session.createQuery("from DifferentialProduct", GeneratedEntities.Product.class).list())
                            .as(fixture.context()).hasSize(2);
                    assertThat(session.createQuery("from DifferentialCustomer where id=2",
                            GeneratedEntities.Customer.class).list()).as(fixture.context()).isEmpty();
                });
            }
            System.out.println("CENSUS " + fixture.context() + " " + counts);
        }
    }

    @Test
    void ac_exe_18_generation_is_repeatable_and_databases_are_reclaimed() throws Exception {
        long seed = seeds().findFirst().orElseThrow();
        Map<String, Long> first;
        String url;
        try (var fixture = GeneratedFixture.of(seed, GeneratedFixture.Scale.S)) {
            first = fixture.census();
            url = fixture.database().jdbcUrl();
        }
        try (var connection = DriverManager.getConnection(url, "sa", "");
                var statement = connection.createStatement()) {
            var rows = statement.executeQuery("select count(*) from information_schema.tables "
                    + "where table_name='DIFF_ORDER'");
            rows.next();
            assertThat(rows.getLong(1)).as("seed=%s scale=S database reclaimed", seed).isZero();
        }
        try (var fixture = GeneratedFixture.of(seed, GeneratedFixture.Scale.S)) {
            assertThat(fixture.census()).as(fixture.context()).isEqualTo(first);
        }
    }

    @ParameterizedTest(name = "seed={0} scale=M")
    @MethodSource("seeds")
    void ac_exe_18_medium_load_is_below_ten_seconds(long seed) throws Exception {
        try (var fixture = GeneratedFixture.of(seed, GeneratedFixture.Scale.M)) {
            assertThat(fixture.census().get("items")).as(fixture.context()).isEqualTo(50_000);
            assertThat(fixture.loadTime().toMillis()).as(fixture.context()).isLessThan(10_000);
            System.out.println("LOAD " + fixture.context() + " millis=" + fixture.loadTime().toMillis());
        }
    }

    @Test
    void ac_exe_18_census_observes_actual_strings_instead_of_reserved_ids() throws Exception {
        long seed = seeds().findFirst().orElseThrow();
        try (var fixture = GeneratedFixture.of(seed, GeneratedFixture.Scale.S);
                var connection = fixture.database().getConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("update diff_customer set code='ordinary' where id in (5,6,7)");
            statement.executeUpdate("update diff_key set code='ordinary' where tenant>1");
            var counts = fixture.census();
            assertThat(counts.get("diff_customer wildcards")).as(fixture.context()).isZero();
            assertThat(counts.get("diff_key wildcards")).as(fixture.context()).isZero();
            assertThat(counts.get("diff_key case twins")).as(fixture.context()).isZero();
            assertThat(counts.get("diff_key trailing twins")).as(fixture.context()).isZero();
        }
    }

    @Test
    void ac_exe_18_concurrent_h2_fixtures_are_isolated_and_duplicate_close_is_safe() throws Exception {
        long seed = seeds().findFirst().orElseThrow();
        try (var first = GeneratedFixture.of(seed, GeneratedFixture.Scale.S);
                var second = GeneratedFixture.of(seed, GeneratedFixture.Scale.S)) {
            assertThat(first.database().jdbcUrl()).as(first.context()).isNotEqualTo(second.database().jdbcUrl());
            first.close();
            first.close();
            assertThat(second.census().get("items")).as(second.context()).isEqualTo(2_400);
        }
    }
}
