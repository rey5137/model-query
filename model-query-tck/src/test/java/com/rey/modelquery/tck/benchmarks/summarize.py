#!/usr/bin/env python3
"""Compare raw fetch-plan JMH samples from two runs on the same machine."""

import argparse
import json
import math
import statistics
from pathlib import Path

CONFIDENCE = 0.999
METRICS = (("time", "ms/op"), ("allocation", "B/op"))
# Allocation per operation is near-deterministic, so a Welch bound on it rejects shifts of a fraction of a percent;
# it passes within this relative tolerance instead. Time keeps the Welch bound.
ALLOCATION_TOLERANCE = 0.02
SETTINGS = (
    "mode", "threads", "forks", "warmupIterations", "warmupTime", "warmupBatchSize",
    "measurementIterations", "measurementTime", "measurementBatchSize",
)
HIBERNATE_VERSION = "7.4.11.Final"
HIBERNATE_ARG = "-Dbenchmarks.hibernate.version="
RELEASE_BASELINE = f"performance-{HIBERNATE_VERSION}-final-fix-7.4.json"
RELEASE_ROUTES = frozenset((
    "full_a_jdbcParentAndLines", "full_b_parentOnlyNoPlan", "full_c_parentPlanNoChild",
    "full_d_planWithLines", "full_e_handComposedFlat", "full_f_jdbcLibraryShape",
    "page_a_jdbcParentAndLines", "page_b_parentOnlyNoPlan", "page_d_planWithLines",
    "page_e_handComposedFlat", "page_f_jdbcLibraryShape",
))
INFORMATIONAL_ROUTES = frozenset((
    "full_g_jpaEntitiesJoinFetch", "full_h_jpaProjectionTwoQueries",
    "page_g_jpaEntitiesJoinFetch", "page_h_jpaProjectionTwoQueries",
))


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


def read_rows(path, allowed, ignored):
    rows = {}
    for row in json.loads(path.read_text()):
        qualified_name = row["benchmark"]
        if not isinstance(qualified_name, str):
            raise ValueError(f"{path}: expected a benchmark name")
        _, benchmark, route = qualified_name.rsplit(".", 2)
        if benchmark == "FetchPlanBenchmark" and route in ignored:
            continue
        if benchmark != "FetchPlanBenchmark" or route not in allowed or route in rows:
            raise ValueError(f"{path}: unexpected or repeated benchmark {qualified_name}")
        rows[route] = row
    return rows


def require_hibernate(row, legacy_release=False):
    versions = [arg.removeprefix(HIBERNATE_ARG) for arg in row["jvmArgs"]
                if isinstance(arg, str) and arg.startswith(HIBERNATE_ARG)]
    if legacy_release and not versions:
        # The archived release run identifies its Hibernate version in the filename.
        return
    if versions != [HIBERNATE_VERSION]:
        found = ", ".join(versions) or "no recorded version"
        raise ValueError(f"{row['benchmark']}: expected Hibernate {HIBERNATE_VERSION}, found {found}")


def read_report(path, *, baseline=False):
    rows = read_rows(path, RELEASE_ROUTES, INFORMATIONAL_ROUTES)
    missing = RELEASE_ROUTES - rows.keys()
    if missing:
        raise ValueError(f"{path}: missing release routes: {', '.join(sorted(missing))}")
    runs = {}
    for route, row in rows.items():
        # A baseline named for its Hibernate version (the archived release run, or the old spike harness run beside
        # the new one) may lack the version argument.
        require_hibernate(row, legacy_release=baseline and (path.name == RELEASE_BASELINE
                                                            or HIBERNATE_VERSION in path.name))
        settings = tuple(row[key] for key in SETTINGS)
        time = samples(row, row["primaryMetric"], "ms/op")
        alloc = samples(row, row["secondaryMetrics"]["gc.alloc.rate.norm"], "B/op")
        runs[route] = (settings, (time, alloc))
    return runs


def samples(row, metric, unit):
    raw = metric["rawData"]
    if (metric["scoreUnit"] != unit or len(raw) != row["forks"]
            or any(len(fork) != row["measurementIterations"] for fork in raw)):
        raise ValueError(f"{row['benchmark']}: incomplete or unexpected {unit} samples")
    values = [sample for fork in raw for sample in fork]
    if len(values) < 2 or any(not math.isfinite(value) or value <= 0 for value in values):
        raise ValueError(f"{row['benchmark']}: need at least two positive, finite {unit} samples")
    return values


def compare(baseline, current):
    lines = [
        "| Route | Metric | Baseline | Now | Ratio | Welch bound on now − baseline | Pass (time: bound holds 0; allocation: within 2%) |",
        "|---|---|---:|---:|---:|---:|---|",
    ]
    passed = True
    for route in sorted(baseline):
        before = baseline[route]
        after = current[route]
        if before[0] != after[0]:
            raise ValueError(f"{route}: runs used different JMH settings")
        for index, (metric, unit) in enumerate(METRICS):
            prior = statistics.fmean(before[1][index])
            now = statistics.fmean(after[1][index])
            _, lower, upper = welch(after[1][index], before[1][index])
            ratio = now / prior
            ok = (abs(ratio - 1) <= ALLOCATION_TOLERANCE if metric == "allocation"
                  else lower <= 0 <= upper)
            status = "yes" if ok else "no"
            passed &= ok
            lines.append(
                f"| {route} | {metric} ({unit}) | {prior:.6g} | {now:.6g} | {ratio:.6f}× | "
                f"[{lower:.6g}, {upper:.6g}] | {status} |"
            )
    return "\n".join(lines), passed


def informational_sample(row, key, unit):
    if row is None:
        return "missing"
    try:
        require_hibernate(row)
        metric = row[key] if key == "primaryMetric" else row["secondaryMetrics"][key]
        return f"{statistics.fmean(samples(row, metric, unit)):.6g}"
    except (ValueError, TypeError, KeyError, ArithmeticError):
        return "unavailable"


def informational_table(path):
    try:
        rows = read_rows(path, INFORMATIONAL_ROUTES, RELEASE_ROUTES)
    except (OSError, ValueError, TypeError, KeyError) as exc:
        return f"Informational report unavailable: {exc}"
    lines = ["| Informational route | Time (ms/op) | Allocation (B/op) |", "|---|---:|---:|"]
    for route in sorted(INFORMATIONAL_ROUTES):
        row = rows.get(route)
        time = informational_sample(row, "primaryMetric", "ms/op")
        alloc = informational_sample(row, "gc.alloc.rate.norm", "B/op")
        lines.append(f"| {route} | {time} | {alloc} |")
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("current", type=Path)
    parser.add_argument("--informational", type=Path, help="separate JPQL results to display beside the comparison")
    args = parser.parse_args()
    try:
        table, passed = compare(read_report(args.baseline, baseline=True), read_report(args.current))
    except (OSError, ValueError, TypeError, KeyError) as exc:
        parser.exit(1, f"{exc}\n")
    print(table)
    if args.informational is not None:
        print()
        print(informational_table(args.informational))
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
