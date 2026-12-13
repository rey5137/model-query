package com.rey.modelquery.jpa;

import com.rey.modelquery.annotations.Incubating;

/** When to audit keys on joins that opt into trust (R-SRC-28). */
@Incubating
public enum TrustedKeyAudit {

    /** Use the trusted key without running an audit. */
    @Incubating
    NONE,

    /** Audit the key once per factory, join definition and effective target filter. */
    @Incubating
    FIRST_USE
}
