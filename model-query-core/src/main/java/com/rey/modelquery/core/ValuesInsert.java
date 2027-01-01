package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.metamodel.Metamodel;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * An immutable insert-values definition without a conflict clause: rows given as insert-model instances, read once at
 * {@code build()} into the definition (INV-9), whose generated keys the executor's {@code insertReturningKeys} can
 * return in row order. With a conflict clause the definition is a plain {@link ModelInsert}, whose keys cannot be
 * asked for, since a skipped row would leave a key with no row (R-WRT-33).
 *
 * @param <E> the root entity the rows are written to
 * @param <K> the root's id type, fixed by the generated {@code insert(rows)} (D-117)
 * @param <M> the insert model
 * @implSpec R-WRT-29, R-WRT-30, R-WRT-32, R-WRT-33, D-60, D-61, D-117
 */
@CheckReturnValue
@Incubating
public final class ValuesInsert<E, K, M> extends ModelInsert<E, M> {

    private final Class<K> keyType;

    private ValuesInsert(InsertDraft<E, M> definition, Class<K> keyType) {
        super(definition);
        this.keyType = keyType;
    }

    /**
     * Starts an insert of {@code rows}, in list order. The list is copied now; each row is read once, at
     * {@code build()}. Each stage returns a new immutable builder: constants and a conflict clause, then options
     * (D-60).
     *
     * @param keyType the root's id type, which the definition's first execution checks against the provider's
     *     ({@code MQ1807})
     */
    public static <M, E, K> Rows<E, K, M> builder(InsertColumns<M, E> columns, Class<K> keyType,
            List<? extends M> rows) {
        return new Rows<>(InsertDraft.values(Objects.requireNonNull(columns, "columns"),
                Objects.requireNonNull(rows, "rows")), Objects.requireNonNull(keyType, "keyType"));
    }

    /** The root's id type, which keys are returned as. */
    public Class<K> keyType() {
        return keyType;
    }

    /**
     * {@inheritDoc}
     *
     * @throws ModelQueryDefinitionException also {@code MQ1807} when the key type is not the root's boxed id type, as
     *     an {@code orm.xml} mapping can make it (R-WRT-33, D-117)
     */
    @EngineFacing
    @Override
    public void checkMetamodel(Metamodel metamodel) {
        super.checkMetamodel(metamodel);
        InsertMetamodel.checkKeyType(metamodel.entity(rootEntity()), keyType, toString());
    }

    /**
     * Checks that this definition's keys can be returned: a write that commits each chunk would lose the committed
     * rows' keys when a later chunk fails. The executor calls it from {@code insertReturningKeys}, before the flush;
     * {@code build()} cannot, since it does not know which method the definition is given to (R-WRT-33, D-117).
     *
     * @throws ModelQueryDefinitionException {@code MQ1801} when the definition is chunked with
     *     {@code commitEachChunk()}
     */
    @EngineFacing
    public void checkKeysReturnable() {
        if (chunkOptions().map(ChunkOptions::commitsEachChunk).orElse(false)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1801, this + ": insertReturningKeys(...) with "
                    + "commitEachChunk(), whose failure would lose the committed rows' keys; use insert(...), or "
                    + "chunk in the caller's transaction");
        }
    }

    /**
     * The first stage: {@code set} constants, a conflict clause, options, or {@code build()}.
     *
     * @param <E> the root entity
     * @param <K> the root's id type
     * @param <M> the insert model
     */
    @Incubating
    public static final class Rows<E, K, M> {

        private final InsertDraft<E, M> draft;
        private final Class<K> keyType;

        private Rows(InsertDraft<E, M> draft, Class<K> keyType) {
            this.draft = draft;
            this.keyType = keyType;
        }

        /**
         * Writes {@code value} to {@code column} in every row for a column the server fills, which the
         * insert model leaves out. There is no {@code setNull}: a model column writes NULL. A column the model has,
         * one set twice, or one not on the root throws {@code MQ1801} at {@code build()} (R-WRT-25, R-WRT-29).
         * A to-one must supply its whole local key or execution fails with {@code MQ1801}.
         * A composite key can be written inside a SQL struct. Hibernate cannot insert one inside a JSON or other
         * document, which the database rejects.
         * For a key referencing several other attributes, a to-one inside an embeddable takes an entity-typed
         * column and the managed result of {@code find} in this transaction. At the root, or if all key columns
         * resolve to one target embeddable, use a parameterized native statement (R-WRT-14).
         *
         * @throws ModelQueryDefinitionException {@code MQ1603} for a {@code null} value
         */
        public <C> Rows<E, K, M> set(ColumnField<?, E, C> column, C value) {
            return new Rows<>(draft.set(Assignment.of(Objects.requireNonNull(column, "column"), value)), keyType);
        }

        /**
         * Writes {@code value}, an expression reading no column and binding nothing (e.g. {@code Expr.nextval}), to
         * {@code column}, evaluated once per row (a sequence gives each row its own value). It is no bind, so it
         * counts nothing toward a statement's rows. As for {@link #set}, a column the model has, one set twice, or
         * one not on the root throws {@code MQ1801} at {@code build()}; a column with a converter throws
         * {@code MQ1609} there, as a to-one whose foreign key has several columns does on first execution, and the
         * root's id {@code MQ1802} then, since the keys are known before the statement (R-WRT-53, R-WRT-33).
         *
         * @throws ModelQueryDefinitionException {@code MQ1613} for an expression that reads a column or binds a
         *     parameter
         */
        @Incubating
        public <C> Rows<E, K, M> setExpression(ColumnField<?, E, C> column, ExpressionField<M, ? extends C> value) {
            return new Rows<>(draft.set(new Assignment.Computed<>(Objects.requireNonNull(column, "column"), value)),
                    keyType);
        }

        /**
         * Names the unique key a conflict is detected on: exactly the root's id, its natural id, or a declared unique
         * constraint ({@code @Column} or {@code @JoinColumn(unique = true)}, {@code @Table(uniqueConstraints)}),
         * checked on first execution ({@code MQ1804}). A unique index that exists only in a migration or in
         * {@code orm.xml} is not seen and is rejected: declare it in the mapping's annotations. Each column must be in
         * the model's {@code InsertColumns}, named once, else {@code build()} throws {@code MQ1804}; two rows sharing a
         * conflict-key tuple, compared as the values written and without a {@code BigDecimal}'s scale, throw
         * {@code MQ1808} at {@code build()} (R-WRT-34, R-WRT-37). The key is trusted from the mapping: the database
         * must enforce it, since {@code MERGE} vendors (H2, Oracle, SQL Server) and MySQL with {@code anyUniqueKey()}
         * do not detect a key the schema does not enforce, and would update every matching row or insert duplicates.
         */
        @SafeVarargs
        public final ModelInsert.KeyedConflict<E, M> onConflict(ColumnField<M, E, ?> first,
                ColumnField<M, E, ?>... rest) {
            var keys = new ArrayList<ColumnField<M, E, ?>>();
            keys.add(Objects.requireNonNull(first, "first"));
            for (ColumnField<M, E, ?> column : Objects.requireNonNull(rest, "rest")) {
                keys.add(Objects.requireNonNull(column, "rest element"));
            }
            return new ModelInsert.KeyedConflict<>(draft, List.copyOf(keys));
        }

        /**
         * Names the unique constraint or index a conflict is detected on: PostgreSQL's
         * {@code ON CONFLICT ON CONSTRAINT}, so a partial or expression index no set of columns names can be targeted.
         * The constraint's columns are unknown to the engine, so only the provider checks them, and the returned stage
         * has no {@code where(...)}: PostgreSQL forbids an arbiter predicate on a named constraint. A blank name throws
         * {@code MQ1804} at {@code build()}; the profile fact {@code conflictOnConstraint()} refuses it on every vendor
         * but PostgreSQL, with {@code MQ1804} on first execution (R-WRT-52, R-WRT-34).
         */
        @Incubating
        public ModelInsert.Conflict<E, M> onConstraint(String name) {
            return new ModelInsert.Conflict<>(draft, List.of(), Objects.requireNonNull(name, "name"), List.of(),
                    false);
        }

        /**
         * Writes in chunks of at most {@code options}' size rows, each one statement; the vendor's bind and
         * {@code VALUES} limits may make a statement smaller. With {@code commitEachChunk()} each chunk commits on its
         * own; {@code lockKeys()} throws {@code MQ1801} at {@code build()}, since insert-values selects no key
         * (R-WRT-29, R-WRT-32).
         */
        public Options<E, K, M> chunked(ChunkOptions options) {
            return new Options<>(draft.chunk(Objects.requireNonNull(options, "options")), keyType);
        }

        /** What the insert does to the persistence context afterwards, over the executor's configured mode (D-62). */
        public Options<E, K, M> persistenceContext(PersistenceContextMode mode) {
            return new Options<>(draft.mode(Objects.requireNonNull(mode, "mode")), keyType);
        }

        /**
         * Checks the definition, reads every row once into it, and returns it (INV-9, R-WRT-30).
         *
         * @throws ModelQueryDefinitionException {@code MQ1803} for a {@code null} row, {@code MQ1802} for a row with
         *     a {@code null} assigned id, {@code MQ1801} for a {@code set} on a column the model has, a column set
         *     twice or a {@code set} column not on the root
         */
        public ValuesInsert<E, K, M> build() {
            return new ValuesInsert<>(draft.build(), keyType);
        }
    }

    /**
     * The options stage, after {@code chunked} or {@code persistenceContext}: no conflict clause follows.
     *
     * @param <E> the root entity
     * @param <K> the root's id type
     * @param <M> the insert model
     */
    @Incubating
    public static final class Options<E, K, M> {

        private final InsertDraft<E, M> draft;
        private final Class<K> keyType;

        private Options(InsertDraft<E, M> draft, Class<K> keyType) {
            this.draft = draft;
            this.keyType = keyType;
        }

        /** As {@link Rows#chunked}. */
        public Options<E, K, M> chunked(ChunkOptions options) {
            return new Options<>(draft.chunk(Objects.requireNonNull(options, "options")), keyType);
        }

        /** What the insert does to the persistence context afterwards, over the executor's configured mode (D-62). */
        public Options<E, K, M> persistenceContext(PersistenceContextMode mode) {
            return new Options<>(draft.mode(Objects.requireNonNull(mode, "mode")), keyType);
        }

        /**
         * Checks the definition, reads every row once into it, and returns it (INV-9, R-WRT-30).
         *
         * @throws ModelQueryDefinitionException as {@link Rows#build()}, and {@code MQ1801} for {@code lockKeys()}
         */
        public ValuesInsert<E, K, M> build() {
            return new ValuesInsert<>(draft.build(), keyType);
        }
    }
}
