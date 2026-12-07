package com.rey.modelquery.tck.fch;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.CHILD_KEY_WITHOUT_JOIN;
import static com.rey.modelquery.tck.fch.FetchTestSupport.grouped;
import static com.rey.modelquery.tck.fch.FetchTestSupport.withExecutor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.JoinType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * A child whose foreign key is the id of a plain to-one join matches the child's own foreign-key column and makes no
 * join, unless another clause of the child statement uses the join; a join with an {@code on(...)} condition keeps
 * its join (spec api/15 R-FCH-04, D-266; AC-FCH-04). The join is skipped only when the parent's key column is the
 * root id of the joined entity, so every key is a row of it the parent read saw; a key carried by another column keeps
 * the join (D-271).
 */
class ChildJoinKeyTest {

    record Buyer(Long id, List<Placed> orders) {}

    record Placed(Long id, String status, String email) {}

    private static final TableField<CustomerEntity, CustomerEntity> CUSTOMERS =
            TableField.root(CustomerEntity.class);
    private static final ColumnField<Buyer, CustomerEntity, Long> BUYER_ID =
            ColumnField.of(Buyer.class, CUSTOMERS, "id", Long.class);

    private static final TableField<OrderEntity, OrderEntity> ORDERS = TableField.root(OrderEntity.class);
    private static final ColumnField<Placed, OrderEntity, Long> ORDER_ID =
            ColumnField.of(Placed.class, ORDERS, "id", Long.class);
    private static final ColumnField<Placed, OrderEntity, String> ORDER_STATUS =
            ColumnField.of(Placed.class, ORDERS, "status", String.class);

    private static final TableField<OrderItemEntity, OrderItemEntity> ITEMS = TableField.root(OrderItemEntity.class);
    private static final ColumnField<Placed, OrderItemEntity, Long> ITEM_ID =
            ColumnField.of(Placed.class, ITEMS, "id", Long.class);

    /** The orders of customers 1 to 5 by customer, in id order. */
    private static Map<Long, List<Long>> expected(TckDatabase db) {
        return grouped(db, "SELECT customer_id, id FROM orders WHERE customer_id <= 5 ORDER BY id");
    }

    /** The child field of {@code BUYERS}, matched on {@code customer.id} through {@code customer}. */
    private static ChildField<Buyer, Placed> orders(TableField<OrderEntity, CustomerEntity> customer,
            SelectField<Placed, ?>... extra) {
        ColumnField<Placed, CustomerEntity, Long> key = ColumnField.of(Placed.class, customer, "id", Long.class);
        Supplier<ModelQuery.Builder<?, ?, Placed>> query = () -> ModelQuery
                .builder(ORDERS, row -> new Placed(row.get(ORDER_ID), row.get(ORDER_STATUS), null))
                .primaryKey(PrimaryKey.of(ORDER_ID));
        return child(key, query);
    }

    private static ChildField<Buyer, Placed> child(ColumnField<Placed, ?, Long> key,
            Supplier<ModelQuery.Builder<?, ?, Placed>> query) {
        return new ChildField<>() {
            @Override
            public String name() {
                return "orders";
            }

            @Override
            public ColumnField<Buyer, ?, ?> key() {
                return BUYER_ID;
            }

            @Override
            public Optional<ColumnField<Placed, ?, ?>> foreignKey() {
                return Optional.of(key);
            }

            @Override
            public Optional<TableField<?, ?>> through() {
                return Optional.empty();
            }

            @Override
            public boolean isToMany() {
                return true;
            }

            @Override
            public ModelQuery.Builder<?, ?, Placed> query() {
                return query.get();
            }

            @Override
            public Buyer with(Buyer parent, List<Placed> children) {
                return new Buyer(parent.id(), children);
            }
        };
    }

    @SafeVarargs
    private static ModelQuery<CustomerEntity, Long, Buyer> buyers(ChildField<Buyer, Placed> child,
            SelectField<Placed, ?>... selected) {
        SelectSet<Placed> select = SelectSet.of(selected);
        return ModelQuery.builder(CUSTOMERS, row -> new Buyer(row.get(BUYER_ID), List.of()))
                .primaryKey(PrimaryKey.of(BUYER_ID)).where(f -> f.lte(BUYER_ID, 5L)).orderBy(BUYER_ID.asc())
                .fetch(FetchPlan.of(SelectSet.of(BUYER_ID)).child(child, FetchPlan.of(select))).build();
    }

    private static Map<Long, List<Long>> loaded(List<Buyer> rows) {
        var result = new LinkedHashMap<Long, List<Long>>();
        for (Buyer buyer : rows) {
            if (!buyer.orders().isEmpty()) {
                result.put(buyer.id(), buyer.orders().stream().map(Placed::id).toList());
            }
        }
        return result;
    }

    /** The statements the executor ran for {@code query}, and the buyers it returned in {@code into}. */
    private static List<String> run(TckDatabase db, ModelQuery<CustomerEntity, Long, Buyer> query,
            List<Buyer> into) {
        return SqlSnapshots.capture(db, ds -> withExecutor(ds, CustomerEntity.class,
                executor -> into.addAll(executor.list(query, Limit.unlimited()))));
    }

    @TckTest
    void ac_qa_09_child_key_joins_parent_only_in_the_reference_executor(TckDatabase db) {
        TableField<OrderEntity, CustomerEntity> join = TableField.join(ORDERS, "customer", JoinType.LEFT);
        var q = buyers(orders(join), ORDER_ID, ORDER_STATUS);
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, CustomerEntity.class, executor -> {
            var reference = DifferentialHooks.reference(executor, CHILD_KEY_WITHOUT_JOIN);
            var buyers = executor.list(q, Limit.unlimited());
            assertThat(loaded(buyers)).isNotEmpty().isEqualTo(expected(db));
            assertThat(reference.list(q, Limit.unlimited())).isEqualTo(buyers);
            assertThat(executor.list(q, Limit.unlimited())).isEqualTo(buyers);
        }));
        assertThat(sql).hasSize(6);
        assertThat(sql.get(1)).doesNotContain(" join ").contains("customer_id in");
        assertThat(sql.get(3)).contains(" join customers ");
        assertThat(sql.get(5)).isEqualTo(sql.get(1));
    }

    @TckTest
    void ac_qa_09_child_build_preflights_the_reference_after_default_cache_warmup(TckDatabase db) {
        TableField<OrderEntity, CustomerEntity> join = TableField.join(ORDERS, "customer", JoinType.LEFT);
        var key = ColumnField.of(Placed.class, join, "id", Long.class);
        Supplier<ModelQuery.Builder<?, ?, Placed>> childQuery = () -> ModelQuery
                .builder(ORDERS, row -> new Placed(row.get(ORDER_ID), row.get(ORDER_STATUS), null))
                .primaryKey(PrimaryKey.of(ORDER_ID)).customize((spec, joins, query, cb, phase) -> {
                    if (query.getRoots().stream().anyMatch(root -> !root.getJoins().isEmpty())) {
                        query.where(cb.equal(cb.parameter(Long.class, "joinBind"), 1L));
                    }
                });
        var config = ModelQueryConfig.defaults().vendorProfiles(List.of(FetchTestSupport.limited(db, 100, 1)));
        var cold = buyers(child(key, childQuery), ORDER_ID, ORDER_STATUS);
        var warm = buyers(child(key, childQuery), ORDER_ID, ORDER_STATUS);
        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, CustomerEntity.class, config, executor -> {
            var reference = DifferentialHooks.reference(executor, CHILD_KEY_WITHOUT_JOIN);
            assertThatThrownBy(() -> reference.list(cold, Limit.of(0)))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1307));
            assertThat(executor.list(warm, Limit.of(0))).isEmpty();
            assertThatThrownBy(() -> reference.list(warm, Limit.of(0)))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1307));
        }));
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_fch_04_a_child_keyed_on_a_left_to_one_join_id_matches_its_foreign_key_without_the_join(TckDatabase db) {
        TableField<OrderEntity, CustomerEntity> join = TableField.join(ORDERS, "customer", JoinType.LEFT);
        var rows = new java.util.ArrayList<Buyer>();

        List<String> sql = run(db, buyers(orders(join), ORDER_ID, ORDER_STATUS), rows);

        assertThat(sql).hasSize(2);
        assertThat(sql.get(1).toLowerCase()).doesNotContain(" join ").contains("customer_id in");
        assertThat(loaded(rows)).isNotEmpty().isEqualTo(expected(db));
    }

    @TckTest
    void ac_fch_04_a_child_keyed_on_an_inner_to_one_join_id_matches_its_foreign_key_without_the_join(TckDatabase db) {
        TableField<OrderEntity, CustomerEntity> join = TableField.join(ORDERS, "customer", JoinType.INNER);
        var rows = new java.util.ArrayList<Buyer>();

        List<String> sql = run(db, buyers(orders(join), ORDER_ID, ORDER_STATUS), rows);

        assertThat(sql).hasSize(2);
        assertThat(sql.get(1).toLowerCase()).doesNotContain(" join ").contains("customer_id in");
        assertThat(loaded(rows)).isNotEmpty().isEqualTo(expected(db));
    }

    @TckTest
    void ac_fch_04_a_child_that_also_reads_a_column_of_the_key_join_keeps_the_join(TckDatabase db) {
        TableField<OrderEntity, CustomerEntity> join = TableField.join(ORDERS, "customer", JoinType.LEFT);
        ColumnField<Placed, CustomerEntity, String> email = ColumnField.of(Placed.class, join, "email", String.class);
        var rows = new java.util.ArrayList<Buyer>();

        List<String> sql = run(db, buyers(orders(join), ORDER_ID, email), rows);

        assertThat(sql).hasSize(2);
        assertThat(sql.get(1).toLowerCase()).contains(" join ");
        assertThat(loaded(rows)).isNotEmpty().isEqualTo(expected(db));
    }

    @TckTest
    void ac_fch_04_a_child_filtered_on_a_column_of_the_key_join_keeps_the_join(TckDatabase db) {
        TableField<OrderEntity, CustomerEntity> join = TableField.join(ORDERS, "customer", JoinType.LEFT);
        ColumnField<Placed, CustomerEntity, String> email = ColumnField.of(Placed.class, join, "email", String.class);
        var plan = FetchPlan.of(SelectSet.of(BUYER_ID)).child(orders(join), FetchPlan.of(SelectSet.of(ORDER_ID)),
                child -> child.where(f -> f.isNotNull(email)));
        var query = ModelQuery.builder(CUSTOMERS, row -> new Buyer(row.get(BUYER_ID), List.<Placed>of()))
                .primaryKey(PrimaryKey.of(BUYER_ID)).where(f -> f.lte(BUYER_ID, 5L)).orderBy(BUYER_ID.asc())
                .fetch(plan).build();
        var rows = new java.util.ArrayList<Buyer>();

        List<String> sql = run(db, query, rows);

        assertThat(sql).hasSize(2);
        assertThat(sql.get(1).toLowerCase()).contains(" join ");
        assertThat(loaded(rows)).isNotEmpty().isEqualTo(expected(db));
    }

    @TckTest
    void ac_fch_04_a_child_keyed_through_a_join_with_an_on_condition_keeps_the_join(TckDatabase db) {
        TableField<OrderEntity, CustomerEntity> join = TableField
                .<OrderEntity, CustomerEntity>join(ORDERS, "customer", JoinType.LEFT).as("c")
                .on((from, cb) -> cb.isNotNull(from.get("id")));
        var rows = new java.util.ArrayList<Buyer>();

        List<String> sql = run(db, buyers(orders(join), ORDER_ID, ORDER_STATUS), rows);

        assertThat(sql).hasSize(2);
        assertThat(sql.get(1).toLowerCase()).contains(" join ");
        assertThat(loaded(rows)).isNotEmpty().isEqualTo(expected(db));
    }

    private static ChildField<Buyer, Placed> items(TableField<OrderItemEntity, OrderEntity> order) {
        TableField<OrderEntity, CustomerEntity> customer = TableField.join(order, "customer", JoinType.LEFT);
        ColumnField<Placed, CustomerEntity, Long> key = ColumnField.of(Placed.class, customer, "id", Long.class);
        return child(key, () -> ModelQuery.builder(ITEMS, row -> new Placed(row.get(ITEM_ID), null, null))
                .primaryKey(PrimaryKey.of(ITEM_ID)));
    }

    @TckTest
    void ac_fch_04_a_child_keyed_through_two_plain_joins_only_joins_the_middle_table(TckDatabase db) {
        TableField<OrderItemEntity, OrderEntity> order = TableField.join(ITEMS, "order", JoinType.LEFT);
        var rows = new java.util.ArrayList<Buyer>();

        List<String> sql = run(db, buyers(items(order), ITEM_ID), rows);

        assertThat(sql).hasSize(2);
        assertThat(sql.get(1).toLowerCase()).contains(" join orders ", "customer_id in")
                .doesNotContain(" join customers ");
        assertThat(loaded(rows)).isNotEmpty().isEqualTo(grouped(db,
                "SELECT o.customer_id, i.id FROM order_items i JOIN orders o ON o.id = i.order_id "
                        + "WHERE o.customer_id <= 5 ORDER BY i.id"));
    }

    @TckTest
    void ac_fch_04_a_bound_filter_on_the_key_join_keeps_the_join_and_its_filter(TckDatabase db) {
        TableField<OrderEntity, CustomerEntity> join = TableField.join(ORDERS, "customer", JoinType.LEFT);
        ColumnField<Placed, CustomerEntity, Long> key = ColumnField.of(Placed.class, join, "id", Long.class);
        var filtered = child(key, () -> ModelQuery.builder(ORDERS,
                        row -> new Placed(row.get(ORDER_ID), null, null))
                .primaryKey(PrimaryKey.of(ORDER_ID)).joinFilter(join, f -> f.lte(key, 3L)));
        var query = buyers(filtered, ORDER_ID);
        var rows = new java.util.ArrayList<Buyer>();

        List<String> sql = run(db, query, rows);

        assertThat(sql).hasSize(2);
        assertThat(sql.get(1).toLowerCase()).contains(" join customers ", " on ", "<=?");
        assertThat(loaded(rows)).isNotEmpty().isEqualTo(grouped(db,
                "SELECT customer_id, id FROM orders WHERE customer_id <= 3 ORDER BY id"));
    }

    @TckTest
    void ac_fch_04_an_on_condition_on_the_key_joins_ancestor_is_kept(TckDatabase db) {
        TableField<OrderItemEntity, OrderEntity> order = TableField
                .<OrderItemEntity, OrderEntity>join(ITEMS, "order", JoinType.LEFT).as("o")
                .on((from, cb) -> cb.gt(from.<Long>get("id"), 100L));
        var rows = new java.util.ArrayList<Buyer>();

        List<String> sql = run(db, buyers(items(order), ITEM_ID), rows);

        assertThat(sql).hasSize(2);
        assertThat(sql.get(1).toLowerCase()).contains(" join orders ", " on ", ">", "customer_id in")
                .doesNotContain(" join customers ");
        assertThat(loaded(rows)).isNotEmpty().isEqualTo(grouped(db,
                "SELECT o.customer_id, i.id FROM order_items i JOIN orders o ON o.id = i.order_id AND o.id > 100 "
                        + "WHERE o.customer_id <= 5 ORDER BY i.id"));
    }

    record Referral(Long id, Long referrer, List<Placed> referred) {}

    private static final ColumnField<Referral, OrderEntity, Long> REFERRAL_ID =
            ColumnField.of(Referral.class, ORDERS, "id", Long.class);
    private static final ColumnField<Referral, OrderEntity, Long> REFERRAL_CARRIER =
            ColumnField.of(Referral.class, ORDERS, "referrerId", Long.class);

    @TckTest
    void ac_fch_04_a_key_carried_by_another_column_keeps_the_join(TckDatabase db) {
        TableField<OrderEntity, CustomerEntity> join = TableField.join(ORDERS, "referrer", JoinType.LEFT);
        ColumnField<Placed, CustomerEntity, Long> key = ColumnField.of(Placed.class, join, "id", Long.class);
        var referred = new ChildField<Referral, Placed>() {
            @Override
            public String name() {
                return "referred";
            }

            @Override
            public ColumnField<Referral, ?, ?> key() {
                return REFERRAL_CARRIER;
            }

            @Override
            public Optional<ColumnField<Placed, ?, ?>> foreignKey() {
                return Optional.of(key);
            }

            @Override
            public Optional<TableField<?, ?>> through() {
                return Optional.empty();
            }

            @Override
            public boolean isToMany() {
                return true;
            }

            @Override
            public ModelQuery.Builder<?, ?, Placed> query() {
                return ModelQuery.builder(ORDERS, row -> new Placed(row.get(ORDER_ID), null, null))
                        .primaryKey(PrimaryKey.of(ORDER_ID));
            }

            @Override
            public Referral with(Referral parent, List<Placed> children) {
                return new Referral(parent.id(), parent.referrer(), children);
            }
        };
        var query = ModelQuery.builder(ORDERS,
                        row -> new Referral(row.get(REFERRAL_ID), row.get(REFERRAL_CARRIER), List.of()))
                .primaryKey(PrimaryKey.of(REFERRAL_ID)).where(f -> f.lte(REFERRAL_ID, 20L))
                .orderBy(REFERRAL_ID.asc())
                .fetch(FetchPlan.of(SelectSet.of(REFERRAL_ID, REFERRAL_CARRIER))
                        .child(referred, FetchPlan.of(SelectSet.of(ORDER_ID))))
                .build();
        var rows = new java.util.ArrayList<Referral>();

        List<String> sql = SqlSnapshots.capture(db, ds -> withExecutor(ds, OrderEntity.class,
                executor -> rows.addAll(executor.list(query, Limit.unlimited()))));

        assertThat(sql).hasSize(2);
        assertThat(sql.get(1).toLowerCase()).contains(" join customers ");
        var keys = rows.stream().map(Referral::referrer).filter(java.util.Objects::nonNull).distinct().toList();
        assertThat(keys).isNotEmpty();
        var expected = grouped(db, "SELECT referrer_id, id FROM orders WHERE referrer_id IS NOT NULL ORDER BY id");
        for (Referral row : rows) {
            assertThat(row.referred().stream().map(Placed::id).toList()).as("order %s", row.id())
                    .isEqualTo(row.referrer() == null ? List.of() : expected.getOrDefault(row.referrer(), List.of()));
        }
    }
}
