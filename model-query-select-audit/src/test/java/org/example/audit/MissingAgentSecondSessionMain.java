package org.example.audit;

import org.junit.platform.launcher.core.LauncherFactory;

/** Opens a second launcher session after the first failed for a missing agent; it must fail too. */
public final class MissingAgentSecondSessionMain {
    private MissingAgentSecondSessionMain() {}

    public static void main(String[] args) {
        try (var first = LauncherFactory.openSession()) {
            throw new AssertionError("missing agent did not fail the first launcher session");
        } catch (RuntimeException expected) {
            System.out.println("first session refused");
        }
        try (var second = LauncherFactory.openSession()) {
            throw new AssertionError("second launcher session opened unaudited after the first was refused");
        }
    }
}
