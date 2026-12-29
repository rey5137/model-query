package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyMapping.Access;
import com.rey.modelquery.core.ForeignKeyMapping.Storage;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Derived;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Key;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.LinkOwner;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Owner;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Pair;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Plain;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.SharedId;
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Soft;
import jakarta.persistence.AssociationOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrimaryKeyJoinColumn;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;
import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.JoinColumnOrFormula;
import org.hibernate.annotations.JoinFormula;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

class SpecialValueTest {
    @Embeddable
    static class SharedKey implements Serializable {
        Long owner;
        Long seq;
    }

    static class Shared {
        SharedKey id;
        Plain target;
    }

    @Table(name = "mq_fkw_pk_join")
    static class SameRow {
        @Id Long id;
        @OneToOne @PrimaryKeyJoinColumn Plain target;
    }

    @Table(name = "mq_fkw_read_id")
    static class ReadId {
        @Id Long id;
        @OneToOne @JoinColumn(name = "id", insertable = false, updatable = false) Plain target;
    }

    @Table(name = "mq_fkw_second_owner")
    @SecondaryTable(name = "mq_fkw_second", pkJoinColumns = {
            @PrimaryKeyJoinColumn(name = "other_owner", referencedColumnName = "owner"),
            @PrimaryKeyJoinColumn(name = "other_seq", referencedColumnName = "seq")})
    static class Second {
        @EmbeddedId SharedKey id;
        @Column(table = "mq_fkw_second") Long stamp;
        @ManyToOne
        @JoinColumn(table = "mq_fkw_second", name = "other_owner", insertable = false, updatable = false)
        Plain target;
    }

    @Table(name = "mq_fkw_shared_parent")
    @Inheritance(strategy = InheritanceType.JOINED)
    static class Parent {
        @EmbeddedId SharedKey id;
        @MapsId("owner") @ManyToOne @JoinColumn(name = "owner") Plain target;
    }

    @Table(name = "mq_fkw_shared_child")
    @PrimaryKeyJoinColumn(name = "other_owner", referencedColumnName = "owner")
    @PrimaryKeyJoinColumn(name = "other_seq", referencedColumnName = "seq")
    static class Child extends Parent {
        @ManyToOne @JoinColumn(name = "other_owner", insertable = false, updatable = false) Plain own;
    }

    @Table(name = "mq_fkw_shared_base")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    static class Base {
        @EmbeddedId SharedKey id;
        @MapsId("owner") @ManyToOne @JoinColumn(name = "owner") Plain target;
    }

    @Table(name = "mq_fkw_shared_leaf")
    static class Leaf extends Base {}

    @Embeddable
    static class FormulaSpot {
        @ManyToOne @JoinFormula(value = "11", referencedColumnName = "id") Plain formula;
    }

    @Table(name = "mq_fkw_formula_only")
    static class FormulaRow {
        @Id Long id;
        @ManyToOne @JoinFormula(value = "11", referencedColumnName = "id") Plain formula;
        @Embedded FormulaSpot spot;
        @ManyToOne @JoinColumn(name = "hidden", insertable = false, updatable = false)
        Soft hidden;
        @ManyToOne @JoinColumn(name = "customer_id") Soft customer;
        @ManyToOne @JoinColumnOrFormula(column = @JoinColumn(name = "fixed", insertable = false, updatable = false))
        Soft fixed;
        @Embedded @AssociationOverride(name = "customer",
                joinColumns = @JoinColumn(name = "frozen", insertable = false, updatable = false))
        Contact contact;
        @ManyToOne
        @JoinColumnOrFormula(column = @JoinColumn(name = "part_a", referencedColumnName = "a"))
        @JoinColumnOrFormula(formula = @JoinFormula(value = "33", referencedColumnName = "b"))
        Pair mixed;
    }

    @Embeddable
    static class Contact {
        @ManyToOne Soft customer;
    }

    @Table(name = "mq_fkw_inv_target")
    static class InverseRow {
        @Id Long id;
        InverseOwner inverse;
        Soft fixed;
    }

    @Table(name = "mq_fkw_inv_owner")
    static class InverseOwner {
        @Id Long id;
        @OneToOne @JoinColumn(name = "target_id") InverseRow target;
    }

    private final List<String> sql = new ArrayList<>();

    @Test
    void ac_wrt_64_key_ownership_comes_from_the_mapping() {
        String xml = """
                <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                    <entity class="%s" access="FIELD">
                        <table name="mq_fkw_xml_shared"/>
                        <attributes>
                            <embedded-id name="id"/>
                            <many-to-one name="target" maps-id="owner"><join-column name="owner"/></many-to-one>
                        </attributes>
                    </entity>
                    <entity class="%s" access="FIELD">
                        <attributes>
                            <many-to-one name="fixed">
                                <join-column name="fixed" insertable="false" updatable="false"/>
                            </many-to-one>
                            <one-to-one name="inverse" mapped-by="target"/>
                        </attributes>
                    </entity>
                    %s
                </entity-mappings>
                """.formatted(Shared.class.getName(), InverseRow.class.getName(), List.of(FormulaRow.class,
                        InverseOwner.class, Second.class, SameRow.class, ReadId.class, Parent.class, Child.class,
                        Base.class, Leaf.class).stream().map(type -> "<entity class=\"" + type.getName()
                                + "\" access=\"FIELD\"/>").collect(java.util.stream.Collectors.joining()));
        var cfg = new Configuration().addInputStream(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:specialvalues")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").setStatementInspector(statement -> {
                    sql.add(statement);
                    return statement;
                });
        for (var type : ForeignKeyColumnCountTest.class.getDeclaredClasses()) {
            if (type.isAnnotationPresent(Entity.class)) {
                cfg.addAnnotatedClass(type);
            }
        }
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                s.persist(new Plain());
                s.persist(new Pair());
                var other = new Plain();
                other.id = 77L;
                s.persist(other);
                var link = new LinkOwner();
                link.id = 7L;
                link.destination = link.secondary = other;
                s.persist(link);
            });
            shared(sf, Shared.class, Long.class, 11L, 1);
            shared(sf, SharedId.class, Key.class, new Pair().id, 2);
            for (var type : List.of(Second.class, ReadId.class, Parent.class, Child.class, Base.class, Leaf.class)) {
                shared(sf, type, Long.class, 11L, 1);
            }
            refusedSingleTable(sf, SameRow.class, "target", Long.class, 11L);
            idManyToOne(sf);
            singleTableUncounted(sf);
            sf.inTransaction(s -> {
                s.createNativeMutationQuery("insert into mq_fkw_xml_shared(owner,seq) values(77,1)").executeUpdate();
                assertThat(s.createNativeMutationQuery("update mq_fkw_xml_shared set owner=:id where seq=1")
                        .setParameter("id", 11L).executeUpdate()).isOne();
                assertThat(s.createNativeQuery("select owner,seq from mq_fkw_xml_shared", Object[].class)
                        .getSingleResult()).containsExactly(11L, 1L);
            });
            check(sf, LinkOwner.class, "destination", Plain.class, 11L);
            check(sf, LinkOwner.class, "secondary", Plain.class, 11L);
            check(sf, Owner.class, "formulaOnly", Plain.class, 11L);
            check(sf, Plain.class, "inverse", Owner.class, 66L);
            sf.inTransaction(s -> {
                // The inverse side has no column to change. Write its owner's column instead.
                s.createNativeMutationQuery("insert into mq_fkw_owner(id) values (66)").executeUpdate();
                assertThat(s.createNativeMutationQuery("update mq_fkw_owner set plain_id=:id where id=66")
                        .setParameter("id", 11L).executeUpdate()).isOne();
                assertThat(s.createNativeQuery("select plain_id from mq_fkw_owner where id=66", Long.class)
                        .getSingleResult()).isEqualTo(11L);
            });
        }
    }

    private void idManyToOne(SessionFactory sf) {
        var provider = new HibernateProviderSupport();
        assertThat(provider.foreignKeyMapping(sf, Derived.class, "target"))
                .contains(new ForeignKeyMapping(1, true, true, Storage.COLUMNS));
        sf.inTransaction(s -> {
            var root = TableField.root(Derived.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var target = ColumnField.of(Long.class, root, "target", Long.class);
            var executor = ModelQueryExecutor.create(s, Derived.class, ModelQueryConfig.defaults());
            sql.clear();
            assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root)
                    .primaryKey(PrimaryKey.composite(target, id)).set(target, 11L).all().build()))
                    .hasMessageContaining("MQ1605");
            assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root)
                    .primaryKey(PrimaryKey.composite(target, id)).setNull(target).all().build()))
                    .hasMessageContaining("MQ1605");
            assertThat(sql).isEmpty();
        });
    }

    private void singleTableUncounted(SessionFactory sf) {
        var provider = new HibernateProviderSupport();
        assertThat(provider.foreignKeyColumn(sf, FormulaRow.class, "formula")).isEqualTo(ForeignKeyColumn.JOINS);
        assertThat(provider.foreignKeyMapping(sf, FormulaRow.class, "formula").orElseThrow().access())
                .isEqualTo(Access.FORMULA_ONLY);
        assertThat(provider.foreignKeyColumn(sf, InverseRow.class, "inverse")).isEqualTo(ForeignKeyColumn.JOINS);
        assertThat(provider.foreignKeyMapping(sf, InverseRow.class, "inverse").orElseThrow().access())
                .isEqualTo(Access.INVERSE);
        refusedSingleTable(sf, FormulaRow.class, "formula", Long.class, 11L);
        refusedSingleTable(sf, FormulaRow.class, "spot.formula", Plain.class,
                sf.fromSession(s -> s.getReference(Plain.class, 11L)));
        refusedSingleTable(sf, InverseRow.class, "inverse", Long.class, 66L);
        for (String path : List.of("hidden", "fixed", "contact.customer")) {
            readOnly(sf, FormulaRow.class, path);
        }
        readOnly(sf, InverseRow.class, "fixed");
        rewrites(sf);
    }

    private <E> void readOnly(SessionFactory sf, Class<E> entity, String path) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var hidden = ColumnField.of(Long.class, root, path, Long.class);
        sf.inTransaction(s -> {
            var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
            sql.clear();
            assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .set(hidden, 44L).all().build())).as(path)
                    .hasMessageContainingAll("MQ1004", "read-only", "native update")
                    .hasMessageNotContaining("throughEntities");
            assertThat(sql).isEmpty();
        });
    }

    private void rewrites(SessionFactory sf) {
        var root = TableField.root(FormulaRow.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var customer = ColumnField.of(Long.class, root, "customer", Long.class);
        var mixed = ColumnField.of(Long.class, root, "mixed", Key.class);
        var keys = InsertColumns.<Long, FormulaRow>of(root).addKey(id, r -> r);
        sf.inTransaction(s -> {
            var executor = ModelQueryExecutor.create(s, FormulaRow.class, ModelQueryConfig.defaults());
            sql.clear();
            assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .set(mixed, new Pair().id).all().build()))
                    .hasMessageContainingAll("MQ1004", "columns and formulas", "native update")
                    .hasMessageNotContaining("no writable column");
            assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys.add(customer, r -> 44L),
                    Long.class, List.of(7L)).build())).hasMessageContainingAll("MQ1801", "native insert");
            assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(7L))
                    .onConflict(id).doUpdate(u -> u.set(customer, 45L)).build()))
                    .hasMessageContainingAll("MQ1804", "native update");
            assertThat(sql).isEmpty();
            var other = new Soft();
            other.id = 45L;
            s.persist(new Soft());
            s.persist(other);
            s.flush();
            assertThat(s.createNativeMutationQuery("insert into mq_fkw_formula_only(id,customer_id) values(7,:key)")
                    .setParameter("key", 44L).executeUpdate()).isOne();
            assertThat(s.createNativeQuery("select customer_id from mq_fkw_formula_only", Long.class)
                    .getSingleResult()).isEqualTo(44L);
            assertThat(s.createNativeMutationQuery("update mq_fkw_formula_only set customer_id=:key where id=7")
                    .setParameter("key", 45L).executeUpdate()).isOne();
            assertThat(s.createNativeMutationQuery("update mq_fkw_formula_only set part_a=:key where id=7")
                    .setParameter("key", 22L).executeUpdate()).isOne();
            assertThat(s.createNativeQuery("select customer_id,part_a from mq_fkw_formula_only", Object[].class)
                    .getSingleResult()).containsExactly(45L, 22L);
        });
    }

    private <E, T> void refusedSingleTable(SessionFactory sf, Class<E> entity, String path, Class<T> type, T value) {
        String reason = entity == SameRow.class ? "primary key"
                : entity == InverseRow.class ? "owning side" : "no writable column";
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, type);
        var keys = InsertColumns.<Long, E>of(root).addKey(id, r -> r);
        sf.inTransaction(s -> {
            var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
            sql.clear();
            assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .set(column, value).all().build()))
                    .hasMessageContainingAll("MQ1004", reason).hasMessageNotContaining("throughEntities");
            assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .setNull(column).all().build()))
                    .hasMessageContainingAll("MQ1004", reason).hasMessageNotContaining("throughEntities");
            assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys.add(column, r -> value),
                    Long.class, List.of(8L)).build()))
                    .hasMessageContainingAll("MQ1801", reason).hasMessageNotContaining("throughEntities");
            assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(7L))
                    .onConflict(id).doUpdate(u -> u.set(column, value)).build()))
                    .hasMessageContainingAll("MQ1804", reason).hasMessageNotContaining("throughEntities");
            assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(7L))
                    .onConflict(id).doUpdate(u -> u.setNull(column)).build()))
                    .hasMessageContainingAll("MQ1804", reason).hasMessageNotContaining("throughEntities");
            assertThat(sql).isEmpty();
        });
    }

    private <E, K> void shared(SessionFactory sf, Class<E> entity, Class<K> type, K key, int width) {
        shared(sf, entity, "target", type, key, width);
        if (entity == Child.class) {
            shared(sf, entity, "own", type, key, width);
        }
    }

    private <E, K> void shared(SessionFactory sf, Class<E> entity, String path, Class<K> type, K key, int width) {
        var provider = new HibernateProviderSupport();
        assertThat(provider.foreignKeyMapping(sf, entity, path)).as(entity.getName() + "." + path)
                .contains(new ForeignKeyMapping(width, true, true, Storage.COLUMNS, false, Access.READ_ONLY));
        sf.inTransaction(s -> {
            var root = TableField.root(entity);
            var idType = sf.getMetamodel().entity(entity).getIdType().getJavaType();
            var id = ColumnField.of(Long.class, root, "id", idType);
            var column = ColumnField.of(Long.class, root, path, type);
            var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
            sql.clear();
            assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .set(column, key).all().build()))
                    .hasMessageContainingAll("MQ1004", "primary key", "native update")
                    .hasMessageNotContaining("throughEntities").hasMessageNotContaining("soft-deleted");
            assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .setNull(column).all().build()))
                    .hasMessageContainingAll("MQ1004", "primary key", "native update")
                    .hasMessageNotContaining("throughEntities").hasMessageNotContaining("soft-deleted");
            assertThat(sql).isEmpty();
        });
    }

    private <E, T> void check(SessionFactory sf, Class<E> entity, String path, Class<T> target, Long key) {
        for (String form : List.of("bulk", "values", "conflict")) {
            assign(sf, entity, path, Long.class, key, form);
            assign(sf, entity, path, target, sf.fromSession(s -> s.getReference(target, key)), form);
        }
    }

    private <E, T> void assign(SessionFactory sf, Class<E> entity, String path, Class<T> type, T value, String form) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, type);
        var keys = InsertColumns.<Long, E>of(root).addKey(id, r -> r);
        String label = path + " " + type.getSimpleName() + " " + form;
        try (var s = sf.openSession()) {
            var tx = s.beginTransaction();
            var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
            sql.clear();
            try {
                var failure = catchThrowable(() -> {
                    switch (form) {
                        case "bulk" -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                                .set(column, value).whereKey(7L).build());
                        case "values" -> executor.insert(ValuesInsert.builder(keys.add(column, r -> value),
                                Long.class, List.of(8L)).build());
                        case "conflict" -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(7L))
                                .onConflict(id).doUpdate(u -> u.set(column, value)).build());
                        default -> throw new AssertionError(form);
                    }
                });
                // Root entities are written by id. These multi-table inserts fail before value checking.
                if (!form.equals("bulk") || type != Long.class || entity != LinkOwner.class) {
                    String code = !form.equals("bulk") ? "MQ1805" : type != Long.class ? "MQ1001" : "MQ1004";
                    assertThat(failure).as(label).isInstanceOf(ModelQueryDefinitionException.class)
                            .hasMessageContaining(code);
                    assertThat(sql).as(label).isEmpty();
                } else {
                    assertThat(failure).as(label).isNull();
                    boolean joint = path.equals("destination");
                    String name = joint ? "destination_id" : "other_id";
                    String table = joint ? "mq_fkw_joint" : "mq_fkw_secondary";
                    assertThat(sql).as(label).anySatisfy(stmt -> assertThat(stmt).contains("set " + name + "="));
                    assertThat(s.createNativeQuery("select " + name + " from " + table + " where id=7", Long.class)
                            .getSingleResult()).as(label).isEqualTo(11L);
                }
            } finally {
                tx.rollback();
            }
        }
    }
}
