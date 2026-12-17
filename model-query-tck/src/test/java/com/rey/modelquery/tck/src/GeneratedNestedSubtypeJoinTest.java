package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.annotations.Aggregate;
import com.rey.modelquery.annotations.AggregateFunction;
import com.rey.modelquery.annotations.Child;
import com.rey.modelquery.annotations.GroupBy;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.JoinSource;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.annotations.Selected;
import com.rey.modelquery.annotations.SourceColumn;
import com.rey.modelquery.annotations.SourceModel;
import com.rey.modelquery.annotations.Subtype;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;

/**
 * A {@code @Subtype} column of a model two levels down, whose model joins a source, left out of the select (a selected
 * {@code typeOf} over a joined node is refused): the subtype adapter composes the nested scope with its name map
 * instead of refusing it (AC-GEN-45, R-GEN-43). Compared with native SQL.
 */
class GeneratedNestedSubtypeJoinTest {

    @Entity(name = "NsPlace")
    @Table(name = "ns_place")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    public static class Place {
        @Id public Long id;
    }

    @Entity(name = "NsCampus")
    public static class Campus extends Place {
        public String dean;
    }

    @Entity(name = "NsHolder")
    @Table(name = "ns_holder")
    public static class Holder {
        @Id public Long id;
        @ManyToOne public Place place;
    }

    @Entity(name = "NsVisit")
    @Table(name = "ns_visit")
    public static class Visit {
        @Id public Long id;
        @ManyToOne public Holder holder;
    }

    @SourceModel(root = Place.class)
    public record PlaceCount(@PrimaryKey @GroupBy Long id,
            @Aggregate(fn = AggregateFunction.COUNT, attribute = "id") Long rows) {}

    @QueryModel(root = Place.class)
    @JoinSource(name = "tally", source = PlaceCount.class, on = @JoinSource.On(column = "id", key = "id"))
    public record Spot(@PrimaryKey Long id, @Subtype Class<? extends Place> kind,
            @SourceColumn(join = "tally", field = "rows") Long rows) {}

    @QueryModel(root = Holder.class)
    public record HolderView(@PrimaryKey Long id, @Join Optional<Spot> place) {}

    @QueryModel(root = Visit.class)
    public record VisitView(@PrimaryKey Long id, @Join Optional<HolderView> holder) {}

    @TckTest
    void ac_qry_18_id_only_skips_the_nested_source_join(TckDatabase db) {
        try (SessionFactory factory = factory(db)) {
            factory.inTransaction(this::seed);
            var fields = SelectSet.of(QVisitView.ID, QVisitView.HOLDER_ID);
            var query = QVisitView.query(QPlaceCount.source().build())
                    .select(SelectSet.of(QVisitView.ID))
                    .afterMap((model, row) -> {
                        var selected = fields.selectedIn(row);
                        assertThat(selected.contains(QVisitView.HOLDER_ID)).isFalse();
                        assertThat(selected.orEmpty(QVisitView.HOLDER_JOIN, () -> {
                            throw new AssertionError("unselected join");
                        })).isEmpty();
                    }).build();
            factory.inSession(em -> {
                var executor = ModelQueryExecutor.create((EntityManager) em, Visit.class, ModelQueryConfig.defaults());
                assertThat(executor.first(query)).isPresent();
            });
        }
    }

    @TckTest
    void ac_qry_18_joined_source_within_a_field_keeps_the_outer_presence_key(TckDatabase db) {
        try (SessionFactory factory = factory(db)) {
            factory.inTransaction(this::seed);
            var holders = new ArrayList<Optional<Long>>();
            var places = new ArrayList<Optional<Long>>();
            var keys = SelectSet.of(QVisitView.HOLDER_ID, QVisitView.HOLDER_PLACE_ID);
            var query = QVisitView.query(QPlaceCount.source().build())
                    .select(SelectSet.of(QVisitView.HOLDER_PLACE_ROWS))
                    .afterMap((visit, row) -> {
                        var selected = keys.selectedIn(row);
                        assertThat(selected).isEqualTo(keys);
                        var holder = selected.orEmpty(QVisitView.HOLDER_JOIN, visit::holder);
                        holders.add(holder.map(HolderView::id));
                        holder.ifPresent(value -> {
                            var scoped = row.scoped(QVisitView.HOLDER_SCOPE);
                            var nested = SelectSet.of(QHolderView.PLACE_ID).selectedIn(scoped);
                            assertThat(nested.contains(QHolderView.PLACE_ID)).isTrue();
                            places.add(nested.orEmpty(QHolderView.PLACE_JOIN, value::place).map(Spot::id));
                        });
                    })
                    .orderBy(QVisitView.ID.asc()).build();
            factory.inSession(em -> ModelQueryExecutor.create((EntityManager) em, Visit.class,
                    ModelQueryConfig.defaults()).list(query, Limit.unlimited()));
            assertThat(holders).containsExactly(Optional.of(10L), Optional.of(11L), Optional.of(12L),
                    Optional.of(13L), Optional.empty());
            assertThat(places).containsExactly(Optional.of(1L), Optional.of(2L), Optional.of(3L), Optional.empty());
        }
    }

    @TckTest
    void ac_gen_45_a_subtype_below_a_nested_model_with_a_source_join_reads_the_registered_rows(TckDatabase db)
            throws SQLException {
        List<VisitView> rows = new ArrayList<>();
        try (SessionFactory factory = factory(db)) {
            factory.inTransaction(this::seed);
            var query = QVisitView.query(QPlaceCount.source().where(f -> f.lte(QPlaceCount.ID, 2L)).build())
                    .select(SelectSet.of(QVisitView.ID, QVisitView.HOLDER_ID, QVisitView.HOLDER_PLACE_ID,
                            QVisitView.HOLDER_PLACE_ROWS))
                    .orderBy(QVisitView.ID.asc()).build();
            factory.inSession(em -> rows.addAll(ModelQueryExecutor.create((EntityManager) em, Visit.class,
                    ModelQueryConfig.defaults()).list(query, Limit.unlimited())));

            assertThat(rows.stream().map(GeneratedNestedSubtypeJoinTest::text))
                    .containsExactlyElementsOf(SourceJoinExecutionTest.rows(db, """
                            select v.id, h.id, p.id, t.n from ns_visit v
                            left join ns_holder h on h.id = v.holder_id
                            left join ns_place p on p.id = h.place_id
                            left join (select id, count(id) n from ns_place where id <= 2 group by id) t
                                on t.id = p.id
                            order by v.id"""));
        }
        // A place, a campus with a source row, a campus without one, a holder with no place and a visit with no
        // holder. The subtype column stays unselected: typeOf over a joined node is MQ4016 (R-COL-36), so the adapter
        // is built and the scope composed on every row, and the column reads null.
        assertThat(rows).hasSize(5).allSatisfy(visit -> assertThat(visit.holder().flatMap(HolderView::place)
                .map(Spot::kind)).isNotPresent());
        assertThat(rows.get(1).holder().orElseThrow().place().orElseThrow().rows()).isEqualTo(1L);
        assertThat(rows.get(2).holder().orElseThrow().place().orElseThrow().rows()).isNull();
        assertThat(rows.get(3).holder().orElseThrow().place()).isEmpty();
        assertThat(rows.get(4).holder()).isEmpty();
    }

    @QueryModel(root = Holder.class)
    public record HolderKey(@PrimaryKey Long id) {}

    @QueryModel(root = Place.class)
    public record LoadedPlace(@PrimaryKey Long id, @Subtype Class<? extends Place> kind,
            @Child(foreignKey = "place.id") List<HolderKey> holders,
            @Selected SelectSet<LoadedPlace> selected) {}

    @QueryModel(root = Holder.class)
    public record LoadedHolder(@PrimaryKey Long id, @Join Optional<LoadedPlace> place) {}

    @QueryModel(root = Visit.class)
    public record LoadedVisit(@PrimaryKey Long id, @Join Optional<LoadedHolder> holder) {}

    @TckTest
    void ac_ins_28_subtype_scope_uses_the_full_join_path_for_load_marks(TckDatabase db) {
        try (SessionFactory factory = factory(db)) {
            factory.inTransaction(this::seed);
            factory.inSession(em -> {
                var executor = ModelQueryExecutor.create((EntityManager) em, Visit.class, ModelQueryConfig.defaults());
                // The type column stays out of the joined projection (MQ4016).
                var place = FetchPlan.of(SelectSet.of(QLoadedPlace.ID));
                for (boolean load : List.of(true, false)) {
                    var nested = load ? place.child(QLoadedPlace.HOLDERS, FetchPlan.of(QHolderKey.ALL)) : place;
                    var holder = FetchPlan.of(QLoadedHolder.ALL).join(QLoadedHolder.PLACE_JOIN, nested);
                    var plan = FetchPlan.of(QLoadedVisit.ALL).join(QLoadedVisit.HOLDER_JOIN, holder);
                    var visit = executor.one(QLoadedVisit.query().fetch(plan).build(), 101L).orElseThrow();
                    var campus = visit.holder().orElseThrow().place().orElseThrow();
                    assertThat(campus.selected().loaded(QLoadedPlace.HOLDERS)).isEqualTo(load);
                    assertThat(campus.holders()).hasSize(load ? 1 : 0);
                }
            });
        }
    }

    private static SessionFactory factory(TckDatabase db) {
        return new Configuration().addAnnotatedClass(Place.class)
                .addAnnotatedClass(Campus.class).addAnnotatedClass(Holder.class).addAnnotatedClass(Visit.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, db.jdbcUrl())
                .setProperty(AvailableSettings.JAKARTA_JDBC_USER, db.username())
                .setProperty(AvailableSettings.JAKARTA_JDBC_PASSWORD, db.password())
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop").buildSessionFactory();
    }

    private static String text(VisitView visit) {
        Optional<Spot> spot = visit.holder().flatMap(HolderView::place);
        return SourceJoinExecutionTest.text(visit.id(), visit.holder().map(HolderView::id).orElse(null),
                spot.map(Spot::id).orElse(null), spot.map(Spot::rows).orElse(null));
    }

    private void seed(EntityManager em) {
        Place plain = new Place();
        plain.id = 1L;
        Campus covered = new Campus();
        covered.id = 2L;
        Campus uncovered = new Campus();
        uncovered.id = 3L;
        for (Place place : List.of(plain, covered, uncovered)) {
            em.persist(place);
        }
        long id = 10;
        for (Place place : new Place[] {plain, covered, uncovered, null}) {
            Holder holder = new Holder();
            holder.id = id++;
            holder.place = place;
            em.persist(holder);
        }
        long visit = 100;
        for (long holder : new long[] {10, 11, 12, 13}) {
            Visit row = new Visit();
            row.id = visit++;
            row.holder = em.find(Holder.class, holder);
            em.persist(row);
        }
        Visit orphan = new Visit();
        orphan.id = visit;
        em.persist(orphan);
    }
}
