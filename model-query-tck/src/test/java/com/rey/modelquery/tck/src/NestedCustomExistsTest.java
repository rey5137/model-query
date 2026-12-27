package com.rey.modelquery.tck.src;

import static com.rey.modelquery.tck.src.AgreeEntities.STOP;
import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FilterOperator;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.src.AgreeEntities.Depot;
import com.rey.modelquery.tck.src.AgreeEntities.Detail;
import com.rey.modelquery.tck.src.AgreeEntities.Parcel;
import com.rey.modelquery.tck.src.AgreeEntities.Post;
import com.rey.modelquery.tck.src.AgreeEntities.Link;
import com.rey.modelquery.tck.src.AgreeEntities.Stop;
import com.rey.modelquery.tck.src.AgreeEntities.Visit;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.criteria.Join;
import java.sql.SQLException;
import java.util.List;
import java.util.function.UnaryOperator;
import org.hibernate.Session;
import org.hibernate.Version;

/** An inner callback must see this visit, even when its stop has other visits (R-FLT-11). */
class NestedCustomExistsTest {

    private static final TableField<Stop, Visit> VISITS = TableField.join(STOP.table(), "visits", INNER);
    private static final TableField<Visit, Stop> OWNER = TableField.join(VISITS, "stop", INNER);
    private static final TableField<Stop, Visit> BACK = TableField.join(OWNER, "visits", INNER);
    private static final TableField<Visit, Link> LINK = TableField.join(VISITS, "link", INNER);
    private static final String VISITED = "exists (select 1 from agree_visits v where v.stop_id = s.id and ";

    private static ColumnField<Object, Stop, Integer> code(TableField<?, Stop> stop) {
        return ColumnField.of(Object.class, stop, "code", Integer.class);
    }

    private static UnaryOperator<Filters<Object>> missing(ColumnField<Object, Stop, Integer> code) {
        return f -> f.add((ctx, cb) -> cb.isNull(code.path(ctx)));
    }

    private static void check(TckDatabase db, Session session, UnaryOperator<Filters<Object>> where, String sql)
            throws SQLException {
        ExistsReads.check(db, session, Stop.class, "agree_stops", where, sql);
    }

    @TckTest
    void ac_flt_53_a_callback_below_a_component_keeps_missing_targets(TckDatabase db) throws SQLException {
        var link = TableField.<Stop, Link>join(STOP.table(), "link", INNER);
        var detail = TableField.<Link, Detail>join(link, "detail", LEFT);
        var other = code(TableField.<Detail, Stop>join(detail, "other", LEFT));
        var near = TableField.<Link, Stop>join(link, "near", INNER);
        var visits = TableField.<Stop, Visit>join(near, "visits", INNER);
        var alias = code(TableField.<Link, Stop>join(link, "near", LEFT).as("elsewhere")
                .on((target, cb) -> cb.notEqual(target.get("id"), 3L)));
        var open = code(AgreeEntities.opened(TableField.<Link, Stop>join(link, "near", LEFT), true));
        var absent = FilterOperator.<Integer>of("absent", (op, x, y) -> op.cb().isNull(x));
        try (var factory = AgreeEntities.stops(db); var session = factory.openSession()) {
            String ref = VISITED + "s.other_id is null)";
            check(db, session, f -> f.exists(VISITS, missing(other)), ref);
            check(db, session, f -> f.exists(VISITS, missing(open)), VISITED
                    + "not exists (select 1 from agree_stops n where n.id = s.near_id and n.opened = true))");
            var visitNear = code(TableField.<Link, Stop>join(LINK, "near", LEFT));
            check(db, session, f -> f.exists(VISITS, i -> i.op(absent, visitNear, 0)),
                    VISITED + "v.near_id is null)");
            check(db, session, f -> f.exists(visits, missing(alias)),
                    "s.near_id = 3 and exists (select 1 from agree_visits v where v.stop_id = 3)");
        }
    }

    @TckTest
    void ac_flt_53_a_repeated_or_deeper_path_and_a_sub_select_keep_the_visit(TckDatabase db) throws SQLException {
        var backLink = TableField.<Visit, Link>join(BACK, "link", INNER);
        var backNear = code(TableField.<Link, Stop>join(backLink, "near", LEFT));
        var third = TableField.<Stop, Visit>join(TableField.<Visit, Stop>join(BACK, "stop", INNER), "visits", INNER);
        var quantity = ColumnField.of(Object.class, BACK, "quantity", Integer.class);
        var near = code(TableField.<Link, Stop>join(LINK, "near", LEFT));
        try (var factory = AgreeEntities.stops(db); var session = factory.openSession()) {
            for (int q : new int[] {6, 7}) {
                String ref = VISITED + "v.near_id is null and v.quantity = " + q + ")";
                check(db, session, f -> f.exists(VISITS, i -> i.exists(BACK,
                        k -> k.eq(quantity, q).exists(third, missing(backNear)))), ref);
                check(db, session, f -> f.exists(VISITS, i -> i.eq(STOP.quantity(), q).exists(VISITS,
                        k -> k.exists(BACK, missing(near)))), ref);
            }
            String ref = VISITED + "v.near_id is null)";
            check(db, session, f -> f.exists(VISITS, i -> i.exists(BACK,
                    k -> missing(near).apply(k).exists(third, missing(backNear)))), ref);
            check(db, session, f -> f.exists(SubSelect.of(STOP.id()), (s, outer) ->
                    s.compare(STOP.id(), Op.EQ, outer.column(STOP.id())).exists(VISITS,
                            i -> i.exists(BACK, missing(near)))), ref);
        }
    }

    @TckTest
    void ac_flt_53_optional_aliases_under_or_and_beside_the_path(TckDatabase db) throws SQLException {
        var near = TableField.<Link, Stop>join(LINK, "near", INNER);
        var visits = TableField.<Stop, Visit>join(near, "visits", INNER);
        var quantity = ColumnField.of(Object.class, visits, "quantity", Integer.class);
        var backQuantity = ColumnField.of(Object.class, BACK, "quantity", Integer.class);
        var nearby = code(TableField.<Link, Stop>join(LINK, "near", LEFT));
        var alias = code(TableField.<Link, Stop>join(LINK, "near", LEFT).as("nearby")
                .on((target, cb) -> cb.notEqual(target.get("id"), 7L)));
        var other = code(OWNER.as("other").on((target, cb) -> cb.notEqual(target.get("id"), 7L)));
        try (var factory = AgreeEntities.stops(db); var session = factory.openSession()) {
            check(db, session, f -> f.exists(VISITS, i -> i.exists(BACK,
                    k -> k.or(b -> b.eq(backQuantity, 99), j -> j.add((ctx, cb) -> cb.isNotNull(other.path(ctx)))))),
                    VISITED + "(v.quantity = 99 or s.id <> 7))");
            String ref = VISITED + "v.near_id = 7)";
            check(db, session, f -> f.exists(VISITS, i -> i.exists(LINK,
                    k -> k.exists(visits, missing(alias)))), ref);
            check(db, session, f -> f.exists(VISITS, i -> i.exists(LINK,
                    k -> k.exists(visits, j -> j.or(b -> b.eq(quantity, 99), missing(alias))))), ref);
            check(db, session, f -> f.exists(VISITS, i -> i.exists(BACK,
                    k -> k.or(b -> b.gte(backQuantity, 7), missing(other)))),
                    VISITED + "(v.quantity >= 7 or s.id = 7))");
            check(db, session, f -> f.exists(VISITS, i -> i.exists(BACK, k -> missing(nearby).apply(k)
                    .add((ctx, cb) -> cb.isNotNull(other.path(ctx))))), VISITED + "v.near_id is null and s.id <> 7)");
            check(db, session, f -> f.exists(VISITS, i -> i.exists(BACK,
                    k -> k.or(missing(alias), missing(other)))), VISITED + "(v.near_id is null or s.id = 7))");
        }
    }

    @TckTest
    void ac_flt_56_a_later_conflict_has_precedence_over_an_unsafe_join(TckDatabase db) {
        var next = TableField.<Stop, Stop>join(STOP.table(), "next", LEFT).as("candidate");
        var open = code(next.on((row, cb) -> cb.isTrue(row.get("opened"))));
        var closed = code(next.on((row, cb) -> cb.isFalse(row.get("opened"))));
        var raw = TableField.<Stop, Stop>join(STOP.table(), "next", INNER).as("raw")
                .on((row, cb) -> cb.isNotNull(((Join<?, ?>) row).getParent().join("next", LEFT)));
        try (var factory = AgreeEntities.stops(db)) {
            ExistsReads.refused(factory, Stop.class, MqCode.MQ1101, () -> ExistsReads.query(Stop.class,
                    f -> f.exists(raw).isNull(open).isNull(closed)));
        }
    }

    @TckTest
    void ac_col_78_an_inner_component_needs_a_where_for_its_condition(TckDatabase db) {
        var guarded = TableField.<Stop, Link>join(STOP.table(), "link", INNER).as("marked")
                .on((link, cb) -> cb.ge(link.get("mark"), 2));
        var mark = ColumnField.of(Object.class, guarded, "mark", Integer.class);
        var required = TableField.<Link, Stop>join(guarded, "near", INNER);
        var near = code(required);
        var id = ColumnField.of(Object.class, required, "id", Long.class);
        var optional = code(TableField.<Link, Stop>join(guarded, "near", LEFT));
        var nested = TableField.<Stop, Link>join(OWNER, "link", INNER).as("marked")
                .on((link, cb) -> cb.ge(link.get("mark"), 2));
        var target = code(TableField.<Link, Stop>join(nested, "near", INNER));
        try (var factory = AgreeEntities.stops(db)) {
            List<UnaryOperator<Filters<Object>>> cases = List.of(
                    f -> f.isNull(optional),
                    f -> f.isNotNull(near),
                    f -> f.gte(mark, 1),
                    f -> f.add((ctx, cb) -> cb.isNotNull(near.path(ctx))),
                    f -> f.in(STOP.id(), SubSelect.of(STOP.id()).where(w -> w.isNotNull(near))),
                    f -> f.exists(SubSelect.of(STOP.id()), (w, outer) ->
                            w.compare(STOP.id(), Op.EQ, outer.column(id))),
                    f -> f.exists(VISITS, i -> i.exists(OWNER, k -> k.add((ctx, cb) ->
                            cb.isNotNull(target.path(ctx))))));
            for (var where : cases) {
                ExistsReads.refused(factory, Stop.class, MqCode.MQ1108, () -> ExistsReads.query(Stop.class, where));
            }
        }
    }

    @TckTest
    void ac_flt_56_raw_joins_below_parcels_with_a_treated_root(TckDatabase db) throws SQLException {
        var root = AgreeEntities.POSTS;
        var id = ColumnField.of(Object.class, root, "id", Long.class);
        var grade = ColumnField.of(Object.class, root.treat(Depot.class), "grade", Integer.class);
        var parcels = TableField.<Post, Parcel>join(root, "parcels", INNER);
        var next = TableField.<Post, Post>join(root, "next", INNER);
        var others = TableField.<Post, Parcel>join(next, "parcels", INNER);
        for (var strategy : List.of(InheritanceType.SINGLE_TABLE, InheritanceType.JOINED)) {
            String rating = strategy == InheritanceType.JOINED
                    ? "(select d.grade from AgreeDepot d where d.id = s.id)" : "s.grade";
            try (var factory = AgreeEntities.posts(db, strategy); var session = factory.openSession()) {
                for (var type : List.of(LEFT, INNER)) {
                    for (boolean missing : List.of(true, false)) {
                        UnaryOperator<Filters<Object>> post = k -> k.add((ctx, cb) -> {
                            var key = parcels.resolve(ctx).join("post", type).get("id");
                            return missing ? cb.isNull(key) : cb.isNotNull(key);
                        });
                        UnaryOperator<Filters<Object>> onward = k -> k.add((ctx, cb) -> {
                            var key = others.resolve(ctx).join("post", type).join("next", type).get("id");
                            return missing ? cb.isNull(key) : cb.isNotNull(key);
                        });
                        UnaryOperator<Filters<Object>> conditioned = k -> k.add((ctx, cb) -> {
                            var joined = parcels.resolve(ctx).join("post", type);
                            joined.on(cb.gt(joined.get("id"), 3));
                            return missing ? cb.isNull(joined.get("id")) : cb.isNotNull(joined.get("id"));
                        });
                        for (boolean absent : List.of(false, true)) {
                            String from = (absent ? "not exists" : "exists") + " (select 1 from agree_parcels p "
                                    + type + " join agree_posts a on a.id = p.post_id";
                            String test = missing ? " is null)" : " is not null)";
                            String direct = from + " where p.post_id = s.id and a.id" + test;
                            UnaryOperator<Filters<Object>> read = f ->
                                    absent ? f.notExists(parcels, post) : f.exists(parcels, post);
                            ExistsReads.check(db, session, Post.class, "agree_posts", read, direct,
                                    q -> q.select(SelectSet.of(id, grade)));
                            ExistsReads.check(db, session, Post.class, "agree_posts",
                                    f -> read.apply(f.gte(grade, 2)), rating + " >= 2 and " + direct);
                            ExistsReads.check(db, session, Post.class, "agree_posts",
                                    f -> f.or(read, g -> g.eq(id, 5L)), direct + " or s.id = 5",
                                    q -> q.select(SelectSet.of(id, grade)));
                            ExistsReads.check(db, session, Post.class, "agree_posts",
                                    f -> absent ? f.notExists(others, onward) : f.exists(others, onward),
                                    from + " " + type + " join agree_posts n on n.id = a.next_id"
                                            + " where p.post_id = s.next_id and n.id" + test,
                                    q -> q.select(SelectSet.of(id, grade)));
                            ExistsReads.check(db, session, Post.class, "agree_posts",
                                    f -> absent ? f.notExists(parcels, conditioned) : f.exists(parcels, conditioned),
                                    from + " and a.id > 3 where p.post_id = s.id and a.id" + test,
                                    q -> q.select(SelectSet.of(id, grade)));
                        }
                    }
                }
            }
        }
    }

    @TckTest
    void ac_flt_62_a_sub_select_treats_its_own_root_before_rendering_either_branch(TckDatabase db) throws SQLException {
        var root = AgreeEntities.POSTS;
        var id = ColumnField.of(Object.class, root, "id", Long.class);
        var onward = TableField.<Depot, Post>join(root.treat(Depot.class), "onward", INNER);
        var parcels = TableField.<Post, Parcel>join(root, "parcels", INNER);
        var quantity = ColumnField.of(Object.class, parcels, "quantity", Integer.class);
        UnaryOperator<Filters<Object>> either = f -> f.or(i -> i.exists(onward),
                i -> i.exists(parcels, k -> k.add((ctx, cb) -> cb.gt(quantity.path(ctx), 2))));
        var rows = SubSelect.of(id);
        UnaryOperator<Filters<Object>> present = f -> f.exists(rows, (i, o) ->
                either.apply(i.compare(id, Op.EQ, o.column(id))));
        UnaryOperator<Filters<Object>> absent = f -> f.notExists(rows, (i, o) ->
                either.apply(i.compare(id, Op.EQ, o.column(id))));
        UnaryOperator<Filters<Object>> both = f -> present.apply(f.exists(onward));
        UnaryOperator<Filters<Object>> in = f -> f.in(id, rows.where(either));
        for (var strategy : List.of(InheritanceType.SINGLE_TABLE, InheritanceType.JOINED)) {
            boolean joined = strategy == InheritanceType.JOINED;
            String link = joined ? "(select d.onward_id from AgreeDepot d where d.id = s.id)" : "s.onward_id";
            String sent = link + " is not null or exists (select 1 from agree_parcels p"
                    + " where p.post_id = s.id and p.quantity > 2)";
            try (var factory = AgreeEntities.posts(db, strategy); var session = factory.openSession()) {
                if (joined && Version.getVersionString().startsWith("7.")) {
                    for (var where : List.of(present, absent, both)) {
                        ExistsReads.refused(factory, Post.class, MqCode.MQ4016,
                                () -> ExistsReads.query(Post.class, where));
                    }
                } else {
                    ExistsReads.check(db, session, Post.class, "agree_posts", present, sent);
                    ExistsReads.check(db, session, Post.class, "agree_posts", absent, "not (" + sent + ")");
                    ExistsReads.check(db, session, Post.class, "agree_posts", both, link + " is not null");
                }
                ExistsReads.refused(factory, Post.class, MqCode.MQ4016, () -> ExistsReads.query(Post.class, in));
            }
        }
    }

    @TckTest
    void ac_flt_62_custom_paths_through_a_treated_root_keep_the_correlation(TckDatabase db) throws SQLException {
        var root = AgreeEntities.POSTS;
        var depot = root.treat(Depot.class);
        var onward = TableField.<Depot, Post>join(depot, "onward", INNER);
        var next = TableField.<Post, Post>join(root, "next", LEFT);
        var side = ColumnField.of(Object.class, next, "code", Integer.class);
        var code = ColumnField.of(Object.class, onward, "code", Integer.class);
        UnaryOperator<Filters<Object>> present = f -> f.add((ctx, cb) -> cb.isNotNull(side.path(ctx)));
        for (var strategy : List.of(InheritanceType.SINGLE_TABLE, InheritanceType.JOINED)) {
            String id = strategy == InheritanceType.JOINED
                    ? "(select d.onward_id from AgreeDepot d where d.id = s.id)" : "s.onward_id";
            try (var factory = AgreeEntities.posts(db, strategy); var session = factory.openSession()) {
                ExistsReads.check(db, session, Post.class, "agree_posts",
                        f -> f.exists(onward, i -> i.add((ctx, cb) -> cb.isNull(side.path(ctx)))),
                        id + " is not null and s.next_id is null");
                ExistsReads.check(db, session, Post.class, "agree_posts",
                        f -> f.exists(onward, i -> i.or(k -> k.eq(code, 1), present)),
                        id + " is not null and (s.next_id is not null or " + id
                                + " in (select id from agree_posts where code = 1))");
                ExistsReads.check(db, session, Post.class, "agree_posts",
                        f -> f.notExists(onward, present), "not (" + id + " is not null and s.next_id is not null)");
                var parcels = TableField.<Post, Parcel>join(root, "parcels", INNER);
                UnaryOperator<Filters<Object>> shipped = f -> f.exists(parcels,
                        k -> k.add((ctx, cb) -> cb.isNotNull(parcels.resolve(ctx).get("id"))));
                UnaryOperator<Filters<Object>> forwarded = f -> f.exists(onward);
                String either = id + " is not null or exists (select 1 from agree_parcels p where p.post_id = s.id)";
                String both = id + " is not null and exists (select 1 from agree_parcels p where p.post_id = s.id)";
                ExistsReads.check(db, session, Post.class, "agree_posts", f -> shipped.apply(forwarded.apply(f)), both);
                ExistsReads.check(db, session, Post.class, "agree_posts", f -> forwarded.apply(shipped.apply(f)), both);
                UnaryOperator<Filters<Object>> forward = f -> f.or(forwarded, shipped);
                if (strategy == InheritanceType.JOINED && Version.getVersionString().startsWith("7.")) {
                    ExistsReads.refused(factory, Post.class, MqCode.MQ4016,
                            () -> ExistsReads.query(Post.class, forward));
                } else {
                    ExistsReads.check(db, session, Post.class, "agree_posts", forward, either);
                }
                UnaryOperator<Filters<Object>> reverse = f -> f.or(shipped, forwarded);
                if (strategy == InheritanceType.JOINED) {
                    // The preflight already refuses this order with the original correlation.
                    ExistsReads.refused(factory, Post.class, MqCode.MQ4016,
                            () -> ExistsReads.query(Post.class, reverse));
                } else {
                    ExistsReads.check(db, session, Post.class, "agree_posts", reverse, either);
                }
                var grade = ColumnField.of(Object.class, depot, "grade", Integer.class);
                String sent = "exists (select 1 from agree_parcels p where p.post_id = s.id)";
                ExistsReads.check(db, session, Post.class, "agree_posts", shipped, sent,
                        q -> q.orderBy(ColumnField.of(Object.class, root, "id", Long.class).asc(),
                                grade.asc().nullsLast()));
                ExistsReads.check(db, session, Post.class, "agree_posts", shipped, sent,
                        q -> q.select(SelectSet.of(ColumnField.of(Object.class, root, "id", Long.class), grade)));
            }
        }
    }

    @TckTest
    void ac_flt_53_a_join_filter_still_blanks_the_outer_target(TckDatabase db) throws SQLException {
        var next = TableField.<Stop, Stop>join(STOP.table(), "next", LEFT);
        var target = code(next);
        try (var factory = AgreeEntities.stops(db); var session = factory.openSession()) {
            ExistsReads.check(db, session, Stop.class, "agree_stops",
                    f -> f.isNotNull(target).exists(VISITS, i -> i.exists(OWNER, k -> k.add((ctx, cb) ->
                            cb.isNotNull(OWNER.resolve(ctx).get("code"))))),
                    VISITED + "s.next_id in (select id from agree_stops where code = 1))",
                    builder -> builder.joinFilter(next, f -> f.eq(target, 1)));
        }
    }
}
