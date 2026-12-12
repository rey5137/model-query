package com.rey.modelquery.hibernate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.jpa.spi.ProviderSupport.PhysicalKey;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;
import java.sql.SQLException;
import java.util.Set;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.Formula;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.type.SqlTypes;
import org.junit.jupiter.api.Test;

class PhysicalKeyTest {

    @Embeddable
    static class Code {
        String part;
    }

    @Entity
    @Table(name = "\"Items\"")
    @SecondaryTable(name = "item_notes")
    static class Item {
        @Id
        Long id;
        @Embedded
        @AttributeOverride(name = "part", column = @Column(name = "\"KeyPart\""))
        Code code;
        String region;
        @Column(table = "item_notes")
        String note;
        @ColumnTransformer(read = "lower(sku)")
        String sku;
        @Column(name = "identity_sku")
        @ColumnTransformer(read = "identity_sku")
        String identitySku;
        @Formula("upper(region)")
        String label;
        @JdbcTypeCode(SqlTypes.VARCHAR)
        Long numericAsText;
        @JdbcTypeCode(SqlTypes.INTEGER)
        String textAsInteger;
    }

    private final HibernateProviderSupport support = new HibernateProviderSupport();

    @Test
    void ac_vnd_26_maps_ordinary_columns_on_one_table_and_rejects_derived_values() {
        try (var factory = factory()) {
            assertThat(support.physicalKey(factory, Item.class, Set.of("code.part", "region")))
                    .contains(new PhysicalKey("ledger.\"Items\"", Set.of("\"KeyPart\"", "region")));
            assertThat(support.physicalKey(factory, Item.class, Set.of("note")))
                    .contains(new PhysicalKey("ledger.item_notes", Set.of("note")));
            for (Set<String> attributes : Set.of(Set.of("region", "note"), Set.of("label"), Set.of("missing"))) {
                assertThat(support.physicalKey(factory, Item.class, attributes)).isEmpty();
            }
        }
    }

    @Test
    void ac_vnd_26_rejects_target_columns_with_explicit_read_transforms() {
        try (var factory = factory()) {
            assertThat(support.physicalKey(factory, Item.class, Set.of("region", "sku"))).isEmpty();
            assertThat(support.physicalKey(factory, Item.class, Set.of("identitySku"))).isEmpty();
        }
    }

    @Test
    void ac_vnd_26_rejects_detectable_jdbc_type_mismatches_without_a_converter() {
        try (var factory = factory()) {
            assertThat(support.physicalKey(factory, Item.class, Set.of("numericAsText"))).isEmpty();
            assertThat(support.physicalKey(factory, Item.class, Set.of("textAsInteger"))).isEmpty();
        }
    }

    @Test
    void ac_vnd_26_uses_the_read_connection_and_rolls_back_only_the_failed_probe() throws SQLException {
        try (var factory = factory(); var session = factory.openSession()) {
            assertThat(support.withReadSavepoint(session, connection -> {
                throw new AssertionError("probe outside a transaction");
            })).isEmpty();
            session.doWork(connection -> {
                try (var statement = connection.createStatement()) {
                    statement.executeUpdate("create table probe_rows (id int)");
                }
            });
            var transaction = session.beginTransaction();
            session.doWork(connection -> {
                try (var statement = connection.createStatement()) {
                    statement.executeUpdate("insert into probe_rows values (1)");
                }
            });
            var expected = new SQLException("failed catalog");
            assertThatThrownBy(() -> support.withReadSavepoint(session, connection -> {
                try (var statement = connection.createStatement()) {
                    statement.executeUpdate("insert into probe_rows values (2)");
                }
                throw expected;
            })).isSameAs(expected);
            assertThat(support.withReadSavepoint(session, connection -> {
                try (var statement = connection.createStatement();
                        var rows = statement.executeQuery("select count(*) from probe_rows")) {
                    rows.next();
                    return rows.getInt(1);
                }
            })).contains(1);
            transaction.rollback();
        }
    }

    private static SessionFactory factory() {
        var registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:physical-key")
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, "sa")
                .applySetting(AvailableSettings.DEFAULT_SCHEMA, "ledger");
        return new Configuration().addAnnotatedClass(Item.class).buildSessionFactory(registry.build());
    }
}
