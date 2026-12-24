package com.rey.modelquery.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.rey.modelquery.processor.ProcessorHarness.compile;
import static com.rey.modelquery.processor.ProcessorHarness.errors;
import static com.rey.modelquery.processor.ProcessorHarness.generated;
import static com.rey.modelquery.processor.ProcessorHarness.generatedFlat;
import static com.rey.modelquery.processor.ProcessorHarness.resource;
import static com.rey.modelquery.processor.ProcessorHarness.source;
import static org.assertj.core.api.Assertions.assertThat;

import com.google.testing.compile.Compilation;
import java.util.List;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.Test;

/**
 * A branch of a set operation: {@code @SourceModel(shape)}, {@code @Discriminator} and {@code processor/30}
 * R-PROC-38, {@code processor/32} MQ3034, {@code processor/31} R-GEN-37.
 */
class SetOperationModelTest {

    private static final JavaFileObject ORDER_ENTITY = source("shop.OrderEntity", """
            package shop;

            import jakarta.persistence.Entity;
            import jakarta.persistence.EnumType;
            import jakarta.persistence.Enumerated;
            import jakarta.persistence.Id;
            import jakarta.persistence.Temporal;
            import jakarta.persistence.TemporalType;
            import java.math.BigDecimal;
            import java.time.Instant;
            import java.util.Date;

            @Entity
            public class OrderEntity {
                @Id
                Long id;
                String title;
                Instant at;
                @Enumerated(EnumType.STRING)
                Status status;
                @Temporal(TemporalType.TIMESTAMP)
                Date day;
                BigDecimal amount;
            }
            """);

    /** The branch's own entity: the same columns under other names, and other mappings for two of them. */
    private static final JavaFileObject REFUND_ENTITY = source("shop.RefundEntity", """
            package shop;

            import jakarta.persistence.Entity;
            import jakarta.persistence.EnumType;
            import jakarta.persistence.Enumerated;
            import jakarta.persistence.Id;
            import jakarta.persistence.Temporal;
            import jakarta.persistence.TemporalType;
            import java.time.Instant;
            import java.util.Date;

            @Entity
            public class RefundEntity {
                @Id
                Long id;
                String kind;
                String reason;
                Instant refundedAt;
                @Enumerated(EnumType.ORDINAL)
                Status status;
                @Temporal(TemporalType.DATE)
                Date day;
                Long amount;
            }
            """);

    private static final JavaFileObject STATUS = source("shop.Status", """
            package shop;

            public enum Status {
                OPEN,
                DONE;
            }
            """);

    /** A converter of a branch column the shape stores raw (R-PROC-38). */
    private static final JavaFileObject REASON_CONVERTER = source("shop.ReasonConverter", """
            package shop;

            import com.rey.modelquery.core.ColumnConverter;

            public final class ReasonConverter implements ColumnConverter<String, String> {
                public static final ReasonConverter INSTANCE = new ReasonConverter();

                @Override
                public String toModel(String attribute) {
                    return attribute;
                }

                @Override
                public String toAttribute(String model) {
                    return model;
                }
            }
            """);

    /** The shape's fields, and the branch's: the same ones, read from another entity. */
    private static final String SHAPE_FIELDS =
            "@Discriminator(\"ORDER\") @PrimaryKey String kind, @PrimaryKey Long id, String title, Instant at";

    private static final String BRANCH_FIELDS =
            "@Discriminator(\"REFUND\") @PrimaryKey String kind, @PrimaryKey Long id, "
                    + "@Column(attribute = \"reason\") String title, @Column(attribute = \"refundedAt\") Instant at";

    /** The shape: an ordinary source over its own root, and the first branch of its own operations. */
    private static final JavaFileObject FEED_ITEM = feedItem("FeedItem", SHAPE_FIELDS);

    /** The branch of {@link #FEED_ITEM}: the same fields, read from another entity. */
    private static final JavaFileObject REFUND_FEED_ITEM = branch("RefundFeedItem", "FeedItem", BRANCH_FIELDS);

    private static JavaFileObject feedItem(String name, String fields) {
        return source("shop." + name, """
                package shop;

                import com.rey.modelquery.annotations.Column;
                import com.rey.modelquery.annotations.Discriminator;
                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.SourceModel;
                import com.rey.modelquery.annotations.Window;
                import com.rey.modelquery.annotations.WindowFunction;
                import java.math.BigDecimal;
                import java.time.Instant;
                import java.util.Date;

                @SourceModel(root = OrderEntity.class)
                public record %s(%s) {}
                """.formatted(name, fields));
    }

    /** A branch named {@code name} of the shape {@code shape}, over {@link #REFUND_ENTITY}. */
    private static JavaFileObject branch(String name, String shape, String fields) {
        return source("shop." + name, """
                package shop;

                import com.rey.modelquery.annotations.Column;
                import com.rey.modelquery.annotations.Discriminator;
                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.SourceModel;
                import com.rey.modelquery.annotations.Window;
                import com.rey.modelquery.annotations.WindowFunction;
                import jakarta.persistence.Enumerated;
                import jakarta.persistence.EnumType;
                import jakarta.persistence.Temporal;
                import jakarta.persistence.TemporalType;
                import java.time.Instant;
                import java.util.Date;

                @SourceModel(root = RefundEntity.class, shape = %s.class)
                public record %s(%s) {}
                """.formatted(shape, name, fields));
    }

    private static Compilation compileFeed() {
        return compile(ORDER_ENTITY, REFUND_ENTITY, STATUS, REASON_CONVERTER, FEED_ITEM, REFUND_FEED_ITEM);
    }

    /** {@link #compileFeed()} with the branch's fields written as {@code fields}. */
    private static Compilation compileBranch(String fields) {
        return compile(ORDER_ENTITY, REFUND_ENTITY, STATUS, REASON_CONVERTER, FEED_ITEM,
                branch("RefundFeedItem", "FeedItem", fields));
    }

    /** The pair with the shape's fields written as {@code shapeFields} and the branch's as {@code branchFields}. */
    private static Compilation compilePair(String shapeFields, String branchFields) {
        return compile(ORDER_ENTITY, REFUND_ENTITY, STATUS, REASON_CONVERTER, feedItem("FeedItem", shapeFields),
                branch("RefundFeedItem", "FeedItem", branchFields));
    }

    private static String message(DiagnosticCode code, String detail) {
        return code.code() + ": " + detail;
    }

    @Test
    void ac_proc_34_a_discriminated_shape_matches_its_golden_file() {
        Compilation compilation = compileFeed();

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(generated(compilation, "shop.QFeedItem")).isEqualTo(resource("golden/QFeedItem.java"));
    }

    @Test
    void ac_proc_34_a_branch_matches_its_golden_file() {
        Compilation compilation = compileFeed();

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(generated(compilation, "shop.QRefundFeedItem"))
                .isEqualTo(resource("golden/QRefundFeedItem.java"));
    }

    @Test
    void ac_src_33_a_shape_has_rows_and_query_but_its_branch_has_neither() {
        Compilation compilation = compileFeed();

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(generatedFlat(compilation, "shop.QFeedItem"))
                .contains("public static final class Rows", "SourceQuery<FeedItem> source)");
        assertThat(generatedFlat(compilation, "shop.QRefundFeedItem"))
                .doesNotContain("class Rows", "query(", "MAPPER");
    }

    @Test
    void ac_proc_34_a_branch_source_is_a_source_query_of_its_shape() {
        Compilation compilation = compileFeed();

        assertThat(compilation).succeededWithoutWarnings();
        // R-PROC-38: the branch's source() builds a SourceQuery<Shape>, so it combines with its shape's branches.
        assertThat(generatedFlat(compilation, "shop.QRefundFeedItem")).contains(
                "public static SourceQuery.Builder<RefundEntity, RefundFeedItem, FeedItem> source()",
                "return SourceQuery.builder(RefundFeedItem.class, ROOT, ALL, KEY)"
                        + ".shape(FeedItem.class).discriminator(KIND, \"REFUND\");");
    }

    @Test
    void ac_proc_34_a_shape_source_fixes_its_own_discriminator() {
        Compilation compilation = compileFeed();

        assertThat(compilation).succeededWithoutWarnings();
        // R-SRC-06: the shape is the first branch of its own operations, so it fixes its discriminator too.
        assertThat(generatedFlat(compilation, "shop.QFeedItem")).contains(
                "public static SourceQuery.Builder<OrderEntity, FeedItem, FeedItem> source()",
                "return SourceQuery.builder(FeedItem.class, ROOT, ALL, KEY).discriminator(KIND, \"ORDER\");",
                "PrimaryKey.composite(KIND, ID)");
    }

    @Test
    void ac_proc_34_a_field_of_another_name_is_mq3034() {
        Compilation compilation = compileBranch("""
                @Discriminator("REFUND") @PrimaryKey String kind, @PrimaryKey Long id,
                @Column(attribute = "reason") String label, @Column(attribute = "refundedAt") Instant at""");

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3034,
                "RefundFeedItem.label: the shape FeedItem declares 'title' here; a branch maps the shape's fields "
                        + "one for one, by name, in declaration order"));
    }

    @Test
    void ac_proc_34_a_field_of_another_type_is_mq3034() {
        Compilation compilation = compilePair(SHAPE_FIELDS + ", BigDecimal amount", BRANCH_FIELDS + ", Long amount");

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3034,
                "RefundFeedItem.amount: branch RefundFeedItem maps it as Long, the shape FeedItem as BigDecimal; a "
                        + "set operation compares the stored values"));
    }

    @Test
    void ac_proc_34_a_converter_the_shape_does_not_use_is_mq3034() {
        Compilation compilation = compileBranch("""
                @Discriminator("REFUND") @PrimaryKey String kind, @PrimaryKey Long id,
                @Column(attribute = "reason", converter = ReasonConverter.class) String title,
                @Column(attribute = "refundedAt") Instant at""");

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3034,
                "RefundFeedItem.title: branch RefundFeedItem converts it with ReasonConverter, the shape FeedItem "
                        + "with no converter; a set operation compares the stored values"));
    }

    @Test
    void ac_proc_34_an_enum_type_the_shape_does_not_share_is_mq3034() {
        Compilation compilation = compilePair(SHAPE_FIELDS + ", Status status", BRANCH_FIELDS + ", Status status");

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3034,
                "RefundFeedItem.status: RefundEntity.status stores it as @Enumerated(ORDINAL), and OrderEntity.status "
                        + "as @Enumerated(STRING); a set operation compares the stored values"));
    }

    @Test
    void ac_proc_34_a_temporal_type_the_shape_does_not_share_is_mq3034() {
        Compilation compilation = compilePair(SHAPE_FIELDS + ", Date day", BRANCH_FIELDS + ", Date day");

        assertThat(compilation).failed();
        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3034,
                "RefundFeedItem.day: RefundEntity.day stores it as @Temporal(DATE), and OrderEntity.day as "
                        + "@Temporal(TIMESTAMP); a set operation compares the stored values"));
    }

    @Test
    void ac_proc_34_a_key_the_shape_does_not_share_is_mq3034() {
        // The shape's key is the discriminator and the id; the branch keys by the discriminator alone.
        Compilation compilation = compilePair(SHAPE_FIELDS, """
                @Discriminator("REFUND") @PrimaryKey String kind, Long id,
                @Column(attribute = "reason") String title, @Column(attribute = "refundedAt") Instant at""");

        assertThat(compilation).failed();
        assertThat(errors(compilation)).contains(
                message(DiagnosticCode.MQ3031, "RefundFeedItem: @PrimaryKey must be RefundEntity's id 'id'; "
                        + "group the source to key it by its @GroupBy columns"),
                message(DiagnosticCode.MQ3034, "RefundFeedItem: @PrimaryKey must be the shape FeedItem's key 'kind', "
                        + "'id', by name and in order; the branches of a set operation are matched by the shape's "
                        + "key"));
    }

    @Test
    void ac_proc_34_a_window_field_on_a_branch_is_mq3034() {
        Compilation compilation = compileBranch("""
                @Discriminator("REFUND") @PrimaryKey String kind, @PrimaryKey Long id,
                @Column(attribute = "reason") String title, @Column(attribute = "refundedAt") Instant at,
                @Window(function = WindowFunction.ROW_NUMBER, orderBy = "reason") Long rank""");

        assertThat(compilation).failed();
        assertThat(errors(compilation)).contains(
                message(DiagnosticCode.MQ3034, "RefundFeedItem.rank: a branch declares no @Window field; declare a "
                        + "window over the combined rows on a source over the shape (R-PROC-38)"),
                message(DiagnosticCode.MQ3034, "RefundFeedItem.rank: the shape FeedItem declares no field at this "
                        + "position; a branch maps the shape's fields one for one, by name, in declaration order"));
    }

    @Test
    void ac_proc_34_a_window_field_on_a_shape_with_branches_is_mq3034() {
        Compilation compilation = compile(ORDER_ENTITY, REFUND_ENTITY, STATUS,
                feedItem("WindowedFeed", """
                        @Discriminator("ORDER") @PrimaryKey String kind, @PrimaryKey Long id,
                        String title, Instant at,
                        @Window(function = WindowFunction.ROW_NUMBER, orderBy = "title") Long rank"""),
                branch("WindowedRefund", "WindowedFeed", """
                        @Discriminator("REFUND") @PrimaryKey String kind, @PrimaryKey Long id,
                        @Column(attribute = "reason") String title, @Column(attribute = "refundedAt") Instant at"""));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).contains(
                message(DiagnosticCode.MQ3034, "WindowedRefund: the shape WindowedFeed declares the @Window field "
                        + "rank, which no branch can combine with; a shape with branches declares no @Window; "
                        + "declare it on a source over the shape (R-PROC-38)"),
                message(DiagnosticCode.MQ3034, "WindowedRefund: the shape WindowedFeed declares the field 'rank' "
                        + "after every field of the branch; a branch maps the shape's fields one for one, by name, "
                        + "in declaration order"));
    }

    @Test
    void ac_proc_34_a_branch_of_a_discriminated_shape_without_a_discriminator_is_mq3034() {
        Compilation compilation = compileBranch("""
                @PrimaryKey String kind, @PrimaryKey Long id,
                @Column(attribute = "reason") String title, @Column(attribute = "refundedAt") Instant at""");

        assertThat(compilation).failed();
        assertThat(errors(compilation)).contains(
                message(DiagnosticCode.MQ3034, "RefundFeedItem: the shape FeedItem carries @Discriminator on 'kind', "
                        + "and every branch declares the same; RefundFeedItem declares none (R-SRC-06)"),
                message(DiagnosticCode.MQ3031, "RefundFeedItem: @PrimaryKey must be RefundEntity's id 'id'; "
                        + "group the source to key it by its @GroupBy columns"));
    }

    @Test
    void ac_proc_34_a_discriminator_outside_the_key_is_mq3034() {
        Compilation compilation = compile(ORDER_ENTITY, REFUND_ENTITY, STATUS,
                feedItem("LooseFeed", """
                        @Discriminator("ORDER") String kind, @PrimaryKey Long id, String title, Instant at"""),
                branch("LooseRefund", "LooseFeed", """
                        @Discriminator("REFUND") String kind, @PrimaryKey Long id,
                        @Column(attribute = "reason") String title, @Column(attribute = "refundedAt") Instant at"""));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).contains(
                message(DiagnosticCode.MQ3034, "LooseFeed.kind: @Discriminator must be part of the @PrimaryKey; a "
                        + "branch is keyed by the constant it fixes (R-SRC-06)"),
                message(DiagnosticCode.MQ3034, "LooseRefund.kind: @Discriminator must be part of the @PrimaryKey; a "
                        + "branch is keyed by the constant it fixes (R-SRC-06)"));
    }

    @Test
    void ac_proc_34_a_second_discriminator_column_is_mq3034() {
        Compilation compilation = compile(ORDER_ENTITY, REFUND_ENTITY, STATUS, feedItem("TwoKinds", """
                @Discriminator("ORDER") @PrimaryKey String kind, @Discriminator("ORDER") @PrimaryKey Long id,
                String title, Instant at"""));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).contains(message(DiagnosticCode.MQ3034, "TwoKinds.id: a model declares one "
                + "@Discriminator field, the constant that tells its branches apart; the first is kind"));
    }

    @Test
    void ac_proc_34_a_discriminator_that_is_not_a_string_is_mq3034() {
        Compilation compilation = compile(ORDER_ENTITY, REFUND_ENTITY, STATUS, feedItem("NumericKind", """
                @PrimaryKey String kind, @Discriminator("1") @PrimaryKey Long id, String title, Instant at"""));

        assertThat(compilation).failed();
        assertThat(errors(compilation)).contains(message(DiagnosticCode.MQ3034, "NumericKind.id: @Discriminator "
                + "fixes a String constant, so the field is a String (R-SRC-06)"));
    }

    private static JavaFileObject shaped(String name, String shape) {
        return source("shop." + name, """
                package shop;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.SourceModel;

                @SourceModel(root = OrderEntity.class, shape = %s.class)
                public record %s(@PrimaryKey Long id) {}
                """.formatted(shape, name));
    }

    @Test
    void ac_proc_34_a_shape_naming_itself_is_mq3034() {
        Compilation compilation = compile(ORDER_ENTITY, STATUS, shaped("Feed", "Feed"));

        assertThat(errors(compilation))
                .containsExactly(message(DiagnosticCode.MQ3034, "Feed: shape names the model itself"));
    }

    @Test
    void ac_proc_34_shapes_naming_each_other_are_mq3034_on_each() {
        Compilation compilation = compile(ORDER_ENTITY, STATUS, shaped("First", "Second"), shaped("Second", "First"));

        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                message(DiagnosticCode.MQ3034, "First: shape Second leads back to First; shapes cannot form a cycle"),
                message(DiagnosticCode.MQ3034, "Second: shape First leads back to Second; shapes cannot form a cycle"));
    }

    @Test
    void ac_proc_34_a_shape_that_is_no_source_model_is_mq3034() {
        Compilation compilation = compile(ORDER_ENTITY, STATUS, shaped("Feed", "OrderEntity"));

        assertThat(errors(compilation))
                .containsExactly(message(DiagnosticCode.MQ3034, "Feed: shape OrderEntity is not a @SourceModel"));
    }

    @Test
    void ac_proc_34_a_shape_that_is_itself_a_branch_is_mq3034() {
        Compilation compilation = compile(ORDER_ENTITY, STATUS, shaped("Feed", "Middle"), shaped("Middle", "Base"),
                source("shop.Base", """
                        package shop;

                        import com.rey.modelquery.annotations.PrimaryKey;
                        import com.rey.modelquery.annotations.SourceModel;

                        @SourceModel(root = OrderEntity.class)
                        public record Base(@PrimaryKey Long id) {}
                        """));

        assertThat(errors(compilation)).containsExactly(
                message(DiagnosticCode.MQ3034, "Feed: shape Middle is itself a branch; name the shape Base"));
    }

    @Test
    void ac_proc_34_a_shape_rooted_back_at_its_branch_is_reported_on_both_and_crashes_nothing() {
        Compilation compilation = compile(ORDER_ENTITY, STATUS, source("shop.Outer", """
                package shop;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.SourceModel;

                @SourceModel(root = Inner.class)
                public record Outer(@PrimaryKey Long id) {}
                """), source("shop.Inner", """
                package shop;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.SourceModel;

                @SourceModel(root = OrderEntity.class, shape = Outer.class)
                public record Inner(@PrimaryKey Long id) {}
                """), source("shop.OuterView", """
                package shop;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.QueryModel;

                @QueryModel(root = Outer.class)
                public record OuterView(@PrimaryKey Long id) {}
                """));

        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                message(DiagnosticCode.MQ3041,
                        "Outer: root Inner is a branch and cannot be read directly; root at the shape Outer instead"),
                message(DiagnosticCode.MQ3041,
                        "Inner: the shape Outer is a source over Inner; a source over a source cannot be a shape"));
    }

    private static JavaFileObject events(String name, String member) {
        return source("shop." + name, """
                package shop;

                import jakarta.persistence.*;

                @Entity
                public class %s {
                    @Id Long id;
                    @Basic(optional = false) %s
                }
                """.formatted(name, member));
    }

    private static JavaFileObject events(String name, String member, String idMapping) {
        return source("shop." + name, """
                package shop;

                import jakarta.persistence.*;

                @Entity
                public class %s {
                    @Id %s Status id;
                    %s
                }
                """.formatted(name, idMapping, member));
    }

    private static Compilation storedPair(String shapeMember, String branchMember, String declaration) {
        String fields = """
                @PrimaryKey @Discriminator("%s") String kind,
                @PrimaryKey @GroupBy Long id, %s""";
        String model = """
                package shop;

                import com.rey.modelquery.annotations.*;

                @SourceModel(root = %s.class%s)
                public record %s(%s) {}
                """;
        return compile(STATUS, events("Placed", shapeMember), events("Returned", branchMember),
                source("shop.Upper", """
                        package shop;

                        import jakarta.persistence.*;

                        public class Upper implements AttributeConverter<String, String> {
                            public String convertToDatabaseColumn(String value) { return value; }
                            public String convertToEntityAttribute(String column) { return column; }
                        }
                        """),
                source("shop.Shape", model.formatted("Placed", "", "Shape",
                        fields.formatted("PLACED", declaration))),
                source("shop.Branch", model.formatted("Returned", ", shape = Shape.class", "Branch",
                        fields.formatted("RETURNED", declaration))),
                source("org.hibernate.annotations.JdbcTypeCode", """
                        package org.hibernate.annotations;

                        public @interface JdbcTypeCode { int value(); }
                        """));
    }

    @Test
    void ac_proc_34_an_entity_converter_the_shape_lacks_is_mq3034() {
        Compilation compilation = storedPair("String code;", "@Convert(converter = Upper.class) String code;",
                "@PrimaryKey @GroupBy String code");

        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3034, "Branch.code: Returned.code "
                + "is String stored through @Convert shop.Upper, and Placed.code plain String; a set operation "
                + "compares the stored values"));
    }

    @Test
    void ac_proc_34_an_aggregate_over_attributes_stored_differently_is_mq3034() {
        Compilation compilation = storedPair("@Enumerated(EnumType.STRING) Status status;", "Status status;",
                "@Aggregate(fn = AggregateFunction.MAX, attribute = \"status\") Status last");

        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3034, "Branch.last: Returned.status "
                + "stores it as @Enumerated(ORDINAL), and Placed.status as @Enumerated(STRING); a set operation "
                + "compares the stored values"));
    }

    @Test
    void ac_proc_34_a_temporal_default_the_shape_spells_out_is_accepted() {
        assertThat(storedPair("@Temporal(TemporalType.TIMESTAMP) java.util.Date day;", "java.util.Date day;",
                "@PrimaryKey @GroupBy java.util.Date day")).succeededWithoutWarnings();
    }

    @Test
    void ac_proc_34_a_mapping_the_processor_cannot_tell_about_is_accepted() {
        assertThat(storedPair("@org.hibernate.annotations.JdbcTypeCode(1) Status status;",
                "@Enumerated(EnumType.STRING) Status status;", "@PrimaryKey @GroupBy Status status"))
                .succeededWithoutWarnings();
    }

    private static Compilation toOneBranches(String shapeId, String branchId) {
        String model = """
                package shop;

                import com.rey.modelquery.annotations.*;

                @SourceModel(root = %s.class%s)
                public record %s(@PrimaryKey @Discriminator("%s") String kind, @PrimaryKey @GroupBy Long id,
                        @PrimaryKey @GroupBy @Column(attribute = "owner") Status owner) {}
                """;
        return compile(STATUS, events("Placed", "@ManyToOne PlacedOwner owner;"),
                events("Returned", "@ManyToOne ReturnedOwner owner;"),
                events("PlacedOwner", "", shapeId), events("ReturnedOwner", "", branchId),
                source("shop.Shape", model.formatted("Placed", "", "Shape", "PLACED")),
                source("shop.Branch", model.formatted("Returned", ", shape = Shape.class", "Branch", "RETURNED")));
    }

    @Test
    void ac_proc_34_a_to_one_column_is_stored_as_its_targets_id() {
        assertThat(errors(toOneBranches("@Enumerated(EnumType.STRING)", ""))).anySatisfy(error -> assertThat(error)
                .startsWith("MQ3034: Branch.owner: ").contains("@Enumerated(ORDINAL)", "@Enumerated(STRING)"));
        assertThat(toOneBranches("", "")).succeededWithoutWarnings();
    }

    @Test
    void ac_proc_34_a_built_in_converter_one_branch_lacks_is_mq3034() {
        Compilation compilation = storedPair("java.time.Instant at;", "java.sql.Timestamp at;",
                "@PrimaryKey @GroupBy java.time.Instant at");

        assertThat(errors(compilation)).containsExactly(message(DiagnosticCode.MQ3034, "Branch.at: branch Branch "
                + "converts it with InstantTimestampConverter, the shape Shape with no converter; a set operation "
                + "compares the stored values"));
    }

    private static Compilation computedAgainstColumn(String shapeMember, String branchMember) {
        String model = """
                package shop;

                import com.rey.modelquery.annotations.*;

                @SourceModel(root = %s.class%s)
                public record %s(@PrimaryKey @Discriminator("%s") String kind, @PrimaryKey Long id,
                        %s) {}
                """;
        String definition = """
                package shop;

                import com.rey.modelquery.core.ColumnField;
                import com.rey.modelquery.core.Expr;
                import com.rey.modelquery.core.ExpressionDefinition;
                import com.rey.modelquery.core.ExpressionField;
                import com.rey.modelquery.core.TableField;

                public final class %1$sDef implements ExpressionDefinition<%1$s, Long> {
                    public static final %1$sDef INSTANCE = new %1$sDef();

                    @Override
                    public ExpressionField<%1$s, Long> expression() {
                        return Expr.times(ColumnField.of(%1$s.class, TableField.root(%2$s.class), "amount",
                                Long.class), 2L);
                    }
                }
                """;
        return compile(events("Placed", "Long amount;"), events("Returned", "Long amount;"),
                source("shop.ShapeDef", definition.formatted("Shape", "Placed")),
                source("shop.BranchDef", definition.formatted("Branch", "Returned")),
                source("shop.Twice", """
                        package shop;

                        import com.rey.modelquery.core.ColumnConverter;

                        public final class Twice implements ColumnConverter<Long, Long> {
                            public static final Twice INSTANCE = new Twice();
                            @Override public Long toModel(Long value) { return value; }
                            @Override public Long toAttribute(Long value) { return value; }
                        }
                        """),
                source("shop.Shape", model.formatted("Placed", "", "Shape", "PLACED", shapeMember)),
                source("shop.Branch",
                        model.formatted("Returned", ", shape = Shape.class", "Branch", "RETURNED", branchMember)));
    }

    private static final String COMPUTED = "@Computed(%sDef.class) Long total";
    private static final String CONVERTED = "@Column(attribute = \"amount\", converter = Twice.class) Long total";

    @Test
    void ac_proc_34_a_converted_column_against_a_computed_shape_field_is_mq3034() {
        assertThat(errors(computedAgainstColumn(COMPUTED.formatted("Shape"), CONVERTED)))
                .containsExactly(message(DiagnosticCode.MQ3034,
                "Branch.total: branch Branch converts it with Twice, the shape Shape with no converter; a set "
                        + "operation compares the stored values"));
    }

    @Test
    void ac_proc_34_a_computed_branch_field_against_a_converted_shape_column_is_mq3034() {
        assertThat(errors(computedAgainstColumn(CONVERTED, COMPUTED.formatted("Branch"))))
                .containsExactly(message(DiagnosticCode.MQ3034,
                "Branch.total: branch Branch converts it with no converter, the shape Shape with Twice; a set "
                        + "operation compares the stored values"));
    }

    @Test
    void ac_proc_34_a_cycle_of_derived_ids_is_unknown_and_crashes_nothing() {
        String model = """
                package shop;

                import com.rey.modelquery.annotations.*;

                @SourceModel(root = Holder.class%s)
                public record %s(@PrimaryKey @Discriminator("%s") String kind, @PrimaryKey @GroupBy Long id,
                        @PrimaryKey @GroupBy @Column(attribute = "a") Long aId) {}
                """;
        Compilation compilation = compile(source("shop.Holder", """
                        package shop;
                        import jakarta.persistence.*;
                        @Entity public class Holder { @Id Long id; @ManyToOne A a; }
                        """), source("shop.A", """
                        package shop;
                        import jakarta.persistence.*;
                        @Entity public class A { @Id @OneToOne B b; }
                        """), source("shop.B", """
                        package shop;
                        import jakarta.persistence.*;
                        @Entity public class B { @Id @OneToOne A a; }
                        """),
                source("shop.Shape", model.formatted("", "Shape", "PLACED")),
                source("shop.Branch", model.formatted(", shape = Shape.class", "Branch", "RETURNED")));

        assertThat(errors(compilation)).anySatisfy(error -> assertThat(error).startsWith("MQ3002: "));
    }

    @Test
    void ac_proc_83_a_discriminator_outside_a_source_model_is_mq3034() {
        JavaFileObject orderView = model("OrderView", "@QueryModel(root = OrderEntity.class)",
                "@PrimaryKey Long id, @Discriminator(\"ORDER\") String kindd");
        JavaFileObject feedView = model("FeedView", "@QueryModel(root = FeedItem.class)",
                "@Discriminator(\"ORDER\") @PrimaryKey String kind, @PrimaryKey Long id");
        JavaFileObject patch = model("OrderPatch", "@UpdateModel(root = OrderEntity.class)",
                "@PrimaryKey Long id, @Discriminator(\"ORDER\") String title");

        Compilation compilation = compile(ORDER_ENTITY, STATUS, FEED_ITEM, orderView, feedView, patch);

        String outside = ": @Discriminator is only allowed on a @SourceModel, where it fixes a branch's constant";
        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                message(DiagnosticCode.MQ3034, "OrderView.kindd" + outside),
                message(DiagnosticCode.MQ3034, "FeedView.kind" + outside),
                message(DiagnosticCode.MQ3034, "OrderPatch.title" + outside));
    }

    @Test
    void ac_proc_82_a_discriminator_column_takes_a_converter_and_no_other_member() {
        JavaFileObject converted = feedItem("Converted",
                "@Discriminator(\"ORDER\") @PrimaryKey @Column(converter = ReasonConverter.class) String kind, "
                        + "@PrimaryKey Long id");
        JavaFileObject renamed = feedItem("Renamed", "@Discriminator(\"ORDER\") @PrimaryKey "
                + "@Column(attribute = \"status\", converter = ReasonConverter.class) String kind, @PrimaryKey "
                        + "Long id");

        assertThat(errors(compile(ORDER_ENTITY, STATUS, REASON_CONVERTER, converted))).isEmpty();
        assertThat(errors(compile(ORDER_ENTITY, STATUS, REASON_CONVERTER, renamed))).containsExactly(message(
                DiagnosticCode.MQ3034, "Renamed.kind: @Discriminator can't be combined with @Column(attribute)"));
        JavaFileObject treated = feedItem("Treated", "@Discriminator(\"ORDER\") @PrimaryKey "
                + "@Column(treat = String.class, converter = ReasonConverter.class) String kind, @PrimaryKey Long id");
        assertThat(errors(compile(ORDER_ENTITY, STATUS, REASON_CONVERTER, treated))).containsExactly(message(
                DiagnosticCode.MQ3042, "Treated.kind: treat is not allowed on a key or @Discriminator; read the root's "
                        + "attribute"));
    }

    private static JavaFileObject model(String name, String annotation, String fields) {
        return source("shop." + name, """
                package shop;

                import com.rey.modelquery.annotations.Discriminator;
                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.QueryModel;
                import com.rey.modelquery.annotations.UpdateModel;

                %s
                public record %s(%s) {}
                """.formatted(annotation, name, fields));
    }
}
