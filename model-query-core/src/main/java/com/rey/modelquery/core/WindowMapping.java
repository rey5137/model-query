package com.rey.modelquery.core;

import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
import jakarta.persistence.Convert;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Temporal;
import jakarta.persistence.Transient;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Modifier;

/** The statically visible mapping of a window operand. Auto-applied converters need the provider's type. */
record WindowMapping(boolean converted, EnumType enumeration, String temporal) {
    static final WindowMapping PLAIN = new WindowMapping(false, null, null);
    private static final WindowMapping CONVERTED = new WindowMapping(true, null, null);

    boolean compatible(WindowMapping other) {
        return !converted && equals(other);
    }

    static WindowMapping of(SelectField<?, ?> field) {
        if (field instanceof WindowField<?, ?> window) {
            return window.resultMapping();
        }
        ColumnField<?, ?, ?> column = field instanceof AggregateField<?, ?> aggregate
                ? aggregate.selectedColumn() : ColumnField.valueColumn(field);
        if (column == null) {
            return PLAIN;
        }
        if (column.isConverted()) {
            return CONVERTED;
        }
        return column.sourceMapping != null ? column.sourceMapping
                : resolve(column.table().pathRoot(), column.path(), null, AccessType.FIELD);
    }

    // An override on the containing class or embedded member wins, even when it disables conversion.
    private static WindowMapping resolve(Class<?> owner, String path, Boolean converted, AccessType inherited) {
        if (owner == null || path.isEmpty()) {
            return CONVERTED;
        }
        int dot = path.indexOf('.');
        String name = dot < 0 ? path : path.substring(0, dot);
        String rest = dot < 0 ? "" : path.substring(dot + 1);
        String suffix = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        AccessType access = defaultAccess(owner, inherited);
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            converted = conversion(type, path, converted);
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
                return member(field, field.getType(), rest, converted, mode);
            }
            for (var method : type.getDeclaredMethods()) {
                boolean flag = method.getReturnType() == boolean.class || method.getReturnType() == Boolean.class;
                if (method.getParameterCount() == 0 && !method.isBridge() && !Modifier.isStatic(method.getModifiers())
                        && !method.isAnnotationPresent(Transient.class)
                        && (method.getName().equals("get" + suffix) || flag && method.getName().equals("is" + suffix))
                        && (mode == AccessType.PROPERTY || overrides(method, AccessType.PROPERTY))) {
                    return member(method, method.getReturnType(), rest, converted, mode);
                }
            }
            if (field != null && mode == AccessType.FIELD) {
                return member(field, field.getType(), rest, converted, mode);
            }
        }
        // An unresolved persistent path cannot establish compatibility.
        return CONVERTED;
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

    private static Boolean conversion(AnnotatedElement element, String path, Boolean override) {
        if (override == null) {
            for (Convert conversion : element.getDeclaredAnnotationsByType(Convert.class)) {
                if (conversion.attributeName().equals(path)) {
                    return !conversion.disableConversion();
                }
            }
        }
        return override;
    }

    @SuppressWarnings("deprecation")
    private static WindowMapping member(AnnotatedElement member, Class<?> type, String rest, Boolean override,
            AccessType access) {
        Boolean converted = conversion(member, rest, override);
        if (!rest.isEmpty()) {
            return resolve(type, rest, converted, access);
        }
        Enumerated enumeration = member.getAnnotation(Enumerated.class);
        Temporal temporal = member.getAnnotation(Temporal.class);
        EnumType mode = enumeration != null ? enumeration.value() : type.isEnum() ? EnumType.ORDINAL : null;
        return new WindowMapping(Boolean.TRUE.equals(converted), mode,
                temporal == null ? null : temporal.value().name());
    }
}
