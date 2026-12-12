package com.rey.modelquery.tck.harness;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Dialect-specific setup for the key-join proof cases and benchmarks. */
public final class KeyJoinDatabases {
    private KeyJoinDatabases() {}

    public static boolean servesProof(TckTarget target) {
        return target.vendor() == TckVendor.POSTGRESQL || target.vendor() == TckVendor.MYSQL;
    }

    public static boolean supportsTemporaryTableShadowingTest(TckTarget target) {
        return target.vendor() == TckVendor.MYSQL;
    }

    public static List<String> restrictedIndexes(TckTarget target) {
        return switch (target.vendor()) {
            case POSTGRESQL -> List.of("(name, region)", "((lower(name)))", "(name) where region > 0");
            case MYSQL -> List.of("(name, region)", "((lower(name)))", "(name(8))");
            default -> List.of();
        };
    }

    public static String uniqueIndexCatalog(TckTarget target) {
        return switch (target.vendor()) {
            case POSTGRESQL -> "pg_catalog.pg_index";
            case MYSQL -> "information_schema.statistics";
            default -> throw new IllegalArgumentException("No unique index catalog for " + target);
        };
    }

    public static String benchmarkId(TckTarget target) {
        return target.vendor().name().toLowerCase(Locale.ROOT);
    }

    public static JdbcDatabaseContainer<?> benchmarkContainer(TckTarget target) {
        return switch (target.vendor()) {
            case POSTGRESQL -> new PostgreSQLContainer("postgres:" + target.version() + "-alpine")
                    .withDatabaseName("key_join_benchmark").withUsername("test").withPassword("test")
                    .withUrlParam("reWriteBatchedInserts", "true");
            case MYSQL -> new MySQLContainer("mysql:" + target.version())
                    .withDatabaseName("key_join_benchmark").withUsername("test").withPassword("test")
                    .withUrlParam("rewriteBatchedStatements", "true")
                    .withUrlParam("useCursorFetch", "true");
            default -> throw new IllegalArgumentException("No benchmark container for " + target);
        };
    }

    public static void analyzeBenchmarkTables(TckTarget target, Connection connection, Statement sql, String tables)
            throws SQLException {
        if (target.vendor() == TckVendor.POSTGRESQL) {
            connection.setAutoCommit(true);
            sql.execute("vacuum analyze " + tables);
        } else {
            sql.execute(target.vendor() == TckVendor.MYSQL ? "analyze table " + tables : "analyze");
            connection.commit();
        }
    }

    public static List<String> explainCommands(TckTarget target) {
        return switch (target.vendor()) {
            case POSTGRESQL -> List.of("EXPLAIN (ANALYZE, BUFFERS, TIMING OFF, FORMAT JSON)");
            case MYSQL -> List.of("EXPLAIN FORMAT=JSON", "EXPLAIN ANALYZE");
            default -> throw new IllegalArgumentException("No benchmark plan commands for " + target);
        };
    }

    public static String duplicateKeyState(TckTarget target) {
        return target.vendor() == TckVendor.MYSQL ? "23000" : "23505";
    }
}
