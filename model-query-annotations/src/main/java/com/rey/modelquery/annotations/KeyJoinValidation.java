package com.rey.modelquery.annotations;

/** How an entity join validates a non-id key (R-SRC-26). */
@Incubating
public enum KeyJoinValidation {

    /** Check for duplicate target matches. */
    @Incubating
    CHECK,

    /** Trust the target key's uniqueness. */
    @Incubating
    TRUST
}
