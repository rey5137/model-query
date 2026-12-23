package com.rey.modelquery.tck.src;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.KEY_JOIN_PROOF;
import static com.rey.modelquery.jpa.DifferentialHooks.reference;
import static com.rey.modelquery.tck.src.KeyJoinFixture.seed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnConverter;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.OrderField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.Phase;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.RowMapper;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.TrustedKey;
import com.rey.modelquery.core.UniqueKey;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.TrustedKeyAudit;
import com.rey.modelquery.jpa.vendor.TrustedKeyScans;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.portability.PortabilityCheck;
import com.rey.modelquery.portability.Target;
import com.rey.modelquery.tck.fch.FetchTestSupport;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.portability.NoSourceProviderSupport;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import com.rey.modelquery.tck.src.KeyJoinFixture.OrderLine;
import com.rey.modelquery.tck.src.KeyJoinFixture.Sku;
import com.rey.modelquery.tck.vnd.VendorAggregates;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Selection;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.Predicate;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.SessionFactory;
import org.hibernate.query.sqm.tree.predicate.SqmInListPredicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class KeyJoinExecutionTest {

    record Row(Long id, Long targetId, String name, List<Row> children) {
        Row(Long id, Long targetId, String name) {
            this(id, targetId, name, List.of());
        }
    }

    static final class KeySource {}

    private static final TableField<OrderLine, OrderLine> LINES = TableField.root(OrderLine.class);
    private static final OrderedColumnField<Row, OrderLine, Long> ID =
            ColumnField.of(Row.class, LINES, "id", Long.class);
    private static final ColumnField<Row, OrderLine, String> CODE =
            ColumnField.of(Row.class, LINES, "skuCode", String.class);
    private static final ColumnField<Row, OrderLine, String> KEY =
            ColumnField.of(Row.class, LINES, "skuKey", String.class);
    private static final ColumnField<KeySource, OrderLine, Long> SOURCE_ID =
            ColumnField.of(KeySource.class, LINES, "id", Long.class).named("id");
    private static final ColumnField<KeySource, OrderLine, String> SOURCE_KEY =
            ColumnField.of(KeySource.class, LINES, "skuKey", String.class).named("skuCode");
    private static final SourceQuery<KeySource> KEYS = SourceQuery.builder(KeySource.class, LINES,
            SelectSet.of(SOURCE_ID, SOURCE_KEY), PrimaryKey.of(SOURCE_ID)).where(f -> f.lt(SOURCE_ID, 5L)).build();
    private static final SourceJoin<Row, KeySource> SOURCE = SourceJoin.of("keys", KeySource.class,
            JoinKind.LEFT, List.of(SourceJoin.on(ID, SOURCE_ID)));
    private static final String NATIVE_ROWS = "select l.id, s.id, s.name from mq_sku_order_lines l ";
    private static final String NATIVE_SOURCE =
            "left join (select id, sku_code from mq_sku_order_lines where id < 5) k on k.id = l.id ";
    private static final String NATIVE_KEY_ON = " join mq_skus s on s.code = ";
    private static final Pattern KEY_ON = Pattern.compile("\\bjoin mq_skus (\\w+) on \\(*\\s*"
            + "(?:\\1\\.code\\s*=\\s*\\w+\\.sku_code|\\w+\\.sku_code\\s*=\\s*\\1\\.code)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ROW_KEY_CHECK = Pattern.compile(
            "\\(select count\\((?:1|\\*)\\) from mq_skus \\w+ where ([^)]*)\\)");
    private static final Pattern SINGLE_KEY_CHECK = Pattern.compile("count\\(distinct \\w+\\.code\\)");
    private static final Pattern COMPOSITE_KEY_CHECK = Pattern.compile(
            "exists\\s*\\(select .*? from mq_skus \\w+ where .*?"
                    + " group by \\w+\\.name,\\s*\\w+\\.region having count\\(");
    private static final Pattern KEY_CHECK_SOURCE = Pattern.compile("end\\) (\\w+)\\((\\w+),(\\w+)\\) left join ");

    static Stream<TckTarget> targets() {
        return KeyJoinFixture.targets();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_71_source_anchors_and_key_on_terms_match_native_sql(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            statements.clear();
            var db = scratch.database();
            for (var kind : JoinKind.values()) {
                var expected = nativeRows(db, NATIVE_ROWS + NATIVE_SOURCE + kind + NATIVE_KEY_ON
                        + "k.sku_code order by l.id");
                assertThat(expected).hasSize(kind == JoinKind.LEFT ? 5 : 2);
                var join = keyJoin(ColumnField.over(Row.class, SOURCE.root(), SOURCE_KEY), kind);
                var query = queryBuilder(join).joinSource(SOURCE, KEYS).build();
                factory.inSession(session -> {
                    var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                    assertThat(executor.list(query, Limit.unlimited())).containsExactlyElementsOf(expected);
                    assertThat(executor.count(query)).isEqualTo(expected.size());
                });
            }

            var key = keyJoin(KEY, JoinKind.LEFT);
            var name = ColumnField.of(Row.class, key.root(), "name", String.class);
            var filtered = queryBuilder(key).joinFilter(key, f -> f.ne(name, "hidden")).build();
            var conditional = queryBuilder(key.when(ID, 2L)).build();
            var filteredRows = nativeRows(db, NATIVE_ROWS + "left" + NATIVE_KEY_ON
                    + "l.sku_code and s.name <> 'hidden' order by l.id");
            var conditionalRows = nativeRows(db, NATIVE_ROWS + "left" + NATIVE_KEY_ON
                    + "l.sku_code and l.id = 2 order by l.id");
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.list(filtered, Limit.unlimited())).containsExactlyElementsOf(filteredRows);
                assertThat(executor.list(conditional, Limit.unlimited())).containsExactlyElementsOf(conditionalRows);
            });
            SqlSnapshots.assertMatches(db, "key-join-on-terms", statements);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_71_every_executor_statement_keeps_the_key_on(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            statements.clear();
            var db = scratch.database();
            for (var kind : JoinKind.values()) {
                var expected = nativeRows(db, NATIVE_ROWS + kind + NATIVE_KEY_ON + "l.sku_code order by l.id");
                assertThat(expected).hasSize(kind == JoinKind.LEFT ? 5 : 3);
                var key = keyJoin(KEY, kind);
                factory.inTransaction(session -> readEveryPath(
                        reference(ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults()),
                                KEY_JOIN_PROOF),
                        key, expected, statements));
                assertThat(statements).isNotEmpty().allSatisfy(sql -> assertThat(sql).containsPattern(KEY_ON));
                SqlSnapshots.assertMatches(db, "key-join-on-reads-" + kind.name().toLowerCase(Locale.ROOT), statements);
                statements.clear();
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_71_fetch_parent_and_plain_and_through_children_keep_the_key_on(TckTarget target)
            throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            statements.clear();
            var db = scratch.database();
            for (var kind : JoinKind.values()) {
                String joined = NATIVE_ROWS + kind + NATIVE_KEY_ON + "l.sku_code";
                var parent = nativeRows(db, joined + " where l.id = 1");
                var plain = nativeRows(db, joined + " where l.parent_id = 1 order by l.id");
                var through = nativeRows(db, joined
                        + " join mq_sku_order_lines p on p.id = l.parent_id where p.id = 1 order by l.id");
                assertThat(parent).hasSize(1);
                assertThat(plain).hasSize(kind == JoinKind.LEFT ? 3 : 1);
                assertThat(through).containsExactlyElementsOf(plain);
                var query = queryBuilder(keyJoin(KEY, kind)).where(f -> f.eq(ID, 1L)).build();
                var plan = FetchPlan.of(query.select());
                factory.inSession(session -> {
                    var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                    var plainQuery = query.withFetch(plan.child(children(false, kind), plan));
                    var throughQuery = query.withFetch(plan.child(children(true, kind), plan));
                    assertThat(executor.one(plainQuery)).contains(withChildren(parent.get(0), plain));
                    assertThat(executor.one(throughQuery)).contains(withChildren(parent.get(0), through));
                });
                assertThat(statements).hasSize(4).allSatisfy(sql -> assertThat(sql).containsPattern(KEY_ON));
                SqlSnapshots.assertMatches(db, "key-join-on-fetch-" + kind.name().toLowerCase(Locale.ROOT), statements);
                statements.clear();
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_72_pairs_match_database_values_and_do_not_match_null(TckTarget target) throws SQLException {
        try (var database = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(database.database(), OrderLine.class, Sku.class)) {
            factory.inTransaction(session -> {
                session.persist(new OrderLine(1, "stored:A"));
                session.persist(new OrderLine(2, "A"));
                session.persist(new OrderLine(3, null));
                session.persist(new Sku(101, "A", "matched"));
                session.persist(new Sku(102, null, "null key"));
            });

            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                for (var validation : KeyJoinValidation.values()) {
                    assertThat(executor.list(query(JoinKind.LEFT, validation), Limit.unlimited())).containsExactly(
                            new Row(1L, 101L, "matched"), new Row(2L, null, null), new Row(3L, null, null));
                    assertThat(executor.list(query(JoinKind.INNER, validation), Limit.unlimited()))
                            .containsExactly(new Row(1L, 101L, "matched"));
                }
            });
        }
    }

    static final class SkuSource {}

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_84_a_join_on_a_converted_key_matches_only_from_a_column_converted_alike(TckTarget target)
            throws SQLException {
        var statements = new ArrayList<String>();
        TableField<Sku, Sku> skus = TableField.root(Sku.class);
        var code = ColumnField.of(SkuSource.class, skus, "code", String.class).named("code");
        var skuName = ColumnField.of(SkuSource.class, skus, "name", String.class).named("name");
        var source = SourceQuery.builder(SkuSource.class, skus, SelectSet.of(code, skuName), PrimaryKey.of(code))
                .build();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.list(queryBuilder(keyJoin(KEY, JoinKind.INNER)).build(), Limit.unlimited()))
                        .containsExactly(new Row(1L, 101L, "visible"), new Row(2L, 102L, "hidden"),
                                new Row(5L, 101L, "visible"));
                assertThat(executor.list(onSource(KEY, code, skuName, source), Limit.unlimited())).containsExactly(
                        new Row(1L, null, "visible"), new Row(2L, null, "hidden"), new Row(5L, null, "visible"));

                statements.clear();
                assertThatThrownBy(() -> executor.list(queryBuilder(keyJoin(CODE, JoinKind.INNER)).build(),
                        Limit.unlimited())).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1911))
                        .hasMessageContaining("do not store their values alike");
                assertThatThrownBy(() -> executor.list(onSource(CODE, code, skuName, source), Limit.unlimited()))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1910))
                        .hasMessageContaining("do not store their values alike");
                assertThat(statements).isEmpty();
            });
        }
    }

    private static ModelQuery<OrderLine, Object, Row> onSource(ColumnField<Row, OrderLine, String> anchor,
            ColumnField<SkuSource, Sku, String> code, ColumnField<SkuSource, Sku, String> skuName,
            SourceQuery<SkuSource> source) {
        var join = SourceJoin.of("skus", SkuSource.class, JoinKind.INNER, List.of(SourceJoin.on(anchor, code)));
        var name = ColumnField.over(Row.class, join.root(), skuName);
        return ModelQuery.builder(LINES, row -> new Row(row.get(ID), null, row.get(name)))
                .joinSource(join, source).select(SelectSet.of(ID, name)).orderBy(ID.asc()).build();
    }

    private static ModelQuery<OrderLine, Long, Row> query(JoinKind kind, KeyJoinValidation validation) {
        var sku = EntityJoin.ofKey("sku", Sku.class, kind, Uniqueness.DECLARED, validation,
                List.of(EntityJoin.onKey(KEY, "code")));
        return queryBuilder(sku).build();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_73_bounded_reads_report_the_checked_join_before_mapping(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            duplicateTargetNames(factory);
            var join = byTargetName(KeyJoinValidation.CHECK);
            var mapped = new AtomicInteger();
            var query = queryBuilder(join, mapped).build();
            var duplicate = queryBuilder(join, mapped).where(f -> f.eq(ID, 2L)).build();
            var twoStep = queryBuilder(join, mapped).primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
            var keyset = queryBuilder(join, mapped).keyset().build();
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertUnmappedDuplicate(mapped, () -> executor.list(duplicate, Limit.of(1)));
                assertUnmappedDuplicate(mapped, () -> executor.stream(duplicate, Limit.of(1), Stream::count));
                assertUnmappedDuplicate(mapped, () -> executor.first(duplicate));
                assertUnmappedDuplicate(mapped, () -> executor.one(duplicate));
                assertUnmappedDuplicate(mapped, () -> executor.one(query, 2L));
                assertUnmappedDuplicate(mapped, () -> executor.byKeys(query, List.of(2L)));
                assertUnmappedDuplicate(mapped,
                        () -> executor.page(query, PageSpec.ofOffset(0, 1), CountMode.NO_COUNT));
                assertStatementDuplicate("skuByName", "name",
                        () -> executor.page(query, PageSpec.ofOffset(1, 1), CountMode.COUNT));
                assertStatementDuplicate("skuByName", "name",
                        () -> executor.page(query, PageSpec.ofOffset(1, 1), CountMode.INLINE_COUNT));
                assertThat(mapped).as("mapper invocations before MQ2213").hasValue(0);
                assertUnmappedDuplicate(mapped, () -> executor.page(keyset, KeysetSpec.first(1)));
                assertUnmappedDuplicate(mapped,
                        () -> executor.page(twoStep, PageSpec.ofOffset(1, 1), CountMode.NO_COUNT));

                statements.clear();
                var trust = queryBuilder(byTargetName(KeyJoinValidation.TRUST)).where(f -> f.eq(ID, 2L)).build();
                assertThat(executor.first(trust)).isPresent();
                assertThat(statements).singleElement().asString().doesNotContain("select count(");
                statements.clear();
                assertThat(executor.list(trust, Limit.unlimited())).hasSize(2);
                assertThat(statements).singleElement().asString().doesNotContain("select count(");
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_fch_02_child_key_joins_are_checked_before_deduplication(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var join = byTargetName(KeyJoinValidation.CHECK);
            var parent = queryBuilder(join).where(f -> f.eq(ID, 1L)).build();
            var plan = FetchPlan.of(parent.select());
            var mapped = new AtomicInteger();
            var plain = parent.withFetch(plan.child(children(false, join, mapped), plan));
            var through = parent.withFetch(plan.child(children(true, join, mapped), plan));
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                for (var query : List.of(plain, through)) {
                    assertThat(executor.one(query).orElseThrow().children()).extracting(Row::id)
                            .containsExactly(2L, 3L, 4L);
                }
            });
            duplicateTargetNames(factory);
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                for (var query : List.of(plain, through)) {
                    mapped.set(0);
                    statements.clear();
                    assertUnmappedDuplicate(mapped, () -> executor.one(query));
                    assertThat(statements).hasSize(2);
                }
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_73_source_anchor_checks_only_targets_matching_the_key_on(TckTarget target) throws SQLException {
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), OrderLine.class, Sku.class)) {
            seed(factory);
            duplicateTargetNames(factory);
            // The name is stored plain, so its anchor is too (R-COL-14).
            var code = ColumnField.of(KeySource.class, LINES, "skuCode", String.class).named("skuCode");
            var codes = SourceQuery.builder(KeySource.class, LINES, SelectSet.of(SOURCE_ID, code),
                    PrimaryKey.of(SOURCE_ID)).where(f -> f.lt(SOURCE_ID, 5L)).build();
            var anchor = ColumnField.over(Row.class, SOURCE.root(), code);
            var key = EntityJoin.ofKey("skuByName", Sku.class, JoinKind.LEFT, Uniqueness.ASSERTED,
                    KeyJoinValidation.CHECK, List.of(EntityJoin.onKey(anchor, "name"))).when(ID, 2L);
            var mapped = new AtomicInteger();
            var builder = queryBuilder(key, mapped).joinSource(SOURCE, codes).where(f -> f.eq(ID, 2L));
            var duplicate = builder.build();
            var targetId = ColumnField.of(Row.class, key.root(), "id", Long.class);
            var filtered = builder.joinFilter(key, f -> f.eq(targetId, 103L)).build();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertUnmappedDuplicate(mapped, () -> executor.first(duplicate));
                assertThat(executor.first(filtered)).contains(new Row(2L, 103L, "stored:B"));
                assertThat(mapped).hasValue(1);
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_73_guard_normalizes_distinct_rows_and_uses_free_aliases(TckTarget target) throws SQLException {
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), new ArrayList<>())) {
            seed(factory);
            duplicateTargetNames(factory);
            var join = byTargetName(KeyJoinValidation.CHECK);
            var targetId = ColumnField.of(Row.class, join.root(), "id", Long.class);
            var parentId = ColumnField.of(Row.class, LINES, "parentId", Long.class);
            var when = join.when(ID, 2L);
            var distinct = ModelQuery.builder(LINES, row -> new Row(row.get(parentId), null, null))
                    .joinEntity(when).joinFilter(when, f -> f.ne(targetId, 104L))
                    .select(SelectSet.of(parentId)).where(f -> f.eq(parentId, 1L))
                    .customize((spec, joins, criteria, cb, phase) -> criteria.distinct(true)).build();
            var mapped = new AtomicInteger();
            var aliased = queryBuilder(join, mapped).customize((spec, joins, criteria, cb, phase) -> {
                var selected = new ArrayList<Selection<?>>(criteria.getSelection().getCompoundSelectionItems());
                var id = criteria.getRoots().iterator().next().<Long>get("id");
                selected.add(cb.abs(id).alias("MQKEYMATCHES0"));
                selected.add(cb.neg(id).alias("mqKeyAnchor0"));
                criteria.multiselect(selected);
            }).build();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.one(distinct)).contains(new Row(1L, null, null));
                assertUnmappedDuplicate(mapped,
                        () -> executor.page(aliased, PageSpec.ofOffset(1, 1), CountMode.NO_COUNT));
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_exe_32_a_distinct_count_reads_its_rows_beside_the_key_checks(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var name = ColumnField.of(Row.class, LINES, "skuCode", String.class);
            var join = byTargetName(KeyJoinValidation.CHECK);
            var parentId = ColumnField.of(Row.class, LINES, "parentId", Long.class);
            // Lines 2 to 4 share a parent and lines 1 and 5 have none.
            var distinct = ModelQuery.builder(LINES, row -> new Row(row.get(parentId), null, null))
                    .joinEntity(join.when(ID, 2L)).select(SelectSet.of(parentId)).orderBy(parentId.asc())
                    .customize((spec, joins, criteria, cb, phase) -> criteria.distinct(true)).build();
            var none = ModelQuery.builder(LINES, row -> new Row(row.get(parentId), null, null))
                    .joinEntity(join).select(SelectSet.of(parentId)).where(f -> f.eq(name, "missing"))
                    .customize((spec, joins, criteria, cb, phase) -> criteria.distinct(true)).build();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.list(distinct, Limit.unlimited())).hasSize(2);
                statements.clear();
                assertThat(executor.count(distinct)).isEqualTo(2);
                assertThat(statements).singleElement().asString().contains("select distinct ")
                        .doesNotContain("count(*) from (select distinct ");
                for (CountMode mode : List.of(CountMode.COUNT, CountMode.INLINE_COUNT, CountMode.ONLY_COUNT)) {
                    var page = executor.page(distinct, PageSpec.of(1, 1), mode);
                    assertThat(page.total()).as(mode.name()).hasValue(2);
                    assertThat(page.hasNext()).as(mode.name()).isFalse();
                }
                assertThat(executor.count(none)).isZero();
            });
            duplicateTargetNames(factory);
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                for (var query : List.of(distinct, none)) {
                    assertStatementDuplicate("skuByName", "name", () -> executor.count(query));
                }
            });
        }
    }

    private static EntityJoin<Row, Sku> byTargetName(KeyJoinValidation validation) {
        return EntityJoin.ofKey("skuByName", Sku.class, JoinKind.LEFT, Uniqueness.ASSERTED, validation,
                List.of(EntityJoin.onKey(CODE, "name")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_73_filtered_distinct_guard_binds_count_before_a_page_runs(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var join = keyJoin(KEY, JoinKind.LEFT);
            var name = ColumnField.of(Row.class, join.root(), "name", String.class);
            var page = PageSpec.ofOffset(1, 1);
            factory.inSession(session -> {
                for (var phase : List.of(Phase.MODEL, Phase.PRIMARY_KEY, Phase.MODEL_BY_KEYS)) {
                    var builder = queryBuilder(join).joinFilter(join, f -> f.ne(name, "absent"))
                            .customize((spec, joins, criteria, cb, current) -> criteria.distinct(current == phase));
                    boolean keyFirst = phase != Phase.MODEL;
                    if (keyFirst) {
                        builder = builder.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0));
                    }
                    var query = builder.build();
                    var config = ModelQueryConfig.defaults().primaryKeyFirstBatchSize(1);
                    statements.clear();
                    var expected = new Row(2L, 102L, "hidden");
                    var initial = ModelQueryExecutor.create(session, OrderLine.class, config);
                    assertThat(initial.page(query, page, CountMode.NO_COUNT).content()).containsExactly(expected);
                    assertThat(statements).hasSize(keyFirst ? 3 : 1);
                    int binds = statements.stream().mapToInt(sql -> {
                        String beforePagination = sql.substring(0, sql.lastIndexOf(" order by "));
                        return (int) beforePagination.chars().filter(character -> character == '?').count();
                    }).max().orElseThrow();
                    assertThat(binds).as("guard binds for %s", phase).isGreaterThanOrEqualTo(4);
                    var tight = config.vendorProfiles(List.of(FetchTestSupport.limited(scratch.database(), 1024,
                            binds)));
                    var refused = config.vendorProfiles(List.of(FetchTestSupport.limited(scratch.database(), 1024,
                            binds - 1)));
                    var atLimit = ModelQueryExecutor.create(session, OrderLine.class, tight);
                    assertThat(atLimit.page(query, page, CountMode.COUNT).content()).containsExactly(expected);
                    statements.clear();
                    var belowLimit = ModelQueryExecutor.create(session, OrderLine.class, refused);
                    assertThatThrownBy(() -> belowLimit.page(query, page, CountMode.COUNT))
                            .as("bind limit for %s", phase)
                            .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ1307))
                            .hasMessageContaining("binds " + binds + " values");
                    assertThat(statements).isEmpty();
                }
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_fch_60_the_ranked_join_filter_also_needs_padding(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factoryWithInListPadding(scratch.database(), sql -> {
                    statements.add(SqlSnapshots.normalize(sql));
                    return sql;
                }, OrderLine.class, Sku.class)) {
            seed(factory);
            var join = keyJoin(KEY, JoinKind.LEFT);
            var name = ColumnField.of(Row.class, join.root(), "name", String.class);
            var parent = queryBuilder(join).where(f -> f.eq(ID, 1L)).build();
            var plan = FetchPlan.of(parent.select());
            var child = children(false, () -> queryBuilder(join)
                    .joinFilter(join, f -> f.in(name, List.of("visible", "hidden", "absent"))));
            var query = parent.withFetch(plan.child(child, plan, q -> q.firstPerParent(1)));
            // Three padded IN lists (outer, guard and CTE), two key matches, rank and limit.
            var tight = ModelQueryConfig.defaults().vendorProfiles(
                    List.of(FetchTestSupport.limited(scratch.database(), 1024, 16)));
            var refused = ModelQueryConfig.defaults().vendorProfiles(
                    List.of(FetchTestSupport.limited(scratch.database(), 1024, 15)));
            factory.inSession(session -> {
                var atLimit = ModelQueryExecutor.create(session, OrderLine.class, tight);
                statements.clear();
                assertThat(atLimit.one(query).orElseThrow().children()).extracting(Row::id).containsExactly(2L);
                assertThat(statements).hasSize(2);
                assertThat(statements.get(1).chars().filter(c -> c == '?').count()).isEqualTo(16);

                var executor = ModelQueryExecutor.create(session, OrderLine.class, refused);
                statements.clear();
                assertThatThrownBy(() -> executor.one(query))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1307));
                assertThat(statements).isEmpty();
            });
        }
    }

    @ParameterizedTest(name = "{0}, {1}")
    @MethodSource("paddedPageTargets")
    void ac_src_73_padded_key_join_filter_binds_count_before_a_page_runs(TckTarget target, Phase phase)
            throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factoryWithInListPadding(scratch.database(), sql -> {
                    statements.add(SqlSnapshots.normalize(sql));
                    return sql;
                }, OrderLine.class, Sku.class)) {
            seed(factory);
            var join = keyJoin(KEY, JoinKind.LEFT);
            var name = ColumnField.of(Row.class, join.root(), "name", String.class);
            var page = PageSpec.ofOffset(1, 1);
            var builder = queryBuilder(join)
                    .joinFilter(join, f -> f.in(name, List.of("visible", "hidden", "absent")))
                    .customize((spec, joins, criteria, cb, current) -> criteria.distinct(current == phase));
            boolean keyFirst = phase == Phase.MODEL_BY_KEYS;
            var query = (keyFirst ? builder.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)) : builder).build();
            int paddedBinds = keyFirst ? 17 : 16;
            var tight = ModelQueryConfig.defaults().vendorProfiles(
                    List.of(FetchTestSupport.limited(scratch.database(), 1024, paddedBinds)));
            var refused = ModelQueryConfig.defaults().vendorProfiles(
                    List.of(FetchTestSupport.limited(scratch.database(), 1024, paddedBinds - 1)));
            factory.inSession(session -> {
                var atLimit = ModelQueryExecutor.create(session, OrderLine.class, tight);
                statements.clear();
                assertThat(atLimit.page(query, page, CountMode.COUNT).content())
                        .containsExactly(new Row(2L, 102L, "hidden"));
                assertThat(statements).hasSize(keyFirst ? 3 : 2);
                String guarded = statements.get(statements.size() - 1);
                int orderBy = guarded.lastIndexOf(" order by ");
                String beforePagination = orderBy < 0 ? guarded : guarded.substring(0, orderBy);
                assertThat(beforePagination.chars().filter(character -> character == '?').count())
                        .isEqualTo(paddedBinds);
                statements.clear();
                var belowLimit = ModelQueryExecutor.create(session, OrderLine.class, refused);
                assertThatThrownBy(() -> belowLimit.page(query, page, CountMode.COUNT))
                        .as("padded bind limit for %s", phase)
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1307))
                        .hasMessageContaining("binds " + paddedBinds + " values");
                assertThat(statements).isEmpty();
            });
        }
    }

    private static Stream<Arguments> paddedPageTargets() {
        return targets().flatMap(target -> Stream.of(Arguments.of(target, Phase.MODEL),
                Arguments.of(target, Phase.MODEL_BY_KEYS)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_73_primary_key_first_checks_step_two_after_a_valid_step_one(TckTarget target) throws SQLException {
        var reads = new AtomicInteger();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), sql -> {
                    if (sql.startsWith("select") && sql.contains("mq_skus") && reads.incrementAndGet() == 2) {
                        duplicateTargetName(scratch.database());
                    }
                    return sql;
                }, OrderLine.class, Sku.class)) {
            seed(factory);
            factory.inTransaction(session -> session.persist(new Sku(103L, "C", "stored:B")));
            var mapped = new AtomicInteger();
            var query = queryBuilder(byTargetName(KeyJoinValidation.CHECK), mapped)
                    .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                var page = PageSpec.ofOffset(1, 1);
                assertUnmappedDuplicate(mapped, () -> executor.page(query, page, CountMode.NO_COUNT));
                assertThat(reads).hasValue(2);
                assertUnmappedDuplicate(mapped, () -> executor.page(query, page, CountMode.NO_COUNT));
                assertThat(reads).hasValue(3);
            });
        }
    }

    private static void duplicateTargetName(TckDatabase database) {
        try (var connection = database.getConnection();
                var statement = connection.prepareStatement("update mq_skus set name = 'stored:B' where id = 101")) {
            assertThat(statement.executeUpdate()).isEqualTo(1);
        } catch (SQLException e) {
            throw new AssertionError("Could not introduce a duplicate between page statements", e);
        }
    }

    private static void duplicateTargetNames(SessionFactory factory) {
        factory.inTransaction(session -> {
            session.persist(new Sku(103L, "C", "stored:B"));
            session.persist(new Sku(104L, "D", "stored:B"));
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_73_unbounded_reads_check_an_empty_payload_before_mapping(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var mapped = new AtomicInteger();
            var join = byTargetName(KeyJoinValidation.CHECK).when(ID, -1L);
            var empty = queryBuilder(join, mapped).where(f -> f.eq(ID, -1L)).build();
            var emptyKeyset = queryBuilder(join, mapped).where(f -> f.eq(ID, -1L)).keyset().build();
            var name = ColumnField.of(Row.class, join.root(), "name", String.class);
            var nullRow = ModelQuery.builder(LINES, row -> new Row(null, null, row.get(name))).joinEntity(join)
                    .select(SelectSet.of(name)).where(f -> f.eq(ID, 1L)).build();
            Consumer<Row> sink = row -> { throw new AssertionError("empty export delivered a row"); };
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.list(empty, Limit.unlimited())).isEmpty();
                List<Row> streamed = executor.stream(empty, Limit.unlimited(), Stream::toList);
                assertThat(streamed).isEmpty();
                assertThat(executor.list(nullRow, Limit.unlimited())).containsExactly(new Row(null, null, null));
                for (var query : List.of(empty, emptyKeyset)) {
                    assertThat(executor.export(query, ExportOptions.of(1), Function.identity(), sink)).isZero();
                }
            });
            duplicateTargetNames(factory);
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                statements.clear();
                assertStatementDuplicate("skuByName", "name", () -> executor.list(empty, Limit.unlimited()));
                assertCountDistinctCheck(statements);
                statements.clear();
                assertStatementDuplicate("skuByName", "name", () -> executor.stream(empty, Limit.unlimited(), rows -> {
                    throw new AssertionError("stream body called before validation");
                }));
                assertCountDistinctCheck(statements);
                for (var query : List.of(empty, emptyKeyset)) {
                    statements.clear();
                    assertStatementDuplicate("skuByName", "name",
                            () -> executor.export(query, ExportOptions.of(1), Function.identity(), sink));
                    assertCountDistinctCheck(statements);
                }
                assertThat(mapped).hasValue(0);
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_agg_09_grouped_reads_and_keyless_export_check_an_erased_group(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var join = byTargetName(KeyJoinValidation.CHECK);
            var grouped = ModelQuery.builder(LINES, row -> new Row(row.get(ID), null, null)).joinEntity(join)
                    .select(SelectSet.of(ID)).groupBy(ID).where(f -> f.eq(ID, 2L)).having(h -> h.eq(Agg.count(ID), 1L))
                    .orderBy(ID.asc()).build();
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.list(grouped, Limit.of(1))).extracting(Row::id).containsExactly(2L);
                var delivered = new ArrayList<Row>();
                assertThat(executor.export(grouped, ExportOptions.of(1), Function.identity(), delivered::add)).isOne();
                assertThat(delivered).extracting(Row::id).containsExactly(2L);
            });
            duplicateTargetNames(factory);
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                List<ThrowingCallable> reads = List.of(
                        () -> executor.list(grouped, Limit.of(1)), () -> executor.first(grouped),
                        () -> executor.one(grouped),
                        () -> executor.stream(grouped, Limit.of(1), Stream::toList),
                        () -> executor.page(grouped, PageSpec.ofOffset(0, 1), CountMode.NO_COUNT),
                        () -> executor.export(grouped, ExportOptions.of(1), Function.identity(), row -> {
                            throw new AssertionError("export sink called before validation");
                        }));
                for (var read : reads) {
                    statements.clear();
                    assertStatementDuplicate("skuByName", "name", read);
                    assertCountDistinctCheck(statements);
                }
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_agg_10_ac_agg_18_ac_agg_19_key_checks_cover_aggregates_and_first_by(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var join = byTargetName(KeyJoinValidation.CHECK);
            var count = Agg.count(ID);
            var aggregate = ModelQuery.builder(LINES, row -> new Row(row.get(count), null, null)).joinEntity(join)
                    .select(SelectSet.of(count)).build();
            var first = Agg.firstBy(ID, ID.asc());
            var firstBy = ModelQuery.builder(LINES, row -> new Row(row.get(first), null, null)).joinEntity(join)
                    .select(SelectSet.of(first)).groupBy(CODE).where(f -> f.eq(ID, 2L)).having(h -> h.eq(count, 1L))
                    .build();
            boolean servesFirstBy = VendorAggregates.servesFirstBy(scratch.database());
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.one(aggregate)).hasValue(new Row(5L, null, null));
                if (servesFirstBy) {
                    assertThat(executor.first(firstBy)).hasValue(new Row(2L, null, null));
                }
            });
            duplicateTargetNames(factory);
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                statements.clear();
                assertStatementDuplicate("skuByName", "name", () -> executor.one(aggregate));
                assertCountDistinctCheck(statements);
                statements.clear();
                if (servesFirstBy) {
                    assertStatementDuplicate("skuByName", "name", () -> executor.first(firstBy));
                    assertCountDistinctCheck(statements);
                } else {
                    assertRefused(MqCode.MQ4015, () -> executor.first(firstBy));
                    assertThat(statements).isEmpty();
                }
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_73_export_checks_after_the_first_page(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var join = byTargetName(KeyJoinValidation.CHECK);
            for (var query : List.of(queryBuilder(join).build(), queryBuilder(join).keyset().build(),
                    queryBuilder(join).primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build())) {
                var rows = new ArrayList<Row>();
                factory.inSession(session -> {
                    var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                    assertStatementDuplicate("skuByName", "name", () -> executor.export(query, ExportOptions.of(1),
                            Function.identity(), row -> {
                                rows.add(row);
                                if (rows.size() == 1) {
                                    duplicateTargetNames(factory);
                                    statements.clear();
                                }
                            }));
                });
                assertThat(rows).extracting(Row::id).containsExactly(1L);
                assertCountDistinctCheck(statements);
                factory.inTransaction(session -> {
                    session.remove(session.find(Sku.class, 103L));
                    session.remove(session.find(Sku.class, 104L));
                });
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_73_primary_key_first_export_checks_step_two_before_delivery(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        var nextPage = new AtomicInteger(-1);
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), sql -> {
                    String normalized = SqlSnapshots.normalize(sql);
                    statements.add(normalized);
                    if (normalized.startsWith("select") && nextPage.get() >= 0
                            && nextPage.getAndIncrement() == 1) {
                        assertThat(normalized).contains(" in (");
                        insertDuplicateTarget(scratch.database());
                    }
                    return sql;
                }, OrderLine.class, Sku.class)) {
            seed(factory);
            var query = queryBuilder(byTargetName(KeyJoinValidation.CHECK))
                    .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
            var delivered = new ArrayList<Row>();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertStatementDuplicate("skuByName", "name", () -> executor.export(query, ExportOptions.of(1),
                        Function.identity(), row -> {
                            delivered.add(row);
                            if (delivered.size() == 1) {
                                statements.clear();
                                nextPage.set(0);
                            }
                        }));
            });
            assertThat(delivered).extracting(Row::id).containsExactly(1L);
            assertThat(statements).hasSize(2);
            assertThat(statements.get(0)).doesNotContain(" in (");
            statements.forEach(KeyJoinExecutionTest::assertCountDistinctCheck);
        }
    }

    private static void insertDuplicateTarget(TckDatabase database) {
        try (var connection = database.getConnection(); var statement = connection.prepareStatement(
                "insert into mq_skus (id, code, name) values (103, 'stored:C', 'hidden')")) {
            assertThat(statement.executeUpdate()).isEqualTo(1);
        } catch (SQLException e) {
            throw new AssertionError("Could not insert a duplicate between export statements", e);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_73_grouped_child_checks_an_erased_group(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var query = parentWithGroupedChild();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.one(query).orElseThrow().children()).extracting(Row::id).containsExactly(2L);
            });
            duplicateTargetNames(factory);
            statements.clear();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertStatementDuplicate("skuByName", "name", () -> executor.one(query));
            });
            assertThat(statements).hasSize(2);
            assertCountDistinctCheck(statements.subList(1, 2));
        }
    }

    @Test
    void ac_fch_03_unsupported_child_and_later_export_shapes_are_refused_before_sql() throws SQLException {
        var target = TckTarget.h2();
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var providerScratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            statements.clear();
            var defaults = ModelQueryConfig.defaults();
            var withoutChecks = defaults.vendorProfiles(List.of(FetchTestSupport.limited(scratch.database(),
                    Integer.MAX_VALUE, 0, false)));
            var parent = parentWithGroupedChild();
            var checked = byTargetName(KeyJoinValidation.CHECK);
            var export = queryBuilder(checked).keyset().build();
            var twoStepExport = queryBuilder(checked).primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
            Consumer<Row> sink = row -> { throw new AssertionError("export sink called"); };
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, withoutChecks);
                assertRefused(MqCode.MQ4015, () -> executor.one(parent));
                assertRefused(MqCode.MQ4015, () -> executor.export(export, ExportOptions.of(1),
                        Function.identity(), sink));
            });
            NoSourceProviderSupport.servingFirstKeyStatementsOnly(() -> {
                // Provider support is resolved once per factory.
                try (var limited = recordingFactory(providerScratch.database(), statements)) {
                    limited.inSession(session -> {
                        var executor = ModelQueryExecutor.create(session, OrderLine.class, defaults);
                        assertRefused(MqCode.MQ4014, () -> executor.one(parent));
                        assertRefused(MqCode.MQ4014, () -> executor.export(export, ExportOptions.of(1),
                                Function.identity(), sink));
                        assertRefused(MqCode.MQ4014, () -> executor.export(twoStepExport, ExportOptions.of(1),
                                Function.identity(), sink));
                    });
                }
            });
            assertThat(statements).isEmpty();

            assertPortabilityRefuses(MqCode.MQ4015, withoutChecks, parent, export);
            NoSourceProviderSupport.servingFirstKeyStatementsOnly(
                    () -> assertPortabilityRefuses(MqCode.MQ4014, defaults, parent, export));
        }
    }

    @Test
    void ac_src_73_wide_keyset_export_preflights_cursor_shape_before_sql() throws SQLException {
        var inspected = new AtomicInteger();
        withRefusingKeyRenderer(payload -> {
            inspected.incrementAndGet();
            return payload.getRestriction() != null;
        }, (executor, statements) -> {
            var column = ColumnField.of(Row.class, LINES, "skuCode", String.class);
            for (int terms : List.of(31, 20)) {
                @SuppressWarnings("unchecked")
                OrderField<Row, ?>[] order = new OrderField[terms];
                Arrays.fill(order, column.asc().nullsFirst());
                var query = queryBuilder(byTargetName(KeyJoinValidation.CHECK)).orderBy(order).keyset().build();
                inspected.set(0);
                assertExportRefused(executor, query, 1);
                assertThat(inspected).hasValue(2);
                assertThat(statements).isEmpty();
            }
        });
    }

    @Test
    void ac_src_73_primary_key_first_export_preflights_batch_and_short_tail_before_sql() throws SQLException {
        withRefusingKeyRenderer(payload -> payload.getRestriction() instanceof SqmInListPredicate<?> in
                && in.getListExpressions().size() == 2, (executor, statements) -> {
            var query = queryBuilder(byTargetName(KeyJoinValidation.CHECK))
                    .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
            for (int pageSize : List.of(2, 3)) {
                assertExportRefused(executor, query, pageSize);
                assertThat(statements).isEmpty();
            }
        });
    }

    @Test
    void ac_fch_03_grouped_child_preflights_the_collection_parameter_before_sql() throws SQLException {
        withRefusingKeyRenderer(payload -> payload.getParameters().stream().anyMatch(parameter ->
                parameter.getParameterType() != null
                        && Collection.class.isAssignableFrom(parameter.getParameterType())),
                (executor, statements) -> {
                    assertRefused(MqCode.MQ4014, () -> executor.one(parentWithGroupedChild()));
                    assertThat(statements).isEmpty();
                });
    }

    private static void assertExportRefused(ModelQueryExecutor<OrderLine> executor,
            ModelQuery<OrderLine, Long, Row> query, int pageSize) {
        var rows = new ArrayList<Row>();
        assertRefused(MqCode.MQ4014, () -> executor.export(query, ExportOptions.of(pageSize),
                Function.identity(), rows::add));
        assertThat(rows).isEmpty();
    }

    private static void withRefusingKeyRenderer(Predicate<CriteriaQuery<Tuple>> refusal,
            BiConsumer<ModelQueryExecutor<OrderLine>, List<String>> work) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(TckTarget.h2())) {
            NoSourceProviderSupport.servingRefusingKeyStatements(refusal, () -> {
                try (var factory = recordingFactory(scratch.database(), statements)) {
                    seed(factory);
                    statements.clear();
                    factory.inSession(session -> work.accept(
                            ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults()),
                            statements));
                }
            });
        }
    }

    private static void assertRefused(MqCode code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }

    private static void assertPortabilityRefuses(MqCode code, ModelQueryConfig config,
            ModelQuery<OrderLine, ?, Row> parent, ModelQuery<OrderLine, Long, Row> export) {
        var target = Target.of(DatabaseVendor.H2);
        var check = PortabilityCheck.of(List.of(OrderLine.class, Sku.class), config).targets(target)
                .call("grouped child", OrderLine.class, executor -> executor.one(parent))
                .call("keyset export", OrderLine.class, executor -> executor.export(export, ExportOptions.of(1),
                        Function.identity(), row -> { throw new AssertionError("export sink called"); }));
        assertThatThrownBy(check::assertPortable).isInstanceOf(AssertionError.class)
                .hasMessageContaining("grouped child on " + target + ": REFUSED " + code)
                .hasMessageContaining("keyset export on " + target + ": REFUSED " + code);
    }

    private static ModelQuery<OrderLine, Object, Row> parentWithGroupedChild() {
        var parent = ModelQuery.builder(LINES, row -> new Row(row.get(ID), null, null))
                .select(SelectSet.of(ID)).where(f -> f.eq(ID, 1L)).build();
        var plan = FetchPlan.of(parent.select());
        return parent.withFetch(plan.child(groupedChild(), plan, child -> child.where(f -> f.eq(ID, 2L))));
    }

    private static ChildField<Row, Row> groupedChild() {
        var foreignKey = ColumnField.of(Row.class, LINES, "parentId", Long.class);
        return children(false, () -> ModelQuery.builder(LINES, row -> new Row(row.get(ID), null, null))
                .joinEntity(byTargetName(KeyJoinValidation.CHECK)).select(SelectSet.of(ID))
                .groupBy(foreignKey, ID).having(h -> h.eq(Agg.count(ID), 1L)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_73_count_checks_an_unreachable_duplicate_on_an_empty_statement(TckTarget target)
            throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var empty = queryBuilder(byTargetName(KeyJoinValidation.CHECK)).where(f -> f.eq(ID, -1L)).build();
            var firstPage = PageSpec.ofOffset(0, 1);
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.count(empty)).isZero();
                assertThat(executor.page(empty, firstPage, CountMode.INLINE_COUNT).total()).hasValue(0);
            });
            duplicateTargetNames(factory);
            statements.clear();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertStatementDuplicate("skuByName", "name", () -> executor.count(empty));
                assertCountDistinctCheck(statements);
                for (var mode : List.of(CountMode.COUNT, CountMode.ONLY_COUNT, CountMode.INLINE_COUNT)) {
                    statements.clear();
                    assertStatementDuplicate("skuByName", "name", () -> executor.page(empty, firstPage, mode));
                    assertCountDistinctCheck(statements);
                }
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_52_checked_join_streams_groups_and_keeps_the_statement_check(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var builder = ModelQuery.builder(LINES, row -> new Row(row.get(ID), null, null))
                    .joinSource(SOURCE, KEYS).joinEntity(byTargetName(KeyJoinValidation.CHECK))
                    .select(SelectSet.of(ID)).groupBy(ID).orderBy(ID.asc());
            var grouped = builder.build();
            var single = builder.where(f -> f.eq(ID, 2L)).having(h -> h.eq(Agg.count(ID), 1L)).build();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                long groups = executor.list(grouped, Limit.unlimited()).size();
                assertThat(groups).isGreaterThan(1);
                statements.clear();
                assertThat(executor.count(grouped)).isEqualTo(groups);
                assertStreamedGroups(statements);
                for (var mode : List.of(CountMode.COUNT, CountMode.INLINE_COUNT)) {
                    statements.clear();
                    var page = executor.page(grouped, PageSpec.of(0, 1), mode);
                    assertThat(page.total()).hasValue(groups);
                    assertThat(page.content()).hasSize(1);
                    assertThat(statements).hasSize(2);
                    assertStreamedGroups(statements.subList(0, 1));
                }
                assertThat(executor.count(single)).isOne();
            });
            duplicateTargetNames(factory);
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertStatementDuplicate("skuByName", "name", () -> executor.count(single));
                for (var mode : List.of(CountMode.COUNT, CountMode.INLINE_COUNT)) {
                    assertStatementDuplicate("skuByName", "name", () -> executor.page(single, PageSpec.of(0, 1), mode));
                }
            });
        }
    }

    private static void assertStreamedGroups(List<String> statements) {
        assertCountDistinctCheck(statements);
        assertThat(statements.get(0)).contains("group by").doesNotContain("count(1) over");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_exe_03_count_over_groups_checks_even_when_having_erases_the_only_group(TckTarget target)
            throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var join = byTargetName(KeyJoinValidation.CHECK);
            var grouped = ModelQuery.builder(LINES, row -> new Row(row.get(ID), null, null)).joinEntity(join)
                    .select(SelectSet.of(ID)).groupBy(ID).where(f -> f.eq(ID, 2L)).having(h -> h.eq(Agg.count(ID), 1L))
                    .build();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.count(grouped)).isOne();
            });
            duplicateTargetNames(factory);
            statements.clear();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertStatementDuplicate("skuByName", "name", () -> executor.count(grouped));
                assertCountDistinctCheck(statements);
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_exe_04_the_key_check_survives_distinct_root_counting(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var join = byTargetName(KeyJoinValidation.CHECK).when(ID, -1L);
            var query = queryBuilder(join).customize((spec, joins, criteria, cb, phase) -> {
                criteria.getRoots().iterator().next().join("children", JoinType.INNER);
            }).build();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertThat(executor.count(query)).isOne();
            });
            duplicateTargetNames(factory);
            statements.clear();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertStatementDuplicate("skuByName", "name", () -> executor.count(query));
                assertCountDistinctCheck(statements);
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_exe_18_inline_total_preserves_a_left_joined_cte_and_an_existing_alias(TckTarget target)
            throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var join = keyJoin(ColumnField.over(Row.class, SOURCE.root(), SOURCE_KEY), JoinKind.LEFT);
            var query = queryBuilder(join).joinSource(SOURCE, KEYS).customize((spec, joins, criteria, cb, phase) -> {
                var selected = new ArrayList<Selection<?>>(criteria.getSelection().getCompoundSelectionItems());
                selected.add(cb.abs(criteria.getRoots().iterator().next().<Long>get("id")).alias("mq_0total"));
                criteria.multiselect(selected);
            }).build();
            statements.clear();
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                var page = executor.page(query, PageSpec.ofOffset(3, 2), CountMode.INLINE_COUNT);
                assertThat(page.total()).hasValue(5);
                assertThat(page.content()).containsExactly(new Row(4L, null, null), new Row(5L, null, null));
                assertThat(statements).singleElement().satisfies(sql -> assertThat(
                        Pattern.compile("count\\(distinct [^)]*\\.code\\)").matcher(sql).results().count()).isOne());
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_73_statement_checks_exclude_null_tuples_and_apply_target_filters_not_when(TckTarget target)
            throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            duplicateTargetNames(factory);
            boolean firstBy = VendorAggregates.servesFirstBy(scratch.database());
            factory.inTransaction(session -> {
                var executor = reference(ModelQueryExecutor.create(session, OrderLine.class,
                        ModelQueryConfig.defaults()), KEY_JOIN_PROOF);
                boundedReads(executor, statements);
                statementReads(executor, -1L, firstBy, (size, read) -> assertKeyChecks(statements, size, false, read));
                assertGroupedChildKeyChecks(executor, statements, -1L, false);
            });
            factory.inTransaction(session -> {
                session.find(Sku.class, 103L).region = 1L;
                session.find(Sku.class, 104L).region = 1L;
            });
            factory.inTransaction(session -> {
                var executor = reference(ModelQueryExecutor.create(session, OrderLine.class,
                        ModelQueryConfig.defaults()), KEY_JOIN_PROOF);
                statementReads(executor, 104L, firstBy,
                        (size, read) -> assertKeyChecks(statements, size, false, read));
                statementReads(executor, -1L, firstBy, (size, read) -> assertKeyChecks(statements, 1, false,
                        () -> assertStatementDuplicate("skuByNameAndRegion", "name, region", read::run)));
                assertGroupedChildKeyChecks(executor, statements, 104L, false);
                assertGroupedChildKeyChecks(executor, statements, -1L, true);
            });
        }
    }

    @Test
    void ac_src_74_trust_matches_the_id_join_sql_across_flat_reads_and_exports() throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(TckTarget.h2());
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            factory.inTransaction(session -> {
                var target = new Sku(1L, "C", "matched");
                target.region = 1L;
                session.persist(target);
            });
            EntityJoin<Row, Sku> byId = EntityJoin.of("sku", Sku.class, JoinKind.LEFT,
                    List.of(EntityJoin.on(ID, "id")));
            var byRegion = EntityJoin.ofKey("sku", Sku.class, JoinKind.LEFT, Uniqueness.DECLARED,
                    KeyJoinValidation.TRUST, List.of(EntityJoin.onKey(ID, "region")));
            var expected = List.of(new Row(1L, 1L, "matched"), new Row(2L, null, null),
                    new Row(3L, null, null), new Row(4L, null, null), new Row(5L, null, null));
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                statements.clear();
                readEveryPath(executor, byId, expected, statements);
                var idStatements = List.copyOf(statements);
                statements.clear();
                readEveryPath(executor, byRegion, expected, statements);
                assertThat(statements).anyMatch(sql -> sql.contains(".region"));
                assertThat(statements.stream().map(sql -> sql.replace(".region", ".id")).toList())
                        .containsExactlyElementsOf(idStatements);
            });
        }
    }

    @Test
    void ac_src_74_refused_statement_preflight_executes_no_audit_sql() throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(TckTarget.h2())) {
            NoSourceProviderSupport.servingRefusingKeyStatements(payload -> true, () -> {
                try (var factory = recordingFactory(scratch.database(), statements)) {
                    seed(factory);
                    statements.clear();
                    var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
                    factory.inSession(session -> {
                        var executor = ModelQueryExecutor.create(session, OrderLine.class, config);
                        assertRefused(MqCode.MQ4014, () -> executor.count(validationQuery(-1L).build()));
                        assertThat(statements).isEmpty();
                    });
                }
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_74_supported_count_audits_the_trusted_join_before_the_count(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            duplicateTargetNames(factory);
            var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, config);
                statements.clear();
                assertThatThrownBy(() -> executor.count(validationQuery(-1L).build()))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213))
                        .hasMessageContaining("skuByName").hasMessageContaining("duplicate trusted key");
                assertThat(statements).singleElement().asString().contains("from mq_skus", "group by", "having")
                        .doesNotContain("mq_sku_order_lines");
            });
        }
    }

    @Test
    void ac_src_74_first_use_audits_child_joins_before_the_parent_statement() throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(TckTarget.h2());
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            duplicateTargetNames(factory);
            var parent = queryBuilder(keyJoin(KEY, JoinKind.LEFT)).where(f -> f.eq(ID, 1L)).build();
            var plan = FetchPlan.of(parent.select());
            var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, config);
                for (boolean through : List.of(false, true)) {
                    var key = byTargetName(KeyJoinValidation.TRUST);
                    var childPlan = FetchPlan.of(queryBuilder(key).build().select());
                    var query = parent.withFetch(plan.child(children(through, key), childPlan));
                    statements.clear();
                    assertThatThrownBy(() -> executor.one(query))
                            .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213));
                    assertThat(statements).singleElement().asString().contains("from mq_skus", "group by", "having");
                }
            });
        }
    }

    @Test
    void ac_src_74_warns_once_per_definition_across_factories_and_inspects_trust() throws SQLException {
        var warnings = new ArrayList<String>();
        var logger = Logger.getLogger(EntityJoin.class.getName());
        var handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel() == java.util.logging.Level.WARNING) {
                    warnings.add(record.getMessage());
                }
            }

            @Override
            public void flush() { }

            @Override
            public void close() { }
        };
        var join = EntityJoin.ofKey("trustedSku", Sku.class, JoinKind.LEFT, Uniqueness.DECLARED,
                KeyJoinValidation.TRUST, List.of(EntityJoin.onKey(KEY, "code")));
        var unproved = EntityJoin.ofKey("unprovedSku", Sku.class, JoinKind.LEFT, Uniqueness.DECLARED,
                KeyJoinValidation.TRUST, List.of(EntityJoin.onKey(CODE, "name")));
        assertThat(join.toString()).contains("DECLARED, TRUST (unguarded)");
        logger.addHandler(handler);
        try {
            for (int i = 0; i < 2; i++) {
                try (var scratch = DifferentialDatabases.open(TckTarget.h2());
                        var factory = recordingFactory(scratch.database(), new ArrayList<>())) {
                    factory.inSession(session -> {
                        var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                        assertThat(executor.first(queryBuilder(join).build())).isEmpty();
                        assertThat(executor.first(queryBuilder(unproved).build())).isEmpty();
                        assertThat(executor.first(queryBuilder(byTargetName(KeyJoinValidation.TRUST).when(ID, -1L))
                                .build())).isEmpty();
                    });
                }
            }
        } finally {
            logger.removeHandler(handler);
        }
        assertThat(warnings).satisfiesExactly(
                warning -> assertThat(warning).contains("Row", "trustedSku", "[code]", "TRUST"),
                warning -> assertThat(warning).contains("Row", "unprovedSku", "[name]", "TRUST"),
                warning -> assertThat(warning).contains("Row", "skuByName", "[name]", "TRUST"),
                warning -> assertThat(warning).contains("Row", "skuByName", "[name]", "TRUST"));
    }

    @Test
    void ac_src_74_first_use_caches_separately_for_each_factory_and_join_instance() throws SQLException {
        var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
        var queries = List.of(queryBuilder(byTargetName(KeyJoinValidation.TRUST)).build(),
                queryBuilder(byTargetName(KeyJoinValidation.TRUST)).build());
        for (int i = 0; i < 2; i++) {
            var statements = new ArrayList<String>();
            try (var scratch = DifferentialDatabases.open(TckTarget.h2());
                    var factory = recordingFactory(scratch.database(), statements)) {
                for (var query : queries) {
                    statements.clear();
                    factory.inSession(session -> assertThat(
                            ModelQueryExecutor.create(session, OrderLine.class, config).first(query)).isEmpty());
                    assertThat(statements).hasSize(2);
                    assertThat(statements.get(0)).contains("group by", "having");
                    statements.clear();
                    factory.inSession(session -> assertThat(
                            ModelQueryExecutor.create(session, OrderLine.class, config).first(query)).isEmpty());
                    assertThat(statements).singleElement().asString().contains("mq_sku_order_lines");
                }
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_74_first_use_reuses_equal_filters_from_separate_requests(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            duplicateTargetNames(factory);
            var join = byTargetName(KeyJoinValidation.TRUST).when(ID, -1L);
            var targetId = ColumnField.of(Row.class, join.root(), "id", String.class, Long.class,
                    new ColumnConverter<String, Long>() {
                        @Override
                        public String toModel(Long attribute) {
                            return attribute.toString();
                        }

                        @Override
                        public Long toAttribute(String model) {
                            return Long.valueOf(model);
                        }
                    });
            var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
            var bounds = List.of("102", "102", "0102");
            for (int request = 0; request < bounds.size(); request++) {
                String upper = bounds.get(request);
                var query = queryBuilder(join).joinFilter(join, f -> f.lte(targetId, upper)).build();
                statements.clear();
                factory.inSession(session -> assertThat(ModelQueryExecutor.create(session, OrderLine.class, config)
                        .first(query)).isPresent());
                assertThat(statements).hasSize(request == 0 ? 3 : 1);
                if (request == 0) {
                    assertThat(statements.get(0)).contains("group by", "having").doesNotContain(".id<");
                    assertThat(statements.get(1)).contains(".id<", "group by", "having");
                }
            }

            var changed = queryBuilder(join).joinFilter(join, f -> f.lte(targetId, "104")).build();
            statements.clear();
            factory.inSession(session -> assertThatThrownBy(() ->
                    ModelQueryExecutor.create(session, OrderLine.class, config).first(changed))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213)));
            assertThat(statements).singleElement().asString().contains("group by", "having");
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_74_first_use_does_not_reuse_an_answer_for_a_different_subselect(TckTarget target) throws Exception {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements);
                var session = factory.openSession()) {
            seed(factory);
            duplicateTargetNames(factory);
            var join = byTargetName(KeyJoinValidation.TRUST);
            var outerId = ColumnField.of(Row.class, join.root(), "id", Long.class);
            var innerId = ColumnField.of(Row.class, TableField.root(Sku.class), "id", Long.class);
            var clean = SubSelect.of(outerId).where(f -> f.in(outerId, SubSelect.of(innerId)
                    .where(inner -> inner.lte(innerId, 102L))));
            var duplicate = SubSelect.of(outerId).where(f -> f.in(outerId, SubSelect.of(innerId)
                    .where(inner -> inner.lte(innerId, 104L))));
            var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
            var executor = ModelQueryExecutor.create(session, OrderLine.class, config);
            var audit = executor.getClass().getDeclaredMethod("auditTrustedKey", TrustedKey.class);
            audit.setAccessible(true);
            var cleanKey = trustedKey(join, clean);
            var duplicateKey = trustedKey(join, duplicate);

            statements.clear();
            assertThatCode(() -> auditTrustedKey(audit, executor, cleanKey)).doesNotThrowAnyException();
            assertThat(statements).hasSize(2).allSatisfy(sql -> assertThat(sql).contains("group by", "having"));
            assertThat(statements.get(0)).doesNotContainPattern("\\bin \\(\\(*select\\b");
            assertThat(statements.get(1)).containsPattern("\\bin \\(\\(*select\\b");
            for (int request = 0; request < 2; request++) {
                assertThatThrownBy(() -> auditTrustedKey(audit, executor, duplicateKey))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213));
                assertThat(statements).hasSize(3);
            }
        }
    }

    // R-COL-39 rejects sub-selects in public join filters. Pass the recorded terms to the audit seam directly.
    private static TrustedKey trustedKey(EntityJoin<Row, Sku> join, SubSelect<Row, Long> filter) throws Exception {
        var filters = SubSelect.class.getDeclaredMethod("filters");
        filters.setAccessible(true);
        var constructor = TrustedKey.class.getDeclaredConstructor(String.class, EntityJoin.class, UniqueKey.class,
                List.class, RenderOptions.class);
        constructor.setAccessible(true);
        return constructor.newInstance("Row", join, null, filters.invoke(filter), RenderOptions.portable());
    }

    private static void auditTrustedKey(Method audit, ModelQueryExecutor<?> executor, TrustedKey key)
            throws Throwable {
        try {
            audit.invoke(executor, key);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_74_first_use_scans_full_filtered_composite_key_and_caches_each_answer(TckTarget target)
            throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            duplicateTargetNames(factory);
            // The answer is kept per join instance, so the second one is scanned after the rows change.
            Supplier<EntityJoin<Row, Sku>> joins = () -> EntityJoin.ofKey("trustedComposite", Sku.class,
                    JoinKind.LEFT, Uniqueness.ASSERTED, KeyJoinValidation.TRUST,
                    List.of(EntityJoin.onKey(CODE, "name"), EntityJoin.onKey(ID, "region"))).when(ID, -1L);
            var all = queryBuilder(joins.get()).build();
            var join = joins.get();
            var targetId = ColumnField.of(Row.class, join.root(), "id", Long.class);
            var upper = QueryParam.of("upper", Long.class);
            var filtered = queryBuilder(join).joinFilter(join, f -> f.compare(targetId, Op.LTE, Expr.param(upper)));
            var clean = filtered.bind(upper, 103L).build();
            var duplicate = filtered.bind(upper, 104L).build();
            var otherUpper = QueryParam.of("otherUpper", Long.class);
            var rebuiltDuplicate = queryBuilder(join)
                    .joinFilter(join, f -> f.compare(targetId, Op.LTE, Expr.param(otherUpper)))
                    .bind(otherUpper, 104L).build();
            var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
            assertThat(ModelQueryConfig.defaults().trustedKeyAudit()).isEqualTo(TrustedKeyAudit.NONE);
            factory.inSession(session -> {
                statements.clear();
                assertThat(ModelQueryExecutor.create(session, OrderLine.class, config).first(all)).isPresent();
                assertThat(statements).hasSize(2);
                assertThat(statements.get(0)).contains(".name is not null", ".region is not null", "group by", "having")
                        .doesNotContain("mq_sku_order_lines");
            });
            factory.inTransaction(session -> {
                session.find(Sku.class, 103L).region = 1L;
                session.find(Sku.class, 104L).region = 1L;
            });
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, config);
                statements.clear();
                assertThat(executor.first(all)).isPresent();
                assertThat(statements).singleElement().asString().contains("mq_sku_order_lines");
                statements.clear();
                assertThat(executor.first(clean)).isPresent();
                assertThat(statements).hasSize(3);
                assertThat(statements.get(0)).contains("group by", "having").doesNotContain(".id<");
                assertThat(statements.get(1)).contains(".id<", "group by", "having");
            });
            for (var request : List.of(duplicate, rebuiltDuplicate)) {
                statements.clear();
                factory.inSession(session -> assertThatThrownBy(() ->
                        ModelQueryExecutor.create(session, OrderLine.class, config).one(request, 1L))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213))
                        .hasMessageContaining("trustedComposite").hasMessageContaining("key attributes [name, region]")
                        .hasMessageContaining("stored:B, 1"));
                if (request == duplicate) {
                    assertThat(statements).singleElement().asString().contains("group by", "having")
                            .doesNotContain("mq_sku_order_lines");
                } else {
                    assertThat(statements).isEmpty();
                }
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_92_one_unfiltered_scan_of_a_clean_target_serves_every_bound_filter(TckTarget target)
            throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var join = byTargetName(KeyJoinValidation.TRUST);
            var targetId = ColumnField.of(Row.class, join.root(), "id", Long.class);
            var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
            statements.clear();
            for (long upper = 101; upper <= 105; upper++) {
                long bound = upper;
                var query = queryBuilder(join).joinFilter(join, f -> f.lte(targetId, bound)).build();
                factory.inSession(session -> assertThat(ModelQueryExecutor.create(session, OrderLine.class, config)
                        .first(query)).isPresent());
            }
            var scans = statements.stream().filter(sql -> sql.contains("having")).toList();
            assertThat(scans).singleElement().asString().contains("from mq_skus", ".name is not null", "group by")
                    .doesNotContain(".id<", "mq_sku_order_lines");
            assertThat(statements).hasSize(6).first().isEqualTo(scans.get(0));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_92_a_duplicate_fails_only_the_reads_whose_filter_keeps_it(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            duplicateTargetNames(factory);
            var join = byTargetName(KeyJoinValidation.TRUST);
            var targetId = ColumnField.of(Row.class, join.root(), "id", Long.class);
            var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
            // 103 and 104 share a name: a filter leaving 104 out leaves one row per name.
            var outside = queryBuilder(join).joinFilter(join, f -> f.notIn(targetId, List.of(104L))).build();
            var inside = queryBuilder(join).joinFilter(join, f -> f.notIn(targetId, List.of(101L))).build();
            for (int request = 0; request < 2; request++) {
                statements.clear();
                factory.inSession(session -> assertThat(ModelQueryExecutor.create(session, OrderLine.class, config)
                        .list(outside, Limit.unlimited())).extracting(Row::id, Row::targetId)
                        .containsExactly(tuple(1L, null), tuple(2L, 103L), tuple(3L, null), tuple(4L, null),
                                tuple(5L, null)));
                assertThat(statements).hasSize(request == 0 ? 3 : 1);
                if (request == 0) {
                    assertThat(statements.get(0)).contains("having").doesNotContain("not in");
                    assertThat(statements.get(1)).contains("having", "not in");
                }
            }
            for (int request = 0; request < 2; request++) {
                statements.clear();
                factory.inSession(session -> assertThatThrownBy(() ->
                        ModelQueryExecutor.create(session, OrderLine.class, config).list(inside, Limit.unlimited()))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213))
                        .hasMessageContaining("skuByName").hasMessageContaining("stored:B"));
                assertThat(statements).hasSize(request == 0 ? 1 : 0);
            }
            // With no filter the unfiltered answer, already known, is the answer.
            statements.clear();
            factory.inSession(session -> assertThatThrownBy(() -> ModelQueryExecutor.create(session, OrderLine.class,
                    config).list(queryBuilder(join).build(), Limit.unlimited()))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213)));
            assertThat(statements).isEmpty();
        }
    }

    @Test
    void ac_src_74_resource_local_audit_ignores_caller_uncommitted_rows() throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(TckTarget.h2());
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            var join = byTargetName(KeyJoinValidation.TRUST).when(ID, -1L);
            var query = queryBuilder(join).build();
            var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
            try (var session = factory.openSession()) {
                var transaction = session.beginTransaction();
                try {
                    session.persist(new Sku(103L, "C", "stored:B"));
                    session.persist(new Sku(104L, "D", "stored:B"));
                    session.flush();
                    statements.clear();
                    assertThat(ModelQueryExecutor.create(session, OrderLine.class, config).first(query)).isPresent();
                    assertThat(statements).hasSize(2);
                    assertThat(statements.get(0)).contains("group by", "having");
                } finally {
                    transaction.rollback();
                }
            }
        }
    }

    @Test
    void ac_ins_11_ac_src_74_offline_reports_the_payload_instead_of_a_scan() {
        var query = queryBuilder(byTargetName(KeyJoinValidation.TRUST)).build();
        var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
        var check = PortabilityCheck.of(List.of(OrderLine.class, Sku.class), config)
                .targets(Target.of(DatabaseVendor.H2))
                .call("trusted", OrderLine.class, executor -> executor.list(query, Limit.unlimited()))
                .call("report all statements", OrderLine.class, executor -> {
                    throw new IllegalStateException("force a report");
                });
        assertThatThrownBy(check::assertPortable).isInstanceOfSatisfying(AssertionError.class, report ->
                assertThat(report.getMessage().lines()).anySatisfy(line -> assertThat(line).startsWith("trusted on ")
                        .contains(": REACHED select", "mq_sku_order_lines").doesNotContain("having")));
    }

    @Test
    void ac_src_74_offline_answers_cache_nothing_and_restores_the_callers_setting() throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(TckTarget.h2());
                var factory = recordingFactory(scratch.database(), statements)) {
            seed(factory);
            duplicateTargetNames(factory);
            var query = queryBuilder(byTargetName(KeyJoinValidation.TRUST).when(ID, -1L)).build();
            var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, config);
                statements.clear();
                var abort = new IllegalStateException("abort offline inspection");
                assertThatThrownBy(() -> TrustedKeyScans.offline(() -> {
                    assertThat(TrustedKeyScans.offline(() -> executor.first(query))).isPresent();
                    assertThat(executor.first(query)).isPresent();
                    throw abort;
                })).isSameAs(abort);
                assertThat(statements).hasSize(2).allSatisfy(sql -> assertThat(sql).contains("mq_sku_order_lines"));
                statements.clear();
                assertThatThrownBy(() -> executor.first(query))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213));
                assertThat(statements).singleElement().asString().contains("group by", "having");
            });
        }
    }

    private static <K> ModelQuery.Builder<OrderLine, K, Row> withValidationJoins(
            ModelQuery.Builder<OrderLine, K, Row> builder, long excludedTarget) {
        var composite = EntityJoin.ofKey("skuByNameAndRegion", Sku.class, JoinKind.LEFT, Uniqueness.ASSERTED,
                KeyJoinValidation.CHECK, List.of(EntityJoin.onKey(CODE, "name"), EntityJoin.onKey(ID, "region")))
                .when(ID, -1L);
        var targetId = ColumnField.of(Row.class, composite.root(), "id", Long.class);
        var trusted = byTargetName(KeyJoinValidation.TRUST).when(ID, -1L);
        return builder.joinEntity(keyJoin(KEY, JoinKind.LEFT)).joinEntity(composite).joinEntity(trusted)
                .joinFilter(composite, f -> f.ne(targetId, excludedTarget));
    }

    private static ModelQuery.Builder<OrderLine, Long, Row> validationQuery(long excludedTarget) {
        return withValidationJoins(ModelQuery.builder(LINES, row -> new Row(row.get(ID), null, null))
                .select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc()), excludedTarget);
    }

    private static void boundedReads(ModelQueryExecutor<OrderLine> executor, List<String> statements) {
        var flat = validationQuery(-1L).build();
        var keyed = validationQuery(-1L).keyset().build();
        var twoStep = validationQuery(-1L).primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        var unique = validationQuery(-1L).where(f -> f.eq(ID, 1L)).build();
        for (Runnable read : List.<Runnable>of(
                () -> assertThat(executor.list(flat, Limit.of(1))).hasSize(1),
                () -> assertThat(executor.<Row, List<Row>>stream(flat, Limit.of(1), Stream::toList)).hasSize(1),
                () -> assertThat(executor.first(flat)).isPresent(), () -> assertThat(executor.one(unique)).isPresent(),
                () -> assertThat(executor.one(flat, 1L)).isPresent(),
                () -> assertThat(executor.byKeys(flat, List.of(1L))).hasSize(1),
                () -> assertThat(executor.page(flat, PageSpec.ofOffset(0, 1), CountMode.NO_COUNT).content()).hasSize(1),
                () -> assertThat(executor.page(keyed, KeysetSpec.first(1)).content()).hasSize(1))) {
            assertKeyChecks(statements, 1, true, read);
        }
        assertKeyChecks(statements, 2, true, () ->
                assertThat(executor.page(twoStep, PageSpec.ofOffset(1, 1), CountMode.NO_COUNT).content()).hasSize(1));
        statements.clear();
        assertThat(executor.page(flat, PageSpec.ofOffset(0, 2), CountMode.COUNT).total()).hasValue(5);
        assertThat(statements).hasSize(2);
        assertKeyCheckSql(statements.get(0), false);
        assertKeyCheckSql(statements.get(1), true);
        statements.clear();
        var inline = executor.page(twoStep, PageSpec.ofOffset(1, 1), CountMode.INLINE_COUNT);
        assertThat(inline.total()).hasValue(5);
        assertThat(inline.content()).extracting(Row::id).containsExactly(2L);
        assertThat(statements).hasSize(2);
        assertKeyCheckSql(statements.get(0), false);
        assertKeyCheckSql(statements.get(1), true);
        for (boolean through : List.of(false, true)) {
            var plan = FetchPlan.of(unique.select());
            var child = children(through, () -> validationQuery(-1L));
            assertKeyChecks(statements, 2, true, () ->
                    assertThat(executor.one(unique.withFetch(plan.child(child, plan))).orElseThrow().children())
                            .isNotEmpty());
        }
    }

    private static void statementReads(ModelQueryExecutor<OrderLine> executor, long excludedTarget, boolean firstBy,
            BiConsumer<Integer, Runnable> check) {
        var flat = validationQuery(excludedTarget).build();
        var grouped = validationQuery(excludedTarget).groupBy(ID).build();
        var group = validationQuery(excludedTarget).groupBy(ID).where(f -> f.eq(ID, 2L)).build();
        check.accept(1, () -> assertThat(executor.list(flat, Limit.unlimited())).hasSize(5));
        check.accept(1, () ->
                assertThat(executor.<Row, List<Row>>stream(flat, Limit.unlimited(), Stream::toList)).hasSize(5));
        check.accept(1, () -> assertThat(executor.count(flat)).isEqualTo(5));
        check.accept(1, () -> assertThat(executor.count(grouped)).isEqualTo(5));
        check.accept(1, () -> assertThat(executor.page(flat, PageSpec.ofOffset(0, 2), CountMode.ONLY_COUNT).total())
                .hasValue(5));
        check.accept(1, () -> assertThat(executor.page(flat, PageSpec.ofOffset(0, 2), CountMode.INLINE_COUNT).total())
                .hasValue(5));
        check.accept(1, () -> assertThat(executor.list(grouped, Limit.of(2))).hasSize(2));
        check.accept(1, () ->
                assertThat(executor.<Row, List<Row>>stream(grouped, Limit.of(2), Stream::toList)).hasSize(2));
        check.accept(1, () -> assertThat(executor.first(grouped)).isPresent());
        check.accept(1, () -> assertThat(executor.one(group)).isPresent());
        check.accept(1, () -> assertThat(executor.page(grouped, PageSpec.ofOffset(0, 2), CountMode.NO_COUNT).content())
                .hasSize(2));
        check.accept(2, () -> assertThat(executor.page(grouped, PageSpec.ofOffset(0, 2), CountMode.COUNT).total())
                .hasValue(5));
        check.accept(1, () ->
                assertThat(executor.page(grouped, PageSpec.ofOffset(0, 2), CountMode.INLINE_COUNT).total())
                        .hasValue(5));
        var count = Agg.count(ID);
        var aggregate = withValidationJoins(ModelQuery.builder(LINES, row -> new Row(row.get(count), null, null))
                .select(SelectSet.of(count)), excludedTarget).build();
        check.accept(1, () -> assertThat(executor.one(aggregate)).hasValue(new Row(5L, null, null)));
        if (firstBy) {
            var first = Agg.firstBy(ID, ID.asc());
            var pick = withValidationJoins(ModelQuery.builder(LINES, row -> new Row(row.get(first), null, null))
                    .select(SelectSet.of(first)), excludedTarget).build();
            check.accept(1, () -> assertThat(executor.first(pick)).hasValue(new Row(1L, null, null)));
        }
        var keyed = validationQuery(excludedTarget).keyset().build();
        var twoStep = validationQuery(excludedTarget).primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        for (var export : List.of(flat, grouped, keyed, twoStep)) {
            check.accept(export == twoStep ? 5 : 3, () -> {
                var delivered = new ArrayList<Row>();
                assertThat(executor.export(export, ExportOptions.of(2), Function.identity(), delivered::add))
                        .isEqualTo(5);
                assertThat(delivered).extracting(Row::id).containsExactly(1L, 2L, 3L, 4L, 5L);
            });
        }
    }

    private static void assertKeyChecks(List<String> statements, int size, boolean rowGuard, Runnable read) {
        statements.clear();
        read.run();
        assertThat(statements).hasSize(size).allSatisfy(sql -> assertKeyCheckSql(sql, rowGuard));
    }

    private static void assertKeyCheckSql(String sql, boolean rowGuard) {
        var guards = ROW_KEY_CHECK.matcher(sql).results().map(match -> match.group(1)).toList();
        if (rowGuard) {
            assertThat(guards).hasSize(2);
            assertThat(guards.stream().filter(guard -> guard.contains(".code="))).hasSize(1);
            assertThat(guards.stream().filter(guard -> guard.contains(".region="))).hasSize(1);
            assertThat(SINGLE_KEY_CHECK.matcher(sql).find()).isFalse();
            assertThat(COMPOSITE_KEY_CHECK.matcher(sql).find()).isFalse();
            assertThat(sql).doesNotContain("mq_key_flag_");
        } else {
            assertThat(guards).isEmpty();
            assertThat(SINGLE_KEY_CHECK.matcher(sql).results().count()).isOne();
            assertThat(COMPOSITE_KEY_CHECK.matcher(sql).results().count()).isOne();
            // Hibernate 7 uses positional column aliases on the check source.
            assertThat(KEY_CHECK_SOURCE.matcher(sql).results().toList()).singleElement().satisfies(source -> {
                String prefix = source.group(1) + ".";
                assertThat(sql.substring(0, sql.indexOf(" from ")))
                        .endsWith("," + prefix + source.group(2) + "," + prefix + source.group(3));
            });
        }
    }

    private static void assertGroupedChildKeyChecks(ModelQueryExecutor<OrderLine> executor, List<String> statements,
            long excludedTarget, boolean duplicate) {
        var parent = validationQuery(-1L).where(f -> f.eq(ID, 1L)).build();
        var foreignKey = ColumnField.of(Row.class, LINES, "parentId", Long.class);
        var child = children(false, () -> validationQuery(excludedTarget).groupBy(foreignKey, ID));
        var plan = FetchPlan.of(parent.select());
        var query = parent.withFetch(plan.child(child, plan));
        statements.clear();
        if (duplicate) {
            assertStatementDuplicate("skuByNameAndRegion", "name, region", () -> executor.one(query));
        } else {
            assertThat(executor.one(query).orElseThrow().children()).extracting(Row::id).containsExactly(2L, 3L, 4L);
        }
        assertThat(statements).hasSize(2);
        assertKeyCheckSql(statements.get(0), true);
        assertKeyCheckSql(statements.get(1), false);
    }

    private static void assertCountDistinctCheck(List<String> statements) {
        assertThat(statements).singleElement().satisfies(KeyJoinExecutionTest::assertCountDistinctCheck);
    }

    private static void assertCountDistinctCheck(String sql) {
        assertThat(Pattern.compile("count\\(distinct [^)]*\\.name\\)").matcher(sql).results().count()).isOne();
    }

    private static void assertStatementDuplicate(String join, String attribute, ThrowingCallable read) {
        assertThatThrownBy(read).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ2213))
                .hasMessageContaining("statement check").hasMessageContaining(join)
                .hasMessageContaining("key attributes [" + attribute + "]");
    }

    private static void assertUnmappedDuplicate(AtomicInteger mapped, ThrowingCallable read) {
        assertThatThrownBy(read).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ2213))
                .hasMessageContaining("skuByName").hasMessageContaining("anchor values [stored:B]")
                .hasMessageContaining("model key [2]");
        assertThat(mapped).as("mapper invocations before MQ2213").hasValue(0);
    }

    private static EntityJoin<Row, Sku> keyJoin(ColumnField<Row, ?, String> anchor, JoinKind kind) {
        return EntityJoin.ofKey("sku", Sku.class, kind, Uniqueness.DECLARED, KeyJoinValidation.CHECK,
                List.of(EntityJoin.onKey(anchor, "code")));
    }

    private static ModelQuery.Builder<OrderLine, Long, Row> queryBuilder(EntityJoin<Row, Sku> sku) {
        return queryBuilder(sku, null);
    }

    private static ModelQuery.Builder<OrderLine, Long, Row> queryBuilder(EntityJoin<Row, Sku> sku,
            AtomicInteger mapped) {
        var targetId = ColumnField.of(Row.class, sku.root(), "id", Long.class);
        var name = ColumnField.of(Row.class, sku.root(), "name", String.class);
        RowMapper<Row> mapper = row -> {
            if (mapped != null) {
                mapped.incrementAndGet();
            }
            return new Row(row.get(ID), row.get(targetId), row.get(name));
        };
        return ModelQuery.builder(LINES, mapper)
                .joinEntity(sku).select(SelectSet.of(ID, targetId, name)).primaryKey(PrimaryKey.of(ID))
                .orderBy(ID.asc());
    }

    private static void readEveryPath(ModelQueryExecutor<OrderLine> executor, EntityJoin<Row, Sku> key,
            List<Row> expected, List<String> statements) {
        var query = queryBuilder(key).build();
        assertThat(executor.list(query, Limit.unlimited())).containsExactlyElementsOf(expected);
        assertThat(executor.count(query)).isEqualTo(expected.size());
        var page = executor.page(query, PageSpec.ofOffset(1, 2), CountMode.COUNT);
        assertThat(page.total()).hasValue(expected.size());
        assertThat(page.content()).containsExactlyElementsOf(expected.subList(1, 3));
        int primaryKeyFirst = statements.size();
        var twoStep = queryBuilder(key).primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        assertThat(executor.page(twoStep, PageSpec.ofOffset(1, 2), CountMode.NO_COUNT).content())
                .containsExactlyElementsOf(expected.subList(1, 3));
        assertThat(statements).hasSize(primaryKeyFirst + 2);
        assertThat(statements.get(primaryKeyFirst)).as("key projection").doesNotContain(".name");
        assertThat(statements.get(primaryKeyFirst + 1)).as("content projection").contains(".name");
        var keyed = queryBuilder(key).keyset().build();
        var cursor = KeysetSpec.first(2);
        for (int offset = 0; offset < expected.size(); offset += 2) {
            var keyPage = executor.page(keyed, cursor);
            int end = Math.min(offset + 2, expected.size());
            assertThat(keyPage.content()).containsExactlyElementsOf(expected.subList(offset, end));
            if (end < expected.size()) {
                cursor = KeysetSpec.after(keyPage.nextCursor().orElseThrow(), 2);
            } else {
                assertThat(keyPage.nextCursor()).isEmpty();
            }
        }
        List<Row> streamed = executor.stream(query, Limit.unlimited(), Stream::toList);
        assertThat(streamed).containsExactlyElementsOf(expected);
        assertThat(executor.first(query)).contains(expected.get(0));
        var unique = queryBuilder(key).where(f -> f.eq(ID, 2L)).build();
        assertThat(executor.one(unique)).contains(expected.get(1));
        assertThat(executor.one(query, 2L)).contains(expected.get(1));
        var byKeys = executor.byKeys(query, List.of(2L, 5L));
        assertThat(byKeys).hasSize(2).containsEntry(2L, expected.get(1))
                .containsEntry(5L, expected.get(expected.size() - 1));
        for (var export : List.of(query, keyed, twoStep)) {
            int firstStatement = statements.size();
            var rows = new ArrayList<Row>();
            assertThat(executor.export(export, ExportOptions.of(2), Function.identity(), rows::add))
                    .isEqualTo(expected.size());
            assertThat(rows).containsExactlyElementsOf(expected);
            assertThat(statements.subList(firstStatement, statements.size())).isNotEmpty().allSatisfy(sql ->
                    assertThat(Pattern.compile("count\\(distinct [^)]*\\.code\\)").matcher(sql).results().count())
                            .isEqualTo(key.keyValidation().orElse(KeyJoinValidation.TRUST)
                                    == KeyJoinValidation.CHECK ? 1 : 0));
        }
    }

    private static ChildField<Row, Row> children(boolean through, JoinKind kind) {
        return children(through, keyJoin(KEY, kind));
    }

    private static ChildField<Row, Row> children(boolean through, EntityJoin<Row, Sku> key) {
        return children(through, key, null);
    }

    private static ChildField<Row, Row> children(boolean through, EntityJoin<Row, Sku> key, AtomicInteger mapped) {
        return children(through, () -> queryBuilder(key, mapped));
    }

    private static ChildField<Row, Row> children(boolean through,
            Supplier<ModelQuery.Builder<OrderLine, ?, Row>> query) {
        return new ChildField<>() {
            @Override
            public String name() {
                return "children";
            }

            @Override
            public ColumnField<Row, ?, ?> key() {
                return ID;
            }

            @Override
            public Optional<ColumnField<Row, ?, ?>> foreignKey() {
                return through ? Optional.empty()
                        : Optional.of(ColumnField.of(Row.class, LINES, "parentId", Long.class));
            }

            @Override
            public Optional<TableField<?, ?>> through() {
                return through ? Optional.of(TableField.join(LINES, "children", JoinType.INNER)) : Optional.empty();
            }

            @Override
            public boolean isToMany() {
                return true;
            }

            @Override
            public ModelQuery.Builder<OrderLine, ?, Row> query() {
                return query.get();
            }

            @Override
            public Row with(Row parent, List<Row> rows) {
                return withChildren(parent, rows);
            }
        };
    }

    private static Row withChildren(Row parent, List<Row> rows) {
        return new Row(parent.id(), parent.targetId(), parent.name(), rows);
    }

    private static List<Row> nativeRows(TckDatabase database, String sql) throws SQLException {
        var rows = new ArrayList<Row>();
        try (var connection = database.getConnection(); var statement = connection.prepareStatement(sql);
                var result = statement.executeQuery()) {
            while (result.next()) {
                rows.add(new Row(result.getLong(1), result.getObject(2, Long.class), result.getString(3)));
            }
        }
        return rows;
    }

    private static SessionFactory recordingFactory(TckDatabase db, List<String> statements) {
        return KeyJoinFixture.factory(db, sql -> {
            statements.add(SqlSnapshots.normalize(sql));
            return sql;
        }, OrderLine.class, Sku.class);
    }
}
