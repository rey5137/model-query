package com.rey.modelquery.core;

import static jakarta.persistence.criteria.JoinType.LEFT;
import static com.rey.modelquery.core.OneForeignKeyTest.METAMODEL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import com.rey.modelquery.core.ConvertedColumnTest.Status;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;
import org.assertj.core.api.AbstractThrowableAssert;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** Insert definitions checked at build(), before any Criteria query exists (spec api/14 §10, D-117). */
class InsertDefinitionTest {

    static final class Order {}

    static final class Source {}

    static final class OrderView {}

    record NewOrder(Long id, String ref, String status, Boolean flagged) {}

    static final class FlagConverter implements ColumnConverter<Boolean, String> {
        @Override
        public Boolean toModel(String attribute) {
            return "Y".equals(attribute);
        }

        @Override
        public String toAttribute(Boolean model) {
            return model ? "Y" : "N";
        }
    }

    private static final TableField<Order, Order> ROOT = TableField.root(Order.class);
    private static final TableField<Order, Order> PARENT = TableField.join(ROOT, "parent", LEFT);
    private static final TableField<Source, Source> SOURCE = TableField.root(Source.class);
    private static final TableField<Source, Order> SOURCE_ORDERS = TableField.join(SOURCE, "orders", LEFT);
    private static final TableField<Order, Source> ITEMS = TableField.join(ROOT, "items", LEFT);

    private static final ColumnField<NewOrder, Order, Long> ID =
            ColumnField.of(NewOrder.class, ROOT, "id", Long.class);
    private static final ColumnField<NewOrder, Order, String> REF =
            ColumnField.of(NewOrder.class, ROOT, "ref", String.class);
    private static final ColumnField<NewOrder, Order, String> STATUS =
            ColumnField.of(NewOrder.class, ROOT, "status", String.class);
    private static final ColumnField<NewOrder, Order, Boolean> FLAGGED =
            ColumnField.of(NewOrder.class, ROOT, "flagged", Boolean.class, String.class, new FlagConverter());
    private static final ColumnField<NewOrder, Order, String> NOTE =
            ColumnField.of(NewOrder.class, ROOT, "note", String.class);
    private static final ColumnField<NewOrder, Order, String> PARENT_STATUS =
            ColumnField.of(NewOrder.class, PARENT, "status", String.class);
    private static final ColumnField<Order, Order, String> CREATED_BY =
            ColumnField.of(Order.class, ROOT, "createdBy", String.class);
    private static final ColumnField<Order, Order, String> STATUS_CONSTANT =
            ColumnField.of(Order.class, ROOT, "status", String.class);

    private static final ColumnField<OrderView, Source, Long> SOURCE_ID =
            ColumnField.of(OrderView.class, SOURCE, "id", Long.class);
    private static final ColumnField<OrderView, Source, String> SOURCE_REF =
            ColumnField.of(OrderView.class, SOURCE, "ref", String.class);
    private static final ColumnField<OrderView, Order, String> SOURCE_STATUS =
            ColumnField.of(OrderView.class, SOURCE_ORDERS, "status", String.class);
    private static final ColumnField<OrderView, Source, Boolean> SOURCE_FLAGGED =
            ColumnField.of(OrderView.class, SOURCE, "flagged", Boolean.class);
    private static final ColumnField<OrderView, Source, Boolean> SOURCE_FLAGGED_CONVERTED =
            ColumnField.of(OrderView.class, SOURCE, "flag", Boolean.class, String.class, new FlagConverter());

    private static final InsertColumns<NewOrder, Order> COLUMNS = InsertColumns.<NewOrder, Order>of(ROOT)
            .addKey(ID, NewOrder::id)
            .add(REF, NewOrder::ref)
            .add(STATUS, NewOrder::status)
            .add(FLAGGED, NewOrder::flagged);

    private static final NewOrder FIRST = new NewOrder(1L, "a", "NEW", true);
    private static final NewOrder SECOND = new NewOrder(2L, "b", "NEW", false);

    // ---- InsertColumns

    @Test
    void ac_wrt_32_insert_columns_keep_declaration_order_and_their_key_columns() {
        assertThat(COLUMNS.rootEntity()).isEqualTo(Order.class);
        assertThat(COLUMNS.columns()).containsExactly(ID, REF, STATUS, FLAGGED);
        assertThat(COLUMNS.keyColumns()).containsExactly(ID);
        assertThat(COLUMNS).hasToString("Order[id, ref, status, flagged]");
    }

    @Test
    void ac_wrt_32_a_column_added_twice_or_off_the_root_throws_mq1801() {
        assertCode(() -> COLUMNS.add(REF, NewOrder::ref), MqCode.MQ1801)
                .hasMessage("MQ1801: NewOrder.ref: added twice; each attribute is one column of the row");
        assertCode(() -> COLUMNS.add(PARENT_STATUS, NewOrder::status), MqCode.MQ1801)
                .hasMessage("MQ1801: NewOrder.status: an insert model writes only the root Order's own columns, not "
                        + "the join 'parent' (LEFT)");
    }

    @Test
    void ac_wrt_32_a_join_as_the_root_or_the_source_throws_mq1203() {
        assertCode(() -> InsertColumns.<NewOrder, Order>of(PARENT), MqCode.MQ1203);
        assertCode(() -> ModelInsert.select(COLUMNS, PARENT), MqCode.MQ1203);
    }

    // ---- insert-select

    @Test
    void ac_wrt_21_an_insert_select_binds_its_set_constants_by_name_through_their_converters() {
        var approved = ColumnField.of(Order.class, ROOT, "approved", Boolean.class, String.class, new FlagConverter());
        ModelInsert<Order, NewOrder> insert = select().set(CREATED_BY, "batch").set(approved, true).all().build();

        assertThat(insert.selectParameters(METAMODEL)).containsExactly(entry("mqConstant0", "batch"),
                entry("mqConstant1", "Y"));
        assertThatThrownBy(() -> values(FIRST).build().selectParameters(METAMODEL))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Order (1 row): an insert-values has no source select");
    }

    @Test
    void ac_wrt_32_an_insert_select_mapping_every_column_once_builds() {
        ModelInsert<Order, NewOrder> insert = select().set(CREATED_BY, "batch").all()
                .chunked(ChunkOptions.size(10).lockKeys()).persistenceContext(PersistenceContextMode.KEEP).build();

        assertThat(insert.rootEntity()).isEqualTo(Order.class);
        assertThat(insert.chunkOptions()).contains(ChunkOptions.size(10).lockKeys());
        assertThat(insert.persistenceContext()).contains(PersistenceContextMode.KEEP);
        assertThat(insert.definition().mappings()).extracting(InsertDraft.Mapped::source)
                .containsExactly(SOURCE_ID, SOURCE_REF, SOURCE_STATUS, SOURCE_FLAGGED_CONVERTED);
        assertThat(insert).hasToString("Order (from Source, all rows)");
        assertThat(select().where(f -> f.eq(SOURCE_REF, "x")).build())
                .hasToString("Order (from Source, where [EQ(OrderView.ref, ?)])");
    }

    @Test
    void ac_wrt_32_an_insert_select_whose_where_skipped_every_filter_throws_mq1601() {
        assertCode(() -> select().where(f -> f.eq(SOURCE_REF, Optional.<String>empty())).build(), MqCode.MQ1601);
    }

    @Test
    void ac_wrt_32_a_column_unmapped_mapped_twice_or_outside_the_model_throws_mq1801() {
        assertCode(() -> ModelInsert.select(COLUMNS, SOURCE).map(ID, SOURCE_ID).map(REF, SOURCE_REF)
                .map(STATUS, SOURCE_STATUS).all().build(), MqCode.MQ1801)
                .hasMessage("MQ1801: NewOrder.flagged: not mapped; an insert-select maps every column of the insert "
                        + "model once");
        assertCode(() -> select().map(REF, SOURCE_REF).all().build(), MqCode.MQ1801)
                .hasMessage("MQ1801: NewOrder.ref: mapped twice");
        assertCode(() -> select().map(NOTE, SOURCE_REF).all().build(), MqCode.MQ1801)
                .hasMessage("MQ1801: NewOrder.note: mapped, but not a column of Order[id, ref, status, flagged]");
    }

    @Test
    void ac_wrt_32_a_mapping_between_columns_with_different_converters_throws_mq1801() {
        assertCode(() -> ModelInsert.select(COLUMNS, SOURCE).map(ID, SOURCE_ID).map(REF, SOURCE_REF)
                .map(STATUS, SOURCE_STATUS).map(FLAGGED, SOURCE_FLAGGED).all().build(), MqCode.MQ1801)
                .hasMessage("MQ1801: NewOrder.flagged (String read through the converter "
                        + FlagConverter.class.getName() + "): mapped from OrderView.flagged (Boolean), which "
                        + "does not store its values alike; the database copies stored values, so map a column "
                        + "stored alike");
    }

    // ---- columns that do not store their values alike (D-373)

    /** Date attributes that say how they are stored, and some whose type or whose provider's default does. */
    static final class Dated {
        @Temporal(TemporalType.DATE)
        Date day;
        @Temporal(TemporalType.TIME)
        Date time;
        @Temporal(TemporalType.TIMESTAMP)
        Date instant;
        Date unannotated;
        java.sql.Date sqlDay;
        java.sql.Time sqlTime;
        java.sql.Timestamp sqlInstant;
        Calendar calendar;
        @Temporal(TemporalType.DATE)
        Calendar calendarDay;
        @Temporal(TemporalType.TIMESTAMP)
        Calendar calendarInstant;
    }

    private static final TableField<ConvertedColumnTest.Parcel, ConvertedColumnTest.Parcel> PARCEL =
            TableField.root(ConvertedColumnTest.Parcel.class);
    private static final TableField<Dated, Dated> DATED = TableField.root(Dated.class);

    /** Builds an insert-select copying {@code source} to {@code target}, both attributes of {@code root}. */
    private static <E, C> void copy(TableField<E, E> root, String source, String target, Class<C> type) {
        copy(root, ColumnField.of(OrderView.class, root, source, type), ColumnField.of(NewOrder.class, root, target,
                type));
    }

    private static <E, C> void copy(TableField<E, E> root, ColumnField<OrderView, E, C> source,
            ColumnField<NewOrder, E, C> target) {
        ModelInsert.select(InsertColumns.<NewOrder, E>of(root).add(target, row -> null), root).map(target, source)
                .all().build();
    }

    /** Both directions of one copy are {@code MQ1801}, each naming both columns and how each is stored. */
    private static <E, C> void refused(TableField<E, E> root, String a, String b, Class<C> type, String aForm,
            String bForm) {
        assertCode(() -> copy(root, a, b, type), MqCode.MQ1801).hasMessage("MQ1801: NewOrder." + b + " (" + bForm
                + "): mapped from OrderView." + a + " (" + aForm + "), which does not store its values alike; the "
                + "database copies stored values, so map a column stored alike");
        assertCode(() -> copy(root, b, a, type), MqCode.MQ1801)
                .hasMessageContaining("NewOrder." + a + " (" + aForm + ")")
                .hasMessageContaining("OrderView." + b + " (" + bForm + ")");
    }

    private static <E> void copies(TableField<E, E> root, String a, String b, Class<?> type) {
        assertThatCode(() -> copy(root, a, b, type)).as("%s to %s", a, b).doesNotThrowAnyException();
        assertThatCode(() -> copy(root, b, a, type)).as("%s to %s", b, a).doesNotThrowAnyException();
    }

    @Test
    void ac_wrt_49_a_copy_between_an_ordinal_and_a_string_enum_throws_mq1801() {
        String ordinal = "Status stored as its ORDINAL";
        String string = "Status stored as its STRING";
        refused(PARCEL, "ordinal", "name", Status.class, ordinal, string);
        refused(PARCEL, "unannotated", "name", Status.class, ordinal, string);
        refused(PARCEL, "ordinal", "home.kind", Status.class, ordinal, string);
        // The to-one stores its target's STRING id.
        refused(PARCEL, "ordinal", "region", Status.class, ordinal, string);
        copies(PARCEL, "ordinal", "unannotated", Status.class);
        copies(PARCEL, "name", "home.kind", Status.class);
        copies(PARCEL, "name", "region", Status.class);
    }

    @Test
    void ac_wrt_49_a_copy_between_different_jpa_converters_or_to_a_plain_column_throws_mq1801() {
        String lower = "String stored through @Convert " + ConvertedColumnTest.Lower.class.getName();
        String upper = "String stored through @Convert " + ConvertedColumnTest.Upper.class.getName();
        refused(PARCEL, "lower", "upper", String.class, lower, upper);
        refused(PARCEL, "lower", "plain", String.class, lower, "plain String");
        refused(PARCEL, "home.city", "work.city", String.class, lower, "plain String");
        copies(PARCEL, "lower", "lowerToo", String.class);
        copies(PARCEL, "lower", "home.city", String.class);
        copies(PARCEL, "plain", "disabled", String.class);
    }

    @Test
    void ac_wrt_49_one_model_converter_over_attributes_stored_unlike_throws_mq1801() {
        var trimmed = new ConvertedColumnTest.Trimmed();
        assertCode(() -> copy(PARCEL,
                ColumnField.of(OrderView.class, PARCEL, "lower", String.class, String.class, trimmed),
                ColumnField.of(NewOrder.class, PARCEL, "plain", String.class, String.class, trimmed)), MqCode.MQ1801)
                .hasMessageContaining(ConvertedColumnTest.Lower.class.getName());
        assertThatCode(() -> copy(PARCEL,
                ColumnField.of(OrderView.class, PARCEL, "lower", String.class, String.class, trimmed),
                ColumnField.of(NewOrder.class, PARCEL, "lowerToo", String.class, String.class, trimmed)))
                .doesNotThrowAnyException();
    }

    @Test
    void ac_wrt_49_a_copy_between_dates_stored_as_different_temporal_types_throws_mq1801() {
        refused(DATED, "day", "instant", Date.class, "Date stored as a DATE", "Date stored as a TIMESTAMP");
        refused(DATED, "day", "time", Date.class, "Date stored as a DATE", "Date stored as a TIME");
        refused(DATED, "day", "unannotated", Date.class, "Date stored as a DATE", "Date stored as a TIMESTAMP");
        refused(DATED, "calendarDay", "calendar", Calendar.class, "Calendar stored as a DATE",
                "Calendar stored as a TIMESTAMP");
        // A date with no @Temporal is a TIMESTAMP, and a java.sql type is stored as itself.
        copies(DATED, "instant", "unannotated", Date.class);
        copies(DATED, "calendarInstant", "calendar", Calendar.class);
        copies(DATED, "day", "sqlDay", Date.class);
        copies(DATED, "time", "sqlTime", Date.class);
        copies(DATED, "instant", "sqlInstant", Date.class);
    }

    @Test
    void ac_wrt_49_a_copy_whose_mapping_the_library_cannot_see_builds() {
        for (String unseen : List.of("missing", "erased", "unnamed")) {
            copies(PARCEL, unseen, "lower", String.class);
            copies(PARCEL, unseen, "plain", String.class);
        }
        copies(PARCEL, "everywhere", "plain", String.class);
        copies(PARCEL, "erased", "name", Status.class);
        copies(PARCEL, "place", "ordinal", Status.class);
    }

    @Test
    void ac_wrt_32_a_constant_on_a_model_column_set_twice_or_off_the_root_throws_mq1801() {
        assertCode(() -> select().set(STATUS_CONSTANT, "NEW").all().build(), MqCode.MQ1801)
                .hasMessage("MQ1801: Order.status: set(...) on a column the insert model already writes; each row's "
                        + "value is written");
        assertCode(() -> values().set(CREATED_BY, "a").set(CREATED_BY, "b").build(), MqCode.MQ1801)
                .hasMessage("MQ1801: Order.createdBy: set(...) twice");
        ColumnField<Order, Order, String> parentCreatedBy = ColumnField.of(Order.class, PARENT, "createdBy",
                String.class);
        assertCode(() -> values().set(parentCreatedBy, "a").build(), MqCode.MQ1801);
    }

    @Test
    void ac_wrt_32_a_null_constant_throws_mq1603() {
        assertCode(() -> values().set(CREATED_BY, null), MqCode.MQ1603);
        assertCode(() -> select().set(CREATED_BY, null), MqCode.MQ1603);
    }

    // ---- insert-values

    @Test
    void ac_wrt_32_insert_values_reads_each_row_once_at_build_into_its_column_values() {
        var reads = new AtomicInteger();
        InsertColumns<NewOrder, Order> counted = InsertColumns.<NewOrder, Order>of(ROOT).addKey(ID, row -> {
            reads.incrementAndGet();
            return row.id();
        }).add(REF, NewOrder::ref);
        var rows = new ArrayList<>(List.of(FIRST, SECOND));

        ValuesInsert.Rows<Order, Long, NewOrder> builder = ValuesInsert.builder(counted, Long.class, rows);
        rows.add(new NewOrder(3L, "c", "NEW", null));
        assertThat(reads).hasValue(0);
        ValuesInsert<Order, Long, NewOrder> insert = builder.build();
        rows.clear();

        assertThat(reads).hasValue(2);
        assertThat(insert.definition().values()).containsExactly(Arrays.asList(1L, "a"), Arrays.asList(2L, "b"));
        assertThat(insert.definition().rows()).isNull();
        assertThat(insert.keyType()).isEqualTo(Long.class);
        assertThat(insert).hasToString("Order (2 rows)");
        assertThatThrownBy(() -> insert.definition().values().get(0).set(1, "z"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(reads).hasValue(2);
    }

    @Test
    void ac_wrt_32_a_null_column_value_is_kept_and_an_empty_list_builds() {
        ValuesInsert<Order, Long, NewOrder> insert = values(new NewOrder(1L, null, null, null)).build();
        assertThat(insert.definition().values()).containsExactly(Arrays.asList(1L, null, null, null));
        assertThat(ValuesInsert.builder(COLUMNS, Long.class, List.<NewOrder>of()).build())
                .hasToString("Order (0 rows)");
    }

    @Test
    void ac_wrt_22_value_rows_convert_each_value_keep_a_null_and_append_the_set_constants() {
        ValuesInsert<Order, Long, NewOrder> insert = ValuesInsert.builder(COLUMNS, Long.class,
                List.of(FIRST, SECOND, new NewOrder(3L, null, "NEW", null))).set(CREATED_BY, "tck").build();

        assertThat(insert.rowCount()).isEqualTo(3);
        // The converter writes Y and N for the flag; a null stays null and is not converted.
        assertThat(insert.valueRows(METAMODEL, 1, 3)).containsExactly(Arrays.asList(2L, "b", "NEW", "N", "tck"),
                Arrays.asList(3L, null, "NEW", null, "tck"));
        // Each call returns new lists, so the engine may append a drawn key without changing the definition.
        insert.valueRows(METAMODEL, 0, 1).get(0).add(99L);
        assertThat(insert.valueRows(METAMODEL, 0, 1)).containsExactly(Arrays.asList(1L, "a", "NEW", "Y", "tck"));
        var select = ModelInsert.select(COLUMNS, SOURCE).map(ID, SOURCE_ID).map(REF, SOURCE_REF)
                .map(STATUS, SOURCE_STATUS).map(FLAGGED, SOURCE_FLAGGED_CONVERTED).all().build();
        assertThatThrownBy(select::rowCount).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> select.valueRows(METAMODEL, 0, 0)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void ac_wrt_32_a_null_row_throws_mq1803_and_a_null_assigned_id_mq1802() {
        assertCode(() -> ValuesInsert.builder(COLUMNS, Long.class, Arrays.asList(FIRST, null)).build(),
                MqCode.MQ1803).hasMessage("MQ1803: Order[id, ref, status, flagged]: row 1 is null");
        assertCode(() -> values(FIRST, new NewOrder(null, "b", "NEW", true)).build(), MqCode.MQ1802)
                .hasMessage("MQ1802: NewOrder.id: row 1 has a null id; an id with no generator is assigned by the "
                        + "row");
        assertCode(() -> ModelPersist.of(COLUMNS, Long.class, null), MqCode.MQ1803);
        assertCode(() -> ModelPersist.of(COLUMNS, Long.class, new NewOrder(null, "b", "NEW", true)), MqCode.MQ1802);
    }

    @Test
    void ac_wrt_32_lock_keys_on_insert_values_throws_mq1801() {
        assertCode(() -> values().chunked(ChunkOptions.size(5).lockKeys()).build(), MqCode.MQ1801)
                .hasMessage("MQ1801: Order (2 rows): lockKeys() on insert-values, which selects no key to lock");
        assertCode(() -> values().onConflict(REF).doNothing().chunked(ChunkOptions.defaultSize().lockKeys()).build(),
                MqCode.MQ1801);
        assertThat(values().chunked(ChunkOptions.size(5).commitEachChunk()).build().chunkOptions())
                .contains(ChunkOptions.size(5).commitEachChunk());
    }

    @Test
    void ac_wrt_23_keys_with_commit_each_chunk_throw_mq1801_at_the_keys_call() {
        ValuesInsert<Order, Long, NewOrder> committing = values().chunked(ChunkOptions.size(5).commitEachChunk())
                .build();
        assertCode(committing::checkKeysReturnable, MqCode.MQ1801)
                .hasMessage("MQ1801: Order (2 rows): insertReturningKeys(...) with commitEachChunk(), whose failure "
                        + "would lose the committed rows' keys; use insert(...), or chunk in the caller's "
                        + "transaction");
        assertThatCode(() -> values().chunked(ChunkOptions.size(5)).build().checkKeysReturnable())
                .doesNotThrowAnyException();
        assertThatCode(() -> values().build().checkKeysReturnable()).doesNotThrowAnyException();
    }

    @Test
    void ac_wrt_32_persist_reads_its_row_once() {
        ModelPersist<Order, Long, NewOrder> persist = ModelPersist.of(COLUMNS, Long.class, FIRST);
        assertThat(persist.rootEntity()).isEqualTo(Order.class);
        assertThat(persist.keyType()).isEqualTo(Long.class);
        assertThat(persist.values()).containsExactly(1L, "a", "NEW", true);
        assertThat(persist).hasToString("Order (persist)");
    }

    @Test
    void ac_wrt_28_persist_sets_each_attribute_to_its_converted_value_a_null_kept() {
        ModelPersist<Order, Long, NewOrder> persist = ModelPersist.of(COLUMNS, Long.class,
                new NewOrder(1L, null, "NEW", true));
        assertThat(persist.attributes()).containsExactly("id", "ref", "status", "flagged");
        assertThat(persist.attributeValues()).containsExactly(1L, null, "NEW", "Y");
    }

    // ---- conflict clauses

    @Test
    void ac_wrt_32_conflict_inserts_build_with_their_options() {
        ModelInsert<Order, NewOrder> skip = values().onConflict(REF).doNothing().anyUniqueKey().build();
        assertThat(skip).isNotInstanceOf(ValuesInsert.class).hasToString("Order (2 rows, on conflict)");
        assertThat(skip.definition().conflict().update()).isNull();
        assertThat(skip.definition().conflict().anyUniqueKey()).isTrue();

        ModelInsert<Order, NewOrder> upsert = values().onConflict(REF, ID)
                .doUpdate(u -> u.setFromRow(STATUS, FLAGGED).set(CREATED_BY, "batch").setNull(NOTE)
                        .where(f -> f.ne(STATUS, "CLOSED")))
                .chunked(ChunkOptions.size(100)).keepVersion().build();
        InsertDraft.Conflict<Order, NewOrder> conflict = upsert.definition().conflict();
        assertThat(conflict.keys()).containsExactly(REF, ID);
        assertThat(conflict.keepVersion()).isTrue();
        assertThat(conflict.update().fromRow()).containsExactly(STATUS, FLAGGED);
        assertThat(conflict.update().assignments()).extracting(a -> (Object) a.column())
                .containsExactly(CREATED_BY, NOTE);
        assertThat(conflict.update().where()).hasSize(1);
    }

    @Test
    void ac_wrt_32_two_rows_sharing_a_conflict_key_throw_mq1808_naming_positions_only() {
        var rows = List.of(FIRST, SECOND, new NewOrder(3L, "a", "OLD", null));
        assertCode(() -> ValuesInsert.builder(COLUMNS, Long.class, rows).onConflict(REF).doNothing().build(),
                MqCode.MQ1808).hasMessage("MQ1808: Order: rows 0 and 2 share the conflict key [NewOrder.ref]; vendors "
                        + "disagree on such rows, so one call may not hold both");
        assertThatCode(() -> ValuesInsert.builder(COLUMNS, Long.class, rows).onConflict(REF, STATUS).doNothing()
                .build()).doesNotThrowAnyException();
        assertThatCode(() -> ValuesInsert.builder(COLUMNS, Long.class, rows).build()).doesNotThrowAnyException();
    }

    @Test
    void ac_wrt_32_rows_whose_conflict_key_holds_a_null_never_count_as_sharing_it() {
        var nullRefs = List.of(new NewOrder(4L, null, "OLD", null), new NewOrder(5L, null, "OLD", null));
        assertThatCode(() -> ValuesInsert.builder(COLUMNS, Long.class, nullRefs).onConflict(REF).doNothing().build())
                .doesNotThrowAnyException();
        assertThatCode(() -> ValuesInsert.builder(COLUMNS, Long.class, nullRefs).onConflict(REF, STATUS).doNothing()
                .build()).doesNotThrowAnyException();
        var mixed = List.of(nullRefs.get(0), FIRST, nullRefs.get(1), new NewOrder(6L, "a", "NEW", null));
        assertCode(() -> ValuesInsert.builder(COLUMNS, Long.class, mixed).onConflict(REF).doNothing().build(),
                MqCode.MQ1808).hasMessageStartingWith("MQ1808: Order: rows 1 and 3 share the conflict key");
    }

    /** A row of the conflict-key conversion tests; {@code code} and {@code token} are keys through a converter. */
    record Coded(String code, BigDecimal amount, String token) {}

    /** Upper-cases a code, has no attribute value for a blank one and refuses {@code ?}. */
    static final class CodeConverter implements ColumnConverter<String, String> {
        @Override
        public String toModel(String attribute) {
            return attribute;
        }

        @Override
        public String toAttribute(String model) {
            if (model.equals("?")) {
                throw new IllegalArgumentException("no code");
            }
            return model.isBlank() ? null : model.toUpperCase(Locale.ROOT);
        }
    }

    /** Stores a token as its bytes, whose {@code equals} is identity. */
    static final class TokenConverter implements ColumnConverter<String, byte[]> {
        @Override
        public String toModel(byte[] attribute) {
            return new String(attribute, StandardCharsets.UTF_8);
        }

        @Override
        public byte[] toAttribute(String model) {
            return model.getBytes(StandardCharsets.UTF_8);
        }
    }

    private static final ColumnField<Coded, Order, String> CODE =
            ColumnField.of(Coded.class, ROOT, "code", String.class, String.class, new CodeConverter());
    private static final ColumnField<Coded, Order, BigDecimal> AMOUNT =
            ColumnField.of(Coded.class, ROOT, "amount", BigDecimal.class);
    private static final ColumnField<Coded, Order, String> TOKEN =
            ColumnField.of(Coded.class, ROOT, "token", String.class, byte[].class, new TokenConverter());

    /** An insert of {@code rows} that does nothing where one conflicts on {@code key}. */
    private static ModelInsert<Order, Coded> coded(ColumnField<Coded, Order, ?> key, Coded... rows) {
        var columns = InsertColumns.<Coded, Order>of(ROOT).add(CODE, Coded::code).add(AMOUNT, Coded::amount)
                .add(TOKEN, Coded::token);
        return ValuesInsert.builder(columns, Long.class, List.of(rows)).onConflict(key).doNothing().build();
    }

    @Test
    void ac_wrt_52_conflict_keys_equal_after_conversion_throw_mq1808_naming_positions_only() {
        assertCode(() -> coded(CODE, new Coded("ab", null, null), new Coded("cd", null, null),
                new Coded("AB", null, null)), MqCode.MQ1808).hasMessage("MQ1808: Order: rows 0 and 2 share the "
                        + "conflict key [Coded.code]; vendors disagree on such rows, so one call may not hold both");
        // an attribute value compared by identity, a byte array, still counts by its content
        assertCode(() -> coded(TOKEN, new Coded("a", null, "t"), new Coded("b", null, "t")), MqCode.MQ1808);
        assertThatCode(() -> coded(TOKEN, new Coded("a", null, "t"), new Coded("b", null, "u")))
                .doesNotThrowAnyException();
    }

    @Test
    void ac_wrt_52_conflict_keys_ignore_decimal_scale_and_the_rows_keep_their_own_values() {
        for (var pair : List.of(List.of("1.0", "1.00"), List.of("0", "0.00"), List.of("1E+2", "100"))) {
            assertCode(() -> coded(AMOUNT, new Coded("a", new BigDecimal(pair.get(0)), null),
                    new Coded("b", new BigDecimal(pair.get(1)), null)), MqCode.MQ1808);
        }
        ModelInsert<Order, Coded> distinct = coded(AMOUNT, new Coded("a", new BigDecimal("1.0"), null),
                new Coded("b", new BigDecimal("1.10"), null));
        assertThat(distinct.definition().values()).containsExactly(Arrays.asList("a", new BigDecimal("1.0"), null),
                Arrays.asList("b", new BigDecimal("1.10"), null));
    }

    @Test
    void ac_wrt_52_a_conflict_key_converted_to_null_never_counts_as_shared_and_one_unconvertible_is_mq1308() {
        assertThatCode(() -> coded(CODE, new Coded(" ", null, null), new Coded("", null, null)))
                .doesNotThrowAnyException();
        assertCode(() -> coded(CODE, new Coded("?", null, null)), MqCode.MQ1308)
                .hasMessage("MQ1308: Coded.code: CodeConverter.toAttribute cannot convert ?: no code");
        // only the key columns convert at build(): the others wait for the statement
        assertThatCode(() -> coded(AMOUNT, new Coded("?", BigDecimal.ONE, null))).doesNotThrowAnyException();
    }

    @Test
    void ac_wrt_32_a_conflict_column_outside_the_model_or_named_twice_throws_mq1804() {
        assertCode(() -> values().onConflict(NOTE).doNothing().build(), MqCode.MQ1804)
                .hasMessage("MQ1804: NewOrder.note: onConflict(...) names a column that is not one of Order[id, ref, "
                        + "status, flagged], so no row carries its value");
        assertCode(() -> values().onConflict(REF, REF).doNothing().build(), MqCode.MQ1804)
                .hasMessage("MQ1804: NewOrder.ref: onConflict(...) names it twice");
    }

    @Test
    void ac_wrt_32_a_conflict_update_assigning_a_key_a_column_twice_or_off_the_row_throws_mq1804() {
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setFromRow(REF)).build(), MqCode.MQ1804)
                .hasMessage("MQ1804: NewOrder.ref: doUpdate(...) assigns a key column; the conflict key and the id "
                        + "stay as stored");
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setFromRow(ID)).build(), MqCode.MQ1804);
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setFromRow(STATUS).set(STATUS_CONSTANT, "x"))
                .build(), MqCode.MQ1804).hasMessage("MQ1804: Order.status: doUpdate(...) assigns it twice");
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setFromRow(NOTE)).build(), MqCode.MQ1804)
                .hasMessage("MQ1804: NewOrder.note: setFromRow(...) on a column that is not one of Order[id, ref, "
                        + "status, flagged], so the incoming row has no value for it");
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setNull(PARENT_STATUS)).build(), MqCode.MQ1804);
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.set(STATUS, null)), MqCode.MQ1603);
    }

    @Test
    void ac_wrt_32_a_conflict_where_with_exists_a_sub_select_or_a_joined_column_throws_mq1804() {
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setFromRow(STATUS).where(f -> f.exists(ITEMS)))
                .build(), MqCode.MQ1804)
                .hasMessage("MQ1804: doUpdate(...).where(...) with EXISTS: the conflict action filters the stored row "
                        + "on its own columns, with no join or sub-query");
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setFromRow(STATUS)
                .where(f -> f.or(o -> o.eq(STATUS, "NEW"), o -> o.eq(PARENT_STATUS, "NEW")))).build(),
                MqCode.MQ1804)
                .hasMessage("MQ1804: NewOrder.status: doUpdate(...).where(...) reads the join 'parent' (LEFT); the "
                        + "conflict action has no join, so it filters on root columns");
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setFromRow(STATUS)
                .where(f -> f.in(STATUS, SubSelect.of(SOURCE_REF)))).build(), MqCode.MQ1804);
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setFromRow(STATUS)
                .where(f -> f.eq(Expr.coalesce(PARENT_STATUS, "NONE"), "NEW"))).build(), MqCode.MQ1804)
                .hasMessage("MQ1804: NewOrder.status: doUpdate(...).where(...) reads the join 'parent' (LEFT); the "
                        + "conflict action has no join, so it filters on root columns");
    }

    @Test
    void ac_wrt_32_a_join_column_naming_a_model_attribute_is_not_that_column() {
        assertCode(() -> ModelInsert.select(COLUMNS, SOURCE).map(ID, SOURCE_ID).map(REF, SOURCE_REF)
                .map(PARENT_STATUS, SOURCE_STATUS).map(FLAGGED, SOURCE_FLAGGED_CONVERTED).all().build(),
                MqCode.MQ1801).hasMessage("MQ1801: NewOrder.status: mapped, but not a column of Order[id, ref, "
                        + "status, flagged]");
        assertCode(() -> values().onConflict(PARENT_STATUS).doNothing().build(), MqCode.MQ1804)
                .hasMessage("MQ1804: NewOrder.status: onConflict(...) names a column that is not one of Order[id, "
                        + "ref, status, flagged], so no row carries its value");
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setFromRow(PARENT_STATUS)).build(), MqCode.MQ1804)
                .hasMessage("MQ1804: NewOrder.status: setFromRow(...) on a column that is not one of Order[id, ref, "
                        + "status, flagged], so the incoming row has no value for it");
    }

    @Test
    void ac_wrt_32_a_conflict_where_that_skips_every_filter_updates_every_conflicting_row() {
        ModelInsert<Order, NewOrder> insert = values().onConflict(REF)
                .doUpdate(u -> u.setFromRow(STATUS).where(f -> f.eq(STATUS, Optional.<String>empty()))).build();
        assertThat(insert.definition().conflict().update().where()).isEmpty();
    }

    @Test
    void ac_wrt_24_a_conflict_clause_counts_its_where_once_per_assignment_and_once_more_plus_its_values() {
        ModelInsert<Order, NewOrder> upsert = values().onConflict(REF)
                .doUpdate(u -> u.setFromRow(STATUS).set(CREATED_BY, "batch").setNull(NOTE)
                        .where(f -> f.in(STATUS, List.of("NEW", "PAID")).ne(FLAGGED, true)))
                .build();
        // where: 3 values; assignments: 3 and the version increment; values: the set, the setNull and the increment
        assertThat(upsert.conflictBinds(METAMODEL, List.of())).isEqualTo(3 * 5 + 3);
        assertThat(upsert.conflictRepeatedBinds(METAMODEL, List.of())).isEqualTo(3 * 4);

        ModelInsert<Order, NewOrder> kept = values().onConflict(REF)
                .doUpdate(u -> u.setFromRow(STATUS)).keepVersion().build();
        assertThat(kept.conflictBinds(METAMODEL, List.of())).isZero();
        assertThat(kept.conflictRepeatedBinds(METAMODEL, List.of())).isZero();
        assertThat(values().onConflict(REF).doNothing().build().conflictBinds(METAMODEL, List.of())).isZero();
        assertThat(values().build().conflictBinds(METAMODEL, List.of())).isZero();
    }

    @Test
    void ac_wrt_39_a_conflict_update_counts_the_write_assignments_it_adds_and_not_those_it_assigns_itself() {
        ModelInsert<Order, NewOrder> upsert = values().onConflict(REF)
                .doUpdate(u -> u.setFromRow(STATUS).set(CREATED_BY, "batch").setNull(NOTE)
                        .where(f -> f.in(STATUS, List.of("NEW", "PAID")).ne(FLAGGED, true)))
                .build();
        // The clause sets the note and the status itself; it adds the updatedBy assignment alone
        List<String> written = List.of("note", "updatedBy", "status");
        assertThat(upsert.conflictUpdateAdds(written)).containsExactly("updatedBy");
        assertThat(upsert.conflictBinds(METAMODEL, written)).isEqualTo(3 * 6 + 4);
        assertThat(upsert.conflictRepeatedBinds(METAMODEL, written)).isEqualTo(3 * 5);
        assertThat(values().onConflict(REF).doNothing().build().conflictBinds(METAMODEL, written)).isZero();
        assertThat(values().build().conflictRepeatedBinds(METAMODEL, written)).isZero();
        assertThat(values().build().conflictUpdateAdds(written)).isEmpty();
    }

    // ---- AC-WRT-44

    @Test
    void ac_wrt_44_a_conflict_set_expression_is_recorded_on_its_column_and_binds_no_value_of_its_own() {
        ConflictExpression<String> newest = (stored, incoming, cb) -> cb.coalesce(stored, incoming);
        ModelInsert<Order, NewOrder> upsert = values().onConflict(REF)
                .doUpdate(u -> u.set(CREATED_BY, "batch").setExpression(STATUS, newest)
                        .where(f -> f.eq(NOTE, "N2")))
                .build();
        List<Assignment<?, ?>> assignments = upsert.definition().conflict().update().assignments();

        assertThat(assignments).hasSize(2);
        assertThat(assignments.get(0)).isInstanceOfSatisfying(Assignment.Value.class,
                value -> assertThat(value.column()).isEqualTo(CREATED_BY));
        assertThat(assignments.get(1)).isInstanceOfSatisfying(Assignment.Conflict.class, conflict -> {
            assertThat(conflict.column()).isEqualTo(STATUS);
            assertThat(conflict.expression()).isSameAs(newest);
        });
        // The where repeats per assignment, the setExpression one included: 1 * (2 + the version increment + 1), plus
        // the set's value and the increment's, and none for the setExpression itself.
        assertThat(upsert.conflictBinds(METAMODEL, List.of())).isEqualTo(1 * 4 + 2);
        assertThat(upsert.conflictRepeatedBinds(METAMODEL, List.of())).isEqualTo(1 * 3);

        // The setExpression column counts as an assigned column, so a where reading it is R-WRT-34's case
        ModelInsert<Order, NewOrder> read = values().onConflict(REF)
                .doUpdate(u -> u.setExpression(STATUS, newest).where(f -> f.eq(STATUS, "NEW"))).keepVersion().build();
        assertThat(read.conflictWhereReadsAssigned(METAMODEL, List.of(),
                (owner, path) -> ForeignKeyLookup.Answer.UNKNOWN))
                .containsOnlyKeys("status");
    }

    @Test
    void ac_wrt_44_a_conflict_set_expression_on_a_converted_column_throws_mq1609() {
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setExpression(FLAGGED,
                (stored, incoming, cb) -> cb.coalesce(stored, incoming))).build(), MqCode.MQ1609)
                .hasMessage("MQ1609: NewOrder.flagged: setExpression(...) on a column converted by FlagConverter; "
                        + "the expression's path has the entity attribute's type, not the model's");
    }

    @Test
    void ac_wrt_44_a_conflict_set_expression_on_a_key_a_column_twice_or_off_the_root_throws_mq1804() {
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setExpression(REF,
                (stored, incoming, cb) -> incoming)).build(), MqCode.MQ1804)
                .hasMessage("MQ1804: NewOrder.ref: doUpdate(...) assigns a key column; the conflict key and the id "
                        + "stay as stored");
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.set(STATUS, "x").setExpression(STATUS,
                (stored, incoming, cb) -> incoming)).build(), MqCode.MQ1804)
                .hasMessage("MQ1804: NewOrder.status: doUpdate(...) assigns it twice");
        assertCode(() -> values().onConflict(REF).doUpdate(u -> u.setExpression(PARENT_STATUS,
                (stored, incoming, cb) -> incoming)).build(), MqCode.MQ1804);
    }

    // ---- AC-WRT-45

    @Test
    void ac_wrt_45_on_constraint_names_a_constraint_and_leaves_the_keys_and_arbiter_empty() {
        InsertDraft.Conflict<Order, NewOrder> conflict =
                values().onConstraint("uq_order_ref").doNothing().build().definition().conflict();

        assertThat(conflict.constraint()).isEqualTo("uq_order_ref");
        assertThat(conflict.keys()).isEmpty();
        assertThat(conflict.arbiter()).isEmpty();
    }

    @Test
    void ac_wrt_45_the_arbiter_where_is_carried_into_the_draft_in_order() {
        InsertDraft.Conflict<Order, NewOrder> conflict = values().onConflict(REF)
                .where(f -> f.ne(STATUS, "CLOSED").eq(NOTE, "N"))
                .doUpdate(u -> u.setFromRow(STATUS)).build().definition().conflict();

        assertThat(conflict.keys()).containsExactly(REF);
        List<Condition> arbiter = conflict.arbiter();
        assertThat(arbiter).hasSize(2);
        assertThat(arbiter.get(0).kind()).isEqualTo(Condition.Kind.NE);
        assertThat(arbiter.get(0).column()).contains(STATUS);
        assertThat(arbiter.get(0).values()).containsExactly("CLOSED");
        assertThat(arbiter.get(1).kind()).isEqualTo(Condition.Kind.EQ);
        assertThat(arbiter.get(1).column()).contains(NOTE);
        assertThat(arbiter.get(1).values()).containsExactly("N");
    }

    @Test
    void ac_wrt_45_a_blank_constraint_name_throws_mq1804() {
        assertCode(() -> values().onConstraint(" ").doNothing().build(), MqCode.MQ1804)
                .hasMessage("MQ1804: onConstraint(\" \"): the constraint name is blank; name the unique constraint or "
                        + "index the conflict is detected on");
    }

    @Test
    void ac_wrt_45_an_arbiter_predicate_with_an_expression_an_exists_or_a_sub_select_throws_mq1804() {
        assertCode(() -> values().onConflict(REF).where(f -> f.compare(STATUS, Op.NE, Expr.value("CLOSED")))
                .doNothing().build(), MqCode.MQ1804).hasMessageContaining("onConflict(...).where(...) with COMPARE");
        assertCode(() -> values().onConflict(REF).where(f -> f.exists(ITEMS)).doNothing().build(), MqCode.MQ1804)
                .hasMessageContaining("onConflict(...).where(...) with EXISTS");
        assertCode(() -> values().onConflict(REF).where(f -> f.in(STATUS, SubSelect.of(SOURCE_REF)))
                .doNothing().build(), MqCode.MQ1804).hasMessageContaining("with IN_SUBSELECT");
        assertCode(() -> values().onConflict(REF).where(f -> f.like(STATUS, "OP", LikeMode.STARTS_WITH))
                .doNothing().build(), MqCode.MQ1804).hasMessageContaining("with LIKE");
    }

    @Test
    void ac_flt_26_an_op_in_an_arbiter_where_is_mq1804_at_build_naming_the_operator_in_value_and_field_form() {
        FilterOperator<String, String> differs =
                FilterOperator.of("differs", (ctx, left, right) -> ctx.cb().notEqual(left, right));
        assertCode(() -> values().onConflict(REF).where(f -> f.op(differs, STATUS, "CLOSED")).doNothing().build(),
                MqCode.MQ1804).hasMessageContaining("onConflict(...).where(...) with op(differs)");
        assertCode(() -> values().onConflict(REF).where(f -> f.op(differs, STATUS, NOTE)).doNothing().build(),
                MqCode.MQ1804).hasMessageContaining("op(differs)");
        // Nested too: the check walks the whole predicate.
        assertCode(() -> values().onConflict(REF).where(f -> f.not(g -> g.op(differs, STATUS, "CLOSED")))
                .doNothing().build(), MqCode.MQ1804).hasMessageContaining("op(differs)");
        // An empty Optional records nothing, so the arbiter is a plain conflict target's (R-FLT-01).
        values().onConflict(REF).where(f -> f.ne(STATUS, "CLOSED").op(differs, STATUS, Optional.<String>empty()))
                .doNothing().build();
    }

    @Test
    void ac_wrt_45_an_arbiter_predicate_on_a_joined_column_or_with_an_empty_in_or_or_throws_mq1804() {
        assertCode(() -> values().onConflict(REF).where(f -> f.eq(PARENT_STATUS, "OPEN")).doNothing().build(),
                MqCode.MQ1804).hasMessageContaining("the arbiter has no join, so it filters on root columns");
        assertCode(() -> values().onConflict(REF).where(f -> f.in(STATUS, List.of())).doNothing().build(),
                MqCode.MQ1804).hasMessageContaining("with an empty IN");
        assertCode(() -> values().onConflict(REF).where(f -> f.notIn(STATUS, List.of())).doNothing().build(),
                MqCode.MQ1804).hasMessageContaining("with an empty NOT_IN");
        assertCode(() -> values().onConflict(REF).where(f -> f.or(List.of())).doNothing().build(), MqCode.MQ1804)
                .hasMessageContaining("with an empty OR");
        assertThat(values().onConflict(REF).where(f -> f.in(STATUS, List.of("OPEN", "NEW")).isNull(NOTE)
                .or(g -> g.eq(NOTE, "a"), g -> g.not(n -> n.ne(STATUS, "X")))).doNothing().build()
                .conflictArbiter()).hasSize(3);
    }

    @Test
    void ac_wrt_45_an_arbiter_where_that_skips_every_filter_throws_mq1601() {
        assertCode(() -> values().onConflict(REF).where(f -> f.eq(STATUS, Optional.<String>empty()))
                .doNothing().build(), MqCode.MQ1601)
                .hasMessageContaining("onConflict(...).where(...) left no predicate");
    }

    // ---- ChunkedWriteException

    @Test
    void ac_wrt_26_an_insert_values_failure_reports_the_next_row_and_the_rows_in_doubt() {
        var cause = new RuntimeException("commit failed");
        var e = new ChunkedWriteException("chunk 3", 200L, 200, 100, cause);
        assertThat(e.code()).isEqualTo(MqCode.MQ2502);
        assertThat(e.committedRows()).isEqualTo(200L);
        assertThat(e.nextRowIndex()).isEqualTo(OptionalInt.of(200));
        assertThat(e.inDoubtRowCount()).isEqualTo(100);
        assertThat(e.lastCommittedKey()).isEmpty();
        assertThat(e.inDoubtKeys()).isEmpty();
        assertThat(e).hasCause(cause);

        var keyed = new ChunkedWriteException("chunk 3", 2L, 7L, List.of(8L, 9L), cause);
        assertThat(keyed.nextRowIndex()).isEmpty();
        assertThat(keyed.inDoubtRowCount()).isZero();
        assertThatThrownBy(() -> new ChunkedWriteException("x", 0L, -1, 0, cause))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ChunkedWriteException("x", 0L, 0, -1, cause))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ac_wrt_26_the_insert_values_failure_stays_serializable() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ObjectOutputStream(bytes)) {
            out.writeObject(new ChunkedWriteException("chunk 3", 200L, 200, 100, new RuntimeException("commit")));
        }
        try (var in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            var e = (ChunkedWriteException) in.readObject();
            assertThat(e.nextRowIndex()).isEqualTo(OptionalInt.of(200));
            assertThat(e.inDoubtRowCount()).isEqualTo(100);
        }
    }

    private static ModelInsert.Mapping<Order, NewOrder, OrderView> select() {
        return ModelInsert.select(COLUMNS, SOURCE).map(ID, SOURCE_ID).map(REF, SOURCE_REF).map(STATUS, SOURCE_STATUS)
                .map(FLAGGED, SOURCE_FLAGGED_CONVERTED);
    }

    private static ValuesInsert.Rows<Order, Long, NewOrder> values(NewOrder... rows) {
        return ValuesInsert.builder(COLUMNS, Long.class, rows.length == 0 ? List.of(FIRST, SECOND) : List.of(rows));
    }

    private static AbstractThrowableAssert<?, ? extends Throwable> assertCode(ThrowingCallable call, MqCode code) {
        return assertThatThrownBy(call).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(code));
    }
}
