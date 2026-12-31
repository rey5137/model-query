package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ForeignKeyMapping;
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
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Key;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Pair;
import com.rey.modelquery.tck.wrt.ForeignKeyCopyWriteTest.JoinedBase;
import com.rey.modelquery.tck.wrt.ForeignKeyCopyWriteTest.JoinedSub;
import com.rey.modelquery.tck.wrt.ForeignKeyCopyWriteTest.Party;
import com.rey.modelquery.tck.wrt.ForeignKeyCopyWriteTest.SoftTarget;
import com.rey.modelquery.tck.wrt.OrdinaryValueTest.Customer;
import com.rey.modelquery.tck.wrt.OrdinaryValueTest.OrderRow;
import com.rey.modelquery.tck.wrt.TypeVariableWriteTest.BoundLinked;
import com.rey.modelquery.tck.wrt.TypeVariableWriteTest.PairKey;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Table;
import java.util.List;
import java.util.Optional;

/** A provider can report a classification and a mapping independently (AC-WRT-67). */
public class PartialWriteTest {

    public static class NoMapping extends WriteTraitsTest.Legacy {
        final HibernateProviderSupport provider = new HibernateProviderSupport();

        @Override
        public ForeignKeyColumn foreignKeyColumn(EntityManagerFactory emf, Class<?> entity, String path) {
            return provider.foreignKeyColumn(emf, entity, path);
        }
    }

    public static final class OuterOnly extends NoMapping {
        @Override
        public Optional<ForeignKeyMapping> foreignKeyMapping(EntityManagerFactory emf, Class<?> entity, String path) {
            return provider.foreignKeyMapping(emf, entity, path);
        }

        @Override
        public ForeignKeyColumn foreignKeyColumn(EntityManagerFactory emf, Class<?> entity, String path) {
            if (entity == ForeignKeyCopyWriteTest.PlainSource.class || entity == NestedKeyTest.JoinedLine.class
                    || entity == BoundLinked.class && path.startsWith("pair.")) {
                return ForeignKeyColumn.UNKNOWN;
            }
            return super.foreignKeyColumn(emf, entity, path);
        }
    }

    @TckTest
    void ac_wrt_67_a_parent_column_holds_the_id_even_without_a_mapping(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, Party.class, SoftTarget.class, JoinedBase.class, JoinedSub.class)) {
            p.jdbc("insert into mq_fkc_party(id,code,alt) values (8,1,2)");
            p.jdbc("insert into mq_fkc_jbase(id) values (7)");
            p.jdbc("insert into mq_fkc_jsub(id) values (7)");
            var root = TableField.root(JoinedSub.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var party = ColumnField.of(Long.class, root, "baseParty", Long.class);
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id)).set(party, 8L).all().build();
            NoTablesProviderSupport.serving(p.factory(), NoMapping.class, () -> p.factory().inTransaction(s ->
                    ModelQueryExecutor.create(s, JoinedSub.class, ModelQueryConfig.defaults()).update(update)));
            assertThat(p.rows("select id,base_party_id from mq_fkc_jbase")).containsExactly("7|8");
        }
    }

    @TckTest
    void ac_wrt_67_xml_can_change_a_nested_reference_from_code_to_id(TckDatabase db) {
        var cfg = NestedKeyTest.joinedParentConfiguration(true).setProperty("hibernate.hbm2ddl.auto", "create-drop");
        cfg.getProperties().put("jakarta.persistence.nonJtaDataSource", JoinTestSupport.dataSource(db));
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                s.createNativeMutationQuery("insert into mq_part48_customer(id,code) values (8,1)").executeUpdate();
                var root = TableField.root(NestedKeyTest.Row.class);
                var id = ColumnField.of(Long.class, root, "id", Long.class);
                var column = ColumnField.of(Long.class, root, "coded.order", NestedKeyTest.Customer.class);
                var customer = s.find(NestedKeyTest.Customer.class, 8L);
                var columns = InsertColumns.<Long, NestedKeyTest.Row>of(root).addKey(id, r -> r)
                        .add(column, r -> customer);
                ModelQueryExecutor.create(s, NestedKeyTest.Row.class, ModelQueryConfig.defaults())
                        .insert(ValuesInsert.builder(columns, Long.class, List.of(7L)).build());
                assertThat(s.createNativeQuery("select id,ca,cb from mq_part48_row", Object[].class).getSingleResult())
                        .containsExactly(7L, 8L, null);
            });
        }
    }

    @TckTest
    void ac_wrt_67_values_run_with_just_the_classification_or_just_the_mapping(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, Customer.class, OrderRow.class, Pair.class)) {
            p.jdbc("insert into mq_vk_source(id) values (7)");
            NoTablesProviderSupport.serving(p.factory(), NoMapping.class, () ->
                    write(p, OrderRow.class, "spot.customer", Long.class, 7L, "customer_id", "7"));
            assertThatThrownBy(() -> NoTablesProviderSupport.serving(p.factory(), NoTablesProviderSupport.class,
                    () -> {})).isInstanceOf(AssertionError.class).hasMessageContaining("Factory resolved");
        }
        try (var p = InsertProbes.withRoots(db, Customer.class, OrderRow.class, Pair.class)) {
            p.jdbc("insert into mq_vk_source(id) values (7)");
            p.jdbc("insert into mq_fkw_pair(a,b) values (1,2)");
            var key = new Key();
            key.a = 1L;
            key.b = 2L;
            // NoTablesProviderSupport reports both columns but no locality.
            NoTablesProviderSupport.serving(p.factory(), NoTablesProviderSupport.class, () ->
                    write(p, OrderRow.class, "spot.pair", Key.class, key, "fa,fb", "1|2"));
        }
    }

    @TckTest
    void ac_wrt_67_a_mapped_superclass_still_supplies_the_unanswered_key_parts(TckDatabase db) {
        try (var p = InsertProbes.withRoots(db, Customer.class, BoundLinked.class, TypeVariableWriteTest.Pair.class,
                TypeVariableWriteTest.Target.class, TypeVariableWriteTest.Hidden.class)) {
            p.jdbc("insert into mq_vk_source(id) values (7)");
            p.jdbc("insert into mq_tvw_pair(a,b) values (1,2)");
            NoTablesProviderSupport.serving(p.factory(), OuterOnly.class, () ->
                    write(p, BoundLinked.class, "pair", PairKey.class, new PairKey(1L, 2L), "pair_a,pair_b", "1|2"));
        }
    }

    private static <E, K> void write(InsertProbes p, Class<E> entity, String path, Class<K> type, K key,
            String columns, String expected) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, type);
        var ids = InsertColumns.<Long, E>of(root).addKey(id, r -> r);
        var source = TableField.root(Customer.class);
        var rows = ValuesInsert.builder(ids, Long.class, List.of(7L));
        var values = ValuesInsert.builder(ids.add(column, r -> key), Long.class, List.of(7L)).build();
        String table = entity.getAnnotation(Table.class).name();
        for (String form : List.of("values", "constant", "select", "bulk", "clear", "hit", "miss", "hitNull",
                "missNull")) {
            p.jdbc("delete from " + table);
            if (form.equals("bulk") || form.equals("hit")) {
                p.jdbc("insert into " + table + "(id) values (7)");
            }
            p.factory().inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
                if (form.equals("clear") || form.equals("hitNull")) {
                    executor.insert(values);
                }
                switch (form) {
                    case "values" -> executor.insert(values);
                    case "constant" -> executor.insert(rows.set(column, key).build());
                    case "select" -> executor.insert(ModelInsert.select(ids, source)
                            .map(id, ColumnField.of(Long.class, source, "id", Long.class))
                            .set(column, key).all().build());
                    case "bulk", "clear" -> {
                        var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
                        var assignment = form.equals("clear") ? update.setNull(column) : update.set(column, key);
                        var bulk = assignment.all().build();
                        if (entity == BoundLinked.class) {
                            // Bulk binds one path. Its type check sees the bound before any split key check.
                            assertThatThrownBy(() -> executor.update(bulk))
                                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1001))
                                    .hasMessageContaining("declared PairKey, entity attribute BoundLinked.pair "
                                            + "is PairKeyed");
                        } else {
                            executor.update(bulk);
                        }
                    }
                    case "hit", "miss" -> executor.insert(rows.onConflict(id).doUpdate(u -> u.set(column, key))
                            .anyUniqueKey().build());
                    case "hitNull", "missNull" -> executor.insert(rows.onConflict(id).doUpdate(u -> u.setNull(column))
                            .anyUniqueKey().build());
                    default -> throw new AssertionError(form);
                }
            });
            boolean empty = List.of("miss", "hitNull", "missNull").contains(form)
                    || (entity == BoundLinked.class ? form.equals("bulk") : form.equals("clear"));
            assertThat(p.rows("select id," + columns + " from " + table)).as("%s %s", path, form)
                    .containsExactly("7|" + (empty ? expected.replaceAll("[0-9]+", "null") : expected));
        }
    }
}
