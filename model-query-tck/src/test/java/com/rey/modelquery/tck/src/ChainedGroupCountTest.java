package com.rey.modelquery.tck.src;

import static com.rey.modelquery.tck.src.SourceJoinExecutionTest.rows;
import static com.rey.modelquery.tck.src.SourceJoinExecutionTest.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.VendorSources;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import net.ttddyy.dsproxy.listener.MethodExecutionContext;
import net.ttddyy.dsproxy.listener.MethodExecutionListener;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.hibernate.SessionFactory;

/** The separate count and the inline window have different CTE requirements (D-299). */
class ChainedGroupCountTest {

    private static final int SIZE = 2;

    private record Group(Object key, Long count) {}

    @TckTest
    void ac_src_77_single_plain_source_streams_outer_groups(TckDatabase db) throws SQLException {
        var orders = QOrderSource.source().where(f -> f.lte(QOrderSource.ID, 8L)).build();
        var root = TableField.source(OrderSource.class);
        var status = ColumnField.over(Group.class, root, QOrderSource.STATUS);
        var count = Agg.<Group>count(ColumnField.over(Group.class, root, QOrderSource.ID));
        var query = ModelQuery.builder(root, row -> new Group(row.get(status), row.get(count)), orders)
                .select(SelectSet.of(status, count)).groupBy(status).orderBy(status.asc());
        var expected = rows(db, "select status,count(*) from orders where id<=8 group by status order by status");
        check(db, OrderSource.class, query.build(), expected, false, false);
        check(db, OrderSource.class, query.where(f -> f.eq(status, "absent")).build(), List.of(), false, false);
    }

    @TckTest
    void ac_src_77_single_grouped_source_streams_outer_groups(TckDatabase db) throws SQLException {
        var quantities = QQuantitySource.source().where(f -> f.lte(QQuantitySource.QUANTITY, 6)).build();
        var items = TableField.source(QuantitySource.class);
        var quantity = ColumnField.over(Group.class, items, QQuantitySource.QUANTITY);
        var total = Agg.<Group>count(quantity);
        var grouped = ModelQuery.builder(items, row -> new Group(row.get(quantity), row.get(total)), quantities)
                .select(SelectSet.of(quantity, total)).groupBy(quantity).orderBy(quantity.asc());
        var groups = rows(db, "select distinct quantity,1 from order_items where quantity<=6 order by quantity");
        assertThat(groups.size()).isGreaterThan(SIZE);
        check(db, QuantitySource.class, grouped.build(), groups, false, false);
    }

    @TckTest
    void ac_src_77_plain_chain_streams_the_separate_count_and_keeps_the_inline_window(TckDatabase db)
            throws SQLException {
        var orders = QRankedOrderSource.source(
                QOrderSource.source().where(f -> f.lte(QOrderSource.ID, 8L)).build()).build();
        var root = TableField.source(RankedOrderSource.class);
        var status = ColumnField.over(Group.class, root, QRankedOrderSource.STATUS);
        var count = Agg.<Group>count(ColumnField.over(Group.class, root, QRankedOrderSource.ID));
        var query = ModelQuery.builder(root, row -> new Group(row.get(status), row.get(count)), orders)
                .select(SelectSet.of(status, count)).groupBy(status).orderBy(status.asc());
        var expected = rows(db, "select status,count(*) from orders where id<=8 group by status order by status");
        assertThat(expected.size()).isGreaterThan(SIZE);
        check(db, RankedOrderSource.class, query.build(), expected, true, false);
        check(db, RankedOrderSource.class, query.where(f -> f.eq(status, "absent")).build(), List.of(), true, false);
    }

    @TckTest
    void ac_src_77_checked_chain_keeps_the_recursive_gate_and_falls_back_for_inline(TckDatabase db)
            throws SQLException {
        var expected = rows(db, "with recursive walk(id,lvl) as (select id,0 from folder_nodes where id=1 union all "
                + "select f.id,w.lvl+1 from folder_nodes f join walk w on f.parent_id=w.id) "
                + "select lvl,count(*) from walk group by lvl order by lvl");
        assertThat(expected.size()).isGreaterThan(SIZE);
        boolean refused = VendorSources.refusesRecursiveDerivedRead(db);
        check(db, RankedFolderNode.class, checked(8, false), expected, false, refused);
        check(db, RankedFolderNode.class, checked(8, true), List.of(), false, refused);
    }

    private static ModelQuery<RankedFolderNode, ?, Group> checked(int depth, boolean empty) {
        var tree = QFolderNode.source().where(f -> f.eq(QFolderNode.ID, 1L))
                .tree(step -> step.childKey(QFolderNode.PARENT_ID).parentKey(QFolderNode.ID), depth).build();
        var chain = QRankedFolderNode.source(tree).build();
        var root = TableField.source(RankedFolderNode.class);
        var level = ColumnField.over(Group.class, root, QRankedFolderNode.LEVEL);
        var total = Agg.<Group>count(ColumnField.over(Group.class, root, QRankedFolderNode.ID));
        var query = ModelQuery.builder(root, row -> new Group(row.get(level), row.get(total)), chain)
                .select(SelectSet.of(level, total)).groupBy(level).orderBy(level.asc());
        return empty ? query.where(f -> f.eq(level, -1)).build() : query.build();
    }

    @TckTest
    void ac_src_77_depth_one_refuses_and_closes_separate_and_fallback_counts(TckDatabase db)
            throws SQLException {
        var query = checked(1, false);
        boolean gated = VendorSources.refusesRecursiveDerivedRead(db);
        var cursor = new CountCursor();
        var ds = ProxyDataSourceBuilder.create(JoinTestSupport.dataSource(db))
                .proxyResultSet().methodListener(cursor).build();
        try (var factory = JoinTestSupport.sessionFactory(ds)) {
            factory.inTransaction(em -> {
                var executor = ModelQueryExecutor.create(em, RankedFolderNode.class, ModelQueryConfig.defaults());
                cursor.refused(gated, () -> executor.count(query));
                for (var mode : List.of(CountMode.COUNT, CountMode.INLINE_COUNT)) {
                    cursor.refused(gated, () -> executor.page(query, PageSpec.ofOffset(0, SIZE), mode));
                }
            });
        }
    }

    private static final class CountCursor implements MethodExecutionListener {
        private ResultSet first;
        private boolean closed;

        void refused(boolean gated, Runnable action) {
            first = null;
            closed = false;
            if (gated) {
                assertThatThrownBy(action::run).isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ4018));
                assertThat(first).isNull();
            } else {
                assertThatThrownBy(action::run).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2701));
                assertThat(first).isNotNull();
                assertThat(closed).isTrue();
            }
        }

        @Override
        public void beforeMethod(MethodExecutionContext context) {}

        @Override
        public void afterMethod(MethodExecutionContext context) {
            if (context.getTarget() instanceof ResultSet result) {
                String method = context.getMethod().getName();
                if (first == null && method.equals("next")) {
                    first = result;
                } else if (result == first && method.equals("close")) {
                    closed = true;
                }
            }
        }
    }

    private record Statement(String sql, boolean streamed) {
        static Statement observed(String sql) {
            boolean streamed = StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                    frame.getClassName().equals("com.rey.modelquery.jpa.DefaultModelQueryExecutor")
                            && frame.getMethodName().equals("resultStream")));
            return new Statement(sql, streamed);
        }
    }

    private static <E, M> void check(TckDatabase db, Class<E> root, ModelQuery<E, ?, M> query,
            List<String> expected, boolean window, boolean refused) {
        List<Statement> sql = new ArrayList<>();
        var ds = ProxyDataSourceBuilder.create(JoinTestSupport.dataSource(db))
                .afterQuery((info, queries) -> queries.forEach(q -> sql.add(Statement.observed(q.getQuery())))).build();
        try (SessionFactory factory = JoinTestSupport.sessionFactory(ds)) {
            factory.inTransaction(em -> {
                var executor = ModelQueryExecutor.create(em, root, ModelQueryConfig.defaults());
                sql.clear();
                read(refused, () -> executor.list(query, Limit.unlimited()), expected);
                if (!refused) sql.clear();
                read(refused, () -> executor.count(query), (long) expected.size());
                if (!refused) {
                    assertThat(sql).singleElement().extracting(Statement::streamed).isEqualTo(true);
                }
                for (var mode : List.of(CountMode.NO_COUNT, CountMode.COUNT, CountMode.INLINE_COUNT)) {
                    read(refused, () -> pages(executor, query, mode, expected.size(), window, sql), expected);
                }
                read(refused, () -> executor.stream(query, Limit.unlimited(), stream -> stream.toList()), expected);
                read(refused, () -> {
                    List<M> exported = new ArrayList<>();
                    executor.export(query, ExportOptions.of(SIZE), page -> page, row -> {
                        assertThat(exported.size()).isLessThan(expected.size());
                        exported.add(row);
                    });
                    return exported;
                }, expected);
                if (refused) {
                    assertThat(sql).isEmpty();
                }
            });
        }
    }

    private static void read(boolean refused, Supplier<?> read, Object expected) {
        if (refused) {
            assertThatThrownBy(read::get).isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ4018));
            return;
        }
        Object actual = read.get();
        if (actual instanceof List<?> groups) {
            actual = groups.stream().map(Group.class::cast).map(group -> text(group.key(), group.count())).toList();
        }
        assertThat(actual).isEqualTo(expected);
    }

    private static <E, M> List<M> pages(ModelQueryExecutor<E> executor, ModelQuery<E, ?, M> query, CountMode mode,
            int size, boolean window, List<Statement> sql) {
        List<M> rows = new ArrayList<>();
        for (int start = 0; start < size + SIZE; start += SIZE) {
            int before = sql.size();
            var page = executor.page(query, PageSpec.ofOffset(start, SIZE), mode);
            assertThat(page.content()).hasSize(Math.min(SIZE, Math.max(0, size - start)));
            assertThat(page.hasNext()).isEqualTo(start + SIZE < size);
            if (mode != CountMode.NO_COUNT) {
                assertThat(page.total()).hasValue(size);
            }
            boolean inline = window && mode == CountMode.INLINE_COUNT;
            var statements = sql.subList(before, sql.size());
            assertThat(statements.stream().anyMatch(s -> s.sql().toLowerCase(Locale.ROOT)
                    .matches("(?s).*count\\([^)]*\\) over.*"))).isEqualTo(inline);
            if (mode == CountMode.COUNT || mode == CountMode.INLINE_COUNT && !inline) {
                assertThat(statements).filteredOn(Statement::streamed).hasSize(1);
            }
            if (start < size) {
                assertThat(statements).hasSize(inline || mode == CountMode.NO_COUNT ? 1 : 2);
            }
            rows.addAll(page.content());
        }
        return rows;
    }
}
