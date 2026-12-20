package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.fch.FetchTestSupport.grouped;
import static com.rey.modelquery.tck.fch.FetchTestSupport.limited;
import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChildQuery;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import java.util.List;
import java.util.function.UnaryOperator;

class FirstPerParentBindTest {
    private static ModelQuery<OrderEntity, Long, OrderLines> orders(long last, UnaryOperator<ChildQuery<Line>> child) {
        var plan = FetchPlan.of(QOrderLines.ALL).child(QOrderLines.ITEMS, FetchPlan.of(QLine.ALL), child);
        return QOrderLines.query().where(f -> f.lte(QOrderLines.ID, last)).orderBy(QOrderLines.ID.asc())
                .fetch(plan).build();
    }

    @TckTest
    void ac_fch_60_two_binds_per_key_and_both_key_matches_rebound_in_each_round(TckDatabase db) {
        var expected = grouped(db, "select order_id, id from order_items where order_id <= 6"
                + " order by order_id, quantity desc, id");
        var query = orders(6, c -> c.orderBy(QLine.QUANTITY.desc()).firstPerParent(2));
        // The rank and the statement limit leave four binds for the two copies of the keys.
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 6)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor -> {
            var orders = executor.list(query, Limit.unlimited());
            assertThat(orders).extracting(OrderLines::id).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
            for (var order : orders) {
                assertThat(order.items()).as("order %s", order.id()).extracting(Line::id)
                        .containsExactlyElementsOf(expected.get(order.id()).subList(0, 2));
            }
        }));
        assertThat(sql).hasSize(4);
        assertThat(sql.subList(1, 4)).extracting(FetchTestSupport::binds).containsExactly(6L, 6L, 6L);
    }

    @TckTest
    void ac_fch_60_expression_order_binds_only_in_the_window_and_the_outer_selection(TckDatabase db) {
        var quantity = Expr.coalesce(QLine.QUANTITY, 0);
        var query = orders(1, c -> c.orderBy(quantity.asc()).firstPerParent(2));
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 6)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor ->
                assertThat(executor.list(query, Limit.unlimited())).singleElement()
                        .satisfies(order -> assertThat(order.items()).hasSize(2))));
        assertThat(sql).hasSize(2);
        assertThat(FetchTestSupport.binds(sql.get(1))).isEqualTo(6);
    }

    @TckTest
    void ac_fch_60_one_key_fits_with_two_filter_binds_and_both_bounds(TckDatabase db) {
        var query = orders(1, c -> c.where(f -> f.lte(QLine.QUANTITY, 3)).firstPerParent(2));
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 6)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor -> {
            var orders = executor.list(query, Limit.unlimited());
            assertThat(orders).hasSize(1);
            assertThat(orders.get(0).items()).extracting(Line::id).containsExactly(1L, 10001L);
        }));
        assertThat(sql).hasSize(2);
        assertThat(FetchTestSupport.binds(sql.get(1))).isEqualTo(6);
    }

    @TckTest
    void ac_fch_60_one_key_over_budget_is_mq1307_before_the_empty_page(TckDatabase db) {
        var query = orders(0, c -> c.where(f -> f.lte(QLine.QUANTITY, 3)).firstPerParent(2));
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 5)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor ->
                assertThatThrownBy(() -> executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1307))
                        .hasMessageContaining("OrderLines.items: a statement binds 6 values, more than the 5 bind")));
        assertThat(sql).isEmpty();
    }
}
