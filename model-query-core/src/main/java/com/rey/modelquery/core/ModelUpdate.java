package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaUpdate;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.ParameterExpression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.Bindable;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.SingularAttribute;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

/**
 * An immutable bulk-update definition: the columns to write, the rows to write them to, and how the write runs. Like
 * a {@link ModelQuery} it holds no Criteria object, so one instance can be shared by any number of threads (INV-9).
 *
 * <p>An update loads no entity and runs no lifecycle callback, cascade, Bean Validation or Envers audit: those stay
 * with JPA entity writes (R-WRT-01).
 *
 * <p>Without {@code chunked(...)}, a key-first update selects and holds all matching keys in memory before
 * writing them in runs within the vendor's limits (R-WRT-11).
 *
 * @param <E> the root entity
 * @param <M> the update model
 * @implSpec R-WRT-05, R-WRT-07, R-WRT-08, R-WRT-10, R-WRT-11, R-WRT-13, R-WRT-14, R-WRT-15, R-WRT-16, R-WRT-41,
 *     R-WRT-46, R-FLT-08, D-60, D-61, D-62, D-63, D-177
 */
@CheckReturnValue
@Incubating
public final class ModelUpdate<E, M> {

    /** The {@code @Version} types a bulk update increments (R-WRT-16); {@link #nextVersion} handles each. */
    static final Set<Class<?>> VERSION_TYPES = Set.of(Integer.class, Long.class, Short.class,
            BigInteger.class, Instant.class, LocalDateTime.class, OffsetDateTime.class, Timestamp.class, Date.class);

    private final Draft<E, ?, M> definition;

    private ModelUpdate(Draft<E, ?, M> definition) {
        this.definition = definition;
        // A write binds no param, so one its filters read is refused at its build (R-COL-40); a setExpression that
        // reads one binds a parameter, which MQ1613 refuses at the call.
        var reads = new ParamReads("update " + this);
        ConditionGroup.conditions(definition.rows().where()).forEach(reads::condition);
        reads.refuseInWrite();
    }

    /**
     * Starts an update of {@code root}'s rows. Each stage returns a new immutable builder; the order is the key,
     * the assignments, one row choice, then options (D-60).
     *
     * @throws ModelQueryDefinitionException {@code MQ1203} when {@code root} is a join or a source root, which no
     *     write reads (R-SRC-10)
     */
    public static <E> Start<E> builder(TableField<E, E> root) {
        Objects.requireNonNull(root, "root");
        if (root.rootEntity() == null || root.isSource()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1203,
                    "builder(...) takes a TableField.root(...), not the " + root.describe());
        }
        return new Start<>(root);
    }

    /** The entity the update writes. */
    public Class<E> rootEntity() {
        return definition.root().rootEntity();
    }

    /**
     * The entity and how the rows are chosen, for the executor's log: never a key or a filter's values (D-95,
     * R-INS-05). The format is not API.
     */
    @Override
    public String toString() {
        return rootEntity().getSimpleName() + " (" + definition.rows() + ")";
    }

    /** The columns written, in the order assigned, as a list that throws on mutation. */
    public List<Assignment<M, ?>> assignments() {
        return definition.assignments();
    }

    /** Whether the update leaves a mapped version unchanged. */
    @EngineFacing
    public boolean keepsVersion() {
        return definition.keepVersion();
    }

    void checkTreats(TreatChecks checks) {
        primaryKey().columns().forEach(checks::field);
        assignments().forEach(checks::assignment);
        ConditionGroup.conditions(definition.rows().where()).forEach(checks::condition);
    }

    /** The version {@code expectVersion} expects the row to have, or empty without it (R-WRT-16). */
    public Optional<Object> expectedVersion() {
        return Optional.ofNullable(definition.expectedVersion());
    }

    /**
     * Whether the update runs no statement: it assigns nothing and expects no version (R-WRT-07), or its
     * {@code whereKeys} received no key (R-WRT-12).
     */
    @EngineFacing
    public boolean writesNothing() {
        List<Object> keys = definition.rows().keys();
        return keys != null && keys.isEmpty()
                || definition.assignments().isEmpty() && definition.expectedVersion() == null;
    }

    /**
     * Checks the definition against {@code metamodel}, which {@code build()} cannot see (INV-7). An executor calls it
     * on the definition's first execution per {@code EntityManagerFactory}, before any statement (D-61).
     *
     * @throws ModelQueryDefinitionException {@code MQ1608} when the primary key does not name exactly the root
     *     entity's id attributes, {@code MQ1605} when a column writes an id or the {@code @Version} attribute,
     *     {@code MQ1602} when two assign one column, as {@code customer} and {@code customer.id} do, or an
     *     embeddable and its attribute,
     *     {@code MQ1606} for {@code expectVersion} on a root with no {@code @Version} attribute or with a value of
     *     another type, and for a {@code @Version} of a type a bulk update cannot increment, unless
     *     {@code keepVersion()}, {@code MQ1001} for a to-one column whose type is not the target's id type, nor for
     *     one inside an embeddable the target's, {@code MQ1002} for a column that the root does not declare or that
     *     goes through a collection
     */
    @EngineFacing
    public void checkMetamodel(Metamodel metamodel) {
        EntityType<E> entity = metamodel.entity(rootEntity());
        WriteRendering.checkKey(entity, definition.root(), definition.primaryKey(), modelName());
        WriteRendering.checkAssignable(entity, definition.assignments());
        definition.assignments().forEach(assignment -> InsertMetamodel.checkWritePath(entity, assignment.column()));
        List<ColumnField<?, ?, ?>> twice = InsertMetamodel.writtenTwice(entity,
                definition.assignments().stream().<ColumnField<?, ?, ?>>map(Assignment::column).toList());
        if (!twice.isEmpty()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1602, twice.get(0) + " and " + twice.get(1) + ": both "
                    + "assign one column, as a to-one and its target's id do, or an embeddable and its attribute; "
                    + "assign it once, a foreign key through its to-one");
        }
        for (Assignment<M, ?> assignment : definition.assignments()) {
            if (expression(assignment)) {
                InsertMetamodel.checkExpressionColumn(entity, assignment.column(), true);
            } else {
                EntityType<?> target = toOneTarget(entity, assignment.column().name());
                if (target != null) {
                    checkToOneId(entity, assignment.column(), target);
                }
            }
        }
        if (!definition.keepVersion()) {
            WriteRendering.version(entity).ifPresent(version -> {
                Class<?> type = ColumnField.boxed(version.getJavaType());
                if (!VERSION_TYPES.contains(type)) {
                    throw new ModelQueryDefinitionException(MqCode.MQ1606, modelName() + ": "
                            + entity.getJavaType().getSimpleName() + "." + version.getName() + " is a "
                            + type.getSimpleName() + " @Version, which a bulk update cannot increment; "
                            + "keepVersion() leaves it alone");
                }
            });
        }
        expectedVersionAttribute(entity, WriteRendering.version(entity));
    }

    /**
     * Refuses a {@code setExpression} reading {@code Expr.nextval} where {@code options} render no sequence, which an
     * executor calls before the flush, a chunk's key select or any statement, so the write runs nothing (R-WRT-53,
     * INV-5).
     *
     * @throws ModelQueryDefinitionException {@code MQ1509} when an assignment reads a sequence and {@code options}
     *     have no sequence renderer
     */
    @EngineFacing
    public void checkSequences(RenderOptions options) {
        WriteRendering.checkSequences(definition.assignments(), options);
    }

    /** Whether {@code assignment} renders an expression, which renders first and writes no converted value. */
    private static boolean expression(Assignment<?, ?> assignment) {
        return assignment instanceof Assignment.Expression<?, ?> || assignment instanceof Assignment.Computed<?, ?>;
    }

    /**
     * Renders the update against {@code cb}: one {@code CriteriaUpdate} whose {@code SET} holds the
     * {@code setExpression} assignments first, then the others in the order assigned, then the version increment
     * unless {@code keepVersion()} (R-WRT-13, R-WRT-16). A value passes through its column's converter and is bound;
     * a to-one attribute written by id binds what {@code references} returns for the target entity and the id,
     * which an executor makes {@code EntityManager#getReference} so no row is loaded (R-WRT-14). The rows are chosen
     * as {@link ModelDelete#buildWrite} chooses them (R-WRT-10), with {@code AND version = ?} for
     * {@code expectVersion}.
     *
     * @param references the reference to bind for a target entity type and an id
     * @throws ModelQueryDefinitionException the codes of {@link #checkMetamodel}, which an executor has run already
     */
    @EngineFacing
    public Rendered<E> buildWrite(CriteriaBuilder cb, RenderOptions options,
            BiFunction<Class<?>, Object, ?> references) {
        return render(cb, options, references, WriteRendering.keysToRender(distinctKeys().orElse(null), null), false);
    }

    /**
     * Renders the update as {@link #buildWrite(CriteriaBuilder, RenderOptions, BiFunction)} does, choosing only the
     * keys of {@code chunk}, a run of {@link #distinctKeys()}: an executor splits the keys across statements to the
     * vendor's limits (R-WRT-08, D-63).
     *
     * @param chunk attribute-value keys, as {@link #distinctKeys()} returns them
     * @throws IllegalArgumentException for an empty {@code chunk}, or on an update without {@code whereKey} or
     *     {@code whereKeys}
     */
    @EngineFacing
    public Rendered<E> buildWrite(CriteriaBuilder cb, RenderOptions options,
            BiFunction<Class<?>, Object, ?> references, List<?> chunk) {
        Objects.requireNonNull(chunk, "chunk");
        return render(cb, options, references, WriteRendering.keysToRender(distinctKeys().orElse(null), chunk), false);
    }

    /**
     * Renders one round of a key-first or chunked update: {@code key IN (keys)}, the keys a
     * {@link #buildKeySelect key select} chose, and the {@code where} tree as
     * {@link #buildWrite(CriteriaBuilder, RenderOptions, BiFunction)} renders it, or with {@code rootTermsOnly} only
     * its root terms, the top-level {@code AND} terms that need no join and no sub-query, with
     * {@code AND version = ?} for {@code expectVersion}. Re-applying them means a row that stopped matching on its
     * own columns since the key select is not written; a change to a joined row in between is not re-checked
     * (R-WRT-11, R-WRT-17, D-63).
     *
     * @param keys attribute-value keys, as a key select's rows hold them
     * @throws IllegalArgumentException for empty {@code keys}
     */
    @EngineFacing
    public Rendered<E> buildWrite(CriteriaBuilder cb, RenderOptions options,
            BiFunction<Class<?>, Object, ?> references, List<?> keys, boolean rootTermsOnly) {
        return render(cb, options, references, WriteRendering.selectedKeys(Objects.requireNonNull(keys, "keys")),
                rootTermsOnly);
    }

    /**
     * The bind values the repeated renderings of memoised expressions add beyond what JPA reports, for the whole
     * statement {@link #buildWrite(CriteriaBuilder, RenderOptions, BiFunction)} renders (R-COL-19, D-80). An executor
     * adds them to the parameters JPA reports before checking the bind limit: a chunked or key-first write renders the
     * same filter in every round, so the whole statement's repeats bound every chunk's and key-first form's binds too
     * (D-63).
     *
     * @param references the reference to bind for a target entity type and an id, as the executor's write build takes:
     *     a to-one assignment by id needs one, since the provider rejects a null value as it renders the statement
     */
    @EngineFacing
    public int repeatedExpressionBinds(CriteriaBuilder cb, RenderOptions options,
            BiFunction<Class<?>, Object, ?> references) {
        Objects.requireNonNull(references, "references");
        return render(cb, options, references, WriteRendering.keysToRender(distinctKeys().orElse(null), null), false)
                .joins().repeatedExpressionBinds();
    }

    /**
     * Renders the key select of a key-first or chunked update: the {@link #primaryKey()} columns of the rows the
     * update chooses, {@code whereKey} or {@code whereKeys} and the {@code where} tree rendered as a read renders
     * them, joins included, with no order. An executor adds the keyset order, the cursor, the row limit and any lock;
     * the returned query maps no model (R-WRT-11, R-WRT-17, D-63).
     */
    @EngineFacing
    public BuiltQuery<M> buildKeySelect(CriteriaBuilder cb, RenderOptions options) {
        return keySelect(cb, options, WriteRendering.keysToRender(distinctKeys().orElse(null), null));
    }

    /**
     * Renders the key select as {@link #buildKeySelect(CriteriaBuilder, RenderOptions)} does, choosing among the
     * keys of {@code chunk} only, a run of {@link #distinctKeys()} (R-WRT-08, D-63).
     *
     * @throws IllegalArgumentException for an empty {@code chunk}, or on an update without {@code whereKey} or
     *     {@code whereKeys}
     */
    @EngineFacing
    public BuiltQuery<M> buildKeySelect(CriteriaBuilder cb, RenderOptions options, List<?> chunk) {
        Objects.requireNonNull(chunk, "chunk");
        return keySelect(cb, options, WriteRendering.keysToRender(distinctKeys().orElse(null), chunk));
    }

    /**
     * The entity types the sub-queries of the statement {@link #buildWrite(CriteriaBuilder, RenderOptions, BiFunction)}
     * renders read: the root's own when the {@code where} tree needs a join (R-WRT-10)
     * or a wrapped term may read it implicitly (R-WRT-11), and each type an
     * {@code exists(...)} path joins; empty when it renders none. An executor runs the update key-first where the
     * database refuses a sub-query reading the root's table and one of these shares the root's hierarchy or table
     * (R-WRT-11, R-VND-11, D-109).
     *
     * @return an unmodifiable set
     */
    @EngineFacing
    public Set<Class<?>> entitiesReadInSubquery(CriteriaBuilder cb, RenderOptions options) {
        Objects.requireNonNull(cb, "cb");
        Objects.requireNonNull(options, "options");
        return WriteRendering.entitiesReadInSubquery(definition.rows().where(), rootEntity(), cb, options);
    }

    /**
     * Checks that each to-one column the statement reads by its id, which it renders as the foreign-key column, takes
     * no join: {@code lookup}, the executor's answer for an entity and its to-one attribute, must report a column of
     * the entity's own table; one it reads by its entity must not be one whose target the provider always joins
     * (D-423). It renders the statement, so every clause is covered, the {@code SET} included. Call it once per
     * factory, before any statement (D-136). A bulk update assigns no to-one whose target the provider always
     * joins, as a soft-deleted one, either: it renders the root's id as the foreign key there, or none for one in a
     * {@code @JoinTable}. Use {@code throughEntities()} only for a writable association with a separate key.
     *
     * @throws ModelQueryDefinitionException {@code MQ1004} naming the first column it does not report, or that a bulk
     *     update assigns so, or {@code MQ1609} when an expression assigns a to-one the root has no column for, or
     *     one whose key or expression type fails R-WRT-57
     * @implSpec R-COL-29, R-WRT-14
     */
    @EngineFacing
    public void checkForeignKeys(CriteriaBuilder cb, RenderOptions options,
            BiFunction<Class<?>, Object, ?> references, ForeignKeyLookup lookup) {
        Objects.requireNonNull(cb, "cb");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(references, "references");
        Objects.requireNonNull(lookup, "lookup");
        if (!definition.entityMode()) {
            EntityType<E> entity = cb.createCriteriaUpdate(rootEntity()).from(rootEntity()).getModel();
            for (Assignment<M, ?> assignment : definition.assignments()) {
                if (InsertMetamodel.alwaysJoined(entity, assignment.column().name(), lookup)) {
                    var column = assignment.column();
                    InsertMetamodel.checkKeyOwnership(entity, column, lookup, MqCode.MQ1004);
                    String toOne = rootEntity().getSimpleName() + "." + column.name();
                    var key = lookup.mapping(rootEntity(), column.name()).orElse(null);
                    if (key == null || key.access() != ForeignKeyMapping.Access.UPDATABLE) {
                        throw new ModelQueryDefinitionException(MqCode.MQ1004, column + ": " + toOne
                                + (key == null ? " has no confirmed writable mapping" : " is read-only")
                                + "; use a parameterized native update of every foreign key column");
                    }
                    throw new ModelQueryDefinitionException(MqCode.MQ1004, assignment.column() + ": a bulk update "
                            + "assigns the to-one " + toOne + ", whose target the provider always joins, as a "
                            + "soft-deleted one, so it would not write the foreign key, but the root's own id or "
                            + "nothing; use throughEntities(), which writes it through its mapping");
                }
            }
        }
        var copies = new ArrayList<KeyCopy>();
        var rendered = render(cb, options, references, null, false, copies, true);
        WriteRendering.checkForeignKeys(rendered.joins(), lookup);
        checkCopies(rendered, copies, lookup);
        if (!definition.entityMode()) {
            for (var assignment : definition.assignments()) {
                if (assignment instanceof Assignment.Value<?, ?> || assignment instanceof Assignment.Null<?, ?>) {
                    InsertMetamodel.pairValue(rendered.update().getRoot().getModel(), assignment.column(), lookup,
                            MqCode.MQ1004, () -> assignment instanceof Assignment.Value<?, ?>);
                }
            }
        }
    }

    private static <E> void checkCopies(Rendered<E> rendered, List<KeyCopy> copies, ForeignKeyLookup lookup) {
        for (var copy : copies) {
            Root<E> from = rendered.update().getRoot();
            InsertMetamodel.checkCopy(from.getModel(), copy.column(), copy.column().name(), copy.assigned(),
                    InsertMetamodel.Copy.BULK, from, copy.value(), lookup);
        }
    }

    /** An expression {@code value} rendered for {@code column}, whose path in the update is {@code assigned}. */
    private record KeyCopy(ColumnField<?, ?, ?> column, Bindable<?> assigned, Expression<?> value) {}

    /** The assignments worth inspecting on each execution. Holds neither the definition nor the metamodel. */
    @EngineFacing
    public static final class ValueColumns {
        private final Map<Integer, List<InsertMetamodel.EntityValue>> values = new LinkedHashMap<>();

        private ValueColumns() {}
    }

    /** Plan the value walks once per definition and factory. */
    @EngineFacing
    public ValueColumns valueColumns(Metamodel model, ForeignKeyLookup lookup) {
        var plan = new ValueColumns();
        if (definition.entityMode()) {
            return plan;
        }
        EntityType<E> entity = model.entity(rootEntity());
        List<Class<?>> types = InsertMetamodel.entityTypes(model);
        var assignments = definition.assignments();
        for (int i = 0; i < assignments.size(); i++) {
            var assignment = assignments.get(i);
            if (assignment instanceof Assignment.Value<?, ?> value) {
                var parts = InsertMetamodel.entities(model, entity, value.column(), MqCode.MQ1004, lookup, types,
                        false);
                if (!parts.isEmpty()) {
                    plan.values.put(i, parts);
                }
            }
        }
        return plan;
    }

    /** Check the supplied instances on every execution, even after successful definition checks. */
    @EngineFacing
    public void checkForeignKeyValues(EntityManager em, ValueColumns plan, ForeignKeyValues values) {
        if (!definition.entityMode()) {
            var assignments = definition.assignments();
            plan.values.forEach((index, parts) -> {
                var value = (Assignment.Value<?, ?>) assignments.get(index);
                Object supplied = attributeValue(value);
                for (var part : parts) {
                    part.check(em, value.column(), supplied, MqCode.MQ1004, values);
                }
            });
        }
    }

    /** The primary key the update chooses rows by, whose columns a key select reads (D-63). */
    public PrimaryKey<M, ?> primaryKey() {
        return definition.primaryKey();
    }

    /** The update's {@code chunked(...)} options, or empty without them (R-WRT-11, R-WRT-17). */
    public Optional<ChunkOptions> chunkOptions() {
        return Optional.ofNullable(definition.chunkOptions());
    }

    /**
     * The key of {@code chunked(options, startAfter)} converted to its attribute value (a list of component values
     * for a composite key), or empty without one: a chunked write's first key select starts after it (R-WRT-20).
     * Converted when the definition was built.
     */
    @EngineFacing
    public Optional<Object> startAfter() {
        return Optional.ofNullable(definition.startAfter());
    }

    /**
     * The model key, the type {@code whereKey} takes, of {@code attributeKey}, a key as a key select returns it:
     * {@link ChunkedWriteException} reports its keys so (R-WRT-20, D-63).
     */
    @EngineFacing
    public Object modelKey(Object attributeKey) {
        return WriteRendering.modelKey(definition.primaryKey(), Objects.requireNonNull(attributeKey, "attributeKey"));
    }

    private BuiltQuery<M> keySelect(CriteriaBuilder cb, RenderOptions options, List<Object> keys) {
        Objects.requireNonNull(cb, "cb");
        Objects.requireNonNull(options, "options");
        return WriteRendering.keySelect(keys, definition.rows().where(), definition.primaryKey(), rootEntity(), cb,
                options, modelName(), true);
    }

    /**
     * The distinct keys of {@code whereKey} or {@code whereKeys}, each converted to its attribute value (a list of
     * component values for a composite key), in first-seen order; empty when the rows were chosen without keys. Each
     * distinct key is written once. Converted, deduplicated and copied when the definition was built (R-WRT-08, D-63,
     * D-66).
     */
    @EngineFacing
    public Optional<List<Object>> distinctKeys() {
        return Optional.ofNullable(definition.rows().keys());
    }

    /** The write's own {@code persistenceContext(...)}, which wins over the executor's configured mode (D-62). */
    public Optional<PersistenceContextMode> persistenceContext() {
        return Optional.ofNullable(definition.persistenceContext());
    }

    /**
     * Whether the update was built {@code throughEntities()}: an executor then loads the matched entities chunk by
     * chunk and writes them through the {@code EntityManager} instead of rendering a bulk statement (R-WRT-41,
     * R-WRT-42).
     */
    @EngineFacing
    @Incubating
    public boolean entityMode() {
        return definition.entityMode();
    }

    /**
     * Renders the load of one chunk of an update {@code throughEntities()}: the root entities whose key is among
     * {@code keys}, the keys a {@link #buildKeySelect key select} chose, that the {@code where} tree still chooses,
     * rendered as {@link #buildWrite(CriteriaBuilder, RenderOptions, BiFunction)} renders it, so each entity comes
     * once; a row that stopped matching since the key select is not loaded (R-WRT-17, R-WRT-42).
     *
     * @param keys attribute-value keys, as a key select's rows hold them
     * @throws IllegalArgumentException for empty {@code keys}
     */
    @EngineFacing
    @Incubating
    public EntityLoad<E> buildEntityLoad(CriteriaBuilder cb, RenderOptions options, List<?> keys) {
        return WriteRendering.entityLoad(cb, options, keys, definition.rows().where(), definition.primaryKey(),
                rootEntity());
    }

    /**
     * The root attribute each value or NULL assignment writes, in the order assigned, which an update
     * {@code throughEntities()} sets on each loaded entity; a list that throws on mutation (R-WRT-42). An entity-mode
     * update has no {@code setExpression} assignment ({@code MQ1610}).
     */
    @EngineFacing
    @Incubating
    public List<String> assignedAttributes() {
        return valueAssignments().stream().map(assignment -> assignment.column().name()).toList();
    }

    /**
     * The values of {@link #assignedAttributes()}, at the same index: each passed through its column's converter, a
     * NULL assignment's {@code null}, and a to-one's the target's id, as a bulk update binds them (R-WRT-14,
     * R-WRT-42). A list that throws on mutation; each call converts again.
     */
    @EngineFacing
    @Incubating
    public List<Object> assignedValues() {
        var values = new ArrayList<Object>();
        for (Assignment<M, ?> assignment : valueAssignments()) {
            values.add(assignment instanceof Assignment.Value<M, ?> value ? attributeValue(value) : null);
        }
        return Collections.unmodifiableList(values);
    }

    private List<Assignment<M, ?>> valueAssignments() {
        return definition.assignments().stream().filter(assignment -> !expression(assignment)).toList();
    }

    private static <C> Object attributeValue(Assignment.Value<?, C> value) {
        return value.column().toAttribute(value.value());
    }

    /**
     * A rendered update: the statement and the context that rendered it. An executor binds the context's
     * {@code Expr.value} parameters on the statement it creates and counts its repeated expression binds (R-COL-26,
     * R-COL-19, D-80).
     *
     * @param update the statement
     * @param joins the context that rendered it
     */
    @EngineFacing
    public record Rendered<E>(CriteriaUpdate<E> update, JoinContext joins) {}

    /** Renders the whole update or a chunk of its requested keys, checking the expressions it will run (R-WRT-57). */
    @EngineFacing
    public Rendered<E> buildCheckedWrite(CriteriaBuilder cb, RenderOptions options,
            BiFunction<Class<?>, Object, ?> references, ForeignKeyLookup lookup, List<?> chunk) {
        return checkedWrite(cb, options, references, lookup,
                WriteRendering.keysToRender(distinctKeys().orElse(null), chunk), false);
    }

    /** Renders a run of selected keys with the same checks as the whole update (R-WRT-57). */
    @EngineFacing
    public Rendered<E> buildCheckedWrite(CriteriaBuilder cb, RenderOptions options,
            BiFunction<Class<?>, Object, ?> references, ForeignKeyLookup lookup, List<?> keys, boolean rootTermsOnly) {
        return checkedWrite(cb, options, references, lookup, WriteRendering.selectedKeys(keys), rootTermsOnly);
    }

    private Rendered<E> checkedWrite(CriteriaBuilder cb, RenderOptions options,
            BiFunction<Class<?>, Object, ?> references, ForeignKeyLookup lookup, List<Object> keys,
            boolean rootTermsOnly) {
        // A function can return a different type on the next execution, even within the same definition.
        var copies = new ArrayList<KeyCopy>();
        var rendered = render(cb, options, references, keys, rootTermsOnly, copies, false);
        checkCopies(rendered, copies, lookup);
        return rendered;
    }

    private Rendered<E> render(CriteriaBuilder cb, RenderOptions options,
            BiFunction<Class<?>, Object, ?> references, List<Object> keys, boolean rootTermsOnly) {
        return render(cb, options, references, keys, rootTermsOnly, null, false);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private Rendered<E> render(CriteriaBuilder cb, RenderOptions options,
            BiFunction<Class<?>, Object, ?> references, List<Object> keys, boolean rootTermsOnly,
            List<KeyCopy> copies, boolean scratch) {
        Objects.requireNonNull(cb, "cb");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(references, "references");
        Class<E> type = rootEntity();
        CriteriaUpdate<E> update = cb.createCriteriaUpdate(type);
        Root<E> from = update.from(type);
        JoinContext ctx = JoinContext.of(from, cb, update, options);
        EntityType<E> entity = from.getModel();
        // Expressions first, so one reading a column a plain assignment writes sees the old value on MySQL too.
        for (Assignment<M, ?> assignment : definition.assignments()) {
            if (assignment instanceof Assignment.Expression expression) {
                Path path = expressionPath(expression.column(), from, ctx, entity);
                setCopied(update, path, (Expression) expression.expression().apply(path, cb), expression.column(),
                        copies);
            } else if (assignment instanceof Assignment.Computed computed) {
                // Evaluated per written row: a sequence gives each row its own value (R-WRT-53).
                setCopied(update, (Path) expressionPath(computed.column(), from, ctx, entity),
                        computed.value().expression(ctx), computed.column(), copies);
            }
        }
        for (Assignment<M, ?> assignment : definition.assignments()) {
            if (!expression(assignment)) {
                assign(update, from, ctx, entity, assignment, cb, references,
                        scratch && !definition.entityMode());
            }
        }
        Optional<SingularAttribute<?, ?>> versionAttribute = WriteRendering.version(entity);
        if (!definition.keepVersion()) {
            versionAttribute.ifPresent(version -> {
                Path path = from.get(version.getName());
                Object next = nextVersion(path, cb);
                if (next instanceof Expression expression) {
                    setTo(update, path, expression);
                } else {
                    setBound(update, path, next, ctx, entity.getJavaType().getSimpleName() + "." + version.getName()
                            + ": the version increment under inline value handling");
                }
            });
        }
        var where = WriteRendering.rows(keys, definition.rows().where(), definition.primaryKey(),
                update, from, ctx, cb, options, rootTermsOnly);
        SingularAttribute<?, ?> version = expectedVersionAttribute(entity, versionAttribute);
        if (version != null) {
            Path<?> path = from.get(version.getName());
            Object expected = definition.expectedVersion();
            where.add(ctx.renderOptions().inlinesValues()
                    ? cb.equal(path, bound(ctx, path, expected, entity.getJavaType().getSimpleName() + "."
                            + version.getName() + ": the expected version under inline value handling"))
                    : cb.equal(path, expected));
        }
        if (!where.isEmpty()) {
            update.where(where.toArray(Predicate[]::new));
        }
        ctx.finish();
        return new Rendered<>(update, ctx);
    }

    /**
     * @throws ModelQueryDefinitionException {@code MQ1001} when the column's type is not the target's id type, nor for
     *     a to-one inside an embeddable the target's
     */
    private static void checkToOneId(EntityType<?> entity, ColumnField<?, ?, ?> column, EntityType<?> target) {
        Class<?> idType = InsertMetamodel.idType(target);
        if (idType != null && idType != column.attributeType() && !byEntity(column, target)
                && !InsertMetamodel.narrowsId(column.attributeType(), target)) {
            throw InsertMetamodel.notTheId(entity, column, target);
        }
    }

    /** Whether {@code column}, a to-one to {@code target} inside an embeddable, holds the target itself. */
    static boolean byEntity(ColumnField<?, ?, ?> column, EntityType<?> target) {
        return column.name().indexOf('.') >= 0 && column.attributeType() == target.getJavaType();
    }

    /**
     * The path an expression is assigned to and reads: a to-one inside an embeddable by its target's id is the foreign
     * key column, as {@link ColumnField#path} renders one of the root; any other column is its own path.
     */
    private static Path<?> expressionPath(ColumnField<?, ?, ?> column, Root<?> from, JoinContext ctx,
            EntityType<?> entity) {
        SingularAttribute<?, ?> id = column.name().indexOf('.') < 0 ? null
                : column.idOf(InsertMetamodel.toOne(entity, column.name()));
        if (id == null) {
            return column.path(ctx);
        }
        ctx.readByForeignKey(column, entity.getJavaType()); // the executor asks the provider for its join (MQ1004)
        return ModelInsert.path(from, column.name()).get(id.getName());
    }

    /**
     * One value or NULL assignment; a to-one attribute written by id binds a reference to the target (R-WRT-14), and
     * one inside an embeddable by its entity that entity. Under inline value handling a value binds as an explicit
     * parameter by {@link ValueOperands#valueOperand}'s rule, and a reference as a parameter typed by the target
     * entity, whose class alone gives its mapping (R-FLT-08, D-177).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <E> void assign(CriteriaUpdate<E> update, Root<E> from, JoinContext ctx, EntityType<E> entity,
            Assignment<?, ?> assignment, CriteriaBuilder cb, BiFunction<Class<?>, Object, ?> references,
            boolean scratch) {
        ColumnField column = assignment.column();
        EntityType<?> target = toOneTarget(entity, column.name());
        Path path;
        if (target == null) {
            path = column.path(ctx);
        } else {
            checkToOneId(entity, column, target); // an executor ran it in checkMetamodel already
            path = ModelInsert.path(from, column.name());
        }
        if (assignment instanceof Assignment.Value value) {
            Object attribute = column.toAttribute(value.value());
            if (target == null) {
                attribute = InsertMetamodel.storedValue(entity, column.name(), attribute);
                setBound(update, path, attribute, ctx, column + ": the update assignment under inline value handling");
            } else if (scratch) {
                // A scratch render must not touch em.getReference before supplied values have been checked.
                setTo(update, path, cb.parameter(target.getJavaType()));
            } else {
                // Only a derived id reports no type. A column of a reported id type holds no entity to bind or check.
                Object reference = byEntity(column, target) || InsertMetamodel.idType(target) == null
                        && target.getJavaType().isInstance(attribute) ? attribute
                                : references.apply(target.getJavaType(), attribute);
                if (reference == null || !ctx.renderOptions().inlinesValues()) {
                    setValue(update, path, reference);
                } else {
                    ParameterExpression parameter = cb.parameter(target.getJavaType());
                    ctx.sink().add(parameter, reference);
                    setTo(update, path, parameter);
                }
            }
        } else {
            if (target == null) {
                setValue(update, path, null); // the provider's own null, so a JPA converter sees it
            } else {
                setTo(update, path, cb.nullLiteral(path.getJavaType()));
            }
        }
    }

    private static <Y> void setTo(CriteriaUpdate<?> update, Path<Y> path, Expression<? extends Y> value) {
        update.set(path, value);
    }

    /** Assigns an expression and adds it to {@code copies}, unless that is {@code null}. */
    private static <Y> void setCopied(CriteriaUpdate<?> update, Path<Y> path, Expression<? extends Y> value,
            ColumnField<?, ?, ?> column, List<KeyCopy> copies) {
        setTo(update, path, value);
        if (copies != null) {
            copies.add(new KeyCopy(column, path.getModel(), value));
        }
    }

    /**
     * Assigns {@code value} to {@code path}: as is under the default setting, which the provider binds; under inline
     * value handling, a value other than {@code null} through {@link #bound}, {@code label} naming the assignment.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void setBound(CriteriaUpdate<?> update, Path path, Object value, JoinContext ctx, String label) {
        if (value == null || !ctx.renderOptions().inlinesValues()) {
            setValue(update, path, value);
        } else {
            setTo(update, path, (Expression) bound(ctx, path, value, label));
        }
    }

    /**
     * {@code value}, a value of {@code path}'s attribute, as an explicit parameter recorded in {@code ctx}: typed by
     * the path's mapping where the provider's binder types it, else by its class, which only a mapping-independent
     * value takes, else {@code MQ1502} naming {@code label} before any statement (R-FLT-08, R-FLT-21, D-177).
     */
    private static Expression<?> bound(JoinContext ctx, Path<?> path, Object value, String label) {
        return ValueOperands.valueOperand(ctx.renderOptions(), ctx.cb(), path, ColumnField.boxed(path.getJavaType()),
                value, label, ctx.sink());
    }

    /** Binds {@code value}, which the provider checks against the path's type. */
    @SuppressWarnings("unchecked")
    private static <Y> void setValue(CriteriaUpdate<?> update, Path<Y> path, Object value) {
        update.set(path, (Y) value);
    }

    /**
     * The entity the root's attribute {@code name}, its own or inside embeddables, leads to when it is a to-one
     * association, else {@code null}; the column's own path reports one that does not exist.
     */
    private static EntityType<?> toOneTarget(EntityType<?> entity, String name) {
        SingularAttribute<?, ?> toOne = InsertMetamodel.toOne(entity, name);
        return toOne != null && toOne.getType() instanceof EntityType<?> target ? target : null;
    }

    /** {@code version + 1}, or the current time for a timestamp version (R-WRT-16). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static Object nextVersion(Path path, CriteriaBuilder cb) {
        Class<?> type = ColumnField.boxed(path.getJavaType());
        if (type == Integer.class) {
            return cb.sum(path, 1);
        }
        if (type == Long.class) {
            return cb.sum(path, 1L);
        }
        if (type == Short.class) {
            return cb.sum(path, (short) 1);
        }
        if (type == BigInteger.class) {
            return cb.sum(path, BigInteger.ONE);
        }
        if (type == Instant.class) {
            return Instant.now();
        }
        if (type == LocalDateTime.class) {
            return LocalDateTime.now();
        }
        if (type == OffsetDateTime.class) {
            return OffsetDateTime.now();
        }
        if (type == Timestamp.class) {
            return new Timestamp(System.currentTimeMillis());
        }
        if (type == Date.class) {
            return new Date();
        }
        // Unreachable once checkMetamodel ran (MQ1606), which an executor does before any statement.
        throw new IllegalStateException("@Version of type " + type.getName() + " is not supported by bulk updates");
    }

    /**
     * The {@code @Version} attribute {@code expectVersion} compares, or {@code null} without {@code expectVersion}.
     *
     * @throws ModelQueryDefinitionException {@code MQ1606} for a root with no {@code @Version} attribute, or a
     *     value of another type
     */
    private SingularAttribute<?, ?> expectedVersionAttribute(EntityType<E> entity,
            Optional<SingularAttribute<?, ?>> versionAttribute) {
        Object expected = definition.expectedVersion();
        if (expected == null) {
            return null;
        }
        SingularAttribute<?, ?> version = versionAttribute.orElseThrow(() ->
                new ModelQueryDefinitionException(MqCode.MQ1606, modelName() + ": expectVersion(...) on "
                        + entity.getJavaType().getSimpleName() + ", which has no @Version attribute"));
        Class<?> type = ColumnField.boxed(version.getJavaType());
        if (!type.isInstance(expected)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1606, modelName() + ": expectVersion(...) received a "
                    + expected.getClass().getSimpleName() + ", but " + entity.getJavaType().getSimpleName() + "."
                    + version.getName() + " is " + type.getSimpleName());
        }
        return version;
    }

    private String modelName() {
        return definition.primaryKey().columns().get(0).model().getSimpleName();
    }

    /** Everything a stage holds; each stage call returns a copy with one part changed. */
    private record Draft<E, K, M>(
            TableField<E, E> root,
            PrimaryKey<M, K> primaryKey,
            List<Assignment<M, ?>> assignments,
            WriteRows rows,
            Object expectedVersion,
            boolean keepVersion,
            ChunkOptions chunkOptions,
            PersistenceContextMode persistenceContext,
            Object startAfter,
            boolean entityMode) {

        Draft<E, K, M> assign(List<Assignment<M, ?>> more) {
            var all = new ArrayList<>(assignments);
            all.addAll(more);
            return new Draft<>(root, primaryKey, List.copyOf(all), rows, expectedVersion, keepVersion, chunkOptions,
                    persistenceContext, startAfter, entityMode);
        }

        Draft<E, K, M> rows(WriteRows rows) {
            return new Draft<>(root, primaryKey, assignments, rows, expectedVersion, keepVersion, chunkOptions,
                    persistenceContext, startAfter, entityMode);
        }

        Draft<E, K, M> expect(Object version) {
            return new Draft<>(root, primaryKey, assignments, rows, version, keepVersion, chunkOptions,
                    persistenceContext, startAfter, entityMode);
        }

        Draft<E, K, M> keep() {
            return new Draft<>(root, primaryKey, assignments, rows, expectedVersion, true, chunkOptions,
                    persistenceContext, startAfter, entityMode);
        }

        Draft<E, K, M> chunk(ChunkOptions options, Object after) {
            return new Draft<>(root, primaryKey, assignments, rows, expectedVersion, keepVersion, options,
                    persistenceContext, after, entityMode);
        }

        Draft<E, K, M> throughEntities() {
            return new Draft<>(root, primaryKey, assignments, rows, expectedVersion, keepVersion, chunkOptions,
                    persistenceContext, startAfter, true);
        }

        Draft<E, K, M> mode(PersistenceContextMode mode) {
            return new Draft<>(root, primaryKey, assignments, rows, expectedVersion, keepVersion, chunkOptions, mode,
                    startAfter, entityMode);
        }

        /**
         * This draft with its keys converted to attribute values, deduplicated and copied, so the definition keeps
         * what {@code build()} saw whatever the caller does with its lists afterwards (INV-9, D-66).
         *
         * @throws IllegalArgumentException for a composite key with the wrong number of components
         */
        Draft<E, K, M> canonical() {
            WriteRows chosen = rows.keys() == null ? rows
                    : rows.withKeys(WriteRendering.distinctKeys(primaryKey, rows.keys()));
            Object after = startAfter == null ? null
                    : WriteRendering.distinctKeys(primaryKey, List.of(startAfter)).get(0);
            return new Draft<>(root, primaryKey, assignments, chosen, expectedVersion, keepVersion, chunkOptions,
                    persistenceContext, after, entityMode);
        }

        /**
         * Checks and builds.
         *
         * @throws ModelQueryDefinitionException {@code MQ1601}, {@code MQ1602}, {@code MQ1604}, {@code MQ1605},
         *     {@code MQ1606}, {@code MQ1609} or {@code MQ1610}, as {@link Options#build()} states
         */
        ModelUpdate<E, M> build() {
            String model = primaryKey.columns().get(0).model().getSimpleName();
            rows.check(model);
            var keyAttributes = new HashSet<String>();
            for (ColumnField<M, ?, ?> key : primaryKey.columns()) {
                keyAttributes.add(key.name());
            }
            Set<String> assigned = new HashSet<>();
            for (Assignment<M, ?> assignment : assignments) {
                ColumnField<M, ?, ?> column = assignment.column();
                // The type check lets a join back to the root's own entity type through (R-WRT-06).
                if (!column.table().key().equals(root.key())) {
                    throw new ModelQueryDefinitionException(MqCode.MQ1604, column + ": sits on the "
                            + column.table().describe() + ", not on the root " + root.rootEntity().getSimpleName()
                            + "; an update writes only the root's own columns");
                }
                if (keyAttributes.contains(column.name())) {
                    throw new ModelQueryDefinitionException(MqCode.MQ1605, column
                            + ": a primary-key column is never assigned; whereKey(...) chooses the row");
                }
                if (assignment instanceof Assignment.Computed<M, ?> && column.converterClass() != null) {
                    throw InsertRules.converted(column); // its value, not a path, has the attribute's type
                }
                if (assignment instanceof Assignment.Expression<M, ?> && column.converterClass() != null) {
                    throw new ModelQueryDefinitionException(MqCode.MQ1609, column + ": setExpression(...) on a "
                            + "column converted by " + column.converterClass().getSimpleName() + "; the expression's "
                            + "path has the entity attribute's type, not the model's");
                }
                if (!assigned.add(column.name())) {
                    throw new ModelQueryDefinitionException(MqCode.MQ1602, column + ": assigned twice; a column "
                            + "the server sets belongs in a hand-written ColumnField, not in the update model");
                }
            }
            if (entityMode) {
                checkEntityMode(model);
            }
            if (keepVersion && expectedVersion != null && assignments.isEmpty()) {
                throw new ModelQueryDefinitionException(MqCode.MQ1606, model + ": expectVersion(...) with "
                        + "keepVersion() and nothing to write; check Changes#isEmpty() before updating");
            }
            return new ModelUpdate<>(canonical());
        }

        /** Refuses what an entity-mode update cannot honour, whatever the order it was called in (R-WRT-46). */
        private void checkEntityMode(String model) {
            var refused = new ArrayList<String>();
            for (Assignment<M, ?> assignment : assignments) {
                if (expression(assignment)) {
                    refused.add("setExpression(" + assignment.column().name() + ", ...)");
                }
            }
            if (keepVersion) {
                refused.add("keepVersion()");
            }
            if (expectedVersion != null) {
                refused.add("expectVersion(...)");
            }
            if (!refused.isEmpty()) {
                throw new ModelQueryDefinitionException(MqCode.MQ1610, model + ": throughEntities() with "
                        + String.join(", ", refused) + "; an entity-mode update sets each attribute in Java and leaves "
                        + "the @Version to the provider's flush");
            }
        }
    }

    /**
     * The first stage: the update's root, before its key.
     *
     * @param <E> the root entity
     */
    @Incubating
    public static final class Start<E> {

        private final TableField<E, E> root;

        private Start(TableField<E, E> root) {
            this.root = root;
        }

        /** The update model's key, which {@code whereKey} and {@code whereKeys} take values of (R-WRT-08). */
        public <K, M> Builder<E, K, M> primaryKey(PrimaryKey<M, K> primaryKey) {
            return new Builder<>(new Draft<>(root, Objects.requireNonNull(primaryKey, "primaryKey"), List.of(), null,
                    null, false, null, null, null, false));
        }
    }

    /**
     * The assignment stage. {@code set}, {@code setNull} and {@code setExpression} take only columns on the root
     * entity type, so most joined columns do not compile; then exactly one row choice follows (R-WRT-06, R-WRT-12).
     *
     * @param <E> the root entity
     * @param <K> the primary-key type
     * @param <M> the update model
     */
    @Incubating
    public static final class Builder<E, K, M> {

        private final Draft<E, K, M> draft;

        private Builder(Draft<E, K, M> draft) {
            this.draft = draft;
        }

        /**
         * Writes every column {@code changes} marked, NULLs included. The assignments are copied now, so changing
         * {@code changes} afterwards changes neither this builder nor an update already built (R-WRT-05, R-WRT-07).
         *
         * @throws ModelQueryDefinitionException {@code MQ1804} for an {@link Assignment.Conflict}, which only a
         *     conflict update renders: an update has no incoming row (R-WRT-51)
         */
        public Builder<E, K, M> set(Changes<M> changes) {
            var copy = new ArrayList<Assignment<M, ?>>();
            for (Assignment<M, ?> assignment : Objects.requireNonNull(changes, "changes").assignments()) {
                if (Objects.requireNonNull(assignment, "changes.assignments() element")
                        instanceof Assignment.Conflict<M, ?>) {
                    throw new ModelQueryDefinitionException(MqCode.MQ1804, assignment.column()
                            + ": a conflict update's setExpression "
                            + "in changes.assignments(); an update has no incoming row, so it takes "
                            + "ModelUpdate.setExpression instead");
                }
                copy.add(assignment);
            }
            return new Builder<>(draft.assign(copy));
        }

        /**
         * Writes {@code value} to {@code column}.
         * A to-one must supply its whole local key or execution fails with {@code MQ1004}.
         * A composite key can be written inside a SQL struct. Inside a JSON or other document it is {@code MQ1004}
         * where the provider writes all of it into one member. Use a JPQL update that assigns each id attribute
         * separately (R-WRT-57).
         * A bulk update cannot change a key shared with the row's primary key.
         * For a key referencing several other attributes, a to-one inside an embeddable takes an entity-typed
         * column and the managed result of {@code find} in this transaction. At the root, or if all key columns
         * resolve to one target embeddable, use a parameterized native statement (R-WRT-14).
         *
         * @throws ModelQueryDefinitionException {@code MQ1603} for a {@code null} value, which {@link #setNull}
         *     writes
         */
        public <C> Builder<E, K, M> set(ColumnField<M, E, C> column, C value) {
            return new Builder<>(draft.assign(List.of(Assignment.of(Objects.requireNonNull(column, "column"),
                    value))));
        }

        /**
         * Writes NULL to {@code column}. For a to-one the same key checks as {@link #set(ColumnField, Object)}
         * apply ({@code MQ1004}), without requiring a target instance.
         */
        public <C> Builder<E, K, M> setNull(ColumnField<M, E, C> column) {
            return new Builder<>(draft.assign(List.of(Assignment.ofNull(column))));
        }

        /**
         * Writes what {@code expression} returns for {@code column}'s path, an escape hatch like {@code Agg.of}.
         * Expression assignments render before the others, so one reading a column a plain assignment writes sees
         * the old value on every vendor; one reading a column another {@code setExpression} writes is
         * vendor-dependent: MySQL reads the new value, PostgreSQL and H2 the old one. A column with a converter
         * throws {@code MQ1609} at {@link Options#build()}, since the path has the entity attribute's type
         * (R-WRT-13). A to-one without its own key column, or where an expression loses part of a key or document,
         * is {@code MQ1609}. For several reported columns the provider must write each part, the key must reference
         * the primary key and the expression must return the column's entity type on each execution. A column
         * declared as the composite id is {@code MQ1001}. Assign each id attribute in a JPQL update or every
         * foreign key column in a parameterized native update (R-WRT-14, R-WRT-57).
         */
        public <C> Builder<E, K, M> setExpression(ColumnField<M, E, C> column,
                BiFunction<Path<C>, CriteriaBuilder, Expression<? extends C>> expression) {
            return new Builder<>(draft.assign(List.of(new Assignment.Expression<>(column, expression))));
        }

        /**
         * Writes {@code value}, an expression reading no column and binding nothing (e.g. {@code Expr.nextval}),
         * evaluated per written row: each row a chunked update writes gets its own value. It renders with the other
         * expression assignments, and a column with a converter throws {@code MQ1609} at {@link Options#build()},
         * as {@link #setExpression(ColumnField, BiFunction)} does (R-WRT-53). The same rule for a to-one applies on
         * each execution (R-WRT-57).
         *
         * @throws ModelQueryDefinitionException {@code MQ1613} for an expression that reads a column or binds a
         *     parameter
         */
        @Incubating
        public <C> Builder<E, K, M> setExpression(ColumnField<M, E, C> column, ExpressionField<M, ? extends C> value) {
            return new Builder<>(draft.assign(List.of(new Assignment.Computed<>(column, value))));
        }

        /** Writes the row whose key is {@code key}; a {@code where} may narrow it, then {@code expectVersion}. */
        public Keyed<E, K, M> whereKey(K key) {
            return new Keyed<>(draft.rows(WriteRows.key(key)));
        }

        /**
         * Writes the rows whose keys are in {@code keys}; a {@code where} may narrow them. An empty collection
         * affects nothing and runs no SQL (R-WRT-08, R-WRT-12).
         */
        public Narrowable<E, K, M> whereKeys(Collection<? extends K> keys) {
            return new Narrowable<>(draft.rows(WriteRows.keys(keys)));
        }

        /**
         * Writes the rows {@code filters} matches: it receives an empty {@link Filters}, and every filter it adds is
         * ANDed. It runs once, here, as {@link ModelQuery.Builder#where} does. If every filter is skipped,
         * {@link Options#build()} throws {@code MQ1601}; {@link #all()} is the only way to write every row (R-WRT-12).
         */
        public Resumable<E, K, M> where(UnaryOperator<Filters<M>> filters) {
            return new Resumable<>(draft.rows(WriteRows.where(FilterGroup.collect(
                    draft.root().rootEntity(), Objects.requireNonNull(filters, "filters")))));
        }

        /** Writes every row; no {@code where} follows (R-WRT-12). */
        public Resumable<E, K, M> all() {
            return new Resumable<>(draft.rows(WriteRows.everyRow()));
        }
    }

    /**
     * The options stage, after the row choice: no further {@code where} or {@code all()} compiles (R-WRT-12).
     *
     * @param <E> the root entity
     * @param <K> the primary-key type
     * @param <M> the update model
     */
    @Incubating
    public static sealed class Options<E, K, M> permits Versioned, Narrowable, Resumable {

        final Draft<E, K, M> draft;

        private Options(Draft<E, K, M> draft) {
            this.draft = draft;
        }

        /**
         * Leaves the root's {@code @Version} attribute as it is, instead of incrementing it (R-WRT-16). An increment
         * leaves a version that is {@code NULL} as it is too, so optimistic locking does not see the write to such a
         * row: fill the column first.
         */
        public Options<E, K, M> keepVersion() {
            return new Options<>(draft.keep());
        }

        /**
         * Writes in chunks, as {@code options} states: each selects the next keys in key order, then writes them, so
         * no row is written twice and an update that leaves its rows matching terminates (R-WRT-17). With
         * {@code commitEachChunk()} each chunk commits on its own (R-WRT-19, R-WRT-20).
         */
        public Options<E, K, M> chunked(ChunkOptions options) {
            return new Options<>(draft.chunk(Objects.requireNonNull(options, "options"), null));
        }

        /** What the write does to the persistence context afterwards, over the executor's configured mode (D-62). */
        public Options<E, K, M> persistenceContext(PersistenceContextMode mode) {
            return new Options<>(draft.mode(Objects.requireNonNull(mode, "mode")));
        }

        /**
         * Writes through the entities instead of one bulk statement: each chunk selects its keys as
         * {@link #chunked(ChunkOptions)} does, loads those entities with one query, sets the assignments on them and
         * flushes, so entity callbacks, the provider's listeners, audits, Bean Validation and cascades run. Always
         * chunked: without {@code chunked(...)} the configured bulk-write chunk size applies. The count is the rows
         * matched, not the rows the provider wrote. With {@link PersistenceContextMode#CLEAR} the persistence context
         * is cleared after each chunk, and with {@code commitEachChunk()} the caller's is also cleared after the last
         * chunk; with {@code KEEP} it grows with every matched row. The flush checks and increments a
         * {@code @Version}: its {@code OptimisticLockException} reaches the caller as is, or with
         * {@code commitEachChunk()} as a {@link ChunkedWriteException} to resume after. The configured query timeout
         * applies to the key select and the load, not to the flush's statements (R-WRT-41 to R-WRT-47).
         *
         * <p>The provider's own write rules hold, as for any entity change: an attribute mapped
         * {@code @Column(updatable = false)}, or any attribute of a Hibernate {@code @Immutable} entity, a write
         * assignment's included, is written by the bulk statement but not here, while the count still says the row
         * matched (R-WRT-43, D-119).
         *
         * <p>{@code keepVersion()}, {@code expectVersion(...)} and {@code setExpression(...)} cannot be honoured on
         * entities: combined with this, in any order, {@link #build()} throws {@code MQ1610}. That happens when the
         * definition is built (for a {@code static final} constant, at class initialization), not at compile time.
         */
        @Incubating
        public Options<E, K, M> throughEntities() {
            return new Options<>(draft.throughEntities());
        }

        /**
         * Checks the definition and returns it, its keys converted, deduplicated and copied (D-66).
         *
         * @throws IllegalArgumentException for a composite key with the wrong number of components
         * @throws ModelQueryDefinitionException {@code MQ1601} when the rows were chosen by a {@code where} whose
         *     every filter was skipped, {@code MQ1602} for a column assigned twice, {@code MQ1604} for a column not
         *     on the root, as through a self-referencing join, {@code MQ1605} for a column of the primary key,
         *     {@code MQ1606} for {@code expectVersion} with {@code keepVersion} and nothing to write, {@code MQ1609}
         *     for {@code setExpression} on a column with a converter, {@code MQ1610} for {@code throughEntities()}
         *     with {@code keepVersion()}, {@code expectVersion(...)} or a {@code setExpression(...)}
         */
        public ModelUpdate<E, M> build() {
            return draft.build();
        }
    }

    /**
     * A single-key update, which may expect the row's version.
     *
     * @param <E> the root entity
     * @param <K> the primary-key type
     * @param <M> the update model
     */
    @Incubating
    public static sealed class Versioned<E, K, M> extends Options<E, K, M> permits Keyed {

        private Versioned(Draft<E, K, M> draft) {
            super(draft);
        }

        /**
         * Writes the row only while its {@code @Version} attribute is {@code version}; zero rows written then throws
         * JPA's {@code OptimisticLockException}. A root with no {@code @Version}, or a value of the wrong type,
         * throws {@code MQ1606} on the definition's first execution (R-WRT-16, D-61). Call it before
         * {@code keepVersion()}, which returns the plain options stage (D-64).
         */
        public Options<E, K, M> expectVersion(Object version) {
            return new Options<>(draft.expect(Objects.requireNonNull(version, "version")));
        }
    }

    /**
     * The stage after {@code whereKey}: one {@code where} may narrow the row, then {@code expectVersion}.
     *
     * @param <E> the root entity
     * @param <K> the primary-key type
     * @param <M> the update model
     */
    @Incubating
    public static final class Keyed<E, K, M> extends Versioned<E, K, M> {

        private Keyed(Draft<E, K, M> draft) {
            super(draft);
        }

        /** Narrows the row by {@code filters}, ANDed with the key; skipping every filter leaves the key alone. */
        public Versioned<E, K, M> where(UnaryOperator<Filters<M>> filters) {
            return new Versioned<>(draft.rows(draft.rows().and(FilterGroup.collect(
                    draft.root().rootEntity(), Objects.requireNonNull(filters, "filters")))));
        }
    }

    /**
     * The stage after {@code whereKeys}: one {@code where} may narrow the rows.
     *
     * @param <E> the root entity
     * @param <K> the primary-key type
     * @param <M> the update model
     */
    @Incubating
    public static final class Narrowable<E, K, M> extends Options<E, K, M> {

        private Narrowable(Draft<E, K, M> draft) {
            super(draft);
        }

        /** Narrows the rows by {@code filters}, ANDed with the keys; skipping every filter leaves the keys alone. */
        public Options<E, K, M> where(UnaryOperator<Filters<M>> filters) {
            return new Options<>(draft.rows(draft.rows().and(FilterGroup.collect(
                    draft.root().rootEntity(), Objects.requireNonNull(filters, "filters")))));
        }
    }

    /**
     * The options stage of an update that chose its rows by {@code where} or {@code all()}, whose chunks run in key
     * order, so a chunked write can resume after a key.
     *
     * @param <E> the root entity
     * @param <K> the primary-key type
     * @param <M> the update model
     */
    @Incubating
    public static final class Resumable<E, K, M> extends Options<E, K, M> {

        private Resumable(Draft<E, K, M> draft) {
            super(draft);
        }

        @Override
        public Resumable<E, K, M> keepVersion() {
            return new Resumable<>(draft.keep());
        }

        @Override
        public Resumable<E, K, M> chunked(ChunkOptions options) {
            return new Resumable<>(draft.chunk(Objects.requireNonNull(options, "options"), null));
        }

        /**
         * Writes in chunks as {@link #chunked(ChunkOptions)} does, starting after {@code startAfter}: only rows whose
         * key comes after it in key order are written. Given a {@link ChunkedWriteException#lastCommittedKey()}, it
         * resumes the write that threw; that is safe after an in-doubt chunk only once its keys were checked
         * (R-WRT-20, D-63).
         */
        public Resumable<E, K, M> chunked(ChunkOptions options, K startAfter) {
            return new Resumable<>(draft.chunk(Objects.requireNonNull(options, "options"),
                    Objects.requireNonNull(startAfter, "startAfter")));
        }

        @Override
        public Resumable<E, K, M> persistenceContext(PersistenceContextMode mode) {
            return new Resumable<>(draft.mode(Objects.requireNonNull(mode, "mode")));
        }

        @Incubating
        @Override
        public Resumable<E, K, M> throughEntities() {
            return new Resumable<>(draft.throughEntities());
        }
    }
}
