package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ConflictUpdate;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelDelete;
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
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.annotations.SoftDelete;

/**
 * Bulk-write checks on foreign keys that the provider joins or cannot place as a local column: filters on a to-one
 * whose target the provider always joins ({@code @SoftDelete}, on Hibernate 7 {@code @SQLRestriction}), and
 * {@code setFromRow} of an entity-typed to-one inside an embeddable under a {@code doUpdate} {@code where} (spec
 * api/10 R-COL-29, api/14 R-WRT-14, R-WRT-27, R-WRT-34, vendor/40 R-VND-13, D-423).
 */
class ForeignKeyWriteTest {

    private static final String TICKETS =
            "select id, status, soft_id, filtered_id, payer_id, agent_code, version from mq_fk_ticket order by id";

    private static final TableField<Ticket, Ticket> TICKET = TableField.root(Ticket.class);
    private static final ColumnField<TicketRow, Ticket, Long> ID = key("id");
    private static final ColumnField<TicketRow, Ticket, String> STATUS = text("status");
    private static final ColumnField<TicketRow, Ticket, Long> SOFT = key("soft");
    private static final ColumnField<TicketRow, Ticket, SoftTarget> SOFT_ENTITY =
            ColumnField.of(TicketRow.class, TICKET, "soft", SoftTarget.class);
    private static final ColumnField<TicketRow, Ticket, SoftTarget> SPOT_SOFT =
            ColumnField.of(TicketRow.class, TICKET, "spot.soft", SoftTarget.class);
    private static final ColumnField<TicketRow, Ticket, Long> SOFT_KEY = key("softKey");
    private static final ColumnField<TicketRow, Ticket, Long> FILTERED = key("filtered");
    private static final ColumnField<TicketRow, Ticket, Long> FILTERED_KEY = key("filteredKey");
    private static final ColumnField<TicketRow, Ticket, Party> PAYER = party("spot.payer");
    private static final ColumnField<TicketRow, Ticket, Party> AGENT = party("spot.agent");

    private static ColumnField<TicketRow, Ticket, Long> key(String name) {
        return ColumnField.of(TicketRow.class, TICKET, name, Long.class);
    }

    private static ColumnField<TicketRow, Ticket, String> text(String name) {
        return ColumnField.of(TicketRow.class, TICKET, name, String.class);
    }

    private static ColumnField<TicketRow, Ticket, Party> party(String name) {
        return ColumnField.of(TicketRow.class, TICKET, name, Party.class);
    }

    // ---- AC-WRT-58 part 1: filters on a target-joined to-one

    @TckTest
    void ac_wrt_58_a_write_filter_on_a_soft_delete_to_one_is_mq1004_before_any_statement(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            var support = new HibernateProviderSupport();
            assertThat(support.foreignKeyColumn(p.factory(), Ticket.class, "soft"))
                    .isEqualTo(ForeignKeyColumn.TARGET_JOINED);
            assertThat(support.foreignKeyColumn(p.factory(), Ticket.class, "soft.id"))
                    .isEqualTo(ForeignKeyColumn.TARGET_JOINED);
            assertThat(support.foreignKeyColumn(p.factory(), Ticket.class, "soft.name"))
                    .isEqualTo(ForeignKeyColumn.JOINS);

            seedTickets(p);
            List<String> seeded = List.of(
                    "1|NEW|1|1|1|10|0",
                    "2|NEW|null|null|1|10|0",
                    "3|NEW|2|2|1|10|0");
            assertThat(p.rows(TICKETS)).containsExactlyElementsOf(seeded);

            // By its id and by its entity, at the root and inside an embeddable: Hibernate joins the target for each
            var filters = new LinkedHashMap<Function<Filters<TicketRow>, Filters<TicketRow>>,
                    ColumnField<TicketRow, Ticket, ?>>();
            filters.put(f -> f.eq(SOFT, 1L), SOFT);
            filters.put(f -> f.ne(SOFT, 1L), SOFT);
            for (var column : List.of(SOFT, SOFT_ENTITY, SPOT_SOFT)) {
                filters.put(f -> f.isNull(column), column);
                filters.put(f -> f.isNotNull(column), column);
            }
            filters.forEach((filter, column) -> {
                for (boolean entities : List.of(false, true)) {
                    var update = ModelUpdate.builder(TICKET).primaryKey(PrimaryKey.of(ID)).set(STATUS, "DONE")
                            .where(filter::apply);
                    var builtUpdate = entities ? update.throughEntities().build() : update.build();
                    refused(p, x -> x.update(builtUpdate), MqCode.MQ1004,
                            name(column), "always joins");

                    var delete = ModelDelete.builder(TICKET).primaryKey(PrimaryKey.of(ID)).where(filter::apply);
                    var builtDelete = entities ? delete.throughEntities().build() : delete.build();
                    refused(p, x -> x.delete(builtDelete), MqCode.MQ1004,
                            name(column), "always joins");
                }
                var upsert = upsert(new TicketRow(2L, "DONE", null, null),
                        u -> u.setFromRow(STATUS).where(filter::apply));
                refused(p, x -> x.insert(upsert), MqCode.MQ1004,
                        name(column), "always joins");
            });
            assertThat(p.rows(TICKETS)).containsExactlyElementsOf(seeded);

            // Way out: a basic attribute mapped to the foreign key column finds null-key and soft-deleted rows
            var updateNull = ModelUpdate.builder(TICKET).primaryKey(PrimaryKey.of(ID)).set(STATUS, "NO_SOFT")
                    .where(f -> f.isNull(SOFT_KEY)).build();
            assertThat(write(p, x -> x.update(updateNull))).isEqualTo(1);
            var updateDeleted = ModelUpdate.builder(TICKET).primaryKey(PrimaryKey.of(ID)).set(STATUS, "GONE_SOFT")
                    .where(f -> f.eq(SOFT_KEY, 2L)).build();
            assertThat(write(p, x -> x.update(updateDeleted))).isEqualTo(1);
            assertThat(p.rows(TICKETS)).containsExactly(
                    "1|NEW|1|1|1|10|0",
                    "2|NO_SOFT|null|null|1|10|1",
                    "3|GONE_SOFT|2|2|1|10|1");

            var upsertNull = upsert(new TicketRow(2L, "UPSERTED", null, null),
                    u -> u.setFromRow(STATUS).where(f -> f.isNull(SOFT_KEY)));
            write(p, x -> x.insert(upsertNull));
            assertThat(p.rows("select status, version from mq_fk_ticket where id = 2"))
                    .containsExactly("UPSERTED|2");

            var deleteNull = ModelDelete.builder(TICKET).primaryKey(PrimaryKey.of(ID))
                    .where(f -> f.isNull(SOFT_KEY)).build();
            assertThat(write(p, x -> x.delete(deleteNull))).isEqualTo(1);
            assertThat(p.rows("select id from mq_fk_ticket order by id")).containsExactly("1", "3");
        }
    }

    @TckTest
    void ac_wrt_58_a_write_filter_on_a_restricted_to_one_is_mq1004_on_hibernate_7_and_runs_on_6(TckDatabase db) {
        try (InsertProbes p = open(db)) {
            var support = new HibernateProviderSupport();
            boolean h7 = InsertProbes.hibernateMajor() >= 7;
            ForeignKeyColumn expected = h7 ? ForeignKeyColumn.TARGET_JOINED : ForeignKeyColumn.LOCAL_COLUMN;
            assertThat(support.foreignKeyColumn(p.factory(), Ticket.class, "filtered")).isEqualTo(expected);
            assertThat(support.foreignKeyColumn(p.factory(), Ticket.class, "filtered.id")).isEqualTo(expected);

            seedTickets(p);
            var updateNull = ModelUpdate.builder(TICKET).primaryKey(PrimaryKey.of(ID)).set(STATUS, "NO_FLT")
                    .where(f -> f.isNull(FILTERED)).build();
            var updateLive = ModelUpdate.builder(TICKET).primaryKey(PrimaryKey.of(ID)).set(STATUS, "LIVE_FLT")
                    .where(f -> f.eq(FILTERED, 1L)).build();
            var deleteNull = ModelDelete.builder(TICKET).primaryKey(PrimaryKey.of(ID))
                    .where(f -> f.isNull(FILTERED)).build();
            var upsertNull = upsert(new TicketRow(2L, "UPSERTED", null, null),
                    u -> u.setFromRow(STATUS).where(f -> f.isNull(FILTERED)));

            if (h7) {
                refused(p, x -> x.update(updateNull), MqCode.MQ1004,
                        "TicketRow.filtered", "always joins");
                refused(p, x -> x.update(updateLive), MqCode.MQ1004,
                        "TicketRow.filtered", "always joins");
                refused(p, x -> x.delete(deleteNull), MqCode.MQ1004,
                        "TicketRow.filtered", "always joins");
                refused(p, x -> x.insert(upsertNull), MqCode.MQ1004,
                        "TicketRow.filtered", "always joins");
                assertThat(p.rows(TICKETS)).containsExactly(
                        "1|NEW|1|1|1|10|0",
                        "2|NEW|null|null|1|10|0",
                        "3|NEW|2|2|1|10|0");

                // Basic attribute of the key column works on 7 too
                var byKey = ModelUpdate.builder(TICKET).primaryKey(PrimaryKey.of(ID)).set(STATUS, "NO_FLT")
                        .where(f -> f.isNull(FILTERED_KEY)).build();
                assertThat(write(p, x -> x.update(byKey))).isEqualTo(1);
                assertThat(p.rows("select status from mq_fk_ticket where id = 2")).containsExactly("NO_FLT");
            } else {
                assertThat(write(p, x -> x.update(updateNull))).isEqualTo(1);
                assertThat(write(p, x -> x.update(updateLive))).isEqualTo(1);
                assertThat(p.rows("select id, status from mq_fk_ticket order by id"))
                        .containsExactly("1|LIVE_FLT", "2|NO_FLT", "3|NEW");
                write(p, x -> x.insert(upsertNull));
                assertThat(p.rows("select status from mq_fk_ticket where id = 2")).containsExactly("UPSERTED");
                assertThat(write(p, x -> x.delete(deleteNull))).isEqualTo(1);
                assertThat(p.rows("select id from mq_fk_ticket order by id")).containsExactly("1", "3");
            }
        }
    }

    // ---- AC-WRT-58 part 2: setFromRow of entity-typed to-one inside embeddable with where

    @TckTest
    void ac_wrt_58_set_from_row_of_an_entity_to_one_in_an_embeddable_with_where_writes_local_and_refuses_others(
            TckDatabase db) {
        try (InsertProbes p = open(db)) {
            seedTickets(p);
            var p2 = new Party(2L, 20L);

            // LOCAL_COLUMN target id: stores the incoming key when where matches, leaves stored row when not
            write(p, x -> x.insert(upsertWith(PAYER, new TicketRow(1L, "PAID", p2, null),
                    u -> u.setFromRow(PAYER).set(STATUS, "PAID").where(f -> f.eq(STATUS, "NEW")))));
            assertThat(p.rows("select id, status, payer_id, agent_code, version from mq_fk_ticket where id = 1"))
                    .containsExactly("1|PAID|2|10|1");

            write(p, x -> x.insert(upsertWith(PAYER, new TicketRow(1L, "OTHER", new Party(3L, 30L), null),
                    u -> u.setFromRow(PAYER).set(STATUS, "OTHER").where(f -> f.eq(STATUS, "NEW")))));
            assertThat(p.rows("select id, status, payer_id, agent_code, version from mq_fk_ticket where id = 1"))
                    .containsExactly("1|PAID|2|10|1");

            // where reads the assigned to-one, incoming null: payer_id written last so MySQL keeps status = CLEARED
            write(p, x -> x.insert(upsertWith(PAYER, new TicketRow(1L, "CLEARED", null, null),
                    u -> u.setFromRow(PAYER).set(STATUS, "CLEARED").where(f -> f.isNotNull(PAYER)))));
            assertThat(p.rows("select id, status, payer_id, agent_code, version from mq_fk_ticket where id = 1"))
                    .containsExactly("1|CLEARED|null|10|2");

            // The key holds the code, so the conditional rewrite needs a loaded target.
            refused(p, x -> x.insert(upsertWith(AGENT, new TicketRow(1L, "PAID", null, p2),
                    u -> u.setFromRow(AGENT).where(f -> f.eq(STATUS, "CLEARED")))),
                    MqCode.MQ1804, "set(TicketRow.spot.agent, entity)", "the loaded target entity");
            assertThat(p.rows("select id, status, payer_id, agent_code, version from mq_fk_ticket where id = 1"))
                    .containsExactly("1|CLEARED|null|10|2");

            // Without a where, setFromRow of agent still works; set and setNull with a where stay working
            write(p, x -> x.insert(upsertWith(AGENT, new TicketRow(1L, "PAID", null, p2),
                    u -> u.setFromRow(AGENT))));
            assertThat(p.rows("select agent_code, version from mq_fk_ticket where id = 1")).containsExactly("20|3");

            var agent = p.factory().fromTransaction(s -> s.find(Party.class, 3L));
            write(p, x -> x.insert(upsert(new TicketRow(1L, "PAID", null, null),
                    u -> u.set(AGENT, agent).where(f -> f.eq(STATUS, "CLEARED")))));
            assertThat(p.rows("select agent_code, version from mq_fk_ticket where id = 1")).containsExactly("30|4");

            write(p, x -> x.insert(upsert(new TicketRow(1L, "PAID", null, null),
                    u -> u.setNull(AGENT).where(f -> f.eq(STATUS, "CLEARED")))));
            assertThat(p.rows("select agent_code, version from mq_fk_ticket where id = 1")).containsExactly("null|5");
        }
    }

    // ---- helpers

    private static String name(ColumnField<?, ?, ?> column) {
        return "TicketRow." + column.name();
    }

    private static InsertProbes open(TckDatabase db) {
        return InsertProbes.withRoots(db, Party.class, SoftTarget.class, FilteredTarget.class, Ticket.class);
    }

    private static void seedTickets(InsertProbes p) {
        p.jdbc("delete from mq_fk_ticket");
        p.jdbc("delete from mq_fk_soft");
        p.jdbc("delete from mq_fk_filtered");
        p.jdbc("delete from mq_fk_party");
        p.factory().inTransaction(s -> {
            for (long i = 1; i <= 3; i++) {
                s.persist(new Party(i, i * 10));
            }
            var s1 = new SoftTarget(1L, "live");
            var s2 = new SoftTarget(2L, "gone");
            s.persist(s1);
            s.persist(s2);
            s.flush();
            s.remove(s2);

            s.persist(new FilteredTarget(1L, true));
            s.persist(new FilteredTarget(2L, false));
        });
        p.jdbc("insert into mq_fk_ticket (id, status, soft_id, filtered_id, payer_id, agent_code, version) "
                + "values (1, 'NEW', 1, 1, 1, 10, 0)");
        p.jdbc("insert into mq_fk_ticket (id, status, soft_id, filtered_id, payer_id, agent_code, version) "
                + "values (2, 'NEW', null, null, 1, 10, 0)");
        p.jdbc("insert into mq_fk_ticket (id, status, soft_id, filtered_id, payer_id, agent_code, version) "
                + "values (3, 'NEW', 2, 2, 1, 10, 0)");
    }

    private static ModelInsert<Ticket, TicketRow> upsert(TicketRow row,
            Function<ConflictUpdate<Ticket, TicketRow>, ConflictUpdate.Action<Ticket, TicketRow>> action) {
        var columns = InsertColumns.<TicketRow, Ticket>of(TICKET).addKey(ID, TicketRow::id)
                .add(STATUS, TicketRow::status);
        return ValuesInsert.builder(columns, Long.class, List.of(row))
                .onConflict(ID).doUpdate(action).anyUniqueKey().build();
    }

    private static <C> ModelInsert<Ticket, TicketRow> upsertWith(ColumnField<TicketRow, Ticket, C> column,
            TicketRow row,
            Function<ConflictUpdate<Ticket, TicketRow>, ConflictUpdate.Action<Ticket, TicketRow>> action) {
        var columns = InsertColumns.<TicketRow, Ticket>of(TICKET).addKey(ID, TicketRow::id)
                .add(STATUS, TicketRow::status)
                .add(column, r -> column == PAYER ? (C) r.payer() : (C) r.agent());
        return ValuesInsert.builder(columns, Long.class, List.of(row))
                .onConflict(ID).doUpdate(action).anyUniqueKey().build();
    }

    private static long write(InsertProbes p, ToLongFunction<ModelQueryExecutor<Ticket>> work) {
        p.forget();
        return p.factory().fromTransaction(session -> work.applyAsLong(
                ModelQueryExecutor.create(session, Ticket.class, ModelQueryConfig.defaults())));
    }

    private static void refused(InsertProbes p, ToLongFunction<ModelQueryExecutor<Ticket>> work, MqCode code,
            String... parts) {
        assertThatThrownBy(() -> write(p, work))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    for (String part : parts) {
                        assertThat(e.getMessage()).contains(part);
                    }
                });
        assertThat(p.statements()).isEmpty();
    }

    record TicketRow(Long id, String status, Party payer, Party agent) {}

    @Entity
    @Table(name = "mq_fk_party")
    static class Party {
        @Id Long id;

        @Column(unique = true, nullable = false)
        Long code;

        String name;

        Party() {}

        Party(Long id, Long code) {
            this.id = id;
            this.code = code;
        }
    }

    @Entity
    @Table(name = "mq_fk_soft")
    @SoftDelete
    static class SoftTarget {
        @Id Long id;
        String name;

        SoftTarget() {}

        SoftTarget(Long id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    @Entity
    @Table(name = "mq_fk_filtered")
    @SQLRestriction("active = true")
    static class FilteredTarget {
        @Id Long id;
        boolean active;

        FilteredTarget() {}

        FilteredTarget(Long id, boolean active) {
            this.id = id;
            this.active = active;
        }
    }

    @Embeddable
    static class Spot {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "payer_id")
        Party payer;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "agent_code", referencedColumnName = "code")
        Party agent;

        @ManyToOne
        @JoinColumn(name = "spot_soft_id")
        SoftTarget soft;
    }

    @Entity
    @Table(name = "mq_fk_ticket")
    static class Ticket {
        @Id Long id;
        String status;

        @ManyToOne
        @JoinColumn(name = "soft_id")
        SoftTarget soft;

        @Column(name = "soft_id", insertable = false, updatable = false)
        Long softKey;

        @ManyToOne
        @JoinColumn(name = "filtered_id")
        FilteredTarget filtered;

        @Column(name = "filtered_id", insertable = false, updatable = false)
        Long filteredKey;

        @Embedded
        Spot spot;

        @Version
        Long version;
    }
}
