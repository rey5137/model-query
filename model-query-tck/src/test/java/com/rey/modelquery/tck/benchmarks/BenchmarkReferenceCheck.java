package com.rey.modelquery.tck.benchmarks;

import static com.rey.modelquery.jpa.DifferentialHooks.Reference.CHILD_KEY_WITHOUT_JOIN;
import static com.rey.modelquery.jpa.DifferentialHooks.Reference.FLAT_AND_DIRECT_MAPPING;

import com.rey.modelquery.jpa.DifferentialHooks;
import com.rey.modelquery.jpa.DifferentialHooks.Mapping;
import com.rey.modelquery.jpa.DifferentialHooks.Reference;
import com.rey.modelquery.tck.benchmarks.BenchmarkDatabase.StatementCapture;
import com.rey.modelquery.tck.benchmarks.FetchPlanBenchmark.FpState;
import com.rey.modelquery.tck.benchmarks.FetchPlanQueries.SaleWithLines;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.hibernate.SessionFactory;

final class BenchmarkReferenceCheck {
    static final String DEFAULT_TIME_ROUTE = "full_d_planWithLines";
    static final String TIME_ROUTE_PROPERTY = "benchmarks.time.route";

    private static final Pattern PARENT_JOIN = Pattern.compile("\\bjoin\\s+sale\\b", Pattern.CASE_INSENSITIVE);

    private record Route(BiFunction<FetchPlanBenchmark, FpState, List<SaleWithLines>> run,
                         Mapping optimisedMapping, Set<Reference> switches) {}

    record Observation(Mapping mapping, List<String> childSql) {}

    private static final Set<Reference> MAPPING_ONLY = Set.of(FLAT_AND_DIRECT_MAPPING);
    private static final Set<Reference> MAPPING_AND_CHILD_KEY = Set.of(FLAT_AND_DIRECT_MAPPING, CHILD_KEY_WITHOUT_JOIN);
    private static final Map<String, Route> ROUTES = Map.of(
            "full_b_parentOnlyNoPlan",
            new Route(FetchPlanBenchmark::full_b_parentOnlyNoPlan, Mapping.FLAT_LIST, MAPPING_ONLY),
            "full_c_parentPlanNoChild",
            new Route(FetchPlanBenchmark::full_c_parentPlanNoChild, Mapping.DIRECT_FETCH, MAPPING_ONLY),
            DEFAULT_TIME_ROUTE,
            new Route(FetchPlanBenchmark::full_d_planWithLines, Mapping.DIRECT_FETCH, MAPPING_AND_CHILD_KEY),
            "page_b_parentOnlyNoPlan",
            new Route(FetchPlanBenchmark::page_b_parentOnlyNoPlan, Mapping.FLAT_LIST, MAPPING_ONLY),
            "page_d_planWithLines",
            new Route(FetchPlanBenchmark::page_d_planWithLines, Mapping.DIRECT_FETCH, MAPPING_AND_CHILD_KEY));

    private BenchmarkReferenceCheck() {}

    static void requireSupported(String timeRoute, Reference[] references) {
        Route route = ROUTES.get(timeRoute);
        for (Reference reference : references) {
            if (route == null || !route.switches().contains(reference)) {
                throw new IllegalArgumentException("Unsupported benchmark route/switch pair: " + timeRoute
                        + " / " + reference);
            }
        }
    }

    static void verify(String timeRoute, Reference[] references, SessionFactory factory, StatementCapture capture) {
        Route route = ROUTES.get(timeRoute);
        verify(timeRoute, references, switches -> observe(route, switches, factory, capture));
    }

    static void verify(String timeRoute, Reference[] references, Function<Reference[], Observation> observe) {
        Route route = ROUTES.get(timeRoute);
        Observation reference = observe.apply(references);
        for (Reference isolated : references) {
            Reference[] otherSwitches = Arrays.stream(references).filter(value -> value != isolated)
                    .toArray(Reference[]::new);
            Observation enabled = observe.apply(otherSwitches);
            if (!changesPath(route, isolated, enabled, reference)) {
                throw new IllegalStateException("Benchmark route/switch pair did not change the expected path: "
                        + timeRoute + " / " + isolated);
            }
        }
        if (references.length > 1) {
            Observation optimised = observe.apply(new Reference[0]);
            for (Reference requested : references) {
                if (!changesPath(route, requested, optimised, reference)) {
                    throw new IllegalStateException("Benchmark route did not change the expected path with all "
                            + "requested switches: " + timeRoute + " / " + requested);
                }
            }
        }
        for (Reference isolated : references) {
            System.out.printf("Verified benchmark path change for %s / %s%n", timeRoute, isolated);
        }
    }

    private static boolean changesPath(Route route, Reference switched, Observation enabled, Observation reference) {
        return switch (switched) {
            case FLAT_AND_DIRECT_MAPPING ->
                    enabled.mapping() == route.optimisedMapping() && reference.mapping() == Mapping.GENERAL_LIST;
            case CHILD_KEY_WITHOUT_JOIN ->
                    !enabled.childSql().isEmpty() && !reference.childSql().isEmpty()
                            && enabled.childSql().stream().noneMatch(PARENT_JOIN.asPredicate())
                            && reference.childSql().stream().allMatch(PARENT_JOIN.asPredicate());
            default -> throw new IllegalArgumentException("No path check for " + switched);
        };
    }

    private static Observation observe(Route route, Reference[] references, SessionFactory factory,
                                       StatementCapture capture) {
        var mappings = EnumSet.noneOf(Mapping.class);
        var state = new FpState(() -> {
            if (mappings.isEmpty()) {
                mappings.add(DifferentialHooks.mappingInProgress());
            }
        }, references);
        state.sessions = factory;
        capture.clear();
        var rows = route.run().apply(new FetchPlanBenchmark(), state);
        var childSql = FetchPlanBenchmark.lineCount(rows) == 0 ? List.<String>of()
                : capture.captured().stream().filter(sql -> sql.contains("from sale_line ")).toList();
        return new Observation(mappings.stream().findFirst().orElse(null), childSql);
    }
}
