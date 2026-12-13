package com.rey.modelquery.tck.arch.fixture.jpa.vendor;

/** The members that portability may and may not use. */
public class TrustedKeyScans {
    public static void offline(Runnable call) {}

    public static boolean answeredOffline() {
        return false;
    }
}
