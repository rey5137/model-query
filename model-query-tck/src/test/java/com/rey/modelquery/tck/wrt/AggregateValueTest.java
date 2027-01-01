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
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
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
import org.hibernate.exception.SQLGrammarException;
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
        Long marker;
        @JdbcTypeCode(SqlTypes.JSON) Document payload;
    }

    @Table(name = "mq_agg48_struct")
    static class StructRow {
        @Id Long id;
        @Embedded @Struct(name = "mq_agg48_record") Document payload;
    }

    @Embeddable
    static class Markup {
        @ManyToOne
        @JoinColumn(name = "fa", referencedColumnName = "a")
        @JoinColumn(name = "fb", referencedColumnName = "b")
        Pair pair;
        Long stamp;
    }

    @Table(name = "mq_agg64_xml")
    static class XmlRow {
        @Id Long id;
        @JdbcTypeCode(SqlTypes.SQLXML) Markup payload;
    }

    @Embeddable
    static class Holder {
        Long own;
        @JdbcTypeCode(SqlTypes.JSON) Document doc;
    }

    @Table(name = "mq_agg64_struct_json")
    static class StructJsonRow {
        @Id Long id;
        @Struct(name = "mq_agg64_holder", attributes = {"doc", "own"}) Holder payload;
    }

    @Embeddable
    static class Envelope {
        @Embedded Document doc;
        Long own;
    }

    @Table(name = "mq_agg64_deep")
    static class DeepRow {
        @Id Long id;
        @JdbcTypeCode(SqlTypes.JSON) Envelope payload;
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

    /** Hibernate 6.6 has no XML aggregate on PostgreSQL. */
    @Test
    void ac_wrt_69_an_xml_document_keeps_its_members() throws Exception {
        Assumptions.assumeTrue(InsertProbes.hibernateMajor() != 6, "no XML aggregate on PostgreSQL");
        var db = TckDatabases.get(TckTarget.postgresql("17"));
        try (var sf = boot(db, XmlRow.class); var c = db.getConnection(); var statement = c.createStatement()) {
            statement.executeUpdate("insert into mq_agg48_pair(a,b,x,y) values (1,2,5,6)");
            statement.executeUpdate("insert into mq_agg64_xml(id,payload) values (7,"
                    + "xml '<e><fa>3</fa><fb>4</fb><stamp>77</stamp></e>')");
            for (boolean bulk : List.of(true, false)) {
                refusedForms(sf, XmlRow.class, "payload.pair");
                rewritten(sf, XmlRow.class, "XmlRow", "payload.pair", bulk, 1L, 2L);
                try (var rows = statement.executeQuery("select payload from mq_agg64_xml")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString(1)).isEqualTo("<e><fa>1</fa><fb>2</fb><stamp>77</stamp></e>");
                }
                statement.executeUpdate("update mq_agg64_xml set payload="
                        + "xml '<e><fa>3</fa><fb>4</fb><stamp>77</stamp></e>'");
            }
        }
    }

    private static final String DOCUMENT = "{\"fk\":3,\"alt\":34,\"fa\":3,\"fb\":4,\"fx\":7,\"fy\":8,\"stamp\":77}";

    /** 6.6 assigns {@code NULL} to the whole document for each key column, which a struct's attribute accepts. */
    @Test
    void ac_wrt_69_a_null_key_keeps_a_document_inside_a_struct() throws Exception {
        nested(TckDatabases.get(TckTarget.postgresql("17")), StructJsonRow.class, "(payload).doc",
                "update mq_agg64_struct_json set payload.doc=cast(? as jsonb)");
    }

    @Test
    void ac_wrt_69_a_document_member_below_an_embeddable_names_only_the_native_update() throws Exception {
        nested(TckDatabases.get(TckTarget.postgresql("17")), DeepRow.class, "payload->'doc'",
                "update mq_agg64_deep set payload=jsonb_build_object('doc',cast(? as jsonb),'own',5)");
    }

    /** 7.x builds the whole document of H2 and MySQL from the one member a copy names. */
    @Test
    void ac_wrt_69_a_copy_below_an_embeddable_of_a_document_is_refused_on_h2() throws Exception {
        Assumptions.assumeTrue(InsertProbes.hibernateMajor() != 6, "6.6 cannot boot a JSON aggregate on H2");
        nested(TckDatabases.get(TckTarget.h2()), DeepRow.class, "payload",
                "update mq_agg64_deep set payload=? format json");
    }

    private <E> void nested(TckDatabase db, Class<E> entity, String projection, String write) throws Exception {
        String table = entity.getAnnotation(Table.class).name();
        boolean h2 = projection.equals("payload");
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var pair = ColumnField.of(Long.class, root, "payload.doc.pair", Pair.class);
        var buyer = ColumnField.of(Long.class, root, "payload.doc.buyer", Customer.class);
        try (var sf = boot(db, entity); var c = db.getConnection(); var statement = c.createStatement()) {
            assertThat(new HibernateProviderSupport().foreignKeyMapping(sf, entity, "payload.doc.pair"))
                    .contains(new ForeignKeyMapping(2, true, false, Storage.NESTED_DOCUMENT));
            statement.executeUpdate("insert into mq_agg48_pair(a,b,x,y) values (1,2,5,6),(3,4,7,8)");
            statement.executeUpdate("insert into mq_agg48_customer(id,code) values (1,12),(3,34)");
            statement.executeUpdate("insert into " + table + "(id) values (7)");
            String document = h2 ? "{\"doc\":" + DOCUMENT + ",\"own\":5}" : DOCUMENT;
            try (var seed = c.prepareStatement(write)) {
                seed.setString(1, document);
                assertThat(seed.executeUpdate()).isOne();
            }
            String query = "select " + projection + " from " + table;
            var before = members(statement, query);
            sf.inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
                var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
                sql.clear();
                assertThatThrownBy(() -> executor.update(update.setNull(pair).all().build()))
                        .hasMessageContainingAll("MQ1004", "payload.doc.pair", "document", "native update")
                        .hasMessageNotContaining("each id attribute");
                assertThatThrownBy(() -> executor.update(update.setExpression(pair, (old, cb) -> old).all().build()))
                        .hasMessageContainingAll("MQ1609", "payload.doc.pair", "document", "native update")
                        .hasMessageNotContaining("each id attribute");
                assertThatThrownBy(() -> executor.update(update.setExpression(buyer, (old, cb) -> old).all()
                        .build())).hasMessageContainingAll("MQ1609", "payload.doc.buyer",
                                "replaces other members", "native update");
                assertThat(sql).isEmpty();
            });
            assertThat(members(statement, query)).isEqualTo(before);
            try (var seed = c.prepareStatement(write)) {
                seed.setString(1, document.replace("\"fa\":3,\"fb\":4", "\"fa\":null,\"fb\":null"));
                assertThat(seed.executeUpdate()).isOne();
            }
            before.removeAll(List.of("\"fa\":3", "\"fb\":4"));
            before.addAll(List.of("\"fa\":null", "\"fb\":null"));
            assertThat(members(statement, query)).containsExactlyInAnyOrderElementsOf(before);
        }
    }

    private static List<String> members(java.sql.Statement statement, String query) throws SQLException {
        try (var rows = statement.executeQuery(query)) {
            assertThat(rows.next()).isTrue();
            return new ArrayList<>(List.of(rows.getString(1).replaceAll("[ {}]|\"doc\":", "").split(",")));
        }
    }

    private SessionFactory boot(TckDatabase db, Class<?> entity) {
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
        return cfg.buildSessionFactory();
    }

    private <E> void check(TckDatabase db, Class<E> entity, String expression, String projection,
            boolean optional) throws Exception {
        String table = entity.getAnnotation(Table.class).name();
        SessionFactory sf;
        try {
            sf = boot(db, entity);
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
                if (pair) {
                    document(sf, c, path, query, rewrite);
                    continue;
                }
                for (boolean clear : List.of(false, true)) {
                    sf.inTransaction(s -> {
                        var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
                        var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
                        var column = ColumnField.of(Long.class, root, path, Customer.class);
                        var target = s.getReference(Customer.class, 1L);
                        sql.clear();
                        assertThat(executor.update((clear ? update.setNull(column) : update.set(column, target))
                                .whereKey(7L).build())).isOne();
                        assertThat(sql).anySatisfy(q -> assertThat(q).contains("update ", "payload"));
                    });
                    Integer buyer = name.equals("buyer") && !clear ? 1 : null;
                    Integer code = name.equals("buyer") ? Integer.valueOf(34) : clear ? null : Integer.valueOf(12);
                    read(c, query, buyer, code, 3, 4, 7, 8);
                }
            }
            write(c, rewrite, 1, 12, 1, 2, 5, 6);
            read(c, query, 1, 12, 1, 2, 5, 6);
            throughMember(sf, c, entity, query, expression.replace("?", "?1"));
        }
    }

    /** From 7 a whole key lands in the first member. 6.6 writes it if the update sets another column too. */
    private void document(SessionFactory sf, Connection c, String path, String query, String rewrite)
            throws SQLException {
        boolean byId = path.endsWith("pair");
        insertReachesHibernate(sf, path);
        if (InsertProbes.hibernateMajor() == 6) {
            whole(sf, path, false);
            whole(sf, path, true);
            read(c, query, 3, 34, byId ? 1 : 3, byId ? 2 : 4, byId ? 7 : 5, byId ? 8 : 6);
            write(c, rewrite, 3, 34, 3, 4, 7, 8);
        } else {
            refusedForms(sf, JsonRow.class, path);
            read(c, query, 3, 34, 3, 4, 7, 8);
        }
        if (!byId) {
            return;
        }
        for (boolean bulk : List.of(true, false)) {
            rewritten(sf, JsonRow.class, "JsonRow", path, bulk, 1L, 2L);
            read(c, query, 3, 34, 1, 2, 7, 8);
            rewritten(sf, JsonRow.class, "JsonRow", path, bulk, null, null);
            read(c, query, 3, 34, null, null, 7, 8);
            try (var statement = c.createStatement()) {
                statement.executeUpdate("update mq_agg48_json set payload=null");
                rewritten(sf, JsonRow.class, "JsonRow", path, bulk, 1L, 2L);
                try (var rows = statement.executeQuery(query)) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString(1).replace(" ", "")).contains("\"fa\":1", "\"fb\":2");
                }
            }
            write(c, rewrite, 3, 34, 3, 4, 7, 8);
        }
    }

    private void insertReachesHibernate(SessionFactory sf, String path) {
        var root = TableField.root(JsonRow.class);
        var column = ColumnField.of(Long.class, root, path, Pair.class);
        var columns = InsertColumns.<Long, JsonRow>of(root)
                .addKey(ColumnField.of(Long.class, root, "id", Long.class), r -> r);
        assertThatThrownBy(() -> sf.inTransaction(s -> {
            var target = s.createQuery("from AggregateValueTest$Pair p where p.id.a=1", Pair.class).getSingleResult();
            ModelQueryExecutor.create(s, JsonRow.class, ModelQueryConfig.defaults())
                    .insert(ValuesInsert.builder(columns.add(column, r -> target), Long.class, List.of(9L)).build());
        })).as(path).isInstanceOf(SQLGrammarException.class);
    }

    private void whole(SessionFactory sf, String path, boolean both) {
        var root = TableField.root(JsonRow.class);
        var column = ColumnField.of(Long.class, root, path, Pair.class);
        var marker = ColumnField.of(Long.class, root, "marker", Long.class);
        Runnable write = () -> sf.inTransaction(s -> {
            var target = s.createQuery("from AggregateValueTest$Pair p where p.id.a=1", Pair.class).getSingleResult();
            var update = ModelUpdate.builder(root)
                    .primaryKey(PrimaryKey.of(ColumnField.of(Long.class, root, "id", Long.class)))
                    .set(column, target);
            ModelQueryExecutor.create(s, JsonRow.class, ModelQueryConfig.defaults())
                    .update((both ? update.set(marker, 5L) : update).whereKey(7L).build());
        });
        if (both) {
            write.run();
        } else {
            assertThatThrownBy(write::run).as(path).isInstanceOf(SQLGrammarException.class);
        }
    }

    /** Every form that assigns the whole key, by its entity, its id or the path of its id. */
    private <E> void refusedForms(SessionFactory sf, Class<E> entity, String path) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var column = ColumnField.of(Long.class, root, path, Pair.class);
        var byId = ColumnField.of(Long.class, root, path, Key.class);
        var idPath = ColumnField.of(Long.class, root, path + ".id", Key.class);
        boolean referencesId = path.endsWith("pair");
        var key = new Key();
        key.a = 1L;
        key.b = 2L;
        var insert = ValuesInsert.builder(InsertColumns.<Long, E>of(root).addKey(id, r -> r), Long.class, List.of(7L))
                .onConflict(id);
        sf.inTransaction(s -> {
            var executor = ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults());
            var target = s.createQuery("from AggregateValueTest$Pair p where p.id.a=1", Pair.class).getSingleResult();
            var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id));
            sql.clear();
            var bulk = List.of(update.set(column, target), update.setNull(column),
                    update.setExpression(column, (stored, cb) -> stored));
            for (int i = 0; i < bulk.size(); i++) {
                var command = bulk.get(i).whereKey(7L).build();
                assertThatThrownBy(() -> executor.update(command)).as("%s %s", path, i)
                        .hasMessageContainingAll(i == 2 ? "MQ1609" : "MQ1004", "first", "document",
                                referencesId ? "JPQL update that assigns each id attribute" : "native update");
            }
            var conflicts = new ArrayList<>(List.of(insert.doUpdate(u -> u.set(column, target)),
                    insert.doUpdate(u -> u.setNull(column)),
                    insert.doUpdate(u -> u.setExpression(column, (stored, in, cb) -> stored))));
            if (referencesId) {
                conflicts.addAll(List.of(insert.doUpdate(u -> u.set(byId, key)),
                        insert.doUpdate(u -> u.setExpression(byId, (stored, in, cb) -> stored)),
                        insert.doUpdate(u -> u.set(idPath, key)),
                        insert.doUpdate(u -> u.setExpression(idPath, (stored, in, cb) -> stored))));
            }
            for (int i = 0; i < conflicts.size(); i++) {
                var command = conflicts.get(i).anyUniqueKey().build();
                var refusal = assertThatThrownBy(() -> executor.insert(command)).as("%s %s", path, i);
                if (i == 2 || i == 4) {
                    refusal.hasMessageContainingAll("MQ1804", path, "several columns", "setExpression",
                            referencesId ? "assign its attributes one by one" : "loaded target entity");
                } else {
                    refusal.hasMessageContainingAll("MQ1804", "first", "document",
                            referencesId ? "assign each id attribute separately in doUpdate" : "native update");
                }
            }
            assertThat(sql).isEmpty();
        });
    }

    private <E> void rewritten(SessionFactory sf, Class<E> entity, String name, String path, boolean bulk, Long a,
            Long b) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        sf.inTransaction(s -> {
            if (bulk) {
                String target = "r." + path + ".id.";
                assertThat(s.createMutationQuery("update AggregateValueTest$" + name + " r set " + target + "a=:a, "
                        + target + "b=:b").setParameter("a", a, Long.class).setParameter("b", b, Long.class)
                        .executeUpdate()).isOne();
                return;
            }
            var left = ColumnField.of(Long.class, root, path + ".id.a", Long.class);
            var right = ColumnField.of(Long.class, root, path + ".id.b", Long.class);
            ModelQueryExecutor.create(s, entity, ModelQueryConfig.defaults()).insert(ValuesInsert.builder(
                    InsertColumns.<Long, E>of(root).addKey(id, r -> r), Long.class, List.of(7L)).onConflict(id)
                    .doUpdate(u -> a == null ? u.setNull(left).setNull(right) : u.set(left, a).set(right, b))
                    .anyUniqueKey().build());
        });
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

    /** A struct's members are columns, so 6.6 repeats the first and 7 copies each. */
    private void structCopy(SessionFactory sf, Connection c, String query, String rewrite, Key key)
            throws SQLException {
        var root = TableField.root(StructRow.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var pair = ColumnField.of(Long.class, root, "payload.pair", Pair.class);
        var buyer = ColumnField.of(Long.class, root, "payload.buyer", Customer.class);
        var columns = InsertColumns.<Long, StructRow>of(root).addKey(id, r -> r);
        for (boolean bulk : List.of(true, false)) {
            write(c, rewrite, 3, 34, 3, 4, 7, 8);
            Runnable copy = () -> sf.inTransaction(s -> {
                var executor = ModelQueryExecutor.create(s, StructRow.class, ModelQueryConfig.defaults());
                if (bulk) {
                    executor.update(ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                            .setExpression(buyer, (stored, cb) -> stored)
                            .setExpression(pair, (stored, cb) -> stored).whereKey(7L).build());
                } else {
                    var target = s.find(Pair.class, key);
                    executor.insert(ValuesInsert.builder(columns.add(pair, r -> target), Long.class, List.of(7L))
                            .onConflict(id).doUpdate(u -> u.setExpression(buyer, (stored, in, cb) -> stored)
                                    .setExpression(pair, (stored, in, cb) -> in)).build());
                }
            });
            if (!bulk) {
                assertThatThrownBy(copy::run).hasMessageContainingAll("MQ1804", "several columns",
                        "StructRow.payload.pair.id.a", "StructRow.payload.pair.id.b");
                read(c, query, 3, 34, 3, 4, 7, 8);
            } else if (InsertProbes.hibernateMajor() == 6) {
                assertThatThrownBy(copy::run).hasMessageContainingAll("MQ1609", "repeats the first",
                        "each id attribute");
                read(c, query, 3, 34, 3, 4, 7, 8);
            } else {
                copy.run();
                read(c, query, 3, 34, 3, 4, 7, 8);
            }
        }
        write(c, rewrite, 3, 34, 3, 4, 7, 8);
    }

    private void struct(SessionFactory sf, Connection c, String query, String rewrite, Key key, String path)
            throws SQLException {
        if (path.endsWith("pair")) {
            structCopy(sf, c, query, rewrite, key);
        }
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
