package com.rey.modelquery.tck.differential;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.KEY_GROUPS;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** D-206/D-208 definitions with a catch-all; dispatch evidence comes from executed JDBC bindings. */
final class KeyGroupCatalogue implements AutoCloseable {
    enum Ending { VERIFY, GROUP, UNGROUP }
    enum Leg { GROUPED, REFERENCE, PLAIN }
    record Entry(Long id, Integer sort) {}
    record Binding(Ending ending, List<Long> keys, boolean one, boolean transaction, boolean outside) {}
    record Round(List<Long> keys, long from) {}
    record Statement(String sql, Map<Integer, Object> parameters) {
        Round round() {
            var match = java.util.regex.Pattern.compile("\\.id(?: in \\((\\?(?:,\\?)*)\\)|=\\?)").matcher(sql);
            if (!match.find()) throw new AssertionError("missing key predicate: " + sql);
            int first = (int) sql.substring(0, match.start()).chars().filter(c -> c == '?').count() + 1;
            int count = (int) match.group().chars().filter(c -> c == '?').count();
            var keys = new ArrayList<Long>();
            for (int index = first; index < first + count; index++) {
                keys.add(((Number) parameters.get(index)).longValue());
            }
            return new Round(List.copyOf(keys), lowerBound());
        }

        long lowerBound() {
            var match = java.util.regex.Pattern.compile("\\.id>=\\?").matcher(sql);
            if (!match.find()) throw new AssertionError("missing group predicate: " + sql);
            int index = (int) sql.substring(0, match.end()).chars().filter(c -> c == '?').count();
            return ((Number) parameters.get(index)).longValue();
        }
    }

    private static final long ALL = 0;
    private static final QueryParam<Long> FROM = QueryParam.of("groupFrom", Long.class);
    private static final TableField<GeneratedEntities.Order, GeneratedEntities.Order> ROOT =
            TableField.root(GeneratedEntities.Order.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Long> ID =
            ColumnField.of(Entry.class, ROOT, "id", Long.class);
    private static final ColumnField<Entry, GeneratedEntities.Order, Integer> SORT =
            ColumnField.of(Entry.class, ROOT, "sortKey", Integer.class);
    private final SessionFactory factory;
    private final int keyLimit;
    private final int orders;
    private final List<Statement> statements = new ArrayList<>();
    private DifferentialObservation active;
    private boolean fault;
    private int faultHits;

    KeyGroupCatalogue(GeneratedFixture fixture) {
        var source = DifferentialObservation.dataSource(
                com.rey.modelquery.tck.col.JoinTestSupport.dataSource(fixture.database()), () -> active);
        var traced = ProxyDataSourceBuilder.create(source).listener(new QueryExecutionListener() {
            @Override public void beforeQuery(ExecutionInfo execution, List<QueryInfo> queries) {
                for (var query : queries) {
                    String sql = query.getQuery().toLowerCase(Locale.ROOT);
                    if (!sql.startsWith("select ")) continue;
                    var parameters = new LinkedHashMap<Integer, Object>();
                    for (var batch : query.getParametersList()) {
                        for (var operation : batch) {
                            var args = operation.getArgs();
                            if (args.length >= 2 && args[0] instanceof Integer index) parameters.put(index, args[1]);
                        }
                    }
                    statements.add(new Statement(sql, parameters));
                }
            }
            @Override public void afterQuery(ExecutionInfo execution, List<QueryInfo> queries) {}
        }).build();
        StatementInspector inspector = sql -> {
            if (fault && sql.toLowerCase(Locale.ROOT).startsWith("select ")) {
                var alias = java.util.regex.Pattern.compile("(?i)from diff_order (\\w+)").matcher(sql);
                if (alias.find()) {
                    faultHits++;
                    return sql.replaceFirst("(?i) where ", " where " + alias.group(1) + ".id<>8 and ");
                }
            }
            return sql;
        };
        factory = fixture.sessionFactory(traced, Map.of(AvailableSettings.STATEMENT_INSPECTOR, inspector));
        keyLimit = GeneratedFixture.childKeyLimit(factory);
        orders = fixture.scale().orders;
    }

    List<DifferentialRunner.Case> cases() {
        var cases = new ArrayList<DifferentialRunner.Case>();
        for (var ending : Ending.values()) {
            for (boolean transaction : new boolean[] {false, true}) {
                for (var keys : List.of(List.of(1L), List.of(2L, 3L), List.of(9L), List.of(999_998L),
                        List.of(1L, 9L, 17L), List.of(17L, 1L, 9L, 1L, 999_998L))) {
                    cases.add(test(new Binding(ending, keys, false, transaction, false), false));
                }
                for (long key : new long[] {1, 9, 999_998}) {
                    cases.add(test(new Binding(ending, List.of(key), true, transaction, false), false));
                }
                if (ending == Ending.VERIFY) {
                    cases.add(test(new Binding(ending, List.of(8L), false, transaction, true), false));
                    cases.add(test(new Binding(ending, List.of(8L), true, transaction, true), false));
                }
            }
        }
        return List.copyOf(cases);
    }

    List<DifferentialRunner.Case> plantedFault() {
        return List.of(test(new Binding(Ending.GROUP,
                java.util.stream.LongStream.rangeClosed(1, 16).boxed().toList(), false, false, false), true));
    }

    private DifferentialRunner.Case test(Binding binding, boolean planted) {
        var reference = new DifferentialRunner.Path("always ungrouped", DifferentialRunner.Expected.FALLBACK,
                () -> KeyGroupWarnings.comparable(run(binding, Leg.REFERENCE, false)));
        boolean grouped = binding.one() || binding.ending() != Ending.UNGROUP
                || binding.keys().stream().map(KeyGroupCatalogue::group).distinct().count() == 1;
        var paths = new ArrayList<DifferentialRunner.Path>();
        paths.add(new DifferentialRunner.Path("key groups", grouped ? DifferentialRunner.Expected.OPTIMISED
                : DifferentialRunner.Expected.FALLBACK,
                () -> KeyGroupWarnings.comparable(run(binding, Leg.GROUPED, planted))));
        if (binding.ending() == Ending.VERIFY) {
            paths.add(new DifferentialRunner.Path("no key groups", DifferentialRunner.Expected.FALLBACK,
                    () -> KeyGroupWarnings.comparable(run(binding, Leg.PLAIN, false))));
        }
        return new DifferentialRunner.Case("key groups " + binding.ending(), binding.toString(),
                reference, List.copyOf(paths));
    }

    DifferentialRunner.Result outside(Leg leg) {
        return run(new Binding(Ending.VERIFY, List.of(8L), false, false, true), leg, false);
    }

    private DifferentialRunner.Result run(Binding binding, Leg leg, boolean planted) {
        try (var observation = new DifferentialObservation(); var warnings = new KeyGroupWarnings();
                var session = factory.openSession()) {
            active = observation;
            fault = planted;
            faultHits = 0;
            statements.clear();
            try {
                if (binding.transaction()) session.beginTransaction();
                var executor = ModelQueryExecutor.create(session, GeneratedEntities.Order.class,
                        ModelQueryConfig.defaults());
                if (leg == Leg.REFERENCE) executor = DifferentialHooks.reference(executor, KEY_GROUPS);
                var callbacks = new ArrayList<Entry>();
                var query = definition(binding, leg, callbacks);
                observation.bounds(binding.keys().size(), 0, keyLimit);
                var paths = new ArrayList<Boolean>();
                if (binding.one()) observation.value("one", executor.one(query, binding.keys().get(0)));
                else {
                    var rows = executor.byKeys(query, binding.keys());
                    observation.value("byKeys", rows);
                    observation.value("key order", new ArrayList<>(rows.keySet()));
                }
                paths.add(checkRounds(statements, expectedRounds(binding, leg, keyLimit, orders)));
                observation.rows("afterMap", callbacks, Entry::sort);
                if (callbacks.size() != callbacks.stream().map(Entry::id).distinct().count()) {
                    throw new AssertionError("afterMap repeated a row: " + callbacks);
                }
                if (binding.outside()) {
                    statements.clear();
                    if (binding.one()) executor.one(query, binding.keys().get(0));
                    else executor.byKeys(query, binding.keys());
                    paths.add(checkRounds(statements, expectedRounds(binding, leg, keyLimit, orders)));
                }
                warnings.expect(binding.outside() && leg == Leg.GROUPED ? 1 : 0);
                if (planted && faultHits == 0) throw new AssertionError("tie-drop fault was not injected");
                return new DifferentialRunner.Result(observation.snapshot(), paths);
            } finally {
                if (session.getTransaction().isActive()) session.getTransaction().rollback();
                active = null;
                fault = false;
            }
        }
    }

    private ModelQuery<GeneratedEntities.Order, Long, Entry> definition(Binding binding, Leg leg,
            List<Entry> callbacks) {
        var builder = ModelQuery.builder(ROOT, row -> new Entry(row.get(ID), row.get(SORT)))
                .select(SelectSet.of(ID, SORT)).primaryKey(PrimaryKey.of(ID))
                .where(f -> f.compare(ID, Op.GTE, Expr.param(FROM)))
                .afterMap((model, row) -> callbacks.add(model));
        if (leg == Leg.PLAIN) return builder.bind(FROM, ALL).build();
        var groups = KeyGroups.by(Long.class, (Long key) -> binding.outside() ? key + 100_000 : group(key))
                .bind(FROM, value -> value);
        if (binding.ending() == Ending.VERIFY) return builder.keyGroups(groups.verifyMissing(ALL)).build();
        return builder.keyGroups(groups.groupWhen((keys, count) -> binding.ending() == Ending.GROUP, ALL)
                .assumeInRange()).build();
    }

    static List<Round> expectedRounds(Binding binding, Leg leg, int limit, int orders) {
        var keys = binding.keys().stream().distinct().toList();
        var expected = new ArrayList<Round>();
        boolean grouped = leg == Leg.GROUPED && (binding.one() || binding.ending() != Ending.UNGROUP
                || keys.stream().map(KeyGroupCatalogue::group).distinct().count() == 1);
        if (grouped) {
            // Unlocked calls keep caller group order (D-210); ordered requests run by each group's smallest key.
            var groups = new LinkedHashMap<Long, List<Long>>();
            for (long key : keys) {
                long from = binding.outside() ? key + 100_000 : group(key);
                groups.computeIfAbsent(from, ignored -> new ArrayList<>()).add(key);
            }
            groups.forEach((from, members) -> addChunks(expected, members, from, limit));
            if (binding.ending() == Ending.VERIFY) {
                var missing = keys.stream().filter(key -> key > orders || binding.outside()).toList();
                addChunks(expected, missing, ALL, limit);
            }
        } else {
            addChunks(expected, keys, ALL, limit);
        }
        return List.copyOf(expected);
    }

    private static void addChunks(List<Round> rounds, List<Long> keys, long from, int limit) {
        for (int start = 0; start < keys.size(); start += limit) {
            rounds.add(new Round(List.copyOf(keys.subList(start, Math.min(keys.size(), start + limit))), from));
        }
    }

    static boolean checkRounds(List<Statement> statements, List<Round> expected) {
        var actual = statements.stream().map(Statement::round).toList();
        if (actual.isEmpty() || !actual.equals(expected)) {
            throw new AssertionError("key rounds: expected=" + expected + " actual=" + actual);
        }
        return actual.stream().allMatch(round -> round.from() == ALL);
    }

    private static long group(long key) { return (key - 1) / 8 * 8 + 1; }

    @Override public void close() { factory.close(); }
}
