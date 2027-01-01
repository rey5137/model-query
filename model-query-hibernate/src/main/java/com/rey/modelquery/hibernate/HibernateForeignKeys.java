package com.rey.modelquery.hibernate;

import com.rey.modelquery.core.ForeignKeyLookup.Destination;
import com.rey.modelquery.core.ForeignKeyLookup.KeyAssignment;
import com.rey.modelquery.core.ForeignKeyLookup.WriteUse;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyMapping.Access;
import com.rey.modelquery.core.ForeignKeyMapping.Storage;
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import jakarta.persistence.JoinTable;
import java.lang.reflect.AnnotatedElement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.metamodel.mapping.AttributeMapping;
import org.hibernate.metamodel.mapping.EmbeddableMappingType;
import org.hibernate.metamodel.mapping.EmbeddableValuedModelPart;
import org.hibernate.metamodel.mapping.EntityAssociationMapping;
import org.hibernate.metamodel.mapping.EntityIdentifierMapping;
import org.hibernate.metamodel.mapping.EntityMappingType;
import org.hibernate.metamodel.mapping.ForeignKeyDescriptor;
import org.hibernate.metamodel.mapping.ManagedMappingType;
import org.hibernate.metamodel.mapping.ModelPart;
import org.hibernate.metamodel.mapping.ModelPartContainer;
import org.hibernate.metamodel.mapping.NonAggregatedIdentifierMapping;
import org.hibernate.metamodel.mapping.PluralAttributeMapping;
import org.hibernate.metamodel.mapping.SelectableMapping;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.persister.entity.JoinedSubclassEntityPersister;
import org.hibernate.persister.entity.UnionSubclassEntityPersister;
import org.hibernate.type.SqlTypes;

/**
 * How a to-one's foreign key is stored, from Hibernate's mapping. Apart from {@link HibernateProviderSupport}, since
 * verifying a class that converts between these mapping types loads them, and the support must be constructed without
 * Hibernate on the class path (R-VND-04).
 */
final class HibernateForeignKeys {

    private HibernateForeignKeys() {
    }

    /** {@link HibernateProviderSupport#foreignKeyColumn}, in {@code sf}. */
    static ForeignKeyColumn column(SessionFactoryImplementor sf, Class<?> entity, String toOne) {
        Path path = find(sf, entity, toOne);
        return path == null ? ForeignKeyColumn.UNKNOWN
                : classify(path.association(), path.persister(), path.table(), path.below());
    }

    /** Walk the projected key, including a key inside it. Restarting at the target loses the outer slots. */
    static Destination destination(SessionFactoryImplementor sf, Class<?> entity, String name, WriteUse use) {
        Path path = find(sf, entity, name);
        if (path == null || path.below().isEmpty()) {
            return Destination.UNKNOWN;
        }
        if (path.table() != null || !ownsKey(path.association())) {
            return Destination.NOT_FOREIGN_KEY;
        }
        // An assignment sets one member of a document. An insert writes the value as the whole document.
        if (path.storage().inDocument() && use == WriteUse.INSERT) {
            return Destination.NOT_FOREIGN_KEY;
        }
        if (!holdsTable(path.persister(), path.association().getForeignKeyDescriptor().getKeyTable())) {
            return joinTable(path.association()) ? Destination.NOT_FOREIGN_KEY : Destination.UNKNOWN;
        }
        ModelPart part = path.association();
        String[] segments = path.below().split("\\.");
        for (int i = 0; i < segments.length; i++) {
            if (!(part instanceof EntityAssociationMapping association)) {
                return Destination.UNKNOWN;
            }
            if (!ownsKey(association)) {
                return Destination.NOT_FOREIGN_KEY;
            }
            var target = association.getAssociatedEntityMappingType();
            ModelPart attribute = target.findSubPart(segments[i], null);
            part = association.findSubPart(segments[i], null);
            // Compare just the selected member. Its sibling may be a formula.
            while (i + 1 < segments.length && attribute instanceof EmbeddableValuedModelPart embedded
                    && part instanceof ModelPartContainer container) {
                String member = segments[++i];
                attribute = embedded.findSubPart(member, null);
                part = container.findSubPart(member, null);
            }
            if (attribute == null || part == null) {
                return Destination.UNKNOWN;
            }
            if (attribute instanceof PluralAttributeMapping
                    || attribute instanceof EntityAssociationMapping nested
                            && (!ownsKey(nested) || joinTable(nested))) {
                return Destination.NOT_FOREIGN_KEY;
            }
            Destination step = projected(association, attribute, part);
            if (step != Destination.FOREIGN_KEY) {
                return step;
            }
        }
        // A terminal entity normally binds its projected key. When Hibernate forces a target join it
        // binds the target id instead, except for a missing-target action on the assignment side.
        if (part instanceof EntityAssociationMapping last && !last.isFkOptimizationAllowed()) {
            if (use == WriteUse.CONFLICT_SET) {
                Boolean missing = mappingFlag(last, "hasNotFoundAction");
                if (missing == null) {
                    return Destination.UNKNOWN;
                }
                if (missing) {
                    return Destination.FOREIGN_KEY;
                }
            }
            return Destination.NOT_FOREIGN_KEY;
        }
        return Destination.FOREIGN_KEY;
    }

    /** Hibernate can report {@code hasJoinTable=false} for a unidirectional many-to-one, so ask the mapping too. */
    private static boolean joinTable(EntityAssociationMapping association) {
        return Boolean.TRUE.equals(mappingFlag(association, "hasJoinTable"))
                || association instanceof AttributeMapping mapping
                && mapping.getPropertyAccess().getGetter().getMember() instanceof AnnotatedElement member
                && member.isAnnotationPresent(JoinTable.class);
    }

    /** Pair each attribute column with the key slot referencing it, in the attribute's order. */
    private static Destination projected(EntityAssociationMapping association, ModelPart attribute,
            ModelPart projected) {
        var key = association.getForeignKeyDescriptor();
        var target = association.getAssociatedEntityMappingType().getEntityPersister();
        var referenced = slots(key.getTargetPart()).stream().map(slot -> inTarget(target, slot)).toList();
        var expected = slots(attribute).stream().map(slot -> inTarget(target, slot)).toList();
        var actual = slots(projected);
        if (expected.isEmpty()) {
            return Destination.NOT_FOREIGN_KEY; // an embeddable of collections has no column
        }
        if (expected.size() != actual.size()) {
            return Destination.UNKNOWN;
        }
        for (int i = 0; i < expected.size(); i++) {
            int position = referenced.indexOf(expected.get(i));
            if (position != referenced.lastIndexOf(expected.get(i))) {
                return Destination.UNKNOWN;
            }
            if (position < 0) {
                // An unplaced column could repeat a referenced one under its own table's name.
                return expected.get(i).placed() && referenced.stream().allMatch(TargetColumn::placed)
                        ? Destination.NOT_FOREIGN_KEY : Destination.UNKNOWN;
            }
            var local = key.getKeyPart().getSelectable(position);
            if (local.isFormula() || !actual.get(i).equals(new Slot(local))) {
                return Destination.NOT_FOREIGN_KEY;
            }
        }
        return Destination.FOREIGN_KEY;
    }

    /**
     * Where a target column is stored. Each table of a target with several repeats the id under its own column names,
     * so an id column is its position in the id and names no table. A table per class has each column once.
     */
    private static TargetColumn inTarget(EntityPersister target, Slot slot) {
        if (target instanceof UnionSubclassEntityPersister) {
            return new TargetColumn("", slot.column(), true);
        }
        var found = new TargetColumn[] {new TargetColumn(slot.table(), slot.column(), false)};
        target.forEachMutableTable(table -> {
            if (sameName(table.getTableName(), slot.table())) {
                var id = table.getKeyDetails().getKeyColumns();
                int position = 0;
                while (position < id.size() && !sameName(id.get(position).getColumnName(), slot.column())) {
                    position++;
                }
                found[0] = position < id.size() ? new TargetColumn("", "#" + position, true)
                        : new TargetColumn(slot.table(), slot.column(), true);
            }
        });
        return found[0];
    }

    /** Placed: its table is one of the target's, so two different ones are two different columns. */
    private record TargetColumn(String table, String column, boolean placed) {}

    private record Slot(String table, String column) {
        Slot(SelectableMapping selectable) {
            this(selectable.getContainingTableExpression(), selectable.getSelectionExpression());
        }
    }

    private static List<Slot> slots(ModelPart part) {
        var result = new ArrayList<Slot>();
        part.forEachSelectable((i, column) -> result.add(new Slot(column)));
        return result;
    }

    /** One SQM assignment can name an association inside another key, or a discriminated association (D-440). */
    static KeyAssignment assignment(SessionFactoryImplementor sf, Class<?> entity, String path) {
        ManagedMappingType owner = sf.getMappingMetamodel().findEntityDescriptor(entity);
        boolean aggregateWriter = false;
        Storage storage = Storage.COLUMNS;
        boolean inKey = false;
        String[] names = path.split("\\.", -1);
        for (int i = 0; owner != null && i < names.length; i++) {
            ModelPart part = owner.findAttributeMapping(names[i]);
            if (part == null && owner instanceof EntityPersister persister) {
                part = idPart(persister, names[i]);
                if (part == null && names[i].equals(persister.getIdentifierMapping().getAttributeName())) {
                    part = persister.getIdentifierMapping();
                }
            }
            if (part == null) {
                return KeyAssignment.UNKNOWN;
            }
            if (i == names.length - 1) {
                boolean several = part.getJdbcTypeCount() > 1;
                // A nested document is written whole: 6.x assigns each column to all of it, 7.x a single one
                if (storage == Storage.NESTED_DOCUMENT && (!several || HibernateLine.assignsEachColumn())) {
                    return KeyAssignment.REPLACES_DOCUMENT;
                }
                if (!several) {
                    return KeyAssignment.WHOLE;
                }
                if (HibernateLine.assignsEachColumn()) {
                    return KeyAssignment.REPEATS_FIRST;
                }
                return aggregateWriter ? KeyAssignment.FIRST_MEMBER : KeyAssignment.WHOLE;
            }
            if (part instanceof EmbeddableValuedModelPart embedded) {
                var component = embedded.getEmbeddableTypeDescriptor();
                aggregateWriter |= component.getAggregateMapping() != null && component.requiresAggregateColumnWriter();
                storage = inKey ? storage : inside(storage, component);
                owner = component;
            } else if (part instanceof EntityAssociationMapping association && association.isReferenceToPrimaryKey()) {
                inKey = true; // the parts of the target's id are where the key is
                owner = association.getAssociatedEntityMappingType().getEntityPersister();
            } else {
                return KeyAssignment.UNKNOWN;
            }
        }
        return KeyAssignment.UNKNOWN;
    }

    /** {@link HibernateProviderSupport#foreignKeyMapping}, in {@code sf}. */
    static Optional<ForeignKeyMapping> mapping(SessionFactoryImplementor sf, Class<?> entity, String toOne) {
        if (toOne.endsWith(".")) {
            return Optional.empty();
        }
        Path path = find(sf, entity, toOne);
        if (path == null) {
            return Optional.empty();
        }
        EntityAssociationMapping key = path.association();
        if (!ownsKey(key) || !writesKeyTable(path)) {
            return path.below().isEmpty() ? Optional.of(new ForeignKeyMapping(0, key.isReferenceToPrimaryKey(),
                    false, path.storage(), false, Access.INVERSE)) : Optional.empty();
        }
        if (!path.below().isEmpty()) {
            if (!key.isReferenceToPrimaryKey()
                    || classify(key, path.persister(), path.table(), path.below()) != ForeignKeyColumn.LOCAL_COLUMN) {
                return Optional.empty();
            }
            // Only the target's identifier is carried on this side. Resolve its part in that same mapping.
            String[] parts = path.below().split("\\.");
            ModelPart part = idPart(key.getAssociatedEntityMappingType().getEntityPersister(), parts[0]);
            for (int i = 1; i < parts.length; i++) {
                if (!(part instanceof EmbeddableValuedModelPart embedded)
                        || embedded.getEmbeddableTypeDescriptor().getAggregateMapping() != null) {
                    return Optional.empty();
                }
                part = embedded.getEmbeddableTypeDescriptor().findAttributeMapping(parts[i]);
            }
            if (!(part instanceof EntityAssociationMapping nested) || !ownsKey(nested) || hasFormula(nested)
                    || hasNotFoundAction(nested) || !nested.isFkOptimizationAllowed()) {
                return Optional.empty();
            }
            key = nested;
        }
        ForeignKeyDescriptor fk = key.getForeignKeyDescriptor();
        int width = fk.getJdbcTypeCount();
        int formulas = 0;
        boolean writable = true;
        for (int i = 0; i < width; i++) {
            var part = fk.getKeyPart().getSelectable(i);
            if (part.isFormula()) {
                formulas++;
            } else {
                writable &= part.isUpdateable();
            }
        }
        if (formulas > 0) {
            return Optional.of(new ForeignKeyMapping(0, key.isReferenceToPrimaryKey(), false, path.storage(),
                    false, formulas == width ? Access.FORMULA_ONLY : Access.MIXED));
        }
        return Optional.of(new ForeignKeyMapping(width, key.isReferenceToPrimaryKey(), sharesPrimaryKey(path, key),
                path.storage(), referencesEmbeddedAttribute(key), writable ? Access.UPDATABLE : Access.READ_ONLY));
    }

    /** A synthetic group of several target attributes reads the entity. A real embeddable reads its own class. */
    private static boolean referencesEmbeddedAttribute(EntityAssociationMapping key) {
        ForeignKeyDescriptor fk = key.getForeignKeyDescriptor();
        return !key.isReferenceToPrimaryKey() && fk.getJdbcTypeCount() > 1
                && fk.getTargetPart() instanceof EmbeddableValuedModelPart embedded
                && !embedded.getEmbeddableTypeDescriptor().getMappedJavaType().getJavaTypeClass()
                        .isAssignableFrom(key.getAssociatedEntityMappingType().getJavaType().getJavaTypeClass());
    }

    /** For a nested key, compare only the owner's columns paired with that part of the target id. */
    private static boolean sharesPrimaryKey(Path path, EntityAssociationMapping key) {
        if (path.storage() != Storage.COLUMNS || path.table() != null) {
            return false;
        }
        ForeignKeyDescriptor outer = path.association().getForeignKeyDescriptor();
        boolean[] shared = new boolean[1];
        path.persister().forEachMutableTable(table -> {
            if (sameName(table.getTableName(), mutationTable(path.persister(), outer))) {
                var id = table.getKeyDetails().getKeyColumns();
                outer.visitKeySelectables((index, column) -> {
                    if (id.stream().anyMatch(k -> sameName(k.getColumnName(), column.getSelectionExpression()))) {
                        shared[0] |= key == path.association() || referencesPart(outer, index, key);
                    }
                });
            }
        });
        return shared[0];
    }

    private static boolean referencesPart(ForeignKeyDescriptor outer, int index, EntityAssociationMapping part) {
        String target = outer.getTargetPart().getSelectable(index).getSelectionExpression();
        boolean[] matches = new boolean[1];
        part.getForeignKeyDescriptor().visitKeySelectables((i, column) ->
                matches[0] |= sameName(target, column.getSelectionExpression()));
        return matches[0];
    }

    record Path(EntityAssociationMapping association, EntityPersister persister, String table, String below,
            Storage storage) {}

    /** Even an inverse one-to-one can have KEY nature. Its key table belongs to the other side. */
    private static boolean writesKeyTable(Path path) {
        ForeignKeyDescriptor key = path.association().getForeignKeyDescriptor();
        if (path.table() != null) {
            return sameName(path.table(), key.getKeyTable());
        }
        EntityPersister entity = path.persister();
        String table = mutationTable(entity, key);
        boolean[] found = new boolean[1];
        entity.forEachMutableTable(candidate -> found[0] |= sameName(candidate.getTableName(), table));
        return found[0];
    }

    /** An inherited key in a table per class is written to the concrete table. */
    private static String mutationTable(EntityPersister entity, ForeignKeyDescriptor key) {
        return entity instanceof UnionSubclassEntityPersister union
                ? union.physicalTableNameForMutation(key.getKeyPart().getSelectable(0)) : key.getKeyTable();
    }

    private static boolean ownsKey(EntityAssociationMapping association) {
        return association.getSideNature() == ForeignKeyDescriptor.Nature.KEY;
    }

    static Path find(SessionFactoryImplementor sf, Class<?> entity, String toOne) {
        return find(sf.getMappingMetamodel().findEntityDescriptor(entity), toOne);
    }

    private static Path find(EntityPersister persister, String toOne) {
        ManagedMappingType owner = persister;
        String table = null;
        Storage storage = Storage.COLUMNS;
        String[] segments = toOne.split("\\.");
        for (int i = 0; owner != null && i < segments.length; i++) {
            ModelPart part = owner.findAttributeMapping(segments[i]);
            if (part == null && owner == persister) {
                part = idPart(persister, segments[i]);
            }
            if (part instanceof EntityAssociationMapping association) {
                String below = String.join(".", Arrays.asList(segments).subList(i + 1, segments.length));
                return new Path(association, persister, table, below, storage);
            }
            if (part instanceof PluralAttributeMapping collection) {
                part = collection.getElementDescriptor();
                table = collection.getSeparateCollectionTable();
            }
            if (!(part instanceof EmbeddableValuedModelPart embedded)) {
                return null;
            }
            var component = embedded.getEmbeddableTypeDescriptor();
            storage = inside(storage, component);
            owner = component;
        }
        return null;
    }

    /** The storage of the members of {@code component}, itself stored in {@code outer}. */
    private static Storage inside(Storage outer, EmbeddableMappingType component) {
        var aggregate = component.getAggregateMapping();
        if (aggregate == null) {
            return outer.inDocument() ? Storage.NESTED_DOCUMENT : outer;
        }
        if (aggregate.getJdbcMapping().getJdbcType().getDefaultSqlTypeCode() == SqlTypes.STRUCT) {
            return outer.inDocument() ? Storage.NESTED_DOCUMENT : Storage.STRUCT;
        }
        // The provider writes the members of a document alone in the document that directly holds it
        return outer == Storage.COLUMNS || outer == Storage.DOCUMENT ? Storage.DOCUMENT : Storage.NESTED_DOCUMENT;
    }

    /**
     * What {@code name} is of {@code entity}'s composite id, which is none of its attribute mappings: the
     * {@code @EmbeddedId} itself or an attribute with {@code @Id}; {@code null} for neither.
     */
    private static ModelPart idPart(EntityPersister entity, String name) {
        EntityIdentifierMapping id = entity.getIdentifierMapping();
        if (id instanceof NonAggregatedIdentifierMapping ids) {
            return ids.getPartMappingType().findAttributeMapping(name);
        }
        return id instanceof EmbeddableValuedModelPart && name.equals(id.getAttributeName()) ? id : null;
    }

    /**
     * Classifies {@code association} on {@code persister} (or on {@code collection}, when inside an element
     * collection) for the path {@code below} it, which is empty when asking about the to-one itself (R-VND-13, D-423).
     * A target that Hibernate joins whatever the column is answered first: neither what the key references nor its
     * table changes how the to-one renders then.
     */
    private static ForeignKeyColumn classify(EntityAssociationMapping association, EntityPersister persister,
            String collection, String below) {
        boolean held = below.isEmpty() || association.getTargetKeyPropertyNames().contains(below);
        if (!held || !ownsKey(association) || hasNotFoundAction(association)) {
            return ForeignKeyColumn.JOINS;
        }
        if (!association.isFkOptimizationAllowed()) {
            return ForeignKeyColumn.TARGET_JOINED;
        }
        boolean id = association.isReferenceToPrimaryKey();
        if (below.isEmpty() && !id || hasFormula(association)) {
            return ForeignKeyColumn.JOINS;
        }
        // A key can itself contain a to-one. Holding its columns does not establish that the provider
        // reads them locally when it dereferences that part (for example, a soft-deleted target).
        if (!below.isEmpty()) {
            Path next = find(association.getAssociatedEntityMappingType().getEntityPersister(), below);
            if (next != null) {
                ForeignKeyColumn nested = classify(next.association(), next.persister(), next.table(), next.below());
                if (nested != ForeignKeyColumn.LOCAL_COLUMN && nested != ForeignKeyColumn.PARENT_COLUMN) {
                    return nested == ForeignKeyColumn.TARGET_JOINED ? nested : ForeignKeyColumn.JOINS;
                }
            }
        }
        String keyTable = association.getForeignKeyDescriptor().getKeyTable();
        if (collection == null ? holdsTable(persister, keyTable) : sameName(collection, keyTable)) {
            return ForeignKeyColumn.LOCAL_COLUMN;
        }
        return id && collection == null && parentTable(persister, keyTable) ? ForeignKeyColumn.PARENT_COLUMN
                : ForeignKeyColumn.JOINS;
    }

    /** Whether a part of {@code association}'s foreign key is a formula. */
    private static boolean hasFormula(EntityAssociationMapping association) {
        boolean[] formula = new boolean[1];
        association.getForeignKeyDescriptor().getKeyPart()
                .forEachSelectable((index, selectable) -> formula[0] |= selectable.isFormula());
        return formula[0];
    }

    /**
     * Whether {@code entity}'s own table is {@code table}, or has its columns: in a table per class a to-one keeps the
     * table of the entity that declares it, and each subtype's table repeats the column.
     */
    private static boolean holdsTable(EntityPersister entity, String table) {
        for (EntityMappingType owner = entity; owner != null; owner = owner.getSuperMappingType()) {
            if (sameName(table, owner.getMappedTableDetails().getTableName())) {
                return true;
            }
            if (!(owner instanceof UnionSubclassEntityPersister)) {
                return false;
            }
        }
        return false;
    }

    /** Whether {@code table} is the primary table of a {@code JOINED} supertype of {@code entity}. */
    private static boolean parentTable(EntityPersister entity, String table) {
        if (!(entity instanceof JoinedSubclassEntityPersister)) {
            return false;
        }
        for (EntityMappingType owner = entity.getSuperMappingType(); owner != null;
                owner = owner.getSuperMappingType()) {
            if (sameName(table, owner.getMappedTableDetails().getTableName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the mapping of a to-one carries a not-found action, which Hibernate joins whatever the column: asked of
     * {@code ToOneAttributeMapping#hasNotFoundAction}, an internal type that only the mutation adapters may import
     * (R-WRT-50), so by name; {@code true}, the joining answer, when the method is absent or fails.
     */
    private static boolean hasNotFoundAction(EntityAssociationMapping mapping) {
        return !Boolean.FALSE.equals(mappingFlag(mapping, "hasNotFoundAction"));
    }

    private static Boolean mappingFlag(EntityAssociationMapping mapping, String method) {
        try {
            return (boolean) mapping.getClass().getMethod(method).invoke(mapping);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** Whether two SQL identifiers name the same table or column, ignoring quoting and case. */
    private static boolean sameName(String a, String b) {
        return a != null && b != null && unquoted(a).equalsIgnoreCase(unquoted(b));
    }

    private static String unquoted(String name) {
        return name.replaceAll("[\"`\\[\\]]", "");
    }
}
