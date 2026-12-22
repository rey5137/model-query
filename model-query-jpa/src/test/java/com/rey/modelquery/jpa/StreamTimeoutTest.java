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
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.QueryTimeoutException;
import jakarta.persistence.TypedQuery;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.hibernate.SessionFactory;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

/**
 * A streamed statement its timeout cancels is a {@link QueryTimeoutException}, as the stream opens and while its rows
 * are pulled, and what the caller's own code throws is left alone (R-EXE-11, AC-EXE-09).
 */
class StreamTimeoutTest {

    /** Serves only the factories built here with this property. */
    private static final String MARKER = "modelquery.test.scripted-stream";
    private static final int ROWS = 1_000;

    /** The stream the provider hands out, over the real one, and how often that stream was closed. */
    private static final ThreadLocal<Consumer<Object>> ON_ROW = new ThreadLocal<>();
    private static final ThreadLocal<Supplier<RuntimeException>> ON_OPEN = new ThreadLocal<>();
    private static final AtomicInteger CLOSED = new AtomicInteger();

    /** Streams portably, failing as the test scripts it: when the stream opens, or as a row is read. */
    public static final class Scripted implements ProviderSupport {

        @Override
        public boolean supports(EntityManagerFactory emf) {
            return emf.getProperties().containsKey(MARKER);
        }

        @Override
        public <T> Stream<T> resultStream(TypedQuery<T> query, int fetchSize) {
            if (ON_OPEN.get() != null) {
                throw ON_OPEN.get().get();
            }
            Stream<T> rows = query.getResultStream();
            return rows.peek(ON_ROW.get()::accept).onClose(CLOSED::incrementAndGet);
        }
    }

    record Row(Long id) {}

    private static final TableField<KeysetRowEntity, KeysetRowEntity> ROOT = TableField.root(KeysetRowEntity.class);
    private static final ColumnField<Row, KeysetRowEntity, Long> ID = ColumnField.of(Row.class, ROOT, "id", Long.class);
    private static final ModelQuery.Builder<KeysetRowEntity, Object, Row> BUILDER = ModelQuery
            .<KeysetRowEntity, Row>builder(ROOT, row -> new Row(row.get(ID))).select(SelectSet.of(ID));
    private static final ModelQuery<KeysetRowEntity, ?, Row> READ =
            BUILDER.primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc()).build();
    private static final ModelQuery<KeysetRowEntity, ?, Row> GROUPS = BUILDER.groupBy(ID).build();
    private static final ModelQueryConfig UNTIMED = ModelQueryConfig.defaults().vendor(DatabaseVendor.H2);
    private static final ModelQueryConfig TIMED = UNTIMED.queryTimeout(Duration.ofSeconds(1));

    @Test
    void ac_exe_09_a_cancellation_as_the_stream_opens_is_a_query_timeout() {
        var cancelled = cancelled();
        scripted(() -> cancelled, row -> { }, TIMED, executor -> {
            assertThatThrownBy(() -> executor.stream(READ, Limit.unlimited(), Stream::count))
                    .isInstanceOf(QueryTimeoutException.class).hasCause(cancelled);
            assertThatThrownBy(() -> executor.count(GROUPS))
                    .isInstanceOf(QueryTimeoutException.class).hasCause(cancelled);
        });
        // Without a configured timeout something else cancelled it.
        scripted(() -> cancelled, row -> { }, UNTIMED, executor -> assertThatThrownBy(
                () -> executor.stream(READ, Limit.unlimited(), Stream::count)).isSameAs(cancelled));
    }

    @Test
    void ac_exe_09_a_cancellation_while_rows_are_pulled_is_a_query_timeout_and_closes_the_stream() {
        var cancelled = cancelled();
        var reads = new AtomicInteger();
        Consumer<Object> third = row -> {
            if (reads.incrementAndGet() % 3 == 0) {
                throw cancelled;
            }
        };
        scripted(null, third, TIMED, executor -> {
            List<Row> pulled = new ArrayList<>();
            assertThatThrownBy(() -> executor.stream(READ, Limit.unlimited(), rows -> {
                rows.forEach(pulled::add);
                return null;
            })).isInstanceOf(QueryTimeoutException.class).hasCause(cancelled);
            assertThat(pulled).containsExactly(new Row(1L), new Row(2L));
            assertThat(CLOSED).hasValue(1);
            // One row at a time, as an iterator pulls them.
            assertThatThrownBy(() -> executor.stream(READ, Limit.unlimited(), rows -> {
                var iterator = rows.iterator();
                while (iterator.hasNext()) {
                    iterator.next();
                }
                return null;
            })).isInstanceOf(QueryTimeoutException.class).hasCause(cancelled);
            assertThat(CLOSED).hasValue(2);
            assertThatThrownBy(() -> executor.count(GROUPS))
                    .isInstanceOf(QueryTimeoutException.class).hasCause(cancelled);
            assertThat(CLOSED).hasValue(3);
        });
    }

    @Test
    void ac_exe_09_what_the_callers_code_throws_is_never_translated_and_closes_the_stream() {
        // The cancellation of a statement of the caller's own, which the executor didn't run.
        var own = cancelled();
        scripted(null, row -> { }, TIMED, executor -> {
            assertThatThrownBy(() -> executor.stream(READ, Limit.unlimited(), rows -> {
                rows.forEach(row -> {
                    throw own;
                });
                return null;
            })).isSameAs(own);
            assertThat(CLOSED).hasValue(1);
            assertThatThrownBy(() -> executor.stream(READ, Limit.unlimited(), rows -> {
                throw own;
            })).isSameAs(own);
            assertThat(CLOSED).hasValue(2);
        });
    }

    @Test
    void ac_exe_09_another_failure_while_rows_are_pulled_is_left_as_it_is() {
        var failure = new PersistenceException("lost", new SQLException("connection reset", "08006"));
        scripted(null, row -> {
            throw failure;
        }, TIMED, executor -> {
            assertThatThrownBy(() -> executor.stream(READ, Limit.unlimited(), Stream::toList)).isSameAs(failure);
            assertThat(CLOSED).hasValue(1);
        });
    }

    @Test
    void ac_exe_09_a_timed_stream_hands_on_every_row_in_order_and_stops_early() {
        scripted(null, row -> { }, TIMED, executor -> {
            List<Row> rows = executor.stream(READ, Limit.unlimited(), Stream::toList);
            assertThat(rows).hasSize(ROWS).startsWith(new Row(1L)).endsWith(new Row((long) ROWS));
            assertThat(executor.<Row, Long>stream(READ, Limit.unlimited(), Stream::count)).isEqualTo(ROWS);
            assertThat(executor.<Row, Row>stream(READ, Limit.unlimited(), s -> s.findFirst().orElseThrow()))
                    .isEqualTo(new Row(1L));
            assertThat(CLOSED).hasValue(3);
        });
    }

    @Test
    void ac_exe_09_a_database_that_runs_the_statement_while_it_is_read_times_out_mid_stream() {
        // H2's lazy execution computes each row as it is read, so the timeout falls between two of the caller's rows.
        try (SessionFactory sessions = factory("lazy;LAZY_QUERY_EXECUTION=1", false)) {
            sessions.inTransaction(em -> {
                List<Row> pulled = new ArrayList<>();
                assertThatThrownBy(() -> ModelQueryExecutor.create(em, KeysetRowEntity.class, TIMED)
                        .stream(READ, Limit.unlimited(), rows -> {
                            rows.forEach(row -> {
                                if (pulled.isEmpty()) {
                                    sleep(Duration.ofMillis(1_500));
                                }
                                pulled.add(row);
                            });
                            return null;
                        })).isInstanceOf(QueryTimeoutException.class);
                assertThat(pulled).isNotEmpty().hasSizeLessThan(ROWS);
            });
        }
    }

    private static void sleep(Duration time) {
        try {
            Thread.sleep(time.toMillis());
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static PersistenceException cancelled() {
        return new PersistenceException("could not advance",
                new SQLException("canceling statement due to user request",
                        DefaultModelQueryExecutor.CANCELLED_SQL_STATE));
    }

    private static void scripted(Supplier<RuntimeException> onOpen, Consumer<Object> onRow, ModelQueryConfig config,
            Consumer<ModelQueryExecutor<KeysetRowEntity>> work) {
        CLOSED.set(0);
        ON_OPEN.set(onOpen);
        ON_ROW.set(onRow);
        try (SessionFactory sessions = factory("scripted", true)) {
            sessions.inTransaction(
                    em -> work.accept(ModelQueryExecutor.create(em, KeysetRowEntity.class, config)));
        } finally {
            ON_OPEN.remove();
            ON_ROW.remove();
        }
    }

    private static SessionFactory factory(String database, boolean scripted) {
        StandardServiceRegistryBuilder registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, "jdbc:h2:mem:stream-timeout-" + database)
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, "sa")
                .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, "")
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "create-drop");
        if (scripted) {
            registry.applySetting(MARKER, "true");
        }
        SessionFactory sessions =
                new Configuration().addAnnotatedClass(KeysetRowEntity.class).buildSessionFactory(registry.build());
        sessions.inTransaction(em -> {
            for (long id = 1; id <= ROWS; id++) {
                em.persist(new KeysetRowEntity(id, 1, 1, 1));
            }
        });
        return sessions;
    }
}
