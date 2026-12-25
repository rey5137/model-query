package com.rey.modelquery.core;

/**
 * How an executor answers whether the to-one attribute of an entity, read by its target's id in a write, renders as
 * the entity's own foreign-key column with no join, and whether an attribute of its target is one (R-COL-29, D-136,
 * D-421). Core states it with its own answers so it depends on no provider (INV-7).
 */
@EngineFacing
@FunctionalInterface
public interface ForeignKeyLookup {

    /**
     * What the executor knows of {@code toOne}, a to-one attribute of {@code entity}, by its name or its path through
     * embeddables ({@code place.agent}), or of a path below one ({@code customer.code}). Embeddables that are the
     * elements of a collection count by its own table.
     */
    Answer answer(Class<?> entity, String toOne);

    /** The executor's answer for one to-one attribute. */
    enum Answer {

        /**
         * The id renders as a column of the entity's own table, with no join, referencing the target's primary key;
         * a path below the to-one renders as such a column, whatever it references.
         */
        LOCAL_COLUMN,

        /** The id, or the path below the to-one, renders through a join, a formula or another table. */
        JOINS,

        /** The executor cannot tell. */
        UNKNOWN
    }
}
