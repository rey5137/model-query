package com.rey.modelquery.test;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.JoinField;
import com.rey.modelquery.core.MapChildField;
import com.rey.modelquery.core.ValueChildField;
import java.util.Objects;
import org.assertj.core.api.AbstractAssert;

/**
 * The plan a fetch plan applies to a {@code @Join}ed model, from {@link QueryAssert#joinPlan}: navigation to what it
 * loads, whose fields are typed to the joined model.
 *
 * @param <N> the joined model
 * @implSpec api/16 R-INS-06
 */
@Incubating
public final class JoinPlanAssert<N> extends AbstractAssert<JoinPlanAssert<N>, FetchPlan<N>> {

    /** The outer model and the join fields that lead here, {@code OrderView.customer.country}. */
    private final String path;

    JoinPlanAssert(FetchPlan<N> plan, String path) {
        super(plan, JoinPlanAssert.class);
        this.path = path;
    }

    /** The query the nested plan runs to load {@code field}, as {@link QueryAssert#child(ChildField)}. */
    @Incubating
    public <C> ChildQueryAssert<C> child(ChildField<N, C> field) {
        return lookup().child(Objects.requireNonNull(field, "field").name());
    }

    /** The query the nested plan runs to load the correlated child {@code field}. */
    @Incubating
    public <C> ChildQueryAssert<C> child(CorrelatedChildField<N, C> field) {
        return lookup().child(Objects.requireNonNull(field, "field").name());
    }

    /** The load the nested plan runs to fill the value child {@code field}, as {@link QueryAssert#values}. */
    @Incubating
    public <E> ValueChildAssert values(ValueChildField<N, E> field) {
        return lookup().values(field);
    }

    /** The load the nested plan runs to fill the map child {@code field}, as {@link QueryAssert#map}. */
    @Incubating
    public <K, V> MapChildAssert map(MapChildField<N, K, V> field) {
        return lookup().map(field);
    }

    /** The plan the nested plan applies to its own {@code @Join}ed model, as {@link QueryAssert#joinPlan}. */
    @Incubating
    public <O> JoinPlanAssert<O> joinPlan(JoinField<N, O> field) {
        return lookup().joinPlan(field);
    }

    private PlanLookup<N> lookup() {
        isNotNull();
        return new PlanLookup<>(this, this::failure, "the join plan " + path, path, actual);
    }
}
