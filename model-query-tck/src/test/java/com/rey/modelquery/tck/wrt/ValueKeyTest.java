package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.wrt.ForeignKeyWriteTest.Party;
import com.rey.modelquery.tck.wrt.ForeignKeyWriteTest.Ticket;
import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.Table;
import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.Hibernate;
import org.hibernate.PropertyAccessException;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

class ValueKeyTest {

    @Entity
    @Table(name = "mq_vk_field")
    static class Customer {
        @Id Long id;
        Long firstCode;
        Long lastCode;
    }

    @MappedSuperclass
    static class Codes {
        private Long id;
        private Long firstCode;
        private Long lastCode;

        @Id
        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public Long getFirstCode() { return firstCode; }
        public void setFirstCode(Long firstCode) { this.firstCode = firstCode; }
        public Long getLastCode() { return lastCode; }
        public void setLastCode(Long lastCode) { this.lastCode = lastCode; }
    }

    @Entity
    @Table(name = "mq_vk_property")
    static class Buyer extends Codes {}

    @Entity
    @Table(name = "mq_vk_mixed")
    static class Agent extends Codes {
        @Access(AccessType.FIELD) Long number;
    }

    @Embeddable
    @Access(AccessType.FIELD)
    static class Detail {
        Long number;
    }

    @Entity
    @Table(name = "mq_vk_detail")
    static class Contact extends Codes {
        private Detail detail;

        @Embedded
        public Detail getDetail() { return detail; }
        public void setDetail(Detail detail) { this.detail = detail; }
    }

    @MappedSuperclass
    static class Member extends Codes {
        @Access(AccessType.FIELD) Long number;
    }

    @Entity
    @Table(name = "mq_vk_inherited")
    static class Owner extends Member {}

    @Entity
    @Table(name = "mq_vk_orders")
    static class OrderRow {
        @Id Long id;
        @Embedded Spot spot;
    }

    @Embeddable
    static class Spot {
        @ManyToOne
        @JoinColumn(name = "fa", referencedColumnName = "firstCode")
        @JoinColumn(name = "fb", referencedColumnName = "lastCode")
        Customer customer;

        @ManyToOne
        @JoinColumn(name = "pa", referencedColumnName = "firstCode")
        @JoinColumn(name = "pb", referencedColumnName = "lastCode")
        Buyer buyer;

        @ManyToOne
        @JoinColumn(name = "ma", referencedColumnName = "firstCode")
        @JoinColumn(name = "mb", referencedColumnName = "lastCode")
        Agent agent;

        @ManyToOne
        @JoinColumn(name = "da", referencedColumnName = "firstCode")
        @JoinColumn(name = "db", referencedColumnName = "lastCode")
        Contact contact;

        @ManyToOne
        @JoinColumn(name = "ia", referencedColumnName = "firstCode")
        @JoinColumn(name = "ib", referencedColumnName = "lastCode")
        Owner owner;
    }

    @Embeddable
    static class GenericSpot<T extends Codes> {
        @ManyToOne
        @JoinColumn(name = "ga", referencedColumnName = "firstCode")
        @JoinColumn(name = "gb", referencedColumnName = "lastCode")
        T target;
    }

    @Embeddable
    static class UnboundSpot<T> {
        @ManyToOne
        @JoinColumn(name = "ua", referencedColumnName = "firstCode")
        @JoinColumn(name = "ub", referencedColumnName = "lastCode")
        T target;
    }

    @Table(name = "mq_vk_generic_alt")
    static class GenericOrder {
        @Id Long id;
        @Embedded GenericSpot<Buyer> spot;
        @Embedded UnboundSpot<Buyer> unbound;
    }

    private static final TableField<OrderRow, OrderRow> ROOT = TableField.root(OrderRow.class);
    private static final ColumnField<OrderRow, OrderRow, Long> ID =
            ColumnField.of(OrderRow.class, ROOT, "id", Long.class);
    private static final ColumnField<OrderRow, OrderRow, Customer> CUSTOMER =
            ColumnField.of(OrderRow.class, ROOT, "spot.customer", Customer.class);
    private static final Customer VALUE = new Customer();
    private static final ModelUpdate<OrderRow, OrderRow> UPDATE =
            ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
            .set(CUSTOMER, VALUE).whereKey(7L).build();
    private final List<String> sql = new ArrayList<>();

    @Test
    void ac_wrt_64_a_single_alternate_column_is_still_read_by_the_provider() {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:valuekeyone")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .addAnnotatedClass(Party.class).addAnnotatedClass(Ticket.class)
                .addAnnotatedClass(ForeignKeyWriteTest.SoftTarget.class)
                .addAnnotatedClass(ForeignKeyWriteTest.FilteredTarget.class)
                .setStatementInspector(q -> {
                    sql.add(q);
                    return q;
                });
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                s.createNativeMutationQuery("insert into mq_fk_party(id,code) values (8,1),(9,3)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_fk_ticket(id,agent_code,version) values(7,3,0)")
                        .executeUpdate();
            });
            var root = TableField.root(Ticket.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var agent = ColumnField.of(Long.class, root, "spot.agent", Party.class);
            for (var state : List.of("managed", "proxy", "initialized", "detached", "transient", "idOnly")) {
                try (var s = sf.openSession()) {
                    var tx = s.beginTransaction();
                    Party value = switch (state) {
                        case "proxy", "initialized" -> s.getReference(Party.class, 8L);
                        case "transient" -> new Party(8L, 1L);
                        case "idOnly" -> new Party(8L, null);
                        default -> s.find(Party.class, 8L);
                    };
                    if (state.equals("initialized")) {
                        Hibernate.initialize(value);
                    } else if (state.equals("detached")) {
                        s.detach(value);
                    }
                    assertThat(Hibernate.isInitialized(value)).isEqualTo(!state.equals("proxy"));
                    var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                            .set(agent, value).whereKey(7L).build();
                    sql.clear();
                    var executor = ModelQueryExecutor.create(s, Ticket.class, ModelQueryConfig.defaults());
                    if (state.equals("idOnly")) {
                        assertThatThrownBy(() -> executor.update(update))
                                .hasMessageContainingAll("MQ1004", "spot.agent", "code", "find", "set code");
                        assertThat(sql).isEmpty();
                        value.code = 1L;
                    }
                    executor.update(update);
                    assertThat(sql).as(state).anyMatch(q -> q.contains("agent_code="));
                    assertThat(s.createNativeQuery("select agent_code from mq_fk_ticket where id=7", Long.class)
                            .getSingleResult()).as(state).isEqualTo(1L);
                    tx.rollback();
                }
            }
        }
    }

    @Test
    void ac_wrt_64_non_identifier_keys_read_every_property_before_writing() {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:valuekeys")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").setStatementInspector(q -> {
                    sql.add(q);
                    return q;
                });
        for (var type : List.of(Customer.class, Buyer.class, Agent.class, Contact.class, Owner.class, OrderRow.class)) {
            cfg.addAnnotatedClass(type);
        }
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                for (var table : List.of("field", "property", "mixed", "detail", "inherited")) {
                    s.createNativeMutationQuery("insert into mq_vk_" + table + " (id,firstCode,lastCode)"
                            + " values (8,1,2),(9,3,4)").executeUpdate();
                }
                s.createNativeMutationQuery("insert into mq_vk_orders (id,fa,fb,pa,pb,ma,mb,da,db,ia,ib)"
                        + " values (7,3,4,3,4,3,4,3,4,3,4)").executeUpdate();
            });
            for (var state : List.of("managed", "proxy", "initialized", "detached")) {
                check(sf, Customer.class, "customer", "f", state);
                check(sf, Buyer.class, "buyer", "p", state);
                check(sf, Agent.class, "agent", "m", state);
                check(sf, Contact.class, "contact", "d", state);
                check(sf, Owner.class, "owner", "i", state);
            }
            check(sf, Customer.class, "customer", "f", "transient");
            check(sf, Customer.class, "customer", "f", "idOnly");
            check(sf, Buyer.class, "buyer", "p", "missing");
            batch(sf);
            contexts(sf);
            rewrites(sf);
        }
    }

    @Embeddable
    static class Reference {
        Long x;
        Long y;
    }

    @Table(name = "mq_vk_reference")
    static class Supplier {
        @Id Long id;
        @Embedded Reference reference;
    }

    @Embeddable
    static class First { Long x; }

    @Embeddable
    static class Second { Long y; }

    @Embeddable
    static class ReadBoth {
        @Column(name = "x", insertable = false, updatable = false) Long a;
        @Column(name = "y", insertable = false, updatable = false) Long b;
    }

    @Embeddable
    static class ReadOne {
        @Column(name = "x", insertable = false, updatable = false) Long a;
        Long extra;
    }

    @Table(name = "mq_vk_outside")
    static class Outside {
        @Id Long id;
        @Embedded First first;
        Long y;
    }

    @Table(name = "mq_vk_split")
    static class Split {
        @Id Long id;
        @Embedded First first;
        @Embedded Second second;
    }

    @Table(name = "mq_vk_whole")
    static class Whole {
        @Id Long id;
        @Embedded Reference reference;
        Long z;
    }

    @Table(name = "mq_vk_view")
    static class View {
        @Id Long id;
        Long x;
        Long y;
        @Embedded ReadBoth zview;
    }

    @Table(name = "mq_vk_partial")
    static class Partial {
        @Id Long id;
        Long x;
        Long y;
        @Embedded ReadOne zview;
    }

    @Table(name = "mq_vk_early")
    static class Early {
        @Id Long id;
        Long x;
        Long y;
        @Embedded ReadBoth aview;
    }

    @Table(name = "mq_vk_region")
    static class Branch {
        @Id Long id;
        @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "region") Customer region;
        Long num;
    }

    @Embeddable
    static class Location {
        @ManyToOne @JoinColumn(name = "ma", referencedColumnName = "x")
        @JoinColumn(name = "mb", referencedColumnName = "y") Outside outside;
        @ManyToOne @JoinColumn(name = "ta", referencedColumnName = "x")
        @JoinColumn(name = "tb", referencedColumnName = "y") Split split;
        @ManyToOne @JoinColumn(name = "wa", referencedColumnName = "x")
        @JoinColumn(name = "wb", referencedColumnName = "y")
        @JoinColumn(name = "wc", referencedColumnName = "z") Whole whole;
        @ManyToOne @JoinColumn(name = "va", referencedColumnName = "x")
        @JoinColumn(name = "vb", referencedColumnName = "y") View view;
        @ManyToOne @JoinColumn(name = "pa", referencedColumnName = "x")
        @JoinColumn(name = "pb", referencedColumnName = "y") Partial partial;
        @ManyToOne @JoinColumn(name = "ea", referencedColumnName = "x")
        @JoinColumn(name = "eb", referencedColumnName = "y") Early early;
        @ManyToOne @JoinColumn(name = "sa", referencedColumnName = "x")
        @JoinColumn(name = "sb", referencedColumnName = "y") Supplier supplier;
        @ManyToOne @JoinColumn(name = "ca", referencedColumnName = "id")
        @JoinColumn(name = "cb", referencedColumnName = "lastCode") Customer customer;
        @ManyToOne @JoinColumn(name = "ba", referencedColumnName = "region")
        @JoinColumn(name = "bb", referencedColumnName = "num") Branch branch;
    }

    @Table(name = "mq_vk_delivery")
    static class Delivery {
        @Id Long id;
        @Embedded Location location;
        @ManyToOne @JoinColumn(name = "ra", referencedColumnName = "firstCode")
        @JoinColumn(name = "rb", referencedColumnName = "lastCode") Customer customer;
    }

    @Test
    void ac_wrt_64_only_one_resolved_target_embeddable_blocks_a_non_null_alternate_key() {
        String xml = """
                <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                """;
        for (var type : List.of(Supplier.class, Branch.class, Delivery.class, Outside.class, Split.class,
                Whole.class, View.class, Partial.class, Early.class)) {
            xml += "<entity class=\"" + type.getName() + "\" access=\"FIELD\"/>";
        }
        xml += "</entity-mappings>";
        var cfg = new Configuration().addInputStream(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:valuekeyparts")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").addAnnotatedClass(Customer.class)
                .setStatementInspector(q -> {
                    sql.add(q);
                    return q;
                });
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                s.createNativeMutationQuery("insert into mq_vk_field(id,firstCode,lastCode) values (8,1,2)")
                        .executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_outside(id,x,y) values (8,1,2)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_split(id,x,y) values (8,1,2)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_whole(id,x,y,z) values (8,1,2,5)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_view(id,x,y) values (8,1,2)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_partial(id,x,y) values (8,1,2)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_early(id,x,y) values (8,1,2)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_reference(id,x,y) values (8,1,2)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_region(id,region,num) values (9,8,3)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_delivery(id) values (7)").executeUpdate();
            });
            var root = TableField.root(Delivery.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var customer = ColumnField.of(Long.class, root, "location.customer", Customer.class);
            var branch = ColumnField.of(Long.class, root, "location.branch", Branch.class);
            var supplier = ColumnField.of(Long.class, root, "location.supplier", Supplier.class);
            var direct = ColumnField.of(Long.class, root, "customer", Customer.class);
            var keys = InsertColumns.<Long, Delivery>of(root).addKey(id, n -> n);
            sf.inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, Delivery.class, ModelQueryConfig.defaults());
                var buyer = s.find(Customer.class, 8L);
                var office = s.find(Branch.class, 9L);
                sql.clear();
                assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(direct, buyer).all().build())).hasMessageContainingAll("MQ1001", "native update");
                assertThat(sql).isEmpty();
                assertThat(executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(customer, buyer).set(branch, office).all().build())).isOne();
                assertThat(s.createNativeQuery("select ca,cb,ba,bb from mq_vk_delivery", Object[].class)
                        .getSingleResult()).containsExactly(8L, 2L, 8L, 3L);
            });
            for (boolean proxy : List.of(false, true)) {
                sf.inTransaction(s -> {
                    var executor = ModelQueryExecutor.create(s, Delivery.class, ModelQueryConfig.defaults());
                    var value = proxy ? s.getReference(Supplier.class, 8L) : s.find(Supplier.class, 8L);
                    sql.clear();
                    assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                            .set(supplier, value).all().build()))
                            .hasMessageContainingAll("MQ1004", "embeddable", "native update")
                            .hasMessageNotContaining("find");
                    assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys.add(supplier, n -> value),
                            Long.class, List.of(8L)).build()))
                            .hasMessageContainingAll("MQ1801", "embeddable", "native insert")
                            .hasMessageNotContaining("find");
                    assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(7L))
                            .onConflict(id).doUpdate(u -> u.set(supplier, value)).build()))
                            .hasMessageContainingAll("MQ1804", "embeddable", "native update")
                            .hasMessageNotContaining("find");
                    assertThat(sql).isEmpty();
                });
            }
            sf.inTransaction(s -> {
                alternate(s, "outside", Outside.class, "ma,mb", false);
                alternate(s, "split", Split.class, "ta,tb", false);
                alternate(s, "whole", Whole.class, "wa,wb,wc", false);
                alternate(s, "view", View.class, "va,vb", false);
                alternate(s, "partial", Partial.class, "pa,pb", false);
                alternate(s, "early", Early.class, "ea,eb", true);
                alternate(s, "supplier", Supplier.class, "sa,sb", true);
            });
        }
    }

    private <T> void alternate(Session s, String path, Class<T> type, String names, boolean oneEmbedded) {
        var root = TableField.root(Delivery.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, "location." + path, type);
        var executor = ModelQueryExecutor.create(s, Delivery.class, ModelQueryConfig.defaults());
        var keys = InsertColumns.<Long, Delivery>of(root).addKey(id, n -> n);
        var rows = ValuesInsert.builder(keys, Long.class, List.of(7L));
        if (oneEmbedded) {
            var value = s.find(type, 8L);
            sql.clear();
            var batch = keys.add(column, n -> n == 7L ? null : value);
            assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(batch, Long.class, List.of(7L, 8L)).build()))
                    .hasMessageContainingAll("MQ1801", "embeddable", "native insert");
            assertThat(sql).isEmpty();
        }
        var forms = oneEmbedded ? List.of("clear", "rowNull", "hitNull")
                : List.of("clear", "rowNull", "hitNull", "bulk", "row", "constant", "hit", "miss");
        var expected = names.split(",").length == 2 ? new Long[]{1L, 2L} : new Long[]{1L, 2L, 5L};
        for (String form : forms) {
            s.createNativeMutationQuery("delete from mq_vk_delivery").executeUpdate();
            if (form.equals("clear") || form.equals("hitNull")) {
                String values = expected.length == 2 ? "1,2" : "1,2,5";
                s.createNativeMutationQuery("insert into mq_vk_delivery(id," + names + ") values (7," + values + ")")
                        .executeUpdate();
            } else if (form.equals("bulk") || form.equals("hit")) {
                s.createNativeMutationQuery("insert into mq_vk_delivery(id) values (7)").executeUpdate();
            }
            var value = s.find(type, 8L);
            sql.clear();
            switch (form) {
                case "bulk" -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(column, value).all().build());
                case "clear" -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .setNull(column).all().build());
                case "row", "rowNull" -> executor.insert(ValuesInsert.builder(
                        keys.add(column, n -> form.equals("row") ? value : null), Long.class, List.of(7L)).build());
                case "constant" -> executor.insert(rows.set(column, value).build());
                case "hit", "miss" -> executor.insert(rows.onConflict(id).doUpdate(u -> u.set(column, value)).build());
                case "hitNull" -> executor.insert(rows.onConflict(id).doUpdate(u -> u.setNull(column)).build());
                default -> throw new AssertionError(form);
            }
            assertThat(sql).as(path + " " + form).singleElement().satisfies(statement -> {
                for (String name : names.split(",")) {
                    assertThat(statement).contains(statement.startsWith("insert") ? "," + name : name + "=");
                }
            });
            boolean empty = List.of("clear", "rowNull", "hitNull", "miss").contains(form);
            assertThat(s.createNativeQuery("select " + names + " from mq_vk_delivery", Object[].class)
                    .getSingleResult()).as(path + " " + form)
                    .containsExactly(empty ? new Object[expected.length] : expected);
        }
    }

    @Test
    void ac_wrt_64_generic_targets_check_the_instance_before_asking_the_persistence_context() {
        String xml = """
                <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                    <entity class="%s" access="FIELD"/>
                </entity-mappings>
                """.formatted(GenericOrder.class.getName());
        var cfg = new Configuration().addInputStream(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:valuekeygeneric")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .addAnnotatedClass(Buyer.class).addAnnotatedClass(Agent.class)
                .setStatementInspector(q -> {
                    sql.add(q);
                    return q;
                });
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                s.createNativeMutationQuery("insert into mq_vk_property(id,firstCode,lastCode) values (8,1,2),(9,3,4)")
                        .executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_generic_alt(id,ga,gb) values (7,3,4)").executeUpdate();
            });
            var root = TableField.root(GenericOrder.class);
            var id = ColumnField.of(GenericOrder.class, root, "id", Long.class);
            var target = ColumnField.of(GenericOrder.class, root, "spot.target", Buyer.class);
            sf.inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, GenericOrder.class, ModelQueryConfig.defaults());
                var untyped = ColumnField.of(GenericOrder.class, root, "unbound.target", Object.class);
                var byId = ColumnField.of(GenericOrder.class, root, "unbound.target", Long.class);
                var keys = InsertColumns.<GenericOrder, GenericOrder>of(root).addKey(id, row -> row.id);
                var order = new GenericOrder();
                order.id = 7L;
                var rows = List.of(order);
                sql.clear();
                assertThatThrownBy(() -> executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(untyped, 8L).whereKey(7L).build())).isInstanceOf(ModelQueryDefinitionException.class)
                        .hasMessageContainingAll("MQ1004", "unbound.target", "not an entity");
                assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys.add(byId, r -> 8L),
                        Long.class, rows).build())).isInstanceOf(ModelQueryDefinitionException.class)
                        .hasMessageContainingAll("MQ1801", "unbound.target", "not an entity");
                assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys, Long.class, rows)
                        .onConflict(id).doUpdate(u -> u.set(byId, 8L)).build()))
                        .isInstanceOf(ModelQueryDefinitionException.class)
                        .hasMessageContainingAll("MQ1804", "unbound.target", "not an entity");
                assertThat(sql).isEmpty();
                var detached = s.find(Buyer.class, 8L);
                s.detach(detached);
                sql.clear();
                assertThat(executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(target, detached).whereKey(7L).build())).isOne();
                var proxy = s.getReference(Buyer.class, 8L);
                assertThat(Hibernate.isInitialized(proxy)).isFalse();
                assertThat(executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                        .set(target, proxy).whereKey(7L).build())).isOne();
                assertThat(sql).anyMatch(q -> q.contains("ga=") && q.contains("gb="));
                assertThat(s.createNativeQuery("select ga,gb from mq_vk_generic_alt where id=7", Object[].class)
                        .getSingleResult()).containsExactly(1L, 2L);
            });
        }
    }

    private <E> void check(SessionFactory sf, Class<E> type, String name, String prefix, String state) {
        var column = ColumnField.of(OrderRow.class, ROOT, "spot." + name, type);
        try (var s = sf.openSession()) {
            var tx = s.beginTransaction();
            E value;
            boolean proxy = state.equals("proxy") || state.equals("initialized") || state.equals("missing");
            if (proxy) {
                value = s.getReference(type, state.equals("missing") ? 10L : 8L);
                if (state.equals("initialized")) {
                    Hibernate.initialize(value);
                }
                assertThat(Hibernate.isInitialized(value)).isEqualTo(state.equals("initialized"));
            } else if (state.equals("transient") || state.equals("idOnly")) {
                var customer = new Customer();
                customer.id = 8L;
                if (state.equals("transient")) {
                    customer.firstCode = 1L;
                    customer.lastCode = 2L;
                }
                value = type.cast(customer);
            } else {
                value = s.find(type, 8L);
                if (state.equals("detached")) {
                    s.detach(value);
                }
            }
            var executor = ModelQueryExecutor.create(s, OrderRow.class, ModelQueryConfig.defaults());
            var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
                    .set(column, value).whereKey(7L).build();
            sql.clear();
            boolean allowed = !proxy && !state.equals("idOnly") || proxy && type == Buyer.class;
            if (state.equals("missing")) {
                assertThatThrownBy(() -> executor.update(update)).isInstanceOf(PropertyAccessException.class)
                        .hasMessageContaining("firstCode");
                allowed = false;
            } else if (allowed) {
                assertThat(executor.update(update)).isEqualTo(1);
                assertThat(sql).anyMatch(q -> q.contains(prefix + "a=") && q.contains(prefix + "b="));
            } else {
                assertThatThrownBy(() -> executor.update(update)).isInstanceOf(ModelQueryDefinitionException.class)
                        .hasMessageContainingAll("MQ1004", "find", "firstCode", "lastCode");
                assertThat(sql).isEmpty();
            }
            String read = "select " + prefix + "a," + prefix + "b from mq_vk_orders where id=7";
            assertThat(s.createNativeQuery(read, Object[].class).getSingleResult())
                    .containsExactly(allowed ? 1L : 3L, allowed ? 2L : 4L);
            tx.rollback();
        }
    }

    private void contexts(SessionFactory sf) {
        try (var s = sf.openSession()) {
            var tx = s.beginTransaction();
            VALUE.id = 10L;
            VALUE.firstCode = 5L;
            VALUE.lastCode = 6L;
            s.persist(VALUE);
            s.flush();
            var executor = ModelQueryExecutor.create(s, OrderRow.class, ModelQueryConfig.defaults());
            sql.clear();
            assertThat(executor.update(UPDATE)).isEqualTo(1);
            assertThat(sql).anyMatch(q -> q.contains("fa=") && q.contains("fb="));
            assertThat(s.createNativeQuery("select fa,fb from mq_vk_orders where id=7", Object[].class)
                    .getSingleResult()).containsExactly(5L, 6L);
            tx.rollback();
        }
        sf.inTransaction(s -> {
            var executor = ModelQueryExecutor.create(s, OrderRow.class, ModelQueryConfig.defaults());
            sql.clear();
            VALUE.lastCode = null;
            assertThatThrownBy(() -> executor.update(UPDATE)).hasMessageContainingAll("MQ1004", "lastCode")
                    .hasMessageNotContaining("firstCode");
            assertThat(sql).isEmpty();
        });
    }

    private void rewrites(SessionFactory sf) {
        sf.inTransaction(s -> {
            var executor = ModelQueryExecutor.create(s, OrderRow.class, ModelQueryConfig.defaults());
            var byId = ColumnField.of(OrderRow.class, ROOT, "spot.customer", Long.class);
            var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(byId, 8L).whereKey(7L).build();
            var keys = InsertColumns.<OrderRow, OrderRow>of(ROOT).addKey(ID, row -> row.id);
            var proxy = s.getReference(Customer.class, 8L);
            var values = ValuesInsert.builder(keys, Long.class, List.of(row(7L, proxy)));
            var conflict = values.onConflict(ID).doUpdate(u -> u.set(CUSTOMER, proxy)).build();
            sql.clear();
            assertThatThrownBy(() -> executor.update(update))
                    .hasMessageContainingAll("MQ1004", "parameterized native update");
            assertThatThrownBy(() -> executor.insert(conflict)).hasMessageContainingAll("MQ1804", "find");
            assertThat(sql).isEmpty();
            assertThat(s.createNativeMutationQuery("update mq_vk_orders set fa=:a,fb=:b where id=:id")
                    .setParameter("a", 1L).setParameter("b", 2L).setParameter("id", 7L).executeUpdate()).isOne();
            assertThat(s.createNativeQuery("select fa,fb from mq_vk_orders where id=7", Object[].class)
                    .getSingleResult()).containsExactly(1L, 2L);
            s.clear();
            var managed = s.find(Customer.class, 8L);
            var columns = keys.add(CUSTOMER, r -> r.spot.customer);
            sql.clear();
            executor.insert(ValuesInsert.builder(columns, Long.class, List.of(row(11L, managed))).build());
            assertThat(sql).anySatisfy(q -> assertThat(q).contains("insert", "fa", "fb"));
            assertThat(s.createNativeQuery("select fa,fb from mq_vk_orders where id=11", Object[].class)
                    .getSingleResult()).containsExactly(1L, 2L);
        });
    }

    private void batch(SessionFactory sf) {
        sf.inTransaction(s -> {
            var executor = ModelQueryExecutor.create(s, OrderRow.class, ModelQueryConfig.defaults());
            var columns = InsertColumns.<OrderRow, OrderRow>of(ROOT).add(ID, row -> row.id)
                    .add(CUSTOMER, row -> row.spot.customer);
            var first = row(11L, s.find(Customer.class, 8L));
            var last = row(12L, s.getReference(Customer.class, 9L));
            var insert = ValuesInsert.builder(columns, Long.class, List.of(first, last));
            sql.clear();
            assertThatThrownBy(() -> executor.insert(insert.build())).hasMessageContainingAll("MQ1801", "find");
            assertThat(sql).isEmpty();
            assertThatThrownBy(() -> executor.insert(insert.chunked(ChunkOptions.size(1)).build()))
                    .hasMessageContaining("MQ1801");
            assertThat(sql).isEmpty();
            assertThat(s.createNativeQuery("select id from mq_vk_orders where id>7", Long.class).getResultList())
                    .isEmpty();
        });
    }

    private OrderRow row(Long id, Customer customer) {
        var row = new OrderRow();
        row.id = id;
        row.spot = new Spot();
        row.spot.customer = customer;
        return row;
    }

    @Entity @Table(name = "mq_vk_deep_customer")
    static class DeepCustomer implements Serializable {
        @Id Long id;
    }

    @Embeddable
    static class LineKey implements Serializable {
        @ManyToOne @JoinColumn(name = "ord") DeepCustomer order;
        Long seq;
    }

    @Entity @Table(name = "mq_vk_line")
    static class DeepLine {
        @EmbeddedId LineKey id;
    }

    static class GroupKey implements Serializable {
        LineKey line;
        Long num;
    }

    @Entity @IdClass(GroupKey.class) @Table(name = "mq_vk_group")
    static class DeepGroup {
        @Id @ManyToOne
        @JoinColumn(name = "lo", referencedColumnName = "ord")
        @JoinColumn(name = "ls", referencedColumnName = "seq")
        DeepLine line;
        @Id Long num;
    }

    @Embeddable
    static class GroupSpot {
        @ManyToOne
        @JoinColumn(name = "so", referencedColumnName = "lo")
        @JoinColumn(name = "ss", referencedColumnName = "ls")
        @JoinColumn(name = "sn", referencedColumnName = "num")
        DeepGroup groupRow;
    }

    @Entity @Table(name = "mq_vk_row")
    static class DeepRow {
        @Id Long id;
        @ManyToOne
        @JoinColumn(name = "ko", referencedColumnName = "lo")
        @JoinColumn(name = "ks", referencedColumnName = "ls")
        @JoinColumn(name = "kn", referencedColumnName = "num")
        DeepGroup groupRow;
        @Embedded GroupSpot spot;
    }

    @Test
    void ac_wrt_64_null_clears_an_unsplit_embedded_id_inside_an_id_class() {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:deepkey")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .addAnnotatedClass(DeepCustomer.class).addAnnotatedClass(DeepLine.class)
                .addAnnotatedClass(DeepGroup.class).addAnnotatedClass(DeepRow.class)
                .setStatementInspector(q -> {
                    sql.add(q);
                    return q;
                });
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                s.createNativeMutationQuery("insert into mq_vk_deep_customer(id) values(8)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_line(ord,seq) values(8,2)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_vk_group(lo,ls,num) values(8,2,5)").executeUpdate();
                var key = new GroupKey();
                key.line = new LineKey();
                key.line.order = s.find(DeepCustomer.class, 8L);
                key.line.seq = 2L;
                key.num = 5L;
                clear(s, "groupRow", "ko,ks,kn", key);
                clear(s, "spot.groupRow", "so,ss,sn", key);
            });
        }
    }

    private void clear(Session s, String path, String names, GroupKey key) {
        var root = TableField.root(DeepRow.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, GroupKey.class);
        var executor = ModelQueryExecutor.create(s, DeepRow.class, ModelQueryConfig.defaults());
        var keys = InsertColumns.<Long, DeepRow>of(root).addKey(id, r -> r);
        var rows = ValuesInsert.builder(keys, Long.class, List.of(7L));
        sql.clear();
        assertThatThrownBy(() -> executor.insert(ValuesInsert.builder(keys.add(column, r -> key),
                Long.class, List.of(7L)).build())).hasMessageContainingAll("MQ1801", "cover 2 columns");
        assertThatThrownBy(() -> executor.insert(rows.onConflict(id).doUpdate(u -> u.set(column, key)).build()))
                .hasMessageContainingAll("MQ1804", "cover 2 columns");
        assertThat(sql).isEmpty();
        for (boolean conflict : List.of(false, true)) {
            s.createNativeMutationQuery("delete from mq_vk_row").executeUpdate();
            if (conflict) {
                s.createNativeMutationQuery("insert into mq_vk_row(id," + names + ") values(7,8,2,5)").executeUpdate();
            }
            sql.clear();
            executor.insert(conflict ? rows.onConflict(id).doUpdate(u -> u.setNull(column)).build()
                    : ValuesInsert.builder(keys.add(column, r -> null), Long.class, List.of(7L)).build());
            assertThat(sql).singleElement().asString().startsWith(conflict ? "merge " : "insert ")
                    .contains(names.split(","));
            assertThat(s.createNativeQuery("select " + names + " from mq_vk_row", Object[].class)
                    .getSingleResult()).containsExactly(null, null, null);
        }
    }
}
