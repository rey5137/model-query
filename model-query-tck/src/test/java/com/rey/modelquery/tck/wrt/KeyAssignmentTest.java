package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ConflictExpression;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.portability.PortabilityCheck;
import com.rey.modelquery.portability.Target;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.List;
import org.hibernate.annotations.Any;
import org.hibernate.annotations.AnyDiscriminatorValue;
import org.hibernate.annotations.AnyKeyJavaClass;
import org.junit.jupiter.api.Test;

class KeyAssignmentTest {
    static class Key implements Serializable {
        Long a;
        Long b;
        Long c;
    }

    @Entity
    @Table(name = "mq_copy64_three")
    @IdClass(Key.class)
    static class Triple {
        @Id Long a;
        @Id Long b;
        @Id Long c;
    }

    @Embeddable
    static class PairKey implements Serializable {
        Long a;
        Long b;
    }

    @Entity
    @Table(name = "mq_copy64_pair")
    static class Pair {
        @EmbeddedId PairKey id;
    }

    @Entity
    @Table(name = "mq_copy64_owner")
    static class Holder {
        @Id Long id;
        @ManyToOne
        @JoinColumn(name = "da", referencedColumnName = "a")
        @JoinColumn(name = "db", referencedColumnName = "b")
        @JoinColumn(name = "dc", referencedColumnName = "c")
        Triple dest;
        @ManyToOne Triple source;
        @ManyToOne
        @JoinColumn(name = "na", referencedColumnName = "a")
        @JoinColumn(name = "nb", referencedColumnName = "b")
        Pair near;
        @ManyToOne
        @JoinColumn(name = "xa", referencedColumnName = "a")
        @JoinColumn(name = "xb", referencedColumnName = "b")
        Pair far;
    }

    @Entity
    @Table(name = "mq_copy64_seq")
    static class SequenceRow {
        @Id @GeneratedValue(strategy = GenerationType.SEQUENCE) Long id;
        @Column(unique = true) Long token;
        @ManyToOne Triple dest;
        @ManyToOne Triple source;
    }

    private static ModelInsert<SequenceRow, Long> sequenceInsert() {
        var root = TableField.root(SequenceRow.class);
        var token = ColumnField.of(Long.class, root, "token", Long.class);
        var dest = ColumnField.of(Long.class, root, "dest", Triple.class);
        var columns = InsertColumns.<Long, SequenceRow>of(root).add(token, n -> n);
        return ValuesInsert.builder(columns, Long.class, List.of(7L)).onConflict(token)
                .doUpdate(u -> u.setExpression(dest, (old, in, cb) -> old.getParentPath().get("source")))
                .anyUniqueKey().build();
    }

    @TckTest
    void ac_wrt_69_a_refused_conflict_neither_flushes_nor_draws_a_key(TckDatabase db) {
        InsertProbes.assumeSequences(db);
        try (var p = InsertProbes.withRoots(db, SequenceRow.class, Triple.class)) {
            try (var s = p.factory().openSession()) {
                var tx = s.beginTransaction();
                try {
                    var pending = new Triple();
                    pending.a = 1L;
                    pending.b = 2L;
                    pending.c = 3L;
                    s.persist(pending);
                    var executor = ModelQueryExecutor.create(s, SequenceRow.class, ModelQueryConfig.defaults());
                    p.forget();
                    assertThatThrownBy(() -> executor.insert(sequenceInsert()))
                            .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ1804))
                            .hasMessageContaining("SequenceRow.dest");
                    assertThat(p.statements()).isEmpty();
                    assertThat(s.contains(pending)).isTrue();
                } finally {
                    tx.rollback();
                }
            }
            assertThat(p.rows("select token from mq_copy64_seq")).isEmpty();
        }
    }

    @Test
    void ac_wrt_69_portability_reports_the_copy_before_a_sequence_draw() {
        var check = PortabilityCheck.of(List.of(SequenceRow.class, Triple.class), ModelQueryConfig.defaults())
                .targets(Target.of(DatabaseVendor.POSTGRESQL, "15.4"))
                .call("copy", SequenceRow.class, x -> x.insert(sequenceInsert()));
        assertThatThrownBy(check::assertPortable).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("copy on ", "REFUSED MQ1804", "SequenceRow.dest");
    }

    @TckTest
    void ac_wrt_69_an_expression_copies_every_key_part_or_names_the_rewrite(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, Holder.class, Triple.class, Pair.class)) {
            p.jdbc("insert into mq_copy64_three(a,b,c) values (1,2,3),(4,5,6),(4,4,4)");
            p.jdbc("insert into mq_copy64_owner(id,da,db,dc,source_a,source_b,source_c) values (7,1,2,3,4,5,6)");
            var root = TableField.root(Holder.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var dest = ColumnField.of(Long.class, root, "dest", Triple.class);
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                    .setExpression(dest, (old, cb) -> old.getParentPath().get("source")).all().build();
            var columns = InsertColumns.<Long, Holder>of(root).addKey(id, n -> n);
            var conflict = ValuesInsert.builder(columns, Long.class, List.of(7L)).onConflict(id)
                    .doUpdate(u -> u.setExpression(dest, (old, in, cb) -> old.getParentPath().get("source")))
                    .anyUniqueKey().build();
            String query = "select da,db,dc,source_a,source_b,source_c from mq_copy64_owner";
            for (boolean bulk : List.of(true, false)) {
                p.jdbc("update mq_copy64_owner set da=1,db=2,dc=3");
                p.factory().inTransaction(s -> {
                    var executor = ModelQueryExecutor.create(s, Holder.class, ModelQueryConfig.defaults());
                    Runnable write = () -> {
                        if (bulk) {
                            executor.update(update);
                        } else {
                            executor.insert(conflict);
                        }
                    };
                    if (!bulk || InsertProbes.hibernateMajor() == 6) {
                        p.forget();
                        assertThatThrownBy(write::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(bulk ? MqCode.MQ1609 : MqCode.MQ1804))
                                .hasMessageContainingAll("dest", bulk ? "first" : "several columns",
                                        bulk ? "each id attribute" : "assign its attributes one by one");
                        assertThat(p.statements()).isEmpty();
                        if (bulk) {
                            s.createMutationQuery("update KeyAssignmentTest$Holder h set h.dest.a=h.source.a,"
                                    + " h.dest.b=h.source.b, h.dest.c=h.source.c").executeUpdate();
                        } else {
                            executor.insert(ValuesInsert.builder(columns, Long.class, List.of(7L)).onConflict(id)
                                    .doUpdate(u -> u.setExpression(part("a"), source("a"))
                                            .setExpression(part("b"), source("b"))
                                            .setExpression(part("c"), source("c"))).anyUniqueKey().build());
                        }
                    } else {
                        write.run();
                    }
                });
                assertThat(p.rows(query)).containsExactly("4|5|6|4|5|6");
            }
        }
    }

    /** A conflict assigns the root's to-one by its embedded id, which both lines write whole. */
    @TckTest
    void ac_wrt_69_a_conflict_copies_an_embedded_id_on_both_lines(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, Holder.class, Triple.class, Pair.class)) {
            p.jdbc("insert into mq_copy64_pair(a,b) values (1,2),(3,4)");
            p.jdbc("insert into mq_copy64_owner(id,na,nb,xa,xb) values (7,1,2,3,4)");
            var root = TableField.root(Holder.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var near = ColumnField.of(Long.class, root, "near", Pair.class);
            var insert = ValuesInsert.builder(InsertColumns.<Long, Holder>of(root).addKey(id, n -> n), Long.class,
                    List.of(7L)).onConflict(id).doUpdate(u -> u.setExpression(near,
                            (old, in, cb) -> old.getParentPath().getParentPath().get("far").get("id")))
                    .anyUniqueKey().build();
            p.factory().inTransaction(s -> ModelQueryExecutor.create(s, Holder.class, ModelQueryConfig.defaults())
                    .insert(insert));
            assertThat(p.rows("select na,nb,xa,xb from mq_copy64_owner")).containsExactly("3|4|3|4");
        }
    }

    private static ColumnField<Long, Holder, Long> part(String name) {
        return ColumnField.of(Long.class, TableField.root(Holder.class), "dest." + name, Long.class);
    }

    private static ConflictExpression<Long> source(String name) {
        return (old, in, cb) -> old.getParentPath().getParentPath().get("source").get(name);
    }

    @Entity
    @Table(name = "mq_copy64_note")
    static class Note {
        @Id Long id;
    }

    @Entity
    @Table(name = "mq_copy64_any")
    static class AnyHolder {
        @Id Long id;
        @Any
        @AnyDiscriminatorValue(discriminator = "N", entity = Note.class)
        @AnyKeyJavaClass(Long.class)
        @Column(name = "dk")
        @JoinColumn(name = "da")
        Object dest;
        @Any
        @AnyDiscriminatorValue(discriminator = "N", entity = Note.class)
        @AnyKeyJavaClass(Long.class)
        @Column(name = "sk")
        @JoinColumn(name = "sa")
        Object source;
    }

    @Embeddable
    static class PartKey implements Serializable {
        @ManyToOne
        @JoinColumn(name = "pa", referencedColumnName = "a")
        @JoinColumn(name = "pb", referencedColumnName = "b")
        @JoinColumn(name = "pc", referencedColumnName = "c")
        Triple part;
        Long n;
    }

    @Entity
    @Table(name = "mq_copy64_link")
    static class Link {
        @EmbeddedId PartKey id;
    }

    @Entity
    @Table(name = "mq_copy64_outer")
    static class Outer {
        @Id Long id;
        @ManyToOne
        @JoinColumn(name = "la", referencedColumnName = "pa")
        @JoinColumn(name = "lb", referencedColumnName = "pb")
        @JoinColumn(name = "lc", referencedColumnName = "pc")
        @JoinColumn(name = "n", referencedColumnName = "n")
        Link link;
    }

    @TckTest
    void ac_wrt_69_an_any_and_a_key_inside_a_key_have_several_columns_too(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, Note.class, AnyHolder.class, Triple.class, Link.class, Outer.class)) {
            p.jdbc("insert into mq_copy64_any(id,dk,da,sk,sa) values (7,null,null,'N',3)");
            var any = TableField.root(AnyHolder.class);
            var dest = ColumnField.of(Long.class, any, "dest", Object.class);
            copied(p, AnyHolder.class, dest, null, (stored, in, cb) -> stored.getParentPath().get("source"),
                    "native update");
            assertThat(p.rows("select dk,da,sk,sa from mq_copy64_any")).containsExactly(
                    InsertProbes.hibernateMajor() == 6 ? "null|null|N|3" : "N|3|N|3");

            p.jdbc("insert into mq_copy64_three(a,b,c) values (1,2,3),(4,5,6)");
            p.jdbc("insert into mq_copy64_link(pa,pb,pc,n) values (1,2,3,9),(4,5,6,9)");
            p.jdbc("insert into mq_copy64_outer(id,la,lb,lc,n) values (7,1,2,3,9)");
            var outer = TableField.root(Outer.class);
            var key = new Key();
            key.a = 4L;
            key.b = 5L;
            key.c = 6L;
            copied(p, Outer.class, ColumnField.of(Long.class, outer, "link.id.part", Triple.class), key,
                    (stored, in, cb) -> in, "assign its attributes one by one");
            assertThat(p.rows("select la,lb,lc,n from mq_copy64_outer")).containsExactly("1|2|3|9");
        }
    }

    /** With a {@code key}, the insert's row holds the target it names. */
    @SuppressWarnings("unchecked")
    private static <E, T> void copied(InsertProbes p, Class<E> entity, ColumnField<Long, E, T> column, Key key,
            ConflictExpression<T> copy, String rewrite) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var keys = InsertColumns.<Long, E>of(root).addKey(id, n -> n);
        p.factory().inTransaction(s -> {
            T target = key == null ? null : (T) s.find(Triple.class, key);
            var insert = ValuesInsert.builder(key == null ? keys : keys.add(column, n -> target), Long.class,
                    List.of(7L)).onConflict(id).doUpdate(u -> u.setExpression(column, copy)).anyUniqueKey().build();
            var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
            if (key != null || InsertProbes.hibernateMajor() == 6) {
                p.forget();
                assertThatThrownBy(() -> executor.insert(insert)).hasMessageContainingAll("MQ1804", column.name(),
                        key == null ? "repeats the first" : "several columns", rewrite);
                assertThat(p.statements()).isEmpty();
            } else {
                executor.insert(insert);
            }
        });
    }
}
