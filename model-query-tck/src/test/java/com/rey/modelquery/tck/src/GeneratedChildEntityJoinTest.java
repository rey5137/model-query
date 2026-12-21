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
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class GeneratedChildEntityJoinTest {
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
            @Child(through = "lines") List<CheckedLine> checkedLinked) {}

    @ParameterizedTest(name = "{0}")
    @MethodSource("com.rey.modelquery.tck.src.KeyJoinFixture#targets")
    void ac_proc_73_keyed_and_through_children_keep_nested_joins_and_validation(TckTarget target) throws SQLException {
        assertThat(QTrustedLine.DETAIL.keyValidation()).contains(KeyJoinValidation.TRUST);
        assertThat(QCheckedLine.CHECKED.keyValidation()).contains(KeyJoinValidation.CHECK);
        assertThat(QCheckedLine.PREVIOUS_DETAIL.keyValidation()).contains(KeyJoinValidation.TRUST);
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), Order.class, OrderLine.class,
                        Detail.class, CheckedDetail.class)) {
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
