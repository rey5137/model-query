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
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.MethodExecutionContext;
import net.ttddyy.dsproxy.listener.MethodExecutionListener;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;

/** One cold leg's observable contract, including partial progress when a call throws. */
final class DifferentialObservation implements AutoCloseable {
    private static final Pattern MQ = Pattern.compile("MQ\\d{4}");
    record Value(String type, Object value) {}
    record Failure(String type, String code, String sqlStateClass, boolean afterStatement) {}
    record Snapshot(Map<String, Value> values, Failure failure, Set<String> warnings,
            int maxRowsPerStatement, int maxRowsPerPage, List<Violation> violations) {
        Snapshot(Map<String, Value> values, Failure failure, Set<String> warnings,
                int maxRowsPerStatement, int maxRowsPerPage) {
            this(values, failure, warnings, maxRowsPerStatement, maxRowsPerPage, List.of());
        }
    }
    record Violation(String field, String bound, int actual) {}
    record Tie(Value key, Map<Value, Long> bag) {}

    private static final class StatementRead {
        final String sql;
        final String kind;
        final int bound;
        String details = "";
        String childRole;
        int rows;

        StatementRead(String sql, String kind, int bound) {
            this.sql = sql;
            this.kind = kind;
            this.bound = bound;
        }
    }

    private final Map<String, Value> values = new LinkedHashMap<>();
    private final Map<Object, StatementRead> statements = new IdentityHashMap<>();
    private final List<StatementRead> reads = new ArrayList<>();
    private final List<Violation> pageViolations = new ArrayList<>();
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
    private int dataBound = Integer.MAX_VALUE;
    private int groupBound = Integer.MAX_VALUE;
    private int keyBatchBound = Integer.MAX_VALUE;
    private int pageBound = Integer.MAX_VALUE;
    private record ChildBound(List<String> columns, String parentTable, Map<List<Object>, Integer> counts,
            int keyLimit) {}
    private final Map<String, ChildBound> childBounds = new LinkedHashMap<>();
    private Set<List<Object>> pageKeys;
    private final Map<String, Integer> pageChildReads = new LinkedHashMap<>();
    private final Map<String, Integer> pageChildBounds = new LinkedHashMap<>();
    private Failure failure;

    DifferentialObservation() {
        logger.addHandler(handler);
    }

    DataSource dataSource(DataSource source) {
        return dataSource(source, () -> this);
    }

    static DataSource dataSource(DataSource source, Supplier<DifferentialObservation> current) {
        return ProxyDataSourceBuilder.create(source).proxyResultSet().listener(new QueryExecutionListener() {
            @Override public void beforeQuery(ExecutionInfo execution, List<QueryInfo> queries) {
                var observation = current.get();
                if (observation != null && !queries.isEmpty()) {
                    observation.query(execution.getStatement(), queries.get(0));
                }
            }
            @Override public void afterQuery(ExecutionInfo execution, List<QueryInfo> queries) {}
        }).methodListener(new MethodExecutionListener() {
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
                    StatementRead read;
                    try {
                        read = observation.statements.get(((ResultSet) context.getTarget()).getStatement());
                    } catch (SQLException failure) {
                        throw new IllegalStateException("cannot identify observed statement", failure);
                    }
                    if (read == null) {
                        throw new IllegalStateException("result set has no classified statement");
                    }
                    read.rows++;
                    if (observation.pageOpen && !read.kind.equals("aggregate")) {
                        observation.pageReads++;
                        if (read.childRole != null) observation.pageChildReads.merge(read.childRole, 1, Integer::sum);
                    }
                }
            }
        }).build();
    }

    void resetReads() {
        // Factory boot reads JDBC metadata; only the call under comparison belongs to this leg.
        reads.clear();
        statements.clear();
        pageViolations.clear();
        statement = false;
        pageReads = 0;
        maxPageReads = 0;
        pageOpen = false;
    }

    void bounds(int data, int groups) {
        bounds(data, groups, Integer.MAX_VALUE);
    }

    void bounds(int data, int groups, int keyBatch) {
        if (data < 0 || groups < 0 || keyBatch < 0) {
            throw new IllegalArgumentException("negative row bound");
        }
        dataBound = data;
        groupBound = groups;
        keyBatchBound = keyBatch;
    }

    void childBound(String sqlFragment, Map<Long, Integer> counts, int keyLimit) {
        String parent = sqlFragment.startsWith("join diff_order_") ? "diff_order" : null;
        childBound(sqlFragment, counts, keyLimit, parent);
    }

    void childBound(String sqlFragment, Map<Long, Integer> counts, int keyLimit, String parentTable) {
        if (keyLimit < 1) throw new IllegalArgumentException("invalid child key limit");
        String column = sqlFragment.endsWith("diff_order") ? "customer_id" : "order_id";
        var keys = new LinkedHashMap<List<Object>, Integer>();
        counts.forEach((key, count) -> keys.put(List.of(key), count));
        childBounds.put(sqlFragment.toLowerCase(java.util.Locale.ROOT),
                new ChildBound(List.of(column), parentTable, keys, keyLimit));
    }

    void childBound(String sqlFragment, List<String> columns, Map<List<Object>, Integer> counts, int keyLimit) {
        if (keyLimit < 1) throw new IllegalArgumentException("invalid child key limit");
        childBounds.put(sqlFragment.toLowerCase(java.util.Locale.ROOT),
                new ChildBound(columns, null, counts, keyLimit));
    }

    private void query(Statement statement, QueryInfo query) {
        String sql = query.getQuery();
        String lower = sql.toLowerCase(java.util.Locale.ROOT);
        boolean aggregate = lower.matches("(?s)^\\s*select\\s+(distinct\\s+)?(count|sum|avg|min|max)\\s*\\(.*")
                && !lower.matches("(?s).*\\bover\\s*\\(.*") && !topLevelGroupBy(lower);
        boolean groups = !aggregate && topLevelGroupBy(lower)
                && !lower.matches("(?s).*\\b(fetch|limit|offset)\\b.*");
        boolean keyBatch = !aggregate && !groups && keyBatchBound != Integer.MAX_VALUE
                && lower.matches("(?s).*\\bin\\s*\\(.*");
        var child = childBounds.entrySet().stream().filter(entry -> lower.contains(entry.getKey())).findFirst();
        String kind = aggregate ? "aggregate" : groups ? "group rows" : child.isPresent() ? "child rows"
                : keyBatch ? "key batch" : "data";
        int bound = aggregate ? 1 : groups ? groupBound : keyBatch ? Math.min(dataBound, keyBatchBound) : dataBound;
        Set<List<Object>> keys = Set.of();
        int keyCount = 0;
        int keyLimit = 0;
        if (child.isPresent()) {
            var config = child.get().getValue();
            List<String> keyColumns = config.columns();
            if (config.parentTable() != null) {
                var parent = Pattern.compile("(?i)\\b(?:from|join)\\s+" + Pattern.quote(config.parentTable())
                        + "\\s+([a-zA-Z0-9_]+)").matcher(sql);
                if (!parent.find()) throw new IllegalStateException("missing joined parent: " + sql);
                keyColumns = List.of(parent.group(1) + ".id");
            }
            String columns = keyColumns.stream()
                    .map(column -> "(?:[a-zA-Z0-9_]+\\.)?" + Pattern.quote(column))
                    .collect(java.util.stream.Collectors.joining("\\s*,\\s*"));
            String left = config.columns().size() == 1 ? columns : "\\(\\s*" + columns + "\\s*\\)";
            String tuple = config.columns().size() == 1 ? "\\?" : "\\(\\s*"
                    + java.util.Collections.nCopies(config.columns().size(), "\\?").stream()
                            .collect(java.util.stream.Collectors.joining("\\s*,\\s*")) + "\\s*\\)";
            var match = Pattern.compile("(?i)(?<![a-zA-Z0-9_])" + left
                    + "\\s+(?:not\\s+)?in\\s*\\(\\s*(" + tuple + "(?:\\s*,\\s*" + tuple + ")*)\\s*\\)")
                    .matcher(sql);
            if (!match.find()) {
                throw new IllegalStateException("child statement has no parameterised key list: " + sql);
            }
            int first = (int) sql.substring(0, match.start(1)).chars().filter(c -> c == '?').count() + 1;
            int count = (int) match.group(1).chars().filter(c -> c == '?').count();
            var parameters = query.getParametersList();
            if (count == 0 || parameters.size() != 1) {
                throw new IllegalStateException("missing child key binds: " + sql);
            }
            var byIndex = new LinkedHashMap<Integer, Object>();
            for (var parameter : parameters.get(0)) {
                var args = parameter.getArgs();
                if (args.length >= 2 && args[0] instanceof Integer index) byIndex.put(index, args[1]);
            }
            var boundKeys = new LinkedHashSet<List<Object>>();
            int width = config.columns().size();
            for (int i = first; i < first + count; i += width) {
                var key = new ArrayList<Object>();
                for (int j = 0; j < width; j++) {
                    Object value = byIndex.get(i + j);
                    if (value == null) {
                        throw new IllegalStateException("missing child key bind " + (i + j) + ": " + sql);
                    }
                    key.add(value instanceof Byte || value instanceof Short || value instanceof Integer
                            ? ((Number) value).longValue() : value);
                }
                boundKeys.add(List.copyOf(key));
            }
            keys = Set.copyOf(boundKeys);
            keyCount = count / width;
            keyLimit = config.keyLimit();
            var counts = config.counts();
            bound = keys.stream().mapToInt(key -> counts.getOrDefault(key, 0)).sum();
            if (pageOpen && pageKeys != null && !pageKeys.containsAll(keys)) {
                pageViolations.add(new Violation("child page keys", "expected=" + pageKeys + " actual=" + keys,
                        keys.size()));
            }
        }
        var read = new StatementRead(sql, kind, bound);
        if (child.isPresent()) {
            read.childRole = child.get().getKey();
            read.details = " keys=" + keys + " key binds=" + keyCount + " key limit=" + keyLimit;
            if (keyCount > keyLimit) {
                pageViolations.add(new Violation("child key binds", "limit=" + keyLimit + read.details
                        + " child rows bound=" + bound + " sql=" + sql, keyCount));
            }
        }
        statements.put(statement, read);
        reads.add(read);
    }

    private static boolean topLevelGroupBy(String sql) {
        int depth = 0;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '(') depth++;
            if (c == ')') depth--;
            if (depth == 0 && sql.startsWith("group by", i)) return true;
        }
        return false;
    }

    void beginPage() {
        beginPage(Integer.MAX_VALUE);
    }

    void beginPage(int bound) {
        beginPage(bound, null);
    }

    void beginPage(int bound, Set<Long> expectedKeys) {
        if (pageOpen) {
            throw new IllegalStateException("a page observation is already open");
        }
        pageReads = 0;
        pageBound = bound;
        pageChildReads.clear();
        pageChildBounds.clear();
        pageKeys = expectedKeys == null ? null : expectedKeys.stream().map(key -> List.<Object>of(key))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (pageKeys != null && pageBound != Integer.MAX_VALUE) {
            for (var child : childBounds.entrySet()) {
                int childBound = pageKeys.stream().mapToInt(key -> child.getValue().counts().getOrDefault(key, 0))
                        .sum();
                pageChildBounds.put(child.getKey(), childBound);
                pageBound = Math.addExact(pageBound, childBound);
            }
        }
        pageOpen = true;
    }

    void endPage() {
        maxPageReads = Math.max(maxPageReads, pageReads);
        if (pageReads > pageBound) {
            pageViolations.add(new Violation("rows read per page", "data bound=" + pageBound, pageReads));
        }
        pageChildBounds.forEach((role, bound) -> {
            int actual = pageChildReads.getOrDefault(role, 0);
            if (actual > bound) {
                pageViolations.add(new Violation("child rows read per page",
                        "role=" + role + " keys=" + pageKeys + " key limit=" + childBounds.get(role).keyLimit()
                                + " child rows bound=" + bound, actual));
            }
        });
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
        var violations = new ArrayList<>(pageViolations);
        for (var read : reads) {
            if (read.rows > read.bound) {
                violations.add(new Violation("rows read per statement",
                        read.kind + " bound=" + read.bound + read.details + " sql=" + read.sql, read.rows));
            }
        }
        return new Snapshot(Map.copyOf(values), failure, Set.copyOf(warnings),
                reads.stream().mapToInt(read -> read.rows).max().orElse(0),
                Math.max(maxPageReads, pageReads), List.copyOf(violations));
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
