# RFC 0034 — Parameter diagnostics, typed sources hardened across providers, and set operations documented

- **Status:** accepted (2026-12-16, D-296..D-305). Scope set by D-289:
  RFCs 0034 to 0038 go to 0.20.0, each through its own RFC and milestone before the freeze.
- **Affects:**
  - **`api/10`:** R-COL-40 (a param's attribute type checked against the operand it is tied to, at the factory call;
    `MQ1512` names the read site and the binder); R-COL-14 (the converted-column note: a typed param can't meet a
    library-converted column); AC-COL-61 extended; new AC-COL-74.
  - **`reference/90`:** `MQ1512` narrowed to "read but not bound"; new `MQ1513` (two params with one name), new
    `MQ1514` (a param's attribute type differs from the operand it is tied to) and
    `MQ4019` (unsupported checked tree read).
  - **`api/17`:** R-SRC-02/16 (inherited computed keys), R-SRC-15 (checked trees), AC-SRC-77 to AC-SRC-81,
    AC-SRC-07 extended. M44.2 amends R-SRC-11 and AC-SRC-70 for checked trees.
  - **`engine/20`:** the client-side group count streams through the stream path's check site instead of listing
    (R-EXE-03). R-EXE-15 admits the plain-chain inline window (D-299).
  - **`vendor/40`, `vendor/41`:** Tier-1 PR and nightly versions and the H2 checked-tree gate (D-303).
  - **`delivery/60`:** R-QA-08 and R-QA-09 (an H2 2.2.224 nightly leg, which the release run inherits); R-QA-12 and
    R-QA-16 (a differential catalogue with a non-switch oracle).
  - **`delivery/61`:** breaking notes for `MQ1514` and the H2 checked-tree refusal.
  - **`reference/92`:** D-296..D-305.
  - **`model-query-core`:** `MQ1513`, `MQ1514`, `MQ4019`. A.3 checks the param’s attribute
    type; `ParamReads` carries the binder label.
  - **`model-query-jpa`:** the streamed count (B.2), `SourceFeature.CHECKED_TREE_READ` and its preflight (B.3).
  - **`model-query-tck`:** the composition tests, the H2 2.2.224 leg, the source differential catalogue, the
    set-operation tests.
  - **`.github/workflows/nightly.yml`:** the H2 2.2.224 leg.
  - **Docs:** `source-models.md` (set-operation section), `diagnostics.md`, `vendors.md`, `comparison.md`.
  - No `INV-*` changes. A.3 applies INV-3 ("type checked, not trusted") to params. No public signature changes; no SQL
    snapshot changes for any definition that runs today.
- **Discussion:** `docs/plan/candidates.md` #12, #13 and #14 (the Blaze-Persistence source review, 2026-12-06).

## Summary

Three small parts, all correctness and evidence, none an optimisation.

**Part A — parameter diagnostics (#14).** A param met against an operand of another type is refused where the
definition is written (`MQ1514`), and the one code that covers six causes is split so each message says what to do.
A.3 rejects 148 previously executable mismatches, including two that returned wrong results (D-305).

**Part B — typed sources hardened across providers (#12).** Four source compositions that no test executes get
database tests on both Hibernate lines and every Tier-1 vendor, H2 2.2.224 becomes a real TCK leg, and a seeded
differential catalogue covers chained, recursive and joined sources. A composition the tests find broken is routed by
its shape on every provider, never per line or vendor, and never by dropping a check.

**Part C — set operations documented and tested (#13).** The typed design stays: same-shape branches, left-to-right
nesting, uniqueness proved by R-SRC-05/06. The gaps are documentation (no `INTERSECT`, `EXCEPT` or nested example, no
uniqueness table) and database tests (NULL deduplication, counts, the keyed paths that succeed).

## Motivation

**Part A.** Parameters are already strict: an unbound read, two params with one name, a null or non-instance value,
a param in a write's assignment and a param in a child load are all refused before a statement (`MQ1502`, `MQ1512`,
`MQ1613`, `MQ1708`, `MQ1711`). Two gaps remain.

1. **A param's type against the operand it is tied to.** `compare(ScalarField<M, C>, Op, ScalarField<M, C>)` relies on
   generics alone. A raw or unchecked use (a `QueryParam<Integer>` met against a `Long` column, reached through a
   helper typed `ScalarField<?, ?>`) gets no `MQ` code: what happens depends on the provider line and the vendor (the
   spike measures it), and at best the message is Hibernate's. `MQ1001` doesn't cover it: it fires only when a
   converter is involved on either side, and compares unboxed, so two unconverted operands of different types (a
   param or a column) pass today.
2. **`MQ1512` covers six causes in one sentence** ("read but not bound, or two params share a name"), raised from five
   sites: a query, a write, a fetch plan's child load, key groups, an engine-built statement. A caller can't tell
   "bind it on the child model's key groups" from "rename one of two params".

Blaze-Persistence's `ParameterManager` rewrites SQL to handle these at run time; this RFC refuses them where the
definition is written, which is the library's posture (P-3).

**Part B.** The candidate row names D-192 (Hibernate's `createCountQuery()` drops a joined source's CTE) as the kind of
provider gap to close. A survey of the TCK found compositions with no database test, each next to a known failure:

1. A grouped outer query over a **chained source with no checks**, counted through `createCountQuery()`: the same
   CTE-inside-a-derived-table path that breaks D-192, untested.
2. A **joined source that is itself a chain** (a source over a plain, grouped or set-operation source): the joined
   tests use plain grouped sources, trees and walks only.
3. **Fetch-plan children, join plans and enrichers over a chained source**, with parent paging.
4. **Keyset and primary-key-first over a source on a set-operation shape or a grouped source** (only the direct feed
   and the tree chain run).

And CI runs H2 2.5.252 only, while the support table lists H2 2.2+. H2 2.2 is faked by a version string in three tests
(`MQ4018`, D-269). On H2 2.2.224 AC-SRC-19 expects `MQ2703` at READ COMMITTED after a concurrent move duplicates
a node. The export also raised it at REPEATABLE READ, violating R-SRC-15. In the opposite direction, detaching a
subtree silently lost rows 2, 4 and 5 inside a single statement at both isolation levels (spike step 4).

**Part C.** The set-operation section of `source-models.md` has one `UNION` example. It doesn't show `INTERSECT`,
`EXCEPT` or nesting, doesn't say which operator over which branches is unique (the reason a keyset export over a
discriminated feed works and one over a `UNION ALL` doesn't), and doesn't say why precedence and per-branch
`ORDER BY`/`LIMIT` are out of scope. The TCK runs every operator on every vendor, but never asserts NULL
deduplication, never counts a set-operation source directly, and tests the keyed paths (`byKeys`, a fetch plan, a
join target) only by their refusals.

## Design

### Part A — Parameter diagnostics (R-COL-40)

**A.1 `MQ1512` split.** `MQ1512` keeps "a `QueryParam` is read and not bound", from all its sites, and no other meaning;
the code is never reused. Two params with one name read in one scope become `MQ1513`, raised where `MQ1512` raises it
today (`ParamReads.checkBound`, at `build()`). A narrowing under INV-10 and R-REL-15, as D-150 narrowed `MQ1311` and
D-196 narrowed `MQ3046`.

**A.2 Messages name the read site and the binder.** An `MQ1512` names the param (`name: Type`, never a value,
R-COL-40), where it is read and which builder binds it there:

| Read site | Named as | Binder named |
|---|---|---|
| the root statement | the query's model | `ModelQuery.Builder#bind` |
| a source body | the source's model | `SourceQuery.Builder#bind` |
| a set-operation branch | the branch's model and its shape (each branch checks its params at its own build, before it is combined) | `SourceQuery.Builder#bind` on that branch |
| a fetch plan's child load | the child model | `ChildQuery#keyGroups` (the child query's own binding) |
| a query with key groups | the query's model | `bind`, or the groups |
| a write's `where` or conflict update's `where` | the write | none: "pass the value to the write" (as today) |

The labels come from state each site already has: the key-groups row from `keyGroups != null` in `ModelQuery`, the
branch row from the source's `shape`, the root and source rows from the builder. The child-load label stays in
`ChildLoad`, which rewraps the `MQ1512` it receives; the message prefix it parses is kept as is. An `MQ1513` names
both params and both read sites. `ParamReads.checkBound` checks duplicate names in one pass before any unbound read,
so the code raised doesn't depend on read order. The engine-built-statement fallback (`JoinContext#bound`) keeps
`MQ1512` and its
current user-facing wording: M44.1 lists every path that reaches it, and only if each is refused earlier does the
message call it a library bug.

**A.3 `MQ1514`: a param's attribute type against its tied operand, at the call.** A *param* here is a bare
`Expr.param` operand. The check runs in the factory, where both operands are in hand: a definition with a mismatch
fails at its `static final` initialisation, once per definition. It reads only the immutable `QueryParam.type()`,
never a binding, so INV-9 and D-201 are untouched. The sites are defined by signature, not by a list: **every factory
whose signature ties two operands to one type variable**, a param on either side. Today that is:

- `compare`; `in` and `notIn(column, ScalarField...)`, by field and by name; `in` and `notIn(ScalarField<M, C>,
  SubSelect<?, C>)` with a param on the left, checked against the sub-select's selected attribute type;
  `distinctFromColumn` and `notDistinctFromColumn`; `coalesce`;
- arithmetic: `plus`, `minus`, `times` and `dividedBy(ScalarField<M, C>, ScalarField<M, C>)`. The typed three-argument
  overloads stay the escape hatch for mixed numeric types, and their wildcard positions stay unchecked;
- a CASE: each field branch against the CASE's declared `Class<R>`;
- a custom operator's field form, `op(FilterOperator<C, V>, ScalarField<M, C>, ScalarField<M, V>)`: the right side
  against the operator's `valueType()`, or, for an operator built by `FilterOperator.of(name, renderer)` whose
  `valueType()` is null, against the left side's attribute type, as `compare` does.

A `Correlated` correlation is plain `Filters` calls, so it is covered by the rows above.

The compared type is the **attribute type** (`ConditionGroup#attributeType`, R-COL-14), boxed: for a column with a
`ColumnConverter<C, F>` it is `F`, the type the provider binds. Unlike `MQ1001`, `MQ1514` has **no converter
precondition**: the motivating case (`QueryParam<Integer>` against an unconverted `Long` column) involves none. Both
boxed attribute types must be equal. On a converted operand `MQ1001` keeps priority. At a tied mismatch `MQ1514`
precedes `MQ1503`, `MQ1507` and `MQ1313`.

**Breaking change (D-305).** Use a `!` commit under R-REL-08. The breaking section of the release notes lists the
[146 JDBC matches by operation](0034-spike-results.md#breaking-section-for-r-rel-08) and both wrong results.
On Hibernate 7.4 with MySQL 8.0.31 and 8.4.13, integer division by an unchecked `String` param returned 0 for 0.5.

Not checked, because nothing gives them an operand type: `function` arguments, a `ScalarField<M, ?>`, select items,
order keys and group keys. Not reachable: `between` and `like` take values, not fields, so a param can only be their
column side; a write's assignment reading a param is already `MQ1613`.

R-COL-14 consequence, recorded and not fixed here: a typed `QueryParam<C>` against a converted column is refused by
`MQ1001` today. With a user converter to a bindable `F`, an unchecked `QueryParam<F>` is the one working form, and A.3
keeps it working (it compares `F` with `F`). With the library's shipped converters no param form works: their
attribute type is `Timestamp`, a `Date` subtype, and `Expr.param` refuses a `QueryParam<Timestamp>` with `MQ1502`.

**A.4 What stays allowed.** A second `bind` of the same param replaces the first, and a bound param that nothing
reads is allowed (AC-COL-61, D-201: run-once checks key on a definition bindings don't change, and a shared binder may
bind more than one query reads). An opt-in strict mode is not proposed (Alternatives).

### Part B — Sources hardened across providers (R-SRC-12, R-SRC-15, R-SRC-16, R-SRC-21)

**B.1 Composition tests.** Each runs on Hibernate 6.6 and 7.4 and on every Tier-1 vendor, compared against
hand-written SQL, through every statement R-SRC-12 lists that the shape admits: content, count, both
primary-key-first steps, each export page, every `byKeys` chunk and the fetch plan's parent reads; plus the
inline-count window (D-177, its own SQL shape), keyset next and backward pages, and the stream.

- **AC-SRC-77** a grouped outer query over a chained source with and without checks, counted, the count equal to the
  groups listed.
- **AC-SRC-78** a joined source that is a chain (over a plain, a grouped and a discriminated set-operation source),
  `LEFT` and `INNER`, read, filtered, paged and counted.
- **AC-SRC-79** a fetch plan with a keyed child, a join plan and an enricher over a chained source and over a query
  joining one, with offset and keyset parent pages.
- **AC-SRC-80** keyset and primary-key-first over a source on a discriminated set-operation shape and over a grouped
  source, forward and backward. Require full traversal against offset rows for non-null identities only.
  Group a mapped column from an inner computed projection (D-302, R-SRC-02/16). Check nullability at runtime.
  Direct `@Computed @PrimaryKey` stays a negative processor test (R-PROC-21/35).
  With a NULL group, implicit default-fail keyset raises `MQ2202` before identity extraction (D-298).
  Explicit `NULLS FIRST` or `NULLS LAST` orders nullable sort values. A NULL identity still raises `MQ2201` in keyset
  reads and exports, even with the null-keys option. Nullable cursor identity needs its own RFC (D-300).
  Primary-key-first raises `MQ2201` only if the key step reads NULL. With `whenOffsetAbove(0)` and `NULLS FIRST`,
  offset zero reads ordinary content because the test is strictly `offset > threshold` (D-301).

**B.2 What a failing composition gets.** Routed by its **shape, on every provider**: D-192 rejected per-line routes,
and a vendor test belongs only in a profile (INV-6). In order of preference:

1. **A local rendering fix** where the rendering is wrong for every provider.
2. **The client-side group count** (D-192's route) for a count Hibernate can't render. The client-side condition
   (`DefaultModelQueryExecutor`'s grouped-count routing) and the missing-provider warning guard are both derived from
   one route value, so they can't drift apart and a provider with `model-query-hibernate` never logs "add
   model-query-hibernate". The client-side count today lists every group row (`rows(...).size()`), so memory grows
   with the group count, and each new route widens that. M44.3 replaces it with a count over `resultStream(...,
   validation)`, the stream path's check site: the per-row key-join check that guards `count()`, the first-row
   recursion check and the drop of the check-carrier row all apply, so D-192's total and INV-5/R-SRC-08 hold. A bare
   `getResultStream().count()` would skip them and is not allowed. The count does **not** call the stream path's
   precondition (`checkStreamingPreconditions`, which raises `MQ2101` on PostgreSQL outside a transaction, R-EXE-08)
   and logs no "stream sets no fetch size" WARN: it is an internal read, not a user stream. Memory is bounded only
   where the profile streams (PostgreSQL inside a transaction, MySQL row by row, H2) with `ProviderSupport` present;
   elsewhere the driver may buffer, as the list does today, so no case gets worse. On MySQL the row-by-row fetch size
   holds the connection until the stream closes; that is safe because the count runs alone and closes its stream
   before returning.
3. **A build-time refusal** where neither works. A shape that fails on every provider is a fact of the definition, so
   it is refused at `build()` with a new `MQ19xx` code allocated in the route's `D-n`, as `MQ1901` refuses a non-unique
   keyset, not at execution. Not `MQ1910`, which means a join shape the library refuses (INV-10).

**AC-SRC-77 (D-299)** takes route 2 for the separate count of a grouped outer query over a chained source,
with or without checks, on every provider. Hibernate 6.6 loses `cte0`. M44 amends R-EXE-15 to retain the proven
plain-chain inline count window. Preserve empty totals and the D-269 gate. No new definition refusal is needed.

**B.3 H2 2.2.224 as a real leg.** One H2 jar fits a classpath, so 2.2.224 is its own leg in `nightly.yml` (an
`-Dh2.version=2.2.224` run of the TCK on H2 only, without the Testcontainers vendors); the release run reuses
`nightly.yml` and gets it too. Every PR keeps 2.5.252 (R-QA-08). This matches the other Tier-1 rows, where only
PostgreSQL 17 and MySQL 8.4 run per PR: the three CI cells of `vendor/41` §1 are rewritten the same way ("17 every PR;
14 to 17 nightly", "8.4 every PR; 8.0.31 and 8.4 nightly", "2.5.252 every PR; 2.2.224 nightly").

On 2.2.224 the positive recursive-through-source tests raise `MQ4018` (D-269), so their expectations key on the
reported version. Keep the faked-version unit tests and the 2.2 support floor.

**Checked trees (D-303, R-SRC-15, AC-SRC-19).** On 2.2.224 the duplicate move raised `MQ2703`. Detaching a subtree
silently lost rows 2, 4 and 5 inside one list or count statement at both READ COMMITTED and REPEATABLE READ.
Between statements READ COMMITTED permits recomputation. REPEATABLE READ also lost rows between statements.
Refuse checked `tree(...)` reads, including joined trees, before SQL with `MQ4019` on H2 before 2.3. Under D-269,
`VendorProfile#sources(SourceFeature, Optional<String>)` answers false for `SourceFeature.CHECKED_TREE_READ`
on unknown H2 versions. Custom profiles inherit their `RECURSIVE` answer. Document both moves and the upgrade to
2.3.232 in `vendors.md`. M44.2 amends R-SRC-11 and AC-SRC-70. On H2 before 2.3, direct joined
`recursive(...)` walks remain allowed while direct joined `tree(...)` reads raise `MQ4019`. Keep `MQ4018` for
recursive derived reads.

**Oracle and harness (D-304).** Only library failures warrant profile refusals. The AC-SRC-28 handwritten SQL
failed on 2.2 while the library returned correct rows. Alias `branch` and `label` explicitly in the reference
projections and omit the CTE column list there. At discovery on the H2-only leg exclude the two
`DifferentialDatabasesTest.ac_qa_08_create_failure_*` methods and `KeyJoinProofTest.ac_src_75_partial_expression_*`.
Keep all three on their container targets.

**B.4 Source differential catalogue.** A seeded catalogue in `tck/differential` builds random chains (one to three
levels over plain, grouped, set-operation and recursive inners), joined sources and walks. A source chain has no
reference switch (R-QA-12 admits switched optimisations only), so its oracle is stated, and holds within one run:
`count` equals `list().size()`; the union of offset pages under a total order, and of keyset and export pages where
the source is unique, equals the list with no duplicate; over a non-unique source, keyset and export assert their
refusals (`MQ1901`, `MQ2212`, R-SRC-09); the client-side count equals the database count where both run.
Agreement across Hibernate lines and vendors, each its own build, comes from B.1's hand-written-SQL comparisons, not
from the catalogue. R-QA-12
and R-QA-16 are amended to admit a catalogue with a stated oracle. It joins the PR differential step only if its
seeds fit R-QA-16's seed budget, measured in the slice; otherwise nightly.

### Part C — Set operations documented and tested (R-SRC-05, R-SRC-06, R-SRC-09, R-SRC-21)

**C.1 No design change.** Branches stay same-shape `SourceQuery<S>`; nesting stays left to right in call order
(`a.union(b).except(c)` is `(a ∪ b) − c`). No operator precedence: nesting the argument expresses every grouping, so
precedence adds no reach. No per-branch `ORDER BY`/`LIMIT`, for the same reason: top-N per branch is already written
as a windowed source with a filter over it (R-SRC-04, AC-SRC-06), and the window form requires a total order. A bare
branch limit would need that requirement restated for a new position; without it, every statement recomputes the
source (R-SRC-15), and page 1 and page 2 could see different rows, the nondeterminism the paging rules (R-PAG-*)
refuse.

**C.2 Tests**, on every Tier-1 vendor and both lines:

- **AC-SRC-07** (extended) `UNION` collapses NULL-equal rows and `UNION ALL` keeps them, aimed at R-SRC-06's
  one-branch-model rule, whose uniqueness proof rests on `UNION`'s NULL-equal deduplication; `INTERSECT` and `EXCEPT`
  match rows with a NULL column; a direct `count` over each operator equals its `list().size()`, a non-unique
  `UNION ALL` included; three-operand nesting (`(a ∪ALL b) ∩ c`, `a.except(b).union(c)`) against hand-written SQL;
  `MQ4015` from a custom profile that answers `false` for `INTERSECT` or `EXCEPT`, without a database.
- **AC-SRC-81** the keyed paths succeed over a unique `INTERSECT`, an `EXCEPT` with a unique left side and a
  discriminated `UNION`, a one-branch-model `UNION` (R-SRC-06) and one nested unique case (uniqueness is computed per
  node; R-SRC-05, R-SRC-09): keyset, `byKeys`, `one(q, key)`, a fetch plan with a child, and `joinSource` (R-SRC-21).

**C.3 Docs.** `source-models.md`'s set-operation section gains: a table of operator × branches → unique or not, with
what that allows (keyset, export, `byKeys`, fetch plan) and refuses; the `UNION` whole-row caveat (deduplicated rows
don't make an application key unique); `INTERSECT`, `EXCEPT` and nested examples; a discriminated-feed keyset export
(AC-SRC-08); the one-branch-model recipe; why there is no precedence or per-branch limit, with the windowed top-N
form; `MQ4016` and the MySQL 8.0.31 floor in place. Every runnable snippet has JPA and Spring tabs. `comparison.md`
gains one line: Blaze-Persistence offers set-operation builders with precedence and per-operand limits; model-query
offers typed same-shape branches whose uniqueness it proves, which is what lets a set-operation feed be paged by key.

## New ids

- **AC-COL-61** (extended) two params with one name are `MQ1513`, not `MQ1512`; each `MQ1512` site's message names
  the read site and the binder per the A.2 table.
- **AC-COL-74** an unchecked param tied to an operand of another attribute type is `MQ1514` at the factory call, at
  each A.3 site (arithmetic, the sub-select `in`, a custom operator's right side against `valueType()` or, when null,
  the left side); a column with a user converter to a bindable `F` compares on `F`, so an unchecked `QueryParam<F>`
  still builds; `MQ1001` keeps priority on a converted operand; the untyped positions build unchecked; every
  AC-COL-59..63 case builds unchanged.
- **AC-SRC-77 to AC-SRC-80** as in B.1; **AC-SRC-81** and AC-SRC-07 (extended) as in C.2.
- **Codes:** `MQ1513`, `MQ1514`, `MQ4019` (checked tree read unsupported). `MQ1512` narrows.

## Accepted decision

**D-296 — Parameter diagnostics, source composition hardening and set-operation docs adopted (RFC 0034).**
`MQ1512` narrows to an unbound read, naming the read site and the binder; two params with one name are `MQ1513`; a
param whose boxed attribute type (R-COL-14) differs from the operand its factory ties it to is `MQ1514` at the
factory call, with no converter precondition, at every factory tying two operands to one type variable (arithmetic
included); a custom operator's right side is checked against its `valueType()`, or the left side when that is null;
untyped positions are not checked. A typed param can't meet a converted column, and no param can meet a shipped
`Timestamp` converter (R-COL-14), recorded and not fixed. A second `bind` and an unread
binding stay allowed. The four untested source compositions get database tests on both lines and every Tier-1
vendor. D-298 fixes nullable keyset reachability separately. D-299 streams the validated client-side group count
with the same total and bounded memory where the profile streams. D-300..D-302 settle the source key fixtures.
H2 2.2.224 runs nightly and on release tags with the checked-tree refusal (D-303) and oracle and harness corrections
(D-304). D-305 records the breaking cases. A source differential catalogue with a stated oracle joins the RFC 0029
runner. Set operations keep their design. Part C fills the documentation and database test gaps.

**D-297** places it as M44 in 0.20.0 and moves the freeze to M45.

## Milestone sketch (M44)

Before M44, D-298 ships independently on `main` with its spec amendments to D-30, D-35 and R-PRF-09. In keyset
reads and exports on every provider, retain the NULL seek branch in both directions for each possibly nullable
primary-key component, ordered or appended. Validate every row including look-ahead before identity extraction.
Only proven non-null components qualify for the fast path.

| Slice | Content | Tier |
|---|---|---|
| M44.1 | Part A: `MQ1513`, `MQ1514`, the `MQ1512` messages; AC-COL-61, AC-COL-74 | `sonnet` / `medium` |
| M44.2 | B.3 (D-303, D-304): the H2 2.2.224 nightly leg; R-SRC-11 and AC-SRC-70 amendments, version-keyed expectations, `MQ4019` and oracle fixes; `ac_src_19`; `vendors.md`, `vendor/41` | `sonnet` / `medium` |
| M44.3 | B.1 and B.2 (D-299..D-302): AC-SRC-77 to AC-SRC-80, the streamed client-side count, keyset expectations | `opus` / `high` (a count path) |
| M44.4 | B.4: the source differential catalogue | `sonnet` / `medium` |
| M44.5 | Part C: set-operation tests and docs, the `comparison.md` line | `sonnet` / `medium` |

## Acceptance spike

Completed 2026-12-16. See [Spike results](0034-spike-results.md). The local probes ran on Hibernate 6.6 and 7.4 ×
H2 2.2.224 and 2.5.252, PostgreSQL 14.25 and 17.12, and MySQL 8.0.31 and 8.4.13 (12 targets).

1. **Unchecked param type mismatch.** A `QueryParam<Integer>` against a `Long` column, a `QueryParam<String>` against
   an `Integer` column and a `QueryParam<LocalDate>` against a `LocalDateTime` column, through `compare`, `in`, the
   sub-select `in`, `coalesce`, arithmetic (`plus`, `dividedBy`; noting any that already fail as `MQ1507`) and a custom
   operator's field form, with a `valueType()` and with a null one; and an unchecked `QueryParam<F>` against a column
   with a user converter to a bindable `F`. Record
   each cell today: provider exception, coercion with the right rows, or wrong rows. A cell that runs today is a
   breaking change: it goes in the release notes' breaking section, with a `!` commit (R-REL-08); R-COL-40 is
   `@Incubating` (D-198).
2. **The four compositions of B.1** across statement kinds (D-298..D-302).
3. **The full TCK on H2 2.2.224** including the AC-SRC-28 reference control (D-304).
4. **Both directions of a concurrent tree move** on H2 2.2.224 at READ COMMITTED and REPEATABLE READ (B.3).

No benchmark: nothing here is an optimisation (R-REL-16). The streamed count's memory claim is checked by a test on
PostgreSQL inside a transaction with `ProviderSupport`, counting more groups than a small heap holds as rows, not by a
benchmark. The spike's `src/main` changes, if any, reach
`main` only through M44.

## Compatibility

No public signature changes. A definition reading two params with one name now raises
`MQ1513` where it raised `MQ1512` (a handler matching `MQ1512` for it must match both), and an unchecked param tied
to an operand of another attribute type now raises `MQ1514` at the factory call; an arithmetic mismatch that raises
`MQ1507` today may raise `MQ1514` instead. The streamed count preserves totals.

On H2 before 2.3, a correctly typed checked tree read that previously succeeded now raises `MQ4019` before SQL,
including a direct joined tree. List this break (D-303) alongside the parameter changes (D-305) in the release notes.

## Alternatives

- **Keep `MQ1512` for both causes and only improve its text.** Fewer codes, but a handler can't branch on the cause,
  and a duplicate name needs a different fix (rename) from an unbound read (bind).
- **One code per `MQ1512` site** (query, write, child load, key groups, engine). Five codes for one mistake: the site
  goes in the message instead.
- **A strict mode refusing a second `bind` and an unread binding.** Rejected: D-201 makes one definition serve many
  bindings, and a shared binder binding a superset is the normal use.
- **Extend `MQ1001` to cover params.** Its meaning already covers operands of different attribute types, but a
  separate code lets a handler tell a param mismatch (a binding helper's bug) from a column mismatch (a model bug).
- **Check `MQ1514` at `build()`.** Rejected: the param walker visits operands one by one and pairs them only for a
  bare compare in the `where`, so every node kind would need new pairing; at the factory both operands are in hand.
- **Check at `bind`.** `bind` sees the value, not the operand.
- **Coerce mismatched param values** (Blaze-style rewriting). Rejected: a silent coercion (`Integer` to `Long`, a date
  to a timestamp at midnight) is the class of silent difference the library refuses.
- **Route a failing composition per provider line or vendor.** Rejected by D-192's reasoning and INV-6.
- **Keep the client-side count listing rows.** Same totals, but each new route widens an unbounded memory cost.
- **H2 2.2.224 on every PR.** A second H2 leg on every PR for a version the docs tell users to upgrade from; nightly
  and release catch a regression before it ships, as they do for PostgreSQL 14 and MySQL 8.0.31.
- **Raise the H2 floor to 2.3.** Simpler, but breaking for 2.2 users whose shapes work; version-keyed refusals keep
  them running and refuse only what fails.
- **Set-operation precedence and per-branch `ORDER BY`/`LIMIT`** (Blaze's breadth). Rejected: neither adds reach,
  over nesting and over the windowed top-N form, which already enforces a total order.
- **Refuse a failing composition at execution with `MQ4014`.** Rejected: a shape that fails on every provider is known
  from the definition, so `build()` refuses it, as `MQ1901` does.
- **Count by `getResultStream().count()`.** Simpler, but it skips the key-join and recursion checks the stream path
  applies (INV-5, R-SRC-08).

## Unresolved questions

None.
