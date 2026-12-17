package com.rey.modelquery.tck.vnd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckFixture;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.harness.TckVendor;
import com.rey.modelquery.tck.src.QOrderSource;
import com.rey.modelquery.tck.src.QRankedOrderSource;
import com.rey.modelquery.tck.src.RankedOrderSource;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;
import net.ttddyy.dsproxy.listener.MethodExecutionContext;
import net.ttddyy.dsproxy.listener.MethodExecutionListener;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.postgresql.ds.PGSimpleDataSource;

/** Observe pgjdbc fetching the grouped statement itself, before the executor returns the count (D-299). */
class GroupCountCursorTest {

    private static final int FETCH_SIZE = 32;

    private record OrderId(Long id) {}

    private static ModelQuery<RankedOrderSource, ?, OrderId> groups() {
        var orders = QRankedOrderSource.source(QOrderSource.source().build()).build();
        var root = TableField.source(RankedOrderSource.class);
        var id = ColumnField.over(OrderId.class, root, QRankedOrderSource.ID);
        return ModelQuery.builder(root, row -> new OrderId(row.get(id)), orders)
                .select(SelectSet.of(id)).groupBy(id).build();
    }

    @TckTest
    void ac_src_77_postgresql_count_needs_no_transaction_and_streams_inside_one(TckDatabase db) {
        assumeTrue(db.vendor() == TckVendor.POSTGRESQL, "pg_cursors exposes the fetch-size cursor");
        var query = groups();
        var config = ModelQueryConfig.defaults().streamFetchSize(FETCH_SIZE);
        var cursor = new Cursor();
        var ds = ProxyDataSourceBuilder.create(JoinTestSupport.dataSource(db))
                .proxyResultSet().methodListener(cursor).build();
        var logger = Logger.getLogger("com.rey.modelquery.jpa.DefaultModelQueryExecutor");
        var messages = new ByteArrayOutputStream();
        var handler = new StreamHandler(messages, new SimpleFormatter());
        logger.addHandler(handler);
        try (var factory = JoinTestSupport.sessionFactory(ds)) {
            factory.inSession(em -> {
                var executor = ModelQueryExecutor.create(em, RankedOrderSource.class, config);
                assertThat(executor.count(query)).isEqualTo(TckFixture.ORDERS);
            });
            factory.inTransaction(em -> {
                var executor = ModelQueryExecutor.create(em, RankedOrderSource.class, config);
                cursor.recording = true;
                assertThat(executor.count(query)).isEqualTo(TckFixture.ORDERS);
                cursor.recording = false;
                assertThat(cursor.rows).isEqualTo(TckFixture.ORDERS);
                assertThat(cursor.closed).isTrue();
            });
        } finally {
            logger.removeHandler(handler);
            handler.close();
        }
        assertThat(messages.toString()).doesNotContain("stream sets no fetch size", "add model-query-hibernate");
    }

    @TckTest
    void ac_src_77_postgresql_counts_more_groups_than_fit_in_the_heap(TckDatabase db)
            throws IOException, InterruptedException {
        assumeTrue(db.vendor() == TckVendor.POSTGRESQL, "PostgreSQL streaming inside a transaction");
        var java = Path.of(System.getProperty("java.home"), "bin", "java");
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var builder = new ProcessBuilder(java.toString(), "-Xmx64m", "-cp", classPath, SmallHeap.class.getName())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.INHERIT);
        builder.environment().clear();
        var child = builder.start();
        try {
            try (var out = new DataOutputStream(child.getOutputStream())) {
                out.writeUTF(db.jdbcUrl());
                out.writeUTF(db.username());
                out.writeUTF(db.password());
            }
            assertThat(child.waitFor(30, TimeUnit.SECONDS)).as("small-heap count finished in 30 s").isTrue();
            assertThat(child.exitValue()).as("small-heap count exit code").isZero();
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    /** Bound live tuples independently of how many temporary objects Hibernate and pgjdbc allocate per row. */
    static final class SmallHeap {
        private static final int GROUPS = 1_500_000;

        public static void main(String[] args) throws IOException {
            var ds = new PGSimpleDataSource();
            try (var in = new DataInputStream(System.in)) {
                ds.setUrl(in.readUTF());
                ds.setUser(in.readUTF());
                ds.setPassword(in.readUTF());
            }
            try (var factory = JoinTestSupport.sessionFactory(ds)) {
                factory.inTransaction(em -> {
                    // Shadow the fixture only on this connection. Even the boxed ids and tuple arrays exceed 64 MiB.
                    em.doWork(connection -> {
                        try (var statement = connection.createStatement()) {
                            statement.execute("create temporary view orders as "
                                    + "select i::bigint as id, 'open'::varchar as status, 1::numeric as total "
                                    + "from generate_series(1, " + GROUPS + ") i");
                        }
                    });
                    var config = ModelQueryConfig.defaults().streamFetchSize(2048);
                    var executor = ModelQueryExecutor.create(em, RankedOrderSource.class, config);
                    assertThat(executor.count(groups())).isEqualTo(GROUPS);
                });
            }
        }
    }

    private static final class Cursor implements MethodExecutionListener {
        boolean recording;
        int rows;
        boolean closed;
        ResultSet groups;

        @Override
        public void beforeMethod(MethodExecutionContext context) {}

        @Override
        public void afterMethod(MethodExecutionContext context) {
            if (!recording || !(context.getTarget() instanceof ResultSet result)) {
                return;
            }
            String method = context.getMethod().getName();
            if (method.equals("close") && result == groups) {
                closed = true;
            }
            if (method.equals("next") && Boolean.TRUE.equals(context.getResult()) && ++rows == 1) {
                groups = result;
                // A list read has no fetch-size cursor. Observe the portal on the same connection as the first row.
                try (var statement = result.getStatement().getConnection().createStatement();
                        var portals = statement.executeQuery(
                                "select count(*) from pg_cursors where name like 'C\\_%'")) {
                    assertThat(result.getFetchSize()).isEqualTo(FETCH_SIZE);
                    assertThat(portals.next()).isTrue();
                    assertThat(portals.getLong(1)).isPositive();
                } catch (SQLException failure) {
                    throw new IllegalStateException("Cannot inspect the grouped cursor", failure);
                }
            }
        }
    }
}
