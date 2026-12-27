package com.rey.modelquery.tck.wrt;

import static com.rey.modelquery.jpa.spi.DatabaseVendor.H2;
import static com.rey.modelquery.jpa.spi.DatabaseVendor.MARIADB;
import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.FilterOperator;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.portability.CallRecorder;
import com.rey.modelquery.portability.PortabilityCheck;
import com.rey.modelquery.portability.Target;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.wrt.ReturningDeleteTest.Album;
import com.rey.modelquery.tck.wrt.ReturningDeleteTest.Author;
import com.rey.modelquery.tck.wrt.ReturningDeleteTest.Book;
import com.rey.modelquery.tck.wrt.ReturningDeleteTest.Box;
import com.rey.modelquery.tck.wrt.ReturningDeleteTest.Edition;
import com.rey.modelquery.tck.wrt.ReturningDeleteTest.Shelf;
import com.rey.modelquery.tck.wrt.ReturningDeleteTest.Store;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ConstraintMode;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToMany;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.Formula;
import org.hibernate.annotations.JoinFormula;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/** Hibernate can clean the collection before evaluating the same condition on the owner (D-427). */
class OwnCollectionDeleteTest {
    record Row(Long id) {}

    private static final TableField<Card, Card> CARDS = TableField.root(Card.class);
    private static final ColumnField<Row, Card, Long> ID = id(CARDS);
    private static final ColumnField<Row, Card, Integer> SCORE =
            ColumnField.of(Row.class, CARDS, "score", Integer.class);
    private static final TableField<Card, String> TAGS = TableField.join(CARDS, "tags", INNER);
    private static final ColumnField<Row, String, String> TAG = ColumnField.element(Row.class, TAGS, String.class);
    private static final UnaryOperator<Filters<Row>> HIT = f -> f.exists(TAGS, g -> g.eq(TAG, "hit"));
    private static final FilterOperator<Long, String> WITH_TAG = FilterOperator.of("withTag", String.class,
            (ctx, left, right) -> {
                var sub = ctx.cb().createQuery().subquery(Long.class);
                var card = sub.from(Card.class);
                sub.select(card.get("id")).where(ctx.cb().equal(card.join("tags"), right));
                return left.in(sub);
            });
    private static final String HITS = "id in (select owner_id from mq_ocd_tag where label = 'hit')";
    private static final String HAS_TAG = "id in (select owner_id from mq_ocd_tag)";
    private static final Rows CARDS_AND_TAGS = new Rows("mq_ocd_card", "owner_id", "mq_ocd_tag", "mq_ocd_note");

    private static <E> ColumnField<Row, E, Long> id(TableField<?, E> table) {
        return ColumnField.of(Row.class, table, "id", Long.class);
    }

    static class Deletes {
        static final ModelDelete<Card, Row> MATCHING = ModelDelete.builder(CARDS).primaryKey(PrimaryKey.of(ID))
                .where(f -> HIT.apply(f).gt(SCORE, 1).gt(ID, 1L)).build();
        static final ModelDelete<Card, Row> DIRECT = ModelDelete.builder(CARDS).primaryKey(PrimaryKey.of(ID))
                .where(f -> f.gt(ID, 1L)).build();
    }

    @Test
    void ac_wrt_61_replay_and_sweep_show_the_key_select_and_the_delete_on_placeholder_keys() {
        var recorder = CallRecorder.create();
        var config = ModelQueryConfig.defaults();
        try (var sf = factory(TckDatabases.get(TckTarget.h2()))) {
            sf.inTransaction(em -> {
                var executor = ModelQueryExecutor.create(em, Card.class, config);
                recorder.wrap(Card.class, executor, em).delete(Deletes.MATCHING);
            });
        }
        var check = PortabilityCheck.of(List.of(Card.class), config).targets(Target.of(H2, "2.5.252"))
                .call("empty", Card.class, executor -> null).replay(recorder.calls()).sweep(Deletes.class);
        // The empty call makes the check print the report, including its reached statements.
        var report = catchThrowableOfType(check::assertPortable, AssertionError.class);
        assertThat(report).isNotNull();
        var lines = report.getMessage().lines().toList();
        for (String site : List.of("Deletes.MATCHING delete", ":\\d+ delete")) {
            assertThat(lines).filteredOn(line -> line.matches(".*" + site + " .*")).satisfiesExactly(
                    keys -> assertThat(keys).contains("[keys]", "REACHED (first statement only)", "select",
                            "mq_ocd_tag", "score"),
                    delete -> assertThat(delete).contains("[delete by keys]", "REACHED (first statement only)",
                            "delete from mq_ocd_", "id>?", "score>?")
                            .containsPattern("id in *\\(\\?,\\?\\)").doesNotContain("exists"));
        }
        assertThat(lines).filteredOn(line -> line.contains("Deletes.DIRECT delete")).singleElement()
                .asString().contains("REACHED delete").doesNotContain("first statement only");
    }

    static class FormulaDeletes {
        private static final TableField<Counted, Counted> ROOT = TableField.root(Counted.class);
        static final ModelDelete<Counted, Row> MATCHING = ModelDelete.builder(ROOT).primaryKey(PrimaryKey.of(id(ROOT)))
                .where(f -> f.gt(ColumnField.of(Row.class, ROOT, "tagCount", Integer.class), 0)).build();
    }

    @Test
    void ac_wrt_61_replay_and_sweep_keep_the_formula_only_on_the_key_select() {
        var recorder = CallRecorder.create();
        var config = ModelQueryConfig.defaults();
        try (var sf = planFactory(TckDatabases.get(TckTarget.h2()), new ArrayList<>())) {
            sf.inTransaction(em -> {
                var executor = ModelQueryExecutor.create(em, Counted.class, config);
                recorder.wrap(Counted.class, executor, em).delete(FormulaDeletes.MATCHING);
            });
        }
        var check = PortabilityCheck.of(List.of(Counted.class), config).targets(Target.of(MARIADB, "11.4"))
                .call("empty", Counted.class, executor -> null).replay(recorder.calls()).sweep(FormulaDeletes.class);
        var report = catchThrowableOfType(check::assertPortable, AssertionError.class);
        assertThat(report).isNotNull();
        var lines = report.getMessage().lines().toList();
        for (String site : List.of("FormulaDeletes.MATCHING delete", ":\\d+ delete")) {
            assertThat(lines).filteredOn(line -> line.matches(".*" + site + " .*")).satisfiesExactly(
                    keys -> assertThat(keys).contains("[keys]", "REACHED", "count(*)", "mq_ocd_formula_tag"),
                    delete -> assertThat(delete).contains("[delete by keys]", "REACHED", "mq_ocd_formula")
                            .doesNotContain("count(*)"));
        }
    }

    @Test
    void ac_wrt_61_unchunked_writes_choose_all_keys_before_changing_a_peer() {
        try (var sf = factory(TckDatabases.get(TckTarget.h2()))) {
            // Each owner has its only peer in the other four-key round, except the last owner.
            sf.inTransaction(em -> {
                sql(em, "insert into mq_ocd_card (id, score) values "
                        + "(1,1),(2,2),(3,3),(4,4),(5,1),(6,2),(7,3),(8,4),(9,9)");
                sql(em, "insert into mq_ocd_tag (owner_id, label) values (1,'a'),(5,'b'),(8,'c'),(9,'d')");
            });
            UnaryOperator<Filters<Row>> peers = f -> f.exists(SubSelect.of(ID), (g, outer) ->
                    g.compare(SCORE, Op.EQ, outer.column(SCORE)).compare(ID, Op.NE, outer.column(ID)));
            String matches = "exists (select 1 from mq_ocd_card peer where peer.score = mq_ocd_card.score"
                    + " and peer.id <> mq_ocd_card.id)";
            var keys = List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 9L, 1L);
            String keyed = matches + " and id in (1,2,3,4,5,6,7,9)";
            var delete = ModelDelete.builder(CARDS).primaryKey(PrimaryKey.of(ID));
            var update = ModelUpdate.builder(CARDS).primaryKey(PrimaryKey.of(ID)).set(SCORE, 99);
            assertAll(
                    rollback(sf, "delete", em -> CARDS_AND_TAGS.check(em, matches,
                            () -> smallRounds(em).delete(delete.where(peers).build()))),
                    rollback(sf, "whereKeys delete", em -> CARDS_AND_TAGS.check(em, keyed,
                            () -> smallRounds(em).delete(delete.whereKeys(keys).where(peers).build()))),
                    rollback(sf, "update", em -> checkScores(em, matches, update.where(peers).build())),
                    rollback(sf, "whereKeys update", em ->
                            checkScores(em, keyed, update.whereKeys(keys).where(peers).build())),
                    rollback(sf, "chunked delete", em -> CARDS_AND_TAGS.check(em, matches + " and id <= 4",
                            () -> smallRounds(em).delete(delete.where(peers)
                                    .chunked(ChunkOptions.size(4)).build()))));
        }
    }

    @Entity(name = "OcdBinary") @Table(name = "mq_ocd_binary")
    static class Binary {
        @Id byte[] id;
        Integer score;
    }

    record TenantKey(Integer tenant, byte[] id) implements Serializable {}

    @Entity(name = "OcdTenantBinary") @Table(name = "mq_ocd_tenant_binary") @IdClass(TenantKey.class)
    static class TenantBinary {
        @Id Integer tenant;
        @Id byte[] id;
        Integer score;
    }

    @Test
    void ac_wrt_61_binary_keys_in_different_runs_change_the_row_once() {
        var cfg = new Configuration().addAnnotatedClass(Binary.class).addAnnotatedClass(TenantBinary.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:binary-keys")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(em -> {
                sql(em, "insert into mq_ocd_binary (id, score) values "
                        + "(X'01',1),(X'02',1),(X'03',1),(X'04',1),(X'05',1)");
                sql(em, "insert into mq_ocd_tenant_binary (tenant, id, score) select 7, id, score from mq_ocd_binary");
                sql(em, "insert into mq_ocd_tenant_binary (tenant, id, score) values (8,X'01',1)");
            });
            var keys = List.of(new byte[] {1}, new byte[] {2}, new byte[] {3}, new byte[] {4},
                    new byte[] {1}, new byte[] {5});
            var pairs = new ArrayList<>(keys.stream().map(key -> List.<Object>of(7, key)).toList());
            pairs.add(List.of(8, new byte[] {1}));
            var root = TableField.root(Binary.class);
            var id = ColumnField.of(Row.class, root, "id", byte[].class);
            var pair = TableField.root(TenantBinary.class);
            var tenant = ColumnField.of(Row.class, pair, "tenant", Integer.class);
            var part = ColumnField.of(Row.class, pair, "id", byte[].class);
            assertAll(binaryKeys(sf, "mq_ocd_binary", root, id, PrimaryKey.of(id), keys),
                    binaryKeys(sf, "mq_ocd_tenant_binary", pair, part, PrimaryKey.composite(tenant, part), pairs));
        }
    }

    private static <E, K> Executable binaryKeys(SessionFactory sf, String table, TableField<E, E> root,
            ColumnField<Row, E, byte[]> id, PrimaryKey<Row, K> key, List<K> keys) {
        var score = ColumnField.of(Row.class, root, "score", Integer.class);
        var change = ModelUpdate.builder(root).primaryKey(key).setExpression(score, (stored, cb) -> cb.sum(stored, 1))
                .whereKeys(keys).where(f -> f.in(id, SubSelect.of(id).where(g -> g.eq(score, 1)))).build();
        return rollback(sf, table, em -> {
            var before = ids(em, "score + 1 from " + table + " where score = 1");
            assertThat(before).hasSize(keys.size() - 1);
            long written = ModelQueryExecutor.create(em, change.rootEntity(), BulkWriteTest.SEVEN_KEYS).update(change);
            var after = ids(em, "score from " + table);
            assertAll(() -> assertThat(written).isEqualTo(before.size()), () -> assertThat(after).isEqualTo(before));
        });
    }

    @Entity(name = "OcdAlias") @Table(name = "mq_ocd_alias")
    static class Alias {
        @Id String id;
        Integer score;
        @Version Integer revision;
    }

    @Test
    void ac_wrt_61_database_equal_keys_in_different_runs_change_the_row_once() {
        var cfg = new Configuration().addAnnotatedClass(Alias.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:alias-keys;IGNORECASE=TRUE")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(em -> sql(em, "insert into mq_ocd_alias (id, score, revision) values "
                    + "('a',1,0),('b',1,0),('c',1,0),('d',1,0),('e',1,0)"));
            var root = TableField.root(Alias.class);
            var key = ColumnField.of(Row.class, root, "id", String.class);
            var score = ColumnField.of(Row.class, root, "score", Integer.class);
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(key))
                    .setExpression(score, (stored, cb) -> cb.sum(stored, 1));
            UnaryOperator<Filters<Row>> matches = f -> f.in(key, SubSelect.of(key).where(g -> g.eq(score, 1)));
            assertAll(rollback(sf, "whereKeys", em -> {
                var change = update.whereKeys(List.of("a", "b", "c", "d", "A", "e")).where(matches).build();
                checkAliases(em, change, "id in ('a','b','c','d','A','e')");
            }), rollback(sf, "expectVersion", em -> {
                var change = update.whereKey("A").where(matches).expectVersion(0).build();
                checkAliases(em, change, "id = 'A'");
            }));
        }
    }

    private static void checkAliases(EntityManager em, ModelUpdate<Alias, Row> change, String condition) {
        var before = em.createNativeQuery("select id from mq_ocd_alias where " + condition
                + " and score = 1 and revision = 0 order by id").getResultList();
        assertThat(before).isNotEmpty();
        long written = ModelQueryExecutor.create(em, Alias.class, BulkWriteTest.SEVEN_KEYS).update(change);
        var after = em.createNativeQuery("select id from mq_ocd_alias where score = 2 and revision = 1 order by id")
                .getResultList();
        assertAll(() -> assertThat(after).isEqualTo(before), () -> assertThat(written).isEqualTo(before.size()));
    }

    private static ModelQueryExecutor<Card> smallRounds(EntityManager em) {
        return ModelQueryExecutor.create(em, Card.class, BulkWriteTest.SEVEN_KEYS);
    }

    private static void checkScores(EntityManager em, String condition, ModelUpdate<Card, Row> update) {
        var chosen = ids(em, "id from mq_ocd_card where " + condition);
        long count = smallRounds(em).update(update);
        assertThat(ids(em, "id from mq_ocd_card where score = 99")).isEqualTo(chosen);
        assertThat(count).isEqualTo(chosen.size());
    }

    @TckTest
    void ac_wrt_61_plain_score_is_direct_and_is_checked_again_on_selected_keys(TckDatabase db) {
        var statements = new ArrayList<String>();
        var cfg = new Configuration().addAnnotatedClass(Card.class);
        cfg.getProperties().put(AvailableSettings.STATEMENT_INSPECTOR, (StatementInspector) sql -> {
            statements.add(sql);
            return sql;
        });
        try (var sf = build(cfg, db)) {
            sf.inTransaction(em -> {
                sql(em, "insert into mq_ocd_card (id, score) values (1,1),(2,2)");
                sql(em, "insert into mq_ocd_tag (owner_id, label) values (1,'hit'),(2,'hit')");
            });
            var builder = ModelDelete.builder(CARDS).primaryKey(PrimaryKey.of(ID));
            var plain = builder.where(f -> f.gt(SCORE, 1));
            var direct = new ArrayList<String>();
            assertAll(rollback(sf, "criteria", em -> {
                var cb = em.getCriteriaBuilder();
                var delete = cb.createCriteriaDelete(Card.class);
                delete.where(cb.gt(delete.from(Card.class).get("score"), 1));
                statements.clear();
                assertThat(em.createQuery(delete).executeUpdate()).isOne();
                direct.addAll(statements);
                assertThat(direct).isNotEmpty().allMatch(sql -> sql.startsWith("delete "));
            }), rollback(sf, "plain", em -> CARDS_AND_TAGS.check(em, "score > 1", () -> {
                statements.clear();
                var executor = ModelQueryExecutor.create(em, Card.class, ModelQueryConfig.defaults());
                long count = executor.delete(plain.build());
                assertThat(statements).isEqualTo(direct);
                return count;
            })), rechecked(sf, statements, "chunk", plain.chunked(ChunkOptions.size(1)).build()),
                    rechecked(sf, statements, "key-first", Deletes.MATCHING));
        }
    }

    private static Executable rechecked(SessionFactory sf, List<String> statements, String name,
            ModelDelete<Card, Row> delete) {
        return rollback(sf, name, em -> CARDS_AND_TAGS.check(em, "score > 1", () -> {
            statements.clear();
            long count = ModelQueryExecutor.create(em, Card.class, ModelQueryConfig.defaults()).delete(delete);
            assertThat(statements).first().asString().startsWith("select ");
            assertThat(statements).filteredOn(sql -> sql.startsWith("delete ")).isNotEmpty()
                    .allSatisfy(sql -> assertThat(sql).contains("score"));
            return count;
        }));
    }

    public static class Functions {
        public static long tagCount(Connection connection, long id) throws SQLException {
            try (var query = connection.prepareStatement("select count(*) from mq_ocd_tag where owner_id = ?")) {
                query.setLong(1, id);
                try (var rows = query.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        }
    }

    @Test
    void ac_wrt_61_function_reading_tags_runs_only_when_choosing_keys() {
        var cfg = new Configuration().addAnnotatedClass(Card.class)
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:function-tags;INIT="
                        + "CREATE ALIAS IF NOT EXISTS TAG_COUNT FOR '" + Functions.class.getName() + ".tagCount'")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(em -> {
                sql(em, "insert into mq_ocd_card (id, score) values (1,1),(2,1)");
                sql(em, "insert into mq_ocd_tag (owner_id, label) values (1,'hit')");
            });
            var count = Expr.function("TAG_COUNT", Long.class, ID);
            assertAll(check(sf, "left", HAS_TAG, f -> f.gt(count, 0L)),
                    check(sf, "right", HAS_TAG, f -> f.compare(ID, Op.EQ, Expr.coalesce(count, 0L))),
                    check(sf, "nested", HAS_TAG, f -> f.not(g -> g.or(
                            a -> a.eq(ID, 3L), b -> b.eq(Expr.plus(count, 1L), 1L)))));
        }
    }

    @TckTest
    void ac_wrt_61_collection_cleanup_cannot_change_the_matching_owners(TckDatabase db) {
        try (var sf = factory(db)) {
            sf.inTransaction(em -> {
                sql(em, "insert into mq_ocd_card (id, score) values (1,1),(2,2),(3,3),(4,4)");
                sql(em, "update mq_ocd_card set peer_id = id where id <> 3");
                sql(em, "insert into mq_ocd_tag (owner_id, label) values (1,'hit'),(1,'extra'),(2,'miss'),(4,'hit')");
                sql(em, "insert into mq_ocd_note (owner_id, label) values (1,'a'),(2,'b'),(3,'c'),(4,'d')");
            });
            var builder = ModelDelete.builder(CARDS).primaryKey(PrimaryKey.of(ID));
            var matching = builder.where(HIT);
            TableField<Card, Card> peer = TableField.join(CARDS, "peer", LEFT);
            TableField<Card, String> peerTags = TableField.join(peer, "tags", INNER);
            var peerTag = ColumnField.element(Row.class, peerTags, String.class);
            var one = ChunkOptions.size(1);
            assertAll(db.target().displayName(),
                    check(sf, "exists", HITS, HIT),
                    check(sf, "not", "not (" + HITS + ")", f -> f.not(HIT)),
                    check(sf, "and", HAS_TAG + " and not (" + HITS + ")",
                            f -> f.notExists(TAGS, g -> g.eq(TAG, "hit")).exists(TAGS)),
                    check(sf, "or", "score = 3 or " + HITS, f -> f.or(g -> g.eq(SCORE, 3), HIT)),
                    check(sf, "root", "score > 1 and " + HITS, f -> HIT.apply(f).gt(SCORE, 1)),
                    check(sf, "nested", HITS, f -> f.exists(TAGS, g -> g.exists(TAGS, h -> h.eq(TAG, "hit")))),
                    check(sf, "left", "peer_id in (select owner_id from mq_ocd_tag where label = 'hit')",
                            f -> f.isNotNull(id(peer)).exists(peerTags, g -> g.eq(peerTag, "hit"))),
                    check(sf, "empty", "not (" + HAS_TAG + ")",
                            f -> f.add((ctx, cb) -> cb.isEmpty(CARDS.resolve(ctx).<Set<String>>get("tags")))),
                    check(sf, "member", HITS,
                            f -> f.add((ctx, cb) -> cb.isMember("hit", CARDS.resolve(ctx).get("tags")))),
                    check(sf, "size", HAS_TAG,
                            f -> f.add((ctx, cb) -> cb.gt(cb.size(CARDS.resolve(ctx).<Set<String>>get("tags")), 0))),
                    check(sf, "custom", HITS, f -> f.add((ctx, cb) -> {
                        var sub = cb.createQuery().subquery(Long.class);
                        var card = sub.from(Card.class);
                        sub.select(card.get("id")).where(cb.equal(card.join("tags"), "hit"));
                        return ID.path(ctx).in(sub);
                    })),
                    check(sf, "operator", HITS, f -> f.op(WITH_TAG, ID, "hit")),
                    check(sf, "isolated", HITS, f -> f.isolated("withTag", CARDS,
                            (root, cb) -> cb.isMember("hit", root.get("tags")))),
                    check(sf, "keys", HITS + " and id in (1,2)", builder.whereKeys(List.of(1L, 2L)).where(HIT).build()),
                    check(sf, "chunk", HITS, matching.chunked(one).build()),
                    check(sf, "lock", HITS, matching.chunked(one.lockKeys()).build()),
                    check(sf, "resume", HITS + " and id > 1", matching.chunked(one, 1L).build()),
                    check(sf, "entity", HITS, matching.throughEntities().build()),
                    rollback(sf, "returning", em -> {
                        var query = ModelQuery.builder(CARDS, r -> new Row(r.get(ID)))
                                .select(SelectSet.of(ID)).primaryKey(PrimaryKey.of(ID)).build();
                        var executor = ModelQueryExecutor.create(em, Card.class, ModelQueryConfig.defaults());
                        var stats = sf.getStatistics();
                        stats.clear();
                        assertThatThrownBy(() -> executor.deleteReturning(matching.build(), query))
                                .isInstanceOfSatisfying(ModelQueryExecutionException.class,
                                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ4011));
                        assertThat(stats.getPrepareStatementCount()).isZero();
                    }),
                    rollback(sf, "update", em -> {
                        var chosen = ids(em, "id from mq_ocd_card where " + HITS);
                        var update = ModelUpdate.builder(CARDS).primaryKey(PrimaryKey.of(ID)).set(SCORE, 9)
                                .where(HIT).build();
                        var executor = ModelQueryExecutor.create(em, Card.class, ModelQueryConfig.defaults());
                        assertThat(executor.update(update)).isEqualTo(chosen.size());
                        assertThat(ids(em, "id from mq_ocd_card where score = 9")).isEqualTo(chosen);
                        assertThat(ids(em, "id from mq_ocd_card where " + HITS)).isEqualTo(chosen);
                    }),
                    () -> {
                        try (var em = sf.openSession()) {
                            var transactions = new ChunkedWriteTest.ResourceLocal();
                            var config = ModelQueryConfig.defaults().chunkTransactions(transactions);
                            var executor = ModelQueryExecutor.create(em, Card.class, config);
                            var delete = matching.chunked(one.commitEachChunk()).build();
                            CARDS_AND_TAGS.check(em, HITS, () -> executor.delete(delete));
                        }
                    });
        }
    }

    private static Executable check(SessionFactory sf, String name, String condition,
            UnaryOperator<Filters<Row>> where) {
        return check(sf, name, condition,
                ModelDelete.builder(CARDS).primaryKey(PrimaryKey.of(ID)).where(where).build());
    }

    private static Executable check(SessionFactory sf, String name, String condition, ModelDelete<Card, Row> delete) {
        return rollback(sf, name, em -> CARDS_AND_TAGS.check(em, condition,
                () -> ModelQueryExecutor.create(em, Card.class, ModelQueryConfig.defaults()).delete(delete)));
    }

    private static Executable rollback(SessionFactory sf, String name, Consumer<EntityManager> test) {
        return () -> {
            try (var em = sf.openSession()) {
                var transaction = em.beginTransaction();
                try {
                    test.accept(em);
                } catch (RuntimeException | AssertionError failure) {
                    throw new AssertionError(name + ": " + failure.getMessage(), failure);
                } finally {
                    transaction.rollback();
                }
            }
        };
    }

    private record Rows(String table, String owner, String... collections) {
        void check(EntityManager em, String condition, LongSupplier delete) {
            var before = ids(em, "id from " + table);
            var chosen = ids(em, "id from " + table + " where " + condition);
            assertThat(chosen).isNotEmpty().hasSizeLessThan(before.size());
            var kept = before.stream().filter(id -> !chosen.contains(id)).toList();
            var links = List.of(collections).stream().map(t -> owner + " from " + t).toList();
            var expected = links.stream().map(q -> ids(em, q).stream().filter(kept::contains).toList()).toList();
            long count = delete.getAsLong();
            var owners = ids(em, "id from " + table);
            var actual = links.stream().map(q -> ids(em, q)).toList();
            assertAll("chosen " + chosen + ", deleted " + count + ", left " + owners + ", links " + actual,
                    () -> assertThat(count).isEqualTo(chosen.size()),
                    () -> assertThat(owners).isEqualTo(kept),
                    () -> assertThat(actual).isEqualTo(expected));
        }
    }

    private static List<Long> ids(EntityManager em, String projection) {
        List<?> results = em.createNativeQuery("select " + projection + " order by 1").getResultList();
        return results.stream().map(value -> ((Number) value).longValue()).toList();
    }

    private static void sql(EntityManager em, String statement) {
        em.createNativeQuery(statement).executeUpdate();
    }

    @TckTest
    void ac_wrt_61_join_tables_and_embedded_collections(TckDatabase db) {
        try (var sf = factory(db)) {
            sf.inTransaction(em -> {
                for (String name : List.of("edition", "author", "store", "shelf", "album", "box")) {
                    sql(em, "insert into mq_" + name + " (id, score) values (1,1),(2,2),(3,3)");
                }
                sql(em, "insert into mq_credit (editions_id, authors_id) values (1,2),(2,3)");
                sql(em, "insert into mq_store_shelf (store_id, shelf_id) "
                        + "values (1,2),(2,3)");
                sql(em, "insert into mq_artist (album_id, artists) "
                        + "values (1,'hit'),(2,'miss')");
                sql(em, "insert into mq_liner_line (box_id, label) "
                        + "values (1,'hit'),(2,'miss')");
            });
            var editions = TableField.root(Edition.class);
            var authors = TableField.root(Author.class);
            TableField<Edition, Author> writers = TableField.join(editions, "authors", INNER);
            TableField<Author, Edition> works = TableField.join(authors, "editions", INNER);
            var stores = TableField.root(Store.class);
            TableField<Store, Shelf> shelves = TableField.join(stores, "shelves", INNER);
            var albums = TableField.root(Album.class);
            var boxes = TableField.root(Box.class);
            var sleeve = TableField.join(boxes, "sleeve", INNER);
            var books = new Rows("mq_edition", "editions_id", "mq_credit");
            String written = "id in (select editions_id from mq_credit where authors_id = 2)";
            var writer = SubSelect.of(id(authors)).where(g -> g.eq(id(authors), 2L));
            assertAll(db.target().displayName(),
                    mapping(sf, "owner", Edition.class, books, written,
                            f -> f.exists(writers, g -> g.eq(id(writers), 2L))),
                    mapping(sf, "inverse", Author.class, new Rows("mq_author", "authors_id", "mq_credit"),
                            "id in (select authors_id from mq_credit where editions_id = 1)",
                            f -> f.exists(works, g -> g.eq(id(works), 1L))),
                    mapping(sf, "subselect", Edition.class, books, written, f -> f.exists(writer,
                            (g, outer) -> g.exists(works, h ->
                                    h.compare(id(works), Op.EQ, outer.column(id(editions)))))),
                    mapping(sf, "one-to-many", Store.class,
                            new Rows("mq_store", "store_id", "mq_store_shelf"),
                            "id in (select store_id from mq_store_shelf where shelf_id = 2)",
                            f -> f.exists(shelves, g -> g.eq(id(shelves), 2L))),
                    tags(sf, Album.class, TableField.join(albums, "credits", INNER), "artists", "artists",
                            "mq_album", "album_id", "mq_artist"),
                    tags(sf, Box.class, TableField.join(sleeve, "liner", INNER), "lines", "label",
                            "mq_box", "box_id", "mq_liner_line"));
        }
    }

    @TckTest
    void ac_wrt_61_inheritance_and_composite_ids(TckDatabase db) {
        try (var sf = factory(db)) {
            sf.inTransaction(em -> {
                sql(em, "insert into mq_ocd_single (id, dtype) values (1,'OcdLeaf'),(2,'OcdLeaf'),(3,'OcdLeaf')");
                sql(em, "insert into mq_ocd_joined (id) values (1),(2),(3)");
                sql(em, "insert into mq_ocd_part (id) values (1),(2),(3)");
                for (String name : List.of("single", "leaf", "joined", "part")) {
                    sql(em, "insert into mq_ocd_" + name + "_tag (owner_id, tags) "
                        + "values (1,'hit'),(2,'miss')");
                }
                sql(em, "insert into mq_ocd_pair (id, tenant) values (1,5),(2,5),(3,6)");
                sql(em, "insert into mq_ocd_pair_tag (owner_id, tenant, tags) values (1,5,'hit'),(2,5,'miss')");
            });
            var pairs = TableField.root(Pair.class);
            var tenant = ColumnField.of(Row.class, pairs, "tenant", Long.class);
            TableField<Pair, String> labels = TableField.join(pairs, "tags", INNER);
            var label = ColumnField.element(Row.class, labels, String.class);
            var delete = ModelDelete.builder(pairs).primaryKey(PrimaryKey.composite(tenant, id(pairs)))
                    .where(f -> f.exists(labels, g -> g.eq(label, "hit"))).build();
            assertAll(db.target().displayName(),
                    hierarchy(sf, Single.class, "single", "leaf", "baseTags"),
                    hierarchy(sf, Leaf.class, "single", "leaf", "leafTags"),
                    hierarchy(sf, Joined.class, "joined", "part", "baseTags"),
                    hierarchy(sf, Part.class, "joined", "part", "leafTags"),
                    rollback(sf, "composite", em -> {
                        var rows = new Rows("mq_ocd_pair", "owner_id", "mq_ocd_pair_tag");
                        rows.check(em, "exists (select 1 from mq_ocd_pair_tag t where t.owner_id = mq_ocd_pair.id"
                                        + " and t.tenant = mq_ocd_pair.tenant and t.tags = 'hit')",
                                () -> ModelQueryExecutor.create(em, Pair.class, ModelQueryConfig.defaults())
                                        .delete(delete));
                    }));
        }
    }

    private static <E> Executable hierarchy(SessionFactory sf, Class<E> type, String parent, String child,
            String attr) {
        String base = "mq_ocd_" + parent;
        String leaf = "mq_ocd_" + child;
        var rows = new Rows(base, "owner_id", base + "_tag", leaf + "_tag");
        String read = attr.equals("baseTags") ? base : leaf;
        return mapping(sf, type.getSimpleName(), type, rows,
                "id in (select owner_id from " + read + "_tag where tags = 'hit')",
                hit(TableField.join(TableField.root(type), attr, INNER)));
    }

    private static <E> Executable tags(SessionFactory sf, Class<E> type, TableField<?, ?> parent, String attr,
            String column, String table, String key, String collection) {
        return mapping(sf, type.getSimpleName(), type, new Rows(table, key, collection),
                "id in (select " + key + " from " + collection + " where " + column + " = 'hit')",
                hit(TableField.join(parent, attr, INNER)));
    }

    private static UnaryOperator<Filters<Row>> hit(TableField<?, String> table) {
        var value = ColumnField.element(Row.class, table, String.class);
        return f -> f.exists(table, g -> g.eq(value, "hit"));
    }

    private static <E> Executable mapping(SessionFactory sf, String name, Class<E> type, Rows rows, String condition,
            UnaryOperator<Filters<Row>> filter) {
        var root = TableField.root(type);
        var delete = ModelDelete.builder(root).primaryKey(PrimaryKey.of(id(root))).where(filter).build();
        return rollback(sf, name, em -> rows.check(em, condition,
                () -> ModelQueryExecutor.create(em, type, ModelQueryConfig.defaults()).delete(delete)));
    }

    @TckTest
    void ac_wrt_61_delete_plan_includes_child_join_generic_embedded_and_other_entity_tables(TckDatabase db) {
        var statements = new ArrayList<String>();
        try (var sf = planFactory(db, statements)) {
            sf.inTransaction(em -> {
                for (String name : List.of("parent", "generic", "base", "second")) {
                    sql(em, "insert into mq_ocd_" + name + " (id) values (1),(2)");
                }
                sql(em, "insert into mq_ocd_child (id) values (7)");
                sql(em, "insert into mq_ocd_link (child_id, parent_id) values (7,1)");
                sql(em, "insert into mq_ocd_generic_tag (owner_id, label) values (1,'hit')");
                for (String name : List.of("detail", "extra")) {
                    sql(em, "insert into mq_ocd_" + name + " (id, score) values (1,5),(2,6)");
                }
                sql(em, "insert into mq_ocd_concrete (id, score) values (1,5),(3,6)");
                sql(em, "insert into mq_ocd_sub (id, score) values (2,5)");
            });
            var parent = TableField.root(Parent.class);
            var generic = TableField.root(GenericOwner.class);
            var base = TableField.root(Base.class);
            var detail = TableField.root(Detail.class);
            var second = TableField.root(Second.class);
            var children = TableField.join(parent, "children", INNER);
            var details = SubSelect.of(id(detail))
                    .where(f -> f.eq(ColumnField.of(Row.class, detail, "score", Integer.class), 5));
            var extras = SubSelect.of(id(second))
                    .where(f -> f.eq(ColumnField.of(Row.class, second, "score", Integer.class), 5));
            var joined = new Rows("mq_ocd_base", "id", "mq_ocd_detail");
            var secondary = new Rows("mq_ocd_second", "id", "mq_ocd_extra");
            String selected = "id in (select id from mq_ocd_detail where score = 5)";
            assertAll(db.target().displayName(),
                    mapping(sf, "child join table", Parent.class, new Rows("mq_ocd_parent", "parent_id", "mq_ocd_link"),
                            "id in (select parent_id from mq_ocd_link)", f -> f.exists(children)),
                    mapping(sf, "generic embedded", GenericOwner.class,
                            new Rows("mq_ocd_generic", "owner_id", "mq_ocd_generic_tag"),
                            "id in (select owner_id from mq_ocd_generic_tag where label = 'hit')",
                            f -> f.add((ctx, cb) -> cb.isMember("hit",
                                    generic.resolve(ctx).get("part").<Set<String>>get("tags")))),
                    mapping(sf, "joined base", Base.class, joined, selected, f -> f.in(id(base), details)),
                    mapping(sf, "joined leaf", Detail.class, joined, selected, f -> f.in(id(detail), details)),
                    mapping(sf, "secondary", Second.class, secondary,
                            "id in (select id from mq_ocd_extra where score = 5)", f -> f.in(id(second), extras)),
                    concrete(sf, statements));
        }
    }

    @Test
    void ac_wrt_61_independent_filters_and_single_table_deletes_skip_key_selection() {
        var statements = new ArrayList<String>();
        try (var sf = planFactory(TckDatabases.get(TckTarget.h2()), statements)) {
            sf.inTransaction(em -> {
                for (String name : List.of("base", "second", "plain")) {
                    sql(em, "insert into mq_ocd_" + name + " (id) values (1),(2)");
                }
                for (String name : List.of("detail", "extra")) {
                    sql(em, "insert into mq_ocd_" + name + " (id, score) values (1,5),(2,6)");
                }
            });
            var base = TableField.root(Base.class);
            var second = TableField.root(Second.class);
            var plain = TableField.root(Plain.class);
            var detail = TableField.root(Detail.class);
            var details = SubSelect.of(id(detail))
                    .where(f -> f.eq(ColumnField.of(Row.class, detail, "score", Integer.class), 5));
            assertAll(
                    direct(sf, statements, Base.class, new Rows("mq_ocd_base", "id", "mq_ocd_detail"),
                            "id = 1", f -> f.eq(id(base), 1L)),
                    direct(sf, statements, Second.class, new Rows("mq_ocd_second", "id", "mq_ocd_extra"),
                            "id = 1", f -> f.eq(id(second), 1L)),
                    direct(sf, statements, Plain.class, new Rows("mq_ocd_plain", "id"),
                            "id in (select id from mq_ocd_detail where score = 5)", f -> f.in(id(plain), details)));
        }
    }

    private static Executable concrete(SessionFactory sf, List<String> statements) {
        var root = TableField.root(Concrete.class);
        var score = ColumnField.of(Row.class, root, "score", Integer.class);
        var key = id(root);
        var delete = ModelDelete.builder(root).primaryKey(PrimaryKey.of(key)).where(f ->
                f.exists(SubSelect.of(key), (g, outer) ->
                        g.compare(score, Op.EQ, outer.column(score)).compare(key, Op.NE, outer.column(key)))).build();
        String union = "(select id, score from mq_ocd_concrete union all select id, score from mq_ocd_sub)";
        var rows = new Rows(union + " owners", "id", "mq_ocd_concrete", "mq_ocd_sub");
        return rollback(sf, "table per class", em -> rows.check(em, "exists (select 1 from " + union
                + " peer where peer.score = owners.score and peer.id <> owners.id)", () -> {
            statements.clear();
            long count = ModelQueryExecutor.create(em, Concrete.class, ModelQueryConfig.defaults()).delete(delete);
            assertThat(statements).first().asString().startsWith("select ");
            return count;
        }));
    }

    private static <E> Executable direct(SessionFactory sf, List<String> statements, Class<E> type, Rows rows,
            String condition, UnaryOperator<Filters<Row>> filter) {
        var root = TableField.root(type);
        var delete = ModelDelete.builder(root).primaryKey(PrimaryKey.of(id(root))).where(filter).build();
        return rollback(sf, type.getSimpleName(), em -> rows.check(em, condition, () -> {
            statements.clear();
            long count = ModelQueryExecutor.create(em, type, ModelQueryConfig.defaults()).delete(delete);
            assertThat(statements).isNotEmpty().noneMatch(sql -> sql.startsWith("select "));
            return count;
        }));
    }

    @TckTest
    void ac_wrt_61_formula_reads_are_opaque_even_in_a_reapplied_root_term(TckDatabase db) {
        try (var sf = planFactory(db, new ArrayList<>())) {
            sf.inTransaction(em -> {
                sql(em, "insert into mq_ocd_formula (id, score, adjustment) values (1,0,0),(2,0,0)");
                sql(em, "insert into mq_ocd_formula_tag (owner_id, label) values (1,'hit')");
            });
            var root = TableField.root(Counted.class);
            var count = ColumnField.of(Row.class, root, "tagCount", Integer.class);
            var nested = ColumnField.of(Row.class, root, "part.tagCount", Integer.class);
            var score = ColumnField.of(Row.class, root, "part.score", Integer.class);
            var tags = TableField.join(root, "tags", INNER);
            var self = ColumnField.of(Row.class, root, "self", Counted.class);
            var adjusted = ColumnField.of(Row.class, root, "adjustment", Integer.class);
            var part = ColumnField.of(Row.class, root, "part", Counts.class);
            var expected = new Counts();
            expected.tagCount = 1;
            expected.score = 0;
            var positive = FilterOperator.<Integer>of("above", (ctx, l, r) -> ctx.cb().gt(l, r));
            var selected = SubSelect.of(id(root)).where(f -> f.gt(count, 0));
            assertAll(db.target().displayName(),
                    formula(sf, "join formula", f -> f.isNotNull(self)),
                    formula(sf, "transformed", f -> f.gt(adjusted, 0)),
                    formula(sf, "whole component", f -> f.eq(part, expected)),
                    formula(sf, "inherited", f -> f.gt(count, 0)),
                    formula(sf, "recheck", f -> f.gt(count, 0).exists(tags)),
                    formula(sf, "embedded", f -> f.gt(nested, 0)),
                    formula(sf, "operator", f -> f.op(positive, count, 0)),
                    formula(sf, "left", f -> f.compare(count, Op.GT, score)),
                    formula(sf, "right", f -> f.compare(score, Op.LT, count)),
                    formula(sf, "expression", f -> f.gt(Expr.plus(count, 1), 1)),
                    formula(sf, "group", f -> f.or(g -> g.eq(score, 1), g -> g.not(n -> n.eq(count, 0)))),
                    formula(sf, "subselect", f -> f.in(id(root), selected)));
        }
    }

    private static Executable formula(SessionFactory sf, String name, UnaryOperator<Filters<Row>> filter) {
        return mapping(sf, name, Counted.class, new Rows("mq_ocd_formula", "owner_id", "mq_ocd_formula_tag"),
                "id in (select owner_id from mq_ocd_formula_tag)", filter);
    }

    private static SessionFactory planFactory(TckDatabase db, List<String> statements) {
        var cfg = new Configuration();
        List.of(Parent.class, Child.class, GenericOwner.class, Base.class, Detail.class, Second.class,
                Concrete.class, Sub.class, Plain.class, Counted.class).forEach(cfg::addAnnotatedClass);
        cfg.getProperties().put(AvailableSettings.STATEMENT_INSPECTOR, (StatementInspector) sql -> {
            statements.add(sql);
            return sql;
        });
        return build(cfg, db);
    }

    @Entity(name = "OcdParent") @Table(name = "mq_ocd_parent")
    static class Parent {
        @Id Long id;
        @OneToMany(mappedBy = "parent") Set<Child> children;
    }

    @Entity(name = "OcdChild") @Table(name = "mq_ocd_child")
    static class Child {
        @Id Long id;
        @ManyToOne @JoinTable(name = "mq_ocd_link", joinColumns = @JoinColumn(name = "child_id"),
                inverseJoinColumns = @JoinColumn(name = "parent_id")) Parent parent;
    }

    @Embeddable
    static class Labels {
        @ElementCollection @CollectionTable(name = "mq_ocd_generic_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
        Integer score;
    }

    @MappedSuperclass
    static class GenericBase<T> {
        @Id Long id;
        @Embedded T part;
    }

    @Entity(name = "OcdGeneric") @Table(name = "mq_ocd_generic")
    static class GenericOwner extends GenericBase<Labels> {}

    @Entity(name = "OcdBase") @Table(name = "mq_ocd_base") @Inheritance(strategy = InheritanceType.JOINED)
    static class Base {
        @Id Long id;
    }

    @Entity(name = "OcdDetail") @Table(name = "mq_ocd_detail")
    static class Detail extends Base {
        int score;
    }

    @Entity(name = "OcdSecond") @Table(name = "mq_ocd_second") @SecondaryTable(name = "mq_ocd_extra")
    static class Second {
        @Id Long id;
        @Column(table = "mq_ocd_extra") Integer score;
    }

    @Entity(name = "OcdPlain") @Table(name = "mq_ocd_plain")
    static class Plain {
        @Id Long id;
    }

    @Entity(name = "OcdConcrete") @Table(name = "mq_ocd_concrete")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    static class Concrete {
        @Id Long id;
        int score;
    }

    @Entity(name = "OcdSub") @Table(name = "mq_ocd_sub")
    static class Sub extends Concrete {}

    private static final String COUNT = "(select count(*) from mq_ocd_formula_tag t where t.owner_id = id)";

    @MappedSuperclass
    static class WithCount {
        @Id Long id;
        @Formula(COUNT) Integer tagCount;
    }

    @Embeddable
    static class Counts {
        @Formula(COUNT) Integer tagCount;
        Integer score;
    }

    @Entity(name = "OcdCounted") @Table(name = "mq_ocd_formula")
    static class Counted extends WithCount {
        @Embedded Counts part;
        @ManyToOne @JoinFormula("(select min(t.owner_id) from mq_ocd_formula_tag t where t.owner_id = id)")
        Counted self;
        @ColumnTransformer(read = "(adjustment + " + COUNT + ")") Integer adjustment;
        @ElementCollection @CollectionTable(name = "mq_ocd_formula_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    private static SessionFactory factory(TckDatabase db) {
        var cfg = new Configuration();
        List.of(Card.class, Edition.class, Author.class, Store.class, Shelf.class, Book.class, Album.class, Box.class,
                Single.class, Leaf.class, Joined.class, Part.class, Pair.class).forEach(cfg::addAnnotatedClass);
        return build(cfg, db);
    }

    private static SessionFactory build(Configuration cfg, TckDatabase db) {
        return cfg.buildSessionFactory(new StandardServiceRegistryBuilder()
                .applySettings(cfg.getProperties())
                .applySetting(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, JoinTestSupport.dataSource(db))
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "create-drop")
                .applySetting(AvailableSettings.GENERATE_STATISTICS, true)
                .build());
    }

    @MappedSuperclass
    static class Tagged {
        @Id Long id;
        @ElementCollection @CollectionTable(name = "mq_ocd_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> tags;
    }

    @Entity(name = "OcdCard") @Table(name = "mq_ocd_card")
    static class Card extends Tagged {
        int score;
        @ManyToOne @JoinColumn(name = "peer_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        Card peer;
        @ElementCollection @CollectionTable(name = "mq_ocd_note", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "label") Set<String> notes;
    }

    @Entity(name = "OcdSingle") @Table(name = "mq_ocd_single") @Inheritance
    static class Single {
        @Id Long id;
        @ElementCollection @CollectionTable(name = "mq_ocd_single_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "tags") Set<String> baseTags;
    }

    @Entity(name = "OcdLeaf")
    static class Leaf extends Single {
        @ElementCollection @CollectionTable(name = "mq_ocd_leaf_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "tags") Set<String> leafTags;
    }

    @Entity(name = "OcdJoined") @Table(name = "mq_ocd_joined") @Inheritance(strategy = InheritanceType.JOINED)
    static class Joined {
        @Id Long id;
        @ElementCollection @CollectionTable(name = "mq_ocd_joined_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "tags") Set<String> baseTags;
    }

    @Entity(name = "OcdPart") @Table(name = "mq_ocd_part")
    static class Part extends Joined {
        @ElementCollection @CollectionTable(name = "mq_ocd_part_tag", joinColumns = @JoinColumn(name = "owner_id"))
        @Column(name = "tags") Set<String> leafTags;
    }

    record PairKey(Long id, Long tenant) implements Serializable {}

    @Entity(name = "OcdPair") @Table(name = "mq_ocd_pair") @IdClass(PairKey.class)
    static class Pair {
        @Id Long id;
        @Id Long tenant;
        @ElementCollection @CollectionTable(name = "mq_ocd_pair_tag", joinColumns = {
                @JoinColumn(name = "owner_id", referencedColumnName = "id"),
                @JoinColumn(name = "tenant", referencedColumnName = "tenant")})
        Set<String> tags;
    }
}
