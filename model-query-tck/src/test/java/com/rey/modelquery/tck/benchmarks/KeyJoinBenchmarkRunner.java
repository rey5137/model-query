package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.tck.benchmarks.BenchmarkDatabase.StatementCapture;
import com.rey.modelquery.tck.benchmarks.KeyJoinDatabase.Scale;
import com.rey.modelquery.tck.harness.KeyJoinDatabases;
import java.nio.file.Files;
import java.nio.file.Path;
import org.hibernate.Version;
import org.junit.jupiter.api.Test;
import org.openjdk.jmh.profile.GCProfiler;
import org.openjdk.jmh.results.format.ResultFormatType;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

/** Select explicitly under the benchmarks profile to run the RFC 0031 timings. */
public class KeyJoinBenchmarkRunner {
    static final String DEFAULT_ROUTE = "key_join_page";

    private static String method(String route) {
        return switch (route) {
            case "key_join_page" -> "page";
            case "key_join_count" -> "count";
            case "key_join_inlineTotal" -> "inlineTotal";
            case "key_join_groupedCount" -> "groupedCount";
            case "key_join_export" -> "export";
            default -> throw new IllegalArgumentException("Unknown key-join benchmark route " + route);
        };
    }

    @Test
    void runKeyJoinTimings() throws Exception {
        String route = System.getProperty("benchmarks.time.route", DEFAULT_ROUTE);
        String method = method(route);
        String reference = System.getProperty("benchmarks.reference", "").trim();
        String form = switch (reference) {
            case "" -> "PROVED";
            case "KEY_JOIN_PROOF" -> "GUARDED";
            default -> throw new IllegalArgumentException("Key-join routes require KEY_JOIN_PROOF as their reference");
        };
        var target = KeyJoinDatabase.target();
        int skus = KeyJoinDatabase.catalogueSize();
        String vendor = KeyJoinDatabases.benchmarkId(target);
        String suffix = System.getProperty("benchmarks.out.suffix", "");
        String run = "performance-" + Version.getVersionString() + suffix;
        Path output = Path.of(System.getProperty("benchmarks.out.dir", "target/benchmarks"));
        Files.createDirectories(output);

        try (var database = KeyJoinDatabases.benchmarkContainer(target)) {
            database.start();
            String url = database.getJdbcUrl();
            String serverVersion;
            Scale scale;
            try (var source = KeyJoinDatabase.dataSource(url)) {
                try (var connection = source.getConnection()) {
                    scale = KeyJoinDatabase.seed(connection, target, skus);
                    serverVersion = connection.getMetaData().getDatabaseProductVersion().split("\\s+")[0];
                }
                var capture = new StatementCapture();
                try (var factory = KeyJoinDatabase.factory(source, capture)) {
                    if (!scale.targetConstraint()) {
                        throw new IllegalStateException("The timing fixture needs a unique target key for the proof");
                    }
                    var verified = KeyJoinPreflight.verify(factory, capture, scale, scale.targetConstraint());
                    var statements = form.equals("PROVED") ? verified.proved() : verified.guarded();
                    var report = new StringBuilder("Hibernate ").append(Version.getVersionString()).append('\n')
                            .append(vendor).append(' ').append(serverVersion).append('\n')
                            .append(scale.lines()).append(" lines, ").append(scale.skus()).append(" SKUs\n")
                            .append("targetConstraint=").append(scale.targetConstraint()).append('\n')
                            .append("anchorIndex=").append(scale.anchorIndex()).append('\n')
                            .append("form=").append(form).append('\n');
                    try (var connection = source.getConnection()) {
                        KeyJoinPlans.appendPlans(report, connection, target, statements, skus);
                    }
                    Files.writeString(output.resolve(run + "-plans.txt"), report);
                }
            }

            var options = new OptionsBuilder()
                    .include("^" + java.util.regex.Pattern.quote(KeyJoinBenchmark.class.getName() + "." + method)
                            + "$")
                    .param("form", form)
                    .jvmArgsAppend("-D" + KeyJoinDatabase.JDBC_URL + "=" + url, "-Duser.timezone=UTC",
                            "-Dbenchmarks.hibernate.version=" + Version.getVersionString(),
                            "-Dbenchmarks.reference=" + reference, FetchPlanBenchmarkRunner.PREFLIGHT_ROUTE_ARG + route,
                            "-D" + KeyJoinDatabase.VENDOR + "=" + vendor,
                            "-D" + KeyJoinDatabase.VERSION + "=" + serverVersion,
                            "-D" + KeyJoinDatabase.SKUS + "=" + scale.skus(),
                            "-D" + KeyJoinDatabase.ANCHOR_INDEX + "=" + scale.anchorIndex())
                    .addProfiler(GCProfiler.class)
                    .threads(1)
                    .timeout(TimeValue.minutes(2))
                    .shouldFailOnError(true)
                    .resultFormat(ResultFormatType.JSON)
                    .result(output.resolve(run + ".json").toString())
                    .output(output.resolve(run + ".log").toString())
                    .build();
            new Runner(options).run();
        }
    }
}
