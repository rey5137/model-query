package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CopyWidthAssertions;
import com.rey.modelquery.core.ForeignKeyLookup;
import com.rey.modelquery.core.ForeignKeyLookup.Destination;
import com.rey.modelquery.core.ForeignKeyLookup.WriteUse;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyMapping.Access;
import com.rey.modelquery.core.ForeignKeyMapping.Storage;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.tck.inheritance.GateEntities;
import com.rey.modelquery.tck.portability.child.ChildEntities;
import com.rey.modelquery.tck.vnd.ins.InsertProbes;
import jakarta.persistence.AssociationOverride;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Table;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.PluralAttribute;
import jakarta.persistence.metamodel.SingularAttribute;
import java.io.ByteArrayInputStream;
import java.io.Serializable;
import java.lang.reflect.AnnotatedElement;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeSet;
import org.hibernate.AnnotationException;
import org.hibernate.SessionFactory;
import org.hibernate.annotations.Any;
import org.hibernate.annotations.AnyDiscriminatorValue;
import org.hibernate.annotations.AnyKeyJavaClass;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.JoinColumnOrFormula;
import org.hibernate.annotations.JoinFormula;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.annotations.SoftDelete;
import org.hibernate.annotations.Struct;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.Configuration;
import org.hibernate.type.SqlTypes;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypesScanner;
import org.springframework.util.ClassUtils;

/** AC-VND-31. Each ordinary fixture table contains only its id and the foreign key being measured. */
class ForeignKeyColumnCountTest {
    private final HibernateProviderSupport provider = new HibernateProviderSupport();

    @Test
    void ac_vnd_31_the_provider_counts_the_physical_key_in_the_mapped_table() {
        var cfg = new Configuration().setProperty("hibernate.connection.url", "jdbc:h2:mem:foreign-key-width")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").addResource("META-INF/width-orm.xml");
        for (Class<?> type : getClass().getDeclaredClasses()) {
            if (type.isAnnotationPresent(Entity.class)) {
                cfg.addAnnotatedClass(type);
            }
        }
        try (var sf = cfg.buildSessionFactory()) {
            for (var use : WriteUse.values()) {
                for (String path : List.of("formulaOnly.id", "mixed.id.b", "linked.id", "plain.inverse.id")) {
                    assertThat(provider.foreignKeyDestination(sf, Owner.class, path, use))
                            .as(path).isEqualTo(Destination.NOT_FOREIGN_KEY);
                }
                assertThat(provider.foreignKeyDestination(sf, Owner.class, "mixed.id.a", use))
                        .isEqualTo(Destination.FOREIGN_KEY);
                for (String path : List.of("target.linkOwner", "target.linkOwner.id", "target.inverse")) {
                    assertThat(provider.foreignKeyDestination(sf, SingleRef.class, path, use))
                            .as(path).isEqualTo(Destination.NOT_FOREIGN_KEY);
                }
                assertThat(provider.foreignKeyDestination(sf, Plain.class, "inverse.id", use))
                        .isEqualTo(Destination.NOT_FOREIGN_KEY);
                assertThat(provider.foreignKeyDestination(sf, Bag.class, "places.target.id.a", use))
                        .isEqualTo(Destination.NOT_FOREIGN_KEY);
            }
            width(sf, SingleRef.class, "target", "single_ref", 1);
            width(sf, PairRef.class, "target", "pair_ref", 2);
            width(sf, CompoundRef.class, "target", "compound_ref", 2);
            width(sf, GenericIdRef.class, "target", "generic_id_ref", 2);
            width(sf, InsideRef.class, "target", "inside_ref", 2);
            width(sf, Inside.class, "id.target", "inside", 2);
            width(sf, InsideRef.class, "target.id.target", "inside_ref", 2);
            width(sf, DerivedRef.class, "parent.target", "derived_ref", 1);
            copyKeyPart(sf, DerivedRef.class, "parent.target", Plain.class);
            assertThatThrownBy(() -> copyKeyPart(sf, InsideRef.class, "target.id.target", Pair.class))
                    .hasMessageContainingAll("MQ1804", "target.id.target", "several columns", "native update");
            for (String path : List.of("parent.id", "parent.target.id", "parent.target.inverse")) {
                assertThat(provider.foreignKeyMapping(sf, DerivedRef.class, path)).as(path).isEmpty();
            }
            width(sf, Derived.class, "target", "derived", 1);
            var shared = new ForeignKeyMapping(2, true, true, Storage.COLUMNS, false, Access.READ_ONLY);
            assertThat(provider.foreignKeyMapping(sf, SharedId.class, "target")).contains(shared);
            assertThat(provider.foreignKeyMapping(sf, Inside.class, "id.target"))
                    .contains(new ForeignKeyMapping(2, true, true, Storage.COLUMNS));
            assertThat(provider.foreignKeyMapping(sf, Derived.class, "target"))
                    .contains(new ForeignKeyMapping(1, true, true, Storage.COLUMNS));
            assertThat(provider.foreignKeyMapping(sf, DerivedRef.class, "parent.target"))
                    .contains(new ForeignKeyMapping(1, true, false, Storage.COLUMNS));
            assertThat(provider.foreignKeyMapping(sf, Narrower.class, "target"))
                    .contains(new ForeignKeyMapping(1, false, false, Storage.COLUMNS));
            assertThat(provider.foreignKeyMapping(sf, Wider.class, "target"))
                    .contains(new ForeignKeyMapping(2, true, false, Storage.COLUMNS));
            width(sf, SharedId.class, "target", "shared_id", 2);
            width(sf, Wider.class, "target", "wider", 2);
            width(sf, Narrower.class, "target", "narrower", 1);
            width(sf, WiderPlace.class, "place.target", "wider_place", 2);
            width(sf, NarrowerPlace.class, "place.target", "narrower_place", 1);
            width(sf, XmlRef.class, "target", "xml", 1);
            width(sf, GenericRef.class, "target", "generic_ref", 2);
            width(sf, GenericPlace.class, "place.target", "generic_place", 2);
            width(sf, GenericEmbedding.class, "place.target", "generic_embedding", 2);
            width(sf, Nested.class, "spot.place.target", "nested", 2);
            width(sf, Bag.class, "places.target", "places", 2);
            width(sf, JoinedChild.class, "target", "joined", 2);
            width(sf, Repeated.class, "target", "repeated", 2);
            width(sf, Owner.class, "linked", "link", 1);
            for (String path : List.of("id", "missing", "target.id", "target.id.a", "target.")) {
                assertThat(provider.foreignKeyMapping(sf, PairRef.class, path)).as(path).isEmpty();
            }
            assertThat(provider.foreignKeyMapping(sf, Bag.class, "places")).isEmpty();
            assertThat(provider.foreignKeyMapping(sf, Nested.class, "spot.place")).isEmpty();
            assertThat(provider.foreignKeyMapping(sf, String.class, "target")).isEmpty();
            specialKeys(sf);
            anyCopies(sf);
        }
    }

    private void anyCopies(SessionFactory sf) {
        var root = TableField.root(Owner.class);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var any = ColumnField.of(Long.class, root, "polymorphic", Object.class);
        var columns = InsertColumns.<Long, Owner>of(root).addKey(id, row -> row).add(any, row -> null);
        var bulk = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                .setExpression(any, (current, cb) -> current).all().build();
        String advice = "use a parameterized native update that sets every foreign key column";
        assertAll(
                () -> checkCopy(() -> copyKeyPart(sf, Owner.class, "polymorphic", Object.class),
                        "MQ1804", "setFromRow", advice),
                () -> checkCopy(() -> ValuesInsert.builder(columns, Long.class, List.of(1L)).onConflict(id)
                        .doUpdate(u -> u.setExpression(any, (stored, incoming, cb) -> stored)).anyUniqueKey().build()
                        .checkForeignKeys(sf.getCriteriaBuilder(), RenderOptions.portable(), sf.getMetamodel(),
                                lookup(sf)),
                        "MQ1804", "setExpression", advice),
                () -> checkCopy(() -> ValuesInsert.builder(columns, Long.class, List.of(1L)).onConflict(id)
                        .doUpdate(u -> u.setExpression(any, (stored, incoming, cb) -> incoming)).anyUniqueKey().build()
                        .checkForeignKeys(sf.getCriteriaBuilder(), RenderOptions.portable(), sf.getMetamodel(),
                                lookup(sf)),
                        "MQ1804", "setExpression", advice),
                () -> checkCopy(() -> bulk.checkForeignKeys(sf.getCriteriaBuilder(),
                        RenderOptions.portable(), (type, key) -> null, lookup(sf)),
                        "MQ1609", "setExpression", advice));
        sf.inTransaction(s -> {
            s.createNativeMutationQuery("insert into mq_fkw_owner(id,kind,any_id) values (77,'P',3)")
                    .executeUpdate();
            String select = "select kind,any_id from mq_fkw_owner where id=77";
            assertThat(s.createNativeQuery(select, Object[].class).getSingleResult()).containsExactly("P", 3L);
            assertThat(s.createNativeMutationQuery("update mq_fkw_owner set kind=:kind,any_id=:key where id=:id")
                    .setParameter("kind", "P").setParameter("key", 11L).setParameter("id", 77L)
                    .executeUpdate()).isOne();
            assertThat(s.createNativeQuery(select, Object[].class).getSingleResult()).containsExactly("P", 11L);
        });
    }

    private <E, T> void copyKeyPart(SessionFactory sf, Class<E> entity, String path, Class<T> target) {
        var root = TableField.root(entity);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var part = ColumnField.of(Long.class, root, path, target);
        var columns = InsertColumns.<Long, E>of(root).addKey(id, row -> row).add(part, row -> null);
        var insert = ValuesInsert.builder(columns, Long.class, List.of(1L)).onConflict(id)
                .doUpdate(u -> u.setFromRow(part)).anyUniqueKey().build();
        insert.checkForeignKeys(sf.getCriteriaBuilder(), RenderOptions.portable(), sf.getMetamodel(), lookup(sf));
    }

    private OptionalInt width(EntityManagerFactory sf, Class<?> entity, String path) {
        return provider.foreignKeyMapping(sf, entity, path).filter(ForeignKeyMapping::hasColumnCount)
                .map(key -> OptionalInt.of(key.columnCount()))
                .orElseGet(OptionalInt::empty);
    }

    private void width(SessionFactory sf, Class<?> entity, String path, String table, int expected) {
        long columns = sf.fromSession(s -> s.createNativeQuery("""
                select count(*) from information_schema.columns
                where table_schema = 'PUBLIC' and table_name = upper(:table) and column_name <> 'ID'
                  and (table_name <> 'MQ_FKW_DERIVED_REF' or column_name <> 'PARENT_ID')
                """, Long.class).setParameter("table", "mq_fkw_" + table).getSingleResult());
        assertThat(columns).as(table).isEqualTo(expected);
        assertThat(width(sf, entity, path))
                .as("%s.%s", entity.getSimpleName(), path).hasValue(Math.toIntExact(columns));
    }

    private void specialKeys(SessionFactory sf) {
        sf.inTransaction(s -> {
            var owner = new Owner();
            owner.plain = owner.formulaOnly = owner.ghost = owner.linked = new Plain();
            owner.polymorphic = owner.plain;
            owner.plain.inverse = owner;
            owner.mixed = owner.shared = new Pair();
            owner.soft = new Soft();
            owner.restricted = new Restricted();
            var other = new Plain();
            other.id = 77L;
            owner.readOnly = owner.plain;
            owner.stored = other.id;
            List.of(owner.plain, other, owner.mixed, owner.soft, owner.restricted, owner).forEach(s::persist);
        });
        sf.inSession(s -> {
            var row = s.createNativeQuery("""
                    select plain_id, ghost_id, soft_id, restricted_id, stored_id, shared_a, shared_b,
                           pair_a, kind, any_id from mq_fkw_owner
                    """, Object[].class).getSingleResult();
            assertThat(row).containsExactly(11L, 11L, 44L, 55L, 77L, 22L, 33L, 22L, "P", 11L);
            assertThat(s.createNativeQuery("select linked_id from mq_fkw_link", Long.class).getSingleResult())
                    .isEqualTo(11L);
        });
        for (String path : List.of("plain", "ghost", "soft", "restricted", "readOnly")) {
            assertThat(width(sf, Owner.class, path)).as(path).hasValue(1);
        }
        assertThat(width(sf, Owner.class, "shared")).hasValue(2);
        assertThat(provider.foreignKeyMapping(sf, Owner.class, "polymorphic")).isEmpty();
        access(sf, Owner.class, "formulaOnly", Access.FORMULA_ONLY);
        access(sf, Owner.class, "mixed", Access.MIXED);
        access(sf, Plain.class, "inverse", Access.INVERSE);
        access(sf, Owner.class, "readOnly", Access.READ_ONLY);
        access(sf, Owner.class, "soft", Access.UPDATABLE);
        width(sf, LinkOwner.class, "secondary", "secondary", 1);
        width(sf, LinkOwner.class, "destination", "joint", 1);
        assertAll(this::aggregateKeys,
                () -> access(sf, Plain.class, "linkOwner", Access.INVERSE));
    }

    private void access(SessionFactory sf, Class<?> entity, String path, Access access) {
        var key = provider.foreignKeyMapping(sf, entity, path).orElseThrow();
        assertThat(key.access()).as(path).isEqualTo(access);
        if (access != Access.UPDATABLE && access != Access.READ_ONLY) {
            assertThat(key.columnCount()).as(path).isZero();
            assertThat(width(sf, entity, path)).as(path).isEmpty();
        }
    }

    private void aggregateKeys() {
        // Offline because not every database can map a to-one inside an aggregate.
        var cfg = mapping(Aggregates.class)
                .setProperty("hibernate.boot.allow_jdbc_metadata_access", "false")
                .setProperty("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect");
        try (var sf = cfg.buildSessionFactory()) {
            for (var use : WriteUse.values()) {
                assertThat(provider.foreignKeyDestination(sf, Aggregates.class, "json.place.target.id.a", use))
                        .isEqualTo(use == WriteUse.INSERT ? Destination.NOT_FOREIGN_KEY : Destination.FOREIGN_KEY);
                assertThat(provider.foreignKeyDestination(sf, Aggregates.class, "detail.record.target.id.a", use))
                        .isEqualTo(Destination.FOREIGN_KEY);
            }
            assertAll(() -> assertThat(provider.foreignKeyMapping(sf, Aggregates.class, "json.direct"))
                            .as("JSON").contains(new ForeignKeyMapping(2, true, false, Storage.DOCUMENT)),
                    () -> assertThat(provider.foreignKeyMapping(sf, Aggregates.class, "json.place.target"))
                            .as("JSON, one level down")
                            .contains(new ForeignKeyMapping(2, true, false, Storage.NESTED_DOCUMENT)),
                    () -> assertThat(provider.foreignKeyMapping(sf, Aggregates.class, "detail.record.target"))
                            .as("struct").contains(new ForeignKeyMapping(2, true, false, Storage.STRUCT)));
        }
    }

    @Table(name = "mq_fkw_aggregate")
    static class Aggregates {
        @Id Long id;
        @JdbcTypeCode(SqlTypes.JSON) Document json;
        @Embedded Detail detail;
    }

    @Embeddable
    static class Document {
        @Embedded KeyRef place;
        @ManyToOne Pair direct;
        Long amount;
    }

    @Embeddable
    static class KeyRef {
        @ManyToOne Pair target;
    }

    @Embeddable
    static class Detail {
        @Embedded Part record;
    }

    @Embeddable @Struct(name = "mq_fkw_agg_type")
    static class Part {
        @ManyToOne Pair target;
        Long amount;
    }

    @Test
    void ac_vnd_31_one_read_only_join_column_prevents_a_composite_mapping() {
        var cfg = mapping(MixedFlags.class).setProperty("hibernate.connection.url", "jdbc:h2:mem:foreign-key-mixed");
        assertThatThrownBy(() -> cfg.buildSessionFactory().close())
                .isInstanceOf(AnnotationException.class).hasMessageContaining("mix insertable");
    }

    // Keep these mappings out of persistence-unit discovery.
    private Configuration mapping(Class<?> entity) {
        String mapping = """
                <entity-mappings xmlns="https://jakarta.ee/xml/ns/persistence/orm" version="3.1">
                    <entity class="%s" access="FIELD"/>
                </entity-mappings>
                """.formatted(entity.getName());
        var cfg = new Configuration().addAnnotatedClass(Pair.class);
        cfg.addInputStream(new ByteArrayInputStream(mapping.getBytes(StandardCharsets.UTF_8)));
        return cfg;
    }

    @Table(name = "mq_fkw_mixed_flags")
    static class MixedFlags {
        @Id Long id;
        @Column(name = "pair_b") Long stored;
        @ManyToOne
        @JoinColumns({@JoinColumn(name = "pair_a", referencedColumnName = "a"),
                @JoinColumn(name = "pair_b", referencedColumnName = "b", insertable = false, updatable = false)})
        Pair pair;
    }

    @Test
    void ac_vnd_31_ac_wrt_64_every_fixture_to_one_has_a_width_and_writes_its_key_or_is_refused() {
        // A named unit may load only its explicitly listed entities. Register the whole fixture package.
        var managed = new PersistenceManagedTypesScanner(new DefaultResourceLoader())
                .scan("com.rey.modelquery.tck").getManagedClassNames().stream()
                .<Class<?>>map(name -> ClassUtils.resolveClassName(name, null)).toList();
        // The negative subtype restriction fixture cannot boot on both lines. Its parent is swept below.
        var rejected = GateEntities.SubtypeRestrictedCard.class;
        assertThat(rejected.getDeclaredFields()).singleElement()
                .satisfies(field -> assertThat(field.getType()).isEqualTo(String.class));
        var fixtures = managed.stream().filter(type -> type.isAnnotationPresent(Entity.class))
                .filter(type -> type != rejected).toList();
        assertThat(fixtures).contains(Owner.class, ForeignKeyWriteTest.Ticket.class);
        try (var registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.url", "jdbc:h2:mem:foreign-key-sweep").build()) {
            var sources = new MetadataSources(registry).addResource("META-INF/width-orm.xml");
            fixtures.forEach(sources::addAnnotatedClass);
            // Only Code needs auto-application. The isolated String converter would also claim unrelated ids.
            var tables = sources.getMetadataBuilder().applyAttributeConverter(ChildEntities.CodeConverter.class, true)
                    .build();
            try (var sf = tables.buildSessionFactory()) {
                var entities = sf.getMetamodel().getEntities();
                assertThat(entities).hasSize(fixtures.size() + 1); // XmlRef
                var early = new TreeSet<String>();
                var values = new ValueWriteAssertions(sf, tables);
                var copies = new CopyWidthAssertions(early, values.refused);
                assertAll(entities.stream().map(entity ->
                        () -> checkPaths(sf, tables, entity.getJavaType(), entity, "", copies, values)));
                assertThat(values.rendered).isPositive();
                checkRefusals(sf, values.refused, "/value-refusals.txt");
                checkRefusals(sf, early, "/early-copy-refusals.txt");
            }
        }
    }

    private void checkRefusals(EntityManagerFactory sf, TreeSet<String> early, String file) {
        // Restricted targets can be joined or read locally. Each has a complete expected list.
        String mode = lookup(sf).answer(Owner.class, "restricted") == ForeignKeyLookup.Answer.TARGET_JOINED
                ? "joined" : "local";
        var expected = new TreeSet<String>();
        try (var lines = new java.util.Scanner(getClass().getResourceAsStream(file),
                StandardCharsets.UTF_8)) {
            while (lines.hasNextLine()) {
                var entry = lines.nextLine().split(" ", 2);
                if (entry[0].equals("both") || entry[0].equals(mode)) {
                    expected.add(entry[1]);
                }
            }
        }
        assertThat(early).containsExactlyElementsOf(expected);
    }

    private static void checkCopy(Runnable action, String... message) {
        if (InsertProbes.hibernateMajor() == 6) {
            assertThatThrownBy(action::run).hasMessageContainingAll(message);
        } else {
            action.run();
        }
    }

    private ForeignKeyLookup lookup(EntityManagerFactory sf) {
        return new ForeignKeyLookup() {
            @Override
            public KeyAssignment assignment(Class<?> entity, String path) {
                return provider.foreignKeyAssignment(sf, entity, path);
            }

            @Override
            public Answer answer(Class<?> entity, String path) {
                return Answer.valueOf(provider.foreignKeyColumn(sf, entity, path).name());
            }

            @Override
            public Optional<ForeignKeyMapping> mapping(Class<?> entity, String path) {
                return provider.foreignKeyMapping(sf, entity, path);
            }
        };
    }

    private void checkPaths(EntityManagerFactory sf, Metadata tables, Class<?> root, ManagedType<?> type,
            String prefix, CopyWidthAssertions copies, ValueWriteAssertions values) {
        for (var attribute : type.getAttributes()) {
            String path = prefix + attribute.getName();
            var member = (AnnotatedElement) attribute.getJavaMember();
            if (member.isAnnotationPresent(Any.class)) {
                // A discriminated association can have no JPA attribute kind.
                assertThat(provider.foreignKeyMapping(sf, root, path)).as(path).isEmpty();
                continue;
            }
            assertThat(attribute.getPersistentAttributeType()).as("%s.%s", root, path).isNotNull();
            switch (attribute.getPersistentAttributeType()) {
                case ONE_TO_ONE, MANY_TO_ONE -> {
                    var answer = width(sf, root, path);
                    var columns = OptionalInt.empty();
                    List<String> keyNames = List.of();
                    String label = root.getName() + "." + path;
                    var one = member.getAnnotation(OneToOne.class);
                    if (one != null && !one.mappedBy().isEmpty()) {
                        assertThat(answer).as("%s inverse side", label).isEmpty();
                    } else if (formula(member)) {
                        assertThat(answer).as("%s formula in key", label).isEmpty();
                    } else {
                        var mapping = tables.getEntityBinding(root.getName());
                        String[] names = path.split("\\.");
                        var value = mapping.getRecursiveProperty(names[0]).getValue();
                        for (int i = 1; i < names.length; i++) {
                            if (value instanceof org.hibernate.mapping.Collection collection) {
                                value = collection.getElement();
                            }
                            value = ((org.hibernate.mapping.Component) value).getProperty(names[i]).getValue();
                        }
                        var key = value.getColumns().isEmpty()
                                && (one != null || member.isAnnotationPresent(MapsId.class))
                                ? mapping.getIdentifier() : value;
                        keyNames = key.getColumns().stream().map(org.hibernate.mapping.Column::getName).toList();
                        long count = key.getTable().getColumns().stream().filter(key.getColumns()::contains).count();
                        assertThat(count).as(label).isPositive();
                        columns = OptionalInt.of(Math.toIntExact(count));
                        assertThat(answer).as(label).isEqualTo(columns);
                    }
                    values.check(root, path, attribute.getJavaType(), keyNames);
                    copies.check(sf, root, path, attribute.getJavaType(), lookup(sf), columns);
                }
                case EMBEDDED, ELEMENT_COLLECTION -> {
                    var nested = attribute instanceof PluralAttribute<?, ?, ?> plural ? plural.getElementType()
                            : ((SingularAttribute<?, ?>) attribute).getType();
                    if (nested instanceof ManagedType<?> component) {
                        checkPaths(sf, tables, root, component, path + ".", copies, values);
                    }
                }
                default -> { }
            }
        }
    }

    private static boolean formula(AnnotatedElement member) {
        for (var part : member.getAnnotationsByType(JoinColumnOrFormula.class)) {
            if (!part.formula().value().isEmpty()) {
                return true;
            }
        }
        return member.isAnnotationPresent(JoinFormula.class);
    }

    @Embeddable
    static class Key implements Serializable {
        Long a;
        Long b;
    }

    @IdClass(Key.class)
    @Entity @Table(name = "mq_fkw_compound")
    static class Compound {
        @Id Long a;
        @Id Long b;
    }

    @MappedSuperclass
    static class Base<K extends Serializable> {
        @EmbeddedId K id;
    }

    @Entity @Table(name = "mq_fkw_generic_id")
    static class GenericId extends Base<Key> {}

    @Embeddable
    static class InsideKey<P> implements Serializable {
        @ManyToOne P target;
    }

    @Entity @Table(name = "mq_fkw_inside")
    static class Inside {
        @EmbeddedId InsideKey<Pair> id;
    }

    @MappedSuperclass
    static class Row {
        @Id Long id;
    }

    @Entity @Table(name = "mq_fkw_single_ref")
    static class SingleRef extends Row {
        @ManyToOne @JoinColumn(name = "target_id") Plain target;
    }

    @Entity @Table(name = "mq_fkw_pair_ref")
    static class PairRef extends Row {
        @ManyToOne Pair target;
    }

    @Entity @Table(name = "mq_fkw_compound_ref")
    static class CompoundRef extends Row {
        @ManyToOne Compound target;
    }

    @Entity @Table(name = "mq_fkw_generic_id_ref")
    static class GenericIdRef extends Row {
        @ManyToOne GenericId target;
    }

    @Entity @Table(name = "mq_fkw_inside_ref")
    static class InsideRef extends Row {
        @ManyToOne Inside target;
    }

    @Entity @Table(name = "mq_fkw_derived_ref")
    static class DerivedRef extends Row {
        @ManyToOne Derived parent;
    }

    static class DerivedKey implements Serializable {
        Long target;
        Long id;
    }

    @IdClass(DerivedKey.class)
    @Entity @Table(name = "mq_fkw_derived")
    static class Derived {
        @Id @ManyToOne Plain target;
        @Id Long id;
    }

    @Entity @Table(name = "mq_fkw_shared_id")
    static class SharedId {
        @EmbeddedId Key id;
        @MapsId @ManyToOne Pair target;
    }

    @MappedSuperclass
    static class ByCode extends Row {
        @ManyToOne @JoinColumn(name = "target_code", referencedColumnName = "code") Pair target;
    }

    @MappedSuperclass
    static class ByKey extends Row {
        @ManyToOne
        @JoinColumns({@JoinColumn(name = "ta", referencedColumnName = "a"),
                @JoinColumn(name = "tb", referencedColumnName = "b")})
        Pair target;
    }

    @AssociationOverride(name = "target", joinColumns = {@JoinColumn(name = "ta", referencedColumnName = "a"),
            @JoinColumn(name = "tb", referencedColumnName = "b")})
    @Entity @Table(name = "mq_fkw_wider")
    static class Wider extends ByCode {}

    @AssociationOverride(name = "target", joinColumns = @JoinColumn(name = "tc", referencedColumnName = "code"))
    @Entity @Table(name = "mq_fkw_narrower")
    static class Narrower extends ByKey {}

    @Embeddable
    static class CodePlace {
        @ManyToOne @JoinColumn(name = "target_code", referencedColumnName = "code") Pair target;
    }

    @Embeddable
    static class Place {
        @ManyToOne
        @JoinColumns({@JoinColumn(name = "ta", referencedColumnName = "a"),
                @JoinColumn(name = "tb", referencedColumnName = "b")})
        Pair target;
    }

    @Entity @Table(name = "mq_fkw_wider_place")
    static class WiderPlace extends Row {
        @Embedded
        @AssociationOverride(name = "target", joinColumns = {@JoinColumn(name = "ta", referencedColumnName = "a"),
                @JoinColumn(name = "tb", referencedColumnName = "b")})
        CodePlace place;
    }

    @Entity @Table(name = "mq_fkw_narrower_place")
    static class NarrowerPlace extends Row {
        @Embedded
        @AssociationOverride(name = "target", joinColumns = @JoinColumn(name = "tc", referencedColumnName = "code"))
        Place place;
    }

    static class XmlRef {
        Long id;
        Pair target;
    }

    @MappedSuperclass
    static class Link<P> extends Row {
        @ManyToOne P target;
    }

    @Entity @Table(name = "mq_fkw_generic_ref")
    static class GenericRef extends Link<Pair> {}

    @Embeddable
    static class Box<P> {
        @ManyToOne P target;
    }

    @Entity @Table(name = "mq_fkw_generic_place")
    static class GenericPlace extends Row {
        @Embedded Box<Pair> place;
    }

    @MappedSuperclass
    static class Container<P> extends Row {
        @Embedded P place;
    }

    @Entity @Table(name = "mq_fkw_generic_embedding")
    static class GenericEmbedding extends Container<Place> {}

    @Embeddable
    static class Spot {
        @Embedded Place place;
    }

    @Entity @Table(name = "mq_fkw_nested")
    static class Nested extends Row {
        @Embedded Spot spot;
    }

    @Entity @Table(name = "mq_fkw_bag")
    static class Bag extends Row {
        @ElementCollection @CollectionTable(name = "mq_fkw_places", joinColumns = @JoinColumn(name = "id"))
        List<Place> places;
    }

    @Inheritance(strategy = InheritanceType.JOINED)
    @Entity @Table(name = "mq_fkw_joined")
    static class Joined extends ByKey {}

    @Entity @Table(name = "mq_fkw_joined_child")
    static class JoinedChild extends Joined {}

    @Inheritance(strategy = InheritanceType.TABLE_PER_CLASS)
    @Entity @Table(name = "mq_fkw_repeating")
    static class Repeating extends ByKey {}

    @Entity @Table(name = "mq_fkw_repeated")
    static class Repeated extends Repeating {}

    @Entity @Table(name = "mq_fkw_plain")
    static class Plain {
        @Id Long id = 11L;
        @OneToOne(mappedBy = "plain") Owner inverse;
        @OneToOne(mappedBy = "destination") LinkOwner linkOwner;
    }

    @Entity @Table(name = "mq_fkw_pair")
    static class Pair implements Serializable {
        @EmbeddedId Key id = new Key();
        @Column(unique = true) Long code = 99L;

        Pair() {
            id.a = 22L;
            id.b = 33L;
        }
    }

    @Entity @SoftDelete @Table(name = "mq_fkw_soft")
    static class Soft {
        @Id Long id = 44L;
    }

    @Entity @SQLRestriction("id > 0") @Table(name = "mq_fkw_restricted")
    static class Restricted {
        @Id Long id = 55L;
    }

    @Entity @Table(name = "mq_fkw_link_owner")
    @SecondaryTable(name = "mq_fkw_secondary")
    static class LinkOwner {
        @Id Long id;
        @ManyToOne @JoinColumn(name = "other_id", table = "mq_fkw_secondary") Plain secondary;
        @OneToOne @JoinTable(name = "mq_fkw_joint", joinColumns = @JoinColumn(name = "id"),
                inverseJoinColumns = @JoinColumn(name = "destination_id"))
        Plain destination;
    }

    @Entity @Table(name = "mq_fkw_owner")
    static class Owner {
        @Id Long id = 66L;
        @OneToOne @JoinColumn(name = "plain_id") Plain plain;
        @ManyToOne @JoinTable(name = "mq_fkw_link", joinColumns = @JoinColumn(name = "id"),
                inverseJoinColumns = @JoinColumn(name = "linked_id")) Plain linked;
        @ManyToOne @JoinFormula(value = "11", referencedColumnName = "id") Plain formulaOnly;
        @ManyToOne
        @JoinColumnOrFormula(column = @JoinColumn(name = "pair_a", referencedColumnName = "a"))
        @JoinColumnOrFormula(formula = @JoinFormula(value = "33", referencedColumnName = "b"))
        Pair mixed;
        @Column(name = "stored_id") Long stored;
        @ManyToOne @JoinColumn(name = "stored_id", insertable = false, updatable = false) Plain readOnly;
        @ManyToOne
        @JoinColumns({@JoinColumn(name = "shared_a", referencedColumnName = "a"),
                @JoinColumn(name = "shared_b", referencedColumnName = "b")})
        Pair shared;
        @Column(name = "shared_b", insertable = false, updatable = false) Long sharedPart;
        @ManyToOne @NotFound(action = NotFoundAction.IGNORE) @JoinColumn(name = "ghost_id") Plain ghost;
        @ManyToOne @JoinColumn(name = "soft_id") Soft soft;
        @ManyToOne @JoinColumn(name = "restricted_id") Restricted restricted;
        @Any
        @AnyDiscriminatorValue(discriminator = "P", entity = Plain.class)
        @Column(name = "kind") @AnyKeyJavaClass(Long.class) @JoinColumn(name = "any_id") Object polymorphic;
    }
}
