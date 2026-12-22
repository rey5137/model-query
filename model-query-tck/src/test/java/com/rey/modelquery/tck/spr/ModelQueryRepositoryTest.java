package com.rey.modelquery.tck.spr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.RowLock;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ChunkTransactions;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.spring.data.ModelQueryRepositoryFactoryBean;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.fch.OrderLines;
import com.rey.modelquery.tck.fch.QOrderLines;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckFixture;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import com.rey.modelquery.tck.vnd.VendorLocks;
import com.rey.modelquery.tck.vnd.VendorReturning;
import com.rey.modelquery.tck.vnd.ins.InsPersistEntity;
import com.rey.modelquery.tck.vnd.ins.InsPersistRepository;
import com.rey.modelquery.tck.vnd.ins.InsSourceEntity;
import com.rey.modelquery.tck.vnd.ins.InsUuidEntity;
import com.rey.modelquery.tck.vnd.ins.InsUuidRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Assumptions;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** {@code ModelQueryRepository} over the plain-JPA executor (integration/50 §1). */
class ModelQueryRepositoryTest {

    record OrderRow(Long id, String status, BigDecimal total) {}

    /** What the body of a {@code stream} saw of the transaction it ran in. */
    record StreamedIn(long rows, boolean active, boolean readOnly, String name) {}

    private static final TableField<OrderEntity, OrderEntity> ORDERS = TableField.root(OrderEntity.class);
    private static final ColumnField<OrderRow, OrderEntity, Long> ID =
            ColumnField.of(OrderRow.class, ORDERS, "id", Long.class);
    private static final ColumnField<OrderRow, OrderEntity, String> STATUS =
            ColumnField.of(OrderRow.class, ORDERS, "status", String.class);
    private static final ColumnField<OrderRow, OrderEntity, BigDecimal> TOTAL =
            ColumnField.of(OrderRow.class, ORDERS, "total", BigDecimal.class);

    private static final ModelQuery<OrderEntity, ?, OrderRow> NEW_ORDERS = ModelQuery
            .builder(ORDERS, row -> new OrderRow(row.get(ID), row.get(STATUS), row.get(TOTAL)))
            .select(SelectSet.of(ID, STATUS, TOTAL))
            .primaryKey(PrimaryKey.of(ID))
            .orderBy(ID.asc())
            .where(f -> f.eq(STATUS, Optional.of("NEW")))
            .build();

    /** Every order, keyed by id, in no order: a query {@code findByKey} takes (R-SPR-15). */
    private static final ModelQuery.Builder<OrderEntity, Long, OrderRow> ORDER_ROWS = ModelQuery
            .builder(ORDERS, row -> new OrderRow(row.get(ID), row.get(STATUS), row.get(TOTAL)))
            .select(SelectSet.of(ID, STATUS, TOTAL))
            .primaryKey(PrimaryKey.of(ID));

    /**
     * Every order, keyed by its decimal total: a {@code byKeys} query whose requested keys can differ from the row's
     * in scale (R-EXE-13).
     */
    private static final ModelQuery.Builder<OrderEntity, BigDecimal, OrderRow> ORDERS_BY_TOTAL = ModelQuery
            .builder(ORDERS, row -> new OrderRow(row.get(ID), row.get(STATUS), row.get(TOTAL)))
            .select(SelectSet.of(ID, STATUS, TOTAL))
            .primaryKey(PrimaryKey.of(TOTAL));

    private static final String TRANSACTIONS = "orderTransactions";

    /** The claim recipe's locked read (recipes.md, "Claim the next job"); only the claim test's rows are pending. */
    private static final ModelQuery<OrderEntity, Long, OrderLines> NEXT_PENDING = QOrderLines.query()
            .select(QOrderLines.ALL)
            .where(f -> f.eq(QOrderLines.STATUS, "PENDING"))
            .orderBy(QOrderLines.ID.asc())
            .build()
            .withLock(RowLock.exclusive(RowLock.Wait.SKIP_LOCKED));

    /** The ids above which a test inserts orders of its own, and removes them again. */
    private static final long TEMPORARY = 100_000;
    private static final UnaryOperator<Filters<OrderRow>> TEMPORARY_ORDERS = f -> f.gt(ID, TEMPORARY);
    private static final ModelUpdate<OrderEntity, OrderRow> PAY_TEMPORARY_ORDERS = ModelUpdate.builder(ORDERS)
            .primaryKey(PrimaryKey.of(ID)).set(STATUS, "PAID").where(TEMPORARY_ORDERS).build();
    private static final TableField<CustomerEntity, CustomerEntity> CUSTOMERS = TableField.root(CustomerEntity.class);
    private static final ColumnField<Long, CustomerEntity, Long> CUSTOMER_ID =
            ColumnField.of(Long.class, CUSTOMERS, "id", Long.class);
    private static final ModelDelete<CustomerEntity, Long> DELETE_TEMPORARY_CUSTOMERS = ModelDelete.builder(CUSTOMERS)
            .primaryKey(PrimaryKey.of(CUSTOMER_ID)).where(f -> f.gt(CUSTOMER_ID, TEMPORARY)).build();

    /** What {@code deleteReturning} returns of a customer, a root without a collection table (D-371). */
    record CustomerRow(Long id, String name) {}

    private static final ColumnField<CustomerRow, CustomerEntity, Long> CUSTOMER_ROW_ID =
            ColumnField.of(CustomerRow.class, CUSTOMERS, "id", Long.class);
    private static final ColumnField<CustomerRow, CustomerEntity, String> CUSTOMER_ROW_NAME =
            ColumnField.of(CustomerRow.class, CUSTOMERS, "name", String.class);
    private static final ModelQuery<CustomerEntity, ?, CustomerRow> CUSTOMER_ROWS = ModelQuery
            .builder(CUSTOMERS, row -> new CustomerRow(row.get(CUSTOMER_ROW_ID), row.get(CUSTOMER_ROW_NAME)))
            .select(SelectSet.of(CUSTOMER_ROW_ID, CUSTOMER_ROW_NAME))
            .build();

    /** A probe row of the UUID-generated root and of the {@code persist} root. */
    record Coded(String code, String name) {}

    private static final TableField<InsUuidEntity, InsUuidEntity> UUIDS = TableField.root(InsUuidEntity.class);
    private static final InsertColumns<Coded, InsUuidEntity> CODED_UUIDS = InsertColumns.<Coded, InsUuidEntity>of(UUIDS)
            .add(ColumnField.of(Coded.class, UUIDS, "code", String.class), Coded::code)
            .add(ColumnField.of(Coded.class, UUIDS, "name", String.class), Coded::name);
    private static final TableField<InsPersistEntity, InsPersistEntity> PERSISTED =
            TableField.root(InsPersistEntity.class);
    private static final InsertColumns<Coded, InsPersistEntity> CODED_PERSIST =
            InsertColumns.<Coded, InsPersistEntity>of(PERSISTED)
                    .add(ColumnField.of(Coded.class, PERSISTED, "code", String.class), Coded::code);

    /** What {@code persist(persist, returning)} returns of the {@code persist} root. */
    record Persisted(Long id, String code) {}

    private static final ColumnField<Persisted, InsPersistEntity, Long> PERSISTED_ID =
            ColumnField.of(Persisted.class, PERSISTED, "id", Long.class);
    private static final ColumnField<Persisted, InsPersistEntity, String> PERSISTED_CODE =
            ColumnField.of(Persisted.class, PERSISTED, "code", String.class);
    private static final ModelQuery<InsPersistEntity, ?, Persisted> PERSISTED_VIEW = ModelQuery
            .builder(PERSISTED, row -> new Persisted(row.get(PERSISTED_ID), row.get(PERSISTED_CODE)))
            .select(SelectSet.of(PERSISTED_ID, PERSISTED_CODE))
            .primaryKey(PrimaryKey.of(PERSISTED_ID))
            .build();

    // ---- AC-SPR-01

    @TckTest
    void ac_spr_01_find_all_runs_the_executors_sql_and_returns_its_rows(TckDatabase db) {
        assertSameAsExecutor(db,
                executor -> executor.list(NEW_ORDERS, Limit.of(25)),
                repository -> repository.findAll(NEW_ORDERS, Limit.of(25)));
    }

    @TckTest
    void ac_spr_01_count_runs_the_executors_sql_and_returns_its_count(TckDatabase db) {
        assertSameAsExecutor(db, executor -> executor.count(NEW_ORDERS), repository -> repository.count(NEW_ORDERS));
    }

    @TckTest
    void ac_spr_01_stream_runs_the_executors_sql_and_passes_its_rows(TckDatabase db) {
        assertSameAsExecutor(db,
                executor -> executor.stream(NEW_ORDERS, Limit.of(40), rows -> rows.toList()),
                repository -> repository.stream(NEW_ORDERS, Limit.of(40), rows -> rows.toList()));
    }

    @TckTest
    void ac_spr_01_export_runs_the_executors_sql_and_sinks_its_items(TckDatabase db) {
        assertSameAsExecutor(db,
                executor -> exported(sink -> executor.export(NEW_ORDERS, ExportOptions.of(300),
                        page -> page.stream().map(OrderRow::id).toList(), sink::add)),
                repository -> exported(sink -> repository.export(NEW_ORDERS, ExportOptions.of(300),
                        page -> page.stream().map(OrderRow::id).toList(), sink::add)));
    }

    @TckTest
    void ac_spr_01_find_one_find_first_and_find_by_key_run_the_executors_sql_and_return_its_rows(TckDatabase db) {
        ModelQuery<OrderEntity, Long, OrderRow> seventh = ORDER_ROWS.where(f -> f.eq(ID, 7L)).build();
        ModelQuery<OrderEntity, Long, OrderRow> keyed = ORDER_ROWS.build();
        List<Optional<OrderRow>> rows = assertSameAsExecutor(db,
                executor -> List.of(executor.one(seventh), executor.first(NEW_ORDERS), executor.one(keyed, 42L)),
                repository -> List.of(repository.findOne(seventh), repository.findFirst(NEW_ORDERS),
                        repository.findByKey(keyed, 42L)));

        assertThat(rows).allSatisfy(row -> assertThat(row).isPresent());
        assertThat(rows.get(0)).map(OrderRow::id).contains(7L);
        assertThat(rows.get(2)).map(OrderRow::id).contains(42L);
    }

    // ---- AC-SPR-03

    @TckTest
    void ac_spr_03_stream_without_a_transaction_opens_a_read_only_one_of_the_repositorys_manager(TckDatabase db) {
        StreamedIn streamed = withRepository(JoinTestSupport.dataSource(db), DefaultTransactions.class,
                (repository, context) -> streamNewOrders(repository));

        assertThat(streamed).isEqualTo(new StreamedIn(TckFixture.ORDERS / 4, true, true, null));
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    }

    @TckTest
    void ac_spr_03_stream_opens_its_transaction_with_default_transactions_disabled(TckDatabase db) {
        StreamedIn streamed = withRepository(JoinTestSupport.dataSource(db), NoDefaultTransactions.class,
                (repository, context) -> streamNewOrders(repository));

        assertThat(streamed).isEqualTo(new StreamedIn(TckFixture.ORDERS / 4, true, true, null));
    }

    @TckTest
    void ac_spr_03_stream_joins_an_active_transaction(TckDatabase db) {
        StreamedIn streamed = withRepository(JoinTestSupport.dataSource(db), DefaultTransactions.class,
                (repository, context) -> {
                    TransactionTemplate outer =
                            new TransactionTemplate(context.getBean(TRANSACTIONS, PlatformTransactionManager.class));
                    outer.setName("outer");
                    return outer.execute(status -> {
                        status.setRollbackOnly();
                        // Uncommitted in the outer transaction: only a stream that joined it reads these rows as NEW.
                        EntityManagerFactoryUtils
                                .getTransactionalEntityManager(context.getBean(EntityManagerFactory.class))
                                .createQuery("update OrderEntity o set o.status = 'NEW' where o.status = 'PAID'")
                                .executeUpdate();
                        return streamNewOrders(repository);
                    });
                });

        assertThat(streamed).isEqualTo(new StreamedIn(TckFixture.ORDERS / 2, true, false, "outer"));
    }

    // ---- AC-SPR-09

    @TckTest
    void ac_spr_09_update_and_delete_without_a_transaction_open_one_on_the_repositorys_manager(TckDatabase db) {
        DataSource dataSource = JoinTestSupport.dataSource(db);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        try {
            insertTemporaryOrders(jdbc, 3);
            StarterTest.insertTemporaryCustomers(jdbc, 2);
            // The default-named manager throws when used, so these succeed only on the repository's own.
            withRepository(dataSource, DefaultTransactions.class, (repository, context) -> {
                assertThat(repository.update(PAY_TEMPORARY_ORDERS)).isEqualTo(3);
                assertThat(statuses(jdbc)).containsExactly("PAID", "PAID", "PAID");
                assertThat(context.getBean(CustomerRepository.class).delete(DELETE_TEMPORARY_CUSTOMERS))
                        .isEqualTo(2);
                return null;
            });

            assertThat(StarterTest.temporaryCustomers(jdbc)).isEmpty();
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        } finally {
            jdbc.update("delete from orders where id > " + TEMPORARY);
            jdbc.update("delete from customers where id > " + TEMPORARY);
        }
    }

    @TckTest
    void ac_spr_09_update_joins_an_active_transaction(TckDatabase db) {
        DataSource dataSource = JoinTestSupport.dataSource(db);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        try {
            insertTemporaryOrders(jdbc, 3);
            long written = withRepository(dataSource, DefaultTransactions.class, (repository, context) -> {
                TransactionTemplate outer =
                        new TransactionTemplate(context.getBean(TRANSACTIONS, PlatformTransactionManager.class));
                return outer.execute(status -> {
                    status.setRollbackOnly();
                    return repository.update(PAY_TEMPORARY_ORDERS);
                });
            });

            // The outer transaction rolled back, and the update with it.
            assertThat(written).isEqualTo(3);
            assertThat(statuses(jdbc)).containsExactly("NEW", "NEW", "NEW");
        } finally {
            jdbc.update("delete from orders where id > " + TEMPORARY);
        }
    }

    @TckTest
    void ac_spr_09_update_returning_and_delete_returning_commit_through_the_repository_without_a_transaction(
            TckDatabase db) {
        DataSource dataSource = JoinTestSupport.dataSource(db);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        var delete = ModelDelete.builder(ORDERS).primaryKey(PrimaryKey.of(ID)).where(TEMPORARY_ORDERS).build();
        try {
            insertTemporaryOrders(jdbc, 3);
            if (!VendorReturning.returnsRows(db)) {
                // MySQL has no returning shape: the executor's MQ4011 reaches the caller and no row changed.
                withRepository(dataSource, DefaultTransactions.class, (repository, context) -> {
                    assertThatThrownBy(() -> repository.updateReturning(PAY_TEMPORARY_ORDERS, ORDER_ROWS.build()))
                            .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011));
                    return null;
                });
                assertThat(statuses(jdbc)).containsExactly("NEW", "NEW", "NEW");
                return;
            }
            List<OrderRow> paid = withRepository(dataSource, DefaultTransactions.class,
                    (repository, context) -> repository.updateReturning(PAY_TEMPORARY_ORDERS, ORDER_ROWS.build()));
            assertThat(paid).extracting(OrderRow::id).containsExactlyInAnyOrder(TEMPORARY + 1, TEMPORARY + 2,
                    TEMPORARY + 3);
            assertThat(paid).extracting(OrderRow::status).containsOnly("PAID");
            // Committed: read over a connection of its own.
            assertThat(statuses(jdbc)).containsExactly("PAID", "PAID", "PAID");

            // An order's tags are in a table of their own: refused, and every row stays (D-371).
            withRepository(dataSource, DefaultTransactions.class, (repository, context) -> {
                assertThatThrownBy(() -> repository.deleteReturning(delete, ORDER_ROWS.build()))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011));
                return null;
            });
            assertThat(statuses(jdbc)).containsExactly("PAID", "PAID", "PAID");

            StarterTest.insertTemporaryCustomers(jdbc, 2);
            List<CustomerRow> deleted = withRepository(dataSource, DefaultTransactions.class,
                    (repository, context) -> context.getBean(CustomerRepository.class)
                            .deleteReturning(DELETE_TEMPORARY_CUSTOMERS, CUSTOMER_ROWS));
            assertThat(deleted).containsExactlyInAnyOrder(new CustomerRow(TEMPORARY + 1, "Temporary " + (TEMPORARY + 1)),
                    new CustomerRow(TEMPORARY + 2, "Temporary " + (TEMPORARY + 2)));
            // Committed: read over a connection of its own.
            assertThat(StarterTest.temporaryCustomers(jdbc)).isEmpty();
        } finally {
            jdbc.update("delete from orders where id > " + TEMPORARY);
            jdbc.update("delete from customers where id > " + TEMPORARY);
        }
    }

    /**
     * The "claim the next job" recipe through the repository (AC-WRT-47): in one transaction, a locked read of the
     * next pending orders' keys, then a {@code whereKeys} claim read back by {@code updateReturning}, or by
     * {@code update} then {@code findAllByKeys} where the database returns no rows of a write. The concurrent case is
     * {@code RowLockExecutionTest}'s.
     */
    @TckTest
    void ac_wrt_47_the_claim_recipe_runs_through_the_repository_in_one_transaction(TckDatabase db) {
        Assumptions.assumeTrue(VendorLocks.rendered(db).contains(RowLock.exclusive(RowLock.Wait.SKIP_LOCKED)),
                "the provider drops SKIP LOCKED here: MQ4010, which RowLockExecutionTest covers");
        DataSource dataSource = JoinTestSupport.dataSource(db);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        boolean returnsRows = VendorReturning.returnsRows(db);
        try {
            for (long id = TEMPORARY + 1; id <= TEMPORARY + 3; id++) {
                jdbc.update("insert into orders (id, customer_id, status, total, placed_at) "
                        + "values (?, 1, 'PENDING', 0, ?)", id, Timestamp.valueOf("2020-01-01 00:00:00"));
            }
            List<OrderLines> claimed = withRepository(dataSource, DefaultTransactions.class, (orders, context) ->
                    new TransactionTemplate(context.getBean(TRANSACTIONS, PlatformTransactionManager.class))
                            .execute(status -> {
                                List<Long> ids = orders.findAll(NEXT_PENDING, Limit.of(2)).stream()
                                        .map(OrderLines::id).toList();
                                var claim = ModelUpdate.builder(QOrderLines.ROOT).primaryKey(QOrderLines.KEY)
                                        .set(QOrderLines.STATUS, "CLAIMED").whereKeys(ids).build();
                                var claimedRows = QOrderLines.query().select(QOrderLines.ALL).build();
                                if (returnsRows) {
                                    return orders.updateReturning(claim, claimedRows);
                                }
                                orders.update(claim);
                                Map<Long, OrderLines> byId = orders.findAllByKeys(claimedRows, ids);
                                return List.copyOf(byId.values());
                            }));
            assertThat(claimed).extracting(OrderLines::id).containsExactlyInAnyOrder(TEMPORARY + 1, TEMPORARY + 2);
            assertThat(claimed).extracting(OrderLines::status).containsOnly("CLAIMED");
            assertThat(statuses(jdbc)).containsExactly("CLAIMED", "CLAIMED", "PENDING");
        } finally {
            jdbc.update("delete from orders where id > " + TEMPORARY);
        }
    }

    @TckTest
    void ac_spr_09_a_commit_each_chunk_update_opens_no_transaction_and_commits_through_the_callback(
            TckDatabase db) {
        DataSource dataSource = JoinTestSupport.dataSource(db);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        var update = ModelUpdate.builder(ORDERS).primaryKey(PrimaryKey.of(ID)).set(STATUS, "PAID")
                .where(TEMPORARY_ORDERS).chunked(ChunkOptions.size(2).commitEachChunk()).build();
        try {
            insertTemporaryOrders(jdbc, 5);
            RecordingChunks.ACTIVE.clear();
            long written = withRepository(dataSource, ChunkedTransactions.class,
                    (repository, context) -> repository.update(update));

            assertThat(written).isEqualTo(5);
            assertThat(statuses(jdbc)).containsOnly("PAID").hasSize(5);
            // Three chunks of at most two keys, and the last one finding none left, none inside a Spring transaction.
            assertThat(RecordingChunks.ACTIVE).containsExactly(false, false, false);
        } finally {
            jdbc.update("delete from orders where id > " + TEMPORARY);
        }
    }

    @TckTest
    void ac_wrt_30_insert_insert_returning_keys_and_persist_without_a_transaction_commit_through_the_repository(
            TckDatabase db) {
        DataSource dataSource = JoinTestSupport.dataSource(db);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean("dataSource", DataSource.class, () -> dataSource);
            context.register(InsertTransactions.class);
            context.refresh();
            var uuids = context.getBean(InsUuidRepository.class);
            var persisted = context.getBean(InsPersistRepository.class);

            ModelInsert<InsUuidEntity, ?> values = ValuesInsert.builder(CODED_UUIDS, UUID.class,
                    List.of(new Coded("a", "A"), new Coded("b", "B"))).build();
            assertThat(uuids.insert(values)).isEqualTo(2);
            List<UUID> keys = uuids.insertReturningKeys(ValuesInsert.builder(CODED_UUIDS, UUID.class,
                    List.of(new Coded("c", "C"), new Coded("d", "D"), new Coded("e", "E"))).build());
            Long key = persisted.persist(ModelPersist.of(CODED_PERSIST, Long.class, new Coded("p", null)));

            // Committed, not rolled back with a lost transaction: read over a connection of its own.
            assertThat(keys).hasSize(3).doesNotContainNull();
            assertThat(jdbc.queryForList("select code from ins_uuid order by code", String.class))
                    .containsExactly("a", "b", "c", "d", "e");
            assertThat(jdbc.queryForObject("select code from ins_persist where id = ?", String.class, key))
                    .isEqualTo("p");
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        }
    }

    @TckTest
    void ac_spr_09_insert_returning_commits_through_the_repository_without_a_transaction(TckDatabase db) {
        DataSource dataSource = JoinTestSupport.dataSource(db);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        var code = ColumnField.of(Coded.class, UUIDS, "code", String.class);
        var name = ColumnField.of(Coded.class, UUIDS, "name", String.class);
        var codedRows = ModelQuery.builder(UUIDS, row -> new Coded(row.get(code), row.get(name)))
                .select(SelectSet.of(code, name)).build();
        boolean returnsRows = VendorReturning.returnsRows(db);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean("dataSource", DataSource.class, () -> dataSource);
            context.register(InsertTransactions.class);
            context.refresh();
            var uuids = context.getBean(InsUuidRepository.class);
            var insert = ValuesInsert.builder(CODED_UUIDS, UUID.class,
                    List.of(new Coded("r", "R"), new Coded("s", "S"))).build();
            if (!returnsRows) {
                // MySQL has no returning shape: the executor's MQ4011 reaches the caller and no row is written.
                assertThatThrownBy(() -> uuids.insertReturning(insert, codedRows))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011));
                assertThat(jdbc.queryForList("select code from ins_uuid", String.class)).isEmpty();
                return;
            }
            assertThat(uuids.insertReturning(insert, codedRows))
                    .containsExactlyInAnyOrder(new Coded("r", "R"), new Coded("s", "S"));
            // Committed: read over a connection of its own.
            assertThat(jdbc.queryForList("select code from ins_uuid order by code", String.class))
                    .containsExactly("r", "s");
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        }
    }

    @TckTest
    void ac_spr_09_persist_joins_an_active_transaction(TckDatabase db) {
        DataSource dataSource = JoinTestSupport.dataSource(db);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean("dataSource", DataSource.class, () -> dataSource);
            context.register(InsertTransactions.class);
            context.refresh();
            var persisted = context.getBean(InsPersistRepository.class);
            var outer = new TransactionTemplate(context.getBean(TRANSACTIONS, PlatformTransactionManager.class));

            outer.executeWithoutResult(status -> {
                status.setRollbackOnly();
                persisted.persist(ModelPersist.of(CODED_PERSIST, Long.class, new Coded("rolled-back", null)));
            });

            assertThat(jdbc.queryForList("select code from ins_persist", String.class)).isEmpty();
        }
    }

    @TckTest
    void ac_spr_09_persist_returning_a_model_without_a_transaction_commits_through_the_repository(TckDatabase db) {
        DataSource dataSource = JoinTestSupport.dataSource(db);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean("dataSource", DataSource.class, () -> dataSource);
            context.register(InsertTransactions.class);
            context.refresh();
            var persisted = context.getBean(InsPersistRepository.class);

            Persisted model = persisted.persist(ModelPersist.of(CODED_PERSIST, Long.class, new Coded("m", null)),
                    PERSISTED_VIEW);

            // Committed, not rolled back with a lost transaction: read over a connection of its own.
            assertThat(model.id()).isNotNull();
            assertThat(model.code()).isEqualTo("m");
            assertThat(jdbc.queryForObject("select code from ins_persist where id = ?", String.class, model.id()))
                    .isEqualTo("m");
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        }
    }

    @TckTest
    void ac_spr_09_persist_returning_a_model_joins_an_active_transaction(TckDatabase db) {
        DataSource dataSource = JoinTestSupport.dataSource(db);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean("dataSource", DataSource.class, () -> dataSource);
            context.register(InsertTransactions.class);
            context.refresh();
            var persisted = context.getBean(InsPersistRepository.class);
            var outer = new TransactionTemplate(context.getBean(TRANSACTIONS, PlatformTransactionManager.class));

            Persisted model = outer.execute(status -> {
                status.setRollbackOnly();
                return persisted.persist(ModelPersist.of(CODED_PERSIST, Long.class, new Coded("rolled-back", null)),
                        PERSISTED_VIEW);
            });

            assertThat(model.code()).isEqualTo("rolled-back");
            assertThat(jdbc.queryForList("select code from ins_persist", String.class)).isEmpty();
        }
    }

    @TckTest
    void ac_spr_09_find_one_find_first_and_find_by_key_without_a_transaction_read_through_the_repository(
            TckDatabase db) {
        for (Class<?> configuration : List.of(DefaultTransactions.class, NoDefaultTransactions.class)) {
            withRepository(JoinTestSupport.dataSource(db), configuration, (repository, context) -> {
                ModelQuery<OrderEntity, Long, OrderRow> none = ORDER_ROWS.where(f -> f.eq(ID, -1L)).build();
                assertThat(repository.findOne(ORDER_ROWS.where(f -> f.eq(ID, 7L)).build()))
                        .map(OrderRow::id).contains(7L);
                assertThat(repository.findOne(none)).isEmpty();
                assertThat(repository.findFirst(NEW_ORDERS))
                        .contains(repository.findAll(NEW_ORDERS, Limit.of(1)).get(0));
                assertThat(repository.findFirst(none)).isEmpty();
                assertThat(repository.findByKey(ORDER_ROWS.build(), 42L)).map(OrderRow::id).contains(42L);
                assertThat(repository.findByKey(ORDER_ROWS.build(), -1L)).isEmpty();
                assertThatThrownBy(() -> repository.findOne(NEW_ORDERS))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ2003))
                        .hasMessage(MqCode.MQ2003.code() + ": OrderRow: one(query) found more than one row");
                return null;
            });
        }
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    }

    @TckTest
    void ac_spr_09_find_all_by_keys_without_a_transaction_reads_through_the_repository(TckDatabase db) {
        for (Class<?> configuration : List.of(DefaultTransactions.class, NoDefaultTransactions.class)) {
            withRepository(JoinTestSupport.dataSource(db), configuration, (repository, context) -> {
                Map<Long, OrderRow> models = repository.findAllByKeys(ORDER_ROWS.build(), List.of(7L, -1L, 42L));
                assertThat(models.keySet()).containsExactly(7L, 42L);
                assertThat(models.get(42L).id()).isEqualTo(42L);
                return null;
            });
        }
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    }

    // ---- AC-SPR-19

    @TckTest
    void ac_spr_19_find_all_by_keys_runs_the_executors_sql_and_returns_its_map(TckDatabase db) {
        Map<Long, OrderRow> models = assertSameAsExecutor(db,
                executor -> executor.byKeys(ORDER_ROWS.build(), List.of(7L, -1L, 42L)),
                repository -> repository.findAllByKeys(ORDER_ROWS.build(), List.of(7L, -1L, 42L)));

        // First-occurrence key order, and the key -1 of no row absent (R-EXE-13, R-SPR-15).
        assertThat(models.keySet()).containsExactly(7L, 42L);
        assertThat(models.get(7L).id()).isEqualTo(7L);
    }

    @TckTest
    void ac_spr_19_a_key_matching_two_rows_surfaces_the_executors_mq2003_unchanged(TckDatabase db) {
        // Order 1 holds four items of product P001, so the customizer's join repeats it four times.
        ModelQuery<OrderEntity, Long, OrderRow> repeated = ORDER_ROWS.customize(JoinTestSupport.itemJoin("P001"))
                .build();
        withRepository(JoinTestSupport.dataSource(db), DefaultTransactions.class, (repository, context) -> {
            assertThatThrownBy(() -> repository.findAllByKeys(repeated, List.of(1L)))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2003))
                    .hasMessage(MqCode.MQ2003.code() + ": OrderRow: byKeys(query, keys) found more than one row "
                            + "for key 1; if the to-many join OrderEntity.items, which no selected column reads, "
                            + "repeats the row once per matching child, filter with Filters.exists(...) instead");
            return null;
        });
    }

    @TckTest
    void ac_spr_19_a_big_decimal_scale_mismatch_surfaces_the_executors_mq2005_unchanged(TckDatabase db) {
        // Order 1's total is 13.17: bound as 13.170 it still matches, but the row's key equals no requested value.
        ModelQuery<OrderEntity, BigDecimal, OrderRow> byTotal = ORDERS_BY_TOTAL.build();
        withRepository(JoinTestSupport.dataSource(db), DefaultTransactions.class, (repository, context) -> {
            assertThatThrownBy(() -> repository.findAllByKeys(byTotal, List.of(new BigDecimal("13.170"))))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2005));
            return null;
        });
    }

    // ---- AC-SPR-20

    @TckTest
    void ac_spr_20_locked_repository_reads_run_the_executors_locked_sql(TckDatabase db) {
        ModelQuery<OrderEntity, ?, OrderRow> locked = NEW_ORDERS.withLock(RowLock.exclusive());
        ModelQuery<OrderEntity, Long, OrderRow> oneKey =
                ORDER_ROWS.where(f -> f.eq(ID, 7L)).build().withLock(RowLock.exclusive());
        ModelQuery<OrderEntity, Long, OrderRow> keyed = ORDER_ROWS.build().withLock(RowLock.exclusive());
        List<Object> rows = assertLockedSameAsExecutor(db,
                executor -> List.of(executor.list(locked, Limit.of(25)), executor.one(oneKey), executor.first(locked),
                        executor.one(oneKey, 7L), executor.byKeys(keyed, List.of(7L, 42L))),
                repository -> List.of(repository.findAll(locked, Limit.of(25)), repository.findOne(oneKey),
                        repository.findFirst(locked), repository.findByKey(oneKey, 7L),
                        repository.findAllByKeys(keyed, List.of(7L, 42L))));

        // The helper asserts each read's locked SQL and result equal the executor's; these check rows came back.
        assertThat((List<?>) rows.get(0)).as("findAll returned the executor's NEW rows").isNotEmpty();
        assertThat((Optional<?>) rows.get(1)).map(row -> ((OrderRow) row).id()).contains(7L);
        assertThat((Optional<?>) rows.get(2)).isPresent();
        assertThat((Optional<?>) rows.get(3)).map(row -> ((OrderRow) row).id()).contains(7L);
        assertThat(rows.get(4)).asInstanceOf(InstanceOfAssertFactories.MAP)
                .as("findAllByKeys returned both keys").containsKeys(7L, 42L);
    }

    @TckTest
    void ac_spr_20_find_page_and_find_keyset_page_refuse_a_lock_with_mq2211(TckDatabase db) {
        ModelQuery<OrderEntity, ?, OrderRow> locked = NEW_ORDERS.withLock(RowLock.exclusive());
        List<String> sql = SqlSnapshots.capture(db, ds -> withRepository(ds, DefaultTransactions.class,
                (repository, context) -> {
                    TransactionTemplate inner = new TransactionTemplate(
                            context.getBean(TRANSACTIONS, PlatformTransactionManager.class));
                    inner.executeWithoutResult(status -> {
                        assertMq2211(() -> repository.findPage(locked, PageRequest.of(0, 5), CountMode.COUNT));
                        assertMq2211(() -> repository.findKeysetPage(locked, KeysetSpec.first(5), Sort.unsorted()));
                    });
                    return null;
                }));

        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_spr_20_a_locked_find_one_without_a_transaction_is_mq2102(TckDatabase db) {
        ModelQuery<OrderEntity, ?, OrderRow> locked = NEW_ORDERS.withLock(RowLock.exclusive());
        List<String> sql = SqlSnapshots.capture(db, ds -> withRepository(ds, DefaultTransactions.class,
                (repository, context) -> {
                    assertThatThrownBy(() -> repository.findOne(locked))
                            .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ2102))
                            .hasMessageContaining(MqCode.MQ2102.code() + ": ");
                    return null;
                }));

        assertThat(sql).isEmpty();
    }

    // ---- support

    /** Commits {@code count} orders of customer 1 above {@link #TEMPORARY}, with status {@code NEW}. */
    private static void insertTemporaryOrders(JdbcTemplate jdbc, int count) {
        for (long id = TEMPORARY + 1; id <= TEMPORARY + count; id++) {
            jdbc.update("insert into orders (id, customer_id, status, total, placed_at) values (?, 1, 'NEW', 0, ?)",
                    id, Timestamp.valueOf("2020-01-01 00:00:00"));
        }
    }

    private static List<String> statuses(JdbcTemplate jdbc) {
        return jdbc.queryForList("select status from orders where id > " + TEMPORARY + " order by id", String.class);
    }

    /**
     * A plain-JPA callback, a resource-local {@code EntityManager} per chunk, that records whether a Spring
     * transaction was active when each chunk began.
     */
    static final class RecordingChunks implements ChunkTransactions {

        static final List<Boolean> ACTIVE = new ArrayList<>();

        @Override
        public <T> T inNewTransaction(EntityManagerFactory emf, Function<EntityManager, T> chunk) {
            ACTIVE.add(TransactionSynchronizationManager.isActualTransactionActive());
            EntityManager em = emf.createEntityManager();
            try {
                em.getTransaction().begin();
                T result = chunk.apply(em);
                em.getTransaction().commit();
                return result;
            } finally {
                if (em.getTransaction().isActive()) {
                    em.getTransaction().rollback();
                }
                em.close();
            }
        }
    }

    private static StreamedIn streamNewOrders(OrderRepository repository) {
        return repository.stream(NEW_ORDERS, Limit.unlimited(), rows -> new StreamedIn(
                rows.count(),
                TransactionSynchronizationManager.isActualTransactionActive(),
                TransactionSynchronizationManager.isCurrentTransactionReadOnly(),
                TransactionSynchronizationManager.getCurrentTransactionName()));
    }

    /**
     * Runs {@code viaExecutor} on the plain-JPA executor and {@code viaRepository} on the repository, each over its
     * own captured DataSource, asserts both ran the same, non-empty SQL and gave the same result (R-SPR-01), and
     * returns that result.
     */
    static <X> X assertSameAsExecutor(TckDatabase db,
            Function<ModelQueryExecutor<OrderEntity>, X> viaExecutor, Function<OrderRepository, X> viaRepository) {
        AtomicReference<X> expected = new AtomicReference<>();
        List<String> executorSql = SqlSnapshots.capture(db, ds -> {
            try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
                // In a transaction, which PostgreSQL streaming needs without Spring.
                sf.inTransaction(em -> expected.set(viaExecutor.apply(
                        ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults()))));
            }
        });
        AtomicReference<X> actual = new AtomicReference<>();
        List<String> repositorySql = SqlSnapshots.capture(db, ds -> actual.set(withRepository(ds,
                DefaultTransactions.class, (repository, context) -> viaRepository.apply(repository))));

        assertThat(repositorySql).isNotEmpty().isEqualTo(executorSql);
        assertThat(actual.get()).isEqualTo(expected.get());
        return actual.get();
    }

    /**
     * As {@link #assertSameAsExecutor}, for the reads that take a row lock (R-SPR-16, AC-SPR-20): the repository work
     * runs inside a read-write transaction of the repository's own manager, since a locked read needs one. Asserts
     * both ran the same locked, non-empty SQL (every statement carrying a locking clause) and returned the same rows.
     */
    static <X> X assertLockedSameAsExecutor(TckDatabase db,
            Function<ModelQueryExecutor<OrderEntity>, X> viaExecutor, Function<OrderRepository, X> viaRepository) {
        AtomicReference<X> expected = new AtomicReference<>();
        List<String> executorSql = SqlSnapshots.capture(db, ds -> {
            try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
                sf.inTransaction(em -> expected.set(viaExecutor.apply(
                        ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults()))));
            }
        });
        AtomicReference<X> actual = new AtomicReference<>();
        List<String> repositorySql = SqlSnapshots.capture(db, ds -> actual.set(withRepository(ds,
                DefaultTransactions.class, (repository, context) -> new TransactionTemplate(
                        context.getBean(TRANSACTIONS, PlatformTransactionManager.class))
                        .execute(status -> viaRepository.apply(repository)))));

        assertThat(repositorySql).isNotEmpty().isEqualTo(executorSql);
        assertThat(executorSql).allSatisfy(statement ->
                assertThat(locked(statement)).as("locked statement, but: %s", statement).isTrue());
        assertThat(actual.get()).isEqualTo(expected.get());
        return actual.get();
    }

    /** Whether {@code statement} carries a locking clause, whatever the vendor renders. */
    private static boolean locked(String statement) {
        String lower = statement.toLowerCase(Locale.ROOT);
        return lower.contains("for update") || lower.contains("for no key update") || lower.contains("for share");
    }

    /** Asserts {@code call} throws the executor's {@code MQ2211}, the lock on a read that refuses one (R-EXE-14). */
    private static void assertMq2211(Runnable call) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2211))
                .hasMessageContaining(MqCode.MQ2211.code() + ": ");
    }

    private static List<Long> exported(Function<List<Long>, Long> export) {
        List<Long> sunk = new ArrayList<>();
        long passed = export.apply(sunk);
        assertThat(passed).isEqualTo(sunk.size());
        return sunk;
    }

    @FunctionalInterface
    interface RepositoryWork<X> {
        X run(OrderRepository repository, AnnotationConfigApplicationContext context);
    }

    /** Starts a Spring context of {@code configuration} over {@code dataSource}, runs {@code work}, and closes it. */
    static <X> X withRepository(DataSource dataSource, Class<?> configuration, RepositoryWork<X> work) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean("dataSource", DataSource.class, () -> dataSource);
            context.register(configuration);
            context.refresh();
            return work.run(context.getBean(OrderRepository.class), context);
        }
    }

    /**
     * The TCK's entities over the context's DataSource, with the repository's transaction manager not named the
     * default, and a default-named one that fails if used, so a stream only succeeds on the repository's own manager.
     */
    abstract static class JpaBeans {

        @Bean
        LocalContainerEntityManagerFactoryBean orderEntities(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setPackagesToScan(CustomerEntity.class.getPackageName());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none"));
            return factory;
        }

        @Bean(TRANSACTIONS)
        JpaTransactionManager orderTransactions(EntityManagerFactory orderEntities) {
            return new JpaTransactionManager(orderEntities);
        }

        @Bean
        PlatformTransactionManager transactionManager() {
            return new PlatformTransactionManager() {
                @Override
                public TransactionStatus getTransaction(TransactionDefinition definition) {
                    throw new IllegalStateException("not the repository's transaction manager");
                }

                @Override
                public void commit(TransactionStatus status) {
                    throw new IllegalStateException("not the repository's transaction manager");
                }

                @Override
                public void rollback(TransactionStatus status) {
                    throw new IllegalStateException("not the repository's transaction manager");
                }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableJpaRepositories(basePackageClasses = OrderRepository.class, entityManagerFactoryRef = "orderEntities",
            transactionManagerRef = TRANSACTIONS, repositoryFactoryBeanClass = ModelQueryRepositoryFactoryBean.class)
    static class DefaultTransactions extends JpaBeans {}

    @Configuration(proxyBeanMethods = false)
    @EnableJpaRepositories(basePackageClasses = OrderRepository.class, entityManagerFactoryRef = "orderEntities",
            transactionManagerRef = TRANSACTIONS, repositoryFactoryBeanClass = ModelQueryRepositoryFactoryBean.class,
            enableDefaultTransactions = false)
    static class NoDefaultTransactions extends JpaBeans {}

    @Configuration(proxyBeanMethods = false)
    @EnableJpaRepositories(basePackageClasses = OrderRepository.class, entityManagerFactoryRef = "orderEntities",
            transactionManagerRef = TRANSACTIONS, repositoryFactoryBeanClass = ModelQueryRepositoryFactoryBean.class)
    static class ChunkedTransactions extends JpaBeans {

        @Bean
        ModelQueryConfig modelQueryConfig() {
            return ModelQueryConfig.defaults().chunkTransactions(new RecordingChunks());
        }
    }

    /**
     * The insert probe roots on a schema of their own, created and dropped with the context, and a repository of
     * each; the default-named transaction manager is not the repository's, as in {@link JpaBeans}.
     */
    @Configuration(proxyBeanMethods = false)
    @EnableJpaRepositories(basePackageClasses = InsUuidRepository.class, entityManagerFactoryRef = "insertEntities",
            transactionManagerRef = TRANSACTIONS, repositoryFactoryBeanClass = ModelQueryRepositoryFactoryBean.class)
    static class InsertTransactions {

        @Bean
        LocalContainerEntityManagerFactoryBean insertEntities(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setManagedTypes(PersistenceManagedTypes.of(InsUuidEntity.class.getName(),
                    InsPersistEntity.class.getName(), InsSourceEntity.class.getName()));
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop"));
            return factory;
        }

        @Bean(TRANSACTIONS)
        JpaTransactionManager insertTransactions(EntityManagerFactory insertEntities) {
            return new JpaTransactionManager(insertEntities);
        }
    }
}
