package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.tck.benchmarks.KeyJoinDatabase.Line;
import com.rey.modelquery.tck.benchmarks.UnreadJoinQueries.Definition;
import com.rey.modelquery.tck.benchmarks.UnreadJoinQueries.Row;
import com.rey.modelquery.tck.benchmarks.UnreadJoinQueries.Shape;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.criteria.CriteriaBuilder;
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

/** Measures statement building and page-with-total execution across unread entity-join shapes. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class UnreadJoinBenchmark {
    /** Per-fork H2 database, persistence unit, and query state. */
    @State(Scope.Benchmark)
    public static class UnreadJoinState {
        @Param({"NONE_0", "INNER_14", "ALL_14", "READ_13_OF_14", "READ_1_OF_2", "READ_0_OF_1", "READ_0_OF_14"})
        public String shape;

        @Param({"FIXED", "PER_CALL"})
        public String definition;

        // Extension point: add @Param({"SKIP", "RENDER"}) public String rendering;
        // and pass it to UnreadJoinQueries.renderOptions(...) and UnreadJoinQueries.config(...) below.

        private Shape parsedShape;
        private Definition parsedDefinition;
        private HikariDataSource source;
        private SessionFactory factory;
        private CriteriaBuilder criteriaBuilder;
        private RenderOptions renderOptions;
        private ModelQueryConfig config;
        private ModelQuery<Line, Long, Row> fixedQuery;

        /** Creates and seeds this fork's in-memory H2 database and SessionFactory. */
        @Setup
        public void setup() {
            parsedShape = Shape.valueOf(shape);
            parsedDefinition = Definition.valueOf(definition);
            source = UnreadJoinQueries.createSeededDataSource();
            try {
                factory = KeyJoinDatabase.factory(source, null);
                criteriaBuilder = factory.getCriteriaBuilder();
                renderOptions = UnreadJoinQueries.renderOptions(factory);
                config = UnreadJoinQueries.config();
                if (parsedDefinition == Definition.FIXED) {
                    fixedQuery = UnreadJoinQueries.buildDefinition(parsedShape);
                }
            } catch (RuntimeException | Error error) {
                if (factory != null) {
                    factory.close();
                }
                source.close();
                throw error;
            }
        }

        /** Releases this fork's SessionFactory and H2 pool. */
        @TearDown
        public void tearDown() {
            try {
                if (factory != null) {
                    factory.close();
                }
            } finally {
                if (source != null) {
                    source.close();
                }
            }
        }

        ModelQuery<Line, Long, Row> query() {
            return parsedDefinition == Definition.FIXED
                    ? fixedQuery
                    : UnreadJoinQueries.buildDefinition(parsedShape);
        }
    }

    /** Measures Criteria query construction for the MODEL phase only. */
    @Benchmark
    public Object build(UnreadJoinState state) {
        return UnreadJoinQueries.build(state.query(), state.criteriaBuilder, state.renderOptions);
    }

    /** Measures a 50-row offset page with its exact total as a separate count statement. */
    @Benchmark
    public Object call(UnreadJoinState state) {
        return UnreadJoinQueries.call(state.factory, state.config, state.query());
    }
}
