package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.tck.col.CompositeNodeEntity;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;

public class FirstPerParentLoadTest {
    @QueryModel(root = CompositeNodeEntity.class)
    public record RankedNode(@PrimaryKey Integer tenantId, @PrimaryKey Long id, String name) {}

    @QueryModel(root = CustomerEntity.class)
    public record NodeOwner(@PrimaryKey Long id, @Child(foreignKey = "parentId") List<RankedNode> nodes) {}

    @QueryModel(root = CustomerEntity.class)
    public record CustomerLabelPaths(@PrimaryKey Long id, @Child(through = "orders.labels") List<LabelView> labels) {}

    @QueryModel(root = CompositeNodeEntity.class)
    public record SharedKey(@PrimaryKey Long parentId, @PrimaryKey Long id) {}

    @QueryModel(root = CompositeNodeEntity.class)
    public record NullableKey(@PrimaryKey String name) {}

    @QueryModel(root = CustomerEntity.class)
    public record KeyOwner(@PrimaryKey Long id, @Child(foreignKey = "parentId") List<SharedKey> shared,
            @Child(foreignKey = "parentId") List<NullableKey> nullable) {}

    private static void seedKeys(TckDatabase db) throws SQLException {
        try (var connection = db.getConnection(); var sql = connection.createStatement()) {
            sql.execute("create table customers (id bigint primary key)");
            sql.execute("create table composite_nodes (tenant_id integer, id bigint, parent_id bigint,"
                    + " name varchar(20), primary key (tenant_id, id))");
            sql.execute("insert into customers values (1)");
            sql.execute("insert into composite_nodes values (1,2,1,'second'), (1,1,1,null)");
        }
    }

    @TckTest
    void ac_fch_60_correlated_ties_close_by_child_key_and_short_lists_survive(TckDatabase db) {
        var status = ColumnField.of(OrderRef.class, QOrderRef.ROOT, "status", String.class);
        var plan = FetchPlan.of(QOrderPeers.ALL).child(QOrderPeers.LATER, FetchPlan.of(QOrderRef.ALL),
                (f, outer) -> f.compare(QOrderRef.ID, Op.LT, outer.column(QOrderPeers.ID)),
                c -> c.orderBy(status.asc()).firstPerParent(2));
        var query = QOrderPeers.query().where(f -> f.in(QOrderPeers.ID, List.of(1L, 2L, 12L)))
                .orderBy(QOrderPeers.ID.asc()).fetch(plan).build();
        withExecutor(JoinTestSupport.dataSource(db), OrderEntity.class, executor -> {
            for (var reader : List.of(executor,
                    DifferentialHooks.reference(executor, DifferentialHooks.Reference.CORRELATED_CHILD))) {
                var parents = reader.list(query, Limit.unlimited());
                assertThat(parents).extracting(OrderPeers::id).containsExactly(1L, 2L, 12L);
                assertThat(parents.get(0).later()).isEmpty();
                assertThat(parents.get(1).later()).extracting(OrderRef::id).containsExactly(1L);
                // Orders 3, 7 and 11 all have the first status, CANCELLED.
                assertThat(parents.get(2).later()).extracting(OrderRef::id).containsExactly(3L, 7L);
            }
        });
    }

    @TckTest
    void ac_fch_60_through_groups_filter_before_ranking_and_keep_empty_lists(TckDatabase db) {
        var minimum = QueryParam.of("minimum", Long.class);
        var groups = KeyGroups.by(Long.class, (Long key) -> key == 2 ? Long.MAX_VALUE : 4L)
                .bind(minimum, value -> value).assumeInRange();
        var plan = FetchPlan.of(QOrderLabelSet.ALL).child(QOrderLabelSet.LABELS, FetchPlan.of(QLabelView.ALL),
                c -> c.where(f -> f.compare(QLabelView.ID, Op.GTE, Expr.param(minimum)))
                        .keyGroups(groups).firstPerParent(1));
        var query = QOrderLabelSet.query().where(f -> f.lte(QOrderLabelSet.ID, 3L)).orderBy(QOrderLabelSet.ID.asc())
                .fetch(plan).build();
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, executor -> {
            var orders = executor.list(query, Limit.unlimited());
            assertThat(orders).extracting(OrderLabelSet::id).containsExactly(1L, 2L, 3L);
            assertThat(orders.get(0).labels()).extracting(LabelView::id).containsExactly(4L);
            assertThat(orders.get(1).labels()).isEmpty();
            assertThat(orders.get(2).labels()).extracting(LabelView::id).containsExactly(4L);
        }));
        assertThat(sql).hasSize(3);
        assertThat(sql.subList(1, 3)).extracting(FetchTestSupport::binds).containsExactly(8L, 6L);
    }

    @TckTest
    void ac_fch_60_a_shared_parent_and_child_key_is_projected_once(TckDatabase db) throws SQLException {
        try (var scratch = DifferentialDatabases.open(db.target())) {
            seedKeys(scratch.database());
            var plan = FetchPlan.of(QKeyOwner.ALL).child(QKeyOwner.SHARED, FetchPlan.of(QSharedKey.ALL),
                    q -> q.firstPerParent(1));
            var query = QKeyOwner.query().fetch(plan).build();
            SqlSnapshots.capture(scratch.database(), ds -> withExecutor(ds, CustomerEntity.class, executor ->
                    assertThat(executor.list(query, Limit.unlimited())).singleElement()
                            .satisfies(owner -> assertThat(owner.shared()).containsExactly(new SharedKey(1L, 1L)))));
        }
    }

    @TckTest
    void ac_gen_57_the_typed_composite_key_reads_one_row_and_refuses_null(TckDatabase db) throws SQLException {
        try (var scratch = DifferentialDatabases.open(db.target())) {
            seedKeys(scratch.database());
            var query = QRankedNode.query().select(QRankedNode.ALL).build();
            withExecutor(JoinTestSupport.dataSource(scratch.database()), CompositeNodeEntity.class, executor ->
                    assertThat(executor.one(query, QRankedNode.key(1, 2L)))
                            .contains(new RankedNode(1, 2L, "second")));
        }
        var refused = catchThrowable(() -> QRankedNode.KEY.attributeKey(Arrays.asList(1, null)));
        assertThatThrownBy(() -> QRankedNode.key(1, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(refused.getMessage());
    }

    @TckTest
    void ac_fch_60_a_null_child_key_survives_the_join_for_mq2201(TckDatabase db) throws SQLException {
        try (var scratch = DifferentialDatabases.open(db.target())) {
            seedKeys(scratch.database());
            var plan = FetchPlan.of(QKeyOwner.ALL).child(QKeyOwner.NULLABLE, FetchPlan.of(QNullableKey.ALL),
                    q -> q.orderBy(QNullableKey.NAME.asc().nullsFirst()).firstPerParent(1));
            var query = QKeyOwner.query().fetch(plan).build();
            SqlSnapshots.capture(scratch.database(), ds -> withExecutor(ds, CustomerEntity.class, executor ->
                    assertThatThrownBy(() -> executor.list(query, Limit.unlimited()))
                            .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ2201))));
        }
    }

    @TckTest
    void ac_fch_61_a_ranked_bag_cannot_select_a_sequence_even_on_an_empty_page(TckDatabase db) {
        var labels = FetchPlan.of(QLabelView.ALL.with(Expr.<LabelView>nextval("tck_seq")));
        var plan = FetchPlan.of(QOrderLabels.ALL).child(QOrderLabels.LABELS, labels, q -> q.firstPerParent(1));
        var query = QOrderLabels.query().where(f -> f.eq(QOrderLabels.ID, -1L)).fetch(plan).build();
        var sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class, executor ->
                assertThatThrownBy(() -> executor.list(query, Limit.unlimited()))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1509))));
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_fch_59_nulls_first_then_ties_closed_by_the_whole_child_key(TckDatabase db) throws SQLException {
        try (var scratch = DifferentialDatabases.open(db.target())) {
            var fixture = scratch.database();
            try (var connection = fixture.getConnection(); var sql = connection.createStatement()) {
                sql.execute("create table customers (id bigint primary key)");
                sql.execute("create table composite_nodes (tenant_id integer, id bigint, parent_id bigint,"
                        + " name varchar(20), primary key (tenant_id, id))");
                sql.execute("insert into customers values (1), (2), (3)");
                sql.execute("insert into composite_nodes values (2,8,1,'z'), (1,8,1,'z'), (1,5,1,'z'),"
                        + " (1,9,1,'z'), (2,3,1,'z'), (3,2,1,null), (2,1,1,'a'), (4,1,2,'b')");
            }
            var plan = FetchPlan.of(QNodeOwner.ALL).child(QNodeOwner.NODES, FetchPlan.of(QRankedNode.ALL),
                    c -> c.orderBy(QRankedNode.NAME.desc().nullsFirst()).firstPerParent(3));
            var query = QNodeOwner.query().orderBy(QNodeOwner.ID.asc()).fetch(plan).build();
            var statements = SqlSnapshots.assertMatches(fixture, "fch-59-ranked-nulls-first", ds ->
                    withExecutor(ds, CustomerEntity.class, executor ->
                            assertThat(executor.list(query, Limit.unlimited())).containsExactly(
                                    new NodeOwner(1L, List.of(new RankedNode(3, 2L, null),
                                            new RankedNode(1, 5L, "z"), new RankedNode(1, 8L, "z"))),
                                    new NodeOwner(2L, List.of(new RankedNode(4, 1L, "b"))),
                                    new NodeOwner(3L, List.of()))));
            assertThat(statements).hasSize(2);
        }
    }

    @TckTest
    void ac_fch_59_a_repeated_pair_and_two_paths_to_one_label_each_take_one_rank(TckDatabase db) throws SQLException {
        try (var scratch = DifferentialDatabases.open(db.target())) {
            var fixture = scratch.database();
            try (var connection = fixture.getConnection(); var sql = connection.createStatement()) {
                sql.execute("create table customers (id bigint primary key)");
                sql.execute("create table orders (id bigint primary key, customer_id bigint)");
                sql.execute("create table labels (id bigint primary key, name varchar(20))");
                sql.execute("create table order_labels (order_id bigint, label_id bigint)");
                sql.execute("insert into customers values (1), (2)");
                sql.execute("insert into orders values (1,1), (2,2), (3,2)");
                sql.execute("insert into labels values (1,'a'), (2,'b'), (3,'c'), (4,'d')");
                sql.execute("insert into order_labels values (1,0)"); // No such label to rank.
                sql.execute("insert into order_labels values (1,1), (1,1), (1,2), (1,3), (2,1), (2,4), (3,1), (3,3)");
            }
            var labels = FetchPlan.of(QLabelView.ALL);
            var a = new LabelView(1L, "a");
            var b = new LabelView(2L, "b");
            var c = new LabelView(3L, "c");
            var d = new LabelView(4L, "d");
            var orders = FetchPlan.of(QOrderLabels.ALL).child(QOrderLabels.LABELS, labels, q -> q.firstPerParent(2));
            var byOrder = QOrderLabels.query().orderBy(QOrderLabels.ID.asc()).fetch(orders).build();
            var byOrderSql = SqlSnapshots.capture(fixture, ds -> withExecutor(ds, OrderEntity.class, executor ->
                    assertThat(executor.list(byOrder, Limit.unlimited())).containsExactly(
                            new OrderLabels(1L, List.of(a, b)), new OrderLabels(2L, List.of(a, d)),
                            new OrderLabels(3L, List.of(a, c)))));
            assertRankedCollection(byOrderSql);

            var customers = FetchPlan.of(QCustomerLabelPaths.ALL)
                    .child(QCustomerLabelPaths.LABELS, labels, q -> q.firstPerParent(2));
            var byCustomer = QCustomerLabelPaths.query().orderBy(QCustomerLabelPaths.ID.asc()).fetch(customers).build();
            var byCustomerSql = SqlSnapshots.capture(fixture, ds -> withExecutor(ds, CustomerEntity.class, executor ->
                    assertThat(executor.list(byCustomer, Limit.unlimited())).containsExactly(
                            new CustomerLabelPaths(1L, List.of(a, b)), new CustomerLabelPaths(2L, List.of(a, c)))));
            assertRankedCollection(byCustomerSql);
        }
    }

    private static void assertRankedCollection(List<String> statements) {
        assertThat(statements).hasSize(2);
        assertThat(statements.get(1)).containsIgnoringCase("select distinct").containsIgnoringCase("dense_rank()");
    }
}
