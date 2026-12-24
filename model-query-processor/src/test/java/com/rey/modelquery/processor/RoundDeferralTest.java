package com.rey.modelquery.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;
import static com.rey.modelquery.processor.ProcessorHarness.errors;
import static com.rey.modelquery.processor.ProcessorHarness.generated;
import static com.rey.modelquery.processor.ProcessorHarness.source;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.google.testing.compile.Compilation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.Test;

/**
 * A model whose {@code root} another processor generates is deferred to a later round, annotated or bound (D-107,
 * R-DIAG-03, R-PROC-30).
 */
class RoundDeferralTest {

    private static final String NEVER_GENERATED =
            "does not name a class, and no annotation processor generated one";

    /** The entity the test processor generates in the first round, which the models are rooted at. */
    private static final String SHIPMENT = """
            package gen;

            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;

            @Entity
            public class ShipmentEntity {
                @Id
                private Long id;
                private String carrier;
            }
            """;

    private static final JavaFileObject SHIPMENT_VIEW = source("models.ShipmentView", """
            package models;

            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.QueryModel;
            import gen.ShipmentEntity;

            @QueryModel(root = ShipmentEntity.class)
            public record ShipmentView(@PrimaryKey Long id, String carrier) {}
            """);

    /** An entity of the sources whose association targets the generated entity. */
    private static final JavaFileObject PARCEL = source("models.ParcelEntity", """
            package models;

            import gen.ShipmentEntity;
            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import jakarta.persistence.ManyToOne;

            @Entity
            public class ParcelEntity {
                @Id
                private Long id;
                @ManyToOne
                private ShipmentEntity shipment;
            }
            """);

    /** A model with a resolvable root, which nests a model rooted at the generated entity. */
    private static final JavaFileObject PARCEL_VIEW = source("models.ParcelView", """
            package models;

            import com.rey.modelquery.annotations.Join;
            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.QueryModel;
            import java.util.Optional;

            @QueryModel(root = ParcelEntity.class)
            public record ParcelView(@PrimaryKey Long id, @Join Optional<ShipmentView> shipment) {}
            """);

    /** {@link #SHIPMENT_VIEW} as a model module writes it, bound in {@link #BINDINGS} (R-PROC-30). */
    private static final JavaFileObject BOUND_SHIPMENT_VIEW = source("models.ShipmentView", """
            package models;

            import com.rey.modelquery.annotations.PrimaryKey;

            public record ShipmentView(@PrimaryKey Long id, String carrier) {}
            """);

    /** {@link #PARCEL_VIEW} as a model module writes it, nesting the bound {@link #BOUND_SHIPMENT_VIEW}. */
    private static final JavaFileObject BOUND_PARCEL_VIEW = source("models.ParcelView", """
            package models;

            import com.rey.modelquery.annotations.Join;
            import com.rey.modelquery.annotations.PrimaryKey;
            import java.util.Optional;

            public record ParcelView(@PrimaryKey Long id, @Join Optional<ShipmentView> shipment) {}
            """);

    /** Binds both models, one rooted at the generated entity, the other nesting it (R-PROC-31). */
    private static final JavaFileObject BINDINGS = source("persistence.Models", """
            package persistence;

            import com.rey.modelquery.annotations.BindQueryModel;
            import gen.ShipmentEntity;
            import models.ParcelEntity;
            import models.ParcelView;
            import models.ShipmentView;

            @BindQueryModel(model = ShipmentView.class, root = ShipmentEntity.class)
            @BindQueryModel(model = ParcelView.class, root = ParcelEntity.class)
            final class Models {}
            """);

    /** Generates {@code gen.ShipmentEntity} in the first round, as an entity-generating processor would. */
    private static final class ShipmentGenerator extends AbstractProcessor {

        private boolean generated;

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
                try (Writer out = processingEnv.getFiler().createSourceFile("gen.ShipmentEntity").openWriter()) {
                    out.write(SHIPMENT);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            return false;
        }
    }

    /** A binding of {@link #BOUND_SHIPMENT_VIEW} that a processor generates, so it is read in a later round. */
    private static final String LATER_BINDING = """
            package persistence;

            import com.rey.modelquery.annotations.BindQueryModel;
            import models.CarrierEntity;
            import models.ShipmentView;

            @BindQueryModel(model = ShipmentView.class, root = CarrierEntity.class)
            final class Models {}
            """;

    /** Generates one source in the first round. */
    private static final class SourceGenerator extends AbstractProcessor {

        private final String name;
        private final String text;
        private boolean generated;

        SourceGenerator(String name, String text) {
            this.name = name;
            this.text = text;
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
                try (Writer out = processingEnv.getFiler().createSourceFile(name).openWriter()) {
                    out.write(text);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            return false;
        }
    }

    @Test
    void ac_diag_06_a_model_rooted_at_a_type_another_processor_generates_is_generated_in_a_later_round() {
        // The model-query processor runs first, so its first round sees the root before it exists.
        Compilation compilation = javac()
                .withProcessors(new ModelQueryProcessor(), new ShipmentGenerator())
                .compile(SHIPMENT_VIEW, PARCEL, PARCEL_VIEW);

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(compilation.generatedSourceFile("models.QShipmentView")).isPresent();
        // A model whose own root resolves waits for the model it nests, rather than failing its @Join (MQ3005).
        assertThat(compilation.generatedSourceFile("models.QParcelView")).isPresent();
    }

    @Test
    void ac_diag_07_a_model_whose_root_is_never_generated_reports_mq3017_and_produces_no_qmodel() {
        var processor = new ProcessorHarness.Recording();

        Compilation compilation = processor.compile(SHIPMENT_VIEW, PARCEL, PARCEL_VIEW);

        assertThat(compilation).failed();
        // Beside javac's own errors for the missing class, which name it.
        assertThat(errors(compilation)).contains(
                "MQ3017: ShipmentView: root does not name a class, and no annotation processor generated one",
                "MQ3017: ParcelView: nests ShipmentView, whose root does not name a class, and no annotation "
                        + "processor generated one");
        assertThat(processor.messages())
                .extracting(
                        ProcessorHarness.Recording.Message::kind,
                        message -> message.text().substring(0, 6),
                        message -> message.element().getKind(),
                        message -> message.element().toString())
                .containsExactlyInAnyOrder(
                        tuple(Diagnostic.Kind.ERROR, DiagnosticCode.MQ3017.code(), ElementKind.RECORD,
                                "models.ShipmentView"),
                        tuple(Diagnostic.Kind.ERROR, DiagnosticCode.MQ3017.code(), ElementKind.RECORD,
                                "models.ParcelView"));
        assertThat(processor.originating()).isEmpty();
    }

    @Test
    void ac_proc_26_a_bound_model_rooted_at_a_generated_type_and_one_nesting_it_are_generated_in_a_later_round() {
        Compilation compilation = javac()
                .withProcessors(new ModelQueryProcessor(), new ShipmentGenerator())
                .compile(BOUND_SHIPMENT_VIEW, PARCEL, BOUND_PARCEL_VIEW, BINDINGS);

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(compilation.generatedSourceFile("persistence.QShipmentView")).isPresent();
        assertThat(compilation.generatedSourceFile("persistence.QParcelView")).isPresent();
    }

    @Test
    void ac_proc_26_a_bound_model_whose_root_is_never_generated_reports_mq3017_on_its_binding() {
        var processor = new ProcessorHarness.Recording();

        Compilation compilation = processor.compile(BOUND_SHIPMENT_VIEW, PARCEL, BOUND_PARCEL_VIEW, BINDINGS);

        assertThat(compilation).failed();
        assertThat(errors(compilation)).contains(
                "MQ3017: ShipmentView: root does not name a class, and no annotation processor generated one",
                "MQ3017: ParcelView: nests ShipmentView, whose root does not name a class, and no annotation "
                        + "processor generated one");
        assertThat(processor.messages())
                .extracting(
                        ProcessorHarness.Recording.Message::kind,
                        message -> message.text().substring(0, 6),
                        message -> message.element().toString())
                .containsExactly(
                        tuple(Diagnostic.Kind.ERROR, DiagnosticCode.MQ3017.code(), "persistence.Models"),
                        tuple(Diagnostic.Kind.ERROR, DiagnosticCode.MQ3017.code(), "persistence.Models"));
        assertThat(processor.originating()).isEmpty();
    }

    @Test
    void ac_proc_26_a_deferred_binding_generating_the_qmodel_name_an_earlier_round_generated_is_mq3023() {
        JavaFileObject sameName = source("other.ShipmentView", """
                package other;

                import com.rey.modelquery.annotations.PrimaryKey;

                public record ShipmentView(@PrimaryKey Long id) {}
                """);
        JavaFileObject sameNameBinding = source("persistence.OtherModels", """
                package persistence;

                import com.rey.modelquery.annotations.BindQueryModel;
                import models.ParcelEntity;

                @BindQueryModel(model = other.ShipmentView.class, root = ParcelEntity.class)
                final class OtherModels {}
                """);

        var processor = new ProcessorHarness.Recording();

        Compilation compilation = javac()
                .withProcessors(processor, new ShipmentGenerator())
                .compile(BOUND_SHIPMENT_VIEW, PARCEL, BOUND_PARCEL_VIEW, BINDINGS, sameName, sameNameBinding);

        // The first round generates other.ShipmentView's QModel; the deferred binding finds the name taken (D-142).
        assertThat(errors(compilation)).containsExactly("MQ3023: ShipmentView: @BindQueryModel on persistence.Models "
                + "and @BindQueryModel of other.ShipmentView on persistence.OtherModels each generate "
                + "persistence.QShipmentView; give one another prefix or package");
        assertThat(processor.originating().get("persistence.QShipmentView")).singleElement()
                .hasToString("persistence.OtherModels");
    }

    @Test
    void ac_gen_60_an_annotated_name_a_later_round_or_a_deferred_model_takes_again_is_mq3023_on_the_later() {
        JavaFileObject first = source("models.Orders", """
                package models;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.QueryModel;

                public class Orders {
                    @QueryModel(root = ParcelEntity.class)
                    public record Summary(@PrimaryKey Long id) {}
                }
                """);
        // Deferred: its root is generated in the first round.
        JavaFileObject deferred = source("models.Shipments", """
                package models;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.QueryModel;

                public class Shipments {
                    @QueryModel(root = gen.ShipmentEntity.class)
                    public record Summary(@PrimaryKey Long id) {}
                }
                """);
        String later = """
                package models;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.QueryModel;

                public class Customers {
                    @QueryModel(root = ParcelEntity.class)
                    public record Summary(@PrimaryKey Long id) {}
                }
                """;

        Compilation compilation = javac()
                .withProcessors(new ModelQueryProcessor(), new ShipmentGenerator())
                .compile(PARCEL, first, deferred);
        Compilation generatedLater = javac()
                .withProcessors(new ModelQueryProcessor(), new ShipmentGenerator(),
                        new SourceGenerator("models.Customers", later))
                .compile(PARCEL, first);

        assertThat(errors(compilation)).containsExactly("MQ3023: Summary: @QueryModel models.Orders.Summary and "
                + "@QueryModel models.Shipments.Summary each generate models.QSummary; give one another prefix or "
                + "package");
        assertThat(errors(generatedLater)).containsExactly("MQ3023: Summary: @QueryModel models.Orders.Summary and "
                + "@QueryModel models.Customers.Summary each generate models.QSummary; give one another prefix or "
                + "package");
    }

    @Test
    void ac_proc_29_a_model_bound_again_by_a_later_round_binding_in_another_package_is_mq3023_on_the_later() {
        JavaFileObject carrier = source("models.CarrierEntity", """
                package models;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Id;

                @Entity
                public class CarrierEntity {
                    @Id
                    private Long id;
                    private String carrier;
                }
                """);
        JavaFileObject earlierBinding = source("early.Models", """
                package early;

                import com.rey.modelquery.annotations.BindQueryModel;
                import models.CarrierEntity;
                import models.ShipmentView;

                @BindQueryModel(model = ShipmentView.class, root = CarrierEntity.class)
                final class Models {}
                """);

        var processor = new ProcessorHarness.Recording();

        // A binding generated in round 1 is read in round 2, after early.Models was generated in round 1.
        Compilation compilation = javac()
                .withProcessors(processor, new SourceGenerator("persistence.Models", LATER_BINDING))
                .compile(BOUND_SHIPMENT_VIEW, carrier, earlierBinding);

        assertThat(errors(compilation)).contains("MQ3023: ShipmentView: @BindQueryModel binds it more than once, "
                + "on early.Models and persistence.Models; keep one");
        assertThat(processor.originating()).containsKey("early.QShipmentView").doesNotContainKey(
                "persistence.QShipmentView");
        assertThat(processor.messages())
                .filteredOn(message -> message.text().startsWith("MQ3023"))
                .singleElement()
                .satisfies(message -> assertThat(message.element()).hasToString("persistence.Models"));
    }

    /** A model whose base class another processor may generate (R-PROC-49). */
    private static final JavaFileObject BASED_VIEW = source("models.BasedView", """
            package models;

            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.QueryModel;

            @QueryModel(root = ParcelEntity.class)
            public class BasedView extends gen.BaseView {
                @PrimaryKey Long id;

                public void setId(Long id) {}
            }
            """);

    private static final JavaFileObject PLAIN_PARCEL = source("models.ParcelEntity", """
            package models;

            @jakarta.persistence.Entity
            public class ParcelEntity {
                @jakarta.persistence.Id
                private Long id;
                private String carrier;
            }
            """);

    @Test
    void ac_gen_58_a_group_another_processor_generates_still_gets_its_instance() {
        JavaFileObject patch = source("patch.LatePatch", """
                package patch;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.UpdateModel;
                import jakarta.validation.constraints.NotBlank;

                @UpdateModel(root = OrderEntity.class)
                public record LatePatch(
                        @PrimaryKey Long id,
                        @NotBlank(groups = gen.Late.class) String note) {}
                """);
        Compilation compilation = javac()
                .withProcessors(new ModelQueryProcessor(), new SourceGenerator("gen.Late", """
                        package gen;

                        public interface Late {}
                        """))
                .compile(UpdateModelSources.ADDRESS, UpdateModelSources.CUSTOMER_ENTITY,
                        UpdateModelSources.ORDER_ENTITY, patch);

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(generated(compilation, "patch.LatePatchChanges")).contains("groups = Late.class");
    }

    @Test
    void ac_gen_58_a_bound_model_waits_for_a_group_another_processor_generates() {
        JavaFileObject patch = source("patch.BoundPatch", """
                package patch;

                import com.rey.modelquery.annotations.PrimaryKey;
                import jakarta.validation.constraints.NotBlank;

                public record BoundPatch(
                        @PrimaryKey Long id,
                        @NotBlank(groups = gen.Late.class) String note) {}
                """);
        JavaFileObject binding = source("persistence.Models", """
                package persistence;

                import com.rey.modelquery.annotations.BindUpdateModel;
                import patch.OrderEntity;

                @BindUpdateModel(model = patch.BoundPatch.class, root = OrderEntity.class)
                final class Models {}
                """);
        Compilation compilation = javac()
                .withProcessors(new ModelQueryProcessor(), new SourceGenerator("gen.Late", """
                        package gen;

                        public interface Late {}
                        """))
                .compile(UpdateModelSources.ADDRESS, UpdateModelSources.CUSTOMER_ENTITY,
                        UpdateModelSources.ORDER_ENTITY, patch, binding);

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(generated(compilation, "persistence.BoundPatchChanges")).contains("groups = Late.class");
    }

    @Test
    void ac_proc_79_a_base_another_processor_generates_is_checked_in_a_later_round() {
        Compilation compilation = javac()
                .withProcessors(new ModelQueryProcessor(), new SourceGenerator("gen.BaseView", """
                        package gen;

                        public class BaseView {
                            @com.rey.modelquery.annotations.Column
                            public String carrier;
                        }
                        """))
                .compile(BASED_VIEW, PLAIN_PARCEL);

        assertThat(errors(compilation)).singleElement().asString()
                .startsWith("MQ3048: BasedView.carrier: inherited from BaseView");
    }

    @Test
    void ac_proc_79_a_harmless_generated_base_leaves_the_model_generated() {
        Compilation compilation = javac()
                .withProcessors(new ModelQueryProcessor(), new SourceGenerator("gen.BaseView", """
                        package gen;

                        public class BaseView {}
                        """))
                .compile(BASED_VIEW, PLAIN_PARCEL);

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(compilation.generatedSourceFile("models.QBasedView")).isPresent();
    }

    @Test
    void ac_proc_79_a_base_that_never_appears_is_left_to_javac() {
        var processor = new ProcessorHarness.Recording();

        Compilation compilation = processor.compile(BASED_VIEW, PLAIN_PARCEL);

        assertThat(compilation).failed();
        assertThat(errors(compilation)).isNotEmpty().noneMatch(error -> error.startsWith("MQ"));
        assertThat(processor.messages()).isEmpty();
        assertThat(processor.originating()).isEmpty();
    }

    @Test
    void ac_proc_79_a_bound_model_over_a_generated_base_is_checked_in_a_later_round() {
        Compilation compilation = javac()
                .withProcessors(new ModelQueryProcessor(), new SourceGenerator("gen.BaseView", """
                        package gen;

                        public class BaseView {
                            @com.rey.modelquery.annotations.Column
                            public String carrier;
                        }
                        """))
                .compile(source("models.BasedView", """
                        package models;

                        import com.rey.modelquery.annotations.PrimaryKey;

                        public class BasedView extends gen.BaseView {
                            @PrimaryKey Long id;

                            public void setId(Long id) {}
                        }
                        """), PLAIN_PARCEL, source("persistence.Models", """
                        package persistence;

                        import com.rey.modelquery.annotations.BindQueryModel;
                        import models.BasedView;
                        import models.ParcelEntity;

                        @BindQueryModel(model = BasedView.class, root = ParcelEntity.class)
                        final class Models {}
                        """));

        assertThat(errors(compilation)).singleElement().asString()
                .startsWith("MQ3048: BasedView.carrier: inherited from BaseView");
    }

    private static final JavaFileObject PAYMENT = source("models.PaymentEntity", """
            package models;

            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;

            @Entity
            public class PaymentEntity {
                @Id
                private Long id;
                private Long amount;
            }
            """);

    private static final String GENERATED_TOTALS = """
            package gen;

            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.SourceModel;
            import models.PaymentEntity;

            @SourceModel(root = PaymentEntity.class)
            public record Totals(@PrimaryKey Long id, Long amount) {}
            """;

    /** A source model rooted at the generated entity, so its root chain cannot be read until it exists. */
    private static final JavaFileObject TOTALS_OF_SHIPMENTS = source("models.Totals", """
            package models;

            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.SourceModel;
            import gen.ShipmentEntity;

            @SourceModel(root = ShipmentEntity.class)
            public record Totals(@PrimaryKey Long id, String carrier) {}
            """);

    private static final JavaFileObject TOTALS_VIEW = source("models.TotalsView", """
            package models;

            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.QueryModel;

            @QueryModel(root = Totals.class)
            public record TotalsView(@PrimaryKey Long id, String carrier) {}
            """);

    private static final JavaFileObject JOINING_VIEW = source("models.JoiningView", """
            package models;

            import com.rey.modelquery.annotations.JoinSource;
            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.QueryModel;
            import com.rey.modelquery.annotations.SourceColumn;
            import gen.Totals;

            @QueryModel(root = PaymentEntity.class)
            @JoinSource(name = "totals", source = Totals.class,
                    on = @JoinSource.On(column = "id", key = "id"))
            public record JoiningView(@PrimaryKey Long id,
                    @SourceColumn(join = "totals", field = "amount") Long total) {}
            """);

    private static final String GENERATED_SHAPE = """
            package gen;

            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.SourceModel;
            import models.PaymentEntity;

            @SourceModel(root = PaymentEntity.class)
            public record Feed(@PrimaryKey Long id, Long amount) {}
            """;

    private static final JavaFileObject BRANCH = source("models.Branch", """
            package models;

            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.SourceModel;
            import gen.Feed;

            @SourceModel(root = PaymentEntity.class, shape = Feed.class)
            public record Branch(@PrimaryKey Long id, Long amount) {}
            """);

    private static final JavaFileObject ENTITY_JOINING_VIEW = source("models.EntityJoiningView", """
            package models;

            import com.rey.modelquery.annotations.Column;
            import com.rey.modelquery.annotations.JoinEntity;
            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.QueryModel;
            import gen.ShipmentEntity;

            @QueryModel(root = PaymentEntity.class)
            @JoinEntity(name = "shipment", entity = ShipmentEntity.class,
                    on = @JoinEntity.On(column = "id", id = "id"))
            public record EntityJoiningView(@PrimaryKey Long id,
                    @Column(entityJoin = "shipment", attribute = "carrier") String carrier) {}
            """);

    private static Compilation generating(String name, String text, JavaFileObject... sources) {
        return javac()
                .withProcessors(new ModelQueryProcessor(), new SourceGenerator(name, text))
                .compile(sources);
    }

    @Test
    void ac_diag_06_a_source_root_chain_ending_at_a_generated_entity_is_generated_in_a_later_round() {
        Compilation compilation = javac()
                .withProcessors(new ModelQueryProcessor(), new ShipmentGenerator())
                .compile(TOTALS_VIEW, TOTALS_OF_SHIPMENTS);

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(compilation).generatedSourceFile("models.QTotalsView")
                .contentsAsUtf8String()
                .contains("ColumnField.over(");
        assertThat(compilation).generatedSourceFile("models.QTotalsView")
                .contentsAsUtf8String()
                .contains("SourceQuery<Totals>");
    }

    @Test
    void ac_diag_06_a_join_source_another_processor_generates_is_joined_in_a_later_round() {
        Compilation compilation = generating("gen.Totals", GENERATED_TOTALS, PAYMENT, JOINING_VIEW);

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(compilation.generatedSourceFile("models.QJoiningView")).isPresent();
    }

    @Test
    void ac_diag_06_a_shape_another_processor_generates_is_kept_in_a_later_round() {
        Compilation compilation = generating("gen.Feed", GENERATED_SHAPE, PAYMENT, BRANCH);

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(compilation).generatedSourceFile("models.QBranch")
                .contentsAsUtf8String().contains(".shape(");
    }

    @Test
    void ac_diag_06_a_joined_entity_another_processor_generates_is_joined_in_a_later_round() {
        Compilation compilation = javac()
                .withProcessors(new ModelQueryProcessor(), new ShipmentGenerator())
                .compile(PAYMENT, ENTITY_JOINING_VIEW);

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(compilation.generatedSourceFile("models.QEntityJoiningView")).isPresent();
    }

    @Test
    void ac_diag_07_a_source_root_chain_ending_at_no_class_is_mq3017_on_each_model_reading_it() {
        var processor = new ProcessorHarness.Recording();

        Compilation compilation = processor.compile(TOTALS_VIEW, TOTALS_OF_SHIPMENTS);

        assertThat(errors(compilation)).contains(
                "MQ3017: Totals: root " + NEVER_GENERATED,
                "MQ3017: TotalsView: reads Totals, whose root " + NEVER_GENERATED);
        assertThat(processor.messages()).hasSize(2);
        assertThat(processor.originating()).isEmpty();
    }

    @Test
    void ac_diag_07_a_join_source_that_never_exists_is_mq3017() {
        var processor = new ProcessorHarness.Recording();

        Compilation compilation = processor.compile(PAYMENT, JOINING_VIEW);

        assertThat(errors(compilation))
                .contains("MQ3017: JoiningView: @JoinSource source " + NEVER_GENERATED);
        assertThat(processor.messages()).hasSize(1);
        assertThat(processor.originating()).isEmpty();
    }

    @Test
    void ac_diag_07_a_shape_that_never_exists_is_mq3017() {
        var processor = new ProcessorHarness.Recording();

        Compilation compilation = processor.compile(PAYMENT, BRANCH);

        assertThat(errors(compilation)).contains("MQ3017: Branch: shape " + NEVER_GENERATED);
        assertThat(processor.messages()).hasSize(1);
        assertThat(processor.originating()).isEmpty();
    }

    @Test
    void ac_diag_07_a_joined_entity_that_never_exists_is_mq3017() {
        var processor = new ProcessorHarness.Recording();

        Compilation compilation = processor.compile(PAYMENT, ENTITY_JOINING_VIEW);

        assertThat(errors(compilation))
                .contains("MQ3017: EntityJoiningView: @JoinEntity entity " + NEVER_GENERATED);
        assertThat(processor.messages()).hasSize(1);
        assertThat(processor.originating()).isEmpty();
    }

    @Test
    void ac_diag_07_a_bound_model_reading_a_source_that_never_exists_is_mq3017_on_its_binding() {
        var processor = new ProcessorHarness.Recording();

        Compilation compilation = processor.compile(PAYMENT,
                source("models.BoundView", """
                        package models;

                        import com.rey.modelquery.annotations.JoinSource;
                        import com.rey.modelquery.annotations.PrimaryKey;
                        import com.rey.modelquery.annotations.SourceColumn;
                        import gen.Totals;

                        @JoinSource(name = "totals", source = Totals.class,
                                on = @JoinSource.On(column = "id", key = "id"))
                        public record BoundView(@PrimaryKey Long id,
                                @SourceColumn(join = "totals", field = "amount") Long total) {}
                        """),
                source("persistence.Models", """
                        package persistence;

                        import com.rey.modelquery.annotations.BindQueryModel;
                        import models.BoundView;
                        import models.PaymentEntity;

                        @BindQueryModel(model = BoundView.class, root = PaymentEntity.class)
                        final class Models {}
                        """));

        assertThat(errors(compilation)).contains("MQ3017: BoundView: @JoinSource source " + NEVER_GENERATED);
        assertThat(processor.messages())
                .extracting(message -> message.element().toString())
                .containsExactly("persistence.Models");
    }

    @Test
    void ac_diag_06_a_column_converter_another_processor_generates_is_applied_in_a_later_round() {
        Compilation compilation = generating("gen.Cents", """
                package gen;

                import com.rey.modelquery.core.ColumnConverter;

                public class Cents implements ColumnConverter<String, Long> {
                    @Override
                    public String toModel(Long attribute) {
                        return attribute == null ? null : attribute.toString();
                    }

                    @Override
                    public Long toAttribute(String model) {
                        return model == null ? null : Long.valueOf(model);
                    }
                }
                """, PAYMENT, source("models.CentsView", """
                package models;

                import com.rey.modelquery.annotations.Column;
                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.QueryModel;
                import gen.Cents;

                @QueryModel(root = PaymentEntity.class)
                public record CentsView(@PrimaryKey Long id, @Column(converter = Cents.class) String amount) {}
                """));

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(compilation).generatedSourceFile("models.QCentsView")
                .contentsAsUtf8String().contains("Cents");
    }

    @Test
    void ac_diag_06_a_treat_subtype_another_processor_generates_is_read_in_a_later_round() {
        Compilation compilation = generating("gen.CardPayment", """
                package gen;

                import jakarta.persistence.Entity;

                @Entity
                public class CardPayment extends models.Payment {
                    String last4;
                }
                """, source("models.Payment", """
                package models;

                import jakarta.persistence.Entity;
                import jakarta.persistence.Id;
                import jakarta.persistence.Inheritance;

                @Entity
                @Inheritance
                public class Payment {
                    @Id
                    Long id;
                }
                """), source("models.PaymentView", """
                package models;

                import com.rey.modelquery.annotations.Column;
                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.QueryModel;
                import gen.CardPayment;

                @QueryModel(root = Payment.class)
                public record PaymentView(@PrimaryKey Long id, @Column(treat = CardPayment.class) String last4) {}
                """));

        assertThat(compilation).succeededWithoutWarnings();
        assertThat(compilation).generatedSourceFile("models.QPaymentView")
                .contentsAsUtf8String().contains("CardPayment.class");
    }

    @Test
    void ac_diag_06_a_class_of_the_wrong_kind_reports_its_own_code_and_is_not_deferred() {
        var processor = new ProcessorHarness.Recording();

        Compilation compilation = processor.compile(PAYMENT, source("models.NoSource", """
                package models;

                import com.rey.modelquery.annotations.JoinSource;
                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.QueryModel;

                @QueryModel(root = PaymentEntity.class)
                @JoinSource(name = "other", source = String.class, on = @JoinSource.On(column = "id", key = "id"))
                public record NoSource(@PrimaryKey Long id) {}
                """), source("models.NoEntity", """
                package models;

                import com.rey.modelquery.annotations.JoinEntity;
                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.QueryModel;

                @QueryModel(root = PaymentEntity.class)
                @JoinEntity(name = "other", entity = String.class, on = @JoinEntity.On(column = "id", id = "id"))
                public record NoEntity(@PrimaryKey Long id) {}
                """));

        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                "MQ3044: NoSource join 'other': String is not a @SourceModel",
                "MQ3046: NoEntity entity join 'other': entity must name a JPA @Entity");
    }
}
