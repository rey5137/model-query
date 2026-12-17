package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * An immutable, ordered set of selections for one model. {@code with} and {@code without} return copies, so a shared
 * constant cannot be changed by one caller (INV-9). A selection appears at most once, at its first position.
 *
 * @param <M> the model the selections belong to
 * @implSpec R-COL-09, R-COL-21, R-COL-22
 */
@CheckReturnValue
@Incubating
public final class SelectSet<M> {

    /** A selection's bit mask over this set's fields and the subset it selects: one immutable memo entry. */
    private record Memo<M>(long[] mask, SelectSet<M> subset) {}

    private final List<SelectField<M, ?>> fields;
    private final LoadMarks loadMarks;
    private volatile Memo<M> memo;

    private SelectSet(Set<SelectField<M, ?>> columns) {
        this(columns, LoadMarks.NONE);
    }

    private SelectSet(Set<SelectField<M, ?>> columns, LoadMarks loadMarks) {
        this.fields = List.copyOf(columns);
        this.loadMarks = loadMarks;
    }

    /** A set of {@code columns}, in the given order; an empty set selects nothing (P-3). */
    @SafeVarargs
    public static <M> SelectSet<M> of(SelectField<M, ?>... columns) {
        return new SelectSet<>(append(new LinkedHashSet<>(), checked(columns, "columns")));
    }

    /** A set of {@code columns}, in the given order, as {@link #of} makes one. */
    static <M> SelectSet<M> copyOf(Collection<? extends SelectField<M, ?>> columns) {
        return new SelectSet<>(append(new LinkedHashSet<>(), columns));
    }

    /** A copy with {@code extra} appended; columns already present keep their position. */
    @SafeVarargs
    public final SelectSet<M> with(SelectField<M, ?>... extra) {
        return new SelectSet<>(append(new LinkedHashSet<>(fields), checked(extra, "extra")));
    }

    /** A copy with the columns of {@code other} appended; columns already present keep their position. */
    public SelectSet<M> with(SelectSet<M> other) {
        return new SelectSet<>(append(new LinkedHashSet<>(fields), Objects.requireNonNull(other, "other").fields));
    }

    /** A copy without {@code columns}. */
    @SafeVarargs
    public final SelectSet<M> without(SelectField<M, ?>... columns) {
        var result = new LinkedHashSet<>(fields);
        result.removeAll(checked(columns, "columns"));
        return new SelectSet<>(result);
    }

    /** The selections in order, as a list that throws on mutation (CC-IMM-03). */
    public List<SelectField<M, ?>> fields() {
        return fields;
    }

    /** Whether {@code field} is in the set, by field equality and never through a converter (R-COL-21). */
    @Incubating
    public boolean contains(SelectField<M, ?> field) {
        return fields.contains(Objects.requireNonNull(field, "field"));
    }

    /**
     * Whether the plan fills {@code child}, even if no rows match. In {@code afterMap} and finishers this already
     * answers true before the child is filled (R-COL-22, R-FCH-08).
     *
     * @throws IllegalArgumentException if {@code child} is null
     * @throws ModelQueryDefinitionException {@code MQ1703} if the row was scoped through an unnamed join
     *     shared by properties with different child loads
     * @throws IllegalStateException if the mapping row could not report its load marks
     */
    @Incubating
    public boolean loaded(ChildProperty<M> child) {
        if (child == null) {
            throw new IllegalArgumentException("Expected a keyed, correlated, value or map child");
        }
        if (loadMarks == LoadMarks.UNKNOWN) {
            throw new IllegalStateException("Row did not forward child load marks; regenerate the query model");
        }
        return loadMarks.loads(child.name());
    }

    /**
     * Reads the child once if {@link #loaded} answers true, otherwise returns its empty collection or optional.
     * Use the child's own accessor since its return type is unchecked. In {@code afterMap} and finishers the
     * child is already marked loaded before it is filled.
     *
     * @throws IllegalArgumentException if either argument is null
     * @throws ModelQueryDefinitionException {@code MQ1703} for ambiguous child loads
     * @throws IllegalStateException if the row could not report its load marks
     */
    @Incubating
    @SuppressWarnings("unchecked")
    public <V> V orEmpty(ChildProperty<M> child, Supplier<V> accessor) {
        requireAccessor(accessor);
        if (loaded(child)) {
            return accessor.get();
        }
        Object empty;
        if (child instanceof ValueChildField<?, ?> value) {
            empty = value.isSet() ? Set.of() : List.of();
        } else if (child instanceof MapChildField<?, ?, ?>) {
            empty = Map.of();
        } else {
            boolean many = child instanceof ChildField<?, ?> keyed
                    ? keyed.isToMany() : ((CorrelatedChildField<?, ?>) child).isToMany();
            empty = many ? List.of() : Optional.empty();
        }
        return (V) empty;
    }

    /**
     * Reads the join once if every column of its presence key is selected under the join, otherwise returns empty.
     *
     * @throws IllegalArgumentException if either argument is null or the join has no presence key
     */
    @Incubating
    public <N> Optional<N> orEmpty(JoinField<M, N> join, Supplier<Optional<N>> accessor) {
        requireAccessor(accessor);
        if (join == null) {
            throw new IllegalArgumentException("Expected a join");
        }
        var table = join.table();
        var key = table.presenceKey();
        if (key == null) {
            throw new IllegalArgumentException("Join " + join.name() + " has no presence key");
        }
        for (var column : key.columns()) {
            if (!contains(column.under(join.model(), table))) {
                return Optional.empty();
            }
        }
        return accessor.get();
    }

    /**
     * Reads the column once if selected. A selected {@code NULL} and an unselected column both return empty.
     * Use {@link #contains} to tell them apart.
     *
     * @throws IllegalArgumentException if either argument is null
     */
    @Incubating
    public <V> Optional<V> orEmpty(SelectField<M, V> column, Supplier<V> accessor) {
        requireAccessor(accessor);
        if (column == null) {
            throw new IllegalArgumentException("Expected a column");
        }
        return contains(column) ? Optional.ofNullable(accessor.get()) : Optional.empty();
    }

    private static void requireAccessor(Supplier<?> accessor) {
        if (accessor == null) {
            throw new IllegalArgumentException("Expected an accessor");
        }
    }

    /**
     * The fields of this set that {@code row} selected, in set order, carrying the row's load marks. Returns
     * {@code this} for a full selection when both are unmarked, never {@code null} (R-COL-22).
     */
    @Incubating
    public SelectSet<M> selectedIn(Row row) {
        Objects.requireNonNull(row, "row");
        long[] mask = new long[(fields.size() + 63) >>> 6];
        int selected = 0;
        for (int i = 0; i < fields.size(); i++) {
            if (row.isSelected(fields.get(i))) {
                mask[i >>> 6] |= 1L << i;
                selected++;
            }
        }
        LoadMarks marks = row.loadMarks();
        if (marks == LoadMarks.UNKNOWN) {
            return subset(mask, marks);
        }
        if (marks != LoadMarks.NONE) {
            return marks.selected(this, mask);
        }
        if (selected == fields.size() && loadMarks == LoadMarks.NONE) {
            return this;
        }
        Memo<M> seen = memo;
        if (seen != null && Arrays.equals(seen.mask(), mask)) {
            return seen.subset();
        }
        SelectSet<M> result = subset(mask, marks);
        memo = new Memo<>(mask, result);
        return result;
    }

    SelectSet<M> subset(long[] mask, LoadMarks marks) {
        var subset = new LinkedHashSet<SelectField<M, ?>>();
        for (int i = 0; i < fields.size(); i++) {
            if ((mask[i >>> 6] & (1L << i)) != 0) {
                subset.add(fields.get(i));
            }
        }
        return new SelectSet<>(subset, marks);
    }

    /** Whether {@code other} is a set of the same selections, in any order (R-COL-21). */
    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof SelectSet<?> set && fields.size() == set.fields.size()
                && fields.containsAll(set.fields);
    }

    @Override
    public int hashCode() {
        int hash = 0;
        for (SelectField<M, ?> field : fields) {
            hash += field.hashCode();
        }
        return hash;
    }

    /** The selections in order, like {@code [OrderView.id, OrderView.status]} (R-COL-21). */
    @Override
    public String toString() {
        return fields.toString();
    }

    /** Whether the set selects nothing (P-3). */
    public boolean isEmpty() {
        return fields.isEmpty();
    }

    /**
     * {@code into} with {@code extra} appended. An {@code Agg.of} equal to one already present but defined by a
     * different function throws {@code MQ1103} here, where keeping the first would silently drop it (R-AGG-02).
     */
    private static <M> Set<SelectField<M, ?>> append(
            Set<SelectField<M, ?>> into, Collection<? extends SelectField<M, ?>> extra) {
        for (SelectField<M, ?> column : extra) {
            if (!into.add(column)) {
                for (SelectField<M, ?> present : into) {
                    if (present.equals(column)) {
                        JoinFilterChecks.sameOnConditions(present, column);
                    }
                    if (AggregateField.conflict(present, column)) {
                        throw AggregateField.redefined("SelectSet", column);
                    }
                }
            }
        }
        return into;
    }

    private static <M> List<SelectField<M, ?>> checked(SelectField<M, ?>[] columns, String name) {
        Objects.requireNonNull(columns, name);
        var result = new ArrayList<SelectField<M, ?>>(columns.length);
        for (SelectField<M, ?> column : columns) {
            result.add(Objects.requireNonNull(column, name + " element"));
        }
        return result;
    }
}
