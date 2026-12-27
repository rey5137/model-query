package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ModelDeleteTest {
    static class Owner {}

    private static final TableField<Owner, Owner> ROOT = TableField.root(Owner.class);
    private static final ColumnField<Long, Owner, Long> ID = ColumnField.of(Long.class, ROOT, "id", Long.class);
    private static final FilterOperator<Long, Long> SAME = FilterOperator.of("same",
            (ctx, left, right) -> ctx.cb().equal(left, right));

    @Test
    void ac_wrt_61_opaque_renderers_are_found_even_under_negation_or_disjunction() {
        var rows = ModelDelete.builder(ROOT).primaryKey(PrimaryKey.of(ID));
        assertThat(rows.where(f -> f.not(g -> g.or(a -> a.eq(ID, 1L),
                b -> b.add((ctx, cb) -> cb.conjunction())))).build().hasOpaqueFilter(Set.of())).isTrue();
        assertThat(rows.where(f -> f.isolated("all", ROOT, (root, cb) -> cb.conjunction()))
                .build().hasOpaqueFilter(Set.of())).isTrue();
        assertThat(rows.whereKeys(List.of(1L)).where(f -> f.op(SAME, ID, 1L)).build()
                .hasOpaqueFilter(Set.of())).isTrue();
        assertThat(rows.where(f -> f.or(a -> a.eq(ID, 1L), b -> b.gt(ID, 2L))).build()
                .hasOpaqueFilter(Set.of())).isFalse();
        assertThat(rows.all().build().hasOpaqueFilter(Set.of())).isFalse();
    }

    @Test
    void ac_wrt_61_only_explicit_functions_make_plain_expressions_opaque() {
        var rows = ModelDelete.builder(ROOT).primaryKey(PrimaryKey.of(ID));
        var count = Expr.function("tag_count", Long.class, ID);
        var builtIn = Expr.plus(Expr.coalesce(ID, 0L), 1L);
        assertThat(rows.where(f -> f.compare(ID, Op.EQ, builtIn)).build().hasOpaqueFilter(Set.of())).isFalse();
        assertThat(rows.where(f -> f.compare(ID, Op.EQ, Expr.plus(count, 1L))).build()
                .hasOpaqueFilter(Set.of())).isTrue();
        assertThat(rows.where(f -> f.in(ID, builtIn, count)).build().hasOpaqueFilter(Set.of())).isTrue();
        var flag = Expr.cases(Long.class, Long.class).when(g -> g.gt(count, 0L), 1L).otherwise(0L);
        assertThat(rows.where(f -> f.eq(flag, 1L)).build().hasOpaqueFilter(Set.of())).isTrue();
    }

    @Test
    void ac_wrt_61_formula_paths_include_expression_and_set_operands_but_only_when_read() {
        var count = ColumnField.of(Long.class, ROOT, "part.total", Long.class);
        var rows = ModelDelete.builder(ROOT).primaryKey(PrimaryKey.of(ID));
        var formulas = Set.of("part.total");
        var reading = rows.where(f -> f.gt(count, 0L)).build();
        assertThat(reading.hasOpaqueFilter(Set.of("part"))).isTrue();
        assertThat(reading.hasOpaqueFilter(Set.of("par", "part.tot", "part.totalled"))).isFalse();
        assertThat(rows.where(f -> f.eq(ID, 1L)).build().hasOpaqueFilter(formulas)).isFalse();
        assertThat(rows.where(f -> f.compare(ID, Op.LT, Expr.plus(count, 1L))).build()
                .hasOpaqueFilter(formulas)).isTrue();
        assertThat(rows.where(f -> f.in(ID, count, ID)).build().hasOpaqueFilter(formulas)).isTrue();
    }
}
