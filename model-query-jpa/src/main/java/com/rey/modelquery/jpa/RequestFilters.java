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
 * @implSpec R-FLT-30, R-FLT-31, R-FLT-33
 */
@Incubating
public final class RequestFilters<M> {
    private static final Pattern KEY = Pattern.compile("([^\\[\\]]+)(?:\\[([a-zA-Z]+)\\])?");
    private static final int INPUT_LIMIT = 64;
    private static final int MAX_DEPTH = 8;
    private static final int MAX_TERMS = 64;
    // The number bounds of R-FLT-31, the same as KeysetCursorCodec's: digits, scale either way and input text.
    private static final int MAX_DIGITS = 1_000;
    private static final int MAX_DIGIT_BITS = 3_322;
    private static final int MAX_NUMBER_TEXT = 2_100;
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
     *         MQ1320 for failed conversion, MQ1321 for an incompatible operator or MQ1324, whatever the parameters,
     *         when an allowed filter has a reserved name
     * @implSpec R-FLT-30, R-FLT-31
     */
    @Incubating
    public UnaryOperator<Filters<M>> bind(Map<String, ? extends List<String>> params) {
        refuseReservedNames();
        var terms = new ArrayList<UnaryOperator<Filters<M>>>();
        Objects.requireNonNull(params, "params").forEach((key, values) -> {
            if (key == null) throw error(MqCode.MQ1319, "null");
            if (!reserved.contains(key)) terms.add(parse(key, values));
        });
        return conjunction(terms);
    }

    // Checked on bind, not construction, because reserving(...) is chained after over(...).
    private void refuseReservedNames() {
        reserved.stream().sorted().filter(name -> allowed.filter(name).isPresent()).findFirst().ifPresent(name -> {
            throw new ModelQueryDefinitionException(MqCode.MQ1324, MqCode.MQ1324.defaultMessage() + " '" + name
                    + "'; reserve other keys with RequestFilters.reserving(...) or drop the filter with "
                    + "FieldIndex.only(...)");
        });
    }

    /**
     * Binds a typed tree of field operators and {@code and}, {@code or}, {@code not} groups for {@link Filters#apply}.
     * Names are never reserved and strings are never split at commas.
     *
     * @throws ModelQueryDefinitionException for a request error (MQ1318 through MQ1321)
     * @implSpec R-FLT-33
     */
    @Incubating
    public UnaryOperator<Filters<M>> bindValues(Map<String, ?> input) {
        return new Tree().group(input, 0);
    }

    private UnaryOperator<Filters<M>> conjunction(List<UnaryOperator<Filters<M>>> terms) {
        return filters -> {
            for (var term : terms) filters = term.apply(filters);
            return filters;
        };
    }

    // The term budget belongs to a single bind, shared by all branches, never to the reusable binder.
    private final class Tree {
        private int count;

        UnaryOperator<Filters<M>> group(Object input, int depth) {
            if (depth > MAX_DEPTH || !(input instanceof Map<?, ?> map) || depth > 0 && map.isEmpty()) {
                throw error(MqCode.MQ1319, "group");
            }
            var terms = new ArrayList<UnaryOperator<Filters<M>>>();
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String name) || name.isEmpty()) throw error(MqCode.MQ1319, "name");
                Object value = entry.getValue();
                var field = allowed.filter(name);
                if (field.isPresent()) {
                    if (!(value instanceof Map<?, ?> ops) || ops.isEmpty()) throw error(MqCode.MQ1319, name);
                    for (var operation : ops.entrySet()) {
                        if (++count > MAX_TERMS || !(operation.getKey() instanceof String key)) {
                            throw error(MqCode.MQ1319, name);
                        }
                        Operator op = operator(key, key);
                        terms.add(term(name, field.get(), op, operands(name, op, operation.getValue()), true));
                    }
                    continue;
                }
                switch (name) {
                    case "and", "or" -> {
                        var list = nonEmptyList(name, value);
                        var branches = new ArrayList<UnaryOperator<Filters<M>>>();
                        for (Object child : list) branches.add(group(child, depth + 1));
                        terms.add(name.equals("and") ? conjunction(branches) : f -> f.or(branches));
                    }
                    case "not" -> {
                        var child = group(value, depth + 1);
                        terms.add(f -> f.not(child));
                    }
                    default -> throw error(MqCode.MQ1318, name);
                }
            }
            return conjunction(terms);
        }
    }

    private static List<?> nonEmptyList(String name, Object value) {
        if (!(value instanceof List<?> list) || list.isEmpty()) throw error(MqCode.MQ1319, name);
        return list;
    }

    private static List<?> operands(String name, Operator op, Object value) {
        if (op == Operator.in || op == Operator.notIn) {
            var list = nonEmptyList(name, value);
            for (Object item : list) requireScalar(name, item);
            return list;
        }
        requireScalar(name, value);
        if (op == Operator.isNull && !(value instanceof Boolean)) throw error(MqCode.MQ1319, name);
        return List.of(value);
    }

    private static void requireScalar(String name, Object value) {
        if (value == null || value instanceof Map<?, ?> || value instanceof List<?> || "".equals(value)) {
            throw error(MqCode.MQ1319, name);
        }
    }

    private enum Operator {
        eq, ne, in, notIn, gt, gte, lt, lte, like, isNull
    }

    private static Operator operator(String operator, String key) {
        try {
            return Operator.valueOf(operator);
        } catch (IllegalArgumentException invalid) {
            throw error(MqCode.MQ1319, key);
        }
    }

    private UnaryOperator<Filters<M>> parse(String key, List<String> values) {
        var match = KEY.matcher(key);
        if (!match.matches()) throw error(MqCode.MQ1319, key);
        String suffix = match.group(2);
        Operator op = suffix == null ? Operator.eq : operator(suffix, key);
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
        return term(key, field, op, parts, false);
    }

    @SuppressWarnings("unchecked") // The Java type checks below establish the like and range bounds.
    private <C> UnaryOperator<Filters<M>> term(String key, ScalarField<M, C> field, Operator op, List<?> parts,
            boolean typed) {
        if (op == Operator.isNull) {
            String flag = parts.get(0).toString();
            return switch (flag) {
                case "true" -> f -> f.isNull(field);
                case "false" -> f -> f.isNotNull(field);
                default -> throw error(MqCode.MQ1319, flag);
            };
        }
        Class<?> type = boxed(field.type());
        boolean compatible = switch (op) {
            case like -> type == String.class;
            case gt, gte, lt, lte -> Comparable.class.isAssignableFrom(type);
            default -> true;
        };
        if (!compatible) throw error(MqCode.MQ1321, key);
        var values = parts.stream().map(raw -> (C) (typed ? typedValue(raw, type, key) : convert((String) raw, type)))
                .toList();
        if (op == Operator.in) return f -> f.in(field, values);
        if (op == Operator.notIn) return f -> f.notIn(field, values);
        C value = values.get(0);
        return switch (op) {
            case eq -> f -> f.eq(field, value);
            case ne -> f -> f.ne(field, value);
            case like -> f -> f.like((ScalarField<M, String>) field, (String) value, LikeMode.CONTAINS);
            case gt, gte, lt, lte -> range(field, op, value);
            case isNull, in, notIn -> throw new AssertionError(op);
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

    private Object typedValue(Object raw, Class<?> type, String key) {
        if (oversized(raw)) throw error(MqCode.MQ1320, key);
        if (type.isInstance(raw)) return raw;
        if (raw instanceof String text) return convert(text, type);
        if (raw instanceof Number number && Number.class.isAssignableFrom(type)) {
            try {
                Number value = exact(number, type);
                if (oversized(value)) throw error(MqCode.MQ1320, key);
                return value;
            } catch (ArithmeticException | NumberFormatException invalid) {
                throw error(MqCode.MQ1320, key);
            }
        }
        throw error(MqCode.MQ1320, key);
    }

    private static Number exact(Number number, Class<?> type) {
        // Compare the actual binary value, not its shortest round-tripping decimal spelling.
        BigDecimal value = number instanceof Float || number instanceof Double
                ? new BigDecimal(number.doubleValue()) : new BigDecimal(number.toString());
        if (type == BigDecimal.class) return value;
        if (type == BigInteger.class) return value.toBigIntegerExact();
        if (type == Long.class) return value.longValueExact();
        if (type == Integer.class) return value.intValueExact();
        if (type == Short.class) return value.shortValueExact();
        if (type == Byte.class) return value.byteValueExact();
        if (type == Float.class) {
            float result = value.floatValue();
            if (new BigDecimal(result).compareTo(value) == 0) return result;
        }
        if (type == Double.class) {
            double result = value.doubleValue();
            if (new BigDecimal(result).compareTo(value) == 0) return result;
        }
        throw new ArithmeticException();
    }

    // Whether the value is a BigDecimal or BigInteger outside the bounds; toString() would be quadratic in the digits.
    private static boolean oversized(Object value) {
        if (value instanceof BigInteger integer) {
            return integer.bitLength() > MAX_DIGIT_BITS || new BigDecimal(integer).precision() > MAX_DIGITS;
        }
        if (value instanceof BigDecimal decimal) {
            return Math.abs((long) decimal.scale()) > MAX_DIGITS
                    || decimal.unscaledValue().bitLength() > MAX_DIGIT_BITS || decimal.precision() > MAX_DIGITS;
        }
        return false;
    }

    private Object convert(String raw, Class<?> type) {
        // Parsing a number is quadratic in its digits, so a long text is refused before the converter sees it.
        if ((type == BigDecimal.class || type == BigInteger.class) && raw.length() > MAX_NUMBER_TEXT) {
            throw error(MqCode.MQ1320, raw);
        }
        Object value;
        try {
            value = converter.convert(raw, type);
        } catch (RuntimeException invalid) {
            // Converter exceptions may echo unbounded client input.
            throw error(MqCode.MQ1320, raw);
        }
        if (!type.isInstance(value) || oversized(value)) throw error(MqCode.MQ1320, raw);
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
