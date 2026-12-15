package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.tck.differential.DifferentialRunner.Expected.FALLBACK;
import static com.rey.modelquery.tck.differential.DifferentialRunner.Expected.OPTIMISED;
import static com.rey.modelquery.tck.differential.DifferentialRunner.Expected.REFUSAL;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.DifferentialRenderHooks;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.FilterOperator;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.Outer;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.differential.GeneratedEntities.Promotion;
import com.rey.modelquery.tck.differential.GeneratedEntities.Sale;
import com.rey.modelquery.tck.differential.GeneratedEntities.Store;
import com.rey.modelquery.tck.fch.FetchTestSupport;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.hibernate.resource.jdbc.spi.StatementInspector;

final class CorrelatedChildCatalogue implements AutoCloseable {
    enum Fault {
        NONE, NO_DEDUPE, DROP_CONJUNCT, MODEL_KEY, CHILD_ROOT, INNER_JOIN
    }

    enum Shape {
        RANGE, EQUALITY, MIXED, OPERATOR, EXISTS, INNER_EQ, INNER_NULL, INNER_OR, LEFT_EQ, LEFT_NULL, LEFT_OR,
        MODEL_INNER_EQ, MODEL_INNER_NULL, MODEL_INNER_OR, MODEL_LEFT_EQ, MODEL_LEFT_NULL, MODEL_LEFT_OR,
        SELF, ONE, TWO, SHARED, FILTER, DEDUPE, ROUNDS, JOIN, GRANDCHILD, OFFSET, KEYSET, PRIMARY_FIRST,
        INLINE, EXPORT, BY_KEYS, BOUND
    }

    static final TableField<Sale, Sale> SALES = TableField.root(Sale.class);
    static final TableField<Promotion, Promotion> PROMOTIONS = TableField.root(Promotion.class);
    static final TableField<Sale, Store> STORE = TableField.join(SALES, "store", JoinType.LEFT);
    private static final TableField<Promotion, Sale> MEMBERS = TableField.join(PROMOTIONS, "sales", JoinType.INNER);
    private static final ColumnField<PromotionView, Sale, Long> MEMBER =
            ColumnField.of(PromotionView.class, MEMBERS, "storeId", Long.class);
    private static final FilterOperator<Long, Long> SAME =
            FilterOperator.of("sameStore", (ctx, left, right) -> ctx.cb().equal(left, right));
    private CorrelatedPage pageReads;
    static final int BINDS = 8;
    static final int MAX_PER_PARENT = 1;
    private final List<String> sql = new ArrayList<>();
    private final int stores;
    private final ChildSessions factory;
    private final ModelQueryConfig limited;
    private DifferentialObservation active;
    private Fault fault;

    CorrelatedChildCatalogue(GeneratedFixture fixture) throws SQLException {
        stores = fixture.scale().customers / 4;
        StatementInspector inspector = statement -> {
            if (fault == Fault.INNER_JOIN && statement.contains("diff_promotion")) {
                statement = statement.replaceFirst("(?i)left (outer )?join diff_store ", "inner join diff_store ");
            }
            if (fault == Fault.MODEL_KEY && statement.contains(" from diff_promotion ")) {
                // The model key is bijective. Changing both ends of the lookup would mask this fault.
                var parent = Pattern.compile("diff_sale (\\w+)").matcher(statement);
                assertThat(parent.find()).as(statement).isTrue();
                String alias = parent.group(1);
                int from = statement.indexOf(" from ");
                String select = statement.substring(0, from);
                assertThat(select).contains(alias + ".id");
                statement = select.replace(alias + ".id", alias + ".alternate") + statement.substring(from);
            }
            sql.add(statement.toLowerCase(Locale.ROOT));
            return statement;
        };
        factory = new ChildSessions(fixture, () -> active, inspector);
        limited = ModelQueryConfig.defaults().vendorProfiles(List.of(
                FetchTestSupport.limited(fixture.database(), 100, BINDS)));
    }

    List<DifferentialRunner.Case> cases() {
        var cases = new ArrayList<DifferentialRunner.Case>();
        for (var shape : Shape.values()) cases.add(test(shape, Fault.NONE));
        for (var refusal : CorrelatedChildRefusals.values()) {
            cases.add(new DifferentialRunner.Case("empty page " + refusal, refusal.code().name(),
                    refusalPath(refusal, true), List.of(refusalPath(refusal, false))));
        }
        return cases;
    }

    List<DifferentialRunner.Case> plantedFault(Fault planted) {
        var shape = switch (planted) {
            case NO_DEDUPE -> Shape.DEDUPE;
            case DROP_CONJUNCT -> Shape.MIXED;
            case MODEL_KEY -> Shape.EQUALITY;
            case CHILD_ROOT -> Shape.SELF;
            case INNER_JOIN -> Shape.INNER_NULL;
            case NONE -> throw new IllegalArgumentException("no fault");
        };
        return List.of(test(shape, planted));
    }

    private DifferentialRunner.Case test(Shape shape, Fault planted) {
        MqCode failure = switch (shape) {
            case TWO -> MqCode.MQ2601;
            case BOUND -> MqCode.MQ2603;
            default -> null;
        };
        return new DifferentialRunner.Case("correlated child " + shape, "binds=" + BINDS,
                path(shape, true, Fault.NONE, failure), List.of(path(shape, false, planted, failure)));
    }

    private DifferentialRunner.Path path(Shape shape, boolean reference, Fault planted, MqCode failure) {
        return new DifferentialRunner.Path(reference ? "per parent" : "two-root rounds",
                reference ? FALLBACK : OPTIMISED, failure == null ? null : ModelQueryExecutionException.class,
                () -> run(shape, reference, planted, failure, null));
    }

    private DifferentialRunner.Path refusalPath(CorrelatedChildRefusals refusal, boolean reference) {
        return new DifferentialRunner.Path(reference ? "per parent" : "two-root rounds", REFUSAL,
                refusal == CorrelatedChildRefusals.ESCAPED ? DifferentialRenderHooks.escapedChildLift()
                        : ModelQueryDefinitionException.class,
                () -> run(null, reference, Fault.NONE, refusal.code(), refusal));
    }

    private DifferentialRunner.Result run(Shape shape, boolean reference, Fault planted, MqCode failure,
            CorrelatedChildRefusals refusal) {
        try (var session = factory.openSession(); var observation = new DifferentialObservation()) {
            active = observation;
            sql.clear();
            fault = planted;
            var config = shape == Shape.ROUNDS ? limited : ModelQueryConfig.defaults();
            var executor = ModelQueryExecutor.create(session, Sale.class, config);
            if (reference) executor = DifferentialHooks.reference(executor,
                    DifferentialHooks.Reference.CORRELATED_CHILD);
            if (refusal == null) {
                pageReads = new CorrelatedPage(active, shape, reference, stores);
            }
            try {
                if (refusal != null) {
                    refusal.page(executor);
                } else {
                    pageReads.begin();
                    observation.value("parents", read(executor, shape));
                }
                assertThat(failure).as("expected failure for %s %s", shape, refusal).isNull();
            } catch (ModelQueryException e) {
                if (failure == null) throw e;
                assertThat(e.code()).as("%s %s", shape, refusal).isEqualTo(failure);
                observation.failed(e);
            }
            if (refusal != null) {
                assertThat(sql).isEmpty();
                return new DifferentialRunner.Result(observation.snapshot(), List.of());
            }
            if (failure != null) pageReads.check(null);
            return new DifferentialRunner.Result(observation.snapshot(), pageReads.paths());
        } finally {
            active = null;
            fault = Fault.NONE;
        }
    }

    private Object read(ModelQueryExecutor<Sale> executor, Shape shape) {
        if (shape == Shape.JOIN) {
            var store = FetchPlan.of(QStoreView.ALL).child(QStoreView.PROMOTIONS, FetchPlan.of(QPromotionView.ALL),
                    (f, outer) -> f.compare(QPromotionView.STORE_ID, Op.EQ, outer.column(QStoreView.ID)),
                    q -> q.unbounded().orderBy(QPromotionView.ID.desc()));
            var query = QJoinedSale.query().fetch(FetchPlan.of(QJoinedSale.ALL).join(QJoinedSale.STORE_JOIN, store))
                    .orderBy(QJoinedSale.ID.asc()).build();
            var rows = executor.list(query, Limit.of(7));
            pageReads.check(rows.stream().map(row -> row.store().orElseThrow().id())
                    .collect(java.util.stream.Collectors.toSet()));
            return rows;
        }
        var builder = QCorrelatedSale.query().orderBy(QCorrelatedSale.ALTERNATE.asc())
                .fetch(plan(shape));
        if (shape == Shape.ROUNDS) {
            builder = builder.where(f -> f.lte(QCorrelatedSale.ALTERNATE, 18L));
        } else {
            builder = builder.where(f -> f.or(a -> a.lte(QCorrelatedSale.STORE_ID, 2L),
                    b -> b.isNull(QCorrelatedSale.STORE_ID)));
        }
        return switch (shape) {
            case KEYSET -> {
                var query = builder.keyset().build();
                var first = executor.page(query, KeysetSpec.first(7));
                pageReads.end(first.content());
                pageReads.begin();
                var second = executor.page(query, KeysetSpec.after(first.nextCursor().orElseThrow(), 7));
                pageReads.end(second.content());
                pageReads.begin();
                var before = executor.page(query, KeysetSpec.before(second.previousCursor().orElseThrow(), 7));
                pageReads.end(before.content());
                pageReads.begin();
                assertThat(before.content()).isEqualTo(first.content());
                var last = executor.page(query, KeysetSpec.after(second.nextCursor().orElseThrow(), 7));
                pageReads.end(last.content());
                yield List.of(first.content(), second.content(), before.content(), last.content());
            }
            case OFFSET, INLINE, PRIMARY_FIRST -> {
                if (shape == Shape.PRIMARY_FIRST) builder = builder.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0));
                var query = builder.build();
                var rows = new ArrayList<CorrelatedSale>();
                for (int i = 0; i < 3; i++) {
                    if (i > 0) pageReads.begin();
                    var page = executor.page(query, PageSpec.of(i, 7),
                            shape == Shape.INLINE ? CountMode.INLINE_COUNT : CountMode.NO_COUNT);
                    pageReads.end(page.content());
                    if (shape == Shape.INLINE) assertThat(page.total()).hasValue(19);
                    assertThat(page.hasNext()).isEqualTo(i < 2);
                    rows.addAll(page.content());
                }
                assertThat(rows).hasSize(19);
                yield rows;
            }
            case EXPORT -> {
                var rows = new ArrayList<CorrelatedSale>();
                assertThat(executor.export(builder.build(), ExportOptions.of(7), p -> {
                    pageReads.end(p);
                    pageReads.begin();
                    return p;
                }, rows::add)).isEqualTo(19);
                pageReads.check(null);
                yield rows;
            }
            case BY_KEYS -> {
                var map = executor.byKeys(builder.build(), List.of(2L, 1L, 100000L));
                pageReads.end(List.copyOf(map.values()));
                assertThat(map.keySet()).containsExactly(2L, 1L);
                yield List.of(List.copyOf(map.keySet()), map);
            }
            default -> {
                var rows = executor.list(builder.build(), Limit.unlimited());
                pageReads.end(rows);
                if (shape == Shape.FILTER) {
                    assertThat(rows.get(0).promotions()).isEmpty();
                    assertThat(rows.get(1).promotions()).extracting(PromotionView::id).containsExactly(2L);
                }
                if (shape == Shape.MODEL_INNER_NULL || shape == Shape.MODEL_LEFT_NULL) {
                    // The store-less sale keeps its row and matches isNull: the declared INNER join renders LEFT.
                    assertThat(rows).filteredOn(row -> row.storeId() == null).singleElement()
                            .satisfies(row -> assertThat(row.promotions()).extracting(PromotionView::id)
                                    .containsExactly(1L));
                }
                yield rows;
            }
        };
    }

    private FetchPlan<CorrelatedSale> plan(Shape shape) {
        var parent = FetchPlan.of(QCorrelatedSale.ALL);
        if (shape == Shape.SELF) {
            return parent.child(QCorrelatedSale.EARLIER, FetchPlan.of(QSaleRef.ALL),
                    (f, outer) -> f.compare(QSaleRef.STORE_ID, Op.EQ, outer.column(QCorrelatedSale.STORE_ID))
                            .compare(QSaleRef.SOLD, Op.LT, fault == Fault.CHILD_ROOT
                                    ? QSaleRef.SOLD : outer.column(QCorrelatedSale.SOLD)),
                    q -> q.unbounded().orderBy(QSaleRef.SOLD.desc()));
        }
        var child = FetchPlan.of(QPromotionView.ALL);
        if (shape == Shape.SHARED) {
            // Each promotion matches many sales, and its own children are set on every instance.
            child = child.child(QPromotionView.SALES, FetchPlan.of(QSaleRef.ALL),
                    (f, outer) -> f.compare(QSaleRef.STORE_ID, Op.EQ, outer.column(QPromotionView.STORE_ID)),
                    q -> q.unbounded().orderBy(QSaleRef.ID.asc()));
        } else if (shape == Shape.GRANDCHILD) {
            child = child.child(QPromotionView.SALES, FetchPlan.of(QSaleRef.ALL),
                    (f, outer) -> f.compare(QSaleRef.STORE_ID, Op.EQ, outer.column(QPromotionView.STORE_ID))
                            .compare(QSaleRef.SOLD, Op.GTE, outer.column(QPromotionView.STARTS))
                            .compare(QSaleRef.SOLD, Op.LTE, outer.column(QPromotionView.ENDS)),
                    q -> q.unbounded().orderBy(QSaleRef.SOLD.desc()));
        }
        var field = switch (shape) {
            case ONE, TWO -> QCorrelatedSale.SINGLE;
            case DEDUPE -> field(QCorrelatedSale.PROMOTIONS.key(), () -> {
                var rows = ModelQuery.builder(PROMOTIONS, row -> new PromotionView(row.get(QPromotionView.ID),
                        row.get(QPromotionView.STORE_ID), row.get(QPromotionView.STARTS),
                        row.get(QPromotionView.ENDS), List.of()));
                // NO_DEDUPE keys on the unique id so nothing collapses: a keyless child is refused (MQ1711, D-288)
                return rows.primaryKey(PrimaryKey.of(
                        fault == Fault.NO_DEDUPE ? QPromotionView.ID : QPromotionView.STORE_ID));
            });
            default -> QCorrelatedSale.PROMOTIONS;
        };
        return parent.child(field, child, (f, outer) -> correlate(shape, f, outer), q -> {
            var ordered = q.orderBy(QPromotionView.ID.desc());
            if (shape == Shape.FILTER) {
                var id = ColumnField.of(PromotionView.class, MEMBERS, "id", Long.class);
                ordered = ordered.where(f -> f.in(id, List.of(1L, 1L + 2L * stores)));
            }
            return shape == Shape.BOUND ? ordered.maxPerParent(MAX_PER_PARENT) : ordered.unbounded();
        });
    }

    private Filters<PromotionView> correlate(Shape shape, Filters<PromotionView> f,
            Outer<CorrelatedSale, PromotionView> outer) {
        var store = outer.column(QCorrelatedSale.STORE_ID);
        var day = outer.column(QCorrelatedSale.SOLD);
        var key = QPromotionView.STORE_ID;
        return switch (shape) {
            case RANGE -> f.compare(QPromotionView.STARTS, Op.LTE, day).compare(QPromotionView.ENDS, Op.GTE, day);
            case MIXED -> {
                f.compare(key, Op.EQ, store).compare(QPromotionView.STARTS, Op.LTE, day);
                yield fault == Fault.DROP_CONJUNCT ? f : f.compare(QPromotionView.ENDS, Op.GTE, day);
            }
            case OPERATOR -> f.op(SAME, key, store);
            case EXISTS -> f.exists(MEMBERS, inner -> inner.compare(MEMBER, Op.EQ, store));
            case ONE -> f.compare(QPromotionView.ID, Op.EQ, store);
            case ROUNDS -> f.compare(key, Op.EQ, store).gt(QPromotionView.ID, 0L);
            case INNER_EQ, INNER_NULL, INNER_OR, LEFT_EQ, LEFT_NULL, LEFT_OR -> {
                var type = shape.name().startsWith("INNER") ? JoinType.INNER : JoinType.LEFT;
                var path = TableField.<Sale, Store>join(SALES, "store", type).as("eligible")
                        .on((join, cb) -> cb.gt(join.<Long>get("id"), 1L));
                yield lifted(shape, f, outer.column(ColumnField.of(CorrelatedSale.class, path, "id", Long.class)));
            }
            case MODEL_INNER_EQ, MODEL_INNER_NULL, MODEL_INNER_OR -> lifted(shape, f,
                    outer.column(QCorrelatedSale.INNER_STORE_ID));
            case MODEL_LEFT_EQ, MODEL_LEFT_NULL, MODEL_LEFT_OR -> lifted(shape, f,
                    outer.column(QCorrelatedSale.LEFT_STORE_ID));
            default -> f.compare(key, Op.EQ, store);
        };
    }

    /** A lift through a join whose target some parents miss, read by {@code eq}, {@code isNull} or {@code or}. */
    private static Filters<PromotionView> lifted(Shape shape, Filters<PromotionView> f,
            ColumnField<PromotionView, ?, Long> lift) {
        var key = QPromotionView.STORE_ID;
        if (shape.name().endsWith("_EQ")) return f.compare(key, Op.EQ, lift);
        if (shape.name().endsWith("_NULL")) return f.isNull(lift).eq(QPromotionView.ID, 1L);
        return f.or(a -> a.compare(key, Op.EQ, lift), b -> b.isNull(lift).eq(QPromotionView.ID, 1L));
    }

    static CorrelatedChildField<CorrelatedSale, PromotionView> field(ColumnField<CorrelatedSale, ?, ?> key,
            Supplier<ModelQuery.Builder<?, ?, PromotionView>> builder) {
        return new CorrelatedChildField<>() {
            @Override public String name() { return "promotions"; }
            @Override public ColumnField<CorrelatedSale, ?, ?> key() { return key; }
            @Override public boolean isToMany() { return true; }
            @Override public ModelQuery.Builder<?, ?, PromotionView> query() { return builder.get(); }
            @Override public CorrelatedSale with(CorrelatedSale sale, List<PromotionView> children) {
                return new CorrelatedSale(sale.alternate(), sale.storeId(), sale.sold(), List.copyOf(children),
                        sale.single(), sale.earlier(), sale.innerStore(), sale.leftStore());
            }
        };
    }

    @Override public void close() throws SQLException { factory.close(); }
}
