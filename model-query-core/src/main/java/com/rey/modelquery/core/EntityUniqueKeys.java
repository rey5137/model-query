package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.Table;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.Metamodel;
import java.lang.reflect.AnnotatedElement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The portable annotation evidence for R-SRC-26, using JPA's choice of persistent field or getter. */
@Incubating
final class EntityUniqueKeys {

    @Incubating
    private EntityUniqueKeys() {}

    @Incubating
    private record ColumnBinding(Column column, Class<?> defaultOwner) {
        @Incubating
        boolean onTable(Class<?> owner, String name) {
            return column.table().isEmpty() ? defaultOwner.equals(owner) : normalize(column.table()).equals(name);
        }

        @Incubating
        boolean sameTable(ColumnBinding other) {
            if (column.table().isEmpty()) {
                return other.onTable(defaultOwner, normalize(tableName(defaultOwner)));
            }
            if (other.column.table().isEmpty()) {
                return onTable(other.defaultOwner, normalize(tableName(other.defaultOwner)));
            }
            return normalize(column.table()).equals(normalize(other.column.table()));
        }
    }

    @Incubating
    static String tablePerClassRefusal(EntityType<?> target, Metamodel metamodel) {
        Class<?> entity = target.getJavaType();
        if (strategy(entity) != InheritanceType.TABLE_PER_CLASS) {
            return null;
        }
        if (metamodel == null
                || metamodel.getEntities().stream().noneMatch(type -> entity.equals(type.getJavaType()))) {
            return "TABLE_PER_CLASS requires provider keys or a metamodel that establishes the target is a leaf";
        }
        return metamodel.getEntities().stream().map(EntityType::getJavaType)
                .anyMatch(type -> !entity.equals(type) && entity.isAssignableFrom(type))
                ? "a non-leaf TABLE_PER_CLASS target has no key over the union" : null;
    }

    @Incubating
    static String refusal(EntityType<?> target, Metamodel metamodel) {
        String tablePerClass = tablePerClassRefusal(target, metamodel);
        if (tablePerClass != null) {
            return tablePerClass;
        }
        Class<?> entity = target.getJavaType();
        if (!tableOwner(entity).equals(entity) && entity.isAnnotationPresent(Table.class)) {
            return "@Table on a SINGLE_TABLE subclass supplies no unique key";
        }
        return null;
    }

    @Incubating
    static List<UniqueKey> reflect(EntityType<?> target, Set<String> requested) {
        var keys = new ArrayList<UniqueKey>();
        var columns = new LinkedHashMap<String, ColumnBinding>();
        Class<?> owner = tableOwner(target.getJavaType());
        columns(target, "", owner, Map.of(), columns);
        for (var entry : columns.entrySet()) {
            Column column = entry.getValue().column();
            if (column.unique()) {
                keys.add(new UniqueKey(Set.of(entry.getKey()), UniqueKey.Origin.COLUMN, column.updatable()));
            }
        }
        if (requested.size() == 1) {
            String path = requested.iterator().next();
            ColumnBinding binding = columns.get(path);
            if (binding != null && !binding.column().unique() && hasUniqueAlias(binding, columns)) {
                keys.add(new UniqueKey(requested, UniqueKey.Origin.COLUMN, binding.column().updatable()));
            }
        }
        tableConstraints(keys, owner, columns, requested);
        if (strategy(owner) == InheritanceType.JOINED) {
            for (Class<?> ancestor = owner.getSuperclass(); ancestor != null; ancestor = ancestor.getSuperclass()) {
                if (ancestor.isAnnotationPresent(Entity.class)) {
                    tableConstraints(keys, ancestor, columns, requested);
                }
            }
        }
        return List.copyOf(keys);
    }

    @Incubating
    private static boolean hasUniqueAlias(ColumnBinding binding, Map<String, ColumnBinding> columns) {
        return !binding.column().name().isBlank() && columns.values().stream()
                .anyMatch(other -> other.column().unique() && binding.sameTable(other)
                        && normalize(binding.column().name()).equals(normalize(other.column().name())));
    }

    @Incubating
    private static void tableConstraints(List<UniqueKey> keys, Class<?> owner, Map<String, ColumnBinding> columns,
            Set<String> requested) {
        Table table = owner.getDeclaredAnnotation(Table.class);
        if (table == null) {
            return;
        }
        String tableName = normalize(tableName(owner));
        var paths = new HashMap<String, Set<String>>();
        columns.forEach((path, binding) -> {
            Column column = binding.column();
            if (!column.name().isBlank() && binding.onTable(owner, tableName)) {
                paths.computeIfAbsent(normalize(column.name()), unused -> new HashSet<>()).add(path);
            }
        });
        for (var constraint : table.uniqueConstraints()) {
            constraint(keys, paths, columns, requested, constraint.columnNames());
        }
        for (var index : table.indexes()) {
            if (index.unique()) {
                String columnsWithoutOrder = index.columnList().replaceAll("(?i)\\s+(asc|desc)(?=\\s*(,|$))", "");
                constraint(keys, paths, columns, requested, columnsWithoutOrder.split(",", -1));
            }
        }
    }

    @Incubating
    private static void constraint(List<UniqueKey> keys, Map<String, Set<String>> paths,
            Map<String, ColumnBinding> columns, Set<String> requested, String[] constraint) {
        var attributes = new HashSet<String>();
        for (String column : constraint) {
            Set<String> candidates = paths.getOrDefault(normalize(column), Set.of());
            if (candidates.isEmpty()) {
                return;
            }
            // Aliases cover the same physical column. Prefer a requested path without expanding every combination.
            String path = candidates.stream().filter(requested::contains).min(String::compareTo)
                    .orElseGet(() -> candidates.stream().min(String::compareTo).orElseThrow());
            if (!attributes.add(path)) {
                return;
            }
        }
        if (!attributes.isEmpty()) {
            boolean mutable = attributes.stream().map(columns::get).map(ColumnBinding::column)
                    .anyMatch(Column::updatable);
            keys.add(new UniqueKey(attributes, UniqueKey.Origin.CONSTRAINT, mutable));
        }
    }

    @Incubating
    private static void columns(ManagedType<?> type, String prefix, Class<?> defaultOwner,
            Map<String, Column> overrides, Map<String, ColumnBinding> columns) {
        var effective = new HashMap<>(overrides);
        for (Class<?> owner = type.getJavaType(); owner != null; owner = owner.getSuperclass()) {
            overrides(owner, prefix, effective);
        }
        Class<?> entity = type.getJavaType();
        boolean joinedRoot = prefix.isEmpty() && strategy(entity) == InheritanceType.JOINED;
        for (var attr : type.getSingularAttributes()) {
            if (attr.isId() || !(attr.getJavaMember() instanceof AnnotatedElement member)) {
                continue;
            }
            String path = prefix + attr.getName();
            Class<?> owner = joinedRoot ? joinedOwner(entity, attr.getDeclaringType().getJavaType()) : defaultOwner;
            if (attr.getPersistentAttributeType() == Attribute.PersistentAttributeType.EMBEDDED) {
                var nested = new HashMap<>(effective);
                overrides(member, path + ".", nested);
                columns((ManagedType<?>) attr.getType(), path + ".", owner, nested, columns);
            } else if (attr.getPersistentAttributeType() == Attribute.PersistentAttributeType.BASIC) {
                Column column = effective.getOrDefault(path, member.getAnnotation(Column.class));
                if (column != null) {
                    columns.put(path, new ColumnBinding(column, owner));
                }
            }
        }
    }

    @Incubating
    private static void overrides(AnnotatedElement element, String prefix, Map<String, Column> effective) {
        for (var override : element.getAnnotationsByType(AttributeOverride.class)) {
            effective.putIfAbsent(prefix + override.name(), override.column());
        }
    }

    @Incubating
    private static Class<?> tableOwner(Class<?> entity) {
        if (strategy(entity) != InheritanceType.SINGLE_TABLE) {
            return entity;
        }
        Class<?> root = entity;
        for (Class<?> type = entity.getSuperclass(); type != null; type = type.getSuperclass()) {
            if (type.isAnnotationPresent(Entity.class)) {
                root = type;
            }
        }
        return root;
    }

    @Incubating
    private static Class<?> joinedOwner(Class<?> entity, Class<?> declaration) {
        Class<?> owner = entity;
        for (Class<?> type = entity; type != null; type = type.getSuperclass()) {
            if (type.isAnnotationPresent(Entity.class)) {
                owner = type;
            }
            if (type.equals(declaration)) {
                return owner;
            }
        }
        return entity;
    }

    @Incubating
    private static String tableName(Class<?> owner) {
        Table table = owner.getDeclaredAnnotation(Table.class);
        if (table != null && !table.name().isBlank()) {
            return table.name();
        }
        Entity entity = owner.getDeclaredAnnotation(Entity.class);
        return entity == null || entity.name().isBlank() ? owner.getSimpleName() : entity.name();
    }

    @Incubating
    private static InheritanceType strategy(Class<?> entity) {
        for (Class<?> type = entity; type != null; type = type.getSuperclass()) {
            var inheritance = type.getDeclaredAnnotation(Inheritance.class);
            if (inheritance != null) {
                return inheritance.strategy();
            }
        }
        return InheritanceType.SINGLE_TABLE;
    }

    @Incubating
    private static String normalize(String identifier) {
        String name = identifier.strip();
        int end = name.length() - 1;
        if (end > 0) {
            char opening = name.charAt(0);
            char closing = name.charAt(end);
            if (((opening == '"' || opening == '`') && closing == opening)
                    || (opening == '[' && closing == ']')) {
                return '"' + name.substring(1, end) + '"';
            }
        }
        return name.toLowerCase(Locale.ROOT);
    }
}
