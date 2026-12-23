package com.rey.modelquery.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.rey.modelquery.processor.ProcessorHarness.compile;
import static com.rey.modelquery.processor.ProcessorHarness.errors;
import static com.rey.modelquery.processor.ProcessorHarness.source;
import static org.assertj.core.api.Assertions.assertThat;

import com.google.testing.compile.Compilation;
import java.util.stream.Stream;
import javax.tools.JavaFileObject;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The stored-alike rule of R-COL-14 as the processor answers it: each row declares an attribute on both sides of a
 * join and whether the pair is refused, so a change to one side of the rule is noticed. A pair the processor cannot
 * tell about passes.
 */
class StoredAlikeTest {

    private static final String SAME = "same";
    private static final String DIFFERENT = "different";

    private static final String ENUM = "@Enumerated(EnumType.STRING) Status k;";
    private static final String PLAIN_ENUM = "Status k;";

    static Stream<Arguments> pairs() {
        return Stream.of(
                pair("two plain strings", "String", "String k;", "String k;", SAME),
                pair("an unannotated enum is ORDINAL", "Status", PLAIN_ENUM,
                        "@Enumerated(EnumType.ORDINAL) Status k;", SAME),
                pair("ORDINAL against STRING", "Status", PLAIN_ENUM, ENUM, DIFFERENT),
                pair("@Enumerated without a value is ORDINAL", "Status", "@Enumerated Status k;", ENUM, DIFFERENT),
                pair("a converter against none", "String", "@Convert(converter = A.class) String k;", "String k;",
                        DIFFERENT),
                pair("two converters", "String", "@Convert(converter = A.class) String k;",
                        "@Convert(converter = B.class) String k;", DIFFERENT),
                pair("one converter", "String", "@Convert(converter = A.class) String k;",
                        "@Convert(converter = A.class) String k;", SAME),
                pair("disableConversion is plain", "String",
                        "@Convert(converter = A.class, disableConversion = true) String k;", "String k;", SAME),
                pair("an autoApply converter may apply to a plain attribute", "String",
                        "@Convert(converter = Auto.class) String k;", "String k;", SAME),
                pair("an autoApply converter does not reach an annotated attribute", "Status",
                        "@Convert(converter = AutoStatus.class) Status k;", ENUM, DIFFERENT),
                pair("a timestamp by default", "Date", "Date k;", "@Temporal(TemporalType.TIMESTAMP) Date k;", SAME),
                pair("a date against a timestamp", "Date", "Date k;", "@Temporal(TemporalType.DATE) Date k;",
                        DIFFERENT),
                pair("a calendar is a timestamp", "Calendar", "Calendar k;",
                        "@Temporal(TemporalType.TIMESTAMP) Calendar k;", SAME),
                pair("a java.sql.Date is a date", "java.sql.Date", "java.sql.Date k;",
                        "@Temporal(TemporalType.DATE) java.sql.Date k;", SAME),
                pair("a provider mapping is unknown", "Status",
                        "@org.hibernate.annotations.JdbcTypeCode(1) Status k;", ENUM, SAME),
                pair("a meta-annotated provider mapping is unknown", "Status", "@Coded Status k;", ENUM, SAME),
                pair("an @EnumeratedValue enum is unknown", "Coded3", "Coded3 k;",
                        "@Enumerated(EnumType.STRING) Coded3 k;", SAME));
    }

    private static Arguments pair(String name, String type, String outer, String key, String expected) {
        return Arguments.of(name, type, outer, key, expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pairs")
    void ac_proc_46_a_join_pair_is_refused_when_the_columns_are_known_to_be_stored_differently(
            String name, String type, String outer, String key, String expected) {
        answers(join(type, outer, "k", key, "k"), expected);
    }

    static Stream<Arguments> paths() {
        String embedded = "@Embedded Code code;";
        String converted = "@Embedded @Convert(attributeName = \"value\", converter = A.class) Code code;";
        String disabled = "@Embedded @Convert(attributeName = \"value\", disableConversion = true) Converted code;";
        return Stream.of(
                Arguments.of("an override on the embedded member", converted, embedded, DIFFERENT),
                Arguments.of("a converter inside an embeddable", "@Embedded Converted code;", embedded, DIFFERENT),
                Arguments.of("an override that disables it", disabled, embedded, SAME),
                Arguments.of("an erased type is unknown", "", "@Convert(converter = A.class) String value;", SAME));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("paths")
    void ac_proc_46_a_join_pair_reads_each_side_through_its_path(
            String name, String outer, String key, String expected) {
        boolean erased = outer.isEmpty();
        answers(join("String", outer, erased ? "value" : "code.value", key, erased ? "value" : "code.value"),
                expected);
    }

    static Stream<Arguments> entities() {
        String plain = "@Entity public class Right { @Id Long id; @Basic(optional = false) Status k; }";
        String byProperty = """
                @Entity public class Left {
                    @Id public Long getId() { return null; }
                    %s public Status getK() { return null; }
                }
                """;
        String embeddedId = "@Entity public class %s { Long id; @EmbeddedId %s Pk pk; }";
        String map = "@Entity public class %s { @Id Long id; "
                + "@Basic(optional = false) @Convert(converter = %s.class) java.util.Map<String, String> k; }";
        return Stream.of(
                Arguments.of("property access is read from the getter", "Status", "k",
                        byProperty.formatted("@Enumerated(EnumType.STRING)"), plain, DIFFERENT),
                Arguments.of("a plain getter is ORDINAL", "Status", "k", byProperty.formatted(""), plain, SAME),
                Arguments.of("a converted component of an @EmbeddedId", "String", "pk.value",
                        embeddedId.formatted("Left",
                                "@Convert(attributeName = \"value\", converter = A.class)"),
                        embeddedId.formatted("Right", ""), DIFFERENT),
                Arguments.of("a plain component of an @EmbeddedId", "String", "pk.value",
                        embeddedId.formatted("Left", ""), embeddedId.formatted("Right", ""), SAME),
                Arguments.of("an embeddable takes the @Access of the class that declares it", "Status",
                        "details.status",
                        "@Entity @Access(AccessType.PROPERTY) public class Left extends Identified { "
                                + "@Embedded public Details getDetails() { return null; } }",
                        "@Entity public class Right { @Id Long id; @Embedded StringDetails details; }", SAME),
                Arguments.of("an embeddable's getter is not read by field access", "Status", "details.status",
                        "@Entity public class Left { @Id Long id; @Embedded Details details; }",
                        "@Entity public class Right { @Id Long id; @Embedded StringDetails details; }", DIFFERENT),
                Arguments.of("a converted map is unknown", "java.util.Map<String, String>", "k",
                        map.formatted("Left", "MapA"), map.formatted("Right", "MapB"), SAME));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("entities")
    void ac_proc_46_a_join_pair_reads_each_entity_as_core_does(
            String name, String type, String path, String left, String right, String expected) {
        answers(join(type, type("Left", left), path, type("Right", right), path), expected);
    }

    private static void answers(Compilation compilation, String expected) {
        if (expected.equals(SAME)) {
            assertThat(compilation).succeededWithoutWarnings();
        } else {
            assertThat(errors(compilation)).singleElement().asString()
                    .startsWith("MQ3044: View join 'g': on(column = ")
                    .endsWith("do not store their values alike");
        }
    }

    private static Compilation join(String type, String outer, String outerPath, String key, String keyPath) {
        String notNull = "@Basic(optional = false) ";
        return join(type, entity("Left", outer.isEmpty() ? "extends Base<String>" : "", outer), outerPath,
                entity("Right", "", key.startsWith("@Embedded") ? key : notNull + key), keyPath);
    }

    private static Compilation join(
            String type, JavaFileObject left, String outerPath, JavaFileObject right, String keyPath) {
        return compile(
                left,
                right,
                source("shop.Groups", """
                        package shop;

                        import com.rey.modelquery.annotations.*;
                        import java.util.*;

                        @SourceModel(root = Right.class)
                        public record Groups(@PrimaryKey @GroupBy @Column(attribute = "%s") %s k) {}
                        """.formatted(keyPath, type)),
                source("shop.View", """
                        package shop;

                        import com.rey.modelquery.annotations.*;

                        @QueryModel(root = Left.class)
                        @JoinSource(name = "g", source = Groups.class,
                                on = @JoinSource.On(column = "%s", key = "k"))
                        public record View(@PrimaryKey Long id) {}
                        """.formatted(outerPath)),
                converter("A", "String", false), converter("B", "String", false), converter("Auto", "String", true),
                converter("AutoStatus", "Status", true),
                type("Status", "public enum Status { A, B }"),
                type("Coded", "@org.hibernate.annotations.JdbcTypeCode(1) @Retention(RetentionPolicy.RUNTIME) "
                        + "public @interface Coded {}"),
                type("Coded3", "public enum Coded3 { A; @EnumeratedValue String code; }"),
                type("Pk", "@Embeddable public class Pk { @Basic(optional = false) String value; }"),
                converter("MapA", "Map<String, String>", false), converter("MapB", "Map<String, String>", false),
                type("Code", "@Embeddable public class Code { @Basic(optional = false) String value; }"),
                type("Converted", "@Embeddable public class Converted { "
                        + "@Basic(optional = false) @Convert(converter = A.class) String value; }"),
                type("Base", "@MappedSuperclass public class Base<T> { T value; }"),
                type("Identified", "@MappedSuperclass public class Identified { @Id Long id; }"),
                type("Details", "@Embeddable public class Details { Status status; "
                        + "@Enumerated(EnumType.STRING) public Status getStatus() { return null; } }"),
                type("StringDetails", "@Embeddable public class StringDetails { "
                        + "@Basic(optional = false) @Enumerated(EnumType.STRING) Status status; }"),
                source("org.hibernate.annotations.JdbcTypeCode", """
                        package org.hibernate.annotations;

                        @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
                        public @interface JdbcTypeCode { int value(); }
                        """),
                source("jakarta.persistence.EnumeratedValue", """
                        package jakarta.persistence;

                        public @interface EnumeratedValue {}
                        """));
    }

    private static JavaFileObject entity(String name, String parent, String member) {
        return type(name, "@Entity public class %s %s { @Id Long id; %s }".formatted(name, parent, member));
    }

    private static JavaFileObject type(String name, String declaration) {
        return source("shop." + name, """
                package shop;

                import jakarta.persistence.*;
                import java.lang.annotation.*;
                import java.util.*;

                %s
                """.formatted(declaration));
    }

    private static JavaFileObject converter(String name, String type, boolean autoApply) {
        return type(name, """
                @Converter(autoApply = %s)
                public class %s implements AttributeConverter<%s, String> {
                    public String convertToDatabaseColumn(%s value) { return null; }
                    public %s convertToEntityAttribute(String column) { return null; }
                }
                """.formatted(autoApply, name, type, type, type));
    }
}
