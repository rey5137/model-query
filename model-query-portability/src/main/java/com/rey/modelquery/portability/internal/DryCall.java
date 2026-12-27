package com.rey.modelquery.portability.internal;

import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.spi.VendorProfile;
import jakarta.persistence.EntityManagerFactory;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * One call the dry run makes on every target: an executor of {@code root} handed to {@code body}, in a stub
 * transaction unless {@code outsideTransaction}. {@code firstStatementOnly} tells, per target factory, profile and
 * the check's configuration, whether a statement after the first could still be refused; a {@code call}'s never does,
 * a sweep's reads the definition's public facts, a replayed call's those and its method (D-418).
 *
 * @implSpec R-INS-11, R-INS-12
 */
public final class DryCall {

    private final String label;
    private final Class<?> root;
    private final Function<ModelQueryExecutor<Object>, ?> body;
    private final boolean outsideTransaction;
    private final StatementMark firstStatementOnly;

    private DryCall(String label, Class<?> root, Function<ModelQueryExecutor<Object>, ?> body,
            boolean outsideTransaction, StatementMark firstStatementOnly) {
        this.label = Objects.requireNonNull(label, "label");
        this.root = Objects.requireNonNull(root, "root");
        this.body = Objects.requireNonNull(body, "body");
        this.outsideTransaction = outsideTransaction;
        this.firstStatementOnly = Objects.requireNonNull(firstStatementOnly, "firstStatementOnly");
    }

    /** A call of {@code body} on an executor of {@code root}, reported with no qualifier. */
    @SuppressWarnings("unchecked")
    public static <E> DryCall of(String label, Class<E> root, Function<ModelQueryExecutor<E>, ?> body,
            boolean outsideTransaction) {
        Function<?, ?> erased = Objects.requireNonNull(body, "body");
        return new DryCall(label, root, (Function<ModelQueryExecutor<Object>, ?>) erased, outsideTransaction,
                (emf, profile, config) -> false);
    }

    /**
     * A recorded call of {@code method} with {@code arguments}, run by {@code body} and marked by what the call can
     * send after its first statement.
     */
    public static DryCall replayed(String label, Class<?> root, Function<ModelQueryExecutor<Object>, ?> body,
            boolean outsideTransaction, Method method, List<Object> arguments) {
        return new DryCall(label, root, body, outsideTransaction, ReplayMarks.of(method, arguments));
    }

    /** A sweep's call, in a stub transaction, marked by {@code firstStatementOnly}. */
    static DryCall swept(String label, Class<?> root, Function<ModelQueryExecutor<Object>, ?> body,
            StatementMark firstStatementOnly) {
        return new DryCall(label, root, body, false, firstStatementOnly);
    }

    /** The label of its report lines. */
    public String label() {
        return label;
    }

    Class<?> root() {
        return root;
    }

    Function<ModelQueryExecutor<Object>, ?> body() {
        return body;
    }

    boolean outsideTransaction() {
        return outsideTransaction;
    }

    Optional<ModelDelete<?, ?>> bulkDelete() {
        return firstStatementOnly instanceof Sweep.DeleteMark mark && !mark.delete().entityMode()
                ? Optional.of(mark.delete()) : Optional.empty();
    }

    boolean firstStatementOnly(EntityManagerFactory emf, VendorProfile profile, ModelQueryConfig config) {
        return firstStatementOnly.test(emf, profile, config);
    }

    @Override
    public String toString() {
        return label;
    }
}
