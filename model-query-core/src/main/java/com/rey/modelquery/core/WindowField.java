package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * A window-function selection of a {@code @SourceModel} (R-GEN-38, R-PROC-36). It is the constant a {@code @Window}
 * field generates in place of a {@link ColumnField}, built through {@link #of} over the source model's own constants,
 * and it is in the source's {@code ALL} like an {@link AggregateField}, so the source's CTE body selects it and an
 * outer model reads it by field name. It is not a {@link ScalarField} and not an {@code AggregateField}, so the
 * source's {@code where} and {@code having} do not accept it (R-GEN-38).
 *
 * <p>It carries the terms the window is written with, not the SQL: the CTE body builds the {@link WindowSpec} from
 * them and renders it through the appropriate {@link SourceRenderer} hook, appending the key for an order-sensitive
 * window (R-SRC-04). Immutable, so a constant serves any number of concurrent queries (INV-9).
 *
 * @param <M> the source model the selection belongs to
 * @param <C> the field's declared type, which is the window function's result type (INV-3)
 * @implSpec R-GEN-38, R-PROC-36, R-SRC-04
 */
@Incubating
public final class WindowField<M, C> implements SelectField<M, C> {

    private final Class<M> model;
    private final WindowFunction function;
    private final Class<C> type;
    /** The expression the function reads, or {@code null} for a ranking function. */
    private final SelectField<M, ?> argument;
    private final List<SelectField<M, ?>> partitionBy;
    private final List<OrderField<M, ?>> orderBy;
    private final WindowFrame frame;
    /** The property {@link #named} set, or {@code null}; part of {@link #equals}, so two windows stay distinct. */
    private final String property;
    private final int term;
    private final SelectField<M, C> fallback;
    private final C literal;
    private final int hash;

    private WindowField(Class<M> model, WindowFunction function, Class<C> type, SelectField<M, ?> argument,
            List<SelectField<M, ?>> partitionBy, List<OrderField<M, ?>> orderBy, WindowFrame frame, String property,
            int term, SelectField<M, C> fallback, C literal) {
        this.model = Objects.requireNonNull(model, "model");
        this.function = Objects.requireNonNull(function, "function");
        this.type = Objects.requireNonNull(type, "type");
        this.argument = argument;
        this.partitionBy = List.copyOf(partitionBy);
        this.orderBy = List.copyOf(orderBy);
        this.frame = Objects.requireNonNull(frame, "frame");
        this.property = property;
        this.term = term;
        this.fallback = fallback;
        this.literal = literal;
        this.hash = Objects.hash(model, function, type, argument == null ? null : argument.name(),
                names(partitionBy), keys(orderBy), frame, property, term, fallback, literal);
    }

    /**
     * A window selection over {@code model}'s own constants: {@code argument} is the column or aggregate the function
     * reads, {@code null} for a ranking function, and {@code partitionBy} and {@code orderBy} are written the same
     * way (R-GEN-38).
     *
     * <p>The type is the function's result over {@code argument} (R-PROC-36): the argument's own type for
     * {@code LAG}, {@code LEAD}, {@code FIRST_VALUE}, {@code LAST_VALUE}, {@code NTH_VALUE}, {@code MIN} and
     * {@code MAX}; for {@code SUM} a {@code BigDecimal}, {@code Double} or {@code Long} argument's own type and
     * {@code Long} over an {@code Integer}, {@code Short} or {@code Byte}. An argument with a {@link ColumnConverter}
     * may be read as its attribute's type too, which is the value the database returns.
     *
     * @throws ModelQueryDefinitionException {@code MQ3032} for a type that is not the function's result type, a
     *     {@code SUM} over any other type, or a missing required order
     */
    public static <M, C> WindowField<M, C> of(Class<M> model, WindowFunction function, Class<C> type,
            SelectField<M, ?> argument, List<? extends SelectField<M, ?>> partitionBy,
            List<? extends OrderField<M, ?>> orderBy, WindowFrame frame) {
        int term = function == WindowFunction.LAG || function == WindowFunction.LEAD ? 1 : 0;
        // Unchecked: a primitive class literal and its wrapper have the same Class<C> type.
        @SuppressWarnings("unchecked")
        Class<C> result = (Class<C>) ColumnField.boxed(Objects.requireNonNull(type, "type"));
        var window = new WindowField<M, C>(model, function, result, argument, List.copyOf(partitionBy),
                List.copyOf(orderBy), frame, null, term, null, null);
        window.checkDefinition();
        return window;
    }

    /** Check the result type, and the written order before the source key can supply one (R-PROC-36, 3 and 4). */
    private void checkDefinition() {
        Class<?> expected = switch (function) {
            case ROW_NUMBER, RANK, DENSE_RANK, NTILE, COUNT -> Long.class;
            case PERCENT_RANK, CUME_DIST, AVG -> Double.class;
            default -> null;
        };
        if (expected != null && ColumnField.boxed(type) != expected) {
            throw wrongType(expected);
        }
        if (argument != null) {
            checkArgumentType();
        }
        boolean requiresOrder = switch (function) {
            case COUNT, SUM, AVG, MIN, MAX -> frame.name().startsWith("ROWS_");
            default -> true;
        };
        if (requiresOrder && orderBy.isEmpty()) {
            throw new ModelQueryDefinitionException(MqCode.MQ3032, model.getSimpleName() + "." + function
                    + " requires orderBy");
        }
    }

    /**
     * The result type of a function whose result depends on its argument. A column mapped by a {@link ColumnConverter}
     * passes as either of its types: the generated constant declares the model's, a hand-written one may declare the
     * attribute's, as the window returns.
     */
    private void checkArgumentType() {
        List<Class<?>> read = Stream.of(argument.type(), attributeType(argument)).<Class<?>>map(ColumnField::boxed)
                .distinct().toList();
        switch (function) {
            case LAG, LEAD, FIRST_VALUE, LAST_VALUE, NTH_VALUE, MIN, MAX -> {
                if (!read.contains(type)) {
                    throw wrongType(read.get(0));
                }
            }
            case SUM -> {
                List<Class<?>> sums = read.stream().<Class<?>>map(WindowField::sumType).filter(Objects::nonNull)
                        .toList();
                if (sums.isEmpty()) {
                    throw new ModelQueryDefinitionException(MqCode.MQ3032, model.getSimpleName() + "." + function
                            + " over " + read.get(0).getSimpleName() + " is not supported; it sums BigDecimal, "
                            + "Double, Long, Integer, Short and Byte");
                }
                if (!sums.contains(type)) {
                    throw wrongType(sums.get(0));
                }
            }
            default -> { } // its result type does not depend on the argument
        }
    }

    /** What the database sums {@code argument} to, or {@code null} for a type it does not sum (R-PROC-36). */
    private static Class<?> sumType(Class<?> argument) {
        if (argument == BigDecimal.class || argument == Double.class || argument == Long.class) {
            return argument;
        }
        return argument == Integer.class || argument == Short.class || argument == Byte.class ? Long.class : null;
    }

    /** The type the database returns {@code argument} as: its attribute's for a converted column, else its own. */
    private static Class<?> attributeType(SelectField<?, ?> argument) {
        ColumnField<?, ?, ?> column = argument instanceof ColumnField<?, ?, ?> own ? own
                : argument instanceof AggregateField<?, ?> aggregate ? aggregate.converted() : null;
        return column == null ? argument.type() : column.attributeType();
    }

    private ModelQueryDefinitionException wrongType(Class<?> expected) {
        return new ModelQueryDefinitionException(MqCode.MQ3032, model.getSimpleName() + "." + function + " returns "
                + ColumnField.name(expected, type) + ", field is " + ColumnField.name(type, expected));
    }

    /** Whether ties in the written order change the result, as {@link WindowSpec#orderSensitive()} says. */
    boolean orderSensitive() {
        return WindowSpec.orderSensitive(function, frame);
    }

    WindowFunction function() {
        return function;
    }

    /** The positive distance to look back (LAG) or ahead (LEAD). */
    @Incubating
    public WindowField<M, C> withOffset(int offset) {
        return withTerm(offset, offsetFunction());
    }

    /** The positive bucket count for NTILE. */
    @Incubating
    public WindowField<M, C> withBuckets(int buckets) {
        return withTerm(buckets, function == WindowFunction.NTILE);
    }

    /** The one-based frame position for NTH_VALUE. */
    @Incubating
    public WindowField<M, C> withNth(int nth) {
        return withTerm(nth, function == WindowFunction.NTH_VALUE);
    }

    WindowMapping resultMapping() {
        return switch (function) {
            case LAG, LEAD, FIRST_VALUE, LAST_VALUE, NTH_VALUE, MIN, MAX -> WindowMapping.of(argument);
            default -> WindowMapping.COMPUTED;
        };
    }

    private boolean offsetFunction() {
        return function == WindowFunction.LAG || function == WindowFunction.LEAD;
    }

    private WindowField<M, C> withTerm(int value, boolean supported) {
        if (!supported || value < 1) {
            throw new IllegalArgumentException(function + ": invalid window term " + value);
        }
        return new WindowField<>(model, function, type, argument, partitionBy, orderBy, frame, property,
                value, fallback, literal);
    }

    /** Read the current row's field when the offset row is outside the partition. */
    @Incubating
    public WindowField<M, C> withFallback(SelectField<M, C> field) {
        if (!offsetFunction() || literal != null || !(field instanceof ColumnField<?, ?, ?>
                || field instanceof AggregateField<?, ?>) || !matches(field.type())
                || !WindowMapping.of(argument).compatible(WindowMapping.of(field))) {
            throw new IllegalArgumentException(function + ": invalid fallback field");
        }
        return new WindowField<>(model, function, type, argument, partitionBy, orderBy, frame, property,
                term, field, null);
    }

    /** Use a literal when the offset row is outside the partition. A null in an existing row stays null. */
    @Incubating
    public WindowField<M, C> withFallback(C value) {
        if (!offsetFunction() || fallback != null || value == null || !matches(value.getClass())
                || !literalType(value) || !WindowMapping.of(argument).plain()) {
            throw new IllegalArgumentException(function + ": invalid literal fallback");
        }
        return new WindowField<>(model, function, type, argument, partitionBy, orderBy, frame, property,
                term, null, value);
    }

    private boolean matches(Class<?> candidate) {
        return argument != null && ColumnField.boxed(argument.type()) == ColumnField.boxed(type)
                && ColumnField.boxed(type) == ColumnField.boxed(candidate);
    }

    private static boolean literalType(Object value) {
        return value instanceof String || value instanceof Boolean || value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long || value.getClass() == java.math.BigInteger.class
                || value.getClass() == BigDecimal.class || value instanceof Float f && Float.isFinite(f)
                || value instanceof Double d && Double.isFinite(d);
    }

    private static boolean converts(JoinContext ctx, Expression<?> expression) {
        return expression != null && ctx.renderOptions().operandBinder()
                .filter(binder -> binder.typesBy(expression)
                        && ValueOperands.ask("a window function", () -> binder.converts(expression)))
                .isPresent();
    }

    /**
     * This window under {@code property} as the name its CTE column is aliased by, and the name the source's constant
     * is known by (R-GEN-38).
     */
    public WindowField<M, C> named(String property) {
        return new WindowField<>(model, function, type, argument, partitionBy, orderBy, frame,
                Objects.requireNonNull(property, "property"), term, fallback, literal);
    }

    /** The name given to {@link #named}; empty with none. */
    public Optional<String> property() {
        return Optional.ofNullable(property);
    }

    @Override
    public Class<C> type() {
        return type;
    }

    /**
     * The property when one was given, else the function over its argument: {@code sum(total)} or {@code row_number}.
     */
    @Override
    public String name() {
        if (property != null) {
            return property;
        }
        String name = function.name().toLowerCase(java.util.Locale.ROOT);
        var args = new ArrayList<String>();
        if (argument != null) {
            args.add(argument.name());
        }
        if (term > 0 && (!offsetFunction() || term != 1 || fallback != null || literal != null)) {
            args.add(Integer.toString(term));
        }
        if (fallback != null) {
            args.add(fallback.name());
        } else if (literal != null) {
            args.add(literal instanceof String s ? "'" + s.replace("'", "''") + "'" : literal.toString());
        }
        return args.isEmpty() ? name : name + "(" + String.join(", ", args) + ")";
    }

    /**
     * The window rendered through {@code ctx}'s {@link RenderOptions} renderer, as written: the source key is
     * appended by the source's CTE body, which alone renders a window field (R-SRC-04).
     *
     * @throws ModelQueryConfigurationException {@code MQ4014} when the provider lacks the required window renderer
     */
    @Override
    @SuppressWarnings("unchecked")
    public Expression<C> expression(JoinContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        SourceRenderer renderer = ctx.renderOptions().sourceRenderer()
                .orElseThrow(() -> new ModelQueryConfigurationException(MqCode.MQ4014, name()
                        + ": the factory's persistence provider has no SourceRenderer (ProviderSupport#sources())"));
        // Unchecked: the renderer declares no element type, and the field's own type is the function's result type
        // (INV-3), which the processor checks.
        return (Expression<C>) spec(ctx).render(ctx.cb(), renderer);
    }

    /**
     * The window as written, resolving its argument, partitions and order terms through {@code ctx}. The source's CTE
     * body appends the key to an order-sensitive window before rendering it (R-SRC-04).
     */
    WindowSpec spec(JoinContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        CriteriaBuilder cb = ctx.cb();
        Expression<?> resolvedArgument = argument == null ? null : argument.expression(ctx);
        List<Expression<?>> partitions = partitionBy.stream().<Expression<?>>map(field -> field.expression(ctx))
                .toList();
        var orders = new ArrayList<Order>();
        for (OrderField<M, ?> order : orderBy) {
            orders.addAll(order.toOrders(ctx, cb));
        }
        if ((function == WindowFunction.NTILE || function == WindowFunction.NTH_VALUE) && term == 0) {
            throw new IllegalArgumentException(function + " requires a positive integer term");
        }
        Expression<?> resolvedFallback = fallback == null ? null : fallback.expression(ctx);
        if ((literal != null || fallback != null)
                && (converts(ctx, resolvedArgument) || converts(ctx, resolvedFallback))) {
            throw new ModelQueryDefinitionException(MqCode.MQ1508,
                    function + ": a fallback cannot be used with a converted operand");
        }
        if (literal != null) {
            resolvedFallback = cb.literal(literal);
        }
        return new WindowSpec(function, resolvedArgument, partitions, orders, frame, term, resolvedFallback);
    }

    /** The fields this window reads: its argument, if any, its partition keys and its order keys (R-EXE-05). */
    List<SelectField<M, ?>> readFields() {
        var fields = new ArrayList<SelectField<M, ?>>();
        if (argument != null) {
            fields.add(argument);
        }
        if (fallback != null) {
            fields.add(fallback);
        }
        fields.addAll(partitionBy);
        fields.addAll(orderedColumns());
        return fields;
    }

    /** The columns this window orders by, which the key append skips, so no key column is repeated (R-SRC-04). */
    List<SelectField<M, ?>> orderedColumns() {
        var columns = new ArrayList<SelectField<M, ?>>(orderBy.size());
        for (OrderField<M, ?> order : orderBy) {
            columns.add(order.column());
        }
        return List.copyOf(columns);
    }

    void checkSourceVocabulary(SourceVocabulary vocabulary) {
        if (argument != null) {
            vocabulary.field(argument);
        }
        if (fallback != null) {
            vocabulary.field(fallback);
        }
        partitionBy.forEach(vocabulary::field);
        orderBy.forEach(order -> vocabulary.field(order.column()));
    }

    void checkTreats(TreatChecks checks) {
        // A window computes over its partition's rows, as an aggregate over its group does: no cell measured a
        // treated argument there, so it is refused as an aggregate argument is, in a query or a source (R-COL-35).
        checks.using(TreatUse.AGGREGATE, () -> {
            checks.field(argument);
            checks.field(fallback);
        });
        checks.using(TreatUse.GROUP_BY, () -> partitionBy.forEach(checks::field));
        checks.using(TreatUse.ORDER, () -> orderBy.forEach(order -> checks.field(order.column())));
    }

    private static List<String> names(List<? extends SelectField<?, ?>> fields) {
        return fields.stream().map(SelectField::name).toList();
    }

    private static List<String> keys(List<? extends OrderField<?, ?>> orders) {
        return orders.stream().map(order -> order.column().name() + (order.ascending() ? " asc" : " desc")).toList();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof WindowField<?, ?> other
                && model.equals(other.model)
                && function == other.function
                && type.equals(other.type)
                && Objects.equals(argument == null ? null : argument.name(),
                        other.argument == null ? null : other.argument.name())
                && names(partitionBy).equals(names(other.partitionBy))
                && keys(orderBy).equals(keys(other.orderBy))
                && term == other.term
                && Objects.equals(fallback, other.fallback)
                && Objects.equals(literal, other.literal)
                && frame == other.frame
                && Objects.equals(property, other.property);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public String toString() {
        return name();
    }
}
