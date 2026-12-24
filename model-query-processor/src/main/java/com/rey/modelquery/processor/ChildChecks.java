package com.rey.modelquery.processor;

import com.rey.modelquery.annotations.Aggregate;
import com.rey.modelquery.annotations.Column;
import com.rey.modelquery.annotations.ExcludeFromDefaults;
import com.rey.modelquery.annotations.GroupBy;
import com.rey.modelquery.annotations.Join;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.Transient;
import com.rey.modelquery.annotations.Window;
import com.rey.modelquery.processor.ModelDefinition.ChildDefinition;
import com.rey.modelquery.processor.ModelDefinition.ModelField;
import java.lang.annotation.Annotation;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Types;

/**
 * The checks of a {@code @Child} field, {@code MQ3401} to {@code MQ3406} (processor/32 §1).
 *
 * @implSpec R-FCH-03, R-FCH-14, R-PROC-20
 */
final class ChildChecks {

    // The rest are refused by their own checks: @Computed (MQ3019), @Selected (MQ3021), @Discriminator and
    // @Subtype (MQ3034, MQ3043), @Depth (MQ3037), @SourceColumn (MQ3044) and @ExcludeFromInserts (MQ3506).
    private static final List<Class<? extends Annotation>> EXCLUSIVE = List.of(Join.class, Transient.class,
            Aggregate.class, GroupBy.class, Column.class, PrimaryKey.class, ExcludeFromDefaults.class, Window.class);

    private final Types types;
    private final EntityMetamodel metamodel;
    private final NestedModels nestedModels;

    ChildChecks(Types types, EntityMetamodel metamodel, NestedModels nestedModels) {
        this.types = types;
        this.metamodel = metamodel;
        this.nestedModels = nestedModels;
    }

    /**
     * {@code MQ3401} for the field's type, the annotations beside {@code @Child}, an update model or {@code through}
     * with {@code foreignKey}, {@code MQ3405} for a {@code List} child without {@code foreignKey} or {@code through},
     * or without {@code @PrimaryKey}, {@code MQ3402} and {@code MQ3404} for each side's path, {@code MQ3403} for two
     * sides of different types, and {@code MQ3406} for a {@code through} child (R-FCH-14).
     */
    void check(ModelDefinition model, ModelField field, Diagnostics diagnostics) {
        String where = model.name() + "." + field.name() + ": ";
        if (model.updateModel()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3401,
                    where + "@Child isn't allowed on @UpdateModel; an update writes columns and loads no children");
            return;
        }
        for (Class<? extends Annotation> annotation : EXCLUSIVE) {
            if (field.element().getAnnotation(annotation) != null) {
                diagnostics.error(field.element(), DiagnosticCode.MQ3401,
                        where + "@Child can't be combined with @" + annotation.getSimpleName());
            }
        }
        // A fetch plan passes no SourceQuery, so a child rooted at a source can't load (MQ3039, R-SRC-10). A parent
        // rooted at a source is legal: its @Child's parent-side key names one of the source's fields, which its
        // parent rows read over the CTE (api/17 R-SRC-10).
        ModelDefinition child = nestedModels.child(field);
        if (field.child().correlated()) {
            checkCorrelated(model, field, child, where, diagnostics);
            return;
        }
        if (child != null && child.readsSource()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3039, where + child.name() + ".root is "
                    + child.source().name() + ", a @SourceModel; a "
                    + childKind(field.child()) + " has no source to pass it");
            return;
        }
        ChildKey.Through elements = ChildKey.elementsOf(metamodel, model, field);
        if (elements != null && (child == null || child.elementModel()
                || elements.elements().elements().embeddable()
                || field.child().map())) {
            checkValueChild(model, field, child, elements, where, diagnostics);
            return;
        }
        if (child != null && child.elementModel()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3407, where
                    + "an @ElementModel is only valid as an element collection value child");
            return;
        }
        if (child == null && !field.child().through().isEmpty() && model.readsSource()) {
            // No entity root to find an element collection on, so the field can't be told a value child (R-FCH-19).
            sourceRooted(model, field, where, diagnostics);
            return;
        }
        if (field.child().map()) {
            if (!field.child().through().isEmpty()) {
                EntityMetamodel.Walk walk = metamodel.walk(model.root(), field.child().through());
                if (!walk.steps().isEmpty()) {
                    EntityAttribute last = walk.steps().get(walk.steps().size() - 1).attribute();
                    if (isMap(last.type())) {
                        String targetModel = child != null ? child.name()
                                : field.child().model() != null ? ModelValidator.display(field.child().model()) : "Row";
                        diagnostics.error(field.element(), DiagnosticCode.MQ3408, where + "through '"
                                + field.child().through() + "' ends at the Map association '" + last.name()
                                + "'; use @Child(through = \"" + field.child().through() + "\") List<"
                                + targetModel + "> instead");
                        return;
                    }
                }
            }
            diagnostics.error(field.element(), DiagnosticCode.MQ3401, where + "@Child needs a List or Optional of a "
                    + "model annotated @QueryModel or bound by @BindQueryModel in this compilation, found "
                    + ModelValidator.display(field.type()));
            return;
        }
        if (child != null && field.child().set()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3401, where + "@Child of a model needs a List or "
                    + "Optional, found " + ModelValidator.display(field.type()) + "; a Set holds the values of an "
                    + "element collection");
            return;
        }
        if (child != null && checkChildJoins(field, child, where, new HashSet<>(), diagnostics)) {
            return;
        }
        if (child == null && model.origin() != model.type() && field.child().model() != null
                && !nestedModels.isModel((TypeElement) ((DeclaredType) field.child().model()).asElement())) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3026,
                    where + ModelValidator.unbound(model, field.child().model()));
            return;
        }
        if (child == null) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3401, where + "@Child needs a List or Optional of a "
                    + "model annotated @QueryModel or bound by @BindQueryModel in this compilation, found "
                    + ModelValidator.display(field.type()));
            return;
        }
        ChildDefinition definition = field.child();
        boolean through = !definition.through().isEmpty();
        if (through && !definition.foreignKey().isEmpty()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3401, where + "@Child takes foreignKey or through, "
                    + "not both; through matches the child on the parent's @Id read along the path");
            return;
        }
        if (definition.toMany() && !through && definition.foreignKey().isEmpty()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3405, where + "a List @Child needs foreignKey, the "
                    + "attribute of " + child.root().getSimpleName() + " that holds the parent's key");
        }
        if (definition.toMany() && child.keys().isEmpty()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3405, where + "a List @Child needs a @PrimaryKey on "
                    + child.name() + ", which orders and deduplicates its rows");
        }
        ChildKey key = side(model, definition.key(), "key", where, field, diagnostics);
        if (through) {
            checkThrough(model, child, field, key, where, diagnostics);
            return;
        }
        ChildKey foreignKey = definition.toMany() && definition.foreignKey().isEmpty()
                ? null : side(child, definition.foreignKey(), "foreignKey", where, field, diagnostics);
        if (key != null && foreignKey != null && !types.isSameType(key.type(), foreignKey.type())) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3403, where
                    + "key " + ModelValidator.display(key.type()) + " " + key.path() + " and foreignKey "
                    + ModelValidator.display(foreignKey.type()) + " " + foreignKey.path() + " differ");
        }
    }

    /**
     * {@code MQ3406} for a {@code through} path that fails or ends at another type than the child's root, a key that
     * is not the parent root's one {@code @Id}, or a grouped child model; {@code MQ3405} for an {@code Optional}
     * child whose path crosses a collection, without the {@code @PrimaryKey} that deduplicates its rows.
     */
    private void checkThrough(ModelDefinition model, ModelDefinition child, ModelField field, ChildKey key,
            String where, Diagnostics diagnostics) {
        String path = field.child().through();
        if (model.readsSource()) {
            sourceRooted(model, field, where, diagnostics);
            return;
        }
        ChildKey.Through through = ChildKey.through(metamodel, model.root(), path);
        if (through.problem() != null) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3406, where + "through '" + path + "' "
                    + through.problem());
        } else if (through.elements() != null) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3406, where + "through '" + path + "' ends at the "
                    + "element collection '" + through.elements().name() + "', not at " + child.root().getSimpleName()
                    + ", the root of " + child.name() + "; a value child is a List or Set of its element type");
        } else if (!types.isSameType(through.target().asType(), child.root().asType())) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3406, where + "through '" + path + "' ends at "
                    + through.target().getSimpleName() + ", not at " + child.root().getSimpleName() + ", the root of "
                    + child.name());
        } else if (!field.child().toMany() && through.crossesCollection() && child.keys().isEmpty()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3405, where + "an Optional @Child through a "
                    + "collection needs a @PrimaryKey on " + child.name() + ", which deduplicates its rows");
        }
        Set<String> ids = metamodel.id(model.root()).attributes();
        if (key != null && (!key.joins().isEmpty() || ids.size() != 1 || !ids.contains(key.attribute()))) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3406, where + "key '" + key.path() + "' is not the "
                    + "single @Id of " + model.root().getSimpleName() + ", which a through child is matched on");
        }
        if (child.fields().stream().anyMatch(column -> column.groupBy() || column.aggregate() != null)) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3406, where + child.name() + " is grouped, and a "
                    + "through child can't be: its rows would have to be grouped by the parent's key too");
        }
    }

    /**
     * The checks of a correlated child, made instead of the keyed ones, which would infer a key or a through path
     * (R-FCH-25): {@code MQ3409} for {@code key}, {@code foreignKey} or {@code through} beside {@code correlated}, a
     * child model without a {@code @PrimaryKey} or grouped, or a parent rooted at a {@code @SourceModel} or without one
     * plain {@code @Id}; {@code MQ3401} for a field that is not a {@code List} or {@code Optional} of a query model;
     * {@code MQ3039} for a child rooted at or joining a source; {@code MQ3026} for an unbound child of a bound model.
     */
    private void checkCorrelated(ModelDefinition model, ModelField field, ModelDefinition child, String where,
            Diagnostics diagnostics) {
        ChildDefinition definition = field.child();
        if (!definition.key().isEmpty() || !definition.foreignKey().isEmpty() || !definition.through().isEmpty()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3409, where + "@Child(correlated = true) takes no "
                    + "key, foreignKey or through; the fetch plan's correlation matches the children");
        } else if (child == null && model.origin() != model.type() && definition.model() != null
                && definition.model().getKind() == TypeKind.DECLARED
                && !nestedModels.isModel((TypeElement) ((DeclaredType) definition.model()).asElement())) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3026,
                    where + ModelValidator.unbound(model, definition.model()));
        } else if (child == null || child.elementModel() || definition.set() || definition.map()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3401, where + "@Child(correlated = true) needs a List "
                    + "or Optional of a model annotated @QueryModel or bound by @BindQueryModel in this compilation, "
                    + "found " + ModelValidator.display(field.type()));
        } else if (child.keys().isEmpty() || child.grouped()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3409, where + child.name() + (child.grouped()
                    ? " is grouped, and a correlated child can't be: its rows are deduplicated per parent"
                    : " has no @PrimaryKey, which a correlated child's rows are deduplicated and ordered by"));
        } else if (model.readsSource()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3409, where + model.name() + " is rooted at "
                    + model.source().name() + ", a @SourceModel; a correlated child needs the parent's entity root "
                    + "to correlate on");
        } else if (correlatedParentKey(model, field, where, diagnostics)) {
            if (child.readsSource()) {
                diagnostics.error(field.element(), DiagnosticCode.MQ3039, where + child.name() + ".root is "
                        + child.source().name() + ", a @SourceModel; a "
                        + childKind(field.child()) + " has no source to pass it");
            } else {
                checkChildJoins(field, child, where, new HashSet<>(), diagnostics);
            }
        }
    }

    /**
     * Whether {@code model}'s root has the single plain {@code @Id} a correlated child's rows are grouped by, read raw
     * (D-100); else {@code MQ3409}: a composite or embedded id, or a derived (association-valued) one, has no raw
     * value to bind.
     */
    private boolean correlatedParentKey(ModelDefinition model, ModelField field, String where,
            Diagnostics diagnostics) {
        EntityMetamodel.Id id = metamodel.id(model.root());
        String entity = model.root().getSimpleName().toString();
        if (id.attributes().size() != 1 || !id.components().isEmpty()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3409, where + entity + " has "
                    + (id.attributes().isEmpty() ? "no @Id" : "the composite id " + id.label()) + ", and a correlated "
                    + "child needs the parent's single @Id");
            return false;
        }
        String attribute = id.attributes().iterator().next();
        if (ChildKey.of(metamodel, types, model.root(), attribute).code() != null) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3409, where + entity + "'s @Id '" + attribute
                    + "' is not a basic attribute (a derived id is an association), and a correlated child needs "
                    + "one it can read raw");
            return false;
        }
        return true;
    }

    /** {@code MQ3406} for a {@code through} child of {@code model}, rooted at a source: no entity to join along. */
    private static void sourceRooted(ModelDefinition model, ModelField field, String where, Diagnostics diagnostics) {
        diagnostics.error(field.element(), DiagnosticCode.MQ3406, where + "through '" + field.child().through()
                + "' needs an entity root to join along, and " + model.name() + " is rooted at "
                + model.source().name() + ", a @SourceModel; use foreignKey");
    }

    /** {@code MQ3002} for an element or key type of {@code collection} the processor can't read (INV-3, D-260). */
    private static void unreadable(ModelField field, String where, String collection, String what,
            Diagnostics diagnostics) {
        diagnostics.error(field.element(), DiagnosticCode.MQ3002, where + "can't read the " + what + " type of "
                + collection + "; declare it generically or set @ElementCollection(targetClass)");
    }

    /**
     * The checks of a value child, whose {@code through} path ends or fails at an element collection (R-FCH-19):
     * {@code MQ3401} with {@code foreignKey}, {@code MQ3406} for the path, a composite {@code @Id}, or a key that
     * is not it (R-FCH-19, R-FCH-20), {@code MQ3407} for a field that is not a {@code List} or {@code Set} or
     * elements that are not basic, and {@code MQ3002} for an element type the field doesn't hold (INV-3). It needs no
     * {@code @PrimaryKey}: its rows are a bag, and an empty {@code key} defaults to the root's single {@code @Id}.
     */
    private void checkValueChild(ModelDefinition model, ModelField field, ModelDefinition child,
            ChildKey.Through through, String where,
            Diagnostics diagnostics) {
        ChildDefinition definition = field.child();
        String path = "through '" + definition.through() + "' ";
        if (!definition.foreignKey().isEmpty()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3401, where + "@Child takes foreignKey or through, "
                    + "not both; through matches the child on the parent's @Id read along the path");
            return;
        }
        if (through.problem() != null) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3406, where + path + through.problem());
            return;
        }
        EntityAttribute.Elements elements = through.elements().elements();
        String collection = "the element collection '" + through.elements().name() + "'";
        if (elements.map()) {
            if (elements.keyEntity() || elements.keyEmbeddable()) {
                diagnostics.error(field.element(), DiagnosticCode.MQ3408, where + path + "ends at " + collection
                        + ", whose key is " + ModelValidator.display(elements.key())
                        + (elements.keyEntity() ? ", an entity" : ", an @Embeddable")
                        + "; a map child key must be basic");
                return;
            }
            if (!definition.map()) {
                diagnostics.error(field.element(), DiagnosticCode.MQ3407, where + path + "ends at " + collection
                        + ", a Map, which a List or Set value child can't hold");
                return;
            }
            if (elements.key() == null) {
                unreadable(field, where, collection, "key", diagnostics);
            } else if (!types.isSameType(ProcessorTypes.boxed(types, definition.keyType()), elements.key())) {
                diagnostics.error(field.element(), DiagnosticCode.MQ3002, where
                        + ModelValidator.display(field.type()) + " has key "
                        + ModelValidator.display(definition.keyType()) + ", and " + collection + " has key "
                        + ModelValidator.display(elements.key()));
            }
            if (elements.embeddable()) {
                if (child == null || !child.elementModel()
                        || !types.isSameType(child.root().asType(), elements.element())) {
                    diagnostics.error(field.element(), DiagnosticCode.MQ3407, where + path + "ends at " + collection
                            + " of @Embeddable " + ModelValidator.display(elements.element())
                            + "; use an @ElementModel of that embeddable as the map value");
                    return;
                }
            } else if (child != null && child.elementModel()) {
                diagnostics.error(field.element(), DiagnosticCode.MQ3407, where
                        + "an @ElementModel is only valid as an embeddable element collection value child");
                return;
            } else if (elements.element() == null) {
                unreadable(field, where, collection, "element", diagnostics);
            } else if (!types.isSameType(ProcessorTypes.boxed(types, definition.model()), elements.element())) {
                diagnostics.error(field.element(), DiagnosticCode.MQ3002, where
                        + ModelValidator.display(field.type()) + " holds "
                        + ModelValidator.display(definition.model()) + ", and " + collection + " holds "
                        + ModelValidator.display(elements.element()));
            }
        } else {
            if (definition.map()) {
                diagnostics.error(field.element(), DiagnosticCode.MQ3407, where + path + "ends at " + collection
                        + ", and a value child is a List or Set of its element type, found "
                        + ModelValidator.display(field.type()));
                return;
            }
            if (!definition.toMany() || definition.model() == null) {
                diagnostics.error(field.element(), DiagnosticCode.MQ3407, where + path + "ends at " + collection
                        + ", and a value child is a List or Set of its element type, found "
                        + ModelValidator.display(field.type()));
                return;
            }
            if (elements.embeddable()) {
                if (definition.set() || child == null || !child.elementModel()
                        || !types.isSameType(child.root().asType(), elements.element())) {
                    diagnostics.error(field.element(), DiagnosticCode.MQ3407, where + path + "ends at " + collection
                            + " of @Embeddable " + ModelValidator.display(elements.element())
                            + "; use a List of an @ElementModel of that embeddable");
                    return;
                }
            } else if (child != null && child.elementModel()) {
                diagnostics.error(field.element(), DiagnosticCode.MQ3407, where
                        + "an @ElementModel is only valid as an embeddable element collection value child");
                return;
            } else if (elements.element() == null) {
                unreadable(field, where, collection, "element", diagnostics);
            } else if (!types.isSameType(definition.model(), elements.element())) {
                diagnostics.error(field.element(), DiagnosticCode.MQ3002, where + ModelValidator.display(field.type())
                        + " holds " + ModelValidator.display(definition.model()) + ", and " + collection + " holds "
                        + ModelValidator.display(elements.element()));
            }
        }
        EntityMetamodel.Id id = metamodel.id(model.root());
        Set<String> ids = id.attributes();
        if (ids.size() > 1 || !id.components().isEmpty()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3406, where + model.root().getSimpleName() + " has a "
                    + "composite id, and a value child is matched on the parent's single @Id");
            return;
        }
        ChildKey key = side(model, ChildKey.valueKey(metamodel, model, definition), "key", where, field, diagnostics);
        if (key != null && (!key.joins().isEmpty() || !ids.contains(key.attribute()))) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3406, where + "key '" + key.path() + "' is not the "
                    + "single @Id of " + model.root().getSimpleName() + ", which a through child is matched on");
        }
    }

    /**
     * One side of the match laid out on {@code owner}'s root, or {@code null} once reported: the path written, else
     * {@code owner}'s {@code @PrimaryKey} attribute.
     */
    private ChildKey side(ModelDefinition owner, List<String> paths, String side, String where, ModelField field,
            Diagnostics diagnostics) {
        String oneEach = "@Child takes one key attribute each side; ";
        if (paths.size() > 1) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3404,
                    where + oneEach + side + " names " + paths.size());
            return null;
        }
        List<ModelField> keys = owner.keys();
        if (paths.isEmpty() && keys.isEmpty()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3402,
                    where + owner.name() + " has no @PrimaryKey for " + side + " to default to; set " + side);
            return null;
        }
        if (paths.isEmpty() && keys.size() > 1) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3404, where + oneEach + side + " defaults to "
                    + owner.name() + "'s @PrimaryKey, which has " + keys.size());
            return null;
        }
        ChildKey laid = ChildKey.of(metamodel, types, owner, paths);
        // A @PrimaryKey column whose path does not resolve is reported on its own field (MQ3001).
        if (laid.code() == DiagnosticCode.MQ3402 && !paths.isEmpty()) {
            diagnostics.error(field.element(), laid.code(), where + laid.problem());
        } else if (laid.code() == DiagnosticCode.MQ3404) {
            diagnostics.error(field.element(), laid.code(), where + oneEach + side + " " + laid.problem());
        }
        if (laid.code() == null && side.equals("key")
                && laid.joins().stream().anyMatch(ChildKey.Join::collection)) {
            // A parent row per element: on the child side the rows are matched per (key, child) instead.
            diagnostics.error(field.element(), DiagnosticCode.MQ3402, where + "key '" + laid.path()
                    + "' crosses a collection, which gives the parent a row per element; name a single-valued "
                    + "attribute, or put the collection in the child's foreignKey");
            return null;
        }
        return laid.code() == null ? laid : null;
    }

    private static String childKind(ChildDefinition child) {
        if (child.correlated()) {
            return "correlated child";
        }
        return child.through().isEmpty() ? "keyed child" : "through child";
    }

    private boolean checkChildJoins(
            ModelField field, ModelDefinition current, String where, Set<TypeElement> seen,
            Diagnostics diagnostics) {
        if (current == null || !seen.add(current.type())) {
            return false;
        }
        if (!current.joinSources().isEmpty()) {
            diagnostics.error(field.element(), DiagnosticCode.MQ3039, where + current.name() + " joins "
                    + current.joinSources().stream().map(join -> "'" + join.name() + "'")
                            .collect(Collectors.joining(", "))
                    + ", a @SourceModel; a "
                    + childKind(field.child()) + " has no source to pass it");
            return true;
        }
        for (ModelField join : current.joins()) {
            ModelDefinition nested = nestedModels.of(join);
            if (nested != null && checkChildJoins(field, nested, where, seen, diagnostics)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMap(TypeMirror type) {
        return type instanceof DeclaredType dt
                && ((TypeElement) dt.asElement()).getQualifiedName().contentEquals("java.util.Map");
    }
}
