package com.rey.modelquery.core;

import com.rey.modelquery.core.Condition.Kind;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

/**
 * The {@link Filters} implementation: a {@link ConditionGroup} over {@link ScalarField}s, plus the {@code WHERE}-only
 * operators, {@code exists} and {@code add}. It lives only while a {@code where} operator runs.
 */
final class FilterGroup<M> extends ConditionGroup<M, Filters<M>> implements Filters<M> {

    /** Inside a sub-select or an {@code exists}, its root or path: every column must sit on it or below it. */
    private final TableField<?, ?> scope;
    /**
     * The code a column outside {@link #scope} raises: {@code MQ1302} inside {@code exists}, {@code MQ1003} in a
     * sub-select.
     */

    private final MqCode scopeCode;
    /** Whether a lifted outer column is allowed here, which it is inside a correlation (R-FLT-17). */
    private final boolean allowLifted;
    /**
     * The entity the enclosing query is rooted at, so a correlation's {@link Outer} rejects a column of another root
     * at definition ({@code MQ1311}); {@code null} when the group was built without a root (R-FLT-17).
     */
    private final Class<?> rootEntity;

    private FilterGroup(TableField<?, ?> scope, MqCode scopeCode, boolean allowLifted, Class<?> rootEntity) {
        super("Filters", "where");
        this.scope = scope;
        this.scopeCode = scopeCode;
        this.allowLifted = allowLifted;
        this.rootEntity = rootEntity;
    }

    /** Runs {@code operator} on an empty group and returns the filters it added, as an immutable list. */
    static <M> List<Filter> collect(UnaryOperator<Filters<M>> operator) {
        return collect(new FilterGroup<>(null, null, false, null), operator);
    }

    /**
     * As {@link #collect(UnaryOperator)}, with {@code rootEntity} as the query's root entity, so a correlation built
     * here checks a lifted column against it (R-FLT-17).
     */
    static <M> List<Filter> collect(Class<?> rootEntity, UnaryOperator<Filters<M>> operator) {
        return collect(new FilterGroup<>(null, null, false, rootEntity), operator);
    }

    /**
     * Collects a correlated child's {@code correlation} over the child's root, with {@code outer} lifting the parent's
     * columns; called once, when the plan names the child (R-FCH-25, INV-9).
     */
    static <M, C> List<Filter> collectChildCorrelation(Class<?> childRoot,
            BiFunction<Filters<C>, Outer<M, C>, Filters<C>> correlation, Outer<M, C> outer) {
        TableField<?, ?> scope = childRoot == null ? null : TableField.root(childRoot);
        return ConditionGroup.collect(new FilterGroup<C>(scope, MqCode.MQ1003, true, childRoot), correlation, outer);
    }

    /** Collects a {@link SubSelect#where} over {@code root}: every filter column must start there (R-FLT-15). */
    static <S> List<Filter> collectWhere(TableField<?, ?> root, UnaryOperator<Filters<S>> filters) {
        TableField<?, ?> checked = Objects.requireNonNull(root, "root");
        return collect(new FilterGroup<>(checked, MqCode.MQ1003, false, checked.rootEntity()),
                Objects.requireNonNull(filters, "filters"));
    }

    @Override
    Filters<M> self() {
        return this;
    }

    @Override
    FilterGroup<M> child() {
        return new FilterGroup<>(scope, scopeCode, allowLifted, rootEntity);
    }

    static <S> void checkSubSelectOrders(SubSelect<S, ?> rows, List<OrderField<S, ?>> orders) {
        var scope = new FilterGroup<S>(rows.root(), MqCode.MQ1003, false, rows.rootEntity());
        orders.forEach(order -> scope.check(order.column()));
    }

    /** A column must sit on the scope's path or below it: MQ1302 inside {@code exists}, MQ1003 in a sub-select. */
    @Override
    void check(SelectField<M, ?> column) {
        if (column instanceof ExpressionField<?, ?> expression) {
            // An expression's columns are checked as columns are (R-FLT-18): each of them, at any depth.
            for (ColumnField<?, ?, ?> read : expression.columns()) {
                checkColumn(read);
            }
            for (TableField<?, ?> read : ExpressionField.typeReads(expression)) {
                checkTable(read);
            }
        } else if (column instanceof ColumnField<?, ?, ?> plain) {
            checkColumn(plain);
        }
    }

    /** A {@code typeOf} node must sit on the scope's path or below it, as a column must (R-COL-36). */
    private void checkTable(TableField<?, ?> table) {
        if (scope != null && !table.isAtOrBelow(scope)) {
            throw new ModelQueryDefinitionException(scopeCode, "typeOf(" + table.describe() + ") sits outside "
                    + (scopeCode == MqCode.MQ1003 ? "the sub-select's root " : "the exists(...) path ")
                    + scope.describe());
        }
    }

    /** One column's scope check, shared by a plain filter and an expression's operands (R-FLT-18). */
    private void checkColumn(ColumnField<?, ?, ?> column) {
        if (scope == null) {
            return;
        }
        if (column.isLifted()) {
            if (allowLifted || column.childCorrelation() != null) {
                // The correlation's lifted outer column (R-FLT-17); the child load places a correlated child's lift.
                return;
            }
            // A sub-select's own where has its own root, not the enclosing query's: lifting there would read the
            // wrong row, so reject it at definition rather than render it against the sub-select's context.
            throw new ModelQueryDefinitionException(scopeCode, column
                    + " is a lifted outer column, which is not allowed here; lift it inside exists(...) instead");
        }
        if (!column.table().isAtOrBelow(scope)) {
            throw new ModelQueryDefinitionException(scopeCode, scopeCode == MqCode.MQ1003
                    ? column + " sits on " + column.table().describe() + ", not on the sub-select's root "
                            + scope.describe()
                    : column + " sits on " + column.table().describe() + ", outside the exists(...) path "
                            + scope.describe() + "; use a column on that path or below it");
        }
    }

    // ---- equality and comparison

    @Override
    public <C> Filters<M> eq(ScalarField<M, C> column, C value) {
        return super.eq(column, value);
    }

    @Override
    public <C> Filters<M> eq(ScalarField<M, C> column, Optional<? extends C> value) {
        return super.eq(column, value);
    }

    @Override
    public <C> Filters<M> ne(ScalarField<M, C> column, C value) {
        return super.ne(column, value);
    }

    @Override
    public <C> Filters<M> ne(ScalarField<M, C> column, Optional<? extends C> value) {
        return super.ne(column, value);
    }

    @Override
    public <C> Filters<M> notDistinctFrom(ScalarField<M, C> column, C value) {
        return super.nullSafe(column, value, false);
    }

    @Override
    public <C> Filters<M> notDistinctFrom(ScalarField<M, C> column, Optional<? extends C> value) {
        return super.nullSafe(column, value, false);
    }

    @Override
    public <C> Filters<M> notDistinctFromColumn(ScalarField<M, C> column, ScalarField<M, C> other) {
        return super.nullSafe(column, other, false);
    }

    @Override
    public <C> Filters<M> distinctFrom(ScalarField<M, C> column, C value) {
        return super.nullSafe(column, value, true);
    }

    @Override
    public <C> Filters<M> distinctFrom(ScalarField<M, C> column, Optional<? extends C> value) {
        return super.nullSafe(column, value, true);
    }

    @Override
    public <C> Filters<M> distinctFromColumn(ScalarField<M, C> column, ScalarField<M, C> other) {
        return super.nullSafe(column, other, true);
    }

    @Override
    public <C extends Comparable<? super C>> Filters<M> gt(ScalarField<M, C> column, C value) {
        return super.gt(column, value);
    }

    @Override
    public <C extends Comparable<? super C>> Filters<M> gt(ScalarField<M, C> column, Optional<? extends C> value) {
        return super.gt(column, value);
    }

    @Override
    public <C extends Comparable<? super C>> Filters<M> gte(ScalarField<M, C> column, C value) {
        return super.gte(column, value);
    }

    @Override
    public <C extends Comparable<? super C>> Filters<M> gte(ScalarField<M, C> column, Optional<? extends C> value) {
        return super.gte(column, value);
    }

    @Override
    public <C extends Comparable<? super C>> Filters<M> lt(ScalarField<M, C> column, C value) {
        return super.lt(column, value);
    }

    @Override
    public <C extends Comparable<? super C>> Filters<M> lt(ScalarField<M, C> column, Optional<? extends C> value) {
        return super.lt(column, value);
    }

    @Override
    public <C extends Comparable<? super C>> Filters<M> lte(ScalarField<M, C> column, C value) {
        return super.lte(column, value);
    }

    @Override
    public <C extends Comparable<? super C>> Filters<M> lte(ScalarField<M, C> column, Optional<? extends C> value) {
        return super.lte(column, value);
    }

    @Override
    public <C extends Comparable<? super C>> Filters<M> range(
            ScalarField<M, C> column, Optional<? extends C> fromInclusive, Optional<? extends C> toExclusive) {
        return super.range(column, fromInclusive, toExclusive);
    }

    @Override
    public <C extends Comparable<? super C>> Filters<M> between(
            ScalarField<M, C> column, C fromInclusive, C toInclusive) {
        return super.between(column, fromInclusive, toInclusive);
    }

    @Override
    public <C extends Comparable<? super C>> Filters<M> between(
            ScalarField<M, C> column, Optional<? extends C> fromInclusive, Optional<? extends C> toInclusive) {
        return super.between(column, fromInclusive, toInclusive);
    }

    // ---- sets

    @Override
    public <C> Filters<M> in(ScalarField<M, C> column, Collection<? extends C> values) {
        return super.in(column, values);
    }

    @Override
    public <C> Filters<M> in(ScalarField<M, C> column, Optional<? extends Collection<? extends C>> values) {
        return super.in(column, values);
    }

    @Override
    public <C> Filters<M> notIn(ScalarField<M, C> column, Collection<? extends C> values) {
        return super.notIn(column, values);
    }

    @Override
    public <C> Filters<M> notIn(ScalarField<M, C> column, Optional<? extends Collection<? extends C>> values) {
        return super.notIn(column, values);
    }

    // ---- the row's entity type (R-FLT-28)

    @Override
    @SafeVarargs
    public final <T> Filters<M> ofType(TableField<?, T> table, Class<? extends T> type, Class<? extends T>... more) {
        return typeFilter(table, Kind.OF_TYPE, varargs(table, "ofType", type, more));
    }

    @Override
    public <T> Filters<M> ofType(TableField<?, T> table, Collection<? extends Class<? extends T>> types) {
        return typeFilter(table, Kind.OF_TYPE, types);
    }

    @Override
    public <T> Filters<M> ofType(TableField<?, T> table,
            Optional<? extends Collection<? extends Class<? extends T>>> types) {
        return presentTypes(table, types) ? ofType(table, types.get()) : this;
    }

    @Override
    @SafeVarargs
    public final <T> Filters<M> notOfType(TableField<?, T> table, Class<? extends T> type,
            Class<? extends T>... more) {
        return typeFilter(table, Kind.NOT_OF_TYPE, varargs(table, "notOfType", type, more));
    }

    @Override
    public <T> Filters<M> notOfType(TableField<?, T> table, Collection<? extends Class<? extends T>> types) {
        return typeFilter(table, Kind.NOT_OF_TYPE, types);
    }

    @Override
    public <T> Filters<M> notOfType(TableField<?, T> table,
            Optional<? extends Collection<? extends Class<? extends T>>> types) {
        return presentTypes(table, types) ? notOfType(table, types.get()) : this;
    }

    private static List<Class<?>> varargs(TableField<?, ?> table, String operator, Class<?> type, Class<?>[] more) {
        if (more == null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1301, Objects.requireNonNull(table, "table").describe()
                    + ": " + operator + "(...) received a null type array");
        }
        var types = new ArrayList<Class<?>>(more.length + 1);
        types.add(type);
        types.addAll(Arrays.asList(more));
        return types;
    }

    private boolean presentTypes(TableField<?, ?> table, Optional<?> types) {
        checkOpen();
        Objects.requireNonNull(table, "table");
        return Objects.requireNonNull(types, "types").isPresent();
    }

    /**
     * {@code ofType} or {@code notOfType}, recorded over the node's {@code Expr.typeOf} with the types as passed. An
     * empty collection is FALSE for {@code ofType} and holds for every row for {@code notOfType}, so it reads no type
     * and joins nothing (R-FLT-02, R-FLT-28).
     */
    private Filters<M> typeFilter(TableField<?, ?> table, Kind kind,
            Collection<? extends Class<?>> types) {
        checkOpen();
        ExpressionField<M, Class<?>> typeOf = Expr.typeOf(Objects.requireNonNull(table, "table"));
        check(typeOf);
        String operator = kind == Kind.OF_TYPE ? "ofType" : "notOfType";
        if (types == null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1301, table.describe() + ": " + operator
                    + "(...) received null; pass Optional.empty() to skip the filter");
        }
        for (Class<?> type : types) {
            if (type == null) {
                throw new ModelQueryDefinitionException(MqCode.MQ1301, table.describe() + ": " + operator
                        + "(...) received a null type");
            }
        }
        List<Class<?>> copy = List.copyOf(types);
        Condition condition = Condition.of(kind, typeOf, copy);
        boolean negated = kind == Kind.NOT_OF_TYPE;
        if (copy.isEmpty()) {
            return record(condition, ctx -> negated ? Optional.empty() : Optional.of(ctx.cb().disjunction()));
        }
        return record(condition, ctx -> Optional.of(ctx.ofType(table, copy, negated,
                operator + "(" + table.describe() + ")")));
    }

    @Override
    public <C> Filters<M> in(ScalarField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second) {
        return super.in(column, first, second);
    }

    @Override
    public <C> Filters<M> in(ScalarField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second,
            ScalarField<M, C> third) {
        return super.in(column, first, second, third);
    }

    @Override
    public <C> Filters<M> notIn(ScalarField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second) {
        return super.notIn(column, first, second);
    }

    @Override
    public <C> Filters<M> notIn(ScalarField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second,
            ScalarField<M, C> third) {
        return super.notIn(column, first, second, third);
    }

    // ---- sets over a sub-select

    @Override
    public <C> Filters<M> in(ScalarField<M, C> column, SubSelect<?, C> values) {
        checkSubSelect("in", column, values);
        return record(Condition.inSubSelect(Kind.IN_SUBSELECT, column, values),
                ctx -> Optional.of(ctx.inSubSelect(column, values, false)));
    }

    @Override
    public <C> Filters<M> notIn(ScalarField<M, C> column, SubSelect<?, C> values) {
        checkSubSelect("notIn", column, values);
        return record(Condition.inSubSelect(Kind.NOT_IN_SUBSELECT, column, values),
                ctx -> Optional.of(ctx.inSubSelect(column, values, true)));
    }

    /**
     * Checks the two sides of {@code in}/{@code notIn} over a sub-select before recording it: the same invariant
     * {@code C} is compile-time, and a converter that hides different attribute types is {@code MQ1001} here, as for
     * {@code compare} (R-FLT-15).
     */
    private void checkSubSelect(String operator, ScalarField<M, ?> column, SubSelect<?, ?> values) {
        check(Objects.requireNonNull(column, "column"));
        Objects.requireNonNull(values, "values");
        ColumnField<?, ?, ?> selected = values.column();
        if ((converted(column) != null || converted(selected) != null)
                && attributeType(column) != attributeType(selected)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1001, String.format(
                    "%s(%s, %s): the columns read attributes of type %s and %s, which a converter makes look alike",
                    operator, column, values, attributeType(column).getSimpleName(),
                    attributeType(selected).getSimpleName()));
        }
        checkParamTypes(operator, column, selected);
    }

    // ---- strings

    @Override
    public Filters<M> like(ScalarField<M, String> column, String value, LikeMode mode) {
        return super.like(column, value, mode);
    }

    @Override
    public Filters<M> like(ScalarField<M, String> column, Optional<String> value, LikeMode mode) {
        return super.like(column, value, mode);
    }

    @Override
    public Filters<M> likeIgnoreCase(ScalarField<M, String> column, String value, LikeMode mode) {
        return super.likeIgnoreCase(column, value, mode);
    }

    @Override
    public Filters<M> likeIgnoreCase(ScalarField<M, String> column, Optional<String> value, LikeMode mode) {
        return super.likeIgnoreCase(column, value, mode);
    }

    @Override
    public Filters<M> eqIgnoreCase(ScalarField<M, String> column, String value) {
        return super.eqIgnoreCase(column, value);
    }

    @Override
    public Filters<M> eqIgnoreCase(ScalarField<M, String> column, Optional<String> value) {
        return super.eqIgnoreCase(column, value);
    }

    // ---- nulls

    @Override
    public Filters<M> isNull(ScalarField<M, ?> column) {
        return super.isNull(column);
    }

    @Override
    public Filters<M> isNotNull(ScalarField<M, ?> column) {
        return super.isNotNull(column);
    }

    @Override
    public Filters<M> isNull(ScalarField<M, ?> column, Optional<Boolean> isNull) {
        return super.isNull(column, isNull);
    }

    // ---- column against column

    @Override
    public <C> Filters<M> compare(ScalarField<M, C> left, Op op, ScalarField<M, C> right) {
        return super.compare(left, op, right);
    }

    // ---- custom operators

    @Override
    public <C, V> Filters<M> op(FilterOperator<C, V> operator, ScalarField<M, C> column, V value) {
        return super.op(operator, column, value);
    }

    @Override
    public <C, V> Filters<M> op(FilterOperator<C, V> operator, ScalarField<M, C> column, Optional<? extends V> value) {
        return super.op(operator, column, value);
    }

    @Override
    public <C, V> Filters<M> op(FilterOperator<C, V> operator, ScalarField<M, C> left, ScalarField<M, V> right) {
        return super.op(operator, left, right);
    }

    // ---- correlated sub-queries

    @Override
    public Filters<M> exists(TableField<?, ?> path, UnaryOperator<Filters<M>> inner) {
        return exists(path, inner, false);
    }

    @Override
    public Filters<M> exists(TableField<?, ?> path) {
        checkOpen();
        TableField<?, ?> checked = existsPath(path);
        return record(Condition.exists(Kind.EXISTS, checked, List.of()), exists(checked, List.of(), false));
    }

    @Override
    public Filters<M> notExists(TableField<?, ?> path, UnaryOperator<Filters<M>> inner) {
        return exists(path, inner, true);
    }

    private Filters<M> exists(TableField<?, ?> path, UnaryOperator<Filters<M>> inner, boolean negated) {
        List<Filter> group = nested(Objects.requireNonNull(inner, "inner"),
                new FilterGroup<>(existsPath(path), MqCode.MQ1302, allowLifted, rootEntity));
        if (group.isEmpty()) {
            return this; // R-FLT-01
        }
        return record(Condition.exists(negated ? Kind.NOT_EXISTS : Kind.EXISTS, path, conditions(group)),
                exists(path, group, negated));
    }

    private static Filter exists(TableField<?, ?> path, List<Filter> inner, boolean negated) {
        return ctx -> {
            Predicate exists = ctx.exists(path, sub -> toPredicates(inner, sub));
            return Optional.of(negated ? ctx.cb().not(exists) : exists);
        };
    }

    // ---- correlated exists over a sub-select (R-FLT-17)

    @Override
    public <S> Filters<M> exists(SubSelect<S, ?> rows,
            BiFunction<Filters<S>, Outer<M, S>, Filters<S>> correlation) {
        return existsSub(rows, correlation, false);
    }

    @Override
    public <S> Filters<M> notExists(SubSelect<S, ?> rows,
            BiFunction<Filters<S>, Outer<M, S>, Filters<S>> correlation) {
        return existsSub(rows, correlation, true);
    }

    private <S> Filters<M> existsSub(SubSelect<S, ?> rows,
            BiFunction<Filters<S>, Outer<M, S>, Filters<S>> correlation, boolean negated) {
        checkOpen();
        Objects.requireNonNull(rows, "rows");
        Objects.requireNonNull(correlation, "correlation");
        List<Filter> group;
        beginNesting();
        try {
            group = collectCorrelation(rows, correlation, rootEntity);
        } finally {
            endNesting();
        }
        return record(Condition.existsSubSelect(
                        negated ? Kind.NOT_EXISTS_SUBSELECT : Kind.EXISTS_SUBSELECT, rows,
                        ConditionGroup.conditions(group)),
                ctx -> Optional.of(ctx.existsSubSelect(rows, group, negated)));
    }

    /** Records the correlation once, with the same scope and lifted-column rules for predicates and columns. */
    static <M, S> List<Filter> collectCorrelation(SubSelect<S, ?> rows,
            BiFunction<Filters<S>, Outer<M, S>, Filters<S>> correlation, Class<?> rootEntity) {
        Objects.requireNonNull(correlation, "correlation");
        // A nested correlation lifts against this sub-select's root, not the enclosing query's (R-FLT-17).
        var inner = new FilterGroup<S>(rows.root(), MqCode.MQ1003, true, rows.rootEntity());
        List<Filter> group = ConditionGroup.collect(inner, correlation, new Outer<M, S>(rootEntity));
        List<Condition> conditions = ConditionGroup.conditions(group);
        if (!anyLifted(conditions)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1309, "correlation over " + rows
                    + ": its correlation lifts no outer column; use in(...) or a plain exists(path, ...) instead");
        }
        return group;
    }

    /** Whether any condition, at any depth, reads a lifted outer column (R-FLT-17, MQ1309). */
    private static boolean anyLifted(List<Condition> conditions) {
        for (Condition condition : conditions) {
            if (lifted(condition.column().orElse(null)) || lifted(condition.right().orElse(null))
                    || condition.operands().stream().anyMatch(FilterGroup::lifted)
                    || condition.kind() != Kind.EXISTS_SUBSELECT && condition.kind() != Kind.NOT_EXISTS_SUBSELECT
                            && anyLifted(condition.children())) {
                return true;
            }
        }
        return false;
    }

    private static boolean lifted(SelectField<?, ?> field) {
        if (field instanceof ColumnField<?, ?, ?> column) {
            return column.isLifted();
        }
        // A lifted column inside an expression counts for MQ1309 (R-FLT-18).
        return field instanceof ExpressionField<?, ?> expression
                && expression.columns().stream().anyMatch(ColumnField::isLifted);
    }

    /** {@code path}, checked to be a join, and inside a scope to sit on or below it (R-FLT-11). */
    private TableField<?, ?> existsPath(TableField<?, ?> path) {
        checkOpen();
        Objects.requireNonNull(path, "path");
        if (path.rootEntity() != null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1304,
                    "exists(...) needs a join path, not the " + path.describe());
        }
        if (scope != null && !path.isAtOrBelow(scope)) {
            throw new ModelQueryDefinitionException(scopeCode == null ? MqCode.MQ1302 : scopeCode,
                    "exists(...) on " + path.describe() + " sits outside the enclosing scope "
                            + scope.describe());
        }
        return path;
    }

    // ---- escape hatch

    @Override
    public Filters<M> add(BiFunction<JoinContext, CriteriaBuilder, Predicate> custom) {
        return addCustom(Condition.custom(null), custom);
    }

    @Override
    public Filters<M> add(String label, BiFunction<JoinContext, CriteriaBuilder, Predicate> custom) {
        checkLabel(label);
        return addCustom(Condition.custom(label), custom);
    }

    @Override
    public <E> Filters<M> isolated(String label, TableField<E, E> root,
            BiFunction<Root<E>, CriteriaBuilder, Predicate> condition) {
        checkLabel(label);
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(condition, "condition");
        if (root.rootEntity() == null || root.isJoinedEntity() || root.isJoinedSource()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1316,
                    label + ": isolated(...) needs a root table, but received " + root.describe());
        }
        return addCustom(Condition.isolated(label), (ctx, cb) -> ctx.wrap(root, condition));
    }

    private void checkLabel(String label) {
        checkOpen();
        if (label == null || label.isBlank()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1301, "add(label, ...) received a "
                    + (label == null ? "null" : "blank") + " label; name the custom filter, or use add(...)");
        }
    }

    private Filters<M> addCustom(Condition condition, BiFunction<JoinContext, CriteriaBuilder, Predicate> custom) {
        Objects.requireNonNull(custom, "custom");
        return record(condition, ctx -> {
            Predicate predicate = ctx.custom(condition, () -> custom.apply(ctx, ctx.cb()));
            if (predicate == null) {
                throw new ModelQueryDefinitionException(MqCode.MQ1305,
                        "add(...): the custom predicate returned null; skip it explicitly with when(...)");
            }
            return Optional.of(predicate);
        });
    }
}
