package com.rey.modelquery.tck.fch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.NullPrecedence;
import com.rey.modelquery.core.OrderField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.vendor.ChildStatements;
import com.rey.modelquery.portability.PortabilityCheck;
import com.rey.modelquery.portability.Target;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.LabelEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.portability.NoNullPrecedenceProviderSupport;
import com.rey.modelquery.tck.proc.CustomerView;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.Test;

/** AC-FCH-63: the order of a child ranked across a collection, whose outer statement is {@code SELECT DISTINCT}. */
class FirstPerParentOrderTest {
    @QueryModel(root = OrderEntity.class)
    public record RankedOrder(@PrimaryKey Long id, Long referrerId,
            @Join(attribute = "referrer") Optional<CustomerView> patron) {}

    @QueryModel(root = LabelEntity.class)
    public record RankedLabel(@PrimaryKey Long id, @Child(through = "orders") List<RankedOrder> through,
            @Child(foreignKey = "labels.id") List<RankedOrder> matched) {}

    @QueryModel(root = OrderEntity.class)
    public record SameReferrer(@PrimaryKey Long id,
            @Child(key = "id", foreignKey = "id") List<RankedOrder> orders) {}

    private static final int FIRST = 3;
    private static final ColumnField<RankedOrder, ?, Long> REFERRER_ID = QRankedOrder.REFERRER_ID;
    private static final ColumnField<RankedOrder, ?, String> REFERRER_NAME = QRankedOrder.PATRON_NAME;
    private static final SelectField<RankedOrder, Long> OR_ZERO = Expr.coalesce(QRankedOrder.REFERRER_ID, 0L);
    private static final SelectField<RankedOrder, String> OR_NONE = Expr.coalesce(QRankedOrder.PATRON_NAME, "none");
    private static final Map<String, Object> NULLS_LAST = Map.of(AvailableSettings.DEFAULT_NULL_ORDERING, "last");

    private static List<ChildField<RankedLabel, RankedOrder>> acrossACollection() {
        return List.of(QRankedLabel.THROUGH, QRankedLabel.MATCHED);
    }

    private static List<OrderField<RankedOrder, ?>> orders(SelectField<RankedOrder, ?> column,
            NullPrecedence... precedences) {
        var orders = new ArrayList<OrderField<RankedOrder, ?>>();
        for (NullPrecedence nulls : precedences) {
            orders.add(column.asc().nulls(nulls));
            orders.add(column.desc().nulls(nulls));
        }
        return orders;
    }

    /** The children select their id alone, so no order column is one the model asked for. */
    private static ModelQuery<LabelEntity, Long, RankedLabel> labels(ChildField<RankedLabel, RankedOrder> field,
            OrderField<RankedOrder, ?> order, boolean capped) {
        return labels(field, order, capped, 0);
    }

    private static ModelQuery<LabelEntity, Long, RankedLabel> labels(ChildField<RankedLabel, RankedOrder> field,
            OrderField<RankedOrder, ?> order, boolean capped, long from) {
        var child = FetchPlan.of(SelectSet.of(QRankedOrder.ID));
        var plan = FetchPlan.of(QRankedLabel.ALL).child(field, child,
                q -> capped ? q.orderBy(order).firstPerParent(FIRST) : q.orderBy(order).unbounded());
        return QRankedLabel.query().where(f -> f.gte(QRankedLabel.ID, from)).orderBy(QRankedLabel.ID.asc())
                .fetch(plan).build();
    }

    private static List<List<Long>> children(ModelQueryExecutor<LabelEntity> executor,
            ChildField<RankedLabel, RankedOrder> field, ModelQuery<LabelEntity, Long, RankedLabel> query) {
        return executor.list(query, Limit.unlimited()).stream()
                .map(label -> field == QRankedLabel.THROUGH ? label.through() : label.matched())
                .map(orders -> orders.stream().map(RankedOrder::id).toList()).toList();
    }

    private static void loads(TckDatabase db, Map<String, Object> settings, List<OrderField<RankedOrder, ?>> orders) {
        try (var factory = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db), settings)) {
            factory.inSession(em -> {
                var executor = ModelQueryExecutor.create(em, LabelEntity.class, ModelQueryConfig.defaults());
                for (var field : acrossACollection()) {
                    for (var order : orders) {
                        loads(executor, field, order);
                    }
                }
            });
        }
    }

    private static void loads(ModelQueryExecutor<LabelEntity> executor, ChildField<RankedLabel, RankedOrder> field,
            OrderField<RankedOrder, ?> order) {
        var all = children(executor, field, labels(field, order, false));
        assertThat(all).anySatisfy(ids -> assertThat(ids).hasSizeGreaterThan(FIRST));
        assertThat(children(executor, field, labels(field, order, true))).as("%s by %s", field, order)
                .isEqualTo(all.stream().map(ids -> ids.stream().limit(FIRST).toList()).toList());
    }

    private static void refused(TckDatabase db, Map<String, Object> settings,
            List<OrderField<RankedOrder, ?>> orders) {
        assertThat(SqlSnapshots.capture(db, ds -> {
            try (var factory = JoinTestSupport.sessionFactory(ds, settings)) {
                factory.inSession(em -> {
                    var executor = ModelQueryExecutor.create(em, LabelEntity.class, ModelQueryConfig.defaults());
                    for (var field : acrossACollection()) {
                        orders.forEach(order -> refused(executor, field, order));
                    }
                });
            }
        })).isEmpty();
    }

    private static void refused(ModelQueryExecutor<LabelEntity> executor, ChildField<RankedLabel, RankedOrder> field,
            OrderField<RankedOrder, ?> order) {
        var query = labels(field, order, true);
        var empty = labels(field, order, true, Long.MAX_VALUE);
        var load = query.fetch().orElseThrow().childLoads().get(0);
        assertThatThrownBy(() -> executor.page(empty, PageSpec.of(0, 1), CountMode.NO_COUNT))
                .as("%s by %s", field, order).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715))
                .hasMessageContaining("an order by " + order.column() + " across a collection");
        assertThatThrownBy(() -> ChildStatements.run(executor, load, List.of(1L, 2L)))
                .as("%s by %s", field, order).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715))
                .hasMessageContaining("an order by " + order.column() + " across a collection");
    }

    @TckTest
    void ac_fch_63_an_order_column_outside_the_selection_ranks_across_a_collection(TckDatabase db) {
        for (var column : List.<SelectField<RankedOrder, ?>>of(REFERRER_ID, REFERRER_NAME, OR_ZERO, OR_NONE)) {
            loads(db, Map.of(), orders(column, NullPrecedence.DEFAULT));
        }
    }

    @TckTest
    void ac_fch_63_a_plain_column_takes_either_null_precedence_across_a_collection(TckDatabase db) {
        for (var column : List.of(REFERRER_ID, REFERRER_NAME)) {
            loads(db, Map.of(), orders(column, NullPrecedence.FIRST, NullPrecedence.LAST));
            loads(db, NULLS_LAST, orders(column, NullPrecedence.DEFAULT));
        }
    }

    /** The provider says which precedences it emulates, a configured default included; each other one loads rows. */
    @TckTest
    void ac_fch_63_an_expression_is_refused_only_where_the_provider_emulates_its_precedence(TckDatabase db) {
        var renderer = new HibernateProviderSupport().nullPrecedence().orElseThrow();
        for (var settings : List.of(Map.<String, Object>of(), NULLS_LAST)) {
            var emulated = new ArrayList<OrderField<RankedOrder, ?>>();
            var rendered = new ArrayList<OrderField<RankedOrder, ?>>();
            try (var factory = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db), settings)) {
                var statement = factory.getCriteriaBuilder().createQuery(OrderEntity.class);
                for (var order : orders(OR_ZERO, NullPrecedence.values())) {
                    (renderer.emulates(statement, order.ascending(), order.nulls()) ? emulated : rendered).add(order);
                }
            }
            assertThat(rendered).isNotEmpty();
            loads(db, settings, rendered);
            refused(db, settings, emulated);
        }
    }

    @TckTest
    void ac_fch_63_an_emulated_precedence_refuses_an_expression_and_keeps_a_plain_column(TckDatabase db) {
        NoNullPrecedenceProviderSupport.emulating(() -> {
            for (var column : List.<SelectField<RankedOrder, ?>>of(OR_ZERO, OR_NONE)) {
                refused(db, Map.of(), orders(column, NullPrecedence.FIRST, NullPrecedence.LAST));
                loads(db, Map.of(), orders(column, NullPrecedence.DEFAULT));
            }
            loads(db, Map.of(), orders(REFERRER_ID, NullPrecedence.FIRST, NullPrecedence.LAST));
        });
    }

    @TckTest
    void ac_fch_63_the_portable_null_test_is_refused_for_every_column(TckDatabase db) {
        Runnable portable = () -> {
            for (var column : List.<SelectField<RankedOrder, ?>>of(REFERRER_ID, REFERRER_NAME, OR_ZERO)) {
                refused(db, Map.of(), orders(column, NullPrecedence.FIRST, NullPrecedence.LAST));
                loads(db, Map.of(), orders(column, NullPrecedence.DEFAULT));
            }
        };
        NoNullPrecedenceProviderSupport.serving(portable);
        NoNullPrecedenceProviderSupport.declining(portable);
    }

    @TckTest
    void ac_fch_63_a_configured_default_without_a_renderer_refuses_only_an_expression(TckDatabase db) {
        NoNullPrecedenceProviderSupport.serving(() -> {
            refused(db, NULLS_LAST, orders(OR_ZERO, NullPrecedence.DEFAULT));
            loads(db, NULLS_LAST, orders(REFERRER_ID, NullPrecedence.DEFAULT));
        });
    }

    @TckTest
    void ac_fch_63_without_a_collection_on_the_key_path_every_precedence_ranks(TckDatabase db) {
        Runnable keyed = () -> FetchTestSupport.withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class,
                executor -> {
                    for (var column : List.<SelectField<RankedOrder, ?>>of(REFERRER_ID, OR_ZERO)) {
                        for (var order : orders(column, NullPrecedence.values())) {
                            var query = QSameReferrer.query().where(f -> f.lte(QSameReferrer.ID, 3L))
                                    .orderBy(QSameReferrer.ID.asc())
                                    .fetch(FetchPlan.of(QSameReferrer.ALL).child(QSameReferrer.ORDERS,
                                            FetchPlan.of(SelectSet.of(QRankedOrder.ID)),
                                            q -> q.orderBy(order).firstPerParent(FIRST))).build();
                            assertThat(executor.list(query, Limit.unlimited())).as("%s", order).hasSize(3)
                                    .allSatisfy(parent -> assertThat(parent.orders()).extracting(RankedOrder::id)
                                            .containsExactly(parent.id()));
                        }
                    }
                });
        keyed.run();
        NoNullPrecedenceProviderSupport.serving(keyed);
        NoNullPrecedenceProviderSupport.emulating(keyed);
    }

    @Test
    void ac_fch_63_the_dry_run_refuses_an_order_distinct_can_reject() {
        var plain = labels(QRankedLabel.THROUGH, REFERRER_ID.asc().nullsLast(), true);
        var expression = labels(QRankedLabel.MATCHED, OR_ZERO.asc().nullsLast(), true);
        var postgres = Target.of(DatabaseVendor.POSTGRESQL, "17.0");
        var mysql = Target.of(DatabaseVendor.MYSQL, "8.4.0");
        NoNullPrecedenceProviderSupport.serving(() -> dryRun(plain, postgres, REFERRER_ID));
        dryRun(expression, mysql, OR_ZERO);
        check(expression, postgres).assertPortable();
        check(plain, mysql).assertPortable();
    }

    private static PortabilityCheck check(ModelQuery<LabelEntity, Long, RankedLabel> query, Target target) {
        return PortabilityCheck.of(List.of(LabelEntity.class, OrderEntity.class, OrderItemEntity.class,
                CustomerEntity.class), ModelQueryConfig.defaults()).targets(target)
                .call("RANKED", LabelEntity.class, executor -> executor.list(query, Limit.unlimited()));
    }

    private static void dryRun(ModelQuery<LabelEntity, Long, RankedLabel> query, Target target,
            SelectField<RankedOrder, ?> column) {
        assertThatThrownBy(() -> check(query, target).assertPortable()).isInstanceOf(AssertionError.class)
                .hasMessageContaining("RANKED on " + target + ": REFUSED MQ1715")
                .hasMessageContaining("an order by " + column + " across a collection");
    }
}
