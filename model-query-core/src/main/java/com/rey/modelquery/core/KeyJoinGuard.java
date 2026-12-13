package com.rey.modelquery.core;

import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Selection;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.IntSupplier;

/** One checked entity key join in a statement (R-SRC-27). */
record KeyJoinGuard(EntityJoin<?, ?> join, List<Path<?>> anchors, Function<From<?, ?>, List<Predicate>> matches) {

    record Count(Expression<Long> expression, IntSupplier binds) {}

    /** Positions of the guard and diagnostics in the final projection. */
    record Projection(List<Check> checks, List<Integer> keys, int repeatedBinds) {
        static final Projection EMPTY = new Projection(List.of(), List.of(), 0);

        void check(Object label, Tuple row) {
            for (Check check : checks) {
                Number count = (Number) row.get(check.alias());
                if (count != null && count.longValue() > 1) {
                    List<Object> anchors = check.anchors().stream().map(row::get).toList();
                    List<Object> values = keys.stream().map(row::get).toList();
                    throw new ModelQueryExecutionException(MqCode.MQ2213, label + ": more than one row matches "
                            + check.join() + " at anchor values " + anchors
                            + (values.isEmpty() ? "" : " for model key " + values));
                }
            }
        }
    }

    private record Check(EntityJoin<?, ?> join, String alias, List<Integer> anchors) {}

    static Projection select(CriteriaQuery<Tuple> query, JoinContext joins, List<? extends ScalarField<?, ?>> keys) {
        Selection<?> selection = query.getSelection();
        var selected = new ArrayList<Selection<?>>(selection.isCompoundSelection()
                ? selection.getCompoundSelectionItems() : List.of(selection));
        CriteriaBuilder cb = joins.cb();
        boolean distinct = query.isDistinct();
        var checks = new ArrayList<Check>();
        var violations = new ArrayList<Predicate>();
        int extraBinds = 0;
        int violationBinds = 0;
        for (KeyJoinGuard guard : joins.keyJoinGuards()) {
            Count count = joins.rowKeyGuard(guard);
            Predicate violated = cb.gt(count.expression(), cb.literal(1L));
            violations.add(violated);
            // Extra columns stay constant on valid DISTINCT rows, including a LEFT join's zero matches.
            String alias = append(distinct ? diagnostic(cb, count.expression(), violated) : count.expression(),
                    selected, "mqKeyMatches");
            int before = selected.size();
            var anchors = new ArrayList<Integer>();
            for (var anchor : guard.anchors()) {
                anchors.add(diagnosticSlot(cb, selected, distinct, anchor, violated, "mqKeyAnchor"));
            }
            checks.add(new Check(guard.join(), alias, anchors));
            if (distinct) {
                int binds = count.binds().getAsInt();
                violationBinds += binds;
                extraBinds += binds * (1 + selected.size() - before);
            }
        }
        Predicate violated = cb.or(violations.toArray(Predicate[]::new));
        var keySlots = new ArrayList<Integer>();
        for (var key : keys) {
            int[] charged = new int[1];
            Expression<?> value = joins.uncharged(() -> key.expression(joins), charged);
            int before = selected.size();
            keySlots.add(diagnosticSlot(cb, selected, distinct, value, violated, "mqKeyValue"));
            if (selected.size() > before) {
                extraBinds += charged[0] + violationBinds;
            }
        }
        query.multiselect(selected);
        int padding = joins.renderOptions().entityJoinRenderer().orElseThrow().keyGuardPaddingBinds(query)
                .orElseThrow(() -> new ModelQueryConfigurationException(MqCode.MQ4014,
                        checks.get(0).join() + ": the provider cannot bound bind padding for this key guard"));
        return new Projection(checks, keySlots, extraBinds + padding);
    }

    /** An already selected node keeps its alias and position, even when the customizer selected it. */
    private static int diagnosticSlot(CriteriaBuilder cb, List<Selection<?>> selected, boolean distinct,
            Expression<?> value, Predicate violated, String prefix) {
        for (int position = 0; position < selected.size(); position++) {
            if (selected.get(position) == value) {
                return position;
            }
        }
        int position = selected.size();
        append(distinct ? diagnostic(cb, value, violated) : value, selected, prefix);
        return position;
    }

    private static String append(Selection<?> value, List<Selection<?>> selected, String prefix) {
        var taken = new HashSet<String>();
        for (Selection<?> selection : selected) {
            if (selection.getAlias() != null) {
                taken.add(selection.getAlias().toLowerCase(Locale.ROOT));
            }
        }
        int index = 0;
        while (taken.contains((prefix + index).toLowerCase(Locale.ROOT))) {
            index++;
        }
        String alias = prefix + index;
        selected.add(value.alias(alias));
        return alias;
    }

    private static <T> Expression<T> diagnostic(CriteriaBuilder cb, Expression<T> value, Predicate violated) {
        return cb.<T>selectCase().when(violated, value).otherwise(cb.nullLiteral(value.getJavaType()));
    }
}
