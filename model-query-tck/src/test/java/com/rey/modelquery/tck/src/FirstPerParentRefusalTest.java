package com.rey.modelquery.tck.src;

import static com.rey.modelquery.tck.col.TreatTestSupport.ROOT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Enricher;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.SourceFeature;
import com.rey.modelquery.jpa.vendor.ChildStatements;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.col.TreatTestSupport;
import com.rey.modelquery.tck.col.TreatTestSupport.Card;
import com.rey.modelquery.tck.col.TreatTestSupport.Payment;
import com.rey.modelquery.tck.fch.CustomerOrders;
import com.rey.modelquery.tck.fch.OrderLines;
import com.rey.modelquery.tck.fch.OrderRef;
import com.rey.modelquery.tck.fch.QBuyer;
import com.rey.modelquery.tck.fch.QCustomerOrders;
import com.rey.modelquery.tck.fch.QLabelOrders;
import com.rey.modelquery.tck.fch.QOrderBuyer;
import com.rey.modelquery.tck.fch.QOrderLines;
import com.rey.modelquery.tck.fch.QOrderPeers;
import com.rey.modelquery.tck.fch.QOrderRef;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.portability.NoEntityJoinProviderSupport;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import java.util.List;
import java.util.Optional;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.JoinType;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.SessionFactory;

/** R-FCH-27 checks the child even when the page has no parents (D-138). */
class FirstPerParentRefusalTest {

    private static final FetchPlan<OrderLines> ORDERS = FetchPlan.of(QOrderLines.ALL);

    @TckTest
    void ac_fch_61_an_extra_root_in_a_keyed_customizer_is_refused_before_sql(TckDatabase db) {
        var custom = new Field<>(QCustomerOrders.ID, QOrderLines.ID,
                QOrderLines.query().customize((spec, joins, query, cb, phase) -> query.from(OrderItemEntity.class)));
        refused(db, customers(custom, ORDERS));
    }

    @TckTest
    void ac_fch_61_a_correlated_order_through_items_and_a_correlated_optional_fail_before_sql(TckDatabase db) {
        var code = ColumnField.of(OrderRef.class, QOrderRef.ITEMS_TABLE, "productCode", String.class);
        var list = FetchPlan.of(QOrderPeers.ALL).child(QOrderPeers.LATER, FetchPlan.of(QOrderRef.ALL),
                (f, outer) -> f.compare(QOrderRef.ID, Op.GT, outer.column(QOrderPeers.ID)),
                c -> c.orderBy(code.asc()).firstPerParent(1));
        var optional = FetchPlan.of(QOrderPeers.ALL).child(QOrderPeers.NEXT, FetchPlan.of(QOrderRef.ALL),
                (f, outer) -> f.compare(QOrderRef.ID, Op.EQ, outer.column(QOrderPeers.ID)),
                c -> c.firstPerParent(1));
        refused(db, QOrderPeers.query().where(f -> f.eq(QOrderPeers.ID, -1L)).fetch(list).build(),
                QOrderPeers.query().where(f -> f.eq(QOrderPeers.ID, -1L)).fetch(optional).build());
    }

    @TckTest
    void ac_fch_61_a_cap_needs_a_renderer_and_window_support(TckDatabase db) {
        var query = customers(QCustomerOrders.ORDERS, ORDERS);
        var noWindows = ModelQueryConfig.defaults().vendorProfiles(List.of(
                SourceQueryExecutionTest.withoutSourceFeature(db, SourceFeature.WINDOW)));
        // Provider discovery is cached per factory. Only the first factory runs without services.
        var sql = SqlSnapshots.capture(db, ds -> {
            JoinTestSupport.withoutServices(() -> {
                try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
                    sf.inSession(em -> assertThatThrownBy(() -> page(em, ModelQueryConfig.defaults(), query))
                            .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ4014))
                            .hasMessageContaining("SourceRenderer"));
                }
            });
            try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
                sf.inSession(em -> assertThatThrownBy(() -> page(em, noWindows, query))
                        .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ4015))
                        .hasMessageContaining("SourceFeature.WINDOW"));
            }
        });
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_fch_61_ranked_preflight_needs_a_padding_bound_even_without_an_in_filter(TckDatabase db) {
        var builder = QCustomerOrders.query().orderBy(QCustomerOrders.ID.asc()).fetch(FetchPlan.of(QCustomerOrders.ALL)
                .child(QCustomerOrders.ORDERS, ORDERS, c -> c.firstPerParent(1)));
        var query = builder.build();
        var keyset = builder.keyset().build();
        var load = query.fetch().orElseThrow().childLoads().get(0);
        var sql = SqlSnapshots.capture(db, ds -> NoEntityJoinProviderSupport.serving(() -> {
            try (var factory = JoinTestSupport.sessionFactory(ds)) {
                factory.inSession(em -> {
                    var executor = ModelQueryExecutor.create(em, CustomerEntity.class, ModelQueryConfig.defaults());
                    List<ThrowingCallable> calls = List.of(
                            () -> executor.list(query, Limit.of(0)),
                            () -> executor.first(query),
                            () -> executor.one(query),
                            () -> executor.one(query, 1L),
                            () -> executor.byKeys(query, List.of()),
                            () -> executor.page(query, PageSpec.of(0, 1), CountMode.COUNT),
                            () -> executor.page(keyset, KeysetSpec.first(1)),
                            () -> executor.export(query, ExportOptions.of(1), page -> page, row -> { }),
                            () -> ChildStatements.run(executor, load, List.of(1L)));
                    calls.forEach(call -> assertThatThrownBy(call)
                            .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ4014))
                            .hasMessageContaining("cannot bound bind padding for a ranked child"));
                });
            }
        }));
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_fch_61_collections_outside_the_key_path_and_optional_children_are_refused(TckDatabase db) {
        var code = QOrderLines.ITEM_CODE;
        var byItem = FetchPlan.of(QCustomerOrders.ALL).child(QCustomerOrders.ORDERS, ORDERS,
                q -> q.orderBy(code.asc()).firstPerParent(1));
        var through = FetchPlan.of(QLabelOrders.ALL).child(QLabelOrders.ORDERS, ORDERS,
                q -> q.where(f -> f.eq(code, "P001")).firstPerParent(1));
        var optional = FetchPlan.of(QOrderBuyer.ALL).child(QOrderBuyer.BUYER, FetchPlan.of(QBuyer.ALL),
                q -> q.firstPerParent(1));
        var custom = new Field<>(QCustomerOrders.ID, QOrderLines.ID,
                QOrderLines.query().customize(JoinTestSupport.itemJoin("P001")));
        refused(db, QCustomerOrders.query().where(f -> f.eq(QCustomerOrders.ID, -1L)).fetch(byItem).build(),
                customers(QCustomerOrders.ORDERS, FetchPlan.of(QOrderLines.ALL.with(code))),
                customers(QCustomerOrders.ORDERS, ORDERS.enrich(Enricher.of(rows -> rows, code))),
                customers(custom, ORDERS),
                QLabelOrders.query().where(f -> f.eq(QLabelOrders.ID, -1L)).fetch(through).build(),
                QOrderBuyer.query().where(f -> f.eq(QOrderBuyer.ID, -1L)).fetch(optional).build());
    }

    @TckTest
    void ac_fch_61_reusing_the_foreign_key_collection_for_an_order_selection_or_filter_is_refused(TckDatabase db) {
        var items = TableField.<OrderEntity, OrderItemEntity>join(QOrderLines.ROOT, "items", JoinType.INNER);
        var key = ColumnField.of(OrderLines.class, items, "id", Long.class);
        var quantity = ColumnField.of(OrderLines.class, items, "quantity", Integer.class);
        var field = new Field<>(QCustomerOrders.ID, key, QOrderLines.query());
        var ordered = FetchPlan.of(QCustomerOrders.ALL).child(field, ORDERS,
                q -> q.orderBy(quantity.asc()).firstPerParent(2));
        var filtered = FetchPlan.of(QCustomerOrders.ALL).child(field, ORDERS,
                q -> q.where(f -> f.eq(quantity, 1)).firstPerParent(2));
        refused(db, QCustomerOrders.query().where(f -> f.eq(QCustomerOrders.ID, -1L)).fetch(ordered).build(),
                customers(field, FetchPlan.of(QOrderLines.ALL.with(quantity))),
                customers(field, ORDERS.enrich(Enricher.of(rows -> rows, quantity))),
                QCustomerOrders.query().where(f -> f.eq(QCustomerOrders.ID, -1L)).fetch(filtered).build());
    }

    @TckTest
    void ac_fch_61_a_string_partition_or_a_child_without_a_row_key_is_refused(TckDatabase db) {
        var byName = new Field<>(QCustomerOrders.NAME, QOrderLines.STATUS, QOrderLines.query());
        refused(db, customers(byName, ORDERS));

        // The plan itself already knows these two shapes, before there is even an executor.
        var root = TableField.root(OrderEntity.class);
        var rows = ModelQuery.builder(root, row ->
                new OrderLines(row.get(QOrderLines.ID), null, null, List.of(), null));
        var plain = new Field<>(QCustomerOrders.ID, QOrderLines.ID, rows);
        var grouped = new Field<>(QCustomerOrders.ID, QOrderLines.ID, rows.groupBy(QOrderLines.ID));
        var totals = FetchPlan.of(SelectSet.<OrderLines>of(QOrderLines.ID, Agg.count(root)));
        assertThatThrownBy(() -> customers(plain, ORDERS))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715))
                .hasMessageContaining("no primary key");
        assertThatThrownBy(() -> customers(grouped, totals))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715))
                .hasMessageContaining("a grouped child");
    }

    @TckTest
    void ac_fch_61_a_treat_source_or_source_join_cannot_go_inside_the_ranked_body(TckDatabase db) {
        var id = TreatTestSupport.ID;
        var number = TreatTestSupport.NUMBER;
        var payments = new Field<>(QCustomerOrders.ID, id,
                ModelQuery.builder(ROOT, row -> row.get(number)).primaryKey(PrimaryKey.of(id)));
        var source = QOrderSource.source().build();
        var feed = new Field<>(QCustomerOrders.ID, QOrderFeed.ID, QOrderFeed.query(source));
        var join = SourceJoin.of("feed", OrderSource.class, JoinKind.LEFT,
                List.of(SourceJoin.on(QOrderLines.ID, QOrderSource.ID)));
        var joined = new Field<>(QCustomerOrders.ID, QOrderLines.ID, QOrderLines.query().joinSource(join, source));
        refused(db, customers(payments, FetchPlan.of(SelectSet.of(id, number))),
                customers(feed, FetchPlan.of(QOrderFeed.ALL)), customers(joined, ORDERS));
    }

    private static <C> ModelQuery<CustomerEntity, Long, CustomerOrders> customers(
            ChildField<CustomerOrders, C> field, FetchPlan<C> plan) {
        return QCustomerOrders.query().where(f -> f.eq(QCustomerOrders.ID, -1L))
                .fetch(FetchPlan.of(QCustomerOrders.ALL).child(field, plan, q -> q.firstPerParent(1))).build();
    }

    private static void refused(TckDatabase db, ModelQuery<?, ?, ?>... queries) {
        var sql = SqlSnapshots.capture(db, ds -> {
            try (SessionFactory sf = JoinTestSupport.sessionFactory(ds, Payment.class, Card.class,
                    TreatTestSupport.Holder.class, TreatTestSupport.Bank.class)) {
                sf.inSession(em -> {
                    for (var query : queries) {
                        assertThatThrownBy(() -> page(em, ModelQueryConfig.defaults(), query))
                                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715));
                    }
                });
            }
        });
        assertThat(sql).isEmpty();
    }

    private static <E> void page(EntityManager em, ModelQueryConfig config, ModelQuery<E, ?, ?> query) {
        var executor = ModelQueryExecutor.create(em, query.rootEntity(), config);
        executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT);
    }

    private record Field<C>(ColumnField<CustomerOrders, ?, ?> key, ColumnField<C, ?, ?> id,
            ModelQuery.Builder<?, ?, C> query)
            implements ChildField<CustomerOrders, C> {
        public String name() { return "rows"; }
        public Optional<ColumnField<C, ?, ?>> foreignKey() { return Optional.of(id); }
        public Optional<TableField<?, ?>> through() { return Optional.empty(); }
        public boolean isToMany() { return true; }
        public CustomerOrders with(CustomerOrders parent, List<C> rows) { throw new AssertionError(); }
    }
}
