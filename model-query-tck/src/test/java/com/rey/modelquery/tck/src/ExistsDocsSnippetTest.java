package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.ListJoin;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import org.hibernate.SessionFactory;

/** The four orders in filters.md, including the same customer at two positions. */
class ExistsDocsSnippetTest {
    @Entity(name = "ExampleOrder")
    @Table(name = "mq_explain_orders")
    static class Order {
        @Id Long id;
        @ManyToOne Customer customer;
        @Embedded Address address = new Address();

        @ElementCollection
        @CollectionTable(name = "mq_explain_lines", joinColumns = @JoinColumn(name = "order_id"))
        List<OrderLine> lines = new ArrayList<>();

        @ManyToMany
        @JoinTable(name = "mq_explain_reviewers", joinColumns = @JoinColumn(name = "order_id"),
                inverseJoinColumns = @JoinColumn(name = "customer_id"))
        @OrderColumn(name = "position_no")
        List<Customer> reviewers = new ArrayList<>();
    }

    @Embeddable
    static class OrderLine {
        @ManyToOne Customer seller;
        @ManyToOne Customer buyer;
    }

    @Embeddable
    static class Address {
        String city;
        String country;
    }

    @Entity(name = "ExampleCustomer")
    @Table(name = "mq_explain_customers")
    static class Customer {
        @Id Long id;
        String name;
        @ManyToOne Customer sponsor;
        @OneToMany(mappedBy = "sponsor") List<Customer> referrals;
    }

    private static SessionFactory orders(TckDatabase db) {
        var factory = AgreeEntities.schema(db, null, Order.class, Customer.class);
        factory.inTransaction(em -> {
            var first = new Customer();
            first.id = 1L;
            first.name = "first";
            em.persist(first);
            var second = new Customer();
            second.id = 2L;
            second.sponsor = first;
            second.name = "second";
            em.persist(second);
            var third = new Customer();
            third.id = 3L;
            third.name = "third";
            em.persist(third);
            for (long id = 1; id <= 4; id++) {
                var order = new Order();
                order.id = id;
                order.address.city = id == 3 ? "Nice" : "Paris";
                order.address.country = id == 2 ? "US" : "FR";
                if (id != 4) {
                    var line = new OrderLine();
                    line.seller = id == 2 ? third : first;
                    line.buyer = id == 2 ? null : id == 1 ? second : third;
                    order.lines.add(line);
                    order.customer = line.buyer;
                    order.reviewers.add(id == 3 ? third : second);
                    if (id == 1) {
                        order.reviewers.add(second);
                    }
                }
                em.persist(order);
            }
        });
        return factory;
    }

    private static final TableField<Order, Order> orders = TableField.root(Order.class);
    private static final TableField<Order, OrderLine> lines = TableField.join(orders, "lines", INNER);
    private static final TableField<OrderLine, Customer> seller = TableField.join(lines, "seller", INNER);

    private static void fails(SessionFactory factory, UnaryOperator<Filters<Object>> filter, MqCode code,
            String message) {
        ExistsReads.refused(factory, Order.class, code, () -> ExistsReads.query(Order.class, filter));
        try (var session = factory.openSession()) {
            var executor = ModelQueryExecutor.create(session, Order.class, ModelQueryConfig.defaults());
            assertThatThrownBy(() -> executor.list(ExistsReads.query(Order.class, filter).build(), Limit.unlimited()))
                    .isInstanceOfSatisfying(ModelQueryException.class, e -> assertThat(e.code()).isEqualTo(code))
                    .hasMessage(code + ": " + message);
        }
    }

    private static final String LINE = "exists (select 1 from mq_explain_lines l where l.order_id = s.id and ";

    @TckTest
    void ac_err_02_optional_buyer(TckDatabase db) throws SQLException {
        var buyer = TableField.<OrderLine, Customer>join(lines, "buyer", LEFT).as("purchaser");
        UnaryOperator<Filters<Object>> missing = f -> f.exists(lines, i -> i.exists(seller,
                j -> j.add((ctx, cb) -> cb.isNull(buyer.resolve(ctx)))));
        UnaryOperator<Filters<Object>> absent = f -> f.exists(lines, i -> i.exists(seller,
                j -> j.add((ctx, cb) -> cb.isNull(lines.resolve(ctx).get("buyer")))));
        var required = TableField.<OrderLine, Customer>join(lines, "buyer", INNER);
        UnaryOperator<Filters<Object>> present = f -> f.exists(lines, i -> i.exists(seller,
                j -> j.add((ctx, cb) -> cb.isNotNull(required.resolve(ctx)))));
        UnaryOperator<Filters<Object>> negated = f -> f.exists(lines, i -> i.exists(seller,
                j -> j.not(n -> n.add((ctx, cb) -> cb.isNotNull(required.resolve(ctx))))));
        try (var factory = orders(db); var session = factory.openSession()) {
            assertThat(ExistsReads.check(db, session, Order.class, "mq_explain_orders", absent,
                    LINE + "l.seller_id is not null and l.buyer_id is null)")).containsExactly("2");
            assertThat(ExistsReads.check(db, session, Order.class, "mq_explain_orders", present,
                    LINE + "l.seller_id is not null and l.buyer_id is not null)")).containsExactly("1", "3");
            fails(factory, missing, MqCode.MQ1325,
                    "Order.exists(lines.seller INNER): join 'buyer' (LEFT, alias 'purchaser'). "
                    + "Hibernate would require a match and lose rows without a target. "
                    + "Use INNER for lines.buyer if required, or test the attribute on lines directly.");
            fails(factory, negated, MqCode.MQ1325, "Order.exists(lines.seller INNER): join 'buyer' (INNER). "
                    + "An or/not group made INNER optional (LEFT). Hibernate would lose rows without a target. "
                    + "Test lines.buyer outside the group if required, or test the attribute on lines directly.");
        }
    }

    @TckTest
    void ac_err_02_repeated_line(TckDatabase db) throws SQLException {
        var referrals = TableField.<Customer, Customer>join(seller, "referrals", INNER);
        var referralId = ColumnField.of(Object.class, referrals, "id", Long.class);
        UnaryOperator<Filters<Object>> grouped = f -> f.exists(lines,
                i -> i.exists(lines, j -> j.not(n -> n.isNull(referralId))));
        UnaryOperator<Filters<Object>> positive = f -> f.exists(lines,
                i -> i.exists(lines, j -> j.isNotNull(referralId)));
        UnaryOperator<Filters<Object>> referred = f -> f.exists(lines,
                i -> i.exists(referrals, j -> j.isNotNull(referralId)));
        UnaryOperator<Filters<Object>> repeated = f -> f.exists(lines,
                i -> i.notExists(lines, j -> j.isNotNull(referralId)));
        UnaryOperator<Filters<Object>> direct = f -> f.exists(lines,
                i -> i.notExists(referrals, j -> j.isNotNull(referralId)));
        try (var factory = orders(db); var session = factory.openSession()) {
            assertThat(ExistsReads.check(db, session, Order.class, "mq_explain_orders", direct,
                    LINE + "not exists (select 1 from mq_explain_customers c where c.sponsor_id = l.seller_id))"))
                    .containsExactly("2");
            assertThat(ExistsReads.check(db, session, Order.class, "mq_explain_orders", referred,
                    LINE + "exists (select 1 from mq_explain_customers c where c.sponsor_id = l.seller_id))"))
                    .containsExactly("1", "3");
            fails(factory, grouped, MqCode.MQ1325,
                    "Order.exists(lines INNER): Object.id: join 'referrals' (INNER). "
                    + "An or/not group made INNER optional (LEFT). "
                    + "This would join the collection on the outer query and repeat or lose rows. "
                    + "Drop the repeated test and use exists(lines.seller.referrals, ...) directly.");
            fails(factory, positive, MqCode.MQ1325,
                    "Order.exists(lines INNER): Object.id: join 'referrals' (INNER). "
                    + "This would join the collection on the outer query and repeat or lose rows. "
                    + "Drop the repeated test and use exists(lines.seller.referrals, ...) directly.");
            fails(factory, repeated, MqCode.MQ1325,
                    "Order.notExists(lines INNER): Object.id: join 'referrals' (INNER). "
                    + "This would join the collection on the outer query and repeat or lose rows. "
                    + "Drop the repeated test and use notExists(lines.seller.referrals, ...) directly.");
        }
    }

    @TckTest
    void ac_err_02_criteria_parent(TckDatabase db) throws SQLException {
        var manual = lines.as("unassigned").on((line, cb) -> {
            var client = ((Join<?, ?>) line).getParent().join("customer", LEFT);
            client.alias("client");
            return cb.isNull(client.get("id"));
        });
        UnaryOperator<Filters<Object>> raw = f -> f.exists(manual);
        var customer = TableField.<Order, Customer>join(orders, "customer", LEFT);
        var customerId = ColumnField.of(Object.class, customer, "id", Long.class);
        var sponsor = TableField.<Customer, Customer>join(customer, "sponsor", INNER);
        var alternate = TableField.<Customer, Customer>join(customer, "sponsor", LEFT)
                .as("alternate").on((row, cb) -> cb.notEqual(row.get("id"), 1L));
        UnaryOperator<Filters<Object>> custom = f -> f.exists(customer, i -> i.exists(sponsor,
                j -> j.add((ctx, cb) -> cb.isNull(alternate.resolve(ctx).get("name")))));
        UnaryOperator<Filters<Object>> declared = f -> f.isNull(customerId).exists(lines);
        try (var factory = orders(db); var session = factory.openSession()) {
            assertThat(ExistsReads.check(db, session, Order.class, "mq_explain_orders", declared,
                    "s.customer_id is null and " + LINE + "1=1)")).containsExactly("2");
            assertThat(ExistsReads.check(db, session, Order.class, "mq_explain_orders", custom,
                    "exists (select 1 from mq_explain_customers c join mq_explain_customers p on p.id = c.sponsor_id"
                            + " left join mq_explain_customers a on a.id = c.sponsor_id and a.id <> 1"
                            + " where c.id = s.customer_id and a.name is null)")).containsExactly("1");
            fails(factory, raw, MqCode.MQ1325,
                    "Order.exists(lines INNER, alias 'unassigned'): Criteria join 'customer' "
                    + "(LEFT, alias 'client'). Hibernate can drop its condition or change which rows match. "
                    + "Declare customer with TableField.join and filter it on the parent.");
        }
    }

    @TckTest
    void ac_err_02_side_collection(TckDatabase db) throws SQLException {
        var reviewers = TableField.<Order, Customer>join(orders, "reviewers", INNER);
        var sponsor = TableField.<Customer, Customer>join(reviewers, "sponsor", INNER);
        var referrals = TableField.<Customer, Customer>join(reviewers, "referrals", LEFT);
        var referralId = ColumnField.of(Object.class, referrals, "id", Long.class);
        UnaryOperator<Filters<Object>> side = f -> f.exists(reviewers, i -> i.exists(sponsor,
                j -> j.add((ctx, cb) -> cb.isNull(referrals.resolve(ctx).get("id")))));
        UnaryOperator<Filters<Object>> separate = f -> f.exists(reviewers,
                i -> i.exists(sponsor).notExists(referrals, j -> j.isNotNull(referralId)));
        try (var factory = orders(db); var session = factory.openSession()) {
            assertThat(ExistsReads.check(db, session, Order.class, "mq_explain_orders", separate,
                    "exists (select 1 from mq_explain_reviewers r join mq_explain_customers c on c.id = r.customer_id"
                            + " where r.order_id = s.id and c.sponsor_id is not null and not exists"
                            + " (select 1 from mq_explain_customers x where x.sponsor_id = c.id))"))
                    .containsExactly("1", "2");
            fails(factory, side, MqCode.MQ1325,
                    "Order.exists(reviewers.sponsor INNER): join 'referrals' (LEFT). "
                    + "Joining a collection here could repeat or lose rows. "
                    + "Test membership with exists(reviewers.referrals, ...) or absence with notExists.");
        }
    }

    @TckTest
    void ac_err_02_position(TckDatabase db) throws SQLException {
        var reviewers = TableField.<Order, Customer>join(orders, "reviewers", INNER)
                .as("first").on((row, cb) -> cb.equal(((ListJoin<?, ?>) row).index(), 0));
        var selected = TableField.<Customer, Customer>join(reviewers, "sponsor", LEFT)
                .as("selected").on((row, cb) ->
                        cb.equal(((ListJoin<?, ?>) ((Join<?, ?>) row).getParent()).index(), 0));
        var selectedId = ColumnField.of(Object.class, selected, "id", Long.class);
        UnaryOperator<Filters<Object>> twice = f -> f.exists(reviewers,
                i -> i.exists(reviewers, j -> j.isNull(selectedId)));
        var sponsor = TableField.<Customer, Customer>join(reviewers, "sponsor", LEFT);
        var sponsorId = ColumnField.of(Object.class, sponsor, "id", Long.class);
        UnaryOperator<Filters<Object>> once = f -> f.exists(reviewers, i -> i.isNull(sponsorId));
        try (var factory = orders(db); var session = factory.openSession()) {
            assertThat(ExistsReads.check(db, session, Order.class, "mq_explain_orders", once,
                    "exists (select 1 from mq_explain_reviewers r join mq_explain_customers c on c.id = r.customer_id"
                            + " where r.order_id = s.id and r.position_no = 0 and c.sponsor_id is null)"))
                    .containsExactly("3");
            fails(factory, twice, MqCode.MQ1325, "Order.exists(reviewers INNER, alias 'first'): Object.id: "
                    + "join 'sponsor' (LEFT, alias 'selected'). The same row can be linked twice. "
                    + "on(...) could read the other link's key or position. "
                    + "Move the condition into the filter that tests reviewers.");
        }
    }

    @TckTest
    void ac_err_02_embedded_address(TckDatabase db) throws SQLException {
        var address = TableField.<Order, Address>join(orders, "address", INNER);
        var french = address.as("french").on((a, cb) -> cb.equal(a.get("country"), "FR"));
        var place = ColumnField.of(Object.class, french, "city", String.class);
        UnaryOperator<Filters<Object>> widened = f -> f.not(n -> n.isNull(place));
        UnaryOperator<Filters<Object>> conditioned = f -> f.eq(place, "Paris");
        var city = ColumnField.of(Object.class, address, "city", String.class);
        var country = ColumnField.of(Object.class, address, "country", String.class);
        UnaryOperator<Filters<Object>> populated = f -> f.eq(country, "FR").isNotNull(city);
        UnaryOperator<Filters<Object>> filtered = f -> f.eq(country, "FR").eq(city, "Paris");
        try (var factory = orders(db); var session = factory.openSession()) {
            assertThat(ExistsReads.check(db, session, Order.class, "mq_explain_orders", filtered,
                    "s.country = 'FR' and s.city = 'Paris'")).containsExactly("1", "4");
            assertThat(ExistsReads.check(db, session, Order.class, "mq_explain_orders", populated,
                    "s.country = 'FR' and s.city is not null")).containsExactly("1", "3", "4");
            fails(factory, widened, MqCode.MQ1108, "Object.city: join 'address' (INNER, alias 'french'). "
                    + "An or/not group made INNER optional (LEFT). "
                    + "An embeddable has no table of its own, so Hibernate drops its on(...) condition. "
                    + "Remove on(...) and filter address directly.");
            fails(factory, conditioned, MqCode.MQ1108, "Object.city: join 'address' (INNER, alias 'french'). "
                    + "An embeddable has no table of its own, so Hibernate drops its on(...) condition. "
                    + "Remove on(...) and filter address directly.");
        }
    }
}
