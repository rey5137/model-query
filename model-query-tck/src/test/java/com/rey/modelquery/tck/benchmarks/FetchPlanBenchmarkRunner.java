package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.jpa.DifferentialHooks.Reference;
import com.rey.modelquery.tck.benchmarks.BenchmarkDatabase.StatementCapture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.hibernate.SessionFactory;
import org.hibernate.Version;
import org.junit.jupiter.api.Test;
import org.openjdk.jmh.profile.GCProfiler;
import org.openjdk.jmh.results.format.ResultFormatType;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.OptionsBuilder;

/** Select each timing method separately under {@code -Pbenchmarks}. */
public class FetchPlanBenchmarkRunner {

    static final String RELEASE_ROUTES = benchmarkPattern("(?:full_[a-f]|page_[abdef])");
    static final String INFORMATIONAL_ROUTES = benchmarkPattern("(?:full|page)_[gh]");
    /**
     * The informational correlated-children route alone (R-QA-17); it accepts no reference switch, so only
     * {@link #runCorrelatedTimings} times it, never the informational runner a time route's switches pass.
     */
    static final String CORRELATED_ROUTE = "page_p_salesWithPromotions";
    static final String CORRELATED_ROUTES = benchmarkPattern("page_p");
    static final String PREFLIGHT_ROUTE_ARG = "-Dbenchmarks.preflight.route=";

    @Test
    void runReleaseTimings() throws Exception {
        runTimings(RELEASE_ROUTES, "", true, selectedTimeRoute());
    }

    @Test
    void runInformationalTimings() throws Exception {
        runTimings(INFORMATIONAL_ROUTES, "-informational", false, selectedTimeRoute());
    }

    @Test
    void runCorrelatedTimings() throws Exception {
        // Pinned, so the harness rejects every reference switch before any timing.
        runTimings(CORRELATED_ROUTES, "-informational", true, CORRELATED_ROUTE);
    }

    private static String selectedTimeRoute() {
        return System.getProperty(BenchmarkReferenceCheck.TIME_ROUTE_PROPERTY,
                BenchmarkReferenceCheck.DEFAULT_TIME_ROUTE);
    }

    private static void runTimings(String routes, String groupSuffix, boolean failOnError, String timeRoute)
            throws Exception {
        String referenceProperty = FetchPlanBenchmark.REFERENCE_PROPERTY;
        String references = System.getProperty(referenceProperty, "");
        var switches = FetchPlanBenchmark.referenceSwitches(references);
        BenchmarkReferenceCheck.requireSupported(timeRoute, switches);
        Path out = Path.of(System.getProperty("benchmarks.out.dir", "target/benchmarks"));
        Files.createDirectories(out);
        String version = Version.getVersionString();
        String suffix = groupSuffix + System.getProperty("benchmarks.out.suffix", "");
        Path json = out.resolve("performance-" + version + suffix + ".json");

        try (var database = BenchmarkDatabase.postgres()) {
            database.start();
            BenchmarkDatabase.seed(database);
            var jvmArgs = new ArrayList<>(List.of("-D" + BenchmarkDatabase.JDBC_URL + "=" + database.getJdbcUrl(),
                    "-Duser.timezone=UTC", "-Dbenchmarks.hibernate.version=" + version,
                    "-D" + referenceProperty + "=" + references));
            if (switches.length > 0) {
                var capture = new StatementCapture();
                try (var source = BenchmarkDatabase.createDataSource(database.getJdbcUrl(), 1);
                     var factory = BenchmarkDatabase.createSessionFactory(source, capture)) {
                    jvmArgs.add(verifiedRouteArgument(timeRoute, switches, factory, capture));
                }
            }
            var options = new OptionsBuilder()
                    .include(routes)
                    .jvmArgs(jvmArgs.toArray(String[]::new))
                    .addProfiler(GCProfiler.class)
                    .shouldFailOnError(failOnError)
                    .resultFormat(ResultFormatType.JSON)
                    .result(json.toString())
                    .output(out.resolve("jmh" + suffix + ".log").toString())
                    .build();
            new Runner(options).run();
        }
    }

    static String verifiedRouteArgument(String timeRoute, Reference[] switches, SessionFactory factory,
                                        StatementCapture capture) {
        BenchmarkReferenceCheck.verify(timeRoute, switches, factory, capture);
        return PREFLIGHT_ROUTE_ARG + timeRoute;
    }

    private static String benchmarkPattern(String routePrefix) {
        return "^" + Pattern.quote(FetchPlanBenchmark.class.getName()) + "\\." + routePrefix + "_.*$";
    }
}
