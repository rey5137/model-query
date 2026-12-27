package com.rey.modelquery.tck.src;

import static com.rey.modelquery.tck.src.RightJoinRefusalTest.refused;
import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.LikeMode;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.StatementShape;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.CriteriaBuilder;
import java.util.List;
import java.util.function.UnaryOperator;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;

/** Only a port has capacity. Other hubs have a grade too (R-VND-26). */
class RightJoinSubtypeTest {
    @Entity(name = "RouteNode")
    @Inheritance(strategy = InheritanceType.JOINED)
    @Table(name = "mq_rj_node")
    static class Node {
        @Id
        Long id;
        Integer code;
        @ManyToOne
        Node next;
    }

    @MappedSuperclass
    static class Rated extends Node {
        Integer rating;
    }

    @Entity(name = "RouteHub")
    @Table(name = "mq_rj_hub")
    static class Hub extends Rated {
        Integer grade;
        @ManyToOne
        Node onward;
    }

    @MappedSuperclass
    static class Named extends Hub {
        String label;
    }

    @Entity(name = "RoutePort")
    @Table(name = "mq_rj_port")
    static class Port extends Named {
        Integer capacity;
    }

    private static final TableField<Node, Node> root = TableField.root(Node.class);
    private static final TableField<Node, Port> port = TableField.<Node, Node>join(root, "next", RIGHT)
            .treat(Port.class);
    private static final ColumnField<Object, Node, Long> id = ColumnField.of(Object.class, root, "id", Long.class);
    private static final ColumnField<Object, Node, Integer> code = number(root, "code");
    private static final ColumnField<Object, Port, Integer> grade = number(port, "grade");
    private static final ColumnField<Object, Port, Integer> capacity = number(port, "capacity");

    private static <E> ColumnField<Object, E, Integer> number(TableField<?, E> path, String field) {
        return ColumnField.of(Object.class, path, field, Integer.class);
    }

    private static SessionFactory routes() {
        var factory = AgreeEntities.schema(TckDatabases.get(TckTarget.h2()), null, Node.class, Hub.class, Port.class);
        factory.inTransaction(s -> {
            var port = new Port();
            port.capacity = 8;
            port.label = "South";
            var hub = new Hub();
            var start = new Node();
            start.id = 1L;
            hub.id = 2L;
            port.id = 3L;
            start.next = hub;
            hub.next = port;
            port.next = start;
            hub.onward = port.onward = start;
            hub.grade = port.grade = 2;
            hub.rating = port.rating = 4;
            start.code = hub.code = port.code = 1;
            var detached = new Node();
            detached.id = 4L;
            s.persist(detached);
            s.persist(start);
            s.persist(hub);
            s.persist(port);
        });
        return factory;
    }

    private static ModelQuery<Node, Long, Object> routes(UnaryOperator<Filters<Object>> test) {
        return ModelQuery.<Node, Object>builder(root, row -> row.get(id)).select(SelectSet.of(id, capacity))
                .primaryKey(PrimaryKey.of(id)).where(test).build();
    }

    private static void unsafe(Session s, UnaryOperator<Filters<Object>> test) {
        var executor = ModelQueryExecutor.create(s, Node.class, ModelQueryConfig.defaults());
        var query = routes(test);
        refused(s, MqCode.MQ4016, () -> executor.list(query, Limit.unlimited()));
        refused(s, MqCode.MQ4016, () -> executor.count(query));
    }

    @Test
    void ac_col_79_null_safe_comparisons_can_match_other_subtypes() {
        try (var factory = routes(); var s = factory.openSession()) {
            var below = number(TableField.<Port, Node>join(port, "next", LEFT), "code");
            unsafe(s, f -> f.distinctFromColumn(capacity, code));
            unsafe(s, f -> f.notDistinctFromColumn(capacity, code));
            unsafe(s, f -> f.distinctFromColumn(below, code));
            unsafe(s, f -> f.notDistinctFromColumn(below, code));
        }
    }

    @Test
    void ac_col_79_the_middle_table_can_match_a_plain_hub() {
        try (var factory = routes(); var s = factory.openSession()) {
            unsafe(s, f -> f.gt(grade, 0));
            unsafe(s, f -> f.isNotNull(grade));
            unsafe(s, f -> f.in(grade, List.of(2, 3)));
            unsafe(s, f -> f.between(grade, 1, 3));
            unsafe(s, f -> f.gt(number(port, "rating"), 0));
            unsafe(s, f -> f.gt(number(TableField.<Port, Node>join(port, "onward", LEFT), "code"), 0));
        }
    }

    @Test
    void ac_col_79_an_alternative_or_a_function_can_keep_a_missing_port() {
        try (var factory = routes(); var s = factory.openSession()) {
            unsafe(s, f -> f.or(a -> a.gt(capacity, 0), b -> b.gt(grade, 0)));
            unsafe(s, f -> f.not(a -> a.isNotNull(capacity)));
            unsafe(s, f -> f.gt(Expr.coalesce(capacity, 1), 0));
            unsafe(s, f -> f.isNotNull(Expr.coalesce(capacity, 1)));
        }
    }

    // Exercise the provider proof directly. The public treat site check can refuse a nested read first.
    @Test
    void ac_col_79_preflight_requires_a_value_on_every_way_the_filter_can_hold() {
        try (var factory = routes(); var s = factory.openSession()) {
            var renderer = new HibernateProviderSupport().treats(factory).orElseThrow();
            CriteriaBuilder cb = s.getCriteriaBuilder();
            var query = cb.createQuery(Integer.class);
            var from = query.from(Node.class);
            var target = cb.treat(from.<Node, Node>join("next", RIGHT), Port.class);
            var value = target.<Integer>get("capacity");
            var middle = target.<Integer>get("grade");
            query.select(value);
            for (var test : List.of(cb.or(cb.isNotNull(value), cb.gt(value, 4)),
                    cb.not(cb.or(cb.isNull(value), cb.lt(middle, 0))),
                    cb.and(cb.isNotNull(value), cb.isNotNull(middle)), cb.not(cb.equal(value, 1)),
                    cb.equal(cb.literal(8), value), cb.notEqual(value, 1), cb.lt(value, 9),
                    cb.le(value, 9), cb.ge(value, 1))) {
                assertThat(renderer.preflight(s, query.where(test), StatementShape.CONTENT, List.of())).isEmpty();
            }
            for (var test : List.of(cb.or(cb.isNotNull(value), cb.isNotNull(middle)),
                    cb.not(cb.and(cb.isNull(value), cb.isNull(middle))),
                    cb.isNotNull(cb.coalesce(value, 1)), cb.isNull(value))) {
                assertThat(renderer.preflight(s, query.where(test), StatementShape.CONTENT, List.of()))
                        .hasValueSatisfying(reason -> assertThat(reason).contains("other subtypes"));
            }
        }
    }

    @Test
    void ac_col_79_required_values_and_inner_steps_keep_only_routes_to_ports() {
        try (var factory = routes(); var s = factory.openSession()) {
            var executor = ModelQueryExecutor.create(s, Node.class, ModelQueryConfig.defaults());
            var expected = s.createNativeQuery("select n.id from mq_rj_node n join mq_rj_port p on n.next_id=p.id",
                    Long.class).getResultList();
            assertThat(expected).containsExactly(2L);
            var label = ColumnField.of(Object.class, port, "label", String.class);
            for (var test : List.<UnaryOperator<Filters<Object>>>of(
                    f -> f.gt(capacity, 0), f -> f.gt(number(port, "code"), 0),
                    f -> f.between(capacity, 1, 9), f -> f.in(capacity, List.of(8, 9)),
                    f -> f.isNotNull(capacity), f -> f.like(label, "S%", LikeMode.EXACT),
                    f -> f.gt(number(TableField.<Port, Node>join(port, "next", INNER), "code"), 0),
                    f -> f.gt(number(TableField.<Port, Node>join(port, "onward", INNER), "code"), 0))) {
                assertThat(executor.list(routes(test), Limit.unlimited())).containsExactlyElementsOf(expected);
            }
        }
    }
}
