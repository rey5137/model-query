package com.rey.modelquery.core;

import jakarta.persistence.metamodel.Attribute;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * One attribute an insert or a conflict update writes for a column, and where its value is in the column's: the value
 * itself, or for a to-one written by a composite id one property of the key, at any depth (R-WRT-30, D-422).
 *
 * @param path the attribute written, dotted from the root
 * @param members the fields or getters that lead from the column's value to this part's; empty for the value itself
 */
record KeyPart(String path, List<Member> members) {

    /** This part of {@code value}, a value of the column; {@code null} for a {@code null} key. */
    Object of(Object value) {
        Object part = value;
        for (Member member : members) {
            if (part == null) {
                return null;
            }
            part = read(member, part);
        }
        return part;
    }

    /** {@code members} followed by {@code member}. */
    static List<Member> then(List<Member> members, Member member) {
        var all = new ArrayList<>(members);
        all.add(member);
        return List.copyOf(all);
    }

    /**
     * The member that {@code attribute} of {@code embeddable} is read by: the one the metamodel reports, by the key
     * class's own access type, as the provider reads it. One it does not report is found as {@link #property} does.
     */
    static Member embedded(Class<?> embeddable, Attribute<?, ?> attribute) {
        Member member = attribute.getJavaMember();
        return member instanceof AccessibleObject reported && opened(reported) ? member
                : property(embeddable, attribute.getName(), member instanceof Method);
    }

    /**
     * The field or getter of {@code type}, a key class, that holds its property {@code name}, or {@code null}: the
     * getter where there is one and {@code byGetter}, else the field where there is one.
     */
    static Member property(Class<?> type, String name, boolean byGetter) {
        Member first = byGetter ? getter(type, name) : field(type, name);
        return first != null ? first : byGetter ? field(type, name) : getter(type, name);
    }

    private static Member field(Class<?> type, String name) {
        for (Class<?> owner = type; owner != null; owner = owner.getSuperclass()) {
            for (Field field : owner.getDeclaredFields()) {
                if (field.getName().equals(name) && !Modifier.isStatic(field.getModifiers()) && opened(field)) {
                    return field;
                }
            }
        }
        return null;
    }

    private static Member getter(Class<?> type, String name) {
        String capitalized = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        for (Class<?> owner = type; owner != null; owner = owner.getSuperclass()) {
            for (Method method : owner.getDeclaredMethods()) {
                if (method.getParameterCount() == 0 && !Modifier.isStatic(method.getModifiers())
                        && (method.getName().equals("get" + capitalized) || method.getName().equals("is" + capitalized))
                        && opened(method)) {
                    return method;
                }
            }
        }
        return null;
    }

    /** The type of {@code member}, a field or a getter. */
    static Class<?> type(Member member) {
        return member instanceof Field field ? field.getType() : ((Method) member).getReturnType();
    }

    private static boolean opened(AccessibleObject member) {
        return member.trySetAccessible();
    }

    private static Object read(Member member, Object owner) {
        try {
            return member instanceof Field field ? field.get(owner) : ((Method) member).invoke(owner);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException thrown) {
                throw thrown;
            }
            throw unreadable(member, e);
        } catch (IllegalAccessException e) {
            throw unreadable(member, e);
        }
    }

    private static IllegalStateException unreadable(Member member, Exception cause) {
        return new IllegalStateException(member.getDeclaringClass().getSimpleName() + "." + member.getName()
                + ": a part of a key that cannot be read", cause);
    }
}
