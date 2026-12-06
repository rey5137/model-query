package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.tck.harness.TckTarget;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.Stream;
import org.hibernate.Version;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("Differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@Timeout(120)
class InlineCountDifferentialTest {
    static List<Long> seeds() {
        String single = System.getProperty("tck.differential.seed");
        if (single != null) {
            return List.of(Long.parseLong(single));
        }
        int count = Integer.getInteger("tck.differential.seeds", 3);
        if (count < 1) {
            throw new IllegalArgumentException("tck.differential.seeds must be positive");
        }
        var seeds = new ArrayList<Long>();
        var random = new SplittableRandom(29);
        for (int i = 0; i < count; i++) {
            seeds.add(i < GeneratedFixture.PR_SEEDS.length ? GeneratedFixture.PR_SEEDS[i] : random.nextLong());
        }
        return List.copyOf(seeds);
    }

    static Stream<Arguments> matrix() {
        var targets = Boolean.getBoolean("tck.differential.allVendors")
                ? TckTarget.defaultTargets() : List.of(TckTarget.h2());
        return targets.stream().flatMap(target -> seeds().stream().flatMap(seed -> {
            var rows = new ArrayList<Arguments>();
            rows.add(Arguments.of(target, Version.getVersionString(), seed, GeneratedFixture.Scale.S));
            if (Boolean.getBoolean("tck.differential.medium") && seeds().indexOf(seed) < 3) {
                rows.add(Arguments.of(target, Version.getVersionString(), seed, GeneratedFixture.Scale.M));
            }
            return rows.stream();
        }));
    }

    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("matrix")
    void ac_exe_18_inline_count_matches_cold_count(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        try (var fixture = GeneratedFixture.of(target, seed, scale);
                var catalogue = new InlineCountCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(),
                    catalogue.cases(InlineCountCatalogue.Fault.NONE), seed);
            System.out.printf("INLINE %s Hibernate=%s cases=%d optimised=%d fallback=%d share=%.3f "
                            + "mismatches=%d timeMs=%d loadMs=%d%n", fixture.context(), hibernate,
                    report.cases(), report.optimised(), report.fallback(), report.optimisedShare(),
                    report.mismatches().size(), report.elapsed().toMillis(), fixture.loadTime().toMillis());
            assertThat(report.mismatches()).as(fixture.context()).isEmpty();
            assertThat(report.optimisedShare()).as(fixture.context()).isGreaterThanOrEqualTo(0.60);
        }
    }

    @Test
    void ac_exe_18_planted_total_fault_is_detected_within_pr_seeds() throws Exception {
        boolean detected = false;
        for (long seed : GeneratedFixture.PR_SEEDS) {
            try (var fixture = GeneratedFixture.of(seed, GeneratedFixture.Scale.S);
                    var catalogue = new InlineCountCatalogue(fixture)) {
                var report = new DifferentialRunner().run(fixture.context(),
                        catalogue.cases(InlineCountCatalogue.Fault.TOTAL_PLUS_ONE), seed);
                if (!report.mismatches().isEmpty()) {
                    var mismatch = report.mismatches().get(0);
                    assertThat(mismatch.reproduced()).as(fixture.context()).isEqualTo(3);
                    assertThat(mismatch.differences()).as(fixture.context())
                            .anyMatch(difference -> difference.field().endsWith(".total"));
                    System.out.printf("FAULT total-plus-one %s reruns=%d differences=%s%n",
                            fixture.context(), mismatch.reproduced(), mismatch.differences());
                    detected = true;
                    break;
                }
            }
        }
        assertThat(detected).as("total-plus-one seeds=29,177,266 scale=S").isTrue();
    }

    @ParameterizedTest(name = "wrong-page hasNext page={0}")
    @ValueSource(ints = {0, 1})
    void ac_exe_18_planted_wrong_page_has_next_is_detected_within_pr_seeds(int page) throws Exception {
        boolean detected = false;
        for (long seed : GeneratedFixture.PR_SEEDS) {
            try (var fixture = GeneratedFixture.of(seed, GeneratedFixture.Scale.S);
                    var catalogue = new InlineCountCatalogue(fixture)) {
                var report = new DifferentialRunner().run(fixture.context(),
                        List.of(catalogue.wrongPageCase(page)), seed);
                if (!report.mismatches().isEmpty()) {
                    assertThat(report.mismatches()).as(fixture.context()).hasSize(1);
                    var mismatch = report.mismatches().get(0);
                    assertThat(mismatch.reproduced()).as(fixture.context()).isEqualTo(3);
                    assertThat(mismatch.differences()).as(fixture.context())
                            .extracting(DifferentialRunner.Difference::field).containsExactly("value page.hasNext");
                    System.out.printf("FAULT wrong-page-hasNext %s page=%d reruns=%d differences=%s%n",
                            fixture.context(), page, mismatch.reproduced(), mismatch.differences());
                    detected = true;
                    break;
                }
            }
        }
        assertThat(detected).as("wrong-page-hasNext page=%d seeds=29,177,266 scale=S", page).isTrue();
    }
}
