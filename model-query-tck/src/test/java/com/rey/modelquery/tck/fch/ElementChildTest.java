package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.fch.FetchTestSupport.grouped;
import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.ConstantRowEntity;
import com.rey.modelquery.tck.col.ConstantStatus;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.TaggedCardEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.JoinType;
import java.util.List;
import java.util.Optional;

class ElementChildTest {
    /** {@code tagged_cards} again, each score read as an order's id. */
    @Entity
    @Table(name = "tagged_cards")
    static class ScoredCard {
        @Id Long id;

        @ElementCollection
        @CollectionTable(name = "tagged_card_scores", joinColumns = @JoinColumn(name = "card_id"))
        List<Score> scores;
    }

    @Embeddable
    static class Score {
        @Column(name = "score")
        Long orderId;
    }

    private record Card(Long id, List<ScoredOrder> scores) {}

    private record ScoredOrder(Long orderId, List<Line> items) {}

    private record Match(Long id) {}

    @TckTest
    void ac_fch_60_an_element_plan_loads_a_capped_keyed_child(TckDatabase db) {
        var root = TableField.root(ScoredCard.class);
        var element = TableField.root(Score.class);
        var id = ColumnField.of(Card.class, root, "id", Long.class);
        var orderId = ColumnField.of(ScoredOrder.class, element, "orderId", Long.class);
        ChildField<Card, ScoredOrder> scores = new ChildField<>() {
            public String name() { return "scores"; }
            public ColumnField<Card, ?, ?> key() { return id; }
            public Optional<ColumnField<ScoredOrder, ?, ?>> foreignKey() { return Optional.empty(); }
            public Optional<TableField<?, ?>> through() {
                return Optional.of(TableField.<ScoredCard, Score>join(root, "scores", JoinType.INNER));
            }
            public boolean isToMany() { return true; }
            public boolean isElement() { return true; }
            public ModelQuery.Builder<?, ?, ScoredOrder> query() {
                return ModelQuery.builder(element, row -> new ScoredOrder(row.get(orderId), List.of()));
            }
            public Card with(Card card, List<ScoredOrder> children) { return new Card(card.id(), children); }
        };
        ChildField<ScoredOrder, Line> items = new ChildField<>() {
            public String name() { return "items"; }
            public ColumnField<ScoredOrder, ?, ?> key() { return orderId; }
            public Optional<ColumnField<Line, ?, ?>> foreignKey() { return QOrderRef.ITEMS.foreignKey(); }
            public Optional<TableField<?, ?>> through() { return Optional.empty(); }
            public boolean isToMany() { return true; }
            public ModelQuery.Builder<?, ?, Line> query() { return QLine.query(); }
            public ScoredOrder with(ScoredOrder score, List<Line> children) {
                return new ScoredOrder(score.orderId(), children);
            }
        };
        var elements = FetchPlan.of(SelectSet.of(orderId)).child(items, FetchPlan.of(QLine.ALL),
                c -> c.orderBy(QLine.ID.desc()).firstPerParent(1));
        var plan = FetchPlan.of(SelectSet.of(id)).child(scores, elements, c -> c.where(f -> f.eq(orderId, 30L)));
        var query = ModelQuery.builder(root, row -> new Card(row.get(id), List.of()))
                .primaryKey(PrimaryKey.of(id)).where(f -> f.eq(id, 1L)).fetch(plan).build();
        var lines = grouped(db, "select order_id, id from order_items where order_id = 30 order by id").get(30L);
        assertThat(lines).hasSizeGreaterThan(1);
        try (var factory = JoinTestSupport.sessionFactory(db, ScoredCard.class)) {
            factory.inSession(em -> {
                var executor = ModelQueryExecutor.create(em, ScoredCard.class, ModelQueryConfig.defaults());
                // Both elements scored 30 see the last line of order 30.
                assertThat(executor.list(query, Limit.unlimited())).singleElement().satisfies(card ->
                        assertThat(card.scores()).hasSize(2).allSatisfy(score -> assertThat(score.items())
                                .extracting(Line::id).containsExactly(lines.get(lines.size() - 1))));
            });
        }
    }

    @TckTest
    void ac_fch_61_an_element_key_stored_as_text_is_refused_before_sql(TckDatabase db) {
        var root = TableField.root(ConstantRowEntity.class);
        var id = ColumnField.of(Match.class, root, "id", Long.class);
        var status = ColumnField.of(Match.class, root, "status", ConstantStatus.class);
        ChildField<SpotRow, Match> matches = new ChildField<>() {
            public String name() { return "matches"; }
            public ColumnField<SpotRow, ?, ?> key() { return QSpotRow.STATUS; }
            public Optional<ColumnField<Match, ?, ?>> foreignKey() { return Optional.of(status); }
            public Optional<TableField<?, ?>> through() { return Optional.empty(); }
            public boolean isToMany() { return true; }
            public ModelQuery.Builder<?, ?, Match> query() {
                return ModelQuery.builder(root, row -> new Match(row.get(id))).primaryKey(PrimaryKey.of(id));
            }
            public SpotRow with(SpotRow spot, List<Match> children) { throw new AssertionError(); }
        };
        var spots = FetchPlan.of(QSpotRow.ALL).child(matches, FetchPlan.of(SelectSet.of(id)),
                c -> c.orderBy(id.desc()).firstPerParent(1));
        var plan = FetchPlan.of(QCardSpots.ALL).child(QCardSpots.SPOTS, spots, c -> c);
        var query = QCardSpots.query().where(f -> f.eq(QCardSpots.ID, -1L)).fetch(plan).build();
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, TaggedCardEntity.class, executor ->
                assertThatThrownBy(() -> executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715))
                        .hasMessageContaining("a parent key of type ConstantStatus")));
        assertThat(sql).isEmpty();
    }
}
