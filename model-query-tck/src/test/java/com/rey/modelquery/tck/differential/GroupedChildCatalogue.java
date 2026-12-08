package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.KEY_GROUPS;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.hibernate.SessionFactory;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;

/** Catch-all child rounds: to-one recovery and to-many assume-in-range with a grouping rule. */
final class GroupedChildCatalogue implements AutoCloseable {
    record Child(Long id, Long parent) {}
    record Parent(Long id, List<Child> children) {}
    enum Operation { LIST, BY_KEYS, ONE }
    record Binding(boolean many, KeyGroupCatalogue.Ending ending, boolean outside,
            boolean single, boolean transaction, Operation operation) {}
    private static final QueryParam<Long> FROM = QueryParam.of("childFrom", Long.class);
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Order> ORDERS =
            TableField.root(GeneratedEntities.Order.class);
    private static final TableField<GeneratedEntities.Item, GeneratedEntities.Item> ITEMS =
            TableField.root(GeneratedEntities.Item.class);
    private static final TableField<GeneratedEntities.Customer, GeneratedEntities.Customer> CUSTOMERS =
            TableField.root(GeneratedEntities.Customer.class);
    private static final ColumnField<Parent, GeneratedEntities.Order, Long> ORDER_PARENT_ID =
            ColumnField.of(Parent.class, ORDERS, "id", Long.class);
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Customer> CUSTOMER =
            TableField.join(ORDERS, "secondCustomer", jakarta.persistence.criteria.JoinType.LEFT);
    private static final ColumnField<Child, GeneratedEntities.Item, Long> ITEM_ID =
            ColumnField.of(Child.class, ITEMS, "id", Long.class);
    private static final ColumnField<Child, GeneratedEntities.Customer, Long> CUSTOMER_ID =
            ColumnField.of(Child.class, CUSTOMERS, "id", Long.class);
    private static final ColumnField<Child, GeneratedEntities.Order, Long> ITEM_PARENT = ColumnField.of(Child.class,
            TableField.join(ITEMS, "order", jakarta.persistence.criteria.JoinType.LEFT), "id", Long.class);
    private final GeneratedFixture fixture;
    private final SessionFactory factory;
    private final List<KeyGroupCatalogue.Statement> statements = new ArrayList<>();
    private DifferentialObservation active;

    GroupedChildCatalogue(GeneratedFixture fixture) {
        this.fixture = fixture;
        var source = DifferentialObservation.dataSource(
                com.rey.modelquery.tck.col.JoinTestSupport.dataSource(fixture.database()), () -> active);
        var traced = ProxyDataSourceBuilder.create(source).listener(new QueryExecutionListener() {
            @Override public void beforeQuery(ExecutionInfo execution, List<QueryInfo> queries) {
                for (var query : queries) {
                    String sql = query.getQuery().toLowerCase(java.util.Locale.ROOT);
                    if (!sql.contains(".id>=?")) continue;
                    var parameters = new java.util.LinkedHashMap<Integer, Object>();
                    for (var batch : query.getParametersList()) {
                        for (var operation : batch) {
                            var args = operation.getArgs();
                            if (args.length >= 2 && args[0] instanceof Integer index) parameters.put(index, args[1]);
                        }
                    }
                    statements.add(new KeyGroupCatalogue.Statement(sql, parameters));
                }
            }
            @Override public void afterQuery(ExecutionInfo execution, List<QueryInfo> queries) {}
        }).build();
        factory = fixture.sessionFactory(traced, Map.of());
    }

    List<DifferentialRunner.Case> cases() {
        var cases = new ArrayList<DifferentialRunner.Case>();
        for (boolean many : new boolean[] {false, true}) {
            for (var ending : KeyGroupCatalogue.Ending.values()) {
                if (many && ending == KeyGroupCatalogue.Ending.VERIFY) continue;
                for (boolean outside : new boolean[] {false, true}) {
                    if (outside && (many || ending != KeyGroupCatalogue.Ending.VERIFY)) continue;
                    for (boolean single : new boolean[] {false, true}) {
                        for (boolean transaction : new boolean[] {false, true}) {
                            for (var operation : Operation.values()) {
                                cases.add(test(new Binding(many, ending, outside, single, transaction, operation)));
                            }
                        }
                    }
                }
            }
        }
        return List.copyOf(cases);
    }

    private DifferentialRunner.Case test(Binding binding) {
        var reference = new DifferentialRunner.Path("child always ungrouped", DifferentialRunner.Expected.FALLBACK,
                () -> run(binding, KeyGroupCatalogue.Leg.REFERENCE));
        boolean grouped = binding.operation() == Operation.ONE || binding.single()
                || binding.ending() != KeyGroupCatalogue.Ending.UNGROUP;
        var paths = new ArrayList<DifferentialRunner.Path>();
        paths.add(new DifferentialRunner.Path("child key groups", grouped ? DifferentialRunner.Expected.OPTIMISED
                : DifferentialRunner.Expected.FALLBACK, () -> run(binding, KeyGroupCatalogue.Leg.GROUPED)));
        if (binding.ending() == KeyGroupCatalogue.Ending.VERIFY) {
            paths.add(new DifferentialRunner.Path("child no groups", DifferentialRunner.Expected.FALLBACK,
                    () -> run(binding, KeyGroupCatalogue.Leg.PLAIN)));
        }
        return new DifferentialRunner.Case("grouped child " + binding.operation(), binding.toString(),
                reference, paths);
    }

    void secondCallFallback() {
        run(new Binding(false, KeyGroupCatalogue.Ending.GROUP, false, false, false, Operation.LIST),
                KeyGroupCatalogue.Leg.GROUPED, true);
    }

    private DifferentialRunner.Result run(Binding binding, KeyGroupCatalogue.Leg leg) {
        return run(binding, leg, false);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private DifferentialRunner.Result run(Binding binding, KeyGroupCatalogue.Leg leg, boolean secondCallFallback) {
        try (var observation = new DifferentialObservation(); var warnings = new KeyGroupWarnings();
                var session = factory.openSession()) {
            active = observation;
            statements.clear();
            try {
                if (binding.transaction()) session.beginTransaction();
                var executor = ModelQueryExecutor.create(session, GeneratedEntities.Order.class,
                        ModelQueryConfig.defaults());
                if (leg == KeyGroupCatalogue.Leg.REFERENCE) {
                    executor = DifferentialHooks.reference(executor, KEY_GROUPS);
                }
                ModelQuery query = definition(binding, leg);
                observation.bounds(19, 0);
                if (binding.many()) {
                    observation.childBound("diff_item", fixture.childCounts("diff_item"),
                            GeneratedFixture.childKeyLimit(factory));
                } else {
                    var counts = new java.util.LinkedHashMap<Long, Integer>();
                    for (long id = 1; id <= 19; id++) counts.put(id, id % 3 == 0 ? 0 : 1);
                    observation.childBound("join diff_customer", counts,
                            GeneratedFixture.childKeyLimit(factory), "diff_order");
                }
                var expected = binding.operation() == Operation.ONE ? java.util.Set.of(1L)
                        : binding.single() ? (binding.many() ? java.util.Set.of(1L, 2L) : java.util.Set.of(1L))
                        : java.util.stream.LongStream.rangeClosed(1, 19).boxed()
                                .collect(java.util.stream.Collectors.toSet());
                var paths = new ArrayList<Boolean>();
                boolean expectedGrouped = leg == KeyGroupCatalogue.Leg.GROUPED
                        && (binding.operation() == Operation.ONE || binding.single()
                                || binding.ending() != KeyGroupCatalogue.Ending.UNGROUP);
                for (int repeat = 0; repeat < 2; repeat++) {
                    statements.clear();
                    if (secondCallFallback && repeat == 1) {
                        executor = DifferentialHooks.reference(executor, KEY_GROUPS);
                    }
                    observation.beginPage(19, expected);
                    Object rows = switch (binding.operation()) {
                        case LIST -> executor.list(query, Limit.of(19));
                        // byKeys returns an unmodifiable map whose wrapper hides its encounter-order contract.
                        case BY_KEYS -> new LinkedHashMap<>(
                                executor.byKeys(query, expected.stream().sorted().toList()));
                        case ONE -> executor.one(query, 1L);
                    };
                    observation.endPage();
                    observation.value("children " + repeat, rows);
                    if (statements.isEmpty()) throw new AssertionError("no child round captured for call " + repeat);
                    boolean grouped = statements.stream().anyMatch(statement -> statement.lowerBound() != 0);
                    if (grouped != expectedGrouped) {
                        throw new AssertionError("child dispatch call " + (repeat + 1) + ": expectedGrouped="
                                + expectedGrouped + " statements=" + statements);
                    }
                    paths.add(!grouped);
                }
                warnings.expect(binding.outside() && leg == KeyGroupCatalogue.Leg.GROUPED ? 1 : 0);
                return KeyGroupWarnings.comparable(new DifferentialRunner.Result(observation.snapshot(), paths));
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
            }
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private ModelQuery<?, Long, Parent> definition(Binding binding, KeyGroupCatalogue.Leg leg) {
        ColumnField<Parent, ?, Long> parentId = ORDER_PARENT_ID;
        ColumnField<Child, ?, Long> childId = binding.many() ? ITEM_ID : CUSTOMER_ID;
        ChildField<Parent, Child> field = new ChildField<>() {
            public String name() { return "groupedChildren"; }
            public ColumnField<Parent, ?, ?> key() { return parentId; }
            public Optional<ColumnField<Child, ?, ?>> foreignKey() {
                return binding.many() ? Optional.of(ITEM_PARENT) : Optional.empty();
            }
            public Optional<TableField<?, ?>> through() {
                return binding.many() ? Optional.empty() : Optional.of(CUSTOMER);
            }
            public boolean isToMany() { return binding.many(); }
            public ModelQuery.Builder<?, ?, Child> query() {
                ModelQuery.Builder<?, ?, Child> builder = ModelQuery.builder(
                        (TableField) (binding.many() ? ITEMS : CUSTOMERS),
                        row -> new Child(row.get(childId),
                                binding.many() ? row.get(ITEM_PARENT) : row.get(CUSTOMER_ID)))
                        .primaryKey(PrimaryKey.of(childId)).orderBy(childId.asc());
                return leg == KeyGroupCatalogue.Leg.PLAIN ? builder.bind(FROM, 0L) : builder;
            }
            public Parent with(Parent parent, List<Child> children) { return new Parent(parent.id(), children); }
        };
        var plan = FetchPlan.of(SelectSet.of(parentId)).child(field, FetchPlan.of(SelectSet.of(childId)), child -> {
            var builder = child.where(f -> binding.many() ? f.compare(childId, Op.GTE, Expr.param(FROM))
                    : f.compare(childId, Op.GTE, Expr.param(FROM)).lte(childId, 3L));
            if (leg == KeyGroupCatalogue.Leg.PLAIN) return builder;
            var groups = KeyGroups.by(Long.class, (Long key) -> binding.many() ? (key <= 2 ? 1L : 2L)
                    : key == 1 && binding.outside() ? 100_000L : key % 3 == 0 ? 2L : 1L)
                    .bind(FROM, value -> value);
            return builder.keyGroups(binding.ending() == KeyGroupCatalogue.Ending.VERIFY ? groups.verifyMissing(0L)
                    : groups.groupWhen((keys, count) -> binding.ending() == KeyGroupCatalogue.Ending.GROUP, 0L)
                            .assumeInRange());
        });
        ModelQuery.Builder<?, Long, Parent> builder = ModelQuery.builder(
                        ORDERS,
                        row -> new Parent(row.get(parentId), List.of()))
                .primaryKey(PrimaryKey.of(parentId)).orderBy(parentId.asc()).fetch(plan);
        if (binding.single() && !binding.many()) builder = builder.where(f -> f.eq(parentId, 1L));
        else builder = builder.where(f -> f.lte(parentId, binding.single() ? 2L : 19L));
        return builder.build();
    }

    void verifyMissingToMany() {
        definition(new Binding(true, KeyGroupCatalogue.Ending.VERIFY, false, false, false, Operation.LIST),
                KeyGroupCatalogue.Leg.GROUPED);
    }

    @Override public void close() { factory.close(); }
}
