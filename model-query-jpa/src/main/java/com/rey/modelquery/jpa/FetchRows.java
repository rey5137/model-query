package com.rey.modelquery.jpa;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.JoinField;
import com.rey.modelquery.core.JoinPlan;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.Row;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Raw fetch keys by column and model position, without retaining a tuple or its row (R-FCH-05). */
final class FetchRows<M> {

    private static final class Joined<M, N> {
        private final JoinField<M, N> field;
        private final FetchRows<N> rows;

        private Joined(JoinPlan<M, N> join, int capacity) {
            this(join.field(), new FetchRows<>(join.plan(), List.of(), capacity));
        }

        private Joined(JoinField<M, N> field, FetchRows<N> rows) {
            this.field = field;
            this.rows = rows;
        }

        private void append(Row row, M model) {
            var nested = field.get(model);
            if (nested.isPresent()) {
                rows.append(row.scoped(field.table()), nested.get());
            } else {
                rows.appendAbsent();
            }
        }

        private Joined<M, N> project(List<Integer> positions) {
            return new Joined<>(field, rows.project(positions));
        }
    }

    private static final class Values {
        private final ColumnField<?, ?, ?> column;
        private final List<Object> values;
        private boolean selected;

        private Values(ColumnField<?, ?, ?> column, int capacity) {
            this.column = column;
            this.values = new ArrayList<>(capacity);
        }
    }

    private final Map<ColumnField<?, ?, ?>, Values> columns = new LinkedHashMap<>();
    private final List<Values> capture = new ArrayList<>();
    private final List<Joined<M, ?>> joins = new ArrayList<>();
    private boolean initialized;

    FetchRows(FetchPlan<M> plan, List<? extends ColumnField<?, ?, ?>> keys, int capacity) {
        keys.forEach(column -> add(column, capacity));
        plan.childLoads().forEach(load -> add(load.field().key(), capacity));
        plan.valueLoads().forEach(load -> add(load.field().key(), capacity));
        plan.mapLoads().forEach(load -> add(load.field().key(), capacity));
        plan.joinPlans().forEach(join -> joins.add(new Joined<>(join, capacity)));
    }

    private FetchRows() {}

    private void add(ColumnField<?, ?, ?> column, int capacity) {
        if (!columns.containsKey(column)) {
            var values = new Values(column, capacity);
            columns.put(column, values);
            capture.add(values);
        }
    }

    void append(Row row, M model) {
        for (int i = 0; i < capture.size(); i++) {
            Values column = capture.get(i);
            if (!initialized) {
                column.selected = row.isSelected(column.column);
            }
            column.values.add(row.raw(column.column));
        }
        for (int i = 0; i < joins.size(); i++) {
            joins.get(i).append(row, model);
        }
        initialized = true;
    }

    private void appendAbsent() {
        for (int i = 0; i < capture.size(); i++) {
            capture.get(i).values.add(null);
        }
        for (int i = 0; i < joins.size(); i++) {
            joins.get(i).rows.appendAbsent();
        }
    }

    boolean isSelected(ColumnField<?, ?, ?> column) {
        return columns.get(column).selected;
    }

    List<Object> values(ColumnField<?, ?, ?> column) {
        return columns.get(column).values;
    }

    Object keyOf(Object label, PrimaryKey<?, ?> key, int position) {
        var keyColumns = key.columns();
        if (keyColumns.size() == 1) {
            ColumnField<?, ?, ?> column = keyColumns.get(0);
            return Keys.keyValue(label, column, values(column).get(position));
        }
        List<Object> values = new ArrayList<>(keyColumns.size());
        for (ColumnField<?, ?, ?> column : keyColumns) {
            values.add(Keys.keyValue(label, column, values(column).get(position)));
        }
        return List.copyOf(values);
    }

    FetchRows<?> joined(int join, List<Integer> positions) {
        return joins.get(join).rows.project(positions);
    }

    private FetchRows<M> project(List<Integer> positions) {
        var result = new FetchRows<M>();
        for (Values column : columns.values()) {
            var projected = new Values(column.column, positions.size());
            projected.selected = column.selected;
            positions.forEach(position -> projected.values.add(column.values.get(position)));
            result.columns.put(column.column, projected);
            result.capture.add(projected);
        }
        joins.forEach(join -> result.joins.add(join.project(positions)));
        result.initialized = initialized;
        return result;
    }
}
