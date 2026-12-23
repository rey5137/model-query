package com.rey.modelquery.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.rey.modelquery.processor.ProcessorHarness.compile;
import static com.rey.modelquery.processor.ProcessorHarness.errors;
import static com.rey.modelquery.processor.ProcessorHarness.generatedFlat;
import static com.rey.modelquery.processor.ProcessorHarness.source;

import com.google.testing.compile.Compilation;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.Test;

/** Invalid processor forms of entity joins (AC-SRC-56, R-PROC-46). */
class EntityJoinChecksTest {

    private static final String SOURCE_JOIN = """
            @JoinSource(name = "edge", source = EdgeView.class,
                    on = @JoinSource.On(column = "id", key = "nodeId"))
            """;
    private static final String ENTITY_JOIN = """
            @JoinEntity(name = "manager", source = "edge", entity = Profile.class,
                    on = @JoinEntity.On(field = "managerId"))
            """;
    private static final String FIELDS = "@PrimaryKey Long id";
    private static final String PROFILE = "@Id Long id; String name;";

    private static Compilation model(String joins, String fields, String profile) {
        return model(joins, fields, profile, "Long managerId", "Long managerId", "", "@QueryModel");
    }

    private static Compilation model(String joins, String fields, String profile, String edgeField,
            String sourceField, String filters, String kind) {
        JavaFileObject node = source("shop.Node", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class Node {
                    @Id Long id;
                    @ManyToOne Node parent;
                    @Enumerated(EnumType.STRING) Shape shape;
                    @OneToMany java.util.List<Node> children;
                    Float rate;
                    Double ratio;
                }
                """);
        JavaFileObject subtype = source("shop.SpecialNode", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class SpecialNode extends Node { String extra; }
                """);
        JavaFileObject shape = source("shop.Shape", """
                package shop;
                public enum Shape { A, B }
                """);
        JavaFileObject edge = source("shop.Edge", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class Edge { @Id Long nodeId;
                """ + edgeField + "; }");
        JavaFileObject view = source("shop.EdgeView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @SourceModel(root = Edge.class)
                public record EdgeView(@PrimaryKey Long nodeId,
                """ + sourceField + ") {}");
        JavaFileObject target = source("shop.Profile", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class Profile {
                """ + profile + " }");
        JavaFileObject part = source("shop.Key", """
                package shop;
                import jakarta.persistence.*;
                @Embeddable public class Key { Long tenant; Long id; }
                """);
        JavaFileObject converter = source("shop.CodeConverter", """
                package shop;
                import com.rey.modelquery.core.ColumnConverter;
                public class CodeConverter implements ColumnConverter<String, Long> {
                    public String toModel(Long value) { return value == null ? null : value.toString(); }
                    public Long toAttribute(String value) { return value == null ? null : Long.valueOf(value); }
                }
                """);
        return compile(node, subtype, shape, edge, view, target, part, converter, expression(),
                source("shop.Detail", """
                package shop;
                import com.rey.modelquery.annotations.*;
                """ + kind + "(root = Node.class)\n" + joins + filters
                + "public record Detail(" + fields + ") {}"));
    }

    private static JavaFileObject expression() {
        return source("shop.IdExpr", """
                package shop;
                import com.rey.modelquery.core.*;
                public final class IdExpr implements ExpressionDefinition<Detail, Long> {
                    public static final IdExpr INSTANCE = new IdExpr();
                    public ExpressionField<Detail, Long> expression() {
                        return Expr.times(ColumnField.of(Detail.class, TableField.root(Node.class), "id", Long.class),
                                1L);
                    }
                }
                """);
    }

    private static void rejected(Compilation compilation, String detail) {
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorContaining("MQ3046:");
        assertThat(compilation).hadErrorContaining(detail);
    }

    @Test
    void ac_src_56_reserved_entity_join_constants_are_mq3046() {
        for (String name : new String[] {"key", "all", "root"}) {
            rejected(model(SOURCE_JOIN + ENTITY_JOIN.replace("name = \"manager\"", "name = \"" + name + "\""),
                    FIELDS, PROFILE), "constant " + name.toUpperCase());
        }
    }

    @Test
    void ac_src_56_entity_join_constant_clashing_with_field_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN, FIELDS + ", @Column(attribute = \"id\") Long manager", PROFILE),
                "constant MANAGER");
    }

    @Test
    void ac_src_56_treat_on_joined_entity_column_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN,
                FIELDS + ", @Column(entityJoin = \"manager\", treat = Profile.class) String name", PROFILE),
                "treat cannot be combined with entityJoin");
    }

    @Test
    void ac_src_56_treat_on_joined_entity_filter_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN, FIELDS, PROFILE, "Long managerId", "Long managerId",
                "@FilterColumn(name = \"NAME\", entityJoin = \"manager\", path = \"name\", treat = Profile.class)",
                "@QueryModel"), "treat cannot be combined with entityJoin");
    }

    @Test
    void ac_proc_48_bad_joined_column_path_reports_only_the_real_field() {
        Compilation compilation = model(SOURCE_JOIN + ENTITY_JOIN,
                FIELDS + ", @Column(entityJoin = \"manager\", attribute = \"nope\") String name", PROFILE);
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("Detail.name:");
    }

    @Test
    void ac_proc_48_bad_joined_column_converter_is_reported_once() {
        Compilation compilation = model(SOURCE_JOIN + ENTITY_JOIN,
                FIELDS + ", @Column(entityJoin = \"manager\", converter = CodeConverter.class) String name", PROFILE);
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("MQ3014:");
    }

    @Test
    void ac_src_56_partial_id_pairs_are_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN.replace("field = \"managerId\"",
                "field = \"managerId\", id = \"key.id\""), FIELDS, "@EmbeddedId Key key;"),
                "cover every basic id attribute exactly once");
    }

    @Test
    void ac_src_56_extra_id_pair_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN.replace("on = @JoinEntity.On(field = \"managerId\")",
                "on = {@JoinEntity.On(field = \"managerId\"), "
                        + "@JoinEntity.On(field = \"nodeId\")}"), FIELDS, PROFILE),
                "more than once");
    }

    @Test
    void ac_src_56_non_id_attribute_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN.replace("field = \"managerId\"",
                "field = \"managerId\", id = \"name\""), FIELDS, PROFILE), "must be a basic id attribute");
    }

    @Test
    void ac_src_56_association_id_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN, FIELDS, "@Id @ManyToOne Node id;"),
                "must be a basic id attribute");
    }

    @Test
    void ac_src_56_converted_anchor_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN, FIELDS, PROFILE, "Long managerId",
                "@Column(converter = CodeConverter.class) String managerId", "", "@QueryModel"), "has a converter");
    }

    @Test
    void ac_src_56_implicit_converter_on_anchor_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN, FIELDS, "@Id java.sql.Timestamp id;", "java.sql.Timestamp managerId",
                "java.time.Instant managerId", "", "@QueryModel"), "has a converter");
    }

    @Test
    void ac_src_56_boxed_type_mismatch_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN, FIELDS, "@Id Integer id;"), "different boxed types");
    }

    @Test
    void ac_src_56_primitive_and_boxed_types_are_equal() {
        Compilation compilation = model(SOURCE_JOIN + ENTITY_JOIN, FIELDS, "@Id int id;", "int managerId",
                "Integer managerId", "", "@QueryModel");
        assertThat(compilation).succeededWithoutWarnings();
    }

    @Test
    void ac_src_56_unknown_anchor_join_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN.replace("source = \"edge\"", "source = \"missing\""), FIELDS, PROFILE),
                "source 'missing' must name a @JoinSource of this model");
    }

    @Test
    void ac_src_56_unknown_anchor_field_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN.replace("field = \"managerId\"", "field = \"missing\""), FIELDS,
                PROFILE), "unknown anchor field 'missing'");
    }

    @Test
    void ac_src_56_anchor_must_be_a_join_source_declared_on_this_model() {
        rejected(model(ENTITY_JOIN.replace("source = \"edge\"", "source = \"EdgeView\""), FIELDS, PROFILE),
                "must name a @JoinSource of this model");
    }

    @Test
    void ac_src_56_a_join_source_whose_model_failed_to_resolve_reports_only_its_own_error() {
        var compilation = model(SOURCE_JOIN + ENTITY_JOIN, FIELDS, PROFILE, "Long managerId",
                "@Column(attribute = \"nope\") Long managerId", "", "@QueryModel");
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorContaining("nope");
        compilation.errors().forEach(error -> org.assertj.core.api.Assertions
                .assertThat(error.getMessage(java.util.Locale.ROOT)).doesNotContain("must name a @JoinSource"));
    }

    @Test
    void ac_src_56_entity_join_cannot_anchor_another_entity_join() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN
                + ENTITY_JOIN.replace("name = \"manager\"", "name = \"other\"")
                        .replace("source = \"edge\"", "source = \"manager\""), FIELDS, PROFILE),
                "source 'manager' must name a @JoinSource of this model");
    }

    @Test
    void ac_src_56_selected_to_many_path_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN,
                FIELDS + ", @Column(entityJoin = \"manager\", attribute = \"reports.id\") Long reportId",
                PROFILE + " @OneToMany java.util.List<Profile> reports;"), "to-many attribute");
    }

    @Test
    void ac_src_56_filter_to_many_path_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN, FIELDS,
                PROFILE + " @OneToMany java.util.List<Profile> reports;", "Long managerId", "Long managerId",
                "@FilterColumn(name = \"REPORT\", entityJoin = \"manager\", path = \"reports.id\")", "@QueryModel"),
                "to-many attribute");
    }

    @Test
    void ac_src_56_nested_join_on_entity_column_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN,
                FIELDS + ", @Join @Column(entityJoin = \"manager\", attribute = \"boss\") Detail boss",
                PROFILE + " @ManyToOne Profile boss;"), "a nested @Join on a joined entity is forbidden");
    }

    @Test
    void ac_src_56_primary_key_on_entity_column_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN,
                FIELDS + ", @PrimaryKey @Column(entityJoin = \"manager\", attribute = \"id\") Long managerId", PROFILE),
                "@PrimaryKey is forbidden");
    }

    @Test
    void ac_src_56_entity_join_on_source_model_is_mq3046() {
        rejected(model(ENTITY_JOIN, FIELDS, PROFILE, "Long managerId", "Long managerId", "", "@SourceModel"),
                "@JoinEntity needs a @QueryModel rooted at an entity");
    }

    @Test
    void ac_src_56_duplicate_entity_join_name_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN + ENTITY_JOIN, FIELDS, PROFILE), "duplicate join name");
    }

    @Test
    void ac_src_56_entity_and_source_share_the_join_namespace() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN.replace("name = \"manager\"", "name = \"edge\""), FIELDS, PROFILE),
                "duplicate join name");
    }

    @Test
    void ac_src_56_column_naming_unknown_entity_join_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN,
                FIELDS + ", @Column(entityJoin = \"missing\", attribute = \"name\") String managerName", PROFILE),
                "unknown entity join");
    }

    @Test
    void ac_src_56_filter_naming_unknown_entity_join_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN, FIELDS, PROFILE, "Long managerId", "Long managerId",
                "@FilterColumn(name = \"NAME\", entityJoin = \"missing\", path = \"name\")", "@QueryModel"),
                "unknown entity join");
    }

    @Test
    void ac_src_56_complete_embedded_id_pairs_are_accepted() {
        Compilation compilation = model(SOURCE_JOIN + """
                @JoinEntity(name = "manager", source = "edge", entity = Profile.class, on = {
                    @JoinEntity.On(field = "managerId", id = "key.id"),
                    @JoinEntity.On(field = "nodeId", id = "key.tenant")})
                """, FIELDS, "@EmbeddedId Key key;");
        assertThat(compilation).succeededWithoutWarnings();
    }

    @Test
    void ac_src_56_empty_id_pairs_are_mq3046() {
        rejected(model(SOURCE_JOIN + "@JoinEntity(name = \"manager\", source = \"edge\","
                        + " entity = Profile.class, on = {})",
                FIELDS, PROFILE), "cover every basic id attribute exactly once");
    }

    @Test
    void ac_src_56_composite_id_pair_requires_an_explicit_id() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN, FIELDS, "@EmbeddedId Key key;"),
                "must be a basic id attribute");
    }

    @Test
    void ac_src_56_entity_must_be_a_jpa_entity() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN.replace("entity = Profile.class", "entity = String.class"),
                FIELDS, PROFILE), "entity must name a JPA @Entity");
    }

    @Test
    void ac_src_56_entity_must_not_be_a_primitive_class() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN.replace("entity = Profile.class", "entity = int.class"),
                FIELDS + ", @Column(entityJoin = \"manager\", attribute = \"id\") Long managerId", PROFILE),
                "entity must name a JPA @Entity");
    }

    @Test
    void ac_src_56_join_name_must_be_a_java_identifier() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN.replace("name = \"manager\"", "name = \"bad-name\""),
                FIELDS, PROFILE), "name must be a Java identifier");
    }

    @Test
    void ac_proc_49_both_field_and_column_is_mq3046() {
        rejected(model(SOURCE_JOIN + "@JoinEntity(name = \"manager\", source = \"edge\", entity = Profile.class, "
                + "on = @JoinEntity.On(field = \"managerId\", column = \"id\"))", FIELDS, PROFILE),
                "exactly one of field and column");
    }

    @Test
    void ac_proc_49_neither_field_nor_column_is_mq3046() {
        rejected(model("@JoinEntity(name = \"manager\", entity = Profile.class, on = @JoinEntity.On(id = \"id\"))",
                FIELDS, PROFILE), "exactly one of field and column");
    }

    @Test
    void ac_proc_49_mixed_pairs_are_mq3046() {
        rejected(model(SOURCE_JOIN + """
                @JoinEntity(name = "manager", source = "edge", entity = Profile.class, on = {
                    @JoinEntity.On(field = "managerId", id = "key.id"),
                    @JoinEntity.On(column = "id", id = "key.tenant")})
                """, FIELDS, "@EmbeddedId Key key;"), "pairs mix");
    }

    @Test
    void ac_proc_49_column_with_source_is_mq3046() {
        rejected(model(SOURCE_JOIN + "@JoinEntity(name = \"manager\", source = \"edge\", entity = Profile.class, "
                + "on = @JoinEntity.On(column = \"id\"))", FIELDS, PROFILE), "a column anchor takes no source");
    }

    @Test
    void ac_proc_49_field_without_source_is_mq3046() {
        rejected(model("@JoinEntity(name = \"manager\", entity = Profile.class, "
                + "on = @JoinEntity.On(field = \"managerId\"))", FIELDS, PROFILE), "a field anchor needs a source");
    }

    @Test
    void ac_proc_49_anchor_over_a_joined_source_is_mq3046() {
        rejected(model(SOURCE_JOIN + "@JoinEntity(name = \"manager\", entity = Profile.class, "
                + "on = @JoinEntity.On(column = \"managerId\"))",
                FIELDS + ", @SourceColumn(join = \"edge\", field = \"managerId\") Long managerId", PROFILE),
                "reads the joined source");
    }

    @Test
    void ac_proc_49_anchor_over_another_entity_join_is_mq3046() {
        rejected(model(SOURCE_JOIN + ENTITY_JOIN + """
                @JoinEntity(name = "other", entity = Profile.class, on = @JoinEntity.On(column = "managerId"))
                """, FIELDS + ", @Column(entityJoin = \"manager\", attribute = \"id\") Long managerId", PROFILE),
                "reads the entity join 'manager', which is anchored on a joined source");
    }

    @Test
    void ac_proc_49_anchor_through_a_to_many_path_is_mq3046() {
        rejected(model("@JoinEntity(name = \"manager\", entity = Profile.class, "
                + "on = @JoinEntity.On(column = \"CHILD_ID\"))", FIELDS, PROFILE, "Long managerId", "Long managerId",
                "@FilterColumn(name = \"CHILD_ID\", path = \"children.id\")", "@QueryModel"),
                "traverses the to-many");
    }

    @Test
    void ac_proc_49_anchor_on_a_treated_column_is_mq3046() {
        rejected(model("@JoinEntity(name = \"manager\", entity = Profile.class, "
                + "on = @JoinEntity.On(column = \"nodeId\"))",
                FIELDS + ", @Column(attribute = \"id\", treat = SpecialNode.class) Long nodeId", PROFILE),
                "reads the treated");
    }

    @Test
    void ac_proc_49_anchor_on_an_id_form_column_is_mq3046() {
        rejected(model("@JoinEntity(name = \"manager\", entity = Profile.class, "
                + "on = @JoinEntity.On(column = \"parentId\"))",
                FIELDS + ", @Column(attribute = \"parent\") Long parentId", PROFILE), "reads its id");
    }

    @Test
    void ac_proc_49_anchor_on_an_expression_is_mq3046() {
        rejected(model("@JoinEntity(name = \"manager\", entity = Profile.class, "
                + "on = @JoinEntity.On(column = \"doubled\"))",
                FIELDS + ", @Computed(IdExpr.class) Long doubled", PROFILE), "is an expression");
    }

    @Test
    void ac_proc_49_when_on_an_unknown_column_is_mq3046() {
        rejected(model("@JoinEntity(name = \"manager\", entity = Profile.class, on = @JoinEntity.On(column = \"id\"), "
                + "when = @JoinEntity.When(column = \"missing\", value = \"1\"))", FIELDS, PROFILE),
                "when unknown anchor column 'missing'");
    }

    @Test
    void ac_proc_49_when_on_an_enum_column_is_mq3046() {
        rejected(model("@JoinEntity(name = \"manager\", entity = Profile.class, on = @JoinEntity.On(column = \"id\"), "
                + "when = @JoinEntity.When(column = \"shape\", value = \"A\"))", FIELDS, PROFILE,
                "Long managerId", "Long managerId", "@FilterColumn(name = \"shape\", path = \"shape\")", "@QueryModel"),
                "an enum value does not bind");
    }

    @Test
    void ac_proc_49_when_value_that_does_not_parse_is_mq3046() {
        rejected(model("@JoinEntity(name = \"manager\", entity = Profile.class, on = @JoinEntity.On(column = \"id\"), "
                + "when = @JoinEntity.When(column = \"id\", value = \"abc\"))", FIELDS, PROFILE),
                "'abc' is not a Long");
    }

    @Test
    void ac_proc_49_when_value_that_does_not_parse_as_float_or_double_is_mq3046() {
        for (String column : new String[] {"rate", "ratio"}) {
            rejected(model("@JoinEntity(name = \"manager\", entity = Profile.class, "
                    + "on = @JoinEntity.On(column = \"id\"), "
                    + "when = @JoinEntity.When(column = \"" + column + "\", value = \"abc\"))", FIELDS, PROFILE,
                    "Long managerId", "Long managerId",
                    "@FilterColumn(name = \"" + column + "\", path = \"" + column + "\")", "@QueryModel"),
                    "'abc' is not a " + (column.equals("rate") ? "Float" : "Double"));
        }
    }

    @Test
    void ac_proc_49_second_when_is_mq3046() {
        rejected(model("@JoinEntity(name = \"manager\", entity = Profile.class, on = @JoinEntity.On(column = \"id\"), "
                + "when = {@JoinEntity.When(column = \"id\", value = \"1\"), "
                + "@JoinEntity.When(column = \"id\", value = \"2\")})", FIELDS, PROFILE),
                "a join takes one when");
    }

    @Test
    void ac_proc_71_keyed_child_generates_conditional_and_chained_entity_joins() {
        checkGeneratedChildJoins(false);
    }

    @Test
    void ac_proc_76_correlated_child_generates_conditional_and_chained_entity_joins() {
        checkGeneratedChildJoins(true);
    }

    private static void checkGeneratedChildJoins(boolean correlated) {
        JavaFileObject parent = source("shop.ParentEntity", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class ParentEntity {
                    @Id Long id;
                    @OneToMany java.util.List<Node> children;
                }
                """);
        JavaFileObject child = source("shop.ChildRow", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = Node.class)
                @JoinEntity(name = "manager", entity = Profile.class, on = @JoinEntity.On(column = "id"),
                        when = @JoinEntity.When(column = "id", value = "1"))
                @JoinEntity(name = "detail", entity = Profile.class, on = @JoinEntity.On(column = "managerId"))
                public record ChildRow(@PrimaryKey Long id,
                        @Column(entityJoin = "manager", attribute = "id") Long managerId,
                        @Join(entityJoin = "detail") java.util.Optional<Detail> detail) {}
                """);
        Compilation compilation = compile(
                source("shop.Node", """
                        package shop;
                        import jakarta.persistence.*;
                        @Entity public class Node { @Id Long id; }
                        """),
                source("shop.Profile", """
                        package shop;
                        import jakarta.persistence.*;
                        @Entity public class Profile { @Id Long id; }
                        """),
                source("shop.Detail", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        @QueryModel(root = Profile.class)
                        public record Detail(@PrimaryKey Long id) {}
                        """),
                parent, child,
                source("shop.Parent", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        import java.util.List;
                        @QueryModel(root = ParentEntity.class)
                        public record Parent(@PrimaryKey Long id,
                                %s) {}
                        """.formatted(correlated
                                ? "@Child(correlated = true) List<ChildRow> correlated"
                                : "@Child(foreignKey = \"id\") List<ChildRow> children, "
                                        + "@Child(through = \"children\") List<ChildRow> linked")));
        assertThat(compilation).succeededWithoutWarnings();
        org.assertj.core.api.Assertions.assertThat(generatedFlat(compilation, "shop.QChildRow"))
                .contains("EntityJoin.on(ID, \"id\"))).when(ID, 1L)")
                .contains("DETAIL = EntityJoin.of(\"detail\", Profile.class, JoinKind.LEFT, "
                        + "List.of(EntityJoin.on(MANAGER_ID, \"id\")))")
                .contains(".joinEntity(MANAGER).joinEntity(DETAIL)")
                .contains("DETAIL_TABLE = DETAIL.root()")
                .contains("Row detail = row.scoped(DETAIL_TABLE)")
                .contains("detail.get(QDetail.ID) == null ? Optional.empty() "
                        + ": Optional.of(QDetail.MAPPER.map(detail))");
        String parentSource = generatedFlat(compilation, "shop.QParent");
        if (correlated) {
            org.assertj.core.api.Assertions.assertThat(parentSource)
                    .contains("CorrelatedChildField<Parent, ChildRow> CORRELATED", "QChildRow.query()");
            return;
        }
        for (String field : java.util.List.of("CHILDREN", "LINKED")) {
            String declaration = "ChildField<Parent, ChildRow> " + field + " = new ChildField<Parent, ChildRow>";
            org.assertj.core.api.Assertions.assertThat(parentSource).contains(declaration);
            int start = parentSource.indexOf(declaration);
            org.assertj.core.api.Assertions.assertThat(parentSource.substring(start, parentSource.indexOf("};", start)))
                    .contains("query() { return QChildRow.query();");
        }
    }

    @Test
    void ac_proc_50_unknown_aggregate_entity_join_is_mq3046_with_or_without_an_attribute() {
        for (String attribute : new String[] {"", ", attribute = \"id\"", ", attribute = \"absent\"",
                ", attribute = \"absent\", distinct = true", ", attribute = \"parent.id\"",
                ", attribute = \"children.id\""}) {
            Compilation compilation = model(SOURCE_JOIN + ENTITY_JOIN,
                    "@Aggregate(fn = AggregateFunction.COUNT, entityJoin = \"missing\"" + attribute + ") Long total",
                    PROFILE);
            rejected(compilation, "Detail entity join 'missing': unknown entity join");
            assertThat(compilation).hadErrorCount(1);
        }
        for (String fn : new String[] {"SUM", "AVG", "MIN", "MAX", "FIRST_BY"}) {
            String order = fn.equals("FIRST_BY") ? ", orderBy = \"absentOrder\"" : "";
            Compilation compilation = model(SOURCE_JOIN + ENTITY_JOIN,
                    "@Aggregate(fn = AggregateFunction." + fn + ", entityJoin = \"missing\","
                            + " attribute = \"absent\"" + order + ") Long total", PROFILE);
            rejected(compilation, "Detail entity join 'missing': unknown entity join");
            assertThat(compilation).hadErrorCount(1);
        }
    }

    @Test
    void ac_proc_50_entity_join_with_an_expression_is_mq3046_for_every_function() {
        for (String fn : new String[] {"COUNT", "SUM", "AVG", "MIN", "MAX", "FIRST_BY"}) {
            String order = fn.equals("FIRST_BY") ? ", orderBy = \"id\"" : "";
            for (String join : new String[] {"manager", "missing"}) {
                Compilation compilation = model(SOURCE_JOIN + ENTITY_JOIN,
                        "@Aggregate(fn = AggregateFunction." + fn + ", entityJoin = \"" + join + "\","
                                + " expression = IdExpr.class" + order + ") Long total", PROFILE);
                rejected(compilation, "Detail.total: @Aggregate entityJoin cannot be combined with expression");
                assertThat(compilation).hadErrorCount(1);
            }
        }
    }

    @Test
    void ac_proc_50_root_expression_aggregates_keep_their_scope() {
        for (String fn : new String[] {"COUNT", "SUM", "AVG", "MIN", "MAX", "FIRST_BY"}) {
            String order = fn.equals("FIRST_BY") ? ", orderBy = \"id\"" : "";
            String type = fn.equals("AVG") ? "Double" : "Long";
            for (String join : new String[] {"", ", entityJoin = \"\""}) {
                Compilation compilation = model(SOURCE_JOIN + ENTITY_JOIN, "@GroupBy Long id, "
                        + "@Aggregate(fn = AggregateFunction." + fn + ", expression = IdExpr.class"
                        + join + order + ") " + type + " total", PROFILE);
                assertThat(compilation).succeededWithoutWarnings();
            }
        }
    }

    @Test
    void ac_proc_50_entity_join_expression_rejection_precedes_path_and_option_checks() {
        for (String options : new String[] {
                "fn = AggregateFunction.COUNT, distinct = true",
                "fn = AggregateFunction.SUM, distinct = true",
                "fn = AggregateFunction.SUM, attribute = \"absent\"",
                "fn = AggregateFunction.FIRST_BY, orderBy = \"absentOrder\"",
                "fn = AggregateFunction.MAX, orderBy = \"id\"",
                "fn = AggregateFunction.MAX, filter = IdExpr.class",
                "fn = AggregateFunction.MAX, scale = 31"}) {
            Compilation compilation = model(SOURCE_JOIN + ENTITY_JOIN,
                    "@Aggregate(" + options + ", entityJoin = \"manager\", expression = IdExpr.class) Long total",
                    PROFILE);
            rejected(compilation, "Detail.total: @Aggregate entityJoin cannot be combined with expression");
            assertThat(compilation).hadErrorCount(1);
        }
        Compilation wrongExpression = model(SOURCE_JOIN + ENTITY_JOIN,
                "@Aggregate(fn = AggregateFunction.SUM, entityJoin = \"manager\","
                        + " expression = String.class) Long total", PROFILE);
        rejected(wrongExpression, "Detail.total: @Aggregate entityJoin cannot be combined with expression");
        assertThat(wrongExpression).hadErrorCount(1);
    }

    @Test
    void ac_proc_50_joined_aggregate_paths_keep_existing_attribute_and_type_diagnostics() {
        Compilation missing = model(SOURCE_JOIN + ENTITY_JOIN,
                "@GroupBy Long id, "
                        + "@Aggregate(fn = AggregateFunction.MAX, entityJoin = \"manager\", "
                        + "attribute = \"absent\") Long total",
                PROFILE);
        assertThat(missing).failed();
        assertThat(missing).hadErrorContaining("MQ3001:");
        assertThat(missing).hadErrorCount(1);
        Compilation wrongType = model(SOURCE_JOIN + ENTITY_JOIN,
                "@GroupBy Long id, "
                        + "@Aggregate(fn = AggregateFunction.MAX, entityJoin = \"manager\", "
                        + "attribute = \"name\") Long total",
                PROFILE);
        assertThat(wrongType).failed();
        assertThat(wrongType).hadErrorContaining("MQ3202:");
        Compilation many = model(SOURCE_JOIN + ENTITY_JOIN,
                "@GroupBy Long id, "
                        + "@Aggregate(fn = AggregateFunction.COUNT, entityJoin = \"manager\","
                        + " attribute = \"peers.id\") Long total",
                PROFILE + " @OneToMany java.util.List<Profile> peers;");
        rejected(many, "a joined-entity path cannot traverse a to-many attribute");
    }

    @Test
    void ac_proc_50_joined_aggregate_order_keys_keep_option_diagnostics() {
        for (String order : new String[] {"absent", "name sideways"}) {
            Compilation compilation = model(SOURCE_JOIN + ENTITY_JOIN,
                    "@GroupBy Long id, @Aggregate(fn = AggregateFunction.FIRST_BY, entityJoin = \"manager\","
                            + " attribute = \"name\", orderBy = \"" + order + "\") String first", PROFILE);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("MQ3045:");
            assertThat(compilation).hadErrorCount(1);
        }
        Compilation association = model(SOURCE_JOIN + ENTITY_JOIN,
                "@GroupBy Long id, @Aggregate(fn = AggregateFunction.MAX, entityJoin = \"manager\","
                        + " attribute = \"peer\") Long total", PROFILE + " @ManyToOne Profile peer;");
        assertThat(association).failed();
        assertThat(association).hadErrorContaining("MQ3002:");
        assertThat(association).hadErrorCount(1);
    }

    private static final JavaFileObject NODE_STUB = source("shop.Node", """
            package shop;
            import jakarta.persistence.*;
            @Entity public class Node { @Id Long id; }
            """);
    private static final JavaFileObject PROFILE_STUB = source("shop.Profile", """
            package shop;
            import jakarta.persistence.*;
            @Entity public class Profile { @Id Long id; String name; }
            """);

    private static void rejected47(Compilation compilation, String detail) {
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorContaining("MQ3047:");
        assertThat(compilation).hadErrorContaining(detail);
    }

    @Test
    void ac_proc_51_unknown_entity_join_on_nested_join_is_mq3047() {
        JavaFileObject profileView = source("shop.ProfileView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = Profile.class)
                public record ProfileView(@PrimaryKey Long id, String name) {}
                """);
        Compilation compilation = compile(
                NODE_STUB, PROFILE_STUB, profileView,
                source("shop.Detail", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        import java.util.Optional;
                        @QueryModel(root = Node.class)
                        @JoinEntity(name = "manager", entity = Profile.class, on = @JoinEntity.On(column = "id"))
                        public record Detail(@PrimaryKey Long id,
                                @Join(entityJoin = "missing") Optional<ProfileView> profile) {}
                        """));
        rejected47(compilation, "unknown entity join 'missing'");
    }

    @Test
    void ac_proc_51_entity_join_on_nested_join_targeting_wrong_entity_is_mq3047() {
        JavaFileObject otherEntity = source("shop.Other", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class Other { @Id Long id; }
                """);
        JavaFileObject otherView = source("shop.OtherView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = Other.class)
                public record OtherView(@PrimaryKey Long id) {}
                """);
        Compilation compilation = compile(
                NODE_STUB, PROFILE_STUB, otherEntity, otherView,
                source("shop.Detail", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        import java.util.Optional;
                        @QueryModel(root = Node.class)
                        @JoinEntity(name = "manager", entity = Profile.class, on = @JoinEntity.On(column = "id"))
                        public record Detail(@PrimaryKey Long id,
                                @Join(entityJoin = "manager") Optional<OtherView> profile) {}
                        """));
        rejected47(compilation, "entity join 'manager' targets Profile, OtherView.root is Other");
    }

    @Test
    void ac_proc_51_attribute_treat_or_type_combined_with_entity_join_is_mq3047() {
        JavaFileObject profileView = source("shop.ProfileView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = Profile.class)
                public record ProfileView(@PrimaryKey Long id, String name) {}
                """);
        var cases = java.util.List.of(
                java.util.Map.entry(", attribute = \"name\"",
                        "Detail.profile: @Join attribute cannot be combined with entityJoin"),
                java.util.Map.entry(", treat = Profile.class",
                        "Detail.profile: @Join treat cannot be combined with entityJoin"),
                java.util.Map.entry(", type = JoinKind.LEFT",
                        "Detail.profile: @Join type cannot be combined with entityJoin; "
                                + "the join kind is the @JoinEntity's"),
                java.util.Map.entry(", type = JoinKind.INNER",
                        "Detail.profile: @Join type cannot be combined with entityJoin; "
                                + "the join kind is the @JoinEntity's"));
        for (var entry : cases) {
            Compilation compilation = compile(
                    NODE_STUB, PROFILE_STUB, profileView,
                    source("shop.Detail", ("""
                            package shop;
                            import com.rey.modelquery.annotations.*;
                            import java.util.Optional;
                            @QueryModel(root = Node.class)
                            @JoinEntity(name = "manager", entity = Profile.class, on = @JoinEntity.On(column = "id"))
                            public record Detail(@PrimaryKey Long id,
                                    @Join(entityJoin = "manager"%s) Optional<ProfileView> profile) {}
                            """).formatted(entry.getKey())));
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining("MQ3047: " + entry.getValue());
        }
    }

    @Test
    void ac_proc_51_a_nested_model_that_treats_the_joined_root_is_mq3047() {
        // The outer class would treat the entity join's own root, MQ1106 when it loads (D-379).
        String why = " treats the root of entity join 'manager', which is no association; join StaffProfile itself, "
                + "or declare the field on a model rooted at StaffProfile";
        nestedTreat("@Column(treat = StaffProfile.class) String grade", why.replaceFirst(" ", "grade "));
        nestedTreat("@Join(attribute = \"mentor\", treat = StaffProfile.class) Optional<MentorView> mentor",
                why.replaceFirst(" ", "mentor "));
        // A to-one below the join's root is an association, whose treat and downcast stay as they are, and the outer
        // class has none of a nested model's filter columns.
        for (String field : java.util.List.of("@Join Optional<StaffView> chief", "@Join Optional<ChiefView> chief")) {
            Compilation compilation = treating("", field);
            assertThat(compilation).succeededWithoutWarnings();
            loads(compilation);
        }
        Compilation filtered = treating("@FilterColumn(name = \"grade\", path = \"grade\", treat = StaffProfile.class)",
                "String name");
        assertThat(filtered).succeededWithoutWarnings();
        loads(filtered);
    }

    private static void nestedTreat(String field, String detail) {
        Compilation compilation = treating("", field);
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("MQ3047: Detail.profile: ProfileView." + detail);
    }

    /** A model joining a polymorphic {@code Profile} by entity join, whose nested model has {@code field}. */
    private static Compilation treating(String annotation, String field) {
        return compile(NODE_STUB,
                source("shop.Profile", """
                        package shop;
                        import jakarta.persistence.*;
                        @Entity @Inheritance public class Profile {
                            @Id Long id;
                            String name;
                            @ManyToOne Profile chief;
                        }
                        """),
                source("shop.StaffProfile", """
                        package shop;
                        import jakarta.persistence.*;
                        @Entity public class StaffProfile extends Profile { String grade; @ManyToOne Node mentor; }
                        """),
                source("shop.MentorView", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        @QueryModel(root = Node.class) public record MentorView(@PrimaryKey Long id) {}
                        """),
                source("shop.StaffView", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        @QueryModel(root = StaffProfile.class)
                        public record StaffView(@PrimaryKey Long id, String grade) {}
                        """),
                source("shop.ChiefView", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        @QueryModel(root = Profile.class)
                        public record ChiefView(@PrimaryKey Long id,
                                @Column(treat = StaffProfile.class) String grade) {}
                        """),
                source("shop.ProfileView", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        import java.util.Optional;
                        @QueryModel(root = Profile.class)
                        %s
                        public record ProfileView(@PrimaryKey Long id, %s) {}
                        """.formatted(annotation, field)),
                source("shop.Detail", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        import java.util.Optional;
                        @QueryModel(root = Node.class)
                        @JoinEntity(name = "manager", entity = Profile.class, on = @JoinEntity.On(column = "id"))
                        public record Detail(@PrimaryKey Long id,
                                @Join(entityJoin = "manager") Optional<ProfileView> profile) {}
                        """));
    }

    /** Runs the generated class's initializer, where a definition the core refuses would fail. */
    private static void loads(Compilation compilation) {
        try {
            Class.forName("shop.QDetail", true, ProcessorHarness.classes(compilation));
        } catch (ClassNotFoundException missing) {
            throw new AssertionError(missing);
        }
    }

    @Test
    void ac_proc_51_non_query_model_nested_field_with_entity_join_is_rejected_cleanly() {
        Compilation compilation = compile(
                NODE_STUB, PROFILE_STUB,
                source("shop.Detail", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        import java.util.Optional;
                        @QueryModel(root = Node.class)
                        @JoinEntity(name = "manager", entity = Profile.class, on = @JoinEntity.On(column = "id"))
                        public record Detail(@PrimaryKey Long id,
                                @Join(entityJoin = "manager") Optional<String> profile) {}
                        """));
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorContaining("MQ3005:");
    }

    @Test
    void ac_proc_51_nested_inner_join_below_left_entity_join_is_mq3047() {
        JavaFileObject nestedTarget = source("shop.NestedTarget", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class NestedTarget { @Id Long id; }
                """);
        JavaFileObject nestedTargetView = source("shop.NestedTargetView", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = NestedTarget.class)
                public record NestedTargetView(@PrimaryKey Long id) {}
                """);
        JavaFileObject profileWithInner = source("shop.ProfileWithInner", """
                package shop;
                import com.rey.modelquery.annotations.*;
                import java.util.Optional;
                @QueryModel(root = Profile.class)
                public record ProfileWithInner(@PrimaryKey Long id,
                        @Join(type = JoinKind.INNER) Optional<NestedTargetView> target) {}
                """);
        Compilation compilation = compile(
                NODE_STUB,
                source("shop.Profile", """
                        package shop;
                        import jakarta.persistence.*;
                        @Entity public class Profile { @Id Long id; @ManyToOne NestedTarget target; }
                        """),
                nestedTarget, nestedTargetView, profileWithInner,
                source("shop.Detail", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        import java.util.Optional;
                        @QueryModel(root = Node.class)
                        @JoinEntity(name = "manager", entity = Profile.class, type = JoinKind.LEFT,
                                on = @JoinEntity.On(column = "id"))
                        public record Detail(@PrimaryKey Long id,
                                @Join(entityJoin = "manager") Optional<ProfileWithInner> profile) {}
                        """));
        rejected47(compilation, "nested @Join with type = INNER below a LEFT entity join is forbidden");
    }

    @Test
    void ac_proc_52_keyed_and_through_children_accept_nested_entity_join() {
        assertThat(nestedEntityChild("through = \"children\"")).succeededWithoutWarnings();
        assertThat(nestedEntityChild("foreignKey = \"id\"")).succeededWithoutWarnings();
    }

    @Test
    void ac_proc_52_correlated_children_accept_nested_entity_joins() {
        assertThat(nestedEntityChild("correlated = true")).succeededWithoutWarnings();
    }

    @Test
    void ac_proc_52_correlated_children_accept_direct_entity_joins() {
        assertThat(entityChild("correlated = true", "NestedWithEntityJoin"))
                .succeededWithoutWarnings();
    }

    private static Compilation nestedEntityChild(String child) {
        return entityChild(child, "ChildRow");
    }

    private static Compilation entityChild(String child, String childType) {
        JavaFileObject parentEntity = source("shop.ParentEntity", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class ParentEntity {
                    @Id Long id;
                    @OneToMany java.util.List<ChildEntity> children;
                }
                """);
        JavaFileObject childEntity = source("shop.ChildEntity", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class ChildEntity { @Id Long id; @ManyToOne Node node; }
                """);
        JavaFileObject nestedWithEntityJoin = source("shop.NestedWithEntityJoin", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = Node.class)
                @JoinEntity(name = "manager", entity = Profile.class, on = @JoinEntity.On(column = "id"))
                public record NestedWithEntityJoin(@PrimaryKey Long id) {}
                """);
        JavaFileObject childRow = source("shop.ChildRow", """
                package shop;
                import com.rey.modelquery.annotations.*;
                import java.util.Optional;
                @QueryModel(root = ChildEntity.class)
                public record ChildRow(@PrimaryKey Long id,
                        @Join Optional<NestedWithEntityJoin> node) {}
                """);
        return compile(
                parentEntity, childEntity, NODE_STUB, PROFILE_STUB,
                nestedWithEntityJoin, childRow,
                source("shop.Parent", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        import java.util.List;
                        @QueryModel(root = ParentEntity.class)
                        public record Parent(@PrimaryKey Long id,
                                @Child(%s) List<%s> children) {}
                        """.formatted(child, childType)));
    }

    @Test
    void ac_proc_52_child_cannot_have_nested_join_with_source_join() {
        JavaFileObject parentEntity = source("shop.ParentEntity", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class ParentEntity {
                    @Id Long id;
                    @OneToMany java.util.List<ChildEntity> children;
                }
                """);
        JavaFileObject childEntity = source("shop.ChildEntity", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class ChildEntity { @Id Long id; @ManyToOne Node node; }
                """);
        JavaFileObject edgeEntity = source("shop.Edge", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class Edge { @Id Long id; Long nodeId; }
                """);
        JavaFileObject sourceModel = source("shop.ManagerEdge", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @SourceModel(root = Edge.class)
                public record ManagerEdge(@PrimaryKey Long id, Long nodeId) {}
                """);
        JavaFileObject nestedWithSourceJoin = source("shop.NestedWithSourceJoin", """
                package shop;
                import com.rey.modelquery.annotations.*;
                @QueryModel(root = Node.class)
                @JoinSource(name = "edge", source = ManagerEdge.class,
                        on = @JoinSource.On(column = "id", key = "id"))
                public record NestedWithSourceJoin(@PrimaryKey Long id) {}
                """);
        JavaFileObject childRow = source("shop.ChildRow", """
                package shop;
                import com.rey.modelquery.annotations.*;
                import java.util.Optional;
                @QueryModel(root = ChildEntity.class)
                public record ChildRow(@PrimaryKey Long id,
                        @Join Optional<NestedWithSourceJoin> node) {}
                """);
        Compilation compilation = compile(
                parentEntity, childEntity, edgeEntity, sourceModel, NODE_STUB,
                nestedWithSourceJoin, childRow,
                source("shop.SourceRow", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        @QueryModel(root = ManagerEdge.class)
                        public record SourceRow(@PrimaryKey Long id) {}
                        """),
                source("shop.Parent", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        import java.util.List;
                        @QueryModel(root = ParentEntity.class)
                        public record Parent(@PrimaryKey Long id,
                                @Child(foreignKey = "id") List<ChildRow> children,
                                @Child(through = "children") List<ChildRow> linked,
                                @Child(correlated = true) List<NestedWithSourceJoin> direct,
                                @Child(correlated = true) List<SourceRow> rooted,
                                @Child(correlated = true) List<ChildRow> correlated) {}
                        """));
        assertThat(compilation).failed();
        String join = ": NestedWithSourceJoin joins 'edge', a @SourceModel; a ";
        String reason = " has no source to pass it";
        assertThat(compilation).hadErrorContaining("MQ3039: Parent.children" + join + "keyed child" + reason);
        assertThat(compilation).hadErrorContaining("MQ3039: Parent.linked" + join + "through child" + reason);
        assertThat(compilation).hadErrorContaining("MQ3039: Parent.correlated" + join + "correlated child" + reason);
        assertThat(compilation).hadErrorContaining("MQ3039: Parent.direct" + join + "correlated child" + reason);
        assertThat(compilation).hadErrorContaining("MQ3039: Parent.rooted: SourceRow.root is "
                + "ManagerEdge, a @SourceModel; a correlated child" + reason);
    }

    @Test
    void ac_proc_52_child_with_cyclic_nested_joins_does_not_hang() {
        JavaFileObject parentEntity = source("shop.ParentEntity", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class ParentEntity { @Id Long id; }
                """);
        JavaFileObject childEntity = source("shop.ChildEntity", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class ChildEntity { @Id Long id; @ManyToOne Node node; }
                """);
        JavaFileObject nodeEntity = source("shop.Node", """
                package shop;
                import jakarta.persistence.*;
                @Entity public class Node { @Id Long id; @ManyToOne Node next; }
                """);
        JavaFileObject cyclicNode = source("shop.CyclicNode", """
                package shop;
                import com.rey.modelquery.annotations.*;
                import java.util.Optional;
                @QueryModel(root = Node.class)
                public record CyclicNode(@PrimaryKey Long id,
                        @Join Optional<CyclicNode> next) {}
                """);
        JavaFileObject childRow = source("shop.ChildRow", """
                package shop;
                import com.rey.modelquery.annotations.*;
                import java.util.Optional;
                @QueryModel(root = ChildEntity.class)
                public record ChildRow(@PrimaryKey Long id,
                        @Join Optional<CyclicNode> node) {}
                """);
        Compilation compilation = compile(
                parentEntity, childEntity, nodeEntity,
                cyclicNode, childRow,
                source("shop.Parent", """
                        package shop;
                        import com.rey.modelquery.annotations.*;
                        import java.util.List;
                        @QueryModel(root = ParentEntity.class)
                        public record Parent(@PrimaryKey Long id,
                                @Child(foreignKey = "id") List<ChildRow> children) {}
                        """));
        assertThat(compilation).failed();
        assertThat(compilation).hadErrorContaining("MQ3007:");
    }

    private static final String CHAIN_PROFILE = """
            @Id Long id; String name; Long bossId; @ManyToOne Node home; @OneToMany java.util.List<Node> nodes;""";
    private static final String MANAGER = """
            @JoinEntity(name = "manager", entity = Profile.class, on = @JoinEntity.On(column = "id"))
            """;
    private static final String CHAIN_FIELDS = FIELDS
            + ", @Column(entityJoin = \"manager\", attribute = \"bossId\") Long bossId"
            + ", @Column(entityJoin = \"boss\", attribute = \"name\") String bossName";

    private static String boss(String kind, String column) {
        return "@JoinEntity(name = \"boss\", entity = Profile.class, type = JoinKind." + kind
                + ", on = @JoinEntity.On(column = \"" + column + "\"))\n";
    }

    private static Compilation chain(String joins, String fields, String filters) {
        return model(joins, fields, CHAIN_PROFILE, "Long managerId", "Long managerId", filters, "@QueryModel");
    }

    @Test
    void ac_proc_60_an_anchor_on_an_earlier_entity_join_and_its_to_one_path_generates_in_declaration_order() {
        Compilation compilation = chain(MANAGER + boss("LEFT", "bossId")
                + "@JoinEntity(name = \"home\", entity = Profile.class, type = JoinKind.LEFT, "
                + "on = @JoinEntity.On(column = \"HOME_ID\"))\n", CHAIN_FIELDS,
                "@FilterColumn(name = \"HOME_ID\", path = \"home.id\", entityJoin = \"manager\")\n");
        assertThat(compilation).succeededWithoutWarnings();
        String generated = generatedFlat(compilation, "shop.QDetail");
        org.assertj.core.api.Assertions.assertThat(generated)
                .contains("BOSS = EntityJoin.of(\"boss\", Profile.class, JoinKind.LEFT, "
                        + "List.of(EntityJoin.on(BOSS_ID, \"id\")))")
                .contains("HOME = EntityJoin.of(\"home\", Profile.class, JoinKind.LEFT, "
                        + "List.of(EntityJoin.on(HOME_ID, \"id\")))")
                .contains(".joinEntity(MANAGER).joinEntity(BOSS).joinEntity(HOME)");
        // Each join's columns come after it and before the join anchored on them, so the class initialises.
        for (String column : java.util.List.of(" BOSS_ID =", " HOME_ID =")) {
            org.assertj.core.api.Assertions.assertThat(java.util.List.of(generated.indexOf(" MANAGER ="),
                    generated.indexOf(column), generated.indexOf(" BOSS ="), generated.indexOf(" BOSS_NAME ="),
                    generated.indexOf(" HOME ="))).doesNotContain(-1).isSortedAccordingTo(Integer::compare);
        }
    }

    @Test
    void ac_proc_60_an_inner_join_on_an_inner_join_generates() {
        assertThat(chain(MANAGER.replace("Profile.class,", "Profile.class, type = JoinKind.INNER,")
                + boss("INNER", "bossId"), CHAIN_FIELDS, "")).succeededWithoutWarnings();
    }

    @Test
    void ac_proc_60_an_anchor_on_a_later_entity_join_is_mq3046() {
        rejected(chain(boss("LEFT", "bossId") + MANAGER, CHAIN_FIELDS, ""),
                "Detail entity join 'boss': column 'bossId' reads the entity join 'manager', declared after it; "
                        + "declare 'manager' first, as entity joins are created in declaration order");
    }

    @Test
    void ac_proc_60_an_anchor_on_its_own_join_is_mq3046() {
        rejected(chain(MANAGER + boss("LEFT", "bossName"), CHAIN_FIELDS, ""),
                "column 'bossName' reads the entity join 'boss', its own root");
    }

    @Test
    void ac_proc_60_an_inner_join_on_a_left_join_is_mq3046() {
        rejected(chain(MANAGER + boss("INNER", "bossId"), CHAIN_FIELDS, ""),
                "column 'bossId' reads the entity join 'manager', which is LEFT: this INNER join would drop every "
                        + "row 'manager' misses; declare 'boss' LEFT, or 'manager' INNER");
    }

    @Test
    void ac_proc_60_a_source_anchored_joins_when_on_an_entity_join_is_mq3046() {
        Compilation compilation = chain(SOURCE_JOIN + MANAGER + """
                @JoinEntity(name = "boss", source = "edge", entity = Profile.class,
                        on = @JoinEntity.On(field = "managerId"),
                        when = @JoinEntity.When(column = "bossId", value = "7"))
                """, FIELDS + ", @Column(entityJoin = \"manager\", attribute = \"bossId\") Long bossId", "");
        rejected(compilation, "when column 'bossId' reads the entity join 'manager'; a source-anchored join's term "
                + "reads the root or a to-one path from it, not another join");
        org.assertj.core.api.Assertions.assertThat(errors(compilation)).hasSize(1);
    }

    @Test
    void ac_proc_60_an_anchor_on_a_join_whose_entity_failed_reports_only_that_join() {
        Compilation compilation = chain(MANAGER.replace("Profile.class", "String.class") + boss("LEFT", "bossId")
                + "@JoinEntity(name = \"home\", entity = Profile.class, type = JoinKind.LEFT, "
                + "on = @JoinEntity.On(column = \"HOME_ID\"))\n", CHAIN_FIELDS,
                "@FilterColumn(name = \"HOME_ID\", path = \"home.id\", entityJoin = \"manager\")\n");
        rejected(compilation, "Detail entity join 'manager': entity must name a JPA @Entity");
        // The anchors over 'manager', a model column and a filter column, are not also reported as unknown joins.
        org.assertj.core.api.Assertions.assertThat(errors(compilation)).hasSize(1);
    }

    @Test
    void ac_proc_60_an_anchor_through_a_to_many_path_below_an_entity_join_is_mq3046() {
        rejected(chain(MANAGER + boss("LEFT", "nodeId"), FIELDS,
                "@FilterColumn(name = \"nodeId\", path = \"nodes.id\", entityJoin = \"manager\")\n"),
                "traverses the to-many attribute 'nodes'");
    }
}
