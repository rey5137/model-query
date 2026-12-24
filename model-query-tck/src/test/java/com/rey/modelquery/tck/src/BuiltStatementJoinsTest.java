package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Correlated;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.col.TreatTestSupport;
import com.rey.modelquery.tck.col.TreatTestSupport.Card;
import com.rey.modelquery.tck.col.TreatTestSupport.CountingRenderer;
import com.rey.modelquery.tck.col.TreatTestSupport.Holder;
import com.rey.modelquery.tck.col.TreatTestSupport.Payment;
import com.rey.modelquery.tck.col.TreatTestSupport.ServingProvider;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.From;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.hibernate.SessionFactory;

/**
 * A read looks at a built statement's joins and adds none (R-EXE-05, D-407), and still finds every to-many join a
 * selected column is read through (R-PAG-13).
 */
class BuiltStatementJoinsTest {

    private static final TableField<OrderEntity, OrderEntity> ORDERS = TableField.root(OrderEntity.class);
    private static final OrderedColumnField<Object, OrderEntity, Long> ID =
            ColumnField.of(Object.class, ORDERS, "id", Long.class).named("id");
    private static final TableField<OrderEntity, OrderItemEntity> ITEMS = TableField.join(ORDERS, "items", INNER);
    private static final ColumnField<Object, OrderItemEntity, Integer> QUANTITY = quantity(ITEMS);
    private static final ColumnField<CustomerEntity, CustomerEntity, Long> CUSTOMER_ID =
            ColumnField.of(CustomerEntity.class, TableField.root(CustomerEntity.class), "id", Long.class);
    private static final EntityJoin<Object, OrderEntity> COPY =
            EntityJoin.of("copy", OrderEntity.class, JoinKind.LEFT, List.of(EntityJoin.on(ID, "id")));

    // ---- a statement keeps the joins it was built with

    @TckTest
    void ac_exe_37_every_read_leaves_the_joins_the_statement_was_built_with(TckDatabase db) {
        var soft = new SoftAssertions();
        // PostgreSQL streams only inside a transaction.
        try (var factory = JoinTestSupport.sessionFactory(db)) {
            factory.inTransaction(em -> {
                var x = ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults());
                for (var type : List.of(INNER, LEFT, RIGHT)) {
                    var referrer = ColumnField.of(Object.class,
                            TableField.<OrderEntity, CustomerEntity>join(ORDERS, "referrer", type), "id", Long.class);
                    var below = ColumnField.of(Object.class, TableField.<OrderEntity, CustomerEntity>join(
                            COPY.root(), "referrer", type), "id", Long.class);
                    assertJoinsKept(x, soft, type + " unread", when(f -> f.in(referrer, List.of())));
                    assertJoinsKept(x, soft, type + " negated", when(f -> f.notIn(referrer, List.of())));
                    assertJoinsKept(x, soft, type + " in an or", when(f -> f.or(a -> a.eq(referrer, 1L),
                            b -> b.eq(referrer, 2L))));
                    assertJoinsKept(x, soft, type + " unread lift", Correlated.exists(Object.class,
                            SubSelect.of(CUSTOMER_ID), (s, outer) -> s.or(a -> a.in(outer.column(referrer), List.of()),
                                    b -> b.eq(CUSTOMER_ID, 101L))));
                    assertJoinsKept(x, soft, type + " lifted", Correlated.count(Object.class, SubSelect.of(CUSTOMER_ID),
                            (s, outer) -> s.compare(CUSTOMER_ID, Op.EQ, outer.column(referrer))));
                    assertJoinsKept(x, soft, type + " unread below an entity join", when(f -> f.in(below, List.of())));
                }
                assertJoinsKept(x, soft, "unread to-many", when(f -> f.in(QUANTITY, List.of())));
            });
        }
        soft.assertAll();
    }

    /** Runs every read of a query selecting {@code value}, and compares each statement's joins with those it had. */
    private static void assertJoinsKept(ModelQueryExecutor<OrderEntity> executor, SoftAssertions soft,
            String shape, SelectField<Object, ?> value) {
        for (var read : reads().entrySet()) {
            // The customizer runs last in every build, so what it sees is what the statement was built with.
            var built = new ArrayList<Built>();
            var base = ModelQuery.builder(ORDERS, row -> (Object) row.get(ID)).select(SelectSet.of(ID, value))
                    .primaryKey(PrimaryKey.of(ID)).joinEntity(COPY).where(f -> f.gte(ID, 990L).lte(ID, 1030L))
                    .orderBy(ID.asc()).customize((spec, joins, query, cb, phase) ->
                            built.add(Built.of(query, COPY.root().resolve(joins))));
            soft.assertThatCode(() -> read.getValue().accept(executor, base)).as("%s: %s", shape, read.getKey())
                    .doesNotThrowAnyException();
            soft.assertThat(built).as("%s builds a statement", read.getKey()).isNotEmpty();
            built.forEach(statement -> soft.assertThat(joins(statement.query(), statement.copy()))
                    .as("%s: %s", shape, read.getKey()).isEqualTo(statement.joins()));
        }
    }

    /** A statement, its entity join, which a provider doesn't list among its root's joins, and the joins it had. */
    private record Built(CriteriaQuery<?> query, From<?, ?> copy, List<String> joins) {
        static Built of(CriteriaQuery<?> query, From<?, ?> copy) {
            return new Built(query, copy, BuiltStatementJoinsTest.joins(query, copy));
        }
    }

    private interface Read {
        void accept(ModelQueryExecutor<OrderEntity> executor, ModelQuery.Builder<OrderEntity, Long, Object> query);
    }

    private static Map<String, Read> reads() {
        var reads = new LinkedHashMap<String, Read>();
        reads.put("list", (x, q) -> x.list(q.build(), Limit.unlimited()));
        reads.put("first", (x, q) -> x.first(q.build()));
        reads.put("one", (x, q) -> x.one(q.where(f -> f.eq(ID, 1000L)).build()));
        reads.put("one by key", (x, q) -> x.one(q.build(), 1000L));
        reads.put("byKeys", (x, q) -> x.byKeys(q.build(), List.of(1000L, 1001L)));
        reads.put("stream", (x, q) -> x.stream(q.build(), Limit.unlimited(), Stream::count));
        reads.put("count", (x, q) -> x.count(q.build()));
        for (var mode : CountMode.values()) {
            reads.put("offset page, " + mode, (x, q) -> x.page(q.build(), PageSpec.of(1, 7), mode));
            reads.put("primary-key-first page, " + mode, (x, q) ->
                    x.page(q.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0L)).build(), PageSpec.of(1, 7), mode));
        }
        reads.put("keyset pages", (x, q) -> {
            var query = q.keyset().build();
            var cursor = x.page(query, KeysetSpec.first(7)).nextCursor().orElseThrow();
            x.page(query, KeysetSpec.after(cursor, 7));
            x.page(query, KeysetSpec.before(cursor, 7));
        });
        reads.put("offset export", (x, q) -> export(x, q.build()));
        reads.put("keyset export", (x, q) -> export(x, q.keyset().build()));
        reads.put("primary-key-first export", (x, q) ->
                export(x, q.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0L)).build()));
        return reads;
    }

    /** Every join below {@code query}'s roots and {@code copy}, by its path and type. */
    private static List<String> joins(CriteriaQuery<?> query, From<?, ?> copy) {
        var joins = new ArrayList<String>();
        joins(copy, "copy", joins);
        query.getRoots().forEach(root -> joins(root, "", joins));
        return joins;
    }

    private static void joins(From<?, ?> from, String path, List<String> into) {
        from.getJoins().forEach(join -> {
            String below = path + "." + join.getAttribute().getName();
            into.add(join.getJoinType() + " " + below);
            joins(join, below, into);
        });
    }

    // ---- MQ2204 over what a statement does read through a to-many join

    @TckTest
    void ac_pag_27_every_paged_read_still_refuses_a_column_read_through_a_to_many_join(TckDatabase db) {
        var left = quantity(TableField.join(ORDERS, "items", LEFT));
        var status = ColumnField.of(Object.class, TableField.<OrderItemEntity, OrderEntity>join(ITEMS, "order", INNER),
                "status", String.class);
        var values = new LinkedHashMap<String, SelectField<Object, ?>>();
        values.put("plain", QUANTITY);
        values.put("through a to-one below it", status);
        values.put("in an expression", Expr.coalesce(QUANTITY, 0));
        values.put("in a CASE", when(f -> f.in(QUANTITY, List.of(1, 2))));
        values.put("as a CASE result", Expr.cases(Object.class, Integer.class)
                .when(f -> f.in(QUANTITY, List.of()), 0).otherwise(QUANTITY));
        values.put("in an or", when(f -> f.or(a -> a.eq(QUANTITY, 1), b -> b.eq(ID, 1L))));
        values.put("in a not", when(f -> f.not(n -> n.eq(QUANTITY, 1))));
        values.put("in an or's LEFT and an empty in", when(f -> f.or(a -> a.in(QUANTITY, List.of()),
                b -> b.in(QUANTITY, List.of(1)))));
        values.put("after an empty in", when(f -> f.in(QUANTITY, List.of()).in(QUANTITY, List.of(1))));
        values.put("before an empty in", when(f -> f.in(QUANTITY, List.of(1)).in(QUANTITY, List.of())));
        values.put("by another type than an empty in", when(f -> f.in(QUANTITY, List.of()).in(left, List.of(1))));
        var soft = new SoftAssertions();
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(
                JoinTestSupport.sessionFactory(ds), OrderEntity.class, executor -> values.forEach((read, value) -> {
                    assertRefused(soft, read, executor, ORDERS, ID, value, "OrderEntity.items", q -> q);
                    assertRefused(soft, read + ", beside an entity join", executor, ORDERS, ID, value,
                            "OrderEntity.items", q -> q.joinEntity(COPY));
                })));
        soft.assertAll();
        assertThat(sql).as("refused before any query runs").isEmpty();
    }

    /** Over a provider that refuses no treat: Hibernate's refuses one in an expression first (MQ4016). */
    @TckTest
    void ac_pag_27_every_paged_read_still_refuses_a_treated_to_many_join(TckDatabase db) {
        var id = ColumnField.of(Object.class, TreatTestSupport.HOLDERS, "id", Long.class).named("id");
        var soft = new SoftAssertions();
        List<String> sql = SqlSnapshots.capture(db, ds -> {
            var factory = TreatTestSupport.factory(ds);
            ServingProvider.serving(factory, new CountingRenderer(), () -> withExecutor(factory, Holder.class, x -> {
                for (var type : List.of(INNER, LEFT)) {
                    TableField<Holder, Payment> payments = TableField.join(TreatTestSupport.HOLDERS, "payments", type);
                    var number = ColumnField.of(Object.class, payments.treat(Card.class), "number", String.class);
                    for (var value : List.<SelectField<Object, ?>>of(number, Expr.coalesce(number, "none"),
                            when(f -> f.in(number, List.of("1"))), when(f -> f.or(a -> a.in(number, List.of()),
                                    b -> b.eq(number, "1"))))) {
                        assertRefused(soft, type + " treated " + value, x, TreatTestSupport.HOLDERS, id, value,
                                "Holder.payments", q -> q);
                    }
                }
            }));
        });
        soft.assertAll();
        assertThat(sql).as("refused before any query runs").isEmpty();
    }

    /** A to-many below an entity join is refused as the statement is built, before a page could ask (R-SRC-23). */
    @TckTest
    void ac_pag_27_every_paged_read_refuses_a_to_many_join_below_an_entity_join(TckDatabase db) {
        var below = quantity(TableField.join(COPY.root(), "items", LEFT));
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(
                JoinTestSupport.sessionFactory(ds), OrderEntity.class, executor -> {
                    for (var value : List.<SelectField<Object, ?>>of(below, when(f -> f.in(below, List.of(1))))) {
                        paged(executor, ORDERS, ID, value, q -> q.joinEntity(COPY)).forEach((operation, read) ->
                                assertThatThrownBy(read::run).as(operation).isInstanceOfSatisfying(
                                        ModelQueryDefinitionException.class,
                                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1911)));
                    }
                }));
        assertThat(sql).as("refused before any query runs").isEmpty();
    }

    private static <E> void assertRefused(SoftAssertions soft, String shape, ModelQueryExecutor<E> executor,
            TableField<E, E> root, OrderedColumnField<Object, E, Long> id, SelectField<Object, ?> value, String join,
            UnaryOperator<ModelQuery.Builder<E, Long, Object>> more) {
        paged(executor, root, id, value, more).forEach((operation, read) -> soft.assertThatThrownBy(read::run)
                .as("%s, %s", shape, operation)
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2204))
                .hasMessageContaining("through the to-many join " + join));
    }

    /** The reads a repeated primary key would break (R-PAG-13), over a query selecting {@code value}. */
    private static <E> Map<String, Runnable> paged(ModelQueryExecutor<E> executor, TableField<E, E> root,
            OrderedColumnField<Object, E, Long> id, SelectField<Object, ?> value,
            UnaryOperator<ModelQuery.Builder<E, Long, Object>> more) {
        Function<UnaryOperator<ModelQuery.Builder<E, Long, Object>>, ModelQuery<E, Long, Object>> query =
                paging -> paging.apply(more.apply(ModelQuery.builder(root, row -> (Object) row.get(value))
                        .select(SelectSet.of(id, value)).primaryKey(PrimaryKey.of(id)).orderBy(id.asc()))).build();
        var keyFirst = PrimaryKeyFirst.whenOffsetAbove(0L);
        var reads = new LinkedHashMap<String, Runnable>();
        reads.put("offset export", () -> export(executor, query.apply(q -> q)));
        reads.put("keyset export", () -> export(executor, query.apply(ModelQuery.Builder::keyset)));
        reads.put("keyset page", () -> executor.page(query.apply(ModelQuery.Builder::keyset), KeysetSpec.first(7)));
        reads.put("primary-key-first page", () -> executor.page(query.apply(q -> q.primaryKeyFirst(keyFirst)),
                PageSpec.of(1, 7), CountMode.NO_COUNT));
        reads.put("primary-key-first export", () -> export(executor, query.apply(q -> q.primaryKeyFirst(keyFirst))));
        return reads;
    }

    // ---- support

    private static ColumnField<Object, OrderItemEntity, Integer> quantity(TableField<?, OrderItemEntity> items) {
        return ColumnField.of(Object.class, items, "quantity", Integer.class);
    }

    private static SelectField<Object, String> when(UnaryOperator<Filters<Object>> condition) {
        return Expr.cases(Object.class, String.class).when(condition, "yes").otherwise("no");
    }

    private static <E> void export(ModelQueryExecutor<E> executor, ModelQuery<E, Long, Object> query) {
        executor.export(query, ExportOptions.of(7), page -> page, row -> { });
    }

    private static <E> void withExecutor(SessionFactory factory, Class<E> root,
            Consumer<ModelQueryExecutor<E>> work) {
        JoinTestSupport.withExecutor(factory, true, root, ModelQueryConfig.defaults(), work);
    }
}
