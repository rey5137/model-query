package com.rey.modelquery.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.rey.modelquery.processor.ProcessorHarness.compile;
import static com.rey.modelquery.processor.ProcessorHarness.generatedFlat;
import static com.rey.modelquery.processor.ProcessorHarness.source;
import static org.assertj.core.api.Assertions.assertThat;

import com.google.testing.compile.Compilation;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.Test;

/** The typed {@code key(...)} of a generated composite key (AC-GEN-57, R-GEN-24). */
class CompositeKeyMethodTest {

    private static final String HEAD = """
            package ck;

            import com.rey.modelquery.annotations.*;

            """;

    private static final JavaFileObject LINE = source("ck.LineEntity", """
            package ck;

            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import jakarta.persistence.IdClass;

            @Entity
            @IdClass(LineEntity.Key.class)
            public class LineEntity {
                @Id Long code;
                @Id int part;
                String name;

                public static class Key implements java.io.Serializable {
                    Long code;
                    int part;
                }
            }
            """);

    private static JavaFileObject type(String name, String declaration) {
        return source("ck." + name, HEAD + declaration);
    }

    @Test
    void ac_gen_57_a_composite_key_has_a_typed_method_in_key_order_and_a_single_key_none() {
        Compilation compilation = compile(LINE, type("LineView", """
                @QueryModel(root = LineEntity.class)
                public record LineView(@PrimaryKey Integer part, @PrimaryKey Long code, String name) {}
                """), type("LineRows", """
                @SourceModel(root = LineEntity.class)
                public record LineRows(@PrimaryKey Long code, @PrimaryKey Integer part) {}
                """), type("NameView", """
                @QueryModel(root = LineEntity.class)
                public record NameView(@PrimaryKey Long code, String name) {}
                """));

        assertThat(compilation).succeeded();
        assertThat(generatedFlat(compilation, "ck.QLineView"))
                .contains("public static List<Object> key(Integer part, Long code) {")
                .contains("return List.of(part, code);");
        // The class and the nested Rows each have their own KEY, so each has the method.
        assertThat(generatedFlat(compilation, "ck.QLineRows").split(" key\\(", -1)).hasSize(3);
        assertThat(generatedFlat(compilation, "ck.QNameView")).doesNotContain(" key(");
    }
}
