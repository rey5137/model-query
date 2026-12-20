package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.annotations.JoinKind;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Subquery;
import java.util.Optional;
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

    /**
     * Bounds the extra bind slots provider padding can add to filters in a checked statement or either part of a
     * ranked child round (R-SRC-27, R-FCH-27).
     * An empty result refuses the statement with {@code MQ4014}.
     */
    @Incubating
    default OptionalInt keyGuardPaddingBinds(CriteriaQuery<?> query) {
        return OptionalInt.empty();
    }

    /**
     * Left-joins the bounded payload to the one-row check source, appending its presence marker, then the flags.
     * An empty result refuses the shape with {@code MQ4014}.
     *
     * @implSpec R-SRC-27
     */
    @Incubating
    default Optional<CriteriaQuery<Tuple>> checkedKeyStatement(CriteriaQuery<Tuple> payload,
            CriteriaQuery<Tuple> checks, OptionalInt offset, int maxRows) {
        return Optional.empty();
    }
}
