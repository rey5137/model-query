# RFC 0029 spike results

This spike exercised Parts A, B and D of [RFC 0029](0029-differential-tests-and-optimisation-gates.md) over the six
optimisations. The differential matrix completed on both Hibernate lines. The data accompanying this report are
aggregates of the completed cell logs, PIT comparisons, local PR-seed runs and benchmark measurements.

| Acceptance line | Result |
|---|---|
| Harness correctness | 10/10 cells, 50 S + 3 M seeds in each of ten catalogues, zero ordinary mismatches. |
| Engine bugs | D-271 fixed hidden carried keys. The changed filter value case has an explicit contract pin. |
| Sensitivity | All seven planted faults caught within the PR seeds. PIT added 11 differential-only assertion kills. |
| Path coverage | Each of the six optimisations exceeded 60% in each cell. |
| Cost | Passes after the cut (owner, 2026-12-07): PR seeds on JDK 21 with H2 and PostgreSQL 17 add 5.0 min (6.6) and 6.5 min (7.4) against the 7-minute gate; before it, 8.1–10.2 min. Peak M load 1.830 s. |
| Benchmarks | Pass. The old spike harness and the new TCK harness, back to back in one CI job on Hibernate 7.4.11.Final (2026-12-07): all 11 routes pass on time (Welch bound holds zero) and allocation (within ±2%). |

Matrix and case results
-----------------------

The matrix paired Hibernate 6.6.58.Final and 7.4.14.Final with H2 2.2.224, PostgreSQL 14 and 17 and MySQL
8.0.31 and 8.4. The PR seed set was 29, 177 and 266. The expanded runs covered six optimisation catalogues and
four other catalogues for keyset, limit invariance, correlation and relations.

| Database | Hibernate 6.6.58.Final | Hibernate 7.4.14.Final | Peak M load 6.6 / 7.4 (ms) |
|---|---|---|---:|
| H2 2.2.224 | Pass | Pass | 231 / 105 |
| PostgreSQL 14 | Pass | Pass | 474 / 865 |
| PostgreSQL 17 | Pass | Pass | 219 / 464 |
| MySQL 8.0.31 | Pass after child-key retry | Pass | 751 / 1,036 |
| MySQL 8.4 | Pass | Pass | 1,830 / 1,159 |

The MySQL 8.0.31/6.6 run completed 667 of 669 tests. Two child-key tests hit a Docker port connect timeout.
The isolated child-key retry passed 160 of 160 tests. The matrix uses the retry for that catalogue and
counts each seed and scale once per cell. The earlier load summary was within 1.3 s. In the completed matrix
nine cells met 1.3 s, with a 1.830 s load for mapping seed 177 on MySQL 8.4/6.6. Every cell met the RFC's
under-10-second fixture load gate. [Matrix summary](0029-spike-data/matrix.json)

| Optimisation | Cases | Optimised share | Ordinary mismatches | Case time (s) |
|---|---:|---:|---:|---:|
| Inline count | 63,070 | 89.1% | 0 | 11,188.801 |
| Grouped count | 31,270 | 100.0% | 0 | 1,892.381 |
| Flat and direct mapping | 157,410 | 64.6% | 0 | 2,301.548 |
| Child key without the join | 18,020 | 85.3% | 0 | 508.568 |
| Key groups | 93,280 | 67.0% | 0 | 2,303.593 |
| Primary-key-first | 39,220 | 64.9% | 0 | 7,233.968 |

Shares are ratios of case counts and case times are sums of the reported catalogue times across the ten cells.
The child-key shares of 97.1% on 6.6 and 73.5% on 7.4 were first measured before D-271. A rerun after D-271 on the
CI runners (all ten cells, 50 S + 3 M seeds, 1,802 cases per cell) gave the same shares and no mismatch: the
catalogue's ordinary cases bind keys whose provenance D-271 proves. Keyset ran as a single-path baseline pending
RFC 0030, with its cases excluded from the 60% gate.
[Per-cell figures](0029-spike-data/optimisations.csv)

Sensitivity
-----------

| Optimisation | Planted faults detected | Replayed seeds |
|---|---|---|
| Inline count | Total plus one and `hasNext` from the wrong page at both adjacent-page probes | 29 |
| Grouped count | Count query reports rows instead of groups (2,400 instead of 41) | 29 |
| Flat and direct mapping | Shifted tuple slot in mapping | 29 |
| Child key without the join | Inverted key predicate | 29 |
| Key groups | Omitted id 8 at a grouped round edge | 29, 177, 266 |
| Primary-key-first | Truncated model batch omits id 12 at the vendor clamp | 29, 177, 266 |

The faults were planted in test code. Each detection reproduced its structured difference on three reruns.
The unmodified catalogues passed the PR seed set. The harness negative controls also caught false path evidence,
including pooled statements across repeated calls, wrong bound keys, an unfiltered reference and unexpected SQL
after a streaming refusal.

PIT compared the existing TCK with the existing TCK plus differential tests on Hibernate 6.6.58.Final and
H2 2.5.252, with the three PR seeds and one mutation thread. Both runs used the same mutant identities and
the same baseline-sensitive exclusions for the Spring starter, source execution and vendor resolution classes.
Of 292 emitted mutants, 241 target the six optimisations. Keyset (47) and constructors (4) are outside that total.

| Optimisation | Mutants | Existing assertion kills | Combined assertion kills | Differential-only kills |
|---|---:|---:|---:|---:|
| Inline count | 56 | 46 | 46 | 1 |
| Grouped count | 17 | 14 | 16 | 2 |
| Flat and direct mapping | 22 | 17 | 20 | 3 |
| Child key without the join | 11 | 10 | 10 | 0 |
| Key groups | 120 | 72 | 77 | 5 |
| Primary-key-first | 15 | 12 | 12 | 0 |
| Total | 241 | 171 | 181 | 11 |

An inline mutant killed by the existing tests timed out in the combined run, so the net gain was ten assertion
kills. PIT's headline count includes timeouts. The comparison tracks timeouts and uncovered mutants separately.
[PIT comparison](0029-spike-data/pit.csv)

Cost
----

The owner raised the cost limit from three to seven minutes per CI job on 2026-12-07. The local run used H2,
PostgreSQL 17 and MySQL 8.4, three S seeds and eight differential test classes, with 141 tests passing per line.

| Hibernate | Surefire class total (s) | End-to-end wall (s, info) |
|---|---:|---:|
| 6.6.58.Final | 366.423 | 398.232 |
| 7.4.14.Final | 386.678 | 424.395 |

Both class totals were within 420 s locally. On the CI runners (2026-12-07, one run of each job), the differential
build jobs took longer than the same jobs without the seeds:

| Build job | Without seeds | With seeds | Added |
|---|---:|---:|---:|
| JDK 21, Hibernate 6.6 | 17.1 min | 25.2 min | 8.1 min |
| JDK 17, Hibernate 6.6 | 14.3 min | 24.5 min | 10.2 min |
| JDK 21, Hibernate 7.4 | 13.4 min | 18.4 min | 5.0 min |

Two of the three jobs exceed the 7-minute gate. These are single wall-time measurements on shared runners, so each
carries a few minutes of runner variance.

Owner decision (2026-12-07): keep the 7-minute gate and cut what the PR seeds run. They now run once per Hibernate
line on JDK 21 (the JDK doesn't change query semantics, so the JDK 17 job runs without them) and on H2 and
PostgreSQL 17 only (`-Dtck.differential.vendors`); MySQL runs in the full matrix. Locally MySQL was 206 s of the
366 s. Every planted fault runs on H2, so sensitivity is unchanged. After the cut (one run of each job,
2026-12-07):

| Build job | Without seeds | With seeds | Added |
|---|---:|---:|---:|
| JDK 21, Hibernate 6.6 | 17.6 min | 22.6 min | 5.0 min |
| JDK 21, Hibernate 7.4 | 12.1 min | 18.6 min | 6.5 min |

Both are under the 7-minute gate. The 7.4 margin is thin: its run before the cut, with MySQL, added 5.0 min, so
one run on these runners varies by about 1.5 minutes. Per-vendor testcase times in the
summary exclude unattributed controls and suite setup. [Cost summary](0029-spike-data/cost.csv)

Engine bugs and contract notes
------------------------------

The two D-266 provenance probes reproduced on H2, seed 29, scale S. Order 3 carried hidden customer key 2
(`visible=false`). The joined reference returned no orders and the 6.6 candidate returned order 3. The 7.4
candidate already rejoined and matched. D-271 (PR #112 to `main`) keeps the parent join for the hidden carried
key, which now matches the reference on both lines.

The second probe read customer 27 under segment 0, then bound that key after switching to segment 1. Both
old candidates returned extra orders for the customer excluded by segment 1. Child keys come from the parent
read of the same call. `ChildKeyDifferentialTest` pins the changed filter value case and the hidden carried key.

- The always-ungrouped key-group reference requires a catch-all `all`. An `assumeInRange()`-only definition
  fails fast when switched.
- A diagnostic owned by one path, such as MQ2608, is asserted per leg against the fixture's expected outcome.
  Scalar cardinality SQLState equivalence is exact within a target. H2 emits class 90 and PostgreSQL and MySQL
  emit class 21.
- Rows read per statement and per page are checked against the reference's declared bound. The reference's
  observed count has no bearing on the bound.
- Evidence comes from the SQL or dispatch taken on each call. Mapping page calls use the general mapper as a
  declared fallback. On 7.4, a candidate rejoining a restricted parent is a declared child-key fallback.
  Other eligible single-key bindings require optimised-path evidence. Missing evidence fails the comparison.
- PostgreSQL relation streams without a transaction preserve MQ2101 and issue no SQL at the refused stream
  call. Successful cross-call comparisons supply a transaction.
- Keyset runs as a single-path baseline until RFC 0030. Its cases do not count toward the 60% share.

Benchmarks
----------

The fetch-plan harness runs in the TCK's `benchmarks` profile. The PostgreSQL fixture commits before
`ANALYZE` and uses an isolated persistence unit. JMH 1.37 runs one thread, two forks, three five-second
warmups and five five-second measurements per route, with batch size one for each phase. It records average time
and allocated bytes per operation. The profile pins the Spring JDBC dependency versions used by the release harness.

The release sample from 0.17.0 has 11 routes on Hibernate 7.4.11.Final. The reducer requires all 11 routes in
both reports, a recorded Hibernate version in the current samples and matching JMH settings, including both batch
sizes. It reads the version of the archived release run from its filename. For each required route and metric,
the two one-sided 99.9% Welch bounds bracket zero on a pass. The measured difference is current minus release.
The four extra JPQL projection and JPQL `JOIN FETCH` routes will be reported alongside the
[published single-point figures](../docs/site/docs/performance.md). They have informational status and no
Welch bounds, and are excluded from the Benchmarks acceptance line.

Run the release and informational methods separately from the repository root, on the release machine while no
other build or test is running. The informational JMH run continues through route failures and records details
in its own log. The reducer displays missing routes and unavailable metrics without changing the release verdict.

```sh
MAVEN_ARGS=-o ./mvnw test -pl model-query-tck -am -Pbenchmarks \
  '-Dtest=FetchPlanBenchmarkRunner#runReleaseTimings' -Dsurefire.failIfNoSpecifiedTests=false \
  -Dhibernate.version=7.4.11.Final -Djakarta-persistence.version=3.2.0 \
  -Dbenchmarks.out.dir=../.claude-out/rfc0029-job-d -Dbenchmarks.out.suffix=-run-1

MAVEN_ARGS=-o ./mvnw test -pl model-query-tck -am -Pbenchmarks \
  '-Dtest=FetchPlanBenchmarkRunner#runInformationalTimings' -Dsurefire.failIfNoSpecifiedTests=false \
  -Dhibernate.version=7.4.11.Final -Djakarta-persistence.version=3.2.0 \
  -Dbenchmarks.out.dir=../.claude-out/rfc0029-job-d -Dbenchmarks.out.suffix=-run-1

benchmark_src=model-query-tck/src/test/java/com/rey/modelquery/tck/benchmarks
python3 -B "$benchmark_src/summarize.py" \
  .claude-out/fetchplan-bench/performance-7.4.11.Final-final-fix-7.4.json \
  .claude-out/rfc0029-job-d/performance-7.4.11.Final-run-1.json \
  --informational .claude-out/rfc0029-job-d/performance-7.4.11.Final-informational-run-1.json

python3 -B -m unittest discover -s "$benchmark_src" -p test_summarize.py
```

If the release comparison misses, repeat the release run once with `-Dbenchmarks.out.suffix=-run-2` and
compare that JSON with the same release baseline.

Run 1 (2026-12-07, Hibernate 7.4.11.Final, release routes only; the informational run was skipped) is
inconclusive. The machine was idle when it started, but other work resumed during it: the two JDBC-only routes,
which no model-query change touches, read 1.42× (`full_a`) and 1.85× (`full_f`) the release time, as much as the
model-query routes moved. The page routes all ran faster than the release sample. No route's shift is attributable
to model-query, and the run cannot accept or reject the reproduction. The figures are in the
[benchmark comparison CSV](0029-spike-data/benchmark.csv), allocation in bytes per operation.

The allocation rows also show that a two-sided Welch bound on near-deterministic allocation rejects 1% shifts
(`full_b` −0.8%, `page_a` −0.01%). The release sample may also not be the run behind the published figures: its
`full_d` allocation (790 MB) differs from the published 675 MB.

Owner decision (2026-12-07): the move is proven by running the old spike harness and the new TCK harness back to
back in one idle session on Hibernate 7.4.11.Final, comparing new against old, not against an archived file. Time
passes when the Welch bound holds zero; allocation passes within ±2% (`ALLOCATION_TOLERANCE`). The run waits for
an idle machine.

Owner decision (2026-12-07, later): the back-to-back run moves to a CI runner. Both harnesses run in one job, so
they share the runner, and figures are compared only within that job. It is still not a gate.

| Route | Release ms/op | Run 1 ms/op | Ratio | Release MB/op | Run 1 MB/op |
|---|---:|---:|---:|---:|---:|
| `full_a_jdbcParentAndLines` | 377 | 534.6 | 1.42× | 467.3 | 467.3 |
| `full_b_parentOnlyNoPlan` | 148.8 | 143.3 | 0.96× | 163.6 | 162.2 |
| `full_c_parentPlanNoChild` | 145.8 | 267.3 | 1.83× | 166 | 162.2 |
| `full_d_planWithLines` | 881.8 | 945.4 | 1.07× | 790.1 | 642.9 |
| `full_e_handComposedFlat` | 795 | 1424 | 1.79× | 730 | 725.5 |
| `full_f_jdbcLibraryShape` | 554.3 | 1027 | 1.85× | 471.9 | 471.9 |
| `page_a_jdbcParentAndLines` | 2.735 | 2.04 | 0.75× | 0.5299 | 0.5298 |
| `page_b_parentOnlyNoPlan` | 3.064 | 1.221 | 0.40× | 0.3118 | 0.3502 |
| `page_d_planWithLines` | 10.68 | 2.324 | 0.22× | 1.092 | 1.051 |
| `page_e_handComposedFlat` | 9.374 | 5.372 | 0.57× | 1.042 | 1.147 |
| `page_f_jdbcLibraryShape` | 4.861 | 5.187 | 1.07× | 0.5358 | 0.5358 |

Run 2 (2026-12-07, CI A/B, workflow `spike-0029-bench-ab`) passes. One `ubuntu-latest` runner (4 vCPU, AMD EPYC,
16 GB) ran the old `spike-rfc0019` harness and then the new TCK harness, both two forks, on Hibernate 7.4.11.Final,
in 45 minutes. Every route's time bound holds zero; the largest time ratio is 1.009× and the largest allocation
shift is −0.16%. The JDBC-only routes moved as little as the model-query routes, so the runner stayed steady. The
figures are in the [A/B comparison CSV](0029-spike-data/benchmark-ab.csv).

| Route | Old ms/op | New ms/op | Time ratio | Old MB/op | New MB/op | Allocation ratio |
|---|---:|---:|---:|---:|---:|---:|
| `full_a_jdbcParentAndLines` | 523.9 | 513.5 | 0.980× | 467.3 | 467.3 | 1.0000× |
| `full_b_parentOnlyNoPlan` | 155.8 | 156.1 | 1.002× | 162.2 | 162.2 | 1.0000× |
| `full_c_parentPlanNoChild` | 161.5 | 162.9 | 1.009× | 162.2 | 162.2 | 1.0000× |
| `full_d_planWithLines` | 664.1 | 667.4 | 1.005× | 644.3 | 643.2 | 0.9984× |
| `full_e_handComposedFlat` | 904.7 | 894.4 | 0.989× | 726.9 | 725.9 | 0.9986× |
| `full_f_jdbcLibraryShape` | 701.8 | 699.6 | 0.997× | 471.9 | 471.9 | 1.0000× |
| `page_a_jdbcParentAndLines` | 1.216 | 1.217 | 1.001× | 0.5298 | 0.5298 | 1.0000× |
| `page_b_parentOnlyNoPlan` | 0.9124 | 0.917 | 1.005× | 0.3723 | 0.3722 | 0.9997× |
| `page_d_planWithLines` | 1.657 | 1.645 | 0.993× | 1.104 | 1.104 | 1.0002× |
| `page_e_handComposedFlat` | 1.673 | 1.68 | 1.004× | 1.229 | 1.228 | 0.9994× |
| `page_f_jdbcLibraryShape` | 1.338 | 1.35 | 1.009× | 0.5357 | 0.5357 | 1.0000× |

| Informational route | Published ms/op | Published MB/op |
|---|---:|---:|
| `full_g_jpaEntitiesJoinFetch` | 1,692 | 880 |
| `full_h_jpaProjectionTwoQueries` | 435 | 636 |
| `page_g_jpaEntitiesJoinFetch` | 18.7 | — |
| `page_h_jpaProjectionTwoQueries` | 2.5 | — |

Owner decisions (2026-12-07)
----------------------------

- 11 differential-only PIT kills are not near zero: Part B stays. PIT counts mutants the TCK misses, while the suite
  checks paths against each other; it found the D-266 provenance bugs the TCK passed. The child-key and
  primary-key-first catalogues kill no mutant on their own: they add path coverage, not mutant kills.
- A candidate whose spike fails its gate is dropped from 0.18.0; the release doesn't wait.

Open points for the owner
-------------------------

- The 7.4 join-free child key provider `fk()` seam is deferred to RFC 0031.
- The 7.4 job's cost margin is thin (6.5 of 7 minutes in one run).
