package com.rey.modelquery.tck.benchmarks;

import com.rey.modelquery.core.Slice;
import com.rey.modelquery.tck.benchmarks.BenchmarkDatabase.StatementCapture;
import com.rey.modelquery.tck.benchmarks.KeyJoinDatabase.Scale;
import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Form;
import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Group;
import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Route;
import com.rey.modelquery.tck.benchmarks.KeyJoinRoutes.Row;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.hibernate.SessionFactory;

final class KeyJoinPreflight {
    private static final Pattern OUTER = Pattern.compile("\\bfrom " + KeyJoinDatabase.LINE_TABLE + " (\\w+) "
            + "(?:inner )?join " + KeyJoinDatabase.SKU_TABLE + " (\\w+) on (\\w+\\.\\w+=\\w+\\.\\w+)");
    private static final Pattern GUARD = Pattern.compile(
            "\\(select count\\((?:1|\\*)\\) from " + KeyJoinDatabase.SKU_TABLE
                    + " (\\w+) where (\\w+\\.\\w+=\\w+\\.\\w+)\\)");
    private static final String FLAG_BIND = "cast\\(\\? as (?:integer|signed)\\)";
    private static final Pattern CHECK = Pattern.compile("\\(select case when count\\(distinct (\\w+)\\.code\\)"
            + "\\s*<>\\s*count\\(\\1\\.code\\) then (?:1 else 0|" + FLAG_BIND + " else " + FLAG_BIND
            + ") end from " + KeyJoinDatabase.SKU_TABLE
            + " \\1\\)(?: c0)?");
    private static final Pattern WRAPPED = Pattern.compile("^select (?<projection>.+?) from \\(select (?<check>.+?)\\) "
            + "(?<flags>\\w+)(?:\\((?<flagColumn>c0|mq_key_flag_0)\\))? left join \\((?<payload>select .+)\\) "
            + "(?<rows>\\w+)(?:\\((?<rowColumns>c0(?:,c[1-3])+|mq_col_0(?:,mq_col_[12])*,mq_payload_present)\\))?"
            + " on (?:1=1|true)(?<order>.*)$");
    private static final Pattern PAGE_BINDS = Pattern.compile("((?:limit|offset|fetch first) )\\d+|(,)\\d+"
            + "(?=\\)?$)");

    private KeyJoinPreflight() {}

    static boolean hasFlagBinds(String sql) {
        var check = CHECK.matcher(sql);
        return check.find() && check.group().contains("?");
    }

    record VerifiedSql(Map<Route, List<String>> guarded, Map<Route, List<String>> proved) {}

    static VerifiedSql verify(SessionFactory factory, StatementCapture capture, Scale scale,
            boolean proved) {
        // Prime the factory's catalog answer before comparing the SQL of individual routes.
        KeyJoinRoutes.queries(Form.PROVED, scale.skus()).page(factory);
        var samples = new EnumMap<Form, Sample>(Form.class);
        for (var form : Form.values()) {
            var queries = KeyJoinRoutes.queries(form, scale.skus());
            var sql = new EnumMap<Route, List<String>>(Route.class);
            var page = execute(capture, sql, Route.PAGE, () -> queries.page(factory));
            long count = execute(capture, sql, Route.COUNT, () -> queries.count(factory));
            var inline = execute(capture, sql, Route.INLINE_TOTAL, () -> queries.inlineTotal(factory));
            long groupedCount = execute(capture, sql, Route.GROUPED_COUNT, () -> queries.groupedCount(factory));
            var groups = new ArrayList<Group>();
            long exported = execute(capture, sql, Route.EXPORT, () -> queries.export(factory, groups::add));
            if (page.content().size() != Math.min(KeyJoinRoutes.PAGE_SIZE, scale.lines())
                    || !inline.content().equals(page.content()) || inline.total().orElseThrow() != scale.lines()
                    || count != scale.lines() || exported != groups.size() || groupedCount != exported
                    || groups.isEmpty() || groups.size() > scale.skus()
                    || groups.stream().mapToLong(Group::lines).sum() != count) {
                throw new IllegalStateException(form + ": unexpected fixture coverage for " + scale);
            }
            int expectedPages = groups.size() / KeyJoinRoutes.exportPageSize(scale.skus()) + 1;
            require(sql.get(Route.EXPORT).size() == expectedPages, Route.EXPORT, "missing export page statements",
                    sql.get(Route.EXPORT).toString());
            samples.put(form, new Sample(page, inline, count, groupedCount, List.copyOf(groups), Map.copyOf(sql)));
        }
        var guarded = samples.get(Form.GUARDED);
        var trusted = samples.get(Form.TRUSTED);
        var candidate = samples.get(Form.PROVED);
        var ids = samples.get(Form.ID);
        if (!guarded.sameRows(trusted) || !candidate.sameRows(trusted) || !ids.sameRows(trusted)) {
            throw new IllegalStateException("Page, total, count or export rows differ across key-join forms");
        }
        for (var route : Route.values()) {
            var statements = guarded.sql().get(route);
            var trustedStatements = trusted.sql().get(route);
            verifyProofSql(route, proved ? trustedStatements : statements, candidate.sql().get(route), proved);
            for (int index = 0; index < statements.size(); index++) {
                verifySql(route, statements.get(index), trustedStatements.get(index),
                        ids.sql().get(route).get(index));
            }
        }
        return new VerifiedSql(guarded.sql(), candidate.sql());
    }

    private static <R> R execute(StatementCapture capture, Map<Route, List<String>> sql, Route route,
            Supplier<R> work) {
        capture.clear();
        R result = work.get();
        if (route != Route.EXPORT && capture.captured().size() != 1) {
            throw new IllegalStateException(route + ": expected one SQL statement, got " + capture.captured());
        }
        sql.put(route, List.copyOf(capture.captured()));
        return result;
    }

    static void verifyProofSql(Route route, List<String> expected, List<String> candidate, boolean proved) {
        require(expected.equals(candidate), route, "CHECK SQL differs from " + (proved ? "TRUSTED" : "GUARDED"),
                candidate.toString());
    }

    static void verifySql(Route route, String guarded, String trusted, String id) {
        String guardedShape = verifyJoin(route, Form.GUARDED, guarded);
        String trustedShape = verifyJoin(route, Form.TRUSTED, trusted);
        String idShape = verifyJoin(route, Form.ID, id);
        require(trustedShape.equals(idShape), route, "TRUSTED differs from ID beyond the ON pair", trusted);

        if (route != Route.PAGE) {
            verifyCheckedPayload(route, guardedShape, normalize(trusted));
            return;
        }
        var outer = OUTER.matcher(guardedShape);
        require(outer.find(), route, "guarded join disappeared", guarded);
        var guard = GUARD.matcher(guardedShape);
        require(guard.find() && guard.end() < outer.start()
                && matches(guard.group(2), guard.group(1) + ".code", outer.group(1) + ".sku_code"),
                route, "missing projected correlation on the target key", guarded);
        int start = guard.start() - 1;
        int end = outer.start() - 1;
        String trailing = guardedShape.substring(guard.end(), end);
        require(guardedShape.charAt(start) == ',' && trailing.equals("," + outer.group(1) + ".sku_code"),
                route, "unexpected guard projection", guarded);
        require(!guard.find(), route, "duplicate guard projection", guarded);
        String unguarded = guardedShape.substring(0, start) + guardedShape.substring(end);
        require(unguarded.equals(normalize(trusted)), route, "GUARDED differs from TRUSTED beyond the guard", guarded);
    }

    private static void verifyCheckedPayload(Route route, String sql, String trusted) {
        var wrapper = WRAPPED.matcher(sql);
        require(wrapper.matches(), route, "missing one-row check source joined to the payload", sql);
        require(CHECK.matcher(wrapper.group("check")).matches(), route, "expected one target-only duplicate flag", sql);
        String flags = wrapper.group("flags");
        String rows = wrapper.group("rows");
        boolean named = "mq_key_flag_0".equals(wrapper.group("flagColumn"));
        int selections = switch (route) {
            case COUNT -> 1;
            case EXPORT, GROUPED_COUNT -> 2;
            case INLINE_TOTAL -> 3;
            case PAGE -> throw new IllegalArgumentException(route.toString());
        };
        var columns = new ArrayList<String>();
        for (int index = 0; index < selections; index++) {
            columns.add((named ? "mq_col_" : "c") + index);
        }
        columns.add(named ? "mq_payload_present" : "c" + selections);
        String declared = wrapper.group("rowColumns");
        require(declared == null || declared.equals(String.join(",", columns)), route, "wrong payload columns", sql);
        String expected = String.join(",", columns.stream().map(column -> rows + "." + column).toList())
                + "," + flags + (named ? ".mq_key_flag_0" : ".c0");
        require(wrapper.group("projection").equals(expected), route,
                "wrong payload, presence or flag projection", sql);
        String order = wrapper.group("order");
        require(route == Route.COUNT || route == Route.GROUPED_COUNT ? order.isEmpty()
                : order.equals(" order by 1") || order.equals(" order by " + rows + "." + columns.get(0)),
                route, "wrong outer order", sql);
        String payload = wrapper.group("payload");
        var join = OUTER.matcher(payload);
        require(join.find(), route, "missing payload join", sql);
        String projection = payload.substring(0, join.start() - 1).replaceAll(" c[0-3](?=,|$)", "");
        require(projection.endsWith(",1"), route, "missing payload presence marker", sql);
        if (route == Route.GROUPED_COUNT) {
            verifyGroupedCount(payload, trusted);
            return;
        }
        payload = projection.substring(0, projection.length() - 2) + " " + payload.substring(join.start());
        payload = PAGE_BINDS.matcher(payload).replaceAll("$1$2?");
        require(canonicalPayload(payload).equals(canonicalPayload(trusted)), route,
                "GUARDED differs from TRUSTED beyond the check source (payload " + payload
                        + ", TRUSTED " + trusted + ")", sql);
    }

    private static void verifyGroupedCount(String checked, String trusted) {
        String checkedShape = canonicalPayload(checked);
        String trustedShape = canonicalPayload(trusted);
        String pair = " from benchmark_key_line <line> join benchmark_key_sku <sku>"
                + " on <sku>.code=<line>.sku_code";
        String group = " group by (?:c0|1|<sku>\\.label)";
        require(checkedShape.matches("select <sku>\\.label,count\\((?:1|\\*)\\) over\\(\\),1" + pair + group
                + " (?:fetch first 1 rows only|limit 1)"), Route.GROUPED_COUNT, "wrong checked grouped count", checked);
        require(trustedShape.matches("select count\\((?:1|\\*)\\) from \\(select (?:<sku>\\.label|1)"
                + pair + group + "\\) \\w+(?:\\(c0\\))?"),
                Route.GROUPED_COUNT, "wrong baseline grouped count", trusted);
    }

    private static String canonicalPayload(String sql) {
        var join = OUTER.matcher(sql);
        join.find();
        String selection = sql.substring(0, join.start()).replaceAll(" c[0-3](?=,| $)", "");
        String query = selection + sql.substring(join.start());
        return query.replaceAll("\\b" + join.group(1) + "\\b", "<line>")
                .replaceAll("\\b" + join.group(2) + "\\b", "<sku>");
    }

    private static String verifyJoin(Route route, Form form, String raw) {
        String sql = normalize(raw);
        var joined = OUTER.matcher(sql);
        require(joined.find(), route, "missing " + form + " inner join", raw);
        String line = joined.group(1);
        String sku = joined.group(2);
        String target = sku + (form == Form.ID ? ".id" : ".code");
        String anchor = line + (form == Form.ID ? ".sku_id" : ".sku_code");
        require(matches(joined.group(3), target, anchor), route, "wrong " + form + " ON pair", raw);
        if (form == Form.GUARDED) {
            return sql;
        }
        require(!GUARD.matcher(sql).find() && !sql.contains("exists") && !sql.contains("count(distinct")
                && !sql.contains("max("), route, "unexpected guard on " + form, raw);
        return sql.substring(0, joined.start(3)) + "<on pair>" + sql.substring(joined.end(3));
    }

    private static String normalize(String sql) {
        return sql.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").replaceAll("\\s*=\\s*", "=");
    }

    private static boolean matches(String predicate, String left, String right) {
        return predicate.equals(left + "=" + right) || predicate.equals(right + "=" + left);
    }

    private static void require(boolean condition, Route route, String description, String sql) {
        if (!condition) {
            throw new IllegalStateException(route + ": " + description + " in " + sql);
        }
    }

    private record Sample(Slice<Row> page, Slice<Row> inline, long count, long groupedCount, List<Group> groups,
            Map<Route, List<String>> sql) {
        boolean sameRows(Sample other) {
            return page.equals(other.page) && inline.equals(other.inline) && count == other.count
                    && groupedCount == other.groupedCount && groups.equals(other.groups);
        }
    }
}
