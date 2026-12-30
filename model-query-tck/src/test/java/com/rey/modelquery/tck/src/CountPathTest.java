package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.JoinType;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.query.criteria.JpaRoot;
import org.hibernate.query.sqm.tree.SqmJoinType;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class CountPathTest {
    @Entity(name = "CountDept")
    @Table(name = "mq_count_dept")
    static class Dept {
        @Id
        Long id;
        String label;
        @ManyToOne
        Dept boss;
        @OneToMany(mappedBy = "dept")
        List<Staff> staff;

        Dept() {}

        Dept(long id, Dept boss) {
            this.id = id;
            this.label = "d" + id;
            this.boss = boss;
        }
    }

    @Entity(name = "CountStaff")
    @Table(name = "mq_count_staff")
    static class Staff {
        @Id
        Long id;
        @ManyToOne
        Dept dept;
        @ManyToOne
        Dept alternate;

        Staff() {}

        Staff(long id, Dept dept, Dept alternate) {
            this.id = id;
            this.dept = dept;
            this.alternate = alternate;
        }
    }

    record View(String label) {}

    private static final TableField<Staff, Staff> ROOT = TableField.root(Staff.class);
    private static final TableField<Staff, Dept> DEPT = TableField.join(ROOT, "dept", JoinType.LEFT);
    private static final TableField<Staff, Dept> SECOND = TableField.join(ROOT, "alternate", JoinType.RIGHT);
    private static final TableField<Dept, Dept> BOSS = TableField.join(DEPT, "boss", JoinType.INNER);
    private static final OrderedColumnField<View, Staff, Long> ID = ColumnField.of(View.class, ROOT, "id", Long.class);

    private static OrderedColumnField<View, Dept, String> label(TableField<?, Dept> table) {
        return ColumnField.of(View.class, table, "label", String.class);
    }

    static Stream<TckTarget> targets() {
        return KeyJoinFixture.targets();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_96_a_custom_predicate_sees_the_selected_left_join_in_every_count(TckTarget target) throws SQLException {
        var sql = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), statement -> {
                    sql.add(statement);
                    return statement;
                }, Dept.class, Staff.class)) {
            factory.inTransaction(session -> {
                var one = new Dept(1, null);
                session.persist(one);
                List.of(new Staff(1, one, null), new Staff(2, one, null),
                        new Staff(3, one, one), new Staff(4, one, null)).forEach(session::persist);
            });
            factory.inTransaction(session -> assertSoftly(softly -> {
                var x = ModelQueryExecutor.create(session, Staff.class, ModelQueryConfig.defaults());
                record Row(Long id, String label) {}
                var id = ColumnField.of(Row.class, ROOT, "id", Long.class);
                TableField<Staff, Dept> alternate = TableField.join(ROOT, "alternate", JoinType.LEFT);
                var label = ColumnField.of(Row.class, alternate, "label", String.class);
                var selected = ModelQuery.builder(ROOT, r -> new Row(r.get(id), r.get(label)))
                        .select(SelectSet.of(id, label)).orderBy(id.asc());
                UnaryOperator<Filters<Row>> missing = f -> f.add((ctx, cb) -> {
                    var root = ROOT.resolve(ctx);
                    for (var join : root.getJoins()) {
                        if (join.getAttribute().getName().equals("alternate")) {
                            return cb.isNull(join.get("label"));
                        }
                    }
                    return cb.isNull(root.join("alternate", JoinType.INNER).get("label"));
                });
                var expected = List.of(new Row(1L, null), new Row(2L, null), new Row(4L, null));
                for (var query : List.of(selected.where(missing).build(),
                        selected.where(f -> f.or(missing, g -> g.eq(id, 0L))).build())) {
                    var count = query.buildCount(factory.getCriteriaBuilder(), RenderOptions.portable());
                    softly.assertThat(count.query().getRoots().iterator().next().getJoins()).singleElement()
                            .satisfies(join -> {
                                assertThat(join.getAttribute().getName()).isEqualTo("alternate");
                                assertThat(join.getJoinType()).isEqualTo(JoinType.LEFT);
                            });
                    var rows = x.list(query, Limit.unlimited());
                    softly.assertThat(rows).containsExactlyElementsOf(expected);
                    sql.clear();
                    softly.assertThat(x.count(query)).isEqualTo(rows.size());
                    softly.assertThat(sql).singleElement().asString().contains("left join mq_count_dept");
                    var page = x.page(query, PageSpec.of(0, 3), CountMode.COUNT);
                    softly.assertThat(page.content()).containsExactlyElementsOf(rows);
                    softly.assertThat(page.total()).hasValue(rows.size());
                    softly.assertThat(x.page(query, PageSpec.of(0, 3), CountMode.INLINE_COUNT).total())
                            .hasValue(rows.size());
                }
            }));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_96_count_preserves_join_order_and_callback_joins(TckTarget target) throws SQLException {
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), Dept.class, Staff.class)) {
            factory.inTransaction(session -> {
                var first = new Dept(1, null);
                var second = new Dept(2, first);
                var third = new Dept(3, null);
                List.of(first, second, third, new Dept(4, null)).forEach(session::persist);
                List.of(new Staff(1, first, null), new Staff(2, first, null),
                        new Staff(3, second, first), new Staff(4, third, null)).forEach(session::persist);
            });
            factory.inTransaction(session -> assertSoftly(softly -> {
                var x = ModelQueryExecutor.create(session, Staff.class, ModelQueryConfig.defaults());
                var base = ModelQuery.builder(ROOT, r -> new View(null));
                var dept = label(DEPT);
                var other = label(SECOND).named("alternate");
                var boss = label(BOSS).named("boss");
                var right = base.select(SelectSet.of(dept, other));
                var left = base.select(SelectSet.of(dept));
                for (var builder : List.of(left.orderBy(other.asc()), left.where(f -> f.isNull(other)),
                        left.where(f -> f.add((joins, cb) -> {
                            ROOT.resolve(joins).join("alternate", JoinType.RIGHT);
                            return cb.conjunction();
                        })))) {
                    var count = builder.build().buildCount(factory.getCriteriaBuilder(), RenderOptions.portable());
                    softly.assertThat(count.selection().fields()).contains(dept);
                }
                check(softly, x, right.select(SelectSet.of(dept, other, boss)), 4);
                var missing = right.where(f -> f.isNull(boss)).orderBy(ID.asc());
                check(softly, x, missing, 3);
                var page = x.page(missing.build(), PageSpec.of(0, 3), CountMode.COUNT);
                softly.assertThat(page.total()).hasValue(3);
                softly.assertThat(page.content()).hasSize(3);

                for (var type : List.of(JoinType.INNER, JoinType.LEFT)) {
                    var joined = DEPT.as("x").on((from, cb) -> {
                        from.join(type == JoinType.INNER ? "boss" : "staff", type);
                        return cb.conjunction();
                    });
                    var callback = base.select(SelectSet.of(label(joined)));
                    var count = callback.build().buildCount(factory.getCriteriaBuilder(), RenderOptions.portable());
                    softly.assertThat(count.selection().fields()).contains(label(joined));
                    softly.assertThat(count.query().getRoots()).singleElement().satisfies(root ->
                            assertThat(root.getJoins()).singleElement().satisfies(path -> {
                                assertThat(path.getAttribute().getName()).isEqualTo("dept");
                                assertThat(path.getJoinType()).isEqualTo(JoinType.LEFT);
                                assertThat(path.getJoins()).singleElement().satisfies(child -> {
                                    assertThat(child.getAttribute().getName())
                                            .isEqualTo(type == JoinType.INNER ? "boss" : "staff");
                                    assertThat(child.getJoinType()).isEqualTo(type);
                                });
                            }));
                    if (type == JoinType.LEFT) {
                        // R-EXE-04 counts distinct roots because no selected column reads through staff.
                        check(softly, x, callback, 6, 4);
                    } else {
                        check(softly, x, callback, 1);
                    }
                }
            }));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_96_a_right_join_inside_exists_does_not_keep_the_outer_left_path(TckTarget target) throws SQLException {
        var sql = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), statement -> {
                    sql.add(statement);
                    return statement;
                }, Dept.class, Staff.class)) {
            factory.inTransaction(session -> {
                var one = new Dept(1, null);
                var two = new Dept(2, null);
                session.persist(one);
                session.persist(two);
                session.persist(new Staff(1, two, one));
                session.persist(new Staff(2, one, null));
            });
            factory.inTransaction(session -> {
                var dept = label(DEPT);
                var sub = SubSelect.of(ID).where(f -> f.eq(label(SECOND), "d1"));
                var query = ModelQuery.builder(ROOT, r -> new View(r.get(dept))).select(SelectSet.of(dept))
                        .where(f -> f.exists(sub, (s, outer) -> s.compare(ID, Op.EQ, outer.column(ID)))).build();
                var count = query.buildCount(factory.getCriteriaBuilder(), RenderOptions.portable());
                assertThat(count.selection().fields()).isEmpty();
                assertThat(count.query().getRoots()).singleElement()
                        .satisfies(root -> assertThat(root.getJoins()).isEmpty());
                var x = ModelQueryExecutor.create(session, Staff.class, ModelQueryConfig.defaults());
                assertThat(x.list(query, Limit.unlimited())).containsExactly(new View("d2"));
                sql.clear();
                assertThat(x.count(query)).isEqualTo(1);
                assertThat(sql).singleElement().asString().containsSubsequence("exists", "right join mq_count_dept")
                        .doesNotContain("left join mq_count_dept");
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_96_a_right_entity_join_in_a_callback_preserves_boss_rows(TckTarget target) throws SQLException {
        var sql = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), statement -> {
                    sql.add(statement);
                    return statement;
                }, Dept.class, Staff.class)) {
            factory.inTransaction(session -> {
                var one = new Dept(1, null);
                var five = new Dept(5, null);
                five.label = null;
                var two = new Dept(2, one);
                var three = new Dept(3, five);
                List.of(one, five, two, three, new Dept(4, null)).forEach(session::persist);
                session.persist(new Staff(1, null, null));
                session.persist(new Staff(2, one, null));
                session.persist(new Staff(3, two, null));
                session.persist(new Staff(4, three, null));
            });
            factory.inTransaction(session -> {
                var x = ModelQueryExecutor.create(session, Staff.class, ModelQueryConfig.defaults());
                var dept = label(DEPT);
                var boss = label(BOSS);
                var base = ModelQuery.builder(ROOT, r -> new View(r.get(dept))).select(SelectSet.of(dept));
                UnaryOperator<Filters<View>> callback = f -> f.add((joins, cb) -> {
                    From<?, ?> from = ROOT.resolve(joins);
                    var root = (JpaRoot<?>) from;
                    var right = root.join(Dept.class, SqmJoinType.RIGHT);
                    right.on(cb.equal(root.get("id"), right.get("id")));
                    return cb.conjunction();
                });
                // Staff 3 reads d2 with boss d1. Staff 4 reads d3 with a null boss label.
                // With the callback first, INNER boss removes staff 1 (no dept), staff 2 (no boss)
                // and unmatched dept 5. With it last, RIGHT restores depts 1, 2 and 5 with null staff.
                record Case(String name, UnaryOperator<Filters<View>> filter, List<View> first, List<View> last) {}
                var d2 = new View("d2");
                var d3 = new View("d3");
                var missing = new View(null);
                // OR first reads boss as LEFT (R-FLT-10), so staff 2 keeps d1 and every dept matches.
                var all = List.of(missing, new View("d1"), d2, d3, missing);
                for (var test : List.of(
                        new Case("null", f -> f.isNull(boss), List.of(d3), List.of(d3, missing, missing, missing)),
                        new Case("equal", f -> f.eq(boss, "d1"), List.of(d2), List.of(d2)),
                        new Case("or", f -> f.or(a -> a.eq(boss, "d1"), b -> b.isNull(boss)), all, all))) {
                    for (boolean first : List.of(true, false)) {
                        var filter = test.filter();
                        var query = base.where(f -> first ? filter.apply(callback.apply(f))
                                : callback.apply(filter.apply(f))).build();
                        sql.clear();
                        var rows = x.list(query, Limit.unlimited());
                        long total = x.count(query);
                        String detail = test.name() + ", callback first=" + first + " " + sql;
                        var expected = first ? test.first() : test.last();
                        assertThat(rows).as(detail).containsExactlyInAnyOrderElementsOf(expected);
                        assertThat(total).as(detail).isEqualTo(expected.size()).isEqualTo(rows.size());
                        String right = "right join mq_count_dept";
                        String bossKey = ".boss_id";
                        // The LEFT boss join inside OR follows the entity join for either filter order.
                        boolean rightFirst = first || test.name().equals("or");
                        assertThat(sql).hasSize(2).allSatisfy(statement -> assertThat(statement)
                                .containsSubsequence(rightFirst ? right : bossKey, rightFirst ? bossKey : right));
                    }
                }
            });
        }
    }

    private static void check(SoftAssertions softly, ModelQueryExecutor<Staff> x,
            ModelQuery.Builder<Staff, Object, View> builder, int expected) {
        check(softly, x, builder, expected, expected);
    }

    private static void check(SoftAssertions softly, ModelQueryExecutor<Staff> x,
            ModelQuery.Builder<Staff, Object, View> builder, int expected, long total) {
        var query = builder.build();
        var rows = x.list(query, Limit.unlimited());
        softly.assertThat(rows).hasSize(expected);
        softly.assertThat(x.count(query)).isEqualTo(total);
        // A customizer switches RIGHT joins to counting non-null root ids (R-AGG-19).
        var content = builder.customize((spec, ctx, q, cb, phase) -> { }).build();
        softly.assertThat(x.list(content, Limit.unlimited())).hasSize(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_96_count_runs_the_same_path_and_mapping_checks(TckTarget target) throws SQLException {
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), Dept.class, Staff.class)) {
            factory.inTransaction(session -> assertSoftly(softly -> {
                var x = ModelQueryExecutor.create(session, Staff.class, ModelQueryConfig.defaults());
                var base = ModelQuery.builder(ROOT, r -> new View(null));
                var a = DEPT.as("x").on((j, cb) -> cb.conjunction());
                var b = DEPT.as("x").on((j, cb) -> cb.disjunction());
                var conflict = base.select(SelectSet.of(label(a))).where(f -> f.eq(label(b), "d1")).build();
                refused(softly, MqCode.MQ1101, () -> x.count(conflict));
                var noAlias = DEPT.on((j, cb) -> cb.conjunction());
                refused(softly, MqCode.MQ1102, () -> x.count(base.select(SelectSet.of(label(noAlias))).build()));
                var link = EntityJoin.of("target", Dept.class, JoinKind.LEFT, List.of(EntityJoin.on(ID, "id")));
                for (var table : List.of(DEPT, link.root())) {
                    var builder = table == DEPT ? base : base.joinEntity(link);
                    var ghost = ColumnField.of(View.class, table, "ghost", String.class);
                    var wrong = ColumnField.of(View.class, table, "label", Long.class);
                    refused(softly, MqCode.MQ1002, () -> x.count(builder.select(SelectSet.of(ghost)).build()));
                    refused(softly, MqCode.MQ1001, () -> x.count(builder.select(SelectSet.of(wrong)).build()));
                    refused(softly, MqCode.MQ1002, () -> x.count(builder.select(SelectSet.of(
                            ColumnField.element(View.class, table, String.class))).build()));
                }
                refused(softly, MqCode.MQ1104, () -> link.root().on((j, cb) -> cb.conjunction()));
            }));
        }
    }

    private static void refused(SoftAssertions softly, MqCode code, ThrowingCallable call) {
        softly.assertThatThrownBy(call).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(code));
    }
}
