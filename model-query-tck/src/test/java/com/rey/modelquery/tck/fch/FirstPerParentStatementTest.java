package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.fch.FetchTestSupport.binds;
import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;

class FirstPerParentStatementTest {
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
