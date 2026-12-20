package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.fch.FirstPerParentLoadTest.KeyOwner;
import com.rey.modelquery.tck.fch.QCustomerLabelPaths;
import com.rey.modelquery.tck.fch.QKeyOwner;
import com.rey.modelquery.tck.fch.QLabelView;
import com.rey.modelquery.tck.fch.QNullableKey;
import com.rey.modelquery.tck.fch.QNodeOwner;
import com.rey.modelquery.tck.fch.QOrderLabels;
import com.rey.modelquery.tck.fch.QRankedNode;
import com.rey.modelquery.tck.harness.TckDatabase;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Extra tables live in the generated fixture's scratch database (AC-FCH-62). */
final class RankedCollections {
    private final Set<Object> definitions = Collections.newSetFromMap(new IdentityHashMap<>());
    private final TckDatabase db;
    private boolean numberPairs;

    void numberPairs(boolean enabled) {
        numberPairs = enabled;
    }

    RankedCollections(TckDatabase db) throws SQLException {
        this.db = db;
        try (var connection = db.getConnection(); var sql = connection.createStatement()) {
            sql.execute("create table customers (id bigint primary key)");
            sql.execute("create table orders (id bigint primary key, customer_id bigint)");
            sql.execute("create table labels (id bigint primary key, name varchar(20))");
            sql.execute("create table order_labels (order_id bigint, label_id bigint)");
            sql.execute("create table composite_nodes (tenant_id integer, id bigint, parent_id bigint,"
                    + " name varchar(20), primary key (tenant_id, id))");
            sql.execute("insert into customers values (1), (2), (3)");
            sql.execute("insert into orders values (1,1), (2,2), (3,2)");
            sql.execute("insert into labels values (1,'a'), (2,'b'), (3,'c'), (4,'d')");
            sql.execute("insert into order_labels values (1,1), (1,1), (1,2), (1,3), (2,1), (2,4), (3,1), (3,3)");
            sql.execute("insert into composite_nodes values (2,8,1,'z'), (1,8,1,'z'), (1,5,1,'z'),"
                    + " (1,9,1,'z'), (2,3,1,'z'), (3,2,3,null), (2,1,1,'a'), (4,1,2,'b')");
        }
    }

    List<DifferentialRunner.Case> cases() {
        var labels = FetchPlan.of(QLabelView.ALL);
        var bag = FetchPlan.of(QOrderLabels.ALL).child(QOrderLabels.LABELS, labels, q -> q.firstPerParent(2));
        var through = FetchPlan.of(QCustomerLabelPaths.ALL)
                .child(QCustomerLabelPaths.LABELS, labels, q -> q.firstPerParent(2));
        var nodes = FetchPlan.of(QNodeOwner.ALL).child(QNodeOwner.NODES, FetchPlan.of(QRankedNode.ALL),
                q -> q.orderBy(QRankedNode.NAME.desc().nullsFirst()).firstPerParent(3));
        var nullable = FetchPlan.of(QKeyOwner.ALL).child(QKeyOwner.NULLABLE, FetchPlan.of(QNullableKey.ALL),
                q -> q.orderBy(QNullableKey.NAME.asc().nullsFirst()).firstPerParent(1));
        Supplier<ModelQuery<CustomerEntity, Long, KeyOwner>> failure = () ->
                QKeyOwner.query().orderBy(QKeyOwner.ID.asc()).fetch(nullable).build();
        return List.of(new DifferentialRunner.Case("null child key", "third parent",
                        path(CustomerEntity.class, 3, failure, true, MqCode.MQ2201),
                        List.of(path(CustomerEntity.class, 3, failure, false, MqCode.MQ2201))),
                test("bag", 6, OrderEntity.class,
                        () -> QOrderLabels.query().orderBy(QOrderLabels.ID.asc()).fetch(bag).build()),
                test("through", 4, CustomerEntity.class,
                        () -> QCustomerLabelPaths.query().orderBy(QCustomerLabelPaths.ID.asc()).fetch(through).build()),
                test("composite", 5, CustomerEntity.class,
                        () -> QNodeOwner.query().orderBy(QNodeOwner.ID.asc()).fetch(nodes).build()));
    }

    private <E, R> DifferentialRunner.Case test(String name, int children, Class<E> type,
            Supplier<ModelQuery<E, Long, R>> query) {
        return new DifferentialRunner.Case(name, "three parents", path(type, children, query, true, null),
                List.of(path(type, children, query, false, null)));
    }

    private <E, R> DifferentialRunner.Path path(Class<E> type, int children,
            Supplier<ModelQuery<E, Long, R>> query, boolean reference,
            MqCode failure) {
        return new DifferentialRunner.Path(reference ? "per parent" : "ranked rounds",
                reference ? DifferentialRunner.Expected.FALLBACK : DifferentialRunner.Expected.OPTIMISED,
                failure == null ? null : ModelQueryExecutionException.class, () -> {
                    try (var observation = new DifferentialObservation()) {
                        observation.bounds(Math.max(3, children), 1);
                        observation.capturePage(3 + children);
                        var observed = observation.dataSource(JoinTestSupport.dataSource(db));
                        try (var factory = JoinTestSupport.sessionFactory(observed);
                                var session = factory.withOptions()
                                        .statementInspector((StatementInspector) statement ->
                                                numberPairs && !reference
                                                        ? statement.replace("dense_rank()", "row_number()")
                                                        : statement).openSession()) {
                            var executor = ModelQueryExecutor.create(session, type,
                                    ModelQueryConfig.defaults());
                            var reader = reference ? DifferentialHooks.reference(executor,
                                    DifferentialHooks.Reference.FIRST_PER_PARENT) : executor;
                            try {
                                var definition = query.get();
                                assertThat(definitions.add(definition)).as("cold query definition").isTrue();
                                var rows = reader.list(definition, Limit.unlimited());
                                assertThat(failure).isNull();
                                assertThat(rows).hasSize(3);
                                observation.value("parents", rows);
                            } catch (ModelQueryExecutionException e) {
                                assertThat(e.code()).isEqualTo(failure);
                                observation.failed(e);
                            }
                        }
                        var statements = observation.finishPage();
                        if (failure != null) assertThat(observation.snapshot().failure().afterStatement()).isTrue();
                        assertThat(statements).hasSize(reference ? 4 : 2);
                        return new DifferentialRunner.Result(observation.snapshot(), List.of(statements.size() == 4));
                    }
                });
    }
}
