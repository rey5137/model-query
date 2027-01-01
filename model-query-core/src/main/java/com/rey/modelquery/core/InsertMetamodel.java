package com.rey.modelquery.core;

import com.rey.modelquery.core.ForeignKeyLookup.KeyAssignment;
import jakarta.persistence.AssociationOverride;
import jakarta.persistence.EntityManager;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.BasicType;
import jakarta.persistence.metamodel.Bindable;
import jakarta.persistence.metamodel.EmbeddableType;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.IdentifiableType;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.PluralAttribute;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.persistence.metamodel.Type;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The checks of an insert definition against the JPA metamodel, which {@code build()} cannot see: an executor runs
 * them on the definition's first execution per factory, before any statement (D-61, D-117).
 */
final class InsertMetamodel {

    /** The provider annotation that has a to-one's target joined, by name: core does not see the provider (INV-7). */
    private static final String NOT_FOUND = "org.hibernate.annotations.NotFound";

    /** The annotations by which a to-one's foreign key references other columns than its {@code @JoinColumn}s name. */
    private static final Set<String> OTHER_REFERENCES = Set.of("jakarta.persistence.JoinTable",
            "org.hibernate.annotations.JoinFormula", "org.hibernate.annotations.JoinColumnOrFormula",
            "org.hibernate.annotations.JoinColumnsOrFormulas", "org.hibernate.annotations.PropertyRef");

    /** The answers for the id below a to-one that prove its foreign key holds it (D-423). */
    private static final Set<ForeignKeyLookup.Answer> ID_HELD = Set.of(ForeignKeyLookup.Answer.LOCAL_COLUMN,
            ForeignKeyLookup.Answer.PARENT_COLUMN);

    private InsertMetamodel() {
    }

    /** The first segment of a dotted attribute name, the name itself when it has none. */
    static String head(String name) {
        int dot = name.indexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    /**
     * Whether {@code written}, the attributes an insert writes, hold {@code entity}'s whole id: the {@code @Id}, the
     * {@code @EmbeddedId} or each of its components, or every {@code @IdClass} attribute.
     *
     * @throws ModelQueryDefinitionException {@code MQ1802} when they hold only part of it (R-WRT-26)
     */
    static boolean writesId(EntityType<?> entity, List<String> written, String insert) {
        Set<String> ids = WriteRendering.idNames(entity);
        Set<String> whole = new HashSet<>();
        Set<String> parts = new HashSet<>();
        for (String name : written) {
            int dot = name.indexOf('.');
            String head = head(name);
            if (ids.contains(head)) {
                (dot < 0 ? whole : parts).add(name);
            }
        }
        for (String id : ids) {
            if (!whole.contains(id) && coversComponents(entity, id, parts)) {
                whole.add(id);
            }
        }
        if (whole.isEmpty() && parts.isEmpty()) {
            return false;
        }
        if (!whole.containsAll(ids)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1802, insert + ": writes part of the id " + ids + " of "
                    + entity.getJavaType().getSimpleName() + "; a row carries the whole id, or none when it is "
                    + "generated");
        }
        return true;
    }

    /** Whether {@code parts} names every component of the embeddable id attribute {@code id}. */
    private static boolean coversComponents(EntityType<?> entity, String id, Set<String> parts) {
        Attribute<?, ?> attribute = entity.getAttribute(id);
        if (!(attribute instanceof SingularAttribute<?, ?> singular
                && singular.getType() instanceof EmbeddableType<?> embeddable)) {
            return false;
        }
        return embeddable.getAttributes().stream().allMatch(part -> parts.contains(id + "." + part.getName()));
    }

    /**
     * Checks that every {@code map} of an insert-select reads a column of {@code source}, the entity it reads, and
     * copies it to an attribute of the same type: the database copies stored values, and the read path would
     * otherwise read another root's column from it. A to-one attribute and its target's id count as one type.
     *
     * @throws ModelQueryDefinitionException {@code MQ1801} otherwise (R-WRT-27)
     */
    static void checkMappings(Metamodel metamodel, EntityType<?> target, Class<?> source,
            List<InsertDraft.Mapped> mappings) {
        EntityType<?> read = metamodel.entity(source);
        for (InsertDraft.Mapped mapping : mappings) {
            requireOnSource(mapping.source(), source, "map(...) copies");
            Attribute<?, ?> written = attribute(target, mapping.target().name());
            Attribute<?, ?> copied = attribute(read, mapping.source().path());
            if (written != null && copied != null && !sameType(written, copied)) {
                throw new ModelQueryDefinitionException(MqCode.MQ1801, mapping.target() + ": mapped from "
                        + mapping.source() + ", whose attribute is a " + describe(copied) + ", but written to a "
                        + describe(written) + "; the database copies stored values, so both need one type");
            }
        }
    }

    /**
     * Checks that every column {@code conditions} read starts at {@code source}: the select runs on it. A sub-select's
     * own columns are its query's.
     *
     * @throws ModelQueryDefinitionException {@code MQ1801} otherwise (R-WRT-27)
     */
    static void checkWhere(Class<?> source, List<Condition> conditions) {
        for (Condition condition : conditions) {
            switch (condition.kind()) {
                case CUSTOM, EXISTS_SUBSELECT, NOT_EXISTS_SUBSELECT -> {
                }
                case EXISTS, NOT_EXISTS -> {
                    condition.path().ifPresent(path -> {
                        if (!path.pathRoot().isAssignableFrom(source)) {
                            throw new ModelQueryDefinitionException(MqCode.MQ1801, "where(...) reads "
                                    + path.describe() + ", but the insert-select reads " + source.getSimpleName());
                        }
                    });
                    checkWhere(source, condition.children());
                }
                default -> {
                    condition.column().ifPresent(field -> requireOnSource(field, source, "where(...) reads"));
                    condition.right().ifPresent(field -> requireOnSource(field, source, "where(...) reads"));
                    condition.operands().forEach(field -> requireOnSource(field, source, "where(...) reads"));
                    checkWhere(source, condition.children());
                }
            }
        }
    }

    /**
     * Checks that {@code keyType}, the key type an insert's generated method fixed, is {@code entity}'s boxed id type
     * (D-117). {@code Object}, where the processor saw no id, passes, and so does any type where the metamodel reports
     * no id type, as Hibernate 6 does for an {@code @IdClass}.
     *
     * @throws ModelQueryDefinitionException {@code MQ1807} otherwise (R-WRT-33, R-WRT-39)
     */
    static void checkKeyType(EntityType<?> entity, Class<?> keyType, String insert) {
        Type<?> id = entity.getIdType();
        if (keyType == Object.class || id == null) {
            return;
        }
        Class<?> idType = ColumnField.boxed(id.getJavaType());
        if (!keyType.equals(idType)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1807, insert + ": its keys are typed "
                    + keyType.getSimpleName() + ", but the id of " + entity.getJavaType().getSimpleName() + " is a "
                    + idType.getSimpleName() + " in the persistence unit, which an orm.xml mapping can change unseen "
                    + "by the processor; correct the mapping or the entity, and regenerate");
        }
    }

    /**
     * Checks that every embeddable on the way to {@code path}, an attribute of {@code entity} that {@code persist}
     * sets, can be instantiated with a no-arg constructor, as {@code persist} instantiates it (R-WRT-39).
     *
     * @throws ModelQueryDefinitionException {@code MQ1805} for a record or an embeddable with no no-arg constructor
     */
    static void checkInstantiable(EntityType<?> entity, String path, String persist) {
        ManagedType<?> owner = entity;
        String[] segments = path.split("\\.");
        for (int i = 0; i < segments.length - 1 && owner != null; i++) {
            Type<?> type = attribute(owner, segments[i]) instanceof SingularAttribute<?, ?> singular
                    ? singular.getType() : null;
            if (type instanceof EmbeddableType<?> embeddable) {
                Class<?> java = embeddable.getJavaType();
                if (java.isRecord() || !hasNoArgConstructor(java)) {
                    throw new ModelQueryDefinitionException(MqCode.MQ1805, persist + ": " + path + " is set on "
                            + java.getSimpleName() + ", " + (java.isRecord() ? "a record" : "an embeddable with no "
                            + "no-arg constructor") + ", which persist cannot instantiate and set; write it with "
                            + "insert, or give the embeddable a no-arg constructor");
                }
            }
            owner = type instanceof ManagedType<?> managed ? managed : null;
        }
    }

    private static boolean hasNoArgConstructor(Class<?> type) {
        try {
            type.getDeclaredConstructor();
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    /**
     * The attribute of {@code entity} that {@code column} writes, with the target's id attribute appended when it is a
     * to-one: the select of an insert-select copies the id, as {@code checkMappings} lets a to-one take one (R-WRT-27).
     * One inside an embeddable that the column holds as its entity, and one whose target has an {@code @IdClass}, are
     * named alone.
     */
    static String toOneIdPath(EntityType<?> entity, ColumnField<?, ?, ?> column) {
        String name = column.name();
        SingularAttribute<?, ?> toOne = toOne(entity, name);
        if (toOne != null && toOne.getType() instanceof IdentifiableType<?> target && target.hasSingleIdAttribute()
                && (name.indexOf('.') < 0 || !holdsEntity(column, toOne))) {
            return name + "." + singleId(target).getName();
        }
        return name;
    }

    /**
     * The attributes an insert or a conflict update writes a value of {@code column} to, each with where its value is:
     * {@link #toOneIdPath} alone, or for a to-one by a composite id one for each attribute of the key, ordered by name
     * at each level. The provider binds a whole key by its class, which an {@code @IdClass} has no mapping for and
     * another attribute of the key's class may give the wrong one (R-WRT-30, D-422).
     */
    static List<KeyPart> writtenParts(EntityType<?> entity, ColumnField<?, ?, ?> column) {
        SingularAttribute<?, ?> toOne = toOne(entity, column.name());
        if (toOne != null && !holdsEntity(column, toOne)) {
            var parts = new ArrayList<KeyPart>();
            if (addKeyParts(column.name(), toOne, List.of(), parts)) {
                return parts;
            }
        }
        return List.of(new KeyPart(toOneIdPath(entity, column), List.of()));
    }

    /** Give a rewrite only for a column the mapping actually has, even when the id check fails first. */
    static void checkKeyOwnership(EntityType<?> entity, ColumnField<?, ?, ?> column, ForeignKeyLookup lookup,
            MqCode code) {
        String name = column.name();
        String reason = ownership(entity, name, lookup, code);
        if (reason != null) {
            throw new ModelQueryDefinitionException(code, column + ": cannot write "
                    + entity.getJavaType().getSimpleName() + "." + name + " because " + reason);
        }
    }

    /** Why the to-one {@code name} has no key column of its own to write, or {@code null}. */
    private static String ownership(EntityType<?> entity, String name, ForeignKeyLookup lookup, MqCode code) {
        if (!(attribute(entity, name) instanceof SingularAttribute<?, ?> a) || !a.isAssociation()) {
            return null;
        }
        String reason = null;
        String inverse = mappedBy(a);
        var key = lookup.mapping(entity.getJavaType(), name).orElse(null);
        if (!inverse.isEmpty() || key != null && key.access() == ForeignKeyMapping.Access.INVERSE) {
            reason = "the inverse side has no foreign key column; write it on the owning side"
                    + (inverse.isEmpty() ? "" : ", " + inverse + " of its target");
        } else if (annotated(a, Set.of("jakarta.persistence.PrimaryKeyJoinColumn",
                "jakarta.persistence.PrimaryKeyJoinColumns"))
                || key != null && key.sharesPrimaryKey() && (code == MqCode.MQ1004
                        || alwaysJoined(entity, name, lookup))) {
            reason = "a foreign key column is part of the row's own primary key; " + rewrite(code);
        } else if (key != null && key.access() == ForeignKeyMapping.Access.FORMULA_ONLY) {
            reason = FORMULA;
        } else if (key != null && key.access() == ForeignKeyMapping.Access.MIXED) {
            reason = "the key combines columns and formulas; " + rewrite(code);
        }
        return reason;
    }

    /**
     * Pairs the paths the renderer binds with the stored key. A whole association binds its entire key,
     * as does its unsplit identifier for a primary-key reference. Other paths must cover it one for one.
     */
    static void pairValue(EntityType<?> entity, ColumnField<?, ?, ?> column, ForeignKeyLookup lookup, MqCode code,
            BooleanSupplier hasValue) {
        String name = column.name();
        if (!(attribute(entity, name) instanceof SingularAttribute<?, ?> association) || !association.isAssociation()) {
            checkDocumentKey(entity, column, name, lookup, code, hasValue);
            return;
        }
        checkKeyOwnership(entity, column, lookup, code);
        boolean bulk = code == MqCode.MQ1004;
        List<KeyPart> parts = bulk ? List.of(new KeyPart(name, List.of())) : writtenParts(entity, column);
        Class<?> root = entity.getJavaType();
        var key = lookup.mapping(root, name).orElse(null);
        String problem = null;
        if (!parts.isEmpty()) {
            checkDocumentKey(entity, column, name, lookup, code, hasValue);
        }
        if (parts.isEmpty()) {
            problem = "the declared type supplies no writable key parts";
        } else if (key == null) {
            if (bulk && !holdsEntity(column, association) && hasValue.getAsBoolean()
                    && idAnswers(entity, name, lookup).stream().anyMatch(answer ->
                            answer == ForeignKeyLookup.Answer.JOINS
                                    || answer == ForeignKeyLookup.Answer.TARGET_JOINED)) {
                problem = "the provider joins to read part of the target id";
            }
        } else {
            problem = keyProblem(entity, name, association, key, parts, lookup, hasValue);
            int covered = 0;
            for (KeyPart part : parts) {
                String path = part.path();
                boolean wholeId = key.referencesPrimaryKey() && association.getType() instanceof IdentifiableType<?> id
                        && id.hasSingleIdAttribute() && path.equals(name + "." + singleId(id).getName());
                covered += name.equals(path) || wholeId ? key.columnCount() : 1;
            }
            if (problem == null && covered != key.columnCount() && hasValue.getAsBoolean()) {
                problem = "the rendered parts cover " + covered + " columns but the foreign key has "
                        + key.columnCount();
            }
        }
        if (problem != null) {
            throw new ModelQueryDefinitionException(code, column + ": cannot write " + root.getSimpleName() + "." + name
                    + " by value because " + problem + "; " + rewrite(code));
        }
    }

    /** A whole value can still bind a code as an id. Follow those parts even when no path is split. */
    private static String keyProblem(EntityType<?> owner, String name, SingularAttribute<?, ?> association,
            ForeignKeyMapping key, List<KeyPart> parts, ForeignKeyLookup lookup, BooleanSupplier hasValue) {
        if (key.referencesEmbeddedAttribute() && hasValue.getAsBoolean()) {
            return "the referenced columns resolve to one embeddable of the target";
        }
        var below = parts.stream().map(KeyPart::path).filter(path -> path.startsWith(name + "."))
                .map(path -> path.substring(name.length() + 1)).toList();
        if (!parts.isEmpty()) {
            var answer = lookup.answer(owner.getJavaType(), name);
            if (below.isEmpty() ? answer == ForeignKeyLookup.Answer.TARGET_JOINED
                    : answer != ForeignKeyLookup.Answer.UNKNOWN && answer != ForeignKeyLookup.Answer.LOCAL_COLUMN) {
                return nonLocal(name);
            }
            if (!below.isEmpty() && !key.referencesPrimaryKey()) {
                return "the foreign key references attributes other than the primary key";
            }
        }
        if (association.getType() instanceof EntityType<?> target) {
            return key.referencesPrimaryKey() ? idProblem(target, target, "", below, lookup, hasValue) : null;
        }
        // A type variable can expose only its mapped superclass. Confirm a scalar leaf on the owner.
        for (String path : below) {
            if (!(association.getType() instanceof IdentifiableType<?> bound) || toOneAbove(bound, path) != null
                    || !(attribute(bound, path) instanceof SingularAttribute<?, ?> leaf) || leaf.isAssociation()) {
                return nonLocal(name + "." + path);
            }
            var answer = lookup.answer(owner.getJavaType(), name + "." + path);
            if (answer != ForeignKeyLookup.Answer.UNKNOWN && answer != ForeignKeyLookup.Answer.LOCAL_COLUMN) {
                return nonLocal(name + "." + path);
            }
        }
        return null;
    }

    /** Check the rendered paths and the associations in the id together, on the entity owning each part. */
    private static String idProblem(EntityType<?> owner, ManagedType<?> type, String prefix, List<String> paths,
            ForeignKeyLookup lookup, BooleanSupplier hasValue) {
        var ids = type.getSingularAttributes().stream().filter(a -> type != owner || a.isId()).toList();
        // Hibernate can expose a single derived id as non-aggregated even without an IdClass.
        boolean idClass = !owner.hasSingleIdAttribute() && (type != owner || ids.size() > 1
                || owner.getJavaType().isAnnotationPresent(IdClass.class));
        for (var part : ids) {
            String path = prefix + part.getName();
            String problem = null;
            if (part.getType() instanceof EmbeddableType<?> embedded) {
                problem = idProblem(owner, embedded, path + ".", paths, lookup, hasValue);
            } else if (part.isAssociation()) {
                var below = paths.stream().filter(p -> p.startsWith(path + "."))
                        .map(p -> p.substring(path.length() + 1)).toList();
                var key = lookup.mapping(owner.getJavaType(), path).orElse(null);
                if (idClass && key != null && !key.referencesPrimaryKey() && hasValue.getAsBoolean()) {
                    Class<?> keyType = type == owner ? idType(owner) : null;
                    Member member = keyType == null ? null : KeyPart.property(keyType, part.getName(),
                            part.getJavaMember() instanceof Method);
                    if (member == null || !KeyPart.type(member).isAssignableFrom(part.getType().getJavaType())) {
                        return "the id part " + path + " references another attribute than the id";
                    }
                }
                if (!below.isEmpty()) {
                    var answer = lookup.answer(owner.getJavaType(), path);
                    if (answer != ForeignKeyLookup.Answer.UNKNOWN && !ID_HELD.contains(answer)) {
                        return nonLocal(path);
                    }
                }
                if (part.getType() instanceof EntityType<?> target && (key == null || key.referencesPrimaryKey())) {
                    problem = idProblem(target, target, "", below, lookup, hasValue);
                }
            }
            if (paths.contains(path)
                    && lookup.answer(owner.getJavaType(), path) == ForeignKeyLookup.Answer.TARGET_JOINED) {
                return nonLocal(path);
            }
            if (problem != null) {
                return problem;
            }
        }
        return null;
    }

    private static String nonLocal(String path) {
        return "the provider cannot read every association on " + path + " from local key columns";
    }

    private static String rewrite(MqCode code) {
        return code == MqCode.MQ1801 ? "use a parameterized native insert that supplies every foreign key column"
                : NATIVE_UPDATE;
    }

    /**
     * What a column says of its values: {@code open} that one that is no target is given as its id, {@code onlyId} that
     * its type admits nothing else, {@code idPath} that the statement assigns that id, and {@code reference} that a
     * bulk update takes the value for an id.
     */
    private record Place(boolean open, boolean onlyId, boolean idPath, boolean reference, Nested nested) {}

    /**
     * What is certain of a value for a to-one past another one: it binds as an entity of {@code target}, and as none
     * in an insert-select, where the provider can take an id only with {@code byId}. {@code idProblem} says why the
     * target's id cannot be read. The rest is the provider's to judge (D-439).
     */
    private record Nested(Class<?> target, List<Class<?>> types, boolean select, boolean byId, String idProblem,
            MqCode code, String rewrite) {

        void check(EntityManager em, ColumnField<?, ?, ?> column, String display, Object value, MqCode clause) {
            boolean entity = mapped(types, value) != null;
            boolean binds = select ? !entity && byId : canBe(target, types, em, value);
            if (!binds) {
                throw new ModelQueryDefinitionException(code, column + ": " + (clause == MqCode.MQ1804
                        ? "doUpdate(...) assigns" : select ? "an insert-select's set(...) writes" : "an insert writes")
                        + " the to-one " + display + ", past another to-one, by "
                        + (!select ? "a value that is no " + target.getSimpleName() + ", which the provider cannot bind"
                                : entity ? "its entity, which the source select cannot hold"
                                : "an id, for which the provider reports no foreign key") + "; " + rewrite);
            }
            if (idProblem != null) {
                throw new ModelQueryDefinitionException(clause, column + ": cannot write " + display
                        + " by value because " + idProblem + "; " + InsertMetamodel.rewrite(clause));
            }
        }
    }

    /** The most specific of the mapped {@code types} that {@code value} is an instance of, or {@code null} for none. */
    private static Class<?> mapped(List<Class<?>> types, Object value) {
        Class<?> actual = null;
        for (Class<?> type : types) {
            if (type.isInstance(value) && (actual == null || actual.isAssignableFrom(type))) {
                actual = type;
            }
        }
        return actual;
    }

    /**
     * Whether {@code value} is an entity that can be of {@code target}. A proxy has the class it was asked for, which
     * can be a superclass of its row's: the provider reads which one it is (D-439).
     */
    private static boolean canBe(Class<?> target, List<Class<?>> types, EntityManager em, Object value) {
        Class<?> actual = mapped(types, value);
        if (actual == null || target.isInstance(value)) {
            return actual != null;
        }
        try {
            return actual != value.getClass() && actual.isAssignableFrom(target)
                    && em.getEntityManagerFactory().getPersistenceUnitUtil().getIdentifier(value) != null;
        } catch (IllegalArgumentException noEntity) {
            return false;
        }
    }

    /**
     * A possible route through a supplied value. Subclass members apply only on that branch. {@code direct} says that
     * the column is itself a to-one of several columns that reference other attributes than the id, and
     * {@code alternate} that the key is known to reference such an attribute.
     */
    record EntityValue(Class<?> owner, KeyPart part, Class<?> target, String display, boolean direct,
            boolean alternate, List<Class<?>> entities, Place place) {

        void check(EntityManager em, ColumnField<?, ?, ?> column, Object supplied, MqCode code,
                ForeignKeyValues values) {
            if (place.nested != null && supplied != null) {
                place.nested.check(em, column, display, supplied, code);
            }
            if (values == null && !direct) {
                return;
            }
            Object value = read(supplied);
            if (value == null || leftToProvider(value)) {
                return;
            }
            if (direct && place.onlyId && place.reference) {
                throw onlyAnId(column, code);
            }
            Class<?> entity = target.isInstance(value) ? mapped(entities, value) : null;
            if (entity == null) {
                checkNoTarget(em, column, value, code, values);
                return;
            }
            var missing = values == null ? Optional.<Set<String>>empty()
                    : values.missingKeyAttributes(owner, part.path(), value);
            if (missing.isEmpty()) {
                checkUnanswered(em, column, value, entity, code);
            } else if (!missing.get().isEmpty()) {
                String names = list(missing.get());
                throw new ModelQueryDefinitionException(code, column + ": for " + display + ", the given "
                        + entity.getSimpleName() + " holds no value for " + names + "; " + advice(code, names));
            }
        }

        private void checkNoTarget(EntityManager em, ColumnField<?, ?, ?> column, Object value, MqCode code,
                ForeignKeyValues values) {
            var references = values == null ? Optional.<Set<String>>empty()
                    : values.referencedAttributes(owner, part.path());
            if (references.isEmpty()) {
                checkUnanswered(em, column, value, null, code);
                return;
            }
            List<Class<?>> types = entityTypes(em.getMetamodel());
            if (mapped(types, value) != null) {
                if (place.idPath || !canBe(target, types, em, value)) { // no entity binds as an id
                    throw new ModelQueryDefinitionException(code, column + ": the supplied entity is not one that "
                            + display + " can reference; " + rewrite(code));
                }
            } else if (alternate) {
                throw notEntity(column, code, list(references.get()) + ", which this foreign key references");
            }
        }

        /** No answer is no reason to refuse. Only a direct value for several columns keeps the check by its state. */
        private void checkUnanswered(EntityManager em, ColumnField<?, ?, ?> column, Object value, Class<?> entity,
                MqCode code) {
            if (!direct) {
                return;
            }
            if (place.reference) {
                throw onlyAnId(column, code);
            }
            if (entity == null) {
                throw notEntity(column, code, "the other attributes this foreign key references");
            }
            if (!managed(em, value) || !(entity == value.getClass()
                    ? em.getEntityManagerFactory().getPersistenceUnitUtil().isLoaded(value)
                    : ForeignKeyValues.propertyAccess(em.getMetamodel().entity(entity), new HashSet<>()))) {
                throw new ModelQueryDefinitionException(code, column + ": this foreign key reads several "
                        + "attributes and the supplied instance may bind missing values; " + rewrite(code));
            }
        }

        private static ModelQueryDefinitionException onlyAnId(ColumnField<?, ?, ?> column, MqCode code) {
            return new ModelQueryDefinitionException(code, column + ": an id does not supply the other attributes "
                    + "this foreign key references; " + rewrite(code));
        }

        private static ModelQueryDefinitionException notEntity(ColumnField<?, ?, ?> column, MqCode code,
                String attributes) {
            return new ModelQueryDefinitionException(code, column + ": the supplied value is not an entity and cannot "
                    + "supply " + attributes + "; " + rewrite(code));
        }

        /** An open column admits an id too, refused only where the key needs what no id supplies. */
        private boolean leftToProvider(Object value) {
            return place.nested != null ? !target.isInstance(value) : place.open && !direct
                    && part.members().isEmpty() && (!target.isInstance(value) || mapped(entities, value) == null);
        }

        private static boolean managed(EntityManager em, Object value) {
            try {
                return em.contains(value);
            } catch (IllegalArgumentException unmapped) {
                return false;
            }
        }

        private Object read(Object value) {
            for (Member member : part.members()) {
                if (!member.getDeclaringClass().isInstance(value)) {
                    return null;
                }
                value = KeyPart.read(member, value);
            }
            return value;
        }

        /** An insert and a conflict action cannot take the entity itself where they assign its id. */
        private String advice(MqCode code, String names) {
            return place.idPath && code != MqCode.MQ1004 && part.members().isEmpty()
                    ? "pass the target's id instead" + (place.open ? "" : ", through a column of the id's type")
                    : "pass an instance loaded by find or set " + names + " on the instance you pass";
        }
    }

    private static String list(Set<String> names) {
        return String.join(", ", new TreeSet<>(names));
    }

    /** Collect mapped entity classes once per definition and factory so row checks do not copy the set. */
    static List<Class<?>> entityTypes(Metamodel model) {
        return model.getEntities().stream().<Class<?>>map(EntityType::getJavaType).toList();
    }

    static List<EntityValue> entities(Metamodel model, EntityType<?> entity, ColumnField<?, ?, ?> column,
            MqCode code, ForeignKeyLookup lookup, List<Class<?>> types, boolean select) {
        String name = column.name();
        Named named = code == MqCode.MQ1004 && attribute(entity, name) == null ? null
                : written(model, entity, column, false);
        if (named == null || !(named.attribute() instanceof SingularAttribute<?, ?> assigned)) {
            return List.of();
        }
        var parts = new ArrayList<EntityValue>();
        String root = entity.getJavaType().getSimpleName() + ".";
        boolean direct = assigned.isAssociation() && lookup.mapping(entity.getJavaType(), name)
                .filter(key -> key.columnCount() > 1 && !key.referencesPrimaryKey()).isPresent();
        if (named.toOne() != null && assigned.isAssociation() && code != MqCode.MQ1004) {
            // No id is appended to the path, so only the entity binds (D-439).
            var place = new Place(false, false, false, false,
                    nested(model, entity, name, named, code, lookup, types, select));
            collect(model, entity, assigned, name, root, List.of(), parts, direct, types, place, lookup);
            return parts;
        }
        Class<?> declared = column.attributeType();
        // A type of both the target and its id says nothing of the value: walk both, each value chooses (R-WRT-55).
        boolean open = open(column, assigned);
        boolean byId = assigned.isAssociation() && assigned.getType() instanceof IdentifiableType<?>
                && (open || !holdsEntity(column, assigned));
        boolean reference = code == MqCode.MQ1004 && assigned.isAssociation()
                && assigned.getType() instanceof EntityType<?> target && !ModelUpdate.byEntity(column, target);
        // Nothing reports the type of a derived id, so nothing rejects its entity in a column of an id either.
        boolean untyped = !direct && (byId || reference) && idType((IdentifiableType<?>) assigned.getType()) == null;
        var place = new Place(open || untyped, byId && !open, idPath(entity, column), reference, null);
        if (!byId || open || untyped) {
            collect(model, entity, assigned, name, root, List.of(), parts, direct, types, place, lookup);
        }
        if (byId) {
            var target = (IdentifiableType<?>) assigned.getType();
            var id = target.hasSingleIdAttribute() ? singleId(target) : null;
            if (id != null && (id.getType() instanceof EmbeddableType<?> key
                    ? key.getJavaType().isAssignableFrom(declared)
                            || !direct && declared.isAssignableFrom(key.getJavaType())
                    : id.isAssociation() && (place.open || holdsEntity(column, id)))) {
                collect(model, entity, id, name + "." + id.getName(), root, List.of(), parts, false, types, place,
                        lookup);
            } else if (direct && !open) {
                collect(model, entity, assigned, name, root, List.of(), parts, true, types, place, lookup);
            }
        }
        return List.copyOf(parts);
    }

    private static Nested nested(Metamodel model, EntityType<?> entity, String name, Named named, MqCode code,
            ForeignKeyLookup lookup, List<Class<?>> types, boolean select) {
        Class<?> root = entity.getJavaType();
        Type<?> type = type(model, named.owner(), named.attribute());
        Class<?> target = target(model, named.owner(), named.attribute());
        List<String> ids = type instanceof IdentifiableType<?> keyed ? keyed.getSingularAttributes().stream()
                .filter(SingularAttribute::isId).flatMap(id -> columnPaths(keyed, id.getName()).stream())
                .map(id -> name + "." + id).sorted().toList() : List.of();
        var use = code == MqCode.MQ1804 ? ForeignKeyLookup.WriteUse.CONFLICT_SET : ForeignKeyLookup.WriteUse.INSERT;
        // Names the id instead only where the provider says that it writes the whole key.
        String byPath = ids.isEmpty() || ids.stream().anyMatch(path -> lookup.destination(root, path, use)
                != ForeignKeyLookup.Destination.FOREIGN_KEY) ? null : "write " + ids.stream()
                        .map(id -> root.getSimpleName() + "." + id).collect(Collectors.joining(", "));
        String rewrite = select ? byPath == null ? rewrite(code) : byPath
                : "declare the column as " + target.getSimpleName() + " and pass the entity"
                        + (byPath == null ? "" : ", or " + byPath);
        var answer = lookup.answer(root, name);
        boolean byId = attribute(entity, name) == null || answer == ForeignKeyLookup.Answer.UNKNOWN
                || lookup.mapping(root, name).isPresent();
        String idProblem = type instanceof EntityType<?> keyed && lookup.mapping(named.holder().getJavaType(),
                name.substring(named.toOne().length() + 1)).filter(ForeignKeyMapping::referencesPrimaryKey).isPresent()
                ? idProblem(keyed, keyed, "", List.of(), lookup, () -> true) : null;
        return new Nested(target, types, select, byId, idProblem,
                code == MqCode.MQ1804 && answer.joins() ? MqCode.MQ1002 : code, rewrite);
    }

    /** Whether the declared type of {@code column} admits both the target of {@code toOne} and its id. */
    private static boolean open(ColumnField<?, ?, ?> column, SingularAttribute<?, ?> toOne) {
        Class<?> declared = column.attributeType();
        return declared == Object.class || toOne.isAssociation()
                && toOne.getType() instanceof IdentifiableType<?> target
                && declared.isAssignableFrom(target.getJavaType()) && admitsId(declared, target);
    }

    private static boolean admitsId(Class<?> declared, IdentifiableType<?> target) {
        Class<?> reported = idType(target);
        Class<?> given = givenIdType(target);
        if (reported != null && declared.isAssignableFrom(reported)
                || given != null && declared.isAssignableFrom(given)) {
            return true;
        }
        // The metamodel can report no type for a derived id, which is given as the parent or the parent's own id.
        var ids = target.getSingularAttributes().stream().filter(SingularAttribute::isId).toList();
        return ids.size() == 1 && ids.get(0).getType() instanceof IdentifiableType<?> parent
                && (declared.isAssignableFrom(parent.getJavaType()) || admitsId(declared, parent));
    }

    /** Whether an insert or a conflict action assigns the id of the to-one {@code column}, which is no entity. */
    private static boolean idPath(EntityType<?> entity, ColumnField<?, ?, ?> column) {
        SingularAttribute<?, ?> toOne = toOne(entity, column.name());
        return toOne != null && !toOneIdPath(entity, column).equals(column.name())
                && !singleId((IdentifiableType<?>) toOne.getType()).isAssociation();
    }

    private static boolean association(SingularAttribute<?, ?> attribute) {
        // A discriminated association may have neither an entity type nor a JPA association kind.
        return attribute.isAssociation() || attribute.getPersistentAttributeType() == null;
    }

    private static void collect(Metamodel model, EntityType<?> owner, SingularAttribute<?, ?> attribute,
            String path, String root, List<Member> members, List<EntityValue> parts, boolean direct,
            List<Class<?>> types, Place place, ForeignKeyLookup lookup) {
        if (association(attribute)) {
            Class<?> target = place.nested != null ? place.nested.target : attribute.getJavaType();
            List<Class<?>> matching = types.stream()
                    .filter(type -> target.isAssignableFrom(type) || type.isAssignableFrom(target)).toList();
            boolean alternate = lookup.mapping(owner.getJavaType(), path).filter(key -> !key.referencesPrimaryKey())
                    .isPresent();
            parts.add(new EntityValue(owner.getJavaType(), new KeyPart(path, members), target,
                    root + path, direct, alternate, matching, place));
        } else if (attribute.getType() instanceof EmbeddableType<?> embedded) {
            for (var type : model.getEmbeddables()) {
                if (!embedded.getJavaType().isAssignableFrom(type.getJavaType())) {
                    continue;
                }
                for (var child : byName(type.getSingularAttributes())) {
                    if (association(child) || child.getType() instanceof EmbeddableType<?>) {
                        Member member = KeyPart.embedded(type.getJavaType(), child);
                        if (member == null) {
                            throw new ModelQueryDefinitionException(MqCode.MQ1002, "Cannot read " + root + path
                                    + "." + child.getName() + "; map a readable field or getter");
                        }
                        collect(model, owner, child, path + "." + child.getName(), root, KeyPart.then(members, member),
                                parts, false, types, place, lookup);
                    }
                }
            }
        }
    }

    /**
     * Adds the parts of a key of {@code toOne}'s target, which {@code members} lead to; false when a property of the
     * {@code @IdClass} cannot be read, or holds an entity rather than its id.
     */
    private static boolean addKeyParts(String path, SingularAttribute<?, ?> toOne, List<Member> members,
            List<KeyPart> parts) {
        var target = (IdentifiableType<?>) toOne.getType();
        if (target.hasSingleIdAttribute()) {
            addValueParts(path, singleId(target), members, parts);
            return true;
        }
        Class<?> key = idType(target);
        for (SingularAttribute<?, ?> id : byName(target.getSingularAttributes())) {
            if (!id.isId()) {
                continue;
            }
            // The metamodel has no attributes of an @IdClass, which is read by the access type of the entity's own ids
            Member member = key == null ? null : KeyPart.property(key, id.getName(),
                    id.getJavaMember() instanceof Method);
            if (member == null) {
                return false;
            }
            if (!id.isAssociation()) {
                addValueParts(path, id, KeyPart.then(members, member), parts);
            } else if (KeyPart.type(member).isAssignableFrom(id.getType().getJavaType())
                    || !addKeyParts(path + "." + id.getName(), id, KeyPart.then(members, member), parts)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Adds {@code attribute}, below {@code owner}: each attribute of an embeddable, at any depth, or the embeddable
     * itself when it holds an association or a property that cannot be read.
     */
    private static void addValueParts(String owner, SingularAttribute<?, ?> attribute, List<Member> members,
            List<KeyPart> parts) {
        String path = owner + "." + attribute.getName();
        if (attribute.getType() instanceof EmbeddableType<?> embeddable && readable(embeddable)) {
            for (SingularAttribute<?, ?> part : byName(embeddable.getSingularAttributes())) {
                addValueParts(path, part, KeyPart.then(members, KeyPart.embedded(embeddable.getJavaType(), part)),
                        parts);
            }
        } else {
            parts.add(new KeyPart(path, members));
        }
    }

    /** Whether each attribute of {@code embeddable}, at any depth, is a value one of its properties holds. */
    private static boolean readable(EmbeddableType<?> embeddable) {
        return !embeddable.getAttributes().isEmpty() && embeddable.getAttributes().stream().allMatch(part ->
                part instanceof SingularAttribute<?, ?> singular && !singular.isAssociation()
                        && KeyPart.embedded(embeddable.getJavaType(), part) != null
                        && !(singular.getType() instanceof EmbeddableType<?> nested && !readable(nested)));
    }

    private static List<SingularAttribute<?, ?>> byName(Set<? extends SingularAttribute<?, ?>> attributes) {
        return attributes.stream().<SingularAttribute<?, ?>>map(attribute -> attribute)
                .sorted(Comparator.comparing(Attribute::getName)).toList();
    }

    /**
     * The declared type a value of {@code part}, a part of {@code column}'s, binds as: {@link #bindingType}, or for a
     * to-one whose target's id is a type variable the type the provider reports for it, which it checks a value by.
     */
    static Class<?> partType(EntityType<?> entity, ColumnField<?, ?, ?> column, KeyPart part) {
        if (part.members().isEmpty() && !part.path().equals(column.name())) {
            Class<?> reported = ColumnField.boxed(attribute(entity, part.path()).getJavaType());
            if (reported != column.attributeType() && reported.isAssignableFrom(column.attributeType())) {
                return reported;
            }
        }
        return part.members().isEmpty() ? bindingType(entity, column.name(), column.attributeType())
                : bindingType(entity, part.path(), ColumnField.boxed(attribute(entity, part.path()).getJavaType()));
    }

    /** Whether {@code name} ends with a to-one, past another one too. */
    static boolean isToOne(EntityType<?> entity, String name) {
        Attribute<?, ?> named = attribute(entity, name);
        return named != null && named.isAssociation();
    }

    /** The to-one {@code name} names, itself or through embeddables, or {@code null} for any other attribute. */
    static SingularAttribute<?, ?> toOne(EntityType<?> entity, String name) {
        return toOneAbove(entity, name) == null && attribute(entity, name) instanceof SingularAttribute<?, ?> toOne
                && toOne.isAssociation() && toOne.getType() instanceof IdentifiableType<?> ? toOne : null;
    }

    /**
     * The boxed id type of {@code target}; for an {@code @IdClass} that the metamodel does not report, as Hibernate 6
     * does not, the class its annotation names. {@code null} when neither tells.
     */
    static Class<?> idType(IdentifiableType<?> target) {
        if (target.getIdType() != null) {
            return ColumnField.boxed(target.getIdType().getJavaType());
        }
        for (Class<?> type = target.getJavaType(); type != null; type = type.getSuperclass()) {
            IdClass declared = type.getDeclaredAnnotation(IdClass.class);
            if (declared != null) {
                return declared.value();
            }
        }
        return null;
    }

    /**
     * Whether {@code type} is the type of {@code target}'s single id where the metamodel reports only what its type
     * variable is bound by, as for {@code Tag extends Base<Long>} and {@code @Id ID id} of
     * {@code Base<ID extends Serializable>}. One that the class declarations do not settle takes any type the bound
     * does.
     */
    static boolean narrowsId(Class<?> type, IdentifiableType<?> target) {
        Class<?> reported = idType(target);
        Class<?> given = givenIdType(target);
        return reported != null && reported.isAssignableFrom(type) && (given == null || given.isAssignableFrom(type));
    }

    /**
     * The boxed type that {@code target}'s class gives its single id, a type variable of a mapped superclass included;
     * {@code null} for a composite one of several attributes, or where the declarations do not tell.
     */
    private static Class<?> givenIdType(IdentifiableType<?> target) {
        if (!target.hasSingleIdAttribute()) {
            return null;
        }
        Class<?> given = given(target, singleId(target));
        return given == null ? null : ColumnField.boxed(given);
    }

    /**
     * The class that the declarations of {@code managed} and its superclasses give {@code attribute}, one of its own or
     * inherited: what they settle its type variable by, or {@code null} where they do not.
     */
    private static Class<?> given(ManagedType<?> managed, Attribute<?, ?> attribute) {
        java.lang.reflect.Type type = genericType(attribute.getJavaMember());
        var given = new HashMap<java.lang.reflect.Type, java.lang.reflect.Type>();
        for (Class<?> owner = managed.getJavaType(); owner != null; owner = owner.getSuperclass()) {
            if (owner.getGenericSuperclass() instanceof ParameterizedType superclass) {
                TypeVariable<?>[] variables = owner.getSuperclass().getTypeParameters();
                for (int v = 0; v < variables.length; v++) {
                    given.put(variables[v], superclass.getActualTypeArguments()[v]);
                }
            }
        }
        while (type instanceof TypeVariable<?>) {
            type = given.get(type);
        }
        return type instanceof Class<?> found ? found
                : type instanceof ParameterizedType generic ? (Class<?>) generic.getRawType() : null;
    }

    /** The declared type of the field or getter {@code member}, or {@code null} for no such member. */
    private static java.lang.reflect.Type genericType(Member member) {
        return member instanceof Field field ? field.getGenericType()
                : member instanceof Method getter ? getter.getGenericReturnType() : null;
    }

    /**
     * Checks that {@code column}, which a write assigns or an insert keys its conflict by, names an attribute of
     * {@code entity}, not one that only a subclass declares, and goes through no collection: its rows are another
     * table's. The provider would write the root's own column of the same name. A path below an embeddable that a type
     * variable declares is left to the provider, since the metamodel reports the variable's bound.
     * {@link #checkBelowVariables} checks a conflict update. The provider resolves the destination
     * of each rendered path independently of this metamodel walk (D-439).
     *
     * @throws ModelQueryDefinitionException {@code MQ1002} otherwise (D-422, D-423)
     */
    static void checkWritePath(EntityType<?> entity, ColumnField<?, ?, ?> column) {
        String name = column.name();
        String root = entity.getJavaType().getSimpleName();
        boolean known = true;
        for (int dot = name.indexOf('.'); dot > 0; dot = name.indexOf('.', dot + 1)) {
            Attribute<?, ?> crossed = attribute(entity, name.substring(0, dot));
            known &= crossed == null || !(genericType(crossed.getJavaMember()) instanceof TypeVariable<?>);
            if (crossed instanceof PluralAttribute) {
                throw throughCollection(column, root, name.substring(0, dot));
            }
        }
        if (known && attribute(entity, name) == null) {
            throw noAttribute(column, root);
        }
    }

    private static ModelQueryDefinitionException throughCollection(ColumnField<?, ?, ?> column, String root,
            String collection) {
        return new ModelQueryDefinitionException(MqCode.MQ1002, column + ": a write through the collection " + root
                + "." + collection + ", whose rows are another table's; it writes only " + root + "'s own columns");
    }

    private static ModelQueryDefinitionException noAttribute(ColumnField<?, ?, ?> column, String root) {
        return new ModelQueryDefinitionException(MqCode.MQ1002, column + ": a write to " + root + "." + column.name()
                + ", which is no attribute of " + root + "; it writes only " + root + "'s own columns");
    }

    /**
     * Checks the columns that {@code update} assigns below an embeddable or a to-one that a type variable declares,
     * which {@link #checkWritePath} leaves to the provider. Class declarations settle the type of the embeddable
     * or target entity. Rendering sees only the root's metamodel attributes and assigns a to-one below such an
     * embeddable as its entity, so assigning it by its target's id is refused. {@link #checkDestination} checks
     * where the provider writes each rendered path through a to-one.
     *
     * @throws ModelQueryDefinitionException {@code MQ1002} for a path of no attribute, through a collection
     *     or below an embeddable that they do not settle; {@code MQ1804} for a
     *     to-one that is the inverse side, or that a value other than its entity or {@code null} is assigned to, and
     *     for one that {@code setFromRow} cannot assign whole (R-WRT-34, D-423)
     */
    static void checkBelowVariables(Metamodel metamodel, EntityType<?> entity, ConflictUpdate.Action<?, ?> update) {
        for (ColumnField<?, ?, ?> column : update.fromRow()) {
            checkVariableToOne(metamodel, entity, column, written(metamodel, entity, column, true), true,
                    !update.where().isEmpty());
        }
        for (Assignment<?, ?> assignment : update.assignments()) {
            Named named = written(metamodel, entity, assignment.column(), true);
            if (!(assignment instanceof Assignment.Null<?, ?>)) {
                checkVariableToOne(metamodel, entity, assignment.column(), named, false, false);
            }
        }
    }

    /**
     * What a path names once the class declarations settle its type variables, of which the metamodel has the bound:
     * {@code attribute} of {@code owner}, the collection at {@code end} that it goes through, or {@code null} for none.
     * {@code toOnes} are the to-ones it goes through, {@code holder} the target of the last one, or the root, and
     * {@code unsettled} the last attribute on it whose type nothing tells.
     */
    private record Named(ManagedType<?> owner, Attribute<?, ?> attribute, String end, List<String> toOnes,
            ManagedType<?> holder, String unsettled) {

        String toOne() {
            return toOnes.isEmpty() ? null : toOnes.get(toOnes.size() - 1);
        }
    }

    private static Named named(Metamodel metamodel, EntityType<?> entity, String path) {
        ManagedType<?> owner = entity;
        ManagedType<?> holder = entity;
        var toOnes = new ArrayList<String>();
        String unsettled = null;
        for (int start = 0;;) {
            int dot = path.indexOf('.', start);
            String end = dot < 0 ? path : path.substring(0, dot);
            Attribute<?, ?> found = owner == null ? null : attribute(owner, end.substring(start));
            if (dot < 0 || found == null || found instanceof PluralAttribute) {
                return new Named(owner, found, end, toOnes, holder, unsettled);
            }
            if (settled(metamodel, owner, found) == null) {
                unsettled = end;
            }
            owner = type(metamodel, owner, found) instanceof ManagedType<?> next ? next : null;
            if (found.isAssociation()) {
                toOnes.add(end);
                holder = owner;
                unsettled = owner == null ? end : unsettled;
            }
            start = dot + 1;
        }
    }

    /**
     * The attribute of {@code entity} that {@code column} writes, or {@code null} where nothing tells and the provider
     * decides, and on {@code conflict} for one the metamodel reports, which has its own checks (D-439).
     *
     * @throws ModelQueryDefinitionException {@code MQ1002} for one through a collection, and on {@code conflict} for
     *     no attribute and as {@link #checkBelowVariables} states for a path and an inverse side
     */
    private static Named written(Metamodel metamodel, EntityType<?> entity, ColumnField<?, ?, ?> column,
            boolean conflict) {
        if (conflict && attribute(entity, column.name()) != null) {
            return null;
        }
        String root = entity.getJavaType().getSimpleName();
        Named named = named(metamodel, entity, column.name());
        if (named.attribute() != null && !named.end().equals(column.name())) {
            throw throughCollection(column, root, named.end());
        }
        if (!conflict) {
            // The provider rejects a path of no attribute, and knows the target where XML overrides an annotation.
            return named.attribute() == null ? null : named;
        }
        if (named.attribute() == null && named.unsettled() == null) {
            throw noAttribute(column, root);
        }
        if (named.attribute() == null && !named.unsettled().equals(named.toOne())) {
            throw new ModelQueryDefinitionException(MqCode.MQ1002, column + ": doUpdate(...) assigns " + root + "."
                    + column.name() + ", below " + root + "." + named.unsettled() + ", whose type is the type variable "
                    + genericType(named(metamodel, entity, named.unsettled()).attribute().getJavaMember())
                    + ", which no superclass declaration settles, so the engine cannot tell which column that is");
        }
        refuseInverseSide(entity, column, named.attribute());
        return named.attribute() == null ? null : named;
    }

    /** What {@link #settled} tells of {@code attribute} of {@code owner}, or else what the metamodel reports. */
    private static Type<?> type(Metamodel metamodel, ManagedType<?> owner, Attribute<?, ?> attribute) {
        Type<?> settled = settled(metamodel, owner, attribute);
        return settled == null ? valueType(attribute) : settled;
    }

    /**
     * The type of {@code attribute} of {@code owner}, or of its target. For one that a type variable declares the
     * metamodel reports the variable's bound, so it is the entity or embeddable that the declarations name, and
     * {@code null} where they name none, or for a to-one mapped in XML, where only the provider knows the target
     * (D-439).
     */
    private static Type<?> settled(Metamodel metamodel, ManagedType<?> owner, Attribute<?, ?> attribute) {
        if (!(genericType(attribute.getJavaMember()) instanceof TypeVariable<?>)
                || attribute.getPersistentAttributeType() == Attribute.PersistentAttributeType.BASIC) {
            return valueType(attribute);
        }
        Class<?> declared = attribute.isAssociation() && targetEntity(attribute) == null ? null
                : declared(owner, attribute);
        try {
            Type<?> type = declared == null ? null : metamodel.managedType(declared);
            return type instanceof EntityType<?> || type instanceof EmbeddableType<?> ? type : null;
        } catch (IllegalArgumentException unmapped) {
            return null;
        }
    }

    /** The {@code targetEntity} of {@code attribute}, or else what the class declarations give its type variable. */
    private static Class<?> declared(ManagedType<?> owner, Attribute<?, ?> attribute) {
        Class<?> target = targetEntity(attribute);
        return target == null || target == void.class ? given(owner, attribute) : target;
    }

    /** {@code void} for an annotated to-one that names none, {@code null} for one without the annotation. */
    private static Class<?> targetEntity(Attribute<?, ?> attribute) {
        var member = (AnnotatedElement) attribute.getJavaMember();
        var one = member.getAnnotation(OneToOne.class);
        var many = member.getAnnotation(ManyToOne.class);
        return one != null ? one.targetEntity() : many != null ? many.targetEntity() : null;
    }

    /** The class that an entity {@code toOne} of {@code owner} references is of, as far as anything tells. */
    private static Class<?> target(Metamodel metamodel, ManagedType<?> owner, Attribute<?, ?> toOne) {
        Class<?> declared = settled(metamodel, owner, toOne) == null ? declared(owner, toOne) : null;
        return declared == null ? type(metamodel, owner, toOne).getJavaType() : declared;
    }

    /**
     * Checks {@code named}, which {@code column} assigns, where it is a to-one of the embeddable: {@code fromRow} is
     * whether {@code setFromRow} assigns it, and {@code conditional} whether it does under a {@code where}
     * ({@link #checkConflictCopy}). What the provider does with an expression is asked later
     * ({@link #checkCopyWidth}).
     */
    private static void checkVariableToOne(Metamodel metamodel, EntityType<?> entity, ColumnField<?, ?, ?> column,
            Named named, boolean fromRow, boolean conditional) {
        // Past another to-one the provider assigns an id or an expression to the outer key's column (D-439).
        if (named == null || named.toOne() != null || !(named.attribute() instanceof SingularAttribute<?, ?> toOne)
                || !toOne.isAssociation()) {
            return;
        }
        Class<?> target = target(metamodel, named.owner(), toOne);
        String path = entity.getJavaType().getSimpleName() + "." + column.name();
        if (!holdsEntity(column, target)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, column + ": doUpdate(...) assigns the to-one "
                    + path + " by another type than its entity, below an embeddable whose type is a type variable, "
                    + "where the provider takes only its entity; declare the column as " + target.getSimpleName());
        }
        if (conditional || fromRow && severalColumns(named.owner(), toOne.getName())) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, column + ": doUpdate(...) assigns the to-one "
                    + path + " with setFromRow(...), below an embeddable whose type is a type variable, where the "
                    + "engine cannot assign it by its target's id" + (conditional ? " under a where(...)" : ", though "
                    + "its foreign key has several columns") + "; " + NATIVE_UPDATE);
        }
    }

    /**
     * Checks that {@code column}, which an insert or a conflict update writes, has its target's id type when it is a
     * to-one written by id. One that holds the target itself, or whose type a value of the id type is one of, passes.
     *
     * @throws ModelQueryDefinitionException {@code MQ1001} otherwise (INV-3, R-WRT-14)
     */
    static void checkToOneType(EntityType<?> entity, ColumnField<?, ?, ?> column) {
        SingularAttribute<?, ?> toOne = toOne(entity, column.name());
        if (toOne == null || holdsEntity(column, toOne)) {
            return;
        }
        var target = (IdentifiableType<?>) toOne.getType();
        Class<?> idType = idType(target);
        if (idType != null && !column.attributeType().isAssignableFrom(idType)
                && !ColumnField.reads(column.attributeType(), idType) && !narrowsId(column.attributeType(), target)) {
            throw notTheId(entity, column, target);
        }
    }

    /**
     * Refuses a value written to {@code column}, a to-one by an embedded id, where the metamodel reports no attributes
     * of the id, as Hibernate does not for a type variable of a mapped superclass: an insert writes a key by them.
     *
     * @throws ModelQueryDefinitionException {@code MQ1001} for such a to-one (R-WRT-30, D-422)
     */
    static void checkKeyAttributes(EntityType<?> entity, ColumnField<?, ?, ?> column) {
        SingularAttribute<?, ?> toOne = toOne(entity, column.name());
        if (toOne != null && !holdsEntity(column, toOne) && toOne.getType() instanceof IdentifiableType<?> target
                && target.hasSingleIdAttribute() && singleId(target).getType() instanceof EmbeddableType<?> id
                && id.getAttributes().isEmpty()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1001, column + ": an insert writes the to-one "
                    + entity.getJavaType().getSimpleName() + "." + column.name() + " by each attribute of its id, and "
                    + "the provider reports the id of " + target.getJavaType().getSimpleName() + " as "
                    + id.getJavaType().getSimpleName() + ", with none; declare the @EmbeddedId in the entity, or write "
                    + "it with an update or persist(...)");
        }
    }

    /** {@code MQ1001} for {@code column}, a to-one of {@code entity} to {@code target}, whose id is of another type. */
    static ModelQueryDefinitionException notTheId(EntityType<?> entity, ColumnField<?, ?, ?> column,
            IdentifiableType<?> target) {
        Class<?> given = givenIdType(target);
        Class<?> idType = given != null ? given : idType(target);
        return new ModelQueryDefinitionException(MqCode.MQ1001, column + ": writes the to-one "
                + entity.getJavaType().getSimpleName() + "." + column.name() + " by id, whose type is "
                + idType.getSimpleName() + ", not " + column.attributeType().getSimpleName()
                + (column.attributeType() == target.getJavaType() && !column.name().contains(".")
                        && joinColumns(attribute(entity, column.name())).size() > 1
                        ? "; for a key referencing other attributes, " + NATIVE_UPDATE : ""));
    }

    /**
     * Refuses an insert's expression for {@code column} where it is a to-one whose foreign key has several columns: an
     * expression is one value. A {@code bulk} update asks the provider later ({@link #checkCopyWidth}). Refuses one
     * too whose target's id the provider knows only by a type variable's bound, which it assigns no expression of the
     * id's own type to.
     *
     * @throws ModelQueryDefinitionException {@code MQ1609} for the first, {@code MQ1001} for the second (R-WRT-14,
     *     D-422)
     */
    static void checkExpressionColumn(EntityType<?> entity, ColumnField<?, ?, ?> column, boolean bulk) {
        if (!bulk && severalColumns(entity, column.name())) {
            throw new ModelQueryDefinitionException(MqCode.MQ1609, column + ": setExpression(...) on the to-one "
                    + entity.getJavaType().getSimpleName() + "." + column.name() + ", whose foreign key has several "
                    + "columns; an expression is one value, so write it with set(column, id)");
        }
        SingularAttribute<?, ?> toOne = toOne(entity, column.name());
        Class<?> reported = toOne == null || holdsEntity(column, toOne) ? null
                : idType((IdentifiableType<?>) toOne.getType());
        if (reported != null && reported != column.attributeType()
                && reported.isAssignableFrom(column.attributeType())) {
            throw new ModelQueryDefinitionException(MqCode.MQ1001, column + ": setExpression(...) on the to-one "
                    + entity.getJavaType().getSimpleName() + "." + column.name() + ", whose id the provider reports as "
                    + reported.getSimpleName() + ", not " + column.attributeType().getSimpleName()
                    + "; write it with set(column, id)");
        }
    }

    /**
     * Checks that an insert-select's {@code set(...)} of {@code column} is no to-one by its entity: the provider's
     * select reads the constant as one value, and an entity is none.
     *
     * @throws ModelQueryDefinitionException {@code MQ1801} for one (R-WRT-27, D-422)
     */
    static void checkSelectedConstant(EntityType<?> entity, ColumnField<?, ?, ?> column) {
        SingularAttribute<?, ?> toOne = toOne(entity, column.name());
        if (toOne != null && holdsEntity(column, toOne)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1801, column + ": an insert-select's set(...) writes the "
                    + "to-one " + entity.getJavaType().getSimpleName() + "." + column.name() + " by its entity, which "
                    + "is no value the source select can hold; set it by its target's id");
        }
    }

    /**
     * Checks that a to-one {@code column} an insert writes has its value in the root's foreign key: the target's id,
     * where it is written by id, or an attribute of the entity, where the column holds that.
     *
     * @throws ModelQueryDefinitionException {@code MQ1801} for one that {@code lookup} reports it does not, as with a
     *     {@code referencedColumnName} of another attribute, {@code @NotFound} or a target the provider always joins,
     *     the last two by entity too ({@link #joinsTarget}, R-WRT-30, D-422)
     */
    static void checkInsertColumn(EntityType<?> entity, ColumnField<?, ?, ?> column, ForeignKeyLookup lookup) {
        checkInsertColumn(entity, column, lookup, () -> true);
    }

    static void checkInsertColumn(EntityType<?> entity, ColumnField<?, ?, ?> column, ForeignKeyLookup lookup,
            BooleanSupplier hasValue) {
        String name = column.name();
        SingularAttribute<?, ?> toOne = toOne(entity, name);
        boolean byEntity = toOne != null && holdsEntity(column, toOne);
        if (toOne == null || !idJoins(entity, name, lookup)) {
            return;
        }
        boolean joined = joinsTarget(entity, name, lookup);
        // A join inside a derived id does not prevent binding the association itself.
        if (!joined && (byEntity && (name.indexOf('.') < 0
                || lookup.answer(entity.getJavaType(), name) == ForeignKeyLookup.Answer.LOCAL_COLUMN
                && lookup.mapping(entity.getJavaType(), name)
                        .filter(ForeignKeyMapping::referencesPrimaryKey).isPresent())
                || !byEntity && !hasValue.getAsBoolean() && localDerivedId(entity, name, toOne, lookup))) {
            return;
        }
        List<String> referenced = referenced(entity, name, lookup);
        // By its entity a foreign key of several columns is bound by each, which no path of the target names
        if (!byEntity || joined || referenced.isEmpty() && !severalColumns(entity, name)) {
            throw idNotHeld(MqCode.MQ1801, "an insert writes", entity, column, !byEntity, referenced, lookup, hasValue);
        }
    }

    /** NULL needs no read through the derived id's association, even when that read joins for @NotFound. */
    private static boolean localDerivedId(EntityType<?> entity, String name, SingularAttribute<?, ?> association,
            ForeignKeyLookup lookup) {
        if (lookup.answer(entity.getJavaType(), name) != ForeignKeyLookup.Answer.LOCAL_COLUMN
                || !(association.getType() instanceof EntityType<?> target)) {
            return false;
        }
        var ids = target.getSingularAttributes().stream().filter(SingularAttribute::isId).toList();
        return ids.size() == 1 && ids.get(0).isAssociation() && annotated(ids.get(0), Set.of(NOT_FOUND))
                && lookup.mapping(target.getJavaType(), ids.get(0).getName())
                        .filter(ForeignKeyMapping::referencesPrimaryKey).isPresent();
    }

    /**
     * Checks for row loss and conflicting references when copying a to-one by entity. The database copies
     * the stored key even where it identifies a different target on the other side. A
     * mapping of an embeddable is checked for each to-one below it; the provider reads those with no join. So is one
     * between an {@code @EmbeddedId} and a to-one by that id.
     *
     * @throws ModelQueryDefinitionException {@code MQ1801} for a source whose target the provider joins to read it,
     *     which would drop each row whose key is {@code null} or of no target ({@link #joinsTarget}), and for
     *     incompatible keys ({@link #sameReference}, {@link #sameMapping}, R-WRT-27, D-438)
     */
    static void checkCopiedForeignKey(EntityType<?> entity, EntityType<?> source, InsertDraft.Mapped mapping,
            ForeignKeyLookup lookup) {
        String name = mapping.target().name();
        // The source column may lie past joins: its to-one is an attribute of the last entity before it, itself or
        // through embeddables, which may be the elements of a collection
        EntityType<?> owner = source;
        String path = mapping.source().path();
        for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
            Attribute<?, ?> crossed = attribute(owner, path.substring(0, dot));
            if (crossed != null && valueType(crossed) instanceof EntityType<?> next) {
                owner = next;
                path = path.substring(dot + 1);
                dot = -1;
            }
        }
        if (!(attribute(owner, path) instanceof SingularAttribute<?, ?> copied)) {
            return;
        }
        Held to = held(entity, name, mapping.target());
        Held from = held(owner, path, mapping.source());
        if (to != null && from != null) {
            for (String below : toOnesBelow("", to.type())) {
                String toOne = to.path() + below;
                String other = from.path() + below;
                if (!sameReference(to.entity(), toOne, from.entity(), other, lookup)
                        && !sameMapping(to.entity(), toOne, from.entity(), other, lookup)) {
                    throw notSameReference(mapping, to.entity(), toOne, from.entity(), other, lookup);
                }
            }
            return;
        }
        SingularAttribute<?, ?> written = toOne(entity, name);
        if (written == null || !holdsEntity(mapping.target(), written) || !copied.isAssociation()
                || !holdsEntity(mapping.source(), copied)) {
            return;
        }
        if (joinsTarget(owner, path, lookup)) {
            String read = owner.getJavaType().getSimpleName();
            throw new ModelQueryDefinitionException(MqCode.MQ1801, mapping.target() + ": mapped from "
                    + mapping.source() + ", but the provider joins " + copied.getType().getJavaType().getSimpleName()
                    + " to read " + read + "." + path + ", so a row with no such target would not be copied; a basic "
                    + "attribute of the foreign key's own column, where " + read + " has one, copies every row");
        }
        if (!sameReference(entity, name, owner, path, lookup)) {
            throw notSameReference(mapping, entity, name, owner, path, lookup);
        }
    }

    /** An embeddable that a column holds, by the entity that declares its columns' mapping and its path there. */
    private record Held(EntityType<?> entity, String path, EmbeddableType<?> type) {}

    /**
     * The embeddable {@code column} holds, on {@code path} of {@code entity}: its own, or for a to-one by its target's
     * {@code @EmbeddedId} that id, whose columns the foreign key has as the target maps them; {@code null} for neither.
     */
    private static Held held(EntityType<?> entity, String path, ColumnField<?, ?, ?> column) {
        if (!(attribute(entity, path) instanceof SingularAttribute<?, ?> attribute)) {
            return null;
        }
        if (attribute.getType() instanceof EmbeddableType<?> embeddable) {
            return new Held(entity, path, embeddable);
        }
        return attribute.getType() instanceof EntityType<?> target && !holdsEntity(column, attribute)
                && target.hasSingleIdAttribute() ? held(target, singleId(target).getName(), column) : null;
    }

    /** The to-ones below {@code embeddable}, at any depth, each as {@code path} and its own, with a leading dot. */
    private static List<String> toOnesBelow(String path, EmbeddableType<?> embeddable) {
        var toOnes = new ArrayList<String>();
        for (SingularAttribute<?, ?> attribute : byName(embeddable.getSingularAttributes())) {
            String below = path + "." + attribute.getName();
            if (attribute.isAssociation()) {
                toOnes.add(below);
            } else if (attribute.getType() instanceof EmbeddableType<?> nested) {
                toOnes.addAll(toOnesBelow(below, nested));
            }
        }
        return toOnes;
    }

    private static ModelQueryDefinitionException notSameReference(InsertDraft.Mapped mapping, EntityType<?> entity,
            String toOne, EntityType<?> other, String otherToOne, ForeignKeyLookup lookup) {
        String left = entity.getJavaType().getSimpleName() + "." + toOne;
        String right = other.getJavaType().getSimpleName() + "." + otherToOne;
        var target = idAnswers(entity, toOne, lookup);
        var source = idAnswers(other, otherToOne, lookup);
        boolean leftJoins = target.contains(ForeignKeyLookup.Answer.JOINS);
        boolean rightJoins = source.contains(ForeignKeyLookup.Answer.JOINS);
        boolean different = leftJoins && ID_HELD.containsAll(source) && namesAlternate(entity, toOne, lookup)
                || rightJoins && ID_HELD.containsAll(target) && namesAlternate(other, otherToOne, lookup);
        String keys = "the foreign keys of " + left + " and " + right;
        boolean joined = target.contains(ForeignKeyLookup.Answer.TARGET_JOINED)
                || source.contains(ForeignKeyLookup.Answer.TARGET_JOINED);
        String reason;
        if (joined) {
            reason = keys + " fail the reference check. The provider always joins the target of "
                    + (target.contains(ForeignKeyLookup.Answer.TARGET_JOINED) ? left : right)
                    + ", or one inside its key";
        } else if (different) {
            reason = keys + " do not both identify the same attributes of "
                    + valueType(attribute(entity, toOne)).getJavaType().getSimpleName();
        } else if (leftJoins || rightJoins) {
            String paths = leftJoins && rightJoins ? left + " and " + right : leftJoins ? left : right;
            reason = keys + " fail the reference check. The provider joins to read the target id through " + paths;
        } else {
            reason = keys + " name different referenced columns";
        }
        String advice = "Use a parameterized native insert-select that copies every foreign key column directly "
                + "from the source row";
        if (!joined) {
            List<String> paths = referenced(entity, toOne, lookup);
            if (paths.size() == 1 && attribute(entity, paths.get(0)) instanceof SingularAttribute<?, ?> part
                    && part.getPersistentAttributeType() == Attribute.PersistentAttributeType.BASIC) {
                advice = "LEFT join the source association and map " + entity.getJavaType().getSimpleName() + "."
                        + paths.get(0) + " from the joined row's " + part.getName();
            }
        }
        return new ModelQueryDefinitionException(MqCode.MQ1801, mapping.target() + ": mapped from " + mapping.source()
                + ", but " + reason + ". " + advice);
    }

    private static boolean namesAlternate(EntityType<?> entity, String path, ForeignKeyLookup lookup) {
        return !referencedColumns(entity, path).isEmpty()
                && lookup.mapping(entity.getJavaType(), path).filter(key -> !key.referencesPrimaryKey()).isPresent();
    }

    /**
     * Whether {@code column}, a to-one inside an embeddable by its entity, is copied from {@code from}, a to-one that
     * a read would join.
     */
    static boolean copiesForeignKey(EntityType<?> entity, ColumnField<?, ?, ?> column, EntityType<?> source,
            ColumnField<?, ?, ?> from) {
        SingularAttribute<?, ?> toOne = column.name().indexOf('.') < 0 ? null : toOne(entity, column.name());
        return toOne != null && holdsEntity(column, toOne) && from.name().indexOf('.') < 0
                && attribute(source, from.path()) instanceof SingularAttribute<?, ?> copied && copied.isAssociation();
    }

    /**
     * Whether the provider joins the target of the to-one {@code name} to read it by its entity, which drops a row
     * that has none: one with {@code @NotFound}, one it always joins ({@link ForeignKeyLookup.Answer#TARGET_JOINED})
     * and one whose target holds the foreign key. The first is told by its annotation, since {@code lookup} answers
     * alike for a foreign key that is a formula or of another table, which are read with no join of the target; one
     * only in a mapping file is not seen (D-422, D-423).
     */
    private static boolean joinsTarget(EntityType<?> entity, String name, ForeignKeyLookup lookup) {
        return lookup.answer(entity.getJavaType(), name) == ForeignKeyLookup.Answer.TARGET_JOINED
                || idJoins(entity, name, lookup) && (!mappedBy(attribute(entity, name)).isEmpty()
                        || annotated(attribute(entity, name), Set.of(NOT_FOUND)));
    }

    /** Whether the member of {@code attribute} has one of the {@code annotations}, by name. */
    private static boolean annotated(Attribute<?, ?> attribute, Set<String> annotations) {
        return attribute.getJavaMember() instanceof AnnotatedElement member && Stream.of(member.getAnnotations())
                .anyMatch(annotation -> annotations.contains(annotation.annotationType().getName()));
    }

    /**
     * An unanswered side says nothing about ownership. Compare the reported parts and any named columns
     * before allowing a partial answer (D-422, D-438).
     */
    private static boolean sameReference(EntityType<?> entity, String toOne, EntityType<?> other, String otherToOne,
            ForeignKeyLookup lookup) {
        var left = idAnswers(entity, toOne, lookup);
        var right = idAnswers(other, otherToOne, lookup);
        left.remove(ForeignKeyLookup.Answer.UNKNOWN);
        right.remove(ForeignKeyLookup.Answer.UNKNOWN);
        if (left.isEmpty() && right.isEmpty()) {
            return true;
        }
        if (((SingularAttribute<?, ?>) attribute(entity, toOne)).getType().getJavaType()
                != ((SingularAttribute<?, ?>) attribute(other, otherToOne)).getType().getJavaType()) {
            return false;
        }
        var named = referencedColumns(entity, toOne);
        var otherNamed = referencedColumns(other, otherToOne);
        if (!named.isEmpty() && named.equals(otherNamed)) {
            return true;
        }
        if (left.isEmpty() || right.isEmpty()) {
            return (named.isEmpty() || otherNamed.isEmpty())
                    && !left.contains(ForeignKeyLookup.Answer.TARGET_JOINED)
                    && !right.contains(ForeignKeyLookup.Answer.TARGET_JOINED);
        }
        return ID_HELD.containsAll(left) && ID_HELD.containsAll(right);
    }

    /**
     * Whether two to-ones that an embeddable copied whole holds on both sides have one mapping: they are one attribute
     * of one entity, or no {@code @AssociationOverride} is on the way to either. An override only in a mapping file is
     * not seen, unless {@code lookup} reports that one foreign key holds the id and the other does not (D-423).
     */
    private static boolean sameMapping(EntityType<?> entity, String toOne, EntityType<?> other, String otherToOne,
            ForeignKeyLookup lookup) {
        if (entity.getJavaType() == other.getJavaType() && toOne.equals(otherToOne)) {
            return true;
        }
        if (overridden(entity, toOne) || overridden(other, otherToOne)) {
            return false;
        }
        var left = idAnswers(entity, toOne, lookup);
        var right = idAnswers(other, otherToOne, lookup);
        left.remove(ForeignKeyLookup.Answer.UNKNOWN);
        right.remove(ForeignKeyLookup.Answer.UNKNOWN);
        return left.isEmpty() || right.isEmpty() || ID_HELD.containsAll(left) == ID_HELD.containsAll(right);
    }

    /**
     * The columns the foreign key of {@code toOne} references, sorted, where each of its own {@code @JoinColumn}s names
     * one and nothing else can say otherwise: no {@code @AssociationOverride} of it on the way and none of
     * {@link #OTHER_REFERENCES}; else empty.
     */
    private static List<String> referencedColumns(EntityType<?> entity, String toOne) {
        Attribute<?, ?> attribute = attribute(entity, toOne);
        List<String> named = joinColumns(attribute).stream().map(JoinColumn::referencedColumnName).sorted().toList();
        return named.contains("") || annotated(attribute, OTHER_REFERENCES) || overridden(entity, toOne) ? List.of()
                : named;
    }

    /** Whether an attribute or a class on the way to {@code toOne} overrides its {@code @JoinColumn}s. */
    private static boolean overridden(EntityType<?> entity, String toOne) {
        String name = toOne.substring(toOne.lastIndexOf('.') + 1);
        var holders = new ArrayList<AnnotatedElement>();
        ManagedType<?> owner = entity;
        for (String segment : toOne.split("\\.")) {
            for (Class<?> type = owner.getJavaType(); type != null; type = type.getSuperclass()) {
                holders.add(type);
            }
            Attribute<?, ?> attribute = owner.getAttribute(segment);
            if (attribute.getJavaMember() instanceof AnnotatedElement member) {
                holders.add(member);
            }
            owner = valueType(attribute) instanceof ManagedType<?> next ? next : owner;
        }
        return holders.stream().flatMap(holder -> Stream.of(holder.getAnnotationsByType(AssociationOverride.class)))
                .anyMatch(override -> ("." + override.name()).endsWith("." + name));
    }

    /**
     * The attributes of {@code entity} whose columns {@code name} stands for, each a dotted path: a to-one's are its
     * target's id attributes, an embeddable's its own attributes, both at any depth, and any other attribute's is
     * itself. Two names write a column in common when they share one, as {@code customer} and {@code customer.id} do,
     * or {@code part} and one component of its composite id, while two components share none (D-389, D-420).
     *
     * <p>The metamodel does not show what a foreign key references, so a path through a to-one past its target's id
     * ({@code part.name}) stands for itself, and a to-one whose {@code referencedColumnName} is another attribute's
     * column for the {@code @Id} attributes. A conflict update compares those once the provider has told which are
     * foreign key columns ({@link #checkDestination}, {@link #oneWritesTheOther}).
     */
    static Set<String> columnPaths(ManagedType<?> entity, String name) {
        var paths = new TreeSet<String>();
        addColumnPaths(name, attribute(entity, name), paths);
        return paths;
    }

    private static void addColumnPaths(String path, Attribute<?, ?> attribute, Set<String> paths) {
        int before = paths.size();
        if (attribute instanceof SingularAttribute<?, ?> singular) {
            if (singular.getType() instanceof EmbeddableType<?> embeddable) {
                embeddable.getSingularAttributes()
                        .forEach(part -> addColumnPaths(path + "." + part.getName(), part, paths));
            } else if (singular.isAssociation() && singular.getType() instanceof IdentifiableType<?> target) {
                // The one @Id or @EmbeddedId, or each @IdClass attribute
                target.getSingularAttributes().stream().filter(SingularAttribute::isId)
                        .forEach(id -> addColumnPaths(path + "." + id.getName(), id, paths));
            }
        }
        if (paths.size() == before) {
            paths.add(path);
        }
    }

    /**
     * The columns a conflict update's assignment of {@code name} writes, for its {@code where} to count: one is
     * {@code name} itself, several are their {@link #columnPaths}. A to-one counts by its foreign key
     * ({@link #severalColumns}), not by its target's id: the columns of one that references several attributes besides
     * a single id go by their {@code @JoinColumn} names, as no path reaches them (R-WRT-34, D-421).
     */
    static List<String> assignedColumns(EntityType<?> entity, String name) {
        var columns = new TreeSet<String>();
        addAssignedColumns(entity, name, columns);
        return columns.size() == 1 ? List.of(name) : List.copyOf(columns);
    }

    private static void addAssignedColumns(EntityType<?> entity, String path, Set<String> columns) {
        Attribute<?, ?> attribute = attribute(entity, path);
        int before = columns.size();
        if (attribute instanceof SingularAttribute<?, ?> singular
                && singular.getType() instanceof EmbeddableType<?> embeddable) {
            embeddable.getSingularAttributes()
                    .forEach(part -> addAssignedColumns(entity, path + "." + part.getName(), columns));
        } else if (severalColumns(entity, path)) {
            Set<String> ids = columnPaths(entity, path);
            if (ids.size() > 1) {
                columns.addAll(ids);
            } else {
                joinColumns(attribute).forEach(column -> columns.add(column.name()));
            }
        }
        if (columns.size() == before) {
            columns.add(path);
        }
    }

    /** Width of {@code path} for R-WRT-34's where check: the provider's column count for each to-one, else 1. */
    static int reportedWidth(EntityType<?> entity, String path, ForeignKeyLookup lookup) {
        var reported = lookup.mapping(entity.getJavaType(), path).filter(ForeignKeyMapping::hasColumnCount);
        if (reported.isPresent()) {
            return reported.get().columnCount();
        }
        Attribute<?, ?> attribute = attribute(entity, path);
        if (attribute instanceof SingularAttribute<?, ?> singular
                && singular.getType() instanceof EmbeddableType<?> embeddable) {
            int total = 0;
            for (SingularAttribute<?, ?> part : embeddable.getSingularAttributes()) {
                total += reportedWidth(entity, path + "." + part.getName(), lookup);
            }
            return Math.max(total, 1);
        }
        return assignedColumns(entity, path).size();
    }

    /**
     * The first two of {@code columns}, in order, that write one column of {@code entity} under two names, as
     * {@link #columnPaths} tells: a to-one and its target's id, or an embeddable and one of its attributes; empty when
     * none do (D-389, D-420). {@code build()} has refused two columns of one name.
     */
    static List<ColumnField<?, ?, ?>> writtenTwice(EntityType<?> entity, List<ColumnField<?, ?, ?>> columns) {
        var seen = new HashMap<String, ColumnField<?, ?, ?>>();
        for (ColumnField<?, ?, ?> column : columns) {
            for (String path : columnPaths(entity, column.name())) {
                ColumnField<?, ?, ?> first = seen.putIfAbsent(path, column);
                if (first != null) {
                    return List.of(first, column);
                }
            }
        }
        return List.of();
    }

    /**
     * Whether two attribute paths of one entity write a column in common: when they are equal or one goes on from the
     * other, as {@code place} and {@code place.city} do, or a to-one and its target's id. A path below a to-one must be
     * a column of its foreign key, as {@link #checkDestination} checks for each binding.
     */
    static boolean oneWritesTheOther(String a, String b) {
        return a.equals(b) || a.startsWith(b + ".") || b.startsWith(a + ".");
    }

    /** Ask about the actual target of each binding, including split keys and paths hidden by a type variable. */
    static void checkDestination(Metamodel metamodel, EntityType<?> entity, ColumnField<?, ?, ?> column, String path,
            ForeignKeyLookup lookup, ForeignKeyLookup.WriteUse use) {
        Class<?> root = entity.getJavaType();
        String name = column.name();
        String above = toOneAbove(entity, name);
        // A to-one of the root itself keeps its own checks, which name the attribute its key references.
        if (above == null && attribute(entity, name) != null
                || lookup.destination(root, path, use) != ForeignKeyLookup.Destination.NOT_FOREIGN_KEY) {
            return;
        }
        boolean insert = use == ForeignKeyLookup.WriteUse.INSERT;
        MqCode code = insert ? MqCode.MQ1801 : MqCode.MQ1002;
        // Keep the diagnostic for an entity-valued key part (D-433).
        if (!insert && above != null && attribute(entity, name) instanceof SingularAttribute<?, ?> part
                && part.isAssociation()
                && columnPaths(entity, above).stream().anyMatch(id -> oneWritesTheOther(id, name))
                && lookup.answer(root, above) == ForeignKeyLookup.Answer.LOCAL_COLUMN
                && lookup.answer(root, name) == ForeignKeyLookup.Answer.TARGET_JOINED) {
            code = MqCode.MQ1804;
        }
        throw new ModelQueryDefinitionException(code, column
                + (insert ? ": an insert writes " : ": doUpdate(...) assigns ")
                + root.getSimpleName() + "." + path + ", but no foreign key column of " + root.getSimpleName()
                + " holds that attribute for this write" + notHeld(metamodel, entity, path, lookup, use, code));
    }

    /** Why no key column holds {@code path}, and the write that does what the caller can have meant (D-439). */
    private static String notHeld(Metamodel metamodel, EntityType<?> entity, String path, ForeignKeyLookup lookup,
            ForeignKeyLookup.WriteUse use, MqCode code) {
        Class<?> type = entity.getJavaType();
        String root = type.getSimpleName() + ".";
        List<String> toOnes = named(metamodel, entity, path).toOnes();
        if (toOnes.isEmpty()) {
            return "; " + rewrite(code);
        }
        var key = lookup.mapping(type, toOnes.get(0)).orElse(null);
        if (use == ForeignKeyLookup.WriteUse.INSERT && key != null
                && key.storage().inDocument()) {
            return ": the provider writes it as the whole document that has the key; insert the document "
                    + root + head(path) + " with a parameterized native insert";
        }
        if (key != null && key.access() == ForeignKeyMapping.Access.FORMULA_ONLY && !key.referencesPrimaryKey()) {
            return ": " + FORMULA;
        }
        // Follow the parts the key holds to the to-one whose target alone stores the attribute.
        int last = 0;
        while (last + 1 < toOnes.size() && lookup.destination(type, toOnes.get(last + 1), use)
                == ForeignKeyLookup.Destination.FOREIGN_KEY) {
            last++;
        }
        String toOne = toOnes.get(last);
        String part = last + 1 < toOnes.size() ? toOnes.get(last + 1) : path;
        Named named = named(metamodel, entity, part);
        String inverse = mappedBy(named.attribute());
        if (!inverse.isEmpty()) {
            return ": " + root + part + " is the inverse side, which has no foreign key column; write it on the owning "
                    + "side, " + inverse + " of its target";
        }
        String reason = ownership(entity, toOne, lookup, code);
        if (named.attribute() != null) {
            String target = named.holder().getJavaType().getSimpleName();
            if (named.attribute() instanceof PluralAttribute) {
                return ": " + root + part + " is a collection, whose rows are another table's; change it on the "
                        + target + " that " + root + toOne + " references, or write that table";
            }
            if (attribute(named.holder(), head(part.substring(toOne.length() + 1)))
                    instanceof SingularAttribute<?, ?> own && !own.isId()
                    && !annotated(own, Set.of("jakarta.persistence.MapsId"))) {
                return ": it is stored with the " + target + " that " + root + toOne + " references; update " + target
                        + " itself to change it" + (reason == null ? ", or assign " + root + toOne
                                + " to reference another" : "");
            }
        }
        return last > 0 || reason == null ? "; " + rewrite(code) : ": " + reason;
    }

    /** Checks the association itself. Paths through one are checked by {@link #checkDestination}. */
    static void checkConflictColumn(EntityType<?> entity, ColumnField<?, ?, ?> column, ForeignKeyLookup lookup,
            boolean hasValue, boolean setNull) {
        String name = column.name();
        boolean named = attribute(entity, name) != null;
        if ((named ? toOneAbove(entity, name) : toOneAbove(entity, name, lookup)) != null) {
            return;
        }
        // Asked here of a to-one whose type is a type variable too, which the metamodel reports no entity for
        boolean joined = lookup.answer(entity.getJavaType(), name) == ForeignKeyLookup.Answer.TARGET_JOINED;
        if (!named) {
            if (joined) {
                throw idNotHeld(MqCode.MQ1804, "doUpdate(...) assigns", entity, column, false, List.of(), lookup,
                        () -> hasValue);
            }
            return;
        }
        refuseInverseSide(entity, column, attribute(entity, name));
        if (!(attribute(entity, name) instanceof SingularAttribute<?, ?> assigned) || !assigned.isAssociation()
                || !joined && !idJoins(entity, name, lookup)) {
            return;
        }
        boolean byId = !toOneIdPath(entity, column).equals(name) || !holdsEntity(column, assigned);
        // By its entity a to-one is written by its mapping, whatever it references, unless its target is always joined
        if (joined || byId && !(setNull && localDerivedId(entity, name, assigned, lookup))) {
            throw idNotHeld(MqCode.MQ1804, "doUpdate(...) assigns", entity, column, byId,
                    referenced(entity, name, lookup), lookup, () -> hasValue);
        }
    }

    private static void refuseInverseSide(EntityType<?> entity, ColumnField<?, ?, ?> column,
            Attribute<?, ?> assigned) {
        String mappedBy = mappedBy(assigned);
        if (!mappedBy.isEmpty()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, column + ": doUpdate(...) assigns the inverse side "
                    + entity.getJavaType().getSimpleName() + "." + column.name() + ", whose foreign key is " + mappedBy
                    + " of its target; write it there on the owning side");
        }
    }

    /** The refusal {@code code} of {@code column}, a to-one that a clause {@code writes} by an id not in the root. */
    private static ModelQueryDefinitionException idNotHeld(MqCode code, String writes, EntityType<?> entity,
            ColumnField<?, ?, ?> column, boolean byId, List<String> referenced, ForeignKeyLookup lookup,
            BooleanSupplier hasValue) {
        checkKeyOwnership(entity, column, lookup, code);
        var key = lookup.mapping(entity.getJavaType(), column.name()).orElse(null);
        if (key != null && attribute(entity, column.name()) instanceof SingularAttribute<?, ?> association) {
            String reason = keyProblem(entity, column.name(), association, key, List.of(), lookup, hasValue);
            if (reason != null) {
                return new ModelQueryDefinitionException(code, column + ": " + writes + " " + column.name()
                        + " but " + reason + "; " + rewrite(code));
            }
        }
        boolean several = key != null && key.columnCount() > 1;
        String root = entity.getJavaType().getSimpleName();
        return new ModelQueryDefinitionException(code, column + ": " + writes + " the to-one " + root + "."
                + column.name() + (byId ? " by its target's id" : "") + ", but the provider reports that no foreign "
                + "key column of " + root + " it can write holds " + (byId ? "that id" : "its target's id")
                + (several || referenced.isEmpty() ? "; " + rewrite(code)
                        : "; assign " + root + "." + referenced.get(0) + ", which the foreign key references"));
    }

    /**
     * Whether the provider joins the target of the to-one {@code name} wherever a statement reads it, as one that is
     * soft-deleted ({@link ForeignKeyLookup.Answer#TARGET_JOINED}, D-423). One it cannot tell of is not.
     */
    static boolean alwaysJoined(EntityType<?> entity, String name, ForeignKeyLookup lookup) {
        return toOne(entity, name) != null
                && lookup.answer(entity.getJavaType(), name) == ForeignKeyLookup.Answer.TARGET_JOINED;
    }

    /**
     * Checks that the root owns the key of {@code column}, which a conflict update assigns from the row or by an
     * {@code expression} over it. One assigned from the row is also checked when it is a to-one whose foreign key has
     * several columns, or when {@code conditional} (the update has a {@code where}) and {@code column} is an
     * entity-typed to-one inside an embeddable, which MySQL cannot render in its {@code CASE} unless written by its
     * target's id path ({@link #rowPaths}, R-WRT-34, D-421, D-423).
     *
     * @throws ModelQueryDefinitionException {@code MQ1804} for a foreign key it cannot write, for a several-column
     *     one that {@code lookup} reports does not hold the target's id, and for a conditional
     *     {@code setFromRow} of an entity-typed to-one inside an embeddable whose foreign key is not
     *     {@code LOCAL_COLUMN} for its target's id
     */
    static void checkConflictCopy(EntityType<?> entity, ColumnField<?, ?, ?> column, boolean expression,
            boolean conditional, ForeignKeyLookup lookup) {
        String name = column.name();
        checkKeyOwnership(entity, column, lookup, MqCode.MQ1804);
        String path = entity.getJavaType().getSimpleName() + ".";
        if (expression) {
            // A root to-one by an @EmbeddedId is assigned as that embeddable.
            if (severalColumns(entity, name) && (name.indexOf('.') >= 0 || toOneIdPath(entity, column).equals(name))) {
                Set<String> parts = columnPaths(entity, name);
                boolean split = parts.size() > 1 && !idJoins(entity, name, lookup);
                throw new ModelQueryDefinitionException(MqCode.MQ1804, column + ": doUpdate(...) assigns the to-one "
                        + path + name + ", whose foreign key has several columns, with setExpression(...); "
                        + (split ? "assign its attributes one by one, " + parts.stream().map(path::concat)
                                .collect(Collectors.joining(", ")) : copyRewrite(entity, column, lookup)));
            }
            return;
        }
        // A root to-one by an @EmbeddedId is assigned as that embeddable, which the provider renders whole.
        if (severalColumns(entity, name) && (name.indexOf('.') >= 0 || toOneIdPath(entity, column).equals(name))
                && (columnPaths(entity, name).size() <= 1 || idJoins(entity, name, lookup))) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, column + ": doUpdate(...) assigns the to-one "
                    + path + name + ", whose foreign key has several columns, with setFromRow(...); "
                    + copyRewrite(entity, column, lookup));
        }
        if (conditional && embeddedEntityToOne(entity, column)) {
            Set<ForeignKeyLookup.Answer> answers = idAnswers(entity, name, lookup);
            if (!answers.equals(Set.of(ForeignKeyLookup.Answer.LOCAL_COLUMN))) {
                throw new ModelQueryDefinitionException(MqCode.MQ1804, column + ": doUpdate(...).where(...) assigns "
                        + "the to-one " + path + name + " by its entity with setFromRow(...), which requires a local "
                        + "foreign key column holding its target's id; " + copyRewrite(entity, column, lookup));
            }
        }
    }

    enum Copy { FROM_ROW, EXPRESSION, BULK }

    private static final String FORMULA = "a join formula has no writable column; change the attributes the formula "
            + "reads";

    private static final String NATIVE_UPDATE = "use a parameterized native update that sets every foreign key column";

    /** A discriminated association can have no JPA attribute kind. */
    static boolean needsCopyWidth(Bindable<?> model) {
        return !(model instanceof Attribute<?, ?> attribute)
                || attribute.getPersistentAttributeType() != Attribute.PersistentAttributeType.BASIC
                && attribute.getPersistentAttributeType() != Attribute.PersistentAttributeType.EMBEDDED;
    }

    /**
     * Refuses an assignment of a whole key of several columns inside a document, where the provider writes all of it
     * into one member or replaces others. The rendered {@code path} names the to-one or its composite id. An insert
     * has no such assignment (R-WRT-57).
     */
    static void checkDocumentKey(EntityType<?> entity, ColumnField<?, ?, ?> column, String path,
            ForeignKeyLookup lookup, MqCode code, BooleanSupplier hasValue) {
        String toOne = toOneAbove(entity, path);
        if (toOne == null && attribute(entity, path) instanceof SingularAttribute<?, ?> key && key.isAssociation()) {
            toOne = path;
        }
        if (toOne == null || code == MqCode.MQ1801) {
            return;
        }
        Class<?> root = entity.getJavaType();
        KeyAssignment effect = lookup.assignment(root, path);
        var mapping = lookup.mapping(root, toOne).orElse(null);
        String reason;
        if (effect == KeyAssignment.FIRST_MEMBER) {
            reason = "writes the whole key into the first member of a JSON or other document, leaving the others "
                    + "unchanged";
        } else if (effect == KeyAssignment.REPLACES_DOCUMENT && mapping != null && mapping.columnCount() > 1
                && (path.equals(toOne) || columnPaths(entity, path).size() > 1)) {
            reason = hasValue.getAsBoolean() ? "writes no member of such a JSON or other document alone: the "
                    + "statement fails or changes its other members"
                    : "writes the NULL as the whole JSON or other document, erasing its other members";
        } else {
            return;
        }
        throw new ModelQueryDefinitionException(code, column + ": cannot assign " + root.getSimpleName() + "." + path
                + " because the provider " + reason + "; " + assignmentRewrite(mapping, code == MqCode.MQ1004));
    }

    /**
     * Checks what the provider does with an assignment of {@code path}, the to-one or its composite id, as one
     * expression or by {@code setFromRow}, from the mapping alone (R-WRT-57).
     */
    static void checkCopy(EntityType<?> entity, ColumnField<?, ?, ?> column, String path, Bindable<?> model, Copy copy,
            ForeignKeyLookup lookup) {
        checkCopy(entity, column, path, model, copy, null, null, lookup);
    }

    static void checkCopy(EntityType<?> entity, ColumnField<?, ?, ?> column, String path, Bindable<?> model, Copy copy,
            Root<?> from, Expression<?> value, ForeignKeyLookup lookup) {
        if (!split(column, path, model) || (toOne(entity, column.name()) != null || toOneAbove(entity, path) != null)
                && lookup.assignment(entity.getJavaType(), path) == KeyAssignment.REPLACES_DOCUMENT) {
            checkCopyWidth(entity, column, path, copy, from, value, lookup);
        } else if (copy != Copy.BULK) {
            checkDocumentKey(entity, column, path, lookup, MqCode.MQ1804, () -> true);
        }
    }

    /** Whether the assignment writes the id, not the to-one itself. */
    private static boolean split(ColumnField<?, ?, ?> column, String path, Bindable<?> model) {
        return !path.equals(column.name()) || !needsCopyWidth(model);
    }

    /** Only for an assignment of the to-one itself, after resolving any split into id paths, or inside a document. */
    static void checkCopyWidth(EntityType<?> entity, ColumnField<?, ?, ?> column, String path, Copy copy,
            ForeignKeyLookup lookup) {
        checkCopyWidth(entity, column, path, copy, null, null, lookup);
    }

    /** A join to read the id can silently skip rows whose source is NULL, losing their other assignments too. */
    private static boolean copiesEntity(EntityType<?> entity, ColumnField<?, ?, ?> column, Root<?> from,
            Expression<?> value, ForeignKeyLookup lookup) {
        SingularAttribute<?, ?> toOne = toOne(entity, column.name());
        if (value == null || toOne == null || !holdsEntity(column, toOne) || value.getJavaType() == null
                || !column.attributeType().isAssignableFrom(value.getJavaType())) {
            return false;
        }
        if (!(value instanceof Path<?> path)) {
            return true;
        }
        if (path instanceof From<?, ?> || !(path.getModel() instanceof SingularAttribute<?, ?> source)
                || !source.isAssociation() || source.getJavaType() != path.getJavaType()) {
            return false;
        }
        String name = source.getName();
        for (Path<?> parent = path.getParentPath(); parent != from; parent = parent.getParentPath()) {
            if (parent == null || parent instanceof From<?, ?>
                    || !(parent.getModel() instanceof SingularAttribute<?, ?> part)
                    || part.getPersistentAttributeType() != Attribute.PersistentAttributeType.EMBEDDED
                    || part.getJavaType() != parent.getJavaType()) {
                return false;
            }
            name = part.getName() + "." + name;
        }
        return lookup.mapping(entity.getJavaType(), name).filter(ForeignKeyMapping::referencesPrimaryKey).isPresent()
                && idAnswers(entity, name, source, lookup).equals(Set.of(ForeignKeyLookup.Answer.LOCAL_COLUMN));
    }

    private static void checkCopyWidth(EntityType<?> entity, ColumnField<?, ?, ?> column, String path, Copy copy,
            Root<?> from, Expression<?> value, ForeignKeyLookup lookup) {
        boolean bulk = copy == Copy.BULK;
        if (bulk) {
            checkKeyOwnership(entity, column, lookup, MqCode.MQ1609);
        }
        Class<?> root = entity.getJavaType();
        KeyAssignment effect = lookup.assignment(root, path);
        String reason = switch (effect) {
            case REPEATS_FIRST -> "the foreign key has several columns and the provider repeats the first column in "
                    + "every key column";
            case FIRST_MEMBER -> "the foreign key has several columns and the provider writes the whole key into the "
                    + "first document member";
            case REPLACES_DOCUMENT -> "the provider replaces other members of the document";
            case WHOLE, UNKNOWN -> null;
        };
        var several = lookup.mapping(root, column.name()).filter(key -> key.hasColumnCount() && key.columnCount() > 1)
                .orElse(null);
        if (reason == null && several != null
                && !(bulk && effect == KeyAssignment.WHOLE && several.referencesPrimaryKey()
                        && copiesEntity(entity, column, from, value, lookup))) {
            reason = "the foreign key has several columns, and what one expression stores in them depends on the "
                    + "key it copies" + (bulk ? ", unless it is an entity of the column's type and the foreign key "
                    + "references its target's id. A copied path must be a to-one of the updated row whose own "
                    + "column holds the id" : "");
        }
        if (reason != null) {
            throw new ModelQueryDefinitionException(bulk ? MqCode.MQ1609 : MqCode.MQ1804, column + ": "
                    + (bulk ? "a bulk update" : "doUpdate(...)") + " assigns " + root.getSimpleName() + "."
                    + column.name() + " with " + (copy == Copy.FROM_ROW ? "setFromRow(...)" : "setExpression(...)")
                    + ", but " + reason + "; "
                    + (bulk ? assignmentRewrite(lookup.mapping(root, column.name()).orElse(null), true)
                            : copyRewrite(entity, column, lookup)));
        }
    }

    private static String assignmentRewrite(ForeignKeyMapping key, boolean bulk) {
        if (key == null || !key.referencesPrimaryKey() || key.sharesPrimaryKey()
                || key.storage() == ForeignKeyMapping.Storage.NESTED_DOCUMENT) {
            return NATIVE_UPDATE;
        }
        return (bulk ? "use a JPQL update that assigns each id attribute separately"
                : "assign each id attribute separately in doUpdate(...)") + " or " + NATIVE_UPDATE;
    }

    private static String copyRewrite(EntityType<?> entity, ColumnField<?, ?, ?> column, ForeignKeyLookup lookup) {
        String name = column.name();
        var key = lookup.mapping(entity.getJavaType(), name).orElse(null);
        if (key == null || !key.hasColumnCount() || key.referencesEmbeddedAttribute()
                || !name.contains(".") && !key.referencesPrimaryKey() && key.columnCount() > 1
                || toOneAbove(entity, name) != null || toOneAbove(entity, name, lookup) != null) {
            return NATIVE_UPDATE;
        }
        var association = toOne(entity, name);
        if (!name.contains(".") && association != null && association.getType().getJavaType() != Object.class) {
            return NATIVE_UPDATE;
        }
        String load = key.columnCount() > 1 && !key.referencesPrimaryKey()
                ? " obtained by find in the same transaction, not getReference," : "";
        return "use set(" + column + ", entity) with the loaded target entity" + load
                + " and a column typed as its entity class";
    }

    /** Whether {@code column} is a to-one inside an embeddable declared as its target's entity. */
    private static boolean embeddedEntityToOne(EntityType<?> entity, ColumnField<?, ?, ?> column) {
        SingularAttribute<?, ?> toOne = column.name().indexOf('.') < 0 ? null : toOne(entity, column.name());
        return toOne != null && holdsEntity(column, toOne);
    }

    /**
     * The paths a conflict update assigns to set {@code column} from the row: the one {@link #toOneIdPath} has for
     * it, or the target's id attributes for a to-one whose foreign key has several columns, and for one inside an
     * embeddable by its entity where the update has a {@code where} ({@code conditional}). {@link #checkConflictCopy}
     * has refused a foreign key that does not hold them (D-421, D-423).
     */
    static List<String> rowPaths(EntityType<?> entity, ColumnField<?, ?, ?> column, boolean conditional) {
        String name = column.name();
        String path = toOneIdPath(entity, column);
        if (!path.equals(name)
                || !severalColumns(entity, name) && !(conditional && embeddedEntityToOne(entity, column))) {
            return List.of(path);
        }
        var paths = new ArrayList<String>();
        addIdPaths(name, attribute(entity, name), paths);
        return paths;
    }

    /** Adds the id attributes of {@code toOne}'s target, and of the targets of those that are to-ones themselves. */
    private static void addIdPaths(String path, Attribute<?, ?> toOne, List<String> paths) {
        if (toOne instanceof SingularAttribute<?, ?> singular && singular.isAssociation()
                && singular.getType() instanceof IdentifiableType<?> target) {
            target.getSingularAttributes().stream().filter(SingularAttribute::isId)
                    .sorted(Comparator.comparing(Attribute::getName))
                    .forEach(id -> addIdPaths(path + "." + id.getName(), id, paths));
        } else {
            paths.add(path);
        }
    }

    /**
     * Whether {@code name} is a to-one whose foreign key has several columns, by the {@code @JoinColumn}s it declares:
     * one column can reference a unique attribute of a target with a composite id, and several other attributes than
     * a single id. Without any, the key has the target's id attributes. The provider is not asked, so the answer is
     * the same where it cannot tell which columns are foreign keys.
     */
    private static boolean severalColumns(ManagedType<?> entity, String name) {
        if (!(attribute(entity, name) instanceof SingularAttribute<?, ?> toOne) || !toOne.isAssociation()) {
            return false;
        }
        int declared = joinColumns(toOne).size();
        return declared > 1 || declared == 0 && columnPaths(entity, name).size() > 1;
    }

    private static List<JoinColumn> joinColumns(Attribute<?, ?> toOne) {
        return toOne.getJavaMember() instanceof AnnotatedElement member
                ? List.of(member.getAnnotationsByType(JoinColumn.class)) : List.of();
    }

    /** Whether {@code lookup} reports that the foreign key of {@code toOne} does not hold its target's id. */
    private static boolean idJoins(EntityType<?> entity, String toOne, ForeignKeyLookup lookup) {
        return idAnswers(entity, toOne, lookup).stream().anyMatch(ForeignKeyLookup.Answer::joins);
    }

    /** What {@code lookup} answers for the attributes of the id of {@code toOne}'s target. */
    private static Set<ForeignKeyLookup.Answer> idAnswers(EntityType<?> entity, String toOne,
            ForeignKeyLookup lookup) {
        return idAnswers(entity, toOne, attribute(entity, toOne), lookup);
    }

    /** A rendered path can resolve a type variable that the declaring embeddable leaves open. */
    private static Set<ForeignKeyLookup.Answer> idAnswers(EntityType<?> entity, String toOne,
            Attribute<?, ?> association, ForeignKeyLookup lookup) {
        var ids = new ArrayList<String>();
        addIdPaths(toOne, association, ids);
        return ids.stream().map(path -> lookup.answer(entity.getJavaType(), path))
                .collect(Collectors.toCollection(HashSet::new));
    }

    /** Whether {@code column}, on {@code toOne}, holds the target itself, as its class or one it extends, not an id. */
    private static boolean holdsEntity(ColumnField<?, ?, ?> column, SingularAttribute<?, ?> toOne) {
        return holdsEntity(column, toOne.getType().getJavaType());
    }

    private static boolean holdsEntity(ColumnField<?, ?, ?> column, Class<?> target) {
        Class<?> declared = column.attributeType();
        return target != null && declared != Object.class
                && (declared.isAssignableFrom(target) || target.isAssignableFrom(declared));
    }

    /** The {@code mappedBy} of an inverse {@code @OneToOne}, or an empty string for any other attribute. */
    private static String mappedBy(Attribute<?, ?> attribute) {
        OneToOne toOne = attribute != null && attribute.getJavaMember() instanceof AnnotatedElement member
                ? member.getAnnotation(OneToOne.class) : null;
        return toOne == null ? "" : toOne.mappedBy();
    }

    /** The attributes of {@code toOne}'s target, by path, that {@code lookup} reports the foreign key holds. */
    private static List<String> referenced(EntityType<?> entity, String toOne, ForeignKeyLookup lookup) {
        return ((SingularAttribute<?, ?>) attribute(entity, toOne)).getType() instanceof ManagedType<?> target
                ? target.getSingularAttributes().stream().map(part -> toOne + "." + part.getName()).sorted()
                        .filter(path -> lookup.answer(entity.getJavaType(), path)
                                == ForeignKeyLookup.Answer.LOCAL_COLUMN).toList()
                : List.of();
    }

    /**
     * The to-one that {@code name} goes through, or the collection, which a write refuses ({@link #checkWritePath}),
     * by its path from {@code entity}, or {@code null} when it ends before.
     */
    private static String toOneAbove(ManagedType<?> entity, String name) {
        for (int dot = name.indexOf('.'); dot > 0; dot = name.indexOf('.', dot + 1)) {
            Attribute<?, ?> crossed = attribute(entity, name.substring(0, dot));
            if (crossed instanceof PluralAttribute || crossed != null && crossed.isAssociation()) {
                return name.substring(0, dot);
            }
        }
        return null;
    }

    /**
     * The to-one that {@code name} goes through below an embeddable that a type variable declares, where only
     * {@code lookup} tells: it answers nothing else than a to-one. {@code null} for none, or where it cannot tell.
     */
    private static String toOneAbove(EntityType<?> entity, String name, ForeignKeyLookup lookup) {
        for (int dot = name.indexOf('.'); dot > 0; dot = name.indexOf('.', dot + 1)) {
            if (lookup.answer(entity.getJavaType(), name.substring(0, dot)) != ForeignKeyLookup.Answer.UNKNOWN) {
                return name.substring(0, dot);
            }
        }
        return null;
    }

    /**
     * {@code entity}'s id as a key of plain columns on {@code root}, ordered by attribute name: the {@code @Id}, each
     * component of an {@code @EmbeddedId} ({@code id.part}), or each {@code @IdClass} attribute (R-WRT-28).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static PrimaryKey<Object, ?> idKey(EntityType<?> entity, TableField<?, ?> root) {
        var columns = new ArrayList<ColumnField<Object, ?, ?>>();
        if (entity.hasSingleIdAttribute()) {
            SingularAttribute<?, ?> id = singleId(entity);
            if (id.getType() instanceof EmbeddableType<?> embeddable) {
                embeddable.getSingularAttributes().stream().sorted(Comparator.comparing(Attribute::getName))
                        .forEach(part -> columns.add(ColumnField.of(Object.class, (TableField) root,
                                id.getName() + "." + part.getName(), part.getJavaType())));
            } else {
                columns.add(ColumnField.of(Object.class, (TableField) root, id.getName(), id.getJavaType()));
            }
        } else {
            entity.getIdClassAttributes().stream().sorted(Comparator.comparing(Attribute::getName))
                    .forEach(part -> columns.add(ColumnField.of(Object.class, (TableField) root, part.getName(),
                            part.getJavaType())));
        }
        if (columns.size() == 1) {
            return PrimaryKey.of((ColumnField) columns.get(0));
        }
        return PrimaryKey.composite(columns.get(0), columns.get(1),
                columns.subList(2, columns.size()).toArray(ColumnField[]::new));
    }

    /** The one {@code @Id} or {@code @EmbeddedId} attribute of {@code type}, found by flag, whatever its type. */
    private static SingularAttribute<?, ?> singleId(IdentifiableType<?> type) {
        return type.getSingularAttributes().stream().filter(SingularAttribute::isId).findFirst()
                .orElseThrow(() -> new IllegalStateException(type.getJavaType().getName() + " has no single id"));
    }

    private static void requireOnSource(SelectField<?, ?> field, Class<?> source, String what) {
        if (field instanceof ExpressionField<?, ?> expression) {
            expression.columns().forEach(column -> requireOnSource(column, source, what));
        } else if (field instanceof ColumnField<?, ?, ?> column) {
            Class<?> root = column.table().pathRoot();
            if (!root.isAssignableFrom(source)) {
                throw new ModelQueryDefinitionException(MqCode.MQ1801, column + ": " + what + " a column of "
                        + root.getSimpleName() + ", but the insert-select reads " + source.getSimpleName());
            }
        }
    }

    /**
     * The type a value written to {@code path} of {@code entity} binds as: the attribute's reported type where it is
     * one a {@code declared} type column reads, so a {@code Date} constant binds as the {@code java.sql} type its
     * {@code DATE} or {@code TIME} attribute is stored as (D-122), else {@code declared}. Hibernate 7 reports a
     * {@code java.util.Date} attribute as {@code java.util.Date} whatever its storage, so there the {@code java.sql}
     * type comes from the attribute's {@code @Temporal}.
     */
    static Class<?> bindingType(EntityType<?> entity, String path, Class<?> declared) {
        Attribute<?, ?> attribute = attribute(entity, path);
        if (attribute == null || attribute.getJavaType() == null) {
            return declared;
        }
        Class<?> stored = StoredDates.storedType(attribute);
        return ColumnField.reads(declared, stored) ? stored : declared;
    }

    /** A converted column value at the point a write binds it (R-WRT-14). */
    static Object storedValue(EntityType<?> entity, String path, Object value) {
        return value instanceof Date ? StoredDates.asStored(value, bindingType(entity, path, Date.class)) : value;
    }

    /** The attribute {@code path} names from {@code type}, dotted through joins and embeddables, or {@code null}. */
    private static Attribute<?, ?> attribute(ManagedType<?> type, String path) {
        ManagedType<?> owner = type;
        Attribute<?, ?> found = null;
        for (String segment : path.split("\\.")) {
            if (owner == null) {
                return null;
            }
            try {
                found = owner.getAttribute(segment);
            } catch (IllegalArgumentException e) {
                return null; // rendering the column reports MQ1002
            }
            owner = valueType(found) instanceof ManagedType<?> managed ? managed : null;
        }
        return found;
    }

    /** The type of {@code attribute}'s value, or of its elements where it is a collection. */
    private static Type<?> valueType(Attribute<?, ?> attribute) {
        return attribute instanceof PluralAttribute<?, ?, ?> plural ? plural.getElementType()
                : ((SingularAttribute<?, ?>) attribute).getType();
    }

    /** Whether the two attributes hold one type, a to-one beside a basic attribute counting as its target's id. */
    private static boolean sameType(Attribute<?, ?> a, Attribute<?, ?> b) {
        Class<?> aId = toOneId(a);
        Class<?> bId = toOneId(b);
        if ((aId == null) == (bId == null)) {
            return ColumnField.boxed(a.getJavaType()).equals(ColumnField.boxed(b.getJavaType()));
        }
        return aId != null ? aId.equals(ColumnField.boxed(b.getJavaType()))
                : bId.equals(ColumnField.boxed(a.getJavaType()));
    }

    /** A to-one attribute's boxed target id type, or {@code null} for any other attribute. */
    private static Class<?> toOneId(Attribute<?, ?> attribute) {
        if (attribute instanceof SingularAttribute<?, ?> singular && singular.isAssociation()
                && singular.getType() instanceof IdentifiableType<?> target) {
            return idType(target);
        }
        return null;
    }

    private static String describe(Attribute<?, ?> attribute) {
        return attribute.getJavaType().getSimpleName() + " (" + attribute.getDeclaringType().getJavaType()
                .getSimpleName() + "." + attribute.getName() + ")";
    }
}
