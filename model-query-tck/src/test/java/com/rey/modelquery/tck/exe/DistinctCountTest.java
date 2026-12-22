package com.rey.modelquery.tck.exe;

import static jakarta.persistence.criteria.JoinType.INNER;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.AggregateField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Correlated;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.QueryCustomizer;
import com.rey.modelquery.core.Row;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.WindowField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.NullableSortEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Selection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import org.hibernate.SessionFactory;
import org.hibernate.query.criteria.JpaRoot;
import org.hibernate.query.sqm.tree.SqmJoinType;

/**
 * Totals of a query a customizer made {@code DISTINCT} (R-EXE-05, AC-EXE-32): a row is what {@code list} returns, so
 * the total counts the distinct rows, and the roots as before only where the selected key makes every row distinct.
 */
class DistinctCountTest {

    /** The values of one row, in selection order. */
    record Values(List<Object> values) {}

    private static final TableField<OrderEntity, OrderEntity> ORDERS = TableField.root(OrderEntity.class);
    private static final TableField<OrderEntity, CustomerEntity> CUSTOMER = TableField.join(ORDERS, "customer", INNER);
    private static final TableField<OrderEntity, OrderItemEntity> ITEMS = TableField.join(ORDERS, "items", INNER);
    private static final ColumnField<Values, OrderEntity, Long> ID =
            ColumnField.of(Values.class, ORDERS, "id", Long.class);
    private static final ColumnField<Values, OrderEntity, String> STATUS =
            ColumnField.of(Values.class, ORDERS, "status", String.class).named("status");
    private static final ColumnField<Values, OrderEntity, Long> REFERRER =
            ColumnField.of(Values.class, ORDERS, "referrerId", Long.class);
    private static final ColumnField<Values, CustomerEntity, String> COUNTRY =
            ColumnField.of(Values.class, CUSTOMER, "country", String.class);
    private static final ColumnField<Values, OrderItemEntity, String> PRODUCT =
            ColumnField.of(Values.class, ITEMS, "productCode", String.class);
    private static final ColumnField<Values, OrderItemEntity, Long> ITEM_ID =
            ColumnField.of(Values.class, ITEMS, "id", Long.class);

    private static final TableField<NullableSortEntity, NullableSortEntity> SORTS =
            TableField.root(NullableSortEntity.class);
    private static final ColumnField<Values, NullableSortEntity, Integer> SORT_INT =
            ColumnField.of(Values.class, SORTS, "sortInt", Integer.class);
    private static final ColumnField<Values, NullableSortEntity, Long> SORT_ID =
            ColumnField.of(Values.class, SORTS, "id", Long.class);

    private static final String EXECUTOR_LOG = "com.rey.modelquery.jpa.DefaultModelQueryExecutor";
    private static final String IN_DATABASE = "select count(*) from (select distinct ";
    private static final QueryCustomizer DISTINCT = (spec, joins, query, cb, phase) -> query.distinct(true);

    /** Joins each order's items, which repeats it, and makes the rows distinct. */
    private static final QueryCustomizer DISTINCT_OVER_ITEMS = (spec, joins, query, cb, phase) -> {
        query.getRoots().iterator().next().join("items", JoinType.LEFT);
        query.distinct(true);
    };

    @SafeVarargs
    private static <E> ModelQuery.Builder<E, Object, Values> rows(TableField<E, E> root,
            SelectField<Values, ?>... columns) {
        return ModelQuery.<E, Values>builder(root, row -> values(row, columns)).select(SelectSet.of(columns));
    }

    private static Values values(Row row, SelectField<Values, ?>[] columns) {
        return new Values(Arrays.stream(columns).<Object>map(row::get).toList());
    }

    // ---- the distinct rows, counted in the database

    @TckTest
    void ac_exe_32_a_keyless_distinct_query_totals_its_distinct_rows_in_the_database(TckDatabase db) {
        assertCountsRowsInDatabase(db, rows(ORDERS, STATUS).orderBy(STATUS.asc()).customize(DISTINCT).build(), 4);
        // An order term is selected beside the model's columns, so it tells rows apart in the list and in the total.
        assertCountsRowsInDatabase(db, rows(ORDERS, STATUS).orderBy(COUNTRY.asc(), STATUS.asc())
                .customize(DISTINCT).build(), null);
        assertCountsRowsInDatabase(db, rows(ORDERS, STATUS, COUNTRY).where(f -> f.lt(ID, 900L))
                .orderBy(STATUS.asc(), COUNTRY.asc()).customize(DISTINCT).build(), null);
    }

    @TckTest
    void ac_exe_32_a_row_of_nulls_counts(TckDatabase db) {
        // 40 values and NULL: count(*) over the rows, never count(column).
        assertCountsRowsInDatabase(db, NullableSortEntity.class,
                rows(SORTS, SORT_INT).orderBy(SORT_INT.asc()).customize(DISTINCT).build(), 41);
        assertCountsRowsInDatabase(db, NullableSortEntity.class, rows(SORTS, SORT_INT).where(f -> f.isNull(SORT_INT))
                .orderBy(SORT_INT.asc()).customize(DISTINCT).build(), 1);
    }

    @TckTest
    void ac_exe_32_a_column_read_through_a_to_many_join_counts_distinct_rows_with_the_key_selected(TckDatabase db) {
        // Each order's four items hold one product, so DISTINCT collapses four joined rows into one.
        assertCountsRowsInDatabase(db, rows(ORDERS, ID, PRODUCT).primaryKey(PrimaryKey.of(ID))
                .where(f -> f.lte(ID, 30L)).orderBy(ID.asc()).customize(DISTINCT).build(), 30);
        // The same column added by the customizer, which the model's own selection doesn't show.
        assertCountsRowsInDatabase(db, rows(ORDERS, ID).primaryKey(PrimaryKey.of(ID))
                .where(f -> f.lte(ID, 30L)).orderBy(ID.asc()).customize((spec, joins, query, cb, phase) -> {
                    var selected = new ArrayList<Selection<?>>(query.getSelection().getCompoundSelectionItems());
                    selected.add(query.getRoots().iterator().next().join("items").get("quantity").alias("quantity"));
                    query.multiselect(selected).distinct(true);
                }).build(), 120);
    }

    @TckTest
    void ac_exe_32_a_customizers_to_many_join_without_the_key_counts_distinct_rows(TckDatabase db) {
        assertCountsRowsInDatabase(db,
                rows(ORDERS, STATUS).orderBy(STATUS.asc()).customize(DISTINCT_OVER_ITEMS).build(), 4);
    }

    @TckTest
    void ac_exe_32_expressions_binds_and_sub_queries_in_the_selection_are_counted(TckDatabase db) {
        assertCountsRowsInDatabase(db, rows(ORDERS, Expr.coalesce(STATUS, "?"), Expr.coalesce(REFERRER, 0L))
                .where(f -> f.lte(ID, 60L)).orderBy(STATUS.asc(), REFERRER.asc()).customize(DISTINCT).build(), null);
        var inner = TableField.root(OrderEntity.class);
        var innerId = ColumnField.of(OrderEntity.class, inner, "id", Long.class);
        var innerStatus = ColumnField.of(OrderEntity.class, inner, "status", String.class);
        var same = Correlated.count(Values.class, SubSelect.of(innerId).where(f -> f.lte(innerId, 9L)),
                (x, outer) -> x.compare(innerStatus, Op.EQ, outer.column(STATUS)));
        assertCountsRowsInDatabase(db, rows(ORDERS, STATUS, same).where(f -> f.lte(ID, 60L)).orderBy(STATUS.asc())
                .customize(DISTINCT).build(), 4);
    }

    @TckTest
    void ac_exe_32_selections_the_customizer_repeats_or_leaves_unnamed_are_counted(TckDatabase db) {
        assertCountsRowsInDatabase(db, rows(ORDERS, STATUS).where(f -> f.lte(ID, 60L)).orderBy(STATUS.asc())
                .customize((spec, joins, query, cb, phase) -> {
                    var root = query.getRoots().iterator().next();
                    var selected = new ArrayList<Selection<?>>(query.getSelection().getCompoundSelectionItems());
                    selected.add(cb.mod(root.get("id"), 3));
                    selected.add(root.get("referrerId"));
                    selected.add(root.get("referrerId"));
                    query.multiselect(selected).distinct(true);
                }).build(), null);
        // Two aliases a case-insensitive database holds equal (Hibernate refuses one alias twice), the second telling
        // the rows apart.
        assertCountsRowsInDatabase(db, rows(ORDERS, STATUS).where(f -> f.lte(ID, 60L)).orderBy(STATUS.asc())
                .customize((spec, joins, query, cb, phase) -> {
                    var root = query.getRoots().iterator().next();
                    var selected = new ArrayList<Selection<?>>(query.getSelection().getCompoundSelectionItems());
                    selected.add(cb.mod(root.get("id"), 1).alias("same"));
                    selected.add(cb.mod(root.get("id"), 12).alias("SAME"));
                    query.multiselect(selected).distinct(true);
                }).build(), 12);
        // A repeat another item follows.
        assertCountsRowsInDatabase(db, rows(ORDERS, STATUS).where(f -> f.lte(ID, 60L)).orderBy(STATUS.asc())
                .customize((spec, joins, query, cb, phase) -> {
                    var root = query.getRoots().iterator().next();
                    var selected = new ArrayList<Selection<?>>(query.getSelection().getCompoundSelectionItems());
                    selected.add(root.get("referrerId"));
                    selected.add(root.get("referrerId"));
                    selected.add(cb.mod(root.get("id"), 3));
                    query.multiselect(selected).distinct(true);
                }).build(), null);
        // An embedded value is its columns.
        assertCountsRowsInDatabase(db, selectingToo("summary"), null);
    }

    @TckTest
    void ac_exe_32_a_whole_entity_in_the_selection_reads_the_rows(TckDatabase db) {
        // The content statement joins the entity, dropping the orders without one; the provider's count copy doesn't.
        List<String> sql = totals(db, OrderEntity.class, selectingToo("referrer"), 20);
        assertThat(sql.get(0)).startsWith("select distinct ").contains(" join ").doesNotContain("order by");
    }

    /** The first 60 orders' statuses, made distinct with {@code attribute} added to the selection. */
    private static ModelQuery<OrderEntity, ?, Values> selectingToo(String attribute) {
        return rows(ORDERS, STATUS).where(f -> f.lte(ID, 60L)).orderBy(STATUS.asc())
                .customize((spec, joins, query, cb, phase) -> {
                    var selected = new ArrayList<Selection<?>>(query.getSelection().getCompoundSelectionItems());
                    selected.add(query.getRoots().iterator().next().get(attribute));
                    query.multiselect(selected).distinct(true);
                }).build();
    }

    // ---- a declared key

    @TckTest
    void ac_exe_32_a_key_that_can_be_null_counts_distinct_rows(TckDatabase db) {
        assertCountsRowsInDatabase(db, NullableSortEntity.class, rows(SORTS, SORT_INT)
                .primaryKey(PrimaryKey.of(SORT_INT)).where(f -> f.isNull(SORT_INT)).orderBy(SORT_INT.asc())
                .customize(DISTINCT).build(), 1);
        // One such column of a composite key is enough.
        assertCountsRowsInDatabase(db, NullableSortEntity.class, rows(SORTS, SORT_ID, SORT_INT)
                .primaryKey(PrimaryKey.composite(SORT_ID, SORT_INT)).where(f -> f.isNull(SORT_INT))
                .orderBy(SORT_ID.asc()).customize(DISTINCT).build(), 600);
    }

    @TckTest
    void ac_exe_32_a_window_over_a_to_many_join_counts_distinct_rows_with_the_key_selected(TckDatabase db) {
        var line = WindowField.of(Values.class, WindowFunction.ROW_NUMBER, Long.class, null, List.of(ID),
                List.of(ITEM_ID.asc()), WindowFrame.NONE);
        List<String> sql = totals(db, OrderEntity.class, rows(ORDERS, ID, line).primaryKey(PrimaryKey.of(ID))
                .where(f -> f.lte(ID, 5L)).orderBy(ID.asc()).customize(DISTINCT).build(), 20);
        assertThat(sql.get(0)).startsWith(IN_DATABASE).contains(" over(partition by ");
    }

    @TckTest
    void ac_exe_32_a_second_root_counts_distinct_rows_with_the_key_selected(TckDatabase db) {
        var keyed = rows(ORDERS, ID).primaryKey(PrimaryKey.of(ID)).where(f -> f.lte(ID, 5L)).orderBy(ID.asc());
        assertCountsRowsInDatabase(db, keyed.customize((spec, joins, query, cb, phase) -> {
            query.from(CustomerEntity.class);
            query.distinct(true);
        }).build(), 5);
        assertCountsRowsInDatabase(db, keyed.customize((spec, joins, query, cb, phase) -> {
            var selected = new ArrayList<Selection<?>>(query.getSelection().getCompoundSelectionItems());
            selected.add(query.from(CustomerEntity.class).get("country").alias("other"));
            query.multiselect(selected).distinct(true);
        }).build(), 40);
    }

    @TckTest
    void ac_exe_32_a_right_join_that_nulls_the_key_counts_the_null_row(TckDatabase db) {
        // Customers whose orders the ON leaves out give rows of a NULL order, which DISTINCT makes one.
        assertCountsRowsInDatabase(db, rows(ORDERS, ID).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc())
                .customize((spec, joins, query, cb, phase) -> {
                    var root = query.getRoots().iterator().next();
                    root.join("customer", JoinType.RIGHT).on(cb.le(root.get("id"), 5L));
                    query.distinct(true);
                }).build(), 6);
        // An entity join, which the root's own joins need not list.
        assertCountsRowsInDatabase(db, rows(ORDERS, ID).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc())
                .customize((spec, joins, query, cb, phase) -> {
                    var root = (JpaRoot<?>) query.getRoots().iterator().next();
                    var customer = root.join(CustomerEntity.class, SqmJoinType.RIGHT);
                    customer.on(cb.equal(root.get("id"), customer.get("id")), cb.le(root.get("id"), 5L));
                    query.distinct(true);
                }).build(), 6);
    }

    @TckTest
    void ac_exe_32_a_declared_key_is_selected_even_when_the_model_reads_none_of_it(TckDatabase db) {
        var query = rows(ORDERS, STATUS).primaryKey(PrimaryKey.of(ID)).where(f -> f.lte(ID, 40L))
                .orderBy(ID.asc()).customize(DISTINCT).build();
        List<String> sql = totals(db, OrderEntity.class, query, 40);
        assertThat(sql.get(0)).startsWith("select distinct count(").doesNotContain("from (");
        // A customizer that drops the key from the selection leaves rows no key tells apart.
        var dropped = rows(ORDERS, STATUS).primaryKey(PrimaryKey.of(ID)).where(f -> f.lte(ID, 40L))
                .customize((spec, joins, criteria, cb, phase) -> criteria.multiselect(
                        criteria.getSelection().getCompoundSelectionItems().get(0)).distinct(true)).build();
        withExecutor(db, OrderEntity.class, executor -> {
            assertThat(executor.list(dropped, Limit.unlimited())).hasSize(4);
            assertThat(executor.count(dropped)).isEqualTo(4);
        });
    }

    @TckTest
    void ac_exe_32_a_distinct_query_that_selects_its_key_keeps_its_count_statement(TckDatabase db) {
        var plain = rows(ORDERS, ID, STATUS).primaryKey(PrimaryKey.of(ID)).where(f -> f.lte(ID, 30L));
        List<String> sql = SqlSnapshots.assertMatches(db, "exe-32-distinct-with-key", totals(db, OrderEntity.class,
                plain.orderBy(ID.asc()).customize(DISTINCT).build(), 30).subList(0, 1));
        assertThat(sql.get(0)).startsWith("select distinct count(").doesNotContain("from (");
        List<String> joined = SqlSnapshots.assertMatches(db, "exe-32-distinct-with-key-and-join", totals(db,
                OrderEntity.class, plain.orderBy(ID.asc()).customize(DISTINCT_OVER_ITEMS).build(), 30).subList(0, 1));
        assertThat(joined.get(0)).startsWith("select distinct count(distinct ").doesNotContain("from (");
    }

    // ---- counted by reading the rows

    @TckTest
    void ac_exe_32_a_source_query_reads_its_distinct_rows(TckDatabase db) {
        var id = ColumnField.of(Values.class, ORDERS, "id", Long.class).named("id");
        var status = STATUS.named("status");
        var source = SourceQuery.builder(Values.class, ORDERS, SelectSet.of(id, status), PrimaryKey.of(id)).build();
        var root = TableField.source(Values.class);
        var outer = ColumnField.over(Values.class, root, status);
        var distinct = ModelQuery.<Values, Values>builder(root, row -> new Values(List.of(row.get(outer))), source)
                .select(SelectSet.of(outer)).orderBy(outer.asc()).customize(DISTINCT).build();
        assertStreamsRows(db, Values.class, distinct, 4);
        // Nothing proves a source's key not NULL, its unique key selected or not.
        var unique = ColumnField.over(Values.class, root, id);
        assertStreamsRows(db, Values.class, ModelQuery.<Values, Values>builder(root,
                        row -> new Values(List.of(row.get(unique))), source)
                .select(SelectSet.of(unique, outer)).primaryKey(PrimaryKey.of(unique)).where(f -> f.lte(unique, 20L))
                .orderBy(unique.asc()).customize(DISTINCT).build(), 20);
        // A source with no unique key has one in name only: two branches repeat each row, key included.
        var key = ColumnField.over(Values.class, root, id);
        var twice = ModelQuery.<Values, Values>builder(root, row -> new Values(List.of(row.get(key))),
                        source.unionAll(source))
                .select(SelectSet.of(key, outer)).primaryKey(PrimaryKey.of(key)).where(f -> f.lte(key, 20L))
                .orderBy(key.asc()).customize(DISTINCT).build();
        assertStreamsRows(db, Values.class, twice, 20);
    }

    @TckTest
    void ac_exe_32_a_joined_source_keeps_its_common_table_expression(TckDatabase db) {
        var item = TableField.root(OrderItemEntity.class);
        var order = ColumnField.of(Object.class, TableField.join(item, "order", INNER), "id", Long.class)
                .named("orderId");
        AggregateField<Object, Long> lines = Agg.<Object>count(item).named("lines");
        var quantity = ColumnField.of(Object.class, item, "quantity", Integer.class);
        var source = SourceQuery.builder(Object.class, item, SelectSet.of(order, lines), PrimaryKey.of(order),
                SelectSet.of(order)).where(f -> f.gte(quantity, 8)).build();
        var join = SourceJoin.of("lines", Object.class, JoinKind.LEFT, List.of(SourceJoin.on(ID, order)));
        var counted = ColumnField.over(Values.class, join.root(), lines);
        assertStreamsRows(db, OrderEntity.class, ModelQuery.builder(ORDERS,
                        row -> new Values(Arrays.asList(row.get(STATUS), row.get(counted))))
                .joinSource(join, source).select(SelectSet.of(STATUS, counted)).where(f -> f.lte(ID, 60L))
                .orderBy(STATUS.asc(), counted.asc()).customize(DISTINCT).build(), null);
    }

    @TckTest
    void ac_exe_32_without_a_provider_count_the_distinct_rows_are_read_with_one_warning(TckDatabase db) {
        var query = rows(ORDERS, STATUS).orderBy(STATUS.asc()).customize(DISTINCT).build();
        try (SessionFactory sf = JoinTestSupport.sessionFactory(db)) {
            sf.inSession(em -> JoinTestSupport.withoutServices(() -> {
                var executor = ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults());
                List<String> warnings = capturingWarnings(() -> {
                    var page = executor.page(query, PageSpec.of(1, 2), CountMode.COUNT);
                    assertThat(page.total()).hasValue(4);
                    assertThat(page.hasNext()).isFalse();
                });
                assertThat(warnings).singleElement().asString().contains("count over the DISTINCT query on OrderEntity",
                        "add model-query-hibernate").doesNotContain("grouped query");
                assertThat(executor.page(query, PageSpec.of(1, 2), CountMode.INLINE_COUNT).total()).hasValue(4);
                assertThat(executor.page(query, PageSpec.of(1, 2), CountMode.ONLY_COUNT).total()).hasValue(4);
                assertThat(executor.count(query)).isEqualTo(4);
            }));
        }
    }

    // ---- support

    private static void assertCountsRowsInDatabase(TckDatabase db, ModelQuery<OrderEntity, ?, Values> query,
            Integer size) {
        assertCountsRowsInDatabase(db, OrderEntity.class, query, size);
    }

    private static <E> void assertCountsRowsInDatabase(TckDatabase db, Class<E> entity, ModelQuery<E, ?, Values> query,
            Integer size) {
        assertThat(totals(db, entity, query, size).get(0)).startsWith(IN_DATABASE).doesNotContain("order by");
    }

    private static <E> void assertStreamsRows(TckDatabase db, Class<E> entity, ModelQuery<E, ?, Values> query,
            Integer size) {
        // H2 renders the source's body inline, the other vendors as a common table expression.
        assertThat(totals(db, entity, query, size).get(0)).contains("select distinct ")
                .doesNotContain("order by", "(select distinct ");
    }

    /**
     * Checks {@code query}'s {@code count} and its page totals and {@code hasNext} in every {@link CountMode} against
     * the rows {@code list} returns, {@code size} of them unless {@code null}, and returns the count's statements.
     */
    private static <E> List<String> totals(TckDatabase db, Class<E> entity, ModelQuery<E, ?, Values> query,
            Integer size) {
        List<Integer> sizes = new ArrayList<>();
        withExecutor(db, entity, executor -> {
            List<Values> all = executor.list(query, Limit.unlimited());
            sizes.add(all.size());
            if (size != null) {
                assertThat(all).hasSize(size);
            }
            for (CountMode mode : CountMode.values()) {
                int pageSize = Math.max(1, all.size() - 1);
                for (int number : List.of(0, 1, 2)) {
                    var page = executor.page(query, PageSpec.of(number, pageSize), mode);
                    int from = Math.min(all.size(), number * pageSize);
                    int to = Math.min(all.size(), from + pageSize);
                    if (mode != CountMode.NO_COUNT) {
                        assertThat(page.total()).as(mode + " page " + number).hasValue(all.size());
                    }
                    assertThat(page.hasNext()).as(mode + " page " + number).isEqualTo(to < all.size());
                    if (mode != CountMode.ONLY_COUNT) {
                        assertThat(page.content()).as(mode + " page " + number).hasSize(to - from);
                    }
                }
            }
        });
        List<Long> counts = new ArrayList<>();
        List<String> sql = SqlSnapshots.capture(db, ds -> {
            try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
                sf.inSession(em -> counts.add(
                        ModelQueryExecutor.create(em, entity, ModelQueryConfig.defaults()).count(query)));
            }
        });
        assertThat(counts).containsExactly((long) sizes.get(0));
        assertThat(sql).hasSize(1);
        return sql;
    }

    private static <E> void withExecutor(TckDatabase db, Class<E> entity, Consumer<ModelQueryExecutor<E>> work) {
        try (SessionFactory sf = JoinTestSupport.sessionFactory(db)) {
            sf.inSession(em -> work.accept(ModelQueryExecutor.create(em, entity, ModelQueryConfig.defaults())));
        }
    }

    private static List<String> capturingWarnings(Runnable work) {
        List<String> messages = new ArrayList<>();
        Logger logger = Logger.getLogger(EXECUTOR_LOG);
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel() == Level.WARNING) {
                    messages.add(new SimpleFormatter().formatMessage(r));
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        logger.addHandler(handler);
        try {
            work.run();
        } finally {
            logger.removeHandler(handler);
        }
        return messages;
    }
}
