package com.rey.modelquery.tck.wrt;

import static jakarta.persistence.criteria.JoinType.INNER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ChunkedWriteException;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.portability.PortabilityCheck;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.DiscriminatorFormula;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.annotations.SoftDelete;
import org.hibernate.annotations.SqlFragmentAlias;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class RestrictedDeleteTest {
    record Row(Long id) {}

    @MappedSuperclass
    static class Scored {
        @Id Long id;
        int score;
    }

    @Entity(name = "RdxOwner") @Table(name = "mq_rdx_owner")
    @SQLRestriction("exists(select 1 from mq_rdx_tag t where t.owner_id = id and t.label = 'hit')")
    static class Owner extends Scored {
        @ElementCollection @CollectionTable(name = "mq_rdx_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    @MappedSuperclass
    @SQLRestriction("exists(select 1 from mq_rdx_mtag t where t.owner_id = id)")
    static class Restricted extends Scored {}

    @Entity(name = "RdxInherited") @Table(name = "mq_rdx_inherited")
    static class Inherited extends Restricted {
        @ElementCollection @CollectionTable(name = "mq_rdx_mtag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    @Entity(name = "RdxTarget") @Table(name = "mq_rdx_target")
    static class Target {
        @Id Long id;
        String note;
    }

    @Entity(name = "RdxLinked") @Table(name = "mq_rdx_linked")
    @SQLRestriction("exists(select 1 from mq_rdx_link t where t.owner_id = id)")
    static class Linked extends Scored {
        @ManyToMany @JoinTable(name = "mq_rdx_link", joinColumns = @JoinColumn(name = "owner_id"),
                inverseJoinColumns = @JoinColumn(name = "target_id"))
        Set<Target> targets;
    }

    @Entity(name = "RdxSplit") @Table(name = "mq_rdx_split")
    @SecondaryTable(name = "mq_rdx_extra")
    @SQLRestriction("exists(select 1 from mq_rdx_extra t where t.id = id)")
    static class Split extends Scored {
        @Column(table = "mq_rdx_extra") String label;
    }

    @Entity(name = "RdxBranch") @Table(name = "mq_rdx_branch")
    @Inheritance(strategy = InheritanceType.JOINED)
    @SQLRestriction("exists(select 1 from mq_rdx_leaf t where t.id = id)")
    static class Branch extends Scored {}

    @Entity(name = "RdxLeaf") @Table(name = "mq_rdx_leaf")
    static class Leaf extends Branch {
        String label;
    }

    @Entity(name = "RdxSoft") @Table(name = "mq_rdx_soft") @SoftDelete
    @SQLRestriction("exists(select 1 from mq_rdx_stag t where t.owner_id = id)")
    static class Soft extends Scored {
        @ElementCollection @CollectionTable(name = "mq_rdx_stag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    @Entity(name = "RdxBase") @Table(name = "mq_rdx_base")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE) @DiscriminatorValue("A")
    @DiscriminatorFormula("(case when exists(select 1 from mq_rdx_dtag t where t.owner_id = id"
            + " and t.label = 'hit') then 'B' else 'A' end)")
    static class Base extends Scored {
        @ElementCollection @CollectionTable(name = "mq_rdx_dtag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    @Entity(name = "RdxSub") @DiscriminatorValue("B")
    static class Sub extends Base {}

    @Entity(name = "RdxFiltered") @Table(name = "mq_rdx_filtered")
    @FilterDef(name = "rdxEnabled")
    @Filter(name = "rdxEnabled", condition = "exists(select 1 from mq_rdx_ftag t where t.owner_id = id)")
    static class Filtered extends Scored {
        @ElementCollection @CollectionTable(name = "mq_rdx_ftag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    @Entity(name = "RdxAutomatic") @Table(name = "mq_rdx_automatic")
    @FilterDef(name = "rdxAuto", autoEnabled = true)
    @Filter(name = "rdxAuto", condition = "exists(select 1 from mq_rdx_atag t where t.owner_id = id)")
    static class Automatic extends Scored {
        @ElementCollection @CollectionTable(name = "mq_rdx_atag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    @Entity(name = "RdxTransformed") @Table(name = "mq_rdx_transformed")
    static class Transformed {
        @Id @ColumnTransformer(read = "id + (select count(*) from mq_rdx_itag t where t.owner_id = id) - 1")
        Long id;
        int score;
        @ElementCollection @CollectionTable(name = "mq_rdx_itag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    record Key(Long id, Integer tenant) implements Serializable {}

    @Entity(name = "RdxPair") @Table(name = "mq_rdx_pair") @IdClass(Key.class)
    static class Pair {
        @Id @ColumnTransformer(read = "id + (select count(*) from mq_rdx_ptag t where t.owner_id = id) - 1")
        Long id;
        @Id Integer tenant;
        int score;
        @ElementCollection @CollectionTable(name = "mq_rdx_ptag", joinColumns = {
                @JoinColumn(name = "owner_id", referencedColumnName = "id"),
                @JoinColumn(name = "tenant", referencedColumnName = "tenant")})
        @Column(name = "label") Set<String> tags;
    }

    @Entity(name = "RdxSingle") @Table(name = "mq_rdx_single")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE) @DiscriminatorValue("A")
    @SQLRestriction("exists(select 1 from mq_rdx_single_tag t where t.owner_id = id)")
    static class Single extends Scored {
        @ElementCollection @CollectionTable(name = "mq_rdx_single_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    @Entity(name = "RdxSingleChild") @DiscriminatorValue("B")
    static class SingleChild extends Single {}

    @Entity(name = "RdxConcrete") @Table(name = "mq_rdx_concrete")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    @SQLRestriction("exists(select 1 from mq_rdx_ttag t where t.owner_id = id)")
    static class Concrete extends Scored {
        @ElementCollection @CollectionTable(name = "mq_rdx_ttag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    @Entity(name = "RdxSpecific") @Table(name = "mq_rdx_specific")
    static class Specific extends Concrete {}

    @Entity(name = "RdxPlain") @Table(name = "mq_rdx_plain")
    @Inheritance(strategy = InheritanceType.JOINED)
    @SQLRestriction("score = 1")
    static class Plain extends Scored {}

    @Entity(name = "RdxDetail") @Table(name = "mq_rdx_detail")
    static class Detail extends Plain {
        String label;
    }

    @Entity(name = "RdxSecondary") @Table(name = "mq_rdx_secondary")
    @SecondaryTable(name = "mq_rdx_more")
    @FilterDef(name = "rdxMore", autoEnabled = true)
    @Filter(name = "rdxMore", condition = "{more}.label = 'hit'", deduceAliasInjectionPoints = false,
            aliases = @SqlFragmentAlias(alias = "more", table = "mq_rdx_more"))
    static class Secondary extends Scored {
        @Column(table = "mq_rdx_more") String label;
    }

    private enum Form {
        SCORE, ALL, KEYS, EXISTS, CHUNKED, LOCKED, COMMIT, RETURNING, ENABLED
    }

    private record Fixture<E>(Class<E> type, String owners, String rows) {
        private void seed(EntityManager em) {
            if (type == Soft.class) {
                for (int i = 1; i <= 2; i++) {
                    var soft = new Soft();
                    soft.id = (long) i;
                    soft.score = i;
                    soft.tags = Set.of(i == 1 ? "hit" : "miss");
                    em.persist(soft);
                }
                return;
            }
            String extra = switch (owners) {
                case "single" -> "dtype";
                case "pair" -> "tenant";
                default -> null;
            };
            String value = switch (owners) {
                case "single" -> ",'B'";
                case "pair" -> ",7";
                default -> "";
            };
            String columns = extra == null ? "id,score" : "id,score," + extra;
            insert(em, owners, columns, "(1,1" + value + "),(2,2" + value + ")");
            if (type == Linked.class) {
                insert(em, "target", "id", "(5)");
                insert(em, rows, "owner_id,target_id", "(1,5),(2,5)");
            } else if (type == Pair.class) {
                insert(em, rows, "owner_id,tenant,label", "(1,7,'hit'),(2,7,'miss')");
            } else {
                insert(em, rows, joinColumn() + ",label", "(1,'hit'),(2,'miss')");
            }
        }

        private String joinColumn() {
            return switch (rows) {
                case "extra", "leaf", "detail", "more" -> "id";
                default -> "owner_id";
            };
        }

        private Executable check(SessionFactory sf, Form form, boolean entities) {
            return check(sf, form, entities, null, new ArrayList<>());
        }

        private Executable check(SessionFactory sf, Form form, boolean entities, String reason, List<String> sql) {
            return () -> {
                try (var em = sf.openSession()) {
                    if (form != Form.COMMIT) {
                        em.beginTransaction();
                    }
                    try {
                        run(em, form, entities, reason, sql);
                    } catch (RuntimeException | AssertionError failure) {
                        throw new AssertionError(type.getSimpleName() + " " + form + " entities=" + entities, failure);
                    } finally {
                        if (em.getTransaction().isActive()) {
                            em.getTransaction().rollback();
                        }
                    }
                }
            };
        }

        private void run(Session em, Form form, boolean entities, String reason, List<String> sql) {
            if (form == Form.ENABLED) {
                em.enableFilter("rdxEnabled");
            }
            var root = TableField.root(type);
            var id = ColumnField.of(Row.class, root, "id", Long.class);
            var score = ColumnField.of(Row.class, root, "score", Integer.class);
            PrimaryKey<Row, ?> key = type == Pair.class
                    ? PrimaryKey.composite(id, ColumnField.of(Row.class, root, "tenant", Integer.class))
                    : PrimaryKey.of(id);
            var builder = ModelDelete.builder(root).primaryKey(key);
            var query = ModelQuery.builder(root, row -> new Row(row.get(id))).select(SelectSet.of(id)).primaryKey(key);
            UnaryOperator<Filters<Row>> where = f -> f.eq(score, 1);
            if (form == Form.EXISTS) {
                TableField<E, String> tags = TableField.join(root, "tags", INNER);
                var tag = ColumnField.element(Row.class, tags, String.class);
                where = f -> f.exists(tags, g -> g.eq(tag, "hit"));
            }
            var read = (form == Form.ALL ? query : query.where(where)).build();
            var config = ModelQueryConfig.defaults().chunkTransactions(new ChunkedWriteTest.ResourceLocal());
            var executor = ModelQueryExecutor.create(em, type, config);
            String name = type.getSimpleName() + " " + form;
            var listed = executor.list(read, Limit.unlimited()).stream().map(Row::id).toList();
            assertThat(listed).as(name).containsExactly(1L);
            var filtered = builder.where(where);
            var one = ChunkOptions.size(1);
            ModelDelete.Options<E, ?, Row> options = switch (form) {
                case ALL -> builder.all();
                case KEYS -> ModelDelete.builder(root).primaryKey(PrimaryKey.of(id)).whereKeys(List.of(1L));
                case CHUNKED -> filtered.chunked(one);
                case LOCKED -> filtered.chunked(one.lockKeys());
                case COMMIT -> filtered.chunked(one.commitEachChunk());
                default -> filtered;
            };
            var delete = (entities ? options.throughEntities() : options).build();
            long count;
            if (reason != null) {
                var pending = em.find(Target.class, 5L);
                pending.note = "pending";
                var stats = em.getSessionFactory().getStatistics();
                long flushes = stats.getFlushCount();
                sql.clear();
                refused(() -> executor.delete(delete), type, reason);
                refused(() -> ModelQueryExecutor.multiTableDeleteStatement(em, config, delete), type, reason);
                assertThat(sql).isEmpty();
                assertThat(stats.getFlushCount()).isEqualTo(flushes);
                assertThat(em.isDirty()).isTrue();
                em.clear();
                count = 0;
            } else if (form == Form.RETURNING) {
                assertThatThrownBy(() -> executor.deleteReturning(delete, query.build()))
                        .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011));
                count = 0;
            } else {
                count = executor.delete(delete);
            }
            String live = owners.equals("soft") ? " where deleted = false" : "";
            var remaining = ids(em, "id from mq_rdx_" + owners + live);
            // Hibernate 7 also soft-deletes the elements. Count live rows on either schema.
            String visible = "";
            if (type == Soft.class && !em.createNativeQuery("select column_name from information_schema.columns "
                    + "where table_name = 'MQ_RDX_STAG' and column_name = 'DELETED'").getResultList().isEmpty()) {
                visible = " where deleted = false";
            }
            var related = ids(em, joinColumn() + " from mq_rdx_" + rows + visible);
            var kept = reason != null || form == Form.RETURNING ? List.of(1L, 2L) : List.of(2L);
            assertAll(name, () -> assertThat(count).isEqualTo(2 - kept.size()),
                    () -> assertThat(remaining).isEqualTo(kept), () -> assertThat(related).isEqualTo(kept));
        }
    }

    private static void refused(Runnable call, Class<?> type, String reason) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                e -> assertThat(e.code()).isEqualTo(MqCode.MQ4022))
                .hasMessageContaining(type.getSimpleName()).hasMessageContaining(reason)
                .hasMessageContaining("throughEntities()");
    }

    private static void insert(EntityManager em, String table, String columns, String values) {
        em.createNativeQuery("insert into mq_rdx_" + table + " (" + columns + ") values " + values).executeUpdate();
    }

    private static List<Long> ids(EntityManager em, String projection) {
        List<?> values = em.createNativeQuery("select " + projection + " order by 1").getResultList();
        return values.stream().map(value -> ((Number) value).longValue()).toList();
    }

    private static Configuration inspected(List<String> sql) {
        var cfg = new Configuration().setProperty(AvailableSettings.GENERATE_STATISTICS, "true");
        cfg.getProperties().put(AvailableSettings.STATEMENT_INSPECTOR, (StatementInspector) statement -> {
            sql.add(statement);
            return statement;
        });
        return cfg;
    }

    @TckTest
    void ac_wrt_62_rejects_the_repeated_restriction_before_a_flush_on_each_vendor(TckDatabase db) {
        var sql = new ArrayList<String>();
        var cfg = inspected(sql).addAnnotatedClass(Owner.class).addAnnotatedClass(Target.class);
        var fixture = new Fixture<>(Owner.class, "owner", "tag");
        try (var sf = cfg.buildSessionFactory(new StandardServiceRegistryBuilder()
                .applySettings(cfg.getProperties())
                .applySetting(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, JoinTestSupport.dataSource(db))
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "create-drop").build())) {
            sf.inTransaction(em -> {
                fixture.seed(em);
                insert(em, "target", "id", "(5)");
            });
            assertAll(fixture.check(sf, Form.SCORE, false, "restriction", sql),
                    fixture.check(sf, Form.KEYS, false, "restriction", sql),
                    fixture.check(sf, Form.EXISTS, false, "restriction", sql),
                    fixture.check(sf, Form.SCORE, true));
        }
    }

    @Test
    void ac_wrt_62_shared_entity_manager_observes_filter_changes_on_the_same_executor() {
        var sql = new ArrayList<String>();
        var cfg = inspected(sql).addAnnotatedClass(Filtered.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:restricted-proxy")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        try (var sf = cfg.buildSessionFactory(); var session = sf.openSession()) {
            var transaction = session.beginTransaction();
            TransactionSynchronizationManager.bindResource(sf, new EntityManagerHolder(session));
            try {
                var em = SharedEntityManagerCreator.createSharedEntityManager(sf);
                var root = TableField.root(Filtered.class);
                var id = ColumnField.of(Row.class, root, "id", Long.class);
                var builder = ModelDelete.builder(root).primaryKey(PrimaryKey.of(id));
                var delete = builder.all().build();
                var executor = ModelQueryExecutor.create(em, Filtered.class, ModelQueryConfig.defaults());
                em.unwrap(Session.class).disableFilter("rdxEnabled");
                assertThat(executor.delete(delete)).isZero();
                var direct = List.copyOf(sql);
                assertThat(direct).isNotEmpty();
                sql.clear();
                em.unwrap(Session.class).enableFilter("rdxEnabled");
                assertThat(executor.delete(builder.whereKeys(List.of()).build())).isZero();
                refused(() -> executor.delete(delete), Filtered.class, "rdxEnabled");
                assertThat(sql).isEmpty();
                session.disableFilter("rdxEnabled");
                assertThat(executor.delete(delete)).isZero();
                assertThat(sql).isEqualTo(direct);
            } finally {
                TransactionSynchronizationManager.unbindResource(sf);
                transaction.rollback();
            }
        }
    }

    @Entity(name = "RdxSimple") @Table(name = "mq_rdx_simple")
    static class Simple extends Scored {
        @ElementCollection @CollectionTable(name = "mq_rdx_simple_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    @Entity(name = "RdxArray") @Table(name = "mq_rdx_array")
    @SQLRestriction("array[(select count(*) from mq_rdx_array_tag t where t.owner_id = id)][1] > 0")
    static class ArrayOwner extends Scored {
        @ElementCollection @CollectionTable(name = "mq_rdx_array_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    @Test
    void ac_wrt_62_array_expressions_cannot_hide_a_repeated_subquery() {
        var sql = new ArrayList<String>();
        var cfg = inspected(sql).addAnnotatedClass(ArrayOwner.class).addAnnotatedClass(Target.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:restricted-array")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        var fixture = new Fixture<>(ArrayOwner.class, "array", "array_tag");
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(em -> {
                fixture.seed(em);
                insert(em, "target", "id", "(5)");
            });
            assertAll(fixture.check(sf, Form.SCORE, false, "restriction", sql),
                    fixture.check(sf, Form.SCORE, true));
        }
    }

    @Test
    void ac_wrt_62_per_chunk_commits_consult_only_the_manager_running_each_round() {
        var plain = new Fixture<>(Simple.class, "simple", "simple_tag");
        var filtered = new Fixture<>(Filtered.class, "filtered", "ftag");
        assertAll(() -> committed(plain, true, false, 0),
                () -> committed(filtered, false, false, 1),
                () -> committed(filtered, false, false, 2),
                () -> assertThat(committed(filtered, false, true, 0))
                        .isEqualTo(committed(filtered, false, false, 0)));
    }

    private static <E> List<String> committed(Fixture<E> fixture, boolean shared, boolean callerFilter, int failAt) {
        var sql = new ArrayList<String>();
        var cfg = inspected(sql).addAnnotatedClass(fixture.type())
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:restricted-commits")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        try (var sf = cfg.buildSessionFactory(); var caller = sf.openSession()) {
            sf.inTransaction(fixture::seed);
            if (callerFilter) {
                caller.enableFilter("rdxEnabled");
            }
            var chunks = new ChunkedWriteTest.ResourceLocal() {
                @Override
                public <T> T inNewTransaction(EntityManagerFactory factory, Function<EntityManager, T> chunk) {
                    return super.inNewTransaction(factory, on -> {
                        if (chunks == failAt) {
                            on.unwrap(Session.class).enableFilter("rdxEnabled");
                            sql.clear();
                        }
                        return chunk.apply(on);
                    });
                }
            };
            EntityManager em = shared ? SharedEntityManagerCreator.createSharedEntityManager(sf) : caller;
            var config = ModelQueryConfig.defaults().chunkTransactions(chunks);
            var executor = ModelQueryExecutor.create(em, fixture.type(), config);
            var root = TableField.root(fixture.type());
            var key = PrimaryKey.of(ColumnField.of(Row.class, root, "id", Long.class));
            var builder = ModelDelete.builder(root).primaryKey(key);
            var delete = (failAt == 1 ? builder.whereKeys(List.of(1L, 2L)) : builder.all())
                    .chunked(ChunkOptions.size(1).commitEachChunk()).build();
            if (failAt == 0) {
                List<String> expected;
                try (var baseline = sf.openSession()) {
                    var tx = baseline.beginTransaction();
                    try {
                        var ordinary = ModelDelete.builder(root).primaryKey(key).all().chunked(ChunkOptions.size(1));
                        sql.clear();
                        var reference = ModelQueryExecutor.create(baseline, fixture.type(), config);
                        assertThat(reference.delete(ordinary.build())).isEqualTo(2);
                        expected = List.copyOf(sql);
                    } finally {
                        tx.rollback();
                    }
                }
                sql.clear();
                assertThat(executor.delete(delete)).isEqualTo(2);
                assertThat(sql).isEqualTo(expected);
                assertThat(sql.stream().filter(line -> line.startsWith("select "))).hasSize(3);
                assertThat(sql.stream().filter(line -> line.startsWith("delete "))).hasSize(4);
            } else {
                assertThatThrownBy(() -> executor.delete(delete)).isInstanceOfSatisfying(ChunkedWriteException.class,
                        e -> {
                            assertThat(e.code()).isEqualTo(MqCode.MQ2502);
                            assertThat(e.committedRows()).isEqualTo(failAt - 1);
                            assertThat(e.lastCommittedKey().orElse(null)).isEqualTo(failAt == 1 ? null : 1L);
                            assertThat(e.inDoubtKeys()).isEmpty();
                            assertThat(e.getCause()).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                    cause -> assertThat(cause.code()).isEqualTo(MqCode.MQ4022))
                                    .hasMessageContaining("rdxEnabled");
                        });
                assertThat(sql).isEmpty();
            }
            var statements = List.copyOf(sql);
            List<Long> kept = failAt == 0 ? List.of() : failAt == 1 ? List.of(1L, 2L) : List.of(2L);
            assertThat(ids(caller, "id from mq_rdx_" + fixture.owners())).isEqualTo(kept);
            assertThat(ids(caller, "owner_id from mq_rdx_" + fixture.rows())).isEqualTo(kept);
            return statements;
        }
    }

    static class Deletes {
        static final TableField<Owner, Owner> ROOT = TableField.root(Owner.class);
        static final ModelDelete<Owner, Row> ALL = ModelDelete.builder(ROOT)
                .primaryKey(PrimaryKey.of(ColumnField.of(Row.class, ROOT, "id", Long.class))).all().build();
    }

    @Test
    void ac_wrt_62_dry_run_reports_the_refusal_before_any_statement() {
        var check = PortabilityCheck.of(List.of(Owner.class), ModelQueryConfig.defaults())
                .targets(com.rey.modelquery.portability.Target.of(com.rey.modelquery.jpa.spi.DatabaseVendor.H2,
                        "2.5.252")).sweep(Deletes.class);
        assertThatThrownBy(check::assertPortable).isInstanceOf(AssertionError.class)
                .hasMessageContaining("REFUSED").hasMessageContaining("MQ4022")
                .hasMessageNotContaining("REFUSED_AFTER_STATEMENT");
    }

    @Test
    void ac_wrt_62_dry_run_reports_the_chunks_auto_enabled_filter_as_a_refusal() {
        var root = TableField.root(Automatic.class);
        var key = PrimaryKey.of(ColumnField.of(Row.class, root, "id", Long.class));
        var delete = ModelDelete.builder(root).primaryKey(key).all()
                .chunked(ChunkOptions.size(1).commitEachChunk()).build();
        var config = ModelQueryConfig.defaults().chunkTransactions(new ChunkedWriteTest.ResourceLocal());
        var check = PortabilityCheck.of(List.of(Automatic.class), config)
                .targets(com.rey.modelquery.portability.Target.of(com.rey.modelquery.jpa.spi.DatabaseVendor.H2,
                        "2.5.252"))
                .callOutsideTransaction("chunked", Automatic.class, x -> x.delete(delete));
        assertThatThrownBy(check::assertPortable).isInstanceOf(AssertionError.class)
                .hasMessageContaining("REFUSED MQ4022: ").hasMessageContaining("rdxAuto");
    }

    @Entity(name = "RdxSafe") @Table(name = "mq_rdx_safe")
    @SQLRestriction("deleted = false and lower(status) = 'a'")
    static class Safe {
        @Id @ColumnTransformer(read = "upper(id)") String id;
        int score;
        String status;
        boolean deleted;
        @ElementCollection @CollectionTable(name = "mq_rdx_safe_tag") Set<String> tags;
    }

    @Entity(name = "RdxSingleOnly") @Table(name = "mq_rdx_singleonly")
    @SQLRestriction("exists(select 1 from mq_rdx_tag t where t.owner_id = id)")
    static class SingleOnly extends Scored {}

    @Test
    void ac_wrt_62_safe_deletes_keep_the_providers_sql() {
        var sql = new ArrayList<String>();
        var cfg = inspected(sql).setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:restricted-safe")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        List.of(Safe.class, SingleOnly.class, Owner.class, Base.class, Sub.class, Filtered.class, Plain.class,
                Detail.class, Secondary.class).forEach(cfg::addAnnotatedClass);
        try (var sf = cfg.buildSessionFactory()) {
            sameSql(sf, sql, Safe.class, String.class);
            sameSql(sf, sql, SingleOnly.class, Long.class);
            sameSql(sf, sql, Base.class, Long.class);
            sameSql(sf, sql, Filtered.class, Long.class);
            sameSql(sf, sql, Detail.class, Long.class);
            sameSql(sf, sql, Secondary.class, Long.class);
        }
    }

    private static <E, K> void sameSql(SessionFactory sf, List<String> sql, Class<E> type, Class<K> key) {
        sf.inTransaction(em -> {
            var cb = em.getCriteriaBuilder();
            var criteria = cb.createCriteriaDelete(type);
            criteria.where(cb.equal(criteria.from(type).get("score"), 1));
            sql.clear();
            em.createQuery(criteria).executeUpdate();
            var expected = List.copyOf(sql);
            assertThat(expected).as(type.getSimpleName()).isNotEmpty();

            var root = TableField.root(type);
            var id = ColumnField.of(Row.class, root, "id", key);
            var score = ColumnField.of(Row.class, root, "score", Integer.class);
            var delete = ModelDelete.builder(root).primaryKey(PrimaryKey.of(id)).where(f -> f.eq(score, 1)).build();
            sql.clear();
            ModelQueryExecutor.create(em, type, ModelQueryConfig.defaults()).delete(delete);
            assertThat(sql).as(type.getSimpleName()).containsExactlyElementsOf(expected);
        });
    }

    @Test
    void ac_wrt_62_simple_id_read_is_absent_even_from_key_based_deletes() {
        var fixture = new Fixture<>(Transformed.class, "transformed", "itag");
        var sql = new ArrayList<String>();
        var cfg = inspected(sql).addAnnotatedClass(Transformed.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:restricted-id")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(fixture::seed);
            for (var form : List.of(Form.KEYS, Form.EXISTS, Form.CHUNKED)) {
                sql.clear();
                assertAll(fixture.check(sf, form, false));
                assertThat(sql).noneMatch(statement -> statement.toLowerCase(java.util.Locale.ROOT).contains("count("))
                        .anyMatch(statement -> statement.startsWith("delete from mq_rdx_transformed"));
                assertThat(sql.stream().filter(statement -> statement.startsWith("select ")).count())
                        .as(form.name()).isGreaterThanOrEqualTo(form == Form.KEYS ? 3 : 4);
            }
        }
    }

    @Test
    void ac_wrt_62_through_entities_removes_exactly_the_listed_owners_and_their_rows() {
        var owner = new Fixture<>(Owner.class, "owner", "tag");
        var filter = new Fixture<>(Filtered.class, "filtered", "ftag");
        var fixtures = List.of(owner, filter, new Fixture<>(Inherited.class, "inherited", "mtag"),
                new Fixture<>(Linked.class, "linked", "link"), new Fixture<>(Split.class, "split", "extra"),
                new Fixture<>(Branch.class, "branch", "leaf"), new Fixture<>(Soft.class, "soft", "stag"),
                new Fixture<>(Base.class, "base", "dtag"), new Fixture<>(Automatic.class, "automatic", "atag"),
                new Fixture<>(Transformed.class, "transformed", "itag"), new Fixture<>(Pair.class, "pair", "ptag"),
                new Fixture<>(Secondary.class, "secondary", "more"),
                new Fixture<>(SingleChild.class, "single", "single_tag"),
                new Fixture<>(Specific.class, "specific", "ttag"), new Fixture<>(Plain.class, "plain", "detail"));
        var sql = new ArrayList<String>();
        var cfg = inspected(sql).setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:restricted-delete")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        fixtures.forEach(fixture -> cfg.addAnnotatedClass(fixture.type()));
        List.of(Target.class, Leaf.class, Sub.class, Single.class, Concrete.class, Detail.class)
                .forEach(cfg::addAnnotatedClass);
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(em -> fixtures.forEach(fixture -> fixture.seed(em)));
            var checks = new ArrayList<Executable>();
            fixtures.forEach(fixture -> checks.add(fixture.check(sf, Form.SCORE, true)));
            for (var fixture : List.of(new Fixture<>(Sub.class, "base", "dtag"),
                    new Fixture<>(Leaf.class, "branch", "leaf"),
                    new Fixture<>(Single.class, "single", "single_tag"),
                    new Fixture<>(Concrete.class, "specific", "ttag"),
                    new Fixture<>(Detail.class, "plain", "detail"))) {
                checks.add(fixture.check(sf, Form.SCORE, true));
            }
            for (var fixture : fixtures) {
                var type = fixture.type();
                if (type == Owner.class || type == Linked.class || type == Split.class || type == Branch.class
                        || type == Soft.class || type == SingleChild.class || type == Specific.class) {
                    checks.add(fixture.check(sf, Form.SCORE, false, "restriction", sql));
                }
            }
            sql.clear();
            sf.inTransaction(em -> em.createQuery("select i.id from RdxInherited i", Long.class).getResultList());
            assertThat(sql).hasSize(1);
            boolean inherited = sql.get(0).contains("mq_rdx_mtag");
            checks.add(new Fixture<>(Inherited.class, "inherited", "mtag")
                    .check(sf, Form.SCORE, false, inherited ? "restriction" : null, sql));
            for (var fixture : List.of(new Fixture<>(Leaf.class, "branch", "leaf"),
                    new Fixture<>(Single.class, "single", "single_tag"),
                    new Fixture<>(Concrete.class, "specific", "ttag"))) {
                checks.add(fixture.check(sf, Form.SCORE, false, "restriction", sql));
            }
            checks.add(new Fixture<>(Sub.class, "base", "dtag")
                    .check(sf, Form.SCORE, false, "discriminator formula", sql));
            checks.add(new Fixture<>(Automatic.class, "automatic", "atag")
                    .check(sf, Form.SCORE, false, "rdxAuto", sql));
            var pair = new Fixture<>(Pair.class, "pair", "ptag");
            checks.add(pair.check(sf, Form.SCORE, false, "id read", sql));
            checks.add(pair.check(sf, Form.CHUNKED, false, "id read", sql));
            checks.add(filter.check(sf, Form.ENABLED, false, "rdxEnabled", sql));
            checks.add(filter.check(sf, Form.ENABLED, true));
            checks.add(filter.check(sf, Form.SCORE, false));
            checks.add(new Fixture<>(Base.class, "base", "dtag").check(sf, Form.SCORE, false));
            checks.add(new Fixture<>(Detail.class, "plain", "detail").check(sf, Form.SCORE, false));
            checks.add(new Fixture<>(Secondary.class, "secondary", "more").check(sf, Form.SCORE, false));
            checks.add(owner.check(sf, Form.RETURNING, false));
            // The committed delete must run last, after every rollback on this owner.
            for (var form : List.of(Form.ALL, Form.KEYS, Form.EXISTS, Form.CHUNKED, Form.LOCKED, Form.COMMIT)) {
                checks.add(owner.check(sf, form, false, "restriction", sql));
                checks.add(owner.check(sf, form, true));
            }
            assertAll(checks);
        }
    }
}
