package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** The children a plan fills at one model and below its joins, carried by a mapped row (R-COL-22, D-290). */
@EngineFacing
@Incubating
public final class LoadMarks {

    static final LoadMarks UNKNOWN = new LoadMarks(Set.of(), Map.of(), Map.of());
    static final LoadMarks NONE = new LoadMarks(Set.of(), Map.of(), Map.of());

    private record Memo(WeakReference<SelectSet<?>> source, long[] mask, SelectSet<?> subset) {}

    private final Set<String> children;
    private final Map<String, LoadMarks> joins;
    private final Map<TableField<?, ?>, LoadMarks> byTable;
    private final String ambiguity;
    private volatile Memo memo;

    private LoadMarks(Set<String> children, Map<String, LoadMarks> joins, Map<TableField<?, ?>, LoadMarks> byTable) {
        this(children, joins, byTable, null);
    }

    private LoadMarks(Set<String> children, Map<String, LoadMarks> joins, Map<TableField<?, ?>, LoadMarks> byTable,
            String ambiguity) {
        this.children = children;
        this.joins = joins;
        this.byTable = byTable;
        this.ambiguity = ambiguity;
    }

    static LoadMarks of(FetchPlan<?> plan) {
        var names = new HashSet<String>();
        plan.childLoads().forEach(load -> names.add(load.field().name()));
        plan.valueLoads().forEach(load -> names.add(load.field().name()));
        plan.mapLoads().forEach(load -> names.add(load.field().name()));
        var joins = new HashMap<String, LoadMarks>();
        var byTable = new HashMap<TableField<?, ?>, LoadMarks>();
        var owners = new HashMap<TableField<?, ?>, String>();
        for (var join : plan.joinPlans()) {
            String name = join.field().name();
            LoadMarks nested = join.plan().loadMarks();
            if (nested != NONE) {
                joins.put(name, nested);
            }
            TableField<?, ?> table = join.field().table();
            String path = table.propertyPath();
            if (path != null && !path.isEmpty()) {
                continue;
            }
            // Even a selection-only plan owns its property. Delay refusal until a mapper asks about a load.
            String owner = owners.putIfAbsent(table, name);
            LoadMarks previous = byTable.getOrDefault(table, NONE);
            if (owner == null && nested != NONE) {
                byTable.put(table, nested);
            } else if (owner != null && previous.ambiguity == null && !previous.sameLoads(nested)) {
                String detail = join.field().model().getSimpleName() + "." + owner + " and " + name
                        + " share an unnamed join with different child loads; give the joins distinct aliases"
                        + " or property paths";
                byTable.put(table, new LoadMarks(Set.of(), Map.of(), Map.of(), detail));
            }
        }
        return names.isEmpty() && joins.isEmpty() ? NONE
                : new LoadMarks(Set.copyOf(names), Map.copyOf(joins), Map.copyOf(byTable));
    }

    private boolean sameLoads(LoadMarks other) {
        return sameLoads(other, new HashSet<>());
    }

    // A nested plan can be reached by both property and table at every level. Compare each pair only once.
    private record Pair(LoadMarks left, LoadMarks right) {}

    private boolean sameLoads(LoadMarks other, Set<Pair> seen) {
        if (this == other || !seen.add(new Pair(this, other))) {
            return true;
        }
        // The byTable keys identify conflicting scopes. The diagnostic names owners in encounter order.
        return (ambiguity != null) == (other.ambiguity != null) && children.equals(other.children)
                && sameLoads(joins, other.joins, seen)
                && sameLoads(byTable, other.byTable, seen);
    }

    private static <K> boolean sameLoads(Map<K, LoadMarks> left, Map<K, LoadMarks> right, Set<Pair> seen) {
        return left.keySet().equals(right.keySet())
                && left.entrySet().stream().allMatch(e -> e.getValue().sameLoads(right.get(e.getKey()), seen));
    }

    boolean loads(String name) {
        if (ambiguity != null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1703, ambiguity);
        }
        return children.contains(name);
    }

    LoadMarks scoped(TableField<?, ?> table) {
        if (ambiguity != null) {
            return this;
        }
        if (joins.isEmpty()) {
            return NONE;
        }
        // A subtype adapter can scope directly to a grandchild (D-290).
        String path = table.propertyPath();
        if (path == null || path.isEmpty()) {
            // A hand-written join's association name need not be its model property.
            return byTable.getOrDefault(table, NONE);
        }
        LoadMarks marks = this;
        for (String property : path.split("\\.")) {
            marks = marks.joins.getOrDefault(property, NONE);
        }
        return marks;
    }

    @SuppressWarnings("unchecked") // The same source instance fixes M and the order the mask indexes.
    <M> SelectSet<M> selected(SelectSet<M> source, long[] mask) {
        Memo seen = memo;
        if (seen != null && seen.source().get() == source && Arrays.equals(seen.mask(), mask)) {
            return (SelectSet<M>) seen.subset();
        }
        SelectSet<M> subset = source.subset(mask, this);
        memo = new Memo(new WeakReference<>(source), mask, subset);
        return subset;
    }
}
