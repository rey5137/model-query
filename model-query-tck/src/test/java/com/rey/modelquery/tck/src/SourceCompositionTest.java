package com.rey.modelquery.tck.src;

import static com.rey.modelquery.tck.src.CompositionReads.SIZE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.Aggregate;
import com.rey.modelquery.annotations.AggregateFunction;
import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Computed;
import com.rey.modelquery.annotations.Discriminator;
import com.rey.modelquery.annotations.GroupBy;
import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.JoinSource;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.SourceColumn;
import com.rey.modelquery.annotations.SourceModel;
import com.rey.modelquery.annotations.Transient;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Enricher;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.ExpressionDefinition;
import com.rey.modelquery.core.ExpressionField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.KeysetNullKeys;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.NullableSortEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.fch.OrderPatrons;
import com.rey.modelquery.tck.fch.Patron;
import com.rey.modelquery.tck.fch.QOrderPatrons;
import com.rey.modelquery.tck.fch.QPatron;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/** Joined chains, fetch-plan parents and grouped and discriminated source identities (AC-SRC-78..80). */
public class SourceCompositionTest {

    private static final SourceQuery<RankedOrderSource> ORDERS = QRankedOrderSource.source(
            QOrderSource.source().where(f -> f.lte(QOrderSource.ID, 8L)).build()).build();

    @SourceModel(root = OrderEntity.class)
    public record NewOrderBranch(@Discriminator("NEW") @PrimaryKey String branch, @PrimaryKey Long id) {}

    @SourceModel(root = OrderEntity.class, shape = NewOrderBranch.class)
    public record PaidOrderBranch(@Discriminator("PAID") @PrimaryKey String branch, @PrimaryKey Long id) {}

    @SourceModel(root = NewOrderBranch.class)
    public record OrderBranches(@PrimaryKey String branch, @PrimaryKey Long id) {}

    private static final String FEED = "select 'NEW' as branch,id from orders where id<=16 union all "
            + "select 'PAID' as branch,id from orders where id<=16";

    private record Match(Long id, Long value) {}

    private static SourceQuery<NewOrderBranch> feed() {
        return QNewOrderBranch.source().where(f -> f.lte(QNewOrderBranch.ID, 16L)).build()
                .unionAll(QPaidOrderBranch.source().where(f -> f.lte(QPaidOrderBranch.ID, 16L)).build());
    }

    @TckTest
    void ac_src_78_left_and_inner_joins_read_plain_grouped_and_discriminated_chains(TckDatabase db)
            throws SQLException {
        var groups = QQuantitySource.source().where(f -> f.lte(QQuantitySource.QUANTITY, 6)).build();
        try (var reads = new CompositionReads(db)) {
            for (var kind : List.of(JoinKind.LEFT, JoinKind.INNER)) {
                joined(reads, kind, ORDERS, QRankedQuantityTier.source(groups).build(),
                        QOrderBranches.source(feed()).build());
            }
        }
    }

    private void joined(CompositionReads reads, JoinKind kind, SourceQuery<RankedOrderSource> orders,
            SourceQuery<RankedQuantityTier> groups,
            SourceQuery<OrderBranches> feed) throws SQLException {
        var order = TableField.root(OrderEntity.class);
        var id = ColumnField.of(Match.class, order, "id", Long.class);
        var simple = SourceJoin.of("ranked", RankedOrderSource.class, kind,
                List.of(SourceJoin.on(id, QRankedOrderSource.ID)));
        join(reads, kind, OrderEntity.class, order, id, simple, orders, QRankedOrderSource.ID,
                "orders", "select id from orders where id<=8", "o.id=s.id", "s.id", 1L);

        var item = TableField.root(OrderItemEntity.class);
        var itemId = ColumnField.of(Match.class, item, "id", Long.class);
        var quantity = ColumnField.of(Match.class, item, "quantity", Integer.class);
        var group = SourceJoin.of("tiers", RankedQuantityTier.class, kind,
                List.of(SourceJoin.on(quantity, QRankedQuantityTier.QUANTITY)));
        join(reads, kind, OrderItemEntity.class, item, itemId, group, groups, QRankedQuantityTier.LINE_COUNT,
                "order_items", "select quantity,count(*) as n from order_items where quantity<=6 group by quantity",
                "o.quantity=s.quantity", "s.n", 2_222L);

        var status = ColumnField.of(Match.class, order, "status", String.class);
        var union = SourceJoin.of("feed", OrderBranches.class, kind,
                List.of(SourceJoin.on(status, QOrderBranches.BRANCH), SourceJoin.on(id, QOrderBranches.ID)));
        join(reads, kind, OrderEntity.class, order, id, union, feed, QOrderBranches.ID,
                "orders", FEED, "o.status=s.branch and o.id=s.id", "s.id", 1L);
    }

    private <E, S> void join(CompositionReads reads, JoinKind kind, Class<E> entity,
            TableField<E, E> root,
            OrderedColumnField<Match, E, Long> id, SourceJoin<Match, S> join, SourceQuery<S> source,
            OrderedColumnField<S, ?, Long> field, String table, String inner, String on, String projected,
            long threshold)
            throws SQLException {
        var value = ColumnField.over(Match.class, join.root(), field).named("sourceValue");
        var builder = ModelQuery.builder(root, row -> new Match(row.get(id), row.get(value)))
                .joinSource(join, source).select(SelectSet.of(id, value))
                .primaryKey(com.rey.modelquery.core.PrimaryKey.of(id)).orderBy(id.asc());
        int unfiltered = 0;
        for (boolean filter : List.of(false, true)) {
            var query = filter ? builder.where(f -> f.lte(id, 12L).gt(value, threshold))
                    : builder.where(f -> f.lte(id, 12L));
            String ref = "select o.id," + projected + " from " + table + " o " + kind
                    + " join (" + inner + ") s on "
                    + on + " where o.id<=12" + (filter ? " and " + projected + ">" + threshold : "")
                    + " order by o.id";
            var expected = reads.rows(ref, r -> new Match(r.getLong(1), r.getObject(2, Long.class)));
            if (filter) {
                assertThat(expected).as(ref).hasSizeLessThan(unfiltered);
            } else {
                unfiltered = expected.size();
            }
            reads.keyed(entity, query, expected, Match::id);
        }
    }

    @QueryModel(root = RankedOrderSource.class)
    public record RankedParent(@PrimaryKey Long id, String status,
            @Child(key = "id", foreignKey = "id") List<OrderPatrons> children, @Transient String tag) {}

    @QueryModel(root = OrderEntity.class)
    @JoinSource(name = "ranked", source = RankedOrderSource.class, on = @JoinSource.On(column = "id", key = "id"),
            type = JoinKind.INNER)
    public record JoinedRankedParent(@PrimaryKey Long id,
            @SourceColumn(join = "ranked", field = "status") String status,
            @Child(key = "id", foreignKey = "id") List<OrderPatrons> children, @Transient String tag) {}

    @TckTest
    void ac_src_79_fetch_plan_loads_children_joins_and_enriches_both_chain_parents(TckDatabase db)
            throws SQLException {
        try (var reads = new CompositionReads(db)) {
            fetched(reads, ORDERS);
        }
    }

    private void fetched(CompositionReads reads, SourceQuery<RankedOrderSource> orders) throws SQLException {
        var children = FetchPlan.of(SelectSet.of(QOrderPatrons.ID))
                .join(QOrderPatrons.CUSTOMER_JOIN, FetchPlan.of(SelectSet.of(QPatron.ID)));
        var plan = FetchPlan.of(SelectSet.of(QRankedParent.ID, QRankedParent.STATUS))
                .child(QRankedParent.CHILDREN, children)
                .enrich(Enricher.of(page -> page.stream().map(p -> new RankedParent(p.id(), p.status(),
                        p.children(), tag(p.status(), p.children()))).toList(), QRankedParent.STATUS));
        var joined = FetchPlan.of(SelectSet.of(QJoinedRankedParent.ID, QJoinedRankedParent.STATUS))
                .child(QJoinedRankedParent.CHILDREN, children)
                .enrich(Enricher.of(page -> page.stream().map(p -> new JoinedRankedParent(p.id(), p.status(),
                        p.children(), tag(p.status(), p.children()))).toList(), QJoinedRankedParent.STATUS));

        var expected = reads.rows(
                "select o.id,o.status,c.id from orders o join customers c on o.customer_id=c.id "
                + "where o.id<=8 order by o.id", r -> {
                    var patron = new Patron(r.getLong(3), null, List.of(), null);
                    var child = new OrderPatrons(r.getLong(1), null, Optional.of(patron),
                            Optional.empty(), Optional.empty(), null);
                    return new RankedParent(r.getLong(1), r.getString(2), List.of(child),
                            r.getString(2) + "/" + r.getLong(1) + "/" + r.getLong(3));
                });
        reads.keyed(RankedOrderSource.class,
                QRankedParent.query(orders).orderBy(QRankedParent.ID.asc()).fetch(plan), expected, RankedParent::id);
        reads.keyed(OrderEntity.class,
                QJoinedRankedParent.query(orders).orderBy(QJoinedRankedParent.ID.asc()).fetch(joined),
                expected.stream().map(p -> new JoinedRankedParent(p.id(), p.status(), p.children(), p.tag())).toList(),
                JoinedRankedParent::id);
    }

    private static String tag(String status, List<OrderPatrons> children) {
        return status + "/" + children.get(0).id() + "/" + children.get(0).customer().orElseThrow().id();
    }

    @QueryModel(root = QuantitySource.class)
    public record QuantityGroup(@PrimaryKey Integer quantity, Long lineCount) {}

    @QueryModel(root = NewOrderBranch.class)
    public record OrderActivity(@PrimaryKey String branch, @PrimaryKey Long id) {}

    @TckTest
    void ac_src_80_grouped_and_discriminated_keys_traverse_both_ways(TckDatabase db) throws SQLException {
        var groups = QQuantitySource.source().where(f -> f.lte(QQuantitySource.QUANTITY, 6)).build();
        try (var reads = new CompositionReads(db)) {
            var quantities = reads.rows(
                    "select quantity,count(*) from order_items where quantity<=6 group by quantity order by quantity",
                    r -> new QuantityGroup(r.getInt(1), r.getLong(2)));
            reads.keyed(QuantitySource.class, QQuantityGroup.query(groups)
                    .select(QQuantityGroup.ALL).orderBy(QQuantityGroup.QUANTITY.asc()),
                    quantities, QuantityGroup::quantity);

            var activities = reads.rows("select branch,id from (" + FEED + ") s order by branch,id",
                    r -> new OrderActivity(r.getString(1), r.getLong(2)));
            reads.keyed(NewOrderBranch.class, QOrderActivity.query(feed()).select(QOrderActivity.ALL)
                    .orderBy(QOrderActivity.BRANCH.asc(), QOrderActivity.ID.asc()),
                    activities, row -> List.of(row.branch(), row.id()));
        }
    }

    @SourceModel(root = NullableSortEntity.class)
    public record BandValue(@PrimaryKey Long id, @Computed(DoubleSort.class) Integer band) {}

    @SourceModel(root = BandValue.class)
    public record SortBand(@PrimaryKey @GroupBy Integer band,
            @Aggregate(fn = AggregateFunction.COUNT) Long members) {}

    /** The next source groups a mapped column whose nullability is known only at execution (D-302). */
    public static final class DoubleSort implements ExpressionDefinition<BandValue, Integer> {
        public static final DoubleSort INSTANCE = new DoubleSort();

        private DoubleSort() {}

        @Override
        public ExpressionField<BandValue, Integer> expression() {
            var n = ColumnField.of(BandValue.class,
                    TableField.root(NullableSortEntity.class), "sortInt", Integer.class);
            return Expr.plus(n, n);
        }
    }

    @QueryModel(root = SortBand.class)
    public record BandGroup(@PrimaryKey Integer band, Long members) {}

    @TckTest
    void ac_src_80_a_null_group_tests_precedence_before_identity_and_only_keys_read_by_the_key_step(TckDatabase db)
            throws SQLException {
        var values = QBandValue.source().where(f -> f.lte(QBandValue.ID, 11L)).build();
        var source = QSortBand.source(values).build();
        var builder = QBandGroup.query(source).select(QBandGroup.ALL);
        var key = QBandGroup.BAND.asc();
        var implicit = builder.orderBy(key).keyset().build();
        var honour = ModelQueryConfig.defaults().keysetNullKeys(KeysetNullKeys.HONOUR_NULL_PRECEDENCE);
        try (var reads = new CompositionReads(db)) {
            // The default may put the NULL on either end. It must be visited and refused before key extraction.
            reads.withExecutor(SortBand.class, ModelQueryConfig.defaults(), executor ->
                    refused(MqCode.MQ2202, () -> readUntilNull(executor, implicit, 10)));
            for (boolean first : List.of(true, false)) {
                var expected = reads.rows("select b,n from (select sort_int+sort_int as b,count(*) as n "
                        + "from nullable_sort_rows where id<=11 group by sort_int+sort_int) s "
                        + "order by case when b is null then " + (first ? "0 else 1" : "1 else 0") + " end,b",
                        r -> new BandGroup(r.getObject(1, Integer.class), r.getLong(2)));
                assertThat(expected).hasSize(10);
                assertThat(expected).filteredOn(g -> g.band() == null).containsExactly(new BandGroup(null, 2L));
                var ordered = builder.orderBy(first ? key.nullsFirst() : key.nullsLast());
                var query = ordered.build();
                var seek = ordered.keyset().build();
                var pk = ordered.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
                int size = expected.size();
                reads.withExecutor(SortBand.class, honour, executor -> {
                    reads.content(executor, query, expected);
                    refused(MqCode.MQ2201, () -> readUntilNull(executor, seek, size));
                    for (var mode : List.of(CountMode.NO_COUNT, CountMode.INLINE_COUNT)) {
                        for (boolean back : List.of(false, true)) {
                            for (int i = 0; i < size; i += SIZE) {
                                int start = back ? size - SIZE - i : i;
                                var rows = expected.subList(start, start + SIZE);
                                // Offset zero reads content, even when its first identity is NULL (D-301).
                                if (start > 0 && rows.stream().anyMatch(row -> row.band() == null)) {
                                    refused(MqCode.MQ2201, () -> reads.page(executor, pk, size, mode, start));
                                    reads.assertParentReads(mode, 1); // Only the key step ran.
                                } else {
                                    assertThat(reads.page(executor, pk, size, mode, start)).isEqualTo(rows);
                                }
                            }
                        }
                    }
                    for (var export : List.of(query, seek, pk)) {
                        refused(MqCode.MQ2201, () -> CompositionReads.export(executor, export, size));
                    }
                });
                var nonNull = expected.stream().filter(g -> g.band() != null).toList();
                reads.lookups(SortBand.class, query, nonNull, BandGroup::band);
            }
        }
    }

    private static void readUntilNull(ModelQueryExecutor<SortBand> executor, ModelQuery<SortBand, ?, BandGroup> query,
            int size) {
        var page = executor.page(query, KeysetSpec.first(SIZE));
        for (int i = SIZE; i < size && page.hasNext(); i += SIZE) {
            page = executor.page(query, KeysetSpec.after(page.nextCursor().orElseThrow(), SIZE));
        }
    }

    private static void refused(MqCode code, Runnable read) {
        assertThatThrownBy(read::run).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                e -> assertThat(e.code()).isEqualTo(code));
    }
}
