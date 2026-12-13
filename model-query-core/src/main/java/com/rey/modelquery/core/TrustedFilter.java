package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.lang.reflect.Array;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Structural signature of the target predicate, with parameter references replaced by their bound operands. */
@Incubating
final class TrustedFilter {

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
                condition.op(), condition.likeMode(), condition.operator(), condition.path().map(this::opaquePart),
                condition.subSelect().map(this::opaquePart),
                condition.boundValues().stream().map(TrustedFilter::value).toList(), predicates(condition.children()),
                condition.operands().stream().map(this::operand).toList());
    }

    @Incubating
    private List<?> opaquePart(Object part) {
        // Inspection equality can omit a predicate's renderer. Reusing its identity still allows rebinding.
        return List.of(new PartIdentity(part), bindings.entrySet().stream()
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
            return operands(n.table().key());
        }
        if (node instanceof ExpressionField.Case n) {
            var branches = n.branches().stream().map(branch ->
                    operands(predicates(branch.conditions()), operand(branch.result()))).toList();
            return operands(branches, operand(n.otherwise()), n.otherwiseNull());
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
        if (value.getClass().isArray()) {
            return List.of(value.getClass(),
                    IntStream.range(0, Array.getLength(value)).mapToObj(i -> value(Array.get(value, i))).toList());
        }
        if (value instanceof Timestamp timestamp) {
            return List.of(value.getClass(), timestamp.toInstant());
        }
        if (value instanceof Date date) {
            return List.of(value.getClass(), date.getTime());
        }
        if (value instanceof Calendar calendar) {
            return new CalendarValue((Calendar) calendar.clone());
        }
        return value;
    }

    @Incubating
    private record CalendarValue(@Incubating Calendar value) {}

    @Incubating
    private record PartIdentity(@Incubating Object part) {
        @Incubating
        @Override
        public boolean equals(Object other) {
            return other instanceof PartIdentity identity && part == identity.part;
        }

        @Incubating
        @Override
        public int hashCode() {
            return System.identityHashCode(part);
        }
    }
}
