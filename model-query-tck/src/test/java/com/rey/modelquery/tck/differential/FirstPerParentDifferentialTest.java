package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.tck.differential.FirstPerParentCatalogue.Fault;
import com.rey.modelquery.tck.harness.TckTarget;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

@Isolated("changes the JVM default time zone")
@Tag("differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@ExtendWith(DifferentialTimeout.class)
class FirstPerParentDifferentialTest {
    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void ac_fch_62_ranked_children_matches_per_parent(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        try (var zone = new KathmanduZone();
                var fixture = GeneratedFixture.of(target, seed, scale);
                var catalogue = new FirstPerParentCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.cases(), seed);
            System.out.printf("FIRST_PER_PARENT %s Hibernate=%s cases=%d optimised=%d fallback=%d timeMs=%d%n",
                    fixture.context(), hibernate, report.cases(), report.optimised(), report.fallback(),
                    report.elapsed().toMillis());
            report.requireEquivalent();
            assertThat(report.optimised()).isEqualTo(catalogue.cases().size() - 3);
        }
    }

    @Test
    void ac_fch_62_detect_omit_key() throws Exception {
        detect(Fault.OMIT_KEY);
    }

    @Test
    void ac_fch_62_detect_omit_parent() throws Exception {
        detect(Fault.OMIT_PARENT);
    }

    @Test
    void ac_fch_62_detect_extra_rank() throws Exception {
        detect(Fault.EXTRA_RANK);
    }

    @Test
    void ac_fch_62_detect_number_pair() throws Exception {
        detect(Fault.NUMBER_PAIR);
    }

    @Test
    void ac_fch_62_detect_stale_keys() throws Exception {
        detect(Fault.STALE_KEYS);
    }

    private void detect(Fault fault) throws Exception {
        try (var zone = new KathmanduZone();
                var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var catalogue = new FirstPerParentCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(), catalogue.plantedFault(fault), 29);
            DifferentialContractTest.assertFaultDetected(report, fixture);
            var mismatch = report.mismatches().get(0);
            assertThat(mismatch.reproduced()).isEqualTo(3);
            String field = switch (fault) {
                case NUMBER_PAIR -> "value parents";
                case OMIT_KEY, EXTRA_RANK -> "failure type/code/state/statement phase";
                case OMIT_PARENT, STALE_KEYS -> "value orders";
            };
            assertThat(mismatch.differences()).anyMatch(d -> d.field().equals(field));
        }
    }
}
