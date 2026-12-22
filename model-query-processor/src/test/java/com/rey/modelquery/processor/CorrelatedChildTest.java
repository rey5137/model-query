package com.rey.modelquery.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.rey.modelquery.processor.ProcessorHarness.classes;
import static com.rey.modelquery.processor.ProcessorHarness.compile;
import static com.rey.modelquery.processor.ProcessorHarness.errors;
import static com.rey.modelquery.processor.ProcessorHarness.generated;
import static com.rey.modelquery.processor.ProcessorHarness.source;
import static org.assertj.core.api.Assertions.assertThat;

import com.google.testing.compile.Compilation;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.FieldIndex;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.Test;

/** The {@code CorrelatedChildField} of a {@code @Child(correlated = true)} and its {@code MQ3409} checks (R-FCH-25). */
class CorrelatedChildTest {

    private static final String IMPORTS = """
            package models;

            import com.rey.modelquery.annotations.Aggregate;
            import com.rey.modelquery.annotations.AggregateFunction;
            import com.rey.modelquery.annotations.Child;
            import com.rey.modelquery.annotations.GroupBy;
            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.QueryModel;
            import com.rey.modelquery.annotations.SourceModel;
            import com.rey.modelquery.processor.fixture.ItemEntity;
            import com.rey.modelquery.processor.fixture.OrderEntity;
            import com.rey.modelquery.processor.fixture.OrderLineEntity;
            import com.rey.modelquery.processor.fixture.StockEntity;
            import java.util.List;
            import java.util.Optional;
            import java.util.Set;

            """;

    /** An entity whose {@code @Id} is its to-one order: a derived id, which has no raw value to bind. */
    private static final String DERIVED_ENTITY = """
            @jakarta.persistence.Entity
            public class DerivedEntity {
                @jakarta.persistence.Id @jakarta.persistence.ManyToOne OrderEntity order;
                Long serial;
            }
            """;

    /** {@code ItemRef} over the fixture's items, then each type of {@code models} in package {@code models}. */
    private static Compilation compileModels(String... models) {
        var sources = new ArrayList<JavaFileObject>(List.of(source("models.ItemRef", IMPORTS
                + "@QueryModel(root = ItemEntity.class)\npublic record ItemRef(@PrimaryKey Long id) {}\n")));
        for (String model : models) {
            Matcher name = Pattern.compile("(?:record|class) (\\w+)").matcher(model);
            assertThat(name.find()).isTrue();
            sources.add(source("models." + name.group(1), IMPORTS + model));
        }
        return compile(sources.toArray(JavaFileObject[]::new));
    }

    /** The errors of {@code models}, which must fail to compile. */
    private static List<String> errorsOf(String... models) {
        Compilation compilation = compileModels(models);
        assertThat(compilation).failed();
        return errors(compilation);
    }

    @Test
    void ac_proc_70_a_correlated_child_is_a_correlated_child_field_keyed_on_the_parent_id() throws Exception {
        Compilation compilation = compileModels("""
                @QueryModel(root = OrderEntity.class)
                public record SaleCard(
                        @PrimaryKey Long id,
                        String status,
                        @Child(correlated = true) List<ItemRef> promotions,
                        @Child(correlated = true) Optional<ItemRef> best) {}
                """);

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(generated(compilation, "models.QSaleCard"))
                .contains("public static final CorrelatedChildField<SaleCard, ItemRef> PROMOTIONS",
                        "public static final CorrelatedChildField<SaleCard, ItemRef> BEST",
                        "return QItemRef.query();", "List.copyOf(children)",
                        "children.isEmpty() ? Optional.empty() : Optional.of(children.get(0))");
        Class<?> generated = classes(compilation).loadClass("models.QSaleCard");
        var promotions = (CorrelatedChildField<?, ?>) generated.getField("PROMOTIONS").get(null);
        var best = (CorrelatedChildField<?, ?>) generated.getField("BEST").get(null);
        assertThat(promotions.name()).isEqualTo("promotions");
        assertThat(promotions.isToMany()).isTrue();
        assertThat(best.isToMany()).isFalse();
        // The key is the root's @Id, inherited from a mapped superclass, whether or not a model field reads it.
        ColumnField<?, ?, ?> key = promotions.key();
        assertThat(key.path()).isEqualTo("id");
        assertThat(key.type()).isEqualTo(Long.class);
        assertThat(promotions.query()).isNotNull();
        // Correlated fields stay out of the keyed child index: a ChildField lookup by name finds neither.
        var index = (FieldIndex<?>) generated.getMethod("fields").invoke(null);
        assertThat(index.child("promotions")).isEmpty();
        assertThat(index.child("best")).isEmpty();
        assertThat(index.correlatedChild("promotions").orElseThrow()).isSameAs(promotions);
        assertThat(index.correlatedChild("best").orElseThrow()).isSameAs(generated.getField("BEST").get(null));
        assertThat(index.nestedIndex("best")).isPresent();
        var narrowed = index.only(List.of("best"));
        assertThat(narrowed.correlatedChild("best").orElseThrow()).isSameAs(generated.getField("BEST").get(null));
        assertThat(narrowed.nestedIndex("best")).isPresent();
        assertThat(index.names()).doesNotContain("promotions", "best");
        assertThat(index.only(List.of("id")).correlatedChild("best")).isEmpty();
    }

    @Test
    void ac_proc_70_with_fills_a_list_or_an_optional_correlated_child() throws Exception {
        Compilation compilation = compileModels("""
                @QueryModel(root = OrderEntity.class)
                public record SaleCard(
                        @PrimaryKey Long id,
                        @Child(correlated = true) List<ItemRef> promotions,
                        @Child(correlated = true) Optional<ItemRef> best) {}
                """);
        assertThat(compilation).succeededWithoutWarnings();
        ClassLoader loader = classes(compilation);
        Class<?> generated = loader.loadClass("models.QSaleCard");
        Class<?> card = loader.loadClass("models.SaleCard");
        Class<?> item = loader.loadClass("models.ItemRef");
        Object parent = card.getConstructors()[0].newInstance(1L, List.of(), Optional.empty());
        Object child = item.getConstructors()[0].newInstance(7L);

        @SuppressWarnings("unchecked")
        var promotions = (CorrelatedChildField<Object, Object>) generated.getField("PROMOTIONS").get(null);
        @SuppressWarnings("unchecked")
        var best = (CorrelatedChildField<Object, Object>) generated.getField("BEST").get(null);
        Object filled = best.with(promotions.with(parent, List.of(child)), List.of(child));

        assertThat(card.getMethod("promotions").invoke(filled)).isEqualTo(List.of(child));
        assertThat(card.getMethod("best").invoke(filled)).isEqualTo(Optional.of(child));
        assertThat(card.getMethod("best").invoke(best.with(parent, List.of()))).isEqualTo(Optional.empty());
    }

    @Test
    void ac_proc_70_mq3409_refuses_key_foreign_key_or_through_beside_correlated() {
        assertThat(errorsOf("""
                @QueryModel(root = OrderEntity.class)
                public record SaleCard(
                        @PrimaryKey Long id,
                        @Child(correlated = true, key = "id") List<ItemRef> keyed,
                        @Child(correlated = true, foreignKey = "id") List<ItemRef> foreign,
                        @Child(correlated = true, through = "items") List<ItemRef> through) {}
                """)).containsExactly(
                "MQ3409: SaleCard.keyed: @Child(correlated = true) takes no key, foreignKey or through; the fetch "
                        + "plan's correlation matches the children",
                "MQ3409: SaleCard.foreign: @Child(correlated = true) takes no key, foreignKey or through; the fetch "
                        + "plan's correlation matches the children",
                "MQ3409: SaleCard.through: @Child(correlated = true) takes no key, foreignKey or through; the fetch "
                        + "plan's correlation matches the children");
    }

    @Test
    void ac_proc_70_mq3409_refuses_a_child_model_without_a_primary_key() {
        assertThat(errorsOf("""
                @QueryModel(root = ItemEntity.class)
                public record Unkeyed(Long id) {}
                """, """
                @QueryModel(root = OrderEntity.class)
                public record SaleCard(@PrimaryKey Long id, @Child(correlated = true) List<Unkeyed> items) {}
                """)).contains("MQ3409: SaleCard.items: Unkeyed has no @PrimaryKey, which a correlated child's rows "
                + "are deduplicated and ordered by");
    }

    @Test
    void ac_proc_70_mq3409_refuses_a_grouped_child_model() {
        assertThat(errorsOf("""
                @QueryModel(root = ItemEntity.class)
                public record Grouped(@PrimaryKey @GroupBy Long id, @Aggregate(fn = AggregateFunction.COUNT) Long n) {}
                """, """
                @QueryModel(root = OrderEntity.class)
                public record SaleCard(@PrimaryKey Long id, @Child(correlated = true) List<Grouped> items) {}
                """)).containsExactly("MQ3409: SaleCard.items: Grouped is grouped, and a correlated child can't be: "
                + "its rows are deduplicated per parent");
    }

    @Test
    void ac_proc_70_mq3409_refuses_a_parent_rooted_at_a_source() {
        assertThat(errorsOf("""
                @SourceModel(root = OrderEntity.class)
                public record SaleRows(@PrimaryKey Long id) {}
                """, """
                @QueryModel(root = SaleRows.class)
                public record SaleCard(@PrimaryKey Long id, @Child(correlated = true) List<ItemRef> items) {}
                """)).containsExactly("MQ3409: SaleCard.items: SaleCard is rooted at SaleRows, a @SourceModel; a "
                + "correlated child needs the parent's entity root to correlate on");
    }

    @Test
    void ac_proc_70_mq3409_refuses_a_parent_with_a_composite_id() {
        assertThat(errorsOf("""
                @QueryModel(root = StockEntity.class)
                public record StockCard(@PrimaryKey Long warehouseId, @PrimaryKey Long productId,
                        @Child(correlated = true) List<ItemRef> items) {}
                """)).containsExactly("MQ3409: StockCard.items: StockEntity has the composite id 'productId', "
                + "'warehouseId', and a correlated child needs the parent's single @Id");
    }

    @Test
    void ac_proc_70_mq3409_refuses_a_parent_with_an_embedded_id() {
        assertThat(errorsOf("""
                @QueryModel(root = OrderLineEntity.class)
                public record LineCard(@PrimaryKey Integer quantity,
                        @Child(correlated = true) List<ItemRef> items) {}
                """)).contains("MQ3409: LineCard.items: OrderLineEntity has the composite id 'id', and a correlated "
                + "child needs the parent's single @Id");
    }

    @Test
    void ac_proc_70_mq3409_refuses_a_parent_with_a_derived_id() {
        assertThat(errorsOf(DERIVED_ENTITY, """
                @QueryModel(root = DerivedEntity.class)
                public record DerivedCard(@PrimaryKey Long serial, @Child(correlated = true) List<ItemRef> items) {}
                """)).containsExactly("MQ3409: DerivedCard.items: DerivedEntity's @Id 'order' is not a basic attribute"
                + " (a derived id is an association), and a correlated child needs one it can read raw");
    }

    @Test
    void ac_proc_70_mq3026_refuses_an_unbound_correlated_child_of_a_bound_model() {
        assertThat(errorsOf("""
                public record Plain(@PrimaryKey Long id) {}
                """, """
                public record SaleCard(@PrimaryKey Long id, @Child(correlated = true) List<Plain> items) {}
                """, """
                @com.rey.modelquery.annotations.BindQueryModel(model = SaleCard.class, root = OrderEntity.class)
                final class Models {}
                """)).containsExactly("MQ3026: SaleCard.items: Plain is neither annotated @QueryModel nor bound by "
                + "@BindQueryModel in this compilation; bind it with @BindQueryModel, as models.Models binds SaleCard");
    }

    @Test
    void ac_proc_70_mq3401_refuses_a_correlated_child_that_is_no_list_or_optional_of_a_model() {
        assertThat(errorsOf("""
                @QueryModel(root = OrderEntity.class)
                public record SaleCard(@PrimaryKey Long id, @Child(correlated = true) Set<ItemRef> set,
                        @Child(correlated = true) List<String> names) {}
                """)).containsExactly(
                "MQ3401: SaleCard.set: @Child(correlated = true) needs a List or Optional of a model annotated "
                        + "@QueryModel or bound by @BindQueryModel in this compilation, found Set<ItemRef>",
                "MQ3401: SaleCard.names: @Child(correlated = true) needs a List or Optional of a model annotated "
                        + "@QueryModel or bound by @BindQueryModel in this compilation, found List<String>");
    }
}
