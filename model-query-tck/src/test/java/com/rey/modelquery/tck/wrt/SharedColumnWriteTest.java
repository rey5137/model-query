package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ConflictUpdate;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.WriteAssignment;
import com.rey.modelquery.jpa.WriteKind;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;

/**
 * Writes naming one column twice through a to-one inside an embeddable, nested or not, a to-one whose target has a
 * composite id, by {@code @EmbeddedId} and by {@code @IdClass}, and an embeddable beside its attribute: every vendor
 * refuses them before any statement, or stores the same row (spec api/14 R-WRT-13, R-WRT-34, R-WRT-35, D-389, D-420).
 * {@link OneForeignKeyWriteTest} covers a root's to-one of a plain id.
 */
class SharedColumnWriteTest {

    private static final String ROWS = "select id, status, city, zip, buyer_code, agent_code, partner_code, x, y, "
            + "part_a, part_b, lot_a, lot_b, version from mq_shipment order by id";
    private static final String EMBEDDED_ROWS = "select id, city, zip, x, y, p, q, o, version from mq_shipment "
            + "order by id";
    private static final String SEEDED = "1|NEW|Oslo|0150|c1|c1|c1|x1|y1|a1|b1|a1|b1|0";

    private static final TableField<Shipment, Shipment> ROOT = TableField.root(Shipment.class);
    private static final ColumnField<Row, Shipment, Long> ID = column("id", Long.class);
    private static final ColumnField<Row, Shipment, String> STATUS = column("status", String.class);
    private static final ColumnField<Row, Shipment, String> CITY = column("place.city", String.class);
    private static final ColumnField<Row, Shipment, String> ZIP = column("place.zip", String.class);
    private static final ColumnField<Row, Shipment, Customer> BUYER = column("place.buyer", Customer.class);
    private static final ColumnField<Row, Shipment, String> BUYER_CODE = column("place.buyer.code", String.class);
    private static final ColumnField<Row, Shipment, Customer> AGENT = column("place.zone.agent", Customer.class);
    private static final ColumnField<Row, Shipment, String> AGENT_CODE = column("place.zone.agent.code", String.class);
    private static final ColumnField<Row, Shipment, String> PARTNER = column("partner", String.class);
    private static final ColumnField<Row, Shipment, Spot> SPOT = column("spot", Spot.class);
    private static final ColumnField<Row, Shipment, String> SPOT_X = column("spot.x", String.class);
    private static final ColumnField<Row, Shipment, String> SPOT_Y = column("spot.y", String.class);
    private static final ColumnField<Row, Shipment, Inner> INNER = column("outer.inner", Inner.class);
    private static final ColumnField<Row, Shipment, PartId> PART = column("part", PartId.class);
    /** {@code part} as a {@code where} reads it, by its entity type. */
    private static final ColumnField<Row, Shipment, Part> PART_ENTITY = column("part", Part.class);
    private static final ColumnField<Row, Shipment, PartId> PART_ID = column("part.id", PartId.class);
    private static final ColumnField<Row, Shipment, String> PART_A = column("part.id.a", String.class);
    private static final ColumnField<Row, Shipment, String> PART_B = column("part.id.b", String.class);
    private static final ColumnField<Row, Shipment, Lot> LOT = column("lot", Lot.class);
    private static final ColumnField<Row, Shipment, String> LOT_A = column("lot.a", String.class);
    private static final ColumnField<Row, Shipment, String> LOT_B = column("lot.b", String.class);

    /** One {@code doUpdate} clause. */
    interface Clause extends Function<ConflictUpdate<Shipment, Row>, ConflictUpdate.Action<Shipment, Row>> {}

    private static <T> ColumnField<Row, Shipment, T> column(String name, Class<T> type) {
        return ColumnField.of(Row.class, ROOT, name, type);
    }

    // ---- AC-WRT-53: one column assigned twice

    @TckTest
    void ac_wrt_53_a_to_one_inside_an_embeddable_and_its_targets_id_are_mq1804_in_either_order(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);

            twice(p, u -> u.setNull(BUYER).set(BUYER_CODE, "c3"), "Row.place.buyer and Row.place.buyer.code");
            twice(p, u -> u.set(BUYER_CODE, "c3").setNull(BUYER), "Row.place.buyer.code and Row.place.buyer");
            twice(p, u -> u.setNull(AGENT).set(AGENT_CODE, "c3"), "Row.place.zone.agent and Row.place.zone.agent.code");
            twice(p, u -> u.set(AGENT_CODE, "c3").setNull(AGENT), "Row.place.zone.agent.code and Row.place.zone.agent");
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    @TckTest
    void ac_wrt_53_a_to_one_and_a_component_of_its_targets_composite_id_are_mq1804_in_either_order(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);

            twice(p, u -> u.setNull(PART).set(PART_A, "a2"), "Row.part and Row.part.id.a");
            twice(p, u -> u.set(PART_A, "a2").setNull(PART), "Row.part.id.a and Row.part");
            twice(p, u -> u.set(PART, new PartId("a2", "b2")).setNull(PART_B), "Row.part and Row.part.id.b");
            twice(p, u -> u.set(PART_ID, new PartId("a2", "b2")).set(PART_A, "a3"), "Row.part.id and Row.part.id.a");
            // an @IdClass target has no id attribute of its own: its components are the to-one's own names
            twice(p, u -> u.setNull(LOT).set(LOT_A, "a2"), "Row.lot and Row.lot.a");
            twice(p, u -> u.set(LOT_B, "b2").setNull(LOT), "Row.lot.b and Row.lot");
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    @TckTest
    void ac_wrt_53_an_embeddable_and_its_attribute_are_mq1804_and_mq1602_in_either_order(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);

            twice(p, u -> u.set(SPOT, new Spot("x2", "y2")).set(SPOT_X, "x3"), "Row.spot and Row.spot.x");
            twice(p, u -> u.set(SPOT_X, "x3").set(SPOT, new Spot("x2", "y2")), "Row.spot.x and Row.spot");
            refusedUpdate(p, u -> u.set(SPOT, new Spot("x2", "y2")).set(SPOT_X, "x3"), "Row.spot and Row.spot.x");
            refusedUpdate(p, u -> u.set(SPOT_X, "x3").set(SPOT, new Spot("x2", "y2")), "Row.spot.x and Row.spot");
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    @TckTest
    void ac_wrt_53_an_update_naming_a_nested_or_composite_foreign_key_twice_is_mq1602_in_either_order(
            TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);

            refusedUpdate(p, u -> u.setNull(BUYER).set(BUYER_CODE, "c3"), "Row.place.buyer and Row.place.buyer.code");
            refusedUpdate(p, u -> u.set(BUYER_CODE, "c3").setNull(BUYER), "Row.place.buyer.code and Row.place.buyer");
            refusedUpdate(p, u -> u.setNull(PART).set(PART_A, "a2"), "Row.part and Row.part.id.a");
            refusedUpdate(p, u -> u.set(PART_A, "a2").setNull(PART), "Row.part.id.a and Row.part");
            refusedUpdate(p, u -> u.setNull(LOT).set(LOT_A, "a2"), "Row.lot and Row.lot.a");
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    @TckTest
    void ac_wrt_53_two_components_two_attributes_and_names_sharing_a_text_prefix_stay_distinct(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);
            write(p, u -> u.set(PART_A, "a2").set(PART_B, "b2").set(LOT_A, "a2").set(LOT_B, "b2").set(CITY, "Bergen")
                    .set(ZIP, "5003").set(SPOT_X, "x2").set(SPOT_Y, "y2"));
            assertThat(p.rows(ROWS)).containsExactly("1|NEW|Bergen|5003|c1|c1|c1|x2|y2|a2|b2|a2|b2|1");

            seed(p);
            write(p, u -> u.set(PART, new PartId("a2", "b2")).set(PARTNER, "c2").set(BUYER_CODE, "c2")
                    .set(AGENT_CODE, "c3").setNull(LOT));
            assertThat(p.rows(ROWS)).containsExactly("1|NEW|Oslo|0150|c2|c3|c2|x1|y1|a2|b2|null|null|1");

            seed(p);
            var update = update(u -> u.set(PART, new PartId("a2", "b2")).set(PARTNER, "c2").set(CITY, "Bergen")
                    .set(ZIP, "5003"));
            assertThat(execute(p, executor -> executor.update(update))).isEqualTo(1);
            assertThat(p.rows(ROWS)).containsExactly("1|NEW|Bergen|5003|c1|c1|c2|x1|y1|a2|b2|a1|b1|1");
        }
    }

    // ---- AC-WRT-53: a key column's foreign key

    @TckTest
    void ac_wrt_53_a_do_update_assigning_part_of_the_key_columns_foreign_key_is_mq1804(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);

            var byBuyer = InsertColumns.<Row, Shipment>of(ROOT).addKey(ID, Row::id)
                    .add(BUYER, row -> new Customer("c1"));
            refused(p, byBuyer, BUYER, u -> u.setNull(BUYER_CODE), "Row.place.buyer.code: doUpdate(...) assigns a "
                    + "column that the key column Row.place.buyer names too");
            var byPart = InsertColumns.<Row, Shipment>of(ROOT).addKey(ID, Row::id)
                    .add(PART, row -> new PartId("a1", "b1"));
            refused(p, byPart, PART, u -> u.setNull(PART_B), "Row.part.id.b: doUpdate(...) assigns a column that the "
                    + "key column Row.part names too");
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    // ---- AC-WRT-53: the where of a conflict update

    @TckTest
    void ac_wrt_53_a_conflict_where_reads_the_stored_nested_or_composite_foreign_key(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            // MySQL renders the where into each assignment, and reads the columns the earlier ones wrote
            written(p, u -> u.setNull(BUYER_CODE).set(STATUS, "PAID").where(f -> f.isNotNull(BUYER)),
                    "1|PAID|Oslo|0150|null|c1|c1|x1|y1|a1|b1|a1|b1|1");
            written(p, u -> u.setNull(AGENT_CODE).set(STATUS, "PAID").where(f -> f.isNotNull(AGENT)),
                    "1|PAID|Oslo|0150|c1|null|c1|x1|y1|a1|b1|a1|b1|1");
            // one component assigned, so the other assignments go before it
            written(p, "part_b = null", u -> u.setNull(PART_A).set(STATUS, "PAID").where(f -> f.isNotNull(PART_ENTITY)),
                    "1|PAID|Oslo|0150|c1|c1|c1|x1|y1|null|null|a1|b1|1");
            written(p, "lot_b = null", u -> u.setNull(LOT_A).set(STATUS, "PAID").where(f -> f.isNotNull(LOT)),
                    "1|PAID|Oslo|0150|c1|c1|c1|x1|y1|a1|b1|null|null|1");
            written(p, "y = null", u -> u.setNull(SPOT_X).set(STATUS, "PAID").where(f -> f.isNotNull(SPOT)),
                    "1|PAID|Oslo|0150|c1|c1|c1|null|null|a1|b1|a1|b1|1");
        }
    }

    @TckTest
    void ac_wrt_53_a_conflict_where_reading_two_assigned_components_is_mq1804_as_for_any_two_columns(
            TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);

            refused(p, u -> u.setNull(PART_A).setNull(PART_B).set(STATUS, "PAID").where(f -> f.isNotNull(PART_ENTITY)),
                    "reads [part.id.a, part.id.b], which the update also assigns");
            refused(p, u -> u.setNull(LOT_A).setNull(LOT_B).set(STATUS, "PAID").where(f -> f.isNotNull(LOT)),
                    "reads [lot.a, lot.b], which the update also assigns");
            // one assignment that writes both columns, one after the other: named, with the way out
            refused(p, u -> u.set(PART, new PartId("a2", "b2")).where(f -> f.isNotNull(PART_ENTITY)),
                    "assigns part as a whole, which writes several columns, [part.id.a, part.id.b], and its where "
                            + "reads part or part of it");
            refused(p, u -> u.set(SPOT, new Spot("x2", "y2")).set(STATUS, "PAID").where(f -> f.eq(SPOT_X, "x1")),
                    "assigns spot as a whole, which writes several columns, [spot.x, spot.y], and its where reads "
                            + "spot or part of it");
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    /** The way out the message of a whole embeddable's assignment names. */
    @TckTest
    void ac_wrt_53_an_embeddables_attributes_assigned_one_by_one_run_under_a_where_reading_one(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            written(p, u -> u.set(SPOT_X, "x2").set(SPOT_Y, "y2").set(STATUS, "PAID").where(f -> f.eq(SPOT_X, "x1")),
                    "1|PAID|Oslo|0150|c1|c1|c1|x2|y2|a1|b1|a1|b1|1");
            // the new value does not match, only the stored one counts
            written(p, u -> u.set(SPOT_X, "x2").set(SPOT_Y, "y2").set(STATUS, "PAID").where(f -> f.eq(SPOT_X, "x2")),
                    SEEDED);
        }
    }

    // ---- AC-WRT-39: a write assignment on an attribute of an embeddable the definition sets

    /** Beside the whole {@code spot} and {@code outer.inner} set, {@code outer.o} and {@code place.city} are not. */
    @TckTest
    void ac_wrt_39_an_assignment_is_skipped_only_where_the_definition_sets_its_whole_embeddable(TckDatabase db) {
        var config = ModelQueryConfig.defaults().writeAssignments(Stream.of("spot.x", "outer.inner.p", "outer.o",
                "place.city").map(path -> WriteAssignment.of(Shipment.class, path, String.class,
                        WriteKind.INSERT_AND_UPDATE, () -> "assigned")).toList());
        var spot = new Spot("x2", "y2");
        var inner = new Inner("p2", "q2");
        var updated = "1|assigned|0150|x2|y2|p2|q2|assigned|1";
        try (InsertProbes p = open(db)) {
            seed(p);
            execute(p, config, executor -> executor.update(update(u -> u.set(SPOT, spot).set(INNER, inner))));
            assertThat(p.rows(EMBEDDED_ROWS)).containsExactly(updated);

            seed(p);
            execute(p, config, executor -> executor.update(ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
                    .set(SPOT, spot).set(INNER, inner).whereKey(1L).throughEntities().build()));
            assertThat(p.rows(EMBEDDED_ROWS)).containsExactly(updated);

            seed(p);
            var columns = InsertColumns.<Row, Shipment>of(ROOT).addKey(ID, Row::id)
                    .add(SPOT, row -> new Spot("x3", "y3")).add(INNER, row -> new Inner("p3", "q3"));
            execute(p, config, executor -> executor.insert(ValuesInsert.builder(columns, Long.class,
                    List.of(new Row(1L, "NEW"), new Row(2L, "NEW"))).onConflict(ID)
                    .doUpdate(u -> u.set(SPOT, spot).set(INNER, inner)).anyUniqueKey().build()));
            execute(p, config, executor -> executor.persist(ModelPersist.of(columns, Long.class, new Row(3L, "NEW"))));
            assertThat(p.rows(EMBEDDED_ROWS)).containsExactly(updated, "2|assigned|null|x3|y3|p3|q3|assigned|0",
                    "3|assigned|null|x3|y3|p3|q3|assigned|0");
        }
    }

    // ---- fixtures

    private static InsertProbes open(TckDatabase db) {
        return InsertProbes.withRoots(db, Customer.class, Part.class, Lot.class, Shipment.class);
    }

    private static ModelUpdate<Shipment, Row> update(
            Function<ModelUpdate.Builder<Shipment, Long, Row>, ModelUpdate.Builder<Shipment, Long, Row>> set) {
        return set.apply(ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))).whereKey(1L).build();
    }

    /** Row 1 again, so {@code clause} updates it. */
    private static ModelInsert<Shipment, Row> upsert(Clause clause) {
        return upsert(InsertColumns.<Row, Shipment>of(ROOT).addKey(ID, Row::id).add(STATUS, Row::status), ID, clause);
    }

    private static ModelInsert<Shipment, Row> upsert(InsertColumns<Row, Shipment> columns,
            ColumnField<Row, Shipment, ?> key, Clause clause) {
        return ValuesInsert.builder(columns, Long.class, List.of(new Row(1L, "INCOMING"))).onConflict(key)
                .doUpdate(clause).anyUniqueKey().build();
    }

    /** Writes {@code clause} over the seeded row 1, which then reads {@code row}. */
    private static void written(InsertProbes p, Clause clause, String row) {
        seed(p);
        write(p, clause);
        assertThat(p.rows(ROWS)).containsExactly(row);
    }

    /** As {@link #written(InsertProbes, Clause, String)}, row 1 first changed by {@code change}. */
    private static void written(InsertProbes p, String change, Clause clause, String row) {
        seed(p);
        p.jdbc("update mq_shipment set " + change);
        write(p, clause);
        assertThat(p.rows(ROWS)).containsExactly(row);
    }

    private static void write(InsertProbes p, Clause clause) {
        execute(p, executor -> executor.insert(upsert(clause)));
    }

    private static void twice(InsertProbes p, Clause clause, String columns) {
        refused(p, clause, columns + ": doUpdate(...) assigns one column twice");
    }

    private static void refused(InsertProbes p, Clause clause, String message) {
        refused(p, executor -> executor.insert(upsert(clause)), MqCode.MQ1804, message);
    }

    private static void refused(InsertProbes p, InsertColumns<Row, Shipment> columns,
            ColumnField<Row, Shipment, ?> key, Clause clause, String message) {
        refused(p, executor -> executor.insert(upsert(columns, key, clause)), MqCode.MQ1804, message);
    }

    private static void refusedUpdate(InsertProbes p,
            Function<ModelUpdate.Builder<Shipment, Long, Row>, ModelUpdate.Builder<Shipment, Long, Row>> set,
            String columns) {
        refused(p, executor -> executor.update(update(set)), MqCode.MQ1602, columns + ": both assign one column");
    }

    private static void refused(InsertProbes p, ToLongFunction<ModelQueryExecutor<Shipment>> work, MqCode code,
            String message) {
        assertThatThrownBy(() -> execute(p, work))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.getMessage()).contains(message);
                });
        assertThat(p.statements()).isEmpty();
    }

    private static long execute(InsertProbes p, ToLongFunction<ModelQueryExecutor<Shipment>> work) {
        return execute(p, ModelQueryConfig.defaults(), work);
    }

    private static long execute(InsertProbes p, ModelQueryConfig config,
            ToLongFunction<ModelQueryExecutor<Shipment>> work) {
        p.forget();
        return p.factory().fromTransaction(session -> work.applyAsLong(
                ModelQueryExecutor.create(session, Shipment.class, config)));
    }

    private static void seed(InsertProbes p) {
        for (String table : List.of("mq_shipment", "mq_customer", "mq_part", "mq_lot")) {
            p.jdbc("delete from " + table);
        }
        p.jdbc("insert into mq_customer (code) values ('c1'), ('c2'), ('c3')");
        p.jdbc("insert into mq_part (a, b) values ('a1', 'b1'), ('a2', 'b2')");
        p.jdbc("insert into mq_lot (a, b) values ('a1', 'b1'), ('a2', 'b2')");
        p.jdbc("insert into mq_shipment (id, status, city, zip, buyer_code, agent_code, partner_code, x, y, part_a, "
                + "part_b, lot_a, lot_b, p, q, o, version) values (1, 'NEW', 'Oslo', '0150', 'c1', 'c1', 'c1', 'x1', "
                + "'y1', 'a1', 'b1', 'a1', 'b1', 'p1', 'q1', 'o1', 0)");
    }

    record Row(Long id, String status) {}

    @Entity
    @Table(name = "mq_customer")
    static class Customer {
        @Id String code;

        Customer() {}

        Customer(String code) {
            this.code = code;
        }
    }

    @Embeddable
    record PartId(String a, String b) implements Serializable {}

    @Entity
    @Table(name = "mq_part")
    static class Part {
        @EmbeddedId PartId id;
    }

    static class LotId implements Serializable {
        String a;
        String b;

        @Override
        public boolean equals(Object other) {
            return other instanceof LotId id && Objects.equals(a, id.a) && Objects.equals(b, id.b);
        }

        @Override
        public int hashCode() {
            return Objects.hash(a, b);
        }
    }

    @Entity
    @IdClass(LotId.class)
    @Table(name = "mq_lot")
    static class Lot {
        @Id String a;
        @Id String b;
    }

    @Embeddable
    static class Zone {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "agent_code")
        Customer agent;
    }

    @Embeddable
    static class Place {
        String city;
        String zip;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "buyer_code", unique = true)
        Customer buyer;

        @Embedded
        Zone zone;
    }

    @Embeddable
    static class Spot {
        String x;
        String y;

        Spot() {}

        Spot(String x, String y) {
            this.x = x;
            this.y = y;
        }
    }

    @Embeddable
    static class Inner {
        String p;
        String q;

        Inner() {}

        Inner(String p, String q) {
            this.p = p;
            this.q = q;
        }
    }

    @Embeddable
    static class Outer {
        @Embedded Inner inner;
        String o;
    }

    @Entity
    @Table(name = "mq_shipment", uniqueConstraints = @UniqueConstraint(columnNames = {"part_a", "part_b"}))
    static class Shipment {
        @Id Long id;

        String status;

        @Embedded
        Place place;

        @Embedded
        Spot spot;

        @Embedded
        Outer outer;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "partner_code")
        Customer partner;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "part_a", referencedColumnName = "a"),
            @JoinColumn(name = "part_b", referencedColumnName = "b")
        })
        Part part;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "lot_a", referencedColumnName = "a"),
            @JoinColumn(name = "lot_b", referencedColumnName = "b")
        })
        Lot lot;

        @Version
        Integer version;
    }
}
