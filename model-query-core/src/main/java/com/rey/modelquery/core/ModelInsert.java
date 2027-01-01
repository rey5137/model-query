package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.ParameterExpression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Selection;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.Metamodel;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * An immutable bulk-insert definition: an insert-select, the rows a filter over a source model matches, or an
 * insert-values with a conflict clause. An insert-values without one is a {@link ValuesInsert}, whose keys can be
 * returned. Like a {@link ModelQuery} it holds no Criteria object, and the rows it was given were read once at
 * {@code build()}, so one instance can be shared by any number of threads (INV-9).
 *
 * <p>A bulk insert loads no entity and runs no lifecycle callback, cascade, Bean Validation or Envers audit; the
 * executor's {@code persist} is the write that runs them (R-WRT-24).
 *
 * @param <E> the root entity the rows are written to
 * @param <M> the insert model
 * @implSpec R-WRT-24, R-WRT-26, R-WRT-27, R-WRT-28, R-WRT-34, R-WRT-37, D-60, D-61, D-116, D-117
 */
@CheckReturnValue
@Incubating
public sealed class ModelInsert<E, M> permits ValuesInsert {

    /** The prefix of the parameter names a source select binds its {@code set} constants to. */
    private static final String CONSTANT = "mqConstant";

    private final InsertDraft<E, M> definition;
    private final List<String> conflictKeys;
    /** The attributes a {@code doUpdate} clause assigns itself, or null without one. */
    private final Set<String> ownAssignments;
    /** The {@code set} constants as attribute values, read on first use; a benign race recomputes the same list. */
    private volatile List<Object> constantValues;

    ModelInsert(InsertDraft<E, M> definition) {
        this.definition = definition;
        refuseParams();
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        this.conflictKeys = conflict == null ? List.of() : conflict.keys().stream().map(ColumnField::name).toList();
        ConflictUpdate.Action<E, M> update = conflict == null ? null : conflict.update();
        if (update == null) {
            this.ownAssignments = null;
        } else {
            Set<String> own = new HashSet<>();
            update.fromRow().forEach(column -> own.add(column.name()));
            update.assignments().forEach(assignment -> own.add(assignment.column().name()));
            this.ownAssignments = own;
        }
    }

    /**
     * Starts an insert-select of {@code columns}' rows from {@code source}, the source query model's root: a join
     * {@code TableField} does not compile. Each stage returns a new immutable builder; the order is the mappings and
     * constants, one row choice, then options (D-60).
     *
     * @throws ModelQueryDefinitionException {@code MQ1203} when {@code source} is a join of a root's own type
     */
    public static <M, E, S> SelectStart<E, M> select(InsertColumns<M, E> columns, TableField<S, S> source) {
        return new SelectStart<>(InsertDraft.select(Objects.requireNonNull(columns, "columns"),
                InsertRules.requireRoot(source, "insertFrom")));
    }

    /** The entity the rows are written to. */
    public Class<E> rootEntity() {
        return definition.columns().rootEntity();
    }

    /**
     * {@code MQ1512} for a param the insert's filters read: a write binds none (R-COL-40). A {@code setExpression}
     * that reads one binds a parameter, which {@code MQ1613} refuses at the call, and the conflict arbiter takes plain
     * values only, so {@code MQ1804} refuses one there first (R-WRT-52).
     */
    private void refuseParams() {
        var reads = new ParamReads(rootEntity().getSimpleName() + " insert");
        if (definition.where() != null) {
            ConditionGroup.conditions(definition.where().where()).forEach(reads::condition);
        }
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        if (conflict != null && conflict.update() != null) {
            ConditionGroup.conditions(conflict.update().where()).forEach(reads::condition);
        }
        reads.refuseInWrite();
    }

    void checkTreats(TreatChecks checks) {
        definition.columns().columns().forEach(checks::field);
        definition.constants().forEach(checks::assignment);
        definition.mappings().forEach(mapping -> {
            checks.field(mapping.target());
            checks.field(mapping.source());
        });
        if (definition.source() != null) {
            checks.table(definition.source().key());
        }
        if (definition.where() != null) {
            ConditionGroup.conditions(definition.where().where()).forEach(checks::condition);
        }
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        if (conflict != null) {
            conflict.keys().forEach(checks::field);
            conflict.arbiter().forEach(checks::condition);
            if (conflict.update() != null) {
                conflict.update().fromRow().forEach(checks::field);
                conflict.update().assignments().forEach(checks::assignment);
                ConditionGroup.conditions(conflict.update().where()).forEach(checks::condition);
            }
        }
    }

    /** The insert's {@code chunked(...)} options, or empty without them (R-WRT-28, R-WRT-29). */
    public Optional<ChunkOptions> chunkOptions() {
        return Optional.ofNullable(definition.chunkOptions());
    }

    /** The insert's own {@code persistenceContext(...)}, which wins over the executor's configured mode (D-62). */
    public Optional<PersistenceContextMode> persistenceContext() {
        return Optional.ofNullable(definition.persistenceContext());
    }

    /** The entity an insert-select reads its rows from, or empty for an insert-values. */
    @EngineFacing
    public Optional<Class<?>> sourceEntity() {
        TableField<?, ?> source = definition.source();
        return source == null ? Optional.empty() : Optional.of(source.rootEntity());
    }

    /**
     * Checks the definition against {@code metamodel}, which {@code build()} cannot see (INV-7). An executor calls it
     * on the definition's first execution per {@code EntityManagerFactory}, before any statement (D-61).
     *
     * @throws ModelQueryDefinitionException {@code MQ1802} when the columns and constants write part of the root's
     *     id, or a {@code setExpression} writes any of it; {@code MQ1801} for an insert-select {@code map} or
     *     {@code where} reading a column that is not on the source root, or a {@code map} between attributes of
     *     different types, or a {@code set} of a to-one by its entity; {@code MQ1002} for a column written, or a
     *     conflict key, that the root does not declare or that goes through a collection; {@code MQ1001} for a to-one
     *     written by another type than its target's id; {@code MQ1609} for a {@code setExpression} on a to-one whose
     *     foreign key has several columns;
     *     {@code MQ1804} for a conflict update assigning an id or the {@code @Version} attribute,
     *     or one column twice or that of a key column, as {@code customer} and {@code customer.id} name one, or an
     *     embeddable and its attribute, or by its id a to-one below an embeddable that a type variable declares;
     *     {@code MQ1002} for one assigning, below such an embeddable, a path through a collection, or any
     *     path where no superclass declaration settles the variable;
     *     and {@code MQ1606} for a {@code @Version} of a type it cannot increment, unless {@code keepVersion()}
     *     (R-WRT-26, R-WRT-27, R-WRT-34, R-WRT-53)
     */
    @EngineFacing
    public void checkMetamodel(Metamodel metamodel) {
        EntityType<E> entity = metamodel.entity(rootEntity());
        Set<String> ids = WriteRendering.idNames(entity);
        for (Assignment<?, ?> computed : computed()) {
            if (ids.contains(InsertMetamodel.head(computed.column().name()))) {
                throw new ModelQueryDefinitionException(MqCode.MQ1802, computed.column() + ": setExpression(...) "
                        + "writes " + entity.getJavaType().getSimpleName() + "'s id, which an insert knows before its "
                        + "statement (R-WRT-33); write it from the model or the generator instead");
            }
        }
        InsertMetamodel.writesId(entity, written(), toString());
        // A conflict key and a setFromRow column are among them, as build() checked
        writtenColumns().forEach(column -> {
            InsertMetamodel.checkWritePath(entity, column);
            InsertMetamodel.checkToOneType(entity, column);
            InsertMetamodel.checkKeyAttributes(entity, column);
        });
        computed().forEach(computed -> InsertMetamodel.checkExpressionColumn(entity, computed.column(), false));
        sourceEntity().ifPresent(source -> {
            valueConstants().forEach(constant ->
                    InsertMetamodel.checkSelectedConstant(entity, constant.column()));
            InsertMetamodel.checkMappings(metamodel, entity, source, definition.mappings());
            InsertMetamodel.checkWhere(source, ConditionGroup.conditions(definition.where().where()));
        });
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        if (conflict != null && conflict.update() != null) {
            checkConflictUpdate(metamodel, entity, conflict);
        }
    }

    /**
     * Refuses a {@code setExpression} reading {@code Expr.nextval}, among the insert's values or its conflict update's
     * assignments, where {@code options} render no sequence; an executor calls it before the flush and any statement,
     * so the insert runs nothing (R-WRT-53, INV-5).
     *
     * @throws ModelQueryDefinitionException {@code MQ1509} when one reads a sequence and {@code options} have no
     *     sequence renderer
     */
    @EngineFacing
    public void checkSequences(RenderOptions options) {
        WriteRendering.checkSequences(definition.constants(), options);
        ConflictUpdate.Action<E, M> update = conflictUpdate();
        if (update != null) {
            WriteRendering.checkSequences(update.assignments(), options);
        }
    }

    /**
     * Checks a conflict update against the root's id, {@code @Version} and to-one attributes, which {@code build()}
     * cannot see.
     *
     * @throws ModelQueryDefinitionException {@code MQ1804} or {@code MQ1606}, as {@link #checkMetamodel} states
     */
    private void checkConflictUpdate(Metamodel metamodel, EntityType<E> entity,
            InsertDraft.Conflict<E, M> conflict) {
        Set<String> ids = WriteRendering.idNames(entity);
        Optional<String> version = WriteRendering.version(entity).map(Attribute::getName);
        List<ColumnField<?, ?, ?>> written = conflictAssigned(conflict);
        written.forEach(column -> {
            InsertMetamodel.checkWritePath(entity, column);
            InsertMetamodel.checkToOneType(entity, column);
        });
        InsertMetamodel.checkBelowVariables(metamodel, entity, conflict.update());
        conflict.update().fromRow().forEach(column -> InsertMetamodel.checkKeyAttributes(entity, column));
        conflict.update().assignments().stream().filter(assignment -> !(assignment instanceof Assignment.Null<?, ?>))
                .forEach(assignment -> InsertMetamodel.checkKeyAttributes(entity, assignment.column()));
        for (ColumnField<?, ?, ?> column : written) {
            String name = column.name();
            String head = InsertMetamodel.head(name);
            if (ids.contains(head) || version.filter(head::equals).isPresent()) {
                throw new ModelQueryDefinitionException(MqCode.MQ1804, column + ": doUpdate(...) assigns "
                        + entity.getJavaType().getSimpleName() + "." + head + ", "
                        + (ids.contains(head) ? "an id attribute, which stays as stored"
                                : "the @Version attribute, which the update increments unless keepVersion()"));
            }
        }
        List<ColumnField<?, ?, ?>> twice = InsertMetamodel.writtenTwice(entity, written);
        if (!twice.isEmpty()) {
            throw assignedTwice(twice.get(0), twice.get(1), "its target's id");
        }
        for (ColumnField<?, ?, ?> key : conflictAndIdKeys(conflict)) {
            for (ColumnField<?, ?, ?> column : written) {
                if (!InsertMetamodel.writtenTwice(entity, List.of(key, column)).isEmpty()) {
                    throw assignsKey(column, key);
                }
            }
        }
        if (!conflict.keepVersion()) {
            WriteRendering.version(entity).ifPresent(attribute -> {
                Class<?> type = ColumnField.boxed(attribute.getJavaType());
                if (!ModelUpdate.VERSION_TYPES.contains(type)) {
                    throw new ModelQueryDefinitionException(MqCode.MQ1606, this + ": "
                            + entity.getJavaType().getSimpleName() + "." + attribute.getName() + " is a "
                            + type.getSimpleName() + " @Version, which a conflict update cannot increment; "
                            + "keepVersion() leaves it alone");
                }
            });
        }
    }

    /**
     * Checks a conflict update's assignments through a to-one against the provider's mapping: each writes a foreign
     * key column of the root, or is refused, since the provider would write the root's own column of the same name,
     * unless the provider gives no answer for its destination, when it runs unchecked (D-439). A path past the target's
     * id is then the attribute the foreign key references, so one column with the to-one, which
     * {@link #checkConflictUpdate} could not tell (R-WRT-34, D-421).
     *
     * @throws ModelQueryDefinitionException {@code MQ1002} or {@code MQ1804}, as {@link #checkForeignKeys} states
     */
    void checkConflictForeignKeys(Metamodel metamodel, EntityType<E> entity, ForeignKeyLookup lookup) {
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        List<ColumnField<?, ?, ?>> written = conflictAssigned(conflict);
        boolean conditional = !conflict.update().where().isEmpty();
        var use = ForeignKeyLookup.WriteUse.CONFLICT_SET;
        for (var column : conflict.update().fromRow()) {
            InsertMetamodel.checkConflictColumn(entity, column, lookup, false, false);
            for (String path : InsertMetamodel.rowPaths(entity, column, conditional)) {
                InsertMetamodel.checkDestination(metamodel, entity, column, path, lookup, use);
            }
        }
        for (var assignment : conflict.update().assignments()) {
            var column = assignment.column();
            boolean value = assignment instanceof Assignment.Value<?, ?>;
            boolean clear = assignment instanceof Assignment.Null<?, ?>;
            InsertMetamodel.checkConflictColumn(entity, column, lookup, value, clear);
            if (value || clear) {
                checkValueDestinations(metamodel, entity, column, lookup, use);
            } else {
                InsertMetamodel.checkDestination(metamodel, entity, column, InsertMetamodel.toOneIdPath(entity, column),
                        lookup, use);
            }
        }
        conflict.update().fromRow().forEach(column -> InsertMetamodel.checkConflictCopy(entity, column, false,
                conditional, lookup));
        for (Assignment<?, ?> assignment : conflict.update().assignments()) {
            if (assignment instanceof Assignment.Conflict<?, ?> || assignment instanceof Assignment.Computed<?, ?>) {
                InsertMetamodel.checkConflictCopy(entity, assignment.column(), true, conditional, lookup);
            }
        }
        for (int second = 1; second < written.size(); second++) {
            for (ColumnField<?, ?, ?> first : written.subList(0, second)) {
                if (InsertMetamodel.oneWritesTheOther(first.name(), written.get(second).name())) {
                    throw assignedTwice(first, written.get(second), "the attribute its foreign key references");
                }
            }
        }
        for (ColumnField<?, ?, ?> key : conflictAndIdKeys(conflict)) {
            for (ColumnField<?, ?, ?> column : written) {
                if (InsertMetamodel.oneWritesTheOther(key.name(), column.name())) {
                    throw assignsKey(column, key);
                }
            }
        }
    }

    /** The columns a conflict update assigns, the incoming row's first. */
    private static List<ColumnField<?, ?, ?>> conflictAssigned(InsertDraft.Conflict<?, ?> conflict) {
        var written = new ArrayList<ColumnField<?, ?, ?>>(conflict.update().fromRow());
        conflict.update().assignments().forEach(assignment -> written.add(assignment.column()));
        return written;
    }

    /** The conflict's key columns and the model's own, which a conflict update leaves as stored. */
    private List<ColumnField<?, ?, ?>> conflictAndIdKeys(InsertDraft.Conflict<E, M> conflict) {
        var keys = new ArrayList<ColumnField<?, ?, ?>>(conflict.keys());
        keys.addAll(definition.columns().keyColumns());
        return keys;
    }

    private static ModelQueryDefinitionException assignedTwice(ColumnField<?, ?, ?> first,
            ColumnField<?, ?, ?> second, String part) {
        return new ModelQueryDefinitionException(MqCode.MQ1804, first + " and " + second + ": doUpdate(...) assigns "
                + "one column twice, as a to-one and " + part + " do, or an embeddable and its attribute; assign it "
                + "through one of them");
    }

    private static ModelQueryDefinitionException assignsKey(ColumnField<?, ?, ?> column, ColumnField<?, ?, ?> key) {
        return new ModelQueryDefinitionException(MqCode.MQ1804, column + ": doUpdate(...) assigns a column that the "
                + "key column " + key + " names too; the conflict key and the id stay as stored");
    }

    /**
     * Whether the columns and constants write the root's whole id, which the executor holds against the root's
     * generator (R-WRT-26).
     *
     * @throws ModelQueryDefinitionException {@code MQ1802} when they write part of it, as {@link #checkMetamodel}
     */
    @EngineFacing
    public boolean writesId(Metamodel metamodel) {
        return InsertMetamodel.writesId(metamodel.entity(rootEntity()), written(), toString());
    }

    /**
     * The attributes an insert-select writes, in the order {@link #buildSelect} selects their values: each column of
     * the model's {@code InsertColumns}, then each {@code setExpression} value, then each {@code set} constant. A
     * to-one attribute, which a column writes by id, is named with its target's id attribute below it
     * ({@code customer.id}): the select copies an id, never an entity (R-WRT-27). A {@code set} constant of a to-one by
     * a composite id is each attribute of the key.
     *
     * @throws IllegalStateException for an insert-values
     */
    @EngineFacing
    public List<String> selectedAttributes(Metamodel metamodel) {
        requireSource();
        EntityType<E> entity = metamodel.entity(rootEntity());
        var paths = new ArrayList<String>();
        definition.columns().columns().forEach(column -> paths.add(InsertMetamodel.toOneIdPath(entity, column)));
        computed().forEach(computed -> paths.add(InsertMetamodel.toOneIdPath(entity, computed.column())));
        constantParts(entity).forEach(constant -> paths.add(constant.part().path()));
        return paths;
    }

    /**
     * The attributes an insert-values writes, in the order of each row of {@link #valueRows}: each column of the
     * model's {@code InsertColumns}, then each {@code set} constant; a {@code setExpression} value is not among them
     * but in {@link #computedValues}. A to-one attribute is named with its target's id attribute below it
     * ({@code customer.id}), so a row writes the id, as an insert-select does (R-WRT-30); one by a composite id is
     * each attribute of the key, so the names are the values each row binds.
     *
     * @throws IllegalStateException for an insert-select
     */
    @EngineFacing
    public List<String> valueAttributes(Metamodel metamodel) {
        requireValues();
        EntityType<E> entity = metamodel.entity(rootEntity());
        var paths = new ArrayList<String>();
        columnParts(entity).forEach(parts -> parts.forEach(part -> paths.add(part.path())));
        constantParts(entity).forEach(constant -> paths.add(constant.part().path()));
        return paths;
    }

    /**
     * The {@code setExpression} values of an insert-values, by the attribute each writes, named as in
     * {@link #valueAttributes}, in the order set: each a factory of the expression, rendered against the given
     * builder with {@code options}, which reads no column and binds nothing. The provider calls each once per row, so
     * no Criteria node is shared between rows and a sequence gives each row its own value (R-WRT-53, R-VND-14).
     *
     * @throws IllegalStateException for an insert-select
     */
    @EngineFacing
    public Map<String, Function<CriteriaBuilder, Expression<?>>> computedValues(Metamodel metamodel,
            RenderOptions options) {
        requireValues();
        Objects.requireNonNull(options, "options");
        EntityType<E> entity = metamodel.entity(rootEntity());
        var values = new LinkedHashMap<String, Function<CriteriaBuilder, Expression<?>>>();
        for (Assignment.Computed<?, ?> computed : computed()) {
            ExpressionField<?, ?> value = computed.value();
            values.put(InsertMetamodel.toOneIdPath(entity, computed.column()),
                    cb -> value.expression(JoinContext.rootless(cb, options)));
        }
        return Collections.unmodifiableMap(values);
    }

    /**
     * The number of rows an insert-values writes, read at {@code build()} (R-WRT-29).
     *
     * @throws IllegalStateException for an insert-select
     */
    @EngineFacing
    public int rowCount() {
        return requireValues().size();
    }

    /**
     * Rows {@code from} (inclusive) to {@code to} (exclusive) of an insert-values, each a new list of attribute values
     * in the order of {@link #valueAttributes}: each model value passed through its column's converter, a
     * {@code null} kept, then each {@code set} constant's value likewise (R-WRT-25, R-WRT-30). A composite id of a
     * to-one is split into its attributes, each {@code null} for a {@code null} key. The rows {@code build()} read are
     * not changed.
     *
     * @throws IllegalStateException for an insert-select
     * @throws IndexOutOfBoundsException for a range outside {@code 0} to {@link #rowCount()}
     */
    @EngineFacing
    public List<List<Object>> valueRows(Metamodel metamodel, int from, int to) {
        List<List<Object>> read = requireValues().subList(from, to);
        EntityType<E> entity = metamodel.entity(rootEntity());
        List<List<KeyPart>> parts = columnParts(entity);
        List<Object> constants = constantParts(entity).stream()
                .map(part -> InsertMetamodel.storedValue(entity, part.part().path(), part.value()))
                .collect(Collectors.toCollection(ArrayList::new));
        InsertColumns<M, E> columns = definition.columns();
        var rows = new ArrayList<List<Object>>(read.size());
        for (List<Object> row : read) {
            var values = new ArrayList<Object>();
            List<Object> attributes = columns.toAttributes(row);
            for (int c = 0; c < attributes.size(); c++) {
                for (KeyPart part : parts.get(c)) {
                    values.add(InsertMetamodel.storedValue(entity, part.path(), part.of(attributes.get(c))));
                }
            }
            values.addAll(constants);
            rows.add(values);
        }
        return rows;
    }

    /** The attributes each column writes, in column order. */
    private List<List<KeyPart>> columnParts(EntityType<E> entity) {
        return definition.columns().columns().stream()
                .map(column -> InsertMetamodel.writtenParts(entity, column)).toList();
    }

    /** One attribute a {@code set} constant on {@code column} writes, and its value. */
    private record ConstantPart(ColumnField<?, ?, ?> column, KeyPart part, Object value) {}

    /** The attributes the {@code set} constants write, in the order set. */
    private List<ConstantPart> constantParts(EntityType<E> entity) {
        List<Assignment.Value<?, ?>> constants = valueConstants();
        List<Object> values = constantValues();
        var parts = new ArrayList<ConstantPart>();
        for (int c = 0; c < constants.size(); c++) {
            ColumnField<?, ?, ?> column = constants.get(c).column();
            for (KeyPart part : InsertMetamodel.writtenParts(entity, column)) {
                parts.add(new ConstantPart(column, part, part.of(values.get(c))));
            }
        }
        return parts;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private List<Object> constantValues() {
        List<Object> values = constantValues;
        if (values == null) {
            var converted = new ArrayList<>();
            for (Assignment.Value<?, ?> value : valueConstants()) {
                converted.add(((ColumnField) value.column()).toAttribute(value.value()));
            }
            values = constantValues = Collections.unmodifiableList(converted);
        }
        return values;
    }

    /**
     * The source root's id as a key of plain attribute columns, which a chunked insert-select pages over: the
     * {@code @Id}, the components of an {@code @EmbeddedId}, or the {@code @IdClass} attributes by name (R-WRT-28).
     *
     * @throws IllegalStateException for an insert-values
     */
    @EngineFacing
    public PrimaryKey<Object, ?> sourceKey(Metamodel metamodel) {
        return InsertMetamodel.idKey(metamodel.entity(requireSource().rootEntity()), requireSource());
    }

    /**
     * Renders the source select of an insert-select: from the source root, each {@code map}'s source column in the
     * order of {@link #selectedAttributes}, then each {@code setExpression} value, evaluated once per source row
     * (R-WRT-53), then each {@code set} constant as a named parameter
     * ({@link #selectParameters}), with the {@code where} rendered as a read renders it, joins included. Duplicates
     * from a to-many join stay: the insert writes the rows the equivalent read returns (R-WRT-27, R-WRT-28). The
     * returned query maps no model. A constant's parameter is typed as its target attribute's {@code metamodel}
     * type where that is the stored type of a {@code java.util.Date} column (D-122), so its type matches the
     * attribute's.
     *
     * @throws IllegalStateException for an insert-values
     */
    @EngineFacing
    public BuiltQuery<M> buildSelect(CriteriaBuilder cb, RenderOptions options, Metamodel metamodel) {
        return select(cb, options, metamodel, null, null);
    }

    /**
     * As {@link #buildSelect(CriteriaBuilder, RenderOptions, Metamodel)}, narrowed to the source rows whose
     * {@code key}, the {@link #sourceKey}, is one of {@code keys}: one chunk of a chunked insert-select (R-WRT-28).
     *
     * @throws IllegalArgumentException for empty {@code keys}, which would leave the rows unchosen
     */
    @EngineFacing
    public BuiltQuery<M> buildSelect(CriteriaBuilder cb, RenderOptions options, Metamodel metamodel,
            PrimaryKey<Object, ?> key, List<?> keys) {
        return select(cb, options, metamodel, Objects.requireNonNull(key, "key"), WriteRendering.selectedKeys(keys));
    }

    /**
     * Renders the key select of a chunked insert-select: the {@code key} columns, the {@link #sourceKey}, of the
     * source rows the {@code where} chooses, rendered as a read renders it, with no order. An executor adds the keyset
     * order, the cursor, the row limit and any lock (R-WRT-17, R-WRT-28).
     */
    @EngineFacing
    public BuiltQuery<Object> buildKeySelect(CriteriaBuilder cb, RenderOptions options, PrimaryKey<Object, ?> key) {
        Class<?> source = requireSource().rootEntity();
        return WriteRendering.keySelect(null, definition.where().where(), Objects.requireNonNull(key, "key"), source,
                cb, options, toString(), false);
    }

    /**
     * The values of the {@code set} constants, by the name of the parameter {@link #buildSelect} renders each as: each
     * value passed through its column's converter, a to-one's the target id, a composite one attribute by attribute, in
     * the order of the attributes they are written to. The executor hands them to the provider's insert, which binds
     * each as its attribute's type (R-WRT-14, R-WRT-25, R-WRT-30).
     *
     * @throws IllegalStateException for an insert-values
     */
    @EngineFacing
    public Map<String, Object> selectParameters(Metamodel metamodel) {
        requireSource();
        var parameters = new LinkedHashMap<String, Object>();
        constantParts(metamodel.entity(rootEntity())).forEach(constant ->
                parameters.put(CONSTANT + parameters.size(), constant.value()));
        return Collections.unmodifiableMap(parameters);
    }

    /**
     * The attributes the conflict clause detects a conflict on, as its columns name them, in the order named; empty
     * without a clause (R-WRT-34).
     */
    @EngineFacing
    public List<String> conflictKeys() {
        return conflictKeys;
    }

    /** Whether the definition has a conflict clause at all: {@code onConflict(...)} or {@code onConstraint(...)}. */
    @EngineFacing
    public boolean hasConflict() {
        return definition.conflict() != null;
    }

    /**
     * The unique constraint or index {@code onConstraint(name)} names, or empty without it (R-WRT-52). Its key columns
     * are unknown to the engine, so only the provider checks them.
     */
    @EngineFacing
    public Optional<String> conflictConstraint() {
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        return conflict == null ? Optional.empty() : Optional.ofNullable(conflict.constraint());
    }

    /**
     * The arbiter predicate of the conflict target, in order, or empty without one (R-WRT-52). A partial unique
     * index's predicate: the conflict is detected only on the rows it holds, so PostgreSQL gets it as literals.
     */
    @EngineFacing
    public List<Condition> conflictArbiter() {
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        return conflict == null ? List.of() : conflict.arbiter();
    }

    /** Whether the conflict clause skips a conflicting row, {@code doNothing()}; false without a clause. */
    @EngineFacing
    public boolean conflictSkips() {
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        return conflict != null && conflict.update() == null;
    }

    /** Whether the conflict clause accepts the vendor's any-unique-key detection, {@code anyUniqueKey()} (R-WRT-36). */
    @EngineFacing
    public boolean conflictAnyUniqueKey() {
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        return conflict != null && conflict.anyUniqueKey();
    }

    /**
     * Renders the conflict update of a {@code doUpdate} clause: each {@code setFromRow} column as {@code excluded}'s
     * attribute, each {@code set} as a {@code value} the provider binds as the attribute's type and each
     * {@code setNull} as a {@code null} value bound likewise, each {@code setExpression} value of R-WRT-53 as an
     * {@code expression} written only for the rows the update writes, in the order assigned, and the root's
     * {@code @Version} increment unless {@code keepVersion()}; an assignment to a column the {@code where} reads comes
     * after the others, since MySQL renders the {@code where} into each assignment and reads the columns earlier
     * assignments wrote. A to-one attribute is written by its target's id ({@code customer.id}), as the rows are, a
     * composite id and one whose foreign key has several columns from the incoming row by an assignment to each id
     * attribute. Then each of {@code written}, the engine's write assignments, as a {@code value}, unless the clause
     * assigns its attribute itself (R-WRT-49). Returns the {@code where} over the stored row, {@code target}, or empty
     * without one or when every filter was skipped (R-WRT-13, R-WRT-34, R-WRT-35). Under inline value handling the
     * {@code where}'s values are statement parameters, each passed to {@code parameter} with its value for the executor
     * to bind on the statement that renders them (R-FLT-08). Each {@code setExpression} function is called once per
     * statement. The mapping has already been checked before the flush (R-WRT-57).
     *
     * @param written attribute values by attribute path, dotted through embeddables, in the order to assign them
     * @throws IllegalStateException without a {@code doUpdate} clause
     */
    @EngineFacing
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Optional<Predicate> buildConflictUpdate(Root<E> target, Root<E> excluded, CriteriaBuilder cb,
            RenderOptions options, Map<String, ?> written, BiConsumer<Path<?>, Object> value,
            BiConsumer<Path<?>, Expression<?>> expression, BiConsumer<ParameterExpression<?>, Object> parameter) {
        Objects.requireNonNull(written, "written");
        ConflictUpdate.Action<E, M> update = conflictUpdate();
        if (update == null) {
            throw new IllegalStateException(this + ": no doUpdate(...) clause to render");
        }
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        EntityType<E> entity = target.getModel();
        Set<String> read = conflictWhereReads(conflict);
        var first = new ArrayList<Runnable>();
        var last = new ArrayList<Runnable>();
        // A setExpression assignment renders before the others (R-WRT-13): it reads the stored row as the insert left
        // it, not as the earlier assignments rewrote it.
        for (Assignment<?, ?> assignment : conflict.update().assignments()) {
            if (assignment instanceof Assignment.Conflict<?, ?> conflictAssignment) {
                String name = InsertMetamodel.toOneIdPath(entity, conflictAssignment.column());
                Path stored = (Path) path(target, name);
                Path incoming = (Path) path(excluded, name);
                Expression<?> rendered = conflictAssignment.expression().apply(stored, incoming, cb);
                (reads(name, read) ? last : first).add(() -> expression.accept(stored, rendered));
            } else if (assignment instanceof Assignment.Computed<?, ?> computed) {
                // Reads no column, so the context's root is never resolved; evaluated only for the rows the update
                // writes (R-WRT-53).
                String name = InsertMetamodel.toOneIdPath(entity, computed.column());
                Path<?> stored = path(target, name);
                Expression<?> rendered = computed.value().expression(JoinContext.of(target, cb, null, options));
                (reads(name, read) ? last : first).add(() -> expression.accept(stored, rendered));
            }
        }
        boolean conditional = !conflict.update().where().isEmpty();
        for (ColumnField<M, E, ?> column : conflict.update().fromRow()) {
            for (String path : InsertMetamodel.rowPaths(entity, column, conditional)) {
                (reads(path, read) ? last : first).add(() -> expression.accept(path(target, path),
                        path(excluded, path)));
            }
        }
        for (Assignment<?, ?> assignment : conflict.update().assignments()) {
            if (assignment instanceof Assignment.Conflict<?, ?> || assignment instanceof Assignment.Computed<?, ?>) {
                continue;
            }
            ColumnField column = assignment.column();
            // A setNull binds a null as the attribute's type: a NULL literal typed by its Java class fails for a
            // converted class, which the provider does not know as a type.
            Object assignedValue = assignment instanceof Assignment.Value<?, ?> assigned
                    ? column.toAttribute(assigned.value()) : null;
            for (KeyPart part : InsertMetamodel.writtenParts(entity, column)) {
                Path<?> path = path(target, part.path());
                Object bound = InsertMetamodel.storedValue(entity, part.path(), part.of(assignedValue));
                (reads(part.path(), read) ? last : first).add(() -> value.accept(path, bound));
            }
        }
        for (String attribute : addedAssignments(written.keySet())) {
            Path<?> path = path(target, attribute);
            Object bound = written.get(attribute);
            (reads(attribute, read) ? last : first).add(() -> value.accept(path, bound));
        }
        if (!conflict.keepVersion()) {
            WriteRendering.version(entity).ifPresent(version -> {
                Path<?> path = target.get(version.getName());
                Object next = ModelUpdate.nextVersion(path, cb);
                (reads(version.getName(), read) ? last : first).add(next instanceof Expression<?> increment
                        ? () -> expression.accept(path, increment) : () -> value.accept(path, next));
            });
        }
        first.forEach(Runnable::run);
        last.forEach(Runnable::run);
        JoinContext whereContext = JoinContext.of(target, cb, null, options);
        List<Predicate> where = ConditionGroup.toPredicates(conflict.update().where(), whereContext);
        // Under inline value handling every filter value is a parameter (R-FLT-08), so the refusal reads a render
        // under the default setting, on a root of its own, where only an Expr.value or an op's value form is one.
        JoinContext checked = whereContext;
        if (options.inlinesValues() && !where.isEmpty()) {
            checked = JoinContext.of(cb.createCriteriaUpdate(rootEntity()).from(rootEntity()), cb, null,
                    options.withInlinesValues(false));
            ConditionGroup.toPredicates(conflict.update().where(), checked);
        }
        if (!checked.statementParameters().isEmpty()) {
            // The provider renders the conflict clause itself, so a bound argument of the user's own is refused
            // there (R-COL-26). A value-form op binds its value as one, so it is named rather than Expr.value
            // (R-WRT-34).
            String bound = valueFormOperator(ConditionGroup.conditions(conflict.update().where()))
                    .map(operator -> "op(" + operator.name() + ")").orElse("Expr.value");
            throw new ModelQueryDefinitionException(MqCode.MQ1804, "doUpdate(...).where(...) with " + bound + ": the "
                    + "conflict action's where renders inside the provider's insert, where a bound argument cannot be "
                    + "set; use Expr.constant, a plain value or an op's field form");
        }
        whereContext.statementParameters().forEach(parameter);
        return where.isEmpty() ? Optional.empty() : Optional.of(ConditionGroup.and(cb, where));
    }

    /** The first operator in {@code conditions} applied in value form, whose value is a bound parameter. */
    private static Optional<FilterOperator<?, ?>> valueFormOperator(List<Condition> conditions) {
        for (Condition condition : conditions) {
            if (condition.kind() == Condition.Kind.OPERATOR && condition.right().isEmpty()) {
                return condition.operator();
            }
            Optional<FilterOperator<?, ?>> nested = valueFormOperator(condition.children());
            if (nested.isPresent()) {
                return nested;
            }
        }
        return Optional.empty();
    }

    /**
     * Checks that each to-one the insert writes has its value in the root's foreign key, and that each one an
     * insert-select copies by its entity, or in an embeddable, comes from a foreign key that references the same
     * attributes (D-422, D-423).
     *
     * @param source the entity an insert-select reads, or {@code null} for an insert-values
     * @throws ModelQueryDefinitionException {@code MQ1801}, as {@link #checkForeignKeys} states
     */
    private void checkWrittenForeignKeys(Metamodel metamodel, EntityType<E> entity, EntityType<?> source,
            ForeignKeyLookup lookup, Runnable checkCopies) {
        writtenColumns().forEach(column -> InsertMetamodel.checkInsertColumn(entity, column, lookup,
                () -> hasValue(column)));
        var use = ForeignKeyLookup.WriteUse.INSERT;
        for (var column : definition.columns().columns()) {
            if (source == null) {
                // No value stores nothing in the wrong column, whatever the path (D-439).
                if (hasValue(column) || InsertMetamodel.isToOne(entity, column.name())) {
                    checkValueDestinations(metamodel, entity, column, lookup, use);
                }
            } else {
                InsertMetamodel.checkDestination(metamodel, entity, column, InsertMetamodel.toOneIdPath(entity, column),
                        lookup, use);
            }
        }
        for (var value : computed()) {
            var column = value.column();
            InsertMetamodel.checkDestination(metamodel, entity, column, InsertMetamodel.toOneIdPath(entity, column),
                    lookup, use);
        }
        valueConstants().forEach(value -> checkValueDestinations(metamodel, entity, value.column(), lookup, use));
        if (source != null) {
            definition.mappings().forEach(mapping ->
                    InsertMetamodel.checkCopiedForeignKey(entity, source, mapping, lookup));
        }
        checkCopies.run();
        if (source == null) {
            definition.columns().columns().forEach(column ->
                    InsertMetamodel.pairValue(entity, column, lookup, MqCode.MQ1801, () -> hasValue(column)));
        }
        valueConstants().forEach(value ->
                InsertMetamodel.pairValue(entity, value.column(), lookup, MqCode.MQ1801, () -> true));
    }

    private static void checkValueDestinations(Metamodel metamodel, EntityType<?> entity,
            ColumnField<?, ?, ?> column, ForeignKeyLookup lookup, ForeignKeyLookup.WriteUse use) {
        for (KeyPart part : InsertMetamodel.writtenParts(entity, column)) {
            InsertMetamodel.checkDestination(metamodel, entity, column, part.path(), lookup, use);
        }
    }

    /** Only scan rows for a mapping that needs a non-null instance to supply referenced attributes. */
    private boolean hasValue(ColumnField<?, ?, ?> column) {
        int index = definition.columns().columns().indexOf(column);
        return index < 0 || definition.source() != null
                || requireValues().stream().anyMatch(row -> row.get(index) != null);
    }

    /**
     * Checks that each to-one the insert writes takes its value in the root's foreign key (D-422), that each assignment
     * of the {@code doUpdate} clause through a to-one writes a foreign key column of the root (D-421), and that each
     * to-one column its {@code where} reads by its id, which the conflict action renders as the foreign-key column,
     * takes no join, as {@link ModelUpdate#checkForeignKeys} does. A path through a to-one for which the provider
     * gives no destination runs, and can write another column of the root (D-439). Call it once per factory, before any
     * statement (D-136).
     *
     * @throws ModelQueryDefinitionException {@code MQ1801} for a column, a {@code set} or a {@code setExpression} of a
     *     to-one by its target's id that {@code lookup} reports the root's foreign key does not hold, for one by its
     *     entity whose target the provider joins, and for a {@code map} of a to-one by its entity, or of an
     *     embeddable that holds one, whose keys fail the reference check (R-WRT-27, D-438), or by
     *     its entity from one whose target the provider joins, and for a to-one past another to-one by a value
     *     that is no entity of it, or by its entity in an insert-select (D-439); {@code MQ1002} for a conflict
     *     update's assignment through a to-one that {@code lookup} reports misses its key slot, or of a value that
     *     is no entity to one past a to-one that takes a join (D-439);
     *     {@code MQ1804} for a joined entity part of a local key or for one to a to-one by its
     *     target's id that {@code lookup} reports is not so held, or for a to-one and the attribute its foreign key
     *     references, both assigned, or one a key column and the other assigned, or a {@code setExpression} on a to-one
     *     with several columns outside the root embedded-id path, a {@code setFromRow} of one whose columns do
     *     not hold the target's id, or either that or a
     *     {@code setExpression} where {@code lookup} reports that one expression does not write the whole key, or any
     *     assignment of a whole key that it reports would land in one member of a document (R-WRT-57);
     *     {@code MQ1004} naming the first column the {@code where} reads that {@code lookup} does not report
     * @implSpec R-COL-29, R-WRT-27, R-WRT-30, R-WRT-34
     */
    @EngineFacing
    public void checkForeignKeys(CriteriaBuilder cb, RenderOptions options, Metamodel metamodel,
            ForeignKeyLookup lookup) {
        Objects.requireNonNull(cb, "cb");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(metamodel, "metamodel");
        Objects.requireNonNull(lookup, "lookup");
        Root<E> scratch = cb.createCriteriaUpdate(rootEntity()).from(rootEntity());
        ConflictUpdate.Action<E, M> update = conflictUpdate();
        if (update != null) {
            // Before the insert's own columns: its MQ1804 also names what the clause can assign instead
            checkConflictForeignKeys(metamodel, scratch.getModel(), lookup);
            if (!update.where().isEmpty()) {
                JoinContext ctx = JoinContext.of(scratch, cb, null, options); // as buildConflictUpdate renders it
                ConditionGroup.toPredicates(update.where(), ctx);
                WriteRendering.checkForeignKeys(ctx, lookup);
            }
        }
        checkWrittenForeignKeys(metamodel, scratch.getModel(), sourceEntity().<EntityType<?>>map(source ->
                cb.createQuery().from(source).getModel()).orElse(null), lookup, () -> {
                    if (update != null) {
                        checkCopies(scratch, update, lookup, cb, options);
                    }
                });
        if (update != null) {
            for (var assignment : update.assignments()) {
                if (assignment instanceof Assignment.Value<?, ?> || assignment instanceof Assignment.Null<?, ?>) {
                    InsertMetamodel.pairValue(scratch.getModel(), assignment.column(), lookup, MqCode.MQ1804,
                            () -> assignment instanceof Assignment.Value<?, ?>);
                }
            }
        }
    }

    /** The columns and assignments worth visiting. This plan holds neither the definition nor the metamodel. */
    @EngineFacing
    public static final class ValueColumns {
        private final Map<Integer, List<InsertMetamodel.EntityValue>> columns = new LinkedHashMap<>();
        private final Map<Integer, List<InsertMetamodel.EntityValue>> constants = new LinkedHashMap<>();
        private final Map<Integer, List<InsertMetamodel.EntityValue>> conflictValues = new LinkedHashMap<>();

        private ValueColumns() {}
    }

    /** Plan the value walks once per definition and factory. */
    @EngineFacing
    public ValueColumns valueColumns(Metamodel model, ForeignKeyLookup lookup) {
        var plan = new ValueColumns();
        EntityType<E> entity = model.entity(rootEntity());
        List<Class<?>> types = InsertMetamodel.entityTypes(model);
        if (sourceEntity().isEmpty() && rowCount() > 0) {
            var columns = definition.columns().columns();
            for (int i = 0; i < columns.size(); i++) {
                var parts = InsertMetamodel.entities(model, entity, columns.get(i), MqCode.MQ1801, lookup, types,
                        false);
                if (!parts.isEmpty()) {
                    plan.columns.put(i, parts);
                }
            }
        }
        var constants = valueConstants();
        for (int i = 0; i < constants.size(); i++) {
            var parts = InsertMetamodel.entities(model, entity, constants.get(i).column(), MqCode.MQ1801, lookup,
                    types, sourceEntity().isPresent());
            if (!parts.isEmpty()) {
                plan.constants.put(i, parts);
            }
        }
        if (conflictUpdate() != null) {
            var assignments = conflictUpdate().assignments();
            for (int i = 0; i < assignments.size(); i++) {
                var assignment = assignments.get(i);
                if (assignment instanceof Assignment.Value<?, ?> value) {
                    var parts = InsertMetamodel.entities(model, entity, value.column(), MqCode.MQ1804, lookup, types,
                            false);
                    if (!parts.isEmpty()) {
                        plan.conflictValues.put(i, parts);
                    }
                }
            }
        }
        return plan;
    }

    /** Preflight every affected value before the first chunk. Most keys need no row access at all. */
    @EngineFacing
    public void checkForeignKeyValues(EntityManager em, ValueColumns plan, ForeignKeyValues values) {
        plan.columns.forEach((index, parts) -> {
            var column = definition.columns().columns().get(index);
            for (var row : requireValues()) {
                if (row.get(index) != null) {
                    Object supplied = attributeValue(column, row.get(index));
                    for (var part : parts) {
                        part.check(em, column, supplied, MqCode.MQ1801, values);
                    }
                }
            }
        });
        var constants = valueConstants();
        plan.constants.forEach((index, parts) -> {
            var column = constants.get(index).column();
            Object supplied = constantValues().get(index);
            for (var part : parts) {
                part.check(em, column, supplied, MqCode.MQ1801, values);
            }
        });
        if (conflictUpdate() != null) {
            var assignments = conflictUpdate().assignments();
            plan.conflictValues.forEach((index, parts) -> {
                var value = (Assignment.Value<?, ?>) assignments.get(index);
                var column = value.column();
                Object supplied = attributeValue(column, value.value());
                for (var part : parts) {
                    part.check(em, column, supplied, MqCode.MQ1804, values);
                }
            });
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Object attributeValue(ColumnField column, Object value) {
        return column.toAttribute(value);
    }

    private void checkCopies(Root<E> scratch, ConflictUpdate.Action<E, M> update, ForeignKeyLookup lookup,
            CriteriaBuilder cb, RenderOptions options) {
        try {
            checkCopyWidths(scratch, update, lookup);
        } catch (ModelQueryDefinitionException refusal) {
            // Keep expression errors anywhere in the assignment list ahead of this new refusal (D-433).
            for (var computed : computed()) {
                computed.value().expression(JoinContext.rootless(cb, options));
            }
            buildConflictUpdate(scratch, cb.createQuery().from(rootEntity()), cb, options, Map.of(),
                    (p, v) -> {}, (p, e) -> {}, (p, v) -> {});
            throw refusal;
        }
    }

    /** What the provider does with each assignment, before the flush or a sequence draw. */
    private void checkCopyWidths(Root<E> root, ConflictUpdate.Action<E, M> update, ForeignKeyLookup lookup) {
        EntityType<E> entity = root.getModel();
        for (var column : update.fromRow()) {
            for (String path : InsertMetamodel.rowPaths(entity, column, !update.where().isEmpty())) {
                InsertMetamodel.checkCopy(entity, column, path, path(root, path).getModel(),
                        InsertMetamodel.Copy.FROM_ROW, lookup);
            }
        }
        for (var assignment : update.assignments()) {
            if (assignment instanceof Assignment.Conflict<?, ?> || assignment instanceof Assignment.Computed<?, ?>) {
                var column = assignment.column();
                String name = InsertMetamodel.toOneIdPath(entity, column);
                InsertMetamodel.checkCopy(entity, column, name, path(root, name).getModel(),
                        InsertMetamodel.Copy.EXPRESSION, lookup);
            }
        }
    }

    /**
     * The assignments of a {@code doUpdate} clause that write a column its {@code where} reads, each by the name it
     * assigns with the columns it writes, the root's {@code @Version} included unless {@code keepVersion()}, in the
     * order assigned; empty for {@code doNothing()}, without a clause or without a {@code where}, the attributes of
     * {@code written} the clause does not assign included, as {@link #buildConflictUpdate} assigns them. An assignment
     * of several columns, as of a to-one whose foreign key has several or of an embeddable, has each of them, read or
     * not, since MySQL writes them one after another (D-420): by its path, or by its {@code @JoinColumn} name where the
     * foreign key references other attributes than a single id (D-421). Two or more columns in all are refused unless
     * the executor's configuration allows them on a vendor whose {@code where} reads the stored row (R-WRT-34,
     * R-WRT-49, D-117).
     *
     * @param written the attribute paths of the engine's write assignments
     */
    @EngineFacing
    public Map<String, List<String>> conflictWhereReadsAssigned(Metamodel metamodel, Collection<String> written,
            ForeignKeyLookup lookup) {
        ConflictUpdate.Action<E, M> update = conflictUpdate();
        if (update == null) {
            return Map.of();
        }
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        EntityType<E> entity = metamodel.entity(rootEntity());
        Set<String> read = conflictWhereReads(conflict);
        var assigned = new ArrayList<String>();
        conflict.update().fromRow().forEach(column -> assigned.add(column.name()));
        conflict.update().assignments().forEach(assignment -> assigned.add(assignment.column().name()));
        assigned.addAll(addedAssignments(written));
        if (!conflict.keepVersion()) {
            WriteRendering.version(entity).ifPresent(version -> assigned.add(version.getName()));
        }
        var shared = new LinkedHashMap<String, List<String>>();
        for (String name : assigned) {
            if (reads(name, read)) {
                // One assignment of several columns writes them one after another, as several assignments do
                var paths = InsertMetamodel.assignedColumns(entity, name);
                var reported = lookup.mapping(rootEntity(), name).filter(ForeignKeyMapping::hasColumnCount);
                int count = reported.isPresent() ? reported.get().columnCount()
                        : paths.size() == 1 ? InsertMetamodel.reportedWidth(entity, name, lookup) : paths.size();
                shared.put(name, count == paths.size() ? paths : Collections.nCopies(count, name));
            }
        }
        return shared;
    }

    /** Whether {@code read}, the names {@link #conflictWhereReads} returns, hold a column {@code name} writes. */
    private static boolean reads(String name, Set<String> read) {
        return read.stream().anyMatch(column -> InsertMetamodel.oneWritesTheOther(column, name));
    }

    /** The names of the root columns a conflict update's {@code where} reads. */
    private static Set<String> conflictWhereReads(InsertDraft.Conflict<?, ?> conflict) {
        Set<String> read = new HashSet<>();
        conflictWhereColumns(ConditionGroup.conditions(conflict.update().where()), read);
        return read;
    }

    /** Adds the names of the root columns {@code conditions} read, through expressions and groups, to {@code read}. */
    private static void conflictWhereColumns(List<Condition> conditions, Set<String> read) {
        for (Condition condition : conditions) {
            condition.column().ifPresent(field -> whereColumn(field, read));
            condition.right().ifPresent(field -> whereColumn(field, read));
            condition.operands().forEach(field -> whereColumn(field, read));
            conflictWhereColumns(condition.children(), read);
        }
    }

    private static void whereColumn(SelectField<?, ?> field, Set<String> read) {
        if (field instanceof ExpressionField<?, ?> expression) {
            expression.columns().forEach(column -> read.add(column.name()));
        } else if (field instanceof ColumnField<?, ?, ?> column) {
            read.add(column.name());
        }
    }

    /**
     * The most binds the conflict clause adds to a statement, besides its rows: the {@code where}'s values once per
     * assignment and once more, since MySQL renders it as a {@code CASE} in each assignment, plus each {@code set} or
     * {@code setNull} value, each of {@code written} the clause does not assign and the version increment; 0 for
     * {@code doNothing()} or without a clause (R-WRT-29, R-WRT-49, D-80). An assignment of several columns, as of a
     * to-one by a composite id, counts once for each.
     *
     * @param written the attribute paths of the engine's write assignments
     */
    @EngineFacing
    public int conflictBinds(Metamodel metamodel, Collection<String> written) {
        return conflictWhereBinds() * (conflictAssignments(metamodel, written) + 1)
                + conflictValueBinds(metamodel, written);
    }

    /**
     * The binds of {@link #conflictBinds} that a statement's reported parameters leave out: the {@code where}'s values
     * once per assignment, which MySQL's {@code CASE} per assignment repeats (R-WRT-35, D-80).
     *
     * @param written the attribute paths of the engine's write assignments
     */
    @EngineFacing
    public int conflictRepeatedBinds(Metamodel metamodel, Collection<String> written) {
        return conflictWhereBinds() * conflictAssignments(metamodel, written);
    }

    /** The conflict clause's {@code doUpdate} action, or null for {@code doNothing()} or without a clause. */
    private ConflictUpdate.Action<E, M> conflictUpdate() {
        InsertDraft.Conflict<E, M> conflict = definition.conflict();
        return conflict == null ? null : conflict.update();
    }

    private int conflictWhereBinds() {
        ConflictUpdate.Action<E, M> update = conflictUpdate();
        if (update == null) {
            return 0;
        }
        int binds = 0;
        for (Condition condition : ConditionGroup.conditions(update.where())) {
            binds += ExpressionField.conditionBinds(condition);
        }
        return binds;
    }

    /**
     * The columns the conflict update assigns, those of {@code written} it adds and the version increment counted
     * unless {@code keepVersion()}. A {@code setExpression} assignment repeats the {@code where} on MySQL's
     * {@code CASE} as the others do, so it counts here.
     */
    private int conflictAssignments(Metamodel metamodel, Collection<String> written) {
        if (conflictUpdate() == null) {
            return 0;
        }
        EntityType<E> entity = metamodel.entity(rootEntity());
        return conflictAssigned(definition.conflict()).stream()
                .mapToInt(column -> InsertMetamodel.assignedColumns(entity, column.name()).size()).sum()
                + addedAssignments(written).size() + (definition.conflict().keepVersion() ? 0 : 1);
    }

    /**
     * The conflict update's {@code set} and {@code setNull} values, those of {@code written} it adds and the version
     * increment's, counted unless {@code keepVersion()}. A {@code setExpression} assignment binds no value of its own:
     * it renders the expression.
     */
    private int conflictValueBinds(Metamodel metamodel, Collection<String> written) {
        ConflictUpdate.Action<E, M> update = conflictUpdate();
        if (update == null) {
            return 0;
        }
        EntityType<E> entity = metamodel.entity(rootEntity());
        int values = 0;
        for (Assignment<?, ?> assignment : update.assignments()) {
            if (assignment instanceof Assignment.Value<?, ?> || assignment instanceof Assignment.Null<?, ?>) {
                values += InsertMetamodel.assignedColumns(entity, assignment.column().name()).size();
            }
        }
        return values + addedAssignments(written).size() + (definition.conflict().keepVersion() ? 0 : 1);
    }

    /**
     * The attributes of {@code written}, the engine's write assignments, a {@code doUpdate} clause adds, in order:
     * those it does not assign itself, alone or with their embeddable, whose own assignment wins (R-WRT-49); none for
     * {@code doNothing()} or without a clause. An executor calls the suppliers of these alone.
     *
     * @param written the attribute paths of the engine's write assignments
     */
    @EngineFacing
    public List<String> conflictUpdateAdds(Collection<String> written) {
        return addedAssignments(Objects.requireNonNull(written, "written"));
    }

    private List<String> addedAssignments(Collection<String> written) {
        if (ownAssignments == null) {
            return List.of();
        }
        return written.stream().filter(attribute -> !assigns(attribute)).toList();
    }

    /** Whether the {@code doUpdate} clause assigns {@code attribute} itself, or an embeddable that holds it. */
    private boolean assigns(String attribute) {
        for (int end = attribute.length(); end > 0; end = attribute.lastIndexOf('.', end - 1)) {
            if (ownAssignments.contains(attribute.substring(0, end))) {
                return true;
            }
        }
        return false;
    }

    /** The path of {@code attribute}, dotted, below {@code root}. */
    static Path<?> path(Root<?> root, String attribute) {
        Path<?> path = root;
        for (String segment : attribute.split("\\.")) {
            path = path.get(segment);
        }
        return path;
    }

    private BuiltQuery<M> select(CriteriaBuilder cb, RenderOptions options, Metamodel metamodel,
            PrimaryKey<Object, ?> key, List<Object> keys) {
        Objects.requireNonNull(cb, "cb");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(metamodel, "metamodel");
        CriteriaQuery<Tuple> query = cb.createTupleQuery();
        Root<?> from = query.from(requireSource().rootEntity());
        JoinContext joins = JoinContext.readOf(from, cb, query, options);
        // build() checked that each column is mapped exactly once, so every slot is filled.
        var sources = new ArrayList<ColumnField<?, ?, ?>>(Collections.nCopies(definition.columns().columns().size(),
                null));
        definition.mappings().forEach(mapping -> sources.set(definition.columns().indexOf(mapping.target()),
                mapping.source()));
        EntityType<E> target = metamodel.entity(rootEntity());
        EntityType<?> read = metamodel.entity(requireSource().rootEntity());
        joins.ownReads(probe -> {
            copied(sources, target, read, probe);
            computed().forEach(computed -> computed.value().expression(probe));
            if (keys != null) {
                key.columns().forEach(column -> column.path(probe));
            }
            ConditionGroup.toPredicates(definition.where().where(), probe);
        });
        var selected = new ArrayList<Selection<?>>(copied(sources, target, read, joins));
        // Once per source row, as a select's column of the expression is (R-WRT-53).
        computed().forEach(computed -> selected.add(computed.value().expression(joins)));
        // A parameter, not cb.literal, which a provider may inline: a value is always bound (R-WRT-14).
        int c = 0;
        for (ConstantPart constant : constantParts(target)) {
            selected.add(cb.parameter(InsertMetamodel.partType(target, constant.column(), constant.part()),
                    CONSTANT + c++));
        }
        query.multiselect(selected);
        var predicates = new ArrayList<Predicate>();
        if (keys != null) {
            predicates.add(key.in(keys, joins, cb, true));
        }
        predicates.addAll(ConditionGroup.toPredicates(definition.where().where(), joins));
        if (!predicates.isEmpty()) {
            query.where(predicates.toArray(Predicate[]::new));
        }
        joins.finish();
        String label = toString();
        return new BuiltQuery<>(query, joins, RowSelection.of(sources), row -> {
            throw new UnsupportedOperationException(label + ": an insert-select's source select maps no model");
        });
    }

    /**
     * The path each column copies its value from, in column order: a to-one by its entity as the foreign key itself
     * where another takes it, which no join is needed for and which Hibernate 6 cannot assign from the join a read
     * has; any other column as a read has it.
     */
    private List<Path<?>> copied(List<ColumnField<?, ?, ?>> sources, EntityType<E> target, EntityType<?> read,
            JoinContext ctx) {
        var paths = new ArrayList<Path<?>>();
        for (int i = 0; i < sources.size(); i++) {
            ColumnField<?, ?, ?> source = sources.get(i);
            paths.add(InsertMetamodel.copiesForeignKey(target, definition.columns().columns().get(i), read, source)
                    ? source.table().resolve(ctx, source).get(source.name()) : source.path(ctx));
        }
        return paths;
    }

    private TableField<?, ?> requireSource() {
        TableField<?, ?> source = definition.source();
        if (source == null) {
            throw new IllegalStateException(this + ": an insert-values has no source select");
        }
        return source;
    }

    /** The rows {@code build()} read, else {@link IllegalStateException} for an insert-select. */
    private List<List<Object>> requireValues() {
        if (definition.source() != null) {
            throw new IllegalStateException(this + ": an insert-select has no rows of values");
        }
        return definition.values();
    }

    /** The names of {@link #writtenColumns()}. */
    private List<String> written() {
        return writtenColumns().stream().map(ColumnField::name).toList();
    }

    /**
     * The columns the insert writes, in the order an insert-select selects them: its own, then those of its
     * {@code setExpression} values, then those of its {@code set} constants, which the provider binds as the last
     * attributes.
     */
    private List<ColumnField<?, ?, ?>> writtenColumns() {
        var columns = new ArrayList<ColumnField<?, ?, ?>>(definition.columns().columns());
        computed().forEach(computed -> columns.add(computed.column()));
        valueConstants().forEach(constant -> columns.add(constant.column()));
        return columns;
    }

    /** The insert projection, including the implicit version seed (R-WRT-54). */
    @EngineFacing
    public Set<String> writtenPaths(Metamodel metamodel) {
        var paths = new LinkedHashSet<String>();
        writtenColumns().forEach(column -> paths.add(column.identityPath()));
        WriteRendering.version(metamodel.entity(rootEntity())).ifPresent(version -> paths.add(version.getName()));
        return Collections.unmodifiableSet(paths);
    }

    /** The assignments on a hit, including the version increment unless disabled (R-WRT-34). */
    @EngineFacing
    public Set<String> conflictPaths(Metamodel metamodel) {
        var paths = new LinkedHashSet<String>();
        if (ownAssignments != null) {
            conflictAssigned(definition.conflict()).forEach(column -> paths.add(column.identityPath()));
            if (!definition.conflict().keepVersion()) {
                WriteRendering.version(metamodel.entity(rootEntity()))
                        .ifPresent(version -> paths.add(version.getName()));
            }
        }
        return Collections.unmodifiableSet(paths);
    }

    /** The {@code set} constants, in the order set. */
    private List<Assignment.Value<?, ?>> valueConstants() {
        var values = new ArrayList<Assignment.Value<?, ?>>();
        for (Assignment<?, ?> constant : definition.constants()) {
            if (constant instanceof Assignment.Value<?, ?> value) {
                values.add(value);
            }
        }
        return values;
    }

    /** The {@code setExpression} values, in the order set. */
    private List<Assignment.Computed<?, ?>> computed() {
        var computed = new ArrayList<Assignment.Computed<?, ?>>();
        for (Assignment<?, ?> constant : definition.constants()) {
            if (constant instanceof Assignment.Computed<?, ?> value) {
                computed.add(value);
            }
        }
        return computed;
    }

    /**
     * The entity and how many rows, or where they come from, for the executor's log: never a value or a filter's
     * values (D-95, R-INS-05). The format is not API.
     */
    @Override
    public String toString() {
        return definition.toString();
    }

    InsertDraft<E, M> definition() {
        return definition;
    }

    /**
     * The first stage of an insert-select, before its first {@code map}.
     *
     * @param <E> the root entity
     * @param <M> the insert model
     */
    @Incubating
    public static final class SelectStart<E, M> {

        private final InsertDraft<E, M> draft;

        private SelectStart(InsertDraft<E, M> draft) {
            this.draft = draft;
        }

        /**
         * Copies {@code source}, a column of the source query model {@code Q}, into {@code target}. This first call
         * fixes {@code Q}, so a later {@code map} from another model, an aggregate or a grouped source does not
         * compile. The database copies stored values, so both columns need the same model converter, the same
         * {@code @Convert} class, the same {@code @Enumerated} mode and the same {@code @Temporal} type, checked at
         * {@code build()}, and equal entity attribute types, checked on first execution: either failure is
         * {@code MQ1801} (R-WRT-27, R-COL-14). Each column is read by its attribute's annotations. An attribute
         * without any is refused against an annotated one even when {@code orm.xml} or a converter registered with the
         * provider stores both alike: put the matching annotation on it, or {@code @Converter(autoApply = true)} on
         * the converter.
         */
        public <Q, C> Mapping<E, M, Q> map(ColumnField<M, E, C> target, ColumnField<Q, ?, C> source) {
            return new Mapping<>(draft.map(Objects.requireNonNull(target, "target"),
                    Objects.requireNonNull(source, "source")));
        }
    }

    /**
     * The mapping stage of an insert-select: more {@code map}s and {@code set} constants, then exactly one row
     * choice (R-WRT-12, R-WRT-27).
     *
     * @param <E> the root entity
     * @param <M> the insert model
     * @param <Q> the source query model
     */
    @Incubating
    public static final class Mapping<E, M, Q> {

        private final InsertDraft<E, M> draft;

        private Mapping(InsertDraft<E, M> draft) {
            this.draft = draft;
        }

        /** Copies {@code source} into {@code target}, as {@link SelectStart#map} does. */
        public <C> Mapping<E, M, Q> map(ColumnField<M, E, C> target, ColumnField<Q, ?, C> source) {
            return new Mapping<>(draft.map(Objects.requireNonNull(target, "target"),
                    Objects.requireNonNull(source, "source")));
        }

        /**
         * Writes {@code value} to {@code column} in every row for a column the server fills, which the
         * insert model leaves out. A column the model has, or one set twice, throws {@code MQ1801} at
         * {@code build()} (R-WRT-25).
         * A to-one must supply its whole local key or execution fails with {@code MQ1801}.
         * A composite key can be written inside a SQL struct. Hibernate cannot insert one inside a JSON or other
         * document, which the database rejects.
         * For a key referencing several other attributes, a to-one inside an embeddable takes an entity-typed
         * column and the managed result of {@code find} in this transaction. At the root, or if all key columns
         * resolve to one target embeddable, use a parameterized native statement (R-WRT-14).
         *
         * @throws ModelQueryDefinitionException {@code MQ1603} for a {@code null} value
         */
        public <C> Mapping<E, M, Q> set(ColumnField<?, E, C> column, C value) {
            return new Mapping<>(draft.set(Assignment.of(Objects.requireNonNull(column, "column"), value)));
        }

        /**
         * Writes {@code value}, an expression reading no column and binding nothing (e.g. {@code Expr.nextval}), to
         * {@code column}, rendered in the source select, once per source row. As for {@link #set}, a column the
         * model has, or one set twice, throws {@code MQ1801} at {@code build()}; a column with a converter throws
         * {@code MQ1609} there, as a to-one whose foreign key has several columns does on first execution, and the
         * root's id {@code MQ1802} then (R-WRT-53).
         *
         * @throws ModelQueryDefinitionException {@code MQ1613} for an expression that reads a column or binds a
         *     parameter
         */
        @Incubating
        public <C> Mapping<E, M, Q> setExpression(ColumnField<?, E, C> column, ExpressionField<Q, ? extends C> value) {
            return new Mapping<>(draft.set(new Assignment.Computed<>(Objects.requireNonNull(column, "column"),
                    value)));
        }

        /**
         * Copies the source rows {@code filters} matches: it receives an empty {@link Filters}, and every filter it
         * adds is ANDed. It runs once, here, as {@link ModelQuery.Builder#where} does. If every filter is skipped,
         * {@link SelectOptions#build()} throws {@code MQ1601}; {@link #all()} is the only way to copy every row
         * (R-WRT-12).
         */
        public SelectOptions<E, M> where(UnaryOperator<Filters<Q>> filters) {
            return new SelectOptions<>(draft.where(WriteRows.where(FilterGroup.collect(
                    draft.source().rootEntity(), Objects.requireNonNull(filters, "filters")))));
        }

        /** Copies every source row; no {@code where} follows (R-WRT-12). */
        public SelectOptions<E, M> all() {
            return new SelectOptions<>(draft.where(WriteRows.everyRow()));
        }
    }

    /**
     * The options stage of an insert-select, after the row choice. There is no conflict clause (D-116), no
     * {@code keepVersion} and no {@code startAfter}: a resumed copy narrows its {@code where} on the source key.
     *
     * @param <E> the root entity
     * @param <M> the insert model
     */
    @Incubating
    public static final class SelectOptions<E, M> {

        private final InsertDraft<E, M> draft;

        private SelectOptions(InsertDraft<E, M> draft) {
            this.draft = draft;
        }

        /**
         * Copies in chunks, as {@code options} states, key-first over the distinct source-root ids, so each source
         * row is read once. A source and target that overlap, or a source that joins through a collection table
         * ({@code @ManyToMany}, {@code @ElementCollection}), throw {@code MQ1806} on first execution. A
         * {@code notExists} guard correlated on a value several source rows share writes fewer rows chunked than
         * unchunked, since a later chunk skips rows an earlier one wrote (R-WRT-28).
         */
        public SelectOptions<E, M> chunked(ChunkOptions options) {
            return new SelectOptions<>(draft.chunk(Objects.requireNonNull(options, "options")));
        }

        /** What the insert does to the persistence context afterwards, over the executor's configured mode (D-62). */
        public SelectOptions<E, M> persistenceContext(PersistenceContextMode mode) {
            return new SelectOptions<>(draft.mode(Objects.requireNonNull(mode, "mode")));
        }

        /**
         * Checks the definition and returns it.
         *
         * @throws ModelQueryDefinitionException {@code MQ1601} when the rows were chosen by a {@code where} whose
         *     every filter was skipped; {@code MQ1801} for a column of the insert model not mapped, mapped twice, or
         *     mapped from a column that stores its values unlike it, a {@code map} target not in the model's
         *     {@code InsertColumns}, a {@code set} on a column the model has, a column set twice, or a {@code set}
         *     column not on the root
         */
        public ModelInsert<E, M> build() {
            return new ModelInsert<>(draft.build());
        }
    }

    /**
     * A conflict clause before its action: {@code doNothing()} or {@code doUpdate(...)}, so a clause without an
     * action does not compile (R-WRT-34).
     *
     * @param <E> the root entity
     * @param <M> the insert model
     */
    @Incubating
    public static sealed class Conflict<E, M> permits KeyedConflict {

        final InsertDraft<E, M> draft;
        final List<ColumnField<M, E, ?>> keys;
        final String constraint;
        final List<Filter> arbiter;
        /** Whether {@code where(...)} was called on the conflict target, even if every filter was skipped. */
        final boolean arbiterCalled;

        Conflict(InsertDraft<E, M> draft, List<ColumnField<M, E, ?>> keys, String constraint, List<Filter> arbiter,
                boolean arbiterCalled) {
            this.draft = draft;
            this.keys = keys;
            this.constraint = constraint;
            this.arbiter = arbiter;
            this.arbiterCalled = arbiterCalled;
        }

        /** The conflict clause this stage describes, with {@code update} as its action or {@code null} to skip. */
        final InsertDraft.Conflict<E, M> clause(ConflictUpdate.Action<E, M> update) {
            return new InsertDraft.Conflict<>(keys, update, false, false, constraint,
                    ConditionGroup.conditions(arbiter), arbiterCalled);
        }

        /**
         * Skips a row whose key is already stored. Where the provider does not render it for the dialect (Hibernate 6
         * on a {@code MERGE} vendor), the insert throws {@code MQ1804} on first execution (D-116).
         */
        public ConflictOptions<E, M> doNothing() {
            return new ConflictOptions<>(draft.conflict(clause(null)));
        }

        /**
         * Updates the stored row a new row conflicts with, as {@code update} states. A root {@code @Version} is
         * incremented unless {@code keepVersion()} (R-WRT-34); one that is {@code NULL} stays {@code NULL}, so
         * optimistic locking does not see that write: fill the column first (R-WRT-16).
         */
        public Upserting<E, M> doUpdate(Function<ConflictUpdate<E, M>, ConflictUpdate.Action<E, M>> update) {
            ConflictUpdate.Action<E, M> action = Objects.requireNonNull(
                    Objects.requireNonNull(update, "update").apply(new ConflictUpdate<>()), "update's action");
            return new Upserting<>(draft.conflict(clause(action)));
        }
    }

    /**
     * A conflict clause on named columns, whose conflict target may carry an arbiter predicate naming the rows a
     * partial unique index holds (R-WRT-52). The {@code where} is offered once: a second call does not compile.
     *
     * @param <E> the root entity
     * @param <M> the insert model
     */
    @Incubating
    public static final class KeyedConflict<E, M> extends Conflict<E, M> {

        KeyedConflict(InsertDraft<E, M> draft, List<ColumnField<M, E, ?>> keys) {
            super(draft, keys, null, List.of(), false);
        }

        /**
         * Narrows the conflict to the rows {@code arbiter}'s predicate holds, as a partial unique index declares
         * them: PostgreSQL renders it after the conflict target, with its values as literals, since a bind parameter
         * keeps the planner from matching the index. Root columns and plain comparisons only; an {@code Expr.value},
         * {@code exists}, sub-select or other operator throws {@code MQ1804} at {@code build()}, and a predicate whose
         * every filter was skipped throws {@code MQ1601} there rather than becoming a plain conflict target
         * (R-WRT-52). Refused on every vendor but PostgreSQL, with {@code MQ1804} on first execution.
         *
         * <p>The returned {@code Conflict} stage has no second {@code where}, so a predicate is offered once.
         */
        public Conflict<E, M> where(UnaryOperator<Filters<M>> arbiter) {
            return new Conflict<>(draft, keys, null,
                    FilterGroup.collect(Objects.requireNonNull(arbiter, "arbiter")), true);
        }
    }

    /**
     * The options stage of an insert-values with a conflict clause.
     *
     * @param <E> the root entity
     * @param <M> the insert model
     */
    @Incubating
    public static sealed class ConflictOptions<E, M> permits Upserting {

        final InsertDraft<E, M> draft;

        private ConflictOptions(InsertDraft<E, M> draft) {
            this.draft = draft;
        }

        /**
         * Accepts that the vendor detects a conflict on any unique key, not only the one named, where its profile's
         * {@code conflictTargetHonoured()} is false (MySQL and MariaDB); without it the insert throws {@code MQ1804}
         * there on first execution. It accepts the vendor's count with it: on MySQL every conflicting row counts 1
         * when skipped, filtered out or left unchanged and 2 when changed, at Connector/J's default found rows, and
         * the vendor's key collation (R-WRT-35, R-WRT-36).
         */
        public ConflictOptions<E, M> anyUniqueKey() {
            return new ConflictOptions<>(withConflict(draft.conflict().anyKey()));
        }

        /**
         * Writes in chunks of at most {@code options}' size rows, each one statement. {@code lockKeys()} throws
         * {@code MQ1801} at {@link #build()}, since insert-values selects no key (R-WRT-29, R-WRT-32).
         */
        public ConflictOptions<E, M> chunked(ChunkOptions options) {
            return new ConflictOptions<>(draft.chunk(Objects.requireNonNull(options, "options")));
        }

        /** What the insert does to the persistence context afterwards, over the executor's configured mode (D-62). */
        public ConflictOptions<E, M> persistenceContext(PersistenceContextMode mode) {
            return new ConflictOptions<>(draft.mode(Objects.requireNonNull(mode, "mode")));
        }

        /**
         * Checks the definition, reads every row once into the definition, and returns it (INV-9, R-WRT-30).
         *
         * @throws ModelQueryDefinitionException {@code MQ1803} for a {@code null} row, {@code MQ1802} for a row with
         *     a {@code null} assigned id, {@code MQ1808} for two rows sharing a conflict-key tuple, compared as
         *     the values written, a {@code BigDecimal}'s scale ignored, and {@code MQ1308} when the converter of a
         *     conflict column cannot convert its value; {@code MQ1801}
         *     for {@code lockKeys()}, a {@code set} on a column the model has, a column set twice or a {@code set}
         *     column not on the root; {@code MQ1804} for a conflict column named twice or not in the model's
         *     {@code InsertColumns}, a {@code doUpdate} assigning a key column, a column twice or a column not on the
         *     root, a {@code setFromRow} column not in {@code InsertColumns}, or a {@code where} reading a joined
         *     column or holding {@code exists} or a sub-select
         */
        public ModelInsert<E, M> build() {
            return new ModelInsert<>(draft.build());
        }

        final InsertDraft<E, M> withConflict(InsertDraft.Conflict<E, M> conflict) {
            return draft.conflict(conflict);
        }
    }

    /**
     * The options stage after {@code doUpdate}, which may also keep the stored row's version.
     *
     * @param <E> the root entity
     * @param <M> the insert model
     */
    @Incubating
    public static final class Upserting<E, M> extends ConflictOptions<E, M> {

        private Upserting(InsertDraft<E, M> draft) {
            super(draft);
        }

        /** Leaves the stored row's {@code @Version} attribute as it is, instead of incrementing it (R-WRT-34). */
        public Upserting<E, M> keepVersion() {
            return new Upserting<>(withConflict(draft.conflict().keep()));
        }

        @Override
        public Upserting<E, M> anyUniqueKey() {
            return new Upserting<>(withConflict(draft.conflict().anyKey()));
        }

        @Override
        public Upserting<E, M> chunked(ChunkOptions options) {
            return new Upserting<>(draft.chunk(Objects.requireNonNull(options, "options")));
        }

        @Override
        public Upserting<E, M> persistenceContext(PersistenceContextMode mode) {
            return new Upserting<>(draft.mode(Objects.requireNonNull(mode, "mode")));
        }
    }
}
