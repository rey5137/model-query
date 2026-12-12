package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.Phase;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.RowMapper;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.fch.FetchTestSupport;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import com.rey.modelquery.tck.src.KeyJoinFixture.OrderLine;
import com.rey.modelquery.tck.src.KeyJoinFixture.Sku;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Selection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.SessionFactory;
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
    private static final ColumnField<KeySource, OrderLine, Long> SOURCE_ID =
            ColumnField.of(KeySource.class, LINES, "id", Long.class).named("id");
    private static final ColumnField<KeySource, OrderLine, String> SOURCE_CODE =
            ColumnField.of(KeySource.class, LINES, "skuCode", String.class).named("skuCode");
    private static final SourceQuery<KeySource> KEYS = SourceQuery.builder(KeySource.class, LINES,
            SelectSet.of(SOURCE_ID, SOURCE_CODE), PrimaryKey.of(SOURCE_ID)).where(f -> f.lt(SOURCE_ID, 5L)).build();
    private static final SourceJoin<Row, KeySource> SOURCE = SourceJoin.of("keys", KeySource.class,
            JoinKind.LEFT, List.of(SourceJoin.on(ID, SOURCE_ID)));
    private static final String NATIVE_ROWS = "select l.id, s.id, s.name from mq_sku_order_lines l ";
    private static final String NATIVE_SOURCE =
            "left join (select id, sku_code from mq_sku_order_lines where id < 5) k on k.id = l.id ";
    private static final String NATIVE_KEY_ON = " join mq_skus s on s.code = ";
    private static final Pattern KEY_ON = Pattern.compile("\\bjoin mq_skus (\\w+) on \\(*\\s*"
            + "(?:\\1\\.code\\s*=\\s*\\w+\\.sku_code|\\w+\\.sku_code\\s*=\\s*\\1\\.code)\\b",
            Pattern.CASE_INSENSITIVE);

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
                var join = keyJoin(ColumnField.over(Row.class, SOURCE.root(), SOURCE_CODE), kind);
                var query = queryBuilder(join).joinSource(SOURCE, KEYS).build();
                factory.inSession(session -> {
                    var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                    assertThat(executor.list(query, Limit.unlimited())).containsExactlyElementsOf(expected);
                    assertThat(executor.count(query)).isEqualTo(expected.size());
                });
            }

            var key = keyJoin(CODE, JoinKind.LEFT);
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
                var key = keyJoin(CODE, kind);
                factory.inTransaction(session -> readEveryPath(
                        ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults()),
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
                var query = queryBuilder(keyJoin(CODE, kind)).where(f -> f.eq(ID, 1L)).build();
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

    private static ModelQuery<OrderLine, Long, Row> query(JoinKind kind, KeyJoinValidation validation) {
        var sku = EntityJoin.ofKey("sku", Sku.class, kind, Uniqueness.DECLARED, validation,
                List.of(EntityJoin.onKey(CODE, "code")));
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
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                assertUnmappedDuplicate(mapped, () -> executor.first(duplicate));
                assertUnmappedDuplicate(mapped, () -> executor.one(duplicate));
                assertUnmappedDuplicate(mapped, () -> executor.one(query, 2L));
                assertUnmappedDuplicate(mapped, () -> executor.byKeys(query, List.of(2L)));
                assertUnmappedDuplicate(mapped,
                        () -> executor.page(query, PageSpec.ofOffset(0, 1), CountMode.NO_COUNT));
                assertUnmappedDuplicate(mapped, () -> executor.page(query, PageSpec.ofOffset(1, 1), CountMode.COUNT));
                assertUnmappedDuplicate(mapped,
                        () -> executor.page(query, PageSpec.ofOffset(1, 1), CountMode.INLINE_COUNT));
                assertUnmappedDuplicate(mapped, () -> executor.page(keyset, KeysetSpec.first(1)));
                assertUnmappedDuplicate(mapped,
                        () -> executor.page(twoStep, PageSpec.ofOffset(1, 1), CountMode.NO_COUNT));

                var parent = queryBuilder(join).where(f -> f.eq(ID, 1L)).build();
                var plan = FetchPlan.of(parent.select());
                for (boolean through : List.of(false, true)) {
                    var child = children(through, join, mapped);
                    assertUnmappedDuplicate(mapped, () -> executor.one(parent.withFetch(plan.child(child, plan))));
                }

                statements.clear();
                var trust = queryBuilder(byTargetName(KeyJoinValidation.TRUST)).where(f -> f.eq(ID, 2L)).build();
                assertThat(executor.first(trust)).isPresent();
                assertThat(statements).singleElement().asString().doesNotContain("select count(");
                statements.clear();
                assertThat(executor.list(query, Limit.unlimited()).stream().filter(row -> row.id() == 2L)).hasSize(2);
                assertThat(statements).singleElement().asString().doesNotContain("select count(");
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
            var anchor = ColumnField.over(Row.class, SOURCE.root(), SOURCE_CODE);
            var key = EntityJoin.ofKey("skuByName", Sku.class, JoinKind.LEFT, Uniqueness.ASSERTED,
                    KeyJoinValidation.CHECK, List.of(EntityJoin.onKey(anchor, "name"))).when(ID, 2L);
            var mapped = new AtomicInteger();
            var builder = queryBuilder(key, mapped).joinSource(SOURCE, KEYS).where(f -> f.eq(ID, 2L));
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
                        () -> executor.page(aliased, PageSpec.ofOffset(1, 1), CountMode.INLINE_COUNT));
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
            var join = keyJoin(CODE, JoinKind.LEFT);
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
            var join = keyJoin(CODE, JoinKind.LEFT);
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
        for (var export : List.of(query, keyed)) {
            var rows = new ArrayList<Row>();
            assertThat(executor.export(export, ExportOptions.of(2), Function.identity(), rows::add))
                    .isEqualTo(expected.size());
            assertThat(rows).containsExactlyElementsOf(expected);
        }
    }

    private static ChildField<Row, Row> children(boolean through, JoinKind kind) {
        return children(through, keyJoin(CODE, kind));
    }

    private static ChildField<Row, Row> children(boolean through, EntityJoin<Row, Sku> key) {
        return children(through, key, null);
    }

    private static ChildField<Row, Row> children(boolean through, EntityJoin<Row, Sku> key, AtomicInteger mapped) {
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
            public ModelQuery.Builder<OrderLine, Long, Row> query() {
                return queryBuilder(key, mapped);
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

    private static void seed(SessionFactory factory) {
        factory.inTransaction(session -> {
            session.persist(new Sku(101L, "A", "visible"));
            session.persist(new Sku(102L, "B", "hidden"));
            var parent = new OrderLine(1L, "stored:A");
            session.persist(parent);
            for (var child : List.of(new OrderLine(2L, "stored:B"), new OrderLine(3L, "orphan"),
                    new OrderLine(4L, null))) {
                child.parent = parent;
                session.persist(child);
            }
            session.persist(new OrderLine(5L, "stored:A"));
        });
    }
}
