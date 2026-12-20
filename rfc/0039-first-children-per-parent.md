# RFC 0039 — The first n children per parent

- **Status:** accepted (2026-12-20, D-341 to D-345), after one architect review and the acceptance spike (first run
  and re-spike, `rfc/0039-spike-results.md`).
- **Affects:**
  - **`api/15`:** R-FCH-04 (`ChildQuery#firstPerParent(n)` beside `maxPerParent` and `unbounded`); R-FCH-05 (a
    capped round's size); R-FCH-11 (a quiet cap next to the loud bound); R-FCH-14 and R-FCH-18 (`through` children and
    key groups take the cap); R-FCH-25 (a correlated child may write `firstPerParent(n)` as its bound); new R-FCH-27
    (the ranked round); new AC-FCH-59 to AC-FCH-62.
  - **`api/16`:** R-INS-06 and AC-INS-07 (`ChildAssert` asserts the cap); R-INS-17 (the portability dry run renders
    a capped round).
  - **`integration/51`:** R-GQL-01 and R-GQL-02 (a `first: Int` argument on a child list field becomes the cap;
    every other child argument stays `MQ1323`); R-GQL-03 (`check` accepts that one argument); new AC-GQL-17, AC-GQL-18.
  - **`vendor/40`:** R-VND-21 (`SourceFeature.WINDOW` and the provider's CTE hooks now also serve a capped round).
  - **`delivery/60`:** a `FIRST_PER_PARENT` case in the differential catalogue (R-QA-12).
  - **`delivery/61`:** the new `@Incubating` method; the GraphQL behaviour change (`first` on a child loads instead of
    `MQ1323`).
  - **`reference/90`:** new `MQ1715`; `MQ2001` also names `firstPerParent`; `MQ2603` also covers a capped round that
    returns more than its cap (a defect check).
  - **`reference/92`:** D-341 to D-345; D-344 amends D-329.
  - **`model-query-core`:** `ChildQuery#firstPerParent(int)` (`@Incubating`) and its `@EngineFacing` read.
  - **`model-query-jpa`:** the ranked round in the child loader, the bind accounting, the per-parent reference path,
    `MQ1715`.
  - **`model-query-hibernate`:** none expected: the round reuses `SourceRenderer#register`, `#from` and `#window`
    (`DENSE_RANK` is already rendered).
  - **`model-query-test`:** `ChildAssert#hasFirstPerParent(int)`.
  - **`model-query-graphql`:** the `first` argument.
  - **`model-query-tck`:** the fixtures, hand-written SQL per vendor and the differential case.
  - **Docs:** the fetch-plan page (bound against cap), the GraphQL page (nested `first`).
  - No `INV-*` changes. Every existing definition renders the same SQL; no snapshot changes.
- **Discussion:** RFC 0038's alternatives (per-parent child paging refused as `MQ1323`, D-329); the user's queue
  entry of 2026-12-18 (top-N children before the benchmark RFC).

## Summary

`ChildQuery#firstPerParent(n)` loads, for each parent, the first `n` children in the child order, and drops the rest
without an error:

```java
FetchPlan<OrderView> plan = OrderView.PLAN
        .child(OrderView.LINES, LineView.PLAN, q -> q.orderBy(LineView.AMOUNT.desc()).firstPerParent(3));
```

Each round stays one statement. The round's own filtered query becomes a ranked CTE, built by the same code path:
`DENSE_RANK() OVER (PARTITION BY <parent key> ORDER BY <child order>, <child key>)`. The statement reads that CTE as
a top-level root, joined to the child by the parent key and every child key column, kept where the rank is at most
`n`. A round returns at most `keys × n` children.
`maxPerParent(n)` keeps its meaning: a loud bound that throws `MQ2603` when a parent has more. GraphQL's nested
`lines(first: 3)` maps to the cap, lifting `MQ1323` for that one argument.

## Motivation

A list screen that shows "the last three lines of each order" has two ways to get them today, both poor:

- **Load everything, trim in Java.** An unbounded child returns every line of every order on the page. An order with
  40,000 lines makes a page of 50 orders return 40,000 rows to show 150.
- **A window source.** Declare a `@SourceModel` over the line entity with a `@Window(ROW_NUMBER)` partitioned by
  the order key, a child model over that source, and a child filter `rank <= 3` (R-SRC-04, AC-SRC-06). It is correct
  and bounded, but it takes one source model, one child model and one filter per screen. It cannot express a
  `through`, correlated or many-to-many child.

What the cap saves, measured by the spike (100 parents of 2,000 children, `n = 5`): the round returns and maps 500
children instead of 200,000, and on Hibernate 7.4 loads 1.2–2.4× faster than the unbounded load (most with a
covering index on PostgreSQL). It does not save the database's work: PostgreSQL 17 and MySQL 8.4 both push the
page's keys into the window, and both still feed every matching child (200,000) into it. Streaming the ordered
round and trimming in Java also maps only 500, but transfers all 200,000 and was 1.6–5.4× slower than the ranked
round with the index.

`maxPerParent(n)` does not help: it is the loud bound, sized for "should never exceed", and throws `MQ2603` exactly
when the screen needs a cap. RFC 0038 refused nested `first` in GraphQL for this reason (D-329).

## Design

### The call (R-FCH-04, R-FCH-11)

`ChildQuery<C>#firstPerParent(int n)`, `@Incubating`:

- **Meaning.** Each parent receives at most `n` children: the first `n` distinct children in the child order, which
  a load always closes with every column of the child's primary key (R-FCH-04, R-PAG-03), so the cut is
  deterministic over ties and NULLs. A parent with fewer keeps them all. Nothing throws because a parent has more.
- **One bound.** `maxPerParent`, `unbounded` and `firstPerParent` each replace the others; the last one written wins,
  as `unbounded()` already replaces `maxPerParent` (R-FCH-25). "Cap at n but fail above m" has no computable meaning,
  so there is no combination. `n < 1` is `MQ2001` at the call.
- **The default order.** Without `orderBy`, the order is the child's primary key ascending, as for any load. No new
  requirement for an explicit `orderBy` (D-341).
- **Where it applies.** `List` children: keyed (`foreignKey`, a many-to-many `foreignKey` included), `through` and
  correlated, with or without key groups. A correlated child's required bound (`MQ1711`) is met by
  `firstPerParent(n)`. An `Optional` (to-one) child is `MQ1715`: `firstPerParent(1)` would silence `MQ2601`. The
  shared `ChildQuery` cannot type this, so it is a build-time check, not a compile-time one. Value and map children
  are out: their queries carry no order to rank by, and `ValueChildQuery` and `MapChildQuery` gain no method.
- **Dedupe.** The cap counts distinct `(parent key, child key)` pairs. A many-to-many child that belongs to several
  parents on the page is ranked separately per parent, and can be in one parent's first `n` and not another's.

### The ranked round (new R-FCH-27)

A capped round registers the child statement it renders today as a ranked CTE and reads it as a second top-level
root, joined to the child:

```sql
with ranked as (
  select l.id as child_key, l.order_id as parent_key,
         dense_rank() over (partition by l.order_id order by l.amount desc, l.id) as rnk
    from order_lines l
   where l.order_id in (?, ?, ?) and <child filters>)
select l.id, l.amount, l.order_id
  from order_lines l, ranked r
 where l.order_id in (?, ?, ?)
   and r.child_key = l.id and r.parent_key = l.order_id and r.rnk <= ?
 order by l.order_id, l.amount desc, l.id
```

- **One body, built twice by the same path.** The CTE body is built by the round's own path (`childRound`, its key
  match, the child filters, the correlation, the customizer and the stable order), so join reuse, `INNER` against
  `LEFT` and null precedence (D-9, its emulation included) come out the same as in the statement. The window's
  `ORDER BY` is that body's own order list. The CTE selects only the child key columns, the parent key and the rank.
- **A top-level root, not an `EXISTS`.** Both Hibernate lines render a CTE read only inside a `WHERE EXISTS` on H2
  as an inlined derived table without the CTE's `WHERE`, ranking every child, plus an `INTERSECT` and an uncounted
  limit bind (spike, first run): a filtered parent lost its children. The root form is the shape window sources
  already render on every Tier 1 vendor; the H2 case stays a regression test.
- **`DISTINCT` over collection joins.** When the round's path crosses a collection (a many-to-many key, a `through`
  path), the statement is `SELECT DISTINCT`, so a repeated pair cannot consume `setMaxResults` before the Java dedupe
  (the spike reproduced `MQ2603` without it).
- **`DENSE_RANK`, not `ROW_NUMBER`.** One pair can repeat in the body: a `through` path crossing two collections, a
  bag `@ManyToMany` join table holding a pair twice, a key join that fans out with `KeyJoinValidation` off. The
  statement dedupes those (R-FCH-04); `ROW_NUMBER` would count them and leave a parent with fewer than `n`. Repeats
  of one child have equal order values (to-many order terms are refused below) and the same child key, so they are
  peers under `DENSE_RANK`, and two distinct children never are.
- **The customizer.** It runs on the CTE body as well as on the statement, so a predicate it adds narrows both. A
  customizer that adds a to-many join (a `PluralJoin` on the body's `From#getJoins()` after it runs) is `MQ1715`.
- **The key parameter.** The CTE's key match uses the statement's own key parameter node, so the equal-size rounds
  that rebind the key parameter in place (R-FCH-05) rebind the CTE too. If the provider cannot share one node, every
  key parameter is rebound per round; a planted fault "the CTE keeps round 1's keys" proves it.
- **The parent key.** The column the round already matches on: the `foreignKey` path, the parent root's raw key for a
  `through` child, the parent key selected last for a correlated child's two-root round (R-FCH-25).
- **The child key.** Every column of the child's `@PrimaryKey`, with one equality conjunct per column. A capped child
  without one is `MQ1715`: nothing tells two of its rows apart.
- **Binds and round size.** The provider's actual JDBC binds are charged: the key list twice (two binds per key),
  the filter, correlation and order binds twice, the rank bound and the provider's limit bind. A capped round sizes
  its keys from the budget left after the fixed binds, at two per key (`clamp(own, 2, …)` instead of `1`); the
  `IN`-list cap is unchanged. The one-key check (`MQ1307`, before any statement, D-138) adds 2 for the key, not 1.
- **Rows returned.** At most `keys × n`. The round still sets `setMaxResults(keys × n + 1)` and keeps R-FCH-11's
  per-parent count: reaching the cap, or a parent with more than `n` distinct children, means the rendering is wrong
  and is `MQ2603` naming the cap. The database still reads and ranks every matching child of the round's parents;
  the cap saves the transfer and the mapping (Motivation).
- **Provider and vendor.** The round needs `SourceFeature.WINDOW` (else `MQ4015`) and a provider `SourceRenderer`
  (else `MQ4014`), checked when the plan is built, before the parent's statement (D-138). Without
  `model-query-hibernate`, `firstPerParent` is refused, as window sources are; there is no in-memory fallback
  (Alternatives).
- **The reference path.** With `correlatedChildRounds` off, a correlated child loads one parent per statement
  (R-FCH-25); a capped one keeps the ranked root there too, with the lifted correlation inside the CTE body (a per-parent `setMaxResults(n)` would count a repeated pair).
  The same per-parent statement, run for a keyed child, is the differential test's reference.

### Refusals (`MQ1715`, at the plan build, before the parent's statement)

A capped child is refused when the rank could count a child wrongly, or where nothing has been measured:

1. **A to-many join other than the key path** that R-EXE-16 does not render as a semi-join: an order term through
   one (a child would have several positions), a selected column through one, a filter through one in a `through`
   child load or under a treated node, a fetch-plan key crossing a collection. The key path itself (a many-to-many
   `foreignKey`, a `through` collection) is allowed; `DENSE_RANK` absorbs its repeats.
2. **A customizer that adds a to-many join** (above).
3. **No child primary key**, or an **`Optional` child** (above).
4. **A grouped child query**: its key-check wrapper skips `setMaxResults`, and a grouped row has no child key.
5. **A treated node in the CTE body**: no `TreatRenderer` has been measured inside a CTE (R-EXE-16).
6. **A child model over a `@SourceModel`, or with a source join**: its own CTEs would have to be chained before the
   ranked one (R-SRC-18); not measured.
7. **A `String` parent key.** A case- or accent-insensitive collation (MySQL's default `_ai_ci`) puts requested keys
   `'a'` and `'A'` in one partition, which then share `n` between them: a silent loss R-FCH-05's `MQ2604` does not
   catch. A later release can lift this behind a `VendorProfile` fact for a binary partition (INV-6).

Key groups (R-FCH-18) are allowed: each key is in exactly one round, and a group's values bind into every rendering
of the filter, the CTE's included, so `assumeInRange` and `groupWhen` mean the same capped or not.

### Inspection (`api/16`)

`ChildQuery`'s `@EngineFacing` read gains the cap; `ChildAssert#hasFirstPerParent(int)` asserts it, and
`hasMaxPerParent` fails on a capped child naming the cap. The portability dry run renders a capped round on two
placeholder keys, bound and inline, as it renders a bounded one.

### GraphQL (R-GQL-01, R-GQL-02, R-GQL-03)

A child list field may declare `first: Int` or `first: Int!`. `select` maps `lines(first: 3)` to `firstPerParent(3)`
on that child:

- **The application's bound wins when it is stricter.** An application `firstPerParent(k)` caps `first` at `k`, both
  being quiet; the GraphQL page says so. An application `maxPerParent(m)` with `first > m` is `MQ1323` before SQL,
  naming the field and `m`: the application asked to be told when more than `m` load. With `first ≤ m`, `first`
  replaces it: no more than `m` rows can load.
- **Argument values.** A schema default (`first: Int = 10`) applies, as graphql-java supplies it on every request.
  An absent or explicit `null` `first` keeps the application's bound. `first < 1` is `MQ1323`.
- **Merged selections.** Aliases and repeated selections of one child merge into one load (D-329); merged selections
  that disagree on `first` (`a: lines(first: 3)` beside `b: lines(first: 5)`) are `MQ1323`, since one load cannot
  serve both. D-344 amends D-329 by name.
- **Everything else stays refused.** `after`, `last`, `before` or any other argument on a child field is still
  `MQ1323`; a child field is still a list, never a connection (D-329). `check(schema)` accepts `first` typed `Int` or
  `Int!` on a child list field and reports any other child argument in `MQ4020`.

### Tests

- **Differential (`delivery/60` R-QA-12).** A `FIRST_PER_PARENT` catalogue case: each capped load equals the
  per-parent reference, and, where it can express the load (a keyed one-to-many child), the window-source form (a
  source model with `ROW_NUMBER` partitioned by the parent key, its child filtered `rank <= n`), in rows, order,
  children per parent and failures. Cases: ties and NULLs in the order, `nullsFirst` on MySQL (D-9's emulation inside
  `OVER`), a parent with fewer than `n`, a parent with none, a many-to-many child, a `through` child crossing two
  collections and a bag join table holding a pair twice, a correlated child, key groups (grouped and `groupWhen`
  false), a filter-only to-many join, a customizer predicate, a composite child key, a nested grandchild under a
  capped child, three or more equal-size rounds, offset and keyset pages, primary-key-first, export and `byKeys`, on
  every Tier 1 vendor and both lines. Planted faults: the rank ignores the child key (ties), the partition drops the
  parent key, the cap is off by one, `ROW_NUMBER` over a repeated pair, the CTE keeps round 1's keys.
- **Statement.** Hand-written SQL per vendor for one keyed, one `through` and one correlated capped round.
- **Binds.** A capped round at the bind limit splits at half the keys; a one-key capped round over the limit is
  `MQ1307` before the parent's statement.
- **Refusals.** Each `MQ1715` case, `MQ4014` without the provider and `MQ4015` on a profile without windows, on an
  empty page.

## New ids (numbers placeholders)

| Id | What |
|---|---|
| R-FCH-27 | The ranked round. |
| AC-FCH-59 | `firstPerParent` keeps the first `n` distinct children per parent in the child order, replaces and is replaced by `maxPerParent`/`unbounded`, `MQ2001` below 1. |
| AC-FCH-60 | The capped round's statement per vendor; at most `keys × n` children returned; the bind accounting and `MQ1307`. |
| AC-FCH-61 | `MQ1715`, `MQ4014`, `MQ4015` before the parent's statement on an empty page. |
| AC-FCH-62 | The `FIRST_PER_PARENT` differential case and its planted faults. |
| AC-GQL-17 | `lines(first: n)` loads the capped child; the application's bound rules; defaults and `null`. |
| AC-GQL-18 | Disagreeing merged `first`, other child arguments and `first < 1` are `MQ1323`; `check` accepts `first: Int`/`Int!` only. |
| `MQ1715` | A capped child the rank cannot count or that is not measured (the seven refusals). |

## Proposed decisions

- **D-341** `ChildQuery#firstPerParent(n)`: a quiet cap, the first `n` distinct children per parent in the child
  order closed by the child key; one bound among `maxPerParent`, `unbounded`, `firstPerParent`, the last written
  wins; keyed, many-to-many, `through` and correlated `List` children, with key groups; no explicit `orderBy`
  required.
- **D-342** Rendering: the round's own query registered as a `DENSE_RANK` CTE and read as a top-level root, joined
  to the child by the parent key and every child key column, sharing the statement's key parameter, through the
  existing `SourceRenderer#register` and `#from`; no new SPI method. `SELECT DISTINCT` when the path crosses a
  collection. Every actual JDBC bind is charged in sizing and in the one-key check. Chosen by the spike: the
  semi-join form loses rows on H2; the CTE-read form (no join back) missed the 1.2× threshold on MySQL (1.02×) though
  it was 2.2× faster on PostgreSQL; a streamed Java trim was 1.6–5.4× slower with the index, so there is no Java
  fallback.
- **D-343** Refusals: `MQ1715` for the seven cases above; `MQ4014` and `MQ4015` as for window sources; no in-memory
  fallback.
- **D-344** GraphQL: `first: Int` or `Int!` on a child list field is the cap; a stricter application cap wins, a
  `first` over an application `maxPerParent` is `MQ1323`, as are disagreeing merged selections (amends D-329); every
  other child argument stays refused.
- **D-345** Built as M48 in 0.21.0 beside M46 and M47 (0.21.0 is unreleased and held); the freeze moves to M49. (The user confirmed the 0.21.0 placement on 2026-12-20.)

## Milestone sketch (M48, 0.21.0; freeze moves to M49)

| Slice | Scope |
|---|---|
| M48.1 | `ChildQuery#firstPerParent`, the bound replacement rules, `MQ2001`, inspection read and `ChildAssert`. |
| M48.2 | The ranked round for keyed and `through` children; bind accounting; `MQ1715`, `MQ4014`, `MQ4015`; statement SQL per vendor. |
| M48.3 | Correlated children and key groups (two-root round, the per-parent reference); the portability dry run. |
| M48.4 | The `FIRST_PER_PARENT` differential case and planted faults; docs. |
| M48.5 | GraphQL `first` on child list fields; `check`. |

## Acceptance spike

On a local `spike/rfc-0039` branch, results in `rfc/0039-spike-results.md`. Claims, set before the run:

1. **Correct.** On H2, PostgreSQL 17 and MySQL 8.4, both Hibernate lines, the semi-join round equals the per-parent
   reference on the generated fixture (ties, NULLs, `nullsFirst` on MySQL, many-to-many, a repeated pair, `through`,
   correlated, a customizer, three or more equal-size rounds), and the window-source form where it can express the
   load.
2. **Bounded.** Children returned equal `Σ min(n, distinct children(parent))` per round. EXPLAIN ANALYZE row counts
   are reported beside it, so the scan cost is visible, not claimed away.
3. **Cheaper than trimming, no worse than the hand-written form.** On PostgreSQL 17 and MySQL 8.4 (Hibernate 7.4),
   100 parents a page with 2,000 children each and `n = 5`, run with and without an index on
   `(parent key, order, child key)`: the capped load is at least 5× faster than the unbounded load, and within 1.1×
   of the window-source form. EXPLAIN shows whether each vendor pushes the key match into the window source; the
   Motivation's wording follows that.
4. **Rendering choice.** The CTE-as-root form, and a key match inside the CTE only, against the semi-join form:
   D-342's 1.2× threshold.
5. **Renders on 6.6.** Hibernate 6.6 and 7.4 render, without precedent in the code base so far: a plain
   (non-recursive) CTE read only inside a `WHERE EXISTS`, never in the top `FROM`; an expanded list parameter inside a
   CTE body; one parameter node in both the CTE body and the outer statement; `setMaxResults` with a CTE and an
   `EXISTS` on H2. If one fails, the spike reports what the line needs before the RFC is accepted.

A missed claim 1, 3 or 5 sends the RFC back before acceptance; claim 4 only picks the rendering.

### Re-spike (claims set 2026-12-20, before its run)

The first run (`rfc/0039-spike-results.md`) met claims 1 and 2 with the ranked CTE as the round's root, missed
claim 3 (1.2–2.4× over unbounded; no rendering can reach 5×, since the window still reads every matching child) and
missed claim 5 for the semi-join form (H2 inlines the CTE without its filter). The RFC is rescoped: the cap bounds
the rows returned and mapped, not the database's work. The re-spike decides between ranking in SQL and trimming in
Java. Hibernate 7.4, PostgreSQL 17 and MySQL 8.4, the same fixture (100 parents a page, 2,000 children each,
`n = 5`), with and without the index:

1. **Correct.** A streamed Java trim (the ordered round, children past the first `n` per requested parent key
   skipped before mapping) and the SQL ranked root both equal the per-parent reference on the first run's matrix
   (H2, PostgreSQL 17, MySQL 8.4, both lines).
2. **SQL against Java.** The faster SQL form (the ranked root, or a CTE-read form that selects the child columns
   from the CTE without joining back) is at least 1.5× faster than the streamed Java trim on both vendors with the
   index. Met: the SQL rank ships, with no Java fallback. Missed: the Java trim ships alone, and the CTE rendering,
   its bind accounting, the provider requirement (`MQ4014`, `MQ4015`) and the refusals only the rank needs go.
3. **Java memory.** The Java trim maps at most `keys × n` children, asserted by a count.
4. **No-rejoin form.** The CTE-read form replaces the ranked root only if at least 1.2× faster on both vendors.

A missed claim 1 sends the RFC back; claims 2 to 4 only pick the implementation.

**Result.** Claims 1 to 3 met (claim 2: 1.64× on MySQL, 5.35× on PostgreSQL for the ranked root against the Java
trim, indexed); claim 4 missed on MySQL (1.02×). The ranked root ships (D-342); the Java trim and the CTE-read form
are Alternatives.

## Compatibility

Additive: a new `@Incubating` method, a new code and a new optional GraphQL argument. Every existing plan renders the
same SQL. A request passing `first` on a child field is `MQ1323` today; after this RFC it loads the capped child.

## Alternatives

- **Trim in memory after an unbounded read**, as a fallback without the provider, or as the only implementation.
  Measured (re-spike): streaming the ordered round and skipping past `n` before mapping maps only `keys × n`, but
  transfers every child and was 1.64× (MySQL) and 5.35× (PostgreSQL) slower than the ranked round with the index.
- **The CTE-read form** (the round reads the projected columns from the ranked CTE, no join back). Correct on every
  case measured and 2.2× faster on indexed PostgreSQL, but 1.02× on MySQL, under D-342's 1.2× on both vendors. A
  later release may pick it per vendor behind a `VendorProfile` fact (INV-6).
- **A semi-join (`EXISTS`) against the ranked CTE**, the draft's form. Loses filtered children on H2 (D-342).
- **`maxPerParent(n, quiet)` or a mode flag.** One method with two meanings, one of which hides data loss behind the
  name of the loud one. A separate name keeps the loud bound loud.
- **`ROW_NUMBER`.** Counts a repeated pair twice and silently short-changes the parent (R-FCH-27).
- **A lateral join or `LIMIT` per parent** (`CROSS JOIN LATERAL (... LIMIT n)`). H2 has no lateral join (D-145), and
  JPA Criteria has no lateral; a window rank is portable across Tier 1.
- **A correlated `COUNT(*) < n` predicate** (count the children before this one). Portable JPA Criteria, but
  quadratic per parent, and an order over nullable or several columns makes "before" a long `OR` chain.
- **Per-parent statements with `setMaxResults(n)`.** One statement per parent is the N+1 the fetch plan exists to
  remove, and the limit counts a repeated pair; the per-parent reference keeps the `EXISTS` instead.
- **GraphQL `first` as a connection.** Per-parent cursors need a keyset per parent and a page-info per parent; the
  cap covers the common "show the first few" screen, and a client pages a single parent's children through a root
  query.

## Unresolved questions

None. D-341 to D-345 were proposed in the draft and accepted by the user (2026-12-20).
