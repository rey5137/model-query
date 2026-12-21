package com.rey.modelquery.tck.benchmarks.startup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class StartupModelsChecks {
    @Test
    void ac_qa_12_buildsDistinctOrderedDefinitionsForEachPrefix() {
        assertThat(StartupModels.ENTITIES).hasSize(20).doesNotHaveDuplicates();
        for (int n : new int[] {10, 100, 500}) {
            var definitions = StartupModels.build(n);
            var identities = Collections.newSetFromMap(new IdentityHashMap<>());
            assertThat(definitions).hasSize(n);
            for (var definition : definitions) {
                assertThat(identities.add(definition)).isTrue();
                assertThat(definition.orderBy()).hasSize(1);
                assertThat(definition.fetch()).isPresent();
                assertThat(StartupModels.ROOTS.contains(definition.rootEntity())).isTrue();
            }
        }
        assertThatThrownBy(() -> StartupModels.build(20)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ac_qa_12_resolvesFixturePathsAndRejectsEarlyOrRepeatedBuilds() throws Exception {
        int before = StartupModels.builds();
        var boundaries = new ArrayList<Integer>();
        try (var workload = new StartupWorkload(10, true, () -> {
            boundaries.add(StartupModels.builds() - before);
            return 0L;
        })) {
            workload.open("jdbc:h2:mem:startupChecks");
            workload.pair();
            assertThat(boundaries).containsExactly(0, 0, 1, 1);
            assertThatThrownBy(workload::pair).isInstanceOf(IllegalStateException.class)
                    .hasMessage("Definitions built outside first pass");
        }
        var early = new StartupWorkload(10, true, () -> 0L);
        StartupModels.build(10);
        assertThatThrownBy(early::pair).isInstanceOf(IllegalStateException.class)
                .hasMessage("Definitions built outside first pass");
    }

    @Test
    void ac_qa_12_rejectsUnresolvedAndEmptyFixturePaths() {
        assertThatThrownBy(() -> StartupWorkload.checkPath(new Object(), 1))
                .isInstanceOf(IllegalStateException.class).hasCauseInstanceOf(NoSuchMethodException.class);
        var store = new LocatedBranch(1L, "Shop", Optional.empty());
        assertThatThrownBy(() -> StartupWorkload.checkPath(new SaleView2(1L, "Sale", Optional.of(store)), 2))
                .isInstanceOf(IllegalStateException.class).hasMessage("Missing seeded join");
        assertThatThrownBy(() -> StartupWorkload.checkPath(new SaleView3(1L, "Sale", List.of()), 3))
                .isInstanceOf(IllegalStateException.class).hasMessage("Missing seeded child");
    }

    @Test
    void ac_qa_12_rejectsWrongChildIdentityOrLabel() {
        for (var child : List.of(new Line(2L, "Item 2"), new Line(2L, "Item 1"), new Line(1L, "Item 2"))) {
            var row = new SaleView3(1L, "Sale", List.of(child));
            assertThatThrownBy(() -> StartupWorkload.checkPath(row, 3))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Mismatched seeded child");
        }
    }

    @Test
    void ac_qa_12_rejectsBuildAtWarmBoundary() throws Exception {
        var ticks = new java.util.concurrent.atomic.AtomicInteger();
        try (var workload = new StartupWorkload(10, true, () -> {
            if (ticks.incrementAndGet() == 3) {
                StartupModels.build(10);
            }
            return 0L;
        })) {
            workload.open("jdbc:h2:mem:startupWarmChecks");
            assertThatThrownBy(workload::pair).isInstanceOf(IllegalStateException.class)
                    .hasMessage("Definitions built outside first pass");
            assertThat(ticks.get()).isEqualTo(4);
        }
    }

    @Test
    void ac_qa_12_rejectsShortPagesAndWrongTotals() {
        assertThatThrownBy(() -> StartupWorkload.checkPage(9, 24, 0))
                .isInstanceOf(IllegalStateException.class).hasMessage("Incomplete startup page at slot 0");
        for (int slot : new int[] {0, 6, 7}) {
            assertThatThrownBy(() -> StartupWorkload.checkPage(10, slot == 0 ? 18 : 24, slot))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Incomplete startup page at slot " + slot);
        }
    }
}
