package com.rey.modelquery.tck.src;

import static com.rey.modelquery.tck.src.AgreeEntities.POSTS;
import static com.rey.modelquery.tck.src.AgreeEntities.ROOT;
import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ChildField;
import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Correlated;
import com.rey.modelquery.core.CorrelatedChildField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.src.AgreeEntities.Depot;
import com.rey.modelquery.tck.src.AgreeEntities.Post;
import com.rey.modelquery.tck.src.AgreeEntities.Stop;
import com.rey.modelquery.tck.src.AgreeEntities.Visit;
import jakarta.persistence.InheritanceType;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.hibernate.Session;
import org.hibernate.query.criteria.JpaRoot;
import org.hibernate.query.sqm.tree.SqmJoinType;
import org.junit.jupiter.api.Test;

/** The same definition must fail before the first statement of every read (D-431). */
class RightJoinRefusalTest {
    private static final ColumnField<Object, Stop, Long> ID = AgreeEntities.STOP.id();
    private static final ColumnField<Object, Stop, Integer> CODE = ColumnField.of(Object.class, ROOT,
            "code", Integer.class);
    private static final TableField<Stop, Visit> VISITS = TableField.join(ROOT, "visits", LEFT);
    private static final ColumnField<Object, Visit, Long> VISIT_ID = ColumnField.of(Object.class, VISITS,
            "id", Long.class);
    private static final ColumnField<Object, Visit, Integer> QUANTITY = ColumnField.of(Object.class, VISITS,
            "quantity", Integer.class);
    private static final ColumnField<Object, Stop, Integer> NEXT = next(ROOT);
    private static final ColumnField<Object, Stop, Integer> SECOND = next(TableField.join(ROOT, "next", INNER));
    private static final ColumnField<Integer, Stop, Integer> MATCH = ColumnField.of(Integer.class, ROOT,
            "code", Integer.class);
    private static final TableField<Post, Depot> DEPOT = TableField.<Post, Post>join(POSTS, "next", RIGHT)
            .treat(Depot.class);
    private static final ColumnField<Object, Depot, Integer> GRADE = ColumnField.of(Object.class, DEPOT,
            "grade", Integer.class);
    private static final String FROM = " from agree_stops s right join agree_stops n on n.id=s.next_id ";
    private static final String ANY = "exists (select 1 from agree_visits v where v.stop_id=s.id)";
    private static final String LARGE = "exists (select 1 from agree_visits v where v.stop_id=s.id and v.quantity>=5)";
    private static final String FIX = ". Declare 'next' LEFT, which can change the rows. To keep rows without a "
            + "matching Stop, start the query from the other entity.";
    private static final String COLLECTION = "the collection filter could drop matching rows that have no Stop. "
            + "For a positive collection test, try exists(visits, ...) in place of the column test unless a subquery "
            + "also reads this step from the outer row";
    private static final String DUPLICATE = "MQ1326: Stop.next.next declared RIGHT: a second read of this step "
            + "could see a missing value in rows without a matching Stop, changing counts and which rows match" + FIX;
    private static final String SUBTYPE = "MQ4016: Object: the preflight refuses the list (CONTENT statement): "
            + "Post.next declared RIGHT and treated as Depot could include rows of other subtypes. Declare 'next' "
            + "LEFT, which can change the rows. To keep unmatched rows, start the query from the other entity.";

    private static ColumnField<Object, Stop, Integer> next(TableField<?, Stop> parent) {
        TableField<Stop, Stop> step = TableField.join(parent, "next", RIGHT);
        return ColumnField.of(Object.class, step, "code", Integer.class)
                .named("target");
    }

    private static ModelQuery.Builder<Stop, Long, Object> stops(SelectField<Object, ?> value,
            UnaryOperator<Filters<Object>> where) {
        return ModelQuery.<Stop, Object>builder(ROOT, row -> Arrays.asList(row.get(ID), row.get(value)).toString())
                .select(SelectSet.of(ID, value)).primaryKey(PrimaryKey.of(ID)).where(where);
    }

    private static ModelQuery.Builder<Post, Long, Object> posts() {
        var id = AgreeEntities.POST.id();
        return ModelQuery.<Post, Object>builder(POSTS, row -> Arrays.asList(row.get(id), row.get(GRADE)).toString())
                .select(SelectSet.of(id, GRADE)).primaryKey(PrimaryKey.of(id));
    }

    private static Filters<Object> branch(Filters<Object> f) {
        return f.or(a -> a.eq(SECOND, 2), b -> b.eq(CODE, 1));
    }

    private static Filters<Object> duplicate(Filters<Object> f) {
        return branch(f).exists(SubSelect.of(MATCH), (i, outer) -> i.compare(MATCH, Op.EQ, outer.column(SECOND)));
    }

    static void refused(Session session, MqCode code, Runnable read) {
        var statistics = session.getSessionFactory().getStatistics();
        statistics.setStatisticsEnabled(true);
        long before = statistics.getPrepareStatementCount();
        assertThatThrownBy(read::run).isInstanceOfSatisfying(ModelQueryException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(before);
    }

    private static <E> void reads(Session session, ModelQueryExecutor<E> executor,
            Supplier<ModelQuery.Builder<E, Long, Object>> builder, MqCode code, String message) {
        Reads.refusable(executor, builder, AgreeEntities.IDS, 3).forEach((name, call) ->
                refused(session, code, call::get));
        assertThatThrownBy(() -> executor.list(builder.get().build(), Limit.unlimited())).hasMessage(message);
    }

    @Test
    void ac_err_03_a_second_read_and_a_collection_filter_name_the_step_and_the_rows() {
        try (var factory = AgreeEntities.stops(TckDatabases.get(TckTarget.h2())); var session = factory.openSession()) {
            var executor = ModelQueryExecutor.create(session, Stop.class, ModelQueryConfig.defaults());
            var count = Correlated.count(Object.class, SubSelect.of(MATCH),
                    (i, outer) -> i.compare(MATCH, Op.EQ, outer.column(SECOND)));
            reads(session, executor, () -> stops(count, RightJoinRefusalTest::branch).orderBy(ID.asc()),
                    MqCode.MQ1326, DUPLICATE);
            reads(session, executor, () -> stops(NEXT, f -> f.isNull(QUANTITY)).orderBy(ID.asc()),
                    MqCode.MQ1326, "MQ1326: Stop.next declared RIGHT: " + COLLECTION + FIX);
        }
    }

    @Test
    void ac_col_79_a_right_treat_needs_the_subtype_even_when_counting() {
        for (var strategy : List.of(InheritanceType.JOINED, InheritanceType.SINGLE_TABLE)) {
            try (var factory = AgreeEntities.posts(TckDatabases.get(TckTarget.h2()), strategy);
                    var session = factory.openSession()) {
                var executor = ModelQueryExecutor.create(session, Post.class, ModelQueryConfig.defaults());
                var id = AgreeEntities.POST.id();
                boolean joined = strategy == InheritanceType.JOINED;
                String target = joined ? "AgreeDepot" : "(select * from agree_posts where dtype='AgreeDepot')";
                String sql = "select p.id,d.grade from agree_posts p right join " + target + " d on p.next_id=d.id";
                if (joined) {
                    reads(session, executor, () -> posts().orderBy(id.asc()), MqCode.MQ4016, SUBTYPE);
                    refused(session, MqCode.MQ4016, () -> executor.list(posts().groupBy(id, GRADE).build(),
                            Limit.unlimited()));
                    var code = ColumnField.of(Object.class, POSTS, "code", Integer.class);
                    var nested = ModelQuery.<Post, Object>builder(POSTS, row -> row.get(id))
                            .select(SelectSet.of(id)).primaryKey(PrimaryKey.of(id))
                            .where(f -> f.in(code, SubSelect.of(GRADE))).build();
                    refused(session, MqCode.MQ4016, () -> executor.list(nested, Limit.unlimited()));
                    var columns = InsertColumns.<Object, Post>of(POSTS).add(code, ignored -> 1);
                    refused(session, MqCode.MQ4016, () -> executor.insert(ModelInsert.select(columns, POSTS)
                            .map(code, GRADE).all().build()));
                } else {
                    matches(session, executor, posts().build(), sql);
                }
                matches(session, executor, posts().where(f -> f.gt(GRADE, 0)).build(), sql + " where d.grade>0");
                var onward = TableField.<Depot, Post>join(DEPOT, "onward", INNER);
                var value = ColumnField.of(Object.class, onward, "code", Integer.class);
                matches(session, executor, posts().where(f -> f.gt(value, 0)).build(),
                        sql + " join agree_posts a on a.id=d.onward_id where a.code>0");
            }
        }
    }

    @Test
    void ac_flt_63_grouping_and_nested_reads_check_the_joins_they_make() {
        try (var factory = AgreeEntities.stops(TckDatabases.get(TckTarget.h2())); var session = factory.openSession()) {
            var x = ModelQueryExecutor.create(session, Stop.class, ModelQueryConfig.defaults());
            refused(session, MqCode.MQ1326, () -> x.list(stops(CODE, RightJoinRefusalTest::duplicate)
                    .groupBy(ID, CODE).build(), Limit.unlimited()));
            refused(session, MqCode.MQ1326, () -> x.list(stops(CODE, f -> f.isNull(QUANTITY))
                    .groupBy(ID, CODE, NEXT).build(), Limit.unlimited()));
            refused(session, MqCode.MQ1326, () -> x.list(stops(CODE, f -> f.isNull(QUANTITY))
                    .groupBy(ID, CODE).having(h -> h.gt(Agg.count(NEXT), 0L)).build(), Limit.unlimited()));
            refused(session, MqCode.MQ1326, () -> x.list(stops(CODE, f -> f.in(CODE,
                    SubSelect.of(CODE).where(RightJoinRefusalTest::duplicate))).build(), Limit.unlimited()));
            var columns = InsertColumns.<Object, Stop>of(ROOT).add(CODE, ignored -> 1);
            var transaction = session.beginTransaction();
            refused(session, MqCode.MQ1326, () -> x.insert(ModelInsert.select(
                    columns.add(ID, ignored -> 1L), ROOT).map(ID, ID).map(CODE, CODE)
                    .where(RightJoinRefusalTest::duplicate).build()));
            transaction.rollback();
            // Neither direct clause looks up the outer row by key (R-EXE-16).
            String from = FROM + "left join agree_visits v on v.stop_id=s.id where v.quantity is null";
            var sub = SubSelect.of(NEXT).where(f -> f.isNull(QUANTITY));
            matches(session, x, stops(CODE, f -> f.in(CODE, sub)).build(),
                    "select id,code from agree_stops where code in (select n.code" + from + ")");
            var source = ModelInsert.select(columns, ROOT).map(CODE, NEXT).where(f -> f.isNull(QUANTITY)).build();
            var built = source.buildSelect(session.getCriteriaBuilder(), RenderOptions.portable(),
                    session.getMetamodel());
            assertThat(session.createQuery(built.query()).getResultList().stream().map(row -> row.get(0)).toList())
                    .containsExactlyInAnyOrderElementsOf(session.createNativeQuery("select n.code" + from,
                            Integer.class).getResultList());
        }
    }

    private static <E> void matches(Session session, ModelQueryExecutor<E> x, ModelQuery<E, Long, Object> query,
            String sql) {
        var expected = session.createNativeQuery(sql, Object[].class).getResultList().stream()
                .map(Arrays::toString).toList();
        assertThat(x.list(query, Limit.unlimited())).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void ac_flt_63_typed_tests_and_explicit_collection_filters_keep_the_sql_rows() {
        try (var factory = AgreeEntities.stops(TckDatabases.get(TckTarget.h2())); var session = factory.openSession()) {
            var x = ModelQueryExecutor.create(session, Stop.class, ModelQueryConfig.defaults());
            String rows = "select s.id,n.code" + FROM + "where ";
            matches(session, x, stops(NEXT, f -> f.gte(QUANTITY, 5)).build(), rows + LARGE);
            UnaryOperator<Filters<Object>> either = f -> f.or(a -> a.eq(NEXT, 2), b -> b.gte(QUANTITY, 5));
            String choice = "(n.code=2 or " + LARGE + ")";
            matches(session, x, stops(NEXT, f -> either.apply(f).isNotNull(ID)).build(),
                    rows + choice + " and s.id is not null");
            matches(session, x, stops(NEXT, f -> either.apply(f).gte(CODE, 1)).build(),
                    rows + choice + " and s.code>=1");
            matches(session, x, stops(NEXT, f -> f.or(a -> a.eq(NEXT, 2),
                    b -> b.exists(VISITS, i -> i.gte(QUANTITY, 5)))).build(), rows + choice);
            matches(session, x, stops(NEXT, f -> f.isNull(QUANTITY).exists(VISITS)).build(),
                    rows + ANY
                            + " and exists (select 1 from agree_visits v where v.stop_id=s.id and v.quantity is null)");
            matches(session, x, stops(NEXT, f -> f.or(a -> a.not(i -> i.exists(VISITS)),
                    b -> b.exists(VISITS, i -> i.isNull(QUANTITY)))).build(),
                    rows + "not " + ANY + " or exists (select 1 from agree_visits v where v.stop_id=s.id"
                            + " and v.quantity is null)");
            matches(session, x, stops(NEXT, f -> f.not(i -> i.exists(VISITS))).build(), rows + "not " + ANY);
            refused(session, MqCode.MQ1326, () -> x.list(stops(NEXT, f -> f.isNull(QUANTITY)
                    .notExists(VISITS, i -> i.isNotNull(VISIT_ID))).build(), Limit.unlimited()));
            refused(session, MqCode.MQ1326, () -> x.list(stops(NEXT, f -> f.isNull(QUANTITY)
                    .add((ctx, cb) -> cb.isNotNull(ID.path(ctx)))).build(), Limit.unlimited()));
            refused(session, MqCode.MQ1304, () -> x.list(stops(CODE, f -> duplicate(f).exists(ROOT)).build(),
                    Limit.unlimited()));
        }
    }

    private static UnaryOperator<Filters<Object>> hidden(SqmJoinType type) {
        return f -> f.isNull(QUANTITY).add((ctx, cb) -> {
            var root = (JpaRoot<?>) ctx.ownRoot(ROOT);
            var target = root.join(Stop.class, type);
            target.on(cb.equal(root.get("nextId"), target.get("id")));
            return cb.gt(target.get("code"), 0);
        });
    }

    private static class Related implements CorrelatedChildField<Object, Object> {
        @Override
        public String name() {
            return "related";
        }

        @Override
        public ColumnField<Object, ?, ?> key() {
            return ID;
        }

        @Override
        public boolean isToMany() {
            return true;
        }

        @Override
        public ModelQuery.Builder<Stop, Long, Object> query() {
            return ModelQuery.<Stop, Object>builder(ROOT, row -> row.get(ID))
                    .select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID));
        }

        @Override
        public Object with(Object parent, List<Object> children) {
            return List.of(parent, children);
        }
    }

    private static final class Previous extends Related implements ChildField<Object, Object> {
        @Override
        public Optional<ColumnField<Object, ?, ?>> foreignKey() {
            return Optional.of(ColumnField.of(Object.class, ROOT, "nextId", Long.class));
        }

        @Override
        public Optional<TableField<?, ?>> through() {
            return Optional.empty();
        }
    }

    private static void beforeParent(FetchPlan<Object> plan, boolean empty) {
        try (var factory = AgreeEntities.stops(TckDatabases.get(TckTarget.h2())); var session = factory.openSession()) {
            var x = ModelQueryExecutor.create(session, Stop.class, ModelQueryConfig.defaults());
            var parent = new Related().query().fetch(plan).where(f -> f.eq(ID, empty ? -1L : 1L)).build();
            refused(session, MqCode.MQ1326, () -> x.list(parent, Limit.unlimited()));
        }
    }

    @Test
    void ac_flt_63_a_hidden_join_in_a_child_is_checked_before_matching_parents() {
        beforeParent(previous(false), false);
    }

    @Test
    void ac_flt_63_a_hidden_join_in_a_child_is_checked_even_without_parents() {
        beforeParent(previous(false), true);
    }

    @Test
    void ac_flt_63_first_per_parent_checks_the_child_before_the_parent() {
        beforeParent(previous(true), false);
    }

    private static FetchPlan<Object> previous(boolean first) {
        var ids = FetchPlan.of(SelectSet.of(ID));
        return ids.child(new Previous(), ids, child -> {
            var ordered = child.where(hidden(SqmJoinType.RIGHT)).orderBy(ID.asc());
            return first ? ordered.firstPerParent(2) : ordered.unbounded();
        });
    }

    @Test
    void ac_flt_63_the_correlation_can_match_a_target_without_a_child_root() {
        var ids = FetchPlan.of(SelectSet.of(ID));
        var plan = ids.child(new Related(), ids, (f, parent) -> f.compare(NEXT, Op.EQ, parent.column(CODE)),
                child -> child.where(f -> f.isNull(QUANTITY)).unbounded());
        beforeParent(plan, false);
    }

    @Test
    void ac_flt_63_provider_joins_in_a_collection_filter_are_checked_on_the_second_root() {
        try (var factory = AgreeEntities.stops(TckDatabases.get(TckTarget.h2())); var session = factory.openSession()) {
            var x = ModelQueryExecutor.create(session, Stop.class, ModelQueryConfig.defaults());
            for (var type : List.of(SqmJoinType.INNER, SqmJoinType.LEFT, SqmJoinType.RIGHT, SqmJoinType.FULL)) {
                var filter = hidden(type);
                if (type == SqmJoinType.RIGHT || type == SqmJoinType.FULL) {
                    reads(session, x, () -> stops(CODE, filter).orderBy(ID.asc()), MqCode.MQ1326,
                            "MQ1326: Stop custom RIGHT or FULL join: " + COLLECTION
                                    + ". Otherwise declare the custom join LEFT, which can change the rows."
                                    + " To keep rows without a matching Stop, start the query from the other entity.");
                } else {
                    matches(session, x, stops(CODE, filter).build(),
                            "select s.id,s.code" + FROM.replace("right", type.name())
                            + "where n.code>0 and not " + ANY);
                }
            }
        }
    }

    @Test
    void ac_flt_63_bulk_writes_touch_only_real_roots() {
        try (var factory = AgreeEntities.stops(TckDatabases.get(TckTarget.h2())); var s = factory.openSession()) {
            var x = ModelQueryExecutor.create(s, Stop.class, ModelQueryConfig.defaults());
            UnaryOperator<Filters<Object>> filter = f -> f.isNull(QUANTITY).gt(NEXT, 0)
                    .or(a -> a.eq(ID, 13L), b -> b.isNull(ID));
            var expected = s.createNativeQuery("select count(s.id)" + FROM + "where n.code>0 and not " + ANY
                    + " and (s.id=13 or s.id is null)", Long.class).getSingleResult();
            assertThat(expected).isOne();
            for (boolean chunked : List.of(false, true)) {
                s.beginTransaction();
                try {
                    var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(CODE, 77).where(filter);
                    var delete = ModelDelete.builder(ROOT).primaryKey(PrimaryKey.of(ID)).where(filter);
                    assertThat(x.update((chunked ? update.chunked(ChunkOptions.size(2)) : update).build()))
                            .isEqualTo(expected);
                    assertThat(x.delete((chunked ? delete.chunked(ChunkOptions.size(2)) : delete).build()))
                            .isEqualTo(expected);
                } finally {
                    s.getTransaction().rollback();
                }
            }
        }
    }
}
