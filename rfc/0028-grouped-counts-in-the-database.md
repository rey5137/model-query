# RFC 0028 — Grouped counts in the database

- **Status:** not adopted as D-268 (2026-12-06, user decision): the acceptance spike failed its latency gates
  (`rfc/0028-spike-results.md`)
- **Affects:**
  - **`engine/20`:** R-EXE-03 (a grouped count that runs client-side today is counted with a window where a window
    renderer exists), R-EXE-05 (the checks are read off the windowed row; Part C's count joins), R-EXE-15 (the
    "Grouped, `COUNT` in SQL" row; fallback 3 shrinks to an ungrouped query over a source carrying checks), AC-EXE-03,
    AC-EXE-20; new AC-EXE-31 onwards.
  - **`api/17`:** R-SRC-08 (checks read off the counted row), the client-side count prose around R-SRC-22, AC-SRC-13
    and AC-SRC-52 ("counted client-side with no warning").
  - **`vendor/40`:** R-VND-26's `StatementShape` list (`GROUPED_COUNT` is counted with a window on the `GROUPED`
    statement where R-VND-27 holds, else client-side); R-VND-27 (`ProviderSupport#inlineCounts` now also serves `count`
    and `COUNT` pages, not only `INLINE_COUNT`), with its Javadoc.
  - **`delivery/61`:** a stability note for R-VND-27's wider contract (`@Incubating`, no binary break).
  - **`reference/92`:** new D-268; D-159 and D-192 amended by it.
  - **`model-query-portability`:** `PagePass`'s `InlineCountFallback` expectations for grouped and checks pages.
  - No public signature changes.
- **Discussion:** follows the Blaze-Persistence source review (`docs/plan/candidates.md` #1)

## Summary

A count of groups that today runs the grouped statement and transfers one row per group to count them client-side
runs the same statement with `count(1) over ()` appended and reads one row, wherever a window renderer exists. Totals,
checks, treat sites and preflights are unchanged by construction, since the statement is the one that runs now plus one
column that reads no path. `INLINE_COUNT` admits these shapes instead of falling back. Count joins are dropped only
with a proof from the statement and the mapping (Part C, spike first).

## Motivation

R-EXE-03 counts groups with `select count(*) from (<grouped query>)`, built by Hibernate's `createCountQuery()`. Four
shapes can't use it and count client-side (`DefaultModelQueryExecutor#countRows`, the `counting.inMemory()` branch):

1. no `ProviderSupport#countQuery`, with a warning;
2. a grouped query over a source that carries checks: `createCountQuery()` moves the CTE out of the checks' reach
   (RFC 0014 §3);
3. a grouped query that joins a source: `createCountQuery()` loses the joined CTE on 6.6 and on 7.4 with H2 (D-192);
4. a count of groups the `TreatRenderer` refuses as `GROUPED_COUNT` (D-159), with a warning.

Each runs the grouped statement (its group keys and check columns, or its aggregate selection when it has no
`group by`) and transfers one row per group to count them. A report grouped by customer with 200 000 customers
transfers 200 000 rows to return one number, and `INLINE_COUNT` falls back to that same path (R-EXE-15 fallback 3), so
the user can't opt out of it.

Blaze-Persistence builds its counts in the database for grouped and limited queries, wrapping the query where it has
to (`AbstractFullQueryBuilder`, `CountQueryTest`). We own the pieces to do it without a derived table: the window
renderer behind `INLINE_COUNT`, and a grouped statement whose treat sites are already checked as `GROUPED`.

## Design

### Part A — Count the groups with a window on today's statement

Where `ProviderSupport#inlineCounts(emf)` holds and a `SourceRenderer` is present, the four shapes above run the
statement `count` runs client-side today, unchanged, with `count(1) over ()` appended and one row read:

```sql
select <group keys | the aggregate selection>, <check columns>, count(1) over () as mq_0total
  from ... where ... group by <keys> having ...
 fetch first 1 rows only
```

- **Groups, not rows.** The window runs after `GROUP BY` and `HAVING`, so it counts exactly the rows today's path
  counts. Keeping the selection matters: an aggregate-only query (no `group by`, R-AGG-07) stays grouped and counts 1,
  also on empty input; replacing its selection with the window would ungroup it and count base rows.
- **No rows.** Zero groups, or a `having` that removes every group, return no row: the total is `0` and the checks are
  unread, as `list` and today's path (R-SRC-08).
- **Checks (shape 2).** The check sub-selects stay on the row, inside the CTE's reach, the same on every row; read off
  the one row, a too-deep tree is `MQ2701` and a cyclic graph `MQ2702`, as today. Sources over sources and recursive
  sources carry theirs the same way.
- **Joined source (shape 3).** The statement is today's, with the joined CTE where `list` puts it. Hibernate 6.6 and
  7.4 already run a window over a grouped statement with a limit (`INLINE_COUNT`, AC-EXE-18); a CTE plus that has not
  run on either line, so the spike proves it renders, H2 on 7.4 included (D-192).
- **Refused treat (shape 4).** `GROUPED_COUNT` is still the shape asked first; its refusal now picks the windowed count
  instead of the client-side one. The statement keeps its keys selected, so its sites are the ones checked and
  preflighted as `GROUPED` today. The window reads no path and adds no site. It is appended inside the counting build,
  before the preflight, as the `INLINE_COUNT` total is before the page's, so the statement R-VND-26 checks is the one
  that runs. The warning goes.
- **No `countQuery` (shape 1).** `model-query-hibernate` provides `countQuery` wherever it provides a window renderer,
  so this shape exists only for a third-party `ProviderSupport`; it is tested with a stub `ProviderSupport` that has a
  window renderer and no `countQuery`, which also proves the warning's removal.
- **Unchanged:** `DISTINCT` (the window runs before it, still counting groups), a customizer's joins and `distinct()`,
  a to-many join (it changes no group count), the timeout (R-EXE-11), `MQ2211` before any statement, logging.
- **`INLINE_COUNT`** admits these shapes: its page statement and the windowed count share `from`, `where`, `group by`,
  `having` and the customizer, so the totals and `hasNext` agree (R-EXE-02). Past the end, fallback 5 runs the windowed
  count. Fallback 2 (`DISTINCT`) stays. Fallback 3's grouped clause is then reachable only where fallback 1 applies, so
  fallback 3 becomes "an ungrouped query over a source carrying checks".
- `createCountQuery()` stays where it works today: its `count(*)` over a derived table can aggregate as it streams,
  while an empty `over ()` must see every group first. It is replaced only if the spike shows the window no slower.

### Part B — Stream the client-side count (spike-gated)

Where Part A can't apply (no window renderer), today's client-side count already selects only the keys and checks and
maps no model. Part B reads that statement as a stream through `ProviderSupport#resultStream` with the profile's fetch
size where a `ProviderSupport` exists, and as a list otherwise. It raises no streaming precondition: a `count` outside
a transaction keeps working, with no `MQ2101`. Memory is bounded only where the driver streams, so Part B ships only
if the spike shows the bound (below); otherwise it is dropped.

### Part C — Count joins dropped only with a proof (spike first)

R-EXE-05 already drops what can't change the number of rows. The spike lists, per TCK count shape, every join a count
statement still carries that meets this proof, from the statement and the mapping alone:

- a `LEFT` join of an owning-side single-valued association whose join columns reference the target's primary key;
- not treated, not a source join or entity join, not a customizer's;
- with no target-side restriction or filter the provider applies (`@SQLRestriction`, an enabled filter, soft delete,
  a tenant discriminator);
- nothing in the `where`, a group key or the `having` reads it. A `having` like `count(*) > 2` reads no path but counts
  rows, which the uniqueness above keeps unchanged.

No `INNER` join is dropped: `optional = false` is a mapping assertion the database need not enforce, and a target-side
restriction would make the join remove rows. If the spike finds no admissible join, Part C closes with a test that pins
the current statements. A slice that drops a join gets its own architect review and decision before it is built.

### Proposed decision

**D-268 — Grouped counts in the database; count optimisations need a proof (RFC 0028).** Where
`ProviderSupport#inlineCounts(emf)` holds and a source renderer is present, a count of groups that would run
client-side (no `countQuery`, a source with checks, a joined source, a refused `GROUPED_COUNT` site) runs the same
grouped statement with `count(1) over ()` appended and one row read. Its sites and preflight are `GROUPED` (amends
D-159, D-192). `INLINE_COUNT` admits these shapes. A count may drop work only with a proof from the statement and the
mapping alone, never from a database constraint, a data assumption or a provider default the library does not
enforce, that the number of rows or groups and every observable check (`MQ2701`/`MQ2702`, the `MQ4016` preflight,
`MQ2211`'s refusal before any statement, the timeout) are unchanged. A total is always exact; a bounded or approximate
total needs its own result type and RFC.

### New acceptance criteria (numbers placeholders)

- **AC-EXE-31:** on each Tier-1 vendor and both Hibernate lines, a grouped count over a source with checks, over a
  joined source, and over a `typeOf` group key on a `JOINED` root without a discriminator runs one statement with
  `count(1) over ()` and no derived table, and returns the number of groups today's client-side count returns: with a
  NULL key, with no rows, and with a `having` that removes every group (`0`). An aggregate-only query (no `group by`)
  over a source with checks and over a joined source returns 1 on empty and non-empty input, and 0 when a `having`
  removes its one group. Compared with `list(q).size()` only on shapes without a customizer's `distinct()`.
- **AC-EXE-32:** the same shapes under `INLINE_COUNT` return `COUNT`'s total and `hasNext` on the first, a middle, an
  exact-multiple and a past-the-end page, with no fallback statement; a `DISTINCT` statement still falls back.
- **AC-EXE-33:** a stub `ProviderSupport` with a window renderer and no `countQuery` counts groups with the window and
  logs no warning.
- **AC-EXE-34 (Part B, if it ships):** with a `ProviderSupport` inside a transaction, the client-side count of 1M
  groups allocates under 5 MB; outside a transaction it raises no `MQ2101`.
- **AC-SRC-13 and AC-SRC-52 extended:** `MQ2701`/`MQ2702` raised by the windowed count as by `list`, for a source over
  a source, `tree(...)` and `recursive(...)`.

## Acceptance spike

**Matrix:** Hibernate 6.6 and 7.4 × H2 2.2, PostgreSQL 14 and 17, MySQL 8.0.31 and 8.4 (MariaDB 10.11 for information).

**Shapes:** (a) a grouped `recursive(...)` source with checks, and a `tree(...)` source; (b) a grouped query joining a
source; (c) a `typeOf` key on `JOINED` without a discriminator; (d) aggregate-only, on empty and non-empty input, with
and without a `having` that removes the group; (e) a NULL key; (f) a `having` that removes every group; (g) no rows;
(h) a customizer's `distinct()` and to-many join; (i) a source over a source; (j) an expression key with a bound
parameter, and two keys over one attribute; (k) the stub `ProviderSupport`; (l) `INLINE_COUNT` pages for (a)–(c).

**Pass:**

- **Correctness (hard gate):** every cell's total equals today's client-side count; `MQ2701`/`MQ2702` with the same
  model and key; `MQ4016` exactly where it is raised today; one statement, no derived table, on the SQL snapshot;
  `INLINE_COUNT` matches `COUNT` with no fallback statement. Any mismatch fails the spike.
- **Performance (Part A):** median of 10 warm runs at 1k, 100k and 1M groups: at least 2× faster than the client-side
  path at 100k and 1M on every Tier-1 vendor, and no slower than 1.2× at 1k. Record PostgreSQL `temp_bytes` and MySQL
  `Created_tmp_disk_tables`, since an empty `over ()` buffers every group.
- **Timeout:** an AC-EXE-09-style cancellation of the windowed count passes on every Tier-1 vendor.
- **Replacing `createCountQuery()`:** only if the windowed count is within 1.1× of it at every size, vendor and line.
- **Part B:** under 5 MB allocated during a 1M-group count with a `ProviderSupport` in a transaction; else dropped.
- **Part C:** the admissible joins per TCK count shape, or none and a pinning test.

## Compatibility

No public type or signature changes. Observable changes: fewer warnings (shapes 1 and 4 where a window renderer
exists), different SQL for the counted shapes (SQL snapshots change), `INLINE_COUNT` pages carrying the window instead
of a second statement, and R-VND-27's `inlineCounts(emf)` now also serving `count` and `COUNT` pages, which a
third-party `ProviderSupport` should know (`@Incubating`; a `delivery/61` note). Totals are unchanged by construction.

## Alternatives

- **Do nothing.** Correct, but a grouped report's total transfers one row per group.
- **Replace the selection with the window.** A narrower window buffer, but it ungroups an aggregate-only query and puts
  a `typeOf` key only in `GROUP BY`, a treat site no test runs (review F1, F2).
- **Wrap the grouped query in a derived table ourselves** (Blaze's approach where it has to). JPA Criteria has no
  derived table in `FROM`, and it is what `createCountQuery()` does and loses the CTE with (D-192).
- **`count(distinct <key>)` on an ungrouped statement.** Wrong for a `NULL` group, several keys or any `having`.
- **Bounded counts ("at least N", Blaze's `withBoundedCount`).** Not an exact total, so outside `Slice.total`'s
  contract (R-EXE-02, INV-5). A candidate for a separate result type and RFC.

## Unresolved questions

Answered by the spike's thresholds above: whether Part A is fast enough on every vendor, whether it replaces
`createCountQuery()`, whether Part B ships, and Part C's scope.
