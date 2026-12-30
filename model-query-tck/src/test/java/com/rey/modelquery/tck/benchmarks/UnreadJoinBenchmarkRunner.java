package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.tck.benchmarks.UnreadJoinQueries.Definition;
import com.rey.modelquery.tck.benchmarks.UnreadJoinQueries.Shape;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.hibernate.Version;
import org.junit.jupiter.api.Test;
import org.openjdk.jmh.results.RunResult;
import org.openjdk.jmh.results.format.ResultFormatType;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

/** Select explicitly under the benchmarks profile to run the unread-join JMH timings. */
public class UnreadJoinBenchmarkRunner {
    static final String SHAPES_PROP = "benchmarks.unreadJoin.shapes";
    static final String DEFINITIONS_PROP = "benchmarks.unreadJoin.definitions";
    static final String BENCHMARKS_PROP = "benchmarks.unreadJoin.benchmarks";
    static final String FORKS_PROP = "benchmarks.unreadJoin.forks";
    static final String WARMUP_PROP = "benchmarks.unreadJoin.warmupIterations";
    static final String MEASUREMENT_PROP = "benchmarks.unreadJoin.measurementIterations";

    private static final Set<String> VALID_BENCHMARKS = Set.of("build", "call");
    private static final Pattern JVM_FIELD = Pattern.compile("(\"jvm\"\\s*:\\s*\")[^\"]*(\")");
    private static final Pattern JVM_ARGS_FIELD = Pattern.compile("(\"jvmArgs\"\\s*:\\s*\\[)[^\\]]*(\\])",
            Pattern.DOTALL);

    @Test
    void runUnreadJoinTimings() throws Exception {
        String[] shapes = parseShapes(System.getProperty(SHAPES_PROP));
        String[] definitions = parseDefinitions(System.getProperty(DEFINITIONS_PROP));
        List<String> benchmarks = parseBenchmarks(System.getProperty(BENCHMARKS_PROP));

        String suffix = System.getProperty("benchmarks.out.suffix", "");
        String run = "unread-join-" + Version.getVersionString() + suffix;
        Path output = Path.of(System.getProperty("benchmarks.out.dir", "target/benchmarks"));
        Files.createDirectories(output);
        Path jsonFile = output.resolve(run + ".json");
        Path logFile = output.resolve(run + ".log");

        String include = benchmarks.stream()
                .map(method -> "^" + Pattern.quote(UnreadJoinBenchmark.class.getName() + "." + method) + "$")
                .collect(Collectors.joining("|"));

        var builder = new OptionsBuilder()
                .include(include)
                .param("shape", shapes)
                .param("definition", definitions)
                .jvmArgsAppend("-Duser.timezone=UTC")
                .threads(1)
                .timeout(TimeValue.minutes(2))
                .shouldFailOnError(true)
                .resultFormat(ResultFormatType.JSON)
                .result(jsonFile.toString())
                .output(logFile.toString());

        applyOptionalInt(FORKS_PROP, builder::forks);
        applyOptionalInt(WARMUP_PROP, builder::warmupIterations);
        applyOptionalInt(MEASUREMENT_PROP, builder::measurementIterations);

        Collection<RunResult> results = new Runner(builder.build()).run();
        sanitizeJsonFile(jsonFile);
        System.out.println(formatSummaryTable(results));
    }

    static String[] parseShapes(String raw) {
        if (raw == null || raw.isBlank()) {
            return Arrays.stream(Shape.values()).map(Enum::name).toArray(String[]::new);
        }
        return splitCsv(raw).stream()
                .map(token -> Shape.valueOf(token).name())
                .toArray(String[]::new);
    }

    static String[] parseDefinitions(String raw) {
        if (raw == null || raw.isBlank()) {
            return Arrays.stream(Definition.values()).map(Enum::name).toArray(String[]::new);
        }
        return splitCsv(raw).stream()
                .map(token -> Definition.valueOf(token).name())
                .toArray(String[]::new);
    }

    static List<String> parseBenchmarks(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of("build", "call");
        }
        List<String> parsed = splitCsv(raw);
        for (String name : parsed) {
            if (!VALID_BENCHMARKS.contains(name)) {
                throw new IllegalArgumentException("Unknown unread-join benchmark: " + name
                        + " (expected one of " + VALID_BENCHMARKS + ")");
            }
        }
        return parsed;
    }

    static void sanitizeJsonFile(Path jsonFile) throws IOException {
        if (Files.exists(jsonFile)) {
            String content = Files.readString(jsonFile);
            Files.writeString(jsonFile, sanitizeJson(content));
        }
    }

    /** Strips local executable paths and JVM arguments from JMH JSON output. */
    static String sanitizeJson(String json) {
        String scrubbed = JVM_FIELD.matcher(json).replaceAll("$1java$2");
        return JVM_ARGS_FIELD.matcher(scrubbed).replaceAll("$1$2");
    }

    static String formatSummaryTable(Collection<RunResult> results) {
        List<RunResult> sorted = results.stream()
                .sorted(Comparator
                        .comparing((RunResult r) -> r.getParams().getParam("shape"))
                        .thenComparing(r -> r.getParams().getParam("definition"))
                        .thenComparing(r -> r.getPrimaryResult().getLabel()))
                .toList();
        var sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "%-16s %-10s %-10s %12s %12s %s%n",
                "shape", "definition", "benchmark", "score", "error", "unit"));
        sb.append(String.format(Locale.ROOT, "%-16s %-10s %-10s %12s %12s %s%n",
                "----------------", "----------", "----------", "------------", "------------", "------"));
        for (RunResult result : sorted) {
            String shape = result.getParams().getParam("shape");
            String definition = result.getParams().getParam("definition");
            var primary = result.getPrimaryResult();
            sb.append(String.format(Locale.ROOT, "%-16s %-10s %-10s %12.3f %12.3f %s%n",
                    shape, definition, primary.getLabel(), primary.getScore(), primary.getScoreError(),
                    primary.getScoreUnit()));
        }
        return sb.toString();
    }

    private static List<String> splitCsv(String raw) {
        List<String> tokens = Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        if (tokens.isEmpty()) {
            throw new IllegalArgumentException("Filter property must not be empty");
        }
        return tokens;
    }

    private static void applyOptionalInt(String property, java.util.function.IntConsumer consumer) {
        String raw = System.getProperty(property);
        if (raw != null && !raw.isBlank()) {
            int value = Integer.parseInt(raw.trim());
            if (value < 1) {
                throw new IllegalArgumentException(property + " must be positive");
            }
            consumer.accept(value);
        }
    }
}
