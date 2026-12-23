package com.rey.modelquery.jpa;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.Assignment;
import com.rey.modelquery.core.Changes;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.groups.Default;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The validator of {@link ValidChanges}: it calls {@code Validator.validateValue(model, property, value)} for each set
 * column with a {@linkplain com.rey.modelquery.core.ColumnField#property() property}, NULL included, and re-reports
 * each violation on that property with its message escaped, so a rejected value in it is never evaluated. A column
 * with no property, which only a hand-written change set has, and an expression assignment are not checked. The
 * field constraints are checked by the {@code Validator} given to {@link #validator(Supplier)}, or else by one of the
 * default {@code ValidatorFactory}, built once on first use. The Spring Boot starter gives each context's own to the
 * instances Spring creates; a {@code Validator} that creates its constraint validators some other way, such as a plain
 * {@code Validation.buildDefaultValidatorFactory()}, doesn't reach them.
 *
 * <p>Where the change set carries {@code @ValidChanges} for several sets of groups, an instance with groups reports
 * only the constraints declaring exactly that set, and the plain instance leaves out a constraint declaring a set that
 * holds {@code Default} and has its own instance, which runs whenever the plain one does. Where it carries a single
 * set, every violation of its groups is reported.
 *
 * @implSpec R-WRT-21, D-71, D-401
 */
@Incubating
public final class ValidChangesValidator implements ConstraintValidator<ValidChanges, Changes<?>> {

    private static final Set<Class<?>> PLAIN = Set.of(Default.class);

    private Class<?> model;
    private Class<?>[] groups;
    private Supplier<? extends Validator> supplier;

    /**
     * Checks the field constraints with the validator {@code validator} gives, asked once per validation; while it
     * gives {@code null}, with the default factory's. Set it before this instance validates anything.
     *
     * @param validator the source of the validator, such as an application's container
     */
    public void validator(Supplier<? extends Validator> validator) {
        this.supplier = Objects.requireNonNull(validator, "validator");
    }

    /** Called by the Bean Validation provider with the annotation it validates. */
    @Override
    public void initialize(ValidChanges annotation) {
        this.model = annotation.value();
        this.groups = annotation.groups();
    }

    /** Whether every set column's value satisfies its model field's constraints; a {@code null} change set does. */
    @Override
    public boolean isValid(Changes<?> changes, ConstraintValidatorContext context) {
        if (changes == null) {
            return true;
        }
        Set<Set<Class<?>>> declaredSets = declaredSets(changes.getClass());
        Set<Class<?>> own = groupSet(groups);
        Validator validator = supplier == null ? null : supplier.get();
        if (validator == null) {
            validator = DefaultValidator.INSTANCE;
        }
        boolean valid = true;
        for (Assignment<?, ?> assignment : changes.assignments()) {
            Optional<String> property = assignment.column().property();
            if (property.isEmpty() || assignment instanceof Assignment.Expression<?, ?>
                    || assignment instanceof Assignment.Computed<?, ?>) {
                continue;
            }
            Object value = assignment instanceof Assignment.Value<?, ?> set ? set.value() : null;
            Set<? extends ConstraintViolation<?>> violations =
                    validator.validateValue(model, property.get(), value, groups);
            for (ConstraintViolation<?> violation : violations) {
                if (!reports(own, declaredSets, violation)) {
                    continue;
                }
                if (valid) {
                    context.disableDefaultConstraintViolation();
                    valid = false;
                }
                context.buildConstraintViolationWithTemplate(escaped(violation.getMessage()))
                        .addPropertyNode(property.get())
                        .addConstraintViolation();
            }
        }
        return valid;
    }

    /** The sets of groups the change set's {@code @ValidChanges} instances for this model name. */
    private Set<Set<Class<?>>> declaredSets(Class<?> changes) {
        var sets = new HashSet<Set<Class<?>>>();
        for (Class<?> type = changes; type != null; type = type.getSuperclass()) {
            for (ValidChanges each : type.getDeclaredAnnotationsByType(ValidChanges.class)) {
                if (each.value() == model) {
                    sets.add(groupSet(each.groups()));
                }
            }
        }
        return sets;
    }

    /** Whether the instance naming {@code own} reports {@code violation}, so that no other instance repeats it. */
    private boolean reports(Set<Class<?>> own, Set<Set<Class<?>>> declaredSets,
            ConstraintViolation<?> violation) {
        // One set, or none found: no other instance could report anything.
        if (declaredSets.size() <= 1) {
            return true;
        }
        // The annotation's own groups: getGroups() adds an interface's implicit group to a Default constraint.
        Set<Class<?>> declared = groupSet(
                (Class<?>[]) violation.getConstraintDescriptor().getAttributes().get("groups"));
        // A composing constraint's attribute carries the implicit group too.
        if (declared.contains(Default.class) && !declaredSets.contains(declared)) {
            declared = withoutImplicit(declared, declaredSets);
        }
        if (!own.equals(PLAIN)) {
            return declared.equals(own);
        }
        return declared.equals(PLAIN) || !declared.contains(Default.class) || !declaredSets.contains(declared);
    }

    /**
     * The largest of {@code declaredSets} that {@code declared} exceeds only by interfaces of the model, or
     * {@code declared} itself when there is none.
     */
    private Set<Class<?>> withoutImplicit(Set<Class<?>> declared, Set<Set<Class<?>>> declaredSets) {
        var implicit = new HashSet<Class<?>>();
        addInterfaces(model, implicit);
        return declaredSets.stream()
                .filter(set -> set.contains(Default.class) && declared.containsAll(set)
                        && declared.stream().allMatch(group -> set.contains(group) || implicit.contains(group)))
                .max(Comparator.comparingInt(Set::size))
                .orElse(declared);
    }

    /** Adds every interface {@code type} implements or extends, directly or not, to {@code found}. */
    private static void addInterfaces(Class<?> type, Set<Class<?>> found) {
        for (Class<?> each = type; each != null; each = each.getSuperclass()) {
            for (Class<?> implemented : each.getInterfaces()) {
                if (found.add(implemented)) {
                    addInterfaces(implemented, found);
                }
            }
        }
    }

    /** {@code groups} as a set, none meaning {@code Default}. */
    private static Set<Class<?>> groupSet(Class<?>[] groups) {
        return groups.length == 0 ? PLAIN : Set.copyOf(Arrays.asList(groups));
    }

    /** {@code message} as a template that interpolates to itself: {@code \}, braces and {@code $} escaped. */
    static String escaped(String message) {
        var template = new StringBuilder(message.length());
        for (int i = 0; i < message.length(); i++) {
            char c = message.charAt(i);
            if (c == '\\' || c == '{' || c == '}' || c == '$') {
                template.append('\\');
            }
            template.append(c);
        }
        return template.toString();
    }

    /** Built on first use, so a change set never validated needs no provider. */
    private static final class DefaultValidator {

        static final Validator INSTANCE = Validation.buildDefaultValidatorFactory().getValidator();
    }
}
