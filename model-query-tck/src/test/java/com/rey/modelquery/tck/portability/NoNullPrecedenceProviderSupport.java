package com.rey.modelquery.tck.portability;

import com.rey.modelquery.core.EntityJoinRenderer;
import com.rey.modelquery.core.NullPrecedenceRenderer;
import com.rey.modelquery.core.SourceRenderer;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import java.util.Optional;

/** Ranked rounds with the portable null test. */
public class NoNullPrecedenceProviderSupport extends NoSourceProviderSupport {
    @Override
    public Optional<NullPrecedenceRenderer> nullPrecedence() {
        return Optional.empty();
    }

    @Override
    public Optional<SourceRenderer> sources() {
        return new HibernateProviderSupport().sources();
    }

    @Override
    public Optional<EntityJoinRenderer> entityJoins() {
        return new HibernateProviderSupport().entityJoins();
    }

    public static final class Declining extends NoNullPrecedenceProviderSupport {
        @Override
        public Optional<NullPrecedenceRenderer> nullPrecedence() {
            return Optional.of((cb, expression, ascending, precedence) -> Optional.empty());
        }
    }

    /** Hibernate's orders, each explicit precedence reported as emulated, as a dialect without the clause does. */
    public static final class Emulating extends NoNullPrecedenceProviderSupport {
        @Override
        public Optional<NullPrecedenceRenderer> nullPrecedence() {
            var hibernate = new HibernateProviderSupport().nullPrecedence().orElseThrow();
            return Optional.of(hibernate::order); // keeps the default emulates(...)
        }
    }

    public static void emulating(Runnable work) {
        serving(Emulating.class, work);
    }

    public static void declining(Runnable work) {
        serving(Declining.class, work);
    }

    public static void serving(Runnable work) {
        serving(NoNullPrecedenceProviderSupport.class, work);
    }
}
