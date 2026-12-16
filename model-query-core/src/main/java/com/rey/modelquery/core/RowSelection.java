package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Selection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * The selections of one query and the {@link Row} view over the {@link Tuple} they produce. Each selection gets a
 * generated alias, and rows read by that alias only, never by tuple index (R-COL-10). Immutable and thread-safe
 * (INV-9); a selection appears once, at its first position. Columns over one attribute of one table share the first
 * one's alias, so the attribute is selected once and each column converts the value it reads.
 *
 * @implSpec R-COL-10
 */
@EngineFacing
@Incubating
public final class RowSelection {

    /**
     * A selected column's path, attribute, type and converter class: what a scoped {@link Row} matches a nested
     * model's column by.
     */
    private record PathKey(JoinKey table, String attribute, Class<?> type, Class<?> converter) {

        PathKey(JoinKey table, ColumnField<?, ?, ?> column) {
            this(table, column.name(), column.type(), column.converterClass());
        }
    }

    /** A selected column's attribute: columns sharing one are one selection, read under one alias. */
    private record AttributeKey(JoinKey table, String attribute) {}

    private final Map<SelectField<?, ?>, String> aliases;
    private final Map<PathKey, String> byPath;
    private final Map<SelectField<?, ?>, String> identityAliases;
    private final LoadMarks loadMarks;

    private RowSelection(Map<SelectField<?, ?>, String> aliases) {
        this.loadMarks = LoadMarks.NONE;
        this.aliases = aliases;
        this.identityAliases = Collections.unmodifiableMap(new IdentityHashMap<>(aliases));
        var paths = new HashMap<PathKey, String>();
        aliases.forEach((column, alias) -> {
            if (column instanceof ColumnField<?, ?, ?> field) {
                paths.putIfAbsent(new PathKey(field.table().key(), field), alias);
            }
        });
        this.byPath = Map.copyOf(paths);
    }

    private RowSelection(RowSelection selection, LoadMarks loadMarks) {
        this.aliases = selection.aliases;
        this.byPath = selection.byPath;
        this.identityAliases = selection.identityAliases;
        this.loadMarks = loadMarks;
    }

    /** A view for the executor mapping rows under {@code plan}, sharing this selection's aliases (R-INS-18). */
    @EngineFacing
    @Incubating
    public RowSelection withPlan(FetchPlan<?> plan) {
        LoadMarks marks = Objects.requireNonNull(plan, "plan").loadMarks();
        return marks == loadMarks ? this : new RowSelection(this, marks);
    }

    /** A selection of {@code columns}, in order. */
    public static RowSelection of(Collection<? extends SelectField<?, ?>> columns) {
        var aliases = new LinkedHashMap<SelectField<?, ?>, String>();
        var byAttribute = new HashMap<AttributeKey, String>();
        int next = 0;
        for (SelectField<?, ?> column : Objects.requireNonNull(columns, "columns")) {
            Objects.requireNonNull(column, "column");
            if (aliases.containsKey(column)) {
                continue;
            }
            AttributeKey key = column instanceof ColumnField<?, ?, ?> field
                    ? new AttributeKey(field.table().key(), field.name()) : null;
            String alias = key == null ? null : byAttribute.get(key);
            if (alias == null) {
                alias = "c" + next++;
                if (key != null) {
                    byAttribute.put(key, alias);
                }
            }
            aliases.put(column, alias);
        }
        return new RowSelection(Collections.unmodifiableMap(aliases));
    }

    /**
     * The selected fields, in selection order, for a paging check that must resolve each of them: order keys and
     * group keys count as selected, and an expression reads columns a rendered selection alone cannot walk (R-PAG-13).
     */
    @EngineFacing
    public List<SelectField<?, ?>> fields() {
        return List.copyOf(aliases.keySet());
    }

    /**
     * The aliased Criteria selections to pass to {@code multiselect}, resolving joins through {@code ctx}. A column
     * sharing another's alias is resolved, for its joins and its type check, but not selected again: a provider may
     * hand back one path object per attribute, as Hibernate does, and aliasing it twice renames the first selection.
     */
    public List<Selection<?>> selections(JoinContext ctx) {
        var result = new ArrayList<Selection<?>>(aliases.size());
        var selected = new HashSet<String>();
        aliases.forEach((column, alias) -> {
            Expression<?> expression = column.expression(ctx);
            if (selected.add(alias)) {
                result.add(expression.alias(alias));
            }
        });
        return result;
    }

    /** The row view of one tuple produced by {@link #selections(JoinContext)}. */
    public Row row(Tuple tuple) {
        return new ValueRow(this, Objects.requireNonNull(tuple, "tuple"), null, null, loadMarks);
    }

    /**
     * The row view of the values {@code values} gives each selected column, as read before any converter, the way a
     * tuple holds them; asked once per alias, so columns sharing an attribute share its value (R-WRT-48).
     */
    Row row(Function<? super SelectField<?, ?>, Object> values) {
        Objects.requireNonNull(values, "values");
        var byAlias = new HashMap<String, Object>();
        aliases.forEach((column, alias) -> {
            if (!byAlias.containsKey(alias)) {
                byAlias.put(alias, values.apply(column));
            }
        });
        return new ValueRow(this, null, byAlias::get, null, loadMarks);
    }

    /**
     * A chain of scopes, innermost first: a nested model's path is translated by its own scope, then by each
     * enclosing one, so the outermost result is a path of the query's model (D-216).
     */
    private record Scopes(JoinScope scope, Scopes outer) {

        JoinKey translate(ColumnField<?, ?, ?> column) {
            JoinKey path = scope.translate(column);
            return outer == null ? path : outer.translate(path, column);
        }

        private JoinKey translate(JoinKey path, ColumnField<?, ?, ?> column) {
            JoinKey translated = scope.translate(path);
            if (translated == null) {
                throw new ModelQueryDefinitionException(MqCode.MQ1107, column + ": read through " + scope
                        + ", which maps no outer join for the joined root '" + path.root().alias() + "'");
            }
            return outer == null ? translated : outer.translate(translated, column);
        }
    }

    /** A row reading each column's value by its alias from {@code values}: a tuple's, or values read elsewhere. */
    private record ValueRow(RowSelection selection,
            Tuple tuple, Function<String, Object> values, Scopes scopes, LoadMarks loadMarks) implements Row {

        // Select-audit seams (D-241, R-INS-19): the agent instruments get, raw and alias by name; the audit
        // also reads the frame name "raw". Keep these signatures.
        @Override
        public <C> C get(SelectField<?, C> column) {
            Object raw = raw(column);
            ColumnField<?, ?, C> values = ColumnField.valueColumn(column);
            return values != null ? values.toModel(raw) : column.type().cast(raw);
        }

        @Override
        public Object raw(SelectField<?, ?> column) {
            String alias = alias(column);
            if (alias == null) {
                return null;
            }
            return tuple == null ? values.apply(alias) : tuple.get(alias);
        }

        @Override
        public boolean isSelected(SelectField<?, ?> column) {
            return alias(column) != null;
        }

        @Override
        public Row scoped(JoinScope scope) {
            // Inside a scope, the new scope's table and outer joins are the nested model's: the chain resolves them.
            return new ValueRow(selection, tuple, values,
                    new Scopes(Objects.requireNonNull(scope, "scope"), scopes), loadMarks.scoped(scope.table()));
        }

        private String alias(SelectField<?, ?> column) {
            Objects.requireNonNull(column, "column");
            if (scopes == null) {
                String alias = selection.identityAliases.get(column);
                return alias != null ? alias : selection.aliases.get(column);
            }
            if (!(column instanceof ColumnField<?, ?, ?> wanted)) {
                return null;
            }
            // The whole chain of join keys is translated, so a column on a join below the nested root matches that
            // join's column, not the same attribute on the scope itself; a joined root maps to its outer join.
            return selection.byPath.get(new PathKey(scopes.translate(wanted), wanted));
        }
    }
}
