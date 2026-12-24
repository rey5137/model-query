package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.criteria.JoinType;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** The part of a path the count of a treated root joins, which its treat check reads too (R-COL-35, D-407). */
class JoinKeyTest {

    private static final JoinKey ROOT = JoinKey.root(Object.class);
    private static final Predicate<JoinKey> TO_MANY = key -> key.attribute().equals("items");

    @Test
    void ac_exe_38_a_left_to_one_below_a_treat_counts_only_up_to_the_treat() {
        assertThat(left(treat(ROOT), "owner").counted(TO_MANY)).isEqualTo(ROOT);
        assertThat(left(treat(left(ROOT, "owner")), "card").counted(TO_MANY)).isEqualTo(left(ROOT, "owner"));
        assertThat(treat(left(treat(ROOT), "owner")).counted(TO_MANY)).isEqualTo(ROOT);
    }

    @Test
    void ac_exe_38_a_left_to_many_below_a_treat_counts_with_it_and_nothing_further() {
        JoinKey items = left(treat(ROOT), "items");
        assertThat(items.counted(TO_MANY)).isEqualTo(items);
        assertThat(left(items, "product").counted(TO_MANY)).isEqualTo(items);
        assertThat(left(treat(left(items, "product")), "maker").counted(TO_MANY)).isEqualTo(items);
        JoinKey nested = left(treat(items), "items");
        assertThat(left(nested, "product").counted(TO_MANY)).isEqualTo(nested);
    }

    @Test
    void ac_exe_38_a_to_many_above_the_treat_leaves_the_treat_out() {
        JoinKey product = left(left(ROOT, "items"), "product");
        assertThat(treat(product).counted(TO_MANY)).isEqualTo(product);
    }

    @Test
    void ac_exe_38_a_narrowing_join_anywhere_counts_the_whole_path() {
        for (JoinType type : new JoinType[] {JoinType.INNER, JoinType.RIGHT}) {
            JoinKey above = left(treat(new JoinKey(ROOT, "owner", type, "")), "card");
            JoinKey below = left(new JoinKey(treat(ROOT), "owner", type, ""), "card");
            assertThat(above.counted(TO_MANY)).isEqualTo(above);
            assertThat(below.counted(TO_MANY)).isEqualTo(below);
        }
    }

    private static JoinKey left(JoinKey parent, String attribute) {
        return new JoinKey(parent, attribute, JoinType.LEFT, "");
    }

    private static JoinKey treat(JoinKey parent) {
        return new JoinKey(parent, "Sub", null, "");
    }
}
