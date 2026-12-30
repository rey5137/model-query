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

    /** A parent whose concrete leaf can be inserted separately (R-ERR-07). */
    public static final String TABLE_PER_CLASS = "TABLE_PER_CLASS inheritance";

    /** Facts interpreted by the write gate (R-WRT-54). */
    public enum Kind {
        ABSTRACT, MULTIPLE_TABLES
    }
}
