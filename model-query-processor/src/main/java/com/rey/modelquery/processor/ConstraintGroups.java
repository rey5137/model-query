package com.rey.modelquery.processor;

import com.rey.modelquery.processor.ModelDefinition.ModelField;
import java.beans.Introspector;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;

/**
 * The validation groups of the constraints a Bean Validation provider checks for each written field through
 * {@code Validator.validateValue}: on the field or getter of that property, anywhere in the model's class hierarchy,
 * and on the type arguments of their declared types. Read by name, so the processor loads no {@code jakarta.validation}
 * class. Constraints declared in XML or programmatically can't be seen. Nor, seen on JDK 21, can a group on a type
 * argument of a class compiled separately and read from the class path: an inherited member's, or any member of a
 * bound model compiled in another module.
 *
 * @param sets each distinct set of groups other than {@code Default} alone, in field then declaration order
 * @param uses every group named, with the field and constraint that name it
 * @param unresolved whether a named group resolves to no class yet
 * @implSpec R-GEN-23, D-401
 */
record ConstraintGroups(List<List<TypeElement>> sets, List<Use> uses, boolean unresolved) {

    /** A group a constraint on {@code field} names. */
    record Use(ModelField field, TypeElement constraint, TypeElement group) {}

    private static final String CONSTRAINT = ChangesWriter.CONSTRAINT;
    private static final String DEFAULT = "jakarta.validation.groups.Default";

    static ConstraintGroups of(ModelDefinition model, List<ModelField> written) {
        var collector = new Collector();
        for (ModelField field : written) {
            collector.field = field;
            collector.property(model.type(), field.name(), new LinkedHashSet<>());
        }
        return new ConstraintGroups(List.copyOf(collector.sets.values()), collector.uses, collector.unresolved);
    }

    private static final class Collector {

        private final LinkedHashMap<Set<String>, List<TypeElement>> sets = new LinkedHashMap<>();
        private final List<Use> uses = new ArrayList<>();
        private boolean unresolved;
        private ModelField field;

        /** The fields and getters of {@code property} in {@code type}, its superclasses and its interfaces. */
        private void property(TypeElement type, String property, Set<TypeElement> seen) {
            if (!seen.add(type)) {
                return;
            }
            for (Element member : type.getEnclosedElements()) {
                if (member.getModifiers().contains(Modifier.STATIC)) {
                    continue;
                }
                if (member.getKind() == ElementKind.FIELD && member.getSimpleName().contentEquals(property)) {
                    member(member, member.asType());
                }
            }
            for (ExecutableElement method : ElementFilter.methodsIn(type.getEnclosedElements())) {
                if (!method.getModifiers().contains(Modifier.STATIC) && property.equals(propertyOf(method))) {
                    member(method, method.getReturnType());
                }
            }
            List<TypeMirror> supertypes = new ArrayList<>();
            supertypes.add(type.getSuperclass());
            supertypes.addAll(type.getInterfaces());
            for (TypeMirror supertype : supertypes) {
                if (supertype instanceof DeclaredType declared && declared.asElement() instanceof TypeElement element) {
                    property(element, property, seen);
                }
            }
        }

        /** The property {@code method} is the getter of, as a provider names it, or {@code null}. */
        private static String propertyOf(ExecutableElement method) {
            if (!method.getParameters().isEmpty()) {
                return null;
            }
            String name = method.getSimpleName().toString();
            TypeKind returned = method.getReturnType().getKind();
            if (name.startsWith("get") && name.length() > 3 && returned != TypeKind.VOID) {
                return Introspector.decapitalize(name.substring(3));
            }
            if (returned != TypeKind.BOOLEAN) {
                return null;
            }
            if (name.startsWith("has") && name.length() > 3) {
                return Introspector.decapitalize(name.substring(3));
            }
            return name.startsWith("is") && name.length() > 2 ? Introspector.decapitalize(name.substring(2)) : null;
        }

        /** The constraints a member declares, and those on its declared type's arguments. */
        private void member(Element member, TypeMirror type) {
            member.getAnnotationMirrors().forEach(this::annotation);
            typeArguments(type);
        }

        /** An array's component and a wildcard's bound are not container elements a provider validates. */
        private void typeArguments(TypeMirror type) {
            if (type instanceof DeclaredType declared) {
                for (TypeMirror argument : declared.getTypeArguments()) {
                    argument.getAnnotationMirrors().forEach(this::annotation);
                    typeArguments(argument);
                }
            }
        }

        private void annotation(AnnotationMirror mirror) {
            TypeElement type = (TypeElement) mirror.getAnnotationType().asElement();
            if (isConstraint(type)) {
                groups(mirror, type);
                return;
            }
            // X.List, and the container of an implicitly repeated constraint.
            for (var entry : mirror.getElementValues().entrySet()) {
                if (entry.getKey().getSimpleName().contentEquals("value")
                        && entry.getValue().getValue() instanceof List<?> values) {
                    for (Object value : values) {
                        if (((AnnotationValue) value).getValue() instanceof AnnotationMirror inner
                                && isConstraint((TypeElement) inner.getAnnotationType().asElement())) {
                            groups(inner, (TypeElement) inner.getAnnotationType().asElement());
                        }
                    }
                }
            }
        }

        private static boolean isConstraint(TypeElement annotation) {
            return annotation.getAnnotationMirrors().stream()
                    .anyMatch(each -> ((TypeElement) each.getAnnotationType().asElement()).getQualifiedName()
                            .contentEquals(CONSTRAINT));
        }

        private void groups(AnnotationMirror constraint, TypeElement type) {
            var groups = new LinkedHashMap<String, TypeElement>();
            for (var entry : constraint.getElementValues().entrySet()) {
                if (!entry.getKey().getSimpleName().contentEquals("groups")
                        || !(entry.getValue().getValue() instanceof List<?> values)) {
                    continue;
                }
                for (Object value : values) {
                    // javac gives a literal it cannot resolve as a string, or as a type of kind ERROR.
                    if (((AnnotationValue) value).getValue() instanceof DeclaredType group
                            && group.getKind() != TypeKind.ERROR) {
                        TypeElement element = (TypeElement) group.asElement();
                        groups.put(element.getQualifiedName().toString(), element);
                        uses.add(new Use(field, type, element));
                    } else {
                        unresolved = true;
                    }
                }
            }
            if (!groups.isEmpty() && !groups.keySet().equals(Set.of(DEFAULT))) {
                sets.putIfAbsent(Set.copyOf(groups.keySet()), List.copyOf(groups.values()));
            }
        }
    }
}
