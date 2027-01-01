package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.ForeignKeyLookup.Destination;
import com.rey.modelquery.core.ForeignKeyLookup.WriteUse;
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
import com.rey.modelquery.jpa.spi.ConflictClause;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.AssociationOverride;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Query;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.hibernate.Hibernate;
import org.hibernate.HibernateException;
import org.hibernate.Session;
import org.hibernate.annotations.JoinFormula;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.annotations.SoftDelete;
import org.hibernate.cfg.Configuration;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.query.spi.DomainQueryExecutionContext;
import org.hibernate.query.sqm.internal.DomainParameterXref;
import org.hibernate.query.sqm.tree.SqmDmlStatement;
import org.hibernate.sql.ast.spi.SqlAstCreationContext;
import org.hibernate.sql.ast.tree.expression.ColumnReference;
import org.hibernate.sql.ast.tree.insert.InsertSelectStatement;
import org.junit.jupiter.api.Test;

/** The mutation translator is the independent reference for the provider's write destination (D-439). */
class InsertDestinationTest {
    @Entity(name = "NestedInsertCustomer")
    @Table(name = "mq_ni_customer")
    static class Customer implements Serializable {
        @Id
        Long id;
        @Column(unique = true)
        Long code;
    }

    @Entity(name = "NestedInsertSoft")
    @Table(name = "mq_ni_soft")
    @SoftDelete(columnName = "gone")
    static class Soft implements Serializable {
        @Id
        Long id;
    }

    @Entity(name = "NestedInsertRestr")
    @Table(name = "mq_ni_restr")
    @SQLRestriction("hid = 0")
    static class Restr implements Serializable {
        @Id
        Long id;
        Integer hid;
    }

    static class LineKey implements Serializable {
        Long order;
        Long seq;

        LineKey() {}

        LineKey(Long order, Long seq) {
            this.order = order;
            this.seq = seq;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof LineKey k && Objects.equals(k.order, order) && Objects.equals(k.seq, seq);
        }

        @Override
        public int hashCode() {
            return Objects.hash(order, seq);
        }
    }

    @Entity(name = "NestedInsertLine")
    @Table(name = "mq_ni_line")
    @IdClass(LineKey.class)
    static class Line implements Serializable {
        @Id
        @ManyToOne
        @JoinColumn(name = "ord")
        Customer order;
        @Id
        Long seq;
    }

    @Entity(name = "NestedInsertLineCode")
    @Table(name = "mq_ni_linecode")
    @IdClass(LineKey.class)
    static class LineCode implements Serializable {
        @Id
        @ManyToOne
        @JoinColumn(name = "ord", referencedColumnName = "code")
        Customer order;
        @Id
        Long seq;
    }

    @Entity(name = "NestedInsertLineGhost")
    @Table(name = "mq_ni_lineghost")
    @IdClass(LineKey.class)
    static class LineGhost implements Serializable {
        @Id
        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "ord")
        Customer order;
        @Id
        Long seq;
    }

    @Entity(name = "NestedInsertLineSoft")
    @Table(name = "mq_ni_linesoft")
    @IdClass(LineKey.class)
    static class LineSoft implements Serializable {
        @Id
        @ManyToOne
        @JoinColumn(name = "ord")
        Soft order;
        @Id
        Long seq;
    }

    @Entity(name = "NestedInsertLineRestr")
    @Table(name = "mq_ni_linerestr")
    @IdClass(LineKey.class)
    static class LineRestr implements Serializable {
        @Id
        @ManyToOne
        @JoinColumn(name = "ord")
        Restr order;
        @Id
        Long seq;
    }

    @Embeddable
    static class EKeyCode implements Serializable {
        @ManyToOne
        @JoinColumn(name = "ord", referencedColumnName = "code")
        Customer order;
        Long seq;
    }

    @Entity(name = "NestedInsertELineCode")
    @Table(name = "mq_ni_elinecode")
    static class ELineCode implements Serializable {
        @EmbeddedId
        EKeyCode id;
    }

    @Entity(name = "NestedInsertDerCode")
    @Table(name = "mq_ni_dercode")
    static class DerCode implements Serializable {
        @Id
        @OneToOne
        @JoinColumn(name = "person", referencedColumnName = "code")
        Customer order;
    }

    @Entity(name = "NestedInsertDerGhost")
    @Table(name = "mq_ni_derghost")
    static class DerGhost implements Serializable {
        @Id
        @OneToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "person")
        Customer order;
    }

    @Entity(name = "NestedInsertNamed")
    @Table(name = "mq_ni_named")
    static class Named implements Serializable {
        @Id
        @Column(name = "cust_no")
        Long id;
    }

    @Entity(name = "NestedInsertNamedLine")
    @Table(name = "mq_ni_namedline")
    static class NamedLine implements Serializable {
        @Id
        @OneToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "person")
        Named order;
    }

    static class GroupKey implements Serializable {
        LineKey line;
        Long num;

        @Override
        public boolean equals(Object o) {
            return o instanceof GroupKey k && Objects.equals(k.line, line) && Objects.equals(k.num, num);
        }

        @Override
        public int hashCode() {
            return Objects.hash(line, num);
        }
    }

    @Entity(name = "NestedInsertGroup")
    @Table(name = "mq_ni_group")
    @IdClass(GroupKey.class)
    static class Group implements Serializable {
        @Id
        @ManyToOne
        @JoinColumn(name = "lo", referencedColumnName = "ord")
        @JoinColumn(name = "ls", referencedColumnName = "seq")
        Line line;
        @Id
        Long num;
    }

    @Entity(name = "NestedInsertGroupGhost")
    @Table(name = "mq_ni_groupghost")
    @IdClass(GroupKey.class)
    static class GroupGhost implements Serializable {
        @Id
        @ManyToOne
        @NotFound(action = NotFoundAction.IGNORE)
        @JoinColumn(name = "lo", referencedColumnName = "ord")
        @JoinColumn(name = "ls", referencedColumnName = "seq")
        Line line;
        @Id
        Long num;
    }

    @Entity(name = "NestedInsertTgt")
    @Table(name = "mq_ni_tgt")
    static class Tgt implements Serializable {
        @Id
        Long id;
        @Column(unique = true)
        Long code;
        @ManyToOne
        Customer order;
        @OneToOne
        @JoinColumn(name = "uord", unique = true)

        Customer uord;
        @ManyToOne @JoinColumn(name = "ul_a", referencedColumnName = "ord")
        @JoinColumn(name = "ul_b", referencedColumnName = "seq") Line uline;
    }

    @Embeddable
    static class Spot {
        @ManyToOne
        @JoinColumn(name = "sc_a", referencedColumnName = "ord")
        @JoinColumn(name = "sc_b", referencedColumnName = "seq")
        LineCode lineCode2;
    }

    @MappedSuperclass
    static class Columns {
        @Column(unique = true)
        Long mark;

        Long code;
        Long person;
        @Column(name = "ro_id") Long ownerId;
        @ManyToOne @JoinColumn(name = "ro_id", insertable = false, updatable = false) Customer readOnly;
        @ManyToOne @NotFound(action = NotFoundAction.IGNORE) @JoinColumn(name = "nf_id") Customer missing;
        @ManyToOne @JoinColumn(name = "cus_a") Customer cust;
        @ManyToOne @JoinColumn(name = "cus_b", referencedColumnName = "code") Customer custCode;
        @ManyToOne @JoinColumn(name = "gi_a", referencedColumnName = "lo")
        @JoinColumn(name = "gi_b", referencedColumnName = "ls")
        @JoinColumn(name = "gi_c", referencedColumnName = "num") GroupInCode grpInCode;
        @ManyToOne @JoinColumn(name = "t_ula", referencedColumnName = "ul_a")
        @JoinColumn(name = "t_ulb", referencedColumnName = "ul_b") Tgt byUline;
        @ManyToOne @JoinColumn(name = "k_ea", referencedColumnName = "ea")
        @JoinColumn(name = "k_eb", referencedColumnName = "eb") Deep byEl;
        @ManyToOne @JoinColumn(name = "k_ud", referencedColumnName = "ud") Deep byDer;
        @ManyToOne @JoinColumn(name = "k_ca", referencedColumnName = "ca")
        @JoinColumn(name = "k_cb", referencedColumnName = "cb") Deep byLineCode;
        @ManyToOne @JoinColumn(name = "k_ga", referencedColumnName = "ga")
        @JoinColumn(name = "k_gb", referencedColumnName = "gb")
        @JoinColumn(name = "k_gc", referencedColumnName = "gc") Deep byGrp;
        @Embedded Outer deep;
        @ManyToOne @JoinColumn(name = "shared_id") Customer shared;
        @Column(name = "shared_id", insertable = false, updatable = false) Long aliasId;
        @ManyToOne @JoinColumn(name = "`KeyMixed`") Customer quoted;
        @Embedded @AssociationOverride(name = "owner", joinColumns = @JoinColumn(name = "over_key",
                referencedColumnName = "code")) Over overridden;
        @Column(name = "cust_no")
        Long customerNumber;
        Long ord;
        Long seq;
        Long num;
        @ManyToOne
        @JoinColumn(name = "c_a", referencedColumnName = "ord")
        @JoinColumn(name = "c_b", referencedColumnName = "seq")
        LineCode coded;
        @ManyToOne
        @JoinColumn(name = "g_a", referencedColumnName = "ord")
        @JoinColumn(name = "g_b", referencedColumnName = "seq")
        LineGhost ghosted;
        @ManyToOne
        @JoinColumn(name = "f_a", referencedColumnName = "ord")
        @JoinColumn(name = "f_b", referencedColumnName = "seq")
        LineSoft softed;
        @ManyToOne
        @JoinColumn(name = "r_a", referencedColumnName = "ord")
        @JoinColumn(name = "r_b", referencedColumnName = "seq")
        LineRestr restricted;
        @ManyToOne
        @JoinColumn(name = "ec_a", referencedColumnName = "ord")
        @JoinColumn(name = "ec_b", referencedColumnName = "seq")
        ELineCode elineCode;
        @ManyToOne
        @JoinColumn(name = "dc_a")
        DerCode derCode;
        @ManyToOne
        @JoinColumn(name = "dg_a")
        DerGhost derGhost;
        @ManyToOne
        @JoinColumn(name = "gr_a", referencedColumnName = "lo")
        @JoinColumn(name = "gr_b", referencedColumnName = "ls")
        @JoinColumn(name = "gr_c", referencedColumnName = "num")
        Group grp;
        @ManyToOne
        @JoinColumn(name = "gg_a", referencedColumnName = "lo")
        @JoinColumn(name = "gg_b", referencedColumnName = "ls")
        @JoinColumn(name = "gg_c", referencedColumnName = "num")
        GroupGhost grpGhost;
        @ManyToOne
        @JoinColumn(name = "t_a")
        Tgt tgt;
        @ManyToOne
        @JoinColumn(name = "tc_a", referencedColumnName = "code")
        Tgt byCode;
        @ManyToOne
        @JoinColumn(name = "tu_a", referencedColumnName = "uord")
        Tgt byUord;
        @ManyToOne
        @JoinFormula("num")
        Customer formula;
        @Embedded
        Spot spot;
        @ManyToOne
        @JoinColumn(name = "n_a")
        NamedLine named;
    }

    @Entity(name = "NestedInsertAuto")
    @Table(name = "mq_ni_auto")
    static class Auto extends Columns {
        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        Long id;
    }

    @Entity(name = "NestedInsertAssigned")
    @Table(name = "mq_ni_assigned")
    static class Assigned extends Columns {
        @Id
        Long id;
    }

    @Entity(name = "DestinationSlot")
    @Table(name = "mq_dest_slots")
    static class Slot {
        @Id Long id;
        @Column(unique = true) Long mark;
        @ManyToOne @JoinColumn(name = "code", referencedColumnName = "seq")
        @JoinColumn(name = "slot_a", referencedColumnName = "ord") Line pair;
    }
    @MappedSuperclass static class LineOf<T> {
        @ManyToOne @JoinColumn(name = "l_ord", referencedColumnName = "ord")
        @JoinColumn(name = "l_seq", referencedColumnName = "seq") T line;
    }

    @Entity(name = "DestinationLinked")
    @Table(name = "mq_dest_linked")
    static class Linked extends LineOf<Line> {
        @Id Long id;
        @Column(unique = true) Long mark;
        Long status;
        @OneToOne @JoinColumn(name = "paired_id", unique = true) Paired paired;
    }

    @Entity(name = "DestinationPaired")
    @Table(name = "mq_dest_paired")
    static class Paired {
        @Id Long id;
        Long status;
        @OneToOne(mappedBy = "paired") Linked holder;
        @ElementCollection @CollectionTable(name = "mq_dest_tags", joinColumns = @JoinColumn(name = "paired_id"))
        @Column(name = "tag") List<Long> tags;
    }

    @Embeddable static class Over { @ManyToOne Customer owner; }
    @Embeddable static class Outer { @Embedded Inner in; }
    @Embeddable static class Inner {
        @ManyToOne @JoinColumn(name = "deep_a", referencedColumnName = "ord")
        @JoinColumn(name = "deep_b", referencedColumnName = "seq") LineCode lc;
    }
    @Embeddable static class GenSpot {
        @ManyToOne @JoinColumn(name = "sc_a", referencedColumnName = "ord")
        @JoinColumn(name = "sc_b", referencedColumnName = "seq") LineCode lc;
        @ManyToOne @JoinColumn(name = "sp_a", referencedColumnName = "ord")
        @JoinColumn(name = "sp_b", referencedColumnName = "seq") Line lp;
    }
    @MappedSuperclass static class Generic<S> { @Embedded S spot; }

    @Entity(name = "DestinationGen")
    @Table(name = "mq_dest_gen")
    static class Gen extends Generic<GenSpot> {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
        @Column(unique = true) Long mark;
        Long code;
    }

    @Entity(name = "DestinationGroupInCode")
    @Table(name = "mq_dest_gic") @IdClass(GroupKey.class)
    static class GroupInCode implements Serializable {
        @Id @ManyToOne @JoinColumn(name = "lo", referencedColumnName = "ord")
        @JoinColumn(name = "ls", referencedColumnName = "seq") LineCode line;
        @Id Long num;
    }

    @Entity(name = "DestinationDer")
    @Table(name = "mq_dest_der")
    static class Der implements Serializable {
        @Id @OneToOne @JoinColumn(name = "person") Customer order;
    }
    @Embeddable static class EKey implements Serializable {
        @ManyToOne @JoinColumn(name = "ord") Customer order;
        Long seq;
    }

    @Entity(name = "DestinationELine")
    @Table(name = "mq_dest_el")
    static class ELine implements Serializable { @EmbeddedId EKey id; }

    @Entity(name = "DestinationDeep")
    @Table(name = "mq_dest_deep")
    static class Deep {
        @Id Long id;
        @ManyToOne @JoinColumn(name = "ea", referencedColumnName = "ord")
        @JoinColumn(name = "eb", referencedColumnName = "seq") ELine uel;
        @OneToOne @JoinColumn(name = "ud", unique = true) Der uder;
        @ManyToOne @JoinColumn(name = "ca", referencedColumnName = "ord")
        @JoinColumn(name = "cb", referencedColumnName = "seq") LineCode ucode;
        @ManyToOne @JoinColumn(name = "ga", referencedColumnName = "lo")
        @JoinColumn(name = "gb", referencedColumnName = "ls")
        @JoinColumn(name = "gc", referencedColumnName = "num") Group ugrp;
    }

    @Entity(name = "DestinationSecondary")
    @Table(name = "mq_dest_sec") @SecondaryTable(name = "mq_dest_extra")
    static class Secondary {
        @Id Long id;
        @Column(unique = true) Long mark;
        @ManyToOne @JoinColumn(name = "sec_fk", table = "mq_dest_extra") Customer parent;
    }

    @Entity(name = "DestinationParent")
    @Inheritance(strategy = InheritanceType.JOINED) @Table(name = "mq_dest_base")
    static class Parent {
        @Id Long id;
        @Column(unique = true) Long mark;
        @ManyToOne @JoinColumn(name = "base_fk") Customer parent;
    }

    @Entity(name = "DestinationJoined")
    @Table(name = "mq_dest_child")
    static class Joined extends Parent { @Column(unique = true) Long extra; }

    @Entity(name = "DestinationSibling")
    @Table(name = "mq_dest_sibling")
    static class Sibling extends Parent { Long other; }

    @Entity
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS) @Table(name = "mq_dest_abstract")
    static abstract class Tpc {
        @Id Long id;
        @Column(unique = true) Long mark;
        @ManyToOne @JoinColumn(name = "tpc_fk") Customer parent;
    }

    @Entity(name = "DestinationLeaf")
    @Table(name = "mq_dest_leaf")
    static class Leaf extends Tpc { Long extra; }

    @Entity(name = "DestinationBranch")
    @Inheritance(strategy = InheritanceType.JOINED)
    @Table(name = "mq_dest_branch")
    @IdClass(LineKey.class)
    static class Branch implements Serializable {
        @Id @ManyToOne @JoinColumn(name = "ord") Customer order;
        @Id Long seq;
    }

    @Entity(name = "DestinationBranchChild")
    @Table(name = "mq_dest_branch_child")
    static class BranchChild extends Branch { Long extra; }

    @Entity(name = "DestinationNode")
    @Table(name = "mq_dest_node")
    @IdClass(LineKey.class)
    static class Node implements Serializable {
        @Id @Column(name = "ord") Long order;
        @Id Long seq;
        @ManyToOne @JoinColumn(name = "p_ord", referencedColumnName = "ord")
        @JoinColumn(name = "p_seq", referencedColumnName = "seq") Node parent;
        @Embedded Links links;
    }

    @Embeddable static class Links { @OneToMany(mappedBy = "parent") List<Node> children; }

    @Entity(name = "DestinationHolder")
    @Table(name = "mq_dest_holder")
    static class Holder {
        @Id Long id;
        @Column(unique = true) Long mark;
        @ManyToOne @JoinColumn(name = "j_ord", referencedColumnName = "ord")
        @JoinColumn(name = "j_seq", referencedColumnName = "seq") BranchChild branch;
        @ManyToOne @JoinColumn(name = "n_ord", referencedColumnName = "ord")
        @JoinColumn(name = "n_seq", referencedColumnName = "seq") Node parent;
        @ManyToOne @JoinColumn(name = "o_id") Joined joined;
        @ManyToOne @JoinColumn(name = "l_id") Leaf leaf;
    }

    @Entity(name = "DestinationJoinedLine")
    @Table(name = "mq_dest_jline")
    @IdClass(LineKey.class)
    static class JoinedLine implements Serializable {
        @Id @ManyToOne @JoinColumn(name = "ord") Joined order;
        @Id Long seq;
    }

    @MappedSuperclass static class ParentKey<X extends Parent> implements Serializable {
        @OneToOne @JoinColumn(name = "key_ref", unique = true) X order;
    }

    @Entity(name = "DestinationJoinedKey")
    @Table(name = "mq_dest_jkey")
    static class JoinedKey extends ParentKey<Joined> { @Id Long id; }

    @MappedSuperclass static class AnyKey<X> implements Serializable {
        @OneToOne @JoinColumn(name = "key_ref", unique = true) X order;
    }

    @Entity(name = "DestinationCustomerKey")
    @Table(name = "mq_dest_ckey")
    static class CustomerKey extends AnyKey<Customer> { @Id Long id; }

    @MappedSuperclass static class WideOf<P, D> {
        @ManyToOne @JoinColumn(name = "w_owner") P owner;
        @ManyToOne @JoinColumn(name = "w_ca", referencedColumnName = "ca")
        @JoinColumn(name = "w_cb", referencedColumnName = "cb") D deep;
    }

    @Entity(name = "DestinationWide")
    @Table(name = "mq_dest_wide")
    static class Wide extends WideOf<Paired, Deep> {
        @Id Long id;
        @Column(unique = true) Long mark;
        @ManyToOne @JoinColumn(name = "w_ord", referencedColumnName = "ord")
        @JoinColumn(name = "w_seq", referencedColumnName = "seq") JoinedLine line;
        @ManyToOne @JoinColumn(name = "w_jkey", referencedColumnName = "key_ref") JoinedKey joinedKey;
        @ManyToOne @JoinColumn(name = "w_ckey", referencedColumnName = "key_ref") CustomerKey customerKey;
    }

    @MappedSuperclass static class NarrowKeyOf<P> implements Serializable {
        @OneToOne(targetEntity = Joined.class) @JoinColumn(name = "key_ref", unique = true) P order;
    }

    @Entity(name = "DestinationNarrowKey")
    @Table(name = "mq_dest_nkey")
    static class NarrowKey extends NarrowKeyOf<Parent> { @Id Long id; }

    @Embeddable static class Kin { @ManyToOne @JoinColumn(name = "k_joined") Joined joined; }
    @Embeddable static class PlainKin { @ManyToOne @JoinColumn(name = "p_joined") Joined joined; }

    /** Given an interface and a superclass of the entities that {@code targetEntity} names. */
    @MappedSuperclass static class NarrowOf<F, P, K> {
        @ManyToOne(targetEntity = Customer.class) @JoinColumn(name = "n_face") F face;
        @ManyToOne(targetEntity = Customer.class) @JoinColumn(name = "n_code", referencedColumnName = "code") F coded;
        @ManyToOne(targetEntity = Joined.class) @JoinColumn(name = "n_extra", referencedColumnName = "extra") P joined;
        @Embedded K kin;
    }

    @Entity(name = "DestinationNarrow")
    @Table(name = "mq_dest_narrow")
    static class Narrow extends NarrowOf<Serializable, Parent, Kin> {
        @Id Long id;
        @Column(unique = true) Long mark;
        @Embedded PlainKin plain;
        @ManyToOne @JoinColumn(name = "n_root") Joined root;
        @ManyToOne @JoinColumn(name = "n_key", referencedColumnName = "key_ref") NarrowKey key;
    }

    /** An entity only in XML, which names the targets. */
    static class XmlRowOf<F, P> {
        F face;
        P joined;
    }

    static class XmlRow extends XmlRowOf<Serializable, Parent> {
        @Id Long id;
        @Column(unique = true) Long mark;
    }

    private static InsertProbes probes() {
        var roots = Arrays.stream(InsertDestinationTest.class.getDeclaredClasses())
                .filter(type -> type.isAnnotationPresent(Entity.class)).toArray(Class<?>[]::new);
        return InsertProbes.withRoots(TckDatabases.get(TckTarget.h2()), roots);
    }

    @Test
    void ac_wrt_68_insert_and_conflict_render_the_intended_slot_or_refuse_before_sql() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                var root = TableField.root(Auto.class);
                var mark = ColumnField.of(Long.class, root, "mark", Long.class);
                var code = ColumnField.of(Long.class, root, "coded.order.code", Long.class);
                var wrong = ColumnField.of(Long.class, root, "coded.order.id", Long.class);
                var ghost = ColumnField.of(Long.class, root, "ghosted.order", Customer.class);
                var softOrder = ColumnField.of(Long.class, root, "softed.order", Soft.class);
                var order = new Soft();
                order.id = 8L;
                var executor = ModelQueryExecutor.create(s, Auto.class, ModelQueryConfig.defaults());
                var columns = InsertColumns.<Long, Auto>of(root).addKey(mark, r -> r);
                var rows = ValuesInsert.builder(columns, Long.class, List.of(7L));
                var customer = new Customer();
                customer.id = 8L;
                customer.code = 108L;
                var source = TableField.root(Customer.class);
                var sourceId = ColumnField.of(Long.class, source, "id", Long.class);
                p.forget();
                refused(p, "MQ1801", () -> executor.insert(rows.set(wrong, 8L).build()));
                refused(p, "MQ1801", () -> executor.insert(rows.setExpression(wrong, Expr.constant(8L)).build()));
                refused(p, "MQ1801", () -> executor.insert(rows.set(ghost, customer).build()));
                refused(p, "MQ1801", () -> executor.insert(ValuesInsert.builder(columns.add(wrong, r -> 8L),
                        Long.class, List.of(7L)).onConflict(mark).doNothing().build()));
                refused(p, "MQ1801", () -> executor.insert(ModelInsert.select(columns.add(wrong, r -> r), source)
                        .map(mark, sourceId).map(wrong, sourceId).all().build()));
                refused(p, "MQ1002", () -> executor.insert(rows.onConflict(mark)
                        .doUpdate(u -> u.setNull(wrong)).build()));
                refused(p, "MQ1002", () -> executor.insert(rows.onConflict(mark)
                        .doUpdate(u -> u.setExpression(wrong, Expr.constant(8L))).build()));

                refused(p, "MQ1804", () -> executor.insert(rows.onConflict(mark)
                        .doUpdate(u -> u.set(softOrder, order)).build()));

                s.createNativeMutationQuery("insert into mq_ni_customer(id,code) values(8,108)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_ni_linecode(ord,seq) values(108,2)").executeUpdate();
                var sourceCode = ColumnField.of(Long.class, source, "code", Long.class);
                executor.insert(ModelInsert.select(columns.add(code, r -> r), source)
                        .map(mark, sourceId).map(code, sourceCode).all().build());
                var fresh = ValuesInsert.builder(columns, Long.class, List.of(10L));
                executor.insert(fresh.setExpression(code, Expr.constant(108L)).build());
                var ignore = ValuesInsert.builder(columns, Long.class, List.of(8L, 11L))
                        .set(code, 109L).onConflict(mark).doNothing().build();
                if (new HibernateProviderSupport().inserts().orElseThrow().doNothingRendered(p.factory())) {
                    executor.insert(ignore);
                } else {
                    assertThatThrownBy(() -> executor.insert(ignore))
                            .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ1804))
                            .hasMessageContaining("does not render doNothing()");
                    executor.insert(ValuesInsert.builder(columns, Long.class, List.of(11L)).set(code, 109L).build());
                }
                assertThat(s.createNativeQuery("select mark,code,c_a,c_b from mq_ni_auto order by mark", Object[].class)
                        .getResultList()).containsExactly(new Object[] {8L, null, 108L, null},
                                new Object[] {10L, null, 108L, null}, new Object[] {11L, null, 109L, null});
                s.createNativeMutationQuery("insert into mq_ni_auto(id,mark,code,c_a,c_b) values(901,7,52,?1,?2)")
                        .setParameter(1, 108L).setParameter(2, 2L).executeUpdate();
                String select = "select id,code,c_a,c_b,g_a from mq_ni_auto where mark=7";
                executor.insert(rows.onConflict(mark).doUpdate(u -> u.set(ghost, customer)).build());
                assertThat(s.createNativeQuery(select, Object[].class).getSingleResult())
                        .containsExactly(901L, 52L, 108L, 2L, 8L);
                executor.insert(rows.onConflict(mark).doUpdate(u -> u.setNull(ghost)).build());
                executor.insert(rows.onConflict(mark).doUpdate(u -> u.setNull(code)).build());
                assertThat(s.createNativeQuery(select, Object[].class).getSingleResult())
                        .containsExactly(901L, 52L, null, 2L, null);
                var copy = ValuesInsert.builder(columns.add(code, r -> 108L), Long.class, List.of(7L, 9L))
                        .onConflict(mark).doUpdate(u -> u.setFromRow(code)).build();
                executor.insert(copy);
                assertThat(s.createNativeQuery(select, Object[].class).getSingleResult())
                        .containsExactly(901L, 52L, 108L, 2L, null);
                assertThat(s.createNativeQuery("select code,c_a from mq_ni_auto where mark=9", Object[].class)
                        .getSingleResult()).containsExactly(null, 108L);
                s.createNativeMutationQuery("update mq_ni_auto set c_a=?1,c_b=?2 where id=?3")
                        .setParameter(1, null).setParameter(2, null).setParameter(3, 901L).executeUpdate();
                s.createNativeMutationQuery("insert into mq_ni_soft(id,gone) values(8,false)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_ni_linesoft(ord,seq) values(8,2)").executeUpdate();
                s.createNativeMutationQuery("update mq_ni_auto set f_a=?1,f_b=?2 where id=?3")
                        .setParameter(1, 8L).setParameter(2, 2L).setParameter(3, 901L).executeUpdate();
                String after = "select id,code,c_a,c_b,f_a,f_b from mq_ni_auto where mark=7";
                assertThat(s.createNativeQuery(after, Object[].class).getSingleResult())
                        .containsExactly(901L, 52L, null, null, 8L, 2L);
            });
        }
    }

    private static void refused(InsertProbes p, String code, Runnable write) {
        assertThatThrownBy(write::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.valueOf(code)))
                .hasMessageContainingAll("no foreign key column", "parameterized native");
        assertThat(p.statements()).isEmpty();
    }

    private static void refusedAs(InsertProbes p, String code, Runnable write, String... texts) {
        assertThatThrownBy(write::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.valueOf(code)))
                .hasMessageContainingAll(texts);
        assertThat(p.statements()).isEmpty();
    }

    private static Customer customer() {
        var customer = new Customer();
        customer.id = 8L;
        customer.code = 108L;
        return customer;
    }

    private static void seed(EntityManager em, String... statements) {
        for (String sql : statements) {
            em.createNativeQuery(sql).executeUpdate();
        }
    }

    private static Object[] row(EntityManager em, String select) {
        em.flush();
        return (Object[]) em.createNativeQuery(select).getSingleResult();
    }

    /** The rule for a to-one inside an embeddable of a variable type does not reach one past a to-one (D-439). */
    @Test
    void ac_wrt_68_past_a_to_one_of_a_variable_type_an_id_and_a_conditional_copy_still_write_the_key() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                seed(s, "insert into mq_dest_linked(id,mark,status) values(901,7,1)",
                        "insert into mq_dest_gen(mark,code) values(7,1)");
                var root = TableField.root(Linked.class);
                var id = ColumnField.of(Long.class, root, "id", Long.class);
                var mark = ColumnField.of(Long.class, root, "mark", Long.class);
                var status = ColumnField.of(Long.class, root, "status", Long.class);
                var order = ColumnField.of(Long.class, root, "line.order", Customer.class);
                var orderId = ColumnField.of(Long.class, root, "line.order", Long.class);
                var columns = InsertColumns.<Long, Linked>of(root).addKey(mark, r -> r).add(id, r -> 902L);
                var executor = ModelQueryExecutor.create(s, Linked.class, ModelQueryConfig.defaults());
                String select = "select id,l_ord,l_seq from mq_dest_linked where mark=7";
                executor.insert(ValuesInsert.builder(columns.add(order, r -> customer()), Long.class, List.of(7L))
                        .onConflict(mark).doUpdate(u -> u.setFromRow(order).where(w -> w.eq(status, 1L))).build());
                assertThat(row(s, select)).containsExactly(901L, 8L, null);
                var rows = ValuesInsert.builder(columns, Long.class, List.of(7L)).onConflict(mark);
                executor.insert(rows.doUpdate(u -> u.setExpression(orderId, Expr.constant(9L))).build());
                assertThat(row(s, select)).containsExactly(901L, 9L, null);
                p.forget();
                refusedAs(p, "MQ1804", () -> executor.insert(rows.doUpdate(u -> u.set(orderId, 8L)).build()),
                        "Linked.line.order", "declare the column as Customer and pass the entity",
                        "or write Linked.line.order.id");
                var part = ColumnField.of(Long.class, root, "line.order.id", Long.class);
                executor.insert(rows.doUpdate(u -> u.set(part, 10L)).build());
                assertThat(row(s, select)).containsExactly(901L, 10L, null);

                var gen = TableField.root(Gen.class);
                var genMark = ColumnField.of(Long.class, gen, "mark", Long.class);
                var genCode = ColumnField.of(Long.class, gen, "code", Long.class);
                var genOrder = ColumnField.of(Long.class, gen, "spot.lp.order", Customer.class);
                ModelQueryExecutor.create(s, Gen.class, ModelQueryConfig.defaults()).insert(ValuesInsert.builder(
                        InsertColumns.<Long, Gen>of(gen).addKey(genMark, r -> r).add(genOrder, r -> customer()),
                        Long.class, List.of(7L)).onConflict(genMark)
                        .doUpdate(u -> u.setFromRow(genOrder).where(w -> w.eq(genCode, 1L))).build());
                assertThat(row(s, "select code,sp_a,sp_b from mq_dest_gen where mark=7")).containsExactly(1L, 8L, null);
            });
        }
    }

    /** The key takes the entity alone. No value, an expression and a copy of no value write it as before. */
    @Test
    void ac_wrt_68_a_to_one_past_another_binds_only_its_entity() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                seed(s, "insert into mq_ni_customer(id,code) values(8,108),(9,109)",
                        "insert into mq_ni_tgt(id,uord) values(1,8),(2,9)",
                        "insert into mq_ni_auto(mark,code) values(7,52)",
                        "insert into mq_dest_slots(id,mark) values(901,7)");
                var auto = TableField.root(Auto.class);
                var mark = ColumnField.of(Long.class, auto, "mark", Long.class);
                var executor = ModelQueryExecutor.create(s, Auto.class, ModelQueryConfig.defaults());
                var columns = InsertColumns.<Long, Auto>of(auto).addKey(mark, r -> r);
                var fresh = ValuesInsert.builder(columns, Long.class, List.of(11L));
                var stored = ValuesInsert.builder(columns, Long.class, List.of(7L)).onConflict(mark);
                String entity = "declare the column as Customer and pass the entity";
                p.forget();
                // The first key holds the customer's code, the second its id.
                for (var path : Map.of("coded.order", "MQ1002", "byUord.uord", "MQ1804").entrySet()) {
                    var id = ColumnField.of(Long.class, auto, path.getKey(), Long.class);
                    var any = ColumnField.of(Long.class, auto, path.getKey(), Object.class);
                    String rewrite = path.getKey().equals("coded.order") ? entity
                            : entity + ", or write Auto.byUord.uord.id";
                    refusedAs(p, "MQ1801", () -> executor.insert(fresh.set(id, 8L).build()), rewrite);
                    refusedAs(p, "MQ1801", () -> executor.insert(fresh.set(any, 8L).build()), rewrite);
                    refusedAs(p, "MQ1801", () -> executor.insert(ValuesInsert.builder(columns.add(id, r -> 8L),
                            Long.class, List.of(11L)).build()), rewrite);
                    refusedAs(p, path.getValue(), () -> executor.insert(stored.doUpdate(u -> u.set(id, 8L)).build()),
                            rewrite);
                    refusedAs(p, path.getValue(), () -> executor.insert(stored.doUpdate(u -> u.set(any, 8L)).build()),
                            rewrite);
                }
                var typedAsId = ColumnField.of(Long.class, auto, "coded.order", Long.class);
                var any = ColumnField.of(Long.class, auto, "coded.order", Object.class);
                var ownerId = ColumnField.of(Long.class, auto, "byUord.uord.id", Long.class);
                executor.insert(ValuesInsert.builder(columns.add(typedAsId, r -> null), Long.class, List.of(10L))
                        .build());
                executor.insert(fresh.set(any, customer()).set(ownerId, 8L).build());
                executor.insert(stored.doUpdate(u -> u.set(any, customer()).set(ownerId, 9L)).build());
                assertThat(s.createNativeQuery("select mark,code,c_a,c_b,tu_a from mq_ni_auto order by mark",
                        Object[].class).getResultList()).containsExactly(
                                new Object[] {7L, 52L, 108L, null, 9L}, new Object[] {10L, null, null, null, null},
                                new Object[] {11L, null, 108L, null, 8L});
                executor.insert(stored.doUpdate(u -> u.setNull(typedAsId)).build());
                assertThat(row(s, "select code,c_a from mq_ni_auto where mark=7")).containsExactly(52L, null);

                var slot = TableField.root(Slot.class);
                var slotMark = ColumnField.of(Long.class, slot, "mark", Long.class);
                var slotId = ColumnField.of(Long.class, slot, "id", Long.class);
                var pairId = ColumnField.of(Long.class, slot, "pair.order", Long.class);
                var slots = ModelQueryExecutor.create(s, Slot.class, ModelQueryConfig.defaults());
                var hit = ValuesInsert.builder(InsertColumns.<Long, Slot>of(slot).addKey(slotMark, r -> r)
                        .add(slotId, r -> 902L), Long.class, List.of(7L)).onConflict(slotMark);
                p.forget();
                refusedAs(p, "MQ1804", () -> slots.insert(hit.doUpdate(u -> u.set(pairId, 8L)).build()),
                        entity + ", or write Slot.pair.order.id");
                slots.insert(hit.doUpdate(u -> u.setExpression(pairId, Expr.constant(8L))).build());
                assertThat(row(s, "select id,slot_a,code from mq_dest_slots")).containsExactly(901L, 8L, null);
            });
        }
    }

    private static <T extends Parent> T parent(T parent, long id) {
        parent.id = id;
        return parent;
    }

    private static <C> ColumnField<Long, Wide, C> wide(String path, Class<C> type) {
        return ColumnField.of(Long.class, TableField.root(Wide.class), path, type);
    }

    private static final InsertColumns<Long, Wide> WIDE = InsertColumns.<Long, Wide>of(TableField.root(Wide.class))
            .addKey(wide("mark", Long.class), r -> r).add(wide("id", Long.class), r -> r + 900);

    /** A proxy has the class it was asked for. Only the provider reads the class of its row (D-439). */
    @Test
    void ac_wrt_68_a_proxy_typed_as_a_superclass_writes_the_key_and_an_entity_of_another_class_is_refused() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                seed(s, "insert into mq_dest_base(id) values(8),(18)", "insert into mq_dest_child(id) values(8)",
                        "insert into mq_dest_sibling(id) values(18)", "insert into mq_ni_customer(id) values(8),(9)",
                        "insert into mq_dest_jline(ord,seq) values(8,2)",
                        "insert into mq_dest_jkey(id,key_ref) values(1,8)",
                        "insert into mq_dest_wide(id,mark) values(907,7)");
                var mark = wide("mark", Long.class);
                var executor = ModelQueryExecutor.create(s, Wide.class, ModelQueryConfig.defaults());
                var proxy = s.getReference(Parent.class, 8L);
                var read = s.getReference(Customer.class, 9L);
                Hibernate.initialize(read);
                var stored = ValuesInsert.builder(WIDE, Long.class, List.of(7L)).onConflict(mark);
                long fresh = 20;
                for (var column : List.of(wide("line.order", Object.class), wide("joinedKey.order", Object.class))) {
                    String select = "select id," + (column.name().startsWith("line") ? "w_ord" : "w_jkey")
                            + " from mq_dest_wide where mark=";
                    executor.insert(ValuesInsert.builder(WIDE.add(column, r -> proxy), Long.class, List.of(++fresh))
                            .build());
                    assertThat(row(s, select + fresh)).containsExactly(900 + fresh, 8L);
                    executor.insert(ValuesInsert.builder(WIDE, Long.class, List.of(++fresh)).set(column, proxy)
                            .build());
                    assertThat(row(s, select + fresh)).containsExactly(900 + fresh, 8L);
                    executor.insert(stored.doUpdate(u -> u.set(column, proxy)).build());
                    assertThat(row(s, select + 7)).containsExactly(907L, 8L);
                    executor.insert(stored.doUpdate(u -> u.setNull(column)).build());
                    var rows = ValuesInsert.builder(WIDE, Long.class, List.of(30L));
                    p.forget();
                    // A mapped class outside the target, an unmapped subclass of it, a sibling's proxy, another
                    // entity, proxies of one and an id.
                    for (Object value : List.of(parent(new Parent(), 8L), parent(new Parent() {}, 8L),
                            s.getReference(Sibling.class, 18L), customer(), s.getReference(Customer.class, 8L), read,
                            8L)) {
                        String[] reason = {"Wide." + column.name(), "by a value that is no Joined",
                                "declare the column as Joined and pass the entity"};
                        refusedAs(p, "MQ1801", () -> executor.insert(rows.set(column, value).build()), reason);
                        refusedAs(p, "MQ1804", () -> executor.insert(stored.doUpdate(u -> u.set(column, value))
                                .build()), reason);
                    }
                    executor.insert(stored.doUpdate(u -> u.set(column, parent(new Joined() {}, 8L))).build());
                    assertThat(row(s, select + 7)).containsExactly(907L, 8L);
                }
            });
        }
    }

    /** A class that is no entity, or a superclass, hides the attributes of the entity a to-one targets (D-439). */
    @Test
    void ac_wrt_68_a_path_below_a_target_entity_narrower_than_its_type_variable_writes_the_key() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                seed(s, "insert into mq_ni_customer(id,code) values(8,108),(9,109)",
                        "insert into mq_dest_base(id) values(8),(9)",
                        "insert into mq_dest_child(id,extra) values(8,208),(9,209)",
                        "insert into mq_dest_narrow(id,mark) values(907,7)");
                writes(s, Narrow.class, "face.id", "select id,n_face from mq_dest_narrow where mark=", 8L, 9L, true);
                writes(s, Narrow.class, "coded.code", "select id,n_code from mq_dest_narrow where mark=", 108L, 109L,
                        true);
                writes(s, Narrow.class, "joined.extra", "select id,n_extra from mq_dest_narrow where mark=", 208L,
                        209L, false);
            });
        }
    }

    /** The metamodel reports neither the target that XML names nor that it names one (D-439). */
    @Test
    void ac_wrt_68_a_path_below_a_target_that_only_xml_names_is_left_to_the_provider() {
        String xml = """
                <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                    <mapped-superclass class="%1$s$XmlRowOf" access="FIELD"><attributes>
                        <many-to-one name="face" target-entity="%1$s$Customer">
                            <join-column name="x_face"/></many-to-one>
                        <many-to-one name="joined" target-entity="%1$s$Joined">
                            <join-column name="x_extra" referenced-column-name="extra"/></many-to-one>
                    </attributes></mapped-superclass>
                    <entity class="%1$s$XmlRow" name="DestinationXmlRow" access="FIELD">
                        <table name="mq_dest_xml"/>
                    </entity>
                </entity-mappings>
                """.formatted(InsertDestinationTest.class.getName());
        var cfg = new Configuration().addInputStream(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:insert-destination-xml")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop");
        List.of(Customer.class, Parent.class, Joined.class).forEach(cfg::addAnnotatedClass);
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                seed(s, "insert into mq_ni_customer(id,code) values(8,108),(9,109)",
                        "insert into mq_dest_base(id) values(8),(9)",
                        "insert into mq_dest_child(id,extra) values(8,208),(9,209)",
                        "insert into mq_dest_xml(id,mark) values(907,7)");
                writes(s, XmlRow.class, "face.id", "select id,x_face from mq_dest_xml where mark=", 8L, 9L, true);
                writes(s, XmlRow.class, "joined.extra", "select id,x_extra from mq_dest_xml where mark=", 208L, 209L,
                        false);
            });
        }
    }

    /** Writes {@code path} in each form of an insert, and of a conflict action where {@code conflict}. */
    private static <E> void writes(Session s, Class<E> type, String path, String select, long first, long second,
            boolean conflict) {
        var root = TableField.root(type);
        var column = ColumnField.of(Long.class, root, path, Long.class);
        var mark = ColumnField.of(Long.class, root, "mark", Long.class);
        var columns = InsertColumns.<Long, E>of(root).addKey(mark, r -> r)
                .add(ColumnField.of(Long.class, root, "id", Long.class), r -> r + 900);
        var executor = ModelQueryExecutor.create(s, type, ModelQueryConfig.defaults());
        long next = first + 20;
        executor.insert(ValuesInsert.builder(columns.add(column, r -> first), Long.class, List.of(++next)).build());
        assertThat(row(s, select + next)).containsExactly(900 + next, first);
        executor.insert(ValuesInsert.builder(columns, Long.class, List.of(++next)).set(column, second).build());
        assertThat(row(s, select + next)).containsExactly(900 + next, second);
        seed(s, "insert into mq_ni_customer(id,code) values(%d,%d)".formatted(++next, 900 + next));
        var source = TableField.root(Customer.class);
        var key = ColumnField.of(Long.class, source, "id", Long.class);
        executor.insert(ModelInsert.select(columns, source).map(mark, key)
                .map(ColumnField.of(Long.class, root, "id", Long.class), ColumnField.of(Long.class, source, "code",
                        Long.class)).set(column, first).where(w -> w.gt(key, 20L)).build());
        seed(s, "delete from mq_ni_customer where id=" + next);
        assertThat(row(s, select + next)).containsExactly(900 + next, first);
        if (!conflict) {
            return;
        }
        var stored = ValuesInsert.builder(columns, Long.class, List.of(7L)).onConflict(mark);
        var copied = ValuesInsert.builder(columns.add(column, r -> first), Long.class, List.of(7L)).onConflict(mark);
        executor.insert(stored.doUpdate(u -> u.set(column, second)).build());
        assertThat(row(s, select + 7)).containsExactly(907L, second);
        executor.insert(stored.doUpdate(u -> u.setNull(column)).build());
        assertThat(row(s, select + 7)).containsExactly(907L, null);
        executor.insert(copied.doUpdate(u -> u.setFromRow(column)).build());
        assertThat(row(s, select + 7)).containsExactly(907L, first);
        executor.insert(stored.doUpdate(u -> u.setExpression(column, Expr.constant(second))).build());
        assertThat(row(s, select + 7)).containsExactly(907L, second);
        executor.insert(copied.doUpdate(u -> u.setFromRow(column).where(w -> w.eq(mark, 7L))).build());
        assertThat(row(s, select + 7)).containsExactly(907L, first);
    }

    @Test
    void ac_wrt_68_a_to_one_past_another_takes_the_entity_its_target_entity_names() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                seed(s, "insert into mq_dest_base(id) values(8)", "insert into mq_dest_child(id) values(8)",
                        "insert into mq_dest_nkey(id,key_ref) values(1,8)",
                        "insert into mq_dest_narrow(id,mark) values(907,7)");
                var order = narrow("key.order", Parent.class);
                var executor = ModelQueryExecutor.create(s, Narrow.class, ModelQueryConfig.defaults());
                var rows = ValuesInsert.builder(NARROW, Long.class, List.of(8L));
                var stored = ValuesInsert.builder(NARROW, Long.class, List.of(7L))
                        .onConflict(narrow("mark", Long.class));
                String[] reason = {"by a value that is no Joined", "declare the column as Joined and pass the entity"};
                p.forget();
                refusedAs(p, "MQ1801", () -> executor.insert(rows.set(order, parent(new Parent(), 8L)).build()),
                        reason);
                refusedAs(p, "MQ1804", () -> executor.insert(stored.doUpdate(u -> u.set(order,
                        parent(new Parent(), 8L))).build()), reason);
                executor.insert(rows.set(order, parent(new Joined(), 8L)).build());
                executor.insert(stored.doUpdate(u -> u.set(order, parent(new Joined(), 8L))).build());
                assertThat(row(s, "select id,n_key from mq_dest_narrow where mark=8")).containsExactly(908L, 8L);
                assertThat(row(s, "select id,n_key from mq_dest_narrow where mark=7")).containsExactly(907L, 8L);
            });
        }
    }

    /** One rule for every to-one: only the provider reads the class of a superclass proxy's row (D-439). */
    @Test
    void ac_wrt_68_a_to_one_of_an_embeddable_takes_a_proxy_typed_as_a_superclass() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                seed(s, "insert into mq_dest_base(id) values(8),(18)", "insert into mq_dest_child(id) values(8)",
                        "insert into mq_dest_sibling(id) values(18)", "insert into mq_ni_customer(id) values(8)",
                        "insert into mq_dest_narrow(id,mark) values(907,7)");
                var executor = ModelQueryExecutor.create(s, Narrow.class, ModelQueryConfig.defaults());
                var proxy = s.getReference(Parent.class, 8L);
                long fresh = 20;
                for (String path : List.of("kin.joined", "plain.joined")) {
                    var column = narrow(path, Parent.class);
                    String select = "select id," + path.charAt(0) + "_joined from mq_dest_narrow where mark=";
                    var rows = ValuesInsert.builder(NARROW, Long.class, List.of(30L));
                    var stored = ValuesInsert.builder(NARROW, Long.class, List.of(7L))
                            .onConflict(narrow("mark", Long.class));
                    var copied = ValuesInsert.builder(NARROW.add(column, r -> proxy), Long.class, List.of(7L))
                            .onConflict(narrow("mark", Long.class));
                    executor.insert(ValuesInsert.builder(NARROW.add(column, r -> proxy), Long.class, List.of(++fresh))
                            .build());
                    assertThat(row(s, select + fresh)).containsExactly(900 + fresh, 8L);
                    executor.insert(ValuesInsert.builder(NARROW, Long.class, List.of(++fresh)).set(column, proxy)
                            .build());
                    assertThat(row(s, select + fresh)).containsExactly(900 + fresh, 8L);
                    executor.insert(stored.doUpdate(u -> u.set(column, proxy)).build());
                    assertThat(row(s, select + 7)).containsExactly(907L, 8L);
                    executor.insert(stored.doUpdate(u -> u.setNull(column)).build());
                    executor.insert(copied.doUpdate(u -> u.setFromRow(column)).build());
                    assertThat(row(s, select + 7)).containsExactly(907L, 8L);
                    p.forget();
                    String reason = "the supplied entity is not one that Narrow." + path + " can reference";
                    for (Parent value : List.of(parent(new Parent(), 8L), s.getReference(Sibling.class, 18L))) {
                        refusedAs(p, "MQ1801", () -> executor.insert(rows.set(column, value).build()), reason);
                        refusedAs(p, "MQ1804", () -> executor.insert(stored.doUpdate(u -> u.set(column, value))
                                .build()), reason);
                    }
                }
                // An insert assigns the id of the root's own to-one, which takes no entity.
                refusedAs(p, "MQ1801", () -> executor.insert(ValuesInsert.builder(NARROW, Long.class, List.of(30L))
                        .set(narrow("root", Parent.class), proxy).build()), "the supplied entity is not one that "
                                + "Narrow.root can reference");
            });
        }
    }

    private static <C> ColumnField<Long, Narrow, C> narrow(String path, Class<C> type) {
        return ColumnField.of(Long.class, TableField.root(Narrow.class), path, type);
    }

    private static final InsertColumns<Long, Narrow> NARROW = InsertColumns
            .<Long, Narrow>of(TableField.root(Narrow.class)).addKey(narrow("mark", Long.class), r -> r)
            .add(narrow("id", Long.class), r -> r + 900);

    /** The class declarations name the target of a to-one that a type variable declares (D-439). */
    @Test
    void ac_wrt_68_a_to_one_of_a_variable_type_past_another_takes_the_entity_its_declaration_names() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                seed(s, "insert into mq_dest_base(id) values(8)", "insert into mq_dest_child(id) values(8)",
                        "insert into mq_ni_customer(id) values(8),(9)",
                        "insert into mq_dest_jkey(id,key_ref) values(1,8)",
                        "insert into mq_dest_ckey(id,key_ref) values(1,8),(2,9)",
                        "insert into mq_dest_wide(id,mark) values(907,7)");
                var mark = wide("mark", Long.class);
                var executor = ModelQueryExecutor.create(s, Wide.class, ModelQueryConfig.defaults());
                var rows = ValuesInsert.builder(WIDE, Long.class, List.of(8L));
                var stored = ValuesInsert.builder(WIDE, Long.class, List.of(7L)).onConflict(mark);
                var parent = wide("joinedKey.order", Parent.class);
                var id = wide("customerKey.order", Long.class);
                var any = wide("customerKey.order", Object.class);
                var deep = wide("deep.ucode", LineCode.class);
                var line = new LineCode();
                line.order = customer();
                line.seq = 2L;
                String joined = "declare the column as Joined and pass the entity, or write Wide.joinedKey.order.id";
                String customer = "declare the column as Customer and pass the entity, or write "
                        + "Wide.customerKey.order.id";
                String part = "the id part order references another attribute than the id";
                p.forget();
                refusedAs(p, "MQ1801", () -> executor.insert(rows.set(parent, parent(new Parent(), 8L)).build()),
                        joined);
                refusedAs(p, "MQ1804", () -> executor.insert(stored.doUpdate(u -> u.set(parent,
                        parent(new Parent(), 8L))).build()), joined);
                refusedAs(p, "MQ1801", () -> executor.insert(rows.set(id, 8L).build()), customer);
                refusedAs(p, "MQ1804", () -> executor.insert(stored.doUpdate(u -> u.set(id, 8L)).build()), customer);
                refusedAs(p, "MQ1801", () -> executor.insert(rows.set(any, parent(new Joined(), 8L)).build()),
                        customer);
                refusedAs(p, "MQ1804", () -> executor.insert(stored.doUpdate(u -> u.set(any,
                        parent(new Joined(), 8L))).build()), customer);
                refusedAs(p, "MQ1801", () -> executor.insert(rows.set(deep, line).build()), "Wide.deep.ucode", part);
                refusedAs(p, "MQ1804", () -> executor.insert(stored.doUpdate(u -> u.set(deep, line)).build()),
                        "Wide.deep.ucode", part);
                String select = "select w_jkey,w_ckey,w_ca,w_cb from mq_dest_wide where mark=";
                executor.insert(rows.set(parent, parent(new Joined(), 8L)).set(any, customer()).build());
                assertThat(row(s, select + 8)).containsExactly(8L, 8L, null, null);
                executor.insert(stored.doUpdate(u -> u.set(wide("joinedKey.order.id", Long.class), 8L)
                        .set(wide("customerKey.order.id", Long.class), 9L)).build());
                assertThat(row(s, select + 7)).containsExactly(8L, 9L, null, null);
            });
        }
    }

    /** The class of the target's id cannot take its entity, wherever the key to it is (D-438). */
    @Test
    void ac_wrt_68_a_nested_entity_whose_id_takes_no_value_is_refused_before_it_is_read() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                seed(s, "insert into mq_ni_customer(id,code) values(8,108)",
                        "insert into mq_ni_linecode(ord,seq) values(108,2)",
                        "insert into mq_dest_deep(id,ca,cb) values(1,108,2)");
                var root = TableField.root(Assigned.class);
                var id = ColumnField.of(Long.class, root, "id", Long.class);
                var line = ColumnField.of(Long.class, root, "byLineCode.ucode", LineCode.class);
                var value = new LineCode();
                value.order = customer();
                value.seq = 2L;
                var rows = ValuesInsert.builder(InsertColumns.<Long, Assigned>of(root).addKey(id, r -> r), Long.class,
                        List.of(901L));
                var executor = ModelQueryExecutor.create(s, Assigned.class, ModelQueryConfig.defaults());
                p.forget();
                refusedAs(p, "MQ1801", () -> executor.insert(rows.set(line, value).build()),
                        "byLineCode.ucode", "references another attribute than the id", "parameterized native insert");
                refusedAs(p, "MQ1804", () -> executor.insert(rows.onConflict(id)
                        .doUpdate(u -> u.set(line, value)).build()),
                        "byLineCode.ucode", "references another attribute than the id", "parameterized native update");
                s.createNativeMutationQuery("insert into mq_ni_assigned(id,k_ca,k_cb) values(?1,?2,?3)")
                        .setParameter(1, 901L).setParameter(2, 108L).setParameter(3, 2L).executeUpdate();
                executor.insert(rows.onConflict(id).doUpdate(u -> u.setNull(line)).build());
                assertThat(row(s, "select id,k_ca,k_cb from mq_ni_assigned")).containsExactly(901L, null, null);
                s.createNativeMutationQuery("update mq_ni_assigned set k_ca=?1,k_cb=?2 where id=?3")
                        .setParameter(1, 108L).setParameter(2, 2L).setParameter(3, 901L).executeUpdate();
                assertThat(row(s, "select id,k_ca,k_cb from mq_ni_assigned")).containsExactly(901L, 108L, 2L);
            });
        }
    }

    @Test
    void ac_wrt_68_an_insert_select_sets_a_to_one_past_another_by_the_path_of_its_id() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                seed(s, "insert into mq_ni_customer(id,code) values(8,108)",
                        "insert into mq_ni_linecode(ord,seq) values(108,2)");
                var source = TableField.root(Customer.class);
                var sourceId = ColumnField.of(Long.class, source, "id", Long.class);
                var slot = TableField.root(Slot.class);
                var slotId = ColumnField.of(Long.class, slot, "id", Long.class);
                var order = ColumnField.of(Long.class, slot, "pair.order", Customer.class);
                var orderId = ColumnField.of(Long.class, slot, "pair.order.id", Long.class);
                var slots = ModelQueryExecutor.create(s, Slot.class, ModelQueryConfig.defaults());
                var copy = ModelInsert.select(InsertColumns.<Long, Slot>of(slot).addKey(slotId, r -> r), source)
                        .map(slotId, sourceId);
                var auto = TableField.root(Auto.class);
                var mark = ColumnField.of(Long.class, auto, "mark", Long.class);
                var coded = ColumnField.of(Long.class, auto, "coded.order", Customer.class);
                var executor = ModelQueryExecutor.create(s, Auto.class, ModelQueryConfig.defaults());
                p.forget();
                refusedAs(p, "MQ1801", () -> slots.insert(copy.set(order, customer()).all().build()),
                        "an insert-select's set(...) writes the to-one Slot.pair.order", "write Slot.pair.order.id");
                refusedAs(p, "MQ1801", () -> executor.insert(ModelInsert.select(InsertColumns.<Long, Auto>of(auto)
                        .addKey(mark, r -> r), source).map(mark, sourceId).set(coded, customer()).all().build()),
                        "Auto.coded.order", "parameterized native insert that supplies every foreign key column");
                slots.insert(copy.set(orderId, 9L).all().build());
                assertThat(row(s, "select id,slot_a,code from mq_dest_slots")).containsExactly(8L, 9L, null);
                // A type the provider has none for is checked by nobody, and the id is what the key holds.
                seed(s, "delete from mq_dest_slots");
                slots.insert(copy.set(ColumnField.of(Long.class, slot, "pair.order", Number.class), 9L).all().build());
                assertThat(row(s, "select id,slot_a,code from mq_dest_slots")).containsExactly(8L, 9L, null);
                var wides = ModelInsert.select(InsertColumns.<Long, Wide>of(TableField.root(Wide.class))
                        .addKey(wide("id", Long.class), r -> r), source).map(wide("id", Long.class), sourceId);
                p.forget();
                refusedAs(p, "MQ1801", () -> ModelQueryExecutor.create(s, Wide.class, ModelQueryConfig.defaults())
                        .insert(wides.set(wide("joinedKey.order", Long.class), 9L).all().build()),
                        "by an id, for which the provider reports no foreign key", "write Wide.joinedKey.order.id");
                s.createNativeMutationQuery("insert into mq_ni_auto(mark,c_a,c_b) select id,?1,?2 from mq_ni_customer")
                        .setParameter(1, 108L).setParameter(2, 2L).executeUpdate();
                assertThat(row(s, "select mark,c_a,c_b from mq_ni_auto")).containsExactly(8L, 108L, 2L);
            });
        }
    }

    /** One rewrite per reason. Setting the key columns would repoint the row or change nothing (R-ERR-06). */
    @Test
    void ac_wrt_68_each_reason_names_the_write_that_does_what_was_meant() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                seed(s, "insert into mq_ni_customer(id,code) values(8,108)",
                        "insert into mq_ni_auto(mark,num) values(7,3)", "insert into mq_dest_paired(id) values(5),(6)",
                        "insert into mq_dest_linked(id,mark,paired_id) values(901,7,5),(902,9,null)");
                var auto = TableField.root(Auto.class);
                var autoMark = ColumnField.of(Long.class, auto, "mark", Long.class);
                var formula = ColumnField.of(Long.class, auto, "formula.id", Long.class);
                var num = ColumnField.of(Long.class, auto, "num", Long.class);
                var autos = ModelQueryExecutor.create(s, Auto.class, ModelQueryConfig.defaults());
                var autoRows = ValuesInsert.builder(InsertColumns.<Long, Auto>of(auto).addKey(autoMark, r -> r),
                        Long.class, List.of(7L));
                p.forget();
                String reads = "a join formula has no writable column; change the attributes the formula reads";
                refusedAs(p, "MQ1801", () -> autos.insert(autoRows.set(formula, 8L).build()), "no foreign key column",
                        reads);
                refusedAs(p, "MQ1002", () -> autos.insert(autoRows.onConflict(autoMark)
                        .doUpdate(u -> u.set(formula, 8L)).build()), "no foreign key column", reads);
                autos.insert(autoRows.onConflict(autoMark).doUpdate(u -> u.set(num, 8L)).build());
                assertThat(s.createQuery("select a.formula.code from NestedInsertAuto a where a.mark=7", Long.class)
                        .getSingleResult()).isEqualTo(108L);

                var root = TableField.root(Linked.class);
                var id = ColumnField.of(Long.class, root, "id", Long.class);
                var mark = ColumnField.of(Long.class, root, "mark", Long.class);
                var status = ColumnField.of(Long.class, root, "paired.status", Long.class);
                var inverse = ColumnField.of(Long.class, root, "paired.holder.id", Long.class);
                var pairedId = ColumnField.of(Long.class, root, "paired", Long.class);
                var executor = ModelQueryExecutor.create(s, Linked.class, ModelQueryConfig.defaults());
                var columns = InsertColumns.<Long, Linked>of(root).addKey(mark, r -> r).add(id, r -> 903L);
                var stored = ValuesInsert.builder(columns, Long.class, List.of(7L));
                var other = ValuesInsert.builder(columns, Long.class, List.of(9L));
                String[] owning = {"Linked.paired.holder is the inverse side",
                        "write it on the owning side, paired of its target"};
                String[] target = {"it is stored with the Paired that Linked.paired references",
                        "update Paired itself to change it, or assign Linked.paired to reference another"};
                p.forget();
                refusedAs(p, "MQ1801", () -> executor.insert(stored.set(inverse, 902L).build()), owning);
                refusedAs(p, "MQ1002", () -> executor.insert(stored.onConflict(mark)
                        .doUpdate(u -> u.set(inverse, 902L)).build()), owning);
                refusedAs(p, "MQ1801", () -> executor.insert(stored.set(status, 4L).build()), target);
                refusedAs(p, "MQ1002", () -> executor.insert(stored.onConflict(mark)
                        .doUpdate(u -> u.set(status, 4L)).build()), target);
                String select = "select l.paired_id,p.status from mq_dest_linked l left join mq_dest_paired p "
                        + "on p.id=l.paired_id where l.mark=";
                var paired = TableField.root(Paired.class);
                var pairedStatus = ColumnField.of(Paired.class, paired, "status", Long.class);
                var pairedKey = ColumnField.of(Paired.class, paired, "id", Long.class);
                ModelQueryExecutor.create(s, Paired.class, ModelQueryConfig.defaults()).update(ModelUpdate
                        .builder(paired).primaryKey(PrimaryKey.of(pairedKey)).set(pairedStatus, 4L)
                        .where(w -> w.eq(pairedKey, 5L)).build());
                assertThat(row(s, select + 7)).containsExactly(5L, 4L);
                executor.insert(stored.onConflict(mark).doUpdate(u -> u.set(pairedId, 6L)).build());
                executor.insert(other.onConflict(mark).doUpdate(u -> u.set(pairedId, 5L)).build());
                assertThat(row(s, select + 7)).containsExactly(6L, null);
                assertThat(row(s, select + 9)).containsExactly(5L, 4L);
            });
        }
    }

    /** A type variable hides the attribute from the metamodel, not from the reason (D-439). */
    @Test
    void ac_wrt_68_a_target_below_a_type_variable_and_its_collection_have_their_own_reasons() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                seed(s, "insert into mq_dest_paired(id) values(5)",
                        "insert into mq_dest_wide(id,mark,w_owner) values(907,7,5)");
                var mark = wide("mark", Long.class);
                var executor = ModelQueryExecutor.create(s, Wide.class, ModelQueryConfig.defaults());
                var rows = ValuesInsert.builder(WIDE, Long.class, List.of(7L));
                String collection = " is a collection, whose rows are another table's; change it on the Paired that ";
                p.forget();
                for (var reason : Map.of(
                        "owner.status", "it is stored with the Paired that Wide.owner references; update Paired itself "
                                + "to change it, or assign Wide.owner to reference another",
                        "owner.holder.id", "Wide.owner.holder is the inverse side, which has no foreign key column; "
                                + "write it on the owning side, paired of its target",
                        "customerKey.order.code", "it is stored with the Customer that Wide.customerKey.order "
                                + "references",
                        "owner.tags", "Wide.owner.tags" + collection + "Wide.owner references, or write that table")
                        .entrySet()) {
                    var column = wide(reason.getKey(), Long.class);
                    refusedAs(p, "MQ1801", () -> executor.insert(rows.set(column, 4L).build()), reason.getValue());
                    refusedAs(p, "MQ1002", () -> executor.insert(rows.onConflict(mark).doUpdate(u -> u.set(column, 4L))
                            .build()), reason.getValue());
                }
                var root = TableField.root(Linked.class);
                var tags = ColumnField.of(Long.class, root, "paired.tags", Long.class);
                var linked = ColumnField.of(Long.class, root, "id", Long.class);
                refusedAs(p, "MQ1801", () -> ModelQueryExecutor.create(s, Linked.class, ModelQueryConfig.defaults())
                        .insert(ValuesInsert.builder(InsertColumns.<Long, Linked>of(root).addKey(linked, r -> r),
                                Long.class, List.of(1L)).set(tags, 4L).build()),
                        "Linked.paired.tags" + collection + "Linked.paired references, or write that table");
                s.find(Paired.class, 5L).tags.add(4L);
                s.flush();
                seed(s, "insert into mq_dest_tags(paired_id,tag) values(5,6)");
                assertThat(s.createNativeQuery("select tag from mq_dest_tags where paired_id=5 order by tag",
                        Long.class).getResultList()).containsExactly(4L, 6L);
            });
        }
    }

    /** A path that misses its key writes nothing when no row has a value for it, as before the check (D-439). */
    @Test
    void ac_wrt_68_an_insert_of_no_value_through_a_missed_path_still_runs() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                var root = TableField.root(Auto.class);
                var mark = ColumnField.of(Long.class, root, "mark", Long.class);
                var wrong = ColumnField.of(Long.class, root, "named.order.id", Long.class);
                var columns = InsertColumns.<Long, Auto>of(root).addKey(mark, r -> r);
                var executor = ModelQueryExecutor.create(s, Auto.class, ModelQueryConfig.defaults());
                p.forget();
                refused(p, "MQ1801", () -> executor.insert(ValuesInsert.builder(columns.add(wrong,
                        r -> r == 8L ? r : null), Long.class, List.of(7L, 8L)).build()));
                executor.insert(ValuesInsert.builder(columns.add(wrong, r -> null), Long.class, List.of(7L)).build());
                assertThat(row(s, "select mark,cust_no,n_a from mq_ni_auto")).containsExactly(7L, null, null);
            });
        }
    }

    @Test
    void ac_wrt_68_a_type_variable_does_not_hide_a_redirect_or_an_incomplete_entity() {
        try (var p = probes()) {
            p.factory().inTransaction(s -> {
                var root = TableField.root(Gen.class);
                var mark = ColumnField.of(Long.class, root, "mark", Long.class);
                var order = ColumnField.of(Long.class, root, "spot.lc.order", Customer.class);
                var wrong = ColumnField.of(Long.class, root, "spot.lp.order.code", Long.class);
                var executor = ModelQueryExecutor.create(s, Gen.class, ModelQueryConfig.defaults());
                var columns = InsertColumns.<Long, Gen>of(root).addKey(mark, r -> r);
                var rows = ValuesInsert.builder(columns, Long.class, List.of(7L));
                var customer = new Customer();
                customer.id = 8L;
                p.forget();
                String stored = "it is stored with the Customer that Gen.spot.lp.order references";
                refusedAs(p, "MQ1801", () -> executor.insert(rows.set(wrong, 108L).build()), stored);
                refusedAs(p, "MQ1002", () -> executor.insert(rows.onConflict(mark)
                        .doUpdate(u -> u.set(wrong, 108L)).build()), stored);
                assertThatThrownBy(() -> executor.insert(rows.set(order, customer).build()))
                        .hasMessageContainingAll("MQ1801", "spot.lc.order", "code");
                assertThatThrownBy(() -> executor.insert(rows.onConflict(mark)
                        .doUpdate(u -> u.set(order, customer)).build()))
                        .hasMessageContainingAll("MQ1804", "spot.lc.order", "code");
                assertThat(p.statements()).isEmpty();
                customer.code = 108L;
                executor.insert(rows.set(order, customer).build());
                assertThat(s.createNativeQuery("select code,sc_a,sp_a from mq_dest_gen", Object[].class)
                        .getSingleResult()).containsExactly(null, 108L, null);
            });
        }
    }

    public static class DestinationOnly extends WriteTraitsTest.Legacy {
        @Override
        public Destination foreignKeyDestination(EntityManagerFactory emf, Class<?> entity, String path, WriteUse use) {
            return new HibernateProviderSupport().foreignKeyDestination(emf, entity, path, use);
        }
    }

    @Test
    void ac_wrt_68_a_destination_alone_suffices_and_no_answer_adds_no_refusal() {
        for (var provider : List.of(WriteTraitsTest.Legacy.class, DestinationOnly.class)) {
            try (var p = probes()) {
                NoTablesProviderSupport.serving(p.factory(), provider, () -> p.factory().inTransaction(s -> {
                    var root = TableField.root(Assigned.class);
                    var id = ColumnField.of(Long.class, root, "id", Long.class);
                    var code = ColumnField.of(Long.class, root, "coded.order.code", Long.class);
                    var wrong = ColumnField.of(Long.class, root, "coded.order.id", Long.class);
                    var columns = InsertColumns.<Long, Assigned>of(root).addKey(id, r -> r);
                    var rows = ValuesInsert.builder(columns, Long.class, List.of(901L));
                    var executor = ModelQueryExecutor.create(s, Assigned.class, ModelQueryConfig.defaults());
                    p.forget();
                    if (provider == DestinationOnly.class) {
                        refused(p, "MQ1801", () -> executor.insert(rows.set(wrong, 8L).build()));
                        refused(p, "MQ1002", () -> executor.insert(rows.onConflict(id)
                                .doUpdate(u -> u.set(wrong, 8L)).build()));
                    }
                    executor.insert(rows.set(code, 107L).build());
                    executor.insert(rows.onConflict(id).doUpdate(u -> u.set(code, 108L)).build());
                    assertThat(s.createNativeQuery("select id,code,c_a from mq_ni_assigned", Object[].class)
                            .getSingleResult()).containsExactly(901L, null, 108L);
                }));
            }
        }
    }

    @Test
    void ac_vnd_35_each_projected_slot_matches_the_mutation_translator() throws Exception {
        try (var probes = probes()) {
            var sf = probes.factory().unwrap(SessionFactoryImplementor.class);
            for (var use : WriteUse.values()) {
                check(sf, Holder.class, "branch.seq", "j_seq", 2L, use);
                check(sf, Holder.class, "parent.seq", "n_seq", 2L, use);
                check(sf, Holder.class, "parent.parent.seq", "n_seq", 2L, use);
                check(sf, Holder.class, "joined.id", "o_id", 8L, use);
                check(sf, Holder.class, "leaf.id", "l_id", 8L, use);
                // Columns of the target alone, in its own table or a parent's. No key column can hold one.
                for (String path : List.of("branch.extra", "joined.extra", "leaf.extra", "leaf.parent.id")) {
                    check(sf, Holder.class, path, "none", 2L, use);
                }
                assertThat(new HibernateProviderSupport().foreignKeyDestination(sf, Holder.class, "parent.links", use))
                        .isEqualTo(Destination.NOT_FOREIGN_KEY);
            }
            cases(sf);
        }
    }

    private static void check(SessionFactoryImplementor sf, Class<?> root, String path, String slot, Object value,
            WriteUse use) throws Exception {
        String columns;
        boolean hit = use == WriteUse.CONFLICT_SET;
        try (var session = sf.openSession()) {
            columns = ast(sf, query(session, root, path, value, hit), hit, identity(root) ? 1 : 2);
        } catch (HibernateException e) {
            assertThat(e).hasMessageContaining("Not expecting multiple table references");
            columns = "target join";
        }
        boolean unresolved = root == Joined.class || root == Secondary.class
                || path.equals("missing");
        var expected = unresolved ? Destination.UNKNOWN
                : columns.replace("\"", "").equals(slot) ? Destination.FOREIGN_KEY : Destination.NOT_FOREIGN_KEY;
        assertThat(new HibernateProviderSupport().foreignKeyDestination(sf, root, path, use))
                .as("%s.%s %s -> %s (key %s)", root.getSimpleName(), path, use, columns, slot).isEqualTo(expected);
    }

    private static String columns(List<ColumnReference> refs) {
        return refs.stream().map(ColumnReference::getColumnExpression).collect(Collectors.joining(","));
    }

    private static String ast(SessionFactoryImplementor sf, Query q, boolean hit, int skip)
            throws Exception {
        var ctx = (DomainQueryExecutionContext) q;
        var dml = (SqmDmlStatement<?>) q.getClass().getMethod("getSqmStatement").invoke(q);
        var creation = InsertProbes.hibernateMajor() == 6 ? (SqlAstCreationContext) sf
                : (SqlAstCreationContext) SessionFactoryImplementor.class.getMethod("getSqlTranslationEngine")
                        .invoke(sf);
        var translation = sf.getQueryEngine().getSqmTranslatorFactory()
                .createMutationTranslator(dml, ctx.getQueryOptions(), DomainParameterXref.from(dml),
                        ctx.getQueryParameterBindings(), ctx.getSession().getLoadQueryInfluencers(), creation)
                .translate();
        var insert = (InsertSelectStatement) translation.getSqlAst();
        if (!hit) {
            var targets = insert.getTargetColumns();
            return columns(targets.subList(skip, targets.size()));
        }
        var a = insert.getConflictClause().getAssignments();
        return a.stream().map(x -> columns(x.getAssignable().getColumnReferences())).collect(Collectors.joining(","));
    }

    private static boolean identity(Class<?> root) {
        return root == Auto.class || root == Gen.class;
    }

    private static <E> Query query(EntityManager em, Class<E> root, String path, Object value, boolean hit) {
        var names = new ArrayList<>(List.of("mark"));
        var data = new ArrayList<Object>(List.of(7L));
        if (!identity(root)) {
            names.add("id");
            data.add(901L);
        }
        if (!hit) {
            names.add(path);
            data.add(value);
        }
        ConflictClause<E> clause = new ConflictClause<>() {
            public List<String> keyAttributes() { return List.of("mark"); }
            public boolean doNothing() { return false; }
            public Optional<Predicate> update(Root<E> target, Root<E> excluded, CriteriaBuilder cb, Assignments out) {
                Path<?> p = target;
                for (var name : path.split("\\.")) {
                    p = p.get(name);
                }
                out.value(p, value);
                return Optional.empty();
            }
        };
        return new HibernateProviderSupport().inserts().orElseThrow()
                .insertValues(em, root, names, List.of(data),
                hit ? Optional.of(clause) : Optional.empty());
    }

    private static void cases(SessionFactoryImplementor sf) throws Exception {
        var customer = new Customer();
        customer.id = 8L;
        customer.code = 108L;
        var soft = new Soft();
        soft.id = 8L;
        var restr = new Restr();
        restr.id = 8L;
        var named = new Named();
        named.id = 8L;
        for (var spec : PATHS.strip().split("\\R")) {
            var a = spec.strip().split(" +");
            Class<?> root = switch (a[0]) {
                case "G" -> Gen.class;
                case "W" -> Slot.class;
                case "A" -> Assigned.class;
                case "S" -> Secondary.class;
                case "J" -> Joined.class;
                case "T" -> Leaf.class;
                default -> Auto.class;
            };
            Object value = switch (a[3]) {
                case "c" -> customer;
                case "s" -> soft;
                case "r" -> restr;
                case "n" -> named;
                default -> Long.valueOf(a[3]);
            };
            check(sf, root, a[1], a[2], value, WriteUse.INSERT);
            check(sf, root, a[1], a[2], value, WriteUse.CONFLICT_SET);
            if (a.length > 4) {
                check(sf, root, a[1], a[2], null, WriteUse.CONFLICT_SET);
            }
        }
    }

    // Root, rendered path, intended slot, value (or entity), optional setNull probe.
    private static final String PATHS = """
            I byUline.uline.order.id t_ula 8
            I byUline.uline.seq t_ulb 2
            I byUline.uline.order t_ula c
            I byGrp.ugrp.line.order.id k_ga 8
            I byGrp.ugrp.line.seq k_gb 2
            I byGrp.ugrp.num k_gc 4
            I byLineCode.ucode.order.code k_ca 108
            I byLineCode.ucode.order.id k_ca 8
            I byDer.uder.order.id k_ud 8
            I byEl.uel.id.order.id k_ea 8
            I coded.order c_a c null
            I coded.order.code c_a 108 null
            I coded.order.id c_a 8 null
            I elineCode.id.order ec_a c
            I elineCode.id.order.id ec_a 8
            I derCode.order dc_a c
            I derCode.order.id dc_a 8
            I spot.lineCode2.order sc_a c
            I grp.line.order gr_a c
            I byUord.uord tu_a c
            I grpInCode.line.order.id gi_a 8
            I deep.in.lc.order.id deep_a 8
            G spot.lc.order.id sc_a 8
            G spot.lc.order sc_a c
            G spot.lp.order.id sp_a 8 null
            G spot.lp.order.code sp_a 108 null
            I ghosted.order.id g_a 8
            I ghosted.order g_a c null
            I ghosted.seq g_b 2
            I derGhost.order dg_a c null
            I softed.order.id f_a 8
            I softed.order f_a s null
            I restricted.order.id r_a 8
            I restricted.order r_a r
            I grpGhost.line.seq gg_b 2
            I grpGhost.num gg_c 4
            I named.order n_a n null
            I tgt.order t_a c
            I cust.code cus_a 108
            I custCode.id cus_b 8
            I byCode.order tc_a c
            I cust.id cus_a 8
            I custCode.code cus_b 108
            I overridden.owner.code over_key 108
            I overridden.owner.id over_key 8
            I quoted.id KeyMixed 8 null
            I shared.id shared_id 8 null
            I readOnly.id ro_id 8 null
            I missing nf_id c null
            I missing.id nf_id 8 null
            I formula.id formula 8
            W pair.order.code slot_a 108 null
            W pair.order.id slot_a 8 null
            W pair.seq code 2 null
            A coded.order.id c_a 8
            A coded.order c_a c
            A cust.code cus_a 108 null
            S parent.id sec_fk 8
            J parent.id base_fk 8
            T parent.id tpc_fk 8 null
            """;
}
