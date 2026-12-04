package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ChildKeysTest {

    @Test
    void ac_fch_02_duplicates_survive_small_groups_and_hash_promotion() {
        var keys = new ChildKeys();
        var expected = new HashSet<Object>();
        assertThat(keys).isEmpty();
        for (int i = 0; i < 64; i++) {
            String key = "child" + i;
            assertThat(keys.add(key)).isTrue();
            expected.add(key);
            for (int previous = 0; previous <= i; previous++) {
                assertThat(keys.add(new String("child" + previous))).isFalse();
            }
            assertThat(keys).hasSize(expected.size()).containsExactlyInAnyOrderElementsOf(expected);
        }
    }

    @Test
    void ac_fch_02_nulls_hash_collisions_and_separate_parents_keep_set_semantics() {
        var first = new ChildKeys();
        var second = new ChildKeys();
        assertThat(first.add(null)).isTrue();
        assertThat(first.add(null)).isFalse();
        assertThat(first.add("Aa")).isTrue();
        assertThat(first.add("BB")).isTrue();
        IntStream.range(0, 16).forEach(i -> first.add(i));
        assertThat(first.add(null)).isFalse();
        assertThat(first.add(new String("Aa"))).isFalse();
        assertThat(first.add(new String("BB"))).isFalse();
        assertThat(first).hasSize(19);
        assertThat(second).isEmpty();
        assertThat(second.add("Aa")).isTrue();
        assertThat(second.add("Aa")).isFalse();
        assertThat(second).containsExactly("Aa");
    }
}
