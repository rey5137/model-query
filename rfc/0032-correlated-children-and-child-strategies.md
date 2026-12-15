# RFC 0032 — Correlated children (`MULTISET` loads and batched correlated values not adopted)

- **Status:** draft (2026-12-13), revised after two architect reviews and the acceptance spike
  ([results](0032-spike-results.md)). D-283 (2026-12-15, user decision): Part B (correlated children) is adopted
  subject to its equivalence matrix; Parts C (`MULTISET`) and D (batched correlated values) are not adopted, their
  hard claims missed by 2–3×; Part A ships only what Part B needs. Awaiting Part B's equivalence matrix.
- **Affects:**
  - **`api/15`:** R-FCH-03 (a correlated `@Child`), R-FCH-04 (its refusals and the load contract below), R-FCH-11
    (the bound a correlated child must declare), R-FCH-18 (key groups need a keyed child); new R-FCH-25 (correlated
    children) and AC-FCH-53, AC-FCH-56, AC-FCH-57.
  - **`api/10`:** R-COL-31 (`Outer` lifts also serve a child correlation, resolved in the same statement).
  - **`api/12`:** R-FLT-17 and R-FLT-27 (a lift resolved in the same statement, its joins `LEFT`); `reference/90`'s
    `MQ1309` row (a child correlation lifting nothing).
  - **`processor/30`, `processor/31`, `processor/32`:** `@Child#correlated` (`@Incubating`); the generated
    `CorrelatedChildField`; `MQ3409` for a correlated child that also names `key`, `foreignKey` or `through`, whose
    child model has no single `@PrimaryKey`, or whose parent has no single plain `@Id`.
  - **`api/16`:** inspection shows a correlated child's correlation; the portability dry run renders correlated
    children on placeholder keys; the select audit counts correlated children as it counts `through` children.
  - **`delivery/60`:** one Differential row (`CORRELATED_CHILD`); the fetch-plan benchmark's `page_p` route joins
    R-QA-17's supported list, informational.
  - **`reference/90`:** `MQ1711` (a correlated child's misplaced lift, missing bound or key groups), `MQ3409`.
  - **`delivery/61`:** the new `@Incubating` members.
  - **`reference/92`:** D-283 (this RFC's per-part decision), D-284 (milestone placement; the freeze moves).
  - **`model-query-annotations`:** `Child#correlated`.
  - **`model-query-core`:** `CorrelatedChildField<M, C>` (generated, a sibling of `ChildField`),
    `FetchPlan#child(CorrelatedChildField, FetchPlan, correlation[, query])`, `ChildQuery#unbounded()`; the lift's
    same-statement mode in `JoinContext`; all public members `@Incubating`.
  - **`model-query-jpa`:** the correlated-child path in the executor; `EngineSwitches#correlatedChildRounds`.
  - **`model-query-select-audit`:** correlated children counted as `through` children are.
  - **`model-query-tck`:** the `CORRELATED_CHILD` catalogue in the differential suite, correlated-child fixtures and
    the `page_p` benchmark route.
  - No `INV-*` changes. Every existing definition renders the same SQL: a correlated child is opt-in.
- **Discussion:** follows the Blaze-Persistence source review (`docs/plan/candidates.md` #2 and #7) and a user
  question on joining by an expression, as Blaze's correlated mappings do.

## Summary

A child today is matched to its parent by key equality only: `key = foreignKey`, or an association path (`through`).
It loads after the parent rows, by their distinct keys, in rounds of `foreignKey IN (…)` (R-FCH-05). That can't
express "the promotions whose period contains the sale's time".

This RFC adds **correlated children** (Part B): a `@Child(correlated = true)` is matched by a predicate the plan writes
over the child's columns and lifted parent columns, as a correlated value's is (R-COL-31): ranges, functions, custom
operators. It loads in keyed rounds rooted at the parent, so one child row may belong to many parents.

The draft also proposed two optimisations, each to be adopted only on its own measured gain (R-REL-14, R-QA-17).
Neither met its hard claim, and neither ships:

- **Part C — `MULTISET`**, a child read inside the parent statement as one aggregated JSON array per parent: 2.11×
  slower than keyed rounds on PostgreSQL 17 where it had to be 1.25× faster.
- **Part D — batched correlated values** (candidate #7), a correlated `count` or `sum` filled by grouped key rounds:
  3× slower than the scalar sub-query where it had to be 1.3× faster.

With `MULTISET` gone, Part A's strategy surface (`ChildStrategy`, `ChildQuery#strategy`, `MQ1709`, fallbacks) has a
single strategy left and doesn't ship; its load contract becomes Part B's. `SUBSELECT` was not proposed
(Alternatives).

## Motivation

- **Children that no key reaches.** A sale's applicable promotions (`promo.start <= sale.soldAt < promo.end` and the
  same store), a contract's invoices within its term, a price row valid at an order's date. Today these need an
  enricher (caller code, R-FCH-08) or an entity load. Blaze-Persistence expresses them as correlated mappings; our
  correlated values (R-COL-31) already accept such a predicate, but only for a scalar.
- **Round trips and per-row sub-queries** motivated Parts C and D. The spike measured them; see their sections.

## Design

### Part B — Correlated children (R-FCH-25)

```java
static final FetchPlan<Sale> SALES = FetchPlan.of(QSale.ALL)
        .child(QSale.LINES, LINES, c -> c.orderBy(QLine.NO.asc()))
        .child(QSale.PROMOTIONS, PROMOS,                // a CorrelatedChildField<Sale, Promo>
                (f, sale) -> f.compare(QPromo.STORE_ID, Op.EQ, sale.column(QSale.STORE_ID))
                              .compare(QPromo.STARTS_AT, Op.LTE, sale.column(QSale.SOLD_AT))
                              .compare(QPromo.ENDS_AT, Op.GT, sale.column(QSale.SOLD_AT)),
                c -> c.maxPerParent(20));
```

**Declaration.** `@Child(correlated = true)` on a `List<C>` or `Optional<C>` field names no `key`, `foreignKey` or
`through`; for it the processor generates a `CorrelatedChildField<M, C>`, a sibling of `ChildField` as
`ValueChildField` and `MapChildField` are, so a keyed child's types and `ChildQuery<C>` are unchanged. Correlated
fields stay out of the keyed child index. `MQ3409` at compile time: `key`, `foreignKey` or `through` beside
`correlated`; a child model without a `@PrimaryKey` or a grouped one; a parent model rooted at a `@SourceModel`, at an
entity without a single `@Id`, or at one whose `@Id` is derived (association-valued: the key is read raw, D-100, and
a derived id has no raw value to bind).

**The correlation is part of the call that loads it**, so a missing or misplaced one doesn't compile (P-2):
`FetchPlan#child(CorrelatedChildField<M, C>, FetchPlan<C>, BiFunction<Filters<C>, Outer<M, C>, Filters<C>>)`, and the
same with a trailing `UnaryOperator<ChildQuery<C>>`. The correlation is recorded once into the immutable plan
(INV-9), with R-COL-31's `Outer` lift: `outer.column(QSale.SOLD_AT)` takes only the parent model's columns, compared
through `Filters#compare`. A correlation that lifts nothing is `MQ1309` (its existing meaning, R-COL-31, R-FLT-17;
`reference/90`'s row, which names only `exists`, is updated). `MQ1311` for a lift through a to-many path, as today.
`MQ1711` at the plan build, before the parent's statement (D-138):

- a lift whose path is not the parent root or plain to-one associations from it: an entity join, a source join, a
  treated node, or a `@Join` whose `on(...)` or bound `joinFilter` reads a `QueryParam` (D-198) can't be rebuilt
  without the parent call;
- a lift captured outside the correlation (the child's `where`, order, selection or customizer; `MQ1310` keeps its
  meaning for a lift used outside any correlation);
- a correlated child with neither `maxPerParent(n)` nor `ChildQuery#unbounded()`: a range correlation can fan out
  to parents × children rows, so "no bound" is written, not defaulted (P-3, INV-4, R-FCH-11); keyed children keep
  today's default;
- key groups on a correlated child (a later RFC may admit them).

A path `exists` inside the correlation may use the lift, correlating `p` (R-FLT-17's exemption); a `SubSelect`
`exists` inside it that lifts a parent column is `MQ1310`, as two levels are in R-FLT-17.

**The statement.** Per round, two JPA roots, as close as possible to a keyed load: `from Child c, Parent p where
<child filters> and <correlation> and p.id IN (:keys)`, selecting `p.id` last as a `through` child does. Plain JPA
Criteria, no provider. `getRoots()` is a set, so the engine passes the child's root by reference and never relies on
root order. The child's selection, `@Join`s, filters, order and customizer resolve against a `JoinContext` whose root
is `c`; the lifts resolve on `p` in the same statement, a new mode of the lift (today a lift resolves only inside a
sub-query), with its own join cache so a self-correlation (parent and child the same entity) never resolves a child
column on `p`. **Every join a lift needs off `p` renders `LEFT`**, keeping its `ON` and replaying the parent query's
non-parameterized `joinFilter` on that join: a correlation never changes the parent's rows, and only the correlation
decides which children a parent has, so `isNull` and `or` on a lifted column match as written (R-FLT-27).

A customizer replaces only the child's own filters; the correlation and the parent-key `IN` are ANDed once after it.
A correlation and a child filter through the same to-many child path therefore match independent elements, as two
filters through one to-many path do today.

The parent key is the parent root's single `@Id`, selected hidden in the parent statement whether or not it is a model
field (R-FCH-02), read raw (D-100); a correlated child's executor is rooted at the parent's entity (R-FCH-06). Rounds
are R-FCH-05's; the correlation's binds count in R-FCH-02's one-key bind check and in each round's size. Rows are
grouped by `p.id`, deduplicated on the child's primary key per parent, ordered per parent by the child order (closed
by its primary key), and bounded by `maxPerParent` (`keys × n + 1` rows per round, each (parent, child) pair one row;
repeats from a to-many child order count toward the cap before dedupe, as they do for a keyed child, and `MQ2603`
reports either). A to-one correlated child with two distinct rows is `MQ2601`; `MQ2604` applies to the parent key read
back. A child row may belong to many parents; a child shared by several parents gets its own children set on every
instance.

**What the load keeps** (Part A's contract, which the catalogue checks): per-parent identity; R-FCH-04's dedupe on the
child's primary key per parent; `MQ2601`; `MQ2604`; the child order per parent; `Optional.empty()`/`List.of()` for
none; the child plan running once over all the rows' children afterwards; R-FCH-09; and the treat, phase and bind
refusals of R-FCH-02. A correlated child is not part of any cursor or count.

**Limits the guide states.** The correlation is evaluated again in a second statement: a non-deterministic function
(a user function template, MySQL's per-statement `NOW()`) may differ from the parent statement's view, and a parent
deleted between the statements gets no children (a keyed child would still be found by its foreign key); read in a
snapshot transaction for one view (R-FCH-06). The select audit, the treat checks (a treated node in a correlation is
`MQ4016`, a `CHILD` site), `ChildStatements.run` and the dry run cover correlated children as they cover `through`.
Inspection shows the correlation.

**Reference path.** Correlated children add no optimisation claim, but their batching is checked against an
independent reference: `EngineSwitches#correlatedChildRounds = false` loads each parent alone with
`select … from Child c where exists (select 1 from Parent p where p.id = :key and <correlation>)`, built through the
correlated sub-query lift of R-FLT-17 with its own parent-key bind, so a dropped conjunct or a wrong key column in the
two-root form shows as a difference. The `CORRELATED_CHILD` catalogue compares the two (Part E).

### Part E — Catalogue, faults and the benchmark

**Catalogue** (R-QA-12) `CORRELATED_CHILD`, over RFC 0029 Part A's generated fixture on every R-QA-08 target,
comparing rows, values, children per parent, order, failures and rows read against the reference switch. The
fixture's physical insert order is shuffled against every query and child order, and the JVM runs in a zone with an
odd offset (`Asia/Kathmandu`, +05:45) that differs from the database session's. The fixture gains a correlated shape:
promotions with overlapping periods per store, so one promotion matches many sales and some sales match none.

Cases: range, equality and mixed correlations, a custom operator, a path `exists` in the correlation; lifts through an
`INNER`-declared and a `LEFT` `@Join` whose target is missing, with `eq`, `isNull` and `or`; a self-correlation
(earlier sales of the same store) where parent and child share attribute names; a parent model whose `@PrimaryKey`
differs from its `@Id`, with values colliding with other parents' ids; to-many and to-one (`MQ2601` on two matches); a
child shared by many parents, with its own children set on every instance; `maxPerParent` reached (`MQ2603`) and
`unbounded()`; a child filter through a to-many join; rounds at the bind limit with the correlation's binds; a parent
reached through a join plan, a correlated grandchild; `list`, offset and keyset pages (`before` included, the probe
row), primary-key-first, inline count, export, `byKeys`. No non-deterministic function. And the refusals, each on an
empty page: `MQ1711` for each case, `MQ1309`, `MQ1310` for a lift captured into `where`, `MQ1311` for a to-many lift;
`MQ3409` at compile time in the processor tests.

**Planted faults** (R-QA-15): (1) a correlated child's rows grouped without per-parent dedupe; (2) a correlated
child's correlation with one conjunct dropped; (3) a correlated child's round keyed on the model's `@PrimaryKey`
instead of the root's `@Id` where they differ; (4) a lift resolved on the child's root in a self-correlation; (5) a
lifted join rendered `INNER`. (The spike's faults 7 to 11.)

**The benchmark** (R-QA-17). `FetchPlanBenchmark` gains `page_p` (the first 100 sales with their correlated
promotions), informational: Part B makes no speed claim.

## Part A — Strategies, refusals and fallbacks (not shipped)

The draft's `ChildStrategy` enum (`KEYS`, `MULTISET`), `ChildQuery#strategy`, `MQ1709` for a strategy the definition
rules out, logged fallbacks to `KEYS` and `EngineSwitches#childStrategies` existed to choose `MULTISET`. With Part C
not adopted, keyed rounds are the only strategy, so none of it ships. Its load contract is Part B's "What the load
keeps". A later strategy RFC reintroduces the surface with its own claim; the principles stand: the user chooses and
the engine never picks by cost (P-3); a shape the definition fixes is refused, and only a call or environment gate
falls back, logged and visible to inspection.

## Part C — `MULTISET` (not adopted)

**Proposal.** One hidden selection per `MULTISET` child in the parent statement: a correlated scalar sub-query
aggregating one JSON item per child row in the child order, rendered and decoded as one pair by the provider
(Hibernate 7's `jsonArrayAgg(jsonObject(…))`, through a `ProviderSupport#multisets` SPI and a
`VendorProfile#multiset` answer), each slot equal to the keyed read's tuple value; `MQ2610` for a value that isn't one
complete array; never in a count, an inline count's window, `select()` or the non-unique tie-breaker.

**Hard claim, set before the run:** at least 1.25× faster than `KEYS` on `page_d-latency` (1 ms injected round-trip
latency) on PostgreSQL 17, and `page_d-local` at most 1.10× slower; allocation at most +15%.

**Result** (Hibernate 7.4, PostgreSQL 17, per-fork means): `page_d-local` **2.11× slower** (1.86 → 3.92 ms), allocation
+52%; the per-row JSON aggregate costs about 2.1 ms per 101 rows. `page_mid_d` ran the aggregate for all 43,070
`OFFSET`-skipped rows (`EXPLAIN ANALYZE`, `loops=43171`), 37× slower. The latency leg couldn't be judged: Docker
Desktop's VM quantises injected delay to 1 ms ticks (calibration in the results). The local miss is already past the
bound by 2×, and the engine cost it measures (JSON build and decode per row) doesn't shrink with latency below the
round trips it saves on a two-child page. Equivalence held where it ran (H2 2.5 28/29, PostgreSQL 17 26/29 on the
aggregate's path, all faults caught); H2 hung at full size.

**Future work.** A narrower `MULTISET` RFC may propose it for a route with several sibling or nested collections,
where it removes several round trips per page, with its own claim set before the run and judged with a native-Linux
latency leg at 1 ms and 5 ms.

## Part D — Batched correlated values (not adopted)

**Proposal.** `FetchPlan#batched(ExpressionField)` fills a select-only correlated `count`, `exists`, `min`, `max` or
`sum` with one equality correlation on an integral or `UUID` key by grouped key rounds
(`select inner, terminal(col) … where inner IN (:keys) group by inner`) before mapping, instead of one scalar
sub-query per row; `MQ1710` for a value that isn't batchable.

**Hard claim, set before the run:** at least 1.3× faster than the scalar sub-query on `full_k-local` on PostgreSQL 17;
`page_k` upper bound at most 1.05; allocation at most +2%.

**Result:** `full_k` **0.33×** (448 → 1,342 ms, allocation 6.08×: 23 statements at the 8,192-key clamp and about
2.1 KB per parent filling the batches); `page_k` 2.06× slower. MySQL 8.4: 0.62× and 0.68×. H2 hung at full size. The
scalar sub-query is an index probe per row the database already runs well; the batch adds binds, grouping and a fill
pass in the JVM. Correlated values keep R-COL-31's scalar sub-query.

## New ids (numbers placeholders)

- **R-FCH-25** correlated children (Part B).
- **AC-FCH-53** each `CORRELATED_CHILD` case equals its per-parent reference. **AC-FCH-56** `MQ1711`, `MQ1309` and
  `MQ1310` for each correlation refusal and `MQ3409` for each declaration refusal. **AC-FCH-57** a parent whose lifted
  to-one is missing keeps its row and gets the children the correlation gives it.
- **Codes:** `MQ1711`, `MQ3409`.
- **Not assigned, not reused:** R-FCH-22 (Part A), R-FCH-23 (reserved by this draft for `SUBSELECT`), R-FCH-24
  (Part C), R-COL-42 (Part D), R-VND-35 and R-PRF-12 (Part C's SPI and profile answers); AC-FCH-51, 52, 54, 55,
  AC-COL-71, 72, AC-VND-27, AC-PRF-11; `MQ1709`, `MQ1710`, `MQ2610`.

## Proposed decision

**D-283 — Correlated children adopted; `MULTISET` loads and batched correlated values not adopted (RFC 0032,
2026-12-15, user decision).** Recorded in `reference/92`. Once the equivalence matrix passes, D-283 stands as Part B's
design: a `@Child(correlated = true)` is a generated `CorrelatedChildField<M, C>` loaded by `FetchPlan#child(field,
plan, correlation[, query])`, so a missing or misplaced correlation fails to compile. Each round is two JPA roots keyed
on the parent root's single plain `@Id` read raw (D-100), deduplicated per parent; it needs no provider. Lifts resolve
in the same statement on plain to-one paths, every lifted join `LEFT`, so a correlation never changes the parent's
rows. A correlated child declares `maxPerParent(n)` or `unbounded()`. It is checked against a reference that loads
each parent alone through an `exists` sub-query. **D-284** places it in a milestone and moves the freeze.

## Acceptance spike

Built on a local branch (Parts A to E), run 2026-12-13 to 2026-12-15; [results](0032-spike-results.md) and
[data](0032-spike-data/).

**Done:**

- **Sensitivity:** all 13 planted faults caught on seed 29 (Part B's five on both lines).
- **Rendering:** the two-root statement renders on H2 and PostgreSQL 17 on both lines, with the child's `@Join`s on
  the child root; on PostgreSQL 17 `page_p` drives from `sale_pkey` with `id = ANY(…)` (100 rows, 0.089 ms), not a
  cross product.
- **Cost:** the PR differential step grew by 11.9 s (6.6) and 15.4 s (7.4) for all three catalogues; the whole
  differential suite ran in 277 s and 262 s locally, within the 7-minute budget.
- **Parts C and D's benchmarks:** above; not adopted.

**Remaining gate for Part B (equivalence, hard):** `CORRELATED_CHILD` passes over 50 seeds at `S` and 3 at `M` on
Hibernate 6.6 and 7.4 × H2 2.2 and 2.5, PostgreSQL 14 and 17, MySQL 8.0.31 and 8.4; a mismatch reproduces on three
reruns of its seed, and an engine bug found in keyed loading itself is fixed on its own branch first. The spike ran
the PR seeds on H2 2.5 and PostgreSQL 17 only (80 cases per seed, 27 of them refusals, no unplanted mismatch).

**Spike findings outside this RFC.** `MQ1307`'s bind count over-counts outside batching (a standalone count keeps a
discarded projection's binds; an always-true `OR` branch; `ORDER BY` by ordinal): conservative, never a missed limit.
An exact, provider-observed bind count is a separate RFC.

## Compatibility

New `@Incubating` members only: `Child#correlated`, `CorrelatedChildField`, `FetchPlan#child(CorrelatedChildField,
…)`, `ChildQuery#unbounded`. No existing definition changes SQL; no snapshot changes. Parts A, C and D ship none of
their API.

## Alternatives

- **`SUBSELECT`** (the parent's query as the child's key filter), as Blaze-Persistence offers. Not proposed. Blaze's
  default collection fetch is a join or a select per parent, so a sub-query filter is a large gain there; ours is
  already keyed rounds at the vendor's largest batch, so it would remove only the `IN` binds (about 11 rounds on
  `full_d`). Its risks, from this draft's architect review: a second read of the parents can select another parent set
  (a non-total order under a window, a locked or `SKIP_LOCKED` parent, a concurrent write below a snapshot isolation),
  and a dropped parent silently gets no children (INV-5). A safe form needs a snapshot gate (autocommit, isolation and
  a profile fact per vendor), an unlocked parent and, for windows, an order closed by the primary key in both
  statements, the probe row excluded, a `before` page's reversed order, export pages that dropped a boundary row run
  keyed rounds, and a MySQL fact for `LIMIT` in an `IN` sub-query. A later RFC may propose it, for correlated children
  whose parent sets are large, if a benchmark with a claim set before the run shows it beats Part B's keyed rounds.
- **Correlated children through an entity join** (`root.join(Child.class).on(<correlation>)`): Hibernate-only before
  JPA 3.2, while two roots with a `where` are portable and give inner-join rows, which is all a child needs.
- **Correlated to-one `@Join`s by expression**: refused, as today. A `@Join` must add at most one row per outer row,
  provably, for keys, cursors, counts and exports (R-SRC-23); a predicate can't show that. A correlated `Optional<C>`
  child gives the same model with `MQ2601` on a second match, after the page.
- **The engine picks a strategy by cost.** Rejected: it would need statistics and latency the library doesn't read,
  and two runs of one definition could differ in plan and memory (P-3, P-4).
- **`MULTISET` through database arrays** (`array_agg` per column, typed by JDBC): typed without JSON, but PostgreSQL and
  H2 only, one aggregate per column, and no arrays on MySQL. Left to the narrower `MULTISET` RFC, if any.
- **Annotation-level correlations** (a correlation string on `@Child`): rejected; a correlation needs typed columns and
  lifts, which only the plan has.
- **Value and map children:** out of scope.

## Resolutions recorded

- **Architect review (2026-12-13)**, of the draft with `SUBSELECT`, `MULTISET` and batched values. Four blockers: a
  windowed `S` over an order that isn't total, and a locked or `SKIP_LOCKED` parent, both selecting another parent set
  within one snapshot; a batched value with no setter on a record; and grouped batching sharing a group between keys
  that only the collation calls equal. All applied to the draft; Parts C and D were then not adopted.
- **User decisions (2026-12-13).** `SUBSELECT` moves to Alternatives. `MULTISET`'s hard claim is judged with 1 ms of
  injected round-trip latency. Correlated children (join by expression) join this RFC as Part B.
- **Architect review of Part B (2026-12-13).** Two blockers: `ChildQuery#correlate` couldn't type the parent (the
  correlation now comes with a generated `CorrelatedChildField<M, C>` in `FetchPlan#child`, a compile-time check); and
  a lifted parent join had no stated join type (every lifted join now renders `LEFT`). Also applied: the lift's
  same-statement mode and its limits (`MQ1711`, `MQ1310`); a separate join cache for self-correlation; a required
  `maxPerParent(n)` or `unbounded()`; an independent `exists` reference; `MQ1309` reused, `MQ3409` for the parent's
  shape, `MQ1711` for key groups; the raw parent key stated.
- **Spike departures applied to Part B (2026-12-15).** The example compares lifted columns through
  `Filters#compare`; `MQ3409` also refuses a derived parent `@Id`; correlated fields stay out of the keyed child index;
  `MQ1711`'s parameter check follows a lifted `@Join`'s bound `joinFilter` as well as its `on(...)`; `getRoots()` is a
  set, so the child root is passed by reference (the draft's root order is dropped); a lifted join replays the parent
  query's non-parameterized `joinFilter`; a customizer replaces only the child's own filters, the correlation and
  parent keys ANDed once after it; to-many order repeats count toward `maxPerParent` before dedupe, as for keyed
  children; the reference path builds through the correlated sub-query lift with its own parent-key bind.
- **Spike outcome (user decision, 2026-12-15, D-283).** Parts C and D not adopted (hard claims missed 2–3×); Part B
  adopted subject to the equivalence matrix; Part A's strategy surface not shipped.
