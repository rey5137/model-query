package com.rey.modelquery.core;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * Refuses a clause of a source that reads the source's own {@code @Discriminator} ({@code MQ1904}) or {@code @Depth}
 * field ({@code MQ1902}). The body selects a constant and the walk's level for them, so their constants name no
 * attribute of the root: a clause of the body would read an entity attribute of that name, or fail when there is none
 * (R-SRC-06, R-SRC-07, D-389). A query over the source filters them like any other column.
 *
 * <p>A field is told by its property too, so another constant over an attribute of the same name, such as a
 * {@code @FilterColumn}'s, still reads the entity. A custom predicate and an {@link Agg#of} are opaque: what they read
 * is not seen here.
 */
final class SourceConstants {

    private final Class<?> model;
    private final SourceQuery.Discriminator discriminator;
    /** The level column, or {@code null} for a source that does not recurse. */
    private final ColumnField<?, ?, ?> depth;
    /** The clause being walked, which the message names. */
    private String clause;

    SourceConstants(Class<?> model, SourceQuery.Discriminator discriminator, ColumnField<?, ?, ?> depth) {
        this.model = model;
        this.discriminator = discriminator;
        this.depth = depth;
    }

    void conditions(String clause, List<Filter> filters) {
        this.clause = clause;
        ConditionGroup.conditions(filters).forEach(this::condition);
    }

    void window(WindowField<?, ?> window) {
        clause = "the window " + window.name();
        field(window);
    }

    void field(SelectField<?, ?> field) {
        if (field instanceof ColumnField<?, ?, ?> column) {
            column(column);
        } else if (field instanceof ExpressionField<?, ?> expression) {
            expression.columns().forEach(this::column); // a CASE's conditions included
        } else if (field instanceof AggregateField<?, ?> aggregate) {
            aggregate.checkSourceConstants(this);
        } else if (field instanceof WindowField<?, ?> window) {
            window.readFields().forEach(this::field);
        }
    }

    void condition(Condition condition) {
        condition.column().ifPresent(this::field);
        condition.right().ifPresent(this::field);
        condition.operands().forEach(this::field);
        if (condition.subSelect().isPresent()) {
            condition.children().forEach(this::lifts);
            condition.subSelect().orElseThrow().conditions().forEach(this::lifts);
        } else {
            condition.children().forEach(this::condition);
        }
    }

    /** What {@code condition}, inside a sub-select, lifts from this source's root; its own columns are another's. */
    private void lifts(Condition condition) {
        var read = new LinkedHashSet<ColumnField<?, ?, ?>>();
        condition.column().ifPresent(field -> Expr.operand(field, read));
        condition.right().ifPresent(field -> Expr.operand(field, read));
        condition.operands().forEach(field -> Expr.operand(field, read));
        read.forEach(column -> column.liftedFrom().ifPresent(this::column));
        if (condition.subSelect().isEmpty()) { // a nested sub-select lifts its own enclosing root
            condition.children().forEach(this::lifts);
        }
    }

    private void column(ColumnField<?, ?, ?> column) {
        if (discriminator != null && same(column, discriminator.field())) {
            throw refusedDiscriminator();
        }
        if (depth != null && same(column, depth)) {
            throw refusedDepth();
        }
    }

    private static boolean same(ColumnField<?, ?, ?> column, ColumnField<?, ?, ?> constant) {
        return column.equals(constant) && column.property().equals(constant.property());
    }

    private ModelQueryDefinitionException refusedDiscriminator() {
        return refused(MqCode.MQ1904, "the discriminator " + SourceQuery.propertyOf(discriminator.field())
                .orElse(discriminator.field().name()) + ", which is the constant '" + discriminator.value()
                + "' in every row");
    }

    private ModelQueryDefinitionException refusedDepth() {
        return refused(MqCode.MQ1902, "the depth field " + SourceQuery.propertyOf(depth).orElse(depth.name())
                + ", which is the level of the walk");
    }

    private ModelQueryDefinitionException refused(MqCode code, String read) {
        return new ModelQueryDefinitionException(code, model.getSimpleName() + ": " + clause + " reads " + read
                + " and no attribute of the root; filter or rank by it in a query over this source instead");
    }
}
