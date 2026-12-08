package com.rey.modelquery.tck.differential;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** N independently constructed paths, all compared to a cold reference; no statement-count comparison. */
final class DifferentialRunner {
    enum Expected { OPTIMISED, FALLBACK, REFUSAL }
    record Result(DifferentialObservation.Snapshot snapshot, List<Boolean> fallbacks) {}
    @FunctionalInterface interface Run {
        Result run() throws Exception;
    }
    record Path(String name, Expected expected, Class<? extends Throwable> expectedFailure, Run run) {
        Path(String name, Expected expected, Run run) {
            this(name, expected, null, run);
        }
    }
    record Case(String definition, String binding, Path reference, List<Path> paths) {
        Case {
            if (paths.isEmpty()) {
                throw new IllegalArgumentException(definition + ": no candidate path");
            }
        }
    }
    record Difference(String path, String field, Object referenceValue, Object candidateValue) {}
    record Mismatch(String context, String definition, String binding, String path,
            List<Difference> differences, int reproduced) {}
    record Report(int cases, int optimised, int fallback, List<Mismatch> mismatches, Duration elapsed) {
        void requireEquivalent() {
            if (!mismatches.isEmpty()) {
                var mismatch = mismatches.get(0);
                throw new AssertionError(mismatch.context() + " definition=" + mismatch.definition()
                        + " binding=" + mismatch.binding() + " path=" + mismatch.path()
                        + " differences=" + mismatch.differences());
            }
        }

        double optimisedShare() {
            return cases == 0 ? 0 : (double) optimised / cases;
        }
    }

    Report run(String context, List<Case> cases, long seed) throws Exception {
        if (cases.isEmpty() || cases.size() > 400) {
            throw new IllegalArgumentException(context + ": catalogue size must be 1..400, got " + cases.size());
        }
        long start = System.nanoTime();
        int count = 0;
        int optimised = 0;
        int fallback = 0;
        var mismatches = new ArrayList<Mismatch>();
        for (int index = 0; index < cases.size(); index++) {
            Case test = cases.get(index);
            for (Path path : test.paths()) {
                boolean referenceFirst = ((seed + index) & 1) == 0;
                String caseContext = context + " definition=" + test.definition() + " binding=" + test.binding();
                var differences = compare(test.reference(), path, referenceFirst, caseContext);
                count++;
                optimised += path.expected() == Expected.OPTIMISED ? 1 : 0;
                fallback += path.expected() == Expected.FALLBACK ? 1 : 0;
                if (!differences.isEmpty()) {
                    int reproduced = 0;
                    for (int rerun = 0; rerun < 3; rerun++) {
                        var repeated = compare(test.reference(), path, (rerun & 1) == 0, caseContext);
                        if (!repeated.equals(differences)) {
                            throw new AssertionError(caseContext + ": mismatch not reproduced: "
                                    + differences + " versus " + repeated);
                        }
                        reproduced++;
                    }
                    mismatches.add(new Mismatch(context, test.definition(), test.binding(), path.name(),
                            differences, reproduced));
                    return new Report(count, optimised, fallback, List.copyOf(mismatches),
                            Duration.ofNanos(System.nanoTime() - start));
                }
            }
        }
        return new Report(count, optimised, fallback, List.copyOf(mismatches),
                Duration.ofNanos(System.nanoTime() - start));
    }

    private List<Difference> compare(Path reference, Path path, boolean referenceFirst, String context)
            throws Exception {
        Result baseline;
        Result candidate;
        if (referenceFirst) {
            baseline = reference.run().run();
            candidate = path.run().run();
        } else {
            candidate = path.run().run();
            baseline = reference.run().run();
        }
        var differences = new ArrayList<Difference>();
        checkPath(reference, baseline, differences, context);
        checkPath(path, candidate, differences, context);
        var left = baseline.snapshot();
        var right = candidate.snapshot();
        var names = new java.util.TreeSet<>(left.values().keySet());
        names.addAll(right.values().keySet());
        for (String name : names) {
            if (!Objects.equals(left.values().get(name), right.values().get(name))) {
                differences.add(new Difference(path.name(), "value " + name,
                        left.values().get(name), right.values().get(name)));
            }
        }
        if (!Objects.equals(left.failure(), right.failure())) {
            differences.add(new Difference(path.name(), "failure type/code/state/statement phase",
                    left.failure(), right.failure()));
        }
        if (!left.warnings().equals(right.warnings())) {
            differences.add(new Difference(path.name(), "warn-once diagnostics", left.warnings(), right.warnings()));
        }
        return List.copyOf(differences);
    }

    private void checkPath(Path path, Result result, List<Difference> differences, String context) {
        for (var violation : result.snapshot().violations()) {
            differences.add(new Difference(path.name(), violation.field(), violation.bound(), violation.actual()));
        }
        if (result.snapshot().failure() == null && result.snapshot().values().isEmpty()) {
            throw new AssertionError(context + " path=" + path.name()
                    + ": harness defect: no observations recorded for successful execution");
        }
        String failureType = result.snapshot().failure() == null ? null : result.snapshot().failure().type();
        if (!Objects.equals(failureType, path.expectedFailure() == null ? null : path.expectedFailure().getName())) {
            differences.add(new Difference(path.name(), "success/failure",
                    path.expectedFailure() == null ? null : path.expectedFailure().getName(),
                    result.snapshot().failure()));
        }
        if (path.expected() == Expected.REFUSAL) {
            if (result.snapshot().failure() == null || result.snapshot().failure().afterStatement()) {
                differences.add(new Difference(path.name(), "refusal phase", "before SQL",
                        result.snapshot().failure()));
            }
        } else if (result.fallbacks().isEmpty() || result.fallbacks().stream()
                .anyMatch(fallback -> fallback != (path.expected() == Expected.FALLBACK))) {
            differences.add(new Difference(path.name(), "execution path", path.expected(), result.fallbacks()));
        }
    }
}
