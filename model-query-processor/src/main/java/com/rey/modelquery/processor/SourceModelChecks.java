package com.rey.modelquery.processor;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.processor.ModelDefinition.ModelField;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;

/** The source-over-source restrictions and inherited key metadata (R-SRC-16, R-PROC-40). */
final class SourceModelChecks {

    private static final Set<String> NON_NULL_WINDOWS = Set.of("ROW_NUMBER", "RANK", "DENSE_RANK", "COUNT",
            "NTILE", "PERCENT_RANK", "CUME_DIST");

    private final EntityMetamodel metamodel;
    private final List<ModelDefinition> sources;

    SourceModelChecks(EntityMetamodel metamodel, List<ModelDefinition> sources) {
        this.metamodel = metamodel;
        this.sources = List.copyOf(sources);
    }

    boolean kindOk(ModelDefinition model, Diagnostics diagnostics) {
        if (model.readsSource() && model.source().branch()) {
            // A branch builds a fragment of its shape, never a query of its own: a source or a query model alike
            // roots at the shape (D-152, R-GEN-40).
            diagnostics.error(model.type(), DiagnosticCode.MQ3041, model.name() + ": root "
                    + model.source().name() + " is a branch and cannot be read directly; root at the shape "
                    + model.source().branchOf().getSimpleName() + " instead");
            return false;
        }
        if (model.sourceModel() && model.readsSource()) {
            String kind = model.recursive() ? "recursive" : model.branch() ? "a branch"
                    : branches(model).isEmpty() ? null : "a shape";
            if (kind != null) {
                diagnostics.error(model.type(), DiagnosticCode.MQ3041, model.name() + ": a source over "
                        + model.source().name() + " cannot be " + kind);
                return false;
            }
        }
        TypeElement shapeSource = model.branch() ? QueryModelReader.sourceRoot(model.branchOf()) : null;
        if (shapeSource != null) {
            diagnostics.error(model.type(), DiagnosticCode.MQ3041, model.name() + ": the shape "
                    + model.branchOf().getSimpleName() + " is a source over " + shapeSource.getSimpleName()
                    + "; a source over a source cannot be a shape");
            return false;
        }
        return true;
    }

    void checkKey(ModelDefinition model, Diagnostics diagnostics) {
        List<String> expected = model.source().keys().stream().map(ModelField::name).toList();
        List<String> actual = model.keys().stream().map(ModelField::attribute).toList();
        if (!actual.equals(expected)) {
            diagnostics.error(model.type(), DiagnosticCode.MQ3031, model.name() + ": @PrimaryKey must be "
                    + model.source().name() + "'s key fields "
                    + expected.stream().map(name -> "'" + name + "'").collect(Collectors.joining(", "))
                    + "; an ungrouped source reads one row per key of the inner source " + model.source().name()
                    + "; group the source to key it by its @GroupBy columns");
        }
    }

    boolean nullable(ModelDefinition model, ModelField field) {
        if (nullableField(model, field)) {
            return true;
        }
        return branches(model).stream().anyMatch(branch -> branch.readable().stream()
                .filter(each -> each.name().equals(field.name())).anyMatch(each -> nullableField(branch, each)));
    }

    private boolean nullableField(ModelDefinition model, ModelField field) {
        if (field.depth() || field.discriminated()) {
            return false;
        }
        if (field.windowed()) {
            return !NON_NULL_WINDOWS.contains(field.window().function());
        }
        if (field.aggregate() != null) {
            return !field.aggregate().fn().equals("COUNT");
        }
        // A computed expression's nullability is checked when it resolves (MQ2201/MQ2202, R-SRC-02).
        if (field.computed()) {
            return false;
        }
        if (model.readsSource()) {
            ModelField inner = model.sourceField(field.attribute());
            return inner != null && nullable(model.source(), inner);
        }
        EntityAttribute attribute = metamodel.resolve(model.root(), field.attribute()).attribute();
        return attribute != null && attribute.nullable();
    }

    /**
     * Why a primitive field can't hold what {@code field} reads, as far as the mapping shows: a {@code treat}, a
     * {@code LEFT} entity or source join, or a nullable attribute, followed through the sources read and their
     * branches (R-PROC-50, D-378). {@code null} when nothing shows; a NULL then fails at read time (MQ2216).
     */
    String nullCause(ModelDefinition model, ModelField field) {
        String cause = ownNullCause(model, field);
        if (cause != null) {
            return cause;
        }
        return branches(model).stream().flatMap(branch -> branch.readable().stream()
                .filter(each -> each.name().equals(field.name()))
                .map(each -> ownNullCause(branch, each)))
                .filter(Objects::nonNull).findFirst().orElse(null);
    }

    private String ownNullCause(ModelDefinition model, ModelField field) {
        // Aggregate, computed and window fields are no columns; the CTE assigns the others a value.
        if (!field.column() || field.depth() || field.discriminated() || field.subtype()) {
            return null;
        }
        if (field.treat() != null) {
            return "is a treat column, NULL in a row of another subtype";
        }
        if (field.sourceColumn() != null) {
            var join = model.joinSources().stream()
                    .filter(each -> each.name().equals(field.sourceColumn().join())).findFirst().orElse(null);
            if (join == null || join.sourceModel() == null) {
                return null;
            }
            if (join.kind().equals(JoinKind.LEFT.name())) {
                return "comes through the LEFT source join '" + join.name() + "', which may match no row";
            }
            return join.sourceModel().readable().stream()
                    .filter(each -> each.name().equals(field.sourceColumn().field())).findFirst()
                    .map(inner -> nullCause(join.sourceModel(), inner)).orElse(null);
        }
        boolean leftEntityJoin = model.entityJoins().stream().anyMatch(join -> join.name().equals(field.entityJoin())
                && join.kind().equals(JoinKind.LEFT.name()));
        if (leftEntityJoin) {
            return "comes through the LEFT entity join '" + field.entityJoin() + "', which may match no row";
        }
        if (model.readsSource()) {
            ModelField inner = model.sourceField(field.attribute());
            return inner == null ? null : nullCause(model.source(), inner);
        }
        TypeElement root = model.entityRoot(field.entityJoin());
        EntityAttribute attribute = metamodel.resolve(root, field.attribute(), !field.entityJoin().isEmpty())
                .attribute();
        // A @MapsId foreign key is part of the primary key, and so are an @EmbeddedId's parts; neither is annotated so.
        if (attribute == null || !attribute.nullable() || attribute.mapsId()
                || inEmbeddedId(root, field.attribute())) {
            return null;
        }
        return "reads the nullable attribute '" + field.attribute() + "' of " + root.getSimpleName()
                + " (declare nullable = false or optional = false there if it is never NULL)";
    }

    /** Whether a step of {@code path} before its last is an {@code @EmbeddedId} of the type it is looked up on. */
    private boolean inEmbeddedId(TypeElement root, String path) {
        List<EntityMetamodel.Step> steps = metamodel.walk(root, path).steps();
        TypeElement owner = root;
        for (EntityMetamodel.Step step : steps.subList(0, steps.size() - 1)) {
            EntityAttribute attribute = step.attribute();
            EntityMetamodel.Id id = metamodel.id(owner);
            if (!id.components().isEmpty() && id.attributes().contains(attribute.name())) {
                return true;
            }
            DeclaredType next = attribute.joinable() ? attribute.target() : (DeclaredType) attribute.type();
            owner = (TypeElement) next.asElement();
        }
        return false;
    }

    private List<ModelDefinition> branches(ModelDefinition shape) {
        return sources.stream().filter(model -> model.branch()
                && model.branchOf().equals(shape.type())).toList();
    }
}
