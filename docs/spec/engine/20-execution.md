# 20 — Execution: list, page, count, stream, single-row reads

**Covers:** what each executor method does, how counting works for grouped and collection-join queries, limit and page
validation, the connection lifetime of a stream, and the single-row reads `one` and `first`.
**Read when:** changing `list`/`page`/`count`/`stream`/`one`/`first`, or explaining a wrong total or a leaked
connection.
**Owns:** `R-EXE-*`, `AC-EXE-*`. Paging, cursors and export are `engine/21`.

---

## 1. `list`

**R-EXE-01** `list(q, limit)` runs one query and returns the mapped rows in order. `Limit.of(0)` returns an empty list
without touching the database. `Limit.unlimited()`, or `Limit.of(null)`, applies no `maxResults`. A fetch plan runs
once on the returned rows (`api/15` R-FCH-09): its children, then its join plans, each over the present nested models
read from their rows under the join, then its enrichers in order, so a nested plan's enrichers run first (`api/15`
R-FCH-08).

## 2. `page`

**R-EXE-02** *(was R8)* `page(q, pageSpec, mode)` returns a `Slice<M>` that is well-formed in every mode. A `PageSpec`
is built by `PageSpec.of(pageNumber, pageSize)` or `PageSpec.ofOffset(offset, pageSize)` and has no public
constructor, so a page number cannot be read as an offset (D-88).

| `CountMode` | Behaviour |
|---|---|
| `COUNT` | Runs the count query (R-EXE-03, R-EXE-04) and reports an exact total. |
| `NO_COUNT` | Fetches `pageSize + 1` rows to compute `hasNext`, returns `pageSize` of them, and reports the total as unknown. Page number and size are preserved. |
| `ONLY_COUNT` | Runs the count query only; the content list is empty. |
| `INLINE_COUNT` | `COUNT`'s exact total and `hasNext`, read from the page statement as a window where that statement returns exactly the rows `COUNT` counts, and from `COUNT`'s statements otherwise (R-EXE-15). |

A `Slice` never reports a total of `0` when it holds rows, and never reports `hasNext == false` because the count was
skipped. A fetch plan runs on the content only, after the `NO_COUNT` probe row is dropped, and `ONLY_COUNT` runs none
(`api/15` R-FCH-09).

**R-EXE-15** *(D-177, `@Incubating`)* `CountMode.INLINE_COUNT` is a request about *how* to count, not *whether*: its
`Slice` reports the same total and `hasNext` as `COUNT`'s, always (R-EXE-02's guarantees unchanged). It is opt-in and
never a default; the Spring Data repository default stays `COUNT`, and `ModelPage` reads `Slice.total` unchanged. The
window counts the whole result before the page's `LIMIT`, so the database can't stop early: on a large, unselective
result `COUNT` can be faster. The user chooses the mode; there is no automatic performance fallback.

The window is `count(1) over ()`, rendered through `SourceRenderer#window(cb, WindowSpec(COUNT, cb.literal(1), [], [],
NONE))` (`api/17` R-SRC-04) and gated by `ProviderSupport#inlineCounts(emf)` and a source renderer (`vendor/40`
R-VND-27). The page statement carries it only when it returns exactly the rows `COUNT` counts: when the `Counting` that
`page` builds for `COUNT` (after the customizer, so a customizer's `distinct()` or to-many join is seen) is the content
statement itself with its selection replaced by `count(root)` or `count(1)`, or is the database-side count of its
groups (R-EXE-03). A grouped outer query over a plain chain also admits the window when the provider supplies a
grouped count via `countQuery()` (D-299). The content statement retains every CTE even though the separate count
reads the groups client-side. A grouped outer query over a single source root falls back to the separate
streamed count (D-307).

The fallback reads the total from `COUNT`'s statements. It applies:

1. with `inlineCounts(emf)` false or `sources()` empty (no `model-query-hibernate`, a dialect without window
   functions, or a provider without a window renderer);
2. on a `DISTINCT` statement, whose rows the window would count before `DISTINCT` collapses them;
3. where `COUNT` counts client-side for any reason besides the plain chain alone (R-EXE-03: no grouped count
   support, a single source root, a source carrying checks, a joined source, a refused
   `GROUPED_COUNT` treat site), conservatively, even where the content statement would count correctly; an ungrouped
   query over a source carrying checks falls back too, since `COUNT`'s one row reads the checks where an empty page
   leaves them unread (R-SRC-08);
4. where `COUNT`'s statement is not the content statement with its selection replaced: `count(distinct root)` over a
   to-many join that no selected column reads, a customizer's or one a shape R-EXE-16 excludes keeps (a filter's
   own renders as a semi-join, which `COUNT` counts by `count(root)`) (R-EXE-04), a treated, ungrouped root, which `COUNT` counts on a
   freshly built statement (R-EXE-05, D-154), and a primary-key-first page whose step-1 key query carries a to-many
   join (a customizer's `LEFT` join in the `PRIMARY_KEY` phase alone, which R-PAG-15 admits), which repeats keys
   `COUNT` counts once;
5. on a page past the end: no row, offset above 0.

| Shape | Behaviour |
|---|---|
| Window used, rows returned | total = the window's value; `hasNext = offset + rows < total` |
| Window used, no row, offset 0 | total = 0 |
| Window used, no row, offset > 0 | `COUNT`'s statement runs for the total (fallback 5) |
| Grouped, `COUNT` in SQL | the window runs after `GROUP BY` and `HAVING`, so it counts groups (R-EXE-03's meaning) |
| Primary-key-first page | the window is on step 1's key query; step 2 is unchanged (R-PAG-13 keeps key rows as root rows) |
| A fallback of 1–4 | `COUNT`'s two statements, as under `COUNT` |

*Preflight.* `INLINE_COUNT` builds, checks and preflights `COUNT`'s statements exactly as `COUNT` does, before the first
statement runs, whether or not the window is used, since fallback 5 can only be known after the content statement
(`vendor/40` R-VND-26): a refused treat site is `MQ4016` before any statement.

*The hidden column.* The window is selected as `mq_0total`, following `mq_0id` (D-154), outside D-146's
`mq_<property>` space. It is added to the page statement (or step 1's key query) after `buildQuery`, so after the
customizer, whose `multiselect` can't drop it, and after `core` adds `mq_0id`, and before the preflight, so under
treated nodes the statement R-VND-26 checks and runs is the one carrying the window; fallbacks 1–4 are decided there.
It is read by alias, never by position, and never reaches `fields()`, `Rows`, the mapper or a fetch plan.

*Logging.* Each fallback logs its reason at `DEBUG`, once per executor and definition (D-201), with the state held by the
executor: fallback 1 depends on the factory, and a `static final` query is shared between executors (INV-9). A query bound per request through `bind` alone is the same definition and logs once; a query re-sorted per call (`orderedBy`, as a Spring repository's `Sort` does) is a new `ModelQuery` and logs again.

Keyset pages carry no total (D-105) and take no `CountMode`. `page` already refuses row locks (R-EXE-14), so a window
never meets `FOR UPDATE`. `ONLY_COUNT`, `count(q)` and exports are unchanged.

## 3. `count`

**R-EXE-03** *(was R6)* `count` over a **grouped** query counts groups, not rows:
`select count(*) from (<grouped query>)`, built with Hibernate's `JpaCriteriaQuery#createCountQuery()` when
`model-query-hibernate` is present, as its `ProviderSupport#countQuery` (D-34), and run by the executor like any
other statement, so the configured timeout applies (R-EXE-11). If no provider is present or its `countQuery` returns
empty, the portable fallback counts rows client-side and logs one warning per count (INV-5). For an ordinary
grouped entity query this warning still applies with `groupedCount` switched off. When the provider supplies
a count query, switching it off deliberately counts the group rows client-side without a warning. A grouped query
over a **source that carries checks** takes the client-side path even when `model-query-hibernate` is present, with the
source's check columns selected beside the group keys: `createCountQuery()` moves the source's CTE into its derived
table, out of the checks' reach (RFC 0014 §3). It counts the group rows it reads, logs no warning — no provider
support could count these groups — and reads the checks off the first of them, so a too-deep tree is `MQ2701` and a
cyclic graph `MQ2702` (R-SRC-08). Zero groups leave the checks unread, as `list` is on an empty result. A grouped
query that **joins a source** (`api/17` R-SRC-22) takes the same client-side path with no warning: `createCountQuery()`
loses the joined CTE on 6.6 and on 7.4 with H2 (D-192). A grouped query over **any source root**, single or
chained, streams the validated groups without a missing-provider warning on every provider (D-299, D-307).
The recursive derived-read gate still applies before execution (D-269).

Client-side counts close the result stream after counting the validated rows. Per-row key checks, first-row
recursion checks and removal of the check-only row apply as for a stream. This internal read uses the profile's
streaming fetch size with provider support, without the user stream's transaction precondition or unset-fetch-size
warning (R-EXE-08). The driver may still buffer rows, including on PostgreSQL outside a transaction.

A grouped
query whose count of groups the `TreatRenderer` refuses as a `GROUPED_COUNT` statement (`vendor/40` R-VND-26) takes
the client-side path too, even when `model-query-hibernate` is present: its sites are checked as `GROUPED` instead
(`MQ4016` when refused there), its statement is preflighted as `GROUPED`, and each such count logs a warning with the
renderer's reason and no bound value (D-95, D-159). Hibernate's renderer refuses it over a `typeOf` group key on a
`JOINED` root without a physical discriminator, where `createCountQuery()` drops the subtype joins and reads one type
for every row, so the total would be silently wrong.

**R-EXE-04** *(was R7; amended by D-177)* `count` is not inflated by collection joins. After predicates are built, the
engine inspects `root.getJoins()` recursively and uses `count(distinct root)` only when a to-many join exists. A query
using `Filters.exists` instead of a join needs neither (`api/12` R-FLT-12), and neither does a filter through a to-many
join that nothing else in the statement keeps, which renders as a semi-join (R-EXE-16), so its `count` is
`count(root)` and equals `list`'s size. The distinct count stays for a customizer's to-many join and for the shapes
R-EXE-16 excludes. When a selected column is read through a to-many join, each joined row is a result, so `count`
counts rows and agrees with `list`; key-based paging refuses that shape (`engine/21` R-PAG-13).

A statement a customizer made `DISTINCT` is counted by its distinct rows where no key tells them apart (R-EXE-05).
Where R-EXE-05 finds that the selected key does tell them apart, each row is one root, so the two counts above stand.

**R-EXE-16** *(D-177, D-180, D-181)* **A filter-only to-many join renders as a semi-join.** When a statement's `where`
makes a to-many join that nothing else in the statement keeps, its terms that join or nest an `exists(...)` render inside
one correlated sub-query over a second root of the same entity, and the statement keeps its root terms and
`exists (select 1 from <entity> r2 <joins> where r2 = r and <terms>)`, so each root comes once however many of its
children match. It is R-WRT-10's rendering (`api/14`), which bulk writes already use:

```sql
select o.id, o.number from orders o
 where o.status = ?
   and exists (select 1 from orders o2 join order_items i on i.order_id = o2.id
                where o2.id = o.id and i.product_code = ?)
```

*(D-431)* The second root cannot match a missing first root. If either part reads a `RIGHT` join, admit
this split only when the whole `where` requires a root. Otherwise refuse with `MQ1326` before any statement.
Consider all clauses, including selection, ordering, grouping and `having`. Apply this to each actual split,
including a source or child. A direct sub-select or insert-select clause without the split needs no such proof.
R-WRT-10's updates, deletes and their chunk keys need none either. Only existing roots can be written.

Prove that at least one top-level term cannot be true without a root. For `and` one such arm suffices,
for `or` every arm must qualify, and `not` asks whether its argument can be false. Respect SQL UNKNOWN
and operators that include NULL. A typed comparison requiring a root column or its collection, a non-null
root id test or a positive path `exists` suffices. A column supplied by a `RIGHT` join or another root,
a custom predicate or an operator extension gives no such guarantee. For custom Criteria also check
`hasRightOrFullJoin` on both roots. Treat FULL like RIGHT. Without an answer use the joins visible to core.

- **When.** The statement reads an entity root, not a source (sources have no to-many join) and not a fetch plan's
  `through` child load, and has no treated node anywhere (`api/10` R-COL-35): a treat moved into a second-root
  sub-query is a site no `TreatRenderer` has been measured for. No selected column, order term, group key or fetch-plan
  key has made a to-many join, and the `having` makes none. If anything else keeps a to-many join, the statement renders
  as before: moving the `where`'s terms would test them on that join against some child of the second root instead of
  the row's own. A customizer's join is made after the decision and stays outside it. A join along an element
  collection is a to-many join like any other: a filter through `TAGS_TABLE`, on a basic element, a map's value or an
  embeddable element's attribute, renders as the semi-join, and a statement that selects, orders or groups by the
  element keeps the join, with R-EXE-04's count (D-249).
- **Decision.** A filter is a lambda, so which joins the `where` makes is learnt by rendering each top-level term
  alone into a scratch sub-query over a second root with a fresh `JoinContext`, of a throwaway statement, so nothing
  it binds reaches the statement (D-65); each entity join gets a stand-in root there under its key, so a to-one path
  below it makes no join on the statement's own node (D-403). The eligibility is read off those sub-queries' joins by attribute, whatever
  the join type, since an `or` joins `LEFT` in the scratch where the statement would reuse an `INNER` join. The `having` is checked the same
  way. The decision is made in `core` before the `where` renders, since a Criteria join cannot be removed once made.
- **Rendering.** The `where`'s top-level terms split as R-WRT-11 splits a key-first write's (D-181): a root term,
  one whose own scratch render makes no join and no `exists(...)` sub-query, stays on the statement, where an index on
  the root's table can narrow the outer scan; every other top-level term moves, not only those on the to-many join.
  A top-level `or` or `not(...)` is one term and moves whole, since a child term and a root term can sit under it, and
  two terms on the same join move together, so they must hold for the same child. `C(r) and exists (r2 = r and rest)`
  chooses the rows `exists (r2 = r and C and rest)` does, so the split changes no row. The sub-query rebuilds the joins
  with their types, so `or`, `not(...)` and a `LEFT` join's null-extended rows keep their meaning; a nested
  `exists(...)` correlates to the second root. Correlation is entity equality, not key columns, so a read needs no
  `primaryKey` and an embedded id compares whole. A to-one join only the `where` uses is made only in the sub-query,
  except below an entity join (`joinEntity`): the sub-query reads the statement's own entity join, so a to-one path
  below it is joined on the statement, once per join type, with the type it has there, and correlated into
  the sub-query. A row whose to-one is null, or whose `LEFT` entity join found nothing, reads NULL there as it does in a plain join. A to-one join
  adds no row, so counts keep their form.
  `having` renders on the statement with the root terms (D-26), and the `exists` follows the root terms. What the
  executor adds after the build (keyset bounds, `byKeys`, `one(q, key)`, `MODEL_BY_KEYS`, fetch rounds) is ANDed on
  the statement, outside the `exists`.
  Each value binds once (`api/12` R-FLT-09): the scratch render's parameters are dropped with it.
- **A sub-query of the filter's own** *(D-405)*. An `exists(...)` whose path starts below an entity join, and an
  `INNER` to-one below one that a nested sub-query, a sub-select's own terms or a correlated column reads, restrict
  that sub-query alone. The to-one is joined on the statement as `LEFT`, or shared, and correlated the same way, and
  the sub-query asks for its target with `ref is not null`, whatever form the target's id takes. An `exists` path with
  terms of its own is `exists (select 1 from <joined entity> j where ref is not null and j = copy and <inner>)`:
  `copy` is the statement's entity join, and `j` only gives the sub-query a `from`. An enabled Hibernate `@Filter` of
  the target hides it from the `exists` only where it hides it from a to-one join. A path declared `RIGHT` is read as
  `INNER`, or as any lifted path is when `outer.column(...)` lifts it (`api/12` R-FLT-27, D-406), as a `RIGHT` join on
  the statement would drop and add rows.
  A row whose to-one is null, or whose `LEFT` entity join found nothing, makes `exists` false and `notExists` true, in
  a semi-join or not. An `on(...)` condition stays in the join, so a target that fails it is absent too. An embeddable
  is there when its entity is. A to-many path below an entity join stays `MQ1911`.
- **Effects.** `list`, `stream` and pages return each root once; `count` is `count(root)` (R-EXE-04); `one(q)`,
  `one(q, key)` and `byKeys` take their strict paths; a grouped query's aggregates count each root once; a locked read
  runs (R-EXE-14), unless the query has an entity join, which is `MQ2211` whatever its filter reads. Every phase of a
  query renders the same way, so primary-key-first paging pages the rows `MODEL` returns.
- **Performance.** PostgreSQL ran the semi-join roughly 2–3.5x faster than the join or `select distinct`, MySQL 8.0
  1.4–3.6x slower, with duplicate weedout or a second root lookup, in single EXPLAINs of the RFC 0018 spike. Check the
  application's real plans and indexes; there is no switch back to the duplicating join (D-177).

**R-EXE-05** The count query drops `orderBy` and any selection the count does not need, and keeps every predicate and
join that can change the number of matching rows. A correlated scalar value used only in the select list adds
nothing to the count statement except row-changing joins its lifted columns need; an INNER lifted path stays.
A correlated value used in WHERE remains in the count, and lifted joins needed only inside OR/NOT are LEFT
(R-FLT-10, R-COL-31). A source's check sub-selects are never dropped: a count over a
source that carries checks selects them beside what it counts, on its own statement or on the group rows it counts
(R-SRC-08, RFC 0014 §3). *(D-185)* Its selection counts the root as `api/13` R-AGG-19 says: the row count,
`count(*)` on Hibernate, where the root is eligible, else `count(root.<id>)`; a source root counts `count(1)`.
*(D-154)* A count over an ungrouped entity-rooted statement with a treated node
(`api/10` R-COL-35) is not the content statement with its selection replaced, which loses the rows a select-only or
order-only treat narrows away: it is built fresh from the definition, with the `where` predicates and the path of
each column a model or order field reads (inside an `Expr`, a `@Computed` value or a window too, and a correlated
value's lifted outer columns), whole when it holds a join other than `LEFT`, up to its last to-many join *(D-407)*, and
otherwise up to its first treated node. So its row-changing joins are the content statement's, path by path and by type,
and it selects `count(root.<id>)` (`count(distinct root.<id>)` when a predicate's to-many join repeats a root, and
rows when a selected column is read through one, as R-EXE-04). A treated column that is only selected or ordered is
absent from it. The customizer runs on it as on `MODEL`. A grouped query keeps its count of groups. A direct `count(q)` on a query with an `orderBy` logs one `WARNING`
per definition (D-201), `<Model>: count(query) ignores the query's orderBy`; the count `page` runs for its total logs
nothing, since `page` uses the order (D-126). `count` refuses a locked query with `MQ2211` (R-EXE-14): a count returns
no row to lock. *(D-375, D-395)* A content statement a customizer made `DISTINCT` returns one row per
distinct selection, so a count of roots or joined rows is not its total. The total counts the distinct rows unless the
selected key makes every row distinct, which takes all of: a declared primary key (always selected, R-QRY-04) that the
customizer's selection keeps whole, over a source that is not non-unique (R-SRC-09); no key column that can be NULL, by
R-EXE-12's test or through a `RIGHT` or `FULL` join, and a source's key counts as one that can; one root; no selected
window; and no selected column read through a to-many join, one the customizer selected as a path included. The count
then keeps the statement's own selection, each repeated item once, and drops its order. It runs in the database through `ProviderSupport#countQuery`, and a row of NULLs counts. The statement itself runs, and
its rows are read and counted as grouped ones are (R-EXE-03), where the provider's copy would not count them: over a
source or a joined source, with a source's or a key join's checks (read off the rows, so an empty result leaves a
source's checks unread, as `list` does), with a treated node, or with a whole entity selected. Those counts log
nothing; without a provider count the same read logs one `WARNING` per count. A treated root's content statement is
checked and preflighted as `CONTENT`, and one `list` refuses with `MQ4016` is refused. A `DISTINCT` query that meets
every condition keeps the count above.

*(D-407)* **A built statement gains no join.** A count, a page or an export looks at a built statement's joins, and
resolves an order term or a key again, by the nodes the build read each path by. A path the build never read throws
`IllegalStateException`, an engine defect, instead of joining: the statement was already checked, and the join could
drop or repeat its rows. A column that only an empty `in(...)` or `notIn(...)` names (`api/12` R-FLT-02) is read through
no join, so it repeats no row. The same holds for every other statement the engine runs: a child's, a value or map
load's, a source's body and a write's.

An unread to-one `LEFT` join stays in the Criteria statement of the count and is omitted from the SQL by the provider; an `INNER` one stays (D-315).

## 4. Limits and validation

**R-EXE-06** *(was R9)* `limit == 0` returns an empty result without querying. `pageSize <= 0` throws `MQ2001`. A
negative offset throws `MQ2002`. A negative `Limit` throws `MQ2001`. `ExportOptions.pageSize` follows the same rule.

## 5. `stream`

**R-EXE-07** *(was R10)* The only streaming API is `stream(q, limit, Function<Stream<M>, R> body)`. The engine opens the
stream, passes it to `body`, and closes it in a `finally` block. No method returns an open `Stream`, so a caller cannot
leak a JDBC result set (D-8). A fetch plan with a child, join plan or enricher runs once per page, and a stream has
none, so `stream` with one throws `MQ2605` before any statement (`api/15` R-FCH-09).

**R-EXE-08** Before execution the engine calls `checkStreamingPreconditions(em)`, then asks the profile for the fetch
size with `VendorProfile.streamingFetchSize(requested)`, `requested` being `ModelQueryConfig.streamFetchSize()`
(default 500, `api/11` R-QRY-15), and has the factory's `ProviderSupport` open the stream with it,
`resultStream(query, size)` (`vendor/40` R-VND-12, D-108). On PostgreSQL, streaming outside a transaction fails fast
with `MQ2101` rather than silently buffering the whole result in the driver (`vendor/41`). With no `ProviderSupport`
the engine streams with `getResultStream()` and sets no fetch size, and the first `stream` on the factory logs a
`WARN` that the driver may buffer the whole result.

**R-EXE-09** An early exit from `body` — `findFirst`, a `break`, an exception — still closes the stream and releases the
connection. `stream` refuses a locked query with `MQ2211` (R-EXE-14): it holds a cursor across `body`.

**R-EXE-10** `stream` is for a single pass over a large result inside one transaction. For exporting millions of rows,
keyset `export` is the documented default, because it runs short queries per page instead of holding one result set open
(`engine/21`).

## 6. Timeouts

**R-EXE-11** A per-query timeout comes from `ModelQueryConfig` or `modelquery.query-timeout` and is applied through
`VendorProfile.applyTimeout`. The profile documents its granularity: `jakarta.persistence.query.timeout` becomes
`Statement.setQueryTimeout`, which has one-second granularity (`vendor/41`). `ModelQueryConfig.queryTimeout(Duration)`
must be positive (`MQ4003`) and applies to every statement the executor runs; unset means none. The executor reports a
statement its timeout cancelled as `QueryTimeoutException` on every supported Hibernate version, translating a
cancellation (SQLState `57014`, or the driver's `SQLTimeoutException`, unless its SQLState `HYT00` says a lock wait
expired) a provider reports as another `PersistenceException`. A `stream`, and a count that reads its rows, translates
it as the statement opens and while rows are pulled. Only the provider's own read is translated: an exception `body`
throws, a cancelled statement of its own included, reaches the caller as thrown.

## 7. Single-row reads

**R-EXE-12** `one(q)`, `first(q)` and `one(q, key)` read at most one model and return it as an `Optional`; each is
abstract and `@Incubating` on `ModelQueryExecutor` (D-123). A default built on `list` would run the fetch plan on the
extra row, so none is one (`delivery/61` R-REL-07).

- `one(q)` renders the statement `list` would, with a limit of 2. A second row throws `MQ2003`
  (`OrderView: one(query) found more than one row`) before any row is mapped or the fetch plan runs; the fetch plan
  then runs once, on the single row left, so an enricher never sees the extra row. `one` counts rows as `list`
  returns them: `list` does not deduplicate, so a to-many join no selected column reads can repeat the root row and
  give `MQ2003`, which after R-EXE-16 is a customizer's join or a shape R-EXE-16 excludes (R-EXE-04, `engine/21`
  R-PAG-02). The message then names the join and points at `Filters.exists`.
- `first(q)` renders with a limit of 1 and a stable order: `q`'s `orderBy`, then the primary key (or, for a grouped
  query, its group keys) wherever the `orderBy` does not already cover it. With no `orderBy`, that is the key
  ascending. An implicit column that can be NULL sorts `nullsLast` explicitly (`api/10` R-COL-12), since vendors place
  NULL differently (INV-6); a column that cannot (an `@Id`, a non-optional or a primitive attribute, with no outer
  join, embedded parent or `TREAT` above it) sorts plain ascending, so an index can satisfy `ORDER BY ... LIMIT 1`
  where the vendor renders `nullsLast` as a `CASE`. A join is outer when either the provider's join type or the
  statement's record for a joined source or entity join says LEFT. When the selection reads through a to-many join
  the key spans several rows, so the chosen row is not deterministic, as with offset paging (`engine/21` R-PAG-13
  refuses only key-based paging). A query with neither an `orderBy` nor a key throws `MQ2203` (`api/11` R-QRY-03) before any
  statement; a grouped query's key is its group keys, and one that only aggregates (no `groupBy`) has exactly one
  row, so it needs neither. Over a source whose rows no key tells apart, a non-unique one or an ungrouped `tree(...)`
  query without a primary key, `first` closes its order exactly as an offset page does (`api/17` R-SRC-09): the key,
  then every selected column, each plain ascending, so it is that page's first row and a NULL sorts where the vendor
  puts it. Elsewhere the implicit `nullsLast` stays while a page's closing key is plain ascending, so where that key
  holds a NULL and the vendor sorts NULLs first, `first` can differ from the first page's first row (D-395). A
  selected column that can't be ordered is `MQ2212` before any statement, and an unkeyed `tree(...)` query
  still needs an `orderBy`.
- `one(q, key)` adds `primary key = key` to `q`'s filter, converting each component as `whereKey` does
  (`api/14` R-WRT-08), and behaves as `one(q)`. A `q` that already filters on its key is accepted: the filters AND
  together, and contradictory ones give empty. A `null` key, a `null` component, or a composite key with the wrong
  number of components throws `IllegalArgumentException`. A query without a primary key throws `MQ2203`, before any
  statement: a keyless query has `K = Object`, and a grouped query keeps the builder's `K` but drops its key
  (`api/13` R-AGG-09), so in both any key compiles. A duplicate key is `MQ2213` (R-PAG-26), including a non-id model
  key matching two rows. A to-many join no selected column reads, which R-EXE-16 left in the statement, instead
  gives `MQ2003` with the join and `Filters.exists` hint above (D-160).
- `one(q)` and `one(q, key)` read at most one row, so neither renders an `ORDER BY`; each logs one `WARNING` per
  `ModelQuery` and call when `q` has an `orderBy`, `<Model>: one(query) ignores the query's orderBy` (`one(query,
  key)` for the keyed one). `first` uses the order and is unchanged (D-126).
- All three take fetch plans and customizers as `list` does. `primaryKeyFirst(...)` applies only past its offset
  threshold, so at offset 0 it has no effect. The SQL is `list`'s with a limit (and, for `first`, the order above),
  so `one` and `first` add no vendor surface.

**R-EXE-13** `byKeys(q, keys)` reads the models of many keys into an unmodifiable `Map<K, M>`; it is abstract and
`@Incubating` on `ModelQueryExecutor` (D-126, `delivery/61` R-REL-07).

- Each key is converted as `whereKey` converts it (`api/14` R-WRT-08) and ANDed with `q`'s filter, as `one(q, key)`
  does; a filter that excludes a key's row leaves that key out. The map iterates in the order of the keys' first
  occurrence, and a key with no row is absent.
- Checks run in this order, all before the empty-keys shortcut: `q` and `keys` non-null (`NullPointerException`);
  `MQ2203` for a query without a primary key, a grouped one included; then every key converted
  (`IllegalArgumentException` for a `null` key or component, a converter returning `null`, or a composite key with the
  wrong number of components). No keys gives an empty map and runs no SQL.
- The converted keys are spread over statements as `engine/21` R-PAG-07 step 2 spreads its keys (each chunk at most
  the largest power of two within `maxInListSize()` and `maxBindParameters()` less the statement's own binds, one
  bind per key component), without `primaryKeyFirstBatchSize`. Every statement is built in `Phase.MODEL` and renders no
  `ORDER BY`; `q`'s `orderBy` is ignored, with one `WARNING` per definition (D-201), `<Model>: byKeys(query, keys) ignores
  the query's orderBy; the map is in key order`.
- Every chunk is read, then checked, then mapped. A duplicate key is `MQ2213` (R-PAG-26), including a non-id model
  key matching two rows. A to-many join no selected column reads, which R-EXE-16 left in the statement, instead
  gives `MQ2003` (`<Model>: byKeys(query, keys) found more
  than one row for key <k>`, naming the join and `Filters.exists` as `one` does; D-160). A row
  whose key equals none of the requested values (a case-insensitive or padding collation, a `BigDecimal` scale) is
  `MQ2005`, naming the value. Neither lets `afterMap` or the fetch plan see a row.
- Rows are matched to keys by the converted attribute value (`api/10` R-COL-11). Every caller key whose value matched
  gets an entry, so keys converting to one value share one model; `afterMap` runs once per row (`api/11` R-QRY-05).
  The fetch plan runs once over every row, in key order (`api/15` R-FCH-05). Memory is the whole result.

**R-EXE-18** *(D-204, D-205, D-206, D-207, D-208, D-210, D-212, `@Incubating`)* **Keyed reads over key groups.**
`ModelQuery.Builder#keyGroups(KeyGroups<K, ?>)` makes `byKeys(q, keys)` and `one(q, key)` read their keys in rounds per
group, each round binding its group's values into the query's filter. The `KeyGroups` is the one a child load takes
(`api/15` R-FCH-18: its builder, its two endings, its terminal-call checks, `groupWhen` and the purity of `group` and
each `value`); a second `keyGroups` replaces the first. The params it binds count as bound at `build()` (`api/10`
R-COL-40), and `ModelQuery#keyGroups()` (`@EngineFacing`) hands it to the engine.

- **At `build()`**, before any statement: `MQ1708` when `keyType` isn't the primary key's type, naming both (`List` for a
  composite key, built by `KeyGroups.byComposite(group)` (D-212); a `primaryKey(...)` set after `keyGroups` is checked
  too, which in practice means replacing a primary key, as `keyGroups` before any `primaryKey` takes only a
  `KeyGroups<Object, ?>`, which is always this `MQ1708`), when the query has no primary key, when a param the groups
  bind is also bound by `bind` or read by nothing the query renders, and when `verifyMissing` binds nothing. Under
  a catch-all (`groupWhen` or `verifyMissing`, D-211) a group param may be read only bare on one side of a `GT`,
  `GTE`, `LT` or `LTE` `compare` against a column in the query's `where`, in one direction per param; any other read (`EQ`, `NE`, under `NOT` or `EXISTS`, in a sub-select, `having` or join
  filter, a select column, inside an expression) is `MQ1708`, naming the param. A param the query reads that neither
  `bind` nor the groups bind stays `MQ1512`.
- **Only keyed reads** (D-207). A query with key groups is read only by `byKeys` and `one(q, key)`, locked or not
  (R-EXE-14). Every other read of it is `MQ2215` at the call, before any statement, naming the call and the params the
  groups bind: `list`, `page(q, PageSpec, …)`, `page(q, KeysetSpec)`, `count`, `one(q)`, `first(q)`, `export`,
  `stream`, and the `returning` query of `updateReturning`, `deleteReturning`, `insertReturning` and `persist`. A
  builder without `keyGroups` serves those reads with explicit `bind`. There is no per-call override.
- **Copies keep the groups.** A `withLock`, `withFetch` or `orderedBy` copy keeps the key groups (`api/10` R-COL-40's
  engine-built queries), so a locked, re-planned or re-sorted copy still reads only by key, in rounds per group.
- **Before the first statement.** `byKeys` runs R-EXE-13's checks and its no-keys short cut first, so no keys call no
  group function. It then dedupes on the converted value (R-EXE-13, `api/14` R-WRT-08) and groups each distinct value
  by the **first** caller key that produced it: two caller keys that convert to one value but would group differently
  are read once, in that key's round, so `MQ2213` can't fire on them, and both get the one model. `group` runs once
  per distinct value and each `value` once per distinct group, all before the first round, so a refusal follows no
  statement: a `null` group is `MQ2607` naming the key, a `null` or mistyped value `MQ1502` naming the param and a key
  of its group, and either function's exception propagates unwrapped. The groups are in the first-seen order of their
  keys, the keys in first-seen order within a group.
- **Lock order** (D-210). A locked call with `Comparable` keys walks its distinct keys in sorted order (R-EXE-14) and
  forms its rounds of keys contiguous in that order that share one group: a new round starts whenever the group
  changes, so groups that interleave in key order take more rounds than one per group, each still split within
  R-EXE-13's limits and binding one group's values. Every round's keys lie above the previous round's, so concurrent callers lock
  in the same order across rounds, as an ungrouped call does. The `verifyMissing` re-read runs after every round and
  is the one exception: it locks rows found outside their group after higher keys are held, so overlapping locked calls
  can deadlock there and the database aborts one with `PessimisticLockException`; a re-read that finds no row locks
  nothing. `groupWhen`'s rule and its comparison are fed the per-group counts, not these rounds. With keys that are not
  `Comparable` a locked call runs per group, in caller order within a group, with no lock order, as an ungrouped call
  keeps caller order per chunk. An unlocked call runs per group.
- **Rounds.** Each group is split into R-EXE-13's chunks, whose size counts the statement's own binds, the group's
  params once each, within `maxInListSize()` and `maxBindParameters()`; each round renders `key IN (…)` and the
  query's filter with the group's values bound, so there is one statement text per definition and `IN` length. Each
  distinct value is in exactly one round. `MQ2213`, `MQ2003` and `MQ2005` apply per row as in R-EXE-13, the map stays
  in the keys' first-occurrence order, the fetch plan still runs once over every row, and the ignored-`orderBy`
  warning (D-201) is unchanged. There is no cap on the number of groups.
- **`groupWhen(rule, all)`** (D-208). After every group and value ran, and only when the grouped rounds, counted per
  group even under a lock (D-210), would outnumber R-EXE-13's ungrouped chunks for the same keys (never for one group
  or no keys), the engine calls
  `rule.group(keys, groups)` once per call, with the distinct values and groups. `true` runs per group; `false` runs the
  ungrouped chunks with `all`'s values bound and no re-read. The rule's exception propagates unwrapped, before any
  statement. Without `groupWhen` every call runs grouped.
- **`verifyMissing(all)`** (D-206). After a grouped call's rounds, the values that found no row are read again in
  R-EXE-13's chunks with `all`'s values bound, the statement text unchanged; rows found are returned as if their round
  had found them, and `MQ2608` is logged as a `WARNING` once per definition (D-201), naming it and a sample key, never a
  bound value (D-95). When every key finds a row it adds no statement. Under `assumeInRange()` a row outside its key's
  group may or may not be read, and with `groupWhen` which one depends on the branch a call takes.
- **`one(q, key)`** binds the key's group and runs one statement, R-EXE-12's: `group` and the group's `value`s run
  before it, with the same refusals, and `groupWhen`'s rule is never asked, since one key is one group. Under
  `verifyMissing`, a key whose group finds no row is read again with `all`'s values, a second statement only then,
  and a row found that way logs `MQ2608` as above; under `assumeInRange()` it is one statement and no re-read.
- The engine routes nothing, runs no round in parallel, and derives no group itself (D-205).

## 8. Locking reads

**R-EXE-14** A query can take a row lock (`api/11` R-QRY-17, D-127). The executor applies it only to the statement that
returns the model's rows, after creating it: never in the shared `create`, which also serves paging, `count`,
primary-key-first and the fetch plan. Every refusal in the table below runs before any statement executes, and before a
zero-limit short cut or `byKeys`' no-keys one, so a read that refuses a lock fails the same way whatever the limit or
keys are.

| Read | With a lock |
|---|---|
| `list(q, Limit)`, `first(q)` | locks every row returned |
| `one(q)` | locks the row returned; with `SKIP_LOCKED`, `MQ2211` |
| `one(q, key)`, `byKeys(q, keys)` | locks every row returned |
| `page(q, PageSpec, …)`, `page(q, KeysetSpec)`, `count`, `stream`, `export` | `MQ2211` |
| `persist(…, returning)` | `MQ1809` (it maps from the entity in memory, so a lock would be ignored) |

- **`one(q)` with `SKIP_LOCKED`** is refused: `one(q)` reads `LIMIT 2` to check uniqueness, and a locked second match
  would be invisible, so the `MQ2003` check would pass when it should fail (INV-5).
- **Paging** is refused: PostgreSQL also locks the rows `OFFSET` skips over, and under READ COMMITTED `ORDER BY` with a
  locking clause can return rows out of order, which breaks a keyset cursor's monotonicity; with `SKIP_LOCKED` a keyset
  cursor moves past locked rows for good, a silent skip (`engine/21`). **`stream` and export** hold a cursor across
  user code, and export also spans transactions.
- **A locked query whose built statement has any join** is `MQ2211`, because a projection loads no entities, so
  Hibernate renders a locking clause with no `OF` list (locking every table on PostgreSQL) or follows on to locking only
  loaded entities, which is nobody (`vendor/41`). The message suggests `Filters.exists(...)` instead; the check reads
  the built criteria statement's roots and their joins, a customizer's included, so it is pure JPA (INV-7).
  *(D-177)* A filter through a to-many join that renders as a semi-join (R-EXE-16) leaves the statement no join, and
  neither does a filter-only to-one join rendered beside it in the sub-query, so such a locked read runs; the
  sub-query's tables are not locked on PostgreSQL or MySQL.
  A path a customizer navigates past the root (`root.get("customer").get("name")`) is an implicit join that no join
  list reports, so it is not refused, and the joined rows are locked too: on a locked query a customizer should name
  only the root's own columns (known limitation, M18 gate).
- **A root entity mapped to more than one table** (`tablesOf`, `vendor/40` R-VND-13: `JOINED` inheritance, a secondary
  table) is `MQ4010`, because only the root table would be locked.
- **A locked read needs an active transaction** (`em.isJoinedToTransaction()`), else `MQ2102`: the provider would throw
  `TransactionRequiredException` at the locked statement anyway, and `MQ2102` gives one library code, checked before any
  statement runs. **`SKIP_LOCKED` on `one(q, key)` and `byKeys`** means a key absent from the result is absent,
  filtered out, or locked; `byKeys` orders each chunk's statement by primary key and, when the query is locked and the keys
  are `Comparable`, sorts the distinct keys before chunking, so concurrent callers lock in the same order across
  chunks; non-`Comparable` keys lock in caller order per chunk.
- **Key groups** (R-EXE-18). A locked `byKeys` and `one(q, key)` over a query with key groups keep the groups, a
  `withLock` copy's included: `byKeys` with `Comparable` keys runs rounds of sorted keys that share a group, a new round
  at each change of group, so every round's keys lie above the last's and the lock order is the ungrouped one; only
  the `verifyMissing` re-read locks after higher keys are held (R-EXE-18, D-210). The grouped query's other reads are
  `MQ2215`, which runs before this section's refusals.
- **`LIMIT` with a lock on PostgreSQL** (READ COMMITTED): after a `WAIT`, a locked row is re-checked and dropped if it
  no longer matches, after `LIMIT` was applied. So `list(q, Limit)` can return fewer rows, `first` can return empty
  while another matching row exists, and `one(q)`'s `LIMIT 2` can miss a second match (`MQ2003` not raised). MySQL
  keeps scanning. Queue claims should use `SKIP_LOCKED`.
- **Database refusals pass through unchanged**: `PessimisticLockException` (a `NO_WAIT` conflict or a deadlock),
  `LockTimeoutException`, and `QueryTimeoutException` (the factory's `queryTimeout`, R-EXE-11, still bounds the
  statement, lock wait included). On PostgreSQL any of these aborts the whole transaction.
- **Fetch-plan statements carry no lock** (R-FCH-*): the plan's children, join plans and enrichers run their own
  statements, which lock nothing.

## 9. Returning writes

This section adds no `R-EXE-*` of its own: it places `api/14` R-WRT-50 in this file's seam, so the engine's rules are
read with it. `updateReturning`, `deleteReturning` and `insertReturning` run the write through the same seam every
other write uses — the
one holding the finished statement with its parameters bound, its timeout set (`R-EXE-11`) and its assignments, version
clause and filters in it — and hand that statement to the provider instead of calling `executeUpdate()`
(`vendor/40` R-VND-17). So `Expr.value` binds, converters, enums and the key-first decision of `api/14` R-WRT-11 reach a
returning write unchanged, and a chunked write concatenates its chunks' rows. The engine reads no rows and holds none
of its own: the provider returns one `Object[]` per changed row, which the executor maps into the `ModelQuery`'s model.

Before that seam, at method entry and before any statement, the executor refuses a factory that cannot return the rows:
`VendorProfile#returning(WriteStatement)` empty for the statement kind, no `ProviderSupport#returning()`, or
`ReturningSupport.rendered` false (a multi-table root, a Hibernate line whose calls moved). It is `MQ4011`, naming the
provider, the vendor and the statement kind, as `MQ4010` refuses a lock (`R-EXE-14`). An entity-mode write and
`commitEachChunk()` are `MQ1809` (`api/14` R-WRT-50); an insert has no entity-mode form, so only `commitEachChunk()`
arises there.

An arbiter predicate or an `onConstraint(name)` (`api/14` R-WRT-52) reaches the provider through the same seam. At
method entry, before any statement, the executor checks the profile fact the clause stands on —
`conflictArbiterPredicate()` or `conflictOnConstraint()` (`vendor/40` R-VND-14) — and refuses with `MQ1804` where it is
false. The provider then splices the rendered predicate after the translated upsert's conflict target, refusing with
`MQ4011` before execution unless it finds that anchor exactly once (INV-5); the two rewrites, the arbiter and a
returning clause, compose into one statement.

## 10. Acceptance criteria

| ID | Criterion |
|---|---|
| AC-EXE-01 | `Limit.of(0)` and `pageSize + 1` probing are observable in the SQL snapshot; no query runs for a zero limit (R-EXE-01, R-EXE-06). |
| AC-EXE-02 | `NO_COUNT` reports `hasNext` correctly on an exact multiple of the page size (R-EXE-02). |
| AC-EXE-03 | `count` over a grouped query equals the number of groups, with and without `model-query-hibernate`, and client-side when the treat renderer refuses its `GROUPED_COUNT` site, as Hibernate's does for a `typeOf` group key on `JOINED` without a discriminator, whose sites are then checked as `GROUPED` (`MQ4016` when refused there) (R-EXE-03, D-159). |
| AC-EXE-04 | `count` over a query with a to-many join equals the number of distinct roots: by `count(distinct root)` for a customizer's join, and by the semi-join's `count(root)` for a filter-only one (R-EXE-04, R-EXE-16). |
| AC-EXE-10 | `count` over a query selecting a column through a to-many join equals the number of rows `list` returns (R-EXE-04). |
| AC-EXE-05 | `pageSize <= 0` throws `MQ2001`; a negative offset throws `MQ2002` (R-EXE-06). |
| AC-EXE-06 | Streaming 20 000 rows keeps heap bounded; the assertion fails if the engine buffers (R-EXE-07). |
| AC-EXE-07 | An early exit from `body` releases the connection, checked against the pool's active count (R-EXE-09). |
| AC-EXE-08 | PostgreSQL streaming without a transaction throws `MQ2101` before executing (R-EXE-08). |
| AC-EXE-09 | A slow query, a grouped count and a stream are cancelled by the configured timeout as `QueryTimeoutException` on every Tier-1 vendor and both lines; a stream cancelled while its rows are pulled is one too and closes, and an exception the caller's code throws is not translated (R-EXE-11). |
| AC-EXE-11 | `one` reads at a limit of 2 and returns the single row or empty; a second row throws `MQ2003` before an enricher or `afterMap` sees it, and through a to-many join a customizer made, which no selected column reads, the message names the join and `Filters.exists` (R-EXE-12). |
| AC-EXE-12 | `first` orders by `orderBy`, then the key with explicit `nullsLast`: on a nullable non-id `@PrimaryKey` it returns the same row on every Tier-1 vendor; a grouped `first` orders by its group keys; a query with neither an `orderBy` nor a key throws `MQ2203`, an aggregate-only query excepted (R-EXE-12). |
| AC-EXE-13 | `one(q, key)` ANDs the converted key with `q`'s filter, and contradictory filters give empty; a `null` key or component, or a wrong component count, throws `IllegalArgumentException`; a keyless or grouped query throws `MQ2203`; a second row through a to-many join a customizer made is `MQ2003` naming the join and `Filters.exists` (R-EXE-12). |
| AC-EXE-14 | `byKeys` returns the map in first-occurrence key order with missing keys absent and duplicates read once, for single and composite keys; more keys than the vendor's limits give several statements and one fetch-plan run, and a configured `primaryKeyFirstBatchSize` does not change the chunks; no keys run no SQL; the `orderBy` is ignored with one `WARNING` and no `ORDER BY`; a duplicate key is `MQ2213`, or `MQ2003` with the `Filters.exists` hint for a to-many join a customizer made; a keyless query is `MQ2203`, with empty keys too; two keys converting to one value are both present with `afterMap` run once; a `MODEL`-phase customizer applies; a case-insensitive string key on MySQL and SQL Server whose row matches no requested value is `MQ2005` (R-EXE-13). |
| AC-EXE-15 | `count(q)`, `one(q)` and `one(q, key)` on an ordered query each log one `WARNING` per `ModelQuery`; the `one` statements render no `ORDER BY`; `page`'s count and `first` log nothing (R-EXE-05, R-EXE-12). |
| AC-EXE-16 | Each read in R-EXE-14's table locks or refuses as stated, before any SQL: `list`, `list(q, Limit)`, `first`, `one(q)`, `one(q, key)` and `byKeys` lock; `page`, `count`, `stream` and `export` refuse with `MQ2211`, as does a joined query and `one(q)` with `SKIP_LOCKED`; `MQ2102` outside a transaction; fetch-plan statements carry no lock and `byKeys` chunks are ordered by key (R-EXE-14). |
| AC-EXE-17 | (TCK, PostgreSQL and MySQL, two connections) a second `first` with `WAIT` blocks until the first commits; with `SKIP_LOCKED` it returns the next row; with `NO_WAIT` it throws `PessimisticLockException` or `LockTimeoutException`, as recorded per vendor (R-EXE-14). |
| AC-EXE-18 | The inline total equals `COUNT`'s on flat, grouped, `HAVING` and primary-key-first pages, both lines, Tier 1, one statement each (R-EXE-15). |
| AC-EXE-19 | Past the end, `COUNT`'s statement runs and the total is exact; a refused treat site is `MQ4016` before any statement (R-EXE-15). |
| AC-EXE-20 | Fallbacks 1–4, a customizer's `distinct()` included, run `COUNT`'s statements and log their reason once per executor and query (R-EXE-15). |
| AC-EXE-21 | Without `model-query-hibernate`, `INLINE_COUNT` runs `COUNT`'s statements and returns the same `Slice` (R-EXE-15, R-VND-27). |
| AC-EXE-22 | Over a filter-only to-many join, on both lines and Tier 1, with a single and an embedded id: `list` and offset pages return each root once, `count` equals `list`'s size, a page's total matches its rows, `one` returns the single root, and a locked `list` and `one` run; the SQL holds one `exists` and no join outside it (R-EXE-16, R-EXE-04, R-EXE-14). |
| AC-EXE-23 | An `or` mixing a child term and a root term, two terms on the same child, a `not(...)` around a child term and a nested `exists(...)` return the rows `Filters.exists` with the same predicate returns, with no outer join; a statement that also selects through the to-many join renders the join and returns as before (R-EXE-16). |
| AC-EXE-24 | A grouped query's `sum` over a root column with a filter-only to-many join equals the sum over distinct roots (R-EXE-16, R-EXE-04). |
| AC-EXE-25 | `byKeys` with `verifyMissing` returns the same map as ungrouped `byKeys`, in key order, including a row outside its key's range, with one round per group, split within a group by the bind limits, then one re-read; when every key finds a row no re-read runs; with `assumeInRange()` it returns that map when every row lies in its key's range; no keys run no SQL (R-EXE-18). |
| AC-EXE-26 | `one(q, key)` binds the key's group in one statement, and under `verifyMissing` re-reads with the catch-all only when its group finds no row; locked `byKeys` and `one(q, key)` keep the groups through `withLock`, `withFetch` and `orderedBy` copies; a locked `byKeys` over groups that interleave in key order runs one round per run of sorted keys sharing a group, each round's keys above the last's, and an unlocked one a round per group (D-210); `list`, `page`, keyset `page`, `count`, `one(q)`, `first(q)`, `export`, `stream` and the `returning` query of `updateReturning`, `deleteReturning`, `insertReturning` and `persist` are `MQ2215` before any statement (R-EXE-18, R-EXE-14). |
| AC-EXE-27 | `MQ1708` at `build()` for a key-type mismatch, a query without a primary key, a param bound by both `bind` and the groups, an unread group param, `verifyMissing` with no `bind`, and under `verifyMissing` a group param read as `EQ`, `NE`, under `NOT`, inside an expression or bounding both ways (D-211; with `assumeInRange()` and no `groupWhen` an `EQ` read passes); a param no group binds stays `MQ1512` (R-EXE-18, R-COL-40). |
| AC-EXE-28 | Two caller keys converting to one value but grouping differently are read once, grouped by the first, with no `MQ2213` (R-EXE-18). |
| AC-EXE-29 | With `groupWhen`, `byKeys` whose rule returns `false` runs R-EXE-13's chunks with `all`'s values bound and no re-read, and one whose rule returns `true` runs per group, with the same map on both branches when rows lie in their group; the rule isn't called for one group, for keys whose ungrouped chunks equal the grouped rounds, or for no keys; a `null` group value is `MQ1502` and the rule's exception propagates unwrapped, both before any statement; `MQ1708` at `build()` for an `EQ`-read group param; at the `KeyGroups` terminal call, `MQ1502` for a `null` or mistyped catch-all value and `MQ1708` for `verifyMissing(all)` unequal to `groupWhen`'s `all`; `minKeysPerGroup(0)` and `maxGroups(0)` throw `IllegalArgumentException` (R-EXE-18, `api/15` R-FCH-18). |
| AC-EXE-30 | A filter through an element collection, on a basic element, a converted one, an embeddable element's attribute, a map's value and an embeddable map value's attribute, alone or in an `or` with a root term, renders one `exists` and no outer join, and `list` and `count` return each root once though it holds a matching element twice; `exists(TAGS_TABLE, …)`, a bare `exists(TAGS_TABLE)` and `notExists` over the generated constant return the roots with such elements; a statement selecting `ColumnField.element(...)` keeps the join, a row per element, and `count` counts them; an element column on a join of embeddables is `MQ1002`; keyset paging and an offset export ordered by an element column are `MQ2204` (R-PAG-13) (R-EXE-16, R-EXE-04, D-249, D-258). Tested by `ElementFilterTest.ac_exe_30_*` and `ElementColumnTest.ac_exe_30_*`. |
| AC-EXE-31 | The count of a query selecting a column through a to-one `LEFT` path renders no join to the target, the key step of a primary-key-first page renders none and its row step renders the `LEFT` join, and the count keeps an `INNER` to-one join, on every Tier-1 target; the test fails if a provider renders the unread join (R-EXE-05, R-QRY-09, D-315). Tested by `UnreadToOneJoinTest.ac_exe_31_*`. |
| AC-EXE-32 | For a query a customizer made `DISTINCT`, on both lines and Tier 1, `count` equals `list`'s size, and each `CountMode`'s total and `hasNext` match it, past the end included: without a key, with NULL rows, with a key that can be NULL or that a `RIGHT` join nulls, with a second root, with a column read through a to-many join beside the key, by a window included, with a customizer's to-many join and no key, with a customizer's selection that drops the key or adds unnamed, repeated (in any place), embedded or entity values, over a source, a non-unique source and a joined source, beside a key-join check (a duplicate is `MQ2213`, on an empty result too), and on a treated root, preflighted as `CONTENT`; without a provider count it reads the rows with one `WARNING`; a query whose selected key makes every row distinct keeps its count statement (R-EXE-05, R-EXE-04, R-EXE-15, D-375, D-395). Tested by `DistinctCountTest`, `TreatStatementsTest`, `KeyJoinExecutionTest` and `CountPagePortabilityTest`, `ac_exe_32_*`. |
| AC-EXE-33 | Over an overlapping union and a plain `recursive(...)` walk that meets a node twice, `first` returns the offset page's first row by the same `ORDER BY`, a NULL in the key or a closing column included; an unkeyed `tree(...)` query closes its `orderBy` the same way and without one is `MQ2203`; a column that can't be ordered is `MQ2212` naming `first(query)`, before any statement (R-EXE-12, R-SRC-09, D-389). Tested by `SetOperationExecutionTest` and `RecursiveSourceExecutionTest`, `ac_exe_33_*` and `ac_src_20_*`. |
| AC-EXE-34 | A filter on a to-one path below an entity join, an entity join anchored on that path included, leaves the entity-join node with exactly that one join and the statement with no second join of it (R-EXE-16, D-403). |
| AC-EXE-35 | A filter-only to-many `where` that also reads a to-one path below an entity join returns the rows native SQL with both joins written out returns, on every Tier-1 vendor and both Hibernate lines: over a `LEFT` and an `INNER` entity join, one with no match, a null to-one, a two-level path, a path declared `INNER` in and outside `or`, an entity join anchored below another, a to-one also selected or ordered by, a join filter on it, `not(...)`, and a nested sub-query that reads it through a `LEFT` join or an outer column (an `INNER` one is AC-EXE-36). `list`, `first`, `one`, `byKeys`, `stream`, `count`, every `CountMode`, offset, keyset (both ways) and primary-key-first pages, each export, a grouped sum and count, and a correlated child's correlation, own `where` and `firstPerParent` return those rows; the count stays `count(*)` with no `distinct`, in one statement inline; a locked read is `MQ2211` with and without the path (R-EXE-16, R-EXE-04, R-EXE-14, `api/15` R-FCH-25, D-404). Tested by `EntityJoinSemiJoinTest.ac_exe_35_*`. |
| AC-EXE-36 | An `exists(path)` that starts below an entity join, and a nested sub-query, a sub-select's own terms or a correlated column that reads an `INNER` to-one below one, return the rows native SQL returns, on every Tier-1 vendor and both Hibernate lines: under `exists`, `notExists`, `not(...)` and `or`, beside a to-many term (a semi-join) and without one, over a `LEFT` and an `INNER` entity join and one with no match, with inner filters, an `on(...)` condition, a path declared `RIGHT`, lifted or not, a target with a single, embedded, `@IdClass` or derived id or behind a `@JoinTable`, a filter on an embeddable of the target, an enabled Hibernate `@Filter` of the target or the copy, a two-level path, an `exists` nested on it, an entity join anchored below the copy, an embeddable with and without filters on it, and the same to-one selected, ordered by or filtered outside, in either term order. `list`, `first`, `one`, `byKeys`, `stream`, `count`, every `CountMode`, offset, keyset (both ways) and primary-key-first pages, each export, a grouped sum and count, and a correlated child's correlation, own `where` and `firstPerParent`, by rounds and by the per-parent reference, return those rows. A to-many path below an entity join stays `MQ1911`, a treated path `MQ4016`, and a path across a `joinFilter` join, or an `INNER` path that is the filtered `LEFT` one, `MQ1912` (R-EXE-16, `api/12` R-FLT-11, `api/15` R-FCH-25, D-405). Tested by `ac_exe_36_*` of `EntityJoinSemiJoinTest`, `EntityJoinTargetIdTest` and `JoinedTreatShapesTest`. |
| AC-EXE-37 | A built statement gains no join: `list`, `first`, `one`, `byKeys`, `stream`, `count`, every `CountMode`, offset, keyset and primary-key-first pages and each export leave the joins it was built with, for an `INNER`, `LEFT` or `RIGHT` to-one and a to-many that an empty `in` or `notIn` in a `CASE`, an `or` or a lift reads, from the root and below an entity join, and return the rows native SQL returns, on every Tier-1 vendor and both Hibernate lines. A new join or treat after the build throws `IllegalStateException` naming the path and the statement, in a write's statements, a child's, a value or map load's and a source body too (R-EXE-05, D-407). |
| AC-EXE-38 | The count of a treated root makes the row-changing joins of its content statement, path by path and by type, and counts `list`'s rows: over every pair of a plain column, a lift, an `or`, a `CASE`, an empty `in`, a to-many and an order term on one path, of each join type, from the root and below a treat of it, filtered or not, and with a customizer that joins. A `LEFT` to-many join below a treat, selected or ordered, counts as `list` returns on each inheritance strategy, alone and in each counting page mode, and is `MQ4016` before any statement over a hierarchy the renderer refuses, as `list` is. So is one, or an `INNER` to-one join, through a foreign key another subtype maps too, in an embeddable or not, or through an attribute that two deeper subtypes declare; through an unshared one it counts. Through a one-to-one without a foreign key of its own that two subtypes declare, and through an embeddable's unshared component, `list`, filters, a source body and every count return native SQL's rows; what a row of another type could show in below an embeddable, or in an attribute of a deeper subtype, is `MQ4016` for each of them. A step that only Hibernate 6.6 resolves, on a subtype of the declared type, counts as `list` returns, and one that no type has is `MQ1002`. The same holds for the shapes of `LiftedRightPathTest` and the root-id counts of AC-COL-52 (R-EXE-05, `api/10` R-COL-35, D-407). |

**AC-EXE-03.** A grouped count with a checked key join raises `MQ2213` even when `HAVING` erases the sole group
(R-SRC-27). With a joined source, separate and inline-requested totals stream the checked groups (AC-SRC-52).
An ordinary grouped entity count warns once when the provider inherits the empty `countQuery` default or when
no provider is present, even with `groupedCount` switched off in either case. With a capable provider, check
the SQL count with the switch on and a silent client-side count of the same groups with it off. A source root
stays silent.
Run `KeyJoinExecutionTest.ac_exe_03_*`, `KeyJoinExecutionTest.ac_src_52_*`, `ExecutionTest.ac_exe_03_*` and
the JPA module's `InlineCountTest.ac_exe_03_*`.

**AC-EXE-04.** The statement check is separate from the payload's distinct-root count. A duplicate target key
raises `MQ2213` even when the customizer's to-many join uses distinct-root counting (R-SRC-27).
Run `KeyJoinExecutionTest.ac_exe_04_*`.

**AC-EXE-18.** An inline total with a checked key join preserves unmatched LEFT source rows, generated CTE keys
and a customizer's projection alias. A checked total raises `MQ2213` even on an empty page (R-SRC-27).
Run `KeyJoinExecutionTest.ac_exe_18_*` and `ac_src_73_count_checks_an_unreachable_duplicate_on_an_empty_statement`.
