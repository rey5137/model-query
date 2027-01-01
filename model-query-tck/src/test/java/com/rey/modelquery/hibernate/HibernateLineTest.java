package com.rey.modelquery.hibernate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import com.rey.modelquery.tck.harness.TckVendor;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.ConstraintMode;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.Serializable;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.Struct;
import org.hibernate.cfg.Configuration;
import org.hibernate.exception.SQLGrammarException;
import org.hibernate.type.SqlTypes;

/**
 * What the running Hibernate does with plain HQL, which {@link HibernateLine} and the write facts state (D-440). A
 * failure after an upgrade means Hibernate changed: correct the fact, not the expected row.
 */
class HibernateLineTest {

    @Embeddable
    static class LineKey implements Serializable {
        Long a;
        Long b;
    }

    @Entity
    @Table(name = "mq_line64_pair")
    static class LinePair {
        @EmbeddedId LineKey id;
        Long x;
        Long y;
    }

    @Embeddable
    static class LineAddress {
        String city;
        String zip;
    }

    @Entity
    @Table(name = "mq_line64_parent")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    static class LineParent {
        @Id Long id;
        String label;
        String note;
        @Embedded LineAddress address;
    }

    @Entity
    @Table(name = "mq_line64_leaf")
    static class LineLeaf extends LineParent {}

    @Entity
    @Table(name = "mq_line64_copy")
    static class LineCopy {
        @Id Long id;
        @ManyToOne
        @JoinColumn(name = "da", referencedColumnName = "a")
        @JoinColumn(name = "db", referencedColumnName = "b")
        LinePair dest;
        @ManyToOne
        @JoinColumn(name = "sa", referencedColumnName = "a")
        @JoinColumn(name = "sb", referencedColumnName = "b")
        LinePair source;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "nx", referencedColumnName = "x"),
                @JoinColumn(name = "ny", referencedColumnName = "y")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        LinePair named;
        @ManyToOne
        @JoinColumns(value = {@JoinColumn(name = "ox", referencedColumnName = "x"),
                @JoinColumn(name = "oy", referencedColumnName = "y")},
                foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
        LinePair other;
    }

    @Embeddable
    static class LineBody {
        @ManyToOne
        @JoinColumn(name = "fa", referencedColumnName = "a")
        @JoinColumn(name = "fb", referencedColumnName = "b")
        LinePair dest;
        Long stamp;
    }

    /** Mapped by XML in its own unit, since some dialects cannot boot a document holding a to-one. */
    @Table(name = "mq_line64_document")
    static class LineDocument {
        @Id Long id;
        @JdbcTypeCode(SqlTypes.JSON) LineBody body;
    }

    @Embeddable
    static class LineHolder {
        Long own;
        @JdbcTypeCode(SqlTypes.JSON) LineBody doc;
    }

    @Table(name = "mq_line64_struct")
    static class LineStruct {
        @Id Long id;
        @Struct(name = "mq_line64_holder", attributes = {"own", "doc"}) LineHolder payload;
    }

    @Entity
    @Table(name = "mq_line64_single")
    static class LineSingle {
        @Id Long id;
    }

    @Embeddable
    static class LineMember {
        @ManyToOne @JoinColumn(name = "fk") LineSingle dest;
        Long stamp;
    }

    @Embeddable
    static class LineEnvelope {
        Long own;
        @Embedded LineMember doc;
    }

    @Table(name = "mq_line64_envelope")
    static class LineNested {
        @Id Long id;
        @JdbcTypeCode(SqlTypes.JSON) LineEnvelope payload;
    }

    @TckTest
    void ac_vnd_36_the_table_handlers_look_a_union_column_up_under_the_wrong_name(TckDatabase db) {
        if (db.vendor() == TckVendor.POSTGRESQL) {
            return;
        }
        try (var p = InsertProbes.withRoots(db, LineParent.class, LineLeaf.class)) {
            assertThat(p.factory().<Integer>fromTransaction(s -> s.createMutationQuery(
                    "insert into HibernateLineTest$LineParent(id,label) values (1L,'kept')").executeUpdate())).isOne();
            assertThat(p.rows("select id,label from mq_line64_parent")).as("HibernateLine.insertColumnsByTableId")
                    .containsExactly(HibernateLine.insertColumnsByTableId() ? "1|null" : "1|kept");
        }
    }

    @TckTest
    void ac_vnd_36_the_cte_handler_skips_an_assignment_of_a_column_not_inserted(TckDatabase db) {
        if (db.vendor() != TckVendor.POSTGRESQL) {
            return;
        }
        try (var p = InsertProbes.withRoots(db, LineParent.class, LineLeaf.class)) {
            p.jdbc("insert into mq_line64_parent(id,label,note,city,zip) values (7,'l','n','c','z')");
            String query = "select label,note,city,zip from mq_line64_parent";
            hql(p.factory(), "insert into HibernateLineTest$LineParent(id,label) values (7L,'x')"
                    + " on conflict(id) do update set note='new', label='hit'");
            assertThat(p.rows(query)).containsExactly("hit|n|c|z");
            hql(p.factory(), "insert into HibernateLineTest$LineParent(id,note) values (7L,'x')"
                    + " on conflict(id) do update set note='new'");
            assertThat(p.rows(query)).containsExactly("hit|new|c|z");

            // 6 compares each column, so a member not inserted keeps its value. 7 cannot insert one member alone.
            var address = new LineAddress();
            address.city = "nc";
            address.zip = "nz";
            Runnable member = () -> p.factory().inTransaction(s -> s.createMutationQuery(
                    "insert into HibernateLineTest$LineParent(id,address.city) values (7L,'ic')"
                            + " on conflict(id) do update set address=:address").setParameter("address", address)
                    .executeUpdate());
            if (HibernateLine.assignsEachColumn()) {
                member.run();
            } else {
                assertThatThrownBy(member::run).isInstanceOf(IndexOutOfBoundsException.class);
            }
            assertThat(p.rows(query)).as("HibernateLine.assignsEachColumn")
                    .containsExactly(HibernateLine.assignsEachColumn() ? "hit|new|nc|z" : "hit|new|c|z");
        }
    }

    @TckTest
    void ac_vnd_36_one_expression_repeats_its_first_column_or_copies_each(TckDatabase db) throws Exception {
        assertThat(withoutAssertions(db, "copy")).as("HibernateLine.assignsEachColumn")
                .isEqualTo(HibernateLine.assignsEachColumn() ? "3|3|3|4" : "3|4|3|4");
    }

    @TckTest
    void ac_vnd_36_a_document_member_takes_the_whole_key(TckDatabase db) throws Exception {
        if (db.vendor() == TckVendor.POSTGRESQL) {
            assertThat(withoutAssertions(db, "document")).as("HibernateLine.assignsEachColumn")
                    .isEqualTo(HibernateLine.assignsEachColumn() ? "SQLGrammarException number|4|5" : "object|4|5");
        }
    }

    /** A copy between two keys of several alternate attributes holds the id. */
    @TckTest
    void ac_vnd_36_a_copy_between_two_keys_reads_the_id(TckDatabase db) throws Exception {
        String[] copies = withoutAssertions(db, "references").split(" ");
        assertThat(copies[0]).as("named = source").isEqualTo(HibernateLine.assignsEachColumn() ? "3|3" : "3|4");
        // The same attributes, yet never x and y of the other pair: the id or an error, as the database allows
        assertThat(copies[1]).as("named = other").isNotEqualTo("50|60");
        assertThat(copies[2]).as("named = named").isEqualTo(HibernateLine.assignsEachColumn() ? "10|10" : "10|20");
    }

    /** {@code KeyAssignment.REPLACES_DOCUMENT}: NULL of several columns on 6.x, a copy of one column from 7. */
    @TckTest
    void ac_vnd_36_a_nested_document_loses_its_other_members(TckDatabase db) throws Exception {
        boolean several = HibernateLine.assignsEachColumn();
        if (several == (db.vendor() == TckVendor.POSTGRESQL)) {
            assertThat(withoutAssertions(db, several ? "struct" : "nested")).as("HibernateLine.assignsEachColumn")
                    .isEqualTo(several ? "5 null" : "true false");
        }
    }

    /**
     * Runs {@code probe} on classes loaded again. Hibernate asserts that one assignment holds one column, which fails
     * these statements where tests enable assertions, while an application stores the row.
     */
    private static String withoutAssertions(TckDatabase db, String probe) throws Exception {
        var urls = new ArrayList<URL>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            urls.add(new File(entry).toURI().toURL());
        }
        var thread = Thread.currentThread();
        var original = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            loader.clearAssertionStatus();
            thread.setContextClassLoader(loader);
            var method = loader.loadClass(HibernateLineTest.class.getName()).getDeclaredMethod(probe,
                    Map.class);
            method.setAccessible(true);
            return (String) method.invoke(null, Map.of("hibernate.connection.url", db.jdbcUrl(),
                    "hibernate.connection.username", db.username(), "hibernate.connection.password", db.password(),
                    "hibernate.connection.driver_class", DriverManager.getDriver(db.jdbcUrl()).getClass().getName(),
                    "hibernate.hbm2ddl.auto", "create-drop"));
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    static String copy(Map<String, String> settings) {
        var configuration = new Configuration().addAnnotatedClass(LinePair.class).addAnnotatedClass(LineCopy.class);
        settings.forEach(configuration::setProperty);
        try (var factory = configuration.buildSessionFactory()) {
            sql(factory, "insert into mq_line64_pair(a,b) values (1,2),(3,4),(3,3)");
            sql(factory, "insert into mq_line64_copy(id,da,db,sa,sb) values (7,1,2,3,4)");
            hql(factory, "update HibernateLineTest$LineCopy c set c.dest=c.source");
            return row(factory, "select da,db,sa,sb from mq_line64_copy");
        }
    }

    static String references(Map<String, String> settings) {
        var configuration = new Configuration().addAnnotatedClass(LinePair.class).addAnnotatedClass(LineCopy.class);
        settings.forEach(configuration::setProperty);
        try (var factory = configuration.buildSessionFactory()) {
            sql(factory, "insert into mq_line64_pair(a,b,x,y) values (1,2,10,20),(3,4,30,40),(5,6,50,60)");
            return Stream.of("source", "other", "named").map(source -> {
                sql(factory, "delete from mq_line64_copy");
                sql(factory, "insert into mq_line64_copy(id,sa,sb,nx,ny,ox,oy) values (7,3,4,10,20,50,60)");
                try {
                    hql(factory, "update HibernateLineTest$LineCopy c set c.named=c." + source);
                } catch (RuntimeException e) {
                    return "error";
                }
                return row(factory, "select nx,ny from mq_line64_copy");
            }).collect(Collectors.joining(" "));
        }
    }

    private static SessionFactory documents(Map<String, String> settings, Class<?> entity) {
        String mapping = """
                <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                    <entity class="%s" access="FIELD"/>
                </entity-mappings>
                """.formatted(entity.getName());
        var configuration = new Configuration().addAnnotatedClass(LinePair.class).addAnnotatedClass(LineSingle.class)
                .addInputStream(new ByteArrayInputStream(mapping.getBytes(StandardCharsets.UTF_8)));
        settings.forEach(configuration::setProperty);
        return configuration.buildSessionFactory();
    }

    static String struct(Map<String, String> settings) {
        try (var factory = documents(settings, LineStruct.class)) {
            sql(factory, "insert into mq_line64_struct(id,payload)"
                    + " values (7,row(8,'{\"fa\":3,\"fb\":4,\"stamp\":5}')::mq_line64_holder)");
            String stamp = "select id,(payload).doc->>'stamp' from mq_line64_struct";
            String before = row(factory, stamp);
            hql(factory, "update HibernateLineTest$LineStruct d set d.payload.doc.dest=null");
            return (before + " " + row(factory, stamp)).replace("7|", "");
        }
    }

    static String nested(Map<String, String> settings) {
        try (var factory = documents(settings, LineNested.class)) {
            // No key: MySQL rejects a number in place of the document
            String json = "'{\"own\":8,\"stamp\":5}'"
                    + (settings.get("hibernate.connection.url").startsWith("jdbc:h2") ? " format json" : "");
            sql(factory, "insert into mq_line64_envelope(id,payload) values (7," + json + ")");
            String document = "select id,cast(payload as char(200)) from mq_line64_envelope";
            boolean before = row(factory, document).contains("stamp");
            hql(factory, "update HibernateLineTest$LineNested d set d.payload.doc.dest=d.payload.doc.dest");
            return before + " " + row(factory, document).contains("stamp");
        }
    }

    static String document(Map<String, String> settings) {
        try (var factory = documents(settings, LineDocument.class)) {
            sql(factory, "insert into mq_line64_pair(a,b) values (1,2)");
            sql(factory, "insert into mq_line64_document(id,body) values (7,'{\"fa\":3,\"fb\":4,\"stamp\":5}')");
            String failure = "";
            try {
                factory.inTransaction(s -> s.createMutationQuery(
                        "update HibernateLineTest$LineDocument d set d.body.dest=:pair").setParameter("pair",
                                s.createQuery("from HibernateLineTest$LinePair", LinePair.class).getSingleResult())
                        .executeUpdate());
            } catch (SQLGrammarException e) {
                failure = "SQLGrammarException ";
            }
            return failure + row(factory, "select jsonb_typeof(body->'fa'),body->>'fb',body->>'stamp'"
                    + " from mq_line64_document");
        }
    }

    private static void sql(SessionFactory factory, String statement) {
        factory.inTransaction(s -> s.createNativeMutationQuery(statement).executeUpdate());
    }

    private static String row(SessionFactory factory, String query) {
        return Stream.of(factory.fromTransaction(s -> s.createNativeQuery(query, Object[].class).getSingleResult()))
                .map(String::valueOf).collect(Collectors.joining("|"));
    }

    private static void hql(SessionFactory factory, String statement) {
        factory.inTransaction(s -> s.createMutationQuery(statement).executeUpdate());
    }
}
