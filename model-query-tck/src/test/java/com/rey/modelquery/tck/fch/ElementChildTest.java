package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.col.ConstantRowEntity;
import com.rey.modelquery.tck.col.ConstantStatus;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.TaggedCardEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

class ElementChildTest {
    private record Match(Long id) {}

    @TckTest
    void ac_fch_60_an_element_plan_loads_a_capped_keyed_child(TckDatabase db) {
        var root = TableField.root(ConstantRowEntity.class);
        var id = ColumnField.of(Match.class, root, "id", Long.class);
        var status = ColumnField.of(Match.class, root, "status", ConstantStatus.class);
        var attached = new ArrayList<List<Match>>();
        ChildField<SpotRow, Match> matches = new ChildField<>() {
            public String name() { return "matches"; }
            public ColumnField<SpotRow, ?, ?> key() { return QSpotRow.STATUS; }
            public Optional<ColumnField<Match, ?, ?>> foreignKey() { return Optional.of(status); }
            public Optional<TableField<?, ?>> through() { return Optional.empty(); }
            public boolean isToMany() { return true; }
            public ModelQuery.Builder<?, ?, Match> query() {
                return ModelQuery.builder(root, row -> new Match(row.get(id))).primaryKey(PrimaryKey.of(id));
            }
            public SpotRow with(SpotRow spot, List<Match> children) {
                attached.add(children);
                return spot;
            }
        };
        var spots = FetchPlan.of(QSpotRow.ALL).child(matches, FetchPlan.of(SelectSet.of(id)),
                c -> c.orderBy(id.desc()).firstPerParent(1));
        var plan = FetchPlan.of(QCardSpots.ALL).child(QCardSpots.SPOTS, spots,
                c -> c.where(f -> f.eq(QSpotRow.STATUS, ConstantStatus.PENDING)));
        var query = QCardSpots.query().where(f -> f.eq(QCardSpots.ID, 1L)).fetch(plan).build();
        withExecutor(JoinTestSupport.dataSource(db), TaggedCardEntity.class, executor ->
                assertThat(executor.list(query, Limit.unlimited()).get(0).spots()).hasSize(2));
        // Both Rome elements see the last of the two PENDING rows, 1 and 5.
        assertThat(attached).containsExactly(List.of(new Match(5L)), List.of(new Match(5L)));
    }
}
