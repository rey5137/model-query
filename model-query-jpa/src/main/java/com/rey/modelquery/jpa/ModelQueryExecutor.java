package com.rey.modelquery.jpa;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EngineFacing;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.KeysetSlice;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.Slice;
import com.rey.modelquery.core.ValuesInsert;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Runs model queries against a JPA {@code EntityManager}. An executor holds no mutable state beyond its
 * {@code EntityManager}, so it is as thread-safe as that is. The first execution of a {@code ModelQuery}, by any
 * executor, checks that its customizer narrows every phase alike (R-QRY-09, D-21); on a query with
 * {@code primaryKeyFirst(...)} a mismatch throws {@code MQ2206} before any query runs, whatever the method (R-PAG-15).
 * A customizer that changes a statement's ordering or grouping throws {@code MQ1205} (R-QRY-11).
 *
 * <p>A query's lock ({@code ModelQuery#lock()}) is applied by {@code list}, {@code first}, {@code one} and
 * {@code byKeys} to the statement that returns the model's rows, never to a fetch plan's statements. Before any
 * statement, and before a zero limit or no keys returns nothing, a locked read throws
 * {@code ModelQueryExecutionException}: {@code MQ2211} from {@code page}, {@code count}, {@code stream} and
 * {@code export}, from {@code one(q)} with {@code SKIP_LOCKED}, and for a query whose statement has a join;
 * {@code MQ4010} when the factory's provider cannot render the lock or the root entity is on more than one table; and
 * {@code MQ2102} outside a transaction (R-EXE-14, R-VND-15).
 *
 * @param <E> the root entity type
 * @implSpec R-QRY-10, R-QRY-09, R-QRY-11, R-EXE-01, R-EXE-02, R-EXE-03, R-EXE-04, R-EXE-07, R-EXE-09, R-PAG-01,
 *     R-PAG-02, R-PAG-03, R-PAG-07, R-PAG-08, R-PAG-09, R-PAG-10, R-PAG-11, R-PAG-12, R-PAG-13, R-PAG-14, R-PAG-15,
 *     R-AGG-09, R-WRT-01, R-WRT-07, R-WRT-08, R-WRT-15, R-WRT-16, R-WRT-17, R-WRT-18, R-WRT-19, R-WRT-20,
 *     R-EXE-13, R-WRT-23, R-WRT-24, R-WRT-26, R-WRT-33, R-WRT-39, R-WRT-41, R-WRT-48, R-VND-14, D-61,
 *     R-EXE-14, R-VND-15, D-127
 */
@Incubating
public interface ModelQueryExecutor<E> {

    /**
     * An executor over {@code em} for queries rooted at {@code rootEntity}; enough to use the library without Spring
     * (INV-8). The vendor profile of {@code em}'s factory is resolved on the first call for that factory and reused
     * after (R-VND-02).
     *
     * @throws com.rey.modelquery.core.ModelQueryConfigurationException {@code MQ4002} when two discovered
     *     {@code VendorProfile}s serve one vendor, {@code MQ4012} when {@code config} declares target vendors and the
     *     factory's vendor is not one of them (R-VND-19)
     */
    static <E> ModelQueryExecutor<E> create(EntityManager em, Class<E> rootEntity, ModelQueryConfig config) {
        return new DefaultModelQueryExecutor<>(em, rootEntity, config);
    }

    /**
     * The portability check's second pass for a multi-table delete (D-427). Present only when its filter
     * requires key selection. The function builds the same statement on placeholder attribute keys.
     *
     * @param em the check's offline entity manager
     * @param config the same configuration as the key select
     * @param delete the definition whose key select the first pass reached
     * @return the statement builder, if the delete needs a separate key select
     */
    @EngineFacing
    static Optional<Function<List<?>, Query>> multiTableDeleteStatement(EntityManager em, ModelQueryConfig config,
            ModelDelete<?, ?> delete) {
        return new DefaultModelQueryExecutor<>(em, delete.rootEntity(), config).multiTableDeleteStatement(delete);
    }

    /**
     * Runs {@code q} once and returns the mapped rows in order. {@code Limit.of(0)} returns an empty list without
     * querying (R-EXE-01).
     */
    <M> List<M> list(ModelQuery<E, ?, M> q, Limit limit);

    /**
     * Reads one page of {@code q}: an exact total, a {@code hasNext} probe, or the total alone (R-EXE-02); under
     * {@code INLINE_COUNT}, the same total and {@code hasNext} as under {@code COUNT} (R-EXE-15). An invalid
     * page never reaches here: {@link PageSpec} rejects it when built (R-EXE-06). With {@code primaryKeyFirst(...)}, a
     * page whose offset is above its threshold is read in two steps, the page's primary keys in the query's order and
     * then the rows of those keys, in statements of at most the vendor's IN-list and bind-parameter limits; it holds
     * the same rows in the same order as the one-step page (R-PAG-07, R-PAG-08).
     *
     * @throws com.rey.modelquery.core.ModelQueryExecutionException for a two-step page: {@code MQ2204} for a query
     *     selecting a column through a to-many join, before any query runs (R-PAG-13), and {@code MQ2201} when a
     *     row's primary key is {@code null} (R-PAG-03); on any page of a query with {@code primaryKeyFirst(...)},
     *     {@code MQ2206} when its customizer narrows the phases differently, before any query runs (R-PAG-15)
     */
    <M> Slice<M> page(ModelQuery<E, ?, M> q, PageSpec page, CountMode mode);

    /**
     * Reads one keyset page of {@code q}: the first page, the rows after a cursor or the rows before one, of
     * {@code keyset.size()} rows, with the cursors that reach the neighbouring pages and no total (R-PAG-16). A cursor
     * is opaque, carries the boundary row's keyset values readably and is only understood by the order that issued it
     * (R-PAG-17, R-PAG-19); {@code before} reverses each key and its null rule and returns the page in the query's
     * order (R-PAG-20). The flags need no second statement (R-PAG-21), and a page through a cursor whose rows hold
     * that cursor's own primary key throws {@code MQ2205} (R-PAG-24). It needs a {@code keyset()} query and a fetch
     * plan runs on the page's content (R-PAG-16, R-PAG-23).
     *
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2207} for a query without
     *     {@code keyset()}, {@code MQ2204} for a selection read through a to-many join, {@code MQ2206} for a
     *     {@code primaryKeyFirst(...)} query whose customizer narrows the phases differently, {@code MQ2210} for a
     *     key column no codec carries, {@code MQ2209} for a cursor of another order and {@code MQ2208} for a decoded
     *     value of the wrong type or a NULL in a refusing or primary-key column, all before any query runs; after
     *     reading, {@code MQ2202} for a NULL in a refusing keyset column, {@code MQ2205} for the cursor's own key
     *     and {@code MQ2213} for adjacent duplicate primary keys without a filter-only to-many join (R-PAG-26); also
     *     {@code MQ2210} for a cursor that would be too long or hold a number over the bounds (R-PAG-18)
     * @implSpec R-PAG-16, R-PAG-17, R-PAG-18, R-PAG-19, R-PAG-20, R-PAG-21, R-PAG-22, R-PAG-23, R-PAG-24
     */
    @Incubating
    <M> KeysetSlice<M> page(ModelQuery<E, ?, M> q, KeysetSpec keyset);

    /**
     * The number of rows {@code q} returns: the number of groups for a grouped query (R-EXE-03), the number of
     * distinct roots when a to-many join would inflate it, and the number of rows when a selected column is read
     * through one (R-EXE-04). A query a customizer made {@code DISTINCT} counts its distinct rows, unless its key is
     * selected and tells them apart (R-EXE-05).
     */
    long count(ModelQuery<E, ?, ?> q);

    /**
     * Passes the rows of {@code q} to {@code body} as a stream read one at a time, and closes the stream when
     * {@code body} returns or throws, so an early exit releases the connection too (R-EXE-07, R-EXE-09). No method
     * returns an open stream, so a caller cannot leak a result set. {@code Limit.of(0)} passes an empty stream without
     * querying (R-EXE-06). For a single pass over a large result inside one transaction; keyset {@code export} is the
     * default for very large ones (R-EXE-10).
     *
     * @param body reads the stream and returns the result; it must not let the stream escape
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2101} on PostgreSQL outside a
     *     transaction, before any statement runs (R-EXE-08)
     * @throws jakarta.persistence.QueryTimeoutException when the configured timeout cancels the statement, as it opens
     *     or while {@code body} pulls its rows (R-EXE-11)
     */
    <M, R> R stream(ModelQuery<E, ?, M> q, Limit limit, Function<Stream<M>, R> body);

    /**
     * Visits the rows of {@code q} one page of {@code options.pageSize()} rows at a time, {@code
     * ModelQueryConfig.exportPageSize()} when the options leave the size open (R-QRY-15), with memory bounded by one
     * page (INV-4). Offset pages are read in a stable order, the primary key appended to the query's order (R-PAG-01).
     * Offset export drops keys seen on the previous page (R-PAG-02). Both export modes refuse a duplicate primary
     * key within one page before calling the transformer or sink, except that repeats through a filter-only
     * to-many join are dropped (R-PAG-26). A {@code keyset()}
     * query reads each page after the last row of the one before, its order closed by the primary key in the
     * direction of its last order column (R-PAG-04). A key from the previous page can return if a cursor value
     * changes on binding, a row moves past the cursor or the source has a duplicate key (R-PAG-14).
     * A {@code Float} or {@code Double} keyset column is refused at build
     * (R-QRY-13). A NULL in a keyset column needs an explicit {@code nullsFirst()} or {@code nullsLast()} (R-PAG-05).
     * An offset page past the {@code primaryKeyFirst(...)} threshold reads its primary keys first, then only the rows
     * of keys not on the previous page (R-PAG-07). A grouped query uses offset paging with its group keys appended
     * to the order. Distinct groups with equal decoded keys are both delivered on one page, but a key seen on the
     * previous page is dropped. A grouped query needs no primary key and ignores one
     * (R-PAG-11, R-PAG-12, R-AGG-09). Each page's remaining models go whole to {@code pageTransformer}, and its items
     * one at a time to {@code sink} until {@code options.limit()} is reached; neither is called for an empty page
     * (R-PAG-09). {@code Limit.of(0)} exports nothing without querying.
     *
     * @param pageTransformer receives each page's models, to batch the caller's own lookups; returns the items to sink
     * @param sink receives the items one at a time
     * @return the number of items passed to {@code sink}, which differs from the rows read when
     *     {@code pageTransformer} expands or filters (R-PAG-10)
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2203} for an ungrouped query without a
     *     primary key, and {@code MQ2204} for an ungrouped one selecting a column through a to-many join (R-PAG-13),
     *     both before any query runs;
     *     {@code MQ2201} when a row's primary key is {@code null} (R-PAG-03); {@code MQ2202} when a keyset column
     *     without explicit null precedence is NULL (R-PAG-05); {@code MQ2205} when a keyset page repeats a key of
     *     the page before (R-PAG-14); {@code MQ2213} for a duplicate primary key within one ungrouped page without
     *     a filter-only to-many join (R-PAG-26); {@code MQ2206}, before any query runs, when the customizer of a
     *     query with {@code primaryKeyFirst(...)} narrows the phases differently (R-PAG-15)
     */
    <M, S> long export(ModelQuery<E, ?, M> q, ExportOptions options,
            Function<List<M>, List<S>> pageTransformer, Consumer<S> sink);

    /**
     * The one row of {@code q}, or empty when it has none. It runs {@code list}'s statement with a limit of 2, and a
     * second row throws before any row is mapped or the fetch plan runs, so neither {@code afterMap} nor an enricher
     * sees it; the fetch plan then runs once, on the row left (R-EXE-12). Rows count as {@code list} returns them, so a
     * to-many join used only by a filter can repeat the root row; {@code Filters.exists(...)} filters without one.
     *
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2003} when {@code q} has a second row,
     *     naming a to-many join used only by a filter, if any
     * @implSpec R-EXE-12
     */
    @Incubating
    <M> Optional<M> one(ModelQuery<E, ?, M> q);

    /**
     * The first row of {@code q} in a stable order, or empty when it has none: {@code q}'s {@code orderBy}, then the
     * primary key, or the group keys of a grouped query, wherever the {@code orderBy} does not cover them, each
     * ascending with NULLs last, so every vendor returns the same row (R-EXE-12, INV-6). It runs {@code list}'s
     * statement with that order and a limit of 1, and the fetch plan on the row read. Over a source whose rows no key
     * tells apart it closes the order as an offset page does, with every selected column ascending, and returns that
     * page's first row (R-SRC-09).
     *
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2203} for a query with neither an
     *     {@code orderBy} nor a key, before any statement; a query that only aggregates has one row and needs neither
     * @throws com.rey.modelquery.core.ModelQueryDefinitionException {@code MQ2212} over such a source for a selected
     *     column that can't be ordered, before any statement
     * @implSpec R-EXE-12
     */
    @Incubating
    <M> Optional<M> first(ModelQuery<E, ?, M> q);

    /**
     * The row of {@code q} whose primary key is {@code key}, or empty: {@code key} is converted as {@code whereKey}
     * converts it and ANDed with {@code q}'s filter, so a filter that contradicts it gives empty; otherwise as
     * {@link #one(ModelQuery)} (R-EXE-12). A keyless query has {@code K = Object} and a grouped query drops its key,
     * so in both any key compiles and fails at run time.
     *
     * @throws IllegalArgumentException for a {@code null} key or component, or a composite key with the wrong number
     *     of components
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2203} for a query without a primary key,
     *     a grouped one included, before any statement; {@code MQ2213} for a duplicate key;
     *     {@code MQ2003} for repeats through a filter-only to-many join, with a {@code Filters.exists} hint
     * @implSpec R-EXE-12
     */
    @Incubating
    <K, M> Optional<M> one(ModelQuery<E, K, M> q, K key);

    /**
     * The models of {@code keys}, by key: each key is converted as {@code whereKey} converts it and ANDed with
     * {@code q}'s filter, as {@link #one(ModelQuery, Object)} does, so a filter that excludes a key's row leaves that
     * key out. The map is unmodifiable and iterates in the order of the keys' first occurrence (Java 17 has no
     * {@code SequencedMap}); a key with no row is absent, and keys a converter maps to one value share one model,
     * read once. The keys are spread over statements as primary-key-first step 2 spreads its keys, without
     * {@code primaryKeyFirstBatchSize}; every chunk is read and checked before any row is mapped, and the fetch plan
     * runs once over every row. {@code q}'s {@code orderBy} is ignored, with a {@code WARNING} once per
     * {@code ModelQuery}, since the map is in key order. Memory is the whole result (R-EXE-13).
     *
     * @throws NullPointerException for a {@code null} {@code q} or {@code keys}
     * @throws IllegalArgumentException for a {@code null} key or component, or a composite key with the wrong number
     *     of components
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2203} for a query without a primary key,
     *     a grouped one included, also for no keys; {@code MQ2213} for a duplicate key;
     *     {@code MQ2003} for repeats through a filter-only to-many join, with a {@code Filters.exists} hint;
     *     {@code MQ2005} when a
     *     row's key equals none of the requested values (a case-insensitive or padding collation)
     * @implSpec R-EXE-13
     */
    @Incubating
    <K, M> Map<K, M> byKeys(ModelQuery<E, K, M> q, Collection<? extends K> keys);

    /**
     * Writes {@code u}'s assignments to the rows it chooses, in one {@code CriteriaUpdate} per run of keys, and returns
     * the rows affected. It loads no entity and runs no lifecycle callback, cascade, Bean Validation or Envers audit:
     * those stay with JPA entity writes (R-WRT-01). {@code whereKeys} writes each distinct key once, splitting the keys
     * across statements to the vendor's limits, and returns the summed count (R-WRT-08). An update that assigns nothing
     * and expects no version, or whose {@code whereKeys} received no key, runs no SQL and returns 0 (R-WRT-07). The
     * first execution of a definition per {@code EntityManagerFactory} checks it against the JPA metamodel, before any
     * statement (D-61).
     *
     * <p>Where the profile's {@code targetTableInSubquery()} is false (MySQL) and the update would read its own table
     * in a sub-query, through a {@code where} that needs a join, an {@code exists(...)} path back to the root entity
     * type, or a root in an inheritance hierarchy, it runs key-first: it selects the matching keys in key order with
     * the query engine, then writes them in runs sized to the vendor's limits with only the root predicates
     * re-applied, the top-level {@code AND} terms that need no join and no sub-query. A row that stopped matching on
     * its own columns in between is not written; a change to a joined row in between is not re-checked. With
     * {@code chunked(ChunkOptions...lockKeys())} the keys are selected with {@code PESSIMISTIC_WRITE}, so a
     * concurrent change to a selected row waits for the write, and on MySQL the select reads current rows rather than
     * the transaction's snapshot (R-WRT-11).
     *
     * <p>Without {@code chunked(...)}, a key-first update holds all matching keys in memory, including every
     * run of {@code whereKeys}, before writing the first run. An update cannot change its own later selections.
     *
     * <p>With {@code chunked(...)} it runs in rounds on every vendor: each selects the next keys in key order, after
     * the last round's or the {@code startAfter} key, and writes them, re-applying the whole {@code where} tree, or
     * only its root predicates where it would run key-first. A round takes the options' size, else
     * {@link ModelQueryConfig#bulkWriteChunkSize()}, within the vendor's limits less the statement's own binds. The
     * rounds stop on a key select returning fewer keys than that, so an update that leaves its rows matching
     * terminates and writes each row once (R-WRT-17). They run in the caller's transaction, unless the options say
     * {@code commitEachChunk()}: then each round, its key select and its write, runs in a new transaction through
     * {@link ModelQueryConfig#chunkTransactions()}, with no transaction needed on the caller's {@code EntityManager},
     * and the rounds committed before a failed one stay committed (R-WRT-19, R-WRT-20).
     *
     * <p>Pending entity changes are flushed first, when the {@code EntityManager} is joined to a transaction.
     * Afterwards the persistence context is cleared, unless the write's {@code persistenceContext(...)}, else
     * {@link ModelQueryConfig#persistenceContextMode}, is {@code KEEP}, and the root entity is evicted from the
     * second-level cache (R-WRT-15). Clearing detaches every managed entity, not only the root's, so a later change
     * to any of them is silently not written; with {@code KEEP} the root's entities stay managed but stale.
     *
     * <p>An update {@code throughEntities()} runs those rounds, then loads each round's entities with one query, sets
     * the assignments on them, through the provider's {@link com.rey.modelquery.jpa.spi.EntityWriteSupport} when it
     * has one, and flushes, so callbacks and listeners run; it returns the rows matched. It evicts nothing, and clears
     * right after flushing the pending changes and after each round's flush unless the mode is {@code KEEP}, and the
     * caller's {@code EntityManager} once more after the last round with {@code commitEachChunk()}. The query timeout
     * applies to the key selects and the loads, not to the flushes (R-WRT-41 to R-WRT-47, D-119).
     *
     * @throws com.rey.modelquery.core.ModelQueryDefinitionException on first execution: {@code MQ1608} when the
     *     definition's primary key is not the root entity's id, {@code MQ1605} when a column writes an id or the
     *     {@code @Version} attribute, {@code MQ1606} for {@code expectVersion} on a root with no {@code @Version}
     *     attribute or with a value of another type, and for an update of a root whose {@code @Version} type cannot
     *     be incremented, unless {@code keepVersion()}, {@code MQ1001} for a to-one column of the wrong id type,
     *     {@code MQ1602} when a to-one and its target's id, one foreign key, or an embeddable and its attribute are
     *     both assigned (R-WRT-13)
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2501}, before any statement, when the
     *     {@code EntityManager} is not joined to a transaction and the write is not {@code commitEachChunk()}
     *     (R-WRT-18); key-first or chunked, {@code MQ2205} when a key select repeats a key of the preceding
     *     select (R-WRT-17); {@code throughEntities()}, {@code MQ2503} before a round changes any entity, when its load
     *     returns a proxy the persistence context held and the provider has no {@code EntityWriteSupport} to unwrap it
     *     (R-WRT-42)
     * @throws com.rey.modelquery.core.ChunkedWriteException {@code MQ2502} when a round of a
     *     {@code commitEachChunk()} write fails, carrying the committed rows, the last committed key and the keys of a
     *     round whose commit failed (R-WRT-20)
     * @throws com.rey.modelquery.core.ModelQueryConfigurationException {@code MQ4004}, before any statement, the
     *     flush included, for {@code commitEachChunk()} with no {@link ChunkTransactions} or one that cannot serve
     *     the {@code EntityManager}'s factory (R-WRT-19)
     * @throws jakarta.persistence.OptimisticLockException when {@code expectVersion} was given and no row was
     *     written: the row's version moved, or the row no longer matches (R-WRT-16); or, {@code throughEntities()}
     *     and not {@code commitEachChunk()}, when a flush finds a loaded entity's version moved (R-WRT-46)
     */
    @Incubating
    long update(ModelUpdate<E, ?> u);

    /**
     * Deletes the rows {@code d} chooses, in one {@code CriteriaDelete} per run of keys, and returns the rows affected.
     * It loads no entity and runs no lifecycle callback, cascade, Bean Validation or Envers audit: those stay with JPA
     * entity writes (R-WRT-01). {@code whereKeys} deletes each distinct key once, splitting the keys across statements
     * to the vendor's limits, and returns the summed count (R-WRT-08). A delete whose {@code whereKeys} received no key
     * runs no SQL and returns 0 (R-WRT-12). The first execution of a definition per {@code EntityManagerFactory} checks
     * it against the JPA metamodel, before any statement (D-61). The persistence context and the second-level cache are
     * handled as {@link #update} handles them (R-WRT-15), and so is a delete that runs key-first (R-WRT-11) or
     * chunked (R-WRT-17, R-WRT-19); a row a foreign key protects surfaces the provider's constraint exception
     * (R-WRT-18), as the cause of {@code MQ2502} with {@code commitEachChunk()}.
     *
     * <p>On every vendor, a bulk delete also selects keys first when deleting can touch multiple tables
     * and the filter renders any sub-query or contains an opaque term (D-427). Hibernate can remove collection,
     * subclass or secondary rows before testing the owners again. Each delete re-checks only independent root
     * predicates. Custom and isolated predicates, filter operators, non-plain reads and terms containing
     * {@code Expr.function(...)} at any depth run only on the key select. Use
     * {@link com.rey.modelquery.core.ChunkOptions#lockKeys()} to guard against a concurrent
     * change to a selected owner. Without {@code chunked(...)}, a key-first delete holds all matching keys
     * in memory, including every run of {@code whereKeys}, before deleting the first run.
     *
     * <p>Use {@code throughEntities()} when a multi-table delete would repeat a mapping sub-query after
     * clearing related rows. Selecting keys first cannot prevent the provider from repeating the predicate.
     *
     * <p>A delete {@code throughEntities()} runs those rounds, then loads each round's entities with one query, removes
     * each through the {@code EntityManager} and flushes, so callbacks, listeners, cascades ({@code REMOVE},
     * {@code orphanRemoval}) and the mapping's {@code @SQLDelete} run. It returns the entities matched, so it may
     * remove more rows than it counts. It evicts nothing, and clears after each round's flush unless the mode is
     * {@code KEEP}, and the caller's {@code EntityManager} once more after the last round with
     * {@code commitEachChunk()}. The query timeout applies to the key selects and the loads, not to the flushes
     * (R-WRT-41 to R-WRT-47).
     *
     * @throws com.rey.modelquery.core.ModelQueryDefinitionException on first execution: {@code MQ1608} when the
     *     definition's primary key is not the root entity's id
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2501}, before any statement, when the
     *     {@code EntityManager} is not joined to a transaction and the delete is not {@code commitEachChunk()}
     *     (R-WRT-18); key-first or chunked, {@code MQ2205} when a key select repeats a key of the preceding
     *     select (R-WRT-17), or {@code MQ4022} before any flush or SQL when a multi-table bulk delete repeats a
     *     mapping sub-query or a restriction whose SQL is unavailable (R-WRT-11)
     * @throws com.rey.modelquery.core.ChunkedWriteException {@code MQ2502} when a round of a
     *     {@code commitEachChunk()} delete fails (R-WRT-20), with the committed count and last key.
     *     Causes include {@code MQ4022} for a filter on the chunk's own manager and a {@code throughEntities()}
     *     flush's {@code OptimisticLockException} (R-WRT-46). Each chunk checks its filters after any caller
     *     flush and before its own SQL. Earlier chunks stay committed.
     * @throws jakarta.persistence.OptimisticLockException {@code throughEntities()} and not {@code commitEachChunk()},
     *     when a flush finds a loaded entity's version moved (R-WRT-46)
     * @throws com.rey.modelquery.core.ModelQueryConfigurationException {@code MQ4004}, before any statement, as
     *     {@link #update} throws it (R-WRT-19)
     */
    @Incubating
    long delete(ModelDelete<E, ?> d);

    /**
     * Runs {@code u} as {@link #update} does and returns the models of the rows it changed, one per row, in an
     * unspecified order, held in memory (R-WRT-50). {@code returning} supplies the root, the selection and the mapper
     * as {@code persist(persist, returning)}'s query does (R-WRT-48), and {@code E} fixes the root at compile time. The
     * rows come from the write statement itself, never from a select after it, and read each column as a tuple of a
     * read query holds it, before that column's converter.
     *
     * <p>A {@code chunked} write returns every changed row once, concatenating its chunks' rows (R-WRT-17).
     * {@code throughEntities()} and {@code commitEachChunk()} are refused, since a callback's own writes are not this
     * statement's rows and a committed chunk's are out of reach. The returning query's clauses are checked as
     * {@code persist(persist, returning)}'s are, and a selected column on a table other than the written one is
     * refused too.
     *
     * <p>{@code expectVersion(v)} with no changed row still throws {@code OptimisticLockException}, as {@link #update}
     * throws it (R-WRT-16).
     *
     * @throws com.rey.modelquery.core.ModelQueryDefinitionException on first execution, before any statement:
     *     {@code MQ1809} for a clause of the returning query R-WRT-48 refuses, for a selected column on another table,
     *     for {@code throughEntities()} or for {@code commitEachChunk()}; whatever {@link #update} throws
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ4011}, at method entry and before any
     *     statement, when the factory cannot return the rows: its vendor profile has no shape for an update, its
     *     provider has no {@code ReturningSupport}, or that support cannot render the shape, as a Hibernate line whose
     *     mutation translation calls moved cannot, or a root entity mapped to more than one table (R-VND-17)
     * @throws jakarta.persistence.OptimisticLockException as {@link #update} throws it (R-WRT-16)
     */
    @Incubating
    <R> List<R> updateReturning(ModelUpdate<E, ?> u, ModelQuery<E, ?, R> returning);

    /**
     * {@link #updateReturning}, for {@code d}: the rows a returning delete changed, and {@code MQ4011} for a delete
     * (R-WRT-50).
     *
     * <p>A delete the provider runs as more than one statement is refused too: when any entity in the root's hierarchy
     * has a soft-delete mapping, or a collection or join table the provider's delete cleans up (D-371). Read the rows,
     * then {@link #delete}.
     *
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ4011}, at method entry and before the flush
     *     and any statement, where {@link #updateReturning} throws it, or for a soft-delete mapping or a collection or
     *     join table in the root's hierarchy (R-VND-17)
     */
    @Incubating
    <R> List<R> deleteReturning(ModelDelete<E, ?> d, ModelQuery<E, ?, R> returning);

    /**
     * Runs {@code i} as {@link #insert} does and returns the models of the rows it wrote, one per row, in an
     * unspecified order, held in memory (R-WRT-50, AC-WRT-43). {@code i} is a plain insert-values, an upsert through
     * {@code onConflict(...).doUpdate(...)} or {@code doNothing()}, or an insert-select; {@code returning} supplies the
     * root, the selection and the mapper as {@code persist(persist, returning)}'s query does (R-WRT-48), and {@code E}
     * fixes the root at compile time. An upsert returns the inserted and the updated rows, never those a
     * {@code doNothing()} skipped.
     *
     * <p>A {@code chunked} write returns every written row once, concatenating its chunks' rows (R-WRT-17).
     * {@code commitEachChunk()} is refused, since a committed chunk's rows are out of reach. The returning query's
     * clauses are checked as {@code persist(persist, returning)}'s are, and a selected column on a table other than the
     * written one is refused too. An insert has no {@code throughEntities()} form, so that refusal of R-WRT-50 does not
     * arise here.
     *
     * @throws com.rey.modelquery.core.ModelQueryDefinitionException on first execution, before any statement:
     *     {@code MQ1809} for a clause of the returning query R-WRT-48 refuses, for a selected column on another table,
     *     or for {@code commitEachChunk()}; whatever {@link #insert} throws
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ4011}, at method entry and before any
     *     statement, when the factory cannot return the rows: its vendor profile has no shape for an insert, its
     *     provider has no {@code ReturningSupport}, or that support cannot render the shape, as a Hibernate line whose
     *     mutation translation calls moved cannot, or a root entity mapped to more than one table (R-VND-17)
     */
    @Incubating
    <R> List<R> insertReturning(ModelInsert<E, ?> i, ModelQuery<E, ?, R> returning);

    /**
     * Inserts {@code i}'s rows, an insert-select's or an insert-values', and returns the rows affected. It loads no
     * entity and runs no lifecycle callback, cascade, Bean Validation or Envers audit: {@link #persist} is the write
     * that runs them (R-WRT-24). It needs the provider's {@link com.rey.modelquery.jpa.spi.InsertSupport}, which
     * {@code model-query-hibernate} supplies. The first execution of a definition per {@code EntityManagerFactory}
     * checks it against the JPA metamodel and the root's generator, before any statement (D-61). The persistence
     * context and the second-level cache are handled as {@link #update} handles them (R-WRT-38).
     *
     * <p>An insert-select writes exactly the rows the equivalent read returns, a to-many source join's repeats
     * included: its select is built as the read path builds it. With {@code chunked} it runs key-first over the
     * distinct source-root ids, each chunk in the caller's transaction or, with {@code commitEachChunk()}, its own
     * (R-WRT-27, R-WRT-28).
     *
     * <p>With a conflict clause the count is the provider's, rows inserted plus rows updated, where the profile's
     * {@code conflictTargetHonoured()}; elsewhere the clause needs {@code anyUniqueKey()}, which accepts the vendor's
     * count: on MySQL a conflicting row counts 1 when skipped, filtered out or left unchanged and 2 when changed. A
     * {@code MERGE} vendor raises a unique violation for a key another transaction inserts at the same time
     * (R-WRT-35, R-WRT-36).
     *
     * @throws com.rey.modelquery.core.ModelQueryDefinitionException on first execution: {@code MQ1801} for an
     *     insert-select {@code map} between attributes of different types or reading a column off the source root,
     *     {@code MQ1802} for an id the model names against the root's generator, {@code MQ1805} for a generator or a
     *     mapping of the root that the insert cannot write, {@code MQ1806} for a chunked insert-select whose target
     *     is of one entity hierarchy with, or shares a table with, the source root or an entity the select joins, or
     *     whose tables the provider does not name, or whose source joins through a link or collection table,
     *     {@code MQ1804} for conflict columns that are not exactly a unique
     *     key the mapping declares, a conflict update assigning an id or the {@code @Version}, or assigning one
     *     foreign key, or a key column's, by a to-one and by its target's id, a vendor detecting a
     *     conflict on any unique key without {@code anyUniqueKey()}, a {@code doNothing()} the provider does not
     *     render, or a conflict update whose {@code where} reads two or more of the columns it assigns, the version
     *     increment included, unless {@code ModelQueryConfig.conflictUpdateWhereOnAssignedColumns(true)} on a vendor
     *     whose profile's {@code conflictWhereSeesEarlierAssignments()} is false (R-WRT-26, R-WRT-27, R-WRT-28,
     *     R-WRT-34, R-WRT-36)
     * @throws com.rey.modelquery.core.ChunkedWriteException {@code MQ2502} when a chunk of a
     *     {@code commitEachChunk()} insert-select fails; its keys are source-root ids (R-WRT-20, R-WRT-32)
     * @throws com.rey.modelquery.core.ModelQueryConfigurationException {@code MQ4009}, before any statement, the flush
     *     included, when no {@code InsertSupport} serves the {@code EntityManager}'s factory (R-VND-14);
     *     {@code MQ4004}, before any statement, as {@link #update} throws it (R-WRT-19)
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2501}, before any statement, when the
     *     {@code EntityManager} is not joined to a transaction and the insert is not {@code commitEachChunk()}
     *     (R-WRT-18)
     */
    @Incubating
    long insert(ModelInsert<E, ?> i);

    /**
     * Inserts {@code i}'s rows, as {@link #insert} does, and returns their keys in row order: the keys are drawn from
     * the root's generator before the statement, so a sequence, table or UUID generator can return them, and an
     * {@code IDENTITY} or assigned id cannot (R-WRT-33).
     *
     * @throws com.rey.modelquery.core.ModelQueryDefinitionException {@code MQ1801}, before any statement, for a
     *     definition with {@code commitEachChunk()}, whose failure would lose the committed rows' keys; on first
     *     execution, the codes of {@link #insert} and {@code MQ1807} when the key type is not the root's id type;
     *     {@code MQ1807} for an {@code IDENTITY} or assigned id (R-WRT-33, D-117)
     * @throws com.rey.modelquery.core.ModelQueryConfigurationException {@code MQ4009}, as {@link #insert} throws it
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2501}, as {@link #insert} throws it
     */
    @Incubating
    <K> List<K> insertReturningKeys(ValuesInsert<E, K, ?> i);

    /**
     * Writes {@code p}'s row as a new entity through JPA and returns its key. Entity attributes the model does not
     * name are written as the root's no-arg constructor leaves them, often NULL, not as the database default (unless
     * the mapping is {@code insertable = false}, generated, or the provider's dynamic insert), and a domain
     * constructor's invariants do not run.
     *
     * <p>The root is instantiated with its no-arg constructor and each model column set through the attribute's
     * metamodel member, the field or the setter beside the getter, after the column's converter; an embeddable on the
     * way is instantiated with its no-arg constructor, and a to-one column binds {@link EntityManager#getReference}.
     * Constructors, fields and setters are reached with {@code setAccessible}, so a modular application
     * {@code opens} its entity package to the library. Then {@code persist}, {@code flush},
     * {@code PersistenceUnitUtil#getIdentifier} and {@code detach} run, in that order.
     *
     * <p>It is an entity write: lifecycle callbacks, Bean Validation, Envers and the provider's insert run, with any
     * generator, {@code IDENTITY} included, the provider maintains the second-level cache, and it needs no provider
     * support. The flush writes the caller's pending changes too. {@code detach} cascades as the mapping says: a
     * to-one with {@code CascadeType.ALL} or {@code DETACH} detaches the instance {@code getReference} returned, which
     * is the caller's own managed entity when there is one, as {@code CLEAR} would; an entity a callback persisted
     * stays managed. It takes no {@code set}, conflict clause or chunking: many rows are a loop over {@code persist},
     * one statement each, or {@link #insert} and {@link #insertReturningKeys} (R-WRT-39, R-WRT-40).
     *
     * @throws com.rey.modelquery.core.ModelQueryDefinitionException on first execution, before any statement,
     *     {@code MQ1807} when the key type is not the root's id type, {@code MQ1805} when a column is set on a
     *     record or an embeddable with no no-arg constructor, and {@code MQ1802} when the model writes part of the id,
     *     or, where the provider reports the root's generator, an id it generates; {@code MQ1308}, before the
     *     statement, for a {@code null} set on a primitive attribute (R-WRT-39, D-117)
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2501}, before any statement, when the
     *     {@code EntityManager} is not joined to a transaction (R-WRT-39)
     */
    @Incubating
    <K> K persist(ModelPersist<E, K, ?> p);

    /**
     * Writes {@code persist}'s row as {@link #persist(ModelPersist)} does, up to its flush, then returns
     * {@code returning}'s model built from the managed entity before it is detached, with no further statement. The
     * query supplies only the selection, the mapper, {@code afterMap} and the finisher; each selected column is read
     * through its attribute's metamodel member and the column's converter. It can fill root attributes, embeddable
     * paths and the id of a to-one association, read without initializing the target; through an {@code INNER} join
     * field whose foreign key is null it fills {@code null}, so an {@code Optional} nested model is empty, where a read
     * would drop the row.
     *
     * <p>The model holds what JPA knows after the flush: a value the database fills, such as a column default or a
     * trigger's, is present only where the mapping has the provider read it back ({@code @Generated}). Everything
     * {@link #persist(ModelPersist)} documents about callbacks, the flush and {@code detach} holds (R-WRT-48).
     *
     * @param persist the row to write
     * @param returning the query whose model to return; its root is this executor's
     * @param <R> the returned model
     * @throws com.rey.modelquery.core.ModelQueryDefinitionException on first execution per
     *     {@code EntityManagerFactory}, before any statement, {@code MQ1809} for a query with {@code where} or
     *     {@code having} that recorded a filter, {@code groupBy}, a fetch plan, {@code customize}, {@code orderBy},
     *     {@code keyset} or {@code primaryKeyFirst}, or a selected column the entity alone cannot fill (a join beyond
     *     a to-one id, a join with {@code on(...)}, an expression, an aggregate, a collection or an association
     *     attribute itself); and what {@link #persist(ModelPersist)} throws
     * @throws com.rey.modelquery.core.ModelQueryExecutionException {@code MQ2501}, before any statement, when the
     *     {@code EntityManager} is not joined to a transaction (R-WRT-39)
     */
    @Incubating
    <R> R persist(ModelPersist<E, ?, ?> persist, ModelQuery<E, ?, R> returning);
}
