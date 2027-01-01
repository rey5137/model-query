package com.rey.modelquery.tck.portability;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.ConstantRenderer;
import com.rey.modelquery.core.EntityJoinRenderer;
import com.rey.modelquery.core.ForeignKeyLookup.KeyAssignment;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyValues;
import com.rey.modelquery.core.WriteTrait;
import com.rey.modelquery.core.NullPrecedence;
import com.rey.modelquery.core.NullPrecedenceRenderer;
import com.rey.modelquery.core.SequenceRenderer;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.spi.EntityWriteSupport;
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import com.rey.modelquery.jpa.spi.InsertSupport;
import com.rey.modelquery.jpa.spi.LockSupport;
import com.rey.modelquery.jpa.spi.ProviderSupport;
import com.rey.modelquery.jpa.spi.ReturningSupport;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Predicate;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Hibernate's {@link ProviderSupport} with no {@link ProviderSupport#sources() source support}, as a persistence
 * provider that serves the factory but ships no CTE hook does: a query over a source is then {@code MQ4014} before
 * any statement (spec api/17 R-SRC-11). Found with {@code ServiceLoader} only inside {@link #serving(Runnable)}, so
 * the offline boot still serves the factory through Hibernate's own offline properties.
 */
public class NoSourceProviderSupport implements ProviderSupport {

    private static final String SERVICE = "META-INF/services/" + ProviderSupport.class.getName();

    private static final ThreadLocal<java.util.function.Predicate<CriteriaQuery<Tuple>>> REFUSED_PAYLOAD =
            new ThreadLocal<>();

    private final HibernateProviderSupport hibernate = new HibernateProviderSupport();

    @Override
    public boolean supports(EntityManagerFactory emf) {
        return hibernate.supports(emf);
    }

    @Override
    public Optional<ForeignKeyMapping> foreignKeyMapping(EntityManagerFactory emf, Class<?> entity,
            String toOne) {
        return hibernate.foreignKeyMapping(emf, entity, toOne);
    }

    @Override
    public KeyAssignment foreignKeyAssignment(EntityManagerFactory emf, Class<?> entity, String path) {
        return hibernate.foreignKeyAssignment(emf, entity, path);
    }

    @Override
    public Optional<ForeignKeyValues> foreignKeyValues(EntityManager em) {
        return hibernate.foreignKeyValues(em);
    }

    @Override
    public Optional<List<WriteTrait>> writeTraits(EntityManagerFactory emf, Class<?> entity,
            Set<String> written, Set<String> conflictAssigned) {
        return hibernate.writeTraits(emf, entity, written, conflictAssigned);
    }

    @Override
    public Optional<DatabaseVendor> detectVendor(EntityManagerFactory emf) {
        return hibernate.detectVendor(emf);
    }

    @Override
    public Optional<CriteriaQuery<Long>> countQuery(CriteriaQuery<?> groupedQuery) {
        return hibernate.countQuery(groupedQuery);
    }

    @Override
    public Optional<NullPrecedenceRenderer> nullPrecedence() {
        return hibernate.nullPrecedence();
    }

    @Override
    public Optional<NullPrecedence> defaultNullPrecedence(EntityManagerFactory emf) {
        return hibernate.defaultNullPrecedence(emf);
    }

    @Override
    public Optional<InsertSupport> inserts() {
        return hibernate.inserts();
    }

    @Override
    public Optional<EntityWriteSupport> entityWrites() {
        return hibernate.entityWrites();
    }

    @Override
    public Optional<LockSupport> locks() {
        return hibernate.locks();
    }

    @Override
    public Optional<ConstantRenderer> constants(EntityManagerFactory emf) {
        return hibernate.constants(emf);
    }

    @Override
    public Optional<ReturningSupport> returning() {
        return hibernate.returning();
    }

    @Override
    public Optional<SequenceRenderer> sequences(EntityManagerFactory emf) {
        return hibernate.sequences(emf);
    }

    @Override
    public <T> Stream<T> resultStream(TypedQuery<T> query, int fetchSize) {
        return hibernate.resultStream(query, fetchSize);
    }

    @Override
    public Set<String> tablesOf(EntityManagerFactory emf, Class<?> entity) {
        return hibernate.tablesOf(emf, entity);
    }

    @Override
    public ForeignKeyColumn foreignKeyColumn(EntityManagerFactory emf, Class<?> entity, String toOne) {
        return hibernate.foreignKeyColumn(emf, entity, toOne);
    }

    @Override
    public Optional<String> factoryName(EntityManagerFactory emf) {
        return hibernate.factoryName(emf);
    }

    @Override
    public Optional<Map<String, Object>> offlineProperties(DatabaseVendor vendor) {
        return hibernate.offlineProperties(vendor);
    }

    public static void servingFirstKeyStatementsOnly(Runnable work) {
        servingRefusingKeyStatements(payload -> payload.getRestriction() != null
                || !payload.getGroupList().isEmpty(), work);
    }

    public static void servingRefusingKeyStatements(java.util.function.Predicate<CriteriaQuery<Tuple>> refused,
            Runnable work) {
        REFUSED_PAYLOAD.set(refused);
        try {
            serving(RefusingKeyStatementProvider.class, work);
        } finally {
            REFUSED_PAYLOAD.remove();
        }
    }

    public static void servingKeyStatementsWithoutPaddingBound(Runnable work) {
        serving(RefusingKeyStatementProvider.class, work);
    }

    public static class RefusingKeyStatementProvider extends NoSourceProviderSupport {
        @Override
        public Optional<EntityJoinRenderer> entityJoins() {
            EntityJoinRenderer delegate = new HibernateProviderSupport().entityJoins().orElseThrow();
            return Optional.of(new EntityJoinRenderer() {
                @Override
                public <E> From<?, E> join(From<?, ?> anchor, Class<E> entity, JoinKind kind,
                        Function<From<?, E>, Predicate> on) {
                    return delegate.join(anchor, entity, kind, on);
                }

                @Override
                public OptionalInt keyGuardPaddingBinds(CriteriaQuery<?> query) {
                    return REFUSED_PAYLOAD.get() == null ? EntityJoinRenderer.super.keyGuardPaddingBinds(query)
                            : delegate.keyGuardPaddingBinds(query);
                }

                @Override
                public Optional<CriteriaQuery<Tuple>> checkedKeyStatement(CriteriaQuery<Tuple> payload,
                        CriteriaQuery<Tuple> checks, OptionalInt offset, int maxRows) {
                    var refused = REFUSED_PAYLOAD.get();
                    return refused != null && refused.test(payload) ? Optional.empty()
                            : delegate.checkedKeyStatement(payload, checks, offset, maxRows);
                }
            });
        }
    }

    /** Runs {@code work} where this class is the only {@code ProviderSupport} {@code ServiceLoader} finds. */
    static void serving(Runnable work) {
        serving(NoSourceProviderSupport.class, work);
    }

    static void serving(Class<? extends ProviderSupport> provider, Runnable work) {
        URL service;
        Path file;
        try {
            file = Files.createTempFile("provider-support", ".txt");
            Files.writeString(file, provider.getName() + "\n");
            service = file.toUri().toURL();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        thread.setContextClassLoader(new ClassLoader(original) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                return name.equals(SERVICE) ? Collections.enumeration(List.of(service))
                        : super.getResources(name);
            }
        });
        try {
            work.run();
        } finally {
            thread.setContextClassLoader(original);
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                // a temporary file left behind is harmless
            }
        }
    }
}
