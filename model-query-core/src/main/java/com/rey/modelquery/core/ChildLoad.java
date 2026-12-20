package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * One child a {@link FetchPlan} loads: its field, the child query it runs and its bound. The child query is built
 * when the plan names the child, so it is checked once there, not per page: it selects the child plan's selection and
 * the child's {@code foreignKey}, which a load reads from each child row, and carries the {@link ChildQuery} filters
 * and order. A {@code through} child's query is rooted at the parent's entity and selects the parent's key instead
 * (R-FCH-14, D-100). An executor adds the key match and the primary-key tie-breaker. A correlated child's query is
 * the child plan's own, matched by the correlation the plan recorded once with it (R-FCH-25).
 *
 * @param <M> the parent model
 * @param <C> the child model
 * @implSpec R-FCH-04, R-FCH-05, R-FCH-11, R-FCH-14, R-FCH-18, R-FCH-25, R-FLT-08
 */
@EngineFacing
@Incubating
public final class ChildLoad<M, C> {

    private final ChildField<M, C> field;
    /** The child's column matched against the parent's key, or {@code null} for a {@code through} child. */
    private final ColumnField<C, ?, ?> foreignKey;
    /** The path from the parent's root to the child's, or {@code null} for a child matched on its foreign key. */
    private final TableField<?, ?> through;
    private final ModelQuery<?, ?, C> query;
    private final int maxPerParent;
    private final int firstPerParent;
    /** How the load groups its keys, or {@code null} for no grouping (R-FCH-18). */
    private final KeyGroups<?, ?> keyGroups;
    /** A correlated child's correlation, an implicit AND, or empty for a keyed or {@code through} child (R-FCH-25). */
    private final List<Filter> correlation;
    /** The parent columns the correlation lifts, in order; empty for a keyed or {@code through} child. */
    private final List<ColumnField<?, ?, ?>> correlationLifts;
    /** The {@link Outer} the correlation lifted with, or {@code null} for a keyed or {@code through} child. */
    private final Outer<?, ?> correlationOwner;
    /**
     * Where the parent models sit in the parent query, for the {@link #correlationJoinFilters} keys: {@code null} at
     * its root, else the join plan's table the parents are nested under.
     */
    private final TableField<?, ?> correlationScope;
    /**
     * The parent query's non-parameterized {@code joinFilter} terms on the joins the correlation's lifts cross, by
     * join, replayed on those joins in the child's statement (R-FCH-25); empty when none.
     */
    private final Map<JoinKey, List<Filter>> correlationJoinFilters;
    /**
     * Whether the parent statement reads the parent's key at its root, as declared; not when the parent models are
     * nested under a join plan or are a {@code through} child's rows, whose key is read through a join (D-271).
     */
    private final boolean keyReadAtRoot;

    /**
     * @throws IllegalArgumentException when {@code field} has both or neither of a foreign key and a {@code through}
     *     path
     * @throws ModelQueryDefinitionException as {@link ModelQuery.Builder#build()} does for the child query,
     *     {@code MQ1704} for a {@code through} child whose model is grouped, and {@code MQ1708} for key groups that
     *     don't match the child (R-FCH-18)
     */
    ChildLoad(ChildField<M, C> field, FetchPlan<C> plan, ChildQuery<C> load) {
        this.field = field;
        this.correlation = List.of();
        this.correlationLifts = List.of();
        this.correlationOwner = null;
        this.correlationScope = null;
        this.correlationJoinFilters = Map.of();
        this.foreignKey = Objects.requireNonNull(field.foreignKey(), "foreignKey").orElse(null);
        this.through = Objects.requireNonNull(field.through(), "through").orElse(null);
        if ((foreignKey == null) == (through == null)) {
            throw new IllegalArgumentException(this + ": a child field needs exactly one of foreignKey() and "
                    + "through(), found " + (through == null ? "neither" : "both"));
        }
        this.keyGroups = load.groups();
        this.keyReadAtRoot = true;
        var builder = field.query().forChildren(through == null ? plan.selecting(foreignKey) : plan.underJoin(),
                load.filters(),
                load.order());
        if (keyGroups != null) {
            checkKeyGroups();
            builder = builder.perRound(keyGroups, this, toMany());
        }
        try {
            this.query = builder.build();
        } catch (ParamReads.Unbound e) {
            String hint = field.query().keyGroupsBind(e.param())
                    ? "; the child model's keyGroups apply only to its byKeys and one(q, key)" : "";
            throw new ModelQueryDefinitionException(MqCode.MQ1512, e.getMessage().substring(
                    MqCode.MQ1512.code().length() + 2) + hint + "; use the child model's "
                    + "ModelQuery.Builder#bind or, for eligible predicates, ChildQuery#keyGroups", e);
        }
        checkRankKey(load.firstPerParent());
        if (through != null && query.isGrouped()) {
            // The parent's key would need a GROUP BY of its own (MQ3406, MQ3407).
            throw new ModelQueryDefinitionException(MqCode.MQ1704, this + ": a child loaded through an association "
                    + "path can't be grouped, since its rows would have to be grouped by the parent's key too");
        }
        if (field.isElement() && query.hasCustomizer()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1704,
                    this + ": an element child cannot have a query customizer");
        }
        this.maxPerParent = load.bound();
        this.firstPerParent = load.firstPerParent();
    }

    /**
     * A correlated child, matched by {@code correlation}, which {@code outer} lifted the parent's columns into
     * (R-FCH-25). Checked here, before the parent's statement (D-138).
     *
     * @throws ModelQueryDefinitionException as {@link ModelQuery.Builder#build()} does for the child query;
     *     {@code MQ1711} for no bound written, key groups, a param read in the correlation, a grouped child query or
     *     one with no primary key, a lift the child's own query reads, or a lift off the parent root's plain
     *     associations; {@code MQ1309} when the correlation lifts nothing; {@code MQ1310} for a
     *     lift in a sub-select of the correlation
     */
    ChildLoad(CorrelatedChildField<M, C> field, FetchPlan<C> plan, ChildQuery<C> load, List<Filter> correlation,
            Outer<M, C> outer) {
        this.field = new CorrelatedField<>(field);
        this.foreignKey = null;
        this.through = null;
        this.correlation = correlation;
        this.correlationOwner = outer;
        this.correlationScope = null;
        this.correlationJoinFilters = Map.of();
        this.keyGroups = load.groups();
        this.keyReadAtRoot = true;
        this.maxPerParent = load.bound();
        this.firstPerParent = load.firstPerParent();
        if (maxPerParent == 0 && firstPerParent == 0 && !load.explicitlyUnbounded()) {
            // A range correlation can match every child to every parent: "no bound" is written, not defaulted.
            refuseCorrelation("write maxPerParent(n), firstPerParent(n) or unbounded() in its child query");
        }
        if (keyGroups != null) {
            refuseCorrelation("a correlated child cannot group its keys");
        }
        var reads = new ParamReads(toString());
        ConditionGroup.conditions(correlation).forEach(reads::condition);
        if (reads.readsAny()) {
            // The child statement cannot use the parent call's bindings (D-288).
            refuseCorrelation("its correlation reads a QueryParam, which a correlation does not support");
        }
        this.query = field.query().forChildren(plan, load.filters(), load.order()).build();
        checkRankKey(load.firstPerParent());
        if (query.isGrouped() || query.primaryKey().isEmpty()) {
            // The processor checks this for a generated field (MQ3409); the per-parent dedupe keys rows by the
            // primary key, and the two-root statement groups by the child's keys alone (D-288).
            refuseCorrelation("its child query must be ungrouped and have a primary key, found "
                    + (query.isGrouped() ? "a grouped one" : "none"));
        }
        TreatChecks.checkNoChildLifts(query);
        this.correlationLifts = TreatChecks.childCorrelationLifts(correlation, outer);
        if (correlationLifts.isEmpty()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1309, this + ": its correlation lifts no parent column; "
                    + "compare a child column with outer.column(...) of the parent");
        }
        correlationLifts.forEach(this::checkLiftPath);
    }

    // R-FCH-27 takes precedence over the grouped through and correlated child checks.
    private void checkRankKey(int cap) {
        if (cap > 0 && (query.isGrouped() || query.primaryKey().isEmpty())) {
            throw new ModelQueryDefinitionException(MqCode.MQ1715, this + ": firstPerParent needs an ungrouped "
                    + "child with a primary key, found " + (query.isGrouped() ? "a grouped child" : "no primary key"));
        }
    }

    /** {@code from} with the parent statement's key source and the join filters its lifted paths replay. */
    private ChildLoad(ChildLoad<M, C> from, boolean keyReadAtRoot, TableField<?, ?> correlationScope,
            Map<JoinKey, List<Filter>> correlationJoinFilters) {
        this(from, keyReadAtRoot, correlationScope, correlationJoinFilters, from.query, 0);
    }

    private ChildLoad(ChildLoad<M, C> from, boolean keyReadAtRoot, TableField<?, ?> correlationScope,
            Map<JoinKey, List<Filter>> correlationJoinFilters, ModelQuery<?, ?, C> query, int cap) {
        this.field = from.field;
        this.correlation = from.correlation;
        this.correlationLifts = from.correlationLifts;
        this.correlationOwner = from.correlationOwner;
        this.correlationScope = correlationScope;
        this.correlationJoinFilters = correlationJoinFilters;
        this.foreignKey = from.foreignKey;
        this.through = from.through;
        this.query = query;
        this.maxPerParent = cap > 0 ? 0 : from.maxPerParent;
        this.firstPerParent = cap == 0 || from.firstPerParent > 0 && from.firstPerParent < cap
                ? from.firstPerParent : cap;
        checkRankKey(firstPerParent);
        this.keyGroups = from.keyGroups;
        this.keyReadAtRoot = keyReadAtRoot;
    }

    /** Both child queries already select the foreign key or place their nested loads under the through join. */
    ChildLoad<M, C> project(ChildLoad<M, C> selected, boolean capped, String parent) {
        String path = parent;
        if (capped) {
            path = parent.isEmpty() ? toString() : parent + "." + field.name();
        }
        if (capped && maxPerParent > 0 && selected.firstPerParent > maxPerParent) {
            throw new ModelQueryDefinitionException(MqCode.MQ1716, path + ": firstPerParent("
                    + selected.firstPerParent + ") exceeds maxPerParent(" + maxPerParent + ")");
        }
        var selection = selected.query.fetch().orElseThrow();
        var application = query.fetch().orElseThrow();
        var plan = application.project(selection, capped, path);
        return new ChildLoad<>(this, keyReadAtRoot, correlationScope, correlationJoinFilters, query.withFetch(plan),
                capped ? selected.firstPerParent : 0);
    }

    /**
     * This load with the parent query's {@code joinFilter} terms, by join, that sit on a join its correlation's lifts
     * cross, the parents nested under {@code scope}, or at the parent query's root for {@code null}. The child's
     * statement replays them on its lifted joins, so a correlation never sees a parent row's association the parent
     * query filtered out of its join (R-FCH-25). A parameterized filter there was refused at the plan build (D-198).
     */
    ChildLoad<M, C> withCorrelationJoinFilters(Map<JoinKey, List<Filter>> filters, TableField<?, ?> scope) {
        if (correlationLifts.isEmpty()) {
            return this;
        }
        var relevant = new LinkedHashMap<JoinKey, List<Filter>>();
        forEachLiftedJoin(scope == null ? null : scope.key(), (column, path) -> {
            List<Filter> terms = filters.get(path);
            if (terms != null) {
                relevant.put(path, terms);
            }
        });
        if (relevant.isEmpty()) {
            return correlationJoinFilters.isEmpty() ? this : new ChildLoad<>(this, keyReadAtRoot, null, Map.of());
        }
        return new ChildLoad<>(this, keyReadAtRoot, scope, Map.copyOf(relevant));
    }

    /**
     * {@code MQ1711} when {@code column}, a lift of the correlation, is not on the parent root or a path of plain joins
     * from it: an entity join, a source join or a treated node can't be rebuilt without the parent call (R-FCH-25).
     */
    private void checkLiftPath(ColumnField<?, ?, ?> column) {
        TableField<?, ?> node = column.table();
        for (; node.parent() != null; node = node.parent()) {
            if (node.isJoinedEntity() || node.isSource() || node.treatedType() != null) {
                break;
            }
        }
        if (!node.isPlainRootOf(field.key().table().pathRoot())) {
            refuseCorrelation(column + " is not on the parent root or its plain to-one associations; an entity or "
                    + "source join or a treated node can't be read from the child's statement");
        }
    }

    /**
     * {@code MQ1711} when a lift of the correlation crosses a join of the parent query in {@code parameterized},
     * those whose bound {@code joinFilter} reads a {@code QueryParam}, with this load's parents at {@code parent}, or
     * {@code null} at the parent's root (R-FCH-25, D-198).
     */
    void checkCorrelationJoinFilters(Set<JoinKey> parameterized, JoinKey parent) {
        forEachLiftedJoin(parent, (column, path) -> {
            if (parameterized.contains(path)) {
                refuseCorrelation(column + " crosses a join whose joinFilter reads a QueryParam, which the "
                        + "child's statement can't bind");
            }
        });
    }

    /**
     * Each join a lift of the correlation crosses, innermost first, keyed with the parents under {@code scope}, or at
     * the parent query's root for {@code null}.
     */
    private void forEachLiftedJoin(JoinKey scope, BiConsumer<ColumnField<?, ?, ?>, JoinKey> action) {
        for (ColumnField<?, ?, ?> column : correlationLifts) {
            for (TableField<?, ?> node = column.table(); node.parent() != null; node = node.parent()) {
                action.accept(column, scope == null ? node.key() : node.key().replaceRoot(scope));
            }
        }
    }

    private void refuseCorrelation(String reason) {
        throw new ModelQueryDefinitionException(MqCode.MQ1711, this + ": " + reason);
    }

    /** This load for parents whose key the parent statement reads through a join, not at its root (D-271). */
    ChildLoad<M, C> underJoin() {
        return keyReadAtRoot ? new ChildLoad<>(this, false, correlationScope, correlationJoinFilters) : this;
    }

    /**
     * {@code MQ1708} for key groups whose key type isn't the matched key's attribute type, or that end in
     * {@code verifyMissing} with no {@code bind} or on a to-many child, whose key isn't unique per row (R-FCH-18,
     * D-206, D-209).
     */
    private void checkKeyGroups() {
        Class<?> keyType = ColumnField.boxed(keyColumn().attributeType());
        if (!keyGroups.keyType().equals(keyType)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1708, this + ": the key groups take a "
                    + keyGroups.keyType().getSimpleName() + " key, and the key " + keyColumn() + " is a "
                    + keyType.getSimpleName() + "; group on the matched key's attribute type");
        }
        if (keyGroups.verifiesMissing() && keyGroups.params().isEmpty()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1708, this + ": verifyMissing(all) on key groups that "
                    + "bind nothing, so nothing can exclude a row; end them in assumeInRange()");
        }
        if (keyGroups.verifiesMissing() && toMany()) {
            String matched = through == null ? "matched on its foreignKey " + foreignKey
                    : "loaded as a List through " + through;
            throw new ModelQueryDefinitionException(MqCode.MQ1708, this + ": verifyMissing(all) on a child " + matched
                    + ", whose key isn't unique per row, so a short list never shows as a missing key; end the key "
                    + "groups in assumeInRange() and bound the range from below only");
        }
    }

    /**
     * Whether the child's key isn't unique per row: a child matched on its foreign key, or a {@code List} child loaded
     * {@code through} an association path (D-206, D-209).
     */
    private boolean toMany() {
        return through == null || field.isToMany();
    }

    /**
     * The child field the load fills. For a correlated child's load ({@link #correlated()}) it is an adapter with
     * neither {@link ChildField#foreignKey()} nor {@link ChildField#through()}: read {@link #correlated()} first.
     */
    public ChildField<M, C> field() {
        return field;
    }

    /**
     * The child query: the child plan's selection plus the {@code foreignKey}, the child filters and the child order,
     * without the key match nor the primary-key tie-breaker. Its fetch plan is the child plan, with that column added.
     * A {@code through} child's query adds no column, and runs as {@link #build} builds it.
     */
    public ModelQuery<?, ?, C> query() {
        return query;
    }

    /**
     * The {@code MODEL} statement of the child query, without the key match: rooted at the child's entity, or, for a
     * {@code through} child, at the parent's, joined along the path and selecting the parent's key last (D-100). A
     * correlated child's statement has two roots, the child's and the parent's, with the correlation's lifts read on
     * the parent's root through {@code LEFT} joins, the correlation ANDed after the child's filters, and the parent's
     * raw key selected last (R-FCH-25).
     *
     * @throws ModelQueryDefinitionException {@code MQ1205} when the child's customizer changed the ordering or the
     *     grouping; for a correlated child, {@code MQ1311} for a lift crossing a collection and {@code MQ1711} for one
     *     off an association or read in the child's own statement or customizer
     */
    public BuiltQuery<C> build(CriteriaBuilder cb, RenderOptions options) {
        return build(cb, options, Map.of());
    }

    /**
     * As {@link #build(CriteriaBuilder, RenderOptions)}, for a round of the {@link #keyGroups()} with
     * {@code values}, the round's group values from {@link KeyGroups#values} or the catch-all's, bound. Without a
     * round's values a group param renders as a parameter nothing binds: fit to check, not to run (R-FCH-18).
     */
    public BuiltQuery<C> build(CriteriaBuilder cb, RenderOptions options, Map<QueryParam<?>, Object> values) {
        Objects.requireNonNull(cb, "cb");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(values, "values");
        if (correlated()) {
            try {
                return query.buildCorrelatedChildQuery(cb, options, field.key(), correlationOwner, correlation,
                        correlationLifts, correlationScope, correlationJoinFilters);
            } catch (JoinContext.ChildLiftOutsideCorrelation e) {
                throw e.childRefusal();
            }
        }
        var built = through == null
                ? query.buildQuery(cb, Phase.MODEL, options, values, foreignKey, keyReadAtRoot ? field.key() : null,
                        firstPerParent > 0 ? this : null)
                : query.buildThroughQuery(cb, options, through, field.key(), values, field.isElement(),
                        field.isOrderedElement(), toString());
        if (firstPerParent > 0 && built.query().getRoots().stream().anyMatch(ModelQuery::hasToManyJoin)) {
            query.checkDistinctSequences();
        }
        return built;
    }

    /**
     * A correlated child's reference statement for the one parent {@code key}, the parent key's raw value: rooted at
     * the child's entity alone, matched by {@code EXISTS} over the parent's entity with the correlation and its own
     * parent-key bind, through the correlated sub-query lift (R-FLT-17). It selects no parent key. An engine checks
     * the two-root rounds of {@link #build} against it (R-FCH-25).
     *
     * @throws IllegalStateException for a keyed or {@code through} child
     * @throws ModelQueryDefinitionException as {@link #build(CriteriaBuilder, RenderOptions)} does
     */
    public BuiltQuery<C> buildReference(CriteriaBuilder cb, RenderOptions options, Object key) {
        Objects.requireNonNull(cb, "cb");
        Objects.requireNonNull(options, "options");
        if (!correlated()) {
            throw new IllegalStateException(this + ": a per-parent reference needs a correlated child");
        }
        try {
            return query.buildCorrelatedChildReference(cb, options, field.key(), Objects.requireNonNull(key, "key"),
                    correlationOwner, correlation, correlationLifts, correlationScope, correlationJoinFilters);
        } catch (JoinContext.ChildLiftOutsideCorrelation e) {
            throw e.childRefusal();
        }
    }

    /** Whether the load matches each child to its parents by a correlation, not a key (R-FCH-25). */
    public boolean correlated() {
        return correlationOwner != null;
    }

    /** The parent query's root entity, whose single {@code @Id} is the parent key (R-FCH-06, R-FCH-25). */
    public Class<?> parentEntity() {
        return field.key().table().pathRoot();
    }

    /** The recorded correlation's conditions, an implicit AND; empty for a keyed or {@code through} child. */
    public List<Condition> correlation() {
        return ConditionGroup.conditions(correlation);
    }

    /**
     * {@code built}'s key match, its expression the parent keys are matched against {@code IN (keys)}, the parent keys'
     * attribute values. Under inline value handling each key is its own explicit parameter, typed by the key column's
     * mapping, else {@code MQ1502} naming the fetch key and the column before any statement (R-FLT-08, D-177).
     */
    public Predicate keyIn(BuiltQuery<C> built, List<Object> keys) {
        return keyMatch(built, keys).apply(keyExpression(built));
    }

    /** The same operands for both key matches, so one rebind reaches both halves of a ranked round (R-FCH-27). */
    public Function<Expression<?>, Predicate> keyMatch(BuiltQuery<C> built, List<Object> keys) {
        JoinContext joins = built.joins();
        if (!joins.renderOptions().inlinesValues()) {
            @SuppressWarnings("unchecked")
            Expression<Collection<?>> parameter = (Expression<Collection<?>>) joins.collectionParameter(keys);
            return path -> path.in(parameter);
        }
        ColumnField<?, ?, ?> column = keyColumn();
        Expression<?> expression = keyExpression(built);
        Expression<?>[] operands = keys.stream()
                .map(key -> ValueOperands.attributeOperand(joins, column, expression, key, keyLabel(column)))
                .toArray(Expression<?>[]::new);
        return path -> path.in(operands);
    }

    /**
     * Under inline value handling, {@code MQ1502} as {@link #keyIn} raises it for a key of {@code built}, decided from
     * the key column's type alone: the keys bind only after the parent statement ran, so an executor checks this
     * before it (R-FLT-08, R-FLT-21, D-177). A no-op under the default setting.
     */
    public void requireBindableKeys(BuiltQuery<C> built) {
        RenderOptions options = built.joins().renderOptions();
        if (options.inlinesValues()) {
            ColumnField<?, ?, ?> column = keyColumn();
            ValueOperands.requireBindable(options, keyExpression(built), ColumnField.boxed(column.attributeType()),
                    keyLabel(column));
        }
    }

    /** The expression of {@code built} the parent keys are matched against. */
    public Expression<?> keyExpression(BuiltQuery<C> built) {
        return foreignKey == null ? built.parentKey() : foreignKey.path(built.joins());
    }

    /**
     * The column whose attribute values the parent keys are: the foreign key, or the parent's key column for a
     * {@code through} or correlated child.
     */
    private ColumnField<?, ?, ?> keyColumn() {
        return foreignKey == null ? field.key() : foreignKey;
    }

    /** {@code column} as {@code MQ1502} names the fetch key. */
    private String keyLabel(ColumnField<?, ?, ?> column) {
        return column + ": the fetch-plan key of " + this + " under inline value handling";
    }

    /**
     * The parent key {@code row}, built from {@code tuple} of {@code built}, belongs to: its attribute value, before
     * any converter (R-FCH-05).
     */
    public Object key(BuiltQuery<C> built, Tuple tuple, Row row) {
        return foreignKey == null ? built.parentKey(tuple) : row.raw(foreignKey);
    }

    /** The number to keep per parent, or 0 for no cap (R-FCH-11). */
    public int firstPerParent() {
        return firstPerParent;
    }

    /** The threshold for MQ2603, or 0 for no threshold (R-FCH-11). */
    public int maxPerParent() {
        return maxPerParent;
    }

    /** How the load groups its keys into rounds, or empty when it doesn't (R-FCH-18). */
    public Optional<KeyGroups<?, ?>> keyGroups() {
        return Optional.ofNullable(keyGroups);
    }

    /** A correlated child field as the {@link ChildField} {@link #field()} returns: no foreign key, no path. */
    private record CorrelatedField<M, C>(CorrelatedChildField<M, C> delegate) implements ChildField<M, C> {
        @Override
        public String name() {
            return delegate.name();
        }

        @Override
        public ColumnField<M, ?, ?> key() {
            return delegate.key();
        }

        @Override
        public Optional<ColumnField<C, ?, ?>> foreignKey() {
            return Optional.empty();
        }

        @Override
        public Optional<TableField<?, ?>> through() {
            return Optional.empty();
        }

        @Override
        public boolean isToMany() {
            return delegate.isToMany();
        }

        @Override
        public ModelQuery.Builder<?, ?, C> query() {
            return delegate.query();
        }

        @Override
        public M with(M parent, List<C> children) {
            return delegate.with(parent, children);
        }
    }

    /** The parent model and the child field, the way a message names the load. */
    @Override
    public String toString() {
        return field.key().model().getSimpleName() + "." + field.name();
    }
}
