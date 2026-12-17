package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static com.rey.modelquery.tck.fch.QLoadedCard.ALL;
import static com.rey.modelquery.tck.fch.QLoadedCard.HELD;
import static com.rey.modelquery.tck.fch.QLoadedCard.ID;
import static com.rey.modelquery.tck.fch.QLoadedCard.LABELS;
import static com.rey.modelquery.tck.fch.QLoadedCard.LATER;
import static com.rey.modelquery.tck.fch.QLoadedCard.ROOT;
import static com.rey.modelquery.tck.fch.QLoadedCard.TAGS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.Selected;
import com.rey.modelquery.core.ChildProperty;
import com.rey.modelquery.core.ChildQuery;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.JoinField;
import com.rey.modelquery.core.JoinScope;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.Row;
import com.rey.modelquery.core.RowSelection;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.TaggedCardEntity;
import com.rey.modelquery.tck.fch.LoadedChildrenTest.LoadedCard;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sel.QSelCustomer;
import com.rey.modelquery.tck.sel.QSelOrder;
import com.rey.modelquery.tck.sel.SelOrder;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

class OrEmptyTest {
    @QueryModel(root = TaggedCardEntity.class)
    public record SetCard(@PrimaryKey Long id, @Child(through = "tags") Set<String> tags,
            @Selected SelectSet<SetCard> selected) {}

    private static <T> T unread() {
        throw new AssertionError("Unselected accessor called");
    }

    private static <M, V> void check(SelectSet<M> set, ChildProperty<M> child, Supplier<V> read,
            V expected, boolean load) {
        int[] calls = {0};
        V result = set.orEmpty(child, () -> {
            calls[0]++;
            return read.get();
        });
        assertThat(calls[0]).isEqualTo(load ? 1 : 0);
        assertThat(result).isEqualTo(expected);
        if (load) {
            assertThat(result).isSameAs(read.get());
        }
    }

    @TckTest
    void ac_qry_17_empty_children_are_read_only_when_loaded(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), TaggedCardEntity.class, executor -> {
            for (boolean load : List.of(true, false)) {
                var held = FetchPlan.of(QHeldCard.ALL);
                var plan = FetchPlan.of(SelectSet.of(ID));
                var sets = FetchPlan.of(QSetCard.ALL);
                if (load) {
                    plan = plan.child(HELD, held).child(LATER, held,
                            (f, outer) -> f.compare(QHeldCard.ID, Op.GT, outer.column(ID)), ChildQuery::unbounded)
                            .values(TAGS).map(LABELS);
                    sets = sets.values(QSetCard.TAGS);
                }
                var card = executor.one(QLoadedCard.query().fetch(plan).build(), 5L).orElseThrow();
                check(card.selected(), HELD, card::held, List.of(), load);
                check(card.selected(), LATER, card::later, List.of(), load);
                check(card.selected(), TAGS, card::tags, List.of(), load);
                check(card.selected(), LABELS, card::labels, java.util.Map.of(), load);
                var set = executor.one(QSetCard.query().fetch(sets).build(), 5L).orElseThrow();
                check(set.selected(), QSetCard.TAGS, set::tags, Set.of(), load);
            }
        });
    }

    @TckTest
    void ac_qry_17_to_one_miss_is_read_only_when_loaded(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            for (boolean load : List.of(true, false)) {
                var plan = FetchPlan.of(SelectSet.of(QSelOrder.ID, QSelOrder.REFERRER_KEY));
                if (load) {
                    plan = plan.child(QSelOrder.REFERRER_CHILD, FetchPlan.of(QSelCustomer.ALL));
                }
                var query = QSelOrder.query().fetch(plan).orderBy(QSelOrder.ID.asc()).build();
                var order = executor.first(query).orElseThrow();
                check(order.selected(), QSelOrder.REFERRER_CHILD, order::referrerChild, Optional.empty(), load);
            }
        });
    }

    @TckTest
    void ac_qry_17_populated_collections_return_the_loaded_values(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), TaggedCardEntity.class, executor -> {
            var held = FetchPlan.of(QHeldCard.ALL);
            var plan = FetchPlan.of(SelectSet.of(ID)).child(HELD, held).child(LATER, held,
                    (f, outer) -> f.compare(QHeldCard.ID, Op.GT, outer.column(ID)), ChildQuery::unbounded)
                    .values(TAGS).map(LABELS);
            var card = executor.one(QLoadedCard.query().fetch(plan).build(), 1L).orElseThrow();
            var sets = FetchPlan.of(QSetCard.ALL).values(QSetCard.TAGS);
            var set = executor.one(QSetCard.query().fetch(sets).build(), 1L).orElseThrow();
            assertThat(card.held()).hasSize(1);
            assertThat(card.later()).hasSize(4);
            assertThat(card.tags()).hasSize(4);
            assertThat(card.labels()).hasSize(2);
            assertThat(set.tags()).hasSize(3);
            check(card.selected(), HELD, card::held, card.held(), true);
            check(card.selected(), LATER, card::later, card.later(), true);
            check(card.selected(), TAGS, card::tags, card.tags(), true);
            check(card.selected(), LABELS, card::labels, card.labels(), true);
            check(set.selected(), QSetCard.TAGS, set::tags, set.tags(), true);
        });
    }

    @TckTest
    void ac_qry_17_matching_referrer_returns_the_loaded_to_one(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            var plan = FetchPlan.of(SelectSet.of(QSelOrder.ID, QSelOrder.REFERRER_KEY))
                    .child(QSelOrder.REFERRER_CHILD, FetchPlan.of(QSelCustomer.ALL));
            var query = QSelOrder.query().fetch(plan).orderBy(QSelOrder.ID.asc()).build();
            var order = executor.list(query, Limit.of(3)).get(2);
            assertThat(order.referrerChild()).isPresent();
            check(order.selected(), QSelOrder.REFERRER_CHILD, order::referrerChild, order.referrerChild(), true);
        });
    }

    @TckTest
    void ac_qry_17_matching_correlated_to_one_returns_the_loaded_value(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            var plan = FetchPlan.of(QOrderPeers.ALL).child(QOrderPeers.NEXT, FetchPlan.of(QOrderRef.ALL),
                    (f, outer) -> f.compare(QOrderRef.ID, Op.EQ, outer.column(QOrderPeers.ID)),
                    q -> q.maxPerParent(1));
            var sets = new java.util.ArrayList<SelectSet<OrderPeers>>();
            var query = QOrderPeers.query().fetch(plan)
                    .afterMap((order, row) -> sets.add(QOrderPeers.ALL.selectedIn(row)))
                    .orderBy(QOrderPeers.ID.asc()).build();
            var order = executor.first(query).orElseThrow();
            assertThat(order.next()).isPresent();
            check(sets.get(0), QOrderPeers.NEXT, order::next, order.next(), true);
        });
    }

    private record Link(String name, TableField<?, ?> table) implements JoinField<LoadedCard, LoadedCard> {
        public Class<LoadedCard> model() { return LoadedCard.class; }
        public Optional<LoadedCard> get(LoadedCard parent) { throw new AssertionError(); }
        public LoadedCard with(LoadedCard parent, LoadedCard nested) { throw new AssertionError(); }
    }

    @TckTest
    void ac_qry_17_ambiguous_and_unknown_marks_fail_before_reading(TckDatabase db) {
        TableField<TaggedCardEntity, TaggedCardEntity> table =
                TableField.join(ROOT, "holder", jakarta.persistence.criteria.JoinType.LEFT);
        var base = FetchPlan.of(SelectSet.of(ID));
        var plan = base.join(new Link("first", table), base.values(TAGS)).join(new Link("second", table), base);
        jakarta.persistence.Tuple tuple;
        try (var factory = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db))) {
            tuple = factory.fromSession(em -> em.createNativeQuery("select id from tagged_cards",
                    jakarta.persistence.Tuple.class).setMaxResults(1).getSingleResult());
        }
        var known = RowSelection.of(List.of(ID.withTable(LoadedCard.class, table))).withPlan(plan)
                .row(tuple).scoped(table);
        var ambiguous = ALL.selectedIn(known);
        assertThatThrownBy(() -> ambiguous.orEmpty(TAGS, OrEmptyTest::unread))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1703));
        var unknown = ALL.selectedIn(new Row() {
            public <C> C get(SelectField<?, C> column) { return known.get(column); }
            public Object raw(SelectField<?, ?> column) { return known.raw(column); }
            public boolean isSelected(SelectField<?, ?> column) { return known.isSelected(column); }
            public Row scoped(JoinScope scope) { return known.scoped(scope); }
        });
        assertThatThrownBy(() -> unknown.orEmpty(TAGS, OrEmptyTest::unread)).isInstanceOf(IllegalStateException.class);
    }

    @TckTest
    void ac_qry_18_left_join_and_grouped_join_use_the_joined_key(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            var fields = SelectSet.of(QSelOrder.ID, QSelOrder.REFERRER_NAME);
            for (boolean grouped : List.of(false, true)) {
                var query = QSelOrder.query().select(fields).orderBy(QSelOrder.ID.asc());
                if (grouped) {
                    query = query.groupBy(QSelOrder.ID, QSelOrder.REFERRER_ID, QSelOrder.REFERRER_NAME);
                }
                var rows = executor.list(query.build(), Limit.of(3));
                var hit = rows.get(2);
                var miss = rows.get(0);
                assertThat(hit.selected().contains(QSelOrder.REFERRER_ID)).isTrue();
                assertThat(hit.selected().orEmpty(QSelOrder.REFERRER_JOIN, hit::referrer)).isPresent()
                        .isEqualTo(hit.referrer());
                assertThat(miss.selected().contains(QSelOrder.REFERRER_ID)).isTrue();
                assertThat(miss.selected().orEmpty(QSelOrder.REFERRER_JOIN, miss::referrer)).isEmpty();
            }
            var bare = executor.first(QSelOrder.query().select(SelectSet.of(QSelOrder.ID)).build()).orElseThrow();
            assertThat(bare.selected().orEmpty(QSelOrder.REFERRER_JOIN, OrEmptyTest::unread)).isEmpty();
        });
        var link = new Link("missing", TableField.join(ROOT, "holder", jakarta.persistence.criteria.JoinType.LEFT));
        assertThatThrownBy(() -> ALL.orEmpty(link, OrEmptyTest::unread))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("missing");
    }

    @TckTest
    void ac_qry_18_grouping_by_id_skips_the_unselected_join(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            var query = QSelOrder.query().select(SelectSet.of(QSelOrder.ID)).groupBy(QSelOrder.ID).build();
            var order = executor.first(query).orElseThrow();
            assertThat(order.selected().contains(QSelOrder.REFERRER_ID)).isFalse();
            assertThat(order.selected().orEmpty(QSelOrder.REFERRER_JOIN, OrEmptyTest::unread)).isEmpty();
        });
    }

    @TckTest
    void ac_qry_18_ordering_by_the_presence_key_reads_the_join_once(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            var query = QSelOrder.query().select(SelectSet.of(QSelOrder.ID))
                    .orderBy(QSelOrder.REFERRER_ID.asc()).build();
            var order = executor.first(query).orElseThrow();
            assertThat(order.selected().contains(QSelOrder.REFERRER_ID)).isTrue();
            int[] calls = {0};
            assertThat(order.selected().orEmpty(QSelOrder.REFERRER_JOIN, () -> {
                calls[0]++;
                return order.referrer();
            })).isEqualTo(order.referrer());
            assertThat(calls[0]).isEqualTo(1);
        });
    }

    @TckTest
    void ac_qry_18_ordering_by_a_non_key_column_skips_the_join_presence_key_and_accessor(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            var query = QSelOrder.query().select(SelectSet.of(QSelOrder.ID))
                    .orderBy(QSelOrder.REFERRER_NAME.asc()).build();
            var order = executor.first(query).orElseThrow();
            assertThat(order.selected().contains(QSelOrder.REFERRER_NAME)).isTrue();
            assertThat(order.selected().contains(QSelOrder.REFERRER_ID)).isFalse();
            assertThat(order.selected().orEmpty(QSelOrder.REFERRER_JOIN, OrEmptyTest::unread)).isEmpty();
        });
    }

    @TckTest
    void ac_qry_19_selected_null_and_omitted_columns_both_return_empty(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            var query = QSelOrder.query().select(SelectSet.of(QSelOrder.ID, QSelOrder.REFERRER_KEY))
                    .orderBy(QSelOrder.ID.asc()).build();
            SelOrder row = executor.first(query).orElseThrow();
            assertThat(row.selected().orEmpty(QSelOrder.ID, row::id)).contains(row.id());
            assertThat(row.selected().contains(QSelOrder.REFERRER_KEY)).isTrue();
            assertThat(row.selected().orEmpty(QSelOrder.REFERRER_KEY, row::referrerKey)).isEmpty();
            assertThat(row.selected().orEmpty(QSelOrder.STATUS, OrEmptyTest::unread)).isEmpty();
        });
    }
}
