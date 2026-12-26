package com.rey.modelquery.tck.wrt;

import static com.rey.modelquery.tck.wrt.BulkWriteTest.execute;
import static com.rey.modelquery.tck.wrt.BulkWriteTest.inRolledBackTransaction;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.KeysetWriteHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderArchiveEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.exe.EmbeddedNodeEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import com.rey.modelquery.tck.wrt.BulkWriteTest.ItemPatch;
import com.rey.modelquery.tck.wrt.InsertSelectTest.BareArchiveRow;
import jakarta.persistence.EntityManager;
import java.sql.SQLException;
import java.util.List;
import java.util.function.UnaryOperator;
import org.hibernate.SessionFactory;
import org.hibernate.query.criteria.JpaRoot;
import org.hibernate.query.sqm.tree.SqmJoinType;

class RightPathWriteTest {

    private static final TableField<OrderItemEntity, OrderItemEntity> ITEMS = TableField.root(OrderItemEntity.class);
    private static final TableField<OrderItemEntity, OrderEntity> ORDER = TableField.join(ITEMS, "order", RIGHT);
    private static final ColumnField<ItemPatch, OrderItemEntity, Long> ID =
            ColumnField.of(ItemPatch.class, ITEMS, "id", Long.class);
    private static final ColumnField<ItemPatch, OrderEntity, Long> ORDER_ID =
            ColumnField.of(ItemPatch.class, ORDER, "id", Long.class);
    private static final ColumnField<ItemPatch, OrderItemEntity, Integer> QUANTITY =
            ColumnField.of(ItemPatch.class, ITEMS, "quantity", Integer.class);
    private static final ColumnField<ItemPatch, OrderEntity, Long> REFERRER =
            ColumnField.of(ItemPatch.class, ORDER, "referrerId", Long.class);
    private static final UnaryOperator<Filters<ItemPatch>> FIRST_TWO = f -> f.lte(ORDER_ID, 2L);

    @TckTest
    void ac_wrt_60_delete_skips_an_order_without_items_before_and_during_the_walk(TckDatabase db) {
        for (boolean empty : new boolean[] {false, true}) {
            long last = empty ? 2L : 1L;
            var rows = ModelDelete.builder(ITEMS).primaryKey(PrimaryKey.of(ID)).where(f -> f.lte(ORDER_ID, last));
            checkDelete(db, rows.build(), last, 0);
            for (int size : new int[] {1, 2}) {
                checkDelete(db, rows.chunked(ChunkOptions.size(size)).build(), last, size);
            }
        }
    }

    @TckTest
    void ac_wrt_60_entity_joins_guard_only_writes_that_can_select_a_missing_root(TckDatabase db)
            throws SQLException {
        SqmJoinType type;
        try (var connection = JoinTestSupport.dataSource(db).getConnection()) {
            type = connection.getMetaData().supportsFullOuterJoins() ? SqmJoinType.FULL : SqmJoinType.RIGHT;
        }
        checkEntityJoin(db, type, true);
        checkEntityJoin(db, SqmJoinType.INNER, false);
        checkEntityJoin(db, SqmJoinType.LEFT, false);
    }

    private static void checkEntityJoin(TckDatabase db, SqmJoinType type, boolean addsRows) {
        UnaryOperator<Filters<ItemPatch>> filter = f -> f.add((ctx, cb) -> {
            var root = (JpaRoot<?>) ctx.ownRoot(ITEMS);
            var order = root.join(OrderEntity.class, type);
            order.on(cb.equal(root.get("order").get("id"), order.get("id")));
            return cb.le(order.get("id"), 2L);
        });
        var delete = ModelDelete.builder(ITEMS).primaryKey(PrimaryKey.of(ID)).where(filter);
        var update = ModelUpdate.builder(ITEMS).primaryKey(PrimaryKey.of(ID)).set(QUANTITY, 7777).where(filter);
        var two = ChunkOptions.size(2);
        checkKeySelects(checkBoth(db, "order_id = 1", delete.chunked(two).build(), update.chunked(two).build()),
                type, addsRows);
        checkKeySelects(checkBoth(db, "order_id = 1", delete.throughEntities().chunked(two).build(),
                update.throughEntities().chunked(two).build()), type, addsRows);
    }

    private static void checkKeySelects(List<String> sql, SqmJoinType type, boolean addsRows) {
        String join = switch (type) {
            case FULL -> " full join orders ";
            case RIGHT -> " right join orders ";
            case LEFT -> " left join orders ";
            default -> " join orders ";
        };
        var selects = sql.stream().filter(q -> q.startsWith("select ") && q.contains(join)
                && q.contains(" order by ")).toList();
        assertThat(selects).hasSize(6);
        if (addsRows) {
            assertThat(selects).allSatisfy(q -> assertThat(q).contains(" is not null"));
        } else {
            assertThat(selects).noneSatisfy(q -> assertThat(q).contains(" is not null"));
        }
    }

    @TckTest
    void ac_wrt_60_an_insert_select_must_not_lose_an_order_without_items(TckDatabase db) {
        var archive = TableField.root(OrderArchiveEntity.class);
        var id = ColumnField.of(BareArchiveRow.class, archive, "id", Long.class);
        var orderId = ColumnField.of(BareArchiveRow.class, archive, "orderId", Long.class);
        var status = ColumnField.of(BareArchiveRow.class, archive, "status", String.class);
        var orderStatus = ColumnField.of(ItemPatch.class, ORDER, "status", String.class);
        var insert = ModelInsert.select(InsertColumns.<BareArchiveRow, OrderArchiveEntity>of(archive)
                        .addKey(id, BareArchiveRow::id).add(orderId, BareArchiveRow::orderId)
                        .add(status, BareArchiveRow::status), ITEMS)
                .map(id, ORDER_ID).map(orderId, ORDER_ID).map(status, orderStatus).where(FIRST_TWO);
        var ds = JoinTestSupport.dataSource(db);
        for (int size : new int[] {0, 2, 100}) {
            inRolledBackTransaction(ds, em -> {
                em.createNativeQuery("delete from order_items where order_id <= 2 and id <> 1").executeUpdate();
                var executor = ModelQueryExecutor.create(em, OrderArchiveEntity.class, ModelQueryConfig.defaults());
                if (size == 0) {
                    assertThat(executor.insert(insert.build())).isEqualTo(2);
                    assertThat(archiveIds(em)).containsExactly(1L, 2L);
                } else {
                    assertThatThrownBy(() -> executor.insert(insert.chunked(ChunkOptions.size(size)).build()))
                            .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ2201));
                }
            });
            inRolledBackTransaction(ds, em -> assertThat(archiveIds(em)).isEmpty());
        }
    }

    private static List<Long> archiveIds(EntityManager em) {
        return em.createQuery("select a.id from OrderArchiveEntity a order by a.id", Long.class).getResultList();
    }

    private static void checkDelete(TckDatabase db, ModelDelete<OrderItemEntity, ItemPatch> delete, long last,
            int size) {
        List<String> sql = SqlSnapshots.capture(db, ds -> inRolledBackTransaction(ds, em -> {
            if (last == 2) {
                em.createNativeQuery("delete from order_items where order_id = 1").executeUpdate();
            }
            List<?> kept = em.createNativeQuery("select id from order_items where order_id > " + last + " order by id")
                    .getResultList();
            var executor = ModelQueryExecutor.create(em, OrderItemEntity.class, ModelQueryConfig.defaults());
            assertThat(executor.delete(delete)).isEqualTo(4);
            assertThat(em.createNativeQuery("select id from order_items order by id").getResultList()).isEqualTo(kept);
        }));
        if (size > 0) {
            // Four items fill the chunks exactly. The final select sees only orders without items.
            assertThat(sql).filteredOn(q -> q.startsWith("select ") && q.contains(" right join orders "))
                    .hasSize(4 / size + 1)
                    .allSatisfy(q -> assertThat(q)
                            .containsPattern("select (\\w+)\\.id .* where .*\\1\\.id is not null"));
        }
    }
    @TckTest
    void ac_wrt_60_update_and_delete_keep_the_path_in_groups_and_in_a_target_subquery_write(TckDatabase db) {
        var none = SubSelect.of(ID).where(s -> s.lt(ID, 0L));
        UnaryOperator<Filters<ItemPatch>> readsTarget = f -> f.or(FIRST_TWO, g -> g.in(ID, none));
        List<UnaryOperator<Filters<ItemPatch>>> filters = List.of(FIRST_TWO,
                f -> f.or(g -> g.eq(ORDER_ID, 1L), g -> g.eq(ORDER_ID, 2L)),
                f -> f.not(g -> g.gt(ORDER_ID, 2L)),
                f -> f.isNull(REFERRER).lte(ORDER_ID, 3L),
                readsTarget);
        for (var filter : filters) {
            var delete = ModelDelete.builder(ITEMS).primaryKey(PrimaryKey.of(ID)).where(filter);
            var update = ModelUpdate.builder(ITEMS).primaryKey(PrimaryKey.of(ID)).set(QUANTITY, 7777).where(filter);
            var plain = checkBoth(db, "order_id = 1", delete.build(), update.build());
            if (filter == readsTarget && !ChunkedWriteTest.builtIn(db).targetTableInSubquery()) {
                assertThat(plain).filteredOn(q -> q.startsWith("select ") && q.contains(" right join orders "))
                        .hasSize(2).allSatisfy(q -> assertThat(q)
                                .containsPattern(" in \\(+select \\w+\\.id from order_items "));
            }
            for (int size : new int[] {1, 2}) {
                var options = ChunkOptions.size(size);
                checkBoth(db, "order_id = 1", delete.chunked(options).build(), update.chunked(options).build());
            }
        }
    }

    @TckTest
    void ac_wrt_60_entity_writes_locks_and_bounded_keys_keep_the_same_items(TckDatabase db) {
        var deletes = ModelDelete.builder(ITEMS).primaryKey(PrimaryKey.of(ID));
        var updates = ModelUpdate.builder(ITEMS).primaryKey(PrimaryKey.of(ID)).set(QUANTITY, 7777);
        var delete = deletes.where(FIRST_TWO);
        var update = updates.where(FIRST_TWO);
        checkBoth(db, "order_id = 1", delete.build(), update.build());
        var two = ChunkOptions.size(2);
        checkBoth(db, "order_id = 1", delete.throughEntities().chunked(two).build(),
                update.throughEntities().chunked(two).build());
        var locked = ChunkOptions.size(1).lockKeys();
        var sql = checkBoth(db, "order_id = 1", delete.chunked(locked).build(), update.chunked(locked).build());
        var selects = sql.stream().filter(q -> q.startsWith("select ") && q.contains(" right join orders ")).toList();
        assertThat(selects).hasSize(10).allSatisfy(q -> assertThat(q).contains(" is not null"));
        SqlSnapshots.assertMatches(db, "wrt-17-right-key-select", selects.stream().distinct().toList());

        UnaryOperator<Filters<ItemPatch>> after = f -> FIRST_TWO.apply(f).gt(ID, 1L);
        checkBoth(db, "order_id = 1 and id > 1", deletes.where(after).build(), updates.where(after).build());
        checkBoth(db, "order_id = 1 and id > 1", delete.chunked(two, 1L).build(), update.chunked(two, 1L).build());

        var keys = List.of(1L, 2L, 5001L, 15001L);
        String keyed = "order_id = 1 and id in (1, 2, 5001, 15001)";
        var keyedDelete = deletes.whereKeys(keys).where(FIRST_TWO);
        var keyedUpdate = updates.whereKeys(keys).where(FIRST_TWO);
        checkBoth(db, keyed, keyedDelete.build(), keyedUpdate.build());
        checkBoth(db, keyed, keyedDelete.chunked(two).build(), keyedUpdate.chunked(two).build());
    }

    // Order 2 has no items before the first select. Order 1 has four, all still matching after an update.
    private static List<String> checkBoth(TckDatabase db, String match, ModelDelete<OrderItemEntity, ItemPatch> delete,
            ModelUpdate<OrderItemEntity, ItemPatch> update) {
        return SqlSnapshots.capture(db, ds -> {
            for (boolean changing : new boolean[] {false, true}) {
                inRolledBackTransaction(ds, em -> {
                    // H2 scans the joined table per item for the unchunked OR. Keep orders 3 and 4 as controls.
                    em.createNativeQuery("delete from order_items where order_id = 2 or order_id > 4").executeUpdate();
                    var executor = ModelQueryExecutor.create(em, OrderItemEntity.class, ModelQueryConfig.defaults());
                    List<?> expected = ids(em, match);
                    List<?> kept = ids(em, "not (" + match + ")");
                    assertThat(expected).isNotEmpty();
                    if (changing) {
                        assertThat(executor.update(update)).isEqualTo(expected.size());
                        assertThat(ids(em, "quantity = 7777")).isEqualTo(expected);
                        assertThat(ids(em, "quantity <> 7777")).isEqualTo(kept);
                    } else {
                        assertThat(executor.delete(delete)).isEqualTo(expected.size());
                        assertThat(ids(em, "1 = 1")).isEqualTo(kept);
                    }
                });
            }
        });
    }

    private static List<?> ids(EntityManager em, String predicate) {
        return em.createNativeQuery("select id from order_items where " + predicate + " order by id").getResultList();
    }

    @TckTest
    void ac_wrt_60_committing_each_chunk_finishes_after_the_last_item(TckDatabase db) {
        var rows = ModelDelete.builder(ITEMS).primaryKey(PrimaryKey.of(ID))
                .where(f -> f.eq(ORDER_ID, 81001L));
        var transactions = new ChunkedWriteTest.ResourceLocal();
        var config = ModelQueryConfig.defaults().chunkTransactions(transactions);
        clearTemporaryOrder(db);
        try {
            execute(db, "insert into orders (id, customer_id, status, total, placed_at) "
                    + "select 81001, customer_id, status, total, placed_at from orders where id = 1");
            execute(db, "insert into order_items (id, order_id, product_code, quantity, unit_price) "
                    + "select id + 81000, 81001, product_code, quantity, unit_price from order_items where id <= 4");
            inRolledBackTransaction(JoinTestSupport.dataSource(db), em -> {
                List<?> kept = ids(em, "order_id <> 81001");
                var executor = ModelQueryExecutor.create(em, OrderItemEntity.class, ModelQueryConfig.defaults());
                assertThat(executor.delete(rows.build())).isEqualTo(4);
                assertThat(ids(em, "1 = 1")).isEqualTo(kept);
            });
            try (SessionFactory sessions = JoinTestSupport.sessionFactory(db)) {
                sessions.inSession(em -> {
                    List<?> kept = ids(em, "order_id <> 81001");
                    var executor = ModelQueryExecutor.create(em, OrderItemEntity.class, config);
                    var delete = rows.chunked(ChunkOptions.size(2).commitEachChunk()).build();
                    assertThat(executor.delete(delete)).isEqualTo(4);
                    assertThat(transactions.chunks).isEqualTo(3);
                    assertThat(ids(em, "1 = 1")).isEqualTo(kept);
                });
            }
        } finally {
            clearTemporaryOrder(db);
        }
    }

    private static void clearTemporaryOrder(TckDatabase db) {
        execute(db, "delete from order_items where order_id = 81001");
        execute(db, "delete from orders where id = 81001");
    }

    @TckTest
    void ac_wrt_60_composite_key_keeps_both_components_in_the_guard(TckDatabase db) {
        var nodes = TableField.root(EmbeddedNodeEntity.class);
        var parent = TableField.<EmbeddedNodeEntity, EmbeddedNodeEntity>join(nodes, "parent", RIGHT);
        var tenant = ColumnField.of(Object.class, nodes, "key.tenantId", Integer.class);
        var id = ColumnField.of(Object.class, nodes, "key.id", Long.class);
        var name = ColumnField.of(Object.class, parent, "name", String.class);
        var rows = ModelDelete.builder(nodes).primaryKey(PrimaryKey.composite(tenant, id))
                .where(f -> f.ne(name, "node-1"));
        var sql = SqlSnapshots.capture(db, ds -> {
            try (SessionFactory sessions = JoinTestSupport.sessionFactory(ds, EmbeddedNodeEntity.class)) {
                for (var delete : List.of(rows.build(), rows.chunked(ChunkOptions.size(1)).build(),
                        rows.chunked(ChunkOptions.size(2)).build())) {
                    sessions.inSession(em -> {
                        em.getTransaction().begin();
                        try {
                            List<?> kept = em.createNativeQuery("select id from composite_nodes where parent_id is null"
                                    + " or parent_id = 1 order by id").getResultList();
                            var executor = ModelQueryExecutor.create(em, EmbeddedNodeEntity.class,
                                    ModelQueryConfig.defaults());
                            assertThat(executor.delete(delete)).isEqualTo(3);
                            assertThat(em.createNativeQuery("select id from composite_nodes order by id")
                                    .getResultList()).isEqualTo(kept);
                        } finally {
                            em.getTransaction().rollback();
                        }
                    });
                }
            }
        });
        assertThat(sql).filteredOn(q -> q.startsWith("select ") && q.contains(" right join composite_nodes "))
                .isNotEmpty().allSatisfy(q -> assertThat(q)
                        .containsPattern(" where .*tenant_id is not null or \\w+\\.id is not null"));
    }

    @TckTest
    void ac_wrt_60_a_partly_null_key_still_reaches_mq2201(TckDatabase db) {
        var orders = TableField.root(OrderEntity.class);
        var customer = TableField.<OrderEntity, CustomerEntity>join(orders, "customer", RIGHT);
        var id = ColumnField.of(Object.class, orders, "id", Long.class);
        var referrer = ColumnField.of(Object.class, orders, "referrerId", Long.class);
        var country = ColumnField.of(Object.class, customer, "country", String.class);
        var status = ColumnField.of(Object.class, orders, "status", String.class);
        // As in AC-PAG-35, exercise the loop directly: the public executor rejects a non-id key earlier.
        var update = ModelUpdate.builder(orders).primaryKey(PrimaryKey.composite(id, referrer)).set(status, "NEW")
                .where(f -> f.isNotNull(country).eq(id, 1L)).chunked(ChunkOptions.size(1)).build();
        inRolledBackTransaction(JoinTestSupport.dataSource(db), em ->
                assertThatThrownBy(() -> KeysetWriteHooks.resume(em, update))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ2201)));
    }
}
