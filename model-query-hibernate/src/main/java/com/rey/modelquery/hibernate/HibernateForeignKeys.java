package com.rey.modelquery.hibernate;

import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import java.util.Arrays;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.metamodel.mapping.AttributeMapping;
import org.hibernate.metamodel.mapping.EmbeddableValuedModelPart;
import org.hibernate.metamodel.mapping.EntityAssociationMapping;
import org.hibernate.metamodel.mapping.EntityMappingType;
import org.hibernate.metamodel.mapping.ForeignKeyDescriptor;
import org.hibernate.metamodel.mapping.ManagedMappingType;
import org.hibernate.metamodel.mapping.ModelPart;
import org.hibernate.metamodel.mapping.PluralAttributeMapping;
import org.hibernate.persister.entity.EntityPersister;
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
            AttributeMapping attribute = owner.findAttributeMapping(segments[i]);
            if (attribute instanceof EntityAssociationMapping association) {
                String below = String.join(".", Arrays.asList(segments).subList(i + 1, segments.length));
                boolean local = below.isEmpty() ? association.isReferenceToPrimaryKey()
                        : association.isFkOptimizationAllowed()
                                && association.getTargetKeyPropertyNames().contains(below);
                return local && ownColumn(association, persister, table) ? ForeignKeyColumn.LOCAL_COLUMN
                        : ForeignKeyColumn.JOINS;
            }
            ModelPart part = attribute;
            if (attribute instanceof PluralAttributeMapping collection) {
                part = collection.getElementDescriptor();
                table = collection.getSeparateCollectionTable();
            }
            owner = part instanceof EmbeddableValuedModelPart embedded ? embedded.getEmbeddableTypeDescriptor() : null;
        }
        return ForeignKeyColumn.UNKNOWN;
    }

    /**
     * Whether {@code association}'s foreign key is a column of {@code entity}'s own table, or of {@code collection},
     * that of the element collection it is in, with no forced join.
     */
    private static boolean ownColumn(EntityAssociationMapping association, EntityPersister entity,
            String collection) {
        ForeignKeyDescriptor key = association.getForeignKeyDescriptor();
        boolean[] formula = new boolean[1];
        key.getKeyPart().forEachSelectable((index, selectable) -> formula[0] |= selectable.isFormula());
        return association.getSideNature() == ForeignKeyDescriptor.Nature.KEY && !hasNotFoundAction(association)
                && !formula[0] && (collection == null ? holdsTable(entity, key.getKeyTable())
                        : sameTable(collection, key.getKeyTable()));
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
