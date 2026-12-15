package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.tck.differential.DifferentialContractTest.assertFaultDetected;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.tck.differential.CorrelatedChildCatalogue.Fault;
import com.rey.modelquery.tck.harness.TckTarget;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** RFC 0032 Part E: correlated children's two-root rounds against the per-parent reference (R-FCH-25). */
@Isolated("changes the JVM default time zone")
@Tag("differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@ExtendWith(DifferentialTimeout.class)
class CorrelatedChildDifferentialTest {
    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void ac_fch_53_correlated_child_matches_per_parent(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        try (var zone = new KathmanduZone();
                var fixture = GeneratedFixture.of(target, seed, scale);
                var catalogue = new CorrelatedChildCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.cases(), seed);
            System.out.printf("CORRELATED_CHILD %s Hibernate=%s cases=%d optimised=%d fallback=%d timeMs=%d%n",
                    fixture.context(), hibernate, report.cases(), report.optimised(), report.fallback(),
                    report.elapsed().toMillis());
            report.requireEquivalent();
            assertThat(report.optimised()).isEqualTo(CorrelatedChildCatalogue.Shape.values().length);
        }
    }

    @Test
    void ac_qa_07_no_per_parent_dedupe() throws Exception {
        detect(Fault.NO_DEDUPE);
    }

    @Test
    void ac_qa_07_missing_range_conjunct() throws Exception {
        detect(Fault.DROP_CONJUNCT);
    }

    @Test
    void ac_qa_07_round_uses_model_key() throws Exception {
        detect(Fault.MODEL_KEY);
    }

    @Test
    void ac_qa_07_self_lift_on_child_root() throws Exception {
        detect(Fault.CHILD_ROOT);
    }

    @Test
    void ac_qa_07_inner_lift_loses_missing_store() throws Exception {
        detect(Fault.INNER_JOIN);
    }

    private void detect(Fault fault) throws Exception {
        try (var zone = new KathmanduZone();
                var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var catalogue = new CorrelatedChildCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.plantedFault(fault), 29);
            assertFaultDetected(report, fixture);
            var mismatch = report.mismatches().get(0);
            assertThat(mismatch.reproduced()).isEqualTo(3);
            assertThat(mismatch.differences()).anyMatch(d -> d.field().equals("value parents"));
        }
    }
}
