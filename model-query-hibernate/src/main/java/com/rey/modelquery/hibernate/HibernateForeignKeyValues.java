package com.rey.modelquery.hibernate;

import com.rey.modelquery.core.ForeignKeyValues;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.hibernate.Hibernate;
import org.hibernate.LazyInitializationException;
import org.hibernate.TransientObjectException;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.metamodel.mapping.AttributeMapping;
import org.hibernate.metamodel.mapping.DiscriminatedAssociationModelPart;
import org.hibernate.metamodel.mapping.EmbeddableMappingType;
import org.hibernate.metamodel.mapping.EmbeddableValuedModelPart;
import org.hibernate.metamodel.mapping.EntityAssociationMapping;
import org.hibernate.metamodel.mapping.EntityIdentifierMapping;
import org.hibernate.metamodel.mapping.ModelPart;
import org.hibernate.metamodel.mapping.NonAggregatedIdentifierMapping;
import org.hibernate.metamodel.mapping.VirtualModelPart;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.proxy.HibernateProxy;

/** Reads the key with the mapping that breaks the value into JDBC parameters (D-436). */
record HibernateForeignKeyValues(SessionFactoryImplementor factory, EntityManager em) implements ForeignKeyValues {

    @Override
    public Optional<Set<String>> missingKeyAttributes(Class<?> entity, String toOne, Object value) {
        var path = HibernateForeignKeys.find(factory, entity, toOne);
        if (path != null && !path.below().isEmpty()) {
            return missingKeyAttributes(target(path), path.below(), value);
        }
        var missing = new TreeSet<String>();
        if (path != null && path.association().getForeignKeyDescriptor() != null) {
            inspect(path.association(), value, "", missing);
            return Optional.of(missing);
        }
        // A discriminated association binds the entity's identifier.
        var type = discriminated(entity, toOne) ? entityDescriptor(value) : null;
        if (type == null) {
            return Optional.empty();
        }
        identifier(type.getIdentifierMapping(), value, "", missing);
        return Optional.of(missing);
    }

    private static Class<?> target(HibernateForeignKeys.Path path) {
        return path.association().getAssociatedEntityMappingType().getJavaType().getJavaTypeClass();
    }

    private boolean discriminated(Class<?> entity, String toOne) {
        var descriptor = factory.getMappingMetamodel().findEntityDescriptor(entity);
        return descriptor != null && descriptor.findByPath(toOne) instanceof DiscriminatedAssociationModelPart;
    }

    /** Resolve the mapped entity without initializing a proxy, walking up past unmapped subclasses. */
    private EntityPersister entityDescriptor(Object value) {
        var mappings = factory.getMappingMetamodel();
        var proxy = HibernateProxy.extractLazyInitializer(value);
        if (proxy != null) {
            return mappings.getEntityDescriptor(proxy.getEntityName());
        }
        for (Class<?> type = value.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            var descriptor = mappings.findEntityDescriptor(type);
            if (descriptor != null) {
                return descriptor;
            }
        }
        return null;
    }

    private boolean managed(Object value) {
        try {
            return em.contains(value);
        } catch (IllegalArgumentException unmapped) {
            return false;
        }
    }

    private void inspect(EntityAssociationMapping association, Object value, String prefix, Set<String> missing) {
        var target = association.getForeignKeyDescriptor().getTargetPart();
        if (association.isReferenceToPrimaryKey() && target instanceof EntityIdentifierMapping id) {
            identifier(id, value, prefix, missing);
            return;
        }
        var names = new ArrayList<String>();
        names(target, prefix, names);
        var proxy = HibernateProxy.extractLazyInitializer(value);
        // SimpleForeignKeyDescriptor unwraps the proxy. The embedded descriptor reads the instance itself.
        if (proxy != null && target instanceof EmbeddableValuedModelPart
                && (!managed(value) || !ForeignKeyValues.propertyAccess(
                        em.getMetamodel().entity(proxy.getPersistentClass()), new HashSet<>()))) {
            missing.addAll(names);
            return;
        }
        if (proxy == null) {
            for (String name : names) {
                if (!Hibernate.isPropertyInitialized(value, name.substring(prefix.length()).split("\\.")[0])) {
                    missing.add(name);
                }
            }
        }
        if (!missing.isEmpty()) {
            return;
        }
        try {
            if (target instanceof EmbeddableValuedModelPart embedded) {
                Object component = embedded instanceof AttributeMapping attr && !(embedded instanceof VirtualModelPart)
                        ? attr.getValue(value) : value;
                if (component != null) {
                    nested(embedded.getEmbeddableTypeDescriptor(), component, childPrefix(embedded, prefix), missing);
                }
            }
            var absent = new TreeSet<String>();
            association.forEachJdbcValue(value, names, absent, (index, attributes, nulls, jdbc, mapping) -> {
                if (jdbc == null) {
                    nulls.add(attributes.get(index));
                }
            }, em.unwrap(SharedSessionContractImplementor.class));
            if (!absent.isEmpty() && (!managed(value) || !Hibernate.isInitialized(value))) {
                missing.addAll(absent);
            }
        } catch (LazyInitializationException | TransientObjectException unavailable) {
            missing.addAll(names);
        }
    }

    /** Read the identifier itself, independently of the unsaved-value test on a version or generator. */
    private void identifier(EntityIdentifierMapping id, Object value, String prefix, Set<String> missing) {
        var proxy = HibernateProxy.extractLazyInitializer(value);
        Object key = proxy == null ? id.getIdentifier(value) : proxy.getInternalIdentifier();
        var names = new ArrayList<String>();
        names(id, prefix, names);
        if (key == null) {
            missing.addAll(names);
        } else if (id instanceof EmbeddableValuedModelPart embedded) {
            // An IdClass holds the mapped identifier values, not the entity's virtual id fields.
            nested(id instanceof NonAggregatedIdentifierMapping composite ? composite.getIdentifierValueMapper()
                    : embedded.getEmbeddableTypeDescriptor(), key, childPrefix(embedded, prefix), missing);
            if (missing.isEmpty()) {
                id.forEachJdbcValue(key, names, missing, (index, attributes, absent, jdbc, mapping) -> {
                    if (jdbc == null) {
                        absent.add(attributes.get(index));
                    }
                }, em.unwrap(SharedSessionContractImplementor.class));
            }
        }
    }

    private void nested(EmbeddableMappingType type, Object value, String prefix, Set<String> missing) {
        for (int i = 0; i < type.getNumberOfAttributeMappings(); i++) {
            var part = type.getAttributeMapping(i);
            if (part instanceof EntityAssociationMapping association) {
                Object target = part.getValue(value);
                if (target != null) {
                    inspect(association, target, prefix + part.getAttributeName() + ".", missing);
                }
            } else if (part instanceof EmbeddableValuedModelPart child) {
                Object component = part.getValue(value);
                if (component != null) {
                    nested(child.getEmbeddableTypeDescriptor(), component,
                            prefix + part.getAttributeName() + ".", missing);
                }
            }
        }
    }

    private static String childPrefix(EmbeddableValuedModelPart embedded, String prefix) {
        return embedded instanceof AttributeMapping attribute && !(embedded instanceof VirtualModelPart)
                ? prefix + attribute.getAttributeName() + "." : prefix;
    }

    /** In JDBC order. Synthetic alternate keys and non-aggregated ids have no attribute name of their own. */
    private static void names(ModelPart part, String prefix, List<String> names) {
        if (part instanceof EntityAssociationMapping nested) {
            names(nested.getForeignKeyDescriptor().getTargetPart(), prefix + part.getPartName() + ".", names);
        } else if (part instanceof EmbeddableValuedModelPart embedded) {
            String next = childPrefix(embedded, prefix);
            var type = embedded.getEmbeddableTypeDescriptor();
            for (int i = 0; i < type.getNumberOfAttributeMappings(); i++) {
                names(type.getAttributeMapping(i), next, names);
            }
        } else {
            String name = part instanceof EntityIdentifierMapping id ? id.getAttributeName() : part.getPartName();
            names.add(prefix + name);
        }
    }

    @Override
    public Optional<Set<String>> referencedAttributes(Class<?> entity, String toOne) {
        var path = HibernateForeignKeys.find(factory, entity, toOne);
        if (path != null && !path.below().isEmpty()) {
            return referencedAttributes(target(path), path.below());
        }
        if (path == null || path.association().getForeignKeyDescriptor() == null) {
            return discriminated(entity, toOne) ? Optional.of(Set.of()) : Optional.empty();
        }
        var association = path.association();
        var names = new ArrayList<String>();
        names(association.isReferenceToPrimaryKey() ? association.getAssociatedEntityMappingType()
                .getIdentifierMapping() : association.getForeignKeyDescriptor().getTargetPart(), "", names);
        return Optional.of(Set.copyOf(names));
    }
}
