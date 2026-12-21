package com.rey.modelquery.tck.benchmarks.startup;

import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import jakarta.persistence.EntityManager;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;

final class StartupWorkload implements AutoCloseable {
    private final int n;
    private final boolean validate;
    private final LongSupplier clock;
    private final int initialBuilds;
    long first;
    long warm;
    long construction;
    private SessionFactory factory;
    private EntityManager em;

    StartupWorkload(int n, boolean validate, LongSupplier clock) {
        this.n = n;
        this.validate = validate;
        this.clock = clock;
        initialBuilds = StartupModels.builds();
    }

    void open(String url) throws Exception {
        var config = new Configuration();
        StartupModels.ENTITIES.forEach(config::addAnnotatedClass);
        config.setProperty("hibernate.connection.url", url);
        config.setProperty("hibernate.connection.username", "test");
        config.setProperty("hibernate.connection.password", "test");
        config.setProperty("hibernate.hbm2ddl.auto", "create-drop");
        factory = config.buildSessionFactory();
        em = factory.createEntityManager();
        em.getTransaction().begin();
        var region = new StartupModels.Region();
        region.id = 1L;
        region.label = "North";
        em.persist(region);
        var store = new StartupModels.Store();
        store.id = 1L;
        store.region = region;
        store.label = "Shop";
        em.persist(store);
        for (long id = 1; id <= 24; id++) {
            for (var root : StartupModels.ROOTS) {
                var row = root.getConstructor().newInstance();
                root.getField("id").set(row, id);
                root.getField("label").set(row, "Sale " + id);
                root.getField("store").set(row, store);
                em.persist(row);
            }
            var item = new StartupModels.Item();
            item.id = id;
            item.parentId = id;
            item.label = "Item " + id;
            em.persist(item);
        }
        em.getTransaction().commit();
        em.clear();
    }

    private static final class WarmAccess {}

    void pair() {
        checkBuilds(0);
        long start = clock.getAsLong();
        var executors = new HashMap<Class<?>, ModelQueryExecutor<?>>();
        var definitions = firstPass(executors, start);
        if (validate) {
            new WarmAccess();
        }
        long between = clock.getAsLong();
        execute(executors, definitions);
        long end = clock.getAsLong();
        checkBuilds(1);
        first = between - start;
        warm = end - between;
        java.lang.ref.Reference.reachabilityFence(definitions);
    }

    private List<ModelQuery<?, ?, ?>> firstPass(Map<Class<?>, ModelQueryExecutor<?>> executors, long start) {
        var config = ModelQueryConfig.defaults();
        for (var root : StartupModels.ROOTS.subList(0, Math.min(n / 10, StartupModels.ROOTS.size()))) {
            executors.put(root, ModelQueryExecutor.create(em, root, config));
        }
        construction = clock.getAsLong() - start;
        var definitions = StartupModels.build(n);
        execute(executors, definitions);
        return definitions;
    }

    private void execute(Map<Class<?>, ModelQueryExecutor<?>> executors, List<ModelQuery<?, ?, ?>> definitions) {
        em.getTransaction().begin();
        try {
            for (int i = 0; i < definitions.size(); i++) {
                page(executors, definitions.get(i), i % 10);
            }
            em.getTransaction().commit();
        } finally {
            if (em.getTransaction().isActive()) {
                em.getTransaction().rollback();
            }
            em.clear();
        }
    }

    @SuppressWarnings("unchecked") // The map is keyed by the executor's entity class.
    private <E, M> void page(Map<Class<?>, ModelQueryExecutor<?>> executors, ModelQuery<E, ?, M> definition, int slot) {
        var executor = (ModelQueryExecutor<E>) executors.get(definition.rootEntity());
        var page = executor.page(definition, StartupModels.PAGE, StartupModels.COUNT);
        checkPage(page.content().size(), page.total().orElseThrow(), slot);
        if (validate) {
            for (var row : page.content()) {
                checkPath(row, slot);
            }
        }
    }

    static void checkPage(int size, long total, int slot) {
        if (size != 10 || total != (slot == 6 || slot == 7 ? 18 : 24)) {
            throw new IllegalStateException("Incomplete startup page at slot " + slot);
        }
    }

    static void checkPath(Object row, int slot) {
        try {
            if (slot == 1 || slot == 2) {
                var store = (Optional<?>) row.getClass().getMethod("store").invoke(row);
                if (store.isEmpty() || slot == 2 && ((LocatedBranch) store.get()).region().isEmpty()) {
                    throw new IllegalStateException("Missing seeded join");
                }
            } else if (slot == 3 || slot == 4) {
                var items = (List<?>) row.getClass().getMethod("items").invoke(row);
                if (items.size() != 1) {
                    throw new IllegalStateException("Missing seeded child");
                }
                var id = (Long) row.getClass().getMethod("id").invoke(row);
                if (!new Line(id, "Item " + id).equals(items.get(0))) {
                    throw new IllegalStateException("Mismatched seeded child");
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unresolved startup path at slot " + slot, e);
        }
    }

    @Override
    public void close() {
        try {
            em.close();
        } finally {
            factory.close();
        }
    }

    private void checkBuilds(int expected) {
        if (StartupModels.builds() - initialBuilds != expected) {
            throw new IllegalStateException("Definitions built outside first pass");
        }
    }
}
