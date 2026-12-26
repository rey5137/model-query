package com.rey.modelquery.jpa.spi;

import com.rey.modelquery.annotations.Incubating;

/**
 * What a {@link ProviderSupport} reports of how a to-one attribute's path to its target's id, or a path below the
 * to-one, renders in a bulk statement (R-COL-29, D-136, D-421).
 *
 * @implSpec R-COL-29
 */
@Incubating
public enum ForeignKeyColumn {

    /**
     * {@code toOne.id} renders as a column of the entity's own table, with no join and no formula, and that column
     * references the target's primary key. For a path below the to-one ({@code toOne.code}): it renders as such a
     * column, whatever the foreign key references.
     */
    LOCAL_COLUMN,

    /**
     * The provider joins the target wherever it reads the to-one, as with {@code @SoftDelete} or on Hibernate 7
     * {@code @SQLRestriction}. It says so whatever the foreign key references ({@code referencedColumnName}) and
     * whichever table holds it (a {@code @JoinTable}), so it is no proof of either. Not for a join that keeps the row,
     * as of {@code @NotFound}. A kind of {@link #JOINS}.
     */
    TARGET_JOINED,

    /**
     * The foreign key is a column of a {@code JOINED} supertype's table referencing the target's primary key, not of
     * the entity's own table. A kind of {@link #JOINS}.
     */
    PARENT_COLUMN,

    /**
     * {@code toOne.id}, or the path below the to-one, renders through a join, a formula or another table, so the
     * statement would drop rows, or write another column.
     */
    JOINS,

    /** The provider cannot tell: no mapping answers for the entity and path. */
    UNKNOWN
}
