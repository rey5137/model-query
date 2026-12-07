package com.rey.modelquery.tck.harness;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/** Owns an isolated scratch database for the generated fixture (R-QA-13). */
public final class DifferentialDatabases implements AutoCloseable {
    private final TckDatabase database;
    private final TckDatabase admin;
    private final String name;
    private final Connection anchor;
    private boolean closed;

    private DifferentialDatabases(TckDatabase database, TckDatabase admin, String name, Connection anchor) {
        this.database = database;
        this.admin = admin;
        this.name = name;
        this.anchor = anchor;
    }

    /** Opens an empty scratch database on the given target (R-QA-13). */
    public static DifferentialDatabases open(TckTarget target) throws SQLException {
        if (target.vendor() == TckVendor.H2) {
            var db = new TckDatabase(target, "jdbc:h2:mem:" + scratchName(), "sa", "");
            return new DifferentialDatabases(db, null, null, db.getConnection());
        }
        return openContainerDatabase(target, DifferentialDatabases::createDatabase);
    }

    @FunctionalInterface
    interface DatabaseCreator {
        void create(TckDatabase admin, String name) throws SQLException;
    }

    static DifferentialDatabases openContainerDatabase(TckTarget target, DatabaseCreator creator) throws SQLException {
        boolean postgres = target.vendor() == TckVendor.POSTGRESQL;
        var admin = TckDatabases.get(target).withJdbcUrlProperty("connectTimeout", postgres ? "10" : "10000")
                .withJdbcUrlProperty("socketTimeout", postgres ? "10" : "10000");
        if (!postgres) {
            // Testcontainers grants its ordinary MySQL user privileges only on the fixed TCK database.
            admin = new TckDatabase(target, admin.jdbcUrl(), "root", admin.password());
        }
        String name = scratchName();
        var scratch = new DifferentialDatabases(withDatabaseName(admin, name), admin, name, null);
        try {
            creator.create(admin, name);
            return scratch;
        } catch (SQLException | RuntimeException | Error failure) {
            // CREATE DATABASE may already have committed when the client loses the response.
            try {
                scratch.close();
            } catch (SQLException | RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static String scratchName() {
        return "mq_differential_" + UUID.randomUUID().toString().replace("-", "");
    }

    static TckDatabase withDatabaseName(TckDatabase database, String name) {
        String url = database.jdbcUrl();
        int start = url.indexOf('/', url.indexOf("://") + 3) + 1;
        int end = url.indexOf('?', start);
        String scratchUrl = url.substring(0, start) + name + (end < 0 ? "" : url.substring(end));
        return new TckDatabase(database.target(), scratchUrl, database.username(), database.password());
    }

    static void createDatabase(TckDatabase admin, String name) throws SQLException {
        // MySQL's default collation can distinguish trailing spaces.
        String options = admin.vendor() == TckVendor.MYSQL ? " character set utf8mb4 collate utf8mb4_general_ci" : "";
        executeDdl(admin, "create database " + name + options);
    }

    static void dropDatabase(TckDatabase admin, String name) throws SQLException {
        executeDdl(admin, "drop database if exists " + name);
    }

    private static void executeDdl(TckDatabase admin, String sql) throws SQLException {
        try (var connection = admin.getConnection(); var statement = connection.createStatement()) {
            statement.setQueryTimeout(10);
            statement.execute(sql);
        }
    }

    /** Gives access to the scratch database (R-QA-13). */
    public TckDatabase database() {
        return database;
    }

    /** Reclaims the scratch database and permits retry if cleanup fails (R-QA-13). */
    @Override
    public synchronized void close() throws SQLException {
        if (closed) {
            return;
        }
        if (anchor != null) {
            anchor.close();
        } else {
            dropDatabase(admin, name);
        }
        closed = true;
    }
}
