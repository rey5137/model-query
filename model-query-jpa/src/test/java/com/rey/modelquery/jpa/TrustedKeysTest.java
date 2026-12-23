package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.Uniqueness;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class TrustedKeysTest {

    private static final ColumnField<Row, Row, Long> ANCHOR =
            ColumnField.of(Row.class, TableField.root(Row.class), "externalId", Long.class);

    @Test
    void ac_src_74_releases_unreachable_joins_and_keeps_live_signatures() throws Exception {
        var factory = factory();
        var live = join();
        var queue = new ReferenceQueue<EntityJoin<?, ?>>();
        var scan = new Scans(true);
        TrustedKeys.audit(factory, key(live, 1), scan);
        TrustedKeys.audit(factory, key(live, 2), scan);
        var unreachable = cacheJoinWithCapturingFilter(factory, queue, scan);
        var entries = entries(factory);
        assertThat(scan.unfiltered).isEqualTo(2);
        assertThat(scan.filtered).isEqualTo(3);

        Reference<?> cleared = null;
        for (int attempt = 0; attempt < 30 && cleared == null; attempt++) {
            System.gc();
            cleared = queue.remove(50);
        }
        assertThat(cleared).isSameAs(unreachable);
        assertThat(entries).containsOnlyKeys(live);

        TrustedKeys.audit(factory, key(live, 1), scan);
        TrustedKeys.audit(factory, key(live, 2), scan);
        assertThat(scan.unfiltered).isEqualTo(2);
        assertThat(scan.filtered).isEqualTo(3);
    }

    @Test
    void ac_src_74_releases_collected_filter_operands_under_a_live_join() throws Exception {
        var factory = factory();
        var live = join();
        var queue = new ReferenceQueue<OpaqueValue>();
        var scan = new Scans(true);
        var unreachable = cacheOpaqueFilter(factory, live, queue, scan);
        assertThat(entries(factory).get(live).filtered).hasSize(1);
        assertThat(scan.filtered).isEqualTo(1);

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
        assertThat(entries(factory).get(live).filtered).hasSize(1);
        assertThat(scan.filtered).isEqualTo(2);
        assertThat(scan.unfiltered).isEqualTo(1);
    }

    @Test
    void ac_src_74_retries_each_scan_that_failed_and_caches_its_result() throws Exception {
        var factory = factory();
        var key = key(join(), 1);
        var scan = new Scans(true);
        for (int scanned = 1; scanned <= 2; scanned++) {
            scan.failing = true;
            assertThatThrownBy(() -> TrustedKeys.audit(factory, key, scan)).isInstanceOf(PersistenceException.class);
            assertThat(scan.unfiltered).as("the first scan fails").isEqualTo(scanned);
        }
        scan.failing = false;
        scan.failingFiltered = true;
        for (int scanned = 1; scanned <= 2; scanned++) {
            assertThatThrownBy(() -> TrustedKeys.audit(factory, key, scan)).isInstanceOf(PersistenceException.class);
            assertThat(scan.filtered).as("the filtered scan fails").isEqualTo(scanned);
            assertThat(scan.unfiltered).as("the first scan's answer is kept").isEqualTo(3);
        }
        scan.failingFiltered = false;
        TrustedKeys.audit(factory, key, scan);
        TrustedKeys.audit(factory, key, scan);
        assertThat(scan.unfiltered).isEqualTo(3);
        assertThat(scan.filtered).isEqualTo(3);
    }

    @Test
    void ac_src_92_a_clean_target_is_scanned_once_for_a_thousand_filter_values() throws Exception {
        var factory = factory();
        var join = join();
        var scan = new Scans(false);
        for (long upper = 0; upper < 1_000; upper++) {
            TrustedKeys.audit(factory, key(join, upper), scan);
        }
        TrustedKeys.audit(factory, key(join, 1).unfiltered(), scan);
        assertThat(scan.unfiltered).isEqualTo(1);
        assertThat(scan.filtered).isZero();
        assertThat(entries(factory)).containsOnlyKeys(join);
        assertThat(entries(factory).get(join).filtered).isEmpty();
    }

    @Test
    void ac_src_92_a_duplicate_fails_only_the_reads_whose_rows_hold_it() throws Exception {
        var factory = factory();
        var join = join();
        var scan = new Scans(true);
        TrustedKeys.audit(factory, key(join, 1), scan);
        scan.dirtyFiltered = true;
        for (int read = 0; read < 2; read++) {
            assertDuplicate(() -> TrustedKeys.audit(factory, key(join, 2), scan), "[filtered]");
            assertDuplicate(() -> TrustedKeys.audit(factory, key(join, 2).unfiltered(), scan), "[whole target]");
            TrustedKeys.audit(factory, key(join, 1), scan);
        }
        assertThat(scan.unfiltered).isEqualTo(1);
        assertThat(scan.filtered).isEqualTo(2);
    }

    @Test
    void ac_src_92_filtered_answers_are_bounded_and_the_least_recently_used_goes_first() throws Exception {
        var factory = factory();
        var join = join();
        var scan = new Scans(true);
        for (long upper = 0; upper < TrustedKeys.MAX_FILTERS; upper++) {
            TrustedKeys.audit(factory, key(join, upper), scan);
        }
        TrustedKeys.audit(factory, key(join, 0), scan);
        assertThat(scan.filtered).isEqualTo(TrustedKeys.MAX_FILTERS);

        TrustedKeys.audit(factory, key(join, TrustedKeys.MAX_FILTERS), scan);
        assertThat(entries(factory).get(join).filtered).hasSize(TrustedKeys.MAX_FILTERS);
        TrustedKeys.audit(factory, key(join, 0), scan);
        assertThat(scan.filtered).as("the value read again was kept").isEqualTo(TrustedKeys.MAX_FILTERS + 1);
        TrustedKeys.audit(factory, key(join, 1), scan);
        assertThat(scan.filtered).as("the oldest value is scanned again").isEqualTo(TrustedKeys.MAX_FILTERS + 2);
        assertThat(entries(factory).get(join).filtered).hasSize(TrustedKeys.MAX_FILTERS);
        assertThat(scan.unfiltered).isEqualTo(1);
    }

    @Test
    void ac_src_92_concurrent_first_reads_scan_once_and_leave_other_joins_free() throws Exception {
        var factory = factory();
        var join = join();
        var scans = new AtomicInteger();
        var scanning = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Function<TrustedKey, Optional<String>> slow = key -> {
            scans.incrementAndGet();
            scanning.countDown();
            await(release);
            return Optional.empty();
        };
        var first = key(join, 1);
        var second = key(join, 2);
        var unrelated = key(join(), 1);
        var threads = Executors.newFixedThreadPool(3);
        try {
            var reads = new ArrayList<Future<?>>();
            reads.add(threads.submit(() -> TrustedKeys.audit(factory, first, slow)));
            await(scanning);
            reads.add(threads.submit(() -> TrustedKeys.audit(factory, second, slow)));
            // Another join's first read ends while the scan of this one runs.
            var other = new Scans(false);
            threads.submit(() -> TrustedKeys.audit(factory, unrelated, other)).get(10, TimeUnit.SECONDS);
            assertThat(other.unfiltered).isEqualTo(1);
            assertThat(reads).noneMatch(Future::isDone);
            release.countDown();
            for (var read : reads) {
                read.get(10, TimeUnit.SECONDS);
            }
            assertThat(scans).hasValue(1);
        } finally {
            release.countDown();
            threads.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            throw new AssertionError(interrupted);
        }
    }

    private static void assertDuplicate(ThrowingCallable read, String tuple) {
        assertThatThrownBy(read).isInstanceOfSatisfying(ModelQueryExecutionException.class,
                failure -> assertThat(failure.code()).isEqualTo(MqCode.MQ2213)).hasMessageContaining(tuple);
    }

    /** Counts the scans of each kind; {@code dirty} is whether the whole target holds a duplicate. */
    private static final class Scans implements Function<TrustedKey, Optional<String>> {

        private final boolean dirty;
        private boolean dirtyFiltered;
        private boolean failing;
        private boolean failingFiltered;
        private int unfiltered;
        private int filtered;

        private Scans(boolean dirty) {
            this.dirty = dirty;
        }

        @Override
        public Optional<String> apply(TrustedKey key) {
            if (key.filtered()) {
                filtered++;
            } else {
                unfiltered++;
            }
            if (key.filtered() ? failingFiltered : failing) {
                throw new PersistenceException("audit failed");
            }
            if (key.filtered()) {
                return dirtyFiltered ? Optional.of("[filtered]") : Optional.empty();
            }
            return dirty ? Optional.of("[whole target]") : Optional.empty();
        }
    }

    private static WeakReference<EntityJoin<?, ?>> cacheJoinWithCapturingFilter(EntityManagerFactory factory,
            ReferenceQueue<EntityJoin<?, ?>> queue, Scans scan) throws Exception {
        var join = join();
        TrustedKeys.audit(factory, opaqueKey(join, new OpaqueValue(join)), scan);
        assertThat(entries(factory)).hasSize(2);
        return new WeakReference<>(join, queue);
    }

    private static WeakReference<OpaqueValue> cacheOpaqueFilter(EntityManagerFactory factory,
            EntityJoin<Row, Target> join, ReferenceQueue<OpaqueValue> queue, Scans scan) throws Exception {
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
    private static Map<EntityJoin<?, ?>, TrustedKeys.Target> entries(EntityManagerFactory factory) throws Exception {
        var cache = TrustedKeys.class.getDeclaredField("CHECKS");
        cache.setAccessible(true);
        return ((Map<EntityManagerFactory, Map<EntityJoin<?, ?>, TrustedKeys.Target>>) cache.get(null)).get(factory);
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
