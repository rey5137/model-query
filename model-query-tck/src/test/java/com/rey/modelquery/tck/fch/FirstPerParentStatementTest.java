package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.fch.FetchTestSupport.binds;
import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.vendor.ChildStatements;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import java.util.List;

class FirstPerParentStatementTest {
    @TckTest
    void ac_fch_60_correlated_round_and_per_parent_reference_rank_after_the_lift(TckDatabase db) {
        var plan = FetchPlan.of(QOrderPeers.ALL).child(QOrderPeers.LATER, FetchPlan.of(QOrderRef.ALL),
                (f, outer) -> f.compare(QOrderRef.ID, Op.LT, outer.column(QOrderPeers.ID)).gte(QOrderRef.ID, 2L),
                c -> c.orderBy(QOrderRef.ID.desc()).firstPerParent(1));
        var query = QOrderPeers.query().where(f -> f.in(QOrderPeers.ID, List.of(3L, 5L)))
                .orderBy(QOrderPeers.ID.asc()).fetch(plan).build();
        for (boolean reference : List.of(false, true)) {
            String name = reference ? "fch-60-ranked-correlated-reference" : "fch-60-ranked-correlated";
            var sql = SqlSnapshots.assertMatches(db, name, ds -> withExecutor(ds, OrderEntity.class, executor -> {
                var reader = reference
                        ? DifferentialHooks.reference(executor, DifferentialHooks.Reference.CORRELATED_CHILD)
                        : executor;
                var parents = reader.list(query, Limit.unlimited());
                assertThat(parents).extracting(OrderPeers::id).containsExactly(3L, 5L);
                assertThat(parents.get(0).later()).extracting(OrderRef::id).containsExactly(2L);
                assertThat(parents.get(1).later()).extracting(OrderRef::id).containsExactly(4L);
            }));
            assertThat(sql).hasSize(reference ? 3 : 2);
            assertThat(sql.subList(1, sql.size())).allSatisfy(round ->
                    assertThat(binds(round)).isEqualTo(reference ? 6 : 8));
            if (!reference) {
                var load = query.fetch().orElseThrow().childLoads().get(0);
                var direct = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class,
                        executor -> ChildStatements.run(executor, load, List.of(3L, 5L))));
                assertThat(direct).containsExactly(sql.get(1));
            }
        }
    }

    @TckTest
    void ac_fch_60_group_values_filter_the_ranked_body_and_the_outer_round(TckDatabase db) {
        var minimum = QueryParam.of("minimum", Long.class);
        var groups = KeyGroups.by(Long.class, (Long key) -> key == 1 ? 5000L : 0L)
                .bind(minimum, value -> value).groupWhen(KeyGroups.GroupingRule.maxGroups(2), 0L).assumeInRange();
        var plan = FetchPlan.of(QOrderLines.ALL).child(QOrderLines.ITEMS, FetchPlan.of(QLine.ALL),
                c -> c.where(f -> f.compare(QLine.ID, Op.GTE, Expr.param(minimum)))
                        .keyGroups(groups).firstPerParent(1));
        var query = QOrderLines.query().where(f -> f.lte(QOrderLines.ID, 2L)).orderBy(QOrderLines.ID.asc())
                .fetch(plan).build();
        var sql = SqlSnapshots.assertMatches(db, "fch-60-ranked-key-groups", ds ->
                withExecutor(ds, OrderEntity.class, executor -> {
                    var orders = executor.list(query, Limit.unlimited());
                    assertThat(orders).extracting(OrderLines::id).containsExactly(1L, 2L);
                    assertThat(orders.get(0).items()).extracting(Line::id).containsExactly(5001L);
                    assertThat(orders.get(1).items()).extracting(Line::id).containsExactly(2144L);
                }));
        assertThat(sql).hasSize(3);
        assertThat(sql.subList(1, 3)).extracting(FetchTestSupport::binds).containsExactly(6L, 6L);
    }

    @TckTest
    void ac_fch_60_keyed_round_ranks_only_matching_lines(TckDatabase db) {
        var plan = FetchPlan.of(QOrderLines.ALL).child(QOrderLines.ITEMS, FetchPlan.of(QLine.ALL),
                c -> c.where(f -> f.lte(QLine.QUANTITY, 7)).orderBy(QLine.QUANTITY.desc()).firstPerParent(2));
        var query = QOrderLines.query().where(f -> f.lte(QOrderLines.ID, 2L)).orderBy(QOrderLines.ID.asc())
                .fetch(plan).build();
        var sql = SqlSnapshots.assertMatches(db, "fch-60-ranked-keyed", ds ->
                withExecutor(ds, OrderEntity.class, executor -> {
                    var orders = executor.list(query, Limit.unlimited());
                    assertThat(orders).extracting(OrderLines::id).containsExactly(1L, 2L);
                    // The largest quantities don't match. Ranking before filtering would lose the next lines.
                    assertThat(orders.get(0).items()).extracting(Line::id).containsExactly(5001L, 10001L);
                    assertThat(orders.get(1).items()).extracting(Line::id).containsExactly(12144L, 2144L);
                }));
        assertThat(binds(sql.get(1))).isEqualTo(8); // two keys and one filter twice, rank and limit
    }

    @TckTest
    void ac_fch_60_through_round_joins_on_both_keys_and_deduplicates(TckDatabase db) {
        var plan = FetchPlan.of(QOrderLabelSet.ALL).child(QOrderLabelSet.LABELS, FetchPlan.of(QLabelView.ALL),
                c -> c.firstPerParent(1));
        var query = QOrderLabelSet.query().where(f -> f.lte(QOrderLabelSet.ID, 3L)).orderBy(QOrderLabelSet.ID.asc())
                .fetch(plan).build();
        var sql = SqlSnapshots.assertMatches(db, "fch-60-ranked-through", ds ->
                withExecutor(ds, OrderEntity.class, executor -> {
                    var orders = executor.list(query, Limit.unlimited());
                    assertThat(orders).extracting(OrderLabelSet::id).containsExactly(1L, 2L, 3L);
                    // Label 4 ranks first for order 3 and second for order 1.
                    assertThat(orders.get(0).labels()).extracting(LabelView::id).containsExactly(2L);
                    assertThat(orders.get(1).labels()).extracting(LabelView::id).containsExactly(3L);
                    assertThat(orders.get(2).labels()).extracting(LabelView::id).containsExactly(4L);
                }));
        assertThat(binds(sql.get(1))).isEqualTo(8); // three keys twice, rank and limit
    }
}
