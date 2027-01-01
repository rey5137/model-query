package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;

/**
 * A provider fact about a write target (R-VND-13, D-435).
 *
 * @param kind the mapping fact
 * @param path the written attribute, empty for a fact about the root
 * @param detail the mapping description for the diagnostic
 */
@EngineFacing
@Incubating
public record WriteTrait(Kind kind, String path, String detail) {

    /** Facts interpreted by the write gate (R-WRT-54). */
    public enum Kind {
        /** The mapping cannot create an instance of the target. */
        ABSTRACT,
        /** An abstract target whose inserted row names no concrete class, so every read of it fails. */
        UNREADABLE_ROW,
        /** {@code JOINED}, a secondary table or a to-one's join table. */
        MULTIPLE_TABLES,
        /** The insert stores the id and drops the attribute at {@link WriteTrait#path()} and the others named. */
        INSERT_LOSES_COLUMN,
        /** The conflict update silently skips the assignment to {@link WriteTrait#path()}. */
        CONFLICT_SKIPS_COLUMN
    }
}
