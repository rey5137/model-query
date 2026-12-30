package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.JoinContext;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.PrimaryKeyFirst;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.WindowField;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.fch.FetchTestSupport;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.hibernate.query.sqm.tree.from.SqmFrom;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** AC-SRC-94. Each definition also registers an unread sibling, so even a read of the last link tests a rebuild. */
class UnreadEntityJoinTest {
    @Entity(name = "JoinReadNode")
    @Table(name = "mq_join_reads")
    static class Node {
        @Id
        Long id;
        @Column(unique = true)
        String code;
        @Column(name = "link_id")
        Long linkId;
        @Column(name = "link_code")
        String linkCode;
        @ManyToOne(fetch = FetchType.LAZY)
        Node parent;
        @OneToMany(mappedBy = "parent")
        List<Node> children;

        Node() {}

        Node(long id, Long link, Node parent) {
            this.id = id;
            this.code = "n" + id;
            this.linkId = link;
            this.linkCode = link == null ? null : "n" + link;
            this.parent = parent;
        }
    }

    record View(Long id, Object value) {}

    private static final TableField<Node, Node> ROOT = TableField.root(Node.class);
    private static final OrderedColumnField<View, Node, Long> ID = ColumnField.of(View.class, ROOT, "id", Long.class);
    private static final OrderedColumnField<View, Node, String> CODE = code(ROOT);
    private static final TableField<Node, Node> CHILDREN = TableField.join(ROOT, "children", JoinType.LEFT);
    private static final QueryParam<Long> LOWER = QueryParam.of("lower", Long.class);
    private static final List<Long> KEYS = List.of(1L, 2L, 3L, 4L, 5L);
    // Relationship joins read parent_id. Only an entity join compares link_id or link_code.
    private static final Pattern LINK = Pattern.compile("join mq_join_reads \\w+ on [^ ]*\\.link_(id|code)\\b");

    private static OrderedColumnField<View, Node, String> code(TableField<Node, Node> table) {
        return ColumnField.of(View.class, table, "code", String.class);
    }

    private static EntityJoin<View, Node> link(String name, JoinKind kind, TableField<Node, Node> table) {
        return EntityJoin.of(name, Node.class, kind,
                List.of(EntityJoin.on(ColumnField.of(View.class, table, "linkId", Long.class), "id")));
    }

    private static EntityJoin<View, Node> key(KeyJoinValidation validation) {
        return EntityJoin.ofKey("target", Node.class, JoinKind.LEFT, Uniqueness.DECLARED, validation,
                List.of(EntityJoin.onKey(ColumnField.of(View.class, ROOT, "linkCode", String.class), "code")));
    }

    record Shape(String name, int mandatory, List<EntityJoin<View, Node>> chain) {
        EntityJoin<View, Node> target() {
            return chain.get(chain.size() - 1);
        }
    }

    private static List<Shape> shapes() {
        var left = link("target", JoinKind.LEFT, ROOT);
        var inner = link("target", JoinKind.INNER, ROOT);
        var next = link("next", JoinKind.LEFT, left.root());
        var last = link("last", JoinKind.LEFT, next.root());
        return List.of(new Shape("id", 0, List.of(left)),
                new Shape("trust", 0, List.of(key(KeyJoinValidation.TRUST))),
                new Shape("check", 1, List.of(key(KeyJoinValidation.CHECK))),
                new Shape("inner", 1, List.of(inner)),
                new Shape("when", 0, List.of(left.when(ID, 2L))),
                new Shape("filtered", 1, List.of(left)),
                new Shape("LL", 0, List.of(left, next)),
                new Shape("IL", 1, List.of(inner, next)),
                new Shape("LLL", 0, List.of(left, next, last)),
                new Shape("path", 1, List.of(link("target", JoinKind.LEFT,
                        TableField.join(ROOT, "parent", JoinType.LEFT)))));
    }

    enum Reader {
        NONE, SELECT, EXPRESSION, EMPTY_IN, WINDOW, LEFT, INNER, MANY, ORDER, WHERE, OR, NOT, EXISTS, SEMI,
        GROUP, AGGREGATE, HAVING, GROUP_ROOT;

        boolean reads() {
            return this != NONE && this != GROUP_ROOT;
        }

        Filters<View> filter(Filters<View> f, OrderedColumnField<View, Node, String> name) {
            return switch (this) {
                case WHERE -> f.eq(name, "n1");
                case OR -> f.or(o -> o.eq(ID, 3L), o -> o.eq(name, "n1"));
                case NOT -> f.not(n -> n.eq(name, "n2"));
                case EXISTS -> f.exists(CHILDREN, child -> child.add((joins, cb) ->
                        cb.equal(name.path(joins), "n2")));
                case SEMI -> f.ne(code(CHILDREN), "missing").eq(name, "n2");
                default -> f;
            };
        }
    }

    enum Plan {
        CONTENT, CUSTOMIZED, MINIMAL
    }

    private static ModelQuery.Builder<Node, Long, View> definition(Shape shape, Reader reader, Plan plan,
            boolean rounds) {
        var target = shape.target();
        var name = code(target.root()).named("targetCode");
        SelectField<View, ?> value = switch (reader) {
            case SELECT, GROUP -> name;
            case EXPRESSION -> Expr.concat(name, "!");
            case EMPTY_IN -> Expr.cases(View.class, String.class)
                    .when(f -> f.in(name, List.of()), CODE).otherwise("none");
            case WINDOW -> WindowField.of(View.class, WindowFunction.ROW_NUMBER, Long.class, null,
                    List.of(name), List.of(ID.asc()), WindowFrame.NONE);
            case LEFT, INNER -> code(TableField.join(target.root(), "parent",
                    reader == Reader.LEFT ? JoinType.LEFT : JoinType.INNER)).named("parentCode");
            case MANY -> code(TableField.join(target.root(), "children", JoinType.LEFT)).named("childCode");
            case AGGREGATE -> Agg.max(name);
            default -> null;
        };
        var query = ModelQuery.builder(ROOT, row -> new View(row.get(ID), value == null ? null : row.get(value)))
                .select(value == null ? SelectSet.of(ID) : SelectSet.of(ID, value))
                .primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc())
                .where(f -> reader.filter(rounds ? f.compare(ID, Op.GTE, Expr.param(LOWER)) : f,
                        name));
        int length = plan == Plan.MINIMAL && !reader.reads() ? shape.mandatory() : shape.chain().size();
        for (var join : shape.chain().subList(0, length)) {
            query = query.joinEntity(join);
        }
        if (plan != Plan.MINIMAL) {
            query = query.joinEntity(link("spare", JoinKind.LEFT, ROOT));
        }
        if (shape.name().equals("filtered")) {
            query = query.joinFilter(target, f -> f.ne(name, "n2"));
        }
        if (plan == Plan.CUSTOMIZED) {
            query = query.customize((spec, ctx, criteria, cb, phase) -> { });
        }
        if (reader == Reader.ORDER) {
            query = query.orderBy(name.asc().nullsLast(), ID.asc());
        }
        return switch (reader) {
            case GROUP -> query.groupBy(ID, name);
            case GROUP_ROOT, AGGREGATE -> query.groupBy(ID);
            case HAVING -> query.groupBy(ID).having(h -> h.eq(Agg.max(name), "n1"));
            default -> query;
        };
    }

    static Stream<TckTarget> targets() {
        return KeyJoinFixture.targets();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_94_content_matches_all_joins_and_sql_matches_only_the_needed_registrations(TckTarget target)
            throws SQLException {
        var statements = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), sql -> {
                    statements.add(sql);
                    return sql;
                }, Node.class)) {
            factory.inTransaction(session -> nodes().forEach(session::persist));
            factory.inTransaction(session -> {
                var executor = ModelQueryExecutor.create(session, Node.class, ModelQueryConfig.defaults());
                for (var shape : shapes()) {
                    for (var reader : Reader.values()) {
                        compare(executor, statements, shape, reader);
                    }
                }
            });
        }
    }

    private static List<Node> nodes() {
        var root = new Node(1L, 2L, null);
        return List.of(root, new Node(2L, 1L, root), new Node(3L, 1L, root),
                new Node(4L, 99L, null), new Node(5L, null, root));
    }

    private enum CountCase {
        SELECT, ORDER, BOTH, ONLY_JOINED, PRESENCE, TWO_STEP, TRUST, SEMI, CHILD_ROWS,
        WHERE, OR, NOT, NOT_EXISTS, EXPRESSION, WINDOW, LEFT, INNER, FILTERED, ANCHOR;

        int links() {
            return switch (this) {
                case ANCHOR -> 2;
                case WHERE, OR, NOT, NOT_EXISTS, EXPRESSION, WINDOW, INNER, FILTERED -> 1;
                default -> 0;
            };
        }

        long rows(List<Node> nodes) {
            var matching = nodes.stream().filter(n -> n.parent != null && (n.id == 2 || n.id == 3)).toList();
            if (this == SEMI) {
                return matching.stream().map(n -> n.parent).distinct().count();
            }
            if (this == CHILD_ROWS) {
                return matching.size();
            }
            return nodes.stream().filter(n -> {
                var target = nodes.stream().filter(t -> t.id.equals(n.linkId)).findFirst().orElse(null);
                return switch (this) {
                    case WHERE -> target != null && target.code.equals("n1");
                    case OR -> n.id == 4 || target != null && target.code.equals("n1");
                    case NOT -> target != null && !target.code.equals("n2");
                    case NOT_EXISTS -> target == null || target.parent == null;
                    case INNER -> target != null && target.parent != null;
                    case ANCHOR -> target != null && Long.valueOf(2).equals(target.linkId);
                    default -> true;
                };
            }).count();
        }
    }

    private static ModelQuery<Node, ?, View> counted(CountCase test, Plan plan) {
        var left = link("target", JoinKind.LEFT, ROOT);
        var join = switch (test) {
            case TRUST -> key(KeyJoinValidation.TRUST);
            case SEMI, CHILD_ROWS -> left.when(ID, 2L);
            default -> left;
        };
        var table = join.root();
        var name = code(table).named("targetCode");
        var next = link("next", JoinKind.LEFT, table);
        boolean minimal = plan == Plan.MINIMAL;
        SelectField<View, ?> value = switch (test) {
            case EXPRESSION -> Expr.concat(name, "!");
            case WINDOW -> WindowField.of(View.class, WindowFunction.ROW_NUMBER, Long.class, null,
                    List.of(name), List.of(ID.asc()), WindowFrame.NONE);
            case LEFT -> minimal ? null : code(TableField.join(table, "parent", JoinType.LEFT)).named("parentCode");
            case INNER -> code(TableField.join(table, "parent", JoinType.INNER)).named("parentCode");
            case CHILD_ROWS -> code(CHILDREN).named("childCode");
            default -> null;
        };
        var plain = test == CountCase.PRESENCE ? code(table.presentBy(PrimaryKey.of(ID))).named("present") : name;
        boolean onlyJoined = !minimal && (test == CountCase.ONLY_JOINED || test == CountCase.PRESENCE
                || test == CountCase.TWO_STEP);
        boolean selected = !minimal && test != CountCase.ORDER || test == CountCase.FILTERED;
        var fields = onlyJoined ? SelectSet.of(plain)
                : value == null ? (selected ? SelectSet.of(ID, plain) : SelectSet.of(ID))
                : selected ? SelectSet.of(ID, plain, value) : SelectSet.of(ID, value);
        var query = ModelQuery.builder(ROOT, row -> new View(
                onlyJoined && test != CountCase.TWO_STEP ? null : row.get(ID),
                selected ? row.get(plain) : null)).select(fields);
        if (!minimal || test.links() > 0) {
            query = query.joinEntity(join);
        }
        if (test == CountCase.ANCHOR) {
            query = query.joinEntity(next);
        }
        if (test == CountCase.FILTERED) {
            query = query.joinFilter(join, f -> f.ne(name, "n2"));
        }
        if (!minimal && (test == CountCase.ORDER || test == CountCase.BOTH)) {
            query = query.orderBy(name.asc().nullsLast());
        }
        if (plan == Plan.CUSTOMIZED) {
            query = query.customize((spec, ctx, criteria, cb, phase) -> { });
        }
        if (test == CountCase.TWO_STEP) {
            return query.primaryKey(PrimaryKey.of(ID)).orderBy(CODE.asc())
                    .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
        }
        return query.where(f -> switch (test) {
            case WHERE -> f.eq(name, "n1");
            case OR -> f.or(o -> o.eq(ID, 4L), o -> o.eq(name, "n1"));
            case NOT -> f.not(o -> o.eq(name, "n2"));
            case NOT_EXISTS -> f.notExists(SubSelect.of(ID), (s, outer) -> s.compare(CODE, Op.EQ,
                    outer.column(code(TableField.join(table, "parent", JoinType.LEFT)))));
            case ANCHOR -> f.eq(code(next.root()), "n2");
            case SEMI, CHILD_ROWS -> f.in(code(CHILDREN), List.of("n2", "n3"));
            default -> f;
        }).build();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_95_ordinary_count_matches_the_rows_and_the_minimal_statement(TckTarget target) throws SQLException {
        var sql = new ArrayList<String>();
        var nodes = nodes();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), statement -> {
                    sql.add(statement);
                    return statement;
                }, Node.class)) {
            factory.inTransaction(session -> nodes.forEach(session::persist));
            factory.inTransaction(session -> {
                var x = ModelQueryExecutor.create(session, Node.class, ModelQueryConfig.defaults());
                for (var test : CountCase.values()) {
                    checkCount(x, sql, test, test.rows(nodes));
                }
            });
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_96_a_left_path_below_an_entity_join_leaves_only_the_joins_the_count_reads(TckTarget target)
            throws SQLException {
        var sql = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), statement -> {
                    sql.add(statement);
                    return statement;
                }, Node.class)) {
            factory.inTransaction(session -> nodes().forEach(session::persist));
            factory.inTransaction(session -> {
                var x = ModelQueryExecutor.create(session, Node.class, ModelQueryConfig.defaults());
                var options = RenderOptions.portable().withMetamodel(factory.getMetamodel())
                        .withEntityJoinRenderer(new HibernateProviderSupport().entityJoins().orElseThrow());
                var link = link("target", JoinKind.LEFT, ROOT);
                var parent = code(TableField.join(link.root(), "parent", JoinType.LEFT)).named("parentCode");
                for (boolean filtered : List.of(false, true)) {
                    var builder = ModelQuery.builder(ROOT, row -> new View(null, row.get(parent)))
                            .joinEntity(link).select(SelectSet.of(parent)).orderBy(parent.asc());
                    if (filtered) {
                        builder = builder.where(f -> f.eq(parent, "n1"));
                    }
                    var query = builder.build();
                    var count = query.buildCount(factory.getCriteriaBuilder(), options);
                    assertThat(count.selection().fields()).isEmpty();
                    assertThat(count.query().getOrderList()).isEmpty();
                    var root = (SqmFrom<?, ?>) count.query().getRoots().iterator().next();
                    assertThat(root.getSqmJoins()).hasSize(filtered ? 1 : 0);
                    if (filtered) {
                        assertThat(root.getSqmJoins().get(0).getJoins())
                                .extracting(join -> join.getJoinType() + " " + join.getAttribute().getName())
                                .containsOnly("LEFT parent");
                    }
                    sql.clear();
                    var rows = x.list(query, Limit.unlimited());
                    assertThat(rows).hasSize(filtered ? 1 : 5);
                    assertThat(sql).singleElement().asString().contains("link_id", "parent_id");
                    sql.clear();
                    assertThat(x.count(query)).isEqualTo(rows.size());
                    assertThat(sql).singleElement();
                    assertThat(LINK.matcher(sql.get(0)).results().count()).isEqualTo(filtered ? 1 : 0);
                    assertThat(sql.get(0).split("parent_id", -1)).hasSize(filtered ? 2 : 1);
                    sql.clear();
                    var customized = builder.customize((spec, ctx, criteria, cb, phase) -> { }).build();
                    assertThat(x.count(customized)).isEqualTo(rows.size());
                    assertThat(sql).singleElement().asString().contains("link_id");
                }
            });
        }
    }

    /** The "Custom predicates" section of the filters page: a search of the provider's joins is not a read (D-437). */
    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_94_a_custom_predicate_keeps_an_entity_join_only_by_resolving_it(TckTarget target)
            throws SQLException {
        var sql = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), statement -> {
                    sql.add(statement);
                    return statement;
                }, Node.class)) {
            factory.inTransaction(session -> nodes().forEach(session::persist));
            factory.inTransaction(session -> {
                var x = ModelQueryExecutor.create(session, Node.class, ModelQueryConfig.defaults());
                var link = link("target", JoinKind.LEFT, ROOT);
                var name = code(link.root());
                BiFunction<JoinContext, CriteriaBuilder, Predicate> search = (ctx, cb) -> {
                    for (var join : ((SqmFrom<?, ?>) ROOT.resolve(ctx)).getSqmJoins()) {
                        if (join.getJavaType() == Node.class) {
                            return cb.like(join.get("code"), "n1%");
                        }
                    }
                    return cb.conjunction();
                };
                var base = ModelQuery.builder(ROOT, row -> new View(row.get(ID), null))
                        .joinEntity(link).select(SelectSet.of(ID)).orderBy(ID.asc());
                var expected = x.list(base.where(f -> f.eq(name, "n1")).build(), Limit.unlimited());
                assertThat(expected).isNotEmpty().hasSizeLessThan(KEYS.size());
                List<UnaryOperator<Filters<View>>> resolving = List.of(
                        f -> f.add((ctx, cb) -> cb.like(name.expression(ctx), "n1%")),
                        f -> f.add((ctx, cb) -> {
                            assertThat(link.root().resolve(ctx)).isNotNull();
                            assertThat(ROOT.resolve(ctx).getJoins()).isEmpty(); // JPA lists relationship joins only
                            return search.apply(ctx, cb);
                        }));
                for (var filter : resolving) {
                    var query = base.where(filter).build();
                    assertThat(x.list(query, Limit.unlimited())).isEqualTo(expected);
                    assertThat(x.count(query)).isEqualTo(expected.size());
                }
                sql.clear();
                assertThat(x.list(base.where(f -> f.add(search)).build(), Limit.unlimited())).hasSize(KEYS.size());
                assertThat(sql).singleElement().asString().doesNotContain("link_id");
            });
        }
    }

    private static void checkCount(ModelQueryExecutor<Node> x, List<String> sql, CountCase test, long expected) {
        var query = counted(test, Plan.CONTENT);
        sql.clear();
        var rows = x.list(query, Limit.unlimited());
        assertThat(rows).as(test.name()).hasSize((int) expected);
        assertThat(sql).as(test.name()).singleElement();
        int registered = test == CountCase.ANCHOR ? 2 : 1;
        assertThat(LINK.matcher(sql.get(0)).results().count()).as(test.name()).isEqualTo(registered);
        if (test == CountCase.SEMI || test == CountCase.CHILD_ROWS) {
            assertThat(rows).extracting(View::value).containsOnlyNulls();
        }
        sql.clear();
        long total = x.count(query);
        assertThat(total).as(test.name()).isEqualTo(rows.size()).isEqualTo(expected);
        assertThat(sql).as(test.name()).singleElement().asString().startsWith("select count(*)");
        String count = sql.get(0);
        assertThat(LINK.matcher(count).results().count()).as("%s: %s", test, count).isEqualTo(test.links());
        switch (test) {
            case SEMI -> assertThat(count).contains("exists(", "parent_id");
            case CHILD_ROWS -> assertThat(count).contains("parent_id").doesNotContain("exists(");
            case LEFT -> assertThat(count).doesNotContain("parent_id");
            case INNER -> assertThat(count).contains("parent_id");
            case NOT_EXISTS -> assertThat(count).contains("parent_id").containsPattern("not[ (]+exists");
            default -> { }
        }
        sql.clear();
        assertThat(x.count(counted(test, Plan.MINIMAL))).as(test.name()).isEqualTo(expected);
        assertThat(sql).as(test.name()).containsExactly(count);
        sql.clear();
        assertThat(x.count(counted(test, Plan.CUSTOMIZED))).as(test.name()).isEqualTo(expected);
        assertThat(sql).as(test.name()).singleElement().asString().contains("join mq_join_reads")
                .doesNotContain("count(*)");
        assertThat(LINK.matcher(sql.get(0)).results().count()).as(test.name()).isEqualTo(registered);
        if (test == CountCase.TWO_STEP) {
            sql.clear();
            var page = x.page(query, PageSpec.ofOffset(1, 2), CountMode.COUNT);
            assertThat(page.total()).hasValue(expected);
            assertThat(page.content()).containsExactlyElementsOf(rows.subList(1, 3));
            assertThat(sql).hasSize(3).containsOnlyOnce(count);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_95_only_a_rendered_when_uses_the_last_bind(TckTarget target) throws SQLException {
        var sql = new ArrayList<String>();
        try (var scratch = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(scratch.database(), statement -> {
                    sql.add(statement);
                    return statement;
                }, Node.class)) {
            var nodes = nodes();
            factory.inTransaction(session -> nodes.forEach(session::persist));
            var profile = FetchTestSupport.limited(scratch.database(), 1024, 1);
            var config = ModelQueryConfig.defaults().vendorProfiles(List.of(profile));
            factory.inTransaction(session -> {
                var x = ModelQueryExecutor.create(session, Node.class, config);
                var join = link("target", JoinKind.LEFT, ROOT).when(ID, 2L);
                var builder = ModelQuery.builder(ROOT, row -> new View(row.get(ID), null))
                        .joinEntity(join).where(f -> f.eq(ID, 2L));
                var unread = builder.select(SelectSet.of(ID)).build();
                var selected = builder.select(SelectSet.of(ID, code(join.root()))).build();
                long expected = nodes.stream().filter(n -> n.id == 2).count();
                sql.clear();
                var rows = x.list(unread, Limit.unlimited());
                assertThat(rows).hasSize((int) expected);
                assertThat(x.count(selected)).isEqualTo(rows.size()).isEqualTo(expected);
                assertThat(sql).hasSize(2).allSatisfy(statement -> assertThat(statement).doesNotContain("join "));
                sql.clear();
                assertThatThrownBy(() -> x.list(selected, Limit.unlimited()))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1307));
                assertThat(sql).isEmpty();
            });
        }
    }

    private static void compare(ModelQueryExecutor<Node> executor, List<String> statements, Shape shape,
            Reader reader) {
        String label = shape.name() + " / " + reader;
        if (reader == Reader.MANY || reader == Reader.INNER && shape.name().equals("filtered")) {
            var code = reader == Reader.MANY ? MqCode.MQ1911 : MqCode.MQ1912;
            for (var plan : Plan.values()) {
                statements.clear();
                assertThatThrownBy(() -> executor.list(definition(shape, reader, plan, false).build(),
                        Limit.unlimited())).as(label).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(code));
                assertThat(statements).isEmpty();
            }
            return;
        }
        var content = run(executor, statements, shape, reader, Plan.CONTENT);
        var customized = run(executor, statements, shape, reader, Plan.CUSTOMIZED);
        var minimal = run(executor, statements, shape, reader, Plan.MINIMAL);
        assertThat(content.results()).as(label).isEqualTo(customized.results()).isEqualTo(minimal.results());
        assertThat(content.sql()).as(label).containsExactlyElementsOf(minimal.sql());
    }

    record Run(List<Object> results, List<String> sql) {}

    private static Run run(ModelQueryExecutor<Node> x, List<String> sql, Shape shape, Reader reader, Plan plan) {
        String label = shape.name() + " / " + reader + " / " + plan;
        sql.clear();
        var builder = definition(shape, reader, plan, false);
        var query = builder.build();
        var results = new ArrayList<Object>();
        var rows = x.list(query, Limit.unlimited());
        results.add(rows);
        results.add(x.first(query));
        for (var mode : List.of(CountMode.COUNT, CountMode.INLINE_COUNT)) {
            int start = sql.size();
            var page = x.page(query, PageSpec.of(0, 3), mode);
            if (mode == CountMode.INLINE_COUNT && reader == Reader.NONE && plan == Plan.CONTENT) {
                assertThat(sql.subList(start, sql.size())).as(label).singleElement()
                        .asString().contains("count(1) over()");
            }
            assertThat(page.total()).as(label).hasValue(rows.size());
            results.add(page.content());
            results.add(page.total());
        }
        results.add(x.stream(query, Limit.unlimited(), Stream::toList));
        if (!query.isGrouped()) {
            results.add(x.one(query, 2L));
            var twoStep = builder.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(0)).build();
            results.add(x.page(twoStep, PageSpec.ofOffset(1, 2), CountMode.NO_COUNT).content());
            var keyed = builder.keyset().build();
            var visited = new ArrayList<View>();
            var next = KeysetSpec.first(2);
            for (int page = 0; page <= KEYS.size(); page++) {
                var slice = x.page(keyed, next);
                visited.addAll(slice.content());
                if (!slice.hasNext()) {
                    break;
                }
                next = KeysetSpec.after(slice.nextCursor().orElseThrow(), 2);
            }
            assertThat(visited).as(label).extracting(View::id)
                    .containsExactlyElementsOf(rows.stream().map(View::id).toList());
            results.add(visited);
            var exported = new ArrayList<View>();
            x.export(query, ExportOptions.of(2), Function.identity(), exported::add);
            assertThat(exported).as(label).extracting(View::id)
                    .containsExactlyElementsOf(rows.stream().map(View::id).toList());
            results.add(exported);
            var groups = KeyGroups.by(Long.class, id -> id <= 2 ? 1L : 3L).bind(LOWER, id -> id).assumeInRange();
            var groupedKeys = definition(shape, reader, plan, true).keyGroups(groups).build();
            int start = sql.size();
            results.add(new ArrayList<>(x.byKeys(groupedKeys, KEYS).entrySet()));
            assertThat(sql.size() - start).as(label).isEqualTo(2);
        }
        int expected = plan == Plan.CUSTOMIZED ? shape.chain().size() + 1
                : reader.reads() ? shape.chain().size() : shape.mandatory();
        boolean plain = reader == Reader.SELECT || reader == Reader.ORDER || reader == Reader.LEFT;
        int counted = plan != Plan.CUSTOMIZED && plain ? shape.mandatory() : expected;
        assertThat(sql).as(label).isNotEmpty().allSatisfy(statement ->
                assertThat(LINK.matcher(statement).results().count()).as("%s: %s", label, statement)
                        .isEqualTo(statement.startsWith("select count(") ? counted : expected));
        return new Run(results, List.copyOf(sql));
    }
}
