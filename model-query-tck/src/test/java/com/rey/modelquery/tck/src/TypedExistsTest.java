package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.fch.OrderLines;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.src.AgreeEntities.Depot;
import com.rey.modelquery.tck.src.AgreeEntities.Link;
import com.rey.modelquery.tck.src.AgreeEntities.Parcel;
import com.rey.modelquery.tck.src.AgreeEntities.Post;
import com.rey.modelquery.tck.src.AgreeEntities.Stop;
import com.rey.modelquery.tck.src.AgreeEntities.Visit;
import com.rey.modelquery.tck.src.ElementExistsTest.Route;
import com.rey.modelquery.tck.src.ElementExistsTest.Waypoint;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Six paths, each at two depths, two join types, with and without on, under or, not and notExists. */
class TypedExistsTest {

    private enum TestOf { OR, NOT, NOT_EXISTS }

    private record Shape(int depth, JoinType type, boolean conditioned, TestOf test) {
        <P, T> TableField<P, T> target(TableField<?, P> parent, String attribute, long excluded) {
            var join = TableField.<P, T>join(parent, attribute, type);
            return conditioned ? join.as("other").on((t, cb) -> cb.notEqual(t.get("id"), excluded)) : join;
        }

        <M> UnaryOperator<Filters<M>> repeat(TableField<?, ?> first, TableField<?, ?> repeated,
                UnaryOperator<Filters<M>> leaf) {
            UnaryOperator<Filters<M>> inner = depth == 2 ? i -> i.exists(repeated, leaf)
                    : i -> i.exists(repeated, k -> k.exists(repeated, leaf));
            return test == TestOf.NOT_EXISTS ? f -> f.notExists(first, inner) : f -> f.exists(first, inner);
        }

        <M> UnaryOperator<Filters<M>> filter(TableField<?, ?> first, TableField<?, ?> repeated,
                ColumnField<M, ?, ?> value, ColumnField<M, ?, Integer> flag, int alternative) {
            return repeat(first, repeated, switch (test) {
                case OR -> f -> f.or(a -> a.isNull(value), b -> b.eq(flag, alternative));
                case NOT -> f -> f.not(a -> a.isNotNull(value));
                case NOT_EXISTS -> f -> f.isNotNull(value);
            });
        }

        /** Testing this same row again needs only one scan in the reference query. */
        String sql(String scan, String key, String excluded, String alternative) {
            String missing = key + " is null" + (conditioned ? " or " + excluded : "");
            return switch (test) {
                case OR -> scan + "(" + missing + " or " + alternative + "))";
                case NOT -> scan + "(" + missing + "))";
                case NOT_EXISTS -> "not " + scan + "not (" + missing + "))";
            };
        }
    }

    private static List<Shape> shapes() {
        var shapes = new ArrayList<Shape>();
        for (int depth : List.of(2, 3)) {
            for (var type : List.of(INNER, LEFT)) {
                for (boolean conditioned : List.of(false, true)) {
                    for (var test : TestOf.values()) {
                        shapes.add(new Shape(depth, type, conditioned, test));
                    }
                }
            }
        }
        return shapes;
    }

    private static final TableField<Stop, Visit> VISITS = TableField.join(AgreeEntities.ROOT, "visits", INNER);
    private static final String VISITED = "exists (select 1 from agree_visits v where v.stop_id = s.id and ";

    @ParameterizedTest
    @MethodSource("shapes")
    void ac_flt_58_repeated_entity(Shape shape) throws SQLException {
        var db = TckDatabases.get(TckTarget.h2());
        var stop = TableField.<Visit, Stop>join(VISITS, "stop", INNER);
        TableField<Stop, Stop> target = shape.target(stop, "next", 4);
        var code = ColumnField.of(Object.class, target, "code", Integer.class);
        var own = ColumnField.of(Object.class, stop, "code", Integer.class);
        try (var factory = AgreeEntities.stops(db); var session = factory.openSession()) {
            assertThat(ExistsReads.check(db, session, Stop.class, "agree_stops",
                    shape.filter(shape.depth == 2 ? stop : VISITS, stop, code, own, 2),
                    shape.sql(VISITED, "s.next_id", "s.next_id = 4", "s.code = 2"))).isNotEmpty();
        }
    }

    @ParameterizedTest
    @MethodSource("shapes")
    void ac_flt_58_below_an_embeddable(Shape shape) throws SQLException {
        var db = TckDatabases.get(TckTarget.h2());
        var link = TableField.<Visit, Link>join(VISITS, "link", INNER);
        TableField<Link, Stop> near = shape.target(link, "near", 1);
        var value = ColumnField.of(Object.class, near, "code", Integer.class);
        try (var factory = AgreeEntities.stops(db); var session = factory.openSession()) {
            assertThat(ExistsReads.check(db, session, Stop.class, "agree_stops",
                    shape.filter(VISITS, VISITS, value, AgreeEntities.STOP.quantity(), 9),
                    shape.sql(VISITED, "v.near_id", "v.near_id = 1", "v.quantity = 9"))).isNotEmpty();
        }
    }

    @ParameterizedTest
    @MethodSource("shapes")
    void ac_flt_58_repeated_element(Shape shape) throws SQLException {
        var db = TckDatabases.get(TckTarget.h2());
        var legs = ElementExistsTest.LEGS;
        var destination = shape.<ElementExistsTest.Leg, Waypoint>target(legs, "destination", 1);
        var name = ColumnField.of(Object.class, destination, "name", String.class);
        var distance = ColumnField.of(Object.class, legs, "distance", Integer.class);
        try (var factory = ElementExistsTest.routes(db); var session = factory.openSession()) {
            assertThat(ExistsReads.check(db, session, Route.class, "mq_route",
                    shape.filter(legs, legs, name, distance, 2),
                    shape.sql(ElementExistsTest.SCAN, "l.destination_id", "l.destination_id = 1", "l.distance = 2")))
                    .isNotEmpty();
        }
    }

    @ParameterizedTest
    @MethodSource("shapes")
    void ac_flt_58_through_child(Shape shape) throws SQLException {
        var items = ThroughExistsTest.ITEMS;
        var order = TableField.<OrderItemEntity, OrderEntity>join(items, "order", shape.type);
        if (shape.conditioned) {
            order = order.as("unpaid").on((t, cb) -> cb.notEqual(t.get("status"), "PAID"));
        }
        var status = ColumnField.of(OrderLines.class, order, "status", String.class);
        var quantity = ColumnField.of(OrderLines.class, items, "quantity", Integer.class);
        var db = TckDatabases.get(TckTarget.h2());
        var where = shape.filter(items, items, status, quantity, 2);
        var rows = ThroughExistsTest.check(db, where,
                shape.sql(ThroughExistsTest.SCAN, "o.status", "o.status = 'PAID'", "i.quantity = 2"));
        if (!shape.conditioned && shape.test != TestOf.OR) {
            // Every item has an order with a status. Test the same shape on a nullable column too.
            assertThat(rows).isEmpty();
            var referrer = ColumnField.of(OrderLines.class, order, "referrerId", Long.class);
            rows = ThroughExistsTest.check(db, shape.filter(items, items, referrer, quantity, 2),
                    shape.sql(ThroughExistsTest.SCAN, "o.referrer_id", "", "i.quantity = 2"));
        }
        assertThat(rows).isNotEmpty();
    }

    @ParameterizedTest
    @MethodSource("shapes")
    void ac_flt_58_a_treat_refuses_a_null_test(Shape shape) {
        refusedTreat(shape, false);
    }

    @ParameterizedTest
    @MethodSource("shapes")
    void ac_flt_58_a_treat_refuses_a_comparison(Shape shape) {
        refusedTreat(shape, true);
    }

    private static void refusedTreat(Shape shape, boolean comparison) {
        var db = TckDatabases.get(TckTarget.h2());
        var parcels = TableField.<Post, Parcel>join(AgreeEntities.POSTS, "parcels", INNER);
        var post = TableField.<Parcel, Post>join(parcels, "post", INNER);
        TableField<Depot, Post> onward = shape.target(post.treat(Depot.class), "onward", 3);
        var code = ColumnField.of(Object.class, onward, "code", Integer.class);
        var own = ColumnField.of(Object.class, post, "code", Integer.class);
        TableField<?, ?> start = shape.depth == 2 ? post : parcels;
        UnaryOperator<Filters<Object>> test = switch (shape.test) {
            case OR -> f -> f.or(k -> k.eq(code, 1), k -> k.eq(own, 2));
            case NOT -> f -> f.not(k -> k.eq(code, 1));
            case NOT_EXISTS -> f -> f.eq(code, 1);
        };
        try (var factory = AgreeEntities.posts(db, InheritanceType.SINGLE_TABLE)) {
            var filter = comparison ? shape.repeat(start, post, test) : shape.filter(start, post, code, own, 2);
            ExistsReads.refused(factory, Post.class, MqCode.MQ4016, () -> ExistsReads.query(Post.class, filter));
        }
    }
}
