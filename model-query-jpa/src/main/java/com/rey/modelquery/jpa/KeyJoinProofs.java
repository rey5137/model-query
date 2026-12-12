package com.rey.modelquery.jpa;

import com.rey.modelquery.jpa.spi.ProviderSupport;
import com.rey.modelquery.jpa.spi.VendorProfile.KeyCatalog;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.sql.SQLException;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Catalog answers pinned to the first checked transaction for each key in a persistence factory (D-276). */
final class KeyJoinProofs {

    private static final System.Logger LOG = System.getLogger(KeyJoinProofs.class.getName());
    private static final Map<EntityManagerFactory, Map<MappedKey, CompletableFuture<Boolean>>> FACTORIES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private KeyJoinProofs() {}

    static boolean proves(EntityManager em, EntityManagerFactory factory, ProviderSupport provider,
            KeyCatalog catalog, Class<?> entity, Set<String> attributes) {
        if (!em.isJoinedToTransaction()) {
            return false;
        }
        var proofs = FACTORIES.computeIfAbsent(factory, ignored -> new ConcurrentHashMap<>());
        var key = new MappedKey(entity, Set.copyOf(attributes));
        var answer = proofs.get(key);
        if (answer != null) {
            return answer.join();
        }
        var pending = new CompletableFuture<Boolean>();
        answer = proofs.putIfAbsent(key, pending);
        if (answer != null) {
            return answer.join();
        }
        // Reserve the single probe without holding a map lock while borrowing or using the read connection.
        boolean proved = false;
        try {
            proved = probe(em, factory, provider, catalog, key);
            return proved;
        } finally {
            pending.complete(proved);
        }
    }

    private static boolean probe(EntityManager em, EntityManagerFactory factory, ProviderSupport provider,
            KeyCatalog catalog, MappedKey mappedKey) {
        try {
            var key = provider.physicalKey(factory, mappedKey.entity(), mappedKey.attributes());
            if (key.isEmpty()) {
                return false;
            }
            return provider.withReadSavepoint(em, connection -> {
                var target = catalog.resolve(connection, key.orElseThrow());
                return target.isPresent() && target.orElseThrow().hasUniqueIndex(connection);
            }).orElse(false);
        } catch (SQLException | RuntimeException failed) {
            LOG.log(System.Logger.Level.WARNING, "Key join catalog probe failed for {0}{1} ({2}).",
                    mappedKey.entity().getName(), mappedKey.attributes(), failed.getClass().getSimpleName());
            return false;
        }
    }

    private record MappedKey(Class<?> entity, Set<String> attributes) {}
}
