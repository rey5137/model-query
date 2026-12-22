package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.tck.differential.DifferentialRunner.Expected.FALLBACK;
import static com.rey.modelquery.tck.differential.DifferentialRunner.Expected.OPTIMISED;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.AggregateField;
import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.KeyJoinDatabases;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.src.KeyJoinFixture;
import com.rey.modelquery.tck.src.KeyJoinFixture.OrderLine;
import com.rey.modelquery.tck.src.KeyJoinFixture.Sku;
import com.rey.modelquery.tck.vnd.VendorAggregates;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.function.Function;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;

final class KeyJoinCatalogue implements AutoCloseable {
    record Row(Long id, Long sku, List<Row> children) {}

    private static final class KeySource {}

    private enum CheckShape { NONE, ROW_GUARD, STATEMENT }

    private record Read(String name, int statementBound, int pageBound,
            boolean statementOnly, Function<ModelQueryExecutor<OrderLine>, ?> execute) {
        private Read(String name, int statementBound, int pageBound, Function<ModelQueryExecutor<OrderLine>, ?> run) {
            this(name, statementBound, pageBound, false, run);
        }

        private Read(String name, Function<ModelQueryExecutor<OrderLine>, ?> execute) {
            this(name, Integer.MAX_VALUE, Integer.MAX_VALUE, execute);
        }

        private Read(String name, int bound, Function<ModelQueryExecutor<OrderLine>, ?> execute) {
            this(name, bound, bound, execute);
        }
    }

    private static final TableField<OrderLine, OrderLine> LINES = TableField.root(OrderLine.class);
    private static final OrderedColumnField<Row, OrderLine, Long> ID =
            OrderedColumnField.of(Row.class, LINES, "id", Long.class);
    private static final ColumnField<Row, OrderLine, String> CODE =
            ColumnField.of(Row.class, LINES, "skuCode", String.class);
    private static final ColumnField<Row, OrderLine, String> KEY =
            ColumnField.of(Row.class, LINES, "skuKey", String.class);
    private static final ColumnField<KeySource, OrderLine, Long> SOURCE_ID =
            ColumnField.of(KeySource.class, LINES, "id", Long.class).named("id");
    private static final ColumnField<KeySource, OrderLine, String> SOURCE_KEY =
            ColumnField.of(KeySource.class, LINES, "skuKey", String.class).named("skuCode");
    private static final SourceQuery<KeySource> KEYS = SourceQuery.builder(KeySource.class, LINES,
            SelectSet.of(SOURCE_ID, SOURCE_KEY), PrimaryKey.of(SOURCE_ID)).where(f -> f.lt(SOURCE_ID, 5L)).build();
    private static final SourceJoin<Row, KeySource> SOURCE = SourceJoin.of("keys", KeySource.class,
            JoinKind.LEFT, List.of(SourceJoin.on(ID, SOURCE_ID)));
    private static final PageSpec PAGE = PageSpec.ofOffset(1, 2);
    private static final Limit TWO = Limit.of(2);
    private final SessionFactory factory;
    private final boolean servesProof;
    private final boolean servesFirstBy;
    private DifferentialObservation active;
    private final List<CheckShape> checks = new ArrayList<>();

    KeyJoinCatalogue(TckDatabase database, long seed) {
        this.servesProof = KeyJoinDatabases.servesProof(database.target());
        this.servesFirstBy = VendorAggregates.servesFirstBy(database);
        var source = DifferentialObservation.dataSource(JoinTestSupport.dataSource(database), () -> active);
        this.factory = KeyJoinFixture.factory(source, this::observeCheck, OrderLine.class, Sku.class);
        try {
            var random = new SplittableRandom(seed);
            String second = "b" + random.nextInt(1_000_000);
            KeyJoinFixture.seed(factory, "a" + random.nextInt(1_000_000), second, "x" + random.nextInt(1_000_000));
            factory.inTransaction(session -> session.createNativeMutationQuery(
                    "update mq_skus set name = :name where id in (101, 102)")
                    .setParameter("name", "stored:" + second).executeUpdate());
            if (servesProof) {
                warmCatalog();
            }
        } catch (RuntimeException | Error failure) {
            factory.close();
            throw failure;
        }
    }

    // The catalogue measures steady-state payload rows. The first-use JDBC work is tested separately.
    private void warmCatalog() {
        factory.inTransaction(session -> {
            var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
            var proved = key(JoinKind.LEFT, "code", Uniqueness.DECLARED, KeyJoinValidation.CHECK);
            var unproved = key(JoinKind.LEFT, "name", Uniqueness.ASSERTED, KeyJoinValidation.CHECK);
            for (var key : List.of(proved, unproved)) {
                executor.list(rows(key).where(f -> f.eq(ID, -1L)).build(), TWO);
            }
        });
    }

    List<DifferentialRunner.Case> cases() {
        var cases = new ArrayList<DifferentialRunner.Case>();
        for (JoinKind kind : List.of(JoinKind.LEFT, JoinKind.INNER)) {
            for (Read read : reads(kind)) {
                cases.add(test(read, read, kind.name(), servesProof ? OPTIMISED : FALLBACK, null));
            }
        }
        for (boolean bounded : List.of(true, false)) {
            Read duplicate = duplicate(bounded, KeyJoinValidation.CHECK);
            cases.add(test(duplicate, duplicate, "duplicate asserted key", FALLBACK,
                    ModelQueryExecutionException.class));
        }
        return cases;
    }

    List<DifferentialRunner.Case> plantedFault() {
        return List.of(test(duplicate(true, KeyJoinValidation.CHECK), duplicate(true, KeyJoinValidation.TRUST),
                "unproved check dropped", FALLBACK, ModelQueryExecutionException.class));
    }

    private DifferentialRunner.Case test(Read baseline, Read candidate, String binding,
            DifferentialRunner.Expected expected, Class<? extends Throwable> failure) {
        var reference = new DifferentialRunner.Path("proof off", FALLBACK, failure, () -> run(baseline, true));
        var optimised = new DifferentialRunner.Path("proof on", expected, failure, () -> run(candidate, false));
        return new DifferentialRunner.Case(baseline.name(), binding, reference, List.of(optimised));
    }

    private DifferentialRunner.Result run(Read read, boolean reference) {
        checks.clear();
        try (var observation = new DifferentialObservation()) {
            active = observation;
            observation.bounds(read.statementBound(), read.statementBound());
            observation.beginPage(read.pageBound());
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, OrderLine.class, ModelQueryConfig.defaults());
                if (reference) {
                    executor = DifferentialHooks.reference(executor, DifferentialHooks.Reference.KEY_JOIN_PROOF);
                }
                try {
                    observation.value("result", read.execute().apply(executor));
                } catch (ModelQueryExecutionException failure) {
                    observation.failed(failure);
                    if (!"MQ2213".equals(failure.code().name())) {
                        throw failure;
                    }
                }
            });
            observation.endPage();
            if (read.statementOnly()) {
                var expected = reference || !servesProof ? CheckShape.STATEMENT : CheckShape.NONE;
                assertThat(checks).as(read.name()).isNotEmpty().containsOnly(expected);
            }
            return new DifferentialRunner.Result(observation.snapshot(),
                    checks.stream().map(check -> check != CheckShape.NONE).toList());
        } finally {
            active = null;
        }
    }

    private String observeCheck(String sql) {
        String lower = sql.toLowerCase(Locale.ROOT);
        if (active != null && (lower.startsWith("select ") || lower.startsWith("with "))
                && lower.contains("join mq_skus ")) {
            checks.add(lower.contains("count(distinct") ? CheckShape.STATEMENT
                    : lower.contains("(select count(") ? CheckShape.ROW_GUARD : CheckShape.NONE);
        }
        return sql;
    }

    private List<Read> reads(JoinKind kind) {
        var key = key(kind, "code", Uniqueness.DECLARED, KeyJoinValidation.CHECK);
        var flat = rows(key).build();
        var single = rows(key).where(f -> f.eq(ID, 2L)).build();
        var keyed = rows(key).keyset().build();
        var twoStep = rows(key).primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        var grouped = rows(key).groupBy(ID, targetId(key)).build();
        var parent = rows(key).where(f -> f.eq(ID, 1L)).build();
        var plan = FetchPlan.of(parent.select());
        var sourceKey = EntityJoin.ofKey("sku", Sku.class, kind, Uniqueness.DECLARED, KeyJoinValidation.CHECK,
                List.of(EntityJoin.onKey(ColumnField.over(Row.class, SOURCE.root(), SOURCE_KEY), "code")));
        var fromSource = rows(sourceKey).joinSource(SOURCE, KEYS).build();

        var routes = new ArrayList<>(List.of(
                new Read("bounded list", 2, e -> e.list(flat, TWO)),
                new Read("bounded stream", 2, e -> e.stream(flat, TWO, Stream::toList)),
                new Read("unbounded list", e -> e.list(flat, Limit.unlimited())),
                new Read("unbounded stream", e -> e.stream(flat, Limit.unlimited(), Stream::toList)),
                new Read("offset content", 3, e -> e.page(flat, PAGE, CountMode.NO_COUNT)),
                new Read("keyset content", 3, e -> e.page(keyed, KeysetSpec.first(2))),
                new Read("first", e -> e.first(flat)),
                new Read("one", e -> e.one(single)),
                new Read("one by key", e -> e.one(flat, 2L)),
                new Read("by keys", e -> e.byKeys(flat, List.of(2L, 5L))),
                new Read("primary-key-first", 3, 6, e -> e.page(twoStep, PAGE, CountMode.NO_COUNT)),
                new Read("primary-key-first with inline total", 3, 6,
                        e -> e.page(twoStep, PAGE, CountMode.INLINE_COUNT)),
                new Read("parent and plain child", 3, 4,
                        e -> e.one(parent.withFetch(plan.child(child(key, false, false), plan)))),
                new Read("parent and through child", 3, 4,
                        e -> e.one(parent.withFetch(plan.child(child(key, true, false), plan)))),
                new Read("grouped child", 3, 4,
                        e -> e.one(parent.withFetch(plan.child(child(key, false, true), plan)))),
                new Read("count", 1, e -> e.count(flat)),
                new Read("source-anchored count", 1, 1, true, e -> e.count(fromSource)),
                new Read("count only", 1, e -> e.page(flat, PAGE, CountMode.ONLY_COUNT)),
                new Read("separate total", 3, 4, e -> e.page(flat, PAGE, CountMode.COUNT)),
                new Read("inline total", 3, 4, e -> e.page(flat, PAGE, CountMode.INLINE_COUNT)),
                new Read("grouped count", 1, e -> e.count(grouped)),
                new Read("grouped content", 2, e -> e.list(grouped, TWO)),
                new Read("grouped page", 3, 4, e -> e.page(grouped, PAGE, CountMode.COUNT)),
                new Read("grouped inline total", 3, 4, e -> e.page(grouped, PAGE, CountMode.INLINE_COUNT)),
                new Read("aggregate", 1, e -> e.one(aggregate(key, Agg.count(ID)))),
                new Read("offset export", 2, Integer.MAX_VALUE, e -> export(e, flat)),
                new Read("source-anchored export", 2, Integer.MAX_VALUE, true, e -> export(e, fromSource)),
                new Read("keyset export", 2, Integer.MAX_VALUE, e -> export(e, keyed)),
                new Read("grouped export", 2, Integer.MAX_VALUE, e -> export(e, grouped))));
        if (servesFirstBy) {
            routes.add(new Read("firstBy", e -> e.first(aggregate(key, Agg.firstBy(ID, ID.asc())))));
        }
        return routes;
    }

    private static Read duplicate(boolean bounded, KeyJoinValidation validation) {
        var key = key(JoinKind.LEFT, "name", Uniqueness.ASSERTED, validation);
        var query = rows(key).where(f -> f.eq(ID, 2L)).build();
        return new Read(bounded ? "duplicate row guard" : "duplicate statement flag",
                e -> bounded ? e.first(query) : e.count(query));
    }

    private static EntityJoin<Row, Sku> key(JoinKind kind, String attribute, Uniqueness uniqueness,
            KeyJoinValidation validation) {
        return EntityJoin.ofKey("sku", Sku.class, kind, uniqueness, validation,
                List.of(EntityJoin.onKey(attribute.equals("code") ? KEY : CODE, attribute)));
    }

    private static ColumnField<Row, Sku, Long> targetId(EntityJoin<Row, Sku> key) {
        return ColumnField.of(Row.class, key.root(), "id", Long.class);
    }

    private static ModelQuery.Builder<OrderLine, Long, Row> rows(EntityJoin<Row, Sku> key) {
        var sku = targetId(key);
        return ModelQuery.builder(LINES, row -> new Row(row.get(ID), row.get(sku), List.of()))
                .joinEntity(key).select(SelectSet.of(ID, sku)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc());
    }

    private static ModelQuery<OrderLine, ?, Row> aggregate(EntityJoin<Row, Sku> key,
            AggregateField<Row, Long> value) {
        return ModelQuery.builder(LINES, row -> new Row(row.get(value), null, List.of()))
                .joinEntity(key).select(SelectSet.of(value)).build();
    }

    private static Object export(ModelQueryExecutor<OrderLine> executor, ModelQuery<OrderLine, ?, Row> query) {
        var visited = new ArrayList<List<Row>>();
        var delivered = new ArrayList<Row>();
        long count = executor.export(query, ExportOptions.of(2), rows -> {
            visited.add(List.copyOf(rows));
            return rows;
        }, delivered::add);
        return List.of(count, visited, delivered);
    }

    private static ChildField<Row, Row> child(EntityJoin<Row, Sku> key, boolean through, boolean grouped) {
        return new ChildField<>() {
            @Override
            public String name() { return "children"; }

            @Override
            public ColumnField<Row, ?, ?> key() { return ID; }

            @Override
            public Optional<ColumnField<Row, ?, ?>> foreignKey() {
                return through ? Optional.empty()
                        : Optional.of(ColumnField.of(Row.class, LINES, "parentId", Long.class));
            }

            @Override
            public Optional<TableField<?, ?>> through() {
                return through ? Optional.of(TableField.join(LINES, "children", JoinType.INNER)) : Optional.empty();
            }

            @Override
            public boolean isToMany() { return true; }

            @Override
            public ModelQuery.Builder<OrderLine, ?, Row> query() {
                var child = rows(key);
                return grouped ? child.groupBy(ID, targetId(key),
                        ColumnField.of(Row.class, LINES, "parentId", Long.class)) : child;
            }

            @Override
            public Row with(Row parent, List<Row> children) { return new Row(parent.id(), parent.sku(), children); }
        };
    }

    @Override
    public void close() {
        factory.close();
    }
}
