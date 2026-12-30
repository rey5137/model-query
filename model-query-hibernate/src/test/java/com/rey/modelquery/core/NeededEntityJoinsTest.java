package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToMany;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.query.sqm.tree.from.SqmFrom;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * AC-SRC-93: the entity joins a statement needs, learnt from its build, against a set written by hand for every shape
 * of join and every place of a statement that can read one.
 */
class NeededEntityJoinsTest {

    @Entity(name = "NjRegion")
    static class Region {
        @Id
        Long id;
        Long repId;
        @ManyToOne
        Region parent;
        @OneToMany(mappedBy = "region")
        List<Invoice> invoices;
    }

    @Entity(name = "NjInvoice")
    static class Invoice {
        @Id
        Long id;
        Long repId;
        String repCode;
        String repType;
        @ManyToOne
        Region region;
        @OneToMany(mappedBy = "invoice")
        List<Line> lines;
    }

    @Entity(name = "NjCreditNote")
    static class CreditNote extends Invoice {
        String reason;
    }

    @Entity(name = "NjLine")
    static class Line {
        @Id
        Long id;
        String item;
        @ManyToOne
        Invoice invoice;
    }

    @Entity(name = "NjTeam")
    static class Team {
        @Id
        Long id;
        String name;
        Long leadId;
    }

    @Entity(name = "NjRep")
    static class Rep {
        @Id
        Long id;
        @Column(unique = true)
        String code;
        String name;
        String type;
        Long managerId;
        String managerCode;
        @ManyToOne
        Team team;
        @OneToMany
        List<Line> lines;
    }

    @MappedSuperclass
    static class Identified<K> {
        @Id
        K id;
        Long code;
    }

    @Entity(name = "NjNode")
    static class Node extends Identified<Long> {
        @ManyToOne
        Node parent;
    }

    record View(Long id) {}

    private static final TableField<Node, Node> NODES = TableField.root(Node.class);
    private static final TableField<Node, Node> PARENT = TableField.join(NODES, "parent", JoinType.LEFT);
    private static final ColumnField<View, Node, Long> PARENT_CODE =
            ColumnField.of(View.class, PARENT, "code", Long.class);
    private static final ModelQuery<Node, Object, View> NODE_QUERY =
            ModelQuery.builder(NODES, r -> new View(r.get(PARENT_CODE))).select(SelectSet.of(PARENT_CODE)).build();

    record Keys(Long id) {}

    private static final TableField<Invoice, Invoice> ROOT = TableField.root(Invoice.class);
    private static final TableField<Invoice, Region> REGION = TableField.join(ROOT, "region", JoinType.LEFT);
    private static final TableField<Invoice, Line> LINES = TableField.join(ROOT, "lines", JoinType.LEFT);
    private static final OrderedColumnField<View, Invoice, Long> ID =
            ColumnField.of(View.class, ROOT, "id", Long.class);
    private static final ColumnField<View, Invoice, Long> REP_ID =
            ColumnField.of(View.class, ROOT, "repId", Long.class);
    private static final ColumnField<View, Invoice, String> REP_CODE =
            ColumnField.of(View.class, ROOT, "repCode", String.class);
    private static final ColumnField<View, Invoice, String> REP_TYPE =
            ColumnField.of(View.class, ROOT, "repType", String.class);
    private static final ColumnField<View, Region, Long> REGION_REP_ID =
            ColumnField.of(View.class, REGION, "repId", Long.class).named("regionRepId");
    private static final ColumnField<View, Line, String> ITEM =
            ColumnField.of(View.class, LINES, "item", String.class);

    private static final EntityJoin<View, Rep> A = byId("a", JoinKind.LEFT, REP_ID);
    private static final EntityJoin<View, Rep> A_INNER = byId("a", JoinKind.INNER, REP_ID);
    private static final EntityJoin<View, Rep> A_TRUST = byCode("a", JoinKind.LEFT, KeyJoinValidation.TRUST, REP_CODE);
    private static final EntityJoin<View, Rep> A_CHECK = byCode("a", JoinKind.LEFT, KeyJoinValidation.CHECK, REP_CODE);
    private static final EntityJoin<View, Rep> A_ON_REGION = byId("a", JoinKind.LEFT, REGION_REP_ID);
    /** Every reader below reads a join of this name, whatever its shape: the join is part of its table's key alone. */
    private static final EntityJoin<View, Rep> B_ON_A = byId("b", JoinKind.LEFT, managerId(A));
    private static final EntityJoin<View, Rep> B_ON_ROOT = byId("b", JoinKind.LEFT, REP_ID);
    private static final EntityJoin<View, Rep> C_ON_B = byId("c", JoinKind.LEFT, managerId(B_ON_A));

    private static final String INNER_BELOW = "an INNER to-one below";
    private static final String EXISTS_BELOW = "an exists over a to-one below";
    /** Refused on a join that takes a {@code joinFilter(...)}, whose ON neither could keep (D-195). */
    private static final Set<String> REFUSED_ON_A_FILTERED_JOIN = Set.of(INNER_BELOW, EXISTS_BELOW);

    private static SessionFactory factory;
    private static RenderOptions options;

    @BeforeAll
    static void start() {
        var configuration = new Configuration()
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:needed-entity-joins")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        List.of(Region.class, Invoice.class, CreditNote.class, Line.class, Team.class, Rep.class, Node.class)
                .forEach(configuration::addAnnotatedClass);
        factory = configuration.buildSessionFactory();
        var provider = new HibernateProviderSupport();
        options = RenderOptions.portable().withMetamodel(factory.getMetamodel())
                .withEntityJoinRenderer(provider.entityJoins().orElseThrow())
                .withSourceRenderer(provider.sources().orElseThrow())
                .withTreatRenderer(provider.treats(factory).orElseThrow());
    }

    @AfterAll
    static void stop() {
        factory.close();
    }

    private static EntityJoin<View, Rep> byId(String name, JoinKind kind, ColumnField<View, ?, Long> anchor) {
        return EntityJoin.of(name, Rep.class, kind, List.of(EntityJoin.on(anchor, "id")));
    }

    private static EntityJoin<View, Rep> byCode(String name, JoinKind kind, KeyJoinValidation validation,
            ColumnField<View, ?, String> anchor) {
        return EntityJoin.ofKey(name, Rep.class, kind, Uniqueness.DECLARED, validation,
                List.of(EntityJoin.onKey(anchor, "code")));
    }

    private static ColumnField<View, Rep, Long> managerId(EntityJoin<View, Rep> join) {
        return ColumnField.of(View.class, join.root(), "managerId", Long.class);
    }

    private static ColumnField<View, Rep, String> managerCode(EntityJoin<View, Rep> join) {
        return ColumnField.of(View.class, join.root(), "managerCode", String.class);
    }

    private static OrderedColumnField<View, Rep, String> name(EntityJoin<View, Rep> join) {
        TableField<Rep, Rep> table = join.root();
        return ColumnField.of(View.class, table, "name", String.class).named(join.name() + "Name");
    }

    /** The {@code name} of the team below {@code join}, reached through a to-one join of {@code type}. */
    private static ColumnField<View, Team, String> teamName(EntityJoin<View, Rep> join, JoinType type) {
        return ColumnField.of(View.class, team(join, type), "name", String.class).named("teamName");
    }

    private static TableField<Rep, Team> team(EntityJoin<View, Rep> join, JoinType type) {
        return TableField.join(join.root(), "team", type);
    }

    private static ModelQuery.Builder<Invoice, Long, View> base() {
        return ModelQuery.builder(ROOT, row -> new View(row.get(ID))).select(SelectSet.of(ID))
                .primaryKey(PrimaryKey.of(ID));
    }

    /**
     * Entity joins and what a statement needs of them: {@code unread} when it reads none, {@code read} when it reads
     * {@code target}, both as names in one string.
     */
    private record Shape(String label, List<EntityJoin<View, Rep>> joins, EntityJoin<View, Rep> filtered,
            EntityJoin<View, Rep> target, String unread, String read) {

        ModelQuery.Builder<Invoice, Long, View> on(ModelQuery.Builder<Invoice, Long, View> builder) {
            var bound = builder;
            for (EntityJoin<View, Rep> join : joins) {
                bound = bound.joinEntity(join);
            }
            return filtered == null ? bound : bound.joinFilter(filtered, f -> f.eq(name(filtered), "n"));
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private static Shape shape(String label, String unread, String read, EntityJoin<View, Rep> target,
            List<EntityJoin<View, Rep>> joins) {
        return new Shape(label, joins, null, target, unread, read);
    }

    static Stream<Shape> shapes() {
        ColumnField<View, Rep, String> typeOfA = ColumnField.of(View.class, A.root(), "type", String.class);
        TableField<Rep, Team> teamOfA = TableField.join(A.root(), "team", JoinType.LEFT);
        ColumnField<View, Team, Long> leadOfA = ColumnField.of(View.class, teamOfA, "leadId", Long.class);
        var whenOnRoot = A.when(REP_TYPE, "REP");
        var whenOnRegion = B_ON_ROOT.when(
                ColumnField.of(View.class, REGION, "repId", Long.class), 1L);
        var checkOnA = byCode("b", JoinKind.LEFT, KeyJoinValidation.CHECK, managerCode(A));
        var trustOnA = byCode("b", JoinKind.LEFT, KeyJoinValidation.TRUST, managerCode(A));
        var onInner = byId("b", JoinKind.LEFT, managerId(A_INNER));
        var innerOnInner = byId("b", JoinKind.INNER, managerId(A_INNER));
        return Stream.of(
                shape("LEFT by id", "", "a", A, List.of(A)),
                shape("LEFT by a TRUST key", "", "a", A_TRUST, List.of(A_TRUST)),
                shape("LEFT by a CHECK key", "a", "a", A_CHECK, List.of(A_CHECK)),
                shape("INNER", "a", "a", A_INNER, List.of(A_INNER)),
                shape("LEFT with a when on the root", "", "a", whenOnRoot, List.of(whenOnRoot)),
                shape("LEFT with a when on a to-one", "b", "b", whenOnRegion, List.of(whenOnRegion)),
                shape("LEFT anchored on a to-one", "a", "a", A_ON_REGION, List.of(A_ON_REGION)),
                new Shape("LEFT with a joinFilter", List.of(A), A, A, "a", "a"),
                shape("two on the root", "", "b", B_ON_ROOT, List.of(A, B_ON_ROOT)),
                shape("two on the root, the first read", "", "a", A, List.of(A, B_ON_ROOT)),
                shape("LEFT on LEFT", "", "a b", B_ON_A, List.of(A, B_ON_A)),
                shape("LEFT on LEFT, the anchor read", "", "a", A, List.of(A, B_ON_A)),
                shape("a TRUST key on LEFT", "", "a b", trustOnA, List.of(A, trustOnA)),
                shape("a CHECK key on LEFT", "a b", "a b", checkOnA, List.of(A, checkOnA)),
                new Shape("a joinFilter on LEFT on LEFT", List.of(A, B_ON_A), B_ON_A, A, "a b", "a b"),
                shape("LEFT whose when reads a LEFT", "", "a b", B_ON_ROOT,
                        List.of(A, B_ON_ROOT.when(typeOfA, "REP"))),
                shape("LEFT anchored on a to-one of a LEFT", "a b", "a b", A,
                        List.of(A, byId("b", JoinKind.LEFT, leadOfA))),
                shape("LEFT on INNER", "a", "a b", onInner, List.of(A_INNER, onInner)),
                shape("INNER on INNER", "a b", "a b", A_INNER, List.of(A_INNER, innerOnInner)),
                shape("LEFT on LEFT on LEFT", "", "a b c", C_ON_B, List.of(A, B_ON_A, C_ON_B)),
                shape("LEFT on LEFT on LEFT, the middle read", "", "a b", B_ON_A, List.of(A, B_ON_A, C_ON_B)));
    }

    /** One place of a statement that reads {@code target}, or none. */
    private record Reader(String label, boolean reads, ReadBy by) {}

    private interface ReadBy {
        ModelQuery.Builder<Invoice, Long, View> read(ModelQuery.Builder<Invoice, Long, View> query,
                EntityJoin<View, Rep> target);
    }

    private static Reader where(String label, BiFunction<Filters<View>,
            ColumnField<View, Rep, String>, Filters<View>> filter) {
        return new Reader(label, true, (query, target) -> query.where(f -> filter.apply(f, name(target))));
    }

    private static Reader selecting(String label,
            Function<EntityJoin<View, Rep>, SelectField<View, ?>> field) {
        return new Reader(label, true, (query, target) -> query.select(SelectSet.of(ID, field.apply(target))));
    }

    /** The readers {@code shape} admits. */
    private static List<Reader> readers(Shape shape) {
        return readers().stream().filter(reader -> shape.filtered() != shape.target()
                || !REFUSED_ON_A_FILTERED_JOIN.contains(reader.label())).toList();
    }

    private static List<Reader> readers() {
        ColumnField<Keys, Line, Long> lineId =
                ColumnField.of(Keys.class, TableField.root(Line.class), "id", Long.class);
        return List.of(
                new Reader("nothing", false, (query, target) -> query),
                new Reader("only the root and a to-many filter", false,
                        (query, target) -> query.orderBy(ID.asc()).where(f -> f.eq(ITEM, "x").gt(ID, 1L))),
                selecting("a selected column", NeededEntityJoinsTest::name),
                selecting("an expression", target -> Expr.concat(name(target), "!")),
                selecting("a CASE condition", target -> Expr.cases(View.class, String.class)
                        .when(f -> f.eq(name(target), "x"), REP_CODE).otherwise("none")),
                selecting("a CASE over an empty in", target -> Expr.cases(View.class, String.class)
                        .when(f -> f.in(name(target), List.of()), REP_CODE).otherwise("none")),
                selecting("a CASE over an empty notIn", target -> Expr.cases(View.class, String.class)
                        .when(f -> f.notIn(name(target), List.of()), REP_CODE).otherwise("none")),
                selecting("a window partition", target -> WindowField.of(View.class, WindowFunction.ROW_NUMBER,
                        Long.class, null, List.of(name(target)), List.of(ID.asc()), WindowFrame.NONE)),
                selecting("a window order", target -> WindowField.of(View.class, WindowFunction.ROW_NUMBER,
                        Long.class, null, List.of(), List.of(name(target).asc()), WindowFrame.NONE)),
                selecting("a LEFT to-one below", target -> teamName(target, JoinType.LEFT)),
                selecting(INNER_BELOW, target -> teamName(target, JoinType.INNER)),
                new Reader("an order", true, (query, target) -> query.orderBy(name(target).asc())),
                where("a filter", (f, name) -> f.eq(name, "x")),
                where("an or", (f, name) -> f.or(o -> o.eq(ID, 1L), o -> o.eq(name, "x"))),
                where("a not", (f, name) -> f.not(n -> n.eq(name, "x"))),
                new Reader(EXISTS_BELOW, true, (query, target) -> query.where(
                        f -> f.exists(team(target, JoinType.LEFT),
                                inner -> inner.eq(teamName(target, JoinType.LEFT), "x")))),
                where("a predicate of its own inside an exists", (f, name) -> f.exists(LINES,
                        inner -> inner.add((joins, cb) -> cb.equal(name.path(joins), "x")))),
                where("an in over a sub-select", (f, name) -> f.in(name,
                        SubSelect.of(ColumnField.of(Keys.class, lineId.table(), "item", String.class)))),
                where("a filter beside a to-many one", (f, name) -> f.eq(ITEM, "x").eq(name, "x")),
                where("an or with a to-many filter", (f, name) -> f.or(o -> o.eq(ITEM, "x"), o -> o.eq(name, "x"))),
                new Reader("a filter on a to-one below", true,
                        (query, target) -> query.where(f -> f.eq(teamName(target, JoinType.LEFT), "x"))),
                new Reader("a group key", true,
                        (query, target) -> query.select(SelectSet.of(name(target))).groupBy(name(target))),
                new Reader("an aggregate", true, (query, target) -> query
                        .select(SelectSet.of(REP_CODE, Agg.max(name(target)))).groupBy(REP_CODE)),
                new Reader("a count of the joined table", true, (query, target) -> query
                        .select(SelectSet.of(REP_CODE, Agg.<View>count(target.root()))).groupBy(REP_CODE)),
                new Reader("a having", true, (query, target) -> query.select(SelectSet.of(REP_CODE))
                        .groupBy(REP_CODE).having(h -> h.eq(Agg.max(name(target)), "x"))));
    }

    private static BuiltQuery<View> build(ModelQuery<Invoice, ?, View> query, Phase phase) {
        return query.buildQuery(factory.getCriteriaBuilder(), phase, options);
    }

    private static Set<String> needed(BuiltQuery<?> built) {
        return built.joins().neededEntityJoins().stream().map(JoinKey::alias).collect(Collectors.toSet());
    }

    private static Set<String> names(String joined) {
        return joined.isEmpty() ? Set.of() : Set.copyOf(Arrays.asList(joined.split(" ")));
    }

    private static Set<String> needed(ModelQuery<Invoice, ?, View> query) {
        return needed(build(query, Phase.MODEL));
    }

    @ParameterizedTest
    @MethodSource("shapes")
    void ac_src_93_a_build_learns_the_entity_joins_its_statement_needs(Shape shape) {
        for (Reader reader : readers(shape)) {
            var query = reader.by().read(shape.on(base()), shape.target()).build();
            var expected = names(reader.reads() ? shape.read() : shape.unread());
            for (Phase phase : query.primaryKey().isPresent() ? List.of(Phase.values()) : List.of(Phase.MODEL)) {
                assertThat(needed(build(query, phase))).as("%s, %s, %s", shape, reader.label(), phase)
                        .isEqualTo(expected);
            }
        }
    }

    @ParameterizedTest
    @MethodSource("shapes")
    void ac_src_93_what_the_executor_reads_after_the_build_is_needed(Shape shape) {
        for (Reader reader : readers(shape)) {
            var query = reader.by().read(shape.on(base()), shape.target()).build();
            var built = build(query, Phase.MODEL);
            var later = new ArrayList<SelectField<?, ?>>(built.selection().fields());
            query.orderBy().forEach(order -> later.add(order.column()));
            later.addAll(query.groupBy());
            query.primaryKey().ifPresent(key -> later.addAll(key.columns()));
            later.forEach(field -> field.expression(built.joins()));
            // As the executor's to-many checks walk a selection: a column or an expression's columns, rendered or not.
            for (SelectField<?, ?> field : built.selection().fields()) {
                if (field instanceof ColumnField<?, ?, ?> column) {
                    column.path(built.joins());
                } else if (field instanceof ExpressionField<?, ?> expression) {
                    expression.columns().forEach(column -> column.path(built.joins()));
                }
            }
            assertThat(built.joins().neededEntityJoins()).as("%s, %s", shape, reader.label())
                    .containsAll(built.joins().entityJoinReads());
        }
    }

    @Test
    void ac_src_95_count_drops_plain_fields_even_when_the_selection_becomes_empty() {
        var name = name(B_ON_A);
        var query = ModelQuery.builder(ROOT, row -> new View(null)).joinEntity(A).joinEntity(B_ON_A)
                .select(SelectSet.of(name)).orderBy(name.asc()).build();
        var count = query.buildCount(factory.getCriteriaBuilder(), options);
        assertThat(count.selection().fields()).isEmpty();
        assertThat(count.query().getOrderList()).isEmpty();
        assertThat(needed(count)).isEmpty();
        assertThat(needed(query)).containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void ac_src_95_count_keeps_the_key_and_the_joins_its_remaining_fields_declare() {
        var name = name(A);
        var expression = Expr.cases(View.class, String.class)
                .when(f -> f.in(name, List.of()), REP_CODE).otherwise("none");
        var query = base().joinEntity(A).joinEntity(B_ON_A).select(SelectSet.of(expression, name(B_ON_A)))
                .orderBy(name.asc(), ID.asc()).build();
        var count = query.buildCount(factory.getCriteriaBuilder(), options);
        assertThat(count.selection().fields()).containsExactly(expression, ID);
        assertThat(count.query().getOrderList()).hasSize(1);
        assertThat(needed(count)).containsExactly("a");
        name.path(count.joins());
    }

    @Test
    void ac_src_96_a_generic_superclass_id_preserves_the_content_type_check() {
        // Both Hibernate lines expose the inherited K as Object, even for Node extends Identified<Long>.
        var id = ColumnField.of(View.class, PARENT, "id", Long.class);
        var query = ModelQuery.builder(NODES, r -> new View(r.get(id))).select(SelectSet.of(id)).build();
        var cb = factory.getCriteriaBuilder();
        assertThatThrownBy(() -> query.buildQuery(cb, Phase.MODEL, options))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        refused -> assertThat(refused.code()).isEqualTo(MqCode.MQ1001));
        assertThatThrownBy(() -> query.buildCount(cb, options))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        refused -> assertThat(refused.code()).isEqualTo(MqCode.MQ1001));
    }

    @Test
    void ac_src_96_a_shared_definition_uses_each_builds_metamodel_concurrently() throws Exception {
        try (var other = new Configuration().addAnnotatedClass(Node.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:needed-other")
                .buildSessionFactory()) {
            var start = new CyclicBarrier(2);
            var pool = Executors.newFixedThreadPool(2);
            try {
                var builds = List.of(factory, other).stream().map(sf -> pool.submit(() -> {
                    var cb = sf.getCriteriaBuilder();
                    var rendering = RenderOptions.portable().withMetamodel(sf.getMetamodel());
                    start.await(10, TimeUnit.SECONDS);
                    var count = NODE_QUERY.buildCount(cb, rendering);
                    assertThat(count.selection().fields()).isEmpty();
                    assertThat(count.query().getRoots()).singleElement().satisfies(root -> {
                        assertThat(root.getModel()).isSameAs(sf.getMetamodel().entity(Node.class));
                        assertThat(root.getJoins()).isEmpty();
                    });
                    assertThat(NODE_QUERY.buildQuery(cb, Phase.MODEL, rendering).joins().root().getJoins()).hasSize(1);
                    return null;
                })).toList();
                for (var build : builds) {
                    build.get(20, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void ac_src_96_a_superclass_path_can_leave_a_subclass_count() {
        var query = ModelQuery.builder(TableField.root(CreditNote.class), row -> new View(null))
                .select(SelectSet.of(REGION_REP_ID)).build();
        var count = query.buildCount(factory.getCriteriaBuilder(), options);
        assertThat(count.selection().fields()).isEmpty();
        assertThat(count.joins().root().getJoins()).isEmpty();
    }

    @Test
    void ac_src_96_aliases_conditions_and_association_leaves_keep_their_reads() {
        var alias = REGION.as("x");
        var below = TableField.<Region, Region>join(alias, "parent", JoinType.LEFT);
        for (var column : List.of(REGION_REP_ID.withTable(View.class, alias),
                REGION_REP_ID.withTable(View.class, below), ColumnField.of(View.class, REGION, "parent", Long.class))) {
            var query = ModelQuery.builder(ROOT, row -> new View(null)).select(SelectSet.of(column)).build();
            assertThat(query.buildCount(factory.getCriteriaBuilder(), options).selection().fields())
                    .containsExactly(column);
        }
    }

    @Test
    void ac_src_96_only_left_to_ones_leave_the_count_even_without_entity_joins() {
        var query = ModelQuery.builder(ROOT, row -> new View(null)).select(SelectSet.of(REGION_REP_ID))
                .orderBy(REGION_REP_ID.asc()).build();
        var count = query.buildCount(factory.getCriteriaBuilder(), RenderOptions.portable());
        assertThat(count.selection().fields()).isEmpty();
        assertThat(count.query().getOrderList()).isEmpty();
        assertThat(count.query().getRoots()).singleElement().satisfies(root -> assertThat(root.getJoins()).isEmpty());
        assertThat(build(query, Phase.MODEL).joins().root().getJoins()).hasSize(1);
    }

    @Test
    void ac_src_96_a_custom_predicate_keeps_an_order_only_path_in_one_build() {
        var builds = new ArrayList<JoinContext>();
        var query = base().orderBy(REGION_REP_ID.asc()).where(f -> f.add((joins, cb) -> {
            if (joins.statement() instanceof CriteriaQuery<?>) {
                builds.add(joins);
            }
            return cb.conjunction();
        })).build();
        assertThat(builds).isEmpty();
        var count = query.buildCount(factory.getCriteriaBuilder(), RenderOptions.portable());
        assertThat(builds).containsExactly(count.joins());
        assertThat(count.selection().fields()).contains(REGION_REP_ID);
        assertThat(count.query().getOrderList()).hasSize(1);
        assertThat(count.joins().root().getJoins()).hasSize(1);
    }

    @Test
    void ac_src_96_nested_custom_predicates_keep_paths_but_not_direct_entity_columns() {
        var team = teamName(A, JoinType.LEFT);
        var selected = base().joinEntity(A).joinEntity(B_ON_A)
                .select(SelectSet.of(REGION_REP_ID, team, name(B_ON_A)));
        UnaryOperator<Filters<View>> custom = f -> f.add("custom", (joins, cb) -> cb.conjunction());
        var sub = SubSelect.of(ID).where(custom);
        for (var query : List.of(selected.where(f -> f.not(custom)).build(),
                selected.where(f -> f.exists(LINES, custom)).build(), selected.where(f -> f.in(ID, sub)).build())) {
            var count = query.buildCount(factory.getCriteriaBuilder(), options);
            assertThat(count.selection().fields()).containsExactly(REGION_REP_ID, team, ID);
            assertThat(needed(count)).containsExactly("a");
        }
    }

    @Test
    void ac_src_96_an_isolated_predicate_cannot_inspect_the_outer_joins() {
        var query = base().select(SelectSet.of(REGION_REP_ID))
                .where(f -> f.isolated("isolated", ROOT, (root, cb) -> cb.conjunction())).build();
        var count = query.buildCount(factory.getCriteriaBuilder(), options);
        assertThat(count.selection().fields()).containsExactly(ID);
        assertThat(count.joins().root().getJoins()).isEmpty();
    }

    @Test
    void ac_src_96_a_collection_anywhere_in_a_left_path_keeps_the_path_and_order() {
        TableField<Line, Invoice> invoice = TableField.join(LINES, "invoice", JoinType.LEFT);
        var number = ColumnField.of(View.class, invoice, "repId", Long.class).named("lineRep");
        var query = base().joinEntity(A).select(SelectSet.of(REGION_REP_ID, ITEM, teamName(A, JoinType.LEFT)))
                .orderBy(number.asc(), REGION_REP_ID.asc()).build();
        var portable = RenderOptions.portable().withEntityJoinRenderer(
                new HibernateProviderSupport().entityJoins().orElseThrow());
        for (var rendering : List.of(portable, options)) {
            var count = query.buildCount(factory.getCriteriaBuilder(), rendering);
            assertThat(needed(count)).isEmpty();
            assertThat(count.selection().fields()).containsExactly(ITEM, ID, number);
            assertThat(count.query().getOrderList()).hasSize(1);
            assertThat(count.joins().root().getJoins()).singleElement().satisfies(join -> {
                assertThat(join.getAttribute().getName()).isEqualTo("lines");
                assertThat(join.getJoins()).hasSize(1);
            });
        }
    }

    @Test
    void ac_src_96_a_collection_below_a_to_one_keeps_both_steps() {
        TableField<Region, Invoice> invoices = TableField.join(REGION, "invoices", JoinType.LEFT);
        var number = ColumnField.of(View.class, invoices, "repId", Long.class);
        var query = base().select(SelectSet.of(number)).build();
        var count = query.buildCount(factory.getCriteriaBuilder(), RenderOptions.portable());
        assertThat(count.selection().fields()).containsExactly(number, ID);
        assertThat(count.joins().root().getJoins()).singleElement().satisfies(region ->
                assertThat(region.getJoins()).singleElement().satisfies(join ->
                        assertThat(join.getAttribute().getName()).isEqualTo("invoices")));
    }

    @Test
    void ac_src_96_inner_or_right_steps_and_ineligible_entity_joins_keep_their_left_descendants() {
        for (var type : List.of(JoinType.INNER, JoinType.RIGHT)) {
            TableField<Invoice, Region> other = TableField.join(ROOT, "region", type);
            TableField<Region, Region> parent = TableField.join(other, "parent", JoinType.LEFT);
            var id = ColumnField.of(View.class, parent, "id", Long.class).named("otherId");
            var query = base().select(SelectSet.of(REGION_REP_ID, id, teamName(A_INNER, JoinType.LEFT)))
                    .joinEntity(A_INNER).build();
            var count = query.buildCount(factory.getCriteriaBuilder(), options);
            assertThat(needed(count)).containsExactly("a");
            var fields = count.selection().fields();
            var joins = count.joins().root().getJoins();
            assertThat(joins).anyMatch(join -> join.getJoinType() == type);
            if (type == JoinType.RIGHT) {
                assertThat(fields).containsExactly(REGION_REP_ID, id, teamName(A_INNER, JoinType.LEFT), ID);
                assertThat(joins).anyMatch(join -> join.getJoinType() == JoinType.LEFT);
            } else {
                assertThat(fields).containsExactly(id, teamName(A_INNER, JoinType.LEFT), ID);
                assertThat(joins).noneMatch(join -> join.getJoinType() == JoinType.LEFT);
            }
        }
    }

    @Test
    void ac_src_96_only_an_active_join_filter_keeps_the_left_path() {
        TableField<Region, Region> parent = TableField.join(REGION, "parent", JoinType.LEFT);
        var id = ColumnField.of(View.class, parent, "id", Long.class).named("parentId");
        for (var value : List.of(Optional.of(1L), Optional.<Long>empty())) {
            var query = base().select(SelectSet.of(id))
                    .joinFilter(REGION, f -> f.eq(REGION_REP_ID, value)).build();
            var count = query.buildCount(factory.getCriteriaBuilder(), options);
            assertThat(count.joins().root().getJoins()).hasSize(value.isPresent() ? 1 : 0);
            assertThat(count.selection().fields().contains(id)).isEqualTo(value.isPresent());
        }
    }

    @Test
    void ac_src_96_the_definition_gates_apply_without_an_entity_join() {
        var treated = ColumnField.of(View.class, ROOT.treat(CreditNote.class), "reason", String.class);
        var sourceId = ColumnField.of(Keys.class, ROOT, "id", Long.class).named("id");
        var source = SourceQuery.builder(Keys.class, ROOT, SelectSet.of(sourceId), PrimaryKey.of(sourceId)).build();
        SourceJoin<View, Keys> keys = SourceJoin.of("keys", Keys.class, JoinKind.LEFT,
                List.of(SourceJoin.on(ID, sourceId)));
        var selected = SelectSet.of(REGION_REP_ID);
        var queries = List.of(
                base().select(selected).customize((spec, ctx, criteria, cb, phase) -> { }).build(),
                base().select(selected).lock(RowLock.exclusive()).build(),
                base().select(selected).joinSource(keys, source).build(),
                base().select(SelectSet.of(REGION_REP_ID, treated)).build(),
                ModelQuery.builder(ROOT, row -> new View(null)).select(selected).groupBy(REGION_REP_ID).build());
        for (var query : queries) {
            var count = query.buildCount(factory.getCriteriaBuilder(), options);
            assertThat(count.selection().fields()).contains(REGION_REP_ID);
            assertThat(count.joins().root().getJoins()).anyMatch(join -> Region.class.equals(join.getJavaType()));
        }
    }

    @Test
    void ac_src_96_a_window_keeps_its_left_path_even_when_the_plain_column_leaves() {
        var window = WindowField.of(View.class, WindowFunction.ROW_NUMBER,
                Long.class, null, List.of(REGION_REP_ID), List.of(ID.asc()), WindowFrame.NONE);
        var query = base().select(SelectSet.of(REGION_REP_ID, window)).build();
        var count = query.buildCount(factory.getCriteriaBuilder(), options);
        assertThat(count.selection().fields()).containsExactly(window, ID);
        assertThat(count.joins().root().getJoins()).hasSize(1);
    }

    @Test
    void ac_src_94_only_the_customized_statement_keeps_the_unread_chain() {
        var query = base().joinEntity(A).joinEntity(B_ON_A);
        var reduced = build(query.build(), Phase.MODEL);
        assertThat(needed(reduced)).isEmpty();
        assertThat(((SqmFrom<?, ?>) reduced.joins().root()).getSqmJoins()).isEmpty();

        var built = build(query.customize((spec, ctx, criteria, cb, phase) -> { }).build(), Phase.MODEL);
        var root = built.joins().root();
        for (EntityJoin<View, Rep> join : List.of(A, B_ON_A)) {
            assertThat(built.joins().joinedEntity(join.root().key(), "test")).isNotSameAs(root);
        }
        assertThat(((SqmFrom<?, ?>) root).getSqmJoins()).hasSize(2);
    }

    @Test
    void ac_src_94_only_an_omission_rebuilds_and_a_new_read_names_the_model_and_join() {
        var builds = new ArrayList<JoinContext>();
        var query = base().joinEntity(A).where(f -> f.add((joins, cb) -> {
            if (joins.statement() instanceof CriteriaQuery<?>) {
                builds.add(joins);
                return cb.equal(name(A).path(joins), "x");
            }
            return cb.conjunction();
        })).build();
        assertThat(build(query, Phase.MODEL).joins()).isSameAs(builds.get(0));
        assertThat(builds).hasSize(1);

        builds.clear();
        var enumerated = new ArrayList<Integer>();
        var changing = base().joinEntity(A).where(f -> f.add((joins, cb) -> {
            if (joins.statement() instanceof CriteriaQuery<?>) {
                enumerated.add(((SqmFrom<?, ?>) joins.root()).getSqmJoins().size());
                builds.add(joins);
                if (builds.size() == 2) {
                    return cb.equal(name(A).path(joins), "x");
                }
            }
            return cb.conjunction();
        })).build();
        assertThatThrownBy(() -> build(changing, Phase.MODEL)).isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("View: read omitted entity join 'a'");
        assertThat(enumerated).containsExactly(1, 0);
    }

    @Test
    void ac_src_94_a_read_only_in_the_first_build_keeps_its_join() {
        var builds = new ArrayList<JoinContext>();
        var query = base().joinEntity(A).joinEntity(B_ON_A).where(f -> f.add((joins, cb) -> {
            if (joins.statement() instanceof CriteriaQuery<?>) {
                builds.add(joins);
                if (builds.size() == 1) {
                    return cb.equal(name(A).path(joins), "x");
                }
            }
            return cb.conjunction();
        })).build();
        var built = build(query, Phase.MODEL);
        assertThat(builds).hasSize(2);
        assertThat(built.joins()).isSameAs(builds.get(1)).isNotSameAs(builds.get(0));
        assertThat(needed(built)).containsExactly("a");
    }

    @Test
    void ac_src_94_without_a_metamodel_the_rebuilt_statement_still_audits_every_trusted_key_once() {
        var second = byCode("second", JoinKind.LEFT, KeyJoinValidation.TRUST, REP_CODE);
        var query = base().joinEntity(A_TRUST).joinEntity(second).select(SelectSet.of(ID, name(second))).build();
        var portable = RenderOptions.portable().withEntityJoinRenderer(
                new HibernateProviderSupport().entityJoins().orElseThrow());
        for (var rendering : List.of(portable, options)) {
            var built = query.buildQuery(factory.getCriteriaBuilder(), Phase.MODEL, rendering);
            assertThat(needed(built)).containsExactly("second");
            assertThat(built.trustedKeys()).extracting(key -> key.join().name()).containsExactly("a", "second");
        }
    }

    @Test
    void ac_src_93_a_to_many_below_an_entity_join_stays_refused() {
        var item = ColumnField.of(View.class, TableField.join(A.root(), "lines", JoinType.LEFT), "item", String.class);
        var query = base().joinEntity(A).select(SelectSet.of(ID, item)).build();

        assertThatThrownBy(() -> build(query, Phase.MODEL)).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                refused -> assertThat(refused.code()).isEqualTo(MqCode.MQ1911));
        assertThatThrownBy(() -> query.buildCount(factory.getCriteriaBuilder(), options))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        refused -> assertThat(refused.code()).isEqualTo(MqCode.MQ1911));
    }

    @Test
    void ac_src_93_the_readers_left_out_for_a_filtered_join_are_refused() {
        var refused = readers().stream().filter(reader -> REFUSED_ON_A_FILTERED_JOIN.contains(reader.label())).toList();
        assertThat(refused).hasSize(2);
        for (Reader reader : refused) {
            var query = reader.by().read(base().joinEntity(A).joinFilter(A, f -> f.eq(name(A), "n")), A);
            assertThatThrownBy(() -> build(query.build(), Phase.MODEL)).as(reader.label())
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1912));
        }
    }

    /** So a joinFilter term, which renders while its join is made, never reads another entity join. */
    @Test
    void ac_src_93_a_join_filter_that_reads_another_entity_join_stays_refused() {
        var query = base().joinEntity(A).joinEntity(B_ON_ROOT).joinFilter(B_ON_ROOT, f -> f.eq(name(A), "x"));

        assertThatThrownBy(query::build).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                refused -> assertThat(refused.code()).isEqualTo(MqCode.MQ1912));
    }

    @Test
    void ac_src_93_an_all_skipped_join_filter_is_not_in_force() {
        assertThat(needed(base().joinEntity(A)
                .joinFilter(A, f -> f.eq(name(A), Optional.empty())).build())).isEmpty();
    }

    @Test
    void ac_src_93_a_customizer_a_lock_a_source_join_and_a_treat_each_keep_every_join() {
        ColumnField<Keys, Invoice, Long> sourceId =
                ColumnField.of(Keys.class, ROOT, "id", Long.class).named("id");
        var source = SourceQuery.builder(Keys.class, ROOT, SelectSet.of(sourceId), PrimaryKey.of(sourceId)).build();
        SourceJoin<View, Keys> keys = SourceJoin.of("keys", Keys.class, JoinKind.LEFT,
                List.of(SourceJoin.on(ID, sourceId)));
        var treated = ColumnField.of(View.class, ROOT.treat(CreditNote.class), "reason", String.class);
        UnaryOperator<ModelQuery.Builder<Invoice, Long, View>> joins =
                query -> query.joinEntity(A).joinEntity(B_ON_A);

        assertThat(needed(joins.apply(base()).build())).isEmpty();
        Map<String, ModelQuery.Builder<Invoice, Long, View>> gated = Map.of(
                "customizer", joins.apply(base()).customize((spec, ctx, criteria, cb, phase) -> { }),
                "lock", joins.apply(base()).lock(RowLock.exclusive()),
                "joined source", joins.apply(base()).joinSource(keys, source),
                "treat", joins.apply(base()).select(SelectSet.of(ID, treated)));
        assertSoftly(softly -> gated.forEach((gate, query) -> softly.assertThat(needed(query.build())).as(gate)
                .containsExactlyInAnyOrder("a", "b")));
        gated.forEach((gate, query) -> {
            var sql = new ArrayList<String>();
            StatementInspector inspector = statement -> {
                sql.add(statement);
                return statement;
            };
            try (var session = factory.withOptions().statementInspector(inspector).openSession()) {
                session.createQuery(build(query.build(), Phase.MODEL).query()).getResultList();
            }
            assertThat(sql).as(gate).singleElement().satisfies(statement ->
                    assertThat(statement.split("join NjRep ")).as(statement).hasSize(3));
        });
        assertThat(needed(joins.apply(base()).build().withLock(RowLock.shared()))).containsExactlyInAnyOrder("a", "b");
    }

    /** A query over a source, the fifth gate, binds no entity join at all. */
    @Test
    void ac_src_93_a_query_over_a_source_binds_no_entity_join() {
        ColumnField<Keys, Invoice, Long> innerId =
                ColumnField.of(Keys.class, ROOT, "id", Long.class).named("id");
        var source = SourceQuery.builder(Keys.class, ROOT, SelectSet.of(innerId), PrimaryKey.of(innerId)).build();
        TableField<Keys, Keys> root = TableField.source(Keys.class);
        ColumnField<View, Keys, Long> id = ColumnField.over(View.class, root, innerId);
        var query = ModelQuery.builder(root, row -> new View(row.get(id)), source).select(SelectSet.of(id))
                .joinEntity(byId("a", JoinKind.LEFT, id));

        assertThatThrownBy(query::build).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                refused -> assertThat(refused.code()).isEqualTo(MqCode.MQ1911));
    }

    @Test
    void ac_src_93_a_child_statement_and_a_root_id_count_keep_every_join() {
        var query = base().joinEntity(A).joinEntity(B_ON_A).build();
        var cb = factory.getCriteriaBuilder();

        assertThat(needed(query.buildQuery(cb, Phase.MODEL, options, Map.of(), REP_ID, null)))
                .containsExactlyInAnyOrder("a", "b");
        assertThat(needed(query.buildRootIdCount(cb, options))).containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void ac_src_93_a_second_build_of_a_definition_learns_anew() {
        var reads = new boolean[1];
        var query = base().joinEntity(A).joinEntity(B_ON_A)
                .where(f -> f.add((joins, cb) -> reads[0]
                        ? cb.equal(name(B_ON_A).path(joins), "x") : cb.equal(ID.path(joins), 1L))).build();

        assertThat(needed(query)).isEmpty();
        reads[0] = true;
        assertThat(needed(query)).containsExactlyInAnyOrder("a", "b");
        reads[0] = false;
        assertThat(needed(query)).isEmpty();
    }

    @Test
    void ac_src_93_only_a_join_resolved_through_its_column_is_read() {
        var resolving = base().joinEntity(A)
                .where(f -> f.add((joins, cb) -> cb.equal(name(A).path(joins), "x"))).build();
        assertThat(needed(resolving)).containsExactly("a");

        var found = new ArrayList<Object>();
        var walking = base().joinEntity(A).where(f -> f.add((joins, cb) -> {
            for (var join : ((SqmFrom<?, ?>) joins.root()).getSqmJoins()) {
                found.add(join.getJavaType());
            }
            return cb.equal(ID.path(joins), 1L);
        })).build();
        assertThat(needed(walking)).isEmpty();
        assertThat(found).contains(Rep.class);
    }

    @Test
    void ac_src_93_a_skipped_filter_value_leaves_the_join_unread() {
        for (var value : List.of(Optional.of("x"), Optional.<String>empty())) {
            assertThat(needed(base().joinEntity(A).where(f -> f.eq(name(A), value)).build()))
                    .isEqualTo(value.isPresent() ? Set.of("a") : Set.of());
        }
    }
}
