package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.Phase;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.DifferentialDatabaseAssertions;
import com.rey.modelquery.tck.harness.TckTarget;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

@Tag("differential")
@EnabledIfSystemProperty(named = "tck.differential", matches = "true")
@ExtendWith(DifferentialTimeout.class)
class LaterRfcDifferentialTest {
    record Entry(Long id, Integer value) {}
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Order> ROOT =
            TableField.root(GeneratedEntities.Order.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Long> ID =
            ColumnField.of(Entry.class, ROOT, "id", Long.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Integer> VALUE =
            ColumnField.of(Entry.class, ROOT, "sortKey", Integer.class);
    private static final TableField<GeneratedEntities.Order, String> TAGS =
            TableField.join(ROOT, "tags", jakarta.persistence.criteria.JoinType.INNER);
    private static final ColumnField<Entry, String, String> TAG = ColumnField.element(Entry.class, TAGS, String.class);

    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void ac_fch_03_and_ac_pag_09_limits_do_not_change_results(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        try (var fixture = GeneratedFixture.of(target, seed, scale);
                var catalogue = new LimitInvarianceCatalogue(fixture)) {
            long start = System.nanoTime();
            var report = new DifferentialRunner().run(fixture.context(), catalogue.cases(), seed);
            assertThat(report.mismatches()).as(fixture.context()).isEmpty();
            int boundaries = catalogue.boundaryCases();
            System.out.printf("LIMIT_INVARIANCE %s Hibernate=%s cases=%d boundaryCases=%d mismatches=0 timeMs=%d%n",
                    fixture.context(), hibernate, report.cases(), boundaries, (System.nanoTime() - start) / 1_000_000);
        }
    }

    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void ac_qa_06_scalar_cardinality_is_preserved_on_every_leg(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        long start = System.nanoTime();
        try (var fixture = GeneratedFixture.of(target, seed, scale)) {
            var active = new AtomicReference<DifferentialObservation>();
            var source = DifferentialObservation.dataSource(JoinTestSupport.dataSource(fixture.database()),
                    active::get);
            try (var factory = fixture.sessionFactory(source, Map.of())) {
                for (long key : new long[] {1, 3}) {
                    var snapshots = new ArrayList<DifferentialObservation.Snapshot>();
                    for (int leg = -1; leg < DifferentialHooks.Reference.values().length; leg++) {
                        var observation = new DifferentialObservation();
                        try (observation; var session = factory.openSession()) {
                            active.set(observation);
                            var executor = ModelQueryExecutor.create(session, GeneratedEntities.Order.class,
                                    ModelQueryConfig.defaults());
                            if (leg >= 0) executor = DifferentialHooks.reference(executor,
                                    DifferentialHooks.Reference.values()[leg]);
                            observation.bounds(1, 0);
                            try {
                                observation.value("rows", executor.list(scalar(key), Limit.of(1)));
                            } catch (RuntimeException failure) {
                                observation.failed(failure);
                            }
                            var snapshot = observation.snapshot();
                            scalarResult(target, key, snapshot.values().get("rows"), snapshot.failure());
                            assertThat(snapshot.violations()).isEmpty();
                            snapshots.add(snapshot);
                        } finally {
                            active.set(null);
                        }
                    }
                    for (var snapshot : snapshots) {
                        assertThat(snapshot.values()).isEqualTo(snapshots.get(0).values());
                        assertThat(snapshot.failure()).isEqualTo(snapshots.get(0).failure());
                    }
                }
                System.out.printf("CORRELATION %s Hibernate=%s cases=12 mismatches=0 timeMs=%d%n",
                        fixture.context(), hibernate, (System.nanoTime() - start) / 1_000_000);
            }
        }
    }

    @ParameterizedTest(name = "{0} Hibernate={1} seed={2} scale={3}")
    @MethodSource("com.rey.modelquery.tck.differential.InlineCountDifferentialTest#matrix")
    void ac_exe_02_and_ac_exe_30_reads_agree_across_calls(TckTarget target, String hibernate, long seed,
            GeneratedFixture.Scale scale) throws Exception {
        long start = System.nanoTime();
        try (var fixture = GeneratedFixture.of(target, seed, scale)) {
            var active = new AtomicReference<DifferentialObservation>();
            var source = DifferentialObservation.dataSource(JoinTestSupport.dataSource(fixture.database()),
                    active::get);
            var statements = new ArrayList<String>();
            org.hibernate.resource.jdbc.spi.StatementInspector inspector = sql -> {
                statements.add(sql);
                return sql;
            };
            try (var factory = fixture.sessionFactory(source,
                    Map.of("hibernate.session_factory.statement_inspector", inspector));
                    var session = factory.openSession()) {
                for (int variant = 0; variant < 4; variant++) {
                    boolean reference = (variant & 1) != 0;
                    boolean joined = (variant & 2) != 0;
                    var observation = new DifferentialObservation();
                    try (observation) {
                        // The streaming leg requires a transaction on PostgreSQL (MQ2101).
                        session.beginTransaction();
                        active.set(observation);
                        var executor = ModelQueryExecutor.create(session, GeneratedEntities.Order.class,
                                ModelQueryConfig.defaults().primaryKeyFirstBatchSize(2));
                        if (reference) executor = DifferentialHooks.reference(executor,
                                DifferentialHooks.Reference.PRIMARY_KEY_FIRST);
                        var builder = definition().primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0));
                        if (joined) builder = builder.where(f -> f.lte(ID, 19L).eq(TAG, "same"));
                        var query = builder.build();
                        observation.bounds(19, 0);
                        statements.clear();
                        long count = executor.count(query);
                        trimmedCount(statements, joined);
                        var streamed = executor.stream(query, Limit.of(19), Stream::toList);
                        assertThat(streamed).hasSize((int) count);
                        var expected = joined ? List.of(2L)
                                : java.util.stream.LongStream.rangeClosed(1, 19).boxed().toList();
                        assertThat(streamed.stream().map(Entry::id).toList()).containsExactlyElementsOf(expected);
                        var exported = new ArrayList<Entry>();
                        observation.bounds(7, 0);
                        long visited = executor.export(query, ExportOptions.of(7), page -> page, exported::add);
                        sameTraversal(count, streamed, exported);
                        assertThat(visited).isEqualTo(count);
                        var next = new ArrayList<List<Boolean>>();
                        for (var mode : List.of(CountMode.NO_COUNT, CountMode.COUNT, CountMode.INLINE_COUNT)) {
                            var rows = new ArrayList<Entry>();
                            var flags = new ArrayList<Boolean>();
                            observation.bounds(8, 0);
                            for (int page = 0; page < 5; page++) {
                                observation.beginPage(16);
                                var slice = executor.page(query, PageSpec.of(page, 7), mode);
                                observation.endPage();
                                rows.addAll(slice.content());
                                flags.add(slice.hasNext());
                                if (mode != CountMode.NO_COUNT) assertThat(slice.total()).hasValue(count);
                                if (!slice.hasNext()) break;
                            }
                            assertThat(flags.get(flags.size() - 1)).as("bounded page traversal").isFalse();
                            sameTraversal(count, streamed, rows);
                            next.add(flags);
                        }
                        sameNavigation(next);
                        assertThat(observation.snapshot().violations()).isEmpty();
                    } finally {
                        active.set(null);
                        if (session.getTransaction().isActive()) session.getTransaction().rollback();
                    }
                }
                System.out.printf("RELATIONS %s Hibernate=%s cases=4 mismatches=0 timeMs=%d%n",
                        fixture.context(), hibernate, (System.nanoTime() - start) / 1_000_000);
            }
        }
    }

    @ParameterizedTest(name = "negative control: {0}")
    @MethodSource("corruptObservations")
    void ac_fch_03_and_ac_exe_30_oracles_reject_corrupt_observations(String control, Runnable faultyInput) {
        assertThatThrownBy(faultyInput::run).as(control).isInstanceOf(AssertionError.class);
        System.out.println("LATER_RFC NEGATIVE_CONTROL rejected " + control);
    }

    static Stream<Arguments> corruptObservations() {
        var rows = List.of(new Entry(1L, null), new Entry(2L, null));
        return Stream.of(
                control("missing IN", () -> LimitInvarianceCatalogue.checkKeyLists(List.of("select 1"), 2)),
                control("oversized IN", () -> LimitInvarianceCatalogue.checkKeyLists(List.of("id in (?,?,?)"), 2)),
                control("truncated boundary", () -> LimitInvarianceCatalogue.checkBoundaryStatements(
                        List.of("id in (?)"), 2, 2)),
                control("oversized boundary chunk", () -> LimitInvarianceCatalogue.checkBoundaryStatements(
                        List.of("id in (?,?,?)", "id in (?)"), 4, 2)),
                control("missing boundary IN", () -> LimitInvarianceCatalogue.checkBoundaryStatements(
                        List.of("select 1"), 2, 2)),
                control("no-row scalar is not NULL", () -> scalarResult(TckTarget.h2(), 1,
                        DifferentialObservation.exact(new ArrayList<>(List.of(new Entry(1L, 7)))), null)),
                control("missing scalar cardinality failure", () -> scalarResult(TckTarget.h2(), 3, null, null)),
                control("wrong MySQL scalar SQLState class", () -> scalarResult(TckTarget.mysql("8.4"), 3, null,
                        new DifferentialObservation.Failure("failure", "", "90", true))),
                control("missing traversal row", () -> sameTraversal(2, rows, rows.subList(0, 1))),
                control("duplicated traversal row", () -> sameTraversal(2, rows, List.of(rows.get(0), rows.get(0)))),
                control("hasNext modes disagree", () -> sameNavigation(
                        List.of(List.of(false), List.of(true), List.of(false)))),
                control("untrimmed COUNT projection", () -> trimmedCount(
                        List.of("select count(*),sort_key from diff_order"), false)),
                control("untrimmed COUNT order", () -> trimmedCount(
                        List.of("select count(*) from diff_order order by id"), false)),
                control("COUNT lost EXISTS", () -> trimmedCount(List.of("select count(*) from diff_order"), true)));
    }

    private static Arguments control(String name, Runnable check) {
        return Arguments.of(name, check);
    }

    private static void scalarResult(TckTarget target, long key, DifferentialObservation.Value rows,
            DifferentialObservation.Failure failure) {
        if (key == 1) {
            assertThat(failure).isNull();
            assertThat(rows).isEqualTo(DifferentialObservation.exact(new ArrayList<>(List.of(new Entry(1L, null)))));
        } else {
            assertThat(failure).isNotNull();
            assertThat(failure.sqlStateClass())
                    .isEqualTo(DifferentialDatabaseAssertions.scalarCardinalitySqlStateClass(target));
            assertThat(failure.afterStatement()).isTrue();
        }
    }

    private static void sameTraversal(long count, List<Entry> expected, List<Entry> actual) {
        assertThat(actual).hasSize((int) count).isEqualTo(expected);
    }

    private static void sameNavigation(List<List<Boolean>> flags) {
        assertThat(flags).hasSize(3).allMatch(values -> values.equals(flags.get(0)));
    }

    private static void trimmedCount(List<String> statements, boolean joined) {
        assertThat(statements).hasSize(1);
        assertThat(statements.get(0)).contains("count(").doesNotContain("sort_key", "order by");
        if (joined) assertThat(statements.get(0)).contains("exists", "diff_order_tags");
    }

    private static ModelQuery.Builder<GeneratedEntities.Order, Long, Entry> definition() {
        return ModelQuery.builder(ROOT, row -> new Entry(row.get(ID), row.get(VALUE)))
                .select(SelectSet.of(ID, VALUE)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc())
                .where(f -> f.lte(ID, 19L));
    }

    private static ModelQuery<GeneratedEntities.Order, Long, Entry> scalar(long key) {
        return definition().where(f -> f.eq(ID, key)).customize((spec, joins, query, cb, phase) -> {
            if (phase != Phase.MODEL) return;
            var selected = query.getSelection().getCompoundSelectionItems();
            var outer = query.getRoots().iterator().next();
            var subquery = query.subquery(Integer.class);
            var item = subquery.from(GeneratedEntities.Item.class);
            subquery.select(item.get("groupKey")).where(cb.equal(item.get("order").get("id"), outer.get("id")));
            query.multiselect(selected.get(0), subquery.alias(selected.get(1).getAlias()));
        }).build();
    }
}
