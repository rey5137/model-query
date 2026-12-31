package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.portability.PortabilityCheck;
import com.rey.modelquery.portability.Target;
import com.rey.modelquery.tck.wrt.ValueKeyTest.Codes;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.DiscriminatorColumn;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.Any;
import org.hibernate.annotations.AnyDiscriminatorValue;
import org.hibernate.annotations.AnyKeyJavaClass;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;
import org.hibernate.annotations.SoftDelete;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

class HeldValueTest {
    @Entity
    @Table(name = "mq_given55_field", uniqueConstraints = {
            @UniqueConstraint(columnNames = "firstCode"),
            @UniqueConstraint(columnNames = {"firstCode", "lastCode"})})
    static class Customer {
        @Id Long id;
        Long firstCode;
        Long lastCode;
    }

    @Entity
    @Table(name = "mq_given55_getter", uniqueConstraints = {
            @UniqueConstraint(columnNames = "firstCode"),
            @UniqueConstraint(columnNames = {"firstCode", "lastCode"})})
    static class Buyer extends Codes {}

    @Entity @Table(name = "mq_given55_source")
    static class Source {
        @Id Long id;
    }

    @Embeddable
    static class FieldIdKey implements Serializable {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "fa", referencedColumnName = "id")
        Customer target;
        Long seqNo;

        @Override public int hashCode() { return Objects.hash(target, seqNo); }
        @Override public boolean equals(Object o) {
            return o instanceof FieldIdKey k && Objects.equals(seqNo, k.seqNo) && Objects.equals(target, k.target);
        }
    }

    @Entity @Table(name = "mq_key55_fieldid")
    static class FieldIdParent {
        @EmbeddedId FieldIdKey id;
        Long label;
    }

    @Embeddable
    static class FieldIdBox {
        @Embedded FieldIdKey part;
    }

    @Entity @Table(name = "mq_value55_fieldid")
    static class FieldIdRow {
        @Id Long id;
        Long mark;
        @Embedded FieldIdBox box;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "da", referencedColumnName = "id")
        Customer direct;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "pa", referencedColumnName = "fa")
        @JoinColumn(name = "pb", referencedColumnName = "seqNo")
        FieldIdParent parent;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "sa", referencedColumnName = "fa")
        @JoinColumn(name = "sb", referencedColumnName = "seqNo")
        FieldIdParent other;
    }

    @Embeddable
    static class FieldCodeKey implements Serializable {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "fa", referencedColumnName = "firstCode")
        Customer target;
        Long seqNo;

        @Override public int hashCode() { return Objects.hash(target, seqNo); }
        @Override public boolean equals(Object o) {
            return o instanceof FieldCodeKey k && Objects.equals(seqNo, k.seqNo) && Objects.equals(target, k.target);
        }
    }

    @Entity @Table(name = "mq_key55_fieldcode")
    static class FieldCodeParent {
        @EmbeddedId FieldCodeKey id;
        Long label;
    }

    @Embeddable
    static class FieldCodeBox {
        @Embedded FieldCodeKey part;
    }

    @Entity @Table(name = "mq_value55_fieldcode")
    static class FieldCodeRow {
        Long mark;
        @Id Long id;
        @Embedded FieldCodeBox box;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "da", referencedColumnName = "firstCode")
        Customer direct;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "pa", referencedColumnName = "fa")
        @JoinColumn(name = "pb", referencedColumnName = "seqNo")
        FieldCodeParent parent;
    }

    @Embeddable
    static class FieldPairKey implements Serializable {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "fa", referencedColumnName = "firstCode")
        @JoinColumn(name = "fb", referencedColumnName = "lastCode")
        Customer target;
        Long seqNo;

        @Override public int hashCode() { return Objects.hash(target, seqNo); }
        @Override public boolean equals(Object o) {
            return o instanceof FieldPairKey k && Objects.equals(seqNo, k.seqNo) && Objects.equals(target, k.target);
        }
    }

    @Entity @Table(name = "mq_key55_fieldpair")
    static class FieldPairParent {
        @EmbeddedId FieldPairKey id;
        Long label;
    }

    @Embeddable
    static class FieldPairBox {
        @Embedded FieldPairKey part;
    }

    @Entity @Table(name = "mq_value55_fieldpair")
    static class FieldPairRow {
        @Id Long id;
        @Embedded FieldPairBox box;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "da", referencedColumnName = "firstCode")
        @JoinColumn(name = "db", referencedColumnName = "lastCode")
        Customer direct;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "pa", referencedColumnName = "fa")
        @JoinColumn(name = "pb", referencedColumnName = "fb")
        @JoinColumn(name = "pc", referencedColumnName = "seqNo")
        FieldPairParent parent;
    }

    @Embeddable
    static class FieldPartKey implements Serializable {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "fa", referencedColumnName = "fa")
        @JoinColumn(name = "fb", referencedColumnName = "seqNo")
        FieldCodeParent target;
        Long seqNo;

        @Override public int hashCode() { return Objects.hash(target, seqNo); }
        @Override public boolean equals(Object o) {
            return o instanceof FieldPartKey k && Objects.equals(seqNo, k.seqNo) && Objects.equals(target, k.target);
        }
    }

    @Entity @Table(name = "mq_key55_fieldpart")
    static class FieldPartParent {
        @EmbeddedId FieldPartKey id;
        Long label;
    }

    @Embeddable
    static class FieldPartBox {
        @Embedded FieldPartKey part;
    }

    @Entity @Table(name = "mq_value55_fieldpart")
    static class FieldPartRow {
        @Id Long id;
        @Embedded FieldPartBox box;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "da", referencedColumnName = "fa")
        @JoinColumn(name = "db", referencedColumnName = "seqNo")
        FieldCodeParent direct;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "pa", referencedColumnName = "fa")
        @JoinColumn(name = "pb", referencedColumnName = "fb")
        @JoinColumn(name = "pc", referencedColumnName = "seqNo")
        FieldPartParent parent;
    }

    @Embeddable
    static class GetterIdKey implements Serializable {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "fa", referencedColumnName = "id")
        Buyer target;
        Long seqNo;

        @Override public int hashCode() { return Objects.hash(target, seqNo); }
        @Override public boolean equals(Object o) {
            return o instanceof GetterIdKey k && Objects.equals(seqNo, k.seqNo) && Objects.equals(target, k.target);
        }
    }

    @Entity @Table(name = "mq_key55_getterid")
    static class GetterIdParent {
        @EmbeddedId GetterIdKey id;
        Long label;
    }

    @Embeddable
    static class GetterIdBox {
        @Embedded GetterIdKey part;
    }

    @Entity @Table(name = "mq_value55_getterid")
    static class GetterIdRow {
        @Id Long id;
        @Embedded GetterIdBox box;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "da", referencedColumnName = "id")
        Buyer direct;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "pa", referencedColumnName = "fa")
        @JoinColumn(name = "pb", referencedColumnName = "seqNo")
        GetterIdParent parent;
    }

    @Embeddable
    static class GetterCodeKey implements Serializable {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "fa", referencedColumnName = "firstCode")
        Buyer target;
        Long seqNo;

        @Override public int hashCode() { return Objects.hash(target, seqNo); }
        @Override public boolean equals(Object o) {
            return o instanceof GetterCodeKey k && Objects.equals(seqNo, k.seqNo) && Objects.equals(target, k.target);
        }
    }

    @Entity @Table(name = "mq_key55_gettercode")
    static class GetterCodeParent {
        @EmbeddedId GetterCodeKey id;
        Long label;
    }

    @Embeddable
    static class GetterCodeBox {
        @Embedded GetterCodeKey part;
    }

    @Entity @Table(name = "mq_value55_gettercode")
    static class GetterCodeRow {
        @Id Long id;
        @Embedded GetterCodeBox box;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "da", referencedColumnName = "firstCode")
        Buyer direct;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "pa", referencedColumnName = "fa")
        @JoinColumn(name = "pb", referencedColumnName = "seqNo")
        GetterCodeParent parent;
    }

    @Embeddable
    static class GetterPairKey implements Serializable {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "fa", referencedColumnName = "firstCode")
        @JoinColumn(name = "fb", referencedColumnName = "lastCode")
        Buyer target;
        Long seqNo;

        @Override public int hashCode() { return Objects.hash(target, seqNo); }
        @Override public boolean equals(Object o) {
            return o instanceof GetterPairKey k && Objects.equals(seqNo, k.seqNo) && Objects.equals(target, k.target);
        }
    }

    @Entity @Table(name = "mq_key55_getterpair")
    static class GetterPairParent {
        @EmbeddedId GetterPairKey id;
        Long label;
    }

    @Embeddable
    static class GetterPairBox {
        @Embedded GetterPairKey part;
    }

    @Entity @Table(name = "mq_value55_getterpair")
    static class GetterPairRow {
        @Id Long id;
        @Embedded GetterPairBox box;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "da", referencedColumnName = "firstCode")
        @JoinColumn(name = "db", referencedColumnName = "lastCode")
        Buyer direct;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "pa", referencedColumnName = "fa")
        @JoinColumn(name = "pb", referencedColumnName = "fb")
        @JoinColumn(name = "pc", referencedColumnName = "seqNo")
        GetterPairParent parent;
    }

    @Embeddable
    static class GetterPartKey implements Serializable {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "fa", referencedColumnName = "fa")
        @JoinColumn(name = "fb", referencedColumnName = "seqNo")
        GetterCodeParent target;
        Long seqNo;

        @Override public int hashCode() { return Objects.hash(target, seqNo); }
        @Override public boolean equals(Object o) {
            return o instanceof GetterPartKey k && Objects.equals(seqNo, k.seqNo) && Objects.equals(target, k.target);
        }
    }

    @Entity @Table(name = "mq_key55_getterpart")
    static class GetterPartParent {
        @EmbeddedId GetterPartKey id;
        Long label;
    }

    @Embeddable
    static class GetterPartBox {
        @Embedded GetterPartKey part;
    }

    @Entity @Table(name = "mq_value55_getterpart")
    static class GetterPartRow {
        @Id Long id;
        @Embedded GetterPartBox box;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "da", referencedColumnName = "fa")
        @JoinColumn(name = "db", referencedColumnName = "seqNo")
        GetterCodeParent direct;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "pa", referencedColumnName = "fa")
        @JoinColumn(name = "pb", referencedColumnName = "fb")
        @JoinColumn(name = "pc", referencedColumnName = "seqNo")
        GetterPartParent parent;
    }

    private static final List<Mapping> MAPPINGS = List.of(
            new Mapping(FieldIdRow.class, FieldIdParent.class, Customer.class, "id"),
            new Mapping(FieldCodeRow.class, FieldCodeParent.class, Customer.class, "firstCode"),
            new Mapping(FieldPairRow.class, FieldPairParent.class, Customer.class, "firstCode,lastCode"),
            new Mapping(FieldPartRow.class, FieldPartParent.class, Customer.class, "firstCode,6"),
            new Mapping(GetterIdRow.class, GetterIdParent.class, Buyer.class, "id"),
            new Mapping(GetterCodeRow.class, GetterCodeParent.class, Buyer.class, "firstCode"),
            new Mapping(GetterPairRow.class, GetterPairParent.class, Buyer.class, "firstCode,lastCode"),
            new Mapping(GetterPartRow.class, GetterPartParent.class, Buyer.class, "firstCode,6"));

    private enum State {
        LOADED, PROXY, INITIALIZED, DETACHED_PROXY, DETACHED, FULL, ID_ONLY, NO_ID, CODES_ONLY, NIL
    }

    private enum Container {
        ROOT("direct"), DIRECT("box.part.target"), WHOLE("box.part"), DEEP("box"), TARGET_ID("parent"), OWN_ID("id");

        final String path;

        Container(String path) {
            this.path = path;
        }
    }

    private enum Form {
        BULK, ROW, CONSTANT, SELECT, HIT, MISS, PERSIST, PLAIN_PERSIST, THROUGH, DIRTY;

        boolean existing() {
            return this == BULK || this == HIT || this == THROUGH || this == DIRTY;
        }

        boolean applies(Container container, State state) {
            if (container == Container.OWN_ID) {
                return this == ROW || this == CONSTANT || this == SELECT || this == PERSIST || this == PLAIN_PERSIST;
            }
            if (state == State.NIL && (container == Container.ROOT || container == Container.DIRECT)) {
                return this != CONSTANT && this != SELECT;
            }
            return true;
        }
    }

    private record Mapping(Class<?> row, Class<?> parent, Class<?> leaf, String references) {
        String source() {
            return leaf.getAnnotation(Table.class).name();
        }

        String table(Container container) {
            return (container == Container.OWN_ID ? parent : row).getAnnotation(Table.class).name();
        }

        String columns(Container container) {
            boolean pair = references.contains(",");
            return switch (container) {
                case ROOT -> pair ? "da,db" : "da";
                case DIRECT -> pair ? "fa,fb" : "fa";
                case TARGET_ID -> pair ? "pa,pb,pc" : "pa,pb";
                default -> pair ? "fa,fb,seqNo" : "fa,seqNo";
            };
        }

        String projection(Container container, boolean old) {
            return switch (container) {
                case ROOT, DIRECT -> references;
                default -> references + (old ? ",4" : ",5");
            };
        }

        Object instance(Session s, State state) {
            Object value = switch (state) {
                case NIL -> null;
                case LOADED, DETACHED -> s.find(leaf, 8L);
                case PROXY, INITIALIZED, DETACHED_PROXY -> s.getReference(leaf, 8L);
                default -> {
                    Long id = state == State.NO_ID || state == State.CODES_ONLY ? null : 8L;
                    boolean full = state == State.FULL || state == State.CODES_ONLY;
                    if (leaf == Buyer.class) {
                        var buyer = new Buyer();
                        buyer.setId(id);
                        buyer.setFirstCode(full ? 1L : null);
                        buyer.setLastCode(full ? 2L : null);
                        yield buyer;
                    }
                    var customer = new Customer();
                    customer.id = id;
                    customer.firstCode = full ? 1L : null;
                    customer.lastCode = full ? 2L : null;
                    yield customer;
                }
            };
            if (state == State.INITIALIZED) {
                Hibernate.initialize(value);
            }
            if (state == State.DETACHED || state == State.DETACHED_PROXY) {
                s.detach(value);
            }
            if (state != State.NIL) {
                assertThat(value).isNotNull();
                assertThat(Hibernate.isInitialized(value))
                        .isEqualTo(state != State.PROXY && state != State.DETACHED_PROXY);
            }
            return value;
        }

        Object value(Session s, Container container, State state) throws ReflectiveOperationException {
            Object target = instance(s, state);
            if (references.equals("firstCode,6") && target != null) {
                Class<?> nested = row.getDeclaredField("direct").getType();
                Object id = key(nested, target, 6L);
                target = nested.getDeclaredConstructor().newInstance();
                nested.getDeclaredField("id").set(target, id);
            }
            if (container == Container.ROOT || container == Container.DIRECT) {
                return target;
            }
            Object key = key(parent, target, 5L);
            if (container != Container.DEEP) {
                return key;
            }
            var box = row.getDeclaredField("box").getType().getDeclaredConstructor().newInstance();
            box.getClass().getDeclaredField("part").set(box, key);
            return box;
        }
    }

    private static Object key(Class<?> parent, Object target, Long seq) throws ReflectiveOperationException {
        var type = parent.getDeclaredField("id").getType();
        var id = type.getDeclaredConstructor().newInstance();
        type.getDeclaredField("target").set(id, target);
        type.getDeclaredField("seqNo").set(id, seq);
        return id;
    }

    private record Result(String mapping, String container, String state, String form, String expected,
            String stored, String outcome) {}

    @Test
    void ac_wrt_66_native_key_matrix() throws ReflectiveOperationException {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:held55")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .setProperty("hibernate.hbm2ddl.halt_on_error", "true")
                .addAnnotatedClass(Source.class).addAnnotatedClass(Customer.class).addAnnotatedClass(Buyer.class);
        for (var m : MAPPINGS) {
            cfg.addAnnotatedClass(m.row).addAnnotatedClass(m.parent);
        }
        var results = new ArrayList<Result>();
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                // A bad key must be visible in the row even if a constraint would usually mask it.
                sql(s, "set referential_integrity false");
                sql(s, "insert into mq_given55_source values(7)");
                for (String table : List.of("mq_given55_field", "mq_given55_getter")) {
                    sql(s, "insert into " + table + "(id,firstCode,lastCode) values(8,1,2),(9,3,4)");
                }
                for (var m : MAPPINGS) {
                    String cols = m.columns(Container.OWN_ID);
                    String old = m.projection(Container.OWN_ID, true);
                    sql(s, "insert into " + m.table(Container.OWN_ID) + "(" + cols + ",label) select " + old
                            + ",9 from " + m.source() + " where id=9");
                }
                sql(s, "insert into mq_key55_fieldcode(fa,seqNo,label) values(1,6,8),(3,6,8)");
                sql(s, "insert into mq_key55_gettercode(fa,seqNo,label) values(1,6,8),(3,6,8)");
            });
            for (var m : MAPPINGS) {
                for (var container : Container.values()) {
                    for (var state : State.values()) {
                        for (var form : Form.values()) {
                            if (form.applies(container, state)) {
                                results.add(measure(sf, m, container, state, form));
                            }
                        }
                    }
                }
            }
        }
        if (Boolean.getBoolean("held.values.report")) {
            for (var r : results) {
                System.out.println(String.join("\t", "HELD", r.mapping, r.container, r.state, r.form, r.expected,
                        r.stored, r.outcome));
            }
        }
        check(results);
    }

    private static Result measure(SessionFactory sf, Mapping m, Container container, State state, Form form)
            throws ReflectiveOperationException {
        try (var s = sf.openSession()) {
            var tx = s.beginTransaction();
            try {
                String table = m.table(container);
                String cols = m.columns(container);
                boolean own = container == Container.OWN_ID;
                String read = "select " + cols + " from " + table + " where " + (own ? "label" : "id") + "=7";
                if (form.existing()) {
                    sql(s, "insert into " + table + "(id," + cols + ") select 7," + m.projection(container, true)
                            + " from " + m.source() + " where id=9");
                }
                String expected = one(s, "select " + m.projection(container, false) + " from " + m.source()
                        + " where id=8");
                if (form == Form.MISS) {
                    expected = expected.replaceAll("[0-9]+", "null");
                } else if (state == State.NIL) {
                    expected = expected.replaceAll("[0-9]+", "null");
                    if (container != Container.ROOT && container != Container.DIRECT) {
                        expected = expected.substring(0, expected.lastIndexOf(',') + 1) + "5";
                    }
                }
                assertThat(one(s, read)).isEqualTo(form.existing()
                        ? one(s, "select " + m.projection(container, true) + " from " + m.source() + " where id=9")
                        : "absent");
                Object value = m.value(s, container, state);
                Class<?> type = m.row;
                for (String part : container.path.split("\\.")) {
                    if (own || container == Container.TARGET_ID) {
                        type = m.parent.getDeclaredField("id").getType();
                    } else {
                        type = type.getDeclaredField(part).getType();
                    }
                }
                String error = null;
                try {
                    if (form == Form.PLAIN_PERSIST || form == Form.DIRTY) {
                        plain(s, m, container, form, value);
                    } else if (own) {
                        insertId(s, m.parent, type, form, value);
                    } else {
                        write(s, m.row, container.path, type, form, value);
                    }
                    s.flush();
                } catch (ModelQueryException e) {
                    error = e.code().name();
                } catch (RuntimeException | AssertionError e) {
                    error = e.getClass().getSimpleName();
                }
                String stored = one(s, read);
                if (error == null) {
                    error = stored.equals(expected) ? "right" : "wrong";
                }
                return new Result(m.row.getSimpleName(), container.name(), state.name(), form.name(),
                        expected, stored, error);
            } finally {
                tx.rollback();
            }
        }
    }

    private static void sql(Session s, String sql) {
        s.createNativeMutationQuery(sql).executeUpdate();
    }

    private static String one(Session s, String sql) {
        return s.doReturningWork(c -> {
            try (var statement = c.createStatement(); var rs = statement.executeQuery(sql)) {
                if (!rs.next()) {
                    return "absent";
                }
                var fields = new ArrayList<String>();
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                    fields.add(rs.getString(i));
                }
                assertThat(rs.next()).as(sql).isFalse();
                return String.join(",", fields);
            }
        });
    }

    private static void plain(Session s, Mapping m, Container container, Form form, Object value)
            throws ReflectiveOperationException {
        if (container == Container.OWN_ID) {
            Object parent = m.parent.getDeclaredConstructor().newInstance();
            m.parent.getDeclaredField("id").set(parent, value);
            m.parent.getDeclaredField("label").set(parent, 7L);
            s.persist(parent);
            return;
        }
        Object row = form == Form.DIRTY ? s.find(m.row, 7L) : m.row.getDeclaredConstructor().newInstance();
        if (form == Form.PLAIN_PERSIST) {
            m.row.getDeclaredField("id").set(row, 7L);
        }
        if (container == Container.TARGET_ID) {
            value = s.getReference(m.parent, value);
        }
        String[] parts = container.path.split("\\.");
        Object owner = row;
        for (int i = 0; i < parts.length - 1; i++) {
            var field = owner.getClass().getDeclaredField(parts[i]);
            if (field.get(owner) == null) {
                field.set(owner, field.getType().getDeclaredConstructor().newInstance());
            }
            owner = field.get(owner);
        }
        owner.getClass().getDeclaredField(parts[parts.length - 1]).set(owner, value);
        if (form == Form.PLAIN_PERSIST) {
            s.persist(row);
        }
    }

    private static <E, K> void insertId(Session s, Class<E> entity, Class<K> type, Form form, Object value) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", type);
        var label = ColumnField.of(Long.class, root, "label", Long.class);
        var columns = InsertColumns.<Long, E>of(root).add(label, n -> n);
        var row = columns.addKey(id, n -> type.cast(value));
        var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
        var source = TableField.root(Source.class);
        switch (form) {
            case ROW -> executor.insert(ValuesInsert.builder(row, type, List.of(7L)).build());
            case CONSTANT -> executor.insert(ValuesInsert.builder(columns, type, List.of(7L))
                    .set(id, type.cast(value)).build());
            case SELECT -> executor.insert(ModelInsert.select(columns, source)
                    .map(label, ColumnField.of(Long.class, source, "id", Long.class))
                    .set(id, type.cast(value)).all().build());
            case PERSIST -> executor.persist(ModelPersist.of(row, type, 7L));
            default -> throw new AssertionError(form);
        }
    }

    private static <E, T> void write(Session s, Class<E> entity, String path, Class<T> type, Form form, Object input) {
        T value = type.cast(input);
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, type);
        var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
        var keys = InsertColumns.<Long, E>of(root).addKey(id, n -> n);
        var columns = keys.add(column, n -> value);
        var rows = ValuesInsert.builder(keys, Long.class, List.of(7L));
        var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
        var source = TableField.root(Source.class);
        switch (form) {
            case BULK, THROUGH -> {
                var change = (value == null ? update.setNull(column) : update.set(column, value)).whereKey(7L);
                executor.update(form == Form.BULK ? change.build() : change.throughEntities().build());
            }
            case ROW -> executor.insert(ValuesInsert.builder(columns, Long.class, List.of(7L)).build());
            case CONSTANT -> executor.insert(rows.set(column, value).build());
            case SELECT -> executor.insert(ModelInsert.select(keys, source)
                    .map(id, ColumnField.of(Long.class, source, "id", Long.class)).set(column, value).all().build());
            case HIT, MISS -> executor.insert(rows.onConflict(id)
                    .doUpdate(u -> value == null ? u.setNull(column) : u.set(column, value)).build());
            case PERSIST -> executor.persist(ModelPersist.of(columns, Long.class, 7L));
            default -> throw new AssertionError(form);
        }
    }

    @Entity @Table(name = "mq_held55_primitive", uniqueConstraints = @UniqueConstraint(columnNames = {"a", "b"}))
    static class PrimitiveTarget {
        @Id Long id;
        int a;
        int b;
    }

    @Embeddable
    static class PrimitivePart {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "fa", referencedColumnName = "a")
        @JoinColumn(name = "fb", referencedColumnName = "b")
        PrimitiveTarget target;
    }

    @Entity @Table(name = "mq_held55_owner")
    static class PrimitiveOwner {
        @Id Long id;
        @Embedded PrimitivePart part;
    }

    @Test
    void ac_vnd_34_primitive_fields_on_a_proxy_do_not_supply_a_composite_key_even_when_loaded() {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:held55primitive")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .addAnnotatedClass(PrimitiveTarget.class).addAnnotatedClass(PrimitiveOwner.class);
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                sql(s, "insert into mq_held55_primitive(id,a,b) values(8,1,2),(9,0,0)");
                sql(s, "insert into mq_held55_owner(id,fa,fb) values(7,1,2)");
                var root = TableField.root(PrimitiveOwner.class);
                var id = ColumnField.of(Long.class, root, "id", Long.class);
                var part = ColumnField.of(Long.class, root, "part", PrimitivePart.class);
                var value = new PrimitivePart();
                value.target = s.getReference(PrimitiveTarget.class, 8L);
                Hibernate.initialize(value.target);
                var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(part, value).all().build();
                var executor = ModelQueryExecutor.create(s, PrimitiveOwner.class, ModelQueryConfig.defaults());
                assertThatThrownBy(() -> executor.update(update))
                        .hasMessageContainingAll("MQ1004", "part.target", "a, b", "find", "set a, b");
                assertThat(one(s, "select fa,fb from mq_held55_owner")).isEqualTo("1,2");
                value.target = new PrimitiveTarget();
                assertThat(executor.update(update)).isOne();
                assertThat(one(s, "select fa,fb from mq_held55_owner")).isEqualTo("0,0");
            });
        }
    }

    @MappedSuperclass
    static class Alternate {
        Long code;
        Long region;
    }

    @Entity @Table(name = "mq_value55_account", uniqueConstraints = {
            @UniqueConstraint(columnNames = "code"), @UniqueConstraint(columnNames = {"code", "region"})})
    static class Account extends Alternate {
        @Id @GeneratedValue Long id;
        @Version Integer revision;
    }

    @MappedSuperclass
    static class Assignments<T extends Alternate> {
        @ManyToOne @JoinColumn(name = "ca", referencedColumnName = "code")
        T singleCode;
        @ManyToOne @JoinColumn(name = "cb", referencedColumnName = "code")
        @JoinColumn(name = "cr", referencedColumnName = "region")
        T pair;
    }

    @MappedSuperclass
    static class Free<T> extends Assignments<Account> {
        @ManyToOne @JoinColumn(name = "fc", referencedColumnName = "code")
        T free;
    }

    @Embeddable @DiscriminatorColumn(name = "kind")
    static class Detail {
        Long amount;
    }

    @Embeddable
    static class Extra extends Detail {
        @ManyToOne @JoinColumn(name = "ec", referencedColumnName = "code")
        Account account;
    }

    @Embeddable
    static class Choice {
        @Any @AnyKeyJavaClass(Long.class) @JoinColumn(name = "chosen") @Column(name = "category")
        @AnyDiscriminatorValue(discriminator = "A", entity = Account.class)
        Object selection;
    }

    @Entity @Table(name = "mq_value55_detail")
    static class DetailRow {
        @Id Long id;
        @Embedded Detail detail;
    }

    @Entity @Table(name = "mq_value55_owner")
    static class Owner extends Free<Account> {
        @Id Long id;
        @Embedded Choice choice;
        @Embedded Links links;
    }

    @Embeddable
    static class Links {
        @ManyToOne @JoinColumn(name = "account_id")
        Account account;
        @ManyToOne @JoinColumn(name = "pa", referencedColumnName = "fa")
        @JoinColumn(name = "pb", referencedColumnName = "fb")
        @JoinColumn(name = "ps", referencedColumnName = "seqNo")
        PrimitiveParent parent;
    }

    @Embeddable
    static class PrimitiveId implements Serializable {
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "fa", referencedColumnName = "a")
        @JoinColumn(name = "fb", referencedColumnName = "b")
        PrimitiveTarget target;
        Long seqNo;

        @Override public int hashCode() { return Objects.hash(seqNo); }
        @Override public boolean equals(Object o) {
            return o instanceof PrimitiveId k && Objects.equals(seqNo, k.seqNo) && Objects.equals(target, k.target);
        }
    }

    @Entity @Table(name = "mq_value55_parent")
    static class PrimitiveParent {
        @EmbeddedId PrimitiveId id;
    }

    private static SessionFactory accounts() {
        return new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:held55account")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .addAnnotatedClass(Account.class).addAnnotatedClass(Owner.class).addAnnotatedClass(DetailRow.class)
                .addAnnotatedClass(Detail.class).addAnnotatedClass(Extra.class)
                .addAnnotatedClass(PrimitiveParent.class).addAnnotatedClass(PrimitiveTarget.class)
                .buildSessionFactory();
    }

    @Test
    void ac_wrt_66_use_the_actual_entity_in_a_generic_association_and_a_subclass() {
        try (var sf = accounts()) {
            sf.inTransaction(s -> {
                sql(s, "insert into mq_value55_account(id,code,region,revision) values(8,11,12,0)");
                var supplied = new Account();
                supplied.id = 8L;
                for (String path : List.of("singleCode", "pair", "free")) {
                    for (var form : List.of(Form.ROW, Form.CONSTANT, Form.HIT)) {
                        assertThatThrownBy(() -> write(s, Owner.class, path, Account.class, form, supplied))
                                .hasMessageContainingAll(form == Form.HIT ? "MQ1804" : "MQ1801", "Account", "code")
                                .hasMessageNotContaining("given Object");
                    }
                }
                assertThatThrownBy(() -> write(s, Owner.class, "pair", Alternate.class, Form.BULK, supplied))
                        .hasMessageContainingAll("MQ1004", "region");
                var extra = new Extra();
                extra.account = supplied;
                assertThatThrownBy(() -> write(s, DetailRow.class, "detail", Detail.class, Form.ROW, extra))
                        .hasMessageContainingAll("MQ1801", "detail.account", "code");
                var choice = new Choice();
                choice.selection = new Account();
                assertThatThrownBy(() -> write(s, Owner.class, "choice", Choice.class, Form.ROW, choice))
                        .hasMessageContainingAll("MQ1801", "choice.selection", "Account", "id");
                supplied.code = 11L;
                supplied.region = 12L;
                write(s, Owner.class, "pair", Account.class, Form.ROW, supplied);
                write(s, DetailRow.class, "detail", Detail.class, Form.ROW, extra);
                assertThat(one(s, "select ec from mq_value55_detail")).isEqualTo("11");
                choice.selection = supplied;
                write(s, Owner.class, "choice", Choice.class, Form.BULK, choice);
                assertThat(one(s, "select cb,cr,chosen,category from mq_value55_owner")).isEqualTo("11,12,8,A");
            });
        }
    }

    @Test
    void ac_vnd_34_a_primitive_field_proxy_inside_the_target_id_cannot_supply_a_key() {
        try (var sf = accounts()) {
            sf.inTransaction(s -> {
                sql(s, "insert into mq_held55_primitive(id,a,b) values(8,1,2)");
                sql(s, "insert into mq_value55_parent(fa,fb,seqNo) values(1,2,5)");
                var key = new PrimitiveId();
                key.seqNo = 5L;
                key.target = s.getReference(PrimitiveTarget.class, 8L);
                var parent = new PrimitiveParent();
                parent.id = key;
                var reference = s.getReference(PrimitiveParent.class, key);
                for (boolean loaded : List.of(false, true)) {
                    if (loaded) {
                        Hibernate.initialize(key.target);
                    }
                    for (var value : List.of(parent, reference)) {
                        assertThatThrownBy(() -> write(s, Owner.class, "links.parent", PrimitiveParent.class,
                                Form.ROW, value))
                                .hasMessageContainingAll("MQ1801", "id.target.a", "id.target.b");
                    }
                    assertThat(Hibernate.isInitialized(key.target)).isEqualTo(loaded);
                }
                key.target = Hibernate.unproxy(key.target, PrimitiveTarget.class);
                write(s, Owner.class, "links.parent", PrimitiveParent.class, Form.ROW, parent);
                assertThat(one(s, "select pa,pb,ps from mq_value55_owner")).isEqualTo("1,2,5");
            });
        }
    }

    @Test
    void ac_wrt_66_an_identifier_is_independent_of_the_version_or_unsaved_value() {
        try (var sf = accounts()) {
            sf.inTransaction(s -> {
                sql(s, "insert into mq_value55_account(id,revision) values(8,0),(0,0),(-1,0)");
                var value = new Account();
                assertThatThrownBy(() -> write(s, Owner.class, "links.account", Account.class, Form.ROW, value))
                        .hasMessageContainingAll("MQ1801", "holds no value for id");
                for (long id : List.of(8L, 0L, -1L)) {
                    value.id = id;
                    value.revision = 0;
                    write(s, Owner.class, "links.account", Account.class, Form.ROW, value);
                    assertThat(one(s, "select account_id from mq_value55_owner")).isEqualTo(String.valueOf(id));
                    sql(s, "update mq_value55_owner set account_id=null");
                    write(s, Owner.class, "links.account", Account.class, Form.BULK, value);
                    assertThat(one(s, "select account_id from mq_value55_owner")).isEqualTo(String.valueOf(id));
                    sql(s, "delete from mq_value55_owner");
                }
            });
        }
    }

    public static class EncodedCode implements AttributeConverter<Long, Long> {
        @Override
        public Long convertToDatabaseColumn(Long code) {
            return code == null ? null : code + 100;
        }

        @Override
        public Long convertToEntityAttribute(Long stored) {
            return stored == null ? null : stored - 100;
        }
    }

    @Entity @Table(name = "mq_held55_converted")
    static class HeldConverted {
        @Id Long id;
        @Convert(converter = EncodedCode.class) @Column(unique = true)
        Long code;
    }

    @Entity @SoftDelete @Table(name = "mq_held55_soft")
    static class HeldSoft {
        @Id Long id;
    }

    @Entity @Table(name = "mq_held55_special")
    static class HeldSpecial {
        @Id Long id;
        Long mark;
        @Embedded SpecialKeys keys;
    }

    @Embeddable
    static class SpecialKeys {
        @ManyToOne @JoinColumn(name = "encoded", referencedColumnName = "code")
        HeldConverted converted;
        @ManyToOne @NotFound(action = NotFoundAction.IGNORE)
        HeldConverted optionalTarget;
        @ManyToOne HeldSoft soft;
    }

    @Test
    void ac_wrt_66_converted_keys_and_joined_targets() {
        try (var sf = special()) {
            sf.inTransaction(s -> {
                sql(s, "insert into mq_held55_converted(id,code) values(8,111)");
                sql(s, "insert into mq_held55_special(id) values(7)");
                var value = new HeldConverted();
                value.id = 8L;
                assertThatThrownBy(() -> write(s, HeldSpecial.class, "keys.converted", HeldConverted.class,
                        Form.BULK, value))
                        .hasMessageContainingAll("MQ1004", "holds no value for code");
                value.code = 11L;
                write(s, HeldSpecial.class, "keys.converted", HeldConverted.class, Form.BULK, value);
                assertThat(one(s, "select encoded from mq_held55_special")).isEqualTo("111");
                write(s, HeldSpecial.class, "keys.optionalTarget", HeldConverted.class, Form.BULK, value);
                assertThat(one(s, "select optionalTarget_id from mq_held55_special")).isEqualTo("8");
                assertThatThrownBy(() -> write(s, HeldSpecial.class, "keys.soft", HeldSoft.class,
                        Form.BULK, new HeldSoft()))
                        .hasMessageContainingAll("MQ1004", "whose target the provider always joins")
                        .hasMessageNotContaining("holds no value");
            });
        }
    }

    private static SessionFactory special() {
        return new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:held55special")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").addAnnotatedClass(HeldConverted.class)
                .addAnnotatedClass(HeldSoft.class).addAnnotatedClass(HeldSpecial.class).buildSessionFactory();
    }

    @Test
    void ac_ins_44_a_dry_run_refuses_a_missing_alternate_attribute() {
        var root = TableField.root(FieldCodeRow.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var target = ColumnField.of(Long.class, root, "box.part.target", Customer.class);
        var keys = InsertColumns.<Long, FieldCodeRow>of(root).addKey(id, n -> n);
        var customer = new Customer();
        customer.id = 8L;
        var insert = ValuesInsert.builder(keys.add(target, n -> customer), Long.class, List.of(7L)).build();
        var h2 = Target.of(DatabaseVendor.H2, "2.3.232");
        var postgres = Target.of(DatabaseVendor.POSTGRESQL, "15.4");
        var mysql = Target.of(DatabaseVendor.MYSQL, "8.0.36");
        var check = PortabilityCheck.of(List.of(FieldCodeRow.class, FieldCodeParent.class, Customer.class),
                        ModelQueryConfig.defaults()).targets(h2, postgres, mysql)
                .call("row", FieldCodeRow.class, x -> x.insert(insert));
        assertThatThrownBy(check::assertPortable).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("row on " + h2 + ": REFUSED MQ1801", "row on " + postgres + ": REFUSED MQ1801",
                        "row on " + mysql + ": REFUSED MQ1801", "firstCode");
    }

    @Test
    void ac_err_07_name_the_missing_id_and_run_both_rewrites() {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:held55expr")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .addAnnotatedClass(FieldIdRow.class).addAnnotatedClass(FieldIdParent.class)
                .addAnnotatedClass(Customer.class);
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                sql(s, "insert into mq_given55_field(id,firstCode,lastCode) values(8,123456,777888)");
                sql(s, "insert into mq_value55_fieldid(id) values(7)");
                var value = new Customer();
                value.firstCode = 123456L;
                for (var form : List.of(Form.BULK, Form.HIT)) {
                    assertThatThrownBy(() -> write(s, FieldIdRow.class, "box.part.target", Customer.class, form, value))
                            .hasMessageContainingAll(form == Form.BULK ? "MQ1004" : "MQ1804",
                                    "FieldIdRow.box.part.target, the given Customer holds no value for id",
                                    "pass an instance loaded by find or set id on the instance you pass")
                            .hasMessageNotContaining("123456");
                    assertThat(one(s, "select fa from mq_value55_fieldid")).isEqualTo("null");
                    var complete = new Customer();
                    complete.id = 8L;
                    for (var rewrite : List.of(s.find(Customer.class, 8L), complete)) {
                        write(s, FieldIdRow.class, "box.part.target", Customer.class, form, rewrite);
                        assertThat(one(s, "select fa from mq_value55_fieldid")).isEqualTo("8");
                        sql(s, "update mq_value55_fieldid set fa=null");
                    }
                }
            });
        }
    }

    private static void check(List<Result> results) {
        assertThat(results).hasSize(4368).doesNotHaveDuplicates();
        for (var r : results) {
            if (List.of("PERSIST", "PLAIN_PERSIST", "THROUGH", "DIRTY").contains(r.form)) {
                continue;
            }
            assertThat(r.outcome).as(r.toString()).isNotEqualTo("wrong");
            boolean bulk = r.form.equals("BULK");
            boolean conflict = r.form.equals("HIT") || r.form.equals("MISS");
            boolean direct = r.container.equals("ROOT") || r.container.equals("DIRECT");
            boolean pair = r.mapping.endsWith("PairRow");
            boolean id = r.mapping.endsWith("IdRow");
            boolean part = r.mapping.endsWith("PartRow");
            boolean missing = r.state.equals("NO_ID") || r.state.equals(id ? "CODES_ONLY" : "ID_ONLY")
                    || !id && r.state.equals("DETACHED_PROXY")
                    || r.mapping.equals("FieldPairRow") && List.of("PROXY", "INITIALIZED").contains(r.state);
            if (r.form.equals("BULK") && r.container.equals("ROOT")) {
                assertThat(r.outcome).as(r.toString()).isEqualTo("MQ1001");
            } else if (missing || direct && r.form.equals("SELECT")) {
                assertThat(r.outcome).as(r.toString()).isEqualTo(bulk ? "MQ1004" : conflict ? "MQ1804" : "MQ1801");
            } else if (!r.container.equals("ROOT") && !r.form.equals("SELECT")
                    && !(r.container.equals("OWN_ID") && r.state.equals("NIL"))
                    && !(r.container.equals("TARGET_ID") && r.form.equals("BULK")
                    && r.mapping.startsWith("Field") && (part || r.mapping.endsWith("CodeRow"))
                    && List.of("PROXY", "INITIALIZED").contains(r.state))) {
                assertThat(r.outcome).as(r.toString()).isEqualTo("right");
                assertThat(r.stored).as(r.toString()).isEqualTo(r.expected);
            }
        }
        counts(form(results, "PERSIST"), 322, 12, 0, 146);
        counts(form(results, "PLAIN_PERSIST"), 306, 20, 0, 154);
        counts(form(results, "THROUGH"), 206, 12, 80, 102);
        counts(form(results, "DIRTY"), 262, 20, 0, 118);
    }

    @Entity(name = "Held55R2JBase")
    @Inheritance(strategy = InheritanceType.JOINED)
    @Table(name = "mq_held55r2_jbase")
    static class JoinedBase {
        @Id Long id;
        Long code;
    }

    @Entity(name = "Held55R2JSub")
    @Table(name = "mq_held55r2_jsub")
    static class JoinedSub extends JoinedBase {
        Long extra;
    }

    @Entity(name = "Held55R2SBase")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    @DiscriminatorColumn(name = "dtype")
    @DiscriminatorValue("BASE")
    @Table(name = "mq_held55r2_sbase")
    static class SingleBase {
        @Id Long id;
        Long code;
    }

    @Entity(name = "Held55R2SSub")
    @DiscriminatorValue("SUB")
    static class SingleSub extends SingleBase {
        Long extra;
    }

    @Entity(name = "Held55R2TBase")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    @Table(name = "mq_held55r2_tbase")
    static class TpcBase {
        @Id Long id;
        Long code;
    }

    @Entity(name = "Held55R2TSub")
    @Table(name = "mq_held55r2_tsub")
    static class TpcSub extends TpcBase {
        Long extra;
    }

    @Entity(name = "Held55R2Derived")
    @Table(name = "mq_held55r2_d2")
    static class DerivedOne implements Serializable {
        @Id @OneToOne(fetch = FetchType.LAZY) @JoinColumn(name = "c_id")
        Customer customer;
        Long label;
    }

    @Embeddable
    static class MapsIdKey implements Serializable {
        Long p;
        Long seq;

        @Override public int hashCode() { return Objects.hash(p, seq); }
        @Override public boolean equals(Object o) {
            return o instanceof MapsIdKey k && Objects.equals(p, k.p) && Objects.equals(seq, k.seq);
        }
    }

    @Entity(name = "Held55R2MapsId")
    @Table(name = "mq_held55r2_d5")
    static class MapsIdTarget implements Serializable {
        @EmbeddedId MapsIdKey id;
        @MapsId("p") @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "c_id")
        Customer owner;
    }

    @Embeddable
    static class AnyRefBox {
        Long az;
        @Any @AnyKeyJavaClass(Long.class)
        @JoinColumn(name = "any_id") @Column(name = "any_kind")
        @AnyDiscriminatorValue(discriminator = "J", entity = JoinedBase.class)
        @AnyDiscriminatorValue(discriminator = "JS", entity = JoinedSub.class)
        @AnyDiscriminatorValue(discriminator = "S", entity = SingleBase.class)
        @AnyDiscriminatorValue(discriminator = "SS", entity = SingleSub.class)
        @AnyDiscriminatorValue(discriminator = "T", entity = TpcBase.class)
        @AnyDiscriminatorValue(discriminator = "TS", entity = TpcSub.class)
        @AnyDiscriminatorValue(discriminator = "C", entity = Customer.class)
        Object ref;
    }

    @Embeddable
    static class ToOneBox {
        Long z;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "bi")
        Customer byId;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "bc", referencedColumnName = "firstCode")
        Customer byCode;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "bj")
        JoinedBase joined;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "bs")
        SingleBase single;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "bt")
        TpcBase tpc;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "bd5p", referencedColumnName = "c_id")
        @JoinColumn(name = "bd5s", referencedColumnName = "seq")
        MapsIdTarget mapsId;
    }

    @Entity(name = "Held55R2Row")
    @Table(name = "mq_held55r2_row")
    static class R2Row {
        @Id Long id;
        @Embedded ToOneBox box;
        @Embedded AnyRefBox anyBox;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "d2_id")
        DerivedOne derived;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "d5p", referencedColumnName = "c_id")
        @JoinColumn(name = "d5s", referencedColumnName = "seq")
        MapsIdTarget mapsId;
    }

    static class UnmappedCustomer extends Customer {}

    private static SessionFactory r2Factory(String db, List<String> sqlLog) {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:" + db)
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .addAnnotatedClass(Customer.class).addAnnotatedClass(JoinedBase.class)
                .addAnnotatedClass(JoinedSub.class).addAnnotatedClass(SingleBase.class)
                .addAnnotatedClass(SingleSub.class).addAnnotatedClass(TpcBase.class)
                .addAnnotatedClass(TpcSub.class).addAnnotatedClass(DerivedOne.class)
                .addAnnotatedClass(MapsIdTarget.class).addAnnotatedClass(R2Row.class);
        cfg.setStatementInspector(query -> {
            sqlLog.add(query);
            return query;
        });
        return cfg.buildSessionFactory();
    }

    private static void seedR2(Session s) {
        sql(s, "set referential_integrity false");
        sql(s, "insert into mq_given55_field(id,firstCode,lastCode) values(8,80,1),(9,90,3)");
        sql(s, "insert into mq_held55r2_jbase(id,code) values(11,110)");
        sql(s, "insert into mq_held55r2_jsub(id,extra) values(11,1)");
        sql(s, "insert into mq_held55r2_sbase(id,dtype,code,extra) values(12,'SUB',120,2)");
        sql(s, "insert into mq_held55r2_tsub(id,code,extra) values(13,130,3)");
        sql(s, "insert into mq_held55r2_d2(c_id,label) values(8,1)");
        sql(s, "insert into mq_held55r2_d5(c_id,seq) values(8,5)");
        sql(s, "insert into mq_held55r2_row(id,bi,bc) values(6,9,90),(7,8,80)");
    }

    private static long selectCount(List<String> sqlLog) {
        return sqlLog.stream().filter(q -> q.trim().toLowerCase(Locale.ROOT).startsWith("select")).count();
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void ac_wrt_66_bulk_set_on_single_derived_id_checks_and_binds_proxy_directly() {
        var sqlLog = new ArrayList<String>();
        try (var sf = r2Factory("held55r2derived", sqlLog)) {
            sf.inTransaction(HeldValueTest::seedR2);
            var root = TableField.root(R2Row.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var derived = ColumnField.of(Long.class, root, "derived", DerivedOne.class);
            sf.inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, R2Row.class, ModelQueryConfig.defaults());
                var key = new DerivedOne();
                key.customer = s.getReference(Customer.class, 8L);
                var proxy = s.getReference(DerivedOne.class, key);
                sqlLog.clear();
                executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(derived, proxy).whereKey(7L).build());
                assertThat(selectCount(sqlLog)).isZero();
                assertThat(Hibernate.isInitialized(proxy)).isFalse();
                assertThat(one(s, "select d2_id from mq_held55r2_row where id=7")).isEqualTo("8");
                var transientOk = new DerivedOne();
                transientOk.customer = new Customer();
                transientOk.customer.id = 8L;
                sql(s, "update mq_held55r2_row set d2_id=null where id=7");
                executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(derived, transientOk).whereKey(7L).build());
                assertThat(one(s, "select d2_id from mq_held55r2_row where id=7")).isEqualTo("8");
                var noId = new DerivedOne();
                noId.customer = new Customer();
                sqlLog.clear();
                assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(derived, noId).whereKey(7L).build()))
                        .hasMessageContainingAll("MQ1004", "R2Row.derived", "DerivedOne", "customer.id");
                assertThat(sqlLog).isEmpty();
                // An unchecked cast can put an entity in a column of the id's type, which nothing reads for a key.
                var incomplete = new MapsIdTarget();
                incomplete.id = new MapsIdKey();
                incomplete.id.seq = 5L;
                ColumnField<Long, R2Row, Object> byKey = (ColumnField) ColumnField.of(Long.class, root, "mapsId",
                        MapsIdKey.class);
                assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(byKey, incomplete).whereKey(7L).build())).isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("wrong type");
                assertThat(sqlLog).isEmpty();
            });
        }
    }

    @Test
    void ac_wrt_66_primary_key_and_any_proxies_stay_unloaded_across_inheritance_strategies() {
        var sqlLog = new ArrayList<String>();
        try (var sf = r2Factory("held55r2inh", sqlLog)) {
            sf.inTransaction(HeldValueTest::seedR2);
            var root = TableField.root(R2Row.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var boxJoined = ColumnField.of(Long.class, root, "box.joined", JoinedBase.class);
            var boxSingle = ColumnField.of(Long.class, root, "box.single", SingleBase.class);
            var boxTpc = ColumnField.of(Long.class, root, "box.tpc", TpcBase.class);
            var anyBox = ColumnField.of(Long.class, root, "anyBox", AnyRefBox.class);
            for (boolean detach : List.of(false, true)) {
                sf.inTransaction(s -> {
                    var jRef = s.getReference(JoinedBase.class, 11L);
                    var sRef = s.getReference(SingleBase.class, 12L);
                    var tRef = s.getReference(TpcBase.class, 13L);
                    if (detach) {
                        s.clear();
                    }
                    var executor = ModelQueryExecutor.create(s, R2Row.class, ModelQueryConfig.defaults());
                    var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
                    sqlLog.clear();
                    executor.update(update.set(boxJoined, jRef).set(boxSingle, sRef).set(boxTpc, tRef)
                            .whereKey(7L).build());
                    assertThat(selectCount(sqlLog)).isZero();
                    assertThat(Hibernate.isInitialized(jRef)).isFalse();
                    assertThat(Hibernate.isInitialized(sRef)).isFalse();
                    assertThat(Hibernate.isInitialized(tRef)).isFalse();
                    assertThat(one(s, "select bj,bs,bt from mq_held55r2_row where id=7")).isEqualTo("11,12,13");
                    for (var entry : List.of(
                            List.of(jRef, "11,J"), List.of(sRef, "12,S"), List.of(tRef, "13,T"))) {
                        var holder = new AnyRefBox();
                        holder.az = 1L;
                        holder.ref = entry.get(0);
                        sqlLog.clear();
                        executor.update(update.set(anyBox, holder).whereKey(7L).build());
                        assertThat(selectCount(sqlLog)).isZero();
                        assertThat(Hibernate.isInitialized(entry.get(0))).isFalse();
                        assertThat(one(s, "select any_id,any_kind from mq_held55r2_row where id=7"))
                                .isEqualTo(entry.get(1));
                    }
                });
            }
        }
    }

    @Test
    void ac_wrt_66_unmapped_subclasses_resolve_to_nearest_mapped_entity() {
        var sqlLog = new ArrayList<String>();
        try (var sf = r2Factory("held55r2sub", sqlLog)) {
            sf.inTransaction(HeldValueTest::seedR2);
            var root = TableField.root(R2Row.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var boxCode = ColumnField.of(Long.class, root, "box.byCode", Customer.class);
            var boxId = ColumnField.of(Long.class, root, "box.byId", Customer.class);
            var keys = InsertColumns.<Long, R2Row>of(root).addKey(id, n -> n);
            var anon = new Customer() {};
            anon.id = 8L;
            anon.firstCode = 80L;
            var named = new UnmappedCustomer();
            named.id = 9L;
            named.firstCode = 90L;
            var incompleteAnon = new Customer() {};
            incompleteAnon.id = 8L;
            var incompleteNamed = new UnmappedCustomer();
            incompleteNamed.id = 9L;
            sf.inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, R2Row.class, ModelQueryConfig.defaults());
                var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
                executor.update(update.set(boxCode, anon).set(boxId, anon).whereKey(7L).build());
                assertThat(one(s, "select bi,bc from mq_held55r2_row where id=7")).isEqualTo("8,80");
                executor.update(update.set(boxCode, named).set(boxId, named).whereKey(7L).build());
                assertThat(one(s, "select bi,bc from mq_held55r2_row where id=7")).isEqualTo("9,90");
                executor.insert(ValuesInsert.builder(keys.add(boxCode, n -> anon), Long.class, List.of(10L)).build());
                assertThat(one(s, "select bc from mq_held55r2_row where id=10")).isEqualTo("80");
                executor.insert(ValuesInsert.builder(keys, Long.class, List.of(11L)).set(boxCode, named).build());
                assertThat(one(s, "select bc from mq_held55r2_row where id=11")).isEqualTo("90");
                executor.insert(ValuesInsert.builder(keys, Long.class, List.of(7L)).onConflict(id)
                        .doUpdate(u -> u.set(boxCode, anon)).build());
                assertThat(one(s, "select bc from mq_held55r2_row where id=7")).isEqualTo("80");
                assertThatThrownBy(() -> executor.update(update.set(boxCode, incompleteAnon).whereKey(7L).build()))
                        .hasMessageContainingAll("MQ1004", "Customer", "firstCode");
                assertThatThrownBy(() -> executor.update(update.set(boxCode, incompleteNamed).whereKey(7L).build()))
                        .hasMessageContainingAll("MQ1004", "Customer", "firstCode");
                assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(12L))
                        .set(boxCode, incompleteAnon).build()))
                        .hasMessageContainingAll("MQ1801", "Customer", "firstCode");
                assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(7L))
                        .onConflict(id).doUpdate(u -> u.set(boxCode, incompleteNamed)).build()))
                        .hasMessageContainingAll("MQ1804", "Customer", "firstCode");
            });
        }
    }

    @Test
    void ac_err_07_embedded_id_missing_parts_name_full_path() {
        var sqlLog = new ArrayList<String>();
        try (var sf = r2Factory("held55r2path", sqlLog)) {
            sf.inTransaction(HeldValueTest::seedR2);
            var root = TableField.root(R2Row.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var boxMapsId = ColumnField.of(Long.class, root, "box.mapsId", MapsIdTarget.class);
            var keys = InsertColumns.<Long, R2Row>of(root).addKey(id, n -> n);
            var missingP = new MapsIdTarget();
            missingP.id = new MapsIdKey();
            missingP.id.seq = 5L;
            var missingId = new MapsIdTarget();
            sf.inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, R2Row.class, ModelQueryConfig.defaults());
                assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(boxMapsId, missingP).whereKey(7L).build()))
                        .hasMessageContainingAll("MQ1004", "holds no value for id.p", "set id.p on the instance");
                assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(10L))
                        .set(boxMapsId, missingId).build()))
                        .hasMessageContainingAll("MQ1801", "holds no value for id.p, id.seq");
            });
        }
    }

    private static List<Result> form(List<Result> results, String form) {
        return results.stream().filter(r -> r.form.equals(form)).toList();
    }

    private static void counts(List<Result> results, int right, int wrong, int refused, int raw) {
        assertThat(results.stream().filter(r -> r.outcome.equals("right")).count()).isEqualTo(right);
        assertThat(results.stream().filter(r -> r.outcome.equals("wrong")).count()).isEqualTo(wrong);
        assertThat(results.stream().filter(r -> r.outcome.startsWith("MQ")).count()).isEqualTo(refused);
        assertThat(results).hasSize(right + wrong + refused + raw);
    }
}
