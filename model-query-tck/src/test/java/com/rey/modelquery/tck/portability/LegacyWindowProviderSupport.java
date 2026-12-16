package com.rey.modelquery.tck.portability;

import com.rey.modelquery.core.SourceRenderer;
import com.rey.modelquery.core.WindowSpec;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Root;
import java.util.Optional;

/** A provider that implements only the original window hook (AC-SRC-05, D-293). */
public final class LegacyWindowProviderSupport extends NoSourceProviderSupport {

    @Override
    public Optional<SourceRenderer> sources() {
        SourceRenderer delegate = new HibernateProviderSupport().sources().orElseThrow();
        return Optional.of(new SourceRenderer() {
            @Override
            public Root<Tuple> cte(CriteriaQuery<?> outer, CriteriaQuery<Tuple> body) {
                return delegate.cte(outer, body);
            }

            @Override
            public Expression<?> window(CriteriaBuilder cb, WindowSpec spec) {
                return delegate.window(cb, spec);
            }
        });
    }

    /** Run with the original hook as the provider's only window support. */
    public static void serving(Runnable work) {
        serving(LegacyWindowProviderSupport.class, work);
    }
}
