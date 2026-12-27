package com.rey.modelquery.jpa;

import static jakarta.persistence.criteria.JoinType.INNER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToMany;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.DiscriminatorFormula;
import org.hibernate.annotations.Formula;
import org.hibernate.annotations.JoinFormula;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;

class CollectionDeleteTest {
    @Entity(name = "AnnotatedRoot")
    @SQLRestriction("exists(select 1 from hidden_table)")
    static class AnnotatedRoot {
        @Id Long id;
        @ElementCollection Set<String> tags;
    }

    @Entity(name = "AnnotatedId")
    static class AnnotatedId {
        @Id @ColumnTransformer(read = "id + (select count(*) from hidden_table)") Long id;
        @ElementCollection Set<String> tags;
    }

    @MappedSuperclass
    @SQLRestriction("exists(select 1 from hidden_table)")
    static class AnnotatedBase {
        @Id Long id;
    }

    @Entity(name = "AnnotatedChild")
    static class AnnotatedChild extends AnnotatedBase {
        @ElementCollection Set<String> tags;
    }

    @MappedSuperclass
    static class AnnotatedParent {
        @Id Long id;
        @ElementCollection Set<String> tags;
    }

    @Entity(name = "AnnotatedSubtype")
    @SQLRestriction("exists(select 1 from hidden_table)")
    static class AnnotatedSubtype extends AnnotatedParent {}

    @Entity(name = "AnnotatedFormula")
    @DiscriminatorFormula("(select kind from hidden_table)")
    static class AnnotatedFormula {
        @Id Long id;
        @ElementCollection Set<String> tags;
    }

    @Embeddable
    static class AnnotatedKey implements java.io.Serializable {
        @ColumnTransformer(read = "part + (select count(*) from hidden_table)") Long part;
        int tenant;
    }

    @Entity(name = "AnnotatedComposite")
    static class AnnotatedComposite {
        @EmbeddedId AnnotatedKey id;
    }

    @Test
    void ac_wrt_62_without_provider_support_annotations_still_guard_the_bulk_delete() {
        var cfg = new Configuration().addAnnotatedClass(AnnotatedRoot.class).addAnnotatedClass(AnnotatedId.class)
                .addAnnotatedClass(AnnotatedSubtype.class)
                .addAnnotatedClass(AnnotatedChild.class).addAnnotatedClass(AnnotatedFormula.class)
                .addAnnotatedClass(AnnotatedComposite.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:annotated-delete");
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(em -> {
                refused(em, AnnotatedRoot.class, "restriction");
                refused(em, AnnotatedId.class, "id read");
                refused(em, AnnotatedChild.class, "restriction");
                var subtypes = DeleteRestrictions.annotated(em.getMetamodel(), AnnotatedParent.class);
                assertThat(subtypes.values()).anyMatch(sql -> sql.contains("hidden_table"));
                refused(em, AnnotatedFormula.class, "discriminator formula");
                var parts = DeleteRestrictions.annotated(em.getMetamodel(), AnnotatedComposite.class);
                assertThat(parts.values()).anyMatch(sql -> sql.contains("hidden_table"));
            });
        }
    }

    private static <E> void refused(EntityManager em, Class<E> type, String reason) {
        var root = TableField.root(type);
        var delete = ModelDelete.builder(root).primaryKey(PrimaryKey.of(id(root))).all().build();
        var executor = ModelQueryExecutor.create(em, type, ModelQueryConfig.defaults());
        assertThatThrownBy(() -> executor.delete(delete)).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ4022)).hasMessageContaining(reason);
    }

    @Entity(name = "TaggedOwner")
    static class Tagged {
        @Id Long id = 1L;
        @ElementCollection @CollectionTable(name = "tag_rows", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
        @Formula("(select count(*) from tag_rows t where t.owner_id = id)") Long count;
        @Embedded Detail part;
        @ManyToOne @JoinFormula("(select min(t.owner_id) from tag_rows t where t.owner_id = id)") Tagged self;
        @ColumnTransformer(read = "(adjustment + (select count(*) from tag_rows t where t.owner_id = id))")
        Integer adjustment;
    }

    @Embeddable
    static class Detail {
        @Formula("(select count(*) from tag_rows t where t.owner_id = id)") Long total;
        Integer score;
    }

    @Entity(name = "LinkedOwner")
    static class Linked {
        @Id Long id;
        @ManyToOne @JoinTable(name = "boss_rows", joinColumns = @JoinColumn(name = "owner_id"),
                inverseJoinColumns = @JoinColumn(name = "boss_id")) Linked boss;
    }

    @Entity(name = "ParentRow")
    static class Parent {
        @Id Long id = 1L;
        @OneToMany(mappedBy = "parent") Set<Child> children;
        @OneToMany @JoinColumn(name = "guardian_id") Set<Child> wards;
    }

    @Entity(name = "ChildRow")
    static class Child {
        @Id Long id;
        @ManyToOne Parent parent;
    }

    @Test
    void ac_wrt_61_root_terms_and_foreign_key_collections_keep_the_direct_delete_sql() {
        var tagged = TableField.root(Tagged.class);
        var parent = TableField.root(Parent.class);
        direct(new Tagged(), tagged, f -> f.isNotNull(id(tagged)));
        for (String name : List.of("children", "wards")) {
            var children = TableField.join(parent, name, INNER);
            direct(new Parent(), parent, f -> f.not(g -> g.exists(children)));
        }
    }

    @Test
    void ac_wrt_61_without_provider_support_the_member_annotation_identifies_a_formula() {
        var cfg = new Configuration().addAnnotatedClass(Tagged.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:formula-delete")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(em -> {
                var row = new Tagged();
                row.tags = Set.of("hit");
                em.persist(row);
            });
            sf.inTransaction(em -> {
                var root = TableField.root(Tagged.class);
                var count = ColumnField.of(Long.class, root, "count", Long.class);
                var delete = ModelDelete.builder(root).primaryKey(PrimaryKey.of(id(root)))
                        .where(f -> f.gt(count, 0L)).build();
                var executor = ModelQueryExecutor.create(em, Tagged.class, ModelQueryConfig.defaults());
                assertThat(executor.delete(delete)).isOne();
            });
        }
    }

    @Test
    void ac_wrt_61_without_provider_support_to_one_join_tables_and_custom_reads_select_keys() {
        var cfg = new Configuration().addAnnotatedClass(Tagged.class).addAnnotatedClass(Linked.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:custom-delete")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(em -> {
                em.createNativeQuery("insert into LinkedOwner (id) values (1),(2)").executeUpdate();
                em.createNativeQuery("insert into boss_rows (owner_id,boss_id) values (1,2)").executeUpdate();
                em.createNativeQuery("insert into TaggedOwner (id,score,adjustment) values (1,0,0),(2,0,0)")
                        .executeUpdate();
                em.createNativeQuery("insert into tag_rows (owner_id,label) values (1,'hit')").executeUpdate();
            });
            var linked = TableField.root(Linked.class);
            TableField<Linked, Linked> boss = TableField.join(linked, "boss", INNER);
            var owners = SubSelect.of(id(linked)).where(g ->
                    g.eq(ColumnField.of(Long.class, boss, "id", Long.class), 2L));
            var root = TableField.root(Tagged.class);
            var self = ColumnField.of(Long.class, root, "self", Tagged.class);
            var adjusted = ColumnField.of(Long.class, root, "adjustment", Integer.class);
            var part = ColumnField.of(Long.class, root, "part", Detail.class);
            var detail = new Detail();
            detail.score = 0;
            detail.total = 1L;
            org.junit.jupiter.api.Assertions.assertAll(
                    () -> check(sf, "LinkedOwner", "boss_rows", linked, f -> f.in(id(linked), owners)),
                    () -> check(sf, "TaggedOwner", "tag_rows", root, f -> f.isNotNull(self)),
                    () -> check(sf, "TaggedOwner", "tag_rows", root, f -> f.gt(adjusted, 0)),
                    () -> check(sf, "TaggedOwner", "tag_rows", root, f -> f.eq(part, detail)));
        }
    }

    private static <E> void check(org.hibernate.SessionFactory sf, String table, String links,
            TableField<E, E> root, UnaryOperator<Filters<Long>> filter) {
        try (var em = sf.createEntityManager()) {
            em.getTransaction().begin();
            try {
                assertThat(em.createNativeQuery("select owner_id from " + links).getResultList()).containsExactly(1L);
                var delete = ModelDelete.builder(root).primaryKey(PrimaryKey.of(id(root))).where(filter).build();
                long count = ModelQueryExecutor.create(em, delete.rootEntity(),
                        ModelQueryConfig.defaults().vendor(DatabaseVendor.H2)).delete(delete);
                assertThat(em.createNativeQuery("select owner_id from " + links).getResultList()).isEmpty();
                assertThat(em.createNativeQuery("select id from " + table).getResultList()).containsExactly(2L);
                assertThat(count).isOne();
            } finally {
                em.getTransaction().rollback();
            }
        }
    }

    private static <E> ColumnField<Long, E, Long> id(TableField<E, E> table) {
        return ColumnField.of(Long.class, table, "id", Long.class);
    }

    private static <E> void direct(E row, TableField<E, E> root, UnaryOperator<Filters<Long>> where) {
        var delete = ModelDelete.builder(root).primaryKey(PrimaryKey.of(id(root))).where(where).build();
        var sql = new ArrayList<String>();
        var cfg = new Configuration().addAnnotatedClass(Tagged.class).addAnnotatedClass(Parent.class)
                .addAnnotatedClass(Child.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:collection-delete")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        cfg.getProperties().put(AvailableSettings.STATEMENT_INSPECTOR, (StatementInspector) statement -> {
            sql.add(statement);
            return statement;
        });
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(em -> em.persist(row));
            try (EntityManager em = sf.createEntityManager()) {
                em.getTransaction().begin();
                var direct = delete.buildWrite(em.getCriteriaBuilder(), RenderOptions.portable());
                sql.clear();
                assertThat(em.createQuery(direct.delete()).executeUpdate()).isOne();
                var expected = List.copyOf(sql);
                assertThat(expected).isNotEmpty().allMatch(statement -> statement.startsWith("delete "));
                em.getTransaction().rollback();

                em.getTransaction().begin();
                var executor = ModelQueryExecutor.create(em, delete.rootEntity(), ModelQueryConfig.defaults());
                sql.clear();
                assertThat(executor.delete(delete)).isOne();
                assertThat(sql).isEqualTo(expected);
                em.getTransaction().rollback();
            }
        }
    }
}
