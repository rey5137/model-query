package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;

/**
 * The provider's mapping of one to-one (R-VND-13).
 *
 * @param columnCount number of key columns, including shared and read-only columns or members of an
 *     aggregate. Zero when the association has no complete key on this side.
 * @param referencesPrimaryKey whether the key references the target's primary key
 * @param sharesPrimaryKey whether any key column belongs to the owning entity's primary key
 * @param storage where the key columns are stored
 * @param referencesEmbeddedAttribute whether a multi-column alternate key resolves to one target embeddable
 * @param access how the association can be updated through the entity mapping
 */
@EngineFacing
@Incubating
public record ForeignKeyMapping(int columnCount, boolean referencesPrimaryKey, boolean sharesPrimaryKey,
        Storage storage, boolean referencesEmbeddedAttribute, Access access) {

    /** An updatable key with no reference to an embedded alternate attribute. */
    public ForeignKeyMapping(int columnCount, boolean referencesPrimaryKey, boolean sharesPrimaryKey, Storage storage) {
        this(columnCount, referencesPrimaryKey, sharesPrimaryKey, storage, false, Access.UPDATABLE);
    }

    /** Only a complete column mapping has a width for value and predicate checks. */
    public boolean hasColumnCount() {
        return access == Access.UPDATABLE || access == Access.READ_ONLY;
    }

    /** A formula can replace one or all columns. An inverse association has its key on the other side. */
    public enum Access {
        UPDATABLE, READ_ONLY, FORMULA_ONLY, MIXED, INVERSE
    }

    /**
     * A key inside an aggregate belongs to a document unless every enclosing aggregate is a SQL struct. It is nested
     * where the document is inside a struct, or the key is below an embeddable of it that is no document itself:
     * nothing assigns one member there alone.
     */
    public enum Storage {
        COLUMNS, STRUCT, DOCUMENT, NESTED_DOCUMENT;

        /** Whether the key columns are members of a JSON or other document, at any depth. */
        public boolean inDocument() {
            return this == DOCUMENT || this == NESTED_DOCUMENT;
        }
    }
}
