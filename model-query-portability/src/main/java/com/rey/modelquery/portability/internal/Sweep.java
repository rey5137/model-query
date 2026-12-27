package com.rey.modelquery.portability.internal;

import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.WriteAssignment;
import com.rey.modelquery.jpa.WriteKind;
import com.rey.modelquery.jpa.spi.VendorProfile;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.SingularAttribute;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The definitions a sweep runs: each {@code static final} field of a holder that holds a {@code ModelQuery},
 * {@code ModelUpdate}, {@code ModelDelete}, {@code ModelInsert}, {@code ValuesInsert} or {@code ModelPersist}, run with
 * one default operation and marked "first statement only" from the definition's public facts, erring towards
 * marking (D-138).
 *
 * @implSpec R-INS-12, D-138
 */
public final class Sweep {

    /** The id generation strategies whose id is drawn by a statement before the insert. */
    private static final Set<String> DRAWN = Set.of("SEQUENCE", "TABLE", "AUTO");

    private Sweep() {
    }

    /** Whether {@code value} is a definition a sweep runs. */
    public static boolean isDefinition(Object value) {
        return value instanceof ModelQuery || value instanceof ModelUpdate || value instanceof ModelDelete
                || value instanceof ModelInsert || value instanceof ModelPersist;
    }

    /**
     * Whether {@code field} is a definition field: {@code static final}, holding a definition.
     *
     * @throws IllegalStateException when the field cannot be read
     */
    public static boolean isDefinitionField(Field field) {
        int modifiers = field.getModifiers();
        return Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers) && isDefinition(read(field));
    }

    /** The definition fields of {@code holder}, by name. */
    public static List<Field> definitionFields(Class<?> holder) {
        List<Field> fields = new ArrayList<>();
        for (Field field : holder.getDeclaredFields()) {
            if (!field.isSynthetic() && isDefinitionField(field)) {
                fields.add(field);
            }
        }
        fields.sort(Comparator.comparing(Field::getName));
        return fields;
    }

    /** The call a sweep makes for the definition in {@code field}, labelled {@code Holder.FIELD operation}. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static DryCall call(Field field) {
        Object definition = read(field);
        String name = field.getDeclaringClass().getSimpleName() + "." + field.getName();
        StatementMark mark = mark(definition);
        if (definition instanceof ModelQuery q) {
            return DryCall.swept(name + " list", q.rootEntity(), x -> x.list(q, Limit.unlimited()), mark);
        }
        if (definition instanceof ModelUpdate u) {
            return DryCall.swept(name + " update", u.rootEntity(), x -> x.update(u), mark);
        }
        if (definition instanceof ModelDelete d) {
            return DryCall.swept(name + " delete", d.rootEntity(), x -> x.delete(d), mark);
        }
        if (definition instanceof ModelInsert i) { // a ValuesInsert is one too
            return DryCall.swept(name + " insert", i.rootEntity(), x -> x.insert(i), mark);
        }
        ModelPersist p = (ModelPersist) definition;
        return DryCall.swept(name + " persist", p.rootEntity(), x -> x.persist(p), mark);
    }

    /**
     * Whether a statement after the first of {@code definition}'s run could still be refused, told from its public
     * facts: the one rule per definition kind, for a swept definition and a replayed call of it (D-418).
     */
    static StatementMark mark(Object definition) {
        if (definition instanceof ModelQuery<?, ?, ?> q) {
            return (emf, profile, config) -> q.primaryKeyFirst().isPresent();
        }
        if (definition instanceof ModelUpdate<?, ?> u) {
            return (emf, profile, config) -> u.chunkOptions().isPresent() || u.entityMode()
                    || !profile.targetTableInSubquery()
                    || u.distinctKeys().map(keys -> mayTakeMoreStatements(profile, u.primaryKey().columns().size(),
                            keys.size())).orElse(false);
        }
        if (definition instanceof ModelDelete<?, ?> d) {
            return new DeleteMark(d);
        }
        if (definition instanceof ValuesInsert<?, ?, ?> v) {
            return (emf, profile, config) -> v.chunkOptions().isPresent() || idDrawn(emf, v.rootEntity())
                    || splitsRows(v, emf, profile, config);
        }
        if (definition instanceof ModelInsert<?, ?> i) {
            return (emf, profile, config) -> i.chunkOptions().isPresent();
        }
        ModelPersist<?, ?, ?> p = (ModelPersist<?, ?, ?>) definition;
        // Every library refusal precedes em.persist, but an id drawn from a sequence or table is the first statement.
        return (emf, profile, config) -> idDrawn(emf, p.rootEntity()) && !p.writesId(emf.getMetamodel());
    }

    /** Keep the definition for the dry run's target-specific delete plan check after the first pass (D-427). */
    record DeleteMark(ModelDelete<?, ?> delete) implements StatementMark {
        @Override
        public boolean test(EntityManagerFactory emf, VendorProfile profile, ModelQueryConfig config) {
            return delete.chunkOptions().isPresent() || delete.entityMode() || !profile.targetTableInSubquery()
                    || delete.distinctKeys().map(keys -> mayTakeMoreStatements(profile,
                            delete.primaryKey().columns().size(), keys.size())).orElse(false);
        }
    }

    /**
     * Whether {@code keys} distinct keys of {@code columns} columns each may take a further statement (R-EXE-13,
     * D-63): more than half of what a statement of the keys alone takes, the largest power of two within the IN-list
     * and bind limits. Half leaves room for the statement's own binds, so it is a "may": keys over it can take one
     * statement, and own binds of more than half the budget can split fewer, as 1,800 of 2,000 split 200 keys.
     */
    static boolean mayTakeMoreStatements(VendorProfile profile, int columns, int keys) {
        int clamp = Math.min(profile.maxInListSize(), profile.maxBindParameters() / columns);
        return keys > Integer.highestOneBit(Math.max(1, clamp)) / 2;
    }

    /**
     * Whether {@code v}'s rows take more than one statement, counted as the executor counts the rows of one (R-WRT-29,
     * R-WRT-49): the value columns, the configured {@code INSERT} write assignments they leave, the version seed and a
     * drawn id bind in every row, and the conflict clause binds once.
     */
    private static boolean splitsRows(ValuesInsert<?, ?, ?> v, EntityManagerFactory emf, VendorProfile profile,
            ModelQueryConfig config) {
        Metamodel metamodel = emf.getMetamodel();
        List<String> attributes = v.valueAttributes(metamodel);
        Set<String> own = new HashSet<>(attributes);
        own.addAll(v.computedValues(metamodel,
                RenderOptions.of(profile.maxInListSize(), profile.maxBindParameters())).keySet());
        int binds = attributes.size()
                + (int) assigned(config, v.rootEntity(), WriteKind.INSERT).filter(path -> !own.contains(path)).count();
        for (SingularAttribute<?, ?> attribute : metamodel.entity(v.rootEntity()).getSingularAttributes()) {
            if (attribute.isVersion() || attribute.isId() && !isIdentity(attribute) && own.stream().noneMatch(
                    path -> path.equals(attribute.getName()) || path.startsWith(attribute.getName() + "."))) {
                binds++;
            }
        }
        List<String> updated = v.conflictUpdateAdds(assigned(config, v.rootEntity(), WriteKind.UPDATE).toList());
        int free = Math.max(0, profile.maxBindParameters() - v.conflictBinds(metamodel, updated));
        int perStatement = Math.min(free / Math.max(1, binds), profile.maxValuesRows());
        return v.rowCount() > Math.max(1, perStatement);
    }

    /** The paths of the write assignments of {@code config} that a {@code write} of {@code root} applies. */
    private static Stream<String> assigned(ModelQueryConfig config, Class<?> root, WriteKind write) {
        return config.writeAssignments().stream()
                .filter(a -> a.entity().isAssignableFrom(root)
                        && (a.kind() == write || a.kind() == WriteKind.INSERT_AND_UPDATE))
                .map(WriteAssignment::attribute);
    }

    private static boolean isIdentity(SingularAttribute<?, ?> attribute) {
        if (!(attribute.getJavaMember() instanceof AnnotatedElement member)) {
            return false;
        }
        GeneratedValue generated = member.getAnnotation(GeneratedValue.class);
        return generated != null && generated.strategy() == GenerationType.IDENTITY;
    }

    /**
     * Whether {@code root}'s id is generated by a strategy that draws it with a statement of its own; read from the
     * {@code @GeneratedValue} annotation, so one declared in {@code orm.xml} is missed.
     */
    private static boolean idDrawn(EntityManagerFactory emf, Class<?> root) {
        for (SingularAttribute<?, ?> attribute : emf.getMetamodel().entity(root).getSingularAttributes()) {
            if (attribute.isId() && attribute.getJavaMember() instanceof AnnotatedElement member) {
                GeneratedValue generated = member.getAnnotation(GeneratedValue.class);
                if (generated != null && DRAWN.contains(generated.strategy().name())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Object read(Field field) {
        if (!Modifier.isStatic(field.getModifiers())) {
            return null;
        }
        try {
            field.setAccessible(true);
            return field.get(null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException(field + " cannot be read: " + e, e);
        }
    }
}
