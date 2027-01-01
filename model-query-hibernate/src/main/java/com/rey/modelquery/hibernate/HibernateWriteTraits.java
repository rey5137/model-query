package com.rey.modelquery.hibernate;

import com.rey.modelquery.core.WriteTrait;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.metamodel.mapping.ModelPart;
import org.hibernate.metamodel.mapping.ModelPartContainer;
import org.hibernate.persister.entity.AbstractEntityPersister;
import org.hibernate.persister.entity.JoinedSubclassEntityPersister;
import org.hibernate.persister.entity.SingleTableEntityPersister;
import org.hibernate.persister.entity.UnionSubclassEntityPersister;

/** Keeps mapping types out of the service loaded without Hibernate (R-VND-13). */
final class HibernateWriteTraits {

    enum Insert {
        NONE, LOSES_COLUMNS, FILTERS_CONFLICTS
    }

    private record Root(Optional<List<WriteTrait>> traits, Insert insert) {}

    // No persister, factory or paths in the values. Each command gets its own column comparison.
    private static final Map<SessionFactoryImplementor, Map<Class<?>, Root>> CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private HibernateWriteTraits() {}

    static Optional<List<WriteTrait>> of(SessionFactoryImplementor factory, Class<?> entity, Set<String> written,
            Set<String> conflictAssigned) {
        Root facts = CACHE.computeIfAbsent(factory, f -> new ConcurrentHashMap<>())
                .computeIfAbsent(entity, type -> read(factory, type));
        if (facts.insert() == Insert.NONE || facts.insert() == Insert.FILTERS_CONFLICTS && conflictAssigned.isEmpty()) {
            return facts.traits();
        }
        var root = (AbstractEntityPersister) factory.getMappingMetamodel().getEntityDescriptor(entity);
        if (facts.insert() == Insert.LOSES_COLUMNS) {
            var ids = Set.of(root.getIdentifierColumnNames());
            for (String path : written) {
                if (!ids.containsAll(columns(root, path))) {
                    return lost(path);
                }
            }
            return root.isVersioned() ? lost(root.getVersionMapping().asAttributeMapping().getAttributeName())
                    : facts.traits();
        }

        var inserted = new HashSet<String>();
        written.forEach(path -> inserted.addAll(columns(root, path)));
        if (root.isVersioned()) {
            inserted.add(root.getVersionColumnName());
        }
        for (String path : conflictAssigned) {
            var assigned = columns(root, path);
            if (!assigned.isEmpty() && (HibernateLine.assignsEachColumn()
                    ? !inserted.containsAll(assigned) : Collections.disjoint(inserted, assigned))) {
                return Optional.of(List.of(new WriteTrait(WriteTrait.Kind.CONFLICT_SKIPS_COLUMN, path, "")));
            }
        }
        return facts.traits();
    }

    private static Optional<List<WriteTrait>> lost(String path) {
        return Optional.of(List.of(new WriteTrait(WriteTrait.Kind.INSERT_LOSES_COLUMN, path, "")));
    }

    private static Set<String> columns(AbstractEntityPersister root, String path) {
        ModelPart part = root;
        for (String segment : path.split("\\.")) {
            if (!(part instanceof ModelPartContainer container)) {
                return Set.of();
            }
            part = container.findSubPart(segment, null);
        }
        if (part == null) {
            return Set.of();
        }
        var columns = new HashSet<String>();
        part.forEachSelectable((i, selectable) -> columns.add(selectable.getSelectionExpression()));
        return columns;
    }

    private static Root read(SessionFactoryImplementor factory, Class<?> entity) {
        if (!(factory.getMappingMetamodel().findEntityDescriptor(entity) instanceof AbstractEntityPersister root)) {
            return new Root(Optional.empty(), Insert.NONE);
        }
        var traits = new ArrayList<WriteTrait>();
        boolean abstractRoot = root.isAbstract() && Modifier.isAbstract(entity.getModifiers());
        if (abstractRoot) {
            traits.add(new WriteTrait(WriteTrait.Kind.ABSTRACT, "", "abstract"));
            var discriminator = root.getDiscriminatorMapping();
            if (!(root instanceof SingleTableEntityPersister) || discriminator == null
                    || discriminator.hasPhysicalColumn()) {
                traits.add(new WriteTrait(WriteTrait.Kind.UNREADABLE_ROW, "", ""));
            }
        }
        Insert insert = Insert.NONE;
        if (multiple(root)) {
            if (root instanceof UnionSubclassEntityPersister) {
                if (!abstractRoot) {
                    insert = insert(root);
                }
            } else {
                String detail = root instanceof JoinedSubclassEntityPersister ? "JOINED inheritance"
                        : "a @SecondaryTable or a to-one's @JoinTable";
                traits.add(new WriteTrait(WriteTrait.Kind.MULTIPLE_TABLES, "", detail));
            }
        }
        return new Root(Optional.of(List.copyOf(traits)), insert);
    }

    private static Insert insert(AbstractEntityPersister root) {
        try {
            var strategy = root.getSqmMultiTableInsertStrategy();
            return HibernateLine.insertColumnsByTableId() ? Hibernate7Mutations.insert(strategy)
                    : Hibernate6Mutations.insert(strategy);
        } catch (LinkageError unavailable) {
            return Insert.NONE;
        }
    }

    private static boolean multiple(AbstractEntityPersister root) {
        try {
            var type = AbstractEntityPersister.class;
            try {
                return (boolean) type.getMethod("hasMultipleTables").invoke(root);
            } catch (NoSuchMethodException onSix) {
                return (boolean) type.getMethod("isMultiTable").invoke(root);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read the table mapping of " + root.getEntityName(), e);
        }
    }
}
