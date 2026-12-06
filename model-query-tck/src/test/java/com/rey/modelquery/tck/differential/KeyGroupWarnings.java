package com.rey.modelquery.tck.differential;

import java.util.HashSet;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Path-owned diagnostics have a ground-truth oracle rather than cross-path equality. */
final class KeyGroupWarnings implements AutoCloseable {
    private final Logger logger = Logger.getLogger("com.rey.modelquery.jpa.DefaultModelQueryExecutor");
    private final Thread owner = Thread.currentThread();
    private int count;
    private final Handler handler = new Handler() {
        @Override public void publish(LogRecord record) {
            if (Thread.currentThread() == owner && record.getMessage().contains("MQ2608")) count++;
        }
        @Override public void flush() {}
        @Override public void close() {}
    };

    KeyGroupWarnings() { logger.addHandler(handler); }

    void expect(int expected) {
        if (count != expected) throw new AssertionError("MQ2608 count: expected " + expected + ", got " + count);
    }

    static DifferentialRunner.Result comparable(DifferentialRunner.Result result) {
        var snapshot = result.snapshot();
        var warnings = new HashSet<>(snapshot.warnings());
        warnings.remove("MQ2608");
        return new DifferentialRunner.Result(new DifferentialObservation.Snapshot(snapshot.values(), snapshot.failure(),
                warnings, snapshot.maxRowsPerStatement(), snapshot.maxRowsPerPage(), snapshot.violations()),
                result.fallbacks());
    }

    @Override public void close() { logger.removeHandler(handler); }
}
