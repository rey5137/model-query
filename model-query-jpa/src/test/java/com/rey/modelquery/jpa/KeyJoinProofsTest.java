package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.jpa.spi.ProviderSupport;
import com.rey.modelquery.jpa.spi.VendorProfile.KeyCatalog;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** What {@link KeyJoinProofs} caches: any answer from a probe that ran, and nothing when it did not (R-SRC-27). */
class KeyJoinProofsTest {

    private final EntityManagerFactory factory = stub(EntityManagerFactory.class, (proxy, method, args) ->
            switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> null;
            });
    private final EntityManager em = stub(EntityManager.class, (proxy, method, args) -> true);
    private final AtomicInteger probes = new AtomicInteger();

    @Test
    void ac_src_82_a_probe_that_did_not_run_is_not_cached() {
        ProviderSupport provider = provider(probe -> probes.get() == 1 ? Optional.empty() : Optional.of(true));

        assertThat(proves(provider)).isFalse();
        assertThat(proves(provider)).isTrue();
        assertThat(proves(provider)).isTrue();
        assertThat(probes).hasValue(2);
    }

    @Test
    void ac_src_82_a_negative_answer_stays_cached() {
        ProviderSupport provider = provider(probe -> Optional.of(false));

        assertThat(proves(provider)).isFalse();
        assertThat(proves(provider)).isFalse();
        assertThat(probes).hasValue(1);
    }

    @Test
    void ac_src_82_a_failed_probe_stays_cached_negative() {
        ProviderSupport provider = provider(probe -> {
            throw new SQLException("catalog unreadable");
        });

        assertThat(proves(provider)).isFalse();
        assertThat(proves(provider)).isFalse();
        assertThat(probes).hasValue(1);
    }

    private boolean proves(ProviderSupport provider) {
        return KeyJoinProofs.proves(em, factory, provider, stub(KeyCatalog.class, (proxy, method, args) -> null),
                String.class, Set.of("code"));
    }

    /** A provider that maps the key and answers each savepoint probe with {@code savepoint}. */
    private ProviderSupport provider(Savepoint savepoint) {
        return stub(ProviderSupport.class, (proxy, method, args) -> switch (method.getName()) {
            case "physicalKey" -> Optional.of(new ProviderSupport.PhysicalKey("sku", Set.of("code")));
            case "withReadSavepoint" -> {
                probes.incrementAndGet();
                yield savepoint.answer((Connection) null);
            }
            default -> throw new AssertionError(method.getName());
        });
    }

    private interface Savepoint {
        Optional<Boolean> answer(Connection connection) throws SQLException;
    }

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
