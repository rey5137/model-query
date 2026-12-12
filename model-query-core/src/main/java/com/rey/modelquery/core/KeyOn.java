package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.util.Objects;

/**
 * A basic non-id target attribute paired with one source or outer column.
 *
 * @param <M> the outer model
 * @implSpec R-SRC-26
 */
@Incubating
public final class KeyOn<M> implements EntityJoin.Pair<M> {

    @Incubating
    private final ColumnField<M, ?, ?> anchor;
    @Incubating
    private final String attribute;

    @Incubating
    KeyOn(ColumnField<M, ?, ?> anchor, String attribute) {
        this.anchor = Objects.requireNonNull(anchor, "anchor");
        this.attribute = Objects.requireNonNull(attribute, "attribute");
    }

    /** The unconverted anchor column (R-SRC-26). */
    @Override
    @Incubating
    public ColumnField<M, ?, ?> anchor() {
        return anchor;
    }

    /** The flattened target attribute path (R-SRC-26). */
    @Incubating
    public String attribute() {
        return attribute;
    }
}
