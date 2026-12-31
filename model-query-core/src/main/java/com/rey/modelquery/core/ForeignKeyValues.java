package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.PluralAttribute;
import jakarta.persistence.metamodel.SingularAttribute;
import java.util.Optional;
import java.util.Set;

/** The provider's view of the values a write binds, for one execution (R-WRT-55). */
@EngineFacing
@Incubating
public interface ForeignKeyValues {

    /** Empty for no answer, otherwise the names of the missing referenced attributes, empty if complete. */
    Optional<Set<String>> missingKeyAttributes(Class<?> entity, String toOne, Object value);

    /** Check every mapped member before relying on a proxy to delegate access to its implementation. */
    static boolean propertyAccess(ManagedType<?> type, Set<ManagedType<?>> visited) {
        if (!visited.add(type)) {
            return true;
        }
        for (var attribute : type.getAttributes()) {
            if (!(attribute.getJavaMember() instanceof java.lang.reflect.Method)) {
                return false;
            }
            var part = attribute instanceof SingularAttribute<?, ?> single ? single.getType()
                    : ((PluralAttribute<?, ?, ?>) attribute).getElementType();
            if (part instanceof jakarta.persistence.metamodel.EmbeddableType<?> embedded
                    && !propertyAccess(embedded, visited)) {
                return false;
            }
            if (attribute instanceof jakarta.persistence.metamodel.MapAttribute<?, ?, ?> map
                    && map.getKeyType() instanceof jakarta.persistence.metamodel.EmbeddableType<?> keyEmbedded
                    && !propertyAccess(keyEmbedded, visited)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The names of the target's attributes the foreign key of {@code toOne} references, by full path. Empty for no
     * answer. A discriminated association references no attribute of its own, which is an empty set.
     */
    Optional<Set<String>> referencedAttributes(Class<?> entity, String toOne);
}
