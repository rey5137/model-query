package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.tck.harness.TckTarget;
import java.util.List;
import org.hibernate.Version;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("Differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@Timeout(120)
class ChildKeyDifferentialTest {
    private static final long PROVENANCE_SEED = 29L;
    private static final GeneratedFixture.Scale PROVENANCE_SCALE = GeneratedFixture.Scale.S;

    @Test
    void ac_fch_04_different_session_filter_exposes_provenance_bug() throws Exception {
        try (var fixture = GeneratedFixture.of(PROVENANCE_SEED, PROVENANCE_SCALE);
                var catalogue = new ChildKeyCatalogue(fixture)) {
            var binding = new ChildKeyCatalogue.Binding(ChildKeyCatalogue.Shape.ORDERS, List.of(27L), false);
            var report = new DifferentialRunner().run(fixture.context(),
                    List.of(catalogue.filterCase(binding, 0, 1)), PROVENANCE_SEED);
            var extra = List.of(4L, 91L, 108L, 160L, 168L, 178L, 180L, 208L).stream()
                    .map(order -> new ChildKeyCatalogue.Child(order, 27L)).toList();
            assertProvenanceMismatch(report, extra);
        }
    }

    @Test
    void ac_fch_04_hidden_carrier_key_is_compared_with_parent_join() throws Exception {
        try (var fixture = GeneratedFixture.of(PROVENANCE_SEED, PROVENANCE_SCALE);
                var catalogue = new ChildKeyCatalogue(fixture)) {
            var binding = new ChildKeyCatalogue.Binding(ChildKeyCatalogue.Shape.ORDERS, List.of(2L), false);
            var report = new DifferentialRunner().run(fixture.context(),
                    List.of(catalogue.provenanceCase(binding)), PROVENANCE_SEED);
            if (Version.getVersionString().startsWith("6.6.")) {
                assertProvenanceMismatch(report, List.of(new ChildKeyCatalogue.Child(3L, 2L)));
            } else {
                assertThat(report.mismatches()).isEmpty();
            }
        }
    }

    private static void assertProvenanceMismatch(DifferentialRunner.Report report,
            List<ChildKeyCatalogue.Child> extra) {
        assertThat(report.mismatches()).singleElement().satisfies(mismatch -> {
            assertThat(mismatch.reproduced()).isEqualTo(3);
            assertThat(mismatch.differences()).containsExactly(new DifferentialRunner.Difference(
                    "child foreign key", "value children", DifferentialObservation.exact(List.of()),
                    DifferentialObservation.exact(extra.stream().toList())));
        });
    }

    @Test
    void ac_fch_04_unexpected_parent_join_is_detected_with_unchanged_rows() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var catalogue = new ChildKeyCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.plantedUnexpectedJoin(), 29);
            assertThat(report.mismatches()).singleElement().satisfies(mismatch -> {
                assertThat(mismatch.reproduced()).isEqualTo(3);
                assertThat(mismatch.differences()).extracting(DifferentialRunner.Difference::field)
                        .containsExactly("execution path");
            });
        }
    }

    @Test
    void inverted_key_match_is_detected_and_reproduced() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var catalogue = new ChildKeyCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.plantedFault(), 29);
            assertThat(report.mismatches()).hasSize(1);
            var mismatch = report.mismatches().get(0);
            assertThat(mismatch.reproduced()).isEqualTo(3);
            assertThat(mismatch.differences()).anyMatch(difference -> difference.field().equals("value children"));
            System.out.printf("CHILD FAULT %s reruns=%d differences=%s%n", fixture.context(),
                    mismatch.reproduced(), mismatch.differences());
        }
    }

    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void child_key_matches_parent_join(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        try (var fixture = GeneratedFixture.of(target, seed, scale);
                var catalogue = new ChildKeyCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.cases(), seed);
            System.out.printf("CHILD %s Hibernate=%s cases=%d optimised=%d fallback=%d share=%.3f "
                            + "mismatches=%d timeMs=%d loadMs=%d%n", fixture.context(), hibernate,
                    report.cases(), report.optimised(), report.fallback(), report.optimisedShare(),
                    report.mismatches().size(), report.elapsed().toMillis(), fixture.loadTime().toMillis());
            assertThat(report.mismatches()).as(fixture.context()).isEmpty();
            assertThat(report.optimisedShare()).as(fixture.context()).isGreaterThanOrEqualTo(0.60);
        }
    }
}
