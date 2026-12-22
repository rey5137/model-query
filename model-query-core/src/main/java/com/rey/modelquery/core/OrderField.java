package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One ordering key: a selection, a direction and a null precedence. Immutable; the {@code nulls} methods return
 * copies.
 *
 * @param column the selection ordered by
 * @param ascending {@code true} for ascending
 * @param nulls where NULLs sort
 * @param <M> the model the selection belongs to
 * @param <C> the selection's Java type
 * @implSpec R-COL-12
 */
@Incubating
public record OrderField<M, C>(SelectField<M, C> column, boolean ascending, NullPrecedence nulls) {

    /** Validates the components. */
    public OrderField {
        Objects.requireNonNull(column, "column");
        Objects.requireNonNull(nulls, "nulls");
    }

    /** A copy that sorts NULLs first on every vendor. */
    public OrderField<M, C> nullsFirst() {
        return nulls(NullPrecedence.FIRST);
    }

    /** A copy that sorts NULLs last on every vendor. */
    public OrderField<M, C> nullsLast() {
        return nulls(NullPrecedence.LAST);
    }

    /** A copy with {@code nulls}, for a value chosen at runtime. */
    public OrderField<M, C> nulls(NullPrecedence nulls) {
        return new OrderField<>(column, ascending, nulls);
    }

    /**
     * The JPA rendering, by {@code ctx}'s {@link RenderOptions}: {@code DEFAULT} renders the column alone; otherwise
     * the provider's native null-precedence renderer, if any, which renders no null clause where the dialect's default
     * already matches; otherwise the portable form, a leading {@code CASE WHEN col IS NULL THEN 0 ELSE 1 END} key,
     * ascending for {@code FIRST} and descending for {@code LAST}, then the column itself. Plain JPA 3.1 {@code Order}
     * has no null precedence, so the portable form is the path without {@code model-query-hibernate}, even where the
     * database's default already matches: a bare order would take any default null ordering the provider is
     * configured with, which nothing reports there (D-36).
     *
     * <p>On a grouped query an expression's key uses the portable form even where the provider would render the
     * clause itself, wrapped in {@code MIN(...)}: a null test over a key that binds a value re-renders it with its own
     * parameters, which PostgreSQL and MySQL do not match to the {@code GROUP BY} item, while an aggregate may read
     * any column and the key is constant within a group (R-COL-12, D-115).
     *
     * @implSpec R-COL-12
     */
    @EngineFacing
    public List<Order> toOrders(JoinContext ctx, CriteriaBuilder cb, boolean grouped) {
        Expression<C> expression = Objects.requireNonNull(ctx, "ctx").withoutSequences(() -> column.expression(ctx));
        Order own = ascending ? cb.asc(expression) : cb.desc(expression);
        if (nulls == NullPrecedence.DEFAULT) {
            return List.of(own);
        }
        // A grouped expression key takes the portable form even where the provider renders the clause itself.
        boolean portableKey = grouped && column instanceof ExpressionField<?, ?>;
        return render(ctx.renderOptions(), cb, expression, ascending, nulls, portableKey);
    }

    /**
     * The orders of {@code expression} with an explicit {@code nulls} precedence: the provider's own clause where its
     * renderer has one, else a null-test key before the column (R-COL-12). Also the engine's own implicit orders.
     */
    static List<Order> render(RenderOptions options, CriteriaBuilder cb, Expression<?> expression, boolean ascending,
            NullPrecedence nulls, boolean portableKey) {
        Order own = ascending ? cb.asc(expression) : cb.desc(expression);
        // The provider's renderer omits the clause itself where the dialect already sorts so.
        Optional<Order> nativeOrder = portableKey ? Optional.empty()
                : options.nullPrecedenceRenderer()
                        .flatMap(renderer -> renderer.order(cb, expression, ascending, nulls));
        if (nativeOrder.isPresent()) {
            return List.of(nativeOrder.get());
        }
        Expression<Integer> nullKey = cb.<Integer>selectCase()
                .when(cb.isNull(expression), 0)
                .otherwise(1);
        if (portableKey) {
            // The key is constant within a group, so MIN is its value (D-115).
            nullKey = cb.min(nullKey);
        }
        Order first = nulls == NullPrecedence.FIRST ? cb.asc(nullKey) : cb.desc(nullKey);
        return List.of(first, own);
    }

    /**
     * Whether a null test repeats the operand in this order of {@code query}, for an explicit precedence or for the
     * default the provider is configured with, {@code configuredNulls} (R-FCH-27, D-348).
     */
    boolean repeatsOperand(RenderOptions options, CriteriaQuery<?> query, boolean configuredNulls) {
        return options.nullPrecedenceRenderer()
                .map(renderer -> renderer.emulates(query, ascending, nulls))
                .orElse(configuredNulls || nulls != NullPrecedence.DEFAULT);
    }

    /**
     * Whether this order of {@code built} holds a null test that {@code SELECT DISTINCT} can reject: the portable
     * form, an order item of its own, or a provider's test over an expression, which no selected column matches. A
     * provider's test over a plain column reads a selected one (R-FCH-27, D-396).
     */
    @EngineFacing
    public boolean nullTestOutsideDistinct(BuiltQuery<?> built, CriteriaBuilder cb, boolean configuredNulls) {
        JoinContext joins = built.joins();
        if (!(column instanceof ColumnField<?, ?, ?>)
                && repeatsOperand(joins.renderOptions(), built.query(), configuredNulls)) {
            return true;
        }
        // Limit (D-396): a Hibernate @Formula column passes here, and MySQL rejects its emulated null test (3065).
        // Rendered again only to count its items, so it charges no bind.
        return joins.uncharged(() -> toOrders(joins, cb), new int[1]).size() > 1;
    }

    /** The ungrouped rendering of {@link #toOrders(JoinContext, CriteriaBuilder, boolean)} (R-COL-12). */
    @EngineFacing
    public List<Order> toOrders(JoinContext ctx, CriteriaBuilder cb) {
        return toOrders(ctx, cb, false);
    }
}
