package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.tck.harness.DifferentialDatabaseAssertions.assertCompleteKeyVariants;
import static com.rey.modelquery.tck.harness.DifferentialDatabaseAssertions.assertReclaimed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckTarget;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestExecutionExceptionHandler;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("Differential")
@Timeout(60)
@ExtendWith(GeneratedFixtureTest.TimeoutContext.class)
class GeneratedFixtureTest {

    private static final Map<String, List<String>> NULLABLE_COLUMNS = Map.of(
            "diff_customer", List.of("code", "segment"),
            "diff_order", List.of("customer_id", "second_customer_id", "sort_key", "status", "amount", "placed_at",
                    "group_key"),
            "diff_item", List.of("order_id", "group_key", "product_code", "amount", "key_tenant"),
            "diff_order_tags", List.of("tag"),
            "diff_order_labels", List.of("label_value"),
            "diff_key", List.of("label"),
            "diff_product", List.of("label"));

    static Stream<Arguments> targetsAndSeeds() {
        var seeds = DifferentialSeeds.forFixture(DifferentialSeeds.configured(),
                System.getProperty("tck.differential.seed"));
        return TckTarget.selected().stream().flatMap(target -> seeds.stream().map(seed -> Arguments.of(target, seed)));
    }

    @ParameterizedTest(name = "{0} seed={1} scale=S")
    @MethodSource("targetsAndSeeds")
    void ac_qa_08_generated_shapes_are_present(TckTarget target, long seed) throws Exception {
        try (var fixture = GeneratedFixture.of(target, seed, GeneratedFixture.Scale.S)) {
            try (var connection = fixture.database().getConnection()) {
                assertAll(fixture.context(),
                        () -> assertNulls(connection, fixture.context()),
                        () -> assertOrdersAndChildren(connection, fixture.context()),
                        () -> assertKeysAndStrings(connection, fixture.context()),
                        () -> assertCompleteKeyVariants(fixture.database(), fixture.context()),
                        () -> assertDiscriminators(connection, fixture.context()),
                        () -> assertCorrelatedShape(connection, fixture.context()),
                        () -> assertMappedShapes(fixture));
            }
        } catch (Exception failure) {
            throw checkFailure(target, seed, GeneratedFixture.Scale.S, failure);
        }
    }

    private static void assertNulls(Connection connection, String context) throws SQLException {
        for (var table : NULLABLE_COLUMNS.entrySet()) {
            for (String column : table.getValue()) {
                String sql = "select count(*) from " + table.getKey() + " where " + column + " is null";
                assertThat(count(connection, sql))
                        .as("%s NULL in %s.%s", context, table.getKey(), column).isPositive();
            }
        }
    }

    private static void assertOrdersAndChildren(Connection connection, String context) throws SQLException {
        assertThat(count(connection, "select count(*) from diff_item")).as("%s items", context).isEqualTo(2_400);
        assertThat(count(connection, """
                select max(n) from (select count(*) n from diff_order where sort_key is not null group by sort_key) t
                """)).as("%s equal sort keys", context).isGreaterThan(2L * 64);
        assertThat(count(connection, """
                select count(*) from diff_order o where not exists (select 1 from diff_item i where i.order_id=o.id)
                """)).as("%s parents with no children", context).isPositive();
        assertThat(count(connection, """
                select count(*) from diff_order o where (select count(*) from diff_item i where i.order_id=o.id)=1
                """)).as("%s parents with one child", context).isPositive();
        assertThat(count(connection, """
                select max(n) from (
                    select count(*) n from diff_order o join diff_item i on i.order_id=o.id group by o.id
                ) t
                """)).as("%s parents with thousands of children", context).isGreaterThanOrEqualTo(2_048);
        assertThat(count(connection, """
                select count(*) from diff_customer c where not exists (select 1 from diff_order o
                    where o.customer_id=c.id or o.second_customer_id=c.id)
                """)).as("%s customers without orders", context).isPositive();
        assertThat(count(connection, """
                select count(*) from diff_order o where o.customer_id is not null
                    and not exists (select 1 from diff_customer c where c.id=o.customer_id)
                """)).as("%s dangling foreign keys", context).isPositive();
        assertThat(count(connection, """
                select count(*) from diff_item i join diff_order o on o.id=i.order_id where i.group_key<>o.group_key
                """)).as("%s children outside the parent group", context).isPositive();
        assertThat(count(connection, "select count(*) from (select group_key from diff_order group by group_key) t"))
                .as("%s groups before HAVING", context).isPositive();
        assertThat(count(connection, """
                select count(*) from (select group_key from diff_order group by group_key having count(*) >= 128) t
                """)).as("%s groups after HAVING", context).isZero();
    }

    private static void assertKeysAndStrings(Connection connection, String context) throws SQLException {
        assertThat(count(connection, """
                select count(*) from (select tenant from diff_key group by tenant having count(*)>1) t
                """)).as("%s composite keys with a shared first column", context).isPositive();
        for (String table : List.of("diff_customer", "diff_key")) {
            assertThat(strings(connection, "select code from " + table))
                    .as("%s case, trailing-space and wildcard values in %s", context, table)
                    .contains("Case", "case", "tail", "tail ", "%", "_", "\\");
        }
    }

    private static void assertDiscriminators(Connection connection, String context) throws SQLException {
        assertThat(strings(connection, "select kind from diff_product"))
                .as("%s populated discriminators", context).containsExactlyInAnyOrder("physical", "digital");
        assertThat(count(connection, "select count(*) from diff_product where kind='absent'"))
                .as("%s absent discriminator", context).isZero();
    }

    // RFC 0032 Part E: overlapping periods, sales matching many promotions or none, and colliding model keys.
    private static void assertCorrelatedShape(Connection connection, String context) throws SQLException {
        assertThat(count(connection, """
                select count(*) from diff_sale s where (select count(*) from diff_promotion p
                    where p.store_id=s.store_id and p.starts<=s.sold and p.ends>=s.sold)>1
                """)).as("%s sales matching overlapping promotions", context).isPositive();
        assertThat(count(connection, """
                select count(*) from diff_sale s where s.store_id is not null and not exists (select 1
                    from diff_promotion p where p.store_id=s.store_id and p.starts<=s.sold and p.ends>=s.sold)
                """)).as("%s sales matching no promotion", context).isPositive();
        assertThat(count(connection, "select count(*) from diff_sale where store_id is null"))
                .as("%s a sale without a store", context).isEqualTo(1);
        assertThat(count(connection, "select count(*) from diff_sale s join diff_sale t on t.id=s.alternate "
                + "where s.alternate<>s.id")).as("%s model keys colliding with other sales' ids", context).isPositive();
    }

    private static void assertMappedShapes(GeneratedFixture fixture) throws SQLException {
        try (var connection = fixture.database().getConnection()) {
            assertThat(count(connection, """
                    select count(*) from diff_order o join diff_customer c on c.id=o.customer_id where c.visible=false
                    """)).as("%s orders referencing invisible customers", fixture.context()).isPositive();
        }
        var configuration = new Configuration();
        for (var entity : GeneratedEntities.mappings()) {
            configuration.addAnnotatedClass(entity);
        }
        configuration.getProperties().put(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE,
                JoinTestSupport.dataSource(fixture.database()));
        configuration.getProperties().put(AvailableSettings.HBM2DDL_AUTO, "none");
        try (var factory = configuration.buildSessionFactory()) {
            factory.inSession(session -> assertAll(fixture.context(),
                    () -> assertThat(session.createQuery("""
                            select c.id from DifferentialOrder o join o.customer c where c.visible = false
                            """, Long.class).list()).as("%s restricted join targets", fixture.context()).isEmpty(),
                    () -> assertThat(session.createQuery("from DifferentialPhysical", GeneratedEntities.Physical.class)
                            .list()).as("%s populated physical subtype", fixture.context()).isNotEmpty(),
                    () -> assertThat(session.createQuery("from DifferentialDigital", GeneratedEntities.Digital.class)
                            .list()).as("%s populated digital subtype", fixture.context()).isNotEmpty(),
                    () -> assertThat(session.createQuery("from DifferentialAbsent", GeneratedEntities.Absent.class)
                            .list()).as("%s absent mapped subtype", fixture.context()).isEmpty()));
        }
    }

    @ParameterizedTest(name = "{0} seed={1} scale=S")
    @MethodSource("targetsAndSeeds")
    void ac_qa_08_generation_is_repeatable_and_databases_are_reclaimed(TckTarget target, long seed) throws Exception {
        try (var original = GeneratedFixture.of(target, seed, GeneratedFixture.Scale.S);
                var overlapping = GeneratedFixture.of(target, seed, GeneratedFixture.Scale.S)) {
            assertThat(overlapping.database().jdbcUrl()).as("%s distinct scratch URL", overlapping.context())
                    .isNotEqualTo(original.database().jdbcUrl());
            var first = rows(original);
            original.close();
            assertReclaimed(original.database(), original.context());
            original.close();
            assertThat(rows(overlapping)).as("%s all generated rows", overlapping.context()).isEqualTo(first);
        } catch (Exception failure) {
            throw checkFailure(target, seed, GeneratedFixture.Scale.S, failure);
        }
    }

    private static Map<String, Map<List<Object>, Long>> rows(GeneratedFixture fixture) throws SQLException {
        var tables = new HashMap<String, Map<List<Object>, Long>>();
        try (var connection = fixture.database().getConnection(); var statement = connection.createStatement()) {
            for (String table : NULLABLE_COLUMNS.keySet()) {
                var rows = new HashMap<List<Object>, Long>();
                try (var result = statement.executeQuery("select * from " + table)) {
                    int columns = result.getMetaData().getColumnCount();
                    while (result.next()) {
                        var row = new ArrayList<Object>(columns);
                        for (int column = 1; column <= columns; column++) {
                            row.add(result.getObject(column));
                        }
                        rows.merge(row, 1L, Long::sum);
                    }
                }
                tables.put(table, rows);
            }
        }
        return tables;
    }

    @ParameterizedTest(name = "{0} seed={1} scale=M")
    @MethodSource("targetsAndSeeds")
    @EnabledIfSystemProperty(named = "tck.differential", matches = "true")
    void ac_qa_08_medium_load_is_below_ten_seconds(TckTarget target, long seed) throws Exception {
        try (var fixture = GeneratedFixture.of(target, seed, GeneratedFixture.Scale.M)) {
            assertThat(countItems(fixture)).as("%s items", fixture.context()).isEqualTo(50_000);
            System.out.println("LOAD " + fixture.context() + " millis=" + fixture.loadTime().toMillis());
            assertThat(fixture.loadTime()).as("%s schema and load time", fixture.context())
                    .isLessThan(Duration.ofSeconds(10));
        } catch (Exception failure) {
            throw checkFailure(target, seed, GeneratedFixture.Scale.M, failure);
        }
    }

    private static long countItems(GeneratedFixture fixture) throws SQLException {
        try (var connection = fixture.database().getConnection()) {
            return count(connection, "select count(*) from diff_item");
        }
    }

    private static long count(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private static Set<String> strings(Connection connection, String sql) throws SQLException {
        var values = new HashSet<String>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                values.add(rows.getString(1));
            }
        }
        return values;
    }

    private static AssertionError checkFailure(TckTarget target, long seed, GeneratedFixture.Scale scale,
            Exception failure) {
        return new AssertionError("seed=" + seed + " scale=" + scale + " vendor=" + target, failure);
    }

    static final class TimeoutContext implements TestExecutionExceptionHandler {
        @Override
        public void handleTestExecutionException(ExtensionContext context, Throwable failure) throws Throwable {
            if (failure instanceof TimeoutException) {
                throw new AssertionError(context.getDisplayName() + ": " + failure.getMessage(), failure);
            }
            throw failure;
        }
    }
}
