package com.rey.modelquery.test;

import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.JoinField;
import com.rey.modelquery.core.MapChildField;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ValueChildField;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import org.assertj.core.api.AbstractAssert;

/**
 * The navigation from a fetch plan to what it loads, shared by {@link QueryAssert}, {@link ChildQueryAssert} and
 * {@link JoinPlanAssert} (R-INS-06). Failures are made by {@code source}, so they carry its description.
 *
 * @param source what is navigating
 * @param failure {@code source}'s own {@code failure}, which only it can call
 * @param subject what a message calls the holder of the plan
 * @param path what the names of the plan's fields are read under: a model, or a model and its join fields
 * @param plan the plan, or {@code null} when the query has none
 */
record PlanLookup<M>(AbstractAssert<?, ?> source, BiFunction<String, Object[], AssertionError> failure,
        String subject, String path, FetchPlan<M> plan) {

    @SuppressWarnings("unchecked") // the plan loads a field of that name, so the child query is a query of C
    <C> ChildQueryAssert<C> child(String field) {
        String name = path + "." + field;
        for (var load : plan("the child", name).childLoads()) {
            if (load.field().name().equals(field)) {
                return QueryAssert.withStateOf(source, new ChildQueryAssert<>((ModelQuery<?, ?, C>) load.query(),
                        load.toString(), load.maxPerParent(), load.firstPerParent(), load.correlation()));
            }
        }
        throw missing("the child", name);
    }

    <E> ValueChildAssert values(ValueChildField<M, E> field) {
        Objects.requireNonNull(field, "field");
        String name = path + "." + field.name();
        for (var load : plan("the values", name).valueLoads()) {
            if (load.field().name().equals(field.name())) {
                return QueryAssert.withStateOf(source,
                        new ValueChildAssert(field, "the values of " + load, load.maxPerParent()));
            }
        }
        throw missing("the values", name);
    }

    <K, V> MapChildAssert map(MapChildField<M, K, V> field) {
        Objects.requireNonNull(field, "field");
        String name = path + "." + field.name();
        for (var load : plan("the map", name).mapLoads()) {
            if (load.field().name().equals(field.name())) {
                return QueryAssert.withStateOf(source,
                        new MapChildAssert(field, "the map of " + load, load.maxPerParent()));
            }
        }
        throw missing("the map", name);
    }

    @SuppressWarnings("unchecked") // the plan joins a field of that name, so the nested plan is a plan of N
    <N> JoinPlanAssert<N> joinPlan(JoinField<M, N> field) {
        Objects.requireNonNull(field, "field");
        String name = path + "." + field.name();
        FetchPlan<M> present = plan("the join plan", name);
        for (var join : present.joinPlans()) {
            if (join.field().name().equals(field.name())) {
                return QueryAssert.withStateOf(source, new JoinPlanAssert<>((FetchPlan<N>) join.plan(), name));
            }
        }
        throw failure.apply("Expecting %s to have the join plan %s, but its fetch plan has the join plans%n  %s",
                new Object[] {subject, name, QueryAssert.render(present.joinPlans())});
    }

    private FetchPlan<M> plan(String what, String name) {
        if (plan == null) {
            throw failure.apply("Expecting %s to load %s %s, but it has no fetch plan",
                    new Object[] {subject, what, name});
        }
        return plan;
    }

    private AssertionError missing(String what, String name) {
        List<Object> loads = loads(plan);
        joinedLoads(plan, "", loads);
        return failure.apply("Expecting %s to load %s %s, but its fetch plan loads%n  %s",
                new Object[] {subject, what, name, QueryAssert.render(loads)});
    }

    /** What {@code plan} loads besides its own selection: its children, value children and maps, as each names it. */
    private static List<Object> loads(FetchPlan<?> plan) {
        var loads = new ArrayList<Object>(plan.childLoads());
        loads.addAll(plan.valueLoads());
        loads.addAll(plan.mapLoads());
        return loads;
    }

    /** Adds the loads under the join plans of {@code plan}, each after the join fields that lead to it. */
    private static void joinedLoads(FetchPlan<?> plan, String prefix, List<Object> into) {
        for (var join : plan.joinPlans()) {
            String joins = prefix + join.field().name();
            loads(join.plan()).forEach(load -> into.add(joins + ": " + load));
            joinedLoads(join.plan(), joins + ".", into);
        }
    }
}
