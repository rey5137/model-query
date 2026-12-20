package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.Phase;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.differential.GeneratedEntities.Order;
import com.rey.modelquery.tck.differential.GeneratedEntities.Sale;
import com.rey.modelquery.tck.fch.FetchTestSupport;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.LongStream;
import org.hibernate.Session;

final class FirstPerParentCatalogue implements AutoCloseable {
    enum Fault { OMIT_KEY, OMIT_PARENT, EXTRA_RANK, NUMBER_PAIR, STALE_KEYS }

    private Fault fault;

    List<DifferentialRunner.Case> plantedFault(Fault plant) {
        fault = plant;
        if (plant == Fault.NUMBER_PAIR) {
            collections.numberPairs(fault == Fault.NUMBER_PAIR);
            return collections.cases().stream().filter(c -> c.definition().equals("bag")).toList();
        }
        return cases().stream().filter(c -> c.definition().endsWith(" TIES")).toList();
    }

    enum Shape { WINDOW, TIES, GROUPED, UNGROUPED, OFFSET, PRIMARY_FIRST, KEYSET, EXPORT, BY_KEYS, FILTER, NESTED,
        CUSTOM, DESCENDING }

    private static final List<Long> IDS = LongStream.rangeClosed(1, 18).boxed().toList();
    private static final QueryParam<Long> FLOOR = QueryParam.of("floorId", Long.class);
    private final GeneratedFixture fixture;
    private final List<Boolean> paths = new ArrayList<>();
    private final RankedCollections collections;
    private final ChildSessions factory;
    private final ModelQueryConfig config;
    private DifferentialObservation active;
    private int rounds;
    private boolean referencePath;

    // Change only the H2 candidate statement. Keep the JDBC parameter positions intact.
    private String rankedSql(String sql) {
        if (!sql.toLowerCase(Locale.ROOT).contains("dense_rank(")) return sql;
        rounds++;
        if (referencePath || fault == null) return sql;
        return switch (fault) {
            case OMIT_KEY -> sql.replaceFirst(",[a-z0-9_]+[.]id[)] from diff_item", ") from diff_item");
            case OMIT_PARENT -> sql.replaceFirst("partition by [a-z0-9_]+[.]order_id ", "");
            case EXTRA_RANK -> sql.replaceFirst("childRank<=[?]", "childRank<=(?+1)");
            // Each full round has four binds. Replay ids 1..4 only in the CTE, leaving the outer lookup alone.
            case STALE_KEYS -> rounds == 1 ? sql : sql.replaceFirst("in [(][?],[?],[?],[?][)]",
                    "in (?*0+1,?*0+2,?*0+3,?*0+4)");
            case NUMBER_PAIR -> throw new AssertionError("expected collection statement");
        };
    }

    FirstPerParentCatalogue(GeneratedFixture fixture) throws SQLException {
        this.fixture = fixture;
        collections = new RankedCollections(fixture.database());
        config = ModelQueryConfig.defaults().vendorProfiles(List.of(FetchTestSupport.limited(fixture.database(), 4)));
        factory = new ChildSessions(fixture, () -> active, this::rankedSql);
    }

    List<DifferentialRunner.Case> cases() {
        var cases = new ArrayList<>(collections.cases());
        cases.addAll(Arrays.stream(Shape.values()).map(shape -> new DifferentialRunner.Case("first per parent " + shape,
                "cap=" + (correlated(shape) ? 1 : 2), path(shape, true), List.of(path(shape, false)))).toList());
        for (var refusal : FirstPerParentRefusals.values()) cases.add(refusal.test(fixture));
        return cases;
    }

    private DifferentialRunner.Path path(Shape shape, boolean reference) {
        return new DifferentialRunner.Path(reference ? "per parent" : "ranked rounds",
                reference ? DifferentialRunner.Expected.FALLBACK : DifferentialRunner.Expected.OPTIMISED,
                null, () -> run(shape, reference));
    }

    private DifferentialRunner.Result run(Shape shape, boolean reference) {
        try (var session = factory.openSession(); var observation = new DifferentialObservation()) {
            active = observation;
            rounds = 0;
            referencePath = reference;
            paths.clear();
            if (correlated(shape)) {
                observation.bounds(36, 1);
                observation.capturePage(18 + 18 + 18 * 9);
                var executor = ModelQueryExecutor.create(session, Sale.class, config);
                if (reference) executor = DifferentialHooks.reference(executor,
                        DifferentialHooks.Reference.FIRST_PER_PARENT);
                var promotions = FetchPlan.of(QPromotionView.ALL)
                        .child(QPromotionView.SALES, FetchPlan.of(QSaleRef.ALL),
                        (f, outer) -> f.compare(QSaleRef.STORE_ID, Op.EQ, outer.column(QPromotionView.STORE_ID)),
                        q -> q.unbounded());
                var field = shape == Shape.CUSTOM
                        ? CorrelatedChildCatalogue.field(QCorrelatedSale.PROMOTIONS.key(), () ->
                                QPromotionView.query().customize((spec, joins, query, cb, phase) -> {
                                    if (phase == Phase.MODEL) {
                                        query.where(cb.notEqual(QPromotionView.ID.path(joins), 2L));
                                    }
                                })) : QCorrelatedSale.PROMOTIONS;
                var plan = FetchPlan.of(QCorrelatedSale.ALL).child(field, promotions,
                        (f, outer) -> f.compare(QPromotionView.STORE_ID, Op.EQ, outer.column(QCorrelatedSale.STORE_ID)),
                        q -> {
                            var capped = q.orderBy(QPromotionView.ID.desc()).firstPerParent(1);
                            if (shape != Shape.FILTER) return capped;
                            var sales = TableField.join(CorrelatedChildCatalogue.PROMOTIONS, "sales", JoinType.INNER);
                            var id = ColumnField.of(PromotionView.class, sales, "id", Long.class);
                            return capped.where(f -> f.eq(id, 1L + fixture.scale().customers / 4));
                        });
                var query = QCorrelatedSale.query().fetch(plan).orderBy(QCorrelatedSale.ALTERNATE.asc()).build();
                var sales = executor.list(query, Limit.of(18));
                assertThat(sales).hasSize(18);
                int stores = fixture.scale().customers / 4;
                for (var sale : sales) {
                    long store = sale.storeId();
                    if (store == stores || (shape == Shape.FILTER && store != 1)) {
                        assertThat(sale.promotions()).isEmpty();
                        continue;
                    }
                    long winner = store == 1 && shape != Shape.NESTED ? 1 : store * 2;
                    assertThat(sale.promotions()).extracting(PromotionView::id).containsExactly(winner);
                    assertThat(sale.promotions().get(0).sales()).extracting(SaleRef::id)
                            .containsExactlyInAnyOrderElementsOf(
                                    LongStream.range(0, 9).map(i -> store + i * stores).boxed().toList());
                }
                observation.value("sales", sales);
                var statements = observation.finishPage();
                assertThat(rounds).isEqualTo(reference ? 18 : 5);
                paths.add(rounds == 18);
                assertThat(statements).filteredOn(q -> q.sql().contains("dense_rank("))
                        .allSatisfy(q -> assertThat(q.rows()).isLessThanOrEqualTo(reference ? 1 : 4));
            } else {
                List<CappedOrder> rows;
                try {
                    rows = orders(session, shape, reference);
                } catch (ModelQueryExecutionException e) {
                    if (reference || (fault != Fault.OMIT_KEY && fault != Fault.EXTRA_RANK)) throw e;
                    assertThat(e.code()).isEqualTo(MqCode.MQ2603);
                    observation.failed(e);
                    observation.endPage();
                    assertThat(rounds).isEqualTo(1);
                    return new DifferentialRunner.Result(observation.snapshot(), List.of(false));
                }
                assertThat(rows).extracting(CappedOrder::id).containsExactlyElementsOf(IDS);
                assertThat(rows.get(0).items()).isEmpty();
                if (reference || fault != Fault.OMIT_PARENT) assertThat(rows.get(1).items()).hasSize(1);
                if (reference || fault != Fault.OMIT_PARENT) assertThat(rows.get(2).items()).hasSize(2);
                if ((shape == Shape.TIES && fault == null) || shape == Shape.DESCENDING) {
                    assertThat(rows.get(2).items()).extracting(CappedItem::id).containsExactly(17L, 34L);
                }
                if (shape == Shape.WINDOW) {
                    observation.bounds(36, 1);
                    observation.capturePage(36);
                    assertThat(rows).isEqualTo(window(session));
                    observation.finishPage();
                }
                observation.value("orders", rows);
            }
            return new DifferentialRunner.Result(observation.snapshot(), List.copyOf(paths));
        } finally {
            active = null;
        }
    }

    private List<CappedOrder> window(Session session) {
        var query = QItemFeed.query(QNumberedItem.source().build()).select(QItemFeed.ALL)
                .where(f -> f.lte(QItemFeed.POSITION_IN_ORDER, 2L).lte(QItemFeed.PARENT_ID, 18L))
                .orderBy(QItemFeed.PARENT_ID.asc(), QItemFeed.ID.asc()).build();
        var items = ModelQueryExecutor.create(session, NumberedItem.class, config).list(query, Limit.of(36));
        return IDS.stream().map(id -> new CappedOrder(id, items.stream().filter(i -> id.equals(i.parentId()))
                .map(i -> new CappedItem(i.id(), i.groupKey())).toList())).toList();
    }

    private List<CappedOrder> orders(Session session, Shape shape, boolean reference) {
        var executor = ModelQueryExecutor.create(session, Order.class, config);
        if (reference) executor = DifferentialHooks.reference(executor, DifferentialHooks.Reference.FIRST_PER_PARENT);
        var plan = FetchPlan.of(QCappedOrder.ALL).child(QCappedOrder.ITEMS, FetchPlan.of(QCappedItem.ALL), q -> {
            var capped = q.firstPerParent(2);
            if (shape == Shape.WINDOW) return capped;
            if (shape == Shape.DESCENDING) return capped.orderBy(QCappedItem.GROUP_KEY.desc().nullsFirst());
            var ordered = capped.orderBy(QCappedItem.GROUP_KEY.asc().nullsFirst());
            if (shape != Shape.GROUPED && shape != Shape.UNGROUPED) return ordered;
            var groups = KeyGroups.by(Long.class, (Long id) -> id <= 9 ? 1L : 2L).bind(FLOOR, value -> value)
                    .groupWhen((keys, count) -> shape == Shape.GROUPED, 0L).assumeInRange();
            return ordered.where(f -> f.compare(QCappedItem.ID, Op.GTE, Expr.param(FLOOR))).keyGroups(groups);
        });
        var builder = QCappedOrder.query().fetch(plan).where(f -> f.lte(QCappedOrder.ID, 18L))
                .orderBy(QCappedOrder.ID.asc());
        var rows = new ArrayList<CappedOrder>();
        switch (shape) {
            case OFFSET, PRIMARY_FIRST -> {
                if (shape == Shape.PRIMARY_FIRST) builder = builder.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0));
                var query = builder.build();
                for (int i = 0; i < 3; i++) {
                    begin(shape, i, 6);
                    var page = executor.page(query, PageSpec.of(i, 6), CountMode.NO_COUNT);
                    assertThat(page.hasNext()).isEqualTo(i < 2);
                    active.value("hasNext " + i, page.hasNext());
                    finish(shape, i, page.content());
                    rows.addAll(page.content());
                }
            }
            case KEYSET -> {
                var query = builder.keyset().build();
                var spec = KeysetSpec.first(6);
                for (int i = 0; i < 3; i++) {
                    begin(shape, i, 6);
                    var page = executor.page(query, spec);
                    assertThat(page.hasNext()).isEqualTo(i < 2);
                    assertThat(page.nextCursor().isPresent()).isEqualTo(i < 2);
                    assertThat(page.previousCursor().isPresent()).isEqualTo(i > 0);
                    active.value("next " + i, page.nextCursor());
                    active.value("previous " + i, page.previousCursor());
                    finish(shape, i, page.content());
                    rows.addAll(page.content());
                    if (i < 2) spec = KeysetSpec.after(page.nextCursor().orElseThrow(), 6);
                }
            }
            case EXPORT -> {
                begin(shape, 0, 6);
                executor.export(builder.build(), ExportOptions.of(6), page -> {
                    int i = paths.size();
                    finish(shape, i, page);
                    begin(shape, i + 1, 6);
                    return page;
                }, rows::add);
                assertThat(active.finishPage()).allSatisfy(q -> assertThat(q.rows()).isZero());
                assertThat(paths).hasSize(3);
            }
            default -> {
                begin(shape, 0, 18);
                if (shape == Shape.BY_KEYS) rows.addAll(executor.byKeys(builder.build(), IDS).values());
                else rows.addAll(executor.list(builder.build(), Limit.of(18)));
                finish(shape, 0, rows);
            }
        }
        return rows;
    }

    private static boolean correlated(Shape shape) {
        return shape == Shape.NESTED || shape == Shape.FILTER || shape == Shape.CUSTOM;
    }

    private void begin(Shape shape, int index, int size) {
        int parents = size + 1 + (shape == Shape.PRIMARY_FIRST ? size + 1 : 0);
        active.bounds(Math.max(8, size + 1), 1);
        active.capturePage(parents + children(index, size));
    }

    private int children(int index, int size) {
        return IDS.stream().skip((long) index * size).limit(size)
                .mapToInt(id -> Math.min(2, fixture.childCounts("diff_item").getOrDefault(id, 0))).sum();
    }

    private void finish(Shape shape, int index, List<CappedOrder> page) {
        var ranked = active.finishPage().stream().filter(q -> q.sql().contains("dense_rank(")).toList();
        int size = page.size();
        assertThat(size).isIn(6, 18);
        assertThat(ranked).hasSize(referencePath ? size : shape == Shape.GROUPED ? 6 : (size + 3) / 4);
        paths.add(ranked.size() == size);
        active.value("page " + index, page);
        if (fault == null) {
            assertThat(ranked.stream().mapToInt(DifferentialObservation.PageStatement::rows).sum())
                    .as(shape + " ref=" + referencePath).isEqualTo(children(index, size));
        }
        for (var statement : ranked) {
            assertThat(statement.rows()).isLessThanOrEqualTo(referencePath ? 2 : 8);
            if (shape == Shape.GROUPED || shape == Shape.UNGROUPED) {
                var binds = statement.binds();
                long key = ((Number) binds.get(2)).longValue();
                // A single-parent reference never needs extra rounds to group.
                long floor = shape == Shape.UNGROUPED && !referencePath ? 0L : key <= 9 ? 1L : 2L;
                int second = statement.sql().lastIndexOf(".id>=?");
                assertThat(second).isGreaterThan(statement.sql().indexOf(".id>=?"));
                int position = 1 + (int) statement.sql().substring(0, second).chars().filter(c -> c == '?').count();
                assertThat(binds.get(1)).isEqualTo(floor);
                assertThat(binds.get(position)).isEqualTo(floor);
            }
        }
    }

    @Override public void close() throws SQLException { factory.close(); }
}
