package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Predicate;
import java.io.Serializable;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;

/**
 * An {@code exists} on a to-one below an entity join asks whether the target is there (R-EXE-16, D-405), for every
 * form a target's id takes. Leaves 1 to 4 share a tenant: 1 has a target named {@code a}, 2 one named {@code b},
 * which an {@code on(...)} refuses, 3 none, though its foreign key holds the tenant, and 4 one with no name.
 */
class EntityJoinTargetIdTest {

    private static final TableField<Leaf, Leaf> LEAF = TableField.root(Leaf.class);
    private static final OrderedColumnField<Long, Leaf, Long> ID =
            ColumnField.of(Long.class, LEAF, "id", Long.class).named("id");
    private static final ColumnField<Single, Single, Long> SINGLE_ID =
            ColumnField.of(Single.class, TableField.root(Single.class), "id", Long.class);
    private static final EntityJoin<Long, Leaf> COPY =
            EntityJoin.of("copy", Leaf.class, JoinKind.LEFT, List.of(EntityJoin.on(ID, "id")));
    /** The leaf before, by id. */
    private static final EntityJoin<Long, Leaf> PREVIOUS = EntityJoin.of("copy", Leaf.class, JoinKind.LEFT,
            List.of(EntityJoin.on(ColumnField.of(Long.class, LEAF, "previousId", Long.class), "id")));

    /**
     * A to-one of {@link Leaf}, the native condition that its target {@code t} is the copy {@code c}'s, and the last
     * part of a composite id, or {@code null}.
     */
    private record Target(String attribute, String table, String match, String node) {}

    /** The SQL a test ran, in order. */
    private static final List<String> STATEMENTS = new ArrayList<>();

    private static final List<Target> TARGETS = List.of(
            new Target("single", "mq_tid_single", "t.id = c.single_id", null),
            new Target("linked", "mq_tid_single",
                    "t.id = (select l.single_id from mq_tid_leaf_single l where l.leaf_id = c.id)", null),
            new Target("embedded", "mq_tid_embedded", "t.account = c.tenant_id and t.node = c.node_id",
                    "key.node"),
            new Target("classed", "mq_tid_classed", "t.account = c.tenant_id and t.node = c.node_id", "node"),
            new Target("linkedEmbedded", "mq_tid_embedded", "exists (select 1 from mq_tid_leaf_embedded l "
                    + "where l.leaf_id = c.id and l.account = t.account and l.node = t.node)", "key.node"),
            new Target("derived", "mq_tid_derived", "t.owner_id = c.derived_id", null));

    /** The join's own condition, as an {@code on(...)} and as native SQL; none is the first. */
    private record On(String sql, BiFunction<From<?, Object>, CriteriaBuilder, Predicate> condition) {}

    /** The second refuses target {@code b}; the third holds for the NULL name an absent target reads too. */
    private static final List<On> CONDITIONS = List.of(new On("", null),
            new On(" and t.name = 'a'", (join, cb) -> cb.equal(join.get("name"), "a")),
            new On(" and t.name is null", (join, cb) -> cb.isNull(join.get("name"))));

    @TckTest
    void ac_exe_36_an_exists_asks_for_the_target_itself_whatever_its_id_is(TckDatabase db) throws SQLException {
        try (SessionFactory schema = schema(db)) {
            for (var target : TARGETS) {
                for (var on : CONDITIONS) {
                    var join = TableField.<Leaf, Object>join(COPY.root(), target.attribute(), INNER);
                    var path = on.condition() == null ? join : join.as("target").on(on.condition());
                    String exists = "exists (select 1 from " + target.table() + " t where " + target.match() + on.sql();
                    var name = ColumnField.of(Long.class, path, "name", String.class);
                    var where = new LinkedHashMap<String, UnaryOperator<Filters<Long>>>();
                    where.put(exists + ")", f -> f.exists(path));
                    where.put("not " + exists + ")", f -> f.not(n -> n.exists(path)));
                    where.put("(o.id = 3 or not " + exists + " and t.name = 'a'))",
                            f -> f.or(a -> a.eq(ID, 3L), b -> b.notExists(path, i -> i.eq(name, "a"))));
                    where.put("not " + exists + " and t.name = 'a') ", f -> f.not(n -> n.exists(path,
                            i -> i.exists(path, same -> same.eq(name, "a")))));
                    // An embeddable's attribute, and a part of the id, which a provider may read as the foreign key.
                    var label = ColumnField.of(Long.class, path, "info.label", String.class);
                    where.put("not " + exists + " and t.label = 'l2')",
                            f -> f.notExists(path, i -> i.eq(label, "l2")));
                    where.put("(o.id = 3 or " + exists + " and t.label = 'l2'))", f -> f.or(a -> a.eq(ID, 3L),
                            b -> b.exists(path, i -> i.exists(path, same -> same.eq(label, "l2")))));
                    if (target.node() != null) {
                        var node = ColumnField.of(Long.class, path, target.node(), Long.class);
                        where.put("not " + exists + " and t.node > 11)", f -> f.notExists(path, i -> i.gt(node, 11L)));
                    }
                    assertRows(db, schema, target, where);
                    // The same path, read by a sub-query over another root, with a term that NULL meets.
                    assertRows(db, schema, target, Map.of("not " + exists + " and t.name is null)",
                            f -> f.notExists(SubSelect.of(SINGLE_ID), (single, outer) -> single
                                    .gt(outer.column(ID), 0L).add((ctx, cb) -> cb.isNull(name.path(ctx))))));
                }
            }
        }
    }

    /**
     * A to-one join ignores an enabled filter of its target, unless the filter applies to a load by key, and so does
     * an {@code exists} from the query root: the target it hides is there below an entity join too.
     */
    @TckTest
    void ac_exe_36_an_enabled_filter_of_the_target_changes_no_exists(TckDatabase db) {
        try (SessionFactory schema = schema(db)) {
            for (var attribute : List.of("single", "linked")) {
                var below = TableField.<Leaf, Single>join(COPY.root(), attribute, INNER);
                var own = TableField.<Leaf, Single>join(LEAF, attribute, INNER);
                for (var column : List.of("id", "name", "info.label")) {
                    assertThat(filtered(schema, COPY, f -> notNull(f, below, column))).as(column)
                            .isEqualTo(filtered(schema, COPY, f -> notNull(f, own, column)))
                            .hasSize(column.equals("name") ? 2 : 3);
                    assertThat(filtered(schema, COPY, f -> f.not(n -> notNull(n, below, column)))).as(column)
                            .isEqualTo(filtered(schema, COPY, f -> f.not(n -> notNull(n, own, column))))
                            .contains(3L);
                }
                assertThat(filtered(schema, COPY, f -> f.exists(below))).containsExactly(1L, 2L, 4L);
                assertThat(filtered(schema, COPY, f -> f.not(n -> n.exists(below)))).containsExactly(3L);
            }
            // One that does apply to a load by key hides the target from both.
            for (var from : List.of(COPY.root(), LEAF)) {
                var path = TableField.<Leaf, Embedded>join(from, "linkedEmbedded", INNER);
                assertThat(filtered(schema, COPY, f -> notNull(f, path, "info.label"), "embeddedLoaded"))
                        .containsExactly(2L, 4L);
            }
        }
    }

    /** A copy that an enabled filter of its own entity hides is absent, for the join and the {@code exists} alike. */
    @TckTest
    void ac_exe_36_an_enabled_filter_of_the_copy_leaves_it_absent(TckDatabase db) {
        try (SessionFactory schema = schema(db)) {
            // Leaf 2 is hidden, so leaf 3's copy is absent; leaf 1 has none.
            var single = TableField.<Leaf, Single>join(PREVIOUS.root(), "single", INNER);
            var info = TableField.<Leaf, Info>join(PREVIOUS.root(), "info", INNER);
            for (var column : List.of("name", "info.label")) {
                assertThat(filtered(schema, PREVIOUS, f -> notNull(f, single, column), "leafVisible")).as(column)
                        .isEmpty();
                assertThat(filtered(schema, PREVIOUS, f -> f.not(n -> notNull(n, single, column)), "leafVisible"))
                        .as(column).containsExactly(1L, 3L, 4L);
            }
            assertThat(filtered(schema, PREVIOUS, f -> f.exists(info, i -> i.eq(
                    ColumnField.of(Long.class, info, "label", String.class), "leaf")), "leafVisible"))
                    .containsExactly(4L);
        }
    }

    private static Filters<Long> notNull(Filters<Long> filters, TableField<Leaf, ?> path, String attribute) {
        Class<?> type = attribute.equals("id") ? Long.class : String.class;
        return filters.exists(path, i -> i.isNotNull(ColumnField.of(Long.class, path, attribute, type)));
    }

    /** The ids {@code where} keeps with {@code enabled}, or the target's filter, enabled on the session. */
    private static List<Long> filtered(SessionFactory schema, EntityJoin<Long, Leaf> join,
            UnaryOperator<Filters<Long>> where, String... enabled) {
        var query = ModelQuery.builder(LEAF, row -> row.get(ID)).select(SelectSet.of(ID))
                .primaryKey(PrimaryKey.of(ID)).joinEntity(join).where(where).orderBy(ID.asc()).build();
        return schema.fromSession(em -> {
            List.of(enabled.length == 0 ? new String[] {"singleVisible"} : enabled).forEach(em::enableFilter);
            return ModelQueryExecutor.create(em, Leaf.class, ModelQueryConfig.defaults())
                    .list(query, Limit.unlimited());
        });
    }

    /**
     * Compares each filter's rows with those of its native condition, and checks that its SQL asks for the joined
     * target itself, by its alias, rather than for the foreign key.
     */
    private static void assertRows(TckDatabase db, SessionFactory schema, Target target,
            Map<String, UnaryOperator<Filters<Long>>> cases) throws SQLException {
        for (var each : cases.entrySet()) {
            var query = ModelQuery.builder(LEAF, row -> row.get(ID)).select(SelectSet.of(ID))
                    .primaryKey(PrimaryKey.of(ID)).joinEntity(COPY).where(each.getValue()).orderBy(ID.asc()).build();
            var rows = new ArrayList<String>();
            STATEMENTS.clear();
            schema.inSession(em -> ModelQueryExecutor.create(em, Leaf.class, ModelQueryConfig.defaults())
                    .list(query, Limit.unlimited()).forEach(id -> rows.add(String.valueOf(id))));

            String sql = STATEMENTS.get(STATEMENTS.size() - 1);
            assertThat(rows).as("%s%n%s", each.getKey(), sql).containsExactlyElementsOf(SourceJoinExecutionTest.rows(db,
                    "select o.id from mq_tid_leaf o left join mq_tid_leaf c on c.id = o.id where " + each.getKey()
                            + " order by o.id"));
            var alias = Pattern.compile("left join " + target.table() + " (\\w+) ").matcher(sql);
            assertThat(alias.find()).as(sql).isTrue();
            assertThat(sql).containsPattern("where %s\\.\\w+ is not null".formatted(alias.group(1)));
        }
    }

    private static Configuration configuration() {
        Configuration configuration = new Configuration();
        List.of(Leaf.class, Single.class, Embedded.class, Classed.class, Derived.class)
                .forEach(configuration::addAnnotatedClass);
        return configuration;
    }

    private static SessionFactory schema(TckDatabase db) {
        SessionFactory factory = configuration().setProperty(AvailableSettings.JAKARTA_JDBC_URL, db.jdbcUrl())
                .setProperty(AvailableSettings.JAKARTA_JDBC_USER, db.username())
                .setProperty(AvailableSettings.JAKARTA_JDBC_PASSWORD, db.password())
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop")
                .setStatementInspector(sql -> {
                    STATEMENTS.add(sql);
                    return sql;
                }).buildSessionFactory();
        factory.inTransaction(EntityJoinTargetIdTest::insertRows);
        return factory;
    }

    private static void insertRows(EntityManager em) {
        for (long id = 1; id <= 4; id++) {
            Leaf leaf = new Leaf();
            leaf.id = id;
            leaf.previousId = id - 1;
            leaf.info.label = "leaf";
            leaf.tenantId = 7;
            if (id != 3) {
                String name = id == 1 ? "a" : id == 2 ? "b" : null;
                Single single = new Single();
                single.id = id + 10;
                single.name = name;
                single.info.label = "l" + id;
                em.persist(single);
                Embedded embedded = new Embedded();
                embedded.key = new Key(7, id + 10);
                embedded.name = name;
                embedded.info.label = "l" + id;
                em.persist(embedded);
                Classed classed = new Classed();
                classed.account = 7;
                classed.node = id + 10;
                classed.name = name;
                classed.info.label = "l" + id;
                em.persist(classed);
                Derived derived = new Derived();
                derived.owner = single;
                derived.name = name;
                derived.info.label = "l" + id;
                em.persist(derived);
                leaf.nodeId = id + 10;
                leaf.single = single;
                leaf.linked = single;
                leaf.linkedEmbedded = embedded;
                leaf.derived = derived;
            }
            em.persist(leaf);
        }
    }

    @Entity(name = "TidLeaf")
    @Table(name = "mq_tid_leaf")
    @FilterDef(name = "leafVisible")
    @Filter(name = "leafVisible", condition = "id <> 2")
    static class Leaf {
        @Id
        Long id;

        @Column(name = "previous_id")
        Long previousId;

        Info info = new Info();

        @Column(name = "tenant_id")
        Integer tenantId;

        @Column(name = "node_id")
        Long nodeId;

        @ManyToOne
        Single single;

        @ManyToOne
        @JoinTable(name = "mq_tid_leaf_single", joinColumns = @JoinColumn(name = "leaf_id"),
                inverseJoinColumns = @JoinColumn(name = "single_id"))
        Single linked;

        @ManyToOne
        @JoinColumns({
            @JoinColumn(name = "tenant_id", referencedColumnName = "account", insertable = false, updatable = false),
            @JoinColumn(name = "node_id", referencedColumnName = "node", insertable = false, updatable = false)
        })
        Embedded embedded;

        @ManyToOne
        @JoinColumns({
            @JoinColumn(name = "tenant_id", referencedColumnName = "account", insertable = false, updatable = false),
            @JoinColumn(name = "node_id", referencedColumnName = "node", insertable = false, updatable = false)
        })
        Classed classed;

        @ManyToOne
        @JoinTable(name = "mq_tid_leaf_embedded", joinColumns = @JoinColumn(name = "leaf_id"),
                inverseJoinColumns = {
                    @JoinColumn(name = "account", referencedColumnName = "account"),
                    @JoinColumn(name = "node", referencedColumnName = "node")
                })
        Embedded linkedEmbedded;

        @ManyToOne
        @JoinColumn(name = "derived_id")
        Derived derived;
    }

    @Entity(name = "TidSingle")
    @Table(name = "mq_tid_single")
    @FilterDef(name = "singleVisible")
    @Filter(name = "singleVisible", condition = "id <> 11")
    static class Single {
        @Id
        Long id;

        String name;

        Info info = new Info();
    }

    /** Its {@code account} sorts first, and is the leaf's own tenant in the foreign key. */
    @Embeddable
    static class Key implements Serializable {
        Integer account;
        Long node;

        Key() {}

        Key(Integer account, Long node) {
            this.account = account;
            this.node = node;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key other && Objects.equals(account, other.account) && Objects.equals(node, other.node);
        }

        @Override
        public int hashCode() {
            return Objects.hash(account, node);
        }
    }

    /** A value of the target that is no part of its id. */
    @Embeddable
    static class Info implements Serializable {
        String label;
    }

    @Entity(name = "TidEmbedded")
    @Table(name = "mq_tid_embedded")
    @FilterDef(name = "embeddedLoaded", applyToLoadByKey = true)
    @Filter(name = "embeddedLoaded", condition = "node <> 11")
    static class Embedded {
        @EmbeddedId
        Key key;

        String name;

        Info info = new Info();
    }

    @Entity(name = "TidClassed")
    @Table(name = "mq_tid_classed")
    @IdClass(Key.class)
    static class Classed {
        @Id
        Integer account;

        @Id
        Long node;

        String name;

        Info info = new Info();
    }

    /** Its id is an association. */
    @Entity(name = "TidDerived")
    @Table(name = "mq_tid_derived")
    static class Derived {
        @Id
        @OneToOne
        @JoinColumn(name = "owner_id")
        Single owner;

        String name;

        Info info = new Info();
    }
}
