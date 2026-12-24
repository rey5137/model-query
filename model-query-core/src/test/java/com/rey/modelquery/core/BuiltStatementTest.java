package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CommonAbstractCriteria;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.metamodel.SingularAttribute;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** A built statement resolves a path to the node it read it by, and gains no join or treat (R-EXE-05, D-407). */
class BuiltStatementTest {

    static class Payment {}
    static class Card extends Payment {}
    static class Bank extends Payment {}
    static class View {}

    private static final TableField<Payment, Payment> ROOT = TableField.root(Payment.class);
    private static final TableField<Payment, Payment> READ = TableField.join(ROOT, "read", JoinType.INNER);
    private static final TableField<Payment, Payment> UNREAD = TableField.join(ROOT, "unread", JoinType.INNER);

    /** Each join and treat the provider was asked for, in order. */
    private final List<String> made = new ArrayList<>();
    private final JoinContext joins = JoinContext.of(root(), builder(), null,
            RenderOptions.portable().withTreatRenderer(renderer()));

    @Test
    void ac_exe_37_a_built_statement_gains_no_join() {
        From<?, Payment> read = READ.resolve(joins);
        joins.finish();
        assertThat(READ.resolve(joins)).isSameAs(read);
        assertRefused(() -> UNREAD.resolve(joins), "unread");
        // The same path by another type is another join, and so is a path below one the statement read.
        assertRefused(() -> TableField.join(ROOT, "read", JoinType.LEFT).resolve(joins), "read");
        assertRefused(() -> TableField.join(READ, "below", JoinType.LEFT).resolve(joins), "below");
        assertThat(made).containsExactly("INNER read");
    }

    @Test
    void ac_exe_37_a_built_statement_gains_no_treat() {
        From<?, Card> card = ROOT.treat(Card.class).resolve(joins);
        joins.finish();
        assertThat(ROOT.treat(Card.class).resolve(joins)).isSameAs(card);
        assertRefused(() -> ROOT.treat(Bank.class).resolve(joins), "Bank");
        assertThat(made).containsExactly("treat Card");
    }

    @Test
    void ac_exe_37_the_node_of_a_column_is_looked_up_and_never_joined() {
        From<?, ?> read = joins.leftJoining(() -> READ.resolve(joins));
        From<?, ?> card = ROOT.treat(Card.class).resolve(joins);
        assertThatThrownBy(() -> joins.builtNode(column(READ))).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not built yet");
        joins.finish();
        // Read LEFT inside an or(...), the path is still the join its declared type names.
        assertThat(joins.builtNode(column(READ)).orElseThrow()).isSameAs(read);
        assertThat(joins.builtNode(column(ROOT.treat(Card.class))).orElseThrow()).isSameAs(card);
        assertThat(joins.builtNode(column(ROOT)).orElseThrow()).isSameAs(joins.root());
        assertThat(joins.builtNode(column(UNREAD))).isEmpty();
        assertThat(joins.builtNode(column(ROOT.treat(Bank.class)))).isEmpty();
        assertThat(joins.builtNode(column(TableField.joinedEntity("unbound", Payment.class)))).isEmpty();
        assertThat(made).containsExactly("LEFT read", "treat Card");
    }

    private static ColumnField<View, ?, Long> column(TableField<?, ?> table) {
        return ColumnField.of(View.class, table, "id", Long.class);
    }

    private static void assertRefused(ThrowingCallable read, String path) {
        assertThatThrownBy(read).isExactlyInstanceOf(IllegalStateException.class).hasMessageContaining(path)
                .hasMessageContaining("the statement on Payment is built and never read this path");
    }

    private Root<?> root() {
        return criteria(Root.class, (name, args) -> switch (name) {
            case "getJavaType" -> Payment.class;
            case "join" -> join(args);
            default -> throw new AssertionError(name);
        });
    }

    private Join<?, ?> join(Object[] args) {
        made.add(args[1] + " " + args[0]);
        var toOne = criteria(SingularAttribute.class, (name, ignored) -> null);
        return criteria(Join.class, (name, below) -> switch (name) {
            case "getJavaType" -> Payment.class;
            case "getAttribute" -> toOne;
            case "join" -> join(below);
            default -> throw new AssertionError(name);
        });
    }

    /** A builder that maps every class, which a treat asks for. */
    private static CriteriaBuilder builder() {
        var query = criteria(CriteriaQuery.class, (name, args) -> null);
        return criteria(CriteriaBuilder.class, (name, args) -> switch (name) {
            case "createQuery" -> query;
            default -> throw new AssertionError(name);
        });
    }

    private TreatRenderer renderer() {
        return new TreatRenderer() {
            @Override
            @SuppressWarnings("unchecked")
            public <T, S extends T> From<?, S> treat(CriteriaBuilder cb, From<?, T> from, Class<S> subtype) {
                made.add("treat " + subtype.getSimpleName());
                return criteria(Root.class, (name, args) -> switch (name) {
                    case "getJavaType" -> subtype;
                    default -> throw new AssertionError(name);
                });
            }

            @Override
            public Optional<String> refusal(TreatSite site) {
                return Optional.empty();
            }

            @Override
            public Optional<String> preflight(EntityManager em, CommonAbstractCriteria statement,
                    StatementShape shape, List<ExpectedNarrowing> expected) {
                return Optional.empty();
            }
        };
    }

    /** {@code type} with identity equality, every other call answered by {@code calls}. */
    @SuppressWarnings("unchecked")
    private static <T> T criteria(Class<T> type, BiFunction<String, Object[], Object> calls) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) ->
                switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> type.getSimpleName();
                    default -> calls.apply(method.getName(), args);
                });
    }
}
