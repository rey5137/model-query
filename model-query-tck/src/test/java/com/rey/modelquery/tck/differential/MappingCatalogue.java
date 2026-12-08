package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.FLAT_AND_DIRECT_MAPPING;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Enricher;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.MapChildField;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValueChildField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.DifferentialDatabaseAssertions;
import com.rey.modelquery.tck.harness.TckTarget;
import jakarta.persistence.criteria.JoinType;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.hibernate.SessionFactory;

/** Flat and fetch-plan mapping compared with the retained-row mapper. */
final class MappingCatalogue implements AutoCloseable {
    enum Shape { ALL, EXISTING, MISSING, NULLS }
    record Entry(Long id, String status, String customer, Integer sort, BigDecimal amount,
            LocalDateTime time, Boolean visible) {}
    record Binding(Shape shape, int size, int page, boolean transaction, boolean direct, boolean relations) {}
    record Child(Long id, String code) {}
    record Tree(Long id, List<Child> children, List<String> tags, Map<String, String> labels) {
        Tree children(List<Child> rows) { return new Tree(id, rows, tags, labels); }
        Tree tags(List<String> rows) { return new Tree(id, children, rows, labels); }
        Tree labels(Map<String, String> rows) { return new Tree(id, children, tags, rows); }
    }
    record TreeBinding(int size, int page, boolean transaction) {}
    static final class SinkFailure extends RuntimeException {}
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Order> ROOT =
            TableField.root(GeneratedEntities.Order.class);
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Customer> CUSTOMER =
            TableField.join(ROOT, "customer", JoinType.LEFT);
    private static final ColumnField<Entry, GeneratedEntities.Order, Long> ID =
            ColumnField.of(Entry.class, ROOT, "id", Long.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, String> STATUS =
            ColumnField.of(Entry.class, ROOT, "status", String.class);
    private static final ColumnField<Entry, GeneratedEntities.Customer, String> CODE =
            ColumnField.of(Entry.class, CUSTOMER, "code", String.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Integer> SORT =
            ColumnField.of(Entry.class, ROOT, "sortKey", Integer.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, BigDecimal> AMOUNT =
            ColumnField.of(Entry.class, ROOT, "amount", BigDecimal.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, LocalDateTime> TIME =
            ColumnField.of(Entry.class, ROOT, "placedAt", LocalDateTime.class);
    private static final ColumnField<Entry, GeneratedEntities.Customer, Boolean> VISIBLE =
            ColumnField.of(Entry.class, CUSTOMER, "visible", Boolean.class);
    private static final SelectSet<Entry> SELECT = SelectSet.of(ID, STATUS, CODE, SORT, AMOUNT, TIME, VISIBLE);
    private static final ColumnField<Tree, GeneratedEntities.Order, Long> TREE_ID =
            ColumnField.of(Tree.class, ROOT, "id", Long.class);
    private static final TableField<GeneratedEntities.Item, GeneratedEntities.Item> ITEMS =
            TableField.root(GeneratedEntities.Item.class);
    private static final TableField<GeneratedEntities.Item, GeneratedEntities.Order> ITEM_ORDER =
            TableField.join(ITEMS, "order", JoinType.LEFT);
    private static final ColumnField<Child, GeneratedEntities.Item, Long> CHILD_ID =
            ColumnField.of(Child.class, ITEMS, "id", Long.class);
    private static final ColumnField<Child, GeneratedEntities.Item, String> CHILD_CODE =
            ColumnField.of(Child.class, ITEMS, "productCode", String.class);
    private static final ColumnField<Child, GeneratedEntities.Order, Long> CHILD_PARENT =
            ColumnField.of(Child.class, ITEM_ORDER, "id", Long.class);
    private final SessionFactory factory;
    private final GeneratedFixture fixture;
    private final int childKeyLimit;
    private final int sourceRows;
    private DifferentialObservation active;

    MappingCatalogue(GeneratedFixture fixture) {
        this.fixture = fixture;
        sourceRows = fixture.scale().orders;
        var source = DifferentialObservation.dataSource(
                com.rey.modelquery.tck.col.JoinTestSupport.dataSource(fixture.database()), () -> active);
        factory = fixture.sessionFactory(source, java.util.Map.of());
        childKeyLimit = GeneratedFixture.childKeyLimit(factory);
    }

    List<DifferentialRunner.Case> cases() {
        var bindings = new ArrayList<Binding>();
        for (Shape shape : Shape.values()) {
            for (boolean direct : new boolean[] {false, true}) {
                for (int size : new int[] {1, 7, 64, 4096}) {
                    for (boolean transaction : new boolean[] {false, true}) {
                        bindings.add(new Binding(shape, size, 0, transaction, direct, false));
                    }
                }
                for (int page : new int[] {1, 2, 10000}) {
                    bindings.add(new Binding(shape, 7, page, false, direct, false));
                }
            }
        }
        for (boolean transaction : new boolean[] {false, true}) {
            bindings.add(new Binding(Shape.ALL, 7, 0, transaction, false, true));
            bindings.add(new Binding(Shape.ALL, 7, 0, transaction, true, true));
        }
        var cases = new ArrayList<>(bindings.stream().map(binding -> test(binding, false)).toList());
        for (Shape shape : Shape.values()) {
            for (boolean direct : new boolean[] {false, true}) {
                for (boolean transaction : new boolean[] {false, true}) {
                    for (int size : new int[] {1, 2, 3, 4, 5, 7, 8, 16, 32, 64, 4096, 5000}) {
                        cases.add(listCase(new Binding(shape, size, 0, transaction, direct, false), false));
                    }
                }
            }
        }
        for (int size : new int[] {1, 7, 64, 4096}) {
            for (boolean transaction : new boolean[] {false, true}) {
                cases.add(treeCase(new TreeBinding(size, 0, transaction)));
            }
        }
        cases.add(treeCase(new TreeBinding(7, 10000, false)));
        for (boolean direct : new boolean[] {false, true}) {
            for (boolean transaction : new boolean[] {false, true}) {
                cases.add(exportFailureCase(direct, transaction));
            }
        }
        return List.copyOf(cases);
    }

    List<DifferentialRunner.Case> plantedFault() {
        return List.of(listCase(new Binding(Shape.ALL, 7, 0, false, true, false), true));
    }

    private DifferentialRunner.Case test(Binding binding, boolean planted) {
        var failure = expectedFailure(fixture.database().target(), binding);
        var reference = new DifferentialRunner.Path("mapAll", DifferentialRunner.Expected.FALLBACK,
                failure, () -> run(binding, true, false));
        var candidate = new DifferentialRunner.Path("page mapAll",
                DifferentialRunner.Expected.FALLBACK, failure, () -> run(binding, false, planted));
        return new DifferentialRunner.Case("mapping " + binding.shape(),
                binding + " sourceRows=" + sourceRows + " exportPage=2",
                reference, List.of(candidate));
    }

    static Class<? extends Throwable> expectedFailure(TckTarget target, Binding binding) {
        return DifferentialDatabaseAssertions.relationStreamingRequiresTransaction(target)
                && binding.relations() && !binding.transaction()
                ? ModelQueryExecutionException.class : null;
    }

    private DifferentialRunner.Result run(Binding binding, boolean reference, boolean planted) {
        var callbacks = new ArrayList<Object>();
        var paths = new ArrayList<Boolean>();
        try (var observation = new DifferentialObservation(); var session = factory.openSession()) {
            active = observation;
            try {
                if (binding.transaction()) session.beginTransaction();
                var trace = new TupleFault(planted);
                var executor = ModelQueryExecutor.create(trace.wrap(session),
                        GeneratedEntities.Order.class,
                        ModelQueryConfig.defaults());
                if (reference) executor = DifferentialHooks.reference(executor, FLAT_AND_DIRECT_MAPPING);
                var query = definition(binding, callbacks);
                observation.bounds(binding.size() + 1, sourceRows);
                boolean traverse = binding.shape() == Shape.ALL && binding.page() == 0 && !binding.relations();
                for (int number = binding.page(); number < binding.page() + 4096; number++) {
                    int start = callbacks.size();
                    observation.beginPage(binding.size() + 1);
                    trace.clear();
                    var page = executor.page(query, PageSpec.of(number, binding.size()), CountMode.NO_COUNT);
                    paths.add(trace.fallback("mapAll"));
                    observation.endPage();
                    String suffix = number == binding.page() ? "" : "-" + number;
                    observation.rows("page" + suffix, page.content(), null);
                    observation.value("hasNext" + suffix, page.hasNext());
                    var events = callbacks.subList(start, callbacks.size());
                    long mapped = events.stream().filter(e -> ((List<?>) e).get(0).equals("afterMap")).count();
                    if (mapped != page.content().size() + (page.hasNext() ? 1 : 0)) {
                        throw new AssertionError("afterMap was not called once per read row: " + binding);
                    }
                    InlineCountCatalogue.checkEnrichers(page.content().size(),
                            binding.direct() && !binding.relations() ? 2 : 0, events);
                    if (!traverse || !page.hasNext()) break;
                    if (number == binding.page() + 4095) throw new AssertionError("mapping traversal exceeded 4096");
                }
                if (binding.relations()) {
                    observation.bounds(sourceRows, sourceRows);
                    trace.clear();
                    if (expectedFailure(fixture.database().target(), binding) != null) {
                        var selected = executor;
                        observation.expectStreamingRefusal(
                                () -> selected.stream(query, Limit.unlimited(), java.util.stream.Stream::toList));
                        return new DifferentialRunner.Result(observation.snapshot(), List.copyOf(paths));
                    }
                    var streamed = executor.stream(query, Limit.unlimited(), java.util.stream.Stream::toList);
                    trace.streamPath(reference);
                    observation.rows("stream", streamed, null);
                    observation.bounds(2, sourceRows);
                    var exported = new ArrayList<Entry>();
                    trace.clear();
                    observation.beginPage(2);
                    try {
                        executor.export(query, ExportOptions.of(2), part -> {
                            observation.endPage();
                            paths.add(trace.fallback("exportByOffset"));
                            trace.clear();
                            observation.beginPage(2);
                            return part;
                        }, exported::add);
                    } finally {
                        observation.endPage();
                    }
                    observation.rows("export", exported, null);
                    if (!streamed.equals(exported)) throw new AssertionError("stream/export mismatch");
                }
                observation.value("callbacks", callbacks);
                return new DifferentialRunner.Result(observation.snapshot(), paths);
            } catch (RuntimeException failure) {
                if (planted) throw failure;
                if (expectedFailure(fixture.database().target(), binding) != null) {
                    throw new AssertionError("unexpected PostgreSQL streaming failure", failure);
                }
                observation.failed(failure);
                return new DifferentialRunner.Result(observation.snapshot(), List.copyOf(paths));
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
            }
        }
    }

    private DifferentialRunner.Case listCase(Binding binding, boolean planted) {
        var reference = new DifferentialRunner.Path("list mapAll", DifferentialRunner.Expected.FALLBACK,
                () -> runList(binding, true, planted));
        var candidate = new DifferentialRunner.Path(binding.direct() ? "list mapFetch" : "list mapFlat",
                DifferentialRunner.Expected.OPTIMISED, () -> runList(binding, false, planted));
        return new DifferentialRunner.Case("list mapping " + binding.shape(), binding.toString(),
                reference, List.of(candidate));
    }

    private DifferentialRunner.Result runList(Binding binding, boolean reference, boolean planted) {
        var callbacks = new ArrayList<Object>();
        try (var observation = new DifferentialObservation(); var session = factory.openSession()) {
            active = observation;
            try {
                if (binding.transaction()) session.beginTransaction();
                var trace = new TupleFault(planted);
                var executor = ModelQueryExecutor.create(trace.wrap(session), GeneratedEntities.Order.class,
                        ModelQueryConfig.defaults());
                if (reference) executor = DifferentialHooks.reference(executor, FLAT_AND_DIRECT_MAPPING);
                var query = definition(binding, callbacks);
                observation.bounds(binding.size(), sourceRows);
                var rows = executor.list(query, Limit.of(binding.size()));
                observation.rows("page", rows, null);
                observation.value("callbacks", callbacks);
                return new DifferentialRunner.Result(observation.snapshot(),
                        List.of(trace.fallback(reference ? "mapAll" : binding.direct() ? "mapFetch" : "mapFlat")));
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
            }
        }
    }

    private DifferentialRunner.Case exportFailureCase(boolean direct, boolean transaction) {
        var reference = new DifferentialRunner.Path("mapAll export failure", DifferentialRunner.Expected.FALLBACK,
                SinkFailure.class, () -> runExportFailure(direct, transaction, true));
        var candidate = new DifferentialRunner.Path("export failure mapAll", DifferentialRunner.Expected.FALLBACK,
                SinkFailure.class, () -> runExportFailure(direct, transaction, false));
        return new DifferentialRunner.Case("mapping partial export", "direct=" + direct + " transaction=" + transaction
                + " exportPage=2", reference, List.of(candidate));
    }

    private DifferentialRunner.Result runExportFailure(boolean direct, boolean transaction, boolean reference) {
        var events = new ArrayList<Object>();
        var visited = new ArrayList<Entry>();
        var handed = new ArrayList<Entry>();
        var paths = new ArrayList<Boolean>();
        try (var observation = new DifferentialObservation(); var session = factory.openSession()) {
            active = observation;
            try {
                if (transaction) session.beginTransaction();
                var trace = new TupleFault(false);
                var executor = ModelQueryExecutor.create(trace.wrap(session), GeneratedEntities.Order.class,
                        ModelQueryConfig.defaults());
                if (reference) executor = DifferentialHooks.reference(executor, FLAT_AND_DIRECT_MAPPING);
                var query = definition(new Binding(Shape.ALL, 7, 0, transaction, direct, false), events);
                observation.bounds(2, sourceRows);
                observation.beginPage(2);
                try {
                    executor.export(query, ExportOptions.of(2), rows -> {
                        observation.endPage();
                        paths.add(trace.fallback("exportByOffset"));
                        trace.clear();
                        observation.beginPage(2);
                        visited.addAll(rows);
                        return rows;
                    }, row -> {
                        if (handed.size() == 3) throw new SinkFailure();
                        handed.add(row);
                    });
                    throw new AssertionError("export did not propagate the sink failure");
                } catch (SinkFailure failure) {
                    observation.failed(failure);
                } finally {
                    observation.endPage();
                }
                if (visited.size() != 4 || handed.size() != 3) {
                    throw new AssertionError("export lost partial progress");
                }
                observation.rows("visited", visited, null);
                observation.rows("handed", handed, null);
                observation.value("callbacks", events);
                return new DifferentialRunner.Result(observation.snapshot(), paths);
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
            }
        }
    }

    private DifferentialRunner.Case treeCase(TreeBinding binding) {
        var reference = new DifferentialRunner.Path("mapAll children", DifferentialRunner.Expected.FALLBACK,
                () -> runTree(binding, true));
        var candidate = new DifferentialRunner.Path("page mapAll children", DifferentialRunner.Expected.FALLBACK,
                () -> runTree(binding, false));
        return new DifferentialRunner.Case("mapping nested children", binding + " child rows bounded by bound keys",
                reference, List.of(candidate));
    }

    private DifferentialRunner.Result runTree(TreeBinding binding, boolean reference) {
        var events = new ArrayList<String>();
        try (var observation = new DifferentialObservation(); var session = factory.openSession()) {
            active = observation;
            try {
                if (binding.transaction()) session.beginTransaction();
                var trace = new TupleFault(false);
                var executor = ModelQueryExecutor.create(trace.wrap(session), GeneratedEntities.Order.class,
                        ModelQueryConfig.defaults());
                if (reference) executor = DifferentialHooks.reference(executor, FLAT_AND_DIRECT_MAPPING);
                var query = treeDefinition(events);
                observation.bounds(binding.size() + 1, 0);
                observation.childBound("from diff_item", fixture.childCounts("diff_item"), childKeyLimit);
                observation.childBound("join diff_order_tags", fixture.childCounts("diff_order_tags"), childKeyLimit);
                observation.childBound("join diff_order_labels",
                        fixture.childCounts("diff_order_labels"), childKeyLimit);
                observation.beginPage(binding.size() + 1, fixture.parentPageKeys(binding.page(), binding.size()));
                var page = executor.page(query, PageSpec.of(binding.page(), binding.size()), CountMode.NO_COUNT);
                observation.endPage();
                observation.rows("parents", page.content(), null);
                observation.value("hasNext", page.hasNext());
                observation.value("callbacks", events);
                long mapped = events.stream().filter(event -> event.equals("afterMap")).count();
                if (mapped != page.content().size() + (page.hasNext() ? 1 : 0)) {
                    throw new AssertionError("afterMap count for tree " + binding + ": " + events);
                }
                var enrichers = events.stream().filter(event -> event.startsWith("enrich")).toList();
                if (!page.content().isEmpty() && !enrichers.equals(List.of("enrich-1", "enrich-2"))) {
                    throw new AssertionError("enricher order " + events);
                }
                if (binding.page() == 0 && binding.size() >= 7) {
                    Tree second = page.content().get(1);
                    Tree third = page.content().get(2);
                    if (!second.tags().equals(List.of("same", "same", "z"))
                            || !second.labels().equals(Map.of("label-1", "value-1", "label-2", "value-2"))
                            || third.children().size() < 2000) {
                        throw new AssertionError("fixture child coverage: " + second + " third="
                                + third.children().size());
                    }
                }
                return new DifferentialRunner.Result(observation.snapshot(), List.of(trace.fallback("mapAll")));
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
            }
        }
    }

    private ModelQuery<GeneratedEntities.Order, ?, Tree> treeDefinition(List<String> events) {
        ChildField<Tree, Child> children = new ChildField<>() {
            public String name() { return "items"; }
            public ColumnField<Tree, ?, ?> key() { return TREE_ID; }
            public Optional<ColumnField<Child, ?, ?>> foreignKey() { return Optional.of(CHILD_PARENT); }
            public Optional<TableField<?, ?>> through() { return Optional.empty(); }
            public boolean isToMany() { return true; }
            public ModelQuery.Builder<?, ?, Child> query() {
                return ModelQuery.builder(ITEMS, row -> new Child(row.get(CHILD_ID), row.get(CHILD_CODE)))
                        .primaryKey(PrimaryKey.of(CHILD_ID));
            }
            public Tree with(Tree parent, List<Child> rows) { return parent.children(rows); }
        };
        ValueChildField<Tree, String> tags = new ValueChildField<>() {
            public String name() { return "tags"; }
            public ColumnField<Tree, ?, ?> key() { return TREE_ID; }
            public TableField<?, ?> owner() { return ROOT; }
            public String attribute() { return "tags"; }
            public Class<String> elementType() { return String.class; }
            public boolean isOrdered() { return false; }
            public boolean ordersByValue() { return true; }
            public Tree with(Tree parent, List<String> rows) { return parent.tags(rows); }
        };
        MapChildField<Tree, String, String> labels = new MapChildField<>() {
            public String name() { return "labels"; }
            public ColumnField<Tree, ?, ?> key() { return TREE_ID; }
            public TableField<?, ?> owner() { return ROOT; }
            public String attribute() { return "labels"; }
            public Class<String> keyType() { return String.class; }
            public Class<String> valueType() { return String.class; }
            public Tree with(Tree parent, Map<String, String> rows) { return parent.labels(rows); }
        };
        var plan = FetchPlan.of(SelectSet.of(TREE_ID))
                .child(children, FetchPlan.of(SelectSet.of(CHILD_ID, CHILD_CODE)),
                        child -> child.orderBy(CHILD_CODE.asc().nullsFirst()))
                .values(tags).map(labels)
                .enrich(Enricher.of(rows -> { events.add("enrich-1"); return rows; }))
                .enrich(Enricher.of(rows -> { events.add("enrich-2"); return rows; }));
        return ModelQuery.builder(ROOT, row -> new Tree(row.get(TREE_ID), List.of(), List.of(), Map.of()))
                .primaryKey(PrimaryKey.of(TREE_ID)).where(f -> f.lte(TREE_ID, 19L)).orderBy(TREE_ID.asc())
                .afterMap((model, row) -> events.add("afterMap")).fetch(plan).build();
    }

    private ModelQuery<GeneratedEntities.Order, ?, Entry> definition(Binding binding, List<Object> callbacks) {
        var builder = ModelQuery.builder(ROOT, row -> new Entry(row.get(ID), row.get(STATUS), row.get(CODE),
                        row.get(SORT), row.get(AMOUNT), row.get(TIME), row.get(VISIBLE)))
                .select(SELECT).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc())
                .afterMap((model, row) -> callbacks.add(List.of("afterMap", model)));
        switch (binding.shape()) {
            case ALL -> builder = builder.where(f -> f.lte(ID, 19L));
            case EXISTING -> builder = builder.where(f -> f.eq(STATUS, "status-0"));
            case MISSING -> builder = builder.where(f -> f.eq(STATUS, "missing"));
            case NULLS -> builder = builder.where(f -> f.isNull(STATUS));
        }
        if (binding.direct()) {
            if (binding.relations()) return builder.fetch(FetchPlan.of(SELECT)).build();
            var plan = FetchPlan.of(SELECT)
                    .enrich(Enricher.of(rows -> {
                        callbacks.add(List.of("enrich-1", List.copyOf(rows))); return rows; }))
                    .enrich(Enricher.of(rows -> {
                        callbacks.add(List.of("enrich-2", List.copyOf(rows))); return rows; }));
            return builder.fetch(plan).build();
        }
        return builder.build();
    }

    @Override public void close() { factory.close(); }
}
