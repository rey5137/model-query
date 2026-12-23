package com.rey.modelquery.core;

import static com.rey.modelquery.annotations.WindowFrame.NONE;
import static com.rey.modelquery.annotations.WindowFrame.RANGE_UNBOUNDED_PRECEDING_TO_CURRENT_ROW;
import static com.rey.modelquery.annotations.WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/**
 * A value picked by the order of rows, over a source whose key does not tell its rows apart: {@code Agg.firstBy} and
 * an order-sensitive window are refused, by the rows each one reads (spec api/13 R-AGG-16, api/17 R-SRC-09; D-377).
 */
class SourceTiesTest {

    static final class Entity {}

    static final class Row {}

    static final class Mid {}

    static final class Top {}

    private static final TableField<Entity, Entity> ENTITY = TableField.root(Entity.class);
    private static final TableField<Row, Row> ROWS = TableField.source(Row.class);
    private static final TableField<Mid, Mid> MIDS = TableField.source(Mid.class);

    private static final OrderedColumnField<Entity, Entity, String> E_KIND =
            ColumnField.of(Entity.class, ENTITY, "kind", String.class).named("kind");
    private static final OrderedColumnField<Row, Entity, String> KIND =
            ColumnField.of(Row.class, ENTITY, "kind", String.class).named("kind");
    private static final OrderedColumnField<Row, Entity, Long> ID =
            ColumnField.of(Row.class, ENTITY, "id", Long.class).named("id");
    private static final OrderedColumnField<Row, Entity, Long> PARENT =
            ColumnField.of(Row.class, ENTITY, "parent.id", Long.class).named("parent");
    private static final OrderedColumnField<Row, Entity, String> NAME =
            ColumnField.of(Row.class, ENTITY, "name", String.class).named("name");
    private static final OrderedColumnField<Row, Entity, Integer> LEVEL =
            ColumnField.of(Row.class, ENTITY, "level", Integer.class).named("level");
    private static final OrderedColumnField<Row, Entity, BigDecimal> AMOUNT =
            ColumnField.of(Row.class, ENTITY, "amount", BigDecimal.class).named("amount");
    private static final SelectSet<Row> ALL = SelectSet.of(KIND, ID, PARENT, NAME, AMOUNT);
    private static final PrimaryKey<Row, ?> KEY = PrimaryKey.composite(KIND, ID);

    private static final OrderedColumnField<Mid, Row, String> M_KIND =
            ColumnField.over(Mid.class, ROWS, KIND).named("kind");
    private static final OrderedColumnField<Mid, Row, Long> M_ID = ColumnField.over(Mid.class, ROWS, ID).named("id");
    private static final OrderedColumnField<Mid, Row, String> M_NAME =
            ColumnField.over(Mid.class, ROWS, NAME).named("name");
    private static final AggregateField<Mid, Long> M_FIRST = Agg.firstBy(M_ID, M_NAME.asc()).named("first");
    private static final AggregateField<Mid, Long> M_COUNT = Agg.<Mid>count(ROWS).named("count");
    private static final SelectSet<Mid> M_ALL = SelectSet.of(M_KIND, M_ID, M_NAME);
    private static final PrimaryKey<Mid, ?> M_KEY = PrimaryKey.composite(M_KIND, M_ID);
    private static final SelectSet<Mid> M_GROUPS = SelectSet.of(M_KIND);
    private static final PrimaryKey<Mid, String> M_GROUP_KEY = PrimaryKey.of(M_KIND);

    private static final OrderedColumnField<Top, Mid, String> T_KIND =
            ColumnField.over(Top.class, MIDS, M_KIND).named("kind");
    private static final OrderedColumnField<Top, Mid, Long> T_ID = ColumnField.over(Top.class, MIDS, M_ID).named("id");
    private static final AggregateField<Top, String> T_FIRST = Agg.firstBy(T_KIND, T_KIND.asc());

    private static SourceQuery.Builder<Entity, Row, Row> rows() {
        return SourceQuery.builder(Row.class, ENTITY, ALL, KEY);
    }

    private static SourceQuery<Row> branch(String kind) {
        return rows().discriminator(KIND, kind).build();
    }

    /** Two reads of one entity whose rows can share a key. */
    private static SourceQuery<Row> feed() {
        return rows().build().unionAll(rows().build());
    }

    private static SourceQuery.Builder<Entity, Row, Row> walk() {
        return SourceQuery.builder(Row.class, ENTITY, ALL.with(LEVEL), PrimaryKey.of(ID)).depth(LEVEL);
    }

    private static SourceQuery<Row> recursive() {
        return walk().recursive(step -> step.childKey(PARENT).parentKey(ID), 5).build();
    }

    private static SourceQuery<Row> tree() {
        return walk().tree(step -> step.childKey(PARENT).parentKey(ID), 5).build();
    }

    /** Every source whose key does not identify a row, with what its message must offer. */
    private static Map<SourceQuery<Row>, String> nonUnique() {
        return Map.of(feed(), "@Discriminator", rows().build().union(branch("A")), "@Discriminator",
                feed().intersect(feed()), "@Discriminator", feed().except(branch("A")), "@Discriminator",
                recursive(), "tree(...)");
    }

    private static List<SourceQuery<Row>> unique() {
        return List.of(rows().build(), tree(), branch("A").unionAll(branch("B")), branch("A").union(branch("B")),
                feed().intersect(branch("A")), branch("A").except(feed()));
    }

    private static ModelQuery.Builder<Row, ?, Mid> outer(SourceQuery<Row> source) {
        return ModelQuery.builder(ROWS, row -> new Mid(), source);
    }

    @SafeVarargs
    private static SourceQuery.Builder<Row, Mid, Mid> grouped(SourceQuery<Row> inner, SelectField<Mid, ?>... more) {
        return SourceQuery.builder(Mid.class, ROWS, M_GROUPS.with(more), M_GROUP_KEY, M_GROUPS, inner);
    }

    private static SourceQuery.Builder<Row, Mid, Mid> ungrouped(SourceQuery<Row> inner, SelectField<Mid, ?> more) {
        // The inner source's key, in order (R-SRC-02).
        var key = inner.key().columns().size() == 1 ? PrimaryKey.of(M_ID) : M_KEY;
        return SourceQuery.builder(Mid.class, ROWS, M_ALL.with(more), key, inner);
    }

    private static WindowField<Mid, Long> rowNumber() {
        return WindowField.of(Mid.class, WindowFunction.ROW_NUMBER, Long.class, null, List.of(M_KIND),
                List.of(M_NAME.asc()), NONE).named("n");
    }

    private static void refused(MqCode code, String advice, ThrowingCallable build) {
        assertThatThrownBy(build).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        failure -> assertThat(failure.code()).isEqualTo(code))
                .hasMessageContaining("source Row").hasMessageContaining("no unique key")
                .hasMessageContaining(advice).hasMessageContaining("group");
    }

    @Test
    void ac_agg_33_a_first_by_of_an_outer_query_over_a_non_unique_source_is_mq1412() {
        nonUnique().forEach((source, advice) -> refused(MqCode.MQ1412, advice,
                () -> outer(source).select(SelectSet.of(M_KIND, M_FIRST)).groupBy(M_GROUPS).build()));
        for (var source : unique()) {
            outer(source).select(SelectSet.of(M_KIND, M_FIRST)).groupBy(M_GROUPS).build();
        }
    }

    @Test
    void ac_agg_33_a_filtered_first_by_and_one_only_having_or_order_by_reads_are_mq1412() {
        var filtered = M_FIRST.filter(f -> f.eq(M_KIND, "A"));
        refused(MqCode.MQ1412, "@Discriminator",
                () -> outer(feed()).select(SelectSet.of(M_KIND, filtered)).groupBy(M_GROUPS).build());
        refused(MqCode.MQ1412, "@Discriminator", () -> outer(feed()).select(M_GROUPS).groupBy(M_GROUPS)
                .having(h -> h.or(List.of(b -> b.gt(M_COUNT, 3L), b -> b.gt(M_FIRST, 1L)))).build());
        refused(MqCode.MQ1412, "@Discriminator", () -> outer(feed()).select(M_GROUPS).groupBy(M_GROUPS)
                .orderBy(M_FIRST.desc()).build());
    }

    @Test
    void ac_agg_33_a_grouped_source_refuses_a_first_by_over_a_non_unique_inner() {
        refused(MqCode.MQ1412, "@Discriminator", () -> grouped(feed(), M_FIRST).build());
        refused(MqCode.MQ1412, "tree(...)", () -> grouped(recursive(), M_FIRST).build());
        refused(MqCode.MQ1412, "@Discriminator", () -> grouped(feed()).having(h -> h.gt(M_FIRST, 1L)).build());
        // The window ranks the groups, but the first value it ranks them by was picked among the feed's rows.
        var ranked = WindowField.of(Mid.class, WindowFunction.RANK, Long.class, null, List.of(),
                List.of(M_FIRST.asc()), NONE).named("r");
        refused(MqCode.MQ1412, "@Discriminator", () -> grouped(feed(), ranked).build());
        grouped(tree(), M_FIRST).build();
    }

    @Test
    void ac_agg_33_a_rounded_first_by_is_refused_as_the_one_it_rounds() {
        AggregateField<Mid, BigDecimal> rounded =
                Agg.round(Agg.firstBy(ColumnField.over(Mid.class, ROWS, AMOUNT), M_NAME.asc()), 2).named("rounded");
        refused(MqCode.MQ1412, "@Discriminator",
                () -> outer(feed()).select(SelectSet.of(M_KIND, rounded)).groupBy(M_GROUPS).build());
        refused(MqCode.MQ1412, "@Discriminator", () -> outer(feed()).select(M_GROUPS).groupBy(M_GROUPS)
                .having(h -> h.gt(rounded, BigDecimal.ONE)).build());
        refused(MqCode.MQ1412, "@Discriminator", () -> outer(feed()).select(M_GROUPS).groupBy(M_GROUPS)
                .orderBy(rounded.desc()).build());
        refused(MqCode.MQ1412, "@Discriminator", () -> grouped(feed(), rounded).build());
        refused(MqCode.MQ1412, "tree(...)",
                () -> grouped(recursive()).having(h -> h.gt(rounded, BigDecimal.ONE)).build());

        outer(tree()).select(SelectSet.of(M_KIND, rounded)).groupBy(M_GROUPS).build();
        grouped(tree(), rounded).having(h -> h.gt(rounded, BigDecimal.ONE)).build();
    }

    @Test
    void ac_agg_33_what_decides_is_the_source_the_first_by_reads() {
        // The groups of a grouped source are unique, whatever it groups.
        ModelQuery.builder(MIDS, row -> new Top(), grouped(feed(), M_COUNT).build())
                .select(SelectSet.of(T_KIND, T_FIRST)).groupBy(SelectSet.of(T_KIND)).build();
        // An ungrouped source has its inner source's rows.
        var over = SourceQuery.builder(Mid.class, ROWS, M_ALL, M_KEY, feed()).build();
        assertThatThrownBy(() -> ModelQuery.builder(MIDS, row -> new Top(), over)
                .select(SelectSet.of(T_KIND, T_FIRST)).groupBy(SelectSet.of(T_KIND)).build())
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1412))
                .hasMessageContaining("source Mid");
    }

    @Test
    void ac_agg_33_a_branch_reads_its_own_rows() {
        // Each branch picks among its own entity's rows; that the combination repeats a key does not matter.
        var first = Agg.firstBy(ID, NAME.asc()).named("first");
        var branch = SourceQuery.builder(Row.class, ENTITY, SelectSet.of(KIND, first), PrimaryKey.of(KIND),
                SelectSet.of(KIND)).build();

        assertThat(branch.unionAll(branch).unique()).isFalse();
    }

    @Test
    void ac_agg_33_a_joined_source_is_read_by_its_own_rows() {
        // One row per kind; only an entity query joins a source, so the query's own rows always have an id.
        SourceJoin<Entity, Mid> join = SourceJoin.of("totals", Mid.class, JoinKind.LEFT,
                List.of(SourceJoin.on(E_KIND, M_KIND)));
        var joined = ColumnField.over(Entity.class, join.root(), M_COUNT).named("total");
        var first = Agg.firstBy(joined, E_KIND.asc());

        ModelQuery.builder(ENTITY, row -> new Entity()).joinSource(join, grouped(feed(), M_COUNT).build())
                .select(SelectSet.of(E_KIND, first)).groupBy(SelectSet.of(E_KIND)).build();
        // The joined source's body is refused where it is built, by the rows it groups.
        refused(MqCode.MQ1412, "@Discriminator", () -> ModelQuery.builder(ENTITY, row -> new Entity())
                .joinSource(join, grouped(feed(), M_COUNT, M_FIRST).build()));
    }

    @Test
    void ac_src_88_an_order_sensitive_window_over_a_non_unique_source_is_mq1901() {
        nonUnique().forEach((source, advice) -> {
            refused(MqCode.MQ1901, advice, () -> ungrouped(source, rowNumber()).build());
            refused(MqCode.MQ1901, advice, () -> outer(source).select(M_ALL.with(rowNumber())).build());
        });
        for (var source : unique()) {
            ungrouped(source, rowNumber()).build();
            outer(source).select(M_ALL.with(rowNumber())).build();
        }
    }

    @Test
    void ac_src_88_only_the_windows_that_depend_on_ties_are_refused() {
        for (var function : WindowFunction.values()) {
            for (var frame : WindowFrame.values()) {
                window(function, frame).ifPresent(window -> {
                    boolean depends = switch (function) {
                        case ROW_NUMBER, NTILE, LAG, LEAD, FIRST_VALUE, LAST_VALUE, NTH_VALUE -> true;
                        case RANK, DENSE_RANK, PERCENT_RANK, CUME_DIST -> false;
                        case SUM, AVG, MIN, MAX, COUNT -> frame.name().startsWith("ROWS_");
                    };
                    if (depends) {
                        refused(MqCode.MQ1901, function.name(), () -> ungrouped(feed(), window).build());
                    } else {
                        ungrouped(feed(), window).build();
                    }
                });
            }
        }
    }

    /** The window of {@code function} over {@code frame}; empty for a frame the function does not take. */
    private static Optional<WindowField<Mid, ?>> window(WindowFunction function, WindowFrame frame) {
        boolean framed = switch (function) {
            case FIRST_VALUE, LAST_VALUE, NTH_VALUE, SUM, AVG, MIN, MAX, COUNT -> true;
            default -> false;
        };
        boolean value = framed && function.name().endsWith("_VALUE");
        if (framed ? frame == NONE || value && !frame.name().startsWith("ROWS_") : frame != NONE) {
            return Optional.empty();
        }
        Class<?> type = switch (function) {
            case PERCENT_RANK, CUME_DIST, AVG -> Double.class;
            default -> Long.class;
        };
        var argument = framed || function == WindowFunction.LAG || function == WindowFunction.LEAD ? M_ID : null;
        return Optional.of(WindowField.of(Mid.class, function, type, argument, List.of(),
                List.of(M_NAME.asc()), frame).named("w"));
    }

    @Test
    void ac_src_88_a_window_over_the_groups_of_a_non_unique_source_is_accepted() {
        var ranked = WindowField.of(Mid.class, WindowFunction.ROW_NUMBER, Long.class, null, List.of(),
                List.of(M_COUNT.desc()), NONE).named("n");
        var running = WindowField.of(Mid.class, WindowFunction.SUM, Long.class, M_COUNT, List.of(),
                List.of(M_KIND.asc()), ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW).named("s");

        assertThat(grouped(feed(), M_COUNT, ranked, running).build().unique()).isTrue();
        outer(feed()).select(SelectSet.of(M_KIND, M_COUNT, ranked)).groupBy(M_GROUPS).build();
    }

    @Test
    void ac_src_88_a_branch_keeps_its_window_and_a_peer_window_reads_a_combination() {
        var window = WindowField.of(Row.class, WindowFunction.ROW_NUMBER, Long.class, null, List.of(),
                List.of(NAME.asc()), NONE).named("n");
        var branch = SourceQuery.builder(Row.class, ENTITY, ALL.with(window), KEY).build();
        var peers = WindowField.of(Mid.class, WindowFunction.SUM, Long.class, M_ID, List.of(),
                List.of(M_NAME.asc()), RANGE_UNBOUNDED_PRECEDING_TO_CURRENT_ROW).named("p");

        ungrouped(branch.unionAll(branch), peers).build();
        // One level further out the rows are still the combination's.
        var over = ungrouped(branch.unionAll(branch), peers).build();
        var number = WindowField.of(Top.class, WindowFunction.ROW_NUMBER, Long.class, null, List.of(),
                List.of(T_KIND.asc()), NONE).named("n");
        assertThatThrownBy(() -> SourceQuery.builder(Top.class, MIDS, SelectSet.of(T_KIND, T_ID, number),
                PrimaryKey.composite(T_KIND, T_ID), over).build())
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1901));
    }
}
