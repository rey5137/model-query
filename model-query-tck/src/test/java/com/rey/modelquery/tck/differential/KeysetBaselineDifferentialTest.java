package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.KeysetSlice;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckTarget;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Single-path baselines: RFC 0030 can add its second implementation to these cases. */
@Tag("differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@ExtendWith(DifferentialTimeout.class)
class KeysetBaselineDifferentialTest {
    record Entry(Long id, Integer sort, BigDecimal amount) {}
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Order> ROOT =
            TableField.root(GeneratedEntities.Order.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Long> ID =
            ColumnField.of(Entry.class, ROOT, "id", Long.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Integer> SORT =
            ColumnField.of(Entry.class, ROOT, "sortKey", Integer.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, BigDecimal> AMOUNT =
            ColumnField.of(Entry.class, ROOT, "amount", BigDecimal.class);

    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void ac_pag_16_and_ac_pag_17_cross_leg_cursors_traverse_nulls_both_ways(TckTarget target, String hibernate,
            long seed, GeneratedFixture.Scale scale) throws Exception {
        long start = System.nanoTime();
        try (var fixture = GeneratedFixture.of(target, seed, scale)) {
            var observation = new DifferentialObservation();
            var source = DifferentialObservation.dataSource(JoinTestSupport.dataSource(fixture.database()),
                    () -> observation);
            try (observation; var factory = fixture.sessionFactory(source, Map.of());
                    var session = factory.openSession()) {
                var left = ModelQueryExecutor.create(session, GeneratedEntities.Order.class,
                        ModelQueryConfig.defaults());
                var right = DifferentialHooks.reference(left, DifferentialHooks.Reference.PRIMARY_KEY_FIRST);
                int cases = 0;
                for (int bits = 0; bits < 16; bits++) {
                    var query = definition(bits, 0);
                    observation.bounds(239, 0);
                    var expected = left.list(query, Limit.unlimited());
                    var nulls = new HashSet<Integer>();
                    expected.forEach(row -> nulls.add((row.sort() == null ? 1 : 0) + (row.amount() == null ? 2 : 0)));
                    assertThat(nulls).as("NULL combinations").containsExactlyInAnyOrder(0, 1, 2, 3);
                    observation.bounds(18, 0);
                    var forward = new ArrayList<Entry>();
                    KeysetSpec next = KeysetSpec.first(17);
                    KeysetSlice<Entry> last = null;
                    for (int page = 0; page < 20; page++) {
                        var issuer = page % 2 == 0 ? left : right;
                        var receiver = page % 2 == 0 ? right : left;
                        last = issuer.page(query, next);
                        samePage(last, receiver.page(query, next));
                        forward.addAll(last.content());
                        if (!last.hasNext()) break;
                        next = KeysetSpec.after(last.nextCursor().orElseThrow(), 17);
                    }
                    assertThat(last).isNotNull();
                    assertThat(last.hasNext()).as("bounded forward traversal").isFalse();
                    assertThat(forward).isEqualTo(expected);
                    var backward = new ArrayList<>(last.content());
                    for (int page = 0; last.hasPrevious() && page < 20; page++) {
                        var before = KeysetSpec.before(last.previousCursor().orElseThrow(), 17);
                        var issuer = page % 2 == 0 ? right : left;
                        var receiver = page % 2 == 0 ? left : right;
                        last = issuer.page(query, before);
                        samePage(last, receiver.page(query, before));
                        backward.addAll(0, last.content());
                    }
                    assertThat(last.hasPrevious()).as("bounded backward traversal").isFalse();
                    assertThat(backward).isEqualTo(expected);
                    cases++;
                }
                for (int defaults = 1; defaults < 4; defaults++) {
                    for (int bits = 0; bits < 16; bits++) {
                        if ((defaults & 1) != 0 && (bits & 4) != 0) continue;
                        if ((defaults & 2) != 0 && (bits & 8) != 0) continue;
                        var query = definition(bits, defaults);
                        int leftPage = refusedPage(left, query);
                        int rightPage = refusedPage(right, query);
                        assertThat(rightPage).as("MQ2202 page").isEqualTo(leftPage);
                        cases++;
                    }
                }
                assertThat(observation.snapshot().violations()).isEmpty();
                System.out.printf("KEYSET_BASELINE %s Hibernate=%s cases=%d singlePath=%d optimised=0 "
                                + "mismatches=0 timeMs=%d%n", fixture.context(), hibernate, cases, cases,
                        (System.nanoTime() - start) / 1_000_000);
            }
        }
    }

    @ParameterizedTest(name = "negative control: {0}")
    @MethodSource("corruptPages")
    void ac_pag_17_page_oracle_rejects_changed_rows_and_navigation(String control, Runnable faultyInput) {
        assertThatThrownBy(faultyInput::run).as(control).isInstanceOf(AssertionError.class);
        System.out.println("KEYSET NEGATIVE_CONTROL rejected " + control);
    }

    static Stream<Arguments> corruptPages() {
        var entry = new Entry(1L, null, null);
        var page = KeysetSlice.of(List.of(entry), 1, Optional.<String>empty(), Optional.of("next"));
        var wrongRows = KeysetSlice.of(List.of(new Entry(2L, null, null)), 1,
                Optional.<String>empty(), Optional.of("next"));
        var wrongNext = KeysetSlice.of(List.of(entry), 1, Optional.<String>empty(), Optional.<String>empty());
        var wrongPrevious = KeysetSlice.of(List.of(entry), 1, Optional.of("previous"), Optional.of("next"));
        return Stream.of(
                Arguments.of("changed rows", (Runnable) () -> samePage(page, wrongRows)),
                Arguments.of("wrong hasNext", (Runnable) () -> samePage(page, wrongNext)),
                Arguments.of("wrong hasPrevious", (Runnable) () -> samePage(page, wrongPrevious)));
    }

    private static void samePage(KeysetSlice<Entry> left, KeysetSlice<Entry> right) {
        assertThat(right.content()).isEqualTo(left.content());
        assertThat(right.hasNext()).isEqualTo(left.hasNext());
        assertThat(right.hasPrevious()).isEqualTo(left.hasPrevious());
    }

    private static int refusedPage(ModelQueryExecutor<GeneratedEntities.Order> executor,
            ModelQuery<GeneratedEntities.Order, Long, Entry> query) {
        KeysetSpec next = KeysetSpec.first(17);
        for (int page = 0; page < 20; page++) {
            try {
                var slice = executor.page(query, next);
                if (!slice.hasNext()) throw new AssertionError("no NULL key was checked");
                next = KeysetSpec.after(slice.nextCursor().orElseThrow(), 17);
            } catch (ModelQueryExecutionException failure) {
                assertThat(failure.code()).isEqualTo(MqCode.MQ2202);
                return page;
            }
        }
        throw new AssertionError("keyset refusal traversal exceeded its bound");
    }

    private static ModelQuery<GeneratedEntities.Order, Long, Entry> definition(int bits, int defaults) {
        var first = (bits & 1) == 0 ? SORT.asc() : SORT.desc();
        var second = (bits & 2) == 0 ? AMOUNT.asc() : AMOUNT.desc();
        var builder = ModelQuery.builder(ROOT, row -> new Entry(row.get(ID), row.get(SORT), row.get(AMOUNT)))
                .select(SelectSet.of(ID, SORT, AMOUNT)).primaryKey(PrimaryKey.of(ID)).keyset()
                .where(f -> f.lte(ID, 239L));
        return builder.orderBy((defaults & 1) != 0 ? first
                        : (bits & 4) == 0 ? first.nullsFirst() : first.nullsLast(),
                (defaults & 2) != 0 ? second : (bits & 8) == 0 ? second.nullsFirst() : second.nullsLast(),
                ID.asc()).build();
    }
}
