package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Form;
import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Queries;
import com.zaxxer.hikari.HikariDataSource;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.hibernate.SessionFactory;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/** Measures checked reads against a fixture seeded by {@link KeyJoinBenchmarkRunner}. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 2, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(8)
public class KeyJoinBenchmark {
    /** Query definitions and the persistence unit used by one fork. */
    @State(Scope.Benchmark)
    public static class KeyJoinState {
        @Param({"GUARDED", "PROVED"})
        public String form;

        private HikariDataSource source;
        private SessionFactory factory;
        private Queries queries;

        /** Connects the fork to the parent's seeded fixture. */
        @Setup
        public void setup() {
            queries = KeyJoinRoutes.queries(Form.valueOf(form), KeyJoinDatabase.catalogueSize());
            String url = Objects.requireNonNull(System.getProperty(KeyJoinDatabase.JDBC_URL),
                    "Run KeyJoinBenchmarkRunner to seed the key-join fixture");
            source = KeyJoinDatabase.dataSource(url);
            try {
                factory = KeyJoinDatabase.factory(source, null);
                // Each fork has its own factory. Warm the proof before any of the measured routes.
                queries.page(factory);
            } catch (RuntimeException | Error error) {
                if (factory != null) {
                    factory.close();
                }
                source.close();
                throw error;
            }
        }

        /** Releases the fork's pool and persistence unit. */
        @TearDown
        public void tearDown() {
            try {
                factory.close();
            } finally {
                source.close();
            }
        }
    }

    /** Measures the first 50 ordered lines without a total. */
    @Benchmark
    public Object page(KeyJoinState state) {
        return state.queries.page(state.factory);
    }

    /** Measures the exact joined-line count. */
    @Benchmark
    public long count(KeyJoinState state) {
        return state.queries.count(state.factory);
    }

    /** Measures the first 50 ordered lines with their exact inline total. */
    @Benchmark
    public Object inlineTotal(KeyJoinState state) {
        return state.queries.inlineTotal(state.factory);
    }

    /** Measures the exact number of groups in the joined query. */
    @Benchmark
    public long groupedCount(KeyJoinState state) {
        return state.queries.groupedCount(state.factory);
    }

    /** Measures a complete grouped export, including each page statement. */
    @Benchmark
    public long export(KeyJoinState state, Blackhole sink) {
        return state.queries.export(state.factory, sink::consume);
    }
}
