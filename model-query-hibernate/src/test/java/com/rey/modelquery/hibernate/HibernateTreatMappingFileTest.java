package com.rey.modelquery.hibernate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.StatementShape;
import com.rey.modelquery.core.TreatSite;
import com.rey.modelquery.core.TreatUse;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.hibernate.AnnotationException;
import org.hibernate.SessionFactory;
import org.hibernate.Version;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.persister.entity.JoinedSubclassEntityPersister;
import org.hibernate.persister.entity.AbstractEntityPersister;
import org.junit.jupiter.api.Test;

/**
 * The mapping gates over hierarchies declared in a mapping file alone, whose classes carry no annotation
 * (AC-VND-30): the renderer reads the facts from the persisters, so a file's is seen as an annotation's is
 * ({@link HibernateTreatMappingGateTest}, {@link HibernateTreatVariantTest}).
 */
class HibernateTreatMappingFileTest {

    static class Payment {
        Long id;
        String status;
    }

    abstract static class Wallet extends Payment {
        String provider;
    }

    static class Card extends Wallet {
        String number;
    }

    static class Linked {
        Long id;
        Linked owner;
    }

    static class LinkedCard extends Linked {
        String number;
        Linked issuer;
    }

    static class Carried {
        Long id;
    }

    static class CarriedCard extends Carried {
        String number;
        Carrier carrier;
    }

    static class Carrier {
        Long id;
        CarriedCard card;
    }

    private static final String COLUMN = "<discriminator-column name=\"kind\"/>";

    private static final String NUMBER = "<attributes><basic name=\"number\"/></attributes>";

    /** An {@code orm.xml} hierarchy of {@code strategy}, {@code root} and {@code card} ahead of their attributes. */
    private static String orm(String strategy, String root, String card) {
        return orm("https://jakarta.ee/xml/ns/persistence/orm\" version=\"3.0", strategy, root, card, NUMBER);
    }

    private static String orm(String schema, String strategy, String root, String card, String attributes) {
        return "<entity-mappings xmlns=\"" + schema + "\">"
                + entity(Payment.class, "<inheritance strategy=\"" + strategy + "\"/>" + root
                        + "<attributes><id name=\"id\"/><basic name=\"status\"/></attributes>")
                + entity(Wallet.class, "<attributes><basic name=\"provider\"/></attributes>")
                + entity(Card.class, card + attributes) + "</entity-mappings>";
    }

    private static String entity(Class<?> type, String body) {
        return "<entity class=\"" + type.getName() + "\" name=\"File" + type.getSimpleName() + "\" access=\"FIELD\">"
                + body + "</entity>";
    }

    private static String value(String discriminator) {
        return "<discriminator-value>" + discriminator + "</discriminator-value>";
    }

    /** An {@code hbm.xml} class with a {@code discriminator} element of {@code options}, and {@code subclass}es. */
    private static String hbm(String options, String subclass) {
        return "<!DOCTYPE hibernate-mapping PUBLIC \"-//Hibernate/Hibernate Mapping DTD 3.0//EN\" "
                + "\"http://www.hibernate.org/dtd/hibernate-mapping-3.0.dtd\">"
                + "<hibernate-mapping default-access=\"field\"><class name=\"" + Payment.class.getName()
                + "\" discriminator-value=\"P\"><id name=\"id\"/><discriminator column=\"kind\"" + options + "/>"
                + "<property name=\"status\"/>" + subclass + "</class></hibernate-mapping>";
    }

    private static SessionFactory factory(String mapping, String... setting) {
        Configuration cfg = new Configuration()
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:treat-mapping-file")
                .setProperty(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        if (setting.length > 0) {
            cfg.setProperty(setting[0], "true");
        }
        return cfg.addInputStream(new ByteArrayInputStream(mapping.getBytes(StandardCharsets.UTF_8)))
                .buildSessionFactory();
    }

    private static Optional<String> refusal(String mapping, StatementShape shape, TreatUse use, String... setting) {
        try (SessionFactory factory = factory(mapping, setting)) {
            return new HibernateTreatRenderer(factory.unwrap(SessionFactoryImplementor.class)).refusal(new TreatSite(
                    Payment.class, Card.class, Optional.of("number"), shape, true, Set.of(use)));
        }
    }

    private static void refused(String mapping, String reason) {
        assertThat(refusal(mapping, StatementShape.CONTENT, TreatUse.SELECT)).as(mapping)
                .hasValueSatisfying(text -> assertThat(text).contains(reason));
    }

    /** A core mapping: also the count of a null test, which a mapping variant refuses. */
    private static void admitted(String mapping, String... setting) {
        assertThat(refusal(mapping, StatementShape.CONTENT, TreatUse.SELECT, setting)).as(mapping).isEmpty();
        assertThat(refusal(mapping, StatementShape.COUNT, TreatUse.NULL_TEST, setting)).as(mapping).isEmpty();
    }

    private static void variant(String mapping) {
        assertThat(refusal(mapping, StatementShape.CONTENT, TreatUse.SELECT)).as(mapping).isEmpty();
        assertThat(refusal(mapping, StatementShape.COUNT, TreatUse.NULL_TEST)).as(mapping)
                .hasValueSatisfying(text -> assertThat(text).contains("mapping variant"));
    }

    @Test
    void ac_vnd_30_a_plain_hierarchy_of_a_mapping_file_is_admitted_as_a_core_mapping() {
        for (String strategy : List.of("SINGLE_TABLE", "JOINED", "TABLE_PER_CLASS")) {
            // Wallet is abstract and names no discriminator value.
            admitted(orm(strategy, "", ""));
        }
        variant(orm("JOINED", COLUMN, ""));
        // The setting that forces every discriminator is no option of the mapping.
        admitted(orm("SINGLE_TABLE", "", ""), AvailableSettings.FORCE_DISCRIMINATOR_IN_SELECTS_BY_DEFAULT);
    }

    @Test
    void ac_vnd_30_a_null_or_not_null_discriminator_value_in_a_mapping_file_is_refused() {
        for (String discriminator : List.of("null", "not null")) {
            refused(orm("SINGLE_TABLE", "", value(discriminator)), "discriminator value");
            refused(orm("JOINED", COLUMN, value(discriminator)), "discriminator value");
            refused(hbm("", "<subclass name=\"" + Card.class.getName() + "\" discriminator-value=\"" + discriminator
                    + "\"><property name=\"number\"/></subclass>"), "discriminator value");
            assertThat(cardValue(value(discriminator))).isEqualTo(discriminator);
        }
        // A string that reads "null" is a literal like any other.
        for (String literal : List.of("'null'", "NULL")) {
            admitted(orm("SINGLE_TABLE", "", value(literal)));
        }
        assertThat(cardValue(value("'null'"))).isEqualTo("'''null'''");
        // Without a discriminator column the persister reads the class from the subtype tables or clazz_.
        admitted(orm("JOINED", "", value("null")));
        admitted(orm("TABLE_PER_CLASS", "", value("null")));
    }

    /** The discriminator value of the card in SQL, as the running line's persister gives it. */
    private static String cardValue(String card) {
        try (SessionFactory factory = factory(orm("SINGLE_TABLE", "", card))) {
            return ((AbstractEntityPersister) factory.unwrap(SessionFactoryImplementor.class).getMappingMetamodel()
                    .getEntityDescriptor(Card.class)).getDiscriminatorSQLValue();
        }
    }

    @Test
    void ac_vnd_30_a_secondary_table_in_a_mapping_file_is_refused_on_joined_and_a_variant_on_single_table() {
        String table = "<secondary-table name=\"file_extra\"/>";
        String number = "<attributes><basic name=\"number\"><column table=\"file_extra\"/></basic></attributes>";
        String jpa = "https://jakarta.ee/xml/ns/persistence/orm\" version=\"3.0";
        refused(orm(jpa, "JOINED", "", table, number), "secondary table is measured on SINGLE_TABLE only");
        refused(orm(jpa, "JOINED", COLUMN, table, number), "secondary table is measured on SINGLE_TABLE only");
        variant(orm(jpa, "SINGLE_TABLE", "", table, number));
    }

    /**
     * A {@code JOINED} hierarchy with a to-one on its root and one on its subtype, each of {@code column} or join
     * table, and the subtype's {@code secondary} tables, the first of them holding what {@code number} names.
     */
    private static Optional<String> linked(String owner, String issuer, String secondary, String number) {
        String mapping = "<entity-mappings xmlns=\"https://jakarta.ee/xml/ns/persistence/orm\" version=\"3.0\">"
                + entity(Linked.class, "<inheritance strategy=\"JOINED\"/><attributes><id name=\"id\"/>"
                        + toOne("owner", owner) + "</attributes>")
                + entity(LinkedCard.class, secondary + "<attributes><basic name=\"number\">" + number + "</basic>"
                        + toOne("issuer", issuer) + "</attributes>") + "</entity-mappings>";
        try (SessionFactory factory = factory(mapping)) {
            return new HibernateTreatRenderer(factory.unwrap(SessionFactoryImplementor.class)).refusal(new TreatSite(
                    Linked.class, LinkedCard.class, Optional.of("number"), StatementShape.CONTENT, true,
                    Set.of(TreatUse.SELECT)));
        }
    }

    private static String toOne(String name, String columns) {
        return "<many-to-one name=\"" + name + "\" target-entity=\"" + Linked.class.getName() + "\">" + columns
                + "</many-to-one>";
    }

    private static String joinTable(String name) {
        return "<join-table name=\"" + name + "\"><join-column name=\"payment_id\"/>"
                + "<inverse-join-column name=\"holder_id\"/></join-table>";
    }

    @Test
    void ac_vnd_30_a_join_table_of_a_to_one_in_a_mapping_file_is_no_secondary_table() {
        String owner = joinTable("file_owner");
        String issuer = joinTable("file_issuer");
        assertThat(linked(owner, "", "", "")).as("root").isEmpty();
        assertThat(linked("", issuer, "", "")).as("subtype").isEmpty();
        assertThat(linked(owner, issuer, "", "")).as("both").isEmpty();
        String extra = "<secondary-table name=\"file_extra\"/>";
        String inExtra = "<column table=\"file_extra\"/>";
        for (String root : List.of("", owner)) {
            for (String card : List.of("", issuer, "<join-column name=\"issuer_id\" table=\"file_extra\"/>")) {
                assertThat(linked(root, card, extra, inExtra)).as(root + card).hasValueSatisfying(text ->
                        assertThat(text).contains("secondary table is measured on SINGLE_TABLE only"));
            }
            // Its persister has nothing to tell a secondary table of one to-one and nothing else from a join table.
            assertThat(linked(root, "<join-column name=\"issuer_id\" table=\"file_extra\"/>", extra, "")).as(root)
                    .isEmpty();
            // A table that holds no column of an attribute is no join table either.
            assertThat(linked(root, issuer, extra, "")).as(root + " empty").hasValueSatisfying(text ->
                    assertThat(text).contains("secondary table is measured on SINGLE_TABLE only"));
        }
    }

    /** The {@code mapped-by} side of a one-to-one over a join table has that table among its own joins. */
    @Test
    void ac_vnd_30_the_inverse_side_of_a_one_to_one_join_table_in_a_mapping_file_is_admitted() {
        String id = "<id name=\"id\"/>";
        String mapping = "<entity-mappings xmlns=\"https://jakarta.ee/xml/ns/persistence/orm\" version=\"3.0\">"
                + entity(Carried.class, "<inheritance strategy=\"JOINED\"/><attributes>" + id + "</attributes>")
                + entity(CarriedCard.class, "<attributes><basic name=\"number\"/><one-to-one name=\"carrier\""
                        + " target-entity=\"" + Carrier.class.getName() + "\" mapped-by=\"card\"/></attributes>")
                + entity(Carrier.class, "<attributes>" + id + "<one-to-one name=\"card\" target-entity=\""
                        + CarriedCard.class.getName() + "\"><join-table name=\"file_carrier\">"
                        + "<join-column name=\"carrier_id\"/><inverse-join-column name=\"card_id\"/></join-table>"
                        + "</one-to-one></attributes>")
                + "</entity-mappings>";
        try (SessionFactory factory = factory(mapping)) {
            var sessions = factory.unwrap(SessionFactoryImplementor.class);
            assertThat(((JoinedSubclassEntityPersister) sessions.getMappingMetamodel()
                    .getEntityDescriptor(CarriedCard.class)).getTableSpan()).isGreaterThan(2);
            assertThat(new HibernateTreatRenderer(sessions).refusal(new TreatSite(Carried.class, CarriedCard.class,
                    Optional.of("number"), StatementShape.CONTENT, true, Set.of(TreatUse.SELECT)))).isEmpty();
        }
    }

    @Test
    void ac_vnd_30_a_forced_discriminator_in_a_mapping_file_is_a_variant_on_single_table_and_refused_on_joined() {
        String subclass = "<subclass name=\"" + Card.class.getName()
                + "\" discriminator-value=\"C\"><property name=\"number\"/></subclass>";
        admitted(hbm("", subclass));
        variant(hbm(" force=\"true\"", subclass));
        String joined = "<joined-subclass name=\"" + Card.class.getName()
                + "\"><key column=\"id\"/><property name=\"number\"/></joined-subclass>";
        refused(hbm(" force=\"true\"", joined), "discriminator option");
    }

    /**
     * A subtype's restriction in a mapping file: 7.4 refuses it at bootstrap as it does the annotation, and 6.6 reads
     * the element and drops it, so nothing it keeps names one.
     */
    @Test
    void ac_vnd_30_a_subtype_restriction_in_a_mapping_file_fails_bootstrap_on_7_4_and_is_dropped_by_6_6() {
        String schema = "http://www.hibernate.org/xsd/orm/mapping\" version=\"3.1";
        if (Version.getVersionString().startsWith("7.")) {
            String restricted = orm(schema, "SINGLE_TABLE", "", "<sql-restriction>number is not null</sql-restriction>",
                    NUMBER);
            assertThatThrownBy(() -> factory(restricted)).isInstanceOf(AnnotationException.class);
            return;
        }
        String restricted = orm(schema, "SINGLE_TABLE", "", "<where>number is not null</where>", NUMBER);
        try (SessionFactory factory = factory(restricted)) {
            factory.unwrap(SessionFactoryImplementor.class).getMappingMetamodel().forEachEntityDescriptor(entity ->
                    assertThat(entity.hasWhereRestrictions()).as(entity.getEntityName()).isFalse());
        }
        admitted(restricted);
    }
}
