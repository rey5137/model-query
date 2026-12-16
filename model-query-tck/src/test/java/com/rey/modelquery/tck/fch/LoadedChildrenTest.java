package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.Selected;
import com.rey.modelquery.core.ChildQuery;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Enricher;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.TaggedCardEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/** AC-INS-28: the plan that mapped this row, including a load that found nothing. */
class LoadedChildrenTest {
    @QueryModel(root = TaggedCardEntity.class)
    public record LoadedCard(@PrimaryKey Long id, String name,
            @Child(foreignKey = "holder.id") List<HeldCard> held,
            @Child(correlated = true) List<HeldCard> later,
            @Child(through = "tags") List<String> tags,
            @Child(through = "labels") Map<String, String> labels,
            @Selected SelectSet<LoadedCard> selected) {}

    @QueryModel(root = TaggedCardEntity.class)
    public record CardParent(@PrimaryKey Long id, @Join Optional<LoadedCard> holder,
            @Child(foreignKey = "id") List<LoadedCard> copies) {}

    private static final SelectSet<LoadedCard> ID = SelectSet.of(QLoadedCard.ID);

    private static FetchPlan<LoadedCard> plan(SelectSet<LoadedCard> fields, boolean load) {
        var plan = FetchPlan.of(fields);
        var held = FetchPlan.of(QHeldCard.ALL);
        return load ? plan.child(QLoadedCard.HELD, held)
                .child(QLoadedCard.LATER, held, (f, outer) -> f.compare(QHeldCard.ID, Op.GT,
                        outer.column(QLoadedCard.ID)), ChildQuery::unbounded)
                .values(QLoadedCard.TAGS).map(QLoadedCard.LABELS) : plan;
    }

    private static void check(LoadedCard card, SelectSet<LoadedCard> fields, boolean load) {
        assertThat(card.selected()).isEqualTo(fields);
        assertThat(card.selected().loaded(QLoadedCard.HELD)).isEqualTo(load);
        assertThat(card.selected().loaded(QLoadedCard.LATER)).isEqualTo(load);
        assertThat(card.selected().loaded(QLoadedCard.TAGS)).isEqualTo(load);
        assertThat(card.selected().loaded(QLoadedCard.LABELS)).isEqualTo(load);
        if (card.id() == 5L) {
            assertThat(card.held()).isEmpty();
            assertThat(card.later()).isEmpty();
            assertThat(card.tags()).isEmpty();
            assertThat(card.labels()).isEmpty();
        }
    }

    @TckTest
    void ac_ins_28_each_read_path_carries_the_plan_even_when_all_four_loads_are_empty(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), TaggedCardEntity.class, executor -> {
            for (var fields : List.of(QLoadedCard.ALL, ID)) {
                for (boolean load : List.of(true, false)) {
                    var query = QLoadedCard.query().fetch(plan(fields, load)).orderBy(QLoadedCard.ID.asc());
                    var all = query.build();
                    var last = query.where(f -> f.eq(QLoadedCard.ID, 5L)).build();
                    check(executor.one(last).orElseThrow(), fields, load);
                    check(executor.first(last).orElseThrow(), fields, load);
                    check(executor.one(all, 5L).orElseThrow(), fields, load);
                    check(executor.byKeys(all, List.of(5L)).get(5L), fields, load);
                    assertThat(executor.list(all, Limit.unlimited())).hasSize(5)
                            .allSatisfy(card -> check(card, fields, load));

                    var deep = query.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
                    var cursor = query.keyset().build();
                    for (var paged : List.of(all, deep, cursor)) {
                        var page = executor.page(paged, PageSpec.ofOffset(4, 1), CountMode.NO_COUNT);
                        assertThat(page.content()).singleElement().satisfies(card -> check(card, fields, load));
                        var exported = new ArrayList<LoadedCard>();
                        assertThat(executor.export(paged, ExportOptions.of(2), batch -> batch, exported::add))
                                .isEqualTo(5);
                        assertThat(exported).hasSize(5).allSatisfy(card -> check(card, fields, load));
                    }
                    var first = executor.page(cursor, KeysetSpec.first(4));
                    var after = executor.page(cursor, KeysetSpec.after(first.nextCursor().orElseThrow(), 1));
                    assertThat(after.content()).singleElement().satisfies(card -> check(card, fields, load));
                }
            }
        });
    }

    @TckTest
    void ac_ins_28_join_and_child_models_have_their_own_plans(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), TaggedCardEntity.class, executor -> {
            for (var fields : List.of(QLoadedCard.ALL, ID)) {
                for (boolean load : List.of(true, false)) {
                    var plan = FetchPlan.of(QCardParent.ALL)
                            .join(QCardParent.HOLDER_JOIN, plan(fields, load))
                            .child(QCardParent.COPIES, plan(fields, !load));
                    var query = QCardParent.query().fetch(plan).build();
                    var parent = executor.one(query, 3L).orElseThrow();
                    check(parent.holder().orElseThrow(), fields, load);
                    check(parent.copies().get(0), fields, !load);
                    check(executor.one(query, 5L).orElseThrow().copies().get(0), fields, !load);
                }
            }
        });
    }

    @TckTest
    void ac_ins_28_nested_marks_survive_reused_and_rebuilt_child_statements(TckDatabase db) {
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(FetchTestSupport.limited(db, 2)));
        var plan = FetchPlan.of(SelectSet.of(QCardParent.ID)).child(QCardParent.COPIES, plan(ID, true));
        var query = QCardParent.query().fetch(plan).orderBy(QCardParent.ID.asc()).build();
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, TaggedCardEntity.class, config, executor -> {
            var parents = executor.list(query, Limit.unlimited());
            assertThat(parents).extracting(CardParent::id).containsExactly(1L, 2L, 3L, 4L, 5L);
            for (var parent : parents) {
                assertThat(parent.copies()).singleElement().satisfies(copy -> {
                    assertThat(copy.id()).isEqualTo(parent.id());
                    assertThat(copy.later()).hasSize(5 - parent.id().intValue());
                    check(copy, ID, true);
                });
            }
        }));
        // Root, first child statement, same-size reuse and a newly built short tail.
        assertThat(sql.stream().limit(4).map(FetchTestSupport::binds)).containsExactly(0L, 2L, 2L, 1L);
    }

    @TckTest
    void ac_ins_28_hooks_see_the_load_before_the_record_is_copied_with_its_children(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), TaggedCardEntity.class, executor -> {
            var hooks = new ArrayList<String>();
            var query = QLoadedCard.query().fetch(plan(ID, true))
                    .afterMap((card, row) -> {
                        check(card, ID, true);
                        assertThat(card.tags()).isEmpty();
                        hooks.add("afterMap");
                    }).finisher(card -> {
                        check(card, ID, true);
                        assertThat(card.tags()).isEmpty();
                        hooks.add("finisher");
                        return card;
                    }).build();
            var card = executor.one(query, 1L).orElseThrow();
            assertThat(hooks).containsExactly("afterMap", "finisher");
            check(card, ID, true);
            assertThat(card.tags()).contains("red");
            assertThat(card.held()).hasSize(1);
            assertThat(card.later()).hasSize(4);
            assertThat(card.labels()).containsEntry("tier", "gold");
        });
    }

    @TckTest
    void ac_ins_28_direct_stream_maps_without_child_loads(TckDatabase db) {
        try (var factory = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db))) {
            factory.inTransaction(em -> {
                var executor = ModelQueryExecutor.create(em, TaggedCardEntity.class, ModelQueryConfig.defaults());
                var plain = QLoadedCard.query().select(ID).build();
                var selectionOnly = QLoadedCard.query().fetch(FetchPlan.of(ID)).build();
                for (var query : List.of(plain, selectionOnly)) {
                    List<LoadedCard> streamed = executor.stream(query, Limit.unlimited(), Stream::toList);
                    assertThat(streamed).hasSize(5).allSatisfy(card -> check(card, ID, false));
                }
            });
        }
    }

    @TckTest
    void ac_ins_28_no_plan_enrichment_and_rebuilt_sets_do_not_claim_loads(TckDatabase db) {
        withExecutor(JoinTestSupport.dataSource(db), TaggedCardEntity.class, executor -> {
            var plain = QLoadedCard.query().select(ID).build();
            check(executor.one(plain, 1L).orElseThrow(), ID, false);
            var enriched = FetchPlan.of(ID).enrich(Enricher.of(page -> page.stream()
                    .map(card -> QLoadedCard.TAGS.with(card, List.of("manual"))).toList()));
            var filled = executor.one(QLoadedCard.query().fetch(enriched).build(), 1L).orElseThrow();
            assertThat(filled.tags()).containsExactly("manual");
            check(filled, ID, false);

            var card = executor.one(QLoadedCard.query().fetch(plan(ID, true)).build(), 1L).orElseThrow();
            var copy = new LoadedCard(card.id(), null, card.held(), card.later(), card.tags(), card.labels(),
                    SelectSet.of(QLoadedCard.ID));
            check(copy, ID, false);
            var missing = new LoadedCard(card.id(), null, card.held(), card.later(), card.tags(), card.labels(), null);
            assertThat(missing.selected()).isNull();
        });
    }
}
