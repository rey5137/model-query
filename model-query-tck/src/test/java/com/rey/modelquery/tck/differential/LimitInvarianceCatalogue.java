package com.rey.modelquery.tck.differential;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.fch.FetchTestSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.LongStream;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** The same definitions survive narrower statement limits and different key batch sizes. */
final class LimitInvarianceCatalogue implements AutoCloseable {
    enum Operation { BY_KEYS, CHILD, KEYS_FIRST, IN }
    record Entry(Long id, Integer sort, List<Child> children) {}
    record Child(Long id, Long parent) {}
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Order> ORDERS =
            TableField.root(GeneratedEntities.Order.class);
    private static final TableField<GeneratedEntities.Item, GeneratedEntities.Item> ITEMS =
            TableField.root(GeneratedEntities.Item.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Long> ID =
            ColumnField.of(Entry.class, ORDERS, "id", Long.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Integer> SORT =
            ColumnField.of(Entry.class, ORDERS, "sortKey", Integer.class);
    private static final ColumnField<Child, GeneratedEntities.Item, Long> CHILD_ID =
            ColumnField.of(Child.class, ITEMS, "id", Long.class);
    private static final ColumnField<Child, GeneratedEntities.Order, Long> PARENT = ColumnField.of(Child.class,
            TableField.join(ITEMS, "order", jakarta.persistence.criteria.JoinType.LEFT), "id", Long.class);
    private static final List<Long> KEYS = LongStream.rangeClosed(1, 19).boxed().toList();
    private final GeneratedFixture fixture;
    private final SessionFactory factory;
    private final Map<Integer, ModelQueryConfig> configs;
    private final List<String> statements = new ArrayList<>();
    private DifferentialObservation active;

    LimitInvarianceCatalogue(GeneratedFixture fixture) {
        this.fixture = fixture;
        var source = DifferentialObservation.dataSource(JoinTestSupport.dataSource(fixture.database()), () -> active);
        StatementInspector inspector = sql -> { statements.add(sql); return sql; };
        factory = fixture.sessionFactory(source, Map.of("hibernate.session_factory.statement_inspector", inspector));
        var values = new java.util.LinkedHashMap<Integer, ModelQueryConfig>();
        for (int limit : new int[] {1, 2, 4, 8}) {
            values.put(limit, ModelQueryConfig.defaults().primaryKeyFirstBatchSize(limit)
                    .vendorProfiles(List.of(FetchTestSupport.limited(fixture.database(), limit))));
        }
        values.put(101, values.get(8).primaryKeyFirstBatchSize(1));
        values.put(102, values.get(8).primaryKeyFirstBatchSize(2));
        configs = Map.copyOf(values);
    }

    List<DifferentialRunner.Case> cases() {
        var cases = new ArrayList<DifferentialRunner.Case>();
        for (var operation : Operation.values()) {
            for (boolean transaction : List.of(false, true)) {
                var reference = new DifferentialRunner.Path("clamp 8", DifferentialRunner.Expected.FALLBACK,
                        () -> run(operation, transaction, 8));
                var paths = new ArrayList<DifferentialRunner.Path>();
                for (int limit : new int[] {1, 2, 4}) {
                    paths.add(new DifferentialRunner.Path("lowered clamp " + limit,
                            DifferentialRunner.Expected.FALLBACK, () -> run(operation, transaction, limit)));
                }
                if (operation == Operation.KEYS_FIRST) {
                    for (int batch : new int[] {101, 102}) {
                        paths.add(new DifferentialRunner.Path("batch " + (batch - 100) + " at clamp 8",
                                DifferentialRunner.Expected.FALLBACK, () -> run(operation, transaction, batch)));
                    }
                }
                cases.add(new DifferentialRunner.Case("limit invariance " + operation, "transaction=" + transaction,
                        reference, paths));
            }
        }
        return List.copyOf(cases);
    }

    int boundaryCases() {
        int nativeLimit = GeneratedFixture.childKeyLimit(factory);
        int cases = 0;
        for (int limit : new int[] {4, nativeLimit}) {
            for (int size : new int[] {limit - 1, limit, limit + 1}) {
                var observation = new DifferentialObservation();
                try (observation; var session = factory.openSession()) {
                    active = observation;
                    var executor = ModelQueryExecutor.create(session, GeneratedEntities.Order.class,
                            limit == nativeLimit ? ModelQueryConfig.defaults() : configs.get(limit));
                    observation.bounds(19, 0, limit);
                    statements.clear();
                    var keys = LongStream.rangeClosed(1, size).boxed().toList();
                    var rows = executor.byKeys(definition(Operation.BY_KEYS), keys);
                    var expected = LongStream.rangeClosed(1, Math.min(size, 19)).boxed().toList();
                    if (!new ArrayList<>(rows.keySet()).equals(expected)) throw new AssertionError("boundary values");
                    checkBoundaryStatements(statements, size, limit);
                    if (!observation.snapshot().violations().isEmpty()) {
                        throw new AssertionError(observation.snapshot().violations());
                    }
                    cases++;
                } finally {
                    active = null;
                }
            }
        }
        return cases;
    }

    private DifferentialRunner.Result run(Operation operation, boolean transaction, int setting) {
        int limit = setting > 100 ? setting - 100 : setting;
        var observation = new DifferentialObservation();
        try (observation; var session = factory.openSession()) {
            active = observation;
            try {
                if (transaction) session.beginTransaction();
                var executor = ModelQueryExecutor.create(session, GeneratedEntities.Order.class, configs.get(setting));
                var query = definition(operation);
                observation.bounds(19, 0, operation == Operation.IN ? Integer.MAX_VALUE : limit);
                if (operation == Operation.CHILD) {
                    observation.childBound("diff_item", fixture.childCounts("diff_item"), limit);
                }
                statements.clear();
                observation.beginPage(operation == Operation.KEYS_FIRST ? 18 : 19, Set.copyOf(KEYS));
                switch (operation) {
                    case BY_KEYS -> {
                        var keys = new ArrayList<>(KEYS);
                        java.util.Collections.reverse(keys);
                        keys.addAll(List.of(19L, 999_999L));
                        var rows = executor.byKeys(query, keys);
                        observation.value("rows", rows);
                        observation.value("order", new ArrayList<>(rows.keySet()));
                        int chunks = (20 + limit - 1) / limit;
                        if (statements.size() != chunks) {
                            throw new AssertionError("byKeys chunks: " + statements.size());
                        }
                    }
                    case CHILD, IN -> observation.value("rows", executor.list(query, Limit.of(19)));
                    case KEYS_FIRST -> {
                        var page = executor.page(query, PageSpec.ofOffset(8, 8), CountMode.NO_COUNT);
                        observation.value("rows", page.content());
                        observation.value("next", page.hasNext());
                    }
                }
                observation.endPage();
                checkKeyLists(statements, limit);
                return new DifferentialRunner.Result(observation.snapshot(), List.of(true));
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
            }
        }
    }

    static void checkBoundaryStatements(List<String> statements, int size, int limit) {
        if (statements.size() != (size + limit - 1) / limit) {
            throw new AssertionError("boundary chunk count: " + statements.size());
        }
        int total = 0;
        for (var sql : statements) {
            int from = sql.indexOf(" in (") + 5;
            int end = sql.indexOf(')', from);
            if (from < 5 || end < from) throw new AssertionError("no boundary key list");
            int binds = (int) sql.substring(from, end).chars().filter(c -> c == '?').count();
            if (binds > limit) throw new AssertionError("boundary key binds: " + binds);
            total += binds;
        }
        if (total != size) throw new AssertionError("boundary keys truncated: " + total);
    }

    static void checkKeyLists(List<String> statements, int limit) {
        int lists = 0;
        for (var sql : statements) {
            var in = java.util.regex.Pattern.compile("(?i)\\bin\\s*\\((\\?(?:,\\?)*)\\)").matcher(sql);
            while (in.find()) {
                int size = (int) in.group(1).chars().filter(c -> c == '?').count();
                if (size > limit) throw new AssertionError("IN size " + size + " exceeds " + limit);
                lists++;
            }
        }
        if (lists == 0) throw new AssertionError("no key list was checked");
    }

    private static ModelQuery<GeneratedEntities.Order, Long, Entry> definition(Operation operation) {
        var builder = ModelQuery.builder(ORDERS, row -> new Entry(row.get(ID), row.get(SORT), List.of()))
                .select(SelectSet.of(ID, SORT)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc())
                .where(f -> f.lte(ID, 19L));
        if (operation == Operation.IN) return builder.where(f -> f.in(ID, KEYS)).build();
        if (operation == Operation.KEYS_FIRST) {
            return builder.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        }
        if (operation == Operation.CHILD) {
            ChildField<Entry, Child> child = new ChildField<>() {
                public String name() { return "items"; }
                public ColumnField<Entry, ?, ?> key() { return ID; }
                public Optional<ColumnField<Child, ?, ?>> foreignKey() { return Optional.of(PARENT); }
                public Optional<TableField<?, ?>> through() { return Optional.empty(); }
                public boolean isToMany() { return true; }
                public ModelQuery.Builder<?, ?, Child> query() {
                    return ModelQuery.builder(ITEMS, row -> new Child(row.get(CHILD_ID), row.get(PARENT)))
                            .primaryKey(PrimaryKey.of(CHILD_ID)).orderBy(CHILD_ID.asc());
                }
                public Entry with(Entry parent, List<Child> children) {
                    return new Entry(parent.id(), parent.sort(), children);
                }
            };
            builder = builder.fetch(FetchPlan.of(SelectSet.of(ID, SORT))
                    .child(child, FetchPlan.of(SelectSet.of(CHILD_ID))));
        }
        return builder.build();
    }

    @Override public void close() { factory.close(); }
}
