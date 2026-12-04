package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.Tuple;
import java.lang.reflect.Proxy;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Column identity is a fast path; equal descriptors retain the same row contract (R-COL-10). */
class RowSelectionReadTest {

    static final class Order {}

    static final class OrderView {}

    private static final TableField<Order, Order> ROOT = TableField.root(Order.class);
    private static final ColumnField<OrderView, Order, Long> ID =
            ColumnField.of(OrderView.class, ROOT, "id", Long.class);

    @Test
    void ac_col_06_selected_and_equal_descriptors_read_tuple_and_materialized_rows() {
        RowSelection selection = RowSelection.of(List.of(ID));
        var equal = ColumnField.of(OrderView.class, ROOT, "id", Long.class);
        var missing = ColumnField.of(OrderView.class, ROOT, "missing", Long.class);
        assertThat(equal).isEqualTo(ID).isNotSameAs(ID);
        Tuple tuple = (Tuple) Proxy.newProxyInstance(Tuple.class.getClassLoader(), new Class<?>[] {Tuple.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("get") && args[0].equals("c0")) {
                        return 7L;
                    }
                    throw new AssertionError("Expected a read by alias: " + method.getName());
                });
        for (Row row : List.of(selection.row(tuple), selection.row(column -> 7L))) {
            assertThat(row.get(ID)).isEqualTo(7L);
            assertThat(row.raw(equal)).isEqualTo(7L);
            assertThat(row.get(equal)).isEqualTo(7L);
            assertThat(row.isSelected(equal)).isTrue();
            assertThat(row.isSelected(missing)).isFalse();
            assertThat(row.raw(missing)).isNull();
        }
        assertThat(selection.fields()).containsExactly(ID);
    }
}
