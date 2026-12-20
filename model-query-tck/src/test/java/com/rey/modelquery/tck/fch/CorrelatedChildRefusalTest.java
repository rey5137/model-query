package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.col.TreatTestSupport.HOLDERS;
import static com.rey.modelquery.tck.col.TreatTestSupport.NUMBER;
import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.ChildQuery;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Correlated;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.NullPrecedence;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderField;
import com.rey.modelquery.core.Outer;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.TreatRenderer;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.col.OrderSummary;
import com.rey.modelquery.tck.col.TreatTestSupport;
import com.rey.modelquery.tck.col.TreatTestSupport.CountingRenderer;
import com.rey.modelquery.tck.col.TreatTestSupport.Holder;
import com.rey.modelquery.tck.col.TreatTestSupport.Payment;
import com.rey.modelquery.tck.col.TreatTestSupport.ServingProvider;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.JoinType;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;

/**
 * A correlated child's declaration and its refusals: the correlation recorded once into the plan, and each
 * {@code MQ1711}, {@code MQ1309}, {@code MQ1310} and {@code MQ1311} case refused when the plan is built or, for what
 * needs the provider's mapping or the child's customizer, before the parent's statement (spec api/15 R-FCH-25, D-138;
 * AC-FCH-56).
 */
class CorrelatedChildRefusalTest {

    private static final FetchPlan<OrderPeers> PEERS = FetchPlan.of(QOrderPeers.ALL);
    private static final FetchPlan<OrderRef> REF = FetchPlan.of(QOrderRef.ALL);
    private static final TableField<OrderEntity, OrderEntity> ROOT = TableField.root(OrderEntity.class);
    private static final TableField<OrderEntity, CustomerEntity> CUSTOMER =
            TableField.join(ROOT, "customer", JoinType.LEFT);
    private static final ColumnField<OrderPeers, CustomerEntity, Long> CUSTOMER_ID =
            ColumnField.of(OrderPeers.class, CUSTOMER, "id", Long.class);
    private static final TableField<Payment, Payment> TREAT_ROOT = TreatTestSupport.ROOT;
    private static final ColumnField<String, Payment, Long> PAYMENT_ID = TreatTestSupport.ID;

    /** A subtype nothing maps, for a treated node the refusal sees before any provider does. */
    private static final class Subtype extends OrderEntity {}

    /** The orders after each parent, matched on {@code lift}. */
    private static BiFunction<Filters<OrderRef>, Outer<OrderPeers, OrderRef>, Filters<OrderRef>> after(
            ColumnField<OrderPeers, ?, Long> lift) {
        return (f, outer) -> f.compare(QOrderRef.ID, Op.GT, outer.column(lift));
    }

    private static FetchPlan<OrderPeers> later(ColumnField<OrderPeers, ?, Long> lift,
            UnaryOperator<ChildQuery<OrderRef>> query) {
        return PEERS.child(QOrderPeers.LATER, REF, after(lift), query);
    }

    private static void refused(ThrowingCallable call, MqCode code, String message) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(code)).hasMessage(code.code() + ": " + message);
    }

    @Test
    void ac_fch_56_the_correlation_runs_once_into_a_new_plan() {
        var calls = new AtomicInteger();
        var plan = PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> {
            calls.incrementAndGet();
            return f.compare(QOrderRef.ID, Op.GT, outer.column(QOrderPeers.ID));
        }, q -> q.maxPerParent(3));
        var through = plan.child(QOrderPeers.NEXT, REF, after(CUSTOMER_ID), q -> q.unbounded());

        assertThat(calls).as("recorded once, when the plan names the child").hasValue(1);
        assertThat(PEERS.childLoads()).as("the plan it was called on is unchanged").isEmpty();
        assertThat(plan.childLoads()).singleElement().satisfies(load -> {
            assertThat(load.field().name()).isEqualTo("later");
            assertThat(load.maxPerParent()).isEqualTo(3);
        });
        assertThat(through.childLoads()).extracting(load -> load.field().name()).containsExactly("later", "next");
    }

    @Test
    void ac_fch_56_unbounded_replaces_an_earlier_bound() {
        var plan = later(QOrderPeers.ID, q -> q.maxPerParent(3).unbounded());

        assertThat(plan.childLoads().get(0).maxPerParent()).isZero();
    }

    @Test
    void ac_fch_56_a_correlated_child_loaded_twice_is_mq1703() {
        var plan = later(QOrderPeers.ID, ChildQuery::unbounded);

        assertThatThrownBy(() -> plan.child(QOrderPeers.LATER, REF, after(QOrderPeers.ID), ChildQuery::unbounded))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1703));
    }

    @Test
    void ac_fch_56_no_bound_written_is_mq1711() {
        String message = "OrderPeers.later: write maxPerParent(n), firstPerParent(n) or unbounded()"
                + " in its child query";

        refused(() -> later(QOrderPeers.ID, UnaryOperator.identity()), MqCode.MQ1711, message);
        refused(() -> later(QOrderPeers.ID, q -> q.where(f -> f.gt(QOrderRef.ID, 0L))), MqCode.MQ1711, message);
    }

    @Test
    void ac_fch_56_key_groups_are_mq1711() {
        refused(() -> later(QOrderPeers.ID, q -> q.unbounded()
                .keyGroups(KeyGroups.by(Long.class, key -> key).assumeInRange())), MqCode.MQ1711,
                "OrderPeers.later: a correlated child cannot group its keys");
    }

    @Test
    void ac_fch_56_a_correlation_that_lifts_nothing_is_mq1309() {
        refused(() -> PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> f.gt(QOrderRef.ID, 0L),
                ChildQuery::unbounded), MqCode.MQ1309, "OrderPeers.later: its correlation lifts no parent column; "
                        + "compare a child column with outer.column(...) of the parent");
    }

    @Test
    void ac_fch_56_a_sub_select_lifting_a_parent_column_is_mq1310() {
        var lift = new AtomicReference<ColumnField<OrderRef, OrderEntity, Long>>();
        refused(() -> PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> {
            lift.set(outer.column(QOrderPeers.ID));
            return f.exists(SubSelect.of(QOrderRef.ID), (g, inner) -> g.compare(QOrderRef.ID, Op.EQ, lift.get()));
        }, ChildQuery::unbounded), MqCode.MQ1310, "outer.OrderPeers.id: a sub-select in a child correlation cannot "
                + "lift the parent column");
    }

    @Test
    void ac_fch_56_a_scalar_sub_query_lifting_a_parent_column_is_mq1310() {
        var lift = new AtomicReference<ColumnField<OrderRef, OrderEntity, Long>>();
        refused(() -> PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> {
            lift.set(outer.column(QOrderPeers.ID));
            return f.gt(Correlated.count(OrderRef.class, SubSelect.of(QOrderRef.ID),
                    (g, inner) -> g.compare(QOrderRef.ID, Op.GT, lift.get())), 0L);
        }, ChildQuery::unbounded), MqCode.MQ1310, "outer.OrderPeers.id: a sub-select in a child correlation cannot "
                + "lift the parent column");
    }

    @Test
    void ac_fch_56_a_path_exists_in_the_correlation_may_read_the_lift() {
        var items = TableField.<OrderEntity, OrderItemEntity>join(QOrderRef.ROOT, "items", JoinType.INNER);
        var itemId = ColumnField.of(OrderRef.class, items, "id", Long.class);
        var plan = PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> f.exists(items,
                g -> g.compare(itemId, Op.GT, outer.column(QOrderPeers.ID))), ChildQuery::unbounded);

        assertThat(plan.childLoads()).hasSize(1);
    }

    @Test
    void ac_fch_56_a_lift_through_an_entity_join_is_mq1711() {
        var peer = EntityJoin.of("peer", OrderEntity.class, JoinKind.LEFT, List.of(EntityJoin.on(QOrderPeers.ID,
                "id")));
        var lift = ColumnField.of(OrderPeers.class, peer.root(), "id", Long.class);

        refused(() -> later(lift, ChildQuery::unbounded), MqCode.MQ1711, "OrderPeers.later: " + lift + " is not on "
                + "the parent root or its plain to-one associations; an entity or source join or a treated node "
                + "can't be read from the child's statement");
    }

    @Test
    void ac_fch_56_a_lift_through_a_source_join_is_mq1711() {
        var join = SourceJoin.of("peer", OrderRef.class, JoinKind.LEFT,
                List.of(SourceJoin.on(QOrderPeers.ID, QOrderRef.ID)));
        var lift = ColumnField.over(OrderPeers.class, join.root(), QOrderRef.ID);

        refused(() -> later(lift, ChildQuery::unbounded), MqCode.MQ1711, "OrderPeers.later: " + lift + " is not on "
                + "the parent root or its plain to-one associations; an entity or source join or a treated node "
                + "can't be read from the child's statement");
    }

    @Test
    void ac_fch_56_a_lift_off_a_treated_node_is_mq1711() {
        var lift = ColumnField.of(OrderPeers.class, ROOT.treat(Subtype.class), "id", Long.class);

        refused(() -> later(lift, ChildQuery::unbounded), MqCode.MQ1711, "OrderPeers.later: " + lift + " is not on "
                + "the parent root or its plain to-one associations; an entity or source join or a treated node "
                + "can't be read from the child's statement");
    }

    @Test
    void ac_fch_56_a_lift_crossing_a_join_whose_join_filter_reads_a_param_is_mq1711() {
        var param = QueryParam.of("store", Long.class);
        var plan = later(CUSTOMER_ID, ChildQuery::unbounded);
        var parent = QOrderPeers.query().where(f -> f.isNotNull(CUSTOMER_ID))
                .joinFilter(CUSTOMER, f -> f.compare(CUSTOMER_ID, Op.EQ, Expr.param(param))).bind(param, 1L);

        refused(() -> parent.fetch(plan).build(), MqCode.MQ1711, "OrderPeers.later: " + CUSTOMER_ID + " crosses a "
                + "join whose joinFilter reads a QueryParam, which the child's statement can't bind");
        assertThat(QOrderPeers.query().where(f -> f.isNotNull(CUSTOMER_ID))
                .joinFilter(CUSTOMER, f -> f.gt(CUSTOMER_ID, 0L)).fetch(plan).build().fetch())
                .as("a join filter that reads no param is part of the parent's join, which the child rebuilds")
                .isPresent();
    }

    @Test
    void ac_fch_56_a_correlation_reading_a_query_param_is_mq1711() {
        var param = QueryParam.of("floor", Long.class);
        String message = "OrderPeers.later: its correlation reads a QueryParam, which a correlation does not "
                + "support";

        refused(() -> PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> f.compare(QOrderRef.ID, Op.GT,
                outer.column(QOrderPeers.ID)).compare(QOrderRef.ID, Op.GTE, Expr.param(param)),
                ChildQuery::unbounded), MqCode.MQ1711, message);
        refused(() -> PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> f.compare(QOrderRef.ID, Op.GT,
                outer.column(QOrderPeers.ID)).exists(SubSelect.of(QOrderRef.ID),
                        (g, inner) -> g.compare(QOrderRef.ID, Op.EQ, inner.column(QOrderRef.ID))
                                .compare(QOrderRef.ID, Op.GTE, Expr.param(param))),
                ChildQuery::unbounded), MqCode.MQ1711, message);
        refused(() -> PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> f.compare(QOrderRef.ID, Op.GT,
                outer.column(QOrderPeers.ID)).compare(QOrderRef.ID, Op.GTE, Expr.plus(Expr.param(param), 1L)),
                ChildQuery::unbounded), MqCode.MQ1711, message);
        refused(() -> PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> f.compare(QOrderRef.ID, Op.GT,
                outer.column(QOrderPeers.ID)).gt(Correlated.count(OrderRef.class, SubSelect.of(QOrderRef.ID),
                        (g, inner) -> g.compare(QOrderRef.ID, Op.EQ, inner.column(QOrderRef.ID))
                                .compare(QOrderRef.ID, Op.GTE, Expr.param(param))), 0L),
                ChildQuery::unbounded), MqCode.MQ1711, message);
        // A param the child query binds is still the correlation's read, which the parent's contract can't carry.
        var bound = customized(QOrderPeers.LATER, QOrderRef.query().bind(param, 1L));
        refused(() -> PEERS.child(bound, REF, (f, outer) -> f.compare(QOrderRef.ID, Op.GT,
                outer.column(QOrderPeers.ID)).compare(QOrderRef.ID, Op.GTE, Expr.param(param)),
                ChildQuery::unbounded), MqCode.MQ1711, message);
        assertThat(PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> f.compare(QOrderRef.ID, Op.GT,
                outer.column(QOrderPeers.ID)).exists(SubSelect.of(QOrderRef.ID),
                        (g, inner) -> g.compare(QOrderRef.ID, Op.EQ, inner.column(QOrderRef.ID))
                                .gte(QOrderRef.ID, 1L)), ChildQuery::unbounded).childLoads())
                .as("the same correlation with a literal for the param").hasSize(1);
    }

    @Test
    void ac_fch_56_a_hand_written_child_query_with_no_primary_key_is_mq1711() {
        var keyless = customized(QOrderPeers.LATER,
                ModelQuery.builder(QOrderRef.ROOT, row -> new OrderRef(row.get(QOrderRef.ID), List.of())));

        refused(() -> PEERS.child(keyless, REF, after(QOrderPeers.ID), ChildQuery::unbounded), MqCode.MQ1711,
                "OrderPeers.later: its child query must be ungrouped and have a primary key, found none");
    }

    @Test
    void ac_fch_56_a_hand_written_grouped_child_query_is_mq1711() {
        var grouped = customized(QOrderPeers.LATER, ModelQuery.builder(QOrderRef.ROOT,
                row -> new OrderRef(row.get(QOrderRef.ID), List.of())).groupBy(QOrderRef.ID));

        refused(() -> PEERS.child(grouped, REF, after(QOrderPeers.ID), ChildQuery::unbounded), MqCode.MQ1711,
                "OrderPeers.later: its child query must be ungrouped and have a primary key, found a grouped one");
    }

    @Test
    void ac_fch_56_a_lift_read_in_the_child_where_is_mq1711() {
        var lift = new AtomicReference<ColumnField<OrderRef, OrderEntity, Long>>();
        refused(() -> PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> {
            lift.set(outer.column(QOrderPeers.ID));
            return f.compare(QOrderRef.ID, Op.GT, lift.get());
        }, q -> q.unbounded().where(f -> f.compare(QOrderRef.ID, Op.NE, lift.get()))), MqCode.MQ1711,
                "outer.OrderPeers.id: a correlated child's lift can only be read in the correlation that made it");
    }

    @Test
    void ac_fch_56_a_lift_read_in_the_child_order_is_mq1711() {
        var lift = new AtomicReference<ColumnField<OrderRef, OrderEntity, Long>>();
        refused(() -> PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> {
            lift.set(outer.column(QOrderPeers.ID));
            return f.compare(QOrderRef.ID, Op.GT, lift.get());
        }, q -> q.unbounded().orderBy(new OrderField<>(lift.get(), true, NullPrecedence.DEFAULT))), MqCode.MQ1711,
                "outer.OrderPeers.id: a correlated child's lift can only be read in the correlation that made it");
    }

    @Test
    void ac_fch_56_a_lift_read_in_the_child_selection_is_mq1711() {
        var lift = new AtomicReference<ColumnField<OrderRef, OrderEntity, Long>>();
        PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> {
            lift.set(outer.column(QOrderPeers.ID));
            return f.compare(QOrderRef.ID, Op.GT, lift.get());
        }, ChildQuery::unbounded);
        var selecting = FetchPlan.of(SelectSet.of(QOrderRef.ID, lift.get()));

        refused(() -> PEERS.child(QOrderPeers.LATER, selecting, after(QOrderPeers.ID), ChildQuery::unbounded),
                MqCode.MQ1711, "outer.OrderPeers.id: a correlated child's lift can only be read in the correlation "
                        + "that made it");
    }

    @Test
    void ac_fch_56_a_lift_read_in_the_child_join_filter_is_mq1711() {
        // A lift of the parent's customer join reads the same join key as the child's, so MQ1912 lets it through.
        var lift = new AtomicReference<ColumnField<OrderRef, CustomerEntity, Long>>();
        PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> {
            lift.set(outer.column(CUSTOMER_ID));
            return f.compare(QOrderRef.ID, Op.GT, lift.get());
        }, ChildQuery::unbounded);
        var customer = TableField.<OrderEntity, CustomerEntity>join(QOrderRef.ROOT, "customer", JoinType.LEFT);
        var customerId = ColumnField.of(OrderRef.class, customer, "id", Long.class);
        var filtered = customized(QOrderPeers.LATER,
                QOrderRef.query().joinFilter(customer, f -> f.compare(customerId, Op.NE, lift.get())));

        refused(() -> PEERS.child(filtered, REF, after(QOrderPeers.ID), ChildQuery::unbounded), MqCode.MQ1711,
                "outer." + CUSTOMER_ID + ": a correlated child's lift can only be read in the correlation that made "
                        + "it");
    }

    @Test
    void ac_fch_56_a_lift_read_in_a_nested_child_is_mq1711() {
        var twins = FetchPlan.of(QOrderTwins.ALL);
        var lift = new AtomicReference<ColumnField<OrderTwins, OrderEntity, Long>>();
        twins.child(QOrderTwins.LATER, twins, (f, outer) -> {
            lift.set(outer.column(QOrderTwins.ID));
            return f.compare(QOrderTwins.ID, Op.GT, lift.get());
        }, ChildQuery::unbounded);
        var nested = twins.child(QOrderTwins.SAME, twins,
                q -> q.where(f -> f.compare(QOrderTwins.ID, Op.NE, lift.get())));

        refused(() -> twins.child(QOrderTwins.LATER, nested,
                (f, outer) -> f.compare(QOrderTwins.ID, Op.GT, outer.column(QOrderTwins.ID)), ChildQuery::unbounded),
                MqCode.MQ1711, "outer.OrderTwins.id: a correlated child's lift can only be read in the correlation "
                        + "that made it");
    }

    @Test
    void ac_fch_56_a_lift_read_in_a_nested_child_after_a_treated_read_is_mq1711() {
        // The lift scan reads on past the child's treated selection: a scan stopped there would miss the nested lift.
        var twins = FetchPlan.of(QOrderTwins.ALL);
        var lift = new AtomicReference<ColumnField<OrderTwins, OrderEntity, Long>>();
        twins.child(QOrderTwins.LATER, twins, (f, outer) -> {
            lift.set(outer.column(QOrderTwins.ID));
            return f.compare(QOrderTwins.ID, Op.GT, lift.get());
        }, ChildQuery::unbounded);
        var treated = ColumnField.of(OrderTwins.class, QOrderTwins.ROOT.treat(Subtype.class), "id", Long.class);
        var nested = FetchPlan.of(SelectSet.of(QOrderTwins.ID, treated)).child(QOrderTwins.SAME, twins,
                q -> q.where(f -> f.compare(QOrderTwins.ID, Op.NE, lift.get())));

        refused(() -> twins.child(QOrderTwins.LATER, nested,
                (f, outer) -> f.compare(QOrderTwins.ID, Op.GT, outer.column(QOrderTwins.ID)), ChildQuery::unbounded),
                MqCode.MQ1711, "outer.OrderTwins.id: a correlated child's lift can only be read in the correlation "
                        + "that made it");
    }

    @Test
    void ac_fch_56_another_correlations_lift_is_mq1711() {
        var lift = new AtomicReference<ColumnField<OrderRef, OrderEntity, Long>>();
        var plan = PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> {
            lift.set(outer.column(QOrderPeers.ID));
            return f.compare(QOrderRef.ID, Op.GT, lift.get());
        }, ChildQuery::unbounded);

        refused(() -> plan.child(QOrderPeers.NEXT, REF, (f, outer) -> f.compare(QOrderRef.ID, Op.GT,
                outer.column(QOrderPeers.ID)).compare(QOrderRef.ID, Op.NE, lift.get()), ChildQuery::unbounded),
                MqCode.MQ1711, "outer.OrderPeers.id: a correlated child's lift can only be read in the correlation "
                        + "that made it");
    }

    @TckTest
    void ac_fch_56_a_lift_crossing_a_to_many_join_is_mq1311_before_any_statement(TckDatabase db) {
        var items = TableField.<OrderEntity, OrderItemEntity>join(ROOT, "items", JoinType.LEFT);
        var lift = ColumnField.of(OrderPeers.class, items, "id", Long.class);
        var q = QOrderPeers.query().orderBy(QOrderPeers.ID.asc()).fetch(later(lift, ChildQuery::unbounded)).build();

        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, executor ->
                refused(() -> executor.list(q, Limit.unlimited()), MqCode.MQ1311, lift + ": the lifted path crosses "
                        + "a to-many join; lift a root or to-one association column")));
        assertThat(sql).as("refused before the parent's statement").isEmpty();
    }

    @TckTest
    void ac_fch_56_a_lift_through_an_embedded_step_is_mq1711_before_any_statement(TckDatabase db) {
        var summary = TableField.<OrderEntity, OrderSummary>join(ROOT, "summary", JoinType.LEFT);
        var lift = ColumnField.of(OrderPeers.class, summary, "amount", BigDecimal.class);
        var plan = PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> f.compare(QOrderRef.ID, Op.GT,
                outer.column(QOrderPeers.ID)).isNotNull(outer.column(lift)), ChildQuery::unbounded);
        var q = QOrderPeers.query().orderBy(QOrderPeers.ID.asc()).fetch(plan).build();

        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, executor ->
                refused(() -> executor.list(q, Limit.unlimited()), MqCode.MQ1711, lift + ": the lifted path must "
                        + "follow the parent root or its plain to-one associations")));
        assertThat(sql).as("refused before the parent's statement").isEmpty();
    }

    @TckTest
    void ac_fch_56_a_lift_read_in_the_child_customizer_is_mq1711_before_any_statement(TckDatabase db) {
        var lift = new AtomicReference<ColumnField<OrderRef, OrderEntity, Long>>();
        var customized = customized(QOrderPeers.LATER,
                QOrderRef.query().customize((spec, joins, query, cb, phase) -> lift.get().path(joins)));
        var plan = PEERS.child(customized, REF, (f, outer) -> {
            lift.set(outer.column(QOrderPeers.ID));
            return f.compare(QOrderRef.ID, Op.GT, lift.get());
        }, ChildQuery::unbounded);
        var q = QOrderPeers.query().orderBy(QOrderPeers.ID.asc()).fetch(plan).build();

        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, executor ->
                refused(() -> executor.list(q, Limit.unlimited()), MqCode.MQ1711, "outer.OrderPeers.id: a correlated "
                        + "child's lift can only be read in the correlation that made it")));
        assertThat(sql).as("refused before the parent's statement").isEmpty();
    }

    @TckTest
    void ac_fch_56_a_lift_read_outside_any_correlation_keeps_mq1310(TckDatabase db) {
        var lift = new AtomicReference<ColumnField<OrderRef, OrderEntity, Long>>();
        PEERS.child(QOrderPeers.LATER, REF, (f, outer) -> {
            lift.set(outer.column(QOrderPeers.ID));
            return f.compare(QOrderRef.ID, Op.GT, lift.get());
        }, ChildQuery::unbounded);
        ModelQuery<OrderEntity, Long, OrderRef> standalone = QOrderRef.query().select(QOrderRef.ALL)
                .where(f -> f.compare(QOrderRef.ID, Op.EQ, lift.get())).orderBy(QOrderRef.ID.asc()).build();

        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> refused(
                () -> executor.list(standalone, Limit.unlimited()), MqCode.MQ1310,
                "outer.OrderPeers.id was resolved outside the correlation it was made in"));
    }

    @TckTest
    void ac_fch_56_a_treated_node_in_the_correlation_is_a_child_site_mq4016_before_any_statement(
            TckDatabase db) {
        // Each holder's payments whose card number is its label: the treated node is read on the child's root, in
        // the child's statement, so it is a CHILD site the provider's renderer is asked about (R-FCH-25, R-VND-26).
        var holderId = ColumnField.of(String.class, HOLDERS, "id", Long.class);
        var label = ColumnField.of(String.class, HOLDERS, "label", String.class);
        CorrelatedChildField<String, String> payments = new CorrelatedChildField<>() {
            @Override public String name() { return "payments"; }
            @Override public ColumnField<String, ?, ?> key() { return holderId; }
            @Override public boolean isToMany() { return true; }
            @Override public ModelQuery.Builder<?, ?, String> query() {
                return ModelQuery.builder(TREAT_ROOT, row -> String.valueOf(row.get(PAYMENT_ID)))
                        .primaryKey(PrimaryKey.of(PAYMENT_ID));
            }
            @Override public String with(String parent, List<String> children) { return parent + children; }
        };
        var plan = FetchPlan.of(SelectSet.of(holderId, label)).child(payments, FetchPlan.of(SelectSet.of(PAYMENT_ID)),
                (f, outer) -> f.compare(NUMBER, Op.EQ, outer.column(label)), q -> q.unbounded()
                        .orderBy(PAYMENT_ID.asc()));
        var q = ModelQuery.builder(HOLDERS, row -> row.get(label)).primaryKey(PrimaryKey.of(holderId))
                .orderBy(holderId.asc()).fetch(plan).build();
        // The engine refuses every CHILD site, so the provider's renderer (no measured CHILD cell) and one admitting
        // every site alike see MQ4016 before the parent's statement.
        for (TreatRenderer renderer : Arrays.asList(null, new CountingRenderer())) {
            assertThat(SqlSnapshots.capture(db, ds -> {
                try (SessionFactory factory = TreatTestSupport.factory(ds)) {
                    Runnable list = () -> factory.inSession(em -> assertThatThrownBy(() -> ModelQueryExecutor.create(
                            em, Holder.class, ModelQueryConfig.defaults()).list(q, Limit.unlimited()))
                            .isExactlyInstanceOf(ModelQueryConfigurationException.class)
                            .hasMessageContainingAll("String.payments.number", "CHILD [PREDICATE]")
                            .extracting(failure -> ((ModelQueryConfigurationException) failure).code())
                            .isEqualTo(MqCode.MQ4016));
                    if (renderer == null) {
                        list.run();
                    } else {
                        ServingProvider.serving(factory, renderer, list);
                    }
                }
            })).as(renderer == null ? "the provider's renderer" : "an admitting renderer").isEmpty();
        }
    }

    /** {@code field} with {@code query} as its child query, as a hand-written field may have. */
    private static CorrelatedChildField<OrderPeers, OrderRef> customized(
            CorrelatedChildField<OrderPeers, OrderRef> field, ModelQuery.Builder<?, ?, OrderRef> query) {
        return new CorrelatedChildField<>() {
            @Override
            public String name() {
                return field.name();
            }

            @Override
            public ColumnField<OrderPeers, ?, ?> key() {
                return field.key();
            }

            @Override
            public boolean isToMany() {
                return field.isToMany();
            }

            @Override
            public ModelQuery.Builder<?, ?, OrderRef> query() {
                return query;
            }

            @Override
            public OrderPeers with(OrderPeers parent, List<OrderRef> children) {
                return field.with(parent, children);
            }
        };
    }
}
