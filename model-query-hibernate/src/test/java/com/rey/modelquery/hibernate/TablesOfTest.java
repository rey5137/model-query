package com.rey.modelquery.hibernate;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.Formula;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

/**
 * {@link HibernateProviderSupport#tablesOf} names every table reading an entity touches, unquoted and qualified with
 * the default schema, so two entities sharing one are told apart from two that share none (R-VND-13, D-109).
 */
class TablesOfTest {

    @Entity
    @Table(name = "parties")
    @Inheritance(strategy = InheritanceType.JOINED)
    static class Party {
        @Id
        Long id;
        Integer rankNumber;
    }

    @Entity
    @Table(name = "people")
    static class Person extends Party {
        String name;
        @Formula("length(name)") Integer nameLength;
    }

    /** On the joined supertable alone, as a second entity over the root's table. */
    @Entity
    @Table(name = "\"PARTIES\"")
    static class PartyView {
        @Id
        Long id;
    }

    enum Status { OPEN, DONE }

    @Embeddable
    static class Details {
        String description;
    }

    public static class StatusCode implements AttributeConverter<Status, String> {
        @Override
        public String convertToDatabaseColumn(Status value) {
            return value == null ? null : value.name();
        }

        @Override
        public Status convertToEntityAttribute(String value) {
            return value == null ? null : Status.valueOf(value);
        }
    }

    @Entity
    @Table(name = "accounts", schema = "ledger")
    @SecondaryTable(name = "`account_notes`")
    static class Account {
        @Id
        Long id;

        @Column(table = "`account_notes`")
        String note;
        boolean active;
        @Enumerated(EnumType.ORDINAL) Status ordinalStatus;
        @Enumerated(EnumType.STRING) Status namedStatus;
        LocalDate opened;
        LocalTime cutoff;
        BigDecimal balance;
        UUID referenceId;
        byte[] payload;
        @Convert(converter = StatusCode.class) Status converted;
        @Embedded Details details;
        @ManyToOne Party party;
        @Column(name = "`order`") String quoted;
    }

    @Entity
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    @Table(name = "shapes")
    abstract static class Shape {
        @Id
        Long id;
    }

    @Entity
    @Table(name = "circles")
    static class Circle extends Shape {
        double radius;
    }

    @Entity
    @Table(name = "squares")
    static class Square extends Shape {
        double side;
    }

    @Embeddable
    static class Code implements java.io.Serializable {
        @ColumnTransformer(read = "upper(code)") String code;
    }

    @Embeddable
    static class Key implements java.io.Serializable {
        @Embedded Code part;
        int sequenceNumber;
    }

    @Entity
    static class Composite {
        @EmbeddedId Key id;
    }

    @Entity(name = "RestrictedParty")
    @SQLRestriction("exists(select 1 from other_party p where p.party_id = id)")
    @FilterDef(name = "partyNames")
    @Filter(name = "partyNames", condition = "name in (select n.name from allowed_names n)")
    static class RestrictedParty {
        @Id Long id;
        String name;
    }

    @Test
    void ac_wrt_62_an_unavailable_adapter_cannot_clear_a_known_restriction() {
        try (var sf = factory()) {
            HibernateMutations.unserved(sf.unwrap(org.hibernate.engine.spi.SessionFactoryImplementor.class));
            var restrictions = support.deleteRestrictions(sf, RestrictedParty.class).orElseThrow();
            assertThat(restrictions).containsEntry("restriction", "");
        }
    }

    @Test
    void ac_wrt_62_unreadable_session_filters_are_unsafe() {
        try (var sf = factory()) {
            var em = (EntityManager) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {EntityManager.class}, (proxy, method, args) -> {
                        if (method.getName().equals("getEntityManagerFactory")) {
                            return sf;
                        }
                        throw new IllegalStateException("no session");
                    });
            assertThat(support.deleteFilters(em, RestrictedParty.class)).containsEntry("enabled filter", "");
        }
    }

    @Test
    void ac_wrt_62_mapping_fragments_are_root_specific_and_filters_follow_the_session() {
        try (var sf = factory(); var em = sf.openSession()) {
            var root = RestrictedParty.class;
            var mapping = support.deleteRestrictions(sf, root).orElseThrow();
            assertThat(mapping).hasSize(1);
            assertThat(mapping.get("restriction")).contains("other_party");
            em.enableFilter("partyNames");
            var enabled = support.deleteFilters(em, root);
            assertThat(enabled).hasSize(1);
            assertThat(enabled.values()).anyMatch(sql -> sql.contains("allowed_names"));
            assertThat(support.deleteFilters(em, Account.class).values())
                    .noneMatch(sql -> sql.contains("allowed_names"));
            em.disableFilter("partyNames");
            assertThat(support.deleteFilters(em, root)).isEmpty();
            assertThat(support.deleteRestrictions(sf, root)).contains(mapping);
        }
    }

    private final HibernateProviderSupport support = new HibernateProviderSupport();

    @Test
    void ac_wrt_61_plain_columns_on_multiple_tables_have_no_opaque_reads() {
        try (SessionFactory sf = factory()) {
            assertThat(support.opaqueReadPaths(sf, Account.class)).contains(Set.of());
        }
    }

    @Test
    void ac_wrt_61_delete_tables_cover_the_whole_hierarchy_and_formulas_are_root_relative() {
        try (SessionFactory sf = factory()) {
            for (Class<?> type : Set.of(Party.class, Person.class, Account.class, Shape.class, Circle.class)) {
                assertThat(support.multiTableDelete(sf, type)).as(type.getSimpleName()).contains(true);
            }
            assertThat(support.multiTableDelete(sf, PartyView.class)).contains(false);
            var party = support.opaqueReadPaths(sf, Party.class).orElseThrow();
            assertThat(party).containsExactly("nameLength");
            assertThat(support.opaqueReadPaths(sf, Composite.class)).contains(Set.of("id.part.code"));
            assertThat(support.opaqueReadPaths(sf, Person.class)).contains(party);
            assertThat(support.opaqueReadPaths(sf, PartyView.class)).contains(Set.of());
        }
    }

    @Test
    void ac_vnd_10_a_joined_subclass_reads_its_supertable_which_a_second_entity_on_it_shares() {
        try (SessionFactory sf = factory()) {
            assertThat(lower(support.tablesOf(sf, Person.class))).containsExactlyInAnyOrder("app.parties",
                    "app.people");
            assertThat(lower(support.tablesOf(sf, Party.class))).containsExactlyInAnyOrder("app.parties",
                    "app.people");
            assertThat(lower(support.tablesOf(sf, PartyView.class))).containsExactly("app.parties");
        }
    }

    @Test
    void ac_vnd_10_secondary_tables_are_read_unquoted_and_an_explicit_schema_is_kept() {
        try (SessionFactory sf = factory()) {
            assertThat(lower(support.tablesOf(sf, Account.class))).containsExactlyInAnyOrder("ledger.accounts",
                    "app.account_notes");
        }
    }

    @Test
    void ac_vnd_10_a_table_per_class_parent_reads_every_subclass_table_and_a_subclass_not_its_siblings() {
        try (SessionFactory sf = factory()) {
            assertThat(lower(support.tablesOf(sf, Shape.class))).containsExactlyInAnyOrder("app.shapes", "app.circles",
                    "app.squares");
            // Hibernate also names the parent's table among a subclass's query spaces: harmless, key-first is safe.
            assertThat(lower(support.tablesOf(sf, Circle.class))).contains("app.circles")
                    .doesNotContain("app.squares");
        }
    }

    @Test
    void ac_vnd_10_a_type_that_is_not_an_entity_has_no_tables() {
        try (SessionFactory sf = factory()) {
            assertThat(support.tablesOf(sf, String.class)).isEmpty();
        }
    }

    @Test
    void normalised_unquotes_each_part_and_qualifies_only_a_bare_name() {
        Identifier app = Identifier.toIdentifier("app");
        assertThat(HibernateProviderSupport.normalised("[dbo].\"my.table\"", null, app)).hasValue("dbo.my.table");
        assertThat(HibernateProviderSupport.normalised("`orders`", null, app)).hasValue("app.orders");
        assertThat(HibernateProviderSupport.normalised("orders", app, null)).hasValue("app.orders");
        assertThat(HibernateProviderSupport.normalised(" orders ", Identifier.toIdentifier("cat"), app))
                .hasValue("cat.app.orders");
        assertThat(HibernateProviderSupport.normalised("ledger.orders", Identifier.toIdentifier("cat"), app))
                .hasValue("ledger.orders");
        assertThat(HibernateProviderSupport.normalised("( select 1 )", null, app)).isEmpty();
    }

    private static Set<String> lower(Set<String> tables) {
        return tables.stream().map(table -> table.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
    }

    private static SessionFactory factory() {
        StandardServiceRegistryBuilder registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:tables-of")
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, "sa")
                .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, "")
                .applySetting(AvailableSettings.DEFAULT_SCHEMA, "app");
        return new Configuration().addAnnotatedClass(Party.class).addAnnotatedClass(Person.class)
                .addAnnotatedClass(PartyView.class).addAnnotatedClass(Account.class).addAnnotatedClass(Shape.class)
                .addAnnotatedClass(Composite.class).addAnnotatedClass(RestrictedParty.class)
                .addAnnotatedClass(Circle.class).addAnnotatedClass(Square.class)
                .buildSessionFactory(registry.build());
    }
}
