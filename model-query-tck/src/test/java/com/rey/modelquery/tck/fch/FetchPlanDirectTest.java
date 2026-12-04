package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.fch.FetchTestSupport.grouped;
import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.LikeMode;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.TaggedCardEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import java.util.Collections;
import java.time.LocalDateTime;

/** Direct list mapping and retained parent paging must fill the same plans (R-FCH-05, R-FCH-09). */
class FetchPlanDirectTest {

    @TckTest
    void ac_fch_50_nested_children_keys_and_cursors(TckDatabase db) {
        var plan = FetchPlan.of(QCustomerOrders.ALL).child(QCustomerOrders.ORDERS,
                FetchPlan.of(QOrderLines.ALL).child(QOrderLines.ITEMS, FetchPlan.of(QLine.ALL)));
        var q = QCustomerOrders.query().where(f -> f.lte(QCustomerOrders.ID, 5L))
                .orderBy(QCustomerOrders.ID.desc()).keyset().fetch(plan).build();
        var orders = grouped(db, "SELECT customer_id, id FROM orders WHERE customer_id <= 5 ORDER BY id");
        var items = grouped(db, "SELECT i.order_id, i.id FROM order_items i JOIN orders o ON o.id = i.order_id"
                + " WHERE o.customer_id <= 5 ORDER BY i.id");
        withExecutor(JoinTestSupport.dataSource(db), CustomerEntity.class, executor -> {
            matches(executor, q);
            assertThat(executor.list(q, Limit.unlimited())).extracting(CustomerOrders::id)
                    .containsExactly(5L, 4L, 3L, 2L, 1L);
            assertThat(executor.list(q, Limit.unlimited())).allSatisfy(customer -> {
                assertThat(customer.orders()).extracting(OrderLines::id)
                        .containsExactlyElementsOf(orders.get(customer.id()));
                assertThat(customer.orders()).allSatisfy(order -> assertThat(order.items()).extracting(Line::id)
                        .as("items of order %s", order.id()).containsExactlyElementsOf(items.get(order.id())));
            });
            var filled = executor.page(q, KeysetSpec.first(2));
            var plain = executor.page(q.withFetch(FetchPlan.of(QCustomerOrders.ALL)), KeysetSpec.first(2));
            assertThat(filled.content()).extracting(CustomerOrders::id)
                    .containsExactlyElementsOf(plain.content().stream().map(CustomerOrders::id).toList());
            assertThat(filled.nextCursor()).isPresent().isEqualTo(plain.nextCursor());
            assertThat(filled.previousCursor()).isEqualTo(plain.previousCursor());
        });
    }

    @TckTest
    void ac_fch_50_scoped_aliases_and_absent_left_joins(TckDatabase db) {
        var patron = FetchPlan.of(SelectSet.of(QPatron.ID)).child(QPatron.ORDERS, FetchPlan.of(QOrderRef.ALL));
        var plan = FetchPlan.of(QOrderPatrons.ALL).join(QOrderPatrons.CUSTOMER_JOIN, patron)
                .join(QOrderPatrons.BUYER_JOIN, patron).join(QOrderPatrons.REFERRER_JOIN, patron);
        var q = QOrderPatrons.query().where(f -> f.lte(QOrderPatrons.ID, 40L))
                .orderBy(QOrderPatrons.ID.asc()).fetch(plan).build();
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> matches(executor, q));
    }

    @TckTest
    void ac_fch_50_element_value_and_map_children(TckDatabase db) {
        var maps = FetchPlan.of(QCardMaps.ALL).map(QCardMaps.LABELS).map(QCardMaps.COUNTS)
                .map(QCardMaps.SPOTS).map(QCardMaps.HOLDER_LABELS);
        var values = FetchPlan.of(QCardValues.ALL).values(QCardValues.TAGS).values(QCardValues.TAG_SET)
                .values(QCardValues.STATES).values(QCardValues.SCORES).values(QCardValues.HOLDER_TAGS);
        var elements = FetchPlan.of(QCardSpots.ALL).child(QCardSpots.SPOTS, FetchPlan.of(QSpotRow.ALL))
                .child(QCardSpots.ORDERED_SPOTS, FetchPlan.of(QSpotRow.ALL), c -> c.orderBy(QSpotRow.CITY.desc()))
                .child(QCardSpots.HOLDER_SPOTS, FetchPlan.of(QSpotRow.ALL));
        withExecutor(JoinTestSupport.dataSource(db), TaggedCardEntity.class, executor -> {
            matches(executor, QCardMaps.query().orderBy(QCardMaps.ID.asc()).fetch(maps).build());
            matches(executor, QCardValues.query().orderBy(QCardValues.ID.asc()).fetch(values).build());
            matches(executor, QCardSpots.query().orderBy(QCardSpots.ID.asc()).fetch(elements).build());
        });
    }

    @TckTest
    void ac_fch_50_duplicate_children_and_bounds(TckDatabase db) {
        var child = FetchPlan.of(QOrderLines.ALL).child(QOrderLines.ITEMS, FetchPlan.of(QLine.ALL));
        var plan = FetchPlan.of(QCustomerOrders.ALL).child(QCustomerOrders.ORDERS, child,
                c -> c.where(f -> f.like(QOrderLines.ITEM_CODE, "P0", LikeMode.STARTS_WITH))
                        .orderBy(QOrderLines.ITEM_CODE.asc()).maxPerParent(100));
        var q = QCustomerOrders.query().where(f -> f.lte(QCustomerOrders.ID, 3L))
                .orderBy(QCustomerOrders.ID.asc()).fetch(plan).build();
        withExecutor(JoinTestSupport.dataSource(db), CustomerEntity.class, executor -> {
            matches(executor, q);
            assertThat(executor.list(q, Limit.unlimited())).allSatisfy(customer ->
                    assertThat(customer.orders()).extracting(OrderLines::id)
                            .as("distinct children of customer %s", customer.id()).hasSize(5).doesNotHaveDuplicates());
            var bounded = FetchPlan.of(QCustomerOrders.ALL).child(QCustomerOrders.ORDERS,
                    child, c -> c.maxPerParent(2));
            matchesFailure(executor, q.withFetch(bounded), MqCode.MQ2603);
        });
    }

    @TckTest
    void ac_fch_50_cardinality_and_unmatched_key_errors(TckDatabase db) {
        var one = FetchPlan.of(QOrderBuyer.ALL).child(QOrderBuyer.SAME_BUYER_ORDER,
                FetchPlan.of(QOrderRef.ALL).child(QOrderRef.ITEMS, FetchPlan.of(QLine.ALL)));
        var orders = QOrderBuyer.query().where(f -> f.lte(QOrderBuyer.ID, 3L))
                .orderBy(QOrderBuyer.ID.asc()).fetch(one).build();
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class,
                executor -> matchesFailure(executor, orders, MqCode.MQ2601));
        var notes = FetchPlan.of(QCustomerNotes.ALL).child(QCustomerNotes.NOTES,
                FetchPlan.of(QNote.ALL).child(QNote.BUYER, FetchPlan.of(QBuyer.ALL)));
        var customers = QCustomerNotes.query().where(f -> f.lte(QCustomerNotes.ID, 3L))
                .orderBy(QCustomerNotes.ID.asc()).fetch(notes).build();
        withExecutor(JoinTestSupport.dataSource(db), CustomerEntity.class,
                executor -> matchesFailure(executor, customers, MqCode.MQ2604));
    }

    @TckTest
    void ac_fch_50_key_groups_and_verify_missing(TckDatabase db) {
        var from = QueryParam.of("createdFrom", LocalDateTime.class);
        var to = QueryParam.of("createdTo", LocalDateTime.class);
        var base = LocalDateTime.of(2020, 1, 1, 0, 0);
        record Range(LocalDateTime from, LocalDateTime to) {}
        var groups = KeyGroups.by(Long.class, id -> {
            var day = base.plusHours(id * 37 % 1000 + 1).toLocalDate().atStartOfDay();
            return new Range(day.plusDays(id == 2 ? 10 : 0), day.plusDays(id == 2 ? 11 : 1));
        }).bind(from, Range::from).bind(to, Range::to)
                .verifyMissing(new Range(LocalDateTime.of(1000, 1, 1, 0, 0),
                        LocalDateTime.of(9999, 12, 31, 0, 0)));
        var plan = FetchPlan.of(QOrderStampedBuyer.ALL).child(QOrderStampedBuyer.BUYER,
                FetchPlan.of(QStampedBuyer.ALL).child(QStampedBuyer.ORDERS, FetchPlan.of(QOrderRef.ALL)),
                c -> c.where(f -> f.compare(QStampedBuyer.CREATED_AT, Op.GTE, Expr.param(from))
                                .compare(QStampedBuyer.CREATED_AT, Op.LT, Expr.param(to))).keyGroups(groups));
        var q = QOrderStampedBuyer.query().where(f -> f.lte(QOrderStampedBuyer.ID, 4L))
                .orderBy(QOrderStampedBuyer.ID.asc()).fetch(plan).build();
        var orders = grouped(db, "SELECT customer_id, id FROM orders ORDER BY id");
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            matches(executor, q);
            assertThat(executor.list(q, Limit.unlimited())).allSatisfy(order ->
                    assertThat(order.buyer()).as("buyer recovered by verifyMissing for order %s", order.id())
                            .hasValueSatisfying(buyer -> assertThat(buyer.orders())
                            .extracting(OrderRef::id).containsExactlyElementsOf(orders.get(buyer.id()))));
        });
    }

    @TckTest
    void ac_fch_50_filter_only_to_many_parent_join_keeps_repeated_models(TckDatabase db) {
        var plan = FetchPlan.of(QOrderLines.ALL).child(QOrderLines.ITEMS, FetchPlan.of(QLine.ALL));
        var q = QOrderLines.query().where(f -> f.lte(QOrderLines.ID, 3L))
                .orderBy(QOrderLines.ID.asc()).customize((spec, joins, query, cb, phase) -> {
                    var item = cb.like(query.getRoots().iterator().next().join("items").get("productCode"), "P0%");
                    var own = query.getRestriction();
                    query.where(own == null ? item : cb.and(own, item));
                }).fetch(plan).build();
        var items = grouped(db, "SELECT order_id, id FROM order_items WHERE order_id <= 3 ORDER BY id");
        var matching = grouped(db, "SELECT order_id, id FROM order_items"
                + " WHERE order_id <= 3 AND product_code LIKE 'P0%' ORDER BY order_id, id");
        var repeated = matching.entrySet().stream()
                .flatMap(entry -> Collections.nCopies(entry.getValue().size(), entry.getKey()).stream()).toList();
        assertThat(repeated.stream().distinct().count()).isLessThan(repeated.size());
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            var models = executor.list(q, Limit.unlimited());
            assertThat(models).extracting(OrderLines::id).containsExactlyElementsOf(repeated);
            assertThat(models).allSatisfy(order -> assertThat(order.items()).extracting(Line::id)
                    .containsExactlyElementsOf(items.get(order.id())));
            assertThat(executor.page(q, PageSpec.of(0, 100), CountMode.NO_COUNT).content()).isEqualTo(models);
            assertThat(executor.list(q, Limit.unlimited())).isEqualTo(models);
        });
    }

    private static <E, M> void matches(ModelQueryExecutor<E> executor, ModelQuery<E, ?, M> q) {
        var retained = executor.page(q, PageSpec.of(0, 100), CountMode.NO_COUNT).content();
        assertThat(retained).isNotEmpty();
        assertThat(executor.list(q, Limit.unlimited())).isEqualTo(retained);
        assertThat(executor.list(q, Limit.unlimited())).isEqualTo(retained);
    }

    private static <E, M> void matchesFailure(ModelQueryExecutor<E> executor, ModelQuery<E, ?, M> q, MqCode code) {
        Throwable direct = catchThrowable(() -> executor.list(q, Limit.unlimited()));
        Throwable retained = catchThrowable(() -> executor.page(q, PageSpec.of(0, 100), CountMode.NO_COUNT));
        assertThat(direct).as("direct child execution must report %s", code)
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
        assertThat(retained).isInstanceOf(direct.getClass()).hasMessage(direct.getMessage());
    }
}
