package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.Assignment;
import com.rey.modelquery.core.Changes;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ConflictUpdate;
import com.rey.modelquery.core.Expr;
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
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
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
import jakarta.persistence.criteria.JoinType;
import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;
import org.hibernate.annotations.SoftDelete;

/**
 * Every write of a to-one by its target's id, inside an embeddable, nested or not, and at the root: a plain id, an
 * {@code @IdClass}, one with a to-one part among them, and an {@code @EmbeddedId}; and of one inside an embeddable by
 * its entity. Each stores the target's key in the root's foreign key columns, read back by JDBC, or is refused before
 * any statement, alike on every vendor and both Hibernate lines (spec api/14 R-WRT-13, R-WRT-14, R-WRT-27, R-WRT-30,
 * R-WRT-34, R-WRT-39, D-422).
 */
class ToOneByIdWriteTest {

    private static final TableField<Delivery, Delivery> ROOT = TableField.root(Delivery.class);
    private static final ColumnField<Row, Delivery, Long> ID = column("id", Long.class);
    private static final ColumnField<Row, Delivery, String> STATUS = column("status", String.class);
    private static final ColumnField<Row, Delivery, Long> NEXT_ID = column("nextId", Long.class);
    private static final ColumnField<Row, Delivery, Long> TRADER_ID = column("traderId", Long.class);
    private static final ColumnField<Row, Delivery, Long> BUYER_ID = column("place.buyer", Long.class);
    private static final ColumnField<Row, Delivery, Trader> BUYER = column("place.buyer", Trader.class);
    private static final ColumnField<Row, Delivery, Trader> AGENT = column("place.agent", Trader.class);
    private static final ColumnField<Row, Delivery, Long> AGENT_ID = column("place.agent", Long.class);
    private static final ColumnField<Row, Delivery, Long> HIDDEN_ID = column("place.hidden", Long.class);
    private static final ColumnField<Row, Delivery, Hidden> HIDDEN = column("place.hidden", Hidden.class);
    private static final ColumnField<Row, Delivery, Long> ROOT_HIDDEN_ID = column("hidden", Long.class);
    private static final ColumnField<Row, Delivery, Trader> GHOST = column("place.ghost", Trader.class);
    private static final ColumnField<Row, Delivery, BatchKey> BATCH_ID = column("batch", BatchKey.class);
    private static final ColumnField<Row, Delivery, Batch> PLACE_BATCH = column("place.batch", Batch.class);
    private static final ColumnField<Row, Delivery, BatchKey> PLACE_BATCH_ID = column("place.batch", BatchKey.class);
    private static final ColumnField<Row, Delivery, GradeKey> GRADE_ID = column("grade", GradeKey.class);
    private static final ColumnField<Row, Delivery, Grade> PLACE_GRADE = column("place.grade", Grade.class);
    private static final ColumnField<Row, Delivery, GradeKey> PLACE_GRADE_ID = column("place.grade", GradeKey.class);
    private static final ColumnField<Row, Delivery, RackKey> RACK_ID = column("rack", RackKey.class);

    /** A delivery's columns; every write here leaves {@code partner_id} as it was. */
    private static final List<String> COLUMNS = List.of("id", "status", "buyer_id", "agent_code", "keeper_id",
            "place_serial", "place_plant", "place_level", "place_family", "bay_x", "bay_y", "hidden_id", "ghost_id",
            "partner_id", "batch_serial", "batch_plant", "grade_level", "grade_family", "rack_serial", "rack_plant",
            "rack_slot", "root_hidden_id", "version");

    /** A to-one column, a key to write and the foreign key columns that then hold it, in {@link #COLUMNS}' terms. */
    private record Target<C>(ColumnField<Row, Delivery, C> column, C value, Map<String, Object> stored) {

        @Override
        public String toString() {
            return column.name() + " as a " + column.type().getSimpleName();
        }
    }

    private static final Target<Long> KEEPER_BY_ID = new Target<>(column("place.zone.keeper", Long.class), 2L,
            Map.of("keeper_id", 2));
    private static final Target<Long> BUYER_BY_ID = new Target<>(BUYER_ID, 2L, Map.of("buyer_id", 2));

    /** To-ones whose foreign key is one column holding the target's id. */
    private static final List<Target<Long>> SINGLE = List.of(BUYER_BY_ID, KEEPER_BY_ID);

    /** To-ones whose foreign key holds each part of a composite id. */
    private static final List<Target<?>> COMPOSITE = List.of(
            new Target<>(PLACE_BATCH_ID, new BatchKey(2L, "p2"), Map.of("place_serial", 2, "place_plant", "p2")),
            new Target<>(PLACE_GRADE_ID, new GradeKey(2L, "f2"), Map.of("place_level", 2, "place_family", "f2")),
            new Target<>(BATCH_ID, new BatchKey(2L, "p2"), Map.of("batch_serial", 2, "batch_plant", "p2")),
            new Target<>(GRADE_ID, new GradeKey(2L, "f2"), Map.of("grade_level", 2, "grade_family", "f2")),
            new Target<>(RACK_ID, new RackKey(new BatchKey(2L, "p2"), 3L),
                    Map.of("rack_serial", 2, "rack_plant", "p2", "rack_slot", 3)));

    /** To-ones inside an embeddable, by the entity; trader 3 has the code 4. */
    private static final List<Target<?>> ENTITIES = List.of(
            new Target<>(BUYER, new Trader(2L, 1L), Map.of("buyer_id", 2)),
            new Target<>(column("place.zone.keeper", Trader.class), new Trader(2L, 1L), Map.of("keeper_id", 2)),
            new Target<>(AGENT, new Trader(3L, 4L), Map.of("agent_code", 4)),
            new Target<>(PLACE_BATCH, new Batch(2L, "p2"), Map.of("place_serial", 2, "place_plant", "p2")),
            new Target<>(PLACE_GRADE, new Grade(new GradeKey(2L, "f2")),
                    Map.of("place_level", 2, "place_family", "f2")));

    /** The foreign key references two columns that are not the target's id; no path below it names them. */
    private static final Target<Bay> BAY = new Target<>(column("place.bay", Bay.class), new Bay(3L, 2L, 4L),
            Map.of("bay_x", 2, "bay_y", 4));

    /** The foreign key references the code, so an id is written through a reference to its target. */
    private static final Target<Long> AGENT_BY_ID = new Target<>(AGENT_ID, 3L, Map.of("agent_code", 4));

    @SafeVarargs
    private static List<Target<?>> all(List<? extends Target<?>>... targets) {
        return Stream.of(targets).<Target<?>>flatMap(List::stream).toList();
    }

    private static <T> ColumnField<Row, Delivery, T> column(String name, Class<T> type) {
        return ColumnField.of(Row.class, ROOT, name, type);
    }

    // ---- AC-WRT-57: ModelUpdate

    @TckTest
    void ac_wrt_57_a_bulk_update_writes_a_to_one_by_id_or_by_its_entity(TckDatabase db) {
        for (boolean inline : new boolean[] {false, true}) {
            try (InsertProbes p = open(db, inline)) {
                for (Target<?> target : all(SINGLE, COMPOSITE, ENTITIES, List.of(AGENT_BY_ID))) {
                    updated(p, target, false);
                }
                var bay = BAY.column();
                changed(p, BAY, BAY.stored(), "complete bay", update(b -> b.set(bay, BAY.value()), false));
                managedBay(p, false, value -> update(b -> b.set(bay, value), false));
                managedBay(p, false, value -> update(b -> b.set(new OneChange<>(bay, value)), false));
                changed(p, BAY, nulls(BAY), "setNull", update(b -> b.setNull(bay), false));
            }
        }
    }

    @TckTest
    void ac_wrt_57_an_update_through_entities_writes_a_to_one_by_id_or_by_its_entity(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            for (Target<?> target : all(SINGLE, COMPOSITE, ENTITIES, List.of(AGENT_BY_ID, BAY))) {
                updated(p, target, true);
            }
        }
    }

    private static <C> void updated(InsertProbes p, Target<C> target, boolean entities) {
        changed(p, target, target.stored(), "set", update(b -> b.set(target.column(), target.value()), entities));
        changed(p, target, target.stored(), "a change set",
                update(b -> b.set(new OneChange<>(target.column(), target.value())), entities));
        changed(p, target, nulls(target), "setNull", update(b -> b.setNull(target.column()), entities));
    }

    @TckTest
    void ac_wrt_57_an_update_expression_writes_a_to_one_in_an_embeddable_by_id(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            for (Target<Long> target : SINGLE) {
                changed(p, target, target.stored(), "setExpression",
                        update(b -> b.setExpression(target.column(), (stored, cb) -> cb.sum(stored, 1L)), false));
            }
            refused(p, update(b -> b.setExpression(AGENT_ID, (stored, cb) -> stored), false), MqCode.MQ1004,
                    "Row.place.agent");
        }
    }

    @TckTest
    void ac_wrt_57_an_update_draws_a_to_one_in_an_embeddable_from_a_sequence(TckDatabase db) {
        InsertProbes.assumeSequences(db);
        try (InsertProbes p = open(db, false)) {
            for (Target<Long> target : SINGLE) {
                p.jdbc("drop sequence if exists mq_delivery_seq");
                p.jdbc("create sequence mq_delivery_seq start with 2");
                changed(p, target, target.stored(), "setExpression of a sequence",
                        update(b -> b.setExpression(target.column(), Expr.nextval("mq_delivery_seq")), false));
                p.jdbc("drop sequence mq_delivery_seq");
            }
        }
    }

    /** Joined where a statement reads it, but rendered as its foreign key where one assigns it. */
    @TckTest
    void ac_wrt_57_an_update_writes_a_to_one_whose_missing_target_is_ignored(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            var stored = Map.<String, Object>of("ghost_id", 2);
            for (Target<?> target : List.of(new Target<>(GHOST, new Trader(2L, 1L), stored),
                    new Target<>(column("place.ghost", Long.class), 2L, stored))) {
                updated(p, target, false);
                updated(p, target, true);
            }
        }
    }

    /** Hibernate 6 renders one column of an entity path for each: {@code place_serial = place_plant}. */
    @TckTest
    void ac_wrt_57_an_update_expression_of_a_to_one_with_several_columns_takes_its_entity(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            for (Target<?> target : all(COMPOSITE, List.of(ENTITIES.get(3), ENTITIES.get(4), BAY))) {
                if (COMPOSITE.contains(target)) {
                    refused(p, selfAssigned(target), MqCode.MQ1001, "declared");
                } else if (target == BAY || InsertProbes.hibernateMajor() == 6) {
                    refused(p, selfAssigned(target), MqCode.MQ1609, "foreign key has several columns");
                } else {
                    changed(p, target, Map.of(), "setExpression", selfAssigned(target));
                }
            }
        }
    }

    private static <C> ToLongFunction<ModelQueryExecutor<Delivery>> selfAssigned(Target<C> target) {
        return update(b -> b.setExpression(target.column(), (stored, cb) -> stored), false);
    }

    /** The provider renders such a to-one by the id of the target's join, as the root's own id. */
    @TckTest
    void ac_wrt_57_a_bulk_update_of_a_to_one_the_provider_always_joins_is_mq1004(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            for (ColumnField<Row, Delivery, Long> column : List.of(HIDDEN_ID, ROOT_HIDDEN_ID)) {
                refused(p, update(b -> b.set(column, 2L), false), MqCode.MQ1004, column.toString());
                refused(p, update(b -> b.setNull(column), false), MqCode.MQ1004, column.toString());
                refused(p, update(b -> b.setExpression(column, (stored, cb) -> stored), false), MqCode.MQ1004,
                        column.toString());
            }
            refused(p, update(b -> b.set(HIDDEN, new Hidden(2L)), false), MqCode.MQ1004, HIDDEN.toString());

            var byId = new Target<>(HIDDEN_ID, 2L, Map.of("hidden_id", 2));
            changed(p, byId, byId.stored(), "set", update(b -> b.set(HIDDEN_ID, 2L), true));
        }
    }

    // ---- AC-WRT-57: insert-values

    @TckTest
    void ac_wrt_57_an_insert_writes_a_to_one_by_id_or_by_its_entity(TckDatabase db) {
        for (boolean inline : new boolean[] {false, true}) {
            try (InsertProbes p = open(db, inline)) {
                for (Target<?> target : all(SINGLE, COMPOSITE, ENTITIES)) {
                    inserted(p, target);
                }
                var bay = BAY.column();
                added(p, BAY, BAY.stored(), "complete bay", x -> x.insert(rows(KEY).set(bay, BAY.value()).build()));
                managedBay(p, true, value -> x -> x.insert(rows(KEY.add(bay, r -> value)).build()));
                managedBay(p, true, value -> x -> x.insert(rows(KEY).set(bay, value).build()));
                added(p, BAY, Map.of(), "a null column", x -> x.insert(rows(KEY.add(bay, r -> null)).build()));
            }
        }
    }

    private static void managedBay(InsertProbes p, boolean insert,
            Function<Bay, ToLongFunction<ModelQueryExecutor<Delivery>>> work) {
        seed(p);
        p.factory().inTransaction(session -> {
            Bay bay = session.find(Bay.class, 3L);
            p.forget();
            var executor = ModelQueryExecutor.create(session, Delivery.class, ModelQueryConfig.defaults());
            work.apply(bay).applyAsLong(executor);
        });
        assertThat(p.statements()).singleElement().asString().contains("bay_x", "bay_y");
        if (insert) {
            assertRow(p, BAY, BAY.stored(), "managed bay");
        } else {
            assertChanged(p, BAY, BAY.stored(), "managed bay");
        }
    }

    private static <C> void inserted(InsertProbes p, Target<C> target) {
        added(p, target, target.stored(), "a column", x -> x.insert(rows(KEY.add(target.column(), r -> target.value()))
                .build()));
        added(p, target, Map.of(), "a null column", x -> x.insert(rows(KEY.add(target.column(), r -> null)).build()));
        added(p, target, target.stored(), "set", x -> x.insert(rows(KEY).set(target.column(), target.value())
                .build()));
    }

    /** Rows of a composite key share one statement, a {@code null} key among them. */
    @TckTest
    void ac_wrt_57_an_insert_writes_the_composite_key_of_each_row(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            seed(p);
            var keys = new BatchKey[] {new BatchKey(1L, "p2"), null, new BatchKey(2L, "p1")};
            var columns = KEY.add(PLACE_BATCH_ID, row -> keys[(int) (row.id() - 10)]);

            assertThat(execute(p, x -> x.insert(ValuesInsert.builder(columns, Long.class,
                    List.of(new Row(10L), new Row(11L), new Row(12L))).build()))).isEqualTo(3);

            assertThat(p.statements()).hasSize(1);
            assertThat(p.rows("select id, place_serial, place_plant from mq_delivery where id >= 10 order by id"))
                    .containsExactly("10|1|p2", "11|null|null", "12|2|p1");
        }
    }

    @TckTest
    void ac_wrt_57_an_insert_expression_writes_a_to_one_in_an_embeddable_by_id(TckDatabase db) {
        InsertProbes.assumeSequences(db);
        try (InsertProbes p = open(db, false)) {
            for (Target<Long> target : SINGLE) {
                p.jdbc("drop sequence if exists mq_delivery_seq");
                p.jdbc("create sequence mq_delivery_seq start with 2");
                added(p, target, target.stored(), "setExpression",
                        x -> x.insert(rows(KEY).setExpression(target.column(), Expr.nextval("mq_delivery_seq"))
                                .build()));
                p.jdbc("drop sequence mq_delivery_seq");
                p.jdbc("create sequence mq_delivery_seq start with 2");
                added(p, target, target.stored(), "an insert-select's setExpression",
                        x -> x.insert(copy(KEY, m -> m.setExpression(target.column(),
                                Expr.nextval("mq_delivery_seq")))));
                p.jdbc("drop sequence mq_delivery_seq");
            }
        }
    }

    @TckTest
    void ac_wrt_57_an_insert_expression_of_a_to_one_with_several_columns_is_mq1609(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            for (Target<?> target : COMPOSITE) {
                severalByExpression(p, target);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <C> void severalByExpression(InsertProbes p, Target<C> target) {
        var one = Expr.<Row, C>function("mq_key", (Class<C>) target.column().type());
        refused(p, x -> x.insert(rows(KEY).setExpression(target.column(), one).build()), MqCode.MQ1609,
                "whose foreign key has several columns");
        refused(p, x -> x.insert(copy(KEY, m -> m.setExpression(target.column(), one))), MqCode.MQ1609,
                "whose foreign key has several columns");
    }

    /** The foreign key holds another attribute, or the provider joins the target: neither takes the id itself. */
    @TckTest
    void ac_wrt_57_an_insert_by_an_id_that_the_foreign_key_does_not_hold_is_mq1801(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            notHeld(p, AGENT_ID, 3L, "assign Delivery.place.agent.code");
            notHeld(p, column("place.bay", Long.class), 3L, "Delivery.place.bay");
            notHeld(p, HIDDEN_ID, 2L, "Delivery.place.hidden");
            notHeld(p, ROOT_HIDDEN_ID, 2L, "Delivery.hidden");
            notHeld(p, HIDDEN, new Hidden(2L), "Delivery.place.hidden");
            notHeld(p, GHOST, new Trader(2L, 1L), "Delivery.place.ghost");

            // The way out the refusal names
            var byCode = new Target<>(column("place.agent.code", Long.class), 4L, Map.of("agent_code", 4));
            inserted(p, byCode);
        }
    }

    /** Each part of a key is a bind, so three rows of an id, a two-column key and a version do not fit nine. */
    @TckTest
    void ac_wrt_57_an_insert_splits_its_rows_by_the_columns_of_a_composite_key(TckDatabase db) {
        var config = ModelQueryConfig.defaults()
                .vendorProfiles(List.of(InsertValuesTest.limited(db, 9, 1_000)));
        try (InsertProbes p = open(db, false)) {
            var rows = LongStream.range(10, 15).mapToObj(Row::new).toList();
            for (var insert : List.of(
                    ValuesInsert.builder(KEY.add(PLACE_BATCH_ID, r -> new BatchKey(2L, "p2")), Long.class, rows),
                    ValuesInsert.builder(KEY, Long.class, rows).set(PLACE_BATCH_ID, new BatchKey(2L, "p2")))) {
                seed(p);
                p.forget();
                assertThat(p.factory().<Long>fromTransaction(session -> ModelQueryExecutor.create(session,
                        Delivery.class, config).insert(insert.build()))).isEqualTo(5);
                assertThat(p.statements()).hasSize(3);
                assertThat(p.rows("select count(*) from mq_delivery where id >= 10 and place_serial = 2 "
                        + "and place_plant = 'p2'")).containsExactly("5");
            }
        }
    }

    /** The key's columns are a unique constraint, so a row of a stored key updates it. */
    @TckTest
    void ac_wrt_57_a_composite_key_is_a_conflict_key(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            var first = new Target<>(BATCH_ID, new BatchKey(1L, "p1"), Map.of("status", "PAID"));
            changed(p, first, first.stored(), "onConflict", x -> x.insert(ValuesInsert.builder(
                    KEY.add(BATCH_ID, r -> first.value()), Long.class, List.of(new Row(10L))).onConflict(BATCH_ID)
                    .doUpdate(u -> u.set(STATUS, "PAID")).anyUniqueKey().build()));
            assertThat(p.rows("select count(*) from mq_delivery")).containsExactly("2");
        }
    }

    private static <C> void notHeld(InsertProbes p, ColumnField<Row, Delivery, C> column, C value, String message) {
        refused(p, x -> x.insert(rows(KEY.add(column, r -> value)).build()), MqCode.MQ1801, message);
        refused(p, x -> x.insert(rows(KEY).set(column, value).build()), MqCode.MQ1801, message);
        refused(p, x -> x.insert(copy(KEY, m -> m.set(column, value))), MqCode.MQ1801, message);
        if (column.type() == Long.class) {
            refused(p, x -> x.insert(copy(KEY.add(column, r -> value), m -> m.map((ColumnField<Row, Delivery, Long>)
                    (ColumnField<Row, Delivery, ?>) column, TRADER_ID))), MqCode.MQ1801, message);
        }
    }

    // ---- AC-WRT-57: insert-select

    @TckTest
    void ac_wrt_57_an_insert_select_writes_a_to_one_by_id_or_by_its_entity(TckDatabase db) {
        for (boolean inline : new boolean[] {false, true}) {
            try (InsertProbes p = open(db, inline)) {
                for (Target<Long> target : SINGLE) {
                    added(p, target, target.stored(), "map", x -> x.insert(
                            copy(KEY.add(target.column(), r -> null), m -> m.map(target.column(), TRADER_ID))));
                }
                for (Target<?> target : all(ENTITIES, List.of(BAY))) {
                    mapped(p, target);
                }
                for (Target<?> target : all(SINGLE, COMPOSITE)) {
                    selectedConstant(p, target);
                }
            }
        }
    }

    private static <C> void mapped(InsertProbes p, Target<C> target) {
        added(p, target, target.stored(), "map", x -> x.insert(
                copy(KEY.add(target.column(), r -> null), m -> m.map(target.column(), target.column()))));
    }

    private static <C> void selectedConstant(InsertProbes p, Target<C> target) {
        added(p, target, target.stored(), "an insert-select's set",
                x -> x.insert(copy(KEY, m -> m.set(target.column(), target.value()))));
    }

    /** An embeddable of the source holds the key an {@code @EmbeddedId} target's foreign key takes. */
    @TckTest
    void ac_wrt_57_an_insert_select_copies_an_embeddable_into_a_to_one_by_its_embedded_id(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            var spare = column("spare", GradeKey.class);
            for (var column : List.of(PLACE_GRADE_ID, GRADE_ID)) {
                String prefix = column == GRADE_ID ? "grade" : "place";
                var target = new Target<>(column, null, Map.of(prefix + "_level", 2, prefix + "_family", "f2"));
                added(p, target, target.stored(), "map",
                        x -> x.insert(copy(KEY.add(column, r -> null), m -> m.map(column, spare))));
            }
        }
    }

    /** The source is read by the provider's select, where a constant is one value and an entity none. */
    @TckTest
    void ac_wrt_57_an_insert_select_constant_by_entity_is_mq1801(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            for (Target<?> target : ENTITIES) {
                constantByEntity(p, target);
            }
        }
    }

    private static <C> void constantByEntity(InsertProbes p, Target<C> target) {
        refused(p, x -> x.insert(copy(KEY, m -> m.set(target.column(), target.value()))), MqCode.MQ1801,
                "set it by its target's id");
    }

    /** {@code agent}'s foreign key holds a trader's code and {@code buyer}'s an id, so neither copies the other. */
    @TckTest
    void ac_wrt_57_an_insert_select_between_to_ones_of_unlike_foreign_keys_is_mq1801(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            refused(p, x -> x.insert(copy(KEY.add(AGENT, r -> null), m -> m.map(AGENT, BUYER))), MqCode.MQ1801,
                    "Row.place.agent: mapped from Row.place.buyer");
            refused(p, x -> x.insert(copy(KEY.add(BUYER, r -> null), m -> m.map(BUYER, AGENT))), MqCode.MQ1801,
                    "Row.place.buyer: mapped from Row.place.agent");
            var partner = column("partner", Trader.class);
            refused(p, x -> x.insert(copy(KEY.add(AGENT, r -> null), m -> m.map(AGENT, partner))), MqCode.MQ1801,
                    "Row.place.agent: mapped from Row.partner");
            refused(p, x -> x.insert(copy(KEY.add(BUYER, r -> null), m -> m.map(BUYER, GHOST))), MqCode.MQ1801,
                    "Row.place.buyer: mapped from Row.place.ghost, but the provider joins Trader");

            // Like foreign keys copy, of the root or past a join
            var buyer = new Target<>(BUYER, null, Map.of("buyer_id", 2));
            added(p, buyer, buyer.stored(), "map", x -> x.insert(copy(KEY.add(BUYER, r -> null),
                    m -> m.map(BUYER, partner))));
            var rackBatch = ColumnField.of(Row.class, TableField.join(ROOT, "rack", JoinType.LEFT), "batch",
                    Batch.class);
            var batch = new Target<>(PLACE_BATCH, null, Map.of("place_serial", 2, "place_plant", "p2"));
            added(p, batch, batch.stored(), "map", x -> x.insert(copy(KEY.add(PLACE_BATCH, r -> null),
                    m -> m.map(PLACE_BATCH, rackBatch))));
        }
    }

    // ---- AC-WRT-57: doUpdate

    @TckTest
    void ac_wrt_57_a_do_update_writes_a_to_one_by_id_or_by_its_entity(TckDatabase db) {
        for (boolean inline : new boolean[] {false, true}) {
            try (InsertProbes p = open(db, inline)) {
                for (Target<?> target : all(SINGLE, COMPOSITE, ENTITIES)) {
                    upserted(p, target);
                }
                for (Target<Long> target : SINGLE) {
                    changed(p, target, target.stored(), "doUpdate setExpression",
                            upsert(KEY, u -> u.setExpression(target.column(), (stored, in, cb) -> cb.sum(stored, 1L))));
                    changed(p, target, target.stored(), "doUpdate setExpression of the incoming row's",
                            upsert(KEY.add(target.column(), r -> target.value()),
                                    u -> u.setExpression(target.column(), (stored, in, cb) -> in)));
                }
            }
        }
    }

    private static <C> void upserted(InsertProbes p, Target<C> target) {
        changed(p, target, target.stored(), "doUpdate set",
                upsert(KEY, u -> u.set(target.column(), target.value())));
        changed(p, target, nulls(target), "doUpdate setNull", upsert(KEY, u -> u.setNull(target.column())));
        changed(p, target, target.stored(), "doUpdate setFromRow",
                upsert(KEY.add(target.column(), r -> target.value()), u -> u.setFromRow(target.column())));
    }

    /** MySQL evaluates the assignments left to right and the {@code where} in each: the to-one is written last. */
    @TckTest
    void ac_wrt_57_a_do_update_by_id_under_a_where_that_reads_the_to_one_writes_the_whole_row(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            var cleared = nulls(BUYER_BY_ID);
            cleared.put("status", "PAID");
            changed(p, BUYER_BY_ID, cleared, "doUpdate setNull under a where",
                    upsert(KEY, u -> u.setNull(BUYER_ID).set(STATUS, "PAID").where(f -> f.isNotNull(BUYER))));
            refused(p, upsert(KEY, u -> u.set(PLACE_BATCH_ID, new BatchKey(2L, "p2"))
                    .where(f -> f.isNotNull(PLACE_BATCH))), MqCode.MQ1804, "place.batch");
        }
    }

    // ---- AC-WRT-57: ModelPersist

    @TckTest
    void ac_wrt_57_a_persist_writes_a_to_one_by_id_or_by_its_entity(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            for (Target<?> target : all(SINGLE, COMPOSITE, ENTITIES, List.of(AGENT_BY_ID, BAY))) {
                persisted(p, target);
            }
        }
    }

    private static <C> void persisted(InsertProbes p, Target<C> target) {
        row(p, target, target.stored(), "persist", persist(target.column(), target.value()));
        row(p, target, Map.of(), "persist of a null", persist(target.column(), null));
    }

    private static <C> ToLongFunction<ModelQueryExecutor<Delivery>> persist(ColumnField<Row, Delivery, C> column,
            C value) {
        return x -> x.persist(ModelPersist.of(KEY.add(column, r -> value), Long.class, new Row(10L)));
    }

    // ---- AC-WRT-57: a type that is neither the target's id nor its entity

    @TckTest
    void ac_wrt_57_a_to_one_by_a_type_that_is_not_its_targets_id_is_mq1001_on_every_path(TckDatabase db) {
        try (InsertProbes p = open(db, false)) {
            for (String name : List.of("place.buyer", "place.batch", "batch")) {
                var wrong = column(name, String.class);
                String message = "Row." + name + ": writes the to-one Delivery." + name + " by id, whose type is "
                        + (name.endsWith("batch") ? "BatchKey" : "Long") + ", not String";
                refused(p, update(b -> b.set(wrong, "2"), false), MqCode.MQ1001, message);
                refused(p, update(b -> b.setNull(wrong), true), MqCode.MQ1001, message);
                refused(p, x -> x.insert(rows(KEY.add(wrong, r -> "2")).build()), MqCode.MQ1001, message);
                refused(p, x -> x.insert(rows(KEY).set(wrong, "2").build()), MqCode.MQ1001, message);
                refused(p, x -> x.insert(copy(KEY, m -> m.set(wrong, "2"))), MqCode.MQ1001, message);
                refused(p, upsert(KEY, u -> u.set(wrong, "2")), MqCode.MQ1001, message);
                refused(p, persist(wrong, "2"), MqCode.MQ1001, message);
            }
        }
    }

    // ---- fixture

    private static final InsertColumns<Row, Delivery> KEY =
            InsertColumns.<Row, Delivery>of(ROOT).addKey(ID, Row::id);

    /** An update of row 1 as {@code set} builds it. */
    private static ToLongFunction<ModelQueryExecutor<Delivery>> update(
            UnaryOperator<ModelUpdate.Builder<Delivery, Long, Row>> set, boolean entities) {
        var rows = set.apply(ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))).whereKey(1L);
        var update = entities ? rows.throughEntities().build() : rows.build();
        return x -> x.update(update);
    }

    /** Row 10, of {@code columns}. */
    private static ValuesInsert.Rows<Delivery, Long, Row> rows(InsertColumns<Row, Delivery> columns) {
        return ValuesInsert.builder(columns, Long.class, List.of(new Row(10L)));
    }

    /** Row 10, copied from row 5 with what {@code columns} and {@code map} add to its id. */
    private static ModelInsert<Delivery, Row> copy(InsertColumns<Row, Delivery> columns,
            UnaryOperator<ModelInsert.Mapping<Delivery, Row, Row>> map) {
        return map.apply(ModelInsert.select(columns, ROOT).map(ID, NEXT_ID)).where(f -> f.eq(ID, 5L)).build();
    }

    private static ToLongFunction<ModelQueryExecutor<Delivery>> upsert(InsertColumns<Row, Delivery> columns,
            Function<ConflictUpdate<Delivery, Row>, ConflictUpdate.Action<Delivery, Row>> clause) {
        var insert = ValuesInsert.builder(columns, Long.class, List.of(new Row(1L))).onConflict(ID).doUpdate(clause)
                .anyUniqueKey().build();
        return x -> x.insert(insert);
    }

    /** Runs {@code work} over the seeded rows: row 1 then differs in {@code stored} and its version alone. */
    private static void changed(InsertProbes p, Target<?> target, Map<String, ?> stored, String path,
            ToLongFunction<ModelQueryExecutor<Delivery>> work) {
        seed(p);
        execute(p, work);
        assertChanged(p, target, stored, path);
    }

    private static void assertChanged(InsertProbes p, Target<?> target, Map<String, ?> stored, String path) {
        var expected = seeded();
        expected.put("version", 1);
        expected.putAll(stored);
        assertThat(p.rows(row(1))).as("%s, %s", target, path).containsExactly(joined(expected));
    }

    /** Runs {@code work}, one statement that adds row 10: its key, its version seed and {@code stored}. */
    private static void added(InsertProbes p, Target<?> target, Map<String, ?> stored, String path,
            ToLongFunction<ModelQueryExecutor<Delivery>> work) {
        row(p, target, stored, path, work);
        assertThat(p.statements()).as("%s, %s: no row of a target is loaded", target, path).hasSize(1);
    }

    private static void row(InsertProbes p, Target<?> target, Map<String, ?> stored, String path,
            ToLongFunction<ModelQueryExecutor<Delivery>> work) {
        seed(p);
        execute(p, work);
        assertRow(p, target, stored, path);
    }

    private static void assertRow(InsertProbes p, Target<?> target, Map<String, ?> stored, String path) {
        var expected = new LinkedHashMap<String, Object>();
        COLUMNS.forEach(name -> expected.put(name, null));
        expected.put("id", 10);
        expected.put("version", 0);
        expected.putAll(stored);
        assertThat(p.rows(row(10))).as("%s, %s", target, path).containsExactly(joined(expected));
    }

    private static Map<String, Object> nulls(Target<?> target) {
        var nulls = new LinkedHashMap<String, Object>();
        target.stored().keySet().forEach(name -> nulls.put(name, null));
        return nulls;
    }

    private static void refused(InsertProbes p, ToLongFunction<ModelQueryExecutor<Delivery>> work, MqCode code,
            String message) {
        seed(p);
        assertThatThrownBy(() -> execute(p, work)).as("%s of %s", code, message)
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.getMessage()).contains(message);
                });
        assertThat(p.statements()).isEmpty();
    }

    private static long execute(InsertProbes p, ToLongFunction<ModelQueryExecutor<Delivery>> work) {
        p.forget();
        return p.factory().fromTransaction(session -> work.applyAsLong(
                ModelQueryExecutor.create(session, Delivery.class, ModelQueryConfig.defaults())));
    }

    private static InsertProbes open(TckDatabase db, boolean inline) {
        Class<?>[] roots = {Trader.class, Batch.class, Grade.class, Rack.class, Hidden.class, Bay.class,
            Delivery.class};
        InsertProbes p = inline ? InsertProbes.withInlineValues(db, roots) : InsertProbes.withRoots(db, roots);
        // Every key a wrong write could store exists too, so none fails on its foreign key instead
        p.jdbc("insert into mq_trader (id, code) values (1, 2), (2, 1), (3, 4), (4, 3)");
        p.jdbc("insert into mq_batch (serial, plant) values (1, 'p1'), (2, 'p2'), (1, 'p2'), (2, 'p1')");
        p.jdbc("insert into mq_grade (lvl, family) values (1, 'f1'), (2, 'f2')");
        p.jdbc("insert into mq_rack (serial, plant, slot) values (1, 'p1', 1), (2, 'p2', 3)");
        p.jdbc("insert into mq_bay (id, x, y) values (1, 1, 1), (2, 3, 2), (3, 2, 4)");
        p.jdbc("insert into mq_hidden (id, deleted) values (1, false), (2, false)");
        return p;
    }

    private static String row(long id) {
        return "select " + String.join(", ", COLUMNS) + " from mq_delivery where id = " + id;
    }

    private static String joined(Map<String, Object> row) {
        return COLUMNS.stream().map(name -> String.valueOf(row.get(name))).collect(Collectors.joining("|"));
    }

    /** Row 1 as seeded: the first of each target. */
    private static Map<String, Object> seeded() {
        var row = new LinkedHashMap<String, Object>();
        COLUMNS.forEach(name -> row.put(name, name.endsWith("plant") ? "p1" : name.endsWith("family") ? "f1" : 1));
        row.put("status", "NEW");
        row.put("version", 0);
        return row;
    }

    /** Row 1, and row 5, the source of a copy, with the keys the targets write. */
    private static void seed(InsertProbes p) {
        p.jdbc("delete from mq_delivery");
        p.jdbc("insert into mq_delivery (" + String.join(", ", COLUMNS) + ") values (1, 'NEW', 1, 1, 1, 1, 'p1', 1, "
                + "'f1', 1, 1, 1, 1, 1, 1, 'p1', 1, 'f1', 1, 'p1', 1, 1, 0)");
        p.jdbc("insert into mq_delivery (id, status, buyer_id, agent_code, keeper_id, place_serial, place_plant, "
                + "place_level, place_family, bay_x, bay_y, ghost_id, partner_id, rack_serial, rack_plant, "
                + "rack_slot, next_id, trader_id, spare_level, spare_family, version) values (5, 'SOURCE', 2, 4, 2, 2, "
                + "'p2', 2, 'f2', 2, 4, 2, 2, 2, 'p2', 3, 10, 2, 2, 'f2', 0)");
    }

    record Row(Long id) {}

    /** A change set of one column. */
    record OneChange<M, C>(ColumnField<M, ?, C> column, C value) implements Changes<M> {

        @Override
        public boolean isSet(ColumnField<M, ?, ?> column) {
            return column.equals(this.column);
        }

        @Override
        public Changes<M> unset(ColumnField<M, ?, ?> column) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public List<Assignment<M, ?>> assignments() {
            return List.of(Assignment.of(column, value));
        }
    }

    /** A target whose code is another trader's id. */
    @Entity
    @Table(name = "mq_trader")
    static class Trader implements Serializable {
        @Id Long id;

        @Column(unique = true)
        Long code;

        Trader() {}

        Trader(Long id, Long code) {
            this.id = id;
            this.code = code;
        }
    }

    /** Declared in another order than its columns' names have. */
    static class BatchKey implements Serializable {
        Long serial;
        String plant;

        BatchKey() {}

        BatchKey(Long serial, String plant) {
            this.serial = serial;
            this.plant = plant;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof BatchKey key && Objects.equals(serial, key.serial)
                    && Objects.equals(plant, key.plant);
        }

        @Override
        public int hashCode() {
            return Objects.hash(serial, plant);
        }
    }

    @Entity
    @IdClass(BatchKey.class)
    @Table(name = "mq_batch")
    static class Batch implements Serializable {
        @Id Long serial;
        @Id String plant;

        Batch() {}

        Batch(Long serial, String plant) {
            this.serial = serial;
            this.plant = plant;
        }
    }

    @Embeddable
    static class GradeKey implements Serializable {
        @Column(name = "lvl")
        Long level;
        String family;

        GradeKey() {}

        GradeKey(Long level, String family) {
            this.level = level;
            this.family = family;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof GradeKey key && Objects.equals(level, key.level)
                    && Objects.equals(family, key.family);
        }

        @Override
        public int hashCode() {
            return Objects.hash(level, family);
        }
    }

    @Entity
    @Table(name = "mq_grade")
    static class Grade implements Serializable {
        @EmbeddedId GradeKey id;

        Grade() {}

        Grade(GradeKey id) {
            this.id = id;
        }
    }

    /** The key of a target whose id has a to-one part, as that part's own key. */
    static class RackKey implements Serializable {
        BatchKey batch;
        Long slot;

        RackKey() {}

        RackKey(BatchKey batch, Long slot) {
            this.batch = batch;
            this.slot = slot;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof RackKey key && Objects.equals(batch, key.batch) && Objects.equals(slot, key.slot);
        }

        @Override
        public int hashCode() {
            return Objects.hash(batch, slot);
        }
    }

    @Entity
    @IdClass(RackKey.class)
    @Table(name = "mq_rack")
    static class Rack {
        @Id
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "serial", referencedColumnName = "serial"),
            @JoinColumn(name = "plant", referencedColumnName = "plant")
        })
        Batch batch;

        @Id Long slot;
    }

    @Entity
    @Table(name = "mq_hidden")
    @SoftDelete
    static class Hidden implements Serializable {
        @Id Long id;

        Hidden() {}

        Hidden(Long id) {
            this.id = id;
        }
    }

    @Entity
    @Table(name = "mq_bay", uniqueConstraints = @UniqueConstraint(columnNames = {"x", "y"}))
    static class Bay implements Serializable {
        @Id Long id;
        Long x;
        Long y;

        Bay() {}

        Bay(Long id, Long x, Long y) {
            this.id = id;
            this.x = x;
            this.y = y;
        }
    }

    @Embeddable
    static class Zone {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "keeper_id")
        Trader keeper;
    }

    @Embeddable
    static class Place {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "buyer_id")
        Trader buyer;

        /** Its foreign key holds the trader's code. */
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "agent_code", referencedColumnName = "code")
        Trader agent;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "place_serial", referencedColumnName = "serial"),
            @JoinColumn(name = "place_plant", referencedColumnName = "plant")
        })
        Batch batch;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "place_level", referencedColumnName = "lvl"),
            @JoinColumn(name = "place_family", referencedColumnName = "family")
        })
        Grade grade;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "bay_x", referencedColumnName = "x"),
            @JoinColumn(name = "bay_y", referencedColumnName = "y")
        })
        Bay bay;

        @ManyToOne
        @JoinColumn(name = "hidden_id")
        Hidden hidden;

        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "ghost_id")
        Trader ghost;

        @Embedded
        Zone zone;
    }

    @Entity
    @Table(name = "mq_delivery",
            uniqueConstraints = @UniqueConstraint(columnNames = {"batch_serial", "batch_plant"}))
    static class Delivery {
        @Id Long id;

        String status;

        @Embedded
        Place place;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "partner_id")
        Trader partner;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "batch_serial", referencedColumnName = "serial"),
            @JoinColumn(name = "batch_plant", referencedColumnName = "plant")
        })
        Batch batch;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "grade_level", referencedColumnName = "lvl"),
            @JoinColumn(name = "grade_family", referencedColumnName = "family")
        })
        Grade grade;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "rack_serial", referencedColumnName = "serial"),
            @JoinColumn(name = "rack_plant", referencedColumnName = "plant"),
            @JoinColumn(name = "rack_slot", referencedColumnName = "slot")
        })
        Rack rack;

        @ManyToOne
        @JoinColumn(name = "root_hidden_id")
        Hidden hidden;

        /** A second mapping of the key, which Hibernate 6 may bind a value of its class by. */
        @Embedded
        @AttributeOverride(name = "level", column = @Column(name = "spare_level"))
        @AttributeOverride(name = "family", column = @Column(name = "spare_family"))
        GradeKey spare;

        @Column(name = "next_id")
        Long nextId;

        @Column(name = "trader_id")
        Long traderId;

        @Version
        Integer version;
    }
}
