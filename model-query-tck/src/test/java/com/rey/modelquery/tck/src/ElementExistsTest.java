package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TableField;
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
import jakarta.persistence.Table;
import jakarta.persistence.criteria.Join;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import org.hibernate.SessionFactory;

/** Joins beside an exists path and below a repeated element (D-429). */
class ElementExistsTest {

    @Entity(name = "RoutePlan")
    @Table(name = "mq_route")
    static class Route {
        @Id
        Long id;

        @ManyToOne
        Waypoint mainStop;

        @Embedded
        Notes notes = new Notes();

        @ElementCollection
        @CollectionTable(name = "mq_leg", joinColumns = @JoinColumn(name = "route_id"))
        List<Leg> legs = new ArrayList<>();

        @ManyToMany
        @JoinTable(name = "mq_route_stops", joinColumns = @JoinColumn(name = "route_id"),
                inverseJoinColumns = @JoinColumn(name = "stop_id"))
        List<Waypoint> stops = new ArrayList<>();
    }

    @Embeddable
    static class Notes {
        Integer rating;
        @ManyToOne
        Waypoint office;
        @ElementCollection
        @CollectionTable(name = "mq_route_tags", joinColumns = @JoinColumn(name = "route_id"))
        List<String> tags = new ArrayList<>();
    }

    @Embeddable
    static class Leg {
        Integer distance;
        @ManyToOne
        Waypoint origin;
        @ManyToOne
        Waypoint destination;
    }

    @Entity(name = "RouteWaypoint")
    @Table(name = "mq_waypoint")
    static class Waypoint {
        @Id
        Long id;
        String name;
        @ManyToOne
        Waypoint onward;
        @ManyToMany(mappedBy = "stops")
        List<Route> routes = new ArrayList<>();
    }

    private static final TableField<Route, Route> ROOT = TableField.root(Route.class);
    private static final TableField<Route, Notes> NOTES = TableField.join(ROOT, "notes", INNER);
    private static final TableField<Route, Waypoint> STOPS = TableField.join(ROOT, "stops", INNER);
    static final TableField<Route, Leg> LEGS = TableField.join(ROOT, "legs", INNER);
    private static final TableField<Leg, Waypoint> ORIGIN = TableField.join(LEGS, "origin", INNER);
    private static final TableField<Leg, Waypoint> DESTINATION = TableField.join(LEGS, "destination", LEFT);
    private static final TableField<Waypoint, Route> ROUTES = TableField.join(ORIGIN, "routes", INNER);
    static final String SCAN = "exists (select 1 from mq_leg l where l.route_id = s.id and ";

    static SessionFactory routes(TckDatabase db) {
        var factory = AgreeEntities.schema(db, null, Route.class, Waypoint.class);
        factory.inTransaction(em -> {
            var first = new Waypoint();
            first.id = 1L;
            first.name = "station";
            var last = new Waypoint();
            last.id = 2L;
            last.name = "park";
            em.persist(last);
            first.onward = last;
            em.persist(first);
            for (long id = 1; id <= 4; id++) {
                var route = new Route();
                route.id = id;
                route.notes.rating = (int) id;
                if (id == 2) {
                    route.notes.office = first;
                    route.notes.tags.add("short");
                }
                if (id < 4) {
                    var leg = new Leg();
                    leg.distance = (int) id;
                    leg.origin = id == 2 ? first : last;
                    leg.destination = id == 1 ? null : id == 2 ? last : first;
                    route.legs.add(leg);
                    route.stops.add(leg.origin);
                }
                em.persist(route);
            }
        });
        return factory;
    }

    private static UnaryOperator<Filters<Object>> missing(TableField<?, Waypoint> stop) {
        var name = ColumnField.of(Object.class, stop, "name", String.class);
        return f -> f.add((ctx, cb) -> cb.isNull(name.path(ctx)));
    }

    private static void refuse(SessionFactory factory, UnaryOperator<Filters<Object>> where) {
        ExistsReads.refused(factory, Route.class, MqCode.MQ1325, () -> ExistsReads.query(Route.class, where));
    }

    @TckTest
    void ac_flt_54_an_optional_sibling_needs_a_typed_filter_or_an_inner_join(TckDatabase db) throws SQLException {
        var required = TableField.<Leg, Waypoint>join(LEGS, "destination", INNER);
        var name = ColumnField.of(Object.class, required, "name", String.class);
        var distance = ColumnField.of(Object.class, LEGS, "distance", Integer.class);
        try (var factory = routes(db); var session = factory.openSession()) {
            refuse(factory, f -> f.exists(LEGS, i -> i.exists(ORIGIN, missing(DESTINATION))));
            ExistsReads.check(db, session, Route.class, "mq_route", f -> f.exists(LEGS, i -> i.exists(ORIGIN,
                    k -> k.add((ctx, cb) -> cb.isNotNull(name.path(ctx))))), SCAN + "l.destination_id is not null)");
            ExistsReads.check(db, session, Route.class, "mq_route", f -> f.exists(LEGS, i -> i.exists(ORIGIN,
                    k -> k.add((ctx, cb) -> cb.equal(distance.path(ctx), 1)))), SCAN + "l.distance = 1)");
        }
    }

    @TckTest
    void ac_flt_55_a_repeated_element_cannot_lift_a_plural_join(TckDatabase db) throws SQLException {
        var distance = ColumnField.of(Object.class, LEGS, "distance", Integer.class);
        var id = ColumnField.of(Object.class, ROUTES, "id", Long.class);
        try (var factory = routes(db); var session = factory.openSession()) {
            refuse(factory, f -> f.exists(LEGS, i -> i.eq(distance, 1).exists(LEGS, k -> k.eq(id, 3L))));
            ExistsReads.check(db, session, Route.class, "mq_route",
                    f -> f.exists(LEGS, i -> i.eq(distance, 1).exists(ROUTES, k -> k.eq(id, 3L))),
                    SCAN + "l.distance = 1 and exists (select 1 from mq_route_stops m"
                            + " where m.stop_id = l.origin_id and m.route_id = 3))");
            refuse(factory, f -> f.exists(LEGS, i -> i.exists(LEGS, k -> k.exists(ROUTES))));
            refuse(factory, f -> f.exists(LEGS, i -> i.exists(LEGS,
                    k -> k.add((ctx, cb) -> cb.isNotNull(ROUTES.resolve(ctx))))));
        }
    }

    @TckTest
    void ac_flt_56_raw_joins_on_the_correlated_row_are_refused(TckDatabase db) {
        var parent = STOPS.as("withLeg").on((stop, cb) ->
                cb.isNotNull(((Join<?, ?>) stop).getParent().join("legs", LEFT)));
        try (var factory = routes(db)) {
            refuse(factory, f -> f.exists(parent));
            refuse(factory, f -> f.exists(LEGS, i -> i.exists(ORIGIN, k -> k.add((ctx, cb) ->
                    cb.isNull(LEGS.resolve(ctx).join("destination", LEFT).get("name"))))));
        }
    }

    @TckTest
    void ac_flt_56_raw_joins_below_the_path_table_in_a_predicate_and_in_on(TckDatabase db) throws SQLException {
        try (var factory = routes(db); var session = factory.openSession()) {
            for (var type : List.of(LEFT, INNER)) {
                for (boolean missing : List.of(true, false)) {
                    String join = " " + type + " join mq_waypoint n on n.id = w.onward_id";
                    String test = missing ? "n.id is null" : "n.id is not null";
                    var path = STOPS.as("withNext").on((stop, cb) -> {
                        var next = stop.join("onward", type).get("id");
                        return missing ? cb.isNull(next) : cb.isNotNull(next);
                    });
                    var id = ColumnField.of(Object.class, path, "id", Long.class);
                    UnaryOperator<Filters<Object>> read = k -> k.add((ctx, cb) -> {
                        var next = ORIGIN.resolve(ctx).join("onward", type).get("id");
                        return missing ? cb.isNull(next) : cb.isNotNull(next);
                    });
                    for (boolean absent : List.of(false, true)) {
                        String prefix = absent ? "not exists" : "exists";
                        ExistsReads.check(db, session, Route.class, "mq_route", f -> f.exists(LEGS, i ->
                                absent ? i.notExists(ORIGIN, read) : i.exists(ORIGIN, read)),
                                SCAN + prefix + " (select 1 from mq_waypoint w" + join
                                        + " where w.id = l.origin_id and " + test + "))");
                        ExistsReads.check(db, session, Route.class, "mq_route",
                                f -> absent ? f.notExists(path, i -> i.isNotNull(id)) : f.exists(path),
                                prefix + " (select 1 from mq_route_stops m join mq_waypoint w on w.id = m.stop_id"
                                        + join + " where m.route_id = s.id and " + test + ")");
                    }
                }
            }
        }
    }

    @TckTest
    void ac_flt_53_a_left_join_below_a_component_beside_an_entity_join(TckDatabase db) throws SQLException {
        var id = ColumnField.of(Object.class, ROOT, "id", Long.class);
        var copy = EntityJoin.of("copy", Route.class, JoinKind.LEFT, List.of(EntityJoin.on(id, "id")));
        var plural = TableField.<Route, Waypoint>join(copy.root(), "stops", INNER);
        var path = TableField.<Route, Waypoint>join(copy.root(), "mainStop", INNER);
        var office = TableField.<Notes, Waypoint>join(NOTES, "office", LEFT);
        try (var factory = routes(db)) {
            ExistsReads.refused(factory, Route.class, MqCode.MQ1911, () -> ExistsReads.query(Route.class,
                    f -> f.exists(plural, missing(office))).joinEntity(copy));
            factory.inTransaction(em -> em.find(Route.class, 1L).mainStop = em.find(Waypoint.class, 1L));
            try (var session = factory.openSession()) {
                ExistsReads.check(db, session, Route.class, "mq_route", f -> f.exists(path, missing(office)),
                        "s.mainStop_id is not null and s.office_id is null", builder -> builder.joinEntity(copy));
            }
        }
    }

    @TckTest
    void ac_col_78_a_condition_on_a_component_cannot_be_lost_in_either_term_order(TckDatabase db) {
        var guarded = NOTES.as("rated").on((notes, cb) -> cb.equal(notes.get("rating"), 2));
        var rating = ColumnField.of(Object.class, guarded, "rating", Integer.class);
        var id = ColumnField.of(Object.class, ROOT, "id", Long.class);
        try (var factory = routes(db)) {
            ExistsReads.refused(factory, Route.class, MqCode.MQ1108, () -> ExistsReads.query(Route.class,
                    f -> f.eq(rating, 2).or(i -> i.eq(rating, 2), i -> i.eq(id, 1L))));
            ExistsReads.refused(factory, Route.class, MqCode.MQ1108, () -> ExistsReads.query(Route.class,
                    f -> f.or(i -> i.eq(rating, 2), i -> i.eq(id, 1L)).eq(rating, 2)));
        }
    }

    @TckTest
    void ac_flt_54_an_element_earlier_on_the_route_prevents_a_lookup(TckDatabase db) throws SQLException {
        var next = TableField.<Waypoint, Waypoint>join(ORIGIN, "onward", LEFT);
        var other = next.as("other").on((target, cb) -> cb.notEqual(target.get("id"), 2L));
        var id = ColumnField.of(Object.class, ROUTES, "id", Long.class);
        try (var factory = routes(db)) {
            var name = ColumnField.of(Object.class, next, "name", String.class);
            refuse(factory, f -> f.exists(LEGS, i -> i.exists(ORIGIN, k -> k.exists(ROUTES,
                    j -> j.add((ctx, cb) -> cb.isNotNull(name.path(ctx)))))));
            ExistsReads.refused(factory, Route.class, MqCode.MQ1325, () -> ExistsReads.query(Route.class,
                    f -> f.exists(LEGS, i -> i.exists(ORIGIN, k -> k.exists(ROUTES, missing(next))))));
            ExistsReads.refused(factory, Route.class, MqCode.MQ1325, () -> ExistsReads.query(Route.class,
                    f -> f.exists(LEGS, i -> i.exists(ORIGIN, k -> k.exists(ROUTES,
                            j -> j.or(b -> b.eq(id, 99L), missing(other)))))));
        }
    }

    @TckTest
    void ac_flt_53_a_many_to_many_and_a_collection_below_a_component(TckDatabase db) throws SQLException {
        var owners = TableField.<Waypoint, Route>join(STOPS, "routes", INNER);
        var next = TableField.<Waypoint, Waypoint>join(STOPS, "onward", LEFT);
        var tags = TableField.<Notes, String>join(NOTES, "tags", LEFT);
        var tag = ColumnField.element(Object.class, tags, String.class);
        String stops = "exists (select 1 from mq_route_stops m where m.route_id = s.id)";
        try (var factory = routes(db); var session = factory.openSession()) {
            String missingOnward = "exists (select 1 from mq_route_stops m join mq_waypoint w on w.id = m.stop_id"
                    + " where m.route_id = s.id and w.onward_id is null)";
            ExistsReads.check(db, session, Route.class, "mq_route",
                    f -> f.exists(STOPS, i -> i.exists(owners, missing(next))), missingOnward);
            var onward = ColumnField.of(Object.class, next, "name", String.class);
            ExistsReads.check(db, session, Route.class, "mq_route",
                    f -> f.exists(STOPS, i -> i.isNull(onward).exists(owners)), missingOnward);
            ExistsReads.check(db, session, Route.class, "mq_route",
                    f -> f.exists(STOPS, i -> i.add((ctx, cb) -> cb.isNull(tag.path(ctx)))),
                    stops + " and not exists (select 1 from mq_route_tags t where t.route_id = s.id)");
            ExistsReads.check(db, session, Route.class, "mq_route",
                    f -> f.exists(LEGS, i -> i.add((ctx, cb) -> cb.isNull(ROOT.resolve(ctx)
                            .join("notes", INNER).join("office", LEFT).get("name")))),
                    SCAN + "s.office_id is null)");
        }
    }
}
