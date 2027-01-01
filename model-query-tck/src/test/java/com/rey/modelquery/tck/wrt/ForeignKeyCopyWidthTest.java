package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Box;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.GenericId;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.GenericRef;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Pair;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Row;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Wider;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.WiderPlace;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Key;
import jakarta.persistence.AssociationOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.MapsId;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.JoinColumnOrFormula;
import org.hibernate.annotations.JoinFormula;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

class ForeignKeyCopyWidthTest {
    private static final String NATIVE = "use a parameterized native update that sets every foreign key column";
    private static final String LOADED = "the loaded target entity";

    @Test
    void ac_wrt_63_advice_uses_the_stored_key_even_when_it_is_not_the_id() {
        // XML registers the isolated fixtures, including a target with no @Entity.
        var xml = new StringBuilder("""
                <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                """);
        for (var type : List.of(Alternate.class, Root.class, InPlace.class, Variable.class, VariablePlace.class,
                Single.class, SingleRef.class, FaceRef.class, Base.class, Sub.class, SubRef.class, BaseRef.class,
                XmlTarget.class, XmlRoot.class, XmlPlace.class, Formula.class, FormulaPlace.class, Line.class,
                LineRef.class)) {
            xml.append("<entity class=\"").append(type.getName()).append("\" access=\"FIELD\"/>");
        }
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:copy-advice")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").addAnnotatedClass(Pair.class)
                .addAnnotatedClass(ForeignKeyColumnCountTest.Soft.class);
        cfg.addInputStream(new ByteArrayInputStream(xml.append("</entity-mappings>").toString()
                .getBytes(StandardCharsets.UTF_8)));
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                sql(s, "insert into mq_k47_alt (a,b,c1,c2) values (1,2,101,102),(3,4,103,104)");
                sql(s, "insert into mq_k47_single (id,c1,c2) values (1,101,102),(3,103,104)");
                sql(s, "insert into mq_k47_base (id,c1,c2) values (1,101,102),(3,103,104),(11,111,112),(13,113,114)");
                sql(s, "insert into mq_k47_sub (id) values (1),(3)");
                sql(s, "insert into mq_k47_xml (a,b) values (1,2),(3,4)");
                sql(s, "insert into mq_fkw_pair (a,b) values (1,2),(3,2)");
                sql(s, "insert into mq_fkw_soft (id,deleted) values (1,false),(3,false)");
                sql(s, "insert into mq_k47_line (pa,pb) values (1,2),(3,2)");
            });
            assertAll(
                    () -> advice(sf, SingleRef.class, "target", Single.class, NATIVE, null),
                    () -> advice(sf, Root.class, "target", Alternate.class, NATIVE, null),
                    () -> advice(sf, InPlace.class, "place.target", Alternate.class, NATIVE, LOADED),
                    () -> advice(sf, Variable.class, "target", Alternate.class, NATIVE, NATIVE),
                    () -> advice(sf, VariablePlace.class, "place.target", Alternate.class, NATIVE, LOADED),
                    () -> advice(sf, FaceRef.class, "spot.parent", Alternate.class, NATIVE, LOADED, pair(1, 2), 1),
                    () -> advice(sf, SubRef.class, "spot.parent", Sub.class, NATIVE, LOADED, 1L, 101),
                    () -> advice(sf, BaseRef.class, "spot.parent", Base.class, LOADED, LOADED, 11L, 111),
                    () -> advice(sf, XmlRoot.class, "target", XmlTarget.class, "typed as the target id", null),
                    () -> advice(sf, XmlPlace.class, "place.target", XmlTarget.class, LOADED, LOADED),
                    () -> advice(sf, Formula.class, "target", Pair.class, NATIVE, null),
                    () -> advice(sf, FormulaPlace.class, "place.target", Pair.class, NATIVE, NATIVE),
                    () -> advice(sf, LineRef.class, "parent.target", ForeignKeyColumnCountTest.Soft.class,
                            null, NATIVE),
                    () -> crossed(sf));
        }
    }

    /** {@code target} references c1 and c2, {@code byId} the id. {@link #advice} only copies a key onto itself. */
    private static void crossed(SessionFactory sf) {
        String select = "select id,pa,pb from mq_k47_root where byId_a=1 and byId_b=2";
        sf.inTransaction(s -> {
            sql(s, "delete from mq_k47_root");
            sql(s, "insert into mq_k47_root (id,pa,pb,byId_a,byId_b) values (9,103,104,1,2)");
        });
        var root = TableField.root(Root.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var target = ColumnField.of(Long.class, root, "target", Alternate.class);
        var bulk = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
        boolean repeats = InsertProbes.hibernateMajor() == 6;
        assertThatThrownBy(() -> sf.inTransaction(s -> ModelQueryExecutor.create(s, Root.class,
                ModelQueryConfig.defaults()).update(bulk.setExpression(target,
                        (v, cb) -> v.getParentPath().<Alternate>get("byId")).all().build())))
                .hasMessageContainingAll("MQ1609", repeats ? "repeats the first column" : "Root.target", NATIVE);
        stored(sf, select, 103, 104);
    }

    private static void sql(Session session, String sql) {
        session.createNativeMutationQuery(sql).executeUpdate();
    }

    private static <E, T> void advice(SessionFactory sf, Class<E> entity, String path, Class<T> target,
            String bulk, String conflict) {
        long first = target == Alternate.class || target == Single.class ? 101 : 1;
        advice(sf, entity, path, target, bulk, conflict, pair(1, 2), first);
    }

    private static <E, T> void advice(SessionFactory sf, Class<E> entity, String path, Class<T> target,
            String bulk, String conflict, Object targetId, long first) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, target);
        var table = entity.getAnnotation(Table.class).name();
        boolean formula = entity == Formula.class || entity == FormulaPlace.class;
        long second = first + 1;
        String select = "select id,pa," + (formula ? "2" : "pb") + " from " + table;
        for (boolean update : List.of(true, false)) {
            String message = update ? bulk : conflict;
            if (message == null) {
                continue;
            }
            long old = first + 2;
            long other = formula || entity == LineRef.class ? second : second + 2;
            sf.inTransaction(s -> {
                sql(s, "delete from " + table);
                sql(s, "insert into " + table + (formula ? " (id,pa)" : " (id,pa,pb)")
                        + " values (9," + old + (formula ? ")" : "," + other + ")"));
            });
            stored(sf, select, old, other);
            var columns = InsertColumns.<Long, E>of(root).addKey(id, row -> row);
            Runnable copy = () -> sf.inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
                if (update) {
                    var builder = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
                    var any = ColumnField.of(Long.class, root, path, Object.class);
                    executor.update(entity == Variable.class
                            ? builder.setExpression(any, (v, cb) -> v).all().build()
                            : builder.setExpression(column, (v, cb) -> v).all().build());
                } else if (path.equals("spot.parent")) {
                    executor.insert(ValuesInsert.builder(columns, Long.class, List.of(9L)).onConflict(id)
                            .doUpdate(u -> u.setExpression(column, (stored, incoming, cb) -> stored))
                            .anyUniqueKey().build());
                } else {
                    T incoming = entity == LineRef.class ? null : s.find(target, targetId);
                    var row = columns.add(column, r -> incoming);
                    executor.insert(ValuesInsert.builder(row, Long.class, List.of(9L)).onConflict(id)
                            .doUpdate(u -> u.setFromRow(column)).anyUniqueKey().build());
                }
            });
            if (update && InsertProbes.hibernateMajor() == 7 && (entity == FaceRef.class
                    || entity == XmlRoot.class || entity == XmlPlace.class)) {
                copy.run();
            } else {
                assertThatThrownBy(copy::run).as(table).hasMessageContainingAll(update ? "MQ1609" : "MQ1804",
                        formula ? "combines columns and formulas" : update ? NATIVE : message);
            }
            stored(sf, select, old, other);
            sf.inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
                if (message.equals(NATIVE)) {
                    var query = s.createNativeMutationQuery("update " + table + " set pa=:a"
                            + (formula ? "" : ",pb=:b") + " where id=:id");
                    if (!formula) {
                        query.setParameter("b", second);
                    }
                    assertThat(query.setParameter("a", first).setParameter("id", 9L).executeUpdate()).isOne();
                } else if (update) {
                    var builder = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
                    var byId = ColumnField.of(Long.class, root, path, Key.class);
                    executor.update(message.equals(LOADED)
                            ? builder.set(column, s.find(target, targetId)).all().build()
                            : builder.set(byId, pair(1, 2)).all().build());
                } else {
                    T loaded = s.find(target, targetId);
                    executor.insert(ValuesInsert.builder(columns, Long.class, List.of(9L)).onConflict(id)
                            .doUpdate(u -> u.set(column, loaded)).anyUniqueKey().build());
                }
            });
            stored(sf, select, first, second);
        }
    }

    private static void stored(SessionFactory sf, String select, long first, long second) {
        sf.inTransaction(s -> assertThat(java.util.Arrays.stream(s.createNativeQuery(select, Object[].class)
                .getSingleResult()).mapToLong(v -> ((Number) v).longValue()).toArray())
                .as(select).containsExactly(9L, first, second));
    }

    interface Face {}

    @Table(name = "mq_k47_alt", uniqueConstraints = @UniqueConstraint(columnNames = {"c1", "c2"}))
    static class Alternate implements Face {
        @EmbeddedId Key id;
        Long c1;
        Long c2;
    }

    @Embeddable
    static class FaceSpot<P extends Face> {
        @ManyToOne P parent;
    }

    @Table(name = "mq_k47_face")
    static class FaceRef extends Row {
        @Embedded
        @AssociationOverride(name = "parent", joinColumns = {@JoinColumn(name = "pa", referencedColumnName = "a"),
                @JoinColumn(name = "pb", referencedColumnName = "b")})
        FaceSpot<Alternate> spot;
    }

    @Inheritance(strategy = InheritanceType.JOINED)
    @Table(name = "mq_k47_base", uniqueConstraints = @UniqueConstraint(columnNames = {"c1", "c2"}))
    static class Base extends Row {
        Long c1;
        Long c2;
    }

    @Table(name = "mq_k47_sub")
    static class Sub extends Base {}

    @Embeddable
    static class Spot<P extends Base> {
        @ManyToOne P parent;
    }

    @Table(name = "mq_k47_sub_ref")
    static class SubRef extends Row {
        @Embedded
        @AssociationOverride(name = "parent", joinColumns = {@JoinColumn(name = "pa", referencedColumnName = "c1"),
                @JoinColumn(name = "pb", referencedColumnName = "c2")})
        Spot<Sub> spot;
    }

    @Table(name = "mq_k47_base_ref")
    static class BaseRef extends Row {
        @Embedded
        @AssociationOverride(name = "parent", joinColumns = {@JoinColumn(name = "pa", referencedColumnName = "c1"),
                @JoinColumn(name = "pb", referencedColumnName = "c2")})
        Spot<Base> spot;
    }

    @Table(name = "mq_k47_single", uniqueConstraints = @UniqueConstraint(columnNames = {"c1", "c2"}))
    static class Single extends Row {
        Long c1;
        Long c2;
    }

    @MappedSuperclass
    static class ById extends Row {
        @ManyToOne Single target;
    }

    @Table(name = "mq_k47_single_ref")
    @AssociationOverride(name = "target", joinColumns = {@JoinColumn(name = "pa", referencedColumnName = "c1"),
            @JoinColumn(name = "pb", referencedColumnName = "c2")})
    static class SingleRef extends ById {}

    @Table(name = "mq_k47_root")
    static class Root extends Row {
        @ManyToOne @JoinColumn(name = "pa", referencedColumnName = "c1")
        @JoinColumn(name = "pb", referencedColumnName = "c2") Alternate target;
        @ManyToOne Alternate byId;
    }

    @Embeddable
    static class Place {
        @ManyToOne @JoinColumn(name = "pa", referencedColumnName = "c1")
        @JoinColumn(name = "pb", referencedColumnName = "c2") Alternate target;
    }

    @Table(name = "mq_k47_place")
    static class InPlace extends Row {
        @Embedded Place place;
    }

    @Table(name = "mq_k47_variable")
    @AssociationOverride(name = "target", joinColumns = {@JoinColumn(name = "pa", referencedColumnName = "c1"),
            @JoinColumn(name = "pb", referencedColumnName = "c2")})
    static class Variable extends ForeignKeyColumnCountTest.Link<Alternate> {}

    @Table(name = "mq_k47_variable_place")
    static class VariablePlace extends Row {
        @Embedded
        @AssociationOverride(name = "target", joinColumns = {@JoinColumn(name = "pa", referencedColumnName = "c1"),
                @JoinColumn(name = "pb", referencedColumnName = "c2")})
        Box<Alternate> place;
    }

    @Table(name = "mq_k47_xml")
    static class XmlTarget {
        @EmbeddedId Key id;
        @Column(unique = true) Long code;
    }

    @MappedSuperclass
    static class XmlBase extends Row {
        @ManyToOne @JoinColumn(name = "tc", referencedColumnName = "code") XmlTarget target;
    }

    @Table(name = "mq_k47_xml_root")
    @AssociationOverride(name = "target", joinColumns = {@JoinColumn(name = "pa", referencedColumnName = "a"),
            @JoinColumn(name = "pb", referencedColumnName = "b")})
    static class XmlRoot extends XmlBase {}

    @Embeddable
    static class XmlBox {
        @ManyToOne @JoinColumn(name = "tc", referencedColumnName = "code") XmlTarget target;
    }

    @Table(name = "mq_k47_xml_place")
    static class XmlPlace extends Row {
        @Embedded
        @AssociationOverride(name = "target", joinColumns = {@JoinColumn(name = "pa", referencedColumnName = "a"),
                @JoinColumn(name = "pb", referencedColumnName = "b")})
        XmlBox place;
    }

    @Table(name = "mq_k47_formula")
    static class Formula extends Row {
        @ManyToOne
        @JoinColumnOrFormula(column = @JoinColumn(name = "pa", referencedColumnName = "a"))
        @JoinColumnOrFormula(formula = @JoinFormula(value = "2", referencedColumnName = "b"))
        Pair target;
    }

    @Embeddable
    static class FormulaBox {
        @ManyToOne
        @JoinColumnOrFormula(column = @JoinColumn(name = "pa", referencedColumnName = "a"))
        @JoinColumnOrFormula(formula = @JoinFormula(value = "2", referencedColumnName = "b"))
        Pair target;
    }

    @Table(name = "mq_k47_formula_place")
    static class FormulaPlace extends Row {
        @Embedded FormulaBox place;
    }

    @Table(name = "mq_k47_line")
    @IdClass(ForeignKeyColumnCountTest.DerivedKey.class)
    static class Line {
        @Id @ManyToOne @JoinColumn(name = "pa") ForeignKeyColumnCountTest.Soft target;
        @Id @Column(name = "pb") Long id;
    }

    @Table(name = "mq_k47_line_ref")
    static class LineRef extends Row {
        @ManyToOne @JoinColumn(name = "pa", referencedColumnName = "pa")
        @JoinColumn(name = "pb", referencedColumnName = "pb") Line parent;
    }

    @TckTest
    void ac_wrt_63_a_single_expression_needs_one_physical_column(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, Pair.class, GenericId.class, GenericIdRef.class, Inside.class,
                InsideRef.class, GenericRef.class, SharedId.class, Wider.class, WiderPlace.class,
                ReadOnly.class, ForeignKeyColumnCountTest.SharedId.class)) {
            p.jdbc("insert into mq_fkw_pair (a,b,code) values (1,2,12),(3,4,34)");
            p.jdbc("insert into mq_fkw_generic_id (a,b) values (1,2),(3,4)");
            p.jdbc("insert into mq_k47_inside (ra,rb) values (1,2),(3,4)");
            assertAll(
                    () -> refused(p, GenericIdRef.class, "place.target", GenericId.class, "target_a,target_b"),
                    () -> refused(p, InsideRef.class, "place.target", Inside.class, "target_ra,target_rb"),
                    () -> refused(p, Wider.class, "target", Pair.class, "ta,tb"),
                    () -> refused(p, WiderPlace.class, "place.target", Pair.class, "ta,tb"),
                    () -> refused(p, GenericRef.class, "target", Object.class, "target_a,target_b"),
                    () -> refused(p, ReadOnly.class, "target", Pair.class, "ra,rb"),
                    () -> refused(p, ForeignKeyColumnCountTest.SharedId.class, "target", Pair.class,
                            "target_a,target_b"),
                    () -> refused(p, SharedId.class, "target", Object.class, "target_a,target_b"));
        }
    }

    private static <E, T> void refused(InsertProbes p, Class<E> entity, String path, Class<T> type, String keys) {
        String table = entity.getAnnotation(Table.class).name();
        boolean shared = entity == SharedId.class || entity == ForeignKeyColumnCountTest.SharedId.class;
        p.jdbc("insert into " + table + " (" + keys + (shared ? ") values (1,2)" : ",id) values (1,2,9)"));
        String select = "select " + keys + " from " + table;
        assertThat(p.rows(select)).containsExactly("1|2");
        var root = TableField.root(entity);
        var column = ColumnField.of(Long.class, root, path, type);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        PrimaryKey<Long, ?> key = shared ? PrimaryKey.composite(ColumnField.of(Long.class, root, "id.a", Long.class),
                ColumnField.of(Long.class, root, "id.b", Long.class)) : PrimaryKey.of(id);
        var update = ModelUpdate.builder(root).primaryKey(key).setExpression(column, (v, cb) -> v).all().build();
        p.forget();
        Runnable copy = () -> p.factory().inTransaction(s ->
                ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults()).update(update));
        if (InsertProbes.hibernateMajor() == 7 && type != Object.class) {
            copy.run();
        } else {
            assertThatThrownBy(copy::run)
                    .as(table).isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                        assertThat(e.code()).isEqualTo(MqCode.MQ1609);
                        assertThat(e.getMessage()).contains(path, "several columns", "parameterized native update");
                    });
            assertThat(p.statements()).isEmpty();
        }
        assertThat(p.rows(select)).containsExactly("1|2");
        if (!shared && entity != Wider.class && entity != ReadOnly.class) {
            var columns = InsertColumns.<Long, E>of(root).addKey(id, r -> r);
            var insert = ValuesInsert.builder(columns, Long.class, List.of(9L)).onConflict(id)
                    .doUpdate(u -> u.setExpression(column, (stored, incoming, cb) -> stored)).anyUniqueKey().build();
            Runnable upsert = () -> p.factory().inTransaction(s ->
                    ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults()).insert(insert));
            p.forget();
            assertThatThrownBy(upsert::run)
                    .as(table).isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
                        assertThat(e.code()).isEqualTo(MqCode.MQ1804);
                        assertThat(e.getMessage()).contains(path, "several columns", LOADED);
                    });
            assertThat(p.statements()).isEmpty();
            assertThat(p.rows(select)).containsExactly("1|2");
        }
        var target = type == Object.class ? Pair.class : type;
        rewrite(p, entity, id, key, path, target, select, keys, shared);
    }

    private static <E, T> void rewrite(InsertProbes p, Class<E> entity, ColumnField<Long, E, Long> id,
            PrimaryKey<Long, ?> key, String path, Class<T> target, String select, String keys, boolean shared) {
        var root = TableField.root(entity);
        var column = ColumnField.of(Long.class, root, path, target);
        p.factory().inTransaction(s -> {
            var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
            var update = ModelUpdate.builder(root).primaryKey(key);
            if (entity == WiderPlace.class) {
                executor.update(update.set(column, loaded(s, target, 3L, 4L)).all().build());
            } else if (entity == Wider.class) {
                var byId = ColumnField.of(Long.class, root, path, Key.class);
                executor.update(update.set(byId, pair(3L, 4L)).all().build());
            } else {
                var names = keys.split(",");
                s.createNativeMutationQuery("update " + entity.getAnnotation(Table.class).name()
                        + " set " + names[0] + " = :first, " + names[1] + " = :second")
                        .setParameter("first", 3L).setParameter("second", 4L).executeUpdate();
            }
        });
        assertThat(p.rows(select)).containsExactly("3|4");
        if (!shared) {
            p.factory().inTransaction(s -> {
                var byId = ColumnField.of(Long.class, root, path, Key.class);
                var parent = loaded(s, target, 1L, 2L);
                var columns = InsertColumns.<Long, E>of(root).addKey(id, r -> r);
                var insert = ValuesInsert.builder(columns, Long.class, List.of(9L)).onConflict(id)
                        .doUpdate(u -> entity == Wider.class || entity == ReadOnly.class
                                ? u.set(byId, pair(1L, 2L)) : u.set(column, parent)).anyUniqueKey().build();
                ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults()).insert(insert);
            });
            assertThat(p.rows(select)).containsExactly("1|2");
        }
    }

    private static Key pair(long a, long b) {
        var pair = new Key();
        pair.a = a;
        pair.b = b;
        return pair;
    }

    private static <T> T loaded(EntityManager em, Class<T> target, long a, long b) {
        var pair = pair(a, b);
        if (target == Inside.class) {
            var inside = new RefId<Pair>();
            inside.ref = em.find(Pair.class, pair);
            return em.find(target, inside);
        }
        return em.find(target, pair);
    }

    @TckTest
    void ac_wrt_63_a_unique_code_in_place_of_two_id_columns_still_copies(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, Pair.class, Narrow.class)) {
            p.jdbc("insert into mq_fkw_pair (a,b,code) values (1,2,12),(3,4,34)");
            p.jdbc("insert into mq_k47_narrow (id,tc) values (9,34)");
            var target = p.factory().fromSession(s -> s.createQuery("from " + Pair.class.getName()
                    + " where code=12", Pair.class).getSingleResult());
            var root = TableField.root(Narrow.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var column = ColumnField.of(Long.class, root, "place.target", Pair.class);
            var columns = InsertColumns.<Long, Narrow>of(root).addKey(id, r -> r).add(column, r -> target);
            var insert = ValuesInsert.builder(columns, Long.class, List.of(9L)).onConflict(id)
                    .doUpdate(u -> u.setFromRow(column)).anyUniqueKey().build();
            p.forget();
            p.factory().inTransaction(s -> ModelQueryExecutor.create(s, Narrow.class, ModelQueryConfig.defaults())
                    .insert(insert));
            assigned(p);
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .setExpression(column, (current, cb) -> current).all().build();
            p.forget();
            p.factory().inTransaction(s -> ModelQueryExecutor.create(s, Narrow.class, ModelQueryConfig.defaults())
                    .update(update));
            assigned(p);
        }
    }

    private static void assigned(InsertProbes p) {
        assertThat(p.statements()).anyMatch(sql -> sql.replace(" ", "").contains("tc="));
        assertThat(p.rows("select tc from mq_k47_narrow")).containsExactly("12");
    }

    @Entity @Table(name = "mq_k47_generic")
    static class GenericIdRef extends Row {
        @Embedded Box<GenericId> place;
    }

    @Embeddable
    static class RefId<P> implements Serializable {
        @ManyToOne @JoinColumn(name = "ra", referencedColumnName = "a")
        @JoinColumn(name = "rb", referencedColumnName = "b") P ref;
    }

    @Entity @Table(name = "mq_k47_inside")
    static class Inside {
        @EmbeddedId RefId<Pair> id;
    }

    @Entity @Table(name = "mq_k47_inside_ref")
    static class InsideRef extends Row {
        @Embedded Box<Inside> place;
    }

    @Entity @Table(name = "mq_k47_readonly")
    static class ReadOnly extends Row {
        @Column(name = "ra") Long a;
        @Column(name = "rb") Long b;
        @ManyToOne
        @JoinColumn(name = "ra", referencedColumnName = "a", insertable = false, updatable = false)
        @JoinColumn(name = "rb", referencedColumnName = "b", insertable = false, updatable = false)
        Pair target;
    }

    @MappedSuperclass
    static class Shared<P> {
        @EmbeddedId Key id;
        @MapsId @ManyToOne P target;
    }

    @Entity @Table(name = "mq_k47_shared")
    static class SharedId extends Shared<Pair> {}

    @Entity @Table(name = "mq_k47_narrow")
    static class Narrow extends Row {
        @Embedded
        @AssociationOverride(name = "target", joinColumns = @JoinColumn(name = "tc", referencedColumnName = "code"))
        Box<Pair> place;
    }
}
