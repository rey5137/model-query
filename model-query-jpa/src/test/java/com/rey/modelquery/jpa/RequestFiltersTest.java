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
import java.math.BigDecimal;
import java.util.Collections;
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

    @Test
    void ac_gql_11_depth_and_term_limits_span_all_branches_of_one_bind() {
        Map<String, ?> leaf = Map.of("total", Map.of("eq", 1));
        Map<String, ?> group = leaf;
        for (int i = 0; i < 8; i++) group = Map.of("not", group);
        binder.bindValues(group);
        rejects(MqCode.MQ1319, Map.of("or", List.of(group)));
        var half = Map.of("and", Collections.nCopies(32, leaf));
        binder.bindValues(Map.of("or", List.of(half, half)));
        rejects(MqCode.MQ1319, Map.of("or", List.of(half, half, leaf)));
        binder.bindValues(leaf);
    }

    @Test
    void ac_gql_11_typed_operands_require_exact_numeric_conversions() {
        binder.bindValues(Map.of("total", Map.of("in", List.of(1L, new BigDecimal("2.00"), 3.0)),
                "distance", Map.of("eq", 123L), "weight", Map.of("eq", new BigDecimal("0.5"))));
        for (var bad : List.of(1.5, Long.MAX_VALUE, new BigDecimal("1.00000000000000000001"))) {
            rejects(MqCode.MQ1320, Map.of("total", Map.of("in", List.of(1, bad))));
        }
        rejects(MqCode.MQ1320, Map.of("weight", Map.of("eq", 16_777_217)));
        rejects(MqCode.MQ1320, Map.of("distance", Map.of("eq", 9_007_199_254_740_993L)));
        rejects(MqCode.MQ1320, Map.of("active", Map.of("eq", 1)));
        var converter = RequestFilters.over(INDEX, (raw, type) -> {
            assertEquals("one", raw);
            assertEquals(Integer.class, type);
            return 1;
        });
        converter.bindValues(Map.of("total", Map.of("in", List.of("one", 2))));
    }

    @Test
    void ac_gql_11_empty_strings_and_empty_or_invalid_membership_lists_are_malformed() {
        assertAll(
                () -> rejects(MqCode.MQ1319, Map.of("total.gte", Map.of("like", ""))),
                () -> rejects(MqCode.MQ1319, Map.of("total", Map.of("eq", ""))),
                () -> rejects(MqCode.MQ1319, Map.of("total.gte", Map.of("in", List.of("a", "")))),
                () -> rejects(MqCode.MQ1319, Map.of("total.gte", Map.of("notIn", List.of("a", "")))),
                () -> rejects(MqCode.MQ1319, Map.of("total", Map.of("in", List.of()))),
                () -> rejects(MqCode.MQ1319, Map.of("total", Map.of("notIn", List.of()))),
                () -> rejects(MqCode.MQ1319, Map.of("total", Map.of("in", Collections.singletonList(null)))),
                () -> rejects(MqCode.MQ1319, Map.of("total", Map.of("notIn", Collections.singletonList(null)))));
    }

    @Test
    void ac_gql_11_typed_requests_check_shapes_operators_and_names_before_execution() {
        for (var input : List.of(Map.of("and", 1), Map.of("or", List.of(1)), Map.of("not", List.of()),
                Map.of("total", 1), Map.of("total", Map.of()), Map.of("total", Map.of("bad", 1)),
                Map.of("total", Map.of("eq", List.of(1))), Map.of("total", Map.of("in", 1)),
                Map.of("total", Map.of("notIn", List.of(List.of(1)))), Map.of("total", Map.of("isNull", "true")),
                Map.of("total", Collections.singletonMap("ne", null)))) {
            rejects(MqCode.MQ1319, input);
        }
        rejects(MqCode.MQ1321, Map.of("total", Map.of("like", "1")));
        rejects(MqCode.MQ1321, Map.of("data", Map.of("gt", 1)));
        rejects(MqCode.MQ1318, Map.of("page", Map.of("eq", 1)));
        var excluded = RequestFilters.over(INDEX.only(List.of("active")), ValueConverter.standard());
        var error = assertThrows(ModelQueryDefinitionException.class,
                () -> excluded.bindValues(Map.of("total", Map.of("eq", 1))));
        assertEquals(MqCode.MQ1318, error.code());
        var bad = rejects(MqCode.MQ1320, Map.of("total", Map.of("eq", "\n" + "x".repeat(63) + "secret")));
        assertEquals(MqCode.MQ1320.code() + ": " + MqCode.MQ1320.defaultMessage() + " '\\u000a" + "x".repeat(63) + "'",
                bad.getMessage());
    }

    private ModelQueryDefinitionException rejects(MqCode code, Map<String, ?> input) {
        var error = assertThrows(ModelQueryDefinitionException.class, () -> binder.bindValues(input));
        assertEquals(code, error.code());
        return error;
    }

    private ModelQueryDefinitionException fails(MqCode code, String key, String... values) {
        var error = assertThrows(ModelQueryDefinitionException.class, () -> binder.bind(Map.of(key, List.of(values))));
        assertEquals(code, error.code());
        return error;
    }
}
