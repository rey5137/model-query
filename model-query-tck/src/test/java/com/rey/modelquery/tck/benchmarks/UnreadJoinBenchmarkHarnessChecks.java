package com.rey.modelquery.tck.benchmarks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.tck.benchmarks.BenchmarkDatabase.StatementCapture;
import com.rey.modelquery.tck.benchmarks.UnreadJoinQueries.Definition;
import com.rey.modelquery.tck.benchmarks.UnreadJoinQueries.Row;
import com.rey.modelquery.tck.benchmarks.UnreadJoinQueries.Shape;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Warmup;

class UnreadJoinBenchmarkHarnessChecks {
    private static final Pattern SKU_JOIN = Pattern.compile("\\bjoin\\s+" + KeyJoinDatabase.SKU_TABLE + "\\b");
    private static final Pattern LEFT_SKU_JOIN = Pattern.compile(
            "\\bleft\\s+(?:outer\\s+)?join\\s+" + KeyJoinDatabase.SKU_TABLE + "\\b");

    @Test
    void benchmark_annotations_and_parameters_match_spec() throws NoSuchFieldException {
        var shapeParam = UnreadJoinBenchmark.UnreadJoinState.class.getField("shape").getAnnotation(Param.class);
        assertThat(shapeParam.value()).containsExactly(
                Arrays.stream(Shape.values()).map(Enum::name).toArray(String[]::new));

        var defParam = UnreadJoinBenchmark.UnreadJoinState.class.getField("definition").getAnnotation(Param.class);
        assertThat(defParam.value()).containsExactly(Definition.FIXED.name(), Definition.PER_CALL.name());

        assertThat(UnreadJoinBenchmark.class.getAnnotation(BenchmarkMode.class).value())
                .containsExactly(Mode.AverageTime);
        assertThat(UnreadJoinBenchmark.class.getAnnotation(OutputTimeUnit.class).value())
                .isEqualTo(TimeUnit.MICROSECONDS);
        assertThat(UnreadJoinBenchmark.class.getAnnotation(Fork.class).value()).isEqualTo(2);
        var warmup = UnreadJoinBenchmark.class.getAnnotation(Warmup.class);
        assertThat(warmup.iterations()).isEqualTo(3);
        assertThat(warmup.time()).isEqualTo(1);
        var measurement = UnreadJoinBenchmark.class.getAnnotation(Measurement.class);
        assertThat(measurement.iterations()).isEqualTo(5);
        assertThat(measurement.time()).isEqualTo(1);
    }

    @Test
    void every_shape_renders_all_registered_joins_returns_50_rows_and_total_500_with_non_null_read_columns() {
        var capture = new StatementCapture();
        try (var source = UnreadJoinQueries.createSeededDataSource();
             var factory = KeyJoinDatabase.factory(source, capture)) {
            var cb = factory.getCriteriaBuilder();
            var renderOptions = UnreadJoinQueries.renderOptions(factory);
            var config = UnreadJoinQueries.config();

            for (Shape shape : Shape.values()) {
                var query = UnreadJoinQueries.buildDefinition(shape);

                assertThat(UnreadJoinQueries.build(query, cb, renderOptions)).isNotNull();

                capture.clear();
                var slice = UnreadJoinQueries.call(factory, config, query);

                assertThat(slice.content()).as("content size for %s", shape).hasSize(UnreadJoinQueries.PAGE_SIZE);
                assertThat(slice.total()).as("total for %s", shape).hasValue(UnreadJoinQueries.LINES);

                for (int i = 0; i < slice.content().size(); i++) {
                    Row row = slice.content().get(i);
                    long expectedId = i + 1L;
                    String expectedLabel = UnreadJoinQueries.skuLabel(UnreadJoinQueries.skuIdForLine(expectedId));
                    assertThat(row.id()).as("row id for %s", shape).isEqualTo(expectedId);
                    assertThat(row.labels()).as("read labels for %s", shape)
                            .hasSize(shape.readCount())
                            .doesNotContainNull()
                            .allSatisfy(label -> assertThat(label).isEqualTo(expectedLabel));
                }

                List<String> statements = List.copyOf(capture.captured());
                assertThat(statements).as("content + separate count SQL for %s", shape).hasSize(2);

                String countSql = statements.get(0).toLowerCase(Locale.ROOT);
                String contentSql = statements.get(1).toLowerCase(Locale.ROOT);

                assertThat(countSql).as("separate count statement for %s", shape).contains("count(");
                assertThat(contentSql).as("no inline window for %s", shape)
                        .doesNotContain("over(")
                        .doesNotContain("count(");

                assertThat(countMatches(SKU_JOIN, contentSql))
                        .as("content join count for %s", shape)
                        .isEqualTo(shape.totalJoins());
                assertThat(countMatches(SKU_JOIN, countSql))
                        .as("count SQL join count for %s", shape)
                        .isEqualTo(shape.totalJoins());

                int expectedLeftJoins = shape.joinKind() == JoinKind.LEFT ? shape.totalJoins() : 0;
                assertThat(countMatches(LEFT_SKU_JOIN, contentSql))
                        .as("content LEFT join count for %s", shape)
                        .isEqualTo(expectedLeftJoins);
                assertThat(countMatches(LEFT_SKU_JOIN, countSql))
                        .as("count SQL LEFT join count for %s", shape)
                        .isEqualTo(expectedLeftJoins);
            }
        }
    }

    @Test
    void runner_filters_and_json_sanitizer_work_and_reject_unknown_values() {
        assertThat(UnreadJoinBenchmarkRunner.parseShapes("INNER_14,ALL_14,READ_13_OF_14,READ_0_OF_14"))
                .containsExactly("INNER_14", "ALL_14", "READ_13_OF_14", "READ_0_OF_14");
        assertThat(UnreadJoinBenchmarkRunner.parseDefinitions("FIXED")).containsExactly("FIXED");
        assertThat(UnreadJoinBenchmarkRunner.parseBenchmarks("build")).containsExactly("build");

        assertThatThrownBy(() -> UnreadJoinBenchmarkRunner.parseShapes("NO_SUCH_SHAPE"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UnreadJoinBenchmarkRunner.parseDefinitions("NO_SUCH_DEF"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UnreadJoinBenchmarkRunner.parseBenchmarks("unknown"))
                .isInstanceOf(IllegalArgumentException.class);

        String sampleJson = """
                [
                  {
                    "jmhVersion" : "1.37",
                    "jvm" : "/opt/jdk-21/bin/java",
                    "jvmArgs" : [
                      "-Duser.timezone=UTC",
                      "-javaagent:/opt/tools/agent.jar"
                    ],
                    "benchmark" : "com.rey.modelquery.tck.benchmarks.UnreadJoinBenchmark.build"
                  }
                ]
                """;
        String sanitized = UnreadJoinBenchmarkRunner.sanitizeJson(sampleJson);
        assertThat(sanitized).doesNotContain("/opt/jdk-21").doesNotContain("/opt/tools");
        assertThat(sanitized).contains("\"jvm\" : \"java\"").contains("\"jvmArgs\" : []");
    }

    private static int countMatches(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }
}
