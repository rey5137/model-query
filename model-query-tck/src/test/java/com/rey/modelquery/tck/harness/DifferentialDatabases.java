package com.rey.modelquery.tck.harness;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** Separate databases; never reseeds or changes the fixed fixture's schema. */
public final class DifferentialDatabases implements AutoCloseable {
    private static final java.util.Set<TckTarget> ACTIVE = ConcurrentHashMap.newKeySet();
    private final TckDatabase database;
    private final TckDatabase admin;
    private final String name;
    private final Connection anchor;
    private final AtomicBoolean closed = new AtomicBoolean();

    private DifferentialDatabases(TckDatabase database, TckDatabase admin, String name, Connection anchor) {
        this.database = database;
        this.admin = admin;
        this.name = name;
        this.anchor = anchor;
    }

    public static boolean streamingRequiresTransaction(TckTarget target) {
        return target.vendor() == TckVendor.POSTGRESQL;
    }

    public static String scalarCardinalitySqlStateClass(TckTarget target) {
        return target.vendor() == TckVendor.H2 ? "90" : "21";
    }

    public static DifferentialDatabases open(TckTarget target) throws SQLException {
        if (target.vendor() == TckVendor.H2) {
            var db = new TckDatabase(target, "jdbc:h2:mem:diff_" + UUID.randomUUID(), "sa", "");
            return new DifferentialDatabases(db, null, null, db.getConnection());
        }
        return openContainer(target, DifferentialDatabases::openContainerDatabase);
    }

    @FunctionalInterface
    interface ContainerOpener {
        DifferentialDatabases open(TckTarget target) throws SQLException;
    }

    static DifferentialDatabases openContainer(TckTarget target, ContainerOpener opener) throws SQLException {
        if (!ACTIVE.add(target)) {
            throw new IllegalStateException("differential database already in use: " + target);
        }
        DifferentialDatabases opened = null;
        try {
            opened = opener.open(target);
            return opened;
        } finally {
            if (opened == null) ACTIVE.remove(target);
        }
    }

    private static DifferentialDatabases openContainerDatabase(TckTarget target) throws SQLException {
        boolean postgres = target.vendor() == TckVendor.POSTGRESQL;
        var admin = TckDatabases.get(target).withJdbcUrlProperty("connectTimeout", postgres ? "10" : "10000")
                .withJdbcUrlProperty("socketTimeout", postgres ? "10" : "10000");
        if (!postgres) {
            // Testcontainers grants its ordinary MySQL user privileges only on the fixed TCK database.
            admin = new TckDatabase(target, admin.jdbcUrl(), "root", admin.password());
        }
        // A fixed scratch name is reclaimed on the next run even after an interrupted JVM.
        String name = "mq_differential";
        try (var connection = admin.getConnection(); var statement = connection.createStatement()) {
            statement.setQueryTimeout(10);
            statement.execute("drop database if exists " + name);
            statement.execute("create database " + name);
        }
        String url = admin.jdbcUrl();
        int start = url.indexOf('/', url.indexOf("://") + 3) + 1;
        int end = url.indexOf('?', start);
        String generatedUrl = url.substring(0, start) + name + (end < 0 ? "" : url.substring(end));
        var db = new TckDatabase(target, generatedUrl, admin.username(), admin.password());
        return new DifferentialDatabases(db, admin, name, null);
    }

    public TckDatabase database() {
        return database;
    }

    @Override
    public void close() throws SQLException {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (anchor != null) {
            anchor.close();
        } else {
            try (var connection = admin.getConnection(); var statement = connection.createStatement()) {
                statement.setQueryTimeout(10);
                statement.execute("drop database if exists " + name);
            } finally {
                ACTIVE.remove(database.target());
            }
        }
    }
}
