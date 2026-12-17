package com.rey.modelquery.tck.differential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.Aggregate;
import com.rey.modelquery.annotations.AggregateFunction;
import com.rey.modelquery.annotations.Depth;
import com.rey.modelquery.annotations.GroupBy;
import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.PrimaryKey;
import com.rey.modelquery.annotations.SourceModel;
import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SourceJoin;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.differential.GeneratedEntities.Promotion;
import com.rey.modelquery.tck.vnd.VendorSources;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.hibernate.Session;

public final class SourceChainCatalogue {
    @SourceModel(root = Promotion.class)
    public record PromoBase(@PrimaryKey Long id, Long storeId) {}

    @SourceModel(root = Promotion.class)
    public record PromoGroup(@PrimaryKey @GroupBy Long id,
            @Aggregate(fn = AggregateFunction.MAX, attribute = "storeId") Long storeId) {}

    @SourceModel(root = Promotion.class)
    public record PromoWalk(@PrimaryKey Long id, Long storeId, @Depth Integer level) {}

    @SourceModel(root = PromoBase.class)
    public record PromoBaseSecond(@PrimaryKey Long id, Long storeId) {}

    @SourceModel(root = PromoBaseSecond.class)
    public record PromoBaseThird(@PrimaryKey Long id, Long storeId) {}

    @SourceModel(root = PromoGroup.class)
    public record PromoGroupSecond(@PrimaryKey Long id, Long storeId) {}

    @SourceModel(root = PromoGroupSecond.class)
    public record PromoGroupThird(@PrimaryKey Long id, Long storeId) {}

    @SourceModel(root = PromoWalk.class)
    public record PromoWalkSecond(@PrimaryKey Long id, Long storeId) {}

    @SourceModel(root = PromoWalkSecond.class)
    public record PromoWalkThird(@PrimaryKey Long id, Long storeId) {}

    enum Shape { PLAIN, GROUPED, UNION, EXCEPT, INTERSECT, RECURSIVE, TREE, JOIN }

    record Definition(Shape shape, int depth, long bound, boolean descending, int size) {
        static Definition draw(Shape shape, long seed) {
            var random = new Random(seed * 31 + shape.ordinal());
            return new Definition(shape, random.nextInt(1, 4), random.nextLong(12, 21),
                    random.nextBoolean(), random.nextInt(2, 5));
        }

        List<Long> bindings() {
            return switch (shape) {
                case RECURSIVE, TREE -> List.of(bound % 2 + 2);
                case UNION, EXCEPT, INTERSECT -> List.of(bound, bound / 2);
                default -> List.of(bound);
            };
        }

        boolean supported(GeneratedFixture fixture) throws SQLException {
            if (shape == Shape.TREE && VendorSources.refusesCheckedTreeRead(fixture.database())) return false;
            return depth == 1 || (shape != Shape.TREE && shape != Shape.RECURSIVE)
                    || !VendorSources.refusesRecursiveDerivedRead(fixture.database());
        }
    }

    record Row(Long id, Long storeId) {}

    private final Session session;
    private final Definition definition;

    private final List<String> sql;
    private final boolean repeatRowFault;

    SourceChainCatalogue(Session session, Definition definition, List<String> sql, boolean repeatRowFault) {
        this.sql = sql;
        this.repeatRowFault = repeatRowFault;
        this.session = session;
        this.definition = definition;
    }

    void check() {
        var bindings = definition.bindings();
        long bound = bindings.get(0);
        switch (definition.shape()) {
            case GROUPED -> grouped(QPromoGroup.source().where(f -> f.lte(QPromoGroup.ID, bound)).build());
            case RECURSIVE, TREE -> {
                // Promotion n has parent ceil(n/2). Starting below 1 avoids its self-loop.
                var anchor = QPromoWalk.source().where(f -> f.eq(QPromoWalk.ID, bound));
                walk(definition.shape() == Shape.TREE
                        ? anchor.tree(s -> s.childKey(QPromoWalk.STORE_ID).parentKey(QPromoWalk.ID), 8).build()
                        : anchor.recursive(s -> s.childKey(QPromoWalk.STORE_ID).parentKey(QPromoWalk.ID), 8).build());
            }
            default -> {
                var left = QPromoBase.source().where(f -> f.lte(QPromoBase.ID, bound)).build();
                if (bindings.size() == 1) {
                    plain(left);
                    return;
                }
                var right = QPromoBase.source().where(f -> f.gt(QPromoBase.ID, bindings.get(1))).build();
                plain(switch (definition.shape()) {
                    case UNION -> left.union(right);
                    case EXCEPT -> left.except(right);
                    case INTERSECT -> left.intersect(right);
                    default -> throw new AssertionError(definition);
                });
            }
        }
    }

    private void plain(SourceQuery<PromoBase> first) {
        if (definition.depth() == 1) {
            read(PromoBase.class, first, QPromoBase.ID, QPromoBase.STORE_ID);
            return;
        }
        var second = QPromoBaseSecond.source(first).build();
        if (definition.depth() == 2) {
            read(PromoBaseSecond.class, second, QPromoBaseSecond.ID, QPromoBaseSecond.STORE_ID);
            return;
        }
        var third = QPromoBaseThird.source(second).build();
        read(PromoBaseThird.class, third, QPromoBaseThird.ID, QPromoBaseThird.STORE_ID);
    }

    private void grouped(SourceQuery<PromoGroup> first) {
        if (definition.depth() == 1) {
            read(PromoGroup.class, first, QPromoGroup.ID, QPromoGroup.STORE_ID);
            return;
        }
        var second = QPromoGroupSecond.source(first).build();
        if (definition.depth() == 2) {
            read(PromoGroupSecond.class, second, QPromoGroupSecond.ID, QPromoGroupSecond.STORE_ID);
            return;
        }
        var third = QPromoGroupThird.source(second).build();
        read(PromoGroupThird.class, third, QPromoGroupThird.ID, QPromoGroupThird.STORE_ID);
    }

    private void walk(SourceQuery<PromoWalk> first) {
        if (definition.depth() == 1) {
            read(PromoWalk.class, first, QPromoWalk.ID, QPromoWalk.STORE_ID);
            return;
        }
        var second = QPromoWalkSecond.source(first).build();
        if (definition.depth() == 2) {
            read(PromoWalkSecond.class, second, QPromoWalkSecond.ID, QPromoWalkSecond.STORE_ID);
            return;
        }
        var third = QPromoWalkThird.source(second).build();
        read(PromoWalkThird.class, third, QPromoWalkThird.ID, QPromoWalkThird.STORE_ID);
    }

    private <S> void read(Class<S> type, SourceQuery<S> source, OrderedColumnField<S, ?, Long> key,
            SelectField<S, Long> value) {
        if (definition.shape() == Shape.JOIN) {
            var root = TableField.root(Promotion.class);
            var id = ColumnField.of(Row.class, root, "id", Long.class);
            var join = SourceJoin.of("matched", type, JoinKind.INNER, List.of(SourceJoin.on(id, key)));
            var store = ColumnField.over(Row.class, join.root(), value).named("matchedStore");
            var builder = ModelQuery.builder(root, r -> new Row(r.get(id), r.get(store)))
                    .joinSource(join, source).select(SelectSet.of(id, store))
                    .primaryKey(com.rey.modelquery.core.PrimaryKey.of(id))
                    .orderBy(definition.descending() ? id.desc() : id.asc());
            verify(Promotion.class, builder, true);
            return;
        }
        var root = TableField.source(type);
        var id = ColumnField.over(Row.class, root, key);
        var store = ColumnField.over(Row.class, root, value);
        var builder = ModelQuery.builder(root, r -> new Row(r.get(id), r.get(store)), source)
                .select(SelectSet.of(id, store)).primaryKey(com.rey.modelquery.core.PrimaryKey.of(id))
                .orderBy(definition.descending() ? id.desc() : id.asc());
        var rows = verify(type, builder, definition.shape() != Shape.RECURSIVE);
        if (definition.shape() == Shape.PLAIN || definition.shape() == Shape.GROUPED) {
            var count = Agg.<Row>count(id);
            var groups = ModelQuery.builder(root, r -> new Row(r.get(count), r.get(store)), source)
                    .select(SelectSet.of(store, count)).groupBy(store).orderBy(store.asc()).build();
            var executor = ModelQueryExecutor.create(session, type, ModelQueryConfig.defaults());
            long streamed = executor.count(groups);
            assertThat(streamed).isEqualTo(rows.stream().map(Row::storeId).distinct().count());
            if (definition.shape() == Shape.PLAIN && definition.depth() > 1) {
                sql.clear();
                for (int start = 0; start < streamed; start += definition.size()) {
                    int before = sql.size();
                    var spec = PageSpec.ofOffset(start, definition.size());
                    var page = executor.page(groups, spec, CountMode.INLINE_COUNT);
                    assertThat(page.total()).hasValue(streamed);
                    assertThat(sql.subList(before, sql.size())).singleElement().satisfies(statement ->
                            assertThat(statement.toLowerCase(Locale.ROOT)).matches("(?s).*count\\([^)]*\\) over.*"));
                }
            }
        }
    }

    private <E, K> List<Row> verify(Class<E> type, ModelQuery.Builder<E, K, Row> builder, boolean unique) {
        var executor = ModelQueryExecutor.create(session, type, ModelQueryConfig.defaults());
        var query = builder.build();
        var expected = executor.list(query, Limit.unlimited());
        assertThat(expected).isNotEmpty().extracting(Row::id).doesNotHaveDuplicates();
        assertThat(executor.count(query)).isEqualTo(expected.size());
        int size = definition.size();
        var offsets = new ArrayList<Row>();
        for (int start = 0; start < expected.size(); start += size) {
            var page = executor.page(query, PageSpec.ofOffset(start, size), CountMode.NO_COUNT);
            offsets.addAll(page.content());
            assertThat(page.hasNext()).isEqualTo(start + size < expected.size());
        }
        if (repeatRowFault) offsets.add(offsets.get(0));
        assertThat(offsets).as("offset pages").containsExactlyElementsOf(expected);
        if (!unique) {
            assertThatThrownBy(() -> builder.keyset().build())
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ1901));
            assertThatThrownBy(() -> executor.export(query, ExportOptions.of(size), page -> page, row -> {}))
                    .isInstanceOfSatisfying(ModelQueryDefinitionException.class,
                            e -> assertThat(e.code()).isEqualTo(MqCode.MQ2212));
            return expected;
        }
        var seek = builder.keyset().build();
        var keys = new ArrayList<Row>();
        var spec = KeysetSpec.first(size);
        for (int start = 0; start < expected.size(); start += size) {
            var page = executor.page(seek, spec);
            keys.addAll(page.content());
            assertThat(page.hasNext()).isEqualTo(start + size < expected.size());
            if (page.hasNext()) spec = KeysetSpec.after(page.nextCursor().orElseThrow(), size);
        }
        compare(expected, keys);
        var exported = new ArrayList<Row>();
        executor.export(query, ExportOptions.of(size), page -> page, row -> {
            assertThat(exported.size()).isLessThan(expected.size());
            exported.add(row);
        });
        compare(expected, exported);
        return expected;
    }

    private static void compare(List<Row> expected, List<Row> actual) {
        assertThat(actual).containsExactlyElementsOf(expected);
    }
}
