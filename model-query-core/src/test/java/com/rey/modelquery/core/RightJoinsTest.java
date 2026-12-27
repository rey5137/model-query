package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.Condition.Kind;
import jakarta.persistence.criteria.JoinType;
import java.util.List;
import org.junit.jupiter.api.Test;

class RightJoinsTest {
    private static final TableField<Order, Order> ROOT = TableField.root(Order.class);
    private static final TableField<Order, Order> NEXT = TableField.join(ROOT, "next", JoinType.RIGHT);
    private static final ColumnField<Object, Order, Integer> ID =
            ColumnField.of(Object.class, ROOT, "id", Integer.class);
    private static final ColumnField<Object, Order, Integer> OTHER =
            ColumnField.of(Object.class, NEXT, "id", Integer.class);

    private static class Order {}

    @Test
    void ac_flt_63_missing_root_can_rule_out_either_truth_value() {
        for (Kind kind : Kind.values()) {
            Condition term = switch (kind) {
                case AND, OR, NOT -> Condition.group(kind, List.of(Condition.of(Kind.IS_NOT_NULL, ID, List.of())));
                case EXISTS, NOT_EXISTS -> Condition.exists(kind, NEXT, List.of());
                case IN_SUBSELECT, NOT_IN_SUBSELECT -> Condition.inSubSelect(kind, ID, SubSelect.of(ID));
                case EXISTS_SUBSELECT, NOT_EXISTS_SUBSELECT ->
                        Condition.existsSubSelect(kind, SubSelect.of(ID), List.of());
                case COMPARE -> Condition.compare(OTHER, Op.EQ, ID);
                case NOT_DISTINCT_FROM_COLUMN, DISTINCT_FROM_COLUMN -> Condition.nullSafe(kind, ID, OTHER);
                case IN_FIELDS, NOT_IN_FIELDS -> Condition.inFields(kind, ID, List.of(OTHER));
                case OPERATOR -> Condition.operator(FilterOperator.of("same", (ctx, a, b) -> a.isNull()), ID, 1);
                case CUSTOM -> Condition.custom("test");
                default -> Condition.of(kind, ID, List.of(1));
            };
            switch (kind) {
                case COMPARE, EQ, GT, GTE, LT, LTE, RANGE, BETWEEN, LIKE, LIKE_IGNORE_CASE, EQ_IGNORE_CASE,
                        IN_FIELDS, IN -> check(term, true, true);
                case EXISTS, IS_NOT_NULL, IN_SUBSELECT, NOT_DISTINCT_FROM, AND, OR -> check(term, true, false);
                case NOT_EXISTS, IS_NULL, NE, NOT_IN, NOT_IN_FIELDS, NOT_IN_SUBSELECT, DISTINCT_FROM, NOT ->
                        check(term, false, true);
                case NOT_DISTINCT_FROM_COLUMN, DISTINCT_FROM_COLUMN, EXISTS_SUBSELECT, NOT_EXISTS_SUBSELECT,
                        CUSTOM, OPERATOR, OF_TYPE, NOT_OF_TYPE -> check(term, false, false);
            }
        }
    }

    @Test
    void ac_flt_63_only_proven_terms_rule_out_an_unmatched_row() {
        check(Condition.of(Kind.IN, OTHER, List.of()), true, false);
        check(Condition.of(Kind.DISTINCT_FROM, ID, List.of()), true, false);
        check(Condition.of(Kind.NOT_DISTINCT_FROM, ID, List.of()), false, true);
        check(Condition.compare(OTHER, Op.NE, OTHER), false, false);
        Condition root = Condition.of(Kind.GT, ID, List.of(1));
        Condition joined = Condition.of(Kind.GT, OTHER, List.of(1));
        Condition either = Condition.group(Kind.OR, List.of(root, joined));
        check(either, false, true);
        check(not(either), true, false);
        check(Condition.group(Kind.OR, List.of(not(either), root)), true, true);
        assertThat(RightJoins.requiresRoot(List.of(either, root))).isTrue();
    }

    private static void check(Condition term, boolean whenTrue, boolean whenFalse) {
        assertThat(RightJoins.requiresRoot(List.of(term))).as("%s true", term.kind()).isEqualTo(whenTrue);
        assertThat(RightJoins.requiresRoot(List.of(not(term)))).as("%s false", term.kind()).isEqualTo(whenFalse);
    }

    private static Condition not(Condition term) {
        return Condition.group(Kind.NOT, List.of(term));
    }
}
