package com.rey.modelquery.jpa;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.RequestFilters.ValueConverter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RequestFiltersTest {
    private static final class Order {}

    private static final TableField<Order, Order> ROOT = TableField.root(Order.class);
    private static final FieldIndex<Order> INDEX = FieldIndex.builder(Order.class).select(
            ColumnField.of(Order.class, ROOT, "total", int.class).named("total"),
            ColumnField.of(Order.class, ROOT, "label", String.class).named("total.gte"),
            ColumnField.of(Order.class, ROOT, "active", Boolean.class).named("active"),
            ColumnField.of(Order.class, ROOT, "weight", float.class).named("weight"),
            ColumnField.of(Order.class, ROOT, "distance", double.class).named("distance"),
            ColumnField.of(Order.class, ROOT, "uuid", UUID.class).named("uuid"),
            ColumnField.of(Order.class, ROOT, "data", Object.class).named("data")).build();
    private final RequestFilters<Order> binder = RequestFilters.over(INDEX, ValueConverter.standard());

    @Test
    void ac_flt_41_dotted_name_and_range_use_distinct_types() {
        binder.bind(Map.of("total.gte", List.of("text"), "total[gte]", List.of("10")));
        fails(MqCode.MQ1320, "total[gte]", "text");
        for (String op : List.of("eq", "in", "ne", "notIn")) {
            binder.bind(Map.of("total[" + op + "]", List.of("1,2", "3")));
        }
        binder.bind(Map.of("data[isNull]", List.of("true"), "active[isNull]", List.of("false")));
    }

    @Test
    void ac_flt_42_reserved_keys_are_replaced_on_a_copy() {
        binder.reserving("trace").bind(Map.of("trace", List.of("1")));
        var page = Map.of("page", List.of("1"), "size", List.of("5"), "sort", List.of("id"));
        var failure = assertThrows(ModelQueryDefinitionException.class, () -> binder.reserving("trace").bind(page));
        assertEquals(MqCode.MQ1318, failure.code());
        binder.bind(page);
        fails(MqCode.MQ1318, "trace", "1");
    }

    @Test
    void ac_flt_42_unknown_and_excluded_names_are_indistinguishable() {
        var narrow = RequestFilters.over(INDEX.only(List.of("active")), ValueConverter.standard());
        var missing = RequestFilters.over(FieldIndex.builder(Order.class).select(
                ColumnField.of(Order.class, ROOT, "weight", float.class).named("weight"),
            ColumnField.of(Order.class, ROOT, "distance", double.class).named("distance"),
            ColumnField.of(Order.class, ROOT, "uuid", UUID.class).named("uuid"),
            ColumnField.of(Order.class, ROOT, "data", Object.class).named("data")).build(),
                ValueConverter.standard());
        var params = Map.of("total", List.of("1"));
        var excluded = assertThrows(ModelQueryDefinitionException.class, () -> narrow.bind(params));
        var unknown = assertThrows(ModelQueryDefinitionException.class, () -> missing.bind(params));
        assertEquals(MqCode.MQ1318, excluded.code());
        assertEquals(unknown.getMessage(), excluded.getMessage());
        assertEquals(Set.of(MqCode.MQ1318, MqCode.MQ1319, MqCode.MQ1320, MqCode.MQ1321),
                RequestFilters.requestErrors());
    }

    @Test
    void ac_flt_42_malformed_keys_and_lists() {
        for (String key : List.of("", "total[x]", "total[", "total[]", "total[eq]x", "total[eq][eq]", "total]")) {
            fails(MqCode.MQ1319, key, "1");
        }
        fails(MqCode.MQ1319, "total");
        for (String value : List.of("", ",1", "1,,2", "1,")) fails(MqCode.MQ1319, "total", value);
        for (String op : List.of("gt", "gte", "lt", "lte", "like", "isNull")) {
            fails(MqCode.MQ1319, "total.gte[" + op + "]", "true", "false");
            fails(MqCode.MQ1319, "total.gte[" + op + "]", "true,false");
        }
        fails(MqCode.MQ1319, "data[isNull]", "null");
    }

    @Test
    void ac_flt_42_rejects_overflow_and_oversized_uuid_components() {
        assertAll(
                () -> fails(MqCode.MQ1320, "weight", "1e39"),
                () -> fails(MqCode.MQ1320, "distance", "1e309"),
                () -> fails(MqCode.MQ1320, "uuid", "100000000-0-0-0-1"));
    }

    @Test
    void ac_flt_42_type_errors_and_bounded_messages() {
        fails(MqCode.MQ1321, "total[like]", "1");
        fails(MqCode.MQ1321, "data[gt]", "1");
        fails(MqCode.MQ1320, "data", "1");
        fails(MqCode.MQ1320, "active", "TRUE");
        fails(MqCode.MQ1320, "total", "1,bad");
        var wrong = RequestFilters.over(INDEX, (raw, type) -> raw);
        var failure = assertThrows(ModelQueryDefinitionException.class,
                () -> wrong.bind(Map.of("total", List.of("1"))));
        assertEquals(MqCode.MQ1320, failure.code());
        var bad = fails(MqCode.MQ1320, "total", "\n" + "x".repeat(63) + "secret");
        assertEquals(MqCode.MQ1320.code() + ": " + MqCode.MQ1320.defaultMessage() + " '\\u000a" + "x".repeat(63) + "'",
                bad.getMessage());
    }

    private ModelQueryDefinitionException fails(MqCode code, String key, String... values) {
        var error = assertThrows(ModelQueryDefinitionException.class, () -> binder.bind(Map.of(key, List.of(values))));
        assertEquals(code, error.code());
        return error;
    }
}
