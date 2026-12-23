package com.rey.modelquery.processor;

import com.rey.modelquery.annotations.ElementModel;
import com.rey.modelquery.annotations.QueryModel;
import com.rey.modelquery.processor.JoinedTable.JoinedColumn;
import com.rey.modelquery.processor.ModelBindings.Binding;
import com.rey.modelquery.processor.ModelDefinition.Kind;
import com.rey.modelquery.processor.ModelDefinition.ModelField;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;

/**
 * Reads the models that {@code @Join} fields nest and {@code @Child} fields hold, and lays out the constants an outer
 * model derives from nested ones. Such a model is read from its own fields and its QModel is only named, never looked
 * up, so the order in which models are processed does not matter (R-GEN-04, D-39). A nested model is one annotated
 * {@code @QueryModel}, or one a {@code @BindQueryModel} of the compilation binds, whose QModel is named in the
 * binding's package (R-PROC-31).
 */
final class NestedModels {

    private static final String ANNOTATIONS = QueryModel.class.getPackageName() + ".";

    private final QueryModelReader reader;
    private final Map<String, Binding> bound;
    private final Map<TypeElement, ModelDefinition> read = new HashMap<>();

    /**
     * @param bound the query bindings of the compilation, this round's and earlier ones', by the qualified name of the
     *     model each binds; the first binding of a model, which {@code MQ3023} reports when there are more
     */
    NestedModels(QueryModelReader reader, Map<String, Binding> bound) {
        this.reader = reader;
        this.bound = bound;
    }

    /**
     * The model {@code join} nests, or {@code null} when its field is not an {@code Optional} of a nested model. The
     * model may be a source of this compilation or a class on its classpath: a class file keeps the fields, record
     * components and {@code CLASS}-retained annotations that are read here (D-45).
     */
    ModelDefinition of(ModelField join) {
        return join.join().nested() == null ? null
                : model((TypeElement) ((DeclaredType) join.join().nested()).asElement());
    }

    /**
     * The model a {@code @Child} field holds, or {@code null} when its field is not a {@code List} or
     * {@code Optional} of a nested model; read as {@link #of} reads a nested model (D-45).
     */
    ModelDefinition child(ModelField child) {
        return child.child().model() == null ? null
                : model((TypeElement) ((DeclaredType) child.child().model()).asElement());
    }

    /** Whether {@code type} is annotated {@code @QueryModel} or bound by a {@code @BindQueryModel} (R-PROC-31). */
    boolean isModel(TypeElement type) {
        return type.getAnnotation(QueryModel.class) != null || type.getAnnotation(ElementModel.class) != null
                || bound.containsKey(type.getQualifiedName().toString());
    }

    /**
     * The nested model {@code type}, read through its own annotation, which wins over a binding, or its binding; or
     * {@code null} when it is neither, or its {@code root} names no class yet.
     */
    private ModelDefinition model(TypeElement type) {
        if (type.getAnnotation(QueryModel.class) != null) {
            return read.computeIfAbsent(type, reader::read);
        }
        if (type.getAnnotation(ElementModel.class) != null) {
            return read.computeIfAbsent(type, each -> reader.read(each, Kind.ELEMENT));
        }
        Binding binding = bound.get(type.getQualifiedName().toString());
        return binding == null ? null : read.computeIfAbsent(type,
                each -> reader.read(each, Kind.QUERY, binding.annotation(), binding.origin()));
    }

    /**
     * The first class {@code model}'s validity reads that does not exist yet, or {@code null} when every one does
     * (D-107): a class literal of its annotations, its root, a source model it reads or a model it nests, at any depth.
     * A literal that names a class of the wrong kind is resolved, and reported by its own check.
     */
    Unresolved unresolved(ModelDefinition model) {
        return unresolved(model.type(), model, new HashSet<>());
    }

    /**
     * A class literal or a model's root that names no class yet.
     *
     * @param owner the model that names it
     * @param member the annotation member that names it, as a message words it
     * @param nested whether {@code owner} is a model that another nests, rather than a source model another reads
     */
    record Unresolved(TypeElement owner, String member, boolean nested) {
    }

    private Unresolved unresolved(TypeElement type, ModelDefinition model, Set<TypeElement> seen) {
        if (!seen.add(type)) {
            return null;
        }
        var annotated = new ArrayList<Element>(List.of(type));
        annotated.addAll(ElementFilter.fieldsIn(type.getEnclosedElements()));
        var mirrors = new ArrayList<AnnotationMirror>();
        annotated.forEach(element -> mirrors.addAll(element.getAnnotationMirrors()));
        Binding binding = bound.get(type.getQualifiedName().toString());
        if (binding != null) {
            mirrors.add(binding.annotation());
        }
        var named = new ArrayList<TypeElement>();
        for (AnnotationMirror mirror : mirrors) {
            String member = unresolvedLiteral(mirror, named);
            if (member != null) {
                return new Unresolved(type, member, false);
            }
        }
        named.add(model.root());
        // A shape and a joined source are read for this model's checks, and so is a source model it is rooted at.
        for (TypeElement read : named) {
            if (QueryModelReader.isSourceModel(read)) {
                Unresolved found = below(read, false, seen);
                if (found != null) {
                    return found;
                }
            }
        }
        for (ModelField field : model.fields()) {
            TypeMirror nested = field.join() != null ? field.join().nested()
                    : field.child() != null ? field.child().model() : null;
            if (nested instanceof DeclaredType declared && declared.asElement() instanceof TypeElement below
                    && isModel(below)) {
                Unresolved found = below(below, true, seen);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private Unresolved below(TypeElement type, boolean nested, Set<TypeElement> seen) {
        // A source model is read here only: it is no model a @Join or @Child may nest (MQ3005, MQ3401).
        boolean source = QueryModelReader.isSourceModel(type) && type.getAnnotation(QueryModel.class) == null
                && type.getAnnotation(ElementModel.class) == null;
        ModelDefinition model = source ? reader.read(type, Kind.SOURCE) : model(type);
        if (model == null) {
            return new Unresolved(type, "root", nested);
        }
        Unresolved found = unresolved(type, model, seen);
        return found == null || !found.owner().equals(type) ? found
                : new Unresolved(type, found.member(), nested);
    }

    /**
     * The member of a model-query annotation, {@code mirror} or one inside it, whose class literal names no class, or
     * {@code null}. Adds to {@code named} the classes the others name.
     */
    private static String unresolvedLiteral(AnnotationMirror mirror, List<TypeElement> named) {
        Element annotation = mirror.getAnnotationType().asElement();
        if (!((TypeElement) annotation).getQualifiedName().toString().startsWith(ANNOTATIONS)) {
            return null;
        }
        for (var entry : mirror.getElementValues().entrySet()) {
            String member = entry.getKey().getSimpleName().toString();
            String declared = entry.getKey().getReturnType().toString();
            Object written = entry.getValue().getValue();
            List<?> values = written instanceof List<?> list
                    ? list.stream().map(each -> ((AnnotationValue) each).getValue()).toList() : List.of(written);
            for (Object value : values) {
                if (value instanceof AnnotationMirror inner) {
                    String found = unresolvedLiteral(inner, named);
                    if (found != null) {
                        return found;
                    }
                } else if (declared.startsWith("java.lang.Class")) {
                    // javac gives a literal it cannot resolve as a string, or as a type of kind ERROR.
                    if (!(value instanceof TypeMirror literal) || literal.getKind() == TypeKind.ERROR) {
                        String simple = annotation.getSimpleName().toString();
                        return simple.endsWith("Model") && (member.equals("root") || member.equals("shape"))
                                ? member : "@" + simple + " " + member;
                    }
                    if (literal instanceof DeclaredType type) {
                        named.add((TypeElement) type.asElement());
                    }
                }
            }
        }
        return null;
    }

    /** Every join of {@code model}, its own and those below them; the joins must not form a cycle. */
    List<JoinedTable> tables(ModelDefinition model) {
        var tables = new ArrayList<JoinedTable>();
        for (ModelField join : model.joins()) {
            ModelDefinition nested = of(join);
            if (nested != null) {
                tables.addAll(tables(model, join, nested));
            }
        }
        return tables;
    }

    /** The join {@code join} of {@code model} makes to {@code nested}, then the joins of {@code nested} under it. */
    List<JoinedTable> tables(ModelDefinition model, ModelField join, ModelDefinition nested) {
        String prefix = join.join().prefix();
        var tables = new ArrayList<JoinedTable>();
        var entityJoin = join.join().entityJoin().isEmpty() ? null
                : model.entityJoin(join.join().entityJoin());
        String joinType = entityJoin != null ? entityJoin.kind() : join.join().type();
        TypeElement parentEntity = entityJoin != null ? nested.root()
                : EntityMetamodel.treatedRoot(model.root(), join.join().treat());
        String attributes = entityJoin != null ? "#entityJoin:" + join.name() : join.join().attribute();
        tables.add(new JoinedTable(
                join, nested, prefix, null, join.name(), attributes,
                parentEntity, nested.root(), joinType,
                nested.columns().stream()
                        .map(column -> new JoinedColumn(prefix + "_" + column.constant(), column.type(),
                                join.name() + "." + column.name(), nested, column))
                        .toList(), model, join));
        for (JoinedTable below : tables(nested)) {
            tables.add(new JoinedTable(
                    join, nested, prefix + "_" + below.prefix(),
                    below.parent() == null ? prefix : prefix + "_" + below.parent(),
                    join.name() + "." + below.path(), attributes + "." + below.attributes(),
                    below.parentEntity(), below.entity(), below.joinType(),
                    below.columns().stream()
                            .map(column -> new JoinedColumn(prefix + "_" + column.constant(), column.type(),
                                    join.name() + "." + column.path(), column.owner(), column.field()))
                            .toList(), below.owner(), below.declaration()));
        }
        return tables;
    }
}
