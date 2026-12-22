package com.rey.modelquery.processor;

import com.rey.modelquery.annotations.Transient;
import java.util.HashSet;
import java.util.Set;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;

/**
 * {@code MQ3048} for a field a model inherits and would lose: only the model's own fields are read (R-PROC-49). A field
 * is lost when it carries a model-query annotation other than {@code @Transient}, or is named as an attribute of the
 * root, or as a field of the source the model reads.
 */
final class InheritedFieldChecks {

    private static final String ANNOTATIONS = Transient.class.getPackageName() + ".";

    private final EntityMetamodel metamodel;
    private final Set<String> compiled;

    /** {@code compiled} holds the names of the types this compilation has source for. */
    InheritedFieldChecks(EntityMetamodel metamodel, Set<String> compiled) {
        this.metamodel = metamodel;
        this.compiled = compiled;
    }

    void check(ModelDefinition model, Diagnostics diagnostics) {
        // A name the model declares itself, or a nearer base already declared, is settled.
        var seen = new HashSet<String>();
        model.fields().forEach(field -> seen.add(field.name()));
        for (TypeElement base = superclass(model.type()); base != null; base = superclass(base)) {
            for (VariableElement field : ElementFilter.fieldsIn(base.getEnclosedElements())) {
                String name = field.getSimpleName().toString();
                if (field.getModifiers().contains(Modifier.STATIC) || !seen.add(name)
                        || field.getAnnotation(Transient.class) != null
                        || !annotated(field) && !namesAttribute(model, name)) {
                    continue;
                }
                String owner = base.getSimpleName().toString();
                // A class file has no position to report on, so the model that inherits it is named instead.
                diagnostics.error(compiled(base) ? field : model.type(), DiagnosticCode.MQ3048, model.name() + "."
                        + name + ": inherited from " + owner + ", and a model never reads or writes an inherited "
                        + "field; declare " + name + " on " + model.name() + ", or annotate it @Transient on " + owner);
            }
        }
    }

    /**
     * Whether a superclass of {@code type} names no class yet: another processor may generate it in this round, and
     * until it does its fields can't be checked (D-107).
     */
    static boolean unresolvedBase(TypeElement type) {
        for (TypeElement each = type; each != null; each = superclass(each)) {
            if (each.getSuperclass().getKind() == TypeKind.ERROR) {
                return true;
            }
        }
        return false;
    }

    private static TypeElement superclass(TypeElement type) {
        TypeMirror superclass = type.getSuperclass();
        if (superclass.getKind() != TypeKind.DECLARED) {
            return null;
        }
        var element = (TypeElement) ((DeclaredType) superclass).asElement();
        return element.getQualifiedName().contentEquals("java.lang.Object") ? null : element;
    }

    private static boolean annotated(VariableElement field) {
        return field.getAnnotationMirrors().stream()
                .map(AnnotationMirror::getAnnotationType)
                .anyMatch(type -> ((TypeElement) type.asElement()).getQualifiedName().toString()
                        .startsWith(ANNOTATIONS));
    }

    private boolean namesAttribute(ModelDefinition model, String name) {
        return model.readsSource() ? model.sourceField(name) != null
                : metamodel.resolve(model.root(), name).attribute() != null;
    }

    private boolean compiled(TypeElement type) {
        Element top = type;
        while (top.getEnclosingElement() != null && top.getEnclosingElement().getKind() != ElementKind.PACKAGE) {
            top = top.getEnclosingElement();
        }
        return compiled.contains(((TypeElement) top).getQualifiedName().toString());
    }
}
