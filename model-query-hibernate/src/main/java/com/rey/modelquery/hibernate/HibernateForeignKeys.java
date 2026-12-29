package com.rey.modelquery.hibernate;

import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import java.util.Arrays;
import java.util.OptionalInt;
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

    /** {@link HibernateProviderSupport#foreignKeyColumnCount}, in {@code sf}. */
    static OptionalInt columnCount(SessionFactoryImplementor sf, Class<?> entity, String toOne) {
        if (toOne.endsWith(".")) {
            return OptionalInt.empty();
        }
        Path path = find(sf, entity, toOne);
        if (path == null || path.aggregate() || !ownsKey(path.association())
                || hasFormula(path.association()) || !writesKeyTable(path)) {
            return OptionalInt.empty();
        }
        EntityAssociationMapping key = path.association();
        if (!path.below().isEmpty()) {
            if (!key.isReferenceToPrimaryKey()
                    || classify(key, path.persister(), path.table(), path.below()) != ForeignKeyColumn.LOCAL_COLUMN) {
                return OptionalInt.empty();
            }
            // Only the target's identifier is carried on this side. Resolve its part in that same mapping.
            String[] parts = path.below().split("\\.");
            ModelPart part = idPart(key.getAssociatedEntityMappingType().getEntityPersister(), parts[0]);
            for (int i = 1; i < parts.length; i++) {
                if (!(part instanceof EmbeddableValuedModelPart embedded)
                        || embedded.getEmbeddableTypeDescriptor().getAggregateMapping() != null) {
                    return OptionalInt.empty();
                }
                part = embedded.getEmbeddableTypeDescriptor().findAttributeMapping(parts[i]);
            }
            if (!(part instanceof EntityAssociationMapping nested) || !ownsKey(nested) || hasFormula(nested)
                    || hasNotFoundAction(nested) || !nested.isFkOptimizationAllowed()) {
                return OptionalInt.empty();
            }
            key = nested;
        }
        return OptionalInt.of(key.getForeignKeyDescriptor().getJdbcTypeCount());
    }

    private record Path(EntityAssociationMapping association, EntityPersister persister, String table, String below,
            boolean aggregate) {}

    /** Even an inverse one-to-one can have KEY nature. Its key table belongs to the other side. */
    private static boolean writesKeyTable(Path path) {
        ForeignKeyDescriptor key = path.association().getForeignKeyDescriptor();
        if (path.table() != null) {
            return sameTable(path.table(), key.getKeyTable());
        }
        // An inherited key in a table per class is written to the concrete table.
        EntityPersister entity = path.persister();
        String table = entity instanceof UnionSubclassEntityPersister union
                ? union.physicalTableNameForMutation(key.getKeyPart().getSelectable(0)) : key.getKeyTable();
        boolean[] found = new boolean[1];
        entity.forEachMutableTable(candidate -> found[0] |= sameTable(candidate.getTableName(), table));
        return found[0];
    }

    private static boolean ownsKey(EntityAssociationMapping association) {
        return association.getSideNature() == ForeignKeyDescriptor.Nature.KEY;
    }

    private static Path find(SessionFactoryImplementor sf, Class<?> entity, String toOne) {
        EntityPersister persister = sf.getMappingMetamodel().findEntityDescriptor(entity);
        ManagedMappingType owner = persister;
        String table = null;
        boolean aggregate = false;
        String[] segments = toOne.split("\\.");
        for (int i = 0; owner != null && i < segments.length; i++) {
            ModelPart part = owner.findAttributeMapping(segments[i]);
            if (part == null && owner == persister) {
                part = idPart(persister, segments[i]);
            }
            if (part instanceof EntityAssociationMapping association) {
                String below = String.join(".", Arrays.asList(segments).subList(i + 1, segments.length));
                return new Path(association, persister, table, below, aggregate);
            }
            if (part instanceof PluralAttributeMapping collection) {
                part = collection.getElementDescriptor();
                table = collection.getSeparateCollectionTable();
            }
            if (!(part instanceof EmbeddableValuedModelPart embedded)) {
                return null;
            }
            var component = embedded.getEmbeddableTypeDescriptor();
            aggregate |= component.getAggregateMapping() != null;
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
        String keyTable = association.getForeignKeyDescriptor().getKeyTable();
        if (collection == null ? holdsTable(persister, keyTable) : sameTable(collection, keyTable)) {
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
            if (sameTable(table, owner.getMappedTableDetails().getTableName())) {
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
            if (sameTable(table, owner.getMappedTableDetails().getTableName())) {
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

    /** Whether two table names name one table, ignoring quoting and case. */
    private static boolean sameTable(String a, String b) {
        return a != null && b != null && unquoted(a).equalsIgnoreCase(unquoted(b));
    }

    private static String unquoted(String name) {
        return name.replaceAll("[\"`\\[\\]]", "");
    }
}
