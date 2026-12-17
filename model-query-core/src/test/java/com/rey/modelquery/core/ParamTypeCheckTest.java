package com.rey.modelquery.core;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ParamTypeCheckTest {

    static final class Order {}

    static final class View {}

    private static final TableField<Order, Order> ROOT = TableField.root(Order.class);
    private static final ColumnField<View, Order, Long> ID = ColumnField.of(View.class, ROOT, "id", Long.class);
    private static final QueryParam<Integer> COUNT = QueryParam.of("count", int.class);
    private static final ExpressionField<View, Integer> INTEGER = Expr.param(COUNT);
    private static final ScalarField<View, Long> WRONG = unchecked(INTEGER);

    @SuppressWarnings("unchecked")
    private static ScalarField<View, Long> unchecked(ScalarField<View, ?> field) {
        return (ScalarField<View, Long>) field;
    }

    private static void refusal(MqCode code, Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void ac_col_74_runtime_fields_in_value_overloads_are_checked() {
        Object param = INTEGER;
        var cases = Expr.cases(View.class, Object.class);
        refusal(MqCode.MQ1514, () -> cases.when(f -> f.eq(ID, 1L), param).orNull());
        var first = cases.when(f -> f.eq(ID, 1L), "first");
        refusal(MqCode.MQ1514, () -> first.when(f -> f.eq(ID, 2L), param));
        refusal(MqCode.MQ1514, () -> first.otherwise(param));
        mismatch(() -> Expr.coalesce((ScalarField) ID, param));
    }

    private static void mismatch(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1514))
                .hasMessageContaining("count: Integer").hasMessageContaining("Long");
    }

    @Test
    void ac_col_74_compare_checks_either_side() {
        assertThatThrownBy(() -> FilterGroup.<View>collect(f -> f.compare(ID, Op.EQ, WRONG)))
                .hasMessageContaining("View.id");
        mismatch(() -> FilterGroup.<View>collect(f -> f.compare(ID, Op.EQ, WRONG)));
        mismatch(() -> FilterGroup.<View>collect(f -> f.compare(WRONG, Op.EQ, ID)));
    }

    @Test
    void ac_col_74_in_checks_each_field_including_named_params() {
        mismatch(() -> FilterGroup.<View>collect(f -> f.in(ID, WRONG, ID)));
        mismatch(() -> FilterGroup.<View>collect(f -> f.in(ID, ID, ID, unchecked(INTEGER.named("quantity")))));
        mismatch(() -> FilterGroup.<View>collect(f -> f.in(WRONG, ID, ID)));
    }

    @Test
    void ac_col_74_not_in_checks_each_field_including_named_params() {
        mismatch(() -> FilterGroup.<View>collect(f -> f.notIn(ID, ID, WRONG)));
        mismatch(() -> FilterGroup.<View>collect(f -> f.notIn(ID, ID, unchecked(INTEGER.named("quantity")), ID)));
        mismatch(() -> FilterGroup.<View>collect(f -> f.notIn(WRONG, ID, ID)));
    }

    @Test
    void ac_col_74_in_and_not_in_check_the_selected_attribute() {
        mismatch(() -> FilterGroup.<View>collect(f -> f.in(WRONG, SubSelect.of(ID))));
        mismatch(() -> FilterGroup.<View>collect(f -> f.notIn(WRONG, SubSelect.of(ID))));
    }

    @Test
    void ac_col_74_null_safe_comparisons_check_either_side() {
        mismatch(() -> FilterGroup.<View>collect(f -> f.distinctFromColumn(ID, WRONG)));
        mismatch(() -> FilterGroup.<View>collect(f -> f.notDistinctFromColumn(WRONG, ID)));
    }

    @Test
    void ac_col_74_coalesce_checks_either_side() {
        mismatch(() -> Expr.coalesce(WRONG, ID));
        mismatch(() -> Expr.coalesce(ID, WRONG));
    }

    @Test
    void ac_col_74_plus() {
        mismatch(() -> Expr.plus(ID, WRONG));
    }

    @Test
    void ac_col_74_minus() {
        mismatch(() -> Expr.minus(WRONG, ID));
    }

    @Test
    void ac_col_74_times() {
        mismatch(() -> Expr.times(ID, WRONG));
    }

    @Test
    void ac_col_74_divided_by_precedes_integral_division() {
        mismatch(() -> Expr.dividedBy(ID, WRONG));
    }

    @Test
    void ac_col_74_each_case_field_branch_uses_the_declared_type() {
        var cases = Expr.cases(View.class, Long.class);
        mismatch(() -> cases.when(f -> f.eq(ID, 1L), WRONG));
        var first = cases.when(f -> f.eq(ID, 1L), ID);
        mismatch(() -> first.when(f -> f.eq(ID, 2L), WRONG));
        mismatch(() -> first.otherwise(WRONG));
    }

    @Test
    void ac_col_74_operator_without_value_type_ties_both_sides() {
        FilterOperator<Long, Long> same = FilterOperator.of("same", (ctx, a, b) -> ctx.cb().equal(a, b));
        mismatch(() -> FilterGroup.<View>collect(f -> f.op(same, ID, WRONG)));
        mismatch(() -> FilterGroup.<View>collect(f -> f.op(same, WRONG, ID)));
    }

    @Test
    void ac_col_74_typed_operator_uses_value_type_before_rendering() {
        FilterOperator<Integer, Long> typed = FilterOperator.of("typed", Long.class, (ctx, a, b) -> null);
        mismatch(() -> FilterGroup.<View>collect(f -> f.op(typed, INTEGER, WRONG)));
        FilterGroup.<View>collect(f -> f.op(typed, INTEGER, Expr.param(QueryParam.of("limit", Long.class))));
    }

    @Test
    void ac_col_74_converted_column_uses_boxed_attribute_and_keeps_mq1001_priority() {
        var cents = ColumnField.of(View.class, ROOT, "total", Long.class, int.class,
                new ColumnConverter<Long, Integer>() {
                    @Override
                    public Long toModel(Integer value) {
                        return value.longValue();
                    }

                    @Override
                    public Integer toAttribute(Long value) {
                        return value.intValue();
                    }
                });
        ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID))
                .where(f -> f.compare(cents, Op.EQ, WRONG).in(WRONG, SubSelect.of(cents))).bind(COUNT, 1).build();
        // A matching param does not lift the separate ban on converted columns in computations.
        assertThatThrownBy(() -> Expr.coalesce(cents, WRONG))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1501));
        ExpressionField<View, Long> model = Expr.param(QueryParam.of("model", Long.class));
        refusal(MqCode.MQ1001, () -> FilterGroup.<View>collect(f -> f.in(cents, model, cents)));
        refusal(MqCode.MQ1001, () -> FilterGroup.<View>collect(f -> f.notIn(cents, cents, model)));
        refusal(MqCode.MQ1501, () -> Expr.plus(cents, model));
        refusal(MqCode.MQ1501, () -> Expr.minus(cents, model));
        refusal(MqCode.MQ1501, () -> Expr.times(cents, model));
        refusal(MqCode.MQ1501, () -> Expr.dividedBy(cents, model));
        assertThatThrownBy(() -> FilterGroup.<View>collect(f -> f.compare(cents, Op.EQ, model)))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1001));
    }

    @Test
    void ac_col_74_untyped_positions_and_mixed_arithmetic_stay_open() {
        ScalarField<View, ?> wildcard = INTEGER;
        Expr.function("test", String.class, wildcard, ID);
        Expr.plus(ID, INTEGER, Long.class);
        Expr.minus(ID, INTEGER, Long.class);
        Expr.times(ID, INTEGER, Long.class);
        Expr.dividedBy(Expr.<View, Double>value(1.0), INTEGER, Double.class);
        var key = INTEGER.named("quantity");
        ModelQuery.builder(ROOT, row -> new View()).select(SelectSet.of(ID, key))
                .groupBy(SelectSet.of(ID, key)).orderBy(key.asc()).bind(COUNT, 1).build();
    }
}
