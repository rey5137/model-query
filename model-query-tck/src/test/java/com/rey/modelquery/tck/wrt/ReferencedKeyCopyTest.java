package com.rey.modelquery.tck.wrt;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ForeignKeyLookup;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.ConstraintMode;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToOne;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Path;
import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.hibernate.Session;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;
import org.hibernate.annotations.Struct;
import org.hibernate.cfg.Configuration;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.type.SqlTypes;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/** Copies between two to-ones of one target, whose foreign keys reference the same attributes of it or others. */
class ReferencedKeyCopyTest {
    private static final String NATIVE = "use a parameterized native update that sets every foreign key column";

    @Embeddable
    static class Key implements Serializable {
        Long a;
        Long b;
    }

    @Embeddable
    static class Pair {
        Long p;
        Long q;
    }

    @Entity
    @Table(name = "mq_ref64_target")
    @DiscriminatorValue("T")
    static class Target {
        @EmbeddedId Key id;
        Long x;
        Long y;
        Long z;
        Long w;
        @Embedded
        @AttributeOverride(name = "p", column = @Column(name = "ap"))
        @AttributeOverride(name = "q", column = @Column(name = "aq"))
        Pair alt;
        @Embedded
        @AttributeOverride(name = "p", column = @Column(name = "bp"))
        @AttributeOverride(name = "q", column = @Column(name = "bq"))
        Pair mark;
        @Embedded
        @AttributeOverride(name = "a", column = @Column(name = "next_a"))
        @AttributeOverride(name = "b", column = @Column(name = "next_b"))
        Key next;
        // No constraint anywhere: the database must not be what stops a wrong key
        @OneToOne
        @JoinColumn(name = "owner_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Owner owner;
    }

    @Entity
    @DiscriminatorValue("S")
    static class Special extends Target {}

    /** The metamodel reports no entity as the type of these two. */
    @MappedSuperclass
    static class Held<T> {
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "va", referencedColumnName = "a"),
                @JoinColumn(name = "vb", referencedColumnName = "b")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        T held;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "vx", referencedColumnName = "x"),
                @JoinColumn(name = "vy", referencedColumnName = "y")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        T heldCode;
    }

    @Embeddable
    static class Place {
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "pna", referencedColumnName = "a"),
                @JoinColumn(name = "pnb", referencedColumnName = "b")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Target near;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "pcx", referencedColumnName = "x"),
                @JoinColumn(name = "pcy", referencedColumnName = "y")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Target code;
    }

    @Entity
    @Table(name = "mq_ref64_owner")
    static class Owner extends Held<Target> {
        @Id Long id;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "na", referencedColumnName = "a"),
                @JoinColumn(name = "nb", referencedColumnName = "b")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Target near;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "fa", referencedColumnName = "a"),
                @JoinColumn(name = "fb", referencedColumnName = "b")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Target far;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "cx", referencedColumnName = "x"),
                @JoinColumn(name = "cy", referencedColumnName = "y")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Target code;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "ox", referencedColumnName = "x"),
                @JoinColumn(name = "oy", referencedColumnName = "y")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Target other;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "zz", referencedColumnName = "z"),
                @JoinColumn(name = "zw", referencedColumnName = "w")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Target marked;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "ap", referencedColumnName = "ap"),
                @JoinColumn(name = "aq", referencedColumnName = "aq")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Target byAlt;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "apb", referencedColumnName = "ap"),
                @JoinColumn(name = "aqb", referencedColumnName = "aq")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Target byAlt2;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "bp", referencedColumnName = "bp"),
                @JoinColumn(name = "bq", referencedColumnName = "bq")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Target byMark;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "xa", referencedColumnName = "next_a"),
                @JoinColumn(name = "xb", referencedColumnName = "next_b")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Target byNext;
        @OneToOne(mappedBy = "owner") Target inverse;
        @ManyToOne
        @JoinColumn(name = "parent", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Owner parent;
        Long stamp;
        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumns({@JoinColumn(name = "ma", referencedColumnName = "a"),
                @JoinColumn(name = "mb", referencedColumnName = "b")})
        Target missing;
        @Embedded Place place;
    }

    /** The columns of each to-one, the number of the first target attribute they reference, and the stored target. */
    private record Columns(String columns, int attribute, int target) {}

    private static final Map<String, Columns> COLUMNS = new TreeMap<>(Map.ofEntries(
            entry("near", new Columns("na,nb", 1, 1)), entry("far", new Columns("fa,fb", 1, 2)),
            entry("code", new Columns("cx,cy", 3, 3)), entry("other", new Columns("ox,oy", 3, 4)),
            entry("marked", new Columns("zz,zw", 5, 5)), entry("place.near", new Columns("pna,pnb", 1, 6)),
            entry("place.code", new Columns("pcx,pcy", 3, 7)), entry("held", new Columns("va,vb", 1, 10)),
            entry("heldCode", new Columns("vx,vy", 3, 11)), entry("byAlt", new Columns("ap,aq", 7, 12)),
            entry("byAlt2", new Columns("apb,aqb", 7, 13)), entry("byMark", new Columns("bp,bq", 9, 14)),
            entry("byNext", new Columns("xa,xb", 11, 15))));
    private static final int INCOMING = 8;
    private static final int INVERSE = 9;
    private static final int TARGETS = 15;

    /** Every attribute of every target has a value of its own, so a key shows which attribute it was read from. */
    private static String key(String toOne, int target) {
        int first = target * 100 + COLUMNS.get(toOne).attribute();
        return first + "|" + (first + 1);
    }

    private static String columns() {
        return COLUMNS.values().stream().map(Columns::columns).collect(Collectors.joining(","));
    }

    private static void seed(InsertProbes p) {
        for (int k = 1; k <= TARGETS; k++) {
            int n = k * 100;
            p.jdbc("insert into mq_ref64_target(dtype,a,b,x,y,z,w,ap,aq,bp,bq,next_a,next_b,owner_id) values ('S',"
                    + IntStream.rangeClosed(1, 12).mapToObj(i -> "" + (n + i)).collect(Collectors.joining(",")) + ","
                    + (k == INVERSE ? "7" : "null") + ")");
        }
        p.jdbc("insert into mq_ref64_owner(id,parent," + columns() + ") values (7,7," + COLUMNS.entrySet().stream()
                .map(e -> key(e.getKey(), e.getValue().target()).replace('|', ',')).collect(Collectors.joining(","))
                + ")");
    }

    private static String row(String changed, String key) {
        return COLUMNS.entrySet().stream()
                .map(e -> e.getKey().equals(changed) ? key : key(e.getKey(), e.getValue().target()))
                .collect(Collectors.joining("|"));
    }

    private static String stored(InsertProbes p) {
        return p.rows("select " + columns() + " from mq_ref64_owner").get(0);
    }

    enum Form {
        BULK, STORED, INCOMING
    }

    @SuppressWarnings("unchecked")
    private static <T> Path<T> at(Path<?> path, String name) {
        while (path.getParentPath() != null) {
            path = path.getParentPath();
        }
        for (String part : name.split("\\.")) {
            path = path.get(part);
        }
        return (Path<T>) path;
    }

    private static <T> void write(InsertProbes p, Form form, String dest, Class<T> type, String source) {
        var root = TableField.root(Owner.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, dest, type);
        p.factory().inTransaction(s -> {
            var executor = ModelQueryExecutor.create(s, Owner.class, ModelQueryConfig.defaults());
            if (form == Form.BULK) {
                executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .setExpression(column, (old, cb) -> at(old, source)).all().build());
                return;
            }
            var columns = InsertColumns.<Long, Owner>of(root).addKey(id, n -> n);
            if (form == Form.INCOMING) {
                String toOne = source.replace(".id", "");
                var key = new Key();
                key.a = INCOMING * 100L + 1;
                key.b = INCOMING * 100L + 2;
                var target = s.find(Target.class, key);
                columns = toOne.indexOf('.') < 0
                        ? columns.add(ColumnField.of(Long.class, root, toOne, Key.class), n -> key)
                        : columns.add(ColumnField.of(Long.class, root, toOne, Target.class), n -> target);
                p.forget();
            }
            executor.insert(ValuesInsert.builder(columns, Long.class, List.of(7L)).onConflict(id)
                    .doUpdate(u -> u.setExpression(column, (old, in, cb) -> at(form == Form.STORED ? old : in, source)))
                    .anyUniqueKey().build());
        });
    }

    /** The copy stores the key of the target that {@code source} names, whichever attributes each key references. */
    private static void runs(InsertProbes p, Form form, String dest, Class<?> type, String source) {
        String toOne = source.replace(".id", "");
        write(p, form, dest, type, source);
        assertThat(stored(p)).as("%s %s from %s", form, dest, source).isEqualTo(row(dest,
                key(dest, form == Form.INCOMING ? INCOMING : COLUMNS.get(toOne).target())));
        restore(p);
    }

    private static void refused(InsertProbes p, Form form, String dest, Class<?> type, String source,
            String... message) {
        p.forget();
        assertThatThrownBy(() -> write(p, form, dest, type, source)).as("%s %s from %s", form, dest, source)
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> assertThat(e.code())
                        .isEqualTo(form == Form.BULK ? MqCode.MQ1609 : MqCode.MQ1804))
                .hasMessageContaining("Owner." + dest).hasMessageContainingAll(message);
        assertThat(p.statements()).as("%s %s from %s", form, dest, source).isEmpty();
        assertThat(stored(p)).isEqualTo(row(null, null));
    }

    private static void restore(InsertProbes p) {
        p.jdbc("delete from mq_ref64_owner");
        p.jdbc("delete from mq_ref64_target");
        seed(p);
    }

    private static InsertProbes open(TckDatabase db) {
        var p = InsertProbes.withRoots(db, Target.class, Special.class, Owner.class);
        seed(p);
        return p;
    }

    @SuppressWarnings("unchecked")
    private static Expression<Target> foreignKey(Path<?> old, CriteriaBuilder cb) {
        Expression<?> fk = ((HibernateCriteriaBuilder) cb).fk(at(old, "far"));
        return (Expression<Target>) fk;
    }

    @TckTest
    void ac_wrt_69_bulk_copies_require_an_entity_expression_and_an_entity_column(TckDatabase db) {
        try (var p = open(db)) {
            refused(p, Form.BULK, "near", Target.class, "far.alt", "several columns");
            refused(p, Form.BULK, "near", Target.class, "far.id", "several columns");
            p.forget();
            assertThatThrownBy(() -> write(p, Form.BULK, "near", Key.class, "far.id"))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1001))
                    .hasMessageContaining("declared Key");
            assertThat(p.statements()).isEmpty();
            assertThat(stored(p)).isEqualTo(row(null, null));
            refused(p, Form.BULK, "held", Object.class, "far", "several columns");
            var root = TableField.root(Owner.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var near = ColumnField.of(Long.class, root, "near", Target.class);
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .setExpression(near, (old, cb) -> foreignKey(old, cb)).all().build();
            p.forget();
            assertThatThrownBy(() -> p.factory().inTransaction(s ->
                    ModelQueryExecutor.create(s, Owner.class, ModelQueryConfig.defaults()).update(update)))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1609))
                    .hasMessageContainingAll("Owner.near", "several columns");
            assertThat(p.statements()).isEmpty();
            assertThat(stored(p)).isEqualTo(row(null, null));
        }
    }

    @TckTest
    void ac_wrt_69_bulk_checks_the_expression_of_each_execution(TckDatabase db) {
        Assumptions.assumeTrue(InsertProbes.hibernateMajor() == 7);
        try (var p = open(db)) {
            var root = TableField.root(Owner.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var near = ColumnField.of(Long.class, root, "near", Target.class);
            var second = new AtomicBoolean();
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .setExpression(near, (old, cb) -> at(old, second.get() ? "far.alt" : "far")).all().build();
            p.factory().inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, Owner.class, ModelQueryConfig.defaults());
                executor.update(update);
                second.set(true);
                p.forget();
                assertThatThrownBy(() -> executor.update(update))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1609))
                        .hasMessageContaining("Owner.near");
                assertThat(p.statements()).isEmpty();
            });
            assertThat(stored(p)).isEqualTo(row("near", key("near", 2)));
        }
    }

    @TckTest
    void ac_wrt_69_a_bulk_destination_that_references_other_attributes_is_refused(TckDatabase db) {
        try (var p = open(db)) {
            String reason = InsertProbes.hibernateMajor() == 6 ? "repeats the first column" : "several columns";
            for (String dest : List.of("code", "place.code")) {
                for (String source : List.of("near", "inverse", "other", "code", "parent.other", "marked")) {
                    refused(p, Form.BULK, dest, Target.class, source, reason, NATIVE);
                }
            }
            p.jdbc("update mq_ref64_owner set cx=103, cy=104");
            assertThat(stored(p)).isEqualTo(row("code", key("code", COLUMNS.get("near").target())));
        }
    }

    @TckTest
    void ac_wrt_69_a_bulk_entity_expression_copies_the_id(TckDatabase db) {
        try (var p = open(db)) {
            for (var copy : List.of(List.of("near", "far"), List.of("near", "near"),
                    List.of("place.near", "near"), List.of("near", "place.near"))) {
                String dest = copy.get(0);
                if (InsertProbes.hibernateMajor() == 7) {
                    runs(p, Form.BULK, dest, Target.class, copy.get(1));
                } else {
                    refused(p, Form.BULK, dest, Target.class, copy.get(1), "repeats the first column");
                }
            }
        }
    }

    @TckTest
    void ac_wrt_69_a_conflict_assigns_the_embedded_id_only_at_the_root(TckDatabase db) {
        try (var p = open(db)) {
            for (var form : List.of(Form.STORED, Form.INCOMING)) {
                for (var dest : List.of("place.near", "place.code")) {
                    for (var source : List.of("far", "far.id")) {
                        refused(p, form, dest, Target.class, source, "several columns");
                        refused(p, form, dest, Key.class, source,
                                dest.equals("place.code") ? "by its target's id" : "several columns");
                    }
                }
                for (String dest : List.of("near", "near.id")) {
                    String toOne = "near";
                    Class<?> type = dest.equals("near") ? Target.class : Key.class;
                    if (InsertProbes.hibernateMajor() == 7) {
                        write(p, form, dest, type, "far");
                        assertThat(stored(p)).isEqualTo(row(toOne, key("near", form == Form.INCOMING ? INCOMING : 2)));
                        restore(p);
                    }
                    write(p, form, dest, type, "far.id");
                    assertThat(stored(p)).isEqualTo(row(toOne, key("near", form == Form.INCOMING ? INCOMING : 2)));
                    restore(p);
                }
            }
        }
    }

    @Entity
    @Table(name = "mq_ref64_joined")
    @SecondaryTable(name = "mq_ref64_secondary")
    static class JoinedOwner {
        @Id Long id;
        Long stamp;
        @ManyToOne
        @JoinColumns({@JoinColumn(name = "na", referencedColumnName = "a"),
                @JoinColumn(name = "nb", referencedColumnName = "b")})
        Target near;
        @ManyToOne
        @JoinTable(name = "mq_ref64_link", joinColumns = @JoinColumn(name = "owner_id"),
                inverseJoinColumns = {@JoinColumn(name = "la", referencedColumnName = "a"),
                        @JoinColumn(name = "lb", referencedColumnName = "b")})
        Target linked;
        @ManyToOne
        @JoinColumns({@JoinColumn(name = "sa", referencedColumnName = "a", table = "mq_ref64_secondary"),
                @JoinColumn(name = "sb", referencedColumnName = "b", table = "mq_ref64_secondary")})
        Target secondary;
    }

    @TckTest
    void ac_wrt_69_a_join_table_or_secondary_table_cannot_supply_a_local_id(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, Target.class, Special.class, Owner.class, JoinedOwner.class)) {
            seed(p);
            p.jdbc("insert into mq_ref64_joined(id,na,nb,stamp) values (7,101,102,77),(8,101,102,77)");
            p.jdbc("insert into mq_ref64_link(owner_id,la,lb) values (7,201,202)");
            p.jdbc("insert into mq_ref64_secondary(id,sa,sb) values (7,201,202)");
            var root = TableField.root(JoinedOwner.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var near = ColumnField.of(Long.class, root, "near", Target.class);
            var stamp = ColumnField.of(Long.class, root, "stamp", Long.class);
            for (String source : List.of("linked", "secondary")) {
                var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .setExpression(near, (old, cb) -> at(old, source)).set(stamp, 5L).all().build();
                p.forget();
                assertThatThrownBy(() -> p.factory().inTransaction(s ->
                        ModelQueryExecutor.create(s, JoinedOwner.class, ModelQueryConfig.defaults()).update(update)))
                        .as(source).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1609))
                        .hasMessageContainingAll("JoinedOwner.near", "several columns", NATIVE);
                assertThat(p.statements()).as(source).isEmpty();
                assertThat(p.rows("select id,na,nb,stamp from mq_ref64_joined order by id"))
                        .as(source).containsExactly("7|101|102|77", "8|101|102|77");
            }
        }
    }

    private static void seedNullSource(InsertProbes p) {
        p.jdbc("update mq_ref64_owner set stamp=77,ma=201,mb=202");
        p.jdbc("insert into mq_ref64_owner(id,na,nb,stamp) values (8,101,102,77)");
    }

    private static List<String> copiedRows(InsertProbes p) {
        return p.rows("select id,na,nb,stamp from mq_ref64_owner order by id");
    }

    @TckTest
    void ac_wrt_69_only_a_local_id_copies_a_null_source_and_updates_both_rows(TckDatabase db) {
        try (var p = open(db)) {
            seedNullSource(p);
            var root = TableField.root(Owner.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var near = ColumnField.of(Long.class, root, "near", Target.class);
            var stamp = ColumnField.of(Long.class, root, "stamp", Long.class);
            for (String source : List.of("code", "place.code", "treat", "parent.far", "join", "missing",
                    "inverse", "far")) {
                var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .setExpression(near, (old, cb) -> switch (source) {
                            case "treat" -> cb.treat(ReferencedKeyCopyTest.<Target>at(old, "far"), Special.class);
                            case "join" -> ((From<?, ?>) old.getParentPath()).join("far");
                            default -> at(old, source);
                        }).set(stamp, 5L).all().build();
                p.forget();
                if (source.equals("far") && InsertProbes.hibernateMajor() == 7) {
                    p.factory().inTransaction(s -> assertThat(ModelQueryExecutor.create(s, Owner.class,
                            ModelQueryConfig.defaults()).update(update)).isEqualTo(2));
                    assertThat(copiedRows(p)).containsExactly("7|201|202|5", "8|null|null|5");
                } else {
                    assertThatThrownBy(() -> p.factory().inTransaction(s ->
                            ModelQueryExecutor.create(s, Owner.class, ModelQueryConfig.defaults()).update(update)))
                            .as(source).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ1609))
                            .hasMessageContainingAll("Owner.near", InsertProbes.hibernateMajor() == 6
                                    ? "repeats the first column" : "whose own column holds the id",
                                    "assigns each id attribute separately", NATIVE);
                    assertThat(p.statements()).as(source).isEmpty();
                    assertThat(copiedRows(p)).as(source).containsExactly("7|101|102|77", "8|101|102|77");
                }
            }
        }
    }

    @TckTest
    void ac_wrt_63_a_later_chunk_can_refuse_a_different_expression(TckDatabase db) {
        Assumptions.assumeTrue(InsertProbes.hibernateMajor() == 7);
        try (var p = open(db)) {
            seedNullSource(p);
            var root = TableField.root(Owner.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var near = ColumnField.of(Long.class, root, "near", Target.class);
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .setExpression(near, (old, cb) -> at(old, p.statements().stream()
                            .anyMatch(sql -> sql.contains("update mq_ref64_owner")) ? "far.alt" : "far"))
                    .all().chunked(ChunkOptions.size(1)).build();
            p.forget();
            p.factory().inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, Owner.class, ModelQueryConfig.defaults());
                assertThatThrownBy(() -> executor.update(update))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1609))
                        .hasMessageContaining("Owner.near");
                assertThat(p.statements()).filteredOn(sql -> sql.contains("update mq_ref64_owner")).hasSize(1);
            });
            assertThat(copiedRows(p)).containsExactly("7|201|202|77", "8|101|102|77");
        }
    }

    @TckTest
    void ac_wrt_69_a_source_needs_local_id_answers_and_the_updated_root(TckDatabase db) {
        record Answers(boolean mapped, boolean local) implements ForeignKeyLookup {
            @Override
            public Answer answer(Class<?> entity, String path) {
                return !local && path.startsWith("far.") ? Answer.UNKNOWN : Answer.LOCAL_COLUMN;
            }

            @Override
            public KeyAssignment assignment(Class<?> entity, String path) {
                return KeyAssignment.WHOLE;
            }

            @Override
            public Optional<ForeignKeyMapping> mapping(Class<?> entity, String path) {
                return !mapped && path.equals("far") ? Optional.empty()
                        : Optional.of(new ForeignKeyMapping(2, true, false, ForeignKeyMapping.Storage.COLUMNS));
            }
        }
        try (var p = open(db)) {
            var cb = p.factory().getCriteriaBuilder();
            var other = cb.createQuery(Owner.class).from(Owner.class);
            var root = TableField.root(Owner.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var near = ColumnField.of(Long.class, root, "near", Target.class);
            var copy = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .setExpression(near, (old, b) -> at(old, "far")).all().build();
            var foreign = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .setExpression(near, (old, b) -> at(other, "far")).all().build();
            var local = new Answers(true, true);
            copy.checkForeignKeys(cb, RenderOptions.portable(), (type, key) -> null, local);
            for (var lookup : List.of(new Answers(false, true), new Answers(true, false), local)) {
                var update = lookup == local ? foreign : copy;
                assertThatThrownBy(() -> update.checkForeignKeys(cb, RenderOptions.portable(),
                        (type, key) -> null, lookup)).as(lookup.toString())
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1609))
                        .hasMessageContaining("whose own column holds the id");
            }
        }
    }

    @TckTest
    void ac_wrt_69_an_unreported_width_passes_the_copy_check(TckDatabase db) {
        try (var p = open(db)) {
            var root = TableField.root(Owner.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var code = ColumnField.of(Long.class, root, "code", Target.class);
            var builder = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
            var copy = builder.setExpression(code, (old, cb) -> at(old, "near")).all().build();
            ForeignKeyLookup silent = (entity, path) -> ForeignKeyLookup.Answer.UNKNOWN;
            copy.checkForeignKeys(p.factory().getCriteriaBuilder(), RenderOptions.portable(), (type, key) -> null,
                    silent);
        }
    }

    @TckTest
    void ac_wrt_69_a_subclass_a_parameter_and_null_copy_the_id(TckDatabase db) {
        Assumptions.assumeTrue(InsertProbes.hibernateMajor() == 7);
        try (var p = open(db)) {
            var root = TableField.root(Owner.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var near = ColumnField.of(Long.class, root, "near", Target.class);
            for (String kind : List.of("subclass", "parameter", "null")) {
                var failure = catchThrowable(() -> p.factory().inTransaction(s -> {
                    var key = new Key();
                    key.a = 201L;
                    key.b = 202L;
                    var target = s.find(Special.class, key);
                    var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                            .setExpression(near, (old, cb) -> switch (kind) {
                                case "subclass" -> cb.literal(target);
                                case "parameter" -> ((HibernateCriteriaBuilder) cb).value((Target) target);
                                default -> cb.nullLiteral(Target.class);
                            }).all().build();
                    ModelQueryExecutor.create(s, Owner.class, ModelQueryConfig.defaults()).update(update);
                }));
                assertThat(failure).as(kind).isNull();
                assertThat(stored(p)).as(kind).isEqualTo(row("near", kind.equals("null") ? "null|null" : "201|202"));
                restore(p);
            }
        }
    }

    @TckTest
    void ac_wrt_69_an_explicit_embeddable_value_is_assigned_at_the_root(TckDatabase db) {
        try (var p = open(db)) {
            refused(p, Form.BULK, "byMark", Target.class, "byAlt.alt", "several columns", NATIVE);
            refused(p, Form.BULK, "near", Target.class, "byAlt.alt", "several columns", "JPQL update");
            // A value of the key's own class, for a column of that class, is a key that the caller names
            write(p, Form.STORED, "near", Key.class, "byNext.next");
            assertThat(stored(p)).isEqualTo(row("near", key("byNext", COLUMNS.get("byNext").target())));
        }
    }

    @TckTest
    void ac_wrt_69_a_conflict_expression_is_called_once_for_each_statement(TckDatabase db) {
        try (var p = open(db)) {
            var root = TableField.root(Owner.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var near = ColumnField.of(Long.class, root, "near", Key.class);
            var calls = new AtomicInteger();
            var insert = ValuesInsert.builder(InsertColumns.<Long, Owner>of(root).addKey(id, n -> n), Long.class,
                    List.of(7L)).onConflict(id).doUpdate(u -> u.setExpression(near, (old, in, cb) -> {
                        int target = calls.incrementAndGet();
                        var key = new Key();
                        key.a = target * 100L + 1;
                        key.b = target * 100L + 2;
                        return cb.literal(key);
                    })).anyUniqueKey().build();
            for (int execution = 1; execution <= 3; execution++) {
                p.factory().inTransaction(s -> ModelQueryExecutor.create(s, Owner.class, ModelQueryConfig.defaults())
                        .insert(insert));
                assertThat(calls).hasValue(execution);
                assertThat(stored(p)).isEqualTo(row("near", key("near", execution)));
            }
        }
    }

    @Embeddable
    static class Part64 {
        @ManyToOne @JoinColumn(name = "k1") AggregateValueTest.Customer one;
        @ManyToOne @JoinColumn(name = "k2") AggregateValueTest.Customer two;
        @ManyToOne
        @JoinColumn(name = "da", referencedColumnName = "a")
        @JoinColumn(name = "db", referencedColumnName = "b")
        AggregateValueTest.Pair dest;
        @ManyToOne
        @JoinColumn(name = "sa", referencedColumnName = "a")
        @JoinColumn(name = "sb", referencedColumnName = "b")
        AggregateValueTest.Pair src;
        Long stamp;
    }

    @Embeddable
    static class JsonInJson {
        @JdbcTypeCode(SqlTypes.JSON) Part64 in;
        Long own;
    }

    @Embeddable
    static class PlainInJson {
        @Embedded Part64 in;
        Long own;
    }

    @Embeddable
    static class JsonInStruct {
        @Column(name = "body") @JdbcTypeCode(SqlTypes.JSON) Part64 in;
        Long own;
    }

    /** No entities here: some dialects cannot boot them, so only their own unit registers them. */
    @Table(name = "mq_ref64_json")
    static class JsonRow {
        @Id Long id;
        @JdbcTypeCode(SqlTypes.JSON) JsonInJson d;
    }

    @Table(name = "mq_ref64_plain")
    static class PlainRow {
        @Id Long id;
        @JdbcTypeCode(SqlTypes.JSON) PlainInJson d;
    }

    @Table(name = "mq_ref64_struct")
    static class StructRow {
        @Id Long id;
        @Struct(name = "mq_ref64_holder", attributes = {"body", "own"}) JsonInStruct d;
    }

    private static final String DOCUMENT = "{\"k1\":1,\"k2\":3,\"da\":1,\"db\":2,\"sa\":3,\"sb\":4,\"stamp\":77}";

    @Test
    void ac_wrt_69_a_generated_copy_into_a_document_keeps_its_members_on_postgresql() throws Exception {
        var db = TckDatabases.get(TckTarget.postgresql("17"));
        document(db, JsonRow.class, "{\"in\":" + DOCUMENT + ",\"own\":5}", "cast(? as jsonb)", "d", false);
        document(db, PlainRow.class, "{\"in\":" + DOCUMENT + ",\"own\":5}", "cast(? as jsonb)", "d", true);
        document(db, StructRow.class, DOCUMENT, "row(cast(? as jsonb),5)::mq_ref64_holder", "(d).body", true);
    }

    @Test
    void ac_wrt_69_a_generated_copy_into_a_document_keeps_its_members_on_h2_and_mysql() throws Exception {
        Assumptions.assumeTrue(InsertProbes.hibernateMajor() != 6, "6.6 cannot boot a JSON aggregate there");
        for (var target : List.of(TckTarget.h2(), TckTarget.mysql("8.4"))) {
            String cast = target.equals(TckTarget.h2()) ? "? format json" : "cast(? as json)";
            for (Class<?> entity : List.of(JsonRow.class, PlainRow.class)) {
                document(TckDatabases.get(target), entity, "{\"in\":" + DOCUMENT + ",\"own\":5}", cast, "d",
                        entity == PlainRow.class);
            }
        }
    }

    /** Every expression on a key of a document, whose members the provider writes alone unless {@code nested}. */
    private static <E> void document(TckDatabase db, Class<E> entity, String json, String cast, String projection,
            boolean nested) throws Exception {
        String table = entity.getAnnotation(Table.class).name();
        var cfg = new Configuration().setProperty("hibernate.connection.url", db.jdbcUrl())
                .setProperty("hibernate.connection.username", db.username())
                .setProperty("hibernate.connection.password", db.password())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .addInputStream(new ByteArrayInputStream(("<entity-mappings version=\"3.1\" "
                        + "xmlns=\"https://jakarta.ee/xml/ns/persistence/orm\">"
                        + Stream.of(AggregateValueTest.Customer.class, AggregateValueTest.Pair.class, entity)
                                .map(type -> "<entity class=\"" + type.getName() + "\" access=\"FIELD\"/>")
                                .collect(Collectors.joining()) + "</entity-mappings>")
                        .getBytes(StandardCharsets.UTF_8)));
        try (var sf = cfg.buildSessionFactory(); var c = db.getConnection(); var sql = c.createStatement()) {
            sql.executeUpdate("insert into mq_agg48_pair(a,b,x,y) values (1,2,5,6),(3,4,7,8)");
            sql.executeUpdate("insert into mq_agg48_customer(id,code) values (1,12),(3,34)");
            try (var seed = c.prepareStatement("insert into " + table + "(id,d) values (7," + cast + ")")) {
                seed.setString(1, json);
                seed.executeUpdate();
            }
            var before = members(sql, "select " + projection + " from " + table);
            if (nested) {
                var value = new ForeignKeyColumnCountTest.Key();
                value.a = 3L;
                value.b = 4L;
                for (boolean bulk : List.of(true, false)) {
                    for (var key : Arrays.asList(value, null)) {
                        try (var s = sf.openSession()) {
                            var tx = s.beginTransaction();
                            assertThatThrownBy(() -> assignKey(s, bulk, entity, key))
                                    .as(entity.getSimpleName() + (bulk ? " bulk " : " conflict ") + (key != null))
                                    .hasMessageContainingAll(bulk ? "MQ1004" : "MQ1804", "d.in.dest", "document",
                                            "native update");
                            tx.rollback();
                        }
                    }
                }
            }
            for (boolean wide : List.of(false, true)) {
                Class<?> target = wide ? AggregateValueTest.Pair.class : AggregateValueTest.Customer.class;
                Class<?> key = wide ? ForeignKeyColumnCountTest.Key.class : Long.class;
                String dest = "d.in." + (wide ? "dest" : "one");
                String source = "d.in." + (wide ? "src" : "two");
                for (String copy : List.of("toOne", "id", "null", "nullId")) {
                    for (Class<?> type : List.of(target, key)) {
                        for (boolean bulk : List.of(true, false)) {
                            String label = entity.getSimpleName() + " " + dest + " " + copy + " "
                                    + type.getSimpleName() + (bulk ? " bulk" : " conflict");
                            BiFunction<Path<?>, CriteriaBuilder, Expression<?>> value = (row, cb) -> switch (copy) {
                                case "toOne" -> at(row, source);
                                case "id" -> at(row, source + ".id");
                                case "null" -> cb.nullLiteral(target);
                                default -> cb.nullLiteral(key);
                            };
                            Throwable failure;
                            List<String> after;
                            try (var s = sf.openSession()) {
                                var tx = s.beginTransaction();
                                failure = catchThrowable(() -> assign(s, bulk, entity, dest, type, value));
                                after = failure != null ? before : s.doReturningWork(work -> {
                                    try (var read = work.createStatement()) {
                                        return members(read, "select " + projection + " from " + table);
                                    }
                                });
                                tx.rollback();
                            }
                            if (nested) {
                                assertThat(failure).as(label).isInstanceOf(ModelQueryDefinitionException.class);
                            } else if (!wide && type == target && (bulk ? !copy.equals("id") : true)) {
                                assertThat(failure).as(label).isNull();
                            }
                            if (failure == null) {
                                var right = new ArrayList<>(before);
                                right.removeAll(wide ? List.of("\"da\":1", "\"db\":2") : List.of("\"k1\":1"));
                                if (!copy.startsWith("null")) {
                                    right.addAll(wide ? List.of("\"da\":3", "\"db\":4") : List.of("\"k1\":3"));
                                }
                                assertThat(after).as(label).containsExactlyInAnyOrderElementsOf(right);
                            }
                        }
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <E, T> void assign(Session s, boolean bulk, Class<E> entity, String dest, Class<T> type,
            BiFunction<Path<?>, CriteriaBuilder, Expression<?>> value) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, dest, type);
        var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
        if (bulk) {
            executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id)).setExpression(column,
                    (old, cb) -> (Expression<T>) value.apply(old, cb)).all().build());
        } else {
            executor.insert(ValuesInsert.builder(InsertColumns.<Long, E>of(root).addKey(id, n -> n), Long.class,
                    List.of(7L)).onConflict(id).doUpdate(u -> u.setExpression(column,
                            (old, in, cb) -> (Expression<T>) value.apply(old, cb))).anyUniqueKey().build());
        }
    }

    private static <E> void assignKey(Session s, boolean bulk, Class<E> entity, ForeignKeyColumnCountTest.Key key) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, "d.in.dest", ForeignKeyColumnCountTest.Key.class);
        var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
        if (bulk) {
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
            executor.update((key == null ? update.setNull(column) : update.set(column, key)).all().build());
        } else {
            executor.insert(ValuesInsert.builder(InsertColumns.<Long, E>of(root).addKey(id, n -> n), Long.class,
                    List.of(7L)).onConflict(id).doUpdate(
                            u -> key == null ? u.setNull(column) : u.set(column, key)).anyUniqueKey().build());
        }
    }

    /** The document's members that hold a value, whatever holds them. */
    private static List<String> members(Statement statement, String query) throws SQLException {
        try (var rows = statement.executeQuery(query)) {
            assertThat(rows.next()).isTrue();
            return Arrays.stream(rows.getString(1).replaceAll("[ {}]|\"in\":", "").split(","))
                    .filter(member -> !member.endsWith(":null")).sorted().toList();
        }
    }
}
