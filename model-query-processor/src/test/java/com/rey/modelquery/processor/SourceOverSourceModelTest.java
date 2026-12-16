package com.rey.modelquery.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;
import static com.rey.modelquery.processor.ProcessorHarness.classes;
import static com.rey.modelquery.processor.ProcessorHarness.compile;
import static com.rey.modelquery.processor.ProcessorHarness.errors;
import static com.rey.modelquery.processor.ProcessorHarness.generatedFlat;
import static com.rey.modelquery.processor.ProcessorHarness.source;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.testing.compile.Compilation;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.SourceQuery;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Source-over-source compile-time rules (R-SRC-16, R-PROC-40). */
class SourceOverSourceModelTest {

    private static final String HEADER = """
            package shop;
            import com.rey.modelquery.annotations.Aggregate;
            import com.rey.modelquery.annotations.AggregateFunction;
            import com.rey.modelquery.annotations.Column;
            import com.rey.modelquery.annotations.Depth;
            import com.rey.modelquery.annotations.Discriminator;
            import com.rey.modelquery.annotations.FilterColumn;
            import com.rey.modelquery.annotations.GroupBy;
            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.SourceModel;
            import com.rey.modelquery.annotations.Window;
            import com.rey.modelquery.annotations.WindowFunction;
            import com.rey.modelquery.annotations.WindowFrame;
            """;

    private static final JavaFileObject ENTITY = source("shop.Item", """
            package shop;
            import jakarta.persistence.Column;
            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            @Entity public class Item {
                @Id Long id;
                @Column(nullable = false) String name;
                Long amount;
            }
            """);

    private static final JavaFileObject INNER = model("Inner", "Item", "@PrimaryKey Long id, String name, Long amount");

    private static final JavaFileObject TIMES = source("shop.Times", """
            package shop;
            @jakarta.persistence.Entity public class Times {
                @jakarta.persistence.Id Long id;
                java.sql.Timestamp start;
                java.sql.Timestamp end;
            }
            """);

    @Test
    void ac_gen_38_window_reads_raw_timestamp_despite_instant_projection() {
        assertThat(compile(TIMES, model("Ranked", "Times", """
                @PrimaryKey Long id, java.time.Instant end,
                @Window(function = WindowFunction.LAG, argument = "start", fallback = "end", orderBy = "id")
                java.sql.Timestamp previous"""))).succeeded();
    }

    @Test
    void ac_proc_32_extrema_with_built_in_converters_cannot_supply_fallbacks() {
        assertWindowError(compile(TIMES, model("Ranked", "Times", """
                @PrimaryKey @GroupBy Long id,
                @Aggregate(fn = AggregateFunction.MIN, attribute = "start") java.time.Instant earliest,
                @Aggregate(fn = AggregateFunction.MAX, attribute = "end") java.time.Instant latest,
                @Window(function = WindowFunction.LAG, argument = "earliest", fallback = "latest", orderBy = "id")
                java.time.Instant previous""")));
    }

    @Test
    void ac_proc_32_first_by_keeps_the_selected_mapping() {
        assertWindowError(compile(MAPPED, model("Ranked", "Data", """
                @PrimaryKey @GroupBy Long id,
                @Aggregate(fn = AggregateFunction.FIRST_BY, attribute = "encoded", orderBy = "id") String first,
                @Window(function = WindowFunction.LAG, argument = "first", fallbackValue = "x", orderBy = "id")
                String previous""")));
    }

    @Test
    void ac_proc_32_inner_lag_keeps_the_converter() {
        assertWindowError(compile(MAPPED, model("Inner", "Data", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.LAG, argument = "encoded", orderBy = "id") String prior"""),
                model("Ranked", "Inner", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.LAG, argument = "prior", fallbackValue = "x", orderBy = "id")
                String previous""")));
    }

    @Test
    void ac_proc_32_inner_lag_keeps_the_enum_mapping() {
        assertThat(compile(MAPPED, model("Inner", "Data", """
                @PrimaryKey Long id, jakarta.persistence.EnumType label,
                @Window(function = WindowFunction.LAG, argument = "label", orderBy = "id")
                jakarta.persistence.EnumType prior"""), model("Ranked", "Inner", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.LAG, argument = "prior", fallback = "label", orderBy = "id")
                jakarta.persistence.EnumType previous"""))).succeeded();
    }

    @Test
    void ac_proc_32_ordered_aggregate_requires_a_frame() {
        assertWindowError(compile(ENTITY, model("Ranked", "Item", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.SUM, argument = "amount", orderBy = "id") Long running""")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "NTILE", "NTILE, buckets = 0", "NTILE, buckets = 2, offset = 1",
            "NTILE, buckets = 2, argument = \"amount\"", "RANK, buckets = 2", "RANK, nth = 1",
            "RANK, fallback = \"id\"", "RANK, fallbackValue = {}", "RANK, fallback = \"\"",
            "NTH_VALUE, argument = \"amount\", frame = WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW",
            "NTH_VALUE, nth = 0, argument = \"amount\", frame = WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW",
            "NTH_VALUE, nth = 2, argument = \"amount\"",
            "NTH_VALUE, nth = 2, argument = \"amount\", frame = WindowFrame.RANGE_UNBOUNDED_PRECEDING_TO_CURRENT_ROW",
            "LAG, argument = \"amount\", offset = 0", "LEAD, argument = \"amount\", fallback = \"missing\"",
            "LAG, argument = \"amount\", fallback = \"name\"",
            "LAG, argument = \"amount\", fallback = \"id\", fallbackValue = \"0\"",
            "LAG, argument = \"amount\", fallbackValue = {\"1\", \"2\"}",
            "LAG, argument = \"amount\", fallbackValue = \"+1\"",
            "PERCENT_RANK", "CUME_DIST",
            "NTILE, buckets = 2, frame = WindowFrame.ROWS_CURRENT_ROW_TO_UNBOUNDED_FOLLOWING"
    })
    void ac_proc_32_refuses_misplaced_missing_or_invalid_window_terms(String terms) {
        Compilation compilation = compile(ENTITY, model("Ranked", "Item", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.%s, orderBy = "id") Long result""".formatted(terms)));
        assertThat(compilation).failed();
        assertThat(errors(compilation)).anyMatch(error -> error.startsWith(DiagnosticCode.MQ3032.code()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Byte 128", "Short -32769", "Integer 2147483648", "Long 9223372036854775808",
            "java.math.BigInteger 1.0", "java.math.BigDecimal 1e2", "Float NaN", "Double Infinity",
            "Float 999999999999999999999999999999999999999999", "Boolean TRUE", "java.time.LocalDate 0",
            "java.util.Date 0", "java.util.Calendar 0", "java.time.DayOfWeek MONDAY",
            "@jakarta.persistence.Convert|String x", "@jakarta.persistence.Enumerated|String x",
            "@jakarta.persistence.Temporal(jakarta.persistence.TemporalType.DATE)|String x"})
    void ac_proc_32_refuses_literals_outside_the_grammar(String test) {
        String[] parts = test.split(" ");
        String type = parts[0].substring(parts[0].indexOf('|') + 1);
        Compilation compilation = compile(source("shop.Data", """
                package shop;
                @jakarta.persistence.Entity public class Data {
                    @jakarta.persistence.Id Long id;
                    %s amount;
                }
                """.formatted(parts[0].replace('|', ' '))), model("Ranked", "Data", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.LAG, argument = "amount", orderBy = "id",
                        fallbackValue = "%s") %s result""".formatted(parts[1], type)));
        assertThat(compilation).failed();
        assertThat(errors(compilation)).anyMatch(error -> error.startsWith(DiagnosticCode.MQ3032.code()));
    }

    @Test
    void ac_proc_32_grouped_fallback_must_name_a_group_key_or_an_aggregate() {
        String fields = """
                @PrimaryKey @GroupBy Long id, @Aggregate(fn = AggregateFunction.COUNT) Long count,
                @Window(function = WindowFunction.LEAD, argument = "count", fallback = "%s", orderBy = "id")
                Long next""";
        assertThat(compile(ENTITY, model("Ranked", "Item", fields.formatted("id")))).succeeded();
        assertThat(compile(ENTITY, model("Ranked", "Item", fields.formatted("count")))).succeeded();
        Compilation invalid = compile(ENTITY, model("Ranked", "Item", fields.formatted("amount")));
        assertWindowError(invalid);
        assertThat(errors(invalid)).anyMatch(error -> error.contains("fallback 'amount' is neither a group key"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Byte -128", "Short 32767", "int -1", "Long 9223372036854775807",
            "java.math.BigInteger 9223372036854775808", "java.math.BigDecimal -2.50",
            "Float 0.5", "Double -0.25", "Boolean false", "String text"})
    void ac_gen_38_literal_withers_accept_each_grammar_type(String test) {
        String[] parts = test.split(" ");
        Compilation compilation = compile(source("shop.Data", """
                package shop;
                @jakarta.persistence.Entity public class Data {
                    @jakarta.persistence.Id Long id;
                    %s amount;
                }
                """.formatted(parts[0])), model("Ranked", "Data", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.LEAD, argument = "amount", orderBy = "id",
                        fallbackValue = "%s") %s result""".formatted(parts[1],
                                parts[0].equals("int") ? "Integer" : parts[0])));
        assertThat(compilation).succeeded();
        assertThat(generatedFlat(compilation, "shop.QRanked")).contains(".withFallback(");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NTILE", "PERCENT_RANK", "CUME_DIST"})
    void ac_proc_32_partition_functions_require_order_and_refuse_frames(String function) {
        String term = function.equals("NTILE") ? ", buckets = 2" : "";
        String type = function.equals("NTILE") ? "Long" : "Double";
        String fields = "@PrimaryKey Long id, @Window(function = WindowFunction." + function + term + "%s) "
                + type + " result";
        Compilation missing = compile(ENTITY, model("Ranked", "Item", fields.formatted("")));
        assertWindowError(missing);
        assertThat(errors(missing)).anyMatch(error -> error.contains("add orderBy"));
        Compilation frame = compile(ENTITY, model("Ranked", "Item", fields.formatted(
                ", orderBy = \"id\", frame = WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW")));
        assertWindowError(frame);
        assertThat(errors(frame)).anyMatch(error -> error.contains("takes no frame"));
        Compilation valid = compile(ENTITY, model("Ranked", "Item", fields.formatted(", orderBy = \"id\"")),
                summary("Ranked", type + " result"));
        assertThat(valid).succeeded();
    }

    @Test
    void ac_gen_38_fallback_uses_the_entity_attribute_even_when_the_window_has_the_same_name() {
        assertThat(compile(ENTITY, model("Ranked", "Item", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.LAG, argument = "id", fallback = "amount", orderBy = "id")
                Long amount"""))).succeeded();
    }

    @Test
    void ac_gen_38_fallback_uses_the_entity_type_before_projection() {
        assertThat(compile(ENTITY, source("shop.Code", """
                package shop;
                public class Code implements com.rey.modelquery.core.ColumnConverter<Long, String> {
                    public Long toModel(String value) { return Long.valueOf(value); }
                    public String toAttribute(Long value) { return value.toString(); }
                }
                """), model("Ranked", "Item", """
                @PrimaryKey Long id, @Column(attribute = "name", converter = Code.class) Long code,
                @Window(function = WindowFunction.LAG, argument = "name", fallback = "name", orderBy = "id")
                String previous"""))).succeeded();
    }

    private static final JavaFileObject MAPPED = source("shop.Data", """
            package shop;
            import jakarta.persistence.*;
            @MappedSuperclass class Base { String inherited; @Convert String inheritedPlain; }
            @Embeddable class Address { String street; String city; }
            @Entity @Convert(attributeName = "inherited")
            @Convert(attributeName = "inheritedPlain", disableConversion = true)
            public class Data extends Base {
                @Id Long id;
                @Convert String encoded;
                @Convert(disableConversion = true) String plain;
                @Embedded @Convert(attributeName = "street") Address address;
                @Enumerated EnumType status;
                @Enumerated(EnumType.STRING) EnumType label;
                @Temporal(TemporalType.DATE) java.util.Date day;
                @Temporal(TemporalType.TIME) java.util.Date time;
            }
            """);

    @ParameterizedTest
    @ValueSource(strings = {"encoded plain String", "plain encoded String", "status label jakarta.persistence.EnumType",
            "day time java.util.Date"})
    void ac_proc_32_term_fallback_refuses_converters_and_mapping_mismatches(String pair) {
        String[] parts = pair.split(" ");
        assertWindowError(compile(MAPPED, model("Ranked", "Data", """
                @PrimaryKey Long id, @Window(function = WindowFunction.LAG, argument = "%s", fallback = "%s",
                        orderBy = "id") %s previous""".formatted(parts[0], parts[1], parts[2]))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"inherited", "address.street"})
    void ac_proc_32_conversion_overrides_follow_the_attribute_path(String path) {
        assertWindowError(compile(MAPPED, model("Ranked", "Data", """
                @PrimaryKey Long id, @Window(function = WindowFunction.LAG, argument = "%s", fallbackValue = "x",
                        orderBy = "id") String previous""".formatted(path))));
    }

    @Test
    void ac_proc_32_disabled_and_sibling_conversions_allow_literals() {
        assertThat(compile(MAPPED, model("Ranked", "Data", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.LAG, argument = "plain", fallbackValue = "x", orderBy = "id")
                String previous,
                @Window(function = WindowFunction.LEAD, argument = "inheritedPlain",
                        fallbackValue = "x", orderBy = "id") String inheritedNext,
                @Window(function = WindowFunction.LEAD, argument = "address.city", fallbackValue = "x", orderBy = "id")
                String next"""))).succeeded();
    }

    @Test
    void ac_proc_32_count_does_not_inherit_a_same_named_attribute_mapping() {
        assertThat(compile(MAPPED, model("Ranked", "Data", """
                @PrimaryKey @GroupBy Long id, @Aggregate(fn = AggregateFunction.COUNT) Long status,
                @Window(function = WindowFunction.LAG, argument = "status", fallbackValue = "0", orderBy = "id")
                Long previous"""))).succeeded();
    }

    @ParameterizedTest
    @ValueSource(strings = {"MIN", "MAX"})
    void ac_proc_32_extrema_inherit_the_operand_mapping(String fn) {
        assertWindowError(compile(MAPPED, model("Ranked", "Data", """
                @PrimaryKey @GroupBy Long id, @Aggregate(fn = AggregateFunction.%s, attribute = "encoded") String value,
                @Window(function = WindowFunction.LAG, argument = "value", fallbackValue = "x", orderBy = "id")
                String previous""".formatted(fn))));
    }

    @Test
    void ac_proc_32_nth_value_requires_an_argument_and_order() {
        String fields = """
                @PrimaryKey Long id, @Window(function = WindowFunction.NTH_VALUE, nth = 2,
                        frame = WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW, %s) Long second""";
        assertWindowError(compile(ENTITY, model("Ranked", "Item", fields.formatted("argument = \"amount\""))));
        assertWindowError(compile(ENTITY, model("Ranked", "Item", fields.formatted("orderBy = \"id\""))));
    }

    @Test
    void ac_proc_32_a_window_result_is_not_a_fallback_term() {
        assertWindowError(compile(ENTITY, model("Ranked", "Item", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.ROW_NUMBER, orderBy = "id") Long position,
                @Window(function = WindowFunction.LEAD, argument = "amount", orderBy = "id",
                        fallback = "position") Long next""")));
    }

    @Test
    void ac_proc_32_nth_value_preserves_string_and_ntile_requires_long() {
        String nth = """
                @PrimaryKey Long id, @Window(function = WindowFunction.NTH_VALUE, argument = "name", nth = 2,
                        orderBy = "id", frame = WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW) %s second""";
        assertThat(compile(ENTITY, model("Ranked", "Item", nth.formatted("String")))).succeeded();
        assertWindowError(compile(ENTITY, model("Ranked", "Item", nth.formatted("Long"))));
        assertWindowError(compile(ENTITY, model("Ranked", "Item", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.NTILE, buckets = 2, orderBy = "id") Integer bucket""")));
    }

    private static void assertWindowError(Compilation compilation) {
        assertThat(compilation).failed();
        assertThat(errors(compilation)).anyMatch(error -> error.startsWith(DiagnosticCode.MQ3032.code()));
    }

    @Test
    void ac_gen_38_written_members_generate_typed_withers() {
        Compilation compilation = compile(ENTITY, model("Ranked", "Item", """
                @PrimaryKey Long id, Long amount,
                @Window(function = WindowFunction.NTILE, buckets = 4, orderBy = "id") Long bucket,
                @Window(function = WindowFunction.NTH_VALUE, argument = "amount", nth = 2, orderBy = "id",
                        frame = WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW) Long second,
                @Window(function = WindowFunction.LEAD, argument = "amount", offset = 1, orderBy = "id",
                        fallback = "id") Long next,
                @Window(function = WindowFunction.LAG, argument = "amount", orderBy = "id",
                        fallbackValue = "0") Long previous,
                @Window(function = WindowFunction.LAG, argument = "name", orderBy = "id",
                        fallbackValue = "") String before"""));
        assertThat(compilation).succeeded();
        assertThat(generatedFlat(compilation, "shop.QRanked"))
                .contains(".withBuckets(4)", ".withNth(2)", ".withOffset(1)", ".withFallback(ID)",
                        ".withFallback(Long.valueOf(\"0\"))", ".withFallback(\"\")");
    }

    // AC-PROC-38
    @Test
    void ac_proc_38_a_self_rooted_source_reports_a_cycle() {
        Compilation compilation = compile(model("A", "A", "@PrimaryKey Long id"));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(
                message(DiagnosticCode.MQ3038, "A: root chain cycles through A"));
    }

    // AC-PROC-38
    @Test
    void ac_proc_38_mutually_rooted_sources_report_cycles() {
        Compilation compilation = compile(model("A", "B", "@PrimaryKey Long id"),
                model("B", "A", "@PrimaryKey Long id"));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                message(DiagnosticCode.MQ3038, "A: root chain cycles through A"),
                message(DiagnosticCode.MQ3038, "B: root chain cycles through B"));
    }

    // AC-PROC-41
    @Test
    void ac_proc_41_a_source_rooted_at_a_branch_must_root_at_its_shape() {
        Compilation compilation = compile(ENTITY, INNER, source("shop.Branch", HEADER + """
                @SourceModel(root = Item.class, shape = Inner.class)
                public record Branch(@PrimaryKey Long id, String name, Long amount) {}
                """), model("Outer", "Branch", "@PrimaryKey Long id"));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3041,
                "Outer: root Branch is a branch and cannot be read directly; root at the shape Inner instead"));
    }

    // AC-PROC-41
    @Test
    void ac_proc_41_a_query_model_rooted_at_a_branch_must_root_at_its_shape() {
        Compilation compilation = compile(ENTITY, INNER, source("shop.Branch", HEADER + """
                @SourceModel(root = Item.class, shape = Inner.class)
                public record Branch(@PrimaryKey Long id, String name, Long amount) {}
                """), source("shop.Reader", HEADER + """
                @com.rey.modelquery.annotations.QueryModel(root = Branch.class)
                public record Reader(@PrimaryKey Long id) {}
                """));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3041,
                "Reader: root Branch is a branch and cannot be read directly; root at the shape Inner instead"));
    }

    @Test
    void ac_src_28_a_deferred_branch_contributes_group_key_nullability() {
        Compilation compilation = javac().withProcessors(new ModelQueryProcessor(), new SourceGenerator(Map.of(
                "shop.NullableItem", """
                        package shop;
                        @jakarta.persistence.Entity public class NullableItem {
                            @jakarta.persistence.Id Long id;
                            String name;
                        }
                        """,
                "shop.Shape", HEADER + """
                        @SourceModel(root = Item.class)
                        public record Shape(@PrimaryKey Long id, String name) {}
                        """,
                "shop.Summary", HEADER + """
                        @SourceModel(root = Shape.class)
                        public record Summary(@PrimaryKey @GroupBy String name) {}
                        """))).compile(ENTITY, source("shop.Branch", HEADER + """
                @SourceModel(root = NullableItem.class, shape = Shape.class)
                public record Branch(@PrimaryKey Long id, String name) {}
                """));

        assertNullable(compilation, "Shape", "name");
    }

    // AC-PROC-41
    @Test
    void ac_proc_41_a_deferred_branch_makes_a_source_over_a_source_a_shape() {
        Compilation compilation = javac().withProcessors(new ModelQueryProcessor(), new SourceGenerator(Map.of(
                "shop.NullableItem", """
                        package shop;
                        @jakarta.persistence.Entity public class NullableItem { @jakarta.persistence.Id Long id; }
                        """,
                "shop.Outer", HEADER + """
                        @SourceModel(root = Inner.class)
                        public record Outer(@PrimaryKey Long id) {}
                        """))).compile(ENTITY, INNER, source("shop.Branch", HEADER + """
                @SourceModel(root = NullableItem.class, shape = Outer.class)
                public record Branch(@PrimaryKey Long id) {}
                """));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                message(DiagnosticCode.MQ3041, "Outer: a source over Inner cannot be a shape"),
                message(DiagnosticCode.MQ3041, "Branch: the shape Outer is a source over Inner; "
                        + "a source over a source cannot be a shape"));
    }

    @Test
    void ac_src_26_source_over_plain_source_reads_cte_columns_and_can_add_a_window() {
        Compilation compilation = compile(ENTITY, INNER, model("Ranked", "Inner", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.ROW_NUMBER, orderBy = "name") Long rank"""));

        assertThat(compilation).succeeded();
        assertThat(generatedFlat(compilation, "shop.QRanked"))
                .contains("TableField.source(Inner.class)", "QInner.NAME");
    }

    @Test
    void ac_src_33_a_source_over_a_source_queries_its_own_source_query() {
        Compilation compilation = compile(ENTITY, INNER, model("Ranked", "Inner", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.ROW_NUMBER, orderBy = "name") Long rank"""),
                source("shop.ReadRanked", """
                        package shop;
                        import com.rey.modelquery.core.ModelQuery;
                        public class ReadRanked {
                            public static ModelQuery<Ranked, Long, Ranked> read() {
                                var inner = QInner.source().build();
                                var ranked = QRanked.source(inner).build();
                                return QRanked.query(ranked).select(QRanked.Rows.DEFAULT).build();
                            }
                        }
                        """));

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(generatedFlat(compilation, "shop.QRanked"))
                .contains("ModelQuery.Builder<Ranked, Long, Ranked> query(SourceQuery<Ranked> source)",
                        "ModelQuery.builder(Rows.ROOT, Rows.MAPPER, source).primaryKey(Rows.KEY)");
    }

    @Test
    void ac_src_26_a_source_filter_aliases_an_inner_cte_column() {
        Compilation compilation = compile(ENTITY, INNER, source("shop.Filtered", HEADER + """
                @FilterColumn(name = "NAME_FILTER", path = "name")
                @SourceModel(root = Inner.class)
                public record Filtered(@PrimaryKey Long id) {}
                """));

        assertThat(compilation).succeeded();
        assertThat(generatedFlat(compilation, "shop.QFiltered"))
                .contains("NAME_FILTER = ColumnField.over(Filtered.class, ROOT, QInner.NAME);");
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "name.value"})
    void ac_src_26_a_source_filter_must_name_one_inner_cte_column(String path) {
        Compilation compilation = compile(ENTITY, INNER, source("shop.Filtered", HEADER + """
                @FilterColumn(name = "NAME_FILTER", path = "%s")
                @SourceModel(root = Inner.class)
                public record Filtered(@PrimaryKey Long id) {}
                """.formatted(path)));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3011,
                "Filtered @FilterColumn(NAME_FILTER): '" + path + "' is no field of Inner; "
                        + "a source filter reads one CTE column by field name"));
    }

    // AC-PROC-31
    @Test
    void ac_src_26_a_source_over_a_source_needs_the_inner_key_fields() {
        Compilation compilation = compile(ENTITY, INNER, model("WrongKey", "Inner", "@PrimaryKey String name"));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3031,
                "WrongKey: @PrimaryKey must be Inner's key fields 'id'; an ungrouped source reads one row per key "
                        + "of the inner source Inner; group the source to key it by its @GroupBy columns"));
    }

    @Test
    void ac_src_26_a_source_over_a_source_rejects_duplicate_key_aliases() {
        Compilation compilation = compile(ENTITY, INNER, model("WrongKey", "Inner", """
                @PrimaryKey Long id, @PrimaryKey @Column(attribute = "id") Long other"""));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).anyMatch(error -> error.startsWith(DiagnosticCode.MQ3031.code()));
    }

    @Test
    void ac_src_27_a_grouped_inner_source_exposes_non_nullable_count() {
        Compilation compilation = compile(ENTITY, model("Counts", "Item", """
                @PrimaryKey @GroupBy String name, @Aggregate(fn = AggregateFunction.COUNT) Long count"""),
                model("Summary", "Counts", """
                        @PrimaryKey @GroupBy Long count, @Aggregate(fn = AggregateFunction.COUNT) Long groups"""));

        assertThat(compilation).succeeded();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROW_NUMBER", "RANK", "DENSE_RANK", "COUNT", "SUM"})
    void ac_src_26_group_key_nullability_follows_the_inner_window(String function) {
        String argument = function.equals("COUNT") || function.equals("SUM")
                ? ", argument = \"amount\", frame = WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW" : "";
        Compilation compilation = compile(ENTITY, model("Ranked", "Item", """
                @PrimaryKey Long id,
                @Window(function = WindowFunction.%s, orderBy = "id"%s) Long rank""".formatted(function, argument)),
                summary("Ranked", "Long rank"));

        if (function.equals("SUM")) {
            assertNullable(compilation, "Ranked", "rank");
        } else {
            assertThat(compilation).succeeded();
        }
    }

    @Test
    void ac_src_26_mapped_nullability_is_inherited_through_three_levels() {
        Compilation compilation = compile(ENTITY, INNER, model("Middle", "Inner", "@PrimaryKey Long id, Long amount"),
                summary("Middle", "Long amount"));

        assertNullable(compilation, "Middle", "amount");
    }

    @Test
    void ac_src_26_non_nullable_mapped_group_key_can_have_an_aggregate() {
        Compilation compilation = compile(ENTITY, INNER, summary("Inner", "String name"));

        assertThat(compilation).succeeded();
    }

    @Test
    void ac_src_28_group_key_is_nullable_when_any_shape_branch_is_nullable() {
        JavaFileObject nullable = source("shop.NullableItem", """
                package shop;
                @jakarta.persistence.Entity public class NullableItem {
                    @jakarta.persistence.Id Long id;
                    String name;
                }
                """);
        Compilation compilation = compile(ENTITY, nullable,
                model("Shape", "Item", "@PrimaryKey Long id, String name"),
                source("shop.Branch", HEADER + """
                        @SourceModel(root = NullableItem.class, shape = Shape.class)
                        public record Branch(@PrimaryKey Long id, String name) {}
                        """), summary("Shape", "String name"));

        assertNullable(compilation, "Shape", "name");
    }

    @Test
    void ac_src_29_recursive_depth_is_a_non_nullable_group_key() {
        Compilation compilation = compile(ENTITY,
                model("Walk", "Item", "@PrimaryKey Long id, @Depth Integer level"), summary("Walk", "Integer level"));

        assertThat(compilation).succeeded();
    }

    // AC-PROC-41
    @Test
    void ac_proc_41_a_source_over_a_source_cannot_be_recursive() {
        Compilation compilation = compile(ENTITY, INNER,
                model("Outer", "Inner", "@PrimaryKey Long id, @Depth Integer level"));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3041,
                "Outer: a source over Inner cannot be recursive"));
    }

    // AC-PROC-41
    @Test
    void ac_proc_41_a_source_over_a_source_cannot_be_a_branch() {
        Compilation compilation = compile(ENTITY, INNER, source("shop.Outer", HEADER + """
                @SourceModel(root = Inner.class, shape = Inner.class)
                public record Outer(@PrimaryKey Long id, String name, Long amount) {}
                """));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3041,
                "Outer: a source over Inner cannot be a branch"));
    }

    // AC-PROC-41
    @Test
    void ac_proc_41_a_source_over_a_source_cannot_be_a_shape() {
        Compilation compilation = compile(ENTITY, INNER, model("Outer", "Inner", "@PrimaryKey Long id"),
                source("shop.Branch", HEADER + """
                        @SourceModel(root = Item.class, shape = Outer.class)
                        public record Branch(@PrimaryKey Long id) {}
                        """));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(
                message(DiagnosticCode.MQ3041, "Outer: a source over Inner cannot be a shape"),
                message(DiagnosticCode.MQ3041, "Branch: the shape Outer is a source over Inner; "
                        + "a source over a source cannot be a shape"));
    }

    @Test
    void ac_src_26_a_source_field_must_have_the_inner_fields_type() {
        Compilation compilation = compile(ENTITY, INNER, model("Outer", "Inner", "@PrimaryKey Long id, Long name"));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3002,
                "Outer.name: model type Long, the source's name is String"));
    }

    @Test
    void ac_src_26_an_inner_aggregate_other_than_count_is_nullable() {
        Compilation compilation = compile(ENTITY, model("Totals", "Item", """
                @PrimaryKey @GroupBy String name,
                @Aggregate(fn = AggregateFunction.SUM, attribute = "amount") Long total
                """), summary("Totals", "Long total"));

        assertNullable(compilation, "Totals", "total");
    }

    @Test
    void ac_src_28_a_shape_discriminator_is_a_non_nullable_group_key() {
        Compilation compilation = compile(ENTITY, model("Shape", "Item", """
                @PrimaryKey @Discriminator("ITEM") String kind, @PrimaryKey Long id"""),
                summary("Shape", "String kind"));

        assertThat(compilation).succeeded();
    }

    // AC-PROC-31
    @Test
    void ac_src_26_a_grouped_source_over_a_source_needs_the_full_group_key() {
        Compilation compilation = compile(ENTITY, INNER, model("Summary", "Inner", """
                @PrimaryKey @GroupBy Long id, @GroupBy String name, @Aggregate(fn = AggregateFunction.COUNT) Long count
                """));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3031,
                "Summary: @PrimaryKey must be every @GroupBy column of the source, 'id', 'name', "
                        + "since a group is one row"));
    }

    @Test
    void ac_src_26_a_source_filter_cannot_alias_a_join() {
        Compilation compilation = compile(ENTITY, INNER, source("shop.Filtered", HEADER + """
                @FilterColumn(name = "NAME_FILTER", path = "name", alias = "joined")
                @SourceModel(root = Inner.class)
                public record Filtered(@PrimaryKey Long id) {}
                """));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3011,
                "Filtered @FilterColumn(NAME_FILTER): a source column has no join to alias"));
    }

    @Test
    void ac_src_26_a_source_filter_inherits_the_inner_converter() {
        Compilation compilation = compile(ENTITY, INNER, source("shop.Filtered", HEADER + """
                @FilterColumn(name = "NAME_FILTER", path = "name", converter = String.class)
                @SourceModel(root = Inner.class)
                public record Filtered(@PrimaryKey Long id) {}
                """));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3014,
                "Filtered @FilterColumn(NAME_FILTER): a source filter reads its source column's converter; "
                        + "drop converter"));
    }

    @Test
    void ac_src_26_to_31_generated_factories_build_all_inner_kinds_and_three_levels() throws Exception {
        Compilation compilation = compile(ENTITY, INNER,
                model("Plain", "Inner", "@PrimaryKey Long id, String name"),
                model("Third", "Plain", "@PrimaryKey Long id, String name"),
                summary("Inner", "Long id"),
                model("OverSummary", "Summary", "@PrimaryKey Long id, Long count"),
                model("Shape", "Item", "@PrimaryKey @Discriminator(\"A\") String kind, @PrimaryKey Long id"),
                source("shop.Branch", HEADER + """
                        @SourceModel(root = Item.class, shape = Shape.class)
                        public record Branch(@PrimaryKey @Discriminator("B") String kind, @PrimaryKey Long id) {}
                        """),
                model("OverUnion", "Shape", "@PrimaryKey String kind, @PrimaryKey Long id"),
                model("Walk", "Item", "@PrimaryKey Long id, Long amount, @Depth Integer level"),
                model("OverWalk", "Walk", "@PrimaryKey Long id, Integer level"),
                source("shop.UseSources", """
                        package shop;
                        import com.rey.modelquery.core.SourceQuery;
                        import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
                        public class UseSources {
                            public static List<SourceQuery<?>> build() {
                                var plain = QPlain.source(QInner.source().build()).build();
                                var grouped = QSummary.source(QInner.source().build()).build();
                                var union = QShape.source().build().unionAll(QBranch.source().build());
                                var walk = QWalk.source()
                                        .recursive(s -> s.childKey(QWalk.AMOUNT).parentKey(QWalk.ID), 4).build();
                                var tree = QWalk.source()
                                        .tree(s -> s.childKey(QWalk.AMOUNT).parentKey(QWalk.ID), 4).build();
                                return List.of(plain, grouped, QOverSummary.source(grouped).build(),
                                        QOverUnion.source(union).build(), QOverWalk.source(walk).build(),
                                        QOverWalk.source(tree).build(), QThird.source(plain).build());
                            }
                        }
                        """));
        assertThat(compilation).succeeded();
        assertThat(generatedFlat(compilation, "shop.QPlain"))
                .contains("@Incubating", "source(SourceQuery<Inner> inner)",
                        "SourceQuery.builder(Plain.class, ROOT, ALL, KEY, inner)");
        assertThat(generatedFlat(compilation, "shop.QSummary"))
                .contains("SourceQuery.builder(Summary.class, ROOT, ALL, KEY, GROUP_KEYS, inner)");
        Object built = classes(compilation).loadClass("shop.UseSources").getMethod("build").invoke(null);
        assertThat((List<?>) built).hasSize(7);
        assertThat(((List<?>) built).stream().map(value -> ((SourceQuery<?>) value).unique()).toList())
                .containsExactly(true, true, true, true, false, true, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"QPlain.source()", "QPlain.source(QPlain.source(QInner.source().build()).build())"})
    void ac_src_26_generated_factory_requires_a_correctly_typed_inner(String expression) {
        Compilation compilation = compile(ENTITY, INNER,
                model("Plain", "Inner", "@PrimaryKey Long id"), source("shop.UseSources", """
                        package shop;
                        public class UseSources { Object value = %s; }
                        """.formatted(expression)));
        assertThat(compilation).failed();
        if (expression.equals("QPlain.source()")) {
            assertThat(errors(compilation)).containsExactly("""
                    method source in class shop.QPlain cannot be applied to given types;
                      required: com.rey.modelquery.core.SourceQuery<shop.Inner>
                      found:    no arguments
                      reason: actual and formal argument lists differ in length""");
        } else {
            assertThat(errors(compilation)).containsExactly("incompatible types: "
                    + "com.rey.modelquery.core.SourceQuery<shop.Plain> cannot be converted to "
                    + "com.rey.modelquery.core.SourceQuery<shop.Inner>");
        }
    }

    // AC-SRC-37
    @ParameterizedTest
    @ValueSource(strings = {"Item", "Inner"})
    void ac_src_37_a_computed_correlated_source_loads_but_source_factory_is_mq1908(String root) throws Exception {
        Compilation compilation = compile(ENTITY, INNER, source("shop.CorrelatedSource", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @SourceModel(root = %s.class)
                public record CorrelatedSource(@PrimaryKey Long id, @Computed(CountRows.class) Long value) {}
                """.formatted(root)), source("shop.CountRows", """
                package shop;
                import com.rey.modelquery.core.*;
                public class CountRows implements ExpressionDefinition<CorrelatedSource, Long> {
                    private static final TableField<Item, Item> ROOT = TableField.root(Item.class);
                    private static final ColumnField<CorrelatedSource, Item, Long> ID =
                            ColumnField.of(CorrelatedSource.class, ROOT, "id", Long.class);
                    public ExpressionField<CorrelatedSource, Long> expression() {
                        return Expr.plus(Correlated.count(CorrelatedSource.class, SubSelect.of(ID),
                                (f, outer) -> f.compare(ID, Op.EQ, outer.column(ID))), 1L);
                    }
                }
                """));
        assertThat(compilation).succeeded();
        Class<?> qModel = Class.forName("shop.QCorrelatedSource", true, classes(compilation));
        assertThat(qModel.getField("VALUE").get(null)).isNotNull();
        var method = root.equals("Item") ? qModel.getMethod("source") : qModel.getMethod("source", SourceQuery.class);
        Object[] arguments = root.equals("Item") ? new Object[0]
                : new Object[] {((SourceQuery.Builder<?, ?, ?>) qModel.getClassLoader().loadClass("shop.QInner")
                        .getMethod("source").invoke(null)).build()};
        assertThatThrownBy(() -> method.invoke(null, arguments))
                .isInstanceOf(java.lang.reflect.InvocationTargetException.class)
                .cause().isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        error -> assertThat(error.code()).isEqualTo(MqCode.MQ1908));
    }

    private static JavaFileObject summary(String root, String key) {
        return model("Summary", root, "@PrimaryKey @GroupBy " + key
                + ", @Aggregate(fn = AggregateFunction.COUNT) Long count");
    }

    private static JavaFileObject model(String name, String root, String fields) {
        return source("shop." + name, HEADER + "@SourceModel(root = " + root + ".class) public record "
                + name + "(" + fields + ") {}\n");
    }

    private static void assertNullable(Compilation compilation, String inner, String field) {
        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3031, "Summary." + field
                + ": a group key must be non-nullable, and " + inner + "." + field
                + " is nullable in the inner source"));
    }

    private static String message(DiagnosticCode code, String detail) {
        return code.code() + ": " + detail;
    }
    /** Generates models and roots in the next round, leaving the original branch on the deferred list. */
    private static final class SourceGenerator extends AbstractProcessor {
        private final Map<String, String> sources;
        private boolean generated;

        private SourceGenerator(Map<String, String> sources) {
            this.sources = sources;
        }

        @Override
        public Set<String> getSupportedAnnotationTypes() {
            return Set.of("*");
        }

        @Override
        public SourceVersion getSupportedSourceVersion() {
            return SourceVersion.latestSupported();
        }

        @Override
        public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
            if (!generated) {
                generated = true;
                sources.forEach((name, text) -> {
                    try (Writer out = processingEnv.getFiler().createSourceFile(name).openWriter()) {
                        out.write(text);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
            }
            return false;
        }
    }

}
