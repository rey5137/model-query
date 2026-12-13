package com.rey.modelquery.jpa.vendor;

import com.rey.modelquery.annotations.Incubating;
import java.util.function.Supplier;

/** The dry run's answer to a trusted-key scan with no database (R-SRC-28, D-139). */
@Incubating
public final class TrustedKeyScans {

    @Incubating
    private static final ThreadLocal<Boolean> OFFLINE = new ThreadLocal<>();

    @Incubating
    private TrustedKeyScans() {}

    /** Answers each scan on the calling thread as clean and leaves the audit cache untouched. */
    @Incubating
    public static <T> T offline(Supplier<T> call) {
        boolean previous = answeredOffline();
        OFFLINE.set(true);
        try {
            return call.get();
        } finally {
            if (!previous) {
                OFFLINE.remove();
            }
        }
    }

    /** Whether the current call answers scans offline. */
    @Incubating
    public static boolean answeredOffline() {
        return Boolean.TRUE.equals(OFFLINE.get());
    }
}
