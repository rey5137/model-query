package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.hibernate.SessionFactory;

/**
 * What the body of a hand-built source is checked for, and what its constant column reads as (spec api/17 R-SRC-02,
 * R-SRC-03, R-SRC-06; D-389).
 */
class SourceKeyExecutionTest {

    static final class Body {}

    private static final TableField<OrderEntity, OrderEntity> ORDER = TableField.root(OrderEntity.class);
    private static final TableField<OrderEntity, OrderItemEntity> ITEMS =
            TableField.join(ORDER, "items", JoinType.LEFT);
    private static final OrderedColumnField<Body, OrderEntity, Long> ID =
            ColumnField.of(Body.class, ORDER, "id", Long.class).named("id");
    private static final OrderedColumnField<Body, OrderItemEntity, Integer> QUANTITY =
            ColumnField.of(Body.class, ITEMS, "quantity", Integer.class).named("quantity");
    private static final TableField<Body, Body> BODY = TableField.source(Body.class);

    @TckTest
    void ac_src_90_an_ungrouped_field_across_a_to_many_join_is_mq1906_before_any_statement(TckDatabase db)
            throws SQLException {
        var source = SourceQuery.builder(Body.class, ORDER, SelectSet.of(ID, QUANTITY), PrimaryKey.of(ID))
                .where(f -> f.lte(ID, 20L)).build();
        var query = read(source, ColumnField.over(String.class, BODY, QUANTITY)).build();
        List<String> sql = SqlSnapshots.capture(db, ds -> {
            try (SessionFactory factory = JoinTestSupport.sessionFactory(ds)) {
                factory.inSession(em -> {
                    var executor = ModelQueryExecutor.create(em, Body.class, ModelQueryConfig.defaults());
                    for (Runnable call : List.<Runnable>of(() -> executor.list(query, Limit.unlimited()),
                            () -> executor.count(query))) {
                        assertThatThrownBy(call::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                        failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1906))
                                .hasMessageContaining("Body: a field crosses the to-many join items");
                    }
                });
            }
        });
        assertThat(sql).isEmpty();
    }

    @TckTest
    void ac_src_90_a_grouped_source_aggregates_over_a_to_many_and_a_field_reads_a_to_one(TckDatabase db)
            throws SQLException {
        var most = Agg.max(QUANTITY).named("most");
        var grouped = SourceQuery.builder(Body.class, ORDER, SelectSet.of(ID, most), PrimaryKey.of(ID),
                SelectSet.of(ID)).where(f -> f.lte(ID, 20L)).build();
        assertThat(rows(db, read(grouped, ColumnField.over(String.class, BODY, most)))).isNotEmpty()
                .isEqualTo(SourceJoinExecutionTest.rows(db, "select o.id, max(i.quantity) from orders o "
                        + "left join order_items i on i.order_id = o.id "
                        + "where o.id <= 20 group by o.id order by o.id"));

        var customer = ColumnField.of(Body.class, TableField.join(ORDER, "customer", JoinType.LEFT), "name",
                String.class).named("customer");
        var toOne = SourceQuery.builder(Body.class, ORDER, SelectSet.of(ID, customer), PrimaryKey.of(ID))
                .where(f -> f.lte(ID, 20L)).build();
        assertThat(rows(db, read(toOne, ColumnField.over(String.class, BODY, customer)))).hasSize(20)
                .isEqualTo(SourceJoinExecutionTest.rows(db, "select o.id, c.name from orders o "
                        + "left join customers c on c.id = o.customer_id where o.id <= 20 order by o.id"));
    }

    /** The discriminator is named as an attribute of the entity: each constant reads what it stands for. */
    @TckTest
    void ac_src_91_the_outer_query_filters_the_discriminator_and_the_body_the_entitys_own_attribute(TckDatabase db)
            throws SQLException {
        var branch = ColumnField.of(Body.class, ORDER, "status", String.class).named("status");
        var stored = ColumnField.of(Body.class, ORDER, "status", String.class);
        var source = SourceQuery.builder(Body.class, ORDER, SelectSet.of(branch, ID),
                PrimaryKey.composite(branch, ID)).discriminator(branch, "ORDER");

        assertThatThrownBy(() -> source.where(f -> f.eq(branch, "ORDER")).build())
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ1904));

        var outerBranch = ColumnField.over(String.class, BODY, branch);
        var paid = source.where(f -> f.eq(stored, "PAID").lte(ID, 200L)).build();
        var query = read(paid, outerBranch).where(f -> f.eq(outerBranch, "ORDER"));
        assertThat(rows(db, query)).isNotEmpty().isEqualTo(SourceJoinExecutionTest.rows(db,
                "select id, 'ORDER' from orders where status = 'PAID' and id <= 200 order by id"));
        var other = read(paid, outerBranch).where(f -> f.eq(outerBranch, "PAID"));
        assertThat(rows(db, other)).isEmpty();
    }

    @TckTest
    void ac_src_91_a_generated_window_ranks_by_the_entitys_attribute_and_not_by_the_discriminator(TckDatabase db)
            throws SQLException {
        var root = TableField.source(StatusRankedOrder.class);
        var id = ColumnField.over(String.class, root, QStatusRankedOrder.ID);
        List<OrderedColumnField<String, StatusRankedOrder, ?>> columns = List.of(id,
                ColumnField.over(String.class, root, QStatusRankedOrder.STATUS),
                ColumnField.over(String.class, root, QStatusRankedOrder.RANK),
                ColumnField.over(String.class, root, QStatusRankedOrder.POSITION),
                ColumnField.over(String.class, root, QStatusRankedOrder.PREVIOUS));
        var query = ModelQuery.builder(root, row -> columns.stream().map(column -> String.valueOf(row.get(column)))
                        .collect(Collectors.joining("|")),
                QStatusRankedOrder.source().where(f -> f.lte(QStatusRankedOrder.ID, 200L)).build())
                .select(SelectSet.of(columns.get(0), columns.get(1), columns.get(2), columns.get(3), columns.get(4)))
                .primaryKey(PrimaryKey.of(id)).orderBy(id.asc()).build();
        List<String> rows = new ArrayList<>();
        try (SessionFactory factory = JoinTestSupport.sessionFactory(db)) {
            factory.inSession(em -> rows.addAll(ModelQueryExecutor.create(em, StatusRankedOrder.class,
                    ModelQueryConfig.defaults()).list(query, Limit.unlimited())));
        }

        assertThat(rows).hasSizeGreaterThan(100).isEqualTo(SourceJoinExecutionTest.rows(db,
                "select id, 'ORDER', rank() over (order by status), rank() over (partition by status order by id), "
                        + "coalesce(lag(status) over (order by id), status) from orders where id <= 200 order by id"));
        // By the constant every row would rank 1.
        assertThat(rows.stream().map(row -> row.split("\\|")[2]).distinct().count()).isGreaterThan(1);
    }

    @TckTest
    void ac_src_91_a_having_counts_the_entitys_own_attribute_beside_the_discriminator(TckDatabase db)
            throws SQLException {
        var branch = ColumnField.of(Body.class, ORDER, "status", String.class).named("status");
        var stored = ColumnField.of(Body.class, ORDER, "status", String.class);
        var vip = ColumnField.of(Body.class, TableField.join(ORDER, "customer", JoinType.INNER), "vip",
                Boolean.class).named("vip");
        var statuses = Agg.countDistinct(stored).named("statuses");
        var source = SourceQuery.builder(Body.class, ORDER, SelectSet.of(branch, vip, statuses),
                PrimaryKey.composite(branch, vip), SelectSet.of(vip)).discriminator(branch, "ORDER")
                .where(f -> f.lte(ID, 10L)).having(h -> h.gt(statuses, 1L)).build();
        var outerVip = ColumnField.over(String.class, BODY, vip);
        var outerStatuses = ColumnField.over(String.class, BODY, statuses);
        var query = ModelQuery.builder(BODY, row -> row.get(outerVip) + "|" + row.get(outerStatuses), source)
                .select(SelectSet.of(outerVip, outerStatuses)).orderBy(outerVip.asc());

        // Of the first ten orders one is a VIP's, so that group holds a single status and the clause drops it.
        assertThat(rows(db, query)).containsExactly("false|4");
        assertThat(SourceJoinExecutionTest.rows(db, "select count(distinct o.status) from orders o "
                + "join customers c on c.id = o.customer_id where o.id <= 10 group by c.vip "
                + "order by count(distinct o.status)")).containsExactly("1", "4");
    }

    /** Each row of {@code source}, by id, as {@code id|column}. */
    private static ModelQuery.Builder<Body, Long, String> read(SourceQuery<Body> source,
            ColumnField<String, Body, ?> column) {
        var id = ColumnField.over(String.class, BODY, ID);
        return ModelQuery.builder(BODY, row -> row.get(id) + "|" + row.get(column),
                source).select(SelectSet.of(id, column)).primaryKey(PrimaryKey.of(id)).orderBy(id.asc());
    }

    private static void withExecutor(TckDatabase db, Consumer<ModelQueryExecutor<Body>> work) {
        try (SessionFactory factory = JoinTestSupport.sessionFactory(db)) {
            factory.inSession(em -> work.accept(
                    ModelQueryExecutor.create(em, Body.class, ModelQueryConfig.defaults())));
        }
    }

    private static List<String> rows(TckDatabase db, ModelQuery.Builder<Body, ?, String> query) {
        List<String> rows = new ArrayList<>();
        withExecutor(db, executor -> rows.addAll(executor.list(query.build(), Limit.unlimited())));
        return rows;
    }
}
