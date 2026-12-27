package com.rey.modelquery.core;

import jakarta.persistence.criteria.JoinType;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The RIGHT steps actually read on one root, before and after a lift has resolved its path. */
final class RightJoins {
    private final Set<JoinKey> readInBranch = new HashSet<>();
    private final Set<JoinKey> liftedLeft = new HashSet<>();
    JoinKey first;

    boolean readTwice(JoinKey key, JoinType resolved, boolean lifting, boolean leftJoining) {
        if (resolved == JoinType.RIGHT) {
            if (first == null) {
                first = key;
            }
            if (!leftJoining || !belowInner(key)) {
                return false;
            }
            readInBranch.add(key);
            return liftedLeft.contains(key);
        }
        if (lifting && resolved == JoinType.LEFT && belowInner(key)) {
            liftedLeft.add(key);
            return readInBranch.contains(key);
        }
        return false;
    }

    /** Only an INNER prefix can change under or/not. */
    private static boolean belowInner(JoinKey key) {
        for (JoinKey step = key.parent(); step != null && step.parent() != null; step = step.parent()) {
            if (step.type() == JoinType.INNER) {
                return true;
            }
        }
        return false;
    }

    /** A semi-join finds no row by a missing root. Prove the whole WHERE could not have kept one either. */
    static boolean requiresRoot(List<Condition> terms) {
        return terms.stream().anyMatch(term -> impossible(term, true));
    }

    /** Whether a missing root rules out the requested truth value, including when SQL gives UNKNOWN. */
    private static boolean impossible(Condition term, boolean truth) {
        return switch (term.kind()) {
            case AND, NOT, OR -> {
                boolean wanted = term.kind() == Condition.Kind.NOT ? !truth : truth;
                boolean mustRuleOutAll = term.kind() == Condition.Kind.OR ? wanted : !wanted;
                yield mustRuleOutAll ? term.children().stream().allMatch(child -> impossible(child, wanted))
                        : term.children().stream().anyMatch(child -> impossible(child, wanted));
            }
            case EXISTS, NOT_EXISTS -> truth == (term.kind() == Condition.Kind.EXISTS)
                    && !term.path().orElseThrow().key().root().isJoinedRoot();
            // A normal SQL comparison with NULL is neither true nor false, even under NOT.
            case COMPARE -> absent(term.column().orElseThrow()) || absent(term.right().orElseThrow());
            case EQ, GT, GTE, LT, LTE, RANGE, BETWEEN, LIKE, LIKE_IGNORE_CASE, EQ_IGNORE_CASE, IN_FIELDS ->
                    absent(term.column().orElseThrow());
            case IN -> term.values().isEmpty() ? truth : absent(term.column().orElseThrow());
            case IS_NOT_NULL, IN_SUBSELECT -> truth && absent(term.column().orElseThrow());
            // These negative tests explicitly include missing values.
            case IS_NULL, NE, NOT_IN, NOT_IN_FIELDS, NOT_IN_SUBSELECT -> !truth && absent(term.column().orElseThrow());
            case DISTINCT_FROM, NOT_DISTINCT_FROM -> absent(term.column().orElseThrow())
                    && truth == ((term.kind() == Condition.Kind.DISTINCT_FROM) == term.values().isEmpty());
            // A null-safe column comparison depends on both operands. Opaque predicates promise nothing.
            case NOT_DISTINCT_FROM_COLUMN, DISTINCT_FROM_COLUMN, EXISTS_SUBSELECT, NOT_EXISTS_SUBSELECT,
                    CUSTOM, OPERATOR, OF_TYPE, NOT_OF_TYPE -> false;
        };
    }

    private static boolean absent(SelectField<?, ?> field) {
        return field instanceof ColumnField<?, ?, ?> column && !column.isLifted()
                && !column.table().key().root().isJoinedRoot() && !column.table().hasStep(JoinType.RIGHT);
    }
}
