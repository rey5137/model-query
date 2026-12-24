# 21 — Paging and Export

**Covers:** offset paging, keyset paging, primary-key-first deep paging, the export loop, and grouped export.
**Read when:** changing anything that decides which rows a page contains. Every rule here exists because a naive paging
loop loses or duplicates rows without raising an error.
**Owns:** `R-PAG-*`, `AC-PAG-*`. Keyset predicate rendering per vendor is `vendor/41` §5.

---

## 1. Stable order

**R-PAG-01** *(was R1)* **Offset export visits every row exactly once.** The engine always orders by a unique key: it
appends the primary-key columns as a tie-breaker to whatever order the caller gave. Without a stable order,
`LIMIT/OFFSET` pages overlap or skip rows, and no test that checks a single page catches it.

- **A non-unique source has no key to break ties with** (`api/17` R-SRC-09; a checked `tree(...)` is unique under
  R-SRC-13): two rows sharing a key and an order value could swap between the statements of page 1 and page 2, so one
  row would show twice and the other never show. Offset
  `page` over one therefore appends **every selected outer column**, ascending, after the
  definition's order and the key, counting an ordered column as selected (D-29). A selected column that can't be
  ordered — a LOB, a JSON type — is `MQ2212`, naming the column, before any statement; deselect it or make the source
  unique. Rows that compare equal under the vendor's ordering can't be told apart, so no row is visibly lost. `keyset()`
  and `primaryKeyFirst(...)` are refused on such a source instead (`MQ1901`, `MQ2212`). Known limits (M25 gate):
  orderability is judged by Java type, so an `@Lob String` fails at the database rather than as `MQ2212`; and the
  vendor's ordering is not the Java one for a MySQL `_ai_ci` collation or trailing-space padding, MySQL `TEXT` (sorted by
  its first `max_sort_length` bytes) and a `BigDecimal` of scale 1.0 against 1.00, so rows the vendor calls equal may
  still differ to the caller.
- **A checked tree uses the key tie-breaker.** Offset `page` over `tree(...)` orders by the definition's order plus
  the key only when the query has a primary key; it adds none of the non-unique source's every-column tie-breakers.
  Without one (a hand-built `ModelQuery.builder(root, mapper, source)` with no `.primaryKey(...)`), an ungrouped
  offset page orders by every selected column, as for a non-unique source, and refuses an unorderable selected
  column with `MQ2212` (the message points to declaring `.primaryKey(...)`). Keyset, primary-key-first,
  exports, `byKeys`, `one(q, key)` and fetch plans follow their usual rules, with the whole walk checked on every
  statement (`api/17` R-SRC-15). A plain `recursive(...)` source keeps the non-unique rules above.
- **Known limit: derived tree order values.** A subtree move changes every descendant's `@Depth` and may change
  other values derived by the walk. Under READ COMMITTED, offset or keyset walks ordered by those values can skip
  or repeat a whole subtree while every statement still sees a valid tree. The key remains the last tie-breaker,
  and `MQ2205` catches a repeat only on the very next page. Ordering by the node key alone is unaffected by moves
  within the walk; ordering by derived values requires a snapshot for stability. Moving a subtree into or out of
  the seeds' reach is a bulk insert or delete under INV-4's existing assumption. REPEATABLE READ or a snapshot around
  the call is the full guarantee, as for window-derived order values (`api/17` R-SRC-04).

**R-PAG-02** *(was R2)* **Export memory is bounded.** There is no global "seen ids" set. With a stable order,
duplicates can only appear at a page boundary, so the engine dedupes only against the previous page's keys (INV-4).
It drops a key repeated within one page only for a filter-only to-many join (R-PAG-26). Such a join, made by a
customizer or kept by a shape excluded from `engine/20` R-EXE-16, repeats its root's rows. Exporting each root once
matches `count` (`engine/20` R-EXE-04) whatever the page size. A filter's own to-many join renders as a semi-join
(R-EXE-16), so its pages come back full.

**R-PAG-03** *(was R3)* **Export fails loudly when the primary key isn't selected.** If `primaryKey` is set and a row's
key is `null`, the engine throws `MQ2201` naming the model unless R-PAG-05 refuses the NULL first with `MQ2202`.
Keyset export validates each row's cursor before extracting its identity. Primary-key columns are added to the selection
automatically, and keys are read from the `Row`, so this holds for classes and records alike (INV-5).

**R-PAG-13** **Key-based paging refuses a to-many selection.** When a selected column is read through a to-many join
(the join's attribute is a `PluralAttribute` in `jakarta.persistence.metamodel`), one primary key spans several rows:
the R-PAG-01 tie-breaker is no longer unique, R-PAG-02's boundary dedupe drops real rows, and a keyset cursor skips the
rest of the key's rows. Offset export of an ungrouped query, keyset paging and the primary-key-first phase therefore
throw `MQ2204` naming the model and the join, before the first query runs. A grouped export is exempt: its tie-breaker
is the SQL group-key tuple, unique even through a to-many join. Boundary checks use decoded keys (R-PAG-11). Ordering
keys count as selected (D-29), so ordering through a to-many join is refused too: its repeated rows need not be adjacent. A to-many join used only by predicates is unaffected; select from the
child side, or filter with `Filters.exists` (`api/12` R-FLT-12). `list`, `page` and `stream` still accept the shape, and
`count` counts its rows (`engine/20` R-EXE-04). A selected or ordered expression reads every column it is built from, so
one read through a to-many join is `MQ2204` and makes `count` count rows (`api/10` R-COL-17); one that only an empty
`in(...)` names is read through no join and is accepted (`engine/20` R-EXE-05, D-407). Offset paging refuses a
locked query with `MQ2211` (`engine/20` R-EXE-14): PostgreSQL locks the rows `OFFSET` skips, and a locking clause can
return ordered rows out of order.

## 2. Keyset paging

**R-PAG-04** *(was R4)* **Keyset paging doesn't skip ties.** The primary key is appended as the last keyset column, with
the direction of the last order column. Keyset without a primary key is a build-time error (`api/11` R-QRY-03). Every
order column is added to the selection, so the cursor can read its value from the `Row` even when the column is
filter-only or absent from the chosen `SelectSet`.

**R-PAG-05** *(was R5)* **Keyset paging doesn't truncate on NULL.** A NULL in a keyset column throws `MQ2202` by
default. With explicit `nullsFirst()`/`nullsLast()` (`api/10` R-COL-12), the keyset predicate adds the matching
`IS NULL` branches and the `ORDER BY` renders explicit null precedence, so every vendor sorts the same way.
`modelquery.keyset.null-keys=honour-null-precedence` (`ModelQueryConfig.keysetNullKeys`) makes that the default for a
migrating codebase (`integration/50`): a column without explicit precedence pages its NULLs where the profile's
`defaultAscendingNullOrdering()` puts them. A non-key column still throws `MQ2202` under `OTHER` with `UNKNOWN` ordering
(`api/10` R-COL-13, D-35). Under the default `fail`, the predicate of such a column keeps its `OR a IS NULL` branch
whatever ordering is reported, so a NULL is read and refused even where that ordering is wrong (D-30, D-35).
Only a proven non-null primary-key column can omit this branch. Proof requires a JPA id path (including an
`@EmbeddedId` or `@IdClass` component) without an outer join, optional to-one, embedded non-id parent or TREAT
above it. A RIGHT or FULL join anywhere in the statement rules out proof for every id, including an INNER
sibling's id. Check all roots for visible and provider-only joins on every build. Unknown provider support
prevents proof if a customizer or custom predicate ran (R-VND-36, D-306).
Source keys, primitive types and `optional=false` alone give no proof (D-298).

Every other primary-key column, ordered or appended, keeps the branch in both directions. A NULL in such a
column fails cursor validation with `MQ2202` under implicit precedence and `fail`. With explicit precedence
or `honour-null-precedence` it fails identity extraction with `MQ2201` (R-PAG-03, D-300).
Where the persistence provider is configured with a default null ordering
(`ProviderSupport.defaultNullPrecedence`), that ordering replaces the profile's in both directions (D-36). Nothing reports it without the provider's module
(`model-query-hibernate` for Hibernate's `hibernate.order_by.default_null_ordering`), so such an application adds that
module or gives its nullable keyset columns explicit precedence, which always renders its own sort key there
(`api/10` R-COL-12); the user guide says so, and resolution warns when it sees the setting without the module
(`vendor/40` R-VND-07).

**R-PAG-06** Keyset predicates are generated as an OR-expansion over the order columns; the shape and the NULL branches
are specified in `vendor/41` §5. Row-value comparison `(a,b) > (?,?)` is a possible later optimisation, not the default
(P-4).

**R-PAG-14** **Keyset export refuses a repeated page.** Each keyset page starts strictly after the last row of the page
before. A key can return if a bound cursor value compares unequal to the stored value (`Float` and `Double` keysets
are refused at build for this, `api/11` R-QRY-13), a row moves past the cursor between pages, or another row has
the same key and sorts after the cursor. The engine keeps only the previous page's keys between pages (INV-4).
If a key returns, the engine throws `MQ2205` naming the model before that page reaches `pageTransformer`.
The same causes can skip rows as well as repeat them, and a repeated tie group that fills a page would loop
forever. Within a page, R-PAG-26 applies.
A row that moves further than the next page is not caught. Keyset export guarantees exactly-once only for unique
keys whose keyset values do not change while it runs.

**R-PAG-16 — The keyset page's signatures.** `ModelQueryExecutor` gains
`<M> KeysetSlice<M> page(ModelQuery<E, ?, M> q, KeysetSpec keyset)`, `@Incubating`, whose arity keeps it apart from
`page(q, PageSpec, CountMode)`. `KeysetSpec` is a `core` final class built by `first(size)`, `last(size)`,
`after(cursor, size)` or `before(cursor, size)`. A null, blank or malformed cursor throws `MQ2208` when the spec is
built, so there is no nullable `of(...)`. `KeysetSlice<M>` must remain a final class to allow additional accessors
without changing its construction contract. A Java record is explicitly excluded. It has `content()`, `size()`,
`hasNext()`, `hasPrevious()`, `nextCursor()` and `previousCursor()`, and the two cursor accessors return an
`Optional<String>`, never `null`, with `hasNext() == nextCursor().isPresent()` and the same for previous, and
`of(content, size, previous, next)` is public for tests. The size range is `1..Integer.MAX_VALUE - 1`, because the
engine reads size + 1 rows; anything else reuses `MQ2001` (R-EXE-06). `page(q, KeysetSpec)` on a query without
`keyset()` (`api/11` R-QRY-03) throws `MQ2207` before any query runs. For per-row cursors, `KeysetSpec` adds
`@Incubating KeysetSpec withRowCursors()` and `KeysetSlice<M>` adds `@Incubating List<String> cursors()` (R-PAG-28).

**R-PAG-17 — A cursor is position only.** It carries the raw values (`Row.raw`, R-COL-11) of every keyset key — the
order columns plus the primary key appended as the tie-breaker (R-PAG-04) — of the boundary row, with no direction:
`nextCursor()` is built from the last content row and `previousCursor()` from the first, and `before` turns one
around itself (R-PAG-20). Each value is read through the column's `attributeType`, over a closed codec set: String,
Character, Boolean, the integral types and `BigInteger`; `BigDecimal` through `toString`/`new BigDecimal(String)`,
which keeps its scale; `UUID`; an enum by `name()`; `LocalDate`, `LocalTime`, `LocalDateTime`, `Instant`,
`OffsetDateTime`, `OffsetTime` and `ZonedDateTime` at nanosecond precision, keeping their offset or zone;
`java.util.Date`, `java.sql.Date`, `Time` and `Timestamp` by runtime class, `Timestamp` keeping its nanos; and
`byte[]`, which binds as a parameter like any other cursor value (R-FLT-08). Any other type — an `@Convert` value class or `Calendar` — throws `MQ2210` naming the column before any
query runs; Java serialization is never used. Under `hibernate.criteria.value_handling_mode=inline` every cursor
value binds as an explicit parameter: typed by its column's mapping where the provider's operand binder types the
column, else by its class for a `byte[]` or a mapping-independent value (R-FLT-21), else `MQ1502` naming the cursor
and the column before any statement, a keyset export's before its first page (R-FLT-08, D-177). The cursor's values are
readable by anyone who decodes it, filter-only order columns and internal primary keys included; that is documented, not
hidden, and non-breaking to change later because the format is not API (R-PAG-18).

**R-PAG-18 — A cursor's encoding.** A cursor is URL-safe base64 without padding over
`[version=1][fingerprint 8 bytes][key count][per value: kind byte (NULL or codec kind) + length-prefixed
bytes][CRC32C 4 bytes over all preceding bytes]`. Its length is capped at 8192 characters: decoding a longer input is
`MQ2208`, encoding a longer one is `MQ2210` naming the column. A decoder accepts every version it knows, and a format
change keeps the previous version decodable for one minor release. The format is not API; only the round trip is.
`MQ2208` also covers a null or blank cursor, one that is not base64, an unknown version, a bad checksum, a truncated
one, a value that fails to decode, and a NULL in a refusing or primary-key column; the message names the reason, never
echoes the whole cursor, and sends the caller back to `KeysetSpec.first`. *Amended by D-380:* a `BigDecimal` or
`BigInteger` with more than 1,000 digits, or a scale outside -1,000..1,000, is `MQ2208` in a cursor being decoded
(a decimal text over 2,100 bytes without being parsed) and `MQ2210` when one would be encoded, so no cursor is issued
that decoding would refuse.

**R-PAG-19 — A cursor's fingerprint.** The fingerprint is the first 8 bytes of SHA-256 over a canonical UTF-8 form of
the root entity class name and, per keyset key in order, its attribute path qualified by its treat chain (the subtype
entity class names along the path, root to column), `attributeType` name, direction and
resolved null precedence (FIRST, LAST or refusing). It excludes the filter, the model class and the selection: under
another filter the cursor gives a different window, never wrong rows, so the same order under another filter is
accepted. An untreated key's canonical form is unchanged, so existing cursors remain valid.
A key's attribute path never collides with a root attribute's (D-196): a parentless entity-join column's path is
`entity(<join>).<attr...>`, with to-one and treat segments below it inheriting the prefix
(`entity(manager).type.parent.name`); a joined-source column's is `source(<name>).<field>`; a root column's stays
unprefixed, since a root cannot be aliased. Filter-only index keys use the same form. This changes the fingerprint of a
cursor over an entity-join or joined-source column; those features are unreleased, so there is no shim.
A mismatch — another sort, treat, direction, precedence, entity or deployment — throws `MQ2209` before any query
runs. The fingerprint catches another order and the CRC32C catches truncation and typos; a deliberately rebuilt
cursor is accepted and only moves within rows the query allows, and nothing is signed.

**R-PAG-20 — `before` reads the page before the cursor.** It flips each key's direction and resolved null precedence
(FIRST↔LAST; a key that refuses NULL keeps its `OR IS NULL` branch, R-PAG-22), reads size + 1 rows nearest the cursor
in the flipped order, drops the furthest (the last row read) and reverses the rest, so the slice keeps the query's
order. It then drops keys repeated within the page (R-PAG-02, D-31) and runs the fetch plan on the final content in
query order (R-PAG-23); the look-ahead row's children are never loaded. A short `before` page is not topped up,
because that would be a second statement.

**R-PAG-21 — The keyset page's flags need no extra query.** `first` gives `hasPrevious() == false` and
`hasNext() == read > size`; `after` gives `hasPrevious() == true` and `hasNext() == read > size`; `before` gives
`hasPrevious() == read > size` and `hasNext() == true`. For `last`, `hasPrevious() == read > size` and
`hasNext() == false`. An empty page has both flags false and both cursors empty,
and the client restarts with `first`. A true flag reached through a cursor can lead to an empty page after deletes,
and a look-ahead row that repeats a key within the page, through a customizer's to-many join or one a shape
`engine/20` R-EXE-16 excludes keeps, can give a short page; it never skips a row. An `EXISTS`
probe for an exact `hasPrevious`, or a top-up of a short `before` page, is rejected: each is a second statement.

**R-PAG-22 — Null rules under `before`.** The default is R-PAG-05 unchanged: a NULL keyset column throws `MQ2202`,
checked on every row read, the look-ahead included. The same rows undergo primary-key validation after cursor
validation, including under explicit precedence or `honour-null-precedence` (D-298).
Under `before`, a proven non-null primary-key column renders bare even with explicit precedence. Its internal
precedence still flips (D-298). For other columns, the database default may render bare reversed because the
database flips it (`api/10` R-COL-13, D-35). Explicit precedence renders the
flipped precedence explicitly. A precedence resolved from `ProviderSupport.defaultNullPrecedence` (D-36) must render
reversed and explicit too, because the provider applies its default the same way in both directions, so `Keyset.Key`
records where its precedence came from. Always rendering explicit precedence is rejected: it loses the index on
MySQL.

**R-PAG-23 — The keyset page with grouped queries and fetch plans.** A grouped query is refused for keyset paging at
build with `MQ1402` (`api/13` R-AGG-10) and stays `Future`; a keyset page asked of one past that point hits `MQ2207`
(R-PAG-16). A fetch plan is allowed and runs on the page's content (`api/15` R-FCH-09). R-PAG-13 still holds: a
to-many selection is `MQ2204` before querying, while a to-many join used only in predicates is accepted: a filter's
renders as a semi-join (`engine/20` R-EXE-16), and a customizer's repeated roots are dropped within the page
(R-PAG-02). A keyset page always runs in one step, so R-PAG-15's `MQ2206`
applies and `MQ1307` covers its binds as it does for any keyset statement (R-PAG-07).

**R-PAG-24 — `MQ2205` covers the stateless page, and R-PAG-14's guarantee is restated.** If a row on a keyset page
has the primary key of the cursor used to request it, the engine throws `MQ2205` (INV-5). The cursor did not
round-trip, the boundary row moved, or another row has the same key. A stateless page cannot detect other rows
moving between requests. Exactly-once paging requires unique keys, a cursor that round-trips and stable keyset values.

**R-PAG-25** *(D-115)* **Ordering by an expression.**
- Offset pages, offset export (R-PAG-01, R-PAG-02), `primaryKeyFirst` (R-PAG-07, R-PAG-08) and grouped export over
  expression group keys (R-PAG-11) accept an expression key. The engine selects it (D-29) and its tie-breaker and
  dedupe are unchanged.
- Exactly-once holds while each row's expression value does not change during the run, as R-PAG-14 says of columns; a
  named function must be deterministic.
- `keyset()` refuses an expression key with `MQ1208` (`api/11` R-QRY-16).
- A key that binds a value relies on `api/10` R-COL-19 under grouping.
- Keyset paging refuses a locked query with `MQ2211` (`engine/20` R-EXE-14): a locking clause can return ordered rows
  out of order under READ COMMITTED, and `SKIP_LOCKED` moves the cursor past locked rows for good.

**R-PAG-26** *(D-154, D-160, D-279, D-369)* On every root, keyset `page()` compares adjacent row keys. Each ungrouped
offset or keyset export page checks every key against that page's set before the page transformer or sink runs.
Primary-key-first export checks the keys in step 1. A key-to-row map for `byKeys`, `one(q, key)` or a fetch plan's
parent rows also refuses a key seen twice. An identity duplicate is `MQ2213`, naming the model
and key, including a non-id model key matching two rows. When the built statement has a filter-only to-many join
(`filterOnlyToManyJoin(built).isPresent()`), repeats retain their existing deduplication (R-PAG-02, D-99) and are
exempt from the identity check. In that case `byKeys` and `one(q, key)` raise `MQ2003` with the join and
`Filters.exists` hint. Such a join is a customizer's or one a shape `engine/20` R-EXE-16 excludes keeps: a filter's
own renders as a semi-join, and the statement takes the strict path.
Child rows remain deduplicated per parent (R-FCH-04). The identity check applies only to parent rows.
`list()` and offset pages without fetch-plan work skip the identity check. Keyset `page()` can miss non-adjacent
duplicates. Offset export cannot distinguish a key seen on the previous page from a shifted row and does not
deliver it again. Keyset export raises `MQ2205` if a key from the previous page returns (R-PAG-14). Neither mode
tracks earlier pages. A view or an assigned id can duplicate a key as a `TABLE_PER_CLASS` hierarchy can.

The bounded-read row guard for a checked key join (R-SRC-27, D-275) also raises `MQ2213` when more than one
target row matches an anchor. The diagnostic names the join, the anchor values and the model key where declared.
Each grouped, offset and keyset export page carries the R-SRC-27 statement check before deduplication and delivery.
This includes both statements of a primary-key-first page. Export preflights those shapes before its first page.
The primary-key-first row statement is preflighted at its full batch size and each possible shorter size.
Keyset export preflights provider support for the cursor predicate with the largest bind count. Treat preflight
still examines each possible cursor NULL pattern (R-VND-26).

**R-PAG-27** *(D-154)* An offset `page()` with a total over a statement with a treated node logs one `WARNING`
`MQ2214` if it returns at least one row and more rows than `total - offset`. It returns the page unchanged. The
warning names the model, offset, rows and total, never a bound value (D-95), and fires once per definition: the
queries one builder builds through `bind` alone are one (`api/10` R-COL-40, D-201). The weak warning state belongs to the executor, never the query (INV-9), as the ignored-`orderBy`
warning does. It is logged, never thrown: a concurrent commit between count and content can cause it under READ
COMMITTED. The message names that cause and advises REPEATABLE READ or a snapshot around the call. An empty page
past the end, an early page whose rows fit the total, an uncounted page, keyset paging, export and `count(q)` alone
are unchecked. It cannot detect an overcount or a count and content that lose the same rows.

**R-PAG-28** *(D-330)* **Row cursors.** `withRowCursors()` returns a copy of the spec requesting one cursor per
content element. `cursors()` is unmodifiable and follows content order, including on a `before` page (R-PAG-20).
The engine encodes each retained root once, before mapping, from its raw keyset values including hidden order
columns. It uses the forward order's fingerprint and the boundary cursor codec (R-PAG-17..19). `MQ2210` applies
per row. The look-ahead row and repeats dropped under R-PAG-02 get no cursor.

Cursor `i` positions as the end cursor of a page ending at row `i`. On unchanged rows, `after` starts at the next
row and `before` ends at the previous row. R-PAG-21's flags and boundary cursors are unchanged. An empty page
returns an empty list. Without the option the list is empty and the engine encodes only the required boundaries.

**R-PAG-29** *(D-336)* **Last keyset page.** `@Incubating KeysetSpec.last(int size)` uses the size range of
`first`. Read up to `size + 1` rows in reverse order as for `before`, without a boundary predicate. Drop any
look-ahead row and restore query order (R-PAG-20..22). Encode the previous cursor and any requested row cursors
with the forward fingerprint, so both `before` and `after` accept them (R-PAG-19, R-PAG-28).
Document in the Javadoc that `last` adds `KeysetSpec.Direction.LAST` and exhaustive switches must cover it
(R-REL-07).

## 3. Primary-key-first deep paging

**R-PAG-07** *(was R12)* For a deep offset, step 1 selects only the primary keys in the query's order, and step 2
selects models `WHERE pk IN (...)`. The step-2 batch is `ModelQueryConfig.primaryKeyFirstBatchSize(...)`, or the
whole page when that is unset, clamped to `VendorProfile.maxInListSize()` keys and to `maxBindParameters()` less the
statement's own binds, rounded down to a power of two so a provider's IN-list padding stays within it (`vendor/41`,
D-32, D-80); a configured batch below the clamp is kept, and a batch over it is read in several statements. Step 2 is
built, sized and checked before step 1 and any count: a step 2 whose own binds plus one key's columns pass
`maxBindParameters()` is refused with `MQ1307` before any statement, in `page` and in `export` whose limit passes the offset threshold, since only then does it read a later page
through step 2 (D-82, D-138). A keyset page or
export page is refused up front with `MQ1307` when its own binds plus the worst cursor, k(k+1)/2 binds for k keyset keys,
exceed `maxBindParameters()` (`api/12` R-FLT-09, D-82). A fetch plan's child keys go in rounds of the same
clamp, without `primaryKeyFirstBatchSize` (`api/15` R-FCH-05).

**R-PAG-08** Step 2 re-applies the query's order, because `IN` does not preserve the key order. Predicates must be
identical in both steps; a `QueryCustomizer` that narrows only one phase is what `api/11` R-QRY-09 warns about, and
what R-PAG-15 refuses.

**R-PAG-15** **Primary-key-first refuses phases that disagree.** When a customizer narrows some phases but not others
(`api/11` R-QRY-09), step 1 pages rows step 2 does not return, or the reverse, and the offset an export shares between
one-step and two-step pages shifts at the switch, skipping rows. On a query with `primaryKeyFirst(...)` the phase check
of the first execution therefore throws `MQ2206` naming the model and the phases, before any query runs, whatever the
method and the offset, since the check belongs to the definition, not to a request's values. It passes only once the
phases agree, so every later execution throws too. Other queries keep the R-QRY-09 warning.

## 4. The export loop

One loop serves both modes:

```
cursor = start (offset 0, or empty keyset)
loop:
    rows = fetch(query + stable order + cursor predicate/offset, pageSize)
    fresh = rows
    if ungrouped:
        refuse duplicate primary keys (MQ2213) unless a filter-only to-many join repeats roots
        fresh = rows minus join repeats                # both modes (R-PAG-02)
    offset: fresh -= keys of the previous page         # rows shifted across the boundary
    keyset: a key of the previous page -> MQ2205       # R-PAG-14
    fresh = fetch plan run on fresh                    # children, join plans, enrichers (api/15 R-FCH-09)
    for item in pageTransformer(fresh): sink(item) until limit reached
    if rows.size < pageSize or limit reached: stop
    cursor = next(cursor, rows)                        # keyset: last row's key; offset: += rows.size
```

**R-PAG-09** `pageTransformer` receives whole pages so a caller can batch its own lookups; `sink` receives one item at
a time. Neither is called for an empty page. The loop's options are an `ExportOptions`, a final class built by
`defaults()` or `of(pageSize)` and narrowed by `withLimit`, so a new option is additive (D-88).

**R-PAG-10** The export returns the number of items passed to `sink`, which may differ from the number of rows read when
`pageTransformer` expands or filters. Export refuses a locked query with `MQ2211` (`engine/20` R-EXE-14): it spans
transactions and pages offset over skipped rows.

## 5. Grouped export

**R-PAG-11** *(was R18)* A grouped query has no per-row key, so R-PAG-01's primary-key tie-breaker is replaced by every
group-by column not already in the order — unique per group — and R-PAG-02's page-boundary dedupe compares group-key
tuples. Array values compare by content, including nested and primitive arrays, so a group shifted across a
page boundary is delivered once. Distinct SQL groups can decode to equal keys, for example through an attribute
converter. Export delivers both groups on one page. If a page boundary splits them, the second is indistinguishable
from a shifted group and is not delivered (D-390). R-PAG-03's primary-key check is skipped (`api/13` R-AGG-09).

**R-PAG-12** Grouped export is offset-mode only, because keyset paging is refused for grouped queries
(`api/13` R-AGG-10). An export whose order is not a prefix of "group keys plus appended remainder" is the only shape
that could overlap pages, and R-PAG-11 makes it unreachable.

## 6. Acceptance criteria

| ID | Criterion |
|---|---|
| AC-PAG-01 | Offset export over a table with duplicated sort keys yields every row exactly once (R-PAG-01). |
| AC-PAG-02 | Export heap stays bounded at 20 000 rows; no structure grows with the row count (R-PAG-02). |
| AC-PAG-03 | An export whose `SelectSet` omits the primary key still succeeds, because the engine added it (R-PAG-03). |
| AC-PAG-04 | A NULL primary key throws `MQ2201` naming the model unless R-PAG-05 raises `MQ2202` first (R-PAG-03). |
| AC-PAG-05 | Keyset export over ties yields every row exactly once (R-PAG-04). |
| AC-PAG-06 | Keyset ordering by a filter-only or unselected column works, because the engine selected it (R-PAG-04). |
| AC-PAG-07 | A NULL keyset column throws `MQ2202` by default; with explicit precedence, every ASC/DESC × FIRST/LAST × null/non-null combination is correct on every Tier-1 vendor (R-PAG-05). |
| AC-PAG-08 | Primary-key-first paging returns the same rows as plain offset paging, for single and composite keys (R-PAG-07). |
| AC-PAG-09 | A step-2 batch larger than the vendor's IN limit is split and stays correctly ordered; a step 2 over the bind limit is refused with `MQ1307` before any statement, by `page` with or without the count and by `export` with a limit past the offset threshold (R-PAG-07, R-PAG-08, D-138). |
| AC-PAG-10 | Grouped offset export visits every group as detailed below (R-PAG-11). |
| AC-PAG-11 | `export` returns the count passed to `sink`, not the count read, when `pageTransformer` filters (R-PAG-10). |
| AC-PAG-12 | Offset export of an ungrouped query, keyset paging and primary-key-first paging over a selection read through a to-many join throw `MQ2204` naming the join, without querying; the same export with the to-many join used only in a predicate succeeds, and so does a grouped export over it (R-PAG-13). |
| AC-PAG-13 | Keyset export refuses a key repeated from the previous page, as detailed below (R-PAG-14). |
| AC-PAG-14 | On a query with `primaryKeyFirst(...)` whose customizer narrows only some phases, `page` and `export` throw `MQ2206` before any query runs; the same customizer without `primaryKeyFirst(...)` only warns (R-PAG-15). |
| AC-PAG-15 | A first/after walk over ties spanning page boundaries, for a single and a composite primary key, visits every row once, in the offset page's order; an exact-size remainder gives `hasNext()` false (R-PAG-04, R-PAG-16, R-PAG-21). |
| AC-PAG-16 | `before` returns exactly the page before, in query order; the furthest look-ahead row is dropped; walking back reverses the forward walk; the first page has `hasPrevious()` false (R-PAG-20, R-PAG-21). |
| AC-PAG-17 | Every ASC/DESC × FIRST/LAST combination with NULLs at page edges pages once each way on every Tier-1 vendor; a default-precedence NULL throws `MQ2202`; a Hibernate `default_null_ordering` key reverses correctly under `before` (R-PAG-05, R-PAG-22). |
| AC-PAG-18 | Every supported type round-trips with no repeat or skip on ties (BigDecimal scale, Timestamp nanos, enum, UUID, `byte[]`, a `ColumnConverter` column); an unsupported type throws `MQ2210` without querying (R-PAG-17). |
| AC-PAG-19 | A changed character, a truncation, non-base64 input, an empty or null cursor, an unknown version or an oversized cursor throws `MQ2208` at `KeysetSpec`, and no other exception type (R-PAG-18). |
| AC-PAG-20 | A cursor from another sort, direction, precedence or entity throws `MQ2209` before querying; the same order under another filter is accepted (R-PAG-19). |
| AC-PAG-21 | `first` on an empty result returns empty content, both flags false and both cursors empty; so does `after` once its rows are deleted (R-PAG-21). |
| AC-PAG-22 | Before querying, a non-`keyset()` query throws `MQ2207`, a to-many selection `MQ2204`, a narrowing customizer with `primaryKeyFirst` `MQ2206`; a fetch plan loads children for the content only (R-PAG-16, R-PAG-23). |
| AC-PAG-23 | A page holding the cursor's own primary key throws `MQ2205`; repeats from a customizer's to-many join are dropped and no root is skipped, and a filter's semi-join pages the same roots (R-PAG-02, R-PAG-24, R-EXE-16). |
| AC-PAG-24 | A String primary key works on the keyset page, keyset export and primary-key-first paging: a first/after walk and its backward walk over a non-key order with tied keys visit every row once in the key-closed order, and export and primary-key-first hold the same rows as `list`, in that order, under a filter and an explicit non-key sort too (R-PAG-04, R-PAG-07, R-PAG-16, D-111). |
| AC-PAG-25 | An `@EmbeddedId` primary key works the same on the keyset page, keyset export and primary-key-first paging: a first/after walk and its backward walk over a non-key order with tied keys visit every row once in the order the composite key closes, and export and primary-key-first hold the same rows as `list`, in that order, filtered and explicitly sorted too (R-PAG-04, R-PAG-07, R-PAG-16, D-111). |
| AC-PAG-26 | Over a table with duplicated expression values: offset export ordered by an expression visits every row once; `primaryKeyFirst` returns the same rows in the same order as plain offset paging, single and composite keys; the step-2 batch split keeps the order (R-PAG-25, R-PAG-01, R-PAG-07, R-PAG-08). |
| AC-PAG-27 | A selected or ordered expression reading a column through a to-many join throws `MQ2204` for offset export, keyset and `primaryKeyFirst` before querying, and `count` equals `list`'s size for the same query (R-PAG-13). |
| AC-PAG-28 | A `byte[]` keyset cursor value is a bind parameter, never an inlined literal (R-FLT-08). Under `hibernate.criteria.value_handling_mode=inline` so is every cursor value, after and before, the comparison and each earlier key's equality, a composite primary key's included: typed by its column's mapping, while a provider with no operand binder binds a mapping-independent or `byte[]` value by its class and refuses any other with `MQ1502` before any statement, a keyset export before its first page; the pages are those of the default setting (R-PAG-17, D-177). |
| AC-PAG-29 | Treated keyset paging and cursor identity, as detailed below (R-PAG-19). |
| AC-PAG-30 | Treated offset paging and full export, as detailed below. |
| AC-PAG-31 | Duplicate row identities are refused by key-identified reads, as detailed below (R-PAG-26). |
| AC-PAG-32 | A treated offset page contradicting its total logs once and returns its rows (R-PAG-27). |
| AC-PAG-33 | A joined column whose attribute name equals a root attribute's has its own cursor identity: an entity-join column's path is `entity(<join>).<attr...>` (to-one and treat segments inherit it), a joined-source column's is `source(<name>).<field>`, a root column's is unprefixed; a cursor from the root column is `MQ2209` on the joined one, and the filter-only index key uses the same form, as AC-PAG-20 requires of any other order (R-PAG-19, D-196). Tests: `ac_pag_33_*`. |
| AC-PAG-34 | Keyset pages and exports reach and refuse nullable primary keys as detailed below. |
| AC-PAG-35 | The write key loop reaches and refuses a nullable primary key as detailed below. |
| AC-PAG-36 | `last(n)` matches the forward tail for single, composite and hidden keys. Cursors resume both ways. |
| AC-PAG-37 | Mutating returned bytes or dates leaves both specs at the same boundary, with timestamp nanos intact. |
| AC-PAG-38 | A `BigDecimal` or `BigInteger` at 1,000 digits or scale ±1,000 round-trips; past either bound, `1e1000000000` and `1e-1000000000` included, encoding is `MQ2210` and a forged cursor with a valid checksum is `MQ2208` (R-PAG-18). |

**AC-PAG-10.** Grouped offset export over 20 000 rows with duplicated order keys visits every group exactly once.
A shifted group, including one with a binary key, is delivered once. Two groups whose stored codes decode to one
value are both delivered as in `list` on one page. Across consecutive pages only the first is delivered.

**AC-PAG-13.** On every Tier-1 vendor, if a row moves past the cursor between pages or a duplicate key returns
on the next page, keyset export throws `MQ2205` naming the model before that page reaches `pageTransformer`.
Within a page, repeats from a filter-only to-many join are still dropped.

**AC-PAG-29.** Per strategy, keyset pages both ways ordered by a treated key under explicit precedence, NULLs at page
edges and a page resuming after a NULL cursor value, visit every id once and the count equals the rows; a cursor of
`CARD_TREAT.reference asc` on `BANK_TREAT.reference asc` is `MQ2209`; an untreated key's cursor is unchanged.

**AC-PAG-30.** Per strategy, offset pages and a full export ordered by id with a treated predicate visit every
matching id once.

**AC-PAG-31.** Two `TABLE_PER_CLASS` rows with one id, written by SQL, on one id-ordered export page or keyset
page, in `byKeys`, `one(q, key)` or as fetch-plan parents are `MQ2213` before the page or map returns. `list()` and
an offset page over the same rows return both rows. A non-inheritance entity over a view with a duplicated `@Id`
behaves the same. With the twins separated by a leading non-key order column on one export page, offset,
primary-key-first and keyset exports raise `MQ2213` before the transformer or sink receives that page.

**AC-PAG-32.** Commit a matching row between the count and the content statement of a treated offset page. A
non-empty page with `rows > total - offset` returns its rows and logs `WARNING` `MQ2214` with model, offset, rows
and total, no bound value, the concurrent-commit cause and REPEATABLE READ or snapshot advice. A second such call
on the same query is silent, including through another executor; a separate query definition can warn. An empty
past-end page, an early page, an uncounted page, a count-only page and an untreated page log nothing.

**AC-PAG-34.** On every Tier-1 vendor, page and export a nullable non-id primary key over `[1, 2, NULL]` and
`[1, NULL]` at size one. Cover ordered and appended keys, a composite with a nullable component, ties across a
page boundary, both `after` and `before` and a NULL seen only in look-ahead. Implicit precedence under `fail`
raises `MQ2202`. Explicit `nullsFirst()` or `nullsLast()` and `honour-null-precedence` raise `MQ2201`. A root
`@Id` key keeps its SQL unchanged. Source and treated paths and ids nulled by a RIGHT join have no exemption.
A Hibernate entity RIGHT join hidden from JPA reaches an unmatched row on both page and export, including
when added by `Filters.add` alone and when the key is an INNER sibling's id. A plain customizer keeps the id
seek SQL on Hibernate. Unknown provider support with a customizer or custom predicate keeps the NULL branch.

**AC-PAG-35.** On every Tier-1 vendor the write key loop resumed after the last non-null value of a nullable
non-id key reaches the NULL and raises `MQ2201` before writing, even where NULL sorts first (D-63, D-298).
The public write guard still rejects a non-id key with `MQ1608` (R-WRT-08).
