package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.tck.differential.DifferentialContractTest.assertFaultDetected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.MqCode;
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
class KeyGroupDifferentialTest {
    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void ac_qa_06_exe_25_key_groups_match_catch_all_reads(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        try (var fixture = GeneratedFixture.of(target, seed, scale);
                var catalogue = new KeyGroupCatalogue(fixture); var children = new GroupedChildCatalogue(fixture)) {
            var cases = new java.util.ArrayList<>(catalogue.cases());
            cases.addAll(children.cases());
            var report = new DifferentialRunner().run(fixture.context(), cases, seed);
            System.out.printf("KEY_GROUP %s Hibernate=%s cases=%d optimised=%d fallback=%d share=%.3f "
                            + "mismatches=%d timeMs=%d%n", fixture.context(), hibernate, report.cases(),
                    report.optimised(), report.fallback(), report.optimisedShare(), report.mismatches().size(),
                    report.elapsed().toMillis());
            report.requireEquivalent();
            assertThat(report.optimisedShare()).isGreaterThanOrEqualTo(0.60);
        }
    }

    @Test
    void ac_qa_07_exe_25_group_edge_tie_fault_is_detected_and_reproduced() throws Exception {
        for (long seed : GeneratedFixture.PR_SEEDS) {
            try (var fixture = GeneratedFixture.of(seed, GeneratedFixture.Scale.S);
                    var catalogue = new KeyGroupCatalogue(fixture)) {
                var report = new DifferentialRunner().run(fixture.context(), catalogue.plantedFault(), seed);
                assertFaultDetected(report, fixture);
                var mismatch = report.mismatches().get(0);
                assertThat(mismatch.reproduced()).isEqualTo(3);
                assertThat(mismatch.differences()).anyMatch(d -> d.field().equals("value byKeys"));
                System.out.printf("KEY_GROUP FAULT %s removedId=8 reruns=%d fields=%s%n", fixture.context(),
                        mismatch.reproduced(), mismatch.differences().stream().map(d -> d.field()).toList());
            }
        }
    }

    @Test
    void ac_exe_25_round_oracle_rejects_merged_misbound_and_reordered_statements() {
        var binding = new KeyGroupCatalogue.Binding(KeyGroupCatalogue.Ending.GROUP,
                java.util.List.of(1L, 9L, 17L), false, false, false);
        var expected = KeyGroupCatalogue.expectedRounds(binding, KeyGroupCatalogue.Leg.GROUPED, 64, 181);
        var separate = java.util.List.of(statement(1, 1L), statement(9, 9L), statement(17, 17L));
        assertThat(KeyGroupCatalogue.checkRounds(separate, expected)).isFalse();
        var merged = java.util.List.of(statement(1, 1L, 9L, 17L));
        assertThat(merged.stream().anyMatch(round -> round.lowerBound() != 0)).isTrue();
        assertThatThrownBy(() -> KeyGroupCatalogue.checkRounds(merged, expected))
                .isInstanceOf(AssertionError.class).hasMessageContaining("key rounds:");
        assertThatThrownBy(() -> KeyGroupCatalogue.checkRounds(java.util.List.of(
                statement(1, 1L), statement(1, 9L), statement(17, 17L)), expected))
                .isInstanceOf(AssertionError.class).hasMessageContaining("key rounds:");
        assertThatThrownBy(() -> KeyGroupCatalogue.checkRounds(java.util.List.of(
                statement(9, 9L), statement(1, 1L), statement(17, 17L)), expected))
                .isInstanceOf(AssertionError.class).hasMessageContaining("key rounds:");
        var chunks = KeyGroupCatalogue.expectedRounds(binding, KeyGroupCatalogue.Leg.REFERENCE, 2, 181);
        assertThat(KeyGroupCatalogue.checkRounds(java.util.List.of(statement(0, 1L, 9L), statement(0, 17L)),
                chunks)).isTrue();
        assertThatThrownBy(() -> KeyGroupCatalogue.checkRounds(merged, chunks))
                .isInstanceOf(AssertionError.class).hasMessageContaining("key rounds:");
        assertThatThrownBy(() -> KeyGroupCatalogue.checkRounds(java.util.List.of(
                statement(0, 1L, 9L), statement(0, 9L)), chunks))
                .isInstanceOf(AssertionError.class).hasMessageContaining("key rounds:");
        System.out.println("KEY_GROUP ROUND_ORACLES merged/binding/order/chunks/keys rejected");
    }

    private static KeyGroupCatalogue.Statement statement(long from, Long... keys) {
        var parameters = new java.util.LinkedHashMap<Integer, Object>();
        parameters.put(1, from);
        for (int index = 0; index < keys.length; index++) parameters.put(index + 2, keys[index]);
        String marks = java.util.Collections.nCopies(keys.length, "?").stream()
                .collect(java.util.stream.Collectors.joining(","));
        return new KeyGroupCatalogue.Statement("select o.id from diff_order o where o.id>=? and o.id in ("
                + marks + ")", parameters);
    }

    @Test
    void ac_exe_25_second_call_fallback_is_not_masked_by_the_first_call() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var catalogue = new GroupedChildCatalogue(fixture)) {
            assertThatThrownBy(catalogue::secondCallFallback).isInstanceOf(AssertionError.class)
                    .hasMessageContaining("child dispatch call 2: expectedGrouped=true");
            System.out.println("KEY_GROUP SECOND_CALL_FALLBACK rejected on call 2");
        }
    }

    @Test
    void ac_fch_21_verify_missing_refuses_a_to_many_foreign_key() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var catalogue = new GroupedChildCatalogue(fixture)) {
            assertThatThrownBy(catalogue::verifyMissingToMany)
                    .isInstanceOfSatisfying(com.rey.modelquery.core.ModelQueryDefinitionException.class,
                            failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1708));
        }
    }

    @Test
    void ac_exe_25_warning_oracle_rejects_missing_spurious_and_duplicate_warnings() {
        try (var warnings = new KeyGroupWarnings()) {
            warnings.expect(0);
            assertThatThrownBy(() -> warnings.expect(1)).isInstanceOf(AssertionError.class);
            var logger = java.util.logging.Logger.getLogger("com.rey.modelquery.jpa.DefaultModelQueryExecutor");
            logger.warning("MQ2608: planted diagnostic");
            warnings.expect(1);
            assertThatThrownBy(() -> warnings.expect(0)).isInstanceOf(AssertionError.class);
            logger.warning("MQ2608: planted duplicate diagnostic");
            assertThatThrownBy(() -> warnings.expect(1)).isInstanceOf(AssertionError.class);
        }
    }

    @Test
    void ac_exe_25_outside_group_warns_only_on_the_grouped_reread() throws Exception {
        try (var fixture = GeneratedFixture.of(29, GeneratedFixture.Scale.S);
                var catalogue = new KeyGroupCatalogue(fixture)) {
            var grouped = catalogue.outside(KeyGroupCatalogue.Leg.GROUPED).snapshot();
            var reference = catalogue.outside(KeyGroupCatalogue.Leg.REFERENCE).snapshot();
            var plain = catalogue.outside(KeyGroupCatalogue.Leg.PLAIN).snapshot();
            assertThat(grouped.values()).isEqualTo(reference.values()).isEqualTo(plain.values());
            assertThat(grouped.warnings()).containsExactly(MqCode.MQ2608.code());
            assertThat(reference.warnings()).isEmpty();
            assertThat(plain.warnings()).isEmpty();
            System.out.printf("KEY_GROUP WARNING grouped=%s reference=%s plain=%s%n", grouped.warnings(),
                    reference.warnings(), plain.warnings());
        }
    }
}
