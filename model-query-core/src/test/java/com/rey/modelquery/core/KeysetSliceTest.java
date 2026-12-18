package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** {@code KeysetSlice} and {@code KeysetSpec} as final classes with derived flags (engine/21 R-PAG-16, R-PAG-21). */
class KeysetSliceTest {

    // AC-PAG-16

    @Test
    void ac_pag_16_the_flags_are_derived_from_the_cursors_and_content_is_copied_unmodifiably() {
        List<String> content = new ArrayList<>(List.of("a", "b"));
        KeysetSlice<String> page = KeysetSlice.of(content, 2, Optional.of("prev"), Optional.of("next"));
        content.add("c"); // the slice copied its content

        assertThat(page.content()).containsExactly("a", "b");
        assertThat(page.size()).isEqualTo(2);
        assertThat(page.previousCursor()).contains("prev");
        assertThat(page.nextCursor()).contains("next");
        assertThat(page.hasPrevious()).isTrue();
        assertThat(page.hasNext()).isTrue();
        assertThatThrownBy(() -> page.content().add("d")).isInstanceOf(UnsupportedOperationException.class);

        KeysetSlice<String> first = KeysetSlice.of(List.of("a"), 10, Optional.empty(), Optional.of("next"));
        assertThat(first.hasPrevious()).isFalse();
        assertThat(first.previousCursor()).isEmpty();
        assertThat(first.hasNext()).isTrue();
        assertThat(first.size()).isEqualTo(10);

        KeysetSlice<String> empty = KeysetSlice.of(List.of(), 10, Optional.empty(), Optional.empty());
        assertThat(empty.hasNext()).isFalse();
        assertThat(empty.hasPrevious()).isFalse();
        assertThat(empty.nextCursor()).isEmpty();
        assertThat(empty.previousCursor()).isEmpty();
    }

    // AC-PAG-16

    @Test
    void ac_pag_16_a_keyset_spec_takes_a_size_in_1_to_max_minus_one_and_a_direction() {
        assertThat(KeysetSpec.first(1).direction()).isEqualTo(KeysetSpec.Direction.FIRST);
        assertThat(KeysetSpec.first(1).hasCursor()).isFalse();
        assertThat(KeysetSpec.first(Integer.MAX_VALUE - 1).size()).isEqualTo(Integer.MAX_VALUE - 1);
        assertMq2001(() -> KeysetSpec.first(0));
        assertMq2001(() -> KeysetSpec.first(-1));
        assertMq2001(() -> KeysetSpec.first(Integer.MAX_VALUE));
        assertMq2001(() -> KeysetSpec.after("anything", Integer.MAX_VALUE));
        assertMq2001(() -> KeysetSpec.before("anything", 0));
    }

    @Test
    void ac_pag_36_last_is_cursorless_and_checks_the_same_size_range_as_first() {
        var last = KeysetSpec.last(Integer.MAX_VALUE - 1).withRowCursors();
        assertThat(last.direction()).isEqualTo(KeysetSpec.Direction.LAST);
        assertThat(last.size()).isEqualTo(Integer.MAX_VALUE - 1);
        assertThat(last.rowCursorsRequested()).isTrue();
        assertThat(last.hasCursor()).isFalse();
        assertThat(last.fingerprint()).isEmpty();
        assertThat(last.values()).isEmpty();
        assertMq2001(() -> KeysetSpec.last(0));
        assertMq2001(() -> KeysetSpec.last(-1));
        assertMq2001(() -> KeysetSpec.last(Integer.MAX_VALUE));
    }

    @Test
    void ac_gql_07_requesting_row_cursors_copies_the_spec_and_preserves_the_position() {
        String cursor = KeysetCursorCodec.encode(new byte[8], new Object[] {42L});
        for (var spec : List.of(KeysetSpec.first(3), KeysetSpec.after(cursor, 4), KeysetSpec.before(cursor, 5))) {
            var copy = spec.withRowCursors();
            assertThat(spec.rowCursorsRequested()).isFalse();
            assertThat(copy.rowCursorsRequested()).isTrue();
            assertThat(copy.withRowCursors().rowCursorsRequested()).isTrue();
            assertThat(copy.direction()).isEqualTo(spec.direction());
            assertThat(copy.size()).isEqualTo(spec.size());
            assertThat(copy.fingerprint()).isEqualTo(spec.fingerprint());
            assertThat(copy.values()).isEqualTo(spec.values());
        }
    }

    @Test
    void ac_pag_37_mutating_decoded_values_cannot_move_either_copy_of_a_boundary() {
        var stamp = java.sql.Timestamp.valueOf("2026-12-18 09:10:11.987654321");
        Object[] expected = {new byte[] {1, 2}, new java.util.Date(1234), java.sql.Date.valueOf("2026-12-18"),
                java.sql.Time.valueOf("09:10:11"), stamp};
        String cursor = KeysetCursorCodec.encode(new byte[8], expected);
        for (var spec : List.of(KeysetSpec.after(cursor, 2), KeysetSpec.before(cursor, 2))) {
            var copy = spec.withRowCursors();
            for (var exposed : List.of(spec, copy)) {
                Object[] values = exposed.values();
                ((byte[]) values[0])[0] = 9;
                for (int i = 1; i < values.length; i++) {
                    ((java.util.Date) values[i]).setTime(0);
                }
                for (var boundary : List.of(spec, copy)) {
                    Object[] actual = boundary.values();
                    assertThat(actual).isEqualTo(expected);
                    for (int i = 1; i < actual.length; i++) {
                        assertThat(actual[i]).isExactlyInstanceOf(expected[i].getClass());
                    }
                    assertThat(((java.sql.Timestamp) actual[4]).getNanos()).isEqualTo(987_654_321);
                }
            }
        }
    }

    @Test
    void ac_gql_07_row_cursors_are_copied_in_order_and_unmodifiable() {
        var rows = List.of("a", "b");
        var cursors = new ArrayList<>(List.of("first", "second"));
        var page = KeysetSlice.of(rows, 2, Optional.empty(), Optional.empty(), cursors);
        cursors.clear();
        assertThat(page.cursors()).containsExactly("first", "second");
        assertThatThrownBy(() -> page.cursors().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(KeysetSlice.of(rows, 2, Optional.empty(), Optional.empty()).cursors()).isEmpty();
    }

    private static void assertMq2001(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ2001));
    }
}
