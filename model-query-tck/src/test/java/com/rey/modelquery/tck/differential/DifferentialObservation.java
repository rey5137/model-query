package com.rey.modelquery.tck.differential;

import java.lang.reflect.Array;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.temporal.TemporalAccessor;
import java.time.temporal.TemporalAmount;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.listener.MethodExecutionContext;
import net.ttddyy.dsproxy.listener.MethodExecutionListener;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;

/** One cold leg's observable contract, including partial progress when a call throws. */
final class DifferentialObservation implements AutoCloseable {
    private static final Pattern MQ = Pattern.compile("MQ\\d{4}");
    record Value(String type, Object value) {}
    record Failure(String type, String code, String sqlStateClass, boolean afterStatement) {}
    record Snapshot(Map<String, Value> values, Failure failure, Set<String> warnings,
            int maxRowsPerStatement, int maxRowsPerPage) {}
    record Tie(Value key, Map<Value, Long> bag) {}

    private final Map<String, Value> values = new LinkedHashMap<>();
    private final Map<Object, Integer> reads = new IdentityHashMap<>();
    private final Set<String> warnings = new LinkedHashSet<>();
    private final Thread owner = Thread.currentThread();
    private final Logger logger = Logger.getLogger("com.rey.modelquery.jpa.DefaultModelQueryExecutor");
    private final Handler handler = new Handler() {
        @Override public void publish(LogRecord record) {
            if (Thread.currentThread() == owner && record.getLevel().intValue() >= 900) {
                var matcher = MQ.matcher(record.getMessage());
                while (matcher.find()) {
                    warnings.add(matcher.group());
                }
            }
        }
        @Override public void flush() {}
        @Override public void close() {}
    };
    private boolean statement;
    private int pageReads;
    private int maxPageReads;
    private boolean pageOpen;
    private Failure failure;

    DifferentialObservation() {
        logger.addHandler(handler);
    }

    DataSource dataSource(DataSource source) {
        return dataSource(source, () -> this);
    }

    static DataSource dataSource(DataSource source, Supplier<DifferentialObservation> current) {
        return ProxyDataSourceBuilder.create(source).proxyResultSet().methodListener(new MethodExecutionListener() {
            @Override public void beforeMethod(MethodExecutionContext context) {
                var observation = current.get();
                if (observation != null && context.getTarget() instanceof Statement
                        && context.getMethod().getName().startsWith("execute")) {
                    observation.statement = true;
                }
            }

            @Override public void afterMethod(MethodExecutionContext context) {
                var observation = current.get();
                if (observation != null && context.getTarget() instanceof ResultSet
                        && context.getMethod().getName().equals("next")
                        && Boolean.TRUE.equals(context.getResult())) {
                    observation.reads.merge(context.getTarget(), 1, Integer::sum);
                    if (observation.pageOpen) {
                        observation.pageReads++;
                    }
                }
            }
        }).build();
    }

    void resetReads() {
        // Factory boot reads JDBC metadata; only the call under comparison belongs to this leg.
        reads.clear();
        statement = false;
        pageReads = 0;
        maxPageReads = 0;
        pageOpen = false;
    }

    void beginPage() {
        if (pageOpen) {
            throw new IllegalStateException("a page observation is already open");
        }
        pageReads = 0;
        pageOpen = true;
    }

    void endPage() {
        maxPageReads = Math.max(maxPageReads, pageReads);
        pageOpen = false;
    }

    void value(String name, Object value) {
        if (values.putIfAbsent(name, exact(value)) != null) {
            throw new IllegalStateException("duplicate observation " + name);
        }
    }

    <T> void rows(String name, List<T> rows, Function<T, ?> tieKey) {
        if (tieKey == null) {
            value(name, rows);
            return;
        }
        var groups = new ArrayList<Tie>();
        for (T row : rows) {
            Value key = exact(tieKey.apply(row));
            if (groups.isEmpty() || !groups.get(groups.size() - 1).key().equals(key)) {
                groups.add(new Tie(key, new LinkedHashMap<>()));
            }
            groups.get(groups.size() - 1).bag().merge(exact(row), 1L, Long::sum);
        }
        value(name, groups);
    }

    void failed(Throwable thrown) {
        String code = null;
        String state = null;
        Throwable current = thrown;
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        while (current != null && seen.add(current)) {
            var matcher = MQ.matcher(String.valueOf(current.getMessage()));
            if (code == null && matcher.find()) {
                code = matcher.group();
            }
            if (state == null && current instanceof SQLException sql && sql.getSQLState() != null) {
                state = sql.getSQLState().substring(0, Math.min(2, sql.getSQLState().length()));
            }
            current = current.getCause();
        }
        failure = new Failure(thrown.getClass().getName(), code, state, statement);
    }

    Snapshot snapshot() {
        return new Snapshot(Map.copyOf(values), failure, Set.copyOf(warnings),
                reads.values().stream().mapToInt(Integer::intValue).max().orElse(0),
                Math.max(maxPageReads, pageReads));
    }

    static Value exact(Object object) {
        return exact(object, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static Value exact(Object object, Set<Object> stack) {
        if (object == null) {
            return new Value("null", "null");
        }
        Class<?> type = object.getClass();
        if (object instanceof BigDecimal decimal) {
            return new Value(type.getName(), List.of(decimal.unscaledValue(), decimal.scale()));
        }
        if (object instanceof java.util.Date date) {
            return new Value(type.getName(), object instanceof java.sql.Timestamp timestamp
                    ? List.of(timestamp.getTime(), timestamp.getNanos()) : date.getTime());
        }
        if (object instanceof Number || object instanceof String || object instanceof Boolean
                || object instanceof Character || object instanceof Enum<?> || object instanceof TemporalAccessor
                || object instanceof TemporalAmount || object instanceof java.time.ZoneId
                || object instanceof java.util.UUID || object instanceof java.net.URI
                || object instanceof java.util.Locale || object instanceof java.util.Currency) {
            return new Value(type.getName(), object);
        }
        if (!stack.add(object)) {
            throw new IllegalStateException("cyclic model in differential observation: " + type.getName());
        }
        try {
            if (object instanceof Optional<?> optional) {
                return new Value(type.getName(), optional.isPresent()
                        ? List.of(exact(optional.get(), stack)) : List.of());
            }
            if (object instanceof OptionalInt optional) {
                return new Value(type.getName(), optional.isPresent() ? List.of(optional.getAsInt()) : List.of());
            }
            if (object instanceof OptionalLong optional) {
                return new Value(type.getName(), optional.isPresent() ? List.of(optional.getAsLong()) : List.of());
            }
            if (object instanceof OptionalDouble optional) {
                return new Value(type.getName(), optional.isPresent() ? List.of(optional.getAsDouble()) : List.of());
            }
            if (object instanceof Map<?, ?> map) {
                var entries = new LinkedHashMap<Value, Value>();
                map.forEach((key, value) -> entries.put(exact(key, stack), exact(value, stack)));
                return new Value(type.getName(), entries);
            }
            if (object instanceof Iterable<?> iterable) {
                var entries = new ArrayList<Value>();
                iterable.forEach(value -> entries.add(exact(value, stack)));
                return new Value(type.getName(),
                        object instanceof Set<?> ? new LinkedHashSet<>(entries) : entries);
            }
            if (type.isArray()) {
                var entries = new ArrayList<Value>();
                for (int i = 0; i < Array.getLength(object); i++) {
                    entries.add(exact(Array.get(object, i), stack));
                }
                return new Value(type.getName(), entries);
            }
            var fields = new LinkedHashMap<String, Value>();
            for (Class<?> at = type; at != Object.class && at != Record.class; at = at.getSuperclass()) {
                if (at.getPackageName().startsWith("java.")) {
                    throw new IllegalArgumentException("unsupported JDK value in differential observation: "
                            + at.getName());
                }
                for (var field : at.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                        field.setAccessible(true);
                        fields.put(at.getName() + "." + field.getName(), exact(field.get(object), stack));
                    }
                }
            }
            return new Value(type.getName(), fields);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("cannot observe " + type.getName(), failure);
        } finally {
            stack.remove(object);
        }
    }

    @Override public void close() {
        logger.removeHandler(handler);
    }
}
