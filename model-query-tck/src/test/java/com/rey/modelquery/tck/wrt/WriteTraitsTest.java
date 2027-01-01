package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.core.WriteTrait;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.MysqlStreamingMode;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.spi.EntityWriteSupport;
import com.rey.modelquery.jpa.spi.InsertSupport;
import com.rey.modelquery.jpa.spi.ProviderSupport;
import com.rey.modelquery.jpa.spi.ReturningSupport;
import com.rey.modelquery.jpa.spi.WriteStatement;
import com.rey.modelquery.jpa.vendor.VendorResolver;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsAssignedEntity;
import com.rey.modelquery.tck.vnd.ins.InsJoinedEntity;
import com.rey.modelquery.tck.vnd.ins.InsSecondaryEntity;
import com.rey.modelquery.tck.vnd.ins.InsSequenceEntity;
import com.rey.modelquery.tck.vnd.ins.InsSourceEntity;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.TypedQuery;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.hibernate.cfg.Configuration;

/** Count calls across service instances, even when the definition has already passed its factory checks. */
public class WriteTraitsTest {

    private static final TableField<InsAssignedEntity, InsAssignedEntity> ROOT =
            TableField.root(InsAssignedEntity.class);
    private static final ColumnField<Long, InsAssignedEntity, Long> ID = ColumnField.of(Long.class, ROOT,
            "id", Long.class);
    private static final ColumnField<Long, InsAssignedEntity, String> NAME = ColumnField.of(Long.class, ROOT,
            "name", String.class);
    private static final InsertColumns<Long, InsAssignedEntity> COLUMNS =
            InsertColumns.<Long, InsAssignedEntity>of(ROOT)
                    .addKey(ID, n -> n).add(NAME, n -> "row" + n);
    private static final Set<String> BOTH = Set.of("id", "name", "version");
    private record Call(Class<?> entity, Set<String> paths, Set<String> conflict) {}

    private static final ThreadLocal<List<Call>> CALLS = ThreadLocal.withInitial(ArrayList::new);

    @TckTest
    void ac_vnd_33_one_read_per_execution_even_with_several_chunks(TckDatabase db) {
        try (var p = InsertProbes.open(db)) {
            NoTablesProviderSupport.serving(p.factory(), Counting.class, () -> p.factory().inTransaction(em -> {
                var x = ModelQueryExecutor.create(em, InsAssignedEntity.class, ModelQueryConfig.defaults());
                var chunk = ChunkOptions.size(1);
                var source = TableField.root(InsSourceEntity.class);
                var copy = ModelInsert.select(COLUMNS, source)
                        .map(ID, ColumnField.of(Long.class, source, "id", Long.class))
                        .map(NAME, ColumnField.of(Long.class, source, "name", String.class))
                        .all().chunked(chunk).build();
                var rows = ValuesInsert.builder(COLUMNS, Long.class, List.of(4L, 5L)).chunked(chunk).build();
                var conflict = ValuesInsert.builder(COLUMNS, Long.class, List.of(5L)).onConflict(ID);
                var upsert = conflict.doUpdate(u -> u.setFromRow(NAME)).anyUniqueKey().build();
                var skip = conflict.doNothing().anyUniqueKey().build();
                var key = PrimaryKey.of(ID);
                var update = ModelUpdate.builder(ROOT).primaryKey(key).set(NAME, "changed").all();
                var delete = ModelDelete.builder(ROOT).primaryKey(key).all();
                once(BOTH, () -> x.insert(copy));
                once(BOTH, () -> x.insert(rows));
                once(InsAssignedEntity.class, BOTH, Set.of("name", "version"), () -> x.insert(upsert));
                once(InsAssignedEntity.class, BOTH, Set.of("name", "version"), () -> x.insert(upsert));
                once(BOTH, () -> {
                    if (new Counting().inserts().orElseThrow().doNothingRendered(p.factory())) {
                        x.insert(skip);
                    } else {
                        assertThatThrownBy(() -> x.insert(skip)).isInstanceOfSatisfying(
                                ModelQueryDefinitionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ1804));
                    }
                });
                once(BOTH, () -> x.persist(ModelPersist.of(COLUMNS, Long.class, 6L)));
                once(Set.of("name", "version"), () -> x.update(update.chunked(chunk).build()));
                once(Set.of("name", "version"), () -> x.update(update.throughEntities().chunked(chunk).build()));
                once(Set.of(), () -> x.delete(delete.throughEntities().chunked(chunk).build()));
                once(BOTH, () -> x.insert(copy));
                once(Set.of(), () -> x.delete(delete.chunked(chunk).build()));
            }));
        } finally {
            CALLS.remove();
        }
    }

    @TckTest
    void ac_vnd_33_returning_keys_and_rows_ask_once_per_write(TckDatabase db) {
        try (var p = InsertProbes.open(db)) {
            NoTablesProviderSupport.serving(p.factory(), Counting.class, () -> p.factory().inTransaction(em -> {
                var generated = TableField.root(InsSequenceEntity.class);
                var names = InsertColumns.<Long, InsSequenceEntity>of(generated)
                        .add(ColumnField.of(Long.class, generated, "name", String.class), n -> "row" + n);
                var keys = ValuesInsert.builder(names, Long.class, List.of(4L, 5L))
                        .chunked(ChunkOptions.size(1)).build();
                var sequence = ModelQueryExecutor.create(em, InsSequenceEntity.class, ModelQueryConfig.defaults());
                once(InsSequenceEntity.class, Set.of("name"),
                        () -> assertThat(sequence.insertReturningKeys(keys)).hasSize(2));

                var profile = VendorResolver.resolve(p.factory(), Optional.empty(), MysqlStreamingMode.ROW_BY_ROW)
                        .profile();
                var x = ModelQueryExecutor.create(em, InsAssignedEntity.class, ModelQueryConfig.defaults());
                var key = PrimaryKey.of(ID);
                var query = ModelQuery.builder(ROOT, row -> row.get(ID)).select(SelectSet.of(ID))
                        .primaryKey(key).build();
                var insert = ValuesInsert.builder(COLUMNS, Long.class, List.of(6L)).build();
                if (profile.returning(WriteStatement.INSERT).isPresent()) {
                    once(BOTH, () -> assertThat(x.insertReturning(insert, query)).containsExactly(6L));
                } else {
                    once(BOTH, () -> x.insert(insert));
                }
                if (profile.returning(WriteStatement.UPDATE).isPresent()) {
                    var update = ModelUpdate.builder(ROOT).primaryKey(key).set(NAME, "changed").all().build();
                    once(Set.of("name", "version"), () ->
                            assertThat(x.updateReturning(update, query)).containsExactly(6L));
                }
                if (profile.returning(WriteStatement.DELETE).isPresent()) {
                    var delete = ModelDelete.builder(ROOT).primaryKey(key).all().build();
                    once(Set.of(), () -> assertThat(x.deleteReturning(delete, query)).containsExactly(6L));
                }
            }));
        } finally {
            CALLS.remove();
        }
    }

    private static void once(Set<String> paths, Runnable write) {
        once(InsAssignedEntity.class, paths, write);
    }

    private static void once(Class<?> entity, Set<String> paths, Runnable write) {
        once(entity, paths, Set.of(), write);
    }

    private static void once(Class<?> entity, Set<String> paths, Set<String> conflict, Runnable write) {
        write.run();
        assertThat(CALLS.get()).containsExactly(new Call(entity, paths, conflict));
        CALLS.get().clear();
    }

    @TckTest
    void ac_vnd_33_an_older_provider_gives_no_answer_and_the_write_runs(TckDatabase db) {
        try (var p = InsertProbes.open(db)) {
            assertThat(new Legacy().writeTraits(p.factory(), InsAssignedEntity.class, BOTH, Set.of())).isEmpty();
            NoTablesProviderSupport.serving(p.factory(), Legacy.class, () -> p.factory().inTransaction(em ->
                    ModelQueryExecutor.create(em, InsAssignedEntity.class, ModelQueryConfig.defaults())
                            .insert(ValuesInsert.builder(COLUMNS, Long.class, List.of(4L)).build())));
            assertThat(p.rows("select id, name from ins_assigned")).containsExactly("4|row4");
        }
    }

    @TckTest
    void ac_vnd_11_an_older_provider_still_refuses_unsupported_roots_before_flush(TckDatabase db) {
        try (var p = InsertProbes.withUnsupportedRoots(db)) {
            NoTablesProviderSupport.serving(p.factory(), Legacy.class, () -> {
                legacyRefusal(p, InsJoinedEntity.class, "JOINED inheritance");
                legacyRefusal(p, InsSecondaryEntity.class, "a @SecondaryTable");
            });
        }
    }

    private static <E> InsertColumns<Long, E> namedColumns(Class<E> entity) {
        var root = TableField.root(entity);
        return InsertColumns.<Long, E>of(root)
                .addKey(ColumnField.of(Long.class, root, "id", Long.class), n -> n)
                .add(ColumnField.of(Long.class, root, "name", String.class), n -> "row" + n);
    }

    private static <E> void legacyRefusal(InsertProbes p, Class<E> entity, String mapping) {
        var insert = ValuesInsert.builder(namedColumns(entity), Long.class, List.of(4L)).build();
        p.factory().inTransaction(em -> {
            var x = ModelQueryExecutor.create(em, entity, ModelQueryConfig.defaults());
            em.persist(InsSourceEntity.of(40L, "pending", "pending"));
            p.forget();
            assertThatThrownBy(() -> x.insert(insert)).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ1805))
                    .hasMessageContaining(mapping + ", which a bulk insert cannot write");
            assertThat(p.statements()).isEmpty();
            assertThat(em.isDirty()).isTrue();
            em.clear();
        });
    }

    static class XmlRow {
        Long id;
        String name;
    }

    @TckTest
    void ac_vnd_33_an_abstract_mapping_of_a_concrete_class_still_persists(TckDatabase db) {
        String mapping = """
                <hibernate-mapping xmlns="http://www.hibernate.org/xsd/orm/hbm" default-access="field">
                  <class name="%s" table="mq_gate_xml" abstract="true" discriminator-value="h">
                    <id name="id" type="long"/>
                    <discriminator column="dtype" type="string"/>
                    <property name="name" type="string"/>
                  </class>
                </hibernate-mapping>
                """.formatted(XmlRow.class.getName());
        var cfg = new Configuration().addInputStream(new ByteArrayInputStream(mapping.getBytes(StandardCharsets.UTF_8)))
                .setProperty("hibernate.hbm2ddl.auto", "create-drop");
        cfg.getProperties().put("jakarta.persistence.nonJtaDataSource", JoinTestSupport.dataSource(db));
        try (var sf = cfg.buildSessionFactory()) {
            var columns = namedColumns(XmlRow.class);
            sf.inTransaction(em -> assertThat(ModelQueryExecutor.create(em, XmlRow.class, ModelQueryConfig.defaults())
                    .persist(ModelPersist.of(columns, Long.class, 4L))).isEqualTo(4L));
            sf.inTransaction(em -> assertThat(em.find(XmlRow.class, 4L).name).isEqualTo("row4"));
        }
    }

    public static final class Counting extends Legacy {
        @Override
        public Optional<List<WriteTrait>> writeTraits(EntityManagerFactory emf, Class<?> entity,
                Set<String> written, Set<String> conflictAssigned) {
            CALLS.get().add(new Call(entity, written, conflictAssigned));
            return Optional.of(List.of());
        }
    }

    public static class Legacy implements ProviderSupport {
        private final HibernateProviderSupport hibernate = new HibernateProviderSupport();

        @Override
        public boolean supports(EntityManagerFactory emf) {
            return hibernate.supports(emf);
        }

        @Override
        public Optional<DatabaseVendor> detectVendor(EntityManagerFactory emf) {
            return hibernate.detectVendor(emf);
        }

        @Override
        public <T> Stream<T> resultStream(TypedQuery<T> query, int fetchSize) {
            return hibernate.resultStream(query, fetchSize);
        }

        @Override
        public Optional<InsertSupport> inserts() {
            return hibernate.inserts();
        }

        @Override
        public Optional<ReturningSupport> returning() {
            return hibernate.returning();
        }

        @Override
        public Optional<EntityWriteSupport> entityWrites() {
            return hibernate.entityWrites();
        }

        @Override
        public Set<String> tablesOf(EntityManagerFactory emf, Class<?> entity) {
            return hibernate.tablesOf(emf, entity);
        }
    }
}
