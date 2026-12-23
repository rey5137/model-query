package com.rey.modelquery.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.rey.modelquery.processor.ProcessorHarness.compile;
import static com.rey.modelquery.processor.ProcessorHarness.compileAgainst;
import static com.rey.modelquery.processor.ProcessorHarness.compileToClasspath;
import static com.rey.modelquery.processor.ProcessorHarness.generatedFlat;
import static com.rey.modelquery.processor.ProcessorHarness.source;

import com.google.testing.compile.Compilation;
import java.nio.file.Path;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class EntityKeyChecksTest {

    private static final String CODE = "column = \"code\", attribute = \"code\"";
    private static final String COLUMN = "@Column(unique = true) String code;";
    private static final String CHECK = "keyValidation = KeyJoinValidation.CHECK,";

    private static Compilation model(String table, String mapping, String pairs, String options) {
        return model(table, mapping, pairs, options, "KeyTarget");
    }

    private static Compilation model(String table, String mapping, String pairs, String options, String target) {
        return modelWithEntities("""
                package shop;
                import jakarta.persistence.*;
                @Entity %s public class KeyTarget { @Id Long id; %s }
                @Entity @Table(uniqueConstraints = @UniqueConstraint(columnNames = "sub_code"))
                class KeySubtype extends KeyTarget { @Column(name = "sub_code") String subCode; }
                @Embeddable class Code { String value; }
                """.formatted(table, mapping), pairs, options, target);
    }

    private static Compilation modelWithEntities(String entities, String pairs, String options, String target) {
        return compile(source("shop.KeyTarget", entities), orderLine(), keyView(pairs, options, target),
                source("org.hibernate.annotations.NaturalId", """
                package org.hibernate.annotations;
                public @interface NaturalId { boolean mutable() default false; }
                """));
    }

    private static JavaFileObject orderLine() {
        return source("shop.OrderLine", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class OrderLine { @Id Long id; String code; Long number; }
                """);
    }

    private static JavaFileObject keyView(String pairs, String options, String target) {
        return source("shop.KeyView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = OrderLine.class)
                @FilterColumn(name = "code", path = "code")
                @FilterColumn(name = "number", path = "number")
                @JoinEntity(name = "target", entity = %s.class, %s on = {@JoinEntity.On(%s)})
                public record KeyView(@PrimaryKey Long id) {}
                """.formatted(target, options, pairs));
    }

    private static void rejected(Compilation compilation, String detail) {
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorContaining("MQ3046:");
        assertThat(compilation).hadErrorContaining(detail);
    }

    private static void generated(Compilation compilation, String expected) {
        assertThat(compilation).succeeded();
        org.assertj.core.api.Assertions.assertThat(generatedFlat(compilation, "shop.QKeyView")).contains(expected);
    }

    @Test
    void ac_proc_69_emits_evidence_for_column_natural_id_and_assertion() {
        generated(model("", COLUMN, CODE, CHECK), "Origin.COLUMN, true");
        generated(model("", COLUMN.replace("unique = true", "unique = true, updatable = false"), CODE, CHECK),
                "Origin.COLUMN, false");
        generated(model("", "@org.hibernate.annotations.NaturalId(mutable = true) String code;", CODE, CHECK),
                "Origin.NATURAL_ID, true");
        generated(model("", "String code;", CODE, "uniqueness = Uniqueness.ASSERTED, " + CHECK),
                "Uniqueness.ASSERTED");
    }

    @Test
    void ac_proc_69_emits_validation_separately_from_key_evidence() {
        String trusted = "keyValidation = KeyJoinValidation.TRUST,";
        generated(model("", COLUMN, CODE, trusted), "Origin.COLUMN, true, KeyJoinValidation.TRUST");
        generated(model("", "String code;", CODE, "uniqueness = Uniqueness.ASSERTED, " + trusted),
                "Uniqueness.ASSERTED, KeyJoinValidation.TRUST");
        generated(model("", COLUMN, CODE, CHECK), "Origin.COLUMN, true, KeyJoinValidation.CHECK");
        generated(model("", "String code;", CODE, "uniqueness = Uniqueness.ASSERTED, " + CHECK),
                "Uniqueness.ASSERTED, KeyJoinValidation.CHECK");
    }

    @Test
    void ac_src_74_trust_accepts_an_unproved_key_but_still_validates_its_pairs() {
        String trusted = "keyValidation = KeyJoinValidation.TRUST,";
        generated(model("", "String code;", CODE, trusted), "Uniqueness.DECLARED, KeyJoinValidation.TRUST");
        rejected(model("", "String code;", CODE, CHECK), "cover exactly one declared unique key");
        rejected(model("", "String code;", CODE.replace("attribute = \"code\"", "attribute = \"missing\""), trusted),
                "'missing' must be a basic non-id attribute");
    }

    @Test
    void ac_proc_69_key_join_requires_exactly_one_validation_mode() {
        for (String options : new String[] {"", "keyValidation = {},",
                "keyValidation = {KeyJoinValidation.CHECK, KeyJoinValidation.TRUST},",
                "keyValidation = {KeyJoinValidation.CHECK, KeyJoinValidation.CHECK},"}) {
            Compilation compilation = model("", COLUMN, CODE, options);
            rejected(compilation, "keyValidation must name exactly one of CHECK or TRUST");
        }
        generated(model("", COLUMN, CODE, "keyValidation = {KeyJoinValidation.CHECK},"),
                "Origin.COLUMN, true, KeyJoinValidation.CHECK");
    }

    @Test
    void ac_proc_69_id_join_requires_omitting_key_validation() {
        String id = "column = \"number\"";
        generated(model("", COLUMN, id, ""), "EntityJoin.of(");
        rejected(model("", COLUMN, id, "keyValidation = {},"), "keyValidation requires key pairs");
        rejected(model("", COLUMN, id, CHECK), "keyValidation requires key pairs");
        rejected(model("", COLUMN, id, "keyValidation = KeyJoinValidation.TRUST,"), "keyValidation requires key pairs");
    }

    @Test
    void ac_src_72_only_explicit_table_columns_and_effective_overrides_supply_evidence() {
        generated(model("@Table(uniqueConstraints = @UniqueConstraint(columnNames = \"CODE\"))",
                "@Column(name = \"code\") String code;", CODE, CHECK), "Origin.CONSTRAINT, true");
        generated(model("@Table(indexes = @Index(columnList = \"code desc\", unique = true))",
                "@Column(name = \"code\") String code;", CODE, CHECK), "Origin.CONSTRAINT, true");
        generated(model("", "@Embedded @AttributeOverride(name = \"value\", "
                + "column = @Column(name = \"value_code\", unique = true)) Code code;",
                CODE.replace("attribute = \"code\"", "attribute = \"code.value\""), CHECK), "Origin.COLUMN, true");
        rejected(model("@Table(uniqueConstraints = @UniqueConstraint(columnNames = \"code\"))",
                "String code;", CODE, CHECK), "cover exactly one declared unique key");
        rejected(model("@Table(indexes = @Index(columnList = \"code\", unique = true))",
                "String code;", CODE, CHECK), "cover exactly one declared unique key");
    }

    @Test
    void ac_proc_69_distinguishes_quoted_columns_by_case() {
        String mapping = """
                @Column(name = "\\\"Tag\\\"", unique = true) String uniqueTag;
                @Column(name = "\\\"tag\\\"") String code;
                """;
        rejected(model("", mapping, CODE, CHECK), "pairs must cover exactly one declared unique key");
        generated(model("", mapping, CODE.replace("attribute = \"code\"", "attribute = \"uniqueTag\""), CHECK),
                "Origin.COLUMN, true");

        String table = "@Table(uniqueConstraints = @UniqueConstraint(columnNames = \"\\\"Tag\\\"\"))";
        String constrained = mapping.replace(", unique = true", "");
        rejected(model(table, constrained, CODE, CHECK), "pairs must cover exactly one declared unique key");
        generated(model(table, constrained, CODE.replace("attribute = \"code\"", "attribute = \"uniqueTag\""), CHECK),
                "Origin.CONSTRAINT, true");
    }

    @Test
    void ac_proc_69_distinguishes_quoted_tables_by_case() {
        String table = """
                @Table(name = "\\\"Tags\\\"", uniqueConstraints = @UniqueConstraint(columnNames = "tag"))
                @SecondaryTable(name = "\\\"tags\\\"")
                """;
        String mapping = """
                @Column(name = "tag", table = "\\\"Tags\\\"", unique = true) String uniqueTag;
                @Column(name = "tag", table = "\\\"tags\\\"") String code;
                """;
        rejected(model(table, mapping, CODE, CHECK), "pairs must cover exactly one declared unique key");
        rejected(model(table, mapping.replace(", unique = true", ""), CODE, CHECK),
                "pairs must cover exactly one declared unique key");
        generated(model(table, mapping, CODE.replace("attribute = \"code\"", "attribute = \"uniqueTag\""), CHECK),
                "Origin.COLUMN, true");
    }

    @Test
    void ac_src_72_refuses_unrecognised_partial_and_unsafe_inheritance_keys() {
        rejected(model("", "String code;", CODE, CHECK), "cover exactly one declared unique key");
        rejected(model("@Table(uniqueConstraints = @UniqueConstraint(columnNames = {\"code\", \"scope\"}))",
                "@Column(name = \"code\") String code; @Column(name = \"scope\") String scope;",
                CODE, CHECK), "cover exactly one declared unique key");
        rejected(model("@Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)", COLUMN, CODE, CHECK),
                "non-leaf TABLE_PER_CLASS");
        rejected(model("", COLUMN, CODE.replace("attribute = \"code\"", "attribute = \"subCode\""),
                CHECK, "KeySubtype"),
                "@Table on a SINGLE_TABLE subclass");
    }

    @Test
    void ac_proc_69_each_alias_can_cover_a_constrained_column_and_association_natural_ids_cannot() {
        String table = "@Table(uniqueConstraints = @UniqueConstraint(columnNames = \"code\"))";
        String mapping = "@Column(name = \"code\") String code; "
                + "@Column(name = \"code\", insertable = false, updatable = false) String alias;";
        generated(model(table, mapping, CODE, CHECK), "Origin.CONSTRAINT, true");
        generated(model(table, mapping, CODE.replace("attribute = \"code\"", "attribute = \"alias\""), CHECK),
                "Origin.CONSTRAINT, false");
        rejected(model("", "@org.hibernate.annotations.NaturalId String code; "
                + "@org.hibernate.annotations.NaturalId @ManyToOne KeyTarget owner;", CODE, CHECK),
                "a natural id containing an association");
    }

    @Test
    void ac_proc_69_table_per_class_requires_visible_leaf_status(@TempDir Path classes) {
        var target = source("shop.KeyTarget", """
                package shop;
                import jakarta.persistence.*;
                @Entity @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
                public class KeyTarget { @Id Long id; @Column(unique = true) String code; }
                """);
        generated(compile(target, orderLine(), keyView(CODE, CHECK, "KeyTarget")), "Origin.COLUMN, true");
        compileToClasspath(classes, target);
        rejected(compileAgainst(classes, new ModelQueryProcessor(), orderLine(), keyView(CODE, CHECK, "KeyTarget")),
                "cannot establish that the TABLE_PER_CLASS target is a leaf");
    }

    @Test
    void ac_src_72_refuses_mixed_pairs_and_explicit_uniqueness_on_an_id_join() {
        rejected(model("", COLUMN, CODE + "), @JoinEntity.On(column = \"number\", id = \"id\"", CHECK),
                "cannot mix id and key pairs");
        rejected(model("", COLUMN, CODE + ", id = \"id\"", CHECK), "must name attribute only");
        rejected(model("", COLUMN, "column = \"number\"", "uniqueness = Uniqueness.DECLARED,"),
                "uniqueness requires key pairs");
        rejected(model("", COLUMN, "column = \"number\"", "uniqueness = Uniqueness.ASSERTED,"),
                "uniqueness requires key pairs");
    }

    @Test
    void ac_src_72_asserted_keys_still_require_distinct_type_matched_basic_attributes() {
        String asserted = "uniqueness = Uniqueness.ASSERTED, " + CHECK;
        rejected(model("", COLUMN, CODE.replace("column = \"code\"", "column = \"number\""), asserted),
                "different boxed types");
        rejected(model("", "@ManyToOne KeyTarget code;", CODE, asserted), "must be a basic non-id attribute");
        rejected(model("", COLUMN, CODE + "), @JoinEntity.On(" + CODE, asserted), "more than once");
    }

    @ParameterizedTest
    @CsvSource({"CHECK, true", "TRUST, true", "TRUST, false"})
    void ac_proc_69_reuses_key_evidence_when_nesting_a_compiled_model(String validation, boolean declared,
            @TempDir Path classes) {
        String attribute = declared ? COLUMN : "String code;";
        compileToClasspath(classes, orderLine(), source("shop.KeyView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = OrderLine.class)
                @JoinEntity(name = "target", entity = KeyTarget.class, keyValidation = KeyJoinValidation.%s,
                    on = @JoinEntity.On(column = "code", attribute = "code"))
                public record KeyView(@PrimaryKey Long id, String code) {}
                """.formatted(validation)), source("shop.KeyTarget", """
                package shop;
                import jakarta.persistence.*;
                @Entity @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
                public class KeyTarget { @Id Long id; %s }
                """.formatted(attribute)));
        Compilation compilation = compileAgainst(classes, new ModelQueryProcessor(), source("shop.OuterView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                import jakarta.persistence.*;
                import java.util.Optional;
                @QueryModel(root = OuterRow.class)
                public record OuterView(@PrimaryKey Long id, @Join Optional<KeyView> line) {}
                @Entity class OuterRow { @Id Long id; @ManyToOne OrderLine line; }
                """));
        assertThat(compilation).succeeded();
        var generated = org.assertj.core.api.Assertions.assertThat(generatedFlat(compilation, "shop.QOuterView"));
        if (validation.equals("TRUST")) {
            generated.contains("QKeyView.TARGET.uniqueKey().map(",
                    "key.origin(), key.mutable(), KeyJoinValidation.TRUST", ".orElseGet(",
                    "Uniqueness.DECLARED, KeyJoinValidation.TRUST");
        } else {
            generated.contains("QKeyView.TARGET.uniqueKey().orElseThrow().origin()",
                    "QKeyView.TARGET.uniqueKey().orElseThrow().mutable()");
        }
    }

    @Test
    void ac_proc_69_discovers_ancestor_constraints_and_indexes_on_joined_targets() {
        String entities = """
                package shop;
                import jakarta.persistence.*;
                @Entity @Inheritance(strategy = InheritanceType.JOINED)
                @Table(uniqueConstraints = @UniqueConstraint(columnNames = "parent_code"),
                    indexes = @Index(columnList = "parent_indexed", unique = true))
                public class KeyTarget {
                    @Id Long id;
                    @Column(name = "parent_code") String code;
                    @Column(name = "parent_indexed") String indexed;
                }
                @Entity class KeySubtype extends KeyTarget {}
                """;
        generated(modelWithEntities(entities, CODE, CHECK, "KeySubtype"), "Origin.CONSTRAINT, true");
        generated(modelWithEntities(entities, "column = \"code\", attribute = \"indexed\"", CHECK, "KeySubtype"),
                "Origin.CONSTRAINT, true");
    }

    @Test
    void ac_proc_69_discovers_a_read_only_alias_of_an_explicit_unique_column() {
        generated(model("@Table(name = \"key_table\")", """
                @Column(name = "physical_code", table = "key_table", unique = true) String code;
                @Column(name = "physical_code", insertable = false, updatable = false) String codeAlias;
                """, "column = \"code\", attribute = \"codeAlias\"", CHECK), "Origin.COLUMN, false");
    }

    @Test
    void ac_src_72_joined_table_keys_only_match_columns_on_the_constraint_table() {
        String entities = """
                package shop;
                import jakarta.persistence.*;
                @Entity @Inheritance(strategy = InheritanceType.JOINED)
                public class KeyTarget {
                    @Id Long id;
                    @Column(name = "code") String parentCode;
                    @Column(name = "same_name", unique = true) String parentUniqueColumn;
                }
                @Entity @Table(uniqueConstraints = @UniqueConstraint(columnNames = "code"),
                    indexes = @Index(columnList = "child_only", unique = true))
                class KeySubtype extends KeyTarget {
                    String code;
                    @Column(name = "child_only") String childCode;
                    @Column(name = "same_name") String childSameName;
                }
                """;
        rejected(modelWithEntities(entities, "column = \"code\", attribute = \"parentCode\"", CHECK, "KeySubtype"),
                "cover exactly one declared unique key");
        rejected(modelWithEntities(entities, "column = \"code\", attribute = \"childSameName\"", CHECK, "KeySubtype"),
                "cover exactly one declared unique key");
        assertThat(modelWithEntities(entities, "column = \"code\", attribute = \"childCode\"", CHECK, "KeySubtype"))
                .succeeded();
    }

    @Test
    void ac_src_72_asserted_key_cannot_pair_a_deeply_embedded_id_leaf() {
        rejected(modelWithEntities("""
                package shop;
                import jakarta.persistence.*;
                @Entity public class KeyTarget { @EmbeddedId Key key; }
                @Embeddable class Key { @Embedded Part part; }
                @Embeddable class Part { String code; }
                """, "column = \"code\", attribute = \"key.part.code\"",
                "uniqueness = Uniqueness.ASSERTED, " + CHECK, "KeyTarget"), "must be a basic non-id attribute");
    }

    private static Compilation storedDifferently(String root, String target, String pairs) {
        return compile(source("shop.Status", """
                package shop;
                public enum Status { A, B }
                """), source("shop.Upper", """
                package shop;
                import jakarta.persistence.*;
                public class Upper implements AttributeConverter<String, String> {
                    public String convertToDatabaseColumn(String value) { return value; }
                    public String convertToEntityAttribute(String column) { return column; }
                }
                """), source("shop.OrderLine", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class OrderLine { @Id Long id; %s }
                """.formatted(root)), source("shop.KeyTarget", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class KeyTarget { %s }
                """.formatted(target)), source("shop.KeyView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = OrderLine.class)
                @FilterColumn(name = "code", path = "code")
                @JoinEntity(name = "target", entity = KeyTarget.class, %s)
                public record KeyView(@PrimaryKey Long id) {}
                """.formatted(pairs)));
    }

    private static final String KEY_PAIR = "keyValidation = KeyJoinValidation.TRUST, on = @JoinEntity.On(" + CODE
            + ")";

    @Test
    void ac_proc_69_a_key_pair_of_an_ordinal_and_a_string_enum_is_mq3046() {
        rejected(storedDifferently("Status code;",
                "@Id Long id; @Enumerated(EnumType.STRING) @Column(unique = true) Status code;", KEY_PAIR),
                "anchor column 'code' is Status stored as its ORDINAL, key attribute KeyTarget.code is Status stored "
                        + "as its STRING; they do not store their values alike");
    }

    @Test
    void ac_proc_69_a_key_pair_of_a_converted_and_a_plain_column_is_mq3046() {
        rejected(storedDifferently("@Convert(converter = Upper.class) String code;",
                "@Id Long id; @Column(unique = true) String code;", KEY_PAIR),
                "anchor column 'code' is String stored through @Convert shop.Upper, key attribute KeyTarget.code is "
                        + "plain String; they do not store their values alike");
    }

    @Test
    void ac_proc_69_an_id_pair_of_two_temporal_types_is_mq3046() {
        rejected(storedDifferently("java.util.Date code;", "@Id @Temporal(TemporalType.DATE) java.util.Date id;",
                "on = @JoinEntity.On(column = \"code\", id = \"id\")"),
                "anchor column 'code' is Date stored as a TIMESTAMP, id KeyTarget.id is Date stored as a DATE");
    }

    @Test
    void ac_proc_69_a_pair_stored_alike_by_default_is_accepted() {
        assertThat(storedDifferently("java.util.Date code;",
                "@Id @Temporal(TemporalType.TIMESTAMP) java.util.Date id;",
                "on = @JoinEntity.On(column = \"code\", id = \"id\")")).succeededWithoutWarnings();
    }

    private static Compilation anchoredOnASource(String grouped, String target) {
        return compile(source("shop.Status", """
                package shop;
                public enum Status { A, B }
                """), source("shop.OrderLine", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class OrderLine { @Id Long id; @Basic(optional = false) %s Status code; }
                """.formatted(grouped)), source("shop.KeyTarget", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class KeyTarget { @Id %s Status id; }
                """.formatted(target)), source("shop.Groups", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @SourceModel(root = OrderLine.class)
                public record Groups(@PrimaryKey @GroupBy Status code) {}
                """), source("shop.KeyView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = OrderLine.class)
                @JoinSource(name = "groups", source = Groups.class,
                        on = @JoinSource.On(column = "code", key = "code"))
                @JoinEntity(name = "target", entity = KeyTarget.class, source = "groups",
                        on = @JoinEntity.On(field = "code", id = "id"))
                public record KeyView(@PrimaryKey Long id) {}
                """));
    }

    @Test
    void ac_proc_69_a_field_anchor_takes_its_source_columns_stored_form() {
        rejected(anchoredOnASource("@Enumerated(EnumType.STRING)", ""),
                "anchor field 'code' is Status stored as its STRING, id KeyTarget.id is Status stored as its ORDINAL");
        assertThat(anchoredOnASource("@Enumerated(EnumType.STRING)", "@Enumerated(EnumType.STRING)"))
                .succeededWithoutWarnings();
    }

    private static Compilation anchoredOnAnEarlierEntityJoin(String middle) {
        return compile(source("shop.Status", """
                package shop;
                public enum Status { A, B }
                """), source("shop.OrderLine", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class OrderLine { @Id Long id; Long orderId; }
                """), source("shop.Order", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class Order { @Id Long id; @Basic(optional = false) %s Status code; }
                """.formatted(middle)), source("shop.KeyTarget", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class KeyTarget { @Id Status id; }
                """), source("shop.KeyView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = OrderLine.class)
                @FilterColumn(name = "orderId", path = "orderId")
                @JoinEntity(name = "order", entity = Order.class,
                        on = @JoinEntity.On(column = "orderId", id = "id"))
                @FilterColumn(name = "code", entityJoin = "order", path = "code")
                @JoinEntity(name = "target", entity = KeyTarget.class,
                        on = @JoinEntity.On(column = "code", id = "id"))
                public record KeyView(@PrimaryKey Long id) {}
                """));
    }

    @Test
    void ac_proc_69_a_column_anchor_takes_the_stored_form_of_an_earlier_entity_joins_column() {
        rejected(anchoredOnAnEarlierEntityJoin("@Enumerated(EnumType.STRING)"),
                "anchor column 'code' is Status stored as its STRING, id KeyTarget.id is Status stored as its ORDINAL");
        assertThat(anchoredOnAnEarlierEntityJoin("")).succeededWithoutWarnings();
    }

    private static Compilation anchoredThroughAToOne(String code) {
        return compile(source("shop.Status", """
                package shop;
                public enum Status { A, B }
                """), source("shop.Owner", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class Owner { @Id Long id; @Basic(optional = false) %s Status code; }
                """.formatted(code)), source("shop.OrderLine", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class OrderLine { @Id Long id; @ManyToOne(optional = false) Owner owner; }
                """), source("shop.KeyTarget", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class KeyTarget { @Id Status id; }
                """), source("shop.KeyView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = OrderLine.class)
                @FilterColumn(name = "code", path = "owner.code")
                @JoinEntity(name = "target", entity = KeyTarget.class,
                        on = @JoinEntity.On(column = "code", id = "id"))
                public record KeyView(@PrimaryKey Long id) {}
                """));
    }

    @Test
    void ac_proc_69_a_column_anchor_through_a_to_one_takes_its_stored_form() {
        rejected(anchoredThroughAToOne("@Enumerated(EnumType.STRING)"),
                "anchor column 'code' is Status stored as its STRING, id KeyTarget.id is Status stored as its ORDINAL");
        assertThat(anchoredThroughAToOne("")).succeededWithoutWarnings();
    }
}
