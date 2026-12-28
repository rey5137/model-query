package com.rey.modelquery.hibernate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import com.rey.modelquery.core.UniqueKey;
import com.rey.modelquery.core.UniqueKey.Origin;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.NaturalId;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.Test;

/**
 * Uniqueness evidence for entity joins and conflict clauses under a physical naming strategy that renames columns.
 */
class UniqueKeysTest {

    /** A {@code @Table} on a superclass that is no entity, which Hibernate ignores: its constraint is no key. */
    @Table(uniqueConstraints = @UniqueConstraint(columnNames = "name"))
    abstract static class Unmapped {}

    @Embeddable
    static class Code {
        String prefix;
        Integer number;
    }

    @Entity
    static class Owner {
        @Id
        Long id;
    }

    /** Its constraint names {@code refNo} by its logical name; the physical column is {@code ref_no}. */
    @Entity
    @Table(name = "uk_item", uniqueConstraints = @UniqueConstraint(columnNames = {"region", "refNo"}))
    static class Item extends Unmapped {
        @Id
        Long id;

        @NaturalId
        @Embedded
        Code code;

        String region;

        String refNo;

        @Column(unique = true)
        String sku;

        @ManyToOne
        @JoinColumn(name = "ownerRef", unique = true)
        Owner owner;

        String name;
    }

    @Entity
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    @Table(name = "uk_base", uniqueConstraints = @UniqueConstraint(columnNames = "tag"))
    static class Base {
        @Id
        Long id;

        String tag;
    }

    /** Hibernate copies its parent's unique constraint to its own table. */
    @Entity
    @Table(name = "uk_derived")
    static class Derived extends Base {
        String extra;
    }

    @Entity
    @Table(name = "uk_aliases", indexes = @Index(columnList = "code desc", unique = true))
    static class Aliases {
        @Id
        Long id;
        String code;
        @Column(name = "code", insertable = false, updatable = false)
        String alias;
        @NaturalId
        @ManyToOne
        Owner owner;
    }

    @Entity
    @Table(name = "uk_wide_aliases", uniqueConstraints = @UniqueConstraint(columnNames = {
            "part1", "part2", "part3", "part4", "part5", "part6", "part7", "part8"
    }))
    static class WideAliases {
        @Id
        Long id;
        String part1;
        @Column(name = "part1", insertable = false, updatable = false)
        String alias1;
        String part2;
        @Column(name = "part2", insertable = false, updatable = false)
        String alias2;
        String part3;
        @Column(name = "part3", insertable = false, updatable = false)
        String alias3;
        String part4;
        @Column(name = "part4", insertable = false, updatable = false)
        String alias4;
        String part5;
        @Column(name = "part5", insertable = false, updatable = false)
        String alias5;
        String part6;
        @Column(name = "part6", insertable = false, updatable = false)
        String alias6;
        String part7;
        @Column(name = "part7", insertable = false, updatable = false)
        String alias7;
        String part8;
        @Column(name = "part8", insertable = false, updatable = false)
        String alias8;
    }

    @Test
    void ac_vnd_25_keeps_one_boot_key_for_a_constraint_with_many_alias_combinations() {
        try (SessionFactory sf = factory()) {
            assertThat(new HibernateProviderSupport().uniqueKeys(sf, WideAliases.class))
                    .hasValueSatisfying(keys -> assertThat(keys).singleElement().satisfies(key -> {
                        assertThat(key.hasAliases()).isTrue();
                        var mixed = Set.of("part1", "alias2", "part3", "alias4", "part5", "part6", "part7", "part8");
                        assertThat(key.forAttributes(mixed)).hasValueSatisfying(match -> {
                            assertThat(match.attributes()).isEqualTo(mixed);
                            assertThat(match.origin()).isEqualTo(Origin.CONSTRAINT);
                            assertThat(match.mutable()).isTrue();
                        });
                        var aliases = Set.of("alias1", "alias2", "alias3", "alias4",
                                "alias5", "alias6", "alias7", "alias8");
                        assertThat(key.forAttributes(aliases)).hasValueSatisfying(match ->
                                assertThat(match.mutable()).isFalse());
                        assertThat(key.forAttributes(Set.of("part1", "alias1", "part3", "part4",
                                "part5", "part6", "part7", "part8"))).isEmpty();
                    }));
        }
    }

    /** Functional unique indexes: an expression entry, alone or beside a plain column, is no key on its columns. */
    @Entity
    @Table(name = "uk_functional", indexes = {
            @Index(columnList = "(lower(email))", unique = true),
            @Index(columnList = "region, (lower(email))", unique = true),
            @Index(columnList = "region, sku", unique = true)
    })
    static class Functional {
        @Id
        Long id;

        String email;

        String region;

        String sku;
    }

    @Test
    void ac_vnd_27_a_unit_with_a_functional_unique_index_boots_and_keeps_its_other_keys() {
        var registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:functional-index");
        try (SessionFactory sf = new Configuration().addAnnotatedClass(Functional.class)
                .buildSessionFactory(registry.build())) {
            assertThat(new HibernateProviderSupport().uniqueKeys(sf, Functional.class)).hasValueSatisfying(keys ->
                    assertThat(keys).extracting(UniqueKey::attributes, UniqueKey::origin)
                            .containsExactly(tuple(Set.of("region", "sku"), Origin.CONSTRAINT)));
        }
    }

    @Test
    void ac_vnd_27_a_capture_that_fails_warns_once_and_leaves_no_snapshot() {
        var log = Logger.getLogger(HibernateUniqueKeys.class.getName());
        var records = new ArrayList<LogRecord>();
        var handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        log.addHandler(handler);
        try (SessionFactory sf = factory()) {
            var factory = sf.unwrap(SessionFactoryImplementor.class);
            var integrator = new HibernateUniqueKeys();
            for (Throwable failure : List.of(new ClassCastException("moved"), new NoSuchMethodError("moved"))) {
                integrator.disintegrate(factory, null);
                records.clear();
                Metadata broken = (Metadata) Proxy.newProxyInstance(Metadata.class.getClassLoader(),
                        new Class<?>[] {Metadata.class}, (proxy, method, args) -> {
                            throw failure;
                        });
                integrator.integrate(broken, null, factory);

                assertThat(new HibernateProviderSupport().uniqueKeys(sf, Item.class)).isEmpty();
                assertThat(records).singleElement().satisfies(record -> {
                    assertThat(record.getLevel()).isEqualTo(Level.WARNING);
                    assertThat(record.getParameters()).containsExactly(failure.toString());
                });
            }
        } finally {
            log.removeHandler(handler);
        }
    }

    static class XmlItem {
        Long id;
        String externalCode;
        @Column(unique = true)
        String ignoredAnnotation;
    }

    @Test
    void ac_vnd_25_reads_natural_ids_basic_columns_and_whole_constraints_from_the_mapping() {
        var provider = new HibernateProviderSupport();
        try (SessionFactory sf = factory()) {
            assertThat(provider.uniqueKeys(sf, Item.class)).hasValueSatisfying(keys ->
                    assertThat(keys).extracting(UniqueKey::attributes, UniqueKey::origin, UniqueKey::mutable)
                            .containsExactlyInAnyOrder(
                                    tuple(Set.of("code.prefix", "code.number"),
                                            Origin.NATURAL_ID, false),
                                    tuple(Set.of("region", "refNo"),
                                            Origin.CONSTRAINT, true),
                                    tuple(Set.of("sku"), Origin.COLUMN, true)));
            assertThat(provider.uniqueKeys(sf, Base.class)).hasValueSatisfying(keys -> assertThat(keys).isEmpty());
            assertThat(provider.uniqueKeys(sf, Unmapped.class)).isEmpty();
            assertThat(provider.uniqueKeys(sf, Aliases.class)).hasValueSatisfying(keys ->
                    assertThat(keys).singleElement().satisfies(key -> {
                        assertThat(key.attributes()).containsExactly("code");
                        assertThat(key.origin()).isEqualTo(Origin.CONSTRAINT);
                        assertThat(key.mutable()).isTrue();
                        assertThat(key.forAttributes(Set.of("alias"))).hasValueSatisfying(alias ->
                                assertThat(alias.mutable()).isFalse());
                    }));
        }
    }

    @Test
    void ac_vnd_25_xml_metadata_is_authoritative() {
        try (SessionFactory sf = new Configuration().addResource("META-INF/unique-keys-orm.xml")
                .setProperty(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:xml-unique-keys")
                .buildSessionFactory()) {
            assertThat(new HibernateProviderSupport().uniqueKeys(sf, XmlItem.class)).hasValueSatisfying(keys ->
                    assertThat(keys).singleElement().satisfies(key -> {
                        assertThat(key.attributes()).containsExactly("externalCode");
                        assertThat(key.origin()).isEqualTo(Origin.CONSTRAINT);
                    }));
        }
    }

    @Test
    void ac_vnd_27_failed_column_and_key_captures_are_independent() {
        try (SessionFactory sf = factory()) {
            var factory = sf.unwrap(SessionFactoryImplementor.class);
            var registry = new StandardServiceRegistryBuilder()
                    .applySetting(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:separate-captures").build();
            try {
                var metadata = new MetadataSources(registry).addAnnotatedClass(Owner.class).buildMetadata();
                var integrator = new HibernateUniqueKeys();
                for (int failure : List.of(1, 2)) {
                    integrator.disintegrate(factory, null);
                    int[] calls = {0};
                    Metadata partial = (Metadata) Proxy.newProxyInstance(Metadata.class.getClassLoader(),
                            new Class<?>[] {Metadata.class}, (proxy, method, args) -> {
                                if (method.getName().equals("getEntityBindings") && ++calls[0] == failure) {
                                    throw new NoSuchMethodError("moved");
                                }
                                return method.invoke(metadata, args);
                            });
                    integrator.integrate(partial, null, factory);
                    assertThat(HibernateUniqueKeys.uniqueKeys(factory, Owner.class).isPresent())
                            .isEqualTo(failure == 1);
                    assertThat(HibernateColumnRules.defaults(factory, Owner.class, "id"))
                            .isEqualTo(failure == 1 ? HibernateColumnRules.Defaults.UNKNOWN
                                    : HibernateColumnRules.Defaults.NONE);
                }
            } finally {
                StandardServiceRegistryBuilder.destroy(registry);
            }
        }
    }

    @Test
    void ac_vnd_25_reads_the_boot_key_map_without_cleansing_it() throws IllegalAccessException {
        try (SessionFactory sf = factory()) {
            var registry = new StandardServiceRegistryBuilder()
                    .applySetting(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:boot-unique-keys").build();
            try {
                var metadata = new MetadataSources(registry).addAnnotatedClass(Owner.class).buildMetadata();
                var table = metadata.getEntityBinding(Owner.class.getName()).getTable();
                var id = table.getPrimaryKey().getColumn(0);
                table.getOrCreateUniqueKey("pk_duplicate").addColumn(id);
                assertThat(HibernateUniqueKeys.capture(metadata)).isEmpty();
                new HibernateUniqueKeys().integrate(metadata, null, sf.unwrap(SessionFactoryImplementor.class));
                assertThat(table.getUniqueKey("pk_duplicate")).isNotNull();
                assertThat(new HibernateProviderSupport().uniqueKeys(sf, Owner.class))
                        .hasValueSatisfying(keys -> assertThat(keys).isEmpty());
            } finally {
                StandardServiceRegistryBuilder.destroy(registry);
            }
        }
    }

    @Test
    void ac_wrt_32_unique_keys_are_the_id_natural_id_unique_columns_and_constraints_by_logical_or_physical_name() {
        try (SessionFactory sf = factory()) {
            assertThat(new HibernateInsertSupport().uniqueKeys(sf, Item.class)).containsExactlyInAnyOrder(
                    Set.of("id"), Set.of("code"), Set.of("code.prefix", "code.number"), Set.of("sku"),
                    Set.of("owner"), Set.of("region", "refNo"));
        }
    }

    @Test
    void ac_wrt_32_a_table_per_class_subclass_keeps_its_parents_constraint() {
        try (SessionFactory sf = factory()) {
            assertThat(new HibernateInsertSupport().uniqueKeys(sf, Derived.class))
                    .containsExactlyInAnyOrder(Set.of("id"), Set.of("tag"));
        }
    }

    private static SessionFactory factory() {
        StandardServiceRegistryBuilder registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:unique-keys")
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, "sa")
                .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, "");
        return new Configuration().setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .addAnnotatedClass(Item.class).addAnnotatedClass(Owner.class).addAnnotatedClass(Base.class)
                .addAnnotatedClass(Derived.class).addAnnotatedClass(Aliases.class)
                .addAnnotatedClass(WideAliases.class)
                .buildSessionFactory(registry.build());
    }
}
