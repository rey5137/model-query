package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.INLINE_COUNT;

import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Enricher;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.Phase;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.Slice;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.vendor.InlineCountFallback;
import com.rey.modelquery.tck.harness.DifferentialDatabaseAssertions;
import com.rey.modelquery.tck.harness.TckTarget;
import jakarta.persistence.criteria.JoinType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Closed definitions and bindings; each invocation builds a new definition in a new session. */
final class InlineCountCatalogue implements AutoCloseable {
    enum Fault { NONE, TOTAL_PLUS_ONE, WRONG_PAGE_HAS_NEXT }
    enum Shape { PLAIN, NULLS, TIES, EXISTING, MISSING, NULL_FILTER, GROUPS, EMPTY_HAVING, DISTINCT, KEY_FIRST }
    enum Operation { TRAVERSE, PAGE, RELATIONS, EXPORT_FAILURE, REFUSAL }
    record Entry(Long id, Integer sort, String status, BigDecimal amount, LocalDateTime placedAt, String customer) {}
    record Binding(Shape shape, int size, int page, boolean transaction, Operation operation, int threshold) {}
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Order> ROOT =
            TableField.root(GeneratedEntities.Order.class);
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Customer> CUSTOMER =
            TableField.join(ROOT, "customer", JoinType.LEFT);
    private static final ColumnField<Entry, GeneratedEntities.Order, Long> ID =
            ColumnField.of(Entry.class, ROOT, "id", Long.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Integer> SORT =
            ColumnField.of(Entry.class, ROOT, "sortKey", Integer.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, String> STATUS =
            ColumnField.of(Entry.class, ROOT, "status", String.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, BigDecimal> AMOUNT =
            ColumnField.of(Entry.class, ROOT, "amount", BigDecimal.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, LocalDateTime> TIME =
            ColumnField.of(Entry.class, ROOT, "placedAt", LocalDateTime.class);
    private static final ColumnField<Entry, GeneratedEntities.Customer, String> CODE =
            ColumnField.of(Entry.class, CUSTOMER, "code", String.class);
    private static final SelectSet<Entry> SELECT = SelectSet.of(ID, SORT, STATUS, AMOUNT, TIME, CODE);
    private static final Pattern WINDOW = Pattern.compile("count\\(1\\)\\s+over\\s*\\(\\s*\\)",
            Pattern.CASE_INSENSITIVE);
    private final SessionFactory factory;
    private final String context;
    private final TckTarget target;
    private final int sourceRows;
    private DifferentialObservation active;
    private Fault fault = Fault.NONE;
    private int faultHits;

    InlineCountCatalogue(GeneratedFixture fixture) {
        context = fixture.context();
        target = fixture.database().target();
        sourceRows = fixture.scale().orders;
        var source = DifferentialObservation.dataSource(
                com.rey.modelquery.tck.col.JoinTestSupport.dataSource(fixture.database()), () -> active);
        StatementInspector inspector = sql -> {
            var matcher = WINDOW.matcher(sql);
            if (fault == Fault.TOTAL_PLUS_ONE && matcher.find()) {
                faultHits++;
                return matcher.replaceAll("(count(1) over()+1)");
            }
            return sql;
        };
        factory = fixture.sessionFactory(source, Map.of(AvailableSettings.STATEMENT_INSPECTOR, inspector));
    }

    List<DifferentialRunner.Case> cases(Fault planted) {
        var bindings = new ArrayList<Binding>();
        for (Shape shape : Shape.values()) {
            for (int size : new int[] {1, 7, 64, 4_096}) {
                for (boolean transaction : new boolean[] {false, true}) {
                    bindings.add(new Binding(shape, size, 0, transaction, Operation.TRAVERSE, 7));
                }
            }
            for (int page : new int[] {1, 2, 10_000}) {
                bindings.add(new Binding(shape, 7, page, false, Operation.PAGE, 7));
            }
        }
        for (boolean transaction : new boolean[] {false, true}) {
            bindings.add(new Binding(Shape.PLAIN, 7, 0, transaction, Operation.RELATIONS, 0));
            bindings.add(new Binding(Shape.PLAIN, 7, 0, transaction, Operation.EXPORT_FAILURE, 0));
            bindings.add(new Binding(Shape.KEY_FIRST, 7, 0, transaction, Operation.REFUSAL, 0));
        }
        for (int threshold : new int[] {0, 7, 10_000}) {
            bindings.add(new Binding(Shape.KEY_FIRST, 7, 0, false, Operation.TRAVERSE, threshold));
        }
        String selected = System.getProperty("tck.differential.case", "");
        return bindings.stream().filter(binding -> binding.toString().contains(selected))
                .map(binding -> test(binding, planted)).toList();
    }

    DifferentialRunner.Case wrongPageCase(int page) {
        return test(new Binding(Shape.PLAIN, 10, page, false, Operation.PAGE, 7),
                Fault.WRONG_PAGE_HAS_NEXT);
    }

    private DifferentialRunner.Case test(Binding binding, Fault planted) {
        var expected = binding.operation() == Operation.REFUSAL ? DifferentialRunner.Expected.REFUSAL
                : binding.shape() == Shape.DISTINCT ? DifferentialRunner.Expected.FALLBACK
                : DifferentialRunner.Expected.OPTIMISED;
        Class<? extends Throwable> failure = binding.operation() == Operation.REFUSAL
                || expectsStreamingFailure(target, binding)
                ? ModelQueryExecutionException.class : binding.operation() == Operation.EXPORT_FAILURE
                ? SinkFailure.class : null;
        var reference = new DifferentialRunner.Path("COUNT reference",
                binding.operation() == Operation.REFUSAL ? DifferentialRunner.Expected.REFUSAL
                        : DifferentialRunner.Expected.FALLBACK,
                failure, () -> run(binding, true, Fault.NONE));
        var optimised = new DifferentialRunner.Path("INLINE_COUNT", expected, failure,
                () -> run(binding, false, planted));
        return new DifferentialRunner.Case("inline count " + binding.shape() + " " + binding.operation(),
                binding + " sourceRows=" + sourceRows + " keyBatch=7",
                reference, List.of(optimised));
    }

    static boolean expectsStreamingFailure(TckTarget target, Binding binding) {
        return DifferentialDatabaseAssertions.relationStreamingRequiresTransaction(target)
                && binding.operation() == Operation.RELATIONS
                && !binding.transaction();
    }

    private DifferentialRunner.Result run(Binding binding, boolean reference, Fault planted) {
        var fallbacks = new ArrayList<Boolean>();
        var callbacks = new ArrayList<Object>();
        var visited = new ArrayList<Entry>();
        var handedOn = new ArrayList<Entry>();
        try (var observation = new DifferentialObservation(); var session = factory.openSession()) {
            active = observation;
            fault = planted;
            faultHits = 0;
            try {
                if (binding.transaction()) {
                    session.beginTransaction();
                }
                var executor = ModelQueryExecutor.create(session, GeneratedEntities.Order.class,
                        ModelQueryConfig.defaults().primaryKeyFirstBatchSize(7));
                if (reference) {
                    executor = DifferentialHooks.reference(executor, INLINE_COUNT);
                } else if (planted == Fault.WRONG_PAGE_HAS_NEXT) {
                    executor = WrongPageHasNextExecutor.wrap(executor, () -> faultHits++);
                }
                var query = definition(binding, callbacks);
                observation.resetReads();
                observation.bounds(sourceRows, sourceRows);
                var selected = executor;
                InlineCountFallback.observe(fallbacks::add,
                        () -> execute(binding, selected, query, observation, callbacks, visited, handedOn));
            } catch (RuntimeException failure) {
                if (failure instanceof SinkFailure && (visited.size() != 4 || handedOn.size() != 3)) {
                    throw new AssertionError(context + " " + binding + ": export failure lost partial progress",
                            failure);
                }
                if (expectsStreamingFailure(target, binding)) {
                    throw new AssertionError("unexpected PostgreSQL streaming failure", failure);
                }
                observation.failed(failure);
            } catch (AssertionError failure) {
                throw new AssertionError(context + " " + binding + ": " + failure.getMessage(), failure);
            } finally {
                if (session.getTransaction().isActive()) {
                    session.getTransaction().rollback();
                }
            }
            observation.value("callbacks", callbacks);
            observation.value("export.visited", visited);
            observation.value("export.handedOn", handedOn);
            if (planted != Fault.NONE && faultHits == 0) {
                throw new AssertionError("planted fault did not reach an inline statement: " + binding);
            }
            var snapshot = observation.snapshot();
            if (binding.operation() == Operation.REFUSAL && (snapshot.failure() == null
                    || !"MQ2206".equals(snapshot.failure().code()))) {
                throw new AssertionError(context + " " + binding + ": expected MQ2206, got " + snapshot.failure());
            }
            return new DifferentialRunner.Result(snapshot, List.copyOf(fallbacks));
        } finally {
            active = null;
            fault = Fault.NONE;
        }
    }

    private ModelQuery<GeneratedEntities.Order, ?, Entry> definition(Binding binding, List<Object> callbacks) {
        var sum = Agg.sum(AMOUNT);
        if (binding.shape() == Shape.GROUPS || binding.shape() == Shape.EMPTY_HAVING) {
            var grouped = ModelQuery.builder(ROOT,
                    row -> new Entry(null, null, row.get(STATUS), row.get(sum), null, null))
                    .select(SelectSet.of(STATUS, sum)).groupBy(STATUS).orderBy(STATUS.asc().nullsFirst())
                    .afterMap((model, row) -> callbacks.add(List.of("afterMap", model)));
            return binding.shape() == Shape.EMPTY_HAVING
                    ? grouped.having(h -> h.lt(sum, BigDecimal.ZERO)).build() : grouped.build();
        }
        var builder = ModelQuery.builder(ROOT, row -> new Entry(row.get(ID), row.get(SORT), row.get(STATUS),
                        row.get(AMOUNT), row.get(TIME), row.get(CODE)))
                .select(SELECT).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc())
                .afterMap((model, row) -> callbacks.add(List.of("afterMap", model)));
        switch (binding.shape()) {
            case PLAIN, DISTINCT, KEY_FIRST -> builder = builder.where(f -> f.lte(ID, 19L));
            case EXISTING -> builder = builder.where(f -> f.eq(STATUS, "status-0"));
            case MISSING -> builder = builder.where(f -> f.eq(STATUS, "missing"));
            case NULL_FILTER -> builder = builder.where(f -> f.isNull(STATUS));
            case NULLS -> builder = builder.orderBy(SORT.asc().nullsFirst(), ID.asc());
            case TIES -> builder = builder.orderBy(SORT.asc().nullsLast());
            default -> throw new IllegalStateException(binding.toString());
        }
        if (binding.shape() == Shape.DISTINCT) {
            builder = builder.customize((spec, joins, query, cb, phase) -> query.distinct(true));
        }
        if (binding.shape() == Shape.KEY_FIRST) {
            builder = builder.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(binding.threshold()));
        }
        if (binding.operation() == Operation.REFUSAL) {
            builder = builder.customize((spec, joins, query, cb, phase) -> {
                if (phase == Phase.MODEL) {
                    query.where(cb.gt(query.getRoots().iterator().next().get("id"), 1L));
                }
            });
        }
        if (binding.operation() == Operation.RELATIONS) {
            // stream deliberately refuses fetch work (MQ2605); these relations use its supported flat definition.
            return builder.build();
        }
        var plan = FetchPlan.of(SELECT)
                .enrich(Enricher.of(page -> {
                    callbacks.add(List.of("enrich-1", List.copyOf(page)));
                    return page;
                }))
                .enrich(Enricher.of(page -> {
                    callbacks.add(List.of("enrich-2", List.copyOf(page)));
                    return page;
                }));
        return builder.fetch(plan).build();
    }

    private void execute(Binding binding, ModelQueryExecutor<GeneratedEntities.Order> executor,
            ModelQuery<GeneratedEntities.Order, ?, Entry> query, DifferentialObservation observation,
            List<Object> callbacks, List<Entry> visited, List<Entry> handedOn) {
        Function<Entry, ?> ties = binding.shape() == Shape.TIES ? Entry::sort : null;
        if (binding.operation() == Operation.TRAVERSE) {
            for (int page = 0; page < 4_096; page++) {
                var slice = page(executor, query, page, binding, CountMode.INLINE_COUNT, observation, callbacks);
                record(observation, "page-" + page, slice, ties);
                if (!slice.hasNext()) {
                    record(observation, "past-end", page(executor, query, page + 1, binding,
                            CountMode.INLINE_COUNT, observation, callbacks), ties);
                    return;
                }
            }
            throw new AssertionError("traversal exceeded 4096 pages: " + binding);
        }
        var first = page(executor, query, binding.page(), binding, CountMode.INLINE_COUNT,
                observation, callbacks);
        record(observation, "page", first, ties);
        if (binding.operation() == Operation.RELATIONS) {
            long count = executor.count(query);
            observation.bounds(sourceRows, sourceRows);
            if (expectsStreamingFailure(target, binding)) {
                observation.expectStreamingRefusal(
                        () -> executor.stream(query, Limit.unlimited(), java.util.stream.Stream::toList));
                return;
            }
            var streamed = executor.stream(query, Limit.unlimited(), java.util.stream.Stream::toList);
            observation.value("count", count);
            observation.rows("stream", streamed, ties);
            long exported;
            observation.bounds(2, sourceRows);
            observation.beginPage(2);
            try {
                exported = executor.export(query, ExportOptions.of(2), page -> {
                    observation.endPage();
                    observation.beginPage(2);
                    visited.addAll(page);
                    return page;
                }, handedOn::add);
            } finally {
                observation.endPage();
            }
            observation.value("export.count", exported);
            if (count != streamed.size() || count != visited.size() || count != handedOn.size()) {
                throw new AssertionError("count/stream/export disagree: " + binding);
            }
            for (CountMode mode : new CountMode[] {CountMode.NO_COUNT, CountMode.COUNT}) {
                var related = page(executor, query, binding.page(), binding, mode, observation, callbacks);
                if (!related.content().equals(first.content()) || related.hasNext() != first.hasNext()) {
                    throw new AssertionError("hasNext/rows disagree across count modes: " + binding);
                }
            }
        } else if (binding.operation() == Operation.EXPORT_FAILURE) {
            observation.bounds(2, sourceRows);
            observation.beginPage(2);
            try {
                executor.export(query, ExportOptions.of(2), page -> {
                    observation.endPage();
                    observation.beginPage(2);
                    visited.addAll(page);
                    return page;
                }, row -> {
                    if (handedOn.size() == 3) {
                        throw new SinkFailure();
                    }
                    handedOn.add(row);
                });
            } finally {
                observation.endPage();
            }
        }
    }

    private Slice<Entry> page(ModelQueryExecutor<GeneratedEntities.Order> executor,
            ModelQuery<GeneratedEntities.Order, ?, Entry> query, int page, Binding binding, CountMode mode,
            DifferentialObservation observation, List<Object> callbacks) {
        int dataBound = binding.size() + (mode == CountMode.NO_COUNT ? 1 : 0);
        observation.bounds(dataBound, sourceRows, binding.shape() == Shape.KEY_FIRST ? 7 : Integer.MAX_VALUE);
        observation.beginPage(dataBound * (binding.shape() == Shape.KEY_FIRST ? 2 : 1));
        int start = callbacks.size();
        try {
            var result = executor.page(query, PageSpec.of(page, binding.size()), mode);
            var events = callbacks.subList(start, callbacks.size());
            var mapped = events.stream().filter(event -> ((List<?>) event).get(0).equals("afterMap"))
                    .map(event -> ((List<?>) event).get(1)).toList();
            int probe = mode == CountMode.NO_COUNT && result.hasNext() ? 1 : 0;
            if (mapped.size() != result.content().size() + probe
                    || !mapped.subList(0, result.content().size()).equals(result.content())) {
                throw new AssertionError("afterMap must run once per read row (NO_COUNT includes its probe): page="
                        + page + " mode=" + mode + " mapped=" + mapped + " content=" + result.content());
            }
            checkEnrichers(result.content().size(), query.fetch().map(plan -> plan.enrichers().size()).orElse(0),
                    events);
            return result;
        } finally {
            observation.endPage();
        }
    }

    static void checkEnrichers(int rows, int declared, List<Object> events) {
        var enrichers = events.stream().map(event -> ((List<?>) event).get(0))
                .filter(event -> !event.equals("afterMap")).toList();
        var expected = java.util.stream.IntStream.rangeClosed(1, declared)
                .mapToObj(index -> "enrich-" + index).toList();
        if ((rows > 0 || !enrichers.isEmpty()) && !enrichers.equals(expected)) {
            throw new AssertionError("enricher declaration order: expected=" + expected + " observed=" + enrichers);
        }
    }

    private void record(DifferentialObservation observation, String name, Slice<Entry> slice,
            Function<Entry, ?> ties) {
        observation.rows(name + ".rows", slice.content(), ties);
        observation.value(name + ".total", slice.total().isPresent() ? slice.total().getAsLong() : null);
        observation.value(name + ".hasNext", slice.hasNext());
    }

    static final class SinkFailure extends RuntimeException {}

    @Override public void close() {
        factory.close();
    }
}
