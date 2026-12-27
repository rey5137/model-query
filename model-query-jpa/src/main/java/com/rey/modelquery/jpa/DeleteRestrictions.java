package com.rey.modelquery.jpa;

import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import jakarta.persistence.metamodel.EmbeddableType;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.SingularAttribute;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A key select cannot remove a predicate the provider itself repeats (R-WRT-11, D-428). */
final class DeleteRestrictions {
    private static final Pattern SUBQUERY = Pattern.compile("(?i)\\b(?:select|table)\\b");

    private DeleteRestrictions() {}

    static void check(Class<?> root, Map<String, String> fragments) {
        fragments.forEach((source, sql) -> {
            if (sql == null || sql.isBlank() || subquery(sql)) {
                String reason = sql == null || sql.isBlank() ? " cannot be read" : " may contain a sub-query";
                throw new ModelQueryExecutionException(MqCode.MQ4022, root.getSimpleName() + ": " + source + reason
                        + ". A multi-table bulk delete can lose rows. Use throughEntities() or a mapping without "
                        + "the sub-query.");
            }
        });
    }

    static boolean subquery(String sql) {
        String text = sql.replace("$PlaceHolder$.", "").replace("{@}.", "");
        var words = SUBQUERY.matcher(text);
        if (!words.find()) {
            return false;
        }
        // Dialects disagree about escapes, comments, arrays and quoting. Only skip unambiguous literals.
        if (text.indexOf('\\') >= 0 || text.indexOf('$') >= 0 || text.indexOf('#') >= 0
                || text.contains("--") || text.contains("/*") || text.indexOf('[') >= 0) {
            return true;
        }
        int start = 0;
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote == 0) {
                if (c == '\'' && i > 0) {
                    int prefix = text.codePointBefore(i);
                    if (Character.isLetterOrDigit(prefix) || prefix == '_' || prefix == '&') {
                        return true;
                    }
                }
                if (c == '\'' || c == '"' || c == '`') {
                    if (words.region(start, i).find()) {
                        return true;
                    }
                    quote = c;
                }
            } else if (c == quote) {
                if (i + 1 < text.length() && text.charAt(i + 1) == quote) {
                    i++;
                } else {
                    quote = 0;
                    start = i + 1;
                }
            }
        }
        return quote != 0 || words.region(start, text.length()).find();
    }

    static Map<String, String> annotated(Metamodel model, Class<?> root) {
        var fragments = new LinkedHashMap<String, String>();
        try {
            for (var entity : model.getEntities()) {
                if (root.isAssignableFrom(entity.getJavaType())) {
                    for (Class<?> type = entity.getJavaType(); type != null; type = type.getSuperclass()) {
                        for (var annotation : type.getDeclaredAnnotations()) {
                            switch (annotation.annotationType().getName()) {
                                case "org.hibernate.annotations.SQLRestriction" ->
                                        add(fragments, "restriction", annotation, "value");
                                case "org.hibernate.annotations.Where" ->
                                        add(fragments, "restriction", annotation, "clause");
                                case "org.hibernate.annotations.DiscriminatorFormula" ->
                                        add(fragments, "discriminator formula", annotation, "value");
                                default -> { }
                            }
                        }
                    }
                    for (var attribute : entity.getSingularAttributes()) {
                        if (attribute.isId()) {
                            id(attribute, fragments, new HashSet<>());
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unreadable) {
            fragments.put("mapping restriction", "");
        }
        return fragments;
    }

    private static void id(SingularAttribute<?, ?> attribute,
            Map<String, String> fragments, Set<ManagedType<?>> seen) throws ReflectiveOperationException {
        if (attribute.getJavaMember() instanceof AnnotatedElement member) {
            for (var annotation : member.getAnnotations()) {
                switch (annotation.annotationType().getName()) {
                    case "org.hibernate.annotations.Formula" -> add(fragments, "id read", annotation, "value");
                    case "org.hibernate.annotations.ColumnTransformer" -> transformer(fragments, annotation);
                    case "org.hibernate.annotations.ColumnTransformers" -> {
                        var method = annotation.annotationType().getMethod("value");
                        for (var item : (Annotation[]) method.invoke(annotation)) {
                            transformer(fragments, item);
                        }
                    }
                    default -> { }
                }
            }
        } else {
            fragments.put("id read " + fragments.size(), "");
        }
        if (attribute.getType() instanceof EmbeddableType<?> type && seen.add(type)) {
            for (var part : type.getSingularAttributes()) {
                id(part, fragments, seen);
            }
        }
    }

    private static void transformer(Map<String, String> fragments, Annotation annotation)
            throws ReflectiveOperationException {
        String read = (String) annotation.annotationType().getMethod("read").invoke(annotation);
        if (!read.isBlank()) {
            fragments.put("id read " + fragments.size(), read);
        }
    }

    private static void add(Map<String, String> fragments, String label, Annotation annotation, String method)
            throws ReflectiveOperationException {
        fragments.put(label + " " + fragments.size(), (String) annotation.annotationType().getMethod(method)
                .invoke(annotation));
    }
}
