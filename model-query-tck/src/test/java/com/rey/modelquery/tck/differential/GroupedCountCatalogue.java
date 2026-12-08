package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.GROUPED_COUNT;

import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.CountFaultHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Grouped queries compared with the client-side group-row count. */
final class GroupedCountCatalogue implements AutoCloseable {
    enum Shape { GROUPS, EMPTY_HAVING, EXISTING, MISSING, NULL_FILTER }
    record Entry(Integer groupKey, String code, BigDecimal amount) {}
    record Binding(Shape shape, int size, int page, boolean transaction, boolean traverse) {}
    private static final TableField<GeneratedEntities.Item, GeneratedEntities.Item> ROOT =
            TableField.root(GeneratedEntities.Item.class);
    private static final ColumnField<Entry, GeneratedEntities.Item, Integer> KEY =
            ColumnField.of(Entry.class, ROOT, "groupKey", Integer.class);
    private static final ColumnField<Entry, GeneratedEntities.Item, String> CODE =
            ColumnField.of(Entry.class, ROOT, "productCode", String.class);
    private static final ColumnField<Entry, GeneratedEntities.Item, BigDecimal> AMOUNT =
            ColumnField.of(Entry.class, ROOT, "amount", BigDecimal.class);
    private final SessionFactory factory;
    private final int sourceRows;
    private DifferentialObservation active;
    private int groupedCounts;
    private boolean faultActive;

    GroupedCountCatalogue(GeneratedFixture fixture) {
        sourceRows = fixture.scale().items;
        var source = DifferentialObservation.dataSource(
                com.rey.modelquery.tck.col.JoinTestSupport.dataSource(fixture.database()), () -> active);
        StatementInspector inspector = sql -> {
            String normalized = sql.toLowerCase(Locale.ROOT);
            if (normalized.startsWith("select count(") && (normalized.contains("group by") || faultActive)) {
                groupedCounts++;
            }
            return sql;
        };
        factory = fixture.sessionFactory(source, Map.of(AvailableSettings.STATEMENT_INSPECTOR, inspector));
    }

    List<DifferentialRunner.Case> cases() {
        var bindings = new ArrayList<Binding>();
        for (Shape shape : Shape.values()) {
            for (int size : new int[] {1, 7, 64, 4096}) {
                for (boolean transaction : new boolean[] {false, true}) {
                    bindings.add(new Binding(shape, size, 0, transaction, true));
                }
            }
            for (int page : new int[] {1, 2, 10000}) {
                bindings.add(new Binding(shape, 7, page, false, false));
            }
        }
        var cases = new ArrayList<>(bindings.stream().map(binding -> test(binding, false)).toList());
        for (Shape shape : List.of(Shape.GROUPS, Shape.EMPTY_HAVING)) {
            for (boolean transaction : new boolean[] {false, true}) cases.add(exportCase(shape, transaction));
        }
        return List.copyOf(cases);
    }

    List<DifferentialRunner.Case> plantedFault() {
        return List.of(test(new Binding(Shape.GROUPS, 7, 0, false, false), true));
    }

    private DifferentialRunner.Case test(Binding binding, boolean planted) {
        var reference = new DifferentialRunner.Path("client-side count", DifferentialRunner.Expected.FALLBACK,
                () -> run(binding, true, false));
        var candidate = new DifferentialRunner.Path("provider grouped count", DifferentialRunner.Expected.OPTIMISED,
                () -> run(binding, false, planted));
        return new DifferentialRunner.Case("grouped count " + binding.shape(),
                binding + " groupRowsBound=" + sourceRows, reference, List.of(candidate));
    }

    private DifferentialRunner.Result run(Binding binding, boolean reference, boolean planted) {
        try (var observation = new DifferentialObservation(); var session = factory.openSession()) {
            var paths = new ArrayList<Boolean>();
            active = observation;
            faultActive = planted;
            groupedCounts = 0;
            try {
                if (binding.transaction()) {
                    session.beginTransaction();
                }
                var executor = ModelQueryExecutor.create(session, GeneratedEntities.Item.class,
                        ModelQueryConfig.defaults());
                if (reference) {
                    executor = DifferentialHooks.reference(executor, GROUPED_COUNT);
                } else if (planted) {
                    CountFaultHooks.countRows(executor, session.getCriteriaBuilder());
                }
                var query = definition(binding.shape());
                observation.bounds(binding.size(), sourceRows);
                long count = executor.count(query);
                paths.add(groupedCounts == 0);
                observation.value("count", count);
                long totalRows = 0;
                int start = binding.traverse() ? 0 : binding.page();
                for (int page = start; page < start + 4096; page++) {
                    observation.beginPage(binding.size() + (reference ? sourceRows : 0));
                    int before = groupedCounts;
                    var slice = executor.page(query, PageSpec.of(page, binding.size()), CountMode.COUNT);
                    paths.add(groupedCounts == before);
                    observation.endPage();
                    observation.rows("page-" + page, slice.content(), null);
                    observation.value("total-" + page, slice.total().orElseThrow());
                    observation.value("hasNext-" + page, slice.hasNext());
                    if (slice.total().orElseThrow() != count) {
                        throw new AssertionError("count and page total differ: " + binding);
                    }
                    totalRows += slice.content().size();
                    if (!binding.traverse() || !slice.hasNext()) {
                        if (binding.traverse() && totalRows != count) {
                            throw new AssertionError("group traversal and count differ: " + binding);
                        }
                        break;
                    }
                    if (page == start + 4095) {
                        throw new AssertionError("group traversal exceeded 4096 pages: " + binding);
                    }
                }
            } catch (RuntimeException failure) {
                if (planted) throw failure;
                observation.failed(failure);
            } finally {
                if (session.getTransaction().isActive()) {
                    session.getTransaction().rollback();
                }
                active = null;
                faultActive = false;
            }
            return new DifferentialRunner.Result(observation.snapshot(), paths);
        }
    }

    private DifferentialRunner.Case exportCase(Shape shape, boolean transaction) {
        var reference = new DifferentialRunner.Path("client-side export count", DifferentialRunner.Expected.FALLBACK,
                () -> runExport(shape, transaction, true));
        var candidate = new DifferentialRunner.Path("provider export count", DifferentialRunner.Expected.OPTIMISED,
                () -> runExport(shape, transaction, false));
        return new DifferentialRunner.Case("grouped export " + shape, "transaction=" + transaction
                + " exportPage=2 groupRowsBound=" + sourceRows, reference, List.of(candidate));
    }

    private DifferentialRunner.Result runExport(Shape shape, boolean transaction, boolean reference) {
        try (var observation = new DifferentialObservation(); var session = factory.openSession()) {
            active = observation;
            groupedCounts = 0;
            try {
                if (transaction) session.beginTransaction();
                var executor = ModelQueryExecutor.create(session, GeneratedEntities.Item.class,
                        ModelQueryConfig.defaults());
                if (reference) executor = DifferentialHooks.reference(executor, GROUPED_COUNT);
                var query = definition(shape);
                observation.bounds(2, sourceRows);
                long count = executor.count(query);
                boolean countFallback = groupedCounts == 0;
                var visited = new ArrayList<Entry>();
                var handed = new ArrayList<Entry>();
                observation.beginPage(2);
                long exported;
                try {
                    exported = executor.export(query, ExportOptions.of(2), rows -> {
                        observation.endPage();
                        observation.beginPage(2);
                        visited.addAll(rows);
                        return rows;
                    }, handed::add);
                } finally {
                    observation.endPage();
                }
                if (count != exported || count != visited.size() || !visited.equals(handed)) {
                    throw new AssertionError("group count/export mismatch: " + shape);
                }
                observation.value("count", count);
                observation.rows("visited", visited, null);
                observation.rows("handed", handed, null);
                return new DifferentialRunner.Result(observation.snapshot(), List.of(countFallback));
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
            }
        }
    }

    private ModelQuery<GeneratedEntities.Item, ?, Entry> definition(Shape shape) {
        var sum = Agg.sum(AMOUNT);
        var builder = ModelQuery.builder(ROOT, row -> new Entry(row.get(KEY), row.get(CODE), row.get(sum)))
                .select(SelectSet.of(KEY, CODE, sum)).groupBy(KEY, CODE)
                .orderBy(KEY.asc().nullsFirst(), CODE.asc().nullsFirst());
        switch (shape) {
            case EMPTY_HAVING -> builder = builder.having(h -> h.lt(sum, BigDecimal.ZERO));
            case EXISTING -> builder = builder.where(f -> f.eq(CODE, "Case"));
            case MISSING -> builder = builder.where(f -> f.eq(CODE, "missing"));
            case NULL_FILTER -> builder = builder.where(f -> f.isNull(CODE));
            case GROUPS -> { }
        }
        return builder.build();
    }

    @Override public void close() {
        factory.close();
    }
}
