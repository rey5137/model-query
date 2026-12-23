package com.rey.modelquery.processor;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.rey.modelquery.processor.ProcessorHarness.classes;
import static com.rey.modelquery.processor.ProcessorHarness.compile;
import static com.rey.modelquery.processor.ProcessorHarness.compileWithout;
import static com.rey.modelquery.processor.ProcessorHarness.errors;
import static com.rey.modelquery.processor.ProcessorHarness.generated;
import static com.rey.modelquery.processor.ProcessorHarness.source;
import static org.assertj.core.api.Assertions.assertThat;

import com.google.testing.compile.Compilation;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.groups.Default;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import javax.tools.JavaFileObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Constraints in validation groups on generated change sets ({@code processor/31} R-GEN-23, D-401). */
class ChangeSetGroupsTest {

    private static final JavaFileObject ENTITY = source("grp.NoteEntity", """
            package grp;

            import jakarta.persistence.Convert;
            import jakarta.persistence.Entity;
            import jakarta.persistence.Id;
            import java.util.List;

            @Entity
            public class NoteEntity {
                @Id
                Long id;
                String plain, grouped, other, both, again, mixed, strict, deep, viaGetter, viaBase, repeated, listed,
                        composed, extra;
                boolean flag;
                @Convert(converter = TagsConverter.class)
                List<String> tags;
            }
            """);

    private static final JavaFileObject CONVERTER = source("grp.TagsConverter", """
            package grp;

            import jakarta.persistence.AttributeConverter;
            import jakarta.persistence.Converter;
            import java.util.List;

            @Converter
            public class TagsConverter implements AttributeConverter<List<String>, String> {
                public String convertToDatabaseColumn(List<String> tags) {
                    return tags == null ? null : String.join(",", tags);
                }

                public List<String> convertToEntityAttribute(String text) {
                    return text == null ? null : List.of(text.split(","));
                }
            }
            """);

    private static final JavaFileObject GROUPS = source("grp.Groups", """
            package grp;

            import jakarta.validation.GroupSequence;
            import jakarta.validation.groups.Default;

            public final class Groups {
                public interface A {}

                public interface B {}

                public interface Strict extends Default {}

                public interface Deep extends A {}

                public interface Basic {}

                @GroupSequence({A.class, B.class})
                public interface Ordered {}
            }
            """);

    private static final JavaFileObject COMPOSED = source("grp.Filled", """
            package grp;

            import jakarta.validation.Constraint;
            import jakarta.validation.Payload;
            import jakarta.validation.ReportAsSingleViolation;
            import jakarta.validation.constraints.NotBlank;
            import java.lang.annotation.ElementType;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            import java.lang.annotation.Target;

            @Target({ElementType.FIELD, ElementType.METHOD, ElementType.TYPE_USE})
            @Retention(RetentionPolicy.RUNTIME)
            @NotBlank
            @ReportAsSingleViolation
            @Constraint(validatedBy = {})
            public @interface Filled {
                String message() default "not filled";

                Class<?>[] groups() default {};

                Class<? extends Payload>[] payload() default {};
            }
            """);

    private static final JavaFileObject NOTED = source("grp.Noted", """
            package grp;

            import jakarta.validation.constraints.AssertTrue;
            import jakarta.validation.constraints.NotBlank;

            public interface Noted {
                @NotBlank(groups = Groups.A.class)
                String getViaGetter();

                @AssertTrue(groups = Groups.A.class)
                boolean isFlag();
            }
            """);

    private static final JavaFileObject PATCH = source("grp.NotePatch", """
            package grp;

            import com.rey.modelquery.annotations.PrimaryKey;
            import com.rey.modelquery.annotations.UpdateModel;
            import jakarta.validation.constraints.NotBlank;
            import jakarta.validation.constraints.Size;
            import jakarta.validation.groups.Default;
            import java.util.List;

            @UpdateModel(root = NoteEntity.class)
            public record NotePatch(
                    @PrimaryKey Long id,
                    @NotBlank String plain,
                    @NotBlank(groups = Groups.A.class) String grouped,
                    @NotBlank(groups = Groups.B.class) String other,
                    @NotBlank(groups = {Groups.B.class, Groups.A.class}) String both,
                    @NotBlank(groups = {Groups.A.class, Groups.B.class}) String again,
                    @NotBlank(groups = {Default.class, Groups.A.class}) String mixed,
                    @NotBlank(groups = Groups.Strict.class) String strict,
                    @NotBlank(groups = Groups.Deep.class) String deep,
                    String viaGetter,
                    boolean flag,
                    @NotBlank(groups = Groups.A.class) @NotBlank(groups = Groups.B.class) String repeated,
                    @Size.List(@Size(max = 0, groups = Groups.B.class)) String listed,
                    @Filled(groups = {Groups.A.class, Groups.B.class}) String composed,
                    List<@NotBlank(groups = Groups.A.class) String> tags) implements Noted {
                public String getViaGetter() {
                    return viaGetter;
                }

                public boolean isFlag() {
                    return flag;
                }
            }
            """);

    private static final JavaFileObject[] SOURCES = {ENTITY, CONVERTER, GROUPS, COMPOSED, NOTED, PATCH};

    private static ClassLoader loader;
    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    @BeforeAll
    static void load() {
        Compilation compilation = compile(SOURCES);
        assertThat(compilation).succeededWithoutWarnings();
        loader = classes(compilation);
    }

    /** The properties reported when {@code field} alone is set to {@code value} and validated in {@code groups}. */
    private static List<String> reported(String field, Object value, String... groups) throws Exception {
        Object changes = changes("grp.NotePatchChanges", field, value);
        return paths(changes, groups);
    }

    private static Object changes(String name, Object... pairs) throws Exception {
        Object changes = loader.loadClass(name).getConstructor().newInstance();
        for (int i = 0; i < pairs.length; i += 2) {
            for (Method method : changes.getClass().getMethods()) {
                if (method.getName().equals(pairs[i]) && method.getParameterCount() == 1) {
                    method.invoke(changes, pairs[i + 1]);
                }
            }
        }
        return changes;
    }

    private static List<String> paths(Object changes, String... groups) throws Exception {
        Class<?>[] types = new Class<?>[groups.length];
        for (int i = 0; i < groups.length; i++) {
            types[i] = groups[i].equals("Default") ? Default.class : loader.loadClass("grp.Groups$" + groups[i]);
        }
        return VALIDATOR.validate(changes, types).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .sorted()
                .collect(Collectors.toList());
    }

    @Test
    void ac_wrt_50_a_constraint_is_reported_once_in_its_own_group_only() throws Exception {
        assertThat(reported("plain", "", "Default")).containsExactly("plain");
        assertThat(reported("plain", "", "A")).isEmpty();
        assertThat(reported("grouped", "", "Default")).isEmpty();
        assertThat(reported("grouped", "", "A")).containsExactly("grouped");
        assertThat(reported("grouped", "", "A", "B")).containsExactly("grouped");
        assertThat(reported("other", "", "B")).containsExactly("other");
        assertThat(reported("other", "", "A")).isEmpty();
    }

    @Test
    void ac_wrt_50_a_constraint_in_several_groups_is_reported_once() throws Exception {
        for (String field : List.of("both", "again", "composed")) {
            assertThat(reported(field, "", "A")).containsExactly(field);
            assertThat(reported(field, "", "B")).containsExactly(field);
            assertThat(reported(field, "", "A", "B")).containsExactly(field);
            assertThat(reported(field, "", "Default")).isEmpty();
        }
    }

    @Test
    void ac_wrt_50_a_constraint_in_default_and_another_group_is_reported_once() throws Exception {
        assertThat(reported("mixed", "", "Default")).containsExactly("mixed");
        assertThat(reported("mixed", "", "A")).containsExactly("mixed");
        assertThat(reported("mixed", "", "Default", "A")).containsExactly("mixed");
        assertThat(reported("mixed", "", "Strict")).containsExactly("mixed");
    }

    @Test
    void ac_wrt_50_groups_that_extend_others_report_once() throws Exception {
        assertThat(reported("plain", "", "Strict")).containsExactly("plain");
        assertThat(reported("strict", "", "Strict")).containsExactly("strict");
        assertThat(reported("strict", "", "Default")).isEmpty();
        assertThat(reported("grouped", "", "Deep")).containsExactly("grouped");
        assertThat(reported("deep", "", "Deep")).containsExactly("deep");
        assertThat(reported("deep", "", "A")).isEmpty();
    }

    @Test
    void ac_wrt_50_a_group_sequence_stops_at_the_first_failing_group() throws Exception {
        Object changes = changes("grp.NotePatchChanges", "grouped", "", "other", "");

        assertThat(paths(changes, "Ordered")).containsExactly("grouped");
        assertThat(paths(changes, "A", "B")).containsExactly("grouped", "other");
    }

    @Test
    void ac_wrt_50_an_unset_field_passes_and_a_null_assignment_fails_in_its_group() throws Exception {
        assertThat(paths(changes("grp.NotePatchChanges"), "A", "B", "Default")).isEmpty();
        assertThat(reported("grouped", null, "A")).containsExactly("grouped");
    }

    @Test
    void ac_gen_58_getter_repeated_listed_and_container_element_constraints_are_checked() throws Exception {
        assertThat(reported("viaGetter", "", "A")).containsExactly("viaGetter");
        assertThat(reported("flag", false, "A")).containsExactly("flag");
        assertThat(reported("repeated", "", "A")).containsExactly("repeated");
        assertThat(reported("repeated", "", "B")).containsExactly("repeated");
        assertThat(reported("repeated", "", "A", "B")).containsExactly("repeated", "repeated");
        assertThat(reported("listed", "x", "B")).containsExactly("listed");
        assertThat(reported("tags", List.of(""), "A")).containsExactly("tags");
        assertThat(reported("tags", List.of(""), "Default")).isEmpty();
    }

    @Test
    void ac_gen_58_there_is_one_annotation_per_distinct_group_set() {
        String changes = generated(compile(SOURCES), "grp.NotePatchChanges");

        assertThat(changes.lines().filter(line -> line.startsWith("@ValidChanges(")).count()).isEqualTo(7);
    }

    @Test
    void ac_gen_58_constraints_on_a_superclass_field_and_getter_are_checked() throws Exception {
        JavaFileObject base = source("grp.BasePatch", """
                package grp;

                import jakarta.validation.constraints.NotBlank;

                public abstract class BasePatch {
                    @NotBlank(groups = Groups.A.class)
                    public String getViaBase() {
                        return null;
                    }
                }
                """);
        JavaFileObject patch = source("grp.ClassPatch", """
                package grp;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.UpdateModel;

                @UpdateModel(root = NoteEntity.class)
                public class ClassPatch extends BasePatch {
                    @PrimaryKey
                    private Long id;
                    private String viaBase;

                    public Long getId() {
                        return id;
                    }

                    public void setId(Long id) {
                        this.id = id;
                    }

                    @Override
                    public String getViaBase() {
                        return viaBase;
                    }

                    public void setViaBase(String viaBase) {
                        this.viaBase = viaBase;
                    }
                }
                """);
        Compilation compilation = compile(ENTITY, CONVERTER, GROUPS, base, patch);
        assertThat(compilation).succeededWithoutWarnings();
        ClassLoader classes = classes(compilation);
        Object changes = classes.loadClass("grp.ClassPatchChanges").getConstructor().newInstance();
        changes.getClass().getMethod("viaBase", String.class).invoke(changes, "");

        assertThat(VALIDATOR.validate(changes, classes.loadClass("grp.Groups$A"))).hasSize(1);
        assertThat(VALIDATOR.validate(changes)).isEmpty();
    }

    @Test
    void ac_wrt_50_a_model_that_redefines_default_reports_its_sequence() throws Exception {
        JavaFileObject patch = source("grp.RedefinedPatch", """
                package grp;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.UpdateModel;
                import jakarta.validation.GroupSequence;
                import jakarta.validation.constraints.NotBlank;

                @GroupSequence({Groups.Basic.class, RedefinedPatch.class})
                @UpdateModel(root = NoteEntity.class)
                public record RedefinedPatch(
                        @PrimaryKey Long id,
                        @NotBlank(groups = Groups.Basic.class) String grouped,
                        @NotBlank String plain) {}
                """);
        Compilation compilation = compile(ENTITY, CONVERTER, GROUPS, patch);
        assertThat(compilation).succeededWithoutWarnings();
        ClassLoader classes = classes(compilation);
        Object changes = classes.loadClass("grp.RedefinedPatchChanges").getConstructor().newInstance();
        changes.getClass().getMethod("grouped", String.class).invoke(changes, "");
        Class<?> basic = classes.loadClass("grp.Groups$Basic");

        assertThat(VALIDATOR.validate(changes)).hasSize(1);
        assertThat(VALIDATOR.validate(changes, basic)).hasSize(1);
        // Documented (D-401): the model's Default already includes Basic, so asking for both reports it twice.
        assertThat(VALIDATOR.validate(changes, Default.class, basic)).hasSize(2);
    }

    /** A model with one constraint in {@code group}, declared as {@code declaration}. */
    private static JavaFileObject hidden(String declaration, String group) {
        return source("grp.HiddenPatch", """
                package grp;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.UpdateModel;
                import jakarta.validation.constraints.NotBlank;

                @UpdateModel(root = NoteEntity.class)
                public record HiddenPatch(
                        @PrimaryKey Long id,
                        @NotBlank(groups = %s.class) String grouped) {
                    %s
                }
                """.formatted(group, declaration));
    }

    @Test
    void ac_proc_81_a_group_the_change_set_cannot_name_is_refused() {
        Compilation nested = compile(ENTITY, CONVERTER, GROUPS, hidden("private interface Hidden {}", "Hidden"));
        // A package-private group of another package, named by a getter the model inherits.
        JavaFileObject base = source("away.AwayPatch", """
                package away;

                import jakarta.validation.constraints.NotBlank;

                public abstract class AwayPatch {
                    @NotBlank(groups = Hidden.class)
                    public String getViaBase() {
                        return null;
                    }
                }

                interface Hidden {}
                """);
        JavaFileObject patch = source("grp.ClassPatch", """
                package grp;

                import com.rey.modelquery.annotations.PrimaryKey;
                import com.rey.modelquery.annotations.UpdateModel;

                @UpdateModel(root = NoteEntity.class)
                public class ClassPatch extends away.AwayPatch {
                    @PrimaryKey
                    private Long id;
                    private String viaBase;

                    public Long getId() {
                        return id;
                    }

                    public void setId(Long id) {
                        this.id = id;
                    }

                    public void setViaBase(String viaBase) {
                        this.viaBase = viaBase;
                    }

                    @Override
                    public String getViaBase() {
                        return viaBase;
                    }
                }
                """);
        Compilation other = compile(ENTITY, CONVERTER, GROUPS, base, patch);

        assertThat(errors(nested)).singleElement().asString()
                .contains("MQ3308", "HiddenPatch.grouped", "@NotBlank", "Hidden");
        assertThat(errors(other)).singleElement().asString()
                .contains("MQ3308", "ClassPatch.viaBase", "@NotBlank", "away.Hidden");
    }

    @Test
    void ac_proc_81_a_group_is_not_checked_when_no_annotation_is_emitted() {
        Compilation compilation = compileWithout("model-query-jpa", ENTITY, CONVERTER, GROUPS,
                hidden("private interface Hidden {}", "Hidden"));

        assertThat(compilation).succeededWithoutWarnings();
    }
}
