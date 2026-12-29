package com.rey.modelquery.hibernate;

import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyMapping.Access;
import com.rey.modelquery.core.ForeignKeyMapping.Storage;
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import java.util.Arrays;
import java.util.Optional;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.metamodel.mapping.EmbeddableValuedModelPart;
import org.hibernate.metamodel.mapping.EntityAssociationMapping;
import org.hibernate.metamodel.mapping.EntityIdentifierMapping;
import org.hibernate.metamodel.mapping.EntityMappingType;
import org.hibernate.metamodel.mapping.ForeignKeyDescriptor;
import org.hibernate.metamodel.mapping.ManagedMappingType;
import org.hibernate.metamodel.mapping.ModelPart;
import org.hibernate.metamodel.mapping.NonAggregatedIdentifierMapping;
import org.hibernate.metamodel.mapping.PluralAttributeMapping;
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

    private record Path(EntityAssociationMapping association, EntityPersister persister, String table, String below,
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

    private static Path find(SessionFactoryImplementor sf, Class<?> entity, String toOne) {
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
            var aggregate = component.getAggregateMapping();
            if (aggregate != null && storage != Storage.DOCUMENT) {
                var jdbcType = aggregate.getJdbcMapping().getJdbcType();
                storage = jdbcType.getDefaultSqlTypeCode() == SqlTypes.STRUCT ? Storage.STRUCT : Storage.DOCUMENT;
            }
            owner = component;
        }
        return null;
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
        try {
            return (boolean) mapping.getClass().getMethod("hasNotFoundAction").invoke(mapping);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return true;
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
