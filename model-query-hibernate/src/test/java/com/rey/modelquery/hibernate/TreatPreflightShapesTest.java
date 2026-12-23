package com.rey.modelquery.hibernate;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.StatementShape;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.ListJoin;
import jakarta.persistence.criteria.MapJoin;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.query.spi.QueryImplementor;
import org.hibernate.query.spi.SqmQuery;
import org.hibernate.query.sqm.tree.select.SqmSelectStatement;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The untreated outer shapes the preflight recognises since a joined source's treated body sends its outer query there
 * (R-VND-26, AC-VND-29): a {@code TABLE_PER_CLASS} join and a sub-select root that is a collection, each admitted when
 * it keeps every row and refused when it is treated or narrowed. The TCK reads their rows on every vendor.
 */
class TreatPreflightShapesTest {

    @Entity(name = "PsStPayment")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    static class StPayment {
        @Id Long id;
        String status;
        @ManyToOne StHolder owner;
    }

    @Entity(name = "PsStCard")
    static class StCard extends StPayment {
        String number;
    }

    @Entity(name = "PsStVisa")
    static class StVisa extends StCard {
        String network;
    }

    @Entity(name = "PsStHolder")
    static class StHolder {
        @Id Long id;
        @ManyToOne StPayment main;
        @ManyToOne StCard card;
        @OneToMany(mappedBy = "owner") List<StPayment> owned;
        @ManyToMany @JoinTable(name = "ps_st_linked") List<StPayment> linked;
        @ManyToMany @JoinTable(name = "ps_st_cards") List<StCard> cards;
        @ElementCollection @CollectionTable(name = "ps_st_tags") List<String> tags;
    }

    @Entity(name = "PsJdPayment")
    @Inheritance(strategy = InheritanceType.JOINED)
    static class JdPayment {
        @Id Long id;
        String status;
        @ManyToOne JdHolder owner;
    }

    @Entity(name = "PsJdCard")
    static class JdCard extends JdPayment {
        String number;
    }

    @Entity(name = "PsJdVisa")
    static class JdVisa extends JdCard {
        String network;
    }

    @Entity(name = "PsJdHolder")
    static class JdHolder {
        @Id Long id;
        @ManyToOne JdPayment main;
        @ManyToOne JdCard card;
        @OneToMany(mappedBy = "owner") List<JdPayment> owned;
        @ManyToMany @JoinTable(name = "ps_jd_linked") List<JdPayment> linked;
        @ManyToMany @JoinTable(name = "ps_jd_cards") List<JdCard> cards;
        @ElementCollection @CollectionTable(name = "ps_jd_tags") List<String> tags;
    }

    @Entity(name = "PsTpPayment")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    static class TpPayment {
        @Id Long id;
        String status;
        @ManyToOne TpHolder owner;
    }

    @Entity(name = "PsTpCard")
    static class TpCard extends TpPayment {
        String number;
    }

    @Entity(name = "PsTpVisa")
    static class TpVisa extends TpCard {
        String network;
    }

    @Entity(name = "PsTpHolder")
    static class TpHolder {
        @Id Long id;
        @ManyToOne TpPayment main;
        @ManyToOne TpCard card;
        @OneToMany(mappedBy = "owner") List<TpPayment> owned;
        @ManyToMany @JoinTable(name = "ps_tp_linked") List<TpPayment> linked;
        @ManyToMany @JoinTable(name = "ps_tp_cards") List<TpCard> cards;
        @ElementCollection @CollectionTable(name = "ps_tp_tags") List<String> tags;
    }

    /** An entity without inheritance: its persister maps no discriminator. */
    @Entity(name = "PsNote")
    static class Note {
        @Id Long id;
        String status;
        @ManyToOne PlainHolder owner;
    }

    @Embeddable
    static class Place {
        String status;
    }

    @Embeddable
    static class StPlace {
        String status;
        @ManyToOne StPayment payment;
    }

    @Embeddable
    static class JdPlace {
        String status;
        @ManyToOne JdPayment payment;
    }

    @Embeddable
    static class TpPlace {
        String status;
        @ManyToOne TpPayment payment;
    }

    @Entity(name = "PsPlainHolder")
    static class PlainHolder {
        @Id Long id;
        @OneToMany(mappedBy = "owner") List<Note> notes;
        @OneToMany @JoinTable(name = "ps_listed_notes") List<Note> listedNotes;
        @ManyToMany @JoinTable(name = "ps_linked_notes") List<Note> linkedNotes;
        @ElementCollection @CollectionTable(name = "ps_places") List<Place> places;
        @ElementCollection @CollectionTable(name = "ps_spots") Map<Place, String> spots;
        @ElementCollection @CollectionTable(name = "ps_st_places") List<StPlace> stPlaces;
        @ElementCollection @CollectionTable(name = "ps_jd_places") List<JdPlace> jdPlaces;
        @ElementCollection @CollectionTable(name = "ps_tp_places") List<TpPlace> tpPlaces;
    }

    private record Strategy(String name, SessionFactory factory, Class<?> payment, Class<?> card, Class<?> holder) {}

    private static List<Strategy> strategies;

    /** A holder of plain entities and embeddables, with the payments its {@code tpPlaces} reach. */
    private static Strategy plain;

    @BeforeAll
    static void start() {
        strategies = List.of(
                new Strategy("SINGLE_TABLE", factory("single", StPayment.class, StCard.class, StVisa.class,
                        StHolder.class), StPayment.class, StCard.class, StHolder.class),
                new Strategy("JOINED", factory("joined", JdPayment.class, JdCard.class, JdVisa.class,
                        JdHolder.class), JdPayment.class, JdCard.class, JdHolder.class),
                new Strategy("TABLE_PER_CLASS", factory("union", TpPayment.class, TpCard.class, TpVisa.class,
                        TpHolder.class), TpPayment.class, TpCard.class, TpHolder.class));
        plain = new Strategy("plain", factory("plain", StPayment.class, StCard.class, StVisa.class, StHolder.class,
                JdPayment.class, JdCard.class, JdVisa.class, JdHolder.class, TpPayment.class, TpCard.class,
                TpVisa.class, TpHolder.class, Note.class, PlainHolder.class), TpPayment.class, TpCard.class,
                PlainHolder.class);
    }

    @AfterAll
    static void stop() {
        strategies.forEach(strategy -> strategy.factory().close());
        plain.factory().close();
    }

    private static SessionFactory factory(String name, Class<?>... entities) {
        Configuration cfg = new Configuration()
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:treat-shapes-" + name)
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        for (Class<?> entity : entities) {
            cfg.addAnnotatedClass(entity);
        }
        return cfg.buildSessionFactory();
    }

    private static Optional<String> preflight(Strategy strategy,
            BiFunction<CriteriaBuilder, CriteriaQuery<Long>, CriteriaQuery<Long>> build) {
        var renderer = new HibernateTreatRenderer(strategy.factory().unwrap(SessionFactoryImplementor.class));
        return strategy.factory().fromSession(session -> {
            CriteriaBuilder cb = session.getCriteriaBuilder();
            return renderer.preflight(session, build.apply(cb, cb.createQuery(Long.class)), StatementShape.CONTENT,
                    List.of());
        });
    }

    /** A holder's id where its {@code attribute}, joined as {@code type}, holds {@code condition}. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BiFunction<CriteriaBuilder, CriteriaQuery<Long>, CriteriaQuery<Long>> joined(Strategy strategy,
            String attribute, JoinType type, BiFunction<CriteriaBuilder, Join, Predicate> condition) {
        return (cb, query) -> {
            Root holder = query.from(strategy.holder());
            return query.select(holder.get("id")).where(condition.apply(cb, holder.join(attribute, type)));
        };
    }

    /** A holder's id where an {@code exists} over its {@code attribute} holds {@code condition}. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BiFunction<CriteriaBuilder, CriteriaQuery<Long>, CriteriaQuery<Long>> exists(Strategy strategy,
            String attribute, BiFunction<CriteriaBuilder, Join, Predicate> condition) {
        return (cb, query) -> {
            Root holder = query.from(strategy.holder());
            Subquery<Integer> sub = query.subquery(Integer.class);
            Join join = sub.correlate(holder).join(attribute, JoinType.INNER);
            sub.select(cb.literal(1)).where(condition.apply(cb, join));
            return query.select(holder.get("id")).where(cb.exists(sub));
        };
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Join treat(CriteriaBuilder cb, Join join, Strategy strategy) {
        return join instanceof ListJoin list ? cb.treat(list, (Class) strategy.card())
                : cb.treat(join, (Class) strategy.card());
    }

    /** The holder query whose {@code main} is read as an implicit path, treated when {@code treated}. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Optional<String> implicit(Strategy strategy, boolean treated) {
        return preflight(strategy, (cb, query) -> {
            Root holder = query.from(strategy.holder());
            Path main = holder.get("main");
            return query.select(holder.get("id")).where(cb.isNull(treated
                    ? cb.treat(main, (Class) strategy.card()).get("number") : main.get("status")));
        });
    }

    /**
     * The walk of the statement {@code treated} builds beside the declarations of one with no treat, or of none: what
     * the SQL alone proves, should a treat reach it that the walk of the declarations misses.
     */
    private static Optional<String> undeclared(Strategy strategy, boolean declarations,
            BiFunction<CriteriaBuilder, CriteriaQuery<Long>, CriteriaQuery<Long>> treated) {
        var factory = strategy.factory().unwrap(SessionFactoryImplementor.class);
        var line = Stream.of(new Hibernate7Preflight(), new Hibernate6Preflight()).filter(each -> each.probes(factory))
                .findFirst().orElseThrow();
        return factory.fromSession(session -> {
            CriteriaBuilder cb = session.getCriteriaBuilder();
            var query = session.createQuery(treated.apply(cb, cb.createQuery(Long.class)))
                    .unwrap(QueryImplementor.class);
            var statement = line.translate(factory, query, sqm(query));
            if (!declarations) {
                return TreatPreflight.walk(statement, List.of());
            }
            CriteriaQuery<Long> plain = cb.createQuery(Long.class);
            plain.select(cb.count(plain.from(strategy.holder())));
            return TreatPreflight.walk(statement, List.of(),
                    sqm(session.createQuery(plain).unwrap(QueryImplementor.class)), factory);
        });
    }

    private static SqmSelectStatement<?> sqm(QueryImplementor<?> query) {
        return (SqmSelectStatement<?>) query.unwrap(SqmQuery.class).getSqmStatement();
    }

    @SuppressWarnings("rawtypes")
    private static final BiFunction<CriteriaBuilder, Join, Predicate> STATUS =
            (cb, join) -> cb.equal(join.get("status"), "x");

    @Test
    void ac_vnd_29_an_untreated_table_per_class_join_that_reads_each_of_its_tables_is_admitted() {
        for (Strategy strategy : strategies) {
            for (JoinType type : List.of(JoinType.LEFT, JoinType.INNER)) {
                for (String attribute : List.of("main", "card", "owned", "linked", "cards")) {
                    assertThat(preflight(strategy, joined(strategy, attribute, type, STATUS)))
                            .as(strategy.name() + " " + type + " " + attribute).isEmpty();
                }
            }
            assertThat(implicit(strategy, false)).as(strategy.name()).isEmpty();
        }
    }

    @Test
    void ac_vnd_29_a_table_per_class_join_narrowed_by_its_discriminator_is_refused() {
        Strategy union = strategies.get(2);
        for (JoinType type : List.of(JoinType.LEFT, JoinType.INNER)) {
            for (String attribute : List.of("main", "card", "owned", "linked", "cards")) {
                String as = type + " " + attribute;
                // A top-level type test also prunes the union; under an or it restricts the discriminator alone.
                notKept(preflight(union, joined(union, attribute, type, (cb, join) ->
                        cb.equal(join.type(), union.card()))), as + " type");
                assertThat(preflight(union, joined(union, attribute, type, (cb, join) ->
                        cb.or(STATUS.apply(cb, join), cb.equal(join.type(), union.card()))))).as(as + " or type")
                        .hasValueSatisfying(reason ->
                                assertThat(reason).contains("join is restricted by its discriminator"));
                notKept(preflight(union, joined(union, attribute, type, (cb, join) -> {
                    join.on(cb.equal(join.type(), union.card()));
                    return cb.conjunction();
                })), as + " on type");
            }
        }
    }

    private static void notKept(Optional<String> refusal, String as) {
        assertThat(refusal).as(as).hasValueSatisfying(reason ->
                assertThat(reason).endsWith("so its rows are not proved to be kept"));
    }

    @Test
    void ac_vnd_29_a_table_per_class_join_with_an_undeclared_treat_is_refused() {
        Strategy union = strategies.get(2);
        // An implicit path's treat is no join's, so no declaration describes it.
        assertThat(implicit(union, true)).hasValue("a TABLE_PER_CLASS join has no recorded treated declaration");
        var treated = joined(union, "main", JoinType.INNER, (cb, join) ->
                cb.isNotNull(treat(cb, join, union).get("number")));
        assertThat(undeclared(union, true, treated)).hasValueSatisfying(reason ->
                assertThat(reason).startsWith("the untreated TpPayment join "));
        // Without the statement's own declarations nothing is known to be untreated.
        assertThat(undeclared(union, false, joined(union, "main", JoinType.LEFT, STATUS)))
                .hasValue("a TABLE_PER_CLASS join has no recorded treated declaration");
    }

    @Test
    void ac_vnd_29_an_exists_over_an_untreated_association_or_element_collection_is_admitted() {
        for (Strategy strategy : strategies) {
            for (String attribute : List.of("main", "card", "owned", "linked", "cards", "tags")) {
                assertThat(preflight(strategy, exists(strategy, attribute, (cb, join) -> cb.conjunction())))
                        .as(strategy.name() + " " + attribute).isEmpty();
                if (!attribute.equals("tags")) {
                    assertThat(preflight(strategy, exists(strategy, attribute, STATUS)))
                            .as(strategy.name() + " " + attribute + " status").isEmpty();
                }
            }
        }
    }

    @Test
    void ac_vnd_29_an_exists_over_a_collection_of_a_plain_entity_is_admitted() {
        for (String attribute : List.of("notes", "listedNotes", "linkedNotes")) {
            assertThat(preflight(plain, exists(plain, attribute, (cb, join) -> cb.conjunction()))).as(attribute)
                    .isEmpty();
            assertThat(preflight(plain, exists(plain, attribute, STATUS))).as(attribute + " status").isEmpty();
        }
    }

    @Test
    void ac_vnd_29_an_exists_over_an_element_collection_of_embeddables_is_admitted() {
        for (String attribute : List.of("places", "stPlaces", "jdPlaces", "tpPlaces")) {
            assertThat(preflight(plain, exists(plain, attribute, (cb, join) -> cb.conjunction()))).as(attribute)
                    .isEmpty();
            assertThat(preflight(plain, exists(plain, attribute, STATUS))).as(attribute + " status").isEmpty();
        }
        assertThat(preflight(plain, exists(plain, "spots", (cb, join) ->
                cb.equal(((MapJoin<?, ?, ?>) join).key().get("status"), "x")))).as("spots key").isEmpty();
        for (String attribute : List.of("stPlaces", "jdPlaces", "tpPlaces")) {
            for (JoinType type : List.of(JoinType.LEFT, JoinType.INNER)) {
                assertThat(preflight(plain, exists(plain, attribute, (cb, join) ->
                        STATUS.apply(cb, join.join("payment", type))))).as(attribute + " " + type).isEmpty();
            }
            assertThat(preflight(plain, exists(plain, attribute, (cb, join) ->
                    cb.equal(join.get("payment").get("status"), "x")))).as(attribute + " implicit").isEmpty();
        }
    }

    /** The element is looked through, and what its to-one joins is still checked as any join is. */
    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void ac_vnd_29_a_narrowed_or_treated_to_one_of_an_embeddable_element_is_refused() {
        for (JoinType type : List.of(JoinType.LEFT, JoinType.INNER)) {
            notKept(preflight(plain, exists(plain, "tpPlaces", (cb, join) -> {
                Join payment = join.join("payment", type);
                return cb.or(STATUS.apply(cb, payment), cb.equal(payment.type(), TpCard.class));
            })), type + " type");
            var treated = exists(plain, "tpPlaces", (cb, join) ->
                    cb.isNotNull(treat(cb, join.join("payment", type), plain).get("number")));
            assertThat(undeclared(plain, true, treated)).as(type + " treated").hasValueSatisfying(reason ->
                    assertThat(reason).startsWith("the untreated TpPayment join "));
        }
        assertThat(preflight(plain, exists(plain, "tpPlaces", (cb, join) ->
                cb.isNull(cb.treat((Path) join.get("payment"), (Class) TpCard.class).get("number")))))
                .hasValue("a TABLE_PER_CLASS join has no recorded treated declaration");
    }

    @Test
    void ac_vnd_29_an_exists_over_a_treated_or_narrowed_association_is_refused() {
        for (Strategy strategy : strategies) {
            for (String attribute : List.of("main", "card", "owned", "linked", "cards")) {
                String as = strategy.name() + " " + attribute;
                List<BiFunction<CriteriaBuilder, Join, Predicate>> narrowings = List.of(
                        (cb, join) -> cb.equal(join.type(), strategy.card()),
                        (cb, join) -> cb.or(STATUS.apply(cb, join), cb.equal(join.type(), strategy.card())));
                for (int i = 0; i < narrowings.size(); i++) {
                    var refusal = preflight(strategy, exists(strategy, attribute, narrowings.get(i)));
                    assertThat(refusal).as(as + " " + i).hasValueSatisfying(reason ->
                            assertThat(reason).contains("discriminator"));
                }
            }
            for (String attribute : List.of("owned", "linked")) {
                for (String read : List.of("id", "number")) {
                    var treated = exists(strategy, attribute, (cb, join) ->
                            cb.isNotNull(treat(cb, join, strategy).get(read)));
                    String as = strategy.name() + " " + attribute + " " + read;
                    assertThat(preflight(strategy, treated)).as(as).hasValueSatisfying(reason ->
                            assertThat(reason).startsWith("the collection " + attribute + " is read by a ")
                                    .endsWith("does not know to be untreated"));
                    // What the element reads is refused by itself, whatever the declarations say.
                    assertThat(undeclared(strategy, true, treated)).as(as + " undeclared").hasValueSatisfying(reason ->
                            assertThat(reason).contains(strategy.payment().getSimpleName()));
                }
                assertThat(undeclared(strategy, false, exists(strategy, attribute, STATUS)))
                        .as(strategy.name() + " " + attribute).hasValueSatisfying(reason ->
                                assertThat(reason).endsWith("does not know to be untreated"));
            }
        }
    }
}
