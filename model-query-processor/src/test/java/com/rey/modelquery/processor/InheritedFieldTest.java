package com.rey.modelquery.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.rey.modelquery.processor.ProcessorHarness.compile;
import static com.rey.modelquery.processor.ProcessorHarness.compileAgainst;
import static com.rey.modelquery.processor.ProcessorHarness.compileToClasspath;
import static com.rey.modelquery.processor.ProcessorHarness.errors;
import static com.rey.modelquery.processor.ProcessorHarness.source;
import static org.assertj.core.api.Assertions.assertThat;

import com.google.testing.compile.Compilation;
import java.nio.file.Path;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Inherited fields a model would silently lose ({@code processor/30} R-PROC-49). */
class InheritedFieldTest {

    @TempDir
    Path classes;

    private static final String HEAD = """
            package inh;

            import com.rey.modelquery.annotations.Column;
            import com.rey.modelquery.annotations.InsertModel;
            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.QueryModel;
            import com.rey.modelquery.annotations.SourceModel;
            import com.rey.modelquery.annotations.Transient;
            import com.rey.modelquery.annotations.UpdateModel;

            """;

    private static final JavaFileObject ORDER = source("inh.OrderEntity", """
            package inh;

            import jakarta.persistence.Entity;
            import jakarta.persistence.GeneratedValue;
            import jakarta.persistence.Id;

            @Entity
            public class OrderEntity {
                @Id
                @GeneratedValue
                Long id;
                String status;
                String note;
            }
            """);

    private static JavaFileObject type(String name, String declaration) {
        return source("inh." + name, HEAD + declaration);
    }

    private static final JavaFileObject BASE = type("Audited", """
            public class Audited<T> {
                @Column(attribute = "note")
                String remark;
                T status;
                String unrelated;
                static String note;
            }
            """);

    private static final JavaFileObject MIDDLE = type("Middle", """
            public class Middle<T> extends Audited<T> {
            }
            """);

    private static String lost(String model, String field, String base) {
        return "MQ3048: " + model + "." + field + ": inherited from " + base + ", and a model never reads or writes an "
                + "inherited field; declare " + field + " on " + model + ", or annotate it @Transient on " + base;
    }

    @Test
    void ac_proc_79_an_inherited_field_is_refused_on_the_field_through_every_generic_base() {
        Compilation compilation = compile(ORDER, BASE, MIDDLE, type("OrderView", """
                @QueryModel(root = OrderEntity.class)
                public class OrderView extends Middle<String> {
                    @PrimaryKey
                    Long id;
                    public void setId(Long id) {
                        this.id = id;
                    }
                }
                """));

        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                lost("OrderView", "remark", "Audited"), lost("OrderView", "status", "Audited"));
        assertThat(compilation).hadErrorContaining("OrderView.status").inFile(BASE).onLineContaining("T status;");
    }

    @Test
    void ac_proc_79_transient_a_redeclared_field_and_an_unmatched_name_are_silent() {
        Compilation compilation = compile(ORDER, type("Base", """
                public class Base {
                    @Transient
                    String status;
                    @Column(attribute = "note")
                    String note;
                    String unrelated;
                }
                """), type("Nearer", """
                public class Nearer extends Base {
                }
                """), type("OrderView", """
                @QueryModel(root = OrderEntity.class)
                public class OrderView extends Nearer {
                    @PrimaryKey
                    Long id;
                    @Column(attribute = "note")
                    String note;
                    public void setId(Long id) {
                        this.id = id;
                    }
                    public void setNote(String note) {
                        this.note = note;
                    }
                }
                """), type("Plain", """
                public class Plain {
                }
                """), type("IdOnly", """
                @QueryModel(root = OrderEntity.class)
                public class IdOnly extends Plain {
                    @PrimaryKey
                    Long id;
                    public void setId(Long id) {
                        this.id = id;
                    }
                }
                """));

        assertThat(compilation).succeeded();
    }

    @Test
    void ac_proc_79_the_nearest_base_that_declares_a_name_decides_it() {
        Compilation compilation = compile(ORDER, type("Far", """
                public class Far {
                    @Column
                    String status;
                }
                """), type("Near", """
                public class Near extends Far {
                    @Transient
                    String status;
                }
                """), type("OrderView", """
                @QueryModel(root = OrderEntity.class)
                public class OrderView extends Near {
                    @PrimaryKey
                    Long id;
                    public void setId(Long id) {
                        this.id = id;
                    }
                }
                """));

        assertThat(compilation).succeeded();
    }

    @Test
    void ac_proc_79_update_insert_and_source_models_are_checked_alike() {
        JavaFileObject base = type("Base", """
                public class Base {
                    String status;
                }
                """);
        Compilation compilation = compile(ORDER, base, type("OrderPatch", """
                @UpdateModel(root = OrderEntity.class)
                public class OrderPatch extends Base {
                    @PrimaryKey
                    Long id;
                    String note;
                }
                """), type("NewOrder", """
                @InsertModel(root = OrderEntity.class)
                public class NewOrder extends Base {
                    String note;
                }
                """), type("OrderRows", """
                @SourceModel(root = OrderEntity.class)
                public class OrderRows extends Base {
                    @PrimaryKey
                    Long id;
                }
                """));

        assertThat(errors(compilation)).containsExactlyInAnyOrder(lost("OrderPatch", "status", "Base"),
                lost("NewOrder", "status", "Base"), lost("OrderRows", "status", "Base"));
    }

    @Test
    void ac_proc_79_a_model_reading_a_source_matches_its_base_fields_against_the_source() {
        Compilation compilation = compile(ORDER, type("Base", """
                public class Base {
                    String status;
                    String note;
                }
                """), type("OrderRows", """
                @SourceModel(root = OrderEntity.class)
                public record OrderRows(@PrimaryKey Long id, String status) {}
                """), type("OrderView", """
                @QueryModel(root = OrderRows.class)
                public class OrderView extends Base {
                    @PrimaryKey
                    Long id;
                    public void setId(Long id) {
                        this.id = id;
                    }
                }
                """));

        assertThat(errors(compilation)).containsExactly(lost("OrderView", "status", "Base"));
    }

    @Test
    void ac_proc_79_a_base_field_read_from_a_class_file_is_reported_on_the_model() {
        compileToClasspath(classes, type("Base", """
                public class Base {
                    @Column(attribute = "note")
                    private String remark;
                }
                """));
        JavaFileObject view = type("OrderView", """
                @QueryModel(root = OrderEntity.class)
                public class OrderView extends Base {
                    @PrimaryKey
                    Long id;
                    public void setId(Long id) {
                        this.id = id;
                    }
                }
                """);

        Compilation compilation = compileAgainst(classes, new ModelQueryProcessor(), ORDER, view);

        assertThat(errors(compilation)).containsExactly(lost("OrderView", "remark", "Base"));
        assertThat(compilation).hadErrorContaining("MQ3048").inFile(view).onLineContaining("class OrderView");
    }

    @Test
    void ac_proc_79_a_bound_model_and_an_element_model_are_checked_too() {
        Compilation compilation = compile(ORDER, type("Base", """
                public class Base {
                    String status;
                    String city;
                }
                """), type("BoundView", """
                public class BoundView extends Base {
                    @PrimaryKey
                    Long id;

                    public void setId(Long id) {
                        this.id = id;
                    }
                }
                """), source("inh.Bindings", """
                package inh;

                import com.rey.modelquery.annotations.BindQueryModel;

                @BindQueryModel(model = BoundView.class, root = OrderEntity.class, prefix = "B")
                final class Bindings {}
                """), source("inh.Spot", """
                package inh;

                @jakarta.persistence.Embeddable
                public class Spot {
                    String city;
                }
                """), type("SpotRow", """
                @com.rey.modelquery.annotations.ElementModel(Spot.class)
                public class SpotRow extends Base {
                }
                """));

        assertThat(errors(compilation)).containsExactlyInAnyOrder(
                lost("BoundView", "status", "Base"), lost("SpotRow", "city", "Base"));
    }
}
