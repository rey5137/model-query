package com.rey.modelquery.hibernate;

import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import java.util.Arrays;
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
        EntityPersister persister = sf.getMappingMetamodel().findEntityDescriptor(entity);
        ManagedMappingType owner = persister;
        String table = null;
        String[] segments = toOne.split("\\.");
        for (int i = 0; owner != null && i < segments.length; i++) {
            ModelPart part = owner.findAttributeMapping(segments[i]);
            if (part == null && owner == persister) {
                part = idPart(persister, segments[i]);
            }
            if (part instanceof EntityAssociationMapping association) {
                String below = String.join(".", Arrays.asList(segments).subList(i + 1, segments.length));
                return classify(association, persister, table, below);
            }
            if (part instanceof PluralAttributeMapping collection) {
                part = collection.getElementDescriptor();
                table = collection.getSeparateCollectionTable();
            }
            owner = part instanceof EmbeddableValuedModelPart embedded ? embedded.getEmbeddableTypeDescriptor() : null;
        }
        return ForeignKeyColumn.UNKNOWN;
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
        if (!held || association.getSideNature() != ForeignKeyDescriptor.Nature.KEY || hasNotFoundAction(association)) {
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
