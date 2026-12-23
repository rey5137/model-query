package com.rey.modelquery.core;

import static com.rey.modelquery.annotations.WindowFrame.NONE;
import static com.rey.modelquery.annotations.WindowFrame.RANGE_UNBOUNDED_PRECEDING_TO_CURRENT_ROW;
import static com.rey.modelquery.annotations.WindowFrame.RANGE_UNBOUNDED_PRECEDING_TO_UNBOUNDED_FOLLOWING;
import static com.rey.modelquery.annotations.WindowFrame.ROWS_CURRENT_ROW_TO_UNBOUNDED_FOLLOWING;
import static com.rey.modelquery.annotations.WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW;
import static com.rey.modelquery.annotations.WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_UNBOUNDED_FOLLOWING;
import static com.rey.modelquery.annotations.WindowFunction.AVG;
import static com.rey.modelquery.annotations.WindowFunction.COUNT;
import static com.rey.modelquery.annotations.WindowFunction.DENSE_RANK;
import static com.rey.modelquery.annotations.WindowFunction.FIRST_VALUE;
import static com.rey.modelquery.annotations.WindowFunction.LAG;
import static com.rey.modelquery.annotations.WindowFunction.LAST_VALUE;
import static com.rey.modelquery.annotations.WindowFunction.LEAD;
import static com.rey.modelquery.annotations.WindowFunction.MAX;
import static com.rey.modelquery.annotations.WindowFunction.MIN;
import static com.rey.modelquery.annotations.WindowFunction.RANK;
import static com.rey.modelquery.annotations.WindowFunction.ROW_NUMBER;
import static com.rey.modelquery.annotations.WindowFunction.SUM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/**
 * The core rule a window follows before it is rendered: which functions need a total order, and what the engine
 * appends to give them one (spec api/17 R-SRC-04, R-GEN-38). The rendered SQL of each function and frame is pinned by
 * the TCK's AC-SRC-05 case; this pins the rule the append is decided by.
 */
class WindowFieldTest {

    static class Base {
        String inherited;
        @jakarta.persistence.Convert
        String inheritedPlain;
    }

    static class Address {
        String street;
        String city;
    }

    @jakarta.persistence.Convert(attributeName = "inherited")
    @jakarta.persistence.Convert(attributeName = "inheritedPlain", disableConversion = true)
    static final class Entity extends Base {
        Long id;
        Double amount;
        Float rate;
        LocalDateTime placedAt;
        WindowFrame frame;
        String status;
        @jakarta.persistence.Convert(disableConversion = true)
        String plain;
        @jakarta.persistence.Convert(attributeName = "street")
        Address address;
        @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
        WindowFrame text;
        @jakarta.persistence.Enumerated
        WindowFrame ordinal;
        @jakarta.persistence.Temporal(jakarta.persistence.TemporalType.DATE)
        java.util.Date day;
        @jakarta.persistence.Temporal(jakarta.persistence.TemporalType.TIME)
        java.util.Date time;

        @jakarta.persistence.Convert
        String converted;
    }

    static final class Source {}

    private static final TableField<Entity, Entity> ROOT = TableField.root(Entity.class);
    private static final ColumnField<Source, Entity, Long> ID =
            ColumnField.of(Source.class, ROOT, "id", Long.class).named("id");
    private static final ColumnField<Source, Entity, String> STATUS =
            ColumnField.of(Source.class, ROOT, "status", String.class).named("status");
    private static final ColumnField<Source, Entity, LocalDateTime> PLACED_AT =
            ColumnField.of(Source.class, ROOT, "placedAt", LocalDateTime.class).named("placedAt");
    private static final ColumnField<Source, Entity, BigDecimal> TOTAL =
            ColumnField.of(Source.class, ROOT, "total", BigDecimal.class).named("total");

    /** A window over the source's statuses, ordered as {@code window}'s own {@code orderBy} says. */
    private static WindowField<Source, Long> window(WindowFunction function, WindowFrame frame) {
        return WindowField.of(Source.class, function, Long.class, ID, List.of(STATUS), List.of(PLACED_AT.asc()),
                frame).named("w");
    }

    static class PropertyEntity {
        private WindowFrame text;
        private WindowFrame ordinal;

        @jakarta.persistence.Id
        public Long getId() { return 1L; }

        @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
        public WindowFrame getText() { return text; }

        @jakarta.persistence.Enumerated
        public WindowFrame getOrdinal() { return ordinal; }
    }

    @Test
    void ac_src_76_property_access_uses_the_persistent_getter() {
        var table = TableField.root(PropertyEntity.class);
        var text = ColumnField.of(Source.class, table, "text", WindowFrame.class);
        var ordinal = ColumnField.of(Source.class, table, "ordinal", WindowFrame.class);
        var lag = WindowField.of(Source.class, LAG, WindowFrame.class, text, List.of(), List.of(text.asc()), NONE);
        lag.withFallback(text);
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback(ordinal));
    }

    @jakarta.persistence.Access(jakarta.persistence.AccessType.PROPERTY)
    static class MixedAccess {
        @jakarta.persistence.Access(jakarta.persistence.AccessType.FIELD)
        @jakarta.persistence.Convert
        String encoded;

        public String getEncoded() { return encoded; }

        public String getPlain() { return ""; }
    }

    @Test
    void ac_src_76_member_access_overrides_class_access_and_missing_paths_are_unsafe() {
        var table = TableField.root(MixedAccess.class);
        var plain = ColumnField.of(Source.class, table, "plain", String.class);
        var lag = WindowField.of(Source.class, LAG, String.class, plain, List.of(), List.of(plain.asc()), NONE);
        lag.withFallback("x");
        for (String path : List.of("encoded", "missing")) {
            var column = ColumnField.of(Source.class, table, path, String.class);
            assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback(column));
            assertThatIllegalArgumentException().isThrownBy(() -> WindowField.of(Source.class, LAG,
                    String.class, column, List.of(), List.of(plain.asc()), NONE).withFallback("x"));
        }
    }

    @Test
    void ac_src_76_source_aliases_retain_the_mapping_of_columns_and_windows() {
        var table = TableField.source(Source.class);
        var text = ColumnField.of(Source.class, ROOT, "text", WindowFrame.class).named("label");
        var ordinal = ColumnField.of(Source.class, ROOT, "ordinal", WindowFrame.class).named("number");
        var inner = WindowField.of(Source.class, LAG, WindowFrame.class, text, List.of(), List.of(ID.asc()), NONE);
        var label = ColumnField.over(Entity.class, table, text).named("renamed");
        var number = ColumnField.over(Entity.class, table, ordinal);
        var lag = WindowField.of(Entity.class, LAG, WindowFrame.class, label, List.of(), List.of(label.asc()), NONE);
        lag.withFallback(ColumnField.over(Entity.class, table, inner.named("previous")));
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback(number));
    }

    @Test
    void ac_src_76_first_by_keeps_the_selected_mapping() {
        var encoded = ColumnField.of(Source.class, ROOT, "converted", String.class);
        var first = Agg.firstBy(encoded, ID.asc());
        var lag = WindowField.of(Source.class, LAG, String.class, first, List.of(), List.of(ID.asc()), NONE);
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback("x"));
    }

    private static Expression<?> operand() {
        return (Expression<?>) Proxy.newProxyInstance(Expression.class.getClassLoader(),
                new Class<?>[] {Expression.class}, (proxy, method, args) -> Long.class);
    }

    @Test
    void ac_src_76_fixed_results_accept_only_the_declared_type_or_its_primitive() {
        for (var fn : List.of(ROW_NUMBER, RANK, DENSE_RANK, WindowFunction.NTILE, COUNT,
                WindowFunction.PERCENT_RANK, WindowFunction.CUME_DIST, AVG)) {
            boolean floating = fn == WindowFunction.PERCENT_RANK || fn == WindowFunction.CUME_DIST || fn == AVG;
            Class<?> wrong = floating ? Long.class : Double.class;
            Class<?> primitive = floating ? double.class : long.class;
            var argument = fn == COUNT || fn == AVG ? ID : null;
            var frame = argument == null ? NONE : ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW;
            assertThatExceptionOfType(ModelQueryDefinitionException.class).isThrownBy(() ->
                    WindowField.of(Source.class, fn, wrong, argument, List.of(), List.of(ID.asc()), frame))
                    .withMessageContaining("Source." + fn).withMessageContaining(wrong.getSimpleName())
                    .satisfies(error -> assertThat(error.code()).isEqualTo(MqCode.MQ3032));
            assertThat(WindowField.of(Source.class, fn, primitive, argument, List.of(), List.of(ID.asc()), frame)
                    .type()).isEqualTo(floating ? Double.class : Long.class);
        }
    }

    private static void wrongType(String returned, String declared, ThrowingCallable definition) {
        assertThatExceptionOfType(ModelQueryDefinitionException.class).isThrownBy(definition)
                .withMessageContaining("returns " + returned + ", field is " + declared)
                .satisfies(error -> assertThat(error.code()).isEqualTo(MqCode.MQ3032));
    }

    private static <C> WindowField<Source, C> over(WindowFunction fn, Class<C> type, SelectField<Source, ?> argument) {
        boolean offset = fn == LAG || fn == LEAD;
        return WindowField.of(Source.class, fn, type, argument, List.of(), List.of(ID.asc()),
                offset ? NONE : ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW);
    }

    private static <C extends Number> ColumnField<Source, Entity, C> number(Class<C> type) {
        return ColumnField.of(Source.class, ROOT, "number", type);
    }

    @Test
    void ac_src_89_a_value_function_or_an_extremum_returns_its_arguments_type() {
        for (var fn : List.of(LAG, LEAD, FIRST_VALUE, LAST_VALUE, WindowFunction.NTH_VALUE, MIN, MAX)) {
            wrongType("Long", "String", () -> over(fn, String.class, ID));
            wrongType("Long", "Integer", () -> over(fn, int.class, ID));
            wrongType("Long", "Integer", () -> over(fn, Integer.class, Agg.<Source>count(ROOT)));
            assertThat(over(fn, Long.class, ID).type()).isEqualTo(Long.class);
            assertThat(over(fn, long.class, ID).type()).isEqualTo(Long.class);
            assertThat(over(fn, Long.class, Agg.<Source>count(ROOT)).type()).isEqualTo(Long.class);
        }
    }

    @Test
    void ac_src_89_a_sum_returns_what_the_processor_gives_it() {
        wrongType("Long", "Integer", () -> over(SUM, Integer.class, number(Integer.class)));
        wrongType("Long", "Short", () -> over(SUM, Short.class, number(Short.class)));
        wrongType("Long", "BigDecimal", () -> over(SUM, BigDecimal.class, ID));
        wrongType("BigDecimal", "Double", () -> over(SUM, Double.class, TOTAL));
        for (var narrow : List.of(Integer.class, Short.class, Byte.class, Long.class)) {
            assertThat(over(SUM, long.class, number(narrow)).type()).isEqualTo(Long.class);
        }
        assertThat(over(SUM, BigDecimal.class, TOTAL).type()).isEqualTo(BigDecimal.class);
        assertThat(over(SUM, Double.class, number(Double.class)).type()).isEqualTo(Double.class);
        for (var other : List.of(STATUS, number(Float.class), number(java.math.BigInteger.class))) {
            assertThatExceptionOfType(ModelQueryDefinitionException.class)
                    .isThrownBy(() -> over(SUM, other.type(), other))
                    .withMessageContaining("Source.SUM over " + other.type().getSimpleName() + " is not supported")
                    .satisfies(error -> assertThat(error.code()).isEqualTo(MqCode.MQ3032));
        }
    }

    @Test
    void ac_src_89_a_converted_argument_is_read_as_either_of_its_types() {
        ColumnField<Source, Entity, String> cents = ColumnField.of(Source.class, ROOT, "cents", String.class,
                Integer.class, new OrderedColumnConverter<String, Integer>() {
                    @Override
                    public String toModel(Integer attribute) {
                        return attribute.toString();
                    }

                    @Override
                    public Integer toAttribute(String model) {
                        return Integer.valueOf(model);
                    }
                });
        for (var argument : List.of(cents, Agg.firstBy(cents, ID.asc()))) {
            assertThat(over(LAG, String.class, argument).type()).isEqualTo(String.class);
            assertThat(over(LAG, Integer.class, argument).type()).isEqualTo(Integer.class);
            wrongType("String", "Long", () -> over(LAG, Long.class, argument));
        }
        assertThat(over(SUM, Long.class, cents).type()).isEqualTo(Long.class);
        wrongType("Long", "Integer", () -> over(SUM, Integer.class, cents));
    }

    @Test
    void ac_src_89_a_window_without_an_argument_is_still_checked_where_it_is_rendered() {
        assertThat(over(LAG, Long.class, null).type()).isEqualTo(Long.class);
        assertThat(over(SUM, Long.class, null).type()).isEqualTo(Long.class);
    }

    @Test
    void ac_src_76_primitive_results_round_trip_through_source_columns() {
        var table = TableField.source(Source.class);
        var rank = WindowField.of(Source.class, RANK, long.class, null, List.of(), List.of(ID.asc()), NONE);
        var boxed = WindowField.of(Source.class, RANK, Long.class, null, List.of(), List.of(ID.asc()), NONE);
        assertThat(rank).isEqualTo(boxed).hasSameHashCodeAs(boxed);
        assertThat(ColumnField.over(Entity.class, table, rank.named("rank")).toModel(1L)).isEqualTo(1L);

        var percent = WindowField.of(Source.class, WindowFunction.PERCENT_RANK, double.class, null,
                List.of(), List.of(ID.asc()), NONE);
        assertThat(ColumnField.over(Entity.class, table, percent.named("percent")).toModel(0.5)).isEqualTo(0.5);

        var lag = WindowField.of(Source.class, LAG, long.class, ID, List.of(), List.of(ID.asc()), NONE);
        assertThat(lag.type()).isEqualTo(Long.class);
    }

    @Test
    void ac_src_76_the_source_key_cannot_replace_a_required_written_order() {
        for (var fn : WindowFunction.values()) {
            boolean aggregate = List.of(COUNT, SUM, AVG, MIN, MAX).contains(fn);
            Class<?> type = switch (fn) {
                case PERCENT_RANK, CUME_DIST, AVG -> Double.class;
                default -> Long.class;
            };
            var argument = switch (fn) {
                case ROW_NUMBER, RANK, DENSE_RANK, NTILE, PERCENT_RANK, CUME_DIST -> null;
                default -> ID;
            };
            var frame = aggregate || List.of(FIRST_VALUE, LAST_VALUE, WindowFunction.NTH_VALUE).contains(fn)
                    ? ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW : NONE;
            assertThatExceptionOfType(ModelQueryDefinitionException.class).isThrownBy(() ->
                    WindowField.of(Source.class, fn, type, argument, List.of(ID), List.of(), frame))
                    .withMessageContaining("Source." + fn).withMessageContaining("orderBy")
                    .satisfies(error -> assertThat(error.code()).isEqualTo(MqCode.MQ3032));
            if (aggregate) {
                for (var allowed : List.of(NONE, RANGE_UNBOUNDED_PRECEDING_TO_CURRENT_ROW)) {
                    assertThat(WindowField.of(Source.class, fn, type, ID, List.of(), List.of(), allowed)
                            .orderedColumns()).isEmpty();
                }
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void ac_src_05_direct_expressions_require_the_extended_hook_only_for_extended_windows() {
        var value = (Expression<Long>) operand();
        var cb = criteria(value);
        var field = Agg.<Source, Long>of("count", Long.class, (joins, builder) -> value);
        var legacy = new SourceRenderer() {
            @Override
            public Expression<?> window(CriteriaBuilder builder, WindowSpec spec) {
                return value;
            }
        };
        var ctx = JoinContext.rootless(cb, RenderOptions.portable().withSourceRenderer(legacy));
        for (var fn : List.of(LAG, LEAD)) {
            var offset = WindowField.of(Source.class, fn, Long.class, field, List.of(), List.of(field.asc()), NONE);
            assertThat(offset.expression(ctx)).isSameAs(value);
            assertThat(offset.withOffset(1).expression(ctx)).isSameAs(value);
            for (var extended : List.of(offset.withOffset(2), offset.withFallback(0L), offset.withFallback(field),
                    offset.withOffset(2).withFallback(0L), offset.withOffset(2).withFallback(field))) {
                assertThatExceptionOfType(ModelQueryConfigurationException.class)
                        .isThrownBy(() -> extended.expression(ctx))
                        .satisfies(error -> assertThat(error.code()).isEqualTo(MqCode.MQ4014));
            }
        }
        for (var fn : WindowFunction.values()) {
            var frame = switch (fn) {
                case FIRST_VALUE, LAST_VALUE, NTH_VALUE -> ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW;
                default -> NONE;
            };
            var spec = spec(fn, frame);
            if (List.of(WindowFunction.NTILE, WindowFunction.PERCENT_RANK, WindowFunction.CUME_DIST,
                    WindowFunction.NTH_VALUE).contains(fn)) {
                assertThatExceptionOfType(ModelQueryConfigurationException.class)
                        .isThrownBy(() -> spec.render(cb, legacy))
                        .satisfies(error -> assertThat(error.code()).isEqualTo(MqCode.MQ4014));
            } else {
                assertThat(spec.render(cb, legacy)).isSameAs(value);
            }
        }
    }

    private static CriteriaBuilder criteria(Expression<?> literal) {
        return (CriteriaBuilder) Proxy.newProxyInstance(CriteriaBuilder.class.getClassLoader(),
                new Class<?>[] {CriteriaBuilder.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "asc" -> order("count");
                    case "literal" -> literal;
                    default -> throw new AssertionError(method);
                });
    }

    @Test
    void ac_src_76_spec_refuses_ignored_or_missing_components() {
        var value = operand();
        var tile = WindowFunction.NTILE;
        assertThatIllegalArgumentException().isThrownBy(() ->
                new WindowSpec(tile, value, List.of(), List.of(), NONE, 4, null));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new WindowSpec(tile, null, List.of(), List.of(), NONE, 0, null));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new WindowSpec(RANK, null, List.of(), List.of(), NONE, 1, null));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new WindowSpec(LAG, null, List.of(), List.of(), NONE, 1, null));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new WindowSpec(LEAD, value, List.of(), List.of(), NONE, -1, null));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new WindowSpec(SUM, value, List.of(), List.of(), NONE, 0, value));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new WindowSpec(SUM, value, List.of(), List.of(order("id")), NONE, 0, null));
    }

    @Test
    void ac_src_76_lag_total_has_one_definition_for_the_default_offset_and_a_distinct_fourth_row() {
        var lag = WindowField.of(Source.class, LAG, BigDecimal.class, TOTAL, List.of(), List.of(ID.asc()), NONE);
        var one = lag.withOffset(1);
        var four = lag.withOffset(4);
        assertThat(one).isEqualTo(lag).hasSameHashCodeAs(lag);
        assertThat(one.name()).isEqualTo(lag.name()).isEqualTo("lag(total)");
        assertThat(four).isNotEqualTo(lag);
        assertThat(four.name()).isEqualTo("lag(total, 4)");
    }

    @Test
    void ac_src_76_offsets_and_defaults_are_part_of_the_definition() {
        var lag = WindowField.of(Source.class, LAG, Long.class, ID, List.of(), List.of(ID.asc()), NONE);
        assertThat(lag).isEqualTo(lag.withOffset(1)).hasSameHashCodeAs(lag.withOffset(1));
        assertThat(lag.name()).isEqualTo("lag(id)");
        assertThat(lag.withOffset(4)).isNotEqualTo(lag);
        assertThat(lag.withOffset(4).name()).isEqualTo("lag(id, 4)");
        assertThat(lag.withFallback(ID).name()).isEqualTo("lag(id, 1, id)");
        assertThat(lag.withFallback(0L).withOffset(4).name()).isEqualTo("lag(id, 4, 0)");
        assertThat(lag.withFallback(0L)).isNotEqualTo(lag.withFallback(1L)).isNotEqualTo(lag.withFallback(ID));
        assertThat(lag.withFallback(ID).named("previous").readFields()).containsExactly(ID, ID, ID);
        assertThat(spec(WindowFunction.NTILE, NONE).orderSensitive()).isTrue();
        assertThat(spec(WindowFunction.NTH_VALUE, ROWS_CURRENT_ROW_TO_UNBOUNDED_FOLLOWING).orderSensitive()).isTrue();
        assertThat(spec(WindowFunction.PERCENT_RANK, NONE).orderSensitive()).isFalse();
        assertThat(spec(WindowFunction.CUME_DIST, NONE).orderSensitive()).isFalse();
    }

    @Test
    void ac_src_76_withers_refuse_wrong_functions_bad_positions_and_conflicting_defaults() {
        var lag = WindowField.of(Source.class, LEAD, Long.class, ID, List.of(), List.of(ID.asc()), NONE);
        var first = WindowField.of(Source.class, FIRST_VALUE, Long.class, ID, List.of(), List.of(ID.asc()),
                ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW);
        assertThatIllegalArgumentException().isThrownBy(() -> first.withOffset(1));
        assertThatIllegalArgumentException().isThrownBy(() -> first.withNth(1));
        assertThatIllegalArgumentException().isThrownBy(() -> first.withBuckets(1));
        assertThatIllegalArgumentException().isThrownBy(() -> first.withFallback(1L));
        assertThatIllegalArgumentException().isThrownBy(() -> first.withFallback(ID));
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withOffset(0));
        assertThatIllegalArgumentException().isThrownBy(() -> window(WindowFunction.NTILE, NONE).withBuckets(0));
        assertThatIllegalArgumentException().isThrownBy(() -> window(WindowFunction.NTH_VALUE, NONE).withNth(-1));
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback(ID).withFallback(0L));
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback(0L).withFallback(ID));
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback((Long) null));
        // A fallback of the declared type, not the argument's, is never reached (AC-SRC-89).
        wrongType("BigDecimal", "Long", () -> WindowField.of(Source.class, LAG, Long.class, TOTAL, List.of(STATUS),
                List.of(PLACED_AT.asc()), NONE));
        wrongType("String", "Long", () -> WindowField.of(Source.class, LAG, Long.class, STATUS, List.of(),
                List.of(ID.asc()), NONE));
        refuseLiteral(String.class, "converted", "missing");
    }

    @Test
    void ac_src_76_double_fallback_must_be_finite() {
        var amount = ColumnField.of(Source.class, ROOT, "amount", Double.class);
        var lag = WindowField.of(Source.class, LAG, Double.class, amount, List.of(), List.of(ID.asc()), NONE);
        lag.withFallback(1.5d);
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback(Double.NaN));
    }

    @Test
    void ac_src_76_float_fallback_must_be_finite() {
        var rate = ColumnField.of(Source.class, ROOT, "rate", Float.class);
        var lag = WindowField.of(Source.class, LAG, Float.class, rate, List.of(), List.of(ID.asc()), NONE);
        lag.withFallback(1.5f);
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback(Float.POSITIVE_INFINITY));
    }

    @Test
    void ac_src_76_temporal_literal_is_unsupported_even_on_a_plain_path() {
        var placedAt = ColumnField.of(Source.class, ROOT, "placedAt", LocalDateTime.class);
        assertThat(WindowMapping.of(placedAt)).isEqualTo(WindowMapping.PLAIN);
        refuseLiteral(LocalDateTime.class, "placedAt", LocalDateTime.MIN);
    }

    @Test
    void ac_src_76_enum_literal_is_unsupported_on_an_ordinal_path() {
        var frame = ColumnField.of(Source.class, ROOT, "frame", WindowFrame.class);
        assertThat(WindowMapping.of(frame).enumeration()).isEqualTo(jakarta.persistence.EnumType.ORDINAL);
        refuseLiteral(WindowFrame.class, "frame", NONE);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void ac_src_76_raw_lag_refuses_a_literal_of_another_type() {
        WindowField lag = WindowField.of(Source.class, LAG, Long.class, ID, List.of(), List.of(ID.asc()), NONE);
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback("wrong"));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void ac_src_76_raw_lag_refuses_a_field_of_another_type() {
        WindowField lag = WindowField.of(Source.class, LAG, Long.class, ID, List.of(), List.of(ID.asc()), NONE);
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback(STATUS));
    }

    @Test
    void ac_src_76_field_fallbacks_require_compatible_source_terms() {
        var lag = WindowField.of(Source.class, LAG, String.class, STATUS, List.of(), List.of(ID.asc()), NONE);
        var converted = ColumnField.of(Source.class, ROOT, "converted", String.class);
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback(converted));
        assertThatIllegalArgumentException().isThrownBy(() -> WindowField.of(Source.class, LEAD, String.class,
                converted, List.of(), List.of(ID.asc()), NONE).withFallback(STATUS));
        var text = ColumnField.of(Source.class, ROOT, "text", WindowFrame.class);
        var ordinal = ColumnField.of(Source.class, ROOT, "ordinal", WindowFrame.class);
        var previous = WindowField.of(Source.class, LAG, WindowFrame.class, text, List.of(), List.of(ID.asc()), NONE);
        assertThatIllegalArgumentException().isThrownBy(() -> previous.withFallback(ordinal));
        previous.withFallback(text);
        var day = ColumnField.of(Source.class, ROOT, "day", java.util.Date.class);
        var time = ColumnField.of(Source.class, ROOT, "time", java.util.Date.class);
        assertThatIllegalArgumentException().isThrownBy(() -> WindowField.of(Source.class, LAG, java.util.Date.class,
                day, List.of(), List.of(ID.asc()), NONE).withFallback(time));
    }

    @Test
    void ac_src_76_extrema_keep_the_mapped_operand_and_count_does_not() {
        var converted = ColumnField.of(Source.class, ROOT, "converted", String.class);
        for (var term : List.of(Agg.min(converted), Agg.max(converted))) {
            var lag = WindowField.of(Source.class, LAG, String.class, term, List.of(), List.of(ID.asc()), NONE);
            assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback("missing"));
        }
        var count = Agg.count(converted);
        WindowField.of(Source.class, LAG, Long.class, count, List.of(), List.of(ID.asc()), NONE).withFallback(0L);
    }

    @Test
    void ac_src_76_a_window_cannot_be_a_fallback() {
        var lag = WindowField.of(Source.class, LAG, Long.class, ID, List.of(), List.of(ID.asc()), NONE);
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback(lag));
    }

    @Test
    void ac_src_76_conversion_applies_to_the_named_path_only() {
        refuseLiteral(String.class, "inherited", "missing");
        refuseLiteral(String.class, "address.street", "missing");
        acceptLiteral("address.city");
    }

    @Test
    void ac_src_76_disabled_conversion_allows_literals() {
        acceptLiteral("plain");
        acceptLiteral("inheritedPlain");
    }

    private static void acceptLiteral(String path) {
        var column = ColumnField.of(Source.class, ROOT, path, String.class);
        WindowField.of(Source.class, LAG, String.class, column, List.of(),
                List.of(ID.asc()), NONE).withFallback("missing");
    }

    @Test
    void ac_src_76_handwritten_windows_enforce_frame_rules() {
        assertThatIllegalArgumentException().isThrownBy(() -> spec(WindowFunction.NTH_VALUE, NONE));
        assertThatIllegalArgumentException().isThrownBy(() -> spec(WindowFunction.NTH_VALUE,
                RANGE_UNBOUNDED_PRECEDING_TO_CURRENT_ROW));
        for (var fn : List.of(WindowFunction.NTILE, WindowFunction.PERCENT_RANK, WindowFunction.CUME_DIST)) {
            assertThatIllegalArgumentException().isThrownBy(() -> spec(fn, ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void ac_src_76_only_ask_for_conversion_on_supported_expressions() {
        var loader = getClass().getClassLoader();
        var binder = (OperandBinder) Proxy.newProxyInstance(loader, new Class<?>[] {OperandBinder.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("typesBy")) {
                        return false;
                    }
                    throw new AssertionError(method);
                });
        var expression = (Expression<Long>) Proxy.newProxyInstance(loader, new Class<?>[] {Expression.class},
                (proxy, method, args) -> Long.class);
        var cb = criteria(expression);
        var ctx = JoinContext.rootless(cb, RenderOptions.portable().withOperandBinder(binder));
        var count = Agg.<Source, Long>of("count", Long.class, (joins, builder) -> expression);
        var lag = WindowField.of(Source.class, LAG, Long.class, count, List.of(), List.of(count.asc()), NONE);
        assertThat(lag.withFallback(0L).spec(ctx).fallback()).isSameAs(expression);
    }

    @Test
    @SuppressWarnings("unchecked")
    void ac_src_76_a_converter_on_only_the_fallback_is_also_refused() {
        var loader = getClass().getClassLoader();
        var plain = (Expression<Long>) Proxy.newProxyInstance(loader, new Class<?>[] {Expression.class},
                (proxy, method, args) -> Long.class);
        var converted = (Expression<Long>) Proxy.newProxyInstance(loader, new Class<?>[] {Expression.class},
                (proxy, method, args) -> Long.class);
        var binder = (OperandBinder) Proxy.newProxyInstance(loader, new Class<?>[] {OperandBinder.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "typesBy" -> args[0] == converted;
                    case "converts" -> {
                        assertThat(args[0]).isSameAs(converted);
                        yield true;
                    }
                    default -> throw new AssertionError(method);
                });
        var cb = criteria(plain);
        var ctx = JoinContext.rootless(cb, RenderOptions.portable().withOperandBinder(binder));
        var first = Agg.<Source, Long>of("first", Long.class, (joins, builder) -> plain);
        var second = Agg.<Source, Long>of("second", Long.class, (joins, builder) -> converted);
        var lag = WindowField.of(Source.class, LAG, Long.class, first, List.of(), List.of(first.asc()), NONE);
        assertThatExceptionOfType(ModelQueryDefinitionException.class)
                .isThrownBy(() -> lag.withFallback(second).spec(ctx))
                .satisfies(error -> assertThat(error.code()).isEqualTo(MqCode.MQ1508));
    }

    private static <C> void refuseLiteral(Class<C> type, String path, C value) {
        var column = ColumnField.of(Source.class, ROOT, path, type);
        var lag = WindowField.of(Source.class, LAG, type, column, List.of(), List.of(ID.asc()), NONE);
        assertThatIllegalArgumentException().isThrownBy(() -> lag.withFallback(value));
    }

    private static WindowSpec spec(WindowFunction function, WindowFrame frame) {
        Expression<?> argument = switch (function) {
            case ROW_NUMBER, RANK, DENSE_RANK, NTILE, PERCENT_RANK, CUME_DIST -> null;
            default -> operand();
        };
        int term = switch (function) {
            case LAG, LEAD, NTILE, NTH_VALUE -> 1;
            default -> 0;
        };
        return new WindowSpec(function, argument, List.of(), List.of(), frame, term, null);
    }

    @Test
    void ac_src_05_a_ranking_function_keeps_its_order_so_its_key_is_appended_only_when_it_counts_no_peers() {
        assertThat(spec(ROW_NUMBER, NONE).orderSensitive()).isTrue();
        assertThat(spec(RANK, NONE).orderSensitive()).isFalse();
        assertThat(spec(DENSE_RANK, NONE).orderSensitive()).isFalse();
    }

    @Test
    void ac_src_05_the_functions_that_read_a_row_offset_always_take_the_key() {
        for (var function : List.of(LAG, LEAD)) {
            assertThat(spec(function, NONE).orderSensitive()).isTrue();
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> spec(function, ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW));
        }
        for (var function : List.of(FIRST_VALUE, LAST_VALUE)) {
            assertThat(spec(function, ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW).orderSensitive()).isTrue();
            assertThatIllegalArgumentException().isThrownBy(() -> spec(function, NONE));
        }
    }

    @Test
    void ac_src_05_an_aggregate_takes_the_key_under_a_rows_frame_and_keeps_its_order_otherwise() {
        for (WindowFunction function : List.of(SUM, AVG, MIN, MAX, COUNT)) {
            assertThat(spec(function, ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW).orderSensitive()).isTrue();
            assertThat(spec(function, ROWS_UNBOUNDED_PRECEDING_TO_UNBOUNDED_FOLLOWING).orderSensitive()).isTrue();
            assertThat(spec(function, ROWS_CURRENT_ROW_TO_UNBOUNDED_FOLLOWING).orderSensitive()).isTrue();
            assertThat(spec(function, RANGE_UNBOUNDED_PRECEDING_TO_CURRENT_ROW).orderSensitive()).isFalse();
            assertThat(spec(function, RANGE_UNBOUNDED_PRECEDING_TO_UNBOUNDED_FOLLOWING).orderSensitive()).isFalse();
            assertThat(spec(function, NONE).orderSensitive()).isFalse();
        }
    }

    @Test
    void ac_src_05_the_key_is_appended_after_the_window_own_order_and_leaves_it_unchanged() {
        Order own = order("placedAt");
        Order key = order("id");
        WindowSpec spec = new WindowSpec(SUM, operand(), List.of(), List.of(own),
                ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW, 0, null);

        WindowSpec withKey = spec.withOrder(List.of(key));

        assertThat(withKey.orderBy()).containsExactly(own, key);
        assertThat(spec.orderBy()).containsExactly(own);
        assertThat(withKey.function()).isEqualTo(spec.function());
        assertThat(withKey.frame()).isEqualTo(spec.frame());
    }

    @Test
    void ac_src_05_a_window_reports_the_columns_it_already_orders_by_so_a_key_column_is_not_repeated() {
        WindowField<Source, Long> byPlacedAt = window(ROW_NUMBER, NONE);
        WindowField<Source, Long> byKey = WindowField.of(Source.class, ROW_NUMBER, Long.class, null, List.of(STATUS),
                List.of(ID.asc()), NONE).named("w");

        assertThat(byPlacedAt.orderedColumns()).containsExactly(PLACED_AT);
        assertThat(byKey.orderedColumns()).containsExactly(ID);
    }

    @Test
    void r_gen_38_a_window_constant_names_itself_by_the_property_it_was_named_with() {
        WindowField<Source, Long> unnamed = WindowField.of(Source.class, ROW_NUMBER, Long.class, null, List.of(STATUS),
                List.of(PLACED_AT.asc()), NONE);

        assertThat(unnamed.named("rank").property()).contains("rank");
        assertThat(unnamed.property()).isEmpty();
        assertThat(unnamed.named("rank")).isNotEqualTo(unnamed.named("other"));
        assertThat(unnamed.type()).isEqualTo(Long.class);
        assertThat(unnamed.named("rank").name()).isEqualTo("rank");
        assertThat(unnamed.name()).isEqualTo("row_number");
        assertThat(WindowField.of(Source.class, SUM, BigDecimal.class, TOTAL, List.of(STATUS),
                List.of(PLACED_AT.asc()), NONE).name()).isEqualTo("sum(total)");
    }

    /**
     * A bare {@link Order} no provider built, so the append rule is checked without a provider's criteria objects.
     * JPA 3.2's {@code Order} takes a method whose return type JPA 3.1 has not, so no stub class can implement both
     * lines' interface; a proxy satisfies whichever one the line compiles against. It carries no terms: the rule
     * compares the orders by identity, and {@code name} is what a failure prints.
     */
    private static Order order(String name) {
        return (Order) Proxy.newProxyInstance(Order.class.getClassLoader(), new Class<?>[] {Order.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "equals" -> proxy == arguments[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> name;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
