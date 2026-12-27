package com.rey.modelquery.jpa;

import static com.rey.modelquery.core.RenderOptions.portable;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.BuiltQuery;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.JoinContext;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.NullOrdering;
import com.rey.modelquery.core.NullPrecedence;
import com.rey.modelquery.core.OrderField;
import com.rey.modelquery.core.Phase;
import com.rey.modelquery.core.OperandBinder;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.Row;
import com.rey.modelquery.core.RowMapper;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.spi.ProviderSupport;
import jakarta.persistence.Basic;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.ParameterExpression;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The keyset predicate builder against a real Hibernate {@code CriteriaBuilder} over in-memory H2 (R-QA-01, R-QA-10).
 * Every test executes the predicate against seeded rows and compares the rows it returns with the rows a Java
 * comparator puts after the cursor, so a flipped operator, direction or NULL branch changes the rows returned.
 */
class KeysetTest {

    record Row3(Long id, Integer a, Integer b, Integer c) {}

    @Embeddable
    static class EmbeddedKey implements Serializable {
        int part;

        @Override
        public boolean equals(Object other) {
            return other instanceof EmbeddedKey key && part == key.part;
        }

        @Override
        public int hashCode() {
            return Integer.hashCode(part);
        }
    }

    @Entity
    static class EmbeddedKeyRow {
        @EmbeddedId
        EmbeddedKey id;

        int number;

        @Basic(optional = false)
        Integer required;
    }

    private static final TableField<KeysetRowEntity, KeysetRowEntity> ROOT = TableField.root(KeysetRowEntity.class);
    private static final ColumnField<Row3, KeysetRowEntity, Long> ID =
            ColumnField.of(Row3.class, ROOT, "id", Long.class);
    private static final ColumnField<Row3, KeysetRowEntity, Integer> A =
            ColumnField.of(Row3.class, ROOT, "a", Integer.class);
    private static final ColumnField<Row3, KeysetRowEntity, Integer> B =
            ColumnField.of(Row3.class, ROOT, "b", Integer.class);
    private static final ColumnField<Row3, KeysetRowEntity, Integer> C =
            ColumnField.of(Row3.class, ROOT, "c", Integer.class);

    private static final RowMapper<Row3> MAPPER = row -> new Row3(row.get(ID), row.get(A), row.get(B), row.get(C));

    private static SessionFactory sessions;
    private static List<Row3> rows;

    @BeforeAll
    static void seed() {
        sessions = new Configuration()
                .addAnnotatedClass(KeysetRowEntity.class)
                .addAnnotatedClass(EmbeddedKeyRow.class)
                .addAnnotatedClass(BindLimitPairEntity.class)
                .addAnnotatedClass(LockParentEntity.class)
                .addAnnotatedClass(LockChildEntity.class)
                .buildSessionFactory(new StandardServiceRegistryBuilder()
                        .applySetting(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:keyset;DB_CLOSE_DELAY=-1")
                        .applySetting(AvailableSettings.JAKARTA_JDBC_USER, "sa")
                        .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, "")
                        .applySetting(AvailableSettings.HBM2DDL_AUTO, "create-drop")
                        .build());
        // a and b each take two values and NULL, in every combination, twice over: 18 rows, every cursor tied.
        Integer[] as = {1, 2, null};
        Integer[] bs = {10, 20, null};
        List<Row3> all = new ArrayList<>();
        long id = 1;
        for (int copy = 0; copy < 2; copy++) {
            for (Integer a : as) {
                for (Integer b : bs) {
                    all.add(new Row3(id, a, b, (int) (id % 3)));
                    id++;
                }
            }
        }
        rows = List.copyOf(all);
        try (EntityManager em = sessions.createEntityManager()) {
            em.getTransaction().begin();
            rows.forEach(r -> em.persist(new KeysetRowEntity(r.id(), r.a(), r.b(), r.c())));
            em.getTransaction().commit();
        }
    }

    @AfterAll
    static void close() {
        sessions.close();
    }

    // ---- oracle

    private static Object valueOf(Row3 row, ColumnField<Row3, ?, ?> column) {
        if (column == ID) {
            return row.id();
        }
        return column == A ? row.a() : column == B ? row.b() : row.c();
    }

    /**
     * The order Java puts two rows in: the query's keys, then the id in the direction of the last key (R-PAG-04). A
     * {@code DEFAULT} column sorts its NULLs where {@code providerNulls} puts them in both directions, else where
     * {@code ordering} puts them in its direction.
     */
    private static Comparator<Row3> orderOf(List<OrderField<Row3, ?>> order, NullOrdering ordering,
            Optional<NullPrecedence> providerNulls) {
        Comparator<Row3> result = (x, y) -> 0;
        for (OrderField<Row3, ?> field : order) {
            result = result.thenComparing(compare(field, nullsOf(field, ordering, providerNulls)));
        }
        if (order.stream().noneMatch(f -> f.column() == ID)) {
            Comparator<Row3> byId = Comparator.comparing(Row3::id);
            result = result.thenComparing(order.get(order.size() - 1).ascending() ? byId : byId.reversed());
        }
        return result;
    }

    /**
     * Where {@code field}'s NULLs sort: its explicit precedence, else the provider's configured {@code providerNulls}
     * whatever the direction, else where {@code ordering} puts them in its direction, else {@code DEFAULT}.
     */
    private static NullPrecedence nullsOf(OrderField<Row3, ?> field, NullOrdering ordering,
            Optional<NullPrecedence> providerNulls) {
        if (field.nulls() != NullPrecedence.DEFAULT) {
            return field.nulls();
        }
        if (providerNulls.isPresent()) {
            return providerNulls.get();
        }
        if (ordering == NullOrdering.UNKNOWN) {
            return NullPrecedence.DEFAULT;
        }
        return (ordering == NullOrdering.NULLS_FIRST) == field.ascending() ? NullPrecedence.FIRST : NullPrecedence.LAST;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Comparator<Row3> compare(OrderField<Row3, ?> field, NullPrecedence nulls) {
        return (x, y) -> {
            Comparable vx = (Comparable) valueOf(x, (ColumnField<Row3, ?, ?>) field.column());
            Comparable vy = (Comparable) valueOf(y, (ColumnField<Row3, ?, ?>) field.column());
            if (vx == null || vy == null) {
                // DEFAULT: the predicate takes a NULL to follow every value, like LAST (its rows are refused later).
                boolean first = nulls == NullPrecedence.FIRST;
                return vx == vy ? 0 : (vx == null) == first ? -1 : 1;
            }
            int c = vx.compareTo(vy);
            return field.ascending() ? c : -c;
        };
    }

    // ---- execution

    @SafeVarargs
    private static ModelQuery<KeysetRowEntity, Long, Row3> query(OrderField<Row3, ?>... order) {
        return ModelQuery.builder(ROOT, MAPPER)
                .select(SelectSet.of(ID, A, B, C))
                .primaryKey(PrimaryKey.of(ID))
                .orderBy(order)
                .keyset()
                .build();
    }

    private static Object[] cursorOf(Row3 row, ModelQuery<?, ?, Row3> q) {
        List<Object> values = new ArrayList<>();
        q.orderBy().forEach(order -> values.add(valueOf(row, (ColumnField<Row3, ?, ?>) order.column())));
        if (q.orderBy().stream().noneMatch(order -> order.column() == ID)) {
            values.add(row.id());
        }
        return values.toArray();
    }

    /** The rows after {@code cursor} as the database returns them, in the query's order and tie-breaker's. */
    private static List<Row3> after(ModelQuery<KeysetRowEntity, ?, Row3> q, Keyset<Row3> keyset, Object[] cursor) {
        try (EntityManager em = sessions.createEntityManager()) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            BuiltQuery<Row3> built = q.buildQuery(cb, Phase.MODEL, portable());
            Keyset.Beyond beyond = cursor == null ? null : keyset.after(cursor, built.joins(), cb);
            if (beyond != null) {
                built.query().where(beyond.predicate());
            }
            keyset.appendOrder(built, cb);
            TypedQuery<Tuple> typed = em.createQuery(built.query());
            if (beyond != null) {
                beyond.bindTo(typed);
            }
            if (cursor != null) {
                // The bind pre-flight counts what after() binds without building it, so the two must agree (D-82).
                BuiltQuery<Row3> first = q.buildQuery(cb, Phase.MODEL, portable());
                keyset.appendOrder(first, cb);
                assertThat(typed.getParameters().size() - em.createQuery(first.query()).getParameters().size())
                        .as("binds after %s", Arrays.toString(cursor)).isEqualTo(keyset.cursorBinds(cursor));
            }
            List<Row3> result = new ArrayList<>();
            for (Tuple tuple : typed.getResultList()) {
                result.add(built.map(tuple));
            }
            return result;
        }
    }

    /**
     * From every row as the cursor, the rows the predicate returns are exactly the rows Java sorts after it. When
     * {@code inOrder}, they also come back in that order, which pins the tie-breaker's direction. NULL cursors under
     * DEFAULT precedence are skipped: the executor refuses them before a predicate is built.
     */
    @SafeVarargs
    private static void checkEveryCursor(boolean inOrder, OrderField<Row3, ?>... order) {
        checkEveryCursor(inOrder, NullOrdering.UNKNOWN, Optional.empty(), KeysetNullKeys.FAIL, order);
    }

    /**
     * {@link #checkEveryCursor(boolean, OrderField[])} with the profile's {@code ordering}, the provider's
     * {@code providerNulls} and {@code nullKeys}: a NULL cursor under DEFAULT precedence is skipped only where the
     * keyset refuses it. Under {@code FAIL} the predicate takes a NULL of a DEFAULT column to follow every value
     * whatever the ordering, so it is read and refused wherever the database really sorts it (D-35).
     */
    @SafeVarargs
    private static void checkEveryCursor(boolean inOrder, NullOrdering ordering, Optional<NullPrecedence> providerNulls,
            KeysetNullKeys nullKeys, OrderField<Row3, ?>... order) {
        var q = query(order);
        Keyset<Row3> keyset = Keyset.of(q, q.primaryKey().orElseThrow(), ordering, providerNulls, nullKeys);
        Comparator<Row3> cmp = nullKeys == KeysetNullKeys.FAIL
                ? orderOf(q.orderBy(), NullOrdering.UNKNOWN, Optional.empty())
                : orderOf(q.orderBy(), ordering, providerNulls);
        String name = q.orderBy().toString();
        if (inOrder) {
            assertThat(after(q, keyset, null)).as("first page of %s", name)
                    .isEqualTo(rows.stream().sorted(cmp).toList());
        }
        for (Row3 cursor : rows) {
            boolean refused = q.orderBy().stream().anyMatch(f -> f.nulls() == NullPrecedence.DEFAULT
                    && (nullKeys == KeysetNullKeys.FAIL
                            || nullsOf(f, ordering, providerNulls) == NullPrecedence.DEFAULT)
                    && f.column() != ID && valueOf(cursor, (ColumnField<Row3, ?, ?>) f.column()) == null);
            if (refused) {
                continue;
            }
            List<Row3> expected = rows.stream().filter(r -> cmp.compare(r, cursor) > 0).sorted(cmp).toList();
            List<Row3> actual = after(q, keyset, cursorOf(cursor, q));
            if (inOrder) {
                assertThat(actual).as("after %s in %s", cursor, name).isEqualTo(expected);
            } else {
                assertThat(actual).as("after %s in %s", cursor, name).containsExactlyInAnyOrderElementsOf(expected);
            }
        }
    }

    private static final List<NullPrecedence> EXPLICIT = List.of(NullPrecedence.FIRST, NullPrecedence.LAST);

    private static OrderField<Row3, ?> of(ColumnField<Row3, ?, ?> column, boolean asc, NullPrecedence nulls) {
        return (asc ? column.asc() : column.desc()).nulls(nulls);
    }

    // ---- tests

    @Test
    void ac_qa_04_keyset_predicate_returns_exactly_the_rows_after_each_cursor() {
        // One nullable column, both directions, both explicit precedences: the last column's ASC/DESC picks > or <,
        // its precedence the NULL branch, and the appended id breaks the ties in the same direction.
        for (boolean asc : List.of(true, false)) {
            for (NullPrecedence nulls : EXPLICIT) {
                checkEveryCursor(true, of(A, asc, nulls));
            }
        }
    }

    @Test
    void ac_qa_04_composite_order_holds_the_earlier_keys_equal_and_moves_the_later_one() {
        // Two nullable columns in every direction/precedence combination: 16 orders, each tried from all 18 cursors.
        for (boolean ascA : List.of(true, false)) {
            for (NullPrecedence nullsA : EXPLICIT) {
                for (boolean ascB : List.of(true, false)) {
                    for (NullPrecedence nullsB : EXPLICIT) {
                        checkEveryCursor(true, of(A, ascA, nullsA), of(B, ascB, nullsB));
                    }
                }
            }
        }
    }

    @Test
    void ac_qa_04_the_tie_breaker_follows_the_direction_of_the_last_column_only() {
        // a ascending then b descending: the id follows b (descending), not a.
        checkEveryCursor(true, of(A, true, NullPrecedence.LAST), of(B, false, NullPrecedence.FIRST));
        checkEveryCursor(true, of(A, false, NullPrecedence.LAST), of(B, true, NullPrecedence.FIRST));
    }

    @Test
    void ac_qa_04_default_precedence_on_a_nullable_column_lets_a_null_follow_a_value() {
        // Under DEFAULT the predicate must still return the NULL rows (INV-5), wherever the database sorts them.
        checkEveryCursor(false, A.asc());
        checkEveryCursor(false, A.desc());
        checkEveryCursor(false, A.asc(), B.desc());
    }

    @Test
    void ac_qa_04_a_primary_key_column_in_the_order_is_not_appended_again() {
        // The id is a key column, so it is neither closed twice nor given NULL branches, in any position.
        checkEveryCursor(true, ID.asc());
        checkEveryCursor(true, ID.desc());
        checkEveryCursor(true, C.asc(), ID.desc());
        checkEveryCursor(true, ID.asc(), C.desc());
        checkEveryCursor(true, C.desc());
        checkEveryCursor(true, C.asc());
    }

    @Test
    void ac_qa_04_cursor_reads_every_key_and_refuses_a_null_without_explicit_precedence() {
        var q = query(A.asc().nullsFirst(), B.desc());
        Keyset<Row3> keyset = keyset(q, NullOrdering.UNKNOWN, KeysetNullKeys.FAIL);
        assertThat(cursorRow(q, keyset, 1)).containsExactly(1, 10, 1L);
        // b is NULL in row 3 and has no explicit precedence.
        assertThatThrownBy(() -> cursorRow(q, keyset, 3))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2202))
                .hasMessageContaining("keyset column b");
        // a is NULL in row 7 but ordered nullsFirst.
        assertThat(cursorRow(q, keyset, 7)).containsExactly(null, 10, 7L);
        // The id is a key column: never refused, and never NULL.
        var byId = query(ID.asc());
        assertThat(cursorRow(byId, keyset(byId, NullOrdering.UNKNOWN, KeysetNullKeys.FAIL), 4)).containsExactly(4L);
    }

    @Test
    void ac_pag_34_only_id_paths_prove_non_null_and_the_proof_does_not_change_the_fingerprint() {
        CriteriaBuilder cb = sessions.getCriteriaBuilder();
        var joins = JoinContext.of(cb.createTupleQuery().from(KeysetRowEntity.class), cb);
        var q = query(ID.asc());
        var key = q.primaryKey().orElseThrow();
        var proven = DefaultModelQueryExecutor.idCandidates(key, joins);
        assertThat(proven).containsExactly(ID);
        var fast = Keyset.of(q, key, NullOrdering.UNKNOWN, Optional.empty(), KeysetNullKeys.FAIL, proven);
        assertThat(fast.fingerprint()).isEqualTo(keyset(q, NullOrdering.UNKNOWN, KeysetNullKeys.FAIL).fingerprint());

        var embedded = TableField.root(EmbeddedKeyRow.class);
        var part = ColumnField.of(Row3.class, embedded, "id.part", Integer.class);
        var primitive = ColumnField.of(Row3.class, embedded, "number", Integer.class);
        var required = ColumnField.of(Row3.class, embedded, "required", Integer.class);
        var embeddedJoins = JoinContext.of(cb.createTupleQuery().from(EmbeddedKeyRow.class), cb);
        assertThat(DefaultModelQueryExecutor.idCandidates(PrimaryKey.composite(part, primitive, required),
                embeddedJoins)).containsExactly(part);

        var pair = TableField.root(BindLimitPairEntity.class);
        var first = ColumnField.of(Row3.class, pair, "firstNo", Integer.class);
        var second = ColumnField.of(Row3.class, pair, "secondNo", Integer.class);
        var pairJoins = JoinContext.of(cb.createTupleQuery().from(BindLimitPairEntity.class), cb);
        assertThat(DefaultModelQueryExecutor.idCandidates(PrimaryKey.composite(first, second), pairJoins))
                .containsExactlyInAnyOrder(first, second);
    }

    @Test
    void ac_pag_34_an_id_below_an_outer_join_or_optional_to_one_is_not_proven_non_null() {
        CriteriaBuilder cb = sessions.getCriteriaBuilder();
        var parent = TableField.root(LockParentEntity.class);
        for (var type : List.of(JoinType.LEFT, JoinType.INNER)) {
            TableField<LockParentEntity, LockChildEntity> child = TableField.join(parent, "child", type);
            var id = ColumnField.of(Row3.class, child, "id", Long.class);
            var joins = JoinContext.of(cb.createTupleQuery().from(LockParentEntity.class), cb);
            assertThat(DefaultModelQueryExecutor.idCandidates(PrimaryKey.of(id), joins)).isEmpty();
        }
    }

    @Test
    void ac_pag_34_every_statement_checks_the_provider_and_unknown_disqualifies_custom_criteria() {
        class PortableProvider implements ProviderSupport {
            @Override
            public boolean supports(EntityManagerFactory emf) {
                return true;
            }

            @Override
            public <T> Stream<T> resultStream(TypedQuery<T> query, int fetchSize) {
                return query.getResultStream();
            }
        }
        var portableProvider = new PortableProvider();
        var cb = sessions.getCriteriaBuilder();
        var plain = ModelQuery.builder(ROOT, MAPPER).select(SelectSet.of(ID, A, B, C))
                .primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc()).keyset();
        var custom = plain.customize((spec, joins, criteria, builder, phase) -> {}).build()
                .buildQuery(cb, Phase.MODEL, portable());
        var key = PrimaryKey.of(ID);
        assertThat(portableProvider.hasRightOrFullJoin(custom.query().getRoots().iterator().next())).isEmpty();
        assertThat(DefaultModelQueryExecutor.provenNonNullKeys(key, custom, Optional.of(portableProvider)))
                .isEmpty();
        assertThat(DefaultModelQueryExecutor.provenNonNullKeys(key, custom, Optional.empty())).isEmpty();
        var filtered = plain.where(filters -> filters.add((ctx, builder) -> builder.conjunction())).build()
                .buildQuery(cb, Phase.MODEL, portable());
        assertThat(DefaultModelQueryExecutor.provenNonNullKeys(key, filtered, Optional.of(portableProvider)))
                .isEmpty();
        var write = ModelUpdate.builder(ROOT).primaryKey(key).set(A, 2)
                .where(filters -> filters.add((ctx, builder) -> builder.conjunction())).build()
                .buildKeySelect(cb, portable());
        assertThat(DefaultModelQueryExecutor.provenNonNullKeys(key, write, Optional.empty())).isEmpty();
        var original = plain.build().buildQuery(cb, Phase.MODEL, portable());
        assertThat(DefaultModelQueryExecutor.provenNonNullKeys(key, original, Optional.of(portableProvider)))
                .containsExactly(ID);
        var hidden = new PortableProvider() {
            @Override
            public Optional<Boolean> hasRightOrFullJoin(From<?, ?> parent) {
                return Optional.of(true);
            }
        };
        assertThat(DefaultModelQueryExecutor.provenNonNullKeys(key, original, Optional.of(hidden))).isEmpty();
    }

    @Test
    void ac_pag_34_a_right_join_can_null_the_root_id() {
        var cb = sessions.getCriteriaBuilder();
        var parent = TableField.root(LockParentEntity.class);
        var id = ColumnField.of(Row3.class, parent, "id", Long.class);
        TableField<LockParentEntity, LockChildEntity> child = TableField.join(parent, "child", JoinType.RIGHT);
        var name = ColumnField.of(Row3.class, child, "name", String.class);
        var key = PrimaryKey.of(id);
        var built = ModelQuery.builder(parent, row -> new Row3(row.get(id), null, null, null))
                .select(SelectSet.of(id, name)).primaryKey(key).build().buildQuery(cb, Phase.MODEL, portable());
        assertThat(DefaultModelQueryExecutor.provenNonNullKeys(key, built, Optional.empty())).isEmpty();
    }

    @Test
    void ac_pag_34_a_right_fetch_on_another_root_disqualifies_all_ids() {
        var cb = sessions.getCriteriaBuilder();
        var built = query(ID.asc()).buildQuery(cb, Phase.MODEL, portable());
        built.query().from(LockParentEntity.class).fetch("child", JoinType.RIGHT);
        assertThat(DefaultModelQueryExecutor.provenNonNullKeys(PrimaryKey.of(ID), built, Optional.empty())).isEmpty();
    }

    @Test
    void ac_pag_34_a_null_identity_cannot_be_fixed_by_changing_precedence() {
        var q = ModelQuery.builder(ROOT, MAPPER).select(SelectSet.of(ID, A, B, C))
                .primaryKey(PrimaryKey.of(A)).orderBy(A.asc()).keyset().build();
        var keys = keyset(q, NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL);
        assertThatThrownBy(() -> cursorRow(q, keys, 7))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2202))
                .hasMessageContaining("primary-key column a is null in a read row")
                .hasMessageContaining("A keyset needs a non-null primary key to identify every row")
                .hasMessageNotContaining("unknown")
                .hasMessageNotContaining("nullsFirst")
                .hasMessageNotContaining("nullsLast");
    }

    @Test
    void ac_pag_34_a_nullable_primary_key_is_reached_in_both_directions_even_when_appended() {
        var ordered = ModelQuery.builder(ROOT, MAPPER).select(SelectSet.of(ID, A, B, C))
                .primaryKey(PrimaryKey.composite(A, ID)).orderBy(A.asc()).keyset().build();
        var appended = ModelQuery.builder(ROOT, MAPPER).select(SelectSet.of(ID, A, B, C))
                .primaryKey(PrimaryKey.composite(A, ID)).orderBy(C.asc().nullsFirst()).keyset().build();
        for (KeysetNullKeys mode : KeysetNullKeys.values()) {
            var byA = keyset(ordered, NullOrdering.NULLS_FIRST, mode);
            assertThat(after(ordered, byA, new Object[] {2, 18L})).extracting(Row3::id)
                    .containsExactlyInAnyOrder(7L, 8L, 9L, 16L, 17L, 18L);
            assertThat(after(ordered, byA.reversed(), new Object[] {1, 1L})).extracting(Row3::id)
                    .containsExactlyInAnyOrder(7L, 8L, 9L, 16L, 17L, 18L);
            // Only the NULL keys tied on c remain beyond these boundaries.
            var byC = keyset(appended, NullOrdering.NULLS_LAST, mode);
            assertThat(after(appended, byC, new Object[] {2, 2, 18L})).extracting(Row3::id)
                    .containsExactlyInAnyOrder(8L, 17L);
            assertThat(after(appended, byC.reversed(), new Object[] {0, 1, 1L})).extracting(Row3::id)
                    .containsExactlyInAnyOrder(9L, 18L);
        }
        for (var q : List.of(ordered, appended)) {
            var fail = keyset(q, NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL);
            assertThatThrownBy(() -> cursorRow(q, fail, 7))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2202));
            var honour = keyset(q, NullOrdering.NULLS_FIRST, KeysetNullKeys.HONOUR_NULL_PRECEDENCE);
            assertThat(cursorRow(q, honour, 7)).endsWith(null, 7L);
            assertThat(honour.fingerprint()).isEqualTo(fail.fingerprint());
        }
    }

    @Test
    void ac_pag_34_a_proven_id_ignores_provider_null_precedence_in_both_directions() {
        var q = query(ID.asc());
        for (var nulls : List.of(NullPrecedence.LAST, NullPrecedence.FIRST)) {
            var keys = Keyset.of(q, q.primaryKey().orElseThrow(), NullOrdering.UNKNOWN, Optional.of(nulls),
                    KeysetNullKeys.FAIL, Set.of(ID));
            assertThat(seekSql(q, keys)).as("after with provider %s", nulls)
                    .containsPattern("(?i)where \\w+\\.id>\\? order by 1( asc)?$")
                    .doesNotContainIgnoringCase("is null");
            assertThat(seekSql(q, keys.reversed())).as("before with provider %s", nulls)
                    .containsPattern("(?i)where \\w+\\.id<\\? order by 1 desc$")
                    .doesNotContainIgnoringCase("is null");
        }
    }

    @Test
    void ac_pag_34_an_unproven_id_keeps_the_null_branch_and_reverses_provider_nulls_last() {
        var q = query(ID.asc());
        var keys = Keyset.of(q, q.primaryKey().orElseThrow(), NullOrdering.UNKNOWN, Optional.of(NullPrecedence.LAST),
                KeysetNullKeys.FAIL);
        assertThat(seekSql(q, keys)).containsPattern("(?i)or \\w+\\.id is null");
        assertThat(seekSql(q, keys.reversed()))
                .containsPattern("(?i)or \\w+\\.id is null.* order by case .* end( asc)?,\\s*1 desc$");
    }

    private static String seekSql(ModelQuery<KeysetRowEntity, Long, Row3> q, Keyset<Row3> keys) {
        List<String> statements = new ArrayList<>();
        StatementInspector inspector = sql -> {
            statements.add(sql);
            return sql;
        };
        try (var session = sessions.withOptions().statementInspector(inspector).openSession()) {
            CriteriaBuilder cb = session.getCriteriaBuilder();
            var built = q.buildQuery(cb, Phase.MODEL, portable());
            var beyond = keys.after(new Object[] {2L}, built.joins(), cb);
            built.query().where(beyond.predicate());
            keys.applyOrder(built, cb);
            var typed = session.createQuery(built.query());
            beyond.bindTo(typed);
            typed.getResultList();
        }
        assertThat(statements).hasSize(1);
        return statements.get(0);
    }

    @Test
    void ac_pag_36_last_uses_look_ahead_only_for_previous_and_keeps_forward_cursor_order() {
        try (var session = sessions.openSession()) {
            var executor = ModelQueryExecutor.create(session, KeysetRowEntity.class, ModelQueryConfig.defaults());
            var q = query(ID.asc());
            var tail = executor.page(q, KeysetSpec.last(2));
            assertThat(tail.content()).extracting(Row3::id).containsExactly(17L, 18L);
            assertThat(tail.hasPrevious()).isTrue();
            assertThat(tail.hasNext()).isFalse();
            assertThat(tail.cursors()).isEmpty();
            var previous = executor.page(q, KeysetSpec.before(tail.previousCursor().orElseThrow(), 1));
            assertThat(previous.content()).extracting(Row3::id).containsExactly(16L);
            var full = executor.page(q, KeysetSpec.last(rows.size()).withRowCursors());
            assertThat(full.content()).isEqualTo(rows);
            assertThat(full.hasPrevious()).isFalse();
            assertThat(full.hasNext()).isFalse();
            assertThat(full.cursors()).hasSameSizeAs(rows);
            assertThat(tail.previousCursor()).contains(full.cursors().get(rows.size() - 2));
        }
    }

    @Test
    void ac_pag_34_before_orders_a_proven_id_bare_even_with_explicit_null_precedence() {
        List<String> statements = new ArrayList<>();
        StatementInspector inspector = sql -> {
            statements.add(sql);
            return sql;
        };
        try (var session = sessions.withOptions().statementInspector(inspector).openSession()) {
            var executor = ModelQueryExecutor.create(session, KeysetRowEntity.class, ModelQueryConfig.defaults());
            var q = query(ID.asc().nullsLast());
            var first = executor.page(q, KeysetSpec.first(2));
            statements.clear();
            var before = executor.page(q, KeysetSpec.before(first.nextCursor().orElseThrow(), 1));
            assertThat(before.content()).extracting(Row3::id).containsExactly(1L);
            // Hibernate orders by the position of id in the select list.
            assertThat(statements).singleElement().asString()
                    .containsPattern("(?i)select \\w+\\.id,.* order by 1 desc fetch first")
                    .doesNotContainIgnoringCase("case", "nulls first", "nulls last");
        }
    }

    @Test
    void ac_pag_34_explicit_precedence_reaches_a_null_primary_key_and_leaves_it_to_identity_validation() {
        for (var order : List.of(A.asc().nullsFirst(), A.asc().nullsLast())) {
            var q = ModelQuery.builder(ROOT, MAPPER).select(SelectSet.of(ID, A, B, C))
                    .primaryKey(PrimaryKey.of(A)).orderBy(order).keyset().build();
            var keys = keyset(q, NullOrdering.UNKNOWN, KeysetNullKeys.FAIL);
            assertThat(after(q, keys, new Object[] {2})).extracting(Row3::id)
                    .containsExactlyInAnyOrder(7L, 8L, 9L, 16L, 17L, 18L);
            assertThat(after(q, keys.reversed(), new Object[] {1})).extracting(Row3::id)
                    .containsExactlyInAnyOrder(7L, 8L, 9L, 16L, 17L, 18L);
            assertThat(cursorRow(q, keys, 7)).containsExactly((Object) null);
        }
    }

    @Test
    void ac_pag_34_a_null_primary_key_in_look_ahead_is_refused_before_returning_the_page() {
        try (EntityManager em = sessions.createEntityManager()) {
            var executor = ModelQueryExecutor.create(em, KeysetRowEntity.class, ModelQueryConfig.defaults());
            // H2 sorts NULLs last for a bare descending order. Row 7 is the look-ahead in both cases.
            for (var order : List.of(A.desc(), A.asc().nullsLast())) {
                var q = ModelQuery.builder(ROOT, MAPPER).select(SelectSet.of(ID, A, B, C))
                        .primaryKey(PrimaryKey.of(A)).where(f -> f.in(ID, List.of(1L, 7L)))
                        .orderBy(order).keyset().build();
                MqCode expected = order.nulls() == NullPrecedence.DEFAULT ? MqCode.MQ2202 : MqCode.MQ2201;
                assertThatThrownBy(() -> executor.page(q, KeysetSpec.first(1)))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                e -> assertThat(e.code()).isEqualTo(expected));
            }
        }
    }

    @Test
    void ac_pag_34_export_validates_every_cursor_before_checking_adjacent_keys() {
        try (EntityManager em = sessions.createEntityManager()) {
            var executor = ModelQueryExecutor.create(em, KeysetRowEntity.class, ModelQueryConfig.defaults());
            for (var order : List.of(A.desc(), A.asc().nullsLast())) {
                var q = ModelQuery.builder(ROOT, MAPPER).select(SelectSet.of(ID, A, B, C))
                        .primaryKey(PrimaryKey.of(A)).where(f -> f.in(ID, List.of(1L, 4L, 7L)))
                        .orderBy(order).keyset().build();
                MqCode expected = order.nulls() == NullPrecedence.DEFAULT ? MqCode.MQ2202 : MqCode.MQ2201;
                List<Row3> exported = new ArrayList<>();
                assertThatThrownBy(() -> executor.export(q, ExportOptions.of(3), page -> page, exported::add))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                e -> assertThat(e.code()).isEqualTo(expected));
                assertThat(exported).isEmpty();
            }
        }
    }

    @Test
    void ac_pag_35_a_resumed_write_reaches_and_refuses_null_keys_even_when_the_database_sorts_them_first() {
        try (EntityManager em = sessions.createEntityManager()) {
            // R-WRT-08 rejects a non-id write definition before the loop, so exercise the loop directly.
            var key = PrimaryKey.of(A);
            var q = ModelQuery.builder(ROOT, MAPPER).select(SelectSet.of(A)).primaryKey(key).build();
            CriteriaBuilder cb = em.getCriteriaBuilder();
            var loop = new KeysetWrite(cb, (on, built, keys, cursor) -> on.createQuery(built.query()),
                    failure -> failure, em, null, Optional.empty());
            var write = new KeysetWrite.Keyed<>(q, key, Optional.empty(),
                    (on, run) -> q.buildQuery(cb, Phase.MODEL, portable()),
                    (on, keys) -> { throw new AssertionError("a NULL key reached the write"); },
                    Optional.of(2), value -> value);
            assertThatThrownBy(() -> loop.run(write, 1, false))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2201));
        }
    }

    @Test
    void ac_pag_07_a_default_precedence_predicate_keeps_the_null_branch_under_fail_whatever_the_ordering() {
        // Under fail the "or a is null" branch stays even where the profile or the provider reports NULLs first: if
        // that fact is wrong and the NULLs really sort last, they are still read and refused, not skipped (D-35).
        for (NullOrdering ordering : List.of(NullOrdering.NULLS_FIRST, NullOrdering.NULLS_LAST)) {
            checkEveryCursor(false, ordering, Optional.empty(), KeysetNullKeys.FAIL, A.asc());
            checkEveryCursor(false, ordering, Optional.empty(), KeysetNullKeys.FAIL, A.desc());
            checkEveryCursor(false, ordering, Optional.empty(), KeysetNullKeys.FAIL, A.asc(), B.desc());
        }
        // a is NULL in rows 7, 8, 9 and 16, 17, 18, and no value of a is above the highest one.
        var asc = query(A.asc());
        Row3 highest = rows.stream().filter(r -> r.a() != null).max(Comparator.comparing(Row3::a)
                .thenComparing(Row3::id)).orElseThrow();
        for (Optional<NullPrecedence> providerNulls : List.of(Optional.<NullPrecedence>empty(),
                Optional.of(NullPrecedence.FIRST))) {
            Keyset<Row3> reportedFirst = keyset(asc, NullOrdering.NULLS_FIRST, providerNulls, KeysetNullKeys.FAIL);
            List<Row3> next = after(asc, reportedFirst, cursorOf(highest, asc));
            assertThat(next).extracting(Row3::id).containsExactlyInAnyOrder(7L, 8L, 9L, 16L, 17L, 18L);
            assertThatThrownBy(() -> cursorRow(asc, reportedFirst, next.get(0).id()))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2202));
        }
    }

    @Test
    void ac_prf_07_honour_null_precedence_pages_a_default_column_by_the_databases_null_ordering() {
        // Every cursor, NULL or not, in both directions and under both ascending defaults: the rows after it are the
        // rows the database's own null ordering puts after it (R-PAG-05, R-COL-13).
        for (NullOrdering ordering : List.of(NullOrdering.NULLS_FIRST, NullOrdering.NULLS_LAST)) {
            for (boolean ascA : List.of(true, false)) {
                checkEveryCursor(false, ordering, Optional.empty(), KeysetNullKeys.HONOUR_NULL_PRECEDENCE, of(A, ascA,
                        NullPrecedence.DEFAULT));
                for (boolean ascB : List.of(true, false)) {
                    checkEveryCursor(false, ordering, Optional.empty(), KeysetNullKeys.HONOUR_NULL_PRECEDENCE,
                            of(A, ascA, NullPrecedence.DEFAULT), of(B, ascB, NullPrecedence.DEFAULT));
                }
            }
        }
    }

    @Test
    void ac_vnd_05_a_null_default_precedence_key_is_refused_under_an_unknown_null_ordering_even_when_honoured() {
        // a is NULL in row 7.
        var q = query(A.asc());
        assertThat(cursorRow(q, keyset(q, NullOrdering.NULLS_FIRST, KeysetNullKeys.HONOUR_NULL_PRECEDENCE), 7))
                .containsExactly(null, 7L);
        assertThatThrownBy(() -> cursorRow(q, keyset(q, NullOrdering.UNKNOWN, KeysetNullKeys.HONOUR_NULL_PRECEDENCE),
                7))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2202))
                .hasMessageContaining("keyset column a is null in an exported row and the database's null ordering "
                        + "is unknown; order it with nullsFirst() or nullsLast()");
        // Under fail a known ordering refuses it too, and says nothing of the ordering.
        assertThatThrownBy(() -> cursorRow(q, keyset(q, NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL), 7))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2202))
                .hasMessageContaining("keyset column a is null in an exported row; order it with nullsFirst()");
    }

    @Test
    void ac_prf_07_a_providers_default_null_ordering_places_the_nulls_at_that_end_in_both_directions() {
        // Hibernate's default_null_ordering sorts the NULLs of a bare order FIRST or LAST whatever the direction, so
        // it replaces the profile's ascending ordering and is not reversed for a descending column (D-36). Every
        // profile ordering, UNKNOWN included, is overridden alike.
        for (NullPrecedence providerNulls : EXPLICIT) {
            for (NullOrdering ordering : NullOrdering.values()) {
                for (KeysetNullKeys nullKeys : KeysetNullKeys.values()) {
                    for (boolean ascA : List.of(true, false)) {
                        checkEveryCursor(false, ordering, Optional.of(providerNulls), nullKeys,
                                of(A, ascA, NullPrecedence.DEFAULT));
                        checkEveryCursor(false, ordering, Optional.of(providerNulls), nullKeys,
                                of(A, ascA, NullPrecedence.DEFAULT), of(B, !ascA, NullPrecedence.DEFAULT));
                    }
                }
            }
        }
        // A NULL is paged under honour-null-precedence even where the profile's ordering is unknown, and refused
        // under fail. A descending NULL cursor under LAST has only the NULLs of lower id after it, where a reversed
        // LAST, or the profile's NULLS_LAST reversed, would put every value after it too.
        var desc = query(A.desc());
        assertThat(cursorRow(desc, keyset(desc, NullOrdering.UNKNOWN, Optional.of(NullPrecedence.LAST),
                KeysetNullKeys.HONOUR_NULL_PRECEDENCE), 7)).containsExactly(null, 7L);
        assertThatThrownBy(() -> cursorRow(desc, keyset(desc, NullOrdering.NULLS_LAST,
                Optional.of(NullPrecedence.LAST), KeysetNullKeys.FAIL), 7))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2202))
                .hasMessageContaining("keyset column a is null in an exported row; order it with nullsFirst()");
        Keyset<Row3> last = keyset(desc, NullOrdering.NULLS_LAST, Optional.of(NullPrecedence.LAST),
                KeysetNullKeys.HONOUR_NULL_PRECEDENCE);
        // a is NULL in rows 7, 8, 9 and 16, 17, 18.
        assertThat(after(desc, last, new Object[] {null, 16L})).extracting(Row3::id).containsExactly(9L, 8L, 7L);
    }

    @Test
    void ac_qa_04_a_key_only_keyset_orders_by_the_key_ascending_and_selects_the_keys_after_the_cursor() {
        // No order of its own: the key alone orders and pages, as a write's key loop does (D-63).
        var q = ModelQuery.builder(ROOT, MAPPER).select(SelectSet.of(ID, A, B, C)).primaryKey(PrimaryKey.of(ID))
                .build();
        Keyset<Row3> keyset = Keyset.ofKey(q.primaryKey().orElseThrow());
        List<Long> ids = rows.stream().map(Row3::id).sorted().toList();
        assertThat(after(q, keyset, null)).extracting(Row3::id).isEqualTo(ids);
        assertThat(after(q, keyset, new Object[] {5L})).extracting(Row3::id)
                .isEqualTo(ids.stream().filter(id -> id > 5L).toList());
        // a is NULL in row 7, but it is not a key column, so the cursor is the id alone.
        assertThat(cursorRow(q, keyset, 7)).containsExactly(7L);
    }

    /** Which positions of each later-page cursor are NULL, as a string of 'n' (NULL) and 'v' (a placeholder). */
    private static List<String> shapesOf(ModelQuery<?, ?, Row3> q, NullOrdering ordering, KeysetNullKeys nullKeys) {
        try (EntityManager em = sessions.createEntityManager()) {
            return keyset(q, ordering, nullKeys).laterPageCursors(em.getCriteriaBuilder())
                    .map(c -> Arrays.stream(c).map(v -> v == null ? "n" : "v").reduce("", String::concat))
                    .toList();
        }
    }

    @Test
    void ac_vnd_21_later_page_cursors_of_no_nullable_key_are_the_one_all_value_cursor() {
        // The primary-key column never carries a NULL (R-PAG-03), so a keyset of it alone has one cursor.
        assertThat(shapesOf(query(), NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL)).containsExactly("v");
        // A key that refuses its NULLs never carries one either: a bare order under FAIL refuses.
        assertThat(shapesOf(query(A.asc(), B.asc()), NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL))
                .containsExactly("vvv");
        // An unknown profile ordering leaves a bare order's NULLs unplaced, so it refuses them too.
        assertThat(shapesOf(query(A.asc()), NullOrdering.UNKNOWN, KeysetNullKeys.HONOUR_NULL_PRECEDENCE))
                .containsExactly("vv");
    }

    @Test
    void ac_vnd_21_later_page_cursors_cover_every_combination_of_nulls_at_the_nullable_keys_in_order() {
        NullPrecedence first = NullPrecedence.FIRST;
        // One nullable key (a), then the id: 2 cursors.
        assertThat(shapesOf(query(of(A, true, first)), NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL))
                .containsExactly("vv", "nv");
        // Two: the first nullable key is the lowest bit, so it varies fastest; b is the second bit.
        assertThat(shapesOf(query(of(A, true, first), of(B, false, NullPrecedence.LAST)), NullOrdering.NULLS_FIRST,
                KeysetNullKeys.FAIL)).containsExactly("vvv", "nvv", "vnv", "nnv");
        // Three: 8 cursors, one per subset, the id last and never NULL.
        assertThat(shapesOf(query(of(A, true, first), of(B, true, first), of(C, true, first)),
                NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL)).containsExactly(
                        "vvvv", "nvvv", "vnvv", "nnvv", "vvnv", "nvnv", "vnnv", "nnnv");
        // A refusing key between two nullable ones is skipped when numbering the bits.
        assertThat(shapesOf(query(of(A, true, first), B.asc(), of(C, true, first)), NullOrdering.UNKNOWN,
                KeysetNullKeys.FAIL)).containsExactly("vvvv", "nvvv", "vvnv", "nvnv");
    }

    /** The rows after the {@code index}th later-page cursor with its placeholders bound: a to 1, id to 5. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Long> afterPlaceholders(ModelQuery<KeysetRowEntity, Long, Row3> q, Keyset<Row3> keyset,
            int index) {
        try (EntityManager em = sessions.createEntityManager()) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            BuiltQuery<Row3> built = q.buildQuery(cb, Phase.MODEL, portable());
            Object[] cursor = keyset.laterPageCursors(cb).skip(index).findFirst().orElseThrow();
            built.query().where(keyset.after(cursor, built.joins(), cb).predicate());
            keyset.appendOrder(built, cb);
            TypedQuery<Tuple> typed = em.createQuery(built.query());
            for (var parameter : typed.getParameters()) {
                // Only the cursor's placeholders: the order's own literals are already bound by the provider.
                if (typed.isBound(parameter)) {
                    continue;
                }
                typed.setParameter((jakarta.persistence.Parameter) parameter,
                        parameter.getParameterType() == Long.class ? (Object) 5L : (Object) 1);
            }
            return typed.getResultList().stream().map(t -> built.map(t).id()).toList();
        }
    }

    @Test
    void ac_vnd_21_a_placeholder_cursor_selects_the_rows_a_value_cursor_does_in_both_directions() {
        for (boolean asc : List.of(true, false)) {
            for (NullPrecedence nulls : EXPLICIT) {
                var q = query(of(A, asc, nulls));
                Keyset<Row3> keyset = keyset(q, NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL);
                assertThat(afterPlaceholders(q, keyset, 0)).as("%s %s value", asc, nulls)
                        .containsExactlyElementsOf(
                                after(q, keyset, new Object[] {1, 5L}).stream().map(Row3::id).toList());
                assertThat(afterPlaceholders(q, keyset, 1)).as("%s %s null", asc, nulls)
                        .containsExactlyElementsOf(
                                after(q, keyset, new Object[] {null, 5L}).stream().map(Row3::id).toList());
            }
        }
    }

    @Test
    void ac_vnd_21_every_later_page_cursor_value_is_a_fresh_placeholder() {
        try (EntityManager em = sessions.createEntityManager()) {
            var q = query(of(A, true, NullPrecedence.FIRST));
            List<Object[]> cursors = keyset(q, NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL)
                    .laterPageCursors(em.getCriteriaBuilder()).toList();
            assertThat(cursors).hasSize(2).allSatisfy(c -> assertThat(c).hasSize(2));
            assertThat(cursors.get(0)[0]).isNotNull().isNotSameAs(cursors.get(0)[1]);
            assertThat(cursors.get(0)[1]).isNotSameAs(cursors.get(1)[1]);
            assertThat(cursors.get(1)[0]).isNull();
        }
    }

    /** The ids after {@code cursor} under {@code options}, with the parameters the cursor binds of its own. */
    private static List<Long> afterUnder(RenderOptions options, ModelQuery<KeysetRowEntity, Long, Row3> q,
            Keyset<Row3> keyset, Object[] cursor, int[] ownBinds) {
        try (EntityManager em = sessions.createEntityManager()) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            BuiltQuery<Row3> built = q.buildQuery(cb, Phase.MODEL, options);
            Keyset.Beyond beyond = keyset.after(cursor, built.joins(), cb);
            ownBinds[0] = beyond.parameters().size();
            built.query().where(beyond.predicate());
            keyset.appendOrder(built, cb);
            TypedQuery<Tuple> typed = em.createQuery(built.query());
            beyond.bindTo(typed);
            return typed.getResultList().stream().map(t -> built.map(t).id()).toList();
        }
    }

    private static final OperandBinder FRESH = new OperandBinder() {
        @Override
        public <T> ParameterExpression<T> parameter(CriteriaBuilder cb, Expression<?> typedBy, Class<T> type) {
            return cb.parameter(type);
        }
    };

    @Test
    void ac_flt_21_under_inline_value_handling_every_cursor_value_binds_as_a_parameter_of_its_own() {
        var q = query(A.asc(), B.asc());
        Keyset<Row3> keyset = keyset(q, NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL);
        Object[] cursor = {1, 10, 5L};
        List<Long> expected = after(q, keyset, cursor).stream().map(Row3::id).toList();
        for (RenderOptions options : List.of(portable().withInlinesValues(true),
                portable().withInlinesValues(true).withOperandBinder(FRESH))) {
            int[] binds = new int[1];
            // Branch 0 binds a; branch 1 a and b; branch 2 a, b and id: six values, none left to the provider.
            assertThat(afterUnder(options, q, keyset, cursor, binds)).isEqualTo(expected);
            assertThat(binds[0]).isEqualTo(6);
        }
        int[] binds = new int[1];
        assertThat(afterUnder(portable(), q, keyset, cursor, binds)).isEqualTo(expected);
        assertThat(binds[0]).isZero();
    }

    @Test
    void ac_flt_21_a_binder_that_returns_a_parameter_the_cursor_already_binds_is_refused() {
        var q = query(A.asc(), B.asc());
        Keyset<Row3> keyset = keyset(q, NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL);
        OperandBinder shared = new OperandBinder() {
            private ParameterExpression<?> only;

            @Override
            @SuppressWarnings("unchecked")
            public <T> ParameterExpression<T> parameter(CriteriaBuilder cb, Expression<?> typedBy, Class<T> type) {
                if (only == null) {
                    only = cb.parameter(type);
                }
                return (ParameterExpression<T>) only;
            }
        };
        try (EntityManager em = sessions.createEntityManager()) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            RenderOptions options = portable().withInlinesValues(true).withOperandBinder(shared);
            BuiltQuery<Row3> built = q.buildQuery(cb, Phase.MODEL, options);
            assertThatThrownBy(() -> keyset.after(new Object[] {1, 10, 5L}, built.joins(), cb))
                    .hasMessageContaining("already binds");
        }
    }

    @Test
    void ac_flt_21_a_keyset_loop_refuses_a_cursor_that_cannot_bind_before_its_first_statement() {
        RenderOptions inline = portable().withInlinesValues(true);
        ColumnField<Row3, KeysetRowEntity, Boolean> flag = ColumnField.of(Row3.class, ROOT, "flag", Boolean.class);
        try (EntityManager em = sessions.createEntityManager()) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            for (var column : List.of(A, flag)) {
                var q = ModelQuery.builder(ROOT, MAPPER)
                        .select(SelectSet.of(ID, A))
                        .primaryKey(PrimaryKey.of(ID))
                        .orderBy(column.asc())
                        .keyset()
                        .build();
                Keyset<Row3> keyset = keyset(q, NullOrdering.NULLS_FIRST, KeysetNullKeys.FAIL);
                keyset.requireBindableCursors(q.buildQuery(cb, Phase.MODEL, portable()).joins());
                var joins = q.buildQuery(cb, Phase.MODEL, inline).joins();
                if (column == flag) {
                    assertThatThrownBy(() -> keyset.requireBindableCursors(joins))
                            .hasMessageContaining("the keyset cursor under inline value handling")
                            .hasMessageContaining("Boolean");
                } else {
                    keyset.requireBindableCursors(joins);
                }
            }
        }
    }

    private static Keyset<Row3> keyset(ModelQuery<?, ?, Row3> q, NullOrdering ordering, KeysetNullKeys nullKeys) {
        return keyset(q, ordering, Optional.empty(), nullKeys);
    }

    private static Keyset<Row3> keyset(ModelQuery<?, ?, Row3> q, NullOrdering ordering,
            Optional<NullPrecedence> providerNulls, KeysetNullKeys nullKeys) {
        return Keyset.of(q, q.primaryKey().orElseThrow(), ordering, providerNulls, nullKeys);
    }

    private static Object[] cursorRow(ModelQuery<KeysetRowEntity, ?, Row3> q, Keyset<Row3> keyset, long id) {
        try (EntityManager em = sessions.createEntityManager()) {
            BuiltQuery<Row3> built = q.buildQuery(em.getCriteriaBuilder(), Phase.MODEL, portable());
            for (Tuple tuple : em.createQuery(built.query()).getResultList()) {
                Row row = built.selection().row(tuple);
                if (row.get(ID) == id) {
                    return keyset.cursor(row);
                }
            }
        }
        throw new AssertionError("no row " + id);
    }
}
