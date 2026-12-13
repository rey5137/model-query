package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.TrustedKey;
import com.rey.modelquery.core.UniqueKey;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceException;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class TrustedKeysTest {

    private static final ColumnField<Row, Row, Long> ANCHOR =
            ColumnField.of(Row.class, TableField.root(Row.class), "externalId", Long.class);

    @Test
    void ac_src_74_releases_unreachable_joins_and_keeps_live_signatures() throws Exception {
        var factory = factory();
        var live = join();
        var queue = new ReferenceQueue<EntityJoin<?, ?>>();
        var scans = new AtomicInteger();
        Supplier<Optional<String>> scan = () -> {
            scans.incrementAndGet();
            return Optional.empty();
        };
        TrustedKeys.audit(factory, key(live, 1), scan);
        TrustedKeys.audit(factory, key(live, 2), scan);
        var unreachable = cacheJoinWithCapturingFilter(factory, queue, scan);
        var entries = entries(factory);
        assertThat(scans.get()).isEqualTo(3);

        Reference<?> cleared = null;
        for (int attempt = 0; attempt < 30 && cleared == null; attempt++) {
            System.gc();
            cleared = queue.remove(50);
        }
        assertThat(cleared).isSameAs(unreachable);
        assertThat(entries).containsOnlyKeys(live);

        TrustedKeys.audit(factory, key(live, 1), scan);
        TrustedKeys.audit(factory, key(live, 2), scan);
        assertThat(scans.get()).isEqualTo(3);
    }

    @Test
    void ac_src_74_releases_collected_filter_operands_under_a_live_join() throws Exception {
        var factory = factory();
        var live = join();
        var queue = new ReferenceQueue<OpaqueValue>();
        var scans = new AtomicInteger();
        Supplier<Optional<String>> scan = () -> {
            scans.incrementAndGet();
            return Optional.empty();
        };
        var unreachable = cacheOpaqueFilter(factory, live, queue, scan);
        assertThat(entries(factory).get(live)).hasSize(1);
        assertThat(scans.get()).isEqualTo(1);

        Reference<?> cleared = null;
        for (int attempt = 0; attempt < 30 && cleared == null; attempt++) {
            System.gc();
            cleared = queue.remove(50);
        }
        assertThat(cleared).isSameAs(unreachable);

        var fresh = new OpaqueValue(live);
        TrustedKeys.audit(factory, opaqueKey(live, fresh), scan);
        TrustedKeys.audit(factory, opaqueKey(live, new OpaqueValue(live)), scan);
        Reference.reachabilityFence(fresh);
        assertThat(entries(factory).get(live)).hasSize(1);
        assertThat(scans.get()).isEqualTo(2);
    }

    @Test
    void ac_src_74_retries_a_failed_scan_and_caches_the_result() throws Exception {
        var factory = factory();
        var key = key(join(), 1);
        var scans = new AtomicInteger();
        Supplier<Optional<String>> scan = () -> {
            if (scans.incrementAndGet() == 1) {
                throw new PersistenceException("audit failed");
            }
            return Optional.empty();
        };
        assertThatThrownBy(() -> TrustedKeys.audit(factory, key, scan)).isInstanceOf(PersistenceException.class);
        TrustedKeys.audit(factory, key, scan);
        TrustedKeys.audit(factory, key, scan);
        assertThat(scans.get()).isEqualTo(2);
    }

    private static WeakReference<EntityJoin<?, ?>> cacheJoinWithCapturingFilter(EntityManagerFactory factory,
            ReferenceQueue<EntityJoin<?, ?>> queue, Supplier<Optional<String>> scan) throws Exception {
        var join = join();
        TrustedKeys.audit(factory, opaqueKey(join, new OpaqueValue(join)), scan);
        assertThat(entries(factory)).hasSize(2);
        return new WeakReference<>(join, queue);
    }

    private static WeakReference<OpaqueValue> cacheOpaqueFilter(EntityManagerFactory factory,
            EntityJoin<Row, Target> join, ReferenceQueue<OpaqueValue> queue, Supplier<Optional<String>> scan)
            throws Exception {
        var operand = new OpaqueValue(join);
        TrustedKeys.audit(factory, opaqueKey(join, operand), scan);
        return new WeakReference<>(operand, queue);
    }

    private static EntityJoin<Row, Target> join() {
        return EntityJoin.ofKey("target", Target.class, JoinKind.LEFT, Uniqueness.DECLARED, KeyJoinValidation.TRUST,
                List.of(EntityJoin.onKey(ANCHOR, "externalId")));
    }

    private static TrustedKey key(EntityJoin<Row, Target> join, long upper) throws Exception {
        var column = ColumnField.of(Row.class, join.root(), "externalId", Long.class);
        return key(join, SubSelect.of(column).where(f -> f.lte(column, upper)));
    }

    private static TrustedKey opaqueKey(EntityJoin<Row, Target> join, OpaqueValue operand) throws Exception {
        var column = ColumnField.of(Row.class, join.root(), "value", OpaqueValue.class);
        return key(join, SubSelect.of(column).where(f -> f.compare(column, Op.EQ, Expr.value(operand))));
    }

    private static TrustedKey key(EntityJoin<Row, Target> join, SubSelect<Row, ?> filter) throws Exception {
        var filters = SubSelect.class.getDeclaredMethod("filters");
        filters.setAccessible(true);
        var constructor = TrustedKey.class.getDeclaredConstructor(String.class, EntityJoin.class, UniqueKey.class,
                List.class, RenderOptions.class);
        constructor.setAccessible(true);
        return constructor.newInstance("Row", join, null, filters.invoke(filter), RenderOptions.portable());
    }

    @SuppressWarnings("unchecked")
    private static Map<EntityJoin<?, ?>, Map<List<?>, ?>> entries(EntityManagerFactory factory) throws Exception {
        var cache = TrustedKeys.class.getDeclaredField("CHECKS");
        cache.setAccessible(true);
        return ((Map<EntityManagerFactory, Map<EntityJoin<?, ?>, Map<List<?>, ?>>>) cache.get(null)).get(factory);
    }

    private static EntityManagerFactory factory() {
        return (EntityManagerFactory) Proxy.newProxyInstance(EntityManagerFactory.class.getClassLoader(),
                new Class<?>[] {EntityManagerFactory.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new AssertionError(method.getName());
                });
    }

    private record OpaqueValue(EntityJoin<?, ?> join) {}

    private static final class Row {}

    private static final class Target {}
}
