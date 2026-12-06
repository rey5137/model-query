package com.rey.modelquery.jpa;

import com.rey.modelquery.jpa.spi.ProviderSupport;
import com.rey.modelquery.jpa.vendor.ResolvedVendor;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Optional;

/** Installs a provider decorator on this executor only, for the differential fault test. */
public final class CountFaultHooks {
    private CountFaultHooks() {}

    public static void countRows(ModelQueryExecutor<?> executor, CriteriaBuilder builder) {
        try {
            var field = DefaultModelQueryExecutor.class.getDeclaredField("vendor");
            field.setAccessible(true);
            var original = (ResolvedVendor) field.get(executor);
            var delegate = original.providerSupport().orElseThrow();
            var provider = (ProviderSupport) Proxy.newProxyInstance(ProviderSupport.class.getClassLoader(),
                    new Class<?>[] {ProviderSupport.class}, (proxy, method, args) -> {
                        if (method.getName().equals("countQuery")) {
                            return Optional.of(rowsQuery((CriteriaQuery<?>) args[0], builder));
                        }
                        try {
                            return method.invoke(delegate, args);
                        } catch (InvocationTargetException failure) {
                            throw failure.getCause();
                        }
                    });
            var constructor = ResolvedVendor.class.getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            field.set(executor, constructor.newInstance(original.profile(), provider, original.detectedVendor(),
                    original.source(), "planted count fault"));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static CriteriaQuery<Long> rowsQuery(CriteriaQuery<?> query, CriteriaBuilder builder) {
        var count = builder.createQuery(Long.class);
        var root = count.from(query.getRoots().iterator().next().getJavaType());
        return count.select(builder.count(root));
    }
}
