package com.rey.modelquery.tck.src;

import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTarget;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Converter;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.util.List;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.NaturalId;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;

public final class KeyJoinFixture {

    private KeyJoinFixture() {
    }

    static Stream<TckTarget> targets() {
        return TckTarget.selected().stream();
    }

    static SessionFactory factory(TckDatabase database, Class<?>... entities) {
        return factoryWithMapping(database, null, entities);
    }

    static SessionFactory factory(TckDatabase database, StatementInspector inspector, Class<?>... entities) {
        return factory(database, null, inspector, entities);
    }

    static SessionFactory factoryWithInListPadding(TckDatabase database, StatementInspector inspector,
            Class<?>... entities) {
        return factory(database, null, inspector, true, entities);
    }

    static SessionFactory factoryWithMapping(TckDatabase database, String mapping, Class<?>... entities) {
        return factory(database, mapping, null, entities);
    }

    private static SessionFactory factory(TckDatabase database, String mapping, StatementInspector inspector,
            Class<?>... entities) {
        return factory(database, mapping, inspector, false, entities);
    }

    private static SessionFactory factory(TckDatabase database, String mapping, StatementInspector inspector,
            boolean inListPadding, Class<?>... entities) {
        var settings = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, database.jdbcUrl())
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, database.username())
                .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, database.password());
        return factory(settings, mapping, inspector, inListPadding, entities);
    }

    public static SessionFactory factory(DataSource dataSource, StatementInspector inspector, Class<?>... entities) {
        var settings = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_NON_JTA_DATASOURCE, dataSource);
        return factory(settings, null, inspector, false, entities);
    }

    private static SessionFactory factory(StandardServiceRegistryBuilder settings, String mapping,
            StatementInspector inspector, boolean inListPadding, Class<?>... entities) {
        settings.applySetting(AvailableSettings.HBM2DDL_AUTO, "create-only")
                .applySetting(AvailableSettings.IN_CLAUSE_PARAMETER_PADDING, inListPadding)
                .applySetting("hibernate.hbm2ddl.halt_on_error", true);
        if (inspector != null) {
            settings.applySetting(AvailableSettings.STATEMENT_INSPECTOR, inspector);
        }
        var registry = settings.build();
        try {
            var sources = new MetadataSources(registry).addAnnotatedClasses(entities);
            if (mapping != null) {
                sources.addResource(mapping);
            }
            return sources.buildMetadata().buildSessionFactory();
        } catch (RuntimeException | Error failure) {
            StandardServiceRegistryBuilder.destroy(registry);
            throw failure;
        }
    }

    public static void seed(SessionFactory factory) {
        seed(factory, "A", "B", "orphan");
    }

    public static void seed(SessionFactory factory, String first, String second, String orphan) {
        factory.inTransaction(session -> {
            session.persist(new Sku(101L, first, "visible"));
            session.persist(new Sku(102L, second, "hidden"));
            var parent = new OrderLine(1L, "stored:" + first);
            session.persist(parent);
            for (var child : List.of(new OrderLine(2L, "stored:" + second), new OrderLine(3L, orphan),
                    new OrderLine(4L, null))) {
                child.parent = parent;
                session.persist(child);
            }
            session.persist(new OrderLine(5L, "stored:" + first));
        });
    }

    @Entity
    @Table(name = "mq_sku_order_lines")
    public static class OrderLine {
        @Id
        Long id;
        @Column(name = "sku_code")
        String skuCode;
        /** The same column, stored as {@link Sku#code} is, so a join may pair the two (R-COL-14). */
        @Column(name = "sku_code", insertable = false, updatable = false)
        @Convert(converter = SkuCodeConverter.class)
        String skuKey;
        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(name = "parent_id")
        OrderLine parent;
        @Column(name = "parent_id", insertable = false, updatable = false)
        Long parentId;
        @OneToMany(mappedBy = "parent")
        List<OrderLine> children;

        OrderLine() {
        }

        OrderLine(long id, String skuCode) {
            this.id = id;
            this.skuCode = skuCode;
        }
    }

    @Entity
    @Table(name = "mq_skus")
    public static class Sku {
        @Id
        Long id;
        @Column(unique = true)
        @Convert(converter = SkuCodeConverter.class)
        String code;
        String name;
        Long region;

        Sku() {
        }

        Sku(long id, String code, String name) {
            this.id = id;
            this.code = code;
            this.name = name;
        }
    }

    @Converter
    public static class SkuCodeConverter implements AttributeConverter<String, String> {
        @Override
        public String convertToDatabaseColumn(String code) {
            return code == null ? null : "stored:" + code;
        }

        @Override
        public String convertToEntityAttribute(String value) {
            // An orphan line's code was never converted, and a key check reads it with the row.
            return value == null || !value.startsWith("stored:") ? value : value.substring("stored:".length());
        }
    }

    @Embeddable
    static class ValueCode {
        String text;
    }

    @Embeddable
    static class UniqueCode {
        @Column(unique = true)
        String text;
    }

    @Entity
    @Table(name = "mq_discovery_keys",
            uniqueConstraints = {
                @UniqueConstraint(columnNames = {"region_code", "local_code"}),
                @UniqueConstraint(columnNames = "implicitConstraint")
            },
            indexes = {
                @Index(columnList = "indexed_code", unique = true),
                @Index(columnList = "implicitIndex", unique = true),
                @Index(columnList = "notUnique")
            })
    static class DiscoveryKeys {
        @Id
        Long id;
        @NaturalId(mutable = true)
        String naturalCode;
        @Column(name = "region_code")
        String region;
        @Column(name = "local_code")
        String local;
        @Column(name = "indexed_code")
        String indexed;
        String implicitConstraint;
        String implicitIndex;
        String notUnique;
        @Embedded
        @AttributeOverride(name = "text", column = @Column(name = "unique_override", unique = true))
        ValueCode overridden;
        @Embedded
        @AttributeOverride(name = "text", column = @Column(name = "nonunique_override"))
        UniqueCode suppressed;
    }

    @Entity
    @Table(name = "mq_sku_family")
    @Inheritance(strategy = InheritanceType.SINGLE_TABLE)
    static class SingleTableParent {
        @Id
        Long id;
    }

    // Only the explicit test mappings register this subclass as an entity.
    @Table(uniqueConstraints = @UniqueConstraint(columnNames = "ignored_code"))
    static class SingleTableLeaf extends SingleTableParent {
        @Column(name = "ignored_code")
        String code;
    }

    @Entity
    @Table(name = "mq_union_parent")
    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    static class UnionParent {
        @Id
        Long id;
        @Column(unique = true)
        String code;
    }

    @Entity
    @Table(name = "mq_union_leaf")
    static class UnionLeaf extends UnionParent {
    }

    @Entity
    @Table(name = "mq_joined_key_parent", uniqueConstraints = @UniqueConstraint(columnNames = "parent_unique_code"),
            indexes = @Index(columnList = "parent_indexed_code", unique = true))
    @Inheritance(strategy = InheritanceType.JOINED)
    static class JoinedParent {
        @Id
        Long id;
        @Column(name = "code")
        String parentCode;
        @Column(name = "parent_unique_code")
        String inheritedUnique;
        @Column(name = "parent_indexed_code")
        String inheritedIndexed;
        @Column(name = "same_name", unique = true)
        String parentUniqueColumn;
    }

    @Entity
    @Table(name = "mq_joined_key_child", uniqueConstraints = @UniqueConstraint(columnNames = "code"),
            indexes = @Index(columnList = "child_only", unique = true))
    static class JoinedChild extends JoinedParent {
        String code;
        @Column(name = "child_only")
        String childCode;
        @Column(name = "same_name")
        String childSameName;
    }

    @Entity
    @Table(name = "mq_key_aliases", uniqueConstraints = @UniqueConstraint(columnNames = {"region", "local_code"}))
    static class AliasKeys {
        @Id
        Long id;
        @Column(name = "code", unique = true)
        String code;
        @Column(name = "code", insertable = false, updatable = false)
        String codeAlias;
        String region;
        @Column(name = "region", insertable = false, updatable = false)
        String regionAlias;
        @Column(name = "local_code")
        String local;
    }

    @Entity
    @Table(name = "mq_quoted_keys", uniqueConstraints = @UniqueConstraint(columnNames = "\"Region\""))
    static class QuotedKeys {
        @Id
        Long id;
        @Column(name = "\"Tag\"", unique = true)
        String uniqueTag;
        @Column(name = "\"tag\"")
        String tag;
        @Column(name = "\"Region\"")
        String uniqueRegion;
        @Column(name = "\"region\"")
        String region;
    }

    @Entity
    static class XmlKeys {
        @Id
        Long id;
        String naturalCode;
        String xmlUnique;
        @Column(unique = true)
        String ignoredAnnotation;
    }
}
