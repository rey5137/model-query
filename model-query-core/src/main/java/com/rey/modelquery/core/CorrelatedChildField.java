package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.util.List;

/**
 * A {@code @Child(correlated = true)} field of a model, filled from another model's rows matched by a correlation the
 * fetch plan supplies with {@link FetchPlan#child(CorrelatedChildField, FetchPlan, java.util.function.BiFunction,
 * java.util.function.UnaryOperator)} rather than by a key column. The processor generates one per such
 * {@code @Child}; a sibling of {@link ChildField}, not a subtype, so a correlated field can't reach a keyed overload,
 * and it stays out of the model's keyed child index. Its methods read the child's generated class lazily, so a
 * correlated child and a back-{@code @Join} between two models initialise in either order.
 *
 *
 * <p>The child's {@code QueryCustomizer} runs on the statement that holds both roots, so its {@code query.getRoots()}
 * lists the parent's entity too, and under a self-correlation both have the child's Java type. It must resolve the
 * child's paths through its {@code JoinContext}, never take a root from {@code getRoots()} or match one by type, as
 * for a {@code through} child ({@link ChildField#through()}); a predicate put on the parent's root filters parents,
 * not children, and drops children silently (R-FCH-25).
 *
 * @param <M> the parent model
 * @param <C> the child model
 * @implSpec R-FCH-25
 */
@Incubating
public non-sealed interface CorrelatedChildField<M, C> extends ChildProperty<M> {

    /** The model field the children fill. */
    String name();

    /** The parent root's single {@code @Id}, read raw (D-100), that the children are grouped by; selected by a plan. */
    ColumnField<M, ?, ?> key();

    /** Whether the field is a {@code List} of children rather than an {@code Optional} one. */
    boolean isToMany();

    /** A builder of the child's own query, which a child load selects and filters through. */
    ModelQuery.Builder<?, ?, C> query();

    /**
     * {@code parent} with the field set to {@code children}; one child at most for a to-one field. A copy for a record,
     * the same instance, set, for a class.
     */
    M with(M parent, List<C> children);
}
