# RFC 0029 — Differential tests and optimisation gates

- **Status:** accepted as D-270 (2026-12-07), after its architect review and its acceptance spike
  ([Spike results](0029-spike-results.md))
- **Affects:**
  - **`delivery/60`:** §2 (a new "Differential" TCK group over a generated fixture, and its table of optimisations),
    §3 (what the R-QA-08 and R-QA-09 jobs run: pinned seeds per PR on JDK 21 with H2 and PostgreSQL 17, the full set on a
    release tag, rotating seeds nightly; the benchmark profile runs in a manual CI job and is not a gate); new R-QA-12 to R-QA-17 and AC-QA-06 to AC-QA-10.
  - **`delivery/61`:** R-REL-16 (the `D-n` that adopts an optimisation names its reference switch, its catalogue and
    its benchmark); R-REL-14 (an RFC that adds an optimisation states the same).
  - **`reference/92`:** D-270; D-272 places the milestone.
  - **`docs/plan/mvp-plan.md`:** this is M40 in 0.18.0, slices M40.1 to M40.4; the freeze moves to M41 (D-272).
  - **`model-query-core`:** a package-private field on `RenderOptions` (`@EngineFacing @Incubating`) for the D-266
    reference; the select audit reads `RenderOptions` (D-241) and must not see it.
  - **`model-query-jpa`:** a package-private `EngineSwitches`, held per executor, choosing a reference path per
    optimisation; nothing public.
  - **`model-query-tck`:** the generated fixture (new entities where a shape needs them), the differential suite and
    the benchmark profile, all test scope.
  - No public signature, `INV-*` or rendered-SQL change. Rule meanings change only in `delivery/60` and `delivery/61`
    as listed.
- **Discussion:** follows the Blaze-Persistence source review (`docs/plan/candidates.md` #6)

## Summary

Every optimisation the engine makes, where a plainer path gives the same answer, gets a differential test: the same
call runs on the optimised path and on its reference path over seeded generated data, and the two must agree on rows,
values, totals, `hasNext`, callbacks, failures and the rows read per page. Each case also asserts that the optimised
path actually ran. A new optimisation, with or without an RFC, is admitted only with its reference switch, its cases
and a benchmark that shows the gain. The harness ships first, over the optimisations that exist today, so the later
0.18.0 RFCs (keyset forms, fetch strategies, batch correlation, join elimination) add cases to it instead of building
their own.

## Motivation

The engine already chooses between equivalent paths in several places, each argued correct and tested on the fixed
TCK fixture:

| Optimisation | Spec | Optimised path | Reference path |
|---|---|---|---|
| Inline count | R-EXE-15, D-177 | `count(1) over ()` on the page statement | `COUNT`'s statements |
| Grouped count | R-EXE-03 | `ProviderSupport#countQuery` (Hibernate's `createCountQuery()`) | client-side count of the group rows |
| Flat and direct mapping | D-184, D-267, AC-COL-53, AC-FCH-50 | `mapFlat`, the direct fetch-plan mapping | the general `mapAll` |
| Key groups | D-204..D-208 | grouped child rounds | ungrouped rounds |
| Primary-key-first | R-PAG-07, R-PAG-08, R-PAG-15 | keys first, then rows by key | one-step offset page |
| Child key without the join | R-FCH-04, D-266 | the child's own foreign-key column | the join back to the parent |

None of them has a per-call switch to its reference that keeps everything else equal. A `ProviderSupport` without
`countQuery` or `inlineCounts` exists only as a different factory; the hand-off observer that forces the general
mapping is a `ServiceLoader` singleton for the class loader's lifetime (`HandOffObserver.java:79-81`); a `GroupingRule`
returning `false` is asked only when grouped rounds would outnumber the ungrouped ones (D-208); dropping
`primaryKeyFirst(...)` also drops MQ2206 (R-PAG-15) and the export's MQ1307 (D-138); D-266's choice is made in `core`
with no switch at all.

The fixed fixture (`TckFixture`, a pure function of the row number) is good at pinning SQL and at the cases someone
thought of. It is weak at the ones nobody did: a NULL in the third key column, a run of ties across a page edge, a
parent with no children next to one with a thousand, a key that differs only in case under MySQL's collation. Each
optimisation so far was proved once in its RFC's spike (RFC 0028's compared 480 cases) and the comparison was thrown
away with the spike branch. The next RFCs in 0.18.0 add more paths: row-value keyset predicates (#3), `SUBSELECT` and
`MULTISET` child loads (#2), batch correlation (#7), join elimination (#11). Each needs the same comparison. And
optimisations do not always come through an RFC: D-266 and D-267 shipped in 0.17.0 as recorded decisions.

There is also no standing benchmark. The JMH harness lives in `spike-rfc0019` behind a spike profile, and the figures
in `docs/site/docs/performance.md` come from one-off runs.

## Design

### Part A — The generated fixture

A seeded generator fills the TCK schema in a separate database per vendor (an H2 in-memory database of its own; a
second database in the PostgreSQL and MySQL containers), so the fixed fixture and its SQL snapshots are untouched.

- **Seed and scale.** `GeneratedFixture.of(seed, scale)` with `java.util.SplittableRandom`; no new dependency (P-7).
  Scale `S` is about 2 000 order items, `M` about 50 000. Every failure prints the seed and scale;
  `-Dtck.differential.seed=` reruns one. Inserts go through JDBC batches, not entities.
- **Shapes it must produce**, each with a density that a small scale still hits:
  - NULLs in every nullable sort, filter, join and key column;
  - runs of equal sort keys longer than 2 × 64, the largest bounded page size used;
  - parents with zero, one and many children (a long tail to several thousand); customers with no orders; orders
    whose optional second customer is absent;
  - empty groups after a `having`; composite keys equal in their first column;
  - foreign keys that point at no row, on an association with no database constraint (D-266, #11);
  - child rows outside their key's group (D-206);
  - keys and strings differing only in case or trailing spaces (MySQL's case-insensitive collation matches them in
    SQL, a Java `HashMap` does not); strings with `%`, `_` and `\`;
  - join targets hidden by `@SQLRestriction` or a provider filter;
  - every inheritance subtype present, and one subtype absent.
- A shape may add TCK entities and tables. The fixed fixture, its entities' existing mappings and its snapshots stay
  as they are.

### Part B — The differential suite

A TCK group, `Differential`, parameterised by vendor, Hibernate line and seed.

**Catalogue, not generated queries.** Each optimisation registers a closed list of definitions (the shapes its spec
or RFC names) and bindings drawn from the generated data: values that exist, values that don't, NULL; page sizes
{1, 7, 64, larger than the result}; offsets on page edges and past the end; explicit small export page sizes;
primary-key-first thresholds at 0, mid-traversal and past the end; with and without a transaction where the call
allows both (MQ2101). Random query trees are out of scope: their failures are hard to read and mostly test JPA
Criteria. Cases per optimisation are capped at definitions × bindings ≤ 400 per seed.

**Each case declares the path it expects, and the runner asserts it.** Through `InlineCountFallback`, the TCK's
same-package hooks (`FlatPathHooks` and the like) or captured SQL (no join back to the parent for D-266). A case
that falls back to the reference on both sides is a declared fallback case, not a silent pass. At least 60% of an
optimisation's cases must take its optimised path.

**Comparison contract.** The suite runs on a database with no concurrent writes, which is what makes `COUNT` and the
inline count, or primary-key-first's two steps and the one-step page, legitimately equal. For each case it compares:

- rows and their values exactly: runtime class, `BigDecimal` scale, temporal precision;
- order: as a list where the definition's order is total; tie group by tie group otherwise;
- every page of a full traversal, and for an export, every row visited and, if it fails, the rows already handed on;
- `total`, `hasNext` and the number of groups;
- for a fetch plan, each parent's children with their order, bag duplicates and map keys;
- callbacks: `afterMap` once per row, enricher order (R-FCH-08);
- failures: exception type and `MQnnnn` code, or for a provider failure its type and SQLState class; and whether it
  was raised before or after the first statement. Every failure is compared against a cold run, a fresh definition
  per path, because first-run checks and warn-once sets are keyed by definition (`DefaultModelQueryExecutor.java:185-233`);
  the leg that runs first alternates. Warn-once diagnostics (MQ2608 and the like) compare as "both logged or neither";
- the most rows read per statement and per page, counted through datasource-proxy, against the reference's bound
  (R-PAG-02, INV-4). Statement counts are never compared: changing them is what an optimisation is for.

Timeouts are out of scope (timing-dependent). Each optimisation declares the refusals it owns, each raised before any
statement, and those are compared like any failure.

**Contract details settled by the spike:**

- A diagnostic owned by one path (MQ2608 and the like) is asserted per leg against the fixture's expected outcome,
  not compared across legs. A provider failure's SQLState class is compared exactly within one target; targets
  differ (scalar cardinality is class 90 on H2, class 21 on PostgreSQL and MySQL).
- The rows read per statement and per page are checked against the reference's declared bound, never against the
  count the reference happened to read.
- Path evidence comes from the SQL or the dispatch taken on each call; missing evidence fails the case. The declared
  fallbacks are the general mapper for mapping page calls and, on Hibernate 7.4, a child-key read that rejoins a
  restricted parent. Every other eligible binding must show the optimised path.
- The key-group "always ungrouped" reference needs a catch-all `all` group; a definition with only
  `assumeInRange()` fails fast when switched.
- A PostgreSQL relation stream outside a transaction keeps MQ2101 and issues no SQL at the refused call; comparisons
  across calls that succeed supply a transaction.
- Child keys come from the parent read of the same call, so a filter value changed between calls is a case of its
  own, pinned beside the hidden carried key (D-271).
- Keyset runs as a single-path baseline until RFC 0030 adds its forms; its cases don't count toward the 60% share.

**N paths, not two.** A case compares any number of paths against the reference (RFC 0028 would have added a third
grouped count; #2 adds `SUBSELECT` and `MULTISET` beside the keyed read).

**What later RFCs need, built now:**

- *Keyset forms (#3):* forward and `before` traversals (R-PAG-20); cursors issued by one path resumed on the other,
  so a cursor never depends on the path; every NULL-key and precedence combination, with MQ2202 on the same page; the
  chosen form asserted in the SQL.
- *Limit invariance (#2, #7):* results equal with batch sizes 1, 2 and the vendor clamp, and with `maxInListSize`
  lowered through a wrapping profile. This covers child rounds, `byKeys` chunks, primary-key-first batches and IN
  splitting.
- *Correlation (#7):* a scalar subquery returning more than one row fails alike; no row reads as NULL.
- *Relations across calls* (R-EXE-05 count trimming and R-EXE-16, which have no switch): `count` equals the rows
  `export` and `stream` visit and the sum of the pages; `hasNext` agrees across `NO_COUNT`, `COUNT` and
  `INLINE_COUNT`.
- Write-path chunking is out of scope.

**Reference switches.** A switch only chooses which statements run, after every refusal and preflight the two paths
share; it never removes a check. Key groups get "always ungrouped", plus a third leg with no key groups at all under
`verifyMissing` (under `assumeInRange()` grouped and ungrouped differ legitimately, D-206). Primary-key-first gets
"never two-step" with the definition unchanged, so MQ2206 and MQ1307 still run.

- In `jpa`, `EngineSwitches` is a final field of the executor, set through a package-private copy factory that the
  TCK's same-package hook calls. Child rounds and a lazily consumed stream see the same value. Not a static (shared
  by parallel tests) and not a `ThreadLocal` (read after it is reset by a lazy stream, leaked across pooled threads).
- For D-266, the switch is a package-private field of `RenderOptions` in `core`, set through a same-package TCK hook;
  `jpa` never reaches into `core` for it (INV-7).
- Executors built through public API, as the portability dry run and the select audit build them, always carry the
  defaults: the optimised paths.

**Planted faults from test code only.** Each optimisation has fault tests that the suite must catch, planted without
any fault branch in `src/main`: a wrapping `ProviderSupport` with a wrong `countQuery` or inline total, a Hibernate
`StatementInspector` in the TCK that rewrites a statement, a decorated `EntityManager` or `Tuple`, or PIT mutants
aimed at the optimisation's methods. The fault list is fixed in the spike's brief before it runs:

| Optimisation | Planted faults |
|---|---|
| Inline count | total off by one; `hasNext` from the wrong page |
| Grouped count | `countQuery` that counts rows, not groups |
| Flat and direct mapping | a tuple slot shifted by one in the direct mapping |
| Key groups | a tie dropped at a grouped round's edge |
| Primary-key-first | a key batch truncated at the vendor clamp |
| Child key without the join | the child read with the inverted join condition |

### Part C — The optimisation gate

An optimisation is an alternative path the engine picks for a call that another path already answers. Any
optimisation, through an RFC or a recorded decision alone, ships only with:

1. its reference switch, under Part B's rules;
2. its catalogue, path assertions and planted faults, passing on the R-QA-08 targets with the pinned seeds;
3. a benchmark in the TCK's `benchmarks` profile showing the gain it claims, with thresholds stated before the run and
   the run's data committed under `rfc/NNNN-spike-data/`, or `docs/plan/` for an optimisation without an RFC;
4. its reference path kept as a supported path, not deleted once the switch exists.

The `D-n` that adopts it names all four (R-REL-16). One that fails 2 or 3 is not adopted, as RFC 0028 was not. One
that later fails 2 is a release blocker like any TCK failure; there is no "known differential" list.

### Part D — The benchmark profile

The JMH harness moves from `spike-rfc0019` into `model-query-tck`'s test sources under `benchmarks/`, behind a
`-Pbenchmarks` profile: `BenchmarkDatabase` (which commits before `ANALYZE`), the fetch-plan benchmark with its own
dataset and entities in a persistence unit of its own (so the TCK schema and metamodel don't change), and the
summariser with its one-sided 99.9% Welch bounds. JMH and its annotation processor run only under the profile; the
TCK is never published, so there is no new module (R-REL-01) and no new dependency of a published artifact. Spike
classes the benchmark placed in `core` and `jpa` packages move to TCK test packages or are dropped.

It is not a CI gate: shared runners vary more than a 1.2× threshold, and the 6.6 line is already noisy on some routes.
It runs in an optimisation's acceptance spike and before a milestone gate that touches one, as a manual
(`workflow_dispatch`) CI job, `benchmarks.yml` on `main`, on Hibernate 7.4. Each run measures both sides back to back
in the one job, on the same runner: the optimisation with its reference switch on, then off. Figures are compared
only within one job, never across runs, runners or machines. Time passes when the one-sided 99.9% Welch bound on the
claimed gain holds; allocation passes within ±2% (allocation is near-deterministic, and a Welch bound on it rejects
1% shifts). An inconclusive time bound on a noisy runner means a rerun, never a retuned threshold. The run's JSON and
summary are committed as Part C item 3 says.

### New rules (numbers placeholders)

- **R-QA-12** Each engine optimisation with an equivalent reference path is listed in §2's Differential table with
  its spec ids, its reference switch, its owned refusals and its planted faults, and is checked by the differential
  suite over the generated fixture under Part B's comparison contract.
- **R-QA-13** The generated fixture is seeded and reproducible, and a failure names its seed and scale. Part A's
  shapes are part of the rule: removing one is a spec change.
- **R-QA-14** A reference switch is a per-executor (or per-`RenderOptions`) package-private value, set only from the
  TCK's same-package hooks, defaulting to the optimised path. It only chooses which statements run, after the
  refusals and preflights both paths share.
- **R-QA-15** Faults are planted from test code only; `src/main` holds no fault switch.
- **R-QA-16** Per PR, the suite runs three pinned seeds at scale `S`, once per Hibernate line on JDK 21, on H2 and
  PostgreSQL 17 (`-Dtck.differential.vendors`); the JDK doesn't change query semantics, and every planted fault runs
  on H2. The PR seeds add at most 7 minutes to any CI build job. A release tag runs the same pinned seeds on all the
  R-QA-08 targets, and the pinned seeds and the pinned regression seeds on the R-QA-09 matrix. Nightly adds ten rotating seeds at `S` and
  one at `M`, printed in the run's summary; a nightly mismatch's seed joins the pinned regression list with its fix.
- **R-QA-17** An optimisation, with or without an RFC, is admitted only under Part C.
- **R-REL-16 addition:** the `D-n` that adopts an optimisation names its reference switch, its catalogue and its
  benchmark result. **R-REL-14 addition:** an RFC that adds one states them before its spike.

### New acceptance criteria (numbers placeholders)

- **AC-QA-06:** on the R-QA-08 targets (H2, PostgreSQL 17 and MySQL 8.4, with Hibernate 7.x on JDK 21) over the
  pinned seeds, in the release-tag run, the differential suite passes for each optimisation in the Differential table, and at least 60% of
  each one's cases take its optimised path.
- **AC-QA-07:** each listed planted fault makes the suite fail, naming the seed, the definition and the binding.
- **AC-QA-08:** two loads with the same seed and scale produce identical rows, and the fixture contains every Part A
  shape at scale `S` (asserted by queries over it, not by reading the generator).
- **AC-QA-09:** with no hook set, each catalogue case takes the path it declares (the per-case path assertion run
  without the suite's switches).
- **AC-QA-10:** ArchUnit fails on a public member of `EngineSwitches`, on a reference to it from outside
  `com.rey.modelquery.jpa` (its `spi` and `vendor` packages, the select audit and the portability module included),
  and on a fault switch in `src/main`.

### Proposed decision

**D-270 — Optimisations are admitted only against a reference path (RFC 0029).** Each engine path chosen for a call
that a plainer path already answers keeps that plainer path as its reference, behind a per-executor internal switch
that only chooses which statements run, after the refusals both paths share. The TCK's differential suite checks it
against the reference over seeded generated data for results, values, failures, callbacks and the rows read per
page, with a per-case assertion that the optimised path ran. Faults are planted from test code only. A new
optimisation also needs a benchmark showing its claimed gain. This applies whether or not the optimisation needs an
RFC (R-QA-17, R-REL-16). Benchmarks run back to back in one manual CI job and are not a gate.

RFC 0028's windowed count, if it ever returns, registers as a third grouped-count path in this harness.

## Acceptance spike

Build Parts A, B and D on a local branch over the six optimisations in the Motivation table, with the planted faults
listed in Part B.

**Matrix:** Hibernate 6.6 and 7.4 × H2 2.2, PostgreSQL 14 and 17, MySQL 8.0.31 and 8.4.

**Pass:**

- **Harness correctness (hard gate):** over 50 seeds at `S` and 3 at `M`, every mismatch reproduces on three reruns of
  its seed, and none is a false positive from the harness. A legitimate difference the contract doesn't yet state is
  a harness defect and blocks acceptance until the contract states it.
- **Engine bugs found:** each is fixed on its own branch before acceptance, its seed added to the pinned regression
  list. A bug is not a spike failure.
- **Sensitivity:** every planted fault is caught within the three PR seeds. The spike also reports PIT mutants on the
  six optimisations' methods killed by the differential suite and not by the existing TCK; if that number is near
  zero, Part B is reconsidered before acceptance.
- **Path coverage:** at least 60% of each optimisation's cases take its optimised path.
- **Cost:** the PR seeds add no more than 7 minutes to any CI build job, measured on the CI runners; the `M` load is
  under 10 seconds per vendor. (Amended by the owner from 3 minutes; the PR seed scope was cut to fit, R-QA-16.)
- **Benchmarks:** the moved fetch-plan benchmark matches the old spike harness, both run back to back in one CI job on
  Hibernate 7.4: every route's time bound holds zero and allocation is within ±2%. (Amended by the owner: the
  archived 0.17.0 sample came from a different machine state, and its `full_d` allocation differs from the published
  figure, so it cannot serve as the baseline.)

The spike reports, per optimisation, the cases run, the share on the optimised path, the mismatches found and the
time spent.

## Compatibility

No public type, signature, configuration property or rendered SQL changes; the fixed-fixture SQL snapshots are
unchanged. The TCK gains a group, new test entities where Part A needs them, and a profile. The internal switches
change no default, and executors built through public API (the portability dry run, the select audit) always run the
optimised paths. Third-party `ProviderSupport` and `VendorProfile` implementations are unaffected.

## Alternatives

- **Do nothing.** Each optimisation rebuilds its comparison in a spike and discards it; regressions in old
  optimisations show up only where the fixed fixture happens to reach.
- **A property-testing library (jqwik) with generated query trees.** A new dependency, shrinking that knows nothing
  about JPA, and failures that mostly exercise the provider. A closed catalogue over generated data finds the
  boundary cases that matter here with far less noise.
- **A reference SQL renderer of our own.** A second renderer to maintain, testing a translation we don't ship. The
  reference is the engine's own plainer path.
- **Switches as system properties or `ModelQueryConfig` options.** Reachable by applications and by the select audit
  and portability modules; a static or `ThreadLocal` also leaks across parallel tests and lazy streams.
- **Fault branches in `src/main`.** Engine code whose only job is a wrong answer, beside paging and export paths.
- **Benchmarks as a CI gate.** Shared runners vary more than the thresholds; a red gate nobody trusts gets ignored.
- **A separate `model-query-benchmarks` module.** R-REL-01 asks for an API or dependency boundary; a test-scope profile
  in the unpublished TCK has the same isolation.

## Unresolved questions

None. The spike answered whether three PR seeds fit the budget (they do at 7 minutes, with the PR scope cut to H2
and PostgreSQL 17 on JDK 21), the generated fixture's scales, and whether Part B kills enough mutants the existing
TCK misses (11 differential-only PIT kills: Part B stays). Results:
[`0029-spike-results.md`](0029-spike-results.md).
