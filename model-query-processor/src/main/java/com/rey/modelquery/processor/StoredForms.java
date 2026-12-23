package com.rey.modelquery.processor;

import com.rey.modelquery.processor.ModelDefinition.ModelField;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Types;

/**
 * How a model's columns are stored, as far as annotations say: what a window may compare, and the stored-alike rule of
 * R-COL-14, which must answer as core's run-time check does (D-373, D-397).
 */
final class StoredForms {

    private static final String JPA = EntityMetamodel.JPA;

    /** Provider annotations that change how a value is stored, by name (INV-7); core's list. */
    private static final Set<String> PROVIDER_MAPPINGS = Set.of(
            "org.hibernate.annotations.JavaType", "org.hibernate.annotations.JdbcType",
            "org.hibernate.annotations.JdbcTypeCode", "org.hibernate.annotations.TimeZoneStorage",
            "org.hibernate.annotations.Type", "org.eclipse.persistence.annotations.Convert",
            "org.eclipse.persistence.annotations.Converter", "org.eclipse.persistence.annotations.ObjectTypeConverter",
            "org.eclipse.persistence.annotations.TypeConverter");

    private final Types types;
    private final EntityMetamodel metamodel;
    private final BuiltInConverters builtIns;

    StoredForms(Types types, EntityMetamodel metamodel, BuiltInConverters builtIns) {
        this.types = types;
        this.metamodel = metamodel;
        this.builtIns = builtIns;
    }

    /**
     * How an attribute's value is stored.
     *
     * @param kind whether the annotations settle it, the library cannot tell, or the database computes the value
     * @param converter the {@code @Convert} class's name, or {@code null} for none
     * @param autoApply whether that converter is declared {@code autoApply}
     * @param enumeration an enum's mode, {@code ORDINAL} when it has no annotation; {@code null} for another type
     * @param temporal how a date is stored, by its {@code @Temporal} or its type; {@code null} for another type
     * @param declared whether an annotation rules out a converter applied by {@code autoApply}
     */
    record Stored(Kind kind, String converter, boolean autoApply, String enumeration, String temporal,
            boolean declared) {
        enum Kind { KNOWN, UNKNOWN, COMPUTED }

        static final Stored UNKNOWN = new Stored(Kind.UNKNOWN, null, false, null, null, false);
        static final Stored COMPUTED = new Stored(Kind.COMPUTED, null, false, null, null, false);

        /**
         * Whether the two differ by their annotations. An unannotated side is compared as the default it stands for;
         * one the library cannot tell about, or a computed one, differs from nothing.
         */
        boolean differs(Stored other) {
            if (kind != Kind.KNOWN || other.kind != Kind.KNOWN) {
                return false;
            }
            if (!Objects.equals(converter, other.converter)) {
                return !mayApplyTo(other) && !other.mayApplyTo(this);
            }
            return !Objects.equals(enumeration, other.enumeration) || !Objects.equals(temporal, other.temporal);
        }

        /** Whether this side's {@code autoApply} converter may well convert the unannotated {@code other} too. */
        private boolean mayApplyTo(Stored other) {
            return converter != null && autoApply && other.converter == null && !other.declared;
        }

        private String form() {
            return converter != null ? "stored through @Convert " + converter
                    : enumeration != null ? "stored as its " + enumeration
                    : temporal != null ? "stored as a " + temporal : null;
        }
    }

    /**
     * One side of a pair of columns.
     *
     * @param column the attribute it reads, as {@code Entity.path}, or {@code null} for a computed value
     * @param type the Java type of the attribute, its simple name
     * @param converter the model converter that reads it, its qualified name, or {@code null} for none
     */
    record Side(String column, String type, String converter, Stored stored) {

        static final Side COMPUTED = new Side(null, null, null, Stored.COMPUTED);

        /** Whether the two are known to store equal values differently, as core's {@code storedUnlike} answers. */
        boolean unlike(Side other) {
            if (stored.kind() == Stored.Kind.COMPUTED || other.stored.kind() == Stored.Kind.COMPUTED) {
                return false;
            }
            return !Objects.equals(converter, other.converter) || stored.differs(other.stored);
        }

        /** As core's message words it: {@code Status stored as its ORDINAL}. */
        String describe() {
            var text = new StringBuilder(String.valueOf(type));
            String form = stored.form();
            if (form != null) {
                text.append(' ').append(form);
            } else if (converter == null && stored.kind() == Stored.Kind.KNOWN) {
                text.insert(0, "plain ");
            }
            return converter == null ? text.toString()
                    : text.append(" read through the converter ").append(converter).toString();
        }
    }

    /** What {@code field} of {@code model} reads, through the sources below it and a {@code MIN} or {@code MAX}. */
    Side side(ModelDefinition model, ModelField field) {
        if (field.aggregate() != null) {
            var aggregate = field.aggregate();
            return !Set.of("MIN", "MAX", "FIRST_BY").contains(aggregate.fn()) || aggregate.expression() != null
                    ? Side.COMPUTED
                    : attribute(model, aggregate.entityJoin(), null, aggregate.attribute(), null, field.type());
        }
        if (field.window() != null) {
            return switch (field.window().function()) {
                case "LAG", "LEAD", "FIRST_VALUE", "LAST_VALUE", "NTH_VALUE", "MIN", "MAX" ->
                        argument(model, field.window().argument());
                default -> Side.COMPUTED;
            };
        }
        if (field.sourceColumn() != null) {
            var join = model.joinSources().stream()
                    .filter(each -> each.name().equals(field.sourceColumn().join())).findFirst().orElse(null);
            if (join == null || join.sourceModel() == null) {
                return Side.COMPUTED;
            }
            return join.sourceModel().readable().stream()
                    .filter(each -> each.name().equals(field.sourceColumn().field())).findFirst()
                    .map(inner -> side(join.sourceModel(), inner)).orElse(Side.COMPUTED);
        }
        if (!field.column() || field.depth() || field.discriminated() || field.subtype()) {
            return Side.COMPUTED;
        }
        String converter = field.converter() == null ? null : ModelValidator.qualified(field.converter());
        return attribute(model, field.entityJoin(), field.treat(), field.attribute(), converter, field.type());
    }

    private Side argument(ModelDefinition model, String term) {
        ModelField named = model.groupKeys().isEmpty() ? null : model.windowField(term);
        return named != null ? side(model, named) : attribute(model, "", null, term, null, null);
    }

    /**
     * The side that reads {@code path} of the model's root, source, treated subtype or entity join, through
     * {@code converter} or, for a {@code read} type that differs from the attribute's, a built-in one (D-84).
     */
    private Side attribute(ModelDefinition model, String entityJoin, TypeMirror treat, String path, String converter,
            TypeMirror read) {
        if (model.readsSource() && entityJoin.isEmpty()) {
            ModelField inner = model.sourceField(path);
            if (inner == null) {
                return Side.COMPUTED;
            }
            Side below = side(model.source(), inner);
            return converter == null ? below : new Side(below.column(), below.type(), converter, below.stored());
        }
        TypeElement from = !entityJoin.isEmpty() ? model.entityRoot(entityJoin)
                : treat instanceof DeclaredType subtype ? (TypeElement) subtype.asElement() : model.root();
        if (from == null) {
            return Side.COMPUTED;
        }
        EntityAttribute attribute = metamodel.resolve(from, path, true).attribute();
        if (attribute == null) {
            // The attribute check reports the path itself, on the model whose field names it.
            return Side.COMPUTED;
        }
        TypeMirror builtIn = converter == null && read != null ? builtIns.between(read, attribute.type()) : null;
        return new Side(from.getSimpleName() + "." + path, simpleName(attribute.type()),
                builtIn != null ? ModelValidator.qualified(builtIn) : converter, stored(from, path));
    }

    /** The mapping of the attribute {@code path} of {@code entity}, which an entity join pairs by its name. */
    Side attribute(TypeElement entity, String path) {
        EntityAttribute attribute = metamodel.resolve(entity, path, true).attribute();
        return attribute == null ? Side.COMPUTED : new Side(entity.getSimpleName() + "." + path,
                simpleName(attribute.type()), null, stored(entity, path));
    }

    private String simpleName(TypeMirror type) {
        TypeMirror boxed = ProcessorTypes.boxed(types, type);
        return boxed instanceof DeclaredType declared ? declared.asElement().getSimpleName().toString()
                : boxed.toString();
    }

    /** How the attribute {@code path} below {@code root} is stored. */
    Stored stored(TypeElement root, String path) {
        return stored((DeclaredType) root.asType(), path, Map.of(), false, Set.of());
    }

    /**
     * As core's resolution does: {@code outer} holds the {@code @Convert}s declared above {@code owner}, by the path
     * below it each names; one on the containing class or embedded member wins, even when it disables conversion.
     * {@code targets} are the entities whose ids the to-ones above already led to.
     */
    private Stored stored(DeclaredType owner, String path, Map<String, AnnotationMirror> outer, boolean inherited,
            Set<Element> targets) {
        int dot = path.indexOf('.');
        String name = dot < 0 ? path : path.substring(0, dot);
        String rest = dot < 0 ? "" : path.substring(dot + 1);
        List<DeclaredType> chain = metamodel.hierarchy(owner);
        boolean property = EntityMetamodel.defaultsToProperty(chain, inherited);
        var member = metamodel.persistentMembers(chain, property).get(name);
        if (member == null) {
            return Stored.UNKNOWN;
        }
        var overrides = new HashMap<>(outer);
        Element declaring = member.element().getEnclosingElement();
        for (int i = chain.size() - 1; i >= 0; i--) {
            addConversions(chain.get(i).asElement(), overrides);
            if (chain.get(i).asElement().equals(declaring)) {
                break;
            }
        }
        var below = new HashMap<String, AnnotationMirror>();
        overrides.forEach((each, conversion) -> {
            if (each.equals(name)) {
                below.put("", conversion);
            } else if (each.startsWith(name + ".")) {
                below.put(each.substring(name.length() + 1), conversion);
            }
        });
        addConversions(member.element(), below);
        // As core does: below the member, the @Access of the class that declares it wins over the hierarchy's.
        Boolean access = EntityMetamodel.propertyAccess(declaring);
        return member(member.element(), member.type(), rest, below, access != null ? access : property, targets);
    }

    private Stored member(Element member, TypeMirror type, String rest, Map<String, AnnotationMirror> overrides,
            boolean property, Set<Element> targets) {
        TypeMirror declared = member instanceof ExecutableElement method ? method.getReturnType() : member.asType();
        boolean container = isA(type, "java.util.Collection") || isA(type, "java.util.Map");
        // On a map, @Convert names its key or its value, and only the provider settles which one it means.
        boolean convertedMap = isA(type, "java.util.Map") && !overrides.isEmpty();
        TypeMirror value = declared.getKind() == TypeKind.TYPEVAR ? null : container ? element(declared) : type;
        if (!rest.isEmpty()) {
            if (value == null || convertedMap || !(value instanceof DeclaredType next)) {
                return Stored.UNKNOWN;
            }
            return stored(next, rest, overrides, property, targets);
        }
        if (convertedMap || value == null || providerMapped(member)) {
            return Stored.UNKNOWN;
        }
        if (EntityMetamodel.hasAny(member, EntityMetamodel.TO_ONE)) {
            return value instanceof DeclaredType target ? identifier(target, property, targets) : Stored.UNKNOWN;
        }
        AnnotationMirror conversion = overrides.get("");
        boolean converts = conversion != null
                && !Boolean.TRUE.equals(EntityMetamodel.value(conversion, "disableConversion"));
        if (converts) {
            // It names none by default: void in 3.1, the interface in 3.2.
            if (!(EntityMetamodel.value(conversion, "converter") instanceof DeclaredType converter)
                    || ModelValidator.qualified(converter).equals(JPA + "AttributeConverter")) {
                return Stored.UNKNOWN;
            }
            return new Stored(Stored.Kind.KNOWN, ModelValidator.qualified(converter), autoApply(converter), null,
                    null, true);
        }
        String enumeration = metamodel.annotationConstant(member, JPA + "Enumerated", "value");
        String temporal = metamodel.annotationConstant(member, JPA + "Temporal", "value");
        Element valueType = value instanceof DeclaredType enumType ? enumType.asElement() : null;
        boolean isEnum = valueType != null && valueType.getKind() == ElementKind.ENUM;
        if (enumeration == null && isEnum && storesOwnValue(valueType)) {
            return Stored.UNKNOWN;
        }
        return new Stored(Stored.Kind.KNOWN, null, false,
                enumeration != null ? enumeration : isEnum ? "ORDINAL" : null,
                temporal != null ? temporal : temporalOf(value),
                conversion != null || enumeration != null || temporal != null);
    }

    /** What a date with no {@code @Temporal} is stored as: its {@code java.sql} type, else a timestamp (D-122). */
    private String temporalOf(TypeMirror type) {
        if (isA(type, "java.sql.Date")) {
            return "DATE";
        }
        if (isA(type, "java.sql.Time")) {
            return "TIME";
        }
        return isA(type, "java.util.Date") || isA(type, "java.util.Calendar") ? "TIMESTAMP" : null;
    }

    private boolean isA(TypeMirror type, String name) {
        if (!(type instanceof DeclaredType declared)) {
            return false;
        }
        return ModelValidator.qualified(declared).equals(name)
                || types.directSupertypes(declared).stream().anyMatch(each -> isA(each, name));
    }

    /** A collection's element or a map's value, {@code null} when it is erased or a wildcard. */
    private static TypeMirror element(TypeMirror declared) {
        if (!(declared instanceof DeclaredType type) || type.getTypeArguments().isEmpty()) {
            return null;
        }
        TypeMirror value = type.getTypeArguments().get(type.getTypeArguments().size() - 1);
        return value instanceof DeclaredType ? value : null;
    }

    private void addConversions(Element element, Map<String, AnnotationMirror> overrides) {
        for (AnnotationMirror conversion : metamodel.conversions(element)) {
            overrides.putIfAbsent(EntityMetamodel.conversionPath(conversion), conversion);
        }
    }

    /** The mapping of the one basic id a to-one to {@code target} stores; unknown for a composite or missing id. */
    private Stored identifier(DeclaredType target, boolean property, Set<Element> targets) {
        var visited = new HashSet<>(targets);
        if (!visited.add(target.asElement())) {
            return Stored.UNKNOWN; // derived ids that lead back to themselves
        }
        String id = null;
        for (DeclaredType type : metamodel.hierarchy(target)) {
            for (Element each : type.asElement().getEnclosedElements()) {
                if (!EntityMetamodel.hasAny(each, EntityMetamodel.IDS)) {
                    continue;
                }
                if (id != null || EntityMetamodel.hasAny(each, List.of(JPA + "EmbeddedId"))) {
                    return Stored.UNKNOWN;
                }
                String name = each.getSimpleName().toString();
                if (each.getKind() == ElementKind.METHOD) {
                    name = name.substring(name.startsWith("is") ? 2 : 3);
                    name = Character.toLowerCase(name.charAt(0)) + name.substring(1);
                }
                id = name;
            }
        }
        return id == null ? Stored.UNKNOWN : stored(target, id, Map.of(), property, visited);
    }

    private static boolean providerMapped(Element member) {
        for (AnnotationMirror mirror : member.getAnnotationMirrors()) {
            Element annotation = mirror.getAnnotationType().asElement();
            if (PROVIDER_MAPPINGS.contains(((TypeElement) annotation).getQualifiedName().toString())
                    || annotation.getAnnotationMirrors().stream().anyMatch(meta -> PROVIDER_MAPPINGS.contains(
                            ModelValidator.qualified(meta.getAnnotationType())))) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code type} marks its stored value with JPA 3.2's {@code @EnumeratedValue}. */
    private static boolean storesOwnValue(Element type) {
        return ElementFilter.fieldsIn(type.getEnclosedElements()).stream()
                .anyMatch(field -> EntityMetamodel.hasAny(field, List.of(JPA + "EnumeratedValue")));
    }

    private static boolean autoApply(DeclaredType converter) {
        return converter.asElement().getAnnotationMirrors().stream()
                .anyMatch(mirror -> ModelValidator.qualified(mirror.getAnnotationType()).equals(JPA + "Converter")
                        && Boolean.TRUE.equals(EntityMetamodel.value(mirror, "autoApply")));
    }

    /** What a window reads an operand as; only a plain one stands beside a literal (D-290). */
    record WindowMapping(boolean converted, String enumeration, String temporal) {
        static final WindowMapping PLAIN = new WindowMapping(false, null, null);
        static final WindowMapping CONVERTED = new WindowMapping(true, null, null);

        boolean compatible(WindowMapping other) {
            return !converted && equals(other);
        }
    }

    WindowMapping window(ModelDefinition model, String path) {
        // Ungrouped terms read the root attribute before any projection conversion.
        return fieldMapping(model, model.groupKeys().isEmpty() ? null : model.windowField(path), path);
    }

    private WindowMapping fieldMapping(ModelDefinition model, ModelField field, String path) {
        if (field != null) {
            if (field.aggregate() != null) {
                var aggregate = field.aggregate();
                if (!Set.of("MIN", "MAX", "FIRST_BY").contains(aggregate.fn())
                        || aggregate.expression() != null) {
                    return WindowMapping.PLAIN;
                }
                path = aggregate.attribute();
            } else if (field.window() != null) {
                var window = field.window();
                return switch (window.function()) {
                    case "LAG", "LEAD", "FIRST_VALUE", "LAST_VALUE", "NTH_VALUE", "MIN", "MAX" ->
                            window(model, window.argument());
                    default -> WindowMapping.PLAIN;
                };
            } else if (field.column()) {
                if (field.converter() != null) {
                    return WindowMapping.CONVERTED;
                }
                path = field.attribute();
            } else {
                return WindowMapping.PLAIN;
            }
        }
        if (model.readsSource()) {
            ModelField inner = model.sourceField(path);
            return inner == null ? WindowMapping.PLAIN : fieldMapping(model.source(), inner, path);
        }
        EntityAttribute attribute = metamodel.resolve(model.root(), path).attribute();
        if (attribute == null) {
            return WindowMapping.PLAIN;
        }
        if (field != null && builtIns.between(field.type(), attribute.type()) != null) {
            return WindowMapping.CONVERTED;
        }
        String enumeration = attribute.enumType();
        if (enumeration == null && attribute.type() instanceof DeclaredType type
                && type.asElement().getKind() == javax.lang.model.element.ElementKind.ENUM) {
            enumeration = "ORDINAL";
        }
        return new WindowMapping(metamodel.converted(model.root(), path), enumeration, attribute.temporal());
    }
}
