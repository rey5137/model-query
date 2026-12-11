# RFC 0030 — Faster keyset predicates

- **Status:** not adopted as D-274 (2026-12-11, user decision): the acceptance spike failed its hard claim
  (`rfc/0030-spike-results.md`)
- **Affects:**
  - **`engine/21`:** R-PAG-06 (the OR-expansion stays as the reference form); R-PAG-07 and D-82 (the bind bound
    becomes `k(k+1)/2 + 1`); new R-PAG-28 (the forms), R-PAG-29 (the row-value form's renderer and binds) and
    R-PAG-30 (what every form keeps), and AC-PAG-34 to AC-PAG-37.
  - **`vendor/40`:** R-VND-08 (a profile also states two planner facts the engine reads); new R-VND-33
    (`VendorProfile#keyset(KeysetFeature, Optional<String>)`) and R-VND-34 (`ProviderSupport#rowValues(emf)`), and
    AC-VND-25.
  - **`vendor/41`:** §5 shows the forms; new R-PRF-12 (the built-in profiles' answers, set by the acceptance spike,
    by database version where it matters) and AC-PRF-11.
  - **`delivery/60`:** a `KEYSET_FORM` row in the Differential table (R-QA-12); R-QA-14 notes that this switch's
    preflight is the forced form's; R-QA-10's PIT scope covers the new form code in `Keyset`.
  - **`delivery/61`:** the new `@Incubating` SPI members.
  - **`SPEC.md`:** §4's Paging row loses "row-value keyset per vendor" from Future.
  - **`reference/92`:** D-274; a later D-n places the milestone and moves the freeze.
  - **`model-query-jpa`:** `KeysetFeature` and `RowValueRenderer` (new, `@Incubating`, `jpa.spi`), a default method
    on `VendorProfile` and on `ProviderSupport`, the forms in `Keyset`, and a package-private `KeysetForm` override in
    `EngineSwitches`.
  - **`model-query-hibernate`:** a `RowValueRenderer` over Hibernate's tuple comparison, probed per factory.
  - **`model-query-tck`:** the keyset catalogue in the differential suite and a keyset benchmark route.
  - No `INV-*` changes. The rendered SQL of keyset statements after a cursor changes on built-in profiles that adopt
    a form, so the keyset SQL snapshots change.
- **Discussion:** follows the Blaze-Persistence source review (`docs/plan/candidates.md` #3)

## Summary

A keyset page after a cursor renders an OR-expansion today: `(a > :ka) OR (a = :ka AND id > :kid)`. That is correct
everywhere, but no database reads it as an index range starting at the cursor. A deep page then scans every index
entry before the cursor and filters it out, so later pages cost more and more. This RFC adds two forms that keep
exactly the same rows. The **bounded** form ANDs a plain range on the leading key (`a >= :ka`) onto the expansion.
It is portable JPA Criteria. The **row-value** form also compares runs of same-direction keys as one row value
(`(a, id) > (:ka, :kid)`) through the provider. Each `VendorProfile` states which of the two its database's planner
uses well; the expansion remains the reference form and the default for profiles outside the library. Both forms go
through RFC 0029's gate: a reference switch, a differential catalogue with planted faults, and a benchmark showing
the gain on each vendor whose profile adopts the form.

## Motivation

For order `(created DESC, id DESC)` with an index on `(created, id)` and `created` given explicit `nullsFirst()`
(so it has no NULL branch after a cursor), page 400 of 50 rows renders:

```sql
where (s.created < ?) or (s.created = ? and s.id < ?)
order by s.created desc nulls first, s.id desc
fetch first 51 rows only
```

PostgreSQL's planner can't turn a top-level OR into an index condition, so the plan is an index scan from the top of
`(created, id)` with the predicate as a filter: about 20,000 entries read and dropped to return 51. MySQL's range
optimiser can build ranges from the OR on some versions and shapes and not on others. Either way, a keyset walk is
quadratic in the table where it should be linear, and the cost grows with depth: the case that keyset paging exists
to make cheap. Blaze-Persistence's `KeysetPaginationHelper` renders a range bound with an exclusion for this reason,
and its documentation recommends row values where the database supports them.

Under the default `keyset.null-keys=fail`, the same order without explicit precedence keeps an `OR created IS NULL`
branch (R-PAG-05, R-PRF-09), so a NULL is read and refused. Whether a database can still use the range then depends
on whether it knows the column is `NOT NULL` and drops the term: MySQL documents that it does; PostgreSQL does from
17 on. On a schema-nullable column the gain is smaller or absent. The spike measures both cases, and a profile's
answer may depend on the database version (R-PRF-12).

The rule that would allow it is already written down as not yet: R-PAG-06 calls row-value comparison "a possible later
optimisation, not the default (P-4)", and `SPEC.md` §4 lists "row-value keyset per vendor" under Future. RFC 0029 now
gives an optimisation the harness it needs: this RFC is its first new user.

## Design

### Part A — The forms

For keys `k1 … kn` with cursor values `v1 … vn`, `beyond(i)` is today's per-key term (`Keyset.beyond`): `ki > vi`
(or `<` under DESC), plus `OR ki IS NULL` when R-PRF-09 adds a NULL branch, or `ki IS NOT NULL` / nothing for a NULL
cursor value. `P(i)` is the prefix `k1 = v1 AND … AND k(i-1) = v(i-1)`, with `IS NULL` where the cursor value is
NULL. `E` is today's OR-expansion: `OR over i of (P(i) AND beyond(i))`.

1. **`EXPANSION`** is `E`, unchanged (R-PAG-06, R-PRF-09). It is the reference form.
2. **`BOUNDED`** is `B AND E`, where `B` bounds the leading key: `k1 >= v1` (`<=` under DESC), with
   `OR k1 IS NULL` exactly when `beyond(1)` keeps a NULL branch. When `v1` is NULL, `B` is `k1 IS NULL` under NULLS
   LAST and is omitted under NULLS FIRST. `B` is plain JPA Criteria, so this form works on every vendor and provider.
3. **`ROW_VALUE`** is `BOUNDED` with each **run** of `E` compared as one row value. A run is a maximal sequence of
   two or more consecutive keys `ks … kt` with the same direction, a non-NULL cursor value and a bind the provider
   types by the column (R-PAG-29). The branches `s … t` of `E` become one branch, with the run's NULL branches nested
   under its prefix:

   ```
   P(s) AND ( (ks, …, kt) > (vs, …, vt)
              OR ks IS NULL                              -- where beyond(s) keeps a NULL branch
              OR (ks = vs AND k(s+1) IS NULL)            -- where beyond(s+1) keeps one
              OR … )
   ```

   (`<` under DESC.) A key outside every run renders as in `E`. Without a `RowValueRenderer` the form is `BOUNDED`.

**What is guaranteed.** Each form keeps a row exactly when `E` keeps it (evaluates to TRUE for it), for every cursor
and every row, NULLs included. For `BOUNDED`, every branch of `E` implies `B`. For `ROW_VALUE`, SQL defines a row
comparison as the lexicographic expansion (`(a, b) > (x, y)` ≡ `a > x OR (a = x AND b > y)`), which is TRUE exactly
where the run's non-NULL branches of `E` are TRUE, and the nested branches add back the rows `E` reached through
`OR kj IS NULL`. Where `E` is UNKNOWN, a form may be UNKNOWN or FALSE; this is equivalent only because no form is
ever negated, and the engine never places a keyset predicate under `NOT`.

For `(created DESC nullsFirst(), id DESC)`, which has no NULL branch after a non-NULL cursor:

```sql
-- EXPANSION
(s.created < ?) or (s.created = ? and s.id < ?)
-- BOUNDED
s.created <= ? and ((s.created < ?) or (s.created = ? and s.id < ?))
-- ROW_VALUE
s.created <= ? and (s.created, s.id) < (?, ?)
```

Under the default `fail` without explicit precedence, the same order renders, for `ROW_VALUE`,
`(s.created <= ? or s.created is null) and ((s.created, s.id) < (?, ?) or s.created is null)`.

`before` uses the reversed keyset (R-PAG-20) and so the same forms over flipped directions and precedences; R-PAG-22's
bare reversal touches only the `ORDER BY`. A write's key loop (`Keyset.ofKey`, D-63) is a run of the primary-key
columns: a composite key renders as one row value, and a single key is unchanged in every form.

**Treated statements.** A statement with any treated node renders `EXPANSION`. `B` on a treated key would add a
top-level conjunct over the treated root, which changes the narrowing attribution of R-VND-26 and AC-VND-21, and the
treated-path preflight's SQL-AST walk has never seen a tuple comparison. Extending both is left to a later decision
with its own catalogue.

**Nullability is never read from the mapping.** A key that keeps its `OR k IS NULL` branch under `fail` (D-30, D-35)
keeps it in every form, so a NULL is still read and refused with `MQ2202` where the mapping says a column can't hold
one but the data does.

### Part B — Who chooses

- **`VendorProfile#keyset(KeysetFeature feature, Optional<String> databaseVersion)`** (`@Incubating`, R-VND-33)
  answers two facts about the database's planner, both `false` by default, after the precedent of
  `operators(OperatorFeature)` and `sources(SourceFeature, Optional<String>)`:
  - `RANGE_BOUND`: the planner uses a leading-key range ANDed onto an OR as an index range condition;
  - `ROW_VALUE`: the planner uses a native row-value comparison as an index range condition.

  The engine renders `ROW_VALUE` when both answer `true` and the provider has a renderer, `BOUNDED` when
  `RANGE_BOUND` answers `true`, else `EXPANSION`. A profile outside the library renders exactly what it renders today
  (P-4). The built-in profiles answer as the acceptance spike measured, per database version where the plans differ
  (R-PRF-12). The library expects `ROW_VALUE` on PostgreSQL 17 and later and `RANGE_BOUND` on MySQL; the spike
  confirms or overturns this.
- **`ProviderSupport#rowValues(EntityManagerFactory emf)`** (`@Incubating`, `@EngineFacing`, R-VND-34) returns an
  `Optional<RowValueRenderer>`. The renderer takes a direction and a list of
  `record RowValueTerm<T>(Expression<T> column, ParameterExpression<T> value)`, so it can only compare a column with a
  bound parameter of its own type: a literal, a type mismatch or a length mismatch doesn't compile (P-2, R-FLT-08).
  Its signature uses only `jakarta.persistence` types (INV-7). The Hibernate module implements it with Hibernate's
  tuple comparison on both lines, and probes the factory once, as `treats(emf)` does: it returns empty where the
  dialect would expand the comparison itself, because the expansion would repeat every bind and break the bind bound.
- **The reference switch** (R-QA-14) is a package-private `Optional<KeysetForm>` override in `EngineSwitches`, where
  `KeysetForm` (`EXPANSION`, `BOUNDED`, `ROW_VALUE`) is package-private in `jpa`. Empty, the profile decides. Set, it
  forces that form for every keyset statement the executor builds: keyset pages, keyset export, the write key loops,
  and their preflights. `ROW_VALUE` forced without a renderer renders `BOUNDED`, which is how the suite covers the
  fallback. Unlike RFC 0029's switches, the preflight is the forced form's, not one shared by both paths, because the
  forms bind different parameters.

The form is not part of the cursor's fingerprint (R-PAG-19), so a cursor stays valid when a profile changes its
answers or an application upgrades.

### Part C — What every form keeps (R-PAG-30)

- **Binds and their types.** Every cursor value binds as a parameter (R-FLT-08). Outside a run, the column types the
  bind, as `Keyset.comparison` does today, under inline value handling too (R-FLT-21, D-177). Inside a run, each
  value binds through a `ParameterExpression` typed by its column's mapping, the `ValueOperands.valueOperand` path of
  D-177, under both value-handling modes. A key the provider's operand binder can't type that way ends the run and
  renders as in `E`; under default settings it is never `MQ1502`.
- **The bind bound.** D-82's up-front bound of `k(k+1)/2` binds for `k` keys becomes `k(k+1)/2 + 1`: `B` adds one,
  and a run with nested NULL branches never binds more than the branches of `E` it replaces. The `MQ1307` check
  (R-PAG-07) counts the form the statement renders, one parameter per occurrence (D-82). `ROW_VALUE` binds fewer than
  `E` where a run's keys have no NULL branch, and about as many where they all do.
- **Refusals.** `MQ2202`, `MQ2205`, `MQ2206`, `MQ2208`, `MQ2209`, `MQ2210` and `MQ2213` fire on the same inputs and
  at the same point in every form. They are checked on rows and cursors, not on the predicate.
- **Order.** The `ORDER BY` is unchanged; only the `WHERE` term after a cursor differs.

### Part D — The catalogue and faults

The keyset catalogue in the differential suite (R-QA-12) runs over the generated fixture's shapes (RFC 0029 Part A:
NULLs in the third key column, tie runs across page edges, case-only differences under MySQL's collation). Each case
runs under each form against `EXPANSION`, on every target, H2, PostgreSQL 17 and MySQL 8.4 included:

- a `first`/`after` walk to the end and the `before` walk back, at sizes 1, 7 and 50;
- a keyset export, with and without a fetch plan;
- a write's key loop over a single and a composite primary key (`update` and `delete` by filter in chunks, compared
  by the rows they touch);
- orders:
  - one key; mixed directions (`a ASC, b DESC, id DESC`);
  - a nullable key under explicit `nullsFirst()` and `nullsLast()`, a run mixing the two, and the nullable key as
    the leading key with a NULL cursor value under FIRST and under LAST (both special cases of `B`);
  - a NULL cursor value in the middle of a run, which splits it;
  - a nullable key under `honour-null-precedence`, and one under a provider default null ordering (D-36), walked
    with `after` and `before` (R-PAG-22);
  - a `DEFAULT` key under `fail` over data with no NULLs (pages, D-35) and over data with one (throws `MQ2202` on
    the same page under every form);
  - a treated key (renders `EXPANSION`); an entity-join key;
  - typed keys: `UUID` native and stored as text, an enum as `STRING` and as `ORDINAL`, an `@Convert` key, `Instant`
    and `OffsetDateTime`, a `byte[]` key, a `String` primary key and an `@EmbeddedId`;
- a keyset statement at its vendor's bind limit in each form (`MQ1307`).

It compares rows, values, `hasNext`/`hasPrevious`, cursors, failures and rows read per page under RFC 0029's Part B
contract. Each case asserts its declared path: the rendered statement holds the bound, or a row value, as its form
says.

**Planted faults**, each from test code (R-QA-15):

1. `B` with `>` instead of `>=` (drops the leading key's ties at the page edge);
2. `B` without its NULL branch on a refuse-NULL leading key (silently drops the `MQ2202` tripwire);
3. `B` built from the un-reversed keys under `before`;
4. a run spanning a direction change;
5. a run that includes a key whose cursor value is NULL;
6. a nested NULL branch dropped, or carrying the prefix `P(s)` instead of `P(j)`;
7. a run's binds typed by class instead of by the column.

### Part E — The benchmark

A keyset route in the TCK's `benchmarks` profile, with its own dataset in its own persistence unit: 1,000,000 rows.
`created` is a timestamp with on average 4 rows per value; `status` has 5 values; `due` is 10% NULL. Indexes match
each order's directions: `(created DESC, id DESC)`, `(status ASC, created DESC, id DESC)` and `(due, id)`. The
`created` column exists twice, `NOT NULL` and nullable with no NULLs, so the default `fail` order is measured both
ways. Orders:

1. `created DESC nullsFirst(), id DESC` (one run, no NULL branch);
2. `created DESC, id DESC` under the default `fail`, on the `NOT NULL` column and on the nullable one;
3. `status ASC, created DESC, id DESC` (mixed directions, heavy ties on the leading key);
4. `due nullsLast(), id` (a nullable key under explicit precedence).

Each order measures an `after` page of 50 at 1%, 50% and 99% depth, a `before` page at 50%, and a full keyset export.
`benchmarks.yml` gains a `vendor` input (`postgresql`, `mysql`, `h2`) and a database version, so the route runs on
PostgreSQL 14 and 17, MySQL 8.0.31 and 8.4, and H2, on Hibernate 7.4, each form against `EXPANSION` back to back in
one job (RFC 0029 Part D).

**Thresholds, set before the run:**

- **The hard claim:** `BOUNDED` at least 2× faster than `EXPANSION` on the 50% `after` page of order 2 on the
  `NOT NULL` column, on PostgreSQL 17. If it fails, the RFC is not adopted.
- `BOUNDED` against `EXPANSION`, for each other vendor and version whose profile is to answer `RANGE_BOUND`: at least
  2× on the 50% `after` page of order 1.
- `ROW_VALUE` against `BOUNDED`, for each vendor and version whose profile is to answer `ROW_VALUE`: at least 1.2×
  on the 50% `after` page of order 3.
- **No regression:** on every route of an adopted form, the upper one-sided 99.9% Welch bound of form/reference time
  is at most 1.05. Without a margin, routes where both forms do the same work (1% depth, H2) would fail at random.
- **Allocation:** at most +2% over the reference on every route; less allocation passes. This departs from RFC
  0029's ±2% on purpose (a form that builds fewer predicates allocates less) and D-274 records it.

A vendor or version that misses a threshold keeps the answer below it in R-PRF-12. That is an outcome of the spike,
not a failure of the RFC, as long as the hard claim holds.

### New rules (numbers placeholders)

- **R-PAG-28** After a cursor, a keyset statement renders the form its profile's answers choose (R-VND-33): the
  OR-expansion of R-PAG-06; the bounded form, which ANDs a range on the leading key (with that key's NULL branch)
  onto the expansion; or the row-value form, which also compares each run of two or more same-direction,
  non-NULL-cursor, column-typed keys as one row value, with the run's NULL branches nested under its prefix. Each
  form keeps exactly the rows the expansion keeps; no form is ever negated. A statement with a treated node renders
  the expansion.
- **R-PAG-29** The row-value form renders only through `ProviderSupport#rowValues(emf)`, whose terms pair a column
  with a parameter typed by that column's mapping; it falls back to the bounded form without a renderer. The engine
  never renders a row value itself.
- **R-PAG-30** Every form keeps the binds, refusals and order of Part C; nullability is never read from the mapping,
  and the form is not part of a cursor's fingerprint.
- **R-PAG-06 change:** "Row-value comparison … is a possible later optimisation, not the default (P-4)" becomes "The
  OR-expansion is the reference form and the default for a profile that answers no keyset feature (R-PAG-28)."
- **R-PAG-07 and D-82 change:** the keyset bind bound is `k(k+1)/2 + 1`.
- **R-VND-08 change:** a profile also answers the keyset features of R-VND-33; the engine still renders every form
  itself, through the provider for a row value, and the NULL branches stay those of `vendor/41` §5.
- **R-VND-33** `VendorProfile#keyset(KeysetFeature, Optional<String> databaseVersion)` answers `RANGE_BOUND` and
  `ROW_VALUE`, `false` by default.
- **R-VND-34** `ProviderSupport#rowValues(emf)` returns an optional `RowValueRenderer`, empty where the provider
  would expand the comparison itself; `model-query-hibernate` implements it.
- **R-PRF-12** The H2, PostgreSQL and MySQL profiles' keyset answers, by database version where the spike found the
  plans differ; changing one needs the same benchmark run (R-QA-17).

### New acceptance criteria (numbers placeholders)

- **AC-PAG-34:** in the differential suite, every keyset catalogue case returns the same rows, flags, cursors and
  failures under each form as under `EXPANSION`, on every R-QA-08 target, and at least 60% of each form's cases take
  that form (R-PAG-28, R-QA-12).
- **AC-PAG-35:** a `DEFAULT`-precedence key under `fail` over data with one NULL throws `MQ2202` on the same page
  under every form (R-PAG-30).
- **AC-PAG-36:** for every form and every pattern of NULL cursor values, the bind bound the `MQ1307` check uses is at
  least the binds the statement renders, and that count equals the parameters of the statement the provider prepares
  (R-PAG-07, R-PAG-30, D-82).
- **AC-PAG-37:** a statement with a treated node renders the expansion under every profile and every override but
  `EXPANSION` itself (R-PAG-28).
- **AC-VND-25:** a profile answering both features with no `RowValueRenderer` renders the bounded form; one answering
  neither, the expansion; a third-party profile that doesn't override `keyset(...)` renders the SQL it renders today;
  a Hibernate dialect that would expand a tuple comparison gets no renderer (R-VND-33, R-VND-34).
- **AC-PRF-11:** each built-in profile's keyset SQL snapshot holds the form R-PRF-12 gives it (R-PRF-12).

### Proposed decision

**D-274 — Keyset predicates have three forms, chosen from the profile's planner facts (RFC 0030).** After a cursor, a
keyset statement renders the OR-expansion (the reference form), the bounded form (a range on the leading key ANDed
onto the expansion; portable) or the row-value form (runs of same-direction, column-typed keys as one row value with
their NULL branches nested under the run's prefix; through the provider), as `VendorProfile#keyset(KeysetFeature,
Optional<String>)` answers, the expansion by default. Every form keeps exactly the rows the expansion keeps and is
never negated, keeps its NULL branches, binds and refusals, and never reads nullability from the mapping; the bind
bound becomes `k(k+1)/2 + 1`. A statement with a treated node renders the expansion. Admitted under D-270: reference
switch `KEYSET_FORM` (an `Optional<KeysetForm>` override), the keyset catalogue with seven planted faults, and the
keyset benchmark route with a 1.05 no-regression margin and a +2% allocation ceiling. Each built-in profile's answers
are the ones its vendor's benchmark run passed.

## Acceptance spike

Build Parts A to E on a local branch.

**Matrix:** Hibernate 6.6 and 7.4 × H2 2.2 and 2.5, PostgreSQL 14 and 17, MySQL 8.0.31 and 8.4.

**Pass:**

- **Equivalence (hard gate):** the keyset catalogue passes for each form against `EXPANSION` over 50 seeds at `S`
  and 3 at `M`, on the whole matrix; every mismatch reproduces on three reruns of its seed. An engine bug found in the
  expansion itself is fixed on its own branch first, as in RFC 0029's spike.
- **Sensitivity:** each planted fault is caught within the three PR seeds; PIT on the new form code in `Keyset`
  reports no surviving mutant that the differential suite should have killed.
- **Rendering and binds:** on both lines and each dialect, Hibernate's tuple comparison compiles from Criteria and
  renders natively (else the probe returns empty and that vendor can't answer `ROW_VALUE`); each tuple element's
  parameter is typed by its column for every typed key of Part D, MySQL especially; explicit parameters stay bound
  under inline value handling (D-177); and AC-PAG-36's counts hold.
- **Plans:** on PostgreSQL 14 and 17 and MySQL 8.0.31 and 8.4, `EXPLAIN` of the 50% `after` page shows the leading
  key as an index range condition under `BOUNDED` and `ROW_VALUE` and not under `EXPANSION`, for orders 1 and 3, and
  for order 2 on the `NOT NULL` and on the nullable column. Where the `OR k IS NULL` term blocks the range, the result
  is recorded and that version's answers are set with it.
- **Benchmarks:** Part E's thresholds, run in `benchmarks.yml` on Hibernate 7.4.
- **Cost:** the keyset catalogue keeps the PR differential step within its 7-minute budget (R-QA-16) on both lines.

The spike reports, per form, vendor and version, the cases run, the share on the form's path, the mismatches, the
plans, the benchmark ratios with their bounds, and the profile answers it proposes for R-PRF-12.

## Compatibility

No public signature changes. `KeysetFeature`, `RowValueRenderer`, `RowValueTerm`, `VendorProfile#keyset(...)` and
`ProviderSupport#rowValues(emf)` are new and `@Incubating`; the two interface methods have defaults, so third-party
profiles and providers compile and behave as before. `KeysetFeature` is a parameter, never a return value, so a new
constant later breaks no profile's code. Cursors issued before the change stay valid (the fingerprint is unchanged).
The rendered `WHERE` of a keyset statement after a cursor changes on each built-in profile that adopts a form: the
keyset SQL snapshots change, and an application that asserts on that SQL sees the new form. Its rows do not change.
A keyset statement at its vendor's bind limit may gain one bind under `BOUNDED`; the up-front check counts it, so the
failure stays `MQ1307` before any statement.

## Alternatives

- **Do nothing.** Deep keyset pages stay linear in their depth on PostgreSQL and on MySQL shapes its range optimiser
  misses. That cost is why an application chooses keyset paging over offset paging.
- **Range plus exclusion, as Blaze renders it** (`k1 >= v1 AND NOT (k1 = v1 AND …)`). It puts a keyset term under
  `NOT`, where a row that is UNKNOWN in `E` becomes UNKNOWN or TRUE in a way that needs its own NULL handling to stay
  equal; the guarantee above rests on no form being negated. `B AND E` gets the same index range with no negation,
  at the cost of repeating the expansion's binds.
- **Row values only, no bounded form.** It needs a provider that renders them and a database that plans them well.
  `BOUNDED` gives most of the gain on every provider, EclipseLink included.
- **A `KeysetForm` return value on `VendorProfile`.** It packs two planner facts and an engine fallback order into
  one constant, can't express version dependence or a future form without more constants, and a new constant breaks
  a delegating profile's exhaustive `switch`. A profile states facts about its database, as its other capability
  methods do; the engine picks the form.
- **Choosing by column nullability.** Dropping the NULL branch of a column the mapping calls non-nullable would
  remove a term. But a mapping that disagrees with the data would then skip rows silently, which INV-5 and
  R-PAG-05 forbid. The databases already drop the term where the schema enforces it.
- **A user-level option** (`ModelQueryConfig.keysetForm`). The choice depends on the database's planner, which is
  what a profile describes (INV-6). An application that needs other answers for its vendor can supply a profile.
- **Rendering row values in the engine** (`cb.function` or a string template). JPA Criteria has no row-value
  constructor, and a function hack would bypass the column typing of the binds and the select audit's view of the
  tree.

## Unresolved questions

None. The spike settles each built-in profile's answers (R-PRF-12), recorded in D-274 on acceptance.
