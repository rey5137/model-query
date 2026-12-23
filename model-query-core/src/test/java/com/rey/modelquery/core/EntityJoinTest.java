package com.rey.modelquery.core;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.ConvertedColumnTest.Parcel;
import com.rey.modelquery.core.ConvertedColumnTest.Status;
import com.rey.modelquery.core.InsertDefinitionTest.Dated;
import jakarta.persistence.Convert;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.SingularAttribute;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EntityJoinTest {

    static final class Day {}
    static final class Sales {}
    static class Profile {}
    static final class Manager extends Profile {}
    static final class View {}
    static final class Nested {}

    private static final TableField<Day, Day> DAY = TableField.root(Day.class);
    private static final OrderedColumnField<Sales, Day, Long> S_ID =
            ColumnField.of(Sales.class, DAY, "id", Long.class).named("id");
    private static final OrderedColumnField<Sales, Day, Long> S_MANAGER =
            ColumnField.of(Sales.class, DAY, "managerId", Long.class).named("managerId");
    private static final SourceQuery<Sales> SALES = SourceQuery.builder(Sales.class, DAY,
            SelectSet.of(S_ID, S_MANAGER), PrimaryKey.of(S_ID)).build();
    private static final OrderedColumnField<View, Day, Long> V_ID =
            ColumnField.of(View.class, DAY, "id", Long.class);
    private static final SourceJoin<View, Sales> SOURCE = source("sales");
    private static final OrderedColumnField<View, Sales, Long> MANAGER_ID =
            ColumnField.over(View.class, SOURCE.root(), S_MANAGER);
    private static final EntityJoin<View, Profile> MANAGER = entity("manager", MANAGER_ID);
    private static final OrderedColumnField<View, Profile, String> NAME =
            ColumnField.of(View.class, MANAGER.root(), "name", String.class);

    private static SourceJoin<View, Sales> source(String name) {
        return SourceJoin.of(name, Sales.class, JoinKind.LEFT, List.of(SourceJoin.on(V_ID, S_ID)));
    }

    private static EntityJoin<View, Profile> entity(String name, ColumnField<View, ?, Long> anchor) {
        return EntityJoin.of(name, Profile.class, JoinKind.LEFT, List.of(EntityJoin.on(anchor, "id")));
    }

    @Test
    void ac_src_72_key_pairs_and_their_assertion_are_immutable() {
        var pairs = new ArrayList<>(List.of(EntityJoin.onKey(V_ID, "externalId")));
        var join = EntityJoin.ofKey("profile", Profile.class, JoinKind.LEFT, Uniqueness.ASSERTED,
                KeyJoinValidation.CHECK, pairs);
        var filtered = join.when(V_ID, 1L);
        pairs.clear();

        assertThat(filtered.on()).isEmpty();
        assertThat(filtered.onKey()).hasSize(1);
        assertThat(filtered.onKey().get(0).attribute()).isEqualTo("externalId");
        assertThat(filtered.onKey().get(0).anchor()).isSameAs(V_ID);
        assertThat(filtered.keyValidation()).contains(KeyJoinValidation.CHECK);
        assertThat(filtered.toString()).contains("ASSERTED, CHECK");
        assertThatThrownBy(() -> filtered.onKey().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(filtered.uniqueKey()).hasValueSatisfying(key -> {
            assertThat(key.origin()).isEqualTo(UniqueKey.Origin.ASSERTED);
            assertThat(key.attributes()).containsExactly("externalId");
            assertThatThrownBy(() -> key.attributes().clear()).isInstanceOf(UnsupportedOperationException.class);
        });
    }

    @ParameterizedTest
    @EnumSource(KeyJoinValidation.class)
    void ac_src_72_generated_key_evidence_cannot_assert_uniqueness(KeyJoinValidation validation) {
        var pairs = List.of(EntityJoin.onKey(V_ID, "externalId"));
        mq1911(() -> EntityJoin.ofKey("profile", Profile.class, JoinKind.LEFT, pairs,
                UniqueKey.Origin.ASSERTED, true, validation), "must use Uniqueness.ASSERTED to assert a key");
        assertThat(EntityJoin.ofKey("profile", Profile.class, JoinKind.LEFT, Uniqueness.ASSERTED, validation, pairs)
                .uniqueKey()).hasValueSatisfying(key -> assertThat(key.origin()).isEqualTo(UniqueKey.Origin.ASSERTED));
    }

    @Test
    void ac_src_72_provider_keys_override_compiled_checked_evidence() {
        var target = profileKeyTarget();
        var pairs = List.of(EntityJoin.onKey(V_ID, "externalId"));
        var join = EntityJoin.ofKey("profile", Profile.class, JoinKind.LEFT, pairs, UniqueKey.Origin.COLUMN,
                false, KeyJoinValidation.CHECK);
        var differentKey = new UniqueKey(Set.of("otherId"), UniqueKey.Origin.NATURAL_ID, true);
        var options = RenderOptions.portable();
        mq1911(() -> join.checkKey(target, options.withUniqueKeys(entity -> Optional.of(List.of(differentKey)))),
                "provider unique keys [NATURAL_ID [otherId]] do not cover [externalId]"
                        + "; processor found COLUMN [externalId]");
        mq1911(() -> join.checkKey(target, options.withUniqueKeys(entity -> Optional.of(List.of()))),
                "provider unique keys [] do not cover [externalId]; processor found COLUMN [externalId]");
        var matchingKey = new UniqueKey(Set.of("externalId"), UniqueKey.Origin.NATURAL_ID, true);
        assertThat(join.checkKey(target, options.withUniqueKeys(entity -> Optional.of(List.of(matchingKey)))))
                .isSameAs(matchingKey);
    }

    @Test
    void ac_src_72_absent_provider_uses_compiled_evidence_after_re_rooting() {
        var target = profileKeyTarget();
        TableField<Day, Day> scope = TableField.join(DAY, "nested", JoinType.LEFT);
        var anchor = ColumnField.of(View.class, scope, "managerId", Long.class);
        var pairs = List.of(EntityJoin.onKey(anchor, "externalId"));
        var options = RenderOptions.portable();
        var handwritten = EntityJoin.ofKey("profile", Profile.class, JoinKind.LEFT, Uniqueness.DECLARED,
                KeyJoinValidation.CHECK, pairs);
        mq1911(() -> handwritten.checkKey(target, options), "pairs must cover exactly one declared unique key");

        var compiled = EntityJoin.ofKey("profile", Profile.class, JoinKind.LEFT, pairs, UniqueKey.Origin.COLUMN,
                false, KeyJoinValidation.CHECK);
        var evidence = compiled.uniqueKey().orElseThrow();
        assertThat(compiled.checkKey(target, options)).isSameAs(evidence);
        assertThat(compiled.within(scope).checkKey(target, options)).isSameAs(evidence);
    }

    private static EntityType<?> profileKeyTarget() {
        var attribute = (SingularAttribute<?, ?>) Proxy.newProxyInstance(SingularAttribute.class.getClassLoader(),
                new Class<?>[] {SingularAttribute.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getJavaType" -> Long.class;
                    case "getJavaMember" -> null;
                    case "getPersistentAttributeType" -> Attribute.PersistentAttributeType.BASIC;
                    case "isId" -> false;
                    default -> throw new AssertionError(method.getName());
                });
        return (EntityType<?>) Proxy.newProxyInstance(EntityType.class.getClassLoader(),
                new Class<?>[] {EntityType.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getJavaType" -> Profile.class;
                    case "getSingularAttribute" -> attribute;
                    case "getSingularAttributes" -> Set.of(attribute);
                    default -> throw new AssertionError(method.getName());
                });
    }

    @Test
    void ac_src_72_key_aliases_resolve_an_immutable_exact_cover() {
        var choices = new HashSet<>(Set.of("code", "codeAlias"));
        var updatable = new HashSet<>(Set.of("code"));
        var key = UniqueKey.withAliases(List.of(choices, Set.of("region")), UniqueKey.Origin.CONSTRAINT, updatable);
        choices.clear();
        updatable.clear();

        assertThat(key.attributes()).containsExactlyInAnyOrder("code", "region");
        assertThat(key.forAttributes(Set.of("codeAlias", "region"))).hasValueSatisfying(match -> {
            assertThat(match.attributes()).containsExactlyInAnyOrder("codeAlias", "region");
            assertThat(match.hasAliases()).isFalse();
            assertThat(match.mutable()).isFalse();
        });
        assertThat(key.forAttributes(Set.of("code", "region"))).hasValueSatisfying(match -> {
            assertThat(match.hasAliases()).isFalse();
            assertThat(match.mutable()).isTrue();
        });
        assertThat(key.forAttributes(Set.of("code", "codeAlias"))).isEmpty();
        assertThat(key.forAttributes(Set.of("code", "region", "extra"))).isEmpty();
        assertThat(key.forAttributes(Set.of("code", "unknown"))).isEmpty();

        assertThatThrownBy(() -> UniqueKey.withAliases(List.of(Set.of("code"), Set.of("code")),
                UniqueKey.Origin.CONSTRAINT, Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UniqueKey.withAliases(List.of(Set.of("code")),
                UniqueKey.Origin.CONSTRAINT, Set.of("unknown"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UniqueKey.withAliases(List.of(Set.of()),
                UniqueKey.Origin.CONSTRAINT, Set.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ac_src_72_key_validation_is_required_and_inspected_separately_from_evidence() {
        var pairs = List.of(EntityJoin.onKey(V_ID, "externalId"));
        mq1911(() -> EntityJoin.ofKey("profile", Profile.class, JoinKind.LEFT, Uniqueness.DECLARED, null, pairs),
                "requires key validation CHECK or TRUST");
        mq1911(() -> EntityJoin.ofKey("profile", Profile.class, JoinKind.LEFT, Uniqueness.DECLARED,
                KeyJoinValidation.CHECK, List.of()), "needs a name and at least one onKey(...) pair");

        var generated = EntityJoin.ofKey("profile", Profile.class, JoinKind.LEFT, pairs,
                UniqueKey.Origin.NATURAL_ID, true, KeyJoinValidation.TRUST);
        assertThat(generated.toString()).contains("DECLARED, TRUST (unguarded)", "origin NATURAL_ID");
        assertThat(generated.uniqueKey()).hasValueSatisfying(key -> assertThat(key.mutable()).isTrue());

        var handwritten = EntityJoin.ofKey("profile", Profile.class, JoinKind.LEFT, Uniqueness.DECLARED,
                KeyJoinValidation.CHECK, pairs);
        assertThat(handwritten.uniqueKey()).isEmpty();
        assertThat(handwritten.toString()).contains("DECLARED, CHECK", "origin resolved per persistence factory");
        assertThat(MANAGER.keyValidation()).isEmpty();
    }

    private static ModelQuery.Builder<Day, Long, View> base() {
        return ModelQuery.builder(DAY, row -> new View()).primaryKey(PrimaryKey.of(V_ID))
                .select(SelectSet.of(V_ID, NAME)).joinSource(SOURCE, SALES);
    }

    @Test
    void ac_src_56_entity_identity_and_to_one_properties_keep_join_and_model_names() {
        var other = entity("other", MANAGER_ID);
        assertThat(NAME.identityPath()).isEqualTo("entity(manager).name");
        assertThat(ColumnField.of(View.class, other.root(), "name", String.class).identityPath())
                .isEqualTo("entity(other).name");
        var type = TableField.<Profile, Profile>join(MANAGER.root(), "type", JoinType.LEFT);
        var nested = TableField.<Profile, Profile>join(type, "parent", JoinType.LEFT);
        var column = ColumnField.of(View.class, nested, "name", String.class).named("managerType");
        assertThat(column.identityPath()).isEqualTo("entity(manager).type.parent.name");
        assertThat(column.propertyPath()).isEqualTo("managerType");
        assertThat(ColumnField.of(View.class, type.named("kind"), "name", String.class).named("label")
                .propertyPath()).isEqualTo("kind.label");
        var root = TableField.root(Profile.class);
        assertThat(ColumnField.of(View.class, root, "name", String.class).identityPath()).isEqualTo("name");
        assertThat(TableField.<Profile, Profile>join(root, "type", JoinType.LEFT).propertyPath()).isNull();
        assertThat(MANAGER_ID.identityPath()).isEqualTo("source(sales).mq_managerId");
    }

    @Test
    void ac_src_53_entity_definitions_and_query_bindings_are_immutable() {
        var pairs = new ArrayList<>(List.of(EntityJoin.on(MANAGER_ID, "id")));
        var join = EntityJoin.of("manager", Profile.class, JoinKind.INNER, pairs);
        pairs.clear();

        assertThat(join.name()).isEqualTo("manager");
        assertThat(join.entity()).isEqualTo(Profile.class);
        assertThat(join.kind()).isEqualTo(JoinKind.INNER);
        assertThat(join.on()).hasSize(1);
        assertThat(join.on().get(0).anchor()).isSameAs(MANAGER_ID);
        assertThat(join.on().get(0).idAttribute()).isEqualTo("id");
        assertThatThrownBy(() -> join.on().clear()).isInstanceOf(UnsupportedOperationException.class);

        var unbound = base();
        var bound = unbound.joinEntity(MANAGER);
        assertThat(unbound.build().entityJoins()).isEmpty();
        assertThat(bound.build().entityJoins()).containsExactly(MANAGER);
        assertThatThrownBy(() -> bound.build().entityJoins().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(bound.build().entityJoins()).containsExactly(MANAGER);
    }

    @Test
    void ac_src_53_named_entity_tables_are_distinct_from_sources_roots_and_other_names() {
        var again = entity("manager", MANAGER_ID);
        var reviewer = entity("reviewer", MANAGER_ID);
        var root = MANAGER.root();

        assertThat(root).isEqualTo(again.root()).hasSameHashCodeAs(again.root());
        assertThat(root).isNotEqualTo(reviewer.root()).isNotEqualTo(TableField.root(Profile.class))
                .isNotEqualTo(TableField.joinedSource("manager", Profile.class));
        assertThat(root.isJoinedEntity()).isTrue();
        assertThat(root.isJoinedSource()).isFalse();
        assertThat(root.isSource()).isFalse();
        assertThat(root.describe()).isEqualTo("joined entity 'manager' (Profile)");
        assertThat(MANAGER.toString()).contains("manager", "LEFT", "Profile");
        assertThat(TableField.join(root, "department", JoinType.LEFT))
                .isNotEqualTo(TableField.join(reviewer.root(), "department", JoinType.LEFT));
        assertThat(base().joinEntity(MANAGER).joinEntity(reviewer).build().entityJoins())
                .containsExactly(MANAGER, reviewer);
    }

    @Test
    void ac_src_56_duplicate_entity_registration_and_source_names_are_mq1911() {
        mq1911(() -> base().joinEntity(MANAGER).joinEntity(MANAGER).build(), "manager");
        mq1911(() -> base().joinEntity(MANAGER).joinEntity(entity("manager", MANAGER_ID)).build(), "manager");
        mq1911(() -> base().joinEntity(entity("sales", MANAGER_ID)).build(), "sales");
        mq1911(() -> ModelQuery.builder(DAY, row -> new View()).select(SelectSet.of(V_ID))
                .joinEntity(entity("sales", MANAGER_ID)).joinSource(SOURCE, SALES).build(), "sales");
    }

    @Test
    void ac_src_56_unbound_or_non_source_anchors_are_mq1911() {
        mq1911(() -> ModelQuery.builder(DAY, row -> new View()).select(SelectSet.of(V_ID))
                .joinEntity(MANAGER).build(), "not bound");
        mq1911(() -> base().joinEntity(EntityJoin.of("manager", Profile.class, JoinKind.LEFT,
                List.of(EntityJoin.on(MANAGER_ID, "id"), EntityJoin.on(V_ID, "tenant")))).build(), "mix");
        var missing = ColumnField.over(View.class, source("missing").root(), S_MANAGER);
        mq1911(() -> base().joinEntity(entity("manager", missing)).build(), "not bound");
        var otherEntity = ColumnField.of(View.class, MANAGER.root(), "id", Long.class);
        mq1911(() -> base().joinEntity(entity("other", otherEntity)).build(), "reads the entity join");
    }

    @Test
    void ac_src_56_pairs_from_two_bound_sources_are_mq1911() {
        var other = source("other");
        var otherId = ColumnField.over(View.class, other.root(), S_MANAGER);
        var join = EntityJoin.of("manager", Profile.class, JoinKind.LEFT,
                List.of(EntityJoin.on(MANAGER_ID, "tenant"), EntityJoin.on(otherId, "id")));

        mq1911(() -> base().joinSource(other, SALES).joinEntity(join).build(), "two joined sources");
    }

    @Test
    void ac_src_56_a_converted_anchor_is_mq1911_at_build() {
        ColumnConverter<Long, String> converter = new ColumnConverter<>() {
            @Override
            public Long toModel(String attribute) {
                return Long.valueOf(attribute);
            }

            @Override
            public String toAttribute(Long model) {
                return model.toString();
            }
        };
        var field = ColumnField.of(Sales.class, DAY, "managerCode", Long.class, String.class, converter)
                .named("managerCode");
        var converted = ColumnField.over(View.class, SOURCE.root(), field);

        mq1911(() -> base().joinEntity(entity("manager", converted)).build(), "converted");
        var keyJoin = EntityJoin.ofKey("manager", Profile.class, JoinKind.LEFT, Uniqueness.ASSERTED,
                KeyJoinValidation.CHECK, List.of(EntityJoin.onKey(converted, "code")));
        mq1911(() -> base().joinEntity(keyJoin).build(), "converted");
    }

    @Test
    void ac_src_56_blank_names_and_empty_pairs_are_mq1911() {
        mq1911(() -> entity(" ", MANAGER_ID), "name");
        mq1911(() -> EntityJoin.of("manager", Profile.class, JoinKind.LEFT, List.of()), "pair");
    }

    @Test
    void ac_src_53_every_builder_copy_carries_the_entity_binding() {
        var bound = base().joinEntity(MANAGER);
        List<UnaryOperator<ModelQuery.Builder<Day, Long, View>>> copies = List.of(
                b -> b.select(SelectSet.of(V_ID, NAME)),
                b -> b.fetch(FetchPlan.of(SelectSet.of(V_ID, NAME))),
                b -> b.forChildren(FetchPlan.of(SelectSet.of(V_ID, NAME)), List.of(), List.of()),
                b -> b.primaryKey(PrimaryKey.of(V_ID)),
                b -> b.orderBy(V_ID.asc()),
                b -> b.keyset(),
                b -> b.primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(1_000L)),
                b -> b.lock(RowLock.shared()),
                b -> b.where(f -> f.eq(V_ID, 1L)),
                b -> b.afterMap((view, row) -> { }),
                b -> b.finisher(view -> view),
                b -> b.customize((spec, joins, query, cb, phase) -> { }),
                b -> b.groupBy(V_ID),
                b -> b.groupBy(SelectSet.of(V_ID)),
                b -> b.having(h -> h),
                b -> b.joinSource(source("other"), SALES));

        for (var copy : copies) {
            mq1911(() -> copy.apply(bound).joinEntity(MANAGER).build(), "bound twice");
        }
    }

    @Test
    void ac_src_56_a_joined_entity_cannot_be_the_query_root() {
        var id = ColumnField.of(View.class, MANAGER.root(), "id", Long.class);
        assertThatThrownBy(() -> ModelQuery.builder(MANAGER.root(), row -> new View()))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .extracting(e -> ((ModelQueryDefinitionException) e).code()).isEqualTo(MqCode.MQ1203);
        assertThatThrownBy(() -> SourceQuery.builder(View.class, MANAGER.root(), SelectSet.of(id), PrimaryKey.of(id)))
                .isInstanceOf(ModelQueryDefinitionException.class)
                .extracting(e -> ((ModelQueryDefinitionException) e).code()).isEqualTo(MqCode.MQ1203);
    }

    @Test
    void ac_src_58_renderer_options_preserve_and_overlay_the_entity_hook() {
        EntityJoinRenderer renderer = new EntityJoinRenderer() {
            @Override
            public <E> From<?, E> join(From<?, ?> anchor, Class<E> entity, JoinKind kind,
                    Function<From<?, E>, Predicate> on) {
                throw new AssertionError("Definition tests do not build statements");
            }
        };
        var portable = RenderOptions.portable();
        var options = portable.withEntityJoinRenderer(renderer);

        assertThat(portable.entityJoinRenderer()).isEmpty();
        assertThat(options.withInlinesValues(true).withConstantRenderer((entity, attribute, value) -> Optional.empty())
                .entityJoinRenderer()).containsSame(renderer);
        assertThat(options.withSourceRenderer(new SourceRenderer() {}).entityJoinRenderer()).containsSame(renderer);
        assertThat(portable.withRenderersOf(options).entityJoinRenderer()).containsSame(renderer);
        assertThat(options.withRenderersOf(portable).entityJoinRenderer()).containsSame(renderer);
    }

    @Test
    void ac_src_58_missing_entity_metadata_is_mq4014() {
        assertThatThrownBy(() -> MANAGER.checkIds(null))
                .isInstanceOfSatisfying(ModelQueryConfigurationException.class,
                        e -> assertThat(e.code()).isEqualTo(MqCode.MQ4014));
    }

    @Test
    void ac_pag_33_filter_only_entries_of_an_entity_join_and_a_root_path_of_the_same_name_do_not_clash() {
        var rootName = ColumnField.of(View.class, DAY, "name", String.class);
        TableField<Day, Profile> association = TableField.join(DAY, "manager", JoinType.LEFT);
        var associationName = ColumnField.of(View.class, association, "name", String.class);
        assertThat(rootName.identityPath()).isEqualTo("name");
        assertThat(associationName.identityPath()).isEqualTo("manager.name");
        assertThat(NAME.identityPath()).isEqualTo("entity(manager).name");
        assertThatCode(() -> FieldIndex.builder(View.class).filterOnly(rootName, associationName, NAME).build())
                .doesNotThrowAnyException();
    }

    @Test
    void ac_col_65_a_named_joined_root_starts_its_columns_property_paths() {
        TableField<Profile, Profile> boss = MANAGER.root().named("boss");
        var bossName = ColumnField.of(View.class, boss, "name", String.class).named("name");
        assertThat(boss.propertyPath()).isEqualTo("boss");
        assertThat(bossName.propertyPath()).isEqualTo("boss.name");
        assertThat(bossName.identityPath()).isEqualTo("entity(manager).name");
        assertThat(boss).isEqualTo(MANAGER.root());
        // Unnamed, the joined root keeps an empty path (R-SRC-23).
        assertThat(MANAGER.root().propertyPath()).isEmpty();
        assertThat(ColumnField.of(View.class, MANAGER.root(), "name", String.class).named("name").propertyPath())
                .isEqualTo("name");
        // An unnamed association node below it adds no segment; a named one does.
        var type = TableField.<Profile, Profile>join(boss, "type", JoinType.LEFT);
        assertThat(ColumnField.of(View.class, type, "name", String.class).named("typeName").propertyPath())
                .isEqualTo("boss.typeName");
        var parent = TableField.<Profile, Profile>join(type, "parent", JoinType.LEFT);
        assertThat(ColumnField.of(View.class, parent, "name", String.class).named("parentName").propertyPath())
                .isEqualTo("boss.parentName");
        assertThat(ColumnField.of(View.class, type.named("kind"), "name", String.class).named("label")
                .propertyPath()).isEqualTo("boss.kind.label");
        // A joined source's root too; the query's own root never.
        assertThat(ColumnField.over(View.class, SOURCE.root().named("sales"), S_MANAGER).named("managerId")
                .propertyPath())
                .isEqualTo("sales.managerId");
        assertThat(ColumnField.of(View.class, DAY.named("day"), "id", Long.class).named("id").propertyPath())
                .isEqualTo("id");
        // The joined root itself takes no treat (AC-COL-77); a treated node below it adds no segment either.
        assertThat(ColumnField.of(View.class, type.treat(Manager.class), "name", String.class).named("name")
                .propertyPath()).isEqualTo("boss.name");
    }

    @Test
    void ac_col_65_a_sort_names_a_named_joined_root_column_by_its_path_and_a_bare_name_the_root_column() {
        var rootName = ColumnField.of(View.class, DAY, "name", String.class).named("name");
        var bossName = ColumnField.of(View.class, MANAGER.root().named("boss"), "name", String.class).named("name");
        var query = ModelQuery.builder(DAY, row -> new View()).primaryKey(PrimaryKey.of(V_ID))
                .select(SelectSet.of(V_ID, rootName, bossName)).joinSource(SOURCE, SALES).joinEntity(MANAGER)
                .build();

        assertThat(query.orderedBy(SortSpec.of(SortSpec.Key.desc("boss.name"))).orderBy())
                .containsExactly(bossName.desc());
        assertThat(query.orderedBy(SortSpec.of(SortSpec.Key.asc("name"))).orderBy())
                .containsExactly(rootName.asc());
        // A column without a property matches by its attribute path after the joined root's property.
        var bossId = ColumnField.of(View.class, MANAGER.root().named("boss"), "id", Long.class);
        var withId = ModelQuery.builder(DAY, row -> new View()).primaryKey(PrimaryKey.of(V_ID))
                .select(SelectSet.of(V_ID, bossId)).joinSource(SOURCE, SALES).joinEntity(MANAGER).build();
        assertThat(withId.orderedBy(SortSpec.of(SortSpec.Key.asc("boss.id"))).orderBy())
                .containsExactly(bossId.asc());
        assertThat(withId.orderedBy(SortSpec.of(SortSpec.Key.asc("id"))).orderBy()).containsExactly(V_ID.asc());
        var index = FieldIndex.builder(View.class).select(rootName, bossName).build();
        assertThat(index.filter("boss.name")).containsSame(bossName);
        assertThat(index.filter("name")).containsSame(rootName);
    }

    @Test
    void ac_col_65_a_named_joined_root_keys_a_join_set_and_an_unnamed_node_below_it_does_not() {
        TableField<Profile, Profile> boss = MANAGER.root().named("boss");
        var set = SelectSet.of(NAME);
        assertThat(FieldIndex.builder(View.class).joinSet(boss, set).build().set("boss")).containsSame(set);

        var type = TableField.<Profile, Profile>join(boss, "type", JoinType.LEFT);
        assertThatThrownBy(() -> FieldIndex.builder(View.class).joinSet(type, set))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("a join set needs a join with a property");
        assertThatThrownBy(() -> FieldIndex.builder(View.class).joinSet(MANAGER.root(), set))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(FieldIndex.builder(View.class).joinSet(type.named("kind"), set).build().set("boss.kind"))
                .containsSame(set);
    }

    private static EntityJoin<View, Profile> rootJoin(String name, JoinKind kind, ColumnField<View, ?, Long> anchor) {
        return EntityJoin.of(name, Profile.class, kind, List.of(EntityJoin.on(anchor, "id")));
    }

    private static ModelQuery.Builder<Day, Long, View> chain(EntityJoin<View, ?>... joins) {
        var query = ModelQuery.builder(DAY, row -> new View()).primaryKey(PrimaryKey.of(V_ID))
                .select(SelectSet.of(V_ID));
        for (EntityJoin<View, ?> join : joins) {
            query = query.joinEntity(join);
        }
        return query;
    }

    @Test
    void ac_src_63_a_column_anchored_join_reads_an_earlier_one_and_its_to_one_paths() {
        var first = rootJoin("first", JoinKind.LEFT, V_ID);
        var second = rootJoin("second", JoinKind.LEFT,
                ColumnField.of(View.class, first.root(), "managerId", Long.class));
        var below = TableField.<Profile, Profile>join(first.root(), "boss", JoinType.LEFT);
        var third = rootJoin("third", JoinKind.LEFT, ColumnField.of(View.class, second.root(), "managerId", Long.class))
                .when(ColumnField.of(View.class, first.root(), "kind", String.class), "staff");
        var throughPath = rootJoin("throughPath", JoinKind.LEFT,
                ColumnField.of(View.class, below, "managerId", Long.class));

        assertThat(chain(first, second, third, throughPath).build().entityJoins())
                .containsExactly(first, second, third, throughPath);
        var inner = rootJoin("first", JoinKind.INNER, V_ID);
        var innerOnInner = rootJoin("second", JoinKind.INNER,
                ColumnField.of(View.class, inner.root(), "managerId", Long.class));
        var leftOnInner = rootJoin("third", JoinKind.LEFT,
                ColumnField.of(View.class, innerOnInner.root(), "managerId", Long.class));
        assertThatCode(() -> chain(inner, innerOnInner, leftOnInner).build()).doesNotThrowAnyException();
    }

    @Test
    void ac_src_64_a_chain_out_of_creation_order_or_inner_on_left_is_mq1911_at_build() {
        var first = rootJoin("first", JoinKind.LEFT, V_ID);
        var second = rootJoin("second", JoinKind.LEFT,
                ColumnField.of(View.class, first.root(), "managerId", Long.class));
        mq1911(() -> chain(second, first).build(), "anchor managerId: reads the entity join 'first', bound after it; "
                + "bind 'first' first");
        mq1911(() -> chain(second).build(), "reads the entity join 'first', which this query does not bind");
        // An equal-keyed join of the same name: a join cannot be built over its own root otherwise.
        var self = rootJoin("self", JoinKind.LEFT, ColumnField.of(View.class,
                rootJoin("self", JoinKind.LEFT, V_ID).root(), "managerId", Long.class));
        mq1911(() -> chain(self).build(), "reads the entity join 'self', its own root");

        var innerOnLeft = rootJoin("second", JoinKind.INNER,
                ColumnField.of(View.class, first.root(), "managerId", Long.class));
        mq1911(() -> chain(first, innerOnLeft).build(), "which is LEFT: this INNER join would drop every row "
                + "'first' misses; declare 'second' LEFT, or 'first' INNER");
        var below = TableField.<Profile, Profile>join(first.root(), "boss", JoinType.INNER);
        var innerBelowLeft = rootJoin("second", JoinKind.INNER, ColumnField.of(View.class, below, "id", Long.class));
        mq1911(() -> chain(first, innerBelowLeft).build(), "which is LEFT");

        var laterWhen = rootJoin("third", JoinKind.LEFT, V_ID)
                .when(ColumnField.of(View.class, second.root(), "kind", String.class), "staff");
        mq1911(() -> chain(first, laterWhen, second).build(), "when(kind, ...): reads the entity join 'second', "
                + "bound after it");
    }

    @Test
    void ac_src_64_source_anchored_chains_and_treated_anchors_stay_mq1911() {
        var onSourceJoin = rootJoin("onSource", JoinKind.LEFT,
                ColumnField.of(View.class, MANAGER.root(), "managerId", Long.class));
        mq1911(() -> base().joinEntity(MANAGER).joinEntity(onSourceJoin).build(),
                "reads the entity join 'manager', which is anchored on a joined source");
        var first = rootJoin("first", JoinKind.LEFT, V_ID);
        mq1911(() -> MANAGER.when(ColumnField.of(View.class, first.root(), "kind", String.class), "staff"),
                "a source-anchored join's term reads the root or a to-one path from it, not another join");
        // The join's root takes no treat (AC-COL-77); a treated to-one below it is still no anchor.
        assertThatThrownBy(() -> first.root().treat(Manager.class)).isInstanceOfSatisfying(
                ModelQueryDefinitionException.class, e -> assertThat(e.code()).isEqualTo(MqCode.MQ1106));
        var treated = TableField.<Profile, Profile>join(first.root(), "boss", JoinType.LEFT).treat(Manager.class);
        var onTreated = rootJoin("second", JoinKind.LEFT, ColumnField.of(View.class, treated, "managerId", Long.class));
        mq1911(() -> chain(first, onTreated).build(), "reads the treated");
    }

    @Test
    void ac_src_65_a_join_key_describes_the_join_not_the_record() {
        var first = rootJoin("first", JoinKind.LEFT, V_ID);
        var boss = TableField.<Profile, Profile>join(first.root(), "boss", JoinType.LEFT);
        assertThat(first.root().key().describe()).isEqualTo("joined entity 'first'");
        assertThat(SOURCE.root().key().describe()).isEqualTo("joined source 'sales'");
        assertThat(DAY.key().describe()).isEqualTo("root Day");
        assertThat(boss.key().describe()).isEqualTo("join 'boss' (LEFT)");
        assertThat(boss.treat(Manager.class).key().describe()).isEqualTo("join 'boss' (LEFT).treat(Manager)");
    }

    @Test
    void ac_src_83_the_fetch_check_passes_columns_read_through_a_bound_entity_join() {
        var toOne = ColumnField.of(View.class, TableField.join(MANAGER.root(), "manager", JoinType.LEFT), "id",
                Long.class);
        var plan = FetchPlan.of(SelectSet.of(V_ID));
        var nested = FetchPlan.of(SelectSet.<Nested>of()).enrich(Enricher.of(UnaryOperator.identity(),
                ColumnField.of(Nested.class, TableField.root(Profile.class), "name", String.class)));
        for (var needing : List.of(plan.enrich(Enricher.of(UnaryOperator.identity(), NAME)),
                plan.enrich(Enricher.of(UnaryOperator.identity(), toOne)),
                plan.child(children(NAME, String.class), plan), plan.child(children(toOne, Long.class), plan),
                plan.join(FetchPlanTest.<View, Nested>joinField("manager", View.class, MANAGER.root()), nested))) {
            var query = managed().fetch(needing).build();

            assertThatCode(() -> query.checkFetch(SourceJoinTest.criteria())).doesNotThrowAnyException();
        }
    }

    @Test
    void ac_src_83_the_fetch_check_refuses_a_column_of_an_unbound_entity_join() {
        var name = ColumnField.of(View.class, entity("other", MANAGER_ID).root(), "name", String.class);
        var plan = FetchPlan.of(SelectSet.of(V_ID));
        for (var needing : List.of(plan.enrich(Enricher.of(UnaryOperator.identity(), name)),
                plan.child(children(name, String.class), plan))) {
            var query = managed().fetch(needing).build();

            assertThatThrownBy(() -> query.checkFetch(SourceJoinTest.criteria()))
                    .hasMessageContaining("joined as 'other'")
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1003));
        }
    }

    private static <V> ChildField<View, View> children(ColumnField<View, ?, V> key, Class<V> type) {
        return new ChildField<>() {
            @Override
            public String name() {
                return "children";
            }

            @Override
            public ColumnField<View, ?, ?> key() {
                return key;
            }

            @Override
            public Optional<ColumnField<View, ?, ?>> foreignKey() {
                return Optional.of(ColumnField.of(View.class, DAY, "parentKey", type));
            }

            @Override
            public Optional<TableField<?, ?>> through() {
                return Optional.empty();
            }

            @Override
            public boolean isToMany() {
                return true;
            }

            @Override
            public ModelQuery.Builder<?, ?, View> query() {
                return ModelQuery.builder(DAY, row -> new View()).primaryKey(PrimaryKey.of(V_ID));
            }

            @Override
            public View with(View parent, List<View> rows) {
                return parent;
            }
        };
    }

    private static ModelQuery.Builder<Day, Long, View> managed() {
        return ModelQuery.builder(DAY, row -> new View()).primaryKey(PrimaryKey.of(V_ID))
                .joinSource(SOURCE, SALES).joinEntity(MANAGER);
    }

    /** Columns paired by an id component, which the embedded id's own mapping settles. */
    static final class Pallet {
        @EmbeddedId
        PalletKey key;
    }

    @Embeddable
    static final class PalletKey {
        @Enumerated(EnumType.STRING)
        Status status;
        @Convert(converter = ConvertedColumnTest.Lower.class)
        String code;
    }

    private static final TableField<Parcel, Parcel> PARCEL = TableField.root(Parcel.class);

    private static ModelQuery.Builder<Parcel, Object, View> parcels() {
        return ModelQuery.builder(PARCEL, row -> new View())
                .select(SelectSet.of(ColumnField.of(View.class, PARCEL, "plain", String.class)));
    }

    /** The id join and the key join of {@code entity} whose one pair is {@code anchor} and {@code attribute}. */
    private static <E> List<EntityJoin<View, E>> joins(Class<E> entity, ColumnField<View, ?, ?> anchor,
            String attribute) {
        return List.of(EntityJoin.of("other", entity, JoinKind.LEFT, List.of(EntityJoin.on(anchor, attribute))),
                EntityJoin.ofKey("other", entity, JoinKind.LEFT, Uniqueness.ASSERTED, KeyJoinValidation.CHECK,
                        List.of(EntityJoin.onKey(anchor, attribute))));
    }

    private static <E> void unlike(TableField<E, E> root, String anchor, Class<?> type, Class<?> entity,
            String attribute, String anchorForm, String attributeForm) {
        for (var join : joins(entity, ColumnField.of(View.class, root, anchor, type), attribute)) {
            mq1911(() -> ModelQuery.builder(root, row -> new View())
                    .select(SelectSet.of(ColumnField.of(View.class, root, anchor, type))).joinEntity(join).build(),
                    "entity join 'other' of " + entity.getSimpleName() + ": anchor View." + anchor + " (" + anchorForm
                            + ") and " + entity.getSimpleName() + "." + attribute + " (" + attributeForm
                            + ") do not store their values alike; join columns stored alike, or write the join in a "
                            + "customizer");
        }
    }

    private static <E> void alike(TableField<E, E> root, String anchor, Class<?> type, Class<?> entity,
            String attribute) {
        for (var join : joins(entity, ColumnField.of(View.class, root, anchor, type), attribute)) {
            assertThatCode(() -> ModelQuery.builder(root, row -> new View())
                    .select(SelectSet.of(ColumnField.of(View.class, root, anchor, type))).joinEntity(join).build())
                    .as("%s to %s", anchor, attribute).doesNotThrowAnyException();
        }
    }

    @Test
    void ac_src_84_an_anchor_stored_unlike_its_attribute_is_mq1911_at_build() {
        unlike(PARCEL, "ordinal", Status.class, Parcel.class, "name", "Status stored as its ORDINAL",
                "stored as its STRING");
        unlike(PARCEL, "name", Status.class, Parcel.class, "unannotated", "Status stored as its STRING",
                "stored as its ORDINAL");
        String lower = "stored through @Convert " + ConvertedColumnTest.Lower.class.getName();
        String upper = "stored through @Convert " + ConvertedColumnTest.Upper.class.getName();
        unlike(PARCEL, "lower", String.class, Parcel.class, "upper", "String " + lower, upper);
        unlike(PARCEL, "plain", String.class, Parcel.class, "lower", "plain String", lower);
        unlike(PARCEL, "lower", String.class, Parcel.class, "work.city", "String " + lower, "plain");
        alike(PARCEL, "ordinal", Status.class, Parcel.class, "unannotated");
        alike(PARCEL, "name", Status.class, Parcel.class, "home.kind");
        alike(PARCEL, "lower", String.class, Parcel.class, "lowerToo");
        alike(PARCEL, "lower", String.class, Parcel.class, "home.city");
        alike(PARCEL, "plain", String.class, Parcel.class, "disabled");
    }

    @Test
    void ac_src_84_an_anchor_on_an_embedded_id_component_reads_the_components_mapping() {
        String lower = "stored through @Convert " + ConvertedColumnTest.Lower.class.getName();
        unlike(PARCEL, "ordinal", Status.class, Pallet.class, "key.status", "Status stored as its ORDINAL",
                "stored as its STRING");
        unlike(PARCEL, "plain", String.class, Pallet.class, "key.code", "plain String", lower);
        alike(PARCEL, "name", Status.class, Pallet.class, "key.status");
        alike(PARCEL, "lower", String.class, Pallet.class, "key.code");
    }

    @Test
    void ac_src_84_an_anchor_of_another_temporal_type_is_mq1911_at_build() {
        var dated = TableField.root(Dated.class);
        unlike(dated, "day", Date.class, Dated.class, "instant", "Date stored as a DATE", "stored as a TIMESTAMP");
        unlike(dated, "unannotated", Date.class, Dated.class, "day", "Date stored as a TIMESTAMP",
                "stored as a DATE");
        alike(dated, "instant", Date.class, Dated.class, "unannotated");
        alike(dated, "day", Date.class, Dated.class, "sqlDay");
    }

    @Test
    void ac_src_84_a_pair_whose_mapping_the_library_cannot_see_builds() {
        for (String unseen : List.of("missing", "erased", "unnamed", "everywhere")) {
            alike(PARCEL, "plain", String.class, Parcel.class, unseen);
            alike(PARCEL, unseen, String.class, Parcel.class, "plain");
        }
        alike(PARCEL, "lower", String.class, Parcel.class, "erased");
    }

    @Test
    void ac_src_84_a_source_or_chained_anchor_carries_its_attributes_mapping() {
        var id = ColumnField.of(View.class, PARCEL, "plain", String.class);
        var key = ColumnField.of(Nested.class, PARCEL, "plain", String.class).named("plain");
        var selected = ColumnField.of(Nested.class, PARCEL, "ordinal", Status.class).named("ordinal");
        var source = SourceQuery.builder(Nested.class, PARCEL, SelectSet.of(key, selected), PrimaryKey.of(key)).build();
        var join = SourceJoin.of("source", Nested.class, JoinKind.LEFT, List.of(SourceJoin.on(id, key)));
        var onSource = ColumnField.over(View.class, join.root(), selected);
        mq1911(() -> parcels().joinSource(join, source).joinEntity(joins(Parcel.class, onSource, "name").get(0))
                .build(), "(Status stored as its ORDINAL) and Parcel.name (stored as its STRING)");
        assertThatCode(() -> parcels().joinSource(join, source)
                .joinEntity(joins(Parcel.class, onSource, "unannotated").get(0)).build()).doesNotThrowAnyException();

        var first = EntityJoin.of("first", Parcel.class, JoinKind.LEFT, List.of(EntityJoin.on(id, "plain")));
        var chained = ColumnField.of(View.class, first.root(), "ordinal", Status.class);
        mq1911(() -> parcels().joinEntity(first).joinEntity(joins(Parcel.class, chained, "name").get(0)).build(),
                "(Status stored as its ORDINAL) and Parcel.name (stored as its STRING)");
        assertThatCode(() -> parcels().joinEntity(first)
                .joinEntity(joins(Parcel.class, chained, "unannotated").get(0)).build()).doesNotThrowAnyException();
    }

    private static void mq1911(Runnable action, String detail) {
        assertThatThrownBy(action::run).isInstanceOf(ModelQueryDefinitionException.class)
                .hasMessageContaining(detail)
                .extracting(e -> ((ModelQueryDefinitionException) e).code()).isEqualTo(MqCode.MQ1911);
    }
}
