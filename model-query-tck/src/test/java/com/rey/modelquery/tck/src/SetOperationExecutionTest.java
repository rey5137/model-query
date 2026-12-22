package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.ExpressionField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeysetSlice;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.Slice;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.SourceFeature;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.harness.InlineValueHandling;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckFixture;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;

/**
 * Set operations over sources: {@code union}, {@code unionAll}, {@code intersect} and {@code except}, the key
 * uniqueness each gives its result and the reads it decides (spec api/17 AC-SRC-07 to AC-SRC-11, R-SRC-05, R-SRC-06,
 * R-SRC-09; RFC 0013 §4, §6).
 */
class SetOperationExecutionTest {

    private static final SourceQuery<DispatchFeed> LIVE = QDispatchFeed.source().build();
    private static final SourceQuery<DispatchFeed> SHELVED = QShelvedDispatchFeed.source().build();
    /** The live branch and the shelved one: each fixes its own discriminator, so no key repeats (R-SRC-06). */
    private static final SourceQuery<DispatchFeed> DISJOINT = LIVE.union(SHELVED);

    // ---- AC-SRC-07

    @TckTest
    void ac_src_07_nulls_match_across_branches_and_counts_include_copies(TckDatabase db) {
        // TckFixture seeds a NULL sort_text on every seventh row.
        var a = QNullableBranch.source().where(f -> f.eq(QNullableBranch.ID, 7L)).build();
        var b = QNullableBranch.source().build();
        withExecutor(db, NullableBranch.class, executor -> {
            var shared = new NullableFeed(7L, null);
            assertThat(counted(executor, a.union(b))).hasSize(TckFixture.NULLABLE_SORT_ROWS)
                    .containsOnlyOnce(shared);
            assertThat(counted(executor, a.unionAll(b))).hasSize(TckFixture.NULLABLE_SORT_ROWS + 1)
                    .filteredOn(shared::equals).hasSize(2);
            assertThat(counted(executor, a.intersect(b))).containsExactly(shared);
            assertThat(counted(executor, a.except(b))).isEmpty();
            assertThat(counted(executor, b.except(a))).hasSize(TckFixture.NULLABLE_SORT_ROWS - 1)
                    .contains(new NullableFeed(14L, null)).extracting(NullableFeed::id).doesNotContain(7L);
        });
    }

    private static List<NullableFeed> counted(ModelQueryExecutor<NullableBranch> executor,
            SourceQuery<NullableBranch> source) {
        var query = QNullableFeed.query(source).select(QNullableFeed.ALL).orderBy(QNullableFeed.ID.asc()).build();
        var result = executor.list(query, Limit.unlimited());
        assertThat(executor.count(query)).isEqualTo(result.size());
        return result;
    }

    @TckTest
    void ac_src_07_nested_operations_follow_call_order(TckDatabase db) throws SQLException {
        String live = "select 'live', id, status from orders";
        String shelved = "select 'shelved', id, sort_text from nullable_sort_rows";
        var intersection = rows(db, "select * from (" + live + " union all " + shelved + ") u intersect " + shelved);
        var union = rows(db, "select * from (" + live + " except " + live + ") e union " + shelved);
        withExecutor(db, DispatchFeed.class, executor -> {
            var first = rows(LIVE.unionAll(SHELVED).intersect(SHELVED));
            var second = rows(LIVE.except(LIVE).union(SHELVED));
            assertThat(dispatch(executor.list(first, Limit.unlimited())))
                    .containsExactlyInAnyOrderElementsOf(intersection);
            assertThat(dispatch(executor.list(second, Limit.unlimited()))).containsExactlyInAnyOrderElementsOf(union);
        });
    }

    @TckTest
    void ac_src_07_unsupported_operations_are_mq4015_before_any_statement(TckDatabase db) {
        for (var feature : List.of(SourceFeature.INTERSECT, SourceFeature.EXCEPT)) {
            var config = ModelQueryConfig.defaults().vendorProfiles(List.of(
                    SourceQueryExecutionTest.withoutSourceFeature(db, feature)));
            var query = rows(feature == SourceFeature.INTERSECT ? LIVE.intersect(SHELVED) : LIVE.except(SHELVED));
            List<String> sql = SqlSnapshots.capture(db, ds -> {
                try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
                    sf.inSession(em -> {
                        var executor = ModelQueryExecutor.create(em, DispatchFeed.class, config);
                        assertThatThrownBy(() -> executor.list(query, Limit.unlimited()))
                                .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ4015))
                                .hasMessageContaining("SourceFeature." + feature);
                    });
                }
            });
            assertThat(sql).isEmpty();
        }
    }

    @TckTest
    void ac_src_07_a_union_renders_the_distinct_sql_and_removes_the_rows_both_branches_yield(TckDatabase db)
            throws SQLException {
        List<DispatchRow> rows = new ArrayList<>();
        List<String> sql = SqlSnapshots.assertMatches(db, "src-07-union", ds -> withExecutor(ds, DispatchFeed.class,
                executor -> rows.addAll(executor.list(rows(DISJOINT), Limit.unlimited()))));

        assertThat(sql).isNotEmpty();
        assertThat(rows).hasSize(TckFixture.ORDERS + TckFixture.NULLABLE_SORT_ROWS);
        assertThat(dispatch(rows)).containsExactlyInAnyOrderElementsOf(rows(db,
                "select 'live', id, status from orders union select 'shelved', id, sort_text from nullable_sort_rows"));
    }

    @TckTest
    void ac_src_07_a_union_all_renders_the_sql_that_keeps_the_copies(TckDatabase db) throws SQLException {
        List<DispatchRow> rows = new ArrayList<>();
        List<String> sql = SqlSnapshots.assertMatches(db, "src-07-union-all", ds -> withExecutor(ds,
                DispatchFeed.class, executor -> rows.addAll(executor.list(rows(LIVE.unionAll(SHELVED)),
                        Limit.unlimited()))));

        assertThat(sql).isNotEmpty();
        assertThat(dispatch(rows)).containsExactlyInAnyOrderElementsOf(
                rows(db, "select 'live', id, status from orders "
                        + "union all select 'shelved', id, sort_text from nullable_sort_rows"));
    }

    @TckTest
    void ac_src_07_an_intersect_renders_the_sql_that_keeps_the_shared_rows(TckDatabase db) throws SQLException {
        List<DispatchRow> rows = new ArrayList<>();
        List<String> sql = SqlSnapshots.assertMatches(db, "src-07-intersect", ds -> withExecutor(ds,
                DispatchFeed.class, executor -> rows.addAll(executor.list(rows(LIVE.intersect(SHELVED)),
                        Limit.unlimited()))));

        assertThat(sql).isNotEmpty();
        // The branches' discriminators differ, so no row of one is a row of the other.
        assertThat(rows).isEmpty();
        assertThat(rows(db, "select 'live', id, status from orders intersect "
                + "select 'shelved', id, sort_text from nullable_sort_rows")).isEmpty();
    }

    @TckTest
    void ac_src_07_an_except_renders_the_sql_that_removes_the_right_branch(TckDatabase db) throws SQLException {
        List<DispatchRow> rows = new ArrayList<>();
        List<String> sql = SqlSnapshots.assertMatches(db, "src-07-except", ds -> withExecutor(ds, DispatchFeed.class,
                executor -> rows.addAll(executor.list(rows(LIVE.except(SHELVED)), Limit.unlimited()))));

        assertThat(sql).isNotEmpty();
        assertThat(dispatch(rows)).containsExactlyInAnyOrderElementsOf(
                rows(db, "select 'live', id, status from orders "
                        + "except select 'shelved', id, sort_text from nullable_sort_rows"));
    }

    @TckTest
    void ac_src_07_a_nested_operation_renders_the_tree_in_the_order_it_was_written(TckDatabase db) throws SQLException {
        List<DispatchRow> rows = new ArrayList<>();
        List<String> sql = SqlSnapshots.assertMatches(db, "src-07-nested", ds -> withExecutor(ds, DispatchFeed.class,
                executor -> rows.addAll(executor.list(rows(DISJOINT.except(SHELVED)), Limit.unlimited()))));

        assertThat(sql).isNotEmpty();
        assertThat(dispatch(rows)).containsExactlyInAnyOrderElementsOf(rows(db,
                "(select 'live', id, status from orders union select 'shelved', id, sort_text from nullable_sort_rows)"
                        + " except select 'shelved', id, sort_text from nullable_sort_rows"));
    }

    // ---- AC-SRC-81

    @TckTest
    void ac_src_81_unique_set_results_support_every_keyed_read(TckDatabase db) {
        var paid = QPaidDispatchFeed.source().where(f -> f.eq(QPaidDispatchFeed.ID, 1L)).build();
        var fifth = QPaidDispatchFeed.source().where(f -> f.eq(QPaidDispatchFeed.ID, 5L)).build();
        var both = QPaidDispatchFeed.source().where(f -> f.lte(QPaidDispatchFeed.ID, 5L)
                .eq(QPaidDispatchFeed.LABEL, "PAID")).build();
        var shipped = QShippedDispatchFeed.source().where(f -> f.eq(QShippedDispatchFeed.ID, 2L)).build();
        var first = new DispatchRow("PAID", 1L, "PAID");
        var next = new DispatchRow("PAID", 5L, "PAID");
        var other = new DispatchRow("SHIPPED", 2L, "SHIPPED");
        assertKeyedReads(db, both.intersect(paid), List.of(first), next);
        assertKeyedReads(db, both.except(fifth), List.of(first), next);
        assertKeyedReads(db, paid.union(shipped), List.of(first, other), next);
        assertKeyedReads(db, paid.union(fifth), List.of(first, next), other);
        assertKeyedReads(db, paid.union(shipped).except(paid), List.of(other), first);

        withExecutor(db, DispatchFeed.class, executor -> {
            var query = QDispatchRow.query(paid.union(SHELVED)).select(QDispatchRow.ALL)
                    .orderBy(QDispatchRow.BRANCH.asc(), QDispatchRow.ID.asc()).keyset().build();
            var page = executor.page(query, KeysetSpec.first(1));
            assertThat(page.content()).containsExactly(first);
            var after = KeysetSpec.after(page.nextCursor().orElseThrow(), 1);
            assertThat(executor.page(query, after).content()).containsExactly(new DispatchRow("shelved", 1L, "t01"));
            assertThat(executor.one(query, List.of("shelved", 3000L)))
                    .contains(new DispatchRow("shelved", 3000L, "t00"));
        });
    }

    private static final QueryParam<String> LABEL = QueryParam.of("label", String.class);

    private static SourceQuery<DispatchFeed> labelled(String branch, long id, String value) {
        var label = Expr.<PaidDispatchFeed, String>param(LABEL).named("label");
        return SourceQuery.builder(PaidDispatchFeed.class, QPaidDispatchFeed.ROOT,
                        SelectSet.of(QPaidDispatchFeed.BRANCH, QPaidDispatchFeed.ID, label), QPaidDispatchFeed.KEY)
                .shape(DispatchFeed.class).discriminator(QPaidDispatchFeed.BRANCH, branch)
                .where(f -> f.eq(QPaidDispatchFeed.ID, id)).bind(LABEL, value).build();
    }

    @TckTest
    void ac_src_81_branch_labels_keep_both_rows_and_refuse_keyed_reads_before_sql(TckDatabase db) {
        var source = labelled("PAID", 1L, "A").union(labelled("PAID", 1L, "B"));
        var query = QDispatchRow.query(source).select(QDispatchRow.ALL)
                .orderBy(QDispatchRow.BRANCH.asc(), QDispatchRow.ID.asc()).build();
        var a = new DispatchRow("PAID", 1L, "A");
        var b = new DispatchRow("PAID", 1L, "B");
        try (SessionFactory sf = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db))) {
            sf.inTransaction(em -> {
                var executor = ModelQueryExecutor.create(em, DispatchFeed.class, ModelQueryConfig.defaults());
                assertThat(executor.list(query, Limit.unlimited())).containsExactlyInAnyOrder(a, b);
                assertThat(executor.count(query)).isEqualTo(2);
                assertThat(executor.first(query).orElseThrow()).isIn(a, b);
                var streamed = executor.stream(query, Limit.unlimited(), Stream::toList);
                assertThat(streamed).containsExactlyInAnyOrder(a, b);
                assertThat(executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT).content()).containsExactly(a);
                assertThat(executor.page(query, PageSpec.of(1, 1), CountMode.NO_COUNT).content()).containsExactly(b);
            });
        }

        var plan = FetchPlan.of(QDispatchItems.ALL).child(QDispatchItems.ITEMS, FetchPlan.of(QOrderItemLine.ALL));
        var parent = QDispatchItems.query(source).fetch(plan).build();
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, DispatchFeed.class, executor -> {
            assertRefusal(MqCode.MQ1901, () -> rowsBuilder(source).keyset().build());
            assertRefusal(MqCode.MQ1901, () -> rowsBuilder(source)
                    .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build());
            assertRefusal(MqCode.MQ2212, () -> executor.export(query, ExportOptions.of(1), page -> page, row -> { }));
            assertRefusal(MqCode.MQ2212, () -> executor.byKeys(query, List.of(key(a))));
            assertRefusal(MqCode.MQ2212, () -> executor.one(query, key(a)));
            assertRefusal(MqCode.MQ2212, () -> executor.list(parent, Limit.of(1)));
            var root = TableField.root(OrderEntity.class);
            var id = ColumnField.of(DispatchRow.class, root, "id", Long.class);
            var status = ColumnField.of(DispatchRow.class, root, "status", String.class);
            var join = SourceJoin.of("dispatch", DispatchFeed.class, JoinKind.INNER,
                    List.of(SourceJoin.on(status, QDispatchFeed.BRANCH), SourceJoin.on(id, QDispatchFeed.ID)));
            var label = ColumnField.over(DispatchRow.class, join.root(), QDispatchFeed.LABEL);
            assertRefusal(MqCode.MQ1910, () -> ModelQuery.builder(root, row -> new DispatchRow(
                            row.get(status), row.get(id), row.get(label)))
                    .joinSource(join, source).select(SelectSet.of(status, id, label)).build());
        }));
        assertThat(sql).isEmpty();
    }

    private static void assertRefusal(MqCode code, Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(code));
    }

    @TckTest
    void ac_src_81_filter_params_and_disjoint_discriminators_keep_keyed_reads(TckDatabase db) {
        var max = QueryParam.of("max", Long.class);
        var paid = QPaidDispatchFeed.source().where(f -> f.eq(QPaidDispatchFeed.LABEL, "PAID")
                .compare(QPaidDispatchFeed.ID, Op.LTE, Expr.param(max)));
        var other = new DispatchRow("SHIPPED", 2L, "SHIPPED");
        assertKeyedReads(db, paid.bind(max, 1L).build().union(paid.bind(max, 5L).build()),
                List.of(new DispatchRow("PAID", 1L, "PAID"), new DispatchRow("PAID", 5L, "PAID")), other);
        assertKeyedReads(db, labelled("PAID", 1L, "A").union(labelled("SHIPPED", 2L, "B")),
                List.of(new DispatchRow("PAID", 1L, "A"), new DispatchRow("SHIPPED", 2L, "B")),
                new DispatchRow("PAID", 5L, "A"));
    }

    private static SourceQuery<DispatchRow> projected(SourceQuery<DispatchFeed> inner) {
        return SourceQuery.builder(DispatchRow.class, QDispatchRow.ROOT, QDispatchRow.ALL, QDispatchRow.KEY, inner)
                .build();
    }

    private static SourceQuery<DispatchFeed> suffixed(String suffix) {
        var label = Expr.concat(QPaidDispatchFeed.LABEL, suffix).named("label");
        return SourceQuery.builder(PaidDispatchFeed.class, QPaidDispatchFeed.ROOT,
                        SelectSet.of(QPaidDispatchFeed.BRANCH, QPaidDispatchFeed.ID, label), QPaidDispatchFeed.KEY)
                .shape(DispatchFeed.class).discriminator(QPaidDispatchFeed.BRANCH, "PAID")
                .where(f -> f.eq(QPaidDispatchFeed.ID, 1L)).build();
    }

    @TckTest
    void ac_src_81_different_literal_suffixes_keep_both_rows_and_refuse_keyed_reads(TckDatabase db) {
        var source = suffixed("A").union(suffixed("B"));
        assertThat(source.unique()).isFalse();
        assertRefusal(MqCode.MQ1901, () -> rowsBuilder(source).keyset().build());
        var query = rows(source);
        withExecutor(db, DispatchFeed.class, executor -> assertThat(executor.list(query, Limit.unlimited()))
                .containsExactlyInAnyOrder(new DispatchRow("PAID", 1L, "PAIDA"), new DispatchRow("PAID", 1L, "PAIDB")));
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, DispatchFeed.class, executor -> {
            assertRefusal(MqCode.MQ2212, () -> executor.export(query, ExportOptions.of(1), page -> page, row -> { }));
        }));
        assertThat(sql).isEmpty();
    }

    @Test
    void ac_src_81_ungrouped_sources_inherit_and_compare_inner_literal_projections() {
        var a = suffixed("A");
        var b = suffixed("B");
        assertThat(projected(a.union(b)).unique()).isFalse();
        assertThat(projected(a).union(projected(b)).unique()).isFalse();
        assertThat(projected(a.intersect(b)).union(projected(a)).unique()).isFalse();
        assertThat(a.union(suffixed("A")).unique()).isTrue();
        assertThat(projected(a).union(projected(suffixed("A"))).unique()).isTrue();
    }

    @Test
    void ac_src_81_identical_random_projections_do_not_prove_uniqueness() {
        record Draw(Long id, Double sample) {}
        var id = ColumnField.of(Draw.class, QOrderSource.ROOT, "id", Long.class).named("id");
        var sample = Expr.<Draw, Double>function("random", Double.class).named("sample");
        var branch = SourceQuery.builder(Draw.class, QOrderSource.ROOT, SelectSet.of(id, sample), PrimaryKey.of(id));
        var source = branch.build().union(branch.build());
        assertThat(source.unique()).isFalse();
        var root = TableField.source(Draw.class);
        var key = ColumnField.over(Long.class, root, id);
        var query = ModelQuery.builder(root, row -> row.get(key), source)
                .select(SelectSet.of(key)).primaryKey(PrimaryKey.of(key)).orderBy(key.asc());
        assertRefusal(MqCode.MQ1901, () -> query.keyset().build());
    }

    @Test
    void ac_src_81_nested_functions_exclude_an_otherwise_deterministic_case() {
        var stable = caseLabel(Expr.coalesce(QOrderSource.STATUS, "unknown"));
        var opaque = caseLabel(Expr.function("upper", String.class, QOrderSource.STATUS));
        assertThat(stable.union(stable).unique()).isTrue();
        assertThat(opaque.union(opaque).unique()).isFalse();
    }

    private static SourceQuery<OrderSource> caseLabel(ExpressionField<OrderSource, String> operand) {
        var status = QOrderSource.STATUS;
        var label = Expr.cases(OrderSource.class, String.class)
                .when(f -> f.eq(operand, "PAID"), Expr.concat(status, "A")).otherwise(status).named("status");
        return SourceQuery.builder(OrderSource.class, QOrderSource.ROOT,
                SelectSet.of(QOrderSource.ID, label, QOrderSource.TOTAL), QOrderSource.KEY).build();
    }

    @Test
    void ac_src_81_one_model_union_checks_inner_projections_and_propagates_uniqueness_per_node() {
        var a = labelled("PAID", 1L, "A");
        var b = labelled("PAID", 1L, "B");
        var both = a.union(b);
        assertThat(a.union(a).unique()).isFalse();
        assertThat(projected(a).unique()).isTrue();
        assertThat(projected(a).union(projected(b)).unique()).isFalse();
        assertThat(projected(both).unique()).isFalse();
        assertThat(projected(LIVE).union(projected(LIVE)).unique()).isTrue();
        assertThat(projected(a.intersect(b)).union(projected(LIVE)).unique()).isFalse();
        var grouped = SourceQuery.builder(DispatchRow.class, QDispatchRow.ROOT, QDispatchRow.ALL,
                PrimaryKey.composite(QDispatchRow.BRANCH, QDispatchRow.ID, QDispatchRow.LABEL),
                QDispatchRow.ALL, both).build();
        assertThat(grouped.unique()).isTrue();
        assertThat(both.except(a).unique()).isFalse();
        assertThat(a.except(both).unique()).isTrue();
        assertThat(both.intersect(a).unique()).isTrue();
        assertThat(both.intersect(both).unique()).isFalse();
        var shipped = labelled("SHIPPED", 2L, "B");
        assertThat(both.union(shipped).unique()).isFalse();
        assertThat(shipped.unionAll(both).unique()).isFalse();
    }

    @Test
    void ac_src_81_a_nested_param_excludes_the_shortcut_without_a_discriminator() {
        var status = Expr.concat(QOrderSource.STATUS, Expr.param(LABEL)).named("status");
        var orders = SourceQuery.builder(OrderSource.class, QOrderSource.ROOT,
                SelectSet.of(QOrderSource.ID, status, QOrderSource.TOTAL), QOrderSource.KEY);
        var a = orders.bind(LABEL, "A").build();
        var b = orders.bind(LABEL, "B").build();
        assertThat(a.union(b).unique()).isFalse();
    }

    @Test
    void ac_src_81_grouped_and_windowed_inputs_keep_their_keys_but_not_the_one_model_shortcut() {
        var grouped = QQuantitySource.source().build();
        var quantities = SourceQuery.builder(QuantityFeed.class, QQuantityFeed.ROOT, QQuantityFeed.ALL,
                QQuantityFeed.KEY, grouped).build();
        assertThat(grouped.unique()).isTrue();
        assertThat(quantities.unique()).isTrue();
        assertThat(quantities.union(quantities).unique()).isFalse();

        var ranked = QRankedActivity.source(LIVE).build();
        var activities = SourceQuery.builder(RankedActivityRow.class, QRankedActivityRow.ROOT, QRankedActivityRow.ALL,
                QRankedActivityRow.KEY, ranked).build();
        assertThat(activities.unique()).isTrue();
        assertThat(activities.union(activities).unique()).isFalse();
    }

    private static List<Object> key(DispatchRow row) {
        return List.of(row.branch(), row.id());
    }

    private static void assertKeyedReads(TckDatabase db, SourceQuery<DispatchFeed> source,
            List<DispatchRow> expected, DispatchRow excluded) {
        withExecutor(db, DispatchFeed.class, executor -> {
            var query = QDispatchRow.query(source).select(QDispatchRow.ALL)
                    .orderBy(QDispatchRow.BRANCH.asc(), QDispatchRow.ID.asc()).keyset().build();
            var page = executor.page(query, KeysetSpec.first(1));
            assertThat(page.content()).containsExactly(expected.get(0));
            if (expected.size() == 2) {
                page = executor.page(query, KeysetSpec.after(page.nextCursor().orElseThrow(), 1));
                assertThat(page.content()).containsExactly(expected.get(1));
            }
            assertThat(page.hasNext()).isFalse();
            var keys = Stream.concat(expected.stream(), Stream.of(excluded))
                    .map(SetOperationExecutionTest::key).toList();
            var found = executor.byKeys(query, keys);
            assertThat(found).hasSize(expected.size()).doesNotContainKey(key(excluded));
            for (var row : expected) {
                assertThat(found).containsEntry(key(row), row);
                assertThat(executor.one(query, key(row))).contains(row);
            }
            assertThat(executor.one(query, key(excluded))).isEmpty();

            var plan = FetchPlan.of(QDispatchItems.ALL).child(QDispatchItems.ITEMS, FetchPlan.of(QOrderItemLine.ALL));
            var parent = QDispatchItems.query(source).orderBy(QDispatchItems.BRANCH.asc(), QDispatchItems.ID.asc())
                    .fetch(plan).build();
            var parents = executor.list(parent, Limit.of(3));
            assertThat(parents).extracting(row -> new DispatchRow(row.branch(), row.id(), row.label()))
                    .containsExactlyElementsOf(expected);
            for (var row : parents) {
                if (row.id() == 1L) {
                    assertThat(row.items()).extracting(OrderItemLine::id)
                            .containsExactlyInAnyOrder(1L, 5001L, 10001L, 15001L);
                } else {
                    assertThat(row.items()).isNotEmpty();
                }
            }
        });

        var orders = TableField.root(OrderEntity.class);
        var id = ColumnField.of(DispatchRow.class, orders, "id", Long.class);
        var status = ColumnField.of(DispatchRow.class, orders, "status", String.class);
        var join = SourceJoin.of("dispatch", DispatchFeed.class, JoinKind.INNER,
                List.of(SourceJoin.on(status, QDispatchFeed.BRANCH), SourceJoin.on(id, QDispatchFeed.ID)));
        var label = ColumnField.over(DispatchRow.class, join.root(), QDispatchFeed.LABEL);
        var joined = ModelQuery.builder(orders, row -> new DispatchRow(row.get(status), row.get(id), row.get(label)))
                .joinSource(join, source).select(SelectSet.of(status, id, label)).primaryKey(PrimaryKey.of(id))
                .orderBy(id.asc()).build();
        withExecutor(db, OrderEntity.class, executor ->
                assertThat(executor.list(joined, Limit.unlimited())).containsExactlyElementsOf(expected));
    }

    // ---- AC-SRC-08

    @TckTest
    void ac_src_08_a_discriminated_feed_is_exported_by_keyset_without_a_repeated_key(TckDatabase db) {
        List<DispatchRow> exported = new ArrayList<>();
        long[] count = new long[1];
        withExecutor(db, DispatchFeed.class, executor -> count[0] = executor.export(
                rowsBuilder(DISJOINT).keyset().build(), ExportOptions.of(500), page -> page, exported::add));

        assertThat(count[0]).isEqualTo(TckFixture.ORDERS + TckFixture.NULLABLE_SORT_ROWS);
        assertThat(exported).doesNotHaveDuplicates();
    }

    /**
     * Under inline value handling a keyset page over the feed binds its cursor's values, the branch tag and the id,
     * while the branches' own tags stay structural literals of their CTE bodies; it reads the default setting's pages
     * (api/12 R-FLT-08; TCK AC-FLT-35's {@code source-keyset}).
     */
    @TckTest
    void ac_src_08_ac_flt_35_under_inline_value_handling_a_keyset_cursor_over_a_feed_binds_its_values(
            TckDatabase db) {
        var query = rowsBuilder(DISJOINT).keyset().build();
        List<List<DispatchRow>> expected = new ArrayList<>();
        withExecutor(db, DispatchFeed.class, executor -> expected.addAll(twoPages(executor, query, null)));
        assertThat(expected.get(1)).hasSize(5);

        try (InlineValueHandling inline = InlineValueHandling.open(db)) {
            List<List<DispatchRow>> pages = new ArrayList<>();
            List<List<String>> statements = new ArrayList<>();
            inline.factory().inSession(em -> pages.addAll(twoPages(ModelQueryExecutor.create(em, DispatchFeed.class,
                    ModelQueryConfig.defaults()), query, new PageWatch(inline, statements))));

            assertThat(pages).isEqualTo(expected);
            // Page 2's cursor (live, 7) adds no 'live': only the bodies' discriminator tags carry one
            assertThat(tags(statements.get(1))).isEqualTo(tags(statements.get(0))).isPositive();
        }
    }

    /** Watches each page's statements, the second page's cursor id as an input. */
    private record PageWatch(InlineValueHandling inline, List<List<String>> statements) {}

    /** Page 1 of 7 rows over {@code query}, then the 5 rows after its cursor. */
    private static List<List<DispatchRow>> twoPages(ModelQueryExecutor<DispatchFeed> executor,
            ModelQuery<DispatchFeed, ?, DispatchRow> query, PageWatch watch) {
        if (watch != null) {
            watch.inline().watch();
        }
        KeysetSlice<DispatchRow> first = executor.page(query, KeysetSpec.first(7));
        if (watch != null) {
            watch.statements().add(watch.inline().statements());
            watch.inline().watch(List.of(first.content().get(6).id()), List.of("'live'", "'shelved'"));
        }
        KeysetSlice<DispatchRow> second = executor.page(query, KeysetSpec.after(first.nextCursor().orElseThrow(), 5));
        if (watch != null) {
            watch.statements().add(watch.inline().statements());
        }
        return List.of(first.content(), second.content());
    }

    /** How many {@code 'live'} literals {@code statements} carry. */
    private static long tags(List<String> statements) {
        return statements.stream().mapToLong(sql -> sql.split("'live'", -1).length - 1L).sum();
    }

    // ---- AC-SRC-09

    @TckTest
    void ac_src_09_an_owned_union_shared_list_from_one_branch_model_is_paged_by_keyset(TckDatabase db) {
        SourceQuery<OrderSource> owned = QOrderSource.source().where(f -> f.eq(QOrderSource.STATUS, "PAID")).build();
        var query = QOrderFeed.query(owned.union(QOrderSource.source().build())).select(QOrderFeed.ALL)
                .orderBy(QOrderFeed.ID.asc()).keyset().build();

        List<OrderFeed> walked = new ArrayList<>();
        withExecutor(db, OrderSource.class, executor -> {
            KeysetSpec spec = KeysetSpec.first(500);
            while (true) {
                KeysetSlice<OrderFeed> page = executor.page(query, spec);
                walked.addAll(page.content());
                if (!page.hasNext()) {
                    return;
                }
                spec = KeysetSpec.after(page.nextCursor().orElseThrow(), 500);
            }
        });

        // The owned rows are the shared ones' subset with the same columns, so the distinct union is the shared list.
        assertThat(walked).hasSize(TckFixture.ORDERS);
        assertThat(walked.stream().map(OrderFeed::id).toList()).isSorted().doesNotHaveDuplicates();
    }

    // ---- AC-SRC-10

    @TckTest
    void ac_src_10_offset_pages_over_a_non_unique_union_all_with_duplicate_keys_and_ties_lose_no_row(
            TckDatabase db) {
        // Every order twice, and only four distinct status values to order by: pages end on ties.
        var query = QOrderFeed.query(twice()).select(QOrderFeed.ALL).orderBy(QOrderFeed.STATUS.asc()).build();

        List<OrderFeed> walked = new ArrayList<>();
        List<OrderFeed> all = new ArrayList<>();
        withExecutor(db, OrderSource.class, executor -> {
            int page = 0;
            Slice<OrderFeed> slice;
            do {
                slice = executor.page(query, PageSpec.of(page++, 700), CountMode.NO_COUNT);
                walked.addAll(slice.content());
            } while (slice.hasNext());
            all.addAll(executor.list(query, Limit.unlimited()));
        });

        assertThat(walked).hasSize(2 * TckFixture.ORDERS);
        assertThat(all).hasSize(2 * TckFixture.ORDERS);
        assertThat(walked).containsExactlyInAnyOrderElementsOf(all);
        // Every order is read exactly twice across the pages: no row lost to a tie, none repeated by one.
        assertThat(walked.stream().collect(java.util.stream.Collectors.groupingBy(OrderFeed::id,
                java.util.stream.Collectors.counting()))).hasSize(TckFixture.ORDERS)
                .allSatisfy((id, times) -> assertThat(times).isEqualTo(2L));
    }

    // ---- AC-SRC-11

    @TckTest
    void ac_src_11_mq1904_is_raised_before_any_statement(TckDatabase db) {
        List<String> sql = SqlSnapshots.capture(db, ds -> {
            SourceQuery<DispatchFeed> live = QDispatchFeed.source().build();
            assertThatThrownBy(() -> live.unionAll(live))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1904))
                    .hasMessageContaining("live");
        });

        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_src_11_mq1901_is_raised_before_any_statement(TckDatabase db) {
        List<String> sql = SqlSnapshots.capture(db, ds -> assertThatThrownBy(() -> QOrderFeed.query(twice())
                .select(QOrderFeed.ALL).orderBy(QOrderFeed.ID.asc()).keyset().build())
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1901))
                .hasMessageContaining("no unique key"));

        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_src_11_mq2212_is_raised_before_any_statement(TckDatabase db) {
        var feed = QOrderFeed.query(twice()).select(QOrderFeed.ALL).orderBy(QOrderFeed.ID.asc()).build();
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderSource.class, executor ->
                assertThatThrownBy(() -> executor.byKeys(feed, List.of(1L, 2L)))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ2212))
                        .hasMessageContaining("byKeys")));

        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_src_11_mq2212_is_raised_for_one_by_key_and_export_before_any_statement(TckDatabase db) {
        var feed = QOrderFeed.query(twice()).select(QOrderFeed.ALL).orderBy(QOrderFeed.ID.asc()).build();
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderSource.class, executor -> {
            assertThatThrownBy(() -> executor.one(feed, 1L))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2212));
            assertThatThrownBy(() -> executor.export(feed, ExportOptions.of(500), page -> page, row -> { }))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2212));
        }));

        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_src_11_mq2212_is_raised_for_a_fetch_plan_with_a_child_over_a_non_unique_source(TckDatabase db) {
        var plan = FetchPlan.of(QOrderItemsFeed.ALL).child(QOrderItemsFeed.ITEMS, FetchPlan.of(QOrderItemLine.ALL));
        var feed = QOrderItemsFeed.query(twice()).orderBy(QOrderItemsFeed.ID.asc()).fetch(plan).build();
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderSource.class, executor -> {
            assertThatThrownBy(() -> executor.list(feed, Limit.of(10)))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2212));
            // A stream has no page, so it refuses any plan with a child on its own (MQ2605), before the source is read.
            assertThatThrownBy(() -> executor.stream(feed, Limit.of(10), Stream::toList))
                    .isInstanceOfSatisfying(ModelQueryException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2605));
        }));

        assertThat(sql).isEmpty();
    }

    // ---- AC-EXE-33

    /** A source's model whose value is NULL in one branch and bound in the other. */
    static final class Reading {}

    record ReadingRow(Long id, Long value) {}

    private static final QueryParam<Long> VALUE = QueryParam.of("value", Long.class);

    @TckTest
    void ac_exe_33_first_over_an_overlapping_union_is_the_offset_pages_first_row(TckDatabase db) {
        // The key and the order values are equal in both rows; only the label tells them apart.
        var labels = QDispatchRow.query(labelled("PAID", 1L, "B").union(labelled("PAID", 1L, "A")))
                .select(QDispatchRow.ALL).orderBy(QDispatchRow.BRANCH.asc(), QDispatchRow.ID.asc()).build();
        assertThat(firstAsPage(db, DispatchFeed.class, labels)).isEqualTo(new DispatchRow("PAID", 1L, "A"));
        assertThat(firstAsPage(db, DispatchFeed.class, QDispatchRow.query(labelled("PAID", 1L, "A")
                .union(labelled("PAID", 1L, "B"))).select(QDispatchRow.ALL).build()))
                .isEqualTo(new DispatchRow("PAID", 1L, "A"));

        // Order 1 has no referrer: (1, NULL) and (1, 7). The NULL sorts where the vendor puts it, in both reads,
        // as a selected column that closes the order and as the query's own key.
        var orders = TableField.root(OrderEntity.class);
        var id = ColumnField.of(Reading.class, orders, "id", Long.class).named("id");
        var referrer = ColumnField.of(Reading.class, orders, "referrerId", Long.class).named("value");
        var none = SourceQuery.builder(Reading.class, orders, SelectSet.of(id, referrer), PrimaryKey.of(id))
                .where(f -> f.eq(id, 1L)).build();
        var seven = SourceQuery.builder(Reading.class, orders,
                        SelectSet.of(id, Expr.<Reading, Long>param(VALUE).named("value")), PrimaryKey.of(id))
                .where(f -> f.eq(id, 1L)).bind(VALUE, 7L).build();
        var root = TableField.source(Reading.class);
        var outerId = ColumnField.over(ReadingRow.class, root, id);
        var outerValue = ColumnField.over(ReadingRow.class, root, referrer);
        var readings = ModelQuery.<Reading, ReadingRow>builder(root,
                        row -> new ReadingRow(row.get(outerId), row.get(outerValue)), none.unionAll(seven))
                .select(SelectSet.of(outerId, outerValue)).orderBy(outerId.asc());
        var closed = firstAsPage(db, Reading.class, readings.primaryKey(PrimaryKey.of(outerId)).build());
        assertThat(firstAsPage(db, Reading.class, readings.primaryKey(PrimaryKey.of(outerValue)).build()))
                .isEqualTo(closed);

        // An aggregate alone is one row, which needs no order.
        var lines = Agg.count(outerId);
        var counted = ModelQuery.<Reading, ReadingRow>builder(root, row -> new ReadingRow(row.get(lines), null),
                none.unionAll(seven)).select(SelectSet.of(lines)).build();
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, Reading.class,
                executor -> assertThat(executor.first(counted)).contains(new ReadingRow(2L, null))));
        assertThat(sql).singleElement().asString().doesNotContain("order by");
    }

    /** {@code query}'s {@code first}, checked to be its offset page's first row, chosen by the same order. */
    private static <E, M> M firstAsPage(TckDatabase db, Class<E> source, ModelQuery<E, ?, M> query) {
        List<M> rows = new ArrayList<>();
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, source, executor -> {
            rows.add(executor.first(query).orElseThrow());
            rows.addAll(executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT).content().subList(0, 1));
        }));
        assertThat(rows.get(0)).isEqualTo(rows.get(1));
        assertThat(sql).hasSize(2);
        assertThat(order(sql.get(0))).isEqualTo(order(sql.get(1)));
        return rows.get(0);
    }

    /** {@code sql}'s last {@code ORDER BY}, without its limit. */
    private static String order(String sql) {
        assertThat(sql).contains(" order by ");
        return sql.substring(sql.lastIndexOf(" order by ")).replaceAll(" (limit|offset|fetch) .*", "");
    }

    // ---- support

    /** Two reads of one model as one {@code unionAll}: every row appears twice, so its key repeats (R-SRC-05). */
    private static SourceQuery<OrderSource> twice() {
        return QOrderSource.source().build().unionAll(QOrderSource.source().build());
    }

    /** The outer model's query over {@code source}, ordered by the source's key. */
    private static ModelQuery.Builder<DispatchFeed, ?, DispatchRow> rowsBuilder(SourceQuery<DispatchFeed> source) {
        return QDispatchRow.query(source).select(QDispatchRow.ALL)
                .orderBy(QDispatchRow.BRANCH.asc(), QDispatchRow.ID.asc());
    }

    private static ModelQuery<DispatchFeed, ?, DispatchRow> rows(SourceQuery<DispatchFeed> source) {
        return rowsBuilder(source).build();
    }

    /** The feed rows as {@code branch|id|label} texts, comparable with a hand-written SQL's. */
    private static List<String> dispatch(List<DispatchRow> rows) {
        return rows.stream().map(row -> row.branch() + "|" + normalised(row.id()) + "|" + normalised(row.label()))
                .toList();
    }

    private static <E> void withExecutor(TckDatabase db, Class<E> root, Consumer<ModelQueryExecutor<E>> work) {
        withExecutor(JoinTestSupport.dataSource(db), root, work);
    }

    private static <E> void withExecutor(DataSource ds, Class<E> root, Consumer<ModelQueryExecutor<E>> work) {
        try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
            sf.inSession(em -> work.accept(ModelQueryExecutor.create(em, root, ModelQueryConfig.defaults())));
        }
    }

    /** {@code sql}'s rows, each as its values joined with {@code |} and {@link #normalised}. */
    private static List<String> rows(TckDatabase db, String sql) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = db.getConnection(); Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            int columns = result.getMetaData().getColumnCount();
            while (result.next()) {
                StringBuilder row = new StringBuilder();
                for (int column = 1; column <= columns; column++) {
                    row.append(column == 1 ? "" : "|").append(normalised(result.getObject(column)));
                }
                rows.add(row.toString());
            }
        }
        return rows;
    }

    /** A value as text: a number without a decimal point or trailing zeros, so vendors and types compare alike. */
    private static String normalised(Object value) {
        if (value instanceof Number number) {
            return new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
        }
        return String.valueOf(value);
    }
}
