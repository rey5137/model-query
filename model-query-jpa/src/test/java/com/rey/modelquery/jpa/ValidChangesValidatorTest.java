package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.rey.modelquery.core.Assignment;
import com.rey.modelquery.core.Changes;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.TableField;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorFactory;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.MessageInterpolator;
import jakarta.validation.Payload;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.validation.groups.Default;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.hibernate.validator.HibernateValidator;
import org.hibernate.validator.messageinterpolation.ExpressionLanguageFeatureLevel;
import org.junit.jupiter.api.Test;

/** {@code @ValidChanges} on a hand-written change set ({@code api/14} §7). */
class ValidChangesValidatorTest {

    /** The update model whose field constraints a change set is checked against. */
    static final class NotePatch {
        @NotNull
        @Size(max = 5)
        String note;

        @Size(max = 3, message = "${validatedValue} is too long")
        String code;
    }

    /** Never resolved against a persistence unit: the validator reads only the columns' properties. */
    static final class NoteEntity {}

    private static final TableField<NoteEntity, NoteEntity> ROOT = TableField.root(NoteEntity.class);
    private static final ColumnField<NotePatch, NoteEntity, String> NOTE =
            ColumnField.of(NotePatch.class, ROOT, "note", String.class).named("note");
    private static final ColumnField<NotePatch, NoteEntity, String> CODE =
            ColumnField.of(NotePatch.class, ROOT, "codeText", String.class).named("code");
    private static final ColumnField<NotePatch, NoteEntity, String> UNNAMED_NOTE =
            ColumnField.of(NotePatch.class, ROOT, "note", String.class);

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    /** A change set written by hand, holding the assignments it is given. */
    @ValidChanges(NotePatch.class)
    static final class NotePatchChanges implements Changes<NotePatch> {
        private final List<Assignment<NotePatch, ?>> assignments = new ArrayList<>();

        NotePatchChanges with(Assignment<NotePatch, ?> assignment) {
            assignments.add(assignment);
            return this;
        }

        @Override
        public boolean isSet(ColumnField<NotePatch, ?, ?> column) {
            return assignments.stream().anyMatch(assignment -> assignment.column().equals(column));
        }

        @Override
        public Changes<NotePatch> unset(ColumnField<NotePatch, ?, ?> column) {
            assignments.removeIf(assignment -> assignment.column().equals(column));
            return this;
        }

        @Override
        public boolean isEmpty() {
            return assignments.isEmpty();
        }

        @Override
        public List<Assignment<NotePatch, ?>> assignments() {
            return List.copyOf(assignments);
        }
    }

    @Test
    void ac_wrt_16_an_unset_field_passes_its_not_null() {
        assertThat(VALIDATOR.validate(new NotePatchChanges())).isEmpty();
        assertThat(VALIDATOR.validate(new NotePatchChanges().with(Assignment.of(CODE, "ab")))).isEmpty();
    }

    @Test
    void ac_wrt_16_a_field_set_to_null_fails_on_its_own_property() {
        Set<ConstraintViolation<NotePatchChanges>> violations =
                VALIDATOR.validate(new NotePatchChanges().with(Assignment.ofNull(NOTE)));

        assertThat(violations).singleElement().satisfies(violation -> {
            assertThat(violation.getPropertyPath()).hasToString("note");
            assertThat(violation.getMessage()).isEqualTo(direct("note", null));
        });
    }

    @Test
    void ac_wrt_16_a_set_field_over_its_size_fails_on_its_own_property() {
        Set<ConstraintViolation<NotePatchChanges>> violations = VALIDATOR.validate(new NotePatchChanges()
                .with(Assignment.of(NOTE, "far too long"))
                .with(Assignment.of(CODE, "abcd")));

        assertThat(violations)
                .extracting(violation -> violation.getPropertyPath().toString(), ConstraintViolation::getMessage)
                .containsExactlyInAnyOrder(
                        tuple("note", direct("note", "far too long")),
                        tuple("code", "abcd is too long"));
    }

    @Test
    void ac_wrt_16_a_value_containing_an_expression_is_not_evaluated() {
        // The validator that reports the change set evaluates any expression a template holds, so only escaping keeps
        // a rejected value that its field constraint's message repeats from being evaluated.
        Validator evaluating = Validation.byProvider(HibernateValidator.class)
                .configure()
                .customViolationExpressionLanguageFeatureLevel(ExpressionLanguageFeatureLevel.BEAN_METHODS)
                .buildValidatorFactory()
                .getValidator();
        String parameter = "{jakarta.validation.constraints.NotNull.message}";

        Set<ConstraintViolation<NotePatchChanges>> expression =
                evaluating.validate(new NotePatchChanges().with(Assignment.of(CODE, "${1+1}")));
        Set<ConstraintViolation<NotePatchChanges>> bundleKey =
                evaluating.validate(new NotePatchChanges().with(Assignment.of(CODE, parameter)));

        assertThat(expression).singleElement()
                .extracting(ConstraintViolation::getMessage)
                .isEqualTo("${1+1} is too long");
        assertThat(bundleKey).singleElement()
                .extracting(ConstraintViolation::getMessage)
                .isEqualTo(parameter + " is too long");
    }

    @Test
    void r_wrt_21_a_column_with_no_property_is_not_checked() {
        assertThat(VALIDATOR.validate(new NotePatchChanges().with(Assignment.ofNull(UNNAMED_NOTE)))).isEmpty();
    }

    /** The message the model's own constraint gives {@code value} for {@code property}, in the default locale. */
    private static String direct(String property, Object value) {
        return VALIDATOR.validateValue(NotePatch.class, property, value).iterator().next().getMessage();
    }

    interface Checked {}

    interface Strict extends Default {}

    /** A getter constraint in {@code Default} carries its interface as an implicit group. */
    interface Titled {
        @NotBlank
        String getTitle();
    }

    static final class GroupedNote implements Titled {
        @NotBlank(groups = {Default.class, Checked.class})
        String note;

        @NotBlank(groups = Checked.class)
        String code;

        String title;

        @Override
        public String getTitle() {
            return title;
        }
    }

    private static final ColumnField<GroupedNote, NoteEntity, String> GROUPED_NOTE =
            ColumnField.of(GroupedNote.class, ROOT, "note", String.class).named("note");
    private static final ColumnField<GroupedNote, NoteEntity, String> GROUPED_CODE =
            ColumnField.of(GroupedNote.class, ROOT, "codeText", String.class).named("code");
    private static final ColumnField<GroupedNote, NoteEntity, String> GROUPED_TITLE =
            ColumnField.of(GroupedNote.class, ROOT, "title", String.class).named("title");

    /** Sets every column blank. */
    abstract static class BlankNote implements Changes<GroupedNote> {
        @Override
        public boolean isSet(ColumnField<GroupedNote, ?, ?> column) {
            return true;
        }

        @Override
        public Changes<GroupedNote> unset(ColumnField<GroupedNote, ?, ?> column) {
            return this;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public List<Assignment<GroupedNote, ?>> assignments() {
            return List.of(Assignment.of(GROUPED_NOTE, ""), Assignment.of(GROUPED_CODE, ""),
                    Assignment.of(GROUPED_TITLE, ""));
        }
    }

    /** Names no instance for {@code {Default, Checked}}, so the plain one must keep reporting it. */
    @ValidChanges(GroupedNote.class)
    @ValidChanges(value = GroupedNote.class, groups = Checked.class)
    static final class PartlyNamed extends BlankNote {}

    @ValidChanges(value = GroupedNote.class, groups = Strict.class)
    static final class OnlyStrict extends BlankNote {}

    private static List<String> paths(Object changes, Class<?>... groups) {
        return VALIDATOR.validate(changes, groups).stream()
                .map(violation -> violation.getPropertyPath().toString())
                .sorted()
                .toList();
    }

    @Test
    void ac_wrt_50_a_set_of_groups_with_no_instance_of_its_own_is_reported_by_the_plain_one() {
        assertThat(paths(new PartlyNamed())).containsExactly("note", "title");
        assertThat(paths(new PartlyNamed(), Checked.class)).containsExactly("code");
        assertThat(paths(new PartlyNamed(), Default.class, Checked.class)).containsExactly("code", "note", "title");
    }

    @Test
    void ac_wrt_50_a_lone_grouped_instance_reports_every_constraint_of_its_group() {
        assertThat(paths(new OnlyStrict(), Strict.class)).containsExactly("note", "title");
    }

    /** Composed and not reporting as one, so a violation carries the composing constraint's groups. */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    @Constraint(validatedBy = {})
    @NotNull
    @Size(min = 1)
    @interface Filled {
        String message() default "empty";

        Class<?>[] groups() default {};

        Class<? extends Payload>[] payload() default {};
    }

    interface Noted {
        @Filled(groups = {Default.class, Checked.class})
        String getNote();
    }

    static final class FilledNote implements Noted {
        String note;

        @Override
        public String getNote() {
            return note;
        }
    }

    private static final ColumnField<FilledNote, NoteEntity, String> FILLED_NOTE =
            ColumnField.of(FilledNote.class, ROOT, "note", String.class).named("note");

    abstract static class EmptyNote implements Changes<FilledNote> {
        @Override
        public boolean isSet(ColumnField<FilledNote, ?, ?> column) {
            return true;
        }

        @Override
        public Changes<FilledNote> unset(ColumnField<FilledNote, ?, ?> column) {
            return this;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public List<Assignment<FilledNote, ?>> assignments() {
            return List.of(Assignment.of(FILLED_NOTE, ""));
        }
    }

    @ValidChanges(FilledNote.class)
    @ValidChanges(value = FilledNote.class, groups = {Default.class, Checked.class})
    static final class UnnamedInterface extends EmptyNote {}

    /** Names the interface as a group, so its implicit group is one an instance declares. */
    @ValidChanges(FilledNote.class)
    @ValidChanges(value = FilledNote.class, groups = {Default.class, Checked.class})
    @ValidChanges(value = FilledNote.class, groups = Noted.class)
    static final class NamedInterface extends EmptyNote {}

    @Test
    void ac_wrt_50_a_composed_constraint_on_an_interface_getter_is_reported_once() {
        for (Object changes : List.of(new UnnamedInterface(), new NamedInterface())) {
            assertThat(paths(changes, Checked.class)).containsExactly("note");
            assertThat(paths(changes)).containsExactly("note");
            assertThat(paths(changes, Default.class, Checked.class)).containsExactly("note");
        }
    }

    @Test
    void r_wrt_21_the_supplied_validator_is_asked_once_per_validation_and_null_means_the_default() {
        var asked = new AtomicInteger();
        var supplied = new AtomicReference<Validator>();
        var factory = Validation.byDefaultProvider().configure()
                .constraintValidatorFactory(new SupplyingFactory(() -> {
                    asked.incrementAndGet();
                    return supplied.get();
                }))
                .buildValidatorFactory();
        NotePatchChanges changes = new NotePatchChanges().with(Assignment.of(NOTE, "too long"))
                .with(Assignment.of(CODE, "too long"));

        assertThat(factory.getValidator().validate(changes)).hasSize(2);
        assertThat(asked).hasValue(1);
        supplied.set(Validation.byDefaultProvider().configure()
                .messageInterpolator(new ConstantMessage())
                .buildValidatorFactory()
                .getValidator());
        assertThat(factory.getValidator().validate(changes))
                .extracting(ConstraintViolation::getMessage)
                .containsOnly("supplied");
        assertThat(asked).hasValue(2);
    }

    /** Gives every {@code ValidChangesValidator} the supplier, as a container does. */
    private record SupplyingFactory(Supplier<Validator> supplier) implements ConstraintValidatorFactory {
        @Override
        public <T extends ConstraintValidator<?, ?>> T getInstance(Class<T> key) {
            try {
                var constructor = key.getDeclaredConstructor();
                constructor.setAccessible(true);
                T instance = constructor.newInstance();
                if (instance instanceof ValidChangesValidator validator) {
                    validator.validator(supplier);
                }
                return instance;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void releaseInstance(ConstraintValidator<?, ?> instance) {
        }
    }

    private static final class ConstantMessage implements MessageInterpolator {
        @Override
        public String interpolate(String template, Context context) {
            return "supplied";
        }

        @Override
        public String interpolate(String template, Context context, Locale locale) {
            return "supplied";
        }
    }
}
