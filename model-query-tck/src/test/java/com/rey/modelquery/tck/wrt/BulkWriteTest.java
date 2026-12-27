package com.rey.modelquery.tck.wrt;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.rey.modelquery.core.Assignment;
import com.rey.modelquery.core.Changes;
import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnConverter;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.FilterOperator;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.NullOrdering;
import com.rey.modelquery.core.PersistenceContextMode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.MysqlStreamingMode;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.spi.ReturningShape;
import com.rey.modelquery.jpa.spi.VendorProfile;
import com.rey.modelquery.jpa.spi.WriteStatement;
import com.rey.modelquery.jpa.vendor.VendorResolver;
import com.rey.modelquery.tck.col.CompositeKeyItemEntity;
import com.rey.modelquery.tck.col.CounterRowEntity;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.col.OrderStatus;
import com.rey.modelquery.tck.col.StampedOrderEntity;
import com.rey.modelquery.tck.harness.InlineValueHandling;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.Cache;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.FlushModeType;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.Query;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaQuery;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Assumptions;

/**
 * Bulk updates and deletes rendered as one statement, or one per run of keys (spec api/14 R-WRT-07, R-WRT-08,
 * R-WRT-10, R-WRT-11, R-WRT-13, R-WRT-14, R-WRT-15, R-WRT-16, R-WRT-18, D-61, D-62, D-63). Every write runs in a
 * transaction that is rolled back, so the shared fixture stays as seeded. A write that reads its target table in a
 * sub-query runs as one statement where the profile allows it and key-first elsewhere, MySQL among the Tier-1
 * databases (R-WRT-11).
 */
class BulkWriteTest {

    /** The update model; also read back as a one-column query model. */
    record OrderPatch(Long id) {}

    /** The model a returning write maps its rows to (R-WRT-50): two root columns and a to-one's id. */
    record ItemRow(Long id, Integer quantity, Long orderId) {}

    /** A returning update's model of an order's id and version (R-WRT-50, R-WRT-16). */
    record OrderVersion(Long id, Integer version) {}

    /** A {@code counter_rows} row: the id and the value a returning insert wrote (AC-WRT-43). */
    record CounterRow(Long id, Long nextValue) {}

    /** The new value a counter upsert's returning clause reads (AC-WRT-44). */
    record CounterValue(Long nextValue) {}

    record CustomerPatch(Long id) {}

    record ItemPatch(Long id) {}

    record ItemRowPatch(Long id) {}

    record TenantItemPatch(Integer tenantId, Integer itemNo) {}

    /** {@code #42} in the model, {@code 42} in the entity. */
    static final class RefConverter implements ColumnConverter<String, Long> {
        static final RefConverter INSTANCE = new RefConverter();

        @Override
        public String toModel(Long attribute) {
            return "#" + attribute;
        }

        @Override
        public Long toAttribute(String model) {
            return Long.valueOf(model.substring(1));
        }
    }

    static final class StatusConverter implements ColumnConverter<OrderStatus, String> {
        static final StatusConverter INSTANCE = new StatusConverter();

        @Override
        public OrderStatus toModel(String attribute) {
            return OrderStatus.valueOf(attribute);
        }

        @Override
        public String toAttribute(OrderStatus model) {
            return model.name();
        }
    }

    private static final TableField<OrderEntity, OrderEntity> ORDERS = TableField.root(OrderEntity.class);
    private static final TableField<OrderEntity, CustomerEntity> CUSTOMER = TableField.join(ORDERS, "customer", INNER);
    private static final TableField<OrderEntity, CustomerEntity> REFERRER = TableField.join(ORDERS, "referrer", LEFT);

    private static final ColumnField<OrderPatch, OrderEntity, Long> ID =
            ColumnField.of(OrderPatch.class, ORDERS, "id", Long.class);
    private static final ColumnField<OrderPatch, OrderEntity, String> STATUS =
            ColumnField.of(OrderPatch.class, ORDERS, "status", String.class);
    private static final ColumnField<OrderPatch, OrderEntity, OrderStatus> STATUS_CODE = ColumnField.of(
            OrderPatch.class, ORDERS, "status", OrderStatus.class, String.class, StatusConverter.INSTANCE);
    private static final ColumnField<OrderPatch, OrderEntity, BigDecimal> TOTAL =
            ColumnField.of(OrderPatch.class, ORDERS, "total", BigDecimal.class);
    /** The to-one {@code referrer}, written by id (R-WRT-14). */
    private static final ColumnField<OrderPatch, OrderEntity, Long> REFERRER_ID =
            ColumnField.of(OrderPatch.class, ORDERS, "referrer", Long.class);
    /** The to-one {@code customer}, written by an id that a converter turns from {@code #42} into 42. */
    private static final ColumnField<OrderPatch, OrderEntity, String> CUSTOMER_REF =
            ColumnField.of(OrderPatch.class, ORDERS, "customer", String.class, Long.class, RefConverter.INSTANCE);
    /** A hand-written column over the {@code @Version} attribute. */
    private static final ColumnField<OrderPatch, OrderEntity, Integer> VERSION =
            ColumnField.of(OrderPatch.class, ORDERS, "version", Integer.class);
    private static final ColumnField<OrderPatch, CustomerEntity, String> CUSTOMER_COUNTRY =
            ColumnField.of(OrderPatch.class, CUSTOMER, "country", String.class);
    private static final ColumnField<OrderPatch, CustomerEntity, String> REFERRER_COUNTRY =
            ColumnField.of(OrderPatch.class, REFERRER, "country", String.class);

    private static final ModelUpdate.Start<OrderEntity> UPDATE = ModelUpdate.builder(ORDERS);
    /** The orders of an order's customer: an {@code exists(...)} over it reads the orders table again. */
    private static final TableField<CustomerEntity, OrderEntity> CUSTOMER_ORDERS =
            TableField.join(CUSTOMER, "orders", INNER);
    private static final ColumnField<OrderPatch, OrderEntity, String> CUSTOMER_ORDER_STATUS =
            ColumnField.of(OrderPatch.class, CUSTOMER_ORDERS, "status", String.class);
    /** A second entity on the orders table, and the orders of its customer, which an {@code exists} reads. */
    private static final TableField<StampedOrderEntity, StampedOrderEntity> STAMPED =
            TableField.root(StampedOrderEntity.class);
    private static final ColumnField<OrderPatch, StampedOrderEntity, Long> STAMPED_ID =
            ColumnField.of(OrderPatch.class, STAMPED, "id", Long.class);
    private static final ColumnField<OrderPatch, StampedOrderEntity, String> STAMPED_STATUS =
            ColumnField.of(OrderPatch.class, STAMPED, "status", String.class);
    private static final TableField<CustomerEntity, OrderEntity> STAMPED_CUSTOMER_ORDERS =
            TableField.join(TableField.join(STAMPED, "customer", INNER), "orders", INNER);
    private static final ColumnField<OrderPatch, OrderEntity, String> STAMPED_CUSTOMER_ORDER_STATUS =
            ColumnField.of(OrderPatch.class, STAMPED_CUSTOMER_ORDERS, "status", String.class);
    private static final TableField<OrderEntity, OrderItemEntity> ORDER_ITEMS =
            TableField.join(ORDERS, "items", INNER);
    private static final ColumnField<OrderPatch, OrderItemEntity, Integer> ITEM_QUANTITY =
            ColumnField.of(OrderPatch.class, ORDER_ITEMS, "quantity", Integer.class);

    /** The counter update's root: an order item, whose {@code quantity} has no {@code @Version} to write too. */
    private static final TableField<OrderItemEntity, OrderItemEntity> ITEM_ROWS =
            TableField.root(OrderItemEntity.class);
    private static final ColumnField<ItemRowPatch, OrderItemEntity, Long> ITEM_ROW_ID =
            ColumnField.of(ItemRowPatch.class, ITEM_ROWS, "id", Long.class);
    private static final ColumnField<ItemRowPatch, OrderItemEntity, Integer> ITEM_ROW_QUANTITY =
            ColumnField.of(ItemRowPatch.class, ITEM_ROWS, "quantity", Integer.class);
    private static final ColumnField<ItemRow, OrderItemEntity, Long> ROW_ID =
            ColumnField.of(ItemRow.class, ITEM_ROWS, "id", Long.class);
    private static final ColumnField<ItemRow, OrderItemEntity, Integer> ROW_QUANTITY =
            ColumnField.of(ItemRow.class, ITEM_ROWS, "quantity", Integer.class);
    private static final ColumnField<OrderVersion, OrderEntity, Long> VERSIONED_ID =
            ColumnField.of(OrderVersion.class, ORDERS, "id", Long.class);
    private static final ColumnField<OrderVersion, OrderEntity, Integer> VERSIONED_VERSION =
            ColumnField.of(OrderVersion.class, ORDERS, "version", Integer.class);
    private static final TableField<OrderItemEntity, OrderEntity> ROW_ORDER =
            TableField.join(ITEM_ROWS, "order", INNER);
    private static final ColumnField<ItemRow, OrderEntity, Long> ROW_ORDER_ID =
            ColumnField.of(ItemRow.class, ROW_ORDER, "id", Long.class);
    /**
     * The returning write's query (R-WRT-50): the id, the quantity and the order's id, read from the written row's
     * foreign key, that it hands back per changed row.
     */
    private static final ModelQuery.Builder<OrderItemEntity, Long, ItemRow> ITEM_ROW_RETURNING =
            ModelQuery.builder(ITEM_ROWS, row -> new ItemRow(row.get(ROW_ID), row.get(ROW_QUANTITY),
                    row.get(ROW_ORDER_ID))).select(SelectSet.of(ROW_ID, ROW_QUANTITY, ROW_ORDER_ID))
                    .primaryKey(PrimaryKey.of(ROW_ID));

    /**
     * The counter a conflict {@code setExpression} increments (AC-WRT-44): {@code counter_rows} is empty in the seed,
     * so its first insert adds {@code next_value} and each further insert of the same id adds one to the stored value.
     */
    private static final TableField<CounterRowEntity, CounterRowEntity> COUNTERS =
            TableField.root(CounterRowEntity.class);
    private static final ColumnField<CounterRow, CounterRowEntity, Long> COUNTER_ID =
            ColumnField.of(CounterRow.class, COUNTERS, "id", Long.class);
    private static final ColumnField<CounterRow, CounterRowEntity, Long> COUNTER_NEXT =
            ColumnField.of(CounterRow.class, COUNTERS, "nextValue", Long.class);
    private static final InsertColumns<CounterRow, CounterRowEntity> COUNTER_COLUMNS =
            InsertColumns.<CounterRow, CounterRowEntity>of(COUNTERS).addKey(COUNTER_ID, CounterRow::id)
                    .add(COUNTER_NEXT, CounterRow::nextValue);
    /** What a plain returning insert maps its written row to: the id and the value it wrote (R-WRT-50). */
    private static final ModelQuery.Builder<CounterRowEntity, Long, CounterRow> COUNTER_RETURNING =
            ModelQuery.builder(COUNTERS, row -> new CounterRow(row.get(COUNTER_ID), row.get(COUNTER_NEXT)))
                    .select(SelectSet.of(COUNTER_ID, COUNTER_NEXT)).primaryKey(PrimaryKey.of(COUNTER_ID));
    /** What a counter upsert maps its updated row to: only the new value, so its clause returns {@code next_value}. */
    private static final ColumnField<CounterValue, CounterRowEntity, Long> COUNTER_VALUE_ID =
            ColumnField.of(CounterValue.class, COUNTERS, "id", Long.class);
    private static final ColumnField<CounterValue, CounterRowEntity, Long> COUNTER_NEW =
            ColumnField.of(CounterValue.class, COUNTERS, "nextValue", Long.class);
    private static final ModelQuery.Builder<CounterRowEntity, Long, CounterValue> COUNTER_VALUE_RETURNING =
            ModelQuery.builder(COUNTERS, row -> new CounterValue(row.get(COUNTER_NEW)))
                    .select(SelectSet.of(COUNTER_NEW)).primaryKey(PrimaryKey.of(COUNTER_VALUE_ID));

    private static final TableField<CustomerEntity, CustomerEntity> CUSTOMERS = TableField.root(CustomerEntity.class);
    private static final ColumnField<CustomerPatch, CustomerEntity, Long> CUSTOMER_ID =
            ColumnField.of(CustomerPatch.class, CUSTOMERS, "id", Long.class);
    private static final ColumnField<CustomerPatch, CustomerEntity, String> NAME =
            ColumnField.of(CustomerPatch.class, CUSTOMERS, "name", String.class);
    private static final ColumnField<CustomerPatch, CustomerEntity, String> EMAIL =
            ColumnField.of(CustomerPatch.class, CUSTOMERS, "email", String.class);

    private static final TableField<CompositeKeyItemEntity, CompositeKeyItemEntity> TENANT_ITEMS =
            TableField.root(CompositeKeyItemEntity.class);
    private static final ColumnField<TenantItemPatch, CompositeKeyItemEntity, Integer> TENANT_ID =
            ColumnField.of(TenantItemPatch.class, TENANT_ITEMS, "tenantId", Integer.class);
    private static final ColumnField<TenantItemPatch, CompositeKeyItemEntity, Integer> ITEM_NO =
            ColumnField.of(TenantItemPatch.class, TENANT_ITEMS, "itemNo", Integer.class);
    private static final ColumnField<TenantItemPatch, CompositeKeyItemEntity, String> LABEL =
            ColumnField.of(TenantItemPatch.class, TENANT_ITEMS, "label", String.class);

    /** The {@code OTHER} profile: 1 000 values per IN list and 2 000 binds per statement (R-VND-06). */
    private static final ModelQueryConfig OTHER = ModelQueryConfig.defaults().vendor(DatabaseVendor.OTHER);

    /** The clamp under {@link #SEVEN_KEYS}: the largest power of two within its 7 values per IN list (D-80). */
    private static final int ROUND = 4;

    /**
     * An {@code OTHER} profile taking 7 values per IN list: it cannot read the target table in a sub-query, so a
     * joined write runs key-first, in rounds of {@link #ROUND} keys (R-WRT-11, D-63).
     */
    static final ModelQueryConfig SEVEN_KEYS = OTHER.vendorProfiles(List.of(new VendorProfile() {
        @Override
        public DatabaseVendor vendor() {
            return DatabaseVendor.OTHER;
        }

        @Override
        public int maxInListSize() {
            return 7;
        }

        @Override
        public int maxBindParameters() {
            return 2_000;
        }

        @Override
        public void applyTimeout(Query query, Duration timeout) {}

        @Override
        public NullOrdering defaultAscendingNullOrdering() {
            return NullOrdering.UNKNOWN;
        }
    }));

    private static final TableField<OrderItemEntity, OrderItemEntity> ITEMS = TableField.root(OrderItemEntity.class);
    private static final TableField<OrderItemEntity, OrderEntity> ITEM_ORDER = TableField.join(ITEMS, "order", INNER);
    private static final ColumnField<ItemPatch, OrderItemEntity, Long> ITEM_ID =
            ColumnField.of(ItemPatch.class, ITEMS, "id", Long.class);
    private static final ColumnField<ItemPatch, OrderEntity, String> ITEM_ORDER_STATUS =
            ColumnField.of(ItemPatch.class, ITEM_ORDER, "status", String.class);

    /** A change set over {@link OrderPatch}, as a generated one behaves: set columns in the order set. */
    static final class OrderPatchChanges implements Changes<OrderPatch> {
        private final Map<ColumnField<OrderPatch, ?, ?>, Assignment<OrderPatch, ?>> set = new LinkedHashMap<>();

        <C> OrderPatchChanges with(ColumnField<OrderPatch, ?, C> column, C value) {
            set.put(column, value == null ? Assignment.ofNull(column) : Assignment.of(column, value));
            return this;
        }

        @Override
        public boolean isSet(ColumnField<OrderPatch, ?, ?> column) {
            return set.containsKey(column);
        }

        @Override
        public OrderPatchChanges unset(ColumnField<OrderPatch, ?, ?> column) {
            set.remove(column);
            return this;
        }

        @Override
        public boolean isEmpty() {
            return set.isEmpty();
        }

        @Override
        public List<Assignment<OrderPatch, ?>> assignments() {
            return List.copyOf(set.values());
        }
    }

    /** One order as stored. */
    record StoredOrder(String status, BigDecimal total, Long customerId, Long referrerId, Integer version) {}

    // ---- AC-WRT-01

    @TckTest
    void ac_wrt_01_a_change_set_writes_only_its_set_columns_and_null_where_it_was_set_to_null(TckDatabase db) {
        // Order 3 has a referrer (every third order does) and is CANCELLED; total is left unset.
        var changes = new OrderPatchChanges().with(STATUS, "PAID").with(REFERRER_ID, null);
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(changes).whereKey(3L).build();
        var rows = new ArrayList<StoredOrder>();
        long[] written = new long[1];

        List<String> sql = SqlSnapshots.assertMatches(db, "wrt-01-change-set", ds -> inRolledBackTransaction(ds,
                em -> {
                    rows.add(stored(em, 3L));
                    written[0] = orders(em).update(update);
                    rows.add(stored(em, 3L));
                }));

        assertThat(written[0]).isEqualTo(1);
        StoredOrder before = rows.get(0);
        StoredOrder after = rows.get(1);
        assertThat(before.referrerId()).isNotNull();
        assertThat(after).isEqualTo(new StoredOrder("PAID", before.total(), before.customerId(), null,
                before.version() + 1));
        String write = sql.stream().filter(s -> s.startsWith("update")).findFirst().orElseThrow();
        assertThat(write).contains("status=?").contains("referrer_id=null").doesNotContain("total");
    }

    @TckTest
    void ac_wrt_04_a_hand_written_column_over_the_version_attribute_throws_mq1605_before_any_statement(
            TckDatabase db) {
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(VERSION, 7).whereKey(3L).build();

        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em ->
                assertThatThrownBy(() -> orders(em).update(update))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1605))));

        assertThat(sql).isEmpty();
    }

    // ---- AC-WRT-05

    @TckTest
    void ac_wrt_05_an_empty_change_set_runs_no_sql_and_with_expect_version_a_stale_version_throws(TckDatabase db) {
        var empty = UPDATE.primaryKey(PrimaryKey.of(ID)).set(new OrderPatchChanges()).whereKey(5L).build();
        var expecting = UPDATE.primaryKey(PrimaryKey.of(ID)).set(new OrderPatchChanges()).whereKey(5L)
                .expectVersion(0).build();
        long[] written = new long[2];
        var versions = new ArrayList<Integer>();

        List<String> none = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds,
                em -> written[0] = orders(em).update(empty)));
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            written[1] = orders(em).update(expecting);
            versions.add(stored(em, 5L).version());
            // The version is 1 now, so expecting 0 again writes nothing and fails loudly.
            assertThatThrownBy(() -> orders(em).update(expecting)).isInstanceOf(OptimisticLockException.class);
        });

        assertThat(written).containsExactly(0, 1);
        assertThat(none).isEmpty();
        assertThat(versions).containsExactly(1);
    }

    // ---- AC-WRT-06

    @TckTest
    void ac_wrt_06_where_keys_past_the_in_list_limit_updates_every_distinct_key_once(TckDatabase db) {
        // 2 500 distinct keys, the first 100 given twice: five statements of at most 512 keys, the largest power of two
        // within OTHER's 1 000-value IN lists.
        List<Long> keys = new ArrayList<>(LongStream.rangeClosed(1, 2_500).boxed().toList());
        keys.addAll(LongStream.rangeClosed(1, 100).boxed().toList());
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "KEYED").whereKeys(keys).build();
        var before = new LinkedHashMap<Long, Integer>();
        var after = new LinkedHashMap<Long, Integer>();
        long[] written = new long[1];

        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> {
            before.putAll(versions(em));
            written[0] = ModelQueryExecutor.create(em, OrderEntity.class, OTHER).update(update);
            after.putAll(versions(em));
        }));

        assertThat(written[0]).isEqualTo(2_500);
        assertThat(writes(sql, "update")).extracting(BulkWriteTest::binds)
                .containsExactly(514L, 514L, 514L, 514L, 454L);
        before.forEach((id, version) -> assertThat(after.get(id)).as("version of order %d", id)
                .isEqualTo(id <= 2_500 ? version + 1 : version));
    }

    @TckTest
    void ac_wrt_06_composite_where_keys_count_the_statement_own_binds_and_update_every_distinct_key_once(
            TckDatabase db) {
        // 1 999 distinct keys of two binds each, the first 50 given twice. The SET value and a notIn of 999 absent
        // item numbers take 1 000 of OTHER's 2 000 binds, so a statement takes 500 keys, rounded down to 256, not
        // the 512 of an empty statement: eight statements, not four.
        List<Integer> absent = IntStream.rangeClosed(1, 999).map(no -> -no).boxed().toList();
        List<List<Object>> keys = new ArrayList<>();
        for (int i = 0; i < 1_999; i++) {
            keys.add(List.of(i / 100 + 1, i % 100 + 1));
        }
        keys.addAll(keys.subList(0, 50));
        var update = ModelUpdate.builder(TENANT_ITEMS).primaryKey(PrimaryKey.composite(TENANT_ID, ITEM_NO))
                .set(LABEL, "KEYED").whereKeys(keys).where(f -> f.notIn(ITEM_NO, absent)).build();
        long[] written = new long[1];
        var labelled = new ArrayList<Object[]>();

        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> {
            written[0] = ModelQueryExecutor.create(em, CompositeKeyItemEntity.class, OTHER).update(update);
            labelled.addAll(em.createQuery("select i.tenantId, i.itemNo from CompositeKeyItemEntity i"
                    + " where i.label = 'KEYED'", Object[].class).getResultList());
        }));

        assertThat(written[0]).isEqualTo(1_999);
        assertThat(writes(sql, "update")).extracting(BulkWriteTest::binds)
                .containsExactly(1_512L, 1_512L, 1_512L, 1_512L, 1_512L, 1_512L, 1_512L, 1_414L);
        // Every item but the last, (20, 100).
        assertThat(labelled).hasSize(1_999).noneMatch(row -> row[0].equals(20) && row[1].equals(100));
    }

    @TckTest
    void ac_wrt_06_where_keys_with_no_keys_runs_no_sql_and_a_duplicate_key_is_deleted_once(TckDatabase db) {
        var noUpdate = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "NONE").whereKeys(List.of()).build();
        var noDelete = ModelDelete.builder(ORDERS).primaryKey(PrimaryKey.of(ID)).whereKeys(List.of()).build();
        var twice = ModelDelete.builder(TENANT_ITEMS).primaryKey(PrimaryKey.composite(TENANT_ID, ITEM_NO))
                .whereKeys(List.of(List.of(3, 7), List.of(3, 8), List.of(3, 7))).build();
        long[] written = new long[3];

        List<String> none = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> {
            written[0] = orders(em).update(noUpdate);
            written[1] = orders(em).delete(noDelete);
        }));
        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> written[2] =
                ModelQueryExecutor.create(em, CompositeKeyItemEntity.class, ModelQueryConfig.defaults())
                        .delete(twice)));

        assertThat(none).isEmpty();
        assertThat(written).containsExactly(0, 0, 2);
        assertThat(writes(sql, "delete")).extracting(BulkWriteTest::binds).containsExactly(4L);
    }

    @TckTest
    void ac_wrt_06_a_primary_key_that_is_not_the_entity_id_throws_mq1608_before_any_statement(TckDatabase db) {
        var update = UPDATE.primaryKey(PrimaryKey.of(STATUS)).set(TOTAL, BigDecimal.ONE).whereKey("NEW").build();
        var delete = ModelDelete.builder(ORDERS).primaryKey(PrimaryKey.of(STATUS)).whereKey("NEW").build();

        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> {
            // A pending change the flush would write: the check comes before the flush.
            em.setFlushMode(FlushModeType.COMMIT);
            em.find(CustomerEntity.class, 7L).rename("Pending");
            assertThatThrownBy(() -> orders(em).update(update))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1608));
            assertThatThrownBy(() -> orders(em).delete(delete))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1608));
        }));

        assertThat(sql).noneMatch(statement -> statement.startsWith("update") || statement.startsWith("delete"));
    }

    // ---- AC-WRT-07 (one statement on H2 and PostgreSQL, key-first on MySQL; chunked: M6.5)

    @TckTest
    void ac_wrt_07_a_joined_where_renders_whole_in_one_exists_and_writes_the_rows_the_read_returns(TckDatabase db) {
        // not(...) over a LEFT-joined column: an order with no referrer is excluded by the read, so by the write too.
        UnaryOperator<Filters<OrderPatch>> where = f -> f
                .eq(CUSTOMER_COUNTRY, "VN")
                .not(g -> g.eq(REFERRER_COUNTRY, "VN"))
                .lt(ID, 600L);
        var read = ModelQuery.builder(ORDERS, row -> new OrderPatch(row.get(ID)))
                .select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID)).where(where).build();
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED").where(where).build();
        var expected = new ArrayList<Long>();
        var marked = new ArrayList<Long>();
        long[] written = new long[1];
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em ->
                orders(em).list(read, Limit.unlimited()).forEach(order -> expected.add(order.id())));

        SqlSnapshots.assertMatches(db, "wrt-07-joined-update-exists", ds -> inRolledBackTransaction(ds, em -> {
            written[0] = orders(em).update(update);
            marked.addAll(em.createQuery("select o.id from OrderEntity o where o.status = 'MARKED'", Long.class)
                    .getResultList());
        }));

        assertThat(expected).isNotEmpty();
        assertThat(written[0]).isEqualTo(expected.size());
        assertThat(marked).containsExactlyInAnyOrderElementsOf(expected);
    }

    @TckTest
    void ac_wrt_07_a_joined_delete_renders_one_exists_and_deletes_the_rows_the_read_returns(TckDatabase db) {
        UnaryOperator<Filters<ItemPatch>> where = f -> f.eq(ITEM_ORDER_STATUS, "CANCELLED").lte(ITEM_ID, 400L);
        var read = ModelQuery.builder(ITEMS, row -> new ItemPatch(row.get(ITEM_ID)))
                .select(SelectSet.of(ITEM_ID)).primaryKey(PrimaryKey.of(ITEM_ID)).where(where).build();
        var delete = ModelDelete.builder(ITEMS).primaryKey(PrimaryKey.of(ITEM_ID)).where(where).build();
        var expected = new ArrayList<Long>();
        var left = new ArrayList<Long>();
        long[] deleted = new long[1];
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> ModelQueryExecutor
                .create(em, OrderItemEntity.class, ModelQueryConfig.defaults()).list(read, Limit.unlimited())
                .forEach(item -> expected.add(item.id())));

        SqlSnapshots.assertMatches(db, "wrt-07-joined-delete-exists", ds -> inRolledBackTransaction(ds, em -> {
            deleted[0] = ModelQueryExecutor.create(em, OrderItemEntity.class, ModelQueryConfig.defaults())
                    .delete(delete);
            left.addAll(em.createQuery("select i.id from OrderItemEntity i where i.id <= 400", Long.class)
                    .getResultList());
        }));

        assertThat(expected).isNotEmpty();
        assertThat(deleted[0]).isEqualTo(expected.size());
        assertThat(left).hasSize(400 - expected.size()).doesNotContainAnyElementsOf(expected);
    }

    @TckTest
    void ac_wrt_07_an_exists_path_back_to_the_root_entity_writes_the_rows_the_read_returns(TckDatabase db) {
        // The sub-query reads orders again, through the customer: one statement where the database allows it, else
        // key-first.
        UnaryOperator<Filters<OrderPatch>> where = f -> f
                .exists(CUSTOMER_ORDERS, g -> g.eq(CUSTOMER_ORDER_STATUS, "CANCELLED"))
                .lt(ID, 300L);
        assertWritesTheRowsTheReadReturns(db, "wrt-07-exists-back-to-root", ModelQueryConfig.defaults(), where);
    }

    @TckTest
    void ac_flt_50_an_exists_nested_on_its_path_writes_the_rows_the_read_returns(TckDatabase db) {
        // The nested sub-query reads orders again for its FROM: key-first where the database cannot read its target.
        List<String> sql = assertWritesTheRowsTheReadReturns(db, "flt-50-nested-exists-update",
                ModelQueryConfig.defaults(), f -> f.exists(ORDER_ITEMS, g -> g.gte(ITEM_QUANTITY, 3)
                        .notExists(ORDER_ITEMS, h -> h.gte(ITEM_QUANTITY, 8))).lt(ID, 300L));

        assertThat(writes(sql, "update")).isNotEmpty().allSatisfy(u -> {
            if (targetTableInSubquery(db)) {
                assertThat(u).contains("exists");
            } else {
                assertThat(u).doesNotContain("exists");
            }
        });
    }

    @TckTest
    void ac_flt_16_a_bulk_delete_whose_sub_select_reads_its_target_runs_key_first_on_mysql(TckDatabase db) {
        // The sub-select reads order_items, the delete's own table: where the database cannot read its target in a
        // sub-query it selects the matching keys first, then deletes by key with the root terms re-applied (R-WRT-11).
        SubSelect<ItemPatch, Long> cancelled = SubSelect.of(ITEM_ID).where(f -> f.eq(ITEM_ORDER_STATUS, "CANCELLED"));
        UnaryOperator<Filters<ItemPatch>> where = f -> f.in(ITEM_ID, cancelled).lte(ITEM_ID, 300L);
        var read = ModelQuery.builder(ITEMS, row -> new ItemPatch(row.get(ITEM_ID)))
                .select(SelectSet.of(ITEM_ID)).primaryKey(PrimaryKey.of(ITEM_ID)).where(where).build();
        var delete = ModelDelete.builder(ITEMS).primaryKey(PrimaryKey.of(ITEM_ID)).where(where).build();
        List<Long> expected = new ArrayList<>();
        var left = new ArrayList<Long>();
        long[] deleted = new long[1];
        inRolledBackTransaction(JoinTestSupport.dataSource(db),
                em -> ModelQueryExecutor.create(em, OrderItemEntity.class, ModelQueryConfig.defaults())
                        .list(read, Limit.unlimited()).forEach(item -> expected.add(item.id())));

        List<String> sql = SqlSnapshots.assertMatches(db, "flt-16-sub-select-delete", ds -> inRolledBackTransaction(ds,
                em -> {
                    deleted[0] = ModelQueryExecutor.create(em, OrderItemEntity.class, ModelQueryConfig.defaults())
                            .delete(delete);
                    left.addAll(em.createQuery("select i.id from OrderItemEntity i where i.id <= 300", Long.class)
                            .getResultList());
                }));

        assertThat(expected).isNotEmpty();
        assertThat(deleted[0]).isEqualTo(expected.size());
        assertThat(left).hasSize(300 - expected.size()).doesNotContainAnyElementsOf(expected);
        if (!targetTableInSubquery(db)) {
            assertThat(keySelects(sql)).as("key select").isNotEmpty();
            assertThat(writes(sql, "delete")).isNotEmpty().allSatisfy(statement -> assertThat(statement)
                    .doesNotContain("select"));
        } else {
            assertThat(keySelects(sql)).as("key select").isEmpty();
            assertThat(writes(sql, "delete")).singleElement().asString().contains("in ((select");
        }
    }

    @TckTest
    void ac_wrt_20_an_exists_over_a_second_entity_on_the_roots_table_runs_key_first_where_needed(TckDatabase db) {
        // The sub-query reads orders through OrderEntity, while the root is StampedOrderEntity on the same table: only
        // the tables model-query-hibernate reports tell them apart (D-109).
        List<Long> expected = readIds(db, f -> f.exists(CUSTOMER_ORDERS, g -> g.eq(CUSTOMER_ORDER_STATUS, "CANCELLED"))
                .lt(ID, 300L));
        var update = ModelUpdate.builder(STAMPED).primaryKey(PrimaryKey.of(STAMPED_ID)).set(STAMPED_STATUS, "MARKED")
                .where(f -> f.exists(STAMPED_CUSTOMER_ORDERS, g -> g.eq(STAMPED_CUSTOMER_ORDER_STATUS, "CANCELLED"))
                        .lt(STAMPED_ID, 300L))
                .build();
        var marked = new ArrayList<Long>();
        long[] written = new long[1];

        List<String> sql = SqlSnapshots.assertMatches(db, "wrt-20-exists-over-second-entity-on-root-table",
                ds -> inRolledBackTransaction(ds, em -> {
                    written[0] = ModelQueryExecutor.create(em, StampedOrderEntity.class, ModelQueryConfig.defaults())
                            .update(update);
                    marked.addAll(markedIds(em));
                }));

        assertThat(expected).isNotEmpty();
        assertThat(written[0]).isEqualTo(expected.size());
        assertThat(marked).containsExactlyInAnyOrderElementsOf(expected);
        List<String> updates = writes(sql, "update");
        if (!targetTableInSubquery(db)) {
            assertThat(keySelects(sql)).as("key select").isNotEmpty();
            assertThat(updates).isNotEmpty().allSatisfy(u -> assertThat(u).doesNotContain("exists"));
        } else {
            assertThat(keySelects(sql)).as("key select").isEmpty();
            assertThat(updates).singleElement().asString().contains("exists");
        }
    }

    @TckTest
    void ac_wrt_07_an_exists_path_away_from_the_root_runs_as_one_statement_on_every_vendor(TckDatabase db) {
        UnaryOperator<Filters<OrderPatch>> where = f -> f.exists(ORDER_ITEMS, g -> g.eq(ITEM_QUANTITY, 9)).lt(ID, 300L);
        List<String> sql = assertWritesTheRowsTheReadReturns(db, "wrt-07-exists-away-from-root",
                ModelQueryConfig.defaults(), where);

        assertThat(sql).hasSize(2).last().asString().startsWith("select");
    }

    @TckTest
    void ac_wrt_07_key_first_selects_keys_in_rounds_of_the_clamp_and_writes_the_rows_the_read_returns(
            TckDatabase db) {
        // OTHER cannot read the target table in a sub-query, and this profile takes 7 values per IN list, so rounds
        // of 4 keys.
        UnaryOperator<Filters<OrderPatch>> where = f -> f
                .eq(CUSTOMER_COUNTRY, "VN")
                .not(g -> g.eq(REFERRER_COUNTRY, "VN"))
                .lt(ID, 600L);
        List<Long> expected = readIds(db, where);
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED").where(where).build();
        var marked = new ArrayList<Long>();
        long[] written = new long[1];

        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> {
            written[0] = ModelQueryExecutor.create(em, OrderEntity.class, SEVEN_KEYS).update(update);
            marked.addAll(markedIds(em));
        }));

        assertThat(expected).hasSizeGreaterThan(ROUND);
        assertThat(written[0]).isEqualTo(expected.size());
        assertThat(marked).containsExactlyInAnyOrderElementsOf(expected);
        // Rounds stop on a select returning fewer than 4 keys; each write takes one round's keys, root terms only.
        List<String> selects = keySelects(sql);
        assertThat(selects).hasSize(expected.size() / ROUND + 1);
        List<String> updates = writes(sql, "update");
        assertThat(sql.lastIndexOf(selects.get(selects.size() - 1))).isLessThan(sql.indexOf(updates.get(0)));
        assertThat(updates).hasSize((expected.size() + ROUND - 1) / ROUND).allSatisfy(statement -> assertThat(statement)
                .doesNotContain("exists").doesNotContain("customers"));
        assertThat(updates).extracting(BulkWriteTest::binds).first().isEqualTo(ROUND + 3L);
    }

    @TckTest
    void ac_wrt_07_key_first_where_keys_with_a_joined_where_writes_only_the_keys_the_read_returns(TckDatabase db) {
        List<Long> keys = new ArrayList<>(LongStream.rangeClosed(1, 60).boxed().toList());
        keys.addAll(LongStream.rangeClosed(1, 10).boxed().toList());
        List<Long> expected = readIds(db, f -> f.in(ID, keys).eq(CUSTOMER_COUNTRY, "VN"));
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED").whereKeys(keys)
                .where(f -> f.eq(CUSTOMER_COUNTRY, "VN")).build();
        var marked = new ArrayList<Long>();
        long[] written = new long[1];

        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> {
            written[0] = ModelQueryExecutor.create(em, OrderEntity.class, SEVEN_KEYS).update(update);
            marked.addAll(markedIds(em));
        }));

        assertThat(expected).isNotEmpty();
        assertThat(written[0]).isEqualTo(expected.size());
        assertThat(marked).containsExactlyInAnyOrderElementsOf(expected);
        // 60 distinct keys in runs of 4: one key select per run, one write per run that selected a key.
        List<String> selects = keySelects(sql);
        assertThat(selects).hasSize(15);
        List<String> updates = writes(sql, "update");
        assertThat(sql.lastIndexOf(selects.get(selects.size() - 1))).isLessThan(sql.indexOf(updates.get(0)));
        assertThat(updates).hasSizeLessThanOrEqualTo(15)
                .allSatisfy(statement -> assertThat(statement).doesNotContain("customers"));
    }

    @TckTest
    void r_wrt_17_a_key_select_repeating_a_key_of_the_round_before_throws_mq2205(TckDatabase db) {
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED")
                .where(f -> f.eq(CUSTOMER_COUNTRY, "VN")).build();
        List<Object> firstRound = new ArrayList<>();

        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            // Every key select after the first returns the first one's rows, as a cursor that did not survive being
            // bound would.
            EntityManager replaying = intercepting(em, rows -> {
                if (firstRound.isEmpty()) {
                    firstRound.addAll(rows);
                    return rows;
                }
                return firstRound;
            });
            assertThatThrownBy(() -> ModelQueryExecutor.create(replaying, OrderEntity.class, SEVEN_KEYS)
                    .update(update))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2205));
        });
        assertThat(firstRound).hasSize(ROUND);
    }

    // ---- AC-WRT-18 (where the database cannot read the target table in a sub-query, so a joined write is key-first)

    @TckTest
    void ac_wrt_18_a_row_that_stops_matching_on_a_root_column_after_the_key_select_is_not_written(TckDatabase db)
            throws SQLException {
        assumeKeyFirst(db);
        UnaryOperator<Filters<OrderPatch>> where = f -> f.eq(CUSTOMER_COUNTRY, "VN").eq(STATUS, "SHIPPED").lt(ID, 400L);
        List<Long> expected = readIds(db, where);
        long moved = expected.get(0);
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED").where(where).build();
        var marked = new ArrayList<Long>();
        long[] written = new long[1];
        List<Long> paid = new ArrayList<>();

        try {
            inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
                // Another transaction moves a selected row off the root term between the key select and the write.
                EntityManager racing = intercepting(em, rows -> {
                    setStatus(db, moved, "PAID");
                    return rows;
                });
                written[0] = orders(racing).update(update);
                marked.addAll(markedIds(em));
            });
            // Read afterwards: under MySQL's repeatable read the write's own transaction still sees its snapshot.
            inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> paid.addAll(em.createQuery(
                    "select o.id from OrderEntity o where o.status = 'PAID' and o.id = " + moved, Long.class)
                    .getResultList()));
        } finally {
            setStatus(db, moved, "SHIPPED");
        }

        assertThat(expected).hasSizeGreaterThan(1);
        assertThat(written[0]).isEqualTo(expected.size() - 1);
        assertThat(marked).containsExactlyInAnyOrderElementsOf(expected.subList(1, expected.size()));
        assertThat(paid).containsExactly(moved);
    }

    @TckTest
    void ac_wrt_18_with_lock_keys_a_concurrent_change_to_a_selected_row_waits_for_the_write(TckDatabase db)
            throws Exception {
        assumeKeyFirst(db);
        UnaryOperator<Filters<OrderPatch>> where = f -> f.eq(CUSTOMER_COUNTRY, "VN").lt(ID, 400L);
        List<Long> expected = readIds(db, where);
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED").where(where)
                .chunked(ChunkOptions.defaultSize().lockKeys()).build();
        long[] written = new long[1];
        boolean[] waited = new boolean[1];
        List<CompletableFuture<Void>> change = new ArrayList<>();

        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            EntityManager locking = intercepting(em, rows -> {
                change.add(CompletableFuture.runAsync(() -> touchTotal(db, expected.get(0))));
                try {
                    change.get(0).get(500, TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    waited[0] = true;
                } catch (InterruptedException | ExecutionException e) {
                    throw new IllegalStateException(e);
                }
                return rows;
            });
            written[0] = orders(locking).update(update);
        });

        assertThat(waited[0]).as("the concurrent change waited for the write's transaction").isTrue();
        change.get(0).get(30, TimeUnit.SECONDS);
        assertThat(written[0]).isEqualTo(expected.size());
    }

    // ---- AC-WRT-08

    @TckTest
    void ac_wrt_08_all_writes_every_row_and_a_where_whose_every_filter_was_skipped_throws_mq1601(TckDatabase db) {
        assertThatThrownBy(() -> UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED")
                        .where(f -> f.eq(STATUS, Optional.empty())).build())
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1601));
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED").all().build();
        var marked = new ArrayList<Long>();
        long[] counts = new long[2];

        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> {
            counts[0] = em.createQuery("select count(o) from OrderEntity o", Long.class).getSingleResult();
            counts[1] = orders(em).update(update);
            marked.addAll(markedIds(em));
        }));

        assertThat(counts[0]).isPositive();
        assertThat(counts[1]).isEqualTo(counts[0]);
        assertThat(marked).hasSize((int) counts[0]);
        assertThat(writes(sql, "update")).singleElement().asString().doesNotContain(" where ");
    }

    // ---- AC-WRT-09

    @TckTest
    void ac_wrt_09_converters_apply_to_assigned_values_and_a_to_one_set_by_id_loads_no_row(TckDatabase db) {
        var update = UPDATE.primaryKey(PrimaryKey.of(ID))
                .set(STATUS_CODE, OrderStatus.SHIPPED)
                .set(CUSTOMER_REF, "#42")
                .whereKey(10L)
                .build();
        var rows = new ArrayList<StoredOrder>();

        List<String> sql = SqlSnapshots.assertMatches(db, "wrt-09-converter-and-reference", ds ->
                inRolledBackTransaction(ds, em -> {
                    orders(em).update(update);
                    rows.add(stored(em, 10L));
                }));

        assertThat(rows.get(0).status()).isEqualTo("SHIPPED");
        assertThat(rows.get(0).customerId()).isEqualTo(42L);
        assertThat(sql).noneMatch(statement -> statement.contains("from customers"));
    }

    // ---- AC-WRT-11

    @TckTest
    void ac_wrt_11_updates_increment_the_version_keep_version_does_not_and_a_mismatch_throws(TckDatabase db) {
        var versions = new ArrayList<Integer>();
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            ModelQueryExecutor<OrderEntity> orders = orders(em);
            // Every row a where matches is incremented: order ids 4, 8, ... below 100 are the NEW ones.
            long written = orders.update(UPDATE.primaryKey(PrimaryKey.of(ID)).set(TOTAL, BigDecimal.TEN)
                    .where(f -> f.eq(STATUS, "NEW").lt(ID, 100L)).build());
            assertThat(written).isEqualTo(24);
            assertThat(em.createQuery("select distinct o.version from OrderEntity o where o.status = 'NEW'"
                    + " and o.id < 100", Integer.class).getResultList()).containsExactly(1);
            versions.add(stored(em, 20L).version());
            orders.update(UPDATE.primaryKey(PrimaryKey.of(ID)).set(TOTAL, BigDecimal.ONE).whereKey(20L)
                    .keepVersion().build());
            versions.add(stored(em, 20L).version());
            var expectOne = UPDATE.primaryKey(PrimaryKey.of(ID)).set(TOTAL, BigDecimal.ZERO).whereKey(20L)
                    .expectVersion(1).build();
            orders.update(expectOne);
            versions.add(stored(em, 20L).version());
            assertThatThrownBy(() -> orders.update(expectOne)).isInstanceOf(OptimisticLockException.class);
        });

        assertThat(versions).containsExactly(1, 1, 2);
    }

    @TckTest
    void ac_wrt_11_expect_version_on_a_root_with_no_version_or_of_another_type_throws_mq1606_before_any_statement(
            TckDatabase db) {
        var unversioned = ModelUpdate.builder(CUSTOMERS).primaryKey(PrimaryKey.of(CUSTOMER_ID)).set(NAME, "x")
                .whereKey(1L).expectVersion(0).build();
        var wrongType = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "x").whereKey(1L).expectVersion(0L).build();

        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> {
            assertThatThrownBy(() -> customers(em).update(unversioned))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1606));
            assertThatThrownBy(() -> orders(em).update(wrongType))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1606));
        }));

        assertThat(sql).isEmpty();
    }

    // ---- AC-WRT-10 (a commitEachChunk() write outside a transaction is M6.5's)

    @TckTest
    void ac_wrt_10_pending_changes_are_flushed_first_and_the_persistence_context_is_cleared_by_default(
            TckDatabase db) {
        var update = ModelUpdate.builder(CUSTOMERS).primaryKey(PrimaryKey.of(CUSTOMER_ID)).set(EMAIL, "new@test")
                .whereKey(7L).build();
        var stored = new ArrayList<Object[]>();
        boolean[] managed = new boolean[1];

        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> {
            // Nothing flushes the pending rename but the write itself.
            em.setFlushMode(FlushModeType.COMMIT);
            CustomerEntity customer = em.find(CustomerEntity.class, 7L);
            customer.rename("Flushed");
            customers(em).update(update);
            managed[0] = em.contains(customer);
            stored.add(em.createQuery("select c.name, c.email from CustomerEntity c where c.id = 7", Object[].class)
                    .getSingleResult());
        }));

        List<String> updates = writes(sql, "update");
        assertThat(updates).hasSize(2);
        assertThat(updates.get(0)).contains("name=?");
        assertThat(updates.get(1)).contains("email=?").doesNotContain("name=?");
        assertThat(managed[0]).isFalse();
        assertThat(stored.get(0)).containsExactly("Flushed", "new@test");
    }

    @TckTest
    void ac_wrt_10_keep_leaves_the_persistence_context_and_a_write_own_mode_wins_over_the_configured_one(
            TckDatabase db) {
        ModelUpdate.Options<CustomerEntity, Long, CustomerPatch> rename = ModelUpdate.builder(CUSTOMERS)
                .primaryKey(PrimaryKey.of(CUSTOMER_ID)).set(EMAIL, "kept@test").whereKey(7L);
        ModelQueryConfig keep = ModelQueryConfig.defaults().persistenceContextMode(PersistenceContextMode.KEEP);
        var managed = new ArrayList<Boolean>();

        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            CustomerEntity customer = em.find(CustomerEntity.class, 7L);
            ModelQueryExecutor.create(em, CustomerEntity.class, keep).update(rename.build());
            managed.add(em.contains(customer));
            ModelQueryExecutor.create(em, CustomerEntity.class, keep)
                    .update(rename.persistenceContext(PersistenceContextMode.CLEAR).build());
            managed.add(em.contains(customer));
            customer = em.find(CustomerEntity.class, 7L);
            customers(em).update(rename.persistenceContext(PersistenceContextMode.KEEP).build());
            managed.add(em.contains(customer));
        });

        assertThat(managed).containsExactly(true, false, true);
    }

    @TckTest
    void ac_wrt_10_the_root_is_evicted_from_the_second_level_cache_after_a_write_and_after_a_failed_one(
            TckDatabase db) {
        var update = ModelUpdate.builder(CUSTOMERS).primaryKey(PrimaryKey.of(CUSTOMER_ID)).set(NAME, "x")
                .whereKey(7L).build();
        // Customer 1 has orders, whose foreign key refuses the delete.
        var delete = ModelDelete.builder(CUSTOMERS).primaryKey(PrimaryKey.of(CUSTOMER_ID)).whereKey(1L).build();
        var evicted = new ArrayList<Object>();

        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            EntityManager recording = recordingEvictions(em, evicted);
            customers(recording).update(update);
            assertThat(evicted).containsExactly(CustomerEntity.class);
            assertThatThrownBy(() -> customers(recording).delete(delete))
                    .isInstanceOf(ConstraintViolationException.class);
        });

        assertThat(evicted).containsExactly(CustomerEntity.class, CustomerEntity.class);
    }

    // ---- AC-WRT-13

    @TckTest
    void ac_wrt_13_a_write_with_no_transaction_throws_mq2501_before_any_statement(TckDatabase db) {
        var update = ModelUpdate.builder(CUSTOMERS).primaryKey(PrimaryKey.of(CUSTOMER_ID)).set(NAME, "x")
                .whereKey(7L).build();
        var delete = ModelDelete.builder(CUSTOMERS).primaryKey(PrimaryKey.of(CUSTOMER_ID)).whereKey(7L).build();

        List<String> sql = SqlSnapshots.capture(db, ds -> {
            try (SessionFactory factory = JoinTestSupport.sessionFactory(ds)) {
                factory.inSession(em -> {
                    assertThatThrownBy(() -> customers(em).update(update))
                            .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ2501))
                            .hasMessageContaining("bulk update");
                    assertThatThrownBy(() -> customers(em).delete(delete))
                            .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ2501))
                            .hasMessageContaining("bulk delete");
                });
            }
        });

        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_wrt_13_a_delete_blocked_by_a_foreign_key_surfaces_the_provider_constraint_exception(TckDatabase db) {
        var delete = ModelDelete.builder(CUSTOMERS).primaryKey(PrimaryKey.of(CUSTOMER_ID)).whereKey(1L).build();
        boolean[] managed = new boolean[1];

        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            CustomerEntity customer = em.find(CustomerEntity.class, 2L);
            assertThatThrownBy(() -> customers(em).delete(delete))
                    .isInstanceOf(ConstraintViolationException.class);
            // The persistence context is cleared even so (D-62).
            managed[0] = em.contains(customer);
        });

        assertThat(managed[0]).isFalse();
    }

    // ---- AC-WRT-19

    @TckTest
    void ac_wrt_19_set_expression_reading_a_column_a_plain_assignment_writes_reads_the_old_value(TckDatabase db) {
        // Declared after the plain assignment, rendered before it: MySQL evaluates SET left to right.
        var update = ModelUpdate.builder(CUSTOMERS).primaryKey(PrimaryKey.of(CUSTOMER_ID))
                .set(NAME, "Renamed")
                .setExpression(EMAIL, (email, cb) -> cb.concat(email.getParentPath().<String>get("name"), "@old.test"))
                .whereKey(7L)
                .build();
        var stored = new ArrayList<Object[]>();

        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            customers(em).update(update);
            stored.add(em.createQuery("select c.name, c.email from CustomerEntity c where c.id = 7", Object[].class)
                    .getSingleResult());
        });

        assertThat(stored.get(0)).containsExactly("Renamed", "Customer 0007@old.test");
    }

    // ---- AC-WRT-41

    @TckTest
    void ac_wrt_41_set_expression_increments_an_integer_column_on_exactly_the_filtered_rows(TckDatabase db) {
        var update = ModelUpdate.builder(ITEM_ROWS)
                .primaryKey(PrimaryKey.of(ITEM_ROW_ID))
                .setExpression(ITEM_ROW_QUANTITY, (quantity, cb) -> cb.sum(quantity, 1))
                .where(f -> f.lte(ITEM_ROW_ID, 10L))
                .build();
        var stored = new LinkedHashMap<Long, Integer>();
        long[] written = new long[1];

        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            written[0] = ModelQueryExecutor.create(em, OrderItemEntity.class, ModelQueryConfig.defaults())
                    .update(update);
            em.createQuery("select i.id, i.quantity from OrderItemEntity i where i.id <= 20 order by i.id",
                            Object[].class).getResultList()
                    .forEach(row -> stored.put((Long) row[0], (Integer) row[1]));
        });

        assertThat(written[0]).isEqualTo(10);
        for (long id = 1; id <= 20; id++) {
            // The seed's quantity is a pure function of the row number: i % 9 + 1.
            int seeded = (int) (id % 9 + 1);
            assertThat(stored.get(id)).as("quantity of item %s", id).isEqualTo(id <= 10 ? seeded + 1 : seeded);
        }
    }

    // ---- AC-WRT-42, AC-WRT-43, AC-WRT-44

    /**
     * R-WRT-50 on Tier 1 (vendor/41 §7, AC-WRT-42, AC-WRT-43, AC-WRT-44): a returning update hands back exactly the
     * written row's post-update values, a returning delete exactly its pre-delete values, and a returning insert
     * exactly the rows it inserted — for an upsert, the rows it inserted or updated, not the ones it skipped — as one
     * statement per write, whose SQL the snapshot holds. A database whose profile declares no returning shape, MySQL
     * among them, refuses every one with {@code MQ4011} before any statement (AC-VND-14). Both Hibernate lines render
     * the same SQL, so no {@code hibernate7/returning.sql} variant exists.
     */
    @TckTest
    void ac_wrt_42_43_44_update_delete_and_insert_returning_return_the_written_rows_as_one_statement_each(
            TckDatabase db) {
        Map<Long, ItemRow> seeded = stored(db, List.of(3L, 5L));
        boolean returnsRows = returningShape(db) != null;
        var rows = new ArrayList<ItemRow>();
        var inserted = new ArrayList<CounterRow>();
        var counters = new ArrayList<CounterValue>();
        var refusals = new ArrayList<Throwable>();
        var update = ModelUpdate.builder(ITEM_ROWS).primaryKey(PrimaryKey.of(ITEM_ROW_ID))
                .set(ITEM_ROW_QUANTITY, 42).where(f -> f.eq(ITEM_ROW_ID, 3L)).build();
        var delete = ModelDelete.builder(ITEM_ROWS).primaryKey(PrimaryKey.of(ITEM_ROW_ID))
                .where(f -> f.eq(ITEM_ROW_ID, 5L)).build();
        var plain = ValuesInsert.builder(COUNTER_COLUMNS, Long.class, List.of(new CounterRow(1L, 10L))).build();
        var upsert = ValuesInsert.builder(COUNTER_COLUMNS, Long.class, List.of(new CounterRow(2L, 1L)))
                .onConflict(COUNTER_ID).doUpdate(u -> u.setExpression(COUNTER_NEXT,
                        (stored, incoming, cb) -> cb.sum(stored, 1L))).anyUniqueKey().build();

        List<String> sql = SqlSnapshots.assertMatches(db, "returning", ds -> inRolledBackTransaction(ds, em -> {
            ModelQueryExecutor<OrderItemEntity> executor =
                    ModelQueryExecutor.create(em, OrderItemEntity.class, ModelQueryConfig.defaults());
            ModelQueryExecutor<CounterRowEntity> counter =
                    ModelQueryExecutor.create(em, CounterRowEntity.class, ModelQueryConfig.defaults());
            var returning = ITEM_ROW_RETURNING.build();
            if (!returnsRows) {
                refusals.add(catchThrowable(() -> executor.updateReturning(update, returning)));
                refusals.add(catchThrowable(() -> executor.deleteReturning(delete, returning)));
                refusals.add(catchThrowable(() -> counter.insertReturning(plain, COUNTER_RETURNING.build())));
                refusals.add(catchThrowable(() -> counter.insertReturning(upsert, COUNTER_VALUE_RETURNING.build())));
                return;
            }
            rows.addAll(executor.updateReturning(update, returning));
            rows.addAll(executor.deleteReturning(delete, returning));
            inserted.addAll(counter.insertReturning(plain, COUNTER_RETURNING.build()));
            counters.addAll(counter.insertReturning(upsert, COUNTER_VALUE_RETURNING.build()));
            counters.addAll(counter.insertReturning(upsert, COUNTER_VALUE_RETURNING.build()));
        }));

        if (!returnsRows) {
            assertThat(sql).isEmpty();
            assertThat(refusals).hasSize(4).allSatisfy(refusal -> assertThat(refusal)
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011)));
            return;
        }
        assertThat(seeded.get(3L).quantity()).as("the seeded quantity, before the update").isNotEqualTo(42);
        assertThat(seeded.values()).as("each seeded item has an order").allSatisfy(row ->
                assertThat(row.orderId()).isNotNull());
        assertThat(rows).containsExactly(new ItemRow(3L, 42, seeded.get(3L).orderId()), seeded.get(5L));
        assertThat(inserted).as("the value the plain insert wrote").containsExactly(new CounterRow(1L, 10L));
        assertThat(counters).as("the counter's first insert, then its stored value plus one").containsExactly(
                new CounterValue(1L), new CounterValue(2L));
    }

    /**
     * A returning insert of several rows hands back one row per inserted row, each with the values it wrote, in one
     * statement and per statement of a chunked insert (R-WRT-50, R-WRT-51).
     */
    @TckTest
    void ac_wrt_43_a_returning_insert_hands_back_every_inserted_row_with_the_values_it_wrote(TckDatabase db) {
        Assumptions.assumeTrue(returningShape(db) != null, "the database returns no rows of a write (MQ4011)");
        var rows = List.of(new CounterRow(1L, 10L), new CounterRow(2L, 11L), new CounterRow(3L, 12L));
        var written = new ArrayList<CounterRow>();
        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> written.addAll(
                ModelQueryExecutor.create(em, CounterRowEntity.class, ModelQueryConfig.defaults())
                        .insertReturning(ValuesInsert.builder(COUNTER_COLUMNS, Long.class, rows)
                                .chunked(ChunkOptions.size(2)).build(), COUNTER_RETURNING.build()))));

        assertThat(written).as("every inserted row, as it was written").containsExactlyInAnyOrderElementsOf(rows);
        assertThat(sql.stream().filter(statement -> statement.contains("counter_rows"))).as("one insert per chunk")
                .hasSize(2);
    }

    /**
     * A conflict update's {@code setExpression} recomputes a column from the stored row and the incoming row
     * (R-WRT-51), so the same insert twice returns the value it inserted and then the stored value plus one, the
     * updated row rather than a skip.
     */
    @TckTest
    void ac_wrt_44_a_conflict_set_expression_increments_the_stored_row_and_the_upsert_returns_the_new_value(
            TckDatabase db) {
        Assumptions.assumeTrue(returningShape(db) != null, "the database returns no rows of a write (MQ4011)");
        var insert = ValuesInsert.builder(COUNTER_COLUMNS, Long.class, List.of(new CounterRow(1L, 1L)))
                .onConflict(COUNTER_ID).doUpdate(u -> u.setExpression(COUNTER_NEXT,
                        (stored, incoming, cb) -> cb.sum(stored, 1L))).anyUniqueKey().build();
        var counters = new ArrayList<CounterValue>();
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            ModelQueryExecutor<CounterRowEntity> counter =
                    ModelQueryExecutor.create(em, CounterRowEntity.class, ModelQueryConfig.defaults());
            counters.addAll(counter.insertReturning(insert, COUNTER_VALUE_RETURNING.build()));
            counters.addAll(counter.insertReturning(insert, COUNTER_VALUE_RETURNING.build()));
        });

        assertThat(counters).as("the inserted value, then the stored value plus one").containsExactly(
                new CounterValue(1L), new CounterValue(2L));
    }

    /**
     * An upsert returns the rows it inserted and the rows it updated, never one its conflict clause left alone: a row
     * whose stored row the {@code where} filters out, or one {@code doNothing()} skips where the provider renders it
     * (R-WRT-50, AC-WRT-43). Hibernate 6.6 refuses a {@code MERGE} vendor's {@code doNothing()} (D-116), so there only
     * the filtered case runs.
     */
    @TckTest
    void ac_wrt_43_an_upsert_returns_the_inserted_and_updated_rows_and_none_it_left_alone(TckDatabase db) {
        Assumptions.assumeTrue(returningShape(db) != null, "the database returns no rows of a write (MQ4011)");
        var seed = ValuesInsert.builder(COUNTER_COLUMNS, Long.class,
                List.of(new CounterRow(1L, 10L), new CounterRow(2L, 20L))).build();
        var filtered = ValuesInsert.builder(COUNTER_COLUMNS, Long.class,
                List.of(new CounterRow(1L, 11L), new CounterRow(2L, 21L), new CounterRow(3L, 30L)))
                .onConflict(COUNTER_ID).doUpdate(u -> u.setFromRow(COUNTER_NEXT).where(f -> f.eq(COUNTER_ID, 1L)))
                .anyUniqueKey().build();
        var skipping = ValuesInsert.builder(COUNTER_COLUMNS, Long.class,
                List.of(new CounterRow(1L, 99L), new CounterRow(4L, 40L))).onConflict(COUNTER_ID).doNothing()
                .anyUniqueKey().build();
        var updated = new ArrayList<CounterRow>();
        var skipped = new ArrayList<CounterRow>();
        var stored = new ArrayList<Long>();
        boolean[] skips = new boolean[1];
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            ModelQueryExecutor<CounterRowEntity> counter =
                    ModelQueryExecutor.create(em, CounterRowEntity.class, ModelQueryConfig.defaults());
            counter.insert(seed);
            updated.addAll(counter.insertReturning(filtered, COUNTER_RETURNING.build()));
            skips[0] = new HibernateProviderSupport().inserts().orElseThrow()
                    .doNothingRendered(em.getEntityManagerFactory());
            if (skips[0]) {
                skipped.addAll(counter.insertReturning(skipping, COUNTER_RETURNING.build()));
            }
            em.clear();
            stored.addAll(em.createQuery("select c.nextValue from CounterRowEntity c order by c.id", Long.class)
                    .getResultList());
        });

        assertThat(updated).as("row 1 updated and row 3 inserted; row 2 filtered out by the where")
                .containsExactlyInAnyOrder(new CounterRow(1L, 11L), new CounterRow(3L, 30L));
        if (skips[0]) {
            assertThat(skipped).as("row 4 inserted; row 1 skipped").containsExactly(new CounterRow(4L, 40L));
            assertThat(stored).containsExactly(11L, 20L, 30L, 40L);
        } else {
            assertThat(stored).containsExactly(11L, 20L, 30L);
        }
    }

    /**
     * An insert-select returns one row per row it copied, each with the values it wrote, whether it runs as one
     * statement or as a chunked one whose chunks' rows are concatenated (R-WRT-50, R-WRT-17).
     */
    @TckTest
    void ac_wrt_43_a_returning_insert_select_hands_back_every_copied_row_unchunked_or_chunked(TckDatabase db) {
        Assumptions.assumeTrue(returningShape(db) != null, "the database returns no rows of a write (MQ4011)");
        // The copied id is the model's column and the value a constant, so each copied row writes both
        var columns = InsertColumns.<CounterRow, CounterRowEntity>of(COUNTERS).addKey(COUNTER_ID, CounterRow::id);
        var whole = ModelInsert.select(columns, ITEM_ROWS).map(COUNTER_ID, ITEM_ROW_ID)
                .set(COUNTER_NEXT, 7L).where(f -> f.in(ITEM_ROW_ID, List.of(3L, 5L))).build();
        var chunked = ModelInsert.select(columns, ITEM_ROWS).map(COUNTER_ID, ITEM_ROW_ID)
                .set(COUNTER_NEXT, 7L).where(f -> f.in(ITEM_ROW_ID, List.of(3L, 5L)))
                .chunked(ChunkOptions.size(1)).build();
        var once = new ArrayList<CounterRow>();
        var inChunks = new ArrayList<CounterRow>();
        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> once.addAll(
                ModelQueryExecutor.create(em, CounterRowEntity.class, ModelQueryConfig.defaults())
                        .insertReturning(whole, COUNTER_RETURNING.build()))));
        List<String> chunkSql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> inChunks.addAll(
                ModelQueryExecutor.create(em, CounterRowEntity.class, ModelQueryConfig.defaults())
                        .insertReturning(chunked, COUNTER_RETURNING.build()))));

        var copied = List.of(new CounterRow(3L, 7L), new CounterRow(5L, 7L));
        assertThat(once).as("every copied row, as it was written").containsExactlyInAnyOrderElementsOf(copied);
        assertThat(sql.stream().filter(statement -> statement.contains("insert into counter_rows")))
                .as("one statement").hasSize(1);
        assertThat(inChunks).as("each chunk's rows, once").containsExactlyInAnyOrderElementsOf(copied);
        assertThat(chunkSql.stream().filter(statement -> statement.contains("insert into counter_rows")))
                .as("one insert per chunk").hasSize(2);
    }

    /**
     * A chunked returning update runs one statement per chunk of keys and hands back every changed row exactly once,
     * the chunks' rows concatenated, with its post-update values (R-WRT-50, R-WRT-17).
     */
    @TckTest
    void ac_wrt_42_a_chunked_returning_update_returns_every_changed_row_once(TckDatabase db) {
        Assumptions.assumeTrue(returningShape(db) != null, "the database returns no rows of a write (MQ4011)");
        List<Long> ids = List.of(10L, 11L, 12L, 13L, 14L);
        Map<Long, ItemRow> seeded = stored(db, ids);
        assertThat(seeded).as("the seeded items").hasSize(ids.size());
        var update = ModelUpdate.builder(ITEM_ROWS).primaryKey(PrimaryKey.of(ITEM_ROW_ID)).set(ITEM_ROW_QUANTITY, 77)
                .where(f -> f.gte(ITEM_ROW_ID, 10L).lte(ITEM_ROW_ID, 14L)).chunked(ChunkOptions.size(2)).build();
        var rows = new ArrayList<ItemRow>();
        var writes = new ArrayList<String>();
        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> rows.addAll(
                ModelQueryExecutor.create(em, OrderItemEntity.class, ModelQueryConfig.defaults())
                        .updateReturning(update, ITEM_ROW_RETURNING.build()))));
        sql.stream().filter(statement -> statement.contains("update order_items")).forEach(writes::add);

        assertThat(writes).as("one returning update per chunk of two keys").hasSize(3);
        assertThat(rows).as("every changed row once, post-update").containsExactlyInAnyOrderElementsOf(
                ids.stream().map(id -> new ItemRow(id, 77, seeded.get(id).orderId())).toList());
    }

    /**
     * A returning update increments the version as a plain one does and returns the incremented value, and an
     * {@code expectVersion} that no longer matches still throws {@code OptimisticLockException} with no row
     * (R-WRT-50, R-WRT-16).
     */
    @TckTest
    void ac_wrt_42_a_returning_update_returns_the_incremented_version_and_a_stale_expect_version_throws(
            TckDatabase db) {
        Assumptions.assumeTrue(returningShape(db) != null, "the database returns no rows of a write (MQ4011)");
        var returning = ModelQuery.builder(ORDERS,
                        row -> new OrderVersion(row.get(VERSIONED_ID), row.get(VERSIONED_VERSION)))
                .select(SelectSet.of(VERSIONED_ID, VERSIONED_VERSION)).primaryKey(PrimaryKey.of(VERSIONED_ID)).build();
        var rows = new ArrayList<OrderVersion>();
        int[] seeded = new int[1];
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            seeded[0] = stored(em, 5L).version();
            var expecting = UPDATE.primaryKey(PrimaryKey.of(ID)).set(TOTAL, BigDecimal.ONE).whereKey(5L)
                    .expectVersion(seeded[0]).build();
            ModelQueryExecutor<OrderEntity> orders = orders(em);
            rows.addAll(orders.updateReturning(expecting, returning));
            assertThatThrownBy(() -> orders.updateReturning(expecting, returning)).as("now stale")
                    .isInstanceOf(OptimisticLockException.class);
        });

        assertThat(rows).containsExactly(new OrderVersion(5L, seeded[0] + 1));
    }

    /**
     * The stored id, quantity and order id of the order items {@code ids}: what a returning write's rows are compared
     * against (AC-WRT-42).
     */
    private static Map<Long, ItemRow> stored(TckDatabase db, List<Long> ids) {
        Map<Long, ItemRow> rows = new LinkedHashMap<>();
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> em.createQuery(
                "select i.id, i.quantity, i.order.id from OrderItemEntity i where i.id in :ids order by i.id",
                Object[].class).setParameter("ids", ids).getResultList().forEach(row -> rows.put((Long) row[0],
                        new ItemRow((Long) row[0], (Integer) row[1], (Long) row[2]))));
        return rows;
    }

    @TckTest
    void ac_wrt_51_a_write_binds_no_value_of_a_branch_its_or_that_holds_for_every_row_dropped(TckDatabase db) {
        FilterOperator<Long, Long> same = FilterOperator.of("same", (ctx, left, right) -> ctx.cb().equal(left, right));
        // The second branch holds for every row, so the whole or is left out after the first one bound its value.
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED").where(f -> f.lte(ID, 5L)
                .or(g -> g.op(same, ID, 2L), g -> g.notIn(STATUS, List.of()))).build();
        var delete = ModelDelete.builder(ITEMS).primaryKey(PrimaryKey.of(ITEM_ID)).where(f -> f.lte(ITEM_ID, 3L)
                .or(g -> g.op(same, ITEM_ID, 2L), g -> g.notIn(ITEM_ID, List.of()))).build();
        long[] written = new long[2];
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
            written[0] = orders(em).update(update);
            written[1] = ModelQueryExecutor.create(em, OrderItemEntity.class, ModelQueryConfig.defaults())
                    .delete(delete);
        });
        assertThat(written).containsExactly(5, 3);

        // Key first, the key select leaves the branch out too.
        UnaryOperator<Filters<OrderPatch>> joined = f -> f.lte(ID, 50L).eq(CUSTOMER_COUNTRY, "VN")
                .or(g -> g.op(same, ID, 2L), g -> g.notIn(STATUS, List.of()));
        var keyFirst = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED").where(joined).build();
        long expected = readIds(db, joined).size();
        assertThat(expected).isPositive();
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> assertThat(
                ModelQueryExecutor.create(em, OrderEntity.class, SEVEN_KEYS).update(keyFirst)).isEqualTo(expected));

        // Under inline value handling an eq value is a parameter of the statement too.
        var inlineUpdate = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED").where(f -> f.lte(ID, 5L)
                .or(g -> g.eq(ID, 2L), g -> g.notIn(STATUS, List.of()))).build();
        var inlineDelete = ModelDelete.builder(ITEMS).primaryKey(PrimaryKey.of(ITEM_ID)).where(f -> f.lte(ITEM_ID, 3L)
                .or(g -> g.eq(ITEM_ID, 2L), g -> g.notIn(ITEM_ID, List.of()))).build();
        try (InlineValueHandling inline = InlineValueHandling.open(db);
                EntityManager em = inline.factory().createEntityManager()) {
            em.getTransaction().begin();
            try {
                assertThat(orders(em).update(inlineUpdate)).isEqualTo(5);
                assertThat(ModelQueryExecutor.create(em, OrderItemEntity.class, ModelQueryConfig.defaults())
                        .delete(inlineDelete)).isEqualTo(3);
                assertThat(em.getTransaction().getRollbackOnly()).isFalse();
            } finally {
                em.getTransaction().rollback();
            }
        }
    }

    // ---- support

    private static ModelQueryExecutor<OrderEntity> orders(EntityManager em) {
        return ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults());
    }

    private static ModelQueryExecutor<CustomerEntity> customers(EntityManager em) {
        return ModelQueryExecutor.create(em, CustomerEntity.class, ModelQueryConfig.defaults());
    }

    /**
     * Updates the orders {@code where} chooses to {@code MARKED} in a rolled-back transaction under {@code config},
     * asserting the statements against snapshot {@code name} and the orders marked against the ones the matching read
     * returns (AC-WRT-07); returns the statements.
     */
    private static List<String> assertWritesTheRowsTheReadReturns(TckDatabase db, String name, ModelQueryConfig config,
            UnaryOperator<Filters<OrderPatch>> where) {
        List<Long> expected = readIds(db, where);
        var update = UPDATE.primaryKey(PrimaryKey.of(ID)).set(STATUS, "MARKED").where(where).build();
        var marked = new ArrayList<Long>();
        long[] written = new long[1];

        List<String> sql = SqlSnapshots.assertMatches(db, name, ds -> inRolledBackTransaction(ds, em -> {
            written[0] = ModelQueryExecutor.create(em, OrderEntity.class, config).update(update);
            marked.addAll(markedIds(em));
        }));

        assertThat(expected).isNotEmpty();
        assertThat(written[0]).isEqualTo(expected.size());
        assertThat(marked).containsExactlyInAnyOrderElementsOf(expected);
        return sql;
    }

    /** The ids of the orders {@code where} chooses, as the read path returns them. */
    static List<Long> readIds(TckDatabase db, UnaryOperator<Filters<OrderPatch>> where) {
        var read = ModelQuery.builder(ORDERS, row -> new OrderPatch(row.get(ID)))
                .select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID)).where(where).build();
        var ids = new ArrayList<Long>();
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em ->
                orders(em).list(read, Limit.unlimited()).forEach(order -> ids.add(order.id())));
        return ids;
    }

    static List<Long> markedIds(EntityManager em) {
        return em.createQuery("select o.id from OrderEntity o where o.status = 'MARKED'", Long.class).getResultList();
    }

    /** The key selects of {@code sql}: its selects that join, as a key select over a joined tree does. */
    private static List<String> keySelects(List<String> sql) {
        return sql.stream().filter(statement -> statement.startsWith("select") && statement.contains(" join "))
                .toList();
    }

    /** Skips the calling test where the database can read a write's target table in a sub-query (R-VND-11). */
    private static void assumeKeyFirst(TckDatabase db) {
        Assumptions.assumeFalse(targetTableInSubquery(db), "key-first runs where a write cannot read its own table");
    }

    /** The shape {@code db}'s profile writes an update by, {@code null} where it declares none (R-VND-17). */
    private static ReturningShape returningShape(TckDatabase db) {
        try (SessionFactory sf = JoinTestSupport.sessionFactory(db)) {
            return VendorResolver.resolve(sf, Optional.empty(), MysqlStreamingMode.ROW_BY_ROW).profile()
                    .returning(WriteStatement.UPDATE).orElse(null);
        }
    }

    /** Whether {@code db}'s profile lets a write read its own table in a sub-query (R-VND-11). */
    private static boolean targetTableInSubquery(TckDatabase db) {
        try (SessionFactory sf = JoinTestSupport.sessionFactory(db)) {
            return VendorResolver.resolve(sf, Optional.empty(), MysqlStreamingMode.ROW_BY_ROW).profile()
                    .targetTableInSubquery();
        }
    }

    /** Commits {@code status} for order {@code id} on a connection of its own. */
    private static void setStatus(TckDatabase db, long id, String status) {
        execute(db, "update orders set status = '" + status + "' where id = " + id);
    }

    /** Writes order {@code id}'s total unchanged on a connection of its own, which waits for any lock on the row. */
    private static void touchTotal(TckDatabase db, long id) {
        execute(db, "update orders set total = total where id = " + id);
    }

    static void execute(TckDatabase db, String sql) {
        try (Connection c = db.getConnection(); Statement statement = c.createStatement()) {
            statement.executeUpdate(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
    }

    /**
     * {@code em}, whose Criteria queries return their rows through {@code onRows}, so a test can act between a key
     * select and the write, or change what the select returned.
     */
    @SuppressWarnings("unchecked")
    private static EntityManager intercepting(EntityManager em, UnaryOperator<List<Object>> onRows) {
        return proxy(EntityManager.class, (method, args) -> {
            Object result = method.invoke(em, args);
            if (!method.getName().equals("createQuery") || !(args[0] instanceof CriteriaQuery<?>)) {
                return result;
            }
            TypedQuery<Object> query = (TypedQuery<Object>) result;
            return proxy(TypedQuery.class, (queryMethod, queryArgs) -> queryMethod.getName().equals("getResultList")
                    ? onRows.apply(query.getResultList())
                    : queryMethod.invoke(query, queryArgs));
        });
    }

    /** Every order's version, by id. */
    static Map<Long, Integer> versions(EntityManager em) {
        var versions = new LinkedHashMap<Long, Integer>();
        em.createQuery("select o.id, o.version from OrderEntity o", Object[].class).getResultList()
                .forEach(row -> versions.put((Long) row[0], (Integer) row[1]));
        return versions;
    }

    /** The statements of {@code sql} that start with {@code verb}. */
    static List<String> writes(List<String> sql, String verb) {
        return sql.stream().filter(statement -> statement.startsWith(verb)).toList();
    }

    /** The bind parameters of {@code statement}. */
    static long binds(String statement) {
        return statement.chars().filter(c -> c == '?').count();
    }

    /** {@code em}, whose factory's second-level cache records each entity type evicted into {@code evicted}. */
    static EntityManager recordingEvictions(EntityManager em, List<Object> evicted) {
        EntityManagerFactory factory = em.getEntityManagerFactory();
        Cache cache = factory.getCache();
        Cache recordingCache = proxy(Cache.class, (method, args) -> {
            if (method.getName().equals("evict") && args.length == 1) {
                evicted.add(args[0]);
            }
            return method.invoke(cache, args);
        });
        EntityManagerFactory recordingFactory = proxy(EntityManagerFactory.class, (method, args) ->
                method.getName().equals("getCache") ? recordingCache : method.invoke(factory, args));
        return proxy(EntityManager.class, (method, args) ->
                method.getName().equals("getEntityManagerFactory") ? recordingFactory : method.invoke(em, args));
    }

    /** A call on a {@link #proxy}. */
    private interface Call {
        Object invoke(Method method, Object[] args) throws ReflectiveOperationException;
    }

    /** A {@code type} whose every call goes to {@code call}, rethrowing what the target threw. */
    private static <T> T proxy(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) -> {
            try {
                return call.invoke(method, args == null ? new Object[0] : args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }));
    }

    private static StoredOrder stored(EntityManager em, long id) {
        Object[] row = em.createQuery("select o.status, o.total, o.customer.id, o.referrerId, o.version"
                + " from OrderEntity o where o.id = :id", Object[].class).setParameter("id", id).getSingleResult();
        return new StoredOrder((String) row[0], (BigDecimal) row[1], (Long) row[2], (Long) row[3], (Integer) row[4]);
    }

    /** Runs {@code work} in a transaction over {@code ds} and rolls it back, so the fixture stays as seeded. */
    static void inRolledBackTransaction(DataSource ds, Consumer<EntityManager> work) {
        try (SessionFactory factory = JoinTestSupport.sessionFactory(ds)) {
            factory.inSession(em -> {
                em.getTransaction().begin();
                try {
                    work.accept(em);
                } finally {
                    em.getTransaction().rollback();
                }
            });
        }
    }
}
