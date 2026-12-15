package com.rey.modelquery.tck.differential;

import java.util.TimeZone;

final class KathmanduZone implements AutoCloseable {
    private final TimeZone previous = TimeZone.getDefault();

    KathmanduZone() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kathmandu"));
    }

    @Override public void close() {
        TimeZone.setDefault(previous);
    }
}
