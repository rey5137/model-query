package com.rey.modelquery.hibernate;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.regex.Pattern;
import org.hibernate.boot.Metadata;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.mapping.BasicValue;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.Component;
import org.hibernate.mapping.Property;
import org.hibernate.mapping.SingleTableSubclass;
import org.hibernate.mapping.Table;

/**
 * D-432. A default or generator on any alias can fill the same physical column. Group aliases at boot,
 * before defaults disappear from the runtime mapping. Keep only names so a snapshot cannot pin its factory.
 */
final class HibernateColumnRules {
    enum Defaults {
        NONE, FILLED, DEFINITION, UNKNOWN
    }

    // Column options are free-form DDL on Hibernate 7. Hibernate 6 has no such member.
    private static final Method OPTIONS = HibernateMutations.getter(Column.class, "getOptions", String.class);

    // Only plain type declarations prove the absence of a default on a shared table.
    private static final Pattern PLAIN_TYPE = Pattern.compile(
            "(?:int|integer|bigint|smallint|boolean|date|timestamp|real|double|text|varchar|uuid|numeric|decimal)"
                    + "(?:\\s*+\\(\\s*+[0-9]++\\s*+(?:,\\s*+[0-9]++\\s*+)?+\\))?+",
            Pattern.CASE_INSENSITIVE);

    private record PropertyKey(String entity, String path) {}
    private record PhysicalColumn(Table table, String name) {}
    private record Entry(Defaults defaults, Set<PropertyKey> aliases) {}
    private static final Map<SessionFactoryImplementor, Map<PropertyKey, Entry>> RULES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private HibernateColumnRules() {
    }

    static void capture(Metadata metadata, SessionFactoryImplementor factory) {
        Map<PhysicalColumn, Set<PropertyKey>> aliases = new HashMap<>();
        Map<PhysicalColumn, Defaults> filled = new HashMap<>();
        for (var entity : metadata.getEntityBindings()) {
            boolean shared = entity.getRootClass().getSubclasses().stream()
                    .anyMatch(SingleTableSubclass.class::isInstance);
            for (Property property : entity.getPropertyClosure()) {
                collect(shared, entity.getClassName(), "", property, aliases, filled);
            }
        }
        Map<PropertyKey, Entry> paths = new HashMap<>();
        aliases.forEach((key, names) -> {
            var entry = new Entry(filled.getOrDefault(key, Defaults.NONE), Set.copyOf(names));
            names.forEach(name -> paths.put(name, entry));
        });
        RULES.put(factory, Map.copyOf(paths));
    }

    private static void collect(boolean shared, String entity, String prefix, Property property,
            Map<PhysicalColumn, Set<PropertyKey>> aliases, Map<PhysicalColumn, Defaults> filled) {
        String path = prefix + property.getName();
        if (property.getValue() instanceof Component component) {
            for (var member : component.getProperties()) {
                collect(shared, entity, path + ".", member, aliases, filled);
            }
        } else if (property.getValue() instanceof BasicValue value) {
            for (var selectable : value.getSelectables()) {
                if (selectable instanceof Column column) {
                    var key = new PhysicalColumn(value.getTable(), column.getCanonicalName());
                    aliases.computeIfAbsent(key, unused -> new HashSet<>()).add(new PropertyKey(entity, path));
                    if (column.getDefaultValue() != null || column.getGeneratedAs() != null
                            || shared && hasOptions(column)) {
                        filled.put(key, Defaults.FILLED);
                    } else if (shared && unprovenDefinition(column.getSqlType())) {
                        filled.putIfAbsent(key, Defaults.DEFINITION);
                    }
                }
            }
        }
    }

    private static boolean hasOptions(Column column) {
        if (OPTIONS == null) {
            return false;
        }
        try {
            String options = (String) OPTIONS.invoke(column);
            return options != null && !options.isBlank();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static boolean unprovenDefinition(String definition) {
        return definition != null && !PLAIN_TYPE.matcher(definition.strip()).matches();
    }

    static Defaults defaults(SessionFactoryImplementor factory, Class<?> entity, String path) {
        var snapshot = RULES.get(factory);
        if (snapshot == null) {
            return Defaults.UNKNOWN;
        }
        var entry = snapshot.get(new PropertyKey(entity.getName(), path));
        if (entry == null) {
            return Defaults.NONE;
        }
        if (entry.defaults() != Defaults.NONE) {
            return entry.defaults();
        }
        for (var alias : entry.aliases()) {
            var descriptor = factory.getMappingMetamodel().findEntityDescriptor(alias.entity());
            if (descriptor == null) {
                return Defaults.UNKNOWN;
            }
            int dot = alias.path().indexOf('.');
            var attribute = descriptor.findAttributeMapping(dot < 0 ? alias.path() : alias.path().substring(0, dot));
            var generator = attribute == null ? null : attribute.getGenerator();
            if (generator != null && generator.generatedOnExecution()) {
                return Defaults.FILLED;
            }
        }
        return Defaults.NONE;
    }

    static void remove(SessionFactoryImplementor factory) {
        RULES.remove(factory);
    }
}
