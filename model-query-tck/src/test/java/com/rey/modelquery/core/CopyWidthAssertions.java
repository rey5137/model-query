package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.metamodel.EmbeddableType;
import jakarta.persistence.metamodel.SingularAttribute;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/** Exercise both write paths without executing statements or requiring rows for every fixture. */
public final class CopyWidthAssertions {
    private final Set<String> early;
    private final Set<String> refusedValues;

    public CopyWidthAssertions(Set<String> early, Set<String> refusedValues) {
        this.early = early;
        this.refusedValues = refusedValues;
    }

    public <E, T> void check(EntityManagerFactory sf, Class<E> entity, String path, Class<T> target,
            ForeignKeyLookup lookup, OptionalInt columns) {
        var root = TableField.root(entity);
        var column = ColumnField.of(Long.class, root, path, target);
        var id = ColumnField.of(Long.class, root, "id", Long.class);
        var model = sf.getMetamodel().entity(entity);
        var cb = sf.getCriteriaBuilder();
        var options = RenderOptions.portable();
        String label = entity.getName().replace("com.rey.modelquery.tck.", "") + "." + path;
        var update = ModelUpdate.builder(root).primaryKey(PrimaryKey.of(id))
                .setExpression(column, (current, builder) -> current).all().build();
        var values = InsertColumns.<Long, E>of(root).addKey(id, row -> row).add(column, row -> null);
        var insert = ValuesInsert.builder(values, Long.class, List.of(1L)).onConflict(id)
                .doUpdate(u -> u.setFromRow(column)).anyUniqueKey().build();
        class ObservedLookup implements ForeignKeyLookup {
            private final Set<Class<?>> keyTargets = new HashSet<>(Set.of(target));
            private boolean counted;

            @Override
            public Answer answer(Class<?> type, String name) {
                return lookup.answer(type, name);
            }

            @Override
            public Optional<ForeignKeyMapping> mapping(Class<?> type, String name) {
                if (type == entity && name.equals(path)) {
                    counted = true;
                } else {
                    // The insert value follows associations in each successive target's id.
                    assertThat(counted).as(label).isTrue();
                    assertThat(keyTargets).as(label).contains(type);
                    var segments = name.split("\\.");
                    SingularAttribute<?, ?> part = sf.getMetamodel().entity(type).getSingularAttribute(segments[0]);
                    assertThat(part.isId()).as(label).isTrue();
                    for (int i = 1; i < segments.length; i++) {
                        var embedded = (EmbeddableType<?>) part.getType();
                        part = embedded.getSingularAttribute(segments[i]);
                    }
                    assertThat(part.isAssociation()).as(label).isTrue();
                    keyTargets.add(part.getJavaType());
                }
                return lookup.mapping(type, name);
            }
        }
        var bulkLookup = new ObservedLookup();
        var conflictLookup = new ObservedLookup();
        var bulk = catchThrowable(() -> {
            InsertMetamodel.checkWritePath(model, column);
            InsertMetamodel.checkExpressionColumn(model, column, true);
            update.checkForeignKeys(cb, options, (type, key) -> null, bulkLookup);
        });
        var conflict = catchThrowable(() -> {
            InsertMetamodel.checkWritePath(model, column);
            insert.checkForeignKeys(cb, options, sf.getMetamodel(), conflictLookup);
        });
        // The copy check ran before validation of the insert row. Require the same independent value refusal,
        // and still require a copy that passed to be split or to fit one physical column.
        if (conflict instanceof ModelQueryDefinitionException e && e.code() == MqCode.MQ1801
                && refusedValues.contains(label + " " + e.code())) {
            var value = catchThrowable(() -> InsertMetamodel.pairValue(model, column, lookup, MqCode.MQ1801,
                    () -> false));
            if (value instanceof ModelQueryDefinitionException && e.getMessage().equals(value.getMessage())) {
                conflict = null;
            }
        }
        boolean split = conflict == null && !InsertMetamodel.rowPaths(model, column, false).equals(List.of(path));
        check(label + " bulk", bulk, bulkLookup.counted, columns.orElse(0) == 1, MqCode.MQ1609);
        check(label + " conflict", conflict, conflictLookup.counted, split || columns.orElse(0) == 1,
                MqCode.MQ1804);
    }

    private void check(String label, Throwable failure, boolean counted, boolean allowed, MqCode code) {
        // A previous refusal can also ask for a count to choose its suggested rewrite.
        if (failure instanceof ModelQueryDefinitionException e
                && (!counted || !e.getMessage().contains("one expression can safely copy only one column"))) {
            early.add(label + " " + e.code());
            return;
        }
        if (allowed) {
            assertThat(failure).as(label).isNull();
        } else {
            assertThat(failure).as(label).isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                    e -> assertThat(e.code()).as(label).isEqualTo(code));
        }
    }
}
