package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assertj.core.api.SoftAssertions;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.Any;
import org.hibernate.annotations.AnyDiscriminatorValue;
import org.hibernate.annotations.AnyKeyJavaClass;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A to-one column whose type admits the target and its id: the value given, not the column, says which it is. */
class HeldObjectColumnTest {

    @Entity(name = "Held55ObjectTarget")
    @Table(name = "mq_object55_target")
    static class Target implements Serializable {
        @Id Long id;
        Long firstCode;
        Long lastCode;
    }

    @Embeddable
    static class Box {
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "bi")
        Target byId;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "bc", referencedColumnName = "firstCode")
        Target byCode;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "ba", referencedColumnName = "firstCode")
        @JoinColumn(name = "bb", referencedColumnName = "lastCode")
        Target byPair;
    }

    @Embeddable
    static class Unbound<T> {
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "ui")
        T byId;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "uc", referencedColumnName = "firstCode")
        T byCode;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "ua", referencedColumnName = "firstCode")
        @JoinColumn(name = "ub", referencedColumnName = "lastCode")
        T target;
    }

    /** Admits the id of {@link Parent} and not the entity. */
    interface Keyed extends Serializable {}

    @Embeddable
    static class ParentKey implements Keyed {
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "t_code", referencedColumnName = "firstCode")
        Target target;
        Long seq;

        @Override public int hashCode() { return Objects.hash(seq); }
        @Override public boolean equals(Object o) {
            return o instanceof ParentKey k && Objects.equals(seq, k.seq) && Objects.equals(target, k.target);
        }
    }

    @Entity(name = "Held55ObjectParent")
    @Table(name = "mq_object55_parent")
    static class Parent implements Serializable {
        @EmbeddedId ParentKey id;
    }

    @Entity(name = "Held55ObjectDerived")
    @Table(name = "mq_object55_derived")
    static class Derived implements Serializable {
        @Id @OneToOne(fetch = FetchType.LAZY) @JoinColumn(name = "t_id")
        Target target;
        Long label;
    }

    @Entity(name = "Held55ObjectNamed")
    @Table(name = "mq_object55_named")
    static class Named implements Serializable, Comparable<String> {
        @Id String name;
        String code;

        @Override public int compareTo(String other) { return name.compareTo(other); }
    }

    @MappedSuperclass
    static class Free<T> {
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "fi")
        T freeId;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "fc", referencedColumnName = "firstCode")
        T freeCode;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "fa", referencedColumnName = "firstCode")
        @JoinColumn(name = "fb", referencedColumnName = "lastCode")
        T freePair;
    }

    @Embeddable
    static class Choice {
        @Any(fetch = FetchType.LAZY) @AnyKeyJavaClass(Long.class)
        @JoinColumn(name = "chosen") @Column(name = "category")
        @AnyDiscriminatorValue(discriminator = "T", entity = Target.class)
        Object any;
    }

    /** Mapped by XML only, as in {@link ValueKeyTest}: the scan of the TCK's named unit finds no such class. */
    @Table(name = "mq_object55_row")
    static class Row extends Free<Target> {
        @Id Long id;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "ri")
        Target byId;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "rc", referencedColumnName = "firstCode")
        Target byCode;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "ra", referencedColumnName = "firstCode")
        @JoinColumn(name = "rb", referencedColumnName = "lastCode")
        Target byPair;
        @Embedded Box box;
        @Embedded Unbound<Target> unbound;
        @Embedded Choice choice;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "pc", referencedColumnName = "t_code")
        @JoinColumn(name = "ps", referencedColumnName = "seq")
        Parent parent;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "di")
        Derived derived;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "dl", referencedColumnName = "label")
        Derived derivedByLabel;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "ni")
        Named named;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "nc", referencedColumnName = "code")
        Named namedByCode;
    }

    private static final TableField<Row, Row> ROOT = TableField.root(Row.class);
    private static final ColumnField<Long, Row, Long> ID = ColumnField.of(Long.class, ROOT, "id", Long.class);

    /** What the entity under test is handed over in: itself, a key or an entity holding it. */
    private enum Shape { ENTITY, KEY, PARENT, DERIVED }

    private record ToOne(String path, String columns, String references, Shape shape) {}

    private static final List<ToOne> TO_ONES = List.of(
            new ToOne("byId", "ri", "id", Shape.ENTITY), new ToOne("byCode", "rc", "firstCode", Shape.ENTITY),
            new ToOne("byPair", "ra,rb", "firstCode,lastCode", Shape.ENTITY),
            new ToOne("box.byId", "bi", "id", Shape.ENTITY), new ToOne("box.byCode", "bc", "firstCode", Shape.ENTITY),
            new ToOne("box.byPair", "ba,bb", "firstCode,lastCode", Shape.ENTITY),
            new ToOne("unbound.byId", "ui", "id", Shape.ENTITY),
            new ToOne("unbound.byCode", "uc", "firstCode", Shape.ENTITY),
            new ToOne("unbound.target", "ua,ub", "firstCode,lastCode", Shape.ENTITY),
            new ToOne("freeId", "fi", "id", Shape.ENTITY), new ToOne("freeCode", "fc", "firstCode", Shape.ENTITY),
            new ToOne("freePair", "fa,fb", "firstCode,lastCode", Shape.ENTITY),
            new ToOne("choice.any", "chosen,category", "id,'T'", Shape.ENTITY),
            new ToOne("parent", "pc,ps", "firstCode,5", Shape.KEY),
            new ToOne("parent", "pc,ps", "firstCode,5", Shape.PARENT),
            new ToOne("derived", "di", "id", Shape.ENTITY), new ToOne("derived", "di", "id", Shape.DERIVED));

    private enum Given { LOADED, PROXY, DETACHED, COMPLETE, NO_KEY, PLAIN_ID, TEXT }

    private enum Form { SET, ROW, CONSTANT, HIT, MISS }

    private final List<String> sql = new ArrayList<>();

    @ParameterizedTest
    @ValueSource(classes = {Object.class, Serializable.class})
    void ac_wrt_66_the_value_decides_for_a_column_that_admits_the_target_and_its_id(Class<?> type) {
        try (var sf = factory("held55" + type.getSimpleName())) {
            var softly = new SoftAssertions();
            for (var toOne : TO_ONES) {
                var ran = new ArrayList<String>();
                for (var given : Given.values()) {
                    for (var form : Form.values()) {
                        if (check(sf, toOne, type, given, form)) {
                            ran.add(given + ":" + form);
                        }
                    }
                }
                // Hibernate 7.4 assigns no @Any attribute by its own path, whatever the value.
                if (!toOne.path.equals("choice.any")) {
                    softly.assertThat(ran).as(toOne.toString()).containsExactlyInAnyOrderElementsOf(
                            allowed(toOne, type != Object.class));
                }
            }
            softly.assertAll();
        }
    }

    @Test
    void ac_wrt_66_a_composite_id_is_checked_in_a_column_of_a_type_it_extends() {
        try (var sf = factory("held55keyed")) {
            var parent = new ToOne("parent", "pc,ps", "firstCode,5", Shape.KEY);
            for (var form : List.of(Form.ROW, Form.CONSTANT, Form.HIT, Form.MISS)) {
                assertThat(check(sf, parent, Keyed.class, Given.COMPLETE, form)).as(form.name()).isTrue();
                assertThat(check(sf, parent, Keyed.class, Given.NO_KEY, form)).as(form.name()).isFalse();
            }
        }
    }

    @Test
    void ac_wrt_66_a_text_id_is_given_through_any_type_it_shares_with_the_target() {
        try (var sf = factory("held55text")) {
            for (Class<?> type : List.of(Object.class, Serializable.class, Comparable.class)) {
                for (var form : List.of(Form.ROW, Form.CONSTANT, Form.HIT)) {
                    sf.inTransaction(s -> {
                        String as = type.getSimpleName() + " " + form;
                        nat(s, "delete from mq_object55_row");
                        if (form == Form.HIT) {
                            nat(s, "insert into mq_object55_row(id) values(7)");
                        }
                        write(s, "named", type, form, "k");
                        assertThat(rows(s, "select ni from mq_object55_row")).as(as).isEqualTo("k,");
                        sql.clear();
                        assertThatThrownBy(() -> write(s, "namedByCode", type, form, "k")).as(as)
                                .isInstanceOf(ModelQueryDefinitionException.class);
                        assertThatThrownBy(() -> write(s, "named", type, form, new Named())).as(as)
                                .isInstanceOf(ModelQueryDefinitionException.class)
                                .hasMessageContainingAll("Named holds no value for name",
                                        "pass the target's id instead");
                        assertThat(sql).as(as).isEmpty();
                    });
                }
            }
        }
    }

    @Test
    void ac_err_07_an_open_column_advises_the_value_that_runs_there() {
        try (var sf = factory("held55advice")) {
            for (Class<?> type : List.of(Object.class, Serializable.class)) {
                for (var path : List.of("byId", "box.byId")) {
                    var toOne = TO_ONES.stream().filter(one -> one.path.equals(path)).findFirst().orElseThrow();
                    for (var form : List.of(Form.ROW, Form.CONSTANT, Form.HIT)) {
                        // An embeddable's own to-one is assigned as a whole through a type that names the entity.
                        boolean whole = path.equals("box.byId") && type != Object.class;
                        sf.inTransaction(s -> assertThatThrownBy(() ->
                                write(s, path, type, form, value(s, Given.NO_KEY, toOne))).as(path + " " + form)
                                .isInstanceOf(ModelQueryDefinitionException.class)
                                .hasMessageContaining("Row." + path + ", the given Target holds no value for id; "
                                        + (whole ? "pass an instance loaded by find"
                                                : "pass the target's id instead")));
                        assertThat(check(sf, toOne, type, whole ? Given.LOADED : Given.PLAIN_ID, form))
                                .as(type + " " + path + " " + form).isTrue();
                        if (!whole) {
                            assertThat(check(sf, toOne, type, Given.LOADED, form)).as(path + " " + form).isFalse();
                        }
                    }
                }
            }
        }
    }

    @Test
    void ac_wrt_66_an_embeddable_is_read_through_its_untyped_to_ones() {
        try (var sf = factory("held55embedded")) {
            var noId = new Target();
            noId.firstCode = 1L;
            var noCode = new Target();
            noCode.id = 8L;
            var full = new Target();
            full.id = 8L;
            full.firstCode = 1L;
            for (var form : List.of(Form.SET, Form.ROW, Form.CONSTANT, Form.HIT)) {
                sf.inTransaction(s -> {
                    nat(s, "delete from mq_object55_row");
                    String code = start(s, form);
                    assertThatThrownBy(() -> write(s, "choice", Choice.class, form, choice(noId)))
                            .hasMessageContainingAll(code, "Row.choice.any", "Target holds no value for id");
                    assertThatThrownBy(() -> write(s, "unbound", Unbound.class, form, unbound(noCode)))
                            .hasMessageContainingAll(code, "Row.unbound.byCode", "Target holds no value for firstCode");
                    assertThat(sql).isEmpty();
                    write(s, "choice", Choice.class, form, choice(full));
                    assertThat(rows(s, "select chosen,category from mq_object55_row")).isEqualTo("8,T,");
                    nat(s, "delete from mq_object55_row");
                    start(s, form);
                    write(s, "unbound", Unbound.class, form, unbound(full));
                    assertThat(rows(s, "select uc from mq_object55_row")).isEqualTo("1,");
                });
            }
        }
    }

    @Test
    void ac_wrt_66_an_entity_of_a_derived_id_forced_into_a_column_of_the_id_is_checked() {
        try (var sf = factory("held55forced")) {
            for (Class<?> type : List.of(Long.class, Target.class)) {
                for (var form : List.of(Form.SET, Form.ROW, Form.CONSTANT, Form.HIT)) {
                    sf.inTransaction(s -> {
                        String as = type.getSimpleName() + " " + form;
                        nat(s, "delete from mq_object55_row");
                        String code = start(s, form);
                        var value = new Derived();
                        value.label = 80L;
                        assertThatThrownBy(() -> write(s, "derived", type, form, value)).as(as)
                                .hasMessageContainingAll(code, "Row.derived, the given Derived holds no value for "
                                        + "target.id");
                        value.target = new Target();
                        assertThatThrownBy(() -> write(s, "derived", type, form, value)).as(as)
                                .hasMessageContainingAll(code, "Derived holds no value for target.id");
                        value.target.id = 8L;
                        value.label = null;
                        if (form == Form.SET) {
                            assertThatThrownBy(() -> write(s, "derivedByLabel", type, form, value)).as(as)
                                    .hasMessageContainingAll(code, "Derived holds no value for label");
                        }
                        assertThat(sql).as(as).isEmpty();
                        write(s, "derived", type, form, value);
                        assertThat(rows(s, "select di from mq_object55_row")).as(as).isEqualTo("8,");
                    });
                }
            }
            sf.inTransaction(s -> {
                nat(s, "insert into mq_object55_derived(t_id,label) values(8,80)");
                nat(s, "delete from mq_object55_row");
                start(s, Form.SET);
                for (Class<?> type : List.of(Long.class, Derived.class)) {
                    // The id still becomes a reference, which supplies what the key references.
                    write(s, "derived", type, Form.SET, 8L);
                    write(s, "derivedByLabel", type, Form.SET, 8L);
                    assertThat(rows(s, "select di,dl from mq_object55_row")).isEqualTo("8,80,");
                    nat(s, "update mq_object55_row set di=null,dl=null");
                }
            });
        }
    }

    @Test
    void ac_wrt_66_an_id_in_a_column_of_the_target_is_left_to_the_provider_where_the_key_references_the_id() {
        try (var sf = factory("held55id")) {
            for (var form : List.of(Form.ROW, Form.CONSTANT, Form.HIT)) {
                sf.inTransaction(s -> {
                    nat(s, "delete from mq_object55_row");
                    start(s, form);
                    write(s, "byId", Target.class, form, 8L);
                    assertThat(rows(s, "select ri from mq_object55_row")).as(form.name()).isEqualTo("8,");
                });
            }
            sf.inTransaction(s -> {
                nat(s, "delete from mq_object55_row");
                start(s, Form.SET);
                // Hibernate rejects an id for a to-one inside an embeddable.
                assertThatThrownBy(() -> write(s, "box.byId", Target.class, Form.SET, 8L))
                        .isNotInstanceOf(ModelQueryDefinitionException.class);
            });
        }
    }

    @Test
    void ac_wrt_66_a_value_that_is_no_entity_is_refused_where_the_key_references_another_attribute() {
        try (var sf = factory("held55plain")) {
            for (var form : List.of(Form.SET, Form.ROW, Form.CONSTANT, Form.HIT)) {
                sf.inTransaction(s -> {
                    nat(s, "delete from mq_object55_row");
                    String code = start(s, form);
                    assertThatThrownBy(() -> write(s, "box.byCode", Target.class, form, 8L)).as(form.name())
                            .hasMessageContainingAll(code, "the supplied value is not an entity and cannot supply "
                                    + "firstCode, which this foreign key references");
                    assertThatThrownBy(() -> write(s, "box.byPair", Target.class, form, 8L)).as(form.name())
                            .hasMessageContainingAll(code, "cannot supply firstCode, lastCode, which");
                    assertThatThrownBy(() -> write(s, "box.byId", Target.class, form, new Named())).as(form.name())
                            .hasMessageContainingAll(code, "is not one that Row.box.byId can reference");
                    assertThat(sql).as(form.name()).isEmpty();
                });
            }
        }
    }

    /** The limit R-WRT-55 states. */
    @Test
    void ac_wrt_66_what_an_expression_returns_is_not_checked_for_what_the_key_references() {
        try (var sf = factory("held55expression")) {
            var column = ColumnField.of(Long.class, ROOT, "box.byCode", Target.class);
            var noCode = new Target();
            noCode.id = 8L;
            for (boolean bulk : List.of(true, false)) {
                sf.inTransaction(s -> {
                    nat(s, "delete from mq_object55_row");
                    nat(s, "insert into mq_object55_row(id,bc) values(7,3)");
                    var executor = ModelQueryExecutor.create(s, Row.class, ModelQueryConfig.defaults());
                    if (bulk) {
                        executor.update(ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
                                .setExpression(column, (p, cb) -> cb.literal(noCode)).whereKey(7L).build());
                    } else {
                        executor.insert(ValuesInsert.builder(InsertColumns.<Long, Row>of(ROOT).addKey(ID, n -> n),
                                Long.class, List.of(7L)).onConflict(ID).doUpdate(u -> u.setExpression(column,
                                        (p, in, cb) -> cb.literal(noCode))).build());
                    }
                    assertThat(rows(s, "select bc from mq_object55_row")).isEqualTo("null,");
                });
            }
        }
    }

    /** Leaves the row {@code form} writes to and an empty log, and returns the code a refusal of it has. */
    private String start(Session s, Form form) {
        if (form == Form.SET || form == Form.HIT) {
            nat(s, "insert into mq_object55_row(id) values(7)");
        }
        sql.clear();
        return form == Form.SET ? "MQ1004" : form == Form.HIT ? "MQ1804" : "MQ1801";
    }

    private static Choice choice(Target target) {
        var choice = new Choice();
        choice.any = target;
        return choice;
    }

    private static Unbound<Target> unbound(Target target) {
        var unbound = new Unbound<Target>();
        unbound.byCode = target;
        return unbound;
    }

    private SessionFactory factory(String db) {
        String xml = """
                <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                    <entity class="%s" access="FIELD"/>
                </entity-mappings>
                """.formatted(Row.class.getName());
        var cfg = new Configuration().addInputStream(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + db)
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .addAnnotatedClass(Target.class).addAnnotatedClass(Free.class)
                .addAnnotatedClass(Parent.class).addAnnotatedClass(Derived.class).addAnnotatedClass(Named.class)
                .setStatementInspector(q -> {
                    sql.add(q);
                    return q;
                });
        var sf = cfg.buildSessionFactory();
        sf.inTransaction(s -> {
            nat(s, "set referential_integrity false");
            nat(s, "insert into mq_object55_target(id,firstCode,lastCode) values(8,1,2),(9,3,4)");
        });
        return sf;
    }

    /**
     * The writes that store the right key: a complete value, or an id where one fits. All others are refused. A
     * {@code shared} type names the entity too, so a to-one of an embeddable or a type variable is assigned whole.
     */
    private static List<String> allowed(ToOne toOne, boolean shared) {
        var entities = List.of(Given.LOADED, Given.PROXY, Given.DETACHED, Given.COMPLETE);
        // Its fields are the key, and a proxy's own fields are empty.
        var read = List.of(Given.LOADED, Given.DETACHED, Given.COMPLETE);
        if (shared && toOne.shape == Shape.ENTITY && (toOne.path.contains(".") || toOne.path.startsWith("free"))) {
            boolean pair = toOne.columns.contains(",");
            var all = pairs(pair ? read : entities, Form.ROW, Form.CONSTANT, Form.HIT, Form.MISS);
            if (toOne.path.startsWith("unbound")) {
                all.addAll(pairs(pair ? read : entities, Form.SET));
            }
            return all;
        }
        return switch (toOne.path + "/" + toOne.shape) {
            case "byId/ENTITY", "box.byId/ENTITY" -> pairs(List.of(Given.PLAIN_ID),
                    Form.ROW, Form.CONSTANT, Form.HIT, Form.MISS);
            case "unbound.byId/ENTITY", "unbound.byCode/ENTITY" -> pairs(entities, Form.SET);
            case "unbound.target/ENTITY" -> pairs(read, Form.SET);
            case "parent/KEY" -> pairs(entities, Form.ROW, Form.CONSTANT, Form.HIT, Form.MISS);
            case "derived/ENTITY" -> pairs(List.of(Given.PLAIN_ID), Form.SET);
            case "derived/DERIVED" -> {
                var all = pairs(entities, Form.values());
                all.addAll(pairs(List.of(Given.PLAIN_ID), Form.SET));
                yield all;
            }
            default -> List.of();
        };
    }

    private static List<String> pairs(List<Given> given, Form... forms) {
        var all = new ArrayList<String>();
        given.forEach(g -> List.of(forms).forEach(f -> all.add(g + ":" + f)));
        return all;
    }

    /** Whether the write ran. One that ran stored the right key, and any other left the row as it was. */
    private boolean check(SessionFactory sf, ToOne toOne, Class<?> type, Given given, Form form) {
        String write = toOne + " " + given + " " + form;
        try (var s = sf.openSession()) {
            var tx = s.beginTransaction();
            try {
                boolean existing = form == Form.SET || form == Form.HIT;
                if (existing) {
                    nat(s, "insert into mq_object55_row(id," + toOne.columns + ") select 7," + toOne.references
                            + " from mq_object55_target where id=9");
                }
                var before = stored(s, toOne);
                Object value = value(s, given, toOne);
                RuntimeException refused = null;
                sql.clear();
                try {
                    write(s, toOne.path, type, form, value);
                } catch (RuntimeException e) {
                    refused = e;
                } catch (AssertionError e) {
                    refused = new IllegalStateException(e); // the provider's own, with -ea
                }
                // The derived id's own entity is neither the target nor its id: the provider refuses it, whole or not.
                if (given == Given.NO_KEY && !(toOne.path.equals("derived") && toOne.shape == Shape.ENTITY)) {
                    assertThat(refused).as(write).isInstanceOf(ModelQueryDefinitionException.class);
                    assertThat(sql).as(write).isEmpty();
                } else if (toOne.path.equals("unbound.target") && form == Form.SET
                        && (given == Given.PLAIN_ID || given == Given.TEXT)) {
                    assertThat(refused).as(write).isInstanceOf(ModelQueryDefinitionException.class)
                            .hasMessageContainingAll("MQ1004", "unbound.target", "not an entity");
                }
                if (refused != null) {
                    assertThat(stored(s, toOne)).as(write).isEqualTo(before);
                    return false;
                }
                var key = form == Form.MISS ? "null" + (toOne.columns.contains(",") ? ",null" : "") : toOne.references;
                assertThat(stored(s, toOne)).as(write).isEqualTo(
                        rows(s, "select " + key + " from mq_object55_target where id=8"));
                return true;
            } finally {
                tx.rollback();
            }
        }
    }

    private static String stored(Session s, ToOne toOne) {
        return rows(s, "select " + toOne.columns + " from mq_object55_row where id=7");
    }

    private static String rows(Session s, String query) {
        return s.doReturningWork(c -> {
            try (var statement = c.createStatement(); var rs = statement.executeQuery(query)) {
                var rows = new StringBuilder();
                while (rs.next()) {
                    for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                        rows.append(rs.getString(i)).append(',');
                    }
                }
                return rows.toString();
            }
        });
    }

    private static Object value(Session s, Given given, ToOne toOne) {
        Object target = target(s, given, toOne.references.startsWith("id"));
        if (!(target instanceof Target entity) || toOne.shape == Shape.ENTITY) {
            return target;
        }
        if (toOne.shape == Shape.DERIVED) {
            var derived = new Derived();
            derived.target = entity;
            return derived;
        }
        var key = new ParentKey();
        key.target = entity;
        key.seq = 5L;
        if (toOne.shape == Shape.KEY) {
            return key;
        }
        var parent = new Parent();
        parent.id = key;
        return parent;
    }

    private static Object target(Session s, Given given, boolean byId) {
        switch (given) {
            case LOADED:
                return s.find(Target.class, 8L);
            case PROXY:
                return s.getReference(Target.class, 8L);
            case DETACHED:
                var found = s.find(Target.class, 8L);
                s.detach(found);
                return found;
            case PLAIN_ID:
                return 8L;
            case TEXT:
                return "x";
            default:
                var target = new Target();
                if (given == Given.COMPLETE || !byId) {
                    target.id = 8L;
                }
                if (given == Given.COMPLETE || byId) {
                    target.firstCode = 1L;
                    target.lastCode = 2L;
                }
                return target;
        }
    }

    /** The value need not be of {@code type}, as after an unchecked cast in a caller's own code. */
    @SuppressWarnings("unchecked")
    private static <T> void write(Session s, String path, Class<T> type, Form form, Object given) {
        T value = (T) given;
        var column = ColumnField.of(Long.class, ROOT, path, type);
        var executor = ModelQueryExecutor.create(s, Row.class, ModelQueryConfig.defaults());
        var keys = InsertColumns.<Long, Row>of(ROOT).addKey(ID, n -> n);
        var rows = ValuesInsert.builder(keys, Long.class, List.of(7L));
        switch (form) {
            case SET -> executor.update(ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
                    .set(column, value).whereKey(7L).build());
            case ROW -> executor.insert(ValuesInsert.builder(keys.add(column, n -> value), Long.class,
                    List.of(7L)).build());
            case CONSTANT -> executor.insert(rows.set(column, value).build());
            default -> executor.insert(rows.onConflict(ID).doUpdate(u -> u.set(column, value)).build());
        }
    }

    private static void nat(Session s, String sql) {
        s.createNativeMutationQuery(sql).executeUpdate();
    }
}
