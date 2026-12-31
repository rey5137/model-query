package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyValues;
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
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import com.rey.modelquery.jpa.spi.InsertSupport;
import com.rey.modelquery.jpa.spi.ProviderSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import com.rey.modelquery.tck.wrt.HeldValueTest.Customer;
import com.rey.modelquery.tck.wrt.HeldValueTest.FieldCodeBox;
import com.rey.modelquery.tck.wrt.HeldValueTest.FieldCodeKey;
import com.rey.modelquery.tck.wrt.HeldValueTest.FieldCodeParent;
import com.rey.modelquery.tck.wrt.HeldValueTest.FieldCodeRow;
import com.rey.modelquery.tck.wrt.HeldValueTest.FieldIdParent;
import com.rey.modelquery.tck.wrt.HeldValueTest.FieldIdRow;
import com.rey.modelquery.tck.wrt.HeldValueTest.FieldPairParent;
import com.rey.modelquery.tck.wrt.HeldValueTest.FieldPairRow;
import com.rey.modelquery.tck.wrt.HeldValueTest.Source;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.TypedQuery;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.hibernate.Hibernate;
import org.hibernate.Session;

/** Check the actual stored columns, including on dialects that render conflict actions differently. */
class HeldValueWriteTest {

    private static final TableField<FieldIdRow, FieldIdRow> ROOT = TableField.root(FieldIdRow.class);
    private static final ColumnField<Long, FieldIdRow, Long> ID = ColumnField.of(Long.class, ROOT, "id", Long.class);
    private static final ColumnField<Long, FieldIdRow, Long> MARK =
            ColumnField.of(Long.class, ROOT, "mark", Long.class);
    private static final ColumnField<Long, FieldIdRow, Customer> TARGET =
            ColumnField.of(Long.class, ROOT, "box.part.target", Customer.class);
    private static final InsertColumns<Long, FieldIdRow> KEYS =
            InsertColumns.<Long, FieldIdRow>of(ROOT).addKey(ID, n -> n);
    private static final String STORED = "select id, da, fa, mark from mq_value55_fieldid order by id";

    private static InsertProbes open(TckDatabase db) {
        return InsertProbes.withRoots(db, Customer.class, FieldIdParent.class, FieldIdRow.class,
                FieldCodeParent.class, FieldCodeRow.class, FieldPairParent.class, FieldPairRow.class, Source.class);
    }

    private static void seed(InsertProbes p) {
        p.jdbc("insert into mq_given55_field(id,firstCode,lastCode) values(8,11,12),(9,21,22)");
        p.jdbc("insert into mq_value55_fieldid(id,da,fa,mark) values(7,9,8,1)");
    }

    @TckTest
    void ac_wrt_66_primary_keys_need_no_select_and_expressions_keep_their_call_counts(TckDatabase db) {
        try (var p = open(db)) {
            seed(p);
            p.factory().inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, FieldIdRow.class, ModelQueryConfig.defaults());
                var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID));
                var byId = ColumnField.of(Long.class, ROOT, "direct", Long.class);
                p.forget();
                executor.update(update.set(byId, 8L).all().build());
                assertThat(p.statements()).singleElement().asString().startsWithIgnoringCase("update");
                p.forget();
                var reference = s.getReference(Customer.class, 9L);
                executor.update(update.set(TARGET, reference).all().build());
                assertThat(p.statements()).singleElement().asString().startsWithIgnoringCase("update");
                assertThat(Hibernate.isInitialized(reference)).isFalse();

                var bulk = new AtomicInteger();
                executor.update(update.setExpression(MARK, (path, cb) -> {
                    bulk.incrementAndGet();
                    return cb.literal(3L);
                }).all().build());
                assertThat(bulk.get()).isEqualTo(3);
                var conflict = new AtomicInteger();
                executor.insert(ValuesInsert.builder(KEYS, Long.class, List.of(7L)).onConflict(ID)
                        .doUpdate(u -> u.setExpression(MARK, (path, incoming, cb) -> {
                            conflict.incrementAndGet();
                            return cb.<Long>selectCase().when(cb.isNull(path), 5L).otherwise(4L);
                        })).anyUniqueKey().build());
                assertThat(conflict.get()).isOne();
            });
            assertThat(p.rows(STORED)).containsExactly("7|8|9|4");
            p.factory().inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, FieldIdRow.class, ModelQueryConfig.defaults());
                executor.update(ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID))
                        .setExpression(TARGET, (path, cb) -> cb.nullLiteral(Customer.class)).all().build());
            });
            assertThat(p.rows(STORED)).containsExactly("7|8|null|4");
        }
    }

    @TckTest
    void ac_wrt_66_complete_alternate_keys_and_null_store_every_column(TckDatabase db) {
        try (var p = open(db)) {
            seed(p);
            p.factory().inTransaction(s -> {
                var root = TableField.root(FieldPairRow.class);
                var id = ColumnField.of(Long.class, root, "id", Long.class);
                var target = ColumnField.of(Long.class, root, "box.part.target", Customer.class);
                var columns = InsertColumns.<Long, FieldPairRow>of(root).addKey(id, n -> n);
                var executor = ModelQueryExecutor.create(s, FieldPairRow.class, ModelQueryConfig.defaults());
                var loaded = s.find(Customer.class, 8L);
                executor.insert(ValuesInsert.builder(columns, Long.class, List.of(1L)).set(target, loaded).build());
                var detached = s.find(Customer.class, 9L);
                s.detach(detached);
                executor.insert(ValuesInsert.builder(columns, Long.class, List.of(2L)).set(target, detached).build());
                var supplied = new Customer();
                supplied.firstCode = 11L;
                supplied.lastCode = 12L;
                var rows = columns.add(target, n -> n == 3L ? supplied : null);
                executor.insert(ValuesInsert.builder(rows, Long.class, List.of(3L, 4L)).build());
            });
            assertThat(p.rows("select id, fa, fb from mq_value55_fieldpair order by id"))
                    .containsExactly("1|11|12", "2|21|22", "3|11|12", "4|null|null");
        }
    }

    @TckTest
    void ac_wrt_66_only_a_loaded_managed_instance_supplies_a_real_null(TckDatabase db) {
        try (var p = open(db)) {
            seed(p);
            p.jdbc("insert into mq_given55_field(id,firstCode,lastCode) values(10,31,null),(11,null,42)");
            p.factory().inTransaction(s -> {
                var pair = s.find(Customer.class, 10L);
                var root = TableField.root(FieldPairRow.class);
                var id = ColumnField.of(Long.class, root, "id", Long.class);
                var target = ColumnField.of(Long.class, root, "box.part.target", Customer.class);
                var columns = InsertColumns.<Long, FieldPairRow>of(root).addKey(id, n -> n);
                var executor = ModelQueryExecutor.create(s, FieldPairRow.class, ModelQueryConfig.defaults());
                executor.insert(ValuesInsert.builder(columns, Long.class, List.of(1L)).set(target, pair).build());
                var code = TableField.root(FieldCodeRow.class);
                var keys = InsertColumns.<Long, FieldCodeRow>of(code)
                        .addKey(ColumnField.of(Long.class, code, "id", Long.class), n -> n);
                var byCode = ColumnField.of(Long.class, code, "box.part.target", Customer.class);
                var other = ModelQueryExecutor.create(s, FieldCodeRow.class, ModelQueryConfig.defaults());
                var single = s.find(Customer.class, 11L);
                other.insert(ValuesInsert.builder(keys, Long.class, List.of(2L)).set(byCode, single).build());
                s.clear();
                p.forget();
                refused(p, MqCode.MQ1801, "lastCode", () -> executor.insert(ValuesInsert.builder(columns,
                        Long.class, List.of(3L)).set(target, pair).build()));
                refused(p, MqCode.MQ1801, "firstCode", () -> other.insert(ValuesInsert.builder(keys,
                        Long.class, List.of(4L)).set(byCode, single).build()));
            });
            assertThat(p.rows("select id,fa,fb from mq_value55_fieldpair")).containsExactly("1|31|null");
            assertThat(p.rows("select id,fa from mq_value55_fieldcode")).containsExactly("2|null");
        }
    }

    @TckTest
    void ac_wrt_66_every_refusal_precedes_the_flush_and_first_chunk(TckDatabase db) {
        try (var p = open(db)) {
            seed(p);
            p.jdbc("insert into mq_given55_source(id) values(10)");
            p.jdbc("insert into mq_value55_fieldcode(id,fa,da) values(7,11,21)");
            var stats = p.factory().getStatistics();
            stats.setStatisticsEnabled(true);
            p.factory().inTransaction(s -> {
                var pending = s.find(Customer.class, 9L);
                pending.lastCode = 99L;
                p.forget();
                incompleteValues(p, s);
                missingIds(p, s);
                assertThat(stats.getFlushCount()).isZero();
                assertThat(s.contains(pending)).isTrue();
                assertThat(s.isDirty()).isTrue();
                s.clear();
            });
            assertThat(p.rows(STORED)).containsExactly("7|9|8|1");
            assertThat(p.rows("select id,fa,da from mq_value55_fieldcode")).containsExactly("7|11|21");
            assertThat(p.rows("select id,lastCode from mq_given55_field order by id")).containsExactly("8|12", "9|22");
        }
    }

    private static void incompleteValues(InsertProbes p, Session s) {
        var root = TableField.root(FieldCodeRow.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var box = ColumnField.of(Long.class, root, "box", FieldCodeBox.class);
        var target = ColumnField.of(Long.class, root, "box.part.target", Customer.class);
        var keys = InsertColumns.<Long, FieldCodeRow>of(root).addKey(id, n -> n);
        var executor = ModelQueryExecutor.create(s, FieldCodeRow.class, ModelQueryConfig.defaults());
        var idOnly = new Customer();
        idOnly.id = 8L;
        var nested = new FieldCodeBox();
        nested.part = new FieldCodeKey();
        nested.part.target = idOnly;
        var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
        refused(p, MqCode.MQ1004, "firstCode", () -> executor.update(update.set(box, nested).all().build()));
        refused(p, MqCode.MQ1004, "firstCode", () -> executor.update(update.set(target, idOnly).all().build()));
        var parentId = ColumnField.of(Long.class, root, "parent.id", FieldCodeKey.class);
        nested.part.seqNo = 5L;
        refused(p, MqCode.MQ1801, "parent.id.target", () -> executor.insert(ValuesInsert
                .builder(keys.add(parentId, n -> nested.part), Long.class, List.of(10L)).build()));
        var source = TableField.root(Source.class);
        refused(p, MqCode.MQ1801, "firstCode", () -> executor.insert(ModelInsert.select(keys, source)
                .map(id, ColumnField.of(Long.class, source, "id", Long.class)).set(box, nested).all().build()));
        var rows = ValuesInsert.builder(keys, Long.class, List.of(10L));
        refused(p, MqCode.MQ1801, "firstCode", () -> executor.insert(rows.set(target, idOnly).build()));
        var complete = new Customer();
        complete.firstCode = 11L;
        var columns = keys.add(target, n -> n == 13L ? idOnly : complete);
        refused(p, MqCode.MQ1801, "firstCode", () -> executor.insert(ValuesInsert.builder(columns, Long.class,
                List.of(10L, 11L, 12L, 13L)).chunked(ChunkOptions.size(2)).build()));
        for (long key : List.of(7L, 10L)) {
            var conflict = ValuesInsert.builder(keys, Long.class, List.of(key)).onConflict(id);
            refused(p, MqCode.MQ1804, "firstCode", () -> executor.insert(conflict
                    .doUpdate(u -> u.set(target, idOnly)).anyUniqueKey().build()));
        }
    }

    private static void missingIds(InsertProbes p, Session s) {
        var executor = ModelQueryExecutor.create(s, FieldIdRow.class, ModelQueryConfig.defaults());
        var missing = new Customer();
        String reason = "holds no value for id";
        refused(p, MqCode.MQ1004, reason, () -> executor.update(ModelUpdate.builder(ROOT)
                .primaryKey(PrimaryKey.of(ID)).set(TARGET, missing).all().build()));
        for (long key : List.of(7L, 10L)) {
            refused(p, MqCode.MQ1804, reason, () -> executor.insert(ValuesInsert.builder(KEYS, Long.class, List.of(key))
                    .onConflict(ID).doUpdate(u -> u.set(TARGET, missing)).anyUniqueKey().build()));
        }
    }

    private static void refused(InsertProbes p, MqCode code, String reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ModelQueryDefinitionException.class, e -> {
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.getMessage()).contains(reason);
        });
        assertThat(p.statements()).isEmpty();
    }

    @TckTest
    void ac_vnd_34_no_answer_refuses_only_an_unsafe_value_for_several_alternate_columns(TckDatabase db) {
        for (Class<? extends ProviderSupport> provider : List.of(NoAnswer.class, EmptyAnswers.class)) {
            NoTablesProviderSupport.booting(provider, () -> {
                try (var p = open(db)) {
                    seed(p);
                    p.jdbc("insert into mq_value55_fieldcode(id,fa) values(7,11)");
                    p.jdbc("insert into mq_value55_fieldpair(id,fa,fb) values(7,11,12)");
                    p.factory().inTransaction(s -> unanswered(p, s));
                    // What a single column stores is left to the provider, right or wrong.
                    assertThat(p.rows("select id,fa from mq_value55_fieldcode")).containsExactly("7|null");
                    assertThat(p.rows("select id,fa,fb from mq_value55_fieldpair order by id"))
                            .containsExactly("1|21|22", "2|21|22", "7|21|22");
                    assertThat(p.rows(STORED)).containsExactly("1|null|8|null", "7|9|8|1");
                }
            });
        }
    }

    private static void unanswered(InsertProbes p, Session s) {
        var idOnly = new Customer();
        idOnly.id = 8L;
        var codes = TableField.root(FieldCodeRow.class);
        ModelQueryExecutor.create(s, FieldCodeRow.class, ModelQueryConfig.defaults()).update(ModelUpdate.builder(codes)
                .primaryKey(PrimaryKey.of(ColumnField.of(Long.class, codes, "id", Long.class)))
                .set(ColumnField.of(Long.class, codes, "box.part.target", Customer.class), idOnly).all().build());
        ModelQueryExecutor.create(s, FieldIdRow.class, ModelQueryConfig.defaults()).insert(ValuesInsert
                .builder(KEYS, Long.class, List.of(1L)).set(TARGET, idOnly).build());

        var pairs = TableField.root(FieldPairRow.class);
        var key = ColumnField.of(Long.class, pairs, "id", Long.class);
        var pair = ColumnField.of(Long.class, pairs, "box.part.target", Customer.class);
        var byId = ColumnField.of(Long.class, pairs, "box.part.target", Long.class);
        var update = ModelUpdate.builder(pairs).primaryKey(PrimaryKey.of(key));
        var keys = InsertColumns.<Long, FieldPairRow>of(pairs).addKey(key, n -> n);
        var executor = ModelQueryExecutor.create(s, FieldPairRow.class, ModelQueryConfig.defaults());
        var detached = s.find(Customer.class, 8L);
        s.detach(detached);
        p.forget();
        for (var value : List.of(idOnly, detached)) {
            String reason = "reads several attributes";
            refused(p, MqCode.MQ1004, reason, () -> executor.update(update.set(pair, value).all().build()));
            refused(p, MqCode.MQ1801, reason, () -> executor.insert(ValuesInsert.builder(keys.add(pair, n -> value),
                    Long.class, List.of(1L)).build()));
            refused(p, MqCode.MQ1801, reason, () -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(1L))
                    .set(pair, value).build()));
            refused(p, MqCode.MQ1804, reason, () -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(7L))
                    .onConflict(key).doUpdate(u -> u.set(pair, value)).anyUniqueKey().build()));
        }
        refused(p, MqCode.MQ1004, "an id does not supply", () ->
                executor.update(update.set(byId, 8L).all().build()));
        // Each write clears the context, and only a managed instance passes.
        executor.update(update.set(pair, s.find(Customer.class, 9L)).all().build());
        var row = s.find(Customer.class, 9L);
        executor.insert(ValuesInsert.builder(keys.add(pair, n -> row), Long.class, List.of(1L)).build());
        executor.insert(ValuesInsert.builder(keys, Long.class, List.of(2L)).set(pair, s.find(Customer.class, 9L))
                .build());
    }

    @TckTest
    void ac_vnd_34_basic_and_by_id_rows_never_ask_about_an_instance(TckDatabase db) {
        NoTablesProviderSupport.booting(NoInstances.class, () -> {
            try (var p = open(db)) {
                seed(p);
                p.factory().inTransaction(s -> {
                    var byId = ColumnField.of(Long.class, ROOT, "direct", Long.class);
                    var columns = KEYS.add(MARK, n -> n + 1).add(byId, n -> 8L);
                    ModelQueryExecutor.create(s, FieldIdRow.class, ModelQueryConfig.defaults())
                            .insert(ValuesInsert.builder(columns, Long.class, List.of(1L, 2L, 3L)).build());
                });
                assertThat(p.rows(STORED)).containsExactly("1|8|null|2", "2|8|null|3", "3|8|null|4", "7|9|8|1");
            }
        });
    }

    public static class NoAnswer implements ProviderSupport {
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
        public ForeignKeyColumn foreignKeyColumn(EntityManagerFactory emf, Class<?> entity, String toOne) {
            return hibernate.foreignKeyColumn(emf, entity, toOne);
        }

        @Override
        public Optional<ForeignKeyMapping> foreignKeyMapping(EntityManagerFactory emf, Class<?> entity, String toOne) {
            return hibernate.foreignKeyMapping(emf, entity, toOne);
        }
    }

    /** A reader that has no answer for any value. */
    public static class EmptyAnswers extends NoAnswer implements ForeignKeyValues {
        @Override
        public Optional<ForeignKeyValues> foreignKeyValues(EntityManager em) {
            return Optional.of(this);
        }

        @Override
        public Optional<Set<String>> missingKeyAttributes(Class<?> entity, String toOne, Object value) {
            return Optional.empty();
        }

        @Override
        public Optional<Set<String>> referencedAttributes(Class<?> entity, String toOne) {
            return Optional.empty();
        }
    }

    public static final class NoInstances extends EmptyAnswers {
        @Override
        public Optional<Set<String>> missingKeyAttributes(Class<?> entity, String toOne, Object value) {
            throw new AssertionError("Unexpected instance check for " + toOne);
        }

        @Override
        public Optional<Set<String>> referencedAttributes(Class<?> entity, String toOne) {
            throw new AssertionError("Unexpected key check for " + toOne);
        }
    }
}
