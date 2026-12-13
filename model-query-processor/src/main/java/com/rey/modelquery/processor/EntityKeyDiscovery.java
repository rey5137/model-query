package com.rey.modelquery.processor;

import com.rey.modelquery.annotations.Incubating;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;

/** Key declarations visible to javac under the mapping rules in RFC 0031. */
@Incubating
final class EntityKeyDiscovery {

    @Incubating
    private static final String JPA = "jakarta.persistence.";
    @Incubating
    private static final String SINGLE_TABLE = "SINGLE_TABLE";
    @Incubating
    private static final String NATURAL_ID = "org.hibernate.annotations.NaturalId";

    @Incubating
    private final EntityMetamodel metamodel;
    @Incubating
    private final Set<TypeElement> entities;

    @Incubating
    EntityKeyDiscovery(EntityMetamodel metamodel, Set<TypeElement> entities) {
        this.metamodel = metamodel;
        this.entities = Set.copyOf(entities);
    }

    @Incubating
    record Match(String origin, boolean mutable, String refusal) {

        @Incubating
        static Match refused(String reason) {
            return new Match(null, false, reason);
        }
    }

    @Incubating
    private record Column(String name, String table, boolean unique, boolean updatable) {}

    @Incubating
    private record NaturalAttribute(boolean mutable, boolean basic) {}

    @Incubating
    private record ColumnBinding(Column column, TypeElement defaultOwner) {
        @Incubating
        boolean onTable(TypeElement owner, String name) {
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
    Match match(TypeElement target, Set<String> attributes) {
        var hierarchy = metamodel.hierarchy((DeclaredType) target.asType());
        String strategy = hierarchy.stream().map(DeclaredType::asElement)
                .map(type -> mirror(type, JPA + "Inheritance")).filter(java.util.Objects::nonNull)
                .map(annotation -> QueryModelReader.explicit(annotation, "strategy"))
                .filter(java.util.Objects::nonNull).map(Object::toString).findFirst().orElse(SINGLE_TABLE);
        if ("TABLE_PER_CLASS".equals(strategy)) {
            if (entities.stream().filter(type -> !type.equals(target))
                    .anyMatch(type -> metamodel.hierarchy((DeclaredType) type.asType()).stream()
                            .map(DeclaredType::asElement).anyMatch(target::equals))) {
                return Match.refused("a non-leaf TABLE_PER_CLASS target has no key over the union");
            }
            if (!entities.contains(target)) {
                return Match.refused("cannot establish that the TABLE_PER_CLASS target is a leaf");
            }
        }
        TypeElement owner = SINGLE_TABLE.equals(strategy)
                ? hierarchy.stream().map(DeclaredType::asElement).map(TypeElement.class::cast)
                        .filter(QueryModelReader::isEntity).findFirst().orElse(target)
                : target;
        boolean joined = "JOINED".equals(strategy);
        Function<Element, TypeElement> defaultOwner = joined
                ? declaration -> joinedOwner(hierarchy, declaration, target) : declaration -> owner;
        var columns = new HashMap<String, ColumnBinding>();
        var natural = new HashMap<String, NaturalAttribute>();
        collect(hierarchy, "", false, null, defaultOwner, Map.of(), columns, natural);
        boolean naturalIsBasic = natural.values().stream().allMatch(NaturalAttribute::basic);
        if (naturalIsBasic && attributes.equals(natural.keySet()) && !natural.isEmpty()) {
            return new Match("NATURAL_ID", natural.values().stream().anyMatch(NaturalAttribute::mutable), null);
        }
        if (attributes.size() == 1) {
            ColumnBinding binding = columns.get(attributes.iterator().next());
            if (binding != null && (binding.column().unique() || hasUniqueAlias(binding, columns))) {
                return new Match("COLUMN", binding.column().updatable(), null);
            }
        }
        List<TypeElement> tableOwners = joined ? hierarchy.stream().map(DeclaredType::asElement)
                .map(TypeElement.class::cast).filter(QueryModelReader::isEntity).toList() : List.of(owner);
        if (tableOwners.stream().anyMatch(tableOwner -> {
            AnnotationMirror table = mirror(tableOwner, JPA + "Table");
            return table != null && constraintMatches(table, tableOwner, columns, attributes);
        })) {
            boolean mutable = attributes.stream().map(columns::get).map(ColumnBinding::column)
                    .anyMatch(Column::updatable);
            return new Match("CONSTRAINT", mutable, null);
        }
        if (!owner.equals(target) && mirror(target, JPA + "Table") != null) {
            return Match.refused("@Table on a SINGLE_TABLE subclass supplies no unique key");
        }
        if (!naturalIsBasic && natural.keySet().containsAll(attributes)) {
            return Match.refused("a natural id containing an association or to-many attribute cannot be a key");
        }
        return Match.refused("pairs must cover exactly one declared unique key");
    }

    @Incubating
    private static boolean hasUniqueAlias(ColumnBinding binding, Map<String, ColumnBinding> columns) {
        return !binding.column().name().isBlank() && columns.values().stream()
                .anyMatch(other -> other.column().unique() && binding.sameTable(other)
                        && normalize(binding.column().name()).equals(normalize(other.column().name())));
    }

    @Incubating
    private void collect(List<DeclaredType> hierarchy, String prefix, boolean inheritedAccess, Boolean inheritedNatural,
            Function<Element, TypeElement> defaultOwner, Map<String, Column> overrides,
            Map<String, ColumnBinding> columns, Map<String, NaturalAttribute> natural) {
        var effective = new HashMap<>(overrides);
        for (int i = hierarchy.size() - 1; i >= 0; i--) {
            overrides(hierarchy.get(i).asElement(), prefix, effective);
        }
        boolean property = EntityMetamodel.defaultsToProperty(hierarchy, inheritedAccess);
        metamodel.persistentMembers(hierarchy, property).forEach((name, member) -> {
            String path = prefix + name;
            Element element = member.element();
            Boolean naturalId = naturalId(element);
            if (naturalId == null) {
                naturalId = inheritedNatural;
            }
            EntityAttribute attribute = metamodel.attribute(name, member.type(), element);
            TypeElement owner = defaultOwner.apply(element.getEnclosingElement());
            if (attribute.kind() == EntityAttribute.Kind.EMBEDDED) {
                var nested = new HashMap<>(effective);
                overrides(element, path + ".", nested);
                collect(metamodel.hierarchy((DeclaredType) member.type()), path + ".", property, naturalId,
                        declaration -> owner, nested, columns, natural);
            } else {
                if (naturalId != null) {
                    natural.put(path, new NaturalAttribute(naturalId, attribute.kind() == EntityAttribute.Kind.BASIC));
                }
                if (attribute.kind() == EntityAttribute.Kind.BASIC) {
                    Column column = effective.getOrDefault(path, column(mirror(element, JPA + "Column")));
                    if (column != null) {
                        columns.put(path, new ColumnBinding(column, owner));
                    }
                }
            }
        });
    }

    @Incubating
    private static TypeElement joinedOwner(List<DeclaredType> hierarchy, Element declaration, TypeElement target) {
        return hierarchy.stream().map(DeclaredType::asElement).dropWhile(type -> !type.equals(declaration))
                .map(TypeElement.class::cast).filter(QueryModelReader::isEntity).findFirst().orElse(target);
    }

    @Incubating
    private static String tableName(TypeElement owner) {
        AnnotationMirror table = mirror(owner, JPA + "Table");
        String name = table == null ? "" : string(table, "name");
        if (name.isBlank()) {
            name = string(mirror(owner, JPA + "Entity"), "name");
        }
        return name.isBlank() ? owner.getSimpleName().toString() : name;
    }

    @Incubating
    private static boolean constraintMatches(AnnotationMirror table, TypeElement owner,
            Map<String, ColumnBinding> columns, Set<String> attributes) {
        String tableName = normalize(tableName(owner));
        var paths = new HashMap<String, Set<String>>();
        columns.forEach((path, binding) -> {
            var column = binding.column();
            if (!column.name().isBlank() && binding.onTable(owner, tableName)) {
                paths.computeIfAbsent(normalize(column.name()), unused -> new HashSet<>()).add(path);
            }
        });
        for (var constraint : annotations(table, "uniqueConstraints")) {
            String[] names = values(constraint, "columnNames").stream().map(AnnotationValue::getValue)
                    .map(Object::toString).toArray(String[]::new);
            if (covers(paths, names, attributes)) {
                return true;
            }
        }
        for (var index : annotations(table, "indexes")) {
            if (Boolean.TRUE.equals(QueryModelReader.explicit(index, "unique")) && covers(paths,
                    string(index, "columnList").replaceAll("(?i)\\s+(asc|desc)(?=\\s*(,|$))", "")
                            .split(",", -1), attributes)) {
                return true;
            }
        }
        return false;
    }

    @Incubating
    private static boolean covers(Map<String, Set<String>> paths, String[] columns, Set<String> attributes) {
        var paired = new HashSet<String>();
        for (String column : columns) {
            String matched = null;
            for (String candidate : paths.getOrDefault(normalize(column), Set.of())) {
                if (attributes.contains(candidate)) {
                    if (matched != null) {
                        return false;
                    }
                    matched = candidate;
                }
            }
            if (matched == null || !paired.add(matched)) {
                return false;
            }
        }
        return paired.equals(attributes);
    }

    @Incubating
    private static void overrides(Element element, String prefix, Map<String, Column> effective) {
        var single = mirror(element, JPA + "AttributeOverride");
        if (single != null) {
            override(single, prefix, effective);
        }
        var repeated = mirror(element, JPA + "AttributeOverrides");
        if (repeated != null) {
            annotations(repeated, "value").forEach(annotation -> override(annotation, prefix, effective));
        }
    }

    @Incubating
    private static void override(AnnotationMirror annotation, String prefix, Map<String, Column> effective) {
        effective.putIfAbsent(prefix + string(annotation, "name"),
                column((AnnotationMirror) QueryModelReader.explicit(annotation, "column")));
    }

    @Incubating
    private static Column column(AnnotationMirror annotation) {
        return annotation == null ? null : new Column(string(annotation, "name"), string(annotation, "table"),
                Boolean.TRUE.equals(QueryModelReader.explicit(annotation, "unique")),
                !Boolean.FALSE.equals(QueryModelReader.explicit(annotation, "updatable")));
    }

    @Incubating
    private static Boolean naturalId(Element element) {
        var natural = mirror(element, NATURAL_ID);
        return natural == null ? null : Boolean.TRUE.equals(QueryModelReader.explicit(natural, "mutable"));
    }

    @Incubating
    private static AnnotationMirror mirror(Element element, String type) {
        return element.getAnnotationMirrors().stream().filter(annotation -> annotation.getAnnotationType()
                .toString().equals(type)).findFirst().orElse(null);
    }

    @Incubating
    private static String string(AnnotationMirror annotation, String member) {
        Object value = QueryModelReader.explicit(annotation, member);
        return value instanceof String text ? text : "";
    }

    @Incubating
    private static List<AnnotationMirror> annotations(AnnotationMirror annotation, String member) {
        return values(annotation, member).stream().map(AnnotationValue::getValue)
                .map(AnnotationMirror.class::cast).toList();
    }

    @Incubating
    private static List<AnnotationValue> values(AnnotationMirror annotation, String member) {
        Object value = QueryModelReader.explicit(annotation, member);
        return value instanceof List<?> list ? list.stream().map(AnnotationValue.class::cast).toList() : List.of();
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
