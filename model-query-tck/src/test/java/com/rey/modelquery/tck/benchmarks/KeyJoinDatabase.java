package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.tck.harness.KeyJoinDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.resource.jdbc.spi.StatementInspector;

final class KeyJoinDatabase {
    static final String LINE_TABLE = "benchmark_key_line";
    static final String SKU_TABLE = "benchmark_key_sku";
    static final String SKU_CODE_INDEX = "uk_benchmark_key_sku_code";
    static final String JDBC_URL = "benchmarks.keyjoin.url";
    static final String VENDOR = "benchmarks.vendor";
    static final String VERSION = "benchmarks.db.version";
    static final String SKUS = "benchmarks.keyjoin.skus";
    static final String TARGET_CONSTRAINT = "benchmarks.keyjoin.targetConstraint";
    static final String ANCHOR_INDEX = "benchmarks.keyjoin.anchorIndex";
    static final int DEFAULT_SKUS = 50;
    private static final int FIRST_SKU = 100;
    private static final int FETCH_SIZE = 1_000;

    private KeyJoinDatabase() {}

    @Entity
    @Table(name = LINE_TABLE)
    static class Line {
        @Id
        long id;
        @Column(name = "sku_id", nullable = false)
        long skuId;
        @Column(name = "sku_code", nullable = false)
        String skuCode;
    }

    @Entity
    @Table(name = SKU_TABLE)
    static class Sku {
        @Id
        long id;
        @Column(nullable = false, unique = true)
        String code;
        @Column(nullable = false)
        String label;
    }

    record Scale(long lines, int skus, boolean targetConstraint, boolean anchorIndex) {}

    static int catalogueSize() {
        return Integer.parseInt(System.getProperty(SKUS, Integer.toString(DEFAULT_SKUS)));
    }

    static TckTarget target() {
        String vendor = System.getProperty(VENDOR, "postgresql");
        String version = System.getProperty(VERSION);
        return switch (vendor) {
            case "postgresql" -> TckTarget.postgresql(version == null ? "17" : version);
            case "mysql" -> TckTarget.mysql(version == null ? "8.4" : version);
            default -> throw new IllegalArgumentException("Unknown key-join benchmark vendor: " + vendor);
        };
    }

    static HikariDataSource dataSource(String url) {
        return BenchmarkDatabase.createDataSource(url, 1);
    }

    static SessionFactory factory(DataSource source, StatementInspector inspector) {
        var builder = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.datasource", source)
                .applySetting("hibernate.hbm2ddl.auto", "none")
                .applySetting("hibernate.jdbc.fetch_size", FETCH_SIZE);
        if (inspector != null) {
            builder.applySetting("hibernate.session_factory.statement_inspector", inspector);
        }
        var registry = builder.build();
        try {
            return new MetadataSources(registry).addAnnotatedClass(Line.class).addAnnotatedClass(Sku.class)
                    .buildMetadata().buildSessionFactory();
        } catch (RuntimeException | Error error) {
            StandardServiceRegistryBuilder.destroy(registry);
            throw error;
        }
    }

    static Scale seed(Connection connection, TckTarget target, int skus) throws SQLException {
        BenchmarkDatabase.createTables(connection, false);
        PosDataset.seed(connection);
        return seedFromPosLines(connection, target, skus);
    }

    static Scale seedFromPosLines(Connection connection, TckTarget target, int skus) throws SQLException {
        String targetConstraint = System.getProperty(TARGET_CONSTRAINT, "true");
        if (!targetConstraint.equals("true") && !targetConstraint.equals("false")) {
            throw new IllegalArgumentException(TARGET_CONSTRAINT + " must be true or false");
        }
        return seedFromPosLines(connection, target, skus, Boolean.parseBoolean(targetConstraint));
    }

    static Scale seedFromPosLines(Connection connection, TckTarget target, int skus, boolean targetConstraint)
            throws SQLException {
        if (skus < 1) {
            throw new IllegalArgumentException(SKUS + " must be positive");
        }
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try (var sql = connection.createStatement()) {
            long sourceLines = scalar(sql, "select count(*) from sale_line");
            if (skus > sourceLines) {
                throw new IllegalArgumentException(SKUS + " exceeds the " + sourceLines + " seeded lines");
            }
            sql.execute("create table " + SKU_TABLE + " (id bigint primary key, code varchar(100) not null,"
                    + " label varchar(100) not null)");
            String index = targetConstraint ? "unique index " + SKU_CODE_INDEX : "index ix_benchmark_key_sku_code";
            sql.execute("create " + index + " on " + SKU_TABLE + " (code)");
            sql.execute("create table " + LINE_TABLE + " (id bigint primary key, sku_code varchar(100) not null,"
                    + " sku_id bigint not null)");
            seedSkus(connection, skus);
            // Keep the original POS pairing at 50. Cycle the larger fixture by line rank to use every SKU.
            String pairs = skus == DEFAULT_SKUS
                    ? "select l.id, l.product_sku, s.id from sale_line l join " + SKU_TABLE
                            + " s on s.code = l.product_sku"
                    : "select l.id, s.code, s.id from (select id, row_number() over (order by id) as line_no"
                            + " from sale_line) l join " + SKU_TABLE + " s on s.id = 1 + mod(l.line_no - 1, " + skus
                            + ")";
            long lines = sql.executeLargeUpdate("insert into " + LINE_TABLE + " (id, sku_code, sku_id)"
                    + " " + pairs);
            if (lines != sourceLines) {
                throw new IllegalStateException("The key-join fixture must pair every POS line with one SKU");
            }
            if (skus != DEFAULT_SKUS && scalar(sql, "select count(distinct sku_id) from " + LINE_TABLE) != skus) {
                throw new IllegalStateException("The key-join fixture must use the whole SKU catalogue");
            }
            boolean anchorIndex = Boolean.getBoolean(ANCHOR_INDEX);
            if (anchorIndex) {
                sql.execute("create index ix_benchmark_key_line_code on " + LINE_TABLE + " (sku_code)");
                sql.execute("create index ix_benchmark_key_line_sku on " + LINE_TABLE + " (sku_id)");
            }
            connection.commit();
            KeyJoinDatabases.analyzeBenchmarkTables(target, connection, sql, LINE_TABLE + ", " + SKU_TABLE);
            return new Scale(lines, skus, targetConstraint, anchorIndex);
        } catch (SQLException | RuntimeException | Error failure) {
            try {
                if (!connection.getAutoCommit()) {
                    connection.rollback();
                }
            } catch (SQLException rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    private static void seedSkus(Connection connection, int skus) throws SQLException {
        try (var insert = connection.prepareStatement("insert into " + SKU_TABLE + " values (?, ?, ?)")) {
            for (int sku = 1; sku <= skus; sku++) {
                long id = FIRST_SKU + (long) sku - 1;
                insert.setLong(1, sku);
                insert.setString(2, "SKU-" + id);
                insert.setString(3, "Product " + id);
                insert.addBatch();
                if (sku % 1_000 == 0) {
                    insert.executeBatch();
                }
            }
            insert.executeBatch();
        }
    }

    private static long scalar(Statement statement, String sql) throws SQLException {
        try (var rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getLong(1);
        }
    }
}
