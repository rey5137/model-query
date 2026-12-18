package com.rey.modelquery.jpa;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.LikeMode;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.ScalarField;

import java.lang.invoke.MethodType;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Binds request parameters to an AND fragment over an allow-list.
 *
 * @implSpec R-FLT-30, R-FLT-31
 */
@Incubating
public final class RequestFilters<M> {
    private static final Pattern KEY = Pattern.compile("([^\\[\\]]+)(?:\\[([a-zA-Z]+)\\])?");
    private static final int INPUT_LIMIT = 64;
    private final FieldIndex<M> allowed;
    private final ValueConverter converter;
    private final Set<String> reserved;

    private RequestFilters(FieldIndex<M> allowed, ValueConverter converter, Set<String> reserved) {
        this.allowed = Objects.requireNonNull(allowed, "allowed");
        this.converter = Objects.requireNonNull(converter, "converter");
        this.reserved = reserved;
    }

    /** Creates a binder skipping page, size and sort (R-FLT-30). */
    @Incubating
    public static <M> RequestFilters<M> over(FieldIndex<M> allowed, ValueConverter converter) {
        return new RequestFilters<>(allowed, converter, Set.of("page", "size", "sort"));
    }

    /** Returns a binder replacing the reserved keys with these keys (R-FLT-30). */
    @Incubating
    public RequestFilters<M> reserving(String... keys) {
        return new RequestFilters<>(allowed, converter, Set.copyOf(Arrays.asList(keys)));
    }

    /** All client errors reported by bind (R-FLT-31). */
    @Incubating
    public static Set<MqCode> requestErrors() {
        return Set.of(MqCode.MQ1318, MqCode.MQ1319, MqCode.MQ1320, MqCode.MQ1321);
    }

    /**
     * Converts parameters eagerly for {@link Filters#apply}. Commas always separate values.
     *
     * @throws ModelQueryDefinitionException MQ1318 for unknown or excluded names, MQ1319 for malformed input,
     *         MQ1320 for failed conversion or MQ1321 for an incompatible operator
     * @implSpec R-FLT-30, R-FLT-31
     */
    @Incubating
    public UnaryOperator<Filters<M>> bind(Map<String, ? extends List<String>> params) {
        var terms = new ArrayList<UnaryOperator<Filters<M>>>();
        Objects.requireNonNull(params, "params").forEach((key, values) -> {
            if (key == null) throw error(MqCode.MQ1319, "null");
            if (!reserved.contains(key)) terms.add(parse(key, values));
        });
        return filters -> {
            for (var term : terms) filters = term.apply(filters);
            return filters;
        };
    }

    private enum Operator {
        eq, ne, in, notIn, gt, gte, lt, lte, like, isNull
    }

    private UnaryOperator<Filters<M>> parse(String key, List<String> values) {
        var match = KEY.matcher(key);
        if (!match.matches()) throw error(MqCode.MQ1319, key);
        String operator = match.group(2);
        Operator op;
        try {
            op = operator == null ? Operator.eq : Operator.valueOf(operator);
        } catch (IllegalArgumentException invalid) {
            throw error(MqCode.MQ1319, key);
        }
        var field = allowed.filter(match.group(1)).orElseThrow(() -> error(MqCode.MQ1318, key));
        if (values == null || values.isEmpty()) throw error(MqCode.MQ1319, key);
        var parts = new ArrayList<String>();
        for (String value : values) {
            if (value == null) throw error(MqCode.MQ1319, key);
            for (String part : value.split(",", -1)) {
                if (part.isEmpty()) throw error(MqCode.MQ1319, key);
                parts.add(part);
            }
        }
        if (parts.size() > 1) {
            op = switch (op) {
                case eq, in -> Operator.in;
                case ne, notIn -> Operator.notIn;
                default -> throw error(MqCode.MQ1319, key);
            };
        }
        return term(key, field, op, parts);
    }

    @SuppressWarnings("unchecked") // The Java type checks below establish the like and range bounds.
    private <C> UnaryOperator<Filters<M>> term(String key, ScalarField<M, C> field, Operator op, List<String> parts) {
        if (op == Operator.isNull) {
            return switch (parts.get(0)) {
                case "true" -> f -> f.isNull(field);
                case "false" -> f -> f.isNotNull(field);
                default -> throw error(MqCode.MQ1319, parts.get(0));
            };
        }
        Class<?> type = boxed(field.type());
        boolean compatible = switch (op) {
            case like -> type == String.class;
            case gt, gte, lt, lte -> Comparable.class.isAssignableFrom(type);
            default -> true;
        };
        if (!compatible) throw error(MqCode.MQ1321, key);
        var values = parts.stream().map(raw -> (C) convert(raw, type)).toList();
        C value = values.get(0);
        return switch (op) {
            case eq -> f -> f.eq(field, value);
            case ne -> f -> f.ne(field, value);
            case in -> f -> f.in(field, values);
            case notIn -> f -> f.notIn(field, values);
            case like -> f -> f.like((ScalarField<M, String>) field, (String) value, LikeMode.CONTAINS);
            case gt, gte, lt, lte -> range(field, op, value);
            case isNull -> throw new AssertionError(op);
        };
    }

    @SuppressWarnings("unchecked")
    private <C extends Comparable<? super C>> UnaryOperator<Filters<M>> range(
            ScalarField<M, ?> field, Operator op, Object value) {
        var column = (ScalarField<M, C>) field;
        C bound = (C) value;
        return switch (op) {
            case gt -> f -> f.gt(column, bound);
            case gte -> f -> f.gte(column, bound);
            case lt -> f -> f.lt(column, bound);
            case lte -> f -> f.lte(column, bound);
            default -> throw new AssertionError(op);
        };
    }

    private Object convert(String raw, Class<?> type) {
        Object value;
        try {
            value = converter.convert(raw, type);
        } catch (RuntimeException invalid) {
            // Converter exceptions may echo unbounded client input.
            throw error(MqCode.MQ1320, raw);
        }
        if (!type.isInstance(value)) throw error(MqCode.MQ1320, raw);
        return value;
    }

    private static Class<?> boxed(Class<?> type) {
        return type.isPrimitive() ? MethodType.methodType(type).wrap().returnType() : type;
    }

    private static ModelQueryDefinitionException error(MqCode code, String input) {
        var message = new StringBuilder(code.defaultMessage()).append(" '");
        input.codePoints().limit(INPUT_LIMIT).forEach(c -> {
            if (Character.isISOControl(c)) message.append(String.format("\\u%04x", c));
            else message.appendCodePoint(c);
        });
        return new ModelQueryDefinitionException(code, message.append("'").toString());
    }

    /** Converts a request value to the column's Java type (R-FLT-31). */
    @Incubating
    @FunctionalInterface
    public interface ValueConverter {
        /** Returns an instance of the boxed type. Binding reports failures as MQ1320 (R-FLT-31). */
        @Incubating
        Object convert(String raw, Class<?> type);

        /** Handles strings, enum names, numbers, booleans, UUIDs and ISO dates and times (R-FLT-31). */
        @Incubating
        static ValueConverter standard() {
            return (raw, type) -> {
                try {
                    return parseValue(raw, boxed(type));
                } catch (RuntimeException invalid) {
                    throw error(MqCode.MQ1320, raw);
                }
            };
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static Object parseValue(String raw, Class<?> type) {
            if (type == String.class) return raw;
            if (type.isEnum()) return Enum.valueOf((Class) type, raw);
            if (type == Byte.class) return Byte.valueOf(raw);
            if (type == Short.class) return Short.valueOf(raw);
            if (type == Integer.class) return Integer.valueOf(raw);
            if (type == Long.class) return Long.valueOf(raw);
            if (type == Float.class) {
                float value = Float.parseFloat(raw);
                if (!Float.isFinite(value)) throw error(MqCode.MQ1320, raw);
                return value;
            }
            if (type == Double.class) {
                double value = Double.parseDouble(raw);
                if (!Double.isFinite(value)) throw error(MqCode.MQ1320, raw);
                return value;
            }
            if (type == BigInteger.class) return new BigInteger(raw);
            if (type == BigDecimal.class) return new BigDecimal(raw);
            if (type == Boolean.class && ("true".equals(raw) || "false".equals(raw))) return Boolean.valueOf(raw);
            if (type == UUID.class) {
                UUID value = UUID.fromString(raw);
                if (!value.toString().equalsIgnoreCase(raw)) throw error(MqCode.MQ1320, raw);
                return value;
            }
            if (type == LocalDate.class) return LocalDate.parse(raw);
            if (type == LocalDateTime.class) return LocalDateTime.parse(raw);
            if (type == LocalTime.class) return LocalTime.parse(raw);
            if (type == Instant.class) return Instant.parse(raw);
            if (type == OffsetDateTime.class) return OffsetDateTime.parse(raw);
            if (type == OffsetTime.class) return OffsetTime.parse(raw);
            if (type == ZonedDateTime.class) return ZonedDateTime.parse(raw);
            throw error(MqCode.MQ1320, raw);
        }
    }
}
