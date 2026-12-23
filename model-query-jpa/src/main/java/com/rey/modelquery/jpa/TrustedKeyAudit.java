package com.rey.modelquery.jpa;

import com.rey.modelquery.annotations.Incubating;

/** When to audit keys on joins that opt into trust (R-SRC-28). */
@Incubating
public enum TrustedKeyAudit {

    /** Use the trusted key without running an audit. */
    @Incubating
    NONE,

    /**
     * Audit the whole target once per factory and join definition, before the first statement that carries the join. A
     * clean answer serves every target filter. Where the target has a duplicate, a filtered read is audited under its
     * own filter, so a duplicate the filter leaves out does not fail it.
     */
    @Incubating
    FIRST_USE
}
