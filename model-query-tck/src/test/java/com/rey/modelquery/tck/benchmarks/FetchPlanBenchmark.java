package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.DifferentialHooks.Reference;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.benchmarks.BenchmarkDatabase.StatementCapture;
import com.rey.modelquery.tck.benchmarks.FetchPlanQueries.KeyedLine;
import com.rey.modelquery.tck.benchmarks.FetchPlanQueries.LineModel;
import com.rey.modelquery.tck.benchmarks.FetchPlanQueries.SaleWithLines;
import com.rey.modelquery.tck.benchmarks.PosEntities.Sale;
import com.rey.modelquery.tck.benchmarks.PosEntities.SaleLine;
import com.rey.modelquery.tck.benchmarks.PosEntities.SaleStatus;
import com.rey.modelquery.tck.benchmarks.PromotionQueries.SaleOffers;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.hibernate.SessionFactory;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A parent with one to-many child: 86,000 sales (12 columns) and their 3-6 lines each, plus a 100-row page.
 * full_* read every sale, page_* the first 100 by id; page_p reads them with their correlated promotions.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 5, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 5, timeUnit = TimeUnit.SECONDS)
@Fork(2)
public class FetchPlanBenchmark {
    static final String REFERENCE_PROPERTY = "benchmarks.reference";

    static final String LINE_SQL = "select sale_id, id, line_number, product_sku, quantity, unit_price, line_total "
            + "from sale_line where sale_id = any(?)";

    @State(Scope.Benchmark)
    public static class FpState {
        public HikariDataSource ds;
        public SessionFactory sessions;
        public TransactionTemplate tx;
        public JdbcClient jdbc;
        public String parentSql;
        public String pageSql;
        public int childChunk;
        public final ModelQueryConfig config = ModelQueryConfig.defaults();
        private final Reference[] references;
        private final ModelQuery<Sale, Long, SaleWithLines> parentFlat;
        private final ModelQuery<Sale, Long, SaleWithLines> parentWithoutChildren;
        private final ModelQuery<Sale, Long, SaleWithLines> parentWithLines;

        public FpState() {
            this(referenceSwitches(System.getProperty(REFERENCE_PROPERTY, "")));
        }

        FpState(Reference... references) {
            this(null, references);
        }

        FpState(Runnable observeMapping, Reference... references) {
            this.references = references;
            parentFlat = observeMapping == null ? FetchPlanQueries.PARENT_FLAT
                    : FetchPlanQueries.parentBuilder(observeMapping).build();
            parentWithoutChildren = observeMapping == null ? FetchPlanQueries.PARENT_PLAN_NO_CHILD
                    : FetchPlanQueries.parentWithoutChildren(observeMapping);
            parentWithLines = observeMapping == null ? FetchPlanQueries.PARENT_WITH_LINES
                    : FetchPlanQueries.parentWithLines(observeMapping);
        }

        @Setup
        public void setup() throws Exception {
            ds = BenchmarkDatabase.createDataSource(System.getProperty(BenchmarkDatabase.JDBC_URL), 10);
            BenchmarkDatabase.warmPool(ds, 10);
            StatementCapture capture = new StatementCapture();
            sessions = BenchmarkDatabase.createSessionFactory(ds, capture);
            tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
            jdbc = JdbcClient.create(ds);
            captureBaseline(capture);
            verifyRoutes();
        }

        void captureBaseline(StatementCapture capture) {
            try (EntityManager em = sessions.createEntityManager()) {
                em.getTransaction().begin();
                // The fixed baseline routes share these inputs on both sides of the comparison.
                var ex = ModelQueryExecutor.create(em, Sale.class, config);
                capture.clear();
                ex.list(FetchPlanQueries.PARENT_FLAT, Limit.unlimited());
                parentSql = capture.last();
                capture.clear();
                ex.list(FetchPlanQueries.PARENT_FLAT, Limit.of(100));
                pageSql = capture.last();

                capture.clear();
                List<SaleWithLines> viaPlan = ex.list(FetchPlanQueries.PARENT_WITH_LINES, Limit.unlimited());
                List<String> sql = new ArrayList<>(capture.captured());
                long childStatements = sql.stream().filter(s -> s.contains("sale_line")).count();
                childChunk = (int) Math.ceil(viaPlan.size() / (double) Math.max(1, childStatements));
                System.out.println("[fetchplan] plan statements=" + sql.size() + " child=" + childStatements
                        + " chunk=" + childChunk + " parents=" + viaPlan.size());
                sql.forEach(s -> System.out.println("[fetchplan] sql: " + s.substring(0, Math.min(400, s.length()))));
                em.getTransaction().commit();
            }
        }

        private void verifyRoutes() {
            // Verify the selected engine path against the fixed baselines before timing it.
            long planLines = lineCount(
                inTx(this, ex -> ex.list(FetchPlanQueries.PARENT_WITH_LINES, Limit.unlimited())));
            long handLines = lineCount(handComposed(this, Limit.unlimited()));
            long jdbcLines = lineCount(jdbcComposed(this, parentSql, Integer.MAX_VALUE));
            if (lineCount(jdbcLibraryShape(this, parentSql, Integer.MAX_VALUE)) != jdbcLines) {
                throw new IllegalStateException("library-shape JDBC disagrees");
            }
            System.out.println("[fetchplan] lines plan=" + planLines + " hand=" + handLines + " jdbc=" + jdbcLines);
            long entityLines = lineCount(jpaEntities(this, Integer.MAX_VALUE));
            long projLines = lineCount(jpaProjection(this, Integer.MAX_VALUE));
            System.out.println("[fetchplan] lines entities=" + entityLines + " projection=" + projLines);
            if (entityLines != jdbcLines || projLines != jdbcLines) {
                throw new IllegalStateException("plain JPA routes disagree");
            }
            if (planLines != handLines || planLines != jdbcLines || planLines == 0) {
                throw new IllegalStateException("routes disagree");
            }
            verifyPromotions();
        }

        /** page_p against plain SQL: the first 100 sales, some with promotions, each sale's by id. */
        void verifyPromotions() {
            var expected = jdbc.sql("select id, store_id, sale_time from sale order by id limit 100")
                    .query((rs, i) -> Map.entry(rs.getLong(1),
                            jdbc.sql("select id from promotion where store_id = ? and starts_at <= ? "
                                            + "and ends_at > ? order by id")
                                    .params(rs.getLong(2), rs.getTimestamp(3), rs.getTimestamp(3))
                                    .query(Long.class).list()))
                    .list();
            var actual = inTx(this, ex -> ex.list(PromotionQueries.SALES_WITH_PROMOTIONS, Limit.of(100))).stream()
                    .map(sale -> Map.entry(sale.id(), sale.promotions())).toList();
            long promotions = expected.stream().mapToLong(sale -> sale.getValue().size()).sum();
            System.out.println("[fetchplan] page_p sales=" + actual.size() + " promotions=" + promotions);
            if (expected.size() != 100 || promotions == 0 || !expected.equals(actual)) {
                throw new IllegalStateException("page_p disagrees with plain SQL");
            }
        }

        private <E> ModelQueryExecutor<E> executor(EntityManager em, Class<E> entity) {
            // Use the same construction path on both sides. An empty set enables every optimisation.
            return DifferentialHooks.reference(ModelQueryExecutor.create(em, entity, config), references);
        }

        @TearDown
        public void tearDown() {
            try {
                if (sessions != null) sessions.close();
            } finally {
                if (ds != null) ds.close();
            }
        }
    }

    static Reference[] referenceSwitches(String value) {
        var switches = EnumSet.noneOf(Reference.class);
        if (!value.isBlank()) {
            for (String name : value.split(",", -1)) {
                try {
                    switches.add(Reference.valueOf(name.strip()));
                } catch (IllegalArgumentException ex) {
                    throw new IllegalArgumentException("Unknown " + REFERENCE_PROPERTY + " switch '" + name.strip()
                            + "'. Valid names: " + Arrays.toString(Reference.values()), ex);
                }
            }
        }
        return switches.toArray(Reference[]::new);
    }

    static long lineCount(List<SaleWithLines> sales) {
        return sales.stream().mapToLong(s -> s.lines().size()).sum();
    }

    static <T> T inTx(FpState s, Function<ModelQueryExecutor<Sale>, T> work) {
        try (EntityManager em = s.sessions.createEntityManager()) {
            em.getTransaction().begin();
            try {
                T res = work.apply(s.executor(em, Sale.class));
                em.getTransaction().commit();
                return res;
            } catch (Throwable t) {
                if (em.getTransaction().isActive()) em.getTransaction().rollback();
                throw t;
            }
        }
    }

    /** Parent on the flat path, children on the flat path in the plan's chunks, grouped by hand. */
    static List<SaleWithLines> handComposed(FpState s, Limit limit) {
        try (EntityManager em = s.sessions.createEntityManager()) {
            em.getTransaction().begin();
            try {
                var sales = ModelQueryExecutor.create(em, Sale.class, s.config)
                        .list(FetchPlanQueries.PARENT_FLAT, limit);
                var lineEx = ModelQueryExecutor.create(em, SaleLine.class, s.config);
                Map<Long, List<LineModel>> bySale = new HashMap<>(sales.size() * 2);
                for (int from = 0; from < sales.size(); from += s.childChunk) {
                    List<Long> ids = sales.subList(from, Math.min(sales.size(), from + s.childChunk)).stream()
                            .map(SaleWithLines::id).toList();
                    ModelQuery<SaleLine, Long, KeyedLine> q = FetchPlanQueries.keyedLines(ids);
                    for (KeyedLine kl : lineEx.list(q, Limit.unlimited())) {
                        bySale.computeIfAbsent(kl.saleId(), k -> new ArrayList<>()).add(kl.line());
                    }
                }
                List<SaleWithLines> out = new ArrayList<>(sales.size());
                for (SaleWithLines sale : sales) {
                    out.add(sale.withLines(bySale.getOrDefault(sale.id(), List.of())));
                }
                em.getTransaction().commit();
                return out;
            } catch (Throwable t) {
                if (em.getTransaction().isActive()) em.getTransaction().rollback();
                throw t;
            }
        }
    }

    static final RowMapper<SaleWithLines> PARENT_MAPPER = (rs, n) -> new SaleWithLines(
            rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant(), SaleStatus.valueOf(rs.getString(4)),
            rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getString(8), rs.getLong(9),
            rs.getLong(10), rs.getLong(11), rs.getLong(12), List.of());

    /** Plain JDBC: the same parent SQL, then {@code sale_id = any(?)} per chunk, grouped by hand. */
    static List<SaleWithLines> jdbcComposed(FpState s, String sql, int limit) {
        return s.tx.execute(status -> {
            var spec = s.jdbc.sql(sql);
            if (sql.contains("?")) spec = spec.param(1, limit);
            List<SaleWithLines> sales = spec.query(PARENT_MAPPER).list();
            Map<Long, List<LineModel>> bySale = new HashMap<>(sales.size() * 2);
            for (int from = 0; from < sales.size(); from += s.childChunk) {
                Long[] ids = sales.subList(from, Math.min(sales.size(), from + s.childChunk)).stream()
                        .map(SaleWithLines::id).toArray(Long[]::new);
                s.jdbc.sql(LINE_SQL).param(1, ids).query(rs -> {
                    bySale.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new LineModel(
                            rs.getLong(2), rs.getInt(3), rs.getString(4), rs.getBigDecimal(5),
                            rs.getBigDecimal(6), rs.getBigDecimal(7)));
                });
            }
            List<SaleWithLines> out = new ArrayList<>(sales.size());
            for (SaleWithLines sale : sales) {
                out.add(sale.withLines(bySale.getOrDefault(sale.id(), List.of())));
            }
            return out;
        });
    }

    /** Plain JDBC sending the library's own child SQL shape: the left join to sale and one bind per key. */
    static List<SaleWithLines> jdbcLibraryShape(FpState s, String sql, int limit) {
        return s.tx.execute(status -> {
            var spec = s.jdbc.sql(sql);
            if (sql.contains("?")) spec = spec.param(1, limit);
            List<SaleWithLines> sales = spec.query(PARENT_MAPPER).list();
            Map<Long, List<LineModel>> bySale = new HashMap<>(sales.size() * 2);
            for (int from = 0; from < sales.size(); from += s.childChunk) {
                List<Object> ids = new ArrayList<>(sales.subList(from, Math.min(sales.size(), from + s.childChunk))
                        .stream().map(SaleWithLines::id).toList());
                String child = "select sl1_0.id,sl1_0.line_number,sl1_0.product_sku,sl1_0.quantity,sl1_0.unit_price,"
                        + "sl1_0.line_total,s1_0.id from sale_line sl1_0 left join sale s1_0 on s1_0.id=sl1_0.sale_id "
                        + "where s1_0.id in (" + String.join(",", java.util.Collections.nCopies(ids.size(), "?")) + ")";
                s.jdbc.sql(child).params(ids).query(rs -> {
                    bySale.computeIfAbsent(rs.getLong(7), k -> new ArrayList<>()).add(new LineModel(
                            rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getBigDecimal(4),
                            rs.getBigDecimal(5), rs.getBigDecimal(6)));
                });
            }
            List<SaleWithLines> out = new ArrayList<>(sales.size());
            for (SaleWithLines sale : sales) {
                out.add(sale.withLines(bySale.getOrDefault(sale.id(), List.of())));
            }
            return out;
        });
    }

    static <T> T inEm(FpState s, Function<EntityManager, T> work) {
        try (EntityManager em = s.sessions.createEntityManager()) {
            em.getTransaction().begin();
            try {
                T res = work.apply(em);
                em.getTransaction().commit();
                return res;
            } catch (Throwable t) {
                if (em.getTransaction().isActive()) em.getTransaction().rollback();
                throw t;
            }
        }
    }

    /**
     * Plain JPA with entities: one {@code left join fetch} of the lines (for a page, the page's ids first, since a
     * fetch join can't be paged in SQL); the eager to-ones load as Hibernate loads them. Copied to the models.
     */
    static List<SaleWithLines> jpaEntities(FpState s, int limit) {
        return inEm(s, em -> {
            List<Sale> sales;
            if (limit == Integer.MAX_VALUE) {
                sales = em.createQuery(
                        "select distinct s from Sale s left join fetch s.lines order by s.id", Sale.class)
                        .getResultList();
            } else {
                List<Long> ids = em.createQuery("select s.id from Sale s order by s.id", Long.class)
                        .setMaxResults(limit).getResultList();
                sales = em.createQuery("select distinct s from Sale s left join fetch s.lines where s.id in :ids "
                        + "order by s.id", Sale.class).setParameter("ids", ids).getResultList();
            }
            List<SaleWithLines> out = new ArrayList<>(sales.size());
            for (Sale e : sales) {
                List<LineModel> lines = new ArrayList<>(e.getLines().size());
                for (SaleLine l : e.getLines()) {
                    lines.add(new LineModel(l.getId(), l.getLineNumber(), l.getProductSku(), l.getQuantity(),
                            l.getUnitPrice(), l.getLineTotal()));
                }
                out.add(new SaleWithLines(e.getId(), e.getReceiptNumber(), e.getSaleTime(), e.getStatus(),
                        e.getTotalAmount(), e.getTaxAmount(), e.getDiscountAmount(), e.getNote(), e.getStore().getId(),
                        e.getTerminal().getId(), e.getCashier().getId(), e.getItemCount(), List.copyOf(lines)));
            }
            return out;
        });
    }

    /** Plain JPA by hand: a JPQL projection of the sales, then of their lines by {@code in :ids} per chunk, grouped. */
    static List<SaleWithLines> jpaProjection(FpState s, int limit) {
        return inEm(s, em -> {
            List<Object[]> rows = em.createQuery("select s.id, s.receiptNumber, s.saleTime, s.status, s.totalAmount, "
                    + "s.taxAmount, s.discountAmount, s.note, s.store.id, s.terminal.id, s.cashier.id, s.itemCount "
                    + "from Sale s order by s.id", Object[].class).setMaxResults(limit).getResultList();
            Map<Long, List<LineModel>> bySale = new HashMap<>(rows.size() * 2);
            for (int from = 0; from < rows.size(); from += s.childChunk) {
                List<Long> ids = rows.subList(from, Math.min(rows.size(), from + s.childChunk)).stream()
                        .map(r -> (Long) r[0]).toList();
                for (Object[] l : em.createQuery("select l.sale.id, l.id, l.lineNumber, l.productSku, l.quantity, "
                        + "l.unitPrice, l.lineTotal from SaleLine l where l.sale.id in :ids", Object[].class)
                        .setParameter("ids", ids).getResultList()) {
                    bySale.computeIfAbsent((Long) l[0], k -> new ArrayList<>()).add(new LineModel((Long) l[1],
                            (Integer) l[2], (String) l[3], (BigDecimal) l[4], (BigDecimal) l[5], (BigDecimal) l[6]));
                }
            }
            List<SaleWithLines> out = new ArrayList<>(rows.size());
            for (Object[] r : rows) {
                Long id = (Long) r[0];
                out.add(new SaleWithLines(id, (String) r[1], (java.time.Instant) r[2], (SaleStatus) r[3],
                        (BigDecimal) r[4], (BigDecimal) r[5], (BigDecimal) r[6], (String) r[7], (Long) r[8],
                        (Long) r[9], (Long) r[10], (Long) r[11], List.copyOf(bySale.getOrDefault(id, List.of()))));
            }
            return out;
        });
    }

    // ---- all 86,000 sales

    @Benchmark
    public List<SaleWithLines> full_a_jdbcParentAndLines(FpState s) {
        return jdbcComposed(s, s.parentSql, Integer.MAX_VALUE);
    }

    @Benchmark
    public List<SaleWithLines> full_b_parentOnlyNoPlan(FpState s) {
        return inTx(s, ex -> ex.list(s.parentFlat, Limit.unlimited()));
    }

    @Benchmark
    public List<SaleWithLines> full_c_parentPlanNoChild(FpState s) {
        return inTx(s, ex -> ex.list(s.parentWithoutChildren, Limit.unlimited()));
    }

    @Benchmark
    public List<SaleWithLines> full_d_planWithLines(FpState s) {
        return inTx(s, ex -> ex.list(s.parentWithLines, Limit.unlimited()));
    }

    @Benchmark
    public List<SaleWithLines> full_e_handComposedFlat(FpState s) {
        return handComposed(s, Limit.unlimited());
    }

    @Benchmark
    public List<SaleWithLines> full_f_jdbcLibraryShape(FpState s) {
        return jdbcLibraryShape(s, s.parentSql, Integer.MAX_VALUE);
    }

    @Benchmark
    public List<SaleWithLines> full_g_jpaEntitiesJoinFetch(FpState s) {
        return jpaEntities(s, Integer.MAX_VALUE);
    }

    @Benchmark
    public List<SaleWithLines> full_h_jpaProjectionTwoQueries(FpState s) {
        return jpaProjection(s, Integer.MAX_VALUE);
    }

    // ---- a 100-row page

    @Benchmark
    public List<SaleWithLines> page_f_jdbcLibraryShape(FpState s) {
        return jdbcLibraryShape(s, s.pageSql, 100);
    }

    @Benchmark
    public List<SaleWithLines> page_a_jdbcParentAndLines(FpState s) {
        return jdbcComposed(s, s.pageSql, 100);
    }

    @Benchmark
    public List<SaleWithLines> page_b_parentOnlyNoPlan(FpState s) {
        return inTx(s, ex -> ex.list(s.parentFlat, Limit.of(100)));
    }

    @Benchmark
    public List<SaleWithLines> page_d_planWithLines(FpState s) {
        return inTx(s, ex -> ex.list(s.parentWithLines, Limit.of(100)));
    }

    @Benchmark
    public List<SaleWithLines> page_e_handComposedFlat(FpState s) {
        return handComposed(s, Limit.of(100));
    }

    @Benchmark
    public List<SaleWithLines> page_g_jpaEntitiesJoinFetch(FpState s) {
        return jpaEntities(s, 100);
    }

    @Benchmark
    public List<SaleWithLines> page_h_jpaProjectionTwoQueries(FpState s) {
        return jpaProjection(s, 100);
    }

    /** Informational (R-QA-17): correlated children, no speed claim and no reference switch. */
    @Benchmark
    public List<SaleOffers> page_p_salesWithPromotions(FpState s) {
        return inTx(s, ex -> ex.list(PromotionQueries.SALES_WITH_PROMOTIONS, Limit.of(100)));
    }
}
