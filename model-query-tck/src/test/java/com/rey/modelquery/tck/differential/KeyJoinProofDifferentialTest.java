package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.KeyJoinDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@ExtendWith(DifferentialTimeout.class)
class KeyJoinProofDifferentialTest {
    private static final long SEED = 29L;

    static Stream<Arguments> matrix() {
        var selected = InlineCountDifferentialTest.targets(
                Boolean.getBoolean("tck.differential.h2Only"), TckTarget.selected(),
                System.getProperty("tck.differential.target"));
        var seeds = DifferentialSeeds.parse(DifferentialSeeds.configured());
        return InlineCountDifferentialTest.vendors(selected, System.getProperty("tck.differential.vendors")).stream()
                .flatMap(target -> seeds.stream().map(seed -> Arguments.of(target, seed)));
    }

    @ParameterizedTest(name = "{0} seed={1}")
    @MethodSource("matrix")
    void proof_matches_runtime_checks_across_read_shapes(TckTarget target, long seed) throws Exception {
        try (var scratch = DifferentialDatabases.open(target);
                var catalogue = new KeyJoinCatalogue(scratch.database(), seed)) {
            var report = new DifferentialRunner().run(target.displayName() + " seed=" + seed, catalogue.cases(), seed);
            report.requireEquivalent();
            if (KeyJoinDatabases.servesProof(target)) {
                assertThat(report.optimised()).isPositive();
            }
            assertThat(report.fallback()).isPositive();
        }
    }

    @Test
    void dropping_an_unproved_key_check_is_detected() throws Exception {
        var target = TckTarget.h2();
        try (var scratch = DifferentialDatabases.open(target);
                var catalogue = new KeyJoinCatalogue(scratch.database(), SEED)) {
            var report = new DifferentialRunner().run(target.displayName(), catalogue.plantedFault(), SEED);
            assertThat(report.mismatches()).singleElement().satisfies(mismatch -> {
                assertThat(mismatch.reproduced()).isPositive();
                assertThat(mismatch.differences()).extracting(DifferentialRunner.Difference::field)
                        .contains("failure type/code/state/statement phase");
            });
        }
    }
}
