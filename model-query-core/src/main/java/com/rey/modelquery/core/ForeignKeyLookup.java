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

    /** What the provider writes when one expression assigns a key (R-WRT-57). */
    @Incubating
    enum KeyAssignment {
        /** Every column gets its own value. */
        WHOLE,
        /** A bound value is split, but every column gets the first column of an expression. */
        REPEATS_FIRST,
        /** The first member of a document gets the whole key. */
        FIRST_MEMBER,
        /**
         * An expression loses other members of the document, as a value or {@code NULL} for a whole key of several
         * columns can.
         */
        REPLACES_DOCUMENT,
        /** The provider cannot tell. */
        UNKNOWN
    }

    /**
     * What one assignment of the whole key at {@code path} writes: a to-one, or its composite id. A reported
     * multi-column to-one needs {@code WHOLE} for a bulk copy (R-VND-13, D-440).
     */
    @Incubating
    default KeyAssignment assignment(Class<?> entity, String path) {
        return KeyAssignment.UNKNOWN;
    }

    /**
     * The storage of this to-one, or empty unless every part is known (R-VND-13). With an empty result,
     * {@link Answer#UNKNOWN} from {@link #answer} distinguishes an unanswered path from a known to-one.
     * Neither case alone refuses a direct value.
     * This mapping and {@link #assignment} decide a copy as one expression.
     * Below another to-one, count only a part of its immediate target's own id held on this side.
     * A key within that part's key has no count.
     */
    @Incubating
    default Optional<ForeignKeyMapping> mapping(Class<?> entity, String toOne) {
        return Optional.empty();
    }

    /** Where the provider writes this rendered path past a to-one (R-WRT-14, R-WRT-34). */
    @Incubating
    default Destination destination(Class<?> entity, String path, WriteUse use) {
        return Destination.UNKNOWN;
    }

    /** The same path can resolve differently on the two sides of a conflict. */
    @Incubating
    enum WriteUse {
        INSERT, CONFLICT_SET
    }

    /** Whether the provider assigns the intended physical foreign key columns in order. */
    @Incubating
    enum Destination {
        FOREIGN_KEY, NOT_FOREIGN_KEY, UNKNOWN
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
