package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.DifferentialHooks.Reference;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.MysqlStreamingMode;
import com.rey.modelquery.jpa.spi.ProviderSupport.PhysicalKey;
import com.rey.modelquery.jpa.vendor.VendorResolver;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.KeyJoinDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import com.rey.modelquery.tck.src.KeyJoinFixture.OrderLine;
import com.rey.modelquery.tck.src.KeyJoinFixture.Sku;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class KeyJoinProofTest {

    record Row(Long id, Long skuId) {}

    private static final int MYSQL_CANT_REOPEN_TABLE = 1137;
    private static final TableField<OrderLine, OrderLine> LINES = TableField.root(OrderLine.class);
    private static final ColumnField<Row, OrderLine, String> CODE =
            ColumnField.of(Row.class, LINES, "skuCode", String.class);
    private static final OrderedColumnField<Row, OrderLine, Long> ID =
            ColumnField.of(Row.class, LINES, "id", Long.class);
    static final ModelQuery<OrderLine, Long, Row> CHECKED = query("code", KeyJoinValidation.CHECK);
    static final ModelQuery<OrderLine, Long, Row> TRUSTED = query("code", KeyJoinValidation.TRUST);

    static Stream<TckTarget> targets() {
        return KeyJoinFixture.targets();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_75_proved_key_uses_trust_sql_and_reference_keeps_both_checks(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch, statements)) {
            seed(factory);
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                var reference = DifferentialHooks.reference(executor, Reference.KEY_JOIN_PROOF);
                var rows = List.of(new Row(1L, 101L), new Row(2L, null));
                assertChecks(sql(reference, CHECKED, statements, rows));
                var trusted = sql(executor, TRUSTED, statements, rows);
                var checked = sql(executor, CHECKED, statements, rows);
                if (!KeyJoinDatabases.servesProof(target)) {
                    assertChecks(checked);
                } else {
                    assertThat(checked).containsExactlyElementsOf(trusted);
                }
                assertChecks(sql(reference, CHECKED, statements, rows));
            });
            factory.inSession(session -> assertChecks(sql(
                    ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults()),
                    CHECKED, statements, List.of(new Row(1L, 101L), new Row(2L, null)))));
        }
    }

    static Stream<Arguments> restrictedIndexes() {
        return targets().flatMap(target -> KeyJoinDatabases.restrictedIndexes(target).stream()
                .map(index -> Arguments.of(target, index)));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("restrictedIndexes")
    @org.junit.jupiter.api.condition.DisabledIfSystemProperty(named = "tck.h2-only", matches = "(?i)true")
    void ac_src_75_partial_expression_prefix_and_wider_indexes_keep_the_checks(TckTarget target, String index)
            throws SQLException {
        var statements = new ArrayList<String>();
        var jdbc = new KeyJoinJdbcCallsTest.JdbcCalls();
        try (var scratch = DifferentialDatabases.open(target); var factory = recordingFactory(
                jdbc.track(JoinTestSupport.dataSource(scratch.database())), statements)) {
            seed(factory);
            try (var connection = scratch.database().getConnection(); var ddl = connection.createStatement()) {
                ddl.executeUpdate("create unique index uq_names on mq_skus " + index);
            }
            var checked = query("name", KeyJoinValidation.CHECK);
            factory.inTransaction(session -> {
                jdbc.clear();
                var executed = sql(ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults()),
                        checked, statements, List.of(new Row(1L, null), new Row(2L, null)));
                String catalog = KeyJoinDatabases.uniqueIndexCatalog(target);
                assertThat(jdbc.preparedSql.stream().filter(sql -> sql.contains(catalog))).hasSize(1);
                assertThat(jdbc.calls).doesNotContain("rollback");
                assertChecks(executed);
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_75_mysql_temporary_index_cannot_prove_the_permanent_table(TckTarget target) throws SQLException {
        assumeTrue(KeyJoinDatabases.supportsTemporaryTableShadowingTest(target));
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), OrderLine.class, Sku.class);
                var connection = scratch.database().getConnection(); var ddl = connection.createStatement()) {
            ddl.executeUpdate("create temporary table mq_skus (name varchar(40) unique)");
            try {
                var key = new PhysicalKey("mq_skus", Set.of("name"));
                var vendor = VendorResolver.resolve(factory, Optional.empty(), MysqlStreamingMode.ROW_BY_ROW);
                var catalog = vendor.profile().keyCatalog().orElseThrow();
                var relation = catalog.resolve(connection, key).orElseThrow();
                assertThat(relation.hasUniqueIndex(connection)).isFalse();
            } finally {
                ddl.executeUpdate("drop temporary table mq_skus");
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_75_mysql_shadow_blocks_a_permanent_proof_for_both_mapping_names(TckTarget target)
            throws SQLException {
        assumeTrue(KeyJoinDatabases.supportsTemporaryTableShadowingTest(target));
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), OrderLine.class, Sku.class);
                var connection = scratch.database().getConnection(); var ddl = connection.createStatement()) {
            var vendor = VendorResolver.resolve(factory, Optional.empty(), MysqlStreamingMode.ROW_BY_ROW);
            var catalog = vendor.profile().keyCatalog().orElseThrow();
            String qualified = "`" + connection.getCatalog().replace("`", "``") + "`.`mq_skus`";
            var keys = List.of(new PhysicalKey("mq_skus", Set.of("code")), new PhysicalKey(qualified, Set.of("code")));
            for (var key : keys) {
                var relation = catalog.resolve(connection, key).orElseThrow();
                assertThat(relation.hasUniqueIndex(connection)).as(key.table()).isTrue();
            }
            ddl.executeUpdate("create temporary table mq_skus (id bigint primary key, code varchar(255) unique)");
            try {
                for (var key : keys) {
                    var relation = catalog.resolve(connection, key).orElseThrow();
                    assertThat(relation.hasUniqueIndex(connection)).as(key.table()).isFalse();
                }
            } finally {
                ddl.executeUpdate("drop temporary table mq_skus");
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_75_mysql_shadow_keeps_count_and_export_checks(TckTarget target) throws SQLException {
        assumeTrue(KeyJoinDatabases.supportsTemporaryTableShadowingTest(target));
        var jdbc = new KeyJoinJdbcCallsTest.JdbcCalls();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(jdbc.track(JoinTestSupport.dataSource(scratch.database())),
                        null, OrderLine.class, Sku.class)) {
            seed(factory);
            factory.inTransaction(session -> {
                session.doWork(connection -> {
                    try (var ddl = connection.createStatement()) {
                        ddl.executeUpdate("create temporary table mq_skus (id bigint primary key, code varchar(255),"
                                + " name varchar(255), region bigint)");
                    }
                });
                try {
                    session.doWork(connection -> {
                        try (var ddl = connection.createStatement()) {
                            ddl.executeUpdate("insert into mq_skus (id, code) values (10,'stored:A'), (20,'stored:B'),"
                                    + " (30,'stored:A')");
                        }
                    });
                    var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                    // The shadow breaks TRUST: the selected join repeats a row that the ordinary count skips.
                    assertThat(executor.list(TRUSTED, Limit.unlimited())).containsExactlyInAnyOrder(
                            new Row(1L, 10L), new Row(1L, 30L), new Row(2L, null));
                    assertThat(executor.count(TRUSTED)).isEqualTo(2);
                    assertThat(executor.count(customized(KeyJoinValidation.TRUST))).isEqualTo(3);
                    var exported = new ArrayList<Row>();
                    String catalog = KeyJoinDatabases.uniqueIndexCatalog(target);
                    jdbc.clear();
                    assertAll(
                            () -> assertThatThrownBy(() -> executor.count(CHECKED))
                                    .satisfies(KeyJoinProofTest::assertShadowedReadFailure),
                            () -> assertThatThrownBy(() -> executor.export(CHECKED, ExportOptions.of(1),
                                    Function.identity(), exported::add))
                                    .satisfies(KeyJoinProofTest::assertShadowedReadFailure),
                            () -> assertThat(exported).isEmpty(),
                            () -> assertThat(jdbc.preparedSql).filteredOn(sql -> sql.contains(catalog)).hasSize(1));
                } finally {
                    session.doWork(connection -> {
                        try (var ddl = connection.createStatement()) {
                            ddl.executeUpdate("drop temporary table mq_skus");
                        }
                    });
                }
            });
        }
    }

    private static void assertShadowedReadFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getErrorCode() == MYSQL_CANT_REOPEN_TABLE) {
                return;
            }
        }
        throw new AssertionError("Expected MySQL error " + MYSQL_CANT_REOPEN_TABLE + ": Can't reopen table", failure);
    }

    private static void assertChecks(List<String> sql) {
        assertThat(sql.get(0)).contains("select count(");
        assertThat(sql.get(1)).contains("count(distinct");
    }

    private static List<String> sql(ModelQueryExecutor<OrderLine> executor, ModelQuery<OrderLine, Long, Row> query,
            List<String> statements, List<Row> expected) {
        statements.clear();
        assertThat(executor.list(query, Limit.of(2))).containsExactlyElementsOf(expected);
        assertThat(executor.list(query, Limit.unlimited())).containsExactlyElementsOf(expected);
        assertThat(statements).hasSize(2);
        return List.copyOf(statements);
    }

    private static SessionFactory recordingFactory(DifferentialDatabases scratch, List<String> statements) {
        return recordingFactory(JoinTestSupport.dataSource(scratch.database()), statements);
    }

    private static SessionFactory recordingFactory(DataSource source, List<String> statements) {
        return KeyJoinFixture.factory(source, sql -> {
            statements.add(SqlSnapshots.normalize(sql));
            return sql;
        }, OrderLine.class, Sku.class);
    }

    static void seed(SessionFactory factory) {
        factory.inTransaction(session -> {
            session.persist(new Sku(101L, "A", "visible"));
            session.persist(new Sku(102L, "B", "hidden"));
            session.persist(new OrderLine(1L, "stored:A"));
            session.persist(new OrderLine(2L, "orphan"));
        });
    }

    private static ModelQuery<OrderLine, Long, Row> query(String attribute, KeyJoinValidation validation) {
        return queryBuilder(attribute, validation, false).build();
    }

    static ModelQuery<OrderLine, Long, Row> customized(KeyJoinValidation validation) {
        return queryBuilder("code", validation, false).customize((spec, ctx, criteria, cb, phase) -> { }).build();
    }

    static ModelQuery.Builder<OrderLine, Long, Row> queryBuilder(String attribute, KeyJoinValidation validation,
            boolean toMany) {
        var sku = EntityJoin.ofKey("sku", Sku.class, JoinKind.LEFT, Uniqueness.ASSERTED, validation,
                List.of(EntityJoin.onKey(CODE, attribute)));
        var skuId = ColumnField.of(Row.class, sku.root(), "id", Long.class);
        var selection = SelectSet.of(ID, skuId);
        if (toMany) {
            var children = TableField.<OrderLine, OrderLine>join(LINES, "children", JoinType.LEFT);
            selection = SelectSet.of(ID, skuId, ColumnField.of(Row.class, children, "id", Long.class));
        }
        return ModelQuery.builder(LINES, row -> new Row(row.get(ID), row.get(skuId)))
                .joinEntity(sku).select(selection).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc());
    }
}
