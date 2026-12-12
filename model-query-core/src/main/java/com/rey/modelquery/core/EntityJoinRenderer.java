package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.annotations.JoinKind;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Subquery;
import java.util.OptionalInt;
import java.util.function.Function;

/**
 * The provider's entity join, attached to the statement's root (R-VND-32, INV-7).
 *
 * @implSpec R-SRC-24, R-VND-32, D-193
 */
@EngineFacing
@Incubating
public interface EntityJoinRenderer {

    /**
     * Joins {@code entity} to the root {@code anchor}, calling {@code on} and applying its predicate exactly once
     * (R-SRC-24). A provider unable to attach to that root refuses with {@code MQ4014}.
     */
    @Incubating
    <E> From<?, E> join(From<?, ?> anchor, Class<E> entity, JoinKind kind, Function<From<?, E>, Predicate> on);

    /** Counts the parameter occurrences in a match-count guard, including provider-created parameters. */
    @Incubating
    default OptionalInt keyGuardBinds(Subquery<Long> guard) {
        return OptionalInt.empty();
    }

    /** Bounds the extra bind slots provider padding can add to filters in a guarded statement (R-SRC-27). */
    @Incubating
    default int keyGuardPaddingBinds(CriteriaQuery<?> query) {
        return 0;
    }
}
