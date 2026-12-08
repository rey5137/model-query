package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.tck.differential.DifferentialContractTest.assertFaultDetected;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.tck.harness.TckTarget;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.hibernate.Version;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

@Tag("differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
class InlineCountDifferentialTest {
    @RegisterExtension
    static final DifferentialTimeout TIMEOUT = new DifferentialTimeout(600);

    private static final List<Long> REGRESSION_SEEDS = List.of();

    static List<Long> seeds(String configured) {
        if (configured == null) {
            return Stream.concat(GeneratedFixture.PR_SEEDS.stream(), REGRESSION_SEEDS.stream()).toList();
        }
        return Arrays.stream(configured.split(",", -1)).map(String::trim).map(Long::parseLong).distinct().toList();
    }

    static Stream<Arguments> matrix() {
        var targets = vendors(targets(Boolean.getBoolean("tck.differential.h2Only"), TckTarget.selected(),
                System.getProperty("tck.differential.target")), System.getProperty("tck.differential.vendors"));
        var seeds = seeds(System.getProperty("tck.differential.seeds"));
        return targets.stream().flatMap(target -> seeds.stream().flatMap(seed -> {
            var rows = new ArrayList<Arguments>();
            rows.add(Arguments.of(target, Version.getVersionString(), seed, GeneratedFixture.Scale.S));
            if (Boolean.getBoolean("tck.differential.medium") && seed.equals(seeds.get(0))) {
                rows.add(Arguments.of(target, Version.getVersionString(), seed, GeneratedFixture.Scale.M));
            }
            return rows.stream();
        }));
    }

    /**
     * {@code targets} narrowed to the comma-separated display names in {@code vendors} (the CI PR seeds run H2 and
     * PostgreSQL 17 only; MySQL runs in the full matrix); all of them when {@code vendors} is unset.
     */
    static List<TckTarget> vendors(List<TckTarget> targets, String vendors) {
        if (vendors == null || vendors.isBlank()) return targets;
        var names = java.util.Arrays.stream(vendors.split(",")).map(String::trim).toList();
        var kept = targets.stream().filter(item -> names.contains(item.displayName())).toList();
        if (kept.size() != names.size()) {
            throw new IllegalArgumentException("unknown differential vendors " + names + " among " + targets);
        }
        return kept;
    }

    static List<TckTarget> targets(boolean h2Only, List<TckTarget> selected, String target) {
        var available = h2Only ? List.of(TckTarget.h2()) : selected;
        if (target == null) return available;
        var matches = available.stream().filter(item -> item.displayName().equals(target)).toList();
        if (matches.isEmpty()) throw new IllegalArgumentException("no selected differential target: " + target);
        return matches;
    }

    @Test
    void ac_qa_06_pinned_and_explicit_seeds_are_reproducible() {
        assertThat(seeds(null)).startsWith(29L, 177L, 266L);
        assertThat(seeds("93, -4, 93")).containsExactly(93L, -4L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> seeds("93,"))
                .isInstanceOf(NumberFormatException.class);
    }

    @Test
    void ac_qa_06_postgresql_relation_stream_without_transaction_is_a_declared_failure() {
        var outside = new InlineCountCatalogue.Binding(InlineCountCatalogue.Shape.PLAIN, 7, 0, false,
                InlineCountCatalogue.Operation.RELATIONS, 0);
        var inside = new InlineCountCatalogue.Binding(InlineCountCatalogue.Shape.PLAIN, 7, 0, true,
                InlineCountCatalogue.Operation.RELATIONS, 0);
        var page = new InlineCountCatalogue.Binding(InlineCountCatalogue.Shape.PLAIN, 7, 0, false,
                InlineCountCatalogue.Operation.PAGE, 0);
        assertThat(InlineCountCatalogue.expectsStreamingFailure(TckTarget.postgresql("17"), outside)).isTrue();
        assertThat(InlineCountCatalogue.expectsStreamingFailure(TckTarget.postgresql("17"), inside)).isFalse();
        assertThat(InlineCountCatalogue.expectsStreamingFailure(TckTarget.postgresql("17"), page)).isFalse();
        assertThat(InlineCountCatalogue.expectsStreamingFailure(TckTarget.h2(), outside)).isFalse();
        assertThat(InlineCountCatalogue.expectsStreamingFailure(TckTarget.mysql("8.4"), outside)).isFalse();
    }

    @Test
    void ac_qa_06_matrix_uses_all_selected_targets_unless_h2_only_is_requested() {
        var selected = TckTarget.fullMatrixTargets();
        assertThat(targets(false, selected, null)).containsExactlyElementsOf(selected);
        assertThat(targets(true, selected, null)).containsExactly(TckTarget.h2());
        assertThat(targets(false, selected, "MySQL 8.0.31")).containsExactly(TckTarget.mysql("8.0.31"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> targets(false, selected, "missing"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no selected differential target");
    }

    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("matrix")
    void ac_qa_06_exe_18_inline_count_matches_cold_count(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        try (var fixture = GeneratedFixture.of(target, seed, scale);
                var catalogue = new InlineCountCatalogue(fixture)) {
            var report = new DifferentialRunner().run(fixture.context(),
                    catalogue.cases(InlineCountCatalogue.Fault.NONE), seed);
            System.out.printf("INLINE %s Hibernate=%s cases=%d optimised=%d fallback=%d share=%.3f "
                            + "mismatches=%d timeMs=%d loadMs=%d%n", fixture.context(), hibernate,
                    report.cases(), report.optimised(), report.fallback(), report.optimisedShare(),
                    report.mismatches().size(), report.elapsed().toMillis(), fixture.loadTime().toMillis());
            report.requireEquivalent();
            assertThat(report.optimisedShare()).as(fixture.context()).isGreaterThanOrEqualTo(0.60);
        }
    }

    @Test
    void ac_qa_07_exe_18_planted_total_fault_is_detected_within_pr_seeds() throws Exception {
        boolean detected = false;
        for (long seed : GeneratedFixture.PR_SEEDS) {
            try (var fixture = GeneratedFixture.of(seed, GeneratedFixture.Scale.S);
                    var catalogue = new InlineCountCatalogue(fixture)) {
                var report = new DifferentialRunner().run(fixture.context(),
                        catalogue.cases(InlineCountCatalogue.Fault.TOTAL_PLUS_ONE), seed);
                if (!report.mismatches().isEmpty()) {
                    assertFaultDetected(report, fixture);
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
    void ac_qa_07_exe_18_planted_wrong_page_has_next_is_detected_within_pr_seeds(int page) throws Exception {
        boolean detected = false;
        for (long seed : GeneratedFixture.PR_SEEDS) {
            try (var fixture = GeneratedFixture.of(seed, GeneratedFixture.Scale.S);
                    var catalogue = new InlineCountCatalogue(fixture)) {
                var report = new DifferentialRunner().run(fixture.context(),
                        List.of(catalogue.wrongPageCase(page)), seed);
                if (!report.mismatches().isEmpty()) {
                    assertFaultDetected(report, fixture);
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
