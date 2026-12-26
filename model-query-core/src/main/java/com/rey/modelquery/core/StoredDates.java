package com.rey.modelquery.core;

import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.metamodel.Attribute;
import java.lang.reflect.AnnotatedElement;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;

/** The stored form of a date in writes and comparisons, after the column's converter (R-WRT-14, D-424). */
@EngineFacing
public final class StoredDates {

    private StoredDates() {}

    /** Whether {@code type} is one a provider reports a {@code java.util.Date} attribute as, by its storage (D-122). */
    public static boolean isSqlDate(Class<?> type) {
        return type == java.sql.Date.class || type == Time.class || type == Timestamp.class;
    }

    /**
     * The type a value of {@code attribute} is written as: its reported type, or for a {@code java.util.Date}
     * one, as Hibernate 7 reports it whatever its storage, the {@code java.sql} type its {@code @Temporal} names.
     */
    public static Class<?> storedType(Attribute<?, ?> attribute) {
        Class<?> reported = ColumnField.boxed(attribute.getJavaType());
        Temporal temporal = reported == Date.class && attribute.getJavaMember() instanceof AnnotatedElement member
                ? member.getAnnotation(Temporal.class) : null;
        return temporal == null ? reported : sqlType(temporal.value());
    }

    /** A source path has no entity member. Its column carries the mapping of the projected value (D-424). */
    static Class<?> storedType(ColumnField<?, ?, ?> column, Path<?> path) {
        if (column.sourceMapping != null) {
            String temporal = column.sourceMapping.temporal();
            return temporal == null ? column.attributeType() : sqlType(TemporalType.valueOf(temporal));
        }
        return path.getModel() instanceof Attribute<?, ?> attribute ? storedType(attribute) : column.attributeType();
    }

    private static Class<?> sqlType(TemporalType temporal) {
        return switch (temporal) {
            case DATE -> java.sql.Date.class;
            case TIME -> Time.class;
            case TIMESTAMP -> Timestamp.class;
        };
    }

    /**
     * {@code value} as {@code type} where that is a {@code java.sql} date type and {@code value} is not one already: a
     * {@code Timestamp} of the same moment, a {@code Date} at the start of its day, or a {@code Time} on the first day
     * of 1970, as {@code java.sql} defines them. Hibernate 7 makes a {@code Time} of a
     * plain {@code Date} at the zone's offset of 1970, so it stores an hour off where that day's offset is another.
     */
    public static Object asStored(Object value, Class<?> type) {
        if (!(value instanceof Date date) || !isSqlDate(type) || type.isInstance(value)) {
            return value;
        }
        if (type == Timestamp.class) {
            return new Timestamp(date.getTime());
        }
        var local = new GregorianCalendar();
        local.setTime(date);
        if (type == Time.class) {
            local.set(Calendar.ERA, GregorianCalendar.AD);
            local.set(1970, Calendar.JANUARY, 1);
            return new Time(local.getTimeInMillis());
        }
        for (int field : new int[] {Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND}) {
            local.set(field, 0);
        }
        return new java.sql.Date(local.getTimeInMillis());
    }
}
