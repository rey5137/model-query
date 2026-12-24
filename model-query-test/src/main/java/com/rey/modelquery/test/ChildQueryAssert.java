package com.rey.modelquery.test;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.Condition;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.JoinField;
import com.rey.modelquery.core.MapChildField;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.OrderField;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.ValueChildField;
import java.util.List;
import java.util.Objects;
import org.assertj.core.api.AbstractAssert;

/**
 * Assertions on the query a fetch plan runs to load one child, from {@link QueryAssert#child}: its filters, its order,
 * its selection and its {@code maxPerParent}, with the matchers and messages of {@link QueryAssert} (D-104). The
 * filters and the order are the {@code ChildQuery}'s, without the key match nor the primary-key tie-breaker.
 *
 * @param <C> the child model
 * @implSpec api/16 R-INS-06, R-INS-07
 */
@Incubating
public final class ChildQueryAssert<C> extends AbstractAssert<ChildQueryAssert<C>, ModelQuery<?, ?, C>> {

    /** The load, as the plan names it: the parent model and the child field. */
    private final String child;
    private final int maxPerParent;
    private final int firstPerParent;
    /** A correlated child's correlation; empty for a keyed or {@code through} child. */
    private final List<Condition> correlation;

    ChildQueryAssert(ModelQuery<?, ?, C> query, String child, int maxPerParent, int firstPerParent,
            List<Condition> correlation) {
        super(query, ChildQueryAssert.class);
        this.child = child;
        this.maxPerParent = maxPerParent;
        this.firstPerParent = firstPerParent;
        this.correlation = correlation;
    }

    /** The child filters are exactly these, in any order (a multiset). */
    public ChildQueryAssert<C> hasFilters(ConditionMatcher... expected) {
        query().hasFilters(expected);
        return this;
    }

    /** One of the child filters matches {@code expected}. */
    public ChildQueryAssert<C> containsFilter(ConditionMatcher expected) {
        query().containsFilter(expected);
        return this;
    }

    /** The child query has no filter of its own. */
    public ChildQueryAssert<C> hasNoFilters() {
        query().hasNoFilters();
        return this;
    }

    /** The child order is exactly these keys, in this order, with their directions and null precedence. */
    @SafeVarargs
    public final ChildQueryAssert<C> isOrderedBy(OrderField<C, ?>... expected) {
        query().isOrderedBy(expected);
        return this;
    }

    /** The child query has no order of its own, so it runs in primary-key order (R-FCH-04). */
    public ChildQueryAssert<C> isNotOrdered() {
        query().isNotOrdered();
        return this;
    }

    /**
     * The child query's selection is exactly these selections, in this order: the child plan's own selection, then
     * the child's {@code foreignKey} unless that selection holds it, then the child plan's join plans' selections
     * (R-FCH-05, R-FCH-07). A {@code through} child's query adds no {@code foreignKey} (R-FCH-14).
     */
    @SafeVarargs
    public final ChildQueryAssert<C> hasSelection(SelectField<C, ?>... expected) {
        query().hasSelection(expected);
        return this;
    }

    /** The child query's selection holds each of these selections, among others. */
    @SafeVarargs
    public final ChildQueryAssert<C> selectionContains(SelectField<C, ?>... expected) {
        query().selectionContains(expected);
        return this;
    }

    /**
     * A correlated child's correlation is exactly these conditions, in any order (a multiset), each lift matched with
     * {@link FilterMatchers#outer}; a keyed or {@code through} child has none (R-FCH-25). It is not among the child's
     * filters.
     */
    @Incubating
    public ChildQueryAssert<C> hasCorrelation(ConditionMatcher... expected) {
        query().hasExactlyIn("correlation", correlation, expected);
        return this;
    }

    /** The child keeps the first {@code expected} distinct children per parent (R-FCH-11). */
    @Incubating
    public ChildQueryAssert<C> hasFirstPerParent(int expected) {
        if (firstPerParent == 0 || firstPerParent != expected) {
            failWithMessage("Expecting %s to keep the first %s per parent, but %s", subject(), expected, bound());
        }
        return this;
    }

    /**
     * At most {@code expected} children are loaded per parent (R-FCH-11). On a correlated child, {@code 0} reads as
     * {@code unbounded()} written.
     */
    public ChildQueryAssert<C> hasMaxPerParent(int expected) {
        if (firstPerParent != 0 || maxPerParent != expected) {
            failWithMessage("Expecting %s to load at most %s children per parent, but %s", subject(), expected,
                    bound());
        }
        return this;
    }

    /** The child has no {@code maxPerParent}: every matching child is loaded. */
    public ChildQueryAssert<C> hasNoMaxPerParent() {
        if (firstPerParent != 0 || maxPerParent != 0) {
            failWithMessage("Expecting %s to have no maxPerParent, but %s", subject(), bound());
        }
        return this;
    }

    /**
     * The query the child plan runs to load its own child {@code field}, as {@link QueryAssert#child(ChildField)}.
     *
     * @param <D> the grandchild model
     */
    @Incubating
    public <D> ChildQueryAssert<D> child(ChildField<C, D> field) {
        return lookup().child(Objects.requireNonNull(field, "field").name());
    }

    /**
     * The query the child plan runs to load its correlated child {@code field}.
     *
     * @param <D> the grandchild model
     */
    @Incubating
    public <D> ChildQueryAssert<D> child(CorrelatedChildField<C, D> field) {
        return lookup().child(Objects.requireNonNull(field, "field").name());
    }

    /**
     * The load the child plan runs to fill the value child {@code field}, as {@link QueryAssert#values}.
     *
     * @param <E> the element type
     */
    @Incubating
    public <E> ValueChildAssert values(ValueChildField<C, E> field) {
        return lookup().values(field);
    }

    /**
     * The load the child plan runs to fill the map child {@code field}, as {@link QueryAssert#map}.
     *
     * @param <K> the map key type
     * @param <V> the map value type
     */
    @Incubating
    public <K, V> MapChildAssert map(MapChildField<C, K, V> field) {
        return lookup().map(field);
    }

    /**
     * The plan the child plan applies to the model {@code field} joins, as {@link QueryAssert#joinPlan}.
     *
     * @param <N> the joined model
     */
    @Incubating
    public <N> JoinPlanAssert<N> joinPlan(JoinField<C, N> field) {
        return lookup().joinPlan(field);
    }

    /** The child query carries the child plan as its own fetch plan. */
    private PlanLookup<C> lookup() {
        isNotNull();
        return new PlanLookup<>(this, this::failure, subject(), actual.toString(), actual.fetch().orElse(null));
    }

    private String subject() {
        return "the child query of " + child;
    }

    private String bound() {
        if (firstPerParent != 0) {
            return "it keeps the first " + firstPerParent + " per parent";
        }
        return maxPerParent == 0 ? "it has none" : "it loads at most " + maxPerParent;
    }

    /** The child query's assertions, failing with this assertion's description and naming the child. */
    private QueryAssert<C> query() {
        return QueryAssert.withStateOf(this, new QueryAssert<>(actual, subject()));
    }
}
