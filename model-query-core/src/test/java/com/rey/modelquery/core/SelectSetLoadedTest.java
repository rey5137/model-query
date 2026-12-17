package com.rey.modelquery.core;

import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/** Load marks on the set a mapper stores (R-COL-21, R-COL-22, D-290). */
class SelectSetLoadedTest {

    private static final class Entity {}

    private record View(Long id, View parent, List<View> children, List<String> tags, Map<String, String> labels) {}

    private static final TableField<Entity, Entity> ROOT = TableField.root(Entity.class);
    private static final TableField<Entity, Entity> UNNAMED = TableField.join(ROOT, "owner", LEFT);
    private static final TableField<Entity, Entity> PARENT = TableField.<Entity, Entity>join(ROOT, "owner", LEFT)
            .named("parent");
    private static final ColumnField<View, Entity, Long> ID = ColumnField.of(View.class, ROOT, "id", Long.class);
    private static final ColumnField<View, Entity, Long> OWNER =
            ColumnField.of(View.class, ROOT, "ownerId", Long.class);
    private static final SelectSet<View> ALL = SelectSet.of(ID, OWNER);
    private static final FetchPlan<View> BASE = FetchPlan.of(ALL);
    private static final Children CHILDREN = new Children("children");
    private static final Peers PEERS = new Peers("peers");
    private static final Tags TAGS = new Tags("tags", false);
    private static final Labels LABELS = new Labels("labels");

    private static <T> T unread() {
        throw new AssertionError("Unselected accessor called");
    }

    @Test
    void ac_qry_17_legacy_value_child_defaults_to_an_empty_list() {
        Object empty = ALL.orEmpty(new LegacyTags("tags"), SelectSetLoadedTest::unread);
        assertThat(empty).isEqualTo(List.of());
    }

    @Test
    void ac_qry_17_unloaded_children_use_the_declared_empty() {
        assertThat(ALL.<List<View>>orEmpty(CHILDREN, SelectSetLoadedTest::unread)).isEmpty();
        assertThat(ALL.<Optional<View>>orEmpty(new Children("one", false), SelectSetLoadedTest::unread)).isEmpty();
        assertThat(ALL.<List<View>>orEmpty(PEERS, SelectSetLoadedTest::unread)).isEmpty();
        assertThat(ALL.<Optional<View>>orEmpty(new Peers("one", false), SelectSetLoadedTest::unread)).isEmpty();
        assertThat(ALL.<List<String>>orEmpty(TAGS, SelectSetLoadedTest::unread)).isEmpty();
        assertThat(ALL.<Set<String>>orEmpty(new Tags("set", true), SelectSetLoadedTest::unread)).isEmpty();
        assertThat(ALL.<Map<String, String>>orEmpty(LABELS, SelectSetLoadedTest::unread)).isEmpty();
        assertThatThrownBy(() -> ALL.orEmpty(TAGS, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ALL.orEmpty((ChildProperty<View>) null, List::of))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ac_qry_17_loaded_child_reads_once_even_when_empty() {
        var row = RowSelection.of(ALL.fields()).withPlan(BASE.values(TAGS)).row(field -> null);
        var calls = new AtomicInteger();
        var tags = new ArrayList<String>();
        assertThat(ALL.selectedIn(row).orEmpty(TAGS, () -> {
            calls.incrementAndGet();
            return tags;
        })).isSameAs(tags);
        assertThat(calls.get()).isOne();
    }

    @Test
    void ac_qry_18_join_requires_the_whole_presence_key_under_its_table() {
        var table = PARENT.presentBy(PrimaryKey.composite(ID, OWNER));
        var join = new Parent("parent", table);
        var id = ID.withTable(View.class, table);
        var full = SelectSet.of(id, OWNER.withTable(View.class, table));
        var match = Optional.of(new View(1L, null, List.of(), List.of(), Map.of()));
        for (var expected : List.of(match, Optional.<View>empty())) {
            var calls = new AtomicInteger();
            assertThat(full.orEmpty(join, () -> {
                calls.incrementAndGet();
                return expected;
            })).isSameAs(expected);
            assertThat(calls.get()).isOne();
        }
        assertThat(SelectSet.of(id).orEmpty(join, SelectSetLoadedTest::unread)).isEmpty();
        assertThat(ALL.orEmpty(join, SelectSetLoadedTest::unread)).isEmpty();
        assertThatThrownBy(() -> ALL.orEmpty(new Parent("missing", PARENT), Optional::empty))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("missing");
        assertThatThrownBy(() -> ALL.orEmpty(join, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ALL.orEmpty((JoinField<View, View>) null, Optional::empty))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ac_qry_19_only_selected_columns_are_read() {
        var view = new View(1L, null, List.of(), List.of(), Map.of());
        assertThat(ALL.orEmpty(ID, view::id)).contains(1L);
        var calls = new AtomicInteger();
        assertThat(ALL.orEmpty(ID, () -> {
            calls.incrementAndGet();
            return null;
        })).isEmpty();
        assertThat(calls.get()).isOne();
        assertThat(SelectSet.of(OWNER).orEmpty(ID, SelectSetLoadedTest::unread)).isEmpty();
        assertThatThrownBy(() -> ALL.orEmpty(ID, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ALL.orEmpty((SelectField<View, Long>) null, view::id))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ac_ins_28_each_kind_is_marked_by_name_without_reading_a_value() {
        var plan = BASE.child(CHILDREN, BASE)
                .child(PEERS, BASE, (f, outer) -> f.compare(OWNER, Op.EQ, outer.column(OWNER)), ChildQuery::unbounded)
                .values(TAGS).map(LABELS);
        assertThat(plan.childLoads().get(1).field()).isNotSameAs(PEERS);
        for (var fields : List.of(ALL, SelectSet.of(ID), SelectSet.<View>of())) {
            var selection = RowSelection.of(fields.fields());
            var mapped = ALL.selectedIn(selection.withPlan(plan).row(field -> null));
            assertThat(mapped.loaded(CHILDREN)).isTrue();
            assertThat(mapped.loaded(PEERS)).isTrue();
            assertThat(mapped.loaded(TAGS)).isTrue();
            assertThat(mapped.loaded(LABELS)).isTrue();
            assertThat(mapped.loaded(new Children("others"))).isFalse();
            assertThat(mapped).isEqualTo(fields).hasSameHashCodeAs(fields).hasToString(fields.toString());
            assertThat(mapped.with().loaded(TAGS)).isFalse();
            assertThat(mapped.with(SelectSet.of()).loaded(TAGS)).isFalse();
            assertThat(mapped.without().loaded(TAGS)).isFalse();
            assertThat(mapped.selectedIn(selection.row(field -> null)).loaded(TAGS)).isFalse();
            assertThat(ALL.selectedIn(RowSelection.of(mapped.fields()).row(field -> null)).loaded(TAGS)).isFalse();
        }
    }

    @Test
    void ac_ins_28_scopes_follow_property_names_even_when_an_adapter_skips_a_level() {
        var parent = new Parent("parent", PARENT);
        var plan = BASE.values(TAGS).join(parent, BASE.map(LABELS).join(parent, BASE.child(CHILDREN, BASE)));
        Row root = RowSelection.of(ALL.fields()).withPlan(plan).row(field -> null);
        assertThat(ALL.selectedIn(root).loaded(TAGS)).isTrue();
        assertThat(ALL.selectedIn(root).loaded(LABELS)).isFalse();
        Row middle = root.scoped(PARENT);
        assertThat(ALL.selectedIn(middle).loaded(LABELS)).isTrue();
        assertThat(ALL.selectedIn(middle).loaded(TAGS)).isFalse();
        var nested = ALL.selectedIn(middle.scoped(PARENT));
        assertThat(nested.loaded(CHILDREN)).isTrue();
        assertThat(nested.loaded(LABELS)).isFalse();
        assertThat(ALL.selectedIn(root.scoped(PARENT.withParent(PARENT)))).isSameAs(nested);
        assertThat(ALL.selectedIn(root.scoped(PARENT.named("other"))).loaded(LABELS)).isFalse();
    }

    @Test
    void ac_ins_28_loaded_and_child_or_empty_refuse_conflicting_unnamed_owners_in_either_order() {
        var summary = new Parent("summary", UNNAMED);
        var detail = new Parent("detail", TableField.join(ROOT, "owner", LEFT));
        var tags = BASE.values(TAGS);
        var idOnly = FetchPlan.of(SelectSet.of(ID));
        for (var plan : List.of(BASE.join(summary, tags).join(detail, idOnly),
                BASE.join(detail, idOnly).join(summary, tags),
                BASE.join(summary, tags).join(detail, BASE.map(LABELS)),
                BASE.join(summary, BASE.join(summary, tags)).join(detail, BASE.join(summary, BASE.map(LABELS))))) {
            Row root = RowSelection.of(List.of(ID.withTable(View.class, UNNAMED))).withPlan(plan).row(field -> 7L);
            assertThat(ALL.selectedIn(root).loaded(TAGS)).isFalse();
            Row scoped = root.scoped(UNNAMED);
            assertThat(scoped.get(ID)).isEqualTo(7L);
            var selected = ALL.selectedIn(scoped);
            assertThat(selected.fields()).containsExactly(ID);
            assertThat(selected.orEmpty(ID, () -> 7L)).contains(7L);
            assertAmbiguous(selected);
            assertAmbiguous(ALL.selectedIn(scoped.scoped(PARENT)));
            assertAmbiguous(ALL.selectedIn(scoped.scoped(UNNAMED)));
        }
        var plan = BASE.join(summary, tags).join(detail, idOnly);
        Row root = RowSelection.of(ALL.fields()).withPlan(plan).row(field -> null);
        assertThat(ALL.selectedIn(root.scoped(UNNAMED.named("summary"))).loaded(TAGS)).isTrue();
        assertThat(ALL.selectedIn(root.scoped(UNNAMED.named("detail"))).loaded(TAGS)).isFalse();
    }

    private static void assertAmbiguous(SelectSet<View> selected) {
        assertThatThrownBy(() -> selected.loaded(TAGS)).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1703))
                .hasMessageContainingAll("View.", "summary", "detail", "distinct aliases", "property paths");
        assertThatThrownBy(() -> selected.orEmpty(TAGS, SelectSetLoadedTest::unread))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1703))
                .hasMessageContainingAll("View.", "summary", "detail", "distinct aliases", "property paths");
    }

    @Test
    void ac_ins_28_equal_unnamed_loads_can_share_even_with_distinct_plans() {
        var summary = new Parent("summary", UNNAMED);
        var detail = new Parent("detail", UNNAMED);
        var plan = BASE.join(summary, BASE.values(TAGS).join(summary, BASE.map(LABELS)))
                .join(detail, BASE.join(summary, BASE.map(LABELS)).values(TAGS));
        var selection = RowSelection.of(ALL.fields());
        Row scoped = selection.withPlan(plan).row(field -> null).scoped(UNNAMED);
        assertThat(ALL.selectedIn(scoped).loaded(TAGS)).isTrue();
        assertThat(ALL.selectedIn(scoped.scoped(UNNAMED)).loaded(LABELS)).isTrue();
        var empty = BASE.values(TAGS).join(summary, BASE).join(detail, BASE);
        assertThat(ALL.selectedIn(selection.withPlan(empty).row(field -> null).scoped(UNNAMED)).loaded(TAGS)).isFalse();
    }

    @Test
    void ac_ins_28_reordered_equivalent_nested_conflicts_share_outer_marks() {
        var summary = new Parent("summary", UNNAMED);
        var detail = new Parent("detail", UNNAMED);
        var tags = BASE.values(TAGS);
        var first = tags.join(summary, tags).join(detail, BASE);
        var reversed = tags.join(detail, BASE).join(summary, tags);
        var plan = BASE.join(summary, first).join(detail, reversed);
        Row outer = RowSelection.of(ALL.fields()).withPlan(plan).row(field -> null).scoped(UNNAMED);
        assertThat(ALL.selectedIn(outer).loaded(TAGS)).isTrue();
        assertAmbiguous(ALL.selectedIn(outer.scoped(UNNAMED)));
    }

    @Test
    void ac_ins_28_named_and_aliased_joins_have_independent_load_owners() {
        var summary = UNNAMED.named("summary");
        var detail = UNNAMED.named("detail");
        var named = BASE.join(new Parent("summary", summary), BASE.values(TAGS));
        var selection = RowSelection.of(ALL.fields());
        Row root = selection.withPlan(named.join(new Parent("detail", detail), BASE.map(LABELS))).row(f -> null);
        assertThat(ALL.selectedIn(root.scoped(summary)).loaded(TAGS)).isTrue();
        assertThat(ALL.selectedIn(root.scoped(detail)).loaded(TAGS)).isFalse();
        assertThat(ALL.selectedIn(root.scoped(detail)).loaded(LABELS)).isTrue();
        assertThat(ALL.selectedIn(root.scoped(UNNAMED)).loaded(LABELS)).isFalse();
        assertThat(ALL.selectedIn(root.scoped(UNNAMED)).loaded(TAGS)).isFalse();

        var alias = UNNAMED.as("extra");
        var mixed = named.join(new Parent("detail", UNNAMED), BASE.map(LABELS))
                .join(new Parent("extra", alias), BASE.values(TAGS));
        Row row = selection.withPlan(mixed).row(f -> null);
        assertThat(ALL.selectedIn(row.scoped(summary)).loaded(TAGS)).isTrue();
        assertThat(ALL.selectedIn(row.scoped(UNNAMED)).loaded(TAGS)).isFalse();
        assertThat(ALL.selectedIn(row.scoped(UNNAMED)).loaded(LABELS)).isTrue();
        assertThat(ALL.selectedIn(row.scoped(alias)).loaded(TAGS)).isTrue();
    }

    @Test
    void ac_col_22_the_last_marked_selection_does_not_retain_earlier_sources() throws ReflectiveOperationException {
        var selection = RowSelection.of(ALL.fields());
        var source = ALL.selectedIn(selection.withPlan(BASE.map(LABELS)).row(field -> null));
        var plan = BASE.values(TAGS);
        var row = selection.withPlan(plan).row(field -> null);
        var last = source.selectedIn(row);
        assertThat(source.selectedIn(row)).isSameAs(last);

        var memoField = LoadMarks.class.getDeclaredField("memo");
        memoField.setAccessible(true);
        var memo = memoField.get(plan.loadMarks());
        var sourceField = memo.getClass().getDeclaredField("source");
        sourceField.setAccessible(true);
        var weak = (WeakReference<?>) sourceField.get(memo);
        assertThat(weak.get()).isSameAs(source);
        weak.clear();
        assertThat(weak.get()).isNull();
        assertThat(source.selectedIn(row)).isNotSameAs(last);
        assertThat(last.loaded(TAGS)).isTrue();
    }

    @Test
    void ac_col_22_marked_sets_share_per_plan_and_mask_and_keep_the_source_order() {
        var plan = BASE.values(TAGS);
        var other = BASE.map(LABELS);
        var selection = RowSelection.of(ALL.fields());
        var full = ALL.selectedIn(selection.withPlan(plan).row(field -> null));
        assertThat(full).isNotSameAs(ALL);
        assertThat(ALL.selectedIn(selection.withPlan(other).row(field -> null)).loaded(TAGS)).isFalse();
        assertThat(ALL.selectedIn(selection.withPlan(BASE).row(field -> null))).isSameAs(ALL);
        assertThat(ALL.selectedIn(selection.withPlan(plan).row(field -> null))).isSameAs(full);
        var partial = RowSelection.of(List.of(ID)).withPlan(plan);
        var mapped = ALL.selectedIn(partial.row(field -> null));
        assertThat(mapped.fields()).containsExactly(ID);
        assertThat(ALL.selectedIn(partial.row(field -> null))).isSameAs(mapped);
        var reversed = SelectSet.of(OWNER, ID);
        var owner = RowSelection.of(List.of(OWNER)).withPlan(plan);
        assertThat(reversed.selectedIn(owner.row(field -> null)).fields()).containsExactly(OWNER);
        assertThat(ALL.selectedIn(partial.row(field -> null)).fields()).containsExactly(ID);
    }

    @Test
    void ac_col_22_concurrent_plans_do_not_overwrite_each_others_marks() throws Exception {
        var first = BASE.values(TAGS);
        var second = BASE.map(LABELS);
        var pool = Executors.newFixedThreadPool(8);
        try {
            var tasks = new ArrayList<Future<?>>();
            for (int i = 0; i < 8; i++) {
                boolean tags = i % 2 == 0;
                var selection = RowSelection.of(i < 4 ? ALL.fields() : List.of(ID));
                tasks.add(pool.submit(() -> {
                    for (int j = 0; j < 200; j++) {
                        Row row = selection.withPlan(tags ? first : second).row(field -> null);
                        var mapped = ALL.selectedIn(row);
                        assertThat(mapped.loaded(TAGS)).isEqualTo(tags);
                        assertThat(mapped.loaded(LABELS)).isEqualTo(!tags);
                        assertThat(mapped.fields()).isEqualTo(selection.fields());
                    }
                }));
            }
            for (var task : tasks) {
                task.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void ac_ins_28_unknown_adapter_and_null_child_fail_loudly() {
        Row known = RowSelection.of(ALL.fields()).withPlan(BASE.values(TAGS)).row(field -> null);
        Row adapter = new Row() {
            public <C> C get(SelectField<?, C> column) { return known.get(column); }
            public Object raw(SelectField<?, ?> column) { return known.raw(column); }
            public boolean isSelected(SelectField<?, ?> column) { return known.isSelected(column); }
            public Row scoped(JoinScope scope) { return known.scoped(scope); }
        };
        var mapped = ALL.selectedIn(adapter);
        assertThat(mapped).isEqualTo(ALL);
        assertThatThrownBy(() -> mapped.loaded(TAGS)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("regenerate");
        assertThatThrownBy(() -> ALL.selectedIn(known).loaded(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ALL.loaded(TAGS)).isFalse();
    }

    private record Parent(String name, TableField<?, ?> table) implements JoinField<View, View> {
        public Class<View> model() { return View.class; }
        public Optional<View> get(View parent) { return Optional.ofNullable(parent.parent()); }
        public View with(View v, View parent) {
            return new View(v.id(), parent, v.children(), v.tags(), v.labels());
        }
    }

    private static ModelQuery.Builder<?, ?, View> views() {
        return ModelQuery.builder(ROOT, row -> new View(row.get(ID), null, List.of(), List.of(), Map.of()))
                .primaryKey(PrimaryKey.of(ID));
    }

    private record Children(String name, boolean isToMany) implements ChildField<View, View> {
        public ColumnField<View, ?, ?> key() { return ID; }
        public Optional<ColumnField<View, ?, ?>> foreignKey() { return Optional.of(OWNER); }
        public Optional<TableField<?, ?>> through() { return Optional.empty(); }
        Children(String name) { this(name, true); }
        public ModelQuery.Builder<?, ?, View> query() { return views(); }
        public View with(View v, List<View> children) {
            return new View(v.id(), v.parent(), children, v.tags(), v.labels());
        }
    }

    private record Peers(String name, boolean isToMany) implements CorrelatedChildField<View, View> {
        public ColumnField<View, ?, ?> key() { return ID; }
        Peers(String name) { this(name, true); }
        public ModelQuery.Builder<?, ?, View> query() { return views(); }
        public View with(View v, List<View> peers) {
            return new View(v.id(), v.parent(), peers, v.tags(), v.labels());
        }
    }

    private record Tags(String name, boolean isSet) implements ValueChildField<View, String> {
        public ColumnField<View, ?, ?> key() { return ID; }
        public TableField<?, ?> owner() { return ROOT; }
        public String attribute() { return name; }
        public Class<String> elementType() { return String.class; }
        public boolean isOrdered() { return false; }
        public boolean ordersByValue() { return false; }
        public View with(View v, List<String> tags) {
            return new View(v.id(), v.parent(), v.children(), tags, v.labels());
        }
    }

    private record LegacyTags(String name) implements ValueChildField<View, String> {
        public ColumnField<View, ?, ?> key() { return ID; }
        public TableField<?, ?> owner() { return ROOT; }
        public String attribute() { return name; }
        public Class<String> elementType() { return String.class; }
        public boolean isOrdered() { return false; }
        public boolean ordersByValue() { return false; }
        public View with(View v, List<String> tags) {
            return new View(v.id(), v.parent(), v.children(), tags, v.labels());
        }
    }

    private record Labels(String name) implements MapChildField<View, String, String> {
        public ColumnField<View, ?, ?> key() { return ID; }
        public TableField<?, ?> owner() { return ROOT; }
        public String attribute() { return name; }
        public Class<String> keyType() { return String.class; }
        public Class<String> valueType() { return String.class; }
        public View with(View v, Map<String, String> labels) {
            return new View(v.id(), v.parent(), v.children(), v.tags(), labels);
        }
    }
}
