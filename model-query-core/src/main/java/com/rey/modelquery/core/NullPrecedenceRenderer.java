package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import java.util.Optional;

/**
 * Renders an ordering with an explicit null precedence natively, where the persistence provider can. Without one,
 * the precedence is rendered as a portable sort key (R-COL-12).
 *
 * @implSpec R-COL-12
 */
@Incubating
@FunctionalInterface
public interface NullPrecedenceRenderer {

    /**
     * The ordering of {@code expression} with {@code precedence}, or empty when this renderer cannot render it and
     * the portable form is used instead.
     */
    Optional<Order> order(CriteriaBuilder cb, Expression<?> expression, boolean ascending, NullPrecedence precedence);

    /**
     * Whether a null test repeats the operand, including for a configured default (R-FCH-27). The default charges
     * explicit precedence because {@code order} may decline and trigger the portable CASE. Override to account for
     * configured defaults or to omit the charge when native rendering is certain. {@code true} also makes a
     * {@code firstPerParent} child across a collection refuse an expression order with that precedence
     * ({@code MQ1715}, D-396), so a renderer that writes the precedence natively overrides it to return {@code false}.
     */
    @Incubating
    default boolean emulates(CriteriaQuery<?> query, boolean ascending, NullPrecedence precedence) {
        return precedence != NullPrecedence.DEFAULT;
    }
}
