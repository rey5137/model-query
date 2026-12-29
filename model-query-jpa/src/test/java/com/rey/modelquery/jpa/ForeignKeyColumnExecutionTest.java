package com.rey.modelquery.jpa;

import static com.rey.modelquery.core.ColumnField.of;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ForeignKeyLookup;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyMapping.Storage;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import com.rey.modelquery.jpa.spi.ProviderSupport;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.TypedQuery;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A write that reads a to-one by its id renders the foreign-key column, so the executor asks the provider whether it
 * is a local column before any statement and refuses {@code MQ1004} unless it says so, for the filter, a set clause and
 * a sub-select, and with no provider that can tell (spec api/10 R-COL-29, D-136). The real mappings are the TCK's.
 */
class ForeignKeyColumnExecutionTest {

    record Row(Long id, Long child) {}

    record ChildRow(Long id) {}

    private static final String ANSWERING = "model-query.test.fk-answering";

    private static final TableField<LockParentEntity, LockParentEntity> PARENTS =
            TableField.root(LockParentEntity.class);
    private static final ColumnField<Row, LockParentEntity, Long> ID = of(Row.class, PARENTS, "id", Long.class);
    private static final ColumnField<Row, LockParentEntity, Long> CHILD = of(Row.class, PARENTS, "child", Long.class);
    private static final TableField<LockChildEntity, LockChildEntity> CHILDREN =
            TableField.root(LockChildEntity.class);
    private static final ColumnField<ChildRow, LockChildEntity, Long> CHILD_ID =
            of(ChildRow.class, CHILDREN, "id", Long.class);

    private static final ModelQueryConfig H2 = ModelQueryConfig.defaults().vendor(DatabaseVendor.H2);

    /** Every statement any factory of this test ran, so a refusal can be shown to run before any. */
    private static final List<String> SQL = Collections.synchronizedList(new ArrayList<>());

    private static SessionFactory answering;
    private static SessionFactory silent;

    @BeforeAll
    static void open() {
        answering = factory("answering", ANSWERING);
        silent = factory("silent", null);
    }

    @AfterAll
    static void close() {
        answering.close();
        silent.close();
    }

    @BeforeEach
    void forget() {
        SQL.clear();
        Answering.ASKED.clear();
        Answering.width =
                Optional.of(new ForeignKeyMapping(2, true, false, Storage.COLUMNS));
    }

    @Test
    void ac_wrt_64_no_count_refuses_a_copy_and_values_of_a_known_association() {
        Answering.answer = ForeignKeyColumn.LOCAL_COLUMN;
        Answering.width = Optional.empty();
        var entity = of(Row.class, PARENTS, "child", LockChildEntity.class);
        var copy = ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID))
                .setExpression(entity, (path, cb) -> path).all().build();
        inTransaction(answering, em -> assertThatThrownBy(() -> ModelQueryExecutor
                .create(em, LockParentEntity.class, H2).update(copy))
                .hasMessageContainingAll("MQ1609", "provider does not report", "parameterized native update"));
        assertThat(SQL).isEmpty();
        inTransaction(answering, em -> {
            var executor = ModelQueryExecutor.create(em, LockParentEntity.class, H2);
            var keys = InsertColumns.<Row, LockParentEntity>of(PARENTS).addKey(ID, Row::id);
            var rows = List.of(new Row(7L, 1L));
            var insert = ValuesInsert.builder(keys.add(CHILD, Row::child), Long.class, rows).build();
            var conflict = ValuesInsert.builder(keys, Long.class, rows).onConflict(ID)
                    .doUpdate(u -> u.set(CHILD, 1L)).build();
            // This factory has no InsertSupport. Check the executor's precedence and the public definition hook.
            assertThatThrownBy(() -> executor.insert(insert)).hasMessageContaining("MQ4009");
            ForeignKeyLookup uncounted = (type, path) -> ForeignKeyLookup.Answer.LOCAL_COLUMN;
            var cb = em.getCriteriaBuilder();
            assertThatThrownBy(() -> insert.checkForeignKeys(cb, RenderOptions.portable(), uncounted))
                    .hasMessageContainingAll("MQ1801", "number of foreign key columns", "parameterized native insert");
            assertThatThrownBy(() -> conflict.checkForeignKeys(cb, RenderOptions.portable(), uncounted))
                    .hasMessageContainingAll("MQ1804", "number of foreign key columns", "parameterized native update");
            assertThatThrownBy(() -> executor.update(ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID))
                    .set(CHILD, 1L).all().build())).hasMessageContainingAll("MQ1004", "number of foreign key columns");
            assertThatThrownBy(() -> executor.update(ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID))
                    .setNull(CHILD).all().build())).hasMessageContainingAll("MQ1004", "parameterized native update");
        });
        assertThat(SQL).isEmpty();
        inTransaction(answering, em -> {
            seed(em);
            assertThat(em.createNativeQuery("insert into lock_parents(id,child_id) values (8,:child)")
                    .setParameter("child", 1L).executeUpdate()).isOne();
            assertThat(em.createNativeQuery("select child_id from lock_parents where id=8").getSingleResult())
                    .isEqualTo(1L);
            assertThat(em.createNativeQuery("update lock_parents set child_id=:child where id=:id")
                    .setParameter("child", 1L).setParameter("id", 7L).executeUpdate()).isOne();
            assertChild(em, 1L);
        });
        Answering.answer = ForeignKeyColumn.UNKNOWN;
        for (var factory : List.of(answering, silent)) {
            inTransaction(factory, em -> {
                seed(em);
                var executor = ModelQueryExecutor.create(em, LockParentEntity.class, H2);
                SQL.clear();
                assertThat(executor.update(ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID))
                        .set(CHILD, 1L).all().build())).isOne();
                assertChild(em, 1L);
                SQL.clear();
                assertThat(executor.update(ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID))
                        .setNull(CHILD).all().build())).isOne();
                assertChild(em, null);
            });
        }
        Answering.answer = ForeignKeyColumn.LOCAL_COLUMN;
        inTransaction(answering, em -> {
            seed(em);
            em.createNativeQuery("update lock_parents set child_id=1 where id=7").executeUpdate();
            SQL.clear();
            var executor = ModelQueryExecutor.create(em, LockParentEntity.class, H2);
            assertThat(executor.update(ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID))
                    .setExpression(CHILD, (path, cb) -> path).all().build())).isOne();
            assertThat(SQL).hasSize(1);
            assertChild(em, 1L);
        });
    }

    private void seed(EntityManager em) {
        em.createNativeQuery("insert into lock_children(id,name) values (1,'first')").executeUpdate();
        em.createNativeQuery("insert into lock_parents(id) values (7)").executeUpdate();
    }

    private void assertChild(EntityManager em, Long expected) {
        assertThat(SQL).last().asString().startsWith("update").contains("child_id=");
        assertThat(em.createNativeQuery("select child_id from lock_parents where id=7").getSingleResult())
                .isEqualTo(expected);
    }

    @Test
    void ac_vnd_31_the_width_defaults_to_unknown_and_the_executor_passes_the_provider_answer() {
        ForeignKeyLookup lookup = (entity, path) -> ForeignKeyLookup.Answer.JOINS;
        assertThat(lookup.answer(LockParentEntity.class, "child")).isEqualTo(ForeignKeyLookup.Answer.JOINS);
        assertThat(lookup.mapping(LockParentEntity.class, "child")).isEmpty();
        ProviderSupport defaults = new ProviderSupport() {
            @Override
            public boolean supports(EntityManagerFactory emf) {
                return true;
            }

            @Override
            public <T> Stream<T> resultStream(TypedQuery<T> query, int fetchSize) {
                return query.getResultStream();
            }
        };
        assertThat(defaults.foreignKeyMapping(silent, LockParentEntity.class, "child")).isEmpty();
        inTransaction(silent, em -> assertThat(new DefaultModelQueryExecutor<>(em, LockParentEntity.class, H2)
                .foreignKeys().mapping(LockParentEntity.class, "child")).isEmpty());
        inTransaction(answering, em -> {
            var executor = new DefaultModelQueryExecutor<>(em, LockParentEntity.class, H2);
            assertThat(executor.foreignKeys().mapping(LockParentEntity.class, "child"))
                    .hasValue(new ForeignKeyMapping(2, true, false, Storage.COLUMNS));
        });
    }

    @Test
    void ac_col_34_with_no_provider_that_can_tell_a_write_reading_the_id_throws_mq1004_before_any_statement() {
        var inFilter = ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID)).setNull(CHILD)
                .where(f -> f.isNull(CHILD)).build();
        var inSet = ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID))
                .setExpression(CHILD, (path, cb) -> path).where(f -> f.eq(ID, 1L)).build();

        inTransaction(silent, em -> {
            var executor = ModelQueryExecutor.create(em, LockParentEntity.class, H2);
            for (var update : List.of(inFilter, inSet)) {
                assertThatThrownBy(() -> executor.update(update))
                        .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1004))
                        .hasMessageContaining("Row.child").hasMessageContaining("the provider cannot tell");
            }
        });
        assertThat(SQL).isEmpty();
    }

    @Test
    void ac_col_34_a_provider_answer_decides_a_write_reading_the_id_in_its_filter_or_set_clause() {
        var inFilter = ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID)).setNull(CHILD)
                .where(f -> f.isNull(CHILD)).build();
        var inSet = ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID))
                .setExpression(CHILD, (path, cb) -> path).where(f -> f.eq(ID, 1L)).build();

        Answering.answer = ForeignKeyColumn.LOCAL_COLUMN;
        inTransaction(answering, em -> {
            var executor = ModelQueryExecutor.create(em, LockParentEntity.class, H2);
            assertThat(executor.update(inFilter)).isZero();
            assertThat(executor.update(inSet)).isZero();
        });
        // Both the read of its id and the assignment ask the to-one alone (D-423)
        assertThat(Answering.ASKED).containsOnly("LockParentEntity.child");
        assertThat(SQL).hasSize(2).allSatisfy(sql -> assertThat(sql).startsWith("update").doesNotContain("join"));

        for (var refused : List.of(ForeignKeyColumn.JOINS, ForeignKeyColumn.TARGET_JOINED,
                ForeignKeyColumn.PARENT_COLUMN, ForeignKeyColumn.UNKNOWN)) {
            var delete = ModelDelete.builder(PARENTS).primaryKey(PrimaryKey.of(ID)).where(f -> f.isNull(CHILD))
                    .build();
            Answering.answer = refused;
            SQL.clear();
            inTransaction(answering, em -> assertThatThrownBy(() -> ModelQueryExecutor
                    .create(em, LockParentEntity.class, H2).delete(delete))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1004))
                    .hasMessageContaining(switch (refused) {
                        case UNKNOWN -> "the provider cannot tell";
                        case TARGET_JOINED -> "whose target the provider always joins";
                        default -> "the provider reports that it is not";
                    }));
            assertThat(SQL).isEmpty();
        }
        // A bulk update assigning a TARGET_JOINED to-one is refused on its assignment first (D-423)
        Answering.answer = ForeignKeyColumn.TARGET_JOINED;
        var assigned = ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID)).setNull(CHILD)
                .where(f -> f.eq(ID, 1L)).build();
        inTransaction(answering, em -> assertThatThrownBy(() -> ModelQueryExecutor
                .create(em, LockParentEntity.class, H2).update(assigned))
                .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ1004))
                .hasMessageContaining("whose target the provider always joins"));
        assertThat(SQL).isEmpty();
    }

    @Test
    void ac_col_34_the_entity_asked_about_is_the_owner_of_a_to_one_read_in_a_sub_select() {
        var delete = ModelDelete.builder(CHILDREN).primaryKey(PrimaryKey.of(CHILD_ID))
                .where(f -> f.in(CHILD_ID, SubSelect.of(CHILD).where(g -> g.isNull(CHILD)))).build();

        Answering.answer = ForeignKeyColumn.LOCAL_COLUMN;
        inTransaction(answering, em -> ModelQueryExecutor.create(em, LockChildEntity.class, H2).delete(delete));

        // The sub-select reads the parents' child: the parent, not the deleted child, owns the attribute
        assertThat(Answering.ASKED).containsExactly("LockParentEntity.child");
    }

    private static void inTransaction(SessionFactory factory, Consumer<EntityManager> work) {
        try (EntityManager em = factory.createEntityManager()) {
            em.getTransaction().begin();
            try {
                work.accept(em);
            } finally {
                em.getTransaction().rollback();
            }
        }
    }

    private static SessionFactory factory(String name, String marker) {
        StandardServiceRegistryBuilder registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:foreign-key-column-" + name)
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, "sa")
                .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, "")
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "create-drop")
                .applySetting(AvailableSettings.STATEMENT_INSPECTOR, (StatementInspector) sql -> {
                    SQL.add(sql);
                    return sql;
                });
        if (marker != null) {
            registry.applySetting(marker, "true");
        }
        return new Configuration().addAnnotatedClass(LockParentEntity.class).addAnnotatedClass(LockChildEntity.class)
                .buildSessionFactory(registry.build());
    }

    /** A provider that answers {@link #answer} for every to-one and records which it was asked about. */
    public static final class Answering implements ProviderSupport {

        /** The {@code Entity.attribute} of each question, in the order asked. */
        static final List<String> ASKED = Collections.synchronizedList(new ArrayList<>());

        static volatile Optional<ForeignKeyMapping> width =
                Optional.of(new ForeignKeyMapping(2, true, false, Storage.COLUMNS));
        static volatile ForeignKeyColumn answer = ForeignKeyColumn.UNKNOWN;

        @Override
        public boolean supports(EntityManagerFactory emf) {
            return emf.getProperties().containsKey(ANSWERING);
        }

        @Override
        public <T> Stream<T> resultStream(TypedQuery<T> query, int fetchSize) {
            return query.getResultStream();
        }

        @Override
        public Optional<ForeignKeyMapping> foreignKeyMapping(EntityManagerFactory emf, Class<?> entity,
                String toOne) {
            return emf == answering && entity == LockParentEntity.class && toOne.equals("child")
                    ? width : Optional.empty();
        }

        @Override
        public ForeignKeyColumn foreignKeyColumn(EntityManagerFactory emf, Class<?> entity, String toOne) {
            ASKED.add(entity.getSimpleName() + "." + toOne);
            return answer;
        }
    }
}
