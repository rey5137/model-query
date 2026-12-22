package com.rey.modelquery.audit;

import com.rey.modelquery.core.ChildProperty;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.JoinPlan;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.Row;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.bytebuddy.jar.asm.ClassReader;
import net.bytebuddy.jar.asm.ClassVisitor;
import net.bytebuddy.jar.asm.MethodVisitor;
import net.bytebuddy.jar.asm.Opcodes;
import net.bytebuddy.utility.OpenedClassReader;

/** Metadata is Q-specific; selection is always measured from the actual row. */
final class ModelProperties {
    private static final ClassValue<ClassValue<Optional<ModelProperties>>> MAPPERS = new ClassValue<>() {
        @Override
        protected ClassValue<Optional<ModelProperties>> computeValue(Class<?> host) {
            return new ClassValue<>() {
                @Override
                protected Optional<ModelProperties> computeValue(Class<?> modelClass) {
                    return mapperProperties(host, modelClass);
                }
            };
        }
    };
    private static final Set<String> WARNED_HAND_WRITTEN = ConcurrentHashMap.newKeySet();
    private static final Set<String> WARNED_UNREADABLE = ConcurrentHashMap.newKeySet();
    private final ClassValue<Map<String, ModelProperties>> nested = new ClassValue<>() {
        @Override
        protected Map<String, ModelProperties> computeValue(Class<?> modelClass) {
            return new ConcurrentHashMap<>();
        }
    };
    private final Class<?> qClass;
    private final Class<?> rootModel;
    private final Class<?> modelClass;
    private final FieldIndex<?> fields;
    private final String prefix;
    private final Map<String, Integer> propertyBits;
    private final Map<String, TableField<?, ?>> joins;
    /**
     * The children the field index leaves out: the root model's correlated ones (R-FCH-25), and a joined model's
     * children, which only its own generated class declares.
     */
    private final Set<String> children;
    private final Set<String> mapped;
    /** Non-private fields with no public getter: another class reads them unseen, so none is reported unread. */
    private final Set<String> unreportable;
    private final Map<String, String> constants;
    private final Map<SelectField<?, ?>, String> fieldProperties;
    private final Map<SelectSet<?>, String> setNames;

    private ModelProperties(Class<?> qClass, Class<?> rootModel, Class<?> modelClass, FieldIndex<?> fields,
            String prefix) {
        this.qClass = qClass;
        this.rootModel = rootModel;
        this.modelClass = modelClass;
        this.fields = fields;
        this.prefix = prefix;
        Map<String, Integer> bits = new LinkedHashMap<>();
        if (modelClass.isRecord()) {
            for (var component : modelClass.getRecordComponents()) {
                bits.put(component.getName(), bits.size());
            }
        } else {
            for (Method method : modelClass.getMethods()) {
                if (method.getParameterCount() == 0 && method.getReturnType() != void.class
                        && !Modifier.isStatic(method.getModifiers()) && method.getDeclaringClass() != Object.class) {
                    String name = propertyName(method.getName());
                    if (!name.equals(method.getName()) && fields.select(prefix + name).isEmpty()
                            && fields.select(prefix + method.getName()).isPresent()) {
                        name = method.getName();
                    }
                    bits.computeIfAbsent(name, ignored -> bits.size());
                }
            }
        }
        // A mapped field with no getter is read only through other methods, so it is a property too (R-INS-19).
        Set<String> candidates = new LinkedHashSet<>(bits.keySet());
        Set<String> direct = new HashSet<>();
        if (!modelClass.isRecord()) {
            for (var field : modelClass.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    candidates.add(field.getName());
                    if (!Modifier.isPrivate(field.getModifiers()) && !bits.containsKey(field.getName())) {
                        direct.add(field.getName());
                    }
                }
            }
        }
        this.unreportable = Set.copyOf(direct);
        Map<String, TableField<?, ?>> tables = new LinkedHashMap<>();
        for (var field : qClass.getFields()) {
            if (!Modifier.isStatic(field.getModifiers()) || !TableField.class.isAssignableFrom(field.getType())) {
                continue;
            }
            try {
                TableField<?, ?> table = (TableField<?, ?>) field.get(null);
                if (table.presenceKey() == null) {
                    continue;
                }
                for (String property : candidates) {
                    String path = prefix + property;
                    boolean matches = table.presenceKey().columns().stream().allMatch(column ->
                            fields.select(path + "." + column.property().orElse(column.name()))
                                    .filter(mapped -> mapped.equals(reRoot(column, rootModel, table))).isPresent());
                    if (matches) {
                        tables.put(property, table);
                    }
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Cannot read join metadata in " + qClass.getName(), e);
            }
        }
        this.joins = Map.copyOf(tables);
        this.children = prefix.isEmpty() ? correlatedChildren(qClass) : joinedChildren(qClass, modelClass);
        this.mapped = candidates.stream().filter(property -> joins.containsKey(property)
                || children.contains(property)
                || fields.select(prefix + property).isPresent() || fields.child(prefix + property).isPresent()
                || fields.valueChild(prefix + property).isPresent() || fields.mapChild(prefix + property).isPresent())
                .collect(Collectors.toUnmodifiableSet());
        mapped.forEach(property -> bits.putIfAbsent(property, bits.size()));
        this.propertyBits = Map.copyOf(bits);
        Map<String, String> names = new LinkedHashMap<>();
        Map<SelectField<?, ?>, String> propertiesByField = new LinkedHashMap<>();
        for (String property : bits.keySet()) {
            fields.select(prefix + property).ifPresent(field -> propertiesByField.putIfAbsent(field, property));
        }
        Map<SelectSet<?>, String> sets = new LinkedHashMap<>();
        for (var field : qClass.getFields()) {
            if (!Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            try {
                Object constant = field.get(null);
                if (constant == null) {
                    continue;
                }
                if (SelectField.class.isAssignableFrom(field.getType())) {
                    for (String property : bits.keySet()) {
                        if (fields.select(prefix + property).filter(constant::equals).isPresent()) {
                            names.putIfAbsent(property, qClass.getSimpleName() + "." + field.getName());
                        }
                    }
                } else if (SelectSet.class.isAssignableFrom(field.getType()) && !field.getName().equals("DEFAULT")) {
                    sets.putIfAbsent((SelectSet<?>) constant, field.getName());
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Cannot read selection metadata in " + qClass.getName(), e);
            }
        }
        for (var field : qClass.getFields()) {
            if (Modifier.isStatic(field.getModifiers()) && SelectSet.class.isAssignableFrom(field.getType())
                    && field.getName().equals("DEFAULT")) {
                try {
                    SelectSet<?> constant = (SelectSet<?>) field.get(null);
                    if (constant != null) {
                        sets.putIfAbsent(constant, "DEFAULT");
                    }
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException("Cannot read selection metadata in " + qClass.getName(), e);
                }
            }
        }
        this.constants = Map.copyOf(names);
        this.fieldProperties = Map.copyOf(propertiesByField);
        this.setNames = Map.copyOf(sets);
    }

    Map<String, String> constants() { return constants; }

    Class<?> modelClass() { return modelClass; }

    String describeSelect(SelectSet<?> select) {
        if (select == null) {
            return "*";
        }
        String constant = setNames.get(select);
        return constant != null ? constant : select.toString();
    }

    /**
     * The properties {@code query}'s own {@code select()} maps, less {@code engineKey}: a child query's foreign key,
     * which the engine selects and reads from the row to group children whether or not the plan names it (R-FCH-05),
     * so it is never reported unread (api/16 §Unread columns).
     */
    List<String> requestedProperties(ModelQuery<?, ?, ?> query, SelectField<?, ?> engineKey) {
        if (query.select() == null) {
            return List.of();
        }
        List<String> requested = new ArrayList<>();
        for (SelectField<?, ?> field : query.select().fields()) {
            if (field.equals(engineKey)) {
                continue;
            }
            String property = fieldProperties.get(field);
            if (property != null && !unreportable.contains(property) && !requested.contains(property)) {
                requested.add(property);
            }
        }
        return List.copyOf(requested);
    }

    /** The names of {@code qClass}'s generated {@link CorrelatedChildField} constants. */
    private static Set<String> correlatedChildren(Class<?> qClass) {
        Set<String> names = new HashSet<>();
        for (var field : qClass.getFields()) {
            if (Modifier.isStatic(field.getModifiers())
                    && CorrelatedChildField.class.isAssignableFrom(field.getType())) {
                try {
                    names.add(((CorrelatedChildField<?, ?>) field.get(null)).name());
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException("Cannot read child metadata in " + qClass.getName(), e);
                }
            }
        }
        return Set.copyOf(names);
    }

    /**
     * The names of the child constants that {@code modelClass}'s own generated class declares,
     * found among the generated classes {@code qClass} reads from: a joined model's mapping and columns come from it.
     */
    private static Set<String> joinedChildren(Class<?> qClass, Class<?> modelClass) {
        Set<String> names = new HashSet<>();
        for (Class<?> generated : GENERATED.get(qClass)) {
            for (var field : generated.getFields()) {
                boolean child = ChildProperty.class.isAssignableFrom(field.getType());
                if (!Modifier.isStatic(field.getModifiers()) || !child
                        || !(field.getGenericType() instanceof ParameterizedType type)
                        || !(type.getActualTypeArguments()[0] instanceof Class<?> parent)
                        || !parent.isAssignableFrom(modelClass)) {
                    continue;
                }
                try {
                    names.add(((ChildProperty<?>) field.get(null)).name());
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException("Cannot read child metadata in " + generated.getName(), e);
                }
            }
        }
        return Set.copyOf(names);
    }

    /** {@code qClass} and the generated classes whose constants it reads, transitively. */
    private static final ClassValue<List<Class<?>>> GENERATED = new ClassValue<>() {
        @Override
        protected List<Class<?>> computeValue(Class<?> qClass) {
            Set<Class<?>> seen = new LinkedHashSet<>(List.of(qClass));
            Deque<Class<?>> pending = new ArrayDeque<>(seen);
            while (!pending.isEmpty()) {
                Class<?> next = pending.pop();
                for (String owner : staticOwners(next)) {
                    try {
                        Class<?> type = Class.forName(owner.replace('/', '.'), false, next.getClassLoader());
                        if (hasFieldsMethod(type) && seen.add(type)) {
                            pending.push(type);
                        }
                    } catch (ClassNotFoundException | LinkageError e) {
                        // Not visible from the generated class's loader, so not a model class it maps through.
                    }
                }
            }
            return List.copyOf(seen);
        }
    };

    /**
     * The owners of the static fields {@code type}'s code reads, from its class file; empty, with one warning per
     * class, when the class file is missing, unreadable or newer than the bundled ASM, so the audit never fails the
     * adopter's query.
     */
    static Set<String> staticOwners(Class<?> type) {
        String resource = type.getName().replace('.', '/') + ".class";
        ClassLoader loader = type.getClassLoader();
        try (InputStream in = loader == null ? ClassLoader.getSystemResourceAsStream(resource)
                : loader.getResourceAsStream(resource)) {
            if (in == null) {
                warnUnreadable(type, "its class file is not found");
                return Set.of();
            }
            Set<String> owners = new HashSet<>();
            OpenedClassReader.of(in.readAllBytes()).accept(new ClassVisitor(OpenedClassReader.ASM_API) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                        String[] exceptions) {
                    return new MethodVisitor(OpenedClassReader.ASM_API) {
                        @Override
                        public void visitFieldInsn(int opcode, String owner, String field, String fieldDescriptor) {
                            if (opcode == Opcodes.GETSTATIC && !owner.startsWith("java/")) {
                                owners.add(owner);
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return owners;
        } catch (IOException | RuntimeException e) {
            warnUnreadable(type, "its class file cannot be read (" + e + ")");
            return Set.of();
        }
    }

    private static void warnUnreadable(Class<?> type, String reason) {
        if (WARNED_UNREADABLE.add(type.getName())) {
            System.getLogger(ModelProperties.class.getName()).log(System.Logger.Level.WARNING,
                    "Generated classes read by " + type.getName() + " are not audited: " + reason);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ColumnField<?, ?, ?> reRoot(ColumnField column, Class<?> model, TableField table) {
        return column.withTable(model, table);
    }

    static ModelProperties of(ModelQuery<?, ?, ?> query, Class<?> modelClass) {
        Class<?> host = query.mapper().getClass().getNestHost();
        return MAPPERS.get(host).get(modelClass).orElse(null);
    }

    private static Optional<ModelProperties> mapperProperties(Class<?> host, Class<?> modelClass) {
        if (!hasFieldsMethod(host)) {
            if (WARNED_HAND_WRITTEN.add(modelClass.getName())) {
                System.getLogger(ModelProperties.class.getName()).log(System.Logger.Level.WARNING,
                        "Hand-written mapper for " + modelClass.getName() + "; models are not audited");
            }
            return Optional.empty();
        }
        try {
            return Optional.of(new ModelProperties(host, modelClass, modelClass,
                    (FieldIndex<?>) host.getMethod("fields").invoke(null), ""));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read fields() in " + host.getName(), e);
        }
    }

    private static final ClassValue<Boolean> HAS_FIELDS_METHOD = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                Method method = type.getMethod("fields");
                return Modifier.isStatic(method.getModifiers())
                        && FieldIndex.class.isAssignableFrom(method.getReturnType());
            } catch (NoSuchMethodException e) {
                return false;
            }
        }
    };

    static boolean hasFieldsMethod(Class<?> type) {
        return HAS_FIELDS_METHOD.get(type);
    }

    ModelProperties nested(String property, Class<?> modelClass) {
        String path = prefix + property + ".";
        return nested.get(modelClass).computeIfAbsent(path, ignored ->
                new ModelProperties(qClass, rootModel, modelClass, fields, path));
    }

    Map<String, Integer> propertyBits() {
        return propertyBits;
    }

    Set<String> mapped() {
        return mapped;
    }

    void recordMappingReads(Tag tag, Row row) {
        propertyBits.keySet().forEach(property -> fields.select(prefix + property)
                .filter(field -> ReadAccess.wasRowRead(row, field)).ifPresent(ignored -> tag.read(property)));
    }

    Map<String, TableField<?, ?>> joins() {
        return joins;
    }

    String prefix() {
        return prefix;
    }

    /** Follow the prefix to the joined model's plan, or use the query's own plan at the root. */
    private boolean loadsChild(ModelQuery<?, ?, ?> query, String property) {
        Stream<FetchPlan<?>> plans = query.fetch().stream().map(plan -> plan);
        String[] path = prefix.isEmpty() ? new String[0] : prefix.substring(0, prefix.length() - 1).split("\\.");
        for (String join : path) {
            plans = plans.<JoinPlan<?, ?>>flatMap(plan -> plan.joinPlans().stream())
                    .filter(plan -> plan.field().name().equals(join)).<FetchPlan<?>>map(JoinPlan::plan);
        }
        return plans.anyMatch(plan -> plan.childLoads().stream().anyMatch(load -> load.field().name().equals(property))
                || plan.valueLoads().stream().anyMatch(load -> load.field().name().equals(property))
                || plan.mapLoads().stream().anyMatch(load -> load.field().name().equals(property)));
    }

    BitSet selectionBitSet(ModelQuery<?, ?, ?> query, Row row) {
        BitSet selected = new BitSet(propertyBits.size());
        propertyBits.forEach((property, bit) -> {
            TableField<?, ?> join = joins.get(property);
            if (join != null) {
                Row scoped = row.scoped(join);
                if (join.presenceKey().columns().stream().allMatch(scoped::isSelected)) {
                    selected.set(bit);
                }
            } else if (fields.child(prefix + property).isPresent() || children.contains(property)
                    || fields.valueChild(prefix + property).isPresent()
                    || fields.mapChild(prefix + property).isPresent()) {
                selected.set(bit, loadsChild(query, property));
            } else if (fields.select(prefix + property).filter(row::isSelected).isPresent()) {
                selected.set(bit);
            }
        });
        return selected;
    }

    /** What {@link #read} returns for a join reflection may not reach. */
    static final Object INACCESSIBLE = new Object();

    /**
     * The join {@code property} of {@code model}, through its public getter or, a class having none, its declared
     * field; {@link #INACCESSIBLE} when access is refused.
     */
    static Object read(Object model, String property) {
        try {
            Method getter = getter(model.getClass(), property);
            if (getter != null) {
                return getter.trySetAccessible() || getter.canAccess(model) ? getter.invoke(model) : INACCESSIBLE;
            }
            var field = model.getClass().getDeclaredField(property);
            return field.trySetAccessible() ? field.get(model) : INACCESSIBLE;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read join " + model.getClass().getName() + "." + property, e);
        }
    }

    private static Method getter(Class<?> modelClass, String property) {
        for (String name : List.of(property,
                "get" + Character.toUpperCase(property.charAt(0)) + property.substring(1))) {
            try {
                return modelClass.getMethod(name);
            } catch (NoSuchMethodException e) {
                // Try the next name, then the field.
            }
        }
        return null;
    }

    private static String propertyName(String method) {
        int prefix = method.startsWith("get") ? 3 : method.startsWith("is") ? 2 : 0;
        return prefix > 0 && method.length() > prefix && Character.isUpperCase(method.charAt(prefix))
                ? Character.toLowerCase(method.charAt(prefix)) + method.substring(prefix + 1) : method;
    }
}
