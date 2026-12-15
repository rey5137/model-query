#!/usr/bin/env python3
"""Compare raw JMH samples from two runs on the same machine."""

import argparse
import json
import math
import statistics
from pathlib import Path

CONFIDENCE = 0.999
METRICS = (("time", "ms/op"), ("allocation", "B/op"))
# Allocation per operation is near-deterministic. Allow an increase up to this limit (D-273).
MAX_ALLOCATION_INCREASE = 0.02
SETTINGS = (
    "mode", "threads", "forks", "warmupIterations", "warmupTime", "warmupBatchSize",
    "measurementIterations", "measurementTime", "measurementBatchSize",
)
HIBERNATE_VERSION = "7.4.11.Final"
HIBERNATE_ARG = "-Dbenchmarks.hibernate.version="
REFERENCE_ARG = "-Dbenchmarks.reference="
PREFLIGHT_ROUTE_ARG = "-Dbenchmarks.preflight.route="
DEFAULT_TIME_ROUTE = "full_d_planWithLines"
RELEASE_ROUTES = frozenset((
    "full_a_jdbcParentAndLines", "full_b_parentOnlyNoPlan", "full_c_parentPlanNoChild",
    "full_d_planWithLines", "full_e_handComposedFlat", "full_f_jdbcLibraryShape",
    "page_a_jdbcParentAndLines", "page_b_parentOnlyNoPlan", "page_d_planWithLines",
    "page_e_handComposedFlat", "page_f_jdbcLibraryShape",
))
INFORMATIONAL_ROUTES = frozenset((
    "full_g_jpaEntitiesJoinFetch", "full_h_jpaProjectionTwoQueries",
    "page_g_jpaEntitiesJoinFetch", "page_h_jpaProjectionTwoQueries", "page_p_salesWithPromotions",
))
KEY_JOIN_ROUTES = {
    f"key_join_{method}": method for method in ("page", "count", "inlineTotal", "groupedCount", "export")
}
KEY_JOIN_FIXTURE_ARGS = (
    "-Dbenchmarks.vendor=", "-Dbenchmarks.db.version=", "-Dbenchmarks.keyjoin.skus=",
    "-Dbenchmarks.keyjoin.anchorIndex=",
)


# The Student t quantile and Welch bounds from the RFC 0019 reducer.
def _betacf(a, b, x):
    """Continued fraction for the regularized incomplete beta (Numerical Recipes 6.4)."""
    tiny = 1e-300
    qab, qap, qam = a + b, a + 1.0, a - 1.0
    c, d = 1.0, 1.0 - qab * x / qap
    d = 1.0 / (d if abs(d) > tiny else tiny)
    h = d
    for m in range(1, 300):
        m2 = 2 * m
        aa = m * (b - m) * x / ((qam + m2) * (a + m2))
        d = 1.0 + aa * d
        d = 1.0 / (d if abs(d) > tiny else tiny)
        c = 1.0 + aa / c
        c = c if abs(c) > tiny else tiny
        h *= d * c
        aa = -(a + m) * (qab + m) * x / ((a + m2) * (qap + m2))
        d = 1.0 + aa * d
        d = 1.0 / (d if abs(d) > tiny else tiny)
        c = 1.0 + aa / c
        c = c if abs(c) > tiny else tiny
        delta = d * c
        h *= delta
        if abs(delta - 1.0) < 1e-14:
            break
    return h


def _betai(a, b, x):
    if x <= 0.0:
        return 0.0
    if x >= 1.0:
        return 1.0
    ln = math.lgamma(a + b) - math.lgamma(a) - math.lgamma(b) + a * math.log(x) + b * math.log(1.0 - x)
    front = math.exp(ln)
    if x < (a + 1.0) / (a + b + 2.0):
        return front * _betacf(a, b, x) / a
    return 1.0 - front * _betacf(b, a, 1.0 - x) / b


def t_cdf(t, df):
    p = 0.5 * _betai(df / 2.0, 0.5, df / (df + t * t))
    return 1.0 - p if t >= 0 else p


def t_quantile(p, df):
    """Inverse Student t CDF by bisection; p in (0.5, 1)."""
    lo, hi = 0.0, 1000.0
    for _ in range(200):
        mid = (lo + hi) / 2.0
        if t_cdf(mid, df) < p:
            lo = mid
        else:
            hi = mid
    return (lo + hi) / 2.0


def welch(a, b, confidence=CONFIDENCE):
    """mean(a) - mean(b) with its one-sided (lower, upper) bounds at `confidence`."""
    na, nb = len(a), len(b)
    va, vb = statistics.variance(a) / na, statistics.variance(b) / nb
    diff = statistics.fmean(a) - statistics.fmean(b)
    se = math.sqrt(va + vb)
    if se == 0.0:
        return diff, diff, diff
    df = (va + vb) ** 2 / (va * va / (na - 1) + vb * vb / (nb - 1))
    t = t_quantile(confidence, df)
    return diff, diff - t * se, diff + t * se


def read_rows(path, allowed, ignored, *, benchmark_class="FetchPlanBenchmark"):
    rows = {}
    for row in json.loads(path.read_text()):
        qualified_name = row["benchmark"]
        if not isinstance(qualified_name, str):
            raise ValueError(f"{path}: expected a benchmark name")
        _, benchmark, route = qualified_name.rsplit(".", 2)
        if benchmark == benchmark_class and route in ignored:
            continue
        if benchmark != benchmark_class or route not in allowed or route in rows:
            raise ValueError(f"{path}: unexpected or repeated benchmark {qualified_name}")
        rows[route] = row
    return rows


def run_arguments(row, prefix):
    return [arg.removeprefix(prefix) for arg in row["jvmArgs"] if isinstance(arg, str) and arg.startswith(prefix)]


def require_hibernate(row, hibernate):
    versions = run_arguments(row, HIBERNATE_ARG)
    if versions != [hibernate]:
        found = ", ".join(versions) or "no recorded version"
        raise ValueError(f"{row['benchmark']}: expected Hibernate {hibernate}, found {found}")


def read_report(path, hibernate, *, reference, time_route):
    method = KEY_JOIN_ROUTES.get(time_route)
    required = {method} if method else RELEASE_ROUTES
    rows = (read_rows(path, required, (), benchmark_class="KeyJoinBenchmark") if method
            else read_rows(path, required, INFORMATIONAL_ROUTES))
    missing = required - rows.keys()
    if missing:
        raise ValueError(f"{path}: missing release routes: {', '.join(sorted(missing))}")
    runs = {}
    switches = set()
    for route, row in rows.items():
        require_hibernate(row, hibernate)
        arguments = run_arguments(row, REFERENCE_ARG)
        if len(arguments) != 1 or bool(arguments[0].strip()) != reference:
            side = "reference" if reference else "optimised"
            raise ValueError(f"{row['benchmark']}: expected recorded {side} switches")
        if method:
            form = "GUARDED" if reference else "PROVED"
            if arguments != (["KEY_JOIN_PROOF"] if reference else [""]) or row.get("params", {}).get("form") != form:
                raise ValueError(f"{row['benchmark']}: expected key-join form {form} and its reference setting")
        if reference or method:
            preflight_routes = run_arguments(row, PREFLIGHT_ROUTE_ARG)
            if preflight_routes != [time_route]:
                found = ", ".join(preflight_routes) or "no recorded route"
                raise ValueError(f"{row['benchmark']}: expected preflight route {time_route}, found {found}")
        switches.add(arguments[0])
        settings = tuple(row[key] for key in SETTINGS)
        time = samples(row, row["primaryMetric"], "ms/op")
        alloc = samples(row, row["secondaryMetrics"]["gc.alloc.rate.norm"], "B/op")
        fixture = key_join_fixture(row) if method else None
        runs[time_route if method else route] = (settings, (time, alloc), fixture)
    if len(switches) != 1:
        raise ValueError(f"{path}: routes used different reference switches")
    return runs


def key_join_fixture(row):
    values = []
    for arg in KEY_JOIN_FIXTURE_ARGS:
        recorded = run_arguments(row, arg)
        if len(recorded) != 1 or not recorded[0].strip():
            raise ValueError(f"{row['benchmark']}: expected one key-join fixture setting {arg}")
        values.append(recorded[0])
    vendor, version, skus, anchor_index = values
    if (vendor not in ("postgresql", "mysql") or not skus.isdecimal() or int(skus) <= 0
            or anchor_index not in ("true", "false")):
        raise ValueError(f"{row['benchmark']}: invalid key-join fixture settings {values}")
    return vendor, version, int(skus), anchor_index


def samples(row, metric, unit):
    raw = metric["rawData"]
    if (metric["scoreUnit"] != unit or len(raw) != row["forks"]
            or any(len(fork) != row["measurementIterations"] for fork in raw)):
        raise ValueError(f"{row['benchmark']}: incomplete or unexpected {unit} samples")
    values = [sample for fork in raw for sample in fork]
    if len(values) < 2 or any(not math.isfinite(value) or value <= 0 for value in values):
        raise ValueError(f"{row['benchmark']}: need at least two positive, finite {unit} samples")
    return values


def compare(baseline, current, time_route, minimum_speedup):
    lines = [
        f"Time claim for `{time_route}`: {minimum_speedup:g}× speedup over reference at 99.9% confidence.",
        f"Allocation may be at most {MAX_ALLOCATION_INCREASE:.0%} more than the reference per operation.",
        "",
        "| Route | Metric | Reference | Optimised | Optimised / reference | Welch bounds on gain (ms/op) | Result |",
        "|---|---|---:|---:|---:|---:|---|",
    ]
    passed = True
    for route in sorted(baseline):
        before = baseline[route]
        after = current[route]
        if route in KEY_JOIN_ROUTES and before[2] != after[2]:
            raise ValueError(f"{route}: runs used different key-join fixtures {before[2]} and {after[2]}")
        if before[0] != after[0]:
            raise ValueError(f"{route}: runs used different JMH settings")
        for index, (metric, unit) in enumerate(METRICS):
            prior = statistics.fmean(before[1][index])
            now = statistics.fmean(after[1][index])
            ratio = now / prior
            bounds = "—"
            if metric == "allocation":
                within_limit = now <= prior * (1 + MAX_ALLOCATION_INCREASE)
                status = "pass" if within_limit else f"fail (more than {MAX_ALLOCATION_INCREASE:.0%} above reference)"
            elif route != time_route:
                status = "info only"
            else:
                # Test reference / claimed speedup minus optimised, including variance on both sides.
                target = [sample / minimum_speedup for sample in before[1][index]]
                _, lower, upper = welch(target, after[1][index])
                bounds = f"[{lower:.6g}, {upper:.6g}]"
                if lower > 0:
                    status = "pass"
                elif upper < 0:
                    status = "fail (claim falls outside the bound)"
                else:
                    status = "inconclusive (rerun)"
            passed &= status in ("pass", "info only")
            lines.append(
                f"| {route} | {metric} ({unit}) | {prior:.6g} | {now:.6g} | {ratio:.6f}× | "
                f"{bounds} | {status} |"
            )
    return "\n".join(lines), passed


def informational_sample(row, key, unit, hibernate):
    if row is None:
        return "missing"
    try:
        require_hibernate(row, hibernate)
        metric = row[key] if key == "primaryMetric" else row["secondaryMetrics"][key]
        return f"{statistics.fmean(samples(row, metric, unit)):.6g}"
    except (ValueError, TypeError, KeyError, ArithmeticError):
        return "unavailable"


def informational_table(path, hibernate):
    try:
        rows = read_rows(path, INFORMATIONAL_ROUTES, RELEASE_ROUTES)
    except (OSError, ValueError, TypeError, KeyError) as exc:
        return f"Informational report unavailable: {exc}"
    lines = ["| Informational route | Time (ms/op) | Allocation (B/op) |", "|---|---:|---:|"]
    for route in sorted(INFORMATIONAL_ROUTES):
        row = rows.get(route)
        time = informational_sample(row, "primaryMetric", "ms/op", hibernate)
        alloc = informational_sample(row, "gc.alloc.rate.norm", "B/op", hibernate)
        lines.append(f"| {route} | {time} | {alloc} |")
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path, nargs="?")
    parser.add_argument("optimised", type=Path, nargs="?")
    parser.add_argument("--hibernate", default=HIBERNATE_VERSION)
    parser.add_argument("--time-route", choices=sorted(RELEASE_ROUTES | KEY_JOIN_ROUTES.keys()),
                        default=DEFAULT_TIME_ROUTE)
    parser.add_argument("--minimum-speedup", type=float, default=1.0)
    parser.add_argument("--informational", type=Path, help="separate JPQL results to display beside the comparison")
    args = parser.parse_args()
    if not math.isfinite(args.minimum_speedup) or args.minimum_speedup < 1.0:
        parser.error("--minimum-speedup must be a finite number at least 1")
    if args.optimised is None:
        # An informational run alone (page_p): no comparison, so nothing here can pass or fail.
        if args.reference is not None or args.informational is None:
            parser.error("give the reference and optimised reports, or --informational alone")
        print(informational_table(args.informational, args.hibernate))
        return 0
    try:
        reference = read_report(args.reference, args.hibernate, reference=True, time_route=args.time_route)
        optimised = read_report(args.optimised, args.hibernate, reference=False, time_route=args.time_route)
        table, passed = compare(reference, optimised, args.time_route, args.minimum_speedup)
    except (OSError, ValueError, TypeError, KeyError) as exc:
        parser.exit(1, f"{exc}\n")
    print(table)
    if args.informational is not None:
        print()
        print(informational_table(args.informational, args.hibernate))
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
