package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyMapping.Storage;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.wrt.ForeignKeyColumnCountTest.Key;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.Struct;
import org.hibernate.cfg.Configuration;
import org.hibernate.type.SqlTypes;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class AggregateValueTest {
    @Table(name = "mq_agg48_customer")
    static class Customer {
        @Id Long id;
        Long code;
    }

    @Table(name = "mq_agg48_pair")
    static class Pair {
        @EmbeddedId Key id;
        Long x;
        Long y;
    }

    @Embeddable
    static class Document {
        @ManyToOne @JoinColumn(name = "fk") Customer buyer;
        @ManyToOne @JoinColumn(name = "alt", referencedColumnName = "code") Customer coded;
        @ManyToOne
        @JoinColumn(name = "fa", referencedColumnName = "a")
        @JoinColumn(name = "fb", referencedColumnName = "b")
        Pair pair;
        @ManyToOne
        @JoinColumn(name = "fx", referencedColumnName = "x")
        @JoinColumn(name = "fy", referencedColumnName = "y")
        Pair reference;
        Long stamp;
    }

    @Table(name = "mq_agg48_json")
    static class JsonRow {
        @Id Long id;
        @JdbcTypeCode(SqlTypes.JSON) Document payload;
    }

    @Table(name = "mq_agg48_struct")
    static class StructRow {
        @Id Long id;
        @Embedded @Struct(name = "mq_agg48_record") Document payload;
    }

    private final List<String> sql = new ArrayList<>();

    @Test
    void ac_wrt_64_postgresql_json_and_struct() throws Exception {
        var db = TckDatabases.get(TckTarget.postgresql("17"));
        check(db, JsonRow.class, "cast(? as jsonb)", "payload", false);
        check(db, StructRow.class, "jsonb_populate_record(null::mq_agg48_record,cast(? as jsonb))",
                "to_jsonb(payload)", false);
    }

    @Test
    void ac_wrt_64_h2_json() throws Exception {
        check(TckDatabases.get(TckTarget.h2()), JsonRow.class, "? format json", "payload", true);
    }

    @Test
    void ac_wrt_64_mysql_json() throws Exception {
        check(TckDatabases.get(TckTarget.mysql("8.4")), JsonRow.class, "cast(? as json)", "payload", true);
    }

    private <E> void check(TckDatabase db, Class<E> entity, String expression, String projection,
            boolean optional) throws Exception {
        // Register only in this unit. Some dialects cannot even boot these mappings.
        String mapping = """
                <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                    <entity class="%s" access="FIELD"/>
                    <entity class="%s" access="FIELD"/>
                    <entity class="%s" access="FIELD"/>
                </entity-mappings>
                """.formatted(Customer.class.getName(), Pair.class.getName(), entity.getName());
        var cfg = new Configuration().addInputStream(new ByteArrayInputStream(mapping.getBytes(StandardCharsets.UTF_8)))
                .setProperty("hibernate.connection.url", db.jdbcUrl()).setProperty("hibernate.connection.username",
                        db.username()).setProperty("hibernate.connection.password", db.password())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").setStatementInspector(statement -> {
                    sql.add(statement);
                    return statement;
                });
        String table = entity.getAnnotation(Table.class).name();
        SessionFactory sf;
        try {
            sf = cfg.buildSessionFactory();
        } catch (UnsupportedOperationException e) {
            if (!optional) {
                throw e;
            }
            assertThat(e).hasMessageContaining("Dialect does not support aggregateComponentAssignmentExpression");
            Assumptions.abort(e.getMessage());
            return;
        }
        try (sf; var c = db.getConnection(); var seed = c.createStatement()) {
            seed.executeUpdate("insert into mq_agg48_customer(id,code) values (1,12),(3,34)");
            seed.executeUpdate("insert into mq_agg48_pair(a,b,x,y) values (1,2,5,6),(3,4,7,8)");
            seed.executeUpdate("insert into " + table + "(id) values (7)");
            String query = "select " + projection + " from " + table + " where id=7";
            String rewrite = "update " + table + " set payload=" + expression + " where id=7";
            write(c, rewrite, 3, 34, 3, 4, 7, 8);
            var root = TableField.root(entity);
            var id = ColumnField.of(Long.class, root, "id", Long.class);
            var provider = new HibernateProviderSupport();
            var key = new Key();
            key.a = 1L;
            key.b = 2L;
            for (String name : List.of("pair", "reference", "buyer", "coded")) {
                boolean pair = name.equals("pair") || name.equals("reference");
                String path = "payload." + name;
                assertThat(provider.foreignKeyMapping(sf, entity, path)).as(path).contains(new ForeignKeyMapping(
                        pair ? 2 : 1, name.equals("pair") || name.equals("buyer"), false,
                        entity == StructRow.class ? Storage.STRUCT : Storage.DOCUMENT));
                if (pair && entity == StructRow.class) {
                    struct(sf, c, query, rewrite, key, path);
                    continue;
                }
                for (boolean clear : List.of(false, true)) {
                    sf.inTransaction(s -> {
                        var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
                        var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
                        if (pair) {
                            var column = ColumnField.of(Long.class, root, path, Pair.class);
                            var target = s.find(Pair.class, key);
                            sql.clear();
                            assertThatThrownBy(() -> executor.update((clear ? update.setNull(column)
                                    : update.set(column, target)).whereKey(7L).build()))
                                    .hasMessageContainingAll("MQ1004", "JSON or other document",
                                            "parameterized native update");
                            var keys = InsertColumns.<Long, E>of(root).addKey(id, r -> r);
                            var conflict = ValuesInsert.builder(keys, Long.class, List.of(7L)).onConflict(id)
                                    .doUpdate(u -> clear ? u.setNull(column) : u.set(column, target)).build();
                            assertThatThrownBy(() -> executor.insert(conflict))
                                    .hasMessageContainingAll("MQ1804", "JSON or other document",
                                            "parameterized native update");
                            assertThat(sql).isEmpty();
                        } else {
                            var column = ColumnField.of(Long.class, root, path, Customer.class);
                            var target = s.getReference(Customer.class, 1L);
                            sql.clear();
                            assertThat(executor.update((clear ? update.setNull(column) : update.set(column, target))
                                    .whereKey(7L).build())).isOne();
                            assertThat(sql).anySatisfy(q -> assertThat(q).contains("update ", "payload"));
                        }
                    });
                    Integer buyer = name.equals("buyer") && !clear ? 1 : null;
                    Integer code = name.equals("buyer") ? Integer.valueOf(34) : clear ? null : Integer.valueOf(12);
                    if (pair) {
                        read(c, query, 3, 34, 3, 4, 7, 8);
                    } else {
                        read(c, query, buyer, code, 3, 4, 7, 8);
                    }
                }
            }
            write(c, rewrite, 1, 12, 1, 2, 5, 6);
            read(c, query, 1, 12, 1, 2, 5, 6);
            throughMember(sf, c, entity, query, expression.replace("?", "?1"));
        }
    }

    /** An assignment sets the member a key path names. An insert replaces a whole document with it (AC-WRT-68). */
    private <E> void throughMember(SessionFactory sf, Connection c, Class<E> entity, String query,
            String document) throws SQLException {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var code = ColumnField.of(Long.class, root, "payload.coded.code", Long.class);
        var wrong = ColumnField.of(Long.class, root, "payload.coded.id", Long.class);
        var stamp = ColumnField.of(Long.class, root, "payload.stamp", Long.class);
        var keys = InsertColumns.<Long, E>of(root).addKey(id, r -> r);
        sf.inTransaction(s -> {
            var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
            var stored = ValuesInsert.builder(keys, Long.class, List.of(7L)).onConflict(id);
            executor.insert(stored.doUpdate(u -> u.set(code, 34L)).anyUniqueKey().build());
            var fresh = ValuesInsert.builder(keys, Long.class, List.of(8L));
            sql.clear();
            assertThatThrownBy(() -> executor.insert(stored.doUpdate(u -> u.set(wrong, 3L)).anyUniqueKey().build()))
                    .hasMessageContainingAll("MQ1002", "no foreign key column");
            assertThatThrownBy(() -> executor.insert(fresh.set(wrong, 3L).build()))
                    .hasMessageContainingAll("MQ1801", "no foreign key column");
            if (entity == StructRow.class) {
                executor.insert(fresh.set(code, 12L).set(stamp, 77L).build());
            } else {
                assertThatThrownBy(() -> executor.insert(fresh.set(code, 12L).build()))
                        .hasMessageContainingAll("MQ1801", "as the whole document that has the key",
                                "insert the document " + entity.getSimpleName()
                                        + ".payload with a parameterized native insert");
                assertThat(sql).isEmpty();
                s.createNativeMutationQuery("insert into mq_agg48_json(id,payload) values (8," + document + ")")
                        .setParameter(1, "{\"alt\":12,\"stamp\":77,\"fk\":null,\"fa\":null,\"fb\":null,"
                                + "\"fx\":null,\"fy\":null}").executeUpdate();
            }
        });
        read(c, query, 1, 34, 1, 2, 5, 6);
        read(c, query.replace("id=7", "id=8"), null, 12, null, null, null, null);
    }

    private void struct(SessionFactory sf, Connection c, String query, String rewrite, Key key, String path)
            throws SQLException {
        for (String form : List.of("bulk", "values", "constant", "hit", "miss")) {
            for (String input : List.of("id", "entity", "null")) {
                if (input.equals("id") && path.endsWith("reference")
                        || input.equals("null") && form.equals("constant")) {
                    continue;
                }
                boolean existing = form.equals("bulk") || form.equals("hit");
                try (var seed = c.createStatement()) {
                    seed.executeUpdate("delete from mq_agg48_struct");
                    if (existing) {
                        seed.executeUpdate("insert into mq_agg48_struct(id) values (7)");
                        write(c, rewrite, 3, 34, 3, 4, 7, 8);
                    }
                }
                sf.inTransaction(s -> {
                    if (input.equals("id")) {
                        writeStruct(s, form, path, Key.class, key);
                    } else {
                        writeStruct(s, form, path, Pair.class, input.equals("null") ? null : s.find(Pair.class, key));
                    }
                });
                boolean clear = input.equals("null");
                if (path.endsWith("pair")) {
                    read(c, query, existing ? 3 : null, existing ? 34 : null, clear ? null : 1, clear ? null : 2,
                            existing ? 7 : null, existing ? 8 : null);
                } else {
                    read(c, query, existing ? 3 : null, existing ? 34 : null, existing ? 3 : null,
                            existing ? 4 : null, clear ? null : 5, clear ? null : 6);
                }
            }
        }
        write(c, rewrite, 3, 34, 3, 4, 7, 8);
    }

    private <T> void writeStruct(Session s, String form, String path, Class<T> type, T value) {
        var root = TableField.root(StructRow.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, type);
        var stamp = ColumnField.of(Long.class, root, "payload.stamp", Long.class);
        var keys = InsertColumns.<Long, StructRow>of(root).addKey(id, r -> r).add(stamp, r -> 77L);
        var columns = keys.add(column, r -> value);
        var executor = ModelQueryExecutor.create(s, StructRow.class, ModelQueryConfig.defaults());
        sql.clear();
        switch (form) {
            case "bulk" -> {
                var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
                executor.update((value == null ? update.setNull(column) : update.set(column, value))
                        .whereKey(7L).build());
            }
            case "values" -> executor.insert(ValuesInsert.builder(columns, Long.class, List.of(7L)).build());
            case "constant" -> executor.insert(ValuesInsert.builder(keys, Long.class, List.of(7L))
                    .set(column, value).build());
            case "hit", "miss" -> executor.insert(ValuesInsert.builder(columns, Long.class, List.of(7L))
                    .onConflict(id).doUpdate(u -> value == null ? u.setNull(column) : u.set(column, value)).build());
            default -> throw new AssertionError(form);
        }
        assertThat(sql).as("%s %s %s", form, path, type).anyMatch(q -> q.contains("mq_agg48_struct"));
    }

    private static final List<String> MEMBERS = List.of("fk", "alt", "fa", "fb", "fx", "fy", "stamp");

    private void write(Connection c, String rewrite, Integer... values) throws SQLException {
        try (var statement = c.prepareStatement(rewrite)) {
            statement.setString(1, """
                    {"fk":%d,"alt":%d,"fa":%d,"fb":%d,"fx":%d,"fy":%d,"stamp":77}
                    """.formatted((Object[]) values));
            assertThat(statement.executeUpdate()).isOne();
        }
    }

    private void read(Connection c, String query, Integer... expected) throws SQLException {
        try (var statement = c.createStatement();
                var rows = statement.executeQuery(query)) {
            assertThat(rows.next()).isTrue();
            String data = rows.getString(1).replace(" ", "");
            var values = new ArrayList<>(java.util.Arrays.asList(expected));
            values.add(77);
            var entries = new ArrayList<String>();
            for (int i = 0; i < MEMBERS.size(); i++) {
                entries.add("\"" + MEMBERS.get(i) + "\":" + values.get(i));
            }
            assertThat(data.substring(1, data.length() - 1).split(","))
                    .containsExactlyInAnyOrderElementsOf(entries);
        }
    }
}
