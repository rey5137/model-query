package com.rey.modelquery.annotations;

/** How an entity join establishes that its target attributes form a unique key (R-SRC-26). */
@Incubating
public enum Uniqueness {

    /** Require a mapping declaration of the key. */
    @Incubating
    DECLARED,

    /** Accept the caller's assertion that the attributes form a key. */
    @Incubating
    ASSERTED
}
