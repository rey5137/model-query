package com.rey.modelquery.portability.internal;

import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.PrimaryKey;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The "first statement only" mark of a replayed call: for a write, the facts a sweep reads of the same definition
 * ({@link Sweep#mark}), plus what the recorded method adds; for a read, what that method sends. One rule per
 * {@code ModelQueryExecutor} method, so a new one has no mark by default: it fails.
 *
 * @implSpec R-INS-12, R-INS-15, D-418
 */
final class ReplayMarks {

    private static final StatementMark ALWAYS = (emf, profile, config) -> true;
    private static final StatementMark NEVER = (emf, profile, config) -> false;

    /** Each method's rule, on the recorded arguments, the definition first among them. */
    private static final Map<String, Function<List<Object>, StatementMark>> RULES =
            Map.ofEntries(
                    // One statement each, primary-key-first or not: only an offset page and an export read keys first.
                    Map.entry("list(ModelQuery,Limit)", args -> NEVER),
                    Map.entry("page(ModelQuery,PageSpec,CountMode)", ReplayMarks::offsetPage),
                    Map.entry("page(ModelQuery,KeysetSpec)", args -> NEVER),
                    Map.entry("count(ModelQuery)", args -> NEVER),
                    Map.entry("stream(ModelQuery,Limit,Function)", args -> NEVER),
                    // Its pages after the first are never reached.
                    Map.entry("export(ModelQuery,ExportOptions,Function,Consumer)", args -> ALWAYS),
                    Map.entry("one(ModelQuery)", args -> NEVER),
                    Map.entry("first(ModelQuery)", args -> NEVER),
                    Map.entry("one(ModelQuery,Object)", ReplayMarks::oneByKey),
                    Map.entry("byKeys(ModelQuery,Collection)", ReplayMarks::byKeys),
                    Map.entry("update(ModelUpdate)", ReplayMarks::swept),
                    // Keep Sweep's DeleteMark so replay also checks the write over placeholder keys (D-427).
                    Map.entry("delete(ModelDelete)", ReplayMarks::swept),
                    Map.entry("insert(ModelInsert)", ReplayMarks::swept),
                    Map.entry("insertReturningKeys(ValuesInsert)", ReplayMarks::swept),
                    Map.entry("persist(ModelPersist)", ReplayMarks::swept),
                    // The returning step may be a later statement, depending on the vendor and version.
                    Map.entry("updateReturning(ModelUpdate,ModelQuery)", args -> ALWAYS),
                    Map.entry("deleteReturning(ModelDelete,ModelQuery)", args -> ALWAYS),
                    Map.entry("insertReturning(ModelInsert,ModelQuery)", args -> ALWAYS),
                    Map.entry("persist(ModelPersist,ModelQuery)", args -> ALWAYS));

    private ReplayMarks() {
    }

    /**
     * The mark of a recorded call of {@code method} with {@code arguments}; never for a call with no definition, which
     * the library refuses.
     *
     * @throws IllegalStateException when {@code method} has no rule
     */
    static StatementMark of(Method method, List<Object> arguments) {
        String signature = signature(method);
        Function<List<Object>, StatementMark> rule = RULES.get(signature);
        if (rule == null) {
            throw new IllegalStateException("no replay mark rule for ModelQueryExecutor." + signature);
        }
        return arguments.get(0) == null ? NEVER : rule.apply(arguments);
    }

    /** The signatures with a rule. */
    static Set<String> signatures() {
        return RULES.keySet();
    }

    static String signature(Method method) {
        return Arrays.stream(method.getParameterTypes()).map(Class::getSimpleName)
                .collect(Collectors.joining(",", method.getName() + "(", ")"));
    }

    /** As a sweep of the write. */
    private static StatementMark swept(List<Object> arguments) {
        return Sweep.mark(arguments.get(0));
    }

    /** An offset page past the threshold reads its keys first and its rows in a second statement (R-PAG-07). */
    private static StatementMark offsetPage(List<Object> arguments) {
        if (arguments.get(2) == CountMode.ONLY_COUNT || !(arguments.get(1) instanceof PageSpec spec)) {
            return NEVER;
        }
        ModelQuery<?, ?, ?> query = (ModelQuery<?, ?, ?>) arguments.get(0);
        return query.primaryKeyFirst().filter(first -> spec.offset() > first.offsetThreshold()).isPresent()
                ? ALWAYS : NEVER;
    }

    /** A key that finds no row in its group may be read again (R-EXE-18). */
    private static StatementMark oneByKey(List<Object> arguments) {
        ModelQuery<?, ?, ?> query = (ModelQuery<?, ?, ?>) arguments.get(0);
        return query.keyGroups().filter(KeyGroups::verifiesMissing).isPresent() ? ALWAYS : NEVER;
    }

    /** Keys in groups, or enough distinct keys, may be read in further rounds (R-EXE-13). */
    private static StatementMark byKeys(List<Object> arguments) {
        ModelQuery<?, ?, ?> query = (ModelQuery<?, ?, ?>) arguments.get(0);
        if (query.keyGroups().isPresent()) {
            return ALWAYS;
        }
        if (!(arguments.get(1) instanceof Collection<?> keys)) {
            return NEVER;
        }
        int columns = query.primaryKey().map(PrimaryKey::columns).map(List::size).orElse(1);
        int distinct = new HashSet<>(keys).size();
        return (emf, profile, config) -> Sweep.mayTakeMoreStatements(profile, columns, distinct);
    }
}
