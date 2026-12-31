package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyMapping.Storage;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import jakarta.persistence.AssociationOverride;
import jakarta.persistence.Column;
import jakarta.persistence.ConstraintMode;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;
import org.hibernate.annotations.SoftDelete;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

class NestedKeyTest {

    @Entity @Table(name = "mq_key48_order")
    @SoftDelete(columnName = "gone")
    static class Purchase {
        @Id Long id;
    }

    static class ParentKey implements Serializable {
        Long order;
        Long seq;

        @Override
        public boolean equals(Object other) {
            return other instanceof ParentKey key && Objects.equals(order, key.order) && Objects.equals(seq, key.seq);
        }

        @Override
        public int hashCode() {
            return Objects.hash(order, seq);
        }
    }

    @Entity @Table(name = "mq_key48_parent")
    @IdClass(ParentKey.class)
    static class Parent {
        @Id @ManyToOne @JoinColumn(name = "ord") Purchase order;
        @Id Long seq;
    }

    @Entity @Table(name = "mq_key48_direct")
    static class Direct {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
        @Column(unique = true) Long mark;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "fa", referencedColumnName = "ord"),
                @JoinColumn(name = "fb", referencedColumnName = "seq")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Parent parent;
    }

    @Entity @Table(name = "mq_key48_copy")
    static class CopyRow {
        @Id Long id;
        @ManyToOne Parent parent;
    }

    @Embeddable
    static class Spot {
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "fa", referencedColumnName = "ord"),
                @JoinColumn(name = "fb", referencedColumnName = "seq")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Parent parent;
    }

    @Entity @Table(name = "mq_key48_embedded")
    static class Nested {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
        @Column(unique = true) Long mark;
        @Embedded Spot spot;
    }

    private final List<String> sql = new ArrayList<>();

    @Test
    void ac_vnd_32_a_target_joined_inside_a_key_is_not_local() {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:nestedkey")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .setStatementInspector(statement -> {
                    sql.add(statement);
                    return statement;
                });
        for (var type : List.of(Purchase.class, Parent.class, Direct.class, Nested.class, CopyRow.class)) {
            cfg.addAnnotatedClass(type);
        }
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                s.createNativeMutationQuery("insert into mq_key48_order(id,gone) values (1,false)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_key48_parent(ord,seq) values (1,2)").executeUpdate();
            });
            assertAll(() -> check(sf, Direct.class, "parent"),
                    () -> check(sf, Nested.class, "spot.parent"));
            copy(sf);
        }
    }

    private <E> void check(SessionFactory sf, Class<E> entity, String path) {
        var provider = new HibernateProviderSupport();
        assertThat(provider.foreignKeyColumn(sf, Parent.class, "order")).isEqualTo(ForeignKeyColumn.TARGET_JOINED);
        assertThat(provider.foreignKeyColumn(sf, entity, path)).isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);
        assertThat(provider.foreignKeyColumn(sf, entity, path + ".seq")).isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);
        assertThat(provider.foreignKeyColumn(sf, entity, path + ".order.id"))
                .isEqualTo(ForeignKeyColumn.TARGET_JOINED);
        assertThat(provider.foreignKeyColumn(sf, entity, path + ".order"))
                .isEqualTo(ForeignKeyColumn.TARGET_JOINED);
        assertThat(provider.foreignKeyMapping(sf, entity, path + ".order")).isEmpty();
        assertThat(provider.foreignKeyMapping(sf, entity, path))
                .contains(new ForeignKeyMapping(2, true, false, Storage.COLUMNS));
        // Without the joined-target answer the generated id becomes an insert column and fa is omitted.
        sf.inTransaction(s -> {
            var root = TableField.root(entity);
            var column = ColumnField.of(ParentKey.class, root, path, ParentKey.class);
            var key = new ParentKey();
            key.order = 1L;
            key.seq = 2L;
            var columns = InsertColumns.<ParentKey, E>of(root).add(column, row -> row);
            var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
            var insert = ValuesInsert.builder(columns, Long.class, List.of(key)).build();
            sql.clear();
            assertThatThrownBy(() -> executor.insert(insert))
                    .hasMessageContainingAll("MQ1801", path, "by its target's id", "parameterized native insert")
                    .hasMessageNotContaining(".seq");
            var source = TableField.root(Purchase.class);
            var mark = ColumnField.of(ParentKey.class, root, "mark", Long.class);
            var sourceId = ColumnField.of(ParentKey.class, source, "id", Long.class);
            var marks = InsertColumns.<ParentKey, E>of(root).addKey(mark, r -> 9L);
            assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(marks, Long.class, List.of(key))
                    .set(column, key).build()))
                    .hasMessageContainingAll("MQ1801", path, "parameterized native insert")
                    .hasMessageNotContaining(".seq");
            assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(marks, Long.class, List.of(key))
                    .onConflict(mark).doUpdate(u -> u.set(column, key)).build()))
                    .hasMessageContainingAll("MQ1804", path, "parameterized native update")
                    .hasMessageNotContaining(".seq");
            assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(marks, Long.class, List.of(key))
                    .onConflict(mark).doUpdate(u -> u.setNull(column)).build()))
                    .hasMessageContainingAll("MQ1804", path, "parameterized native update")
                    .hasMessageNotContaining(".seq");
            var select = ModelInsert.select(InsertColumns.<ParentKey, E>of(root).add(mark, r -> 1L), source)
                    .map(mark, sourceId)
                    .set(column, key).all().build();
            assertThatThrownBy(() -> executor.insert(select)).hasMessageContainingAll("MQ1801", path);
            assertThat(sql).isEmpty();
            String table = entity.getAnnotation(Table.class).name();
            assertThat(s.createNativeMutationQuery("insert into " + table + "(fa,fb) values (:a,:b)")
                    .setParameter("a", key.order).setParameter("b", key.seq).executeUpdate()).isOne();
            assertThat(s.createNativeQuery("select fa,fb from " + table, Object[].class).getSingleResult())
                    .containsExactly(1L, 2L);
            var id = ColumnField.of(ParentKey.class, root, "id", Long.class);
            var pk = s.createNativeQuery("select id from " + table, Long.class).getSingleResult();
            sql.clear();
            assertThat(executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .setNull(column).whereKey(pk).build())).isOne();
            assertThat(sql).anySatisfy(q -> assertThat(q).contains("fa=null", "fb=null"));
            assertThat(s.createNativeQuery("select fa,fb from " + table + " where id=" + pk, Object[].class)
                    .getSingleResult()).containsExactly(null, null);
            sql.clear();
            assertThat(s.createNativeMutationQuery("update " + table + " set fa=:a,fb=:b where id=:id")
                    .setParameter("a", key.order).setParameter("b", key.seq).setParameter("id", pk)
                    .executeUpdate()).isOne();
            assertThat(s.createNativeQuery("select fa,fb from " + table + " where id=" + pk, Object[].class)
                    .getSingleResult()).containsExactly(1L, 2L);
            s.createNativeMutationQuery("update " + table + " set fa=null,fb=null where id=:id")
                    .setParameter("id", pk).executeUpdate();
            sql.clear();
            assertThat(executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .set(column, key).whereKey(pk).build())).isOne();
            assertThat(sql).anySatisfy(q -> assertThat(q).contains("fa=", "fb="));
            assertThat(s.createNativeQuery("select fa,fb from " + table + " where id=" + pk, Object[].class)
                    .getSingleResult()).containsExactly(1L, 2L);
        });
    }

    private void copy(SessionFactory sf) {
        sf.inTransaction(s -> {
            var root = TableField.root(CopyRow.class);
            var id = ColumnField.of(CopyRow.class, root, "id", Long.class);
            var column = ColumnField.of(CopyRow.class, root, "parent", Parent.class);
            var source = TableField.root(Direct.class);
            var sourceId = ColumnField.of(CopyRow.class, source, "id", Long.class);
            var other = ColumnField.of(CopyRow.class, source, "parent", Parent.class);
            var executor = ModelQueryExecutor.create(s, CopyRow.class, ModelQueryConfig.defaults());
            var columns = InsertColumns.<CopyRow, CopyRow>of(root).addKey(id, row -> row.id)
                    .add(column, row -> row.parent);
            var copy = ModelInsert.select(columns, source).map(id, sourceId).map(column, other).all().build();
            sql.clear();
            assertThatThrownBy(() -> executor.insert(copy))
                    .hasMessageContainingAll("MQ1801", "parent", "parameterized native insert-select");
            assertThat(sql).isEmpty();
            var key = s.createNativeQuery("select id from mq_key48_direct", Long.class).getSingleResult();
            assertThat(s.createNativeMutationQuery("insert into mq_key48_copy(id,parent_ord,parent_seq) "
                    + "select id,fa,fb from mq_key48_direct where id=:id")
                    .setParameter("id", key).executeUpdate()).isOne();
            assertThat(s.createNativeQuery("select parent_ord,parent_seq from mq_key48_copy", Object[].class)
                    .getSingleResult()).containsExactly(1L, 2L);
        });
    }

    @Table(name = "mq_part48_customer")
    static class Customer {
        @Id Long id;
        @Column(unique = true) Long code;
    }

    @Table(name = "mq_part48_line")
    @IdClass(ParentKey.class)
    @Inheritance(strategy = InheritanceType.JOINED)
    static class Line {
        @Id @ManyToOne @JoinColumn(name = "ord") Customer order;
        @Id Long seq;
    }

    @Table(name = "mq_part48_joined")
    static class JoinedLine extends Line {}

    @Table(name = "mq_part48_base")
    @IdClass(ParentKey.class)
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    static class Base {
        @Id @ManyToOne @JoinColumn(name = "ord") Customer order;
        @Id Long seq;
    }

    @Table(name = "mq_part48_leaf")
    static class Leaf extends Base {}

    @Table(name = "mq_part48_code")
    @IdClass(ParentKey.class)
    static class Coded {
        @Id @ManyToOne @JoinColumn(name = "ord", referencedColumnName = "code") Customer order;
        @Id Long seq;
    }

    static class GroupKey implements Serializable {
        ParentKey line;
        Long num;
    }

    @Table(name = "mq_part48_group")
    @IdClass(GroupKey.class)
    static class GroupRow {
        @Id @ManyToOne
        @JoinColumn(name = "lo", referencedColumnName = "ord")
        @JoinColumn(name = "ls", referencedColumnName = "seq")
        Coded line;
        @Id Long num;
    }

    @Table(name = "mq_part48_derived")
    static class Derived implements Serializable {
        @Id @OneToOne @JoinColumn(name = "person", referencedColumnName = "code") Customer person;
    }

    @Table(name = "mq_part48_missing")
    static class Missing implements Serializable {
        @Id @OneToOne @NotFound(action = NotFoundAction.IGNORE) @JoinColumn(name = "person") Customer person;
    }

    static class HeldKey implements Serializable {
        Customer order;
        Long seq;

        @Override
        public boolean equals(Object other) {
            return other instanceof HeldKey key && Objects.equals(order, key.order) && Objects.equals(seq, key.seq);
        }

        @Override
        public int hashCode() {
            return Objects.hash(order, seq);
        }
    }

    @Table(name = "mq_part48_held")
    @IdClass(HeldKey.class)
    static class HeldLine {
        @Id @ManyToOne @JoinColumn(name = "ord", referencedColumnName = "code") Customer order;
        @Id Long seq;
    }

    @Embeddable
    static class Address implements Serializable {
        @ManyToOne @JoinColumn(name = "customer_id") Customer customer;
        Long floor;
    }

    @Embeddable
    static class AddressKey implements Serializable {
        @Embedded Address address;
        Long seq;
    }

    @Table(name = "mq_part48_location")
    static class Location {
        @EmbeddedId AddressKey id;
    }

    @Embeddable
    static class Detail {
        @ManyToOne @JoinColumn(name = "dd", referencedColumnName = "person") Derived derived;
        @ManyToOne @JoinColumn(name = "dm", referencedColumnName = "person") Missing missing;
        @ManyToOne
        @JoinColumn(name = "ha", referencedColumnName = "ord")
        @JoinColumn(name = "hb", referencedColumnName = "seq")
        HeldLine held;
        @ManyToOne
        @JoinColumn(name = "da", referencedColumnName = "ord")
        @JoinColumn(name = "db", referencedColumnName = "seq")
        JoinedLine parent;
        @ManyToOne
        @JoinColumn(name = "go", referencedColumnName = "lo")
        @JoinColumn(name = "gs", referencedColumnName = "ls")
        @JoinColumn(name = "gn", referencedColumnName = "num")
        GroupRow groupRow;
    }

    @Embeddable
    static class Place {
        @Embedded Detail detail;
    }

    @Table(name = "mq_part48_der")
    static class Der implements Serializable {
        @Id @OneToOne @JoinColumn(name = "person") Customer order;
    }

    @Table(name = "mq_part48_deep")
    static class Deep implements Serializable {
        @Id Long id;
        @OneToOne @JoinColumn(name = "ud", unique = true) Der uder;
    }

    @Table(name = "mq_part48_hidden")
    @SoftDelete(columnName = "gone")
    static class Hidden {
        @Id Long id;
    }

    @Embeddable
    static class Contact {
        @ManyToOne @JoinColumn(name = "contact_id") Hidden soft;
    }

    @Table(name = "mq_part48_source")
    static class Source {
        @Id Long id;
        @Embedded Place place;
        @ManyToOne @JoinColumn(name = "dc") Derived derCode;
        @Embedded Contact contact;
    }

    @Table(name = "mq_part48_row")
    static class Row {
        @Id Long id;
        @ManyToOne @JoinColumn(name = "k_ud", referencedColumnName = "ud") Deep byDer;
        @ManyToOne @JoinColumn(name = "dc") Derived derCode;
        @Embedded @AssociationOverride(name = "soft", joinColumns = @JoinColumn(name = "destination_id"))
        Contact contact;
        @ManyToOne
        @JoinColumn(name = "fa", referencedColumnName = "ord")
        @JoinColumn(name = "fb", referencedColumnName = "seq")
        JoinedLine parent;
        @Embedded Place place;
        @ManyToOne
        @JoinColumn(name = "fa", referencedColumnName = "ord", insertable = false, updatable = false)
        @JoinColumn(name = "fc", referencedColumnName = "seq", insertable = false, updatable = false)
        JoinedLine other;
        Long fc;
        @ManyToOne
        @JoinColumn(name = "la", referencedColumnName = "ord")
        @JoinColumn(name = "lb", referencedColumnName = "seq")
        Leaf leaf;
        @ManyToOne
        @JoinColumn(name = "ca", referencedColumnName = "ord")
        @JoinColumn(name = "cb", referencedColumnName = "seq")
        Coded coded;
        @ManyToOne @JoinColumn(name = "dk") Derived derived;
        @ManyToOne @JoinColumn(name = "mk") Missing missing;
        @ManyToOne
        @JoinColumn(name = "ho", referencedColumnName = "ord")
        @JoinColumn(name = "hs", referencedColumnName = "seq")
        HeldLine held;
        @ManyToOne
        @JoinColumn(name = "ko", referencedColumnName = "lo")
        @JoinColumn(name = "ks", referencedColumnName = "ls")
        @JoinColumn(name = "kn", referencedColumnName = "num")
        GroupRow groupRow;
        @ManyToOne
        @JoinColumn(name = "xa", referencedColumnName = "customer_id")
        @JoinColumn(name = "xb", referencedColumnName = "floor")
        @JoinColumn(name = "xc", referencedColumnName = "seq")
        Location location;
    }

    @Test
    void ac_wrt_64_a_part_in_a_joined_parent_still_supplies_its_id() {
        joinedParent(null);
    }

    @Test
    void ac_wrt_67_only_the_association_inside_the_parent_key_is_unanswered() {
        joinedParent(PartialWriteTest.OuterOnly.class);
    }

    @Test
    void ac_wrt_67_a_reported_join_excludes_the_bulk_id_but_allows_null() {
        joinedParent(PartialWriteTest.NoMapping.class);
    }

    static Configuration joinedParentConfiguration(boolean referenceId) {
        var types = List.of(Customer.class, Line.class, JoinedLine.class, Base.class, Leaf.class, Coded.class,
                GroupRow.class, Derived.class, Missing.class, HeldLine.class, Location.class, Der.class,
                Deep.class, Hidden.class, Source.class, Row.class);
        String order = """
                <attributes>
                    <many-to-one name="order" id="true">
                        <join-column name="ord" referenced-column-name="id"/>
                    </many-to-one>
                </attributes>
                """;
        String xml = "<entity-mappings xmlns=\"https://jakarta.ee/xml/ns/persistence/orm\" version=\"3.1\">"
                + types.stream().map(t -> "<entity class=\"" + t.getName() + "\" access=\"FIELD\">"
                        + (referenceId && t == Coded.class ? order : "") + "</entity>")
                        .collect(java.util.stream.Collectors.joining()) + "</entity-mappings>";
        return new Configuration().addInputStream(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    private void joinedParent(Class<? extends PartialWriteTest.NoMapping> partial) {
        var cfg = joinedParentConfiguration(false)
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:joinedparts")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").setStatementInspector(q -> {
                    sql.add(q);
                    return q;
                });
        try (var sf = cfg.buildSessionFactory()) {
            var provider = new HibernateProviderSupport();
            assertThat(provider.foreignKeyColumn(sf, JoinedLine.class, "order"))
                    .isEqualTo(ForeignKeyColumn.PARENT_COLUMN);
            assertThat(provider.foreignKeyColumn(sf, Row.class, "parent.order.id"))
                    .isEqualTo(ForeignKeyColumn.LOCAL_COLUMN);
            sf.inTransaction(s -> {
                s.createNativeMutationQuery("insert into mq_part48_customer(id,code) values(8,1)").executeUpdate();
                for (String table : List.of("line", "joined", "leaf")) {
                    s.createNativeMutationQuery("insert into mq_part48_" + table + "(ord,seq) values(8,2)")
                            .executeUpdate();
                }
                s.createNativeMutationQuery("insert into mq_part48_code(ord,seq) values(1,2)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_part48_location(customer_id,floor,seq) values(8,3,2)")
                        .executeUpdate();
                var key = new ParentKey();
                key.order = 8L;
                key.seq = 2L;
                if (partial == PartialWriteTest.NoMapping.class) {
                    NoTablesProviderSupport.serving(sf, partial, () -> bulkWithoutMapping(s, key));
                    return;
                }
                // The owner still reports both columns. Only the association inside its key is unanswered.
                if (partial != null) {
                    NoTablesProviderSupport.serving(sf, partial,
                            () -> write(s, "parent", ParentKey.class, key, "fa,fb", 8L, 2L));
                    return;
                }
                for (var entry : Map.of("parent", "fa,fb", "place.detail.parent", "da,db", "leaf", "la,lb",
                        "other", "fa,fc").entrySet()) {
                    write(s, entry.getKey(), ParentKey.class, key, entry.getValue(), 8L, 2L);
                }
                var address = new AddressKey();
                address.seq = 2L;
                address.address = new Address();
                address.address.floor = 3L;
                address.address.customer = s.find(Customer.class, 8L);
                write(s, "location", AddressKey.class, address, "xa,xb,xc", 8L, 3L, 2L);
                s.createNativeMutationQuery("insert into mq_part48_group(lo,ls,num) values(1,2,5)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_part48_derived(person) values(1)").executeUpdate();
                nestedEntity(s);
                refuseCode(s, "coded", ParentKey.class, key, "ca,cb", "1,2");
                var group = new GroupKey();
                group.line = key;
                group.num = 5L;
                refuseCode(s, "groupRow", GroupKey.class, group, "ko,ks,kn", "1,2,5");
                refuseCode(s, "place.detail.groupRow", GroupKey.class, group, "go,gs,gn", "1,2,5");
                s.createNativeMutationQuery("insert into mq_part48_missing(person) values(8)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_part48_held(ord,seq) values(1,2)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_part48_source(id,dd,dm) values(8,1,8)").executeUpdate();
                derived(s);
                held(s);
            });
        }
    }

    /** An answer without a mapping past a to-one keeps the older insert check (D-438). */
    private void nestedEntity(Session s) {
        s.createNativeMutationQuery("delete from mq_part48_row").executeUpdate();
        var root = TableField.root(Row.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var order = ColumnField.of(Long.class, root, "coded.order", Customer.class);
        var customer = s.find(Customer.class, 8L);
        var columns = InsertColumns.<Long, Row>of(root).addKey(id, r -> r).add(order, r -> customer);
        var executor = ModelQueryExecutor.create(s, Row.class, ModelQueryConfig.defaults());
        assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(columns, Long.class, List.of(7L)).build()))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1801))
                .hasMessageContainingAll("coded.order", "outside the foreign key", "parameterized native insert");
        s.createNativeMutationQuery("insert into mq_part48_row(id,ca,cb) values(?1,?2,?3)")
                .setParameter(1, 7L).setParameter(2, 1L).setParameter(3, 2L).executeUpdate();
        assertThat(s.createNativeQuery("select id,ca,cb from mq_part48_row", Object[].class).getSingleResult())
                .containsExactly(7L, 1L, 2L);

        s.createNativeMutationQuery("insert into mq_part48_der(person) values(8)").executeUpdate();
        s.createNativeMutationQuery("insert into mq_part48_deep(id,ud) values(6,8)").executeUpdate();
        var nested = ColumnField.of(Long.class, root, "byDer.uder.order", Customer.class);
        var hit = ValuesInsert.builder(InsertColumns.<Long, Row>of(root).addKey(id, r -> r), Long.class, List.of(7L))
                .onConflict(id).doUpdate(u -> u.set(nested, customer)).build();
        assertThatThrownBy(() -> executor.insert(hit))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1804))
                .hasMessageContainingAll("cannot write Row.byDer.uder.order by value",
                        "the path crosses a to-one and can write a column of Row outside the foreign key",
                        "use a parameterized native update that sets every foreign key column");
        s.createNativeMutationQuery("update mq_part48_row set k_ud=?1 where id=?2")
                .setParameter(1, customer.id).setParameter(2, 7L).executeUpdate();
        assertThat(s.createNativeQuery("select id,k_ud from mq_part48_row", Object[].class).getSingleResult())
                .containsExactly(7L, 8L);
        s.createNativeMutationQuery("delete from mq_part48_row").executeUpdate();
    }

    @Test
    void ac_wrt_57_and_58_native_copies_preserve_a_derived_code_and_a_hidden_target() {
        try (var sf = joinedParentConfiguration(false)
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:nativecopies")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory()) {
            sf.inTransaction(s -> {
                s.createNativeMutationQuery("insert into mq_part48_customer(id,code) values(8,108)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_part48_derived(person) values(108)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_part48_hidden(id,gone) values(9,true)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_part48_source(id,dc,contact_id) values(5,108,9)")
                        .executeUpdate();
                nativeCopy(s, "derCode", Derived.class,
                        "joins to read the target id through Row.derCode and Source.derCode",
                        "dc", "dc", 108L);
                nativeCopy(s, "contact", Contact.class,
                        "always joins the target of Row.contact.soft, or one inside its key",
                        "destination_id", "contact_id", 9L);
            });
        }
    }

    private <T> void nativeCopy(Session s, String name, Class<T> type, String reason, String target, String from,
            long key) {
        var root = TableField.root(Row.class);
        var source = TableField.root(Source.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, name, type);
        var columns = InsertColumns.<Long, Row>of(root).addKey(id, r -> r).add(column, r -> null);
        var copy = ModelInsert.select(columns, source).map(id, ColumnField.of(Long.class, source, "id", Long.class))
                .map(column, ColumnField.of(Long.class, source, name, type)).all().build();
        var executor = ModelQueryExecutor.create(s, Row.class, ModelQueryConfig.defaults());
        assertThatThrownBy(() -> executor.insert(copy))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1801))
                .hasMessageContainingAll(reason, "parameterized native insert-select that copies every foreign key",
                        "column directly from the source row")
                .hasMessageNotContaining("LEFT join").hasMessageNotContaining("map two associations");
        s.createNativeMutationQuery("insert into mq_part48_row(id," + target + ") select id," + from
                + " from mq_part48_source where id=?1").setParameter(1, 5L).executeUpdate();
        assertThat(s.createNativeQuery("select id," + target + " from mq_part48_row", Object[].class)
                .getSingleResult()).containsExactly(5L, key);
        s.createNativeMutationQuery("delete from mq_part48_row").executeUpdate();
    }

    private void bulkWithoutMapping(Session s, ParentKey key) {
        var root = TableField.root(Row.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var coded = ColumnField.of(Long.class, root, "coded", ParentKey.class);
        var executor = ModelQueryExecutor.create(s, Row.class, ModelQueryConfig.defaults());
        var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
        s.createNativeMutationQuery("insert into mq_part48_row(id) values(7)").executeUpdate();
        String read = "select id,ca,cb from mq_part48_row";
        assertThatThrownBy(() -> executor.update(update.set(coded, key).all().build()))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1004))
                .hasMessageContainingAll("coded", "joins to read", "parameterized native update");
        assertThat(s.createNativeQuery(read, Object[].class).getSingleResult()).containsExactly(7L, null, null);
        s.createNativeMutationQuery("update mq_part48_row set ca=?1,cb=?2 where id=?3")
                .setParameter(1, 1L).setParameter(2, 2L).setParameter(3, 7L).executeUpdate();
        assertThat(s.createNativeQuery(read, Object[].class).getSingleResult()).containsExactly(7L, 1L, 2L);
        assertThat(executor.update(update.setNull(coded).all().build())).isOne();
        assertThat(s.createNativeQuery(read, Object[].class).getSingleResult()).containsExactly(7L, null, null);
    }

    private <T> void write(Session s, String path, Class<T> type, T key, String names, Long... expected) {
        var root = TableField.root(Row.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, type);
        var executor = ModelQueryExecutor.create(s, Row.class, ModelQueryConfig.defaults());
        var keys = InsertColumns.<Long, Row>of(root).addKey(id, r -> r);
        var rows = ValuesInsert.builder(keys, Long.class, List.of(8L));
        var values = ValuesInsert.builder(keys.add(column, r -> key), Long.class, List.of(8L));
        var source = TableField.root(Customer.class);
        var forms = type == AddressKey.class ? List.of("bulk", "row", "constant", "hit", "miss", "clear", "hitNull")
                : List.of("bulk", "row", "constant", "select", "hit", "miss", "copy", "clear", "hitNull");
        for (String form : forms) {
            s.createNativeMutationQuery("delete from mq_part48_row").executeUpdate();
            if (List.of("bulk", "hit", "copy").contains(form)) {
                s.createNativeMutationQuery("insert into mq_part48_row(id) values(8)").executeUpdate();
            } else if (form.equals("clear") || form.equals("hitNull")) {
                executor.insert(values.build());
            }
            switch (form) {
                case "bulk" -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(column, key).all().build());
                case "clear" -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .setNull(column).all().build());
                case "row" -> executor.insert(values.build());
                case "constant" -> executor.insert(rows.set(column, key).build());
                case "select" -> executor.insert(ModelInsert.select(keys, source)
                        .map(id, ColumnField.of(Long.class, source, "id", Long.class))
                        .set(column, key).all().build());
                case "hit", "miss" -> executor.insert(rows.onConflict(id).doUpdate(u -> u.set(column, key)).build());
                case "hitNull" -> executor.insert(rows.onConflict(id).doUpdate(u -> u.setNull(column)).build());
                case "copy" -> executor.insert(values.onConflict(id).doUpdate(u -> u.setFromRow(column)).build());
                default -> throw new AssertionError(form);
            }
            boolean empty = List.of("clear", "hitNull", "miss").contains(form);
            assertThat(s.createNativeQuery("select " + names + " from mq_part48_row", Object[].class)
                    .getSingleResult()).as(path + " " + form)
                    .containsExactly(empty ? new Object[expected.length] : expected);
        }
    }

    private <T> void refuseCode(Session s, String path, Class<T> type, T key, String names, String values) {
        var root = TableField.root(Row.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, type);
        var executor = ModelQueryExecutor.create(s, Row.class, ModelQueryConfig.defaults());
        var keys = InsertColumns.<Long, Row>of(root).addKey(id, r -> r);
        var rows = ValuesInsert.builder(keys, Long.class, List.of(8L));
        sql.clear();
        assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                .set(column, key).all().build())).hasMessageContainingAll("MQ1004", "id part order", "native update");
        assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys.add(column, r -> key),
                Long.class, List.of(8L)).build())).hasMessageContainingAll("MQ1801", "id part order", "native insert");
        assertThatThrownBy(() -> executor.insert(rows.set(column, key).build()))
                .hasMessageContainingAll("MQ1801", "id part order", "native insert");
        assertThatThrownBy(() -> executor.insert(rows.onConflict(id).doUpdate(u -> u.set(column, key)).build()))
                .hasMessageContainingAll("MQ1804", "id part order", "native update");
        assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys.add(column, r -> null),
                Long.class, List.of(8L)).build())).hasMessageContaining("MQ1801").hasMessageNotContaining("id part");
        assertThatThrownBy(() -> executor.insert(rows.onConflict(id).doUpdate(u -> u.setNull(column)).build()))
                .hasMessageContaining("MQ1804").hasMessageNotContaining("id part");
        assertThat(sql).isEmpty();
        s.createNativeMutationQuery("delete from mq_part48_row").executeUpdate();
        s.createNativeMutationQuery("insert into mq_part48_row(id," + names + ") values(8," + values + ")")
                .executeUpdate();
        sql.clear();
        assertThat(executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                .setNull(column).all().build())).isOne();
        for (String name : names.split(",")) {
            assertThat(sql).singleElement().asString().contains(name + "=null");
        }
        assertThat(s.createNativeQuery("select " + names + " from mq_part48_row", Object[].class)
                .getSingleResult()).containsOnlyNulls();
    }

    private void derived(Session s) {
        var root = TableField.root(Row.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, "derived", Long.class);
        var executor = ModelQueryExecutor.create(s, Row.class, ModelQueryConfig.defaults());
        for (boolean clear : List.of(false, true)) {
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
            sql.clear();
            assertThat(executor.update((clear ? update.setNull(column) : update.set(column, 8L))
                    .all().build())).isOne();
            assertThat(sql).anySatisfy(q -> assertThat(q).startsWith("update ").contains("dk="));
            assertThat(s.createNativeQuery("select dk from mq_part48_row", Long.class).getSingleResult())
                    .isEqualTo(clear ? null : 1L);
        }
        var keys = InsertColumns.<Long, Row>of(root).addKey(id, r -> r);
        var rows = ValuesInsert.builder(keys, Long.class, List.of(8L));
        var missing = ColumnField.of(Long.class, root, "missing", Long.class);
        sql.clear();
        for (var byId : List.of(column, missing)) {
            assertThatThrownBy(() -> executor.insert(rows.set(byId, 8L).build())).hasMessageContaining("MQ1801");
            assertThatThrownBy(() -> executor.insert(rows.onConflict(id).doUpdate(u -> u.set(byId, 8L)).build()))
                    .hasMessageContaining("MQ1804");
        }
        assertThat(sql).isEmpty();
        s.createNativeMutationQuery("delete from mq_part48_row").executeUpdate();
        sql.clear();
        executor.insert(ValuesInsert.builder(keys.add(missing, r -> null), Long.class, List.of(8L)).build());
        assertThat(sql).singleElement().asString().startsWith("insert ").contains("mk");
        assertThat(s.createNativeQuery("select mk from mq_part48_row", Long.class).getSingleResult()).isNull();
        s.createNativeMutationQuery("update mq_part48_row set mk=8").executeUpdate();
        sql.clear();
        executor.insert(rows.onConflict(id).doUpdate(u -> u.setNull(missing)).build());
        assertThat(sql).singleElement().asString().startsWith("merge ").contains("mk=");
        assertThat(s.createNativeQuery("select mk from mq_part48_row", Long.class).getSingleResult()).isNull();
        derivedEntity(s, "place.detail.derived", Derived.class,
                s.createQuery("from " + Derived.class.getName(), Derived.class).getSingleResult(), "dd", 1L);
        derivedEntity(s, "place.detail.missing", Missing.class,
                s.createQuery("from " + Missing.class.getName(), Missing.class).getSingleResult(), "dm", 8L);
    }

    private <T> void derivedEntity(Session s, String path, Class<T> type, T value, String name, Long expected) {
        var root = TableField.root(Row.class);
        var source = TableField.root(Source.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, type);
        var executor = ModelQueryExecutor.create(s, Row.class, ModelQueryConfig.defaults());
        var keys = InsertColumns.<Long, Row>of(root).addKey(id, r -> r);
        var columns = keys.add(column, r -> value);
        for (String form : List.of("row", "null", "constant", "select")) {
            s.createNativeMutationQuery("delete from mq_part48_row").executeUpdate();
            sql.clear();
            switch (form) {
                case "row" -> executor.insert(ValuesInsert.builder(columns, Long.class, List.of(8L)).build());
                case "null" -> executor.insert(ValuesInsert.builder(keys.add(column, r -> null), Long.class,
                        List.of(8L)).build());
                case "constant" -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(8L))
                        .set(column, value).build());
                case "select" -> executor.insert(ModelInsert.select(columns, source)
                        .map(id, ColumnField.of(Long.class, source, "id", Long.class))
                        .map(column, ColumnField.of(Long.class, source, path, type)).all().build());
                default -> throw new AssertionError(form);
            }
            assertThat(sql).singleElement().asString().startsWith("insert ").contains(name)
                    .contains(form.equals("select") ? "select " : "values ");
            assertThat(s.createNativeQuery("select " + name + " from mq_part48_row", Long.class).getSingleResult())
                    .as(path + " " + form).isEqualTo(form.equals("null") ? null : expected);
        }
    }

    private void held(Session s) {
        var key = new HeldKey();
        key.order = s.find(Customer.class, 8L);
        key.seq = 2L;
        var line = s.createQuery("from " + HeldLine.class.getName(), HeldLine.class).getSingleResult();
        var root = TableField.root(Row.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var byId = ColumnField.of(Long.class, root, "held", HeldKey.class);
        var column = ColumnField.of(Long.class, root, "place.detail.held", HeldLine.class);
        var executor = ModelQueryExecutor.create(s, Row.class, ModelQueryConfig.defaults());
        var keys = InsertColumns.<Long, Row>of(root).addKey(id, r -> r);
        var rows = ValuesInsert.builder(keys, Long.class, List.of(8L));
        for (String form : List.of("id", "entity", "row", "constant", "hit", "miss")) {
            s.createNativeMutationQuery("delete from mq_part48_row").executeUpdate();
            if (List.of("id", "entity", "hit").contains(form)) {
                s.createNativeMutationQuery("insert into mq_part48_row(id) values(8)").executeUpdate();
            }
            sql.clear();
            switch (form) {
                case "id" -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(byId, key).all().build());
                case "entity" -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(column, line).all().build());
                case "row" -> executor.insert(ValuesInsert.builder(keys.add(column, r -> line), Long.class,
                        List.of(8L)).build());
                case "constant" -> executor.insert(rows.set(column, line).build());
                case "hit", "miss" -> executor.insert(rows.onConflict(id).doUpdate(u -> u.set(column, line)).build());
                default -> throw new AssertionError(form);
            }
            String names = form.equals("id") ? "ho,hs" : "ha,hb";
            assertThat(sql).singleElement().asString().contains(names.split(","));
            assertThat(s.createNativeQuery("select " + names + " from mq_part48_row", Object[].class)
                    .getSingleResult()).as(form)
                    .containsExactly(form.equals("miss") ? new Long[2] : new Long[] {1L, 2L});
        }
    }
}
