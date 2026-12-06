package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.tck.harness.TckTarget;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("Differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@Timeout(120)
class PrimaryKeyFirstDifferentialTest {
    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void ac_pag_09_keys_first_matches_offset_pages_and_export(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        try (var fixture = GeneratedFixture.of(target, seed, scale);
                var catalogue = new PrimaryKeyFirstCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.cases(), seed);
            System.out.printf("PRIMARY_KEY_FIRST %s Hibernate=%s cases=%d optimised=%d fallback=%d share=%.3f "
                            + "mismatches=%d timeMs=%d%n", fixture.context(), hibernate, report.cases(),
                    report.optimised(), report.fallback(), report.optimisedShare(), report.mismatches().size(),
                    report.elapsed().toMillis());
            assertThat(report.mismatches()).as(fixture.context()).isEmpty();
            assertThat(report.optimisedShare()).isGreaterThanOrEqualTo(0.60);
        }
    }

    @Test
    void ac_pag_09_truncated_clamp_batch_is_detected_and_reproduced() throws Exception {
        for (long seed : GeneratedFixture.PR_SEEDS) {
            try (var fixture = GeneratedFixture.of(seed, GeneratedFixture.Scale.S);
                    var catalogue = new PrimaryKeyFirstCatalogue(fixture)) {
                var report = new DifferentialRunner().run(fixture.context(), catalogue.plantedFault(), seed);
                assertThat(report.mismatches()).hasSize(1);
                var mismatch = report.mismatches().get(0);
                assertThat(mismatch.reproduced()).isEqualTo(3);
                assertThat(mismatch.differences()).anyMatch(d -> d.field().equals("value rows 8"));
                System.out.printf("PRIMARY_KEY_FIRST FAULT %s removedId=12 clamp=4 reruns=%d fields=%s%n",
                        fixture.context(), mismatch.reproduced(),
                        mismatch.differences().stream().map(d -> d.field()).toList());
            }
        }
    }
}
