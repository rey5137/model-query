package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.Assignment;
import com.rey.modelquery.core.Changes;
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
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * Writes naming one foreign key by the to-one and by its target's id, {@code buyer} and {@code buyer.code}: assigned
 * by both it is refused before any statement on every vendor, and a conflict {@code where} on the to-one reads the
 * value stored before an assignment through its target's id (spec api/14 R-WRT-13, R-WRT-34, R-WRT-35, D-389).
 */
class OneForeignKeyWriteTest {

    private static final String ROWS =
            "select id, buyer_code, payer_code, status, city, zip, version from mq_sale order by id";
    private static final String SEEDED = "1|b1|b1|NEW|Oslo|0150|0";

    private static final TableField<Sale, Sale> ROOT = TableField.root(Sale.class);
    private static final ColumnField<SaleRow, Sale, Long> ID = ColumnField.of(SaleRow.class, ROOT, "id", Long.class);
    private static final ColumnField<SaleRow, Sale, String> BUYER = column("buyer");
    private static final ColumnField<SaleRow, Sale, String> BUYER_CODE = column("buyer.code");
    private static final ColumnField<SaleRow, Sale, String> PAYER = column("payer");
    private static final ColumnField<SaleRow, Sale, String> PAYER_CODE = column("payer.code");
    private static final ColumnField<SaleRow, Sale, String> STATUS = column("status");
    private static final ColumnField<SaleRow, Sale, String> CITY = column("place.city");
    private static final ColumnField<SaleRow, Sale, String> ZIP = column("place.zip");

    private static ColumnField<SaleRow, Sale, String> column(String name) {
        return ColumnField.of(SaleRow.class, ROOT, name, String.class);
    }

    // ---- AC-WRT-53

    @TckTest
    void ac_wrt_53_an_update_setting_one_foreign_key_by_both_names_is_mq1602_before_any_statement(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Buyer.class, Sale.class)) {
            seed(p);

            refused(p, update(u -> u.set(BUYER, "b1").set(BUYER_CODE, "b2")), "SaleRow.buyer and SaleRow.buyer.code");
            refused(p, update(u -> u.set(BUYER_CODE, "b2").set(BUYER, "b1")), "SaleRow.buyer.code and SaleRow.buyer");
            refused(p, update(u -> u.setNull(BUYER).set(BUYER_CODE, "b2")), "SaleRow.buyer and SaleRow.buyer.code");
            refused(p, update(u -> u.set(BUYER, "b1").setExpression(BUYER_CODE, (path, cb) -> cb.literal("b2"))),
                    "SaleRow.buyer and SaleRow.buyer.code");
            refused(p, update(u -> u.set(new OneChange(BUYER_CODE, "b2")).set(BUYER, "b1")),
                    "SaleRow.buyer.code and SaleRow.buyer");
            refused(p, ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(BUYER, "b1").set(BUYER_CODE, "b2")
                    .whereKey(1L).throughEntities().build(), "SaleRow.buyer and SaleRow.buyer.code");
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    @TckTest
    void ac_wrt_53_an_update_sets_two_to_ones_or_two_parts_of_an_embeddable(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Buyer.class, Sale.class)) {
            seed(p);

            var parts = update(u -> u.set(BUYER, "b2").set(PAYER, "b3").set(CITY, "Bergen").set(ZIP, "5003"));
            assertThat(write(p, executor -> executor.update(parts))).isEqualTo(1);
            assertThat(p.rows(ROWS)).containsExactly("1|b2|b3|NEW|Bergen|5003|1");
        }
    }

    @TckTest
    void ac_wrt_53_a_conflict_update_setting_one_foreign_key_by_both_names_is_mq1804_before_any_statement(
            TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Buyer.class, Sale.class)) {
            seed(p);

            for (var action : List.<Function<ConflictUpdate<Sale, SaleRow>, ConflictUpdate.Action<Sale, SaleRow>>>of(
                    u -> u.setFromRow(BUYER).set(BUYER_CODE, "b2"), u -> u.set(BUYER_CODE, "b2").setFromRow(BUYER),
                    u -> u.setNull(BUYER).set(BUYER_CODE, "b2"),
                    u -> u.setFromRow(BUYER).setExpression(BUYER_CODE, (stored, incoming, cb) -> stored))) {
                refused(p, upsert(PAYER, ID, action), "SaleRow.buyer and SaleRow.buyer.code: doUpdate(...) assigns "
                        + "one column twice");
            }
            // the key column's foreign key by its other name
            refused(p, upsert(PAYER, PAYER, u -> u.set(PAYER_CODE, "b2")),
                    "SaleRow.payer.code: doUpdate(...) assigns a column that the key column SaleRow.payer names "
                            + "too");
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    @TckTest
    void ac_wrt_53_a_conflict_where_on_a_to_one_reads_the_stored_row_the_update_rewrites_by_the_targets_id(
            TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Buyer.class, Sale.class)) {
            // MySQL renders the where into each assignment, and reads the columns the earlier ones wrote
            for (var action : List.<Function<ConflictUpdate<Sale, SaleRow>, ConflictUpdate.Action<Sale, SaleRow>>>of(
                    u -> u.set(BUYER_CODE, "b2").set(STATUS, "PAID").where(f -> f.eq(BUYER, "b1")),
                    u -> u.setExpression(BUYER_CODE, (stored, incoming, cb) -> cb.literal("b2")).setFromRow(STATUS)
                            .where(f -> f.eq(BUYER, "b1")),
                    // by one name, as it already did
                    u -> u.setFromRow(BUYER, STATUS).where(f -> f.eq(BUYER, "b1")))) {
                seed(p);
                write(p, executor -> executor.insert(upsert(PAYER, ID, action)));
                assertThat(p.rows(ROWS)).containsExactly("1|b2|b1|PAID|Oslo|0150|1");
            }

            seed(p);
            write(p, executor -> executor.insert(upsert(PAYER, ID,
                    u -> u.set(BUYER_CODE, "b3").setFromRow(STATUS).where(f -> f.eq(BUYER, "b2")))));
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    @TckTest
    void ac_wrt_53_a_conflict_where_on_a_to_one_the_update_assigns_by_its_targets_id_counts_as_reading_it(
            TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Buyer.class, Sale.class)) {
            seed(p);

            refused(p, upsert(PAYER, ID, u -> u.set(BUYER_CODE, "b2").setFromRow(STATUS)
                    .where(f -> f.eq(BUYER, "b1").eq(STATUS, "NEW"))),
                    "reads [status, buyer.code], which the update also assigns");
            assertThat(p.rows(ROWS)).containsExactly(SEEDED);
        }
    }

    // ---- fixtures

    private static ModelUpdate<Sale, SaleRow> update(
            Function<ModelUpdate.Builder<Sale, Long, SaleRow>, ModelUpdate.Builder<Sale, Long, SaleRow>> set) {
        return set.apply(ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))).whereKey(1L).build();
    }

    /** Row 1 again with buyer {@code b2} and status {@code PAID}, its payer written through {@code payer}. */
    private static ModelInsert<Sale, SaleRow> upsert(ColumnField<SaleRow, Sale, String> payer,
            ColumnField<SaleRow, Sale, ?> key,
            Function<ConflictUpdate<Sale, SaleRow>, ConflictUpdate.Action<Sale, SaleRow>> action) {
        var columns = InsertColumns.<SaleRow, Sale>of(ROOT).addKey(ID, SaleRow::id).add(BUYER, SaleRow::buyer)
                .add(payer, SaleRow::payer).add(STATUS, SaleRow::status);
        return ValuesInsert.builder(columns, Long.class, List.of(new SaleRow(1L, "b2", "b1", "PAID")))
                .onConflict(key).doUpdate(action).anyUniqueKey().build();
    }

    private static void seed(InsertProbes p) {
        p.jdbc("delete from mq_sale");
        p.jdbc("delete from mq_buyer");
        for (String code : List.of("b1", "b2", "b3")) {
            p.jdbc("insert into mq_buyer (code) values ('" + code + "')");
        }
        p.jdbc("insert into mq_sale (id, buyer_code, payer_code, status, city, zip, version) "
                + "values (1, 'b1', 'b1', 'NEW', 'Oslo', '0150', 0)");
    }

    private static long write(InsertProbes p, ToLongFunction<ModelQueryExecutor<Sale>> work) {
        p.forget();
        return p.factory().fromTransaction(session -> work.applyAsLong(
                ModelQueryExecutor.create(session, Sale.class, ModelQueryConfig.defaults())));
    }

    private static void refused(InsertProbes p, ModelUpdate<Sale, SaleRow> update, String message) {
        refused(p, executor -> executor.update(update), MqCode.MQ1602, message);
    }

    private static void refused(InsertProbes p, ModelInsert<Sale, SaleRow> insert, String message) {
        refused(p, executor -> executor.insert(insert), MqCode.MQ1804, message);
    }

    private static void refused(InsertProbes p, ToLongFunction<ModelQueryExecutor<Sale>> work, MqCode code,
            String message) {
        assertThatThrownBy(() -> write(p, work))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.getMessage()).contains(message);
                });
        assertThat(p.statements()).isEmpty();
    }

    record SaleRow(Long id, String buyer, String payer, String status) {}

    /** A change set with one column set. */
    record OneChange(ColumnField<SaleRow, Sale, String> column, String value) implements Changes<SaleRow> {
        @Override
        public boolean isSet(ColumnField<SaleRow, ?, ?> other) {
            return column.equals(other);
        }

        @Override
        public Changes<SaleRow> unset(ColumnField<SaleRow, ?, ?> other) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public List<Assignment<SaleRow, ?>> assignments() {
            return List.of(Assignment.of(column, value));
        }
    }

    /** A to-one target whose id is not named {@code id}. */
    @Entity
    @Table(name = "mq_buyer")
    static class Buyer {
        @Id String code;
    }

    @Embeddable
    static class Place {
        String city;
        String zip;
    }

    @Entity
    @Table(name = "mq_sale")
    static class Sale {
        @Id Long id;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "buyer_code")
        Buyer buyer;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "payer_code", unique = true)
        Buyer payer;

        String status;

        @Embedded
        Place place;

        @Version
        Integer version;
    }
}
