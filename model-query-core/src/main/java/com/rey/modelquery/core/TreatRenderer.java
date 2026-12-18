package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CommonAbstractCriteria;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Predicate;
import java.util.List;
import java.util.Optional;

/** The provider's treated-path rendering and statement checks (R-VND-26, INV-7). */
@EngineFacing
@Incubating
public interface TreatRenderer {

    /** Reads {@code from} as its entity subtype (R-COL-34). */
    @Incubating
    <T, S extends T> From<?, S> treat(CriteriaBuilder cb, From<?, T> from, Class<S> subtype);

    /**
     * Branches to walk for treats, fetches and reads beyond {@link From#getJoins()} (R-SPR-20, R-WRT-11).
     * Includes treated nodes and any provider-hidden joins that may themselves carry a treat.
     * Without provider support a fetch below a treat reaches the provider unchecked.
     */
    @Incubating
    default List<From<?, ?>> treatedBranches(From<?, ?> node) {
        return List.of();
    }

    /** Whether this node or an implicit path from it has a treat (R-WRT-11, R-VND-26). */
    @Incubating
    default boolean hasTreats(From<?, ?> node) {
        return false;
    }

    /** Whether the callback's predicate contains a treat, including in its own subqueries (R-WRT-11, R-VND-26). */
    @Incubating
    default boolean hasPredicateTreats(Predicate predicate) {
        return false;
    }

    /** The reason a site cannot preserve treated-path semantics, or empty when admitted (R-VND-26). */
    @Incubating
    Optional<String> refusal(TreatSite site);

    /**
     * The translation's refusal reason, or empty when the statement preserves all intended rows (R-VND-26).
     * {@code expected} lists the narrowings the engine rendered in this statement on purpose, in build order and
     * compared as a multiset; empty when it rendered none (D-157).
     */
    @Incubating
    Optional<String> preflight(EntityManager em, CommonAbstractCriteria statement, StatementShape shape,
            List<ExpectedNarrowing> expected);
}
