package com.rey.modelquery.hibernate;

import jakarta.persistence.criteria.From;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.Set;
import org.hibernate.query.sqm.tree.SqmJoinType;
import org.hibernate.query.sqm.tree.from.SqmFrom;

/** Keep SQM signatures off the service provider so it loads without Hibernate (R-VND-04). */
final class HibernateHiddenJoins {
    private HibernateHiddenJoins() {
    }

    static Optional<Boolean> hasRightOrFullJoin(From<?, ?> parent) {
        if (!(parent instanceof SqmFrom<?, ?> from)) {
            return Optional.empty();
        }
        return Optional.of(hasRightOrFullJoin(from, Collections.newSetFromMap(new IdentityHashMap<>())));
    }

    private static boolean hasRightOrFullJoin(SqmFrom<?, ?> from, Set<SqmFrom<?, ?>> seen) {
        if (!seen.add(from)) {
            return false;
        }
        for (var join : from.getSqmJoins()) {
            var type = join.getSqmJoinType();
            if (type == SqmJoinType.RIGHT || type == SqmJoinType.FULL || hasRightOrFullJoin(join, seen)) {
                return true;
            }
        }
        return from.getSqmTreats().stream().anyMatch(treat -> hasRightOrFullJoin(treat, seen));
    }
}
