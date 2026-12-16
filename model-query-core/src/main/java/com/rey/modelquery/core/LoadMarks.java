package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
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

    private record Memo(SelectSet<?> source, long[] mask, SelectSet<?> subset) {}

    private final Set<String> children;
    private final Map<String, LoadMarks> joins;
    private final Map<TableField<?, ?>, LoadMarks> byTable;
    private volatile Memo memo;

    private LoadMarks(Set<String> children, Map<String, LoadMarks> joins, Map<TableField<?, ?>, LoadMarks> byTable) {
        this.children = children;
        this.joins = joins;
        this.byTable = byTable;
    }

    static LoadMarks of(FetchPlan<?> plan) {
        var names = new HashSet<String>();
        plan.childLoads().forEach(load -> names.add(load.field().name()));
        plan.valueLoads().forEach(load -> names.add(load.field().name()));
        plan.mapLoads().forEach(load -> names.add(load.field().name()));
        var joins = new HashMap<String, LoadMarks>();
        var byTable = new HashMap<TableField<?, ?>, LoadMarks>();
        for (var join : plan.joinPlans()) {
            LoadMarks nested = join.plan().loadMarks();
            if (nested != NONE) {
                joins.put(join.field().name(), nested);
                byTable.put(join.field().table(), nested);
            }
        }
        return names.isEmpty() && joins.isEmpty() ? NONE
                : new LoadMarks(Set.copyOf(names), Map.copyOf(joins), Map.copyOf(byTable));
    }

    boolean loads(String name) {
        return children.contains(name);
    }

    LoadMarks scoped(TableField<?, ?> table) {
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
        if (seen != null && seen.source() == source && Arrays.equals(seen.mask(), mask)) {
            return (SelectSet<M>) seen.subset();
        }
        SelectSet<M> subset = source.subset(mask, this);
        memo = new Memo(source, mask, subset);
        return subset;
    }
}
