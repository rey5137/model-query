package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.CustomerEntity;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.LabelEntity;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.col.OrderSummary;
import com.rey.modelquery.tck.fch.LabelOrders;
import com.rey.modelquery.tck.fch.OrderLines;
import com.rey.modelquery.tck.fch.QLabelOrders;
import com.rey.modelquery.tck.fch.QOrderLines;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.sql.SqlSnapshots;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.UnaryOperator;
import org.assertj.core.api.SoftAssertions;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;

/**
 * An {@code exists} nested on exactly the enclosing {@code exists}' path filters the row that one found, whatever its
 * terms read (R-FLT-11, D-406). Every expectation is native SQL's.
 */
class NestedExistsSamePathTest {

    private static final TableField<Owner, Owner> OWNER = TableField.root(Owner.class);
    private static final OrderedColumnField<Long, Owner, Long> ID =
            ColumnField.of(Long.class, OWNER, "id", Long.class).named("id");
    private static final TableField<Owner, Pet> PETS = TableField.join(OWNER, "pets", INNER);
    private static final TableField<Owner, Pet> MAIN = TableField.join(OWNER, "main", INNER);
    private static final TableField<Owner, Info> INFO = TableField.join(OWNER, "info", INNER);
    private static final TableField<Owner, Info> NOTES = TableField.join(OWNER, "notes", INNER);
    private static final TableField<Owner, String> TAGS = TableField.join(OWNER, "tags", INNER);

    /** The SQL a test ran, in order. */
    private static final List<String> STATEMENTS = new ArrayList<>();

    /** An {@code exists} path, and its native {@code from} and correlation, whose row is {@code x}. */
    private record Path(TableField<?, ?> table, String from) {
        Path below(String attribute) {
            return new Path(join(table, attribute), from);
        }

        static <P> TableField<P, Object> join(TableField<?, P> parent, String attribute) {
            return TableField.join(parent, attribute, INNER);
        }

        ColumnField<Long, ?, String> column(String attribute) {
            return ColumnField.of(Long.class, table, attribute, String.class);
        }

        ColumnField<Long, ?, Long> id(String attribute) {
            return ColumnField.of(Long.class, table, attribute, Long.class);
        }
    }

    /** Terms of the nested {@code exists}, and the native condition they say of the enclosing row {@code x}. */
    private record Terms(String condition, UnaryOperator<Filters<Long>> filters) {}

    private static final Path PET = new Path(PETS, "mq_nes_pet x where x.owner_id = o.id");
    private static final Path MAIN_PET = new Path(MAIN, "mq_nes_pet x where x.id = o.main_id");

    @SuppressWarnings("unchecked")
    private static TableField<?, Object> owned(TableField<?, ?> path) {
        return (TableField<?, Object>) path;
    }

    /** The friend whose name is {@code n}, by the join's own condition. */
    private static <P> TableField<P, Object> namedFriend(TableField<?, P> pet) {
        return Path.join(pet, "friend").as("named").on((join, cb) -> cb.equal(join.get("name"), "n"));
    }

    /** What an embeddable holds, as a path's own attributes ({@code info.}) or those of an embeddable path. */
    private static List<Terms> embedded(Path path, String prefix) {
        var label = path.column(prefix + "label");
        var city = path.column(prefix + "place.city");
        var info = prefix.isEmpty() ? path : path.below("info");
        var vet = info.below("vet").column("name");
        var placed = info.below("place").column("city");
        return List.of(
                new Terms("x.label = 'a'", j -> j.eq(label, "a")),
                new Terms("x.city = 'c'", j -> j.eq(city, "c")),
                new Terms("x.label = 'a'", j -> j.add((ctx, cb) -> cb.equal(label.path(ctx), "a"))),
                new Terms("(x.label = 'a' or x.city = 'c')", j -> j.or(a -> a.eq(label, "a"), b -> b.eq(city, "c"))),
                new Terms("not x.label = 'a'", j -> j.not(n -> n.eq(label, "a"))),
                // The embeddable's own to-one, joined LEFT.
                new Terms("(exists (select 1 from mq_nes_vet v where v.id = x.vet_id and v.name = 'v') "
                        + "or x.city = 'd')", j -> j.or(a -> a.eq(vet, "v"), b -> b.eq(city, "d"))),
                new Terms("x.vet_id is null", j -> j.or(a -> a.isNull(vet), b -> b.eq(label, "none"))),
                // An embeddable of the embeddable, as a path.
                new Terms("(x.city = 'c' or x.label = 'b')", j -> j.or(a -> a.eq(placed, "c"), b -> b.eq(label, "b"))),
                new Terms("exists (select 1 from mq_nes_vet v where v.id = x.vet_id and v.name = 'v')",
                        j -> j.eq(vet, "v")),
                new Terms("1 = 1", j -> j.exists(path.table())),
                // A third level, on the same path again.
                new Terms("x.city = 'c' and x.label = 'a'",
                        j -> j.eq(city, "c").exists(path.table(), k -> k.eq(label, "a"))),
                new Terms("x.city = 'c' and x.label = 'a'", j -> j.exists(path.table(),
                        k -> k.eq(city, "c").exists(path.table(), l -> l.eq(label, "a")))),
                new Terms("(case when x.label = 'a' then 1 else 0 end) = 0",
                        j -> j.notExists(path.table(), k -> k.eq(label, "a"))));
    }

    @TckTest
    void ac_flt_50_an_exists_nested_on_the_enclosing_path_filters_its_row(TckDatabase db) throws SQLException {
        try (SessionFactory schema = schema(db)) {
            var soft = new SoftAssertions();
            for (Path path : List.of(PET, MAIN_PET)) {
                var terms = new ArrayList<>(embedded(path, "info."));
                var name = path.column("name");
                var friend = path.below("friend").column("name");
                terms.add(new Terms("x.name = 'n'", j -> j.eq(name, "n")));
                terms.add(new Terms("(x.name is null or x.label = 'a')",
                        j -> j.or(a -> a.isNull(name), b -> b.eq(path.column("info.label"), "a"))));
                String joined = "exists (select 1 from mq_nes_pet f where f.id = x.friend_id and f.name = 'n')";
                terms.add(new Terms(joined, j -> j.eq(friend, "n")));
                terms.add(new Terms("(" + joined + " or x.label = 'a')",
                        j -> j.or(a -> a.eq(friend, "n"), b -> b.eq(path.column("info.label"), "a"))));
                // Each LEFT and INNER form of a path below, whose own table a term may read NULL from.
                var friendId = path.id("friend");
                terms.add(new Terms("x.friend_id is null", j -> j.isNull(friendId)));
                terms.add(new Terms("(x.friend_id is null or x.city = 'c')",
                        j -> j.or(a -> a.isNull(friend), b -> b.eq(path.column("info.place.city"), "c"))));
                var named = new Path(namedFriend(path.table()), path.from());
                terms.add(new Terms("exists (select 1 from mq_nes_pet f where f.id = x.friend_id and f.name = 'n')",
                        j -> j.isNotNull(named.id("id"))));
                terms.add(new Terms("not exists (select 1 from mq_nes_pet f where f.id = x.friend_id and f.name = 'n')",
                        j -> j.or(a -> a.isNull(named.id("id")), b -> b.eq(name, "none"))));
                // A RIGHT join's added rows have no pet, so none is the enclosing one's.
                var right = new Path(TableField.join(owned(path.table()), "friend", RIGHT), path.from()).column("name");
                terms.add(new Terms("exists (select 1 from mq_nes_pet f where f.id = x.friend_id "
                        + "and (f.name = 'n' or x.label = 'a'))",
                        j -> j.or(a -> a.eq(right, "n"), b -> b.eq(path.column("info.label"), "a"))));
                var toy = path.below("toys").column("name");
                String toys = "exists (select 1 from mq_nes_toy t where t.pet_id = x.id";
                terms.add(new Terms(toys + " and t.name = 't')", j -> j.eq(toy, "t")));
                terms.add(new Terms("(" + toys + " and t.name = 't') or x.label = 'b')",
                        j -> j.or(a -> a.eq(toy, "t"), b -> b.eq(path.column("info.label"), "b"))));
                terms.add(new Terms("not " + toys + ")", j -> j.or(a -> a.isNull(toy), b -> b.eq(name, "none"))));
                // A path a custom predicate walks on its own, which JPA joins unseen.
                terms.add(new Terms(joined, j -> j.add((ctx, cb) ->
                        cb.equal(path.table().resolve(ctx).get("friend").get("name"), "n"))));
                assertTerms(db, schema, soft, path, terms);
                // An embeddable of the path is a path below it that joins no table.
                var info = path.below("info");
                for (var t : embedded(info, "")) {
                    assertRows(db, schema, soft, path, t.condition(),
                            f -> f.exists(path.table(), i -> i.exists(info.table(), t.filters())));
                }
            }
            soft.assertAll();
        }
    }

    @TckTest
    void ac_flt_50_a_nested_exists_on_an_embeddable_or_an_element_path(TckDatabase db) throws SQLException {
        try (SessionFactory schema = schema(db)) {
            var soft = new SoftAssertions();
            for (Path path : List.of(new Path(INFO, "mq_nes_owner x where x.id = o.id"),
                    new Path(NOTES, "mq_nes_note x where x.owner_id = o.id"))) {
                assertTerms(db, schema, soft, path, embedded(path, ""));
            }
            var tag = ColumnField.element(Long.class, TAGS, String.class);
            assertTerms(db, schema, soft, new Path(TAGS, "mq_nes_tag x where x.owner_id = o.id"), List.of(
                    new Terms("x.tag = 'a'", j -> j.eq(tag, "a")),
                    new Terms("not x.tag = 'a'", j -> j.not(n -> n.eq(tag, "a")))));
            soft.assertAll();
        }
    }

    /** An enabled Hibernate filter hides a root's row, and that of a to-one or a child only where a join does. */
    @TckTest
    void ac_flt_50_an_enabled_filter_changes_no_nested_exists(TckDatabase db) {
        try (SessionFactory schema = schema(db)) {
            for (Path path : List.of(PET, MAIN_PET)) {
                var label = path.column("info.label");
                var vet = path.below("info").below("vet").column("name");
                for (UnaryOperator<Filters<Long>> terms : List.<UnaryOperator<Filters<Long>>>of(
                        j -> j.eq(label, "a"), j -> j.or(a -> a.eq(vet, "v"), b -> b.eq(label, "none")))) {
                    for (String enabled : List.of("petVisible", "ownerVisible")) {
                        // The terms on the row itself, and those rows' complement among the owners that have one.
                        List<Long> found = list(schema, f -> f.exists(path.table(), terms), enabled);
                        List<Long> having = list(schema, f -> f.exists(path.table()), enabled);
                        List<Long> any = list(schema, f -> f.exists(path.table(), i -> i.not(terms)), enabled);
                        assertThat(having).as(enabled).doesNotContain(4L).hasSizeGreaterThanOrEqualTo(2);
                        assertThat(list(schema, f -> f.exists(path.table(), i -> i.exists(path.table(), terms)),
                                enabled)).as(enabled).isEqualTo(found).contains(1L);
                        assertThat(list(schema, f -> f.exists(path.table(), i -> i.notExists(path.table(), terms)),
                                enabled)).as(enabled).containsAll(any).contains(3L).doesNotContain(1L);
                        assertThat(list(schema, f -> f.notExists(path.table(),
                                i -> i.exists(path.table(), terms)), enabled)).as(enabled).contains(4L)
                                .doesNotContainAnyElementsOf(found);
                    }
                }
            }
        }
    }

    @TckTest
    void ac_flt_50_the_sql_of_an_exists_nested_on_the_enclosing_path(TckDatabase db) {
        try (SessionFactory schema = schema(db)) {
            var label = PET.column("info.label");
            var vet = PET.below("info").below("vet").column("name");
            var toy = PET.below("toys").column("name");
            var tag = ColumnField.element(Long.class, TAGS, String.class);
            var sql = new ArrayList<String>();
            for (UnaryOperator<Filters<Long>> where : List.<UnaryOperator<Filters<Long>>>of(
                    // Nothing but correlations; a LEFT join; a join of its own; and no terms.
                    f -> f.exists(PETS, i -> i.exists(PETS, j -> j.eq(label, "a"))),
                    f -> f.exists(PETS, i -> i.exists(PETS, j -> j.or(a -> a.eq(vet, "v"), b -> b.eq(label, "b")))),
                    f -> f.exists(PETS, i -> i.exists(PETS, j -> j.eq(toy, "t"))),
                    f -> f.exists(PETS, i -> i.exists(PETS)),
                    f -> f.exists(INFO, i -> i.eq(new Path(INFO, "").column("label"), "a")),
                    f -> f.exists(TAGS, i -> i.exists(TAGS, j -> j.eq(tag, "a"))))) {
                STATEMENTS.clear();
                list(schema, where);
                sql.addAll(STATEMENTS);
            }
            SqlSnapshots.assertMatches(db, "flt-50-nested-exists-same-path", sql);
        }
    }

    /** A {@code through} child's own row is a join, which its {@code exists} correlates as one (D-100). */
    @TckTest
    void ac_flt_50_a_through_child_s_nested_exists(TckDatabase db) throws SQLException {
        var root = TableField.root(OrderEntity.class);
        var summary = TableField.<OrderEntity, OrderSummary>join(root, "summary", INNER);
        var total = ColumnField.of(OrderLines.class, summary, "amount", BigDecimal.class);
        var referrer = ColumnField.of(OrderLines.class,
                TableField.<OrderSummary, CustomerEntity>join(summary, "referredBy", INNER), "id", Long.class);
        var items = TableField.<OrderEntity, OrderItemEntity>join(root, "items", INNER);
        var quantity = ColumnField.of(OrderLines.class, items, "quantity", Integer.class);
        var status = ColumnField.of(OrderLines.class,
                TableField.<OrderItemEntity, OrderEntity>join(items, "order", INNER), "status", String.class);
        String item = "exists (select 1 from order_items i where i.order_id = o.id and ";
        var above = new BigDecimal("500");
        var cases = new LinkedHashMap<String, UnaryOperator<Filters<OrderLines>>>();
        cases.put("o.total > 500", f -> f.exists(summary, i -> i.gt(total, above)));
        cases.put("(o.total > 500 or o.referrer_id is null)",
                f -> f.exists(summary, i -> i.or(a -> a.gt(total, above), b -> b.isNull(referrer))));
        cases.put("o.total > 500 and o.id = o.id", f -> f.exists(summary, i -> i.exists(summary,
                j -> j.gt(total, above))));
        cases.put("(o.total > 500 or o.referrer_id is null) and o.id = o.id", f -> f.exists(summary,
                i -> i.exists(summary, j -> j.or(a -> a.gt(total, above), b -> b.isNull(referrer)))));
        cases.put(item + "i.quantity >= 5)", f -> f.exists(items, i -> i.exists(items, j -> j.gte(quantity, 5))));
        cases.put(item + "not (i.quantity >= 5 or o.status = 'PAID'))", f -> f.exists(items, i -> i.notExists(items,
                j -> j.or(a -> a.gte(quantity, 5), b -> b.eq(status, "PAID")))));
        try (SessionFactory schema = JoinTestSupport.sessionFactory(JoinTestSupport.dataSource(db))) {
            for (var each : cases.entrySet()) {
                var plan = FetchPlan.of(QLabelOrders.ALL).child(QLabelOrders.ORDERS, FetchPlan.of(QOrderLines.ALL),
                        c -> c.where(each.getValue()).orderBy(QOrderLines.ID.asc()));
                var query = QLabelOrders.query().orderBy(QLabelOrders.ID.asc()).fetch(plan).build();
                List<String> expected = SourceJoinExecutionTest.rows(db, "select ol.label_id, o.id "
                        + "from order_labels ol join orders o on o.id = ol.order_id where " + each.getKey()
                        + " order by ol.label_id, o.id");
                assertThat(expected).as(each.getKey()).isNotEmpty();
                List<LabelOrders> labels = schema.fromSession(em -> ModelQueryExecutor.create(em, LabelEntity.class,
                        ModelQueryConfig.defaults()).list(query, Limit.unlimited()));
                assertThat(labels.stream().flatMap(label -> label.orders().stream()
                        .map(order -> SourceJoinExecutionTest.text(label.id(), order.id())))).as(each.getKey())
                        .containsExactlyElementsOf(expected);
            }
        }
    }

    /** {@code exists} and {@code notExists} at both levels, and inside an {@code or}. */
    private static void assertTerms(TckDatabase db, SessionFactory schema, SoftAssertions soft, Path path,
            List<Terms> terms) throws SQLException {
        for (Terms t : terms) {
            String found = "(case when " + t.condition() + " then 1 else 0 end) = ";
            assertRows(db, schema, soft, path, t.condition(), f -> f.exists(path.table(), t.filters()));
            assertRows(db, schema, soft, path, found + 1,
                    f -> f.exists(path.table(), i -> i.exists(path.table(), t.filters())));
            assertRows(db, schema, soft, path, found + 0,
                    f -> f.exists(path.table(), i -> i.notExists(path.table(), t.filters())));
            assertRows(db, schema, soft, path, found + 0,
                    f -> f.exists(path.table(), i -> i.not(n -> n.exists(path.table(), t.filters()))));
            assertRows(db, schema, soft, "o.id = 4 or not", path, found + 1, f -> f.or(a -> a.eq(ID, 4L),
                    b -> b.notExists(path.table(), i -> i.exists(path.table(), t.filters()))));
        }
    }

    private static void assertRows(TckDatabase db, SessionFactory schema, SoftAssertions soft, Path path,
            String condition, UnaryOperator<Filters<Long>> where) throws SQLException {
        assertRows(db, schema, soft, "", path, condition, where);
    }

    private static void assertRows(TckDatabase db, SessionFactory schema, SoftAssertions soft, String before,
            Path path, String condition, UnaryOperator<Filters<Long>> where) throws SQLException {
        String sql = "select o.id from mq_nes_owner o where " + before + " exists (select 1 from " + path.from()
                + " and " + condition + ") order by o.id";
        List<String> expected = SourceJoinExecutionTest.rows(db, sql);
        STATEMENTS.clear();
        soft.assertThatCode(() -> assertThat(list(schema, where)).extracting(String::valueOf).isEqualTo(expected))
                .as("%s%n%s", sql, STATEMENTS).doesNotThrowAnyException();
    }

    /** The ids {@code where} keeps with {@code enabled} on the session. */
    private static List<Long> list(SessionFactory schema, UnaryOperator<Filters<Long>> where, String... enabled) {
        var query = ModelQuery.builder(OWNER, row -> row.get(ID)).select(SelectSet.of(ID))
                .primaryKey(PrimaryKey.of(ID)).where(where).orderBy(ID.asc()).build();
        return schema.fromSession(em -> {
            List.of(enabled).forEach(em::enableFilter);
            return ModelQueryExecutor.create(em, Owner.class, ModelQueryConfig.defaults())
                    .list(query, Limit.unlimited());
        });
    }

    private static SessionFactory schema(TckDatabase db) {
        Configuration configuration = new Configuration();
        List.of(Owner.class, Pet.class, Toy.class, Vet.class).forEach(configuration::addAnnotatedClass);
        SessionFactory factory = configuration.setProperty(AvailableSettings.JAKARTA_JDBC_URL, db.jdbcUrl())
                .setProperty(AvailableSettings.JAKARTA_JDBC_USER, db.username())
                .setProperty(AvailableSettings.JAKARTA_JDBC_PASSWORD, db.password())
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop")
                .setStatementInspector(sql -> {
                    STATEMENTS.add(sql);
                    return sql;
                }).buildSessionFactory();
        factory.inTransaction(NestedExistsSamePathTest::insertRows);
        return factory;
    }

    /** Owner 1 has a match, 2 a pet of each kind, 3 a pet of NULLs, and 4 nothing at all. */
    private static void insertRows(EntityManager em) {
        Vet vet = new Vet();
        vet.id = 1L;
        vet.name = "v";
        em.persist(vet);
        for (long id = 1; id <= 4; id++) {
            Owner owner = new Owner();
            owner.id = id;
            String[][] infos = id == 1 ? new String[][] {{"a", "c"}}
                    : id == 2 ? new String[][] {{"b", "c"}, {"a", "d"}} : id == 3 ? new String[][] {{null, null}}
                    : new String[0][];
            if (infos.length > 0) {
                owner.info = info(infos[0]);
                owner.info.vet = id == 1 ? vet : null;
            }
            em.persist(owner);
            Pet friend = null;
            for (int at = 0; at < infos.length; at++) {
                Pet pet = new Pet();
                pet.id = 10 * id + at;
                pet.name = at == 0 && id < 3 ? "n" : null;
                pet.info = info(infos[at]);
                pet.info.vet = id == 1 ? vet : null;
                pet.owner = owner;
                pet.friend = friend;
                em.persist(pet);
                owner.main = owner.main == null ? pet : owner.main;
                Info note = info(infos[at]);
                note.vet = pet.info.vet;
                owner.notes.add(note);
                for (int toy = 0; toy < 2 && pet.name != null; toy++) {
                    Toy one = new Toy();
                    one.id = 10 * pet.id + toy;
                    one.name = id == 1 && toy == 0 ? "t" : "u";
                    one.pet = pet;
                    em.persist(one);
                }
                friend = pet;
            }
            if (id < 3) {
                owner.tags.addAll(id == 1 ? List.of("a") : List.of("a", "b"));
            }
        }
    }

    private static Info info(String... values) {
        Info info = new Info();
        info.label = values[0];
        info.place.city = values[1];
        return info;
    }

    @Entity(name = "NesOwner")
    @Table(name = "mq_nes_owner")
    @FilterDef(name = "ownerVisible")
    @Filter(name = "ownerVisible", condition = "id <> 2")
    static class Owner {
        @Id
        Long id;

        Info info = new Info();

        @OneToMany(mappedBy = "owner")
        List<Pet> pets = new ArrayList<>();

        @ManyToOne
        @JoinColumn(name = "main_id")
        Pet main;

        @ElementCollection
        @CollectionTable(name = "mq_nes_note", joinColumns = @JoinColumn(name = "owner_id"))
        List<Info> notes = new ArrayList<>();

        @ElementCollection
        @CollectionTable(name = "mq_nes_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "tag")
        List<String> tags = new ArrayList<>();
    }

    @Entity(name = "NesPet")
    @Table(name = "mq_nes_pet")
    @FilterDef(name = "petVisible")
    @Filter(name = "petVisible", condition = "id <> 10")
    static class Pet {
        @Id
        Long id;

        String name;

        Info info = new Info();

        @ManyToOne
        @JoinColumn(name = "owner_id")
        Owner owner;

        @ManyToOne
        @JoinColumn(name = "friend_id")
        Pet friend;

        @OneToMany(mappedBy = "pet")
        List<Toy> toys = new ArrayList<>();
    }

    @Entity(name = "NesToy")
    @Table(name = "mq_nes_toy")
    static class Toy {
        @Id
        Long id;

        String name;

        @ManyToOne
        @JoinColumn(name = "pet_id")
        Pet pet;
    }

    @Entity(name = "NesVet")
    @Table(name = "mq_nes_vet")
    static class Vet {
        @Id
        Long id;

        String name;
    }

    @Embeddable
    static class Info {
        String label;

        @ManyToOne
        @JoinColumn(name = "vet_id")
        Vet vet;

        Place place = new Place();
    }

    @Embeddable
    static class Place {
        String city;
    }
}
