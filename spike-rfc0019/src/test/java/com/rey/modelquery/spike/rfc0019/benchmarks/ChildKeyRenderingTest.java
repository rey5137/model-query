package com.rey.modelquery.spike.rfc0019.benchmarks;

import com.rey.modelquery.spike.rfc0019.PosEntities.SaleLine;
import com.rey.modelquery.spike.rfc0019.benchmarks.BenchmarkDatabase.StatementCapture;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.ParameterExpression;
import jakarta.persistence.criteria.Root;
import java.nio.file.Files;
import java.util.Map;
import java.util.function.BiFunction;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** How Hibernate renders candidate child-key shapes built through the portable Criteria API only. */
class ChildKeyRenderingTest {

    @BeforeAll
    static void init() throws Exception {
        BenchmarkDatabase.startContainers();
    }

    @AfterAll
    static void cleanup() {
        BenchmarkDatabase.stopContainers();
    }

    @Test
    void render() throws Exception {
        StringBuilder report = new StringBuilder("hibernate " + org.hibernate.Version.getVersionString() + "\n");
        var ds = BenchmarkDatabase.createDataSource(BenchmarkDatabase.pgJdbcUrl(), BenchmarkDatabase.pgUsername(),
                BenchmarkDatabase.pgPassword(), 2);
        StatementCapture capture = new StatementCapture();
        try (SessionFactory sf = BenchmarkDatabase.createSessionFactory(ds, Map.of(), capture)) {
            Long[] ids = {1L, 2L, 3L};
            // a: explicit left join, filter on the join's id (today's shape)
            run(report, sf, capture, "a explicit left join, join.id in", (cb, r) -> {
                Join<SaleLine, ?> j = r.join("sale", JoinType.LEFT);
                return new Expression<?>[] {j.get("id"), j.get("id").in((Object[]) ids)};
            }, null);
            // b: implicit path root.sale.id, no join
            run(report, sf, capture, "b implicit path r.sale.id in", (cb, r) -> {
                var p = r.get("sale").get("id");
                return new Expression<?>[] {p, p.in((Object[]) ids)};
            }, null);
            // c: implicit path with array_contains(param, path)
            run(report, sf, capture, "c array_contains(:ids, r.sale.id)", (cb, r) -> {
                var p = r.get("sale").<Long>get("id");
                ParameterExpression<Long[]> arr = cb.parameter(Long[].class, "ids");
                return new Expression<?>[] {p, cb.isTrue(cb.function("array_contains", Boolean.class, arr, p))};
            }, ids);
            // d: implicit path with array_includes / any-style alternatives
            run(report, sf, capture, "d array_position(:ids, r.sale.id) is not null", (cb, r) -> {
                var p = r.get("sale").<Long>get("id");
                ParameterExpression<Long[]> arr = cb.parameter(Long[].class, "ids");
                return new Expression<?>[] {p, cb.isNotNull(cb.function("array_position", Integer.class, arr, p))};
            }, ids);
        }
        var out = java.nio.file.Path.of(System.getProperty("spike.out.dir", "target"))
                .resolve("child-key-rendering-" + org.hibernate.Version.getVersionString() + ".txt");
        Files.writeString(out, report);
        System.out.println("[render] wrote " + out.toAbsolutePath());
    }

    static void run(StringBuilder report, SessionFactory sf, StatementCapture capture, String label,
            BiFunction<CriteriaBuilder, Root<SaleLine>, Expression<?>[]> shape, Long[] arrayParam) {
        report.append("==== ").append(label).append('\n');
        try (EntityManager em = sf.createEntityManager()) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaQuery<Tuple> q = cb.createTupleQuery();
            Root<SaleLine> r = q.from(SaleLine.class);
            Expression<?>[] e = shape.apply(cb, r);
            q.multiselect(r.get("id"), e[0]).where((jakarta.persistence.criteria.Predicate) e[1]);
            capture.clear();
            var tq = em.createQuery(q);
            if (arrayParam != null) tq.setParameter("ids", arrayParam);
            int rows = tq.getResultList().size();
            report.append(capture.last()).append("\nrows=").append(rows).append("\n\n");
        } catch (RuntimeException ex) {
            report.append("FAILED: ").append(ex).append("\n\n");
        }
    }
}
