package com.rey.modelquery.hibernate;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.core.EntityJoinRenderer;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.MqCode;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import org.hibernate.query.criteria.JpaFrom;
import org.hibernate.query.sqm.spi.BaseSemanticQueryWalker;
import org.hibernate.query.sqm.tree.SqmJoinType;
import org.hibernate.query.sqm.tree.expression.JpaCriteriaParameter;
import org.hibernate.query.sqm.tree.expression.SqmParameter;
import org.hibernate.query.sqm.tree.predicate.SqmInListPredicate;
import org.hibernate.query.sqm.tree.select.SqmSelectStatement;
import org.hibernate.query.sqm.tree.select.SqmSubQuery;

/** Root entity joins on both supported Hibernate lines, applying the complete predicate once (R-SRC-24). */
@Incubating
final class HibernateEntityJoinRenderer implements EntityJoinRenderer {

    @Incubating
    static final HibernateEntityJoinRenderer INSTANCE =
            new HibernateEntityJoinRenderer(EntityMethods.of(JpaFrom.class));

    private final Optional<EntityMethods> methods;

    @Incubating
    HibernateEntityJoinRenderer(Optional<EntityMethods> methods) {
        this.methods = methods;
    }

    @Override
    @Incubating
    public Optional<CriteriaQuery<Tuple>> checkedKeyStatement(CriteriaQuery<Tuple> payload,
            CriteriaQuery<Tuple> checks, OptionalInt offset, int maxRows) {
        try {
            return HibernateKeyJoinStatement.wrap(payload, checks, offset, maxRows);
        } catch (LinkageError moved) {
            // Around the call, as a relocated Hibernate class fails while the statement class links.
            return Optional.empty();
        }
    }

    @Override
    @Incubating
    public OptionalInt keyGuardBinds(Subquery<Long> guard) {
        if (!(guard instanceof SqmSubQuery<?> sqm)) {
            return OptionalInt.empty();
        }
        var parameters = new BaseSemanticQueryWalker() {
            private int occurrences;

            @Override
            public Object visitJpaCriteriaParameter(JpaCriteriaParameter<?> parameter) {
                occurrences++;
                return parameter;
            }
        };
        sqm.accept(parameters);
        return OptionalInt.of(parameters.occurrences);
    }

    @Override
    @Incubating
    public OptionalInt keyGuardPaddingBinds(CriteriaQuery<?> query) {
        if (!(query instanceof SqmSelectStatement<?> sqm)) {
            return OptionalInt.empty();
        }
        var factory = sqm.nodeBuilder().getTypeConfiguration().getSessionFactory();
        if (!factory.getSessionFactoryOptions().inClauseParameterPaddingEnabled()) {
            return OptionalInt.of(0);
        }
        int inLimit = factory.getJdbcServices().getDialect().getInExpressionCountLimit();
        var padding = new BaseSemanticQueryWalker() {
            private int binds;

            @Override
            public Object visitInListPredicate(SqmInListPredicate<?> predicate) {
                var items = predicate.getListExpressions();
                int size = items.size();
                if (size > 1 && items.get(size - 1) instanceof SqmParameter<?>) {
                    // The SQL translator pads with the last item. Its dialect may cap or split the IN list.
                    int padded = 2 * Integer.highestOneBit(size - 1);
                    if (inLimit > 0 && padded > inLimit) {
                        int chunks = (size - 1) / inLimit + 1;
                        padded = Math.max(1, 2 * Integer.highestOneBit(chunks - 1)) * inLimit;
                    }
                    binds += padded - size;
                }
                return super.visitInListPredicate(predicate);
            }
        };
        // Walk the final projection as well as ON and WHERE so each repeated guard is charged.
        sqm.accept(padding);
        return OptionalInt.of(padding.binds);
    }

    /** Cache the per-line signatures together: 6.6 ANDs repeated on calls, while 7.4 replaces them. */
    @Incubating
    record EntityMethods(Method join, Method on) {
        @Incubating
        static Optional<EntityMethods> of(Class<?> from) {
            try {
                Method join = from.getMethod("join", Class.class, SqmJoinType.class);
                return Optional.of(new EntityMethods(join, join.getReturnType().getMethod("on", Predicate[].class)));
            } catch (NoSuchMethodException e) {
                return Optional.empty();
            }
        }
    }

    @Override
    @Incubating
    @SuppressWarnings("unchecked")
    public <E> From<?, E> join(From<?, ?> anchor, Class<E> entity, JoinKind kind,
            Function<From<?, E>, Predicate> on) {
        if (!(anchor instanceof Root<?>) || methods.isEmpty()) {
            throw new ModelQueryConfigurationException(MqCode.MQ4014,
                    "Hibernate cannot attach an entity join to the statement root (ProviderSupport#entityJoins())");
        }
        EntityMethods linked = methods.orElseThrow();
        From<?, E> joined = (From<?, E>) invoke(linked.join(), anchor, entity,
                kind == JoinKind.INNER ? SqmJoinType.INNER : SqmJoinType.LEFT);
        invoke(linked.on(), joined, (Object) new Predicate[] {on.apply(joined)});
        return joined;
    }

    @Incubating
    private static Object invoke(Method method, Object receiver, Object... arguments) {
        try {
            return method.invoke(receiver, arguments);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new IllegalStateException("Hibernate entity join failed", e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Hibernate entity join is inaccessible", e);
        }
    }
}
