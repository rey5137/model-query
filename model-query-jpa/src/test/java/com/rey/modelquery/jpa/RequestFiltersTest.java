package com.rey.modelquery.jpa;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.RequestFilters.ValueConverter;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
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
    void ac_flt_44_an_exposed_reserved_name_fails_every_bind_but_not_bind_values() {
        var index = FieldIndex.builder(Order.class).select(
                ColumnField.of(Order.class, ROOT, "total", int.class).named("page")).build();
        var reserved = RequestFilters.over(index, ValueConverter.standard());
        for (var params : List.of(Map.<String, List<String>>of(), Map.of("page", List.of("1")),
                Map.of("unknown", List.of("1")))) {
            var failure = assertThrows(ModelQueryDefinitionException.class, () -> reserved.bind(params));
            assertEquals(MqCode.MQ1324, failure.code());
            assertAll(() -> assertTrue(failure.getMessage().contains("'page'")),
                    () -> assertTrue(failure.getMessage().contains("reserving(...)")),
                    () -> assertTrue(failure.getMessage().contains("FieldIndex.only(...)")));
        }
        var replaced = assertThrows(ModelQueryDefinitionException.class,
                () -> reserved.reserving("trace", "page").bind(Map.of()));
        assertEquals(MqCode.MQ1324, replaced.code());
        reserved.reserving("trace").bind(Map.of("page", List.of("1")));
        RequestFilters.over(index.only(List.of()), ValueConverter.standard()).bind(Map.of("page", List.of("1")));
        reserved.bindValues(Map.of("page", Map.of("eq", 1)));
        assertFalse(RequestFilters.requestErrors().contains(MqCode.MQ1324));
    }

    @Test
    void ac_flt_45_numbers_over_the_bounds_are_mq1320_on_every_path() {
        var numbers = FieldIndex.builder(Order.class).select(
                ColumnField.of(Order.class, ROOT, "decimal", BigDecimal.class).named("decimal"),
                ColumnField.of(Order.class, ROOT, "integer", BigInteger.class).named("integer"),
                ColumnField.of(Order.class, ROOT, "total", Long.class).named("total")).build();
        var standard = RequestFilters.over(numbers, ValueConverter.standard());
        String widest = "9".repeat(1000);
        standard.bind(Map.of("decimal", List.of(widest), "integer", List.of(widest)));
        standard.bind(Map.of("decimal", List.of("1e1000")));
        standard.bind(Map.of("decimal", List.of("1e-1000")));
        standard.bind(Map.of("decimal", List.of("-0." + widest)));
        standard.bindValues(Map.of("decimal", Map.of("eq", new BigDecimal(widest)),
                "integer", Map.of("eq", new BigInteger(widest))));
        for (String text : List.of("1" + widest, "1e1001", "1e-1001", "1e1000000000", "1e-1000000000")) {
            refused(standard, "decimal", text);
            refusedValue(standard, "decimal", text);
        }
        refused(standard, "integer", "1" + widest);
        refusedValue(standard, "integer", "1" + widest);
        for (Object value : List.of(new BigDecimal("1e1000000000"), new BigDecimal("1e-1000000000"),
                new BigDecimal("1" + widest), new BigInteger("1" + widest))) {
            refusedValue(standard, "decimal", value);
            refusedValue(standard, "integer", value);
            refusedValue(standard, "total", value);
        }
        // A double's exact decimal value has a scale of up to 1,074, so the exact conversion is bounded too.
        refusedValue(standard, "decimal", Double.MIN_VALUE);
        var listed = assertThrows(ModelQueryDefinitionException.class, () -> standard.bindValues(
                Map.of("decimal", Map.of("in", List.of(BigDecimal.ONE, new BigDecimal("1e1001"))))));
        assertEquals(MqCode.MQ1320, listed.code());
        // Long text is refused before the converter parses it; a converter's own huge result is refused too.
        var calls = new AtomicInteger();
        var counting = RequestFilters.over(numbers, (raw, type) -> {
            calls.incrementAndGet();
            return type == BigInteger.class ? BigInteger.TEN.pow(1000) : new BigDecimal("1e1001");
        });
        refused(counting, "decimal", "0".repeat(2101));
        refused(counting, "integer", "0".repeat(2101));
        assertEquals(0, calls.get());
        refused(counting, "decimal", "1");
        refused(counting, "integer", "1");
        standard.bind(Map.of("decimal", List.of("0".repeat(2099) + "1")));
    }

    private static void refused(RequestFilters<Order> binder, String key, String text) {
        var failure = assertThrows(ModelQueryDefinitionException.class,
                () -> binder.bind(Map.of(key, List.of(text))), () -> key + " " + text.length());
        assertEquals(MqCode.MQ1320, failure.code());
    }

    private static void refusedValue(RequestFilters<Order> binder, String key, Object value) {
        var failure = assertThrows(ModelQueryDefinitionException.class,
                () -> binder.bindValues(Map.of(key, Map.of("eq", value))), key);
        assertEquals(MqCode.MQ1320, failure.code());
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
