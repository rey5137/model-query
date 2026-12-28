package com.rey.modelquery.hibernate;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.UniqueKey;
import com.rey.modelquery.core.UniqueKey.Origin;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import org.hibernate.Version;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.spi.BootstrapContext;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.integrator.spi.Integrator;
import org.hibernate.mapping.BasicValue;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.Component;
import org.hibernate.mapping.PersistentClass;
import org.hibernate.mapping.Property;
import org.hibernate.mapping.Table;
import org.hibernate.mapping.UnionSubclass;
import org.hibernate.metamodel.mapping.AttributeMapping;
import org.hibernate.metamodel.mapping.BasicValuedModelPart;
import org.hibernate.metamodel.mapping.EmbeddableValuedModelPart;
import org.hibernate.metamodel.mapping.NaturalIdMapping;
import org.hibernate.service.spi.SessionFactoryServiceRegistry;

/** Captures the physical column bindings before Hibernate drops its boot model. */
@Incubating
public final class HibernateUniqueKeys implements Integrator {

    @Incubating
    private static final System.Logger LOG = System.getLogger(HibernateUniqueKeys.class.getName());
    @Incubating
    private static final Map<SessionFactoryImplementor, Map<Class<?>, List<UniqueKey>>> TABLE_KEYS =
            Collections.synchronizedMap(new WeakHashMap<>());
    @Incubating
    private static final Field BOOT_UNIQUE_KEYS = bootUniqueKeysField();

    @Incubating
    private record Attribute(String path, boolean mutable) {
    }

    @Incubating
    public HibernateUniqueKeys() {
    }

    @Incubating
    @Override
    public void integrate(Metadata metadata, BootstrapContext bootstrap, SessionFactoryImplementor factory) {
        try {
            HibernateColumnRules.capture(metadata, factory);
        } catch (RuntimeException | LinkageError failed) {
            System.getLogger(HibernateColumnRules.class.getName()).log(System.Logger.Level.WARNING,
                    "model-query could not read column defaults from Hibernate''s boot model ({0})", failed.toString());
        }
        try {
            if (BOOT_UNIQUE_KEYS != null) {
                TABLE_KEYS.put(factory, capture(metadata));
            }
        } catch (IllegalAccessException | RuntimeException | LinkageError failed) {
            // Optional evidence never stops a boot: with no snapshot, core reads the keys from the annotations.
            LOG.log(System.Logger.Level.WARNING,
                    "model-query could not read the unique keys from Hibernate''s boot model ({0})", failed.toString());
        }
    }

    @Incubating
    static Map<Class<?>, List<UniqueKey>> capture(Metadata metadata) throws IllegalAccessException {
        Map<Class<?>, List<UniqueKey>> keys = new HashMap<>();
        for (PersistentClass entity : metadata.getEntityBindings()) {
            if (entity.getClassName() != null
                    && entity.getDirectSubclasses().stream().noneMatch(UnionSubclass.class::isInstance)) {
                declaredKeys(entity).ifPresent(tableKeys -> keys.put(entity.getMappedClass(), tableKeys));
            }
        }
        return Map.copyOf(keys);
    }

    @Incubating
    private static Field bootUniqueKeysField() {
        // On 6.6 and 7.4, getUniqueKeys() cleanses the boot map and can reorder the primary key (D-277).
        String version = Version.getVersionString();
        if (!version.startsWith("6.6.") && !version.startsWith("7.4.")) {
            return null;
        }
        try {
            Field field = Table.class.getDeclaredField("uniqueKeys");
            return field.getGenericType() instanceof ParameterizedType type && type.getRawType() == Map.class
                    && Arrays.equals(type.getActualTypeArguments(),
                            new Class<?>[] {String.class, org.hibernate.mapping.UniqueKey.class})
                    && field.trySetAccessible() ? field : null;
        } catch (NoSuchFieldException | SecurityException unavailable) {
            return null;
        }
    }

    @Incubating
    @Override
    public void disintegrate(SessionFactoryImplementor factory, SessionFactoryServiceRegistry registry) {
        TABLE_KEYS.remove(factory);
        HibernateColumnRules.remove(factory);
    }

    @Incubating
    static Optional<List<UniqueKey>> uniqueKeys(SessionFactoryImplementor factory, Class<?> entity) {
        Map<Class<?>, List<UniqueKey>> snapshot = TABLE_KEYS.get(factory);
        if (snapshot == null) {
            return Optional.empty();
        }
        var metamodel = factory.getMappingMetamodel();
        List<UniqueKey> tableKeys = snapshot.get(entity);
        if (tableKeys == null) {
            return metamodel.isEntityClass(entity) ? Optional.of(List.of()) : Optional.empty();
        }
        NaturalIdMapping naturalId = metamodel.getEntityDescriptor(entity).getNaturalIdMapping();
        if (naturalId == null) {
            return Optional.of(tableKeys);
        }
        Set<String> paths = new HashSet<>();
        if (!naturalId.getNaturalIdAttributes().stream().allMatch(attribute -> naturalPath("", attribute, paths))) {
            return Optional.of(tableKeys);
        }
        List<UniqueKey> keys = new ArrayList<>();
        keys.add(new UniqueKey(paths, Origin.NATURAL_ID, naturalId.isMutable()));
        tableKeys.stream().filter(key -> key.hasAliases() || !key.attributes().equals(paths)).forEach(keys::add);
        return Optional.of(List.copyOf(keys));
    }

    @Incubating
    private static boolean naturalPath(String prefix, AttributeMapping attribute, Set<String> paths) {
        String path = prefix + attribute.getAttributeName();
        if (attribute instanceof EmbeddableValuedModelPart embedded) {
            var mapping = embedded.getEmbeddableTypeDescriptor();
            for (int i = 0; i < mapping.getNumberOfAttributeMappings(); i++) {
                if (!naturalPath(path + ".", mapping.getAttributeMapping(i), paths)) {
                    return false;
                }
            }
            return true;
        }
        return attribute instanceof BasicValuedModelPart && paths.add(path);
    }

    @Incubating
    private static Optional<List<UniqueKey>> declaredKeys(PersistentClass entity) throws IllegalAccessException {
        Map<Table, Map<Column, List<Attribute>>> attributes = new LinkedHashMap<>();
        Table unionTable = entity instanceof UnionSubclass ? entity.getTable() : null;
        boolean naturalId = false;
        for (Property property : entity.getPropertyClosure()) {
            naturalId |= property.isNaturalIdentifier();
            bind("", property, entity.isMutable(), unionTable, attributes);
        }
        List<UniqueKey> keys = new ArrayList<>();
        for (var entry : attributes.entrySet()) {
            Table table = entry.getKey();
            Map<Column, List<Attribute>> columns = entry.getValue();
            Set<Set<Column>> seen = new HashSet<>();
            for (Column column : columns.keySet()) {
                if (column.isUnique()) {
                    addKey(List.of(column), Origin.COLUMN, columns, seen, keys);
                }
            }
            for (Object value : ((Map<?, ?>) BOOT_UNIQUE_KEYS.get(table)).values()) {
                var key = (org.hibernate.mapping.UniqueKey) value;
                addKey(key.getColumns(), Origin.CONSTRAINT, columns, seen, keys);
            }
            // getColumns() throws on a functional index; one with an expression is no key on its plain columns.
            table.getIndexes().values().stream().filter(index -> index.isUnique())
                    .map(index -> index.getSelectables())
                    .filter(selectables -> selectables.stream().allMatch(Column.class::isInstance))
                    .forEach(selectables -> addKey(selectables.stream().map(Column.class::cast).toList(),
                            Origin.CONSTRAINT, columns, seen, keys));
        }
        // The runtime descriptor supplies natural-id paths after boot.
        return naturalId || !keys.isEmpty() ? Optional.of(List.copyOf(keys)) : Optional.empty();
    }

    @Incubating
    private static void bind(String prefix, Property property, boolean mutable, Table unionTable,
            Map<Table, Map<Column, List<Attribute>>> attributes) {
        String path = prefix + property.getName();
        boolean canUpdate = mutable && property.isUpdateable();
        if (property.getValue() instanceof Component component) {
            for (Property member : component.getProperties()) {
                bind(path + ".", member, canUpdate, unionTable, attributes);
            }
        } else if (property.getValue() instanceof BasicValue value && value.getSelectables().size() == 1
                && value.getSelectables().get(0) instanceof Column binding) {
            Table table = unionTable == null ? value.getTable() : unionTable;
            Column column = table.getColumn(binding);
            if (column != null) {
                attributes.computeIfAbsent(table, ignored -> new LinkedHashMap<>())
                        .computeIfAbsent(column, ignored -> new ArrayList<>()).add(new Attribute(path, canUpdate));
            }
        }
    }

    @Incubating
    private static void addKey(List<Column> constraint, Origin origin, Map<Column, List<Attribute>> columns,
            Set<Set<Column>> seen, List<UniqueKey> keys) {
        Set<Column> physicalKey = Set.copyOf(constraint);
        if (physicalKey.isEmpty() || physicalKey.size() != constraint.size()
                || !columns.keySet().containsAll(physicalKey) || !seen.add(physicalKey)) {
            return;
        }
        var paths = new ArrayList<Set<String>>(constraint.size());
        Set<String> updatable = new HashSet<>();
        for (Column column : constraint) {
            Set<String> aliases = new HashSet<>();
            for (Attribute attribute : columns.get(column)) {
                aliases.add(attribute.path());
                if (attribute.mutable()) {
                    updatable.add(attribute.path());
                }
            }
            paths.add(aliases);
        }
        keys.add(UniqueKey.withAliases(paths, origin, updatable));
    }
}
