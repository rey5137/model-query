package com.rey.modelquery.tck.wrt;

import static com.rey.modelquery.tck.wrt.BulkWriteTest.writes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnConverter;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FilterOperator;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.core.WindowField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.VendorAggregates;
import com.rey.modelquery.tck.vnd.ins.InsSourceEntity;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Converter;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.TimeZone;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.h2.util.DateTimeUtils;
import org.junit.jupiter.api.parallel.Isolated;

/** Plain model values with a different offset on the date written and on the day a TIME uses (AC-WRT-59). */
@Isolated
class DateModelWriteTest {

    private static final ZoneId ZONE = ZoneId.of("America/New_York");
    private static final LocalDateTime LOCAL = LocalDateTime.of(2024, 5, 6, 7, 8, 9);
    private static final ChunkOptions ONE = ChunkOptions.size(1);

    record Row(Long id, Date value) {}

    private static final TableField<Event, Event> ROOT = TableField.root(Event.class);
    private static final TableField<InsSourceEntity, InsSourceEntity> SOURCE = TableField.root(InsSourceEntity.class);
    private static final ColumnField<Row, InsSourceEntity, Long> SOURCE_ID =
            ColumnField.of(Row.class, SOURCE, "id", Long.class);
    private static final OrderedColumnField<Row, Event, Long> ID =
            ColumnField.of(Row.class, ROOT, "id", Long.class);
    private static final InsertColumns<Row, Event> KEY = InsertColumns.<Row, Event>of(ROOT).addKey(ID, Row::id);

    private record Target(ColumnField<Row, Event, Date> column, String sql, String expected) {
        Target(String path, String sql, String expected) {
            this(ColumnField.of(Row.class, ROOT, path, Date.class), sql, expected);
        }

        void check(InsertProbes p) {
            assertThat(p.rows("select cast(" + sql + " as char(" + expected.length()
                    + ")) from mq_date_model order by id")).as(column.toString()).containsExactly(expected, expected);
        }
    }

    private static List<Target> targets() {
        String date = LOCAL.toLocalDate().toString();
        String time = LOCAL.toLocalTime().toString();
        String timestamp = date + " " + time;
        return List.of(new Target("bornOn", "born_on", date), new Target("ringsAt", "rings_at", time),
                new Target("loggedAt", "logged_at", timestamp), new Target("seenAt", "seen_at", timestamp),
                new Target("details.day", "detail_day", date), new Target("details.time", "detail_time", time),
                new Target("details.stamp", "detail_stamp", timestamp));
    }

    @TckTest
    void ac_wrt_59_values_rows_and_constants(TckDatabase db) {
        inZone(db, false, p -> each((target, rows) -> {
            var column = target.column();
            var read = ValuesInsert.builder(KEY.add(column, Row::value), Long.class, rows);
            var set = ValuesInsert.builder(KEY, Long.class, rows).set(column, rows.get(0).value());
            assertAll(() -> inserted(p, target, read.build()), () -> inserted(p, target, read.chunked(ONE).build()),
                    () -> inserted(p, target, set.build()), () -> inserted(p, target, set.chunked(ONE).build()));
        }));
    }

    @TckTest
    void ac_wrt_59_select_constants(TckDatabase db) {
        inZone(db, false, p -> each((target, rows) -> {
            var select = ModelInsert.select(KEY, SOURCE).map(ID, SOURCE_ID).set(target.column(), rows.get(0).value())
                    .where(f -> f.lte(SOURCE_ID, 2L));
            assertAll(() -> inserted(p, target, select.build()),
                    () -> inserted(p, target, select.chunked(ONE).build()));
        }));
    }

    @TckTest
    void ac_wrt_59_conflict_constants(TckDatabase db) {
        inZone(db, false, p -> each((target, rows) -> {
            seed(p);
            var upsert = ValuesInsert.builder(KEY, Long.class, rows).onConflict(ID)
                    .doUpdate(u -> u.set(target.column(), rows.get(0).value())).anyUniqueKey().build();
            write(p, x -> x.insert(upsert));
            target.check(p);
        }));
    }

    @TckTest
    void ac_wrt_59_bulk_update(TckDatabase db) {
        bulk(db, false);
    }

    @TckTest
    void ac_wrt_59_bulk_update_under_inline_handling(TckDatabase db) {
        bulk(db, true);
    }

    private static void bulk(TckDatabase db, boolean inline) {
        inZone(db, inline, p -> each((target, rows) -> {
            var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
                    .set(target.column(), rows.get(0).value()).where(f -> f.lte(ID, 2L));
            assertAll(List.of(update.build(), update.chunked(ONE).build()).stream().map(u -> () -> {
                seed(p);
                write(p, x -> x.update(u));
                target.check(p);
            }));
        }));
    }

    @TckTest
    void ac_wrt_59_entity_mode_keeps_a_matching_row_clean(TckDatabase db) {
        inZone(db, false, p -> each((target, rows) -> {
            seed(p);
            var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
                    .set(target.column(), rows.get(0).value()).where(f -> f.lte(ID, 2L)).throughEntities().build();
            write(p, x -> x.update(update));
            target.check(p);
            p.forget();
            write(p, x -> x.update(update));
            assertThat(writes(p.statements(), "update")).as(target.column().toString()).isEmpty();
            assertThat(p.rows("select version from mq_date_model")).containsExactly("1", "1");
        }));
    }

    @TckTest
    void ac_wrt_59_persist(TckDatabase db) {
        inZone(db, false, p -> each((target, rows) -> {
            p.jdbc("delete from mq_date_model");
            var columns = KEY.add(target.column(), Row::value);
            write(p, x -> rows.forEach(row -> x.persist(ModelPersist.of(columns, Long.class, row))));
            target.check(p);
        }));
    }

    @TckTest
    void ac_wrt_59_entity_writes_keep_timestamp_microseconds(TckDatabase db) {
        inZone(db, false, p -> {
            var logged = ColumnField.of(Row.class, ROOT, "loggedAt", Date.class);
            var seen = ColumnField.of(Row.class, ROOT, "seenAt", Date.class);
            var stamp = Timestamp.valueOf(LOCAL.withNano(123456000));
            var columns = KEY.add(logged, Row::value).add(seen, Row::value);
            var persist = ModelPersist.of(columns, Long.class, new Row(1L, stamp));
            write(p, x -> x.persist(persist));
            p.jdbc("insert into mq_date_model (id, version) values (2, 0)");
            var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(logged, stamp).set(seen, stamp)
                    .whereKey(2L).throughEntities().build();
            write(p, x -> x.update(update));
            String moments = "select cast(logged_at as char(26)), cast(seen_at as char(26)), version "
                    + "from mq_date_model order by id";
            String expected = "2024-05-06 07:08:09.123456|2024-05-06 07:08:09.123456|";
            assertThat(p.rows(moments)).containsExactly(expected + "0", expected + "1");
            p.forget();
            write(p, x -> x.update(update));
            assertThat(writes(p.statements(), "update")).isEmpty();
            assertThat(p.rows(moments)).containsExactly(expected + "0", expected + "1");
        });
    }

    @TckTest
    void ac_wrt_59_by_keys_matches_plain_dates_to_timestamp_rows(TckDatabase db) {
        inZone(db, false, p -> {
            Date value = Date.from(LOCAL.atZone(ZONE).toInstant());
            Date missing = Date.from(LOCAL.plusSeconds(1).atZone(ZONE).toInstant());
            p.jdbc("insert into mq_date_model (id, logged_at, seen_at, version) "
                    + "values (1, '2024-05-06 07:08:09', '2024-05-06 07:08:09', 0)");
            assertAll(List.of("seenAt", "loggedAt").stream().map(path -> () -> {
                var column = ColumnField.of(Row.class, ROOT, path, Date.class);
                var query = ModelQuery.builder(ROOT, r -> new Row(r.get(ID), null)).select(SelectSet.of(ID))
                        .primaryKey(PrimaryKey.of(column)).build();
                write(p, x -> {
                    var found = x.byKeys(query, List.of(value, missing, value));
                    assertThat(found.keySet()).as(path).containsExactly(value);
                    assertThat(found.keySet().iterator().next()).isSameAs(value);
                    assertThat(found.get(value)).isEqualTo(new Row(1L, null));
                });
            }));
        });
    }

    @TckTest
    void ac_wrt_59_by_keys_binds_the_same_date_as_one_for_a_text_converter(TckDatabase db) {
        inZone(db, false, p -> {
            Date value = Date.from(LOCAL.atZone(ZONE).toInstant());
            p.jdbc("insert into mq_date_model (id, version) values (1, 0)");
            // Bind directly by the JPA path: Hibernate 6.6 passes Date to the converter, 7.4 passes Timestamp.
            p.factory().inTransaction(em -> {
                var update = em.getCriteriaBuilder().createCriteriaUpdate(Event.class);
                var root = update.from(Event.class);
                update.set(root.<Date>get("dateText"), value);
                assertThat(em.createQuery(update).executeUpdate()).isOne();
            });
            var column = ColumnField.of(Row.class, ROOT, "dateText", Date.class);
            var query = ModelQuery.builder(ROOT, r -> new Row(r.get(ID), null)).select(SelectSet.of(ID))
                    .primaryKey(PrimaryKey.of(column)).build();
            var expected = new Row(1L, null);
            assertAll(
                    () -> write(p, x -> assertThat(x.one(query, value)).as("one").contains(expected)),
                    () -> write(p, x -> assertThat(x.byKeys(query, List.of(value))).as("byKeys")
                            .containsOnlyKeys(value).containsEntry(value, expected)));
        });
    }

    @TckTest
    void ac_wrt_59_converted_and_null_values(TckDatabase db) {
        inZone(db, false, p -> {
            var time = ColumnField.of(Row.class, ROOT, "ringsAt", Long.class, Date.class, new Millis());
            var date = ColumnField.of(Row.class, ROOT, "bornOn", Date.class);
            var columns = KEY.add(time, r -> r.value() == null ? null : r.value().getTime()).add(date, Row::value);
            var rows = List.of(new Row(1L, Date.from(LOCAL.atZone(ZONE).toInstant())), new Row(2L, null));
            var insert = ValuesInsert.builder(columns, Long.class, rows).build();
            write(p, x -> x.insert(insert));
            assertThat(p.rows("select cast(born_on as char(10)), cast(rings_at as char(8)) "
                    + "from mq_date_model order by id"))
                    .containsExactly(LOCAL.toLocalDate() + "|" + LOCAL.toLocalTime(), "null|null");
        });
    }

    @TckTest
    void ac_wrt_59_filters_find_inserted_and_updated_dates(TckDatabase db) {
        filters(db, false);
    }

    @TckTest
    void ac_wrt_59_filters_under_inline_handling(TckDatabase db) {
        filters(db, true);
    }

    private record Comparison(String name, UnaryOperator<Filters<Row>> filter, List<Long> ids) {}

    private static void filters(TckDatabase db, boolean inline) {
        inZone(db, inline, p -> {
            Date value = Date.from(LOCAL.atZone(ZONE).toInstant());
            var same = List.of(1L, 2L);
            var other = List.of(3L, 4L);
            var atLeast = List.of(1L, 2L, 3L);
            var atMost = List.of(1L, 2L, 4L);
            assertAll(List.of("bornOn", "ringsAt").stream().map(path -> () -> {
                var column = ColumnField.of(Row.class, ROOT, path, Date.class);
                var comparisons = List.of(
                        new Comparison("eq", f -> f.eq(column, value), same),
                        new Comparison("ne", f -> f.ne(column, value), other),
                        new Comparison("in", f -> f.in(column, List.of(value)), same),
                        new Comparison("notIn", f -> f.notIn(column, List.of(value)), other),
                        new Comparison("gt", f -> f.gt(column, value), List.of(3L)),
                        new Comparison("lt", f -> f.lt(column, value), List.of(4L)),
                        new Comparison("range", f -> f.range(column, Optional.of(value), Optional.empty()), atLeast),
                        new Comparison("distinctFrom", f -> f.distinctFrom(column, value), other),
                        new Comparison("gte", f -> f.gte(column, value), atLeast),
                        new Comparison("lte", f -> f.lte(column, value), atMost),
                        new Comparison("between", f -> f.between(column, value, value), same),
                        new Comparison("notDistinctFrom", f -> f.notDistinctFrom(column, value), same));
                assertAll(comparisons.stream().map(test -> () -> roundTrip(p, column, value, test)));
            }));
        });
    }

    private static void roundTrip(InsertProbes p, ColumnField<Row, Event, Date> column, Date value, Comparison test) {
        Date later = Date.from(LOCAL.plusDays(1).plusHours(2).atZone(ZONE).toInstant());
        Date earlier = Date.from(LOCAL.minusDays(1).minusMinutes(30).atZone(ZONE).toInstant());
        var rows = List.of(new Row(1L, value), new Row(2L, later), new Row(3L, later), new Row(4L, earlier));
        var marker = ColumnField.of(Row.class, ROOT, "loggedAt", Date.class);
        var insert = ValuesInsert.builder(KEY.add(column, Row::value), Long.class, rows).build();
        var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(column, value)
                .where(f -> f.eq(ID, 2L)).build();
        p.jdbc("delete from mq_date_model");
        write(p, x -> {
            x.insert(insert);
            x.update(update);
        });

        var query = ModelQuery.builder(ROOT, r -> new Row(r.get(ID), null)).select(SelectSet.of(ID))
                .primaryKey(PrimaryKey.of(ID)).where(test.filter()).orderBy(ID.asc()).build();
        var change = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(marker, value)
                .where(test.filter()).build();
        var conflict = ValuesInsert.builder(KEY, Long.class, rows).onConflict(ID)
                .doUpdate(u -> u.set(marker, value).where(test.filter())).anyUniqueKey().build();
        var delete = ModelDelete.builder(ROOT).primaryKey(PrimaryKey.of(ID)).where(test.filter()).build();
        String label = column.name() + " " + test.name();
        assertAll(label,
                () -> write(p, x -> assertThat(x.list(query, Limit.unlimited()).stream().map(Row::id).toList())
                        .as(label + " query").isEqualTo(test.ids())),
                () -> {
                    write(p, x -> x.update(change));
                    assertThat(marked(p)).as(label + " update").isEqualTo(test.ids());
                },
                () -> {
                    p.jdbc("update mq_date_model set logged_at = null");
                    write(p, x -> x.insert(conflict));
                    assertThat(marked(p)).as(label + " conflict").isEqualTo(test.ids());
                },
                () -> {
                    write(p, x -> x.delete(delete));
                    var remaining = rows.stream().map(Row::id).filter(id -> !test.ids().contains(id)).toList();
                    assertThat(p.rows("select id from mq_date_model order by id")).as(label + " delete")
                            .isEqualTo(remaining.stream().map(Object::toString).toList());
                });
        assertThat(query.conditions().where().get(0).values().get(0)).isExactlyInstanceOf(Date.class).isEqualTo(value);
    }

    private static List<Long> marked(InsertProbes p) {
        return p.rows("select id from mq_date_model where logged_at is not null order by id").stream()
                .map(Long::valueOf).toList();
    }

    private static final ColumnField<Row, Event, Date> DAY = ColumnField.of(Row.class, ROOT, "bornOn", Date.class);
    private static final OrderedColumnField<Row, Event, Date> TIME =
            ColumnField.of(Row.class, ROOT, "ringsAt", Date.class);

    @TckTest
    void ac_wrt_59_coalesce_keeps_the_timestamp_fallback_when_the_first_column_stores_a_day(TckDatabase db) {
        inZone(db, false, p -> {
            var field = Expr.coalesce(DAY, ColumnField.of(Row.class, ROOT, "loggedAt", Date.class));
            Date value = Date.from(LOCAL.atZone(ZONE).toInstant());
            Date end = Date.from(LOCAL.toLocalDate().atTime(23, 59, 59).atZone(ZONE).toInstant());
            p.jdbc("insert into mq_date_model (id, born_on, logged_at, version) values "
                    + "(1, null, '2024-05-06 07:08:09', 0), (2, '2024-05-07', '2024-05-06 07:08:09', 0)");
            var comparisons = List.of(
                    new Comparison("eq", f -> f.eq(field, value), List.of(1L)),
                    new Comparison("lte", f -> f.lte(field, end), List.of(1L)),
                    new Comparison("between", f -> f.between(field, value, end), List.of(1L)));
            FilterOperator<Date, Date> equal =
                    FilterOperator.of("sameInstant", (ctx, left, right) -> ctx.cb().equal(left, right));
            var op = ModelQuery.builder(ROOT, r -> new Row(r.get(ID), null)).select(SelectSet.of(ID))
                    .where(f -> f.op(equal, field, value)).build();
            assertAll(
                    () -> assertAll(comparisons.stream().map(test -> () -> {
                        var query = ModelQuery.builder(ROOT, r -> new Row(r.get(ID), null)).select(SelectSet.of(ID))
                                .where(test.filter()).build();
                        write(p, x -> assertThat(x.list(query, Limit.unlimited())).as(test.name())
                                .extracting(Row::id).containsExactlyElementsOf(test.ids()));
                    })),
                    () -> assertThatThrownBy(() -> write(p, x -> x.list(op, Limit.unlimited())))
                            .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ1502)));
        });
    }

    @TckTest
    void ac_wrt_59_coalesce_compares_by_the_first_time_column(TckDatabase db) {
        inZone(db, false, DateModelWriteTest::coalescedTime);
    }

    @TckTest
    void ac_wrt_59_coalesce_compares_by_the_first_time_column_under_inline_handling(TckDatabase db) {
        inZone(db, true, DateModelWriteTest::coalescedTime);
    }

    private static void coalescedTime(InsertProbes p) {
        Date value = Date.from(LOCAL.atZone(ZONE).toInstant());
        var fallback = ColumnField.of(Row.class, ROOT, "fallbackAt", Date.class);
        var time = Expr.coalesce(TIME, fallback);
        FilterOperator<Date, Date> equal =
                FilterOperator.of("sameTime", (ctx, left, right) -> ctx.cb().equal(left, right));
        p.jdbc("insert into mq_date_model (id, rings_at, fallback_at, version) values "
                + "(1, '07:08:09', null, 0), (2, null, '07:08:09', 0), (3, '06:08:09', '07:08:09', 0)");
        var eq = ModelQuery.builder(ROOT, r -> new Row(r.get(ID), null)).select(SelectSet.of(ID))
                .where(f -> f.eq(time, value)).build();
        var op = ModelQuery.builder(ROOT, r -> new Row(r.get(ID), null)).select(SelectSet.of(ID))
                .where(f -> f.op(equal, time, value)).build();
        assertAll(
                () -> write(p, x -> assertThat(x.list(eq, Limit.unlimited())).as("eq")
                        .extracting(Row::id).containsExactlyInAnyOrder(1L, 2L)),
                () -> write(p, x -> assertThat(x.list(op, Limit.unlimited())).as("op")
                        .extracting(Row::id).containsExactlyInAnyOrder(1L, 2L)));
    }

    @TckTest
    void ac_wrt_59_having_keeps_fractional_time_operands_uncast(TckDatabase db) {
        inZone(db, false, p -> {
            var latest = Agg.max(ColumnField.of(Row.class, ROOT, "preciseAt", Date.class));
            Date limit = Date.from(LOCAL.withNano(500000000).atZone(ZONE).toInstant());
            p.jdbc("insert into mq_date_model (id, precise_at, version) values "
                    + "(1, '07:08:08.800', 0), (2, '07:08:09.800', 0)");
            var grouped = ModelQuery.builder(ROOT, r -> new Row(r.get(ID), null))
                    .select(SelectSet.of(ID)).groupBy(ID).having(h -> h.lt(latest, limit)).build();
            p.forget();
            write(p, x -> assertThat(x.list(grouped, Limit.unlimited())).containsExactly(new Row(1L, null)));
            assertThat(p.statements()).singleElement().asString().containsIgnoringCase("having")
                    .doesNotContainIgnoringCase("cast(");
        });
    }

    @TckTest
    void ac_wrt_59_having_compares_a_converted_time_as_text(TckDatabase db) {
        inZone(db, false, p -> {
            var latest = Agg.max(ColumnField.of(Row.class, ROOT, "opensAt", Time.class));
            p.jdbc("insert into mq_date_model (id, opens_at, version) values "
                    + "(1, '07:08:09', 0), (2, '08:08:09', 0)");
            var grouped = ModelQuery.builder(ROOT, r -> new Row(r.get(ID), null)).select(SelectSet.of(ID))
                    .groupBy(ID).having(h -> h.eq(latest, Time.valueOf(LOCAL.toLocalTime()))).build();
            write(p, x -> assertThat(x.list(grouped, Limit.unlimited())).containsExactly(new Row(1L, null)));
        });
    }

    @TckTest
    void ac_wrt_59_path_operands(TckDatabase db) {
        pathOperands(db, false);
    }

    @TckTest
    void ac_wrt_59_path_operands_under_inline_handling(TckDatabase db) {
        pathOperands(db, true);
    }

    private static void pathOperands(TckDatabase db, boolean inline) {
        inZone(db, inline, p -> {
            Date value = Date.from(LOCAL.atZone(ZONE).toInstant());
            Date nextDay = Date.from(LOCAL.plusDays(1).atZone(ZONE).toInstant());
            Date nextHour = Date.from(LOCAL.plusHours(1).atZone(ZONE).toInstant());
            seed(p);
            write(p, x -> x.update(ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
                    .set(DAY, value).set(TIME, value).whereKey(1L).build()));
            FilterOperator<Date, Date> equal =
                    FilterOperator.of("sameTime", (ctx, left, right) -> ctx.cb().equal(left, right));
            var custom = ModelQuery.builder(ROOT, r -> new Row(r.get(ID), null)).select(SelectSet.of(ID))
                    .where(f -> f.op(equal, TIME, value)).build();
            var fields = new ArrayList<>(List.of(Agg.min(TIME), Agg.max(TIME)));
            if (VendorAggregates.servesFirstBy(db)) {
                fields.add(Agg.firstBy(TIME, ID.asc()));
            }
            assertAll(
                    () -> keyedWrites(p, value),
                    () -> keys(p, PrimaryKey.of(TIME), value, nextDay, nextHour),
                    () -> keys(p, PrimaryKey.of(DAY), value, nextHour, nextDay),
                    () -> keys(p, PrimaryKey.composite(ID, TIME), List.of(1L, value),
                            List.of(1L, nextDay), List.of(1L, nextHour)),
                    () -> write(p, x -> assertThat(x.list(custom, Limit.unlimited()))
                            .as("op").containsExactly(new Row(1L, null))),
                    () -> assertAll(fields.stream().map(field -> () -> {
                        var firstId = Agg.min(ID);
                        var grouped = ModelQuery.builder(ROOT, r -> new Row(r.get(firstId), r.get(field)))
                                .select(SelectSet.of(firstId, field)).groupBy(DAY)
                                .having(h -> h.eq(field, value).between(field, value, value)
                                        .in(field, List.of(value)).op(equal, field, value)).build();
                        write(p, x -> assertThat(x.list(grouped, Limit.unlimited()))
                                .as("having " + field)
                                .extracting(Row::id).containsExactly(1L));
                    })));
        });
    }

    private static <K> void keys(InsertProbes p, PrimaryKey<Row, K> key, K value, K same, K missing) {
        var query = ModelQuery.builder(ROOT, r -> new Row(r.get(ID), null)).select(SelectSet.of(ID))
                .primaryKey(key).build();
        assertAll(key.columns().toString(),
                () -> write(p, x -> assertThat(x.one(query, value)).as("one").contains(new Row(1L, null))),
                () -> write(p, x -> {
                    var found = x.byKeys(query, List.of(value, missing, same, value));
                    assertThat(found.keySet()).as("byKeys").containsExactlyElementsOf(List.of(value, same));
                    assertThat(found.get(value)).isSameAs(found.get(same)).isEqualTo(new Row(1L, null));
                }));
    }

    private static void keyedWrites(InsertProbes p, Date value) {
        var root = TableField.root(DateSlot.class);
        var room = ColumnField.of(Row.class, root, "id.room", Long.class);
        var time = ColumnField.of(Row.class, root, "id.start", Date.class);
        var marker = ColumnField.of(Row.class, root, "marker", Long.class);
        var key = PrimaryKey.composite(room, time);
        List<Object> wanted = List.of(1L, value);
        var update = ModelUpdate.builder(root).primaryKey(key).set(marker, 2L).whereKey(wanted).build();
        var delete = ModelDelete.builder(root).primaryKey(key).whereKey(wanted).build();
        p.jdbc("insert into mq_date_slot (room, starts_at, marker) values (1, '" + LOCAL.toLocalTime() + "', 1)");
        assertAll(() -> p.factory().inTransaction(em -> assertThat(
                        ModelQueryExecutor.create(em, DateSlot.class, ModelQueryConfig.defaults()).update(update))
                .as("whereKey update").isEqualTo(1L)),
                () -> p.factory().inTransaction(em -> assertThat(
                        ModelQueryExecutor.create(em, DateSlot.class, ModelQueryConfig.defaults()).delete(delete))
                .as("whereKey delete").isEqualTo(1L)));
    }

    @TckTest
    void ac_wrt_59_path_through_source_and_window(TckDatabase db) {
        inZone(db, false, p -> {
            Date value = Date.from(LOCAL.atZone(ZONE).toInstant());
            seed(p);
            write(p, x -> x.update(ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
                    .set(TIME, value).whereKey(1L).build()));
            var id = ID.named("id");
            var time = TIME.named("ringsAt");
            var latest = WindowField.of(Row.class, WindowFunction.MAX, Date.class, TIME, List.of(ID),
                    List.of(), WindowFrame.NONE).named("latest");
            var source = SourceQuery.builder(Row.class, ROOT, SelectSet.of(id, time, latest), PrimaryKey.of(id))
                    .build();
            var root = TableField.source(Row.class);
            var key = ColumnField.over(Long.class, root, id);
            var direct = ColumnField.over(Long.class, root, time);
            var window = ColumnField.over(Long.class, root, latest);
            assertAll(List.of(direct, window).stream().map(field -> () -> {
                var query = ModelQuery.builder(root, r -> r.get(key), source).select(SelectSet.of(key))
                        .where(f -> f.eq(field, value)).build();
                p.factory().inSession(em -> assertThat(ModelQueryExecutor.create(em, Row.class,
                        ModelQueryConfig.defaults()).list(query, Limit.unlimited())).as(field.name())
                        .containsExactly(1L));
            }));
        });
    }

    @TckTest
    void ac_wrt_59_callbacks_receive_plain_dates(TckDatabase db) {
        inZone(db, false, p -> {
            Date value = Date.from(LOCAL.atZone(ZONE).toInstant());
            var columns = KEY.add(DAY, Row::value).add(TIME, Row::value);
            var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
                    .set(DAY, value).set(TIME, value).whereKey(1L).throughEntities().build();
            assertAll(() -> {
                p.jdbc("delete from mq_date_model");
                write(p, x -> x.persist(ModelPersist.of(columns, Long.class, new Row(1L, value))));
                checkCallbackRow(p);
            }, () -> {
                seed(p);
                write(p, x -> x.update(update));
                checkCallbackRow(p);
                p.forget();
                write(p, x -> x.update(update));
                assertThat(writes(p.statements(), "update")).isEmpty();
                assertThat(p.rows("select version from mq_date_model where id = 1")).containsExactly("1");
            });
        });
    }

    private static void checkCallbackRow(InsertProbes p) {
        assertThat(p.rows("select cast(born_on as char(10)) from mq_date_model where id = 1"))
                .containsExactly(LOCAL.toLocalDate().toString());
        assertThat(p.rows("select cast(rings_at as char(8)) from mq_date_model where id = 1"))
                .containsExactly(LOCAL.toLocalTime().toString());
    }

    private static final class Millis implements ColumnConverter<Long, Date> {
        @Override
        public Long toModel(Date value) {
            return value.getTime();
        }

        @Override
        public Date toAttribute(Long value) {
            return new Date(value);
        }
    }

    private static void inserted(InsertProbes p, Target target, ModelInsert<Event, Row> insert) {
        p.jdbc("delete from mq_date_model");
        write(p, x -> x.insert(insert));
        target.check(p);
    }

    private static void seed(InsertProbes p) {
        p.jdbc("delete from mq_date_model");
        p.jdbc("insert into mq_date_model (id, version) values (1, 0), (2, 0)");
    }

    private static void write(InsertProbes p, Consumer<ModelQueryExecutor<Event>> work) {
        p.factory().inTransaction(session -> work.accept(
                ModelQueryExecutor.create(session, Event.class, ModelQueryConfig.defaults())));
    }

    private static void each(BiConsumer<Target, List<Row>> work) {
        assertAll(targets().stream().map(target -> () -> {
            Date value = Date.from(LOCAL.atZone(ZONE).toInstant());
            work.accept(target, List.of(new Row(1L, value), new Row(2L, value)));
            assertThat(value.getTime()).isEqualTo(LOCAL.atZone(ZONE).toInstant().toEpochMilli());
        }));
    }

    private static void inZone(TckDatabase db, boolean inline, Consumer<InsertProbes> work) {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(ZONE));
            DateTimeUtils.resetCalendar(); // H2 caches the JVM zone across connections.
            try (InsertProbes p = inline ? InsertProbes.withInlineValues(db, Event.class, DateSlot.class)
                    : InsertProbes.withRoots(db, Event.class, DateSlot.class)) {
                work.accept(p);
            }
        } finally {
            TimeZone.setDefault(previous);
            DateTimeUtils.resetCalendar();
        }
    }

    @Embeddable
    static class SlotKey implements Serializable {
        Long room;
        @Temporal(TemporalType.TIME)
        @Column(name = "starts_at")
        Date start;

        @Override
        public boolean equals(Object other) {
            return other instanceof SlotKey key && Objects.equals(room, key.room) && Objects.equals(start, key.start);
        }

        @Override
        public int hashCode() {
            return Objects.hash(room, start);
        }
    }

    @Entity
    @Table(name = "mq_date_slot")
    static class DateSlot {
        @EmbeddedId
        SlotKey id;
        Long marker;
    }

    @Entity
    @Table(name = "mq_date_model")
    static class Event {
        @Id Long id;
        @Version Integer version;

        @Temporal(TemporalType.DATE)
        @Column(name = "born_on")
        Date bornOn;

        @Temporal(TemporalType.TIME)
        @Column(name = "rings_at", columnDefinition = "time")
        Date ringsAt;

        @Temporal(TemporalType.TIME)
        @Column(name = "fallback_at", columnDefinition = "time")
        Date fallbackAt;

        @Temporal(TemporalType.TIME)
        @Column(name = "precise_at", columnDefinition = "time(6)")
        Date preciseAt;

        @Convert(converter = TimeAsText.class)
        @Column(name = "opens_at")
        Time opensAt;

        @Convert(converter = DateAsText.class)
        @Column(name = "date_text")
        Date dateText;

        @Temporal(TemporalType.TIMESTAMP)
        @Column(name = "logged_at")
        Date loggedAt;

        @Column(name = "seen_at")
        Date seenAt;

        @Embedded Details details;

        @PrePersist
        @PreUpdate
        void checkDates() {
            if (bornOn != null && ringsAt != null) {
                assertThat(bornOn.toInstant()).isEqualTo(LOCAL.toLocalDate().atStartOfDay(ZONE).toInstant());
                assertThat(ringsAt.toInstant()).isEqualTo(LOCAL.toLocalTime()
                        .atDate(java.time.LocalDate.ofEpochDay(0)).atZone(ZONE).toInstant());
            }
        }
    }

    @Converter
    public static class DateAsText implements AttributeConverter<Date, String> {
        private static final DateTimeFormatter FORMAT =
                DateTimeFormatter.ofPattern("EEE MMM dd HH:mm:ss z yyyy", Locale.ENGLISH);

        @Override
        public String convertToDatabaseColumn(Date value) {
            return value == null ? null : value.toString();
        }

        @Override
        public Date convertToEntityAttribute(String value) {
            if (value == null) {
                return null;
            }
            return Character.isDigit(value.charAt(0)) ? Timestamp.valueOf(value)
                    : Date.from(ZonedDateTime.parse(value, FORMAT).toInstant());
        }
    }

    @Converter
    public static class TimeAsText implements AttributeConverter<Time, String> {
        @Override
        public String convertToDatabaseColumn(Time value) {
            return value == null ? null : value.toString();
        }

        @Override
        public Time convertToEntityAttribute(String value) {
            return value == null ? null : Time.valueOf(value);
        }
    }

    @Embeddable
    static class Details {
        @Temporal(TemporalType.DATE)
        @Column(name = "detail_day")
        Date day;

        @Temporal(TemporalType.TIME)
        @Column(name = "detail_time")
        Date time;

        @Temporal(TemporalType.TIMESTAMP)
        @Column(name = "detail_stamp")
        Date stamp;
    }
}
