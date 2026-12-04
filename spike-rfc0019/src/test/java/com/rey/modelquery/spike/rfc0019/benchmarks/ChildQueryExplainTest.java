package com.rey.modelquery.spike.rfc0019.benchmarks;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** EXPLAIN (ANALYZE, BUFFERS) of the fetch plan's child query shapes, on the benchmark's PostgreSQL dataset. */
class ChildQueryExplainTest {

    static final String COLS = "select sl1_0.id,sl1_0.line_number,sl1_0.product_sku,sl1_0.quantity,sl1_0.unit_price,"
            + "sl1_0.line_total,%s from sale_line sl1_0 ";
    static final String JOIN = "left join sale s1_0 on s1_0.id=sl1_0.sale_id ";

    @BeforeAll
    static void init() throws Exception {
        BenchmarkDatabase.startContainers();
    }

    @AfterAll
    static void cleanup() {
        BenchmarkDatabase.stopContainers();
    }

    @Test
    void explain() throws Exception {
        Path out = Path.of(System.getProperty("spike.out.dir", "target")).resolve("explain-child-queries.txt");
        StringBuilder report = new StringBuilder();
        try (Connection c = BenchmarkDatabase.createDataSource(BenchmarkDatabase.pgJdbcUrl(),
                BenchmarkDatabase.pgUsername(), BenchmarkDatabase.pgPassword(), 1).getConnection()) {
            for (String q : new String[] {
                    "select 'pg_statistic rows='||count(*) from pg_statistic where starelid='sale_line'::regclass",
                    "select 'user='||current_user||' db='||current_database()||' schema='||current_schema()",
                    "select attname||' n_distinct='||n_distinct||' null_frac='||null_frac||' corr='||coalesce(correlation,0) from pg_stats where tablename='sale_line'",
                    "select relname||' reltuples='||reltuples||' relpages='||relpages from pg_class where relname in ('sale','sale_line')",
                    "select relname||' last_analyze='||coalesce(last_analyze::text,'-')||' last_autoanalyze='||coalesce(last_autoanalyze::text,'-')||' live='||n_live_tup from pg_stat_user_tables"}) {
                try (ResultSet rs = c.createStatement().executeQuery(q)) {
                    while (rs.next()) report.append("[stats] ").append(rs.getString(1)).append('\n');
                }
            }
            if (Boolean.getBoolean("spike.reanalyze")) {
                c.createStatement().execute("analyze sale_line");
                try (ResultSet rs = c.createStatement().executeQuery("select 'after analyze: '||attname||' n_distinct='||n_distinct from pg_stats where tablename='sale_line'")) {
                    while (rs.next()) report.append("[stats] ").append(rs.getString(1)).append('\n');
                }
            }
            List<Long> all = new ArrayList<>();
            try (ResultSet rs = c.createStatement().executeQuery("select id from sale order by id")) {
                while (rs.next()) all.add(rs.getLong(1));
            }
            for (String mode : new String[] {"auto", "force_generic_plan"}) {
            c.createStatement().execute("set plan_cache_mode = " + mode);
            for (int n : new int[] {100, 7831}) {
                List<Long> ids = all.subList(0, Math.min(n, all.size()));
                String in = "(" + String.join(",", Collections.nCopies(ids.size(), "?")) + ")";
                String[][] shapes = {
                    {"1 library: left join sale, s1_0.id in (?...)",
                        COLS.formatted("s1_0.id") + JOIN + "where s1_0.id in " + in},
                    {"2 left join kept, filter on sl1_0.sale_id in (?...)",
                        COLS.formatted("s1_0.id") + JOIN + "where sl1_0.sale_id in " + in},
                    {"3 no join, sl1_0.sale_id in (?...)",
                        COLS.formatted("sl1_0.sale_id") + "where sl1_0.sale_id in " + in},
                    {"4 left join kept, s1_0.id = any(?)",
                        COLS.formatted("s1_0.id") + JOIN + "where s1_0.id = any(?)"},
                    {"5 no join, sl1_0.sale_id = any(?)",
                        COLS.formatted("sl1_0.sale_id") + "where sl1_0.sale_id = any(?)"},
                    {"6 library before fix + order by 1",
                        COLS.formatted("s1_0.id") + JOIN + "where s1_0.id in " + in + " order by 1"},
                    {"7 fixed: no join, sale_id in + order by 1",
                        COLS.formatted("sl1_0.sale_id") + "where sl1_0.sale_id in " + in + " order by 1"},
                    {"8 no join, sale_id = any(?) + order by 1",
                        COLS.formatted("sl1_0.sale_id") + "where sl1_0.sale_id = any(?) order by 1"},
                };
                for (String[] shape : shapes) {
                    String sql = "explain (analyze, buffers) " + shape[1];
                    String plan = "";
                    for (int run = 0; run < 3; run++) { // warm, keep the last
                        try (PreparedStatement ps = c.prepareStatement(sql)) {
                            if (sql.contains("any(?)")) {
                                Array arr = c.createArrayOf("bigint", ids.toArray());
                                ps.setArray(1, arr);
                            } else {
                                for (int i = 0; i < ids.size(); i++) ps.setLong(i + 1, ids.get(i));
                            }
                            StringBuilder p = new StringBuilder();
                            try (ResultSet rs = ps.executeQuery()) {
                                while (rs.next()) {
                                    String line = rs.getString(1);
                                    p.append(line.length() > 220 ? line.substring(0, 220) + "…" : line).append('\n');
                                }
                            }
                            plan = p.toString();
                        }
                    }
                    report.append("==== ").append(mode).append(" | ").append(n).append(" keys | ").append(shape[0]).append('\n')
                            .append(plan).append('\n');
                }
            }
            }
        }
        Files.createDirectories(out.getParent());
        Files.writeString(out, report.toString());
        System.out.println("[explain] wrote " + out.toAbsolutePath());
    }
}
