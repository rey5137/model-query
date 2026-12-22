package com.rey.modelquery.tck.src;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.Phase;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.UniqueKey;
import com.rey.modelquery.core.UniqueKey.Origin;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.harness.DifferentialDatabases;
import com.rey.modelquery.tck.harness.TckTarget;
import com.rey.modelquery.tck.src.KeyJoinFixture.AliasKeys;
import com.rey.modelquery.tck.src.KeyJoinFixture.DiscoveryKeys;
import com.rey.modelquery.tck.src.KeyJoinFixture.JoinedChild;
import com.rey.modelquery.tck.src.KeyJoinFixture.JoinedParent;
import com.rey.modelquery.tck.src.KeyJoinFixture.OrderLine;
import com.rey.modelquery.tck.src.KeyJoinFixture.QuotedKeys;
import com.rey.modelquery.tck.src.KeyJoinFixture.SingleTableLeaf;
import com.rey.modelquery.tck.src.KeyJoinFixture.SingleTableParent;
import com.rey.modelquery.tck.src.KeyJoinFixture.Sku;
import com.rey.modelquery.tck.src.KeyJoinFixture.UnionLeaf;
import com.rey.modelquery.tck.src.KeyJoinFixture.UnionParent;
import com.rey.modelquery.tck.src.KeyJoinFixture.XmlKeys;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.hibernate.AnnotationException;
import org.hibernate.SessionFactory;
import org.hibernate.Version;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class KeyDiscoveryExecutionTest {

    private static final HibernateProviderSupport PROVIDER = new HibernateProviderSupport();
    private static final TableField<OrderLine, OrderLine> LINES = TableField.root(OrderLine.class);
    private static final ColumnField<Row, OrderLine, String> CODE =
            ColumnField.of(Row.class, LINES, "skuCode", String.class);
    private static final ColumnField<Row, OrderLine, String> KEY =
            ColumnField.of(Row.class, LINES, "skuKey", String.class);

    record Row(Long id) {
    }

    static Stream<TckTarget> targets() {
        return KeyJoinFixture.targets();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_72_effective_keys_and_reflection_fallback(TckTarget target) throws SQLException {
        try (var database = DifferentialDatabases.open(target)) {
            assertThatThrownBy(() -> {
                try (var ignored = KeyJoinFixture.factoryWithMapping(database.database(),
                        "META-INF/key-join-invalid-single-table.xml", SingleTableParent.class)) {
                    assertThat(ignored.isOpen()).isTrue();
                }
            }).isInstanceOf(AnnotationException.class).hasMessageContainingAll("SINGLE_TABLE", "@Table");
        }
        try (var database = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factoryWithMapping(database.database(), "META-INF/key-join-orm.xml",
                        OrderLine.class, Sku.class, DiscoveryKeys.class, SingleTableParent.class,
                        UnionParent.class, UnionLeaf.class)) {
            assertKey(factory, Sku.class, Origin.COLUMN, "code");
            assertKey(factory, DiscoveryKeys.class, Origin.NATURAL_ID, "naturalCode");
            assertKey(factory, DiscoveryKeys.class, Origin.COLUMN, "overridden.text");
            assertKey(factory, DiscoveryKeys.class, Origin.CONSTRAINT, "region", "local");
            assertKey(factory, DiscoveryKeys.class, Origin.CONSTRAINT, "indexed");
            assertKey(factory, DiscoveryKeys.class, Origin.CONSTRAINT, "implicitConstraint");
            assertKey(factory, DiscoveryKeys.class, Origin.CONSTRAINT, "implicitIndex");
            assertThat(keys(factory, DiscoveryKeys.class)).hasSize(6);
            assertKey(factory, XmlKeys.class, Origin.COLUMN, "xmlUnique");
            boolean mapsXmlNaturalId = Version.getVersionString().startsWith("7.");
            if (mapsXmlNaturalId) {
                assertKey(factory, XmlKeys.class, Origin.NATURAL_ID, "naturalCode");
            }
            assertThat(keys(factory, XmlKeys.class)).hasSize(mapsXmlNaturalId ? 2 : 1);
            assertThat(keys(factory, SingleTableLeaf.class)).isEmpty();
            assertThat(keys(factory, UnionParent.class)).isEmpty();

            var portable = RenderOptions.portable().withMetamodel(factory.getMetamodel())
                    .withEntityJoinRenderer(PROVIDER.entityJoins().orElseThrow());
            assertThatCode(() -> resolve(factory, portable, Sku.class, "code")).doesNotThrowAnyException();
            assertThatCode(() -> resolve(factory, portable, DiscoveryKeys.class, "overridden.text"))
                    .doesNotThrowAnyException();
            assertThatCode(() -> resolve(factory, portable, DiscoveryKeys.class, "local", "region"))
                    .doesNotThrowAnyException();
            assertThatCode(() -> resolve(factory, portable, DiscoveryKeys.class, "indexed"))
                    .doesNotThrowAnyException();
            refused(factory, portable, DiscoveryKeys.class, "exactly one declared", "region");
            refused(factory, portable, DiscoveryKeys.class, "exactly one declared", "implicitConstraint");
            refused(factory, portable, DiscoveryKeys.class, "exactly one declared", "implicitIndex");
            refused(factory, portable, DiscoveryKeys.class, "exactly one declared", "naturalCode");
            refused(factory, portable, DiscoveryKeys.class, "exactly one declared", "suppressed.text");
            refused(factory, portable, XmlKeys.class, "exactly one declared", "naturalCode");
            refused(factory, portable, XmlKeys.class, "exactly one declared", "xmlUnique");
            refused(factory, portable, SingleTableLeaf.class, "SINGLE_TABLE", "code");
            refused(factory, portable, UnionParent.class, "TABLE_PER_CLASS", "code");
            assertThatCode(() -> resolve(factory, portable, UnionLeaf.class, "code")).doesNotThrowAnyException();

            var effective = portable.withUniqueKeys(entity -> PROVIDER.uniqueKeys(factory, entity));
            assertThatCode(() -> resolve(factory, effective, DiscoveryKeys.class, "implicitIndex"))
                    .doesNotThrowAnyException();
            assertThatCode(() -> resolve(factory, effective, XmlKeys.class, "xmlUnique"))
                    .doesNotThrowAnyException();
            if (mapsXmlNaturalId) {
                assertThatCode(() -> resolve(factory, effective, XmlKeys.class, "naturalCode"))
                        .doesNotThrowAnyException();
            }
            refused(factory, effective, DiscoveryKeys.class, "provider unique keys", "region");
            refused(factory, effective, UnionParent.class, "TABLE_PER_CLASS", "code");
            assertThatCode(() -> resolve(factory, effective, DiscoveryKeys.class, Uniqueness.ASSERTED, "notUnique"))
                    .doesNotThrowAnyException();
            assertThatThrownBy(() -> resolve(factory, effective, DiscoveryKeys.class, Uniqueness.ASSERTED, "missing"))
                    .isInstanceOf(ModelQueryDefinitionException.class).hasMessageContaining("basic non-id");
            var generated = QXmlKeyJoinRow.query().select(QXmlKeyJoinRow.ALL).build();
            assertThatCode(() -> generated.buildQuery(factory.getCriteriaBuilder(), Phase.MODEL, portable))
                    .doesNotThrowAnyException();
            factory.inSession(em -> assertThatThrownBy(() -> ModelQueryExecutor.create(em, OrderLine.class,
                    ModelQueryConfig.defaults()).list(generated, Limit.unlimited()))
                    .isInstanceOf(ModelQueryDefinitionException.class)
                    .hasMessageContainingAll("MQ1911", "provider unique keys", "processor found", "ignoredAnnotation"));
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_72_joined_constraints_do_not_bind_to_parent_columns(TckTarget target) throws SQLException {
        try (var database = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(database.database(), OrderLine.class,
                        JoinedParent.class, JoinedChild.class)) {
            var portable = RenderOptions.portable().withMetamodel(factory.getMetamodel())
                    .withEntityJoinRenderer(PROVIDER.entityJoins().orElseThrow());
            refused(factory, portable, JoinedChild.class, "exactly one declared", "parentCode");
            assertThatCode(() -> resolve(factory, portable, JoinedChild.class, "childCode"))
                    .doesNotThrowAnyException();
            assertKey(factory, JoinedChild.class, Origin.CONSTRAINT, "code");
            assertThat(keys(factory, JoinedChild.class))
                    .noneMatch(key -> key.forAttributes(Set.of("parentCode")).isPresent());
            refused(factory, portable, JoinedChild.class, "exactly one declared", "childSameName");
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_72_reflection_discovers_ancestor_constraints_and_indexes_on_joined_targets(TckTarget target)
            throws SQLException {
        try (var database = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(database.database(), OrderLine.class,
                        JoinedParent.class, JoinedChild.class)) {
            var portable = RenderOptions.portable().withMetamodel(factory.getMetamodel())
                    .withEntityJoinRenderer(PROVIDER.entityJoins().orElseThrow());
            assertThatCode(() -> resolve(factory, portable, JoinedChild.class, "inheritedUnique"))
                    .doesNotThrowAnyException();
            assertThatCode(() -> resolve(factory, portable, JoinedChild.class, "inheritedIndexed"))
                    .doesNotThrowAnyException();
            assertKey(factory, JoinedChild.class, Origin.CONSTRAINT, "inheritedUnique");
            assertKey(factory, JoinedChild.class, Origin.CONSTRAINT, "inheritedIndexed");
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_72_reflection_discovers_a_read_only_alias_of_an_explicit_unique_column(TckTarget target)
            throws SQLException {
        try (var database = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(database.database(), OrderLine.class, AliasKeys.class)) {
            var portable = RenderOptions.portable().withMetamodel(factory.getMetamodel())
                    .withEntityJoinRenderer(PROVIDER.entityJoins().orElseThrow());
            assertThatCode(() -> resolve(factory, portable, AliasKeys.class, "codeAlias"))
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void ac_src_72_reflection_distinguishes_quoted_columns_by_case() throws SQLException {
        try (var database = DifferentialDatabases.open(TckTarget.h2());
                var factory = KeyJoinFixture.factory(database.database(), OrderLine.class, QuotedKeys.class)) {
            var portable = RenderOptions.portable().withMetamodel(factory.getMetamodel())
                    .withEntityJoinRenderer(PROVIDER.entityJoins().orElseThrow());
            resolve(factory, portable, QuotedKeys.class, "uniqueTag");
            resolve(factory, portable, QuotedKeys.class, "uniqueRegion");
            refused(factory, portable, QuotedKeys.class, "exactly one declared unique key", "tag");
            refused(factory, portable, QuotedKeys.class, "exactly one declared unique key", "region");
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_72_table_per_class_requires_evidence_of_leaf_status(TckTarget target) throws SQLException {
        try (var database = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(database.database(), OrderLine.class,
                        UnionParent.class, UnionLeaf.class)) {
            var portable = RenderOptions.portable().withEntityJoinRenderer(PROVIDER.entityJoins().orElseThrow());
            refused(factory, portable, UnionParent.class, "metamodel", "code");
            refused(factory, portable, UnionLeaf.class, "metamodel", "code");
            assertThatCode(() -> resolve(factory, portable, UnionParent.class, Uniqueness.ASSERTED, "code"))
                    .doesNotThrowAnyException();
            var effective = portable.withUniqueKeys(entity -> PROVIDER.uniqueKeys(factory, entity));
            assertThatCode(() -> resolve(factory, effective, UnionLeaf.class, "code")).doesNotThrowAnyException();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void ac_src_72_provider_read_only_aliases_keep_all_physical_key_paths(TckTarget target) throws SQLException {
        try (var database = DifferentialDatabases.open(target);
                var factory = KeyJoinFixture.factory(database.database(), OrderLine.class, AliasKeys.class)) {
            var effective = RenderOptions.portable().withEntityJoinRenderer(PROVIDER.entityJoins().orElseThrow())
                    .withUniqueKeys(entity -> PROVIDER.uniqueKeys(factory, entity));
            assertThatCode(() -> resolve(factory, effective, AliasKeys.class, "code")).doesNotThrowAnyException();
            assertKey(factory, AliasKeys.class, Origin.COLUMN, "code");
            assertThatCode(() -> resolve(factory, effective, AliasKeys.class, "codeAlias"))
                    .doesNotThrowAnyException();
            assertThat(keys(factory, AliasKeys.class)).anySatisfy(key ->
                    assertThat(key.forAttributes(Set.of("codeAlias"))).hasValueSatisfying(alias -> {
                        assertThat(alias.origin()).isEqualTo(Origin.COLUMN);
                        assertThat(alias.mutable()).isFalse();
                    }));
            assertKey(factory, AliasKeys.class, Origin.CONSTRAINT, "region", "local");
            assertKey(factory, AliasKeys.class, Origin.CONSTRAINT, "regionAlias", "local");
            refused(factory, effective, AliasKeys.class, "provider unique keys", "region", "regionAlias");
        }
    }

    private static List<UniqueKey> keys(SessionFactory factory, Class<?> entity) {
        return PROVIDER.uniqueKeys(factory, entity).orElseThrow();
    }

    private static void assertKey(SessionFactory factory, Class<?> entity, Origin origin, String... paths) {
        assertThat(keys(factory, entity)).anySatisfy(key ->
                assertThat(key.forAttributes(Set.of(paths))).hasValueSatisfying(match -> {
                    assertThat(match.origin()).isEqualTo(origin);
                    if (origin == Origin.NATURAL_ID) {
                        assertThat(match.mutable()).isEqualTo(entity == DiscoveryKeys.class);
                    }
                }));
    }

    private static <E> void resolve(SessionFactory factory, RenderOptions options, Class<E> target, String... paths) {
        resolve(factory, options, target, Uniqueness.DECLARED, paths);
    }

    private static <E> void resolve(SessionFactory factory, RenderOptions options, Class<E> target,
            Uniqueness uniqueness, String... paths) {
        var anchor = target == Sku.class ? KEY : CODE;
        var pairs = Arrays.stream(paths).map(path -> EntityJoin.onKey(anchor, path)).toList();
        var join = EntityJoin.ofKey("keyJoin", target, JoinKind.LEFT, uniqueness, KeyJoinValidation.CHECK, pairs);
        var id = ColumnField.of(Row.class, join.root(), "id", Long.class);
        ModelQuery.builder(LINES, row -> new Row(row.get(id))).joinEntity(join).select(SelectSet.of(id)).build()
                .buildQuery(factory.getCriteriaBuilder(), Phase.MODEL, options);
    }

    private static void refused(SessionFactory factory, RenderOptions options, Class<?> entity, String reason,
            String... paths) {
        assertThatThrownBy(() -> resolve(factory, options, entity, paths))
                .isInstanceOf(ModelQueryDefinitionException.class).hasMessageContainingAll("MQ1911", reason);
    }
}
