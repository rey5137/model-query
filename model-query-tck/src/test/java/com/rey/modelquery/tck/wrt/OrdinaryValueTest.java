package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ForeignKeyLookup;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyMapping.Storage;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Compound;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.GenericId;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Key;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Pair;
import com.rey.modelquery.tck.wrt.TypeVariableWriteTest.BoundLinked;
import com.rey.modelquery.tck.wrt.TypeVariableWriteTest.CopyRow;
import com.rey.modelquery.tck.wrt.TypeVariableWriteTest.Hidden;
import com.rey.modelquery.tck.wrt.TypeVariableWriteTest.Keyed;
import com.rey.modelquery.tck.wrt.TypeVariableWriteTest.PairHolder;
import com.rey.modelquery.tck.wrt.TypeVariableWriteTest.PairKey;
import com.rey.modelquery.tck.wrt.TypeVariableWriteTest.PairKeyed;
import com.rey.modelquery.tck.wrt.TypeVariableWriteTest.Place;
import com.rey.modelquery.tck.wrt.TypeVariableWriteTest.Target;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

class OrdinaryValueTest {
    @Entity @Table(name = "mq_vk_source")
    static class Customer {
        @Id Long id;
    }

    @Embeddable
    static class Spot {
        @ManyToOne @JoinColumn(name = "customer_id") Customer customer;
        @ManyToOne @JoinColumn(name = "fa", referencedColumnName = "a")
        @JoinColumn(name = "fb", referencedColumnName = "b") Pair pair;
    }

    @Entity @Table(name = "mq_vk_plain")
    static class OrderRow {
        @Id Long id;
        @Embedded Spot spot;
        @ManyToOne Pair parent;
    }

    private final List<String> sql = new ArrayList<>();

    @Test
    void ac_wrt_64_ordinary_keys_fill_every_column_in_every_write() {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:ordinarykeys")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .addAnnotatedClass(Customer.class).addAnnotatedClass(Pair.class).addAnnotatedClass(OrderRow.class)
                .setStatementInspector(statement -> {
                    sql.add(statement);
                    return statement;
                });
        var key = new Key();
        key.a = 1L;
        key.b = 2L;
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                s.createNativeMutationQuery("insert into mq_vk_source values (7)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_fkw_pair(a,b) values (1,2)").executeUpdate();
            });
            check(sf, "spot.customer", Customer.class, Long.class, 7L, "customer_id");
            check(sf, "spot.pair", Pair.class, Key.class, key, "fa,fb");
            for (String form : List.of("bulk", "values", "constant", "select", "persist", "hit", "miss")) {
                sf.inTransaction(s -> run(s, "parent", Key.class, key, true, "parent_a,parent_b", form));
                sf.inTransaction(s -> run(s, "parent", Key.class, null, true, "parent_a,parent_b", form));
            }
            incomplete(sf, key);
            // A root association typed as the entity binds parent.id unsplit, even when its value is null.
            for (String form : List.of("values", "hit", "miss")) {
                sf.inTransaction(s -> run(s, "parent", Pair.class, null, false, "parent_a,parent_b", form));
            }
        }
    }

    private void incomplete(SessionFactory sf, Key key) {
        // A provider that reports just one column cannot account for both rendered id parts.
        var root = TableField.root(OrderRow.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var keys = InsertColumns.<Long, OrderRow>of(root).addKey(id, r -> r);
        var typed = ColumnField.of(Long.class, root, "spot.pair", Key.class);
        var split = ValuesInsert.builder(keys.add(typed, r -> key), Long.class, List.of(8L)).build();
        record Report(int width, ForeignKeyLookup.Answer rootAnswer) implements ForeignKeyLookup {
            @Override
            public Answer answer(Class<?> type, String path) {
                return path.equals("spot.pair") ? rootAnswer : Answer.LOCAL_COLUMN;
            }
            @Override
            public Optional<ForeignKeyMapping> mapping(Class<?> type, String path) {
                return Optional.of(new ForeignKeyMapping(width, true, false, Storage.COLUMNS));
            }
        }
        var cb = sf.getCriteriaBuilder();
        var options = RenderOptions.portable();
        var narrow = new Report(1, ForeignKeyLookup.Answer.LOCAL_COLUMN);
        var unknown = new Report(2, ForeignKeyLookup.Answer.UNKNOWN);
        sql.clear();
        assertThatThrownBy(() -> split.checkForeignKeys(cb, options, sf.getMetamodel(), narrow))
                .hasMessageContainingAll("MQ1801", "parts cover 2", "foreign key has 1", "native insert");
        // No locality answer contradicts the two reported columns.
        split.checkForeignKeys(cb, options, sf.getMetamodel(), unknown);
        assertThat(sql).isEmpty();
        sf.inTransaction(s -> {
            assertThat(s.createNativeMutationQuery("insert into mq_vk_plain(id,fa,fb) values (8,:a,:b)")
                    .setParameter("a", key.a).setParameter("b", key.b).executeUpdate()).isOne();
            assertThat(s.createNativeQuery("select fa,fb from mq_vk_plain where id=8", Object[].class)
                    .getSingleResult()).containsExactly(1L, 2L);
        });
    }

    private <E, K> void check(SessionFactory sf, String path, Class<E> entity, Class<K> type, K key, String names) {
        for (String form : List.of("bulk", "values", "constant", "select", "persist", "hit", "miss")) {
            sf.inTransaction(s -> run(s, path, type, key, true, names, form));
            sf.inTransaction(s -> run(s, path, type, null, true, names, form));
            sf.inTransaction(s -> {
                E loaded = s.find(entity, key);
                assertThat(loaded).isNotNull();
                run(s, path, entity, loaded, false, names, form);
            });
            sf.inTransaction(s -> run(s, path, entity, null, false, names, form));
            sf.inTransaction(s -> {
                E reference = s.getReference(entity, key);
                assertThat(Hibernate.isInitialized(reference)).isFalse();
                run(s, path, entity, reference, false, names, form);
            });
        }
    }

    private <T> void run(Session s, String path, Class<T> type, T value, boolean byId, String names, String form) {
        String label = path + " " + type.getSimpleName() + " " + form;
        s.createNativeMutationQuery("delete from mq_vk_plain").executeUpdate();
        boolean single = names.equals("customer_id");
        if (form.equals("bulk") || form.equals("hit")) {
            String old = value != null ? (single ? "null" : "null,null") : (single ? "7" : "1,2");
            s.createNativeMutationQuery("insert into mq_vk_plain(id," + names + ") values (7," + old + ")")
                    .executeUpdate();
        }
        var root = TableField.root(OrderRow.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, type);
        var keys = InsertColumns.<Long, OrderRow>of(root).addKey(id, row -> row);
        var columns = keys.add(column, row -> value);
        var executor = ModelQueryExecutor.create(s, OrderRow.class, ModelQueryConfig.defaults());
        var rows = ValuesInsert.builder(keys, Long.class, List.of(7L));
        var source = TableField.root(Customer.class);
        var sourceId = ColumnField.of(Long.class, source, "id", Long.class);
        sql.clear();
        if (form.equals("select") && (!byId || value == null) || form.equals("constant") && value == null) {
            assertThatThrownBy(() -> {
                if (form.equals("select")) {
                    executor.insert(ModelInsert.select(keys, source).map(id, sourceId)
                            .set(column, value).all().build());
                } else {
                    executor.insert(rows.set(column, value).build());
                }
            }).as(label).isInstanceOf(ModelQueryDefinitionException.class)
                    .hasMessageContaining(value == null ? "MQ1603" : "MQ1801");
            assertThat(sql).isEmpty();
            return;
        }
        switch (form) {
            case "bulk" -> {
                var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
                executor.update((value == null ? update.setNull(column) : update.set(column, value)).whereKey(7L)
                        .build());
            }
            case "values" -> executor.insert(ValuesInsert.builder(columns, Long.class, List.of(7L)).build());
            case "constant" -> executor.insert(rows.set(column, value).build());
            case "select" -> executor.insert(ModelInsert.select(keys, source).map(id, sourceId)
                    .set(column, value).all().build());
            case "persist" -> executor.persist(ModelPersist.of(columns, Long.class, 7L));
            case "hit", "miss" -> executor.insert(rows.onConflict(id).doUpdate(u ->
                    value == null ? u.setNull(column) : u.set(column, value)).build());
            default -> throw new AssertionError(form);
        }
        s.flush();
        assertThat(sql).as(label).anySatisfy(statement -> {
            assertThat(statement).matches("(?is)(insert into|update|merge into) mq_vk_plain.*");
            for (String name : names.split(",")) {
                assertThat(statement).contains(statement.startsWith("insert") ? name : name + "=");
            }
        });
        boolean empty = value == null || form.equals("miss");
        var stored = s.createNativeQuery("select id," + names + " from mq_vk_plain", Object[].class)
                .getSingleResult();
        if (single) {
            assertThat(stored).as(label).containsExactly(7L, empty ? null : 7L);
        } else {
            assertThat(stored).as(label).containsExactly(7L, empty ? null : 1L, empty ? null : 2L);
        }
    }

    @Entity @Table(name = "mq_vk_implicit")
    static class ByClass extends CopyRow {
        @Embedded Place<Compound> spot;
    }

    @Entity @Table(name = "mq_vk_generic")
    static class ByVariable extends CopyRow {
        @Embedded Place<GenericId> spot;
    }

    @Test
    void ac_wrt_64_where_counts_the_key_columns_without_changing_the_bind_budget() {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:implicitkeys")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .setStatementInspector(statement -> {
                    sql.add(statement);
                    return statement;
                });
        List.of(PairHolder.class, TypeVariableWriteTest.Pair.class, ByClass.class, Compound.class,
                ByVariable.class, GenericId.class).forEach(cfg::addAnnotatedClass);
        try (var sf = cfg.buildSessionFactory()) {
            where(sf, PairHolder.class, TypeVariableWriteTest.Pair.class);
            where(sf, ByClass.class, Compound.class);
            where(sf, ByVariable.class, GenericId.class);
            noParts(sf);
        }
    }

    @Test
    void ac_wrt_64_a_copy_can_still_take_an_id_inherited_from_the_type_bound() {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:boundcopy")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .addAnnotatedClass(BoundLinked.class).addAnnotatedClass(Target.class)
                .addAnnotatedClass(Hidden.class).addAnnotatedClass(TypeVariableWriteTest.Pair.class)
                .setStatementInspector(statement -> {
                    sql.add(statement);
                    return statement;
                });
        try (var sf = cfg.buildSessionFactory()) {
            sf.inTransaction(s -> {
                s.createNativeMutationQuery("insert into mq_tvw_target(id,code) values (3,34)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_tvw_pair(a,b) values (3,4)").executeUpdate();
                s.createNativeMutationQuery("insert into mq_tvw_bound_linked(id,link_id,pair_a,pair_b) "
                        + "values(7,3,3,4)").executeUpdate();
                var root = TableField.root(BoundLinked.class);
                var id = ColumnField.of(Long.class, root, "id", Long.class);
                var link = ColumnField.of(Long.class, root, "link", Keyed.class);
                var pair = ColumnField.of(Long.class, root, "pair", PairKeyed.class);
                var values = InsertColumns.<Long, BoundLinked>of(root).addKey(id, r -> r)
                        .add(link, r -> null).add(pair, r -> null);
                var insert = ValuesInsert.builder(values, Long.class, List.of(7L)).onConflict(id)
                        .doUpdate(u -> u.setFromRow(link).setFromRow(pair)).anyUniqueKey().build();
                sql.clear();
                ModelQueryExecutor.create(s, BoundLinked.class, ModelQueryConfig.defaults()).insert(insert);
                assertThat(sql).singleElement().satisfies(q -> assertThat(q).contains("link_id", "pair_a", "pair_b"));
                assertThat(s.createNativeQuery("select link_id,pair_a,pair_b from mq_tvw_bound_linked where id=7",
                        Object[].class).getSingleResult()).containsExactly(null, null, null);
                s.createNativeMutationQuery("insert into mq_tvw_pair(a,b) values (1,2)").executeUpdate();
                var byId = ColumnField.of(Long.class, root, "pair", PairKey.class);
                var pairKey = new PairKey(1L, 2L);
                var byIdInsert = ValuesInsert.builder(InsertColumns.<Long, BoundLinked>of(root).addKey(id, r -> r)
                        .add(byId, r -> pairKey), Long.class, List.of(8L)).build();
                sql.clear();
                ModelQueryExecutor.create(s, BoundLinked.class, ModelQueryConfig.defaults()).insert(byIdInsert);
                assertThat(sql).singleElement().asString().contains("pair_a", "pair_b");
                assertThat(s.createNativeQuery("select pair_a,pair_b from mq_tvw_bound_linked where id=8",
                        Object[].class).getSingleResult()).containsExactly(1L, 2L);
            });
        }
    }

    private void noParts(SessionFactory sf) {
        sf.inTransaction(s -> {
            var root = TableField.root(ByClass.class);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var parent = ColumnField.of(Long.class, root, "spot.parent", Object.class);
            var keys = InsertColumns.<Long, ByClass>of(root).addKey(id, r -> r);
            var value = new Key();
            value.a = 1L;
            value.b = 2L;
            var rows = ValuesInsert.builder(keys.add(parent, r -> value), Long.class, List.of(8L)).build();
            var executor = ModelQueryExecutor.create(s, ByClass.class, ModelQueryConfig.defaults());
            sql.clear();
            ForeignKeyLookup absent = (type, path) -> ForeignKeyLookup.Answer.UNKNOWN;
            assertThatThrownBy(() -> rows.checkForeignKeys(s.getCriteriaBuilder(), RenderOptions.portable(),
                    s.getMetamodel(), absent))
                    .hasMessageContainingAll("MQ1801", "no writable key parts");
            assertThatThrownBy(() -> executor.insert(rows))
                    .hasMessageContainingAll("MQ1801", "no writable key parts", "parameterized native insert");
            var conflict = ValuesInsert.builder(keys, Long.class, List.of(7L));
            assertThatThrownBy(() -> executor.insert(conflict.onConflict(id)
                    .doUpdate(u -> u.set(parent, value)).build())).hasMessageContainingAll("MQ1804", "no writable");
            assertThatThrownBy(() -> executor.insert(conflict.onConflict(id)
                    .doUpdate(u -> u.setNull(parent)).build())).hasMessageContainingAll("MQ1804", "no writable");
            assertThat(sql).isEmpty();
            assertThat(s.createNativeMutationQuery("insert into mq_vk_implicit(id,parent_a,parent_b) "
                    + "values (8,:a,:b)").setParameter("a", value.a).setParameter("b", value.b).executeUpdate())
                    .isOne();
            assertThat(s.createNativeMutationQuery("update mq_vk_implicit set parent_a=:a,parent_b=:b where id=7")
                    .setParameter("a", value.a).setParameter("b", value.b).executeUpdate()).isOne();
            assertThat(s.createNativeQuery("select parent_a,parent_b from mq_vk_implicit", Object[].class)
                    .getResultList()).hasSize(2).allSatisfy(row -> assertThat(row).containsExactly(1L, 2L));
        });
    }

    private <E, T> void where(SessionFactory sf, Class<E> entity, Class<T> target) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var parent = ColumnField.of(Long.class, root, "spot.parent", target);
        var keys = InsertColumns.<Long, E>of(root).addKey(id, r -> r);
        String table = entity.getAnnotation(Table.class).name();
        String source = target.getAnnotation(Table.class).name();
        sf.inTransaction(s -> {
            s.createNativeMutationQuery("insert into " + source + " (a,b) values (1,2)").executeUpdate();
            s.createNativeMutationQuery("insert into " + table + " (id,parent_a,parent_b) values (7,1,2)")
                    .executeUpdate();
            var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
            var rows = ValuesInsert.builder(keys, Long.class, List.of(7L));
            var rejected = rows.onConflict(id).doUpdate(u -> u.setNull(parent)
                    .where(f -> f.isNotNull(parent))).build();
            sql.clear();
            assertThatThrownBy(() -> executor.insert(rejected)).isInstanceOf(ModelQueryDefinitionException.class)
                    .hasMessageContainingAll("MQ1804", "spot.parent", "several columns", "on another column");
            assertThat(sql).isEmpty();
            var allowed = rows.onConflict(id).doUpdate(u -> u.setNull(parent).where(f -> f.eq(id, 7L)))
                    .keepVersion().build();
            assertThat(allowed.conflictRepeatedBinds(sf.getMetamodel(), List.of())).isOne();
            assertThat(allowed.conflictBinds(sf.getMetamodel(), List.of())).isEqualTo(3);
            executor.insert(allowed);
            assertThat(sql).singleElement().asString().contains("parent_a=", "parent_b=");
            assertThat(s.createNativeQuery("select parent_a,parent_b from " + table + " where id=7", Object[].class)
                    .getSingleResult()).containsExactly(null, null);
        });
    }
}
