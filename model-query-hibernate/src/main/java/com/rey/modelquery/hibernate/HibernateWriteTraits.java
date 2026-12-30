package com.rey.modelquery.hibernate;

import com.rey.modelquery.core.WriteTrait;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.persister.entity.AbstractEntityPersister;
import org.hibernate.persister.entity.JoinedSubclassEntityPersister;
import org.hibernate.persister.entity.UnionSubclassEntityPersister;

/** Keeps mapping types out of the service loaded without Hibernate (R-VND-13, D-435). */
final class HibernateWriteTraits {

    // No persister or factory in the values: a closed factory must be collectible.
    private static final Map<SessionFactoryImplementor, Map<Class<?>, Optional<List<WriteTrait>>>> CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private HibernateWriteTraits() {}

    static Optional<List<WriteTrait>> of(SessionFactoryImplementor factory, Class<?> entity) {
        return CACHE.computeIfAbsent(factory, f -> new ConcurrentHashMap<>())
                .computeIfAbsent(entity, type -> read(factory, type));
    }

    private static Optional<List<WriteTrait>> read(SessionFactoryImplementor factory, Class<?> entity) {
        if (!(factory.getMappingMetamodel().findEntityDescriptor(entity) instanceof AbstractEntityPersister root)) {
            return Optional.empty();
        }
        var traits = new ArrayList<WriteTrait>(2);
        if (root.isAbstract() && Modifier.isAbstract(entity.getModifiers())) {
            traits.add(new WriteTrait(WriteTrait.Kind.ABSTRACT, "", "abstract"));
        }
        try {
            Method multiple;
            try {
                multiple = AbstractEntityPersister.class.getMethod("hasMultipleTables");
            } catch (NoSuchMethodException onSix) {
                multiple = AbstractEntityPersister.class.getMethod("isMultiTable");
            }
            if ((boolean) multiple.invoke(root)) {
                String detail = root instanceof UnionSubclassEntityPersister ? WriteTrait.TABLE_PER_CLASS
                        : root instanceof JoinedSubclassEntityPersister ? "JOINED inheritance"
                        : "a @SecondaryTable or a to-one's @JoinTable";
                traits.add(new WriteTrait(WriteTrait.Kind.MULTIPLE_TABLES, "", detail));
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read the table mapping of " + entity.getName(), e);
        }
        return Optional.of(List.copyOf(traits));
    }
}
