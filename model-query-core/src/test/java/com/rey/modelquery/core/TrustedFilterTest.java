package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.criteria.JoinType;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TrustedFilterTest {

    private static final TableField<Item, Item> ROOT = TableField.root(Item.class);
    private static final ColumnField<Item, Item, Long> ID = ColumnField.of(Item.class, ROOT, "id", Long.class);

    @Test
    void ac_src_74_distinguishes_exists_paths_with_the_same_join_key_and_different_on_clauses() {
        var path = TableField.join(ROOT, "children", JoinType.LEFT).as("children");
        var filteredPath = path.on((join, cb) -> cb.disjunction());
        var exists = Condition.exists(Condition.Kind.EXISTS, path, List.of());
        var filteredExists = Condition.exists(Condition.Kind.EXISTS, filteredPath, List.of());
        var filter = new TrustedFilter(Map.of());

        assertThat(filteredPath).isEqualTo(path);
        assertThat(filter.predicates(List.of(exists))).isNotEqualTo(filter.predicates(List.of(filteredExists)));
    }

    @Test
    void ac_src_74_distinguishes_subselect_bindings_when_the_body_is_reused() {
        var upper = QueryParam.of("upper", Long.class);
        var subSelect = SubSelect.of(ID).where(f -> f.compare(ID, Op.LTE, Expr.param(upper)));
        var conditions = List.of(Condition.inSubSelect(Condition.Kind.IN_SUBSELECT, ID, subSelect));
        var clean = new TrustedFilter(Map.of(upper, 102L)).predicates(conditions);
        var duplicate = new TrustedFilter(Map.of(upper, 104L)).predicates(conditions);

        assertThat(clean).isNotEqualTo(duplicate);
    }

    @Test
    void ac_src_74_distinguishes_opaque_predicates_with_the_same_label() {
        var first = Condition.custom("target predicate");
        var second = Condition.custom("target predicate");
        var filter = new TrustedFilter(Map.of());

        assertThat(first).isEqualTo(second);
        assertThat(filter.predicates(List.of(first))).isNotEqualTo(filter.predicates(List.of(second)));
    }

    @Test
    void ac_src_74_unbound_parameter_has_a_distinct_signature() {
        var upper = QueryParam.of("upper", Long.class);
        var conditions = List.of(Condition.compare(ID, Op.LTE, Expr.param(upper)));
        var unbound = new TrustedFilter(Map.of()).predicates(conditions);
        var bound = new TrustedFilter(Map.of(upper, 102L)).predicates(conditions);

        assertThat(unbound).isNotEqualTo(bound);
    }

    static final class Item {}
}
