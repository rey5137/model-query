package com.rey.modelquery.tck.arch.fixture.core;

/** Both reference switch members are deliberately public for the ArchUnit rule. */
public final class RenderOptions {
    public final boolean childKeyWithoutJoin = true;

    public RenderOptions withChildKeyWithoutJoin(boolean enabled) {
        return this;
    }
}
