package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.FLAT_AND_DIRECT_MAPPING;
import static com.rey.modelquery.jpa.DifferentialHooks.Reference.GROUPED_COUNT;
import static com.rey.modelquery.jpa.DifferentialHooks.Reference.INLINE_COUNT;
import static com.rey.modelquery.jpa.DifferentialHooks.Reference.KEY_GROUPS;
import static com.rey.modelquery.jpa.DifferentialHooks.Reference.PRIMARY_KEY_FIRST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.DifferentialRenderHooks;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.Phase;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.Slice;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.vendor.InlineCountFallback;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.fch.FetchTestSupport;
import com.rey.modelquery.tck.fch.QLine;
import com.rey.modelquery.tck.fch.QOrderLines;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;

/** H2 path-selection checks for RFC 0029's executor-local reference switches. */
class ReferenceSwitchesTest {

    record OrderRow(Long id, Long customerId) {}

    record StatusRow(String status) {}

    record KeyRange(long from, long to) {}

    private static final QueryParam<Long> MIN_KEY = QueryParam.of("minimumKey", Long.class);
    private static final QueryParam<Long> MAX_KEY = QueryParam.of("maximumKey", Long.class);

    private static final TableField<OrderEntity, OrderEntity> ORDERS = TableField.root(OrderEntity.class);
    private static final TableField<OrderEntity, CustomerEntity> CUSTOMER =
            TableField.join(ORDERS, "customer", JoinType.LEFT);
    private static final ColumnField<OrderRow, OrderEntity, Long> ID =
            ColumnField.of(OrderRow.class, ORDERS, "id", Long.class);
    private static final ColumnField<OrderRow, CustomerEntity, Long> CUSTOMER_ID =
            ColumnField.of(OrderRow.class, CUSTOMER, "id", Long.class);
    private static final ColumnField<StatusRow, OrderEntity, String> STATUS =
            ColumnField.of(StatusRow.class, ORDERS, "status", String.class);
    private static final ModelQuery.Builder<OrderEntity, Long, OrderRow> ORDER_ROWS = ModelQuery
            .builder(ORDERS, row -> new OrderRow(row.get(ID), null))
            .select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc());

    private static TckDatabase database() {
        return TckDatabases.get(TckTarget.h2());
    }

    private static KeyGroups.Builder<Long, KeyRange> keyRanges() {
        return KeyGroups.by(Long.class, key -> key <= 10 ? new KeyRange(1, 11) : new KeyRange(11, 21))
                .bind(MIN_KEY, KeyRange::from).bind(MAX_KEY, KeyRange::to);
    }

    private static ModelQuery<OrderEntity, Long, OrderRow> rangedOrders(KeyGroups<Long, KeyRange> groups) {
        return ORDER_ROWS.where(f -> f.compare(ID, Op.GTE, Expr.param(MIN_KEY))
                .compare(ID, Op.LT, Expr.param(MAX_KEY))).keyGroups(groups).build();
    }

    private static KeyGroups.Builder<Long, Long> childGroups() {
        return KeyGroups.by(Long.class, key -> key % 2).bind(MIN_KEY, group -> 0L);
    }

    private static void withExecutor(DataSource ds, ModelQueryConfig config,
            Consumer<ModelQueryExecutor<OrderEntity>> work) {
        try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
            sf.inSession(em -> work.accept(ModelQueryExecutor.create(em, OrderEntity.class, config)));
        }
    }

    private static void withExecutor(DataSource ds, Consumer<ModelQueryExecutor<OrderEntity>> work) {
        withExecutor(ds, ModelQueryConfig.defaults(), work);
    }

    @Test
    void ac_exe_18_inline_count_reference_reads_count_statements_without_changing_the_default() {
        var q = ORDER_ROWS.build();
        var spec = PageSpec.of(1, 7);
        var paths = new ArrayList<Boolean>();
        var pages = new ArrayList<Slice<OrderRow>>();
        List<String> sql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            var reference = DifferentialHooks.reference(executor, INLINE_COUNT);
            InlineCountFallback.observe(paths::add, () -> {
                pages.add(executor.page(q, spec, CountMode.INLINE_COUNT));
                pages.add(reference.page(q, spec, CountMode.INLINE_COUNT));
                pages.add(executor.page(q, spec, CountMode.INLINE_COUNT));
            });
        }));
        assertThat(paths).containsExactly(false, true, false);
        assertThat(pages.get(0).content()).hasSize(7).isEqualTo(pages.get(1).content())
                .isEqualTo(pages.get(2).content());
        assertThat(pages).extracting(Slice::total).containsOnly(pages.get(0).total());
        assertThat(pages).extracting(Slice::hasNext).containsOnly(pages.get(0).hasNext());
        assertThat(sql).hasSize(4);
        assertThat(sql.get(0)).contains("over(");
        assertThat(sql.get(1)).contains("count(").doesNotContain("over(");
        assertThat(sql.get(2)).doesNotContain("over(");
        assertThat(sql.get(3)).contains("over(");
    }

    @Test
    void ac_exe_03_grouped_count_reference_reads_the_group_rows() {
        var q = ModelQuery.builder(ORDERS, row -> new StatusRow(row.get(STATUS)))
                .select(SelectSet.of(STATUS)).groupBy(STATUS).build();
        var totals = new ArrayList<Long>();
        List<String> sql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            var reference = DifferentialHooks.reference(executor, GROUPED_COUNT);
            totals.add(executor.count(q));
            totals.add(reference.count(q));
            totals.add(executor.count(q));
        }));
        assertThat(totals.get(0)).isPositive();
        assertThat(totals).containsOnly(totals.get(0));
        assertThat(sql).hasSize(3);
        assertThat(sql.get(0)).contains("count(");
        assertThat(sql.get(1)).contains("group by").doesNotContain("count(");
        assertThat(sql.get(2)).isEqualTo(sql.get(0));
    }

    @Test
    void ac_col_53_flat_reference_keeps_its_path_through_lazy_stream_consumption() {
        var q = ORDER_ROWS.build();
        withExecutor(JoinTestSupport.dataSource(database()), executor -> {
            var reference = DifferentialHooks.reference(executor, FLAT_AND_DIRECT_MAPPING);
            assertThat(DifferentialHooks.flatMapping(executor, q)).isTrue();
            assertThat(DifferentialHooks.flatMapping(reference, q)).isFalse();
            var expected = executor.list(q, Limit.of(7));
            assertThat(reference.list(q, Limit.of(7))).hasSize(7).isEqualTo(expected);
            var streamed = reference.stream(q, Limit.of(7), stream -> {
                assertThat(DifferentialHooks.directMapping(reference)).isFalse();
                assertThat(DifferentialHooks.directMapping(executor)).isTrue();
                return stream.toList();
            });
            assertThat(streamed).isEqualTo(expected);
        });
    }

    @Test
    void ac_fch_50_direct_mapping_reference_keeps_nested_child_rounds() {
        var plan = FetchPlan.of(QOrderLines.ALL).child(QOrderLines.ITEMS, FetchPlan.of(QLine.ALL));
        var q = QOrderLines.query().where(f -> f.lte(QOrderLines.ID, 3L))
                .orderBy(QOrderLines.ID.asc()).fetch(plan).build();
        withExecutor(JoinTestSupport.dataSource(database()), executor -> {
            var reference = DifferentialHooks.reference(executor, FLAT_AND_DIRECT_MAPPING);
            assertThat(DifferentialHooks.directMapping(executor)).isTrue();
            assertThat(DifferentialHooks.directMapping(reference)).isFalse();
            var expected = executor.list(q, Limit.unlimited());
            assertThat(expected).hasSize(3).allSatisfy(order -> assertThat(order.items()).isNotEmpty());
            assertThat(reference.list(q, Limit.unlimited())).isEqualTo(expected);
            assertThat(executor.list(q, Limit.unlimited())).isEqualTo(expected);
        });
    }

    @Test
    void ac_exe_25_key_groups_reference_reads_ungrouped_with_both_catch_all_endings() {
        var all = new KeyRange(0, 10001);
        for (var groups : List.of(keyRanges().verifyMissing(all),
                keyRanges().groupWhen((keys, count) -> true, all).assumeInRange())) {
            var q = rangedOrders(groups);
            var sql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
                var reference = DifferentialHooks.reference(executor, KEY_GROUPS);
                var expected = executor.byKeys(q, List.of(1L, 12L));
                assertThat(expected).hasSize(2);
                assertThat(reference.byKeys(q, List.of(1L, 12L))).isEqualTo(expected);
                assertThat(executor.byKeys(q, List.of(1L, 12L))).isEqualTo(expected);
            }));
            assertThat(sql).hasSize(5);
            assertThat(sql.get(2)).contains(" in (?,?)");
            withExecutor(JoinTestSupport.dataSource(database()), executor -> {
                var reference = DifferentialHooks.reference(executor, KEY_GROUPS);
                assertThat(reference.one(q, 12L)).isEqualTo(executor.one(q, 12L));
                assertThat(reference.byKeys(q, List.of(12L))).containsOnlyKeys(12L);
            });
        }
    }

    @Test
    void ac_exe_25_key_groups_reference_refuses_assume_only_even_on_empty_and_repeated_requests() {
        var q = rangedOrders(keyRanges().assumeInRange());
        var sql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            assertThat(executor.byKeys(q, List.of(1L, 12L))).hasSize(2);
            var reference = DifferentialHooks.reference(executor, KEY_GROUPS);
            for (int repeat = 0; repeat < 2; repeat++) {
                for (var keys : List.of(List.of(1L, 12L), List.<Long>of())) {
                    assertThatThrownBy(() -> reference.byKeys(q, keys))
                            .isExactlyInstanceOf(IllegalStateException.class)
                            .hasMessageContaining(q.toString()).hasMessageContaining("catch-all");
                }
                assertThatThrownBy(() -> reference.one(q, 1L)).isExactlyInstanceOf(IllegalStateException.class)
                        .hasMessageContaining(q.toString()).hasMessageContaining("assumeInRange()");
            }
        }));
        assertThat(sql).hasSize(2);
    }

    @Test
    void ac_fch_23_key_groups_reference_reads_children_ungrouped_with_catch_all_bindings() {
        var groups = childGroups().groupWhen((keys, count) -> true, 0L).assumeInRange();
        var plan = FetchPlan.of(QOrderLines.ALL).child(QOrderLines.ITEMS, FetchPlan.of(QLine.ALL),
                child -> child.where(f -> f.compare(QLine.ID, Op.GTE, Expr.param(MIN_KEY))).keyGroups(groups));
        var q = QOrderLines.query().where(f -> f.lte(QOrderLines.ID, 3L))
                .orderBy(QOrderLines.ID.asc()).fetch(plan).build();
        var sql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            var reference = DifferentialHooks.reference(executor, KEY_GROUPS);
            var expected = executor.list(q, Limit.unlimited());
            assertThat(expected).hasSize(3).allSatisfy(order -> assertThat(order.items()).isNotEmpty());
            assertThat(reference.list(q, Limit.unlimited())).isEqualTo(expected);
            assertThat(executor.list(q, Limit.unlimited())).isEqualTo(expected);
        }));
        assertThat(sql).hasSize(8);
    }

    @Test
    void ac_fch_23_key_groups_reference_refuses_assume_only_children_after_default_cache_warmup() {
        var plan = FetchPlan.of(QOrderLines.ALL).child(QOrderLines.ITEMS, FetchPlan.of(QLine.ALL),
                child -> child.where(f -> f.compare(QLine.ID, Op.GTE, Expr.param(MIN_KEY)))
                        .keyGroups(childGroups().assumeInRange()));
        var q = QOrderLines.query().where(f -> f.lte(QOrderLines.ID, 3L)).fetch(plan).build();
        var sql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            assertThat(executor.list(q, Limit.unlimited())).hasSize(3);
            var reference = DifferentialHooks.reference(executor, KEY_GROUPS);
            for (int repeat = 0; repeat < 2; repeat++) {
                assertThatThrownBy(() -> reference.list(q, Limit.unlimited()))
                        .isExactlyInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("catch-all").hasMessageContaining(QOrderLines.ITEMS.name());
            }
        }));
        assertThat(sql).hasSize(3);
    }

    @Test
    void ac_pag_08_primary_key_first_reference_runs_one_step_with_the_same_definition() {
        var q = ORDER_ROWS.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        var pages = new ArrayList<Slice<OrderRow>>();
        List<String> sql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            var reference = DifferentialHooks.reference(executor, PRIMARY_KEY_FIRST);
            pages.add(executor.page(q, PageSpec.of(1, 7), CountMode.NO_COUNT));
            pages.add(reference.page(q, PageSpec.of(1, 7), CountMode.NO_COUNT));
            pages.add(executor.page(q, PageSpec.of(1, 7), CountMode.NO_COUNT));
        }));
        assertThat(pages.get(0).content()).hasSize(7).isEqualTo(pages.get(1).content())
                .isEqualTo(pages.get(2).content());
        assertThat(pages).extracting(Slice::hasNext).containsOnly(true);
        assertThat(sql).hasSize(5);
        assertThat(sql.get(1)).contains(" in (");
        assertThat(sql.get(2)).contains("offset").doesNotContain(" in (");
        assertThat(sql.get(4)).contains(" in (");
    }

    @Test
    void ac_pag_08_primary_key_first_reference_exports_every_row_in_one_step_pages() {
        var q = ORDER_ROWS.where(f -> f.lte(ID, 20L))
                .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        var expected = new ArrayList<OrderRow>();
        var actual = new ArrayList<OrderRow>();
        List<String> sql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            executor.export(q, ExportOptions.of(7), rows -> rows, expected::add);
            var reference = DifferentialHooks.reference(executor, PRIMARY_KEY_FIRST);
            reference.export(q, ExportOptions.of(7), rows -> rows, actual::add);
        }));
        assertThat(expected).extracting(OrderRow::id).containsExactlyElementsOf(
                java.util.stream.LongStream.rangeClosed(1, 20).boxed().toList());
        assertThat(actual).isEqualTo(expected);
        assertThat(sql).anySatisfy(statement -> assertThat(statement).contains(" in ("));
        assertThat(sql.subList(sql.size() - 3, sql.size())).allSatisfy(statement ->
                assertThat(statement).contains("offset").doesNotContain(" in ("));
    }

    @Test
    void ac_pag_14_primary_key_first_reference_preserves_mq2206_on_repeated_calls() {
        var q = ORDER_ROWS.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0))
                .customize((spec, joins, query, cb, phase) -> {
                    if (phase == Phase.MODEL) {
                        query.where(cb.equal(query.getRoots().iterator().next().get("status"), "PAID"));
                    }
                }).build();
        List<String> sql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            var reference = DifferentialHooks.reference(executor, PRIMARY_KEY_FIRST);
            for (int run = 0; run < 2; run++) {
                assertThatThrownBy(() -> reference.page(q, PageSpec.of(1, 7), CountMode.COUNT))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2206));
                assertThatThrownBy(() -> reference.export(q, ExportOptions.of(7), rows -> rows, row -> {}))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2206));
            }
        }));
        assertThat(sql).isEmpty();
    }

    @Test
    void ac_pag_09_primary_key_first_reference_preserves_mq1307_before_page_and_export() {
        var db = database();
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(FetchTestSupport.limited(db, 100, 1)));
        var q = ORDER_ROWS.where(f -> f.eq(ID, 1L))
                .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, config, executor -> {
            var reference = DifferentialHooks.reference(executor, PRIMARY_KEY_FIRST);
            assertThatThrownBy(() -> reference.page(q, PageSpec.of(1, 1), CountMode.COUNT))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1307));
            assertThatThrownBy(() -> reference.export(q, ExportOptions.of(1), rows -> rows, row -> {}))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1307));
        }));
        assertThat(sql).isEmpty();
    }

    @Test
    void ac_fch_04_child_key_reference_joins_parent_and_preserves_render_option_copies() {
        var q = ModelQuery.builder(ORDERS, row -> new OrderRow(row.get(ID), row.get(CUSTOMER_ID)))
                .select(SelectSet.of(ID, CUSTOMER_ID)).where(f -> f.eq(CUSTOMER_ID, 1L)).orderBy(ID.asc()).build();
        var counts = new ArrayList<Integer>();
        List<String> sql = SqlSnapshots.capture(database(), ds -> {
            try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
                sf.inSession(em -> {
                    var defaults = RenderOptions.portable();
                    var reference = DifferentialRenderHooks.joinParent(defaults)
                            .withMetamodel(em.getMetamodel()).withInlinesValues(false);
                    for (var options : List.of(defaults, reference, defaults)) {
                        var built = DifferentialRenderHooks.childQuery(q, em.getCriteriaBuilder(), options,
                                CUSTOMER_ID, ColumnField.of(OrderRow.class, TableField.root(CustomerEntity.class),
                                        "id", Long.class));
                        counts.add(em.createQuery(built.query()).getResultList().size());
                    }
                });
            }
        });
        assertThat(counts.get(0)).isPositive();
        assertThat(counts).containsOnly(counts.get(0));
        assertThat(sql).hasSize(3);
        assertThat(sql.get(0)).doesNotContain(" join ");
        assertThat(sql.get(1)).contains(" join customers ");
        assertThat(sql.get(2)).isEqualTo(sql.get(0));
    }
}
