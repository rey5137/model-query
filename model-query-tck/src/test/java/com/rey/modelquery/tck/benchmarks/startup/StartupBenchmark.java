package com.rey.modelquery.tck.benchmarks.startup;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;

@State(Scope.Benchmark)
@BenchmarkMode(Mode.SingleShotTime)
@Threads(1)
@Warmup(iterations = 0)
@Measurement(iterations = 1, batchSize = 1)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class StartupBenchmark {
    private final int n = Integer.getInteger("startup.n");
    private final String mode = System.getProperty("startup.mode");
    private StartupWorkload workload;

    @Setup
    public void setup() throws Exception {
        if (StartupModels.builds() != 0) {
            throw new IllegalStateException("Definitions built before setup");
        }
        workload = new StartupWorkload(n, "classes".equals(mode), System::nanoTime);
        workload.open(System.getProperty("startup.url"));
    }

    private static final class FirstAccess {}

    @Benchmark
    public void pair() {
        if ("classes".equals(mode)) {
            new FirstAccess();
        }
        workload.pair();
    }

    @TearDown
    public void report() throws Exception {
        workload.close();
        long first = workload.first;
        long warm = workload.warm;
        long construction = workload.construction;
        if (first > 0 && warm > 0 && !"classes".equals(mode)) {
            var out = Path.of(System.getProperty("startup.out"));
            var file = Files.createTempFile(out, "fork-", ".json");
            Files.writeString(file, """
                    {"t_ns":%d,"w_ns":%d,"executor_ns":%d}
                    """.formatted(first, warm, construction));
        }
    }
}
