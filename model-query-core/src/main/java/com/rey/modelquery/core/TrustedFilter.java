package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Structural signature of the target predicate, with parameter references replaced by their bound operands. */
@Incubating
final class TrustedFilter {

    @Incubating
    private static final Set<Class<?>> SCALARS = Set.of(String.class, Boolean.class, Character.class, Byte.class,
            Short.class, Integer.class, Long.class, Float.class, Double.class, BigInteger.class, BigDecimal.class,
            UUID.class, Instant.class, LocalDate.class, LocalDateTime.class, LocalTime.class, OffsetDateTime.class,
            OffsetTime.class, ZonedDateTime.class);

    @Incubating
    private final Map<QueryParam<?>, Object> bindings;

    @Incubating
    TrustedFilter(Map<QueryParam<?>, Object> bindings) {
        this.bindings = bindings;
    }

    @Incubating
    List<?> predicates(List<Condition> conditions) {
        return conditions.stream().map(this::predicate).toList();
    }

    @Incubating
    private List<?> predicate(Condition condition) {
        if (condition.kind() == Condition.Kind.CUSTOM) {
            return List.of(condition.kind(), opaquePart(condition));
        }
        return List.of(condition.kind(), condition.column().map(this::operand), condition.right().map(this::operand),
                condition.op(), condition.likeMode(), condition.operator().map(op -> new PartReference(op, true)),
                condition.path().map(this::opaquePart),
                condition.subSelect().map(this::opaquePart),
                condition.boundValues().stream().map(TrustedFilter::value).toList(), predicates(condition.children()),
                condition.operands().stream().map(this::operand).toList());
    }

    @Incubating
    private List<?> opaquePart(Object part) {
        // Inspection equality can omit a predicate's renderer. Reusing its identity still allows rebinding.
        return List.of(new PartReference(part, true), bindings.entrySet().stream()
                .map(binding -> operands(binding.getKey(), binding.getValue())).toList());
    }

    @Incubating
    private Object operand(Object operand) {
        return operand instanceof ExpressionField<?, ?> expression ? expression(expression.node()) : value(operand);
    }

    @Incubating
    private List<?> expression(ExpressionField.Node node) {
        if (node instanceof ExpressionField.Param param) {
            Object bound = bindings.get(param.param());
            return bound == null ? List.of(ExpressionField.Param.class, param.param())
                    : List.of(ExpressionField.Value.class, param.type(), operands(bound));
        }
        return List.of(node.getClass(), node.type(), operands(node));
    }

    @Incubating
    private List<?> operands(ExpressionField.Node node) {
        if (node instanceof ExpressionField.Coalesce n) {
            return operands(n.first(), n.second());
        }
        if (node instanceof ExpressionField.NullIf n) {
            return operands(n.value(), n.sentinel());
        }
        if (node instanceof ExpressionField.Arith n) {
            return operands(n.kind(), n.first(), n.second());
        }
        if (node instanceof ExpressionField.Negate n) {
            return operands(n.value());
        }
        if (node instanceof ExpressionField.Round n) {
            return operands(n.value(), n.scale());
        }
        if (node instanceof ExpressionField.Concat n) {
            return operands(n.first(), n.second());
        }
        if (node instanceof ExpressionField.Fn n) {
            return List.of(n.name(), n.args().stream().map(this::operand).toList());
        }
        if (node instanceof ExpressionField.Const n) {
            return operands(n.value());
        }
        if (node instanceof ExpressionField.TypedConst n) {
            return operands(n.typedBy(), n.value());
        }
        if (node instanceof ExpressionField.Value n) {
            return operands(n.value());
        }
        if (node instanceof ExpressionField.Nextval n) {
            return operands(n.sequence());
        }
        if (node instanceof ExpressionField.TypeOf n) {
            return List.of(n.table().key());
        }
        if (node instanceof ExpressionField.Case n) {
            var branches = n.branches().stream().map(branch ->
                    Stream.of(predicates(branch.conditions()), operand(branch.result())).toList()).toList();
            return Stream.of(branches, operand(n.otherwise()), n.otherwiseNull()).toList();
        }
        throw new IllegalStateException("Unexpected join filter operand " + node.getClass().getSimpleName());
    }

    @Incubating
    private List<?> operands(Object... values) {
        return Stream.of(values).map(this::operand).toList();
    }

    @Incubating
    private static Object value(Object value) {
        if (value == null) {
            return null;
        }
        Class<?> type = value.getClass();
        if (type.isArray()) {
            return List.of(type, IntStream.range(0, Array.getLength(value)).mapToObj(i -> value(Array.get(value, i)))
                    .toList());
        }
        if (value instanceof ColumnField<?, ?, ?> column) {
            return column.filterSignature();
        }
        if (value instanceof Timestamp timestamp) {
            return List.of(value.getClass(), timestamp.toInstant());
        }
        if (value instanceof Date date) {
            return List.of(value.getClass(), date.getTime());
        }
        if (value instanceof Calendar calendar && type.getClassLoader() == null
                && calendar.getTimeZone().getClass().getClassLoader() == null) {
            return new CalendarValue((Calendar) calendar.clone());
        }
        if (isScalar(value) || value instanceof QueryParam<?>) {
            return value;
        }
        // A renderer or user-defined bound value can close over a join definition.
        return new PartReference(value, false);
    }

    @Incubating
    static boolean isScalar(Object value) {
        return SCALARS.contains(value.getClass()) || value instanceof Enum<?> || value instanceof Class<?>;
    }

    @Incubating
    private record CalendarValue(@Incubating Calendar value) {}

    @Incubating
    private static final class PartReference extends WeakReference<Object> {
        @Incubating
        private final int hash;
        @Incubating
        private final boolean identity;

        @Incubating
        private PartReference(Object part, boolean identity) {
            super(part);
            this.hash = identity ? System.identityHashCode(part) : part.hashCode();
            this.identity = identity;
        }

        @Incubating
        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof PartReference reference) || identity != reference.identity
                    || hash != reference.hash) {
                return false;
            }
            Object current = get();
            Object candidate = reference.get();
            return current != null && candidate != null
                    && (identity ? current == candidate : current.equals(candidate));
        }

        @Incubating
        @Override
        public int hashCode() {
            return hash;
        }
    }
}
