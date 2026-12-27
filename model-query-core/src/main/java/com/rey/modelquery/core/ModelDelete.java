package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaDelete;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.metamodel.Metamodel;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * An immutable bulk-delete definition: the rows to delete, and how the delete runs. Like a {@link ModelQuery} it holds
 * no Criteria object, so one instance can be shared by any number of threads (INV-9). A soft delete is a
 * {@link ModelUpdate}.
 *
 * <p>A delete loads no entity and runs no lifecycle callback, cascade, Bean Validation or Envers audit: those stay
 * with JPA entity writes (R-WRT-01).
 *
 * <p>When deleting can touch multiple tables, a sub-query or an opaque term makes a bulk delete select
 * keys before Hibernate changes collection, subclass or secondary rows (R-WRT-11). The delete re-checks only
 * independent root terms. Custom and isolated predicates, filter operators, non-plain reads and terms
 * containing {@code Expr.function(...)} at any depth run only on the key select. Use
 * {@link ChunkOptions#lockKeys()} to guard against a concurrent change to a selected owner.
 *
 * <p>Use {@link Options#throughEntities()} if the provider repeats a mapping sub-query on a multi-table
 * delete. The bulk form checks the mapping up front ({@code MQ4022}, D-428). With {@code commitEachChunk()},
 * a filter refusal on a chunk's manager is the cause of {@link ChunkedWriteException} ({@code MQ2502}).
 *
 * <p>Without {@code chunked(...)}, a key-first delete selects and holds all matching keys in memory before
 * writing them in runs within the vendor's limits (R-WRT-11).
 *
 * @param <E> the root entity
 * @param <M> the model whose key and filter columns the delete uses
 * @implSpec R-WRT-08, R-WRT-09, R-WRT-10, R-WRT-11, R-WRT-12, R-WRT-15, R-WRT-41, D-60, D-61, D-62, D-63
 */
@CheckReturnValue
@Incubating
public final class ModelDelete<E, M> {

    private final Draft<E, ?, M> definition;

    private ModelDelete(Draft<E, ?, M> definition) {
        this.definition = definition;
        // A write binds no param, so one its filters read is refused at its build (R-COL-40).
        var reads = new ParamReads("delete " + this);
        ConditionGroup.conditions(definition.rows().where()).forEach(reads::condition);
        reads.refuseInWrite();
    }

    /**
     * Starts a delete of {@code root}'s rows. Each stage returns a new immutable builder; the order is the key, one
     * row choice, then options (D-60).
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

    /** Whether a predicate can hide a read from the sub-query probe (R-WRT-11, D-427). */
    @EngineFacing
    public boolean hasOpaqueFilter(Set<String> opaquePaths) {
        return definition.rows().where().stream().anyMatch(term -> ConditionGroup.opaque(term, opaquePaths));
    }

    /** The entity the delete removes rows of. */
    public Class<E> rootEntity() {
        return definition.root().rootEntity();
    }

    void checkTreats(TreatChecks checks) {
        primaryKey().columns().forEach(checks::field);
        ConditionGroup.conditions(definition.rows().where()).forEach(checks::condition);
    }

    /**
     * The entity and how the rows are chosen, for the executor's log: never a key or a filter's values (D-95,
     * R-INS-05). The format is not API.
     */
    @Override
    public String toString() {
        return rootEntity().getSimpleName() + " (" + definition.rows() + ")";
    }

    /** Whether the delete runs no statement: its {@code whereKeys} received no key (R-WRT-12). */
    @EngineFacing
    public boolean writesNothing() {
        List<Object> keys = definition.rows().keys();
        return keys != null && keys.isEmpty();
    }

    /**
     * Checks the definition against {@code metamodel}, which {@code build()} cannot see (INV-7). An executor calls it
     * on the definition's first execution per {@code EntityManagerFactory}, before any statement (D-61).
     *
     * @throws ModelQueryDefinitionException {@code MQ1608} when the primary key does not name exactly the root
     *     entity's id attributes
     */
    @EngineFacing
    public void checkMetamodel(Metamodel metamodel) {
        WriteRendering.checkKey(metamodel.entity(rootEntity()), definition.root(), definition.primaryKey(),
                modelName());
    }

    /**
     * Renders the delete against {@code cb}: one {@code CriteriaDelete} choosing the keys, then the {@code where}
     * tree, on the root when it needs no join and else whole in one {@code EXISTS} over a second root correlated by
     * the key columns (R-WRT-10).
     */
    @EngineFacing
    public Rendered<E> buildWrite(CriteriaBuilder cb, RenderOptions options) {
        return render(cb, options, WriteRendering.keysToRender(distinctKeys().orElse(null), null), false);
    }

    /**
     * The bind values the repeated renderings of memoised expressions add beyond what JPA reports, for the whole
     * statement {@link #buildWrite(CriteriaBuilder, RenderOptions)} renders (R-COL-19, D-80). An executor adds them to
     * the parameters JPA reports before checking the bind limit: a chunked or key-first delete renders the same filter
     * in every round, so the whole statement's repeats bound every chunk's and key-first form's binds too (D-63).
     */
    @EngineFacing
    public int repeatedExpressionBinds(CriteriaBuilder cb, RenderOptions options) {
        return render(cb, options, WriteRendering.keysToRender(distinctKeys().orElse(null), null), false).joins()
                .repeatedExpressionBinds();
    }

    /**
     * Renders the delete as {@link #buildWrite(CriteriaBuilder, RenderOptions)} does, choosing only the keys of
     * {@code chunk}, a run of {@link #distinctKeys()}: an executor splits the keys across statements to the vendor's
     * limits (R-WRT-08, D-63).
     *
     * @param chunk attribute-value keys, as {@link #distinctKeys()} returns them
     * @throws IllegalArgumentException for an empty {@code chunk}, or on a delete without {@code whereKey} or
     *     {@code whereKeys}
     */
    @EngineFacing
    public Rendered<E> buildWrite(CriteriaBuilder cb, RenderOptions options, List<?> chunk) {
        Objects.requireNonNull(chunk, "chunk");
        return render(cb, options, WriteRendering.keysToRender(distinctKeys().orElse(null), chunk), false);
    }

    /**
     * Renders one round of a key-first or chunked delete: {@code key IN (keys)}, the keys a
     * {@link #buildKeySelect key select} chose, and the {@code where} tree as {@link #buildWrite(CriteriaBuilder,
     * RenderOptions)} renders it, or with {@code rootTermsOnly} only its root terms, the top-level {@code AND} terms
     * that need no join and no sub-query. Re-applying them means a row that stopped matching on its own columns since
     * the key select is not deleted; a change to a joined row in between is not re-checked (R-WRT-11, R-WRT-17,
     * D-63).
     *
     * @param keys attribute-value keys, as a key select's rows hold them
     * @throws IllegalArgumentException for empty {@code keys}
     */
    @EngineFacing
    public Rendered<E> buildWrite(CriteriaBuilder cb, RenderOptions options, List<?> keys,
            boolean rootTermsOnly) {
        return render(cb, options, WriteRendering.selectedKeys(Objects.requireNonNull(keys, "keys")), rootTermsOnly);
    }

    /**
     * Renders the key select of a key-first or chunked delete: the {@link #primaryKey()} columns of the rows the
     * delete chooses, {@code whereKey} or {@code whereKeys} and the {@code where} tree rendered as a read renders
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
     * @throws IllegalArgumentException for an empty {@code chunk}, or on a delete without {@code whereKey} or
     *     {@code whereKeys}
     */
    @EngineFacing
    public BuiltQuery<M> buildKeySelect(CriteriaBuilder cb, RenderOptions options, List<?> chunk) {
        Objects.requireNonNull(chunk, "chunk");
        return keySelect(cb, options, WriteRendering.keysToRender(distinctKeys().orElse(null), chunk));
    }

    /**
     * The entity types the sub-queries of the statement {@link #buildWrite(CriteriaBuilder, RenderOptions)} renders
     * read: the root's own when the {@code where} tree needs a join (R-WRT-10)
     * or a wrapped term may read it implicitly (R-WRT-11), and each type an {@code exists(...)}
     * path joins; empty when it renders none. An executor runs the delete key-first where the database refuses a
     * sub-query reading the root's table and one of these shares the root's hierarchy or table (R-WRT-11, R-VND-11,
     * D-109).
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
     * (D-423). It renders the statement, so every clause is covered. Call it once per factory, before any statement
     * (D-136).
     *
     * @throws ModelQueryDefinitionException {@code MQ1004} naming the first column it does not report
     * @implSpec R-COL-29
     */
    @EngineFacing
    public void checkForeignKeys(CriteriaBuilder cb, RenderOptions options, ForeignKeyLookup lookup) {
        Objects.requireNonNull(cb, "cb");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(lookup, "lookup");
        WriteRendering.checkForeignKeys(render(cb, options, null, false).joins(), lookup);
    }

    /** The primary key the delete chooses rows by, whose columns a key select reads (D-63). */
    public PrimaryKey<M, ?> primaryKey() {
        return definition.primaryKey();
    }

    /** The delete's {@code chunked(...)} options, or empty without them (R-WRT-11, R-WRT-17). */
    public Optional<ChunkOptions> chunkOptions() {
        return Optional.ofNullable(definition.chunkOptions());
    }

    /**
     * The key of {@code chunked(options, startAfter)} converted to its attribute value (a list of component values
     * for a composite key), or empty without one: a chunked delete's first key select starts after it (R-WRT-20).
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

    /**
     * The distinct keys of {@code whereKey} or {@code whereKeys}, each converted to its attribute value (a list of
     * component values for a composite key), in first-seen order; empty when the rows were chosen without keys. Each
     * distinct key is deleted once. Converted, deduplicated and copied when the definition was built (R-WRT-08, D-63,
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
     * Whether the delete was built {@code throughEntities()}: an executor then loads the matched entities chunk by
     * chunk and removes them through the {@code EntityManager} instead of rendering a bulk statement (R-WRT-41,
     * R-WRT-42).
     */
    @EngineFacing
    @Incubating
    public boolean entityMode() {
        return definition.entityMode();
    }

    /**
     * Renders the load of one chunk of a delete {@code throughEntities()}: the root entities whose key is among
     * {@code keys}, the keys a {@link #buildKeySelect key select} chose, that the {@code where} tree still chooses,
     * rendered as {@link #buildWrite(CriteriaBuilder, RenderOptions)} renders it, so each entity comes once; a row
     * that stopped matching since the key select is not loaded (R-WRT-17, R-WRT-42).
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

    private BuiltQuery<M> keySelect(CriteriaBuilder cb, RenderOptions options, List<Object> keys) {
        Objects.requireNonNull(cb, "cb");
        Objects.requireNonNull(options, "options");
        return WriteRendering.keySelect(keys, definition.rows().where(), definition.primaryKey(), rootEntity(), cb,
                options, modelName(), true);
    }

    private String modelName() {
        return definition.primaryKey().columns().get(0).model().getSimpleName();
    }

    /**
     * A rendered delete: the statement and the context that rendered it. An executor binds the context's
     * {@code Expr.value} parameters on the statement it creates and counts its repeated expression binds (R-COL-26,
     * R-COL-19, D-80).
     *
     * @param delete the statement
     * @param joins the context that rendered it
     */
    @EngineFacing
    public record Rendered<E>(CriteriaDelete<E> delete, JoinContext joins) {}

    private Rendered<E> render(CriteriaBuilder cb, RenderOptions options, List<Object> keys,
            boolean rootTermsOnly) {
        return render(cb, options, keys, rootTermsOnly, definition.rows().where());
    }

    /**
     * Deletes selected owners, rechecking only independent root terms (R-WRT-11, D-427).
     * An opaque branch rules out its entire disjunction or negation.
     */
    @EngineFacing
    public Rendered<E> buildMultiTableWrite(CriteriaBuilder cb, RenderOptions options, List<?> keys,
            Set<String> opaquePaths) {
        var known = definition.rows().where().stream()
                .filter(term -> !ConditionGroup.opaque(term, opaquePaths)).toList();
        return render(cb, options, WriteRendering.selectedKeys(Objects.requireNonNull(keys, "keys")), true, known);
    }

    private Rendered<E> render(CriteriaBuilder cb, RenderOptions options, List<Object> keys,
            boolean rootTermsOnly, List<Filter> terms) {
        Objects.requireNonNull(cb, "cb");
        Objects.requireNonNull(options, "options");
        CriteriaDelete<E> delete = cb.createCriteriaDelete(rootEntity());
        Root<E> from = delete.from(rootEntity());
        JoinContext ctx = JoinContext.of(from, cb, delete, options);
        List<Predicate> where = WriteRendering.rows(keys, terms, definition.primaryKey(), delete,
                from, ctx, cb, options, rootTermsOnly);
        if (!where.isEmpty()) {
            delete.where(where.toArray(Predicate[]::new));
        }
        ctx.finish();
        return new Rendered<>(delete, ctx);
    }

    /** Everything a stage holds; each stage call returns a copy with one part changed. */
    private record Draft<E, K, M>(
            TableField<E, E> root,
            PrimaryKey<M, K> primaryKey,
            WriteRows rows,
            ChunkOptions chunkOptions,
            PersistenceContextMode persistenceContext,
            Object startAfter,
            boolean entityMode) {

        Draft<E, K, M> rows(WriteRows rows) {
            return new Draft<>(root, primaryKey, rows, chunkOptions, persistenceContext, startAfter, entityMode);
        }

        Draft<E, K, M> chunk(ChunkOptions options, Object after) {
            return new Draft<>(root, primaryKey, rows, options, persistenceContext, after, entityMode);
        }

        Draft<E, K, M> mode(PersistenceContextMode mode) {
            return new Draft<>(root, primaryKey, rows, chunkOptions, mode, startAfter, entityMode);
        }

        Draft<E, K, M> throughEntities() {
            return new Draft<>(root, primaryKey, rows, chunkOptions, persistenceContext, startAfter, true);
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
            return new Draft<>(root, primaryKey, chosen, chunkOptions, persistenceContext, after, entityMode);
        }
    }

    /**
     * The first stage: the delete's root, before its key.
     *
     * @param <E> the root entity
     */
    @Incubating
    public static final class Start<E> {

        private final TableField<E, E> root;

        private Start(TableField<E, E> root) {
            this.root = root;
        }

        /** The model's key, which {@code whereKey} and {@code whereKeys} take values of (R-WRT-08). */
        public <K, M> Builder<E, K, M> primaryKey(PrimaryKey<M, K> primaryKey) {
            return new Builder<>(new Draft<>(root, Objects.requireNonNull(primaryKey, "primaryKey"), null, null,
                    null, null, false));
        }
    }

    /**
     * The row-choice stage: exactly one of {@code whereKey}, {@code whereKeys}, {@code where} or {@code all()}
     * (R-WRT-12).
     *
     * @param <E> the root entity
     * @param <K> the primary-key type
     * @param <M> the model
     */
    @Incubating
    public static final class Builder<E, K, M> {

        private final Draft<E, K, M> draft;

        private Builder(Draft<E, K, M> draft) {
            this.draft = draft;
        }

        /** Deletes the row whose key is {@code key}; a {@code where} may narrow it. */
        public Narrowable<E, K, M> whereKey(K key) {
            return new Narrowable<>(draft.rows(WriteRows.key(key)));
        }

        /**
         * Deletes the rows whose keys are in {@code keys}; a {@code where} may narrow them. An empty collection
         * affects nothing and runs no SQL (R-WRT-08, R-WRT-12).
         */
        public Narrowable<E, K, M> whereKeys(Collection<? extends K> keys) {
            return new Narrowable<>(draft.rows(WriteRows.keys(keys)));
        }

        /**
         * Deletes the rows {@code filters} matches: it receives an empty {@link Filters}, and every filter it adds is
         * ANDed. It runs once, here, as {@link ModelQuery.Builder#where} does. If every filter is skipped,
         * {@link Options#build()} throws {@code MQ1601}; {@link #all()} is the only way to delete every row
         * (R-WRT-12).
         */
        public Resumable<E, K, M> where(UnaryOperator<Filters<M>> filters) {
            return new Resumable<>(draft.rows(WriteRows.where(FilterGroup.collect(
                    draft.root().rootEntity(), Objects.requireNonNull(filters, "filters")))));
        }

        /** Deletes every row; no {@code where} follows (R-WRT-12). */
        public Resumable<E, K, M> all() {
            return new Resumable<>(draft.rows(WriteRows.everyRow()));
        }
    }

    /**
     * The options stage, after the row choice: no further {@code where} or {@code all()} compiles (R-WRT-12).
     *
     * @param <E> the root entity
     * @param <K> the primary-key type
     * @param <M> the model
     */
    @Incubating
    public static sealed class Options<E, K, M> permits Narrowable, Resumable {

        final Draft<E, K, M> draft;

        private Options(Draft<E, K, M> draft) {
            this.draft = draft;
        }

        /**
         * Deletes in chunks, as {@code options} states: each selects the next keys in key order, then deletes them, so
         * a delete never re-reads what it removed (R-WRT-17). With {@code commitEachChunk()} each chunk commits on its
         * own (R-WRT-19, R-WRT-20).
         */
        public Options<E, K, M> chunked(ChunkOptions options) {
            return new Options<>(draft.chunk(Objects.requireNonNull(options, "options"), null));
        }

        /** What the delete does to the persistence context afterwards, over the executor's configured mode (D-62). */
        public Options<E, K, M> persistenceContext(PersistenceContextMode mode) {
            return new Options<>(draft.mode(Objects.requireNonNull(mode, "mode")));
        }

        /**
         * Deletes through the entities instead of one bulk statement: each chunk selects its keys as
         * {@link #chunked(ChunkOptions)} does, loads those entities with one query and removes each, then flushes, so
         * {@code @PreRemove}/{@code @PostRemove}, the provider's listeners, audits, cascades ({@code REMOVE},
         * {@code orphanRemoval}) and the mapping's {@code @SQLDelete} run, and the provider maintains the
         * second-level cache, so nothing is evicted. A delete may therefore remove more rows than it counts: the count
         * is the entities matched, not the rows a cascade removed with them. Always chunked: without
         * {@code chunked(...)} the configured bulk-write chunk size applies. With {@link PersistenceContextMode#CLEAR}
         * the persistence context is cleared after each chunk, and with {@code commitEachChunk()} the caller's is also
         * cleared after the last chunk; with {@code KEEP} nothing is cleared, and the flush detaches the removed
         * entities itself. The flush checks a {@code @Version}: its {@code OptimisticLockException} reaches the caller
         * as is, or with {@code commitEachChunk()} as a {@link ChunkedWriteException} to resume after. The configured
         * query timeout applies to the key select and the load, not to the flush's statements. A delete has no option
         * this refuses (R-WRT-41 to R-WRT-47).
         *
         * <p>Use this mode if a multi-table bulk delete would repeat a mapping sub-query after clearing
         * related rows ({@code MQ4022}).
         */
        @Incubating
        public Options<E, K, M> throughEntities() {
            return new Options<>(draft.throughEntities());
        }

        /**
         * Checks the definition and returns it, its keys converted, deduplicated and copied (D-66).
         *
         * @throws ModelQueryDefinitionException {@code MQ1601} when the rows were chosen by a {@code where} whose
         *     every filter was skipped
         * @throws IllegalArgumentException for a composite key with the wrong number of components
         */
        public ModelDelete<E, M> build() {
            draft.rows().check(draft.primaryKey().columns().get(0).model().getSimpleName());
            return new ModelDelete<>(draft.canonical());
        }
    }

    /**
     * The stage after {@code whereKey} or {@code whereKeys}: one {@code where} may narrow the rows.
     *
     * @param <E> the root entity
     * @param <K> the primary-key type
     * @param <M> the model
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
     * The options stage of a delete that chose its rows by {@code where} or {@code all()}, whose chunks run in key
     * order, so a chunked delete can resume after a key.
     *
     * @param <E> the root entity
     * @param <K> the primary-key type
     * @param <M> the model
     */
    @Incubating
    public static final class Resumable<E, K, M> extends Options<E, K, M> {

        private Resumable(Draft<E, K, M> draft) {
            super(draft);
        }

        @Override
        public Resumable<E, K, M> chunked(ChunkOptions options) {
            return new Resumable<>(draft.chunk(Objects.requireNonNull(options, "options"), null));
        }

        /**
         * Deletes in chunks as {@link #chunked(ChunkOptions)} does, starting after {@code startAfter}: only rows whose
         * key comes after it in key order are deleted. Given a {@link ChunkedWriteException#lastCommittedKey()}, it
         * resumes the delete that threw (R-WRT-20, D-63).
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
