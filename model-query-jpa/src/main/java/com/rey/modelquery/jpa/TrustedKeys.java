package com.rey.modelquery.jpa;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TrustedKey;
import jakarta.persistence.EntityManagerFactory;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/** First use of each trusted join and bound target filter on each factory (R-SRC-28). */
@Incubating
final class TrustedKeys {

    @Incubating
    private static final Map<EntityManagerFactory, Map<EntityJoin<?, ?>, Map<List<?>, Check>>> CHECKS =
            Collections.synchronizedMap(new WeakHashMap<>());

    @Incubating
    private TrustedKeys() {}

    @Incubating
    static void audit(EntityManagerFactory factory, TrustedKey key, Supplier<Optional<String>> scan) {
        // EntityJoin is final and uses object identity. The cached signatures must also leave it collectible.
        var signatures = CHECKS.computeIfAbsent(factory, ignored -> Collections.synchronizedMap(new WeakHashMap<>()))
                .computeIfAbsent(key.join(), ignored -> new HashMap<>());
        var signature = key.filterSignature();
        Check check;
        synchronized (signatures) {
            signatures.keySet().removeIf(TrustedKeys::hasClearedOperand);
            check = signatures.computeIfAbsent(signature, ignored -> new Check());
        }
        check.scan(key, scan);
    }

    @Incubating
    private static boolean hasClearedOperand(Object part) {
        if (part instanceof WeakReference<?> reference) {
            return reference.refersTo(null);
        }
        if (part instanceof List<?> parts) {
            return parts.stream().anyMatch(TrustedKeys::hasClearedOperand);
        }
        return part instanceof Optional<?> optional && optional.filter(TrustedKeys::hasClearedOperand).isPresent();
    }

    @Incubating
    private static final class Check {
        // A failed statement leaves the audit unanswered and allows a retry.
        @Incubating
        private Optional<String> duplicate;

        @Incubating
        synchronized void scan(TrustedKey key, Supplier<Optional<String>> scan) {
            if (duplicate == null) {
                duplicate = scan.get();
            }
            if (duplicate.isPresent()) {
                throw new ModelQueryExecutionException(MqCode.MQ2213, key + ": duplicate trusted key "
                        + duplicate.orElseThrow());
            }
        }
    }
}
