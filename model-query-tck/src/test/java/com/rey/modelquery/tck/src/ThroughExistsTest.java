package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.LabelEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.col.OrderSummary;
import com.rey.modelquery.tck.fch.LabelOrders;
import com.rey.modelquery.tck.fch.OrderLines;
import com.rey.modelquery.tck.fch.QLabelOrders;
import com.rey.modelquery.tck.fch.QOrderLines;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import java.sql.SQLException;
import java.util.List;
import java.util.function.UnaryOperator;

class ThroughExistsTest {

    static final TableField<OrderEntity, OrderItemEntity> ITEMS = TableField.join(QOrderLines.ROOT, "items", INNER);
    static final String SCAN = "exists (select 1 from order_items i where i.order_id = o.id and ";

    @TckTest
    void ac_flt_53_a_through_child_keeps_missing_targets_at_both_levels(TckDatabase db) throws SQLException {
        var summary = TableField.<OrderEntity, OrderSummary>join(QOrderLines.ROOT, "summary", INNER);
        var referrer = TableField.<OrderSummary, CustomerEntity>join(summary, "referredBy", LEFT);
        var name = ColumnField.of(OrderLines.class, referrer, "name", String.class);
        var order = TableField.<OrderItemEntity, OrderEntity>join(ITEMS, "order", INNER);
        var back = TableField.<OrderEntity, OrderItemEntity>join(order, "items", INNER);
        var unpaid = TableField.<OrderItemEntity, OrderEntity>join(ITEMS, "order", LEFT).as("unpaid")
                .on((target, cb) -> cb.notEqual(target.get("status"), "PAID"));
        var status = ColumnField.of(OrderLines.class, unpaid, "status", String.class);
        UnaryOperator<Filters<OrderLines>> missing = f -> f.exists(ITEMS,
                i -> i.add((ctx, cb) -> cb.isNull(name.path(ctx))));
        check(db, missing, SCAN + "o.referrer_id is null)");
        check(db, f -> f.exists(ITEMS, i -> i.exists(back, j -> j.add((ctx, cb) -> cb.isNull(status.path(ctx))))),
                SCAN + "o.status = 'PAID')");
    }

    static List<String> check(TckDatabase db, UnaryOperator<Filters<OrderLines>> where, String condition)
            throws SQLException {
        var query = QLabelOrders.query().orderBy(QLabelOrders.ID.asc())
                .fetch(FetchPlan.of(QLabelOrders.ALL).child(QLabelOrders.ORDERS,
                        FetchPlan.of(QOrderLines.ALL), child -> child.where(where).orderBy(QOrderLines.ID.asc())))
                .build();
        try (var factory = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db));
                var session = factory.openSession()) {
            var expected = SourceJoinExecutionTest.rows(db, "select l.label_id, o.id from order_labels l"
                    + " join orders o on o.id = l.order_id where " + condition + " order by l.label_id, o.id");
            List<LabelOrders> labels = ModelQueryExecutor.create(session, LabelEntity.class,
                    ModelQueryConfig.defaults())
                    .list(query, Limit.unlimited());
            assertThat(labels).isNotEmpty();
            assertThat(labels.stream().flatMap(label -> label.orders().stream()
                    .map(order -> SourceJoinExecutionTest.text(label.id(), order.id()))))
                    .containsExactlyElementsOf(expected);
            return expected;
        }
    }
}
