package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Selection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/** The trusted key and target filter of a resolved join (R-SRC-28). */
@EngineFacing
@Incubating
public final class TrustedKey {

    @Incubating
    private static final System.Logger LOG = System.getLogger(EntityJoin.class.getName());
    @Incubating
    private static final Set<EntityJoin<?, ?>> WARNED =
            Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>()));

    @Incubating
    private final String model;
    @Incubating
    private final EntityJoin<?, ?> join;
    @Incubating
    private final UniqueKey resolved;
    @Incubating
    private final List<Filter> filters;
    @Incubating
    private final RenderOptions options;

    @Incubating
    TrustedKey(String model, EntityJoin<?, ?> join, UniqueKey resolved, List<Filter> filters, RenderOptions options) {
        this.model = model;
        this.join = join;
        this.resolved = resolved;
        this.filters = filters;
        this.options = options;
    }

    /** The join definition that owns this audit (R-SRC-28). */
    @Incubating
    public EntityJoin<?, ?> join() {
        return join;
    }

    /** Whether the join filters its target, so a scan of the filtered target may answer otherwise (R-SRC-28). */
    @Incubating
    public boolean filtered() {
        return !filters.isEmpty();
    }

    /** This key on its whole target, without the {@code joinFilter}: the scan that comes first (R-SRC-28). */
    @Incubating
    public TrustedKey unfiltered() {
        return filtered() ? new TrustedKey(model, join, resolved, List.of(), options) : this;
    }

    /** The effective target predicate for a first-use audit, with weak references to opaque operands (R-SRC-28). */
    @Incubating
    public List<?> filterSignature() {
        return new TrustedFilter(options.bindings()).predicates(ConditionGroup.conditions(filters));
    }

    /** Builds the grouped duplicate scan using the target side of the join's domain (R-SRC-28). */
    @Incubating
    public Audit audit(CriteriaBuilder cb) {
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        var target = query.from(join.entity());
        var joins = JoinContext.of(target, cb, query, options);
        var keys = new ArrayList<Expression<?>>();
        var terms = new ArrayList<Predicate>();
        for (var pair : join.onKey()) {
            var key = ModelQuery.entityId(target, pair.attribute());
            keys.add(key);
            terms.add(cb.isNotNull(key));
        }
        terms.addAll(joins.keyAuditFilter(join, target, filters));
        query.select(cb.tuple(keys.toArray(Selection<?>[]::new)))
                .where(terms.toArray(Predicate[]::new)).groupBy(keys)
                .having(cb.gt(cb.count(cb.literal(1)), 1L));
        return new Audit(query, joins);
    }

    /** The audit statement and its parameter context (R-SRC-28). */
    @Incubating
    public record Audit(@Incubating CriteriaQuery<Tuple> query, @Incubating JoinContext joins) {}

    @Incubating
    void warn() {
        if (WARNED.add(join)) {
            LOG.log(System.Logger.Level.WARNING, this
                    + ": a duplicate key duplicates or skips rows; no key check");
        }
    }

    /** The model, join, resolved evidence and paired attributes (R-SRC-28). */
    @Override
    @Incubating
    public String toString() {
        return model + ": " + join.describe(resolved, true)
                + ", key attributes " + join.onKey().stream().map(KeyOn::attribute).toList();
    }
}
