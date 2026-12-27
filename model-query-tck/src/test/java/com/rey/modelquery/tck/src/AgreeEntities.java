package com.rey.modelquery.tck.src;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.tck.harness.TckDatabase;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.JoinType;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;

/**
 * The entities the read enumeration runs over (R-QA-19). A stop has a next stop, by an association of its own and by
 * one in an embeddable, so that a path of any depth is a chain of rows of one table.
 */
final class AgreeEntities {

    static final TableField<Stop, Stop> ROOT = TableField.root(Stop.class);
    private static final TableField<Stop, Visit> VISITED = TableField.join(ROOT, "visits", JoinType.INNER);
    static final PathReads.Root<Stop> STOP = new PathReads.Root<>(Stop.class, ROOT,
            ColumnField.of(Object.class, ROOT, "id", Long.class).named("id"), VISITED,
            ColumnField.of(Object.class, VISITED, "quantity", Integer.class), () -> AgreeEntities.STOP_PLACES);

    /** The stops' ids, and one that no stop has. */
    static final List<Long> IDS = LongStream.rangeClosed(1, 14).boxed().toList();

    /**
     * {@code id, code, opened, next, mark, near}. By {@code next} as by {@code near}, a path of three steps finds at
     * each step a target, none and a closed one, and some stops are no stop's target.
     */
    private static final Object[][] STOPS = {
        {1L, 1, true, null, 2, 3L}, {2L, 2, true, 3L, 1, null}, {3L, 1, true, 4L, 3, 5L}, {4L, 2, true, 5L, 2, 6L},
        {5L, 3, true, 3L, 1, 7L}, {6L, 2, false, 3L, 2, null}, {7L, 1, true, 6L, 1, 1L}, {8L, 3, true, 12L, 2, 4L},
        {9L, 2, true, 7L, 3, 8L}, {10L, 1, true, 4L, 2, 3L}, {11L, 3, true, 5L, 1, 10L}, {12L, 2, true, 1L, 3, 11L},
        {13L, 1, true, 9L, 1, 2L}};
    /** Two visits to a stop would repeat it, were they joined: {@code id, stop, quantity}. */
    private static final long[][] VISITS = {{1, 1, 6}, {2, 1, 7}, {3, 7, 5}, {4, 3, 1}, {5, 12, 9}, {6, 12, 8},
        {7, 10, 6}, {8, 2, 5}, {9, 4, 9}};

    static final TableField<Post, Post> POSTS = TableField.root(Post.class);
    private static final TableField<Post, Parcel> PARCELS = TableField.join(POSTS, "parcels", JoinType.INNER);
    static final PathReads.Root<Post> POST = new PathReads.Root<>(Post.class, POSTS,
            ColumnField.of(Object.class, POSTS, "id", Long.class).named("id"), PARCELS,
            ColumnField.of(Object.class, PARCELS, "quantity", Integer.class), () -> AgreeEntities.POST_PLACES);

    /**
     * {@code id, code, grade, opened, next, onward}, a depot where there is a grade. A path that treats a step as a
     * depot finds there a depot, a post that is none, no post and a closed one.
     */
    private static final Object[][] DEPOTS = {
        {1L, 1, 2, true, null, 3L}, {2L, 2, null, true, 3L, null}, {3L, 1, 1, true, 4L, 5L}, {4L, 2, 2, true, 5L, 6L},
        {5L, 3, null, true, 3L, null}, {6L, 2, 3, false, 3L, null}, {7L, 1, 1, true, 6L, 1L},
        {8L, 3, null, true, 12L, null}, {9L, 2, 2, true, 7L, 8L}, {10L, 1, null, true, 4L, null},
        {11L, 3, 3, true, 5L, 10L}, {12L, 2, 1, true, 1L, 11L}, {13L, 1, null, true, 9L, null}};

    private static final Map<Long, Place> STOP_PLACES = places(STOPS, row -> new Place((Long) row[0], (Integer) row[1],
            (Boolean) row[2], (Long) row[3], (Integer) row[4], (Long) row[5], null, null));
    private static final Map<Long, Place> POST_PLACES = places(DEPOTS, row -> new Place((Long) row[0], (Integer) row[1],
            (Boolean) row[3], (Long) row[4], null, null, (Integer) row[2], (Long) row[5]));

    private AgreeEntities() {}

    /** A stop or a post as the tests walk it without a query, what it has no column for null. */
    record Place(Long id, Integer code, boolean opened, Long next, Integer mark, Long near, Integer grade,
            Long onward) {}

    private static Map<Long, Place> places(Object[][] rows, Function<Object[], Place> place) {
        return Arrays.stream(rows).map(place).collect(Collectors.toMap(Place::id, Function.identity()));
    }

    /** The stop or post that {@link #opened(TableField, boolean)} finds by {@code id}, null for none. */
    static Place target(PathReads.Root<?> root, Long id, boolean conditioned) {
        Place place = id == null ? null : root.places().get().get(id);
        return place != null && conditioned && !place.opened() ? null : place;
    }

    /** A factory that owns the stops' tables, with their rows. */
    static SessionFactory stops(TckDatabase db) {
        var factory = schema(db, null, Stop.class, Visit.class);
        factory.inTransaction(em -> {
            var stops = new HashMap<Object, Stop>();
            for (Object[] row : STOPS) {
                var stop = new Stop();
                stop.id = (Long) row[0];
                stop.code = (Integer) row[1];
                stop.opened = (Boolean) row[2];
                stop.link = new Link();
                stop.link.mark = (Integer) row[4];
                em.persist(stop);
                stops.put(stop.id, stop);
            }
            for (Object[] row : STOPS) {
                stops.get(row[0]).next = stops.get(row[3]);
                stops.get(row[0]).link.near = stops.get(row[5]);
                stops.get(row[0]).link.detail.other = stops.get(row[3]);
            }
            for (long[] row : VISITS) {
                var visit = new Visit();
                visit.id = row[0];
                visit.stop = stops.get(row[1]);
                visit.quantity = (int) row[2];
                visit.link = new Link();
                visit.link.mark = visit.quantity;
                // The two visits of stop 1 differ. Finding a sibling instead changes the answer.
                visit.link.near = visit.id == 1 ? null : visit.stop;
                em.persist(visit);
            }
        });
        return factory;
    }

    /** A factory that owns the posts' tables, mapped by {@code strategy}, with their rows. */
    static SessionFactory posts(TckDatabase db, InheritanceType strategy) {
        var factory = schema(db, strategy, Post.class, Depot.class, Halt.class, Parcel.class);
        factory.inTransaction(em -> {
            var posts = new HashMap<Object, Post>();
            for (Object[] row : DEPOTS) {
                Post post = row[2] == null ? new Halt() : new Depot();
                post.id = (Long) row[0];
                post.code = (Integer) row[1];
                post.opened = (Boolean) row[3];
                em.persist(post);
                posts.put(post.id, post);
            }
            for (Object[] row : DEPOTS) {
                Post post = posts.get(row[0]);
                post.next = posts.get(row[4]);
                if (post instanceof Depot depot) {
                    depot.grade = (Integer) row[2];
                    depot.onward = posts.get(row[5]);
                }
            }
            for (long[] row : VISITS) {
                var parcel = new Parcel();
                parcel.id = row[0];
                parcel.post = posts.get(row[1]);
                parcel.quantity = (int) row[2];
                em.persist(parcel);
            }
        });
        return factory;
    }

    /** {@code join}, which refuses a closed stop or post when {@code conditioned}. */
    static <P, T> TableField<P, T> opened(TableField<P, T> join, boolean conditioned) {
        return conditioned ? join.as("opened").on((target, cb) -> cb.isTrue(target.get("opened"))) : join;
    }

    /** {@code strategy}, where not null, is the first entity's, by a mapping file. */
    static SessionFactory schema(TckDatabase db, InheritanceType strategy, Class<?>... entities) {
        var configuration = new Configuration();
        for (Class<?> entity : entities) {
            configuration.addAnnotatedClass(entity);
        }
        if (strategy != null) {
            configuration.addInputStream(new ByteArrayInputStream("""
                    <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                        <entity class="%s"><inheritance strategy="%s"/></entity>
                    </entity-mappings>""".formatted(entities[0].getName(), strategy)
                    .getBytes(StandardCharsets.UTF_8)));
        }
        return configuration.setProperty(AvailableSettings.JAKARTA_JDBC_URL, db.jdbcUrl())
                .setProperty(AvailableSettings.JAKARTA_JDBC_USER, db.username())
                .setProperty(AvailableSettings.JAKARTA_JDBC_PASSWORD, db.password())
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop").buildSessionFactory();
    }

    @Entity(name = "AgreeStop")
    @Table(name = "agree_stops")
    static class Stop {
        @Id
        Long id;

        @Column(nullable = false)
        Integer code;

        /** An {@code on(...)} condition refuses a closed stop as a target. */
        @Column(nullable = false)
        Boolean opened;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "next_id")
        Stop next;

        /** {@link #next}'s id, which an entity join finds the next stop by. */
        @Column(name = "next_id", insertable = false, updatable = false)
        Long nextId;

        @Embedded
        Link link;

        @OneToMany(mappedBy = "stop")
        List<Visit> visits = new ArrayList<>();
    }

    @Embeddable
    static class Link {
        @Column(name = "link_mark", nullable = false)
        Integer mark;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "near_id")
        Stop near;

        @Embedded
        Detail detail = new Detail();
    }

    @Embeddable
    static class Detail {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "other_id")
        Stop other;
    }

    @Entity(name = "AgreeVisit")
    @Table(name = "agree_visits")
    static class Visit {
        @Id
        Long id;

        @Column(nullable = false)
        Integer quantity;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "stop_id")
        Stop stop;

        @Embedded
        Link link;
    }

    @Entity(name = "AgreePost")
    @Table(name = "agree_posts")
    abstract static class Post {
        @Id
        Long id;

        @Column(nullable = false)
        Integer code;

        @Column(nullable = false)
        Boolean opened;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "next_id")
        Post next;

        @OneToMany(mappedBy = "post")
        List<Parcel> parcels = new ArrayList<>();
    }

    @Entity(name = "AgreeDepot")
    static class Depot extends Post {
        Integer grade;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "onward_id")
        Post onward;
    }

    @Entity(name = "AgreeHalt")
    static class Halt extends Post {}

    @Entity(name = "AgreeParcel")
    @Table(name = "agree_parcels")
    static class Parcel {
        @Id
        Long id;

        @Column(nullable = false)
        Integer quantity;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "post_id")
        Post post;
    }
}
