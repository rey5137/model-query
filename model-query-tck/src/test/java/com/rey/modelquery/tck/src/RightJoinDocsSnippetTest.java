package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.UnaryOperator;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;

/** The three RIGHT join examples in filters.md, including unmatched customers. */
class RightJoinDocsSnippetTest {
    @Entity(name = "RightOrder")
    @Table(name = "mq_right_orders")
    static class Order {
        @Id Long id;
        String reference;
        @ManyToOne Customer customer;
        @ElementCollection
        @CollectionTable(name = "mq_right_lines", joinColumns = @JoinColumn(name = "order_id"))
        List<Line> lines = new ArrayList<>();
    }

    @Embeddable
    static class Line {
        Integer quantity;
    }

    @Entity(name = "RightCustomer")
    @Inheritance(strategy = InheritanceType.JOINED)
    @Table(name = "mq_right_customers")
    static class Customer {
        @Id Long id;
        String name;
        @ManyToOne Customer sponsor;
    }

    @Entity(name = "RightMember")
    @Table(name = "mq_right_members")
    static class Member extends Customer {
        Integer points;
    }

    private static final TableField<Order, Order> orders = TableField.root(Order.class);
    private static final ColumnField<Object, Order, Long> id = ColumnField.of(Object.class, orders, "id", Long.class);
    private static final TableField<Order, Line> lines = TableField.join(orders, "lines", LEFT);
    private static final ColumnField<Object, Line, Integer> quantity = ColumnField.of(Object.class, lines,
            "quantity", Integer.class);

    private static void seed(Session s) {
        var member = new Member();
        member.id = 20L;
        member.name = "Bo";
        member.points = 7;
        s.persist(member);
        var first = new Customer();
        first.id = 10L;
        first.name = "Ana";
        first.sponsor = member;
        s.persist(first);
        var last = new Customer();
        last.id = 30L;
        last.name = "Cam";
        s.persist(last);
        for (long key = 1; key <= 3; key++) {
            var order = new Order();
            order.id = key;
            order.reference = "A" + key;
            order.customer = key == 1 ? first : key == 3 ? member : null;
            if (key != 3) {
                var line = new Line();
                line.quantity = 6;
                order.lines.add(line);
            }
            s.persist(order);
        }
    }

    private static ModelQuery<Order, Long, Object> rows(ColumnField<Object, ?, ?> column,
            UnaryOperator<Filters<Object>> filter) {
        return ModelQuery.<Order, Object>builder(orders, r -> Arrays.asList(r.get(id), r.get(column)).toString())
                .select(SelectSet.of(id, column)).primaryKey(PrimaryKey.of(id)).where(filter).build();
    }

    @Test
    void ac_flt_63_a_missing_line_and_a_null_quantity_are_distinct() {
        try (var factory = AgreeEntities.schema(TckDatabases.get(TckTarget.h2()), null,
                Order.class, Customer.class, Member.class)) {
            factory.inTransaction(s -> {
                seed(s);
                s.flush();
                s.createNativeMutationQuery("insert into mq_right_lines(order_id,quantity) values (1,null)")
                        .executeUpdate();
            });
            try (var s = factory.openSession()) {
                var customer = TableField.<Order, Customer>join(orders, "customer", RIGHT);
                var name = ColumnField.of(Object.class, customer, "name", String.class);
                var missing = rows(name, f -> f.not(i -> i.exists(lines)));
                var either = rows(name, f -> f.or(a -> a.not(i -> i.exists(lines)),
                        b -> b.exists(lines, i -> i.isNull(quantity))));
                String from = "select o.id,c.name from mq_right_orders o right join mq_right_customers c "
                        + "on o.customer_id=c.id left join mq_right_lines l on l.order_id=o.id where ";
                check(s, MqCode.MQ1326, rows(name, f -> f.isNull(quantity)), either,
                        from + "l.quantity is null", "[1, Ana]", "[3, Bo]", "[null, Cam]");
                check(s, MqCode.MQ1326, rows(name, f -> f.isNull(quantity).not(i -> i.exists(lines))), missing,
                        from + "l.order_id is null", "[3, Bo]", "[null, Cam]");
            }
        }
    }

    private static ModelQuery<Order, Long, Object> collection(boolean explicit) {
        var customer = TableField.<Order, Customer>join(orders, "customer", RIGHT);
        var name = ColumnField.of(Object.class, customer, "name", String.class);
        return rows(name, f -> f.or(a -> a.eq(name, "Cam"), b -> explicit
                ? b.exists(lines, i -> i.gte(quantity, 5)) : b.gte(quantity, 5)));
    }

    private static ModelQuery<Order, Long, Object> sponsor(JoinType type) {
        var customer = TableField.<Order, Customer>join(orders, "customer", INNER);
        var sponsor = TableField.<Customer, Customer>join(customer, "sponsor", type);
        var name = ColumnField.of(Object.class, sponsor, "name", String.class);
        var other = ColumnField.of(String.class, TableField.root(Customer.class), "name", String.class);
        var reference = ColumnField.of(Object.class, orders, "reference", String.class);
        return rows(reference, f -> f.or(a -> a.eq(name, "Bo"), b -> b.eq(id, 3L))
                .exists(SubSelect.of(other), (i, outer) -> i.compare(other, Op.EQ, outer.column(name))));
    }

    private static ModelQuery<Order, Long, Object> members(JoinType type) {
        var member = TableField.<Order, Customer>join(orders, "customer", type).treat(Member.class);
        var points = ColumnField.of(Object.class, member, "points", Integer.class);
        return rows(points, f -> f);
    }

    private static void check(Session s, MqCode code, ModelQuery<Order, Long, Object> failing,
            ModelQuery<Order, Long, Object> rewrite, String sql, String... expected) {
        var x = ModelQueryExecutor.create(s, Order.class, ModelQueryConfig.defaults());
        assertThatThrownBy(() -> x.list(failing, Limit.unlimited())).isInstanceOfSatisfying(ModelQueryException.class,
                e -> assertThat(e.code()).isEqualTo(code));
        assertThat(s.createNativeQuery(sql, Object[].class).getResultList().stream().map(Arrays::toString))
                .containsExactlyInAnyOrder(expected);
        assertThat(x.list(rewrite, Limit.unlimited())).containsExactlyInAnyOrder((Object[]) expected);
    }

    @Test
    void ac_err_03_the_right_join_examples_return_the_stated_rows() {
        try (var factory = AgreeEntities.schema(TckDatabases.get(TckTarget.h2()), null,
                Order.class, Customer.class, Member.class)) {
            factory.inTransaction(RightJoinDocsSnippetTest::seed);
            try (var s = factory.openSession()) {
                check(s, MqCode.MQ1326, collection(false), collection(true),
                        "select o.id,c.name from mq_right_orders o right join mq_right_customers c "
                                + "on o.customer_id=c.id where c.name='Cam' or exists (select 1 from mq_right_lines l "
                                + "where l.order_id=o.id and l.quantity>=5)", "[1, Ana]", "[null, Cam]");
                check(s, MqCode.MQ1326, sponsor(RIGHT), sponsor(LEFT),
                        "select o.id,o.reference from mq_right_orders o join mq_right_customers c "
                                + "on o.customer_id=c.id "
                                + "left join mq_right_customers p on p.id=c.sponsor_id where (p.name='Bo' or o.id=3) "
                                + "and exists (select 1 from mq_right_customers a where a.name=p.name)", "[1, A1]");
                check(s, MqCode.MQ4016, members(RIGHT), members(LEFT),
                        "select o.id,m.points from mq_right_orders o left join mq_right_members m "
                                + "on o.customer_id=m.id",
                        "[1, null]", "[2, null]", "[3, 7]");
            }
        }
    }
}
