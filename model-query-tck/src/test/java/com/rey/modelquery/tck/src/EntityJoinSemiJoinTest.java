package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ChildQuery;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Correlated;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.JoinContext;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.Outer;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.RowLock;
import com.rey.modelquery.core.RowMapper;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderArchiveEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.col.OrderSummary;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Predicate;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.stream.LongStream;
import javax.sql.DataSource;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.SessionFactory;

/**
 * A to-one below an entity join, read by a term that a semi-join takes (R-EXE-16, D-404) or by a sub-query of the
 * filter's own (D-405). Every expectation is native SQL with the entity join and the to-one written out, over the 41
 * orders 990 to 1030, a third of which have a referrer.
 */
class EntityJoinSemiJoinTest {

    record Row(Long id, String name) {}

    private static final TableField<OrderEntity, OrderEntity> ORDERS = TableField.root(OrderEntity.class);
    private static final TableField<OrderEntity, OrderItemEntity> ITEMS = TableField.join(ORDERS, "items", INNER);
    private static final OrderedColumnField<Row, OrderEntity, Long> ID =
            ColumnField.of(Row.class, ORDERS, "id", Long.class).named("id");
    private static final ColumnField<Row, OrderEntity, Long> REFERRER_ID =
            ColumnField.of(Row.class, ORDERS, "referrerId", Long.class);
    private static final ColumnField<Row, OrderItemEntity, String> PRODUCT =
            ColumnField.of(Row.class, ITEMS, "productCode", String.class);
    private static final ColumnField<Row, OrderItemEntity, Integer> QUANTITY =
            ColumnField.of(Row.class, ITEMS, "quantity", Integer.class);

    /** The order itself again, so always there, with a referrer on every third row. */
    private static final EntityJoin<Row, OrderEntity> COPY =
            EntityJoin.of("copy", OrderEntity.class, JoinKind.LEFT, List.of(EntityJoin.on(ID, "id")));
    private static final EntityJoin<Row, OrderEntity> INNER_COPY =
            EntityJoin.of("copy", OrderEntity.class, JoinKind.INNER, List.of(EntityJoin.on(ID, "id")));
    /** The order whose id is the order's referrer's: absent for the two thirds without one. */
    private static final EntityJoin<Row, OrderEntity> ABSENT =
            EntityJoin.of("copy", OrderEntity.class, JoinKind.LEFT, List.of(EntityJoin.on(REFERRER_ID, "id")));

    private static final TableField<OrderEntity, CustomerEntity> REFERRER =
            TableField.join(COPY.root(), "referrer", LEFT);
    private static final OrderedColumnField<Row, CustomerEntity, String> REF_NAME =
            ColumnField.of(Row.class, REFERRER, "name", String.class).named("name");
    /** The same path declared INNER, which an {@code or} or {@code not} joins LEFT. */
    private static final ColumnField<Row, CustomerEntity, String> INNER_REF_NAME =
            ColumnField.of(Row.class, TableField.join(COPY.root(), "referrer", INNER), "name", String.class);
    private static final ColumnField<CustomerEntity, CustomerEntity, String> CUSTOMER_NAME = ColumnField.of(
            CustomerEntity.class, TableField.root(CustomerEntity.class), "name", String.class);

    private static final ColumnField<Row, OrderEntity, String> STATUS =
            ColumnField.of(Row.class, ORDERS, "status", String.class);

    /** The child's columns: its items' quantity, its customer, and the referrer below its entity join. */
    private static final ColumnField<OrderCopy, OrderItemEntity, Integer> CHILD_QUANTITY =
            ColumnField.of(OrderCopy.class, ITEMS, "quantity", Integer.class);
    private static final ColumnField<OrderCopy, CustomerEntity, Long> CHILD_CUSTOMER = ColumnField.of(
            OrderCopy.class, TableField.join(ORDERS, "customer", LEFT), "id", Long.class);
    private static final ColumnField<OrderCopy, CustomerEntity, String> CHILD_REF_NAME = ColumnField.of(
            OrderCopy.class, TableField.join(QOrderCopy.COPY.root(), "referrer", LEFT), "name", String.class);
    private static final ColumnField<OrderCopyPeers, CustomerEntity, Long> PARENT_CUSTOMER = ColumnField.of(
            OrderCopyPeers.class, TableField.join(ORDERS, "customer", LEFT), "id", Long.class);

    private static final int PAGE = 7;
    private static final RowMapper<Row> IDS = row -> new Row(row.get(ID), null);
    private static final String ITEM = "exists (select 1 from order_items i where i.order_id = o.id and ";

    @TckTest
    void ac_exe_35_a_null_to_one_below_an_entity_join_keeps_its_row(TckDatabase db) throws SQLException {
        UnaryOperator<Filters<Row>> where = f -> f.or(a -> a.eq(PRODUCT, "P007"), b -> b.isNull(REF_NAME));

        SqlSnapshots.assertMatches(db, "exe-35-to-one-below-entity-join", ds -> withExecutor(ds, x -> {
            x.list(query(where, COPY), Limit.unlimited());
            x.count(query(where, COPY));
        }));
        List<String> left = assertRows(db, query(where, COPY), from("left", "c.id = o.id")
                + " and (" + ITEM + "i.product_code = 'P007') or r.name is null)");
        assertRows(db, query(where, INNER_COPY), from("", "c.id = o.id")
                + " and (" + ITEM + "i.product_code = 'P007') or r.name is null)");

        assertThat(left).hasSize(28).contains("993|null");
    }

    @TckTest
    void ac_exe_35_an_absent_entity_join_row_reads_null_below_it(TckDatabase db) throws SQLException {
        String from = from("left", "c.id = o.referrer_id");
        // The three kinds of row: no copy, a copy without a referrer, a copy with one.
        assertThat(SourceJoinExecutionTest.rows(db, "select count(case when k.c is null then 1 end), "
                + "count(case when k.c is not null and k.r is null then 1 end), count(k.r) from (" + from.replace(
                "select o.id, null as name", "select c.id as c, r.id as r") + ") k").get(0).split("\\|"))
                .doesNotContain("0");

        for (var name : List.of(REF_NAME, INNER_REF_NAME)) {
            assertRows(db, query(f -> f.or(a -> a.gte(QUANTITY, 8), b -> b.isNull(name)), ABSENT),
                    from + " and (" + ITEM + "i.quantity >= 8) or r.name is null)");
            assertRows(db, query(f -> f.or(a -> a.gte(QUANTITY, 8), b -> b.isNotNull(name)), ABSENT),
                    from + " and (" + ITEM + "i.quantity >= 8) or r.name is not null)");
        }
    }

    @TckTest
    void ac_exe_35_an_inner_to_one_outside_or_drops_the_row_as_a_plain_join_does(TckDatabase db) throws SQLException {
        String from = from("left", "c.id = o.id");
        // A term of its own, on the statement, and a term of the semi-join, which compares it with a child's column.
        assertRows(db, query(f -> f.gte(QUANTITY, 8).isNotNull(INNER_REF_NAME), COPY),
                from + " and " + ITEM + "i.quantity >= 8) and r.name is not null");
        List<String> rows = assertRows(db, query(f -> f.compare(PRODUCT, Op.GT, INNER_REF_NAME)
                .or(a -> a.gte(QUANTITY, 8), b -> b.isNotNull(REF_NAME)), COPY), from + " and " + ITEM
                + "i.product_code > r.name and (i.quantity >= 8 or r.name is not null))");
        assertThat(rows).isNotEmpty();
    }

    @TckTest
    void ac_exe_35_a_join_filter_on_the_to_one_blanks_it_in_the_semi_join(TckDatabase db) throws SQLException {
        var filtered = builder(SelectSet.of(ID), IDS, f -> f.or(a -> a.eq(PRODUCT, "P007"), b -> b.isNull(REF_NAME)),
                COPY).joinFilter(REFERRER, f -> f.gt(REF_NAME, "Customer 0100")).orderBy(ID.asc()).build();
        assertRows(db, filtered, from("left", "c.id = o.id").replace("r.id = c.referrer_id",
                "r.id = c.referrer_id and r.name > 'Customer 0100'")
                + " and (" + ITEM + "i.product_code = 'P007') or r.name is null)");
    }

    @TckTest
    void ac_exe_35_a_two_level_path_below_an_entity_join(TckDatabase db) throws SQLException {
        // Item 990 belongs to another order, which may have no referrer.
        var item = EntityJoin.of("item", OrderItemEntity.class, JoinKind.LEFT, List.of(EntityJoin.on(ID, "id")));
        for (var type : List.of(LEFT, INNER)) {
            var name = ColumnField.of(Row.class, TableField.join(TableField.join(item.root(), "order", type),
                    "referrer", type), "name", String.class);
            List<String> rows = assertRows(db, query(f -> f.or(a -> a.eq(PRODUCT, "P007"), b -> b.isNull(name)), item),
                    "select o.id, null as name from orders o left join order_items k on k.id = o.id "
                    + "left join orders c on c.id = k.order_id left join customers r on r.id = c.referrer_id "
                    + "where o.id between 990 and 1030 and (" + ITEM + "i.product_code = 'P007') or r.name is null)");
            assertThat(rows).hasSizeBetween(2, 40);
        }
    }

    @TckTest
    void ac_exe_35_an_entity_join_anchored_below_another(TckDatabase db) throws SQLException {
        var again = EntityJoin.of("again", CustomerEntity.class, JoinKind.LEFT,
                List.of(EntityJoin.on(ColumnField.of(Row.class, REFERRER, "id", Long.class), "id")));
        var name = ColumnField.of(Row.class, again.root(), "name", String.class);
        String from = from("left", "c.id = o.id");

        assertRows(db, query(f -> f.or(a -> a.eq(PRODUCT, "P007"), b -> b.isNull(name)), COPY, again),
                from + " and (" + ITEM + "i.product_code = 'P007') or r.name is null)");
        assertRows(db, query(f -> f.or(a -> a.gte(QUANTITY, 8), b -> b.isNotNull(name).isNotNull(REF_NAME)),
                COPY, again), from + " and (" + ITEM + "i.quantity >= 8) or r.name is not null)");
    }

    @TckTest
    void ac_exe_35_a_to_one_that_is_also_selected_or_ordered_by(TckDatabase db) throws SQLException {
        UnaryOperator<Filters<Row>> where = f -> f.or(a -> a.gte(QUANTITY, 8), b -> b.isNull(REF_NAME));
        String matching = " and (" + ITEM + "i.quantity >= 8) or r.name is null)";
        var selected = builder(SelectSet.of(ID, REF_NAME), row -> new Row(row.get(ID), row.get(REF_NAME)), where, COPY)
                .orderBy(ID.asc()).build();

        List<String> rows = assertRows(db, selected, from("left", "c.id = o.id")
                .replace("null as name", "r.name") + matching);
        assertRows(db, builder(SelectSet.of(ID), IDS, where, COPY).orderBy(ID.asc(), REF_NAME.asc()).build(),
                from("left", "c.id = o.id") + matching);

        assertThat(rows).anyMatch(row -> row.endsWith("|null")).anyMatch(row -> row.contains("|Customer"));
    }

    @TckTest
    void ac_exe_35_a_negated_or_reads_the_to_one_of_the_statement(TckDatabase db) throws SQLException {
        String from = from("left", "c.id = o.id") + " and " + ITEM;
        List<String> without = assertRows(db, query(f -> f.not(n ->
                n.or(a -> a.gte(QUANTITY, 8), b -> b.isNotNull(REF_NAME))), COPY),
                from + "not (i.quantity >= 8 or r.name is not null))");
        List<String> with = assertRows(db, query(f -> f.not(n ->
                n.or(a -> a.gte(QUANTITY, 8), b -> b.isNull(INNER_REF_NAME))), COPY),
                from + "not (i.quantity >= 8 or r.name is null))");
        assertThat(without).isNotEmpty().doesNotContainAnyElementsOf(with);
        assertThat(with).isNotEmpty();
    }

    @TckTest
    void ac_exe_35_a_nested_exists_beside_and_over_the_to_one(TckDatabase db) throws SQLException {
        String from = from("left", "c.id = o.id");
        assertRows(db, query(f -> f.or(a -> a.eq(PRODUCT, "P007"),
                b -> b.isNull(REF_NAME).exists(ITEMS, i -> i.gte(QUANTITY, 8))), COPY),
                from + " and (" + ITEM + "i.product_code = 'P007') or r.name is null and "
                + ITEM + "i.quantity >= 8))");
        // The nested sub-query itself reads the to-one: in a custom predicate, or lifted from the term's sub-query.
        assertRows(db, query(f -> f.or(a -> a.eq(PRODUCT, "P007"),
                b -> b.exists(ITEMS, i -> i.gte(QUANTITY, 8).add((ctx, cb) -> cb.isNull(REF_NAME.path(ctx))))), COPY),
                from + " and (" + ITEM + "i.product_code = 'P007') or r.name is null and "
                + ITEM + "i.quantity >= 8))");
        for (var name : List.of(REF_NAME, INNER_REF_NAME)) {
            assertRows(db, query(f -> f.or(a -> a.eq(PRODUCT, "P007"), b -> b.notExists(SubSelect.of(CUSTOMER_NAME),
                    (s, outer) -> s.compare(CUSTOMER_NAME, Op.EQ, outer.column(name)))), COPY),
                    from + " and (" + ITEM + "i.product_code = 'P007') or r.name is null)");
        }
    }

    // ---- A sub-query's own INNER joins below an entity join (AC-EXE-36).

    /** A filter and the native condition over {@link #from}'s aliases that chooses the same rows. */
    private record Case(String condition, UnaryOperator<Filters<Row>> where) {}

    /** The order's referrer below {@code copy}, read by a sub-query of its own. */
    private static final String REF = "exists (select 1 from customers x where x.id = c.referrer_id";
    private static final String NAMED = REF + " and x.name > 'Customer 0100')";
    private static final UnaryOperator<Filters<Row>> INNER_NAMED =
            f -> f.add((ctx, cb) -> cb.isNotNull(INNER_REF_NAME.path(ctx)));

    /** An {@code exists} on a path of its own, and a nested sub-query that reads an INNER one. */
    private static final Case PATH = new Case("(o.id > 1025 or not " + NAMED + ")", f -> f.or(a -> a.gt(ID, 1025L),
            b -> b.notExists(REFERRER, i -> i.gt(REF_NAME, "Customer 0100"))));
    private static final Case NESTED = new Case("not " + ITEM + "i.quantity >= 5 and " + REF + "))",
            f -> f.notExists(ITEMS, i -> INNER_NAMED.apply(i.gte(QUANTITY, 5))));

    @TckTest
    void ac_exe_36_the_sql_of_a_path_exists_below_an_entity_join(TckDatabase db) {
        SqlSnapshots.assertMatches(db, "exe-36-exists-below-entity-join", ds -> withExecutor(ds, x -> {
            x.list(query(PATH.where(), COPY), Limit.unlimited());
            x.count(query(PATH.where(), COPY));
        }));
    }

    @TckTest
    void ac_exe_36_the_sql_of_a_nested_sub_query_s_inner_to_one(TckDatabase db) {
        var beside = besideAChild(List.of(NESTED)).get(0).where();
        SqlSnapshots.assertMatches(db, "exe-36-nested-exists-inner-to-one", ds -> withExecutor(ds, x -> {
            x.list(query(NESTED.where(), COPY), Limit.unlimited());
            x.count(query(NESTED.where(), COPY));
            x.list(query(beside, COPY), Limit.unlimited());
        }));
    }

    /** A term that holds for a NULL name, so that only the join's being INNER keeps an order without a referrer out. */
    private static Predicate nullOrNamed(JoinContext ctx, CriteriaBuilder cb) {
        return cb.or(cb.isNull(INNER_REF_NAME.path(ctx)),
                cb.greaterThan(INNER_REF_NAME.path(ctx), "Customer 0100"));
    }

    @TckTest
    void ac_exe_36_an_inner_to_one_restricts_a_sub_query_whose_term_a_null_meets(TckDatabase db) throws SQLException {
        var customers = SubSelect.of(CUSTOMER_NAME);
        var orders = SubSelect.of(ColumnField.of(OrderEntity.class, TableField.root(OrderEntity.class), "id",
                Long.class)).where(s -> s.add(EntityJoinSemiJoinTest::nullOrNamed));
        var cases = List.of(
                new Case("not " + ITEM + NAMED + ")",
                        f -> f.notExists(ITEMS, i -> i.add(EntityJoinSemiJoinTest::nullOrNamed))),
                new Case("not " + NAMED, f -> f.notExists(customers, (s, outer) -> s.gt(outer.column(ID), 0L)
                        .add(EntityJoinSemiJoinTest::nullOrNamed))),
                new Case("(o.id > 1025 or " + NAMED + ")", f -> f.or(a -> a.gt(ID, 1025L), b -> b.in(ID, orders))),
                new Case("not " + NAMED, f -> f.notIn(ID, orders)));
        for (var join : List.of(COPY, INNER_COPY, ABSENT)) {
            assertCases(db, join, cases);
            assertCases(db, join, besideAChild(cases));
        }
    }

    @TckTest
    void ac_exe_36_a_path_exists_below_an_entity_join_restricts_its_own_sub_query(TckDatabase db)
            throws SQLException {
        for (var type : List.of(LEFT, INNER)) {
            var path = TableField.join(COPY.root(), "referrer", type);
            var name = ColumnField.of(Row.class, path, "name", String.class);
            UnaryOperator<Filters<Row>> named = i -> i.gt(name, "Customer 0100");
            var cases = List.of(
                    new Case(REF + ")", f -> f.exists(path)),
                    new Case(NAMED, f -> f.exists(path, named)),
                    new Case("not " + NAMED, f -> f.notExists(path, named)),
                    new Case("not " + REF + ")", f -> f.not(n -> n.exists(path))),
                    new Case(NAMED, f -> f.not(n -> n.notExists(path, named))),
                    new Case("(o.id > 1025 or " + REF + "))", f -> f.or(a -> a.gt(ID, 1025L), b -> b.exists(path))),
                    new Case("(o.id > 1025 or not " + NAMED + ")",
                            f -> f.or(a -> a.gt(ID, 1025L), b -> b.notExists(path, named))),
                    new Case("not (o.id > 1025 or " + NAMED + ")",
                            f -> f.not(n -> n.or(a -> a.gt(ID, 1025L), b -> b.exists(path, named)))));
            for (var join : List.of(COPY, INNER_COPY, ABSENT)) {
                assertCases(db, join, cases);
                assertCases(db, join, besideAChild(cases));
            }
        }
    }

    @TckTest
    void ac_exe_36_an_inner_to_one_a_nested_sub_query_reads_restricts_that_sub_query(TckDatabase db)
            throws SQLException {
        String items = ITEM + "i.quantity >= 5 and " + REF + "))";
        var itemOrder = TableField.join(ITEMS, "order", INNER);
        var itemOrderId = ColumnField.of(Row.class, itemOrder, "id", Long.class);
        UnaryOperator<Filters<Row>> inner = i -> INNER_NAMED.apply(i.gte(QUANTITY, 5));
        var ids = SubSelect.of(ColumnField.of(CustomerEntity.class, TableField.root(CustomerEntity.class), "id",
                Long.class)).where(s -> s.add((ctx, cb) ->
                        cb.equal(CUSTOMER_NAME.path(ctx), INNER_REF_NAME.path(ctx))));
        String in = "o.referrer_id in (select x.id from customers x where x.name = r.name)";
        var cases = List.of(
                new Case(items, f -> f.exists(ITEMS, inner)),
                new Case("not " + items, f -> f.notExists(ITEMS, inner)),
                new Case("not " + items, f -> f.not(n -> n.exists(ITEMS, inner))),
                new Case("(o.id > 1025 or " + items + ")",
                        f -> f.or(a -> a.gt(ID, 1025L), b -> b.exists(ITEMS, inner))),
                new Case("(o.id > 1025 or not " + items + ")",
                        f -> f.or(a -> a.gt(ID, 1025L), b -> b.notExists(ITEMS, inner))),
                // Two levels deep, on the enclosing child row, whose own condition is left out of the inner one.
                new Case(ITEM + "i.quantity >= 5 and not (i.quantity >= 8 and " + REF + ")))",
                        f -> f.exists(ITEMS, i -> i.gte(QUANTITY, 5)
                                .notExists(ITEMS, j -> INNER_NAMED.apply(j.gte(QUANTITY, 8))))),
                // Two levels deep, on the child's own order.
                new Case("not " + ITEM + "i.quantity >= 5 and exists (select 1 from orders p where p.id = i.order_id "
                        + "and p.id > 1000 and " + REF + ")))", f -> f.notExists(ITEMS, i -> i.gte(QUANTITY, 5)
                                .exists(itemOrder, j -> INNER_NAMED.apply(j.gt(itemOrderId, 1000L))))),
                new Case("(o.id > 1025 or " + in + ")", f -> f.or(a -> a.gt(ID, 1025L), b -> b.in(REFERRER_ID, ids))));
        for (var join : List.of(COPY, INNER_COPY, ABSENT)) {
            assertCases(db, join, cases);
            assertCases(db, join, besideAChild(cases));
        }
    }

    @TckTest
    void ac_exe_36_a_sub_select_s_own_terms_and_its_lifted_column_read_the_to_one(TckDatabase db)
            throws SQLException {
        String same = "exists (select 1 from customers x where x.name = r.name and x.name > 'Customer 0100')";
        var cases = new ArrayList<Case>();
        for (var name : List.of(REF_NAME, INNER_REF_NAME)) {
            var own = SubSelect.of(CUSTOMER_NAME).where(s -> s.gt(CUSTOMER_NAME, "Customer 0100"));
            // Its own term, in a custom predicate; the lift only correlates the sub-select.
            cases.add(new Case("(o.id > 1025 or " + same + ")", f -> f.or(a -> a.gt(ID, 1025L),
                    b -> b.exists(own, (s, outer) -> s.gt(outer.column(ID), 0L)
                            .add((ctx, cb) -> cb.equal(CUSTOMER_NAME.path(ctx), name.path(ctx)))))));
            cases.add(new Case("not " + same, f -> f.notExists(own, (s, outer) -> s.gt(outer.column(ID), 0L)
                    .add((ctx, cb) -> cb.equal(CUSTOMER_NAME.path(ctx), name.path(ctx))))));
            cases.add(new Case("(o.id > 1025 or " + same + ")", f -> f.or(a -> a.gt(ID, 1025L),
                    b -> b.exists(own, (s, outer) -> s.compare(CUSTOMER_NAME, Op.EQ, outer.column(name))))));
            cases.add(new Case("not " + same, f -> f.notExists(own,
                    (s, outer) -> s.compare(CUSTOMER_NAME, Op.EQ, outer.column(name)))));
            // Lifted from a nested sub-query, whose own join it is.
            cases.add(new Case("not " + ITEM + "i.quantity >= 5 and " + same + ")", f -> f.notExists(ITEMS,
                    i -> i.gte(QUANTITY, 5).exists(own,
                            (s, outer) -> s.compare(CUSTOMER_NAME, Op.EQ, outer.column(name))))));
        }
        for (var join : List.of(COPY, INNER_COPY, ABSENT)) {
            assertCases(db, join, cases);
            assertCases(db, join, besideAChild(cases));
        }
    }

    @TckTest
    void ac_exe_36_a_correlated_column_reads_the_to_one(TckDatabase db) throws SQLException {
        for (var name : List.of(REF_NAME, INNER_REF_NAME)) {
            var same = Correlated.max(Row.class, SubSelect.of(CUSTOMER_NAME), (s, outer) -> s.gt(outer.column(ID), 0L)
                    .add((ctx, cb) -> cb.equal(CUSTOMER_NAME.path(ctx), name.path(ctx)))).named("name");
            assertQueries(db, Map.of(builder(SelectSet.of(ID, same), row -> new Row(row.get(ID), row.get(same)),
                    f -> f, COPY).orderBy(ID.asc()).build(), from("left", "c.id = o.id").replace("null as name",
                            "(select max(x.name) from customers x where x.name = r.name) as name")));
        }
    }

    @TckTest
    void ac_exe_36_a_two_level_path_and_an_exists_nested_on_it(TckDatabase db) throws SQLException {
        // Item 990 belongs to another order, which may have no referrer.
        var item = EntityJoin.of("item", OrderItemEntity.class, JoinKind.LEFT, List.of(EntityJoin.on(ID, "id")));
        String order = "exists (select 1 from orders x where x.id = k.order_id";
        String referrer = "exists (select 1 from customers y where y.id = x.referrer_id";
        for (var type : List.of(LEFT, INNER)) {
            var orders = TableField.join(item.root(), "order", type);
            var path = TableField.join(orders, "referrer", type);
            var name = ColumnField.of(Row.class, path, "name", String.class);
            var id = ColumnField.of(Row.class, orders, "id", Long.class);
            UnaryOperator<Filters<Row>> named = i -> i.gt(name, "Customer 0100");
            var cases = List.of(
                    new Case("(o.id > 1025 or " + order + " and " + referrer + ")))",
                            f -> f.or(a -> a.gt(ID, 1025L), b -> b.exists(path))),
                    new Case("not " + order + " and " + referrer + " and y.name > 'Customer 0100'))",
                            f -> f.notExists(path, named)),
                    new Case(order + " and not " + referrer + " and y.name > 'Customer 0100'))",
                            f -> f.exists(orders, i -> i.gt(id, 0L).notExists(path, named))),
                    new Case("not " + order + " and " + referrer + "))",
                            f -> f.notExists(orders, i -> i.gt(id, 0L).exists(path))),
                    new Case("not " + order + " and x.id > 300 and not " + referrer + "))",
                            f -> f.notExists(orders, i -> i.gt(id, 300L).not(n -> n.exists(path)))),
                    // On the same path, the same row again.
                    new Case("not " + order + " and x.id > 300 and x.id < 400)",
                            f -> f.notExists(orders, i -> i.gt(id, 300L).exists(orders, j -> j.lt(id, 400L)))));
            String from = "select o.id, null as name from orders o left join order_items k on k.id = o.id "
                    + "where o.id between 990 and 1030";
            assertCases(db, List.of(item), cases, from);
            assertCases(db, List.of(item), besideAChild(cases), from);
        }
    }

    @TckTest
    void ac_exe_36_a_path_below_an_entity_join_anchored_below_another(TckDatabase db) throws SQLException {
        var again = EntityJoin.of("again", OrderEntity.class, JoinKind.LEFT,
                List.of(EntityJoin.on(ColumnField.of(Row.class, REFERRER, "id", Long.class), "id")));
        var path = TableField.join(again.root(), "referrer", LEFT);
        String from = from("left", "c.id = o.id").replace(" where ", " left join orders a on a.id = r.id where ");
        String exists = "exists (select 1 from customers x where x.id = a.referrer_id)";
        var cases = List.of(new Case("(o.id > 1025 or " + exists + ")",
                f -> f.or(a -> a.gt(ID, 1025L), b -> b.exists(path))),
                new Case("not " + exists, f -> f.not(n -> n.exists(path))));

        assertCases(db, List.of(COPY, again), cases, from);
        assertCases(db, List.of(COPY, again), besideAChild(cases), from);
    }

    @TckTest
    void ac_exe_36_an_on_condition_is_part_of_the_path(TckDatabase db) throws SQLException {
        for (var type : List.of(LEFT, INNER)) {
            var path = TableField.<OrderEntity, CustomerEntity>join(COPY.root(), "referrer", type).as("named")
                    .on((join, cb) -> cb.greaterThan(join.get("name"), "Customer 0100"));
            var name = ColumnField.of(Row.class, path, "name", String.class);
            var cases = List.of(
                    new Case("(o.id > 1025 or " + NAMED + ")", f -> f.or(a -> a.gt(ID, 1025L), b -> b.exists(path))),
                    new Case("not " + NAMED, f -> f.not(n -> n.exists(path))),
                    // The statement reads the same join, which its condition leaves NULL.
                    new Case("(not " + NAMED + " or " + REF
                                    + " and x.name > 'Customer 0100' and x.name < 'Customer 0600'))",
                            f -> f.or(a -> a.isNull(name), b -> b.exists(path, i -> i.lt(name, "Customer 0600")))),
                    new Case("not " + ITEM + "i.quantity >= 5 and " + NAMED + ")", f -> f.notExists(ITEMS,
                            i -> i.gte(QUANTITY, 5).add((ctx, cb) -> cb.isNotNull(name.path(ctx))))));
            assertCases(db, COPY, cases);
            assertCases(db, COPY, besideAChild(cases));
        }
    }

    @TckTest
    void ac_exe_36_a_to_many_path_below_an_entity_join_is_still_refused(TckDatabase db) {
        var items = TableField.<OrderEntity, OrderItemEntity>join(COPY.root(), "items", INNER);
        var orders = TableField.<CustomerEntity, OrderEntity>join(REFERRER, "orders", LEFT);
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, x -> {
            for (var path : List.of(items, orders)) {
                for (var where : List.<UnaryOperator<Filters<Row>>>of(f -> f.exists(path),
                        f -> f.gte(QUANTITY, 1).not(n -> n.exists(path)),
                        f -> f.or(a -> a.gt(ID, 1025L), b -> b.exists(path)))) {
                    for (ThrowingCallable read : List.<ThrowingCallable>of(() -> x.count(query(where, COPY)),
                            () -> x.list(query(where, COPY), Limit.unlimited()))) {
                        assertThatThrownBy(read).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1911));
                    }
                }
            }
        }));
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_exe_36_the_statement_reads_the_same_to_one_outside_the_sub_query(TckDatabase db) throws SQLException {
        String either = "(o.id > 1025 or " + NAMED + ")";
        UnaryOperator<Filters<Row>> exists = f -> f.or(a -> a.gt(ID, 1025L),
                b -> b.exists(REFERRER, i -> i.gt(REF_NAME, "Customer 0100")));
        UnaryOperator<Filters<Row>> nested = f -> f.notExists(ITEMS, i -> INNER_NAMED.apply(i.gte(QUANTITY, 5)));
        String nestedSql = "not " + ITEM + "i.quantity >= 5 and " + REF + "))";
        // A LEFT read keeps the row, an INNER one drops it, whichever term comes first.
        var cases = List.of(
                new Case(either + " and r.name is null", f -> exists.apply(f).isNull(REF_NAME)),
                new Case("r.name is null and " + either, f -> exists.apply(f.isNull(REF_NAME))),
                new Case(either + " and r.name < 'Customer 0600'",
                        f -> exists.apply(f).lt(INNER_REF_NAME, "Customer 0600")),
                new Case("r.name < 'Customer 0600' and " + either,
                        f -> exists.apply(f.lt(INNER_REF_NAME, "Customer 0600"))),
                new Case(nestedSql + " and r.name is null", f -> nested.apply(f).isNull(REF_NAME)),
                new Case("r.name is null and " + nestedSql, f -> nested.apply(f.isNull(REF_NAME))),
                new Case(nestedSql + " and r.name is not null", f -> nested.apply(f).isNotNull(INNER_REF_NAME)),
                new Case("r.name is not null and " + nestedSql, f -> nested.apply(f.isNotNull(INNER_REF_NAME))));
        assertCases(db, COPY, cases);
        assertCases(db, COPY, besideAChild(cases));

        String from = from("left", "c.id = o.id") + " and ";
        for (var where : List.of(exists, nested)) {
            String sql = from + (where == exists ? either : nestedSql);
            String named = sql.replace("null as name", "r.name");
            assertQueries(db, Map.of(
                    builder(SelectSet.of(ID, REF_NAME), row -> new Row(row.get(ID), row.get(REF_NAME)), where, COPY)
                            .orderBy(ID.asc()).build(), named,
                    builder(SelectSet.of(ID, INNER_REF_NAME),
                            row -> new Row(row.get(ID), row.get(INNER_REF_NAME)), where, COPY)
                            .orderBy(ID.asc()).build(), named + " and r.id is not null",
                    builder(SelectSet.of(ID), IDS, where, COPY).orderBy(ID.asc(), REF_NAME.asc()).build(), sql));
        }
    }

    @TckTest
    void ac_exe_36_a_right_path_restricts_the_sub_query_and_adds_no_customer(TckDatabase db) throws SQLException {
        var path = TableField.join(COPY.root(), "referrer", RIGHT);
        var name = ColumnField.of(Row.class, path, "name", String.class);
        UnaryOperator<Filters<Row>> named = i -> i.gt(name, "Customer 0100");
        // A customer the condition refuses is one more unmatched row of a RIGHT join.
        var onNamed = path.as("named").on((join, cb) -> cb.greaterThan(join.get("name"), "Customer 0100"));
        var cases = List.of(
                new Case(REF + ")", f -> f.exists(path)),
                new Case(NAMED, f -> f.exists(onNamed)),
                new Case("not " + NAMED, f -> f.notExists(path, named)),
                new Case("(o.id > 1025 or " + REF + "))", f -> f.or(a -> a.gt(ID, 1025L), b -> b.exists(path))),
                // The path a nested sub-query reads itself, outside and inside an or of its own.
                new Case("not " + ITEM + "i.quantity >= 5 and " + REF + "))", f -> f.notExists(ITEMS,
                        i -> i.gte(QUANTITY, 5).add((ctx, cb) -> cb.isNotNull(name.path(ctx))))),
                new Case(ITEM + "(i.quantity >= 8 or " + REF + ")))",
                        f -> f.exists(ITEMS, i -> i.or(a -> a.gte(QUANTITY, 8),
                                b -> b.add((ctx, cb) -> cb.isNotNull(name.path(ctx)))))));
        assertEveryOrder(db, cases);
    }

    @TckTest
    void ac_exe_36_a_lifted_right_path_keeps_the_orders_and_adds_no_customer(TckDatabase db) throws SQLException {
        var id = ColumnField.of(Row.class, TableField.join(COPY.root(), "referrer", RIGHT), "id", Long.class);
        var customer = ColumnField.of(CustomerEntity.class, TableField.root(CustomerEntity.class), "id", Long.class);
        var own = SubSelect.of(CUSTOMER_NAME).where(s -> s.gt(CUSTOMER_NAME, "Customer 0100"));
        BiFunction<Filters<CustomerEntity>, Outer<Row, CustomerEntity>, Filters<CustomerEntity>> sameId =
                (s, outer) -> s.compare(customer, Op.EQ, outer.column(id));
        var cases = List.of(
                new Case(NAMED, f -> f.exists(own, sameId)),
                new Case("not " + NAMED, f -> f.notExists(own, sameId)),
                new Case("(o.id > 1025 or " + NAMED + ")", f -> f.or(a -> a.gt(ID, 1025L), b -> b.exists(own, sameId))),
                // Lifted from a nested sub-query, which it does not restrict.
                new Case("not " + ITEM + "i.quantity >= 5 and not " + NAMED + ")",
                        f -> f.notExists(ITEMS, i -> i.gte(QUANTITY, 5).notExists(own, sameId))),
                new Case("not " + ITEM + "not " + NAMED + ")",
                        f -> f.not(n -> n.exists(ITEMS, i -> i.notExists(own, sameId)))));
        assertEveryOrder(db, cases);
        assertEveryOrder(db, besideAChild(cases));
    }

    /** Lists and counts every order: a filter on the root would hide a row a RIGHT join adds, whose root is NULL. */
    private static void assertEveryOrder(TckDatabase db, List<Case> cases) throws SQLException {
        String from = "select o.id from orders o left join orders c on c.id = o.id where ";
        for (var c : cases) {
            var query = ModelQuery.builder(ORDERS, IDS).select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID))
                    .joinEntity(COPY).where(c.where()).orderBy(ID.asc()).build();
            List<String> expected = SourceJoinExecutionTest.rows(db, from + c.condition() + " order by o.id");
            assertThat(expected).isNotEmpty();
            withExecutor(db, x -> {
                assertThat(x.count(query)).as(c.condition()).isEqualTo(expected.size());
                assertThat(x.list(query, Limit.unlimited()).stream().map(row -> String.valueOf(row.id())).toList())
                        .as(c.condition()).isEqualTo(expected);
            });
        }
    }

    @TckTest
    void ac_exe_36_an_embeddable_below_an_entity_join_is_there_with_its_entity(TckDatabase db) throws SQLException {
        var summary = TableField.<OrderEntity, OrderSummary>join(COPY.root(), "summary", INNER);
        String there = "exists (select 1 from orders x where x.id = c.id)";
        var cases = List.of(new Case(there, f -> f.exists(summary)),
                new Case("not " + there, f -> f.not(n -> n.exists(summary))));
        assertCases(db, ABSENT, cases);
        assertCases(db, ABSENT, besideAChild(cases));
    }

    @TckTest
    void ac_exe_36_an_embeddable_path_filters_on_its_own_and_a_nested_attribute(TckDatabase db) throws SQLException {
        var summary = TableField.<OrderEntity, OrderSummary>join(COPY.root(), "summary", INNER);
        var amount = ColumnField.of(Row.class, summary, "amount", BigDecimal.class);
        var placed = ColumnField.of(Row.class, summary, "placement.at", LocalDateTime.class);
        String there = "exists (select 1 from orders x where x.id = c.id and ";
        var cases = List.of(
                new Case(there + "x.total > 20)", f -> f.exists(summary, i -> i.gt(amount, new BigDecimal("20")))),
                new Case("not " + there + "x.total > 20)",
                        f -> f.notExists(summary, i -> i.gt(amount, new BigDecimal("20")))),
                new Case(there + "x.placed_at is not null)", f -> f.exists(summary, i -> i.isNotNull(placed))),
                new Case("not " + there + "x.placed_at is not null)",
                        f -> f.notExists(summary, i -> i.isNotNull(placed))));
        for (var join : List.of(COPY, ABSENT)) {
            assertCases(db, join, cases);
            assertCases(db, join, besideAChild(cases));
        }
    }

    @TckTest
    void ac_exe_36_a_join_filter_keeps_its_refusals_and_blanks_the_copy(TckDatabase db) throws SQLException {
        var copyId = ColumnField.of(Row.class, COPY.root(), "id", Long.class);
        UnaryOperator<Filters<Row>> onReferrer = f -> f.gt(REF_NAME, "Customer 0100");
        UnaryOperator<Filters<Row>> onCopy = f -> f.gt(copyId, 1000L);
        UnaryOperator<Filters<Row>> path = f -> f.not(n -> n.exists(REFERRER));
        UnaryOperator<Filters<Row>> nested = f -> f.notExists(ITEMS, i -> INNER_NAMED.apply(i.gte(QUANTITY, 5)));

        // An INNER to-one below the filtered copy restricts the sub-query alone, so it drops no blanked row.
        assertQueries(db, Map.of(builder(SelectSet.of(ID), IDS, nested, COPY).joinFilter(COPY.root(), onCopy)
                .orderBy(ID.asc()).build(), from("left", "c.id = o.id and c.id > 1000") + " and not " + ITEM
                + "i.quantity >= 5 and " + REF + "))"));

        var inner = builder(SelectSet.of(ID), IDS, nested, COPY).joinFilter(REFERRER, onReferrer).orderBy(ID.asc())
                .build();
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, x -> List.<ThrowingCallable>of(
                () -> builder(SelectSet.of(ID), IDS, path, COPY).joinFilter(REFERRER, onReferrer).build(),
                () -> builder(SelectSet.of(ID), IDS, path, COPY).joinFilter(COPY.root(), onCopy).build(),
                // The INNER path is another key of the filtered LEFT join, as it is inside an or (D-194).
                () -> x.list(inner, Limit.unlimited())).forEach(refused -> assertThatThrownBy(refused)
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1912)))));
        assertThat(sql).isEmpty();
    }

    /** {@code cases}, each ANDed with a term on a child, so that the statement renders a semi-join. */
    private static List<Case> besideAChild(List<Case> cases) {
        return cases.stream().map(c -> new Case(ITEM + "i.quantity >= 5) and " + c.condition(),
                f -> c.where().apply(f.gte(QUANTITY, 5)))).toList();
    }

    private static void assertCases(TckDatabase db, EntityJoin<?, ?> join, List<Case> cases) throws SQLException {
        assertCases(db, List.of(join), cases, from(join));
    }

    /** Lists each case over {@code joins} and compares its ids with those of {@code from} and its condition. */
    private static void assertCases(TckDatabase db, List<EntityJoin<?, ?>> joins, List<Case> cases, String from)
            throws SQLException {
        var queries = new LinkedHashMap<ModelQuery<OrderEntity, Long, Row>, String>();
        cases.forEach(c -> queries.put(query(c.where(), joins.toArray(EntityJoin<?, ?>[]::new)),
                from + " and " + c.condition()));
        assertQueries(db, queries);
    }

    /** Lists each query in one statement and compares its rows with those of its native SQL, by id. */
    private static void assertQueries(TckDatabase db, Map<ModelQuery<OrderEntity, Long, Row>, String> queries)
            throws SQLException {
        var actual = new ArrayList<List<String>>();
        List<String> statements = SqlSnapshots.capture(db, ds -> withExecutor(ds, x -> queries.keySet().forEach(q ->
                actual.add(x.list(q, Limit.unlimited()).stream()
                        .map(row -> SourceJoinExecutionTest.text(row.id(), row.name())).toList()))));
        assertThat(statements).hasSameSizeAs(queries.keySet());
        int at = 0;
        boolean any = false;
        for (String sql : queries.values()) {
            List<String> expected = SourceJoinExecutionTest.rows(db, sql + " order by o.id");
            assertThat(actual.get(at)).as("%s%n%s", sql, statements.get(at)).containsExactlyElementsOf(expected);
            any |= !expected.isEmpty();
            at++;
        }
        assertThat(any).as("some rows to compare").isTrue();
    }

    // ---- Every other route returns list's rows.

    @TckTest
    void ac_exe_35_every_read_returns_the_rows_a_plain_join_does(TckDatabase db) throws SQLException {
        assertEveryRead(db, new Case("(" + ITEM + "i.quantity >= 8) or r.name is null)",
                f -> f.or(a -> a.gte(QUANTITY, 8), b -> b.isNull(REF_NAME))));
    }

    @TckTest
    void ac_exe_36_every_read_returns_the_rows_of_an_exists_below_an_entity_join(TckDatabase db) throws SQLException {
        assertEveryRead(db, PATH);
        assertEveryRead(db, besideAChild(List.of(PATH)).get(0));
    }

    @TckTest
    void ac_exe_36_every_read_returns_the_rows_of_a_nested_sub_query_s_inner_to_one(TckDatabase db)
            throws SQLException {
        assertEveryRead(db, NESTED);
        assertEveryRead(db, besideAChild(List.of(NESTED)).get(0));
    }

    @TckTest
    void ac_flt_50_every_read_returns_the_rows_of_a_lifted_right_path(TckDatabase db) throws SQLException {
        var id = ColumnField.of(Row.class, TableField.join(ORDERS, "referrer", RIGHT), "id", Long.class);
        var customer = ColumnField.of(CustomerEntity.class, TableField.root(CustomerEntity.class), "id", Long.class);
        var lifted = new Case("not exists (select 1 from customers x where x.id = o.referrer_id "
                + "and x.name > 'Customer 0100')", f -> f.notExists(SubSelect.of(CUSTOMER_NAME).where(
                        s -> s.gt(CUSTOMER_NAME, "Customer 0100")),
                        (s, outer) -> s.compare(customer, Op.EQ, outer.column(id))));
        assertEveryRead(db, lifted);
        assertEveryRead(db, besideAChild(List.of(lifted)).get(0));
    }

    @TckTest
    void ac_flt_50_every_read_returns_the_rows_of_an_exists_nested_on_its_path(TckDatabase db) throws SQLException {
        var order = TableField.<OrderItemEntity, OrderEntity>join(ITEMS, "order", INNER);
        var amount = ColumnField.of(Row.class, order, "summary.amount", BigDecimal.class);
        var own = TableField.<OrderEntity, OrderSummary>join(ORDERS, "summary", INNER);
        var ownAmount = ColumnField.of(Row.class, own, "amount", BigDecimal.class);
        var above = new BigDecimal("50");
        // The item's order is joined LEFT in the nested or, and the embeddable's path joins no table.
        var nested = new Case("not " + ITEM + "i.quantity >= 5 and (i.quantity >= 9 or o.total <= 50)) "
                + "and (o.total > 20)", f -> f.notExists(ITEMS, i -> i.gte(QUANTITY, 5).exists(ITEMS,
                        j -> j.or(a -> a.gte(QUANTITY, 9), b -> b.lte(amount, above))))
                        .exists(own, i -> i.exists(own, j -> j.gt(ownAmount, new BigDecimal("20")))));
        assertEveryRead(db, nested);
        assertEveryRead(db, besideAChild(List.of(nested)).get(0));
    }

    private static void assertEveryRead(TckDatabase db, Case c) throws SQLException {
        UnaryOperator<Filters<Row>> where = c.where();
        for (var join : List.of(COPY, INNER_COPY, ABSENT)) {
            List<Long> ids = ids(db, from(join) + " and " + c.condition());
            var plain = query(where, join);
            var keyFirst = builder(SelectSet.of(ID), IDS, where, join).orderBy(ID.asc())
                    .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0L)).build();
            var keyset = builder(SelectSet.of(ID), IDS, where, join).orderBy(ID.asc()).keyset().build();
            // Rows without the to-one, which the loss dropped, and rows without a match, which the filter drops.
            assertThat(ids).hasSizeBetween(2 * PAGE, 40);

            withExecutor(db, x -> {
                assertThat(x.count(plain)).isEqualTo(ids.size());
                for (var query : List.of(plain, keyFirst)) {
                    for (var mode : EnumSet.complementOf(EnumSet.of(CountMode.ONLY_COUNT))) {
                        assertThat(offsetPages(x, query, mode, ids.size())).as("%s %s", join, mode).isEqualTo(ids);
                    }
                    assertThat(x.page(query, PageSpec.of(0, PAGE), CountMode.ONLY_COUNT).total())
                            .hasValue(ids.size());
                }
                assertThat(keysetPages(x, keyset, true)).as("%s forward", join).isEqualTo(ids);
                assertThat(keysetPages(x, keyset, false)).as("%s backward", join).isEqualTo(ids);
                for (var query : List.of(plain, keyFirst, keyset)) {
                    var exported = new ArrayList<Long>();
                    x.export(query, ExportOptions.of(PAGE), page -> page, row -> exported.add(row.id()));
                    assertThat(exported).as("%s export", join).isEqualTo(ids);
                }
                x.stream(plain, Limit.unlimited(), rows -> assertThat(rows.map(Row::id).toList()).isEqualTo(ids));
                assertThat(x.first(plain)).map(Row::id).contains(ids.get(0));
                var all = LongStream.rangeClosed(990, 1030).boxed().toList();
                assertThat(List.copyOf(x.byKeys(plain, all).keySet())).containsExactlyInAnyOrderElementsOf(ids);
                for (long id : all) {
                    assertThat(x.one(plain, id)).as("%s %s", join, id).map(Row::id)
                            .isEqualTo(ids.contains(id) ? Optional.of(id) : Optional.empty());
                }
                long last = ids.get(ids.size() - 1);
                assertThat(x.one(query(f -> where.apply(f.eq(ID, last)), join))).map(Row::id).contains(last);
            });
        }
    }

    @TckTest
    void ac_exe_35_the_to_one_join_changes_no_count_form(TckDatabase db) throws SQLException {
        // The same query with a root column in the or, whose statement joins the copy alone.
        var without = query(f -> f.or(a -> a.gte(QUANTITY, 8), b -> b.isNull(REFERRER_ID)), COPY);
        var with = query(f -> f.or(a -> a.gte(QUANTITY, 8), b -> b.isNull(REF_NAME)), COPY);
        var inner = query(f -> f.compare(PRODUCT, Op.GT, INNER_REF_NAME), COPY);
        String from = from("left", "c.id = o.id") + " and ";
        List<Long> expected = List.of((long) ids(db, from + "(" + ITEM + "i.quantity >= 8) or r.name is null)").size(),
                (long) ids(db, from + ITEM + "i.product_code > r.name)").size());

        var counts = new ArrayList<Long>();
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, x -> {
            for (var query : List.of(without, with, inner)) {
                counts.add(x.count(query));
                assertThat(x.page(query, PageSpec.of(0, PAGE), CountMode.INLINE_COUNT).total())
                        .hasValue(counts.get(counts.size() - 1));
            }
        }));

        // Every referrer_id of the fixture has its customer, so the first two queries choose the same rows.
        assertThat(counts).containsExactly(expected.get(0), expected.get(0), expected.get(1));
        assertThat(expected).doesNotContain(0L);
        assertThat(sql).hasSize(6).allSatisfy(s -> assertThat(s).contains("exists").doesNotContain("distinct"));
        for (int i = 0; i < sql.size(); i += 2) {
            // COUNT's statement, then the page's, whose window counts the same rows in one statement.
            assertThat(sql.get(i)).startsWith("select count(*) from orders ");
            assertThat(sql.get(i + 1)).contains("count(1) over()");
            assertThat(sql.get(i).split("join customers", -1)).hasSize(i == 0 ? 1 : 2);
        }
    }

    @TckTest
    void ac_exe_35_a_grouped_query_sums_and_counts_each_root_once(TckDatabase db) throws SQLException {
        assertGrouped(db, new Case("(" + ITEM + "i.quantity >= 8) or r.name is null)",
                f -> f.or(a -> a.gte(QUANTITY, 8), b -> b.isNull(REF_NAME))));
    }

    @TckTest
    void ac_exe_36_a_grouped_query_sums_and_counts_each_root_once(TckDatabase db) throws SQLException {
        for (var c : List.of(PATH, NESTED)) {
            assertGrouped(db, c);
            assertGrouped(db, besideAChild(List.of(c)).get(0));
        }
    }

    private static void assertGrouped(TckDatabase db, Case c) throws SQLException {
        var sum = Agg.sum(ID);
        for (var join : List.of(COPY, INNER_COPY)) {
            var copies = Agg.<Row>count(join.root());
            var grouped = ModelQuery.builder(ORDERS, row -> new Row(row.get(sum), row.get(STATUS) + row.get(copies)))
                    .select(SelectSet.of(STATUS, sum, copies)).joinEntity(join).groupBy(STATUS)
                    .orderBy(STATUS.asc())
                    .where(f -> c.where().apply(f.gte(ID, 990L).lte(ID, 1030L))).build();
            var rows = new ArrayList<String>();
            withExecutor(db, x -> {
                x.list(grouped, Limit.unlimited())
                        .forEach(row -> rows.add(SourceJoinExecutionTest.text(row.id(), row.name())));
                assertThat(x.count(grouped)).isEqualTo(rows.size());
                for (var mode : List.of(CountMode.COUNT, CountMode.INLINE_COUNT)) {
                    assertThat(x.page(grouped, PageSpec.of(0, 1), mode).total()).as("%s", mode).hasValue(rows.size());
                }
            });
            String from = from(join) + " and " + c.condition();
            List<String> expected = SourceJoinExecutionTest.rows(db, from.replace("o.id, null as name",
                    "sum(o.id), concat(o.status, count(c.id))") + " group by o.status order by o.status");
            assertThat(rows).hasSizeGreaterThan(1).containsExactlyElementsOf(expected);
        }
    }

    @TckTest
    void ac_exe_35_a_locked_read_with_an_entity_join_is_still_refused(TckDatabase db) {
        // The entity join is on the statement whatever the filter reads, so its to-one adds no new refusal (R-EXE-14).
        var without = query(f -> f.or(a -> a.gte(QUANTITY, 8), b -> b.isNull(REFERRER_ID)), COPY);
        var with = query(f -> f.or(a -> a.gte(QUANTITY, 8), b -> b.isNull(REF_NAME)), COPY);
        List<String> sql = SqlSnapshots.capture(db, ds -> {
            try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
                sf.inTransaction(em -> {
                    var x = ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults());
                    for (var query : List.of(without, with)) {
                        var locked = query.withLock(RowLock.exclusive());
                        for (ThrowingCallable read : List.<ThrowingCallable>of(() -> x.list(locked, Limit.unlimited()),
                                () -> x.first(locked), () -> x.one(locked, 993L),
                                () -> x.byKeys(locked, List.of(993L)))) {
                            assertThatThrownBy(read).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ2211))
                                    .hasMessageContaining("statement has a join");
                        }
                    }
                });
            }
        });
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_exe_35_a_write_reads_no_column_below_an_entity_join(TckDatabase db) {
        UnaryOperator<Filters<Row>> where = f -> f.or(a -> a.gte(QUANTITY, 8), b -> b.isNull(REF_NAME));
        var delete = ModelDelete.builder(ORDERS).primaryKey(PrimaryKey.of(ID)).where(where).build();
        var update = ModelUpdate.builder(ORDERS).primaryKey(PrimaryKey.of(ID)).set(STATUS, "PAID").where(where).build();
        var archive = TableField.root(OrderArchiveEntity.class);
        var archiveId = ColumnField.of(Row.class, archive, "id", Long.class);
        var insert = ModelInsert.select(InsertColumns.<Row, OrderArchiveEntity>of(archive)
                .addKey(archiveId, Row::id), ORDERS).map(archiveId, ID).where(where).build();
        List<String> sql = SqlSnapshots.capture(db, ds -> {
            try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
                sf.inTransaction(em -> {
                    var x = ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults());
                    var archives = ModelQueryExecutor.create(em, OrderArchiveEntity.class, ModelQueryConfig.defaults());
                    for (ThrowingCallable write : List.<ThrowingCallable>of(() -> x.delete(delete),
                            () -> x.update(update), () -> archives.insert(insert))) {
                        assertThatThrownBy(write).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1003));
                    }
                });
            }
        });
        assertThat(sql).isEmpty();
    }

    // ---- A correlated child holds an entity join of its own.

    @TckTest
    void ac_exe_35_a_correlated_child_keeps_a_null_to_one_below_its_entity_join(TckDatabase db) throws SQLException {
        String children = "select p.id as parent, o.id as child from orders p join orders o "
                + "on o.customer_id = p.customer_id left join orders c on c.id = o.id "
                + "left join customers r on r.id = c.referrer_id where p.id between 990 and 1030 and ";
        String order = " order by p.id, o.id";
        // A child's filters take columns of its own root (MQ1003), so a custom predicate reads its entity join.
        UnaryOperator<Filters<OrderCopy>> noReferrer = f -> f.add((ctx, cb) -> cb.isNull(CHILD_REF_NAME.path(ctx)));
        UnaryOperator<Filters<OrderCopy>> toMany = f -> f.or(a -> a.gte(CHILD_QUANTITY, 8), noReferrer);
        UnaryOperator<Filters<OrderCopy>> onRoot = f -> f.or(a -> a.gt(QOrderCopy.ID, 3000L), noReferrer);
        String toManySql = children + "(" + ITEM + "i.quantity >= 8) or r.name is null)" + order;
        String onRootSql = children + "(o.id > 3000 or r.name is null)" + order;

        // In the correlation, which a semi-join takes when it joins a collection, and in the child's own where.
        assertChildren(db, peers(toMany, q -> q.unbounded()), toManySql);
        assertChildren(db, peers(f -> f, q -> q.unbounded().where(toMany)), toManySql);
        assertChildren(db, peers(f -> f, q -> q.unbounded().where(onRoot)), onRootSql);
        // With no collection the correlation is no semi-join, but the reference's sub-select renders it as one.
        assertChildren(db, peers(onRoot, q -> q.unbounded()), onRootSql);
        // Ranked in the statement the to-one join is made on.
        assertChildren(db, peers(toMany, q -> q.firstPerParent(2)), ranked(toManySql.replace(order, "")));
    }

    @TckTest
    void ac_exe_36_a_correlated_child_s_nested_sub_query_reads_an_inner_to_one(TckDatabase db) throws SQLException {
        String children = "select p.id as parent, o.id as child from orders p join orders o "
                + "on o.customer_id = p.customer_id left join orders c on c.id = o.id "
                + "where p.id between 990 and 1030 and ";
        String order = " order by p.id, o.id";
        var path = TableField.join(QOrderCopy.COPY.root(), "referrer", INNER);
        var name = ColumnField.of(OrderCopy.class, path, "name", String.class);
        UnaryOperator<Filters<OrderCopy>> nested = f -> f.or(a -> a.gt(QOrderCopy.ID, 3000L), b -> b.notExists(ITEMS,
                i -> i.gte(CHILD_QUANTITY, 5).add((ctx, cb) -> cb.isNotNull(name.path(ctx)))));
        String nestedSql = "(o.id > 3000 or not " + ITEM + "i.quantity >= 5 and " + REF + ")))";
        // Beside a term on a collection, which makes the correlation or the where a semi-join.
        UnaryOperator<Filters<OrderCopy>> toMany = f -> nested.apply(f.gte(CHILD_QUANTITY, 5));
        String toManySql = ITEM + "i.quantity >= 5) and " + nestedSql;

        for (var term : List.of(nested, toMany)) {
            String sql = children + (term == nested ? nestedSql : toManySql);
            assertChildren(db, peers(term, q -> q.unbounded()), sql + order);
            assertChildren(db, peers(f -> f, q -> q.unbounded().where(term)), sql + order);
            assertChildren(db, peers(term, q -> q.firstPerParent(2)), ranked(sql));
            assertChildren(db, peers(f -> f, q -> q.firstPerParent(2).where(term)), ranked(sql));
        }
        // A path of its own below the entity join: the child's where takes one, its correlation reads its own root.
        UnaryOperator<Filters<OrderCopy>> exists = f -> f.or(a -> a.gt(QOrderCopy.ID, 3000L),
                b -> b.not(n -> n.exists(path)));
        for (var term : List.of(exists, (UnaryOperator<Filters<OrderCopy>>) f -> exists.apply(
                f.gte(CHILD_QUANTITY, 5)))) {
            String sql = children + (term == exists ? "" : ITEM + "i.quantity >= 5) and ") + "(o.id > 3000 or not "
                    + REF + "))";
            assertChildren(db, peers(f -> f, q -> q.unbounded().where(term)), sql + order);
            assertChildren(db, peers(f -> f, q -> q.firstPerParent(2).where(term)), ranked(sql));
        }
        assertThatThrownBy(() -> peers(exists, q -> q.unbounded())).isInstanceOfSatisfying(
                ModelQueryDefinitionException.class, e -> assertThat(e.code()).isEqualTo(MqCode.MQ1003));
    }

    /** The first two children of each parent of {@code sql}, by id. */
    private static String ranked(String sql) {
        return "select parent, child from (select parent, child, row_number() over (partition by parent "
                + "order by child) as n from (" + sql + ") k) ranked where n <= 2 order by parent, child";
    }

    private static FetchPlan<OrderCopyPeers> peers(UnaryOperator<Filters<OrderCopy>> correlation,
            UnaryOperator<ChildQuery<OrderCopy>> query) {
        return FetchPlan.of(QOrderCopyPeers.ALL).child(QOrderCopyPeers.PEERS, FetchPlan.of(QOrderCopy.ALL),
                (f, outer) -> correlation.apply(f.compare(CHILD_CUSTOMER, Op.EQ, outer.column(PARENT_CUSTOMER))),
                q -> query.apply(q.orderBy(QOrderCopy.ID.asc())));
    }

    /** Loads the children in rounds, and by each per-parent reference, and compares them with native SQL's. */
    private static void assertChildren(TckDatabase db, FetchPlan<OrderCopyPeers> plan, String sql)
            throws SQLException {
        List<String> expected = SourceJoinExecutionTest.rows(db, sql);
        assertThat(expected).hasSizeGreaterThan(41);
        var query = QOrderCopyPeers.query().where(f -> f.between(QOrderCopyPeers.ID, 990L, 1030L))
                .orderBy(QOrderCopyPeers.ID.asc()).fetch(plan).build();
        withExecutor(db, x -> {
            for (var executor : List.of(x, DifferentialHooks.reference(x,
                    DifferentialHooks.Reference.CORRELATED_CHILD), DifferentialHooks.reference(x,
                    DifferentialHooks.Reference.CORRELATED_CHILD, DifferentialHooks.Reference.FIRST_PER_PARENT))) {
                assertThat(executor.list(query, Limit.unlimited()).stream().flatMap(parent -> parent.peers().stream()
                        .map(peer -> SourceJoinExecutionTest.text(parent.id(), peer.id()))).toList())
                        .as(executor == x ? "rounds" : "reference").containsExactlyElementsOf(expected);
            }
        });
    }

    /** Every offset page's ids in turn, each page but the last full, the total {@code total} where the mode has one. */
    private static List<Long> offsetPages(ModelQueryExecutor<OrderEntity> x, ModelQuery<OrderEntity, Long, Row> query,
            CountMode mode, int total) {
        var ids = new ArrayList<Long>();
        for (int number = 0; number * PAGE < total; number++) {
            var page = x.page(query, PageSpec.of(number, PAGE), mode);
            assertThat(page.content()).hasSize(Math.min(PAGE, total - number * PAGE));
            if (mode == CountMode.COUNT || mode == CountMode.INLINE_COUNT) {
                assertThat(page.total()).as("%s", mode).hasValue(total);
            }
            page.content().forEach(row -> ids.add(row.id()));
        }
        assertThat(x.page(query, PageSpec.ofOffset(total, PAGE), mode).content()).isEmpty();
        return ids;
    }

    /** The ids of a keyset walk from the first page on, or from the last page back, in the query's order. */
    private static List<Long> keysetPages(ModelQueryExecutor<OrderEntity> x, ModelQuery<OrderEntity, Long, Row> query,
            boolean forward) {
        var ids = new ArrayList<Long>();
        Optional<KeysetSpec> next = Optional.of(forward ? KeysetSpec.first(PAGE) : KeysetSpec.last(PAGE));
        while (next.isPresent()) {
            var page = x.page(query, next.get());
            ids.addAll(forward ? ids.size() : 0, page.content().stream().map(Row::id).toList());
            next = forward ? page.nextCursor().map(cursor -> KeysetSpec.after(cursor, PAGE))
                    : page.previousCursor().map(cursor -> KeysetSpec.before(cursor, PAGE));
        }
        return ids;
    }

    private static List<Long> ids(TckDatabase db, String sql) throws SQLException {
        return SourceJoinExecutionTest.rows(db, sql + " order by o.id").stream()
                .map(row -> Long.valueOf(row.substring(0, row.indexOf('|')))).toList();
    }

    private static void withExecutor(TckDatabase db, Consumer<ModelQueryExecutor<OrderEntity>> work) {
        withExecutor(JoinTestSupport.dataSource(db), work);
    }

    private static void withExecutor(DataSource ds, Consumer<ModelQueryExecutor<OrderEntity>> work) {
        try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
            // stream needs a transaction on PostgreSQL.
            sf.inTransaction(em -> work.accept(
                    ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults())));
        }
    }

    /** The orders with {@code join}, one of the three copies, as {@code c}. */
    private static String from(EntityJoin<?, ?> join) {
        return from(join == INNER_COPY ? "" : "left", join == ABSENT ? "c.id = o.referrer_id" : "c.id = o.id");
    }

    /** The orders with {@code c} joined {@code kind} on {@code on}, and {@code c}'s referrer {@code r}. */
    private static String from(String kind, String on) {
        return "select o.id, null as name from orders o " + kind + " join orders c on " + on
                + " left join customers r on r.id = c.referrer_id where o.id between 990 and 1030";
    }

    private static ModelQuery<OrderEntity, Long, Row> query(UnaryOperator<Filters<Row>> where,
            EntityJoin<?, ?>... joins) {
        return builder(SelectSet.of(ID), IDS, where, joins).orderBy(ID.asc()).build();
    }

    @SuppressWarnings("unchecked")
    private static ModelQuery.Builder<OrderEntity, Long, Row> builder(SelectSet<Row> select,
            RowMapper<Row> mapper, UnaryOperator<Filters<Row>> where, EntityJoin<?, ?>... joins) {
        var builder = ModelQuery.builder(ORDERS, mapper).select(select).primaryKey(PrimaryKey.of(ID));
        for (EntityJoin<?, ?> join : joins) {
            builder = builder.joinEntity((EntityJoin<Row, ?>) join);
        }
        return builder.where(f -> where.apply(f.gte(ID, 990L).lte(ID, 1030L)));
    }

    /** Lists {@code query} in one statement, a semi-join, and compares its rows with those of the native SQL, by id. */
    private static List<String> assertRows(TckDatabase db, ModelQuery<OrderEntity, Long, Row> query, String sql)
            throws SQLException {
        var rows = new ArrayList<String>();
        assertThat(list(db, query, rows)).containsPattern("exists ?\\(select 1 from orders ");
        assertThat(rows).containsExactlyElementsOf(SourceJoinExecutionTest.rows(db, sql + " order by o.id"));
        return rows;
    }

    private static String list(TckDatabase db, ModelQuery<OrderEntity, Long, Row> query, List<String> rows) {
        List<String> statements = SqlSnapshots.capture(db, ds -> {
            try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
                sf.inSession(em -> ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults())
                        .list(query, Limit.unlimited())
                        .forEach(row -> rows.add(SourceJoinExecutionTest.text(row.id(), row.name()))));
            }
        });
        assertThat(statements).hasSize(1);
        return statements.get(0);
    }
}
