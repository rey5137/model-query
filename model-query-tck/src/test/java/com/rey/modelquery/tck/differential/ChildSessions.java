package com.rey.modelquery.tck.differential;

import com.rey.modelquery.tck.col.JoinTestSupport;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.function.Supplier;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/**
 * Keep cold sessions and executors without opening a physical connection for every per-parent select. The JVM runs in
 * {@code Asia/Kathmandu} and the database session in UTC, so the two clocks never agree by accident.
 */
final class ChildSessions implements AutoCloseable {
    private final SessionFactory factory;
    private final Connection connection;

    ChildSessions(GeneratedFixture fixture, Supplier<DifferentialObservation> active, StatementInspector inspector)
            throws SQLException {
        var source = DifferentialObservation.dataSource(JoinTestSupport.dataSource(fixture.database()), active);
        factory = fixture.sessionFactory(source, Map.of(AvailableSettings.STATEMENT_INSPECTOR, inspector));
        try {
            connection = source.getConnection();
            try {
                utc();
            } catch (SQLException | RuntimeException | Error e) {
                connection.close();
                throw e;
            }
        } catch (SQLException | RuntimeException | Error e) {
            factory.close();
            throw e;
        }
    }
    private void utc() throws SQLException {
        if (!java.time.ZoneId.systemDefault().equals(java.time.ZoneId.of("Asia/Kathmandu"))) {
            throw new AssertionError("expected Kathmandu JVM clock");
        }
        try (var statement = connection.createStatement()) {
            try {
                statement.execute("set time zone 'UTC'");
            } catch (java.sql.SQLSyntaxErrorException unsupported) {
                statement.execute("set time_zone = '+00:00'");
            }
            var before = java.time.Instant.now();
            try (var rows = statement.executeQuery("select current_timestamp")) {
                if (!rows.next()) throw new AssertionError("missing database clock");
                var clock = java.time.LocalDateTime.parse(rows.getString(1).substring(0, 19).replace(' ', 'T'))
                        .toInstant(java.time.ZoneOffset.UTC);
                if (clock.isBefore(before.minusSeconds(60)) || clock.isAfter(java.time.Instant.now().plusSeconds(60))) {
                    throw new AssertionError("expected UTC database session, got " + clock);
                }
            }
        }
    }

    Session openSession() {
        return factory.withOptions().connection(connection).openSession();
    }

    @Override public void close() throws SQLException {
        try (factory) {
            connection.close();
        }
    }
}
