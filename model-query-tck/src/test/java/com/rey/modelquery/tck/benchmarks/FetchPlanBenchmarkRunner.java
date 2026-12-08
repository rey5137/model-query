package com.rey.modelquery.tck.benchmarks;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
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

    @Test
    void runReleaseTimings() throws Exception {
        runTimings(RELEASE_ROUTES, "", true);
    }

    @Test
    void runInformationalTimings() throws Exception {
        runTimings(INFORMATIONAL_ROUTES, "-informational", false);
    }

    private static void runTimings(String routes, String groupSuffix, boolean failOnError) throws Exception {
        String referenceProperty = FetchPlanBenchmark.REFERENCE_PROPERTY;
        String references = System.getProperty(referenceProperty, "");
        FetchPlanBenchmark.referenceSwitches(references);
        Path out = Path.of(System.getProperty("benchmarks.out.dir", "target/benchmarks"));
        Files.createDirectories(out);
        String version = Version.getVersionString();
        String suffix = groupSuffix + System.getProperty("benchmarks.out.suffix", "");
        Path json = out.resolve("performance-" + version + suffix + ".json");

        try (var database = BenchmarkDatabase.postgres()) {
            database.start();
            BenchmarkDatabase.seed(database);
            var options = new OptionsBuilder()
                    .include(routes)
                    .jvmArgs("-D" + BenchmarkDatabase.JDBC_URL + "=" + database.getJdbcUrl(),
                            "-Duser.timezone=UTC", "-Dbenchmarks.hibernate.version=" + version,
                            "-D" + referenceProperty + "=" + references)
                    .addProfiler(GCProfiler.class)
                    .shouldFailOnError(failOnError)
                    .resultFormat(ResultFormatType.JSON)
                    .result(json.toString())
                    .output(out.resolve("jmh" + suffix + ".log").toString())
                    .build();
            new Runner(options).run();
        }
    }

    private static String benchmarkPattern(String routePrefix) {
        return "^" + Pattern.quote(FetchPlanBenchmark.class.getName()) + "\\." + routePrefix + "_.*$";
    }
}
