package com.rey.modelquery.core;

import static com.rey.modelquery.annotations.WindowFrame.NONE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.WindowFunction;
import java.util.List;
import java.util.function.UnaryOperator;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/**
 * What a hand-built source is checked for where it is built or combined: that its key identifies its rows, and that no
 * clause of its body reads the discriminator or the depth field, which are no attributes (spec api/17 R-SRC-02,
 * R-SRC-06, R-SRC-07; D-389). The key of a source over an entity needs a metamodel, so the TCK covers it.
 */
class SourceKeyTest {

    static final class Entity {
        Long id;
        String kind;
        String name;
    }

    static final class Line {}

    static final class Row {}

    static final class Mid {}

    private static final TableField<Entity, Entity> ENTITY = TableField.root(Entity.class);
    private static final TableField<Line, Line> LINE = TableField.root(Line.class);
    private static final TableField<Row, Row> ROWS = TableField.source(Row.class);

    private static final OrderedColumnField<Row, Entity, String> KIND =
            ColumnField.of(Row.class, ENTITY, "kind", String.class).named("kind");
    /** The entity's own attribute of the discriminator's name, as a {@code @FilterColumn} generates it. */
    private static final OrderedColumnField<Row, Entity, String> ENTITY_KIND =
            ColumnField.of(Row.class, ENTITY, "kind", String.class);
    private static final OrderedColumnField<Row, Entity, Long> ID =
            ColumnField.of(Row.class, ENTITY, "id", Long.class).named("id");
    private static final OrderedColumnField<Row, Entity, Long> PARENT =
            ColumnField.of(Row.class, ENTITY, "parentId", Long.class).named("parentId");
    private static final OrderedColumnField<Row, Entity, String> NAME =
            ColumnField.of(Row.class, ENTITY, "name", String.class).named("name");
    private static final OrderedColumnField<Row, Entity, Integer> LEVEL =
            ColumnField.of(Row.class, ENTITY, "level", Integer.class).named("level");
    private static final AggregateField<Row, Long> COUNT = Agg.<Row>count(ENTITY).named("count");
    private static final SelectSet<Row> ALL = SelectSet.of(KIND, ID, NAME);
    private static final SelectSet<Row> GROUPED = SelectSet.of(ID, NAME, COUNT);
    private static final PrimaryKey<Row, ?> KEY = PrimaryKey.composite(KIND, ID);

    private static final OrderedColumnField<Line, Line, Long> LINE_ID =
            ColumnField.of(Line.class, LINE, "id", Long.class);
    private static final OrderedColumnField<Line, Line, String> LINE_KIND =
            ColumnField.of(Line.class, LINE, "kind", String.class).named("kind");
    private static final OrderedColumnField<Line, Line, Integer> LINE_LEVEL =
            ColumnField.of(Line.class, LINE, "level", Integer.class).named("level");

    private static final OrderedColumnField<Mid, Row, String> M_KIND =
            ColumnField.over(Mid.class, ROWS, KIND).named("kind");
    private static final OrderedColumnField<Mid, Row, Long> M_ID = ColumnField.over(Mid.class, ROWS, ID).named("id");
    private static final OrderedColumnField<Mid, Row, String> M_NAME =
            ColumnField.over(Mid.class, ROWS, NAME).named("name");
    private static final SelectSet<Mid> M_ALL = SelectSet.of(M_KIND, M_ID, M_NAME);

    private static SourceQuery.Builder<Entity, Row, Row> branch(String kind) {
        return SourceQuery.builder(Row.class, ENTITY, ALL, KEY).discriminator(KIND, kind);
    }

    private static SourceQuery.Builder<Entity, Row, Row> walk() {
        return SourceQuery.builder(Row.class, ENTITY, SelectSet.of(ID, PARENT, NAME, LEVEL), PrimaryKey.of(ID))
                .depth(LEVEL).recursive(step -> step.childKey(PARENT).parentKey(ID), 5);
    }

    private static SourceQuery.Builder<Entity, Row, Row> grouped(PrimaryKey<Row, ?> key, SelectSet<Row> groups) {
        return SourceQuery.builder(Row.class, ENTITY, GROUPED, key, groups);
    }

    private static void refused(MqCode code, String text, ThrowingCallable build) {
        assertThatThrownBy(build).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                failure -> assertThat(failure.code()).isEqualTo(code)).hasMessageContaining(text);
    }

    @Test
    void ac_src_90_a_grouped_source_not_keyed_by_its_whole_group_set_is_mq1904() {
        var groups = SelectSet.of(ID, NAME);
        refused(MqCode.MQ1904, "is not the group set", () -> grouped(PrimaryKey.of(ID), groups).build());
        refused(MqCode.MQ1904, "is not the group set",
                () -> grouped(PrimaryKey.composite(ID, NAME), SelectSet.of(ID)).build());
        refused(MqCode.MQ1904, "is not the group set", () -> grouped(PrimaryKey.of(NAME), SelectSet.of(ID)).build());

        grouped(PrimaryKey.composite(ID, NAME), groups).build();
        // The order of the key identifies the same groups.
        grouped(PrimaryKey.composite(NAME, ID), groups).build();
    }

    @Test
    void ac_src_90_a_discriminator_is_a_key_column_and_no_group_key() {
        SourceQuery.Builder<Entity, Row, Row> keyed = SourceQuery.builder(Row.class, ENTITY, SelectSet.of(KIND, ID,
                COUNT), KEY, SelectSet.of(ID));
        refused(MqCode.MQ1904, "is not the group set", keyed::build);
        keyed.discriminator(KIND, "A").build();
        // Grouping by it would group by the entity's own attribute, or fail without one.
        refused(MqCode.MQ1904, "is not the group set", () -> SourceQuery.builder(Row.class, ENTITY,
                SelectSet.of(KIND, ID, COUNT), KEY, SelectSet.of(KIND, ID)).discriminator(KIND, "A").build());
    }

    @Test
    void ac_src_90_an_ungrouped_source_over_a_source_not_keyed_by_the_inner_key_in_order_is_mq1904() {
        var inner = branch("A").build().unionAll(branch("B").build());
        refused(MqCode.MQ1904, "the inner source Row",
                () -> SourceQuery.builder(Mid.class, ROWS, M_ALL, PrimaryKey.of(M_ID), inner).build());
        refused(MqCode.MQ1904, "the inner source Row",
                () -> SourceQuery.builder(Mid.class, ROWS, M_ALL, PrimaryKey.composite(M_ID, M_KIND), inner).build());
        refused(MqCode.MQ1904, "the inner source Row", () -> SourceQuery.builder(Mid.class, ROWS, M_ALL,
                PrimaryKey.composite(M_KIND, M_NAME), inner).build());

        SourceQuery.builder(Mid.class, ROWS, M_ALL, PrimaryKey.composite(M_KIND, M_ID), inner).build();
        // Grouping gives it a key of its own.
        SourceQuery.builder(Mid.class, ROWS, SelectSet.of(M_NAME), PrimaryKey.of(M_NAME), SelectSet.of(M_NAME), inner)
                .build();
    }

    @Test
    void ac_src_90_combining_sources_with_different_keys_is_mq1904() {
        var byId = SourceQuery.builder(Row.class, ENTITY, ALL, PrimaryKey.of(ID)).build();
        var byKind = branch("A").build();
        var swapped = SourceQuery.builder(Row.class, ENTITY, ALL, PrimaryKey.composite(ID, KIND))
                .discriminator(KIND, "B").build();
        for (var right : List.of(byId, swapped)) {
            refused(MqCode.MQ1904, "the same key in the same order", () -> byKind.union(right));
            refused(MqCode.MQ1904, "the same key in the same order", () -> byKind.unionAll(right));
            refused(MqCode.MQ1904, "the same key in the same order", () -> byKind.intersect(right));
            refused(MqCode.MQ1904, "the same key in the same order", () -> byKind.except(right));
            refused(MqCode.MQ1904, "the same key in the same order",
                    () -> byKind.unionAll(branch("C").build()).unionAll(right));
        }
        assertThat(byKind.unionAll(branch("B").build()).unique()).isTrue();
    }

    @Test
    void ac_src_91_a_where_that_reads_the_discriminator_is_mq1904_wherever_the_column_sits() {
        List<UnaryOperator<Filters<Row>>> reads = List.of(
                f -> f.eq(KIND, "A"),
                f -> f.isNotNull(NAME).in(KIND, List.of("A", "B")),
                f -> f.or(List.of(b -> b.eq(ID, 1L), b -> b.not(c -> c.eq(KIND, "A").isNotNull(NAME)))),
                f -> f.not(b -> b.eq(KIND, "A")),
                f -> f.compare(NAME, Op.EQ, KIND),
                f -> f.eq(Expr.concat(NAME, KIND), "xA"),
                f -> f.eq(Expr.cases(Row.class, String.class).when(b -> b.eq(KIND, "A"), "x").otherwise("y"), "x"),
                f -> f.exists(SubSelect.of(LINE_ID), (sub, outer) -> sub.compare(LINE_KIND, Op.EQ, outer.column(KIND))),
                f -> f.notExists(SubSelect.of(LINE_ID), (sub, outer) -> sub.or(List.of(b -> b.isNull(LINE_ID),
                        b -> b.compare(LINE_KIND, Op.EQ, outer.column(KIND))))));
        for (int i = 0; i < reads.size(); i++) {
            var where = reads.get(i);
            assertThatThrownBy(() -> branch("A").where(where).build()).as("where %s", i)
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1904))
                    .hasMessageContaining("where(...) reads the discriminator kind");
        }
    }

    @Test
    void ac_src_91_a_column_of_the_same_name_elsewhere_is_not_the_discriminator() {
        branch("A").where(f -> f.eq(ENTITY_KIND, "RETAIL")).build();
        branch("A").where(f -> f.in(ID, SubSelect.of(LINE_ID).where(s -> s.eq(LINE_KIND, "A")))).build();
        branch("A").where(f -> f.exists(SubSelect.of(LINE_ID), (sub, outer) -> sub.eq(LINE_KIND, "A")
                .compare(LINE_ID, Op.EQ, outer.column(ID)))).build();
        // Without a discriminator the field is an attribute like any other.
        SourceQuery.builder(Row.class, ENTITY, ALL, KEY).where(f -> f.eq(KIND, "RETAIL")).build();
        // The query over the source filters the constant.
        ModelQuery.builder(ROWS, row -> new Mid(), branch("A").build()).select(M_ALL)
                .where(f -> f.eq(M_KIND, "A")).build();
    }

    @Test
    void ac_src_91_a_where_that_reads_the_depth_is_mq1902() {
        List<UnaryOperator<Filters<Row>>> reads = List.of(
                f -> f.eq(LEVEL, 1),
                f -> f.not(b -> b.gt(LEVEL, 1)),
                f -> f.gt(Expr.plus(LEVEL, 1), 1),
                f -> f.exists(SubSelect.of(LINE_ID),
                        (sub, outer) -> sub.compare(LINE_LEVEL, Op.EQ, outer.column(LEVEL))));
        for (var where : reads) {
            refused(MqCode.MQ1902, "where(...) reads the depth field level", () -> walk().where(where).build());
        }
        walk().where(f -> f.isNull(PARENT)).build();
    }

    @Test
    void ac_src_91_a_having_that_reads_the_discriminator_is_mq1904() {
        SourceQuery.Builder<Entity, Row, Row> groups = SourceQuery.builder(Row.class, ENTITY,
                SelectSet.of(KIND, ID, COUNT), KEY, SelectSet.of(ID)).discriminator(KIND, "A");
        AggregateField<Row, Long> kinds = Agg.countDistinct(KIND);
        AggregateField<Row, String> least = Agg.min(KIND);
        AggregateField<Row, Long> filtered = COUNT.filter(f -> f.eq(KIND, "A"));
        AggregateField<Row, Long> first = Agg.firstBy(ID, KIND.asc());
        String text = "having(...) reads the discriminator kind";
        refused(MqCode.MQ1904, text, () -> groups.having(h -> h.gt(kinds, 1L)).build());
        refused(MqCode.MQ1904, text, () -> groups.having(h -> h.gt(least, "A")).build());
        refused(MqCode.MQ1904, text, () -> groups.having(h -> h.gt(filtered, 1L)).build());
        refused(MqCode.MQ1904, text, () -> groups.having(h -> h.gt(first, 1L)).build());
        refused(MqCode.MQ1904, text, () -> groups
                .having(h -> h.or(List.of(b -> b.gt(COUNT, 1L), b -> b.gt(filtered, 1L)))).build());
        groups.having(h -> h.gt(COUNT, 1L)).build();
    }

    /** Selecting, filtering and ranking by it agree: the operand is told from the discriminator by its property. */
    @Test
    void ac_src_91_a_count_of_the_entitys_own_attribute_is_no_read_of_the_discriminator() {
        AggregateField<Row, Long> own = Agg.countDistinct(ENTITY_KIND);
        AggregateField<Row, Long> constant = Agg.countDistinct(KIND);
        for (var count : List.of(own.named("n"), Agg.<Row>count(ENTITY_KIND).named("n"), own.as("n"),
                own.filter(f -> f.gt(ID, 1L)).named("n"))) {
            groupedBranch(count).having(h -> h.gt(count, 1L)).build();
            groupedBranch(count, ranked(count)).build();
        }
        for (var count : List.of(constant.named("n"), Agg.<Row>count(KIND).named("n"), constant.as("n"),
                constant.filter(f -> f.gt(ID, 1L)).named("n"))) {
            groupedBranch(count).build(); // a selected aggregate is not checked (D-400)
            refused(MqCode.MQ1904, "having(...) reads the discriminator kind",
                    () -> groupedBranch(count).having(h -> h.gt(count, 1L)).build());
            refused(MqCode.MQ1904, "reads the discriminator kind",
                    () -> groupedBranch(count, ranked(count)).build());
        }
        assertThat(own).isEqualTo(constant).hasSameHashCodeAs(constant).hasToString(constant.toString());
        assertThat(own.name()).isEqualTo(constant.name());
    }

    @SafeVarargs
    private static SourceQuery.Builder<Entity, Row, Row> groupedBranch(SelectField<Row, ?>... more) {
        return SourceQuery.builder(Row.class, ENTITY, SelectSet.of(KIND, ID).with(more), KEY, SelectSet.of(ID))
                .discriminator(KIND, "A");
    }

    private static WindowField<Row, Long> ranked(AggregateField<Row, Long> count) {
        return WindowField.of(Row.class, WindowFunction.RANK, Long.class, null, List.of(), List.of(count.desc()),
                NONE).named("r");
    }

    @Test
    void ac_src_91_a_window_term_that_reads_the_discriminator_or_the_depth_is_refused() {
        var argument = WindowField.of(Row.class, WindowFunction.LAG, String.class, KIND, List.of(),
                List.of(ID.asc()), NONE);
        var fallback = WindowField.of(Row.class, WindowFunction.LAG, String.class, NAME, List.of(),
                List.of(ID.asc()), NONE).withFallback(KIND);
        var partition = WindowField.of(Row.class, WindowFunction.RANK, Long.class, null, List.of(KIND),
                List.of(ID.asc()), NONE);
        var order = WindowField.of(Row.class, WindowFunction.RANK, Long.class, null, List.of(),
                List.of(KIND.asc()), NONE);
        for (WindowField<Row, ?> window : List.of(argument, fallback, partition, order)) {
            refused(MqCode.MQ1904, "reads the discriminator kind", () -> SourceQuery.builder(Row.class, ENTITY,
                    ALL.with(window.named("n")), KEY).discriminator(KIND, "A").build());
        }
        var byLevel = WindowField.of(Row.class, WindowFunction.RANK, Long.class, null, List.of(LEVEL),
                List.of(ID.asc()), NONE).named("n");
        refused(MqCode.MQ1902, "reads the depth field level", () -> SourceQuery.builder(Row.class, ENTITY,
                SelectSet.of(ID, PARENT, LEVEL, byLevel), PrimaryKey.of(ID)).depth(LEVEL)
                .recursive(step -> step.childKey(PARENT).parentKey(ID), 5).build());
    }
}
