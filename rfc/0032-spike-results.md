# RFC 0032 acceptance spike

**Local judged runs complete; latency leg blocked on Docker Desktop VM timer quantization.**
The default release comparison retains PostgreSQL 16 Alpine. The strategy job selects PostgreSQL 17 Alpine,
MySQL 8.4 or H2 2.5.252. All judged timings run on Hibernate 7.4.14.Final with Jakarta Persistence 3.2.0
under unchanged JMH settings (2 forks, 3×5 s warmup, 5×5 s measurement). RFC 0032 strategy judging uses the
per-fork means of 2 forks per side (legacy release comparisons retain pooled-iteration sampling), so the
99.9% Welch bounds are wide; every miss below is decided on point estimates 2–3× past the threshold, far
outside any bound.

## Parts A–E

Part A declares the strategies and validates plans. The per-seed counts below come from Part E's PR
differential runs. Path shares use executed cases as the denominator; refusals are separate.

| Part and catalogue | Cases | Hibernate and database | Strategy / executed | Fallback | Refused |
|---|---:|---|---:|---:|---:|
| B CORRELATED_CHILD | 80 | 6.6 | 27/53 | 26 | 27 |
| B CORRELATED_CHILD | 80 | 7.4 | 52/53 | 1 | 27 |
| C CHILD_MULTISET | 30 | 6.6 | 0/29 | 29 | 1 |
| C CHILD_MULTISET | 30 | 7.4 H2 2.5 | 28/29 | 1 | 1 |
| C CHILD_MULTISET | 30 | 7.4 PostgreSQL 17 | 26/29 | 3 | 1 |
| D CORRELATED_BATCH | 12 | both | 8/8 | 0 | 4 MQ1710 |

No unplanted mismatch was reported in those runs. The supplied counts do not split every row by vendor.

**Not run (explicitly open):** the 50 S seeds and 3 M seeds equivalence matrix, PostgreSQL 14 (image missing
locally; full matrix requires `-Dtck.full-matrix=true`), MySQL 8.0.31 and 8.4 differential legs, MySQL
`BIT(1)`, and H2 2.2.

**Sensitivity passed.** Seed 29 caught all 13 planted faults (1–6 on 7.4 only). Departures: a source-root
`MULTISET` refuses `MQ1709`, so fault 6 runs through `MultisetProbe`; `MQ3409` raises at compile time, not
on an empty page; fault 13 converts the hidden key in test code (`BatchShape` refuses converted keys);
`LocalDate` falls back on H2 and PostgreSQL.

**Cost passed locally.** PR differential added 11.9 s (6.6) / 15.4 s (7.4). The whole `*Differential*Test`
suite locally took 277 s (6.6) / 262 s (7.4) including compilation, both within the 7-minute budget.

## Rendering and EXPLAIN ANALYZE (PostgreSQL 17)

Entity joins render inside the aggregate (`MQ1709` stays refused). MySQL's `group_concat` emulation can fail
with SQL error 3142 on truncation before `MQ2610`.

PostgreSQL 17 `EXPLAIN (ANALYZE, BUFFERS)` plans were captured via `auto_explain` against the full 365-day
seeded fixture (86,140 sales, 344,560 sale lines, 10 promotions):

- **`page_mid_d` (`MULTISET`, `OFFSET 43070 FETCH FIRST 101 ROWS ONLY`)** —
  [explain-postgres17-page_mid_d.txt](0032-spike-data/explain-postgres17-page_mid_d.txt):
  **Yes, the select-list sub-query runs for every OFFSET-skipped row.** `SubPlan 1` (`Aggregate` over
  `sale_line` + `sale`) executed `loops=43171` (all 43,070 skipped rows plus the 101 returned rows including
  the `NO_COUNT` look-ahead row), taking 922.7 ms with 304,495 shared buffer hits and 170.5 ms JIT. The
  aggregate sub-select also re-joins `sale` on every loop (`Index Only Scan using sale_pkey on sale s3_0`,
  `Heap Fetches: 43171`, `explain-postgres17-page_mid_d.txt:41`). This directly explains why `page_mid_d`
  MULTISET is 37× slower than KEYS (906.3 ms vs 24.4 ms).
- **`page_p` (correlated child two-root statement)** —
  [explain-postgres17-page_p.txt](0032-spike-data/explain-postgres17-page_p.txt):
  **Drives from `sale_pkey`, not a cross product.** PostgreSQL uses `Index Scan using sale_pkey on sale s1_0`
  with `Index Cond: (id = ANY ('{1..100}'::bigint[]))` (100 rows, 4 buffer hits) and Hash Joins `promotion`
  (`store_id = storeid`, `starts <= sale_time AND ends > sale_time`), completing in 0.089 ms (6 shared hits).

## Latency calibration (measured, not set)

The RFC gate is the **measured** added median time per single round trip on a bare `select 1` (1 ms ± 0.2,
i.e. 0.8–1.2 ms), not the injector's configured value. Every try ran 200 baseline + 200 delayed executions
on one autocommit connection in PostgreSQL simple query mode. Full table:
[calibration.csv](0032-spike-data/calibration.csv).

| Injector | Setting (us) | Try | Baseline med (ns) | Delayed med (ns) | Added med (ms) | Added p90 (ms) | Gate |
|---|---:|---:|---:|---:|---:|---:|---|
| `toxiproxy_downstream` (departure) | 1000 | 1 | 1,157,812.5 | 3,092,583.5 | 1.935 | — | fail |
| `netem_egress` (uncalibrated) | 1000 | 1 | 285,812.5 | 2,038,375.0 | 1.753 | — | fail |
| `netem_egress` (calibrated) | 300 | 1 | 480,312.0 | 1,010,708.5 | 0.530 | 1.416 | fail |
| `netem_egress` (calibrated) | 500 | 2 | 276,916.5 | 1,022,375.0 | 0.745 | 1.758 | fail |
| `netem_egress` (calibrated) | 700 | 3 | 348,812.5 | 2,045,729.0 | 1.697 | 2.699 | fail |
| `netem_egress` (calibrated) | 600 | 4 | 289,354.5 | 2,014,729.0 | 1.725 | 2.041 | fail |
| `netem_egress` (calibrated) | 550 | 5 | 294,312.5 | 1,987,958.0 | 1.694 | 1.920 | fail |

**Why it blocked on Docker Desktop:** the Docker Desktop macOS VM quantizes `tc netem` wakeups to integer
1 ms ticks (`1.00–1.02 ms` total RTT for delays ≤500 us; `1.99–2.05 ms` total RTT for delays ≥550 us).
Because the un-delayed baseline RTT is ~0.28 ms, the median added time steps directly from 0.745 ms (at
500 us, below 0.8 ms) to 1.694 ms (at 550 us, above 1.2 ms), skipping the entire 0.8–1.2 ms window.
`LatencyLeg` fails setup as required. Running the latency leg requires native Linux CI (`ubuntu-latest` with
high-resolution timers).

## Benchmark results (local leg, Hibernate 7.4.14.Final)

All raw JMH JSON files are scrubbed (`$JAVA_HOME/bin/java`, JDBC URLs removed) under
[rfc/0032-spike-data/](0032-spike-data/) and summarized in [summary.md](0032-spike-data/summary.md).
Statement counts: on the 2-day H2 smoke, `page_d` issued 2 statements (KEYS) vs 1 (MULTISET) and `full_k`
issued 1 (SCALAR) vs 3 (BATCHED); on the full 365-day PostgreSQL 17 fixture (86,140 sales), `full_k`
batched issues **23 statements** (1 parent read + 2 columns × 11 key rounds at key clamp 8192,
`BuiltInProfile.java:107`) and `page_k` batched issues **3 statements** (1 parent read + 2 rounds of 100
keys).

### PostgreSQL 17 (`local`, all routes)

Source: [performance-postgres-local.json](0032-spike-data/performance-postgres-local.json).

| Route | Ref ms | Candidate ms | Speedup | Time limit | Welch excess ms (99.9%) | B/op ratio | Result |
|---|---:|---:|---:|---:|---:|---:|---|
| `full_d_planWithLines` | 738.34 | 2,378.63 | 0.310× | 1 | -22,314, 25,594 | 1.572× | info |
| `full_k_totals` | 447.59 | 1,342.14 | 0.333× | 0.7692 | -9,998.4, 11,994 | 6.084× | **miss** |
| `page_count_d_planWithLines` | 65.93 | 54.95 | 1.200× | 1 | -2,042.4, 2,020.4 | 1.464× | info |
| `page_d_planWithLines` | 1.86 | 3.92 | 0.474× | 1.1 | -1.835, 5.590 | 1.515× | **miss** |
| `page_k_totals` | 1.43 | 2.95 | 0.485× | 1.05 | -21.975, 24.868 | 3.033× | **miss** |
| `page_mid_d_planWithLines` | 24.41 | 906.34 | 0.027× | 1 | -32,337, 34,101 | 1.504× | info |
| `page_p_promotions` | 1.74 | — | — | — | — | — | info |

**Engine cost notes (as built):**
- **MULTISET (`page_d`):** `DefaultModelQueryExecutor.java:3786-3790` (`checkFetchBuilds`) does not cache the
  fetch-build check for strategy-sensitive (`MULTISET`) plans, so every `page_d` MULTISET op rebuilds the
  child statements. This inflates the +51.5% allocation by an unmeasured share. The time miss stands on its
  own: the `EXPLAIN` aggregate subplan (~21 µs/loop × 101 rows ≈ 2.1 ms) accounts for the whole 2.06 ms gap.
- **Batched values (`full_k`, `page_k`):** dominant cost is `fillCorrelatedBatches`
  (`DefaultModelQueryExecutor.java:1720-1760`, ~2.1 KB per parent) plus the 22 statements of 8192-element
  `IN` lists on `full_k`; `row.toArray().clone()` at `:1726` copies each row twice (minor).

### MySQL 8.4 (`local`, MULTISET skipped: profile `false`)

Source: [performance-mysql-local.json](0032-spike-data/performance-mysql-local.json).

| Route | Ref ms | Candidate ms | Speedup | Time limit | Welch excess ms (99.9%) | B/op ratio | Result |
|---|---:|---:|---:|---:|---:|---:|---|
| `full_k_totals` | 536.72 | 858.90 | 0.625× | 0.7692 | -10,740, 11,633 | 6.291× | **miss** |
| `page_k_totals` | 2.09 | 3.07 | 0.681× | 1.05 | -16.376, 18.126 | 3.291× | **miss** |
| `page_p_promotions` | 4.34 | — | — | — | — | — | info |

### H2 2.5.252 (`local` only)

Sources: [performance-h2-local-pages.json](0032-spike-data/performance-h2-local-pages.json),
[h2-full_d-keys.csv](0032-spike-data/h2-full_d-keys.csv),
[h2-page_d-excerpt.log](0032-spike-data/h2-page_d-excerpt.log),
[h2-full_k-hang-excerpt.log](0032-spike-data/h2-full_k-hang-excerpt.log).

| Route | Ref ms | Candidate ms | Speedup | Time limit | Welch excess ms (99.9%) | B/op ratio | Result |
|---|---:|---:|---:|---:|---:|---:|---|
| `page_k_totals` | 0.0590 | 0.2199 | 0.268× | 1.05 | -0.457, 0.773 | 3.312× | **miss** |
| `page_p_promotions` | 0.150 | — | — | — | — | — | info |
| `page_d_planWithLines` | 0.288 (KEYS) | hung on warmup 1 | — | 1.1 | — | — | **miss** |
| `full_k_totals` | hung >20 min (SCALAR) | not reached | — | 0.7692 | — | — | **miss / infeasible** |

On the full 365-day fixture (86,140 sales × 344,560 lines), H2 `page_d` KEYS ran in 0.288 ms/op while
`page_d` MULTISET hung on Warmup Iteration 1 ([h2-page_d-excerpt.log](0032-spike-data/h2-page_d-excerpt.log);
impractically slow at full size, so judged a miss; fixture not shrunk). H2 `full_k` SCALAR also hung for
>20 min on Warmup Iteration 1 under `-Dbenchmarks.vendor=h2 -Dbenchmarks.latency=local -Dbenchmarks.routes='.*(?:full_k|page_[kp]).*'`
before cancellation ([h2-full_k-hang-excerpt.log](0032-spike-data/h2-full_k-hang-excerpt.log)).

## Per-claim verdicts and proposed profile answers (R-PRF-12)

| Hard claim (PostgreSQL 17, Hibernate 7.4) | Threshold | Measured | Verdict |
|---|---|---|---|
| MULTISET `page_d-latency` speedup vs `KEYS` | ≥1.25× | Not run (Docker Desktop 1 ms VM tick) | **Blocked (needs Linux CI)** |
| MULTISET `page_d-local` upper 99.9% Welch bound | ≤1.10× slower | 2.11× slower (1.86 vs 3.92 ms; hi +5.59 ms) | **Miss** |
| MULTISET `page_d` allocation (`gc.alloc.rate.norm`) | ≤+15% | +51.5% (1.515×) | **Miss** |
| Batched `full_k-local` speedup vs scalar | ≥1.3× | 0.333× (447.6 vs 1,342.1 ms; 3.0× slower) | **Miss** |
| Batched `page_k-local` upper 99.9% Welch bound | ≤1.05× slower | 2.06× slower (1.43 vs 2.95 ms; hi +24.87 ms) | **Miss** |
| Batched `page_k-latency` upper 99.9% Welch bound | ≤1.05× slower | Not run (Docker Desktop 1 ms VM tick) | **Blocked (needs Linux CI)** |
| Batched allocation (`gc.alloc.rate.norm`) | ≤+2% | +508% (`full_k` 6.08×), +203% (`page_k` 3.03×) | **Miss** |

**Proposed `VendorProfile` answers (R-PRF-12):**
- **PostgreSQL 17:** rendering `true`, **timing `false` on local** (MULTISET misses both `page_d-local` time
  and +15% allocation; `page_mid_d` is 37× slower because PostgreSQL evaluates `SubPlan 1` for OFFSET-skipped
  rows; batched values miss `full_k-local`, `page_k-local`, and +2% allocation). Re-check latency leg on
  native Linux CI only if local misses are reconsidered.
- **MySQL 8.4:** **`false`** (MULTISET declined for rendering — `group_concat` truncation fails in SQL as
  `3142` before `MQ2610`; batched values miss `full_k-local`, `page_k-local`, and allocation).
- **H2 2.5.252:** **`false`** (rendering `true`, but MULTISET hangs at full fixture size → timing miss;
  batched `page_k` misses time and allocation).
- **PostgreSQL 14 / H2 2.2:** not run (provisional rendering: PG14 `false`, H2 2.2 `true`).

## Spike debt

- `DefaultModelQueryExecutor.java:3786-3790` (`checkFetchBuilds`) does not cache the fetch-build check for
  strategy-sensitive (`MULTISET`) plans, rebuilding child statements on every op (inflates `page_d` MULTISET
  allocation by an unmeasured share).
- `MQ1307` false over-counts outside batching (standalone count keeps a discarded projection's binds;
  always-true `OR` branch; `ORDER BY` ordinal). An exact provider-observed bind count is a separate RFC.
- AC audit fails on `MQ1709`, `MQ1710`, `MQ1711`, `MQ2610`, and `MQ3409` missing from `reference/90` /
  `processor/32` on the spike (no spec edits): expected.

## RFC edits owed at acceptance

- Part D (`rfc/0032-*.md:211-240`): replace the "batchable when" bullets with `BatchShape`'s positive grammar
  and record a `D-n` (root or unrestricted to-one tables, no joined source or inner source root; column vs
  column/values/param; `EQ..LTE`, `IN`, `NOT_IN`, null tests, `RANGE`, `COMPARE`; refuses an escaped
  child-correlation lift and a lifted aggregate input; example uses `compare` for lifted comparisons, not
  `eq`/`lte`/`gt`).
- Drop the opaque outer `Filters.add` refusal (test shows equal rows; inner `CUSTOM` stays refused); an
  outer source root passes the shape check but refuses at execution with `MQ1710` (CTE column mapping
  unverifiable); `maxPerParent`/to-one cardinality checked per raw round before the batch fill; `batched(v)`
  binds to the selected instance; key type/mapping rule; narrow the read refusal to recorded clauses plus
  customizer and map element; drop the batch `TREAT` site from D and E; Alternatives gain the
  provider-observed count, the hidden key column and `batched(v, maxKeys)`, with the 8-round history.
- `MQ3409` also refuses a derived (association-valued) parent `@Id` (key read raw, D-100); correlated fields
  stay out of the keyed `FieldIndex`; a `@Join` `on(...)` param check follows `joinFilter` bindings; JPA
  `getRoots()` is a set (child root passed by reference; drop "child's root then the parent's"); a lifted
  join replays the parent query's non-parameterized `joinFilter` as well as `on(...)`.
- A customizer replaces only the child's own filters; the correlation and parent keys are ANDed once after
  it, so a correlation and a child filter through the same child to-many path match independent elements;
  collection-order repeats count toward `maxPerParent`'s cap before dedupe, as keyed children do (`MQ2603`
  on both); the reference path builds through `correlatedSubSelect` with its own parent-key bind.
- From s0032-c (2026-12-14): `MULTISET` runs a keyed or `through` child only when parent and child keys
  have identical built-in Java and JDBC types and no converter, else `KEYS` (`KEY_MAPPING`); mixed-collation
  keys raise the database's error (no fallback); the aggregate runs for a `NO_COUNT` page's look-ahead row,
  as for `OFFSET`-skipped rows (accepted difference); entity joins render in the aggregate but `MQ1709` stays.
- `jackson-core` is optional in `model-query-hibernate` (absent → fallback); declined slots: `LocalDate` /
  `LocalDateTime`, PostgreSQL `Instant` / `OffsetDateTime` / `Float` / `Double`, anything outside the tested
  built-in mapping allow list; SPI grew `MultisetRenderer#equivalentKeys`,
  `ProviderSupport#multisetUnavailableReason`, `VendorProfile#multisetDistinct`,
  `VendorProfile#multisetFloatingPointText`; record provisional answers (H2 2.2/2.5 and PG17 rendering `true`,
  PG14 and MySQL `false`) and timing verdicts in the adopting decision.
