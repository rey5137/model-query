package com.rey.modelquery.tck.differential;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.lang.reflect.Method;
import java.time.Duration;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;

/** Includes fixture creation and cleanup in each scale's test budget. */
final class DifferentialTimeout implements InvocationInterceptor {
    private static final Duration MEDIUM = Duration.ofMinutes(20);

    private final Duration small;

    DifferentialTimeout() {
        this(120);
    }

    DifferentialTimeout(long smallSeconds) {
        small = Duration.ofSeconds(smallSeconds);
    }

    @Override
    public void interceptTestMethod(Invocation<Void> invocation, ReflectiveInvocationContext<Method> method,
            ExtensionContext context) {
        assertTimeoutPreemptively(small, invocation::proceed);
    }

    @Override
    public void interceptTestTemplateMethod(Invocation<Void> invocation, ReflectiveInvocationContext<Method> method,
            ExtensionContext context) {
        var timeout = method.getArguments().contains(GeneratedFixture.Scale.M) ? MEDIUM : small;
        assertTimeoutPreemptively(timeout, invocation::proceed);
    }
}
