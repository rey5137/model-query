package com.rey.modelquery.tck.differential;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;

/** Observes mapper dispatch at query execution and can corrupt only direct mapper inputs. */
final class TupleFault {
    private final boolean planted;
    private final java.util.ArrayList<String> dispatches = new java.util.ArrayList<>();
    private final java.util.ArrayList<Boolean> streamed = new java.util.ArrayList<>();

    TupleFault(boolean planted) { this.planted = planted; }

    void clear() { dispatches.clear(); streamed.clear(); }

    void streamPath(boolean reference) {
        if (streamed.isEmpty() || streamed.stream().anyMatch(value -> value != reference)) {
            throw new AssertionError("unexpected stream mapping: reference=" + reference + " observed=" + streamed);
        }
    }

    boolean fallback(String expected) {
        if (dispatches.isEmpty()) throw new AssertionError("no mapper dispatch observed");
        if (!dispatches.get(0).equals(expected)) {
            throw new AssertionError("expected " + expected + " but observed " + dispatches);
        }
        return expected.equals("mapAll") || expected.equals("exportByOffset");
    }

    EntityManager wrap(EntityManager target) {
        return (EntityManager) Proxy.newProxyInstance(EntityManager.class.getClassLoader(),
                new Class<?>[] {EntityManager.class}, (proxy, method, args) -> {
                    Object result = invoke(target, method, args);
                    if (result instanceof TypedQuery<?> query && method.getName().equals("createQuery")) {
                        return wrap(query);
                    }
                    return result;
                });
    }

    private TypedQuery<?> wrap(TypedQuery<?> target) {
        return (TypedQuery<?>) Proxy.newProxyInstance(TypedQuery.class.getClassLoader(),
                new Class<?>[] {TypedQuery.class}, (proxy, method, args) -> {
                    String dispatch = null;
                    if (method.getName().equals("getResultList") || method.getName().equals("getResultStream")) {
                        dispatch = StackWalker.getInstance().walk(frames -> frames
                                .filter(frame -> frame.getClassName().equals(
                                        "com.rey.modelquery.jpa.DefaultModelQueryExecutor"))
                                .map(StackWalker.StackFrame::getMethodName)
                                .filter(name -> name.equals("mapFlat") || name.equals("mapFetch")
                                        || name.equals("mapAll") || name.equals("stream")
                                        || name.equals("exportByOffset"))
                                .findFirst().orElse(null));
                        if (dispatch != null) dispatches.add(dispatch);
                    }
                    Object result = invoke(target, method, args);
                    if (result == target) return proxy;
                    if (method.getName().equals("getResultStream") && result instanceof java.util.stream.Stream<?> s) {
                        return s.map(value -> value instanceof Tuple tuple ? observeStream(tuple) : value);
                    }
                    if (planted && ("mapFlat".equals(dispatch) || "mapFetch".equals(dispatch))
                            && result instanceof List<?> list) {
                        return list.stream().map(value -> value instanceof Tuple tuple ? shift(tuple) : value).toList();
                    }
                    return result;
                });
    }

    private Tuple observeStream(Tuple target) {
        return (Tuple) Proxy.newProxyInstance(Tuple.class.getClassLoader(), new Class<?>[] {Tuple.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("get")) {
                        boolean retained = StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                                frame.getClassName().equals("com.rey.modelquery.jpa.DefaultModelQueryExecutor")
                                        && frame.getMethodName().startsWith("lambda$streamInCall$")));
                        streamed.add(retained);
                    }
                    return invoke(target, method, args);
                });
    }

    private static Tuple shift(Tuple target) {
        var elements = target.getElements();
        if (elements.size() < 3) return target;
        String source = elements.get(1).getAlias();
        String destination = elements.get(2).getAlias();
        return (Tuple) Proxy.newProxyInstance(Tuple.class.getClassLoader(), new Class<?>[] {Tuple.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("get") && args != null && args.length == 1
                            && source.equals(args[0])) {
                        return target.get(destination);
                    }
                    return invoke(target, method, args);
                });
    }

    private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }
}
