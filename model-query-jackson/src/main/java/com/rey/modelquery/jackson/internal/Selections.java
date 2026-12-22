package com.rey.modelquery.jackson.internal;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.ChildProperty;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.SelectSet;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/** Immutable registration graph shared by the JSON adapters (R-JSN-02). */
@Incubating
public final class Selections {
    private final Map<Class<?>, Model> models;

    /** Visit registered indexes first so a cycle cannot replace a registration (R-JSN-02). */
    public Selections(Collection<FieldIndex<?>> roots) {
        for (var root : roots) {
            if (root.selectedMember().isEmpty()) {
                throw new IllegalArgumentException(root.model().getName() + " requires @Selected");
            }
        }
        var pending = new ArrayDeque<>(roots);
        var found = new HashMap<Class<?>, Model>();
        while (!pending.isEmpty()) {
            var index = pending.remove();
            if (found.containsKey(index.model())) {
                continue;
            }
            var model = new Model(index, roots.contains(index));
            found.put(index.model(), model);
            for (var property : model.properties.values()) {
                var target = property.target;
                if (target != null && (property.child == null || target.selectedMember().isPresent())) {
                    pending.add(target);
                }
            }
        }
        models = Map.copyOf(found);
    }

    /** Only an exact registration opens a root scope (R-JSN-02). */
    public Model root(Class<?> type) {
        Model model = models.get(type);
        return model != null && model.root ? model : null;
    }

    /** A supertype can serve a model, but adding its first writer would change empty-bean handling. */
    public boolean needsTripwire(Class<?> type, boolean hasWriters) {
        for (var model : models.keySet()) {
            if (model.isAssignableFrom(type) || (hasWriters && type.isAssignableFrom(model))) {
                return true;
            }
        }
        return false;
    }

    /** A registered model or its subtype, whose serializer must pass through the guard (D-363). */
    public boolean claims(Class<?> type) {
        for (var model : models.keySet()) {
            if (model.isAssignableFrom(type)) {
                return true;
            }
        }
        return false;
    }

    /** Only joins and selected children extend the controlled graph (R-JSN-04). */
    public Model target(Property property) {
        if (property == null || property.target == null
                || property.child != null && property.target.selectedMember().isEmpty()) {
            return null;
        }
        return models.get(property.target.model());
    }

    /**
     * Return null to delegate an uncontrolled value. Check identity before any accessor (D-360). An edge keeps every
     * value its declared Java type admits; only a value outside it was produced by a pass-through serializer.
     */
    public Model gate(Class<?> runtime, Class<?> builtFor, Object context, String unsupported) {
        Edge edge = context instanceof Edge e && e.bound.isAssignableFrom(runtime) ? e : null;
        Model model = edge == null ? root(runtime) : target(edge.property);
        if (model == null) {
            return null;
        }
        String path = edge == null ? "<root>" : edge.property.name;
        if (model.type() != runtime || model.type() != builtFor) {
            throw model.error(path, "runtime " + runtime.getName() + ", serializer for " + builtFor.getName()
                    + (unsupported == null ? "" : ", " + unsupported));
        }
        if (unsupported != null) {
            throw model.error(path, unsupported);
        }
        return model;
    }

    /** A resolved join must exist in every enclosing index, up to the last child boundary (R-JSN-02). */
    public record Path(Model model, String prefix, Path parent) {
        /** Validate a writer and carry its prefix down joins. Children start their own selection. */
        public static Path descend(Path parent, Model owner, Property property) {
            if (property == null || property.selection || property.child != null) {
                return null;
            }
            String path = property.name;
            for (Path enclosing = parent; enclosing != null; enclosing = enclosing.parent) {
                path = enclosing.prefix + "." + path;
                enclosing.model.requirePath(path, property.target != null);
            }
            return property.target == null ? null : new Path(owner, property.name, parent);
        }
    }

    /** Model properties before wire naming (R-JSN-03). */
    public static final class Model {
        private final FieldIndex<Object> index;
        private final boolean root;
        private final Map<String, Property> properties;

        @SuppressWarnings("unchecked")
        private Model(FieldIndex<?> fields, boolean root) {
            this.root = root;
            index = (FieldIndex<Object>) fields;
            var declared = new HashMap<String, Property>();
            for (Field field : fields.model().getDeclaredFields()) {
                if (field.isSynthetic() || Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                String name = field.getName();
                ChildProperty<Object> child = index.child(name).<ChildProperty<Object>>map(value -> value)
                        .or(() -> index.valueChild(name)).or(() -> index.mapChild(name))
                        .or(() -> index.correlatedChild(name)).orElse(null);
                declared.put(name, new Property(name, child, index.nestedIndex(name).orElse(null),
                        index.selectedMember().filter(name::equals).isPresent()));
            }
            properties = Map.copyOf(declared);
        }

        /** A diagnostic with the declared type and property (R-JSN-02). */
        public IllegalArgumentException error(String name, String reason) {
            return new IllegalArgumentException(index.model().getName() + "." + name + ": " + reason);
        }

        /** Match a field, record accessor or unambiguous getter (R-JSN-03). */
        public Property resolve(Member member, String logical) {
            Property match = logical == null ? null : properties.get(logical);
            String name = member == null ? logical : member.getName();
            if (member instanceof Field || member instanceof Method && type().isRecord()) {
                if (member.getDeclaringClass() == type()) {
                    match = merge(match, name, name);
                }
            }
            if (member instanceof Method) {
                int prefix = name.startsWith("get") ? 3 : name.startsWith("is") ? 2 : 0;
                if (prefix > 0 && name.length() > prefix && !Character.isLowerCase(name.charAt(prefix))) {
                    String suffix = name.substring(prefix);
                    String decapitalized = Character.toLowerCase(suffix.charAt(0)) + suffix.substring(1);
                    int end = 0;
                    while (end < suffix.length() && Character.isUpperCase(suffix.charAt(end))) {
                        end++;
                    }
                    String legacy = suffix.substring(0, end).toLowerCase(java.util.Locale.ROOT) + suffix.substring(end);
                    match = merge(match, suffix, name);
                    match = merge(match, decapitalized, name);
                    match = merge(match, legacy, name);
                    if (prefix == 2) {
                        match = merge(match, name, name);
                    }
                }
            }
            if (match != null && !match.selection) {
                String key = match.name;
                if (match.child != null && index.selectedMember().isEmpty()) {
                    throw error(key, "child requires @Selected");
                }
                if (match.child == null && index.select(key).isEmpty() && index.presenceKey(key).isEmpty()) {
                    throw error(key, "unresolved model property");
                }
                if (match.target == null && (index.presenceKey(key).isPresent()
                        || index.child(key).isPresent() || index.correlatedChild(key).isPresent())) {
                    throw error(key, "missing nested index");
                }
            }
            return match;
        }

        private Property merge(Property match, String candidate, String accessor) {
            Property other = properties.get(candidate);
            if (other == null) {
                return match;
            }
            if (match != null && match != other) {
                throw error(accessor, "ambiguous " + match.name + " and " + other.name);
            }
            return other;
        }

        /** The declared model in this scope (R-JSN-04). */
        public Class<?> type() {
            return index.model();
        }

        /** Validate mapped join paths in the enclosing index before reading any values (R-JSN-02). */
        private void requirePath(String path, boolean join) {
            if (join ? index.presenceKey(path).isEmpty() : index.select(path).isEmpty()) {
                throw error(path, "unresolved nested model property");
            }
        }

        /** Open a root, join or child scope after resolving the declared edge (R-JSN-04). */
        public Scope enter(Object value, Object context) {
            Edge edge = context instanceof Edge e && e.property.target.model() == index.model() ? e : null;
            boolean join = edge != null && edge.property.child == null;
            var set = index.selectedIn(value).orElse(null);
            if (!join && set == null) {
                throw error("@Selected", "missing selection reader");
            }
            return new Scope(this, set, join ? edge : null);
        }
    }

    /** A resolved property independent of the serializer's wire name (R-JSN-03). */
    public record Property(String name, ChildProperty<Object> child, FieldIndex<?> target, boolean selection) {}

    private record Edge(Scope enclosing, Property property, Class<?> bound) {}

    /** Per-call selection, intersected with any enclosing join scopes (R-JSN-04). */
    public static final class Scope {
        private final Model model;
        private final SelectSet<Object> selection;
        private final Edge parent;

        private Scope(Model model, SelectSet<Object> selection, Edge parent) {
            this.model = model;
            this.selection = selection;
            this.parent = parent;
        }

        /** Test eligibility before invoking any property writer (R-JSN-06). */
        public boolean allows(Property property) {
            if (property == null) {
                return true;
            }
            if (property.child != null) {
                return selection.loaded(property.child);
            }
            return !property.selection && includes(property.name, property.target != null);
        }

        private boolean includes(String path, boolean join) {
            if (selection != null) {
                boolean included = join
                        ? model.index.presenceKey(path).orElseThrow(() -> missing(path)).fields().stream()
                                .allMatch(selection::contains)
                        : selection.contains(model.index.select(path).orElseThrow(() -> missing(path)));
                if (!included) {
                    return false;
                }
            }
            return parent == null || parent.enclosing.includes(parent.property.name + "." + path, join);
        }

        private IllegalArgumentException missing(String path) {
            return model.error(path, "unresolved nested model property");
        }

        /** Context for one nested delegate call; {@code bound} is the edge's declared value or element type. */
        public Object context(Property property, Class<?> bound) {
            return property == null || property.target == null ? null : new Edge(this, property, bound);
        }
    }
}
