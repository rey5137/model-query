package com.rey.modelquery.tck.differential;

import com.rey.modelquery.core.ModelQueryExecutionException;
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
import java.util.HashMap;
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
import java.util.SortedMap;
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
    private static final Pattern CHILD_SQL_TOKENS = Pattern.compile(
            "(?is)'(?:''|[^'])*'|\"(?:\"\"|[^\"])*\"|`(?:``|[^`])*`|--[^\\r\\n]*|/\\*.*?\\*/|\\(\\s*select\\b|[()]");
    private static final Pattern WHERE = Pattern.compile("(?i)\\bwhere\\b");
    private static final Pattern CUSTOMER_KEY_JOIN = Pattern.compile(
            "(?i)\\bfrom\\s+diff_order\\s+([a-zA-Z0-9_]+)\\s+(?:(?:left|inner)\\s+(?:outer\\s+)?)?join\\s+"
                    + "diff_customer\\s+([a-zA-Z0-9_]+)\\s+on\\s+"
                    + "(?:\\2\\.id\\s*=\\s*\\1\\.customer_id|\\1\\.customer_id\\s*=\\s*\\2\\.id)"
                    + "(?=\\s+(?:and|where)\\b)");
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
    private int statementCount;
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
                    observation.statementCount++;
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
        statementCount = 0;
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

    record PageStatement(String sql, Map<Integer, Object> binds, int rows) {}

    private final List<Map<Integer, Object>> pageBinds = new ArrayList<>();
    private int firstStatement;
    private boolean capturePage;

    void capturePage(int bound) {
        beginPage(bound);
        capturePage = true;
        pageBinds.clear();
        firstStatement = reads.size();
    }

    List<PageStatement> finishPage() {
        endPage();
        capturePage = false;
        var result = new ArrayList<PageStatement>();
        for (int i = firstStatement; i < reads.size(); i++) {
            var read = reads.get(i);
            result.add(new PageStatement(read.sql.toLowerCase(java.util.Locale.ROOT),
                    pageBinds.get(i - firstStatement), read.rows));
        }
        return result;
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
            String outer = childSqlOutsideSubqueries(sql);
            var where = WHERE.matcher(outer);
            if (!where.find()) throw new IllegalStateException("child statement has no parameterised key list: " + sql);
            List<String> keyColumns = config.columns();
            if (config.parentTable() != null) {
                var parent = Pattern.compile("(?i)\\b(?:from|join)\\s+" + Pattern.quote(config.parentTable())
                        + "\\s+([a-zA-Z0-9_]+)").matcher(outer).region(0, where.start());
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
            String inList = "\\s+(?:not\\s+)?in\\s*\\(\\s*(" + tuple + "(?:\\s*,\\s*" + tuple + ")*)\\s*\\)";
            var match = Pattern.compile("(?i)(?<![a-zA-Z0-9_])" + left + inList)
                    .matcher(outer).region(where.end(), outer.length());
            if (!match.find()) {
                // Hibernate can use the joined customer's id for the child foreign-key predicate.
                var join = CUSTOMER_KEY_JOIN.matcher(outer);
                if (config.parentTable() != null || !config.columns().equals(List.of("customer_id"))
                        || !join.find() || join.end() > where.start()) {
                    throw new IllegalStateException("child statement has no parameterised key list: " + sql);
                }
                match = Pattern.compile("(?i)(?<![a-zA-Z0-9_])" + Pattern.quote(join.group(2) + ".id") + inList)
                        .matcher(outer).region(where.end(), outer.length());
                if (!match.find()) {
                    throw new IllegalStateException("child statement has no parameterised key list: " + sql);
                }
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
        if (capturePage) {
            var binds = new LinkedHashMap<Integer, Object>();
            for (var parameters : query.getParametersList()) {
                for (var parameter : parameters) {
                    var args = parameter.getArgs();
                    if (args.length >= 2 && args[0] instanceof Integer index) binds.put(index, args[1]);
                }
            }
            pageBinds.add(binds);
        }
        statements.put(statement, read);
        reads.add(read);
    }

    static String childSqlOutsideSubqueries(String sql) {
        // Preserve offsets into the original SQL for JDBC parameter positions.
        char[] outer = sql.toCharArray();
        var tokens = CHILD_SQL_TOKENS.matcher(sql);
        int depth = 0;
        int start = 0;
        while (tokens.find()) {
            String token = tokens.group();
            switch (token.charAt(0)) {
                case '(' -> {
                    if (depth > 0) depth++;
                    else if (token.length() > 1) {
                        start = tokens.start();
                        depth = 1;
                    }
                }
                case ')' -> {
                    if (depth > 0 && --depth == 0) java.util.Arrays.fill(outer, start, tokens.end(), ' ');
                }
                default -> java.util.Arrays.fill(outer, tokens.start(), tokens.end(), ' ');
            }
        }
        return new String(outer);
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
                groups.add(new Tie(key, new HashMap<>()));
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
        failure = new Failure(thrown.getClass().getName(), code, state, statementCount != 0);
    }

    void expectStreamingRefusal(Runnable stream) {
        int beforeStream = statementCount;
        try {
            stream.run();
        } catch (ModelQueryExecutionException thrown) {
            failed(thrown);
            if (!"MQ2101".equals(failure.code())) {
                throw new AssertionError("expected PostgreSQL streaming refusal MQ2101", thrown);
            }
            if (statementCount != beforeStream) {
                throw new AssertionError("stream executed SQL before refusing with MQ2101", thrown);
            }
            return;
        }
        throw new AssertionError("stream did not refuse with MQ2101");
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

    // The TCK also compiles on Java 17, where SequencedMap does not exist.
    private static final Class<?> SEQUENCED_MAP = sequencedMapType();

    private static Class<?> sequencedMapType() {
        try {
            return Class.forName("java.util.SequencedMap");
        } catch (ClassNotFoundException unavailable) {
            return null;
        }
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
                if (map instanceof LinkedHashMap<?, ?> || map instanceof SortedMap<?, ?>
                        || SEQUENCED_MAP != null && SEQUENCED_MAP.isInstance(map)) {
                    var entries = new ArrayList<Map.Entry<Value, Value>>();
                    map.forEach((key, value) -> entries.add(Map.entry(exact(key, stack), exact(value, stack))));
                    return new Value(type.getName(), entries);
                }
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
