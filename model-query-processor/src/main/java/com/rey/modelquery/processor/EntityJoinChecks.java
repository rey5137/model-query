package com.rey.modelquery.processor;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.processor.ModelDefinition.EntityJoinDefinition;
import com.rey.modelquery.processor.ModelDefinition.EntityJoinOn;
import com.rey.modelquery.processor.StoredForms.Side;
import java.util.HashSet;
import java.util.Set;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.util.Types;

/**
 * Entity joins compare a source field, or a column of the root or of an entity join declared before them, with every
 * basic id attribute (R-PROC-46, D-215).
 */
final class EntityJoinChecks {

    private final Types types;
    private final EntityMetamodel metamodel;
    private final StoredForms storedForms;
    private final BuiltInConverters builtIns;
    @Incubating
    private final EntityKeyDiscovery keys;

    EntityJoinChecks(Types types, EntityMetamodel metamodel, BuiltInConverters builtIns, EntityKeyDiscovery keys,
            StoredForms storedForms) {
        this.storedForms = storedForms;
        this.types = types;
        this.metamodel = metamodel;
        this.builtIns = builtIns;
        this.keys = keys;
    }

    boolean check(ModelDefinition model, Diagnostics diagnostics) {
        var names = new HashSet<String>();
        for (var source : model.joinSources()) {
            names.add(source.name());
        }
        for (var join : model.entityJoins()) {
            if (!model.queryModel() || model.readsSource()) {
                error(model, join.name(), "@JoinEntity needs a @QueryModel rooted at an entity", diagnostics);
            }
            if (!SourceVersion.isIdentifier(join.name()) || SourceVersion.isKeyword(join.name())) {
                error(model, join.name(), "name must be a Java identifier", diagnostics);
            }
            if (!names.add(join.name())) {
                error(model, join.name(), "duplicate join name", diagnostics);
            }
            checkJoin(model, join, diagnostics);
        }
        for (var field : model.fields()) {
            if (field.entityJoin().isEmpty()) {
                continue;
            }
            if (field.treat() != null) {
                error(model, field.entityJoin(), "treat cannot be combined with entityJoin", diagnostics);
            }
            if (field.primaryKey()) {
                error(model, field.entityJoin(), "@PrimaryKey is forbidden on a joined-entity column", diagnostics);
            }
            if (field.join() != null) {
                error(model, field.entityJoin(), "a nested @Join on a joined entity is forbidden", diagnostics);
            }
            checkPath(model, field.entityJoin(), field.attribute(), diagnostics);
        }
        for (var field : model.aggregates()) {
            var aggregate = field.aggregate();
            if (!aggregate.entityJoin().isEmpty()) {
                if (aggregate.expression() != null) {
                    diagnostics.error(field.element(), DiagnosticCode.MQ3046, model.name() + "." + field.name()
                            + ": @Aggregate entityJoin cannot be combined with expression");
                    continue;
                }
                if (checkPath(model, aggregate.entityJoin(), aggregate.attribute(), diagnostics)) {
                    for (String entry : aggregate.orderBy()) {
                        var order = ModelDefinition.AggregateOrder.parse(entry);
                        if (order != null) {
                            checkPath(model, aggregate.entityJoin(), order.path(), diagnostics);
                        }
                    }
                }
            }
        }
        for (var column : model.filterColumns()) {
            if (!column.entityJoin().isEmpty()) {
                if (column.treat() != null) {
                    error(model, column.entityJoin(), "treat cannot be combined with entityJoin", diagnostics);
                }
                checkPath(model, column.entityJoin(), column.path(), diagnostics);
            }
        }
        return !diagnostics.hasErrors();
    }

    private void checkJoin(ModelDefinition model, EntityJoinDefinition join, Diagnostics diagnostics) {
        if (!(join.entity() instanceof DeclaredType declared)
                || !QueryModelReader.isEntity((TypeElement) declared.asElement())) {
            error(model, join.name(), "entity must name a JPA @Entity", diagnostics);
            return;
        }
        TypeElement entity = (TypeElement) declared.asElement();
        // Each pair names exactly one of field and column, and all pairs name the same one (R-SRC-25).
        boolean fields = false;
        boolean columns = false;
        boolean shapeOk = true;
        boolean key = join.keyJoin();
        if (!key && !join.uniqueness().isEmpty()) {
            error(model, join.name(), "uniqueness requires key pairs", diagnostics);
            shapeOk = false;
        }
        if (!key && join.keyValidationWritten()) {
            error(model, join.name(), "keyValidation requires key pairs", diagnostics);
            shapeOk = false;
        }
        if (key && join.keyValidation().size() != 1) {
            error(model, join.name(), "keyValidation must name exactly one of CHECK or TRUST", diagnostics);
            shapeOk = false;
        }
        for (var pair : join.on()) {
            boolean field = !pair.field().isEmpty();
            boolean column = !pair.column().isEmpty();
            if (field == column) {
                error(model, join.name(), "each on(...) pair names exactly one of field and column", diagnostics);
                shapeOk = false;
            }
            fields |= field;
            columns |= column;
            if (key && (pair.attribute().isEmpty() || !pair.id().isEmpty())) {
                error(model, join.name(), "key pairs must name attribute only; a join cannot mix id and key pairs",
                        diagnostics);
                shapeOk = false;
            }
        }
        if (fields && columns) {
            error(model, join.name(), "on(...) pairs mix a joined source's fields with the root's columns",
                    diagnostics);
            shapeOk = false;
        }
        var sourceJoin = join.source().isEmpty() ? null
                : model.joinSources().stream().filter(source -> source.name().equals(join.source()))
                        .findFirst().orElse(null);
        // A @JoinSource whose model failed to resolve is reported by that model's own error.
        if (!join.source().isEmpty() && sourceJoin == null) {
            error(model, join.name(), "source '" + join.source() + "' must name a @JoinSource of this model",
                    diagnostics);
        }
        if (columns && !join.source().isEmpty()) {
            error(model, join.name(), "a column anchor takes no source; name source only with field pairs",
                    diagnostics);
            shapeOk = false;
        }
        if (fields && join.source().isEmpty()) {
            error(model, join.name(), "a field anchor needs a source naming a @JoinSource", diagnostics);
            shapeOk = false;
        }
        if (!shapeOk) {
            return;
        }
        var id = metamodel.id(entity);
        Set<String> required = id.components().isEmpty() ? id.attributes() : id.components();
        var paired = new HashSet<String>();
        for (var pair : join.on()) {
            String path = key ? pair.attribute() : pair.id();
            if (!key && path.isEmpty() && id.components().isEmpty() && required.size() == 1) {
                path = required.iterator().next();
            }
            var walk = metamodel.walk(entity, path);
            boolean basic = walk.problem() == null && !walk.steps().isEmpty()
                    && walk.steps().get(walk.steps().size() - 1).attribute().kind() == EntityAttribute.Kind.BASIC
                    && walk.steps().subList(0, walk.steps().size() - 1).stream()
                            .allMatch(step -> step.attribute().kind() == EntityAttribute.Kind.EMBEDDED);
            String pairKind = key ? "key attribute" : "id attribute";
            boolean wrongKind = key ? basic && id.attributes().contains(walk.steps().get(0).attribute().name())
                    : !required.contains(path);
            if (!basic || wrongKind) {
                error(model, join.name(), "'" + path + "' must be a basic "
                        + (key ? "non-id attribute via embedded attributes only; "
                                + "associations and to-many paths cannot be key pairs" : pairKind), diagnostics);
            }
            if (!paired.add(path)) {
                error(model, join.name(), "pairs " + pairKind + " '" + path + "' more than once", diagnostics);
            }
            var anchorId = basic ? walk.steps().get(walk.steps().size() - 1).attribute() : null;
            if (fields && sourceJoin != null && sourceJoin.sourceModel() != null) {
                checkAnchor(join, pair, sourceJoin.sourceModel(), anchorId, model, diagnostics);
            } else if (columns) {
                checkColumnAnchor(join, pair, anchorId, model, diagnostics);
            }
        }
        if (key && !join.asserted() && !join.trustsKey()) {
            String refusal = keys.match(entity, paired).refusal();
            if (refusal != null) {
                error(model, join.name(), refusal + "; pairs " + paired, diagnostics);
            }
        } else if (!key && (required.isEmpty() || !paired.equals(required))) {
            error(model, join.name(), "id pairs must cover every basic id attribute exactly once", diagnostics);
        }
        checkWhen(model, join, diagnostics);
    }

    private void checkAnchor(EntityJoinDefinition join, EntityJoinOn pair, ModelDefinition source,
            EntityAttribute id, ModelDefinition model, Diagnostics diagnostics) {
        var field = source.readable().stream().filter(candidate -> candidate.name().equals(pair.field()))
                .findFirst().orElse(null);
        if (field == null) {
            error(model, join.name(), "unknown anchor field '" + pair.field() + "'", diagnostics);
            return;
        }
        var attribute = metamodel.resolve(source.root(), field.attribute()).attribute();
        Side anchor = storedForms.side(source, field);
        if (field.converter() != null || attribute != null
                && builtIns.between(field.type(), attribute.type()) != null || anchor.converter() != null) {
            error(model, join.name(), "anchor field '" + pair.field() + "' has a converter", diagnostics);
        } else if (id != null && !types.isSameType(ProcessorTypes.boxed(types, field.type()),
                ProcessorTypes.boxed(types, id.type()))) {
            String target = join.keyJoin() ? "key attribute '" + pair.attribute() + "'" : "id";
            error(model, join.name(), "anchor field '" + pair.field() + "' and " + target
                    + " have different boxed types", diagnostics);
        } else if (id != null) {
            checkStored(model, join, pair, "anchor field '" + pair.field() + "'", anchor, diagnostics);
        }
    }

    /** {@code MQ3046} for an anchor and the target attribute it equals that are not stored alike (R-COL-14). */
    private void checkStored(ModelDefinition model, EntityJoinDefinition join, EntityJoinOn pair, String named,
            Side anchor, Diagnostics diagnostics) {
        TypeElement entity = (TypeElement) ((DeclaredType) join.entity()).asElement();
        boolean key = join.keyJoin();
        String path = key ? pair.attribute() : pair.id();
        if (path.isEmpty()) {
            path = metamodel.id(entity).attributes().iterator().next();
        }
        Side target = storedForms.attribute(entity, path);
        if (anchor.stored().differs(target.stored())) {
            error(model, join.name(), named + " is " + anchor.describe() + ", " + (key ? "key attribute " : "id ")
                    + target.column() + " is " + target.describe() + "; they do not store their values alike",
                    diagnostics);
        }
    }

    private void checkColumnAnchor(EntityJoinDefinition join, EntityJoinOn pair, EntityAttribute id,
            ModelDefinition model, Diagnostics diagnostics) {
        var resolution = EntityJoinAnchors.resolve(model, metamodel, builtIns, pair.column());
        if (resolution.anchor() == null) {
            if (resolution.problem() != null) {
                error(model, join.name(), resolution.problem(), diagnostics);
            }
            return;
        }
        String chain = EntityJoinAnchors.chain(model, join, resolution.anchor());
        if (chain != null) {
            error(model, join.name(), chain, diagnostics);
        }
        if (id != null && !types.isSameType(ProcessorTypes.boxed(types, resolution.anchor().type()),
                ProcessorTypes.boxed(types, id.type()))) {
            String target = join.keyJoin() ? "key attribute '" + pair.attribute() + "'" : "id";
            error(model, join.name(), "anchor column '" + pair.column() + "' and " + target
                    + " have different boxed types",
                    diagnostics);
        } else if (id != null) {
            var column = resolution.anchor();
            TypeElement from = column.entityJoin().isEmpty() ? model.root() : model.entityRoot(column.entityJoin());
            if (from != null) {
                checkStored(model, join, pair, "anchor column '" + pair.column() + "'",
                        storedForms.attribute(from, column.attribute()), diagnostics);
            }
        }
    }

    private void checkWhen(ModelDefinition model, EntityJoinDefinition join, Diagnostics diagnostics) {
        if (join.when().size() > 1) {
            error(model, join.name(), "a join takes one when(...) term", diagnostics);
        }
        for (var term : join.when()) {
            var resolution = EntityJoinAnchors.resolve(model, metamodel, builtIns, term.column());
            if (resolution.anchor() == null) {
                if (resolution.problem() != null) {
                    error(model, join.name(), "when " + resolution.problem(), diagnostics);
                }
                continue;
            }
            String chain = EntityJoinAnchors.chain(model, join, resolution.anchor());
            if (chain != null) {
                error(model, join.name(), "when " + chain, diagnostics);
            }
            var value = EntityJoinAnchors.whenValue(types, resolution.anchor().type(), term.value());
            if (value.problem() != null) {
                error(model, join.name(), "when '" + term.column() + "': " + value.problem(), diagnostics);
            }
        }
    }

    private boolean checkPath(ModelDefinition model, String name, String path, Diagnostics diagnostics) {
        var join = model.entityJoin(name);
        if (join == null) {
            error(model, name, "unknown entity join", diagnostics);
            return false;
        }
        if (!(join.entity() instanceof DeclaredType declared)
                || !QueryModelReader.isEntity((TypeElement) declared.asElement())) {
            return false;
        }
        if (path.isEmpty()) {
            return true;
        }
        var walk = metamodel.walk(model.entityRoot(name), path);
        if (walk.steps().stream().anyMatch(step -> step.attribute().kind() == EntityAttribute.Kind.COLLECTION)) {
            error(model, name, "a joined-entity path cannot traverse a to-many attribute", diagnostics);
        }
        return true;
    }

    private static void error(ModelDefinition model, String join, String detail, Diagnostics diagnostics) {
        diagnostics.error(model.type(), DiagnosticCode.MQ3046, model.name() + " entity join '" + join + "': " + detail);
    }
}
