package com.rey.modelquery.core;

import com.rey.modelquery.core.Condition.Kind;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

/**
 * The recording engine behind {@link Filters} and {@link Having}: an AND group that records one {@link Filter} per
 * filter added, over any {@link SelectField}, each with the {@link Condition} it records (R-INS-01). Each subclass
 * exposes it through its public builder type {@code G}, whose signatures decide which selections are accepted:
 * {@code Filters} takes a {@code ColumnField} and {@code Having} an {@code AggregateField} (R-COL-06, R-AGG-06), so
 * the skip and {@code Optional} semantics are shared, not copied.
 *
 * <p>A group lives only while its operator runs; {@link #collect} freezes what it recorded into an immutable list,
 * which is what a {@link ModelQuery} keeps (INV-9). The group is closed once {@code collect} returns, so a reference
 * kept past the operator fails loudly, with {@code MQ1303}, instead of adding filters nobody reads (D-23). A nested
 * group ({@code or}
 * branch, {@code not}, {@code when}, {@code apply}, {@code exists}) is collected the same way.
 *
 * @param <M> the model the query maps to
 * @param <G> the public builder type the operators receive
 */
abstract class ConditionGroup<M, G> {

    private final List<Filter> filters = new ArrayList<>();
    /** The builder's public name and the clause its operator fills, for misuse messages. */
    private final String builder;
    private final String clause;
    private boolean closed;
    /** Set while a nested group is collected, so a filter meant for the branch cannot land here by mistake. */
    private boolean nesting;

    ConditionGroup(String builder, String clause) {
        this.builder = builder;
        this.clause = clause;
    }

    /** This group as the builder its operator receives. */
    abstract G self();

    /** An empty group for a nested {@code or}, {@code not}, {@code when} or {@code apply} operator. */
    abstract ConditionGroup<M, G> child();

    /** Checks {@code column} before a filter over it is recorded, or skipped. */
    abstract void check(SelectField<M, ?> column);

    /** Runs {@code operator} on {@code group} and returns the filters it added, as an immutable list. */
    static <M, G> List<Filter> collect(ConditionGroup<M, G> group, UnaryOperator<G> operator) {
        // Every filter added to the group counts, so a statement-style operator that ignores a return value
        // loses nothing; the operator's own result carries no extra information.
        try {
            operator.apply(group.self());
            return List.copyOf(group.filters);
        } finally {
            group.closed = true;
        }
    }

    /**
     * Runs the two-argument {@code operator} on {@code group}, the shape a correlated {@code exists} takes: its
     * correlation receives the sub-select's inner group and its {@link Outer}.
     */
    static <M, G, X> List<Filter> collect(ConditionGroup<M, G> group, BiFunction<G, X, G> operator, X argument) {
        try {
            operator.apply(group.self(), argument);
            return List.copyOf(group.filters);
        } finally {
            group.closed = true;
        }
    }

    /** Marks this group as in use by a nested operator, so a filter meant for the branch cannot land here. */
    final void beginNesting() {
        checkOpen();
        nesting = true;
    }

    /** Ends {@link #beginNesting()}. */
    final void endNesting() {
        nesting = false;
    }

    /** The predicates of one group against one build's joins, rendered as {@link #clausePredicates} renders. */
    static List<Predicate> toPredicates(List<Filter> filters, JoinContext ctx) {
        return clausePredicates(List.of(filters), ctx).get(0);
    }

    /**
     * The predicates of each clause of {@code clauses} ({@code where}, then {@code having}) against one build's joins,
     * each clause in order, leaving out filters that hold for every row. Every {@code or} and {@code not} renders
     * after every other filter of every clause: an INNER join the rest of the query needs then already exists for them
     * to reuse (R-FLT-10), where rendering one first would join the path LEFT and the rest would join it again (D-26).
     */
    static List<List<Predicate>> clausePredicates(List<List<Filter>> clauses, JoinContext ctx) {
        return ctx.renderFilters(() -> renderClauses(clauses, ctx));
    }

    private static List<List<Predicate>> renderClauses(List<List<Filter>> clauses, JoinContext ctx) {
        var rendered = new ArrayList<List<Optional<Predicate>>>(clauses.size());
        for (List<Filter> filters : clauses) {
            var clause = new ArrayList<Optional<Predicate>>(filters.size());
            for (Filter filter : filters) {
                clause.add(leftJoining(filter) ? null : filter.toPredicate(ctx));
            }
            rendered.add(clause);
        }
        var result = new ArrayList<List<Predicate>>(clauses.size());
        for (int c = 0; c < clauses.size(); c++) {
            List<Filter> filters = clauses.get(c);
            for (int i = 0; i < filters.size(); i++) {
                if (leftJoining(filters.get(i))) {
                    rendered.get(c).set(i, filters.get(i).toPredicate(ctx));
                }
            }
            var predicates = new ArrayList<Predicate>();
            rendered.get(c).forEach(predicate -> predicate.ifPresent(predicates::add));
            result.add(predicates);
        }
        return result;
    }

    /** The conditions {@code filters} recorded, in order (R-INS-01). */
    static List<Condition> conditions(List<Filter> filters) {
        return filters.stream().map(filter -> ((Recorded) filter).condition()).toList();
    }

    /** A renderer or mapped column that can hide a sub-query from the join tree (D-427). */
    static boolean opaque(Filter filter, Set<String> opaquePaths) {
        Condition condition = ((Recorded) filter).condition();
        if (opaque(condition, true) || ExpressionField.containsFunction(condition)) {
            return true;
        }
        if (opaquePaths.isEmpty()) {
            return false;
        }
        var columns = new ArrayList<ColumnField<?, ?, ?>>();
        Expr.conditions(condition, columns);
        return columns.stream().anyMatch(column -> opaquePaths.stream().anyMatch(path ->
                path.equals(column.path()) || path.startsWith(column.path() + ".")
                        || column.path().startsWith(path + ".")));
    }

    /** Only the current scope decides how to correlate its row. A write checks every scope (D-427, D-429). */
    static boolean opaque(Condition condition, boolean descendIntoSubqueries) {
        return switch (condition.kind()) {
            case CUSTOM, OPERATOR -> true;
            case EXISTS, NOT_EXISTS, EXISTS_SUBSELECT, NOT_EXISTS_SUBSELECT -> descendIntoSubqueries
                    && condition.children().stream().anyMatch(child -> opaque(child, true));
            default -> condition.children().stream().anyMatch(child -> opaque(child, descendIntoSubqueries));
        };
    }

    private static boolean leftJoining(Filter filter) {
        return ((Recorded) filter).filter() instanceof LeftJoining;
    }

    /** An {@code or} or {@code not}: the joins it is the first to need resolve as LEFT (R-FLT-10). */
    private record LeftJoining(Filter filter) implements Filter {
        @Override
        public Optional<Predicate> toPredicate(JoinContext ctx) {
            return ctx.leftJoining(() -> filter.toPredicate(ctx));
        }
    }

    /** A filter with the condition it records: every filter a group holds is one, so none lacks its condition. */
    private record Recorded(Condition condition, Filter filter) implements Filter {
        @Override
        public Optional<Predicate> toPredicate(JoinContext ctx) {
            return filter.toPredicate(ctx);
        }
    }

    // ---- equality and comparison

    final <C> G eq(SelectField<M, C> column, C value) {
        C converted = bound(column, required(column, "eq", value));
        return record(column, Condition.of(Kind.EQ, column, List.of(value)).withBoundValues(List.of(converted)),
                (ctx, expression, operands) -> {
                    C v = operands.get(0);
                    return Optional.of(inlines(ctx)
                            ? ctx.cb().equal(expression, parameter(column, "eq", ctx, expression, v))
                            : ctx.cb().equal(expression, v));
                });
    }

    final <C> G eq(SelectField<M, C> column, Optional<? extends C> value) {
        return present(column, value) ? eq(column, value.get()) : self();
    }

    final <C> G ne(SelectField<M, C> column, C value) {
        C converted = bound(column, required(column, "ne", value));
        Condition condition = Condition.of(Kind.NE, column, List.of(value)).withBoundValues(List.of(converted));
        return record(column, condition, (ctx, expression, operands) -> {
            CriteriaBuilder cb = ctx.cb();
            C v = operands.get(0);
            // Plain SQL <> would drop NULL rows, which a report's "not X" means to keep (R-FLT-04). Rendered for
            // every column: a non-null attribute can still read NULL through a LEFT join.
            Predicate notEqual = inlines(ctx)
                    ? cb.notEqual(expression, parameter(column, "ne", ctx, expression, v))
                    : cb.notEqual(expression, v);
            return Optional.of(cb.or(notEqual, cb.isNull(expression)));
        });
    }

    final <C> G ne(SelectField<M, C> column, Optional<? extends C> value) {
        return present(column, value) ? ne(column, value.get()) : self();
    }

    final <C extends Comparable<? super C>> G gt(SelectField<M, C> column, C value) {
        C converted = bound(column, required(column, "gt", value), Comparable.class, "gt");
        return record(column, Condition.of(Kind.GT, column, List.of(value)).withBoundValues(List.of(converted)),
                (ctx, expression, operands) -> {
                    C v = operands.get(0);
                    return Optional.of(inlines(ctx)
                            ? ctx.cb().greaterThan(expression, parameter(column, "gt", ctx, expression, v))
                            : ctx.cb().greaterThan(expression, v));
                });
    }

    final <C extends Comparable<? super C>> G gt(SelectField<M, C> column, Optional<? extends C> value) {
        return present(column, value) ? gt(column, value.get()) : self();
    }

    final <C extends Comparable<? super C>> G gte(SelectField<M, C> column, C value) {
        C converted = bound(column, required(column, "gte", value), Comparable.class, "gte");
        return record(column, Condition.of(Kind.GTE, column, List.of(value)).withBoundValues(List.of(converted)),
                (ctx, expression, operands) -> {
                    C v = operands.get(0);
                    return Optional.of(inlines(ctx)
                            ? ctx.cb().greaterThanOrEqualTo(expression, parameter(column, "gte", ctx, expression, v))
                            : ctx.cb().greaterThanOrEqualTo(expression, v));
                });
    }

    final <C extends Comparable<? super C>> G gte(SelectField<M, C> column, Optional<? extends C> value) {
        return present(column, value) ? gte(column, value.get()) : self();
    }

    final <C extends Comparable<? super C>> G lt(SelectField<M, C> column, C value) {
        C converted = bound(column, required(column, "lt", value), Comparable.class, "lt");
        return record(column, Condition.of(Kind.LT, column, List.of(value)).withBoundValues(List.of(converted)),
                (ctx, expression, operands) -> {
                    C v = operands.get(0);
                    return Optional.of(inlines(ctx)
                            ? ctx.cb().lessThan(expression, parameter(column, "lt", ctx, expression, v))
                            : ctx.cb().lessThan(expression, v));
                });
    }

    final <C extends Comparable<? super C>> G lt(SelectField<M, C> column, Optional<? extends C> value) {
        return present(column, value) ? lt(column, value.get()) : self();
    }

    final <C extends Comparable<? super C>> G lte(SelectField<M, C> column, C value) {
        C converted = bound(column, required(column, "lte", value), Comparable.class, "lte");
        return record(column, Condition.of(Kind.LTE, column, List.of(value)).withBoundValues(List.of(converted)),
                (ctx, expression, operands) -> {
                    C v = operands.get(0);
                    return Optional.of(inlines(ctx)
                            ? ctx.cb().lessThanOrEqualTo(expression, parameter(column, "lte", ctx, expression, v))
                            : ctx.cb().lessThanOrEqualTo(expression, v));
                });
    }

    final <C extends Comparable<? super C>> G lte(SelectField<M, C> column, Optional<? extends C> value) {
        return present(column, value) ? lte(column, value.get()) : self();
    }

    final <C extends Comparable<? super C>> G range(
            SelectField<M, C> column, Optional<? extends C> fromInclusive, Optional<? extends C> toExclusive) {
        return bounds(column, fromInclusive, toExclusive, false);
    }

    final <C extends Comparable<? super C>> G between(SelectField<M, C> column, C fromInclusive, C toInclusive) {
        C lower = bound(column, required(column, "between", fromInclusive), Comparable.class, "between");
        C upper = bound(column, required(column, "between", toInclusive), Comparable.class, "between");
        Condition condition = Condition.of(Kind.BETWEEN, column, List.of(fromInclusive, toInclusive))
                .withBoundValues(List.of(lower, upper));
        return record(column, condition,
                (ctx, expression, operands) -> {
                    C from = operands.get(0);
                    C to = operands.get(1);
                    return Optional.of(inlines(ctx)
                            ? ctx.cb().between(expression, parameter(column, "between", ctx, expression, from),
                                    parameter(column, "between", ctx, expression, to))
                            : ctx.cb().between(expression, from, to));
                });
    }

    final <C extends Comparable<? super C>> G between(
            SelectField<M, C> column, Optional<? extends C> fromInclusive, Optional<? extends C> toInclusive) {
        Objects.requireNonNull(fromInclusive, "fromInclusive");
        Objects.requireNonNull(toInclusive, "toInclusive");
        if (fromInclusive.isPresent() && toInclusive.isPresent()) {
            return between(column, fromInclusive.get(), toInclusive.get());
        }
        return bounds(column, fromInclusive, toInclusive, true);
    }

    /** {@code column >= from}, then {@code column < to} or {@code <= to}; each bound skipped on its own when empty. */
    private <C extends Comparable<? super C>> G bounds(
            SelectField<M, C> column, Optional<? extends C> from, Optional<? extends C> to, boolean toInclusive) {
        guard(column, "column");
        requireAttribute(column, Comparable.class, "between");
        C lowerValue = Objects.requireNonNull(from, "fromInclusive").orElse(null);
        C upperValue = Objects.requireNonNull(to, toInclusive ? "toInclusive" : "toExclusive").orElse(null);
        C lowerBound = boundOrNull(column, lowerValue);
        C upperBound = boundOrNull(column, upperValue);
        if (lowerBound == null && upperBound == null) {
            return self();
        }
        // Recorded as rendered: both bounds of a range, else the one comparison left (R-INS-01). Both bounds of a
        // between never get here.
        Condition condition = lowerBound == null
                ? Condition.of(toInclusive ? Kind.LTE : Kind.LT, column, List.of(upperValue))
                        .withBoundValues(List.of(upperBound))
                : upperBound == null
                        ? Condition.of(Kind.GTE, column, List.of(lowerValue)).withBoundValues(List.of(lowerBound))
                        : Condition.of(Kind.RANGE, column, List.of(lowerValue, upperValue))
                                .withBoundValues(List.of(lowerBound, upperBound));
        return record(column, condition, (ctx, expression, operands) -> {
            CriteriaBuilder cb = ctx.cb();
            C lower = lowerBound == null ? null : operands.get(0);
            C upper = upperBound == null ? null : operands.get(operands.size() - 1);
            var parts = new ArrayList<Predicate>(2);
            String operation = toInclusive ? "between" : "range";
            boolean inline = inlines(ctx);
            if (lower != null) {
                parts.add(inline
                        ? cb.greaterThanOrEqualTo(expression, parameter(column, operation, ctx, expression, lower))
                        : cb.greaterThanOrEqualTo(expression, lower));
            }
            if (upper != null && inline) {
                Expression<C> parameter = parameter(column, operation, ctx, expression, upper);
                parts.add(toInclusive ? cb.lessThanOrEqualTo(expression, parameter)
                        : cb.lessThan(expression, parameter));
            } else if (upper != null) {
                parts.add(toInclusive ? cb.lessThanOrEqualTo(expression, upper) : cb.lessThan(expression, upper));
            }
            return Optional.of(and(cb, parts));
        });
    }

    // ---- sets

    /**
     * A condition no row meets, FALSE: nothing to resolve, so no join either (R-FLT-02, D-92). Shared by an empty
     * {@code in} and an empty {@code or}, so it records the {@code condition} each passes.
     */
    private G none(Condition condition) {
        return record(condition, ctx -> Optional.of(ctx.cb().disjunction()));
    }

    final <C> G in(SelectField<M, C> column, Collection<? extends C> values) {
        List<C> copy = elements(column, "in", values);
        Condition condition = Condition.of(Kind.IN, column, List.copyOf(values)).withBoundValues(copy);
        if (copy.isEmpty()) {
            // An empty selection means "none of these" (R-FLT-02).
            return none(condition);
        }
        return record(column, condition, (ctx, expression, operands) -> {
            List<Predicate> chunks = inChunks(column, "in", expression, operands, ctx);
            return Optional.of(chunks.size() == 1 ? chunks.get(0) : ctx.cb().or(chunks.toArray(Predicate[]::new)));
        });
    }

    final <C> G in(SelectField<M, C> column, Optional<? extends Collection<? extends C>> values) {
        return present(column, values) ? in(column, values.get()) : self();
    }

    final <C> G notIn(SelectField<M, C> column, Collection<? extends C> values) {
        List<C> copy = elements(column, "notIn", values);
        Condition condition = Condition.of(Kind.NOT_IN, column, List.copyOf(values)).withBoundValues(copy);
        if (copy.isEmpty()) {
            // Holds for every row rather than being skipped: it still counts as a filter inside a group.
            return record(condition, ctx -> Optional.empty());
        }
        return record(column, condition, (ctx, expression, operands) -> {
            CriteriaBuilder cb = ctx.cb();
            List<Predicate> notIn = inChunks(column, "notIn", expression, operands, ctx).stream()
                    .map(cb::not)
                    .toList();
            // NULL is unknown in every chunk, so it is ORed in once, outside their AND: NULLs match (R-FLT-04).
            return Optional.of(cb.or(and(cb, notIn), cb.isNull(expression)));
        });
    }

    final <C> G notIn(SelectField<M, C> column, Optional<? extends Collection<? extends C>> values) {
        return present(column, values) ? notIn(column, values.get()) : self();
    }

    final <C> G in(SelectField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second) {
        // Arrays.asList, not List.of: a null operand must reach the MQ1301 check, not throw NPE first.
        return inFields(column, "in", Kind.IN, Arrays.asList(first, second));
    }

    final <C> G in(SelectField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second,
            ScalarField<M, C> third) {
        return inFields(column, "in", Kind.IN, Arrays.asList(first, second, third));
    }

    final <C> G notIn(SelectField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second) {
        return inFields(column, "notIn", Kind.NOT_IN, Arrays.asList(first, second));
    }

    final <C> G notIn(SelectField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second,
            ScalarField<M, C> third) {
        return inFields(column, "notIn", Kind.NOT_IN, Arrays.asList(first, second, third));
    }

    /**
     * {@code column IN (operands)} against operand expressions, or the null-safe {@code NOT IN} (R-FLT-19). The
     * operands are recorded as the condition's {@code operands()}, not its values (R-INS-09); a null operand throws
     * {@code MQ1301}.
     */
    @SuppressWarnings("rawtypes")
    private <C> G inFields(SelectField<M, C> column, String operator, Kind kind, List<ScalarField<M, C>> operands) {
        guard(column, "column");
        for (ScalarField<M, C> operand : operands) {
            if (operand == null) {
                throw new ModelQueryDefinitionException(MqCode.MQ1301, column + ": " + operator
                        + "(...) received a null operand; pass a column or an expression");
            }
            guard(operand, "operand");
            checkStoredAlike(operator, column, operand);
            checkParamTypes(operator, column, operand);
        }
        Kind recorded = kind == Kind.IN ? Kind.IN_FIELDS : Kind.NOT_IN_FIELDS;
        return record(Condition.inFields(recorded, column, operands), ctx -> {
            CriteriaBuilder cb = ctx.cb();
            Expression<?> expression = operand(column, ctx);
            Expression<?>[] values = operands.stream().map(operand -> operand(operand, ctx))
                    .toArray(Expression[]::new);
            // An operand value the database compares against; the set is definition text, not a bind (R-COL-18).
            Predicate in = expression.in(values);
            // NULL is unknown in the IN, so it is ORed in once, outside it: NULLs match (R-FLT-04, R-FLT-19).
            return Optional.of(kind == Kind.IN ? in : cb.or(cb.not(in), cb.isNull(expression)));
        });
    }

    // ---- strings

    final G like(SelectField<M, String> column, String value, LikeMode mode) {
        String pattern = Objects.requireNonNull(mode, "mode")
                .pattern(bound(column, required(column, "like", value), String.class, "like"));
        return record(Condition.like(Kind.LIKE, column, value, mode).withBoundValues(List.of(pattern)),
                ctx -> {
                    Expression<String> expression = column.expression(ctx);
                    return Optional.of(inlines(ctx)
                            ? like(ctx.cb(), expression, parameter(column, "like", ctx, expression, pattern), mode)
                            : like(ctx.cb(), expression, pattern, mode));
                });
    }

    /** {@code LIKE}, with the escape character only when the pattern was escaped, i.e. not {@code EXACT}. */
    private static Predicate like(CriteriaBuilder cb, Expression<String> expression, String pattern, LikeMode mode) {
        return mode == LikeMode.EXACT ? cb.like(expression, pattern)
                : cb.like(expression, pattern, LikeMode.escapeCharacter());
    }

    /** {@link #like(CriteriaBuilder, Expression, String, LikeMode)} with the pattern an expression. */
    private static Predicate like(CriteriaBuilder cb, Expression<String> expression, Expression<String> pattern,
            LikeMode mode) {
        return mode == LikeMode.EXACT ? cb.like(expression, pattern)
                : cb.like(expression, pattern, LikeMode.escapeCharacter());
    }

    final G like(SelectField<M, String> column, Optional<String> value, LikeMode mode) {
        Objects.requireNonNull(mode, "mode");
        return present(column, value) ? like(column, value.get(), mode) : self();
    }

    final G likeIgnoreCase(SelectField<M, String> column, String value, LikeMode mode) {
        Objects.requireNonNull(mode, "mode");
        String pattern = mode.pattern(
                bound(column, required(column, "likeIgnoreCase", value), String.class, "likeIgnoreCase"));
        String lowered = lower(pattern);
        Condition condition = Condition.like(Kind.LIKE_IGNORE_CASE, column, value, mode)
                .withBoundValues(List.of(pattern));
        return record(condition, ctx -> {
            CriteriaBuilder cb = ctx.cb();
            Expression<String> expression = column.expression(ctx);
            Expression<String> folded = cb.lower(expression);
            return Optional.of(convertedOperand(column, "likeIgnoreCase", ctx, expression, pattern)
                    .map(operand -> like(cb, folded, operand, mode))
                    .orElseGet(() -> inlines(ctx)
                            ? like(cb, folded, loweredParameter(column, "likeIgnoreCase", ctx, expression, lowered),
                                    mode)
                            : like(cb, folded, lowered, mode)));
        });
    }

    final G likeIgnoreCase(SelectField<M, String> column, Optional<String> value, LikeMode mode) {
        Objects.requireNonNull(mode, "mode");
        return present(column, value) ? likeIgnoreCase(column, value.get(), mode) : self();
    }

    final G eqIgnoreCase(SelectField<M, String> column, String value) {
        String v = bound(column, required(column, "eqIgnoreCase", value), String.class, "eqIgnoreCase");
        String lowered = lower(v);
        return record(Condition.of(Kind.EQ_IGNORE_CASE, column, List.of(value)).withBoundValues(List.of(v)), ctx -> {
            CriteriaBuilder cb = ctx.cb();
            Expression<String> expression = column.expression(ctx);
            Expression<String> folded = cb.lower(expression);
            return Optional.of(convertedOperand(column, "eqIgnoreCase", ctx, expression, v)
                    .map(operand -> cb.equal(folded, operand))
                    .orElseGet(() -> inlines(ctx)
                            ? cb.equal(folded, loweredParameter(column, "eqIgnoreCase", ctx, expression, lowered))
                            : cb.equal(folded, lowered)));
        });
    }

    /**
     * An ignore-case filter's value over a converted column: {@code lower(?)}, the parameter the provider's binder
     * types by {@code expression}'s mapping, so the mapping's converter runs on {@code value} and the database folds
     * both sides alike; empty, and the value lowered in Java as before, with no binder or where it doesn't type by
     * {@code expression} or says its mapping converts nothing (R-FLT-07, R-VND-24, D-177).
     */
    private static Optional<Expression<String>> convertedOperand(SelectField<?, ?> column, String operation,
            JoinContext ctx, Expression<String> expression, String value) {
        Optional<OperandBinder> binder = ctx.renderOptions().operandBinder()
                .filter(b -> b.typesBy(expression)
                        && ValueOperands.ask(column + ": " + operation, () -> b.converts(expression)));
        return binder.map(b -> ctx.cb().lower(ValueOperands.typedParameter(b, column + ": " + operation, ctx.cb(),
                expression, String.class, value, ctx.sink())));
    }

    final G eqIgnoreCase(SelectField<M, String> column, Optional<String> value) {
        return present(column, value) ? eqIgnoreCase(column, value.get()) : self();
    }

    /**
     * Whether a filter's value binds as an explicit parameter: only where the factory inlines a value given without
     * one; under the default setting {@code cb.equal(path, v)} already renders {@code ?} (R-FLT-08, R-VND-28).
     */
    private static boolean inlines(JoinContext ctx) {
        return ctx.renderOptions().inlinesValues();
    }

    /**
     * {@code value} as an explicit statement parameter on the right of {@code column}'s {@code operation}: typed by
     * {@code typedBy}'s mapping, or by the column a {@code coalesce}, {@code nullIf}, {@code round} or aggregate over
     * it takes over; else one only a mapping-independent value takes, the rest {@code MQ1502} naming the filter and
     * the column (R-FLT-08, R-FLT-21, D-402).
     */
    @SuppressWarnings("unchecked")
    private static <C> Expression<C> parameter(SelectField<?, ?> column, String operation, JoinContext ctx,
            Expression<?> typedBy, C value) {
        return (Expression<C>) ExpressionField.inferredOperand(ctx, column, typedBy,
                ColumnField.boxed(attributeType(column)), value, parameterLabel(column, operation));
    }

    /**
     * {@link #parameter} for the right of an ignore-case filter, compared with {@code lower(typedBy)}: a function's
     * result, which converts nothing, so no column is inferred (R-FLT-07).
     */
    @SuppressWarnings("unchecked")
    private static <C> Expression<C> loweredParameter(SelectField<?, ?> column, String operation, JoinContext ctx,
            Expression<?> typedBy, C value) {
        return (Expression<C>) ValueOperands.valueOperand(ctx.renderOptions(), ctx.cb(), typedBy,
                ColumnField.boxed(attributeType(column)), value, parameterLabel(column, operation), ctx.sink());
    }

    private static String parameterLabel(SelectField<?, ?> column, String operation) {
        return column + ": " + operation + "(...) under inline value handling";
    }

    // ---- null-safe equality (R-FLT-29)

    /** {@code MQ1001} for two fields {@code operation} compares that do not store their values alike (R-COL-14). */
    static void checkStoredAlike(String operation, SelectField<?, ?> left, SelectField<?, ?> right) {
        // The database compares stored values, and no converter applies to a column. An expression has only its type.
        if ((converted(left) != null || converted(right) != null) && attributeType(left) != attributeType(right)
                || WindowMapping.storedUnlike(left, right, false)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1001, String.format(
                    "%s: %s (%s) and %s (%s) do not store their values alike; compare columns stored alike, or write "
                            + "the predicate with Filters.add", operation, left, WindowMapping.describe(left), right,
                    WindowMapping.describe(right)));
        }
    }

    /**
     * {@code column} null-safely equal to {@code value}, or unequal when {@code negated}: a {@code null} value is the
     * value NULL, resolved here. Both forms are two-valued, so they hold under {@code not} (R-FLT-05, INV-5).
     */
    final <C> G nullSafe(SelectField<M, C> column, C value, boolean negated) {
        String operator = negated ? "distinctFrom" : "notDistinctFrom";
        Kind kind = negated ? Kind.DISTINCT_FROM : Kind.NOT_DISTINCT_FROM;
        if (value == null) {
            guard(column, "column");
            return record(Condition.of(kind, column, List.of()), ctx -> {
                Expression<C> expression = column.expression(ctx);
                return Optional.of(negated ? ctx.cb().isNotNull(expression) : ctx.cb().isNull(expression));
            });
        }
        C converted = bound(column, required(column, operator, value));
        Condition condition = Condition.of(kind, column, List.of(value)).withBoundValues(List.of(converted));
        return record(column, condition, (ctx, expression, operands) -> {
            CriteriaBuilder cb = ctx.cb();
            C v = operands.get(0);
            // Branched as eq and ne are: an Object operand would pick the value overload for a parameter too.
            Expression<C> operand = inlines(ctx) ? parameter(column, operator, ctx, expression, v) : null;
            if (negated) {
                Predicate differs = operand == null ? cb.notEqual(expression, v) : cb.notEqual(expression, operand);
                return Optional.of(cb.or(differs, cb.isNull(expression)));
            }
            Predicate equal = operand == null ? cb.equal(expression, v) : cb.equal(expression, operand);
            return Optional.of(cb.and(equal, cb.isNotNull(expression)));
        });
    }

    final <C> G nullSafe(SelectField<M, C> column, Optional<? extends C> value, boolean negated) {
        return present(column, value) ? nullSafe(column, value.get(), negated) : self();
    }

    /** {@code left} null-safely equal to {@code right}, or unequal when {@code negated} (R-FLT-29). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    final <C> G nullSafe(SelectField<M, C> left, SelectField<M, C> right, boolean negated) {
        guard(left, "left");
        guard(right, "right");
        String operator = negated ? "distinctFrom" : "notDistinctFrom";
        checkStoredAlike(operator, left, right);
        checkParamTypes(operator, left, right);
        return record(Condition.nullSafe(negated ? Kind.DISTINCT_FROM_COLUMN : Kind.NOT_DISTINCT_FROM_COLUMN, left,
                right), ctx -> {
            CriteriaBuilder cb = ctx.cb();
            Expression l = operand(left, ctx);
            Expression r = operand(right, ctx);
            var nativeForm = ctx.renderOptions().nullSafeEqualityRenderer();
            if (nativeForm.isPresent()) {
                var renderer = nativeForm.get();
                return Optional.of(negated ? renderer.distinctFrom(cb, l, r) : renderer.notDistinctFrom(cb, l, r));
            }
            // Not a bare a = b OR (both null): exactly one NULL would make that NULL, and its negation would drop rows.
            Predicate same = cb.or(cb.and(cb.equal(l, r), cb.isNotNull(l), cb.isNotNull(r)),
                    cb.and(cb.isNull(l), cb.isNull(r)));
            return Optional.of(negated ? cb.not(same) : same);
        });
    }

    // ---- nulls

    final G isNull(SelectField<M, ?> column) {
        guard(column, "column");
        return record(Condition.of(Kind.IS_NULL, column, List.of()),
                ctx -> Optional.of(ctx.cb().isNull(column.expression(ctx))));
    }

    final G isNotNull(SelectField<M, ?> column) {
        guard(column, "column");
        return record(Condition.of(Kind.IS_NOT_NULL, column, List.of()),
                ctx -> Optional.of(ctx.cb().isNotNull(column.expression(ctx))));
    }

    final G isNull(SelectField<M, ?> column, Optional<Boolean> isNull) {
        if (!present(column, isNull)) {
            return self();
        }
        return isNull.get() ? isNull(column) : isNotNull(column);
    }

    /** {@code field}'s expression as a comparison or IN operand, where a column-typed constant may stand (R-COL-27). */
    private static Expression<?> operand(SelectField<?, ?> field, JoinContext ctx) {
        return field instanceof ExpressionField<?, ?> expression ? expression.operand(ctx) : field.expression(ctx);
    }

    // ---- selection against selection

    @SuppressWarnings({"unchecked", "rawtypes"})
    final <C> G compare(SelectField<M, C> left, Op op, SelectField<M, C> right) {
        guard(left, "left");
        Objects.requireNonNull(op, "op");
        guard(right, "right");
        checkStoredAlike("compare " + op, left, right);
        checkParamTypes("compare", left, right);
        return record(Condition.compare(left, op, right), ctx -> {
            CriteriaBuilder cb = ctx.cb();
            // Raw: the ordering operators need a Comparable bound that compare's signature leaves open (api/12 §1).
            Expression l = operand(left, ctx);
            Expression r = operand(right, ctx);
            return Optional.of(switch (op) {
                case EQ -> cb.equal(l, r);
                case NE -> cb.notEqual(l, r);
                case LT -> cb.lessThan(l, r);
                case LTE -> cb.lessThanOrEqualTo(l, r);
                case GT -> cb.greaterThan(l, r);
                case GTE -> cb.greaterThanOrEqualTo(l, r);
            });
        });
    }

    // ---- custom operators (R-FLT-20..22)

    /**
     * {@code operator} over {@code column} and {@code value}: the value checked, converted and prepared here, once
     * (R-FLT-21), and bound as a statement parameter each time the filter renders, so every statement binds it.
     */
    final <C, V> G op(FilterOperator<C, V> operator, SelectField<M, C> column, V value) {
        Objects.requireNonNull(operator, "operator");
        // An array is copied: the caller's may change later, and a definition must not (INV-9).
        @SuppressWarnings("unchecked")
        V given = (V) Condition.copyOfArray(required(column, "op", value));
        if (given instanceof Optional<?> || given instanceof Collection<?> || given instanceof Map<?, ?>) {
            // A Collection operand is an IN, and a Map has no portable binding: no binder takes either (R-FLT-21).
            throw new ModelQueryDefinitionException(MqCode.MQ1502, column + ": op(" + operator.name()
                    + ") cannot bind a value of type " + given.getClass().getSimpleName() + "; an operator binds one "
                    + "value, and an Optional, a Collection or a Map is not one");
        }
        requireOperatorAttribute(operator, column);
        Object bound;
        if (operator.valueType() == null) {
            // As like: the converter runs first, and prepare builds on the attribute value (R-FLT-21, D-171).
            requirePreparable(operator, column);
            bound = prepared(operator, column,
                    uncheckedColumnValue(Condition.copyOfArray(bound(column, uncheckedColumnValue(given)))));
        } else {
            // prepare gets its own copy: sorting in place must preserve the value recorded before it (R-INS-13).
            bound = prepared(operator, column, uncheckedColumnValue(Condition.copyOfArray(given)));
        }
        Class<?> type = operator.valueType() != null ? operator.valueType() : ColumnField.boxed(attributeType(column));
        Condition condition = Condition.operator(operator, column, given).withBoundValues(List.of(bound));
        return record(condition, ctx -> {
            requireGate(operator, column, ctx);
            Expression<C> left = column.expression(ctx);
            String label = column + ": op(" + operator.name() + ")";
            Class<?> stored = operator.valueType() == null && bound instanceof Date
                    ? dateType(column, left, ctx) : null;
            @SuppressWarnings("unchecked")
            Expression<V> right = stored != null
                    ? (Expression<V>) ExpressionField.inferredOperand(ctx, column, left, type,
                            StoredDates.asStored(bound, stored), label)
                    : (Expression<V>) ValueOperands.valueOperand(ctx.renderOptions(), ctx.cb(),
                            operator.valueType() == null ? left : null, type, bound, label, ctx.sink());
            return Optional.of(rendered(operator, column, ctx, left, right));
        });
    }

    final <C, V> G op(FilterOperator<C, V> operator, SelectField<M, C> column, Optional<? extends V> value) {
        Objects.requireNonNull(operator, "operator");
        return present(column, value) ? op(operator, column, value.get()) : self();
    }

    /** {@code operator} of {@code left} against the field {@code right}, which binds nothing of its own (R-FLT-20). */
    @SuppressWarnings("unchecked")
    final <C, V> G op(FilterOperator<C, V> operator, SelectField<M, C> left, SelectField<M, V> right) {
        Objects.requireNonNull(operator, "operator");
        guard(left, "left");
        guard(right, "right");
        if (operator.valueType() == null) {
            checkStoredAlike("op(" + operator.name() + ")", left, right);
        }
        requireOperatorAttribute(operator, left);
        if (operator.valueType() == null) {
            checkParamTypes(operator.name(), left, right);
        } else {
            checkParamType(operator.name(), right, operator.valueType(), left);
        }
        return record(Condition.operator(operator, left, right), ctx -> {
            requireGate(operator, left, ctx);
            return Optional.of(rendered(operator, left, ctx, (Expression<C>) operand(left, ctx),
                    (Expression<V>) operand(right, ctx)));
        });
    }

    @SuppressWarnings("unchecked")
    private static <C> C uncheckedColumnValue(Object value) {
        return (C) value; // a FilterOperator<C, C>'s value is a C
    }

    /** {@code MQ1001} for a column whose attribute is not the type {@code requiringAttribute} named (R-COL-14). */
    private static void requireOperatorAttribute(FilterOperator<?, ?> operator, SelectField<?, ?> column) {
        Class<?> needed = operator.attributeType();
        Class<?> actual = ColumnField.boxed(attributeType(column));
        if (needed != null && !needed.isAssignableFrom(actual)) {
            ColumnField<?, ?, ?> field = converted(column);
            throw new ModelQueryDefinitionException(MqCode.MQ1001, String.format(
                    "%s: op(%s) needs a %s attribute, and the column reads one of type %s%s", column, operator.name(),
                    needed.getSimpleName(), actual.getSimpleName(), field == null ? ""
                            : " through its converter " + field.converterClass().getSimpleName()));
        }
    }

    /**
     * {@code MQ1001} for a {@code FilterOperator<C, C>} with a {@code prepare} on a converted column whose attribute
     * is not of the column's type: {@code prepare}, a {@code C -> C}, would be given the attribute value (R-FLT-21).
     */
    private static void requirePreparable(FilterOperator<?, ?> operator, SelectField<?, ?> column) {
        ColumnField<?, ?, ?> field = converted(column);
        if (operator.prepare() != null && field != null
                && ColumnField.boxed(field.attributeType()) != ColumnField.boxed(field.type())) {
            throw new ModelQueryDefinitionException(MqCode.MQ1001, String.format(
                    "%s: op(%s)'s prepare takes a %s, and the column's converter %s gives it an attribute of type %s;"
                            + " prepare runs on the converted value, so apply the operator to a column whose"
                            + " attribute is of its type", column, operator.name(),
                    ColumnField.boxed(field.type()).getSimpleName(), field.converterClass().getSimpleName(),
                    ColumnField.boxed(field.attributeType()).getSimpleName()));
        }
    }

    /** {@code value} through the operator's {@code prepare}, whose {@code null} or throw is {@code MQ1313}. */
    private static <V> V prepared(FilterOperator<?, V> operator, SelectField<?, ?> column, V value) {
        if (operator.prepare() == null) {
            return value;
        }
        V prepared;
        try {
            prepared = operator.prepare().apply(value);
        } catch (ModelQueryException e) {
            throw e; // an engine error keeps its own code
        } catch (RuntimeException e) {
            throw new ModelQueryDefinitionException(MqCode.MQ1313, column + ": op(" + operator.name()
                    + ")'s prepare threw " + e, e);
        }
        if (prepared == null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1313, column + ": op(" + operator.name()
                    + ")'s prepare returned null");
        }
        return prepared;
    }

    /**
     * For an operator that requires a feature, {@code MQ4015} when the target's vendor lacks it, then {@code MQ4014}
     * when the provider can't render it or no operator gate answers for it (R-FLT-20, R-VND-23).
     */
    private static void requireGate(FilterOperator<?, ?> operator, SelectField<?, ?> column, JoinContext ctx) {
        OperatorFeature feature = operator.feature();
        if (feature == null) {
            return;
        }
        OperatorGate gate = ctx.renderOptions().operatorGate().orElseThrow(() ->
                new ModelQueryConfigurationException(MqCode.MQ4014, column + ": op(" + operator.name()
                        + ") requires " + feature + ", and this rendering has no operator gate to tell whether the "
                        + "vendor and the persistence provider serve it"));
        // The vendor first: it is the real reason an operator can't run, whatever the provider renders (R-VND-23).
        if (!gate.vendorServes(feature)) {
            throw new ModelQueryConfigurationException(MqCode.MQ4015, column + ": op(" + operator.name()
                    + ") requires " + feature + ", which " + gate.vendor() + " lacks (VendorProfile#operators)");
        }
        if (!gate.providerServes(feature)) {
            throw new ModelQueryConfigurationException(MqCode.MQ4014, column + ": op(" + operator.name()
                    + ") requires " + feature + ", which the persistence provider can't render on " + gate.vendor()
                    + " (ProviderSupport#operators)");
        }
    }

    /**
     * The operator's predicate, {@code MQ1313} when its renderer returns {@code null} or throws; a
     * {@link ModelQueryException} it throws keeps its own code.
     */
    private static <C, V> Predicate rendered(FilterOperator<C, V> operator, SelectField<?, ?> column,
            JoinContext ctx, Expression<C> left, Expression<V> right) {
        Predicate predicate;
        try {
            predicate = operator.renderer().render(ctx::cb, left, right);
        } catch (ModelQueryException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ModelQueryDefinitionException(MqCode.MQ1313, column + ": op(" + operator.name()
                    + ")'s renderer threw " + e, e);
        }
        if (predicate == null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1313, column + ": op(" + operator.name()
                    + ")'s renderer returned null; an operator always renders a predicate");
        }
        return predicate;
    }

    // ---- composition: public here, since these signatures take G and so implement the builder's own

    public final G or(UnaryOperator<G> first, UnaryOperator<G> second) {
        return or(Arrays.asList(first, second));
    }

    public final G or(UnaryOperator<G> first, UnaryOperator<G> second, UnaryOperator<G> third) {
        return or(Arrays.asList(first, second, third));
    }

    public final G or(List<? extends UnaryOperator<G>> branches) {
        checkOpen();
        if (Objects.requireNonNull(branches, "branches").isEmpty()) {
            // No branch at all is "none of these" (D-92, P-3), as an empty `in` is (R-FLT-02).
            return none(Condition.group(Kind.OR, List.of()));
        }
        var groups = new ArrayList<List<Filter>>();
        for (UnaryOperator<G> branch : branches) {
            List<Filter> group = nested(Objects.requireNonNull(branch, "branch"), child());
            if (!group.isEmpty()) {
                groups.add(group); // a branch whose filters were all skipped is dropped (R-FLT-01)
            }
        }
        if (groups.isEmpty()) {
            return self(); // every branch had its filters all skipped, so the or is skipped (R-FLT-01)
        }
        List<List<Filter>> recorded = List.copyOf(groups);
        var branchConditions = new ArrayList<Condition>(recorded.size());
        for (List<Filter> group : recorded) {
            // A branch of several filters is an AND node, so or(a.and(b), c) and or(a, b, c) differ (D-101).
            List<Condition> conditions = conditions(group);
            branchConditions.add(conditions.size() == 1 ? conditions.get(0) : Condition.group(Kind.AND, conditions));
        }
        return record(Condition.group(Kind.OR, branchConditions), new LeftJoining(ctx -> {
            CriteriaBuilder cb = ctx.cb();
            var alternatives = new ArrayList<Predicate>(recorded.size());
            boolean someRead = false;
            boolean everyRead = true;
            for (List<Filter> group : recorded) {
                int reads = ctx.treatedReads();
                List<Predicate> parts = toPredicates(group, ctx);
                if (parts.isEmpty()) {
                    return Optional.empty(); // this branch holds for every row, so the or does too
                }
                boolean read = ctx.treatedReads() > reads;
                someRead |= read;
                everyRead &= read;
                alternatives.add(and(cb, parts));
            }
            if (someRead && !everyRead) {
                ctx.readsTreatedRootUnevenly(); // a branch without the treated read keeps the root whole (D-157)
            }
            return Optional.of(alternatives.size() == 1
                    ? alternatives.get(0)
                    : cb.or(alternatives.toArray(Predicate[]::new)));
        }));
    }

    public final G not(UnaryOperator<G> group) {
        List<Filter> negated = nested(Objects.requireNonNull(group, "group"), child());
        if (negated.isEmpty()) {
            return self(); // R-FLT-01
        }
        return record(Condition.group(Kind.NOT, conditions(negated)), new LeftJoining(ctx -> {
            CriteriaBuilder cb = ctx.cb();
            List<Predicate> parts = toPredicates(negated, ctx);
            // Plain NOT (R-FLT-05); a group holding for every row negates to one matching none.
            return Optional.of(parts.isEmpty() ? cb.disjunction() : cb.not(and(cb, parts)));
        }));
    }

    public final G when(boolean condition, UnaryOperator<G> group) {
        checkOpen();
        Objects.requireNonNull(group, "group");
        return condition ? apply(group) : self();
    }

    public final G apply(UnaryOperator<G> fragment) {
        List<Filter> added = nested(Objects.requireNonNull(fragment, "fragment"), child());
        filters.addAll(added);
        return self();
    }

    // ---- helpers

    /**
     * Collects {@code operator} on {@code group} as a nested group. This group refuses filters meanwhile, so a branch
     * lambda that adds to the outer builder by mistake fails instead of silently ANDing.
     */
    final List<Filter> nested(UnaryOperator<G> operator, ConditionGroup<M, G> group) {
        checkOpen();
        nesting = true;
        try {
            return collect(group, operator);
        } finally {
            nesting = false;
        }
    }

    static Predicate and(CriteriaBuilder cb, List<Predicate> parts) {
        return parts.size() == 1 ? parts.get(0) : cb.and(parts.toArray(Predicate[]::new));
    }

    private static Class<?> dateType(SelectField<?, ?> field, Expression<?> expression, JoinContext ctx) {
        if (field instanceof ColumnField<?, ?, ?> column && expression instanceof Path<?> path) {
            return StoredDates.storedType(column, path);
        }
        if (ExpressionField.carrier(field) instanceof ColumnField<?, ?, ?> column) {
            Class<?> type = StoredDates.storedType(column, column.path(ctx));
            // A fallback can widen a DATE to a TIMESTAMP. Let the provider infer the precision then (D-424).
            for (var result : ExpressionField.resultColumns(field)) {
                if (result != column && StoredDates.storedType(result, result.path(ctx)) != type) {
                    return null;
                }
            }
            return type;
        }
        return null;
    }

    private static <C> List<C> storedOperands(SelectField<?, ?> field, Expression<?> expression,
            JoinContext ctx, List<C> values) {
        if (!(values.get(0) instanceof Date)) {
            return values;
        }
        Class<?> type = dateType(field, expression, ctx);
        if (type == null) {
            return values;
        }
        return values.stream().map(value -> ConditionGroup.<C>uncheckedColumnValue(
                StoredDates.asStored(value, type))).toList();
    }

    @FunctionalInterface
    private interface ValueFilter<C> {
        Optional<Predicate> render(JoinContext ctx, Expression<C> expression, List<C> operands);
    }

    // The converter has run, but the attribute's temporal precision is known only on the resolved path.
    // Keep both the model values and the converted values on the condition independent of this execution.
    @SuppressWarnings("unchecked")
    private <C> G record(SelectField<M, C> column, Condition condition, ValueFilter<C> filter) {
        return record(condition, ctx -> {
            Expression<C> expression = column.expression(ctx);
            List<C> operands = (List<C>) condition.boundValues();
            return filter.render(ctx, expression, storedOperands(column, expression, ctx, operands));
        });
    }

    /** The one point a filter is recorded, with the condition it records, so no predicate lacks one (D-101). */
    final G record(Condition condition, Filter filter) {
        checkOpen();
        filters.add(new Recorded(Objects.requireNonNull(condition, "condition"), filter));
        return self();
    }

    /** Refuses a builder kept past its operator, or used while a nested operator runs, with {@code MQ1303} (D-23). */
    final void checkOpen() {
        if (closed) {
            throw new ModelQueryDefinitionException(MqCode.MQ1303, "This " + builder + " instance is only valid "
                    + "inside its " + clause + "(...) operator; add filters there");
        }
        if (nesting) {
            throw new ModelQueryDefinitionException(MqCode.MQ1303, "This " + builder + " instance is in use by a "
                    + "nested operator; add that operator's filters to the " + builder + " it receives");
        }
    }

    /** Whether an {@code Optional}-form filter applies; a {@code null} Optional is a programming error (D-19). */
    private boolean present(SelectField<M, ?> column, Optional<?> value) {
        guard(column, "column");
        return Objects.requireNonNull(value, "value").isPresent();
    }

    /** The checks every operator runs on a column it is given: the builder is open, the column non-null and valid. */
    private void guard(SelectField<M, ?> column, String name) {
        checkOpen();
        check(Objects.requireNonNull(column, name));
    }

    /** The value of a value-form filter; {@code null} throws {@code MQ1301}, since skipping must be explicit (P-3). */
    private <V> V required(SelectField<M, ?> column, String operator, V value) {
        check(Objects.requireNonNull(column, "column"));
        if (value == null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1301,
                    column + ": " + operator + "(...) received null; pass Optional.empty() to skip the filter");
        }
        return value;
    }

    /**
     * An immutable copy of {@code values}, each as the column binds it; the collection or any element being
     * {@code null} throws MQ1301.
     */
    private <C> List<C> elements(SelectField<M, C> column, String operator, Collection<? extends C> values) {
        var copy = new ArrayList<C>(required(column, operator, values).size());
        for (C value : values) {
            if (value == null) {
                throw new ModelQueryDefinitionException(MqCode.MQ1301, column + ": " + operator
                        + "(...) received a null element; NULL is matched with isNull(...)");
            }
            copy.add(bound(column, value));
        }
        return List.copyOf(copy);
    }

    /**
     * The value a filter on {@code column} binds for {@code value}: the attribute value for a column with a
     * {@link ColumnConverter}, or a {@code min} or {@code max} over one (R-AGG-04), converted once when the filter is
     * recorded, else {@code value} itself (R-COL-14).
     */
    @SuppressWarnings("unchecked")
    private static <C> C bound(SelectField<?, C> column, C value) {
        // A converted column's path is of the attribute's type although typed by the model's (D-37), and the bound
        // value is typed the same way, so the two still meet in one Criteria call.
        ColumnField<?, ?, C> values = ColumnField.valueColumn(column);
        return values != null ? (C) values.toAttribute(value) : value;
    }

    /** {@link #bound(SelectField, Object)} for an operator that needs the attribute to be a {@code needed}. */
    private static <C> C bound(SelectField<?, C> column, C value, Class<?> needed, String operator) {
        requireAttribute(column, needed, operator);
        return bound(column, value);
    }

    /**
     * Refuses {@code operator} on a converted column whose attribute is not a {@code needed}: the database applies
     * the operator to attribute values, whatever the model's type is (R-COL-14).
     */
    private static void requireAttribute(SelectField<?, ?> column, Class<?> needed, String operator) {
        ColumnField<?, ?, ?> field = converted(column);
        if (field != null && !needed.isAssignableFrom(field.attributeType())) {
            throw new ModelQueryDefinitionException(MqCode.MQ1001, String.format(
                    "%s: %s(...) needs a %s attribute, and the column's converter %s reads one of type %s",
                    column, operator, needed.getSimpleName(), field.converterClass().getSimpleName(),
                    field.attributeType().getSimpleName()));
        }
    }

    /** The {@link ColumnField} with a {@link ColumnConverter} that maps {@code column}'s values, or {@code null}. */
    static ColumnField<?, ?, ?> converted(SelectField<?, ?> column) {
        ColumnField<?, ?, ?> values = ColumnField.valueColumn(column);
        return values != null && values.isConverted() ? values : null;
    }

    static Class<?> attributeType(SelectField<?, ?> column) {
        ColumnField<?, ?, ?> values = ColumnField.valueColumn(column);
        return values != null ? values.attributeType() : column.type();
    }

    /** Only a bare param imposes this check. A converted counterpart contributes its attribute type (R-COL-40). */
    static void checkParamTypes(String operation, SelectField<?, ?> left, SelectField<?, ?> right) {
        QueryParam<?> param = bareParam(left);
        if (param != null) {
            checkParamType(operation, param, attributeType(right), right);
        } else if ((param = bareParam(right)) != null) {
            checkParamType(operation, param, attributeType(left), left);
        }
    }

    private static QueryParam<?> bareParam(SelectField<?, ?> field) {
        return field instanceof ExpressionField<?, ?> expression ? expression.bareParam() : null;
    }

    static void checkParamType(String operation, SelectField<?, ?> field, Class<?> expected) {
        checkParamType(operation, field, expected, null);
    }

    private static void checkParamType(String operation, SelectField<?, ?> field, Class<?> expected,
            SelectField<?, ?> counterpart) {
        QueryParam<?> param = bareParam(field);
        if (param != null) {
            checkParamType(operation, param, expected, counterpart);
        }
    }

    private static void checkParamType(String operation, QueryParam<?> param, Class<?> expected,
            SelectField<?, ?> counterpart) {
        Class<?> boxed = ColumnField.boxed(expected);
        if (param.type() != boxed) {
            String site = counterpart == null ? operation : operation + " against " + counterpart;
            throw new ModelQueryDefinitionException(MqCode.MQ1514, site + ": the param " + param
                    + " requires an operand of the same type; use a QueryParam<" + boxed.getSimpleName() + ">");
        }
    }

    private static <C> C boundOrNull(SelectField<?, C> column, C value) {
        return value == null ? null : bound(column, value);
    }

    /**
     * {@code expression IN} each run of at most {@code maxInListSize()} of {@code values}, in order (R-FLT-09). One
     * filter's values cannot be split across statements, so more of them than one statement binds throws
     * {@code MQ1306} here rather than failing in the database.
     */
    private static <C> List<Predicate> inChunks(SelectField<?, C> column, String operator, Expression<C> expression,
            List<C> values, JoinContext ctx) {
        RenderOptions options = ctx.renderOptions();
        if (values.size() > options.maxBindParameters()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1306, column + ": " + operator + "(...) received "
                    + values.size() + " values, more than the " + options.maxBindParameters()
                    + " bind parameters one statement takes");
        }
        int size = options.maxInListSize();
        var chunks = new ArrayList<Predicate>();
        for (int from = 0, to; from < values.size(); from = to) {
            to = from + Math.min(size, values.size() - from); // never from + size, which overflows a huge limit
            List<C> chunk = values.subList(from, to);
            // Under inline value handling each element is its own parameter, later elements included (R-FLT-08).
            chunks.add(!inlines(ctx) ? expression.in(chunk) : expression.in(chunk.stream()
                    .map(value -> parameter(column, operator, ctx, expression, value))
                    .toArray(Expression<?>[]::new)));
        }
        return chunks;
    }

    /**
     * The value side of an ignore-case filter over a column the provider's binder doesn't convert, lowered here rather
     * than as {@code lower(?)}: JPA 3.1 has no bound value expression, so {@code lower(literal)} would inline the value
     * (R-FLT-08), and H2 cannot type a bare {@code lower(?)}. A converted column's {@code lower(?)} is the binder's
     * typed parameter instead ({@link #convertedOperand}, R-FLT-07).
     */
    private static String lower(String value) {
        return value.toLowerCase(Locale.ROOT);
    }
}
