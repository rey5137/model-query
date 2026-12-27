package com.rey.modelquery.tck.src;

import static jakarta.persistence.criteria.JoinType.INNER;
import static jakarta.persistence.criteria.JoinType.LEFT;
import static jakarta.persistence.criteria.JoinType.RIGHT;
import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.Correlated;
import com.rey.modelquery.core.EntityJoin;
import com.rey.modelquery.core.Expr;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.Op;
import com.rey.modelquery.core.OrderField;
import com.rey.modelquery.core.OrderedColumnField;
import com.rey.modelquery.core.Outer;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.SubSelect;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.CountJoins;
import com.rey.modelquery.tck.src.AgreeEntities.Place;
import jakarta.persistence.criteria.JoinType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.hibernate.SessionFactory;

/**
 * Every combination of a path's join types and depth with two sites that read it, the second on the path or on a prefix
 * of it (R-QA-19, AC-QA-13). Each query's reads return what its {@code list} returns, and since every read could be
 * wrong alike, {@code list} itself is held to relations between queries.
 *
 * @param <E> the root entity
 */
final class PathReads<E> {

    /** Where a query reads a path. */
    enum Site {
        SELECT, CASE, ORDER, LIFT, FILTER,
        /** One branch of an {@code or}, beside a column of the root. */
        OR,
        /** One branch of an {@code or}, beside a to-many column, which makes the term a semi-join. */
        OR_TO_MANY,
        EXISTS,
        /** An {@code exists} of the path in one of the step before it, or of itself where that is no join. */
        NESTED,
        /** An {@code exists} of the step before in itself, whose {@code or} reads the path below it. */
        NESTED_OR,
        /** A custom predicate in the {@code exists} of a to-many path, which reads the path from the root. */
        IN_TO_MANY,
        /** The same read asking for a missing value. */
        NULL_IN_TO_MANY,
        /** An {@code exists} of a sub-select, whose correlation lifts the path. */
        LIFT_EXISTS;

        private static final Set<Site> SUB_QUERIES = EnumSet.of(EXISTS, NESTED, NESTED_OR, IN_TO_MANY,
                NULL_IN_TO_MANY, LIFT_EXISTS);
        /** An {@code INNER} step these read drops the rows without a target (R-FLT-10, R-FLT-27). */
        private static final Set<Site> INNER_JOINED = EnumSet.of(SELECT, CASE, ORDER, LIFT, FILTER);
        /** A {@code RIGHT} step these read drops them too, and adds a row for each target no row has. */
        private static final Set<Site> RIGHT_JOINED = EnumSet.of(SELECT, CASE, ORDER, FILTER, OR, OR_TO_MANY);
        private static final Set<Site> SELECTED_ONLY = EnumSet.of(SELECT, CASE, ORDER, LIFT);
    }

    /** What the queries start from: the root and its to-many, and the root's rows by their ids. */
    record Root<E>(Class<E> type, TableField<E, E> table, OrderedColumnField<Object, E, Long> id,
            TableField<E, ?> many, ColumnField<Object, ?, Integer> quantity, Supplier<Map<Long, Place>> places) {}

    /**
     * One step of a path as declared: the table a sub-query's path names and the column a site reads.
     *
     * @param embedded whether the step is an embeddable, which joins no table and so restricts nothing
     * @param target the row that the step finds from one of the step before, null for none
     * @param value the column's value in a row the step can find, null in every other row
     * @param bound the entity join the step is, null for none: a query of the path joins it, and so the steps before it
     *     that its anchor is read through, whatever its sites read
     */
    record Step(JoinType type, TableField<?, ?> table, OrderedColumnField<Object, ?, Integer> column,
            boolean embedded, UnaryOperator<Place> target, Function<Place, Integer> value,
            EntityJoin<Object, ?> bound) {

        Step(JoinType type, TableField<?, ?> table, OrderedColumnField<Object, ?, Integer> column,
                boolean embedded, UnaryOperator<Place> target, Function<Place, Integer> value) {
            this(type, table, column, embedded, target, value, null);
        }
    }

    /**
     * A kind of path.
     *
     * @param types the join types of each path it has
     * @param path the steps of a path of given join types
     * @param refusal the code that {@code list} refuses a case with, for one of its reads or for its join types
     * @param treated the cases that read a treat, whose count is of the root's ids, not of rows (R-AGG-19)
     * @param unwalked the cases whose keyset reads are {@code MQ4016}, though {@code list} runs
     * @param lone the cases whose {@code exists} is {@code MQ4016} as a branch of an {@code or}, though not alone
     * @param stray the target that a known defect wrongly finds in a case, which must so list too many rows
     */
    record Kind<E>(String name, Root<E> root, List<List<JoinType>> types,
            Function<List<JoinType>, List<Step>> path, Function<Case, Optional<MqCode>> refusal,
            Predicate<Case> treated, Predicate<Case> unwalked, Predicate<Case> lone,
            Function<Case, Optional<Stray>> stray) {

        /** A kind whose paths have no treat. */
        Kind(String name, Root<E> root, List<List<JoinType>> types, Function<List<JoinType>, List<Step>> path,
                Function<Case, Optional<MqCode>> refusal) {
            this(name, root, types, path, refusal, c -> false, c -> false, c -> false, c -> Optional.empty());
        }
    }

    /** The known defects of D-419, open and not fixed here, each with an exact number of cases. */
    enum Defect {
        /** A case lists rows whose target is of another subtype than the treat's. */
        OTHERS_KEPT,
        /** A count includes those rows, where {@code list} is refused. */
        OTHERS_COUNTED,
        /** An {@code exists} that runs alone is refused as a branch of an {@code or}. */
        BRANCH_REFUSED,
        /** An {@code or} and a lift of the same path join a step twice. */
        JOINED_TWICE,
        /** The lift is so null in a row a {@code RIGHT} join adds, and the rows listed are wrong. */
        LIFTED_NULL,
        /** An {@code or} beside a to-many column drops a row a {@code RIGHT} join adds, though a branch is true. */
        ADDED_DROPPED
    }

    /**
     * What a known defect finds at {@code step}, counted from one, where the step itself has no target.
     *
     * @param target the row found from one of the step before
     */
    record Stray(int step, UnaryOperator<Place> target) {}

    /** A path's join types and the sites that read it, {@code second} null for a site alone. */
    record Case(List<JoinType> types, Read first, Read second) {

        List<Read> reads() {
            return second == null ? List.of(first) : List.of(first, second);
        }

        boolean has(JoinType type) {
            return types.contains(type);
        }

        /** The steps up to which {@code sites} read the path, 0 for none. */
        int depth(Set<Site> sites) {
            return reads().stream().filter(read -> sites.contains(read.site())).mapToInt(Read::depth).max().orElse(0);
        }

        @Override
        public String toString() {
            return types + " " + reads().stream().map(Read::toString).collect(Collectors.joining(" and "));
        }
    }

    record Read(Site site, int depth) {
        @Override
        public String toString() {
            return site + "@" + depth;
        }
    }

    /** What one site adds to a query. */
    private record Term(List<SelectField<Object, ?>> selected, UnaryOperator<Filters<Object>> where,
            List<OrderField<Object, ?>> order) {

        static Term select(SelectField<Object, ?> value) {
            return new Term(List.of(value), f -> f, List.of());
        }

        static Term where(UnaryOperator<Filters<Object>> where) {
            return new Term(List.of(), where, List.of());
        }
    }

    /** The cases run and refused, by code, and what failed. */
    static final class Result {
        final List<String> failures = new ArrayList<>();
        final Map<String, Integer> failuresByRelation = new TreeMap<>();
        final Map<MqCode, Integer> refused = new EnumMap<>(MqCode.class);
        final Map<Defect, Integer> defects = new EnumMap<>(Defect.class);
        int run;
        /** Cases that list no row, which only their relations compare with anything. */
        int empty;
        int nullCases;

        private void fail(String relation, Object shape, String detail) {
            failuresByRelation.merge(relation, 1, Integer::sum);
            failures.add(relation + ": " + shape + ": " + detail);
        }

        private void pin(Defect defect) {
            defects.merge(defect, 1, Integer::sum);
        }

        Result plus(Result other) {
            failures.addAll(other.failures);
            other.failuresByRelation.forEach((name, count) -> failuresByRelation.merge(name, count, Integer::sum));
            other.refused.forEach((code, count) -> refused.merge(code, count, Integer::sum));
            run += other.run;
            other.defects.forEach((defect, count) -> defects.merge(defect, count, Integer::sum));
            empty += other.empty;
            nullCases += other.nullCases;
            return this;
        }

        /**
         * No case failed, at least {@code floor} ran, so that no new refusal or exclusion passes unseen,
         * {@code codes} refused as many as it says, and each known defect shows in as many as {@code known} says.
         */
        void assertAgreed(int floor, Map<MqCode, Integer> codes, Map<Defect, Integer> known) {
            // One defect fails every case of its shape, so the first few say what it is.
            assertThat(failures).as("%s failures %s%n%s", failures.size(), failuresByRelation,
                    failures.stream().limit(40).collect(Collectors.joining(System.lineSeparator()))).isEmpty();
            assertThat(defects).as("cases of each known defect").isEqualTo(known);
            assertThat(run).as("cases run").isGreaterThanOrEqualTo(floor);
            assertThat(empty).as("cases that list no row").isLessThanOrEqualTo((run - nullCases) / 20);
            assertThat(refused).isEqualTo(codes);
        }
    }

    /** Small enough that most cases have a second and a last page. */
    private static final int PAGE = 3;
    /** The root ids up to which the other branch of an {@code or} is true, a part of each group of rows. */
    private static final long LOW = 7;
    private static final String PRESENT = "INNER or RIGHT is LEFT with a target";
    private static final String ADDED = "rows a RIGHT join adds";

    private final SessionFactory factory;
    private final ModelQueryExecutor<E> executor;
    private final Kind<E> kind;
    private final List<Long> ids;
    private Result result = new Result();
    /** The keys that a relation compares with, which many cases share. */
    private final Map<String, List<String>> listed = new HashMap<>();
    /** The path of the case that runs, as declared. */
    private List<Step> path;
    private boolean treated;

    private PathReads(SessionFactory factory, ModelQueryExecutor<E> executor, Kind<E> kind, List<Long> ids) {
        this.factory = factory;
        this.executor = executor;
        this.kind = kind;
        this.ids = ids;
    }

    /**
     * Every combination of the three join types over one step and over two, and over three those with at most one step
     * that isn't {@code INNER} or one that isn't {@code LEFT}, when {@code three}: no two {@code RIGHT} steps, and not
     * each type once (D-419).
     */
    static List<List<JoinType>> types(boolean three) {
        var types = new ArrayList<>(typesOf(1));
        types.addAll(typesOf(2));
        if (three) {
            typesOf(3).stream().filter(of -> Collections.frequency(of, INNER) >= 2
                    || Collections.frequency(of, LEFT) >= 2).forEach(types::add);
        }
        return types;
    }

    private static List<List<JoinType>> typesOf(int depth) {
        if (depth == 0) {
            return List.of(List.of());
        }
        return typesOf(depth - 1).stream().flatMap(types -> Stream.of(INNER, LEFT, RIGHT).map(type ->
                Stream.concat(types.stream(), Stream.of(type)).toList())).toList();
    }

    /** Each site alone, each pair of them on the whole path, and each with each on every prefix of it. */
    static List<Case> cases(List<JoinType> types) {
        int depth = types.size();
        var cases = new ArrayList<Case>();
        for (Site first : Site.values()) {
            cases.add(new Case(types, new Read(first, depth), null));
            for (Site second : Site.values()) {
                if (first.compareTo(second) < 0) {
                    cases.add(new Case(types, new Read(first, depth), new Read(second, depth)));
                }
                for (int prefix = 1; prefix < depth; prefix++) {
                    cases.add(new Case(types, new Read(first, depth), new Read(second, prefix)));
                }
            }
        }
        return cases;
    }

    /** Runs {@code kind}'s cases, {@code ids} the keys its reads by key ask for. */
    static <E> Result run(SessionFactory factory, Kind<E> kind, List<Long> ids) {
        return factory.fromSession(em -> new PathReads<>(factory, ModelQueryExecutor.create(em, kind.root().type(),
                ModelQueryConfig.defaults()), kind, ids).run());
    }

    /** Runs one case, which lists {@code written} rows. */
    static <E> Result run(SessionFactory factory, Kind<E> kind, List<Long> ids, Case c, List<String> written) {
        return factory.fromSession(em -> {
            var reads = new PathReads<>(factory, ModelQueryExecutor.create(em, kind.root().type(),
                    ModelQueryConfig.defaults()), kind, ids);
            reads.path = kind.path().apply(c.types());
            reads.treated = kind.treated().test(c);
            List<String> rows = reads.agree(kind.name() + " " + c, c);
            reads.same("written SQL", kind.name() + " " + c, written, rows);
            // Rows without a root can tie, so only where they stand is compared.
            if (c.depth(EnumSet.of(Site.ORDER)) > 0 && !inOrder(written).equals(inOrder(rows))) {
                reads.result.fail("written order", kind.name() + " " + c, "expected " + written + " but " + rows);
            }
            reads.result.run++;
            return reads.result;
        });
    }

    private Result run() {
        for (List<JoinType> types : kind.types()) {
            path = kind.path().apply(types);
            // The same path with every step LEFT, which the relations compare every other declaration with.
            List<Step> left = kind.path().apply(types.stream().map(type -> LEFT).toList());
            listed.clear();
            for (Case c : cases(types)) {
                treated = kind.treated().test(c);
                String shape = kind.name() + " " + c;
                Optional<MqCode> refusal = kind.refusal().apply(c);
                Optional<Stray> stray = kind.stray().apply(c);
                if (refusal.isPresent()) {
                    result.refused.merge(refusal.get(), 1, Integer::sum);
                    // Any other code comes when the query is built, before a count can run.
                    var counted = refusal.filter(MqCode.MQ4016::equals).flatMap(code -> counted(c, left));
                    if (counted.isPresent() && stray.isPresent()) {
                        result.pin(Defect.OTHERS_COUNTED);
                    }
                    failing(shape, () -> refused(shape, () -> terms(c), refusal.get(), counted, stray));
                } else {
                    failing(shape, () -> relate(shape, c, left, agree(shape, c), stray));
                    stray.ifPresentOrElse(ignored -> result.pin(Defect.OTHERS_KEPT), () -> result.run++);
                }
            }
        }
        return result;
    }

    private void failing(String shape, Runnable check) {
        try {
            check.run();
        } catch (RuntimeException | AssertionError e) {
            result.fail(e.getClass().getSimpleName(), shape, String.valueOf(e.getMessage()).lines().limit(3)
                    .collect(Collectors.joining(" ")));
        }
    }

    // ---- every read is refused as list is

    /**
     * What a count returns though {@code list} is refused, empty where it is refused too. It selects and orders
     * nothing, so it runs where only such a read is refused, and counts the rows that the joins it keeps leave. A
     * selected lift of a path with a step that isn't {@code LEFT} is refused in it, which joins that path (R-EXE-05).
     */
    private Optional<Supplier<Integer>> counted(Case c, List<Step> left) {
        List<Read> kept = c.reads().stream().filter(read -> !Site.SELECTED_ONLY.contains(read.site())
                || read.site() == Site.LIFT && !allLeft(c.types().subList(0, read.depth()))).toList();
        if (kept.stream().anyMatch(read -> kind.refusal().apply(new Case(c.types(), read, null)).isPresent())) {
            return Optional.empty();
        }
        return Optional.of(() -> {
            List<Term> terms = present(c, left);
            kept.forEach(read -> terms.add(leftTerm(read, left)));
            return rows(query(left, terms, List.of()).build()).size();
        });
    }

    /**
     * Every read of {@code terms}' query is refused with {@code code}, but for a count that is {@code counted}, or that
     * and some of the roots with a {@code stray}.
     */
    private void refused(String shape, Supplier<List<Term>> terms, MqCode code, Optional<Supplier<Integer>> counted,
            Optional<Stray> stray) {
        Supplier<ModelQuery.Builder<E, Long, Object>> builder = () -> query(terms.get());
        try {
            builder.get().build();
        } catch (ModelQueryException e) {
            // A query that can't be defined has no reads.
            refusedAs("definition", shape, code, e);
            if (counted.isPresent()) {
                result.fail("count refused", shape, "definition: " + e.getMessage());
            }
            return;
        }
        Reads.refusable(executor, builder, ids, PAGE).forEach((name, read) -> {
            try {
                Object returned = read.get();
                if (counted.isEmpty() || !name.contains("ount only")) {
                    result.fail("not refused", shape, name + ": expected " + code + " but " + returned);
                    return;
                }
                long least = counted.get().get() + (stray.isPresent() ? 1 : 0);
                long most = counted.get().get() + stray.map(this::strays).orElse(0L);
                long count = Long.parseLong(returned.toString());
                if (count < least || count > most) {
                    result.fail("counted wrong", shape, name + ": expected " + least + " to " + most + " but " + count);
                }
            } catch (ModelQueryException e) {
                refusedAs(name, shape, code, e);
                if (counted.isPresent() && name.contains("ount only")) {
                    result.fail("count refused", shape, name + ": " + e.getMessage());
                }
            }
        });
    }

    private void refusedAs(String read, String shape, MqCode code, ModelQueryException e) {
        if (e.code() != code) {
            result.fail("refused otherwise", shape, read + ": expected " + code + " but " + e.getMessage());
        }
    }

    // ---- every read returns list's rows

    /** The rows {@code c} lists, once every other read is compared with them. */
    private List<String> agree(String shape, Case c) {
        var terms = terms(c);
        var query = query(terms).build();
        List<String> all = rows(query);
        List<String> rooted = rooted(all);
        var soft = new SoftAssertions();
        soft.assertThat(executor.count(query)).as("count").isEqualTo(treated ? rooted.size() : all.size());
        soft.assertThat(rooted.stream().map(PathReads::key)).as("a to-one path repeats no root")
                .doesNotHaveDuplicates();
        // Only a treated root is counted so, and it joins the to-many that list reads in a semi-join.
        if (treated || c.depth(EnumSet.of(Site.OR_TO_MANY)) == 0) {
            if (joinedTwice(c, Site.LIFT)) {
                soft.assertThatThrownBy(() -> CountJoins.assertAsListed(factory, query))
                        .as("a step joined twice").isInstanceOf(AssertionError.class)
                        .hasMessageContaining("row-changing joins of the count");
            } else {
                soft.check(() -> CountJoins.assertAsListed(factory, query));
            }
        }
        // A RIGHT join adds rows without a root, which have no key to page or export by (R-PAG-03).
        var paged = new ArrayList<>(terms);
        if (c.has(RIGHT)) {
            paged.add(0, Term.where(f -> f.isNotNull(kind.root().id())));
        }
        Reads.assertPaged(executor, soft, () -> query(paged), rooted, ids, PAGE,
                !kind.unwalked().test(c), "the query");
        soft.assertionErrorsCollected().forEach(error -> result.fail("read", shape,
                error.getMessage().replaceAll("\\s+", " ")));
        // Missing values on required paths give empty lists by construction. Check those against the fixture.
        if (c.depth(EnumSet.of(Site.NULL_IN_TO_MANY)) > 0) {
            result.nullCases++;
        } else if (all.isEmpty()) {
            result.empty++;
        }
        return all;
    }

    /**
     * Beside a lift of the same path, {@code list} joins an {@code or}'s {@code RIGHT} step below an {@code INNER} one
     * twice, and the lift reads neither, but a {@code LEFT} join of its own. In a row that the {@code RIGHT} join adds
     * it so finds no target, where it should share the join (R-FLT-27). A {@code notExists} does share it. A
     * root-id count leaves one of the two out.
     */
    // Open, not fixed here (D-419); drop this rule with its fix.
    private boolean joinedTwice(Case c, Site lift) {
        if (lift != Site.LIFT && lift != Site.LIFT_EXISTS) {
            return false;
        }
        int both = Math.min(c.depth(EnumSet.of(lift)), c.depth(EnumSet.of(Site.OR)));
        var steps = c.types().subList(Math.min(bound(), both), both);
        return steps.contains(INNER) && steps.lastIndexOf(RIGHT) > steps.indexOf(INNER);
    }

    private boolean joinedTwice(Case c) {
        return joinedTwice(c, Site.LIFT) || joinedTwice(c, Site.LIFT_EXISTS);
    }

    /** The steps of the path that every query of it joins, up to its last entity join. */
    private int bound() {
        return path.stream().filter(step -> step.bound() != null).mapToInt(path::indexOf).max().orElse(-1) + 1;
    }

    // ---- list's rows are right

    private void relate(String shape, Case c, List<Step> left, List<String> rows, Optional<Stray> stray) {
        List<Term> terms = terms(c);
        List<String> keys = rows.stream().map(PathReads::key).toList();
        int bound = bound();
        ordered(shape, c, keys);
        List<List<Place>> added = added(c, stray);
        List<String> pinned = added(c, added, true);
        same(ADDED, shape, pinned, rows.stream().filter(row -> key(row).equals("null")).toList());
        if (joinedTwice(c)) {
            result.pin(Defect.JOINED_TWICE);
        }
        if (!pinned.equals(added(c, added, false))) {
            result.pin(joinedTwice(c) ? Defect.LIFTED_NULL : Defect.ADDED_DROPPED);
        }
        if (kind.lone().test(c) && c.depth(EnumSet.of(Site.EXISTS)) > 0) {
            result.pin(Defect.BRANCH_REFUSED);
        }
        if (terms.size() > 1) {
            same("term order", shape, rows, rows(query(path, List.of(terms.get(1), terms.get(0)), terms).build()));
        }
        for (int at = 0; at < terms.size(); at++) {
            Read read = c.reads().get(at);
            List<Term> rest = terms.size() == 1 ? List.of() : List.of(terms.get(1 - at));
            String name = terms.size() == 1 ? "" : c.reads().get(1 - at).toString();
            var steps = c.types().subList(Math.min(bound, read.depth()), read.depth());
            if (Site.SUB_QUERIES.contains(read.site())) {
                List<String> not = keys("no " + c + at, and(term(read, path, true), rest));
                List<String> all = keys(name, rest);
                List<String> split = concat(keys, not);
                boolean twice = read.site() == Site.LIFT_EXISTS && joinedTwice(c, Site.LIFT_EXISTS);
                same("exists or notExists", shape, twice ? rooted(all) : all, twice ? rooted(split) : split);
                if (twice) {
                    // The added rows with a match that exists drops: notExists joins once, and rightly has none.
                    same("added rows of notExists", shape, added.stream().filter(row -> c.reads().stream()
                                    .allMatch(each -> holds(c, each, row, false) != each.equals(read)))
                            .map(row -> "null").toList(), not.stream().filter("null"::equals).toList());
                }
            }
            if (Site.SELECTED_ONLY.contains(read.site()) && steps.stream().allMatch(type -> type == LEFT
                    || type == RIGHT && read.site() == Site.LIFT)) {
                same("selected only", shape, keys(name, rest), keys);
            }
            if (read.site() == Site.EXISTS) {
                var split = and(Term.where(f -> f.or(a -> exists(a, read, path, 1), b -> exists(b, read, path, 2))),
                        rest);
                var branch = and(Term.where(f -> f.or(this::low, b -> exists(b, read, path, 1, 2))), rest);
                if (kind.lone().test(c)) {
                    refused(shape + " in two branches", () -> split, MqCode.MQ4016, Optional.empty(),
                            Optional.empty());
                    refused(shape + " in one branch", () -> branch, MqCode.MQ4016, Optional.empty(),
                            Optional.empty());
                } else {
                    same("exists of an or", shape, keys, keys("split " + c + at, split));
                    same("or with an exists", shape, union(keys, keys("low " + name, and(Term.where(this::low),
                            rest))), keys("or " + c + at, branch));
                }
            }
            if ((read.site() == Site.OR || read.site() == Site.OR_TO_MANY) && !c.has(RIGHT)) {
                boolean many = read.site() == Site.OR_TO_MANY;
                Term other = many ? path(kind.root().many(), i -> i.gte(kind.root().quantity(), 5), false)
                        : Term.where(this::low);
                same("or", shape, union(keys("eq " + c + at, and(Term.where(f -> f.eq(column(read, path), 2)), rest)),
                        keys((many ? "many " : "low ") + name, and(other, rest))), keys);
            }
        }
        if (c.has(INNER) || c.has(RIGHT) || c.depth(EnumSet.of(Site.NULL_IN_TO_MANY)) > 0) {
            List<Term> present = present(c, left);
            c.reads().forEach(read -> present.add(leftTerm(read, left)));
            List<String> expected = rows(query(left, present, present).build());
            if (stray.isPresent()) {
                strayed(shape, stray.get(), expected, rooted(rows));
            } else {
                same(PRESENT, shape, expected, rooted(rows));
            }
        }
    }

    /** {@code rows} are those {@code expected} and at least one more, each of a root whose path has a {@code stray}. */
    private void strayed(String shape, Stray stray, List<String> expected, List<String> rows) {
        var more = new ArrayList<>(rows);
        boolean every = expected.stream().allMatch(more::remove);
        if (!every || more.isEmpty() || !more.stream().allMatch(row ->
                strays(stray, kind.root().places().get().get(Long.valueOf(key(row)))))) {
            result.fail("not as " + Defect.OTHERS_KEPT + " says", shape,
                    "expected " + expected + " and more but " + rows);
        }
    }

    private boolean strays(Stray stray, Place root) {
        Place from = root;
        for (Step step : path.subList(0, stray.step() - 1)) {
            from = target(step, from);
        }
        return from != null && target(path.get(stray.step() - 1), from) == null && stray.target().apply(from) != null;
    }

    private long strays(Stray stray) {
        return kind.root().places().get().values().stream().filter(root -> strays(stray, root)).count();
    }

    /** How {@code c}'s query joins each step of the path, {@code LEFT} where none of its sites needs another type. */
    private List<JoinType> joined(Case c) {
        int inner = Math.max(bound(), c.depth(Site.INNER_JOINED));
        int right = Math.max(bound(), c.depth(Site.RIGHT_JOINED));
        return IntStream.rangeClosed(1, c.types().size()).mapToObj(step -> {
            JoinType type = c.types().get(step - 1);
            return !path.get(step - 1).embedded() && step <= (type == INNER ? inner : right) ? type : LEFT;
        }).toList();
    }

    /** A target at each step that {@code c} joins {@code INNER} or {@code RIGHT}, asked of a {@code LEFT} one. */
    private List<Term> present(Case c, List<Step> left) {
        List<JoinType> joined = joined(c);
        var present = new ArrayList<Term>();
        for (int step = 0; step < joined.size(); step++) {
            if (joined.get(step) != LEFT) {
                var column = left.get(step).column();
                present.add(Term.where(f -> f.isNotNull(column)));
            }
        }
        return present;
    }

    /**
     * The rows stand in the order asked for, a null code last and then by the root's id, which every paged read is
     * compared with. The query is run again to select the ordered columns.
     */
    private void ordered(String shape, Case c, List<String> keys) {
        List<Term> columns = c.reads().stream().filter(read -> read.site() == Site.ORDER)
                .map(read -> Term.select(column(read, path))).toList();
        List<String> rows = columns.isEmpty() ? keys
                : rows(query(path, Stream.concat(terms(c).stream(), columns.stream()).toList(), columns).build());
        Comparator<String> order = (a, b) -> 0;
        for (int at = 1; at <= columns.size(); at++) {
            int column = at;
            order = order.thenComparing(row -> row.split("\\|")[column].equals("null") ? Integer.MAX_VALUE
                    : Integer.parseInt(row.split("\\|")[column]));
        }
        // Where a row without a root stands among those of its code is the database's choice.
        if (!isSorted(rows, order)
                || !isSorted(rooted(rows), order.thenComparing(row -> Long.parseLong(key(row))))) {
            result.fail("order", shape, "listed in the order " + rows);
        }
        if (!rows.stream().map(PathReads::key).toList().equals(keys)) {
            result.fail("order", shape, "listed " + keys + " but with the ordered columns " + rows);
        }
    }

    private static boolean allLeft(List<JoinType> types) {
        return types.stream().allMatch(type -> type == LEFT);
    }

    private static boolean isSorted(List<String> rows, Comparator<String> order) {
        return rows.stream().sorted(order).toList().equals(rows);
    }

    /**
     * The rows that {@code c}'s {@code RIGHT} joins add, worked out from the fixture's rows without a query: one for
     * each target of the step that no row before it has, one its {@code on(...)} refuses included, and what the steps
     * after it find from there. A step with a {@code stray} finds that one too.
     */
    private List<List<Place>> added(Case c, Optional<Stray> stray) {
        var places = kind.root().places().get().values();
        List<List<Place>> rows = places.stream().map(List::of).toList();
        List<JoinType> joined = joined(c);
        for (int at = 0; at < path.size(); at++) {
            Step step = path.get(at);
            JoinType type = joined.get(at);
            Optional<Stray> found = stray.filter(known -> known.step() == path.indexOf(step) + 1);
            var next = new ArrayList<List<Place>>();
            var targets = new HashSet<Place>();
            for (List<Place> row : rows) {
                Place from = row.get(at);
                Place target = from == null ? null : found.map(Stray::target).orElse(step.target()).apply(from);
                targets.add(target);
                if (target != null || type == LEFT) {
                    next.add(append(row, target));
                }
            }
            if (type == RIGHT) {
                List<Place> none = Collections.nCopies(at + 1, null);
                places.stream().filter(place -> (found.isPresent() || step.value().apply(place) != null)
                        && !targets.contains(place)).forEach(place -> next.add(append(none, place)));
            }
            rows = next;
        }
        return rows.stream().filter(row -> row.get(0) == null).toList();
    }

    /** Those of {@code added} that {@code c} lists, as today's defects have it when {@code known}. */
    private List<String> added(Case c, List<List<Place>> added, boolean known) {
        return added.stream().filter(row -> c.reads().stream().allMatch(read -> holds(c, read, row, known)))
                .map(row -> "null" + c.reads().stream().map(read -> selected(c, read, row, known))
                        .collect(Collectors.joining())).toList();
    }

    private static List<Place> append(List<Place> row, Place place) {
        var appended = new ArrayList<>(row);
        appended.add(place);
        return appended;
    }

    private static Place target(Step step, Place from) {
        return from == null ? null : step.target().apply(from);
    }

    /** Whether {@code read}'s term is true in {@code row}, which has no root, so that no branch on the root is. */
    private boolean holds(Case c, Read read, List<Place> row, boolean known) {
        Integer joined = value(read.depth(), row.get(read.depth()));
        Integer below = value(read.depth(), below(row, read.depth()));
        return switch (read.site()) {
            case SELECT, CASE, ORDER, LIFT -> true;
            case FILTER -> isOneOrTwo(joined);
            case OR -> Objects.equals(joined, 2);
            // The semi-join finds a row by its root's id, so it keeps none without. Open, not fixed here (D-419).
            case OR_TO_MANY -> (treated || !known) && Objects.equals(joined, 2);
            case EXISTS, NESTED -> isOneOrTwo(below);
            case NESTED_OR -> {
                Step last = path.get(read.depth() - 1);
                int enclosing = path.indexOf(enclosing(read, path)) + 1;
                Integer before = value(enclosing, below(row, enclosing));
                yield (Objects.equals(before, 3) || before != null && Objects.equals(below, 1))
                        && (below != null || last.type() != RIGHT || last.embedded());
            }
            case IN_TO_MANY, NULL_IN_TO_MANY -> false;
            case LIFT_EXISTS -> isOneOrTwo(known && joinedTwice(c, read.site()) ? below : joined);
        };
    }

    private static boolean isOneOrTwo(Integer value) {
        return value != null && value <= 2;
    }

    /** What {@code read} selects in {@code row}, which has no root, as a row's text continues with it. */
    private String selected(Case c, Read read, List<Place> row, boolean known) {
        Integer joined = value(read.depth(), row.get(read.depth()));
        return switch (read.site()) {
            case SELECT -> "|" + joined;
            case CASE -> treated ? "|0" : Objects.equals(joined, 2) ? "|yes" : "|no";
            case LIFT -> {
                Integer lifted = known && joinedTwice(c, read.site()) ? value(read.depth(), below(row, read.depth()))
                        : joined;
                yield "|" + kind.root().places().get().values().stream().filter(place -> place.code().equals(lifted))
                        .count();
            }
            default -> "";
        };
    }

    private Integer value(int depth, Place place) {
        return place == null ? null : path.get(depth - 1).value().apply(place);
    }

    /** What a sub-query's own path finds at {@code depth} of {@code row}, from the root or the last entity join. */
    private Place below(List<Place> row, int depth) {
        int from = depth > bound() ? bound() : 0;
        Place place = row.get(from);
        for (Step step : path.subList(from, depth)) {
            place = target(step, place);
        }
        return place;
    }

    private void same(String relation, String shape, List<String> expected, List<String> actual) {
        if (!sorted(expected).equals(sorted(actual))) {
            result.fail(relation, shape, "expected " + sorted(expected) + " but " + sorted(actual));
        }
    }

    private static List<String> sorted(List<String> keys) {
        return keys.stream().sorted().toList();
    }

    private static List<String> concat(List<String> keys, List<String> more) {
        return Stream.concat(keys.stream(), more.stream()).toList();
    }

    /** {@code keys}, which can hold rows without a root, and those of {@code more} it lacks. */
    private static List<String> union(List<String> keys, List<String> more) {
        return concat(keys, more.stream().filter(key -> !keys.contains(key)).toList());
    }

    private static List<Term> and(Term term, List<Term> rest) {
        return Stream.concat(Stream.of(term), rest.stream()).toList();
    }

    /** The keys of {@code terms}' rows, listed once for each {@code name}. */
    private List<String> keys(String name, List<Term> terms) {
        return listed.computeIfAbsent(name, n -> rows(query(terms).build()).stream().map(PathReads::key).toList());
    }

    private List<String> rows(ModelQuery<E, Long, Object> query) {
        return executor.list(query, Limit.unlimited()).stream().map(String::valueOf).toList();
    }

    /** {@code rows} without those a {@code RIGHT} join adds. */
    private static List<String> rooted(List<String> rows) {
        return rows.stream().filter(row -> !key(row).equals("null")).toList();
    }

    /** {@code rows} in their order, each without a root as such a row alone. */
    private static List<String> inOrder(List<String> rows) {
        return rows.stream().map(row -> key(row).equals("null") ? "null" : row).toList();
    }

    private static String key(String row) {
        return row.split("\\|", 2)[0];
    }

    // ---- queries

    private ModelQuery.Builder<E, Long, Object> query(List<Term> terms) {
        return query(path, terms, terms);
    }

    /**
     * A query of {@code terms} over {@code path} whose rows hold the key and then what {@code read}, the same terms,
     * select.
     */
    @SuppressWarnings("unchecked")
    private ModelQuery.Builder<E, Long, Object> query(List<Step> path, List<Term> terms,
            List<Term> read) {
        Root<E> root = kind.root();
        List<SelectField<Object, ?>> select = selected(terms);
        List<SelectField<Object, ?>> values = selected(read);
        List<OrderField<Object, ?>> order = Stream.concat(terms.stream().flatMap(term -> term.order().stream()),
                Stream.of(root.id().asc())).toList();
        ModelQuery.Builder<E, Long, Object> builder = ModelQuery.builder(root.table(),
                        row -> (Object) SourceJoinExecutionTest.text(values.stream().map(row::get).toArray()))
                .select(SelectSet.of(select.toArray(SelectField[]::new))).primaryKey(PrimaryKey.of(root.id()))
                .orderBy(order.toArray(OrderField[]::new));
        UnaryOperator<Filters<Object>> where = f -> {
            Filters<Object> all = f;
            for (Term term : terms) {
                all = term.where().apply(all);
            }
            return all;
        };
        builder = builder.where(where);
        for (Step step : path) {
            if (step.bound() != null) {
                builder = builder.joinEntity(step.bound());
            }
        }
        return builder;
    }

    private List<SelectField<Object, ?>> selected(List<Term> terms) {
        return Stream.concat(Stream.of((SelectField<Object, ?>) kind.root().id()),
                terms.stream().flatMap(term -> term.selected().stream())).distinct().toList();
    }

    private List<Term> terms(Case c) {
        return c.reads().stream().map(read -> term(read, path, false)).toList();
    }

    private static OrderedColumnField<Object, ?, Integer> column(Read read, List<Step> path) {
        return path.get(read.depth() - 1).column();
    }

    /** The step before the one read, or that itself after no join, whose rows no {@code exists} looks for. */
    private static Step enclosing(Read read, List<Step> path) {
        Step before = path.get(Math.max(0, read.depth() - 2));
        return before.bound() == null ? before : path.get(read.depth() - 1);
    }

    private Filters<Object> low(Filters<Object> f) {
        return f.lte(kind.root().id(), LOW);
    }

    private static Filters<Object> exists(Filters<Object> f, Read read, List<Step> path, Integer... codes) {
        return f.exists(path.get(read.depth() - 1).table(), i -> i.in(column(read, path), List.of(codes)));
    }

    /** A missing target can satisfy isNull only if every step that needs a row has one. */
    private boolean missing(Place place, int depth) {
        for (Step step : path.subList(0, depth)) {
            place = target(step, place);
            if (place == null && !step.embedded() && step.type() != LEFT) {
                return false;
            }
        }
        return value(depth, place) == null;
    }

    /**
     * {@code read} over the all-{@code LEFT} path, as {@code path} reads it: a {@code RIGHT} step stays one in an
     * {@code or} within a sub-query too, where it drops the enclosing row without a target.
     */
    private Term leftTerm(Read read, List<Step> left) {
        Step last = path.get(read.depth() - 1);
        if (read.site() == Site.NULL_IN_TO_MANY) {
            // Work out the missing values from the fixture, independently of the custom predicate.
            var keys = kind.root().places().get().values().stream().filter(p -> missing(p, read.depth()))
                    .map(Place::id).toList();
            return Term.where(f -> f.in(kind.root().id(), keys.isEmpty() ? List.of(-1L) : keys)
                    .exists(kind.root().many(), i -> i.gte(kind.root().quantity(), 5)));
        }
        if (read.site() != Site.NESTED_OR || last.type() != RIGHT || last.embedded()) {
            return term(read, left, false);
        }
        Step enclosing = enclosing(read, left);
        var column = column(read, left);
        return path(enclosing.table(), i -> i.exists(enclosing.table(),
                j -> j.or(a -> a.eq(enclosing.column(), 3), b -> b.eq(column, 1)).isNotNull(column)), false);
    }

    /** What {@code read} adds to a query, an {@code exists} negated when {@code not}. */
    private Term term(Read read, List<Step> path, boolean not) {
        var column = column(read, path);
        var table = path.get(read.depth() - 1).table();
        Step enclosing = enclosing(read, path);
        return switch (read.site()) {
            case SELECT -> Term.select(column);
            // A condition of a CASE may not read a treat, only its result (R-VND-26).
            case CASE -> Term.select(treated ? Expr.cases(Object.class, Integer.class).when(this::low, column)
                    .otherwise(0) : Expr.cases(Object.class, String.class).when(f -> f.eq(column, 2), "yes")
                    .otherwise("no"));
            case ORDER -> new Term(List.of(), f -> f, List.of(column.asc().nullsLast()));
            case LIFT -> Term.select(lift(column));
            case FILTER -> Term.where(f -> f.in(column, List.of(1, 2)));
            case OR -> Term.where(f -> f.or(a -> a.eq(column, 2), this::low));
            // A statement with a treat joins the to-many, which repeats the root (R-EXE-16), so it asks by exists.
            case OR_TO_MANY -> Term.where(f -> f.or(a -> a.eq(column, 2), b -> treated
                    ? b.exists(kind.root().many(), i -> i.gte(kind.root().quantity(), 5))
                    : b.gte(kind.root().quantity(), 5)));
            case EXISTS -> path(table, i -> i.or(a -> a.eq(column, 1), b -> b.eq(column, 2)), not);
            case NESTED -> path(enclosing.table(), i -> i.exists(table, j -> j.in(column, List.of(1, 2))), not);
            case NESTED_OR -> path(enclosing.table(), i -> i.exists(enclosing.table(),
                    j -> j.or(a -> a.eq(enclosing.column(), 3), b -> b.eq(column, 1))), not);
            case IN_TO_MANY -> path(kind.root().many(), i -> i.gte(kind.root().quantity(), 5)
                    .add((ctx, cb) -> cb.isNotNull(column.path(ctx))), not);
            case NULL_IN_TO_MANY -> path(kind.root().many(), i -> i.gte(kind.root().quantity(), 5)
                    .add((ctx, cb) -> cb.isNull(column.path(ctx))), not);
            case LIFT_EXISTS -> liftExists(kind.root().table(), column, not);
        };
    }

    private static Term path(TableField<?, ?> table, UnaryOperator<Filters<Object>> inner, boolean not) {
        return Term.where(f -> not ? f.notExists(table, inner) : f.exists(table, inner));
    }

    /** How many stops have the path's code, a stop of the root's own entity counted from a root of its own. */
    private SelectField<Object, Long> lift(ColumnField<Object, ?, Integer> column) {
        return lift(kind.root().table(), column);
    }

    private static <R> SelectField<Object, Long> lift(TableField<R, R> rows, ColumnField<Object, ?, Integer> column) {
        var code = ColumnField.of(Integer.class, rows, "code", Integer.class);
        return Correlated.count(Object.class, SubSelect.of(code),
                (s, outer) -> s.compare(code, Op.EQ, outer.column(column)));
    }

    /** Whether a stop with the path's code, 1 or 2, exists: a code of 3, a closed target and none have no such stop. */
    private static <R> Term liftExists(TableField<R, R> rows, ColumnField<Object, ?, Integer> column, boolean not) {
        var code = ColumnField.of(Integer.class, rows, "code", Integer.class);
        BiFunction<Filters<Integer>, Outer<Object, Integer>, Filters<Integer>> same =
                (s, outer) -> s.compare(code, Op.EQ, outer.column(column)).in(code, List.of(1, 2));
        return Term.where(f -> not ? f.notExists(SubSelect.of(code), same) : f.exists(SubSelect.of(code), same));
    }
}
