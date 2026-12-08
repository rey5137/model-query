package com.rey.modelquery.tck.differential;

import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.Slice;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

/** Test-only planting of an adjacent page's hasNext on the inline-count leg. */
final class WrongPageHasNextExecutor {
    private WrongPageHasNextExecutor() {}

    @SuppressWarnings("unchecked")
    static <E> ModelQueryExecutor<E> wrap(ModelQueryExecutor<E> delegate, Runnable planted) {
        return (ModelQueryExecutor<E>) Proxy.newProxyInstance(ModelQueryExecutor.class.getClassLoader(),
                new Class<?>[] {ModelQueryExecutor.class}, (proxy, method, args) -> {
                    Object result;
                    try {
                        result = method.invoke(delegate, args);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                    if (method.getName().equals("page") && args.length == 3 && args[1] instanceof PageSpec
                            && args[2] == CountMode.INLINE_COUNT) {
                        var slice = (Slice<?>) result;
                        long adjacent = slice.pageNumber() > 0 ? slice.pageNumber() - 1L : 1L;
                        // The total gives the adjacent flag without extra SQL or callback observations.
                        boolean hasNext = (adjacent + 1) * slice.pageSize() < slice.total().orElseThrow();
                        planted.run();
                        return new Slice<>(slice.content(), slice.pageNumber(), slice.pageSize(), hasNext,
                                slice.total());
                    }
                    return result;
                });
    }
}
