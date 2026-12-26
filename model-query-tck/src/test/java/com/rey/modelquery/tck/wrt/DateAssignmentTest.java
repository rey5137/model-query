package com.rey.modelquery.tck.wrt;

import static com.rey.modelquery.tck.wrt.BulkWriteTest.writes;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.WriteAssignment;
import com.rey.modelquery.jpa.WriteKind;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsSourceEntity;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import jakarta.persistence.Version;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import java.util.stream.IntStream;

/**
 * Write assignments declared {@code java.util.Date} on {@code Date} attributes stored as a {@code DATE}, a
 * {@code TIME} and a {@code TIMESTAMP}, with and without {@code @Temporal}, through every write that applies one
 * (spec api/14 R-WRT-49, D-122, D-389).
 */
class DateAssignmentTest {

    /** The day, the time and the moments stored; the fraction shows in none of them but the last two. */
    private static final String ROWS = "select id, name, cast(born_on as char(10)), cast(rings_at as char(8)), "
            + "cast(logged_at as char(23)), cast(seen_at as char(23)) from mq_dated order by id";
    private static final String NOW = "2024-05-06|07:08:09|2024-05-06 07:08:09.125|2024-05-06 07:08:09.125";
    private static final String NONE = "null|null|null|null";

    record Row(Long id, String name) {}

    record Source(Long id) {}

    private static final TableField<Dated, Dated> ROOT = TableField.root(Dated.class);
    private static final TableField<InsSourceEntity, InsSourceEntity> SOURCE = TableField.root(InsSourceEntity.class);
    private static final ColumnField<Row, Dated, Long> ID = ColumnField.of(Row.class, ROOT, "id", Long.class);
    private static final ColumnField<Row, Dated, String> NAME = ColumnField.of(Row.class, ROOT, "name", String.class);
    private static final ColumnField<Source, InsSourceEntity, Long> SOURCE_ID =
            ColumnField.of(Source.class, SOURCE, "id", Long.class);
    private static final InsertColumns<Row, Dated> COLUMNS =
            InsertColumns.<Row, Dated>of(ROOT).addKey(ID, Row::id).add(NAME, Row::name);

    // ---- AC-WRT-54

    @TckTest
    void ac_wrt_54_a_bulk_update_chunked_or_not_sets_date_assignments(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Dated.class)) {
            seed(p, 3);
            var calls = new AtomicInteger();
            var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(NAME, "N")
                    .where(f -> f.lte(ID, 2L));

            assertThat(write(p, WriteKind.UPDATE, now(calls), executor -> executor.update(update.build())))
                    .isEqualTo(2);
            assertThat(p.rows(ROWS)).containsExactly("1|N|" + NOW, "2|N|" + NOW, "3|r3|" + NONE);

            seed(p, 3);
            calls.set(0);
            var chunked = update.chunked(ChunkOptions.size(1)).build();
            assertThat(write(p, WriteKind.UPDATE, now(calls), executor -> executor.update(chunked))).isEqualTo(2);
            assertThat(p.rows(ROWS)).containsExactly("1|N|" + NOW, "2|N|" + NOW, "3|r3|" + NONE);
            assertThat(calls).hasValue(4); // one per attribute, whatever the chunks
        }
    }

    @TckTest
    void ac_wrt_54_an_entity_mode_update_sets_date_assignments_and_leaves_a_row_holding_them_clean(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Dated.class)) {
            seed(p, 2);
            var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(NAME, "N")
                    .where(f -> f.lte(ID, 1L)).throughEntities().build();

            // A whole second: Hibernate 7 reads a TIME back without its fraction, so one with a fraction differs.
            Supplier<Date> second = () -> at(0);

            write(p, WriteKind.UPDATE, second, executor -> executor.update(update));
            assertThat(writes(p.statements(), "update")).hasSize(1);
            assertThat(p.rows("select id, name, cast(born_on as char(10)), cast(rings_at as char(8)), "
                    + "cast(logged_at as char(19)), cast(seen_at as char(19)) from mq_dated order by id"))
                    .containsExactly("1|N|2024-05-06|07:08:09|2024-05-06 07:08:09|2024-05-06 07:08:09",
                            "2|r2|" + NONE);

            write(p, WriteKind.UPDATE, second, executor -> executor.update(update));
            assertThat(writes(p.statements(), "update")).isEmpty();
            assertThat(p.rows("select version from mq_dated order by id")).containsExactly("1", "0");
        }
    }

    @TckTest
    void ac_wrt_54_insert_values_and_an_insert_select_write_date_assignments(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Dated.class)) {
            var calls = new AtomicInteger();
            var values = ValuesInsert.builder(COLUMNS, Long.class, List.of(new Row(1L, "a"), new Row(2L, "b")))
                    .build();
            assertThat(write(p, WriteKind.INSERT, now(calls), executor -> executor.insert(values))).isEqualTo(2);
            assertThat(calls).hasValue(4);
            assertThat(p.rows(ROWS)).containsExactly("1|a|" + NOW, "2|b|" + NOW);

            var keys = InsertColumns.<Row, Dated>of(ROOT).addKey(ID, Row::id);
            var select = ModelInsert.select(keys, SOURCE).map(ID, SOURCE_ID).set(NAME, "s")
                    .where(f -> f.lte(SOURCE_ID, 2L));
            for (var insert : List.of(select.build(), select.chunked(ChunkOptions.size(1)).build())) {
                p.jdbc("delete from mq_dated");
                assertThat(write(p, WriteKind.INSERT, now(calls), executor -> executor.insert(insert))).isEqualTo(2);
                assertThat(p.rows(ROWS)).containsExactly("1|s|" + NOW, "2|s|" + NOW);
            }
        }
    }

    @TckTest
    void ac_wrt_54_a_do_update_sets_date_assignments(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Dated.class)) {
            seed(p, 2);
            var upsert = ValuesInsert.builder(COLUMNS, Long.class, List.of(new Row(1L, "N"))).onConflict(ID)
                    .doUpdate(u -> u.setFromRow(NAME)).anyUniqueKey().build();

            write(p, WriteKind.UPDATE, now(new AtomicInteger()), executor -> executor.insert(upsert));

            assertThat(p.rows(ROWS)).containsExactly("1|N|" + NOW, "2|r2|" + NONE);
        }
    }

    @TckTest
    void ac_wrt_54_persist_sets_date_assignments(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Dated.class)) {
            var persist = ModelPersist.of(COLUMNS, Long.class, new Row(7L, "P"));

            write(p, WriteKind.INSERT, now(new AtomicInteger()), executor -> executor.persist(persist));

            assertThat(p.rows(ROWS)).containsExactly("7|P|" + NOW);
        }
    }

    /** A supplier declared {@code Date} may return any subtype: a {@code Timestamp} keeps its nanoseconds. */
    @TckTest
    void ac_wrt_54_a_date_assignment_supplied_a_timestamp_writes_its_microseconds(TckDatabase db) {
        try (InsertProbes p = InsertProbes.withRoots(db, Dated.class)) {
            Supplier<Date> stamp = () -> Timestamp.valueOf("2024-05-06 07:08:09.123456");
            var insert = ValuesInsert.builder(COLUMNS, Long.class, List.of(new Row(1L, "a"))).build();
            var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(NAME, "N").whereKey(1L).build();
            String moments = "select cast(born_on as char(10)), cast(rings_at as char(8)), "
                    + "cast(logged_at as char(26)), cast(seen_at as char(26)) from mq_dated";
            String expected = "2024-05-06|07:08:09|2024-05-06 07:08:09.123456|2024-05-06 07:08:09.123456";

            write(p, WriteKind.INSERT, stamp, executor -> executor.insert(insert));
            assertThat(p.rows(moments)).containsExactly(expected);

            p.jdbc("update mq_dated set born_on = null, rings_at = null, logged_at = null, seen_at = null");
            write(p, WriteKind.UPDATE, stamp, executor -> executor.update(update));
            assertThat(p.rows(moments)).containsExactly(expected);

            var entities = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(NAME, "N")
                    .whereKey(1L).throughEntities().build();
            // Keep the TIME fraction Hibernate 7 drops on read out of this dirty check.
            var timestamps = List.of("loggedAt", "seenAt");
            write(p, WriteKind.UPDATE, stamp, timestamps, executor -> executor.update(entities));
            assertThat(writes(p.statements(), "update")).isEmpty();
            assertThat(p.rows(moments)).containsExactly(expected);

            p.jdbc("update mq_dated set logged_at = null, seen_at = null");
            write(p, WriteKind.UPDATE, stamp, timestamps, executor -> executor.update(entities));
            assertThat(p.rows(moments)).containsExactly(expected);

            p.jdbc("delete from mq_dated");
            var persist = ModelPersist.of(COLUMNS, Long.class, new Row(2L, "b"));
            write(p, WriteKind.INSERT, stamp, executor -> executor.persist(persist));
            assertThat(p.rows(moments)).containsExactly(expected);
        }
    }

    // ---- fixtures

    /** A plain {@code Date} per call, counted in {@code calls}. */
    private static Supplier<Date> now(AtomicInteger calls) {
        return () -> {
            calls.incrementAndGet();
            return at(125);
        };
    }

    /** A plain {@code Date} at 07:08:09 local time on 6 May 2024, and {@code millis}. */
    private static Date at(int millis) {
        return Date.from(LocalDateTime.of(2024, 5, 6, 7, 8, 9, millis * 1_000_000).atZone(ZoneId.systemDefault())
                .toInstant());
    }

    /** Rows {@code 1} to {@code n}, each named {@code r<id>}, with no date, at version 0. */
    private static void seed(InsertProbes p, int n) {
        p.jdbc("delete from mq_dated");
        IntStream.rangeClosed(1, n).forEach(id ->
                p.jdbc("insert into mq_dated (id, name, version) values (" + id + ", 'r" + id + "', 0)"));
    }

    /** Commits {@code work} under a {@code Date} assignment of {@code value} on each date, for {@code kind}. */
    private static long write(InsertProbes p, WriteKind kind, Supplier<Date> value,
            ToLongFunction<ModelQueryExecutor<Dated>> work) {
        return write(p, kind, value, List.of("bornOn", "ringsAt", "loggedAt", "seenAt"), work);
    }

    private static long write(InsertProbes p, WriteKind kind, Supplier<Date> value, List<String> attributes,
            ToLongFunction<ModelQueryExecutor<Dated>> work) {
        var config = ModelQueryConfig.defaults().writeAssignments(
                attributes.stream()
                        .map(attribute -> WriteAssignment.of(Dated.class, attribute, Date.class, kind, value))
                        .toList());
        p.forget();
        return p.factory().fromTransaction(session -> work.applyAsLong(
                ModelQueryExecutor.create(session, Dated.class, config)));
    }

    @Entity
    @Table(name = "mq_dated")
    static class Dated {
        @Id Long id;

        String name;

        @Temporal(TemporalType.DATE)
        @Column(name = "born_on")
        Date bornOn;

        @Temporal(TemporalType.TIME)
        @Column(name = "rings_at")
        Date ringsAt;

        @Temporal(TemporalType.TIMESTAMP)
        @Column(name = "logged_at")
        Date loggedAt;

        @Column(name = "seen_at")
        Date seenAt;

        @Version
        Integer version;
    }
}
