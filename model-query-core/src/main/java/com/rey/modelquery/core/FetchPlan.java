package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

/**
 * What a query loads beyond its own row: its selection, the children to load, plans for {@code @Join}ed models and
 * enrichers, each in the order added. Immutable: {@code child}, {@code join} and {@code enrich} return copies
 * (INV-9). A plan nests to any depth, and is built bottom-up from immutable parts, so it cannot contain itself.
 *
 * @param <M> the model the plan fills
 * @implSpec R-FCH-01, R-FCH-02, R-FCH-07, R-FCH-25
 */
@CheckReturnValue
@Incubating
public final class FetchPlan<M> {

    private final SelectSet<M> select;
    private final List<ChildLoad<M, ?>> children;
    private final List<ValueLoad<M, ?>> values;
    private final List<MapLoad<M, ?, ?>> maps;
    private final List<JoinPlan<M, ?>> joins;
    private final List<Enricher<M>> enrichers;
    private volatile LoadMarks loadMarks;

    // Only plans used to map rows need marks. Copies start with their own empty cache (INV-9).
    LoadMarks loadMarks() {
        LoadMarks seen = loadMarks;
        if (seen != null) {
            return seen;
        }
        synchronized (this) {
            if (loadMarks == null) {
                loadMarks = LoadMarks.of(this);
            }
            return loadMarks;
        }
    }

    private FetchPlan(SelectSet<M> select, List<ChildLoad<M, ?>> children, List<ValueLoad<M, ?>> values,
            List<MapLoad<M, ?, ?>> maps, List<JoinPlan<M, ?>> joins, List<Enricher<M>> enrichers) {
        this.select = select;
        this.children = children;
        this.values = values;
        this.maps = maps;
        this.joins = joins;
        this.enrichers = enrichers;
    }

    /** A plan selecting {@code select}, with no child, join plan or enricher. */
    public static <M> FetchPlan<M> of(SelectSet<M> select) {
        return new FetchPlan<>(Objects.requireNonNull(select, "select"), List.of(), List.of(), List.of(), List.of(),
                List.of());
    }

    /**
     * Projects this plan onto {@code selection}'s columns and loads, in selection order. For equal child fields
     * keep this plan's compiled child query and bound, projecting its fetch plan recursively. For equal value fields
     * keep this plan's bound. Other loads, including maps, correlated children, joins and enrichers, come only
     * from {@code selection}. Neither input changes.
     *
     * @throws ModelQueryDefinitionException as {@link ModelQuery#withFetch} does for a projected child query
     * @implSpec R-FCH-26
     */
    @Incubating
    public FetchPlan<M> project(FetchPlan<M> selection) {
        return project(selection, false, "");
    }

    /**
     * As {@link #project}, applying selected first-per-parent caps recursively. A smaller application cap wins.
     * @throws ModelQueryDefinitionException {@code MQ1716} if a selected cap exceeds an application maxPerParent
     *
     * @implSpec R-FCH-28
     */
    @Incubating
    public FetchPlan<M> projectCapped(FetchPlan<M> selection) {
        return project(selection, true, "");
    }

    FetchPlan<M> project(FetchPlan<M> selection, boolean capped, String parent) {
        Objects.requireNonNull(selection, "selection");
        var projected = new ArrayList<ChildLoad<M, ?>>();
        for (var selected : selection.children) {
            projected.add(projectChild(selected, capped, parent));
        }
        var bounded = new ArrayList<ValueLoad<M, ?>>();
        for (var selected : selection.values) {
            bounded.add(values.stream().filter(load -> load.field().equals(selected.field()))
                    .findFirst().orElse(selected));
        }
        return new FetchPlan<>(selection.select, List.copyOf(projected), List.copyOf(bounded), selection.maps,
                selection.joins, selection.enrichers);
    }

    private <C> ChildLoad<M, C> projectChild(ChildLoad<M, C> selected, boolean capped, String parent) {
        for (var load : children) {
            if (!load.correlated() && load.field().equals(selected.field())) {
                // The same ChildField<M, C> supplies both queries' element type.
                @SuppressWarnings("unchecked")
                var application = (ChildLoad<M, C>) load;
                return application.project(selected, capped, parent);
            }
        }
        return selected;
    }

    /**
     * A copy that loads the child {@code field} with {@code plan}, ordered by the child's primary key.
     *
     * @throws ModelQueryDefinitionException {@code MQ1703} when the plan already loads {@code field}, and as
     *     {@code build()} does for the child query
     */
    public <C> FetchPlan<M> child(ChildField<M, C> field, FetchPlan<C> plan) {
        return child(field, plan, UnaryOperator.identity());
    }

    /**
     * A copy that loads the child {@code field} with {@code plan}, filtered, ordered and bounded by what
     * {@code query} makes of an empty {@link ChildQuery} (R-FCH-04). The child query is built and checked here, as
     * {@link ModelQuery.Builder#build()} checks a query.
     *
     * @throws ModelQueryDefinitionException {@code MQ1703} when the plan already loads {@code field}, and as
     *     {@code build()} does for the child query
     */
    public <C> FetchPlan<M> child(ChildField<M, C> field, FetchPlan<C> plan, UnaryOperator<ChildQuery<C>> query) {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(query, "query");
        requireNewChild(field.key().model(), field.name());
        ChildQuery<C> load = Objects.requireNonNull(query.apply(ChildQuery.empty(childRootEntity(plan))),
                "query result");
        return new FetchPlan<>(select, append(children, new ChildLoad<>(field, plan, load)), values, maps, joins,
                enrichers);
    }

    /**
     * A copy that loads the correlated child {@code field} with {@code plan}: the children whose rows
     * {@code correlation} matches to each parent, filtered, ordered and bounded by what {@code query} makes of an empty
     * {@link ChildQuery}, which must write {@code maxPerParent(n)}, {@code firstPerParent(n)} or {@code unbounded()}.
     * There is no form without {@code query} (D-285). {@code correlation} runs once, here, with an
     * {@link Outer} that lifts the parent model's columns, and the plan records what it adds (R-FCH-25, INV-9). The
     * child query is built and checked here, before the parent's statement (D-138).
     *
     * @throws ModelQueryDefinitionException {@code MQ1703} when the plan already loads {@code field}; {@code MQ1711}
     *     when {@code query} writes no bound, sets key groups, or the
     *     child's own query or its nested children read a lift, or a lift is off the parent root's plain to-one
     *     associations; {@code MQ1309} when the correlation lifts no parent column; {@code MQ1310} for a lift in a
     *     sub-select or scalar sub-query inside it; and as {@code build()} does for the child query
     */
    @Incubating
    public <C> FetchPlan<M> child(CorrelatedChildField<M, C> field, FetchPlan<C> plan,
            BiFunction<Filters<C>, Outer<M, C>, Filters<C>> correlation, UnaryOperator<ChildQuery<C>> query) {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(correlation, "correlation");
        Objects.requireNonNull(query, "query");
        requireNewChild(field.key().model(), field.name());
        Class<?> childRoot = field.query().rootEntity();
        var outer = new Outer<M, C>(field.key().table().pathRoot(), true);
        // First, so a lift the query's operator captured from it reaches the child query, where it is refused.
        List<Filter> filters = FilterGroup.collectChildCorrelation(childRoot, correlation, outer);
        ChildQuery<C> load = Objects.requireNonNull(query.apply(ChildQuery.empty(childRoot)), "query result");
        return new FetchPlan<>(select, append(children, new ChildLoad<>(field, plan, load, filters, outer)), values,
                maps, joins, enrichers);
    }

    /**
     * A copy that loads the value child {@code field}, the values of an element collection, unbounded (R-FCH-19).
     *
     * @throws ModelQueryDefinitionException {@code MQ1703} when the plan already loads {@code field}
     */
    @Incubating
    public <E> FetchPlan<M> values(ValueChildField<M, E> field) {
        return values(field, UnaryOperator.identity());
    }

    /**
     * A copy that loads the value child {@code field}, bounded by what {@code query} makes of an empty
     * {@link ValueChildQuery} (R-FCH-11, R-FCH-19).
     *
     * @throws ModelQueryDefinitionException {@code MQ1703} when the plan already loads {@code field}
     */
    @Incubating
    public <E> FetchPlan<M> values(ValueChildField<M, E> field, UnaryOperator<ValueChildQuery<E>> query) {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(query, "query");
        requireNewChild(field.key().model(), field.name());
        ValueChildQuery<E> load = Objects.requireNonNull(query.apply(ValueChildQuery.empty()), "query result");
        return new FetchPlan<>(select, children, append(values, new ValueLoad<>(field, load)), maps, joins, enrichers);
    }

    /**
     * A copy that loads the map child {@code field}, the entries of an element collection, unbounded (R-FCH-20, D-248).
     *
     * @throws ModelQueryDefinitionException {@code MQ1703} when the plan already loads {@code field}
     */
    @Incubating
    public <K, V> FetchPlan<M> map(MapChildField<M, K, V> field) {
        return map(field, UnaryOperator.identity());
    }

    /**
     * A copy that loads the map child {@code field}, bounded by what {@code query} makes of an empty
     * {@link MapChildQuery} (R-FCH-11, R-FCH-20, D-263).
     *
     * @throws ModelQueryDefinitionException {@code MQ1703} when the plan already loads {@code field}
     */
    @Incubating
    public <K, V> FetchPlan<M> map(MapChildField<M, K, V> field, UnaryOperator<MapChildQuery<K, V>> query) {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(query, "query");
        requireNewChild(field.key().model(), field.name());
        var builder = field.elementQuery();
        MapChildQuery<K, V> load = Objects.requireNonNull(query.apply(
                MapChildQuery.empty(builder == null ? null : builder.rootEntity())), "query result");
        return new FetchPlan<>(select, children, values, append(maps, new MapLoad<>(field, load)), joins, enrichers);
    }

    /** {@code MQ1703} when the plan already loads a child, value child or map child named {@code name}. */
    private void requireNewChild(Class<?> model, String name) {
        if (children.stream().anyMatch(child -> child.field().name().equals(name))
                || values.stream().anyMatch(value -> value.field().name().equals(name))
                || maps.stream().anyMatch(map -> map.field().name().equals(name))) {
            throw twice(model, name, "child");
        }
    }

    /**
     * {@code MQ1711} for a correlated child, here or below a join plan, whose lift crosses a join of the parent query
     * in {@code parameterized}, those whose bound {@code joinFilter} reads a {@code QueryParam} (R-FCH-25, D-198);
     * {@code parent} is where this plan's models sit, or {@code null} at the query's root.
     */
    void checkChildCorrelationJoinFilters(Set<JoinKey> parameterized, JoinKey parent) {
        children.forEach(child -> child.checkCorrelationJoinFilters(parameterized, parent));
        joins.forEach(join -> {
            JoinKey path = join.field().table().key();
            join.plan().checkChildCorrelationJoinFilters(parameterized,
                    parent == null ? path : path.replaceRoot(parent));
        });
    }

    /**
     * This plan with each correlated child, here or below a join plan, given the parent query's join filters on the
     * joins its lifts cross, {@code filters} keyed by join; {@code scope} is where this plan's models sit, or
     * {@code null} at the query's root. The plan itself when nothing changes (R-FCH-25).
     */
    FetchPlan<M> withCorrelationJoinFilters(Map<JoinKey, List<Filter>> filters, TableField<?, ?> scope) {
        List<ChildLoad<M, ?>> bound = children.stream()
                .<ChildLoad<M, ?>>map(child -> child.withCorrelationJoinFilters(filters, scope)).toList();
        List<JoinPlan<M, ?>> nested = joins.stream()
                .<JoinPlan<M, ?>>map(join -> withCorrelationJoinFilters(join, filters, scope)).toList();
        return bound.equals(children) && nested.equals(joins)
                ? this : new FetchPlan<>(select, bound, values, maps, nested, enrichers);
    }

    private static <M, N> JoinPlan<M, N> withCorrelationJoinFilters(JoinPlan<M, N> join,
            Map<JoinKey, List<Filter>> filters, TableField<?, ?> scope) {
        TableField<?, ?> table = join.field().table();
        FetchPlan<N> plan = join.plan().withCorrelationJoinFilters(filters, scope == null ? table : table.under(scope));
        return plan == join.plan() ? join : new JoinPlan<>(join.field(), plan);
    }

    /** The entity {@code plan} selects from, from its first column; {@code null} when it selects only aggregates. */
    private static Class<?> childRootEntity(FetchPlan<?> plan) {
        for (SelectField<?, ?> field : plan.select().fields()) {
            if (field instanceof ColumnField<?, ?, ?> column) {
                return column.table().pathRoot();
            }
        }
        return null;
    }

    /**
     * A copy that applies {@code plan} to the models {@code field} holds. The nested plan's selection and the columns
     * it needs are re-rooted under the join and selected with this plan's own (R-FCH-07).
     *
     * @throws ModelQueryDefinitionException {@code MQ1703} when the plan already has a plan for {@code field}
     */
    public <N> FetchPlan<M> join(JoinField<M, N> field, FetchPlan<N> plan) {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(plan, "plan");
        for (JoinPlan<M, ?> join : joins) {
            if (join.field().name().equals(field.name())) {
                throw twice(field.model(), field.name(), "join");
            }
        }
        return new FetchPlan<>(select, children, values, maps, append(joins, new JoinPlan<>(field, plan.underJoin())),
                enrichers);
    }

    /**
     * This plan for models the parent statement reads through a join: its children, and those of its join plans,
     * don't take their parent's key as the root read the key column declares (D-271).
     */
    FetchPlan<M> underJoin() {
        if (children.isEmpty() && joins.isEmpty()) {
            return this;
        }
        List<ChildLoad<M, ?>> moved = children.stream().<ChildLoad<M, ?>>map(ChildLoad::underJoin).toList();
        List<JoinPlan<M, ?>> nested = joins.stream().<JoinPlan<M, ?>>map(JoinPlan::underJoin).toList();
        return new FetchPlan<>(select, moved, values, maps, nested, enrichers);
    }

    /** A copy that runs {@code enricher} after the plan's children, join plans and earlier enrichers (R-FCH-08). */
    public FetchPlan<M> enrich(Enricher<M> enricher) {
        return new FetchPlan<>(select, children, values, maps, joins,
                append(enrichers, Objects.requireNonNull(enricher, "enricher")));
    }

    /** The plan's own selection, as given to {@link #of}. */
    public SelectSet<M> select() {
        return select;
    }

    /** The children the plan loads, in the order added (R-FCH-04). */
    @EngineFacing
    public List<ChildLoad<M, ?>> childLoads() {
        return children;
    }

    /** The value children the plan loads, in the order added, after its children (R-FCH-19). */
    @EngineFacing
    @Incubating
    public List<ValueLoad<M, ?>> valueLoads() {
        return values;
    }

    /** The map children the plan loads, in the order added, after its value children (R-FCH-20). */
    @EngineFacing
    @Incubating
    public List<MapLoad<M, ?, ?>> mapLoads() {
        return maps;
    }

    /** The plans of {@code @Join}ed models, in the order added (R-FCH-07). */
    @EngineFacing
    public List<JoinPlan<M, ?>> joinPlans() {
        return joins;
    }

    /** The enrichers, in the order added (R-FCH-08). */
    @EngineFacing
    public List<Enricher<M>> enrichers() {
        return enrichers;
    }

    /**
     * Whether the plan only selects: it has no child, join plan nor enricher, so nothing of it runs on a page
     * (R-FCH-09).
     */
    @EngineFacing
    public boolean isSelectionOnly() {
        return children.isEmpty() && values.isEmpty() && maps.isEmpty() && joins.isEmpty() && enrichers.isEmpty();
    }

    /** A copy that also selects {@code column}, as a child query selects its foreign key (R-FCH-05). */
    FetchPlan<M> selecting(ColumnField<M, ?, ?> column) {
        return new FetchPlan<>(select.with(column), children, values, maps, joins, enrichers);
    }

    /**
     * What a query with this plan selects: the plan's own selection, then each join plan's re-rooted under its join,
     * recursively (R-FCH-07).
     *
     * @throws ModelQueryDefinitionException {@code MQ1705} for a join plan selecting an aggregate
     */
    SelectSet<M> selection() {
        var result = new ArrayList<SelectField<M, ?>>(select.fields());
        for (JoinPlan<M, ?> join : joins) {
            result.addAll(join.selection());
        }
        return SelectSet.copyOf(result);
    }

    /**
     * The columns the plan needs besides its selection: each child's key and each enricher's columns, then each join
     * plan's, re-rooted under its join (R-FCH-02).
     */
    List<ColumnField<M, ?, ?>> needed() {
        var result = new ArrayList<ColumnField<M, ?, ?>>();
        children.forEach(child -> result.add(child.field().key()));
        values.forEach(value -> result.add(value.field().key()));
        maps.forEach(map -> result.add(map.field().key()));
        enrichers.forEach(enricher -> result.addAll(enricher.columns()));
        for (JoinPlan<M, ?> join : joins) {
            result.addAll(join.needed());
        }
        return result;
    }

    /** The first child loaded at any join depth, as its field path from this model, or {@code null} (R-FCH-10). */
    String firstChild() {
        if (!children.isEmpty()) {
            return children.get(0).field().name();
        }
        if (!values.isEmpty()) {
            return values.get(0).field().name();
        }
        if (!maps.isEmpty()) {
            return maps.get(0).field().name();
        }
        for (JoinPlan<M, ?> join : joins) {
            String inner = join.plan().firstChild();
            if (inner != null) {
                return join.field().name() + "." + inner;
            }
        }
        return null;
    }

    /** Each join with a plan at any depth, by its field path, re-rooted to this plan's model (R-FCH-07). */
    Map<String, TableField<?, ?>> joinTables() {
        var result = new LinkedHashMap<String, TableField<?, ?>>();
        for (JoinPlan<M, ?> join : joins) {
            TableField<?, ?> table = join.field().table();
            result.put(join.field().name(), table);
            join.plan().joinTables().forEach((path, inner) -> result.put(join.field().name() + "." + path,
                    inner.under(table)));
        }
        return result;
    }

    private static ModelQueryDefinitionException twice(Class<?> model, String name, String kind) {
        return new ModelQueryDefinitionException(MqCode.MQ1703, model.getSimpleName() + "." + name + ": the fetch "
                + "plan names this " + kind + " twice; pass one plan for it, with everything it loads");
    }

    private static <T> List<T> append(List<T> list, T element) {
        var result = new ArrayList<T>(list);
        result.add(element);
        return List.copyOf(result);
    }
}
