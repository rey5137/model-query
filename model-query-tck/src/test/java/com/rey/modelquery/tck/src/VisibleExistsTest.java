package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;
import org.hibernate.Session;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.SQLRestriction;

/** Finding a row again must preserve both association visibility and the complete key (D-429). */
public class VisibleExistsTest {

    @Entity
    @Table(name = "mq_tour")
    public static class Tour {
        @Id
        Long id;
        @ManyToOne
        Guide chosen;
        @ManyToMany
        @JoinTable(name = "mq_tour_guides", joinColumns = @JoinColumn(name = "tour_id"),
                inverseJoinColumns = @JoinColumn(name = "guide_id"))
        List<Guide> guides = new ArrayList<>();
    }

    @Entity
    @Table(name = "mq_guide")
    @FilterDef(name = "activeGuide")
    @Filter(name = "activeGuide", condition = "id <> 1")
    @SQLRestriction("id <> 2")
    public static class Guide {
        @Id
        Long id;
        @ManyToOne
        Badge badge;
    }

    @Entity
    @Table(name = "mq_badge")
    public static class Badge {
        @Id
        Long id;
        String name;
    }

    @QueryModel(root = Tour.class)
    public record TourView(@PrimaryKey Long id, @Child(through = "guides") List<GuideView> guides) {}

    @QueryModel(root = Guide.class)
    public record GuideView(@PrimaryKey Long id) {}

    private static <M> UnaryOperator<Filters<M>> named(Class<M> model, TableField<?, ?> row, boolean custom) {
        var badge = TableField.join(row, "badge", INNER);
        var name = ColumnField.of(model, badge, "name", String.class);
        return f -> f.exists(badge, custom ? i -> i.add((ctx, cb) -> cb.isNotNull(name.path(ctx)))
                : i -> i.isNotNull(name));
    }

    @TckTest
    void ac_flt_59_a_guide_join_keeps_the_visibility_of_the_association(TckDatabase db) throws SQLException {
        try (var factory = AgreeEntities.schema(db, null, Tour.class, Guide.class, Badge.class)) {
            factory.inTransaction(em -> {
                var badge = new Badge();
                badge.id = 1L;
                badge.name = "North";
                em.persist(badge);
                for (long id = 1; id <= 4; id++) {
                    var guide = new Guide();
                    guide.id = id;
                    guide.badge = badge;
                    em.persist(guide);
                    var tour = new Tour();
                    tour.id = id;
                    tour.chosen = guide;
                    tour.guides.add(guide);
                    em.persist(tour);
                }
            });
            for (boolean enabled : List.of(false, true)) {
                try (var session = factory.openSession()) {
                    if (enabled) {
                        session.enableFilter("activeGuide");
                    }
                    for (boolean custom : List.of(false, true)) {
                        for (String path : List.of("guides", "chosen")) {
                            var guide = TableField.join(TableField.root(Tour.class), path, INNER);
                            String link = path.equals("chosen") ? "g.id = s.chosen_id"
                                    : "g.id in (select guide_id from mq_tour_guides where tour_id = s.id)";
                            ExistsReads.check(db, session, Tour.class, "mq_tour",
                                    f -> f.exists(guide, named(Object.class, guide, custom)),
                                    "exists (select 1 from mq_guide g join mq_badge b on g.badge_id = b.id where "
                                            + link + " and g.id <> 2 and b.name is not null)");
                        }
                        through(db, session, custom);
                    }
                }
            }
        }
    }

    private static void through(TckDatabase db, Session session, boolean custom) throws SQLException {
        var query = QTourView.query().orderBy(QTourView.ID.asc()).fetch(FetchPlan.of(QTourView.ALL)
                .child(QTourView.GUIDES, FetchPlan.of(QGuideView.ALL), child -> child
                        .where(named(GuideView.class, QGuideView.ROOT, custom)).orderBy(QGuideView.ID.asc()))).build();
        List<TourView> tours = ModelQueryExecutor.create(session, Tour.class, ModelQueryConfig.defaults())
                .list(query, Limit.unlimited());
        var expected = SourceJoinExecutionTest.rows(db, "select l.tour_id, l.guide_id from mq_tour_guides l"
                + " join mq_guide g on g.id = l.guide_id join mq_badge b on b.id = g.badge_id"
                + " where g.id <> 2 and b.name is not null order by l.tour_id");
        assertThat(tours.stream().flatMap(tour -> tour.guides().stream()
                .map(guide -> SourceJoinExecutionTest.text(tour.id(), guide.id()))))
                .containsExactlyElementsOf(expected);
    }

    @Embeddable
    public static class Position implements Serializable {
        Long aisle;
        Long slot;

        @Override
        public boolean equals(Object other) {
            return other instanceof Position p && Objects.equals(aisle, p.aisle) && Objects.equals(slot, p.slot);
        }

        @Override
        public int hashCode() {
            return Objects.hash(aisle, slot);
        }
    }

    @Entity
    @Table(name = "mq_seat")
    @IdClass(Position.class)
    public static class Seat {
        @Id
        Long aisle;
        @Id
        Long slot;
        @ManyToOne
        Badge badge;
    }

    @Entity
    @Table(name = "mq_locker")
    public static class Locker {
        @EmbeddedId
        Position position;
        @ManyToOne
        Badge badge;
    }

    @Entity
    @Table(name = "mq_ticket")
    public static class Ticket {
        @Id
        Long id;
        @ManyToOne
        Seat seat;
        @ManyToOne
        Locker locker;
    }

    @TckTest
    void ac_flt_59_both_parts_identify_the_row_for_either_key_mapping(TckDatabase db) throws SQLException {
        try (var factory = AgreeEntities.schema(db, null, Ticket.class, Locker.class, Seat.class, Badge.class);
                var session = factory.openSession()) {
            factory.inTransaction(em -> {
                var badge = new Badge();
                badge.id = 1L;
                badge.name = "South";
                em.persist(badge);
                for (long id = 1; id <= 3; id++) {
                    var key = new Position();
                    key.aisle = id == 3 ? 2L : 1L;
                    key.slot = id == 2 ? 2L : 1L;
                    var seat = new Seat();
                    seat.aisle = key.aisle;
                    seat.slot = key.slot;
                    var locker = new Locker();
                    locker.position = key;
                    if (id == 1) {
                        seat.badge = badge;
                        locker.badge = badge;
                    }
                    em.persist(seat);
                    em.persist(locker);
                    var ticket = new Ticket();
                    ticket.id = id;
                    ticket.seat = seat;
                    ticket.locker = locker;
                    em.persist(ticket);
                }
            });
            for (String path : List.of("seat", "locker")) {
                var row = TableField.join(TableField.root(Ticket.class), path, INNER);
                for (boolean custom : List.of(false, true)) {
                    ExistsReads.check(db, session, Ticket.class, "mq_ticket",
                            f -> f.exists(row, named(Object.class, row, custom)),
                            "exists (select 1 from mq_" + path + " m join mq_badge b on m.badge_id = b.id"
                                    + " where m.aisle = s." + path + "_aisle and m.slot = s." + path + "_slot"
                                    + " and b.name is not null)");
                }
            }
        }
    }
}
