package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.util.Optional;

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

    /**
     * The storage of this to-one, or empty unless every part is known (R-VND-13). With an empty result,
     * {@link Answer#UNKNOWN} from {@link #answer} distinguishes an unanswered path from a known to-one.
     * Neither case alone refuses a direct value. Keep the check for paths past a to-one (D-438).
     * A copy as one expression still requires one reported column.
     * Below another to-one, count only a part of its immediate target's own id held on this side.
     * A key within that part's key has no count.
     */
    @Incubating
    default Optional<ForeignKeyMapping> mapping(Class<?> entity, String toOne) {
        return Optional.empty();
    }

    /** The executor's answer for one to-one attribute. */
    enum Answer {

        /**
         * The id renders as a column of the entity's own table, with no join, referencing the target's primary key;
         * a path below the to-one renders as such a column, whatever it references.
         */
        LOCAL_COLUMN,

        /**
         * The provider joins the target wherever it reads the to-one, as with {@code @SoftDelete} or on Hibernate 7
         * {@code @SQLRestriction}, whatever the foreign key references and whichever table holds it: no proof of
         * either. A kind of {@link #JOINS}.
         */
        TARGET_JOINED,

        /**
         * The foreign key references the target's primary key in a {@code JOINED} supertype's table, not the entity's
         * own table. A kind of {@link #JOINS}.
         */
        PARENT_COLUMN,

        /** The id, or the path below the to-one, renders through a join, a formula or another table. */
        JOINS,

        /** The executor cannot tell. */
        UNKNOWN;

        /** Whether this answer is one of the joining kinds: not a local column, and known (D-423). */
        boolean joins() {
            return this == JOINS || this == TARGET_JOINED || this == PARENT_COLUMN;
        }
    }
}
