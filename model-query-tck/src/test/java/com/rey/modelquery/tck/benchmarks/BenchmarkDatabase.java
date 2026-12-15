package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.tck.benchmarks.PosEntities.Cashier;
import com.rey.modelquery.tck.benchmarks.PosEntities.Promotion;
import com.rey.modelquery.tck.benchmarks.PosEntities.Sale;
import com.rey.modelquery.tck.benchmarks.PosEntities.SaleLine;
import com.rey.modelquery.tck.benchmarks.PosEntities.Store;
import com.rey.modelquery.tck.benchmarks.PosEntities.Terminal;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Owns the PostgreSQL fixture and persistence unit for the fetch-plan benchmark.
 */
public final class BenchmarkDatabase {

    static final String JDBC_URL = "benchmarks.pg.url";
    private static final String FIXTURE_LOGIN = "test";

    public static final class StatementCapture implements StatementInspector {
        private final List<String> captured = new CopyOnWriteArrayList<>();

        @Override
        public String inspect(String sql) {
            captured.add(sql);
            return sql;
        }

        public List<String> captured() {
            return captured;
        }

        public void clear() {
            captured.clear();
        }

        public String last() {
            if (captured.isEmpty()) {
                throw new IllegalStateException("No SQL statements captured");
            }
            return captured.get(captured.size() - 1);
        }
    }

    private BenchmarkDatabase() {}

    static PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:16-alpine")
                .withUsername(FIXTURE_LOGIN)
                .withPassword(FIXTURE_LOGIN)
                .withUrlParam("reWriteBatchedInserts", "true");
    }

    static void seed(PostgreSQLContainer database) throws SQLException {
        try (Connection conn = database.createConnection("")) {
            createTables(conn);
            PosDataset.seed(conn);
            // The fixture commits its rows and leaves autocommit off. Commit ANALYZE too.
            conn.setAutoCommit(true);
            try (Statement st = conn.createStatement()) {
                st.execute("ANALYZE");
            }
        }
    }

    static HikariDataSource createDataSource(String url, int poolSize) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(url);
        cfg.setUsername(FIXTURE_LOGIN);
        cfg.setPassword(FIXTURE_LOGIN);
        cfg.setMaximumPoolSize(poolSize);
        cfg.setMinimumIdle(poolSize);
        cfg.setConnectionTimeout(30000);
        return new HikariDataSource(cfg);
    }

    static SessionFactory createSessionFactory(DataSource ds, StatementCapture capture) {
        StandardServiceRegistryBuilder registryBuilder = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.datasource", ds)
                .applySetting("hibernate.hbm2ddl.auto", "none")
                .applySetting("hibernate.show_sql", "false")
                .applySetting("hibernate.format_sql", "false")
                .applySetting("hibernate.jdbc.batch_size", "50")
                .applySetting("hibernate.order_inserts", "true")
                .applySetting("hibernate.order_updates", "true");
        if (capture != null) {
            registryBuilder.applySetting("hibernate.session_factory.statement_inspector", capture);
        }
        StandardServiceRegistry registry = registryBuilder.build();
        try {
            // Explicit registration keeps this metamodel independent of the TCK units.
            return new MetadataSources(registry)
                    .addAnnotatedClass(Store.class)
                    .addAnnotatedClass(Terminal.class)
                    .addAnnotatedClass(Cashier.class)
                    .addAnnotatedClass(Sale.class)
                    .addAnnotatedClass(SaleLine.class)
                    .addAnnotatedClass(Promotion.class)
                    .buildMetadata()
                    .buildSessionFactory();
        } catch (RuntimeException | Error ex) {
            StandardServiceRegistryBuilder.destroy(registry);
            throw ex;
        }
    }

    public static void warmPool(DataSource ds, int count) throws SQLException {
        for (int i = 0; i < count; i++) {
            try (Connection conn = ds.getConnection();
                 Statement st = conn.createStatement()) {
                st.execute("SELECT 1");
            }
        }
    }

    static void createTables(Connection conn) throws SQLException {
        createTables(conn, true);
    }

    static void createTables(Connection conn, boolean withIndexes) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS store ("
                    + "id BIGINT PRIMARY KEY, code VARCHAR(50) NOT NULL, name VARCHAR(255) NOT NULL)");
            st.execute("CREATE TABLE IF NOT EXISTS terminal ("
                    + "id BIGINT PRIMARY KEY, store_id BIGINT NOT NULL, serial_number VARCHAR(100) NOT NULL)");
            st.execute("CREATE TABLE IF NOT EXISTS cashier ("
                    + "id BIGINT PRIMARY KEY, store_id BIGINT NOT NULL, code VARCHAR(50) NOT NULL, "
                    + "name VARCHAR(255) NOT NULL)");
            st.execute("CREATE TABLE IF NOT EXISTS sale ("
                    + "id BIGINT PRIMARY KEY, receipt_number VARCHAR(100) NOT NULL, store_id BIGINT NOT NULL, "
                    + "terminal_id BIGINT NOT NULL, cashier_id BIGINT NOT NULL, sale_time TIMESTAMP NOT NULL, "
                    + "status VARCHAR(30) NOT NULL, total_amount DECIMAL(12,2) NOT NULL, "
                    + "tax_amount DECIMAL(12,2) NOT NULL, discount_amount DECIMAL(12,2) NOT NULL, "
                    + "note VARCHAR(500), item_count BIGINT NOT NULL)");
            st.execute("CREATE TABLE IF NOT EXISTS sale_line ("
                    + "id BIGINT PRIMARY KEY, sale_id BIGINT NOT NULL, line_number INT NOT NULL, "
                    + "product_sku VARCHAR(100) NOT NULL, quantity DECIMAL(10,3) NOT NULL, "
                    + "unit_price DECIMAL(10,2) NOT NULL, line_total DECIMAL(12,2) NOT NULL)");
            st.execute("CREATE TABLE IF NOT EXISTS promotion ("
                    + "id BIGINT PRIMARY KEY, store_id BIGINT NOT NULL, starts_at TIMESTAMP NOT NULL, "
                    + "ends_at TIMESTAMP NOT NULL)");

            if (withIndexes) {
                st.execute("CREATE INDEX IF NOT EXISTS idx_sale_store_time ON sale(store_id, sale_time)");
                st.execute("CREATE INDEX IF NOT EXISTS idx_sale_terminal ON sale(terminal_id)");
                st.execute("CREATE INDEX IF NOT EXISTS idx_sale_cashier ON sale(cashier_id)");
                st.execute("CREATE INDEX IF NOT EXISTS idx_sale_line_sale ON sale_line(sale_id)");
                st.execute("CREATE INDEX IF NOT EXISTS idx_terminal_store ON terminal(store_id)");
                st.execute("CREATE INDEX IF NOT EXISTS idx_cashier_store ON cashier(store_id)");
                st.execute("CREATE INDEX IF NOT EXISTS idx_promotion_store ON promotion(store_id, starts_at)");
            }
        }
    }
}
