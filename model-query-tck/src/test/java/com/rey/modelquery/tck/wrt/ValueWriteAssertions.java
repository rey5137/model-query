package com.rey.modelquery.tck.wrt;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.InsertColumns;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.metamodel.SingularAttribute;
import java.lang.reflect.AnnotatedElement;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;
import org.hibernate.SessionFactory;
import org.hibernate.boot.Metadata;
import org.hibernate.mapping.UnionSubclass;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Stop at the statement inspector. The fixture sweep has mappings but no schema or data. */
final class ValueWriteAssertions {
    private static final class Rendered extends RuntimeException {
        private Rendered(String sql) {
            super(sql);
        }
    }

    private final SessionFactory factory;
    private final Metadata tables;
    int rendered;
    final TreeSet<String> refused = new TreeSet<>();

    ValueWriteAssertions(SessionFactory factory, Metadata tables) {
        this.tables = tables;
        this.factory = factory;
    }

    <E> void check(Class<E> entity, String path, Class<?> target, List<String> key) {
        var root = TableField.root(entity);
        var model = factory.getMetamodel().entity(entity);
        var ids = model.getSingularAttributes().stream().filter(SingularAttribute::isId).toList();
        String label = entity.getName().replace("com.rey.modelquery.tck.", "") + "." + path;
        var column = ColumnField.of(Long.class, root, path, target);
        var mapping = tables.getEntityBinding(entity.getName());
        // An insert cannot name a concrete table or discriminator for these polymorphic mappings.
        // There is no schema here for a sequence draw before the insert.
        if (ids.stream().map(id -> ((AnnotatedElement) id.getJavaMember()).getAnnotation(GeneratedValue.class))
                .anyMatch(g -> g != null && g.strategy() == GenerationType.SEQUENCE)
                || mapping instanceof UnionSubclass
                || mapping.getSubclasses().stream().anyMatch(UnionSubclass.class::isInstance)
                || "not null".equals(mapping.getDiscriminatorValue())
                || ids.stream().anyMatch(id -> path.equals(id.getName()) || path.startsWith(id.getName() + "."))
                || mapping.getIdentifier().getColumns().stream().anyMatch(c -> key.contains(c.getName()))) {
            var first = ColumnField.of(Long.class, root, ids.get(0).getName(), ids.get(0).getJavaType());
            assertThat(ids).as(label).hasSizeBetween(1, 2);
            PrimaryKey<Long, ?> pk = ids.size() == 1 ? PrimaryKey.of(first) : PrimaryKey.composite(first,
                    ColumnField.of(Long.class, root, ids.get(1).getName(), ids.get(1).getJavaType()));
            inspect(entity, label + " bulk", key, executor -> executor.update(ModelUpdate.builder(root)
                    .primaryKey(pk).setNull(column).all().build()), true);
            return;
        }
        var columns = InsertColumns.<Long, E>of(root);
        for (var id : ids) {
            if (!((AnnotatedElement) id.getJavaMember()).isAnnotationPresent(GeneratedValue.class)) {
                columns = columns.add(ColumnField.of(Long.class, root, id.getName(), id.getJavaType()), r -> null);
            }
        }
        var values = columns.add(column, row -> null);
        inspect(entity, label, key, executor -> executor.insert(
                ValuesInsert.builder(values, Object.class, List.of(1L)).build()), false);
    }

    private <E> void inspect(Class<E> entity, String label, List<String> key,
            Consumer<ModelQueryExecutor<E>> work, boolean bulk) {
        try (var session = factory.withOptions().statementInspector((StatementInspector) sql -> {
            throw new Rendered(sql);
        }).openSession()) {
            var transaction = session.beginTransaction();
            try {
                var executor = ModelQueryExecutor.create(session, entity, ModelQueryConfig.defaults());
                work.accept(executor);
                throw new AssertionError(label + " ran without SQL");
            } catch (ModelQueryDefinitionException e) {
                refused.add(label + " " + e.code());
            } catch (Rendered statement) {
                rendered++;
                String sql = statement.getMessage();
                assertThat(key).as(label).isNotEmpty();
                if (bulk) {
                    assertThat(sql).as(label).startsWith("update ");
                    String assignments = sql.split(" set ")[1].split(" where ")[0];
                    assertThat(Arrays.stream(assignments.split(",")).map(a -> a.split("=")[0].trim()))
                            .as(label).containsExactlyInAnyOrderElementsOf(key);
                    return;
                }
                assertThat(sql).as(label).startsWith("insert into ");
                var columns = sql.substring(sql.indexOf('(') + 1, sql.indexOf(')')).split(",");
                var mapping = tables.getEntityBinding(entity.getName());
                var other = new TreeSet<String>();
                mapping.getIdentifier().getColumns().forEach(c -> other.add(c.getName()));
                if (mapping.getVersion() != null) {
                    mapping.getVersion().getColumns().forEach(c -> other.add(c.getName()));
                }
                if (mapping.getDiscriminator() != null && !mapping.getDiscriminator().hasFormula()) {
                    mapping.getDiscriminator().getColumns().forEach(c -> other.add(c.getName()));
                }
                other.removeAll(key);
                assertThat(Arrays.stream(columns).map(String::trim).map(c -> c.replaceAll("^\"|\"$", ""))
                        .filter(c -> !other.contains(c))).as(label)
                        .containsExactlyInAnyOrderElementsOf(key);
            } catch (RuntimeException e) {
                throw new AssertionError(label, e);
            } finally {
                transaction.rollback();
            }
        }
    }
}
