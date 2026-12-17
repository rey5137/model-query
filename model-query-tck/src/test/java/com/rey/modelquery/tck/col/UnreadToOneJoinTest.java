package com.rey.modelquery.tck.col;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckFixture;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;

/**
 * An ordinary to-one join nothing in the statement reads is not rendered: the count and the primary-key-first key step
 * keep a {@code LEFT} join their selection needed in the Criteria statement, and Hibernate omits it from the SQL on
 * every Tier-1 vendor, while an {@code INNER} join, which can change the rows, stays in the count (spec engine/20
 * R-EXE-05, api/11 R-QRY-09, D-315). The library relies on that, so this test fails if a provider renders the join.
 */
class UnreadToOneJoinTest {

    record Row(Long id, String customerName) {}

    private static final TableField<OrderEntity, OrderEntity> ORDERS = TableField.root(OrderEntity.class);
    private static final TableField<OrderEntity, CustomerEntity> LEFT_CUSTOMER =
            TableField.join(ORDERS, "customer", JoinType.LEFT);
    private static final TableField<OrderEntity, CustomerEntity> INNER_CUSTOMER =
            TableField.join(ORDERS, "customer", JoinType.INNER);
    private static final ColumnField<Row, OrderEntity, Long> ID = ColumnField.of(Row.class, ORDERS, "id", Long.class);
    private static final ColumnField<Row, CustomerEntity, String> LEFT_NAME =
            ColumnField.of(Row.class, LEFT_CUSTOMER, "name", String.class);
    private static final ColumnField<Row, CustomerEntity, String> INNER_NAME =
            ColumnField.of(Row.class, INNER_CUSTOMER, "name", String.class);

    private static final ModelQuery<OrderEntity, Long, Row> LEFT_MODEL =
            ModelQuery.builder(ORDERS, row -> new Row(row.get(ID), row.get(LEFT_NAME)))
                    .select(SelectSet.of(ID, LEFT_NAME))
                    .primaryKey(PrimaryKey.of(ID))
                    .orderBy(ID.asc())
                    .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0))
                    .build();
    private static final ModelQuery<OrderEntity, Long, Row> INNER_MODEL =
            ModelQuery.builder(ORDERS, row -> new Row(row.get(ID), row.get(INNER_NAME)))
                    .select(SelectSet.of(ID, INNER_NAME))
                    .primaryKey(PrimaryKey.of(ID))
                    .build();

    @TckTest
    void ac_exe_31_a_count_omits_the_left_join_to_a_target_only_the_selection_read(TckDatabase db) {
        long[] counted = new long[1];
        List<String> sql = SqlSnapshots.assertMatches(db, "exe-31-count", ds -> withExecutor(ds,
                executor -> counted[0] = executor.count(LEFT_MODEL)));
        assertThat(counted[0]).isEqualTo(TckFixture.ORDERS);
        assertThat(sql).hasSize(1).allSatisfy(statement -> assertThat(statement)
                .contains("count(").doesNotContain("customers"));
    }

    @TckTest
    void ac_exe_31_a_primary_key_first_key_step_omits_the_left_join_and_the_row_step_reads_it(TckDatabase db) {
        List<Row> content = new ArrayList<>();
        List<String> sql = SqlSnapshots.assertMatches(db, "exe-31-key-first", ds -> withExecutor(ds,
                executor -> content.addAll(executor.page(LEFT_MODEL, PageSpec.of(1, 4), CountMode.NO_COUNT)
                        .content())));
        assertThat(content).hasSize(4).allSatisfy(row -> assertThat(row.customerName()).isNotNull());
        assertThat(sql).hasSize(2);
        assertThat(sql.get(0)).doesNotContain("customers");
        assertThat(sql.get(1)).contains("left join customers");
    }

    @TckTest
    void ac_exe_31_a_count_keeps_an_inner_join_to_the_target(TckDatabase db) {
        long[] counted = new long[1];
        List<String> sql = SqlSnapshots.assertMatches(db, "exe-31-inner-count", ds -> withExecutor(ds,
                executor -> counted[0] = executor.count(INNER_MODEL)));
        assertThat(counted[0]).isEqualTo(TckFixture.ORDERS);
        assertThat(sql).hasSize(1).allSatisfy(statement -> assertThat(statement)
                .contains("join customers").doesNotContain("left join"));
    }

    private static void withExecutor(DataSource ds, Consumer<ModelQueryExecutor<OrderEntity>> work) {
        try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
            sf.inSession(em -> work.accept(
                    ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults())));
        }
    }
}
