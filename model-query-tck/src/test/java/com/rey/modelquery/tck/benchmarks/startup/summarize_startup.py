"""Summarise independent JVM forks. Each bootstrap draw retains the whole T/W pair."""

import json
import random
import re
import argparse
from fractions import Fraction
from pathlib import Path
from statistics import median, quantiles

SIZES = (10, 100, 500)


def point(rows, n):
    if not rows or any(type(row[k]) is not int or row[k] <= 0 for row in rows
                       for k in ("t_ns", "w_ns", "executor_ns")):
        raise ValueError("Missing or invalid fork")
    result = {"forks": rows}
    for key in ("t", "w", "executor"):
        values = [row[key + "_ns"] / 1e6 for row in rows]
        center = median(values)
        result[key + "_ms"] = center
        result[key + "_mad_ms"] = median(abs(x - center) for x in values)
    result["p_ms"] = median((r["t_ns"] - r["w_ns"]) / (n * 1e6) for r in rows)
    return result


def slopes(times):
    a, b, c = times
    return (b - a) / 90, (c - b) / 400


def median_time(rows):
    times = sorted(row["t_ns"] for row in rows)
    middle = len(times) // 2
    return Fraction(times[(len(times) - 1) // 2] + times[middle]) / 2


def ratio(times):
    low, mid, high = times
    return (high - mid) * 90 / ((mid - low) * 400) if mid > low else None


def summary(groups, line, mode="paired", draws=10000, rerun=False):
    points = {n: point(groups[n], n) for n in SIZES}
    times = [median_time(groups[n]) for n in SIZES]
    observed = ratio(times)
    a, b = slopes(times)
    rng = random.Random(40)
    ratios = []
    for _ in range(draws):
        sample = [median_time(rng.choices(groups[n], k=len(groups[n]))) for n in SIZES]
        value = ratio(sample)
        if value is not None:
            ratios.append(value)
    undefined = draws - len(ratios)
    interval = None
    if undefined * 40 <= draws:
        cuts = quantiles(ratios, n=40, method="inclusive")
        interval = [cuts[0], cuts[-1]]
    forks = min(map(len, groups.values()))
    if rerun and forks < 40:
        raise ValueError("A rerun needs 40 forks per point")
    linear = bounded = "informational"
    if mode == "paired" and line == "7.4" and forks >= 20:
        if interval is None or a <= 0:
            linear = "miss (still inconclusive: undefined s1)" if rerun else "inconclusive (undefined s1)"
        elif interval[0] <= 1.5 <= interval[1]:
            linear = "miss (still inconclusive)" if rerun else "inconclusive: rerun once with 40 forks"
        else:
            linear = "pass" if observed <= 1.5 else "miss"
        misses = [n for n, p in points.items() if p["p_ms"] > 2]
        bounded = f"miss at {misses}" if misses else "pass"
    return dict(undefined_draws=undefined, draws=draws, rerun=rerun,
                points=points, s1_ms=a / 1e6, s2_ms=b / 1e6,
                ratio=float(observed) if observed is not None else None,
                ci95=list(map(float, interval)) if interval else None,
                t500_over_t100=float(times[2] / times[1]), claim1=linear, claim2=bounded)


def classes(log, n):
    prefix = "Initializing 'com/rey/modelquery/"
    startup = prefix + "tck/benchmarks/startup/"
    start = startup + "StartupBenchmark$FirstAccess'"
    end = startup + "StartupWorkload$WarmAccess'"
    marker = log.find(start)
    stop = log.find(end)
    if log.count(start) != 1 or log.count(end) != 1 or stop <= marker:
        raise ValueError("Invalid first-pass boundary")
    if startup + "Q" in log[:marker] or startup + "Q" in log[stop:]:
        raise ValueError("Q initialised outside first pass")
    window = log[marker:stop]
    names = set(re.findall(r"Initializing 'com/rey/modelquery/tck/benchmarks/startup/(Q[^']+)'", window))
    early = re.search(r"Initializing 'com/rey/modelquery/(?:jpa/|hibernate/HibernateProviderSupport|"
                      r"core/RenderOptions)[^']*'", log[:marker])
    if early:
        raise ValueError(f"Executor or vendor initialised during setup: {early.group()}")
    for required in ("jpa/DefaultModelQueryExecutor", "jpa/vendor/VendorResolver"):
        if prefix + required + "'" not in window:
            raise ValueError(f"Missing {required} initialisation during first pass")
    names = {name for name in names if "$$Lambda" not in name}
    top = {name for name in names if "$" not in name}
    expected = {f"QSaleView{i}" for i in range(n)} | {"QArea", "QBranch", "QLocatedBranch", "QLine"}
    if top != expected:
        raise ValueError(f"Unexpected Q initialisations at {n}: {top ^ expected}")
    return {"root": n, "top_level": len(top), "including_nested": len(names)}


def report(root, mode, rerun=False, sizes=SIZES):
    if not sizes or len(set(sizes)) != len(sizes) or not set(sizes).issubset(SIZES):
        raise ValueError("Invalid startup sizes")
    sizes = tuple(sorted(sizes))
    if rerun and sizes != SIZES:
        raise ValueError("A rerun needs all three sizes")
    result = {}
    for folder in sorted((root / mode).glob("*/*")):
        line = folder.parent.name
        if mode == "classes":
            data = {n: classes((folder / str(n) / "init.log").read_text(), n) for n in sizes}
        else:
            groups = {n: [json.loads(p.read_text()) for p in sorted((folder / str(n)).glob("fork-*.json"))]
                      for n in sizes}
            if sizes != SIZES:
                data = {"points": {n: point(groups[n], n) for n in sizes}}
            else:
                data = summary(groups, line, mode, rerun=rerun)
        result[f"{line}/{folder.name}"] = data
    if not result:
        raise ValueError("No startup results")
    return {"mode": mode, "dispersion": "median absolute deviation",
            "premium": "Includes Hibernate compilation, JIT, connection and database caches, and model-query.",
            "results": result}


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("root", type=Path)
    parser.add_argument("mode", nargs="?", default="paired")
    parser.add_argument("--rerun", action="store_true", help="Use a separate output root for the 40-fork repeat")
    parser.add_argument("--sizes", default="10,100,500")
    args = parser.parse_args()
    sizes = tuple(map(int, args.sizes.split(",")))
    print(json.dumps(report(args.root, args.mode, args.rerun, sizes), indent=2))
