package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ConflictUpdate;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Converter;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.annotations.SoftDelete;

/**
 * A {@code doUpdate} assignment through an association writes a foreign key column of the root or nothing: a path past
 * the to-one's foreign key, {@code parent.status}, and a to-one whose foreign key is not its target's id, as one mapped
 * by {@code referencedColumnName}, are refused before any statement on every vendor, where each wrote the root's own
 * column of the same name (spec api/14 R-WRT-13, R-WRT-34).
 *
 * <p>Every target's columns share their names with the bill's, and the ids and codes of the parties overlap, so a
 * misdirected write breaks no constraint and shows in the row.
 */
class AssociationPathWriteTest {

    private static final String ROWS = "select id, status, parent_id, owner_id, party_code, ghost_id, agent_code, "
            + "payer_id, version from mq_bill where id <> 9 order by id";
    private static final String SEEDED = "1|NEW|9|3|3|3|3|3|50";

    /** The foreign key columns of a crate's composite keys. */
    private static final String CRATE_KEYS = "select lot_a, lot_b, hold_lot_a, hold_lot_b, shelf_a, shelf_b, pallet_a, "
            + "pallet_b, pallet_n from mq_crate";

    private static final TableField<Bill, Bill> ROOT = TableField.root(Bill.class);
    private static final ColumnField<BillRow, Bill, Long> ID = key("id");
    private static final ColumnField<BillRow, Bill, String> STATUS = text("status");
    /** By {@code referencedColumnName}, on the party's {@code code}, declared by the party's id and by its entity. */
    private static final ColumnField<BillRow, Bill, Long> BY_CODE = key("byCode");
    private static final ColumnField<BillRow, Bill, Party> BY_CODE_ENTITY = party("byCode");
    private static final ColumnField<BillRow, Bill, Long> BY_CODE_CODE = key("byCode.code");
    private static final ColumnField<BillRow, Bill, Party> AGENT = party("place.agent");
    private static final ColumnField<BillRow, Bill, Long> AGENT_CODE = key("place.agent.code");

    private static ColumnField<BillRow, Bill, Long> key(String name) {
        return ColumnField.of(BillRow.class, ROOT, name, Long.class);
    }

    private static ColumnField<BillRow, Bill, String> text(String name) {
        return ColumnField.of(BillRow.class, ROOT, name, String.class);
    }

    private static ColumnField<BillRow, Bill, Party> party(String name) {
        return ColumnField.of(BillRow.class, ROOT, name, Party.class);
    }

    @TckTest
    void ac_wrt_56_the_provider_tells_which_paths_through_a_to_one_are_foreign_key_columns_of_the_root(
            TckDatabase db) {
        try (InsertProbes p = open(db)) {
            var support = new HibernateProviderSupport();
            Map.of(ForeignKeyColumn.LOCAL_COLUMN, List.of("owner", "owner.id", "partner", "partner.id", "place.payer",
                            "place.payer.id", "byCode.code", "place.agent.code"),
                    ForeignKeyColumn.TARGET_JOINED, List.of("soft", "soft.id"),
                    ForeignKeyColumn.JOINS, List.of("byCode", "byCode.id", "byCode.status", "place.agent",
                            "place.agent.id", "parent.status", "parent.owner", "parent.owner.id", "owner.code",
                            "ghost", "ghost.id", "inverse", "inverse.id", "place.receipt"),
                    ForeignKeyColumn.UNKNOWN, List.of("id", "status", "place", "place.none", "none", "none.id"))
                    .forEach((answer, paths) -> paths.forEach(path -> assertThat(
                            support.foreignKeyColumn(p.factory(), Bill.class, path)).as(path).isEqualTo(answer)));
        }
    }

    @TckTest
    void ac_wrt_56_a_do_update_path_past_a_to_ones_foreign_key_is_mq1002_before_any_statement(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);

            // the target's attribute is named as the root's own, or as none of them
            for (String path : List.of("parent.status", "owner.status", "byCode.status", "inverse.status",
                    "place.payer.status", "owner.name", "place.payer.name")) {
                pastForeignKey(p, text(path), "X");
            }
            for (String path : List.of("parent.version", "parent.owner", "parent.owner.id", "owner.code",
                    "place.payer.code")) {
                pastForeignKey(p, key(path), 2L);
            }
            for (String path : List.of("parent.owner", "parent.byCode")) {
                pastForeignKey(p, party(path), party());
            }
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    @TckTest
    void ac_wrt_56_a_do_update_of_the_id_a_foreign_key_does_not_hold_is_mq1002_before_any_statement(
            TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);

            pastForeignKey(p, key("byCode.id"), 2L);
            pastForeignKey(p, key("place.agent.id"), 2L);
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    @TckTest
    void ac_wrt_56_a_do_update_of_a_to_one_not_stored_as_its_targets_id_is_mq1804_before_any_statement(
            TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);

            // referencedColumnName, a not-found action, a soft-deleted target and the inverse side: each wrote the
            // root's own id
            for (String toOne : List.of("byCode", "ghost", "soft", "inverse")) {
                var column = key(toOne);
                refused(p, u -> u.set(column, 2L), MqCode.MQ1804, "BillRow." + toOne);
                refused(p, u -> u.setNull(column), MqCode.MQ1804, "BillRow." + toOne);
                refused(p, u -> u.setExpression(column, (stored, incoming, cb) -> cb.literal(2L)), MqCode.MQ1804,
                        "BillRow." + toOne);
                refused(p, columns().add(column, BillRow::key), u -> u.setFromRow(column), MqCode.MQ1804,
                        "BillRow." + toOne);
            }
            refused(p, u -> u.set(BY_CODE, 2L), MqCode.MQ1804, "; assign Bill.byCode.code, which the foreign key "
                    + "references");
            refused(p, u -> u.set(key("ghost"), 2L), MqCode.MQ1804, "no foreign key column of Bill it can write holds "
                    + "that id");
            // the inverse side assigned as an entity
            var receipt = ColumnField.of(BillRow.class, ROOT, "place.receipt", Receipt.class);
            refused(p, u -> u.set(receipt, new Receipt()), MqCode.MQ1804, "BillRow.place.receipt");
            refused(p, u -> u.setNull(receipt), MqCode.MQ1804, "BillRow.place.receipt");
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    @TckTest
    void ac_wrt_56_a_to_one_and_the_attribute_it_references_are_one_column_twice_in_either_order(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);

            refused(p, u -> u.setNull(BY_CODE).set(BY_CODE_CODE, 2L), MqCode.MQ1804, "BillRow.byCode");
            refused(p, u -> u.set(BY_CODE_CODE, 2L).setNull(BY_CODE), MqCode.MQ1804, "BillRow.byCode");
            refused(p, u -> u.setNull(AGENT).set(AGENT_CODE, 2L), MqCode.MQ1804,
                    "BillRow.place.agent and BillRow.place.agent.code: doUpdate(...) assigns one column twice");
            refused(p, u -> u.set(AGENT_CODE, 2L).setNull(AGENT), MqCode.MQ1804,
                    "BillRow.place.agent.code and BillRow.place.agent: doUpdate(...) assigns one column twice");
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    @TckTest
    void ac_wrt_56_a_conflict_where_on_a_to_one_reads_the_row_stored_before_the_attribute_it_references_is_assigned(
            TckDatabase db) {
        try (InsertProbes p = open(db)) {
            // MySQL renders the where into each assignment, and reads the columns the earlier ones wrote
            written(p, u -> u.setNull(BY_CODE_CODE).set(STATUS, "PAID").where(f -> f.isNotNull(BY_CODE_ENTITY)),
                    "1|PAID|9|3|null|3|3|3|51");
            written(p, u -> u.setNull(AGENT_CODE).set(STATUS, "PAID").where(f -> f.isNotNull(AGENT)),
                    "1|PAID|9|3|3|3|null|3|51");
        }
    }

    @TckTest
    void ac_wrt_56_a_do_update_writes_every_path_to_a_foreign_key_column_of_the_root(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            for (String name : List.of("owner", "owner.id")) {
                var owner = key(name);
                written(p, u -> u.set(owner, 2L), "1|NEW|9|2|3|3|3|3|51");
                written(p, u -> u.setNull(owner), "1|NEW|9|null|3|3|3|3|51");
                written(p, u -> u.setExpression(owner, (stored, incoming, cb) -> cb.literal(2L)),
                        "1|NEW|9|2|3|3|3|3|51");
                written(p, columns().add(owner, BillRow::key), u -> u.setFromRow(owner), "1|NEW|9|2|3|3|3|3|51");
            }
            for (String name : List.of("partner", "partner.id")) {
                written(p, u -> u.set(key(name), 2L), SEEDED.replace("|50", "|51"));
                assertThat(p.rows("select partner_id from mq_bill where id = 1")).containsExactly("2");
            }
            // the attribute the foreign key references
            written(p, u -> u.set(BY_CODE_CODE, 2L), "1|NEW|9|3|2|3|3|3|51");
            written(p, u -> u.setNull(BY_CODE_CODE), "1|NEW|9|3|null|3|3|3|51");
            written(p, u -> u.setExpression(BY_CODE_CODE, (stored, incoming, cb) -> cb.literal(2L)),
                    "1|NEW|9|3|2|3|3|3|51");
            written(p, columns().add(BY_CODE_CODE, BillRow::key), u -> u.setFromRow(BY_CODE_CODE),
                    "1|NEW|9|3|2|3|3|3|51");
            written(p, u -> u.set(AGENT_CODE, 2L), "1|NEW|9|3|3|3|2|3|51");
            var two = party();
            written(p, u -> u.set(key("place.payer.id"), 2L), "1|NEW|9|3|3|3|3|2|51");
            written(p, u -> u.set(party("place.payer"), two), "1|NEW|9|3|3|3|3|2|51");
            written(p, u -> u.set(AGENT, two), "1|NEW|9|3|3|3|1|3|51");
            written(p, u -> u.setNull(AGENT), "1|NEW|9|3|3|3|null|3|51");
        }
    }

    @TckTest
    void ac_wrt_56_a_to_one_in_an_embeddable_by_an_id_its_foreign_key_does_not_hold_is_mq1804_before_any_statement(
            TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);

            var agentId = key("place.agent");
            String message = "BillRow.place.agent: doUpdate(...) assigns the to-one Bill.place.agent by its target's "
                    + "id, but the provider reports that no foreign key column of Bill it can write holds that id; "
                    + "assign Bill.place.agent.code, which the foreign key references";
            refused(p, u -> u.set(agentId, 2L), MqCode.MQ1804, message);
            refused(p, u -> u.setNull(agentId), MqCode.MQ1804, message);
            refused(p, u -> u.setExpression(agentId, (stored, incoming, cb) -> cb.literal(2L)), MqCode.MQ1804,
                    message);
            refused(p, columns().add(agentId, BillRow::key), u -> u.setFromRow(agentId), MqCode.MQ1804, message);
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    /** The provider joins each such target, and wrote the root's own id for a to-one to it assigned as an entity. */
    @TckTest
    void ac_wrt_56_a_to_one_in_an_embeddable_whose_target_is_always_joined_is_mq1804_as_an_entity_too(
            TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seedCrate(p);

            var soft = on(Crate.class, "hold.soft", Soft.class);
            entityRefused(p, soft, new Soft(2L), "BillRow.hold.soft: doUpdate(...) assigns the to-one Crate.hold.soft, "
                    + "but the provider reports that no foreign key column of Crate it can write holds its target's "
                    + "id");
            assertThat(p.rows("select id, soft_id from mq_crate")).containsExactly("1|null");
        }
    }

    /** Hibernate 7 joins a target with an {@code @SQLRestriction} in every read of one, Hibernate 6 does not. */
    @TckTest
    void ac_wrt_56_a_to_one_to_a_restricted_target_is_written_on_hibernate_6_and_refused_on_7(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seedCrate(p);

            var byName = on(Crate.class, "filtered", Long.class);
            var byId = on(Crate.class, "filtered.id", Long.class);
            var nested = on(Crate.class, "hold.filtered", Filtered.class);
            if (InsertProbes.hibernateMajor() >= 7) {
                refused(p, Crate.class, null, null, u -> u.set(byName, 2L), MqCode.MQ1804, "BillRow.filtered");
                refused(p, Crate.class, null, null, u -> u.setNull(byName), MqCode.MQ1804, "BillRow.filtered");
                refused(p, Crate.class, null, null, u -> u.set(byId, 2L), MqCode.MQ1002, "BillRow.filtered.id");
                entityRefused(p, nested, new Filtered(2L), "BillRow.hold.filtered");
                assertThat(p.rows("select id, filtered_id, hold_filtered_id from mq_crate"))
                        .containsExactly("1|null|null");
            } else {
                String row = "select id, filtered_id, hold_filtered_id from mq_crate";
                writtenCrate(p, null, null, u -> u.set(byName, 2L), row, "1|2|null");
                writtenCrate(p, null, null, u -> u.set(byId, 2L), row, "1|2|null");
                writtenCrate(p, null, null, u -> u.set(nested, new Filtered(2L)), row, "1|null|2");
            }
        }
    }

    @TckTest
    void ac_wrt_56_a_do_update_writes_the_to_ones_a_table_per_class_subtype_inherits(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seed(p);
            inherited(p, PaySlip.class, "mq_pay_slip");
            inherited(p, DebitNote.class, "mq_debit_note");
        }
    }

    /** {@code root}, a TABLE_PER_CLASS subtype, inherits {@code owner} and {@code byCode}. */
    private static <E> void inherited(InsertProbes p, Class<E> root, String table) {
        var support = new HibernateProviderSupport();
        Map.of("owner", ForeignKeyColumn.LOCAL_COLUMN, "owner.id", ForeignKeyColumn.LOCAL_COLUMN, "byCode.code",
                ForeignKeyColumn.LOCAL_COLUMN, "payer", ForeignKeyColumn.LOCAL_COLUMN, "byCode",
                ForeignKeyColumn.JOINS, "byCode.id", ForeignKeyColumn.JOINS, "owner.code", ForeignKeyColumn.JOINS)
                .forEach((path, answer) -> assertThat(support.foreignKeyColumn(p.factory(), root, path))
                        .as(root.getSimpleName() + "." + path).isEqualTo(answer));
        String rows = "select id, owner_id, party_code, payer_id from " + table;
        p.jdbc("insert into " + table + " (id, owner_id, party_code, payer_id) values (1, 3, 3, 3)");
        write(p, root, null, null, u -> u.set(on(root, "owner", Long.class), 2L));
        assertThat(p.rows(rows)).containsExactly("1|2|3|3");
        write(p, root, null, null, u -> u.set(on(root, "owner.id", Long.class), 1L));
        assertThat(p.rows(rows)).containsExactly("1|1|3|3");
        write(p, root, null, null, u -> u.set(on(root, "byCode.code", Long.class), 2L));
        assertThat(p.rows(rows)).containsExactly("1|1|2|3");
        var payer = on(root, "payer", Long.class);
        write(p, root, payer, 4L, u -> u.setFromRow(payer));
        assertThat(p.rows(rows)).containsExactly("1|1|2|4");
        refused(p, root, null, null, u -> u.set(on(root, "byCode", Long.class), 2L), MqCode.MQ1804,
                "; assign " + root.getSimpleName() + ".byCode.code");

        // an update's where on the inherited to-one asks for the same answer (R-COL-29)
        var update = ModelUpdate.builder(TableField.root(root))
                .primaryKey(PrimaryKey.of(on(root, "id", Long.class))).set(on(root, "payer", Long.class), 2L)
                .where(f -> f.eq(on(root, "owner", Long.class), 1L)).build();
        p.factory().inTransaction(session -> assertThat(ModelQueryExecutor.create(session, root,
                ModelQueryConfig.defaults()).update(update)).isEqualTo(1));
        assertThat(p.rows(rows)).containsExactly("1|1|2|2");
    }

    @TckTest
    void ac_wrt_56_a_to_one_with_a_composite_key_set_from_the_row_stores_every_column_of_the_incoming_key(
            TckDatabase db) {
        try (InsertProbes p = open(db)) {
            copied(p, "lot", new Lot(2L, 3L), "2|3|1|1|1|1|1|1|1");
            copied(p, "hold.lot", new Lot(2L, 3L), "1|1|2|3|1|1|1|1|1");
            copied(p, "hold.shelf", new Shelf(2L, 3L), "1|1|1|1|2|3|1|1|1");
            // an @IdClass part that is itself a to-one with a composite key
            copied(p, "pallet", new Pallet(new Lot(2L, 3L), 4L), "1|1|1|1|1|1|2|3|4");
            // by the target's @EmbeddedId it is one embeddable, which an expression may give too
            var shelfId = on(Crate.class, "hold.shelf.id", ShelfId.class);
            var key = new ShelfId(2L, 3L);
            writtenCrate(p, shelfId, key, u -> u.setFromRow(shelfId), CRATE_KEYS, "1|1|1|1|2|3|1|1|1");
            writtenCrate(p, shelfId, key, u -> u.setExpression(shelfId, (stored, incoming, cb) -> incoming),
                    CRATE_KEYS, "1|1|1|1|2|3|1|1|1");
            // one column, though the target's id has two
            var byCode = on(Crate.class, "hold.lotByCode", Lot.class);
            writtenCrate(p, byCode, new Lot(2L, 3L), u -> u.setFromRow(byCode), "select lot_code from mq_crate", "23");
        }
    }

    private static <C> void copied(InsertProbes p, String name, C value, String row) {
        @SuppressWarnings("unchecked")
        var column = on(Crate.class, name, (Class<C>) value.getClass());
        writtenCrate(p, column, value, u -> u.setFromRow(column), CRATE_KEYS, row);
        // a where on another column, which MySQL renders into each assignment
        var status = on(Crate.class, "status", String.class);
        writtenCrate(p, column, value, u -> u.setFromRow(column).set(status, "PAID").where(f -> f.eq(status, "NEW")),
                CRATE_KEYS, row);
        writtenCrate(p, null, null, u -> u.set(column, value), CRATE_KEYS, row);
        writtenCrate(p, null, null, u -> u.setNull(column), CRATE_KEYS, row.replaceAll("[234]", "null"));
        // an expression over the row gives one value for all the columns
        refused(p, Crate.class, column, value, u -> u.setExpression(column, (stored, incoming, cb) -> incoming),
                MqCode.MQ1804, "BillRow." + name + ": doUpdate(...) assigns the to-one Crate." + name + ", whose "
                        + "foreign key has several columns, with setExpression(...); assign its attributes one by one, "
                        + "Crate." + name + ".");
        refused(p, Crate.class, column, value, u -> u.setFromRow(column).where(f -> f.isNotNull(column)),
                MqCode.MQ1804, "assigns " + name + " as a whole, which writes several columns");
    }

    @TckTest
    void ac_wrt_56_a_to_one_by_a_composite_reference_to_other_columns_is_written_by_value_only(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seedCrate(p);

            var pair = on(Crate.class, "hold.pair", Pair.class);
            var two = new Pair(2L, 2L, 3L);
            String message = "BillRow.hold.pair: doUpdate(...) assigns the to-one Crate.hold.pair, whose foreign key "
                    + "has several columns, with ";
            String advice = "; use set(BillRow.hold.pair, entity) with the loaded target entity obtained by find"
                    + " in the same transaction, not getReference, and a column typed as its entity class";
            refused(p, Crate.class, pair, two, u -> u.setFromRow(pair), MqCode.MQ1804,
                    message + "setFromRow(...)" + advice);
            refused(p, Crate.class, pair, two, u -> u.setExpression(pair, (stored, incoming, cb) -> incoming),
                    MqCode.MQ1804, message + "setExpression(...)" + advice);
            assertThat(p.rows(CRATE_KEYS)).containsExactly("1|1|1|1|1|1|1|1|1");

            String row = "select pair_x, pair_y from mq_crate";
            writtenCrate(p, null, null, u -> u.set(pair, two), row, "2|3");
            writtenPair(p, value -> u -> u.set(pair, value));
            writtenCrate(p, null, null, u -> u.setNull(pair), row, "null|null");

            // MySQL renders the where into each of the two columns, and the second reads the first as already written
            seedCrate(p);
            var status = on(Crate.class, "status", String.class);
            String several = "assigns hold.pair as a whole, which writes several columns, [pair_x, pair_y], and its "
                    + "where reads hold.pair or part of it";
            refused(p, Crate.class, null, null, u -> u.set(pair, two).set(status, "PAID")
                    .where(f -> f.eq(pair, new Pair(1L, 1L, 1L))), MqCode.MQ1804, several);
            refused(p, Crate.class, null, null, u -> u.setNull(pair).where(f -> f.isNotNull(pair)), MqCode.MQ1804,
                    several);
            assertThat(p.rows(row)).containsExactly("1|1");
            writtenPair(p, value -> u -> u.set(pair, value).where(f -> f.eq(status, "NEW")));
        }
    }

    @TckTest
    void ac_wrt_56_a_conflict_where_on_a_to_one_stored_in_one_column_runs_though_its_targets_id_has_two(
            TckDatabase db) {
        try (InsertProbes p = open(db)) {
            var byCode = on(Crate.class, "hold.lotByCode", Lot.class);
            var status = on(Crate.class, "status", String.class);
            var two = new Lot(2L, 3L);
            String row = "select status, lot_code from mq_crate";

            // assigned first, rendered last: MySQL's where in the status would read the new key otherwise
            writtenCrate(p, null, null, u -> u.setNull(byCode).set(status, "PAID").where(f -> f.isNotNull(byCode)),
                    row, "PAID|null");
            writtenCrate(p, null, null, u -> u.set(byCode, two).set(status, "PAID")
                    .where(f -> f.eq(byCode, new Lot(1L, 1L))), row, "PAID|23");
            writtenCrate(p, null, null, u -> u.set(byCode, two).set(status, "PAID").where(f -> f.isNull(byCode)),
                    row, "NEW|11");
        }
    }

    @TckTest
    void ac_wrt_56_a_converted_attribute_a_foreign_key_references_is_written_in_its_stored_form(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seedCrate(p);

            String row = "select tag_code, hold_tag_code, label from mq_crate";
            Map.of("tag.code", "3|null|null", "hold.tag.code", "null|3|null", "hold.label", "null|null|3")
                    .forEach((path, stored) -> {
                        var column = on(Crate.class, path, String.class);
                        writtenCrate(p, null, null, u -> u.set(column, "c3"), row, stored);
                        writtenCrate(p, column, "c3", u -> u.setFromRow(column), row, stored);
                        writtenCrate(p, column, "c3", u -> u.setExpression(column, (old, incoming, cb) ->
                                cb.coalesce(incoming, old)), row, stored);
                        writtenCrate(p, null, null, u -> u.setNull(column), row, "null|null|null");
                    });
        }
    }

    // ---- fixtures

    private static Party party() {
        var party = new Party();
        party.id = 2L;
        party.code = 1L;
        return party;
    }

    @TckTest
    void ac_wrt_67_a_reported_alternate_key_excludes_an_id_even_without_path_answers(TckDatabase db) {
        try (var p = open(db)) {
            seed(p);
            NoTablesProviderSupport.serving(p.factory(), NoTablesProviderSupport.class, () -> {
                for (boolean hit : List.of(true, false)) {
                    if (!hit) {
                        p.jdbc("delete from mq_bill where id=1");
                    }
                    String reason = "the foreign key references attributes other than the primary key";
                    refused(p, u -> u.set(BY_CODE, 2L), MqCode.MQ1804, reason);
                    refused(p, u -> u.setNull(BY_CODE), MqCode.MQ1804, reason);
                    assertThat(p.rows("select id,party_code from mq_bill order by id"))
                            .containsExactlyElementsOf(hit ? List.of("1|3", "9|null") : List.of("9|null"));
                }
            });
        }
    }

    private static InsertProbes open(TckDatabase db) {
        return InsertProbes.withRoots(db, Party.class, Soft.class, Bill.class, Receipt.class, Slip.class, PaySlip.class,
                Note.class, DebitNote.class, Filtered.class, Tag.class, Pair.class, Lot.class, Shelf.class,
                Pallet.class, Crate.class);
    }

    private static <E, C> ColumnField<BillRow, E, C> on(Class<E> root, String name, Class<C> type) {
        return ColumnField.of(BillRow.class, TableField.root(root), name, type);
    }

    /** Refuses {@code column}, a to-one of the crate declared by its entity, in every kind of assignment. */
    private static <C> void entityRefused(InsertProbes p, ColumnField<BillRow, Crate, C> column, C value,
            String message) {
        refused(p, Crate.class, null, null, u -> u.set(column, value), MqCode.MQ1804, message);
        refused(p, Crate.class, null, null, u -> u.setNull(column), MqCode.MQ1804, message);
        refused(p, Crate.class, column, value, u -> u.setFromRow(column), MqCode.MQ1804, message);
        refused(p, Crate.class, null, null, u -> u.setExpression(column, (stored, incoming, cb) -> stored),
                MqCode.MQ1804, message);
    }

    private static <E, C> void refused(InsertProbes p, Class<E> root, ColumnField<BillRow, E, C> extra, C value,
            RootClause<E> clause, MqCode code, String message) {
        assertThatThrownBy(() -> write(p, root, extra, value, clause))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.getMessage()).contains(message);
                });
        assertThat(p.statements()).isEmpty();
    }

    /** Row 1 again on {@code root}, so {@code clause} updates it; {@code value} comes in for {@code extra}, if any. */
    private static <E, C> void write(InsertProbes p, Class<E> root, ColumnField<BillRow, E, C> extra, C value,
            RootClause<E> clause) {
        p.factory().inTransaction(session -> write(p, session, root, extra, value, clause));
    }

    private static void writtenPair(InsertProbes p, Function<Pair, RootClause<Crate>> clause) {
        seedCrate(p);
        p.factory().inTransaction(session -> write(p, session, Crate.class, null, null,
                clause.apply(session.find(Pair.class, 2L))));
        assertThat(p.statements()).singleElement().asString().contains("pair_x", "pair_y");
        assertThat(p.rows("select pair_x, pair_y from mq_crate")).containsExactly("2|3");
    }

    private static <E, C> void write(InsertProbes p, org.hibernate.Session session, Class<E> root,
            ColumnField<BillRow, E, C> extra, C value, RootClause<E> clause) {
        var id = on(root, "id", Long.class);
        var columns = InsertColumns.<BillRow, E>of(TableField.root(root)).addKey(id, BillRow::id);
        var insert = ValuesInsert.builder(extra == null ? columns : columns.add(extra, row -> value), Long.class,
                List.of(new BillRow(1L, "INCOMING", 2L))).onConflict(id).doUpdate(clause).anyUniqueKey().build();
        p.forget();
        ModelQueryExecutor.create(session, root, ModelQueryConfig.defaults()).insert(insert);
    }

    /** Writes {@code clause} over the seeded crate, for which {@code query} then returns {@code row}. */
    private static <C> void writtenCrate(InsertProbes p, ColumnField<BillRow, Crate, C> extra, C value,
            RootClause<Crate> clause, String query, String row) {
        seedCrate(p);
        write(p, Crate.class, extra, value, clause);
        assertThat(p.rows(query)).containsExactly(row);
    }

    /** One crate whose every composite key is all ones; keys of one repeated part exist too, so none is refused. */
    private static void seedCrate(InsertProbes p) {
        for (String table : List.of("mq_crate", "mq_pallet", "mq_crate_lot", "mq_crate_shelf", "mq_pair",
                "mq_filtered", "mq_crate_tag",
                "mq_soft")) {
            p.jdbc("delete from " + table);
        }
        p.jdbc("insert into mq_crate_lot (a, b, code) values (1, 1, 11), (2, 2, 22), (2, 3, 23)");
        p.jdbc("insert into mq_crate_shelf (a, b) values (1, 1), (2, 2), (2, 3)");
        p.jdbc("insert into mq_pair (id, x, y) values (1, 1, 1), (2, 2, 3), (3, 2, 2)");
        p.jdbc("insert into mq_pallet (lot_a, lot_b, n) values (1, 1, 1), (2, 2, 2), (2, 3, 4)");
        p.jdbc("insert into mq_filtered (id, status) values (2, 'ok')");
        p.jdbc("insert into mq_crate_tag (id, code) values (2, 3)");
        p.jdbc("insert into mq_crate (id, status, lot_a, lot_b, hold_lot_a, hold_lot_b, shelf_a, shelf_b, pallet_a, "
                + "pallet_b, pallet_n, pair_x, pair_y, lot_code) "
                + "values (1, 'NEW', 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 11)");
    }

    private static InsertColumns<BillRow, Bill> columns() {
        return InsertColumns.<BillRow, Bill>of(ROOT).addKey(ID, BillRow::id).add(STATUS, BillRow::status);
    }

    /** Row 1 again, so {@code clause} updates it. */
    private static ModelInsert<Bill, BillRow> upsert(InsertColumns<BillRow, Bill> columns, Clause clause) {
        return ValuesInsert.builder(columns, Long.class, List.of(new BillRow(1L, "INCOMING", 2L))).onConflict(ID)
                .doUpdate(clause).anyUniqueKey().build();
    }

    /** Writes {@code clause} over the seeded row 1, which then reads {@code row}. */
    private static void written(InsertProbes p, Clause clause, String row) {
        written(p, columns(), clause, row);
    }

    private static void written(InsertProbes p, InsertColumns<BillRow, Bill> columns, Clause clause, String row) {
        seed(p);
        write(p, columns, clause);
        assertThat(p.rows(ROWS)).containsExactly(row);
    }

    private static <C> void pastForeignKey(InsertProbes p, ColumnField<BillRow, Bill, C> column, C value) {
        refused(p, u -> u.set(column, value), MqCode.MQ1002, column.toString());
        refused(p, u -> u.setNull(column), MqCode.MQ1002, column.toString());
        refused(p, u -> u.setExpression(column, (stored, incoming, cb) -> stored), MqCode.MQ1002,
                column.toString());
        // the insert cannot write the column either, which the provider would refuse with an error of its own
        refused(p, columns().add(column, row -> value), u -> u.setFromRow(column), MqCode.MQ1002, column.toString());
    }

    private static void refused(InsertProbes p, Clause clause, MqCode code, String message) {
        refused(p, columns(), clause, code, message);
    }

    private static void refused(InsertProbes p, InsertColumns<BillRow, Bill> columns, Clause clause, MqCode code,
            String message) {
        assertThatThrownBy(() -> write(p, columns, clause))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.getMessage()).contains(message);
                });
        assertThat(p.statements()).isEmpty();
    }

    private static void write(InsertProbes p, InsertColumns<BillRow, Bill> columns, Clause clause) {
        p.forget();
        p.factory().inTransaction(session -> ModelQueryExecutor.create(session, Bill.class, ModelQueryConfig.defaults())
                .insert(upsert(columns, clause)));
    }

    private static void seed(InsertProbes p) {
        p.jdbc("delete from mq_bill where id <> 9");
        p.jdbc("delete from mq_bill");
        p.jdbc("delete from mq_party");
        p.jdbc("insert into mq_party (id, code, status) values (1, 2, 'P1'), (2, 1, 'P2'), (3, 4, 'P3'), (4, 3, 'P4')");
        p.jdbc("insert into mq_bill (id, status, version) values (9, 'PARENT', 0)");
        p.jdbc("insert into mq_bill (id, status, parent_id, owner_id, party_code, ghost_id, agent_code, payer_id, "
                + "version) values (1, 'NEW', 9, 3, 3, 3, 3, 3, 50)");
    }

    record BillRow(Long id, String status, Long key) {}

    /** A {@code doUpdate} clause. */
    interface Clause extends Function<ConflictUpdate<Bill, BillRow>, ConflictUpdate.Action<Bill, BillRow>> {}

    /** A {@code doUpdate} clause on another root. */
    interface RootClause<E> extends Function<ConflictUpdate<E, BillRow>, ConflictUpdate.Action<E, BillRow>> {}

    /** A to-one target with a second unique column, of the id's type. */
    @Entity
    @Table(name = "mq_party")
    static class Party {
        @Id Long id;

        @Column(unique = true, nullable = false)
        Long code;

        String status;

        String name;
    }

    @Embeddable
    static class Place {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "agent_code", referencedColumnName = "code")
        Party agent;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "payer_id")
        Party payer;

        @OneToOne(mappedBy = "bill")
        Receipt receipt;
    }

    /** A target whose deleted rows the provider leaves out, so it joins every read of one. */
    @Entity
    @Table(name = "mq_soft")
    @SoftDelete
    static class Soft {
        @Id Long id;

        Soft() {}

        Soft(Long id) {
            this.id = id;
        }
    }

    @Entity
    @Table(name = "mq_bill")
    static class Bill {
        @Id Long id;

        String status;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "parent_id")
        Bill parent;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "owner_id")
        Party owner;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "party_code", referencedColumnName = "code")
        Party byCode;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "ghost_id")
        @NotFound(action = NotFoundAction.IGNORE)
        Party ghost;

        @ManyToOne
        @JoinColumn(name = "soft_id")
        Soft soft;

        @OneToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "partner_id")
        Party partner;

        @OneToOne(mappedBy = "bill")
        Receipt inverse;

        @Embedded
        Place place;

        @Version
        Long version;
    }

    @Entity
    @Table(name = "mq_receipt")
    static class Receipt {
        @Id Long id;

        String status;

        @OneToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "bill_id")
        Bill bill;
    }

    // ---- the roots of a table per class

    @Entity
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    @Table(name = "mq_slip")
    static class Slip {
        @Id Long id;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "owner_id")
        Party owner;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "party_code", referencedColumnName = "code")
        Party byCode;
    }

    @Entity
    @Table(name = "mq_pay_slip")
    static class PaySlip extends Slip {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "payer_id")
        Party payer;
    }

    /** As {@link Slip}, with no table of its own. */
    @Entity
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    abstract static class Note {
        @Id Long id;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "owner_id")
        Party owner;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "party_code", referencedColumnName = "code")
        Party byCode;
    }

    @Entity
    @Table(name = "mq_debit_note")
    static class DebitNote extends Note {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "payer_id")
        Party payer;
    }

    // ---- composite keys

    static class LotId implements Serializable {
        Long a;
        Long b;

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
    @Table(name = "mq_crate_lot")
    static class Lot implements Serializable {
        @Id Long a;
        @Id Long b;

        @Column(unique = true)
        Long code;

        Lot() {}

        Lot(Long a, Long b) {
            this.a = a;
            this.b = b;
            this.code = a * 10 + b;
        }
    }

    @Embeddable
    record ShelfId(Long a, Long b) implements Serializable {}

    @Entity
    @Table(name = "mq_crate_shelf")
    static class Shelf {
        @EmbeddedId ShelfId id;

        Shelf() {}

        Shelf(Long a, Long b) {
            this.id = new ShelfId(a, b);
        }
    }

    static class PalletId implements Serializable {
        LotId lot;
        Long n;

        @Override
        public boolean equals(Object other) {
            return other instanceof PalletId id && Objects.equals(lot, id.lot) && Objects.equals(n, id.n);
        }

        @Override
        public int hashCode() {
            return Objects.hash(lot, n);
        }
    }

    @Entity
    @IdClass(PalletId.class)
    @Table(name = "mq_pallet")
    static class Pallet {
        @Id
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "lot_a", referencedColumnName = "a"),
            @JoinColumn(name = "lot_b", referencedColumnName = "b")
        })
        Lot lot;

        @Id Long n;

        Pallet() {}

        Pallet(Lot lot, Long n) {
            this.lot = lot;
            this.n = n;
        }
    }

    /** A target referenced by two columns that are not its id. */
    @Entity
    @Table(name = "mq_pair", uniqueConstraints = @UniqueConstraint(columnNames = {"x", "y"}))
    static class Pair implements Serializable {
        @Id Long id;
        Long x;
        Long y;

        Pair() {}

        Pair(Long id, Long x, Long y) {
            this.id = id;
            this.x = x;
            this.y = y;
        }
    }

    @Entity
    @Table(name = "mq_filtered")
    @SQLRestriction("status = 'ok'")
    static class Filtered {
        @Id Long id;

        String status;

        Filtered() {}

        Filtered(Long id) {
            this.id = id;
        }
    }

    /** Referenced by a column a converter stores: {@code c3} as 3. */
    @Entity
    @Table(name = "mq_crate_tag")
    static class Tag implements Serializable {
        @Id Long id;

        @Convert(converter = CodeConverter.class)
        @Column(unique = true)
        String code;
    }

    @Converter
    static class CodeConverter implements AttributeConverter<String, Long> {
        @Override
        public Long convertToDatabaseColumn(String code) {
            return code == null ? null : Long.valueOf(code.substring(1));
        }

        @Override
        public String convertToEntityAttribute(Long stored) {
            return stored == null ? null : "c" + stored;
        }
    }

    @Embeddable
    static class Hold {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "hold_lot_a", referencedColumnName = "a"),
            @JoinColumn(name = "hold_lot_b", referencedColumnName = "b")
        })
        Lot lot;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "lot_code", referencedColumnName = "code")
        Lot lotByCode;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "shelf_a", referencedColumnName = "a"),
            @JoinColumn(name = "shelf_b", referencedColumnName = "b")
        })
        Shelf shelf;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "pair_x", referencedColumnName = "x"),
            @JoinColumn(name = "pair_y", referencedColumnName = "y")
        })
        Pair pair;

        @ManyToOne
        @JoinColumn(name = "soft_id")
        Soft soft;

        @ManyToOne
        @JoinColumn(name = "hold_filtered_id")
        Filtered filtered;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "hold_tag_code", referencedColumnName = "code")
        Tag tag;

        @Convert(converter = CodeConverter.class)
        String label;
    }

    @Entity
    @Table(name = "mq_crate")
    static class Crate {
        @Id Long id;

        String status;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "lot_a", referencedColumnName = "a"),
            @JoinColumn(name = "lot_b", referencedColumnName = "b")
        })
        Lot lot;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumns({
            @JoinColumn(name = "pallet_a", referencedColumnName = "lot_a"),
            @JoinColumn(name = "pallet_b", referencedColumnName = "lot_b"),
            @JoinColumn(name = "pallet_n", referencedColumnName = "n")
        })
        Pallet pallet;

        @ManyToOne
        @JoinColumn(name = "filtered_id")
        Filtered filtered;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "tag_code", referencedColumnName = "code")
        Tag tag;

        @Embedded
        Hold hold;
    }
}
