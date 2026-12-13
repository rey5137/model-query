# RFC 0032 — Correlated children, `MULTISET` loads and batched correlated values

- **Status:** draft (2026-12-13), revised after two architect reviews and the user's scope decisions; awaiting the
  acceptance spike
- **Affects:**
  - **`api/15`:** R-FCH-03 (a correlated `@Child`), R-FCH-04/05 (the keyed rounds become the `KEYS` strategy, still the
    default), R-FCH-06 (a `MULTISET` child is read in the parent's statement when it runs), R-FCH-11 (the bound under
    each strategy), R-FCH-12 (the log names the strategy run), R-FCH-18 (key groups need `KEYS` and a keyed child);
    new R-FCH-22 (strategies, fallbacks and refusals), R-FCH-24 (`MULTISET`), R-FCH-25 (correlated children), and
    AC-FCH-51 onwards.
  - **`api/10`:** R-COL-31 (a correlated value may be batched; `Outer` lifts also serve a child correlation); new
    R-COL-42 (batched correlated values) and AC-COL-71 onwards.
  - **`api/11`:** R-QRY-05 (`afterMap` sees a batched value filled); `orderedBy` re-checks batched values.
  - **`engine/20`, `engine/21`:** R-EXE-03/05/15 (a `MULTISET` column is never in a count statement or an inline
    count's window); R-PAG-01 (a `MULTISET` column is never in the non-unique tie-breaker); R-PAG-07
    (primary-key-first: the `MULTISET` column rides on the second step only).
  - **`processor/30`, `processor/31`, `processor/32`:** `@Child#correlated` (`@Incubating`); the generated
    `ChildField` records it; `MQ3409` for a correlated child that also names `key`, `foreignKey` or `through`, or
    whose child model has no `@PrimaryKey`.
  - **`vendor/40`:** new R-VND-35 (`ProviderSupport#multisets(emf)` with `MultisetRenderer` and `Multiset`;
    `VendorProfile#multiset(Optional<String>)`), all `@Incubating`; R-VND-08 (a profile also answers it).
  - **`vendor/41`:** new R-PRF-12 (the built-in profiles' answers, set by the spike) and AC-PRF-11.
  - **`api/16`:** inspection reports each child's strategy, why, and a correlated child's correlation; the
    portability dry run reports the strategy per target and renders correlated children on placeholder keys; the select
    audit counts a decoded `MULTISET` child's getters as it counts a keyed child's.
  - **`delivery/60`:** three Differential rows (`CHILD_MULTISET`, `CORRELATED_CHILD`, `CORRELATED_BATCH`); AC-QA-06's
    60% share gains a declared exclusion for targets where `MULTISET` falls back by design; the fetch-plan
    benchmark's new routes join R-QA-17's supported list, and the benchmark gains an injected-latency leg.
  - **`reference/90`:** `MQ1709` (a strategy the definition's fixed shape rules out), `MQ1710` (a batched value that
    isn't batchable), `MQ1711` (a correlated child's misplaced lift, missing bound or key groups), `MQ2610` (a
    `MULTISET` value that doesn't decode as one complete array), `MQ3409`.
  - **`api/12`:** R-FLT-17 and R-FLT-27 (a lift resolved in the same statement, its joins `LEFT`); `reference/90`'s
    `MQ1309` row (a child correlation lifting nothing).
  - **`delivery/61`:** the new `@Incubating` members.
  - **`model-query-select-audit`:** correlated children counted as `through` children are.
  - **`reference/92`:** D-283 (this RFC, adopted per part), D-284 (milestone placement; the freeze moves).
  - **`model-query-annotations`:** `Child#correlated`.
  - **`model-query-core`:** `ChildStrategy` (`KEYS`, `MULTISET`), `ChildQuery#strategy(ChildStrategy)`,
    `CorrelatedChildField<M, C>` (generated, a sibling of `ChildField`), `FetchPlan#child(CorrelatedChildField,
    FetchPlan, correlation[, query])`, `ChildQuery#unbounded()`, `FetchPlan#batched(ExpressionField)`; the lift's
    same-statement mode in `JoinContext`; all public members `@Incubating`.
  - **`model-query-jpa`:** the paths in the executor; the R-VND-35 SPI; three `EngineSwitches` flags
    (`childStrategies`, `correlatedChildRounds`, `correlatedBatches`).
  - **`model-query-hibernate`:** a `MultisetRenderer` over `jsonArrayAgg`/`jsonObject` (7.x only) decoding through
    Hibernate's dialect-aware JSON reading.
  - **`model-query-tck`:** three catalogues in the differential suite, correlated-child fixtures, new fetch-plan
    benchmark routes and a latency proxy (test scope).
  - No `INV-*` changes. Every existing definition renders the same SQL: each part is opt-in per child or per value.
- **Discussion:** follows the Blaze-Persistence source review (`docs/plan/candidates.md` #2 and #7) and a user
  question on joining by an expression, as Blaze's correlated mappings do.

## Summary

A child today is matched to its parent by key equality only: `key = foreignKey`, or an association path (`through`).
It loads after the parent rows, by their distinct keys, in rounds of `foreignKey IN (…)` (R-FCH-05). That is portable
and needs no snapshot, but it can't express "the promotions whose period contains the sale's time", and it costs a
round trip per child per page.

This RFC adds:

- **Part B — correlated children.** A `@Child(correlated = true)` is matched by a predicate the plan writes over the
  child's columns and lifted parent columns, as a correlated value's is (R-COL-31): ranges, functions, custom
  operators. It loads in keyed rounds rooted at the parent, so one child row may belong to many parents.
- **Part C — `MULTISET`.** A child, keyed or correlated, may be read inside the parent statement as one aggregated
  JSON array per parent, which the provider decodes: one statement and one snapshot instead of two round trips.
- **Part D — batched correlated values** (candidate #7). A select-only correlated `count`, `exists`, `min`, `max` or
  `sum` may be filled by grouped key rounds before mapping, instead of one scalar sub-query per row.

Part A states how a strategy is chosen, refused or falls back. Parts C and D are optimisations, each adopted on its
own measured gain (R-REL-14, R-QA-17); Part B is a feature, adopted on its catalogue. `SUBSELECT` is not proposed
(Alternatives).

## Motivation

- **Children that no key reaches.** A sale's applicable promotions (`promo.start <= sale.soldAt < promo.end` and the
  same store), a contract's invoices within its term, a price row valid at an order's date. Today these need an
  enricher (caller code, R-FCH-08) or an entity load. Blaze-Persistence expresses them as correlated mappings; our
  correlated values (R-COL-31) already accept such a predicate, but only for a scalar.
- **Round trips over a network.** A page of 50 with two children is three round trips. With 1–5 ms per round trip
  to a managed database, the round trips can outweigh the statements. `MULTISET` makes it one statement, hence one
  snapshot, which `KEYS` promises only inside a snapshot transaction (R-FCH-06).
- **Correlated values on big pages.** A correlated `count` or `sum` runs as a sub-plan per row. For an export page of
  5,000 rows that is 5,000 index probes per value; a grouped read by key batches is a few statements.

What this RFC does not claim: that `MULTISET` is faster on a local database. Its JSON costs CPU; its gain is round
trips, and the benchmark measures it with latency injected.

## Design

### Part A — Strategies, refusals and fallbacks (R-FCH-22)

```java
static final FetchPlan<Sale> SALES = FetchPlan.of(QSale.ALL)
        .child(QSale.LINES, LINES, c -> c.orderBy(QLine.NO.asc()).strategy(ChildStrategy.MULTISET))
        .child(QSale.PROMOTIONS, PROMOS,                // a CorrelatedChildField<Sale, Promo>
                (f, sale) -> f.eq(QPromo.STORE_ID, sale.column(QSale.STORE_ID))
                              .lte(QPromo.STARTS_AT, sale.column(QSale.SOLD_AT))
                              .gt(QPromo.ENDS_AT, sale.column(QSale.SOLD_AT)),
                c -> c.maxPerParent(20))
        .batched(QSale.LINE_COUNT);                     // a Correlated.count(...) column of the model
```

- `ChildStrategy` is an enum, `@Incubating`, that may gain constants (a later `SUBSELECT`). `ChildQuery#strategy`
  returns a copy; a second call replaces the first. `KEYS` is the default. Value and map children (R-FCH-19/20/21)
  keep `KEYS`: their queries have no `strategy` in this RFC.
- **The user chooses; the engine never picks by cost** (P-3): it has no row counts or latency, and a choice that
  moved with them would make plans and memory unreproducible.
- **Refusal for what the definition fixes** (P-2): `MQ1709` at the plan build, with R-FCH-04's other child refusals
  (before the parent's statement, even on an empty page, D-138), naming the child, the strategy and the reason:
  `MULTISET` with `keyGroups` or `maxPerParent` (the bound limits rows read, which an aggregate can't, R-FCH-11); on a
  child of a `MULTISET` child (its parent rows come from JSON); with a customizer on the parent or the child; with a
  correlated value or a treated node in the child's selection, filters, order or correlation; with a parent or child
  rooted at a `@SourceModel`; and, unless the spike renders them, with an entity join in the child. A correlated
  `MULTISET` child therefore declares `unbounded()` (Part B). A grouped parent
  stays `MQ1704` (R-FCH-10).
- **Fallback for what the call or environment decides**, once per call before the parent's statement: the child runs
  `KEYS`, and the engine logs at `INFO` once per factory, child field and reason. Inspection (`api/16`) reports the
  strategy that ran per child with its reason, and the dry run reports it per target, so a fallback is never
  invisible to a test. A plan written for Hibernate 7 still runs on 6.6.
- **What every strategy keeps** (the contract the catalogues check): per-parent identity; R-FCH-04's dedupe on the
  child's primary key per parent; `MQ2601` for a to-one child with two rows; `MQ2604` for a child key, or a correlated
  child's parent key read back, equal to no parent key; the child order per parent; `Optional.empty()`/`List.of()` for none; the child plan running once over
  all the rows' children afterwards; R-FCH-09; and the treat, phase and bind refusals of R-FCH-02. The strategy is
  not part of any cursor or count.

### Part B — Correlated children (R-FCH-25)

**Declaration.** `@Child(correlated = true)` on a `List<C>` or `Optional<C>` field names no `key`, `foreignKey` or
`through`; for it the processor generates a `CorrelatedChildField<M, C>`, a sibling of `ChildField` as
`ValueChildField` and `MapChildField` are, so a keyed child's types and `ChildQuery<C>` are unchanged. `MQ3409` at
compile time: `key`, `foreignKey` or `through` beside `correlated`; a child model without a `@PrimaryKey` or a
grouped one; a parent model rooted at a `@SourceModel` or at an entity without a single `@Id`.

**The correlation is part of the call that loads it**, so a missing or misplaced one doesn't compile (P-2):
`FetchPlan#child(CorrelatedChildField<M, C>, FetchPlan<C>, BiFunction<Filters<C>, Outer<M, C>, Filters<C>>)`, and the
same with a trailing `UnaryOperator<ChildQuery<C>>`. The correlation is recorded once into the immutable plan
(INV-9), with R-COL-31's `Outer` lift: `outer.column(QSale.SOLD_AT)` takes only the parent model's columns. A
correlation that lifts nothing is `MQ1309` (its existing meaning, R-COL-31, R-FLT-17; `reference/90`'s row, which
names only `exists`, is updated). `MQ1311` for a lift through a to-many path, as today. `MQ1711` at the plan build,
before the parent's statement (D-138):

- a lift whose path is not the parent root or plain to-one associations from it: an entity join, a source join, a
  treated node, or a `@Join` whose `on(...)` reads a `QueryParam` (D-198) can't be rebuilt without the parent call;
- a lift captured outside the correlation (the child's `where`, order, selection or customizer; `MQ1310` keeps its
  meaning for a lift used outside any correlation);
- a correlated child with neither `maxPerParent(n)` nor `ChildQuery#unbounded()`: a range correlation can fan out
  to parents × children rows, so "no bound" is written, not defaulted (P-3, INV-4, R-FCH-11); keyed children keep
  today's default;
- key groups on a correlated child (a later RFC may admit them).

A path `exists` inside the correlation may use the lift, correlating `p` (R-FLT-17's exemption); a `SubSelect`
`exists` inside it that lifts a parent column is `MQ1310`, as two levels are in R-FLT-17.

**The statement (`KEYS`).** Per round, two JPA roots, the child's first so `getRoots()` holds the child's root then
the parent's, as close as possible to a keyed load: `from Child c, Parent p where <correlation> and <child filters>
and p.id IN (:keys)`, selecting `p.id` last as a `through` child does. Plain JPA Criteria, no provider. The child's
selection, `@Join`s, filters, order and customizer resolve against a `JoinContext` whose root is `c`; the lifts
resolve on `p` in the same statement, a new mode of the lift (today a lift resolves only inside a sub-query), with
its own join cache so a self-correlation (parent and child the same entity) never resolves a child column on `p`.
**Every join a lift needs off `p` renders `LEFT`, keeping its `ON`, under every strategy**: a correlation never
changes the parent's rows, and only the correlation decides which children a parent has, so `isNull` and `or` on a
lifted column match as written (R-FLT-27).

The parent key is the parent root's single `@Id`, selected hidden in the parent statement whether or not it is a model
field (R-FCH-02), read raw (D-100); a correlated child's executor is rooted at the parent's entity (R-FCH-06). Rounds
are R-FCH-05's; the correlation's binds count in R-FCH-02's one-key bind check and in each round's size. Rows are
grouped by `p.id`, deduplicated on the child's primary key per parent, ordered per parent by the child order (closed
by its primary key), bounded by `maxPerParent` (`keys × n + 1` rows per round, each (parent, child) pair one row), and
a to-one correlated child with two distinct rows is `MQ2601`; `MQ2604` applies to the parent key read back. A child
row may belong to many parents; a child shared by several parents gets its own children set on every instance.

**Limits the guide states.** The correlation is evaluated again in a second statement: a non-deterministic function
(a user function template, MySQL's per-statement `NOW()`) may differ from the parent statement's view, and a parent
deleted between the statements gets no children (a keyed child would still be found by its foreign key); read in a
snapshot transaction for one view (R-FCH-06). Under `MULTISET` the correlation runs once, in the parent statement.
The select audit, the treat checks (a treated node in a correlation is `MQ4016`, a `CHILD` site),
`ChildStatements.run` and the dry run cover correlated children as they cover `through`. Inspection shows the
correlation.

**Reference path.** Correlated children add no optimisation claim, but their batching is checked against an
independent reference: `EngineSwitches#correlatedChildRounds = false` loads each parent alone with
`select … from Child c where exists (select 1 from Parent p where p.id = :key and <correlation>)`, through R-FLT-17's
existing sub-query lift, so a dropped conjunct or a wrong key column in the two-root form shows as a difference. The
`CORRELATED_CHILD` catalogue compares the two (Part E).

### Part C — `MULTISET` (R-FCH-24)

**The statement.** The parent statement gains one hidden selection per `MULTISET` child: a correlated scalar
sub-query over the child's root, with the child's filters, its `@Join`s and the correlation (`foreignKey = parent key`
for a keyed child; the `through` join from a correlated parent root; the user's correlation for a correlated child),
aggregating one item per child row in the child order. The engine builds the items (the child's selection, its
primary key and, for a keyed child, its key column) and the order, and asks
`MultisetRenderer#aggregate(cb, subquery, items, order)` for a `Multiset`: the column expression and its decoder, built
as one pair so slot positions can't drift. The engine never writes JSON.

**Decoding.** `Multiset#decode(Object)` returns one `Object[]` per child row, each slot equal to what `Tuple#get(i)`
returns for that item in the keyed read: after the `AttributeConverter`, before the model's converter (R-COL-11). The
engine's `Row`, `RowMapper` and direct mapping (D-184, D-267) then run unchanged, and so do dedupe, `MQ2601`,
`MQ2604` and the child plan. Vendor differences come from Hibernate's dialect-aware JSON reading, never a vendor branch
(INV-6). When the renderer can't promise that equality for an item, `aggregate` returns empty and the child falls back.
A value that isn't one complete JSON array (a truncated emulation, an invalid document) is `MQ2610` naming the child
field and the parent key, never a short list.

**Where it rides.** `list`, `page`, `export`, `first`, `one`, `byKeys`; the second step of primary-key-first. Never in
a count, an inline count's window (R-EXE-15), `select()` (so `orderedBy` and Spring `Sort` can't order by it, as
R-FCH-02's columns can't) or R-PAG-01's non-unique tie-breaker. A one-statement read is one snapshot.

**Fallbacks:** Hibernate 6.6 and any provider without a renderer; a profile answering `false` for the database
version; a `DISTINCT` parent statement on a vendor whose JSON type has no equality; and an item the renderer declines.

### Part D — Batched correlated values (R-COL-42)

`FetchPlan#batched(ExpressionField<M, ?>)` names a correlated value of the plan's selection to fill after the
statement and before mapping, instead of in the statement. It is batchable when (`MQ1710` otherwise, naming the
value):

- its terminal is `count`, `exists`, `min`, `max` or `sum` (not `first`: one row per key needs a window);
- its correlation is exactly one `EQ` between one lifted outer column and one inner column, ANDed with filters that
  lift nothing;
- the lifted column's attribute type is integral or `UUID`, where SQL equality is Java equality (the rule of D-266
  and D-271): a `String` key on a case-insensitive or padded collation, or a `BigDecimal` key, could share a group
  between two outer keys that the scalar sub-query keeps apart;
- it is selected bare: not composed into another expression, and not read, by R-COL-31's equality, by a filter, an
  order, a `having` or a group key of the same query; the query is not grouped.

The check runs at the plan build and again on every copy that gains an order (`orderedBy`, a Spring `Sort` applied per
call), where an order on the value is `MQ1710`. The value stays in `select()`.

**How it runs.** The statement selects the lifted outer column in the value's slot, hidden (R-FCH-02). After the
statement and before any row is mapped, the distinct non-null raw values are read in R-FCH-05's rounds by
`select inner, terminal(col) from S where <own filters> and inner IN (:keys) group by inner`, and each `Row`'s slot is
overwritten with its key's value; a key with no group, and a `NULL` outer key, get `0` for `count`, `false` for
`exists` and `NULL` for the others, exactly as the scalar sub-query does. `afterMap`, finishers, direct mapping and the
select audit then see the filled value. The probe row and rows later dropped by export dedupe are batched too, which
costs a few extra keys. A batched value makes `stream` refuse with `MQ2605` as a child does, and counts keep
R-EXE-05's lifted row-changing joins as they do today.

The tradeoff: `batched(ExpressionField)` accepts any expression and refuses a non-correlated one at the plan build; a
`Correlated` subtype would make that a compile error (P-2) but needs processor changes, which this part avoids.

### Part E — Catalogues, faults and the benchmark

**Catalogues** (R-QA-12), each over RFC 0029 Part A's generated fixture on every R-QA-08 target, comparing rows,
values, children per parent, order, failures and rows read against the reference switch. The fixture's physical insert
order is shuffled against every query and child order, and the JVM runs in a zone with an odd offset
(`Asia/Kathmandu`, +05:45) that differs from the database session's. The fixture gains a correlated shape: promotions
with overlapping periods per store, so one promotion matches many sales and some sales match none.

- `CHILD_MULTISET` (`EngineSwitches#childStrategies = false` forces `KEYS`): to-many and to-one children,
  `foreignKey`, `through` and correlated, many-to-many, a child filter through a to-many join (dedupe), a child with
  its own child, join plan and enricher; `list` (limited and not), offset and keyset pages at 1, 7 and 50 (`before`
  included), primary-key-first, `byKeys`, keyset and offset export, inline count, a non-unique source's offset page; a
  parent with no children, a call with no parents, a NULL key; typed child columns: `UUID` native and as text, enums
  as `STRING` and `ORDINAL`, an `@Convert` column, `BigDecimal` at scale 4 with trailing zeros, `Double` `NaN`,
  `Instant`, `OffsetDateTime`, `LocalDate`, `byte[]`, MySQL `BIT(1)` `Boolean`, a null in every column, and a string
  with quotes, backslashes and non-BMP characters. Every case declares `OPTIMISED` or `FALLBACK` with its reason, and
  the runner checks it (SQL shows the aggregate).
- `CORRELATED_CHILD` (`EngineSwitches#correlatedChildRounds = false` loads per parent through `exists`): range,
  equality and mixed correlations, a custom operator, a path `exists` in the correlation; lifts through an
  `INNER`-declared and a `LEFT` `@Join` whose target is missing, with `eq`, `isNull` and `or`, under `KEYS` and
  `MULTISET`; a self-correlation (earlier sales of the same store) where parent and child share attribute names; a
  parent model whose `@PrimaryKey` differs from its `@Id`, with values colliding with other parents' ids; to-many and
  to-one (`MQ2601` on two matches); a child shared by many parents, with its own children set on every instance;
  `maxPerParent` reached (`MQ2603`) and `unbounded()`; a child filter through a to-many join; rounds at the bind limit
  with the correlation's binds; a parent reached through a join plan, a correlated grandchild; `list`, offset and
  keyset pages (`before` included, the probe row), primary-key-first, inline count, export, `byKeys`. No
  non-deterministic function (`KEYS` and `MULTISET` differ there by design). And the refusals, each on an empty page:
  `MQ1711` for each case, `MQ1309`, `MQ1310` for a lift captured into `where`, `MQ1311` for a to-many lift, and
  `MQ3409`.
- `CORRELATED_BATCH` (`EngineSwitches#correlatedBatches = false` renders the scalar sub-query): each terminal, keys
  with and without rows, a NULL outer key, a `sum` over each R-AGG-04 type, rounds at the bind limit, `afterMap`
  reading the value, an offset export with dedupe at a page edge; and `MQ1710` for a `String` key, a composed value,
  an `orderedBy` on the value and a grouped query.
- AC-QA-06's 60% optimised share per catalogue excludes, by declaration, the targets where `MULTISET` falls back by
  design (Hibernate 6.6, and a vendor whose profile answers `false`), as RFC 0029's spike did.

**Planted faults** (R-QA-15): (1) the aggregate without the child order; (2) the correlated sub-query without the
child's filter; (3) a decoder reading `BigDecimal` through `double`; (4) a decoder dropping `BigDecimal` scale; (5) a
decoder reading a timestamp in the JVM zone; (6) the `MULTISET` column in the non-unique tie-breaker; (7) a correlated
child's rows grouped without per-parent dedupe; (8) a correlated child's correlation with one conjunct dropped; (9) a
correlated child's round keyed on the model's `@PrimaryKey` instead of the root's `@Id` where they differ; (10) a lift
resolved on the child's root in a self-correlation; (11) a lifted join rendered `INNER`; (12) a batch
yielding `NULL` for a missing `count`; (13) a batch keyed on the converted outer value. R-QA-16 runs every fault on H2,
so faults 1 to 6 need H2 2.5 on Hibernate 7.4 answering `true` for `MULTISET`; if the spike sets H2 to `false`, those
faults run on PostgreSQL in the PR job instead.

**The benchmark** (R-QA-17). `FetchPlanBenchmark` gains the strategy as a parameter on route d and new routes:
`page_mid_d` (a 100-row offset `page` at 50% depth), `page_count_d` (the first 100-row `page` under inline count),
`page_p` (the first 100 sales with their correlated promotions, informational: Part B makes no speed claim), and
`full_k` / `page_k` (sales with `Correlated.count(lines)` and `Correlated.sum(lines.amount)` selected, batched or not).
Every route also runs through a Toxiproxy container (Testcontainers, test scope) adding **1 ms latency to each round
trip**, the `-latency` leg, alongside the direct `-local` leg. `benchmarks.yml` gains a `vendor` input (PostgreSQL 17,
MySQL 8.4, H2 for the local leg only) and a `latency` input. Hibernate 7.4, reference and candidate back to back in one
job.

**Thresholds, set before the run.** Each optimisation's hard claim decides that part alone:

- **`MULTISET` (hard):** at least 1.25× faster than `KEYS` on `page_d-latency` on PostgreSQL 17. On the local leg,
  `page_d-local` may be at most 1.10× slower (upper one-sided 99.9% Welch bound); `full_d`, `page_mid_d` and
  `page_count_d` are reported on both legs, not judged, and the guide states what they show (the select-list
  sub-query may run for rows `OFFSET` skips, or for every row under the count window).
- **Batched values (hard):** at least 1.3× faster than the scalar sub-query on `full_k-local` on PostgreSQL 17. No
  regression on `page_k` on either leg: upper bound at most 1.05.
- **Allocation:** at most +2% for batched values; at most +15% for `MULTISET`, whose JSON decoding allocates by design
  (a departure from RFC 0029 that the adopting `D-n` records).
- **Other vendors:** a built-in profile answers `true` for `MULTISET` on MySQL 8.4 or H2 only where that vendor's run
  meets the same bounds (H2 on its local leg); otherwise `false` (R-PRF-12). A miss there is an outcome, not a failure
  of the part.

### Vendor and provider SPI (R-VND-35)

- `ProviderSupport#multisets(EntityManagerFactory)`: `Optional<MultisetRenderer>`, whose
  `aggregate(CriteriaBuilder, Subquery<?>, List<Selection<?>> items, List<Order> order)` returns `Optional<Multiset>`;
  `Multiset` has `column()` and `decode(Object) → List<Object[]>`. Hibernate 7.x renders
  `jsonArrayAgg(jsonObject(…), order)` with nulls kept; 6.6 returns empty.
- `VendorProfile#multiset(Optional<String> databaseVersion)`: `false` by default, so a third-party profile renders
  what it renders today.
- Part B needs no SPI: a second root and a `where` are plain JPA Criteria.

### New ids (numbers placeholders)

- **R-FCH-22** strategies, refusals and fallbacks (Part A); **R-FCH-24** `MULTISET` (Part C); **R-FCH-25** correlated
  children (Part B); **R-COL-42** batched values (Part D); **R-VND-35** the SPI; **R-PRF-12** the built-in answers.
  R-FCH-23 stays unassigned (reserved by this draft for `SUBSELECT`, now in Alternatives; it is not reused).
- **AC-FCH-51** each `CHILD_MULTISET` case returns the same rows, children, order and failures as under `KEYS`, with
  the declared share on the aggregate's path. **AC-FCH-52** `MQ1709` for each refusal, before the parent's statement on
  an empty page. **AC-FCH-53** each `CORRELATED_CHILD` case equals its per-parent reference. **AC-FCH-54** `MQ2610` on
  a truncated and on an invalid array. **AC-FCH-55** each fallback reason logs once and shows in inspection and in the
  dry run. **AC-FCH-56** `MQ1711`, `MQ1309` and `MQ1310` for each correlation refusal and `MQ3409` for each
  declaration refusal. **AC-FCH-57** a parent whose lifted to-one is missing keeps its row and gets the children the
  correlation gives it, under `KEYS` and `MULTISET`.
  **AC-COL-71** a batched value equals the scalar sub-query for every terminal, missing key and NULL key, and
  `afterMap` sees it. **AC-COL-72** `MQ1710` for each non-batchable shape, at the plan build and on an ordered copy.
  **AC-VND-27** a third-party profile that overrides nothing renders today's SQL for a plan that asks for `MULTISET`.
  **AC-PRF-11** each built-in profile's answers match R-PRF-12.

### Proposed decision

**D-283 — Correlated children, `MULTISET` loads and batched correlated values (RFC 0032).** A `@Child(correlated =
true)` is a generated `CorrelatedChildField<M, C>` loaded by `FetchPlan#child(field, plan, correlation[, query])`, so a
missing or misplaced correlation fails to compile. Each round is two JPA roots, the child's first, keyed on the parent
root's single `@Id` read raw (D-100), deduplicated per parent; it needs no provider. Lifts resolve in the same
statement on plain to-one paths, every lifted join `LEFT` under every strategy, so a correlation never changes the
parent's rows. A correlated child declares `maxPerParent(n)` or `unbounded()`. It is checked against a reference that
loads each parent alone through an `exists` sub-query. A child loads by `KEYS` (R-FCH-05, the reference and the default) or `MULTISET` (a JSON
aggregate in the parent statement, rendered and decoded as one pair by the provider, each value equal to the keyed
read's tuple value), as its `ChildQuery#strategy` asks; a strategy the definition's fixed shape rules out is `MQ1709`,
and only call and environment gates fall back to `KEYS`, logged once and reported by inspection. A select-only
correlated value with one equality correlation on an integral or `UUID` key may be filled before mapping by grouped key
rounds (`FetchPlan#batched`). Part B is admitted on its catalogue; Parts C and D under D-270 with their switch,
catalogue, faults and benchmark result; a part whose hard claim fails is not adopted and its API does not ship.

## Acceptance spike

Build Parts A to E on a local branch, each part separable.

**Matrix:** Hibernate 6.6 and 7.4 × H2 2.2 and 2.5, PostgreSQL 14 and 17, MySQL 8.0.31 and 8.4.

**Pass:**

- **Equivalence (hard gate):** the three catalogues pass over 50 seeds at `S` and 3 at `M` on the whole matrix; a
  mismatch reproduces on three reruns of its seed. An engine bug found in `KEYS` itself is fixed on its own branch
  first.
- **Sensitivity:** each planted fault is caught within the three PR seeds.
- **Rendering:** the correlated child's two-root statement renders on every vendor and both lines with the child's
  `@Join`s on the second root, and its plan on PostgreSQL 17 (`EXPLAIN`) drives from `p.id IN (…)` rather than a cross
  product. `jsonArrayAgg` with an order and nulls kept renders natively on PostgreSQL and H2 2.5; on MySQL and H2 2.2
  the spike records the rendering (an emulation over `group_concat` is bounded by `group_concat_max_len`, which
  `MQ2610` must catch, and that vendor then answers `false`). It records whether an entity join renders inside the
  correlated sub-query (else `MQ1709`), and whether PostgreSQL evaluates the select-list sub-query for skipped `OFFSET`
  rows (`EXPLAIN ANALYZE` on `page_mid_d`).
- **Decoding:** every typed column of the catalogue decodes equal to the keyed read's tuple value, on every vendor and
  version answering `true`.
- **Benchmarks:** Part E's thresholds on Hibernate 7.4; the latency proxy's added time is checked on a bare
  `select 1` before timing (1 ms ± 0.2 per round trip).
- **Cost:** the new catalogues keep the PR differential step within its 7-minute budget on both lines (today 5:00 and
  5:37); cases move to nightly if they don't.

The spike reports, per part, vendor and version, the cases run, the share on the strategy's path, mismatches, the
renderings, the benchmark ratios with their bounds on both legs, and the profile answers it proposes.

## Compatibility

New `@Incubating` members only: `Child#correlated`, `CorrelatedChildField`, `FetchPlan#child(CorrelatedChildField,
…)`, `ChildQuery#unbounded`, `ChildStrategy`, `ChildQuery#strategy`,
`FetchPlan#batched`, and the R-VND-35 SPI members with defaults. No existing definition changes SQL; no snapshot
changes. A part not adopted ships none of its API.

## Alternatives

- **`SUBSELECT`** (the parent's query as the child's key filter), as Blaze-Persistence offers. Not proposed. Blaze's
  default collection fetch is a join or a select per parent, so a sub-query filter is a large gain there; ours is
  already keyed rounds at the vendor's largest batch, so it would remove only the `IN` binds (about 11 rounds on
  `full_d`). Its risks, from this draft's architect review: a second read of the parents can select another parent set
  (a non-total order under a window, a locked or `SKIP_LOCKED` parent, a concurrent write below a snapshot isolation),
  and a dropped parent silently gets no children (INV-5). A safe form needs a snapshot gate (autocommit, isolation and
  a profile fact per vendor), an unlocked parent and, for windows, an order closed by the primary key in both
  statements, the probe row excluded, a `before` page's reversed order, export pages that dropped a boundary row run
  `KEYS`, and a MySQL fact for `LIMIT` in an `IN` sub-query. A later RFC may propose it, for correlated children whose
  parent sets are large, if a benchmark shows it beats Part B's keyed rounds.
- **Correlated children through an entity join** (`root.join(Child.class).on(<correlation>)`): Hibernate-only before
  JPA 3.2, while two roots with a `where` are portable and give inner-join rows, which is all a child needs.
- **Correlated to-one `@Join`s by expression**: refused, as today. A `@Join` must add at most one row per outer row,
  provably, for keys, cursors, counts and exports (R-SRC-23); a predicate can't show that. A correlated `Optional<C>`
  child gives the same model with `MQ2601` on a second match, after the page.
- **The engine picks a strategy by cost.** Rejected: it would need statistics and latency the library doesn't read,
  and two runs of one definition could differ in plan and memory (P-3, P-4).
- **`MULTISET` through database arrays** (`array_agg` per column, typed by JDBC): typed without JSON, but PostgreSQL and
  H2 only, one aggregate per column, and no arrays on MySQL. A renderer choice the spike may compare.
- **Annotation-level strategies or correlations** (`@Child(strategy = …)`, a correlation string): rejected; the cost
  depends on the call, and a correlation needs typed columns and lifts, which only the plan has.
- **Batching in the mapped models** (`with` on the model): rejected; a record column has no setter, and `afterMap`,
  finishers and direct mapping read the value. Filling the `Row` before mapping needs no processor change.
- **Batching `first`** through a window (`row_number() over (partition by inner)`): left for a later RFC.
- **Value and map children:** out of scope. They also run in key rounds and could take a strategy later; the gain is
  unmeasured.

## Resolutions recorded

- **Architect review (2026-12-13)**, of the draft with `SUBSELECT`, `MULTISET` and batched values. Four blockers: a
  windowed `S` over an order that isn't total, and a locked or `SKIP_LOCKED` parent, both selecting another parent set
  within one snapshot; a batched value with no setter on a record (Part D now fills the `Row` before mapping); and
  grouped batching sharing a group between keys that only the collation calls equal (Part D now takes integral and
  `UUID` keys only). Also applied: definition-fixed shapes are `MQ1709`, not fallbacks; the `MULTISET` SPI renders and
  decodes as one pair against the keyed read's tuple value; the `MULTISET` column stays out of `select()`, counts and
  the non-unique tie-breaker; benchmark routes judge where each part is meant to be used; faults gained a shuffled
  fixture, an odd zone, scale loss and the tie-breaker; AC-QA-06 declares its exclusions.
- **User decisions (2026-12-13).** `SUBSELECT` moves to Alternatives: over keyed rounds at the vendor's largest batch
  its gain is the `IN` binds only, and its safe form needs the gates above. `MULTISET`'s hard claim is judged with
  1 ms of injected round-trip latency, since its gain is round trips, which a local container hides. Correlated
  children (join by expression) join this RFC as Part B.
- **Architect review of Part B (2026-12-13).** Two blockers: `ChildQuery#correlate` couldn't type the parent (the
  correlation now comes with a generated `CorrelatedChildField<M, C>` in `FetchPlan#child`, a compile-time check); and
  a lifted parent join had no stated join type, so an `INNER` one would drop children under `KEYS` and parent rows
  under `MULTISET` (every lifted join now renders `LEFT`). Also applied: the lift's same-statement mode and its
  limits (`MQ1711` for lifts that can't be rebuilt, `MQ1310` outside the correlation); a separate join cache for
  self-correlation; the child's root first in `getRoots()`; a required `maxPerParent(n)` or `unbounded()`; an
  independent `exists` reference; `MQ1309` reused, `MQ3409` for the parent's shape, `MQ1711` for key groups; the raw
  parent key stated; catalogue, faults and Affects completed.
