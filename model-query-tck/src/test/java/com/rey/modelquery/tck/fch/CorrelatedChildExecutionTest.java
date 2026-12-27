package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.fch.FetchTestSupport.grouped;
import static com.rey.modelquery.tck.fch.FetchTestSupport.limited;
import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChildQuery;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.JoinType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.LongStream;

/**
 * Correlated children run on every Tier 1 vendor: the two-root rounds and the per-parent reference load the same
 * children as an independent SQL join, split into rounds or not, through a page and a list, bounded by
 * {@code maxPerParent} or read whole with {@code unbounded()} (spec api/15 R-FCH-25, R-FCH-11; AC-FCH-57). The
 * rendered shapes are {@code CorrelatedChildStatementTest}'s, over H2.
 *
 * <p>The fixture gives order {@code i} customer {@code (i * 37) % 1000 + 1}, so orders {@code i}, {@code i + 1000},
 * ..., {@code i + 4000} share a customer: order 995 has four later orders of its customer, order 1004 three. A third
 * of the orders have a referrer.
 */
class CorrelatedChildExecutionTest {

    private static final FetchPlan<OrderRef> REF = FetchPlan.of(QOrderRef.ALL);
    private static final TableField<OrderEntity, OrderEntity> ROOT = TableField.root(OrderEntity.class);
    /** Declared INNER: the lift renders it LEFT, so a parent with no referrer is kept, its {@code next} empty. */
    private static final TableField<OrderEntity, CustomerEntity> REFERRER =
            TableField.join(ROOT, "referrer", JoinType.INNER);
    private static final ColumnField<OrderPeers, CustomerEntity, Long> REFERRER_ID =
            ColumnField.of(OrderPeers.class, REFERRER, "id", Long.class);
    private static final TableField<OrderEntity, CustomerEntity> CUSTOMER =
            TableField.join(ROOT, "customer", JoinType.LEFT);
    private static final ColumnField<OrderPeers, CustomerEntity, Long> PARENT_CUSTOMER =
            ColumnField.of(OrderPeers.class, CUSTOMER, "id", Long.class);
    private static final ColumnField<OrderRef, CustomerEntity, Long> CHILD_CUSTOMER =
            ColumnField.of(OrderRef.class, CUSTOMER, "id", Long.class);

    /** The parents 995 to 1004: four later orders each up to 1000, three after it. */
    private static final String LATER = "SELECT p.id, c.id FROM orders p JOIN orders c ON c.customer_id = p.customer_id"
            + " AND c.id > p.id WHERE p.id BETWEEN 995 AND 1004 ORDER BY p.id, c.id DESC";
    private static final String NEXT = "SELECT p.id, c.id FROM orders p JOIN orders c ON c.id = p.referrer_id"
            + " WHERE p.id BETWEEN 995 AND 1004 ORDER BY p.id";

    /** The later orders of each parent's customer, newest first, and the order numbered as its referrer. */
    private static FetchPlan<OrderPeers> peers(UnaryOperator<ChildQuery<OrderRef>> bound) {
        return FetchPlan.of(QOrderPeers.ALL)
                .child(QOrderPeers.LATER, REF, (f, outer) -> f
                        .compare(CHILD_CUSTOMER, Op.EQ, outer.column(PARENT_CUSTOMER))
                        .compare(QOrderRef.ID, Op.GT, outer.column(QOrderPeers.ID)),
                        q -> bound.apply(q.orderBy(QOrderRef.ID.desc())))
                .child(QOrderPeers.NEXT, REF, (f, outer) -> f.compare(QOrderRef.ID, Op.EQ, outer.column(REFERRER_ID)),
                        q -> q.maxPerParent(1));
    }

    private static ModelQuery.Builder<OrderEntity, Long, OrderPeers> parents() {
        return QOrderPeers.query().where(f -> f.between(QOrderPeers.ID, 995L, 1004L)).orderBy(QOrderPeers.ID.asc());
    }

    @TckTest
    void ac_flt_53_a_nested_test_in_the_correlation_and_in_the_fetch_round(TckDatabase db) {
        var items = TableField.<OrderEntity, OrderItemEntity>join(ROOT, "items", JoinType.INNER);
        var order = TableField.<OrderItemEntity, OrderEntity>join(items, "order", JoinType.INNER);
        var plan = FetchPlan.of(QOrderPeers.ALL)
                .child(QOrderPeers.LATER, REF, (f, outer) -> f
                        .compare(CHILD_CUSTOMER, Op.EQ, outer.column(PARENT_CUSTOMER))
                        .compare(QOrderRef.ID, Op.GT, outer.column(QOrderPeers.ID))
                        .exists(items, i -> i.exists(order, k -> k.add((ctx, cb) ->
                                cb.equal(order.resolve(ctx).get("status"), "PAID")))),
                        q -> q.orderBy(QOrderRef.ID.desc()).maxPerParent(4))
                .child(QOrderPeers.NEXT, REF, (f, outer) -> f.compare(QOrderRef.ID, Op.EQ, outer.column(REFERRER_ID)),
                        q -> q.where(f -> f.exists(items, i -> i.exists(order, k -> k.add((ctx, cb) ->
                                cb.isNotNull(order.resolve(ctx).get("status")))))).maxPerParent(1));
        var query = parents().fetch(plan).build();
        String itemsOfChild = " and exists (select 1 from order_items i where i.order_id = c.id) ";
        var later = grouped(db, LATER.replace(" WHERE", itemsOfChild + "and c.status = 'PAID' WHERE"));
        var next = grouped(db, NEXT.replace(" WHERE", itemsOfChild + "WHERE"));
        assertThat(later).isNotEmpty();
        assertThat(next).isNotEmpty();
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class,
                executor -> assertChildren(executor.list(query, Limit.unlimited()), later, next));
    }

    @TckTest
    void ac_fch_57_rounds_and_the_reference_load_the_children_an_sql_join_finds(TckDatabase db) {
        var query = parents().fetch(peers(q -> q.maxPerParent(4))).build();
        Map<Long, List<Long>> later = grouped(db, LATER);
        Map<Long, List<Long>> next = grouped(db, NEXT);
        assertThat(later).as("the fixture's shape").hasSize(10).containsEntry(995L, List.of(4995L, 3995L, 2995L,
                1995L)).containsEntry(1004L, List.of(4004L, 3004L, 2004L));
        assertThat(next).as("some parents have a referrer, some don't").isNotEmpty().hasSizeLessThan(10);
        var ds = JoinTestSupport.dataSource(db);

        List<String> rounds = SqlSnapshots.capture(db, captured -> withExecutor(captured, OrderEntity.class,
                executor -> assertChildren(executor.page(query, PageSpec.ofOffset(0, 10), CountMode.NO_COUNT)
                        .content(), later, next)));
        withExecutor(ds, OrderEntity.class, executor -> assertChildren(DifferentialHooks.reference(executor,
                DifferentialHooks.Reference.CORRELATED_CHILD).list(query, Limit.unlimited()), later, next));
        // An IN list of one key splits each child's ten parent keys into ten rounds.
        var split = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 1)));
        List<String> splitRounds = SqlSnapshots.capture(db, captured -> withExecutor(captured, OrderEntity.class,
                split, executor -> assertChildren(executor.list(query, Limit.unlimited()), later, next)));
        assertThat(rounds).as("the page and one round a child").hasSize(3);
        assertThat(splitRounds).as("the page and ten rounds a child").hasSize(21);
    }

    @TckTest
    void ac_fch_57_max_per_parent_bounds_a_page_and_unbounded_reads_every_child(TckDatabase db) {
        var bounded = parents().fetch(peers(q -> q.maxPerParent(3))).build();
        var unbounded = parents().fetch(peers(ChildQuery::unbounded)).build();
        Map<Long, List<Long>> later = grouped(db, LATER);
        Map<Long, List<Long>> next = grouped(db, NEXT);
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            for (ModelQueryExecutor<OrderEntity> selected : List.of(executor,
                    DifferentialHooks.reference(executor, DifferentialHooks.Reference.CORRELATED_CHILD))) {
                assertThatThrownBy(() -> selected.page(bounded, PageSpec.ofOffset(0, 10), CountMode.NO_COUNT))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ2603));
                assertChildren(selected.page(unbounded, PageSpec.ofOffset(0, 10), CountMode.NO_COUNT).content(),
                        later, next);
                assertChildren(selected.list(unbounded, Limit.of(10)), later, next);
            }
        });
    }

    /** Each parent's {@code later} ids, in their order, and its {@code next} id, or none, as the SQL joins found. */
    private static void assertChildren(List<OrderPeers> peers, Map<Long, List<Long>> later,
            Map<Long, List<Long>> next) {
        assertThat(peers).extracting(OrderPeers::id).containsExactlyElementsOf(range());
        assertThat(byParent(peers, p -> p.later().stream().map(OrderRef::id).toList()))
                .isEqualTo(withEmpty(later));
        assertThat(byParent(peers, p -> p.next().map(ref -> List.of(ref.id())).orElse(List.of())))
                .isEqualTo(withEmpty(next));
    }

    private static Map<Long, List<Long>> byParent(List<OrderPeers> peers, Function<OrderPeers, List<Long>> ids) {
        var result = new LinkedHashMap<Long, List<Long>>();
        peers.forEach(peer -> result.put(peer.id(), ids.apply(peer)));
        return result;
    }

    /** {@code expected} with an empty list for each parent the SQL join found nothing for. */
    private static Map<Long, List<Long>> withEmpty(Map<Long, List<Long>> expected) {
        var result = new LinkedHashMap<Long, List<Long>>();
        range().forEach(id -> result.put(id, expected.getOrDefault(id, List.of())));
        return result;
    }

    private static List<Long> range() {
        return LongStream.rangeClosed(995, 1004).boxed().toList();
    }
}
