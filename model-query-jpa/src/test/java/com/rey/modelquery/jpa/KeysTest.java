package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.Row;
import com.rey.modelquery.core.TableField;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/**
 * The key-list clamp: the largest power of two within the IN-list and bind limits, so a provider padding the list to
 * the next power of two stays within them (engine/21 R-PAG-07, api/14 R-WRT-08, D-80). Attribute-value keys retain
 * column order and reject nulls (R-PAG-03).
 */
class KeysTest {

    /** The {@code OTHER} profile's limits (R-VND-06). */
    private final Keys other = new Keys(1_000, 2_000);

    @Test
    void ac_prf_03_the_clamp_is_the_largest_power_of_two_within_the_bind_budget() {
        assertThat(other.clamp(1_500, 1, OptionalInt.empty())).isEqualTo(256); // 500 binds left
        assertThat(other.clamp(1_488, 1, OptionalInt.empty())).isEqualTo(512); // exactly 512 left
        assertThat(other.clamp(0, 3, OptionalInt.empty())).isEqualTo(512); // 666 keys of three columns
    }

    @Test
    void ac_prf_03_the_clamp_is_the_largest_power_of_two_within_the_in_list_limit() {
        assertThat(other.clamp(0, 1, OptionalInt.empty())).isEqualTo(512);
        assertThat(new Keys(1_024, 4_096).clamp(0, 1, OptionalInt.empty())).isEqualTo(1_024);
        assertThat(new Keys(10_000, 100_000).clamp(0, 1, OptionalInt.empty())).isEqualTo(8_192);
    }

    @Test
    void ac_pag_09_a_configured_size_below_the_clamp_is_kept_and_one_above_it_is_clamped() {
        assertThat(other.clamp(0, 1, OptionalInt.of(300))).isEqualTo(300);
        assertThat(other.clamp(0, 1, OptionalInt.of(5_000))).isEqualTo(512);
        assertThat(other.clamp(1_500, 1, OptionalInt.of(300))).isEqualTo(256);
    }

    @Test
    void ac_prf_03_a_statement_whose_own_binds_leave_no_room_still_takes_one_key() {
        assertThat(other.clamp(1_999, 1, OptionalInt.empty())).isEqualTo(1);
        assertThat(other.clamp(2_000, 1, OptionalInt.empty())).isEqualTo(1);
        assertThat(other.clamp(2_500, 2, OptionalInt.of(10))).isEqualTo(1);
    }

    private static final ColumnField<Object, Object, Long> ID =
            ColumnField.of(Object.class, TableField.root(Object.class), "id", Long.class);
    private static final ColumnField<Object, Object, String> CODE =
            ColumnField.of(Object.class, TableField.root(Object.class), "code", String.class);

    @Test
    void ac_pag_03_a_single_key_uses_the_attribute_value_without_model_conversion() {
        assertThat(Keys.keyOf("orders", PrimaryKey.of(ID), row(Map.of(ID, 7L)))).isEqualTo(7L);
    }

    @Test
    void ac_pag_03_a_composite_key_preserves_column_order_and_is_immutable() {
        Object key = Keys.keyOf("orders", PrimaryKey.composite(ID, CODE), row(Map.of(ID, 7L, CODE, "A")));
        assertThat(key).isEqualTo(List.of(7L, "A"));
        assertThatThrownBy(() -> ((List<?>) key).clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void ac_pag_03_single_and_composite_null_keys_keep_mq2201_and_the_column_name() {
        assertThatThrownBy(() -> Keys.keyOf("orders", PrimaryKey.of(ID), row(Map.of())))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2201))
                .hasMessageContaining("orders: primary-key column id is null in a row");
        assertThatThrownBy(() -> Keys.keyOf("orders", PrimaryKey.composite(ID, CODE), row(Map.of(ID, 7L))))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2201))
                .hasMessageContaining("orders: primary-key column code is null in a row");
    }

    private static Row row(Map<ColumnField<?, ?, ?>, Object> values) {
        return (Row) Proxy.newProxyInstance(Row.class.getClassLoader(), new Class<?>[] {Row.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("raw")) {
                        return values.get(args[0]);
                    }
                    throw new AssertionError("Keys must read attribute values through raw");
                });
    }

}
