package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ChildLoad;
import com.rey.modelquery.core.ChildQuery;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.JoinField;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.NullOrdering;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.Outer;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.spi.VendorProfile;
import com.rey.modelquery.jpa.vendor.ChildStatements;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Query;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.JoinType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.hibernate.SessionFactory;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A correlated child's statements as rendered over in-memory H2: the two-root round, its terms and their order, the
 * lift's {@code LEFT} joins with the parent query's join filters, the per-parent reference, and the per-parent
 * grouping, dedupe, bound and refusals the rounds share with keyed children (api/15 R-FCH-25, R-FCH-11; AC-FCH-57).
 */
class CorrelatedChildStatementTest {

    record Parent(Long id, List<Row> rows) {}

    record Row(Long id, Integer b) {}

    record OneParent(Long id, Optional<Row> row) {}

    record NestedParent(Long id, List<Parent> children) {}

    record LiftedParent(Long id, Long relatedId, List<Row> rows) {}

    record CollatedParent(String id, List<Row> rows) {}

    record TaggedParent(Long id, List<Parent> children) {}

    record Chain(Long id, LiftedParent up) {}

    /** A parent whose key the database compares without case, so a key read back can differ from the one bound. */
    @Entity
    static class CollatedParentEntity {
        @Id
        @Column(columnDefinition = "varchar_ignorecase(16)")
        String id;
    }

    /** A row and its parent row, three deep: a join plan's nested models have a parent of their own. */
    @Entity
    @Table(name = "chained_rows")
    static class ChainedRowEntity {
        @Id
        Long id;

        @ManyToOne
        @JoinColumn(name = "parent_id")
        ChainedRowEntity parent;
    }

    private static final TableField<KeysetRowEntity, KeysetRowEntity> ROOT = TableField.root(KeysetRowEntity.class);
    private static final ColumnField<Parent, KeysetRowEntity, Long> PARENT_ID =
            ColumnField.of(Parent.class, ROOT, "id", Long.class);
    private static final ColumnField<Row, KeysetRowEntity, Long> ID = ColumnField.of(Row.class, ROOT, "id", Long.class);
    private static final ColumnField<Row, KeysetRowEntity, Integer> B =
            ColumnField.of(Row.class, ROOT, "b", Integer.class);
    private static final TableField<TaggedRowEntity, TaggedRowEntity> TAGGED_ROOT =
            TableField.root(TaggedRowEntity.class);
    private static final TableField<TaggedRowEntity, TaggedRowEntity> TAGGED_PARENT =
            TableField.join(TAGGED_ROOT, "parent", JoinType.INNER);
    private static final ColumnField<Row, TaggedRowEntity, Long> TAGGED_ID =
            ColumnField.of(Row.class, TAGGED_ROOT, "id", Long.class);
    private static final TableField<TaggedRowEntity, String> TAGS =
            TableField.join(TAGGED_ROOT, "tags", JoinType.INNER);
    private static final ColumnField<Row, String, String> TAG = ColumnField.element(Row.class, TAGS, String.class);

    private static final List<String> SQL = Collections.synchronizedList(new ArrayList<>());

    private static SessionFactory sessions;

    /**
     * Keyset rows 1 to 5, {@code b} ten times the id below 4; tagged row 2's parent is row 1, tagged "b", "a", "b";
     * chained row 3's parent is row 2, whose parent is row 1.
     */
    @BeforeAll
    static void seed() {
        sessions = new Configuration()
                .addAnnotatedClass(KeysetRowEntity.class)
                .addAnnotatedClass(TaggedRowEntity.class)
                .addAnnotatedClass(CollatedParentEntity.class)
                .addAnnotatedClass(ChainedRowEntity.class)
                .addAnnotatedClass(ElementChildTest.Owner.class)
                .buildSessionFactory(new StandardServiceRegistryBuilder()
                        .applySetting(AvailableSettings.JAKARTA_JDBC_URL,
                                "jdbc:h2:mem:correlated-child-statements;DB_CLOSE_DELAY=-1")
                        .applySetting(AvailableSettings.JAKARTA_JDBC_USER, "sa")
                        .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, "")
                        .applySetting(AvailableSettings.HBM2DDL_AUTO, "create-drop")
                        .applySetting(AvailableSettings.STATEMENT_INSPECTOR, (StatementInspector) sql -> {
                            SQL.add(sql);
                            return sql;
                        })
                        .build());
        try (EntityManager em = sessions.createEntityManager()) {
            em.getTransaction().begin();
            em.persist(new KeysetRowEntity(1, 1, 10, 0));
            em.persist(new KeysetRowEntity(2, 2, 20, 0));
            em.persist(new KeysetRowEntity(3, 3, 30, 0));
            em.persist(new KeysetRowEntity(4, 4, 110, 1));
            em.persist(new KeysetRowEntity(5, 5, 120, 1));
            var first = new TaggedRowEntity(1, "b", "a", "b");
            var second = new TaggedRowEntity(2, "c");
            second.parent = first;
            em.persist(first);
            em.persist(second);
            var collated = new CollatedParentEntity();
            collated.id = "A";
            em.persist(collated);
            ChainedRowEntity up = null;
            for (long id = 1; id <= 3; id++) {
                var chained = new ChainedRowEntity();
                chained.id = id;
                chained.parent = up;
                em.persist(chained);
                up = chained;
            }
            em.getTransaction().commit();
        }
    }

    @AfterAll
    static void close() {
        sessions.close();
    }

    @BeforeEach
    void reset() {
        SQL.clear();
    }

    @Test
    void ac_fch_57_a_round_has_two_roots_ands_child_filters_then_correlation_then_keys_and_selects_the_key_last() {
        var query = parents().where(f -> f.lte(PARENT_ID, 2L)).orderBy(PARENT_ID.asc())
                .fetch(correlatedRows(CorrelatedChildStatementTest::childRows,
                        (f, outer) -> f.compare(ID, Op.GTE, outer.column(PARENT_ID)),
                        q -> q.unbounded().where(f -> f.lt(B, 100)).orderBy(ID.asc())))
                .build();
        withExecutor(executor -> assertThat(executor.list(query, Limit.unlimited())).containsExactly(
                new Parent(1L, List.of(new Row(1L, 10), new Row(2L, 20), new Row(3L, 30))),
                new Parent(2L, List.of(new Row(2L, 20), new Row(3L, 30)))));
        assertThat(SQL).hasSize(2);
        // A self-correlation: the child and the parent are two roots of one entity, each with its own alias.
        assertThat(SQL.get(1)).containsPattern("select (\\w+)\\.id,\\1\\.b,(\\w+)\\.id from keyset_rows \\1"
                + "(?:,| cross join )keyset_rows \\2 where \\1\\.b<\\? and \\1\\.id>=\\2\\.id "
                + "and \\2\\.id in \\(\\?,\\?\\) order by (?:1|\\1\\.id)");
    }

    @Test
    void ac_fch_57_a_customizer_replaces_only_the_child_filters_and_the_correlation_and_keys_follow_once() {
        var query = parents().where(f -> f.lte(PARENT_ID, 2L)).orderBy(PARENT_ID.asc())
                .fetch(correlatedRows(() -> childRows().customize((spec, joins, criteria, cb, phase) ->
                                criteria.where(cb.lt(ID.path(joins), 3L))),
                        (f, outer) -> f.compare(ID, Op.GTE, outer.column(PARENT_ID)),
                        q -> q.unbounded().where(f -> f.gt(B, 1_000))))
                .build();
        withExecutor(executor -> assertThat(executor.list(query, Limit.unlimited())).containsExactly(
                new Parent(1L, List.of(new Row(1L, 10), new Row(2L, 20))), new Parent(2L, List.of(new Row(2L, 20)))));
        assertThat(SQL.get(1)).containsPattern("where (\\w+)\\.id<\\? and \\1\\.id>=(\\w+)\\.id and \\2\\.id in ")
                .doesNotContain("b>?");
    }

    @Test
    void ac_fch_57_a_lifted_join_renders_left_and_replays_the_parent_join_filter() {
        var related = TableField.<TaggedRowEntity, TaggedRowEntity>join(TAGGED_ROOT, "parent", JoinType.LEFT)
                .as("related").on((join, cb) -> cb.gt(join.<Long>get("id"), 0L));
        var parentId = ColumnField.of(LiftedParent.class, TAGGED_ROOT, "id", Long.class);
        var relatedId = ColumnField.of(LiftedParent.class, related, "id", Long.class);
        var child = correlatedField(parentId, CorrelatedChildStatementTest::childRows, true,
                (parent, rows) -> new LiftedParent(parent.id(), parent.relatedId(), rows));
        var plan = FetchPlan.of(SelectSet.of(parentId, relatedId))
                .child(child, FetchPlan.of(SelectSet.of(ID, B)), (f, outer) -> {
                    var lifted = outer.column(relatedId);
                    return f.or(one -> one.compare(ID, Op.EQ, lifted), other -> other.isNull(lifted).eq(ID, 2L));
                }, ChildQuery::unbounded);
        var parent = ModelQuery.builder(TAGGED_ROOT,
                        row -> new LiftedParent(row.get(parentId), row.get(relatedId), List.of()))
                .primaryKey(PrimaryKey.of(parentId)).where(f -> f.eq(parentId, 2L)).fetch(plan);
        var unfiltered = parent.build();
        var filtered = parent.joinFilter(related, f -> f.gt(relatedId, 1L)).build();
        withTaggedExecutor(executor -> {
            // The parent query's join filter leaves row 2 with no related row: only the isNull branch matches.
            var actual = executor.list(filtered, Limit.unlimited());
            assertThat(actual).containsExactly(new LiftedParent(2L, null, List.of(new Row(2L, 20))));
            assertThat(SQL.get(1)).containsPattern("from keyset_rows \\w+(?:,| cross join )tagged_rows \\w+ "
                    + "left join tagged_rows \\w+ on .*and \\w+\\.(?:id|parent_id)>\\? "
                    + "and \\w+\\.(?:id|parent_id)>\\? where ");
            SQL.clear();
            assertThat(reference(executor).list(filtered, Limit.unlimited())).isEqualTo(actual);
            assertThat(SQL.get(1)).containsPattern("exists\\(select 1 from tagged_rows \\w+ "
                    + "left join tagged_rows \\w+ on .*and \\w+\\.(?:id|parent_id)>\\? "
                    + "and \\w+\\.(?:id|parent_id)>\\? where ");
            assertThat(executor.list(unfiltered, Limit.unlimited()))
                    .containsExactly(new LiftedParent(2L, 1L, List.of(new Row(1L, 10))));
        });
    }

    @Test
    void ac_fch_57_a_child_customizer_sees_both_roots_and_its_predicate_through_the_join_context_lands_on_the_child() {
        var roots = new ArrayList<Integer>();
        var query = parents().where(f -> f.lte(PARENT_ID, 2L)).orderBy(PARENT_ID.asc())
                .fetch(correlatedRows(() -> childRows().customize((spec, joins, criteria, cb, phase) -> {
                            roots.add(criteria.getRoots().size());
                            criteria.where(cb.lt(ID.path(joins), 2L));
                        }),
                        (f, outer) -> f.compare(ID, Op.GTE, outer.column(PARENT_ID)),
                        ChildQuery::unbounded))
                .build();
        withExecutor(executor -> assertThat(executor.list(query, Limit.unlimited())).containsExactly(
                new Parent(1L, List.of(new Row(1L, 10))), new Parent(2L, List.of())));
        assertThat(roots).contains(2);
        assertThat(SQL.get(1)).containsPattern("where (\\w+)\\.id<\\? and \\1\\.id>=(\\w+)\\.id and \\2\\.id in ");
    }

    /** A filtered-join parent whose plan is rebound per build, bound per request: one definition, many builds. */
    private static ModelQuery.Builder<TaggedRowEntity, Long, LiftedParent> reboundParent() {
        var related = TableField.<TaggedRowEntity, TaggedRowEntity>join(TAGGED_ROOT, "parent", JoinType.LEFT)
                .as("related").on((join, cb) -> cb.gt(join.<Long>get("id"), 0L));
        var parentId = ColumnField.of(LiftedParent.class, TAGGED_ROOT, "id", Long.class);
        var relatedId = ColumnField.of(LiftedParent.class, related, "id", Long.class);
        var counted = correlatedField(parentId, () -> childRows(), true,
                (parent, rows) -> new LiftedParent(parent.id(), parent.relatedId(), rows));
        var plan = FetchPlan.of(SelectSet.of(parentId, relatedId)).child(counted, FetchPlan.of(SelectSet.of(ID, B)),
                (f, outer) -> f.compare(ID, Op.EQ, outer.column(relatedId)), ChildQuery::unbounded);
        return ModelQuery.builder(TAGGED_ROOT,
                        row -> new LiftedParent(row.get(parentId), row.get(relatedId), List.of()))
                .primaryKey(PrimaryKey.of(parentId)).where(f -> f.compare(parentId, Op.EQ, Expr.param(BOUND_ID)))
                .joinFilter(related, f -> f.gt(relatedId, 0L)).fetch(plan);
    }

    private static final QueryParam<Long> BOUND_ID = QueryParam.of("boundId", Long.class);

    @Test
    void ac_fch_57_two_bound_builds_of_one_definition_share_one_first_use_fetch_build_check() {
        var base = reboundParent();
        var first = base.bind(BOUND_ID, 1L).build();
        var second = base.bind(BOUND_ID, 2L).build();
        assertThat(second.definitionKey()).isSameAs(first.definitionKey());
        assertThat(second.fetch()).isNotSameAs(first.fetch());
        var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
        withTaggedExecutor(config, executor -> {
            executor.list(first, Limit.unlimited());
            int checked = auditEntries(executor).size();
            assertThat(checked).isPositive();
            executor.list(second, Limit.unlimited());
            // The rebound plan of the second build is the same definition: no second fetch-build check.
            assertThat(auditEntries(executor)).hasSize(checked);
        });
    }

    @Test
    // Guards the key split of withFetch (a separate definition key), not the shared first-use check (F5).
    void ac_fch_57_a_with_fetch_copy_of_a_bound_definition_is_checked_on_its_own_first_use() {
        var bound = reboundParent().bind(BOUND_ID, 2L).build();
        var swapped = bound.withFetch(reboundParent().bind(BOUND_ID, 2L).build().fetch()
                .orElseThrow());
        assertThat(swapped.definitionKey()).isNotSameAs(bound.definitionKey());
        var config = ModelQueryConfig.defaults().trustedKeyAudit(TrustedKeyAudit.FIRST_USE);
        withTaggedExecutor(config, executor -> {
            executor.list(bound, Limit.unlimited());
            int checked = auditEntries(executor).size();
            executor.list(swapped, Limit.unlimited());
            int both = auditEntries(executor).size();
            assertThat(both).isGreaterThan(checked);
            executor.list(swapped, Limit.unlimited());
            assertThat(auditEntries(executor)).hasSize(both);
        });
    }

    /** The fetch plans' audited definitions the executor holds: one entry per fetch-build check it has run. */
    private static Map<?, ?> auditEntries(ModelQueryExecutor<?> executor) {
        try {
            var field = DefaultModelQueryExecutor.class.getDeclaredField("trustedFetchAudits");
            field.setAccessible(true);
            return (Map<?, ?>) field.get(executor);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    @Test
    void ac_fch_57_a_lifted_inner_join_with_no_row_keeps_the_parent_and_matches_is_null() {
        var parentId = ColumnField.of(LiftedParent.class, TAGGED_ROOT, "id", Long.class);
        var relatedId = ColumnField.of(LiftedParent.class, TAGGED_PARENT, "id", Long.class);
        var child = correlatedField(parentId, CorrelatedChildStatementTest::childRows, true,
                (parent, rows) -> new LiftedParent(parent.id(), parent.relatedId(), rows));
        var plan = FetchPlan.of(SelectSet.of(parentId))
                .child(child, FetchPlan.of(SelectSet.of(ID, B)), (f, outer) -> f.isNull(outer.column(relatedId))
                        .compare(ID, Op.EQ, outer.column(parentId)), ChildQuery::unbounded);
        var query = ModelQuery.builder(TAGGED_ROOT, row -> new LiftedParent(row.get(parentId), null, List.of()))
                .primaryKey(PrimaryKey.of(parentId)).orderBy(parentId.asc()).fetch(plan).build();
        withTaggedExecutor(executor -> {
            var actual = executor.list(query, Limit.unlimited());
            assertThat(actual).containsExactly(new LiftedParent(1L, null, List.of(new Row(1L, 10))),
                    new LiftedParent(2L, null, List.of()));
            assertThat(SQL.get(1)).contains("left join tagged_rows").doesNotContainPattern("(?<!left) join ");
            assertThat(reference(executor).list(query, Limit.unlimited())).isEqualTo(actual);
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_fch_57_the_reference_loads_each_parent_through_a_correlated_sub_select_with_its_own_key(
            boolean inline) {
        var plan = correlatedRows(CorrelatedChildStatementTest::childRows,
                (f, outer) -> f.compare(ID, Op.LTE, outer.column(PARENT_ID)).lt(B, 100), ChildQuery::unbounded);
        try (EntityManager em = sessions.createEntityManager()) {
            var options = RenderOptions.portable().withInlinesValues(inline);
            var built = plan.childLoads().get(0).buildReference(em.getCriteriaBuilder(), options, 2L);
            var query = em.createQuery(built.query());
            built.joins().statementParameters().forEach((parameter, value) -> bind(query, parameter, value));
            assertThat(query.getResultList()).extracting(tuple -> tuple.get(0)).containsExactlyInAnyOrder(1L, 2L);
        }
        assertThat(SQL).singleElement().satisfies(sql -> assertThat(sql).containsPattern(
                "from keyset_rows (\\w+) where exists\\(select 1 from keyset_rows (\\w+) where "
                        + "\\1\\.id<=\\2\\.id and \\1\\.b<\\? and \\2\\.id=\\?\\)"));
    }

    @Test
    void ac_fch_57_rounds_and_reference_give_the_same_parents_in_rounds_split_by_the_correlation_binds() {
        var query = parents().orderBy(PARENT_ID.asc()).fetch(correlatedRows(CorrelatedChildStatementTest::childRows,
                (f, outer) -> f.compare(ID, Op.EQ, outer.column(PARENT_ID)).gte(B, 0).lt(B, 1_000),
                ChildQuery::unbounded)).build();
        withExecutor(bindLimit(2), executor -> assertThatThrownBy(() -> executor.list(query, Limit.unlimited()))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1307)));
        assertThat(SQL).as("the one-key check counts the correlation's two binds, before any statement").isEmpty();
        var expected = List.of(new Parent(1L, List.of(new Row(1L, 10))), new Parent(2L, List.of(new Row(2L, 20))),
                new Parent(3L, List.of(new Row(3L, 30))), new Parent(4L, List.of(new Row(4L, 110))),
                new Parent(5L, List.of(new Row(5L, 120))));
        withExecutor(bindLimit(4), executor -> {
            assertThat(executor.list(query, Limit.unlimited())).isEqualTo(expected);
            assertThat(SQL.subList(1, SQL.size())).hasSize(3)
                    .allSatisfy(sql -> assertThat(sql).contains("b>=?", "b<?"));
            assertThat(SQL.get(1)).contains(" in (?,?)");
            assertThat(SQL.get(3)).contains(" in (?)");
            SQL.clear();
            assertThat(reference(executor).list(query, Limit.unlimited())).isEqualTo(expected);
            assertThat(SQL).hasSize(6);
            assertThat(SQL.subList(1, 6)).allSatisfy(sql -> assertThat(sql).contains("exists(select 1 from")
                    .doesNotContain(" in ("));
        });
    }

    @Test
    void ac_fch_57_a_child_matching_many_parents_is_kept_per_parent_in_the_child_order() {
        var query = parents().where(f -> f.in(PARENT_ID, List.of(1L, 3L))).orderBy(PARENT_ID.asc())
                .fetch(correlatedRows(CorrelatedChildStatementTest::childRows,
                        (f, outer) -> f.compare(ID, Op.LTE, outer.column(PARENT_ID)),
                        q -> q.maxPerParent(3).orderBy(B.desc())))
                .build();
        var expected = List.of(new Parent(1L, List.of(new Row(1L, 10))),
                new Parent(3L, List.of(new Row(3L, 30), new Row(2L, 20), new Row(1L, 10))));
        withExecutor(executor -> {
            assertThat(executor.list(query, Limit.unlimited())).isEqualTo(expected);
            assertThat(reference(executor).list(query, Limit.unlimited())).isEqualTo(expected);
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_fch_57_max_per_parent_caps_the_round_and_unbounded_reads_every_row(boolean perParent) {
        var bounded = parents().where(f -> f.eq(PARENT_ID, 3L)).fetch(correlatedRows(
                CorrelatedChildStatementTest::childRows, (f, outer) -> f.compare(ID, Op.LTE, outer.column(PARENT_ID)),
                q -> q.maxPerParent(1))).build();
        var unbounded = parents().where(f -> f.eq(PARENT_ID, 3L)).fetch(correlatedRows(
                CorrelatedChildStatementTest::childRows, (f, outer) -> f.compare(ID, Op.LTE, outer.column(PARENT_ID)),
                ChildQuery::unbounded)).build();
        withExecutor(executor -> {
            var selected = perParent ? reference(executor) : executor;
            assertThatThrownBy(() -> selected.list(bounded, Limit.unlimited()))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2603))
                    .hasMessageContaining("key 3 has 2 children");
            assertThat(SQL.get(1)).contains("fetch first");
            assertThat(selected.list(unbounded, Limit.unlimited()))
                    .containsExactly(new Parent(3L, List.of(new Row(1L, 10), new Row(2L, 20), new Row(3L, 30))));
            assertThat(SQL.get(3)).doesNotContain("fetch first");
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_fch_57_to_many_order_repeats_count_toward_the_bound_before_dedupe(boolean perParent) {
        Supplier<ModelQuery.Builder<?, ?, Row>> rows = () -> ModelQuery
                .builder(TAGGED_ROOT, row -> new Row(row.get(TAGGED_ID), null)).primaryKey(PrimaryKey.of(TAGGED_ID));
        UnaryOperator<ChildQuery<Row>> orderAndBound =
                q -> q.where(f -> f.in(TAG, List.of("a", "b"))).orderBy(TAG.asc()).maxPerParent(2);
        var keyed = parents().where(f -> f.eq(PARENT_ID, 1L)).fetch(FetchPlan.of(SelectSet.of(PARENT_ID))
                .child(keyedField(rows), FetchPlan.of(SelectSet.of(TAGGED_ID)), orderAndBound)).build();
        var correlated = parents().where(f -> f.eq(PARENT_ID, 1L)).fetch(FetchPlan.of(SelectSet.of(PARENT_ID))
                .child(correlatedField(PARENT_ID, rows), FetchPlan.of(SelectSet.of(TAGGED_ID)),
                        (f, outer) -> f.compare(TAGGED_ID, Op.EQ, outer.column(PARENT_ID)), orderAndBound)).build();
        withExecutor(executor -> {
            var selected = perParent ? reference(executor) : executor;
            assertThatThrownBy(() -> executor.list(keyed, Limit.unlimited())).hasMessageContaining("MQ2603");
            assertThatThrownBy(() -> selected.list(correlated, Limit.unlimited()))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2603));
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ac_fch_57_a_correlation_through_a_child_collection_matches_once_per_parent(boolean perParent) {
        Supplier<ModelQuery.Builder<?, ?, Row>> rows = () -> ModelQuery
                .builder(TAGGED_ROOT, row -> new Row(row.get(TAGGED_ID), null)).primaryKey(PrimaryKey.of(TAGGED_ID));
        BiFunction<Filters<Row>, Outer<Parent, Row>, Filters<Row>> correlation =
                (f, outer) -> f.eq(TAG, "b").compare(TAGGED_ID, Op.EQ, outer.column(PARENT_ID));
        var plan = FetchPlan.of(SelectSet.of(TAGGED_ID));
        // Row 1 is tagged "b" twice and "a" once: the correlation and the child filter match independent elements.
        var query = parents().where(f -> f.eq(PARENT_ID, 1L)).fetch(FetchPlan.of(SelectSet.of(PARENT_ID))
                .child(correlatedField(PARENT_ID, rows), plan, correlation,
                        q -> q.maxPerParent(1).where(f -> f.eq(TAG, "a")))).build();
        withExecutor(executor -> {
            var selected = perParent ? reference(executor) : executor;
            assertThat(selected.list(query, Limit.unlimited()))
                    .containsExactly(new Parent(1L, List.of(new Row(1L, null))));
            assertThat(SQL.get(1)).contains("exists(select 1 from tagged_rows");
        });
    }

    @Test
    void ac_fch_57_a_to_one_child_is_empty_with_no_row_and_mq2601_with_two() {
        var parentId = ColumnField.of(OneParent.class, ROOT, "id", Long.class);
        var child = correlatedField(parentId, CorrelatedChildStatementTest::childRows, false,
                (parent, rows) -> new OneParent(parent.id(), rows.stream().findFirst()));
        var plan = FetchPlan.of(SelectSet.of(parentId)).child(child, FetchPlan.of(SelectSet.of(ID, B)),
                (f, outer) -> f.compare(ID, Op.LT, outer.column(parentId)), ChildQuery::unbounded);
        var parent = ModelQuery.builder(ROOT, row -> new OneParent(row.get(parentId), Optional.empty()))
                .primaryKey(PrimaryKey.of(parentId)).fetch(plan).orderBy(parentId.asc());
        var oneOrNone = parent.where(f -> f.lte(parentId, 2L)).build();
        var many = parent.where(f -> f.eq(parentId, 3L)).build();
        withExecutor(executor -> {
            assertThat(executor.list(oneOrNone, Limit.unlimited())).containsExactly(
                    new OneParent(1L, Optional.empty()), new OneParent(2L, Optional.of(new Row(1L, 10))));
            assertThatThrownBy(() -> executor.list(many, Limit.unlimited()))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2601))
                    .hasMessageContaining("two distinct rows for key 3");
        });
    }

    @Test
    void ac_fch_57_a_parent_key_read_back_equal_to_no_requested_key_is_mq2604() {
        var root = TableField.root(CollatedParentEntity.class);
        var parentId = ColumnField.of(CollatedParent.class, root, "id", String.class);
        var field = correlatedField(parentId, CorrelatedChildStatementTest::childRows, true,
                (parent, rows) -> new CollatedParent(parent.id(), rows));
        var plan = FetchPlan.of(SelectSet.of(parentId)).child(field, FetchPlan.of(SelectSet.of(ID, B)),
                (f, outer) -> f.eq(ID, 1L).isNotNull(outer.column(parentId)), ChildQuery::unbounded);
        try (EntityManager em = sessions.createEntityManager()) {
            var executor = ModelQueryExecutor.create(em, CollatedParentEntity.class, ModelQueryConfig.defaults());
            assertThatThrownBy(() -> ChildStatements.run(executor, plan.childLoads().get(0), List.of("a")))
                    .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2604))
                    .hasMessageContaining("A");
        }
    }

    @Test
    void ac_fch_60_a_broken_rank_exceeding_either_bound_names_the_cap() {
        var field = keyedField(() -> ModelQuery.builder(TAGGED_ROOT, row -> new Row(row.get(TAGGED_ID), null))
                .primaryKey(PrimaryKey.of(TAGGED_ID)));
        var load = FetchPlan.of(SelectSet.of(PARENT_ID)).child(field, FetchPlan.of(SelectSet.of(TAGGED_ID)),
                q -> q.firstPerParent(2)).childLoads().get(0);
        // Three distinct children of one key, still below the five-row round limit.
        assertThatThrownBy(() -> DefaultModelQueryExecutor.checkBound(load, 2, false,
                Map.of(1L, Set.of(1L, 2L, 3L), 2L, Set.of()), Map.of(1L, 3)))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2603))
                .hasMessageContaining("firstPerParent(2)").hasMessageContaining("key 1 has 3 distinct children");
        // A repeated pair reaches the round limit without exceeding either distinct count.
        assertThatThrownBy(() -> DefaultModelQueryExecutor.checkBound(load, 2, true,
                Map.of(1L, Set.of(1L, 2L), 2L, Set.of(3L, 4L)), Map.of(1L, 3, 2L, 2)))
                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ2603))
                .hasMessageContaining("firstPerParent(2)").hasMessageContaining("cap of 2 x 2 + 1 rows");
    }

    @Test
    void ac_fch_61_an_extra_root_in_a_correlated_customizer_is_refused_on_both_paths_before_sql() {
        var plan = correlatedRows(() -> childRows().customize((spec, joins, query, cb, phase) ->
                query.from(KeysetRowEntity.class)),
                (f, outer) -> f.compare(ID, Op.GT, outer.column(PARENT_ID)), q -> q.firstPerParent(1));
        var query = parents().where(f -> f.eq(PARENT_ID, -1L)).fetch(plan).build();
        withExecutor(executor -> {
            for (var reader : List.of(executor, reference(executor))) {
                assertThatThrownBy(() -> reader.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715));
            }
        });
        assertThat(SQL).isEmpty();
    }

    @Test
    void ac_fch_61_a_keyed_cap_without_the_hibernate_module_needs_a_renderer() {
        var field = keyedField(() -> ModelQuery.builder(TAGGED_ROOT, row -> new Row(row.get(TAGGED_ID), null))
                .primaryKey(PrimaryKey.of(TAGGED_ID)));
        var plan = FetchPlan.of(SelectSet.of(PARENT_ID)).child(field, FetchPlan.of(SelectSet.of(TAGGED_ID)),
                q -> q.where(f -> f.eq(TAG, "a")).firstPerParent(1));
        var query = parents().where(f -> f.eq(PARENT_ID, -1L)).fetch(plan).build();
        withExecutor(executor -> assertThatThrownBy(() -> executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT))
                .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ4014))
                .hasMessageContaining("SourceRenderer"));
        assertThat(SQL).isEmpty();
    }

    @Test
    void ac_fch_61_a_string_parent_key_cannot_partition_a_correlated_round() {
        var root = TableField.root(CollatedParentEntity.class);
        var id = ColumnField.of(CollatedParent.class, root, "id", String.class);
        var field = correlatedField(id, CorrelatedChildStatementTest::childRows, true,
                (parent, rows) -> new CollatedParent(parent.id(), rows));
        var plan = FetchPlan.of(SelectSet.of(id)).child(field, FetchPlan.of(SelectSet.of(ID, B)),
                (f, outer) -> f.isNotNull(outer.column(id)), q -> q.firstPerParent(1));
        var query = ModelQuery.builder(root, row -> new CollatedParent(row.get(id), List.of()))
                .primaryKey(PrimaryKey.of(id)).where(f -> f.eq(id, "missing")).fetch(plan).build();
        withExecutor(CollatedParentEntity.class, executor ->
                assertThatThrownBy(() -> executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715))
                        .hasMessageContaining("String parent key"));
        assertThat(SQL).isEmpty();
    }

    @Test
    void ac_fch_61_key_groups_check_collections_before_requiring_a_renderer() {
        var groups = KeyGroups.by(Long.class, (Long key) -> key).bind(BOUND_ID, key -> key).assumeInRange();
        var field = keyedField(() -> ModelQuery.builder(TAGGED_ROOT, row -> new Row(row.get(TAGGED_ID), null))
                .primaryKey(PrimaryKey.of(TAGGED_ID)));
        for (boolean order : List.of(false, true)) {
            var plan = FetchPlan.of(SelectSet.of(PARENT_ID)).child(field, FetchPlan.of(SelectSet.of(TAGGED_ID)),
                    q -> (order ? q.orderBy(TAG.asc()) : q)
                            .where(f -> f.compare(TAGGED_ID, Op.GTE, Expr.param(BOUND_ID)))
                            .keyGroups(groups).firstPerParent(1));
            var query = parents().where(f -> f.eq(PARENT_ID, -1L)).fetch(plan).build();
            withExecutor(executor -> {
                var failure = assertThatThrownBy(() -> executor.page(query, PageSpec.of(0, 1), CountMode.NO_COUNT));
                if (order) {
                    failure.isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715));
                } else {
                    failure.isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ4014))
                            .hasMessageContaining("SourceRenderer");
                }
            });
            assertThat(SQL).isEmpty();
        }
    }

    @Test
    void ac_fch_61_a_treat_only_in_the_correlation_refuses_a_direct_statement() {
        class Subtype extends KeysetRowEntity {}
        var treated = ColumnField.of(Row.class, ROOT.treat(Subtype.class), "id", Long.class);
        var plan = correlatedRows(CorrelatedChildStatementTest::childRows,
                (f, outer) -> f.compare(treated, Op.EQ, outer.column(PARENT_ID)), q -> q.firstPerParent(1));
        var load = parents().fetch(plan).build().fetch().orElseThrow().childLoads().get(0);
        withExecutor(executor -> assertThatThrownBy(() -> ChildStatements.run(executor, load, List.of(1L)))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1715)));
        assertThat(SQL).isEmpty();
    }

    @Test
    void ac_fch_61_a_capped_correlated_statement_needs_a_renderer() {
        var plan = correlatedRows(CorrelatedChildStatementTest::childRows,
                (f, outer) -> f.compare(ID, Op.EQ, outer.column(PARENT_ID)), q -> q.firstPerParent(1));
        var load = parents().fetch(plan).build().fetch().orElseThrow().childLoads().get(0);
        withExecutor(executor -> assertThatThrownBy(() -> ChildStatements.run(executor, load, List.of(1L)))
                .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ4014))
                .hasMessageContaining("SourceRenderer"));
        assertThat(SQL).isEmpty();
    }

    @Test
    void ac_fch_61_a_correlated_cap_below_an_element_child_needs_a_renderer() {
        var ownerKey = ElementChildTest.OWNER_KEY;
        // A correlation needs an entity parent (R-FCH-25). Reach it by the element's owner key.
        ChildField<ElementChildTest.Row, Parent> owners = new ChildField<>() {
            public String name() { return "owners"; }
            public ColumnField<ElementChildTest.Row, ?, ?> key() { return ownerKey; }
            public Optional<ColumnField<Parent, ?, ?>> foreignKey() { return Optional.of(PARENT_ID); }
            public Optional<TableField<?, ?>> through() { return Optional.empty(); }
            public boolean isToMany() { return true; }
            public ModelQuery.Builder<?, ?, Parent> query() { return parents(); }
            public ElementChildTest.Row with(ElementChildTest.Row row, List<Parent> parents) { return row; }
        };
        var rows = correlatedRows(CorrelatedChildStatementTest::childRows,
                (f, outer) -> f.compare(ID, Op.EQ, outer.column(PARENT_ID)), q -> q.firstPerParent(1));
        var elements = FetchPlan.of(SelectSet.of(ownerKey)).child(owners, rows);
        var id = ElementChildTest.ID;
        var plan = FetchPlan.of(SelectSet.of(id)).child(ElementChildTest.CHILD, elements);
        var query = ModelQuery.builder(ElementChildTest.ROOT,
                row -> new ElementChildTest.Parent(row.get(id), List.of()))
                .primaryKey(PrimaryKey.of(id)).fetch(plan).build();
        withExecutor(ElementChildTest.Owner.class, executor ->
                assertThatThrownBy(() -> executor.list(query, Limit.unlimited()))
                        .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ4014))
                        .hasMessageContaining("SourceRenderer"));
        assertThat(SQL).isEmpty();
    }

    @Test
    void ac_fch_61_a_direct_or_nested_correlated_cap_needs_a_renderer_before_the_parent_statement() {
        var parentId = ColumnField.of(NestedParent.class, ROOT, "id", Long.class);
        var child = correlatedField(parentId, CorrelatedChildStatementTest::parents, true,
                (parent, rows) -> new NestedParent(parent.id(), rows));
        for (boolean nested : List.of(false, true)) {
            var grandchildren = correlatedRows(CorrelatedChildStatementTest::childRows,
                    (f, outer) -> f.compare(ID, Op.EQ, outer.column(PARENT_ID)),
                    q -> nested ? q.firstPerParent(1) : q.unbounded());
            var plan = FetchPlan.of(SelectSet.of(parentId)).child(child, grandchildren,
                    (f, outer) -> f.compare(PARENT_ID, Op.LTE, outer.column(parentId)),
                    q -> nested ? q.unbounded() : q.firstPerParent(1));
            var query = ModelQuery.builder(ROOT, row -> new NestedParent(row.get(parentId), List.of()))
                    .primaryKey(PrimaryKey.of(parentId)).fetch(plan).build();
            withExecutor(executor -> assertThatThrownBy(() -> executor.list(query, Limit.unlimited()))
                    .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ4014))
                    .hasMessageContaining("SourceRenderer"));
            assertThat(SQL).isEmpty();
        }
    }

    @Test
    void ac_fch_57_a_shared_child_gets_its_own_children_and_a_nested_correlation_builds() {
        var parentId = ColumnField.of(NestedParent.class, ROOT, "id", Long.class);
        var child = correlatedField(parentId, CorrelatedChildStatementTest::parents, true,
                (parent, rows) -> new NestedParent(parent.id(), rows));
        // The child plan has its own correlated child: building it must not read that correlation as a stray lift.
        var grandchildren = correlatedRows(CorrelatedChildStatementTest::childRows,
                (f, outer) -> f.compare(ID, Op.EQ, outer.column(PARENT_ID)), q -> q.maxPerParent(1));
        var plan = FetchPlan.of(SelectSet.of(parentId)).child(child, grandchildren,
                (f, outer) -> f.eq(PARENT_ID, 1L).compare(PARENT_ID, Op.LTE, outer.column(parentId)),
                q -> q.maxPerParent(1));
        var query = ModelQuery.builder(ROOT, row -> new NestedParent(row.get(parentId), List.of()))
                .primaryKey(PrimaryKey.of(parentId)).where(f -> f.lte(parentId, 2L)).orderBy(parentId.asc())
                .fetch(plan).build();
        withExecutor(executor -> assertThat(executor.list(query, Limit.unlimited())).containsExactly(
                new NestedParent(1L, List.of(new Parent(1L, List.of(new Row(1L, 10))))),
                new NestedParent(2L, List.of(new Parent(1L, List.of(new Row(1L, 10)))))));
        assertThat(SQL).as("the child plan runs once, over the one distinct child").hasSize(3);
        assertThat(SQL.get(2)).contains(" in (?)");
    }

    @Test
    void ac_fch_57_a_correlated_child_under_a_join_plan_replays_the_parent_join_filter_on_its_scoped_lift() {
        var chainRoot = TableField.root(ChainedRowEntity.class);
        var up = TableField.<ChainedRowEntity, ChainedRowEntity>join(chainRoot, "parent", JoinType.LEFT);
        var related = TableField.<ChainedRowEntity, ChainedRowEntity>join(chainRoot, "parent", JoinType.LEFT)
                .as("related");
        var nestedId = ColumnField.of(LiftedParent.class, chainRoot, "id", Long.class);
        var nestedRelatedId = ColumnField.of(LiftedParent.class, related, "id", Long.class);
        var chainId = ColumnField.of(Chain.class, chainRoot, "id", Long.class);
        // The parent query's path to the nested model's related row: the join plan's lift crosses it.
        var upRelatedId = ColumnField.of(Chain.class, related.withParent(up), "id", Long.class);
        var child = correlatedField(nestedId, CorrelatedChildStatementTest::childRows, true,
                (parent, rows) -> new LiftedParent(parent.id(), parent.relatedId(), rows));
        var nested = FetchPlan.of(SelectSet.of(nestedId, nestedRelatedId))
                .child(child, FetchPlan.of(SelectSet.of(ID, B)), (f, outer) -> {
                    var lifted = outer.column(nestedRelatedId);
                    return f.or(one -> one.compare(ID, Op.EQ, lifted), other -> other.isNull(lifted).eq(ID, 2L));
                }, ChildQuery::unbounded);
        var parent = ModelQuery.builder(chainRoot, row -> {
                    var scoped = row.scoped(up);
                    // AC-INS-28: the table has no model property and the association is named parent, not up.
                    assertThat(nested.select().selectedIn(scoped).loaded(child)).isTrue();
                    return new Chain(row.get(chainId), scoped.get(nestedId) == null ? null
                            : new LiftedParent(scoped.get(nestedId), scoped.get(nestedRelatedId), List.of()));
                })
                .primaryKey(PrimaryKey.of(chainId)).orderBy(chainId.asc())
                .fetch(FetchPlan.of(SelectSet.of(chainId)).join(upField(up), nested));
        var unfiltered = parent.build();
        var filtered = parent.joinFilter(related.withParent(up), f -> f.gt(upRelatedId, 1L)).build();
        withExecutor(ChainedRowEntity.class, executor -> {
            // The filter blanks row 3's grandparent, so its nested row 2 matches only through the isNull branch.
            var actual = executor.list(filtered, Limit.unlimited());
            assertThat(actual).containsExactly(new Chain(1L, null),
                    new Chain(2L, new LiftedParent(1L, null, List.of(new Row(2L, 20)))),
                    new Chain(3L, new LiftedParent(2L, null, List.of(new Row(2L, 20)))));
            assertThat(SQL).as("the page and one round over both nested rows").hasSize(2);
            assertThat(SQL.get(1)).containsPattern("from keyset_rows \\w+(?:,| cross join )chained_rows (\\w+) "
                    + "left join chained_rows (\\w+) on [^ ]+ and (?:\\2\\.id|\\1\\.parent_id)>\\? "
                    + "where .*\\1\\.id in \\(\\?,\\?\\)");
            SQL.clear();
            assertThat(reference(executor).list(filtered, Limit.unlimited())).isEqualTo(actual);
            assertThat(SQL.get(1)).containsPattern("exists\\(select 1 from chained_rows (\\w+) "
                    + "left join chained_rows (\\w+) on [^ ]+ and (?:\\2\\.id|\\1\\.parent_id)>\\? where ");
            var unfilteredRows = executor.list(unfiltered, Limit.unlimited());
            assertThat(unfilteredRows).containsExactly(new Chain(1L, null),
                    new Chain(2L, new LiftedParent(1L, null, List.of(new Row(2L, 20)))),
                    new Chain(3L, new LiftedParent(2L, 1L, List.of(new Row(1L, 10)))));
            assertThat(reference(executor).list(unfiltered, Limit.unlimited())).isEqualTo(unfilteredRows);
        });
    }

    @Test
    void ac_fch_57_a_correlated_grandchild_of_another_entity_reuses_one_child_executor_across_pages() {
        var taggedId = ColumnField.of(TaggedParent.class, TAGGED_ROOT, "id", Long.class);
        var child = correlatedField(taggedId, CorrelatedChildStatementTest::parents, true,
                (parent, rows) -> new TaggedParent(parent.id(), rows));
        // The grandchildren's parents are keyset rows, not this executor's tagged root.
        var grandchildren = correlatedRows(CorrelatedChildStatementTest::childRows,
                (f, outer) -> f.compare(ID, Op.EQ, outer.column(PARENT_ID)), ChildQuery::unbounded);
        var plan = FetchPlan.of(SelectSet.of(taggedId)).child(child, grandchildren,
                (f, outer) -> f.compare(PARENT_ID, Op.LTE, outer.column(taggedId)),
                q -> q.unbounded().orderBy(PARENT_ID.asc()));
        var query = ModelQuery.builder(TAGGED_ROOT, row -> new TaggedParent(row.get(taggedId), List.of()))
                .primaryKey(PrimaryKey.of(taggedId)).orderBy(taggedId.asc()).fetch(plan).build();
        ChildLoad<?, ?> grandchild = query.fetch().orElseThrow().childLoads().get(0).query().fetch().orElseThrow()
                .childLoads().get(0);
        withTaggedExecutor(executor -> {
            var first = (DefaultModelQueryExecutor<TaggedRowEntity>) executor;
            assertThat(executor.page(query, PageSpec.ofOffset(0, 1), CountMode.NO_COUNT).content()).containsExactly(
                    new TaggedParent(1L, List.of(new Parent(1L, List.of(new Row(1L, 10))))));
            var used = first.childExecutor(grandchild);
            assertThat(executor.page(query, PageSpec.ofOffset(1, 1), CountMode.NO_COUNT).content()).containsExactly(
                    new TaggedParent(2L, List.of(new Parent(1L, List.of(new Row(1L, 10))),
                            new Parent(2L, List.of(new Row(2L, 20))))));
            assertThat(SQL).as("each page, its child round and its grandchild round").hasSize(6);
            assertThat(used).as("rooted at the grandchildren's parents, built once").isNotSameAs(first)
                    .isSameAs(first.childExecutor(grandchild));
        });
    }

    @Test
    void ac_ins_17_a_correlated_child_run_prepares_the_round_a_page_of_those_parents_prepares_on_any_executor() {
        var plan = correlatedRows(CorrelatedChildStatementTest::childRows,
                (f, outer) -> f.compare(ID, Op.GTE, outer.column(PARENT_ID)), q -> q.unbounded().orderBy(ID.asc()));
        var query = parents().where(f -> f.lte(PARENT_ID, 2L)).orderBy(PARENT_ID.asc()).fetch(plan).build();
        withExecutor(executor -> assertThat(executor.list(query, Limit.unlimited())).hasSize(2));
        assertThat(SQL).hasSize(2);
        String pageChildStatement = SQL.get(1);
        SQL.clear();

        // The run's executor is rooted at another entity: the round is rooted at the load's parents all the same.
        ChildLoad<?, ?> load = query.fetch().orElseThrow().childLoads().get(0);
        withTaggedExecutor(executor -> ChildStatements.run(executor, load, List.of(1L, 2L)));
        assertThat(SQL).containsExactly(pageChildStatement);
        assertThat(pageChildStatement).contains("keyset_rows").doesNotContain("tagged").contains("in (?,?)");
    }

    private static JoinField<Chain, LiftedParent> upField(TableField<?, ?> up) {
        return new JoinField<>() {
            @Override
            public String name() {
                return "up";
            }

            @Override
            public Class<Chain> model() {
                return Chain.class;
            }

            @Override
            public TableField<?, ?> table() {
                return up;
            }

            @Override
            public Optional<LiftedParent> get(Chain parent) {
                return Optional.ofNullable(parent.up());
            }

            @Override
            public Chain with(Chain parent, LiftedParent nested) {
                return new Chain(parent.id(), nested);
            }
        };
    }

    private static <T> void bind(Query query, jakarta.persistence.Parameter<T> parameter, Object value) {
        query.setParameter(parameter, parameter.getParameterType().cast(value));
    }

    private static ModelQuery.Builder<KeysetRowEntity, Long, Row> childRows() {
        return ModelQuery.builder(ROOT, row -> new Row(row.get(ID), row.get(B))).primaryKey(PrimaryKey.of(ID));
    }

    private static ModelQuery.Builder<KeysetRowEntity, Long, Parent> parents() {
        return ModelQuery.builder(ROOT, row -> new Parent(row.get(PARENT_ID), List.of()))
                .primaryKey(PrimaryKey.of(PARENT_ID));
    }

    private static FetchPlan<Parent> correlatedRows(Supplier<ModelQuery.Builder<?, ?, Row>> child,
            BiFunction<Filters<Row>, Outer<Parent, Row>, Filters<Row>> correlation,
            UnaryOperator<ChildQuery<Row>> options) {
        return FetchPlan.of(SelectSet.of(PARENT_ID))
                .child(correlatedField(PARENT_ID, child), FetchPlan.of(SelectSet.of(ID, B)), correlation, options);
    }

    private static CorrelatedChildField<Parent, Row> correlatedField(ColumnField<Parent, ?, ?> key,
            Supplier<ModelQuery.Builder<?, ?, Row>> builder) {
        return correlatedField(key, builder, true, (parent, rows) -> new Parent(parent.id(), List.copyOf(rows)));
    }

    private static <M, C> CorrelatedChildField<M, C> correlatedField(ColumnField<M, ?, ?> key,
            Supplier<ModelQuery.Builder<?, ?, C>> builder, boolean toMany, BiFunction<M, List<C>, M> merge) {
        return new CorrelatedChildField<>() {
            @Override
            public String name() {
                return "rows";
            }

            @Override
            public ColumnField<M, ?, ?> key() {
                return key;
            }

            @Override
            public boolean isToMany() {
                return toMany;
            }

            @Override
            public ModelQuery.Builder<?, ?, C> query() {
                return builder.get();
            }

            @Override
            public M with(M parent, List<C> rows) {
                return merge.apply(parent, rows);
            }
        };
    }

    /** The tagged rows whose id is the parent's, as a keyed child. */
    private static ChildField<Parent, Row> keyedField(Supplier<ModelQuery.Builder<?, ?, Row>> builder) {
        return new ChildField<>() {
            @Override
            public String name() {
                return "rows";
            }

            @Override
            public ColumnField<Parent, ?, ?> key() {
                return PARENT_ID;
            }

            @Override
            public Optional<ColumnField<Row, ?, ?>> foreignKey() {
                return Optional.of(TAGGED_ID);
            }

            @Override
            public Optional<TableField<?, ?>> through() {
                return Optional.empty();
            }

            @Override
            public boolean isToMany() {
                return true;
            }

            @Override
            public ModelQuery.Builder<?, ?, Row> query() {
                return builder.get();
            }

            @Override
            public Parent with(Parent parent, List<Row> rows) {
                return new Parent(parent.id(), List.copyOf(rows));
            }
        };
    }

    /** {@code executor} with {@code correlatedChildRounds} off: each parent through the reference (R-FCH-25). */
    private static <E> ModelQueryExecutor<E> reference(ModelQueryExecutor<E> executor) {
        return ((DefaultModelQueryExecutor<E>) executor).withSwitches(
                new EngineSwitches(true, true, true, true, true, true, false, true), UnaryOperator.identity());
    }

    private static ModelQueryConfig bindLimit(int limit) {
        return ModelQueryConfig.defaults().vendorProfiles(List.of(new VendorProfile() {
            @Override
            public DatabaseVendor vendor() {
                return DatabaseVendor.OTHER;
            }

            @Override
            public int maxInListSize() {
                return 100;
            }

            @Override
            public int maxBindParameters() {
                return limit;
            }

            @Override
            public void applyTimeout(Query query, Duration timeout) {}

            @Override
            public NullOrdering defaultAscendingNullOrdering() {
                return NullOrdering.NULLS_FIRST;
            }
        }));
    }

    private static void withTaggedExecutor(Consumer<ModelQueryExecutor<TaggedRowEntity>> work) {
        withTaggedExecutor(ModelQueryConfig.defaults(), work);
    }

    private static void withTaggedExecutor(ModelQueryConfig config,
            Consumer<ModelQueryExecutor<TaggedRowEntity>> work) {
        try (EntityManager em = sessions.createEntityManager()) {
            work.accept(ModelQueryExecutor.create(em, TaggedRowEntity.class, config));
        }
    }

    private static void withExecutor(Consumer<ModelQueryExecutor<KeysetRowEntity>> work) {
        withExecutor(ModelQueryConfig.defaults(), work);
    }

    private static <E> void withExecutor(Class<E> root, Consumer<ModelQueryExecutor<E>> work) {
        try (EntityManager em = sessions.createEntityManager()) {
            work.accept(ModelQueryExecutor.create(em, root, ModelQueryConfig.defaults()));
        }
    }

    private static void withExecutor(ModelQueryConfig config, Consumer<ModelQueryExecutor<KeysetRowEntity>> work) {
        try (EntityManager em = sessions.createEntityManager()) {
            work.accept(ModelQueryExecutor.create(em, KeysetRowEntity.class, config));
        }
    }
}
