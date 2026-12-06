# RFC 0028 — Grouped counts in the database

- **Status:** draft
- **Affects:**
  - **`engine/20`:** R-EXE-03 (a grouped count that today reads its rows client-side counts them in the database where
    a window renderer exists), R-EXE-15 (fallback 3 narrows: `INLINE_COUNT` over those shapes no longer falls back),
    R-EXE-05 (count joins, Part C only); new AC-EXE-31 onwards.
  - **`api/17`:** R-SRC-08 (a source's checks are read off the counted group row), AC-SRC-13 and AC-SRC-52 extended.
  - **`vendor/40`:** R-VND-26 (a refused `GROUPED_COUNT` treat site is counted on the grouped statement, whose sites
    are already checked as `GROUPED`).
  - **`reference/92`:** proposed D-268. No public API change.
- **Discussion:** follows the Blaze-Persistence source review (`docs/plan/candidates.md` #1)

## Summary

`count` over a grouped query, and the total of a grouped page, is read in the database in every shape a window
renderer can count, instead of reading each group's full row into memory. Where no renderer exists, the client-side
path reads only the group keys and check columns and counts them as a stream. Totals stay exact. No signature changes.

## Motivation

R-EXE-03 counts groups with `select count(*) from (<grouped query>)`, built by Hibernate's `createCountQuery()`. Four
shapes can't use it and read every group row into memory to call `size()`
(`DefaultModelQueryExecutor#countRows`, the `counting.inMemory()` branch):

1. no `ProviderSupport#countQuery` (no `model-query-hibernate`), with a warning;
2. a grouped query over a source that carries checks: `createCountQuery()` moves the CTE out of the checks' reach
   (RFC 0014 §3);
3. a grouped query that joins a source: `createCountQuery()` loses the joined CTE on 6.6 and on 7.4 with H2 (D-192);
4. a count of groups the `TreatRenderer` refuses as `GROUPED_COUNT` (D-159), with a warning.

Each of these reads the whole content row per group: every aggregate, every selected column, every model field. A
report grouped by customer over a million orders with 200 000 customers transfers and maps 200 000 rows to return one
number, and `INLINE_COUNT` falls back to that same path (R-EXE-15 fallback 3), so the user can't opt out of it.

Blaze-Persistence builds its counts in the database for grouped and limited queries, wrapping the query where it has
to (`AbstractFullQueryBuilder`, `CountQueryTest`). We already own the pieces to do better for our shapes: the window
renderer behind `INLINE_COUNT` and a grouped statement whose treat sites are checked as `GROUPED`.

## Design

### Part A — Count the groups with a window on the grouped statement

For the four shapes above, when `ProviderSupport#inlineCounts(emf)` holds and a `SourceRenderer` is present, the count
statement is the grouped content statement with its selection replaced by:

```sql
select count(1) over (), <check columns, if any>
  from ... where ... group by <keys> having ...
 fetch first 1 rows only
```

- `count(1) over ()` runs after `GROUP BY` and `HAVING`, so it counts groups. One row comes back; zero groups return
  no row and the total is `0`.
- **Checks (shape 2):** the source's check columns sit beside the window on the same row, inside the CTE's reach, so
  a too-deep tree is `MQ2701` and a cyclic graph `MQ2702` exactly as today. Zero groups leave the checks unread, as
  `list` does on an empty result (R-SRC-08 unchanged).
- **Joined source (shape 3):** the statement is the content statement, so the joined CTE is where `list` puts it.
- **Refused treat (shape 4):** the statement's sites are the grouped statement's, already checked and preflighted as
  `GROUPED`, so no `GROUPED_COUNT` site renders. The warning goes.
- **No `countQuery` (shape 1):** applies only where a window renderer exists, which today means
  `model-query-hibernate` is present; so in practice it covers providers whose `countQuery` is absent but whose
  window renderer is not. The portable baseline is Part B.
- The statement keeps the timeout (R-EXE-11), the preflight, the logging and the customizer, as `COUNT` does now.
- `INLINE_COUNT` over these shapes no longer falls back: its page statement carries the same window, and R-EXE-15's
  fallback 3 narrows to the shapes Part B still counts client-side.

### Part B — A lighter client-side path where no window renderer exists

Where Part A can't apply, the client-side count selects only the group keys and the check columns, keeps `where`,
`group by` and `having` whole, and counts the rows from a stream instead of a list. No aggregate the `having` doesn't
need is selected, no row is mapped to its model, and memory no longer grows with the group count. The warning stays,
naming the missing support.

### Part C — Count joins kept only when they can change the count (spike first)

R-EXE-05 already says the count drops what can't change the number of rows. The spike measures, for every count
shape in the TCK, whether the count statement still carries a join that no predicate, group key or `having` term
uses and that can't change the row count (a `LEFT` to-one join, or an `INNER` to-one join over a non-null foreign key
the metamodel declares `optional = false`). Only a join meeting that proof is dropped; nothing is dropped on an assumed
database or provider default. If the spike finds none, Part C closes with a test that pins it.

### Proposed decision

**D-268** Count optimisation may reduce work only with a proof that the result's cardinality and every observable
check are unchanged. A total is always exact; an approximate or bounded total would need a distinct public result
type and its own RFC.

### New acceptance criteria (numbers placeholders)

- AC-EXE-31: on each Tier-1 vendor and both Hibernate lines, a grouped count over a source with checks, over a joined
  source, and over a `typeOf` group key on a `JOINED` root without a discriminator runs one statement with
  `count(1) over ()` and returns `list(q).size()`, including `0` for no groups and a `having` that removes every group.
- AC-EXE-32: the same shapes under `INLINE_COUNT` return `COUNT`'s total and `hasNext` with no fallback statement.
- AC-EXE-33: without a window renderer, the client-side count selects only keys and checks and reads no model row
  (asserted on the SQL snapshot and an allocation bound).
- AC-SRC-13 and AC-SRC-52 extended: `MQ2701`/`MQ2702` raised by the windowed count as by `list`.

## Compatibility

No public type or signature changes. Observable changes: fewer warnings (shapes 1 and 4 where a renderer exists),
different SQL for the counted shapes (SQL snapshots change), and `INLINE_COUNT` pages that now carry the window
instead of a second statement. Totals are unchanged by construction; AC-EXE-31 checks them against `list`.

## Alternatives

- **Do nothing.** Correct, but a grouped report's total costs as much as reading every group.
- **Wrap the grouped query in a derived table ourselves** (Blaze's approach where it has to). JPA Criteria has no
  derived table in `FROM`; it would need a source model per count, and it is what `createCountQuery()` already does
  and loses the CTE with (D-192).
- **`count(distinct <key>)` on an ungrouped statement.** Portable for one non-null key and no `having`; wrong for a
  `NULL` group, several keys or any `having`. Too narrow to carry the general case; Part B is simpler and always right.
- **Bounded counts ("at least N", Blaze's `withBoundedCount`).** Faster on huge results, but not an exact total;
  outside `Slice.total`'s contract (R-EXE-02, INV-5). A candidate for a separate result type, not this RFC.

## Unresolved questions

- Does `fetch first 1 rows only` let each Tier-1 planner stop after the window is computed, or does it sort or
  materialise all groups first? The spike measures the windowed count against `createCountQuery()` and the current
  client-side path, for 1k, 100k and 1M groups, on PostgreSQL, MySQL 8.0 and H2.
- Should Part A also replace `createCountQuery()` where it works today, so every grouped count has one shape? Only if
  the spike shows it no slower on every Tier-1 vendor.
- Part C's scope depends on what the spike finds.
