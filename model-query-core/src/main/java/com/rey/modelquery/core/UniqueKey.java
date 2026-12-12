package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** A joined entity's unique key, expressed as flattened attribute paths (R-SRC-26, R-VND-33). */
@Incubating
public final class UniqueKey {

    /** The mapping fact or assertion establishing a key (R-SRC-26). */
    @Incubating
    public enum Origin {
        /** The provider or processor found a natural id. */
        @Incubating
        NATURAL_ID,

        /** A table constraint or unique index declares the key. */
        @Incubating
        CONSTRAINT,

        /** A mapped column declares its uniqueness. */
        @Incubating
        COLUMN,

        /** The join definition asserts the key. */
        @Incubating
        ASSERTED
    }

    @Incubating
    private final Set<String> attributes;
    @Incubating
    private final Origin origin;
    @Incubating
    private final boolean mutable;
    @Incubating
    private final Map<String, Integer> columnByPath;
    @Incubating
    private final Set<String> updatablePaths;

    /** A key over {@code attributes}, established by {@code origin} (R-SRC-26). */
    @Incubating
    public UniqueKey(Set<String> attributes, Origin origin, boolean mutable) {
        this(attributes, origin, mutable, Map.of(), Set.of());
    }

    @Incubating
    private UniqueKey(Set<String> attributes, Origin origin, boolean mutable, Map<String, Integer> columnByPath,
            Set<String> updatablePaths) {
        this.attributes = Set.copyOf(attributes);
        this.origin = Objects.requireNonNull(origin, "origin");
        this.mutable = mutable;
        this.columnByPath = Map.copyOf(columnByPath);
        this.updatablePaths = Set.copyOf(updatablePaths);
    }

    /**
     * A physical key with a group of interchangeable attribute paths for each column. Each group is nonempty
     * and each path belongs to one group. The representative of each column is an updatable path when one exists.
     */
    @Incubating
    public static UniqueKey withAliases(List<? extends Set<String>> columns, Origin origin,
            Set<String> updatablePaths) {
        var representatives = new HashSet<String>();
        var columnByPath = new HashMap<String, Integer>();
        for (int i = 0; i < columns.size(); i++) {
            Set<String> aliases = columns.get(i);
            String representative = aliases.stream().filter(updatablePaths::contains).min(String::compareTo)
                    .orElseGet(() -> aliases.stream().min(String::compareTo)
                            .orElseThrow(() -> new IllegalArgumentException("Key columns must have attribute paths")));
            representatives.add(representative);
            for (String path : aliases) {
                if (columnByPath.putIfAbsent(path, i) != null) {
                    throw new IllegalArgumentException("Key attribute maps to more than one column: " + path);
                }
            }
        }
        if (!columnByPath.keySet().containsAll(updatablePaths)) {
            throw new IllegalArgumentException("An updatable key attribute must map to a key column");
        }
        if (columnByPath.size() == representatives.size()) {
            return new UniqueKey(representatives, origin, !updatablePaths.isEmpty());
        }
        return new UniqueKey(representatives, origin, !updatablePaths.isEmpty(), columnByPath, updatablePaths);
    }

    /** One representative flattened path per key column (R-SRC-26). */
    @Incubating
    public Set<String> attributes() {
        return attributes;
    }

    /** Whether more than one set of attribute paths can cover this key. */
    @Incubating
    public boolean hasAliases() {
        return !columnByPath.isEmpty();
    }

    /** The key over exactly the requested paths, if they contain one path per key column. */
    @Incubating
    public Optional<UniqueKey> forAttributes(Set<String> paths) {
        if (attributes.equals(paths)) {
            return Optional.of(hasAliases() ? new UniqueKey(paths, origin, mutable) : this);
        }
        if (!hasAliases() || paths.size() != attributes.size()) {
            return Optional.empty();
        }
        var columns = new HashSet<Integer>();
        for (String path : paths) {
            Integer column = columnByPath.get(path);
            if (column == null || !columns.add(column)) {
                return Optional.empty();
            }
        }
        return Optional.of(new UniqueKey(paths, origin, paths.stream().anyMatch(updatablePaths::contains)));
    }

    /** Where the key was declared (R-SRC-26). */
    @Incubating
    public Origin origin() {
        return origin;
    }

    /** Whether the mapping can update at least one key attribute (R-SRC-26). */
    @Incubating
    public boolean mutable() {
        return mutable;
    }

    @Override
    @Incubating
    public String toString() {
        return origin + " " + attributes.stream().sorted().toList();
    }
}
