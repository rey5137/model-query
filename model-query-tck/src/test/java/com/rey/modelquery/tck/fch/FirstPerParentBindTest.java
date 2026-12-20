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
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.jpa.DifferentialHooks;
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

    private static ModelQuery<OrderEntity, Long, OrderPeers> peers(long last) {
        var plan = FetchPlan.of(QOrderPeers.ALL).child(QOrderPeers.LATER, FetchPlan.of(QOrderRef.ALL),
                (f, outer) -> f.compare(QOrderRef.ID, Op.GTE, outer.column(QOrderPeers.ID)).lte(QOrderRef.ID, 6L),
                c -> c.where(f -> f.gte(QOrderRef.ID, 1L)).firstPerParent(1));
        return QOrderPeers.query().where(f -> f.lte(QOrderPeers.ID, last)).orderBy(QOrderPeers.ID.asc())
                .fetch(plan).build();
    }

    @TckTest
    void ac_fch_60_correlated_keys_rebind_in_both_matches_at_the_bind_limit(TckDatabase db) {
        var query = peers(6);
        for (boolean reference : List.of(false, true)) {
            // Each copy binds a filter, a correlation operand and the keys. Add the rank and the limit.
            int limit = reference ? 8 : 10;
            var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, limit)));
            var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor -> {
                var reader = reference
                        ? DifferentialHooks.reference(executor, DifferentialHooks.Reference.CORRELATED_CHILD)
                        : executor;
                var parents = reader.list(query, Limit.unlimited());
                assertThat(parents).extracting(OrderPeers::id).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
                for (var parent : parents) {
                    assertThat(parent.later()).extracting(OrderRef::id).containsExactly(parent.id());
                }
            }));
            assertThat(sql).hasSize(reference ? 7 : 4);
            assertThat(sql.subList(1, sql.size())).allSatisfy(round ->
                    assertThat(FetchTestSupport.binds(round)).isEqualTo(limit));
        }
    }

    @TckTest
    void ac_fch_60_correlated_one_key_check_charges_both_correlations_before_an_empty_page(TckDatabase db) {
        var query = peers(0);
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 7)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor ->
                assertThatThrownBy(() -> executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1307))
                        .hasMessageContaining("8 values, more than the 7 bind")));
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_fch_60_group_when_sizes_and_rebinds_three_catch_all_rounds(TckDatabase db) {
        var minimum = QueryParam.of("minimum", Long.class);
        // At two keys per round the two groups of three need four rounds, so the rule runs.
        var groups = KeyGroups.by(Long.class, (Long key) -> key % 2)
                .bind(minimum, group -> group == 2 ? 0L : Long.MAX_VALUE)
                .groupWhen(KeyGroups.GroupingRule.maxGroups(1), 2L).assumeInRange();
        var query = orders(6, c -> c.where(f -> f.compare(QLine.ID, Op.GTE, Expr.param(minimum)))
                .keyGroups(groups).firstPerParent(1));
        var expected = grouped(db, "select order_id, id from order_items where order_id <= 6 order by order_id, id");
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 8)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor -> {
            var orders = executor.list(query, Limit.unlimited());
            assertThat(orders).extracting(OrderLines::id).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
            for (var order : orders) {
                assertThat(order.items()).extracting(Line::id).containsExactly(expected.get(order.id()).get(0));
            }
        }));
        assertThat(sql).hasSize(4);
        assertThat(sql.subList(1, 4)).extracting(FetchTestSupport::binds).containsExactly(8L, 8L, 8L);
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
    void ac_fch_60_group_parameters_count_twice_before_the_empty_page(TckDatabase db) {
        var minimum = QueryParam.of("minimum", Long.class);
        var groups = KeyGroups.by(Long.class, (Long key) -> key).bind(minimum, key -> key).assumeInRange();
        var query = orders(0, c -> c.where(f -> f.compare(QLine.ID, Op.GTE, Expr.param(minimum)))
                .keyGroups(groups).firstPerParent(1));
        assertOneKeyOverBudget(db, query);
    }

    @TckTest
    void ac_fch_60_one_key_over_budget_is_mq1307_before_the_empty_page(TckDatabase db) {
        var query = orders(0, c -> c.where(f -> f.lte(QLine.QUANTITY, 3)).firstPerParent(2));
        assertOneKeyOverBudget(db, query);
    }

    private static void assertOneKeyOverBudget(TckDatabase db, ModelQuery<OrderEntity, Long, OrderLines> query) {
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(limited(db, 100, 5)));
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, config, executor ->
                assertThatThrownBy(() -> executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1307))
                        .hasMessageContaining("OrderLines.items: a statement binds 6 values, more than the 5 bind")));
        assertThat(sql).isEmpty();
    }
}
