package com.rey.modelquery.tck.col;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.WindowField;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.exe.EmbeddedNodeEntity;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckFixture;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/**
 * The separate count can drop an unread LEFT path before rendering. The primary-key-first key step still
 * relies on Hibernate to omit it from SQL (R-EXE-05, R-QRY-09, D-315, D-437).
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

    private static final TableField<OrderEntity, CustomerEntity> REFERRER =
            TableField.join(ORDERS, "referrer", JoinType.LEFT);
    private static final ColumnField<Row, CustomerEntity, String> NAME =
            ColumnField.of(Row.class, REFERRER, "name", String.class);
    private static final String FIRST = "Customer 0034";
    private static final String LEFT = "LEFT referrer";
    private static final String CUSTOMER_JOIN = "left join customers";

    /** Among orders 1 to 9 only 3, 6 and 9 have referrers. Order 3 refers to customer 34. */
    @TckTest
    void ac_src_96_filters_recreate_their_own_joins_and_reuse_the_required_inner_join(TckDatabase db) {
        TableField<OrderEntity, CustomerEntity> inner = TableField.join(ORDERS, "referrer", JoinType.INNER);
        var required = ColumnField.of(Row.class, inner, "name", String.class).named("required");
        var selected = ModelQuery.builder(ORDERS, row -> new Row(row.get(ID), row.get(NAME)))
                .select(SelectSet.of(ID, NAME));
        withCounts(db, c -> {
            c.check("plain", selected.where(f -> f.lt(ID, 10L).eq(NAME, FIRST)), 1, LEFT, CUSTOMER_JOIN);
            c.check("or", selected.where(f -> f.lt(ID, 10L).or(a -> a.eq(ID, 1L), b -> b.eq(required, FIRST))),
                    2, LEFT, CUSTOMER_JOIN);
            c.check("not", selected.where(f -> f.lt(ID, 10L).not(n -> n.eq(required, FIRST))),
                    2, LEFT, CUSTOMER_JOIN);
            var exists = selected.where(f -> f.lt(ID, 10L).exists(REFERRER, e -> e.eq(NAME, FIRST)));
            assertThat(c.check("exists", exists, 1, "")).contains("exists(", "customers");
            var both = selected.select(SelectSet.of(ID, NAME, required))
                    .where(f -> f.lt(ID, 10L).or(a -> a.eq(ID, 1L), b -> b.eq(required, FIRST)));
            c.check("both join types", both, 1, "INNER referrer", "join customers");
            var filtered = selected.where(f -> f.lt(ID, 10L)).joinFilter(REFERRER, f -> f.eq(NAME, FIRST));
            c.check("join filter", filtered, 9, LEFT, CUSTOMER_JOIN);
        });
    }

    @TckTest
    void ac_src_96_a_filter_only_collection_counts_once_but_selected_children_count_as_rows(TckDatabase db) {
        TableField<CustomerEntity, OrderEntity> orders = TableField.join(REFERRER, "orders", JoinType.LEFT);
        var child = ColumnField.of(Row.class, orders, "id", Long.class).named("childId");
        var query = ModelQuery.builder(ORDERS, row -> new Row(row.get(ID), row.get(NAME)))
                .select(SelectSet.of(ID, NAME)).where(f -> f.lt(ID, 10L).gt(child, 0L));
        withCounts(db, c -> {
            // Each of the three referrers has five orders.
            assertThat(c.check("semi", query, 3, "", CUSTOMER_JOIN, "left join orders")).contains("exists(");
            var rows = query.select(SelectSet.of(ID, NAME, child));
            assertThat(c.check("rows", rows, 15, LEFT, CUSTOMER_JOIN, "left join orders"))
                    .doesNotContain("exists(", "distinct");
        });
    }

    @TckTest
    void ac_src_96_selection_and_order_drop_only_plain_columns(TckDatabase db) {
        var id = ColumnField.of(Row.class, REFERRER, "id", Long.class).named("referrerId");
        var expression = Expr.concat(NAME, "!");
        var window = WindowField.of(Row.class, WindowFunction.ROW_NUMBER, Long.class, null,
                List.of(NAME), List.of(ID.asc()), WindowFrame.NONE);
        var base = ModelQuery.builder(ORDERS, row -> new Row(null, null)).where(f -> f.lt(ID, 10L));
        withCounts(db, c -> {
            c.check("empty", base.select(SelectSet.of(NAME)), 9, "");
            c.check("order only", base.select(SelectSet.of(ID)).orderBy(NAME.asc()), 9, "");
            c.check("joined id", base.select(SelectSet.of(ID, id)), 9, "");
            c.check("expression", base.select(SelectSet.of(NAME, expression)), 9, LEFT);
            c.check("window", base.select(SelectSet.of(NAME, window)), 9, LEFT);
        });
    }

    @TckTest
    void ac_src_96_missing_targets_inverse_one_to_one_and_embedded_ids(TckDatabase db) {
        var cards = TableField.root(CardEntity.class);
        TableField<CardEntity, CustomerEntity> issuer = TableField.join(cards, "issuer", JoinType.LEFT);
        var issuerName = ColumnField.of(Row.class, issuer, "name", String.class);
        var issuerId = ColumnField.of(Row.class, cards, "issuer", Long.class);
        var holders = TableField.root(CardHolderEntity.class);
        TableField<CardHolderEntity, CardEntity> card = TableField.join(holders, "card", JoinType.LEFT);
        var cardId = ColumnField.of(Row.class, card, "id", Long.class);
        var nodes = TableField.root(EmbeddedNodeEntity.class);
        TableField<EmbeddedNodeEntity, EmbeddedNodeEntity> parent = TableField.join(nodes, "parent", JoinType.LEFT);
        var parentId = ColumnField.of(Row.class, parent, "key.id", Long.class);
        withCounts(db, c -> {
            c.check("missing and null issuer", ModelQuery.builder(cards, r -> new Row(null, r.get(issuerName)))
                    .select(SelectSet.of(issuerName)), TckFixture.CARDS, "");
            c.check("association id", ModelQuery.builder(cards, r -> new Row(r.get(issuerId), null))
                    .select(SelectSet.of(issuerId)), TckFixture.CARDS, "LEFT issuer");
            c.check("mappedBy", ModelQuery.builder(holders, r -> new Row(r.get(cardId), null))
                    .select(SelectSet.of(cardId)), TckFixture.CARD_HOLDERS, "");
            c.check("embedded id", ModelQuery.builder(nodes, r -> new Row(r.get(parentId), null))
                    .select(SelectSet.of(parentId)), TckFixture.COMPOSITE_TREE_NODES, "");
        }, EmbeddedNodeEntity.class);
    }

    private static void withCounts(TckDatabase db, Consumer<Counts> work, Class<?>... extra) {
        var sql = new ArrayList<String>();
        StatementInspector inspector = statement -> {
            sql.add(statement);
            return statement;
        };
        try (var factory = JoinTestSupport.sessionFactory(db, extra);
                var session = factory.withOptions().statementInspector(inspector).openSession()) {
            work.accept(new Counts(session, sql));
        }
    }

    private record Counts(Session session, List<String> sql) {
        private static final Pattern JOIN = Pattern.compile("\\b(?:left |right |inner )?join \\w+");

        <E> String check(String label, ModelQuery.Builder<E, ?, Row> builder, int expected, String rootJoin,
                String... joins) {
            var query = builder.build();
            var executor = ModelQueryExecutor.create(session, query.rootEntity(), ModelQueryConfig.defaults());
            var rows = executor.list(query, Limit.unlimited());
            assertThat(rows).as(label).hasSize(expected);
            sql.clear();
            assertThat(executor.count(query)).as(label).isEqualTo(rows.size());
            assertThat(sql).as(label).singleElement();
            String count = sql.get(0);
            assertThat(count).as(label).startsWith("select count(");
            assertThat(JOIN.matcher(count).results().map(m -> m.group()).toList())
                    .as("%s: %s", label, count).containsExactly(joins);
            var options = RenderOptions.portable()
                    .withSourceRenderer(new HibernateProviderSupport().sources().orElseThrow());
            var built = query.buildCount(session.getCriteriaBuilder(), options);
            assertThat(built.query().getRoots()).as(label).singleElement().satisfies(root -> {
                var actual = root.getJoins().stream()
                        .map(join -> join.getJoinType() + " " + join.getAttribute().getName()).toList();
                assertThat(actual).as(label).isEqualTo(rootJoin.isEmpty() ? List.of() : List.of(rootJoin));
            });
            var customized = builder.customize((spec, ctx, criteria, cb, phase) -> { }).build();
            sql.clear();
            assertThat(executor.count(customized)).as(label).isEqualTo(expected);
            assertThat(sql).as(label).singleElement();
            assertThat(fromClause(sql.get(0))).as(label).isEqualTo(fromClause(count));
            return count;
        }

        private static String fromClause(String sql) {
            // An unread referrer can still consume the first alias before Hibernate omits it from SQL.
            return sql.substring(sql.indexOf(" from ")).replace("r2_0", "r1_0");
        }
    }

    private static void withExecutor(DataSource ds, Consumer<ModelQueryExecutor<OrderEntity>> work) {
        try (SessionFactory sf = JoinTestSupport.sessionFactory(ds)) {
            sf.inSession(em -> work.accept(
                    ModelQueryExecutor.create(em, OrderEntity.class, ModelQueryConfig.defaults())));
        }
    }
}
