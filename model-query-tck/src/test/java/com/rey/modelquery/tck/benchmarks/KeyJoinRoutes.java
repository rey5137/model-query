package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.Agg;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.Slice;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.benchmarks.KeyJoinDatabase.Line;
import com.rey.modelquery.tck.benchmarks.KeyJoinDatabase.Sku;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import org.hibernate.SessionFactory;

final class KeyJoinRoutes {
    static final int PAGE_SIZE = 50;
    private static final TableField<Line, Line> LINES = TableField.root(Line.class);
    private static final PageSpec FIRST_PAGE = PageSpec.ofOffset(0, PAGE_SIZE);
    private static final ModelQueryConfig CONFIG = ModelQueryConfig.defaults();
    enum Form { GUARDED, PROVED, TRUSTED, ID }

    enum Route { PAGE, COUNT, INLINE_TOTAL, GROUPED_COUNT, EXPORT }

    record Row(long id, String sku) {}

    record Group(String sku, long lines) {}

    private KeyJoinRoutes() {}

    record Queries(Form form, ModelQuery<Line, Long, Row> rows, ModelQuery<Line, ?, Group> groups,
            ExportOptions exportOptions) {
        Slice<Row> page(SessionFactory factory) {
            return inTransaction(factory, executor -> executor.page(rows, FIRST_PAGE, CountMode.NO_COUNT));
        }

        long count(SessionFactory factory) {
            return inTransaction(factory, executor -> executor.count(rows));
        }

        Slice<Row> inlineTotal(SessionFactory factory) {
            return inTransaction(factory, executor -> executor.page(rows, FIRST_PAGE, CountMode.INLINE_COUNT));
        }

        long groupedCount(SessionFactory factory) {
            return inTransaction(factory, executor -> executor.count(groups));
        }

        long export(SessionFactory factory, Consumer<Group> sink) {
            return inTransaction(factory,
                    executor -> executor.export(groups, exportOptions, Function.identity(), sink));
        }

        private <R> R inTransaction(SessionFactory factory, Function<ModelQueryExecutor<Line>, R> work) {
            return factory.fromTransaction(em -> {
                var executor = ModelQueryExecutor.create(em, Line.class, CONFIG);
                var selected = form == Form.GUARDED
                        ? DifferentialHooks.reference(executor, DifferentialHooks.Reference.KEY_JOIN_PROOF)
                        : DifferentialHooks.reference(executor);
                return work.apply(selected);
            });
        }
    }

    static Queries queries(Form form) {
        return queries(form, KeyJoinDatabase.DEFAULT_SKUS);
    }

    static int exportPageSize(int skus) {
        return skus / 2 + 1;
    }

    static Queries queries(Form form, int skus) {
        var rowJoin = skuJoin(form, Row.class);
        var rowId = ColumnField.of(Row.class, LINES, "id", Long.class);
        var rowSku = ColumnField.of(Row.class, rowJoin.root(), "label", String.class);
        var rows = ModelQuery.builder(LINES, row -> new Row(row.get(rowId), row.get(rowSku)))
                .joinEntity(rowJoin).primaryKey(PrimaryKey.of(rowId)).select(SelectSet.of(rowId, rowSku))
                .orderBy(rowId.asc()).build();

        var groupJoin = skuJoin(form, Group.class);
        var groupSku = ColumnField.of(Group.class, groupJoin.root(), "label", String.class);
        var lineCount = Agg.count(ColumnField.of(Group.class, LINES, "id", Long.class));
        var groups = ModelQuery.builder(LINES, row -> new Group(row.get(groupSku), row.get(lineCount)))
                .joinEntity(groupJoin).select(SelectSet.of(groupSku, lineCount)).groupBy(groupSku)
                .orderBy(groupSku.asc()).build();
        return new Queries(form, rows, groups, ExportOptions.of(exportPageSize(skus)));
    }

    private static <M> EntityJoin<M, Sku> skuJoin(Form form, Class<M> model) {
        var id = ColumnField.of(model, LINES, "skuId", Long.class);
        var code = ColumnField.of(model, LINES, "skuCode", String.class);
        return switch (form) {
            case GUARDED, PROVED -> EntityJoin.ofKey("sku", Sku.class, JoinKind.INNER, Uniqueness.DECLARED,
                    KeyJoinValidation.CHECK, List.of(EntityJoin.onKey(code, "code")));
            case TRUSTED -> EntityJoin.ofKey("sku", Sku.class, JoinKind.INNER, Uniqueness.DECLARED,
                    KeyJoinValidation.TRUST,
                    List.of(EntityJoin.onKey(code, "code")));
            case ID -> EntityJoin.of("sku", Sku.class, JoinKind.INNER, List.of(EntityJoin.on(id, "id")));
        };
    }

}
