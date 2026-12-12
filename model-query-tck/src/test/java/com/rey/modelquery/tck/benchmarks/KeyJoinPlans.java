package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.tck.benchmarks.BenchmarkDatabase.StatementCapture;
import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Route;
import com.rey.modelquery.tck.harness.KeyJoinDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.hibernate.Version;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Opt-in capture of the executed guarded SQL and plans for the RFC 0031 fixture. */
public class KeyJoinPlans {
    private static final int QUERY_TIMEOUT_SECONDS = 90;
    private static final Pattern LIMIT = Pattern.compile(" (?:limit \\?|fetch first \\? rows only)$");
    private static final Pattern OFFSET_LIMIT = Pattern.compile(
            " (?:limit \\?,\\s*\\?|offset \\? rows fetch first \\? rows only)$");

    private static final Pattern GROUPED_BASELINE = Pattern.compile(
            "select count\\((?:1|\\*)\\) from \\(select .+ group by .+\\) \\w+(?:\\(\\w+\\))?");

    static Stream<TckTarget> targets() {
        if (System.getProperty(KeyJoinDatabase.VENDOR) != null) {
            return Stream.of(KeyJoinDatabase.target());
        }
        return Stream.of(TckTarget.postgresql("14"), TckTarget.postgresql("17"), TckTarget.mysql("8.0.31"),
                TckTarget.mysql("8.4"));
    }

    @ParameterizedTest
    @MethodSource("targets")
    @EnabledIfSystemProperty(named = "benchmarks.keyjoin.plans", matches = "true")
    void capture(TckTarget target) throws Exception {
        Path output = Path.of(System.getProperty("benchmarks.out.dir", "target/benchmarks"));
        Files.createDirectories(output);
        String vendor = KeyJoinDatabases.benchmarkId(target);
        try (var database = KeyJoinDatabases.benchmarkContainer(target)) {
            database.start();
            var capture = new StatementCapture();
            try (var source = KeyJoinDatabase.dataSource(database.getJdbcUrl())) {
                KeyJoinDatabase.Scale scale;
                String serverVersion;
                try (var connection = source.getConnection()) {
                    scale = KeyJoinDatabase.seed(connection, target, KeyJoinDatabase.catalogueSize());
                    serverVersion = connection.getMetaData().getDatabaseProductVersion().split("\\s+")[0];
                }
                var report = new StringBuilder("Hibernate ").append(Version.getVersionString()).append('\n')
                        .append(vendor).append(' ').append(serverVersion).append('\n')
                        .append(scale.lines()).append(" lines, ").append(scale.skus()).append(" SKUs\n")
                        .append("targetConstraint=").append(scale.targetConstraint()).append('\n');
                try (var factory = KeyJoinDatabase.factory(source, capture)) {
                    var guarded = KeyJoinPreflight.verify(factory, capture, scale, scale.targetConstraint()).guarded();
                    try (var connection = source.getConnection()) {
                        appendPlans(report, connection, target, guarded, scale.skus());
                    }
                }
                Files.writeString(output.resolve(vendor + "-" + target.version() + "-plans.txt"), report);
            }
        }
    }

    private static void appendPlan(StringBuilder report, Connection connection, TckTarget target, Route route,
            String sql, int skus, int index) throws SQLException {
        var binds = binds(route, sql, skus, index);
        report.append("\n## ").append(route).append(" statement ").append(index + 1).append('\n')
                .append(sql).append('\n')
                .append("Binds: ").append(binds).append('\n')
                .append("Plan measurements are informational.\n");
        for (String command : KeyJoinDatabases.explainCommands(target)) {
            explain(report, connection, command, sql, binds);
        }
    }

    static void appendPlans(StringBuilder report, Connection connection, TckTarget target,
            Map<Route, List<String>> statements, int skus) throws SQLException {
        for (var route : Route.values()) {
            var queries = statements.get(route);
            for (int index = 0; index < queries.size(); index++) {
                appendPlan(report, connection, target, route, queries.get(index), skus, index);
            }
        }
    }

    static List<Integer> binds(Route route, String sql, int skus) {
        return binds(route, sql, skus, 0);
    }

    static List<Integer> binds(Route route, String sql, int skus, int index) {
        boolean flagBinds = KeyJoinPreflight.hasFlagBinds(sql);
        long placeholders = sql.chars().filter(character -> character == '?').count() - (flagBinds ? 2 : 0);
        var pagingBinds = pagingBinds(route, sql, skus, index, placeholders);
        if (!flagBinds) {
            return pagingBinds;
        }
        var binds = new ArrayList<>(List.of(1, 0));
        binds.addAll(pagingBinds);
        return binds;
    }

    private static List<Integer> pagingBinds(Route route, String sql, int skus, int index, long placeholders) {
        if (placeholders == 0 && (route == Route.COUNT
                || (route == Route.GROUPED_COUNT && GROUPED_BASELINE.matcher(sql).matches()))) {
            return List.of();
        }
        if (route != Route.COUNT) {
            int limit = switch (route) {
                case PAGE -> KeyJoinRoutes.PAGE_SIZE + 1;
                case INLINE_TOTAL -> KeyJoinRoutes.PAGE_SIZE;
                case GROUPED_COUNT -> 1;
                case EXPORT -> KeyJoinRoutes.exportPageSize(skus);
                case COUNT -> throw new IllegalArgumentException(route.toString());
            };
            int offset = index * limit;
            if (placeholders == 0 && hasInlineLimit(sql, offset, limit)) {
                return List.of();
            }
            if (placeholders == 1 && offset == 0 && LIMIT.matcher(sql).find()) {
                return List.of(limit);
            }
            if (placeholders == 2 && OFFSET_LIMIT.matcher(sql).find()) {
                return List.of(offset, limit);
            }
        }
        throw new IllegalStateException(route + ": unexpected bind shape: " + sql);
    }

    private static boolean hasInlineLimit(String sql, int offset, int limit) {
        // An explicit offset is rendered even when it is zero; at offset 0 the bare limit is accepted too.
        String bare = offset == 0 ? "limit " + limit + "|fetch first " + limit + " rows only|" : "";
        var bound = Pattern.compile(" (?:" + bare + "limit " + offset + ",\\s*" + limit + "|limit " + limit
                + " offset " + offset + "|offset " + offset + " rows fetch first " + limit + " rows only)\\)");
        return bound.matcher(sql).find();
    }

    private static void explain(StringBuilder report, Connection connection, String command, String sql,
            List<Integer> binds) throws SQLException {
        report.append(command).append('\n');
        try (var statement = connection.prepareStatement(command + " " + sql)) {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            for (int i = 0; i < binds.size(); i++) {
                statement.setInt(i + 1, binds.get(i));
            }
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalStateException("No plan returned for " + sql);
                }
                do {
                    report.append(rows.getString(1)).append('\n');
                } while (rows.next());
            }
        }
    }
}
