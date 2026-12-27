package com.rey.modelquery.tck.src;

import static com.rey.modelquery.tck.src.AgreeEntities.STOP;
import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.MysqlStreamingMode;
import com.rey.modelquery.jpa.vendor.VendorResolver;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.src.AgreeEntities.Link;
import com.rey.modelquery.tck.src.AgreeEntities.Stop;
import com.rey.modelquery.tck.src.AgreeEntities.Visit;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.assertj.core.api.SoftAssertions;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** A custom predicate in an exists reads the enclosing row's conditioned join (R-FLT-11, AC-FLT-52). */
class CustomPredicateJoinConditionTest {

    private static final TableField<Stop, Stop> NEXT =
            AgreeEntities.opened(TableField.join(STOP.table(), "next", INNER), true);
    private static final ColumnField<Object, Stop, Integer> CODE = code(NEXT);
    private static final String VISIT = "exists (select 1 from agree_visits v, agree_stops n"
            + " where v.stop_id = s.id and v.quantity >= 5 and n.id = s.next_id and n.opened = true"
            + " and n.code is not null)";

    private static ColumnField<Object, Stop, Integer> code(TableField<?, Stop> table) {
        return ColumnField.of(Object.class, table, "code", Integer.class);
    }

    private static UnaryOperator<Filters<Object>> visited(ColumnField<Object, Stop, Integer> code) {
        return i -> i.gte(STOP.quantity(), 5).add((ctx, cb) -> cb.isNotNull(code.path(ctx)));
    }

    @TckTest
    void ac_flt_52_a_visit_only_counts_if_the_next_stop_is_open(TckDatabase db) throws SQLException {
        try (var factory = AgreeEntities.stops(db)) {
            var inner = visited(CODE);
            check(db, factory, f -> f.exists(STOP.many(), inner), VISIT);
            check(db, factory, f -> f.notExists(STOP.many(), inner), "not " + VISIT);
            // Guard: the root filter already rules out closed stops.
            check(db, factory, f -> f.eq(CODE, 1).exists(STOP.many(), inner),
                    "exists (select 1 from agree_stops r where r.id = s.next_id and r.opened = true and r.code = 1)"
                            + " and " + VISIT);
            check(db, factory, f -> f.or(a -> a.eq(STOP.id(), 1L), b -> b.exists(STOP.many(), inner)),
                    "s.id = 1 or " + VISIT);
            check(db, factory, f -> f.exists(SubSelect.of(STOP.id()), (s, outer) ->
                            s.compare(STOP.id(), Op.EQ, outer.column(STOP.id())).exists(STOP.many(), inner)),
                    "exists (select 1 from agree_stops r where r.id = s.id and " + VISIT.replace("s.", "r.") + ")");
        }
    }

    @TckTest
    void ac_flt_52_two_inner_steps_require_both_conditions(TckDatabase db) throws SQLException {
        checkSecondStep(db, INNER);
    }

    @TckTest
    void ac_flt_52_a_left_second_step_still_requires_the_first_condition(TckDatabase db) throws SQLException {
        checkSecondStep(db, LEFT);
    }

    private static void checkSecondStep(TckDatabase db, JoinType type) throws SQLException {
        try (var factory = AgreeEntities.stops(db)) {
            var after = TableField.<Stop, Stop>join(NEXT, "next", type).as("second")
                    .on((target, cb) -> cb.notEqual(target.get("code"), 2));
            var code = code(after);
            String join = type == INNER ? " join " : " left join ";
            String from = "exists (select 1 from agree_visits v cross join agree_stops n" + join
                    + "agree_stops a on a.id = n.next_id and a.code <> 2 where v.stop_id = s.id"
                    + " and v.quantity >= 5 and n.id = s.next_id and n.opened = true and a.code ";
            if (type == LEFT) {
                // Guard: the second condition leaves stop 2 with a null target.
                check(db, factory, f -> f.exists(STOP.many(), i -> i.gte(STOP.quantity(), 5)
                        .add((ctx, cb) -> cb.isNull(code.path(ctx)))), from + "is null)");
            }
            // Stop 7 has a second target but fails the first condition.
            check(db, factory, f -> f.exists(STOP.many(), visited(code)), from + "is not null)");
        }
    }

    @TckTest
    void ac_flt_52_the_embeddable_and_its_target_both_have_conditions(TckDatabase db) throws SQLException {
        try (var factory = AgreeEntities.stops(db)) {
            var link = TableField.<Stop, Link>join(STOP.table(), "link", INNER).as("marked")
                    .on((target, cb) -> cb.equal(target.get("mark"), 1));
            var near = AgreeEntities.opened(TableField.<Link, Stop>join(link, "near", INNER), true);
            check(db, factory, f -> f.exists(STOP.many(), visited(code(near))),
                    "s.link_mark = 1 and " + VISIT.replace("next_id", "near_id"));
        }
    }

    @TckTest
    void ac_flt_52_a_nested_exists_reads_the_enclosing_visit(TckDatabase db) throws SQLException {
        try (var factory = AgreeEntities.stops(db)) {
            TableField<Stop, Visit> visits = TableField.join(STOP.table(), "visits", INNER);
            var stop = TableField.<Visit, Stop>join(visits, "stop", INNER).as("other")
                    .on((target, cb) -> cb.notEqual(target.get("id"), 7L));
            var code = code(stop);
            check(db, factory, f -> f.exists(visits, i -> i.gte(STOP.quantity(), 5)
                            .exists(visits, j -> j.add((ctx, cb) -> cb.isNotNull(code.path(ctx))))),
                    "exists (select 1 from agree_visits v where v.stop_id = s.id and v.quantity >= 5"
                            + " and exists (select 1 from agree_stops n where n.id = v.stop_id and n.id <> 7"
                            + " and n.code is not null))");
        }
    }

    @TckTest
    void ac_flt_52_a_custom_predicate_under_or_or_not_keeps_its_left_join(TckDatabase db) throws SQLException {
        try (var factory = AgreeEntities.stops(db)) {
            String from = "exists (select 1 from agree_visits v join agree_stops r on r.id = v.stop_id"
                    + " left join agree_stops n on n.id = r.next_id and n.opened = true where v.stop_id = s.id and ";
            // Guards: both or and not already preserve the LEFT join off this root.
            check(db, factory, f -> f.exists(STOP.many(), i -> i.or(a -> a.eq(STOP.quantity(), 5),
                            b -> b.add((ctx, cb) -> cb.isNotNull(CODE.path(ctx))))),
                    from + "(v.quantity = 5 or n.code is not null))");
            check(db, factory, f -> f.exists(STOP.many(), i -> i.not(a ->
                            a.add((ctx, cb) -> cb.isNotNull(CODE.path(ctx))))), from + "n.code is null)");
        }
    }

    private static void check(TckDatabase db, SessionFactory factory, UnaryOperator<Filters<Object>> where,
            String condition) throws SQLException {
        var expected = SourceJoinExecutionTest.rows(db, "select s.id from agree_stops s where " + condition
                + " order by s.id");
        assertThat(expected).as(condition).isNotEmpty();
        var sql = new ArrayList<String>();
        StatementInspector inspector = statement -> {
            sql.add(statement);
            return statement;
        };
        try (var em = factory.withOptions().statementInspector(inspector).openSession()) {
            var executor = ModelQueryExecutor.create(em, Stop.class, ModelQueryConfig.defaults());
            var actual = executor.list(query(where).build(), Limit.unlimited());
            assertThat(actual).as("SQL: %s", sql).isEqualTo(expected);
            var soft = new SoftAssertions();
            Reads.assertPaged(executor, soft, () -> query(where), expected, AgreeEntities.IDS, 2, true, condition);
            soft.assertAll();
        }
    }

    private static ModelQuery.Builder<Stop, Long, Object> query(UnaryOperator<Filters<Object>> where) {
        return ModelQuery.builder(STOP.table(), row -> (Object) row.get(STOP.id()).toString())
                .select(SelectSet.of(STOP.id())).primaryKey(PrimaryKey.of(STOP.id()))
                .where(where).orderBy(STOP.id().asc());
    }

    @TckTest
    void ac_flt_52_update_and_delete_only_the_visits_of_matching_stops(TckDatabase db) throws SQLException {
        var visits = TableField.root(Visit.class);
        var stop = TableField.<Visit, Stop>join(visits, "stop", INNER);
        var stopId = ColumnField.of(Object.class, stop, "id", Long.class);
        write(db, visits, f -> f.exists(SubSelect.of(STOP.id()), (s, outer) ->
                s.compare(STOP.id(), Op.EQ, outer.column(stopId)).exists(STOP.many(), visited(CODE))), VISIT);
    }

    @TckTest
    void ac_flt_60_update_and_delete_with_a_custom_path_exists(TckDatabase db) throws SQLException {
        var visits = TableField.root(Visit.class);
        var stop = TableField.<Visit, Stop>join(visits, "stop", INNER);
        write(db, visits, f -> f.exists(stop, i -> i.add((ctx, cb) ->
                cb.equal(stop.resolve(ctx).get("id"), 1L))), "s.id = 1");
        var items = TableField.<Stop, Visit>join(stop, "visits", INNER);
        write(db, visits, f -> f.exists(stop, i -> i.exists(items, k -> k.add((ctx, cb) ->
                cb.gt(items.resolve(ctx).get("quantity"), 5)))),
                "exists (select 1 from agree_visits v where v.stop_id = s.id and v.quantity > 5)");
    }

    private static void write(TckDatabase db, TableField<Visit, Visit> visits, UnaryOperator<Filters<Object>> where,
            String condition) throws SQLException {
        var id = ColumnField.of(Object.class, visits, "id", Long.class);
        var quantity = ColumnField.of(Object.class, visits, "quantity", Integer.class);
        var update = ModelUpdate.builder(visits).primaryKey(PrimaryKey.of(id)).set(quantity, 77).where(where).build();
        var delete = ModelDelete.builder(visits).primaryKey(PrimaryKey.of(id)).where(where).build();
        try (var factory = AgreeEntities.stops(db)) {
            var expected = SourceJoinExecutionTest.rows(db, "select t.id from agree_visits t join agree_stops s"
                    + " on s.id = t.stop_id where " + condition + " order by t.id");
            var kept = SourceJoinExecutionTest.rows(db, "select id from agree_visits order by id");
            assertThat(expected).isNotEmpty().doesNotContain("3");
            kept.removeAll(expected);
            boolean direct = VendorResolver.resolve(factory, Optional.empty(), MysqlStreamingMode.ROW_BY_ROW)
                    .profile().targetTableInSubquery();
            var sql = new ArrayList<String>();
            StatementInspector inspector = statement -> {
                sql.add(statement);
                return statement;
            };
            try (var em = factory.withOptions().statementInspector(inspector).openSession()) {
                var tx = em.beginTransaction();
                var x = ModelQueryExecutor.create(em, Visit.class, ModelQueryConfig.defaults());
                assertThat(x.update(update)).isEqualTo(expected.size());
                assertThat(sql.get(0).startsWith("select")).isEqualTo(!direct);
                assertThat(em.createQuery("select id from AgreeVisit where quantity = 77 order by id", Long.class)
                        .getResultList()).extracting(String::valueOf).containsExactlyElementsOf(expected);
                sql.clear();
                assertThat(x.delete(delete)).isEqualTo(expected.size());
                assertThat(sql.get(0).startsWith("select")).isEqualTo(!direct);
                assertThat(em.createQuery("select id from AgreeVisit order by id", Long.class)
                        .getResultList()).extracting(String::valueOf).containsExactlyElementsOf(kept);
                tx.commit();
            }
        }
    }
}
