package com.rey.modelquery.tck.benchmarks.startup;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.Version;
import org.junit.jupiter.api.Test;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.VerboseMode;
import org.testcontainers.postgresql.PostgreSQLContainer;

public class StartupRunner {
    @Test
    void startup() throws Exception {
        String db = System.getProperty("startup.db", "h2");
        String mode = System.getProperty("startup.mode", "paired");
        int forks = Integer.getInteger("startup.forks", 20);
        String line = Version.getVersionString().substring(0, 3);
        if (!List.of("h2", "pg").contains(db) || forks < 1
                || !List.of("paired", "classes").contains(mode)) {
            throw new IllegalArgumentException("Invalid startup settings");
        }
        try (var pg = db.equals("pg") ? new PostgreSQLContainer("postgres:17-alpine") : null) {
            if (pg != null) {
                pg.start();
            }
            String url = pg == null ? "jdbc:h2:mem:startup" : pg.getJdbcUrl();
            for (String size : System.getProperty("startup.n", "10,100,500").split(",")) {
                int n = Integer.parseInt(size);
                if (!List.of(10, 100, 500).contains(n)) {
                    throw new IllegalArgumentException("Invalid startup size");
                }
                var base = Path.of(System.getProperty("startup.out")).resolve(mode).resolve(line).resolve(db);
                Files.createDirectories(base);
                var out = Files.createDirectory(base.resolve(size));
                var args = new ArrayList<>(List.of("-Dstartup.url=" + url, "-Dstartup.n=" + n,
                        "-Dstartup.mode=" + mode, "-Dstartup.out=" + out));
                if (mode.equals("classes")) {
                    args.add("-Xlog:class+init:file=" + out.resolve("init.log"));
                    forks = 1;
                }
                new Runner(new OptionsBuilder().include(StartupBenchmark.class.getName() + ".pair$")
                        .forks(forks).warmupForks(0).jvmArgs(args.toArray(String[]::new))
                        .shouldFailOnError(true).verbosity(VerboseMode.SILENT).build()).run();
                if (!mode.equals("classes")) {
                    try (var files = Files.list(out)) {
                        if (files.filter(path -> path.toString().endsWith(".json")).count() != forks) {
                            throw new IllegalStateException("Incomplete fork output");
                        }
                    }
                }
            }
        }
    }
}
