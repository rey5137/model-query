package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.FLAT_AND_DIRECT_MAPPING;
import static com.rey.modelquery.jpa.DifferentialHooks.Reference.GROUPED_COUNT;
import static com.rey.modelquery.jpa.DifferentialHooks.Reference.INLINE_COUNT;
import static com.rey.modelquery.jpa.DifferentialHooks.Reference.KEY_GROUPS;
import static com.rey.modelquery.jpa.DifferentialHooks.Reference.PRIMARY_KEY_FIRST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.rey.modelquery.core.ChildField;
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
import com.rey.modelquery.jpa.DifferentialHooks.Mapping;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.vendor.ChildStatements;
import com.rey.modelquery.jpa.vendor.InlineCountFallback;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.NullableSortEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.fch.FetchTestSupport;
import com.rey.modelquery.tck.fch.Line;
import com.rey.modelquery.tck.fch.OrderLines;
import com.rey.modelquery.tck.fch.QLine;
import com.rey.modelquery.tck.fch.QOrderLines;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.LongStream;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Default and reference paths over the shared H2 fixture (AC-QA-09). */
class ReferenceSwitchesTest {

    record OrderRow(Long id, Long customerId) {}

    record StatusRow(String status) {}

    record SortRow(Long id, Integer sortInt) {}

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

    private static void withSortExecutor(DataSource ds, Consumer<ModelQueryExecutor<NullableSortEntity>> work) {
        JoinTestSupport.withExecutor(JoinTestSupport.sessionFactory(ds), true, NullableSortEntity.class,
                ModelQueryConfig.defaults(), work);
    }

    @Test
    void ac_qa_09_inline_count_reference_reads_count_statements_without_changing_the_default() {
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
    void ac_qa_09_inline_count_reference_logs_natural_fallbacks_once() {
        var q = ORDER_ROWS.customize((spec, joins, query, cb, phase) -> query.distinct(true)).build();
        var page = PageSpec.of(0, 7);
        List<String> sql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            var reference = DifferentialHooks.reference(executor, INLINE_COUNT);
            var defaultReasons = inlineFallbackLogs(() -> {
                for (int repeat = 0; repeat < 2; repeat++) {
                    assertThat(executor.page(q, page, CountMode.INLINE_COUNT).content()).hasSize(7);
                }
            });
            var referenceReasons = inlineFallbackLogs(() -> {
                for (int repeat = 0; repeat < 2; repeat++) {
                    assertThat(reference.page(q, page, CountMode.INLINE_COUNT).content()).hasSize(7);
                }
            });
            assertThat(defaultReasons).singleElement().asString().contains("the statement is DISTINCT");
            assertThat(referenceReasons).isEqualTo(defaultReasons);
        }));
        assertThat(sql).hasSize(8).noneSatisfy(statement -> assertThat(statement).contains("over("));
        assertThat(sql.subList(4, 8)).isEqualTo(sql.subList(0, 4));

        var windowEligible = ORDER_ROWS.where(f -> f.lte(ID, 20L)).build();
        var pastEnd = PageSpec.of(3, 7);
        List<String> pastEndSql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            var reference = DifferentialHooks.reference(executor, INLINE_COUNT);
            Consumer<ModelQueryExecutor<OrderEntity>> readPastEndTwice = target -> {
                for (int repeat = 0; repeat < 2; repeat++) {
                    var result = target.page(windowEligible, pastEnd, CountMode.INLINE_COUNT);
                    assertThat(result.content()).isEmpty();
                    assertThat(result.total()).hasValue(20);
                    assertThat(result.hasNext()).isFalse();
                }
            };
            var defaultReasons = inlineFallbackLogs(() -> readPastEndTwice.accept(executor));
            var referenceReasons = inlineFallbackLogs(() -> readPastEndTwice.accept(reference));
            assertThat(defaultReasons).singleElement().asString().contains("the page is past the end")
                    .contains("offset 21");
            assertThat(referenceReasons).isEqualTo(defaultReasons);
        }));
        assertThat(pastEndSql).hasSize(6);
        assertThat(pastEndSql.get(0)).contains("over(");
        assertThat(pastEndSql.get(2)).isEqualTo(pastEndSql.get(0));
        assertThat(pastEndSql.get(1)).contains("count(").doesNotContain("over(");
        assertThat(pastEndSql.subList(3, 6)).containsOnly(pastEndSql.get(1));
    }

    private static List<String> inlineFallbackLogs(Runnable work) {
        var messages = new ArrayList<String>();
        Logger logger = Logger.getLogger("com.rey.modelquery.jpa.DefaultModelQueryExecutor");
        Level previous = logger.getLevel();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel() == Level.FINE && record.getMessage().contains("(R-EXE-15)")) {
                    messages.add(record.getMessage());
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        logger.setLevel(Level.FINE);
        logger.addHandler(handler);
        try {
            work.run();
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previous);
        }
        return messages;
    }

    @Test
    void ac_qa_09_grouped_count_reference_reads_the_group_rows() {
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
    void ac_qa_09_flat_reference_keeps_its_path_through_lazy_stream_consumption() {
        var paths = new ArrayList<Mapping>();
        var q = ModelQuery.builder(ORDERS, row -> {
            paths.add(DifferentialHooks.mappingInProgress());
            return new OrderRow(row.get(ID), null);
        }).select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc()).build();
        withExecutor(JoinTestSupport.dataSource(database()), executor -> {
            var reference = DifferentialHooks.reference(executor, FLAT_AND_DIRECT_MAPPING);
            var expected = executor.list(q, Limit.of(7));
            assertThat(paths).hasSize(7).containsOnly(Mapping.FLAT_LIST);
            paths.clear();
            assertThat(reference.list(q, Limit.of(7))).hasSize(7).isEqualTo(expected);
            assertThat(paths).hasSize(7).containsOnly(Mapping.GENERAL_LIST);
            paths.clear();
            var defaultStream = executor.stream(q, Limit.of(7), stream -> {
                assertThat(paths).isEmpty();
                return stream.toList();
            });
            assertThat(paths).hasSize(7).containsOnly(Mapping.DIRECT_STREAM);
            paths.clear();
            var referenceStream = reference.stream(q, Limit.of(7), stream -> {
                assertThat(paths).isEmpty();
                return stream.toList();
            });
            assertThat(paths).hasSize(7).containsOnly(Mapping.GENERAL_STREAM);
            assertThat(defaultStream).isEqualTo(expected);
            assertThat(referenceStream).isEqualTo(expected);
        });
    }

    @Test
    void ac_qa_09_direct_mapping_reference_keeps_nested_child_rounds() {
        var parentPaths = new ArrayList<Mapping>();
        var childPaths = new ArrayList<Mapping>();
        var plan = FetchPlan.of(QOrderLines.ALL).child(observedItems(childPaths), FetchPlan.of(QLine.ALL));
        var q = ModelQuery.builder(QOrderLines.ROOT, row -> {
            parentPaths.add(DifferentialHooks.mappingInProgress());
            return QOrderLines.MAPPER.map(row);
        }).primaryKey(QOrderLines.KEY).where(f -> f.lte(QOrderLines.ID, 3L))
                .orderBy(QOrderLines.ID.asc()).fetch(plan).build();
        withExecutor(JoinTestSupport.dataSource(database()), executor -> {
            var reference = DifferentialHooks.reference(executor, FLAT_AND_DIRECT_MAPPING);
            var expected = executor.list(q, Limit.unlimited());
            assertThat(expected).hasSize(3).allSatisfy(order -> assertThat(order.items()).isNotEmpty());
            int itemCount = expected.stream().mapToInt(order -> order.items().size()).sum();
            assertThat(parentPaths).hasSize(3).containsOnly(Mapping.DIRECT_FETCH);
            assertThat(childPaths).hasSize(itemCount).containsOnly(Mapping.DIRECT_CHILD);
            parentPaths.clear();
            childPaths.clear();
            assertThat(reference.list(q, Limit.unlimited())).isEqualTo(expected);
            assertThat(parentPaths).hasSize(3).containsOnly(Mapping.GENERAL_LIST);
            assertThat(childPaths).hasSize(itemCount).containsOnly(Mapping.RETAINED_CHILD);
        });
    }

    private static ChildField<OrderLines, Line> observedItems(List<Mapping> paths) {
        var items = QOrderLines.ITEMS;
        return new ChildField<>() {
            @Override
            public String name() {
                return items.name();
            }

            @Override
            public ColumnField<OrderLines, ?, ?> key() {
                return items.key();
            }

            @Override
            public Optional<ColumnField<Line, ?, ?>> foreignKey() {
                return items.foreignKey();
            }

            @Override
            public Optional<TableField<?, ?>> through() {
                return items.through();
            }

            @Override
            public boolean isToMany() {
                return items.isToMany();
            }

            @Override
            public ModelQuery.Builder<?, ?, Line> query() {
                return ModelQuery.builder(QLine.ROOT, row -> {
                    paths.add(DifferentialHooks.mappingInProgress());
                    return QLine.MAPPER.map(row);
                }).primaryKey(QLine.KEY);
            }

            @Override
            public OrderLines with(OrderLines parent, List<Line> children) {
                return items.with(parent, children);
            }
        };
    }

    @Test
    void ac_qa_09_key_groups_reference_reads_ungrouped_with_both_catch_all_endings() {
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
    void ac_qa_09_key_groups_reference_finds_rows_outside_their_group_under_verify_missing() {
        var groups = KeyGroups.by(Long.class, key -> key <= 10 ? new KeyRange(1, 11) : new KeyRange(13, 21))
                .bind(MIN_KEY, KeyRange::from).bind(MAX_KEY, KeyRange::to).verifyMissing(new KeyRange(1, 21));
        var q = rangedOrders(groups);
        var keys = List.of(1L, 12L);
        var sql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            var reference = DifferentialHooks.reference(executor, KEY_GROUPS);
            var grouped = executor.byKeys(q, keys);
            assertThat(grouped).containsOnlyKeys(1L, 12L);
            assertThat(reference.byKeys(q, keys)).isEqualTo(grouped);
            assertThat(reference.byKeys(ORDER_ROWS.build(), keys)).isEqualTo(grouped);
            assertThat(executor.one(q, 12L)).contains(grouped.get(12L));
            assertThat(reference.one(q, 12L)).contains(grouped.get(12L));
        }));
        assertThat(sql).hasSize(8);
        assertThat(sql.get(3)).contains(" in (?,?)");
        assertThat(sql.get(4)).contains(" in (?,?)");
    }

    @Test
    void ac_qa_09_key_groups_reference_refuses_assume_only_even_on_empty_and_repeated_requests() {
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
    void ac_qa_09_key_groups_reference_reads_children_ungrouped_with_catch_all_bindings() {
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
    void ac_qa_09_key_groups_reference_refuses_assume_only_children_after_default_cache_warmup() {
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
    void ac_qa_09_child_statement_reference_requires_catch_all_before_sql() {
        var plan = FetchPlan.of(QOrderLines.ALL).child(QOrderLines.ITEMS, FetchPlan.of(QLine.ALL),
                child -> child.where(f -> f.compare(QLine.ID, Op.GTE, Expr.param(MIN_KEY)))
                        .keyGroups(childGroups().assumeInRange()));
        var load = plan.childLoads().get(0);
        var keys = List.of(1L, 2L);
        List<String> defaults = SqlSnapshots.capture(database(), ds -> withExecutor(ds,
                executor -> ChildStatements.run(executor, load, keys)));
        assertThat(defaults).singleElement().asString().contains(" in (?,?)");
        List<String> reference = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            var ungrouped = DifferentialHooks.reference(executor, KEY_GROUPS);
            assertThatThrownBy(() -> ChildStatements.run(ungrouped, load, keys))
                    .isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("catch-all").hasMessageContaining(QOrderLines.ITEMS.name());
        }));
        assertThat(reference).isEmpty();
    }

    @Test
    void ac_qa_09_primary_key_first_reference_runs_one_step_with_the_same_definition() {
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

    @ParameterizedTest
    @CsvSource({"NO_COUNT, false", "COUNT, false", "INLINE_COUNT, false", "INLINE_COUNT, true"})
    void ac_qa_06_ac_qa_09_primary_key_first_paths_reject_a_null_content_key(CountMode mode, boolean fallback) {
        var mapped = new ArrayList<SortRow>();
        var q = nullableSortKey(0, mapped);
        var page = PageSpec.ofOffset(3, 2); // Rows 4 and 5, with a null sortInt on row 5.
        var fallbacks = new ArrayList<Boolean>();
        List<String> sql = SqlSnapshots.capture(database(), ds -> withSortExecutor(ds, executor -> {
            var optimised = fallback ? DifferentialHooks.reference(executor, INLINE_COUNT) : executor;
            var reference = fallback ? DifferentialHooks.reference(executor, INLINE_COUNT, PRIMARY_KEY_FIRST)
                    : DifferentialHooks.reference(executor, PRIMARY_KEY_FIRST);
            InlineCountFallback.observe(fallbacks::add, () -> {
                String message = nullKeyMessage(() -> optimised.page(q, page, mode));
                assertThat(nullKeyMessage(() -> reference.page(q, page, mode))).isEqualTo(message);
            });
        }));
        assertThat(mapped).isEmpty();
        if (mode == CountMode.INLINE_COUNT) {
            assertThat(fallbacks).containsExactly(fallback, fallback);
            if (!fallback) {
                assertThat(sql).hasSize(2).allSatisfy(statement -> assertThat(statement).contains("over("));
            }
        }
    }

    @Test
    void ac_qa_06_ac_qa_09_primary_key_first_paths_reject_a_null_no_count_probe_key() {
        var mapped = new ArrayList<SortRow>();
        var q = nullableSortKey(0, mapped);
        var page = PageSpec.ofOffset(2, 2); // Rows 3 and 4 are content. The null sortInt is on probe row 5.
        var fallbacks = new ArrayList<Boolean>();
        withSortExecutor(JoinTestSupport.dataSource(database()), executor -> {
            var reference = DifferentialHooks.reference(executor, PRIMARY_KEY_FIRST);
            String message = nullKeyMessage(() -> executor.page(q, page, CountMode.NO_COUNT));
            assertThat(nullKeyMessage(() -> reference.page(q, page, CountMode.NO_COUNT))).isEqualTo(message);
            assertThat(mapped).isEmpty();

            InlineCountFallback.observe(fallbacks::add, () -> {
                var inline = executor.page(q, page, CountMode.INLINE_COUNT);
                var inlineReference = reference.page(q, page, CountMode.INLINE_COUNT);
                assertThat(inline.content()).containsExactly(new SortRow(3L, 3), new SortRow(4L, 4));
                assertThat(inline.hasNext()).isTrue();
                assertThat(inlineReference).isEqualTo(inline);
            });
        });
        assertThat(fallbacks).containsExactly(false, false);
    }

    @Test
    void ac_qa_09_plain_offset_page_at_the_threshold_keeps_a_null_content_key() {
        var q = nullableSortKey(3, new ArrayList<>());
        var page = PageSpec.ofOffset(3, 2);
        withSortExecutor(JoinTestSupport.dataSource(database()), executor -> {
            var reference = DifferentialHooks.reference(executor, PRIMARY_KEY_FIRST);
            var plain = executor.page(q, page, CountMode.NO_COUNT);
            assertThat(plain.content()).containsExactly(new SortRow(4L, 4), new SortRow(5L, null));
            assertThat(plain.hasNext()).isTrue();
            assertThat(reference.page(q, page, CountMode.NO_COUNT)).isEqualTo(plain);
        });
    }

    private static ModelQuery<NullableSortEntity, Integer, SortRow> nullableSortKey(int threshold,
            List<SortRow> mapped) {
        var sortRows = TableField.root(NullableSortEntity.class);
        var id = ColumnField.of(SortRow.class, sortRows, "id", Long.class);
        var sortInt = ColumnField.of(SortRow.class, sortRows, "sortInt", Integer.class);
        return ModelQuery.builder(sortRows, row -> {
            var model = new SortRow(row.get(id), row.get(sortInt));
            mapped.add(model);
            return model;
        }).select(SelectSet.of(id)).primaryKey(PrimaryKey.of(sortInt)).where(f -> f.lte(id, 6L)).orderBy(id.asc())
                .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(threshold)).build();
    }

    private static String nullKeyMessage(Runnable page) {
        Throwable failure = catchThrowable(page::run);
        assertThat(failure).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ2201))
                .hasMessageStartingWith(MqCode.MQ2201.code() + ": SortRow:")
                .hasMessageContaining("primary-key column sortInt is null");
        return failure.getMessage();
    }

    @Test
    void ac_qa_09_primary_key_first_reference_exports_every_row_in_one_step_pages() {
        var q = ORDER_ROWS.where(f -> f.lte(ID, 20L))
                .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        var expected = new ArrayList<OrderRow>();
        var actual = new ArrayList<OrderRow>();
        List<String> defaultSql = SqlSnapshots.capture(database(), ds -> withExecutor(ds,
                executor -> executor.export(q, ExportOptions.of(7), rows -> rows, expected::add)));
        List<String> referenceSql = SqlSnapshots.capture(database(), ds -> withExecutor(ds, executor -> {
            var reference = DifferentialHooks.reference(executor, PRIMARY_KEY_FIRST);
            reference.export(q, ExportOptions.of(7), rows -> rows, actual::add);
        }));
        assertThat(expected).extracting(OrderRow::id).containsExactlyElementsOf(
                LongStream.rangeClosed(1, 20).boxed().toList());
        assertThat(actual).isEqualTo(expected);
        assertThat(defaultSql).satisfiesExactly(
                statement -> assertThat(statement).contains("offset").doesNotContain(" in ("),
                statement -> assertThat(statement).contains("offset").doesNotContain(" in ("),
                statement -> assertThat(statement).contains(" in (").doesNotContain("offset"),
                statement -> assertThat(statement).contains("offset").doesNotContain(" in ("),
                statement -> assertThat(statement).contains(" in (").doesNotContain("offset"));
        assertThat(referenceSql).hasSize(3).allSatisfy(statement ->
                assertThat(statement).contains("offset").doesNotContain(" in ("));
    }

    @Test
    void ac_qa_09_primary_key_first_reference_preserves_mq2206_on_repeated_calls() {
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
    void ac_qa_09_primary_key_first_reference_preserves_mq1307_before_page_and_export() {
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
    void ac_qa_09_child_key_reference_joins_parent_and_preserves_render_option_copies() {
        var q = ModelQuery.builder(ORDERS, row -> new OrderRow(row.get(ID), row.get(CUSTOMER_ID)))
                .select(SelectSet.of(ID, CUSTOMER_ID)).where(f -> f.eq(CUSTOMER_ID, 1L)).orderBy(ID.asc()).build();
        var results = new ArrayList<List<OrderRow>>();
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
                        results.add(em.createQuery(built.query()).getResultList().stream().map(built::map).toList());
                    }
                });
            }
        });
        assertThat(results.get(0)).isNotEmpty();
        assertThat(results).containsOnly(results.get(0));
        assertThat(sql).hasSize(3);
        assertThat(sql.get(0)).doesNotContain(" join ");
        assertThat(sql.get(1)).contains(" join customers ");
        assertThat(sql.get(2)).isEqualTo(sql.get(0));
    }
}
