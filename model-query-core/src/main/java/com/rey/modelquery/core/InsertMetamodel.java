package com.rey.modelquery.core;

import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Temporal;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EmbeddableType;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.IdentifiableType;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.PluralAttribute;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.persistence.metamodel.Type;
import java.lang.reflect.AnnotatedElement;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * The checks of an insert definition against the JPA metamodel, which {@code build()} cannot see: an executor runs
 * them on the definition's first execution per factory, before any statement (D-61, D-117).
 */
final class InsertMetamodel {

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
     * {@code name}, an attribute of {@code entity} an insert-select writes, with the target's id attribute appended
     * when it is a to-one: the select copies the id, as {@code checkMappings} lets a to-one take one (R-WRT-27).
     */
    static String toOneIdPath(EntityType<?> entity, String name) {
        if (name.indexOf('.') < 0 && attribute(entity, name) instanceof SingularAttribute<?, ?> singular
                && singular.isAssociation() && singular.getType() instanceof IdentifiableType<?> target
                && target.hasSingleIdAttribute()) {
            return name + "." + singleId(target).getName();
        }
        return name;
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
     * foreign key columns ({@link #checkConflictColumn}, {@link #oneWritesTheOther}).
     */
    static Set<String> columnPaths(EntityType<?> entity, String name) {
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
     * a column of its foreign key, as {@link #checkConflictColumn} checks an assigned one.
     */
    static boolean oneWritesTheOther(String a, String b) {
        return a.equals(b) || a.startsWith(b + ".") || b.startsWith(a + ".");
    }

    /**
     * Checks that {@code column}, which a conflict update assigns, writes a column of {@code entity} where it goes
     * through a to-one: the provider renders any other attribute of the target as the root's own column of that name.
     * A to-one assigned as an entity is written by its mapping, unless its {@code mappedBy} says the target holds the
     * foreign key (R-WRT-34, D-421).
     *
     * @throws ModelQueryDefinitionException {@code MQ1002} for a path below a to-one that {@code lookup} does not
     *     report as a foreign key column, one of the target's id excepted where it cannot tell; {@code MQ1804} for a
     *     to-one assigned by its target's id that {@code lookup} reports is no column of {@code entity}, and for one
     *     assigned as an entity that is the inverse side or whose target the provider always joins
     */
    static void checkConflictColumn(EntityType<?> entity, ColumnField<?, ?, ?> column, ForeignKeyLookup lookup) {
        String name = column.name();
        String root = entity.getJavaType().getSimpleName();
        String toOne = toOneAbove(entity, name);
        if (toOne != null) {
            ForeignKeyLookup.Answer answer = lookup.answer(entity.getJavaType(), name);
            boolean id = columnPaths(entity, toOne).stream().anyMatch(path -> oneWritesTheOther(path, name));
            if (answer == ForeignKeyLookup.Answer.JOINS || answer == ForeignKeyLookup.Answer.UNKNOWN && !id) {
                throw new ModelQueryDefinitionException(MqCode.MQ1002, column + ": doUpdate(...) assigns " + root + "."
                        + name + ", an attribute across the association " + root + "." + toOne + ", and "
                        + (answer == ForeignKeyLookup.Answer.JOINS ? "the provider reports that no foreign key column "
                                + "of " + root + " holds it" : "the provider cannot tell whether a foreign key column "
                                + "of " + root + " holds it")
                        + "; it writes only the stored row's own columns");
            }
            return;
        }
        String mappedBy = mappedBy(attribute(entity, name));
        if (!mappedBy.isEmpty()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, column + ": doUpdate(...) assigns the inverse side "
                    + root + "." + name + ", whose foreign key is " + mappedBy + " of its target; write it there");
        }
        if (!(attribute(entity, name) instanceof SingularAttribute<?, ?> assigned) || !assigned.isAssociation()
                || !idJoins(entity, name, lookup)) {
            return;
        }
        boolean byId = !toOneIdPath(entity, name).equals(name) || !holdsEntity(column, assigned);
        // By its entity a to-one is written by its mapping, whatever it references, unless the provider always joins
        // the target: it then reports the to-one as a column and the id below it as none.
        if (byId || lookup.answer(entity.getJavaType(), name) == ForeignKeyLookup.Answer.LOCAL_COLUMN) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, column + ": doUpdate(...) assigns the to-one " + root
                    + "." + name + (byId ? " by its target's id" : "") + ", but the provider reports that no foreign "
                    + "key column of " + root + " it can write holds " + (byId ? "that id" : "its target's id")
                    + referenced(entity, name, lookup).map(path -> "; assign " + root + "." + path
                            + ", which the foreign key references").orElse(""));
        }
    }

    /**
     * Checks {@code column}, which a conflict update assigns from the row or, where {@code expression}, by an
     * expression over it, when it is a to-one whose foreign key has several columns: the provider can render one
     * column of such a path for all of them. The row's is assigned by {@link #rowPaths} instead (R-WRT-34, D-421).
     *
     * @throws ModelQueryDefinitionException {@code MQ1804} for an expression, and for a foreign key that
     *     {@code lookup} reports does not hold the target's id, which the row's cannot be split into
     */
    static void checkConflictCopy(EntityType<?> entity, ColumnField<?, ?, ?> column, boolean expression,
            ForeignKeyLookup lookup) {
        String name = column.name();
        if (!severalColumns(entity, name) || !toOneIdPath(entity, name).equals(name)) {
            return;
        }
        Set<String> parts = columnPaths(entity, name);
        // Several columns cannot reference a single id, whatever the provider can tell
        boolean split = parts.size() > 1 && !idJoins(entity, name, lookup);
        if (expression || !split) {
            String path = entity.getJavaType().getSimpleName() + ".";
            throw new ModelQueryDefinitionException(MqCode.MQ1804, column + ": doUpdate(...) assigns the to-one " + path
                    + name + ", whose foreign key has several columns, with "
                    + (expression ? "setExpression(...)" : "setFromRow(...)") + "; assign "
                    + (split ? "its attributes one by one, " + parts.stream().map(path::concat)
                            .collect(Collectors.joining(", ")) : "it with set(...) or setNull(...)"));
        }
    }

    /**
     * The paths a conflict update assigns to set {@code name} from the row: {@code name} as {@link #toOneIdPath} has
     * it, or for a to-one whose foreign key has several columns the target's id attributes, as Hibernate 6 renders
     * the first column for each of them. {@link #checkConflictCopy} has refused a foreign key that holds others.
     */
    static List<String> rowPaths(EntityType<?> entity, String name) {
        String path = toOneIdPath(entity, name);
        if (!path.equals(name) || !severalColumns(entity, name)) {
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
    private static boolean severalColumns(EntityType<?> entity, String name) {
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
        var ids = new ArrayList<String>();
        addIdPaths(toOne, attribute(entity, toOne), ids);
        return ids.stream().anyMatch(path -> lookup.answer(entity.getJavaType(), path)
                == ForeignKeyLookup.Answer.JOINS);
    }

    /** Whether {@code column}, on {@code toOne}, holds the target itself, as its class or one it extends, not an id. */
    private static boolean holdsEntity(ColumnField<?, ?, ?> column, SingularAttribute<?, ?> toOne) {
        Class<?> declared = column.attributeType();
        Class<?> target = toOne.getType().getJavaType();
        return declared != Object.class && (declared.isAssignableFrom(target) || target.isAssignableFrom(declared));
    }

    /** The {@code mappedBy} of an inverse {@code @OneToOne}, or an empty string for any other attribute. */
    private static String mappedBy(Attribute<?, ?> attribute) {
        OneToOne toOne = attribute != null && attribute.getJavaMember() instanceof AnnotatedElement member
                ? member.getAnnotation(OneToOne.class) : null;
        return toOne == null ? "" : toOne.mappedBy();
    }

    /** The first attribute of {@code toOne}'s target, by name, that {@code lookup} reports the foreign key holds. */
    private static Optional<String> referenced(EntityType<?> entity, String toOne, ForeignKeyLookup lookup) {
        return ((SingularAttribute<?, ?>) attribute(entity, toOne)).getType() instanceof ManagedType<?> target
                ? target.getSingularAttributes().stream().map(part -> toOne + "." + part.getName()).sorted()
                        .filter(path -> lookup.answer(entity.getJavaType(), path)
                                == ForeignKeyLookup.Answer.LOCAL_COLUMN).findFirst()
                : Optional.empty();
    }

    /** The to-one {@code name} goes through, by its path from {@code entity}, or {@code null} when it ends before. */
    private static String toOneAbove(EntityType<?> entity, String name) {
        for (int dot = name.indexOf('.'); dot > 0; dot = name.indexOf('.', dot + 1)) {
            if (attribute(entity, name.substring(0, dot)) instanceof SingularAttribute<?, ?> singular
                    && singular.isAssociation()) {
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
    static Class<?> storedType(EntityType<?> entity, String path, Class<?> declared) {
        Attribute<?, ?> attribute = attribute(entity, path);
        if (attribute == null || attribute.getJavaType() == null) {
            return declared;
        }
        Class<?> stored = ColumnField.boxed(attribute.getJavaType());
        Temporal temporal = stored == Date.class && attribute.getJavaMember() instanceof AnnotatedElement member
                ? member.getAnnotation(Temporal.class) : null;
        if (temporal != null) {
            stored = switch (temporal.value()) {
                case DATE -> java.sql.Date.class;
                case TIME -> Time.class;
                case TIMESTAMP -> Timestamp.class;
            };
        }
        return ColumnField.reads(declared, stored) ? stored : declared;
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
            Type<?> next = found instanceof PluralAttribute<?, ?, ?> plural ? plural.getElementType()
                    : ((SingularAttribute<?, ?>) found).getType();
            owner = next instanceof ManagedType<?> managed ? managed : null;
        }
        return found;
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
                && singular.getType() instanceof IdentifiableType<?> target && target.getIdType() != null) {
            return ColumnField.boxed(target.getIdType().getJavaType());
        }
        return null;
    }

    private static String describe(Attribute<?, ?> attribute) {
        return attribute.getJavaType().getSimpleName() + " (" + attribute.getDeclaringType().getJavaType()
                .getSimpleName() + "." + attribute.getName() + ")";
    }
}
