package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.PRIMARY_KEY_FIRST;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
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
import com.rey.modelquery.tck.fch.FetchTestSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Offset traversals retain one definition while the reference suppresses two-step dispatch. */
final class PrimaryKeyFirstCatalogue implements AutoCloseable {
    record Entry(Long id, Integer sort, String status) {}
    enum Operation { PAGE, EXPORT, CUSTOMIZER, BINDS }
    record Binding(int threshold, int size, int ordering, boolean transaction, Operation operation) {}
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Order> ROOT =
            TableField.root(GeneratedEntities.Order.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Long> ID =
            ColumnField.of(Entry.class, ROOT, "id", Long.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Integer> SORT =
            ColumnField.of(Entry.class, ROOT, "sortKey", Integer.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, String> STATUS =
            ColumnField.of(Entry.class, ROOT, "status", String.class);
    private final SessionFactory factory;
    private final ModelQueryConfig config;
    private final ModelQueryConfig bindConfig;
    private final List<String> statements = new ArrayList<>();
    private DifferentialObservation active;
    private boolean fault;
    private int faultHits;

    PrimaryKeyFirstCatalogue(GeneratedFixture fixture) {
        var source = DifferentialObservation.dataSource(JoinTestSupport.dataSource(fixture.database()), () -> active);
        StatementInspector inspector = sql -> {
            if (sql.stripLeading().toLowerCase(java.util.Locale.ROOT).startsWith("select")) statements.add(sql);
            if (fault && modelBatch(sql)) {
                faultHits++;
                var alias = java.util.regex.Pattern.compile("from diff_order ([a-zA-Z0-9_]+)").matcher(sql);
                if (!alias.find()) throw new AssertionError("missing order alias");
                return sql.replace(" where ", " where " + alias.group(1) + ".id<>12 and ");
            }
            return sql;
        };
        factory = fixture.sessionFactory(source, Map.of("hibernate.session_factory.statement_inspector", inspector));
        config = ModelQueryConfig.defaults().primaryKeyFirstBatchSize(8)
                .vendorProfiles(List.of(FetchTestSupport.limited(fixture.database(), 4)));
        bindConfig = config.vendorProfiles(List.of(FetchTestSupport.limited(fixture.database(), 4, 1)));
    }

    List<DifferentialRunner.Case> cases() {
        var cases = new ArrayList<DifferentialRunner.Case>();
        for (int threshold : new int[] {0, 16, 1_000}) {
            for (int ordering = 0; ordering < 3; ordering++) {
                for (int size : new int[] {8, 17}) {
                    for (boolean transaction : List.of(false, true)) {
                        for (var operation : List.of(Operation.PAGE, Operation.EXPORT)) {
                            cases.add(test(new Binding(threshold, size, ordering, transaction, operation), false));
                        }
                    }
                }
            }
        }
        cases.add(test(new Binding(0, 8, 0, false, Operation.CUSTOMIZER), false));
        cases.add(test(new Binding(0, 8, 0, false, Operation.BINDS), false));
        return List.copyOf(cases);
    }

    List<DifferentialRunner.Case> plantedFault() {
        return List.of(test(new Binding(0, 8, 0, false, Operation.PAGE), true));
    }

    private DifferentialRunner.Case test(Binding binding, boolean planted) {
        boolean refusal = binding.operation() == Operation.CUSTOMIZER || binding.operation() == Operation.BINDS;
        Class<? extends Throwable> failure = binding.operation() == Operation.CUSTOMIZER
                ? ModelQueryExecutionException.class : ModelQueryDefinitionException.class;
        var reference = new DifferentialRunner.Path("never two-step", refusal ? DifferentialRunner.Expected.REFUSAL
                : DifferentialRunner.Expected.FALLBACK, refusal ? failure : null, () -> run(binding, true, false));
        var expected = refusal ? DifferentialRunner.Expected.REFUSAL : binding.threshold() < 181
                ? DifferentialRunner.Expected.OPTIMISED : DifferentialRunner.Expected.FALLBACK;
        return new DifferentialRunner.Case("primary-key-first " + binding.operation(), binding.toString(), reference,
                List.of(new DifferentialRunner.Path("keys first", expected, refusal ? failure : null,
                        () -> run(binding, false, planted))));
    }

    private DifferentialRunner.Result run(Binding binding, boolean reference, boolean planted) {
        var observation = new DifferentialObservation();
        try (observation; var session = factory.openSession()) {
            active = observation;
            fault = planted;
            faultHits = 0;
            try {
                if (binding.transaction()) session.beginTransaction();
                var executor = ModelQueryExecutor.create(session, GeneratedEntities.Order.class,
                        binding.operation() == Operation.BINDS ? bindConfig : config);
                if (reference) executor = DifferentialHooks.reference(executor, PRIMARY_KEY_FIRST);
                var query = definition(binding);
                observation.bounds(binding.size() + 1, 0, 4);
                statements.clear();
                boolean keysFirst = false;
                try {
                    if (binding.operation() == Operation.EXPORT) {
                        var rows = new ArrayList<Entry>();
                        observation.beginPage(2 * (binding.size() + 1));
                        long count = executor.export(query, ExportOptions.of(binding.size()), page -> {
                            observation.endPage();
                            observation.beginPage(2 * (binding.size() + 1));
                            return page;
                        }, rows::add);
                        observation.endPage();
                        observation.value("export", rows);
                        observation.value("export count", count);
                        keysFirst = statements.stream().anyMatch(PrimaryKeyFirstCatalogue::keysStatement);
                        if (keysFirst != (!reference && binding.threshold() < 181)) {
                            throw new AssertionError("export dispatch: " + binding);
                        }
                    } else {
                        int start = binding.operation() == Operation.PAGE ? 0 : binding.size();
                        for (int offset = start; offset <= 181 + binding.size(); offset += binding.size()) {
                            statements.clear();
                            observation.beginPage(2 * (binding.size() + 1));
                            var page = executor.page(query, PageSpec.ofOffset(offset, binding.size()),
                                    CountMode.NO_COUNT);
                            observation.endPage();
                            observation.value("rows " + offset, page.content());
                            observation.value("next " + offset, page.hasNext());
                            boolean dispatched = statements.stream().anyMatch(PrimaryKeyFirstCatalogue::keysStatement);
                            if (dispatched != (!reference && offset > binding.threshold())) {
                                throw new AssertionError("page dispatch at " + offset + ": " + statements);
                            }
                            keysFirst |= dispatched;
                        }
                    }
                } catch (ModelQueryExecutionException | ModelQueryDefinitionException failure) {
                    if (binding.operation() == Operation.CUSTOMIZER && failure.code() != MqCode.MQ2206) {
                        throw new AssertionError("expected MQ2206", failure);
                    }
                    if (binding.operation() == Operation.BINDS && failure.code() != MqCode.MQ1307) {
                        throw new AssertionError("expected MQ1307", failure);
                    }
                    observation.failed(failure);
                }
                if (planted && faultHits == 0) throw new AssertionError("clamp fault was not injected");
                return new DifferentialRunner.Result(observation.snapshot(), List.of(!keysFirst));
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
                fault = false;
            }
        }
    }

    private static boolean keysStatement(String sql) {
        int from = sql.indexOf(" from ");
        return from > 0 && sql.contains("diff_order") && !sql.substring(0, from).contains(".status");
    }

    private static boolean modelBatch(String sql) {
        return sql.contains("diff_order") && sql.contains(".status") && sql.contains(".id in (?,?,?,?)");
    }

    private ModelQuery<GeneratedEntities.Order, Long, Entry> definition(Binding binding) {
        var builder = ModelQuery.builder(ROOT, row -> new Entry(row.get(ID), row.get(SORT), row.get(STATUS)))
                .select(SelectSet.of(ID, SORT, STATUS)).primaryKey(PrimaryKey.of(ID)).where(f -> f.lte(ID, 181L))
                .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(binding.threshold()));
        builder = switch (binding.ordering()) {
            case 0 -> builder.orderBy(ID.asc());
            case 1 -> builder.orderBy(SORT.asc().nullsFirst(), ID.asc());
            case 2 -> builder.orderBy(SORT.desc().nullsLast(), ID.desc());
            default -> throw new IllegalStateException(binding.toString());
        };
        if (binding.operation() == Operation.CUSTOMIZER) {
            builder = builder.customize((spec, joins, query, cb, phase) -> {
                if (phase == Phase.MODEL) query.where(cb.gt(query.getRoots().iterator().next().get("id"), 1L));
            });
        }
        return builder.build();
    }

    @Override public void close() { factory.close(); }
}
