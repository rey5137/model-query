package com.rey.modelquery.tck.differential;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

final class DifferentialSeeds {
    private static final List<Long> REGRESSION_SEEDS = List.of();

    private DifferentialSeeds() {}

    static String configured() {
        return System.getProperty("tck.differential.seeds");
    }

    static List<Long> forFixture(String configured, String single) {
        return configured == null && single != null ? List.of(Long.parseLong(single)) : parse(configured);
    }

    static List<Long> parse(String configured) {
        if (configured == null) {
            return Stream.concat(GeneratedFixture.PR_SEEDS.stream(), REGRESSION_SEEDS.stream()).toList();
        }
        return Arrays.stream(configured.split(",", -1)).map(String::trim).map(Long::parseLong).distinct().toList();
    }
}
