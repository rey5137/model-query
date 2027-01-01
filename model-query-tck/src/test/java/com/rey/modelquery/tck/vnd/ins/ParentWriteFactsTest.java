package com.rey.modelquery.tck.vnd.ins;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ConflictUpdate;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.core.WriteTrait;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.harness.TckVendor;
import jakarta.persistence.Column;
import jakarta.persistence.DiscriminatorColumn;
import jakarta.persistence.DiscriminatorType;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.hibernate.annotations.DiscriminatorFormula;
import org.hibernate.dialect.PostgreSQLDialect;
import org.hibernate.metamodel.mapping.EntityMappingType;
import org.hibernate.metamodel.spi.RuntimeModelCreationContext;
import org.hibernate.query.sqm.mutation.internal.temptable.LocalTemporaryTableInsertStrategy;
import org.hibernate.query.sqm.mutation.internal.temptable.PersistentTableInsertStrategy;
import org.hibernate.query.sqm.mutation.spi.SqmMultiTableInsertStrategy;
import org.junit.jupiter.api.Test;

class ParentWriteFactsTest {
    @Embeddable
    static class Address {
        String city;
        String zip;
    }

    @Entity
    @Table(name = "mq_v64_parent")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    static class StampedParent {
        @Id Long id;
        @Version int revision;
        @Embedded Address address;
        @ManyToOne InsSourceEntity customer;
    }

    @Entity
    @Table(name = "mq_v64_leaf")
    static class StampedLeaf extends StampedParent {}

    @Embeddable
    static class Pair implements Serializable {
        Long leftId;
        Long rightId;
    }

    @Entity
    @Table(name = "mq_p64_parent")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    static class PairParent {
        @EmbeddedId Pair key;
        String label;
    }

    @Entity
    @Table(name = "mq_p64_leaf")
    static class PairLeaf extends PairParent {}

    @Entity
    @Table(name = "mq_s64_parent")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    static class SequenceParent {
        @Id @GeneratedValue(strategy = GenerationType.SEQUENCE) Long id;
        String label;
    }

    @Entity
    @Table(name = "mq_s64_leaf")
    static class SequenceLeaf extends SequenceParent {}

    @Entity
    @Table(name = "mq_u64_parent")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    static class UuidParent {
        @Id @GeneratedValue(strategy = GenerationType.UUID) UUID id;
        String label;
    }

    @Entity
    @Table(name = "mq_u64_leaf")
    static class UuidLeaf extends UuidParent {}

    private static List<WriteTrait> facts(InsertProbes p, Class<?> type, Set<String> insert, Set<String> conflict) {
        return new HibernateProviderSupport().writeTraits(p.factory(), type, insert, conflict).orElseThrow();
    }

    @TckTest
    void ac_vnd_36_the_key_survives_but_the_version_seed_is_a_named_column(TckDatabase db) {
        boolean loses = InsertProbes.hibernateMajor() == 7 && db.vendor() != TckVendor.POSTGRESQL;
        try (var p = InsertProbes.withRoots(db, PairParent.class, PairLeaf.class, SequenceParent.class,
                SequenceLeaf.class, UuidParent.class, UuidLeaf.class, StampedParent.class, StampedLeaf.class)) {
            generated(p, UuidParent.class, UUID.class, "mq_u64_parent", loses);
            generated(p, SequenceParent.class, Long.class, "mq_s64_parent", loses);
            for (var path : List.of("key", "key.leftId", "key.rightId")) {
                assertThat(facts(p, PairParent.class, Set.of(path), Set.of())).isEmpty();
            }
            for (var type : List.of(PairParent.class, SequenceParent.class, UuidParent.class)) {
                assertThat(facts(p, type, Set.of("label"), Set.of())).isEqualTo(loses
                        ? List.of(new WriteTrait(WriteTrait.Kind.INSERT_LOSES_COLUMN, "label", "")) : List.of());
            }
            for (var path : List.of("customer", "address", "address.city", "id")) {
                String lost = path.equals("id") ? "revision" : path;
                assertThat(facts(p, StampedParent.class, Set.of(path), Set.of())).isEqualTo(loses
                        ? List.of(new WriteTrait(WriteTrait.Kind.INSERT_LOSES_COLUMN, lost, "")) : List.of());
            }
            var root = TableField.root(StampedParent.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var columns = InsertColumns.<Long, StampedParent>of(root).addKey(id, n -> n);
            var command = ValuesInsert.builder(columns, Long.class, List.of(7L)).build();
            p.factory().inTransaction(em -> {
                var x = ModelQueryExecutor.create(em, StampedParent.class, ModelQueryConfig.defaults());
                if (loses) {
                    assertThatThrownBy(() -> x.insert(command)).isInstanceOf(ModelQueryDefinitionException.class)
                            .hasMessageContaining("MQ1805").hasMessageContaining("revision");
                } else {
                    x.insert(command);
                }
            });
            assertThat(p.rows("select id,revision from mq_v64_parent")).isEqualTo(loses ? List.of() : List.of("7|0"));
            var source = TableField.root(InsSourceEntity.class);
            var copy = ModelInsert.select(columns, source)
                    .map(id, ColumnField.of(Long.class, source, "id", Long.class)).all().chunked(ChunkOptions.size(2))
                    .build();
            write(p, StampedParent.class, x -> {
                if (loses) {
                    assertThatThrownBy(() -> x.insert(copy)).isInstanceOf(ModelQueryDefinitionException.class)
                            .hasMessageContaining("MQ1805").hasMessageContaining("revision");
                } else {
                    assertThat(x.insert(copy)).isEqualTo(3);
                }
            });
            assertThat(p.rows("select id,revision from mq_v64_parent where id < 7 order by id"))
                    .isEqualTo(loses ? List.of() : List.of("1|0", "2|0", "3|0"));
            if (db.vendor() == TckVendor.POSTGRESQL) {
                assertThat(facts(p, StampedParent.class, Set.of("customer"), Set.of("customer.id"))).isEmpty();
                assertThat(facts(p, StampedParent.class, Set.of("id"), Set.of("revision"))).isEmpty();
                assertThat(facts(p, StampedParent.class, Set.of("id"), Set.of("missing"))).isEmpty();
                var skipped = new WriteTrait(WriteTrait.Kind.CONFLICT_SKIPS_COLUMN, "address", "");
                assertThat(facts(p, StampedParent.class, Set.of("address.city"), Set.of("address")))
                        .isEqualTo(InsertProbes.hibernateMajor() == 6 ? List.of(skipped) : List.of());
                assertThat(facts(p, StampedParent.class, Set.of("id"), Set.of("address"))).containsExactly(skipped);
            }
        }
    }

    /** The CTE strategy fails with an error where a part of a key or of an embeddable is inserted alone. */
    @TckTest
    void ac_wrt_69_parts_of_a_key_and_an_embeddable_store_what_the_facts_say(TckDatabase db) {
        boolean postgres = db.vendor() == TckVendor.POSTGRESQL;
        boolean six = InsertProbes.hibernateMajor() == 6;
        try (var p = InsertProbes.withRoots(db, PairParent.class, PairLeaf.class, StampedParent.class,
                StampedLeaf.class)) {
            var pairs = TableField.root(PairParent.class);
            var parts = InsertColumns.<Long, PairParent>of(pairs)
                    .addKey(ColumnField.of(Long.class, pairs, "key.leftId", Long.class), n -> n)
                    .addKey(ColumnField.of(Long.class, pairs, "key.rightId", Long.class), n -> n + 1);
            Runnable keyed = () -> write(p, PairParent.class, x ->
                    x.insert(ValuesInsert.builder(parts, Pair.class, List.of(1L)).build()));
            if (postgres) {
                assertThatThrownBy(keyed::run).isNotInstanceOf(ModelQueryDefinitionException.class);
            } else {
                keyed.run();
            }
            assertThat(p.rows("select leftId,rightId,label from mq_p64_parent"))
                    .isEqualTo(postgres ? List.of() : List.of("1|2|null"));
            if (!postgres) {
                return;
            }

            p.jdbc("insert into mq_v64_parent(id,revision,city,zip,customer_id) values (7,0,'oc','oz',1)");
            var root = TableField.root(StampedParent.class);
            var keys = InsertColumns.<Long, StampedParent>of(root)
                    .addKey(ColumnField.of(Long.class, root, "id", Long.class), n -> n);
            var address = ColumnField.of(Long.class, root, "address", Address.class);
            var city = ColumnField.of(Long.class, root, "address.city", String.class);
            var zip = ColumnField.of(Long.class, root, "address.zip", String.class);
            var changed = new Address();
            changed.city = "nc";
            changed.zip = "nz";
            Runnable member = () -> write(p, StampedParent.class, x ->
                    x.insert(upsert(keys.add(city, n -> "ic"), root, u -> u.set(address, changed))));
            if (six) {
                assertThatThrownBy(member::run).isInstanceOf(ModelQueryDefinitionException.class)
                        .hasMessageContainingAll("MQ1804", "StampedParent.address", "missing from the insert");
            } else {
                assertThatThrownBy(member::run).isInstanceOf(IndexOutOfBoundsException.class);
            }
            String query = "select revision,city,zip,customer_id from mq_v64_parent";
            assertThat(p.rows(query)).containsExactly("0|oc|oz|1");
            write(p, StampedParent.class, x ->
                    x.insert(upsert(keys.add(address, n -> changed), root, u -> u.set(zip, "z"))));
            assertThat(p.rows(query)).containsExactly("1|oc|z|1");
            write(p, StampedParent.class, x ->
                    x.insert(upsert(keys.add(address, n -> changed), root, u -> u.set(address, changed))));
            assertThat(p.rows(query)).containsExactly("2|nc|nz|1");
        }
    }

    private static ModelInsert<StampedParent, Long> upsert(InsertColumns<Long, StampedParent> columns,
            TableField<StampedParent, StampedParent> root,
            Function<ConflictUpdate<StampedParent, Long>, ConflictUpdate.Action<StampedParent, Long>> update) {
        return ValuesInsert.builder(columns, Long.class, List.of(7L))
                .onConflict(ColumnField.of(Long.class, root, "id", Long.class)).doUpdate(update).build();
    }

    private static <E> void write(InsertProbes p, Class<E> type, Consumer<ModelQueryExecutor<E>> work) {
        p.factory().inTransaction(em ->
                work.accept(ModelQueryExecutor.create(em, type, ModelQueryConfig.defaults())));
    }

    private static <E, K> void generated(InsertProbes p, Class<E> type, Class<K> key, String table, boolean loses) {
        var label = ColumnField.of(String.class, TableField.root(type), "label", String.class);
        var columns = InsertColumns.<String, E>of(TableField.root(type)).add(label, v -> v);
        var command = ValuesInsert.builder(columns, key, List.of("kept")).build();
        p.factory().inTransaction(em -> {
            var x = ModelQueryExecutor.create(em, type, ModelQueryConfig.defaults());
            if (loses) {
                assertThatThrownBy(() -> x.insert(command)).isInstanceOf(ModelQueryDefinitionException.class)
                        .hasMessageContaining("MQ1805").hasMessageContaining("label");
            } else {
                assertThat(x.insertReturningKeys(command)).hasSize(1).doesNotContainNull();
            }
        });
        assertThat(p.rows("select label from " + table + " where id is not null"))
                .isEqualTo(loses ? List.of() : List.of("kept"));
    }

    @TckTest
    void ac_vnd_36_the_configured_strategy_decides_the_insert(TckDatabase db) {
        if (InsertProbes.hibernateMajor() == 6) {
            // No 6.x handler groups the columns by table, whatever the dialect chose
            configured(db, Map.of(), Set.of(), false);
            return;
        }
        for (var strategy : List.of(LocalTemporaryTableInsertStrategy.class, PersistentTableInsertStrategy.class)) {
            configured(db, Map.of("hibernate.query.insert_strategy", strategy.getName()), Set.of(), true);
        }
    }

    @Test
    void ac_vnd_36_a_wrapped_strategy_gives_no_answer() {
        configured(TckDatabases.get(TckTarget.postgresql("17")),
                Map.of("hibernate.dialect", WrappingDialect.class.getName()), Set.of("address"), false);
    }

    private static void configured(TckDatabase db, Map<String, Object> settings, Set<String> conflict,
            boolean loses) {
        try (var p = InsertProbes.open(db, null, List.of(StampedParent.class, StampedLeaf.class), settings)) {
            var root = TableField.root(StampedParent.class);
            var columns = InsertColumns.<Long, StampedParent>of(root)
                    .addKey(ColumnField.of(Long.class, root, "id", Long.class), n -> n);
            var command = ValuesInsert.builder(columns, Long.class, List.of(9L)).build();
            p.factory().inTransaction(em -> {
                var x = ModelQueryExecutor.create(em, StampedParent.class, ModelQueryConfig.defaults());
                if (loses) {
                    assertThatThrownBy(() -> x.insert(command)).isInstanceOf(ModelQueryDefinitionException.class)
                            .hasMessageContaining("MQ1805").hasMessageContaining("revision");
                } else {
                    assertThat(facts(p, StampedParent.class, Set.of("id"), conflict)).isEmpty();
                    x.insert(command);
                }
            });
            assertThat(p.rows("select id,revision from mq_v64_parent")).isEqualTo(loses ? List.of() : List.of("9|0"));
        }
    }

    // The strategy interface changed between lines. Forward either entry point to the real CTE implementation.
    public static class WrappingDialect extends PostgreSQLDialect {
        @Override
        public SqmMultiTableInsertStrategy getFallbackSqmInsertStrategy(EntityMappingType root,
                RuntimeModelCreationContext context) {
            var delegate = super.getFallbackSqmInsertStrategy(root, context);
            var type = SqmMultiTableInsertStrategy.class;
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                    (proxy, method, args) -> method.invoke(delegate, args)));
        }
    }

    @Entity
    @Table(name = "mq_abs64_alone")
    abstract static class Alone {
        @Id Long id;
    }

    @Entity
    @Table(name = "mq_abs64_integer")
    @DiscriminatorColumn(discriminatorType = DiscriminatorType.INTEGER)
    abstract static class NumberRoot {
        @Id Long id;
    }

    @Entity
    @DiscriminatorValue("1")
    static class NumberLeaf extends NumberRoot {}

    @Entity
    @Table(name = "mq_abs64_null")
    @DiscriminatorValue("null")
    abstract static class NullRoot {
        @Id Long id;
    }

    @Entity
    static class NullLeaf extends NullRoot {}

    @Entity
    @Table(name = "mq_abs64_other")
    @DiscriminatorValue("not null")
    abstract static class OtherRoot {
        @Id Long id;
    }

    @Entity
    static class OtherLeaf extends OtherRoot {}

    @TckTest
    void ac_wrt_69_a_missing_or_special_discriminator_does_not_pick_a_concrete_class(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, Alone.class, NumberRoot.class, NumberLeaf.class, NullRoot.class,
                NullLeaf.class, OtherRoot.class, OtherLeaf.class)) {
            if (InsertProbes.hibernateMajor() == 7) {
                String constraints = "select constraint_name from information_schema.table_constraints "
                        + "where lower(table_name)='mq_abs64_integer' and constraint_type='CHECK' and table_schema=";
                var checks = p.rows(switch (db.vendor()) {
                    // information_schema also lists NOT NULL constraints as checks on PostgreSQL.
                    case POSTGRESQL -> "select conname from pg_constraint "
                            + "where conrelid='mq_abs64_integer'::regclass and contype='c'";
                    case MYSQL -> constraints + "database()";
                    case H2 -> constraints + "current_schema";
                });
                assertThat(checks).hasSize(1);
                String drop = db.vendor() == TckVendor.MYSQL ? "check " : "constraint ";
                p.jdbc("alter table mq_abs64_integer drop " + drop + checks.get(0));
            }
            for (var type : List.of(Alone.class, NumberRoot.class, NullRoot.class, OtherRoot.class)) {
                assertThat(facts(p, type, Set.of("id"), Set.of())).extracting(WriteTrait::kind)
                        .containsExactly(WriteTrait.Kind.ABSTRACT, WriteTrait.Kind.UNREADABLE_ROW);
                unreadable(p, type);
                assertThat(p.rows("select id from " + type.getAnnotation(Table.class).name())).isEmpty();
            }
        }
    }

    @Entity
    @Table(name = "mq_abs64_split")
    @SecondaryTable(name = "mq_abs64_split_note")
    @DiscriminatorFormula("case when id > 0 then 'L' end")
    abstract static class SplitRoot {
        @Id Long id;
        @Column(table = "mq_abs64_split_note") String note;
    }

    @Entity
    @DiscriminatorValue("L")
    static class SplitLeaf extends SplitRoot {}

    /** The several tables are what refuses this root, yet persist(...) stores only its concrete subclass. */
    @TckTest
    void ac_err_06_an_abstract_root_of_several_tables_names_its_concrete_subclass(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, SplitRoot.class, SplitLeaf.class)) {
            assertThat(facts(p, SplitRoot.class, Set.of("id", "note"), Set.of())).extracting(WriteTrait::kind)
                    .contains(WriteTrait.Kind.ABSTRACT, WriteTrait.Kind.MULTIPLE_TABLES)
                    .doesNotContain(WriteTrait.Kind.UNREADABLE_ROW);
            var root = TableField.root(SplitRoot.class);
            var command = ValuesInsert.builder(InsertColumns.<Long, SplitRoot>of(root)
                    .addKey(ColumnField.of(Long.class, root, "id", Long.class), n -> n)
                    .add(ColumnField.of(Long.class, root, "note", String.class), n -> "n"), Long.class, List.of(1L))
                    .build();
            p.factory().inTransaction(em -> {
                p.forget();
                assertThatThrownBy(() -> ModelQueryExecutor.create(em, SplitRoot.class, ModelQueryConfig.defaults())
                        .insert(command)).isInstanceOf(ModelQueryDefinitionException.class)
                        .hasMessageContainingAll("MQ1805", "SplitRoot: the target is abstract",
                                "use persist(...) on the concrete subclass");
                assertThat(p.statements()).isEmpty();
                var leaf = new SplitLeaf();
                leaf.id = 1L;
                leaf.note = "n";
                em.persist(leaf);
            });
            assertThat(p.rows("select r.id,n.note from mq_abs64_split r join mq_abs64_split_note n on n.id=r.id"))
                    .containsExactly("1|n");
        }
    }

    private static <E> void unreadable(InsertProbes p, Class<E> type) {
        var root = TableField.root(type);
        var columns = InsertColumns.<Long, E>of(root)
                .addKey(ColumnField.of(Long.class, root, "id", Long.class), n -> n);
        var command = ValuesInsert.builder(columns, Long.class, List.of(1L)).build();
        p.factory().inTransaction(em -> {
            var x = ModelQueryExecutor.create(em, type, ModelQueryConfig.defaults());
            p.forget();
            assertThatThrownBy(() -> x.insert(command)).isInstanceOf(ModelQueryDefinitionException.class)
                    .hasMessageContaining("MQ1805").hasMessageContaining("abstract");
            assertThat(p.statements()).isEmpty();
        });
    }
}
