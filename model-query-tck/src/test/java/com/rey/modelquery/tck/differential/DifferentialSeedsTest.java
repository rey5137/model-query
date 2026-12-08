package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DifferentialSeedsTest {
    @Test
    void ac_qa_08_fixture_uses_the_same_plural_seed_order_and_deduplication_as_comparisons() {
        String plural = "93, -4, 93, 5";
        assertThat(DifferentialSeeds.forFixture(plural, "7"))
                .isEqualTo(DifferentialSeeds.parse(plural))
                .containsExactly(93L, -4L, 5L);
    }

    @Test
    void ac_qa_08_fixture_uses_singular_seed_or_pinned_seeds_without_plural_input() {
        assertThat(DifferentialSeeds.forFixture(null, "-4")).containsExactly(-4L);
        assertThat(DifferentialSeeds.forFixture(null, null)).startsWith(29L, 177L, 266L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "93,", "93,oops"})
    void ac_qa_08_invalid_plural_input_fails_without_a_singular_fallback(String plural) {
        assertThatThrownBy(() -> DifferentialSeeds.parse(plural)).isInstanceOf(NumberFormatException.class);
        assertThatThrownBy(() -> DifferentialSeeds.forFixture(plural, "7")).isInstanceOf(NumberFormatException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "oops"})
    void ac_qa_08_invalid_singular_seed_fails_without_defaulting_to_pinned_seeds(String single) {
        assertThatThrownBy(() -> DifferentialSeeds.forFixture(null, single)).isInstanceOf(NumberFormatException.class);
    }
}
