package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.tck.differential.DifferentialContractTest.assertFaultDetected;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.tck.harness.TckTarget;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@ExtendWith(DifferentialTimeout.class)
class MappingDifferentialTest {
    @Test
    void ac_col_53_ac_fch_50_postgresql_streaming_requires_a_transaction() {
        var outside = new MappingCatalogue.Binding(MappingCatalogue.Shape.ALL, 7, 0, false, false, true);
        var inside = new MappingCatalogue.Binding(MappingCatalogue.Shape.ALL, 7, 0, true, false, true);
        var noRelations = new MappingCatalogue.Binding(MappingCatalogue.Shape.ALL, 7, 0, false, false, false);
        assertThat(MappingCatalogue.expectedFailure(TckTarget.postgresql("17"), outside))
                .isEqualTo(ModelQueryExecutionException.class);
        assertThat(MappingCatalogue.expectedFailure(TckTarget.postgresql("17"), inside)).isNull();
        assertThat(MappingCatalogue.expectedFailure(TckTarget.postgresql("17"), noRelations)).isNull();
        assertThat(MappingCatalogue.expectedFailure(TckTarget.h2(), outside)).isNull();
        assertThat(MappingCatalogue.expectedFailure(TckTarget.mysql("8.4"), outside)).isNull();
    }

    @Test
    void ac_qa_07_shifted_direct_tuple_slot_is_detected_and_reproduced() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var catalogue = new MappingCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.plantedFault(), 29);
            assertFaultDetected(report, fixture);
            var mismatch = report.mismatches().get(0);
            assertThat(mismatch.reproduced()).isEqualTo(3);
            assertThat(mismatch.differences()).anyMatch(difference -> difference.field().equals("value page")
                    && difference.referenceValue() != null && difference.candidateValue() != null);
            assertThat(mismatch.differences()).noneMatch(difference -> difference.field().equals("execution path")
                    || difference.field().equals("success/failure"));
            System.out.printf("MAPPING FAULT %s reruns=%d differences=%s%n", fixture.context(),
                    mismatch.reproduced(), mismatch.differences());
        }
    }

    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void ac_qa_06_col_53_ac_fch_50_mapping_matches_retained_rows(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        try (var fixture = GeneratedFixture.of(target, seed, scale);
                var catalogue = new MappingCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.cases(), seed);
            System.out.printf("MAPPING %s Hibernate=%s cases=%d optimised=%d fallback=%d share=%.3f "
                            + "mismatches=%d timeMs=%d loadMs=%d%n", fixture.context(), hibernate,
                    report.cases(), report.optimised(), report.fallback(), report.optimisedShare(),
                    report.mismatches().size(), report.elapsed().toMillis(), fixture.loadTime().toMillis());
            report.requireEquivalent();
            assertThat(report.optimisedShare()).as(fixture.context()).isGreaterThanOrEqualTo(0.60);
        }
    }
}
