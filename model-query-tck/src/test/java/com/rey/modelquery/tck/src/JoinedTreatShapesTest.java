package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.inheritance.OuterShapeEntities;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.JoinType;
import java.lang.reflect.ParameterizedType;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.stream.LongStream;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;

/**
 * The untreated outer shapes a query reads next to a joined source with a treated body, which sends every statement
 * of it to the preflight (R-VND-26, AC-VND-29): each returns the rows it returns without the treat, on each strategy.
 *
 * <p>Payments 1 to 5: a base payment, a card {@code 1111}, a card without a number, a bank, a premium card
 * {@code 5555}, each with status {@code s<id>} and the owners 1, 1, 2, 3 and 5. Holders 1 to 5, whose {@code main} is
 * payment 4, 2, 1, none and 5, and whose collections {@code insertRows} fills. Every row reads its holder's id and the
 * treated number of the payment with that id.
 */
class JoinedTreatShapesTest {

    private static final Strategy<OuterShapeEntities.JtHolder, OuterShapeEntities.JtPayment, OuterShapeEntities.JtCard>
            JOIN_TABLES = new Strategy<>("joined with join tables", OuterShapeEntities.JtHolder.class,
                    OuterShapeEntities.JtPayment.class, OuterShapeEntities.JtCard.class,
                    OuterShapeEntities.JtBank.class, OuterShapeEntities.JtPremium.class);

    private static final List<Strategy<?, ?, ?>> STRATEGIES = List.of(
            new Strategy<>("single-table", OuterShapeEntities.StHolder.class, OuterShapeEntities.StPayment.class,
                    OuterShapeEntities.StCard.class, OuterShapeEntities.StBank.class,
                    OuterShapeEntities.StPremium.class),
            new Strategy<>("joined", OuterShapeEntities.JdHolder.class, OuterShapeEntities.JdPayment.class,
                    OuterShapeEntities.JdCard.class, OuterShapeEntities.JdBank.class,
                    OuterShapeEntities.JdPremium.class),
            new Strategy<>("table-per-class", OuterShapeEntities.TpHolder.class, OuterShapeEntities.TpPayment.class,
                    OuterShapeEntities.TpCard.class, OuterShapeEntities.TpBank.class,
                    OuterShapeEntities.TpPremium.class), JOIN_TABLES);

    @TckTest
    void ac_vnd_29_an_untreated_join_beside_a_treated_joined_source_keeps_its_rows(TckDatabase db) {
        STRATEGIES.forEach(strategy -> joins(db, strategy));
    }

    private static <H, P, C extends P> void joins(TckDatabase db, Strategy<H, P, C> s) {
        var main = s.join("main");
        s.run(db, reads -> {
            for (JoinType type : List.of(JoinType.LEFT, JoinType.INNER)) {
                TableField<H, P> any = TableField.join(s.holder, "main", type);
                TableField<H, C> card = TableField.join(s.holder, "card", type);
                boolean left = type == JoinType.LEFT;
                reads.read("main " + type, q -> q, f -> f, status(any), left
                        ? List.of("1:null:s4", "2:1111:s2", "3:null:s1", "4:null:null", "5:5555:s5")
                        : List.of("1:null:s4", "2:1111:s2", "3:null:s1", "5:5555:s5"));
                reads.read("card " + type, q -> q, f -> f, status(card), left
                        ? List.of("1:null:s2", "2:1111:null", "3:null:null", "4:null:null", "5:5555:s5")
                        : List.of("1:null:s2", "5:5555:s5"));
            }
            for (JoinKind kind : JoinKind.values()) {
                EntityJoin<String, P> join = EntityJoin.of("payment", s.payment, kind,
                        List.of(EntityJoin.on(s.id, "id")));
                reads.read("entity " + kind, q -> q.joinEntity(join), f -> f, status(join.root()),
                        List.of("1:null:s1", "2:1111:s2", "3:null:s3", "4:null:s4", "5:5555:s5"));
            }
            reads.where("main", f -> f.eq(status(main), "s1"), List.of("3:null"));
        });
    }

    @TckTest
    void ac_vnd_29_an_exists_over_an_untreated_association_beside_a_treated_joined_source_keeps_its_rows(
            TckDatabase db) {
        STRATEGIES.forEach(strategy -> exists(db, strategy));
    }

    private static <H, P, C extends P> void exists(TckDatabase db, Strategy<H, P, C> s) {
        var owned = s.join("owned");
        var linked = s.join("linked");
        TableField<H, C> card = TableField.join(s.holder, "card", JoinType.INNER);
        TableField<H, C> cards = TableField.join(s.holder, "cards", JoinType.INNER);
        TableField<H, String> tags = TableField.join(s.holder, "tags", JoinType.INNER);
        TableField<P, H> owner = TableField.join(owned, "owner", JoinType.INNER);
        TableField<H, P> ownersLinked = TableField.join(owner, "linked", JoinType.INNER);
        TableField<P, H> mainOwner = TableField.join(s.join("main"), "owner", JoinType.INNER);
        TableField<H, P> mainOwned = TableField.join(mainOwner, "owned", JoinType.INNER);
        s.run(db, reads -> {
            reads.exists(s.join("main"), "s1", List.of("1:null", "2:1111", "3:null", "5:5555"), List.of("3:null"));
            reads.exists(card, "s5", List.of("1:null", "5:5555"), List.of("5:5555"));
            reads.exists(owned, "s2", List.of("1:null", "2:1111", "3:null", "5:5555"), List.of("1:null"));
            reads.exists(linked, "s4", List.of("1:null", "2:1111", "5:5555"), List.of("1:null"));
            reads.exists(cards, "s5", List.of("2:1111", "3:null"), List.of("3:null"));
            reads.exists(s.join("listed"), "s5", List.of("2:1111", "3:null"), List.of("3:null"));
            reads.exists(s.join("keyed"), "s4", List.of("1:null", "4:null"), List.of("4:null"));
            reads.exists(mainOwned, "s2", List.of("1:null", "2:1111", "3:null", "5:5555"),
                    List.of("2:1111", "3:null"));
            reads.where("tags", f -> f.exists(tags), List.of("1:null", "4:null"));
            reads.where("not owned", f -> f.not(n -> n.exists(owned)), List.of("4:null"));
            reads.where("not owned s2", f -> f.notExists(owned, e -> e.eq(status(owned), "s2")),
                    List.of("2:1111", "3:null", "4:null", "5:5555"));
            reads.where("owned and linked", f -> f.exists(owned).exists(linked),
                    List.of("1:null", "2:1111", "5:5555"));
            reads.where("owned or tags", f -> f.or(a -> a.exists(owned, e -> e.eq(status(owned), "s3")),
                    b -> b.exists(tags)), List.of("1:null", "2:1111", "4:null"));
            reads.where("owned > owner.linked", f -> f.exists(owned, e -> e.exists(ownersLinked,
                    n -> n.eq(status(ownersLinked), "s4"))), List.of("1:null"));
        });
    }

    @TckTest
    void ac_exe_36_an_exists_below_an_entity_join_beside_a_treated_joined_source_keeps_its_rows(TckDatabase db) {
        STRATEGIES.forEach(strategy -> existsBelowEntityJoin(db, strategy));
    }

    private static <H, P, C extends P> void existsBelowEntityJoin(TckDatabase db, Strategy<H, P, C> s) {
        // The holder again, whose main payment only holder 4 lacks.
        EntityJoin<String, H> copy = EntityJoin.of("copy", s.type, JoinKind.LEFT, List.of(EntityJoin.on(s.id, "id")));
        TableField<H, P> main = TableField.join(copy.root(), "main", JoinType.INNER);
        s.run(db, reads -> {
            reads.read("copy main", q -> q.joinEntity(copy), f -> f.exists(main), null,
                    List.of("1:null", "2:1111", "3:null", "5:5555"));
            reads.read("not copy main", q -> q.joinEntity(copy), f -> f.not(n -> n.exists(main)), null,
                    List.of("4:null"));
            reads.read("not copy main s1", q -> q.joinEntity(copy),
                    f -> f.notExists(main, e -> e.eq(status(main), "s1")), null,
                    List.of("1:null", "2:1111", "4:null", "5:5555"));
            reads.read("copy main or root main", q -> q.joinEntity(copy),
                    f -> f.or(a -> a.exists(main, e -> e.eq(status(main), "s4")), b -> b.gt(s.id, 3L)), null,
                    List.of("1:null", "4:null", "5:5555"));
            // A treat of the path is refused as it is anywhere in an exists (R-VND-26).
            TableField<P, C> card = main.treat(s.card);
            assertThatThrownBy(() -> reads.read("copy card", q -> q.joinEntity(copy), f -> f.exists(card), null,
                    List.of())).isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ4016));
        });
    }

    /** Notes 1 to 3 with status {@code n<id>} are entities without inheritance; places and visits are embeddables. */
    @TckTest
    void ac_vnd_29_an_exists_over_a_plain_entity_or_an_embeddable_beside_a_treated_joined_source_keeps_its_rows(
            TckDatabase db) {
        STRATEGIES.forEach(strategy -> plain(db, strategy));
    }

    private static <H, P, C extends P> void plain(TckDatabase db, Strategy<H, P, C> s) {
        TableField<H, OuterShapeEntities.Note> notes = TableField.join(s.holder, "notes", JoinType.INNER);
        TableField<H, OuterShapeEntities.Note> listed = TableField.join(s.holder, "listedNotes", JoinType.INNER);
        TableField<H, OuterShapeEntities.Note> linked = TableField.join(s.holder, "linkedNotes", JoinType.INNER);
        TableField<H, OuterShapeEntities.Place> places = TableField.join(s.holder, "places", JoinType.INNER);
        TableField<H, Object> visits = TableField.join(s.holder, "visits", JoinType.INNER);
        TableField<Object, P> paid = TableField.join(visits, "payment", JoinType.INNER);
        s.run(db, reads -> {
            reads.where("notes", f -> f.exists(notes), List.of("1:null", "3:null"));
            reads.where("notes n2", f -> f.exists(notes, e -> e.eq(status(notes), "n2")), List.of("1:null"));
            reads.where("not notes n3", f -> f.notExists(notes, e -> e.eq(status(notes), "n3")),
                    List.of("1:null", "2:1111", "4:null", "5:5555"));
            reads.where("listed notes", f -> f.exists(listed), List.of("2:1111", "4:null"));
            reads.where("listed notes n2", f -> f.exists(listed, e -> e.eq(status(listed), "n2")),
                    List.of("2:1111"));
            reads.where("linked notes", f -> f.exists(linked), List.of("2:1111", "3:null"));
            reads.where("linked notes n1", f -> f.exists(linked, e -> e.eq(status(linked), "n1")),
                    List.of("2:1111"));
            reads.where("places", f -> f.exists(places), List.of("1:null", "4:null"));
            reads.where("places y", f -> f.exists(places, e -> e.eq(city(places), "y")), List.of("1:null"));
            reads.where("visits", f -> f.exists(visits), List.of("2:1111", "3:null", "4:null", "5:5555"));
            reads.where("visits x", f -> f.exists(visits, e -> e.eq(city(visits), "x")), List.of("2:1111", "4:null"));
            reads.where("visits s2", f -> f.exists(visits, e -> e.eq(status(paid), "s2")), List.of("3:null"));
            reads.where("visits > payment", f -> f.exists(paid), List.of("2:1111", "3:null", "5:5555"));
            reads.where("visits > payment s5", f -> f.exists(paid, e -> e.eq(status(paid), "s5")),
                    List.of("5:5555"));
        });
    }

    /** Payment 2's issuer is holder 4 and payment 5's holder 2; the bank's owner is read from its join table too. */
    @TckTest
    void ac_vnd_30_a_joined_hierarchy_with_a_join_table_of_a_to_one_keeps_its_rows(TckDatabase db) {
        var root = TableField.root(OuterShapeEntities.JtPayment.class);
        var card = root.treat(OuterShapeEntities.JtCard.class);
        TableField<?, OuterShapeEntities.JtHolder> owner = TableField.join(root, "owner", JoinType.LEFT);
        TableField<?, OuterShapeEntities.JtHolder> issuer = TableField.join(card, "issuer", JoinType.LEFT);
        var id = ColumnField.of(String.class, root, "id", Long.class);
        var number = ColumnField.of(String.class, card, "number", String.class);
        var owned = ColumnField.of(String.class, owner, "id", Long.class);
        var issued = ColumnField.of(String.class, issuer, "id", Long.class);
        try (SessionFactory schema = JOIN_TABLES.schema(db)) {
            schema.inTransaction(em -> {
                em.find(OuterShapeEntities.JtCard.class, 2L).issuer =
                        em.getReference(OuterShapeEntities.JtHolder.class, 4L);
                em.find(OuterShapeEntities.JtCard.class, 5L).issuer =
                        em.getReference(OuterShapeEntities.JtHolder.class, 2L);
            });
            schema.inSession(em -> {
                var executor = ModelQueryExecutor.create(em, OuterShapeEntities.JtPayment.class,
                        ModelQueryConfig.defaults());
                Map<UnaryOperator<Filters<String>>, List<String>> reads = Map.of(
                        f -> f, List.of("1:null:1:null", "2:1111:1:4", "3:null:2:null", "4:null:3:null",
                                "5:5555:5:2"),
                        f -> f.eq(number, "1111"), List.of("2:1111:1:4"),
                        f -> f.eq(issued, 2L), List.of("5:5555:5:2"),
                        f -> f.isNotNull(issued), List.of("2:1111:1:4", "5:5555:5:2"),
                        f -> f.eq(owned, 1L), List.of("1:null:1:null", "2:1111:1:4"));
                reads.forEach((where, rows) -> {
                    var query = ModelQuery.builder(root, row -> row.get(id) + ":" + row.get(number) + ":"
                                    + row.get(owned) + ":" + row.get(issued))
                            .select(SelectSet.of(id, number, owned, issued)).primaryKey(PrimaryKey.of(id))
                            .orderBy(id.asc()).where(where).build();
                    assertThat(executor.list(query, Limit.of(20))).isEqualTo(rows);
                    assertThat(executor.count(query)).isEqualTo(rows.size());
                });
                // exists through the subtype's join-table to-one is refused (R-VND-26): isNotNull above reads its rows.
                var exists = ModelQuery.builder(root, row -> "" + row.get(id)).select(SelectSet.of(id))
                        .primaryKey(PrimaryKey.of(id)).where(f -> f.exists(issuer)).build();
                assertThatThrownBy(() -> executor.list(exists, Limit.of(20))).isInstanceOfSatisfying(
                        ModelQueryConfigurationException.class, e -> assertThat(e.code()).isEqualTo(MqCode.MQ4016))
                        .hasMessageContaining("JtPayment's EXISTS_ROOT sub-select root is narrowed as no narrowing the "
                                + "engine declared renders it: JtPayment is INNER joined to the table OuterJtCard, so "
                                + "the rows of its other subtypes are lost");
            });
        }
    }

    private static <T> OrderedColumnField<String, ?, String> city(TableField<?, T> table) {
        return ColumnField.of(String.class, table, "city", String.class);
    }

    private static <T> OrderedColumnField<String, ?, String> status(TableField<?, T> table) {
        return ColumnField.of(String.class, table, "status", String.class);
    }

    /** The reads of one strategy's query, each preflighted and compared with its rows. */
    private record Reads<H, P, C extends P>(Strategy<H, P, C> strategy, ModelQueryExecutor<H> executor) {

        /** {@code exists(path)}'s rows, and those of one with a payment of {@code status}. */
        void exists(TableField<?, ? extends P> path, String status, List<String> every, List<String> only) {
            where(path + "", f -> f.exists(path), every);
            where(path + " " + status, f -> f.exists(path, e -> e.eq(status(path), status)), only);
        }

        void where(String as, UnaryOperator<Filters<String>> where, List<String> rows) {
            read(as, q -> q, where, null, rows);
        }

        void read(String as, UnaryOperator<ModelQuery.Builder<H, Long, String>> joins,
                UnaryOperator<Filters<String>> where, ColumnField<String, ?, String> read, List<String> rows) {
            var query = strategy.query(joins, where, read);
            String shape = strategy.name + " " + as;
            assertThat(executor.list(query, Limit.of(20))).as(shape).isEqualTo(rows);
            assertThat(executor.count(query)).as(shape).isEqualTo(rows.size());
            for (CountMode mode : List.of(CountMode.COUNT, CountMode.INLINE_COUNT)) {
                var page = executor.page(query, PageSpec.of(0, 2), mode);
                assertThat(page.content()).as(shape + " " + mode).isEqualTo(rows.subList(0, Math.min(2, rows.size())));
                assertThat(page.total()).as(shape + " " + mode).hasValue(rows.size());
            }
        }
    }

    /** One strategy's holder and payment hierarchy, their rows and the query over them. */
    private static final class Strategy<H, P, C extends P> {
        final String name;
        final Class<H> type;
        final Class<P> payment;
        final Class<C> card;
        final Class<? extends P> bank;
        final Class<? extends C> premium;
        final Class<?> visit;
        final TableField<H, H> holder;
        final OrderedColumnField<String, ?, Long> id;

        Strategy(String name, Class<H> type, Class<P> payment, Class<C> card, Class<? extends P> bank,
                Class<? extends C> premium) {
            this.name = name;
            this.type = type;
            this.payment = payment;
            this.card = card;
            this.bank = bank;
            this.premium = premium;
            this.visit = visitOf(type);
            this.holder = TableField.root(type);
            this.id = ColumnField.of(String.class, holder, "id", Long.class);
        }

        /** The embeddable of a holder's {@code visits}. */
        private static Class<?> visitOf(Class<?> holder) {
            try {
                return (Class<?>) ((ParameterizedType) holder.getField("visits").getGenericType())
                        .getActualTypeArguments()[0];
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        TableField<H, P> join(String attribute) {
            return TableField.join(holder, attribute, JoinType.INNER);
        }

        /** Creates the schema with its rows, runs {@code work} on it and drops it. */
        void run(TckDatabase db, Consumer<Reads<H, P, C>> work) {
            try (SessionFactory schema = schema(db)) {
                schema.inSession(em -> work.accept(new Reads<>(this,
                        ModelQueryExecutor.create(em, type, ModelQueryConfig.defaults()))));
            }
        }

        /** Every holder's row, joined to a body that reads the payment's number through a treat. */
        ModelQuery<H, Long, String> query(UnaryOperator<ModelQuery.Builder<H, Long, String>> joins,
                UnaryOperator<Filters<String>> where, ColumnField<String, ?, String> read) {
            TableField<P, P> root = TableField.root(payment);
            var key = ColumnField.of(Body.class, root, "id", Long.class).named("id");
            var number = ColumnField.of(Body.class, root.treat(card), "number", String.class).named("number");
            var join = SourceJoin.of("rows", Body.class, JoinKind.INNER, List.of(SourceJoin.on(id, key)));
            var value = ColumnField.over(String.class, join.root(), number);
            var body = SourceQuery.builder(Body.class, root, SelectSet.of(key, number), PrimaryKey.of(key)).build();
            return joins.apply(ModelQuery.builder(holder, row -> row.get(id) + ":" + row.get(value)
                            + (read == null ? "" : ":" + row.get(read)))
                    .select(read == null ? SelectSet.of(id, value) : SelectSet.of(id, value, read))
                    .primaryKey(PrimaryKey.of(id)).orderBy(id.asc()).joinSource(join, body))
                    .where(where).build();
        }

        SessionFactory schema(TckDatabase db) {
            Configuration cfg = new Configuration();
            List.of(type, payment, card, bank, premium, OuterShapeEntities.Note.class)
                    .forEach(cfg::addAnnotatedClass);
            SessionFactory factory = cfg.setProperty(AvailableSettings.JAKARTA_JDBC_URL, db.jdbcUrl())
                    .setProperty(AvailableSettings.JAKARTA_JDBC_USER, db.username())
                    .setProperty(AvailableSettings.JAKARTA_JDBC_PASSWORD, db.password())
                    .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop").buildSessionFactory();
            factory.inTransaction(this::insertRows);
            return factory;
        }

        private void insertRows(EntityManager em) {
            for (long each = 1; each <= 5; each++) {
                Object row = instance(type);
                set(row, "id", each);
                em.persist(row);
            }
            em.flush();
            payment(em, payment, 1, 1, null);
            payment(em, card, 2, 1, "1111");
            payment(em, card, 3, 2, null);
            payment(em, bank, 4, 3, null);
            payment(em, premium, 5, 5, "5555");
            em.flush();
            holds(em, 1, Map.of("main", 4L, "card", 2L, "linked", List.of(2L, 4L), "keyed", List.of(3L)), "a");
            holds(em, 2, Map.of("main", 2L, "linked", List.of(1L), "cards", List.of(2L), "listed", List.of(4L)));
            holds(em, 3, Map.of("main", 1L, "cards", List.of(5L), "listed", List.of(1L, 5L)));
            holds(em, 4, Map.of("keyed", List.of(4L)), "b");
            holds(em, 5, Map.of("main", 5L, "card", 5L, "linked", List.of(5L)));
            for (long each = 1; each <= 3; each++) {
                OuterShapeEntities.Note note = new OuterShapeEntities.Note();
                note.id = each;
                note.status = "n" + each;
                em.persist(note);
            }
            notes(em, 1, "notes", 1, 2);
            notes(em, 3, "notes", 3);
            notes(em, 2, "listedNotes", 2);
            notes(em, 4, "listedNotes", 1);
            notes(em, 2, "linkedNotes", 1, 3);
            notes(em, 3, "linkedNotes", 3);
            set(em.find(type, 1L), "places", List.of(place("x"), place("y")));
            set(em.find(type, 4L), "places", List.of(place("x")));
            set(em.find(type, 2L), "visits", List.of(visit(em, "x", 4L)));
            set(em.find(type, 3L), "visits", List.of(visit(em, "y", 2L), visit(em, "z", null)));
            set(em.find(type, 4L), "visits", List.of(visit(em, "x", null)));
            set(em.find(type, 5L), "visits", List.of(visit(em, "y", 5L)));
        }

        private void notes(EntityManager em, long key, String attribute, long... ids) {
            set(em.find(type, key), attribute,
                    LongStream.of(ids).mapToObj(each -> em.find(OuterShapeEntities.Note.class, each)).toList());
        }

        private static OuterShapeEntities.Place place(String city) {
            OuterShapeEntities.Place place = new OuterShapeEntities.Place();
            place.city = city;
            return place;
        }

        private Object visit(EntityManager em, String city, Long paid) {
            Object visit = instance(this.visit);
            set(visit, "city", city);
            set(visit, "payment", paid == null ? null : em.find(payment, paid));
            return visit;
        }

        private void payment(EntityManager em, Class<? extends P> as, long key, long owner, String number) {
            Object row = instance(as);
            set(row, "id", key);
            set(row, "status", "s" + key);
            set(row, "owner", em.getReference(type, owner));
            if (number != null) {
                set(row, "number", number);
            }
            em.persist(row);
        }

        /** Sets a holder's to-ones and collections of payments, by the payments' ids, and its tags. */
        private void holds(EntityManager em, long key, Map<String, Object> held, String... tags) {
            Object row = em.find(type, key);
            held.forEach((attribute, ids) -> set(row, attribute, ids instanceof List<?> many
                    ? many.stream().map(each -> em.find(payment, each)).toList() : em.find(payment, ids)));
            set(row, "tags", List.of(tags));
        }

        private static Object instance(Class<?> type) {
            try {
                return type.getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        private static void set(Object row, String attribute, Object value) {
            try {
                row.getClass().getField(attribute).set(row, value);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** The joined body's model over the payment root. */
    public static final class Body {}
}
