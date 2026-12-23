package com.rey.modelquery.jpa;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TrustedKey;
import jakarta.persistence.EntityManagerFactory;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.function.Function;

/**
 * First use of each trusted join on each factory (R-SRC-28). The whole target is scanned first: with no duplicate
 * there, none is left under any target filter, so one clean answer serves every bound value. Only a target with a
 * duplicate is scanned again under a read's own filter, one answer per effective filter, {@link #MAX_FILTERS} at most.
 */
@Incubating
final class TrustedKeys {

    /** Filtered answers kept per join; the least recently used one goes first, and is scanned again when next read. */
    @Incubating
    static final int MAX_FILTERS = 64;

    @Incubating
    private static final Map<EntityManagerFactory, Map<EntityJoin<?, ?>, Target>> CHECKS =
            Collections.synchronizedMap(new WeakHashMap<>());

    @Incubating
    private TrustedKeys() {}

    /** Raises {@code MQ2213} for a duplicate {@code scan} finds, or found before, on the rows {@code key} can join. */
    @Incubating
    static void audit(EntityManagerFactory factory, TrustedKey key, Function<TrustedKey, Optional<String>> scan) {
        // EntityJoin is final and uses object identity. The cached signatures must also leave it collectible.
        var target = CHECKS.computeIfAbsent(factory, ignored -> Collections.synchronizedMap(new WeakHashMap<>()))
                .computeIfAbsent(key.join(), ignored -> new Target());
        var duplicate = target.unfiltered.scan(key.unfiltered(), scan);
        if (duplicate.isPresent() && key.filtered()) {
            duplicate = target.check(key.filterSignature()).scan(key, scan);
        }
        if (duplicate.isPresent()) {
            throw new ModelQueryExecutionException(MqCode.MQ2213, key + ": duplicate trusted key "
                    + duplicate.orElseThrow());
        }
    }

    /** The answers of one join definition on one factory. */
    @Incubating
    static final class Target {

        @Incubating
        private final Check unfiltered = new Check();
        /** Guarded by itself, for lookups only: a scan holds its own {@link Check}. */
        @Incubating
        final Map<List<?>, Check> filtered = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<List<?>, Check> eldest) {
                return size() > MAX_FILTERS;
            }
        };

        @Incubating
        private Check check(List<?> signature) {
            synchronized (filtered) {
                filtered.keySet().removeIf(TrustedKeys::hasClearedOperand);
                return filtered.computeIfAbsent(signature, ignored -> new Check());
            }
        }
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

    /** One scan's answer, taken once: concurrent first reads wait for it. */
    @Incubating
    static final class Check {
        // A failed statement leaves the audit unanswered and allows a retry.
        @Incubating
        private Optional<String> duplicate;

        @Incubating
        private synchronized Optional<String> scan(TrustedKey key, Function<TrustedKey, Optional<String>> scan) {
            if (duplicate == null) {
                duplicate = scan.apply(key);
            }
            return duplicate;
        }
    }
}
