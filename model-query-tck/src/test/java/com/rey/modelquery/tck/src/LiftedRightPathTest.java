package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Correlated;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.LikeMode;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderField;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.Outer;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.CountJoins;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.col.OrderSummary;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.LongStream;
import javax.sql.DataSource;
import org.assertj.core.api.Assertions;
import org.assertj.core.api.SoftAssertions;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;

/**
 * A path a sub-query lifts restricts the enclosing statement no more than native SQL's reference to it does
 * (R-FLT-27, D-406): a {@code RIGHT} step is a {@code LEFT} join, unless the statement's own reads make it. Every
 * expectation is native SQL, over every row: a filter on the root would hide a row that a {@code RIGHT} join adds,
 * whose root is NULL.
 */
class LiftedRightPathTest {

    private static final TableField<OrderEntity, OrderEntity> ORDERS = TableField.root(OrderEntity.class);
    private static final TableField<OrderEntity, OrderItemEntity> ITEMS = TableField.join(ORDERS, "items", INNER);
    private static final OrderedColumnField<Object, OrderEntity, Long> ID =
            ColumnField.of(Object.class, ORDERS, "id", Long.class).named("id");
    private static final ColumnField<Object, OrderEntity, Long> REFERRER_ID =
            ColumnField.of(Object.class, ORDERS, "referrerId", Long.class);
    private static final ColumnField<Object, OrderItemEntity, Integer> QUANTITY =
            ColumnField.of(Object.class, ITEMS, "quantity", Integer.class);
    private static final TableField<OrderEntity, CustomerEntity> REFERRER = TableField.join(ORDERS, "referrer", RIGHT);

    /** The order itself again, and the order whose id is its referrer's, absent for the two thirds without one. */
    private static final EntityJoin<Object, OrderEntity> COPY =
            EntityJoin.of("copy", OrderEntity.class, JoinKind.LEFT, List.of(EntityJoin.on(ID, "id")));
    private static final EntityJoin<Object, OrderEntity> ABSENT =
            EntityJoin.of("copy", OrderEntity.class, JoinKind.LEFT, List.of(EntityJoin.on(REFERRER_ID, "id")));

    private static final TableField<CustomerEntity, CustomerEntity> CUSTOMERS = TableField.root(CustomerEntity.class);
    private static final ColumnField<CustomerEntity, CustomerEntity, Long> CUSTOMER_ID =
            ColumnField.of(CustomerEntity.class, CUSTOMERS, "id", Long.class);
    private static final SubSelect<CustomerEntity, Long> SOME =
            SubSelect.of(CUSTOMER_ID).where(s -> s.gt(CUSTOMER_ID, 100L));
    private static final String MATCH = "exists (select 1 from customers x where x.id > 100 and x.id = r.id)";
    private static final String COUNTED = "(select count(*) from customers x where x.id > 100 and x.id = r.id)";
    private static final String ITEM = "exists (select 1 from order_items i where i.order_id = o.id and ";
    private static final String LEFT_JOINED =
            "select o.id from orders o left join customers r on r.id = o.referrer_id";

    private static final int PAGE = 7;

    /** A native condition over {@code o} and {@code r}, and the filter that says it. */
    private record Case(String condition, UnaryOperator<Filters<Object>> where) {}

    private static <M> BiFunction<Filters<CustomerEntity>, Outer<M, CustomerEntity>, Filters<CustomerEntity>> same(
            ColumnField<M, ?, Long> id) {
        return (s, outer) -> s.compare(CUSTOMER_ID, Op.EQ, outer.column(id));
    }

    private static ColumnField<Object, CustomerEntity, Long> id(TableField<?, CustomerEntity> path) {
        return ColumnField.of(Object.class, path, "id", Long.class);
    }

    /** {@code from}'s referrer as a RIGHT join on VIPs alone, which adds a row for every other customer. */
    private static TableField<OrderEntity, CustomerEntity> vip(TableField<OrderEntity, OrderEntity> from) {
        return TableField.<OrderEntity, CustomerEntity>join(from, "referrer", RIGHT).as("vip")
                .on((join, cb) -> cb.isTrue(join.get("vip")));
    }

    /** A lift alone, and inside each group that joins an INNER path LEFT. */
    private static List<Case> cases(ColumnField<Object, ?, Long> lifted) {
        return List.of(new Case(MATCH, f -> f.exists(SOME, same(lifted))),
                new Case("not " + MATCH, f -> f.notExists(SOME, same(lifted))),
                new Case("not " + MATCH, f -> f.not(n -> n.exists(SOME, same(lifted)))),
                new Case("(o.id > 1025 or " + MATCH + ")",
                        f -> f.or(a -> a.gt(ID, 1025L), b -> b.exists(SOME, same(lifted)))));
    }

    @TckTest
    void ac_flt_50_a_lifted_right_path_from_the_root_keeps_and_adds_no_row(TckDatabase db) throws SQLException {
        for (var c : cases(id(REFERRER))) {
            assertRows(db, List.of(ID), c.where(), List.of(ID.asc()), LEFT_JOINED + " where " + c.condition());
        }
    }

    @TckTest
    void ac_flt_50_a_lifted_right_path_keeps_its_on_condition(TckDatabase db) throws SQLException {
        for (var c : cases(id(vip(ORDERS)))) {
            assertRows(db, List.of(ID), c.where(), List.of(ID.asc()),
                    LEFT_JOINED + " and r.vip = true where " + c.condition());
        }
    }

    @TckTest
    void ac_flt_50_a_right_step_of_a_two_level_path_reads_left(TckDatabase db) throws SQLException {
        var root = TableField.root(OrderItemEntity.class);
        var itemId = ColumnField.of(Object.class, root, "id", Long.class);
        for (var steps : List.of(List.of(RIGHT, LEFT), List.of(LEFT, RIGHT), List.of(RIGHT, RIGHT))) {
            var path = TableField.<OrderEntity, CustomerEntity>join(
                    TableField.<OrderItemEntity, OrderEntity>join(root, "order", steps.get(0)), "referrer",
                    steps.get(1));
            for (var c : List.of(new Case(MATCH, f -> f.exists(SOME, same(id(path)))),
                    new Case("not " + MATCH, f -> f.notExists(SOME, same(id(path)))))) {
                var query = ModelQuery.builder(root, row -> (Object) row.get(itemId)).select(SelectSet.of(itemId))
                        .primaryKey(PrimaryKey.of(itemId)).where(c.where()).orderBy(itemId.asc()).build();
                List<String> expected = SourceJoinExecutionTest.rows(db, "select i.id from order_items i "
                        + "left join orders o on o.id = i.order_id left join customers r on r.id = o.referrer_id where "
                        + c.condition() + " order by i.id");
                assertThat(expected).isNotEmpty();
                withExecutor(db, OrderItemEntity.class, x -> {
                    assertThat(x.list(query, Limit.unlimited())).extracting(String::valueOf)
                            .as("%s %s", steps, c.condition()).isEqualTo(expected);
                    assertThat(x.count(query)).isEqualTo(expected.size());
                });
            }
        }
    }

    @TckTest
    void ac_flt_50_a_correlated_column_over_a_lifted_right_path_adds_no_row(TckDatabase db) throws SQLException {
        var count = Correlated.count(Object.class, SOME, same(id(REFERRER)));
        var select = LEFT_JOINED.replace("o.id from", "o.id, " + COUNTED + " from");
        assertRows(db, List.of(ID, count), f -> f, List.of(ID.asc()), select);
        assertRows(db, List.of(ID, count), f -> f.eq(count, 0L), List.of(ID.asc()), select + " where not " + MATCH);
        assertRows(db, List.of(ID), f -> f, List.of(count.asc(), ID.asc()), LEFT_JOINED);
    }

    /** The count names the join a lift made LEFT and makes no second one, whatever the path's declared type. */
    @TckTest
    void ac_flt_50_a_correlated_column_s_or_reads_an_inner_or_right_path_left(TckDatabase db) throws SQLException {
        for (var type : List.of(INNER, RIGHT)) {
            var lifted = id(TableField.join(ORDERS, "referrer", type));
            var exists = Correlated.exists(Object.class, SOME, (s, outer) -> s.or(
                    a -> a.compare(CUSTOMER_ID, Op.EQ, outer.column(lifted)), b -> b.eq(CUSTOMER_ID, 101L)));
            assertRows(db, List.of(ID, exists), f -> f, List.of(ID.asc()), "select o.id, 'true' from orders o");
        }
    }

    /**
     * Every read re-reads a selected value's columns on the built statement, to look for a to-many join or a cursor's:
     * a path the build joined LEFT is that join, whether the statement or a lift made it, and in any order.
     */
    @TckTest
    void ac_flt_50_every_read_joins_a_path_the_build_read_left_once(TckDatabase db) throws SQLException {
        var name = ColumnField.of(Object.class, TableField.join(ORDERS, "referrer", LEFT), "name", String.class);
        var innerName = ColumnField.of(Object.class, TableField.join(ORDERS, "referrer", INNER), "name", String.class);
        var right = id(REFERRER);
        var inner = id(TableField.join(ORDERS, "referrer", INNER));
        var count = Correlated.count(Object.class, SOME, same(right));
        var exists = Correlated.exists(Object.class, SOME, (s, outer) -> s.or(
                a -> a.compare(CUSTOMER_ID, Op.EQ, outer.column(inner)), b -> b.eq(CUSTOMER_ID, 101L)));
        var cased = Expr.cases(Object.class, String.class).when(f -> f.or(a -> a.eq(innerName, "Customer 0001"),
                b -> b.like(innerName, "2", LikeMode.ENDS_WITH)), "known").otherwise("other");
        String known = "case when r.name = 'Customer 0001' or r.name like '%2' then 'known' else 'other' end";
        String from = LEFT_JOINED.substring("select o.id".length());

        var soft = new SoftAssertions();
        assertEveryRead(db, soft, List.of(ID, name, count), "select o.id, r.name, " + COUNTED + from);
        assertEveryRead(db, soft, List.of(ID, count, name), "select o.id, " + COUNTED + ", r.name" + from);
        assertEveryRead(db, soft, List.of(ID, name, exists), "select o.id, r.name, 'true'" + from);
        assertEveryRead(db, soft, List.of(ID, exists, name), "select o.id, 'true', r.name" + from);
        assertEveryRead(db, soft, List.of(ID, count), "select o.id, " + COUNTED + from);
        assertEveryRead(db, soft, List.of(ID, exists), "select o.id, 'true'" + from);
        assertEveryRead(db, soft, List.of(ID, cased), "select o.id, " + known + from);
        assertEveryRead(db, soft, List.of(ID, name, cased), "select o.id, r.name, " + known + from);
        assertEveryRead(db, soft, List.of(ID, cased, name), "select o.id, " + known + ", r.name" + from);
        // A join the build made INNER is still that join.
        assertEveryRead(db, soft, List.of(ID, cased, innerName), "select o.id, " + known + ", r.name"
                + from.replace("left join", "join"));
        soft.assertAll();
    }

    /**
     * An empty {@code in} or {@code notIn} reads no column (R-FLT-02), so the statement has no join for it, and no
     * read of the built statement may add one: a count would lose the rows without a target, or repeat a root.
     */
    @TckTest
    void ac_exe_37_no_read_joins_a_path_the_built_statement_never_read(TckDatabase db) throws SQLException {
        var soft = new SoftAssertions();
        for (var type : List.of(INNER, RIGHT, LEFT)) {
            var referrer = id(TableField.join(ORDERS, "referrer", type));
            var in = Expr.cases(Object.class, String.class).when(f -> f.in(referrer, List.of()), "none")
                    .otherwise("all");
            var notIn = Expr.cases(Object.class, String.class).when(f -> f.notIn(referrer, List.of()), "all")
                    .otherwise("none");
            var lifted = Correlated.exists(Object.class, SOME, (s, outer) -> s.or(
                    a -> a.in(outer.column(referrer), List.of()), b -> b.eq(CUSTOMER_ID, 101L)));
            assertEveryRead(db, soft, List.of(ID, in), "select o.id, 'all' from orders o");
            assertEveryRead(db, soft, List.of(ID, notIn), "select o.id, 'all' from orders o");
            assertEveryRead(db, soft, List.of(ID, lifted), "select o.id, 'true' from orders o");
        }
        soft.assertAll();
    }

    @TckTest
    void ac_exe_37_no_read_joins_a_collection_the_built_statement_never_read(TckDatabase db) throws SQLException {
        var in = Expr.cases(Object.class, String.class).when(f -> f.in(QUANTITY, List.of()), "none").otherwise("all");
        var query = ModelQuery.builder(ORDERS, row -> (Object) row.get(in)).select(SelectSet.of(ID, in))
                .primaryKey(PrimaryKey.of(ID)).build();
        long orders = Long.parseLong(SourceJoinExecutionTest.rows(db, "select count(*) from orders").get(0));
        withExecutor(db, OrderEntity.class, x -> assertThat(x.count(query)).isEqualTo(orders));
        var soft = new SoftAssertions();
        assertEveryRead(db, soft, List.of(ID, in), "select o.id, 'all' from orders o");
        soft.assertAll();
    }

    /**
     * So is a path of two steps, read below a {@code LEFT} first step, when the statement also reads that step INNER:
     * the path is the join the build read it by, not a new one below the INNER step.
     */
    @TckTest
    void ac_flt_50_every_read_joins_a_two_level_path_the_build_read_once(TckDatabase db) throws SQLException {
        var root = TableField.root(OrderItemEntity.class);
        var itemId = ColumnField.of(Object.class, root, "id", Long.class).named("id");
        var order = TableField.<OrderItemEntity, OrderEntity>join(root, "order", INNER);
        var status = ColumnField.of(Object.class, order, "status", String.class);
        var reads = new Reads<>(OrderItemEntity.class, root, itemId, "i.id", 990, 1150);
        String from = " from order_items i join orders o on o.id = i.order_id left join customers r on r.id = "
                + "o.referrer_id";
        String known = "case when r.name = 'Customer 0001' or r.name like '%2' then 'known' else 'other' end";
        String counted = "(select count(*) from customers x where x.id > 100 and (x.id = r.id or x.id = 101))";
        var soft = new SoftAssertions();
        for (var type : List.of(INNER, RIGHT, LEFT)) {
            var referrer = TableField.<OrderEntity, CustomerEntity>join(order, "referrer", type);
            var name = ColumnField.of(Object.class, referrer, "name", String.class);
            var cased = Expr.cases(Object.class, String.class).when(f -> f.or(a -> a.eq(name, "Customer 0001"),
                    b -> b.like(name, "2", LikeMode.ENDS_WITH)), "known").otherwise("other");
            var count = Correlated.count(Object.class, SOME, (s, outer) -> s.or(
                    a -> a.compare(CUSTOMER_ID, Op.EQ, outer.column(id(referrer))), b -> b.eq(CUSTOMER_ID, 101L)));
            UnaryOperator<Filters<Object>> paid = f -> f.eq(status, "PAID");
            UnaryOperator<Filters<Object>> any = f -> f.gt(itemId, 0L);
            reads.assertEvery(db, soft, List.of(itemId, count), paid, "o.status = 'PAID'",
                    "select i.id, " + counted + from);
            reads.assertEvery(db, soft, List.of(itemId, count), any, "i.id > 0", "select i.id, " + counted + from);
            reads.assertEvery(db, soft, List.of(itemId, count, status), any, "i.id > 0",
                    "select i.id, " + counted + ", o.status" + from);
            if (type == RIGHT) {
                continue; // stays RIGHT in the value's own or(...): the smaller table's test reads it
            }
            reads.assertEvery(db, soft, List.of(itemId, cased), paid, "o.status = 'PAID'",
                    "select i.id, " + known + from);
            reads.assertEvery(db, soft, List.of(itemId, cased), any, "i.id > 0", "select i.id, " + known + from);
            reads.assertEvery(db, soft, List.of(itemId, cased, status), any, "i.id > 0",
                    "select i.id, " + known + ", o.status" + from);
        }
        soft.assertAll();
    }

    /** And one of three steps, whose first, or first two, the statement also reads INNER. */
    @TckTest
    void ac_flt_50_every_read_joins_a_three_level_path_the_build_read_once(TckDatabase db) throws SQLException {
        var root = TableField.root(FolderEntity.class);
        var folderId = ColumnField.of(Object.class, root, "id", Long.class).named("id");
        var first = TableField.<FolderEntity, FolderEntity>join(root, "parent", INNER);
        var second = TableField.<FolderEntity, FolderEntity>join(first, "parent", INNER);
        var third = TableField.<FolderEntity, FolderEntity>join(second, "parent", INNER);
        var firstName = ColumnField.of(Object.class, first, "name", String.class);
        var secondName = ColumnField.of(Object.class, second, "name", String.class);
        var thirdName = ColumnField.of(Object.class, third, "name", String.class);
        var cased = Expr.cases(Object.class, String.class).when(f -> f.or(a -> a.eq(thirdName, "node-1"),
                b -> b.eq(thirdName, "node-10")), "top").otherwise("other");
        String select = "select n.id, case when c.name = 'node-1' or c.name = 'node-10' then 'top' else 'other' end "
                + "from folder_nodes n left join folder_nodes a on a.id = n.parent_id left join folder_nodes b on "
                + "b.id = a.parent_id left join folder_nodes c on c.id = b.parent_id";
        var reads = new Reads<>(FolderEntity.class, root, folderId, "n.id", 1, 1005);
        var soft = new SoftAssertions();
        reads.assertEvery(db, soft, List.of(folderId, cased), f -> f, "1 = 1", select);
        reads.assertEvery(db, soft, List.of(folderId, cased), f -> f.like(firstName, "node-", LikeMode.STARTS_WITH),
                "a.name like 'node-%'", select);
        reads.assertEvery(db, soft, List.of(folderId, cased), f -> f.like(secondName, "node-", LikeMode.STARTS_WITH),
                "b.name like 'node-%'", select);
        // A RIGHT second step stays RIGHT in the value's own or(...), below the first step the filter reads INNER.
        var right = ColumnField.of(Object.class, TableField.<FolderEntity, FolderEntity>join(first, "parent", RIGHT),
                "name", String.class);
        var rightCased = Expr.cases(Object.class, String.class).when(f -> f.or(a -> a.eq(right, "node-1"),
                b -> b.eq(right, "node-10")), "top").otherwise("other");
        reads.assertEvery(db, soft, List.of(folderId, rightCased),
                f -> f.like(firstName, "node-", LikeMode.STARTS_WITH), "a.name like 'node-%'",
                "select n.id, case when b.name = 'node-1' or b.name = 'node-10' then 'top' else 'other' end from "
                        + "folder_nodes n join folder_nodes a on a.id = n.parent_id right join folder_nodes b on "
                        + "b.id = a.parent_id");
        soft.assertAll();
    }

    /** An order and its keyset bound read the statement's own INNER step, not the {@code LEFT} one an or(...) read. */
    @TckTest
    void ac_flt_50_a_keyset_bound_reads_the_join_the_statement_orders_by(TckDatabase db) throws SQLException {
        var root = TableField.root(OrderItemEntity.class);
        var itemId = ColumnField.of(Object.class, root, "id", Long.class).named("id");
        var order = TableField.<OrderItemEntity, OrderEntity>join(root, "order", INNER);
        var orderId = ColumnField.of(Object.class, order, "id", Long.class).named("orderId");
        var name = ColumnField.of(Object.class, TableField.<OrderEntity, CustomerEntity>join(order, "referrer", INNER),
                "name", String.class);
        var cased = Expr.cases(Object.class, Integer.class).when(f -> f.or(
                a -> a.like(name, "2", LikeMode.ENDS_WITH), b -> b.like(name, "5", LikeMode.ENDS_WITH)), 1)
                .otherwise(0);
        var query = ModelQuery.builder(root, row -> (Object) SourceJoinExecutionTest.text(row.get(itemId),
                        row.get(cased), row.get(orderId))).select(SelectSet.of(itemId, cased, orderId))
                .primaryKey(PrimaryKey.of(itemId)).where(f -> f.gte(itemId, 990L).lte(itemId, 1050L))
                .orderBy(orderId.desc(), itemId.asc()).keyset().build();
        List<String> expected = SourceJoinExecutionTest.rows(db, "select i.id, case when r.name like '%2' or "
                + "r.name like '%5' then 1 else 0 end, o.id from order_items i join orders o on o.id = i.order_id "
                + "left join customers r on r.id = o.referrer_id where i.id between 990 and 1050 "
                + "order by o.id desc, i.id");
        assertThat(expected).hasSizeGreaterThan(PAGE);
        for (boolean forward : new boolean[] {true, false}) {
            List<String> pages = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderItemEntity.class,
                    x -> assertThat(keysetPages(x, query, forward)).as("forward %s", forward).isEqualTo(expected)));
            // The ids are equal through either join, so only the SQL shows which one a bound reads.
            assertThat(pages).hasSizeGreaterThan(1);
            for (String page : pages.subList(1, pages.size())) {
                // ORDER BY names the selected orderId, the last item, by position when it reads the same join.
                assertThat(page).contains("order by 3");
                var selected = Pattern.compile("end,\\s*(\\w+\\.\\w+)\\s+from ").matcher(page);
                assertThat(selected.find()).as(page).isTrue();
                assertThat(page).containsPattern(Pattern.quote(selected.group(1)) + "\\s*" + (forward ? "<" : ">"));
            }
        }
    }

    /**
     * The statement's own RIGHT join is the one the lift reads, whichever is resolved first: it adds the customers its
     * ON condition refuses, whose id the lift then reads.
     */
    @TckTest
    void ac_flt_50_a_lift_shares_the_statement_s_own_right_join_in_either_order(TckDatabase db) throws SQLException {
        for (boolean belowEntityJoin : new boolean[] {false, true}) {
            var own = id(vip(belowEntityJoin ? COPY.root() : ORDERS));
            var count = Correlated.count(Object.class, SOME, same(own));
            String from = " from orders o " + (belowEntityJoin ? "left join orders c on c.id = o.id " : "")
                    + "right join customers r on r.id = " + (belowEntityJoin ? "c" : "o")
                    + ".referrer_id and r.vip = true";
            UnaryOperator<Filters<Object>> lift = f -> f.notExists(SOME, same(own));
            UnaryOperator<Filters<Object>> read = f -> f.add((ctx, cb) -> cb.gt(own.path(ctx), 50L));

            String both = "select o.id" + from + " where r.id > 50 and not " + MATCH;
            // The correlated column before the path in the selection, and the where in either order.
            assertRows(db, List.of(ID, count, own), f -> f, List.of(), "select o.id, " + COUNTED + ", r.id" + from);
            assertRows(db, List.of(ID), f -> read.apply(lift.apply(f)), List.of(), both);
            assertRows(db, List.of(ID), f -> lift.apply(read.apply(f)), List.of(), both);
            if (belowEntityJoin) {
                // From a nested sub-query, which makes the join on the statement.
                assertRows(db, List.of(ID), f -> read.apply(f.notExists(ITEMS,
                        i -> lift.apply(i.gte(QUANTITY, 5)))), List.of(), "select o.id" + from
                        + " where r.id > 50 and not " + ITEM + "i.quantity >= 5 and not " + MATCH + ")");
                continue;
            }
            assertRows(db, List.of(ID, own, count), f -> f, List.of(), "select o.id, r.id, " + COUNTED + from);
            assertRows(db, List.of(ID), f -> lift.apply(f).or(a -> a.gt(ID, 1000L), read), List.of(),
                    "select o.id" + from + " where (o.id > 1000 or r.id > 50) and not " + MATCH);
            // The where beside the selection and the order.
            assertRows(db, List.of(ID, own), lift, List.of(), "select o.id, r.id" + from + " where not " + MATCH);
            assertRows(db, List.of(ID), lift, List.of(own.asc()), "select o.id" + from + " where not " + MATCH);
            assertRows(db, List.of(ID), f -> f, List.of(count.asc(), own.asc()), "select o.id" + from);
        }
    }

    /** A source's body is a statement of its own; a row its RIGHT join adds has a NULL key. */
    @TckTest
    void ac_flt_50_a_source_body_s_lift_shares_its_own_right_join(TckDatabase db) throws SQLException {
        var own = id(vip(ORDERS));
        var root = TableField.source(Object.class);
        var outerId = ColumnField.over(Object.class, root, ID);
        UnaryOperator<Filters<Object>> lift = f -> f.notExists(SOME, same(own));
        UnaryOperator<Filters<Object>> read = f -> f.add((ctx, cb) -> cb.gt(own.path(ctx), 50L));
        List<String> expected = SourceJoinExecutionTest.rows(db, "select o.id from orders o right join customers r "
                + "on r.id = o.referrer_id and r.vip = true where r.id > 50 and not " + MATCH);
        assertThat(expected).contains("null");
        for (var where : List.<UnaryOperator<Filters<Object>>>of(f -> read.apply(lift.apply(f)),
                f -> lift.apply(read.apply(f)))) {
            var source = SourceQuery.builder(Object.class, ORDERS, SelectSet.of(ID), PrimaryKey.of(ID)).where(where)
                    .build();
            var query = ModelQuery.builder(root, row -> (Object) String.valueOf(row.get(outerId)), source)
                    .select(SelectSet.of(outerId)).build();
            withExecutor(db, Object.class, x -> assertThat(x.list(query, Limit.unlimited()))
                    .extracting(String::valueOf).containsExactlyInAnyOrderElementsOf(expected));
        }
    }

    /** As in a source's body, over a sub-select: a customer the ON condition refuses is a row its RIGHT join adds. */
    @TckTest
    void ac_flt_50_a_sub_select_s_lift_shares_its_own_right_join(TckDatabase db) throws SQLException {
        var own = id(vip(ORDERS));
        var customerId = ColumnField.of(Object.class, CUSTOMERS, "id", Long.class);
        UnaryOperator<Filters<Object>> lift = f -> f.notExists(SOME, same(own));
        UnaryOperator<Filters<Object>> read = f -> f.gt(own, 50L);
        BiFunction<Filters<Object>, Outer<Object, Object>, Filters<Object>> onReferrer =
                (s, outer) -> s.compare(own, Op.EQ, outer.column(customerId));
        String body = " from orders o right join customers r on r.id = o.referrer_id and r.vip = true where not "
                + MATCH + " and r.id = c.id";
        String above = "select c.id from customers c where exists (select 1" + body + " and r.id > 50)";
        String every = "select c.id from customers c where exists (select 1" + body + ")";
        assertCustomers(db, customerId, List.of(customerId),
                f -> f.exists(SubSelect.of(ID).where(s -> read.apply(lift.apply(s))), onReferrer), above);
        assertCustomers(db, customerId, List.of(customerId),
                f -> f.exists(SubSelect.of(ID).where(s -> lift.apply(read.apply(s))), onReferrer), above);
        // Only the correlation reads the path, after the sub-select's filters or before the lift in it.
        assertCustomers(db, customerId, List.of(customerId),
                f -> f.exists(SubSelect.of(ID).where(lift), onReferrer), every);
        assertCustomers(db, customerId, List.of(customerId), f -> f.exists(SubSelect.of(ID),
                (s, outer) -> lift.apply(onReferrer.apply(s, outer))), every);
        assertCustomers(db, customerId, List.of(customerId), f -> f.exists(SubSelect.of(ID),
                (s, outer) -> onReferrer.apply(lift.apply(s), outer)), every);
        // The first row's own order is rendered once.
        var status = ColumnField.of(Object.class, ORDERS, "status", String.class);
        var last = Correlated.first(Object.class, SubSelect.of(status).where(lift), onReferrer, ID.desc());
        assertCustomers(db, customerId, List.of(customerId, last), f -> f,
                "select c.id, (select o.status" + body + " order by o.id desc limit 1) from customers c");
    }

    /**
     * The body of an {@code in(...)} reads as {@code exists(SubSelect, ...)}'s does. A row its RIGHT join adds selects
     * NULL, which makes a plain {@code not} of the {@code in} unknown for every row it doesn't find.
     */
    @TckTest
    void ac_flt_51_an_in_sub_select_s_lift_shares_its_own_right_join_in_either_order(TckDatabase db)
            throws SQLException {
        var own = id(vip(ORDERS));
        var customerId = ColumnField.of(Object.class, CUSTOMERS, "id", Long.class);
        UnaryOperator<Filters<Object>> lift = f -> f.notExists(SOME, same(own));
        for (long above : new long[] {50L, 100L}) {
            UnaryOperator<Filters<Object>> read = f -> f.gt(own, above);
            String in = "c.id in (select o.id from orders o right join customers r on r.id = o.referrer_id "
                    + "and r.vip = true where r.id > " + above + " and not " + MATCH + ")";
            for (var where : List.<UnaryOperator<Filters<Object>>>of(s -> read.apply(lift.apply(s)),
                    s -> lift.apply(read.apply(s)))) {
                var sub = SubSelect.of(ID).where(where);
                assertCustomers(db, customerId, List.of(customerId), f -> f.or(a -> a.eq(customerId, 1L),
                        b -> b.in(customerId, sub)), "select c.id from customers c where c.id = 1 or " + in);
                assertCustomers(db, customerId, List.of(customerId), f -> f.or(a -> a.eq(customerId, 1L),
                        b -> b.not(n -> n.in(customerId, sub))),
                        "select c.id from customers c where c.id = 1 or not " + in);
            }
        }
    }

    /** An insert-select writes the rows its source's list returns, those its RIGHT join adds included. */
    @TckTest
    void ac_flt_51_an_insert_select_s_lift_shares_its_source_s_own_right_join_in_either_order(TckDatabase db)
            throws SQLException {
        var own = id(vip(ORDERS));
        var copies = TableField.root(CopiedOrder.class);
        var orderId = ColumnField.of(CopiedOrder.class, copies, "orderId", Long.class);
        var columns = InsertColumns.<CopiedOrder, CopiedOrder>of(copies).add(orderId, row -> row.orderId);
        UnaryOperator<Filters<Object>> lift = f -> f.notExists(SOME, same(own));
        UnaryOperator<Filters<Object>> read = f -> f.gt(own, 50L);
        UnaryOperator<Filters<Object>> none = f -> f.gt(own, 100L);
        List<String> expected = SourceJoinExecutionTest.rows(db, "select o.id from orders o right join customers r "
                + "on r.id = o.referrer_id and r.vip = true where r.id > 50 and not " + MATCH);
        assertThat(expected).contains("null");
        var schema = new Configuration().addAnnotatedClass(CopiedOrder.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, db.jdbcUrl())
                .setProperty(AvailableSettings.JAKARTA_JDBC_USER, db.username())
                .setProperty(AvailableSettings.JAKARTA_JDBC_PASSWORD, db.password())
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        try (var tables = schema.buildSessionFactory();
                var sf = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db), CopiedOrder.class)) {
            assertThat(tables.isOpen()).isTrue();
            for (var where : List.<UnaryOperator<Filters<Object>>>of(f -> read.apply(lift.apply(f)),
                    f -> lift.apply(read.apply(f)))) {
                var insert = ModelInsert.select(columns, ORDERS).map(orderId, ID).where(where).build();
                sf.inTransaction(em -> {
                    var executor = ModelQueryExecutor.create(em, CopiedOrder.class, ModelQueryConfig.defaults());
                    assertThat(executor.insert(insert)).isEqualTo(expected.size());
                    assertThat(em.createQuery("select c.orderId from CopiedOrder c", Long.class).getResultList())
                            .extracting(String::valueOf).containsExactlyInAnyOrderElementsOf(expected);
                    em.createMutationQuery("delete from CopiedOrder").executeUpdate();
                });
            }
            // Chunked, the key select finds no row either, not one without a key.
            for (var where : List.<UnaryOperator<Filters<Object>>>of(f -> none.apply(lift.apply(f)),
                    f -> lift.apply(none.apply(f)))) {
                var insert = ModelInsert.select(columns, ORDERS).map(orderId, ID).where(where)
                        .chunked(ChunkOptions.size(50)).build();
                sf.inTransaction(em -> assertThat(ModelQueryExecutor.create(em, CopiedOrder.class,
                        ModelQueryConfig.defaults()).insert(insert)).isZero());
            }
        }
    }

    /**
     * The key select of a write finds the rows a list would: by the order, it found one without a key for each customer
     * the RIGHT join adds, which is {@code MQ2201}. The one it keeps is a VIP with items, so some rows are written.
     */
    @TckTest
    void ac_flt_51_a_write_s_key_select_shares_its_own_right_join_in_either_order(TckDatabase db)
            throws SQLException {
        var items = TableField.root(OrderItemEntity.class);
        var itemId = ColumnField.of(Object.class, items, "id", Long.class);
        var quantity = ColumnField.of(Object.class, items, "quantity", Integer.class);
        var own = id(TableField.<OrderEntity, CustomerEntity>join(TableField.<OrderItemEntity, OrderEntity>join(items,
                "order", INNER), "referrer", RIGHT).as("vip").on((join, cb) -> cb.isTrue(join.get("vip"))));
        String joined = " from order_items i join orders o on o.id = i.order_id right join customers r "
                + "on r.id = o.referrer_id and r.vip = true where ";
        long vip = Long.parseLong(SourceJoinExecutionTest.rows(db, "select min(r.id)" + joined
                + "i.id is not null").get(0));
        var others = SubSelect.of(CUSTOMER_ID).where(s -> s.ne(CUSTOMER_ID, vip));
        var soft = new SoftAssertions();
        for (boolean some : new boolean[] {true, false}) {
            long above = some ? vip - 1 : 100L;
            UnaryOperator<Filters<Object>> read = f -> f.gt(own, above);
            UnaryOperator<Filters<Object>> lift = f -> f.notExists(some ? others : SOME, same(own));
            List<String> expected = SourceJoinExecutionTest.rows(db, "select i.id" + joined + "r.id > " + above
                    + " and not " + (some ? "exists (select 1 from customers x where x.id <> " + vip
                            + " and x.id = r.id)" : MATCH));
            assertThat(expected).doesNotContain("null").hasSizeGreaterThanOrEqualTo(some ? 3 : 0);
            List<String> kept = SourceJoinExecutionTest.rows(db, "select i.id from order_items i");
            kept.removeAll(expected);
            for (boolean liftFirst : new boolean[] {true, false}) {
                UnaryOperator<Filters<Object>> where = f -> liftFirst ? read.apply(lift.apply(f))
                        : lift.apply(read.apply(f));
                var update = ModelUpdate.builder(items).primaryKey(PrimaryKey.of(itemId)).set(quantity, 7777)
                        .where(where).chunked(ChunkOptions.size(2)).build();
                // One round: with the customer's last item gone, the RIGHT join of a next one adds a row without a key.
                var delete = ModelDelete.builder(items).primaryKey(PrimaryKey.of(itemId)).where(where)
                        .chunked(ChunkOptions.size(expected.size() + 1)).build();
                String shape = (some ? "some rows" : "no row") + (liftFirst ? ", lift first, " : ", read first, ");
                assertWrites(db, soft, shape + "update", x -> x.update(update),
                        "select i.id from OrderItemEntity i where i.quantity = 7777", expected.size(), expected);
                assertWrites(db, soft, shape + "delete", x -> x.delete(delete), "select i.id from OrderItemEntity i",
                        expected.size(), kept);
            }
        }
        soft.assertAll();
    }

    /** Asserts that {@code write} returns {@code count} and that {@code after} then finds {@code left}; rolls back. */
    private static void assertWrites(TckDatabase db, SoftAssertions soft, String shape,
            ToLongFunction<ModelQueryExecutor<OrderItemEntity>> write, String after, int count, List<String> left) {
        try (var sf = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db), FolderEntity.class)) {
            sf.inSession(em -> {
                em.getTransaction().begin();
                try {
                    soft.check(() -> {
                        assertThat(write.applyAsLong(ModelQueryExecutor.create(em, OrderItemEntity.class,
                                ModelQueryConfig.defaults()))).as(shape).isEqualTo(count);
                        assertThat(em.createQuery(after, Long.class).getResultList()).as(shape)
                                .extracting(String::valueOf).containsExactlyInAnyOrderElementsOf(left);
                    });
                } finally {
                    em.getTransaction().rollback();
                }
            });
        }
    }

    /**
     * An {@code exists} on a path finds the same rows in either order with no join shared: its sub-query keeps only
     * the enclosing row's own, so a row that a RIGHT join adds, where the two could differ, is never one of them.
     */
    @TckTest
    void ac_flt_51_a_path_exists_finds_the_same_rows_whichever_term_comes_first(TckDatabase db) throws SQLException {
        var items = TableField.root(OrderItemEntity.class);
        var itemId = ColumnField.of(Object.class, items, "id", Long.class).named("id");
        EntityJoin<Object, OrderItemEntity> copy = EntityJoin.of("copy", OrderItemEntity.class, JoinKind.LEFT,
                List.of(EntityJoin.on(itemId, "id")));
        for (var from : List.of(items, copy.root())) {
            var order = TableField.<OrderItemEntity, OrderEntity>join(from, "order", INNER);
            var own = id(TableField.<OrderEntity, CustomerEntity>join(order, "referrer", RIGHT).as("vip")
                    .on((join, cb) -> cb.isTrue(join.get("vip"))));
            for (long above : new long[] {50L, 100L}) {
                UnaryOperator<Filters<Object>> liftFirst = f -> f.notExists(SOME, same(own)).gt(own, above);
                UnaryOperator<Filters<Object>> readFirst = f -> f.gt(own, above).notExists(SOME, same(own));
                String found = "exists (select 1 from orders o right join customers r on r.id = o.referrer_id and "
                        + "r.vip = true where o.id = i.order_id and r.id > " + above + " and not " + MATCH + ")";
                assertThat(SourceJoinExecutionTest.rows(db, "select i.id from order_items i where i.id <= 60 and "
                        + found)).hasSize(above == 50L ? 1 : 0);
                for (var terms : List.of(liftFirst, readFirst)) {
                    assertItems(db, copy, itemId, f -> f.exists(order, terms), found);
                    assertItems(db, copy, itemId, f -> f.notExists(order, terms), "not " + found);
                }
            }
        }
    }

    private static void assertItems(TckDatabase db, EntityJoin<Object, OrderItemEntity> copy,
            OrderedColumnField<Object, OrderItemEntity, Long> id, UnaryOperator<Filters<Object>> where,
            String condition) throws SQLException {
        var query = ModelQuery.builder(TableField.root(OrderItemEntity.class), row -> (Object) row.get(id))
                .select(SelectSet.of(id)).primaryKey(PrimaryKey.of(id)).joinEntity(copy)
                .where(f -> where.apply(f.lte(id, 60L))).build();
        List<String> expected = SourceJoinExecutionTest.rows(db,
                "select i.id from order_items i where i.id <= 60 and " + condition);
        withExecutor(db, OrderItemEntity.class, x -> assertThat(x.list(query, Limit.unlimited()))
                .extracting(String::valueOf).as(condition).containsExactlyInAnyOrderElementsOf(expected));
    }

    @SuppressWarnings("unchecked")
    private static void assertCustomers(TckDatabase db, ColumnField<Object, CustomerEntity, Long> id,
            List<SelectField<Object, ?>> select, UnaryOperator<Filters<Object>> where, String sql)
            throws SQLException {
        var query = ModelQuery.builder(CUSTOMERS, row -> (Object) SourceJoinExecutionTest.text(
                        select.stream().map(row::get).toArray()))
                .select(SelectSet.of(select.toArray(SelectField[]::new))).primaryKey(PrimaryKey.of(id)).where(where)
                .build();
        List<String> expected = SourceJoinExecutionTest.rows(db, sql);
        assertThat(expected).isNotEmpty();
        withExecutor(db, CustomerEntity.class, x -> {
            assertThat(x.list(query, Limit.unlimited())).extracting(String::valueOf).as(sql)
                    .containsExactlyInAnyOrderElementsOf(expected);
            assertThat(x.count(query)).as("count of %s", sql).isEqualTo(expected.size());
        });
    }

    @TckTest
    void ac_flt_50_a_correlated_child_s_lifted_right_path(TckDatabase db) throws SQLException {
        var parentReferrer = ColumnField.of(OrderCopyPeers.class, REFERRER, "id", Long.class);
        var childCustomer = ColumnField.of(OrderCopy.class, TableField.join(ORDERS, "customer", LEFT), "id",
                Long.class);
        var plan = FetchPlan.of(QOrderCopyPeers.ALL).child(QOrderCopyPeers.PEERS, FetchPlan.of(QOrderCopy.ALL),
                (f, outer) -> f.compare(childCustomer, Op.EQ, outer.column(parentReferrer)),
                q -> q.unbounded().orderBy(QOrderCopy.ID.asc()));
        var query = QOrderCopyPeers.query().where(f -> f.between(QOrderCopyPeers.ID, 990L, 1030L))
                .orderBy(QOrderCopyPeers.ID.asc()).fetch(plan).build();
        List<String> expected = SourceJoinExecutionTest.rows(db, "select p.id, o.id from orders p "
                + "join orders o on o.customer_id = p.referrer_id where p.id between 990 and 1030 "
                + "order by p.id, o.id");
        assertThat(expected).isNotEmpty();
        withExecutor(db, OrderEntity.class, x -> {
            for (var executor : List.of(x, DifferentialHooks.reference(x,
                    DifferentialHooks.Reference.CORRELATED_CHILD))) {
                var parents = executor.list(query, Limit.unlimited());
                assertThat(parents).hasSize(41);
                assertThat(parents.stream().flatMap(parent -> parent.peers().stream().map(peer ->
                        SourceJoinExecutionTest.text(parent.id(), peer.id()))).toList()).isEqualTo(expected);
            }
        });
    }

    @TckTest
    void ac_flt_50_a_join_filter_on_the_path_a_lift_reads_left_is_refused(TckDatabase db) {
        var filtered = TableField.<OrderEntity, CustomerEntity>join(ORDERS, "referrer", LEFT);
        var query = ModelQuery.builder(ORDERS, row -> (Object) row.get(ID)).select(SelectSet.of(ID, id(filtered)))
                .primaryKey(PrimaryKey.of(ID)).joinFilter(filtered, f -> f.gt(id(filtered), 100L))
                .where(f -> f.notExists(SOME, same(id(REFERRER)))).build();
        withExecutor(db, OrderEntity.class, x -> Assertions.assertThatThrownBy(
                () -> x.list(query, Limit.unlimited())).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1912)));
    }

    /** What an entity join's own column is refused for still lifts below it: a to-one, and an embeddable. */
    @TckTest
    void ac_flt_50_a_path_below_an_entity_join_lifts(TckDatabase db) throws SQLException {
        var summary = TableField.<OrderEntity, OrderSummary>join(COPY.root(), "summary", INNER);
        var amount = ColumnField.of(Object.class, summary, "amount", BigDecimal.class);
        var referredBy = TableField.<OrderSummary, CustomerEntity>join(summary, "referredBy", LEFT);
        var above = new BigDecimal("20");
        for (var join : List.of(COPY, ABSENT)) {
            String from = "select o.id from orders o left join orders c on c.id = o."
                    + (join == COPY ? "id" : "referrer_id") + " left join customers r on r.id = c.referrer_id where ";
            for (var path : List.of(TableField.<OrderEntity, CustomerEntity>join(COPY.root(), "referrer", LEFT),
                    TableField.<OrderEntity, CustomerEntity>join(COPY.root(), "referrer", RIGHT), referredBy)) {
                for (var c : cases(id(path))) {
                    assertRows(db, join, List.of(ID), c.where(), List.of(ID.asc()), from + c.condition());
                }
            }
            for (var c : List.of(new Case("c.total > 20", f -> f.exists(SOME, (s, outer) ->
                            s.gt(outer.column(amount), above))),
                    new Case("(c.total is null or c.total <= 20)", f -> f.notExists(SOME, (s, outer) ->
                            s.gt(outer.column(amount), above))),
                    new Case("(o.id > 1025 or c.total is null)", f -> f.or(a -> a.gt(ID, 1025L), b ->
                            b.exists(SOME, (s, outer) -> s.isNull(outer.column(amount))))))) {
                assertRows(db, join, List.of(ID), c.where(), List.of(ID.asc()), from + c.condition());
            }
        }
    }

    private static void assertRows(TckDatabase db, List<SelectField<Object, ?>> select,
            UnaryOperator<Filters<Object>> where, List<OrderField<Object, ?>> order, String sql) throws SQLException {
        assertRows(db, COPY, select, where, order, sql);
    }

    /** Lists and counts the query, and compares its rows, those with no order included, with {@code sql}'s. */
    @SuppressWarnings("unchecked")
    private static void assertRows(TckDatabase db, EntityJoin<Object, OrderEntity> join,
            List<SelectField<Object, ?>> select, UnaryOperator<Filters<Object>> where,
            List<OrderField<Object, ?>> order, String sql) throws SQLException {
        var query = ModelQuery.builder(ORDERS, row -> (Object) SourceJoinExecutionTest.text(
                        select.stream().map(row::get).toArray()))
                .select(SelectSet.of(select.toArray(SelectField[]::new))).primaryKey(PrimaryKey.of(ID))
                .joinEntity(join).where(where).orderBy(order.toArray(OrderField[]::new)).build();
        List<String> expected = SourceJoinExecutionTest.rows(db, sql);
        assertThat(expected).isNotEmpty();
        assertCountJoins(db, query);
        withExecutor(db, OrderEntity.class, x -> {
            assertThat(x.list(query, Limit.unlimited())).extracting(String::valueOf).as(sql)
                    .containsExactlyInAnyOrderElementsOf(expected);
            assertThat(x.count(query)).as("count of %s", sql).isEqualTo(expected.size());
        });
    }

    /** {@code select}'s rows over every order by every read, and over a few of them by each paged one. */
    private static void assertEveryRead(TckDatabase db, SoftAssertions soft, List<SelectField<Object, ?>> select,
            String sql) throws SQLException {
        new Reads<>(OrderEntity.class, ORDERS, ID, "o.id", 990, 1030)
                .assertEvery(db, soft, select, f -> f, "1 = 1", sql);
    }

    /** The reads of {@code root}, {@code key} its id in native SQL; the paged ones take {@code from} to {@code to}. */
    private record Reads<E>(Class<E> type, TableField<E, E> root, OrderedColumnField<Object, E, Long> id, String key,
            long from, long to) {

        /** {@code sql}'s rows where {@code condition}, which {@code where} says, by every read. */
        @SuppressWarnings("unchecked")
        void assertEvery(TckDatabase db, SoftAssertions soft, List<SelectField<Object, ?>> select,
                UnaryOperator<Filters<Object>> where, String condition, String sql) throws SQLException {
            String whole = sql + " where " + condition;
            List<String> all = SourceJoinExecutionTest.rows(db, whole + " order by " + key);
            String window = whole + " and " + key + " between " + from + " and " + to + " order by " + key;
            List<String> rows = SourceJoinExecutionTest.rows(db, window);
            assertThat(rows).as(window).hasSizeGreaterThan(PAGE);
            Supplier<ModelQuery.Builder<E, Long, Object>> builder = () -> ModelQuery.builder(root,
                            row -> (Object) SourceJoinExecutionTest.text(select.stream().map(row::get).toArray()))
                    .select(SelectSet.of(select.toArray(SelectField[]::new))).primaryKey(PrimaryKey.of(id))
                    .orderBy(id.asc());
            UnaryOperator<Filters<Object>> few = f -> where.apply(f).gte(id, from).lte(id, to);
            var every = builder.get().where(where).build();
            var plain = builder.get().where(few).build();
            var keyFirst = builder.get().where(few).primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0L)).build();
            var keyset = builder.get().where(few).keyset().build();
            assertCountJoins(db, every);
            withExecutor(db, type, x -> {
                soft.assertThat(x.list(every, Limit.unlimited())).as("list of %s", whole).isEqualTo(all);
                soft.assertThat(x.count(every)).as("count of %s", whole).isEqualTo(all.size());
                soft.assertThat(x.count(plain)).as("count of %s", window).isEqualTo(rows.size());
                for (var query : List.of(plain, keyFirst)) {
                    for (var mode : CountMode.values()) {
                        var page = x.page(query, PageSpec.of(1, PAGE), mode);
                        if (mode == CountMode.ONLY_COUNT) {
                            soft.assertThat(page.total()).as("%s of %s", mode, window).hasValue(rows.size());
                            continue;
                        }
                        soft.assertThat(page.content()).as("%s of %s", mode, window)
                                .isEqualTo(rows.subList(PAGE, Math.min(2 * PAGE, rows.size())));
                        if (mode == CountMode.COUNT || mode == CountMode.INLINE_COUNT) {
                            soft.assertThat(page.total()).as("%s of %s", mode, window).hasValue(rows.size());
                        }
                    }
                }
                for (boolean forward : new boolean[] {true, false}) {
                    soft.assertThat(keysetPages(x, keyset, forward)).as("keyset, forward %s, of %s", forward, window)
                            .isEqualTo(rows);
                }
                for (var query : List.of(plain, keyFirst, keyset)) {
                    var exported = new ArrayList<Object>();
                    x.export(query, ExportOptions.of(PAGE), page -> page, exported::add);
                    soft.assertThat(exported).as("export of %s", window).isEqualTo(rows);
                }
                soft.assertThat(List.copyOf(x.byKeys(plain, LongStream.rangeClosed(from, to).boxed().toList())
                        .values())).as("byKeys of %s", window).containsExactlyInAnyOrderElementsOf(rows);
                soft.assertThat(x.first(plain)).as("first of %s", window).contains(rows.get(0));
            });
        }
    }

    /** A keyset walk's rows from the first page on, or from the last page back, in the query's order. */
    private static <E> List<Object> keysetPages(ModelQueryExecutor<E> x, ModelQuery<E, Long, Object> query,
            boolean forward) {
        var rows = new ArrayList<Object>();
        Optional<KeysetSpec> next = Optional.of(forward ? KeysetSpec.first(PAGE) : KeysetSpec.last(PAGE));
        while (next.isPresent()) {
            var page = x.page(query, next.get());
            rows.addAll(forward ? rows.size() : 0, page.content());
            next = forward ? page.nextCursor().map(cursor -> KeysetSpec.after(cursor, PAGE))
                    : page.previousCursor().map(cursor -> KeysetSpec.before(cursor, PAGE));
        }
        return rows;
    }

    /** The count that a treated root would take keeps these joins too, since a treat changes none of them. */
    private static void assertCountJoins(TckDatabase db, ModelQuery<?, ?, ?> query) {
        try (var sf = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db), FolderEntity.class)) {
            CountJoins.assertAsListed(sf, query);
        }
    }

    private static <E> void withExecutor(TckDatabase db, Class<E> root, Consumer<ModelQueryExecutor<E>> work) {
        withExecutor(JoinTestSupport.dataSource(db), root, work);
    }

    private static <E> void withExecutor(DataSource ds, Class<E> root, Consumer<ModelQueryExecutor<E>> work) {
        try (var sf = JoinTestSupport.sessionFactory(ds, FolderEntity.class)) {
            sf.inSession(em -> work.accept(ModelQueryExecutor.create(em, root, ModelQueryConfig.defaults())));
        }
    }

    /** Takes its id from the database, so a source row with no id is written too. */
    @Entity(name = "CopiedOrder")
    @Table(name = "lifted_copies")
    static class CopiedOrder {
        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        Long id;

        @Column(name = "order_id")
        Long orderId;
    }

    /** {@code folder_nodes} with its parent as an association, NULL at a root. */
    @Entity(name = "LinkedFolder")
    @Table(name = "folder_nodes")
    static class FolderEntity {
        @Id
        Long id;

        String name;

        @ManyToOne
        @JoinColumn(name = "parent_id")
        FolderEntity parent;
    }
}
