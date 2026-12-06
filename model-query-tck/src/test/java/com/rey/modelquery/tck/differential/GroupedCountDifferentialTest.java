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
class GroupedCountDifferentialTest {
    @Test
    void rows_instead_of_groups_fault_is_detected_and_reproduced() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var catalogue = new GroupedCountCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.plantedFault(), 29);
            assertThat(report.mismatches()).hasSize(1);
            var mismatch = report.mismatches().get(0);
            assertThat(mismatch.reproduced()).isEqualTo(3);
            assertThat(mismatch.differences()).anyMatch(difference -> difference.field().equals("value count")
                    && difference.referenceValue() != null && difference.candidateValue() != null);
            assertThat(mismatch.differences()).noneMatch(difference -> difference.field().equals("execution path")
                    || difference.field().equals("success/failure"));
            System.out.printf("GROUPED FAULT %s reruns=%d differences=%s%n", fixture.context(),
                    mismatch.reproduced(), mismatch.differences());
        }
    }

    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void ac_exe_03_group_count_matches_client_side(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        try (var fixture = GeneratedFixture.of(target, seed, scale);
                var catalogue = new GroupedCountCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.cases(), seed);
            System.out.printf("GROUPED %s Hibernate=%s cases=%d optimised=%d fallback=%d share=%.3f "
                            + "mismatches=%d timeMs=%d loadMs=%d%n", fixture.context(), hibernate,
                    report.cases(), report.optimised(), report.fallback(), report.optimisedShare(),
                    report.mismatches().size(), report.elapsed().toMillis(), fixture.loadTime().toMillis());
            assertThat(report.mismatches()).as(fixture.context()).isEmpty();
            assertThat(report.optimisedShare()).as(fixture.context()).isGreaterThanOrEqualTo(0.60);
        }
    }
}
