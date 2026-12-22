package com.rey.modelquery.core;

import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Convert;
import jakarta.persistence.Converter;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Temporal;
import jakarta.persistence.Transient;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Calendar;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The statically visible mapping of a column or a window operand. The first three components are what a window reads,
 * which refuses an operand it cannot resolve; {@link #stored} is what a paired column is compared by, which lets one
 * it cannot resolve pass (D-373). Auto-applied converters need the provider's type.
 */
record WindowMapping(boolean converted, EnumType enumeration, String temporal, Stored stored) {
    static final WindowMapping PLAIN = new WindowMapping(false, null, null, Stored.PLAIN);
    /** A value the database computes: plain to a window, and with no attribute mapping to compare. */
    static final WindowMapping COMPUTED = new WindowMapping(false, null, null, Stored.COMPUTED);
    // An unresolved persistent path cannot establish compatibility.
    private static final WindowMapping UNRESOLVED = new WindowMapping(true, null, null, Stored.UNKNOWN);

    /** Provider annotations that change how a value is stored, by name: core does not see the provider (INV-7). */
    private static final Set<String> PROVIDER_MAPPINGS = Set.of(
            "org.hibernate.annotations.JavaType", "org.hibernate.annotations.JdbcType",
            "org.hibernate.annotations.JdbcTypeCode", "org.hibernate.annotations.TimeZoneStorage",
            "org.hibernate.annotations.Type", "org.eclipse.persistence.annotations.Convert",
            "org.eclipse.persistence.annotations.Converter", "org.eclipse.persistence.annotations.ObjectTypeConverter",
            "org.eclipse.persistence.annotations.TypeConverter");

    /**
     * How an attribute's value is stored, as far as its annotations say (R-COL-14). A mapping file and a converter the
     * provider registers are not seen: the attribute reads as its annotations, or their absence, say.
     *
     * @param converter the {@code @Convert} class, or {@code null} for none
     * @param enumeration an enum's mode, {@code ORDINAL} when it has no annotation; {@code null} for another type
     * @param temporal how a date is stored, by its {@code @Temporal} or its type; {@code null} for another type
     * @param declared whether an annotation rules out a converter applied by {@code autoApply}
     */
    record Stored(Kind kind, Class<?> converter, EnumType enumeration, String temporal, boolean declared) {
        enum Kind { KNOWN, UNKNOWN, COMPUTED }

        static final Stored PLAIN = new Stored(Kind.KNOWN, null, null, null, false);
        static final Stored UNKNOWN = new Stored(Kind.UNKNOWN, null, null, null, false);
        static final Stored COMPUTED = new Stored(Kind.COMPUTED, null, null, null, false);

        /**
         * Whether the two differ by their annotations. An unannotated side is compared as the default it stands for, so
         * an unannotated enum differs from a {@code STRING} one. A comparison does not check {@code @Temporal}.
         */
        boolean differs(Stored other, boolean temporals) {
            if (kind != Kind.KNOWN || other.kind != Kind.KNOWN) {
                return false;
            }
            if (converter != other.converter) {
                return !mayApplyTo(other) && !other.mayApplyTo(this);
            }
            return enumeration != other.enumeration || temporals && !Objects.equals(temporal, other.temporal);
        }

        /** The mapping as a message names it, or {@code null} for a plain or unknown one. */
        private String form() {
            return converter != null ? "stored through @Convert " + converter.getName()
                    : enumeration != null ? "stored as its " + enumeration
                    : temporal != null ? "stored as a " + temporal : null;
        }

        /**
         * Whether this side's converter is declared {@code autoApply}, so it may well convert the unannotated
         * {@code other} too. One only the provider registers as auto-applied is not seen, and the pair differs.
         */
        private boolean mayApplyTo(Stored other) {
            if (converter == null || other.converter != null || other.declared) {
                return false;
            }
            Converter declaration = converter.getAnnotation(Converter.class);
            return declaration != null && declaration.autoApply();
        }
    }

    boolean compatible(WindowMapping other) {
        return !converted && !other.converted && enumeration == other.enumeration
                && Objects.equals(temporal, other.temporal);
    }

    /** Whether a window reads the operand as stored, so a literal may stand beside it. */
    boolean plain() {
        return compatible(PLAIN);
    }

    /**
     * Whether {@code left} and {@code right} are known to store equal values differently, so pairing them gives wrong
     * rows or stores wrong values (R-COL-14, D-373). An expression and any other computed value has no mapping to
     * compare.
     */
    static boolean storedUnlike(SelectField<?, ?> left, SelectField<?, ?> right, boolean temporals) {
        Stored l = of(left).stored;
        Stored r = of(right).stored;
        if (l.kind == Stored.Kind.COMPUTED || r.kind == Stored.Kind.COMPUTED) {
            return false;
        }
        return modelConverter(left) != modelConverter(right) || l.differs(r, temporals);
    }

    /** The mapping of the attribute {@code path} of {@code entity}, which an entity join pairs by its name. */
    static WindowMapping ofAttribute(Class<?> entity, String path) {
        return resolve(entity, path, Map.of(), AccessType.FIELD);
    }

    /**
     * {@link #storedUnlike(SelectField, SelectField, boolean)} for a join's {@code anchor}, which has no model
     * converter, and the {@code target} attribute it equals.
     */
    static boolean storedUnlike(ColumnField<?, ?, ?> anchor, WindowMapping target) {
        return anchor.mapping().stored.differs(target.stored, true);
    }

    /** How the attribute stores its values, for a message: {@code stored as its ORDINAL}, or {@code plain}. */
    String describe() {
        String form = stored.form();
        return form == null ? "plain" : form;
    }

    /** How {@code field} stores its values, for a message: {@code Status stored as its ORDINAL}. */
    static String describe(SelectField<?, ?> field) {
        Class<?> modelConverter = modelConverter(field);
        Stored stored = of(field).stored;
        var text = new StringBuilder(ConditionGroup.attributeType(field).getSimpleName());
        String form = stored.form();
        if (form != null) {
            text.append(' ').append(form);
        } else if (modelConverter == null && stored.kind == Stored.Kind.KNOWN) {
            text.insert(0, "plain ");
        }
        return modelConverter == null ? text.toString()
                : text.append(" read through the converter ").append(modelConverter.getName()).toString();
    }

    private static Class<?> modelConverter(SelectField<?, ?> field) {
        ColumnField<?, ?, ?> column = valueColumn(field);
        return column == null ? null : column.converterClass();
    }

    private static ColumnField<?, ?, ?> valueColumn(SelectField<?, ?> field) {
        return field instanceof AggregateField<?, ?> aggregate
                ? aggregate.selectedColumn() : ColumnField.valueColumn(field);
    }

    static WindowMapping of(SelectField<?, ?> field) {
        if (field instanceof WindowField<?, ?> window) {
            return window.resultMapping();
        }
        ColumnField<?, ?, ?> column = valueColumn(field);
        return column == null ? COMPUTED : column.mapping();
    }

    /** The mapping {@link ColumnField#mapping} keeps, read by reflection. */
    static WindowMapping read(ColumnField<?, ?, ?> column) {
        WindowMapping mapping = column.sourceMapping;
        if (mapping == null) {
            String path = column.path();
            mapping = resolve(column.table().pathRoot(), path, Map.of(), AccessType.FIELD);
            for (TableField<?, ?> node = column.table(); node != null; node = node.parent()) {
                if (node.treatedType() != null) {
                    // A subtype's own attribute is not on the path's root, which is all a window looks at.
                    int above = node.path().isEmpty() ? 0 : node.path().length() + 1;
                    mapping = mapping.withStored(
                            resolve(node.treatedType(), path.substring(above), Map.of(), AccessType.FIELD).stored);
                    break;
                }
            }
        }
        return column.isConverted() ? UNRESOLVED.withStored(mapping.stored) : mapping;
    }

    private WindowMapping withStored(Stored stored) {
        return new WindowMapping(converted, enumeration, temporal, stored);
    }

    /**
     * The mapping of {@code path} below {@code owner}. {@code outer} holds the {@code @Convert}s declared above it, by
     * the path below {@code owner} each names: one on the containing class or embedded member wins, even when it
     * disables conversion.
     */
    private static WindowMapping resolve(Class<?> owner, String path, Map<String, Convert> outer,
            AccessType inherited) {
        if (owner == null || path.isEmpty()) {
            return UNRESOLVED;
        }
        int dot = path.indexOf('.');
        String name = dot < 0 ? path : path.substring(0, dot);
        String rest = dot < 0 ? "" : path.substring(dot + 1);
        String suffix = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        AccessType access = defaultAccess(owner, inherited);
        Map<String, Convert> overrides = new HashMap<>(outer);
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            addConversions(type, overrides);
            Access declared = type.getDeclaredAnnotation(Access.class);
            AccessType mode = declared == null ? access : declared.value();
            java.lang.reflect.Field field = null;
            for (var candidate : type.getDeclaredFields()) {
                if (candidate.getName().equals(name) && !Modifier.isStatic(candidate.getModifiers())
                        && !Modifier.isTransient(candidate.getModifiers())
                        && !candidate.isAnnotationPresent(Transient.class)) {
                    field = candidate;
                    break;
                }
            }
            if (field != null && overrides(field, AccessType.FIELD)) {
                return member(field, field.getGenericType(), field.getType(), rest, below(name, overrides), mode);
            }
            for (var method : type.getDeclaredMethods()) {
                boolean flag = method.getReturnType() == boolean.class || method.getReturnType() == Boolean.class;
                if (method.getParameterCount() == 0 && !method.isBridge() && !Modifier.isStatic(method.getModifiers())
                        && !method.isAnnotationPresent(Transient.class)
                        && (method.getName().equals("get" + suffix) || flag && method.getName().equals("is" + suffix))
                        && (mode == AccessType.PROPERTY || overrides(method, AccessType.PROPERTY))) {
                    return member(method, method.getGenericReturnType(), method.getReturnType(), rest,
                            below(name, overrides), mode);
                }
            }
            if (field != null && mode == AccessType.FIELD) {
                return member(field, field.getGenericType(), field.getType(), rest, below(name, overrides), mode);
            }
        }
        return UNRESOLVED;
    }

    private static boolean overrides(AnnotatedElement member, AccessType mode) {
        Access access = member.getAnnotation(Access.class);
        return access != null && access.value() == mode;
    }

    private static AccessType defaultAccess(Class<?> owner, AccessType inherited) {
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            for (var method : type.getDeclaredMethods()) {
                if (method.isAnnotationPresent(Id.class) || method.isAnnotationPresent(EmbeddedId.class)) {
                    return AccessType.PROPERTY;
                }
            }
            for (var field : type.getDeclaredFields()) {
                if (field.isAnnotationPresent(Id.class) || field.isAnnotationPresent(EmbeddedId.class)) {
                    return AccessType.FIELD;
                }
            }
        }
        return inherited;
    }

    private static void addConversions(AnnotatedElement element, Map<String, Convert> overrides) {
        for (Convert conversion : element.getDeclaredAnnotationsByType(Convert.class)) {
            overrides.putIfAbsent(conversion.attributeName(), conversion);
        }
    }

    /** The {@code overrides} that name {@code attribute} (by the empty path) or a path below it. */
    private static Map<String, Convert> below(String attribute, Map<String, Convert> overrides) {
        var below = new HashMap<String, Convert>();
        overrides.forEach((path, conversion) -> {
            if (path.equals(attribute)) {
                below.put("", conversion);
            } else if (path.startsWith(attribute + ".")) {
                below.put(path.substring(attribute.length() + 1), conversion);
            }
        });
        return below;
    }

    @SuppressWarnings("deprecation")
    private static WindowMapping member(AnnotatedElement member, Type declared, Class<?> type, String rest,
            Map<String, Convert> overrides, AccessType access) {
        addConversions(member, overrides);
        // On a map, @Convert names its key or its value, and only the provider settles which one it means.
        boolean convertedMap = Map.class.isAssignableFrom(type) && !overrides.isEmpty();
        Class<?> value = valueType(declared);
        if (!rest.isEmpty()) {
            if (value != null && value != type) { // through a collection, which a window does not follow
                return convertedMap ? UNRESOLVED
                        : UNRESOLVED.withStored(resolve(value, rest, overrides, access).stored);
            }
            WindowMapping mapping = resolve(type, rest, overrides, access);
            return value == null ? mapping.withStored(Stored.UNKNOWN) : mapping;
        }
        Convert conversion = overrides.get("");
        Enumerated enumeration = member.getAnnotation(Enumerated.class);
        Temporal temporal = member.getAnnotation(Temporal.class);
        EnumType mode = enumeration != null ? enumeration.value() : type.isEnum() ? EnumType.ORDINAL : null;
        return new WindowMapping(conversion != null && !conversion.disableConversion(), mode,
                temporal == null ? null : temporal.value().name(),
                convertedMap ? Stored.UNKNOWN : stored(member, type, value, conversion, access));
    }

    @SuppressWarnings("deprecation")
    private static Stored stored(AnnotatedElement member, Class<?> type, Class<?> value, Convert conversion,
            AccessType access) {
        if (value == null || providerMapped(member)) {
            return Stored.UNKNOWN;
        }
        if (member.isAnnotationPresent(ManyToOne.class) || member.isAnnotationPresent(OneToOne.class)) {
            return identifier(type, access);
        }
        if (conversion != null && !conversion.disableConversion()) {
            Class<?> converter = conversion.converter(); // names none by default: void in 3.1, the interface in 3.2
            return converter == void.class || converter == AttributeConverter.class ? Stored.UNKNOWN
                    : new Stored(Stored.Kind.KNOWN, converter, null, null, true);
        }
        Enumerated enumeration = member.getAnnotation(Enumerated.class);
        Temporal temporal = member.getAnnotation(Temporal.class);
        if (enumeration == null && value.isEnum() && storesOwnValue(value)) {
            return Stored.UNKNOWN;
        }
        return new Stored(Stored.Kind.KNOWN, null,
                enumeration != null ? enumeration.value() : value.isEnum() ? EnumType.ORDINAL : null,
                temporal != null ? temporal.value().name() : temporalOf(value),
                conversion != null || enumeration != null || temporal != null);
    }

    /** What a date with no {@code @Temporal} is stored as: its {@code java.sql} type, else a timestamp (D-122). */
    private static String temporalOf(Class<?> type) {
        if (type == java.sql.Date.class) {
            return "DATE";
        }
        if (type == java.sql.Time.class) {
            return "TIME";
        }
        return Date.class.isAssignableFrom(type) || Calendar.class.isAssignableFrom(type) ? "TIMESTAMP" : null;
    }

    /**
     * The class {@code declared} says a value of the member is of, a collection's element or a map's value for either;
     * {@code null} when it is erased, as a mapped superclass's {@code T} is.
     */
    private static Class<?> valueType(Type declared) {
        if (!(declared instanceof ParameterizedType parameterized)) {
            return declared instanceof Class<?> type ? type : null;
        }
        Class<?> raw = (Class<?>) parameterized.getRawType();
        if (!Collection.class.isAssignableFrom(raw) && !Map.class.isAssignableFrom(raw)) {
            return raw;
        }
        Type[] arguments = parameterized.getActualTypeArguments();
        Type value = arguments[arguments.length - 1];
        return value instanceof ParameterizedType nested ? (Class<?>) nested.getRawType()
                : value instanceof Class<?> type ? type : null;
    }

    /** The mapping of the one basic id a to-one to {@code target} stores; unknown for a composite or missing id. */
    private static Stored identifier(Class<?> target, AccessType access) {
        String id = null;
        for (Class<?> type = target; type != null; type = type.getSuperclass()) {
            for (var field : type.getDeclaredFields()) {
                if (field.isAnnotationPresent(EmbeddedId.class) || field.isAnnotationPresent(Id.class) && id != null) {
                    return Stored.UNKNOWN;
                }
                id = field.isAnnotationPresent(Id.class) ? field.getName() : id;
            }
            for (var method : type.getDeclaredMethods()) {
                if (method.isBridge() || !method.isAnnotationPresent(Id.class)
                        && !method.isAnnotationPresent(EmbeddedId.class)) {
                    continue;
                }
                if (id != null || method.isAnnotationPresent(EmbeddedId.class)) {
                    return Stored.UNKNOWN;
                }
                String name = method.getName().substring(method.getName().startsWith("is") ? 2 : 3);
                id = Character.toLowerCase(name.charAt(0)) + name.substring(1);
            }
        }
        return id == null ? Stored.UNKNOWN : resolve(target, id, Map.of(), access).stored;
    }

    private static boolean providerMapped(AnnotatedElement member) {
        for (Annotation annotation : member.getAnnotations()) {
            if (PROVIDER_MAPPINGS.contains(annotation.annotationType().getName())) {
                return true;
            }
            for (Annotation meta : annotation.annotationType().getAnnotations()) {
                if (PROVIDER_MAPPINGS.contains(meta.annotationType().getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether {@code type} marks its stored value with JPA 3.2's {@code @EnumeratedValue}, which 3.1 lacks. */
    private static boolean storesOwnValue(Class<?> type) {
        for (var field : type.getDeclaredFields()) {
            for (Annotation annotation : field.getAnnotations()) {
                if (annotation.annotationType().getName().equals("jakarta.persistence.EnumeratedValue")) {
                    return true;
                }
            }
        }
        return false;
    }
}
