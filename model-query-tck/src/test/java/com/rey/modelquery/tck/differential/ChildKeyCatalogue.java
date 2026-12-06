package com.rey.modelquery.tck.differential;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.DifferentialRenderHooks;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Child association keys, rendered both with and without the parent join. */
final class ChildKeyCatalogue implements AutoCloseable {
    enum Shape { ITEMS, ORDERS }
    record Child(Long id, Long parent) {}
    record Binding(Shape shape, List<Long> keys, boolean transaction) {}
    record Parent(Long id, List<Child> children) {}
    record FetchBinding(int size, int page, boolean transaction) {}
    private static final TableField<GeneratedEntities.Item, GeneratedEntities.Item> ITEMS =
            TableField.root(GeneratedEntities.Item.class);
    private static final TableField<GeneratedEntities.Item, GeneratedEntities.Order> ITEM_ORDER =
            TableField.join(ITEMS, "order", JoinType.LEFT);
    private static final ColumnField<Child, GeneratedEntities.Item, Long> ITEM_ID =
            ColumnField.of(Child.class, ITEMS, "id", Long.class);
    private static final ColumnField<Child, GeneratedEntities.Order, Long> ITEM_PARENT =
            ColumnField.of(Child.class, ITEM_ORDER, "id", Long.class);
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Order> ORDERS =
            TableField.root(GeneratedEntities.Order.class);
    private static final ColumnField<Parent, GeneratedEntities.Order, Long> PARENT_ID =
            ColumnField.of(Parent.class, ORDERS, "id", Long.class);
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Customer> ORDER_CUSTOMER =
            TableField.join(ORDERS, "customer", JoinType.LEFT);
    private static final ColumnField<Child, GeneratedEntities.Order, Long> ORDER_ID =
            ColumnField.of(Child.class, ORDERS, "id", Long.class);
    private static final ColumnField<Child, GeneratedEntities.Customer, Long> ORDER_PARENT =
            ColumnField.of(Child.class, ORDER_CUSTOMER, "id", Long.class);
    private final SessionFactory factory;
    private final GeneratedFixture fixture;
    private final int childKeyLimit;
    private DifferentialObservation active;
    private boolean fault;
    private final List<String> sql = new ArrayList<>();

    ChildKeyCatalogue(GeneratedFixture fixture) {
        this.fixture = fixture;
        var source = DifferentialObservation.dataSource(
                com.rey.modelquery.tck.col.JoinTestSupport.dataSource(fixture.database()), () -> active);
        StatementInspector inspector = statement -> {
            String lower = statement.toLowerCase(Locale.ROOT);
            if (lower.startsWith("select ") && (lower.contains(" from diff_item ")
                    || lower.contains(" from diff_order "))) {
                sql.add(lower);
                if (fault) return statement.replaceFirst("(?i)\\bin\\s*\\(", "not in (");
            }
            return statement;
        };
        factory = fixture.sessionFactory(source, Map.of(AvailableSettings.STATEMENT_INSPECTOR, inspector));
        childKeyLimit = GeneratedFixture.childKeyLimit(factory);
    }

    List<DifferentialRunner.Case> cases() {
        var bindings = new ArrayList<Binding>();
        for (boolean transaction : new boolean[] {false, true}) {
            for (List<Long> keys : List.of(List.of(1L), List.of(2L), List.of(3L), List.of(1L, 2L, 3L),
                    List.of(4L, 5L, 6L, 7L, 8L, 9L, 10L), List.of(999_998L),
                    java.util.stream.LongStream.rangeClosed(1, 64).boxed().toList())) {
                bindings.add(new Binding(Shape.ITEMS, keys, transaction));
            }
            for (List<Long> keys : List.of(List.of(1L), List.of(4L), List.of(1L, 4L),
                    List.of(4L, 5L, 6L, 7L, 8L, 9L, 10L))) {
                bindings.add(new Binding(Shape.ORDERS, keys, transaction));
            }
        }
        var cases = new ArrayList<>(bindings.stream().map(binding -> test(binding, false)).toList());
        for (int size : new int[] {1, 7, 64, 4096}) {
            for (boolean transaction : new boolean[] {false, true}) {
                cases.add(fetchCase(new FetchBinding(size, 0, transaction)));
            }
        }
        cases.add(fetchCase(new FetchBinding(7, 1, false)));
        cases.add(fetchCase(new FetchBinding(7, 10000, false)));
        for (boolean transaction : new boolean[] {false, true}) cases.add(exportCase(transaction));
        return List.copyOf(cases);
    }

    List<DifferentialRunner.Case> plantedFault() {
        return List.of(test(new Binding(Shape.ITEMS, List.of(2L), false), true));
    }

    private DifferentialRunner.Case test(Binding binding, boolean planted) {
        var reference = new DifferentialRunner.Path("parent join", DifferentialRunner.Expected.FALLBACK,
                () -> run(binding, true, false));
        var candidate = new DifferentialRunner.Path("child foreign key", DifferentialRunner.Expected.OPTIMISED,
                () -> run(binding, false, planted));
        return new DifferentialRunner.Case(binding + " child rows bounded by bound keys",
                reference, List.of(candidate));
    }

    private DifferentialRunner.Result run(Binding binding, boolean reference, boolean planted) {
        try (var observation = new DifferentialObservation(); var session = factory.openSession()) {
            active = observation;
            fault = planted;
            sql.clear();
            try {
                if (binding.transaction()) session.beginTransaction();
                var options = RenderOptions.portable().withMetamodel(session.getMetamodel()).withInlinesValues(false);
                if (reference) options = DifferentialRenderHooks.joinParent(options);
                String table = binding.shape() == Shape.ITEMS ? "diff_item" : "diff_order";
                observation.childBound("from " + table, fixture.childCounts(table), childKeyLimit,
                        reference ? (binding.shape() == Shape.ITEMS ? "diff_order" : "diff_customer") : null);
                if (binding.shape() == Shape.ITEMS) {
                    var query = ModelQuery.builder(ITEMS, row -> new Child(row.get(ITEM_ID), row.get(ITEM_PARENT)))
                            .select(SelectSet.of(ITEM_ID, ITEM_PARENT))
                            .where(f -> f.in(ITEM_PARENT, binding.keys())).orderBy(ITEM_ID.asc()).build();
                    var built = DifferentialRenderHooks.childQuery(query, session.getCriteriaBuilder(), options,
                            ITEM_PARENT);
                    observation.rows("children", session.createQuery(built.query()).getResultList().stream()
                            .map(built::map).toList(), null);
                } else {
                    var query = ModelQuery.builder(ORDERS, row -> new Child(row.get(ORDER_ID), row.get(ORDER_PARENT)))
                            .select(SelectSet.of(ORDER_ID, ORDER_PARENT))
                            .where(f -> f.in(ORDER_PARENT, binding.keys())).orderBy(ORDER_ID.asc()).build();
                    var built = DifferentialRenderHooks.childQuery(query, session.getCriteriaBuilder(), options,
                            ORDER_PARENT);
                    var children = session.createQuery(built.query()).getResultList().stream()
                            .map(built::map).toList();
                    if (children.stream().anyMatch(child -> child.id() <= 3)) {
                        throw new AssertionError("null, dangling or hidden customer matched a visible parent");
                    }
                    observation.rows("children", children, null);
                }
                String join = binding.shape() == Shape.ITEMS ? " join diff_order " : " join diff_customer ";
                if (sql.size() != 1 || sql.get(0).contains(join) != reference) {
                    throw new AssertionError("child key path: reference=" + reference + " sql=" + sql);
                }
                return new DifferentialRunner.Result(observation.snapshot(), List.of(reference));
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
                fault = false;
            }
        }
    }

    private DifferentialRunner.Case fetchCase(FetchBinding binding) {
        var reference = new DifferentialRunner.Path("fetch parent join", DifferentialRunner.Expected.FALLBACK,
                () -> runFetch(binding, true));
        var expected = binding.page() == 10000 ? DifferentialRunner.Expected.FALLBACK
                : DifferentialRunner.Expected.OPTIMISED;
        var candidate = new DifferentialRunner.Path("fetch child foreign key", expected,
                () -> runFetch(binding, false));
        return new DifferentialRunner.Case(binding + " child rows bounded by bound keys",
                reference, List.of(candidate));
    }

    private DifferentialRunner.Result runFetch(FetchBinding binding, boolean reference) {
        try (var observation = new DifferentialObservation(); var session = factory.openSession()) {
            active = observation;
            sql.clear();
            try {
                if (binding.transaction()) session.beginTransaction();
                var executor = ModelQueryExecutor.create(session, GeneratedEntities.Order.class,
                        ModelQueryConfig.defaults());
                if (reference) DifferentialHooks.joinChildKeyParent(executor);
                var query = fetchDefinition();
                observation.bounds(binding.size() + 1, 0);
                observation.childBound("from diff_item", fixture.childCounts("diff_item"), childKeyLimit,
                        reference ? "diff_order" : null);
                observation.beginPage(binding.size() + 1, fixture.parentPageKeys(binding.page(), binding.size()));
                var page = executor.page(query, PageSpec.of(binding.page(), binding.size()), CountMode.NO_COUNT);
                observation.endPage();
                observation.rows("parents", page.content(), null);
                observation.value("hasNext", page.hasNext());
                var childSql = sql.stream().filter(statement -> statement.contains(" from diff_item ")).toList();
                if (!page.content().isEmpty() && childSql.isEmpty()) {
                    throw new AssertionError("fetch had parents but no child query: " + binding + " sql=" + sql);
                }
                if (childSql.stream().anyMatch(statement -> statement.contains(" join diff_order ") != reference)) {
                    throw new AssertionError("fetch child join path: " + childSql);
                }
                return new DifferentialRunner.Result(observation.snapshot(), List.of(childSql.isEmpty() || reference));
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
            }
        }
    }

    private ModelQuery<GeneratedEntities.Order, ?, Parent> fetchDefinition() {
        ChildField<Parent, Child> children = new ChildField<>() {
            public String name() { return "items"; }
            public ColumnField<Parent, ?, ?> key() { return PARENT_ID; }
            public Optional<ColumnField<Child, ?, ?>> foreignKey() { return Optional.of(ITEM_PARENT); }
            public Optional<TableField<?, ?>> through() { return Optional.empty(); }
            public boolean isToMany() { return true; }
            public ModelQuery.Builder<?, ?, Child> query() {
                return ModelQuery.builder(ITEMS, row -> new Child(row.get(ITEM_ID), row.get(ITEM_PARENT)))
                .primaryKey(PrimaryKey.of(ITEM_ID));
            }
            public Parent with(Parent parent, List<Child> rows) { return new Parent(parent.id(), rows); }
        };
        var plan = FetchPlan.of(SelectSet.of(PARENT_ID))
                .child(children, FetchPlan.of(SelectSet.of(ITEM_ID)));
        return ModelQuery.builder(ORDERS, row -> new Parent(row.get(PARENT_ID), List.of()))
                .primaryKey(PrimaryKey.of(PARENT_ID)).where(f -> f.lte(PARENT_ID, 19L))
                .orderBy(PARENT_ID.asc()).fetch(plan).build();
    }

    private DifferentialRunner.Case exportCase(boolean transaction) {
        var reference = new DifferentialRunner.Path("export parent join", DifferentialRunner.Expected.FALLBACK,
                () -> runExport(transaction, true));
        var candidate = new DifferentialRunner.Path("export child foreign key", DifferentialRunner.Expected.OPTIMISED,
                () -> runExport(transaction, false));
        return new DifferentialRunner.Case("export transaction=" + transaction
                + " exportPage=2 child rows bounded by bound keys", reference, List.of(candidate));
    }

    private DifferentialRunner.Result runExport(boolean transaction, boolean reference) {
        try (var observation = new DifferentialObservation(); var session = factory.openSession()) {
            active = observation;
            sql.clear();
            try {
                if (transaction) session.beginTransaction();
                var executor = ModelQueryExecutor.create(session, GeneratedEntities.Order.class,
                        ModelQueryConfig.defaults());
                if (reference) DifferentialHooks.joinChildKeyParent(executor);
                observation.bounds(2, 0);
                observation.childBound("from diff_item", fixture.childCounts("diff_item"), childKeyLimit,
                        reference ? "diff_order" : null);
                var visited = new ArrayList<Parent>();
                var handed = new ArrayList<Parent>();
                int[] page = {0};
                observation.beginPage(2, fixture.parentPageKeys(page[0], 2));
                long exported;
                try {
                    exported = executor.export(fetchDefinition(), ExportOptions.of(2), rows -> {
                        observation.endPage();
                        observation.beginPage(2, fixture.parentPageKeys(++page[0], 2));
                        visited.addAll(rows);
                        return rows;
                    }, handed::add);
                } finally {
                    observation.endPage();
                }
                if (exported != 19 || !visited.equals(handed)) throw new AssertionError("export did not visit rows");
                var childSql = sql.stream().filter(statement -> statement.contains(" from diff_item ")).toList();
                if (childSql.isEmpty() || childSql.stream()
                        .anyMatch(statement -> statement.contains(" join diff_order ") != reference)) {
                    throw new AssertionError("export child join path: " + childSql);
                }
                observation.rows("visited", visited, null);
                observation.rows("handed", handed, null);
                observation.value("exported", exported);
                return new DifferentialRunner.Result(observation.snapshot(), List.of(reference));
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
            }
        }
    }

    @Override public void close() { factory.close(); }
}
