package com.rey.modelquery.jpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.spi.ProviderSupport;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The profile decides the streaming fetch size and the factory's provider support sets it; with none, {@code stream}
 * sets nothing and warns once per factory that the driver may buffer (R-VND-12, D-108).
 */
class StreamFetchSizeTest {

    record Row(Long id) {}

    /** Serves only the factories built here with this property, so no other test resolves through it. */
    private static final String MARKER = "modelquery.test.recording-fetch-size";

    /** The fetch sizes {@link RecordingSupport} was asked to set, in order. */
    private static final List<Integer> APPLIED = new CopyOnWriteArrayList<>();

    private static final int SIZED_COUNT_FETCH_SIZE = 41;
    private static final int UNSIZED_COUNT_FETCH_SIZE = 43;
    private static final int GROUPS = 2_000_000;

    /** Records the fetch size it is asked to stream with, and streams portably. */
    public static final class RecordingSupport implements ProviderSupport {

        @Override
        public boolean supports(EntityManagerFactory emf) {
            return emf.getProperties().containsKey(MARKER);
        }

        @Override
        public <T> Stream<T> resultStream(TypedQuery<T> query, int fetchSize) {
            if (fetchSize == SIZED_COUNT_FETCH_SIZE || fetchSize == UNSIZED_COUNT_FETCH_SIZE) {
                // Reuse one real tuple so that only the consumer can allocate per group.
                T row = query.getSingleResult();
                return fetchSize == SIZED_COUNT_FETCH_SIZE
                        ? LongStream.range(0, GROUPS).mapToObj(i -> row)
                        : Stream.generate(() -> row).limit(GROUPS);
            }
            APPLIED.add(fetchSize);
            return query.getResultStream();
        }
    }

    private static final TableField<KeysetRowEntity, KeysetRowEntity> ROOT = TableField.root(KeysetRowEntity.class);
    private static final ColumnField<Row, KeysetRowEntity, Long> ID = ColumnField.of(Row.class, ROOT, "id", Long.class);
    private static final ModelQuery<KeysetRowEntity, Long, Row> ROWS = ModelQuery
            .builder(ROOT, row -> new Row(row.get(ID)))
            .select(SelectSet.of(ID))
            .primaryKey(PrimaryKey.of(ID))
            .orderBy(ID.asc())
            .build();
    private static final ModelQueryConfig H2 = ModelQueryConfig.defaults().vendor(DatabaseVendor.H2);

    @Test
    void ac_src_77_a_failing_spliterator_closes_the_provider_and_preserves_the_failure() {
        var closeFailure = new IllegalArgumentException("failed to close");
        var provider = Stream.<Tuple>empty().onClose(() -> {
            throw closeFailure;
        });
        provider.spliterator(); // A second acquisition throws before the first row is read.
        assertThatThrownBy(() -> DefaultModelQueryExecutor.checkedStream(provider, null, first -> {}))
                .isInstanceOf(IllegalStateException.class).hasSuppressedException(closeFailure);
    }

    @Test
    void ac_src_77_a_plain_chain_still_needs_grouped_count_support_for_the_window() {
        var provider = new InlineCountTest.WindowedNoGroupCount();
        try (SessionFactory sessions = factory("window-only", false)) {
            assertThat(provider.sources()).isPresent();
            assertThat(provider.inlineCounts(sessions)).isTrue();
            var grouped = sessions.getCriteriaBuilder().createTupleQuery();
            var id = grouped.from(KeysetRowEntity.class).get("id");
            grouped.multiselect(id).groupBy(id);
            var plan = DefaultModelQueryExecutor.GroupCount.plan(Optional.of(provider), grouped, true);
            assertThat(plan.statement()).isNull();
            assertThat(plan.window()).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {SIZED_COUNT_FETCH_SIZE, UNSIZED_COUNT_FETCH_SIZE})
    void ac_src_77_counting_allocates_less_than_one_reference_per_group(int fetchSize) {
        var bean = ManagementFactory.getThreadMXBean();
        assertThat(bean).as("thread allocation counters").isInstanceOf(com.sun.management.ThreadMXBean.class);
        var threads = (com.sun.management.ThreadMXBean) bean;
        assertThat(threads.isThreadAllocatedMemorySupported()).as("allocation tracking supported").isTrue();
        assertThat(threads.isThreadAllocatedMemoryEnabled()).as("allocation tracking enabled").isTrue();
        var groups = ModelQuery.builder(ROOT, row -> new Row(row.get(ID)))
                .select(SelectSet.of(ID)).groupBy(ID).build();
        try (SessionFactory sessions = factory("group-count-" + fetchSize, true)) {
            sessions.inTransaction(em -> em.persist(new KeysetRowEntity(1L, 1, 1, 1)));
            sessions.inSession(em -> {
                var config = H2.streamFetchSize(fetchSize);
                var executor = ModelQueryExecutor.create(em, KeysetRowEntity.class, config);
                assertThat(executor.count(groups)).isEqualTo(GROUPS); // Warm up Hibernate's query plan.
                long before = threads.getCurrentThreadAllocatedBytes();
                long count = executor.count(groups);
                long after = threads.getCurrentThreadAllocatedBytes();
                assertThat(before).as("allocated bytes before count").isNotNegative();
                assertThat(after).as("allocated bytes after count").isNotNegative();
                assertThat(count).isEqualTo(GROUPS);
                // Even compressed references need four bytes each, excluding any list growth or copying.
                assertThat(after - before).isBetween(0L, 2L * GROUPS);
            });
        }
    }

    @Test
    void ac_exe_03_support_without_a_count_query_streams_groups_with_one_missing_provider_warning() {
        var groups = ModelQuery.builder(ROOT, row -> new Row(row.get(ID)))
                .select(SelectSet.of(ID)).groupBy(ID).build();
        List<String> warnings = new ArrayList<>();
        APPLIED.clear();
        try (SessionFactory sessions = factory("served-count", true)) {
            capturingExecutorWarnings(warnings, () -> sessions.inSession(em -> {
                var executor = ModelQueryExecutor.create(em, KeysetRowEntity.class, H2.streamFetchSize(37));
                assertThat(executor.count(groups)).isZero();
            }));
            assertThat(APPLIED).containsExactly(37);
            // An inherited empty countQuery() is a missing count capability, so the count warns once (R-EXE-03).
            assertThat(warnings).singleElement().asString().contains("add model-query-hibernate")
                    .doesNotContain("fetch size");
        }
    }

    @Test
    void ac_src_77_a_portable_group_count_warns_about_the_count_but_not_the_stream_fetch_size() {
        var groups = ModelQuery.builder(ROOT, row -> new Row(row.get(ID)))
                .select(SelectSet.of(ID)).groupBy(ID).build();
        List<String> warnings = new ArrayList<>();
        try (SessionFactory sessions = factory("portable-count", false)) {
            capturingExecutorWarnings(warnings, () -> sessions.inSession(em -> {
                var executor = ModelQueryExecutor.create(em, KeysetRowEntity.class, H2);
                assertThat(executor.count(groups)).isZero();
            }));
            assertThat(warnings).singleElement().asString().contains("add model-query-hibernate");
            warnings.clear();
            capturingExecutorWarnings(warnings, () -> stream(sessions, H2));
            assertThat(warnings).singleElement().asString().contains("stream sets no fetch size");
        }
    }

    @Test
    void ac_vnd_09_without_provider_support_stream_warns_once_per_factory_however_many_streams_run() {
        List<String> warnings = new ArrayList<>();
        try (SessionFactory first = factory("unserved-1", false);
                SessionFactory second = factory("unserved-2", false)) {
            capturingExecutorWarnings(warnings, () -> {
                stream(first, H2);
                stream(first, H2);
                stream(second, H2);
            });
        }
        assertThat(warnings).hasSize(2).allSatisfy(w -> assertThat(w).contains("no fetch size",
                "add a ProviderSupport for its provider (model-query-hibernate for Hibernate)"));
    }

    @Test
    void ac_vnd_09_with_provider_support_the_profiles_fetch_size_reaches_it_and_nothing_is_warned() {
        List<String> warnings = new ArrayList<>();
        APPLIED.clear();
        try (SessionFactory served = factory("served", true)) {
            capturingExecutorWarnings(warnings, () -> {
                stream(served, H2);
                stream(served, H2.streamFetchSize(250));
                // MySQL streams row by row at Integer.MIN_VALUE whatever is configured, unless in cursor-fetch mode.
                stream(served, ModelQueryConfig.defaults().vendor(DatabaseVendor.MYSQL).streamFetchSize(250));
                stream(served, ModelQueryConfig.defaults().vendor(DatabaseVendor.MYSQL).streamFetchSize(250)
                        .mysqlStreamingMode(MysqlStreamingMode.CURSOR_FETCH));
            });
        }
        assertThat(APPLIED).containsExactly(500, 250, Integer.MIN_VALUE, 250);
        assertThat(warnings).isEmpty();
    }

    private static void stream(SessionFactory sessions, ModelQueryConfig config) {
        try (EntityManager em = sessions.createEntityManager()) {
            long rows = ModelQueryExecutor.create(em, KeysetRowEntity.class, config)
                    .stream(ROWS, Limit.unlimited(), Stream::count);
            assertThat(rows).isZero();
        }
    }

    private static SessionFactory factory(String name, boolean served) {
        StandardServiceRegistryBuilder registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:fetch-size-" + name)
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, "sa")
                .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, "")
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        if (served) {
            registry.applySetting(MARKER, "true");
        }
        return new Configuration().addAnnotatedClass(KeysetRowEntity.class).buildSessionFactory(registry.build());
    }

    private static void capturingExecutorWarnings(List<String> warnings, Runnable work) {
        Logger logger = Logger.getLogger(DefaultModelQueryExecutor.class.getName());
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel() == Level.WARNING) {
                    warnings.add(new SimpleFormatter().formatMessage(r));
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        logger.addHandler(handler);
        try {
            work.run();
        } finally {
            logger.removeHandler(handler);
        }
    }
}
