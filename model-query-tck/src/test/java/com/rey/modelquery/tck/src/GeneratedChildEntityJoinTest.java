package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.Column;
import com.rey.modelquery.annotations.FilterColumn;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.JoinEntity;
import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.fch.FetchTestSupport;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTarget;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

public class GeneratedChildEntityJoinTest {
    @Entity(name = "ChildOrder")
    @Table(name = "mq_orders")
    public static class Order {
        @Id Long id;
        @OneToMany
        @JoinColumn(name = "order_id", insertable = false, updatable = false)
        List<OrderLine> lines;
    }

    @Entity
    @Table(name = "mq_lines")
    public static class OrderLine {
        @Id Long id;
        @jakarta.persistence.Column(name = "order_id")
        Long orderId;
        String status = "OPEN";
        @ManyToOne OrderLine previous;
    }

    @Entity
    @Table(name = "mq_details")
    public static class Detail {
        @Id Long id;
        @jakarta.persistence.Column(name = "line_id", unique = true)
        Long lineId;
    }

    @Entity
    @Table(name = "mq_checked_details")
    public static class CheckedDetail {
        @Id Long id;
        // ASSERTED lets the fixture violate the key after the first successful read.
        @jakarta.persistence.Column(name = "line_id")
        Long lineId;
    }

    @QueryModel(root = OrderLine.class)
    @FilterColumn(name = "ORDER_ID", path = "orderId")
    @JoinEntity(name = "detail", entity = Detail.class, keyValidation = KeyJoinValidation.TRUST,
            on = @JoinEntity.On(column = "id", attribute = "lineId"))
    public record TrustedLine(@PrimaryKey Long id,
            @Column(entityJoin = "detail", attribute = "id") Long detailId) {}

    @QueryModel(root = OrderLine.class)
    @FilterColumn(name = "STATUS", path = "status")
    @FilterColumn(name = "ORDER_ID", path = "orderId")
    @JoinEntity(name = "detail", entity = Detail.class, keyValidation = KeyJoinValidation.TRUST,
            when = @JoinEntity.When(column = "STATUS", value = "OPEN"),
            on = @JoinEntity.On(column = "id", attribute = "lineId"))
    public record OpenLine(@PrimaryKey Long id,
            @Column(entityJoin = "detail", attribute = "id") Long detailId) {}

    @QueryModel(root = OrderLine.class)
    @FilterColumn(name = "ORDER_ID", path = "orderId")
    @JoinEntity(name = "checked", entity = CheckedDetail.class, type = JoinKind.INNER,
            uniqueness = Uniqueness.ASSERTED, keyValidation = KeyJoinValidation.CHECK,
            on = @JoinEntity.On(column = "id", attribute = "lineId"))
    public record CheckedLine(@PrimaryKey Long id,
            @Column(entityJoin = "checked", attribute = "id") Long detailId,
            @Join Optional<TrustedLine> previous) {
        private static final ThreadLocal<Integer> constructions = new ThreadLocal<>();

        public CheckedLine {
            Integer count = constructions.get();
            if (count != null) {
                constructions.set(count + 1);
            }
        }
    }

    @QueryModel(root = Order.class)
    public record JoinedOrder(@PrimaryKey Long id,
            @Child(foreignKey = "orderId") List<TrustedLine> lines,
            @Child(foreignKey = "orderId") List<CheckedLine> checkedLines,
            @Child(through = "lines") List<TrustedLine> linked,
            @Child(through = "lines") List<CheckedLine> checkedLinked,
            @Child(correlated = true) List<TrustedLine> matched,
            @Child(correlated = true) List<CheckedLine> checkedMatched) {}

    @ParameterizedTest(name = "{0}")
    @MethodSource("com.rey.modelquery.tck.src.KeyJoinFixture#targets")
    void ac_proc_73_keyed_and_through_children_keep_nested_joins_and_validation(TckTarget target) throws SQLException {
        assertThat(QTrustedLine.DETAIL.keyValidation()).contains(KeyJoinValidation.TRUST);
        assertThat(QCheckedLine.CHECKED.keyValidation()).contains(KeyJoinValidation.CHECK);
        assertThat(QCheckedLine.PREVIOUS_DETAIL.keyValidation()).contains(KeyJoinValidation.TRUST);
        try (var scratch = DifferentialDatabases.open(target);
                var factory = orderFactory(scratch.database())) {
            factory.inTransaction(session -> {
                var order = new Order();
                order.id = 1L;
                session.persist(order);
                var first = new OrderLine();
                first.id = 10L;
                first.orderId = order.id;
                session.persist(first);
                var second = new OrderLine();
                second.id = 11L;
                second.orderId = order.id;
                second.previous = first;
                session.persist(second);
                var detail = new Detail();
                detail.id = 20L;
                detail.lineId = first.id;
                session.persist(detail);
                session.persist(checkedDetail(30L));
            });
            var parent = FetchPlan.of(SelectSet.of(QJoinedOrder.ID));
            var trusted = FetchPlan.of(QTrustedLine.ALL);
            var checked = FetchPlan.of(QCheckedLine.ALL.with(QCheckedLine.PREVIOUS));
            var keyed = parent.child(QJoinedOrder.LINES, trusted).child(QJoinedOrder.CHECKED_LINES, checked);
            var through = parent.child(QJoinedOrder.LINKED, trusted).child(QJoinedOrder.CHECKED_LINKED, checked);
            var query = QJoinedOrder.query().fetch(keyed).build();
            var linked = QJoinedOrder.query().fetch(through).build();
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, Order.class, ModelQueryConfig.defaults());
                var first = new TrustedLine(10L, 20L);
                var second = new TrustedLine(11L, null);
                var match = new CheckedLine(11L, 30L, Optional.of(first));
                assertThat(executor.list(query, Limit.unlimited())).singleElement().satisfies(order -> {
                    assertThat(order.lines()).containsExactlyInAnyOrder(first, second);
                    assertThat(order.checkedLines()).containsExactly(match);
                });
                assertThat(executor.list(linked, Limit.unlimited())).singleElement().satisfies(order -> {
                    assertThat(order.linked()).containsExactlyInAnyOrder(first, second);
                    assertThat(order.checkedLinked()).containsExactly(match);
                });
            });
            var correlated = FetchPlan.of(SelectSet.of(QJoinedOrder.ID)).child(correlatedLines(),
                    FetchPlan.of(QTrustedLine.ALL),
                    (f, outer) -> f.compare(QTrustedLine.ORDER_ID, Op.EQ, outer.column(QJoinedOrder.ID)),
                    q -> q.unbounded());
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, Order.class, ModelQueryConfig.defaults());
                assertThat(executor.list(QJoinedOrder.query().fetch(correlated).build(), Limit.unlimited()))
                        .singleElement().satisfies(order -> assertThat(order.lines()).containsExactlyInAnyOrder(
                                new TrustedLine(10L, 20L), new TrustedLine(11L, null)));
            });
            factory.inTransaction(session -> session.persist(checkedDetail(31L)));
            for (var load : List.of(query, linked)) {
                factory.inSession(session -> {
                    var executor = ModelQueryExecutor.create(session, Order.class, ModelQueryConfig.defaults());
                    CheckedLine.constructions.set(0);
                    try {
                        assertThatThrownBy(() -> executor.list(load, Limit.unlimited()))
                                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                        failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213))
                                .hasMessageContaining("EntityJoin[checked:")
                                .hasMessageContaining("anchor values [11]")
                                .hasMessageContaining("model key [11]");
                        assertThat(CheckedLine.constructions.get()).isZero();
                    } finally {
                        CheckedLine.constructions.remove();
                    }
                });
            }
        }
    }

    @QueryModel(root = Order.class)
    public record OpenOrder(@PrimaryKey Long id,
            @Child(foreignKey = "orderId") List<OpenLine> lines,
            @Child(through = "lines") List<OpenLine> linked,
            @Child(correlated = true) List<OpenLine> matched) {}

    public static org.hibernate.SessionFactory orderFactory(TckDatabase database) {
        return KeyJoinFixture.factory(database, Order.class, OrderLine.class, Detail.class, CheckedDetail.class);
    }

    public static void seedOrders(org.hibernate.SessionFactory factory) {
        factory.inTransaction(session -> {
            for (long id : List.of(1L, 2L)) {
                var order = new Order();
                order.id = id;
                session.persist(order);
                for (long offset = 0; offset < 3; offset++) {
                    var line = new OrderLine();
                    line.id = id * 10 + offset;
                    line.orderId = id;
                    session.persist(line);
                    if (offset < 2) {
                        var detail = new Detail();
                        detail.id = 100 + line.id;
                        detail.lineId = line.id;
                        session.persist(detail);
                        var checked = checkedDetail(200 + line.id);
                        checked.lineId = line.id;
                        session.persist(checked);
                    }
                }
            }
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("com.rey.modelquery.tck.src.KeyJoinFixture#targets")
    void ac_proc_77_correlated_children_keep_nested_joins_and_validation(TckTarget target) throws SQLException {
        checkCorrelated(target, false);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("com.rey.modelquery.tck.src.KeyJoinFixture#targets")
    void ac_proc_78_correlated_children_rank_joined_rows_and_check_duplicates(TckTarget target) throws SQLException {
        checkCorrelated(target, true);
    }

    private static void checkCorrelated(TckTarget target, boolean ranked) throws SQLException {
        try (var scratch = DifferentialDatabases.open(target);
                var factory = orderFactory(scratch.database())) {
            seedOrders(factory);
            factory.inTransaction(session -> {
                var empty = new Order();
                empty.id = 3L;
                session.persist(empty);
                for (long id : List.of(1L, 2L)) {
                    long base = id * 10;
                    session.find(OrderLine.class, base + 1).previous = session.find(OrderLine.class, base);
                    var tied = new OrderLine();
                    tied.id = base + 3;
                    tied.orderId = id;
                    session.persist(tied);
                }
            });
            var plan = FetchPlan.of(SelectSet.of(QJoinedOrder.ID))
                    .child(QJoinedOrder.MATCHED, FetchPlan.of(QTrustedLine.ALL),
                            (f, outer) -> f.compare(QTrustedLine.ORDER_ID, Op.EQ, outer.column(QJoinedOrder.ID)),
                            q -> ranked ? q.orderBy(QTrustedLine.DETAIL_ID.desc().nullsFirst()).firstPerParent(3)
                                    : q.unbounded())
                    .child(QJoinedOrder.CHECKED_MATCHED, FetchPlan.of(QCheckedLine.ALL.with(QCheckedLine.PREVIOUS)),
                            (f, outer) -> f.compare(QCheckedLine.ORDER_ID, Op.EQ, outer.column(QJoinedOrder.ID)),
                            q -> ranked ? q.orderBy(QCheckedLine.ID.desc()).firstPerParent(1) : q.unbounded());
            var query = QJoinedOrder.query().fetch(plan).orderBy(QJoinedOrder.ID.asc()).build();
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, Order.class, ModelQueryConfig.defaults());
                var orders = executor.list(query, Limit.unlimited());
                assertThat(orders).extracting(JoinedOrder::id).containsExactly(1L, 2L, 3L);
                assertThat(orders.get(2).matched()).isEmpty();
                assertThat(orders.get(2).checkedMatched()).isEmpty();
                for (var order : orders.subList(0, 2)) {
                    long base = order.id() * 10;
                    var first = new TrustedLine(base, base + 100);
                    var second = new TrustedLine(base + 1, base + 101);
                    var third = new TrustedLine(base + 2, null);
                    var fourth = new TrustedLine(base + 3, null);
                    var match = new CheckedLine(base + 1, base + 201, Optional.of(first));
                    if (ranked) {
                        assertThat(order.matched()).containsExactly(third, fourth, second);
                        assertThat(order.checkedMatched()).containsExactly(match);
                    } else {
                        assertThat(order.matched()).containsExactlyInAnyOrder(first, second, third, fourth);
                        assertThat(order.checkedMatched()).containsExactlyInAnyOrder(
                                new CheckedLine(base, base + 200, Optional.empty()), match);
                    }
                }
            });
            factory.inTransaction(session -> session.persist(checkedDetail(31L)));
            factory.inSession(session -> {
                var executor = ModelQueryExecutor.create(session, Order.class, ModelQueryConfig.defaults());
                CheckedLine.constructions.set(0);
                try {
                    assertThatThrownBy(() -> executor.list(query, Limit.unlimited()))
                            .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213))
                            .hasMessageContaining("EntityJoin[checked:")
                            .hasMessageContaining("anchor values [11]");
                    assertThat(CheckedLine.constructions.get()).isZero();
                } finally {
                    CheckedLine.constructions.remove();
                }
            });
        }
    }

    @org.junit.jupiter.api.Test
    void ac_proc_78_correlated_entity_join_still_refuses_key_groups() {
        assertThatThrownBy(() -> FetchPlan.of(QJoinedOrder.ALL).child(QJoinedOrder.MATCHED,
                FetchPlan.of(QTrustedLine.ALL),
                (f, outer) -> f.compare(QTrustedLine.ORDER_ID, Op.EQ, outer.column(QJoinedOrder.ID)),
                q -> q.firstPerParent(1).keyGroups(KeyGroups.by(Long.class, key -> key).assumeInRange())))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1711));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("com.rey.modelquery.tck.src.KeyJoinFixture#targets")
    void ac_proc_74_rank_after_the_join_and_check_duplicates(TckTarget target) throws SQLException {
        try (var scratch = DifferentialDatabases.open(target);
                var factory = orderFactory(scratch.database())) {
            seedOrders(factory);
            var plan = FetchPlan.of(SelectSet.of(QJoinedOrder.ID));
            for (var field : List.of(QJoinedOrder.LINES, QJoinedOrder.LINKED)) {
                plan = plan.child(field, FetchPlan.of(QTrustedLine.ALL),
                        q -> q.orderBy(QTrustedLine.ID.desc()).firstPerParent(2));
            }
            for (var field : List.of(QJoinedOrder.CHECKED_LINES, QJoinedOrder.CHECKED_LINKED)) {
                plan = plan.child(field, FetchPlan.of(QCheckedLine.ALL),
                        q -> q.orderBy(QCheckedLine.ID.desc()).firstPerParent(1));
            }
            var query = QJoinedOrder.query().fetch(plan).orderBy(QJoinedOrder.ID.asc()).build();
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, Order.class, ModelQueryConfig.defaults());
                var orders = executor.list(query, Limit.unlimited());
                assertThat(orders).extracting(JoinedOrder::id).containsExactly(1L, 2L);
                for (var order : orders) {
                    long base = order.id() * 10;
                    assertThat(order.lines()).containsExactly(new TrustedLine(base + 2, null),
                            new TrustedLine(base + 1, base + 101));
                    assertThat(order.linked()).isEqualTo(order.lines());
                    assertThat(order.checkedLines()).extracting(CheckedLine::detailId).containsExactly(base + 201);
                    assertThat(order.checkedLinked()).isEqualTo(order.checkedLines());
                }
            });
            factory.inTransaction(session -> session.persist(checkedDetail(31L)));
            var checks = new SoftAssertions();
            for (var field : List.of(QJoinedOrder.CHECKED_LINES, QJoinedOrder.CHECKED_LINKED)) {
                var ranked = FetchPlan.of(SelectSet.of(QJoinedOrder.ID)).child(field, FetchPlan.of(QCheckedLine.ALL),
                        q -> q.orderBy(QCheckedLine.ID.desc()).firstPerParent(1));
                var duplicate = QJoinedOrder.query().where(f -> f.eq(QJoinedOrder.ID, 1L)).fetch(ranked).build();
                factory.inSession(session -> {
                    var executor = ModelQueryExecutor.create(session, Order.class, ModelQueryConfig.defaults());
                    CheckedLine.constructions.set(0);
                    try {
                        assertThatThrownBy(() -> executor.list(duplicate, Limit.unlimited()))
                                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                        failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213));
                        checks.assertThat(CheckedLine.constructions.get())
                                .as("%s constructions", field.name()).isZero();
                    } finally {
                        CheckedLine.constructions.remove();
                    }
                });
            }
            checks.assertAll();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("com.rey.modelquery.tck.src.KeyJoinFixture#targets")
    void ac_proc_74_charge_both_ranked_join_conditions(TckTarget target) throws SQLException {
        checkJoinBinds(target, false);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("com.rey.modelquery.tck.src.KeyJoinFixture#targets")
    void ac_proc_78_charge_both_correlated_join_conditions(TckTarget target) throws SQLException {
        checkJoinBinds(target, true);
    }

    private static void checkJoinBinds(TckTarget target, boolean correlated) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), sql -> {
                    statements.add(sql);
                    return sql;
                }, Order.class, OrderLine.class, Detail.class, CheckedDetail.class)) {
            seedOrders(factory);
            factory.inTransaction(session -> {
                var closed = new OrderLine();
                closed.id = 9L;
                closed.orderId = 1L;
                closed.status = "CLOSED";
                session.persist(closed);
                var detail = new Detail();
                detail.id = 109L;
                detail.lineId = closed.id;
                session.persist(detail);
            });
            var checks = new SoftAssertions();
            var parent = FetchPlan.of(SelectSet.of(QOpenOrder.ID));
            var lines = FetchPlan.of(QOpenLine.ALL);
            var fields = correlated ? List.of("matched") : List.of("lines", "linked");
            for (var field : fields) {
                var plan = correlated
                        ? parent.child(QOpenOrder.MATCHED, lines,
                                (f, outer) -> f.compare(QOpenLine.ORDER_ID, Op.EQ, outer.column(QOpenOrder.ID)),
                                q -> q.firstPerParent(2))
                        : parent.child(field.equals("lines") ? QOpenOrder.LINES : QOpenOrder.LINKED, lines,
                                q -> q.firstPerParent(2));
                var query = QOpenOrder.query().fetch(plan).orderBy(QOpenOrder.ID.asc()).build();
                // Each round binds one key twice, two OPEN conditions, rank and limit.
                var exact = ModelQueryConfig.defaults().vendorProfiles(
                        List.of(FetchTestSupport.limited(scratch.database(), 1024, 6)));
                var shortByOne = ModelQueryConfig.defaults().vendorProfiles(
                        List.of(FetchTestSupport.limited(scratch.database(), 1024, 5)));
                factory.inSession(session -> {
                    var executor = ModelQueryExecutor.create(session, Order.class, exact);
                    statements.clear();
                    var orders = executor.list(query, Limit.unlimited());
                    var binds = statements.stream().skip(1).map(sql -> sql.chars().filter(c -> c == '?').count());
                    checks.assertThat(binds.toList()).as("%s child binds", field).containsExactly(6L, 6L);
                    checks.assertThat(orders).as("%s joined rows", field)
                            .extracting(order -> correlated ? order.matched()
                                    : field.equals("lines") ? order.lines() : order.linked())
                            .containsExactly(List.of(new OpenLine(9L, null), new OpenLine(10L, 110L)),
                                    List.of(new OpenLine(20L, 120L), new OpenLine(21L, 121L)));
                    var refused = ModelQueryExecutor.create(session, Order.class, shortByOne);
                    statements.clear();
                    assertThatThrownBy(() -> refused.list(query, Limit.unlimited()))
                            .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                    failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1307));
                    assertThat(statements).isEmpty();
                });
            }
            checks.assertAll();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("com.rey.modelquery.tck.src.KeyJoinFixture#targets")
    void ac_proc_75_one_round_per_group_and_field(TckTarget target) throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), sql -> {
                    statements.add(sql);
                    return sql;
                }, Order.class, OrderLine.class, Detail.class, CheckedDetail.class)) {
            seedOrders(factory);
            var lineId = QueryParam.of("lineId", Long.class);
            var groups = KeyGroups.by(Long.class, (Long id) -> id).bind(lineId, id -> id * 10).assumeInRange();
            var plan = FetchPlan.of(SelectSet.of(QJoinedOrder.ID));
            for (var field : List.of(QJoinedOrder.LINES, QJoinedOrder.LINKED)) {
                plan = plan.child(field, FetchPlan.of(QTrustedLine.ALL),
                        q -> q.where(f -> f.compare(QTrustedLine.ID, Op.EQ, Expr.param(lineId))).keyGroups(groups));
            }
            var query = QJoinedOrder.query().fetch(plan).orderBy(QJoinedOrder.ID.asc()).build();
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, Order.class, ModelQueryConfig.defaults());
                statements.clear();
                var orders = executor.list(query, Limit.unlimited());
                assertThat(statements).hasSize(5);
                assertThat(orders).extracting(JoinedOrder::id).containsExactly(1L, 2L);
                for (var order : orders) {
                    long id = order.id() * 10;
                    assertThat(order.lines()).containsExactly(new TrustedLine(id, 100 + id));
                    assertThat(order.linked()).isEqualTo(order.lines());
                }
            });
        }
    }

    private static CorrelatedChildField<JoinedOrder, TrustedLine> correlatedLines() {
        return new CorrelatedChildField<>() {
            @Override
            public String name() {
                return "lines";
            }

            @Override
            public ColumnField<JoinedOrder, ?, ?> key() {
                return QJoinedOrder.ID;
            }

            @Override
            public boolean isToMany() {
                return true;
            }

            @Override
            public ModelQuery.Builder<?, ?, TrustedLine> query() {
                return QTrustedLine.query();
            }

            @Override
            public JoinedOrder with(JoinedOrder parent, List<TrustedLine> children) {
                return QJoinedOrder.LINES.with(parent, children);
            }
        };
    }

    private static CheckedDetail checkedDetail(long id) {
        var detail = new CheckedDetail();
        detail.id = id;
        detail.lineId = 11L;
        return detail;
    }
}
