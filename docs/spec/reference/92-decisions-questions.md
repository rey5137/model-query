# 92 — Decisions, Open Questions and Risks

**Covers:** why each non-obvious design choice was made (`D-n`), what is still open (`Q-n`), and the risks the plan
carries with their mitigations.
**Read when:** you are about to change a decision, or you want the reasoning a rule does not carry.
**Owns:** `D-n`, `Q-n`. Rules live in their owning files.

---

## 1. Decisions

**D-1 — Read path only, on JPA Criteria.**
The library stays on the Criteria API over existing entity mappings instead of generating SQL. It inherits type
mapping, converters, naming strategies and dialect handling for free, and a project adopting it keeps one source of
truth for its schema. The cost is that anything Criteria cannot express needs `QueryCustomizer`. Rejected: a jOOQ-style
SQL builder (duplicates the mapping) and JPQL strings (no compile-time typing). → INV-1, INV-2, P-5. Narrowed by D-14:
queries stay read-only, and filter-driven bulk writes are the one write path.

**D-2 — Results are `Tuple` wrapped as a `Row`, keyed by `SelectField`.**
Tuple indices are positional, so inserting a selection silently shifts every mapping below it, and no test that checks
one row catches it. Keying by the same object that produced the selection makes the mapping order-independent.
→ `api/10` R-COL-10.

**D-3 — One sealed `SelectField`, not a parallel aggregate API.**
An aggregate resolves to an `Expression`, a column to a `Path`, so `ColumnField` could not hold both. The alternatives
were a parallel `AggregateSet`/`AggregateRow` (doubling `SelectSet`, `Row` and `orderBy`) or pushing aggregates through
`QueryCustomizer` (which cannot be read back, `api/11` R-QRY-08). Widening three signatures once, pre-1.0, was cheaper
than either. `Filters` deliberately kept `ColumnField`, which is what makes an aggregate in `where` a compile error.
→ `api/10` §2, `api/13`.

**D-4 — Nested models are `Optional<NestedModel>`, presence decided by the joined primary key.**
A LEFT-join miss and "a real row whose columns are all NULL" are indistinguishable from the column values alone, so the
engine selects the join's primary key and uses it as the presence signal. `Optional` makes "no data" unmissable in the
caller's code. The cost is that `Optional` fields are unusual on a DTO and need Jackson's `jdk8` module.
→ `processor/31` §4.

**D-5 — Negation includes NULLs.**
A report filter reading "status is not CANCELLED" means the user wants rows with no status too; plain SQL `<>` drops
them silently. `ne`/`notIn` therefore render `col <> ? OR col IS NULL`. `not(group)` stays plain SQL `NOT`, because
three-valued logic over an arbitrary group cannot be rewritten portably. → `api/12` R-FLT-04, R-FLT-05.

**D-6 — `Optional.empty()` skips, `null` throws, an empty collection means "none".**
Three distinct intentions that a nullable parameter conflates. Making the skip explicit costs one `Optional` at the call
site and removes the largest class of "why did my filter not apply" bug. → P-3, `api/12` R-FLT-01, R-FLT-02.

**D-7 — Grouped queries are offset-paged; keyset is refused.**
Keyset paging needs a unique per-row key as a tie-breaker, and a group has none. Emulating one (hashing the group keys,
say) would be correct only while the group-by is stable across pages. Refusing at build time is the honest option, and
the group keys themselves give grouped offset export a stable order. → INV-5, `api/13` R-AGG-10, `engine/21` R-PAG-11.

**D-8 — The API owns the `Stream`.**
Returning an open `Stream` leaks a connection whenever a caller forgets a try-with-resources. `stream(q, limit, body)`
makes the leak unrepresentable. → `engine/20` R-EXE-07.

**D-9 — Explicit null precedence is portable, with a documented index cost.**
`nullsFirst()`/`nullsLast()` mean the same on every vendor. With `model-query-hibernate` they render natively or through
Hibernate's emulation; without it the engine prepends `CASE WHEN col IS NULL THEN 0 ELSE 1 END`, which is portable but
prevents an index from serving the sort. Documented rather than hidden. → `api/10` R-COL-12.

**D-10 — `MQ` + four digits, grouped by phase.**
A code tells a user which phase failed before they read the message, and gives support a searchable token. Grouping by
phase keeps the ranges stable as rules are added. → `reference/90`.

**D-11 — `afterMap` instead of a derived-column concept.**
Fields computed from other mapped values (an order status, a ratio) were inline in hand-written `buildResult` methods.
A `@Derived` annotation would need an expression language; a `BiConsumer<M, Row>` needs none and keeps the computation
in Java where it is testable. → `api/11` R-QRY-05.

**D-12 — No Lombok in the library, Lombok supported in consumers.**
The library cannot depend on another annotation processor's output ordering, but generated mappers call setters by name
and those calls resolve after Lombok has run, so consumers keep Lombok. The processor must follow Lombok's naming rules
exactly. → `processor/31` R-GEN-10, P-7.

**D-13 — Apache-2.0, no CLA.**
Matches the JPA ecosystem and imposes no paperwork on contributors. → `delivery/61` R-REL-12.

**D-14 — Filter-driven bulk writes, never entity writes.**
Report and back-office code updates or deletes "the rows this filter matches" as often as it reads them, and today
writes a JPQL `UPDATE` by hand with none of the filter semantics (D-5, D-6) or vendor limits the read path has. A bulk
`CriteriaUpdate`/`CriteriaDelete` reuses all of them and still loads no entity, so INV-1 is narrowed rather than
dropped: queries stay read-only, and the persistence context is flushed before and cleared after a write so it is
never left stale (`api/14` R-WRT-15). Change sets exist because "only the fields the client sent" is the common PATCH
case and cannot be expressed with one `set(...)` per field. Rejected: entity-level writes (they duplicate JPA) and an
"ignore nulls" copy (it makes clearing a field impossible). Accepted into the plan by rey5137/model-query#5 before the
RFC process existed; `Future` (M6) until built. → INV-1, `api/14`, `processor/31` §6.
*Amended by D-118:* an update or delete `throughEntities()` is the second entity write after `persist` (D-116): it
loads and writes the root's entities chunk by chunk so listeners and audits run, and keeps the entity hidden.

**D-15 — Change sets validate set fields only, against the update model's constraints.**
Copying `@NotNull` onto a change set would reject every PATCH that omits the field, because an unset field is `null`
and Bean Validation checks every property. PATCH needs "if sent, must be valid", which
`Validator.validateValue(model, property, value)` expresses directly against the update model's own annotations. A
class-level `@ValidChanges` on the generated change set runs it for set fields only, so `@Valid @RequestBody` works
unchanged. It lives in `jpa` behind an optional dependency, since `annotations` and `core` may not import
`jakarta.validation` (INV-7). Rejected: copying annotations (wrong for unset fields) and validation groups (every
constraint would need one). → `api/14` R-WRT-21, R-WRT-22, `processor/31` R-GEN-23. Resolves Q-6.

**D-16 — Per-chunk commits go through a callback, not a Spring-only option.**
The library cannot start or suspend a transaction portably: under JTA or container-managed transactions it has no
handle on one. A `ChunkTransactions` callback on `ModelQueryConfig` leaves that to whoever owns transactions. It is given
the write's `EntityManagerFactory`, so one callback serves several datasources, and the starter supplies a default that
uses `REQUIRES_NEW` on the transaction manager bound to that factory, so the feature is reachable without Spring (INV-8) and costs Spring users
nothing. Because committed chunks survive a later failure, the failure reports how much was written (INV-5). Rejected:
a Spring-only option (breaks INV-8) and dropping it (every large delete would hand-roll the loop).
→ `api/14` R-WRT-19, R-WRT-20, `integration/50` R-SPR-11. Resolves Q-7.

**D-17 — A bulk write affects exactly the rows the equivalent read returns.**
A preview query and the write it previews must agree, or a user who checked the count first deletes more than they
saw (INV-5). Three things follow. A filter tree that needs a join renders whole inside one `EXISTS`, because splitting
it per predicate changes what `not` and `or` mean over a missing association. Key-first and chunked writes re-apply the
filter, or its root predicates where the vendor cannot read the target table, so a row that stopped matching is not
written. The write key is the entity's id from the JPA metamodel, because a non-unique key writes rows nobody
selected. Rejected: one `EXISTS` per joined predicate (simpler SQL, different rows) and trusting the selected keys
(wrong under concurrency and under MySQL's snapshot reads). → `api/14` R-WRT-08, R-WRT-10, R-WRT-11, R-WRT-17,
AC-WRT-07.

**D-18 — `JoinContext` is created with a public factory, and `TableField.resolve` is public.**
The executor in `jpa`, `QueryCustomizer` and custom predicates (`Filters.add`) all sit outside `core` yet need a
per-query `JoinContext` and the `From` a `TableField` resolves to. `JoinContext.of(root, cb)` makes a context over the
query's root; `resolve` returns the shared join for the field's join key. Both are `@Incubating` until 1.0. Rejected:
an internal hook exposed only to `jpa` (more machinery, and users would still hand-build joins, bypassing R-COL-02).
→ `api/10` R-COL-01, R-COL-02.

**D-19 — A null argument is a `NullPointerException`, not an `MQnnnn`.**
Passing null where the API does not accept it is a programming error, not an invalid query definition, so it fails
fast through `Objects.requireNonNull` with the parameter's name. `MQ` codes stay for definitions that are well-formed
Java but wrong for the model. Rejected: a catch-all "null argument" code (it would be raised from every method and tell
the reader nothing the NPE doesn't). → `code-conventions` CC-ERR-01.

**D-20 — A hand-written column's type must match its attribute exactly.**
R-COL-08 compares `ColumnField.type` with `path.getJavaType()` after boxing primitives, and a `@Convert` attribute
with its converted type. A supertype is rejected: a `Number` column over an `Integer` attribute throws `MQ1001`. The
converter allow-list is empty until a real case needs an entry; a model type other than the attribute's goes through a
`ColumnConverter` (D-37), and `core` ships ordered ones for a `Timestamp` attribute (D-84). Loosening the check later
breaks no one; tightening it would. Rejected: accepting any assignable supertype (hides a wrong column until a value
fails to map). D-122 loosens it for one case: a `java.util.Date` attribute type reads the `java.sql` subtype the
provider reports. → `api/10` R-COL-08, AC-COL-04.

**D-21 — The phase-consistency warning runs on first execution, not in `build()`.**
Checking that a `QueryCustomizer` narrows every phase alike means running it against a real `CriteriaBuilder`, which
`build()` does not have (R-QRY-01: nothing is resolved until execution). The executor runs the check once per
definition, on its first execution, and logs one warning naming the phases that differ; the queries one builder builds
through `bind` alone are one definition (D-201). Rejected: passing a
`CriteriaBuilder` to `build()` (ties a definition to a persistence unit) and checking on every execution (log noise).
→ `api/11` R-QRY-09, AC-QRY-06.

*Amended by D-389:* first-run checks run once per definition and factory. A failed check runs again on the next call.

**D-22 — Ignore-case filters lower-case the value in Java and bind it.**
JPA 3.1 has no bound value expression: `lower(cb.literal(v))` inlines the value into the SQL, against R-FLT-08, and a
bound `lower(?)` cannot be typed by H2. So `likeIgnoreCase` and `eqIgnoreCase` render `lower(col) LIKE ?` and
`lower(col) = ?`, with the value lower-cased with `Locale.ROOT` and bound, identically on every Tier-1 vendor. A
database whose `lower()` folds only ASCII, such as PostgreSQL with C collation, can disagree with Java on non-ASCII
text. Rejected: `lower(literal)` (inlines the value), a bound value wrapped to force a type (vendor-specific SQL), and
`ParameterExpression`s bound by the executor (every caller of a built query would have to bind them).
→ `api/12` R-FLT-07, R-FLT-08.

**D-23 — `Filters` is a mutable collector frozen into an immutable list.**
The `Filters` a `where(...)` operator, or a fragment, receives lives for that one call: each method adds its filter
and returns the same collector, and the call's result is frozen into an immutable list that the `ModelQuery` keeps, so
INV-9 holds and nothing per-query lives outside `JoinContext`. The operator's return value is ignored, because every
filter added to the collector counts: with an immutable builder, a lambda that drops a return value
(`f -> { f.eq(A, x); return f.eq(B, y); }`) would silently lose `eq(A, x)` (INV-5). The collector is closed when the
call returns: a reference kept past it (in a field, or passed to a deferred helper) throws `MQ1303` on any later use
rather than adding filters nobody reads, and so does the enclosing collector used while a nested operator runs (a branch
lambda adding to the outer builder by mistake). Rejected: an immutable builder
whose returned instance is the result (the same call shape, with a silent failure mode). → `api/12` §1, R-FLT-01.

**D-24 — Custom expressions receive the `CriteriaBuilder` as an argument.**
`Filters.add` and `Agg.of` take a `BiFunction<JoinContext, CriteriaBuilder, …>`, the shape of `TableField.on`, and are
called with the current build's context and builder each time the expression is rendered. “Once per query build”
does not mean once per executor operation. Probes and later pages can render it again (R-FLT-32, R-SPR-19).
A predicate or expression needs a
`CriteriaBuilder`, and one captured in the lambda would tie an immutable definition to one persistence unit (INV-9,
D-21); passing it keeps `JoinContext`'s public surface to `of` and `TableField.resolve` (D-18). A custom predicate that
returns `null` throws `MQ1305`, and an `Agg.of` expression that does `MQ1405`: each is evaluated at build time, when a
skip could no longer promise to create no join (R-FLT-03), so skipping stays explicit through `when(...)` or the
`Optional` forms (P-3). `MQ1301` stays the code for a `null` filter value. Rejected: a public
`JoinContext.cb()` (widens an `@Incubating` type for one use) and `Function<JoinContext, …>` with no builder (only the
few predicates `Path` builds on its own). → `api/12` §1, `api/13` §1.

**D-25 — `Agg.sum` and `Agg.sumAsLong` check their column's type when called.**
R-AGG-03 wants `Agg.sum` over a 32-bit column rejected, but Java cannot overload on a type argument:
`sum(ColumnField<M, ?, Integer>)` and `sum(ColumnField<M, ?, BigDecimal>)` erase to one method, so the signature alone
accepts every `Number`, and `sumAsLong`'s alone lets a `BigDecimal` sum be read as a `Long` and silently truncated
(INV-5). Both factories therefore check the column's Java type when called, the earliest point that can see it
(CC-ERR-03), and throw `MQ1403`; generated columns are caught earlier still, by the processor (`MQ3205`). Rejected:
typed method names (`sumDecimal`, `sumLong`, …), which multiply the surface for a check one call can make.
→ `api/13` R-AGG-03, AC-AGG-02.

**D-26 — The join set is the same in every phase.**
A query's FROM/JOIN is decided by its selection, ordering, grouping and filters together, and only the SELECT list
differs between `MODEL`, `PRIMARY_KEY` and `MODEL_BY_KEYS`. Joins needed outside `or`/`not` are resolved before any
inside them, across `where` and `having`. Rejected: phase-dependent joins (primary-key-first returns different rows,
R-QRY-09), and `or()` never reusing an INNER join (a second join on to-many paths). A customizer runs last, so a path
the query joined LEFT only for an `or`/`not` and that the customizer resolves as INNER gets a second join; that is
documented on `QueryCustomizer` and accepted (P-6). → `api/11` R-QRY-09, `api/12` R-FLT-10, AC-QRY-09.

*(Reversed by D-115.)* **D-27 — No `Col.of`: a non-aggregate derived value belongs in `afterMap`.**
`Agg.of` is the escape hatch for aggregate expressions only, since any aggregate makes the query grouped (R-AGG-07).
A value computed per row from other columns is derived in `afterMap` (or a record's `finisher`) from the columns the
`SelectSet` selects. Rejected: `Col.of(expression)` for computed non-aggregate columns, which would turn the column
model into a general expression builder (P-5). Resolves Q-5. → `api/11` R-QRY-05, R-QRY-08, `api/13` R-AGG-02.

**D-28 — Grouping is structural.**
A query is grouped when it has a `groupBy` or selects an aggregate, and nothing else: `having(...)` on any other query
throws `MQ1407` at build time, even when every filter it recorded was skipped, so whether a query is grouped never
depends on a request's values. Ordering must fit the grouping for the same reason: a grouped query orders by group
keys and aggregates, an ungrouped one never by an aggregate, else `MQ1406`. Rejected: `having` making a query grouped
(a skipped filter would silently turn a grouped query back into a row query with a different shape and row count).
→ `api/13` R-AGG-07, R-AGG-08, AC-AGG-08, AC-AGG-12.

**D-29 — The model phases select every key the executor reads.**
`MODEL` and `MODEL_BY_KEYS` select the `SelectSet`, plus the primary key when one is defined on an ungrouped query,
every ordering key and every group key. None of these changes which rows return, since their joins are made anyway
(D-26), and selecting them lets the executor read a row's key (offset export, R-PAG-01, R-PAG-03), cursor (R-PAG-04)
and group (R-PAG-11) from the `Row` without a second definition of the selection. Rejected: adding the key only for
`keyset()` or `primaryKeyFirst(...)` (offset export needs it too, R-QRY-03). `ModelQuery` and `QuerySpec` expose
`isGrouped()` and `groupBy()` for the executor. → `api/11` R-QRY-04, AC-QRY-03.

**D-30 — A `DEFAULT`-precedence keyset reaches its NULLs in order to refuse them.**
Under the default `fail`, a NULL in a keyset column with `DEFAULT` precedence throws `MQ2202`, but only if a page reads
it: where the database sorts NULLs after every value (PostgreSQL ascending, H2 and MySQL descending), the plain
`a > :ka` branch never matches them, and the export would end early without a word. Each `DEFAULT` column keeps
`(a > :ka OR a IS NULL)` except a primary-key column proven non-null by its JPA id path (D-298). Every row read
is checked, and the NULL is refused wherever the vendor sorts it, without consulting `VendorProfile`. Rejected:
checking only the cursor row (it silently drops the NULLs on those vendors); a count probe per export (an extra query).
Under `fail` the branch stays whatever null ordering the profile or provider reports (D-35).
→ `engine/21` R-PAG-05, INV-5, AC-PAG-07.

**D-31 — Keyset export drops repeated keys within a page, and throws on a key of the page before.**
Each keyset page starts strictly after the last row of the page before, in an order closed by the primary key
(R-PAG-04), so no row should reach two pages. A key can still repeat inside one page through a to-many join used only
by predicates, and that repeat is dropped as in offset mode. *Amended at the M2 gate:* a cursor value that does not
compare equal to the stored one once bound (a MySQL `FLOAT` bound as a decimal), or a row whose keyset value moves
after the cursor between pages, brings a key of the page before back, forever when a repeated tie group fills a page.
So the previous page's keys are kept, bounded by one page (INV-4), and a row of the new page holding one throws
`MQ2205`. `Float` and `Double` keysets are refused at build (`MQ1207`, R-QRY-13), since a value stored below its
bound form skips rows with no repeat to catch. Rejected: offset mode's cross-boundary dedupe (the same causes can skip
rows as well as repeat them, and a dedupe would hide both, or loop on a full tie group); no key set across pages (the
original decision, which let the repeat pass silently). → `api/11` R-QRY-13, `engine/21` R-PAG-02, R-PAG-04, R-PAG-14,
AC-PAG-05, AC-PAG-13.

**D-32 — Primary-key-first paging places rows by key, in batches clamped by the vendor profile.**
`page` and offset `export` read a page past the `whenOffsetAbove` threshold key-first; export reads back only the keys
it has not exported. Step 2 re-applies the query's order and also places each row at its key's step-1 position, so the
order holds across batches and a key a predicate's to-many join repeats gives its row twice, as the one-step page does.
A NULL key in step 1 throws `MQ2201`, since step 2 could not read that row back. Each step-2 statement takes at most
the resolved profile's `maxInListSize()` keys and its `maxBindParameters()` binds, less the statement's own binds that
JPA reports as query parameters, at one per key column (until M3, the lowest Tier-1 limits of `vendor/41` §2 stood in
as constants). `ModelQueryConfig.primaryKeyFirstBatchSize(...)` lowers the batch further; unset, the batch is
otherwise the whole page. Rejected: concatenating the batches in statement order (a row changing between the two
steps breaks it); a hidden default batch of 1 000 (it would leave the vendor clamp untested until the setting exists). →
`engine/21` R-PAG-03, R-PAG-07, R-PAG-08, AC-PAG-08, AC-PAG-09.

**D-33 — A customizer never changes ordering or grouping.**
The executor takes its paging keys from the definition, not from the Criteria query: the stable-order tie-breaker and
the keyset cursor from `orderBy` and the primary key, the grouped dedupe key from `groupBy` (R-PAG-01, R-PAG-04,
R-PAG-11). A group-by a customizer adds splits groups the dedupe cannot tell apart, and an order it changes pages by
an order the cursor does not follow; both lose rows silently. So every statement compares its `ORDER BY` and
`GROUP BY` before and after the customizer, in every phase and on grouped queries too, and throws `MQ1205` when either
changed. Rejected: appending the customizer's expressions to the tie-breaker (they have no `SelectField`, so they
cannot be read from the `Row` to dedupe or build a cursor, R-QRY-08); allowing an added `GROUP BY` as before (grouped
export then drops rows). → `api/11` R-QRY-07, R-QRY-11, AC-QRY-10.

**D-34 — Vendor facts reach `core` as vendor-neutral `RenderOptions`; provider behaviour is its own SPI.**
`VendorProfile` and `DatabaseVendor` live in `jpa.spi`, and the executor resolves a profile once per
`EntityManagerFactory`. What a query build may render by (IN-list and bind limits, an optional native
null-precedence renderer) reaches `core` as an immutable `RenderOptions`, passed to
`ModelQuery.buildQuery(cb, phase, options)` and held by that build's `JoinContext`; `JoinContext.of(root, cb)` and
`RenderOptions.portable()` carry the `OTHER` values. The resolver caches by the configured vendor and the MySQL
streaming mode (`vendor/41` R-PRF-07). `ModelQueryConfig` moves to `jpa`, so `vendor(DatabaseVendor)` is
type-safe. Dialect detection, the grouped count and native null precedence vary by persistence provider, not by
database, so they are one `ProviderSupport` SPI in `jpa.spi`, separate from `VendorProfile`, which
`model-query-hibernate` implements. `ProviderSupport.countQuery` only builds the grouped count; the executor runs it,
so the configured timeout applies (`engine/20` R-EXE-11). One explicit vendor applies to every factory that shares the configuration, so M5
needs a configuration per factory. Rejected: profile facts on `ModelQuery` (a definition is shared and immutable,
INV-9); a `ThreadLocal` (invisible, and wrong across threads); a `CriteriaBuilder` decorator (it wraps a whole provider
interface, and code that unwraps the provider's own builder bypasses it); `VendorProfile` in `core` (a vendor name in
`core`, INV-6); `vendor(String)` (a typo compiles); folding `GroupedCountStrategy` into `VendorProfile` (one profile per
provider × database). → `vendor/40` §1, R-VND-03, R-VND-04, R-VND-06, `api/11` R-QRY-10, `engine/20` R-EXE-03.

**D-35 — A `DEFAULT`-precedence keyset column takes the profile's null ordering, and an unknown one refuses on read.**
Each keyset column's NULLs sort where its explicit precedence says, else where the profile's
`defaultAscendingNullOrdering()` puts them in its direction (descending reverses it); the `ORDER BY` of a `DEFAULT`
column stays bare, so the database sorts by that same default. Under `keyset.null-keys=fail` a NULL there still
throws `MQ2202`. Under `fail`, every `DEFAULT` column except a proven non-null primary-key column (D-298) keeps
D-30's `IS NULL` branch whatever the ordering, so a misreported ordering (H2 `DEFAULT_NULL_ORDERING`, an unreported
provider default, a wrong profile) still ends in `MQ2202` rather than skipped rows. Under
`honour-null-precedence` a non-key column pages its NULLs by that ordering, as an explicit precedence would.
For a non-key `DEFAULT` column with `UNKNOWN` ordering (`OTHER`), a NULL throws `MQ2202` on read in either mode.
D-30's branch makes sure it is read. This is the refusal in R-COL-13 and R-VND-06. A NULL primary key under
`honour-null-precedence` fails identity extraction with `MQ2201` even under `UNKNOWN` (D-298, D-300). Rejected: dropping
the branch where NULLs sort first (a wrong ordering fact loses rows silently in the default mode); refusing
up front any keyset over a column the metamodel reports optional (the metamodel does not know a column's
nullability, and a nullable column holding no NULLs pages correctly); a new `MQnnnn` for the `OTHER` case (it is the
`MQ2202` condition, a NULL key without a known precedence). → `engine/21` R-PAG-05, `api/10` R-COL-13, `vendor/40`
R-VND-06, AC-PRF-07, AC-VND-05.

**D-36 — A provider's configured default null ordering overrides the profile's for keyset NULLs.**
A persistence provider can be configured to sort the NULLs of every order rendered without a null precedence, such as
Hibernate's `hibernate.order_by.default_null_ordering`; a bare `ORDER BY` then no longer sorts by the database's
default, so D-35's profile ordering would disagree with it: under `fail` the NULLs still end in `MQ2202` wherever they sort
(D-35), and under `honour-null-precedence` rows were paged out of order.
`ProviderSupport.defaultNullPrecedence(emf)` reports that setting as `FIRST` or `LAST`, and where it is set it replaces
the profile's ordering for a `DEFAULT` keyset column in both directions, not reversed for a descending one, since the
provider puts the NULLs at that end either way; this holds under `OTHER` too. The `ORDER BY` stays bare (D-35). An
explicit precedence is then never left bare where only the profile's default matches (R-COL-12), since the provider
would re-sort it. Rejected: rendering every keyset column with an explicit precedence (it changes the SQL of every
keyset export for a setting few use); reading the setting in `model-query-jpa` (INV-7). Without
`model-query-hibernate`, nothing reports the setting; that is a documented limitation rather than a refusal of every
Hibernate factory without the module, and the remedy is the module or an explicit precedence. → `engine/21` R-PAG-05, `api/10` R-COL-12, R-COL-13, `vendor/40`
§1, AC-PRF-07.

**D-37 — A column carries its converter; `ColumnConverter` lives in `core`.**
`ColumnConverter<C, F>` (`toModel(F)`, `toAttribute(C)`, never called with `null`) is a `core` type, and
`ColumnField.of(model, table, attribute, type, attributeType, converter)` builds a converted column whose `type()` stays
the model type `C`. `Row.get` converts what it read, value filters bind `toAttribute(value)`, and `MQ1001` compares the
entity attribute against `attributeType`. `Row.raw(column)` returns the value before conversion; the executor reads
primary keys and keyset cursors through it, so a converter that is not a bijection cannot change which rows a page
holds (INV-5). An aggregate function over a converted column throws `MQ1408`, since the database computes over `F`;
D-84 lets `min`, `max` and `countDistinct` take an ordered converter.
The annotation names the converter as `Class<?> converter() default void.class`, which keeps the annotations module on
the JDK alone (INV-7); the processor checks the class by name and reports `MQ3014` when it is not a
`ColumnConverter<fieldType, attributeType>` or has neither a public static `INSTANCE` nor a visible no-arg constructor.
Rejected: converting in the generated mapper only (a filter on the column could not convert, R-PROC-07); the interface
in `annotations` (`core` would then depend on it, or the type would be duplicated). `ColumnField.path(ctx)` on a
converted column is a path of type `F` typed as `Path<C>`; a custom predicate on it compares attribute values.
→ `api/10` §3, §5, R-COL-08, R-COL-14, `api/13` R-AGG-04, `processor/30` R-PROC-07, `processor/31` §1.

**D-38 — A join carries its presence key, and the engine selects it.**
`TableField.presentBy(PrimaryKey)` names the key whose non-null value means the join matched. It survives `as`, `on`
and `withParent`, is not part of the join key, and throws `MQ1104` on a root. When a column of such a join is selected
on an ungrouped query, the model phases also select the presence key of that join and of every `presentBy` join above
it, re-rooted onto the column's model. No join is added, since the column's own join is already made (D-26). A
generated QModel declares `KEY`, and an outer model declares its join as
`TableField.join(ROOT, "customer", LEFT).presentBy(QCustomerView.KEY)`; the mapper reads the key through
`row.scoped(CUSTOMER_TABLE)` and maps the nested model when any key component is non-null. A grouped query adds no key
(R-AGG-09): selecting a column under a `presentBy` join whose key columns are not all group keys throws `MQ1409` at
`build()`, rather than mapping a nested model that reads as absent. Rejected: the outer mapper testing a column the
caller happened to select (a match whose selected columns are all `NULL` would read as a miss, R-GEN-13); the
generator adding the key to every joined `SelectSet` (a hand-built `SelectSet.of(CUSTOMER_NAME)` would lose it).
A customizer that applies `DISTINCT` sees the added key columns in the selection; the user guide says so.
→ `api/10` §1, R-COL-15, `api/11` R-QRY-04, `api/13` R-AGG-09, `processor/31` §1, R-GEN-09, R-GEN-13, D-29.

**D-39 — The processor is isolating, and every annotation is `CLASS`-retained.**
The per-column constants of a nested model stay (R-GEN-04). The processor computes them from the nested model's own
fields and the nested QModel's name, and never looks the nested QModel up, so processing order does not matter. Each
generated file has one originating element, its model's `TypeElement`, which is what Gradle's isolating mode requires;
Gradle recompiles the outer model when the nested model it references changes. Gradle's incremental processing reads
only `CLASS` or `RUNTIME` annotations, so every annotation moves from `SOURCE` to `CLASS` retention. A nested model
that is on the classpath rather than in the compilation was refused by `MQ3005` at first; D-45 accepts it. Rejected: an
aggregating processor (every model is reprocessed on any change); dropping the per-column constants for a run-time
`withTable` over the nested `ALL` (the joined columns would lose their typed constants). Not yet verified under Gradle:
staleness across two levels of nesting; if it shows, the registration falls back to aggregating.
→ `processor/30` R-PROC-02, `processor/31` R-GEN-04, R-GEN-05, AC-GEN-08, `processor/32` `MQ3005`.

**D-40 — Lombok is a test dependency of the processor only.**
`model-query-processor` takes `org.projectlombok:lombok` in `test` scope, so the compile-testing suite can run the
processor beside Lombok (R-GEN-10, R-DIAG-05). The build's ban on Lombok stays for every other module and for every
non-test scope of this one; nothing shipped depends on it. Rejected: hand-written stand-ins for Lombok's output (they
would not exercise processor ordering, which is the point of AC-GEN-05). → `delivery/61` R-REL-03, AC-GEN-05.

**D-41 — A column's attribute may be a dotted path through embedded values.**
`ColumnField.of(..., "address.city", ...)` resolves each segment in turn from the column's table. Every segment but the
last must be an embedded attribute; a segment that is unknown throws `MQ1002` naming the segment, and one that crosses
an association throws `MQ1002` too, since that needs a `TableField` (R-COL-01). This is what `@Column(attribute)` on an
`@Embedded` or `@EmbeddedId` value generates (R-PROC-06, R-GEN-02). Rejected: a `TableField` per embeddable (an
embeddable is not a join, and would enter the join key). → `api/10` R-COL-08, `processor/30` R-PROC-06.

**D-42 — A converted column keeps attribute values wherever the database or the engine compares.**
A value filter converts its value once, when the filter is recorded, and a converter returning `null` there is a
`NullPointerException` naming the column. Keys, keyset cursors and group keys are read with `Row.raw`, so `MQ1206` and
`MQ1207` check the attribute type, not the model type. `MQ1408` covers every column function, `countDistinct`
included, and is checked before `MQ1403`. An operator the database cannot apply to the attribute throws `MQ1001` when
the filter is recorded: `like`, `likeIgnoreCase` and `eqIgnoreCase` on an attribute that is not a `String`, an ordering
operator on one that is not `Comparable`, and `compare` between two columns whose attribute types differ. Two columns
are equal, and a scoped `Row` matches them, only when their converters are of the same class or both absent.
Rejected: a new code for the operator mismatch (it is the declared-type mismatch `MQ1001` already names). →
`api/10` R-COL-14, D-37.

**D-43 — A presence key is selected for `SelectSet` columns only, by the `presentBy` instance.**
Only a column of the query's `SelectSet` brings in the presence keys of the joins it is read through; an order-only
or primary-key column does not, since no nested model is mapped from it. The keys are appended last in the selection.
The key is found on the column's own `TableField`: a join with an equal key built without `presentBy` selects none,
because the presence key is not part of the join's identity. Generated code declares each join once, so it always
carries it. → `api/10` R-COL-15, D-38.

**D-44 — What the processor's flat-column checks accept, and how a QModel is named.**
`MQ3002` compares the model field's type with the entity attribute's type for identity, a primitive counting as its
wrapper: the engine makes the same comparison at first use (`MQ1001`, R-COL-08), so a merely assignable type
(`Number` over a `Long` attribute) would compile and then fail. A column on a to-one association is a column of the
target entity's type, as a hand-written one is, and is reported as the warning `MQ3016`: a read model should hold a
nested model through `@Join`, not a managed entity, but the engine accepts the column, so the processor does too. A column on a collection attribute is `MQ3002`, since a collection
cannot be selected (`engine/21` R-PAG-13). A dotted `@Column(attribute)` whose segment crosses an association, or
walks into a basic value, is `MQ3001` naming the segment, mirroring `MQ1002` (D-41). A `prefix` or `suffix` written on
`@QueryModel` wins over `-Amodelquery.prefix=` / `-Amodelquery.suffix=`, which win over the defaults: the option sets
a project's convention and the annotation is the exception to it. Diagnostics on a record are reported on the
component's field, which carries the component's annotations and its source position. `MQ3008` is not checked on a
class carrying Lombok's `@NoArgsConstructor`: ordered before Lombok, the processor cannot see that constructor, so
javac checks the generated call, as it does a setter (R-GEN-11). A column whose type has type arguments
(`Map<String, String>`) is declared with its raw class cast to that type, since it has no class literal. Rejected: `MQ3002` by
assignability (it would let through what `MQ1001` refuses). → `processor/30` R-PROC-04, `processor/32` §1. Amended by
D-136: a column over a to-one whose type is the target's single basic id type reads the foreign key instead of
`MQ3002` (R-COL-29); amended at the M22 gate (2026-10-14): a target with `@SQLRestriction` or `@Where` is `MQ3029`.

**D-45 — What an outer model declares for its joins, and where a nested model may come from.**
An outer QModel declares every join under a `@Join`, not only the join itself: for `OrderView.customer →
CustomerView.address` it has `CUSTOMER_TABLE`, `CUSTOMER_ADDRESS_TABLE =
QCustomerView.ADDRESS_TABLE.withParent(CUSTOMER_TABLE)`, a column `<PREFIX>_<constant of the nested QModel>` for each
column on either, and one `SelectSet` per join (`CUSTOMER`, `CUSTOMER_ADDRESS`) holding that model's own columns.
Every constant is read from the QModel of the `@Join`'s own nested model, which already declares the joins below it,
so `Row.scoped` finds them where the nested mapper looks. The joined `SelectSet`s follow `generateSelectSets`. When
several `@Join`s read one attribute, each without an explicit `alias` takes its field name. A `@Join(attribute)` is
one to-one association of the root itself; a dotted path is `MQ3003`. A join whose prefix is taken reports `MQ3015`
once, on its first clashing constant. A `prefix` that is not a Java identifier is `MQ3015` too, since it can't start a
constant's name. A to-one column with a converter is not warned of by `MQ3016`: the field holds the converter's value. A converter is taken from a public static `INSTANCE`, else built with a no-arg
constructor the QModel's package can call. A nested model is any `@QueryModel` the compiler can read, a source of the
compilation or a class on its classpath (Q-10): the outer model needs only the nested model's field names, types and
`CLASS`-retained annotations, which a class file keeps, and an incremental build that recompiles the outer model alone
sees the nested model as a class. The nested QModel must be on the classpath too, which it is when the nested
model's module ran the processor; if not, javac reports the missing `Q` class. A class `@Join` field's initialiser
can't be read by a processor, so it is not checked: the mapper assigns the field on every row. Rejected: one joined
`SelectSet` holding the columns of every level (selecting a customer would always join its address); accepting only
models whose source is a root element of the compilation (it fails the incremental build above).
→ `processor/30` R-PROC-09, `processor/31` R-GEN-04, R-GEN-14, `processor/32` `MQ3003`, `MQ3005`, `MQ3015`.

**D-46 — Which join a `@FilterColumn` path is on, and what the processor generates for it.**
A path with no `alias` reuses the first-declared `@Join` on its first association and the joins of that `@Join`'s
nested model below it. An `alias` equal to the alias of a `@Join` on the path's first association, written or
automatic (R-PROC-09), selects that `@Join` and the joins below it; any other alias is a join of its own, shared by
the filter columns that carry it. A reused join keeps its `@Join`'s type: a `joinType` written on the filter column
that differs from the type of any join it reuses is `MQ3012`, naming the filter column, its type, the `@Join` field
and its type; a `joinType` left out never conflicts. A generated table is `<PATH>_TABLE`
(`CUSTOMER_COUNTRY_TABLE`); below a reused join it is `<join prefix>_<SEGMENT>_TABLE`; an aliased path takes the
alias's constant name for its first join (`lineB` → `LINE_B_TABLE`), only that join carries `.as(alias)`, and the
joins below hang from it (`LINE_B_ORIGIN_TABLE`). `joinType` applies to every join the path generates, so two filter
columns that share a generated join with different types are `MQ3012`. Every `@OneToMany` or `@ManyToMany` of the
root declares `<ATTR>_TABLE`, always `LEFT`, which no filter column replaces or retypes: a path with no alias through
the collection reuses it when its `joinType` is `LEFT`, and with `INNER` is laid out as if it carried the alias
`<attr>Inner`, so it gets `<ATTR>_INNER_TABLE` with `.as("<attr>Inner")` and the two joins never merge; a filter
column that writes that alias itself shares the join, and `MQ3012` applies. A field, a `@Join(prefix)` or another
join that produces the name of one of these constants is `MQ3015`. An `@ElementCollection` gets no table constant,
and a path through it is `MQ3011`, as is a path through an association inside an embedded value (a generated join
takes one attribute of its parent) and a path that ends at a collection. A path crossing a collection needs a
written `joinType` (`MQ3011`). A path that ends at a to-one association is accepted, with no `MQ3016`. A `converter`
that does not convert to the attribute's type is `MQ3014`. `alias` and `joinType` on a path with no association are
ignored, with no diagnostic. A filter `name`, a filter `alias` and a `@Join(prefix)` must be a legal Java simple
name, so a keyword is refused like any other non-identifier: the name by `MQ3013`, the alias and the prefix by
`MQ3015`. Every filter-column diagnostic is reported on the model's type. An outer model does not re-export the
filter columns of a model it nests. Rejected: letting a filter column retype the collection's constant (an `INNER`
`ITEMS_TABLE` changes what every other use of it joins); a warning for a `joinType` that repeats the `@Join`'s type;
a diagnostic for an unused `alias` on a root attribute.
→ `processor/30` R-PROC-11, R-PROC-12, R-PROC-13, `processor/32` `MQ3011`, `MQ3012`, `MQ3013`, `MQ3015`.
*Amended by D-249 and D-258:* an `@ElementCollection` gets R-PROC-13's `LEFT` constant when, and only when, a filter
column goes through it, with the `INNER` rule above, and a path may end at it or go into its embeddable elements; a
path ending at embeddable elements or reaching an association inside them stays `MQ3011`.

**D-47 — What the processor accepts and rejects on a summary model.**
`@Aggregate(distinct = true)` on `SUM`, `AVG`, `MIN` or `MAX` is `MQ3206`. `@QueryModel(singleGroup = true)` on a model
with `@GroupBy` fields is `MQ3207`, reported on the model. A `@Join` whose nested model has an `@Aggregate` field is
`MQ3005`. `@Aggregate` combined with `@PrimaryKey`, `@Column`, `@Join` or `@Transient` on one field is `MQ3204`; the
reader no longer drops the aggregate beside `@Transient` or `@Join`. `@ExcludeFromDefaults` on an aggregate is ignored,
with no diagnostic. A primitive `@Aggregate` field is `MQ3201` only, naming the type the function returns (`Long` for
`COUNT`), and gets no `MQ3202` or `MQ3205`. An `@Aggregate` attribute that is an association is `MQ3002`, and the
message asks for a basic attribute. As built: `COUNT` over an attribute with `distinct = false` counts the non-null
values of that attribute. `SUM` over `Integer`, `Short` or `Byte` into a `Long` field uses `Agg.sumAsLong`; any other
field type is `MQ3205`. `AVG` over a non-`Number` and `MIN` or `MAX` over a non-`Comparable` are `MQ3202`. A malformed
`@Aggregate` attribute reports `MQ3001` (missing or unknown), `MQ3002` (association) or `MQ3202` (unsupported source
type). A model with no `@PrimaryKey` emits no `KEY`, and its `query()` has no `primaryKey`. A grouped model with a
`@PrimaryKey` applies `primaryKey(KEY).groupBy(GROUP_KEYS)`. `GROUP_KEYS` is emitted even with
`generateSelectSets = false`. A `@GroupBy` field that raises `MQ3204` is left out of `GROUP_KEYS`.
→ `processor/30` R-PROC-05, R-PROC-15, `processor/32` `MQ3005`, `MQ3201`, `MQ3204`, `MQ3206`, `MQ3207`.

**D-48 — The diagnostic matrix covers the live codes.**
`processor/32` R-DIAG-05 and AC-DIAG-01 cover each row of §1 not tagged `Future`: `MQ3001`–`MQ3016` and
`MQ3201`–`MQ3207`. `MQ3301`–`MQ3307` have no check before M6, which extends the matrix; AC-DIAG-05 (checked by the AC
audit) still lists them, so `reference/90` and §1 never drift, and also checks the live rows against the constants of
the processor's `DiagnosticCode`. The matrix runs each code with Lombok's processor off and on, for a class and a
record where both can raise it: `MQ3008` is a class check, `MQ3009` and `MQ3010` are record checks. An `MQ3012` raised
on a join the user gave no alias names the join by its path (`join 'lines' is INNER here, LEFT on QTY`), never the
generated `<attr>Inner` alias, which the user did not write.
→ `processor/32` R-DIAG-05, AC-DIAG-01, AC-DIAG-05.

**D-49 — A grouped record model's key can't be primitive.**
`MQ3009` exempts a primitive `@PrimaryKey` record component because an ungrouped query always selects the key. A
grouped query doesn't (the key is selected like any other column, and only when it is a group key), so on
a record with `@Aggregate` or `@GroupBy` fields a primitive `@PrimaryKey` is `MQ3009` as well: the generated
constructor call would unbox `null`. A `@Join` to a summary model reports `MQ3005` alone, not `MQ3006` for the key a
summary model never needs; an `@Aggregate` on a `@Join` field reports `MQ3204` alone, not `MQ3015` for the join's own
prefix.
→ `processor/32` `MQ3005`, `MQ3009`, `MQ3204`.

**D-50 — The Spring repository is a fragment.**
`ModelQueryRepository<E>` is a fragment interface a repository extends next to `JpaRepository`, not a base interface
`<E, ID> extends JpaRepository`. `ModelQueryRepositoryFactoryBean` extends `JpaRepositoryFactoryBean` and adds the
fragment's implementation when the repository interface extends it. A base class would collide with a user's own
`repositoryBaseClass`, and the base interface forced `JpaRepository` and an `ID` no method used. The starter swaps
bean definitions whose class is exactly `JpaRepositoryFactoryBean` for it, which keeps Boot's own registrar; any other
subclass gets the fragment beside it (D-113). Spring
Data's exception translation applies to the fragment as to any repository method: a provider exception reaches the
caller as a `DataAccessException`, while `MQnnnn` exceptions pass through unchanged. That is Spring's behaviour for
every repository, not a semantic the library adds (INV-8).
→ `integration/50` §1, R-SPR-02, R-SPR-12.

**D-51 — One paging method, whose total is `null` when not counted.**
`findPage(q, pageable, CountMode)` stays one method, so a caller whose client chooses whether it wants totals passes
the mode through without branching. It returns `ModelPage<M>`, a Spring Data `Slice` with `Long getTotalElements()`
and `Integer getTotalPages()`, both `null` under `NO_COUNT`. Spring Data's `Page` was rejected as the return type:
its `getTotalElements()` is a primitive `long`, so an unknown total must either throw, which breaks serialising the
result, or be a number that reads as a total (INV-5). Keyset paging is not exposed through the repository;
`Pageable.unpaged()` is `MQ2001`. `ModelPage` is a public interface, like `Page`, whose `map` keeps the totals; a page
count beyond `int` throws `ArithmeticException` rather than wrapping, which needs over two billion pages.
→ `integration/50` R-SPR-04, R-SPR-07.

**D-52 — A per-call sort is a `core` feature over the selected columns.**
`SortSpec` and `ModelQuery.orderedBy(SortSpec)` live in `core`, so plain JPA has what `Sort` gives Spring (INV-8). A
sort property names a column the query selects, by root-relative attribute path first and then by name (superseded
by D-55 and D-58: property path, attribute path and aggregate name, every tier tried); it never
names an unselected root attribute, which would need an implicit join, could page over a to-many path, and is refused
by PostgreSQL under `DISTINCT`. No match, two matches and `ignoreCase` are all `MQ2301`. A sorted `Sort` replaces the
definition's `orderBy`. → `api/11` R-QRY-14, `integration/50` R-SPR-04, R-SPR-06.

**D-53 — Supplied profiles and the two defaults sit on `ModelQueryConfig`.**
`ModelQueryConfig.vendorProfiles(...)` takes profiles that win over `ServiceLoader` ones, which win over the built-in
ones; the starter passes its `VendorProfile` beans there, so `jpa` never sees Spring (INV-7) and a plain-JPA caller
has the same hook (INV-8). The supplied profiles are applied after the per-factory cached detection, not added to its
key. `exportPageSize` (1000) and `streamFetchSize` (500) join the config; `ExportOptions`' page size becomes optional
so a call can leave it to the config, a breaking change to an `@Incubating` record. The setter is
`vendorProfiles(Collection<? extends VendorProfile>)`: a later call replaces the earlier set, and two profiles for one
vendor throw `MQ4002` at the call. A supplied `OTHER` profile also serves a vendor that fell back to `OTHER`.
A supplied profile that replaces the resolved one is logged at `INFO` once per factory and profile class, naming both.
→ `vendor/40` R-VND-03, `api/11` R-QRY-15, `integration/50` R-SPR-08.

**D-54 — One config, one executor per repository, the repository's own transaction manager.**
One `ModelQueryConfig` bean is shared; each repository builds its executor on the `EntityManager` Spring Data gives
it, so vendor resolution stays per factory. A `ModelQueryConfigurer` bean may vary the config per factory, and
`modelquery.vendor` with several factories and no configurer is `MQ4005`. `stream` runs in a read-only
`TransactionTemplate` on the `transactionManagerRef` of the repository's `@EnableJpaRepositories`, not through
`@Transactional` on the interface, which `enableDefaultTransactions = false` would disable. The R-SPR-09 warning is
logged where the starter builds the config bean, once per context. `modelquery.primary-key-first.batch-size` has no
default of its own: unset means the whole page, as `engine/21` R-PAG-07 says. A `ModelQueryConfig` bean of the
application that would drop a `VendorProfile` bean or a set `modelquery.*` property fails startup with `MQ4006` (see D-74).
→ `integration/50` R-SPR-03, R-SPR-09, R-SPR-13.

**D-55 — A sort property is the model's property path.** A client sorts by the names it sees in the model, not by
entity attributes. A generated column carries its model field name as its property, and a generated `@Join` table
its join field name, so a joined column's property path is `customer.name` even when the nested field reads
`@Column(attribute = "fullName")`, and two `@Join`s on one attribute sort apart (`billing.city`, `shipping.city`).
`orderedBy` matches the property path first, then the attribute path from the root; a bare attribute name no longer
matches a joined column, which could pick the wrong one silently. A hand-written column has no property unless given
one with `named(String)`, which returns a copy (INV-9), and a table likewise. The property is the Java field name,
not a Jackson rename, and it is not part of `equals`/`hashCode`, so the SQL does not change. Aggregates still match
by their name. → `api/11` R-QRY-14.

**D-56 — `ModelQueryConfigurer` takes the shared config and the factory.** It lives in `model-query-spring-data`,
next to the factory bean that calls it: `@FunctionalInterface ModelQueryConfig configure(ModelQueryConfig shared,
EntityManagerFactory factory)`, called once per repository factory bean with the factory of the repository's
`EntityManager`; returning `shared` keeps it, and `null` is refused. A context has at most one configurer bean, so the
choice per factory sits in one place; a second fails startup like any non-unique bean. → `integration/50` R-SPR-13.

**D-57 — A vendor named as text is parsed in `jpa`.** `ModelQueryConfig.vendor(String name)` matches a
`DatabaseVendor` name ignoring case, `-` and `_` (`sql-server`, `SQL_SERVER` and `sqlserver` are one vendor) and throws
`MQ4001` for an unknown name. The Spring starter passes `modelquery.vendor` through it, so the starter never names the
vendor type and INV-6's layering rule stays as it is. → `vendor/40` R-VND-04, `integration/50` §3.

**D-58 — A sort that `orderedBy` can't honour is a request failure.** A sort property that matches different columns
on different tiers (property path, attribute path, aggregate name) is ambiguous: `MQ2301` listing every candidate
with the tier it matched; one column matched on two tiers is not. A sort failure that `orderedBy` detects is always a
`ModelQueryExecutionException` `MQ2301`, with the build failure as cause, because the sort comes from the request.
`orderedBy` refuses an ungrouped definition without a primary key, which has no tie-breaker for a client sort.
→ `api/11` R-QRY-14, `integration/50` R-SPR-06.

**D-59 — Bulk writes come before the first release.** The bulk-write milestone moves ahead of 0.1.0 and is renumbered:
M6 is bulk writes (`api/14`), M7 is 0.1.0, M8 is hardening, shipped as 0.2.0 (D-90). The first release ships the read
API and filter-driven bulk updates and deletes together, both `@Incubating` until the M8 API review. Writes still load
no entity (INV-1). → `delivery/62` §1 R-RDM-01, §2 R-RDM-03, `api/14`, see D-75.

**D-60 — Write builders are staged.** `ModelUpdate.builder(TableField<E,E> root)` returns `Start<E>`, whose
`primaryKey(PrimaryKey<M,K>)` returns `Builder<E,K,M>`; each call returns a new immutable stage, like
`ModelQuery.Builder`. `Builder` takes the assignments (`set(Changes<M>)`, `set(column, value)` with `null` refused as
`MQ1603`, `setNull`, `setExpression`), then exactly one row choice: `whereKey(K)` → `Keyed` (adds one `where`, then
`expectVersion`), `whereKeys(Collection<? extends K>)` → `Narrowable` (adds one `where`), `where(...)` or `all()` →
`Options`. `Options` holds `keepVersion`, `chunked`, `persistenceContext` and `build()`. A second `where`, `where` with
`all()`, and `expectVersion` without `whereKey` don't compile, so `MQ1606`'s "without `whereKey`" case is gone; a write
`where` never replaces an earlier one, which would widen it silently. `ModelDelete` has the same stages without the
assignments, `keepVersion` and `expectVersion`. `Assignment<M,C>` is a sealed interface of three records (value, null,
expression) built by `Assignment.of` and `Assignment.ofNull`; `Changes<M>` exposes `assignments()`, `isSet`, `unset`
and `isEmpty`, and its values are model values: the engine applies converters once (D-37). `MQ1604` is a column whose
`table()` is not the root. → `api/14` §2, R-WRT-16, AC-WRT-11, `processor/31` §6, `reference/90`.

**D-61 — Metamodel checks run on a definition's first execution.** `build()` sees no metamodel (INV-7), and reading
annotations would miss `orm.xml` and `@EmbeddedId` mappings. `jpa` checks each write definition once per
`EntityManagerFactory`, before any statement and before the flush: `MQ1608`, the metamodel parts of `MQ1605`, `MQ1606`
for a root with no `@Version`, the `expectVersion` value's type and a `@Version` of a type a bulk update cannot
increment (unless `keepVersion()`), and `MQ1001` for a to-one column whose type is not the target's id type. A
failure is a `ModelQueryDefinitionException`.
The memo is keyed per factory, not static. The processor reports `MQ3306` earlier where it can. → `api/14` R-WRT-08,
R-WRT-13, R-WRT-16.

**D-62 — Where bulk-write settings live.** `PersistenceContextMode { CLEAR, KEEP }` is in `core`; a write's own
`persistenceContext(...)` wins over `ModelQueryConfig.persistenceContextMode`, which defaults to `CLEAR`. `ChunkOptions`
is a record whose size is an `OptionalInt` (as `ExportOptions`, D-53): `size(n)` sets it, `defaultSize()` leaves it to
`ModelQueryConfig.bulkWriteChunkSize` (default 1000); it also carries `commitEachChunk` and `lockKeys`,
so `lockKeys` is reachable only through `chunked`; `startAfter` is on the builder's `chunked` stage instead (D-68).
`ChunkTransactions` is in `jpa`, set by `ModelQueryConfig.chunkTransactions(...)`, and gains `default void checkServes(EntityManagerFactory)` so `MQ4004` is
thrown before the flush. The executor captures these at construction (INV-8, D-56). Clearing and eviction run in a
`finally`. → `api/14` R-WRT-19, `integration/50` R-SPR-10, R-SPR-11.

*Amended by D-385:* `ChunkOptions` becomes a final class.

**D-63 — Key-first and chunked writes share one keyset loop.** `Keyset.ofKey` carries the ordered column
count and a label instead of a `ModelQuery`; `keyIn`, `keyOf` and the IN-list clamp move to a `Keys` helper with a pure
`clamp(int ownBinds, int keyColumns, OptionalInt configured)` that counts the write statement's own binds, SET values
included. Rendering stays in `core` (`buildWrite` with a whole-tree or root-terms shape, `buildKeySelect`,
`readsTargetInSubquery()`); `jpa` adds the vendor and inheritance checks. Each round selects keys with the write's own
predicate, then writes `pk IN (…)` with the tree or root terms; key-first without `chunked` is the same loop at the
vendor clamp. The loop stops on the number of keys selected, not rows affected, and a round that repeats a key throws,
as R-PAG-14 does; termination relies on `MQ1605`. `whereKeys` deduplicates and converts its keys, then splits them by
the clamp; the keys never enter the filter tree, so `MQ1306` can't fire. Each distinct key is written once.
`startAfter`, the last committed key and `inDoubtKeys()` are model keys (`K`, the type `whereKey` takes). `MQ1608` is
checked before the `EXISTS` correlation. → `api/14` R-WRT-08, §5, `engine/21` R-PAG-07.
The loop reaches and refuses NULL keys under D-298. The definition check in R-WRT-08 still runs first.

**D-64 — M6.1 builder details.** `ModelUpdate.builder` and `ModelDelete.builder` refuse a join root with `MQ1203`, as
`ModelQuery.builder` does, so `MQ1604`'s root comparison can't be bypassed through a self-referencing join.
`notIn(col, List.of())` is an explicit predicate matching every row, not "no predicate", so it never throws `MQ1601`.
`MQ1602` and `MQ1605` compare attribute names, so two hand-written columns over one attribute count as assigned twice.
`expectVersion` comes before `keepVersion`, which returns the plain `Options` stage. `ChunkOptions` keeps the spec's
`commitEachChunk()`/`lockKeys()` and names its components `commitsEachChunk`/`locksKeys`; a bad size throws
`MQ2001`. `startAfter` is typed in M6.5, on a stage that knows `K`. `M6` joins the audit's started scope at M6.11, as
`M5` did at its last slice. → `api/14` R-WRT-12, R-WRT-16, R-WRT-17.

*Amended by D-389:* `MQ1602` counts `customer` and `customer.id` as one column.

**D-65 — M6.2 write rendering surface.** `ModelUpdate` and `ModelDelete` gain the engine-facing methods `jpa` calls,
as `ModelQuery` has `buildQuery` and `checkPhases`: `checkMetamodel(Metamodel)` (the D-61 checks, memoised by the
executor per factory, weakly on both levels), `writesNothing()` (R-WRT-07, R-WRT-12), and `buildWrite(cb, options)`,
which on `ModelUpdate` also takes a `BiFunction<Class<?>, Object, ?>` the executor makes `EntityManager#getReference`,
so `core` binds a to-one by id without touching an `EntityManager` (R-WRT-14); `ModelUpdate.expectedVersion()` lets
the executor throw `OptimisticLockException`. Whether the tree needs a join is learned by rendering it into the
`EXISTS` sub-query first: a filter is a lambda with no structure to walk, and a tree that made no join renders again on
the statement's root. A tree that made a join renders whole in the `EXISTS` even when no predicate is left, since an
INNER join narrows the read too. A numeric `@Version` renders `version + 1`; a timestamp one binds the JVM's current
time. The TCK's `orders` gains a `version` column. → `api/14` R-WRT-10, R-WRT-14, R-WRT-16, D-61, D-63.

**D-66 — M6.3 key splitting and persistence-context surface.** `ModelUpdate` and `ModelDelete` gain
`distinctKeys()` (the keys of `whereKey`/`whereKeys` converted to attribute values, a list per composite key,
deduplicated in first-seen order, so two model keys a converter maps to one value are one key), a `buildWrite`
overload taking a non-empty run of those keys, and `persistenceContext()`. The executor counts a write's own binds from
the statement rendered over its first key, less that key's binds, so `SET` values and a bound `version + 1` count
(`Keys.clamp`), and renders one statement per run. `ModelQueryConfig.persistenceContextMode(...)` holds the default.
`MQ2501` is checked after the metamodel checks and before the no-op shortcut, so a `whereKeys` with no key outside a
transaction still throws. The flush runs only for a write that runs a statement and stays outside the `finally`;
the clear and the eviction run in it, so a failed statement leaves no stale entity. → `api/14` R-WRT-08, R-WRT-15,
R-WRT-18, D-62, D-63. `build()` does the key conversion, the null check and the deduplication once, and stores the
result with each composite key copied, so `distinctKeys()` and `startAfter()` return stored values and a caller's list
changed after `build()` leaves the definition alone (INV-9); a wrong arity or a null key fails at `build()`.

**D-67 — M6.4 key-first surface.** `ModelUpdate` and `ModelDelete` gain `readsTargetInSubquery(cb, options)` (now
`entitiesReadInSubquery`, D-109),
`buildKeySelect(cb, options)` and an overload over a run of `distinctKeys()`, a `buildWrite` overload over the keys a
key select chose with a `boolean rootTermsOnly` shape, `primaryKey()` and `chunkOptions()`. The key select is a
`BuiltQuery` whose `map` throws, since it maps no model. A top-level `where` term is a root term when, rendered alone
into a scratch sub-query, it makes no join and no `exists`; `JoinContext` records the types each `exists` joins, and
an `exists` reads the target when one of them shares the root's type hierarchy. The metamodel shows a root's
hierarchy but not its strategy, so `jpa` treats every hierarchy as `SINGLE_TABLE` or `JOINED`: key-first is always
correct. The clamp counts the binds of the whole-tree statement, an upper bound of both the root-terms write and the
key select. A key-first `whereKeys` write selects once per run of its distinct keys, with no cursor. A key select that
repeats a key of the round before throws `MQ2205`, as R-PAG-14 does. `lockKeys()` applies on the key-first path now;
`chunked` sizes and chunking where the database could write in one statement are M6.5's. → `api/14` R-WRT-11,
R-WRT-17, `vendor/40` R-VND-11, D-63.

**D-68 — M6.5 chunked surface.** `startAfter` is not a `ChunkOptions` component, which cannot know `K` (D-64): a
write that chose its rows by `where` or `all()` reaches a `Resumable` options stage, whose `chunked(ChunkOptions, K
startAfter)` overload takes it and whose other options return `Resumable`, so the order of the options is free. A
`whereKey` or `whereKeys` write gets none, since it writes its keys in runs in the order given, not in key order; it
may still `commitEachChunk()`, and its `lastCommittedKey()` is the last key of the last committed run as that run's key
select returned it. Every chunked write runs the M6.4 loop, on a vendor that could write in one statement too,
re-applying the whole tree there and the root terms where the write runs key-first; a round takes the options' size,
else `bulkWriteChunkSize`, within `Keys.clamp` of the whole-tree statement's binds. Each `commitEachChunk()` round, key
select and write, runs in one `inNewTransaction`: queries are built with the caller's `CriteriaBuilder` and created on
the chunk's `EntityManager`, whose `getReference` binds a to-one by id. A round whose callback throws after the round
itself returned is in doubt, its commit having failed; one that threw inside it rolled back. Any exception of a round,
`MQ2205` included, becomes `MQ2502`. `ChunkedWriteException` extends `ModelQueryExecutionException` and holds its keys
as `Object`, since an exception cannot be generic; `ModelUpdate` and `ModelDelete` gain `startAfter()` and
`modelKey(Object)` for the executor. `MQ4004` is checked where `MQ2501` is, after the metamodel checks and before the
no-op shortcut; a `checkServes` that throws `MQ4004` itself passes through, and anything else it throws becomes the
cause of one, through a new `ModelQueryConfigurationException(code, detail, cause)`. → `api/14` R-WRT-17, R-WRT-19,
R-WRT-20, D-62, D-64.

**D-69 — M6.6 generated update models.** `@UpdateModel` has `root` and `prefix` only; the `-Amodelquery.prefix` and
`-Amodelquery.suffix` options name its class as they name a query model's, and a change set is always `<Model>Changes`,
neither prefixed nor suffixed. An update model's class holds `ROOT`, its filter joins and its column constants,
`changes()`, `update(changes)` and `delete()`, naming its key in place: no `KEY`, column set, `MAPPER` or `query()`,
since it is never read into or instantiated, so neither `MQ3008` nor `MQ3009` applies and only `ROOT` is a reserved
constant. A change set holds each field boxed, so a primitive field can be set to NULL; `isSet` and `unset` match a
column by `equals`, a column the change set does not write is never set and unsetting it does nothing, and `unset`
also drops the held value. `from(...)` reads a class model through Lombok-named getters (`isX` for a primitive
`boolean`). A query model gets `delete()` when its key attributes are exactly the root's `@Id`, `@IdClass` attributes,
`@EmbeddedId` or that id's components, the comparison `MQ1608` makes, and `changes()` and `update(...)` only when it
has a key. The processor's tests bind a change set with Jackson in test scope. → `processor/30` R-PROC-04, R-PROC-18,
`processor/31` R-GEN-19..R-GEN-22, `api/14` R-WRT-03.

**D-70 — M6.7 update-model diagnostics.** `MQ3301`–`MQ3307` are live. On an `@UpdateModel`, `@Join`, `@Aggregate` and
`@GroupBy` raise `MQ3302` and take no other check, and a keyless model is `MQ3004` even with an `@Aggregate`.
`MQ3303`, `MQ3304` and `MQ3305` are update-model checks only: a `generateChanges` query model reads a `@Version` or an
`updatable = false` column as any query model does, and `MQ1605` guards it at run time. `MQ3304`'s `updatable = false`
is read from `@Column` and `@JoinColumn`, not from `@AttributeOverride`. `MQ3305` compares the boxed field type with
the target's id type as `getReference` takes it (the `@IdClass` for a composite id), as `MQ1001` does at run time; a
converted to-one keeps the `MQ3014` check. `MQ3306` applies to both kinds of model with a change set, and to a keyless
`generateChanges` summary model. `MQ3307` names the clashes a generated change set can have: a field named `isEmpty`,
`isSet`, `unset` or `assignments`, whose fluent setter overloads that member, and a field named `empty`, whose
`getEmpty()`/`setEmpty(...)` pair names the property `Changes.isEmpty()` reads as; the change set has no `isX`
getter (D-69), so `processor/32`'s example names the pair. → `processor/32` §1, `processor/31` R-GEN-19..R-GEN-23.

**D-71 — M6.8 `@ValidChanges`.** A change set's validator finds each set column's model field through a new public
`ColumnField.property()`, an `Optional<String>` of the name `named(...)` gave it, which is not `name()`: `customerId`
for the attribute `customer`, `city` for `address.city`. A column with no property, which only a hand-written change
set has, and an expression assignment are not checked; a NULL assignment is checked as `null`. `@ValidChanges` and
`ValidChangesValidator` are `@Incubating` public types of `com.rey.modelquery.jpa`; the annotation's `groups` are the
groups the field constraints are checked in, and its `message` is never reported, since every violation is re-reported
on its field. The validator checks fields with a `Validator` of the default `ValidatorFactory`, built once on first
use, so a model module needs no configuration; wiring a container's own `Validator` in is left to the Spring starter.
The processor emits the annotation when `Elements.getTypeElement` finds both `com.rey.modelquery.jpa.ValidChanges` and
`jakarta.validation.Constraint`. Within `jpa`, only the `ValidChanges*` classes import `jakarta.validation`, which
ArchUnit checks. `hibernate-validator` and `tomcat-embed-el` are test-scope only, in `jpa` and `processor`.
→ `api/14` R-WRT-21, R-WRT-22, `processor/31` R-GEN-23, `delivery/61` R-REL-03.

*Amended by D-383:* `@ValidChanges` is generated once per group, and the starter passes each context's `Validator` in.

**D-72 — Engine-facing members.** Members of public `core` types that only an executor calls carry `@EngineFacing`
(`core`, class retention, methods only; D-86 lets it mark a type too): `ModelQuery.buildQuery`, `checkPhases`,
`checkFetch`, `checkReturning` and `mapReturning` (D-118), and on `ModelUpdate` and `ModelDelete` `checkMetamodel`,
`writesNothing`, every `buildWrite` and `buildKeySelect` overload, `readsTargetInSubquery`, `distinctKeys`,
`startAfter`, `modelKey` and `buildEntityLoad`, on `ModelUpdate` `assignedAttributes` and `assignedValues`, and on
`ModelInsert` `conflictUpdateAdds` (D-118), `ColumnField.identityPath` (R-PAG-19) and `TreatChecks.reachesTreat`.
Like `jpa.vendor` (R-REL-10) they may change in any release; `japicmp`
excludes them. This makes D-67's `readsTargetInSubquery` boolean (now `entitiesReadInSubquery`, D-109) non-API. →
`delivery/61` R-REL-10, R-REL-11.

**D-73 — `lastCommittedKey()` of a keyed write (amends D-68).** For a `whereKey`/`whereKeys` write,
`lastCommittedKey()` is the last key of the last committed run in the order given, after deduplication. Every key up
to and including it, in that order, was written or matched no row. A run's key select has no `ORDER BY`, so the order
it returned is not one a caller can resume in, and a run that matched nothing still passed its keys. The `where` path
keeps the keyset order. → `api/14` R-WRT-20.

**D-74 — What `MQ4006` refuses.** `MQ4006` refuses dropped application intent: an application-defined
`VendorProfile` or `ChunkTransactions` bean that the application's own `ModelQueryConfig` does not hold, or a set
`modelquery.*` property. The starter's own default `ChunkTransactions` is not counted, and such a config's
`commitEachChunk()` writes throw `MQ4004` before any statement. → `integration/50` R-SPR-11, R-SPR-13, D-54.

**D-75 — `Incubating` lives in `annotations`.** `Incubating` lives in `annotations`, so `@UpdateModel` and
`generateChanges` can carry it and japicmp excludes them like every other incubating member. `core` depends on
`annotations`, as INV-7's order already allows; R-REL-03 lets `core` import it. The annotation has CLASS retention,
so users never reference it. → `delivery/61` R-REL-03, R-REL-07, D-59.

**D-76 — The docs site in 0.1.** 0.1 ships an MkDocs source tree under `docs/site` holding the user guide and the
vendor notes page. CI builds it in strict mode on every PR, so a broken link or a missing page fails the build, but
nothing deploys it: publishing the site (GitHub Pages or elsewhere) is what grows later. The samples keep the names on
disk, `samples/plain-jpa` and `samples/spring-boot`; the Spring Boot sample covers several datasources and the PATCH
endpoint. → `delivery/61` R-REL-02, R-REL-13, `delivery/62` M7, SPEC.md §4.

**D-77 — Artifact coordinates (resolves Q-1).** The artifacts keep the `model-query-` prefix under
`io.github.rey5137`: `model-query-core`, `model-query-jpa`, `model-query-bom` and so on. Once 0.1.0 is published, a
rename would need relocation POMs for every published module, and a shorter prefix buys little. → `delivery/61`
R-REL-09.

**D-78 — Minimum Hibernate version (resolves Q-3).** 0.1 supports Hibernate 6.6 and later, built and tested against
Hibernate 6.6 with Spring Boot 3.4. Targeting Hibernate 7 only would exclude Spring Boot 3.x users; whether 1.0 moves to
Hibernate 7 is decided before 1.0, after a Hibernate 7 CI leg (D-91). → `delivery/61`.

**D-79 — Publishing the docs site (amends D-76).** After 0.1.0, the docs site is published to GitHub Pages at
`https://rey5137.github.io/model-query/` from `main` by `.github/workflows/docs.yml`, so it tracks the latest main rather
than a release; versioned docs per release grow later. CI still builds it strictly on every PR. → `delivery/61` R-REL-02.

**D-80 — A statement over the bind limit is refused; key chunks are powers of two (issue #6).** R-FLT-09 splits a long
`IN` list within one statement only, by `maxInListSize()`. A query's own statement (`list`, `page`, `count`, `stream`,
step 1, an export page, a write) whose JPA-reported parameters exceed `maxBindParameters()` throws `MQ1307` before it
runs, while one filter's list over the limit keeps `MQ1306`, which names the column. Only library-built key lists, the
primary-key-first step-2 batch and the bulk-write key chunks, are split across statements; their clamp is the largest
power of two within the IN-list and bind budget, so a provider's IN-list padding cannot pass it, and a configured batch
or chunk size below it is kept, since padding it stays within that power of two. Rejected: splitting a user's statement
across statements (its rows would be merged in memory, and its order, limit and count would break); counting binds in
`core` as the tree renders (a `QueryCustomizer`'s binds are invisible there). → `api/12` R-FLT-09, `api/14` R-WRT-08,
`engine/21` R-PAG-07, `vendor/41` R-PRF-11, AC-PRF-03.

**D-81 — MariaDB Tier 2 moves after 1.0.** M8 ships no MariaDB profile, containers or vendor-notes page; MariaDB stays
the next Tier 2 vendor. A profile is additive, so adding it after the API freeze breaks no one. → `delivery/62` §1,
`vendor/41` §1.

**D-82 — A keyset statement is refused up front when its cursor could pass the bind limit; `MQ1307` names the binds.**
A keyset page, an export page or a key-first round that starts after a cursor binds the cursor's values on top of the
query's own, so a query whose own binds sit within a few of `maxBindParameters()` could pass its first page or round and
be refused on a later one (after rows reached a sink, or a `commitEachChunk` round committed). Amended at the M8 gate: a
keyset statement (keyset page, export page, key-first write round, including the first page or round and a `startAfter`
round) is refused before it runs with `MQ1307` when its own binds plus the worst cursor, k(k+1)/2 binds for k keyset
keys (all non-null), exceed `maxBindParameters()`, so a run never fails after rows reached a sink or a round committed.
The refusal says how many binds the statement has of its own and how many the cursor can add, and that the query's own
filters must drop at least that many (or use fewer keyset columns). Rejected: lowering every clamp by the key's column
count, which shrinks every chunk for a case only a query at the limit reaches; the check does not do that, it refuses
only a query already that close to the limit. → `api/12` R-FLT-09, `engine/21` R-PAG-07, D-80.

**D-83 — The factory bean swap re-registers each definition instead of mutating it.** A repository whose type another
post-processor checked before the swap ran (the JPA repositories auto-configuration's missing-bean scan, a framework)
has a merged definition and an early `JpaRepositoryFactoryBean` instance cached, and changing the registered
definition's class name reaches neither: the repository was built without the `ModelQueryRepository` fragment and
startup failed with `No property 'findPage' found`. The swap copies each definition with
`ModelQueryRepositoryFactoryBean`, removes it and registers the copy under the same name, which drops both caches. A
`RootBeanDefinition` (Spring Data 3.x registers one with a `targetType` of `JpaRepositoryFactoryBean<Repo, S, ID>`) is
copied with `cloneBeanDefinition()` and keeps its `targetType`, now `ModelQueryRepositoryFactoryBean` over the old
generics; any other definition is copied as a `GenericBeanDefinition`. A swapped definition moves to the end of the
registration order, which the registry API cannot prevent: it changes the singleton creation order and the order of an
injected `List<Repository>`.
Rejected: mutating in place (the cached merged definition and early instance survive); making the swap
`PriorityOrdered` alone (another post-processor or a framework can still type-check first). → `integration/50` R-SPR-02,
AC-SPR-13, D-50.

**D-84 — Ordered converters; built-in `Instant` and `Date` over a `Timestamp` attribute.** An
`OrderedColumnConverter<C, F>` promises `a < b` exactly when `toModel(a) < toModel(b)`, and the same for `toAttribute`:
it preserves order both ways, so it is also injective. For such a column the database's `min`, `max` and
`countDistinct` over `F`, with `toModel` applied to the result, equal the same aggregate over the model values, so
`Agg` accepts them; `sum` and `avg` keep `MQ1408`, as does every aggregate over a converter that is not ordered
(D-93 moves the `min`, `max` and `countDistinct` part of that restriction to compile time).
`core` ships two ordered converters: `Instant`↔`Timestamp` (`Timestamp.from`/`toInstant`, nanoseconds kept) and
`Date`↔`Timestamp`, whose `toModel` returns the `Timestamp` itself typed as `Date`, so no sub-millisecond digits are lost
when a value is read. A plain `java.util.Date` bound in a filter has whole milliseconds, so an inclusive upper bound is
written half-open, `lt(nextDayStart)`: `lte(23:59:59.999)` excludes a stored `23:59:59.999500`. A value one converter
cannot represent (an `Instant` beyond `Timestamp`'s range) is refused with `MQ1308`; the `Instant` converter round-trips
the converted value, since on JDK 21 `Timestamp.from(Instant.MAX)` returns a wrong instant without failing. The processor uses one when a model field's
type and its `Timestamp` attribute form one of these pairs and no `converter` is named. `LocalDateTime` is not a
built-in: through the JVM time zone it is not order-preserving across a daylight-saving change. Range filters and
`orderBy` on a converter that is not ordered stay allowed: they compare stored values, which is well defined, and keyset
cursors read `Row.raw`, so no row is lost (D-37). Rejected: `Date` filter overloads (permanent API for one type family,
and a `Date` bound against a `java.sql.Date` truncates); loosening the filter generics (any value type compiles); a
`default boolean ordered()` on `ColumnConverter` (the processor cannot see it at compile time); refusing range filters
and `orderBy` on unordered converters (breaks 0.1 users who sort by a stored code). → `api/10` R-COL-14, `api/13`
R-AGG-04, `processor/30` R-PROC-07, R-PROC-15, `reference/90` `MQ1408`, `MQ1308`, D-20, D-37, D-93.

**D-85 — The planned 1.0 freeze, by type.** In 0.2 every type stays `@Incubating` (D-90); the split below is what 1.0
will freeze. At 1.0 every annotation is frozen except `UpdateModel` and
`QueryModel.generateChanges`. In `core` every public type, `ColumnField` and its subclass `OrderedColumnField` (D-93)
among them, is frozen except the bulk-write types (`ModelUpdate`,
`ModelDelete`, `Changes`, `Assignment`, `ChunkOptions`, `ChunkedWriteException`, `PersistenceContextMode`) and
`NullPrecedenceRenderer`, which the incubating SPI returns. In `jpa`, `ModelQueryExecutor`, `ModelQueryConfig`,
`KeysetNullKeys`, `MysqlStreamingMode` and `DatabaseVendor` are frozen and their bulk-write members stay `@Incubating`;
`VendorProfile`, `ProviderSupport`, `ChunkTransactions`, `ValidChanges`, `ValidChangesValidator` and
`HibernateProviderSupport` stay `@Incubating` (D-108, D-109, D-78). The Spring types are frozen, with
`ModelQueryRepository.update`/`delete` and the bulk-write properties `@Incubating`; the starter's property keys are API.
The generated `changes()`, `update(...)` and `delete()` carry `@Incubating`. Rule: every type generated code links
against is frozen. `Filters` and `Having` become `sealed`, so a new operator can be an abstract method. Bulk writes
freeze in a 1.x minor once one minor ships with no change to them. Deferred as additive: a `TableField.join` taking the
target class. A common `ModelQueryException` superclass is added before 1.0 and frozen (D-106). → `delivery/61`
R-REL-07, R-REL-11, D-59.
*Amended by D-118:* `throughEntities()`, the `persist(persist, returning)` overload, `WriteAssignment`, `WriteKind`
and `ModelQueryConfig.writeAssignments` join the incubating bulk-write types.
*Amended by D-120:* `@Selected` stays `@Incubating` at 1.0, an exception to "every annotation is frozen", and so do
`SelectSet.contains` and `SelectSet.selectedIn`; `SelectSet`'s value equality freezes with it.

**D-86 — `@EngineFacing` may mark a type (amends D-72).** From 0.2 `BuiltQuery`, `RowSelection` and `RenderOptions`
carry it at type level, and `JoinContext.of` and `OrderField.toOrders` at method level; `japicmp` excludes both. A
selection's shape can then change, for example one alias per selected path, without breaking anything. → R-REL-10,
R-REL-11, D-72. The fetch-plan seams join them: the types `ChildLoad` and `JoinPlan`, and the methods
`FetchPlan.childLoads`, `joinPlans`, `enrichers` and `isSelectionOnly` and `Enricher.enrich`.

**D-87 — `or` takes two or three branches, or a list (applied in 0.2).** An interface method cannot be `@SafeVarargs`,
so the generic varargs `or` warned `unchecked generic array creation` at every call and failed under `-Werror`.
`Filters` and `Having` take `or(a, b)`, `or(a, b, c)` and `or(List)`, so a written-out `or` with fewer than two
branches does not compile (P-2); a built list follows R-FLT-01 (one branch is that branch; an empty list is `FALSE`, D-92).
Rejected: keeping varargs with a documented `@SuppressWarnings` (every caller pays). → `api/12`, `api/13`.

**D-88 — `PageSpec` and `ExportOptions` are final classes; `SetterMapper.bind` takes the mapper's model (applied in
0.2).** A record's
public canonical constructor made `new PageSpec(2, 20)` an offset while `PageSpec.of(2, 20)` is a page number, and a
frozen record cannot gain a component, while export options will grow. Both become final classes with factories:
`PageSpec.of(page, size)` and `PageSpec.ofOffset(offset, size)`; `ExportOptions` keeps `defaults()`, `of(int)` and
`withLimit`. `SetterMapper.bind` takes `SelectField<M, C>`: another model's column compiled and set `null` on every
row. → R-EXE-02, R-PAG-09, R-COL-11.

**D-89 — Ordered converters freeze; `@Aggregate.converter` waits.** `OrderedColumnConverter` and the two built-in
converters are planned to freeze at 1.0, because generated code links their `INSTANCE`.
`DateTimestampConverter.toModel` returning a `Timestamp` typed as `Date`, with its asymmetric `equals`, is part of the
contract. A `converter` element on `@Aggregate`, legal for MIN and MAX only, is additive and comes after 1.0; until
then a named ordered converter goes through a hand-written `Agg.min` or `max`. → R-COL-14, R-AGG-04, R-PROC-07, D-84.

**D-90 — M8 ships as 0.2.0; nothing is frozen yet.** The user decided against 1.0.0 for M8. The API changes of D-87
and D-88 (and the `sealed` `Filters` and `Having` of D-85) are applied in 0.2.0, but no type is frozen: `@Incubating`
stays on every public top-level type until the 1.0 freeze (the annotations, `@EngineFacing` and `ModelQueryProcessor`
included; only `@Incubating` itself is unmarked), and D-85, D-86 and D-89 describe what 1.0 will freeze. `japicmp` stays
skipped until a 1.0.0 baseline exists. → `delivery/61` R-REL-07, `delivery/62`.

**D-91 — Decisions closing M8.** (1) Q-2 is resolved: `row-by-row` stays the MySQL streaming default, because
`useCursorFetch` streams only when the user adds `useCursorFetch=true` to the JDBC URL and otherwise silently loads the
whole result into memory. (2) D-78 stands: 0.2 keeps Hibernate 6.6+, and a Hibernate 7 CI leg comes before the 1.0
decision. (3) `or(List)` with fewer than two branches follows R-FLT-01 (one branch is that branch), with no new `MQ`
code; an empty list is not skipped (D-92). (4) `@Aggregate.converter` is deferred and additive. → `vendor/41` R-PRF-04, R-PRF-07, D-78,
D-87, D-89.

**D-92 — An empty `or(List)` is "none of these" and renders `FALSE` (amends D-91(3)).** `or` over an empty list is the
empty disjunction, `FALSE`, as R-FLT-02's empty `in`; a non-empty list whose branches were all skipped stays skipped
(R-FLT-01); one branch is that branch. Rejected: skipping an empty list (an empty allowed-list returned every row,
against P-3); a new `MQ` code (callers would special-case "no permissions"). → `api/12` R-FLT-01, R-FLT-02, AC-FLT-03,
`api/13` AC-AGG-07, D-87, D-91.

**D-93 — `Agg.min`, `max` and `countDistinct` take `OrderedColumnField` (supersedes the run-time part of D-84).**
`ColumnField` becomes `sealed`, with one final subclass, `OrderedColumnField`: a column with no converter or with an
`OrderedColumnConverter`. `ColumnField.of` without a converter, or with an ordered one, returns it (also at run time
through a wider static `ColumnConverter` type); a column with any other converter is a plain `ColumnField`, so `min`,
`max` and `countDistinct` over it do not compile (P-2) rather than throw `MQ1408`. The processor declares each
generated column with the narrower type, following nested-model joins. `equals` ignores the subclass. `MQ1408` stays
for `sum`, `sumAsLong` and `avg` over any converted column, and its text no longer suggests an ordered converter for
`min` or `max`. `OrderedColumnField` is on the D-85 1.0 freeze list next to `ColumnField`. Rejected: a converter type
parameter on `ColumnField` (every user-facing `ColumnField` type changes); keeping the run-time `MQ1408` (P-2).
→ `api/10` R-COL-14, `api/13` R-AGG-04, `processor/31`, `reference/90` `MQ1408`, D-84, D-85.

**D-94 — `ColumnSet` is `SelectSet`, and what a query selects is `select`.** The set holds `SelectField`s, aggregates
included, so a name after `ColumnField` misread it. The user chose `SelectSet` and folded the rename into 0.2.0, which
already breaks the API, over a second break in 0.3. `SelectSet.columns()` is `fields()`;
`ModelQuery.Builder.columns(...)` and `ModelQuery.columns()` are `select(...)` and `select()`;
`@QueryModel(generateColumnSets)` is `generateSelectSets`; `MQ1202` names `select(...)`. `groupBy(SelectSet)`, the generated constant names, `PrimaryKey.columns()` and the
`columns` parameter of a generated `from(model, columns)` stay. Rejected: `SelectFieldSet` (longer for no gain),
`SelectFields` (a plural type name). → `api/10` §4, `api/11` R-QRY-02, `processor/30`, `reference/90` `MQ1202`, D-90.

**D-95 — Debug and trace logging through `System.Logger`.** `ModelQuery.Builder.build()` logs the definition it built at
`DEBUG`: the model and entity, the selected, key, group and order fields by name, the `where` and `having` conditions
with each value as `?` (R-INS-05, D-101), and the paging mode. An `orderedBy` copy is not logged, since it is built per
call. The executor logs each `list`, `stream`, `page`, `count`, `export`, `update` and `delete` call at `DEBUG`; an
`update` or `delete` names how it chose its rows (its number of keys, never a key, or `all()`) and its `where`
conditions the same way. At `TRACE` it logs each statement's bind count against the profile's limit, and its rows read
or written and time taken. No filter value, write key, bind value or keyset cursor is logged at any level: they are
often personal data, and the provider's own bind logging shows them when needed. The statement text is not logged
either, since JPA has no portable way to render a criteria query; the provider's SQL log shows it. Every message is
built only when its level is enabled. Rejected: logging bind values at `TRACE` (personal data in application logs).
Spring Boot's default `spring-boot-starter-logging` carries the records to Logback through `jul-to-slf4j` and keeps the
JUL levels in step with Logback's (`LevelChangePropagator`), refreshes included; an application that excludes it adds
`slf4j-jdk-platform-logging`. Also rejected: logging through SLF4J when present (an optional dependency and a facade,
only for applications that drop the default bridge), and a starter listener copying Logback's levels to JUL (no use
without a bridge, and Spring Boot already does it with one).
→ `docs/site` Diagnostics §Logging.

**D-96 — Fetch plans (resolves Q-8).** A `FetchPlan<M>` attached by
`ModelQuery.Builder.fetch` carries the selection, children loaded by the library (`@Child`, matched on one column
each side, `List` or `Optional`), plans for `@Join`ed models, and caller enrichers run once per page. Children load per
page in key rounds within the vendor's limits (R-PAG-07), recursively, so plans nest to any depth; enrichers are the
caller's code for anything else, and the library never fills a `@Transient` field. The plan lives on the query, so the
executor and repository signatures (`ModelPage`, `findAll`, `export`) do not change. Rejected: per-call overloads taking
a page hook (every method doubled, and plans could not nest); children loaded per row (N+1, INV-2); `stream` running a
plan (it has no page). Keys match on attribute values, as R-COL-11 does for primary keys, and a child row matching no
key throws, since collations can equate unequal strings. A nested plan's selection is re-rooted under its join, so one
plan serves on its own and nested. A plan also attaches per call through `withFetch`, a new definition. Two invariants
widen: columns a plan needs are selected as R-QRY-04's keys are (INV-2), and INV-4's page includes its children,
bounded per round by `maxPerParent`. Also rejected: matching on model values (converters and collations lose rows
silently); requiring a nested plan's selection to be empty (plans could not be reused). A plan column read through a
to-many join (`MQ1702`) is found on first execution, once per query as D-21's phase check is, since `build()` has no
metamodel; `count` only warns of it, since it reads no plan column into a model. A join plan selecting an aggregate
(`MQ1705`) is refused at `build()`. `fetch` and `select` replace each other whole, so `select` after `fetch` drops the
plan, with a warning. `withFetch` remembers each (query, plan) pair
that passed in a static weak set rather than on the query (CC-IMM-01). Also rejected: keeping the plan when `select`
follows `fetch` (two sources of one selection), and caching a checked copy on the query (a lazily filled field on a
`static final` constant). → `api/15`.

**D-97 — One starter dependency.** A Spring Boot application declared the starter, `model-query-hibernate`,
`model-query-annotations`, `spring-boot-autoconfigure`, Spring Data JPA and Hibernate itself, because the starter held
Spring as `provided`. `model-query-spring-boot-starter` now depends on `spring-boot-starter-data-jpa` and on
`model-query-hibernate`, so the starter alone is enough; Hibernate is Spring Boot's default JPA provider, and
`model-query-hibernate` keeps `hibernate-core` `provided`, so it adds nothing Hibernate-specific off the starter. A
`ProviderSupport` whose provider library is missing fails to link; the resolver skips it, so the support stays inert
without Hibernate. `model-query-annotations` is needed only in a module without the starter, and the processor stays
in `annotationProcessorPaths`. INV-7 already puts the starter above `hibernate`. Rejected: keeping Spring `provided`
(every user declared four or more dependencies); pulling the processor through the starter (Maven cannot add an
annotation processor through a dependency). → `integration/50`.

**D-98 — Query inspection and a test-support module.** Unit tests that cannot run a database need to check which
filters a request became, and `Filters` is sealed with each filter held as an opaque lambda, so nothing can be mocked
or read back. Each filter now records a `Condition` (operator, column, values, nested conditions) next to its
predicate, `ModelQuery.conditions()` exposes the tree read-only, and a new `model-query-test` module (core and AssertJ
only) asserts on it with matchers named after the `Filters` operators. A skipped filter records nothing, so the view
matches the statement. `toString` and the D-95 log show `?` for values, which can be personal data. `add(label, …)`
names an otherwise opaque custom filter. Rejected: a mockable
`Filters` (unsealing it opens the DSL to implementations the engine cannot render); asserting on a rendered JPQL or
SQL string (needs a provider and a metamodel, and breaks on any rendering change); a recording `Filters` only inside
the test module (it would duplicate every operator's skipping rules and drift from them). INV-7 widens: `test`
depends only on `core`. All new types `@Incubating`. → `api/16`.

**D-99 — Many-to-many children.** Report lists show children reached through a `@ManyToMany`, often unidirectional
(the target has no collection back), sometimes with the join table mapped as an entity. Three shapes, all supported:
a child model rooted on the join-table entity needs nothing new; a `foreignKey` may cross a collection, so a mapping
seen from the child's side works, while `key` may not (the parent would get a row per element, `MQ3402`); and
`@Child(through = "path")` roots the child query at the parent's entity, joins along the path, and re-roots the child
model's columns, joins, filters and order under that join, as join plans already re-root (R-FCH-07). Child rows are
deduplicated per (parent key, child primary key) instead of per child primary key, since one child can belong to
several parents. `through` excludes `foreignKey`; a bad `through` path is `MQ3406`. Rejected: a model rooted on the
join table only (forces a join entity on mappings that have none); refusing collections in `foreignKey` (the
bidirectional case is free once dedupe is per parent). The re-rooting of `ChildQuery` filters under `through` goes to
an `architect-review` before M8.15b. `@Incubating`. → `api/15` R-FCH-03, -04, -14.

**D-100 — Re-rooting a `through` child.** A `through` child query resolves the child model against a second
`JoinContext` whose root is the `through` join, instead of re-rooting each column, filter and sort with `under`: filters
are closures and `add(...)` is caller code, so only rebinding the context re-roots every kind, `exists` included (it
correlates the join). `ChildField` carries `through` as a generated INNER `TableField` chain, not a string, and
`ChildLoad` builds the child query in core (INV-7). `key` must be the parent root's `@Id`, since a non-unique key would
merge two parents' children silently; a grouped child model is refused, since the parent key would need a GROUP BY.
Rejected: `under`-rewritten filters (impossible for closures and `add`); a second root matched in WHERE (an extra
self-join, and comma joins mixed with JOIN/ON differ by vendor, INV-6). `@Incubating`. → `api/15` R-FCH-06, -14,
`processor/32` `MQ3406`.

**D-101 — The shape of a recorded condition.** One final `Condition` class with a `Kind` enum and optional accessors
(`column`, `right`, `op`, `likeMode`, `path`, `values`, `children`, `label`), and a final `QueryConditions` holding
`where` and `having`, neither a record and neither publicly constructible. An `or` branch of two or more filters is an
`AND` node, so `or(a.and(b), c)` and `or(a, b, c)` differ; a one-sided `range` or `between` records the comparison it
renders; values are recorded as passed, before converters. Order stays on `orderBy()`, so `orderedBy` copies share the
view; a fetch plan's child-query filters are out (Q-13), since `ChildLoad` is `@EngineFacing`. Recording goes through
the single point that records a predicate, which then takes both, so the compiler refuses a predicate without its
condition. Matchers live in `model-query-test` and take value forms only. `toString` and the build log show `?` for
values; `ModelQuery.toString()` stays the model's name, which failure messages use. Rejected: sealed per-kind types (no
record patterns or pattern `switch` on Java 17, and their exhaustiveness breaks like an enum's); string kinds (P-2);
public `Condition` factories (they freeze construction); a flat `children()` for `or` (ambiguous). `@Incubating`. →
`api/16` §1, R-INS-01–07. Amended by D-103.

**D-102 — `Enricher.of` is positional.** A plan serves a query alone and nested (R-FCH-07), and a nested plan's models
are put back into their parents by position, so `of` returns one model per position, in the page's order: position `i`
replaces position `i`, and a wrong size or a `null` element is `MQ2602`. Rejected: matching by identity (a record's
`with` returns a copy, so the result is never the page's instance); matching by key (a model need not expose one). A
possible 1.0 change is an API that cannot reorder: a values function plus a `with` `BiFunction` the engine applies
itself, as `byKey` does. `@Incubating`. → `api/15` R-FCH-07, -08.

**D-103 — Condition paths compare by key; `QueryAssert<M>` (amends D-101).** `TableField` has `equals` and `hashCode` by
its join key (the parent path, the attribute and the join type, R-INS-04 "paths by their key", CC-IMM-04), so two
`TableField`s that differ only in `on` are equal and a matcher compares a path with `Objects.equals`, not by its text:
a join of the same attribute under another parent no longer matches. `TableField.toString` is path-qualified
(`Order.customer.address (INNER)`) and is not API. `QueryAssert` is typed by the query's model, `QueryAssert<M>`, so
`isOrderedBy` and the selection methods refuse a column of another model; `ConditionMatcher` stays non-generic.
`@Incubating`. → `api/16` R-INS-04, R-INS-06.

**D-104 — Child queries are inspected through `model-query-test` (resolves Q-13).** `assertThatQuery(q).child(field)`
returns an assertion over that child's query: its conditions, order, selection and `maxPerParent`, with the same
matchers as the query's own. `model-query-test` reads them through `FetchPlan.childLoads()`, which stays
`@EngineFacing`, so core gains no public view of a plan's children to freeze. A field the plan doesn't load fails the
assertion with the fields it does load. Rejected: a public read-only `FetchPlan.children()` view (new frozen surface in
core for a need only tests have); testing child queries only against a database (a plan's filters are as easy to get
wrong as a query's). `@Incubating`. → `api/16` R-INS-06, `api/15`.

*Amended by D-418:* `test` also reads a fetch plan's join plans, and asserts their loads and a child's.

**D-105 — A keyset page with an opaque cursor, both ways, before 1.0 (resolves Q-4).** One method,
`ModelQueryExecutor.page(query, KeysetSpec)`, with `KeysetSpec.first(size)`, `after(cursor, size)` and
`before(cursor, size)`, returns a `KeysetSlice<M>`: `content()`, `hasNext()`, `hasPrevious()`, `nextCursor()` and
`previousCursor()`; `ModelQueryRepository` passes it through. A cursor is an opaque URL-safe string holding the
boundary row's order-column and primary-key values and a fingerprint of the query's order, so a client pages without
reading column values, and a cursor from another order, or an edited one, fails with a new `MQ` code instead of
returning wrong rows. `before` reverses each order column and its null rule, reads `size + 1` rows to learn whether
more exist, and reverses the result, so the slice keeps the query's order. The keyset rules of `engine/21` hold
(R-PAG-04 ties, R-PAG-05 nulls, R-PAG-06 predicates); there is no total. The cursor format is not API: only its
round trip is. Rejected: `pageAfter` and `pageBefore` as two methods (twice the surface on the executor and the
repository for one choice a value carries); leaving encoding to callers (each caller re-implements typed decoding, and
a forged cursor reaches the predicate); a signed cursor (the values are the client's own page; the fingerprint catches
mistakes, and a forged value only moves the client inside rows the query already allows). The design gets an
`architect-review` before its slice. `@Incubating` until the freeze. → `engine/21` §2, `api/11`, `integration/50`,
SPEC.md §4.
*Amended by D-110:* a cursor carries the boundary row's order-column and primary-key values readably, filter-only
columns included; this is documented, not hidden.

**D-106 — `ModelQueryException`, a common superclass, before 1.0 (amends D-85).** An abstract
`ModelQueryException extends RuntimeException` holds `MqCode code()`, and `ModelQueryDefinitionException`,
`ModelQueryExecutionException` and `ModelQueryConfigurationException` extend it, so a caller catches every library
failure in one clause and reads its code. Adding it later would be binary-compatible, but a 1.0 handler written
against three types would never pick it up. Its constructors are protected; no new subclass is planned. Frozen at
1.0. *Amended at the M9 gate:* sealed over its three subclasses, which are `non-sealed`, so a foreign exception cannot
carry an `MqCode`; sealing after 1.0 would break subclasses. → `reference/90` §1, D-85.

**D-107 — A model rooted at a type generated in the same round is deferred (resolves Q-11).** The processor keeps a
model whose `root` is not yet resolvable and retries it each round; in the last round it reports a new `MQ30xx` on the
model, so no model is skipped silently. The two hidden diagnostics stay hidden: an `MQ3015` prefix clash waits for its
`@Join`'s own error and an `MQ3014` for its path to resolve, since each check needs the result the first error denies.
`processor/32` R-DIAG-03 documents both as reported once the first error is fixed. Rejected: reporting the hidden codes
in the same pass (they would be guesses over an unresolved join); documenting the skip (a missing QModel shows as a
compile error far from its cause). *Amended in M9:* the code is `MQ3017`; a model that nests one with an unresolved
`root`, through `@Join` or `@Child` at any depth, is deferred too and in the last round reports `MQ3017` on its own
element, naming the nested model; and a `root` that is not a class, `int.class` included, is deferred and ends in
`MQ3017` rather than being skipped silently. → `processor/32` R-DIAG-03.

*Amended by D-389:* model generation waits for every class a model names.

**D-108 — The fetch-size hint moves to `ProviderSupport` (resolves Q-9).** `VendorProfile` decides the size, through
`int streamingFetchSize(int requested)` beside `checkStreamingPreconditions`, and no longer touches the `Query`;
`ProviderSupport` gains `applyFetchSize(Query, int)`, which `model-query-hibernate` implements with
`org.hibernate.fetchSize`. With no `ProviderSupport`, `jpa` passes nothing and logs once per factory at `WARN` that
`stream` may buffer the whole result. This keeps D-34's split: database facts in the profile, provider mechanics in
provider support. The R-VND-07 null-ordering warning keeps reading its Hibernate property in `jpa`, by necessity, since
it fires only where no `ProviderSupport` exists. Done before any new vendor profile is written, since it changes what
a profile implements. `@Incubating` (`jpa.spi`). → `vendor/40` §2, `vendor/41` §2, R-PRF-04, D-34.
*Amended in M9:* `streamingFetchSize` defaults to returning `requested`, as R-VND-01 asks of a new profile method.
`applyFetchSize(Query, int)` is replaced by `<T> Stream<T> resultStream(TypedQuery<T> query, int fetchSize)`: setting a
size is not enough for every provider, since EclipseLink's `getResultStream()` is `getResultList().stream()` and
streams only through its cursor API, so the provider support opens the stream itself; a support that only set a size
would buffer silently with no `WARN`. `model-query-hibernate` sets `org.hibernate.fetchSize` and calls
`getResultStream()`; with no `ProviderSupport` the engine calls `getResultStream()` and warns, naming a
`ProviderSupport` for the provider (`model-query-hibernate` for Hibernate). `resultStream` has no default, since a
portable one would let a `ProviderSupport` that forgot it buffer every stream with no `WARN` (the warning fires only
where no `ProviderSupport` serves the factory).

**D-109 — `ProviderSupport.tableOf` detects two entities on one table (resolves Q-12).** `ProviderSupport` gains
`default Optional<String> tableOf(EntityManagerFactory emf, Class<?> entity)` (the factory added at build: a
`ProviderSupport` is shared by every factory it serves), empty by default and implemented by `model-query-hibernate`
from its mapping metamodel. When choosing key-first for a bulk write (R-WRT-11), `jpa` compares the tables of the root
and of each entity a sub-query reads, and falls back to comparing entities when either table is unknown, as today. INV-7
holds: `core` never sees a table name. Rejected: a `VendorProfile` method (table names are provider knowledge, not
database knowledge); always running key-first on MySQL (a needless second statement for every joined write). Ships in
the same SPI change as D-108. `@Incubating` (`jpa.spi`). → `api/14` R-WRT-11, `vendor/40` §2.
*Amended in M9:* `tableOf` is replaced by `default Set<String> tablesOf(EntityManagerFactory emf, Class<?> entity)`,
every table reading the entity touches, empty when unknown, and `jpa` tests the intersection with the root's tables,
ignoring case, falling back to the entity comparison when either set is empty. One table name missed a JOINED
subclass's supertable, a `@SecondaryTable` and a table-per-class parent's subclass tables, each of which a sub-query
reads. `model-query-hibernate` reports the query spaces of the entity's persister and its subclasses', each unquoted
and qualified with the default catalog and schema when it names none, so a quoted or schema-defaulted name still
matches.

**D-110 — The keyset page design (amends D-105, M9.3a review).** D-105 holds, with its gaps closed.
`page(query, KeysetSpec)` needs a `keyset()` query (`MQ2207`); `KeysetSlice` is a final class whose cursors are
`Optional<String>`, present exactly when the matching flag is true, so a last page has no next cursor and tail-polling
is not supported in 1.0. Spring adds `findKeysetPage(q, KeysetSpec, Sort)`, named apart from the `Pageable`
`findPage`. A cursor holds the boundary row's keyset values through a closed codec set (never Java serialization),
a version byte, an 8-byte fingerprint of the order and a CRC32C, capped at 8192 characters: an edited or malformed
cursor is `MQ2208`, one from another order `MQ2209`, and a key type that cannot be carried `MQ2210`. Its values are
readable by whoever decodes it, filter-only order columns and internal primary keys included; that is documented, not
encrypted, and stays non-breaking to change because the format is not API. `before` flips each key's direction and
null precedence, and a precedence resolved from `ProviderSupport.defaultNullPrecedence` (D-36) renders explicitly, or
the reversed order would skip NULLs. The flags need no second statement, and `MQ2205` extends to a page holding the
cursor's own key. Rejected: a typed `Cursor` value; a cursor present on every non-empty page; Spring Data's
`Window`/`KeysetScrollPosition` (exposes the key values as a `Map`, R-SPR-01); a `KeysetQuery` type; always explicit
null precedence (loses the index on MySQL); an `EXISTS` probe or a top-up of a short `before` page (a second
statement each); encrypting the cursor in 1.0. → `engine/21` R-PAG-16 to R-PAG-24, `api/11`, `integration/50`
R-SPR-14, `reference/90`, SPEC.md §4, `delivery/61`.

**D-111 — Adoption before the freeze (amends D-90, M9).** A report service migrating about 35 datasource
configurations asked for nine features (the "adoption feedback"); every one is built before the API freezes. M9 ships
as 0.2.0, carrying the slices built so far and the adoption features, all `@Incubating`. The freeze review and the D-85
freeze move to M10, which starts only once that service has fully migrated onto 0.2.0 and run in production for a
period the user judges enough; tagging `v1.0.0` stays the user's step. The features are:
(1) the repository fragment working beside a custom `JpaRepositoryFactoryBean` subclass and a custom repository base
class; (2) `in`/`notIn` against a sub-query and `exists` on an unmapped root with an explicit correlation;
(3) expressions (`coalesce`, `CASE`, arithmetic, `concat`, function calls, literals) in aggregates, group keys, filters
and selected columns, reversing D-27; (4) ordering by an expression, with a stated rule for `keyset()` and
`primaryKeyFirst`; (5) a correlated `exists` whose inner predicate reads outer columns; (6) enrichers on a nested join
model, already R-FCH-01/R-FCH-08, owed a documented recipe; (7) joins through a non-key `@JoinColumn` or Hibernate
`@JoinFormula`, tested and documented through the mapped association, with no `@Join(on = …)` (R-PROC-12 holds);
(8) enrichers for a row carrying several keys (a delivery's sender, recipient, courier and an optional
approver, each a party type and id), widened by the adopter's follow-up: each key routed to its role's field, one
lookup for the distinct keys across rows and roles, chunked lookups, a lookup split by a key part (the party type,
one datasource each), the null-key skip stated, values shared with another enricher of the same fetch (a child's),
and request-time parameters; (9) `keyset()` and `primaryKeyFirst` over String and `@EmbeddedId` keys, tested
and documented. Items 2–5 and 8 get their own `architect-review` before their slices and are recorded as their own
`D-n`; this decision fixes the scope and order only. D-114 ships item 8's partitioning, shared values and
request-time parameters as tested recipes rather than library API. → `delivery/62` §1, `docs/plan/mvp-plan.md` §10–11.
*Amended by D-116:* the freeze review and the D-85 freeze move to M11, after M10 ships inserts as 0.3.0; the adopter
migrates onto 0.3.0 before it.
*Amended by D-118:* M11 ships entity writes as 0.4.0, and the freeze review and the D-85 freeze move to M12, which
waits for the adopter to run 0.4.0 in production.

**D-112 — Sub-selects and correlated `exists` (M9.11a review, D-111 items 2 and 5).** `SubSelect<S, C>` is one column
of any root with its own filters, immutable, so it can be a constant. `in`/`notIn` take it uncorrelated, with an
invariant `C`; `notIn` adds `IS NOT NULL` inside and `OR col IS NULL` outside, so a NULL value never empties a report.
`exists`/`notExists(sub, (s, outer) -> …)` correlate through `Outer<M, S>.column`, which lifts an outer-root column
into the inner vocabulary, so every operator, `or` and `not` mix inner and outer conditions. An uncorrelated `exists`
is `MQ1309`; outer columns are root-only in 1.0 (`MQ1311`), because Hibernate renders joins off a correlated root as
the sub-query's `FROM` and drops their `ON`; widening it later breaks no one. Inspection gets four `Kind` values and
`subSelect()`, and `model-query-test` a second `@EngineFacing` read, `Outer.reference`. Rejected: relaxing `MQ1302`
(silently changes R-FLT-11); per-operator outer overloads (same erasure); an outer type parameter on the sub-select
(breaks reuse as a constant); reusing the `IN`/`EXISTS` kinds (an `IN` without values reads as an empty set);
rendering `notIn` as `NOT EXISTS` (needs outer-join correlation; the guide advises `notExists` on PostgreSQL); the name
`SubQuery` (one case away from JPA's `Subquery`). → `api/12` R-FLT-12, R-FLT-15 to R-FLT-17; `api/14` R-WRT-11;
`api/16` R-INS-06, R-INS-08; `reference/90`; `delivery/61`.

**D-113 — The starter adds the fragment beside any factory bean subclass (amends D-50, D-111 item 1).** An exact
`JpaRepositoryFactoryBean` is swapped as before, and a `ModelQueryRepositoryFactoryBean` subclass is left alone. Any
other subclass whose repository extends `ModelQueryRepository` keeps its class and gets the fragment through
`customImplementation`, public and not deprecated in Spring Data 3.4 to 4.0, from a `ModelQueryRepositoryFragmentFactoryBean`
in `model-query-spring-data` (INV-7), re-registered per D-83; a definition already setting it is `MQ4008`. Rejected: a
repository proxy post-processor or factory customizer (the query-method composition is already fixed without the
fragment, so `findPage` parses as a derived query); post-processing instances (misses repositories created before the
post-processor); editing Spring Data's inner fragments definition (internal structure); `customImplementation` for the
stock case too (a behaviour change for 0.1 users); `RepositoryFragmentsContributor` (Spring Data 4.0 only, the later
route). → `integration/50` R-SPR-02, `reference/90`.

**D-114 — Enrichers over several keys (M9.11a review, D-111 item 8).**
`Enricher.<M, K, V>byKeys(lookup).key(key, with)….batchSize(n).reading(columns)` makes one lookup per run for the
distinct non-null keys across models and keys, or one per chunk of at most `n` with `batchSize`, and routes each value
through its key's setter; a null key is skipped, and `byKey` is its one-key case. A key builder (Option B) beat a
`Map<Role, K>` with a three-argument router (Option A): no new functional interface, no map per row, no role `switch`,
and a null approver cannot throw inside `Map.of`. Chunking is library API because any key lookup meets an IN-list or
API limit and multi-key pages reach it sooner; a lookup that also splits by source receives each chunk, so each source
is called at most once per chunk. Partitioning by a key part, a cache shared with a child's enricher, and request-time
parameters stay in caller code: a lookup that splits its own keys, and a plan built per call (R-FCH-13) relying on
R-FCH-17's order. Each is a tested recipe, revisited once the adopting service has run in production, and each can
later become API (`Keys.sharing(token)`, a context) without breaking anyone. Rejected: Option A; `partitionBy` (the
recipe is three lines, and it invites parallel calls into the library); a library per-run cache (scope across export
batches undecided, overlaps the caller's cache); `EnrichContext` (an untyped bag or a type parameter on every plan).
Measure lock contention on the first-run check set under the service's load before 1.0; it decides whether a cached
per-parameter plan or a context is needed. Amends D-111's "built" to "a tested recipe" for those three asks.
→ `api/15` R-FCH-08, R-FCH-15 to R-FCH-17; `reference/90`.
*Amended by D-205:* partitioning by a key part is API for child loads and `byKeys` / `one(q, key)` (key groups,
R-FCH-18, R-EXE-18); for enricher lookups (R-FCH-16) it stays the recipe.

**D-115 — Expressions (M9.13a review, D-111 items 3 and 4; reverses D-27).**
`ExpressionField<M, C>`, built only by `Expr`'s factories (`coalesce`, `nullIf`, `cases`, `plus`/`minus`/`times`/
`dividedBy`, `negate`, `concat`, `function`, `constant`), each one `CriteriaBuilder` construct, is a typed, immutable
value over one vocabulary's columns that is equal by structure. With `ColumnField` it is a `ScalarField`, a new sealed
subtype of `SelectField` that excludes aggregates. Every `Filters` operand, `groupBy` key and `Expr` argument takes
either, so an aggregate there still does not compile, and there are no expressions over aggregates (`Agg.of` keeps
them). `Agg` gains overloads over an expression, so conditional counts and sums are `cases`. Values given to a factory
bind; `Expr.constant` is definition text, for a function's mode argument. One expression resolves to one Criteria node
per statement, so Hibernate references the select item in `GROUP BY` and `ORDER BY` and PostgreSQL matches a key that
binds a value. A grouped query's selected or ordered expression equals a group key or reads only group-key columns
(`MQ1401`, `MQ1406`). Offset paging, offset and grouped export and `primaryKeyFirst` order by an expression. `keyset()`
refuses one (`MQ1208`): its cursor, fingerprint and D-82 bind budget are defined over attribute values, and widening it
later turns a throw into working code. A converted column, an integral division, a null or enum value, an emptied or
custom CASE condition and a non-identifier or aggregate function name are refused at the factory (`MQ1501`–`MQ1506`),
and a declared type the provider does not resolve at first resolution (`MQ1507`). The processor adds
`@Computed(Def.class)` naming an `ExpressionDefinition<M, C>`, as `converter` names a class, and
`@Aggregate(expression = …)`. The existing `byte[]` keyset cursor value, which `Keyset` rendered as an inlined literal
against R-FLT-08, is bound instead (AC-PAG-28), so R-FLT-08 stays absolute. Rejected:
- `Col.of(lambda)`: it cannot be compared, inspected or walked for R-PAG-13.
- The name `Expression`: it clashes with JPA's in the same files.
- `Filters` overloads beside every column form: they double the interface, and widening is source-compatible.
- Fluent methods on `ColumnField`: additive later.
- An expression language in annotation strings (P-5).
- An annotation naming a static constant: a class-initialisation cycle.
- Casts: Hibernate casts `BigDecimal` to scale 2.
- A `VendorProfile` function-name map (P-5).
- Keyset over an expression in 1.0.

→ `api/10` R-COL-06, R-COL-16 to R-COL-20; `api/11` R-QRY-08, R-QRY-14, R-QRY-16; `api/12` R-FLT-08, R-FLT-18;
`api/13` R-AGG-02, R-AGG-05, R-AGG-08, R-AGG-13, R-AGG-14; `api/15` R-FCH-07; `api/16` R-INS-04, R-INS-09; `engine/21`
R-PAG-13, R-PAG-25; `processor/30` R-PROC-16, R-PROC-21, R-PROC-22; `processor/32`; `vendor/40` R-VND-09;
`reference/90`; `delivery/61`; `SPEC.md` INV-9.

*Amended at the M9 gate: the generated constant order is the root columns, the joined columns, the filter-only
columns, the `@Computed` constants in declaration order, then the `@Aggregate` constants last. A definition builds its
expression inside `expression()` and may read any constant of its own `Q<Model>` declared earlier in that order — a
`@Computed` reads only earlier `@Computed` constants — never caching it in a static field of its own* (`processor/31`
R-GEN-27).

**D-116 — Inserts (RFC 0004, M10.1 vendor spike; amends D-14, D-85, P-5 and D-111).** Insert-select is the read
path's rows written elsewhere, so it reuses filters, joins and vendor limits exactly as D-14's update and delete do.
Insert-values is accepted for a different reason: it keeps entities inside the persistence layer and makes batching a
per-call option, and it is still not an entity write. Keys come back only where the engine generated them first,
because the provider's bulk insert returns a count. `persist(model)` is the one entity write, accepted because it
hides the entity, not to duplicate JPA: it is the only portable way to get an `IDENTITY` key back, and a single
created row usually wants its callbacks; D-14's "never entity writes" and P-5 gain that one exception. `persist`
detaches only the entity it created; cascade-detach is the mapping's. Insert-select generators are limited to those
Hibernate renders inline. Conditional insert-values is the conflict clause: one statement per chunk, and a
concurrent duplicate surfaces as a constraint violation rather than a silent skip; insert-select can already guard
with `notExists` over the target. Rejected: a per-row guard statement (its cost), partial rows taking column defaults
(rows with different column sets cannot share a statement), constraint-named conflict targets (unsupported on most
vendors), `StatelessSession` for keys (Hibernate-only, and it silently skips Envers and validation), reading a "last
insert id" (not available after a prepared statement on SQL Server, absent on Oracle), and reusing `@UpdateModel`
(opposite id rule, never instantiated, "unset" means "keep"). D-85: `@InsertModel` joins the annotation freeze
exemptions, and `ModelInsert`, `ValuesInsert`, `ModelPersist`, `InsertSupport`, the three executor methods, the
generated builders and the repository methods join the incubating bulk-write types; the generated `insert`,
`insertFrom` and `persist` carry `@Incubating`, as `update(...)` does, so "every type generated code links against is
frozen" still holds. D-111: M10 ships inserts as 0.3.0, and the freeze review and the D-85 freeze move to M11, which
starts once the D-111 adopter runs on 0.3.0.
*Amended by D-118:* `persist` is no longer the one entity write: an update or delete `throughEntities()` is the second,
and `persist` may return a query model (`persist(persist, returning)`). The freeze moves again, to M12, after M11
ships entity writes as 0.4.0.

*Vendor spike.* Plain HQL, criteria and JPA, no insert API, on Hibernate 6.6.58 and 7.4.11, pinned per Tier-1 vendor
by `tck/vnd/ins` (`InsertGeneratorSpikeTest`, `InsertConflictSpikeTest`, `PersistEnhancedSpikeTest`; SQL snapshots
`wrt-d116-*`) on H2, PostgreSQL 14–17 and MySQL 8.0 and 8.4. Oracle 21.3 (XE) and 23.26 (Free) are Tier 3 with no TCK
target: their cells come from a local exploration that is not kept. SQL Server was not probed. Each probe root has a
version, a unique `code`, and generators as named; results hold on both Hibernate versions unless one is named.

| Generator (Hibernate type) | Insert-values, id omitted | Insert-values, keys drawn first | Insert-select |
|---|---|---|---|
| assigned (`id.Assigned`; 7.x `generator.Assigned`) | — (the model names it): one statement | — | one statement, id mapped from the source |
| `IDENTITY` (`IdentityGenerator`) | one statement | an explicit id is accepted on every vendor (Hibernate's DDL); H2, PostgreSQL and Oracle do not advance the identity past it, MySQL does | one statement |
| sequence, increment 1 (`SequenceStyleGenerator`, `NoopOptimizer`) | one statement; Hibernate draws each key first, a round trip per key | one statement, the generator skipped | physical sequence (H2, PostgreSQL, Oracle): one statement, `next value` inline. MySQL (a table): 6.6 writes `row_number()` as the ids, ignoring the generator (an `AssertionError` under `-ea`); 7.x the temporary-table plan, a round trip and an `update` per row |
| pooled sequence (`PooledOptimizer`, increment 20) | as above, a round trip per block | one statement; a later `persist` draws past the drawn keys | temporary-table plan: on H2, MySQL and Oracle an `HTE_` table, one `update` per row, the insert, a clean-up; on PostgreSQL one CTE statement |
| table (`id.enhanced.TableGenerator`) | one statement; a locking select and an update per key | one statement | rejected by Hibernate: `SemanticException` "without bulk insertion capable identifier generator" |
| UUID (6.6 `id.UUIDGenerator`, 7.x `id.uuid.UuidGenerator`) | one statement | one statement | rejected likewise |
| `@MapsId` (6.6 `ForeignGenerator`) | naming the association writes the id column twice (a grammar error); naming the id: one statement | — | naming the association: rejected likewise; naming the id: one statement. `persist` writes it |

The version seed is written, one bind per row, in both forms. Hibernate's `supportsBulkInsertionIdentifierGeneration()`
is true for every physical sequence, pooled included, and false on MySQL, so it does not predict the plan; the
optimizer's increment and `isPhysicalSequence()` do. Multi-row `VALUES` on Oracle: Hibernate renders 21.3 as
`insert … select … from dual union all select … from dual` and 23.26 as `values (…), (…)`, one statement either way,
`MERGE` sources likewise.

| Conflict clause (target `ins_assigned`, ids 1 and 2 stored) | H2 | PostgreSQL | MySQL | Oracle 21/23 |
|---|---|---|---|---|
| `doNothing` rendering | 6.6: dropped, a plain `insert`; 7.x: `merge … when not matched then insert` | `on conflict(id) do nothing` | `values … as excluded(…) on duplicate key update id=t.id` | as H2 |
| `doUpdate` rendering | `merge … using (values …) excluded(…) on (…) when matched then update … when not matched then insert …` | `on conflict(id) do update set …` | `on duplicate key update name=excluded.name` | as H2, the source a `select` list |
| `doUpdate … where` | `when matched and <where>` | `do update … where <where>` | each assignment `case when <where> then excluded.c else t.c end` | `when matched then update … where <where>` |
| count: `doNothing`, 1 conflicting and 1 new row | 6.6: unique violation; 7.x: 1 | 1 | 2 | as H2 |
| count: `doUpdate`, 1 changed and 1 new | 2 | 2 | 3 | 2 |
| count: `doUpdate` leaving the row unchanged | 1 | 1 | 1 | 1 |
| count: `doUpdate … where` keeping 1 of 2 conflicting rows | 1 | 1 | 3 | 1 |
| `set version = version + 1` | increments; count 1 | increments; count 1 | increments; count 2 | increments; count 1 |
| conflict on another unique key than the named one | unique violation | unique violation | matched: `doNothing` skips (1), `doUpdate` updates that row (2) | unique violation |
| two rows of one statement share the key: `doNothing` | unique violation | first row written (1) | first row written (2) | unique violation |
| the same, `doUpdate` | unique violation | fails: "cannot affect row a second time" | last row wins (3) | unique violation; ORA-30926 when the key is stored |
| a conflict clause on insert-select | a `NullPointerException` inside Hibernate (`BaseSqmToSqlAstConverter.visitConflictClause`), HQL and criteria, 6.6 and 7.x, every vendor; without conflict columns only PostgreSQL renders it (`on conflict do nothing`), elsewhere `IllegalQueryOperationException` | | | |

MySQL counts with Connector/J's default found rows. `persist` on an entity enhanced by Hibernate's enhancer (dirty
tracking, a lazy basic attribute), its fields set by reflection before `persist`: one insert writes every set field,
the lazy one included; an unnamed field keeps the no-arg constructor's value and another is NULL, not a column
default; `detach` leaves it unmanaged. H2, PostgreSQL and MySQL on both Hibernate versions.

*Fixed by the spike* (the spec text lands in `api/14` §10 and `reference/90` with M10.2):
- **R-WRT-26**, the id and the `MQ1805` allowlist. Naming a generated id is `MQ1802` because H2, PostgreSQL and
  Oracle accept an explicit `IDENTITY` value without advancing the identity, so a later generated key collides (the
  RFC's "PostgreSQL rejects it" is wrong under `GENERATED BY DEFAULT`). A root `@Version` is never in the model; the
  provider writes its seed, one bind per row. The allowlist is checked on first execution against the generator
  `InsertSupport` reports. Insert-values: assigned, `IDENTITY`, `SequenceStyleGenerator` with any optimizer (MySQL's
  table-backed sequence included), `id.enhanced.TableGenerator`, and UUID (`id.UUIDGenerator`,
  `id.uuid.UuidGenerator`); for all but `IDENTITY` and assigned the engine draws the keys from the provider's
  generator before the statement and writes them as values, Hibernate skipping its own generator for an explicit id.
  Insert-select: assigned (mapped from the source), `IDENTITY`, and `SequenceStyleGenerator` over a physical sequence
  with increment 1. Everything else is `MQ1805` naming the generator class: a pooled sequence (a statement per row,
  except one CTE on PostgreSQL), a table or UUID generator (Hibernate rejects them), and any sequence on MySQL (wrong
  keys on 6.6). Either form: a `JOINED` root, a `@SecondaryTable`, a composite id with generated parts, and `@MapsId`
  (Hibernate writes the id twice or rejects its generator) are `MQ1805`; naming the `@MapsId` id instead works and may
  widen the rule later. `persist` takes every generator and `@MapsId`.
- **R-WRT-29**, rows per statement. Every row of a chunk goes in one statement on every built-in vendor: Hibernate
  renders Oracle before 23 as `insert … select … from dual union all …`, so the RFC's per-row fallback is dropped.
  The version seed counts as one bind per row. `maxValuesRows()` stays (1,000 on SQL Server, unprobed).
- **R-WRT-35**, rendering and count. `ON CONFLICT` on PostgreSQL; `ON DUPLICATE KEY UPDATE` with a row alias on
  MySQL and MariaDB, `doNothing` rendered as a self-assignment, and a `doUpdate`'s `where` as a `CASE` per
  assignment; `MERGE` on H2, Oracle and SQL Server, with the `where` on `WHEN MATCHED`. The count is the provider's:
  rows inserted plus rows updated, except on MySQL, where every conflicting row counts 1 when skipped, filtered out or
  left unchanged and 2 when changed, so `doNothing` counts the rows it skipped. The Javadoc says so and the TCK pins
  it per vendor.

*Decided by the user after the spike* (each contradicts the RFC; M10.2a shapes the stages on them):
1. Hibernate 6.6.58 and 7.4.11 cannot render a conflict clause on an insert-select, so R-WRT-34's "both actions work
   on insert-select as well" and R-WRT-37's insert-select clause do not hold. `onConflict` is on insert-values only;
   an insert-select guards with `notExists` over the target, as this decision already says. Widening later is
   additive.
2. Hibernate 6.6 renders `doNothing` on a `MERGE` vendor (H2 is Tier 1; Oracle too) as a plain insert, so a conflict
   throws a unique violation instead of skipping; 7.x renders it. `InsertSupport` reports whether the provider
   renders `doNothing` for the dialect, and `onConflict(...).doNothing()` throws `MQ1804` on first execution where it
   does not, rather than failing per row at run time.
3. `@MapsId` stays `MQ1805` in both forms, as the RFC has it, even when the model names the id; widening is additive.

→ `api/14` §10 (R-WRT-24 to R-WRT-40), `reference/90` (`MQ18xx`), `vendor/40` R-VND-14, `delivery/62`,
`docs/plan/mvp-plan.md` §11–12, `rfc/0004-bulk-inserts.md`.

**D-117 — Insert API shape (M10.2a review; amends RFC 0004 §3–§7 and D-116).** Built on D-116's three user
decisions; nothing frozen (every type `@Incubating`).
1. *Types.* `ModelInsert<E, M>` is a sealed class permitting `ValuesInsert`; insert-select and insert-values with a
   conflict clause build to it. Insert-values without one builds to `final ValuesInsert<E, K, M>`; persist to
   `final ModelPersist<E, K, M>` (order E, K, M as `ModelQuery`). `E` is the written root; the insert-select source
   is unconstrained. Executor and repository: `long insert(ModelInsert<E, ?>)`,
   `<K> List<K> insertReturningKeys(ValuesInsert<E, K, ?>)`, `<K> K persist(ModelPersist<E, K, ?>)`. Keys from an
   insert-select or a conflict-clause insert, and `set`/conflict/chunking on persist, do not compile.
2. *Key typing* (RFC "Resolved" 1). `K` is a type parameter fixed by the generated `insert(rows)`/`persist(row)` from
   the root's id as the processor sees it (boxed `@Id`, `@EmbeddedId`, `@IdClass`, a `@MappedSuperclass` variable via
   `Types.asMemberOf`), which passes `Class<K>` into the definition. On first execution (D-61) `K` must equal the boxed
   `IdentifiableType#getIdType()` Java type, else `MQ1807` naming `orm.xml`. No id visible: `K = Object` and warning
   `MQ3504`. A composite `K` is the `@IdClass` or embeddable (what `PersistenceUnitUtil#getIdentifier` returns), not
   `PrimaryKey.composite`'s `List<Object>`. Generator strategy stays a run-time check (`MQ1805`, `MQ1807`). Rejected: a
   per-call `Class<K>` (a wrong class compiles, P-2) and processor-only typing (misses `orm.xml`).
3. *`InsertColumns<M, E>`*, a new core type and the type of `INSERT_COLUMNS`: the root `TableField<E, E>` and, in
   declaration order, `<C> add(ColumnField<M, E, C>, Function<? super M, ? extends C>)` with a key flag per column.
   Processor-free entry points (INV-8): `ModelInsert.select(InsertColumns<M, E>, TableField<S, S>)`,
   `ValuesInsert.builder(InsertColumns<M, E>, Class<K>, List<? extends M>)`,
   `ModelPersist.of(InsertColumns<M, E>, Class<K>, M)`.
4. *Row copy (INV-9).* `build()` (or `ModelPersist.of`) reads each row once into an immutable value array; `M` is never
   read again. So `MQ1803` (null row), `MQ1802` (null assigned id) and `MQ1808` (duplicate conflict-key tuple, by
   `equals`) are raised at `build()`.
5. *Insert-select stages* (D-60). `<S> SelectStart<E, M> insertFrom(TableField<S, S>)` (a join `TableField` does not
   compile) → `<Q, C> Mapping<E, M, Q> map(ColumnField<M, E, C>, ColumnField<Q, ?, C>)`, the first `map` fixing `Q` →
   more `map`s, `set(ColumnField<?, E, C>, C)`, then `where(UnaryOperator<Filters<Q>>)` or `all()` →
   `SelectOptions<E, M>`: `chunked(ChunkOptions)`, `persistenceContext(...)`, `build()`. No `onConflict`,
   `keepVersion` or `startAfter`; resume narrows the `where` on the source key. Every target column mapped exactly
   once, checked at `build()` (`MQ1801`).
6. *Insert-values stages.* `ValuesInsert.Rows<E, K, M> insert(List<? extends M>)` offers `set` (null is `MQ1603`; no
   `setNull`), `onConflict`, `chunked`, `persistenceContext`, `build()`; `chunked`/`persistenceContext` move to
   `ValuesInsert.Options`, where `onConflict` is gone. `lockKeys()` is `MQ1801` at `build()`; `commitEachChunk()` with
   `insertReturningKeys` is `MQ1801` at that call, before the flush (`build()` cannot know).
7. *Conflict stages* (insert-values only). `onConflict(ColumnField<M, E, ?> first, ColumnField<M, E, ?>... rest)` →
   `Conflict<E, M>`: `doNothing()` → `ConflictOptions<E, M>`, or
   `doUpdate(Function<ConflictUpdate<E, M>, ConflictUpdate.Action<E, M>>)` → `Upserting<E, M>`. `ConflictUpdate`
   offers `setFromRow(first, rest...)`, `set`, `setNull`, each returning `Assigned` (an `Action`) with more
   assignments and one `where(UnaryOperator<Filters<M>>)` returning a bare `Action`. `Upserting` adds `keepVersion()`
   to `ConflictOptions` (`anyUniqueKey()`, `chunked`, `persistenceContext`, `build()` → `ModelInsert<E, M>`). If every
   filter in the update's `where` is skipped the update applies to every conflicting row (not `MQ1601`). `exists` or
   sub-query filters there are `MQ1804` at `build()`.
8. *Counts.* `insert` returns the provider's count: inserted plus updated where `conflictTargetHonoured()`; elsewhere a
   conflict clause already needs `anyUniqueKey()`, whose Javadoc states that it accepts any-unique-key detection, the
   vendor's count (MySQL: 1 per skipped, filtered or unchanged row, 2 per changed one, at Connector/J's default found
   rows) and the vendor's key collation. `ChunkedWriteException.committedRows()` follows it.
9. *`ChunkedWriteException`* gains `OptionalInt nextRowIndex()` (insert-values only) and `int inDoubtRowCount()`, the
   contiguous chunk from `nextRowIndex`; for insert-select `lastCommittedKey()`/`inDoubtKeys()` hold source ids.
10. *`InsertSupport`* (INV-7, `jpa.spi`, jakarta types only), via `ProviderSupport#inserts()` (default empty):
    `InsertTarget target(EntityManagerFactory, Class<?>)` → `record InsertTarget(IdGeneration id,
    List<String> unsupportedMappings)`, sealed `IdGeneration` = `Assigned | Identity | Sequence(boolean physical,
    int increment) | Table | Uuid | Other(String generatorClass)`; `List<Object> generateKeys(EntityManager,
    Class<?>, int)`; `boolean doNothingRendered(EntityManagerFactory)`; `int providerBindsPerRow(EntityManagerFactory,
    Class<?>)`; `<E> Query insertSelect(EntityManager, Class<E>, List<String>, CriteriaQuery<Tuple>)`;
    `<E> Query insertValues(EntityManager, Class<E>, List<String>, List<List<Object>>, Optional<ConflictClause<E>>)`,
    `ConflictClause<E>` carrying `keyAttributes()`, `doNothing()` and `Optional<Predicate> update(Root<E> target,
    Root<E> excluded, CriteriaBuilder, BiConsumer<Path<?>, Expression<?>> assign)`. The `MQ1805` allowlist lives in
    `jpa` over `IdGeneration` (insert-select `Sequence` needs `physical && increment == 1`). Bind count (D-80): columns
    plus `set` constants plus `providerBindsPerRow` per row, plus the conflict binds as an upper bound (`where` binds ×
    (assignments + 1), plus `set` binds). `model-query-hibernate` ships one `HibernateInsertSupport` compiled against
    6.6 and run on 7.x in the TCK, using only API in both and comparing moved generator classes by name;
    `doNothingRendered` is true on 7+, and on 6.x only for the PostgreSQL and MySQL dialect hierarchies.
11. *`VendorProfile`* (INV-6): `default int maxValuesRows()` = `1_000` (the RFC's `Integer.MAX_VALUE` reversed: a lower
    limit is only slower, and SQL Server resolves to OTHER) and `default boolean conflictTargetHonoured()` = `false`.
    H2 and POSTGRESQL: `Integer.MAX_VALUE`, `true`; MYSQL and MYSQL_CURSOR_FETCH: `Integer.MAX_VALUE`, `false`. No
    per-row fallback (D-116).
12. *Overlap fails closed.* A chunked insert-select whose source or target has an empty `tablesOf` throws `MQ1806`:
    rows written with generated ids above the cursor would otherwise be re-read silently (INV-5).
    The same holds for a source that joins through a link or collection table, which `tablesOf` does not name: a
    many-to-many, an element collection, or a one-to-many not shown by `mappedBy` or a join column to be a foreign key
    on its target. The reason is the unnamed table, not the fan-out, which R-WRT-28 keeps.

RFC text this corrects: R-WRT-33 (`commitEachChunk` check), R-WRT-27 (mismatched source model compiled), R-WRT-26
(the IDENTITY reason; "physical" sequence), R-WRT-35 (MySQL `doNothing` count), R-WRT-36 and R-WRT-29 (no Oracle or
SQL Server profile exists), R-WRT-34 and R-WRT-37 (insert-select conflict). The M10.9 sample's `doNothing` endpoint runs
on its PostgreSQL datasource (Boot 3.4 is Hibernate 6.6, where H2 gives `MQ1804`).
→ `api/14` §10, `reference/90` (`MQ1801`, `MQ1807`, `MQ1808`), `processor/31` §7, `processor/32` (`MQ3504`),
`vendor/40` R-VND-14, `vendor/41`, `rfc/0004-bulk-inserts.md`.

*Amended by M10.2:* item 3's key flag is `InsertColumns.addKey(column, fn)` beside `add`. `InsertColumns.of(root)`
cannot infer `M` from the root, so a hand-written list gives a type witness (`InsertColumns.<M, E>of(root)`); the
generated `INSERT_COLUMNS` (M10.3) hides it. A column of a join, even one naming a model attribute, is not on the root:
`MQ1801` when added, mapped or `set`, `MQ1804` inside a conflict clause. A conflict or `setFromRow` column outside
`InsertColumns`, or named twice, is `MQ1804` at `build()`. Rows are kept as model values, converted when bound (D-37),
so `MQ1808` compares model values by `equals`. AC-WRT-32 (`build()` checks) and AC-WRT-33 (stage shapes) are added
beyond RFC 0004's list.

*Amended by M10.3:* an insert model's columns reuse `MQ3301`, the `@Version` part of `MQ3303`, `MQ3304` and `MQ3305`
with an update model's meaning (INV-10, R-DIAG-04), but `MQ3304` covers what an insert cannot write:
`@Column`/`@JoinColumn(insertable = false)` in place of `updatable = false`, and the inverse (`mappedBy`) side of a
to-one. `@Transient` and `@Child` on an insert model are `MQ3502`: every field is a column (R-WRT-25). `MQ3501` also
covers a `@PrimaryKey` on an attribute that is not the id, and the id named without `@PrimaryKey`.

*Amended by M10.4:* item 2's comparison is skipped where `getIdType()` is null, as Hibernate 6 reports it for an
`@IdClass` root, and `K = Object` passes; an `@IdClass` key still never comes back, since a composite id is assigned
(`MQ1807` from `insertReturningKeys`) or has a generated part (`MQ1805`). Item 10's "only API present in both" has
one exception: whether a composite id generates a part is read from `CompositeNestedGeneratedValueGenerator`'s
private `generationPlans` field (6.6 has no accessor), and the read fails closed: a field missing, inaccessible or of
another type counts as a generated part, so the root is `MQ1805`, never let through.

*Amended by M10.5:* R-WRT-37 leaves a conflict-key tuple holding a `null` out of the `MQ1808` check: SQL `NULL`s
never conflict, and a unique index that treats them as equal (PostgreSQL's `NULLS NOT DISTINCT`) reports its own
constraint error. Item 10's `Sequence` is `SequenceStyleGenerator` itself, compared by class: a subclass is `Other`
(`MQ1805`) for either insert, since an insert-select reads the sequence inside the statement and would bypass the
subclass's own key code. The insert-select statement: a `set` constant is a named criteria parameter the executor
binds, since Hibernate 6.6 inlines `CriteriaBuilder#literal`; a to-one column, written by id, is the target path
`customer.id`, so the select copies the id. A chunked insert-select pages over the source root's id as plain
attribute columns read from the metamodel (the `@Id`, the `@EmbeddedId` components, or the `@IdClass` attributes,
ordered by name), so `lastCommittedKey()` and `inDoubtKeys()` hold the id value, or for a composite id the list of its
component values in that order; `lockKeys()` locks the source rows the key select reads. `MQ1806` compares the target
with the source root and with every entity the select joins, through a `map` or a `where` column at any depth: one
topmost entity type, or intersecting `tablesOf`. A row a chunk writes into a joined table can join a later chunk's
source row, so add to its to-many repeats or change its `where`, which the unchunked statement never sees.

*Amended by M10.6:* R-WRT-28 allows a chunked insert-select whose `where` holds an `exists` or `notExists` sub-query
over the target (no `MQ1806`): a sub-query is not in the select's FROM. Chunked, such a guard gives the unchunked
statement's rows only when correlated on a value unique among the source rows, such as the source id; on a value
several source rows share, a later chunk skips rows an earlier chunk inserted. R-WRT-30's to-one binds its target's id
to the path `customer.id`, as the insert-select copies it, instead of `getReference`. The insert-values statement: each
value is a named parameter that `InsertSupport` creates and binds as its target path's type, since Hibernate infers no
type for an insert's bound values: so a `null` binds typed, and a value an `AttributeConverter`, `@Enumerated` or
`@JdbcTypeCode` maps is written through that mapping, not resolved from its class; a `set` constant is repeated in
every row, one bind per row; a drawn key (sequence, table, UUID) is appended as the id
attribute's value, drawn before each statement on the `EntityManager` that runs it. Rows per statement are
`maxBindParameters()` over the binds of one row (its values, a drawn key and `providerBindsPerRow`), then at most
`maxValuesRows()` and the chunk size (`size`, else the configured `bulkWriteChunkSize`); a chunk is one statement, and
`commitEachChunk()` commits each alone, its `ChunkedWriteException` holding no keys. An empty list still runs the
first-execution and transaction checks, then returns with no flush, clear or eviction.

*Amended by M10.7:* item 10's `InsertSupport` gains `List<Set<String>> uniqueKeys(EntityManagerFactory, Class<?>)`,
the attribute sets the mapping declares unique, which a conflict clause's columns must equal exactly (`MQ1804` on first
execution). Hibernate's reads the id and `@NaturalId` from the persister, `@Column`/`@JoinColumn(unique = true)` from
each attribute's member, and `@Table(uniqueConstraints)` of the entity or a superclass entity (Hibernate maps no other
class's `@Table`), matching the constraint's column names, unquoted and ignoring case, to the persister's or to a
single-column attribute's logical name (its `@Column`/`@JoinColumn` name, else a basic attribute's name), which is how
Hibernate resolves them, so a physical naming strategy that renames columns, as Spring Boot's does, still matches; an
`orm.xml` unique key is not seen, so it fails safe.
`ConflictClause.update` takes an `Assignments` with `value(Path<?>, Object)` and `expression(Path<?>, Expression<?>)`
instead of a `BiConsumer`, so a `set` value is bound as its target path's type, as the rows' values are (Hibernate's
own conflict-action `set` resolves the value's class and fails for a converted one). `insertSelect` gains
`Map<String, Object> constants`: a `set` constant of an insert-select is bound by `InsertSupport` as its attribute's
type, not by the engine's untyped `setParameter`, which failed for an `AttributeConverter` class. Hibernate's binds it
as the attribute's mapped `BasicType` (`findByPath(...).getSingleJdbcMapping()`), since a target path's type is
resolved against the source select's FROM there and binds the wrong type. A conflict update assigning an id attribute
is `MQ1804` on first execution, as `@Version` is; its binds count as item 10 states, the version increment counted
as one assignment and one value. A `setNull` in a conflict update is a `null` value bound as its target path's type,
counted as a `set` bind: a `NULL` literal typed by the attribute's Java class fails in Hibernate for a converted
class. MySQL assigns in order and each `CASE` reads the columns earlier assignments wrote, so an assignment to a column
the `where` reads, the version increment included, renders after the others. That cannot help a `where` reading two
or more assigned columns, which on MySQL silently filters the later assignments on the values the earlier ones wrote.
The user decided: such a `where` (the version increment counted unless `keepVersion()`) is `MQ1804` on every vendor
by default, so a definition behaves alike everywhere; `ModelQueryConfig.conflictUpdateWhereOnAssignedColumns(boolean)`
(`modelquery.bulk-write.conflict-update-where-on-assigned-columns`, default false) opts in where it is correct; and
`VendorProfile.conflictWhereSeesEarlierAssignments()`, true by default so a third-party profile fails safe, false in
the built-in `H2` and `POSTGRESQL` profiles and true in `MYSQL`, `MYSQL_CURSOR_FETCH` and `OTHER`, keeps it `MQ1804`
where the opt-in would still be wrong. The check runs on each execution, after the first-execution checks, rather
than once per factory, since the option belongs to the executor and two executors on one factory may differ. For
the same reason the R-WRT-36 check (`conflictTargetHonoured() || anyUniqueKey()`) also runs on each execution, since
the profile is the executor's.

*Amended by M10.8:* `persist` reuses an embeddable the root's no-arg constructor already set and instantiates one only
where it left `null`, so the embeddable's other attributes are, like the root's, as the constructors leave them. The
record or constructor-only embeddable check (`MQ1805`) runs with `MQ1807` on first execution, over every embeddable on
a column's path, before the `MQ2501` check. `ModelPersist` gains the `@EngineFacing` `attributes()` and
`attributeValues()`, the dotted column names and their converted values, which the executor sets; nothing new is API.

*Amended at the M10 gate:* a join through a collection table (`@ManyToMany`, `@ElementCollection`) is not checked for
overlap; `chunked` fails closed with `MQ1806` on it.

**D-118 — Entity writes (RFC 0005, M11.1 review; amends D-14, D-85, D-116 and P-5).** The D-111 adopter's audit runs
as Hibernate event listeners, which a bulk statement never reaches, so a bulk update or delete on an audited table
silently loses audit records. Entity mode is the second exception to D-14 after `persist`, accepted because it keeps
the entity hidden and reuses the filter DSL, change sets and chunking, not to duplicate JPA: rows are loaded by key per
chunk, changed through the metamodel and flushed, so every listener, callback and audit library runs unchanged. The
persistence context follows `PersistenceContextMode` rather than detaching only what was loaded, which would detach a
caller's own managed instance. `persist` may return a query model built from the flushed entity, with no second
select, and refuses what it cannot fill rather than falling back to one. Server-set columns are `WriteAssignment`s per
entity on the config, since a per-model annotation must be repeated on every model and a forgotten one is the bug it
fixes; an explicit `set` wins. Rejected: a write-event SPI (every listener library would need an adapter, and a bulk
statement has no old state without an extra select), an entity mode for inserts (`persist` in a loop is the same
cost), `IDENTITY` keys from a multi-row insert (outside JPA, and MySQL's key arithmetic depends on
`innodb_autoinc_lock_mode`), saving a parent with its children (cascade through an insert model, deferred past 1.0),
and a `returning(...)` builder stage (it would retype the builder). D-85: `throughEntities()`, the `persist` overload,
`WriteAssignment`, `WriteKind` and `ModelQueryConfig.writeAssignments` join the incubating bulk-write types. D-111:
M11 ships entity writes as 0.4.0, and the freeze review and the D-85 freeze move to M12, which waits for the adopter
to run 0.4.0 in production.

*Placement (M11.1 review).* `throughEntities()` is an options-stage method, also on each `Resumable` stage, and the
incompatible options are `MQ1610` at `build()`, whatever the call order. `setExpression` precedes the row choice and
`update(changes)` returns the assignment stage, so a separate stage could not make them unexpressible without doubling
the update stage types. Assignments name a string attribute path and a `Class<A>`, checked per root on the first write
per factory (a `ColumnField` needs a model the server-set column is kept out of; a static `SingularAttribute` is null
before bootstrap; a config can serve several factories). They live in `jpa` and match the named class and its
subclasses. `persist` returns a model through a `ModelQuery<E, ?, R>`, not a `SelectSet`, which carries neither the
root nor the mapper.

*Addendum (M11.2).* An application's own `ModelQueryConfig` bean that drops a `WriteAssignment` bean fails startup
with `MQ4006`, as a dropped `VendorProfile` bean does (`integration/50` R-SPR-13).

*Addendum (M11.3).* In the caller's transaction an `OptimisticLockException` from an entity-mode flush reaches the
caller unwrapped, as any failure of a write that does not commit per chunk does; only a `commitEachChunk()` write
wraps it in `ChunkedWriteException` (R-WRT-20, R-WRT-46). With `commitEachChunk()` under `CLEAR` the caller's
`EntityManager` is also cleared once after the last chunk, as a bulk write clears it after its last statement, since
its managed copies of the written rows are stale; under `KEEP` they stay stale, as after a bulk write (R-WRT-45). The
query timeout applies to the key select and the load; the flush's statements get none, as JPA has no portable
per-statement hint (R-WRT-45). `ModelUpdate.buildEntityLoad`, `assignedAttributes` and `assignedValues` join D-72's
engine-facing members.

*Addendum (M11.4).* The M11.3 decisions hold for a delete `throughEntities()` as well: its failure in the caller's
transaction reaches the caller unwrapped, `commitEachChunk()` under `CLEAR` clears the caller's `EntityManager` once
after the last chunk, and the query timeout applies to the key select and the load, not to the flush.
`ModelDelete.buildEntityLoad` joins D-72's engine-facing members.

*Addendum (M11.5).* A `persist` returning query's `where` or `having` counts as present only when it recorded a
filter, so one whose `Optional` filters were all skipped is not `MQ1809`: it would add no predicate to a read either. A
root column naming an association itself, typed as the target entity, is `MQ1809`, whose message says to select the
target's id through a join instead, since the entity holds only an uninitialized reference. `ModelQuery.checkReturning`
and `mapReturning` join D-72's engine-facing members.

*Addendum (M11.6).* Write assignments are checked on the first update, insert or `persist` per root per factory for
each configured list, never on a delete, which applies none; `MQ1611` and `MQ1612` are `ModelQueryDefinitionException`s
like every `MQ1xxx`. A supplier is called only where its value is written: not for an update that writes nothing or an
insert-values of no rows, nor for an attribute the definition sets itself, and an insert and its `doUpdate` share one
call. A bulk update sets the assignments after the version increment; an insert-select selects each as a bound
parameter after the `set` constants; a `doUpdate` counts an assignment's binds, MySQL's `CASE` repeat included, and
one its `where` reads goes last and counts toward R-WRT-34's limit of one such column. `ModelInsert.conflictUpdateAdds`
joins D-72's engine-facing members, and `buildConflictUpdate`, `conflictBinds`, `conflictRepeatedBinds` and
`conflictWhereReadsAssigned` take the assignments' paths.

→ INV-1, P-5, `api/14` §11 (R-WRT-41 to R-WRT-49), `reference/90` (`MQ1610`–`MQ1612`, `MQ1809`), `integration/50`
R-SPR-10, `delivery/62`, `docs/plan/mvp-plan.md` §M11, `rfc/0005-entity-writes.md`.

**D-119 — Entity-mode writes on proxies and enhanced entities (M11 gate review; amends R-WRT-42, R-WRT-43, R-WRT-45,
R-WRT-47, R-WRT-49 and D-118).** An entity-mode update set each assignment with a reflective field write on whatever
instance the load returned, and two ordinary cases defeated it silently while the count still said matched. The load
hands back the uninitialised proxy the persistence context already held for a matched row (a caller's `getReference`,
or a lazy to-one), so the write landed in the proxy's own copy of the field: no `UPDATE`, no `@PreUpdate`. A
bytecode-enhanced entity's inline dirty tracking never sees a reflective write, so its flush wrote nothing either.
Under `CLEAR` the engine now also clears the context right after R-WRT-15's flush, which a caller cannot tell from the
first chunk's own clear, and leaves the first load no proxy to return. A loaded instance whose class is no mapped
entity class, under `KEEP` or not, is replaced by the instance behind it through the provider; with no provider able
to, the update throws `MQ2503` before it changes any entity of the chunk rather than count a row it did not write.
Assignments go through the provider's attribute access where it has one, so enhanced dirty tracking, lazy-attribute
interception and embeddable owners see them; the reflective write stays the fallback, and its Javadoc names the
enhanced or woven change tracking it cannot see. Both are `ProviderSupport#entityWrites()`, an
`Optional<EntityWriteSupport>` empty by default, in `jpa.spi` with `jakarta.persistence` types only (INV-7);
`model-query-hibernate`'s uses `Hibernate.unproxy` and the persister's property access, and marks a changed attribute
dirty on a self-tracking entity, since that property access alone does not. A delete needs neither:
`EntityManager#remove` takes a proxy. Rejected: refusing every proxy, since a caller's `getReference` is ordinary JPA
and JPA has no portable way to reach the instance behind one. D-85: `ProviderSupport#entityWrites()` and
`EntityWriteSupport` join the incubating bulk-write types.

*Subclass assignments.* A write assignment naming a strict subclass of a write's root (`CardPayment` under a `Payment`
root, `SINGLE_TABLE`) is `MQ1611` on that root's first write instead of skipped: the write reaches the subclass's rows
too, and one statement cannot apply the assignment to only those, so skipping it silently lost the column. One naming
an unrelated class is still skipped, so one config serves every root.

*Provider write rules.* Entity mode writes through the provider, so the mapping's own write rules hold: a
`@Column(updatable = false)` attribute or a Hibernate `@Immutable` entity, an `UPDATE` write assignment on one
included, is written by a bulk update but not by entity mode, while the count still says matched (R-WRT-44). The
Javadoc of `throughEntities()` and the user guide say so.

→ `api/14` §11 (R-WRT-42, R-WRT-43, R-WRT-45, R-WRT-47, R-WRT-49), `vendor/40` R-VND-14, `reference/90` (`MQ1611`,
`MQ2503`).

**D-120 — Selected fields on the model (`@Selected`; amends D-85 and D-118).** A row cannot tell an unselected
column from a selected one that is `NULL`: a record gets `null` (R-GEN-06), a class field keeps its initialiser (R-GEN-09),
and only `afterMap` with `Row.isSelected` could tell them apart, which needs per-query wiring and fails for a record. A model may declare
one `@Selected SelectSet<M>` field or record component, `M` being the model itself. "Selected" means the row selected
it, even when its value is `NULL`. The generated mapper fills it, never with `null`, with every column, expression and
aggregate constant of `Q<M>` that the mapper reads, joined columns at any depth included, and that the row selected.
Keys and ordering, group, fetch-plan and presence keys the engine adds count, because the field holds them; the set is
therefore not the caller's own `SelectSet`. Filter-only columns never count, since no field holds them. A nested
`@Join` or `@Child` model with its own `@Selected` field fills it from its own row; an empty `Optional` builds none. The
mapper fills it through `SelectSet.selectedIn(Row)`, the subset of the set `row.isSelected` accepts, in the set's order, which keeps a
single-entry memo keyed by a selection bit mask, so every row of a query shares one instance and the memo is not
observable (INV-9). `SelectSet` gains a typed `contains(SelectField<M, ?>)` (P-2), exact as `Row.isSelected` is and never
through a converter, and set-semantics `equals`, `hashCode` and `toString`, so records holding one stay comparable.
`@Selected` targets `FIELD` and `RECORD_COMPONENT`; the processor checks the field type by qualified name, so the
annotations module does not depend on `core` (INV-7). `MQ3020`: the type is not exactly `SelectSet<M>`, or a model has
two. `MQ3021`: combined with another field annotation. An update model (`MQ3302`) or insert model (`MQ3502`) refuses it.
Rejected: a narrower read-only type (one more type to freeze, P-5); only the model's own fields (`contains` of a joined
column would compile and be silently `false`, INV-5); a `Row` method exposing the selection (leaks the `@EngineFacing`
`RowSelection`); computing the set in each generated QModel (duplicated logic); `afterMap` only (no records); `@Populated`
and `@Loaded` (the latter clashes with fetch-plan "unloaded"). D-85: `@Selected`, `SelectSet.contains` and
`SelectSet.selectedIn` stay `@Incubating` through 1.0; `SelectSet` equality freezes with `SelectSet`. Ships as 0.5.0 in
M12; the freeze moves to M13. → `api/10`, `api/11` R-QRY-05, `processor/30`, `processor/31`, `processor/32`
(`MQ3020`, `MQ3021`, `MQ3302`, `MQ3502`), `reference/90`, `delivery/61`, `delivery/62`, `docs/plan/mvp-plan.md` §M12.

**D-121 — Field lookup by name (`FieldIndex`, `Q<M>.fields()`; RFC 0006).** Every query model generates a static
`fields()` returning a `FieldIndex<M>`, held in a private nested holder class so it is built on first use and a call
during `Q<M>`'s own initialisation fails loudly (INV-5). The index is keyed by kind: select fields, filter-only columns,
column sets and children. Core derives each key from the constant, with the tier-1 rule `orderedBy` uses (R-QRY-14)
through one shared helper: a property path, else an attribute path (D-55); an expression's or aggregate's `named`
property, else its name. `AggregateField` gains `named`, outside `equals` (R-AGG-01), emitted by the processor and
matched first by the sort's aggregate tier. Join sets are keyed by their join's property path; `ALL` and `DEFAULT` by
name. The vocabulary is a subset of the sort's. A filter-only column sharing a key is left out with the warning
`MQ3022`, never an error, since such models compile on 0.5. `resolve` never throws and reports unknown names; `only`
narrows sets to the fields it keeps and throws `MQ1105` on a name it doesn't hold. The builder is public
`@Incubating`, not `@EngineFacing`: generated code in users' jars is a binary contract. Rejected: aliases (the API's
naming, kept in the app), a `FIELDS` constant (clashes with a field named `fields`), an eager static field, an
untyped `eq(ScalarField<M, ?>, Object)` (P-2), value parsing and a field grammar (a later RFC), child sub-fields and
Spring binding (not in 0.6). Ships as 0.6.0 in M13. → `rfc/0006`, `api/10` R-COL-23/24, `api/11` R-QRY-14,
`processor/31` R-GEN-32/33, `processor/32` (`MQ3022`), `reference/90` (`MQ1105`), `delivery/61`,
`docs/plan/mvp-plan.md` §M13.

**D-122 — A `java.util.Date` column matches the `java.sql` type the provider reports (amends R-COL-08 and D-20).** JPA stores a
`Date` attribute as a `DATE`, `TIME` or `TIMESTAMP`, and Hibernate reports it as `java.sql.Date`, `Time` or
`Timestamp` (`@Temporal`, defaulting to `TIMESTAMP`), while the processor reads the Java field's declared `Date`. A model
mirroring its entity compiled and then failed `MQ1001` at first use. The run-time check now accepts any of the three for a
column whose attribute type is `java.util.Date`; each is a `Date`, so `Row.get` returns it as the field's type and a
filter binds a plain `Date`, which the provider takes. The processor keeps reading declared types, so it holds no
provider's typing rules and stays right for a provider that reports `Date` itself. `MQ1001` qualifies the two type names
when their simple names agree. The check keys on the column's attribute type, so a hand-written `Date` column with
no converter over a declared `Timestamp` attribute now passes too; it reads a `Timestamp`, which is a `Date`. A
`ColumnConverter` whose attribute type is `Date` is given the `java.sql` instance, on which `toInstant()` throws for
`java.sql.Date` and `Time`; it reads `getTime()` instead. The same rule and naming apply to an expression's resolved
type (`MQ1507`, a `coalesce` over `Date` columns) and to `Agg.of`'s (`MQ1405`). An insert-select types a constant's parameter
as its target attribute's metamodel type where that is one a `Date` column reads, so a `Date` constant on a `DATE` or
`TIME` attribute is not taken as a timestamp. Rejected: deriving the `java.sql` type in the processor from `@Temporal` (Hibernate's
rules in a provider-neutral processor, blind to `orm.xml` and `@JavaType`, and models would have to declare `java.sql`
types), as an optional processor module (a new SPI, and one model compiling two ways), and built-in converters from
`Date` to each `java.sql` type (never chosen while both sides read `Date`; the `DATE` and `TIME` ones truncate, so
they could not be ordered). A wrong `java.sql` model type stays a first-use `MQ1001`, not a compile error. → `api/10`
R-COL-08, R-COL-17, AC-COL-28; `api/13` R-AGG-02.

*Amended by D-389:* a write assignment declared `java.util.Date` is accepted too.

*Amended by D-424:* a model column also uses the stored type for writes and attribute filters.

**D-123 — Fewer models, fewer calls (`generateInserts`, `one`, `first`, `one(q, key)`; RFC 0007).** `@QueryModel`
gains `generateInserts`, the insert twin of `generateChanges`: it generates `INSERT_COLUMNS`, `insert`, `insertFrom`
and `persist` on the query model, each `@Incubating`, so a screen that reads and creates one row shape keeps one
model. It writes root columns only and leaves out `@Join`, `@Child`, `@Computed`, `@Selected`, `@Transient` and
filter-only fields, to-one columns, version columns, columns an insert can't write and generated ids, listing each in
the `INSERT_COLUMNS` Javadoc. It writes no foreign key: a query model cannot name one as a scalar (`MQ3002`, D-44), so
a model that sets one keeps its own `@InsertModel`. `addKey` follows the root's id, not `@PrimaryKey`; a non-id
`@PrimaryKey` is written with `add`. `MQ3505` refuses a grouped model or one with no writable root column;
`MQ3503` is unchanged. The executor gains `one(q)`, `first(q)` and `one(q, key)`, and the repository `findOne`,
`findFirst` and `findByKey`, delegate-only (R-SPR-01). `one` renders `list`'s statement with a limit of 2, throws
`MQ2003` on a second row before the fetch plan runs, and counts `list` rows, so a predicate-only to-many join gives
`MQ2003` naming the join and pointing at `Filters.exists`. `first` appends the key, or the group keys for a grouped
query, as a tie-breaker after any `orderBy`, with explicit `nullsLast` only for a column that can be NULL (an
`@Id` or non-optional column sorts plain ascending, so an index can serve `LIMIT 1`); neither an `orderBy` nor a key is `MQ2203`, except on
an aggregate-only query, which has one row. A
key passed to `one(q, key)` converts as in `whereKey`; a `null` key or component, or a wrong component count, throws
`IllegalArgumentException`, and a keyless or grouped query is `MQ2203`. The methods are abstract on the `@Incubating`
interfaces (R-REL-07, D-110), not defaults: a default on `list` would run the fetch plan on the extra row. Rejected:
allowing `@QueryModel` and `@InsertModel` together (clashing generated members), writing foreign keys from a query
model, `first` in natural order or without a tie-breaker (a different row per vendor), `one` at a limit of 1 (hides
the duplicate) or deduplicating by key (hides a real second row, INV-5), a nullable return or a throwing `getOne`.
Ships as 0.7.0 with D-122. → `rfc/0007`, `processor/30` R-PROC-26, `processor/31` R-GEN-34, `processor/32`
(`MQ3501`, `MQ3504`, `MQ3505`), `api/11` R-QRY-03, `engine/20` R-EXE-12, `reference/90` (`MQ2003`, `MQ2203`),
`integration/50` R-SPR-15, AC-SPR-18, `delivery/61` R-REL-07.

**D-124 — Neither change set nor insert writes a to-one from a query model (amends D-70 and R-GEN-19; clarifies
D-123).** A query model cannot name a foreign key as a scalar (`MQ3002`, D-44), so a column over a to-one holds the
target entity, whole (`MQ3016`) or converted (`MQ3014`). The engine writes a to-one only by its id type (`MQ1001`), so
the setter `generateChanges` generated for such a column could never succeed, nor could `from` copying it.
`generateChanges` now leaves a to-one column out as `generateInserts` does, and the change set's Javadoc names it with
the reason; the column is still read. An `@UpdateModel` or `@InsertModel` still writes a to-one by id (R-GEN-19,
R-PROC-23). A model that writes a foreign key keeps one of those, or reads an entity that maps the column twice, the
association `insertable = false, updatable = false` and a basic attribute beside it, which both flags write as a plain
column. A whole-entity or converted to-one column (on the root, an `@Join`ed table or a child root, not inside an embedded
value) is read through a LEFT join of the association in every clause of a read (`api/10` R-COL-25), never the implicit inner join of `root.get`, so a row with a `NULL` foreign key
reads back with `null` rather than being dropped; a bulk write takes no join and is unchanged. A converter is never
given that `null`. No new code and
no opt-in: rejected are a `writeForeignKeys` member, a per-field opt-in, and cascading writes
into `@Join` or `@Child` (deferred past 1.0 by D-118; D-14, INV-1, INV-5). → `processor/30` R-PROC-19, `processor/31`
R-GEN-19, R-GEN-21, AC-PROC-20, AC-GEN-28, Q-14. Amended by D-136: a column of the target's id type over a to-one
reads its foreign key (R-COL-29), and `generateChanges`/`generateInserts` write that id form; the whole-entity and
converted forms stay left out. Amended by D-137: a runtime `groupBy` on a whole-entity to-one column is
`MQ1410`.

**D-125 — Insert columns a database fills (`@Generated`, `@ExcludeFromInserts`; RFC 0008 §1-§2).** `generateInserts`
wrote every writable root column, so a `null` overrode a `DEFAULT`. R-PROC-26 now also leaves out a non-id root column
whose attribute carries `org.hibernate.annotations.Generated` with `writable = false`, an empty `sql` and `INSERT`
among its events (its `value` when present and not `INSERT`, Hibernate 6, otherwise its `event`), read by full name
with `getElementValuesWithDefaults`; an unresolved annotation type leaves the column written. Every timestamp
annotation stays written: Hibernate writes a DB-sourced one itself, but an SQM insert applies only the id generator and
the version seed, so leaving it out would write `NULL`. The new `@Incubating` field annotation `@ExcludeFromInserts`
(R-PROC-27, `CLASS` retention, no elements, no constant) leaves any other column out of `INSERT_COLUMNS`, `insert`,
`insertFrom` and `persist` while the model still reads it; the server-time recipe is `insert(rows).set(CREATED_AT,
now)`. Under `persist` an excluded column gets the no-arg constructor's value. `MQ3506` refuses it on a model without
`generateInserts`, on an `@UpdateModel` or `@InsertModel` (an accepted no-op would read as excluded while `NULL` is
written; relaxing later is compatible, the reverse is not), and on a field R-PROC-26 already leaves out; on a
`@Selected` field it is `MQ3021`, on a grouped model only `MQ3505` applies, and on an assigned id `MQ3501` gains a
message. Declined: `@ExcludeFromChanges` (a change set writes only the fields set on it, and "read but never patch" is
authorization, given by a per-endpoint `@UpdateModel`, R-PROC-19), a run-time `skipNulls` (P-3; per-row statement
shapes break the batch and R-WRT-33's key order; SQLite), `InsertColumns#without`, a string list on `@QueryModel`,
skipping every `@ValueGenerationType` or DB-sourced timestamp, and honouring `@ColumnDefault`. A 0.7.0 model whose
entity has such a `@Generated` column stops writing it (`delivery/61`). Ships as 0.8.0 with D-126. → `rfc/0008`,
`processor/30` R-PROC-26, R-PROC-27, `processor/31` R-GEN-34, `processor/32` (`MQ3501`, `MQ3021`, `MQ3506`),
AC-PROC-21, AC-PROC-22, AC-GEN-29, AC-DIAG-13, AC-WRT-40.

**D-126 — Reading many keys (`byKeys`, `findAllByKeys`; RFC 0008 §3).** The executor gains `byKeys(q, keys)` and the
repository `findAllByKeys(q, keys)`, abstract and `@Incubating` (R-REL-07), returning an unmodifiable `Map<K, M>` in
the keys' first-occurrence order; a key with no row, or one `q`'s filter excludes, is absent. Keys convert as in
`whereKey`; rows are matched back by the converted attribute value, every distinct caller key that matched gets an
entry (two keys converting to one value share one model, `afterMap` once), and a row matching no requested value (a
case-insensitive or padding collation, a `BigDecimal` scale) is the new `MQ2005` rather than a silent drop. The keys
are chunked as R-PAG-07 step 2 chunks its keys, without `primaryKeyFirstBatchSize` (`api/12` R-FLT-09's third
library-built key list), each statement built in `Phase.MODEL` so a customizer filters it as it filters `one(q,
key)`; `MODEL_BY_KEYS` would pass caller keys a tenant filter on `MODEL` should stop. All chunks are read and checked
(`MQ2003` for a key matching two rows) before any row is mapped, and the fetch plan runs once. Checks before the
empty-keys shortcut: `NullPointerException`, `MQ2203` (no primary key), then key conversion. An `orderBy` is ignored,
no statement renders one (chunks can't be ordered across statements, and the map is in key order), and the call logs
a `WARNING` once per `ModelQuery` (per definition since D-201), so one definition serves `list` and `byKeys`. `count`, `one(q)` and `one(q, key)`,
which ignored an `orderBy` silently, now log the same way when called directly (not `page`'s own count), and both
`one` methods stop rendering it (amends R-EXE-05, R-EXE-12). Primary-key-first's `readByKeys` is not reused as it
stands, since it skips unmatched rows. Rejected: `List<M>` (missing keys silent), ordering within chunks (order
changes past one chunk), refusing an `orderBy` (a `list` definition would need an unordered twin), ignoring it silently, overloading `one(q, Collection)` (a composite key is a `List`, a keyless query's key is
`Object`), and translating `MQ2003` into Spring's `IncorrectResultSizeDataAccessException` (D-50, INV-8; the Spring
guide shows a user-side `PersistenceExceptionTranslator` on `code()`). → `rfc/0008`, `engine/20` R-EXE-05, R-EXE-12, R-EXE-13,
`integration/50` R-SPR-15, `api/11` R-QRY-03, R-QRY-10, `api/12` R-FLT-09, `api/15` R-FCH-05, `reference/90`
(`MQ2003`, `MQ2005`, `MQ2203`), AC-EXE-14, AC-EXE-15, AC-SPR-19.

**D-127 — Row locks on reads (`RowLock`; RFC 0009).** A row lock is part of the query definition: `RowLock` is
exclusive or shared × a wait policy (`WAIT`, `NO_WAIT`, `SKIP_LOCKED`), set by `ModelQuery.Builder#lock` or
`ModelQuery#withLock`, `@Incubating`. It is applied only to the statement that returns rows, of a query that reads its
root table alone, through the new `ProviderSupport#locks()` SPI (`LockSupport`). That SPI reports what it renders and
disables follow-on locking; whether a lock renders is a provider fact, as in D-117 (Hibernate 6.6 drops `NOWAIT` and
`SKIP LOCKED` on H2, and 7.x drops them on H2 for `shared()`, so `rendered` decides per strength × wait; on PostgreSQL
`exclusive()` renders `FOR NO KEY UPDATE`). A lock whose wait would be dropped, or that would be deferred (follow-on locking), is refused; a shared lock widened to exclusive (H2's `for update`) keeps its guarantee and is accepted (amended at the M18 gate): `MQ1209` for a
grouped query, `MQ2211` for the read or the statement shape (any join; paging, `count`, `stream`, export; `one(q)` with
skip locked), `MQ4010` for the provider (no `locks()`, an unrendered lock, a multi-table root), `MQ1809` for `persist`
returning. A locked read needs a transaction (`MQ2102`); database lock exceptions pass through unchanged (INV-1). Tier 1
only; MariaDB stays Tier 2 (D-81). Rejected: an `UPDATE`/`NO KEY UPDATE`/`SHARE` strength set (PostgreSQL cannot get a
true `FOR UPDATE` per query), chained `skipLocked()`/`noWait()` (P-2), a per-call lock argument,
`VendorProfile#applyLock` (would name Hibernate hint values, INV-7), locking joined queries (every joined table locked,
or an outer join read unlocked), and a `TypedQueryCustomizer` hook. → `rfc/0009`, `api/11` R-QRY-17, `engine/20`
R-EXE-14, `engine/21`, `vendor/40` R-VND-15, `vendor/41`, `api/14` (`MQ1809`), `reference/90` (`MQ1209`, `MQ2102`,
`MQ2211`, `MQ4010`), `integration/50`, AC-QRY-16, AC-EXE-16, AC-EXE-17, AC-VND-13, AC-PRF-10.

**D-128 — Literal filters and bound function arguments (RFC 0002, trimmed).** A literal filter is `Filters.compare`
or `in`/`notIn` against `Expr.constant`; `Filters` gains fixed-arity field forms `in(col, a, b)`, `in(col, a, b, c)`
and the same for `notIn`, with the value forms' semantics, `@Incubating`. An enum or converted constant is
`Expr.constant(ColumnField typedBy, C value)`: the value goes through the column's converter (`MQ1308`) and the
attribute's JPA mapping through an optional `ProviderSupport` capability reached from core by a `JoinContext` hook
(INV-7), and must store as a `String`, `Number` or `Boolean`, else `MQ1508` (also for a provider without the
capability); `typedBy` is a type witness, part of equality, never a column of the expression. `Expr.value(C)` binds a
function argument as a statement parameter on every statement that renders it; `null` and `Optional`, `Collection` or
`Map` values are `MQ1502`. Constants stay definition text (R-COL-18): each distinct constant is a distinct statement,
so per-request values use `Expr.value`. A column-typed constant is operand-only (a comparison or `in` operand), else
`MQ1508`. The `notIn` field form's `OR col IS NULL` can stop a partial index's predicate from matching; a plain `NOT IN`
is `not(g -> g.in(col, a, b))`. Rejected: `eq`/`ne`/`lt`… field overloads (D-115; a field-form `ne` would
include `NULL` rows where a partial-index predicate needs `<>`), varargs `in` (no `@SafeVarargs` on an interface
method, D-87), a `List` form (a raw `List` binds to `in(col, Collection)`), a public `bind` on `JoinContext`, and
`CAST(? AS type)` syntax (deferred; M19.2 spikes function-style casts). RFC 0002's draft ids (R-FLT-15..26,
AC-FLT-12..24, MQ1303–MQ1306, D-19 as drafted) were never assigned. → `rfc/0002`, `api/10` R-COL-26, R-COL-27,
`api/12` R-FLT-19, `vendor/40`, `reference/90` (`MQ1502`, `MQ1508`), AC-COL-31, AC-COL-32, AC-FLT-20.

**D-129 — Returning writes and conflict extensions (RFC 0010).** `updateReturning`, `deleteReturning` and
`insertReturning` return the written rows through a `ModelQuery` (not a `SelectSet`, R-WRT-48), mapped by
`ReturningColumns`. The statement stays the engine's own mutation; the provider translates it and adds the vendor's
returning form, a `VendorProfile` fact (`SUFFIX` on PostgreSQL and MariaDB delete/insert, `DELTA_TABLE` on H2), through
`ProviderSupport#returning()`. A vendor or provider without it is `MQ4011` before any statement; nothing is emulated
(R-VND-10). The Hibernate translation uses internal types behind one probed adapter per Hibernate line, with a
declared tested range, a first-use check of the translated SQL (`MQ4011` on mismatch) and a nightly canary build.
`ConflictUpdate.setExpression` sees the stored and incoming rows. R-WRT-34 is amended: `onConstraint(name)` and an
arbiter predicate `onConflict(cols).where(…)` (literals through D-128's `ConstantRenderer`, root columns and plain
comparisons only) are offered on PostgreSQL and refused elsewhere (`MQ1804`). `Expr.nextval(seq)` is a profile fact
`sequences()` plus a provider renderer reached by a `JoinContext` hook, refused on MySQL and outside select, assignment
and insert-value positions (`MQ1509`). Rejected: a library SQL renderer for writes (P-5), key-first emulation
(R-VND-10), a `SelectSet` parameter (R-WRT-48), a `VendorProfile` SQL hook for sequences (R-VND-11). → `rfc/0010`,
`api/14` R-WRT-34, R-WRT-48, R-WRT-50..52, `api/10` R-COL-28, `engine/20`, `vendor/40` R-VND-17, `vendor/41`,
`reference/90` (`MQ4011`, `MQ1509`, `MQ1804`, `MQ1809`), AC-WRT-42..45, AC-COL-33, AC-VND-14, Q-15.

*Amended by D-371:* `deleteReturning` is refused for soft-delete and collection-owning entities.

**D-130 — Write expressions through `setExpression(column, ExpressionField)` (M20.5).** Amends D-129's `nextval`
positions: M20.4 ships `Expr.nextval` in a select only. A write takes an `ExpressionField` through
`setExpression(column, ExpressionField)` at four sites, the update assignment, the conflict assignment, the insert
values and the insert-select columns, restricted to column-free, bind-free expressions (new `MQ1613`), and rendered in
the provider's own Criteria statement, not a library SQL renderer (P-5). Insert values go through a per-row
expression-factory default on `InsertSupport`. The existing hooks take a `CriteriaBuilder` expression, which an
`ExpressionField` cannot be passed to, so a separate overload is needed. Built in M20.5, after a spike of
`HibernateCriteriaBuilder.sql` inside DML on both Hibernate lines. → `rfc/0010` §4, `api/10` R-COL-28, `api/14`
R-WRT-53, `reference/90` (`MQ1613`), AC-WRT-46.

**D-131 — No locked sub-select write.** No locked sub-select write until a supported Hibernate API can put a lock on a
subquery or a CTE in DML: Criteria subqueries carry no lock, PostgreSQL `IN (SELECT … LIMIT n FOR UPDATE SKIP LOCKED)`
can over-claim, MySQL refuses it (1235/1093), and chunking/`commitEachChunk` would release or re-run the lock. Claiming
rows stays two statements in one transaction: a locked key read, then a `whereKeys` write read back by `updateReturning`
or `byKeys`. → `rfc/0010` §1, `api/14` R-WRT-50, AC-WRT-47, Q-16.
**D-132 — Pre-statement capability checks for M20 SPIs (M20 gate, 2026-10-13).** Every provider capability M20 refuses
on is asked through an explicit `@Incubating` default method that the executor calls before the flush (INV-5):
`InsertSupport.arbiterRendered(EntityManagerFactory, Class<?>, List<Condition>)` (default false, `MQ4011`; the
Hibernate one also renders the arbiter literals, so `MQ1508` fires there), `InsertSupport.computedValuesRendered(
EntityManagerFactory)` (default false, `MQ1613`; replaces reflection override detection) and
`ReturningSupport.check(EntityManagerFactory, Class<?>, List<String> attributes)` (default no-op; Hibernate refuses
`MQ1809` for an attribute not on the written table). Rejected: reflection override detection, brittle under delegation;
refusing at statement build, which is after the flush and breaks INV-5. A moved Hibernate type outside `..internal..`
surfaces as a `LinkageError`, now caught and refused as `MQ4011`. The first-use check of an arbiter upsert is recorded
by the statement before its literals are spliced in, so one statement shape is one entry. A `distinct()` query
selecting an `Expr.nextval` is `MQ1509`, as a group key over one is. Amends D-129 and D-130. → `api/10` R-COL-28,
`api/14` R-WRT-50, R-WRT-52, R-WRT-53, `vendor/40` R-VND-14, R-VND-17, `reference/90`.

*Amended by D-371:* the returning capability check also takes the statement kind.

**D-133 — Target vendors and a portability dry run (RFC 0011, accepted 2026-10-13).** An application declares its
target vendors and startup fails with `MQ4012` when the connected vendor is not one of them. Portability is decided by
a dry run, not by the processor: the real executor on a dialect-booted factory over a stub `DataSource` decides the
refusals the spec places before any statement (Q-17 lists the rest), with no container and no second implementation.
The stub records JDBC access per call and denies by default; a call is portable on a target only if it reached a
statement with no refusal. A call that reaches none, refuses after one, or throws anything else fails the check. The
harness boots with application-supplied properties, refuses an explicit `vendor(...)` (stripped, not refused: D-138) and targets outside a
declared list, and substitutes its own `ChunkTransactions`. `offlineProperties(DatabaseVendor)` returns `Optional`; empty is
`MQ4013`. The dry run lives in a new test-scope module on `jpa` (INV-7 amended); `model-query-test` stays core-only
(D-98). Rejected: processor checks and a pure refusal function. Amended at M23 kickoff (2026-10-14) after the
architect review: the INV-5 premise (loud over silently wrong, not every refusal before a statement), the five
outcomes, the recording stub, unit fidelity, the Spring `BeanPostProcessor` check, the factory cache key. M23,
0.9.0. → `rfc/0011`, `reference/90`, `delivery/61`, Q-17, Q-18.
*Spike (2026-10-14).* Hibernate 6.6.58 and 7.4.11 boot the TCK unit (39 entities: sequences, table and identity
generators, `@Formula`, secondary tables, `@Subselect`) offline for H2, PostgreSQL, MySQL and MariaDB, through both
`Persistence.createEntityManagerFactory(name, overrides)` and `createContainerEntityManagerFactory`, with zero JDBC
calls, given these settings beyond the RFC's: H2's `GlobalTemporaryTableStrategy.prepare` asks for a connection once per
multi-table entity and swallows the failure, so the boot looks clean unless the stub records it; it needs
`hibernate.query.mutation_strategy.global_temporary.create_tables` and `.drop_tables` `false`. A unit's
`hibernate.connection.provider_class` bypasses the stub DataSource (6.6 fails the boot, 7.4 fails the first call with
nothing recorded), so it is overridden with `""`. A unit's schema-generation `scripts.action` writes a DDL file without
a connection, so the generic overrides set it `none` too; the JPA `database.action` `none` beats a unit's
`hbm2ddl.auto=create` and a `javax.` action, and with no override `create` fails the boot at a recorded
`getConnection`. A unit's `hibernate.dialect` silently beats the product name (`H2Dialect` at version 15.4 on a
PostgreSQL target); an override of `""` or the target's dialect class restores product-name resolution. The unit's
`hibernate.connection.url`, `jakarta.persistence.jdbc.url` and JNDI `hibernate.connection.datasource` are ignored
under the stub DataSource override: no driver connect, and calls reach the stub. With
`allow_jdbc_metadata_access` unset, both lines call `getConnection` at boot and fail, so the flag is honoured.
`database-product-version` alone sets the full version; a major alone loses the micro (H2 `2` → 2.0). With no
version the dialect minimum is used: H2 2.1.214 on both lines, PostgreSQL 12.0 (6.6) and 14.0 (7.4), MySQL 8.0, and
MariaDB 10.4 (6.6) and 10.6 (7.4). In a call, `prepareStatement` records and throws, and a read, a bulk update, a
sequence draw (MySQL: the table emulation through isolated work) and a model-query `list` over a `@Formula` join all
surface as `GenericJDBCException` caused by the stub's `SQLException`, with the SQL in the recorder; no other
`Connection` or `DatabaseMetaData` call was made. A Spring Boot app supplies the class-list form, its names from Boot's
`PersistenceManagedTypes` (or `PersistenceManagedTypesScanner` with no context), with Boot's naming strategies and
`spring.jpa.properties` through `properties(...)` and `spring.jpa.mapping-resources` through `mappingFiles(...)`.

*Decided after the spike (2026-10-14).* Hibernate's `offlineProperties` overrides `hibernate.dialect` with `""`, so
the production resolver path (including an application's `hibernate.dialect_resolvers`) picks the target's dialect; an
application's custom dialect subclass is not used in the dry run, and the docs say so. It also sets
`hibernate.query.mutation_strategy.global_temporary.create_tables=false` and `.drop_tables=false` and
`hibernate.connection.provider_class=""`; the generic overrides add
`jakarta.persistence.schema-generation.scripts.action=none` and send the full `database-product-version`. A boot's `MQ4013` is read from the recorder, not from a boot failure.
`Target.of(vendor)` stays, with the per-line dialect minimum documented; the docs steer to `Target.of(vendor, version)`.
A starter helper that builds a Boot app's class list and properties is deferred past M23 (`delivery/62`).

*Amended (2026-10-14, M23.2).* `MQ4012` names
the factory through a new `@Incubating` `ProviderSupport.factoryName(EntityManagerFactory)` (default empty), not by
reflection: Hibernate answers the session factory name read through `SessionFactory.getSessionFactoryOptions()` on
both lines (6.6's `SessionFactory` has no `getName()`), empty when null or blank. With no answer the name is the
factory's class and identity: neither JPA 3.1 nor 3.2 defines a portable property key for the unit name. Spring keeps
its `bean '<name>': ` prefix (R-VND-19, R-SPR-17).

*Amended (2026-10-14, M23.2 review; decision (b)).* Spring's startup check is property-only. It is enabled by
`modelquery.target-vendors` alone and checks each eager factory against that list; it resolves no `ModelQueryConfig`
bean and calls no `ModelQueryConfigurer`, so it looks up no bean, meets no creation cycle and needs no deferral
(this replaces the earlier choice to build each factory's config through the configurer, and the deferral to
`afterSingletonsInstantiated`). Targets declared in code are enforced by `ModelQueryExecutor.create` when a repository
is created; a configurer can narrow the property's list but not widen it past the startup check. Several failing
factories still share one `MQ4012` through the post-processor's sweep. Decided by the user (R-SPR-17).

**D-134 — External model bindings (RFC 0012, accepted 2026-10-13).** A model may live in a module that cannot see its
entity: `@BindQueryModel`, `@BindUpdateModel` and `@BindInsertModel` (`@Incubating`, repeatable, on a type or a
`package-info`) in the persistence module name the model and its root, and the processor reads the model from the
classpath, validates it as an annotated one and generates its QModel in the binding's package (the model and its
accessors public). `@BindExpression` supplies the `ExpressionDefinition` of a valueless `@Computed` or an `@Aggregate`;
`@Computed.value` defaults to `void.class`. Nested models are annotated or bound in the same compilation. No runtime
change. New R-PROC-28..31, R-GEN-35, `MQ3023`..`MQ3026`. M24, 0.9.0. → `rfc/0012`, `processor/30..32`, Q-19.
**D-135 — Generated-code nullness (2026-10-13).** The processor option `-Amodelquery.jspecify=true` (default off)
marks every generated QModel and change set JSpecify `@NullMarked`; change-set backing fields, setter and fluent
parameters, getters and the `assignment` value are `@Nullable` (type-use, so `Outer.@Nullable Inner`); the private
mapper and the `JoinField`/`ChildField` `with` methods are `@NullUnmarked`, since they pass null into the user model
by design (R-GEN-07). `ColumnField` type arguments stay unannotated while `core` is. No model-query artifact depends
on JSpecify: the processor names the annotations by string, and the option without JSpecify on the compile classpath
is `MQ3027`. Off, the output is byte-identical. New R-PROC-32, R-GEN-36, `MQ3027`. M21, 0.9.0. → `processor/30..32`,
`reference/90`, `mvp-plan` §22.

**D-136 — A query model reads a to-one by its id (Q-14, 2026-10-13; amends D-44, D-124 and R-WRT-48).** A query-model
column over a to-one whose type is the target's single basic id type (`@Column(attribute = "referrer") Long referrerId`,
the update model's spelling, R-GEN-19), or whose converter's attribute type is that id type (`ColumnConverter<Long,
CustomerId>`), reads the foreign key instead of `MQ3002`; another type is `MQ3002` naming the id type, as `MQ3305` does
on a write, and the processor and core check the converter the same way (INV-3). The processor refuses with `MQ3002` and
the reason, naming the annotations as strings (D-135): the inverse (`mappedBy`) side, a non-primary-key
`referencedColumnName`, `@JoinColumns`, `@JoinFormula` and `@JoinColumnOrFormula`, `@NotFound`, a target whose id is an
association (derived identity), a target with `@IdClass` or `@EmbeddedId`, and a to-one inside an embedded value. The
dotted `referrer.id` stays `MQ3001`, so the spelling is one. In every clause of a read (select, filter, order, group,
keyset, the primary-key-first phases, `count`, export, and the source select of an insert-select) the id form reads
through a `LEFT` join and its id (R-COL-25), on every mapping, so a `NULL` foreign key reads back `null` and no row is dropped (INV-4, INV-5); a locked read of it is
therefore `MQ2211` (R-QRY-17, D-127). A hand-written `ColumnField` of the id type over a to-one reads the same, instead
of `MQ1001`, whose message now names the id type; core requires a single id of persistence type `BASIC`. A bulk-write,
sub-select-write or `throughEntities` filter renders the foreign-key column (`from.get(toOne).get(id)`), which takes no
join only when the foreign key references the target's primary key (the M22.1 spike: a non-primary-key
`referencedColumnName` renders an inner join on every vendor, dropping `NULL`-foreign-key rows from `isNull` and
`notIn`); so the write path asks the provider (`ProviderSupport`, a provider fact as in D-117 and D-132) whether each
id-form column in a write filter references the target's primary key, and refuses it before any statement with the new
`MQ1004` when the provider says no or cannot tell. A returning write's id-form column (R-WRT-48, amended) is sent as the
path `referrer.id`, which the Hibernate module already maps to the foreign-key column and refuses as `MQ1809` when it
does not reference the primary key. The set clause is unchanged (already by id). Generated models never reach `MQ1004`,
since the processor refuses those mappings. A class model's primitive id field over an optional to-one follows the
existing null-to-primitive rule. Since the query model now names the foreign key as a scalar, `generateChanges` and
`generateInserts` write the id form as an `@UpdateModel` and an `@InsertModel` do (R-PROC-26's insertable rule applies),
and `from` copies it (AC-GEN-28 amended, no `MQ1607`); the whole-entity and converted-entity forms stay left out
(D-124), and the D-124 double mapping stays valid but the docs recommend the id form. `MQ3016`'s message also names the
id form. `@GroupBy` on a whole-entity to-one column is the new error `MQ3028`, since Hibernate groups by the foreign key
and selects every entity column (PostgreSQL refuses it); its message names the id form. A hand-written runtime `groupBy`
on a whole-entity column is accepted as a vendor-dependent database error, and `MQ3028` breaking an existing `@GroupBy`
source is noted in the CHANGELOG. Rejected: the foreign-key column with no join in a read, chosen by the spike for every
mapping (core sees only the JPA metamodel, so on an inverse, non-primary-key, formula or `@NotFound` mapping Hibernate's
implicit join is inner and drops rows; Q-20 keeps a provider-reported shortcut open); grouping a whole-entity column by
its id implicitly; a `@ForeignKey` annotation; accepting the write filter's join on a non-primary-key mapping, or
refusing only `isNull` and `notIn` there. New R-COL-29, R-PROC-33, `MQ1004`, `MQ3028`; AC-COL-34, AC-COL-35, AC-PROC-28,
AC-GEN-33. M22, 0.9.0. → `api/10`, `api/11`, `api/14`, `processor/30..32`, `reference/90`, `mvp-plan` §23.

Amended at the M22 gate (2026-10-14): the sub-queries of a read (`exists`, `in(subSelect)`, `exists(subSelect)`) read the
id form through the `LEFT` join as the outer query does. `MQ1004` covers every clause the write statement renders: the
`where`, the set clause (a `setExpression` or computed target and the columns read in it) and an upsert's
`doUpdate(...).where(...)`. The provider fact is `ProviderSupport.foreignKeyColumn(emf, entity, toOne)`, returning the
`@Incubating` enum `ForeignKeyColumn` (`LOCAL_COLUMN`, `JOINS`, `UNKNOWN`, default `UNKNOWN`) in place of
`referencesPrimaryKey`: `LOCAL_COLUMN` means `toOne.id` renders as a column of the entity's own table, with no join and no
formula, referencing the target's primary key; `model-query-hibernate` answers it only for the key side, a reference to
the primary key, no not-found action on the mapping (orm.xml counts), no formula part and a key on the entity's own
table, so a `@JoinFormula` write and a `@SecondaryTable` or `@JoinTable` key are `MQ1004`; core receives the answer as
`ForeignKeyLookup`, and the `MQ1004` message says whether the provider reports it is not or cannot tell. The processor
refuses `@JoinTable` and `@JoinColumn(table = "...")` with `MQ3002`, and refuses the id form over a target with
`@SQLRestriction` or `@Where` (on the class or a mapped superclass) with the new `MQ3029`: a read takes the id from the
`LEFT`-joined row, so a restricted target reads `null` while the foreign key holds a value, and `generateChanges` with
`from(row)` would write `NULL` over a live key; `MQ3016` does not suggest the id form there. `MQ3029` stays until Q-20
resolves. A runtime `@Filter` on the target is a documented caveat: the read then returns `null`. New `MQ3029`.
Amended by D-137: a runtime `groupBy` on a whole-entity to-one column is `MQ1410` (the id form stays allowed).

**D-137 — A runtime group by a whole-entity to-one column is refused (2026-10-14; amends D-136).** `groupBy` or a group
key over a whole-entity to-one column (the D-124 form) is the new `MQ1410`, before any statement, since Hibernate groups
by the foreign key and selects every entity column (PostgreSQL refuses it), as `MQ3028` refuses `@GroupBy` at compile
time. The id form (D-136) stays allowed. This replaces D-136's acceptance of a runtime `groupBy` on a whole-entity column
as a vendor-dependent database error. Decided by the user at the M22 gate. New `MQ1410`. M22, 0.9.0. → `api/13`,
`reference/90`.

**D-138 — Refusals a dry run must see run before the first statement (resolves Q-17, 2026-10-14).** Of the library's own
refusals, only a fetch plan's child builds (`MQ1306`, `MQ1307`, the `MQ15xx` codes and the child's own refusals) and the
primary-key-first step-2 batch and bind check (`MQ1307`) depended on the vendor and ran after a first statement. Both
now run before any statement: a child is built and checked for a one-key round (memoised per factory and profile once
passed) on every model-returning call, including an empty page, which a broken child now refuses (stricter, INV-5); `page` and
`export` size and check step 2 up front, on every call that can reach it (not memoised). The `page(..., COUNT)` content statement is left where it is (it is on the
limits list). What still follows a first statement depends on data (`MQ2201`, `MQ2202`, `MQ2003`, `MQ2005`, `MQ2205`,
`MQ2210`, `MQ2601`, `MQ2603`, `MQ2604`, `MQ2002`, `MQ2503`) or on the provider translating a later statement; those
operations are on R-INS-12's limits list and reported "first statement only". The sweep marks a definition "first
statement only" from public facts (chunk options, entity mode, child loads, `primaryKeyFirst()`, `CountMode.COUNT`, a
values insert whose id is drawn, an update or delete on a profile without `targetTableInSubquery()`), erring towards
marking; a `call` prints its reached SQL with no qualifier, and R-INS-11 says `REACHED(sql)` certifies the refusals
before the first statement and that statement's rendering only. The sweep runs `persist` by default (every library
refusal precedes `em.persist`). Holders stay explicit, with no package scan (P-7). Rejected: a `ProviderSupport`
translate SPI to pre-translate later statements (new `@Incubating` surface for drift checks only; revisit if AC-INS-11
finds a gap). Harness choices, decided by the user at the M23.3 gate: an explicit `config.vendor(...)` is stripped from
the harness's copy, not refused; the harness's rolling-back `ChunkTransactions` replaces the application's only when it
configured one (with none, `commitEachChunk()` reports the application's `MQ4004`); a throwable from the factory's
provider package is `REFUSED`, labelled by its class; setup mistakes (no target, no call, an empty holder, a bad `skip`,
an empty class list) are an `AssertionError` before anything runs, with no `MQ` code; `assertPortable()` fails on every
outcome but `REACHED`, `REFUSED` included; a skipped definition prints one report line with its reason. Decided by the
user at the M23.3 audit stop point. → INV-5, D-82, D-132, D-133, `api/15` R-FCH-02, R-FCH-04, `engine/21` R-PAG-07,
`api/16` R-INS-11, R-INS-12, `rfc/0011` §3-§4.
*Amended by D-204:* the refusals that follow the first statement add a key group's `MQ2607`, a group value's
`MQ1502`, a group function's exception and a grouping rule's exception; all run before the child's first round.

*Amended by D-389:* replayed calls carry the "first statement only" mark.

*Amended by D-418:* a replayed call is marked from its definition's facts and its method.

**D-139 — `model-query-portability` and `jpa.vendor` (2026-10-14).** `model-query-portability` uses the not-API
`jpa.vendor` members `VendorResolver.productNameOf`, `VendorResolver.resolve`, `VendorResolver.withSupplied`,
`ResolvedVendor.profile()`, `InlineCountFallback.observe` (D-222) and `ChildStatements.run` (D-224), and is
released and resolved at `model-query-jpa`'s exact version through the BOM; the INV-7
rule allows dependencies on those four types and access only to the named members above, no other `jpa.vendor`
type or member (`ChildStatements.Runner` included). The Spring startup check of D-133 leaves a factory with a
bootstrap executor to run after the singletons are instantiated, so a deferred JPA bootstrap stays in the background, and
reports an application `ModelQueryConfig` bean as `MQ4006` before any `MQ4012`. → INV-7, R-INS-10, R-SPR-17, `delivery/61`.

**D-140 — A bound model read from the classpath, and incremental builds (M24.1 spike, 2026-10-14).** On JDK 17 and 21,
javac gives a model compiled in another module, through the `Element` API, everything the processor reads from a source
model: its instance fields in declaration order with their generic types; every `CLASS`-retained model-query annotation
with the values written on it (a member left at its default is absent from both) on the field and, for a record, on the
record component; type-level annotations with class-literal and enum values; a record's accessors and canonical
constructor, whose parameter names are kept (a class's setter parameters read `arg0` without `-parameters`; the
processor reads neither). A type-use annotation, such as JSpecify's `@Nullable`, is not read from a class file before
JDK 22 (JDK-8225377); the processor reads none from a model, so this changes nothing it generates. `ClasspathModelTest`
keeps the source-against-class-file comparison as a regression on both JDKs. The processor is `isolating` by default, with one
exception (below): each generated file has one originating element, the binding type or its `package-info`, and Gradle (8.11 and
9.7.1) records the model a binding names by class literal as a dependency of the binding, so a change to the bound
model's ABI recompiles the binding and regenerates its QModel, even one that does not name the model. `aggregating`
would add nothing: a change confined to the annotations on a model's private fields or record components is outside
Gradle's compile-avoidance ABI, so Gradle skips the persistence module's compile under either declaration and leaves its
QModel stale until a clean build, as it already does for a classpath nested model (D-45). Maven (maven-compiler-plugin
3.16.0) recompiles the module on a changed dependency and regenerates it. A module where a model nests a bound model whose binding sits in another source file (always the case for an annotated
outer model nesting a bound one) sets `modelquery.aggregating=true` (R-PROC-34): the processor is registered with Gradle
as `dynamic` and then reports `aggregating`, because the binding is not reachable from the outer model's originating
element, so an isolating recompile of the outer model alone would not see it (false `MQ3005`, `MQ3401` or `MQ3026`, or
an outer QModel naming a removed class). The "Models in an API module" docs (M24.4)
state the Gradle limit and its workaround: the API module's classes declared a full-content input of the persistence
module's `compileJava` (`inputs.files(configurations.runtimeClasspath).withNormalizer(ClasspathNormalizer)`), which
recompiles that module in full when they change. Supersedes `rfc/0012`'s "declares itself aggregating for bindings". →
D-45, D-107, `rfc/0012` "Unresolved questions", R-PROC-30.

*Amended by D-389:* a `TABLE_PER_CLASS` join target outside the round is checked at first use.

**D-141 — Bound update and insert models, and binding expressions (M24.2, 2026-10-14).** `MQ3023` counts bindings per
kind: one model may be bound once as a query, once as an update and once as an insert model. A binding that would
generate a class of one qualified name (a QModel, or a change set, whose name no prefix changes) with another binding of
the compilation, of the same model or of another (two models of one simple name bound into one package), or with an
annotated model of the compilation, is `MQ3023` on each such binding, and none of those bindings generates anything,
rather than the `Filer` refusing the second file; the annotated model still generates its own, and a prefix or package
keeps the names apart. The processor remembers the names the annotated models it has read generate, in this round and
earlier ones; an annotated model first seen in a later round than the binding, and a class of that name already on the
classpath, are left to the `Filer`'s error. A bound model carrying any model annotation stays `MQ3023` (`rfc/0012` §1).
The public-access check of R-GEN-35 follows what the generated classes call: a query model's mapper needs the no-arg
constructor, setters and `@Join` getters; a change set's `from` and the insert members need the getter of each column
they read (the columns `ChangedColumns` and `InsertedColumns` find, so the check runs after the model validates); an
update model is never instantiated or read, so its class needs only to be public. A `@BindExpression` goes to the
field's `@Computed` when it carries one, else to its `@Aggregate`; a valueless `@Computed` reads as `void` and is
`MQ3025` on a query model, while an update or insert model refuses any `@Computed` with its own code (`MQ3302`,
`MQ3502`). A second `@BindExpression` for one field is `MQ3025` too, rather than one silently winning. `MQ3506`'s
message names `@BindQueryModel` for a bound model. `@BindUpdateModel` and `@BindInsertModel` take no `expressions`,
since neither kind accepts `@Computed` or `@Aggregate`. → D-134, D-140, R-PROC-28, R-PROC-29, R-GEN-35.

**D-142 — Nested models of a bound model, and bindings across rounds (M24.3, 2026-10-14).** A nested model (`@Join`,
`@Child`) is one annotated `@QueryModel` or one a `@BindQueryModel` of the compilation binds. The lookup is the
compilation's, not the outer model's, so an annotated model may nest a bound one too, and a QModel names a bound nested
QModel in its binding's package. A model both annotated and bound nests as the annotated one (its binding is `MQ3023`);
a model bound twice nests through its first binding while both report `MQ3023`. On a bound model a nested type that is
neither is `MQ3026` on the field rather than `MQ3005` or `MQ3401`, so the message can name the binding, and a nested
type that is not public is `MQ3024`, since the outer QModel names it from another package. A binding whose model's
`root`, or a nested model's, names no class yet is deferred as D-107 defers an annotated model: the processor keeps
where each binding is written, its type or package by name, and reads the bindings again each round, to retry the
deferred ones and so that a nested model bound in an earlier round is still found; the last round reports `MQ3017` on
the binding. The processor also remembers the names the bindings it generated in earlier rounds generate: a deferred
binding, or a binding of a later round, that would generate one of them is `MQ3023` on it, and the earlier QModel
stands; a binding deferred before its own `root` reads has no names yet and is checked when it is retried. Rejected:
`MQ3017` at once (a persistence module whose entities another processor generates could bind nothing); letting only a
bound model nest a bound one (an annotated model of the persistence module could not join an API model). Accepted limit: a failed nested
binding (for example `MQ3023`) generates no QModel, so the outer QModel names a missing class and javac adds "cannot
find symbol" beside the real diagnostic, as for annotated nesting (R-GEN-04, D-39). Binding a
nested model in another compilation stays Q-19. → D-45, D-107, D-134, D-141, R-PROC-30, R-PROC-31, R-GEN-35.

**D-143 — Source models (RFC 0013, accepted 2026-10-15).** A query may read from a CTE whose shape is a
`@SourceModel(root = …)` (`@Incubating`), checked at compile time like an entity root: window fields (`@Window`,
`WindowField` constants), `union`/`unionAll`/`intersect`/`except` over branches of one shape with `@Discriminator`
keys, and recursive sources (`@Depth`, a typed `childKey`/`parentKey` step and a required `maxDepth`). Sources are
CTEs that `jpa` builds from standard Criteria bodies and registers again on every statement, through
`ProviderSupport#sources()` and a jakarta-typed `SourceSupport` (`MQ4014` without one); `VendorProfile#sources` and
`maxRecursionDepth()` gate each vendor (`MQ4015`, at `maxDepth + 2` above the ceiling, since MySQL counts the final
empty iteration). A source key is the root id or the full non-nullable group set, plus any discriminators; it is
unique per row by construction, or the source is non-unique and refused for keyset, primary-key-first (`MQ1901`),
export, `byKeys`, key lookups, fetch plans and enrichers (`MQ2212`); offset paging over it breaks ties on every
selected column. A to-many filter inside a source is an explicit `exists` (`MQ1906`). Order-sensitive windows are
made deterministic by appending the source key; frames are explicit, `FIRST_VALUE` and `LAST_VALUE` take `ROWS`
frames, `LAG` and `LEAD` take none. Recursion fails loudly at its depth limit and on cycles (`MQ2701`, `MQ2702`),
checked by scalar sub-selects in the statement that reads the rows; the race left on an empty result under READ
COMMITTED is documented. The Tier-1 MySQL floor rises to 8.0.31. Rejected: Blaze-Persistence's `@CTE` entities and
SQL splicing (a CTE would need a mapped entity, and the SQL would bypass the provider). The acceptance spike passed on
Hibernate 6.6 and 7.4 with H2, PostgreSQL and MySQL 8.0.31 (`rfc/0013-spike-results.md`). New R-SRC-01..12,
R-PROC-35..39, R-GEN-37, R-GEN-38, R-VND-21, R-VND-22, `MQ1901`..`MQ1906`, `MQ2212`, `MQ2701`, `MQ2702`, `MQ3030`..`MQ3039`,
`MQ4014`, `MQ4015`. M25, 0.10.0. → `rfc/0013`, `api/17`, `processor/30..32`, `vendor/40`, `vendor/41`, Q-21, Q-22.

**D-144 — How a source query is built (M25.1, 2026-10-15).** A source's structure is fixed where it is built and only
predicates are added: `SourceQuery.builder(model, root, fields, key[, groupKeys])` returns an immutable
`SourceQuery.Builder<E, M, S>` carrying `where`, `having` and `build()`, with no `select` (a source carries every field
of its model) and no regroup or re-key. An outer query takes the source through `ModelQuery.builder(root, mapper,
source)`, every `Builder` copy (`withLock`, `withFetch`, `orderedBy`) carries it, and `ModelQuery.source()` reads it
back; a source root reaching the two-argument builder, or an entity root or join the three-argument one, is `MQ1203`,
as `ModelUpdate.builder`, `ModelDelete.builder`, `InsertColumns.of` and `ModelInsert.select` reading a source are.
`TableField.source(model)` is the source root kind, and `ColumnField.over(model, root, sourceConstant)` its typed
column: the source constant's property becomes the CTE column alias and its converter is copied, so the outer constant
is an `OrderedColumnField` exactly when the source's is. A hand-written `ColumnField.of` or `TableField.join` over a
source root is `MQ1905`. An outer model owns no CTE column of its own, so its columns read the source's fields by name
alone: a `@FilterColumn` is `MQ3011`, a `@Column(converter = ...)` is `MQ3014`, a `@Join` is `MQ3035` and a `@Child`
on either side of a source root is `MQ3030` or `MQ3039`, because a source is one statement with no parent query and no
association to join. A source model, and a model rooted at one, generate no `changes()`, `update(...)`, `from(...)` or
`delete()`: a write needs an entity root, so `generateChanges` is ignored there (Q-23 asks whether it should be a code
instead). Rejected: a generated builder per source (it would put the structure back in the QModel, and
the processor is the only place the structure is checked), a `Builder.source(...)` setter (a source is not a setting of
an entity-rooted query), and a string `sourceOf("...")` (a string is exactly what `MQ1905` refuses, since nothing
checks it against the source's metamodel). → `api/17` R-SRC-10, `api/10` R-COL-30, `processor/30` R-PROC-35,
R-PROC-39, `processor/31` R-GEN-37, D-143.

*Amended (2026-10-15, M25.2; user decision).* A `@Child` on a model rooted at a source is legal, as RFC 0013 §7 and
R-SRC-10 say: its parent-side key names a source field and reads the CTE column by that name. `MQ3039` stays only for a
`@Child` whose child model is rooted at a source, and a `through` child on a source-rooted parent is `MQ3406` (no entity
root to join along; use `foreignKey`). → `processor/30`, `processor/32`, `api/17` R-SRC-10.

*Amended (2026-10-15, M25.5; user decision).* `SourceSupport#recursive` and `SourceRenderer#recursive` return an
`@Incubating` record holding the CTE root and the two check expressions the provider builds over the CTE through
`JpaSubQuery.from(cte)`: `min(key)` over rows past `maxDepth` (`MQ2701`) and `min(key)` over marked rows (`MQ2702`),
which also gives the first offending key. RFC 0013 §8's `Root<Tuple> recursive(...)` could not return them, and §5
puts them behind that one hook. Rejected: a second abstract method building the checks from the root (one feature
split over two SPI methods). A recursive model's generated `source()` calls `Builder#depth(LEVEL)`, as a branch's calls
`shape`/`discriminator`; `MQ1902` also covers `recursive(...)` on a model with no `@Depth` and a `@Depth` model built
without it; `@Depth` outside a `@SourceModel` is `MQ3037`, on a branch or a shape `MQ3034`; a recursive `SourceQuery`
handed to `union`, `unionAll`, `intersect` or `except`, on either side, is `MQ1904` where the operation is built (RFC
0013 §4: a recursive model can't be a branch). → `rfc/0013` §8, `api/17` R-SRC-07, R-SRC-08, `processor/30` R-PROC-37.

**D-145 — What else 0.10.0 ships before the freeze (2026-10-15, user decision).** After a gap review against
Blaze-Persistence, 0.10.0 also closes the gaps that fit this library's design and unblock the most list screens, each
as its own milestone with an RFC and an acceptance spike first: M26, a recursive source over a tree counted as unique
(Q-21, `rfc/0014`); M27, per-row correlated sub-query columns (lifting D-112's root-only outer columns) and sources
over sources with a source read directly (Q-22, `rfc/0015`); M28, query models over a polymorphic entity root through
`cb.treat` (`rfc/0016`). Q-23 is resolved in M25.6: `generateChanges` on a source model or a model rooted at one is a
compile-time code, not silently ignored. The freeze moves from M26 to M29 and stays last. Everything new is
`@Incubating`, so the M30.1 freeze review decides each type. Left out, as not fitting: updatable entity views with
dirty tracking (explicit writes, `rfc/0005`), lateral joins (H2 has none; a window source covers top-N per parent),
MULTISET-style fetch strategies (batched fetch plans with row caps cover them), `VALUES` sources and derived tables
(`byKeys` covers the first; the second is a `SourceSupport` rendering choice), DML in a CTE (Q-16, PostgreSQL-only
among Tier 1), and Querydsl, DeltaSpike and JAX-RS modules. → `docs/plan/mvp-plan.md` §26–§29, `delivery/62`, Q-21,
Q-22, Q-23.

**D-146 — Source CTE columns are engine-named; one source hook type (M25 gate, 2026-10-15, user decision).** A source
CTE's columns are named `mq_<property>` by `SourceQuery.columnName`, used by the CTE body and by `ColumnField.over`, so
no field name can collide with a vendor reserved word (INV-6): a `year` or `order` field no longer fails on H2. The
properties, sort matching and generated code are unchanged. `jpa.spi.SourceSupport` is removed: `ProviderSupport#sources()`
returns `Optional<core.SourceRenderer>` (the `ConstantRenderer` precedent), whose `cte` is abstract and whose `window`,
`combine` and `recursive` default to `MQ4015`. Rejected: quoting the names (not portable through Criteria aliases, P-5);
a compile-time reserved-word list (vendor knowledge in the processor, INV-6, INV-7); a documented limit (fails on H2 for
`year`, a Tier-1 database). The gate also tightened the builder: `Builder#discriminator(ColumnField<M, ?, String>,
String)` takes a key column (else `MQ1904`), `Builder#depth(ColumnField<M, ?, Integer>)` a column of the fields (else
`MQ1902`), `combine` is `MQ1904` when its two sides' fields differ in order, property, type or converter, and a
recursive step's `childKey` and `parentKey` share one column type, so a mismatched pair does not compile. Discriminator
values are computed per node (a leaf {v}; `union`, `unionAll` L u R; `intersect` L n R; `except` L) for the `MQ1904`
clash check and for uniqueness; the clash check is skipped for a distinct `union` whose leaves all read one model. A
distinct `union` of one branch model is unique only if it is ungrouped, has no `@Window` field and has equal
discriminator values. → `api/17` R-SRC-06, R-SRC-10, R-SRC-12, `vendor/40` R-VND-21, `delivery/61` R-REL-07.

**D-147 — Trees as unique sources (RFC 0014, 2026-10-16, user decision).** Resolves Q-21. A recursive source built
with `SourceQuery.Builder#tree(step, maxDepth)` instead of `recursive(step, maxDepth)` claims one row per node, so it
is unique and lifts `MQ1901` and `MQ2212`: keyset paging, primary-key-first, `byKeys`, `one(q, key)`, export and fetch
plans work on it. Every statement over it carries a third check beside M25.5's two, a scalar sub-select
`group by key having count(*) > 1` over the whole CTE naming the smallest duplicated key (`MQ2703`), read after
`MQ2701` and `MQ2702` and before any other check or mapping, in one form on every vendor. Every `Tuple` read over a
source goes through one engine check site, the `BuiltQuery` overloads of `rows`, `single` and `resultStream` (an
ArchUnit rule). No state is kept between statements: each checks the whole tree as of its snapshot, so a write that
breaks the tree raises on the next statement, pages already delivered stay delivered, and REPEATABLE READ around the
call is the full guarantee, the one tables have; a walk ordered by `@Depth` or another derived value can skip or
repeat a moved subtree under READ COMMITTED, a documented limit. A count over groups over a source that carries checks
counts client-side, checked on the group rows and unchecked on zero groups, as `list` is on an empty result;
`ProviderSupport` is unchanged (the spike showed `createCountQuery()` can't carry the checks). This is also the M25.5
fix for a `recursive(...)` source's count over groups, which dropped the checks. A composite node key is a vendor fact,
`SourceFeature.RECURSIVE_COMPOSITE_KEY`, false on H2 (Hibernate's multi-column `cycle` emulation fails there), so it is
`MQ4015` before any statement on H2 for both calls. A `SourceRenderer` that returns no duplicate-key check for a tree is
`MQ4014`'s new reason. H2 re-evaluates each check per outer row, a documented test-database limit; the cycle check
stays. Rejected: every recursive source unique (link-table walks repeat keys by design); a `uniqueNodes()` modifier
(P-2); a temporary table, a tree fingerprint, or refusing export and keyset across statements; a grouped-count SPI
taking the query's parts. → `rfc/0014`, `api/17` R-SRC-08, R-SRC-09, R-SRC-13..15, `engine/20` R-EXE-03, R-EXE-05,
`engine/21`, `vendor/40` R-VND-21, Q-21.
Amended 2026-10-16: the pre-tree constructors of `RecursiveCte` and
`RecursiveSpec` are dropped before 0.10.0 (nothing shipped).
A customizer that drops a source's check columns raises `MQ1205` (R-QRY-11, AC-QRY-10), not a new code,
after the customizer runs and before any statement.

**D-148 — Custom filter operators join 0.10.0 (2026-10-16, user decision).** RFC 0017's typed, named
`FilterOperator` (`Filters.op`, `Having.op`) and its `model-query-hibernate` catalogue ship in 0.10.0 as M29, after M28,
with an RFC acceptance spike first (M29.0); the method is named `op`. It is the extension point for operators the
library doesn't ship once D-85 seals `Filters` and `Having`, so it lands before the freeze. The freeze moves from M29 to
M30 and stays last, and the 0.10.0 release prep moves from M28's last slice to M29's. Everything new is `@Incubating`,
so the M30.1 freeze review decides each type. → `rfc/0017`, `docs/plan/mvp-plan.md` §29–§30, `delivery/62`, D-85,
D-145.

**D-149 — A source over a composite id compiles (M26.1, 2026-10-16, user decision).** `MQ3031` checks an ungrouped
source's `@PrimaryKey` against the root entity's id as a whole, as `api/17` R-SRC-02 states, instead of also requiring
one key column: a source over an `@IdClass` or `@EmbeddedId` entity compiles with every id column as its key, each id
column named by exactly one `@PrimaryKey`. This is what makes a recursive source over a composite node key reachable, so
`SourceFeature.RECURSIVE_COMPOSITE_KEY`'s `MQ4015` on H2 and its `PortabilityCheck` report land with M26.1 (D-147,
AC-SRC-21's H2 half). → `api/17` R-SRC-02, R-SRC-11, `processor/30`, `vendor/40` R-VND-21.

**D-150 — Correlated columns and sources over sources (RFC 0015, 2026-10-17, user decision).** Resolves Q-22. A
per-row correlated value is an `ExpressionField` built by a static `Correlated` terminal (`count`, `exists`, `min`,
`max`, `sum`, `first`), each method bounding its own type (`Comparable` for `min`/`max`, `Number` for `sum`), declared
through `@Computed` and rendered as a scalar sub-query in every position; there is no join lowering (the spike: with the
child column indexed the scalar form is within a small factor of a grouped join everywhere and faster on MySQL, and
without the index only the join finishes), and the docs say to index the correlated columns. It selects, filters and
orders, and is an order key for offset pages, offset export and `primaryKeyFirst`; `keyset()` keeps `MQ1208`. Refused:
in a CASE condition, `having`, an aggregate (`MQ1510`), a grouped query's selection or orders whose lifted columns
are not all group keys or as a group key (`MQ1314`), a `count`, `sum` or `first` whose sub-select crosses a to-many
join (`MQ1511`, at first resolution), and inside a `SourceQuery` (`MQ1908`, at its build).
(amended 2026-10-17, M27.1: MQ1314 covers the selection and orders; a correlated value in a grouped query's where is
allowed, evaluated before grouping). `first(...)` requires an order, appends the
sub-select root's id ascending, and renders null precedence as any order does (R-COL-12, D-36: `DEFAULT` follows the
vendor, so the docs say to set `nullsFirst()`/`nullsLast()` on a nullable key for a portable value); it renders through a new `SubqueryRenderer` from `ProviderSupport#subqueries()`, and without one is
`MQ4014`, widened to every renderer the provider lacks (`SourceRenderer`'s provider-gap defaults move from `MQ4015`).
(amended 2026-10-17, M27.3 review: every composite id's tie-breaker parts are ordered by attribute name, for field
and property access; Hibernate's `hibernate.jpa.compliance.query=true` refuses `first` with `MQ4014` before SQL).
A lifted outer column may sit on a to-one path of the outer root (`MQ1311` narrowed to to-many paths, checked at first
resolution), resolved through the outer `JoinContext` and rendered with `Subquery#correlate` of the outer join, which
keeps its `ON` (a bare reference drops it on every target); a source outer root is allowed, a sub-select rooted at a
source is not. A `@SourceModel` may be rooted at a plain, grouped, shape or recursive source model (not itself
recursive, a branch or a shape: `MQ3041`), one CTE per level, every level registered on the top statement through
`SourceRenderer`'s new `CteHandle`, `register`, `registerRecursive` and `from` (defaults `MQ4014`); the walk's filter
goes into the next body, and the walk checks and key predicates stay in the top statement. (amended 2026-10-18, M27.4:
A source rooted at a branch is `MQ3041`, directing the caller to root at the shape, since the branch builds
`SourceQuery<Shape>`. Shape/branch checks include deferred source models within the compilation, using the existing
round lookup without new cross-round tracking). (amended 2026-10-18, M27.5:
`SourceRenderer.registerRecursive(CriteriaQuery<?> top, RecursiveSpec spec)` takes the existing `RecursiveSpec` and
returns `@Incubating record RecursiveHandle(CteHandle handle, Expression<?> depthKey, Expression<?> cycleKey,
Expression<?> duplicateKey)`, mirroring `RecursiveCte` so the top statement receives both the registered CTE handle and
the inner walk's check expressions). A non-branch source QModel
generates `Rows` and `query(SourceQuery<S>)`; mixing the two vocabularies is `MQ1905` both ways. Every new type and
member is `@Incubating`. A PostgreSQL query timeout is wrapped differently on Hibernate 6.6 and 7.4; timeout handling
reads the root cause. Rejected: string annotations, lateral joins, a step type for the terminals, `firstRow` on
`SourceRenderer`, a processor marker for `MQ1908`, a join lowering, a nested `WITH` per body. Request-time values in a
`@Computed` are Q-24. → `rfc/0015`, `api/10`, `api/11` R-QRY-16, R-PAG-25, `api/12` R-FLT-17, R-FLT-27, `api/17`
R-SRC-16..19, `processor/30` R-PROC-35, R-PROC-39, R-PROC-40, `processor/31` R-GEN-37, R-GEN-39, R-GEN-40,
`vendor/40` R-VND-25, Q-22.

**D-151 — `SourceRenderer` SPI and MQ1909 (M27 gate, 2026-10-19, user decision).** `RecursiveHandle` and `CteHandle` are
approved as `@Incubating`; `RecursiveHandle`'s `handle`, `depthKey` and `cycleKey` are non-null, `duplicateKey` stays
nullable, and a handle is valid only on the top statement it was registered on and that statement's sub-queries.
`SourceRenderer#cte` and `#recursive` become defaults over `register`, `registerRecursive` and `from`, so a provider
implements those (a provider may still override the old pair); with nothing overridden every method ends in `MQ4014`. A
sub-select rooted at a source moves from `MQ1311` to the new `MQ1909`, since a released code does not take a new meaning
(INV-10); `MQ1311` keeps the lifted-path meaning only. → `api/12` R-FLT-27, `vendor/40` R-VND-21, D-150.

**D-152 — A `@QueryModel` rooted at a branch is `MQ3041` (M27 gate, 2026-10-19, user decision).** A
`@QueryModel` whose root is a branch of a set-operation source is refused at compile time with `MQ3041`, as a source
rooted at a branch already is (M27.4): the branch builds a fragment of its shape and generates no `Rows` and no `query`
(R-GEN-40), so the caller roots at the shape. The message covers both kinds: `X: root Branch is a branch and cannot be
read directly; root at the shape S instead`. Sources are unreleased, so refusing now and allowing later stays
compatible. → `processor/30` R-PROC-40, `processor/32` AC-PROC-41, `api/17`, D-150.

**D-153 — Correlated values in bulk writes (M27 gate, 2026-10-19, user decision).** A `Correlated.*` terminal (R-COL-31)
is allowed in an update or delete `where`, where a key-first rewrite on MySQL covers a sub-select over the target table
(`targetTableInSubquery()`, R-WRT-12). It stays refused in a conflict update's `where` (`MQ1804`) and in
`ModelUpdate.setExpression(column, ExpressionField)`: a correlated value reads the root's lifted columns, so `MQ1613`
already refuses it, and no new code or `build()` guard is added. → `api/10` R-COL-31, `api/14` R-WRT-13, D-150.

**D-154 — Inheritance roots (RFC 0016, 2026-10-19, user decision).** A query model reads a polymorphic entity root
through `TableField#treat(Sub.class)`, a treated node rendered by `cb.treat`, and a downcast `@Join`; a subtype column
reads NULL on a sibling's rows in select, predicates, order, keyset and count (R-COL-35), including a shared
`SINGLE_TABLE` column, which both lines guard with a `CASE`. Every count over a statement with a treated node (a `treat`
node or a downcast join, not `typeOf` or `ofType` alone) is built fresh with only its predicates and counts
`root.<id>`; a grouped `@Subtype` query's total keeps R-AGG's group count. Content statements and ungrouped source
bodies with a treated node select the untreated root id, hidden as `mq_0id` when the model selects none (outside D-146's
`mq_<property>` space, never in `fields()`, `DEFAULT`, `ALL`, a mapper or `Rows`); a `distinct()` query or a non-ALL set
operation that would need it is `MQ4016` unless the model selects the root id. `Expr.typeOf` is an offset order key of
unspecified order, `MQ1208` in a keyset, and `MQ4016` on `JOINED` without a discriminator; `@Subtype` is `Class` only
(Q-25). The default is strict: a provider without a `TreatRenderer` (`ProviderSupport#treats(emf)`) gets `MQ4014` for
every treated use. `TreatSite` carries its `StatementShape` and `anchored`, the renderer's allow-list is keyed by shape,
anchoring and use set, and anything else is `MQ4016` before the first statement. Refused with `MQ4016` in M28: group
keys and aggregates over treated fields (Q-27), a treated node in a `CHILD` statement, a treated `ModelUpdate` or
`ModelDelete` `where` on every strategy (including a detected wrapped treat, D-326, before R-WRT-11's path choice
on every vendor, INV-6), a subtype
`@SQLRestriction` on 6.6, a `@DiscriminatorValue("null")`/`("not null")` hierarchy, a composite id, and unmeasured
mapping variants; compliance mode is `MQ4014`. `TABLE_PER_CLASS` ids are trusted (Q-26); R-PAG-26's `MQ2213` guards
the reads that rely on a unique key on every root. Five guards cover relying on observed Hibernate behaviour: the
renderer serves only the 6.6.x and 7.4.x minors; every admitted cell is a TCK case; a per-line statement preflight in
`model-query-hibernate` walks each derived select statement's SQL AST before the first statement, fails closed on a
narrowing it can't attribute or a shape it doesn't recognise, and caches nothing; R-PAG-27 logs one `WARNING`
`MQ2214` per `ModelQuery` for an offset page whose rows exceed `total - offset`, with no bound values (D-95), and
returns the page; `PortabilityCheck` reports treat sites offline from the table alone. A union of subtype source
models is M25.4 unchanged. Every new type and member is `@Incubating`. An improper
`treat(T.class)` is `MQ1106` at definition on a root and at first resolution on a join, whose declared target
comes from the metamodel. This check keeps the same message and is separate from comparing the subtype with the
actual query root or re-rooted join target; re-rooting preserves the original declared target. With no renderer,
fail closed for every reachable treated node before any statement, including a treat that would render untreated;
cache successful no-renderer definition checks per factory across executors, including nested query definitions,
never on the immutable query. Executors with a renderer neither populate nor consult this cache.
Rejected: treat in a path string, a portable
default renderer over `cb.treat`, a flat per-use refusal, a site without its statement, repairing the count after the
fact, the LEFT entity join (Q-27), throwing on the page fallback, admitting `JOINED`/`TABLE_PER_CLASS` writes on the
table alone, a `VendorProfile#treats` fact and the `MQ4015` treat path (no vendor split measured), `TABLE_PER_CLASS`
roots as non-unique, "disjoint by hierarchy" for a union without `@Discriminator`, and Blaze-style view inheritance.
*Amended by D-407:* the count of the root id joins a selected or ordered path up to its last to-many join, not only up
to its first treated node.
→ `rfc/0016`, `api/10` R-COL-03, R-COL-08, R-COL-34..36, `api/12` R-FLT-28, `api/14` R-WRT-11, `api/15`, `api/17`
R-SRC-20, `engine/20` R-EXE-05, `engine/21` R-PAG-19, R-PAG-26, R-PAG-27, `processor/30` R-PROC-08, R-PROC-41..43,
`processor/31` R-GEN-41, R-GEN-42, `processor/32` `MQ3003`, `MQ3042`, `MQ3043`, `vendor/40` R-VND-26, `reference/90`,
Q-25, Q-26, Q-27.

**D-155 — Treat `MQ4014` names its reason in a WARN (M28.3, 2026-10-19).** The core-thrown `MQ4014` for a treated path
without a renderer keeps its generic message ("a treated path needs the provider's TreatRenderer"), since the SPI has no
channel for the provider to name the reason in a refusal the core throws. `model-query-hibernate`'s `treats(emf)` logs
one `WARNING` per factory naming the specific reason — a Hibernate minor outside 6.6.x and 7.4.x, or
`hibernate.jpa.compliance.query=true` — before returning empty. Rejected: a new SPI hook so the provider could name the
reason inside the exception, and a `RenderOptions` override that would bypass the gate. On a served line the renderer is
built once per factory, after the line and compliance checks, and cached weakly on it: it reads the mapping when built,
is immutable and keeps no reference to the factory, so every executor and thread shares it. → `vendor/40` R-VND-26,
`reference/90` `MQ4014`.

**D-156 — The Hibernate treat table is the measured envelopes, not their combinations (M28.3, 2026-10-19).** The
renderer admits a use set only where the spike recorded it and every recorded case passed on both lines, all three
vendors and the strategy; it does not extend a measured context to an unmeasured join or expression form (`{PREDICATE,
SUBQUERY, LEFT_JOIN}` and `{SELECT, EXPRESSION, LEFT_JOIN}` are refused). A shared `SINGLE_TABLE` column takes the
shared probes' own content cells, the `NULL_TEST` ones included; in a count it takes only the `or` cells (a set with
`DISJUNCTION` and no `SUBQUERY`, less `{PREDICATE, NULL_TEST, DISJUNCTION}`), as the accepted RFC's §10 prose says,
though the spike's standalone count rows on it also passed: no root-id count was measured there. On `SINGLE_TABLE` a
dotted path's column is its first segment's (the subtype's own attribute, or its foreign key); a join or path through a
shared column, and an attribute whose columns the renderer can't read, are refused, since only a shared column's own
read was measured. A mapping variant takes
the table less the cells its runs lacked. Because `ne`, `notIn` and their field and sub-select forms render an `IS NULL`
branch (R-FLT-04), the engine reports them as `{PREDICATE, NULL_TEST, DISJUNCTION}`, the spike's envelope for them, not
as a plain `PREDICATE`; otherwise a shared column or a variant would admit a null-accepting count the spike saw
undercount. An `add(...)` predicate's SQL may accept nulls too, but its condition records no column, so it can't report
even that set: the engine refuses a subtype treat reached while it renders (`MQ4016`, before its statement runs),
whatever the table admits; a child statement's `add(...)` renders when the call's fetch plan is built, before the first
statement (R-FCH-02). A correlated count's `{SELECT, AGGREGATE, SUBQUERY, LEFT_JOIN}` is refused: the spike counted that
left treated join from an untreated sub-select root, which the engine reports unanchored, and the only anchored site
with that set treats twice, which nobody ran. The anchored `PREDICATE` sets with `SUBQUERY` run as a path `exists` under
a treat (AC-VND-19). Every admitted cell is a TCK case, so the sets no definition reaches are refused: the `NULL_TEST`
sets with `SUBQUERY` and no `PREDICATE` (a null test inside a path `exists` also reports the exists' `PREDICATE`), and
every shared-column set with `SUBQUERY`, content and count (a path `exists` reads only columns on its path, an outer
column inside it is `MQ1302`, and a path through a shared column is refused). The TCK probes the renderer with
synthesized sites over every use set of at most four uses, per strategy, shape, anchoring, shared column and mapping
variant, and asserts the admitted sets equal the ones its cases ran.
`TYPE` cells wait for M28.5, which adds them with `typeOf`/`ofType` and their TCK cases. Rejected: the RFC table's prose
read as "any join with any predicate context", which admits sets nobody ran. *Amended by D-407:* below an embeddable
a dotted path's columns are those of the component it names, and what a row of another type could show in is refused; a
one-to-one without a foreign key of its own is admitted as a join of the treat itself, for the subtype in its `ON`.
→ `vendor/40` R-VND-26, `api/10` R-COL-35.

**D-157 — The engine declares the sub-select roots it narrows; the preflight expects only those (M28.4, 2026-10-20,
user decision).** `TreatRenderer#preflight` takes a fourth argument, the statement's `List<ExpectedNarrowing>`: each
sub-select root the engine narrowed through a treat on purpose, with every subtype it was treated as, in build order and
compared as a multiset, so two equal `exists` are two entries (`BuiltQuery#expectedNarrowings()`, one list per built
statement, each later keyset page shape its own build's). `ExpectedNarrowing(kind, entity, types)` and its `Kind` are
`@EngineFacing @Incubating`; `types` is a non-empty, unmodifiable copy of subtypes of `entity` (INV-9), and a renderer
refuses a kind it doesn't know. M28.4's one kind is `EXISTS_ROOT`: the correlated root of a path `exists`, read through
a treat; M28.5 adds one for `ofType`. The engine declares it only where Hibernate narrows the root, as measured on
6.6.58 and 7.4.11 on every strategy: a treat of the correlated root narrows it, whether a column of the treated root is
read at the top of the `exists`' own filters, under a `not`, inside a `CASE`, or not at all (a join from the treat
alone narrows); but an `or` that reads a column of the treated root in some of its branches only keeps the root whole,
even beside a read at the top, and so does an untreated read of the root (which `MQ1302` keeps out of a path `exists`).
So an `or` that reads such a column in some branches only withdraws the declaration; an `or` reading it in every branch,
which Hibernate narrows, still does, and one reading only the path's joined columns doesn't count. A position the
engine declares and the provider doesn't narrow, or the other way round, is `MQ4016`, never a lost row. Nothing else is declared, so an `in` sub-select's own treated root, a
`CASE WHEN EXISTS`, and any other narrowed sub-select root stay `MQ4016`. A correlated count's own treated sub-select
root is not declared: measured on 6.6.58 and 7.4.11, all three strategies, the treat in the counted column or in a
filter, neither line narrows it (pruning skips projection uses, and a fresh sub-select root stays untreated), so there
is nothing to expect; if a later line did narrow it, the preflight refuses it as unattributed, which is the fail-closed
answer. Hibernate's preflight matches each narrowed sub-select root to a declaration: the root's sub-select must be a
direct operand of an `exists` in its parent's `where` or `having` (under `AND`, `OR` and `NOT`; not inside an
expression or a `CASE`), correlated to an untreated parent root by a top-level `=` of their single id columns, and its
narrowing must equal what a treat as the declared subtype renders: the derived table's discriminator values on
`SINGLE_TABLE` (a column or a `@DiscriminatorFormula`, whose template is rendered over the derived table's alias), the
tables it is `INNER` joined to on `JOINED`, the union's tables on `TABLE_PER_CLASS`, compared lexically as the root
check compares them. Measured on both lines: the union of a treat as a subtype that has subtypes of its own also keeps
the root entity's own table. That table is expected only for a declared subtype with subtypes of its own, and only when
none of its rows can match: its union branch reads a null id (`null as id`, or `cast(null as bigint) as id` on some
dialects), which the required id correlation never matches, as both lines render a read of the subtype's own column; or
a `clazz_` restriction to exactly the declared subtype's concrete entities is a top-level conjunct of the sub-select's
`where` or of the condition of an `INNER` join from the root, which drops a failing row as the `where` does, as both
lines render a join from the treat. A branch that keeps its id and is read only through a `CASE` guard, as both lines
render a read of an inherited column such as `status`, is refused: an `is null` of the guarded column matches the root
table's rows, so a `not exists` would drop the outer row. A leaf subtype never keeps it. The `@DiscriminatorFormula`
derived table is expected only for a declared `EXISTS_ROOT`, and only when its restriction's values are exactly the
declared subtype's concrete discriminator values; on the statement's own root it stays refused. A discriminator
restriction in a `where` is recognised for every strategy: a column, a formula, `TABLE_PER_CLASS`'s `clazz_` and
`JOINED`'s `CASE` (typed by its discriminator mapping; 6.6 renders it with no column, so there it is never attributed
and is refused). A top-level `in` or `=` on a root's discriminator must admit every concrete entity the root is read
as, its own, or the declared subtype's for a root that consumed a declaration; any other read of it outside a `CASE`
guard is refused. A narrowed root that consumes no declaration, a declaration left unconsumed, an unknown kind, a
declaration of several subtypes, and two declarations of one kind and entity naming different subtypes ("cannot
attribute") are `MQ4016`. Rejected: pairing each narrowed root with a `TreatSite`. Sites are a set per call, so two
equal `exists` collapse; a site is a read, not a narrowing; sites are per call while statements differ (a count drops a
correlated count, primary-key-first steps and later keyset pages build their own); and the pairing failed on both
lines, since a correlated root shares its `NavigablePath` with the outer root and `getCorrelatedRoot()` returns itself,
so no ordinal or path matches in the AST. S3 never measured sub-selects, so this is the first rule for them.
→ `vendor/40` R-VND-26, AC-VND-21, `rfc/0016` §11 guard 3.

**D-158 — How `typeOf` and `ofType` reach the build and the preflight (M28.5, 2026-10-20).** Six choices the RFC left to
the slice. (1) The build reads `ofType`'s subtypes from the persistence unit's `Metamodel`, which a `CriteriaBuilder`
doesn't expose, so `RenderOptions` gains `withMetamodel(Metamodel)` and a package-private `metamodel()`. Both sit on the
D-86 `@EngineFacing` type, so they are not API; the executor sets it from its factory and scratch options keep it with
the renderers. An `ofType` rendered without one is `MQ4014`, as a missing renderer is. The expansion keeps the concrete
entities only, in class-name order, so the IN list repeats across runs, and renders type literals rather than binds,
which the preflight reads to attribute it. (2) The varargs forms carry no `@SafeVarargs`, which an interface method
can't (D-87); the RFC's sketch had it. A `Collection` form sits beside them, as `in` has, so an empty collection needs
no `Optional`. (3) `notOfType` renders `TYPE NOT IN (...)`, measured on the root, and only over a node reached through a
LEFT join adds `OR TYPE IS NULL` (rendered as a `CASE` since D-203), the measured `notOfType`-over-LEFT envelope `{PREDICATE, NEGATED, NULL_TEST,
DISJUNCTION, LEFT_JOIN, TYPE}`; over the root or an INNER join its site is `{PREDICATE, TYPE}` (plus the join use). (4)
The engine refuses a `typeOf` read (select, order or group key) over a LEFT-joined node itself, since both lines fail on
it; a `typeOf` group key is exempt from the treated-group-key refusal (Q-27), and a selected group key is one site,
`{SELECT, GROUP_BY}` with its other uses. The `JOINED`-without-discriminator order refusal needs the persister, so it is
the Hibernate renderer's. (5) `ExpectedNarrowing.Kind#TYPE_RESTRICTION` is declared for a non-empty `ofType` only where
it is a top-level conjunct of a select statement's own `where`: not under `or`, `not`, a `CASE`, `add(...)` or in a
sub-select, where narrowing the node to the rendered classes would lose rows, and only over the statement's untreated
root, never a joined node of its entity such as a self-join; its `entity` is the root's entity and its `types` the
rendered classes. A type read over a treated node, a treat of the root or a downcast join, measures no cell and is
`MQ4016` before any statement. The Hibernate preflight lets the statement's single root of that entity be narrowed to any
rows that hold every declared type's, in its table expression, its `INNER` joins or a top-level discriminator
restriction, and needs no narrowing to consume it; any other narrowing stays refused. (6) The Hibernate renderer admits
the `TYPE` cells measured `ALLOW` in the spike's table, the `JOINED` order only where the persister maps a physical
discriminator, and `{PREDICATE, DISJUNCTION, TYPE}` from the `COMBINED_TYPE_TREAT/OR` rows, a type site beside a treated
one admitted per site (RFC 0016 §10). (7) An `ofType` built without a metamodel reuses `MQ4014`: only a custom executor
that wires a `TreatRenderer` without one reaches it. (8) Three cells the table doesn't name as such are admitted:
`{PREDICATE, DISJUNCTION, TYPE}`, a subset of the measured `DISJUNCTION+LEFT_JOIN+NEGATED+NULL_TEST+PREDICATE+TYPE`
envelope and admitted per site; `{SELECT, GROUP_BY, TYPE}`, the engine's site for the table's `GROUP_BY+TYPE` row, whose
count of groups is a `GROUPED_COUNT` site, counted client-side on `JOINED` without a discriminator (D-159); and the
`TYPE` cells on the measured mapping variants, as their content cells are. Each has a TCK case. (9) On 6.6 a `JOINED`
statement with a treated read and an `ofType` stays refused by the preflight (`MQ4016`), which can't attribute the type
restriction to its root; 7.4 admits and runs it. → `api/10` R-COL-36, `api/12` R-FLT-28, `vendor/40` R-VND-26.

**D-159 — A refused count of groups runs client-side (M28.5, 2026-10-20, user decision).** On `JOINED` without a
physical discriminator, on 6.6 and 7.4, Hibernate's `createCountQuery()` drops the subtype joins from its derived
table, and its `CASE` type then reads one type for every row: a page grouped by `typeOf(ROOT)` reported a total of 1
for 4 groups, silently, while its content was right. A count over groups whose type site the renderer refuses as
`GROUPED_COUNT`, the new `@Incubating` `StatementShape` of a grouped statement's count, runs client-side: the engine
runs the grouped statement and counts its rows, as R-EXE-03's portable path does. Its sites are checked as `GROUPED`
instead (`MQ4016` when refused there too), its statement is preflighted as `GROUPED`, and each such count logs a
WARNING with the renderer's reason and no bound value (D-95). The decision is per call, never kept (INV-9). Hibernate
refuses it on `JOINED` without a physical discriminator, the same mapping fact that refuses a `typeOf` order there
(D-158 (4)), because `createCountQuery` drops the subtype joins; it admits it elsewhere as its `GROUPED` cell. Unknown
shapes are refused (R-VND-26), so another renderer counts these groups client-side until it admits the shape.
Refusing the grouped type site outright was rejected: the content is right, and only the provider's count is wrong.
→ `engine/20` R-EXE-03, `api/10` R-COL-36, `vendor/40` R-VND-26.

**D-160 — Duplicate identity and filter-only to-many repeats (M28.6, 2026-10-20, user decision).**
R-PAG-26's `MQ2213` guards identity duplicates only, on every root, including a non-id model key matching two rows.
When `filterOnlyToManyJoin(built).isPresent()`, rows repeated by a to-many join that only a predicate uses retain
existing deduplication (R-PAG-02, D-99, AC-PAG-12/13/23) and never raise `MQ2213`. For `byKeys` and `one(q, key)`,
such a join keeps `MQ2003` and its existing `Filters.exists` hint; without that join, duplicate keys are `MQ2213`.
Child rows remain deduplicated per parent (R-FCH-04, D-99), even with a nested fetch plan; only parent rows are in
R-PAG-26's scope. → `engine/20` R-EXE-12, R-EXE-13, `engine/21` R-PAG-26.

*Amended by D-369:* a repeated key anywhere in an export page is `MQ2213`, adjacent or not.

**D-161 — Check TABLE_PER_CLASS treated join targets as well as roots (M28, 2026-10-20, user decision).**
D-157's root preflight does not prove that an `INNER` downcast target excludes other concrete types. The admitted
`READ INNER_JOIN+SELECT TABLE_PER_CLASS` cell (`rfc/0016-spike-data/renderer-allowlist.tsv:238`) was measured with a
concrete base, but only the subtype's `number` selected. On both 6.6.58 and 7.4.11, selecting inherited `id` or
`status` keeps the concrete base branch's real join key; guarding those selected values with a `CASE` still lets
the base match the `INNER` join. Extend R-VND-26 guard 3 before any JDBC statement: collect declared treated joins
from the statement's SQM, associate them with the translated SQL table groups, and check every union branch outside
the declared subtype's tables. Admit it only with a NULL key in a mandatory join equality or an effective subtype
restriction (the `where`, its own `ON`, or an `INNER` join from the target), reusing D-157's lexical NULL projection
and discriminator checks. Unknown or unattributable shapes are `MQ4016`. Subtype-only `number` still runs: the
extra base branch projects a NULL id and cannot match. A to-one `LEFT` join may keep a real base key when all its
target column reads in `select`, `where`, `group by`, `having` and `order by`, including its hidden presence key
and later-page keyset predicates, are NULL for that branch, either projected NULL or guarded by a subtype `CASE`
with a NULL `ELSE`; it then yields `Optional.empty()`. Reads through any join nested under the treated target
count as target reads too. Any read not proven NULL or guarded on every outside branch is `MQ4016`; an unguarded
presence key never produces `Optional.of` a view of NULLs. Walk derived roots and joins and 7.4 FROM-function
arguments when collecting the SQM declarations, including grouped counts wrapped in a derived table. A SQL TPC
union join with no recorded treated declaration fails closed even inside a `QueryPartTableReference`.
Keep the site allow-list as the first guard; this statement-specific
check refines it without a new SPI or diagnostic. *Amended by D-399:* a join proved untreated passes without a
declaration. → `vendor/40` R-VND-26, AC-VND-21; D-157.

**D-162 — What an anchored source body admits (M28.8, 2026-10-20).** Four choices R-SRC-20 left to the slice. (1) A
body is anchored, its sites `anchored = true`, when it is ungrouped and reads an entity root itself: a plain body and
each branch of a combination. A grouped body stays `GROUPED`, and a recursive body and a body over another source stay
unanchored, since no anchor was measured there. (2) The Hibernate renderer admits the spike's measured source rows
only, `{SELECT}` and `{NULL_TEST}` (`READ SELECT+SOURCE`, `NULL_TEST+SOURCE`, run with the body reading the root id),
on the three core strategies over an unshared column; a mapping variant and a shared `SINGLE_TABLE` column have no
source row, so they are refused. (3) `{SELECT, TYPE}` is admitted too, though the spike ran no type read in a body:
R-SRC-20 names `@Subtype` fields in a source, a type read makes no treated statement (R-COL-36), and it is the content
cell the spike measured, read from a CTE. Its TCK case runs per strategy, as D-158's unnamed cells do, and found that
on `JOINED` without a physical discriminator both lines read the root's class on every row of the body, so there it
is refused (`MQ4016`), as a type order is (R-COL-36). (4) A combined
body's branches select `mq_0id` all or none: when one branch with a treated node reads no untreated root id, each
branch selects its own, so a `unionAll` keeps one arity; a `union`, `intersect` or `except` that would need it stays
`MQ4016` (R-COL-35), as does a combination needing it with such an operation anywhere in it, nested under a
`unionAll` included: every branch would select the anchor, so a nested `union` would stop collapsing and an `except`
would remove nothing. Once a combination needs it, every branch's root id is checked before any statement: a composite
id, or root ids differing in Java type, is `MQ4016`, since the anchor column would have no one type. A window
function's argument over a treated node is reported as an aggregate argument and refused as one, in every statement, a
query's select list as well as a source body: no cell measured a window over a treated argument in any shape, and
D-155 admits measured sets only. → `api/17` R-SRC-20, `api/10` R-COL-35, `vendor/40` R-VND-26.

**D-163 — The offline report skips the preflight (M28.8, 2026-10-20).** `rfc/0016` §10 item 5 has `PortabilityCheck`
report treat sites from the table's answer alone, since the preflight was never run over R-VND-20's offline factory.
The dry run calls the executor as a deployment does, so the skip sits with the provider that boots offline:
Hibernate's `offlineProperties` adds a library setting, `com.rey.modelquery.hibernate.offline_boot`, whose value is a
private token object rather than a string, and a renderer built over a factory carrying that very object accepts every
select statement in `preflight`: a user who sets the key, to `"true"` or anything else, still gets the preflight; `refusal` is unchanged, so each site
is still `MQ4014` without a renderer and `MQ4016` outside the table, per target. No public API or `PortabilityCheck`
change: the executor cannot tell an offline factory from a live one, and a provider's own offline boot is what knows.
A statement the preflight would refuse is therefore reported offline as reached and refused only at execution, the
blind spot `rfc/0016` records for the offline check. → `vendor/40` R-VND-26, AC-VND-17.

**D-164 — A nested `exists` under a treated `exists` path is refused by the table (M28 gate).** A path `exists` nested
under an `exists` whose path holds a treat correlates on a treated node: its sites carry `TreatUse` `CORRELATION`,
which the Hibernate table refuses (`MQ4016`); a lifted `Outer.column` read carries it too. The engine itself refuses
only a non-join correlation target, with `MQ4016` rather than a cast (CC-ERR-01). The mark applies when the outer
path holds a treat anywhere, not only at its leaf (deliberately fail-closed). Amends R-FLT-11, R-VND-26.

**D-165 — Guard 3 also covers the source bodies a definition reads (M28 gate).** The statement preflight runs for a
definition whose own statement, or a source body it reads (sources, set-operation branches, inner sources), holds a
treated node. The `mq_0id` anchor and `MQ2214` still key on the top statement's own treat. Amends R-VND-26.

**D-166 — `named(...)` on a treated join is `MQ1106` (M28 gate).** `named(...)` on a treated join is `MQ1106` like
`as` and `on`; apply those modifiers before treating. Amends R-COL-34, R-GEN-41.

**D-167 — Custom filter operators (RFC 0017, 2026-10-21, user decision).** A filter applies a typed, named
`FilterOperator<C, V>`, an immutable `core` definition compared by identity (R-INS-04 amended), with `Filters.op` and
`Having.op` in value, `Optional` and field form; its renderer gets the column's path and an operand expression, never
the value, and `null` or a thrown `RuntimeException` from it is `MQ1313`. The engine binds the value per statement:
converted for the `<C, C>` form, unconverted for `<C, V>`, typed by the column's mapping through the provider's
`OperandBinder` (`ProviderSupport#operands(emf)`, carried by `RenderOptions.withOperandBinder`) or by the declared
value type. Hibernate's binder is a `JpaCriteriaParameter` typed by the column's node type (the spike's
`ANTICIPATED_PATH`), served on 6.6.x and 7.4.x only, one reflective adapter with two line differences (the
constructor's `BindableType` package, and the `getSqmPathType()` unwrap on 6.6 only); a node type it doesn't expect
is `MQ1502`, never a fallback to `cb.parameter(class)`, and each line has a TCK case. Without a binder only
mapping-independent values bind and the rest are `MQ1502`, because a class-typed parameter binds a `STRING` enum by
ordinal, which MySQL answers silently wrong over a `varchar` column (every row) and a native `enum(...)` column (no
row). `OperatorFeature` is a `core` enum (`ILIKE`, `REGEX_MATCH`, `ARRAY_CONTAINMENT`, `JSONB_CONTAINMENT`,
`FULL_TEXT`); the gate is two checks at render time, before any statement, the vendor's
(`VendorProfile#operators`, `MQ4015`) and then the provider's (`ProviderSupport#operators(emf, f)`, `MQ4014`),
resolved once per executor into a gate `RenderOptions` carries; no gate is `MQ4014`, and `checkPhases` uses a
stand-in (D-132). Hibernate's provider answers a pattern feature by looking its `mq_*` function up in the factory's
registry, and `ILIKE` by dialect (PostgreSQL's and H2's, never MySQL's emulation). `model-query-hibernate`'s
`HibernateOperators` ships `ilike(LikeMode)`, `regexMatch()`, `arrayContains()`, `arrayOverlaps()`, `jsonbContains()`
and `fullTextMatch(String configuration)`; every `mq_*` function, `mq_array_contains` and `mq_array_overlaps`
included, is registered for PostgreSQL's dialect only. Full text is a value-form operator whose configuration is a
required plain, optionally schema-qualified SQL identifier (`MQ1315` otherwise), rendered as a literal so the
expression index matches; the tsquery function (`plainto_tsquery` or `websearch_to_tsquery`) is chosen by a probe
that opens its slice. An `OPERATOR` condition is refused inside `Expr.cases()` (`MQ1505`); any `op` in an arbiter's
`where` and a value-form one in a conflict update's `where` are `MQ1804`; `op` adds no NULL handling (R-FLT-22). The
docs page says a renderer must use the `right` it is given, and that index use is the planner's per plan: under a
generic plan `ILIKE` over a trigram index and `jsonb @>` were a Seq Scan, and `~` over a trigram index is unmeasured.
Every new type and member is `@Incubating`. Rejected: `applyInferableType` (types nothing by the mapping),
`SqmCriteriaNodeBuilder#value` (an `internal` package, inlines under `value_handling_mode=inline`, breaks for enums,
`@Convert` and arrays there), a function's `ARGUMENT_OR_IMPLIED_RESULT_TYPE` (catalogue functions only, not
`@Convert`), Hibernate's own array functions (registered on H2, where they fail or emulate, so the provider check
can't gate them), `ILIKE` answered true on every dialect, full text as a field form over `Expr.function` operands or
with a bound or default configuration, a built-in `ilike` per vendor (D-22, R-VND-10), SQL templates in `core`, a
renderer given the raw value, binding through `Expr.value`, one vendor check only, and `OperatorFeature` in `jpa`.
→ `rfc/0017`, `rfc/0017-spike-results.md`, `api/10` R-COL-17, R-COL-18, `api/12` R-FLT-20..22, `api/13`, `api/14`
R-WRT-34, R-WRT-52, `api/16` R-INS-04, R-INS-07, R-INS-13, `vendor/40` R-VND-23, R-VND-24, `reference/90` `MQ1313`,
`MQ1315`, `MQ1502`, `MQ1804`, `MQ4014`, `MQ4015`, D-148, Q-28.

**D-168 — What `rfc/0017` left to the core slice (M29.1, 2026-10-21).** (1) `requiringAttribute`, `requires` and
`preparing` each replace that setting on the new instance rather than adding to it: an operator has at most one
attribute check, one feature and one `prepare`, and composing them is the caller's. (2) `prepare` runs once, when the
filter is added, before conversion, so its value is converted and bound as is; a `null` from it or a thrown
`RuntimeException` is `MQ1313`, as the renderer's is, since both are the operator's own code, and a
`ModelQueryException` keeps its code (order superseded by D-171 (6)). (3) An `Optional`, `Collection` or `Map` value is `MQ1502` when the filter is
added, since no binder takes one; the mapping-independent check and the feature check run at render time, where the
binder and the gate are known. (4) "A number" without a binder is a `java.lang` or `java.math` `Number` (a
`Long`, a `BigDecimal`), not any `Number` subclass, which a class-typed parameter can't bind. (5) The field form's
`MQ1001` check is `compare`'s, for the `<C, C>` form only: in the `<C, V>` form the sides are of different types by
design. (6) With no `OperandBinder`, a `Boolean` or `UUID` value is `MQ1502` too, amending `rfc/0017` §2 step 5
(user, 2026-10-21): a class-typed parameter binds a `Boolean` as the database's boolean and a `UUID` as its native or
binary form, so a column mapped to `'Y'`/`'N'` or a `UUID` stored as `char(36)` would silently match nothing (INV-5).
Only a `String`, a `java.lang` or `java.math` number and a `java.time` value bind without a binder, and an array of
`java.time` values is an array, not a `java.time` value. → `api/12` R-FLT-20, R-FLT-21, `reference/90` `MQ1313`,
`MQ1502`.

**D-169 — What `rfc/0017` left to the engine slice (M29.2, 2026-10-21).** (1) The gate is `core.OperatorGate`, an
immutable value of the vendor's name and two feature sets, built by `OperatorGate.of(vendor, vendorFeatures,
providerFeatures)`; the executor fills it by asking `VendorProfile#operators` and `ProviderSupport#operators(emf, f)`
for every `OperatorFeature` once, when it is built, so no render asks a profile and `core` raises both codes, the
vendor's `MQ4015` first. Rejected: a gate interface `core` calls per render, which would let a provider's answer change
between statements of one query. (2) `OperandBinder` lives in `core` (`RenderOptions` carries it and `core` can't see
`jpa`) and types the `<C, C>` form only, by the rendered column or aggregate expression. The `<C, V>` form keeps the
no-binder rule even with a binder: its value has no column mapping to type it, and a parameter typed by its declared
class is the bind the rule exists to refuse; this supersedes `rfc/0017` §2 step 4's binder call for the `<C, V>` form
(user, 2026-10-21), and the RFC is left as written. (3) A binder that throws a `RuntimeException`, returns `null` or
returns a parameter the statement already binds is `MQ1502` naming the operator and the column, the exception as the
cause; a parameter binds one value per statement, so a reused one would bind the later value twice (INV-5), and a
write's sub-query whose binds repeat one of its statement's is `MQ1502` too, when they are merged; a
`ModelQueryException` it throws keeps its code. (4) `checkPhases`' stand-in gate serves every feature and, as D-132's
scratch sequence renderer, is a fallback: when the executor passes its own gate, that gate decides the scratch builds
too, with the codes the real build would raise. The stand-in gate has a stand-in `OperandBinder` beside it, returning
`cb.parameter(type)`, so `checkPhases(cb)`, which has no executor options, doesn't refuse an enum, `Boolean`, `UUID` or converted
`op` value with `MQ1502` (D-168 (6)): scratch statements never run, so the bind is never observed. With executor options
the scratch build uses the options' binder or none, as the real build does, so options that carry no binder still refuse
such a value with `MQ1502`. (5) `Expr.cases().when(...)` refuses an `op` with `MQ1505` when the
filter is added, as it refuses `exists`; an arbiter's `where` refuses any `op` with `MQ1804` at `build()`, and a
conflict update's `where` refuses a value-form `op` on first execution, where it refuses `Expr.value`, naming the
operator. → `api/10` R-COL-17, `api/12` R-FLT-20, R-FLT-21, `api/14` R-WRT-34, R-WRT-52, `vendor/40` R-VND-23, R-VND-24,
`reference/90` `MQ1502`, `MQ1505`, `MQ1804`, `MQ4014`, `MQ4015`.

**D-170 — Hibernate's operand binder (M29.3, 2026-10-21).** (1) One adapter, `HibernateOperandBinder`, serves both
measured lines; `operands(emf)` returns it on the 6.6.x and 7.4.x lines only, by the same line check as `treats(emf)`
(R-VND-26), and is empty with one WARN per factory elsewhere, so a later line whose internals moved binds only the
mapping-independent values (D-168) rather than binding through internals nobody measured. (2) It builds
`JpaCriteriaParameter(null, type, false, nodeBuilder)` (`rfc/0017-spike-results.md` consequence 1); the constructor is
found by its shape, so its `BindableType` package (`org.hibernate.query` on 6.6, `org.hibernate.type` on 7.4) needs no
per-line class. (3) Which node type each line expects is fixed per line, not discovered: on 6.6 a path's node type is
a path source unwrapped through `getSqmPathType()`, and an aggregate's may already be the basic type; on 7.4 the node
type is the basic type and is never unwrapped. The unwrapped type must be a `BasicType` the constructor takes; anything
else, an entity or embeddable path included, throws, which the engine reports as `MQ1502` naming the operator and the
column (D-169 (3)). Rejected: the spike's fallback to the raw node type when the unwrap is missing, which on 6.6
fails late with a `ConversionException` for an enum or a `@Convert` value, and on a moved line could bind by class.
(4) Only a path, or an aggregate over one (its single argument a path, `DISTINCT` or not), is typed by its node type:
for any other expression (a function, `coalesce`, `CASE`, arithmetic, a literal, a sub-query or correlated column, an
aggregate over one of these) Hibernate may infer the node type from the expression's Java class alone, so an enum over
`function("f", Phase.class, path)` would bind by ordinal and match nothing (R-FLT-21, INV-5). The binder declines those
through `OperandBinder#typesBy`, a default method that is `true` unless overridden, and the engine applies the
no-binder rule (D-168 (6)): a `String`, `java.lang` or `java.math` number or `java.time` value binds by its class,
anything else is `MQ1502` naming the operator and the column. Its `parameter` throws for a declined expression too.
Rejected: the binder throwing for every such expression, which would refuse a `String` over `upper(name)` that binds
correctly by class; repeating the no-binder check in `model-query-hibernate`. → `vendor/40` R-VND-24, `api/12`
R-FLT-21, AC-FLT-22, `reference/90` `MQ1502`.

**D-171 — Hibernate's provider check, `ilike` and `regexMatch` (M29.4, 2026-10-21).** (1) The `FunctionContributor`,
`HibernateOperatorFunctions`, registers `mq_regex_match` as `(?1 ~ ?2)`, boolean, exactly two arguments (`regexMatch`'s pattern is unconverted, D-174), when the
dialect is a `PostgreSQLDialect` (subclasses included; `CockroachDialect` is not one). The API is the same on both
lines. (2) `ProviderSupport#operators(emf, f)` answers `ILIKE` by the dialect (PostgreSQL's or H2's; D-175 replaces the
list with `supportsCaseInsensitiveLike()`), and a pattern
feature by looking up each `mq_*` function it renders through in the factory's registry, all of which must be there:
`mq_array_contains` and `mq_array_overlaps` for `ARRAY_CONTAINMENT`, `mq_jsonb_contains`, `mq_ts_match`. The three
not registered yet answer `false` until their slices register them. Another provider's factory answers `false`.
(3) `ilike(mode)` prepares its value with `LikeMode#pattern`, the helper `like` uses, moved from `ConditionGroup` to
`LikeMode` as an `@EngineFacing` method beside `escapeCharacter()`, so the two can't drift; `like`'s SQL is unchanged.
Like `like`, `EXACT` passes no escape character, which Hibernate renders as `escape ''` on PostgreSQL and H2. In the
field form there is no value to prepare: the right column is the pattern as stored, so a stored `\` is literal under
`EXACT` and escapes the next character under the other modes. (4) The operator names are `ilike(<MODE>)` and
`regexMatch`; each factory returns one cached instance. (5) A renderer given a criteria builder that isn't Hibernate's
throws `MQ4014`: only a provider check answering `ILIKE` true for another provider reaches it. (6) For a
`FilterOperator<C, C>` a converted column's converter runs before `prepare`, so `prepare` builds on the attribute
value as `like` builds its pattern (user, 2026-10-21: like's order). This supersedes D-168 (2)'s step order, under
which `ilike(CONTAINS)` "12" over a converter adding `SKU-` bound `SKU-%12%` where `like` binds `%SKU-12%`, different
rows with no error (INV-5); `rfc/0017` stays as written. Since `prepare` is a `C -> C`, such an operator on a converted
column whose attribute type is not `C` is `MQ1001` when the filter is added, never a `ClassCastException`; with no
`prepare`, in the field form and in the `<C, V>` form nothing changes. (7) A JPA `@Convert` attribute is not a
`ColumnConverter`: Hibernate itself runs its `AttributeConverter` on the bound pattern, measured on both lines and
Tier 1 (`ConvertedLikeTest`). `like`'s finished pattern is converted, as a parameter and as an inlined literal, and
`ilike`'s, typed by the binder (D-170), is too; `likeIgnoreCase`'s is not, since the parameter meets `lower(col)`, so
over a converter adding `SKU:` its `EXACT` "A12" binds `a12` and misses the stored `SKU:a12`: silently no rows. That is
recorded as found, not changed here (shipped `like` behaviour; see Q-30, resolved by D-177). → `vendor/40` R-VND-23,
`api/12` R-FLT-06, R-FLT-20, R-FLT-21, AC-FLT-21, AC-FLT-24, `reference/90` `MQ1001`, `rfc/0017` §4.

**D-172 — Array and `jsonb` containment (M29.5, 2026-10-21).** (1) `HibernateOperatorFunctions` registers
`mq_array_contains` as `(?1 @> ?2)`, `mq_array_overlaps` as `(?1 && ?2)` and `mq_jsonb_contains` as
`(?1 @> cast(?2 as jsonb))`, boolean-valued with two arguments, in the same PostgreSQL-dialect branch as
`mq_regex_match` (user, 2026-10-21: PostgreSQL's dialect only), so `ARRAY_CONTAINMENT` and `JSONB_CONTAINMENT` now
answer `true` there and `false` on every other dialect; `FULL_TEXT` still answers `false` (D-171 (2); served
since D-173). Never
Hibernate's `array_includes` / `array_overlaps`, which are registered on H2 too (`rfc/0017` §4). (2) The names are
`arrayContains`, `arrayOverlaps` and `jsonbContains`; each factory returns one instance shared by every element or
column type, so `arrayContains()` for `String[]` and for `Integer[]` is the same object. (3) None requires an
attribute type: an array operator's column is an `E[]` by its type, and `jsonbContains` takes any column; an array
guard would refuse a `List<String>` attribute behind a `ColumnConverter` (user, 2026-10-21). `arrayContains` and
`arrayOverlaps` take a boxed-array model type (`Integer[]`, not `int[]`): a primitive array has no binder typing in
`rfc/0017` §4, and support for one would be additive later (user, 2026-10-21; amended at the M29 gate). The array
operators' value has no declared type and binds through the `OperandBinder` typed by the column (D-170); with no
binder it is `MQ1502` (D-168 (6)). `jsonbContains`'s value is the document's text, bound as a `String` and never
converted (the `<C, V>` form). (4) The library doesn't parse that text: no JSON library is a dependency of the
hibernate module (Jackson is absent on 6.6); malformed text is PostgreSQL's error when the statement runs, loud rather
than silently wrong (INV-5), as an invalid `regexMatch` pattern is. (5) PostgreSQL's
semantics pass through unchanged: every array contains the empty one, and a `null` column matches neither a filter
nor its `not(...)`. → `vendor/40` R-VND-23, `api/12` R-FLT-20, AC-FLT-24, `rfc/0017` §4.

**D-173 — Full text through `plainto_tsquery` (M29.6, 2026-10-21).** (1) The request text goes through
`plainto_tsquery`, not `websearch_to_tsquery` (user, 2026-10-21). A probe on PostgreSQL 17, both lines, over the rows
`Acme Corp`, `Acme Industries`, `Global Corp`, `O'Brien and Sons`, `The "Best" Widgets` and a `null`: neither function
raised a database error on any input, and both kept `gin (to_tsvector('english', name))` (a Bitmap Index Scan with
`enable_seqscan = off`, and under `force_generic_plan`). `plainto_tsquery` reads the text as words that must all
match: `acme corp`, `acme, corp.`, `"acme corp"`, `acme or corp` and `acme -corp` are all `'acm' & 'corp'` (Acme
Corp); `o'brien` is `'o' & 'brien'`; operators (`&`, `:*`, `-`) are ignored. `websearch_to_tsquery` reads it as a
query language: `acme or corp` is `'acm' | 'corp'`, quotes make a phrase, and `-` negates, so `-acme` is `!'acm'` and
matches every non-null row without the word (three of five here): a search box turning a narrowing filter into a
nearly full match from a pasted hyphen is silently wrong (INV-5). `websearch_to_tsquery` may come later as a separate
operator. `to_tsquery` stays out (`rfc/0017` §4). (2) Text with no lexemes (empty, blank, only stop words such as
`the`, or only operators such as `&|!():*`) matches no row, never every row, and PostgreSQL raises only a notice
(`text-search query doesn't contain lexemes` / `contains only stop words`), no error; the library doesn't refuse it,
and the javadoc tells callers to skip the filter for blank input (user, 2026-10-21). (3) `HibernateOperatorFunctions`
registers `mq_ts_match` as `(to_tsvector(?1, ?2) @@ plainto_tsquery(?1, ?3))`, boolean-valued with three arguments,
in the PostgreSQL-dialect branch, so `FULL_TEXT` now answers `true` there and `false` elsewhere. Both calls sit in the
pattern and take the one configuration argument, so the two literals can't differ and the statement always has the
form `gin (to_tsvector('<config>', col))` matches. (4) `HibernateOperators.fullTextMatch(String configuration)` is a
`FilterOperator<String, String>` in the `<C, V>` form on a `String` attribute (`MQ1001` otherwise), named
`fullTextMatch(<configuration>)`; the text is bound as a `String`, never converted. The configuration must match
`[A-Za-z_][A-Za-z0-9_]*`, optionally one `.`-qualified more (`english`, `public.my_config`); null, blank or anything
else is `MQ1315` at the factory call, naming it, so nothing can break out of the literal. It is passed as
`cb.literal(configuration)` and renders inline (`to_tsvector('english',…)`), never bound. The factory caches one
instance per configuration in a `ConcurrentHashMap`; an invalid one is never cached. → `vendor/40` R-VND-23,
`api/12` R-FLT-20, R-FLT-21, AC-FLT-32, `reference/90` `MQ1315`, `rfc/0017` §4. (5) The field form
`op(fullTextMatch(c), left, right)` works: it matches one column's text as the query of another (M29 gate).

**D-174 — `regexMatch` takes its pattern unconverted (M29 gate, 2026-10-21).** `regexMatch()` is a
`FilterOperator<String, String>` in the `<C, V>` form: its pattern is text matched against the stored column and is never
passed through a `ColumnConverter` or a JPA `AttributeConverter`, as `jsonbContains`' and `fullTextMatch`'s text isn't
(D-172 (3), D-173). With the `<C, C>` form a converter rewrites the pattern (an upper-casing converter turns `\d` into
`\D`), giving silently wrong rows (INV-5). It binds as a `String` with no binder (D-168 (6), D-169). Rejected: `MQ1001`
on converted columns, which refuses a legitimate regex over converted text. This supersedes D-171's `regexMatch` as a
`<C, C>` operator where it differs. → `api/12` R-FLT-21, AC-FLT-24, `vendor/40` R-VND-23, D-171.

**D-175 — Hibernate answers `ILIKE` by `supportsCaseInsensitiveLike()` (M29 gate, 2026-10-21).** Amends D-171 (2): the
provider's `ILIKE` answer is the dialect's `supportsCaseInsensitiveLike()`, not a list of dialects (user, 2026-10-21).
`AbstractSqlAstTranslator` renders a native `ilike` iff it is `true` and emulates it with `lower()` otherwise, measured
on 6.6.58 and 7.4.11; it is `true` on `PostgreSQLDialect`, `H2Dialect` and `CockroachDialect`. Against the old list,
`CockroachDialect` goes from `false` to `true`, and 7.4's `SpannerPostgreSQLDialect`, which overrides it to `false`, from
`true` to `false` (`MQ4014`). The vendor check still runs first and answers `ILIKE` for PostgreSQL and H2 only
(R-VND-23), so CockroachDB is `MQ4015` unless a profile answers `ILIKE`. → `vendor/40` R-VND-23, AC-FLT-24, D-171.

**D-176 — Inline count, converted ignore-case filters, inline value handling and filter-only to-many joins join 0.10.0
(2026-10-21, user decision).** RFC 0018's four parts ship in 0.10.0 as M30, after M29, with an RFC acceptance spike
first (M30.0): `CountMode.INLINE_COUNT` (Q-29), `likeIgnoreCase` and `eqIgnoreCase` over a JPA `@Convert` attribute
(Q-30), the engine's value paths under `value_handling_mode=inline` (Q-28) and filter-only to-many joins (Q-31). Q-28
keeps R-FLT-08 true under a setting the engine can detect; Q-30 and Q-31 change a shipped filter's rows, which is
cheaper before D-85 freezes it; Q-29 is additive but is decided with them so the freeze review places `CountMode`
once. The freeze moves from M30 to M31 and stays last, and M30's last slice finishes the 0.10.0 release prep.
Everything new is `@Incubating`, so the M31.1 freeze review decides each type. → `rfc/0018`,
`docs/plan/mvp-plan.md` §30–§31, `delivery/62`, D-85, D-148.

**D-177 — Inline count, converted ignore-case filters, inline value handling and filter-only to-many joins
(RFC 0018, 2026-10-21, user decision).** All four parts are accepted for M30 / 0.10.0, with the spike's amendments.

**Part A (Q-29):** keep opt-in `CountMode.INLINE_COUNT`, never the default, with `COUNT`'s exact total and
R-EXE-15's correctness fallbacks and preflight. The window is `count(1) over ()` through `SourceRenderer#window`,
gated by `ProviderSupport#inlineCounts` and a source renderer; Hibernate answers from the dialect's window support.
The user's acceptance gate is no loss beyond run-to-run spread against `COUNT` on selective first pages on both
PostgreSQL and MySQL; a tie qualifies, and flat selective first pages tie on both Hibernate lines and databases.
Grouped middle/deep pages improved to ~0.53–0.71x, while unselective flat pages cost ~8–20x first and ~2–8x
middle/deep (deep PostgreSQL ~1.3–1.4x), and grouped selective first pages cost 14–32x in the laptop fixture
(grouped unselective first pages ~1.04–1.20x), with an offset-0 planner cause inferred, not established by EXPLAIN.
The docs say when it pays and costs and to check real plans; the user chooses the mode, with no automatic
performance fallback. Fallback reasons log once per executor/query, keeping mutable state off shared definitions
(INV-9).

**Part B (Q-30):** keep `OperandBinder#converts`, inspecting the same mapped node type the binder uses, and fold
both sides in SQL with the mapped parameter for converted attributes; unconverted columns render as today.
The spike confirms `eqIgnoreCase`, `EXACT` and `STARTS_WITH` miss over `SKU:` today; `CONTAINS` and `ENDS_WITH`
return the right rows only by accident of their leading `%`, while the proposed rendering works on both lines
and Tier 1. MySQL's default case-folding collation is a control observation. Keep the documented folding-property
and missing-binder limitations; do not refuse converters the provider cannot classify.

**Part C (Q-28):** keep R-FLT-08 under inline handling through `ProviderSupport#inlinesValues` and the shared
`@EngineFacing` value-binding helper: mapped parameter where the binder types the expression, a class-typed
parameter only for R-FLT-21's mapping-independent values, otherwise per-path `MQ1502` before any statement.
The audit observes 23 paths on both lines and Tier 1: 22 input leaks and one already-bound typed-insert control;
explicit-parameter probes preserve mapped types, padding and computed cursors, and the targeted default SQL
control stays equal. Carry the named inventory into R-FLT-08 / AC-FLT-35, classifying structural literals separately;
the broad detector's 20,739 candidates and 912 failing tests per line do not count independent defects.
The ongoing TCK profile covers all execution families. Default rendering stays unchanged; without
`model-query-hibernate`, `inlinesValues` stays false. `MQ1502` remains a `ModelQueryDefinitionException` even for a
call-time key/cursor input the installation cannot bind; its message names that path, not only an operator.

**Part D (Q-31):** keep the whole-predicate correlated semi-join over a second root, with entity equality, only
where no other outer term keeps a to-many join and the root is not treated; customizer joins and §D.1's other
exclusions stay as designed. The spike demonstrates wrong offset-page totals and inflated root aggregates today,
then correct rows, totals, boolean predicates, embedded-id equality and locked reads with the semi-join on both
lines and Tier 1. PostgreSQL ran it roughly 2–3.5x faster than join or DISTINCT, MySQL 8.0 1.4–3.6x slower with
duplicate weedout / a second root lookup; these are single laptop EXPLAINs, so advise checking real plans and
indexes. No unique-per-root escape hatch and no restoration of the duplicating join; document slower shapes.

New ids: R-EXE-15, R-EXE-16, R-VND-27, R-VND-28; AC-EXE-18–24, AC-FLT-33–36. Amend R-EXE-02, R-EXE-04,
R-EXE-14, R-FLT-06–08, R-VND-24, R-PAG-02, R-PAG-21 and AC-PAG-28; move AC-EXE-11, AC-EXE-13 and AC-SPR-19's
`MQ2003` cases to a customizer join or excluded shape. New public types and members are `@Incubating`.
→ `rfc/0018`, `rfc/0018-spike-results.md`, `api/12`, `engine/20–21`, `vendor/40`, `integration/50`,
`reference/90` `MQ1502`, D-167, D-170, D-171, D-175, D-176; Q-28–Q-31 resolved.

**D-178 — A to-one written by id binds its reference past the operand binder (M30.5, 2026-10-22).** Under inline value
handling (D-177 Part C) a to-one assignment written by id binds its reference as `cb.parameter(targetEntityClass)`, not
through the `OperandBinder`: Hibernate's binder throws on an entity path, and R-FLT-21's operator rule would then make
every to-one assignment `MQ1502`, since an entity reference is not a mapping-independent value. The target entity's
class alone gives the parameter its mapping, so the reference binds as its identifier does. Under the default setting
the reference binds as before.
→ `api/12` R-FLT-08, `api/14` R-WRT-14, D-177.

**D-179 — Write, conflict and source values under inline value handling (M30.6, 2026-10-22).** Under inline value
handling (D-177 Part C) a delete's filters and an insert-select's source predicate bind by R-FLT-21's operator rule, as a
query's do. A conflict update's `where` gets a bind channel: its parameters are recorded per statement and the executor
binds them on each insert statement, so `ConflictClause` does not change; `MQ1804` for an `Expr.value` or an operator's
value form still reads the `where` as the default setting renders it. A conflict arbiter predicate stays a literal,
since a partial unique index matches its text. A source's CTE body is no longer built with inline values off: its
parameters are collected per body and bound by the statement that registers it. As a side effect an `Expr.value` in a
source's `where` now binds under the default setting too, where before its parameter was never bound and the statement
could not run. Hibernate 6.6 reports a primitive attribute's node type (`int`, `boolean`) as a JPA basic type that is not a
Hibernate `BasicType`; the operand binder accepts it, since it carries no converter or enum mapping, so a typed insert or
a filter on such a column binds rather than being `MQ1502`.
→ `api/12` R-FLT-08, `api/17` R-SRC-12, `vendor/40` R-VND-24, D-177.

**D-180 — When a read's `where` becomes a semi-join (M30.7, 2026-10-22).** D-177 Part D's eligibility, as built:
(1) the statement must keep no to-many join at all once its selection, order and group keys are rendered, read off the
Criteria root's joins, so a join a selected column, order term or group key makes, by any path, excludes it; with no
outer to-many join, comparing join paths reduces to whether the scratch `where` made any. (2) The scratch reads its
own sub-query root's joins, so a to-many join an `add(...)` predicate makes itself counts too, and moves with the
`where`. (3) "The root is not treated" is applied as no treated node anywhere in the query's own statement
(`TreatChecks.treated`, R-COL-35): such a statement keeps its anchor and root-id count (D-154), and a treat moved into
the sub-query is a site no renderer was measured for. (4) `having` gets a scratch render of its own; one that would
make a to-many join keeps the statement as before, rendering `where` and `having` together (D-26). (5) Sources and a
fetch plan's `through` child loads are never rewritten. (6) Every scratch render runs on a throwaway statement, so no
unused sub-query or parameter reaches the statement; the real sub-query's parameters and repeated binds are added to
the statement's (R-COL-26, R-FLT-09). Which of the `where`'s terms move is D-181.
→ `engine/20` R-EXE-04, R-EXE-14, R-EXE-16, `api/14` R-WRT-10, D-26, D-65, D-154, D-177.

**D-181 — A semi-join leaves the root terms on the statement (M30.7, 2026-10-22).** D-177 Part D moved the whole
`where` into the semi-join's `exists`, so the statement kept no predicate on its own table, and a selective root term
(`id < ?`, a status) could not narrow the outer scan through an index on PostgreSQL or MySQL. Now each top-level
`where` term is rendered alone into a scratch sub-query (D-180 (6)); the split applies only when one of them makes a
to-many join. Then a root term, one that makes no join and no `exists(...)` sub-query, as R-WRT-11 tells a key-first
write's, renders on the statement only, not again inside the sub-query; every other top-level term moves into
`exists (r2 = r and ...)`. A top-level `or` or `not(...)` is one term, so one mixing child and root terms moves whole,
and its meaning is kept as R-WRT-10 keeps it. A term through a to-one join moves too, so a locked read whose `where`
joins only to-one paths beside the to-many one still leaves the statement no join (R-EXE-14). `C(r) and exists (r2 = r
and rest)` chooses the rows `exists (r2 = r and C and rest)` does, since `C` reads only `r` and `r2 = r`; no row, total
or eligibility changes. The root terms render with `having` (D-26), the `exists` after them; each value still binds
once.
→ `engine/20` R-EXE-16, `api/14` R-WRT-10, R-WRT-11, D-26, D-177, D-180.

**D-182 — `ProviderSupport#inlineCounts` keeps its name (M30 gate, 2026-10-22).** The gate review asked whether
`inlineCounts(emf)` reads as a noun returning counts beside `inlinesValues(emf)`, and proposed `rendersInlineCount`.
It keeps its name: both answer in the same third-person verb form ("the provider inline-counts", "the provider
inlines values"), and the method is `@Incubating`, so a later rename stays a marked breaking change.
→ `vendor/40` R-VND-27, D-177.

**D-183 — Immutable builders carry a package-private `@CheckReturnValue` (2026-10-22).** The POS adopter reported an
ignored `select(...)` result that compiled and failed only at run time (`MQ1202`). `core` gains a package-private
`CheckReturnValue` annotation (class retention, type target) on the types whose methods return a new immutable
value: `ModelQuery` (and its `Builder`), `SourceQuery`, `FetchPlan`, `ChildQuery`, `SelectSet`, `ModelInsert`,
`ValuesInsert`, `ModelUpdate`, `ModelDelete` and `ConflictUpdate`. Error Prone's `CheckReturnValue` check matches
the annotation by simple name, so this adds no public type, no dependency and no RFC (R-REL-14). `Filters` and
`Having` are left out: they change the receiver, so a dropped result is not a bug. Records, `RenderOptions` and
engine-facing types are left out too. Rejected: a dependency on `error_prone_annotations` or JSR-305, which `core`'s
JDK-plus-`jakarta.persistence` rule (INV-7) excludes; a public annotation, which would be new API surface.
→ `CHANGELOG.md` [Unreleased].

**D-184 — Compiled queries are not adopted; flat reads skip the general row bookkeeping (RFC 0019, 2026-10-23, user
decision).** RFC 0019's acceptance spike (`rfc/0019-spike-results.md`) ran on Hibernate 6.6.58 and 7.4.11 against
H2, PostgreSQL 16 and MySQL 8.0.31 (informational).

**Part A, not adopted (rule 2, "Neither").** On PostgreSQL, today's executor adds about 0.03 ms (median) over
`JdbcClient` running the same SQL on the "today" read, and `buildQuery` takes about 3 µs, so no route saves the
1–3 ms the POS adopter reported. Neither the sealed build cache nor the HQL provider route (RA.5) has a saving whose
one-sided 99.9% lower bound is at least 0 on every read cell. RA.5's one large saving, on the grouped read, beats
JDBC itself because it renders `count(*)` where model-query renders `count(s1_0.id)`, so it is a rendering
difference, not overhead removed. On 7.4, `hibernate.criteria.plan_cache_enabled` got 0 hits in 100 calls both for
today's executor and for one stored tree; the second miss is not explained. `QueryParam`, `Expr.param`,
`ModelQuery#with`, `Builder#compiled()`, `ProviderSupport#statements` and `modelquery.statement-cache-size` do not
ship; INV-9 is unchanged; the reserved R-COL-38, R-QRY-18, R-FLT-30, R-EXE-17, R-VND-31, `MQ1210` and `MQ2215` are
released unused. The docs gain a "hot paths" page instead: the measured per-call overhead and build time, the 7.4
plan-cache result, when `JdbcClient` is the better tool for a large flat read, and `keyset()` for a large export
(the offset export re-reads about 44 times the rows it returns on the spike's 86k-row read).

**Part B, P-B.2 only.** Model-query's own mapping is 90% / 78% of the gap to JDBC on the 86k-row flat read, so the
gate passes. P-B.2, the flat-row `mapAll`, is 52% / 47% faster than today's `list` (194 → 92 ms, 203 → 108 ms) and
allocates 109 / 155 MB against 393 / 429 MB, so it ships. For a read with no fetch plan, `mapAll` maps each tuple straight to its model,
without keeping a `Loaded` and its `Row` per row, and decides eligibility once per call, not per row; keys and cursors
are still read from the `Row` before mapping (R-COL-11), and `Limit.of(Integer.MAX_VALUE)` must not presize the
list. Any other read takes today's path. P-B.1 (index-resolved `ValueRow`, 0.3–2.4% slower) and P-B.3 (`Object[]`
selection, 7.8% slower to 1.9% faster against a 15% threshold) are dropped, so R-COL-10 keeps `Tuple` read by alias.
No public API, no `MQnnnn` code and no SQL snapshot change; new AC-COL-53.

*Amendment (2026-10-23, milestone gate review).* Eligibility is "no fetch plan" alone. Only a fetch plan reads
`Loaded.row()` or `Loaded.filterOnlyToManyJoin()`, so without one the flat path equals the general path whatever the
customizer or the statement's to-many joins (a customizer's, or one R-EXE-16 keeps); the earlier customizer and
to-many conditions are dropped, and a query with either now takes the flat path. The per-row
`filterOnlyToManyJoin` check, constant per query, is computed once per query on every read path (`list`, `page`,
`byKeys` and the single-row reads). `ModelQuery#hasCustomizer`, added for the first rule, is removed: no public API
change. The spike's follow-ups close here: rendering `count(*)` for a count of a non-null primary key (root or
inner-joined only; a left-joined or nullable column keeps `count(col)`) is deferred to its own slice before the M32
freeze, with its own `D-n` and SQL snapshot changes; a keyset-export timing cell is not pursued, since no decision
depends on it and `performance.md` already leads large exports with `keyset()`.

M31 (0.11.0) builds it; the freeze moves from M31 to M32 and stays last. Rejected: shipping RA.5 for the grouped
read alone (its gain belongs to the `count(*)` rendering, which any route could adopt), and P-B.1 as a stepping stone
for P-B.2 (P-B.2 measured on today's row path).
→ `rfc/0019`, `rfc/0019-spike-results.md`, `api/10` R-COL-10, R-COL-11, `engine/20` R-EXE-16, D-177.

**D-185 — Report SQL: joins to sources, ordered and filtered aggregates, exact averages, null-safe equality, row
counts (RFC 0020, 2026-10-23, user decision).** RFC 0020 is accepted after two architect rounds and its acceptance
spike (`rfc/0020-spike-results.md`), run on Hibernate 6.6.58 and 7.4.11 against H2, PostgreSQL 16 and MySQL 8.0.31:
660 cells, no line-parity difference. M32 (0.11.0) builds it; the freeze moves from M32 to M33 and stays last. Every
new type, member and annotation member is `@Incubating`.

**Part A (R-SRC-21, R-SRC-22).** A model rooted at an entity joins a unique source on its full key, rendered as a
join to the source's CTE in every statement of R-SRC-12's list, even a `LEFT` join no filter reads. Hibernate inlines
a joined CTE as a derived table on H2, which evaluates it once per outer row; MySQL and H2 run the source in full in
every count. The docs say so, and narrow "keep `Correlated.*`" to unfiltered pages of a few rows over an indexed
child: the joined source won every filtered page, export and count in the spike. A derived table stays only behind
the `join` hook, which no Tier-1 vendor needs. Locks are `MQ1903`; a child model that joins a source is `MQ3039`.

**Part B (R-AGG-16).** `Agg.firstBy` renders through the renderer's own function pattern, `(?1)[1]` on PostgreSQL
and `?1[1]` on H2, called with no Java result type so the value's converter applies; `arrayGet` is not the rendering
(PostgreSQL syntax error, H2 aggregates twice). MySQL and `OTHER` answer `FIRST_BY` false, `MQ4015`; the ranked-source
route is documented.

**Part C (R-AGG-17).** FILTER and the CASE form give equal rows for every aggregate on every vendor; a filter's first
join resolves `LEFT`, since an implicit inner join drops the rows a NULL path has.

**Part D (R-AGG-18, R-COL-37).** The exact average is `sum(x) / count(x)` with the numerator typed `BigDecimal`;
`avg` typed `BigDecimal` reads a `Double` on every vendor and line. Integer inputs (`bigint`, `integer`, `smallint`)
are cast with `HibernateCriteriaBuilder#cast(x, BigDecimal.class)`, since `Expression#as` renders no SQL cast; a
`BigDecimal` input is not cast, since the cast's `numeric(38,2)` would round it. MySQL's average scale is the input's
scale + `div_precision_increment`. **The `round` scale bound is 30:** MySQL clamps a larger scale to 30 with no
error, where PostgreSQL and H2 honour 31 to 38. `Double` and `Float` inputs and a scale outside 0 to 30 are `MQ1411`.

**Part E (R-FLT-29).** A value operand resolves when the filter is added (`col = ? and col is not null`, or
`col is null`), which keeps the index on all three vendors. Two operands render the two-valued OR form, except where
the new database fact `VendorProfile#nativeNullSafeEquality()` (R-VND-29, `false` by default) is `true` and the
provider has `ProviderSupport#nullSafeEquality()` (R-VND-30): then Hibernate's `notDistinctFrom` / `distinctFrom`.
`true` on MySQL and H2, where `<=>` and `is not distinct from` are lookups and the OR form reads every NULL key per
outer row (`exists` 1.2 vs 33 to 72 ms on MySQL, 0.04 vs 58 to 89 ms on H2); `false` on PostgreSQL, whose plain
filter has a `BitmapOr` plan only for the OR form, and on `OTHER`. No public API change.

**Part F (R-AGG-19).** *Eligibility:* a criteria `Root` or a chain of INNER `Join`s from one (walked through
`Join#getParent()`, not `ctx.root`), with no treated node, counting the `From`'s own id, in a statement without a
customizer; a joined Part A source is classified by its `SourceJoin` kind (`INNER` the row count, `LEFT`
`count(x.mq_<first key field>)`). Otherwise the count keeps `count(t.id)`. One core helper builds every counting site,
the page total and the source-root `count(1)` sites included. `AggregateRenderer#rowCount(cb, Expression<?> current)`
defaults to `cb.count(current)`, today's SQL; the Hibernate renderer returns `count(*)` (`HibernateCriteriaBuilder#count()`,
from 6.4); sources keep `count(1)`. `count(1)` is not the portable default: it is 7 to 8% slower than `count(id)` on
PostgreSQL page totals, where `count(*)` saves up to 12% with identical plans and rows. A filtered count passes
`filtered` the unfiltered count's argument (`count(1) filter (where c)` when eligible, since Hibernate has no
argument-less `count(JpaPredicate)`), so a LEFT-joined unmatched group counts 0. A composite id already renders
`count(*)`. A statement with a customizer keeps `count(t.id)`, since the customizer could add a `RIGHT` or `FULL`
join; scanning for one and refusing is rejected. The processor emits `Agg.count(column).named(...)` for
`@Aggregate(fn = COUNT)`, changing that field's kind and equality, not its name. About 106 snapshot files plus about
30 source-root files change, listed by the Part F slice. This closes D-184's deferred `count(*)` follow-up.

Rejected: lowering a correlated column to a join automatically (D-150), LATERAL (D-145), `firstBy` emulated on MySQL,
refusing `filter` without native FILTER, a separate `AggregateFunction.AVG_EXACT`, `round` over `Double`, null-safe
equality as a catalogue operator (RFC 0017).
→ `rfc/0020`, `rfc/0020-spike-results.md`, `api/17` R-SRC-12, `api/13` R-AGG-01, R-AGG-03, `api/12` R-FLT-13, `vendor/40`
R-VND-21, R-VND-23, `engine/20` R-EXE-05, D-145, D-150, D-184.

**D-186 — `AggregateFeature` lives in `core`, with the gate on `RenderOptions` (M32.2, 2026-10-23).** RFC 0020 :447
places `AggregateFeature` in `jpa.spi`. `AggregateField` renders in `core` and `RenderOptions` carries the answers
(`AggregateGate`), so the enum must be visible to `core`, as `OperatorFeature` and `OperatorGate` are (R-VND-23): it is
`core.AggregateFeature`, `@Incubating`, with `FIRST_BY`. `VendorProfile#aggregates(AggregateFeature)` stays in `jpa.spi`.
`ProviderSupport#aggregates()` returns `Optional<AggregateRenderer>`; with no renderer the engine renders the CASE form
of a filtered aggregate (R-AGG-17), so no vendor or provider combination refuses it. `AggregateField.Kind` is public
`@Incubating` so a renderer sees which function it renders. → `api/13` R-AGG-17, `vendor/40` R-VND-29, R-VND-30, D-185.

**D-187 — A joined source may walk if it is unique; its checks ride every statement; an unbound join's column is
`MQ1003` (M32.6, 2026-10-23).** RFC 0020 A.1 lets a joined source be a source over a source and is silent on
recursion. The join decides by `SourceQuery#unique()` alone (R-SRC-09, R-SRC-13): a `tree(...)`, an ungrouped source
over one, and a grouped source over any walk join; a plain `recursive(...)` and an ungrouped source over one stay
`MQ1910`, since a node reached by two paths would repeat its outer row in content, count and offset pages with no
check to see it, and the message names `tree(...)`. The walk is registered by `registerRecursive` on the top statement
and joined by `SourceRenderer#join`, both unchanged. Its filter `level <= maxDepth and not mark` goes into the join's
`on` when the joined source is the walk (the same as joining the filtered walk, so a LEFT join keeps its unmatched
outer rows; the outer `WHERE` would drop them), and into the next CTE body when the walk is inner (R-SRC-18). Its
depth, cycle and, for a tree, duplicate-key checks are uncorrelated sub-selects over the whole walk, selected by every
statement of R-SRC-15, the treated row count and a `through` child load included, and read by the one check site in
R-SRC-14's order; the message names the join (`BuiltQuery#recursionJoin`). An outer row a LEFT join matched to no node
is a row and is checked; only an empty result is not. A statement reads one walk's checks, so a query whose joined
chains walk more than once (a combined source's branches counted) is `MQ1910`. A source bound to a join of another
source model (through a raw type) is `MQ1910`. A column over a `SourceJoin.root()` whose join the query does not bind
is `MQ1003`, raised at first resolution; the generated `query(...)` takes every joined source, so only hand-written
code reaches it. → `api/17` R-SRC-08, R-SRC-14, R-SRC-15, R-SRC-18, R-SRC-21, R-SRC-22; D-185, D-147.

**D-188 — `@Aggregate`'s `orderBy` keys are entity attribute paths; `scale` -1 is unset (M32.7, 2026-10-23).**
`orderBy` is a `String[]` of `"path [asc|desc] [nulls first|nulls last]"`, each path a basic attribute of the
aggregated root (a field of the source on a source-rooted model); an association or collection is `MQ3045`. `scale`
defaults to `-1` for "not set" because `0` is a real scale, and is written `0` to `30`. `filter` names a core
`@Incubating` `FilterDefinition<Model>`, built once as `@Aggregate(expression)` is (D-115). → `processor/30` R-PROC-45,
`processor/32` `MQ3045`, AC-PROC-47, `api/13` AC-AGG-26.

**D-189 — `@JoinSource` is repeatable; every misdeclaration is `MQ3044` (M32.7, 2026-10-23).** Two joins of one
source need two declarations, so `@JoinSource` is repeatable through `@JoinSources`. An unknown `@SourceColumn` join
or field, a join that misses or exceeds the key, and a nested `@Join` model that joins a source (its parent's statement
would carry a join the nested model cannot bind) are `MQ3044`; a child model that joins a source is `MQ3039`, as one
rooted at a source is. A `@SourceColumn` beside `@PrimaryKey` is `MQ3044` too: a model's key is the root's, and a
`LEFT`-joined value can be `NULL` or shared, which breaks keyset paging and row dedup. So is one beside an annotation
that makes the field no column (it would be silently ignored), and an `@On` key field with a converter (refused rather
than comparing database-side types, INV-3). A `@SourceColumn` field is left out of `generateInserts` and
`generateChanges`: it is no column of the root. → `processor/30` R-PROC-44, `processor/32` `MQ3039`, `MQ3044`,
AC-PROC-46.

**D-190 — A joined source's uniqueness is checked at build time, not by the processor (M32.7, 2026-10-23).** RFC 0020
had `MQ3044` refuse a non-unique source at compile time. The generated `query(...)` takes the caller's `SourceQuery<S>`,
so whether it is a set operation, or a plain `recursive(...)` against `tree(...)`, is known only when the query is
built, where `MQ1910` (D-187) already refuses it before any statement. The compile-time check is narrowed to the join's
pairs, types and names. → `processor/30` R-PROC-44, `api/17` AC-SRC-45.

**D-191 — A hand-written SourceJoin pair is MQ1910 when its key is converted or the types differ (M32 gate, 2026-10-23).** A
hand-written `SourceJoin` pair is `MQ1910` when its source key field has a converter or the two attribute types differ.
`on(...)` is typed by the model type, but the join compares database values, so a converted key would match nothing or the
wrong rows. Matches the processor's `MQ3044` (D-189). The check runs in `SourceJoin.check` because the signature can't
express the attribute type (P-2 fallback, INV-5). *Amended by D-373:* the two columns must also store their values
alike. → `api/17` R-SRC-21, AC-SRC-51.

**D-192 — A grouped query that joins a source counts its groups client-side (fix before 0.11.0, 2026-10-24).** Found
by RFC 0021's spike: Hibernate's `createCountQuery()` loses a joined source's CTE when it wraps the grouped query in its
derived table, failing on 6.6 on every vendor (`Could not find CTE for name 'cte0'`) and on 7.4 with H2 (`Can't emulate
lateral join`); only 7.4 on PostgreSQL and MySQL ran it. So the executor counts such a query's groups client-side on
every provider, as it does over a source that carries checks, and logs no warning, since no provider support could
count them. Options were a per-line refusal in `HibernateProviderSupport#countQuery`, which keeps `count(*)` on 7.4
PostgreSQL and MySQL but needs the vendor in an `@Incubating` SPI signature and a list of each line's defects, or
waiting for M33. The client-side count reads one row per group; a per-line database count stays a later optimisation.
→ `engine/20` R-EXE-03, `api/17` R-SRC-22, AC-SRC-52.

**D-193 — Entity joins off joined sources and request-bound join filters (RFC 0021, 2026-10-24, user decision).**
RFC 0021 is accepted after its acceptance spike (`rfc/0021-spike-results.md`), run on Hibernate 6.6.58 and 7.4.11
against H2, PostgreSQL 16 and MySQL 8.0.31, with no line-parity difference. M33 (0.11.0) builds it; the freeze moves
from M33 to M34 and stays last. Every new type, member and annotation member is `@Incubating`.

**Part A (R-SRC-23, R-SRC-24).** A model that joins a source joins an entity on that entity's full id, equal to fields
of one joined source: `@JoinEntity(name, entity, type, on = @JoinEntity.On(join, field, id))` with columns through
`@Column#join` and `@FilterColumn#join` (reshaped at the M33 gate, D-196: `@JoinEntity(name, entity, source, type,
on = @JoinEntity.On(field, id))` and `entityJoin`), or `EntityJoin` and `joinEntity` by hand; `LEFT` by default or `INNER`. The
join renders through a new provider hook, `core.EntityJoinRenderer` behind `ProviderSupport#entityJoins()` (R-VND-32),
empty by default (`MQ4014`, no portable default until `core` moves to Jakarta Persistence 3.2), taking
`annotations.JoinKind`. The Hibernate renderer calls `JpaFrom#join(Class, SqmJoinType)`, which links on both lines,
and looks up `on` reflectively: a direct `JpaEntityJoin#on` compiled against 6.6 throws `NoSuchMethodError` on 7.4.
`on` is called exactly once per join, since 6.6 ANDs successive calls and 7.4 replaces the first. **The anchor is the
statement's root on every line**, never the CTE join, so `INNER` drops the rows a LEFT source left unmatched and the
entity's non-null attributes are non-null; the contract does not depend on a provider's grouping of nested joins. The
join is created right after its anchor source join, and creation order is rendering order on every vendor and line,
so it is on exactly R-SRC-22's statements, even where nothing reads it: PostgreSQL removes the unreferenced LEFT join;
MySQL and H2 pay a primary-key lookup per row (0 to 1% of a page of 20, 4 to 5% of a count, 3 to 4% of an export on
MySQL; 12 to 15% on H2). A grouped query takes D-192's client-side group count. `Agg.count` over a joined entity and
every join below it counts `count(<first id attribute>)` on both lines and in both kinds, since `count(entity)` over a
composite id renders `count((a, b))` on PostgreSQL and H2 and counts unmatched rows; R-AGG-19's walk stops at a joined
entity. `MQ1911` is checked at build where no metamodel is needed (a converted anchor, pairs over two sources or an
unbound one, a duplicate name) and at first resolution otherwise (a partial or extra id pair, a non-id or association
id attribute, a boxed-type mismatch per D-191, a to-many path below the entity); a column over an unregistered entity
join is `MQ1003`. The processor's checks are `MQ3046`. Locks stay `MQ1903` and child models `MQ3039`.

**Part B (R-COL-39).** `joinFilter(join, f -> ...)` on the built query ANDs a request-bound filter into one LEFT join's
`ON`, the entity join or an ordinary to-one join, so a per-request condition blanks the joined columns and keeps the
row; nothing is held on a static constant (INV-9). A second `joinFilter` on one join replaces the first, as `where`
does. The filter reads that join's own columns, values and constants only; other reads are `MQ1912`, with build and
first-resolution checks split by D-194. An `exists` inside an `ON` renders alike
on all three vendors, so its refusal is a scope choice; a sub-query crossing the filtered join is refused because
Hibernate drops the `ON` of a join off a correlated root, confirmed on both lines and all vendors. Part B is built as
its own slice after Part A; Part A ships alone if Part B's review rejects it.

Rejected: aggregates inside the source, chaining `@JoinSource` off a joined source, a `QueryCustomizer` join, an entity
off an outer entity's plain column (a read-only association covers it), a join filter held on a `TableField`, entity
joins nested in `@JoinSource`, a separate `@EntityColumn`, a `joinEntity` method on `SourceRenderer`, and the CTE join
as anchor.
Part A's assigned ids are R-SRC-23, R-SRC-24, R-VND-32, MQ1911 and AC-SRC-53 through AC-SRC-58. The processor's
MQ3046 cases in AC-SRC-56 belong to M33.2; R-COL-39 and the join-filter ids remain Part B (M33.3).

→ `rfc/0021`, `rfc/0021-spike-results.md`, `api/17` R-SRC-23, R-SRC-24, AC-SRC-53–58, `api/10` R-COL-03,
`api/13` R-AGG-19, `vendor/40` R-VND-32, `reference/90` MQ1911, MQ4014, D-185, D-191, D-192.

**D-194 — Join-filter validation timing.** `MQ1912`'s id-form refusal is checked at first resolution, before any
statement, since build has no metamodel to tell an association attribute; every other `MQ1912` case stays at build,
a path below the filtered join refused whatever its cardinality. As D-193 Resolution 8 does for `MQ1911`.
A join key the content statement never creates is also checked at first resolution, before any statement.
A different join key resolving to the filtered join, and a join created below the filtered join while its `ON` is
built, are checked there too; a lifted outer column (`outer.column(...)`) crosses nothing. A semi-join's `EXISTS`
(R-EXE-16) carries the filters over its non-correlated root, and an all-skipped filter is not in force.


*Amended at the M33 gate:* a `joinFilter` on an entity join the query does not bind is `MQ1912` at `build()`, not at
first resolution. The first-resolution checks run in the executor's first-run check, so a count-only first call is refused, on count
paths too (a count adds no content statement), and again on every treated root-id count (`buildRootIdCount`), so an
`orderedBy` copy of the definition is checked too. D-195 adds the INNER refusal.

→ `api/10` R-COL-39, `reference/90` MQ1912, D-193, D-195.

**D-195 — A join below a filtered join must render LEFT (M33 gate, 2026-10-24, user decision).** A join filter only
blanks columns, never removes rows (R-COL-39). A join that resolves to `INNER` at render, declared `INNER` and not
turned `LEFT` by `or(...)`, `not` or an aggregate filter, with any ancestor (root or entity join) a `joinFilter` join,
would drop the row whenever the filter blanks its parent, so it is `MQ1912`. An `INNER` forced by `required` is not a
separate case: an `exists` path crossing a filtered join is already `MQ1912` at `build()` (the sub-query crossing check). The refusal is at statement build, on the first statement that resolves the join in any
phase, and not at `build()`: a declared `INNER` that `or(...)`, `not` or an aggregate filter renders `LEFT` is allowed,
and only the statement knows. Declare such a join `LEFT`. → `api/10` R-COL-39, AC-COL-58, `reference/90` MQ1912.

**D-196 — A cursor identity path never collides with a root attribute path (M33 gate, 2026-10-24, user decision).** A
parentless entity-join column's identity path is `entity(<join>).<attr...>`; to-one and treat segments below it
inherit the prefix (`entity(manager).type.parent.name`). A joined-source column's is `source(<name>).<field>`. A root
column stays unprefixed, since a root cannot be aliased. So a joined column named like a root attribute cannot share
its cursor identity, sort key or filter-only index key (which use the same form). Fingerprints of cursors over
entity-join and joined-source columns change; M32 and M33 are unreleased, so there is no shim. This replaces the
M33.2 note that a column's `identityPath` is prefixed by its join name (R-PROC-46, D-193). The same gate reshaped the
annotations (all `@Incubating`): `@JoinEntity(name, entity, source = "<joined source>", type, on = @JoinEntity.On(field,
id))` with `source` required at top level and `id()` defaulting to `""`; `@Column(entityJoin = ...)` and
`@FilterColumn(entityJoin = ...)` replace `join`; `@FilterColumn#joinType` applies to associations on the path, not
to the named entity join, whose kind is `@JoinEntity#type`; `@SourceColumn(join)` is unchanged. `EntityJoin.on` is
`on(ColumnField<M, ?, ?> anchor, String idAttribute)`: the unused `K` is dropped and the id attribute stays a
`String`. `MQ3046` no longer has "pairs naming different source joins"; "anchor must name a `@JoinSource`" is now
"source '<x>' must name a `@JoinSource`", once per join; "`treat` combined with `join`" is "combined with
`entityJoin`". An unmapped entity class is `MQ1911` when the render options' metamodel rejects the class; without one, the
renderer or provider decides (Hibernate may throw its own `IllegalArgumentException`, and a joined `From` whose model is
no `EntityType` is `MQ4014`). The renderer contract is R-VND-32's, now with `MQ4014` for a bad `EntityJoinRenderer`. → `api/10`
R-COL-39, `api/17` R-SRC-23, R-SRC-24, `engine/21` R-PAG-19, AC-PAG-33, `processor/30`, `vendor/40` R-VND-32, AC-VND-22.

**D-197 — Column-anchored entity joins (RFC 0022 Part B, 2026-10-24, user decision).** RFC 0022 is accepted after its
acceptance spike (`rfc/0022-spike-results.md`), run on Hibernate 6.6.58 and 7.4.11 against H2, PostgreSQL 16 and MySQL
8.0.31. M34 (0.11.0) builds Parts B, C and D; the freeze moves from M34 to M35 and stays last.
Every new type, member and annotation member is `@Incubating`. Part B (R-SRC-25) joins an entity on its full id, equal
to columns of the root or of its to-one paths, with no joined source: `@JoinEntity.On(column = ...)`, or
`EntityJoin.on` by hand. The anchor's own to-one joins render before the entity join, an `INNER` join over a
`LEFT`-unmatched anchor path drops those rows, and the join is on every statement (spike B.1). Every B.1 statement kind
returns the native SQL's rows on all three vendors and both lines. The `MQ4015` CTE gate narrows to entity joins
anchored on a joined source, since a column anchor needs no database fact, so `OTHER` renders it. The orphan
read-only association raises Hibernate's `ObjectNotFoundException`, not `EntityNotFoundException`, so Motivation 2
names Hibernate's exception. PostgreSQL removes an unreferenced `LEFT` entity join from the count on both lines; MySQL
and H2 keep a primary-key lookup per outer row (spike B.2). A grouped model with a column-anchored join counts its
groups through `ProviderSupport#countQuery`'s copy, which keeps the join for `LEFT` and `INNER`, simple, `@IdClass`
and `@EmbeddedId` ids, on both lines and all three vendors (spike B.3); a grouped model that joins a source still counts
client-side (D-192). The static `when` term is included: without it 100 of 202 colliding-id attachment rows read the
wrong table's row with no error (INV-5), with it none, and it binds once per statement as a `?` (spike B.4). Locks are
`MQ2211`, children use the source-join child-model codes, and joined columns are read-only in writes; no new code. An
`INNER` entity join whose anchor reads through a `joinFilter` join is `MQ1912` (D-195 extended). `@JoinEntity#source`
and `On#field` gain `""` defaults.
→ `rfc/0022`, `rfc/0022-spike-results.md`, `api/17` R-SRC-23 to R-SRC-25, `processor/32` R-PROC-46, D-193, D-195,
D-196.
*Amended by D-356:* With D-358, keyed and `through` children accept entity joins.

**D-198 — `QueryParam`: request-bound values in expressions (RFC 0022 Part C, resolves Q-24, 2026-10-24, user
decision).** A `QueryParam<C>` is an immutable, named and typed placeholder that may be `static final`, read through
`Expr.param(...)` in any expression (a `@Computed`, a CASE, a correlated count's filter), and bound per built query by
`Builder#bind(param, value)` on `ModelQuery` and `SourceQuery` only, as `where` and `joinFilter` take values (INV-9).
`ModelQuery#with(param, value)` is additive later. An unbound read param is `MQ1512` at `build()`, two params with one
name are `MQ1512`, a bound param nothing reads is allowed, a `Correlated` reads the outer query's binding, and a
bulk write's `where` (or its conflict update's `where`) that reads a param is `MQ1512` (a `setExpression` is `MQ1613`, a
conflict arbiter `MQ1804`). Spike C: where no operand gives the type (a bare select item, an
arithmetic or concat operand, a CASE result, a group key), the param renders as `cast(? as <type>)` on both lines; as
a comparison operand, in `coalesce` beside a column or in a correlation it renders bare, and PostgreSQL reports no
undetermined type; as a group and order key it is one node. A param stays a bound `?` under `value_handling_mode=inline`
(R-FLT-08), with the same SQL and binds as the default mode. Every statement binds the params it renders and no
others, with the same SQL text across values. One spike observation is open for M34.3: on 7.4 the captured binds in a
source-body cell (7 and 9) disagree with the set values (8 and 10), so M34.3 asserts the value bound in a source body
per statement on both lines with a test, not with the spike's data. Q-24 is resolved. M34.3 settled the observation: on
both lines the source body's statement binds its own set value (8, not 7) (AC-COL-62).
→ `rfc/0022`, `rfc/0022-spike-results.md`, `api/10` R-COL-17, R-COL-18, R-COL-40, `rfc/0015`, D-150, D-177.

**D-199 — A joined-entity row count (RFC 0022 Part D, 2026-10-24, user
decision).** R-AGG-19's walk treats a registered
entity join as one hop by the statement's join record, never by `Join#getParent()`: an `INNER` joined entity is a hop
to the root it is attached to, so `Agg.count` over it, and over an `INNER` to-one join below it, renders the provider's
row count (`count(*)`) on both lines; `LEFT`, filtered or not, stops the walk and keeps `count(<first id attribute>)`,
which counts 0 for an unmatched or blanked row. Spike D.1: `count(*)` equals `count(id)` for every `INNER` entity join,
column- or source-anchored, three id forms, with a to-one `INNER` below, grouped and ungrouped, on both lines and
Tier 1; `LEFT` differs. A customizer, a treated node, `countDistinct` and a filtered count's `1`-under-condition form
(R-AGG-17) are unchanged. Hibernate 7.4 renders that filtered form as `sum(case … then 1 else 0 end)`, which is NULL
over no rows where 6.6's `count` is 0 (a finding about R-AGG-17 on 7.4 today): the slice must keep 0, and adds a
filtered count over an empty input on both lines. `@Aggregate` gains `entityJoin`, defaulted to `""` (R-PROC-47).
Snapshots of `INNER` entity-join counts change from `count(p.id)` to `count(*)`; the slice lists them.
→ `rfc/0022`, `rfc/0022-spike-results.md`, `api/13` R-AGG-17, R-AGG-19, `processor/30` R-PROC-47, D-193.

**D-200 — A portable entity-join renderer on Jakarta Persistence 3.2 is deferred (RFC 0022 Part A, 2026-10-24, user
decision).** Resolution 1 takes option (c); Resolution 4 is moot. Spike A.4: EclipseLink 5.0.2's Criteria
`From#join(Class)` plus `on` returns a join bound to its parent's managed type and fails
(`IllegalArgumentException: The attribute [code] is not present in the managed type Invoice`), untyped and typed
before or after `on`, on all three vendors; its JPQL entity join works. It refuses the self-join probe
(`IllegalStateException`). Hibernate 7.4 already has `HibernateEntityJoinRenderer`, which wins over a portable one, so
no provider would run `model-query-jpa32`. The portable renderer matched Hibernate's SQL, binds and rows in all 192
parity cells per vendor on 7.4 with Hibernate's renderer withheld. The prototype
(`rfc/0022-spike-data/PlainEntityJoinRenderer.java.template`) stays the starting point. Part A is additive later
through the existing `@EngineFacing EntityJoinRenderer` (D-193), together with an EclipseLink-support milestone:
an EclipseLink factory built from a `PersistenceUnitInfo` gives vendor `OTHER` unless `ModelQueryConfig.vendor(...)`
is set (R-VND-06), and paging and export are untested there. M34 has no `model-query-jpa32`, no `MQ4017`, and no
AC-VND-23 or AC-VND-24; `vendor/40` R-VND-32 is unchanged.
→ `rfc/0022`, `rfc/0022-spike-results.md`, D-193, D-196, `vendor/40` R-VND-32.

**D-201 — Run-once checks key on a definition that bindings don't change (M34.3, 2026-10-24, user decision).** A
query bound per request (D-198) is a new `ModelQuery` each time, so checks and warnings keyed on the object re-ran and
re-logged on every request. The builder carries a definition key: `bind` keeps it, every other builder change makes a
new one, and the built query carries it (`ModelQuery#definitionKey()`, `@EngineFacing`). The executor keys on it the
phase check and its warning (D-21), the fetch plan's checks and child builds (D-138), the treat scan, the
ignored-`orderBy` and `MQ2214` warnings and the `INLINE_COUNT` fallback log. A `withLock` or `withFetch` copy derives
its key from its query's and the lock (by value) or the plan (by identity), so the copies of every binding share one,
and the checks of `build()` run on the first such copy only. An `orderedBy` copy's builder changes its order, so it
has a new key, and its phase check keys on its definition's, as before. A `joinFilter` stays a new key: its operator
records new terms each call, which can change the statement. A per-request source, or a builder chain rebuilt per
request, is a new key too. The key is an opaque, value-free object; bound values never enter a cache (INV-9).
Rejected: keeping the first-built query as the definition (it holds the first request's values); a per-request
recheck (log noise, D-21).
→ `api/10` R-COL-40, AC-COL-63, `api/11` R-QRY-09, `engine/20` R-EXE-13, R-EXE-15, `engine/21` R-PAG-27, D-21, D-198.

**D-202 — Refuse joined-entity expression aggregates (M34.4, 2026-10-25, user decision).** A nonempty
`@Aggregate.entityJoin` scopes `attribute` and `FIRST_BY`'s `orderBy` paths only. An `ExpressionDefinition` brings
its own scope, so combining a nonempty `entityJoin` with an expression is refused with `MQ3046` on the aggregate
for every function, including expressions supplied by `@BindExpression`. This prevents the value expression from
reading one scope while its order keys read another. The default empty `entityJoin` keeps expression aggregates
unchanged. The refusal can be relaxed later if a rule defines the combined scope.
→ `processor/30` R-PROC-47, `processor/32` MQ3046, AC-PROC-50.

**D-203 — Hibernate 7.4.14 is the pinned 7.x line; two treat renderings follow its `or` handling (0.11.1,
2026-10-25).** Hibernate 7.4.14 (HHH-20818) collects entity-name uses per branch of an `or`. Over a LEFT-joined
`JOINED` node it then prunes the subtype joins a `TYPE` read needs, so `notOfType`'s `TYPE NOT IN (...) OR TYPE IS
NULL` read every row as the base type and kept the excluded subtypes' rows: a wrong result, on every Tier-1 vendor. A
positive `IN` or an `IS NULL` of the join's id under the same `or` prunes as well. (1) Over a LEFT join `notOfType`
renders `CASE WHEN TYPE IN (...) THEN 1 ELSE 0 END = 0` instead: no `or`, the same rows on 6.6, 7.4.11 and 7.4.14,
its site envelope unchanged. (2) Under an `or`, 7.4.14 renders a treat of an `exists` root as a discriminator
restriction in an `INNER` join's condition, over all of the entity's rows, instead of a derived table, a union of the
subtype's tables or an `INNER` join to them. The preflight refused that as an unconsumed declaration (`MQ4016`); it now
accepts a top-level discriminator restriction to exactly the declared subtype's concrete entities in the root's `where`
or an `INNER` join's condition from it, the check it already makes for a `TABLE_PER_CLASS` join's branches (D-161).
(3) The 7.x pin moves from 7.4.11 to 7.4.14, with its `hibernate7/` SQL snapshots (`cast(? as varchar(255))`, a
reordered `TABLE_PER_CLASS` union): snapshots are kept per major line, so one set can't match both. Earlier
decisions measured on 7.4.11 stand.
→ `api/12` R-FLT-28, `vendor/40` R-VND-26, AC-FLT-31, AC-VND-19.

**D-204 — Key groups bind `QueryParam`s into the static definition (RFC 0023, 2026-11-10, user decision).** RFC
0023 is accepted after its acceptance spike (`rfc/0023-spike-results.md`), run on Hibernate 6.6.58 and 7.4.14 against
H2, PostgreSQL 16 and MySQL 8.0. M35 (0.12.0) builds it; the freeze moves from M35 to M36 and stays last. Every new
type and member is `@Incubating`. A `KeyGroups` maps a key to a group value (`by`) and binds `QueryParam`s from it (`bind`); the engine forms a child
load's or a `byKeys` call's rounds per group, splits each group by the bind limits, and binds the group's values into
the same filter in each round. The filter is part of the definition, so every static check (`MQ1708`, `MQ1512`) runs
at the plan build or `build()`, before the parent statement (D-138), and there is one statement text per definition
and `IN` length. The engine runs every group function and value before the child's first round; their refusals
(`MQ2607`, `MQ1502`, the function's exception) are on D-138's after-the-first-statement list. Rejected: a filter
built per group at run time (`(G, Filters<C>) -> Filters<C>`), which fails after the parent statement and lets the
text vary; a per-round hook without grouping, which can only widen to the round's min and max.
→ `rfc/0023`, `rfc/0023-spike-results.md`, `api/15` R-FCH-18, `engine/20` R-EXE-18, `api/10` R-COL-40, D-138, D-198.

**D-205 — Partitioning by a key part is API for child loads and keyed reads (RFC 0023, 2026-11-10, user
decision).** D-114's recipe is promoted for child loads and `byKeys` / `one(q, key)` only. D-114 rejected
`partitionBy` because it invites parallel calls; that doesn't apply, since rounds run one after another on the calling
thread. Grouping changes how keys are split, never which keys are requested; each distinct key, after R-EXE-13's
dedupe on the converted value, is in exactly one round, grouped by its first caller key. R-FCH-16 (enricher lookups) is
unchanged. The library never routes, never runs rounds in parallel and never derives groups itself. Rejected:
Hibernate's `@PartitionKey` (updates and deletes of loaded entities, not `IN` lookups; INV-7).
→ `rfc/0023`, `api/15` R-FCH-05, R-FCH-18, `engine/20` R-EXE-13, R-EXE-18, D-114.

**D-206 — Every key-group declaration states how rows outside their key's group are treated (RFC 0023, 2026-11-10,
user decision).** A row whose range column disagrees with the value its key encodes (clock skew, backfills, imported
rows, a time-zone edge at a month boundary) is excluded by the bound filter, and its key looks absent. Every
`KeyGroups` ends in `verifyMissing(all)` (keys with no row are re-read with the catch-all group's values, rows found
are returned, `MQ2608` logged once per definition) or `assumeInRange()` (the risk is stated in code: such a row may
not be read, and under `groupWhen` whether it is depends on the branch a call takes); the builder types make the choice
compulsory. `verifyMissing` is `MQ1708` on a to-many child, where a short list can't be detected; there a group param
may be read only as a lower bound or with `EQ` (`MQ1708` otherwise), so a list is never cut by an upper bound. (`EQ` is
allowed for a column whose value the child takes from its parent's key, an inherited partition value, which holds by
construction; for any other column it cuts the list as an upper bound would, the risk `assumeInRange()` states; D-211.) Spike:
`verifyMissing` adds no statement when every key finds a row. Rejected: the range as an ordinary caller filter with
no ending (an assumed link would silently change the result, INV-5); `verifyMissing` with no opt-out (impossible on a
to-many child, and paid for every deleted key where the link holds).
→ `rfc/0023`, `rfc/0023-spike-results.md`, `api/15` R-FCH-18, `engine/20` R-EXE-18, `reference/90` MQ1708, MQ2608,
INV-5.

**D-207 — A grouped `ModelQuery` is read only by `byKeys` and `one(q, key)` (RFC 0023, 2026-11-10, user decision).**
Locked or not; `list`, `page`, `count`, `one(q)`, `first(q)`, keyset, export, stream and the `returning` query of a
returning write or `persist` are `MQ2215` before any statement, since they have no key to group on (the RFC's list
named `exists`, which the executor doesn't have, and left out the `returning` queries; M35.2). A builder without
`keyGroups` serves them with explicit `bind`. `withLock`, `withFetch` and `orderedBy` copies keep the groups; Spring's
`findAllByKeys` and `findByKey` pass a grouped definition through unchanged (R-SPR-16 included). Rejected: a typed
`KeyedQuery` accepted only by keyed overloads, which would make the mistake a compile error but doubles the executor
and repository surface.
→ `rfc/0023`, `engine/20` R-EXE-14, R-EXE-18, `integration/50`, `reference/90` MQ2215.

**D-208 — When to group is the caller's rule (RFC 0023, 2026-11-10, user decision).** The spike measured grouping at
0.26–0.33× the time on 10 000 keys in one to three groups, and 19–25× slower through Hibernate (3–10× on JDBC) on a
50-row page spread over 36 months. `KeyGroups.Builder#groupWhen(GroupingRule, G all)` lets the caller decide per call
from the distinct key and group counts (`GroupingRule.group(int keys, int groups)`, with `minKeysPerGroup(n)` and
`maxGroups(n)`, `IllegalArgumentException` for `n < 1`); `false` runs the grouped statement text over R-FCH-05's or
R-EXE-13's ungrouped chunks with `all`'s values bound and no re-read. The rule is asked only when the grouped rounds
would outnumber the ungrouped chunks (never for one group, one key or no keys), after every group's value has run, so
no refusal depends on the branch; its exception propagates unwrapped (D-204's list). A definition has one `all`:
`verifyMissing(all)` must equal `groupWhen`'s (`MQ1708`), its values are evaluated at the `KeyGroups` terminal call
(`MQ1502` there), and a second `groupWhen` replaces the first. Under `groupWhen` a group param may be read only as a
`GT`/`GTE`/`LT`/`LTE` compare against a column (`MQ1708` otherwise), since one `all` can't stand for an `EQ` value.
The rule is part of the definition key by identity (D-201). No default threshold (the break-even moves about tenfold
between Hibernate and JDBC and between vendors) and no per-call override (`ModelQuery#ungrouped()` can be added later
without breaking anyone). Rejected: merging small groups into one covering range (non-adjacent months scan everything
between them); a built-in threshold; a `GroupingRule.and` combinator.
→ `rfc/0023`, `rfc/0023-spike-results.md`, `api/15` R-FCH-05, R-FCH-18, `engine/20` R-EXE-13, R-EXE-18, D-201.

**D-209 — A `List` child loaded `through` an association path is to-many for key groups (M35.1, 2026-11-10, user
decision; amends D-206 and `rfc/0023` §2).** RFC 0023 took every `through` child to have at most one row per key, but a
`through` path crossing a collection (`Order.lines`) loads a `List` child with many rows per parent key, where a short
list can't be detected either. So a child is to-many when it is matched on its `foreignKey` or is a `List` field loaded
`through`: `verifyMissing` on it is `MQ1708`, and a group param may be read only as a lower bound or, without
`groupWhen`, with `EQ` (`MQ1708` otherwise). Only a to-one (`Optional`) `through` child takes either ending and any
read without `groupWhen`. Rejected: keeping every `through` child to-one (an upper bound would silently cut a `List`
child's rows, INV-5). Amended by D-247 (M39.1, 2026-11-20): a value child, a `through` ending at an
`@ElementCollection`, has no key unique per row either, so `verifyMissing` is refused for every value child; a basic
value child's `ValueChildQuery` has no `keyGroups`, so neither ending can be written for it.
→ `api/15` R-FCH-18, R-FCH-19, AC-FCH-21, AC-FCH-24, `reference/90` MQ1708.

**D-210 — A locked grouped `byKeys` locks its rounds in sorted key order (M35.2, 2026-11-10, user decision; amends
D-206's lock note in `engine/20`).** Run one round per group in the order of each group's smallest key, groups that
interleave in sorted key order lock out of order (odd and even keys: `[1, 2, 3, 4]` locks `{1, 3}` then `{2, 4}`, and
`[2, 3]` locks `{2}` then `{3}`, a deadlock). So under a lock, with `Comparable` keys, `byKeys` walks the distinct keys
in sorted order and forms rounds of keys contiguous in that order that share one group, a new round at each change of
group, each still split within R-EXE-13's limits; every round's keys lie above the previous round's, so R-EXE-14's
order holds across rounds, and each round still binds one group's values, so partition pruning stays. The
`verifyMissing` re-read stays after every round and is the one exception: it locks rows found outside their group
after higher keys are held, so overlapping locked calls can deadlock there and the database aborts one with
`PessimisticLockException`; a re-read finding no row locks nothing. Keys that are not `Comparable` run per group in
caller order, with no lock order, as ungrouped chunks keep caller order. Unlocked calls keep one round per group.
`groupWhen`'s rule and its round comparison keep the per-group counts, so a rule decides the same for a call locked
or not. Rejected: keeping per-group rounds and documenting the deadlock risk (R-EXE-14's order would hold only without
groups); running a locked call ungrouped with the catch-all (no pruning under a lock, and `assumeInRange()` has no
catch-all).
→ `engine/20` R-EXE-14, R-EXE-18, AC-EXE-26, D-206, D-127.

**D-211 — A catch-all restricts how a group param is read, whichever ending supplies it (M35 gate, 2026-11-10; amends
D-206 and D-208).** The re-read of `verifyMissing(all)` binds one `all`, as `groupWhen`'s ungrouped run does, and one
value can't widen an `EQ`, an `NE`, a read under `NOT` or `EXISTS`, a read in a sub-select or inside an expression, or
one param bounding in both directions. Such a re-read would silently miss the row it exists to recover (INV-5). So
whenever the key groups have a catch-all (`groupWhen`, or `verifyMissing`), a group param may be read only bare on one
side of a `GT`, `GTE`, `LT` or `LTE` compare against a column in the `where`, under `AND` and `OR` alone, and in one
direction per param. Anything else is `MQ1708` at `build()` or at the plan build. With `assumeInRange()` and no
`groupWhen`, a to-one or keyed read keeps any read, at the risk that ending states. A to-many child's `EQ` applies
only there and holds for a column the child takes from its parent's key. Rejected: checking at run time (an excluded
row is invisible); documenting the contract only (statically unsatisfiable for `EQ`).
→ `api/15` R-FCH-18, `engine/20` R-EXE-18, AC-EXE-27, AC-FCH-21, `reference/90` MQ1708.

**D-212 — `KeyGroups.byComposite` for a composite key, and a hint when a child model's own key groups are dropped (M35
gate, 2026-11-10, user decision).** A composite primary key is a `PrimaryKey<M, List<Object>>`, but `by(List.class, ...)`
gives a `KeyGroups<List, G>`, so the only way through was a raw cast that turns off the key-type check. `KeyGroups`
gains `byComposite(Function<? super List<Object>, ? extends G>)`, a `KeyGroups.Builder<List<Object>, G>` with `List`
implied. Rejected: widening `by` to `Class<? super K>` (inference subtleties, a stored `Class<?>`). A child model's own
`ModelQuery.Builder#keyGroups` still doesn't apply to its child loads (R-FCH-18), the code staying `MQ1512` (no new
refusal, no reroute): when the unbound param is one such groups bind, the message adds that the child model's
`keyGroups` apply only to `byKeys` and `one(q, key)` and that `ChildQuery#keyGroups` is the one a child load takes.
→ `api/15` R-FCH-18, `engine/20` R-EXE-18, AC-EXE-27, AC-FCH-21.

**D-213 — `@Join(entityJoin)`, and a joined-entity root has a presence key and a field path (RFC 0024 Part A, 2026-11-11, user decision).** RFC 0024 is accepted after its acceptance spike (`rfc/0024-spike-results.md`), run on Hibernate 6.6 and 7.4 against H2, PostgreSQL and MySQL. M36 (0.13.0) builds it; the freeze moves from M36 to M37 and stays last. `@Join(entityJoin = "name")` follows the RFC's Part A rules 1 to 7; rule 4 is a refusal: an `INNER` join below a `LEFT` one is `MQ3047`. `TableField#presentBy` accepts a joined-entity root and keeps its join name; the two are fixed together. `propertyPath()` of a nested column reached through a `@Join` returns the `@Join` field path (`buyer.name`, `customer.regionName`); internal join names and Part B's prefixes are never visible in `FilterSpec` paths or sort names (closes RFC 0024's unresolved question 2). → `rfc/0024` Part A, R-PROC-48, `MQ3047`, `api/10` R-COL-15, `api/11` R-QRY-14.

**D-214 — Nested models may declare their own joins; `Row.scoped` fails loudly on an unmapped name (RFC 0024 Part B, 2026-11-11, user decision).** A nested model may declare its own `@JoinEntity` / `@JoinSource` under `@Join` over an association; the outer generated code registers them under the `@Join` field prefix with a checked name map. `Row.scoped` stops at joined roots and resolves through the map; an unmapped or mis-kinded name fails loudly and never falls back to the root's column (INV-5; the spike showed today's code reads `'Ann'` for `regionName`). When a column set selects only nested joined columns of a `@Join` field, that field's presence key is added (the spike: 10 of 12 present customers read empty otherwise). The outer `query(...)` takes the nested `SourceQuery`s depth-first. Documented, not changed: a re-rooted anchor renders as the FK column, so a dangling FK still matches its source or entity row for filters, sorts and groups on the prefixed column, while the nested read is empty. `MQ3044` narrows to processor-side name clashes; `@Child` keeps `MQ3039`, now walking nested joins. Amends D-189 and R-PROC-44. → `rfc/0024` Part B, R-GEN-43.
*Amended by D-356:* With D-358, keyed and `through` children accept nested entity joins.
Nested source joins remain refused for all generated children.

**D-215 — An entity join may be column-anchored on an earlier entity join (RFC 0024 Part C, 2026-11-11, user decision).** Part C ships: R-SRC-25 is relaxed (the spike: 2- and 3-join chains, all 9 `LEFT` / `INNER` mixes, a `joinFilter` on the first, on H2, PostgreSQL and MySQL, both lines). The anchored join must be created after the one it reads; the reverse order is `MQ1911` at definition time (processor and `EntityJoin`), replacing today's misleading run-time `MQ1003`. An `INNER` join anchored on a `LEFT` one is refused (`MQ1911`). Source-anchored chains stay refused. A joined source anchored on a column-anchored join: D-218. `MQ1912`'s message names the join instead of printing a `JoinKey` record. Amends D-197. → `rfc/0024` Part C, `api/17` R-SRC-23, R-SRC-25.

**D-216 — `JoinScope` carries a `@Join` field's name map; `within` links a prefixed join to its field (RFC 0024 Part B core, 2026-11-11, user decision).** The sub-decisions D-214 left to M36.3. A `@Join` field whose nested model declares its own joins is read through an `@Incubating` value `JoinScope`: `JoinScope.of(<PREFIX>_TABLE).entity(<Nested>.<JOIN>, <PREFIX>_<JOIN>).source(...)`, a `static final` constant built once per field (INV-9), and the abstract `@Incubating Row.scoped(JoinScope)`. The map is not carried on the scope `TableField`, which would need a second node equal to the first that reads rows differently. `Row.scoped(TableField)` stays, with an empty map. Each pair is checked when the scope is built, all `MQ1107`: another entity or source class or `JoinKind`, a nested or outer join mapped twice, an outer join not registered `within` the field (or within the outer path of the nested join's own `@Join`) with that table's `presentBy` key (`Objects.equals`; an equal-keyed copy without it would select no key, a scope with no `presentBy` on either side stays legal), and pairs, id attributes, source key fields and `when` term that are not the nested join's re-rooted under the field. That last check also catches two joins of one entity in one field with the prefixes swapped, which kind, target and at-or-below checks miss. A nested join anchored on another nested join maps after it. A scoped row resolves a nested column's path one scope at a time, innermost first: a path on the nested root is re-rooted under the scope's table, a path on a joined root under the outer join mapped for it, so scopes compose for two levels and a `@Join(entityJoin)` inside a nested model is resolved the same way. A column on a joined root the scope does not map is `MQ1107` from `get`, `raw` and `isSelected`, also through a plain `scoped(TableField)`; `JoinKey.reroot` refuses a path on a joined root, as `TableField.under` already did. `@Incubating EntityJoin#within(TableField)` and `SourceJoin#within(TableField)` register a prefixed join under its `@Join` field: checked when declared (every anchor and the `when` column read at or below the field, one link per join, and a `when` term added after `within` the same; else `MQ1107`). Their target is the field's own constant, and a join's columns are built from the `root()` returned after `within`: a column built before it misses the link, which no check can see. The link is kept by `root()`, `named` and `presentBy`, is not part of the join key, and the presence walk (R-COL-15) continues from a joined root to its field, so a column set of only nested joined columns selects that field's key and the keys above it, and a grouped query needs them in `groupBy` (`MQ1409`, D-38). A hand-written join without `within` adds no key. Deriving the link from the anchors alone was rejected: an outer model's own entity join anchored on `customer.regionId` would select `customer`'s key unasked, a new `MQ1409` on a grouped query. → `api/10` §5, R-COL-15, R-COL-41, AC-COL-67 to AC-COL-70, `MQ1107`.

**D-217 — What the generator emits and refuses for nested models with their own joins (RFC 0024 Part B generated, M36.4, 2026-11-11, user decision).** The sub-decisions D-214 left to the generator. (1) A nested join under a `@Join(entityJoin)` model stays `MQ3044` until chained anchors (Part C, M36.5): its anchor would read an entity-join root, which `EntityJoin` refuses (`MQ1911`) when the class loads, so the processor refuses first. *Lifted for `@JoinEntity` by M36.5 (D-215):* a nested entity join there is a chain on the named join, generated after it; it stays `MQ3044` when that join is anchored on a joined source. *Lifted for `@JoinSource` by M36.6 (D-218):* a nested source join there is generated on the named join's root when that join is column-anchored, and stays `MQ3044` when it is anchored on a joined source. Nested joins are generated under a `@Join` over an association, at any depth. (2) Also `MQ3044`: a nested entity join anchored on a `@FilterColumn` (the outer has no column to re-root onto), and a nested `@Column(entityJoin)` reached through an association or a `treat` (the outer would re-root the join's root and drop the path). A field named like a nested join constant is the existing `MQ3015` (a field taking a joined constant's name is the one reported); a nested join whose constant or name is already a declared join's is `MQ3044`. (2b) A nested `@JoinSource` or `@JoinEntity` of kind `INNER` under a `LEFT` `@Join`, or under any `LEFT` `@Join` above it, is `MQ3044` (it would drop the outer row when the nested join misses, instead of reading the field as empty); it is allowed under an `INNER` `@Join`. (3) Names: a nested join is registered as `<field path in camel case><Join>` (`customerAddressTotals`), which is also its `query(...)` parameter, with constant `<PREFIX>_<JOIN>`; a `@Join` field whose nested model has joins also generates `<PREFIX>_SCOPE`, and a subtype adapter composes a scope with a name map onto the view it wraps. → `processor/31` R-GEN-43, `processor/30` R-PROC-44 and R-PROC-48, `processor/32` `MQ3044`, AC-GEN-37 to AC-GEN-46, AC-PROC-53 to AC-PROC-59.

**D-218 — A joined source may be anchored on a column-anchored entity join (RFC 0024, M36.6, 2026-11-11, user decision).** A `SourceJoin`'s outer columns may read the root, a to-one path from it, or a column-anchored entity join bound by the query and its to-one paths. On every R-SRC-24 statement, such a source is created after every column-anchored entity join (a third phase after R-SRC-24's sources and R-SRC-25's column-anchored joins), in registration order, so binding order doesn't matter. Its own source-anchored entity joins follow it, and its CTE join attaches to the statement root, so a `through` child statement renders it after the entity join it reads. Existing queries render unchanged (no SQL snapshot changed; the spike: cells 1-8 on H2, PostgreSQL and MySQL, both lines). `MQ1910` at build (never the run-time `MQ1003`): an anchor reading an entity join the query does not bind, one anchored on a joined source, another joined source's columns (source-on-source, never used before, now refused), or, for an `INNER` source, a `LEFT` entity join. `MQ1912` at statement build: an `INNER` joined source whose anchor reads through a `joinFilter` join, root-anchored ones included (D-195 extended; previously unchecked). The generated nested `@JoinSource` under `@Join(entityJoin)` is lifted from `MQ3044` when the named join is column-anchored: re-rooted onto the join's root with `within(<PREFIX>_TABLE)`, mapped in `<PREFIX>_SCOPE` with `.source(...)`, and taken by `query(...)` in D-214's depth-first order. It stays `MQ3044` when that join is source-anchored, and D-217 (2b) (`INNER` under a `LEFT` join) and `@Child` `MQ3039` are unchanged. Top-level `@JoinSource` anchors stay root paths. Amends D-217 (1), R-PROC-48 rule 5. Rejected: one dependency order over all joins (changes existing SQL, unmeasured implicit-join placement); keeping the refusal (the shape is row-safe by the full-key and full-id rules). → `api/17` R-SRC-21, R-SRC-24, R-SRC-25, AC-SRC-66 to AC-SRC-69, `processor/30` R-PROC-48, `processor/31` R-GEN-43, AC-GEN-49, AC-PROC-61, `MQ1910`, `MQ1912`, `MQ3044`.

**D-219 — A joined source's outer column through a to-many path is refused (M36 gate, 2026-11-11, user decision).** `R-SRC-21` states that a joined source adds at most one row per outer row, but nothing enforced it for a `SourceJoin` anchored on the root: an outer column read through a to-many path (`items.id`) made the implicit join repeat each outer row in content and in every export page, and a keyset over the root key then skipped the repeats at a page boundary. It is now `MQ1910` at first resolution, before any statement and on list, count, page, stream, export, keyset and a grouped query alike (the walk of `checkAnchorPath`, shared; each shape tested in the TCK). A to-many path below an entity join was already `MQ1911` where the path resolves (R-SRC-23), so the entity-join-anchored case needed no new check. The processor refuses the same shape at compile time as `MQ3044` ("traverses the to-many attribute"), in `JoinSourceChecks` for a `@JoinSource` of a model rooted at an entity; its `@On` column was already refused when it crossed or ended at an association, so only the wording is new there. A nested `@JoinSource` under a `@Join` needs no check: a `@Join` over a to-many association is already `MQ3003`, so no nested source can read its outer column through one. Amends D-185, D-218. → `api/17` R-SRC-21, AC-SRC-67, `MQ1910`.

**D-220 — The presence walk reads a joined root's `within` from the join the query binds (M36 gate, 2026-11-11, user decision).** A column built from `X.root()` before `X.within(F)` has the same join key, so it resolved and read correctly, but the presence walk stopped at the joined root and selected no key of `F`: the nested model mapped as absent, and a grouped query skipped `MQ1409`. The walk now takes a parentless joined root's `within` from the bound `EntityJoin` or `SourceJoin` with an equal `root().key()`, falling back to the node's own. Generated code is unchanged (its columns are built after `within`). Amends D-216 ("which no check can see"). → `api/10` R-COL-41, AC-COL-70.

**D-221 — The open questions are closed for 1.0 (2026-11-12, user decision).** None of Q-15, Q-16, Q-18, Q-19, Q-20, Q-25, Q-26 or Q-27 blocks the freeze, and each is settled as follows. Not adopted: Q-18, a `@RequiresFact` ArchUnit rule; the dry run checks a profile fact by rendering on each target, so a declaration adds a second list to keep in step and checks nothing a dry run misses. Kept as today for 1.0, each additive later and reopened only on an adopter's request with a use: Q-15 (MySQL returning writes stay `MQ4011`, with the documented recipe); Q-16 (a claim stays a locked key read and a `whereKeys` write, `MQ1903` stays, `nextval` stays `Long`); Q-19 (bind a nested model in the same module as its outer model, `MQ3026`); Q-20 (the id form reads through the `LEFT` join, `MQ2211` and `MQ3029` stay; a join-free read returns the same rows but changes SQL, so it lands in a minor release with its snapshots listed); Q-25 (`@Subtype` takes a `Class` only); Q-26 (`TABLE_PER_CLASS` ids are trusted, `MQ2213` the partial guard); Q-27 (a treated group key, aggregate or window argument stays `MQ4016` until a release designs and measures the rendering). No `Q-n` remains open. → §2, `rfc/0010`, `rfc/0011` §5, `rfc/0012`, `rfc/0016` §2, §4, §6, §11.

**D-222 — A `COUNT` page's content statement is checked; RFC 0025 accepted (RFC 0025 Part A, 2026-11-12, user decision).** RFC 0025 is accepted after its acceptance spike (`rfc/0025-spike-results.md`: 396 cells green on Hibernate 6.6 and 7.4, four targets). M37 (0.14.0) builds it; the freeze moves from M37 to M38 and stays last. `PortabilityCheck` runs a `page(..., COUNT)` call, and an `INLINE_COUNT` call that falls back to a separate count, a second time as `NO_COUNT` through a proxy executor and reports `[count]` and `[content]` lines (`[keys]` under `primaryKeyFirst`, one `[content+count]` line for a windowed inline count); `ONLY_COUNT` stays one line, and a call stopped earlier by a swallowed exception gets no second pass. The fallback is detected through a not-API `jpa` entry added to D-139's allow-list. Amends D-138, R-INS-11 and AC-INS-12 (a call may give several lines). Rejected: a synthetic-row dry run (one data path, a value for every column type on every line, little over Part C since D-138). → `rfc/0025` Part A, `api/16` R-INS-11, R-INS-12, AC-INS-13.

**D-223 — Recorded calls replay on the targets (RFC 0025 Parts B and D, 2026-11-12, user decision).** `CallRecorder` wraps an executor (`wrap(root, executor)`, with an `EntityManager` for transaction state) and records each call as a `RecordedCall` (root, `Method`, arguments with functions kept as markers, call site, times, transaction state, label), deduplicated and bounded, failing loudly on the bound, on a failed recording and on a root outside the unit. `PortabilityCheck.replay(...)` runs them on every target; `leaveOut(root, reason)` excludes a root; replay fidelity joins the limits list. `model-query-spring-data` gains `ModelQueryExecutorDecorator` and `ExecutorContext` (`rootEntity`, `entityManager`, `entityManagerFactory`, `config`), applied lazily and in order to every repository's executor, rethrowing unchanged; no starter property (INV-7). `PortabilityCheck.of(PersistenceUnitInfo, ModelQueryConfig)` reads the unit's classes, managed packages (when it has `getManagedPackages()`), mapping files, own properties and provider class name, and takes application properties from `emf.getProperties()`; dropped non-connection instance values are listed, connection keys blanked by `offlineProperties` (R-VND-20). The report notes unversioned targets; the docs cover the dry run's `SqlExceptionHelper` log lines and MockServer's JUL reset. Supersedes `delivery/62`'s deferred Boot-unit helper. Rejected: a public repository factory over an executor, a starter property, replaying the application's functions, `of(EntityManagerFactory)` from the metamodel. → `rfc/0025` Parts B and D, `api/16` R-INS-14 to R-INS-16, `integration/50` R-SPR-18, AC-INS-14 to AC-INS-16, AC-SPR-22.

*Amended by D-389:* replayed calls carry the "first statement only" mark.

*Amended by D-418:* the rules of a replayed call's mark.

**D-224 — A fetch plan's child statements render on placeholder keys (RFC 0025 Part C, 2026-11-12, user decision).** After a parent's statement, each child load is rendered with two placeholder keys of the child key's declared type (`in (?,?)`); a one-constant enum uses its constant once; an empty enum, a converted value object and `byte[]` give a failing line naming the type. A key-grouped child renders as one round, with the catch-all's values or the first placeholder's group asked with the child load as owner; a group function that knows only real keys gives a line naming the checker's limit. A parent refused on a target walks no children. The data-dependent codes (`MQ2601`, `MQ2603`, `MQ2604`, `MQ1502`, `MQ2607`) stay on the limits list. The engine entry is a not-API `jpa` method on D-139's allow-list (INV-7 amended to name it); it renders and returns nothing, since a key bound to another group's values reads rows no page would, and it checks for one or more distinct keys on every way in. → `rfc/0025` Part C, `api/16` R-INS-17, AC-INS-17, `SPEC.md` INV-7.

**D-225 — Executor decorators extend a forwarding base (M37 gate, 2026-11-12, user decision).** `jpa` gains an `@Incubating` `ForwardingModelQueryExecutor<E>`, an abstract class holding its delegate (a protected constructor and `delegate()`) that forwards every `ModelQueryExecutor` method, and R-SPR-18 recommends it, or a JDK proxy, for decorators. From 1.0, a method added to `ModelQueryExecutor` is added to `ForwardingModelQueryExecutor` in the same release, so a decorator extending it stays binary-compatible; a unit test fails when one is missing. A class implementing the interface directly keeps the `AbstractMethodError` rule of `delivery/61`. Rejected: default methods on the executor (R-EXE-12, R-EXE-13), and freezing the method set. → `integration/50` R-SPR-18, `delivery/61` R-REL-10.

**D-226 — M37 gate: recorder value shapes (2026-11-12, user decision).** `RecordedCall.times()` is a `long`, summed with `Math.addExact` in the recorder and in the collapse of identical result lines: an overflow in the recorder counts as a recording failure, one in the collapse sum throws `ArithmeticException` out of the check. `RecordedCall.inTransaction()` returns the `@Incubating` enum `TransactionState { IN, OUTSIDE, UNKNOWN }` instead of `Optional<Boolean>`, so "unknown" cannot read as "outside"; the dedup key and replay use it. `CallRecorder.create(int)` throws `IllegalArgumentException`, not `AssertionError`, for a negative bound, like the rest of the API. `of(PersistenceUnitInfo, ...)` also fails as a setup problem when a unit's `getManagedPackages()` cannot be read or returns a non-collection (A2). Rejected: an `int` that saturates, `Optional<Boolean>` kept, `AssertionError` kept. → `api/16` R-INS-14, R-INS-16.

**D-227 — Nested entity-join @Join supported rather than rejected (0.14.1 fix, 2026-11-17, user decision).** A
`@Join(entityJoin)` inside a model that is itself nested under a `@Join` (over an entity join or an attribute join, at
any depth) is generated as `<P>_<FIELD>_TABLE = <P>_<JOIN>.root().named(...).presentBy(Q<Nested>.KEY)`, declared after
`<P>_<JOIN>` and its parent's joined constants in depth-first order, and mapped through `row.scoped(<P>_SCOPE)`. When
the nested field's name collides with its entity join, its `SelectSet` constant is suffixed with `_SET`
(`<P>_<JOIN>_SET`) without clashing on `<P>_<JOIN>` or raising `MQ3015`. Rejected alternative: an MQ error in
`NestedJoinChecks` refusing nested `@Join(entityJoin)`. → `processor/31` R-GEN-43, AC-GEN-50, AC-GEN-51.

**D-228 — The select audit tags rows at the executor's hand-off; RFC 0026 accepted (RFC 0026 Part A, 2026-11-17,
user decision).** RFC 0026 is accepted after its acceptance spike (62 tests on each of JDK 17, 21 and 25). A `jpa`
observer, looked up lazily, is called at the executor's hand-off, after the fetch plan and enrichers, with `rows[i]`;
children are tagged in the child load. The call site is captured once per outermost call under R-INS-14's rule in
full, generated Q classes counting as library frames. → `rfc/0026`, `api/16` R-INS-18.

**D-229 — The audit reads a model's properties from `Q<M>.fields()` (RFC 0026 Part A, 2026-11-17, user decision).**
No generated property table: the audit reads `Q<M>.fields()`, found through `MAPPER`'s nest host, and fails loudly
when a generated Q's mapper has unreadable `fields()` (hand-written mappers follow D-233). A `@Join` follows its
presence key; a `@Child` field's follows the fetch plan.
→ `rfc/0026`, `api/16` R-INS-18.

**D-230 — `model-query-select-audit` is its own INV-7 clause; a missing agent fails the session (RFC 0026 Part D,
2026-11-17, user decision).** The module depends on `jpa` only and implements one not-API `jpa.vendor` service type
at `jpa`'s exact version; it may also use `core`'s `@EngineFacing` members (D-234); no production module depends
on it. The TCK takes a test dependency to order its architecture checks after the audit is built, excluding the
audit from its test runtime so its session listener stays absent. It is a separate INV-7 clause, not an entry
in D-139's allow-list.
A missing agent fails the JUnit session when it opens; outside JUnit the observer warns once and does nothing. No
`MQ` code. → `rfc/0026`, `SPEC.md` INV-7, `api/16` R-INS-22.

**D-231 — The select audit is M38; the freeze moves to M39 (RFC 0026, 2026-11-17, user decision).** M38 ships in
0.15.0, slices M38.0 to M38.4; the freeze, M39, stays last. → `docs/plan/mvp-plan` §38.

**D-232 — Model classes are hooked as they load (RFC 0026 Part B, 2026-11-17, user decision).** The agent
recognises a model from the class file it is given (pool-based type description; the annotations are `CLASS`
retention) and hooks it with a retransform-capable transformer (`TypeStrategy.DECORATE`,
`disableClassFormatChanges()`), together with its superclasses (one already loaded is retransformed on a helper
thread). It never retransforms a model class itself and has no redefine fallback: another agent's later
re-instrument (Mockito's inline mock maker, a coverage agent) keeps the hook, and HotSpot's cached original class
file avoids the JDK 17/21 `ClassFormatError` on a record whose component carries a `CLASS`-retention annotation.
The agent must be on the `-javaagent` line at startup. A tagged model whose class was never hooked, or lost its hook,
is listed in the report as not observed. A read through an inherited getter of an unmapped superclass field is a
warning, never a failure, since the base class may set the field itself. Rejected: hooking a class when its first
instance is tagged (lost on a later re-instrument, and the JDK 17/21 defect on records) with a redefine fallback
(fails under a coverage agent). → `rfc/0026` Part B and Spike results, `api/16` R-INS-19.

**D-233 — Hand-written mappers are outside select auditing (M38.2 review, 2026-11-17, user decision).** A query
whose mapper's nest host is not a generated Q class returns its models without tags or read auditing, whether
the model is annotated, bound or plain. Log one `WARNING` per model class, naming it; never throw for such a
mapper, even when the model's class file is unreadable. A generated Q's mapper whose `fields()` cannot be read
still fails loudly. Cache the verdict per mapper nest host and model class; do not inspect model annotations or
parse a model class file to classify its mapper. → `api/16` R-INS-18.

**D-234 — The audit uses engine-facing core accessors (M38.2 review, 2026-11-17, user decision; M38.1 added `returningRow(Function)` and `mapReturning(Row)`, `api/11`).** Retain
`ModelQuery.mapper()` and expose `TableField.presenceKey()` as `@EngineFacing`, outside application API. Existing
members do not expose either value: the mapper's nest host is the binding-safe route to Q, and the presence key
is the join-selection rule. The select-audit INV-7 clause permits these core engine-facing members. Nested
metadata comes from the parent's `fields()` property paths and its table constants, matching presence-key
columns re-rooted with the existing `ColumnField.withTable`; no Q name is inferred. Metadata is keyed by Q class,
model class and property path. → `api/10`, `api/11`, `api/16` R-INS-18, `SPEC.md` INV-7, `delivery/61`.

**D-235 — Executor call scopes bound audit state (M38.2 review, 2026-11-17).** The not-API observer has an
`openCall()` scope, closed by the executor in all success and failure paths. Opening the outermost scope captures
the stack once. Nested calls share its capture; the stream mapping lambda carries the scope and enters it on
whichever thread maps a row, restoring that thread's previous context afterwards. Stream rows and export pages
reuse tags for the same query, model path and actual selection bits, including engine-added keys. Different row
selections within the same scope get different tags, including nested invocations of the same query. Shared call
state is safe for parallel mapping and is released when the scope closes; no global selection-bit cache is used.
→ `api/16` R-INS-18.

**D-236 — Audit metadata caches permit class unloading (M38.2 review, 2026-11-18).** Cache mapper verdicts
with a `ClassValue` on the mapper nest host and a nested `ClassValue` on the model class. Nested property metadata
uses a model-class `ClassValue` and property-path map on its parent metadata. Remember hand-written mapper warnings
by model class name, without retaining the class or its loader. → `api/16` R-INS-18.

**D-237 — Other-thread reads are conservatively labelled (M38.3, 2026-11-18).** A tag records the thread on which
it was created. An unselected read on a different thread is labelled "may not have failed a test": the audit cannot
tell whether the test joined that thread. The label can therefore also appear for joined workers, and shared tags
compare against the tag's creation thread. → `api/16` R-INS-20, AC-INS-23.

**D-238 — Reader-only ignores and reflective serializer fields (M38.3, 2026-11-18).** Ignore rules match only the
reading frame, after skipping JDK, hidden, generated and audit frames, as serializer classification does; callers
cannot suppress a different reader. A `Class#method` rule also matches synthetic lambda frames of that method. A
method reference invoked by a library is attributed to the library's reading frame and needs a library package rule.
Reflective field reads are invisible to the hooks, including Gson and field-mode
Jackson or JSON-B. JSON-B getter reads remain classified as serializer reads. → `api/16` R-INS-19, R-INS-20.

**D-239 — Report write failure logs a warning without failing the session (M38.4, 2026-11-18).** If writing or
rendering the select-audit report in `AuditLauncherSessionListener.launcherSessionClosed` fails with an `IOException`
or `RuntimeException`, the listener logs the failure at `WARNING` with the cause and does not rethrow: a build's
verdict comes from its tests (unselected reads already fail their tests when `failOn=unselected`). → `api/16`
R-INS-21.

**D-240 — An ignored reader never fails, and its selected reads count (M38 gate, 2026-11-18).** An `ignore` rule
suppresses only the failure and the record of an unselected read; a read of a selected column counts toward the
unread report whoever the reader is. Not counting them made the report advise dropping a column the ignored reader
uses, a silent `null` in production (INV-5). Rejected: not counting, and an "ignored-only" report marker. A selected
read now takes no stack walk and no ignore lookup. The test named in the report's "across N tests" is the method the
JUnit listener recorded for the thread (`class#method`), else the outermost application frame; the frame rule skips
JDK, JUnit, TestNG, Surefire, Gradle and IDE frames. A caller inside `com.rey.modelquery.*` is its own call site when
no other application frame exists (the outermost such frame). → `api/16` R-INS-20, R-INS-21, AC-INS-21..23.

**D-241 — The agent's engine seams are a declared contract (M38 gate, 2026-11-18).** The select-audit agent
instruments private engine members by name: `ModelQuery.toModel(Row)`, `DefaultModelQueryExecutor.run(FetchPlan,
String, List)` and `get`, `raw` and `alias(SelectField)` on `RowSelection.ValueRow` (the `Row` implementation), and
`ReadAccess` keys on a frame named `raw`. They are named in the select-audit clause of INV-7 as a contract with
`core` and `jpa`, marked by a comment at each declaration, guarded by a TCK reflection test for each signature, and
checked at install time: the transformer records which seam types it saw and which seam methods it hooked, and a
hand-off with the agent attached fails with `IllegalStateException` naming each seam whose type loaded without a
hook. A seam type that never loaded is not checked, nor is one loaded before a late attach, and an ignored or
errored seam type is not a stated guarantee. No API change. → `api/16` R-INS-19, `SPEC.md` INV-7.

**D-242 — A `HandOffObserver` can be inactive (M38 gate, 2026-11-18).** The not-API `HandOffObserver` has
`default boolean active() { return true; }`, read once when the lookup runs. An inactive provider is treated as
absent: `installed()` returns `NONE`, so the executor keeps no rows for it (D-184, P-B.2). `AuditObserver.active()`
is `AuditAgent.isInstalled()` and logs the one missing-agent warning when false. The agent must therefore be
attached at JVM start: a late attach after the first executor call leaves the audit off for that class loader. The
TCK, with the audit jar on its test class path and no agent, runs on the `NONE` path. → `api/16` R-INS-18,
R-INS-22.

**D-243 — The select-audit public surface is an allow-list (M38 gate, 2026-11-18, user decision).** The module's
public classes are exactly `AuditAgent` (`premain`, `agentmain`, `isInstalled`), `AuditObserver` with its no-arg
constructor (`ServiceLoader`), `AuditLauncherSessionListener` (`ServiceLoader`), `ReadAccess` (public only because
agent-injected code in model packages calls it; Javadoc "not API"), `UnselectedColumnRead` and `SelectAuditReport`.
`Tag`, the tag lookups and `AuditAgent.instrumentation()` are package-private: a public `Instrumentation` would let any
test-class-path class redefine classes, and `Tag` exposes a bit layout with no stability story. A TCK ArchUnit test
holds the list. Rejected: specifying a tag-inspection API. → `api/16` R-INS-18, R-INS-21, `delivery/61`.

**D-244 — A report merge keeps the newest run (M38 gate, 2026-11-18).** Each fork file starts with a run header
`# RUN<TAB><run id><TAB><fork JVM start millis>`. The run id is `modelquery.selectAudit.run` when set, else the parent
process's pid and start instant, which all forks of one Maven build (Surefire and Failsafe, concurrent or not) share.
`SelectAuditReport.merge` keeps the files of the run whose fork started last and logs one `WARNING` naming how many
older files it skipped. A fork whose parent or start instant is unavailable, and a file without a header, has the run
id `unknown`: it is never skipped and merges with the newest run, because a wrongly skipped fork makes its read
columns look unread (INV-5). A long-lived parent (a Gradle daemon, an IDE) keeps one run id across builds, so old
files there still merge unless the directory is cleaned or the property is set (not verified against either).
Rejected: deleting the files of dead pids at session open, which removes earlier forks of the same build under
`reuseForks=false` and Surefire's files under Failsafe. → `api/16` R-INS-21, AC-INS-22.

**D-245 — Element collections are read as value children through `through`; RFC 0027 accepted (RFC 0027 Part A,
2026-11-20, user decision).** RFC 0027 is accepted after its architect review and its acceptance spike (Hibernate 6.6
and 7.4, EclipseLink 4.0 and 5.0, on H2, PostgreSQL and MySQL). `@Child(through = path)` may end at an
`@ElementCollection`, directly on the parent's root or after to-one associations only; a to-many before it, an
embedded step, a path past it and a composite parent `@Id` are `MQ3406`. A basic element is a `ValueChildField<M, E>`
on a `List<E>` or `Set<E>` field, loaded by `FetchPlan#values` with a `ValueChildQuery` carrying only `maxPerParent`;
`ChildField` stays for model children, since its `query()` needs a model builder. The engine joins an `@OrderColumn`
attribute with `joinList`. Rejected: a separate `@Child` attribute (a second name for the same path) and a fake model
for basic values (filters and order typed over nothing). → `rfc/0027` Part A, `api/15` R-FCH-14, R-FCH-19.

**D-246 — Embeddable elements use `@ElementModel` (RFC 0027 Part A, 2026-11-20, user decision).** `@ElementModel(X.class)`
names an `@Embeddable` and generates columns on an engine-internal element table, with no public `ROOT`, no `query()`,
no `@PrimaryKey`, `@Child`, `@Join`, `@FilterColumn`, `@GroupBy`, `@Aggregate`, `@JoinSource` or `@JoinEntity`
and no customizer; it is valid only as a value child's type (`MQ3407`). A
`@QueryModel` rooted at an embeddable stays `MQ3038`. Rejected: `@QueryModel(root = Embeddable)` (compiles then fails
at run time, R-GEN-18 and `MQ3405`), and a plain record mapped by component name (loses `@Column` paths, converters,
INV-3 checks and the `Q*` field list). → `rfc/0027` Part A, `api/15` R-FCH-21, `processor/30` R-PROC-39.

**D-247 — Value children are bags (RFC 0027 Part A, 2026-11-20, user decision).** Value-child rows are never
deduplicated; `NULL` elements are kept, and an embeddable element whose columns are all `NULL` maps to a model with null
fields. A to-many join in a value-child statement is `MQ1713` at the plan build, before the parent's statement (D-138).
`verifyMissing` is `MQ1708` for every value child (D-209 extended); a basic value child has no key groups. The order is
the `@OrderColumn`, then the child query's order, then a basic non-LOB value; otherwise unspecified, and `NULL`
placement is the vendor's *(amended by D-261: NULL last on every vendor)*. For a `Set` field `maxPerParent` counts rows before equal elements collapse. → `rfc/0027`
Part A, `api/15` R-FCH-04, R-FCH-18, R-FCH-19.
*Amended by D-261:* the engine's value order renders `NULL` last explicitly on every vendor, in place of the vendor's own
placement.

**D-248 — Maps load through `key()` and `value()` with no key order (RFC 0027 Part B, 2026-11-20, user decision).** A
`through` path ending at an `@ElementCollection Map<K, V>` loads into a `Map<K, V>` field through `MapChildField` and
`FetchPlan#map`; `K` is basic, `V` basic or an `@ElementModel`. The statement selects `key()` and `value()`, never
`entry()` (fails on Hibernate, loses keys on EclipseLink), and has no order by key (EclipseLink renders it invalidly
over an embeddable value), so the field promises no order. The processor models element and map-key converters and
`@MapKey*` annotations for INV-3. Two entries with one Java key for one parent are `MQ2609`. An entity or embeddable
key, and an entity value, are `MQ3408`; the latter's message names `@Child(through) List<…>`. → `rfc/0027` Part B,
`api/15` R-FCH-20.
*Amended by D-263:* element-model map values may be filtered; map ordering remains unspecified.

**D-249 — Filters may go through an element collection (RFC 0027 Part C, 2026-11-20, user decision).** A
`@FilterColumn` path may end at an element collection, as a generated join with R-PROC-13's constant and a written
`joinType`; R-EXE-16 renders it as a semi-join where it applies. A basic element's value is a `ColumnField` on the
join node with no attribute. D-46 is amended: an element collection gets a table constant only when a filter column
goes through it, so existing `Q*` classes gain no member. `@Join` and `@JoinSource` still refuse element-collection
paths (`MQ3044`). → `rfc/0027` Part C, `processor/30` R-PROC-13, `engine/20` R-EXE-16.

**D-250 — Element collections are M39; the freeze moves to M40 (RFC 0027, 2026-11-20, user decision).** M39 ships in
0.16.0, slices M39.0 to M39.4; the freeze, M40, stays last. → `docs/plan/mvp-plan` §39.

**D-251 — `MQ3407` refuses a value child field it can't fill, from M39.1 (M39.1, 2026-11-20, user decision).** RFC
0027 Part A names `MQ3407` for an `Optional<E>` value child and other field types; it ships with the basic value
children rather than waiting for `@ElementModel`. A `through` ending at an `@ElementCollection` on a field that is not
a `List` or `Set` (`Optional` and `Collection` included), or over `@Embeddable` elements, is `MQ3407`, so a field
never compiles to a load that can't fill it. M39.2 extends the code to element models (D-246). Rejected: `MQ3401`
(it means a field that is no child at all) and deferring the check to M39.2 (an `Optional` value child would compile
and then hold nothing). M39.2 accepts a `List<C>` when `C` is an `@ElementModel` of the collection's embeddable;
other shapes, a different embeddable or a non-element model remain `MQ3407`. → `api/15` R-FCH-19, R-FCH-21,
AC-FCH-27, `processor/32` MQ3407.

**D-252 — A value child's element type mismatch is `MQ3002` (M39.1, 2026-11-20, user decision).** The type argument of
a value child's `List` or `Set` must be the element collection's element type, as a column's model type must be its
attribute's (INV-3); a converted element is compared as its attribute type, which the converter already produces.
Reusing `MQ3002` keeps one code for every model-to-entity type mismatch. Rejected: a new `MQ34xx` code (a second name
for the same check) and no check (a `ClassCastException` on first read). → `api/15` R-FCH-19, AC-FCH-27,
`processor/32` MQ3002.

**D-253 — A `Map` element collection stays `MQ3406` until map children (M39.1, 2026-11-20, user decision).** M39.1
loads `List` and `Set` value children only; a `through` ending at an `@ElementCollection Map<K, V>` is `MQ3406`, the
message saying a `List` or `Set` value child can't hold a map. M39.3 replaces it with `MapChildField` and
`FetchPlan#map` (D-248). Rejected: loading a map's values into a `List` (drops its keys) and `MQ3407` (the field
isn't at fault until a map field type exists). → `api/15` R-FCH-14, R-FCH-19, AC-FCH-27, `processor/32` MQ3406.

**D-254 — The generated element table reuses a private root definition (M39.2, 2026-11-20).** The element model's
generated class uses a private `TableField.root(Embeddable.class)` for its column definitions. Its generated parent
child field builds a query with another root definition for the same embeddable and the element mapper; table keys
match by root type. This definition is resolved against the element-collection join during child loading, never used
to issue a standalone query rooted at an embeddable. This construction introduces no new table factory.
→ `api/15` R-FCH-21.

**D-255 — Element child metadata and selection (M39.2, 2026-11-20).** Generated element-child fields expose
engine-facing `isElement()` and `isOrderedElement()` metadata; ordinary child fields default both to false. This
lets the executor root the statement at the parent and use `joinList` only for an order-column collection, without
adding query state to immutable table definitions. The child plan is `FetchPlan.of` an element-model select set;
unselected element fields retain their mapped defaults, as for any child. A hand-written element child with a
customizer is refused at plan build with `MQ1704`. → `api/15` R-FCH-21, AC-FCH-36.

**D-256 — Map child field, FetchPlan#map, MapLoad, and MQ3408/MQ2609 diagnostics (M39.3, 2026-11-20).** A `through`
ending at an `@ElementCollection Map<K, V>` generates a `MapChildField<M, K, V>` that loads through
`FetchPlan#map(field)`. The query is resolved against the map join via `MapJoin.key()` and `value()` (or element
model columns over `value()`), with no `ORDER BY key` (EclipseLink incompatibility). Run-time duplicate keys for one
parent (such as from lossy key converters) fail with `MQ2609`. At compile-time, entity or embeddable map keys, as
well as `Map<K, Entity>` associations, fail with `MQ3408` (which suggests `@Child(through = "...") List<...>`).
→ `api/15` R-FCH-20, `processor/32` MQ3408, `reference/90` MQ2609, MQ3408.

**D-257 — `QueryAssert` asserts value and map children (M39.4, 2026-11-20, user decision).** `model-query-test` gains
`@Incubating` `QueryAssert#values(ValueChildField)` and `QueryAssert#map(MapChildField)`, the counterparts of
`child(ChildField)` for value children (D-247), `List` and `Set` alike, and map children (D-248). Each fails when the
query has no plan or the plan does not load the field, naming the children, values and maps it does load (`child`'s
failure lists them too now), and returns one `@Incubating` `ValueChildAssert` with `hasMaxPerParent` and
`hasNoMaxPerParent`, failing as `the values of OrderView.tags` or `the map of OrderView.labels`. A value or map load
has no filter, order or selection of its own (R-FCH-19, R-FCH-20), so there is nothing else to assert; an element
model's `List` is a `ChildField`, asserted by `child`. The reads are `@EngineFacing` (`FetchPlan.valueLoads()`,
`mapLoads()` and each load's `field`, `maxPerParent` and `toString`), allowed to `model-query-test` beside D-104's
`ChildLoad` reads by the TCK's layering rule. Rejected: assertions of the element or key type, the `List` or
`Set` shape and the `@OrderColumn` (fixed by the generated field, not by the plan under test), and of loaded values
(`QueryAssert` inspects definitions, never rows; R-INS-06). → `api/16` R-INS-06, AC-INS-25.
*Amended by D-263:* `map` returns `MapChildAssert` rather than `ValueChildAssert`.

**D-258 — An element column is `ColumnField.element(...)`, and the paths a filter takes into an element collection
(M39.4, 2026-11-20).** The attribute-less column of D-249 is the `@Incubating` factory
`ColumnField.element(model, table, type)` with the two converted overloads `of` has, plain and ordered (D-93). It reads
the join itself, is named by the collection (`name()` and `path()` are `tags`), and its resolution is `MQ1002` on a
node that is no join (at the factory) or a join whose elements are not basic (at first resolution), since an entity or
an embeddable has attributes to read instead. A map's join reads its value. The processor emits it for a filter path
ending at basic elements or a map's basic values, and a path may continue into an embeddable element's attributes,
embedded values included (`"stops.address.city"`). A path ending at embeddable elements (`"stops"`) or reaching an
association inside them (`"stops.country.name"`) is `MQ3011`: a column can't read an embeddable whole, and a join from
inside an element is no join a generated `TableField` can name. Rejected: an empty attribute through `ColumnField.of`
(a sentinel no caller could read off the signature) and a constant for every element collection (D-249). → `api/10`
R-COL-08, `processor/30` R-PROC-13, `engine/20` R-EXE-16, AC-PROC-68, AC-EXE-30.

**D-259 — An element child is recognised from its resolved join, not only its field's `isElement()` (M39 gate,
2026-11-23, architect review).** A field whose flag disagrees with the join, an element child over an association or an
association child over an element collection, is refused at the plan build with `MQ1713` naming the load, so the
bag guard of R-FCH-21 cannot be bypassed. Rejected: trusting the flag (a hand-written field silently repeats rows). →
`api/15` R-FCH-21, AC-FCH-36, `reference/90` MQ1713.

**D-260 — Value and map child fields declare their element, key and value classes (M39 gate, 2026-11-23, architect
review, user decision).** `ValueChildField` gains the abstract `Class<E> elementType()`, `MapChildField` the abstract
`Class<K> keyType()` and `Class<V> valueType()`; the processor generates them, reading `@ElementCollection.targetClass`
as the element type when it is set and raising `MQ3002` when the element or key type still can't be read, rather than
skipping the check. `ValueLoad.build` and `MapLoad.build` compare each, boxed, with the join's `getJavaType()` and
throw `MQ1001` naming the load. `valueType()` of an `@ElementModel` value is the model class and is not compared: its
columns are checked instead. Rejected: processor-only checking (a hand-written field pollutes the heap with values of
another type). → `api/15` R-FCH-19, R-FCH-20, AC-FCH-28, AC-FCH-45, `processor/32` MQ3002.

**D-261 — A value child's own order puts NULL last on every vendor, and the engine-only field flags are `@EngineFacing`
(M39 gate, 2026-11-23, architect review, user decision).** Where the engine itself orders a value child by its
element (`ValueLoad`, after any `index()`, for a basic non-LOB element), it renders an explicit `nullsLast` through the
same path as an explicit `nullsLast()` (R-COL-12, `OrderField`): the provider's clause, or a null-test key, so a `List`
reads `["a", null]` on H2, MySQL and PostgreSQL alike (INV-6). It is always `nullsLast`, never plain ascending as
`first()` does for a column that cannot be `NULL`, because the JPA metamodel gives no nullability for a collection
element. A basic element type the database cannot order fails the load with an SQL error; mark it `@Lob`. Maps and
element-model children add no value order, so they are unchanged. `ValueChildField#isOrdered()` and `#ordersByValue()`
are `@EngineFacing`, as are `MapChildField#isElementModel()` and `#elementQuery()` (kept as a pair), `MapLoad.Statement`
and the loads. A `MapChildField` whose two disagree is `MQ1713` at the plan build, naming the field, in D-259's family
(`MQ1704` already means a child on a grouped query). Rejected: vendor placement (a list differs
between H2 and PostgreSQL, against R-COL-12 and INV-6); a plain-ascending branch (no portable nullability signal for
elements). → `api/15` R-FCH-19, AC-FCH-30, `delivery/61`, `reference/90` MQ1713.

**D-262 — `FieldIndex` indexes value and map children, and `Resolution` carries them (M39 gate, 2026-11-23, architect
review, user decision).** `FieldIndex` holds a model's `ValueChildField`s and `MapChildField`s next to its `ChildField`s,
by name (`valueChild(name)`, `mapChild(name)`, `Builder.valueChild(...)`, `Builder.mapChild(...)`), and
`Resolution<M>` gains `values` and `maps` between `children` and `unknown`. `resolve` looks a name up as a select
field, a set, a child, a value child, then a map child, and the generated index passes every value and map constant
(R-COL-23, R-GEN-33). The select audit reads the index instead of reflecting over value-child constants, so a map
child is a model property and reading one a plan did not load is `UnselectedColumnRead` (R-INS-18). Rejected: constants
only (a client-driven fetch could not reach a value or map child, and the record would change after 1.0).

**D-263 — Map child value filters (M39.5, 2026-11-23, user decision).** `FetchPlan.map` takes an immutable
`MapChildQuery<K, V>` with `where(UnaryOperator<Filters<V>>)` and `maxPerParent`; `MapLoad` exposes the query. An
element-model value's filter uses R-FCH-21's machinery and refusals on `value()` in the map statement. The bound counts
filtered rows. A non-empty filter for a basic value is `MQ1714` at plan build, naming the field. There is no order or
key filter, and D-248's unspecified map order remains. `QueryAssert.map` returns `MapChildAssert`; value assertions keep
their API. Engine seams use the new query. → `api/15` R-FCH-20, AC-FCH-47, AC-FCH-48, `api/16` R-INS-06,
`reference/90` MQ1714.

**D-264 — A recorded live call is audited (0.16.0 fix, 2026-11-27).** The select audit skips a call whose stack holds a
`com.rey.modelquery.portability` frame, as a replay or dry run, except the frames of a live recorded call:
`CallRecorder` and its nested classes and `internal.ExecutorHandler`. A `CallRecorder.wrap` decorator runs the
application's own query, so with the recorder and the agent in one suite an unread column is still reported; before,
every recorded call was taken for a replay and the report came back clean. Rejected: a thread-local replay flag
(`select-audit` sees `jpa` only, INV-7, so the flag would need a new `jpa` seam); skipping only `PortabilityCheck` frames
(a new replay path outside it would be audited by accident). → `api/16` R-INS-18, AC-INS-22.

**D-265 — The JUnit session attaches the select-audit agent itself; a missing agent is a setting (0.16.0, 2026-11-27,
user decision).** Amends D-230 and D-242. With no `-javaagent`, `AuditLauncherSessionListener` attaches the audit jar
when the session opens (`modelquery.selectAudit.attach=auto`, the default), through Byte Buddy's attacher, shaded
with Byte Buddy. The session opens before discovery, Spring startup and the first executor call, so D-242's late
attach cannot happen; models already loaded are not retransformed (D-232) and show under `MODELS NOT OBSERVED`.
`attach=startup` keeps the startup-only rule. With still no agent, `modelquery.selectAudit.missingAgent` decides:
`fail` (the default, D-230's rule), `warn` (one warning, unaudited) or `off` (unaudited and silent, replacing
`classpathDependencyExcludes` for an execution that is not audited). Both are read from a system property, else
`junit-platform.properties`, and parsed even when an agent is attached. An attach is refused before it starts when the
system class loader does not load these audit classes, and counts as missing when an engine seam type (D-241) was
loaded before the agent, since its hooks are then absent and the report would be silently empty; such an agent stays
inactive. The JDK's JEP 451 warning is printed to the process's stderr during the attach (a
runner's captured `System.err` failing there aborts the agent), and the summary names `-javaagent` or
`-XX:+EnableDynamicAgentLoading` to avoid it. The jar drops Byte Buddy's module descriptor, which made it read as
module `net.bytebuddy` on a module path. Rejected: `warn` as the default (a run with no agent would pass with an empty
report, the failure D-230 prevents); failing only under a recognised build tool (a guess from the environment).
→ `api/16` R-INS-22, AC-INS-24, AC-INS-26, AC-INS-27.

**D-266 — A child keyed on a to-one join's id reads the foreign key without the join (0.17.0, 2026-12-03; narrowed by
D-271).** A fetch-plan child whose `foreignKey` is the `@Id` attribute of a plain to-one `TableField`
(`ColumnField.of(Line.class, LINE_SALE, "id", Long.class)` with `LINE_SALE = TableField.join(LINE_ROOT, "sale", ...)`)
rendered `from sale_line l left join sale s on s.id = l.sale_id where s.id in (?, ...)`, which on PostgreSQL scans the
child table and hash-joins where the index on `sale_line.sale_id` serves the key list. In the child statement only,
the key match and the key column the load selects now read the association id path of the join's parent,
`parent.get("sale").get("id")` (`l.sale_id`), and the join is made only if another clause (a selected column, a child
filter, the order, the tie-breaker) resolves that `TableField`; the key then still reads the association path. Applies
to a single, basic id on a join with no `on(...)`, no treat, no bound `joinFilter(...)`, below the query's own entity
root or plain joins; a `through` child, a joined entity or source, or any other key renders as before. Row-equivalent:
the `IN` match drops null keys, and every bound key is a key of a parent row that exists, so a child row matches the
same keys with the join left or inner, or absent. An ordinary query keeps its rendering, where dropping an `INNER`
join, or reading the foreign key for the joined id, changes the rows. Per-build state of the child's `JoinContext`,
armed by the load's build (INV-9); `ColumnField.path` consults it. No public API, no new code.
→ `api/15` R-FCH-04, AC-FCH-04.

**D-267 — Fetch-plan reads map each tuple straight to its model (0.17.0, 2026-12-04).** D-184's P-B.2 extends to
fetch plans. With no observer installed, a fetch-plan `list` read and every nested child round map each `Tuple`
straight to its model and keep, in per-call state, only the raw and scoped key values the later steps read (child
keys, the D-99 dedupe key, nested keys), instead of a `Loaded` and its `Row` per model. Join-scoped keys are captured
only for rows whose joined model is present. Eligibility is decided once per call. Observer calls (hand-off, select
audit, `CallRecorder`), parent paging, export and the single-row reads keep the retained rows and their cursor values.
`Tuple` values are still read by alias (R-COL-10, D-184 unchanged); models, child order, dedupe including filter-only
to-many joins, key groups with `verifyMissing`, bounds and MQ2601/MQ2603/MQ2604 are unchanged. On Hibernate 7.4 the
fetch-plan benchmark route spends 23% fewer CPU samples per call (17.2 → 13.3) and its ratio to hand-written JPQL
falls from 1.39 to 1.28. No public API, no new `MQnnnn` code, no SQL snapshot change.
→ `api/15` AC-FCH-50.

**D-268 — Grouped counts in the database are not adopted (RFC 0028, 2026-12-06, user decision).** The acceptance
spike (`rfc/0028-spike-results.md`) found the windowed count correct (480/480 parity cases on H2, PostgreSQL 14/17 and
MySQL 8.0/8.4, Hibernate 6.6 and 7.4) but slower than today's client-side count: none of the ten 1M-group comparisons
met the 2× gate (median ms, window vs client-side: H2 418 vs 136, MySQL 8.0 912 vs 305; PostgreSQL 17 146 vs 228,
with the provider count at 88). Replacing `createCountQuery()` failed its 1.10× gate (4/30), and Part B allocated
159–241 MB at 1M groups against a 5 MB limit. Part C found no remaining LEFT join it could prune. Grouped counts stay
as R-EXE-03 states them; D-159 and D-192 are unchanged. The spike also found the H2 defect recorded in D-269.
→ `rfc/0028`, `docs/plan/candidates.md` #1.

**D-269 — Refuse recursive sources read through another source on H2 before 2.3 (fix, 2026-12-06, user
decision).** H2 2.2.224 returns no rows for the following query when the parameter is 1, although the direct
`select * from t` returns 1, 2 and 3:

```sql
with recursive t(n) as (
  select n from (values (1)) v(n) where n = ?
  union all select n + 1 from t where n < 3
)
select n from (select * from t) d
```

Another CTE instead of the derived table also fails; grouping and cycle emulation are unnecessary to reproduce it.
A plain source over `tree(...)` or `recursive(...)`, including a joined grouped source over a walk, is refused with
`MQ4018` before any statement when H2 reports a version below 2.3. The profile uses the provider's existing
database-version report; PostgreSQL and MySQL allow the feature. Older third-party profiles inherit their answer
for `RECURSIVE`. With Hibernate metadata access disabled, set `jakarta.persistence.database-product-version` or
keep metadata access enabled; otherwise Hibernate reports the dialect minimum and may refuse a newer database.
Direct joined-tree reads remain allowed. A grouped count over a recursive source cannot reach Hibernate's
`createCountQuery()`: its recursive checks require the client-side count path. H2 2.3.232 is recommended.
Separately, H2 2.2.224's direct-tree repeatable-read export test
`ac_src_19_export_rechecks_each_page_at_read_committed_and_keeps_a_repeatable_snapshot` raises `MQ2703` after a
concurrent move; its SQL reads the recursive CTE directly, and the same test passes on H2 2.5.252.
→ `api/17` R-SRC-11, AC-SRC-70, `vendor/40` R-VND-21, `vendor/41` §1.

**D-270 — Optimisations are admitted only against a reference path (RFC 0029, 2026-12-07, user decision).** Each
engine path chosen for a call that a plainer path already answers keeps that plainer path as its reference, behind a
per-executor internal switch that only chooses which statements run, after the refusals both paths share. The TCK's
differential suite checks it against the reference over seeded generated data for results, values, failures,
callbacks and the rows read per page, with a per-case assertion that the optimised path ran. Faults are planted from
test code only. A new optimisation also needs a benchmark showing its claimed gain, run back to back against its
reference in one manual CI job (time by a one-sided 99.9% Welch bound, allocation as in D-273); benchmarks are not a
gate. Per PR the suite runs three pinned seeds once per Hibernate line on JDK 21, on H2 and PostgreSQL 17, within 7
minutes per build job; a release tag runs them on every R-QA-08 target. This applies whether or not the optimisation
needs an RFC (R-QA-17, R-REL-16). Rejected: benchmarks as a CI gate (shared runners vary more than the thresholds),
benchmarks on one owner machine (an idle machine is a scheduling constraint; comparing within one job removes it), and
a separate benchmarks module (the unpublished TCK's test scope gives the same isolation). → `delivery/60` §2, §3,
R-QA-12 to R-QA-17, AC-QA-06 to AC-QA-10; `delivery/61` R-REL-14, R-REL-16; `docs/plan/mvp-plan` §40.

**D-271 — A child key skips its join only when the parent's key is that entity's root id (fix, 2026-12-07).**
D-266's row equivalence assumed every bound key is the id of a row of the joined entity that the join would keep.
That holds only when the key's values come from that entity's own read. A parent whose key column is another
column carrying the id (a basic foreign-key copy, or the id read through a join of the parent statement) can bind a
key whose row the join drops: on Hibernate 6.6 an entity `@SQLRestriction` (or a dangling key) hides the row on the
join, while the association id path reads the child's foreign key and returns the children. The child statement
now reads the foreign key without the join only when the parent's key column is the `@Id` attribute of a plain query
root (no join, source, treat or named entity join) over exactly the association's target entity, and the parent
statement reads it at that root; the parent read then applied that entity's restrictions and session filters in the
same session, so the join can drop no bound key. Children of a join plan's nested models, and of a `through` child's
models, take keys the parent statement reads through a join, so they keep the join. Only an integral or `UUID` id
skips it: a text, character or decimal foreign key can match the id with a different value (a case-insensitive or
padding collation, another scale), which the load would read as the child's key and refuse with `MQ2604`. Otherwise the join is made as before D-266. A key bound from outside the engine (a different session-filter value)
is not a case: child keys always come from the parent read of the same call. No public API, no new code.
→ `api/15` R-FCH-04, AC-FCH-04.

**D-272 — Differential tests are M40; the freeze moves to M41 (RFC 0029, 2026-12-07, user decision).** M40 ships in
0.18.0, slices M40.0 to M40.4; the freeze, M41, stays last. The later 0.18.0 RFCs each add their milestone before it.
→ `docs/plan/mvp-plan` §40.

**D-273 — Benchmark allocation is a one-sided bound (RFC 0029 Part D, 2026-12-08, user decision).** The optimised
side passes when its allocation per operation (`gc.alloc.rate.norm`) is ≤ 1.02 × reference.
→ `delivery/61` R-REL-16, `rfc/0029` Part D.

**D-274 — Faster keyset predicates are not adopted (RFC 0030, 2026-12-11, user decision).** The acceptance spike
(`rfc/0030-spike-results.md`) found the bounded and row-value forms return exactly the expansion's rows (1,893 form
reports, 0 mismatches, on H2 2.2/2.5, PostgreSQL 14–17 and MySQL 8.0/8.4, Hibernate 6.6 and 7.4), but the hard claim
set before the run failed: `BOUNDED` on the 50% `after` page of order 2 (`created DESC, id DESC`, `NOT NULL` column,
no explicit precedence) on PostgreSQL 17 ran 1.01× `EXPANSION`, not ≥ 2×. PostgreSQL keeps the `OR created IS NULL`
branch under the default `keyset.null-keys=fail`, so neither form gets an index range there. `ROW_VALUE` met its
1.2× claim nowhere and regressed MySQL order 3 by 3–855×; `BOUNDED` gained nothing on MySQL or H2. The only win was
an order whose leading key carries explicit null precedence (no NULL branch): 187–575× on deep PostgreSQL pages.
Keyset paging keeps the OR-expansion of R-PAG-06 and the bind bound of R-PAG-07 and D-82. A narrower proposal
(the bounded form only when the predicate has no NULL branch, PostgreSQL only, no row-value form) needs its own RFC
with thresholds set before its own run; this spike's data motivates it but is not its evidence.
→ `rfc/0030`, `docs/plan/candidates.md` #3.

**D-275 — Entity joins on a unique non-id key (RFC 0031, 2026-12-12, user decision).** An entity join may pair its
anchors with exactly one unique key of the target instead of its id (`@JoinEntity.On#attribute`,
`EntityJoin.onKey`/`ofKey`, `KeyOn`). The key is found from the provider's present answer
(`ProviderSupport#uniqueKeys`, the Hibernate natural id and boot-metadata constraints), else by reflection over a
single `@Column(unique = true)` or a `@Table` constraint or index over explicitly named columns, matched by effective
table; non-leaf `TABLE_PER_CLASS` targets, `SINGLE_TABLE` subclass `@Table`s and id-rooted paths are refused as
evidence. `Uniqueness { DECLARED, ASSERTED }` is evidence only; `ASSERTED` accepts a key unique only in the database
and shows in inspection. `KeyJoinValidation { CHECK, TRUST }` is required on every key join, with no default, so the
user picks the cost knowingly. Under `CHECK`, bounded flat reads (finite `list` and `stream`, pages without an inline
total, `first`, `one`, `byKeys`, both primary-key-first steps, child loads) carry a per-row guard that applies the
target-side `joinFilter`, and every count, total, grouped
read, unbounded read and export page carries one per-statement duplicate-key check (`count(distinct)` for one column,
a grouped `exists` for a composite key) from a one-row check source, read even on an empty result and before
mapping, dedup or sink delivery; a violation is `MQ2213`; a shape neither form renders is refused (`MQ4014`,
`MQ4015`), never run unchecked. `TRUST` renders the same SQL as an id join, logs one `WARN` per join definition
instance, shows `DECLARED, TRUST (unguarded)` in inspection, and is the user's contract as `@Id` is;
`ModelQueryConfig#trustedKeyAudit(FIRST_USE)` (default `NONE`) scans a trusted key once per factory, join definition
and bound target filter. No `INV-*` changes. Rejected: result inspection (misses non-adjacent and page-split copies),
a first-match join (hides duplicates), a per-row guard on every statement (2.0–23.3× on counts and exports, spike
round 1), `CHECK` as the default (round 3: its cost grows with the target), `Uniqueness.TRUSTED` (conflates evidence
and validation). Spike: four rounds on H2, PostgreSQL 14/17, MySQL 8.0/8.4 and both Hibernate lines
(`rfc/0031-spike-results.md`). → `api/17` R-SRC-23 to R-SRC-28, AC-SRC-71 to AC-SRC-75; `api/13`; `api/15`
R-FCH-04; `engine/20`; `engine/21`; `processor/30` R-PROC-46, R-PROC-48; `reference/90` `MQ1911`, `MQ2213`, `MQ3046`.

**D-276 — A catalog proof removes the key check; its contracts are the caller's (RFC 0031, 2026-12-12, user
decision).** Before the first checked statement for a mapped key (entity and key attributes) in a persistence
factory, the library probes for a unique, non-partial constraint or index on exactly the key columns
(`VendorProfile#keyCatalog`, PostgreSQL and MySQL; `ProviderSupport#physicalKey`, `#withReadSavepoint`; R-VND-34).
The probe runs at the first checked read inside a transaction, on its connection, under a savepoint, outside any
lock; the answer, positive or negative, is kept for the factory's lifetime. A failed probe caches a negative answer
and logs one line (user accepted the recommendation). A cached answer makes no JDBC call; a read outside a
transaction keeps the check and caches nothing. A proved key renders the same SQL as `TRUST`. The proof is a D-270
optimisation: reference the unproven check behind an `EngineSwitches` switch, differential catalogue over the key-join
statements of R-SRC-27's table, benchmark result round 4 (30 of 30 cells within 1.05× of `TRUST`, worst 1.048×;
`KeyJoinJdbcCallsTest` equal calls). Without a proof the check costs within 1.07× through 10,000 target keys,
1.11–1.18× at 100,000, and a row-guarded page up to 1.27×; the docs state this before the user picks a mode. The
caller's contracts, with no introspection: each anchor and its target key column compare with the same type and
collation, with no read transform (a key unique only under the target's collation can pass the statement check and
the proof; the bounded row guard still raises for a duplicate it reaches); a proof follows the relation resolved at
first use (an unqualified table under a later `search_path` or default schema reuses it; a schema-qualified mapping
has no caveat); the relation keeps its enforcing index for the factory's lifetime. Rejected: a probe per statement
keyed by the resolved relation (three round trips a statement, round 3 missed 8 of 30), a catalogue sweep at startup.
→ `api/17` R-SRC-27, AC-SRC-75;
`vendor/40` R-VND-34; `delivery/60` §2.

**D-277 — Key-join integration decisions (RFC 0031, 2026-12-11/12, user decision).** The Spring starter binds
`modelquery.entity-joins.trusted-key-audit` (`@Incubating`) to `trustedKeyAudit`, named to match the other groups'
properties in the milestone spec (R-SPR-08); the portability dry run keeps the setting. Under JTA the trusted-key scan
runs in the caller's global transaction and takes one extra connection for one statement: documented, with no
`jakarta.transaction` dependency. The offline portability check answers each trusted-key scan as clean, runs no
statement and caches nothing, through the not-API `jpa.vendor` seam `TrustedKeyScans.offline` with its own
LayeringRules entry, as `InlineCountFallback` (D-139). AC-SRC-25's list of reads without a `BuiltQuery` gains the
trusted-key scan, whose overload takes a `TrustedKey`. The spike's `HibernateUniqueKeys` reads Hibernate's
`Table.uniqueKeys` field reflectively (`getUniqueKeys()` mutates boot metadata); M41 replaces that read or pins it per
Hibernate line with a test. → `api/16` R-INS-*, AC-SRC-25; `integration/50` R-SPR-08; `vendor/40` R-VND-33.

*Amended by D-389:* the trusted-key audit scans the unfiltered target first and caches a bounded set.

**D-278 — Key joins are M41 in 0.18.0; the freeze moves to M42 (RFC 0031, 2026-12-12, user decision).** M41 ships in
0.18.0 (the release waits for it), slices M41.0 to M41.6 at `opus` / `high`; the freeze, M42, stays last.
→ `docs/plan/mvp-plan` §41.

**D-279 — Preflight the executed key-join statement shapes (RFC 0031, M41.3 review).** For a keyset export, probe
the provider with the cursor predicate that uses the most binds. Walk NULL variants lazily when treat preflight
requires them. Probe primary-key-first export row batches and tails with the same restriction as execution, and
grouped children with their load's key parameter mode. When Hibernate wraps a read, attribute subtype declarations
to its payload query spec. → `api/17` R-SRC-27 and AC-SRC-73, `api/15` AC-FCH-03, `engine/21` R-PAG-26.

**D-280 — MySQL catalog proof follows session name resolution (M41 gate).** Clarifies D-276. For a candidate
permanent unique index, confirm on the read connection that the mapped name resolves to the permanent table.
A session temporary table shadowing a qualified or unqualified mapping at first use keeps `CHECK`, including when
it has its own unique index. MySQL fails the checked statement with `Can't reopen table` (1137) before returning
any rows. → `api/17` AC-SRC-75, `vendor/40` R-VND-34.

**D-281 — Checked key reads require a padding bound (M41 gate).** `EntityJoinRenderer#keyGuardPaddingBinds` returns
an `OptionalInt`. An empty answer raises `MQ4014` before checked SQL for both row guards and statement checks, and
`PortabilityCheck` reports the refusal. Hibernate supplies an explicit zero with IN-list padding disabled.
→ `api/17` R-SRC-27 and AC-SRC-73.

**D-282 — 0.18.0 ships with M40 and M41; the remaining Blaze-review RFCs move to 0.19.0 (2026-12-13, user decision).**
0.18.0 releases the differential tests (M40, D-270), the H2 `MQ4018` fix and key joins (M41, D-275 to D-281).
RFCs 0032 to 0038 (`docs/plan/candidates.md` #2, #4, #5, #7 to #14) keep their order and go to 0.19.0, each through
its own RFC and milestone before the freeze, which stays the last milestone (now M42).
→ `docs/plan/mvp-plan.md`, `CHANGELOG.md`.

**D-283 — Correlated children adopted; `MULTISET` loads and batched correlated values not adopted (RFC 0032,
2026-12-15, user decision).** The acceptance spike (`rfc/0032-spike-results.md`, Hibernate 7.4, PostgreSQL 17,
per-fork means) missed both optimisation claims set before the run. `MULTISET` (a child read as one JSON aggregate in
the parent statement) ran `page_d-local` 2.11× slower than keyed rounds (1.86 → 3.92 ms, allocation +52%) where it
had to be 1.25× faster on the latency leg and at most 1.10× slower locally; PostgreSQL evaluated the aggregate for
every `OFFSET`-skipped row. Batched correlated values ran `full_k` at 0.33× the scalar sub-query (448 → 1,342 ms,
allocation 6.08×) where they had to be 1.3× faster; `page_k` 2.06× slower, MySQL 8.4 0.62×/0.68×. Neither ships, and
with one strategy left the `ChildStrategy` surface (`ChildQuery#strategy`, `MQ1709`, fallbacks) doesn't ship either.
Correlated children (`@Child(correlated = true)`, a generated `CorrelatedChildField` loaded by
`FetchPlan#child(field, plan, correlation[, query])` in two-root keyed rounds on the parent's plain `@Id`, lifted joins
`LEFT`, a required `maxPerParent(n)` or `unbounded()`) are adopted subject to the `CORRELATED_CHILD` equivalence matrix
(50 `S` and 3 `M` seeds on both lines × H2 2.2/2.5, PostgreSQL 14/17, MySQL 8.0.31/8.4). A narrower `MULTISET` RFC
may follow for routes with several sibling or nested collections, with its own claim set before the run and a
native-Linux latency leg at 1 ms and 5 ms. Ids R-FCH-22/23/24, R-COL-42, R-VND-35, R-PRF-12, `MQ1709`, `MQ1710` and
`MQ2610` stay unassigned. *Amended by D-341:* `firstPerParent(n)` also meets the
required bound.
→ `rfc/0032-correlated-children-and-child-strategies.md`; `api/15` R-FCH-25 at acceptance.

**D-284 — Correlated children are M42 in 0.19.0; the freeze moves to M43 (RFC 0032, 2026-12-15, user decision).**
RFC 0032 is accepted for Part B: its equivalence matrix passed (`CORRELATED_CHILD`, 50 `S` and 3 `M` seeds on
Hibernate 6.6 and 7.4 × H2 2.2/2.5, PostgreSQL 14–17, MySQL 8.0.31/8.4; 880 seed runs of 80 cases, no mismatch).
M42 ships in 0.19.0 with RFC 0033's milestone, slices M42.0 to M42.4 (M42.1 to M42.3 at `opus` / `high`, docs at
`sonnet` / `medium`); the freeze, M43, stays last.
→ `docs/plan/mvp-plan.md` §42, `delivery/62`.

**D-285 — A correlated child is named only with its child query (RFC 0032, 2026-12-15, user decision).** Amends
R-FCH-25 / RFC 0032 Part B: the correlated overload without a customizer,
`FetchPlan#child(CorrelatedChildField, FetchPlan, correlation)`, is not shipped because a correlated child needs
`maxPerParent(n)` or `unbounded()`, and that form could only ever be refused with `MQ1711`. Only
`child(field, plan, correlation, UnaryOperator<ChildQuery<C>>)` ships, so the bound is written in the call.
*Amended by D-341:* `firstPerParent(n)` also meets the required bound.
→ `api/15` R-FCH-25.

**D-286 — Correlated-child execution details settled at the build (RFC 0032, M42.2).** Adds to R-FCH-25. (1) The scan
for a correlated child's lift in the child's own query, its join filters and its nested plans leaves a nested
correlated child's correlation alone: every correlated load checks its own correlation's lifts when its plan names
it, so a correlated grandchild is not refused with `MQ1711`. The treat scan still reads every correlation. (2) A
correlation that reads a to-many join of the child renders inside a semi-join on the child's root, in the rounds and
in the reference alike, so it matches an element independently of the child's filters through the same path and
never repeats a child row per parent. (3) The statement-shape rows of AC-FCH-57 are unit tests over H2 in the JPA
module, since `core` has no Criteria provider (INV-7); the TCK runs the Tier 1 vendor rows.
→ `api/15` R-FCH-25, AC-FCH-57.

**D-287 — How the select audit and inspection see a correlated child (RFC 0032, M42.3).** Adds to R-FCH-25 and
R-INS-06. (1) A generated `CorrelatedChildField` stays out of the model's field index, so the select audit finds the
root model's correlated children by the generated class's `CorrelatedChildField` constants: a loaded one is selected
and its rows handed off as a keyed child's, an unloaded one read fails as an unloaded `@Child` does. (2)
`assertThatQuery(q).child(field)` takes a `CorrelatedChildField` too (`@Incubating`), asserting the child query as for
a keyed child, and `ChildQueryAssert#hasCorrelation(ConditionMatcher...)` (`@Incubating`) asserts the correlation as
a multiset, each lift matched with `outer(col)`; a keyed or `through` child has none. It reads `ChildLoad#correlation`,
an `@EngineFacing` read added to D-104's. (3) A treated node read in a correlation is a `CHILD` site, which the engine
refuses whatever the renderer answers (R-COL-35's child statements), so it is `MQ4016` before the parent's statement
on every provider; nothing about it is measured per minor.
→ `api/15` R-FCH-25, AC-FCH-56; `api/16` R-INS-06, AC-INS-07, AC-INS-20.

**D-288 — A correlated child's correlation reads no `QueryParam`, and its child is keyed and ungrouped at runtime
(RFC 0032, M42 gate).** Amends R-FCH-25. `FetchPlan#child` refuses, with `MQ1711` at the plan build (D-138): (1) a
correlation that reads a `QueryParam` anywhere, its sub-selects included, because the correlation reads no
`QueryParam`: a parent call's bindings don't reach the child's statement (as D-198 already rules for a lifted
`joinFilter`) and a parameter in the correlation is not a supported shape. A param the child
query's own builder binds is refused too: the correlation is the parent's side of the match, and a child-bound param
there is not a supported shape. (2) A child query with no primary key, or a grouped one, whatever the processor
checked (`MQ3409`), because the per-parent dedupe keys rows by the primary key and the two-root statement groups by
the child's keys alone; a hand-written `CorrelatedChildField` reaches this. The `MQ1711` for a lift crossing a join
whose bound `joinFilter` reads a `QueryParam` is raised at the parent query's `build()` (or `withFetch`), still before
its statement, and it covers any join with a bound `joinFilter`, not only a `@Join`.
→ `api/15` R-FCH-25, AC-FCH-56; `reference/90` `MQ1711`.

**D-289 — 0.19.0 ships RFC 0032 and RFC 0033; RFCs 0034 to 0038 move to 0.20.0 (2026-12-15, user decision).**
Amends D-282. 0.19.0 releases correlated children (M42, D-283) and RFC 0033 (more window functions, and a
loaded-child check for the select audit, from an adopter's shared builder that reads an unloaded `@Child`), once
RFC 0033's milestone is verified. RFCs 0034 to 0038 (`docs/plan/candidates.md` #4, #8 to #14) keep their order and go
to 0.20.0, each through its own RFC and milestone before the freeze, which stays the last milestone.
→ `rfc/0033`.

**D-290 — More window functions and a loaded-child check adopted (RFC 0033, 2026-12-16, user decision).** After two
architect reviews and the acceptance spike (`rfc/0033-spike-results.md`). `@Window` gains `NTILE`, `PERCENT_RANK`,
`CUME_DIST`, `NTH_VALUE` and `LAG`/`LEAD` offsets and fallbacks as closed typed descriptors: the integer terms are
`Integer` Criteria literals, the fallback is part of the field's identity, name and read fields, a member written where
its function takes none is refused, and `withFallback(C)` refuses outside the literal grammar. Three changes from the
spike: (1) converter refusals split: a statically visible mapping (`@Convert` honouring `attributeName` scoping and
`disableConversion`, enumerated, temporal) is refused at compile time (`MQ3032`) and in `withFallback(C)`, and an
auto-applied converter, knowable only from the provider, is refused at rendering through `OperandBinder.converts`
(after `typesBy`, R-VND-24) with `MQ1508`; (2) a `fallback` term is refused when the argument or the fallback converts,
or their enumerated or temporal mappings differ, statically (`MQ3032`, `withFallback(SelectField)` throws) and at
rendering (`MQ1508`), and a window expression is never a fallback (relaxing to equal converters stays open as a later
compatible change); (3) Hibernate 6.6 has no `ntile` descriptor, so the Hibernate provider's function contributor
registers a private `mq_ntile` rendering `ntile` with a `Long` result (implementation note, no API change).
`SelectSet#loaded(ChildProperty<M>)` answers "the plan fills this child" from marks only the executor applies through a
marked `RowSelection`, keyed on the child's name, interned on the plan and outside equality; the generated subtype
adapter forwards them, and a row that can't answer throws rather than says `false`; in `afterMap` and a finisher the
child is not yet filled. The ignore list gains `Model#property`, matched at read time and additive to frame rules, under
D-240. M43's coverage slice adds database tests for `Integer`, `Long` and `Boolean` literal fallbacks (the spike ran
`BigDecimal` and `String` only).
→ `rfc/0033`; `processor/30` R-PROC-36; `api/17` R-SRC-04; `api/10`; `api/15`; `api/16` R-INS-20.

**D-291 — RFC 0033 is M43 in 0.19.0; the freeze moves to M44 (2026-12-16, user decision).** M43 ships in 0.19.0 with
M42 (D-284), slices M43.0 to M43.5 (M43.3 at `opus` / `high`, the rest at `sonnet` / `medium`). 0.19.0 is released once
M43 is verified; the freeze, M44, stays last.
→ `docs/plan/mvp-plan.md` §43, `delivery/62`.

**D-292 — Bound the marked selection memo to one entry per plan (RFC 0033, 2026-12-16).** As in R-COL-22, keep
one immutable entry, published through a volatile field. On a marked row its owner is the plan's `LoadMarks`.
Hold the source set weakly and compare the referent by identity because the bits index that set's field order.
Keep the mask and subset strongly. A marked subset can itself become the source for another plan, so a strong
source would retain a chain of earlier selections. Neither shared sentinel (`NONE`, `UNKNOWN`) caches sets.
`RowSelection.withPlan` shares the alias maps, and scoped marks follow the table's full model property path.
→ D-290, `api/10` R-COL-22.

**D-293 — Extended windows require explicit provider support (RFC 0033, 2026-12-16, user decision).**
A provider compiled against the original `SourceRenderer#window` can still read the argument and order while
silently dropping an offset or fallback. Keep that hook for the original functions, including `LAG` and `LEAD`
at offset one without a fallback. Route the four new functions and all other `LAG` and `LEAD` forms through
`@Incubating SourceRenderer#extendedWindow` in both a source CTE and a direct expression. Its default raises
`MQ4014` before SQL. Hibernate implements both hooks. The vendor's `SourceFeature.WINDOW` check stays separate
and comes first (`MQ4015`). This amends RFC 0033 Part A's single-hook contract.
→ D-290, `api/17` R-SRC-04, R-SRC-11, AC-SRC-05, `vendor/40` R-VND-21, `delivery/61` R-REL-07.

**D-294 — Load marks belong to the join property (RFC 0033, 2026-12-16, user decision).** Two properties can
share a SQL join and still load different children. Resolve named scopes by property path. For an unnamed scope,
compare only unnamed joins with the same join key. Equal nested marks can share. Compare the set of ambiguous
scopes independently of owner order and diagnostic text. Different marks, including
`NONE` against a load, make the scope ambiguous. Preserve that ambiguity through deeper scopes. The executor
can still fill each property from its own plan, so defer `MQ1703` until `loaded` checks the marks directly or through
the child overload of `orEmpty` (D-310). Name both
properties and recommend distinct aliases or property paths.
→ D-290, `api/10` R-COL-22, `api/16` R-INS-18, AC-INS-28.

**D-295 — Seal the child property interface (RFC 0033, 2026-12-16, user decision).** Permit only `ChildField`,
`CorrelatedChildField`, `ValueChildField` and `MapChildField` as direct subinterfaces of `ChildProperty`. Each
stays `non-sealed` for generated, engine and hand-written implementations. This rejects lambdas and direct
implementations at compile time. A new child kind requires changing the permits list.
→ D-290, `api/10` R-COL-22, `processor/31` R-GEN-29, AC-GEN-52.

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
→ RFC 0034 A–C, R-COL-40, AC-COL-61, AC-COL-74, AC-SRC-07, AC-SRC-77..81.

**D-297 — RFC 0034 is M44 in 0.20.0 and the freeze moves to M45 (2026-12-16, user decision).**
M44.3 runs at `opus` / `high` for the count path and keyset expectations. The other implementation slices use
`sonnet` / `medium`. The freeze stays last.
→ `docs/plan/mvp-plan.md` §44, `delivery/62`.

**D-298 — Reach nullable primary keys before refusing them (RFC 0034).**
On `main`, an entity with nullable `Integer k`, `PrimaryKey.of(k)`, `k.asc()`, `.keyset()`, rows `[1, 2, NULL]`
and page size one can finish early on PostgreSQL. `Keyset.java:104–118,134–138,554–567` exempts keys from the
NULL branch before the executor can validate them. In both directions on every provider, keyset pages and exports
keep that branch for every possibly nullable ordered or appended key component. Reserve the fast path for proven
non-null components. Validate every row including look-ahead. Implicit default-fail validation precedes identity
extraction so H2 and MySQL also raise `MQ2202` where they gave `MQ2201` (`Keyset.java:345–357`,
`DefaultModelQueryExecutor.java:2033–2079,4444–4515`). This source-independent fix ships separately on `main`
before M44 and carries the amendments to D-30, D-35 and R-PRF-09.
D-306 checks every statement for RIGHT or FULL joins, including joins hidden from JPA.
The write key loop (D-63) also keeps the branch and refuses a NULL key with `MQ2201` before writing that round.
→ INV-4/5/6, R-PAG-03/05/22, AC-PAG-04/07/17/34/35, AC-SRC-03.

**D-299 — Stream separate grouped counts over chained sources on every provider (RFC 0034).**
Hibernate 6.6 loses `cte0` counting a grouped outer query over a plain chain. With or without checks, share B.2's
client-side route with the warning guard. Close the validated stream, preserving key-join and recursion checks,
carrier removal and zero-group totals (`DefaultModelQueryExecutor.java:1371–1407,5568–5578,5691–5711`).
M44 amends R-EXE-15 to admit the proven plain-chain inline window despite the separate count route.
→ AC-SRC-77, R-EXE-03/15, D-192.

**D-300 — Explicit NULL precedence preserves non-null cursor identity (RFC 0034).**
`NULLS FIRST` and `NULLS LAST` order nullable sort values. A NULL primary key still raises `MQ2201` in keyset
reads and exports, even with the null-keys option (`Keys.java:48–69`). Require full traversal only for non-null
identities. Nullable cursor identity would need its own RFC.
→ AC-SRC-80, R-PAG-18, D-143, R-REL-14.

**D-301 — Primary-key-first raises `MQ2201` only when the key step reads NULL (RFC 0034).**
With `NULLS FIRST` and `whenOffsetAbove(0)`, offset zero remains ordinary content under the strict
`offset > threshold` test. Later key steps can miss that NULL entirely (`PrimaryKeyFirst.java:19–24`,
`DefaultModelQueryExecutor.java:3833–3843,4009–4014,4047`).
→ AC-SRC-80, R-PAG-07, AC-PAG-04.

**D-302 — Test inherited computed group keys and reject direct computed primary keys (RFC 0034).**
M44 clarifies R-SRC-02/16. Runtime nullability checking applies to a mapped group-key column inherited from an
inner computed projection (`SourceModelChecks.java:79–85`). Use that two-source fixture for AC-SRC-80.
Direct `@Computed @PrimaryKey` stays a negative processor test (`MQ3019`,
`ModelValidator.java:1327–1330,1506–1509`).
→ R-PROC-21/35/40, AC-DIAG-08, AC-PROC-31.

**D-303 — Refuse checked tree reads on H2 before 2.3 (RFC 0034).**
On 2.2.224 step 4 silently lost rows 2, 4 and 5 inside one statement at both READ COMMITTED and REPEATABLE READ.
Gate `tree(...)`, including joined trees, before SQL with `MQ4019` through version-keyed
`SourceFeature.CHECKED_TREE_READ`. Unknown H2 versions answer false. Custom profiles inherit their `RECURSIVE`
answer. Keep the existing `MQ4018` gate for recursive derived reads.
M44.2 amends R-SRC-11 and AC-SRC-70 so direct joined `recursive(...)` walks remain allowed on H2 before 2.3
while direct joined `tree(...)` reads raise `MQ4019`.
→ D-269, R-SRC-11, R-SRC-15, AC-SRC-19, AC-SRC-70, INV-6.

**D-304 — Correct the H2 2.2 reference SQL and test discovery (RFC 0034).**
The AC-SRC-28 oracle failed where the library succeeded. On 2.2 explicitly alias the reference projections
`branch` and `label` and omit the CTE column list. Exclude both `DifferentialDatabasesTest.ac_qa_08_create_failure_*`
methods and `KeyJoinProofTest.ac_src_75_partial_expression_*` at discovery on the H2-only leg. Keep container coverage.
→ RFC 0034 B.3, R-QA-08/09.

**D-305 — Ship `MQ1514` as a breaking change (RFC 0034).**
Use a `!` commit and list the 146 previously successful JDBC matches by operation in the breaking section of the
release notes, plus both wrong results. On Hibernate 7.4 with MySQL 8.0.31 and 8.4.13, integer division by an
unchecked `String` param returned 0 instead of 0.5.
→ R-REL-08, R-COL-40, `rfc/0034-spike-results.md` step 1.

**D-306 — Check provider-only joins before trusting a keyset id (D-298).**
A RIGHT entity join added by a customizer or a filter can leave both a root id and an INNER sibling's id
NULL. JPA can omit the join from `From#getJoins()`, and an entity join's parent path can end before the root.
For each keyset statement with a qualifying id, check all roots, joins and fetches and ask the provider about
hidden joins (R-VND-36). Any RIGHT or FULL join rules out proof for the entire statement. Repeat the check on
each export page and write round. If provider support is absent or uncertain, retain the NULL branch when
`JoinContext#hasCustomCriteria()` reports a customizer or custom predicate, including `Filters.add`. Hibernate
checks the SQM tree on both lines, so a plain customizer preserves the existing id seek SQL.
→ INV-4/5/7, R-VND-36, R-PAG-05, AC-PAG-34/35.

**D-307 — Stream grouped counts over any source root (RFC 0034, M44.4).**
Seed 29 of the source catalogue exposed the single-CTE case. Hibernate 6.6 loses `cte0` in the count copy on H2
and PostgreSQL. On H2, 7.4 reports `Can't emulate lateral join for query spec with group by clause` over a grouped
inner. Extend D-299's validated stream to every source root. Only a plain chain retains the proven inline window.
We accept losing the in-database count of groups over a single source on PostgreSQL with Hibernate 7.4.
→ R-EXE-03/15, AC-SRC-77.

**D-308 — Run the source catalogue on PRs (RFC 0034 B.4, M44.4).**
On JDK 21 with Hibernate 6.6.58.Final, H2 and PostgreSQL 17, the pinned differential step took 248.59 seconds
without the source test and 228.84 seconds with it. The latter left 191.16 seconds of the 420-second budget.
The source class took 3.671 seconds in Surefire. The difference between wall times includes run-to-run variation.
Keep the existing `*Differential*Test` selection for PR and rotating seeds. The source oracle needs no switch.
→ R-QA-12/16, AC-QA-07, AC-QA-11.

**D-309 — One-model UNION requires projection equivalence (M44 gate).**
Each branch binds its own params. For one key, labels `A` and `B` survive a distinct union as two rows.
A keyset cursor after the first would skip the second. The same loss occurs when two branches append different
literal suffixes to the same column. Compare projected field definitions in order, including the operands of
each expression, through every inner source. Equal definitions alone cannot prove equal rows. A projected
`Expr.function` such as `random` can evaluate independently in each branch. Require deterministic expressions
throughout, including CASE conditions. Equal concatenations of a column and a literal qualify.
Exclude a projected param anywhere in the branch or its inner sources, even for equal bindings.
Grouped and windowed inputs also depend on the rows each branch sees.
Keep the shortcut for filter-only bindings with identical projections and keep disjoint discriminator keys
independent of it. An ungrouped source inherits the result. Grouping establishes its own key.

| Read over a non-unique result | Refusal before SQL |
|---|---|
| `keyset()`, `primaryKeyFirst(...)` | `MQ1901` |
| Keyed export, `byKeys`, `one(q, key)`, fetch plans that fill children | `MQ2212` |
| `joinSource` | `MQ1910` |

→ R-SRC-06/09/16/21, AC-SRC-81, INV-4/5.

**D-310 — `SelectSet#orEmpty` is a guard, not an audit exemption (RFC 0035, 2026-12-17, user decision).**
`SelectSet<M>` gains three `@Incubating` overloads, `orEmpty(ChildProperty<M>, Supplier<V>)`,
`orEmpty(JoinField<M, N>, Supplier<Optional<N>>)` and `orEmpty(SelectField<M, V>, Supplier<V>)`. Each calls the
accessor at most once, only when the set says the part is filled, and otherwise returns the part's empty value. The
select audit (RFC 0026) never sees an unselected read through it, so `model-query-select-audit` does not change and
no ignore rule is added. A column's selected `NULL` and an unselected column both return empty; `contains` still
tells them apart. A generated reader class per model and guarded getters on the constants were rejected.
→ `api/11` R-QRY-18, AC-QRY-17..19, `api/16` AC-INS-30.

**D-311 — `orEmpty` on a `@Join` tests its re-rooted presence key in the set (RFC 0035).**
The key is `join.table().presenceKey()`, each column re-rooted under `join.table()` for `join.model()` (as the
processor builds the parent's nested columns). The join is filled when the set contains every re-rooted column: the
select audit's rule (R-INS-18) on the set instead of the row, which agrees since `SELECTED_FIELDS` holds every joined
column constant (R-GEN-29). A `JoinField` whose table has no presence key throws `IllegalArgumentException`.
→ `api/11` R-QRY-18, AC-QRY-18.

**D-312 — A value child says whether it is a `Set` (RFC 0035).**
`ValueChildField` gains `@EngineFacing default boolean isSet()` returning `false`; the processor overrides it for a
`Set<E>` field so `orEmpty` returns `Set.of()` rather than `List.of()`. Unloaded children's empties are `List.of()`
or `Optional.empty()` (keyed and correlated, by `isToMany()`), `Set.of()` or `List.of()` (value) and `Map.of()` (map),
the values the mapper assigns. A `Q` class from an older processor answers `false` until regenerated.
→ `processor/31` R-GEN-26, `api/11` AC-QRY-17.

**D-313 — RFC 0035 is M45 in 0.20.0 and the freeze moves to M46 (2026-12-17, user decision).**
Both slices run at `sonnet` / `medium`; an `architect-review` at the gate covers the `SelectSet` signatures and the
`isSet()` seam. 0.20.0 ships M44 and M45. The freeze stays last.
→ `docs/plan/mvp-plan.md` §45, `delivery/62`.

**D-314 — M45 verification scope (2026-12-17, M45 gate).**
AC-QRY-17..19 run against every Tier-1 target on both Hibernate lines. AC-INS-30 runs under the select-audit
agent against H2 on both lines, following AC-INS-18. The agent criterion verifies accessor observation.
Database-specific selection and join-presence behaviour stays covered by the Tier-1 TCK.
→ R-QA-08, AC-QA-02, AC-INS-30, D-310, D-311.

**D-315 — Candidate #11 (join elimination beyond counts) is closed without an RFC (2026-12-18).**
An ordinary to-one join is created only when a selected column, order, group key or filter reads it. Two statements
still carry one nothing in them reads: the ordinary count (R-EXE-05) and the primary-key-first key step (R-QRY-09),
which resolve every model column for their joins. Both keep an unread to-one `LEFT` join in the Criteria statement,
and Hibernate 6.6 and 7.4 omit it from the SQL on H2, PostgreSQL and MySQL. The library relies on that, and AC-EXE-31
pins it, so a provider that ever renders the join fails the test. If one does, the fix is a library-side drop under
RFC 0028 Part C's proof rule (`rfc/0028-grouped-counts-in-the-database.md`), not an RFC. An `INNER` to-one join stays
in the count, since it can change the rows. Entity joins stay rendered on purpose (R-SRC-24, D-193).
→ R-EXE-05, R-QRY-09, AC-EXE-31.

**D-316 — RFC 0037 scope: Specifications and request-parameter filters (2026-12-18, user decision).**
Part A adapts a Spring Data `Specification<E>` (and Spring Data 4.0's `PredicateSpecification<E>`) to a `Filters`
term in `model-query-spring-data`. Part B binds request parameters to filters by model field name over a
`FieldIndex.only(...)` allow-list. No repository overload takes a Specification.
→ `rfc/0037`, `integration/50`.

**D-317 — A Specification is wrapped in an id-correlated `EXISTS` by default (RFC 0037, 2026-12-18, user decision).**
Every Specification renders as `EXISTS (select 1 from E e2 where e2.id = root.id and spec(e2))`: zero wrong results in
870 spike cells, against 78 for rendering it on the root. An explicit `direct(spec)` renders on the root unchecked, the
caller's risk as for `Filters.add` (D-24). The wrap needs one `@EngineFacing` core hook,
`JoinContext#wrap(Root<E>, Function<Root<E>, Predicate>)`. Fetches are refused, also under a `treat`; a `null`
predicate stays `MQ1305`; a non-root resolution or a source-rooted query is refused; the `CriteriaQuery` argument is
`null`, so `distinct` and `subquery` inside a Specification throw `NullPointerException` (documented).
→ `rfc/0037` Part A, INV-5, `engine/20` R-EXE-16, D-181.

**D-318 — Request filters use bracket operators and bind the Java type (RFC 0037, 2026-12-18, user decision).**
`total[gte]=10`, not `total.gte` (which collides with dotted names). `page`, `size` and `sort` are reserved, so the
binding coexists with a `Pageable` argument. A value converts to the field's Java type; a JPA-converted column needs a
converter for that type.
→ `rfc/0037` Part B, `api/10` R-COL-24.

*Amended by D-374:* an exposed filter with a reserved name makes every `bind` throw `MQ1324`.

**D-319 — A wrapped term is two-valued and stays out of `exists` (RFC 0037, 2026-12-18, user decision).**
`Filters.not` over a wrapped term is `NOT EXISTS` and keeps a row whose condition is UNKNOWN, unlike R-FLT-05's plain
`NOT`; `Specification.not` inside the wrap keeps SQL `NOT` and drops it, as Spring Data does. A wrapped term inside
`Filters.exists` or a correlated child's correlation is refused with `MQ1316` (moving it out gives the same rows).
Joins inside one composed Specification keep their inner-join semantics; the wrap isolates separate `Filters` terms.
→ `rfc/0037` R-SPR-20, R-FLT-32, `api/12` R-FLT-05, R-FLT-11.

**D-320 — Request binding is a plain helper in `model-query-jpa` (RFC 0037, 2026-12-18, user decision).**
`RequestFilters.over(FieldIndex, ValueConverter).bind(params)` returns a fragment for `Filters.apply`; Spring's
`SpringFilters.request(index, ConversionService)` adapts it. No `HandlerMethodArgumentResolver` or annotation, so
`model-query-spring-data` needs no `spring-web`. Not in core: request parsing is not query definition. INV-8 holds.
→ `rfc/0037` R-FLT-30, R-FLT-31, R-SPR-23.

**D-321 — Request errors are `ModelQueryDefinitionException` codes `MQ1318`..`MQ1321` (RFC 0037, 2026-12-18, user decision).**
No new exception type: R-ERR-05 seals `ModelQueryException` over its three subclasses. `RequestFilters.requestErrors()`
lists the four codes for a controller advice to map to HTTP 400.
→ `rfc/0037` R-FLT-31, `reference/90`.

**D-322 — The Specification wrap lives in core as `Filters.isolated` (RFC 0037, 2026-12-18, user decision; widens D-317).**
`JoinContext#wrap(TableField<E, E>, BiFunction<Root<E>, CriteriaBuilder, Predicate>)` owns `MQ1316` and `MQ1317`,
correlates by entity equality (R-EXE-16's idiom), walks treated branches through `TreatRenderer#treatedBranches`
(implemented by `model-query-hibernate`), and records the entities it reads so a bulk write runs key-first on MySQL
(R-WRT-11). `@Incubating Filters#isolated(label, root, condition)` exposes it with a plain `EntityManager` (INV-8);
`SpringFilters.spec` delegates to it. D-18 and D-24 are amended: `JoinContext`'s public surface grows by `wrap`.
→ `rfc/0037` R-SPR-19, R-SPR-20, R-FLT-32, D-18, D-24.

**D-323 — RFC 0037 is M46 in 0.21.0 and the freeze moves to M47 (2026-12-18, user decision).**
M46.1 (the core wrap) runs at `opus` / `high`; M46.2 to M46.4 at `sonnet` / `medium`; an `architect-review` at the
gate covers the public API, the `@EngineFacing` hook and paging correctness.
→ `docs/plan/mvp-plan.md` §46, `delivery/62`.

**D-324 — Direct filters share the root identity check with isolated filters (RFC 0037).**
The engine-facing `JoinContext.ownRoot(TableField<E, E>)` exposes only the validated root. Correlation, render-site
and fetch checks remain specific to `wrap`. The unlabelled adapter uses the engine-facing `TableField.describe()`
after `spring-specification:` to distinguish roots without relying on generated lambda names.
→ `integration/50` R-SPR-19, R-SPR-21, R-SPR-22.

**D-325 — Filtered aggregates distinguish isolated calls (RFC 0037).**
Inspection compares `CUSTOM` terms by label (R-INS-04). Two different predicates can share that label, including
two `SpringFilters.spec` calls on one root. Deduplicating them can return the wrong count or hide a forbidden
term. Give each `Filters.isolated` call a token that copies retain. Aggregate equality and hashing include the
tokens in tree order, keeping ordinary custom positions and descending into sub-selects. Calling `isolated` twice
with the same callback still creates two tokens. Reuse a recorded field to share a selection.
For `having` inspection, compare and hash both aggregate operands structurally, including the inner aggregate
of `Agg.round`. The recorded filter tree retains custom labels but excludes the tokens from this comparison.
→ `api/13` R-AGG-01, R-AGG-17, AC-AGG-22.

**D-326 — A wrapped Criteria treat in an update or delete is a treated write (RFC 0037).**
The callback builds its own Criteria tree, outside the declared column scan. Refuse a detected treat with
`MQ4016` during rendering, before route choice or SQL (D-154). Carry the write restriction into nested
`SubSelect` filters, probes, key selects and entity loads. Hibernate registers a treat of an implicit
association as a reusable path. A Criteria subquery built by the callback has its own root outside the
wrapper. Check both the wrapper's paths and the returned predicate's subqueries. For an isolated write
filter, refuse with `MQ4016` if Hibernate cannot inspect the predicate. A join or subquery alone is allowed.
Without the Hibernate renderer the raw treat goes undetected. Reads, insert-select sources and non-isolated
filters keep their existing rules.
→ `api/14` R-WRT-11, `vendor/40` R-VND-26, AC-VND-20, `integration/50` R-SPR-20.

**D-327 — RFC 0038 module: `model-query-graphql` on graphql-java only (2026-12-18, user decision).**
A new module depending on `model-query-jpa` (public types) and `com.graphql-java:graphql-java` 26.x only; no module
depends on it; it imports neither `org.springframework` nor `org.hibernate`. Spring for GraphQL runs its `DataFetcher`s
unchanged (spike: Spring for GraphQL 2.1.1), so no Spring glue ships (INV-8). SDL generation from models is out of
scope.
→ `rfc/0038`, `SPEC.md` INV-7, `delivery/61`, `integration/51` R-GQL-09, R-GQL-10.

**D-328 — Schema-first mapping with a startup check (RFC 0038, 2026-12-18, user decision).**
*D-339 supersedes registration by field name.*
One immutable `GraphQlModel` per hand-written SDL object type, over the model's `FieldIndex`, with `child` and `scalar`
mappings. `check(schema)` throws one `MQ4020` listing every missing field, scalar type mismatch, non-null object over
an `Optional` `@Join`, list over a non-child and non-list over a child (8 of 13 spike mismatches). Column nullability
is not checked: the `FieldIndex` does not carry it; graphql-java's request-time non-null error names such a field.
→ `integration/51` R-GQL-03, R-GQL-11.

**D-329 — Selection rules (RFC 0038, 2026-12-18, user decision).**
*D-340 supersedes replacement of the application fetch plan.* Root `where`, order, grouping, locking and source stay.
Nested `@Join` objects resolve as dotted paths, children recursively; aliases and repeated child selections merge; a
nested `@Join` selected only for `__typename` selects its presence key. A child field with arguments (per-parent
paging) is `MQ1323` before any statement. *Amended by D-344:* `first: Int` on a child list field is the per-parent cap.
→ `integration/51` R-GQL-01, R-GQL-02, `api/15` R-FCH-02.

**D-330 — Row cursors are a `KeysetSpec` option (RFC 0038, 2026-12-18, user decision).**
`KeysetSpec#withRowCursors()` makes the keyset page encode every returned row's cursor through the existing codec and
fingerprint, before mapping, exposed as `KeysetSlice#cursors()` (empty unless asked). No executor method is added, so
every route to a keyset page has them. Cursor `i` positions as the end cursor of a page ending at row `i`.
→ `engine/21` R-PAG-16, R-PAG-28.

**D-331 — Relay arguments and flags (RFC 0038, 2026-12-18, user decision).**
Exactly one of `first` and `last`, in 1..`maxSize`, with `after` only beside `first` and `before` only beside `last`,
else `MQ1322`; cursors keep `MQ2208`/`MQ2209`. The requested direction's flag is the engine's; the opposite flag is
always `false` (permitted by the Relay specification), because R-PAG-21's `after → hasPrevious` claimed a page before
the first edge. A deleted boundary row keeps its keyset position. `totalCount` runs `count` only when selected; row
cursors are encoded only when `edges { cursor }` is selected.

**Superseded by D-337** for row cursor encoding. Selecting either page end also requests row cursors.
→ `integration/51` R-GQL-04..07.

**D-332 — Typed `where` through `RequestFilters#bindValues` (RFC 0038, 2026-12-18, user decision).**
Amends the scope choice "through `RequestFilters`": GraphQL input binds as already-typed values with the same
allow-list, operators and `MQ1318`..`MQ1321` codes as `bind`, plus `and`/`or`/`not` groups, all inside one
`Filters.apply` group; no comma splitting. Flattening to `bind`'s strings split `"a,b"` (999 rows instead of 1) in the
spike. Depth over 8 or more than 64 terms is `MQ1319`; inexact numeric conversion is `MQ1320`.
→ `api/12` R-FLT-33.

**D-333 — GraphQL errors carry the `MQ` code (RFC 0038, 2026-12-18, user decision).**
`ModelQueryGraphQlErrors.handler()` (a `DataFetcherExceptionHandler`) and `toError(...)` (for a Spring for GraphQL
resolver) put the code in `extensions.code`. Request codes (`RequestFilters.requestErrors()`, `MQ1322`, `MQ1323`,
`MQ2208`, `MQ2209`) are `BAD_REQUEST` with their message; any other code is `INTERNAL_ERROR` without its message.
→ `integration/51` R-GQL-08.

**D-334 — RFC 0038 is M47 in 0.21.0 and the freeze moves to M48 (2026-12-18, user decision).**
0.21.0 is held and ships M46 and M47 together. M47.1 runs at `opus` / `high`; M47.2 and M47.3 at `sonnet` / `high`;
M47.4 at `sonnet` / `medium`; an `architect-review` at the gate covers the module boundary, the `@Incubating` surface
and row-cursor positioning.
→ `docs/plan/mvp-plan.md` §47, `delivery/62`.

**D-335 — Model join presence lookup for schema-first adapters (2026-12-18, user decision).**
`FieldIndex.presenceKey(String)` returns the complete re-rooted presence key of an exposed model join, derived from
selectable columns and explicit join registrations independently of generated select sets. Narrowing retains presence
metadata only for exposed joins, without making hidden keys selectable by name. Model joins have nullable object
semantics under R-PROC-08, including hand-built mappings opting into that contract. GraphQL therefore needs neither
model-class reflection nor a join descriptor. An unavailable presence key makes the object unmappable.
→ R-COL-15/23/24, R-GEN-33, R-GQL-01..03, D-38, D-121, D-213, D-329.

**D-336 — A cursorless last keyset page (2026-12-18, user decision).**
`KeysetSpec.last(size)` uses the reversed read of `before` without a boundary. Keeping the application order
unchanged preserves the forward fingerprint for both navigation and row cursors. Only the look-ahead can indicate
a previous page and there is no next page.
→ R-PAG-16, R-PAG-19..21, R-PAG-28..29, R-GQL-04.

**D-337 — Relay page ends use row cursors (2026-12-18, user decision).**
A page can have two ends even when neither navigation flag is true. Request row cursors for either selected
page end or a selected edge cursor. This preserves the keyset navigation contract without a separate boundary API.
→ R-PAG-21, R-PAG-28, R-GQL-05, D-330, D-331.

**D-338 — Generated nested join paths and presence ownership (2026-12-18, user decision).**
A generated model join exposes its complete model-relative property path, including an entity-join root below
another model join. A keyless entity or source root with the same path as the model join it is registered within
contributes selectable columns to that object and inherits its enclosing presence lookup. It creates no separate
object at that path. Incompatible join definitions remain errors. Narrowing preserves only reachable presence
metadata. SQL join identity, scoped row mapping and cursor identity remain unchanged.
→ R-COL-15/23/24, R-GEN-33/43, R-QRY-14, R-GQL-01..03, R-PAG-19, D-196, D-213, D-216, D-227, D-335.

**D-339 — Typed child registration (2026-12-18, user decision).**
Replace the incubating string overload with `child(ChildField<M, C>, GraphQlModel<?, ?, C>)`. Pairing a generated
field with another element model now fails compilation even if the SDL shapes match. Check the registered field
against the indexed child as part of the aggregate `MQ4020`. Refuse a mismatched selection with `MQ1323`.
→ R-GQL-03/11, AC-GQL-05, D-328.

**D-340 — Project application loads onto GraphQL selections (2026-12-18, user decision).**
Replacing the fetch plan could expose children excluded by application filters. Add incubating
`FetchPlan.project(selection)` to retain compiled child restrictions recursively and value bounds. The selection
owns columns and load membership. Only its maps, correlated children, joins and enrichers carry over. GraphQL
cannot select maps or correlated children. It rejects application join plans and enrichers before SQL with
`MQ1323` because they may read unselected columns. Apply the same rules to lists and connection nodes.
Reject a selection that changes grouping at the root or any projected child with `MQ1323` before SQL (R-AGG-07).
→ R-FCH-26, AC-FCH-58, R-GQL-01/05, AC-GQL-15/16, D-329.

**D-341 — `ChildQuery#firstPerParent(n)` (RFC 0039, 2026-12-20, user decision).**
A quiet cap: the first `n` distinct children per parent in the child order closed by the child key. One bound among
`maxPerParent`, `unbounded` and `firstPerParent`; the last written wins. Keyed, many-to-many, `through` and
correlated `List` children, with key groups; no explicit `orderBy` required.
→ `api/15` R-FCH-27, AC-FCH-59, D-344.

**D-342 — The ranked round (RFC 0039, 2026-12-20, user decision).**
The round's own query is registered as a `DENSE_RANK` CTE and read as a top-level root, joined to the child by the
parent key and every child key column and sharing the statement's key parameter, through the existing
`SourceRenderer#register` and `#from`; no new SPI method. `SELECT DISTINCT` when the path crosses a collection.
Every actual JDBC bind is charged in sizing and in the one-key check. The acceptance spike chose it: the semi-join
form loses rows on H2; the CTE-read form (no join back) missed the 1.2x threshold on MySQL (1.02x) though it was 2.2x
faster on PostgreSQL; a streamed Java trim was 1.6 to 5.4x slower with the index, so there is no Java fallback.
→ `api/15` R-FCH-27, AC-FCH-60, `rfc/0039-spike-results.md`.

*Amended by D-348:* Count repeated null tests and provider padding in the ranked bind budget.

**D-343 — Refusals of a capped child (RFC 0039, 2026-12-20, user decision).**
`MQ1715` for a capped child the rank cannot count or that is not measured (seven cases); `MQ4014` and `MQ4015` as for
window sources; no in-memory fallback.
→ `api/15` AC-FCH-61, `reference/90`.

*Amended by D-347:* The partition key refusals also cover decimal and floating-point keys.

*Amended by D-396:* across a collection a capped child also refuses a separate null test that `DISTINCT` can reject. An
order term outside its selection is allowed.

**D-344 — GraphQL `first` on a child list field (RFC 0039, 2026-12-20, user decision; amends D-329).**
`first: Int` or `Int!` on a child list field is the cap. A stricter application cap wins; a `first` over an
application `maxPerParent` is `MQ1323`, as are disagreeing merged selections; every other child argument stays
refused. `check` accepts `first: Int` and `Int!` only.
→ `integration/51` R-GQL-01, AC-GQL-17, AC-GQL-18, D-329, D-341.

**D-345 — RFC 0039 is M48 in 0.21.0 and the freeze moves to M49 (2026-12-20, user decision).**
0.21.0 is unreleased and held; it ships M46, M47 and M48 together. M48.2 and M48.3 run at `opus` / `high`; M48.1,
M48.4 and M48.5 at the default tier; an `architect-review` at the gate covers the ranked round's paging correctness
and bind sizing.
→ `docs/plan/mvp-plan.md` §48, `delivery/62`.

**D-346 — Capped fetch plan projection (RFC 0039, 2026-12-20, user decision; amends R-FCH-26).**
Keep `project` unchanged. GraphQL checks the application maximum before calling `projectCapped`, which merges
selected caps recursively while retaining application restrictions and any smaller application cap.
*Amended by D-349:* Core also checks the maximum at every depth.
→ `api/15` R-FCH-28, AC-FCH-58, D-344.

**D-347 — Numeric partition keys (RFC 0039, 2026-12-20, user decision).**
Java keeps `BigDecimal` keys such as `1.0` and `1.00` distinct by scale. Boxed floating-point keys distinguish
`-0.0` from `0.0`. SQL can put each pair in one partition, so the rank can discard a parent's rows before the
loader sees them. Refuse a `BigDecimal`, `Float`, `Double`, `float` or `double` parent key with `MQ1715` before SQL,
regardless of the values in the request.
→ `api/15` R-FCH-27, AC-FCH-61, D-343.

*Amended by D-376:* only integer, `Boolean` and `UUID` parent keys are ranked.

**D-348 — Repeated operands and padding in ranked rounds (RFC 0039, 2026-12-20, user decision).**
The one-key check and round sizing use the same bind count. An emulated null test repeats the order operand
in both the window and the outer order. The new `@Incubating` provider method `NullPrecedenceRenderer#emulates`
charges explicit precedence by default because a renderer can decline and leave the portable CASE to repeat
the operand. Hibernate checks the direction, dialect and explicit or configured null precedence. Without a
renderer, charge both repeats for explicit precedence or a provider-reported default, even on native dialects.

Charge provider padding for user lists in both copies of a ranked filter. A key guard that already charged
the outer copy covers that copy once. A ranked child needs a bound from `EntityJoinRenderer#keyGuardPaddingBinds`
even without an `IN` filter. A missing bound fails preflight with `MQ4014` before the parent statement and
also fails the portability dry run. A one-key round over budget fails with `MQ1307`.
→ `api/12` R-FLT-09, `api/15` R-FCH-27, AC-FCH-60, AC-FCH-61, `vendor/40`, D-342.

**D-349 — Application maximum in capped projection (2026-12-20, user decision).**
Direct callers can bypass GraphQL validation. Before replacing a matching child's application maximum,
`projectCapped` rejects a larger selected cap at any depth with `MQ1716`. GraphQL still checks first with `MQ1323`.
→ `api/15` R-FCH-28, AC-FCH-58, D-346.

**D-350 — Changed child argument declarations (2026-12-20).**
A schema replacement can change the type of `first` after startup. Check its declaration on each selected
child even when the argument is omitted. As at startup, a value child rejects any declaration of `first`.
An absent declaration with no argument remains valid.
→ `integration/51` R-GQL-02, AC-GQL-04, D-344.

**D-351 — PR differential budget of ten minutes (2026-12-20).**
The `FIRST_PER_PARENT` catalogue (AC-FCH-62) took the PR seeds past the seven-minute gate set on 2026-12-07: the
Hibernate 7.4 job timed out with no mismatch, and the 6.6 job finished with 18 s to spare. The cost is on H2 (about
21 s per seed against under 1 s on PostgreSQL 17), where every planted fault also runs, so cutting a vendor or seed
would trade sensitivity for time. The owner raised the gate to ten minutes per PR build job instead; what the PR
seeds run is unchanged.
→ `delivery/60` R-QA-16; amends the 2026-12-07 cost limit (`rfc/0029-spike-results.md`).

**D-352 — Startup cost is characterised, not optimised (RFC 0040, 2026-12-21, user decision).**
A manual `startup` benchmark route measures cold first use (executor construction, class initialisation of the
generated `Q<M>` classes, definition construction, first-execution checks, one execution each) at 10, 100 and 500
definitions in paired fresh-fork runs, under the new R-QA-18, not R-QA-17. Claims were set before the run. Claim 1
(hard, `s2 <= 1.5 x s1`) passes on Hibernate 7.4 (0.60 on H2, 0.88 on PostgreSQL 17). Claim 2 (soft, first-pass
premium `P(N) <= 2 ms`) misses at N = 10 and 100 (about 17-19 ms and 2.8-2.9 ms; 1.4-1.5 ms at 500): a fixed cost,
mostly class loading plus about 40 ms of executor construction. The docs state the measured figures, limited to the
measured range and workload; no optimisation round follows.
→ `delivery/60` R-QA-18 → AC-QA-12, `rfc/0040-spike-results.md`.

**D-353 — Selection-aware JSON as opt-in Jackson 2 and 3 modules (RFC 0040, 2026-12-21, user decision).**
`model-query-jackson` is a `core`-only leaf artifact with an `@Incubating` Jackson 2 module and Jackson 3 module,
configured by immutable registrations of generated `FieldIndex`es. `FieldIndex` gains (`@Incubating`) `model()`,
`selectedMember()`, `selectedIn(M)`, `nestedIndex(String)` and `correlatedChild(String)`, and its builder
`selected(member, reader)`, `nestedIndex(name, supplier)` and `correlatedChild(...)`; the spike superseded a
reader-only builder method. A setter-only `@Selected` class bound from another JPMS module needs a getter or a
qualified `opens`. The supported Jackson boundary is R-JSN-03's list. Claim 3 (soft, 1.3x) misses against identical
JSON (1.57x at two columns, 1.52x at ten) and against the same models at ten columns (1.44x); the docs state these
figures, with no second optimisation round. No automatic discovery, no query-level writer, no JAX-RS artifact.
→ `integration/52` R-JSN-01..03, `processor/31` R-GEN-32, `api/10`, `SPEC.md` §5 and INV-7, `delivery/61`.

*Amended by D-360:* R-JSN-03 bounds support by serializer identity.
*Amended by D-363:* R-JSN-01 requires registration before first use, and R-JSN-07 places application-installed
serializers, modifiers, writers and introspectors outside the guarantee.

**D-354 — Which properties the writer writes (RFC 0040, 2026-12-21, user decision).**
Jackson properties resolve to model properties by exact property path before JSON naming; a `@Join` is written only
when its full presence key is selected, at every intermediate join; a child is written when its declaring model's
selection reports it loaded; each child element with `@Selected` opens a new scope; the `@Selected` property itself is
never written.
→ `integration/52` R-JSN-03, R-JSN-04.

*Amended by D-360:* R-JSN-03 defines the property associations and R-JSN-04 requires exact classes on edges.

**D-355 — Missing selections fail closed; no authorization guarantee (RFC 0040, 2026-12-21, user decision).**
A registered `@Selected` model with a `null` set fails serialisation; a set rebuilt with `of`, `with` or `without`
reports no loads; an application copy must pass the original set through. The writer follows the effective selection,
engine-added keys included, and is neither a projection nor an authorization boundary.
→ `integration/52` R-JSN-05..07.

**D-356 — A keyed child model may declare entity joins (2026-12-21, user decision; narrows D-197 and D-214).**
An adopter's report found a `@Child(foreignKey = ...)` refused with `MQ3039` because its child model declares
`@JoinEntity`s, with a message about a `through` load the field does not use. RFC 0022 (B.5) refused entity joins on
child models for the `through` load alone: its statement is rooted at a join, and the entity-join renderer attaches to
a `Root` only. A keyed child's statement is the child model's own `query()` rooted at its entity, and
`ModelQuery.Builder#forChildren` keeps its entity joins, so nothing stops it but the processor check. `MQ3039` is
narrowed: a keyed `@Child` whose child model declares `@JoinEntity` (with `@Join(entityJoin)` fields, column-anchored,
chained and `when` forms), directly or in a nested `@Join` model, is accepted and generated. Still `MQ3039`: a `through`
child and a correlated child over such a model (each with its own message naming the child kind, never the `through`
wording for a keyed child), any child model that joins a source or is rooted at one. A hand-written `through` or
correlated child over a query with an entity join fails at definition time with a named code, never at render time;
the slice adds that check where none exists. A keyed child load with entity joins keeps every root-query rule:
`TRUST` and checked key validation (a duplicate joined row fails as on a root query, never multiplies children),
`firstPerParent`, child key groups, the portability dry run and GraphQL child fields.
→ `processor/30` R-PROC-44 and the `@Child` rules, `processor/32` `MQ3039`, AC-PROC-52, `api/15`;
`docs/plan/mvp-plan.md` §49.

*Amended by D-358:* Generated `through` children also accept entity joins. Hand-written `through` and correlated
loads retain their entity joins without a new runtime refusal.

**D-357 — Keyed child entity joins are M49 in 0.21.0; the freeze moves to M50 (2026-12-21, user decision).**
0.21.0 ships M46, M47, M48 and M49 (D-356) and is released once M49 is verified, before RFC 0040. RFC 0040 is no
longer placed in 0.21.0: its milestone number and release are set when it is accepted. M49.1 runs at `sonnet` /
`high`, M49.2 at the default tier; the gate runs a code review, with no `architect-review`.
→ `docs/plan/mvp-plan.md` §49 and §50, `delivery/62`; amends D-345.

**D-358 — Entity joins on through children (2026-12-21, user decision, amends D-356).**
Since D-218 the renderer attaches entity joins to the statement root and reads a `through` child's anchors on the
path's last join. Hand-written loads already support this (AC-FCH-02, AC-SRC-54/61/69/73). Generate both keyed and
`through` children with direct or nested entity joins, including column anchors, chains, `when` and
`@Join(entityJoin)` fields. Preserve key validation and report duplicate checked matches before mapping.
Generated correlated children with entity joins remain `MQ3039`, as do all generated children rooted at or joining
a source. A hand-written correlated load returned the matched and unmatched lines of a left entity join on H2
(AC-PROC-73). Keep that behavior and add no runtime refusal for either kind.
→ `api/15`, `api/17` R-SRC-24/25/27, `processor/30` R-PROC-39/44, `processor/32` AC-PROC-52/71–73.

*Amended by D-366:* Generated correlated children also accept entity joins.

**D-359 — RFC 0040 is M50 in 0.22.0; the freeze moves to M51 (2026-12-21, user decision).**
RFC 0040 (D-352..D-355) is accepted and placed as M50 in 0.22.0, three slices at the default tier; its gate runs a
code review and an `architect-review` of the new `@Incubating` surface (the `FieldIndex` additions and the module
API). The queued milestone for generated correlated children over entity-joined models follows it in 0.22.0 and takes
its number at its kickoff. The freeze moves to M51.
→ `docs/plan/mvp-plan.md` §50 and §51, `delivery/62`; amends D-357.

*Amended by D-366:* the queued milestone is M51 and the freeze moves to M52.

**D-360 — The JSON guard is bounded by serializer identity, not by Jackson features (amends D-353's boundary and
D-354, 2026-12-21, user decision).** In a selection scope (an exactly registered root, a `@Join` of a guarded
model, an element of a child whose model declares `@Selected`) a value is written by the module's guard for its
declared model or refused. The module gates every bean serializer Jackson builds for a class related to a
registered model (the model, its subtypes, its supertypes); a controlled value is guarded only when its runtime
class, the class its serializer was built for and the declared model are the same class and that serializer is
Jackson's standard object-shaped bean serializer. A runtime subtype on a join or selected child is refused; the
library never creates one. A value whose serializer is not a bean serializer (`@JsonValue`, a custom or converting
serializer, on the class or the property) passes through and owns its output (R-JSN-07). A Jackson property maps to
a model property by Jackson's logical name before renaming, by its field or record accessor, or by the processor's
getter convention; two different matches are ambiguous and refused, no match is a derived property; a wire name
never participates. A nested path is validated from the nested guard's resolved properties. Configuration refusals
happen when a registered root's serializer is resolved, for its whole reachable graph, and are repeated on every
later call; instance refusals happen at the value, before any read. Every refusal is a `JsonMappingException`.
→ `integration/52` R-JSN-02, R-JSN-03 (boundary list rewritten, not extended), R-JSN-04, R-JSN-06; AC-JSN-08.

*Amended by D-363:* a mapper that has already cached a serializer refuses the module, and a registered model whose
serializer no longer passes the guard fails closed; the known residual cases are listed in R-JSN-07.

**D-361 — Jackson 2 support starts at 2.18 and both ends run in verify (2026-12-21, user decision).** The floor is
the line Spring Boot 3.4 manages; the module compiles against it; the second verify line runs the current Jackson 2
release. No Boot line manages 2.22, so the build's own pin cannot be the floor.
→ `integration/52` R-JSN-01, AC-JSN-07; `delivery/60`, `delivery/61`.

**D-362 — One module per mapper, one index per model, a root declares `@Selected` (2026-12-21, user decision).** A
second module instance on a mapper fails mapper configuration; a second index for a model class fails `model(...)`;
a root without `@Selected` fails `build()`. `com.rey.modelquery.jackson.internal` is not API.
→ `integration/52` R-JSN-01, R-JSN-02; `delivery/61`.

**D-363 — Register before first use; a dropped guard fails closed; application serializers own their output
(amends D-353 and D-360, 2026-12-21, user decision).** Jackson 2 setup refuses, with `IllegalStateException`, a
mapper whose serializer cache is not empty: the module must be registered before the mapper serialises or creates an
`ObjectWriter`, and an `ObjectWriter` created earlier but not used yet cannot be detected. The module's annotation
introspector claims every bean serializer built for a registered model or its subtype, and only the module's
modifier releases the claim; when that modifier is no longer active (for example `setSerializerFactory(...)` after
registration) writing the model fails with a `JsonMappingException` before any read instead of writing unguarded.
Serializers, serializer modifiers, writers and annotation introspectors the application installs itself own their
output, like `@JsonValue` and custom serializers; R-JSN-07 lists the known cases.
→ `integration/52` R-JSN-01, R-JSN-03 (supported boundary), R-JSN-07; AC-JSN-08.

*Amended by D-364:* the refusal before any read depends on the synthetic property remaining first and active.

**D-364 — The dropped-guard check is not proof against an application that also removes it
(amends D-363, 2026-12-22, user decision).** If the application replaces the factory and loses the module's
modifier, the synthetic property normally refuses the write before any read. Disabling
`MapperFeature.USE_ANNOTATIONS` prevents Jackson from adding that property. A property filter or
`@JsonIncludeProperties` can exclude that property, and another modifier can move or drop it. With both
changes in place the application owns the output, including any unselected fields written before a refusal.
→ `integration/52` R-JSN-03, R-JSN-07; AC-JSN-08.

**D-365 — A failed setup invalidates the mapper or builder (2026-12-22, user decision).** Keep the module instance
as its type id because Spring relies on it to deduplicate modules. Jackson 2 records that id before setup.
With duplicate suppression enabled, registering the same instance again after setup throws returns normally
without installing the guard. Discard the mapper and configure a fresh one before first use. The same module
instance can be reused on the fresh mapper. Jackson 3 saves builder state before module setup. After a failed
`build()`, another build on the same builder can skip setup and leave models unguarded. Discard the builder
and start with a fresh one.
→ `integration/52` R-JSN-01; AC-JSN-08.

**D-366 — Entity joins on generated correlated children are M51 in 0.22.0; the freeze moves to M52 (2026-12-22, user
decision, amends D-356, D-358 and D-359).** A hand-written correlated load already keeps its entity joins (D-358,
AC-PROC-73), so only the processor check stops the generated form. `MQ3039` no longer refuses a correlated child whose
child model declares `@JoinEntity`, directly or in a nested `@Join` model; it still refuses every child rooted at or
joining a source. A generated correlated load keeps the root-query rules of its entity joins: key validation
(a duplicate joined row fails, never multiplies children), `firstPerParent` and the portability dry run. Child key
groups stay `MQ1711` on a correlated child. M51 ships in 0.22.0 with M50; both slices run at the default tier and the
gate runs a code review only.
→ `processor/30` R-PROC-39/44, `processor/32` `MQ3039`, AC-PROC-52, `api/17`, `api/18`; `docs/plan/mvp-plan.md` §51 and
§52, `delivery/62`.

*Amended by D-368:* the freeze moves to M53, and M50, M51 and M52 release together as 0.22.0.

**D-367 — `FieldIndex.only` keeps a named correlated child (2026-12-22, user decision, amends D-121 and D-353).**
`only(names)` refused a correlated child's name with `MQ1105`, because `names()` lists what `resolve` accepts and a
correlated child is not in it, so D-353's "filters nested and correlated names" could never keep one. `only` now accepts
such a name and keeps the child and its nested index; leaving it out still drops both. An `@Incubating`
`correlatedNames()` lists them, and the `MQ1105` message prints it beside `names()` and `filterNames()`. `names()` and
`resolve` are unchanged: a correlated name stays unknown to `resolve`.
→ `api/10` R-COL-24, `processor/31` R-GEN-32.

**D-368 — M52 is hardening in 0.22.0; the freeze moves to M53 (2026-12-22, user decision, amends D-366).**
M52 fixes what a review of the code base found before the public API freezes. M50, M51 and M52 release together as
0.22.0, once M52 is verified, and the freeze becomes M53. Rejected: releasing 0.22.0 after M51 and hardening later
(known silent data loss would ship in one more release, and the freeze would hold shapes the fixes still change).
Breaks: nothing by itself.
→ `docs/plan/mvp-plan.md` §52 and §53, `delivery/62`.

**D-369 — An export page refuses any repeated key (2026-12-22, user decision, amends D-160).**
An export page that holds a key twice is `MQ2213` before the sink, whether or not the two rows are adjacent, for
offset, primary-key-first and keyset exports. Rows repeated by a to-many join that only a predicate uses still
deduplicate (D-160). A key already seen on the previous offset page is still dropped, since it cannot be told from a
row that shifted between pages, so R-PAG-26 says such a row is not delivered. Rejected: keeping the adjacent-only
check, which drops the second row with no error. Breaks: an export over a source with a non-adjacent duplicate key now
fails.
→ `engine/21` R-PAG-11, R-PAG-26.

**D-370 — `Limit` becomes `RowLimit` and `Slice` becomes `PageSlice` (2026-12-22, user decision).**
Both names are renamed before the freeze. `PageSlice` pairs with `PageSpec` as `KeysetSlice` does with `KeysetSpec`.
Rejected: keeping the names, which are also the simple names of Spring Data types. Breaks: every use of the two names;
search and replace.
→ `engine/20` R-EXE-02.

**D-371 — Returning deletes that Hibernate runs in several steps are refused (2026-12-22, user decision, amends D-129
and D-132).**
`deleteReturning` on a `@SoftDelete` entity, or on one that owns collection-table rows (an `@ElementCollection` or a
join table), is `MQ4011` before the flush, checked over the whole hierarchy. The returning SPI learns the statement
kind through a new `@Incubating` default on `ReturningSupport`, so update and insert returning keep working. Rejected:
copying Hibernate's plan per Hibernate line (a soft-delete update and collection cleanup), which is more provider
internals to track (P-5). Breaks: `deleteReturning` on such an entity, even where it works today (no collection rows,
or a cascading foreign key); read the rows, then `delete`.
→ `api/14` R-WRT-09, R-WRT-50, `vendor/40` R-VND-17, `reference/90`.

*Amended by D-438:* The refusal rule also applies to returning writes. M52.65 reviews the collection-table
case. This decision's checks stay in place until then.

**D-372 — An inherited field a model would lose is a compile error (2026-12-22, user decision).**
A field a model inherits from a base class is never read or inserted. It is the new `MQ3048` when it carries a
model-query annotation, or when its name is an attribute of the root (a field, for a source root). `@Transient` on it,
or a field of that name on the model, opts out. An inherited field with another name, such as a renamed one, stays
silent, and the rule says so. Rejected: refusing every inherited field, which would break models that extend a library
base class whose fields the user cannot annotate; mapping inherited fields would need an RFC. Breaks: models that
already return null or drop values for such a field stop compiling.
→ `processor/30`, `processor/32`, `reference/90`.

**D-373 — Columns paired by a join, comparison or copy must store values alike (2026-12-22, user decision).**
Joins, column comparisons and insert-select copies require the same model converter, the same `@Convert` class and the
same `@Enumerated` mode on both sides; joins and copies also require the same `@Temporal`. The codes stay `MQ1001`,
`MQ1801`, `MQ1910`, `MQ1911`, `MQ3034`, `MQ3044` and `MQ3046`. A mapping the library cannot see (an auto-applied
converter, `orm.xml`) is allowed and documented. Rejected: leaving it to the caller; PostgreSQL and H2 often fail
loudly, but MySQL returns wrong rows or stores wrong values (P-4, INV-5). Breaks: queries that compare or join
differently converted columns on purpose; they need `Filters.add` or a customizer.
*Amended by D-397:* it lists what counts as a mapping the library cannot see. The "allowed" sentence above holds only
for a converter class that is itself `autoApply`, and for two attributes without annotations: one without annotations
against an annotated one is refused, whatever `orm.xml` or the provider's configuration says. It also adds a recursive
source's step, `MQ1902`.
→ `api/10` R-COL-14, `api/12` R-FLT-15/19/20/29, `api/14` R-WRT-27, `api/17` R-SRC-21, R-SRC-25, `processor/30`,
`processor/32`.

*Amended by D-438:* The refusal rule covers insert-select copies. M52.65 reviews the stored-form check.
The rules for joins and comparisons are unchanged.

**D-374 — A request filter named `page`, `size` or `sort` fails every bind (2026-12-22, user decision, amends
D-318).**
When an exposed filter has one of the reserved paging names, `bind` throws the new `MQ1324` on every call, because it
is an application error and not a client error. `reserving(...)` or `only(...)` fixes it. Rejected: throwing only when
the request carries that key, which tests would miss. Breaks: an application that exposes such a column fails on every
filtered request until it picks one of the two fixes; today the filter is silently ignored and the list comes back
unfiltered.
→ `api/12` R-FLT-30, `integration/50` R-SPR-23.

**D-375 — Totals for a `DISTINCT` query count the distinct rows (2026-12-22, user decision, amends R-EXE-05 and
R-EXE-15).**
When a customizer makes the query distinct and the key is not fully selected, `count` and page totals count the
distinct rows: in the database where the provider can, else by streaming them, as grouped counts already do. A query
that selects the whole key keeps today's SQL. Rejected: refusing with a new `MQ2xxx`, which is smaller but turns
working pages into exceptions. Breaks: totals change to the correct number; such counts get slower, and run
client-side without `model-query-hibernate`.
*Amended by D-395:* the whole key keeps today's SQL only where it can't be NULL and one root gives one row.
→ `engine/20` R-EXE-05, R-EXE-15.

**D-376 — `firstPerParent` ranks only safe parent keys and selected order terms (2026-12-22, user decision, amends
D-343 and D-347).**
The parent key of a ranked child must be an integer type, `Boolean` or `UUID`. Across a collection, an order term
outside the child's selection is refused. Both are `MQ1715` before any SQL. Rejected: asking the provider for the
key's database type, which keeps typed ids over integer columns but adds SPI. Breaks: ranked children keyed by a
converted id class, an enum, `Character` or a date type, which shipped in 0.21.0; today a text-backed key can lose
child rows silently.
*Amended by D-396:* an order term outside the child's selection is not refused. What `SELECT DISTINCT` can reject is
a separate null test.
→ `api/15` R-FCH-27.

**D-377 — "First" values over a source without a unique key are refused (2026-12-22, user decision, amends
R-SRC-09).**
Over a source without a unique key, `Agg.firstBy` is `MQ1412` and an order-sensitive window, such as `ROW_NUMBER` or
`LAG`, is `MQ1901`, before any statement. `RANK`, `DENSE_RANK`, `PERCENT_RANK` and `CUME_DIST` do not depend on ties
and stay allowed. Rejected: appending every source field as a tie-breaker, which keeps the feature but cannot order
LOB or JSON columns. Breaks: reports that use either over a `union` or `unionAll` without a discriminator, or over a
plain `recursive(...)`; today they can pick a different row on each run.
→ `api/13` R-AGG-16, `api/17` R-SRC-09.

**D-378 — NULL read into a primitive field is a coded error (2026-12-22, user decision).**
A primitive field that would receive NULL is a compile error where NULL is visible: the attribute is nullable, the
column is a `treat`, or it comes through a `LEFT` entity join or source join. Everywhere else the read throws the new
`MQ2216`, naming the model and the column, and `MQ3009` widens to the compile-time cases. Rejected: the runtime
exception alone, under which nothing stops compiling but the failure stays data-dependent. Breaks: `int` over an
`Integer` attribute without `nullable = false` stops compiling; use `Integer`.
→ `processor/30`, `processor/31` R-GEN-09, `reference/90`.

**D-379 — `treat` of an entity join's root or a source join's outer column is refused (2026-12-22, user decision,
amends R-COL-34).**
A hand-written `treat` of an entity join's root is `MQ1106`, and of the outer column of a source join `MQ1910`.
Generated models already refuse the first. Rejected: measuring these shapes per inheritance strategy and Hibernate
line, then allowing the good ones. Breaks: hand-written uses of either; whether their rows are wrong today is
unproven.
→ `api/10` R-COL-34, `api/17` R-SRC-21.

**D-380 — Numbers from clients are bounded (2026-12-22, user decision, amends R-FLT-31 and R-PAG-18).**
A `BigDecimal` or `BigInteger` from a client with more than 1,000 digits, or with a scale beyond ±1,000, is refused:
`MQ1320` for a request filter, `MQ2208` for a cursor. Rejected: a configurable bound, an option nobody is likely to
need. Breaks: nothing realistic (MySQL decimals stop at 65 digits); today one short parameter can make a driver build
a billion-character string.
→ `api/12` R-FLT-31, `engine/21` R-PAG-18.

**D-381 — A GraphQL connection field the adapter does not fill is refused (2026-12-22, user decision, amends
R-GQL-05).**
A selection of a connection field the adapter does not fill, such as `nodes` beside `edges { node }`, is `MQ1323`.
`nodes` can be supported later. Rejected: supporting `nodes` now, which is a feature and not hardening. Breaks:
schemas whose own resolver fills an extra connection field, such as `nodes` or a custom total; today such a selection
returns rows with only the key filled.
→ `integration/51` R-GQL-05.

**D-382 — Errors reached by data or mapping carry a code (2026-12-22, user decision, amends R-ERR-01).**
A check on a builder's own argument, and a "cannot happen" check, may throw a plain `IllegalArgumentException` or
`IllegalStateException`. A failure reached by data or mapping has a code: a null or wrong-sized key is the new
`MQ1211`, and a `persist` mapping failure joins an existing `MQ18xx` row. An ArchUnit list of the allowed throws
blocks new ones. Rejected: converting every plain throw in `core` and `jpa`. Breaks: code that catches
`IllegalArgumentException` from `byKeys`, `whereKeys` or `persist`.
→ `reference/90` R-ERR-01.

**D-383 — Change sets are validated per group, with the application's validator (2026-12-22, user decision, amends
D-71).**
`@ValidChanges` becomes repeatable and is generated once per validation group. The Spring starter passes each
context's `Validator` in through a bean post-processor, since Spring creates constraint validators as beans; no
process-wide validator is kept. Rejected: documenting both limits. Breaks: requests that passed unchecked can now be
rejected, and messages may change to the application's own.
→ `api/14` R-WRT-21, `processor/31` R-GEN-23, `integration/50`.
*Amended by D-401:* one annotation per distinct set of groups, not per group.

**D-384 — Annotation pairs with no effect are compile errors (2026-12-22, user decision).**
Every pair of annotations where one is silently ignored is refused: `MQ3204` for `@Join` with `@Column` or
`@PrimaryKey` and for a misplaced `@GroupBy`, `MQ3032` for `@Window`, `MQ3401` for `@Child`. `@ExcludeFromDefaults` on
a `@Join` stays. Rejected: refusing only `@Join` with `@Column`, the one pair with wrong data (it joins another
association). Breaks: models that carry such a pair stop compiling; delete the ignored annotation.
→ `processor/30`, `processor/32`.

**D-385 — Public types that must grow after 1.0 are final classes (2026-12-22, user decision, amends D-62).**
`PageSlice`, `ChunkOptions`, `SortSpec`, `SortSpec.Key`, `OrderField`, `GraphQlConnection`, `Edge` and `PageInfo`
become final classes with factories and the same accessor names, with hand-written `equals` and `hashCode`. Rejected:
freezing them as records, which cannot gain a component without breaking callers. Breaks: `new X(...)` and record
patterns on these types.
→ `api/10`, `api/12`, `engine/20` R-EXE-02, `integration/51`.

**D-386 — Sibling annotations name the same member alike (2026-12-22, user decision).**
`@Window(function)` becomes `fn`, as on `@Aggregate`, and `@FilterColumn(joinType)` becomes `type`, as on `@Join`.
`@ElementModel(value)` stays, since it names an embeddable and not a root. Rejected: keeping all names. Breaks: source
that uses those two members; the fix is mechanical.
→ `processor/30`.

**D-387 — A query timeout under one second fails startup (2026-12-22, user decision).**
`modelquery.query-timeout` keeps Spring's millisecond default, which the docs state, and a value under one second is
the new `MQ4021` at startup. Rejected: reading a bare number as seconds, which would silently turn an existing `30000`
into eight hours. Breaks: applications that set less than one second no longer start; today `30` means 30 ms, rounded
up to a one-second timeout on every statement.
→ `integration/50` §3.

**D-388 — Spring request filters read ISO date text first (2026-12-22, user decision, amends R-SPR-23).**
For a `java.time` type, `SpringFilters` tries ISO text first, as plain JPA does, then falls back to the application's
conversion service. From Spring's documented behaviour, Boot's service otherwise reads dates by the request's locale,
so one URL can filter different rows; the slice's test confirms that first. Rejected: only documenting
`spring.mvc.format.*=iso`. Breaks: only an application whose own converter gives ISO text another meaning.
→ `integration/50` R-SPR-23.
*Amended by D-392:* the test found no locale that misreads ISO text, so nothing changes.

**D-389 — The smaller hardening changes (2026-12-22, user decision, amends D-21, D-64, D-107, D-122, D-138, D-140,
D-223 and D-277).**
Accepted as one batch. Each line gives the rule and what it breaks; the alternative rejected for each, except the
last, is to leave the behavior as it is, and the last keeps it.
- `MQ1808` compares conflict keys after conversion and ignores decimal scale (R-WRT-37). Breaks: inserts with such
  duplicates now fail.
- `customer` and `customer.id` count as one column (`MQ1602`, `MQ1804`; D-64). Breaks: MySQL writes that set both.
- A write assignment declared `java.util.Date` is accepted (D-122). Breaks: nothing.
- `first` over a non-unique source orders by every selected column, or is `MQ2212` when it cannot. Breaks: such reads
  of LOB or JSON columns.
- Hand-built sources are checked for a real key when built or combined (`MQ1904`, `MQ1906`). Breaks: sources with a
  wrong key.
- A source's own filter on its discriminator or depth field is refused (`MQ1904`, `MQ1902`). Breaks: filters that
  matched the wrong attribute.
- The trusted-key audit scans the unfiltered target first, then caches a bounded set (D-277). Breaks: a larger first
  scan.
- Embedded attributes, and `MIN`/`MAX` of `Boolean`, are refused in aggregates and windows (`MQ3002`, `MQ3032`,
  `MQ3202`). Breaks: `MAX` of a boolean on H2 and MySQL.
- `compare` with `<` or `>` on a type that has no order is `MQ1001`. Breaks: comparisons the database refused or
  guessed.
- An invalid generated class name is `MQ3015`, and two models that generate one name are `MQ3023`. Breaks: nothing
  that compiled.
- A `shape` that is itself a branch is `MQ3034`. Breaks: nothing usable.
- `@Window(orderBy)` accepts `DESC` and `nulls first/last`; with no written precedence the vendor default stays.
  Breaks: nothing.
- A `TABLE_PER_CLASS` join target outside the round is checked at first use (D-140). Breaks: nothing.
- Model generation waits for every class a model names (D-107). Breaks: nothing.
- `check(schema)` reports an enum that lacks a Java constant (`MQ4020`). Breaks: startup with an incomplete schema
  enum.
- `MQ4006` also covers prototype-scoped config beans. Breaks: startup where settings were dropped.
- `selectionContains()` and `fetchSelectionContains()` with no arguments fail. Breaks: assertions that tested nothing.
- Replayed calls carry the "first statement only" mark (D-138, D-223). Breaks: report text.
- `graphql` is tied to `jpa`'s exact version and a listed set of engine members (INV-7 text). Breaks: mixed versions,
  already unsafe.
- First-run checks run once per factory, not once per JVM (D-21). Breaks: nothing.
- Composite-key models get a typed `key(a, b)` method. Breaks: nothing.
- Models not registered with the Jackson module stay unguarded, as chosen; a strict option can be added after 1.0.
  Breaks: nothing.
*Amended by D-400:* the key of an ungrouped hand-built source over an entity is not checked.
→ the spec rows land with their slices; `docs/plan/mvp-plan.md` §52.

**D-390 — Grouped export compares decoded keys only across pages (M52.1, 2026-12-22).**
SQL already separates groups within a statement. A converter can map two stored codes to the same value, so
grouped export delivers both on one page. Across consecutive pages the second looks like a shifted group and is
dropped. Rejecting it within the page with `MQ2213` would require a primary key where a grouped query has none
and would fail a query that `list` reads successfully. Dropping it within the page would silently lose a group.
→ `engine/21` R-PAG-11, AC-PAG-10.

**D-391 — Generated mappers read a primitive field through `Row.required` (M52.3, 2026-12-22).**
D-378 asks for a coded error at read time. `Row` gains the `@EngineFacing @Incubating` default
`required(column, field)`, which returns `get(column)` or throws `ModelQueryExecutionException` `MQ2216`, so the check
and the message live in `core` rather than in every generated mapper. A `ColumnConverter` is never called for `NULL`, so
it can't supply a value and a converted column is refused at compile time like any other.
→ `processor/31` R-GEN-09, `processor/30` R-PROC-50, AC-GEN-56.

**D-392 — ISO dates in Spring request filters need no change (M52.4, 2026-12-22, amends D-388).**
The test D-388 asked for found that every available locale reads ISO text for the seven `java.time` types as
`standard()` does, on Spring 6.2 and 7.0 and on Boot 3.4's service with no configured formats. So `SpringFilters`
keeps passing the text to the `ConversionService` only. Non-ISO text still follows the request's locale, which trying
ISO first wouldn't change. Rejected: adding the ISO attempt anyway.
→ `integration/50` R-SPR-23, AC-SPR-33.

**D-393 — Field reads inside accessors count (M52.5, 2026-12-22, amends D-232).**
The agent hooks the field reads of every instance method of a model but `equals`, `hashCode`, `toString` and withers,
accessors included, so a computed getter over an unselected column fails the test. An accessor skips its own property's
field (the property name or the method name, decided as the class is transformed), so a plain getter counts once. A
class model's mapped field with no getter is a property, or such a read would be of an unknown name; a non-private one
is never reported unread, since another class reads it unseen. `static` methods,
non-capturing lambdas and nestmates stay documented limits: hooking them means transforming code that is not reading
`this`, or other classes.
→ `api/16` R-INS-19, AC-INS-32.

**D-394 — What the report says of a model it did not observe (M52.5, 2026-12-22, amends D-232).**
No read of an unhooked model can arrive, so its columns are not reported unread, and the state travels in the fork
record. The cause is worked out from the class file at hand-off, once per class, rather than by keeping every class the
transformer saw; a failure at load is recorded so it reads as a failed hook. A join is read through its public getter,
else its field, and a refused access skips the nested model instead of failing the query. Hooking annotation-free bound
models stays out (D-232); the processor today refuses the generated read models that would have none (`MQ3004`,
`MQ3036`, `MQ3048`), so that cause is reached by a hand-written query class over a model with no model-query annotation.
→ `api/16` R-INS-18, R-INS-21, AC-INS-33..35.

**D-395 — When a `DISTINCT` total counts rows, and where it reads them (M52.7, 2026-12-23, amends D-375).**
Replacing the selection by a count of roots is trusted only where the selected key provably makes every content row
distinct: the whole key is selected and can't be NULL, over one root, with no selected window and no selected column
read through a to-many join. Any doubt counts the distinct rows, which is always right. So these count rows too:
- a key column that can be NULL, by the test `first` uses for `nullsLast` or through a `RIGHT` or `FULL` join: an
  exception to D-375's "a query that selects the whole key keeps today's SQL". Nothing proves a source's key not NULL,
  so a `DISTINCT` query over a source always counts rows. A normal id keeps today's SQL.
- any selected window, without asking what it reads, which core doesn't expose. A window can't nest in an expression,
  since `Expr` takes only a `ScalarField`, so the selected fields show every one.
- a second root, which only a customizer can add.

Not seen: an expression the customizer selects over a to-many join, where only a path is; and an entity join the
customizer adds through the provider's own API, which repeats a root as a second root does but isn't told apart
without new SPI. The library's own entity joins match one row at most, or are checked.

The rows are read rather than counted by the provider's copy over a source or a joined source and beside checks,
for the reasons of D-192, D-299 and D-307; with a treated node, since the copy can drop a subtype join (D-159); and
with a whole entity selected, since the copy leaves out the `INNER` join the content statement reads it through, on
6.6 and 7.4. An item selected twice is given to the copy once, since 6.6 refuses its own duplicate alias. Rejected:
counting treated rows through the copy where a measured cell allows it, which needs a new statement shape for a rare
query.

Known difference: over an entity root or a unique source, `first` keeps `nullsLast` for a closing key that can be NULL
and an offset page keeps plain ascending, so where the key holds a NULL and the vendor sorts NULLs first the two can
choose different rows. Aligning them would change the SQL of one.
→ `engine/20` R-EXE-05, R-EXE-12, AC-EXE-32, AC-EXE-33.

**D-396 — Across a collection `firstPerParent` refuses a null test, not an unselected order term (M52.8, 2026-12-23,
amends D-376).**
Every order term is already selected and ordered by position, so a term outside the `SelectSet` ranks and is not
refused. `SELECT DISTINCT` can reject the separate null test of an emulated null precedence. So when the outer ranked
statement is `DISTINCT`, these are `MQ1715` before any SQL:
- an expression term whose explicit or configured default null precedence the provider emulates;
- without a provider renderer, any term whose null test is an order item of its own, and an expression term with an
  explicit or configured default null precedence.

The renderer that writes the order says whether it emits the test; no vendor is compared. The message names the term
and the fix. Accepted cost: a few MySQL forms that worked are refused, such as an expression whose column is also
selected. Known limit: a column the provider maps to a SQL formula (Hibernate `@Formula`) with an emulated null
precedence passes the check and fails in the database on MySQL (error 3065), with no wrong rows. JPA metadata does not
mark a formula, and asking the provider adds SPI. Rejected: selecting the null test as a hidden column, which changes
rendering, direct-mapping slots and bind counts.
→ `api/15` R-FCH-27, AC-FCH-63.

**D-397 — What counts as an unseen mapping, and when a pair is checked (M52.9, 2026-12-23, amends D-373).**
One predicate answers same, different or unknown for every pair of columns, and unknown passes. Unknown is:
- an unresolved path, an erased attribute type or a provider's mapping annotation, found by its name since `core`
  imports no provider (INV-7);
- an unannotated attribute against a `@Convert` class that is itself `autoApply`;
- an unannotated enum with JPA 3.2's `@EnumeratedValue`, and a map with a `@Convert`, on it or by an override of its
  entity, down to the components of its key or value.

This narrows D-373's "allowed" sentence. A mapping in `orm.xml`, or a converter registered with the provider as
auto-applied, can't be seen, so the attribute is read by its annotations. Two attributes without annotations pass, and a
difference only a mapping file makes between them is not caught. One without against `@Convert(X)` or
`@Enumerated(STRING)` is refused even when such a mapping stores both alike, since a default `ORDINAL` enum against a
`STRING` one is the main case. The way out is the matching annotation on that attribute (where a mapping file overrides
it, it changes nothing) or `@Converter(autoApply = true)` on `X`. Rejected: treating every unannotated attribute as
unknown, which would let that main case through.

A recursive source's step joins its child key to its parent key, so the two are checked as a join's columns are, for
`recursive(...)` and `tree(...)`. The code is `MQ1902`, which already refuses a recursive source built wrongly.

A whole embeddable is compared as one attribute, so an override on a component is not seen. An expression has no mapping
and stays checked by its type. A `java.util.Date` or `Calendar` without `@Temporal` counts as `TIMESTAMP` and a
`java.sql` type as itself, following D-122. The mapping needs no metamodel, so copies, source joins and entity joins are
checked at `build()`, and a recursive step where it is given; attribute types stay where they were, at first execution
for a copy and an entity join. The branches of a combined source are not checked, since D-373 covers joins, comparisons
and copies. Rejected: refusing unknown pairs, which would break every query over a generic id or a provider type that
works today; a window keeps refusing them (D-290).
→ `api/10` R-COL-14, `api/17` R-SRC-07, AC-FLT-46, AC-WRT-49, AC-SRC-84.

**D-398 — How the processor answers the stored-alike rule and waits for classes (M52.10, 2026-12-23, extends D-389
and D-397).** The processor reads R-COL-14 from annotations and gives the answer `core` gives, for `@JoinSource.On`
pairs (`MQ3044`), `@JoinEntity` anchors (`MQ3046`) and set-operation branches (`MQ3034`, also a `MIN`, `MAX` or
`FIRST_BY` over an attribute).
- What it cannot tell about passes for branches too, where the combined sources themselves are not checked at run
  time. A date without `@Temporal` counts as D-397 counts it, so a branch may leave out the `TIMESTAMP` its shape
  spells out; an enum or attribute with a provider's mapping is no longer compared. A window still refuses what it
  refused (D-290).
- A built-in converter counts as the model converter: an `Instant` or `Date` read over a `Timestamp` attribute differs
  from one read without it.
- Generation waits for every class literal of the library's annotations, `converter`, `treat` and expression classes
  included, through source roots, shapes, joined sources and nested models. A literal naming a class of the wrong kind
  is not waited for: its own code reports it at once.
- A `shape` that is no `@SourceModel`, leads back to the model or is itself a branch is `MQ3034`, and nothing else is
  then checked on that model, since every other branch check would compare against the wrong fields.

What a user sees break: a model that compiled stops compiling when a `@JoinSource` pair, a `@JoinEntity` anchor or a
branch column differs in `@Convert`, `EnumType` or temporal type, or in a built-in converter; and when its `shape` is a
branch or no source model. A model that joins itself or cycles through `shape` now gets a diagnostic instead of
crashing `javac`. The way out of a storage refusal is the matching annotation (D-397). Rejected: refusing what the
processor cannot tell about, for the reason D-397 gives; and reporting every other check beside a bad `shape`.
→ `processor/30` R-PROC-38, R-PROC-44, R-PROC-46, `processor/32` R-DIAG-03, AC-PROC-34, AC-PROC-46, AC-PROC-69,
AC-DIAG-06, AC-DIAG-07.

**D-399 — A joined source's treats are checked, and what that sends to the preflight (M52.11, 2026-12-23, extends
D-379 and amends D-161).**
- *Joined bodies.* The body of a joined source is scanned for treats as a root source's is, so a treated aggregate in it
  is `MQ4016` instead of running unchecked. That sends the outer statement to the Hibernate preflight for the first
  time, which refused two untreated shapes that return the right rows. It now proves them: an untreated
  `TABLE_PER_CLASS` join passes when its union is its entity's own and nothing restricts its discriminator, and an
  `exists` over a collection is looked through to its element. Narrowed forms of both, and treats no declaration
  describes, stay refused. A `TABLE_PER_CLASS` root whose union reads a null id from a table is refused too, since that
  table's rows can't match.
- *Nested forms.* The processor refuses what would fail later: `MQ3047` for a nested model that treats its own root
  below a `@Join(entityJoin)`, whose generated class would fail to load, and `MQ3044` for a nested `@JoinSource` or
  `@JoinEntity` anchored below a treated or downcast `@Join`, whose query could not be built. In `core`, `withParent`
  refuses with `MQ1106` a treated node moved onto an entity join's root, as `treat` does.
- *Set operations.* A `union`, `intersect` or `except` whose plain branches need no hidden anchor is allowed, as
  R-SRC-20 says, when a branch is itself a combination or reads a source with a treated body. It was refused, or failed
  with the provider's uncoded exception.
- *Mapping files.* The renderer reads hierarchy facts from the persisters beside the annotations, and a fact either one
  shows counts. What neither shows is a limit R-VND-26 lists. A to-one's join table, which a persister counts beside
  the secondary tables, is told apart by what it holds, so a `JOINED` hierarchy with one stays admitted.

What a user sees break: a query that joins a source with a treated body can be `MQ4016`, or `MQ4014` without a
renderer, where it ran unchecked; the nested models above no longer compile; a hierarchy mapped by file with one of
these facts is `MQ4016`. Rejected: skipping the preflight for an outer statement with no treat of its own, since the
body is part of that statement; and admitting every join or collection no treat was declared for, which would let an
unattributed narrowing pass.
→ `api/10` R-COL-34, `api/17` R-SRC-20, R-SRC-21, `processor/30` R-PROC-44, R-PROC-48, `vendor/40` R-VND-26,
AC-COL-77, AC-SRC-85, AC-SRC-86, AC-SRC-87, AC-PROC-51, AC-VND-18, AC-VND-29, AC-VND-30.

**D-400 — How hand-built sources, their constants and windows are checked, and the audit's bound (M52.12, 2026-12-23,
extends D-377 and amends D-389).**
- *Ties.* The rows a `firstBy` or window reads decide, not the source that declares it: a window over the groups of a
  non-unique source stays allowed and a `firstBy` inside it is refused. A `firstBy` over a root with no key at all is
  `MQ1412` instead of running without a tie-breaker.
- *Keys.* A grouped key matches its group set in any order, since either order names the same groups; a chained or
  combined key matches in order (R-SRC-16). The key of an ungrouped source over an entity is not checked: it
  stays the caller's promise, which R-SRC-02 documents. Sources keyed by another unique column work today, and a treated
  body without the root id has its hidden anchor (R-SRC-20, AC-COL-52). Rejected: requiring the whole id, which refuses
  those; and accepting only a declared unique key, which refuses a key that is unique in the database alone.
- *Constants.* A field is the discriminator or the depth when its table, attribute and property match, so the
  entity's own attribute stays readable through another constant. An aggregate compares the column it was built over
  the same way, though its equality ignores the property. An ungrouped `@Window` term reads the entity's attribute, not
  the discriminator of that name. A selected aggregate or expression over the constant (`Agg.max(KIND)`,
  `Expr.concat(KIND, NAME)`, or an expression over the depth) is not refused, a limit R-SRC-06 lists: a model may read
  the entity's own attribute of that name, and the two can't always be told apart.
- *Window types.* `WindowField.of` applies the processor's result types. A converted argument passes as its model type,
  which generated constants declare, or its attribute's, which the database returns.
- *The audit's bound.* 64 filtered answers per factory and join definition, the least recently used evicted. Only a
  target that already holds a duplicate stores one, so the bound covers a join's fixed filters and a modest set of
  tenants; a value that never repeats, such as a timestamp, never hits whatever the bound. It is not a property: an
  evicted answer costs one more scan and never a wrong one.

What a user sees break: a `SUM` window over a `Float` or `BigInteger`, or a window declared with another type; a
hand-built source with a wrong key or an ungrouped field over a to-many; a source that filters or ranks by its own
discriminator or depth; and a longer first audit, since it reads the whole target.
→ `api/13` R-AGG-16, `api/17` R-SRC-02, R-SRC-04, R-SRC-06, R-SRC-07, R-SRC-09, R-SRC-28, AC-AGG-33, AC-SRC-88..92.

**D-401 — One `@ValidChanges` per set of groups, and how each constraint is reported once (M52.13, 2026-12-23, amends
D-383).**
`@ValidChanges` is emitted plain, plus once for each distinct set of groups the written fields' constraints declare.
Rejected: once per group, which reports a constraint of `{A, B}` twice when both are asked for. An instance with groups
reports only constraints declaring exactly its set, or `interface Strict extends Default` would report every `Default`
constraint twice. Three choices inside that:
- *A single set is not filtered.* The exact-set filter applies only where a change set carries two or more distinct
  sets. A hand-written change set with one `@ValidChanges(groups = Strict.class)` would otherwise stop checking the
  `Default` constraints it inherits.
- *The plain instance leaves a set out only when another instance covers it.* It skips `{Default, A}` only when an
  instance for that set exists, so a hand-written change set, or a constraint the processor can't see (XML,
  programmatic mapping), keeps being checked.
- *Declared groups are the annotation's `groups` attribute.* `ConstraintDescriptor.getGroups()` adds an interface's
  implicit group to its `Default` constraints. The provider adds that group to a composing constraint's attribute too,
  so with no exact match a violation goes to the largest named set holding `Default` that differs only by the model's
  interfaces.

A model whose `@GroupSequence` redefines `Default` reports a sequence constraint twice when both groups are asked for;
this is documented, not handled. A group the change set cannot name is `MQ3308`. The starter gives each context's
`Validator` to the validator instances Spring creates, looked up on first validation; with several and no primary, or
none, the default factory is used, and only the former is logged. The context's own beans decide first: a parent counts
only when the context has none of its own, at each level, so several without a primary never fall through to a parent's.
The lookup holds no lock of the starter's own, which could deadlock with Spring's singleton lock.
→ `api/14` R-WRT-21, `processor/31` R-GEN-23, `processor/32`, `integration/50` R-SPR-24, AC-WRT-50, AC-GEN-58,
AC-SPR-34, AC-PROC-81.

**D-402 — Values that reached SQL text or bound by the wrong type (M52.14, 2026-12-23).**
- A raw operand of `coalesce`, `nullIf`, an arithmetic node or `concat` renders, under inline value handling only, as an
  explicit parameter through `ValueOperands#valueOperand`, typed by the node's type and by the column the provider
  infers from, so it binds as under the default setting. Under the default setting it renders as before, the provider
  typing its own parameter, so no SQL changes. Grouping by such an expression keeps working: Hibernate renders the group
  key by position, so the second parameter is never compared.
- Which column, measured on 6.6 and 7.4: beside `coalesce`, `nullIf` and `concat`, and compared by a filter or a
  `having` comparison, the first operand's, at any depth of `coalesce`, `nullIf` and `round`; arithmetic, `negate` and
  `concat` as a nested sibling take none over, and beside arithmetic only the sibling itself types. An aggregate
  compared takes its argument's for `min`, `max`, `firstBy`, a `sum` of the argument's own type and a `round` of these;
  `count`, `avg` and `sumAsLong` over a narrower type convert nothing. An ignore-case filter infers none: it compares
  with `lower(...)`. That column's path is rendered again, which adds no join and no bind.
- With no such column (a function, a sub-query, a value or a parameter first, a `CASE`) the value binds by its class
  where R-FLT-21 allows, else `MQ1502`.
- One structural rule covers `CASE`, the same on every line: a value beside, or compared with, an expression that is or
  holds a `CASE` (reachable through `coalesce`, `nullIf`, `round`, `CASE` or an aggregate) is `MQ1502` where any column
  the expression reads in a result or a fallback converts. A `when` condition's columns don't count. The rule lives in
  the engine and asks `OperandBinder#converts` about column paths only. So a `CASE` over plain columns binds by class,
  and 6.6 refuses some comparisons that bound before: compare the columns, or put the condition in the filter.
- Rejected: mirroring the provider's type inference through a `CASE` in the binder. Which `CASE`s convert differs by
  line, by the order of the results, by nesting and by the functions between, and each attempt left shapes that bound
  unconverted and returned other rows. A refusal is safe where that guess is not.
- With no operand binder (a Hibernate line other than 6.6 and 7.4) nothing types a parameter by a column, so a value
  beside, or compared with, a `coalesce`, `nullIf`, `round` or `CASE` that reads a column, or an aggregate of one, is
  `MQ1502` naming the missing binder, whether or not the column converts. A direct column and a function's result,
  which the default setting does not convert, keep binding by class (AC-FLT-36). A `concat` of a converted column and
  a raw value is such a direct column: by class, the value is not converted there as the default setting converts it.
- A binder that throws from `converts` is `MQ1502`, the cause kept.
- `DayOfWeek` and `Month` are enums in `java.time`, so the enum rule is checked before the package: `MQ1502`, not an
  ordinal bound.
→ `api/10` R-COL-18, `api/12` R-FLT-08, R-FLT-21, `vendor/40` R-VND-24, AC-FLT-35, AC-FLT-47, AC-FLT-49.

**D-403 — Writes, lifts and the where-split probe (M52.14, 2026-12-23).**
- An update or delete binds only the `Expr.value` and operator parameters its statement holds, as a read does: an `or`
  that holds for every row drops branches that already bound. Their criteria statements list no parameters and their
  `Query` lists wrappers of its own, so the executor asks the `Query` for each recorded parameter's value and skips one
  refused with `IllegalArgumentException`. A held parameter left unbound would still be refused at execution.
- `named(...)` keeps a lifted column's lift and child correlation. `withTable(...)`, and the re-rooting of a nested
  model's column, throw `MQ1310` on a lift rather than make it a column of the inner query.
- The throwaway statement of R-EXE-16 renders each entity join as a stand-in root under the join's key. Joined sources
  stay the statement's, since nothing joins below a CTE. A semi-join keeps the statement's own node: the join it makes
  below an entity join is the one its terms read. A to-one there renders as an inner join, so a row whose to-one is null
  is lost: a known defect, with its own fix to come.
*Amended by D-404:* the defect is fixed; that to-one is joined on the statement and correlated into the sub-query.
→ `api/12` R-FLT-17, `engine/20` R-EXE-16, `reference/90` §2, AC-FLT-48, AC-WRT-51, AC-EXE-34.

**D-404 — A to-one below an entity join in a semi-join is joined on the statement (M52.24, 2026-12-23, amends D-403).**
- **Cause.** The sub-query made the to-one on the statement's entity join but was its only reader. Hibernate 6.6 and 7.4
  both render an outer join that only a sub-query reads as an inner table of that sub-query, so every row without a
  target failed the whole term, an `or`'s other branches included.
- **Choice.** The join is made in the statement's own context, with the type and the join filter it has there, or shared
  if the statement already has it, and read through `Subquery.correlate(Join)`. This is plain JPA and changes no other
  semi-join's SQL. The join is to-one, so it repeats no row: the count stays `count(root)`, with no `distinct`, and
  the paging and export guards see no to-many join. An `INNER` to-one is `LEFT` under an `or` or `not`, as in a plain
  join. A locked read of such a query was `MQ2211` for its entity join before, and still is.
- **Rejected.** A second entity join in the sub-query, correlated by equality, loses a row whose `LEFT` entity join found
  nothing, since `null = null` is not true. Keeping such a statement off the semi-join brings the duplicate roots back,
  which paging and export would then have to refuse.
- **Writes.** An update, delete or insert-select binds no entity join, so a column below one is `MQ1003`.
- **Still open, each with its own fix to come.** `exists(path)` and `notExists(path)` whose own path starts below an
  entity join lose rows, with and without a semi-join: that path is an `INNER` join made on the statement. So does any
  nested sub-query whose own terms read an `INNER` to-one below an entity join, such as a custom predicate inside
  `exists(items, …)`. The per-parent reference of a correlated child (R-FCH-25), which only checks the rounds and
  serves no read, loses a child whose to-one below its entity join is null when a correlation that joins no collection reads it.
*Amended by D-405:* the three cases under "Still open" are fixed.
→ `engine/20` R-EXE-16, `reference/91`, AC-EXE-35.

**D-405 — A sub-query's own to-one below an entity join restricts it alone (M52.25, 2026-12-24, amends D-404).**
- **Cause.** The path of an `exists(...)`, and an `INNER` to-one a nested sub-query reads, were `INNER` joins made on
  the statement's entity join, since portable JPA cannot correlate an entity join. They dropped every row without a
  target before the `exists`, `notExists` or `or` was evaluated, on Hibernate 6.6 and 7.4 alike.
- **Choice, for reads.** The to-one is a `LEFT` join on the statement, shared if the statement has it, correlated as
  D-404 does, and the sub-query asks for the joined entity by `is not null`. That reads the joined table's own id on 6.6
  and 7.4, for a single, embedded, `@IdClass` and derived id and behind a `@JoinTable`, so a target that an `on(...)`
  condition refuses is absent. The join is to-one, so it repeats no row and no count, paging or export guard changes.
  An existing `INNER` join of the path is shared, since its rows are required already.
- **The `from` of an `exists` path.** With correlations alone it has none, and Hibernate renders an empty one, which no
  database accepts, once a term reads an embeddable. So an `exists` path with terms of its own has the entity join's
  entity as a root, equal to the entity join. Any term counts, since a custom predicate may read an embeddable unseen;
  the cost is one primary-key lookup. An enabled Hibernate `@Filter` changes nothing there: it applies to an entity
  join as it does to a root, so the row is there whenever the entity join found one. The to-one itself follows the
  filter as any to-one join does, which ignores one that does not apply to a load by key, so the `exists` agrees with
  the join and with the same `exists` from the query root.
- **`RIGHT`.** A sub-query's own path declared `RIGHT` is read as `INNER`. As a `RIGHT` join on the statement it dropped
  the rows without a target and added one for each target no row has. A path that `outer.column(...)` lifts is the
  enclosing query's own, which a lift may not restrict, so `RIGHT` is read as `LEFT` there.
- **Choice, for the per-parent reference** (R-FCH-25). When the child binds an entity join, its correlation renders over
  a second root, as D-404's semi-join does. The reference serves no read; it only checks the rounds in tests.
- **Rejected.** `is not null` on a path to the target's id: Hibernate reads an embedded or derived id there as the
  foreign key, which can be partly set without a target. A fresh root in place of the statement's join: it would need
  each `on(...)` condition and later step repeated there. A fresh root of the target as the `from`: an enabled `@Filter`
  hides a root's row but not a to-one's, so `notExists` returned a row whose to-one the same query selects.
  Keeping such a query off the semi-join: the loss is the same without one. For the reference, correlating the to-one
  into the parent's sub-select: the semi-join it already used for a correlation on a collection keeps the rows. A
  to-many path joined on the statement: it would multiply rows past the guards, so it stays `MQ1911`.
- **Effects.** An `INNER` path that a nested sub-query reads while a `joinFilter` binds the same path declared `LEFT` is
  now `MQ1912`, as it is inside an `or` (D-194); it lost rows silently before. An `exists(...)` over an embeddable below
  an entity join is true only when the entity is there; it was always true.
*Amended by D-406:* every lifted path reads `RIGHT` as `LEFT`, not only one below an entity join, and shares a `RIGHT`
join that the statement's own reads make.
→ `engine/20` R-EXE-16, `api/12` R-FLT-11, R-FLT-12, `reference/91`, AC-EXE-36.

**D-406 — A lift never restricts the enclosing query, and a nested `exists` on its path reads that row (M52.26,
2026-12-24, amends D-405, D-150, D-112).**
- **An entity join's own column, cause.** Lifted by `outer.column(...)`, it needs `correlate(...)` of an entity join,
  which portable JPA has not: Hibernate 6.6 threw `ClassCastException` and 7.4 ran it unchecked. The check compared
  only the entity the path starts at, so it let through an entity join of the query's own root type.
- **Choice.** `MQ1311` at definition, in `column` and `reference` alike. A path below the entity join still lifts, its
  target's id and an embeddable of the entity join included: both are joins below it, which correlate right on both
  lines, present or absent. A correlated child's lift keeps the plan's `MQ1711`.
- **A lifted `RIGHT` path, cause.** The lift made the `RIGHT` join on the enclosing statement, which dropped the rows
  without a target and added a row for each target that no row has. `notExists` kept 166 orders of 3500.
- **Choice.** A lifted `RIGHT` step is a `LEFT` join, from every root. When the statement's own selection, order,
  grouping or filters need that `RIGHT` join, the lift shares it, and the rows it adds, whichever resolves first. The
  statement's own reads are learnt from a throwaway rendering, since a filter is a lambda, and only once a lift meets
  a `RIGHT` step. The body of a source, and a correlated sub-select whose own sub-query lifts from it, follow the same
  rule. A lift from the filters of a path `exists`, of an `in(...)` sub-select or of an insert-select's source shares a
  `RIGHT` join only when it is resolved first; the two differ only for a row that the join adds.
- **Every read joins what `list` does, cause.** Counts, keyset and offset pages and exports resolve a selected value's
  columns again once the statement is built, to look for a to-many join. By its declared type, a path that a lift or an
  `or(...)` inside the value read as `LEFT` was joined once more, as `RIGHT` or `INNER`: of 5000 orders, a count beside
  a lift found 1666. So was one below a step that the statement also joins `INNER`, whose join the build had made below
  the `LEFT` one, and a treat of it, which narrowed the `INNER` step to the subtype.
- **Choice.** The build records the node each declared path and treat was read by, and a built statement resolves the
  path to that node, looking for no join again. When the build made several, it is the one read outside every
  `or(...)`, `not(...)` and lift, which a plain order column and its keyset bound read too; else the first. A path the
  build never read is joined by its declared type. The count of a statement with a treated node, which is built afresh,
  joins each path that a selected or ordered value reads as the selection joins it.
- **New refusal.** A `joinFilter` on a path declared `LEFT` beside a lift of the same path declared `RIGHT` is
  `MQ1912`, as an `INNER` path inside an `or` is (D-194): both are the filtered join under another key. It returned
  wrong rows before.
- **A nested `exists` on the enclosing path, cause.** Its sub-query held only a correlation. Hibernate renders no
  `from` for one, and an empty one, which no database accepts, once a term reads an embeddable. It also renders every
  join below a correlated join as `INNER`, so a `LEFT` path in an `or` dropped the enclosing row. An `exists` on an
  embeddable had both defects from the query root, and one level below its entity.
- **Choice, the `from`.** A sub-query with terms and nothing but correlations has the enclosing query's root entity
  as a root, equal to the enclosing root: one primary-key lookup. An enabled `@Filter` cannot empty it, since it let
  the enclosing root's row through already. For a `through` child it is the root the child is joined from. A sub-query
  below an entity join keeps the entity join instead (D-405).
- **Choice, an outer join.** A `LEFT` or `RIGHT` path below the row starts from the row found again: the root above,
  joined along the enclosing path, and equal to the enclosing row. A row of an element collection has no id to be
  found by, so its to-one is a `LEFT` join of the enclosing `exists`, which repeats no element, and is correlated.
- **Choice, below a treat of the row.** The row found again is treated again, and its id is read untreated beside it
  (`is not null`), as the hidden root id is (R-COL-35): read only as the subtype, Hibernate narrows the row to it and
  drops a row of another type. Hibernate's own treat table still refuses such a read as `MQ4016`.
- **Writes.** The nested sub-query now reads the write's target table, so such a write runs key-first where the
  database cannot do that (R-WRT-11).
- **Rejected.** For the `from`, the path's own entity equal to the enclosing row, as D-405 rejected it below an entity
  join: an enabled `@Filter` of a child or a to-one hides that root's row, and not the join's, so the nested `exists`
  was false for a row the enclosing one found. The terms in the enclosing sub-query, with no `exists` of their own: a
  path that a custom predicate walks is an `INNER` join JPA makes unseen, and it would drop the enclosing row. Always
  finding the row again: it costs a join per step where no term needs one. For the entity join's column, a second root
  equal to the entity join: it would run, but a column of the query's root or of a to-one below says the same.
- **Unchanged.** An `exists` with no terms, a nested one with a join of its own, and one whose path is a treat keep
  their SQL.
*Amended by D-407:* a built statement resolves no path it never read, by its declared type or otherwise, and an
`in(...)` sub-select and an insert-select's source share their own `RIGHT` join in either order.
*Amended by D-429:* In a path `exists` with a custom predicate or operator, find the enclosing row again
before the first join, including beside an entity join. Keep the correlation for an element, a path
through a treated root or a row reached through a map or list.
→ `api/12` R-FLT-11, R-FLT-17, R-FLT-27, `engine/20` R-EXE-16, `reference/90`, `reference/91`, AC-FLT-50.

**D-407 — A built statement gains no join, and no result depends on which term came first (M52.27, 2026-12-24, amends
D-406, D-154, D-156).**

*Amended by D-432:* The declaring entity also matters for direct basic columns.

- **A join after the build, cause.** A count, a page or an export resolves a selected value's columns again once the
  statement is built, to look for a to-many join. An empty `in(...)` or `notIn(...)` reads no column (R-FLT-02), so
  inside a `CASE` or a correlated value its path had no join, and looking made one, by its declared type. Over an
  `INNER` or `RIGHT` to-one, `count` found 1666 of 5000 orders, and offset, keyset and primary-key-first pages and
  exports lost the same rows; over a to-many, `count` found 20000 and key-based reads refused with `MQ2204`.
- **Choice.** Once built, a statement resolves a path to the node the build read it by, and any other path throws an
  `IllegalStateException` naming the path and the statement. It is an engine defect and never a user's, so it has no
  `MQnnnn`. A look at the joins (`JoinContext#builtNode`) finds the node or nothing, and nothing means that the column
  repeats no row. An empty `in(...)` over a to-many column inside a `CASE` is therefore no longer `MQ2204`: the
  statement has no such join, so R-PAG-13's condition does not hold. Every context an executor holds is closed so: a
  model query's, a child's and its parent's, a value or map load's, a source body's, a write's and its key select's.
- **No exception to it.** A primary key, a tie-breaker and a keyset bound are selected or ordered, so the build has
  read them, and no page or key read needs a join of its own.
- **The count of a treated root.** It stays a statement of its own (D-154), and its row-changing joins are now the
  content statement's, path by path and by type. It cut a `LEFT` path at its first treated node, so it missed a
  `LEFT` to-many join below one: a count found 5 rows where `list` returned 7. It joins a path up to its last to-many
  join now. The check before the statement (R-VND-26) takes that part of the path from the same rule, so it asks the
  renderer about each treat the count joins: over a hierarchy the renderer refuses, a count is `MQ4016` as `list` is.
- **The path below the treat.** The site of a treat a count joins now carries the path it joins below it, where it
  carried none, so the renderer sees a foreign key that another subtype maps too: a count that joins through one,
  `INNER` or `LEFT`, is `MQ4016` as `list` is. The check finds a step's attribute as the build does, on the declared
  type or, as Hibernate 6.6 joins it, on its subtypes. A step no type declares counts as to-many, so the renderer is
  asked rather than passed by, and is left out of the site's path, so the build reports it as `MQ1002`. A step that
  subtypes map to different types keeps its name, so the renderer refuses it as it does for `list`. Hibernate 6.6 can
  join the first one it finds, and only the preflight, which an offline dry run skips, refused that count.
- **What a path shares.** The renderer took every column of the path's first attribute, so the rule for a shared
  foreign key also refused paths that share none. Below an embeddable, the columns are those of the component the path
  names, and a join of the embeddable itself goes through none. A one-to-one without a foreign key of its own (the
  inverse side, or one on the id) joins on the id, which a bank transfer has as a card does. It is safe as a join of the
  treat itself, not because it maps no column but because Hibernate puts the subtype in its `ON`. On both lines, `list`,
  filters, a source body and every count of such paths return native SQL's rows, with rows of both subtypes, also where
  the one-to-one's foreign key refers to the root.
- **Below an embeddable nothing is restricted.** Hibernate writes the subtype only for a join or column whose left side
  is the treat, and it never renders an embeddable's own join. A read below one is right only where every other row has
  null, and the rows decided which do, on both lines. `SINGLE_TABLE`: right for a column no other entity maps, a to-one
  on one, and a one-to-one whose inverse side is typed as the subtype; wrong for one typed as the root, one on the id
  and a collection, `LEFT` (another type's label for null) and `INNER` (its row listed and counted). `JOINED`: right for
  all of these, because the subtype's own table has the id and the columns. An embeddable a supertype declares: wrong on
  both, for its columns too. `TABLE_PER_CLASS`: the preflight refused every one. The wrong ones are `MQ4016`, also those
  that ran before, and `TABLE_PER_CLASS` is refused by the check, so an offline dry run says so too. A collection is
  refused whatever types its inverse side, and a formula on every strategy, because no rows were run for them.
- **An attribute that two deeper subtypes declare.** Two that map one name to one entity counted as one attribute. By a
  foreign key each, 6.6 refuses to translate the join, but only the preflight said so, and not to an offline dry run. By
  an inverse one-to-one each, 6.6 joins one of the two: on `JOINED` the other subtype's rows had null, or were dropped
  with `INNER`, and on `TABLE_PER_CLASS` a row of a type with neither had a value. The check tells attributes apart by
  the type that declares them now, and refuses such a join by name. A treat of the join is `MQ1002`, as it was: it needs
  the declared type, which has no such attribute. One from a common mapped superclass is one attribute, but has a
  foreign key for each entity, so 6.6 refuses it in the preflight, and on `TABLE_PER_CLASS` the renderer does first;
  7.4 finds no attribute of a deeper subtype (`MQ1002`).
- **An attribute that one deeper subtype declares.** 6.6 restricts its join to the treated type, not to the one that
  declares it. On `JOINED` its own table keeps the rows right. On `TABLE_PER_CLASS` a row of the treated type showed what
  refers to its id, and a sibling's row what its own attribute on the same column refers to. The renderer refuses those
  two there, and admits a foreign key no other entity maps, which reads as SQL.
- **Term order.** A lift in an `in(...)` sub-select, in an insert-select's source and in the key select of a write or
  of a chunked insert-select shares the `RIGHT` join that statement's own terms make, whichever comes first, learnt as
  the enclosing statement's is (D-406). By the order, a plain `not` over the `in(...)` lost every row, an insert wrote
  other rows, and a key select threw `MQ2201` for a row without a key.
- **A path `exists` needs nothing.** Its sub-query keeps the enclosing row alone, so a row that a `RIGHT` join adds,
  the only one where the two joins differ, is never found. It keeps its SQL.
- **Rejected.** A named way to join after the build, for a page or key read: none needs it, and it would leave the
  defect a door. Resolving the path as `LEFT` after the build: it repeats a root over a to-many, and still changes a
  statement that was checked. A refusal of the lift beside a `RIGHT` read: the shape has one right answer.
- **Unchanged.** The count of a treated root counts the root's id (`api/13` R-AGG-19), so not a row without a root
  that a `RIGHT` join adds.
→ `api/10` R-COL-35, `api/12` R-FLT-27, `engine/20` R-EXE-05, `engine/21` R-PAG-13, `vendor/40` R-VND-26,
`delivery/60`, `reference/91`, AC-EXE-37, AC-EXE-38, AC-FLT-51.

**D-416 — Annotation pairs, generated names and model shapes the processor refuses (M52.16, 2026-12-24).**
- **Pairs.** Beside D-384's codes, `@Transient` with `@Column`, `@PrimaryKey`, `@Join`, `@ExcludeFromDefaults` or
  `@Subtype` is `MQ3204`, as `@Aggregate @Transient` already was. On a source model `@Discriminator` (`MQ3034`) and
  `@Depth` (`MQ3037`) refuse `@Transient`, and a `@Column` that names no `converter` or also names `attribute`, `treat`
  or `entityJoin`; the converter is the one member that takes effect there. `@ExcludeFromDefaults` beside `@Aggregate`
  stays legal, as D-47 documents, and so does it beside `@PrimaryKey`, where it changes what `DEFAULT` holds. `@Depth`
  with `@Computed` is `MQ3037`.
- **A discriminator outside a source** is `MQ3034` on every model kind. It was silent and skipped the attribute check.
- **Generated names.** A class name Java refuses, the model's own qualified name, its change set's name or the
  qualified name of a class the compilation has source for is `MQ3015`; one equal to the model's in another package or
  enclosing type only is legal. Two annotated models
  generating one qualified name are `MQ3023`, as bound ones are: on each in one round, else on the later one.
- **Shapes.** A private model, or one in a private type, is `MQ3024`; an abstract or inner read model is `MQ3008`. An
  update or insert model that is abstract or inner stays legal: its generated class never constructs it.
- **Options.** `-Amodelquery.prefix` or `.suffix` with no `=` is absent. It named the class `nullOrderView`.
- Breaks: models that carry such a pair, name or shape stop compiling.
→ `processor/30` R-PROC-04, R-PROC-20, R-PROC-51, `processor/32`, AC-PROC-82–84, AC-GEN-59, AC-GEN-60.

**D-417 — GraphQL connections, errors, enums and seams, and a null set on a join (M52.17, 2026-12-24).**
- **Connection selection** (amends R-GQL-05). Fields the connection does not read, `nodes` included, are `MQ1323`
  before SQL: the adapter would answer them from rows it never projected. `nodes` is not mapped; a later release may.
  A field with its own data fetcher is refused too, since the adapter can't tell that it reads no node.
- **Arguments** (amends R-GQL-04). Another scalar type is `MQ1322`, not a `ClassCastException`. No startup check.
- **Logging** (amends R-GQL-08). `handler()` logs internal errors once; `toError` does not.
- **Seams** (amends R-GQL-09). `graphql` reads a listed set of `@EngineFacing` members, so it runs at `jpa`'s exact
  version; ArchUnit enforces the list.
- **Enums** (amends R-GQL-03). Every Java constant must be an SDL value.
- **Null set on a join** (R-JSN-05). No code change: `FieldIndex.selectedIn` already refuses a `null` set for a
  root, a join and a child, and a model with a child must declare `@Selected`. AC-JSN-09 pins it.
- Breaks: connection selections and SDL enums that were accepted now fail.
→ `integration/51` R-GQL-03–05, 08, 09, AC-GQL-20–22, `integration/52` AC-JSN-09, `SPEC.md` INV-7, `delivery/61`.

**D-418 — Matchers, child navigation, empty assertions and the mark on replayed calls (M52.18, 2026-12-24, amends D-104,
D-138 and D-223, extends D-389).**
- **Matchers** (amends R-INS-07). `FilterMatchers` gains the four null-safe and two entity-type operators, and a test
  walks `Filters` by shape so a later operator cannot go without one. Entity types match as a multiset.
- **Navigation** (amends R-INS-06, D-104). `ChildQueryAssert` gains `child`, `values`, `map` and `joinPlan`, and
  `QueryAssert` `joinPlan`, returning a `JoinPlanAssert` typed to the joined model, since a load under a join plan has a
  field of that model. `test` may also call `FetchPlan.joinPlans`, `JoinPlan.field` and `JoinPlan.plan` and hold a
  `JoinPlan`; ArchUnit's list says so. Rejected: `child` accepting a joined model's field directly, which its type
  cannot express.
- **Empty assertions** (D-389). `selectionContains()` and `fetchSelectionContains()` with no field fail.
- **Replay marks** (amends D-138, D-223). A replayed write reads the sweep's facts of its definition, and a read is
  marked by what its method can send: `export` and the returning writes always; an offset `page` above the
  `primaryKeyFirst` threshold; `one(q, key)` with `verifyMissing`; `byKeys` with key groups or distinct keys that may
  take a further round. Every other read, `[count]`, `ONLY_COUNT` and `count` among them, is one statement and never
  marked, whatever the query. In the sweep and the replay alike a split by size is marked: a keyed `update` or
  `delete` whose distinct keys may take a further statement, and a values insert with more rows than the executor puts
  in one (`maxValuesRows()` and the bind limit). The key rule is one helper: more than half the largest power of two
  within the profile's IN-list and bind limits per key column. It is a "may": own binds above half the budget split
  fewer keys, unmarked, and some keys above it take one statement. The row rule is the executor's count from public
  facts. A test walks the executor's methods, so a new
  one needs a rule, and another pins the key count to the executor's round, which `portability` cannot call.
  `portability` reads `ModelQuery.keyGroups` and `KeyGroups.verifiesMissing`, both `@EngineFacing`: it runs at `jpa`'s
  exact version (D-139), it already reads a fetch plan's `@EngineFacing` loads (D-224), and no list names what it may
  read. Rejected: marking every replayed call, which says nothing; and reading further statements off the stub, which
  stops at the first.
- Breaks: assertions that named no field fail, and report lines gain the mark.
→ `api/16` R-INS-06, R-INS-07, R-INS-12, R-INS-15, AC-INS-36–42.

**D-419 — Every read of a path agrees, by enumeration (M52.28, 2026-12-25).** M52.24 to M52.27 each fixed a combination
of join type and reading site that no test had, and in most of them `list` was as wrong as the count beside it.
- **What is enumerated** (R-QA-19). Five kinds of path: a to-one, an embeddable, an entity join, a treat of the root and
  a treat of a path, the treats on `SINGLE_TABLE` and `JOINED`. Each step is `INNER`, `LEFT` or `RIGHT`, over one to
  three steps. Twelve sites read a path: the selection, a `CASE`, the order, a selected lift, a filter, an `or` beside
  a root column, one beside a to-many column, an `exists`, two that nest one, a custom predicate in a to-many `exists`,
  and an `exists` whose correlation lifts the path. A query has each site alone, each pair on the whole path, and each
  with each on every prefix. In a case that reads a treat, two sites are narrower: the `CASE` has the path in a result
  only, not in a condition, and the `or` beside a to-many column asks for that by `exists`, since a statement with a
  treat joins the to-many itself. The rows are a few by hand: each step finds a target, none and one its `on(...)`
  refuses, and some targets are no row's.
- **What each case compares.** `count`, every `CountMode` with and without primary-key-first, both keyset walks, each
  export, `byKeys` and `first` return `list`'s rows, and a root-id count makes `list`'s joins, except beside an
  untreated `or` with a to-many column, whose semi-join such a count joins instead. Where the order is by a treated path
  the keyset reads are `MQ4016`, whose condition is an `or` that R-VND-26 doesn't admit. `list` itself is held to other
  queries: `exists` and `notExists` split the rows; an `exists` of an `or` is the `or` of two; an `or` is the union of
  its branches, for a path without a `RIGHT` step; a selected value changes no key; the order of two terms changes
  nothing; an `INNER` or `RIGHT` step lists what a `LEFT` one does where the target is there. It is sorted as asked, by
  the ordered columns selected beside it, nulls last. The rows that a `RIGHT` join adds have no root to compare by, so
  the test works them out from the fixture's own rows. 24 shapes also list the rows of SQL written by hand, on every
  vendor, those with an order in that order.
- **An `or` over a `RIGHT` path.** Declaring a step `RIGHT` is the caller's choice of join, and an `or` or `not` turns
  only `INNER` into `LEFT` for a path that one of its terms reads itself. So a row without a target is not listed,
  whichever branch it matches. A lifted one is `LEFT` (R-FLT-27), so such a row stays. R-FLT-10 says so now.
- **Refusals and floor.** A kind states which shapes are refused, by which code and rule, and every read of such a query
  is refused with that code. An entity join's refusal comes when the query is built, before any read. One read may
  run where `list` is `MQ4016`: a count selects and orders nothing (R-EXE-05), so it runs where the treat is refused
  only in a selected `CASE`, or in a selected lift whose path is `LEFT` at every step, and then it returns the rows
  that the joins it keeps leave. That is 1,399 of a treated path's refused cases and 258 of a treated root's, for each
  strategy. The number of cases that run has a floor, and the refusals of each code and the cases of each known defect
  an exact count, so neither a new refusal nor an exclusion passes unseen.
- **Counts**, the same on Hibernate 6.6 and 7.4, two to three minutes on H2. The last column is defects 1
  and 2 below. Such a case runs too, and must list every right row and at least one more, each with the target that the
  defect wrongly finds; a count is above the right one, by no more than the roots with such a target. Defects 3 to 5 are
  pinned as expected results inside agreeing cases and stand under "Agree". So the fix of any of the five shows:

| Kind | Agree | Refused | Wrong by a known defect |
|---|---|---|---|
| To-one | 9,501 | 0 | 87 |
| Embeddable | 9,588 | 0 | 0 |
| Entity join | 15,943 | `MQ1302` 270, `MQ1304` 3,030, `MQ1311` 2,220, `MQ1911` 569 | 0 |
| Treat of the root, for each strategy | 1,890 | `MQ4016` 3,990 | 0 |
| Treat of a path, `SINGLE_TABLE` | 2,070 | `MQ4016` 19,764 | 0 |
| Treat of a path, `JOINED` | 1,924 | `MQ4016` 19,764 | 146, and the count of 109 of the refused |

*Amended by D-426:* The 87 cases of defect 1 now agree. The to-one row has 9,588 agreeing, 0 refused and 0 wrong
by a known defect. All other counts stand. The enumeration reaches neither open case in D-426. Its custom
predicate asks only `isNotNull` in a single to-many `exists`, so it misses both a deeper nested path and a
missing null-extended row.

*Amended by D-429:* Include a custom `isNull` in a to-many `exists` as the thirteenth site. R-QA-19 gives
the new counts. All 42,893 previously agreeing cases still agree and 6,603 more agree. A missing prefix
has no target of any subtype at the treated step. No defect gains a case. There are now 25 shapes compared
with hand-written SQL. The deeper nested reads are covered separately by AC-FLT-53.

- **What is left out, by rule and never by a seed.** Of the 27 lists of three join types, the 14 with at least two
  `INNER` or two `LEFT` run; a to-one and an embeddable path without a condition stop at two steps. A query has at most
  two sites, the first on the whole path, and a pair on the same step runs in one order, except that the term-order
  relation runs both. Entity joins are at step one, step two and both, not at step three or three in a row, with a
  condition at step one only. Treats are at the root, step one and step two, with a condition at the first two only; no
  path has two, none is of a to-many or below an entity join, and none has an embeddable below it
  (`TreatMappingVariantsTest` has those). `TABLE_PER_CLASS` is out, and so are sites of `ne`, `notIn` and `isNull`.
- **Proof on the old code**, H2, Hibernate 6.6, each commit with this suite copied in, as first run: before `list`'s
  order, the rows a `RIGHT` join adds and every read of a refused case were checked. Cases that listed wrong rows, apart
  from those that failed to run (an `exists` rendered as `from  where`, a failed assertion inside Hibernate, a
  lifted entity join's `ClassCastException`) and 223 refused by another code than today's:

| Code before | Wrong rows | Failed to run | What the commit fixed |
|---|---|---|---|
| M52.24 | 4,305 | 7,079 | an `or` beside a to-many column drops a row whose to-one below an entity join is null |
| M52.25 | 3,894 | 7,079 | `exists`, `notExists` and an `or` with one, on or over a path below an entity join, lose rows |
| M52.26 | 729 | 6,335 | a lift of a `RIGHT` path, selected or in an `exists` or `notExists`, drops and adds rows; counts and pages beside one differ from `list` |

  A commit's own part is the difference between its row and the next, counted in cases: M52.24 left 411 fewer with wrong
  rows, M52.25 3,165 fewer and 744 fewer that failed to run. Today's code has none beside the known defects, so M52.26
  and M52.27 account for the last row.

  Two gaps closed on the way. The defect of M52.24 failed no relation until an `or` was compared with its branches,
  and no site had the `notExists` of M52.26's report until a filter's `exists` lifted the path. No case with a treat
  failed on any of the three.
- **Proof of the order and of the added rows**, on today's code, over the to-one and the entity join paths. With the
  order by a path turned descending, 4,282 of the 4,404 cases that have one fail and no other does; the rest list a
  single code, which either order sorts alike. With each to-one's `RIGHT` join rendered `INNER`, 3,413 cases fail, among
  them every selection, `CASE`, order and filter that stands alone over a `RIGHT` step.
- **Open.** The suite found five defects in today's code, on both Hibernate lines. None is fixed here. The test
  pins each by a named rule and an exact number of cases:
  1. **A condition lost** (`losesCondition`). A custom predicate inside a to-many `exists` that reads an `INNER` to-one
     of the root lists that join in the sub-query's `from` without its `on(...)` condition, so too many rows match.
     A `LEFT` first step keeps the condition. Another site hides the loss where it drops the rows without that target
     from the query itself: any site but an `or`, and an `or` through a `RIGHT` step. 87 cases. *Fixed by D-426*
  2. **Other subtypes kept** (`keepsOthers`). On `JOINED`, a `RIGHT` join to a treat keeps the rows whose target is of
     another subtype, since Hibernate joins the subtype's table `LEFT` after it. A filter on the treat, or a later
     `INNER` or `RIGHT` step, drops them. 146 cases list them, some also as rows without a root, and the count that runs
     where `list` is refused includes them in 109.
     *Amended by D-431:* Refuse these lists and counts with `MQ4016`.
  3. **A refusal without a rule** (the `lone` cases). On `JOINED`, an `exists` of a to-one below a treated root is
     `MQ4016` as a branch of an `or`, though it runs alone, and `SINGLE_TABLE` runs both. 390 cases have one.
  4. **A step joined twice** (`joinedTwice`). Where an `or` and a lift read a `RIGHT` step below an `INNER` one, `list`
     joins the step twice, and a root-id count once. The lift reads a `LEFT` join of its own, not the `RIGHT` one that
     R-FLT-27 has it share. Rows with a root are right. In a row that the `RIGHT` join adds the lifted column is null: a
     selected count of its matches is 0, and `exists` drops the row. 28 cases, in 26 of which an added row is wrong. A
     `notExists` in place of the `exists` is right: it shares the join, and lists only the added rows without a match.
     *Amended by D-431:* Refuse two different reads of the step with `MQ1326`.
  5. **An added row dropped.** An `or` beside a to-many column is a semi-join (R-EXE-16), which finds a row by its
     root's id. A row that a `RIGHT` join adds has none, so it is dropped even where the branch on the path is true: 826
     cases without a treat. Rows with a root are right.
     *Amended by D-431:* Require proof that the filter needs the root or refuse with `MQ1326`.

→ `delivery/60` R-QA-19, AC-QA-13, `reference/91`.

**D-420 — Write guards: conflict keys, one foreign key under two names, `Date` assignments and a `NULL` version (M52.15,
2026-12-25).** What D-389 left open for its write lines.
- **When each check runs.** `MQ1808` stays at `build()`, so a conflict column's converter now runs there, and one that
  refuses a value is `MQ1308` at `build()`, not at the statement. Whether two columns are one foreign key needs the JPA
  metamodel, so that check runs on the definition's first execution, before any statement: `MQ1602` for an update and
  `MQ1804` for a `doUpdate`. An update of a to-one's id was `MQ1002` before a statement already, so there only the code
  changes. A `doUpdate` ran on MySQL, where the last assignment won, and failed on H2 and PostgreSQL.
- **When two names share a column.** Each name stands for the attributes its columns belong to: a to-one for its
  target's id attributes, each component of an `@EmbeddedId` or an `@IdClass`, an embeddable for its attributes, at any
  depth. Two names that have one in common write one column twice: `place.buyer` and `place.buyer.code`, `part` and
  `part.id.a`, and `spot` and `spot.x`, which an update ran on MySQL too. `part.id.a` and `part.id.b` are two columns.
  Only the checks and the order of the assignments use this; what is rendered is unchanged.
- **What that comparison does not cover.** It compares a to-one with its target's `@Id` attributes. A path through a
  to-one past that id, `part.name` or `parent.status`, is no column of the root for a `doUpdate` to assign,
  but this check does not refuse it. A to-one mapped by `referencedColumnName` to a column other than the id's is compared
  by the id all the same, so its two names are not seen as one column.
- **One assignment of several columns.** MySQL evaluates the `where` again for each column, so `part` assigned under a
  `where` that reads it could store half a key and drop the version increment. Such an assignment counts as all of its
  columns once the `where` reads any, so the rule for two assigned columns applies to it on every vendor. The message
  names the assignment; its attributes assigned one by one, with a `where` that reads one, run on every vendor.
- **A write assignment inside an embeddable the definition sets** is skipped, as one on the attribute itself is: the
  definition's value wins (R-WRT-49). It was written as well, which MySQL ran and the others refused.
- **A key column under its other name.** A `doUpdate` that assigns `customer.id` with the key `customer`, or the
  reverse, is `MQ1804` too: it rewrote the conflict key, on every vendor. The `where` rules count the two names as one
  column, so on MySQL an assignment to `customer.id`, or to one component of a composite id, renders after the others
  when the `where` reads `customer`; the assignments behind it, and the version increment, were lost.
- **What counts as an equal key.** Values are compared as written: converted, a `BigDecimal` by `stripTrailingZeros()`,
  an array by content. A `null` after conversion is SQL `NULL` and never conflicts. The collation of a text key stays
  the database's (D-64).
- **An insert's own columns are left alone.** `InsertColumns`, or a `set` beside them, that name one foreign key twice
  are not refused: every vendor rejects a statement that names a column twice, so no row is written wrongly.
- **What a `Date` assignment writes.** Hibernate 6.6 reports a `java.util.Date` attribute as its `java.sql` type, and
  7.4 as `java.util.Date`. The value is converted once per execution, beside the supplier's call, so every path gets it:
  to the reported type, or on 7.4 to the one that `@Temporal` names. Left a plain `Date`, 7.4 refused an insert into a
  `DATE` or a `TIME`, and stored a `TIME` an hour off where the zone's offset has changed since 1970. The insert support
  types the parameter of such a value by the value, since 7.4 takes a `Date` parameter for a timestamp. An attribute
  reported as `Date` with no `@Temporal` keeps the supplied value, since its storage is not known. Such an attribute
  also takes a declared `Timestamp`, a subtype, as it did.
- **A `NULL` version stays `NULL`.** `NULL + 1` is `NULL`, as in Hibernate's own `update versioned`. Rejected:
  `coalesce(version, 0) + 1`, which changes the SQL of every update to repair rows that were written outside the
  provider.

→ `api/14` R-WRT-13, R-WRT-16, R-WRT-34, R-WRT-37, R-WRT-49, AC-WRT-52 to AC-WRT-55, `reference/90`.

*Amended by D-421:* a `doUpdate` covers both shapes under "What that comparison does not cover": it refuses a path that
is no foreign key column of the root, and compares a to-one with the attribute its foreign key references.

*Amended by D-424:* model columns and assignments now share the stored type rule in R-WRT-14.

**D-421 — A `doUpdate` writes a foreign key column of the root, or refuses the path (M52.34, 2026-12-25).** Hibernate
renders an assignment in a conflict action without a join, so an attribute of a to-one's target became the root's own
column of the same name: `set(parent.status, "X")` wrote the root's `status`, and `set(byCode, 2L)`, with `byCode`
mapped by `referencedColumnName`, wrote 2 to the root's primary key, on every vendor and both Hibernate lines.
- **What tells a foreign key column.** The JPA metamodel does not show what a foreign key references, so the executor
  asks `ProviderSupport.foreignKeyColumn`, which now takes a dotted path: to a to-one inside embeddables, asked as
  before, and below a to-one (`byCode.code`), where `LOCAL_COLUMN` means that a foreign key column of the entity's own
  table holds the attribute. `model-query-hibernate` reads both from the mapping. No method was added, and the `MQ1004`
  checks still pass a to-one's plain name and get the same answers, except under a table per class (below).
- **What is refused.** A path that no foreign key column holds is `MQ1002`, as in a bulk update. A to-one by its
  target's id is `MQ1804` when the foreign key does not hold that id: `referencedColumnName` of another column,
  `@NotFound`, a `@SoftDelete` target and the inverse side, each of which wrote the root's id. The inverse side assigned
  as an entity, inside an embeddable, is seen by the `mappedBy` of its annotation; one mapped only in `orm.xml` is not.
  A to-one inside an embeddable is by its id when the column's type is not the target's: `place.agent` as a `Long` wrote
  the id into the column of the target's `code`.
- **Why such a to-one is not written.** Hibernate can write it from an entity reference only, and then reads the
  target's table to find the referenced value. A `setExpression` gives an id, which cannot become that value.
  `byCode.code` is a column of the root and was written correctly, so it stays writable, and the message names it.
- **A target the provider always joins.** Hibernate joins a `@SoftDelete` target in every read, and 7.x an
  `@SQLRestriction` one, so 7.x refuses a to-one to the latter and 6.x writes its key. An assignment of one as an
  entity, inside an embeddable, wrote the root's id as well and is `MQ1804`. The provider still answers `LOCAL_COLUMN`
  for the plain name of such a to-one and `JOINS` for the id below it, and that pair of answers is how the check tells
  it from a `@NotFound` or `referencedColumnName` one, which it answers `JOINS` for by name and which Hibernate writes
  from an entity. *Amended by D-423:* it answers `TARGET_JOINED` for both.
- **A foreign key with several columns.** Hibernate 6 renders the first column of an entity path for each column, so
  `setFromRow(lot)`, and a `setExpression` returning its `incoming`, stored the key (2, 2) for (2, 3); 7.x is right.
  `setFromRow` is expanded into the target's id attributes, one assignment each, on both lines; the `where` rules see
  them as before. An expression yields one value, which nothing can split, so it is `MQ1804`, on 7.x too, so that no
  form is written on one line and refused on the other. A path to the target's `@EmbeddedId` (`part.id`, or `part` at
  the root by its id's type) is one embeddable value, right on both, and stays written. A foreign key that references
  several other attributes than the id cannot be expanded, as no path below it is a foreign key column to Hibernate, so
  both are `MQ1804`; `set` and `setNull` bind each column and were right. The several columns are seen by the
  `@JoinColumn`s, or by the target's id where there are none.
- **A table per class.** An inherited to-one keeps the table of the entity that declares it, and each subtype's table
  repeats the column, so the provider accepts the key table of a supertype there. The `MQ1004` checks get
  `LOCAL_COLUMN` for such a to-one's plain name too, where they got `JOINS` and refused a statement that takes no join.
- **A provider that cannot tell.** The to-one and its target's `@Id` attributes are written, as the metamodel says. Any
  other path is `MQ1002`: nothing proves that the root holds it.
  *Amended by D-433:* M52.47 requires a reported width for a copy as one expression and M52.48 will
  refuse a value split into no parts even without a report.
- **The checks that compare names.** A path that passed is a foreign key column, so it is one column with its to-one,
  for an assignment made twice, a key column and the order of the assignments under a `where`. MySQL lost the status and
  the version of `setNull(byCode.code).set(status, "PAID").where(isNotNull(byCode))`, with `byCode` read as an entity.
  How many columns an assignment has under a `where` that reads it follows the foreign key, not the target's id. A
  composite reference to other attributes than a single id counted as one, and MySQL stored (2, 1) for (2, 3); it is
  `MQ1804`, naming the `@JoinColumn`s, as no path reaches them. A reference of one column to a target with a composite
  id counted as each id attribute and was refused; it is one column, which renders after the others as any that the
  `where` reads. The mapping's annotations tell both, so the answer is the same where the provider cannot tell.
  The bulk update's `MQ1602` check is unchanged, since `byCode.code` is `MQ1002` there.
- **An insert's own columns.** The provider refuses these paths there with an error of its own before any statement, so
  no row is written wrongly. They have no `MQ` code; a `doUpdate` that names one as well is refused first. *Amended by
  D-422:* a to-one by an id its foreign key does not hold is `MQ1801` there.

*Amended by D-439:* The destination of each rendered insert or conflict path through a to-one
decides this check. An unanswered destination adds no refusal.

→ `api/14` R-WRT-13, R-WRT-34, AC-WRT-53, AC-WRT-56, `vendor/40` R-VND-13, `reference/90`.

*Amended by D-433:* A copy rendered as one expression on the to-one itself also requires a reported foreign
key width of one. Assignments to id paths keep their existing rules.

*Amended by D-440:* A bulk `setExpression` of a key of several columns can run on 7.x where the mapping and
expression type meet R-WRT-57. "So that no form is written on one line and refused on the other" no longer holds.

*Amended by D-434:* A conflict value must cover the local key. Count its mapped columns in the predicate.

**D-422 — A to-one written by its target's id stores that key, or is refused by a code (M52.35, 2026-12-25).** Only a
root to-one with a plain id was handled: one inside an embeddable was `MQ1001` in an update and an uncoded provider
error in an insert, and one whose target has an `@IdClass` a `NullPointerException` on Hibernate 6, whose metamodel
reports no id type for it. The class then comes from the target's `@IdClass` annotation, and one mapped only in
`orm.xml` is not checked there.
- **By id or by entity.** A to-one inside an embeddable is by its entity when the column's type is the target's, as in
  D-421, and by its id otherwise. An update binds a reference either way, as for the root, which for a
  `referencedColumnName` of another attribute the provider loads to find the value, so `place.agent` by id stores the
  agent's code. An entity write sets a reference by the entity's id, never the instance given.
- **A composite key in an insert.** Hibernate binds a key by its class: an `@IdClass` has no mapping, and on Hibernate 6
  an `@EmbeddedId`'s class that another attribute maps too takes that attribute's columns. So the engine splits the
  value into its id attributes, at any depth, and writes each to its own path (`rack.batch.plant`), in insert-values, an
  insert-select's constants and a `doUpdate`'s `set`. R-WRT-30 still holds: no reference is made. A part is read as the
  provider reads it, so that a getter that changes the value stores one key on every write: an embeddable's by the
  member the metamodel reports, and an `@IdClass`'s, which has none, by a getter where the target's own id attribute is
  mapped by one, else by a field. The other kind is read where the key class lacks the first. A key that holds an entity
  in place of its id, or a property that cannot be read, is bound whole, as the provider takes it.
  `ModelInsert.valueRows` and `selectParameters` (`@EngineFacing`) take the metamodel for it, and so do `conflictBinds`
  and `conflictRepeatedBinds`, since binds are counted by column.
- **An id declared by a type variable.** For `Tag extends Base<Long>` with `@Id ID id` in `Base<ID extends
  Serializable>` the metamodel reports `Serializable`. The type is then the one the class declarations give the
  variable, and where they do not tell, any type the reported one is assignable from; another is `MQ1001`. The
  provider's insert binds such a value by the attribute's mapping, since Hibernate 7 wrote its serialized form. It takes
  no expression of the id's own type, so a `setExpression` stays `MQ1001` in a bulk update and an insert. Hibernate
  reports no attributes of an `@EmbeddedId` declared so, so an insert and a value of a `doUpdate` are `MQ1001` there,
  while a bulk update, `throughEntities()` and `persist` write it by reference. A `map` from a basic attribute to such a
  to-one stays `MQ1801`, since the reported types differ.
- **An expression is one value.** Hibernate 6 renders `setExpression(place.batch, stored -> stored)` as
  `in_plant = in_plant, in_serial = in_plant`, a wrong row; 7.x is right. A bulk update and an insert refuse it on both
  lines with `MQ1609`, and `set(column, id)` is the way out. A `doUpdate` keeps D-421's `MQ1804`.
- **A target the provider always joins.** A bulk update of a to-one to a `@SoftDelete` target, and on 7.x an
  `@SQLRestriction` one, wrote the root's own id as the foreign key, at the root too. It is `MQ1004`, told by D-421's
  pair of answers in the one check both share; `throughEntities()` stays allowed. *Amended by D-423:* told by
  `TARGET_JOINED`. A `@NotFound` one is written right.
- **What an insert refuses.** An insert has no reference to bind, so a to-one by an id its foreign key does not hold is
  `MQ1801`, naming the attribute it references, a column of the root an insert writes. By its entity one inside an
  embeddable is written whatever its foreign key references, unless the provider joins the target (`@NotFound`, or
  always), which Hibernate then does in the insert's own target and refuses: `MQ1801`, a composite key and a root to-one
  included. In an insert with a `doUpdate` the clause is checked first, so D-421's codes stay. An insert-select `set` by
  entity is `MQ1801`: a select's constant is one value.
- **A copy needs proof of what both keys reference.** `map(place.agent, place.buyer)` stored a trader's id in the column
  of its code. A `map` between to-ones by entity is allowed only where both foreign keys are proven to reference the
  same attributes of one target: the provider answers `LOCAL_COLUMN` for the target's id of both; or both name the same
  `referencedColumnName`s, compared exactly and in any order, in `@JoinColumn`s on the attribute itself, with no
  `@AssociationOverride` of it on an attribute or class on the way, `@JoinTable`, formula or `@PropertyRef`. Everything
  else is `MQ1801`, saying that the engine cannot tell. Rejected: finding the attribute a column stands for from the
  target's annotations, which took a code for an id with those four and with columns named alike. The rule refuses some
  copies that would be right, as from a `@SecondaryTable` key that names nothing or a to-one of an `@EmbeddedId`, which
  the provider answers `UNKNOWN` for; naming the columns on both sides allows both. Where it answers `UNKNOWN` for both,
  as without a provider's support, nothing is refused, so a `map` between two to-ones that are both part of an
  `@EmbeddedId` is not checked. *Amended by D-423:* the provider answers for those, and a key in a `JOINED` parent's
  table proves the id too. The annotations are read as written, not what a mapping file has in their place. A copy
  from a root to-one, or one past a join, is of the foreign key itself, as Hibernate 6 cannot assign the join a read
  has.
- **A write through a collection** (`wants.buyer`) is `MQ1002` on every write, before any statement: the provider
  renders it as the root's own column of that name. Only the source of an insert-select goes on through one.
- **A copy the provider joins.** It inner-joins the target of a `@NotFound` to-one read by its entity, so an
  insert-select dropped each source row whose key is `null` or dangling, and stored the target's id where the key
  references another attribute. It joins the inverse side of a one-to-one too. Both are `MQ1801` as the source of a
  `map`, at the root, in embeddables and past a join. No `LEFT` join: it would turn a dangling key into `null` unseen.
  No path through the to-one copies every row, so the message names none and points at a basic attribute of the same
  column. The provider's answer is the same for a foreign key that is a formula or in another table
  (`@JoinTable`, `@SecondaryTable`), which it reads with no join of the target, so `@NotFound` is told by its
  annotation, by name (INV-7); one set only in a mapping file is not seen. A target that is always joined refuses the
  insert's own column first, whatever the source.
- **Past a collection join.** Both checks ask of the last entity on the path, which a collection's element type gives as
  a to-one's target does: past one collection or several, inherited, in an embeddable or a map. An `@ElementCollection`
  of embeddables has no entity of its own, so there the provider answers for a path from its owner (`wants.agent`), by
  the collection's table. A treated join is `MQ4016` in any insert-select, before these.
- **A provider that cannot tell** refuses no ordinary to-one in an insert or an assignment. A `setExpression` by id
  reads the foreign key, so there it stays `MQ1004`, as for the root (D-136).
  *Amended by D-433:* M52.47 makes an exception for a copy as one expression. M52.48 will make one for
  a value split into no parts.
- **Not covered.** A root to-one typed as its entity in an insert, and a path to one attribute of an `@IdClass`
  (`batch.serial`) in `persist`, stay as they were. So does a `map` from a root `@NotFound` to-one by its target's id,
  which reads it as any query does (D-124): every row is copied, a dangling key as `null`.
  A to-one that a `JOINED` parent entity declares is in the parent's table, which the provider does not count as the
  entity's own, so a copy of one from or to an entity below it needs both sides to name the same columns, though the
  plain copy was right. A `map` of a whole embeddable compares no foreign key inside it, so where the two entities map
  its to-one to different attributes one's key is stored as the other's. A `doUpdate` path through a collection that
  only a subclass of the root declares is not in the root's metamodel and is not refused: Hibernate 6 writes the root's
  column of that name, 7.x fails with an error of its own. *Amended by D-423:* the last three are covered there.

*Amended by D-439:* The destination of each rendered insert or conflict path through a to-one
decides this check. An unanswered destination adds no refusal.

→ `api/14` R-WRT-14, R-WRT-27, R-WRT-30, R-WRT-39, AC-WRT-57, `reference/90`.

*Amended by D-433:* A copy rendered as one expression on the to-one itself also requires a reported foreign
key width of one. Assignments to id paths keep their existing rules.

*Amended by D-440:* A bulk `setExpression` of a key of several columns can run for an entity column under
R-WRT-57. An insert's stays refused.

*Amended by D-434:* A reference to several other attributes requires a managed target for a non-null value.

*Amended by D-438:* A missing answer on one side alone no longer refuses a reference copy. Keep reported
contradictions and the exact comparison of explicit column names.

**D-423 — A foreign key the provider joins, or that is in another place than the entity's table (M52.36, 2026-12-26).**
Closes the cases D-421 and D-422 left. Before it, `isNull` on a to-one to a `@SoftDelete` entity updated or deleted no
row whose key is `null`, a whole embeddable copied one key as another's, and a plain copy from a `JOINED` parent was
refused.
- **Two more answers.** `ForeignKeyColumn` and `ForeignKeyLookup.Answer` gain `TARGET_JOINED` and `PARENT_COLUMN`, each
  a kind of `JOINS` that says why, for the to-one and its target's id alike. D-421 told an always-joined target by a
  pair, `LOCAL_COLUMN` for the name and `JOINS` for the id below it. That was no signal: `LOCAL_COLUMN` for the name is
  what lets a filter pass, so the answer the assignments needed kept the filter's wrong one. A provider that still gives
  the pair is not special-cased. Both enums may change in a minor release (`delivery/61`).
- **`TARGET_JOINED` says only that the target is joined**, and comes before every other answer. The join is the same for
  a key by `referencedColumnName`, in a `@JoinTable` or by a formula as for one that references the id: for those too a
  `doUpdate` `set` changed the root's primary key, a bulk `set` or `setNull` wrote the root's id column or failed, and a
  filter missed the rows with no key. It is therefore no proof of what the key references. Hibernate joins an optional
  one-to-one by `@PrimaryKeyJoinColumn` the same way, so that is `TARGET_JOINED` as well: `isNull` missed the rows whose
  target is missing. A `@NotFound` target stays `JOINS`, a soft-deleted one too: Hibernate joins it `LEFT`, so `isNull`
  finds the rows with no key and those of a missing target, and its assignments write the key.
- **A filter on an always-joined to-one is `MQ1004`**, by its id and by its entity, at the root and in embeddables, in a
  bulk update, a delete and a `doUpdate`'s `where`. The inner join misses each row whose key is `null` or of a hidden
  target. `eq` to a live target gave the right rows by luck and is refused with the rest, so the answer does not depend
  on the operator. `throughEntities()` loads the rows by the same filter, so it is refused too. The way out is a basic
  attribute of the key's column (`insertable = false, updatable = false`), or, for a `@JoinTable` key, which has none,
  the keys that a query reads. A read inside an `exists` over another entity is refused too, though `isNotNull` and `eq`
  gave the right rows there: with `isNull` the `exists` misses each child with no key, and its `not` then matches the
  parents it should leave out.
- **`setFromRow` under a `where`** of a to-one in an embeddable by its entity threw a `ClassCastException` on MySQL,
  whose `CASE` takes basic values. It is assigned by its target's id attributes, as D-421 does a key of several columns,
  where the foreign key is `LOCAL_COLUMN` for them; else it is `MQ1804` on every vendor, naming `set`.
- **A `JOINED` parent's key proves a copy.** `PARENT_COLUMN` counts with `LOCAL_COLUMN` for the source of a `map`, mixed
  too. Nothing else takes it: a filter on it by id stays `MQ1004`. No written root has one, since an insert-select into
  a `JOINED` hierarchy is `MQ1805`.
- **A whole embeddable is checked by each to-one in it**, at any depth and on both sides, a whole `@EmbeddedId`
  included, by D-422's rule for a reference. Two more proofs hold there: one path of one entity on both sides, and one
  attribute of the embeddable's class with no `@AssociationOverride` of it on any attribute or class on the way, since
  that is one mapping. An override that only a mapping file has is not seen by its annotation, so the second needs the
  provider to agree: a key that holds the id on one side only is refused. An override that repeats the mapping is
  refused as well; nothing compares it. No source row is lost: Hibernate reads the embeddable's columns with no join, on
  both lines, for a `@NotFound`, `@SoftDelete` or `@SQLRestriction` to-one in it, so D-422's rule for a joined source
  does not apply.
- **An `@EmbeddedId` mapped to a to-one by that id** is such an embeddable. The to-one's key columns hold what the id's
  columns of its target hold, so the to-ones in the two ids are compared, by the entities that declare them. The id of
  one entity on both sides is proven by itself, with an `@AssociationOverride` too. The other way round, the id is read
  past a join of the to-one (`a.id`) and compared alike: a query reads a to-one as its entity only, so a `map` from the
  to-one itself as that id is `MQ1001`.
- **A to-one of an id is answered.** `model-query-hibernate` resolves the attributes of an `@EmbeddedId` and an
  `@IdClass`, where it answered `UNKNOWN`. A `map` from one is then proven or refused like any other. A write's filter
  on an `@IdClass` to-one by its id, which was `MQ1004`, runs and renders the column with no join; one whose
  `referencedColumnName` is another attribute's stays `MQ1004`, now saying that the provider reports it. An insert of
  such a part by an id its foreign key does not hold is `MQ1801`.
- **A path the root does not have** is `MQ1002` on every write, before any statement, for an assigned, an inserted and a
  conflict key column. It was refused by the rendering of a bulk update only. Below an embeddable that a type variable
  declares the metamodel has no answer, only the variable's bound, so such a path goes to the provider as before in an
  insert, which writes it or fails with the provider's error; a bulk update is `MQ1002`.
- **A `doUpdate` below a type variable** cannot go to the provider: through a to-one or a collection there it wrote the
  root's own column of the last name, its primary key with `spot.byCode.id` or a `@SoftDelete` `spot.owner`. The
  superclass declarations settle the variable, as they do for an id (D-422), and the metamodel has that embeddable. The
  statement is still built from the root's attributes alone, so what needs a to-one's target to render is refused, not
  written: a value by the target's id (`MQ1804`; it failed with the provider's type error), and `setFromRow` under a
  `where` or of several foreign key columns. A path through a to-one is written for the target's id only.
  `spot.byCode.code`, which was written, is `MQ1002` with the rest, since only the provider could tell it from
  `spot.byCode.status`: assign `spot.byCode` by its entity. A variable that no superclass settles, as `Box<T>`'s in an
  attribute of type `Box<Item>`, makes every path below it `MQ1002`. An always-joined to-one that is itself typed by a
  variable (`@ManyToOne T parent`) is refused by what the provider says of it, since the metamodel gives its target no
  id; `set` of one changed the primary key too. Its target is the entity the declarations give the variable, so
  `parent.id` is written at the root and in embeddables; `parent.code` is `MQ1002` at the root too. The id path of an
  `@Any` attribute there is `MQ1002`, as it has no one target.
- **Not covered.** Each of these fails, and before a row changes (tried on H2, PostgreSQL and MySQL, both lines): a
  `setExpression` of a to-one in an embeddable by its entity under a `where` (`ClassCastException` on MySQL, before the
  statement; H2 and PostgreSQL write it), a `doUpdate`'s `where` on a `@NotFound` to-one by its entity (the database
  refuses the statement on every vendor, as it names the joined table), `setFromRow` or `set` of a whole embeddable
  of one column under a `where` (`ClassCastException` on MySQL with 7.x, before the statement; one of several columns is
  written), and `setNull` `throughEntities()` of a `@JoinTable` to-one in an embeddable (MySQL with 7.x: the provider's
  flush writes a `null` to the join table, which refuses it). A root to-one typed as its entity stays as D-422 left it:
  an insert-select to one fails with the provider's type error, before the statement. A to-one that the metamodel does
  not report in an embeddable, as of a subclass of it or of an id declared by a type variable, is not checked in a whole
  copy. One case can store a wrong key: on Hibernate 6, a `doUpdate`'s `setFromRow` or `setExpression`, by its entity, of
  a to-one that is typed by a variable, whose target has a composite id and which declares no `@JoinColumn`s, writes the
  first key column into each, which only a foreign key constraint stops. 7.x is right. Its several columns are not seen,
  as the metamodel gives the target no id: declare the `@JoinColumn`s, or use `set`.

*Amended by D-439:* The destination of each rendered insert or conflict path through a to-one
decides this check. An unanswered destination adds no refusal.

→ `api/10` R-COL-29, `api/14` R-WRT-14, R-WRT-27, R-WRT-34, AC-WRT-58, `vendor/40` R-VND-13, `delivery/61`,
`reference/90`.

*Amended by D-433:* A copy rendered as one expression on the to-one itself also requires a reported foreign
key width of one. Assignments to id paths keep their existing rules.

*Amended by D-440:* Below a type variable too, the provider decides a `setExpression` of a key of several columns.

*Amended by D-438:* An unanswered path in a whole embeddable does not contradict a reported id on
the other side. Keep the checks for differing mappings and joins that lose rows.

**D-424 — A `java.util.Date` model column in writes and filters (M52.29, 2026-12-26).** Hibernate 7.4 treats
a plain `Date` in insert-values as a timestamp and refuses it for a `DATE` or `TIME`. On both lines binding an
instant as a `TIME` can shift the hour when the JVM's offset on that day differs from its offset on 1970-01-01.

- **One conversion.** Apply D-420's assignment rule (R-WRT-14) to each model column, including members of
  embeddables, after the column converter runs. Resolve the type per execution. This keeps the definition and the
  caller's row intact (INV-9) and keeps an entity clean when its attribute already has the stored value.
  A `@Temporal` given only in `orm.xml` is invisible on the member when the provider reports `java.util.Date`.
  For `persist` and `throughEntities()`, give a member declared as `java.util.Date` a plain `Date` for a stored
  `java.sql.Date` or `java.sql.Time` so a callback can call `toInstant()`. A `Timestamp` supports `toInstant()`
  and passes through with its nanoseconds intact. Members declared with a `java.sql` type keep that type.
- **A filter finds what the same value wrote.** Previously both lines could compare a `TIME` with the same shift
  as the write. Fixing only the write would then miss the new row. Apply R-WRT-14 where the operands meet the
  resolved attribute path, including in a bulk write or a conflict clause and under inline value handling. Keep the
  caller's operands for inspection, logging and memory matching. A custom operator without a value type compares
  as the column does. In `having`, `min`, `max` and `firstBy` select a column's own value and keep its mapping.
  A source or CTE column also keeps the mapping it projects, including through a window that selects a column's
  value. A comparison that takes its mapping from a column through `coalesce` or `nullIf` uses its stored type
  only when every column the result reads shares that type. Otherwise the `Date` stays as given so a `TIMESTAMP`
  fallback after a `DATE` keeps its time of day. An `op` without a value type then binds by the expression itself
  (`MQ1502` if unbindable). Expressions without a column mapping and operators with an explicit value type keep
  their own binding.
  MySQL can miss even the same second in `having min(time_column) = ?` on a `TIME(6)` column. This existing
  database limitation remains. Casting the operand to `LocalTime` would round fractions to whole seconds on
  Hibernate 7.4 and break a `Time` mapped to text by an `AttributeConverter`.
  On all three Tier-1 vendors on both lines, equality and both inclusive bounds on a `DATE` already
  compared by day even when the operand had a time of day.
- **Keys.** Bind each component by its path in `one`, `byKeys` and `whereKey`. Match `byKeys` rows by stored
  key, returning the caller's distinct keys in first-seen order and omitting missing keys (R-EXE-13).
  Bind the attribute key as in `one`, so a JPA converter sees the same value. Where the stored type is still
  `java.util.Date`, compare both keys as `Timestamp` only when matching returned rows to requested keys.
  Hibernate 7.4 reads an unannotated attribute as a `Timestamp`, whose `equals` rejects a plain `Date`.
  Two caller keys that store as the same key share the model.
- **Conflict keys.** `MQ1808` compares keys at `build()`, before a metamodel is available. Two instants on one day
  can still pass that check and bind as one `DATE`. In a single insert-values with `doUpdate` on both lines H2
  reports a unique constraint violation, PostgreSQL refuses to affect the same row twice and MySQL leaves one row.

→ `api/12` R-FLT-08, `api/14` R-WRT-14, R-WRT-30, R-WRT-49, AC-WRT-59.

**D-425 — Updates and deletes require a root (M52.30, 2026-12-26).** A `RIGHT` or `FULL` join can add a row for a
target that has no root, including one whose last root the preceding chunk just deleted. The filter can still
match the target. With four items of one order, a delete in twos deleted all four and then threw `MQ2201` on
the third select on every Tier-1 database.

- Keep the join R-FLT-10 calls for. For updates and deletes with a `RIGHT` or `FULL` join in the key select, require
  `k1 IS NOT NULL OR … OR kn IS NOT NULL` in its `WHERE`. In the join's `ON` the target would still survive.
  With all components null there is no root to write. A partly null key reaches D-298 and fails with `MQ2201`.
- This applies to updates and deletes, including key-first and entity writes. D-63 still counts the selected
  rows. Rejected: discarding rows in Java after the limit. An added row could take the first slot, leaving a
  short chunk or no cursor while matching roots remain.
- An insert-select can project the joined order even when it has no items. R-WRT-28 requires that row too.
  Keep it in the source key select so a missing source id raises `MQ2201` in chunked mode. Excluding it
  would silently insert fewer rows than the unchunked statement.

→ `api/14` R-WRT-11, R-WRT-17, R-WRT-28, AC-WRT-60.

**D-426 — A custom predicate keeps the enclosing row's INNER join condition (M52.31, 2026-12-26).** In a to-many
`exists`, a predicate added with `add((ctx, cb) -> ...)` can read an `INNER` to-one of the enclosing row beside
the path being tested. Hibernate 6.6 and 7.4 can list that join as a table in `FROM`, dropping its `ON`. A visit
then qualifies even when the next stop is closed. Only joins on the tested path already put their conditions
in `WHERE` (D-419, defect 1).

- Keep that rendering for the tested path. Also put the condition of an `INNER` join directly off the correlated
  row in the sub-query's `WHERE`. The row can be the root or the row of an enclosing `exists`. An embeddable or
  treat of it denotes the same row. An inner join returns only matching pairs, so testing the condition in
  `WHERE` selects exactly the pairs that testing it in `ON` selects.
- Moving every condition would drop null-extended rows of an outer join. Use the resolved join type, since an
  `INNER` path first needed in an `or` or `not` can resolve as `LEFT` (R-FLT-10). Adding the path to the required
  keys would instead force it to be `INNER`. Joining it on the outer query would restrict other branches of an
  `or` and change `notExists` (R-FLT-12).
- Only the path `exists` needs this change. A correlated sub-select starts from its own root. A lifted column
  resolves its joins in the enclosing context before correlating the resulting node (R-FLT-27).

*Open, not fixed here.* Both cases predate this change on Hibernate 6.6 and 7.4. These are stop ids on H2
for visits with quantity at least 5.

- In an `exists` on `visits.stop.visits` nested inside one on `visits`, a separate to-one off the enclosing
  visit that resolves as `LEFT` loses its `on(...)` and becomes an inner table. With `visits.stop` declared
  `INNER` and `on(id <> 7)`, the inner filter `quantity = 99 or other.code is not null` makes it `LEFT`.
  It returns 1, 2, 4, 7, 10, 12 instead of 1, 2, 4, 10, 12. Negating `other.code is not null` returns
  no rows instead of 7. With a declared `LEFT` and `on(id <> 2)`, `other.code is not null` returns
  1, 2, 4, 7, 10, 12 instead of 1, 4, 7, 10, 12.
- In a to-many `exists`, an `INNER` embeddable `link` followed by a `LEFT` to-one `link.near` renders the
  to-one as an inner table. With `on(opened)` in `WHERE`, `near.code is null` returns no rows instead of
  2 and 4. Without the condition it still returns no rows instead of 2.

*Amended by D-429:* Both open cases are closed. The separate alias keeps its condition and a missing
target below an embeddable keeps the enclosing row. Both use the enclosing root again.

→ `api/12` R-FLT-10, R-FLT-11, R-FLT-12, AC-FLT-52, `delivery/60` R-QA-19.

**D-427 — Select keys before a multi-table delete (M52.40, 2026-12-27).** Hibernate can first delete the
collection rows of owners chosen by a sub-query, then evaluate the same condition again to delete the owners.
An `exists` can then match nothing. The delete returns zero and the owners remain with their collections emptied.
On Hibernate 6.6 and 7.4 this lost rows on H2 and PostgreSQL. For a `JOINED` parent only H2 lost rows. MySQL
also failed with error 1093 on 6.6 and lost rows on 7.4. Selecting keys first fixes both failures.

A delete can also remove a subclass or secondary row and leave its base row. A `JOINED` instance can silently
become a plain instance of its base type. A typed filter on a formula can read a collection already emptied.

- On every vendor select keys first for a multi-table bulk delete with any sub-query or opaque term (R-WRT-11).
  Cache both provider answers per executor. Ask `multiTableDelete` about the hierarchy, secondary tables,
  collection cleanup and soft-delete plans. Reuse Hibernate's mapping checks for returning writes and its query
  spaces. A metamodel-only check missed a child-side join table behind `mappedBy` and collections hidden by a
  generic embedded member. Without a provider answer count every entity hierarchy, annotated secondary tables,
  separate collections and unresolved embedded types conservatively. Include a to-one with a join table or
  an unreadable member.
- Ask `opaqueReadPaths` separately because the delete needs to remove individual terms, even when another
  term already requires a key select. Checking individual formula kinds missed join formulas and transformed
  columns. Require each selectable to be a plain column. Accept a null read or Hibernate's exact alias token,
  dot and selection expression, including any quoting (R-VND-13). Requiring null alone drops ordinary root
  checks from deletes on both lines. Recognize both tokens because compiling against one Hibernate line
  inlines its constant. Report unknown mappings and match equal paths, ancestors and descendants by segment.
  This covers whole components.
- Without a provider answer, treat unreadable members as opaque and inspect annotations by name for
  `@Formula`, `@JoinFormula`, `@JoinColumnOrFormula`, `@JoinColumnsOrFormulas` and `@ColumnTransformer`.
  The fallback cannot see XML-only expressions or members absent from the metamodel.
- A sub-query can reach the table through the inverse side, a second entity mapped to the table or a nested
  select. Matching only named paths would miss these cases. An extra key select costs time, while a missed read
  can lose rows.
- Keep only independent root terms on the delete. A formula can hide arbitrary SQL. A custom predicate,
  isolated predicate or filter operator can use `isEmpty`, `size`, `isMember` or its own sub-query. A database
  function can count the owner's collection rows. Treat `Expr.function(...)` anywhere in either operand as
  opaque, including inside built-in expressions, `or` and `not`. Built-in operations alone add no hidden read.
  The key select tests the term. After cleanup the delete cannot safely re-check it. Drop the enclosing top-level
  term, including an `or`, to avoid narrowing the chosen set. Use `lockKeys()` to guard against a concurrent
  change to a selected owner.
- Finish all key selects before the first unchunked key-first update or delete, including every `whereKeys` run.
  Interleaving each select with its write can lose matches across runs. For example, if two owners have the
  same score, removing one or changing its score can make the other lose its only peer. Retain all selected
  keys in their clamped runs and discard the tuples. Deduplicate the returned keys across runs. Distinct Java
  inputs can name one row on a case-insensitive database. Separate selects can return distinct byte arrays
  for the same key. Compare binary ids and binary key components by content and bind the original values.
  Writing a row twice would double a relative assignment and increment its version twice. Only a chunked
  write lets each select see earlier writes from the same call, bounding memory and allowing a commit after
  each chunk.
- Rejected re-applying the full tree in a chunk, which repeats the defect, and selecting keys for every delete.
  A filter on plain root columns needs no extra select under this rule. A single table with only foreign-key
  collections needs none either. An update does no collection cleanup.
- Hibernate adds the root's `@SQLRestriction` and `@DiscriminatorFormula` to every applicable statement, even a
  delete by key. A sub-query there can still lose rows. M52.42 will refuse a multi-table delete before any SQL
  when either contains a sub-query.
  *Amended by D-428:* The refusal also covers enabled filters and id reads, according to the SQL for this root.

→ `api/14` R-WRT-11, R-WRT-17, AC-WRT-61, `api/16` R-INS-12, `vendor/40` R-VND-13.

**D-428 — Refuse a repeated mapping sub-query on a multi-table bulk delete (M52.42, 2026-12-27).**
Hibernate can clear related rows, then test the same restriction on the owner. If it no longer matches,
the count is zero and the owner survives without its rows. Even a delete by key repeats the predicate.
A read expression on an id part can do the same in the write's `IN` test.

- After the empty-write shortcut, reject unsafe mappings before any flush or SQL, including chunked forms
  and portability checks. Name the root and source and suggest `throughEntities()` or a different mapping.
  Use `MQ4022` because `MQ4011` covers returning rows and `MQ4016` covers treats. Keep the earlier returning
  refusal. Single-table deletes and entity mode keep their SQL.
- Inspect the class restriction, discriminator formula, enabled filters and id reads Hibernate renders
  for this root. Cache the mapping per factory and check it up front. A mapped-superclass
  restriction can apply on 7.4 and be absent on 6.6. A hierarchy root can omit its discriminator formula.
  Both lines ignore the tested simple id transformer even on key writes. Annotations alone cannot tell.
- Normally check filters on the caller's manager before the flush. With `commitEachChunk()` the caller can
  be an unbound proxy or have different filters. Flush the caller's manager if joined to a transaction,
  then check filters only on each chunk's own manager before that chunk issues any SQL. Unreadable filter
  state refuses too. Earlier chunks stay committed. The round fails as usual with
  `ChunkedWriteException` (`MQ2502`), `MQ4022` as its cause and the committed count and last key for resuming.
  The portability check uses its own manager for the separate write by key.
- Refuse any sub-query, even one naming a different table. Views, cascades and other mappings can hide the
  dependency. Refuse a known restriction or id member that cannot be read.
- Strip exactly `$PlaceHolder$.` and `{@}.` from Hibernate templates. With no word `select` or `table`
  anywhere (case insensitive), allow the fragment, even `flags[1] = 2`. Otherwise refuse any backslash,
  `$`, `#`, `--`, `/*` or `[`. Also refuse a single quote opening a literal immediately after a letter,
  digit, `_` or `&`. An apostrophe inside `q'{it's}'` can otherwise hide a later sub-query. Dialects also
  disagree on escapes, comments and arrays. Skip only single, double and backtick quotes with doubled
  delimiters. Refuse an unquoted word or an unterminated quote. This permits `kind = 'select'`.
- Allow function calls because their bodies are
  unavailable and rejecting ordinary scalar calls would also rule out `lower(status)` and `upper(id)`.
  A function that reads a table being cleared remains unsafe.
- Do not rely on selecting keys first (D-427) or on the provider materialising them. The latter protected
  joined and secondary tables, a table-per-class parent, soft delete on 7.4 and an unchunked composite id
  in tests. The application can change the mutation strategy and the filter can change the plan.
- Without a provider answer, inspect restrictions, discriminator formulas and id reads on the root, its
  superclasses and entity subtypes by annotation name. This can refuse an ignored annotation and cannot
  see enabled filters or XML-only SQL. Collection-only restrictions do not constrain the owner here.

→ `api/14` R-WRT-11, AC-WRT-62, `vendor/40` R-VND-13.

**D-429 — A sub-query joins off its correlated row only what is proven (M52.39, 2026-12-27).**
Hibernate 6.6 and 7.4 can render a join off a correlation as another table in `FROM`. A missing target
then loses its row, and an `on(...)` can disappear. A null test can find no rows and a presence test can
find too many. A custom predicate or operator can ask for a join after the renderer has chosen the path.
By then the join cannot be moved without changing what an earlier term reads.

- Inspect the filter of each path `exists` through boolean groups, stopping at the next sub-query.
  A custom predicate or operator needs D-406's second root before the first join on a proven route.
  Start at the statement root. Include every enclosing path and a `through` child's link from its
  parent. Admit a to-one, an embeddable, a one-to-many or a many-to-many mapped as `SetAttribute`
  or `CollectionAttribute`. Also admit a many-to-many `ListAttribute` when `Attribute.getJavaMember()`
  returns a readable `AnnotatedElement` without `jakarta.persistence.OrderColumn`. A missing or
  unreadable member cannot establish that. Any other step makes the route unproven.
- One child identifies its one-to-many link. Both lines on H2, PostgreSQL and MySQL rejected a second
  join-table entry for that child with a different key or position. A set, plain collection or plain
  list has no distinguishable links. With the same target linked twice on H2, both lines rejected
  `ListJoin.index()` on the plain list and returned positions 0 and 1 with `@OrderColumn`. A many-to-many
  map or indexed list can reach one entity under two keys or positions. An element has no entity
  identity. A treated path also keeps its correlation.
- Limit. An order column supplied only by `orm.xml` or index semantics supplied by a provider setting
  leave no annotation on the member. The lookup treats that list as plain and equates entities only.
  When two links reach the same target a callback can see the other position, so a test may match
  or discard the wrong row without `MQ1325`. Declare `@OrderColumn` on the mapped field or getter.
- On a proven route equate the new root, the reached row and every intermediate entity reached by
  a to-many step. Two children can share a to-one target while a callback reads different columns
  through its parent. Apply the same equalities for a conditioned join on the lazy lookup. Keep the
  SQL of unconditioned typed reads. Beside an entity join the new root preserves optional joins
  below embeddables. When a statement treats its root in a filter, selection or order, keep the
  original correlation in every term. A sub-select inherits that decision and checks its own filters,
  including its correlation, before rendering. Replacing even an
  untreated sibling's root can prevent the preflight from matching a declared narrowing (`MQ4016`).
- Keep the original correlation and lazy lookup on unproven routes. In a custom scope refuse a
  non-`INNER` side join on the correlation itself. In any scope refuse a conditioned join anywhere
  below that lookup. An `on(...)` callback can walk back to another link. Put the condition in the
  filter that reads the key or position. An unconditioned side read on the lookup stays.
- On an element in a custom scope admit only a path step, an `INNER` to-one or an embeddable subject
  to R-COL-04. A to-many below a repeated element joins the enclosing query, even with typed filters.
  A negated test can then accept a different link and two tests can share a join. Test the path
  directly inside the first element test, for example `exists(marks.pin.tagged, ...)`.
- Check unmanaged Criteria joins after rendering, including in `on(...)`. Refuse one on the correlated
  row, an embeddable or a treat of it. Once the path reaches its own table, further joins are local.
  Defer `MQ1325` until earlier diagnostics have had precedence, including during semi-join probes.
  Use a declared path, test the element's own column or declare a required target `INNER`. If `or`
  or `not` made it optional, move the read outside that group.
- An embeddable has no SQL join to carry its own `on(...)`. Even `INNER` loses the condition unless the
  sub-query puts it in `WHERE`. Refuse it wherever it would be lost in any statement with `MQ1108`.
  Put the condition in the filter.
- A custom `exists` can now read the target table of an update or delete even on a path away from it.
  R-WRT-11 already selects keys first on MySQL. Updates and deletes changed the expected rows on H2,
  PostgreSQL and MySQL on both lines. MariaDB was not tested.
- Reject a ban on every join without a proof. It would also lose ordinary typed reads that agree with SQL.
  Starting from a root of the reached entity can introduce an enabled `@Filter` absent on that association,
  losing a to-one, a collection member or a `through` child. The original path keeps its `@SQLRestriction`.
  Fixing individual aliases misses the next nesting or term order. Refusal alone would lose the 14 wrong
  shapes that a second root can answer correctly.

Of 399 distinct cases on each line with provider assertions disabled, 91 previously gave wrong answers.
The new rendering corrects 17 and refuses 74. Another 73 keep their earlier diagnostic. Of the previously
correct answers, 25 now fail before SQL, leaving 227 correct answers in all. These are the 25 shapes,
counting each order or alternative separately.

- `MQ1108` (5). Compare a column of a conditioned component and use the same key in an `or`, in either
  order, at the root or below a collection in an `exists` (4). In a custom predicate follow an `INNER`
  component, a conditioned `LEFT` component, then test a `LEFT` target for presence (1).
- `MQ1325` (1). A collection's `on(...)` makes a raw `LEFT` join on its correlated parent.
- `MQ1325` (1). Follow an element's to-one to its owners and test an optional next row for presence.
  The element collection earlier on the route breaks the proof even though the owners form a plain list.
- `MQ1325` (18). On an element let A and B be to-ones, L a to-one inside a component, and a number after
  “excluding” the id an alias's condition rules out. The optional reads below are `LEFT`.
    1. Require A and test optional A for absence or presence, or optional B for presence (3).
    2. Require L and test optional L excluding 1 for presence (1).
    3. Require A and an inner component with mark 2, then test optional L for presence or absence (2).
    4. Require A and negate the conjunction of missing B and missing conditioned A (1).
    5. Test optional B for absence and inner B for presence in either order, or both for presence in that
       order (3).
    6. Nest the component and then L, and test optional L for presence (1).
    7. Ask for no owner 3 of A with B missing, or test owner 2 or missing conditioned A inside the owners
       test (2).
    8. Negate existence of A excluding 1 where a second alias excluding 2 is missing (1).
    9. Require optional A excluding 1 and test plain optional A for presence (1).
    10. Require inner A excluding 1 and test optional B for absence (1).
    11. Require A and test the next row for absence through optional A excluding 2, or test an inner next
        row below optional B for presence (2).

All previously matching comparisons in a separate set of 128 cases still match.

Eight more matching comparisons are refused in a further 147 cases. On an indexed list, a condition two
joins below the lookup reads the same index as the outer filter (1). On a `through` indexed list or map,
a repeated test uses a conditioned outer join with a custom or typed outer filter (4). These are
`MQ1325`. A conditioned component read twice with `or` in either order or once under `not` gives
`MQ1108` (3).

In another 306 cases, four previously matching typed tests now give `MQ1325`. Each repeats the same
element and tests a collection below its to-one. A positive inner test worked as a column comparison,
as a nested path `exists`, inside `or` and below an outer `notExists`. The inner `notExists` and two
comparisons sharing the join gave wrong rows. In all four cases keep the element's own filter in
the first test and use `exists(marks.pin.tagged, ...)` there instead of testing `marks` again.

→ `api/10` R-COL-04, AC-COL-78, `api/12` R-FLT-10, R-FLT-11, AC-FLT-53 to 56 and 58 to 62,
`api/14` R-WRT-11, `delivery/60` R-QA-19, `reference/90` MQ1108, MQ1325.

**D-430 — Explain a refusal and show the next query (M52.39, 2026-12-27).**

A code alone lets a test recognise a failure. It leaves a reader guessing which expression to change
and whether the change preserves the intended rows. For example, making a join required loses orders
without a customer. A message must name the expression, the effect on the result and a concrete action.
Keep data out of it. The guide shows the alternatives on actual rows. If a rule also rejects a shape
that previously worked, say which shape in the decision and the guide. D-429 records those cases for
`MQ1108` and `MQ1325`, the first codes covered here.

Apply the rule to new codes and to new reasons for existing codes. Requiring every older message to
change at once would mix unrelated changes into the release. Pin the older exceptions to the guide's
action check by name. Remove each as it meets the rule. A test can require both rows and an action
in the guide. Review checks the meaning against the tests of the message and example.

→ `reference/90` R-ERR-06, AC-ERR-02, `delivery/60` R-QA-20, AC-QA-14, CC-ERR-05.

**D-431 — Refuse RIGHT joins that can add, misread or lose rows (M52.32, 2026-12-27).**
A RIGHT join can supply a target without a root. Counting by the root or reading the target through
a second join can then change the answer. With JOINED inheritance the subtype table can be optional
even when the target is required. Apply three checks before SQL, preserving earlier errors.

- On JOINED, a later INNER or RIGHT step below the treat removes other subtypes. Otherwise require
  a filter that needs a non-null value through the treat (R-VND-26). As amended by D-432, either
  proof can come from a deeper treat of that step. Use a column that tests the requested type
  or a plain column whose path starts with an attribute available on the step or declared by
  the requested subtype. An intermediate entity can have a value
  even when the subtype is missing. A null-safe comparison or a function can also match that row.
  Without proof refuse with `MQ4016`, including a count that selects no treated column.
- A branch and a sub-query must read a shared target. If `or` or `not` reads a RIGHT step below INNER
  and a lifted read takes a separate LEFT join, refuse with `MQ1326` (R-FLT-10, R-FLT-27).
- A collection semi-join can find a row only by its root. Beside RIGHT require proof that the whole
  filter needs a root, including the terms moved into the semi-join (R-EXE-16). Otherwise refuse with
  `MQ1326`. A custom predicate or operator proves nothing. Ask the existing `hasRightOrFullJoin` on
  both roots for hidden joins. Without an answer check what core sees. An update or delete, including
  its chunk key selection, writes only existing roots (R-WRT-10). It needs no such check.

The subtype check catches 146 wrong lists and 109 wrong counts with refused lists. It also refuses
16 lists and eight such counts that happened to agree. A nested alternative or a null test inside
a collection on the first step hid other subtypes at the second step. Of 28 conflicting reads,
26 changed the answer and two embeddable paths happened to agree. Of 826 lost-row cases, 15 first
hit the conflicting read. Another 582 collection alternatives could lose a row absent from these data
(40 to-one, 248 embeddable, 294 entity, including one conflicting read). Nine custom root-id presence
tests beside a nullable collection column and one custom collection comparison returned correct rows.
Their typed equivalents retain the proof.

We rejected a new rendering because changing join order or which rows survive would change callers'
results. Refusing every RIGHT beside a collection would also reject typed comparisons that require
a root. A new provider hook would duplicate the existing one. Keep the SQL of admitted queries.

→ `api/12` R-FLT-10, R-FLT-27, `engine/20` R-EXE-16, `vendor/40` R-VND-26, `delivery/60` R-QA-19,
`reference/90` R-ERR-06, AC-FLT-63, AC-COL-79, AC-QA-15, AC-ERR-03.

**D-432 — Prove each treated column in its statement (M52.44, 2026-12-28).**

- **Cause.** With `Big extends Depot extends Post`, a treat from Post to Big can read grade from a
  plain Depot on a root or JOINED LEFT step. Hibernate restricts a shared step to the combined
  types or drops the restriction, depending on all uses in the finished statement. A second treat
  to Depot can expose its grades even on INNER. A limit applied to the whole join can hide rows
  needed by another read. A LEFT collection returned six rows against a total of seven.
- **Decision.** After earlier refusals, preserve other uses of the join (R-VND-26). Refuse a
  correlated untreated read even on INNER. Outside JOINED, refuse a treated LEFT step with a
  further join from the step or its downcast, or a use of the joined entity in an expression.
  For a LEFT collection outside JOINED the filter must need a non-null value from one of the
  types the join is treated as. The shared limit includes them all. One required type protects
  the elements even when a second column reads a sibling. Check each column's value separately.
  **A** means only the requested type can supply a row. **B** means the target row exists.
  **C** means the stored column stays null for every other type and every missing target.
  **D** means Hibernate tests the requested type around the whole read. This guards a direct physical
  column available at the start, inherited attributes included, even with a custom read, database
  default or generated value. It also guards a missing target. A formula or a component inside an
  embeddable has no such test. On JOINED without a discriminator a LEFT to-one projection can
  lose the subtype table and thus the matching values.
  A stored column needs A, C or D. It gives null for a missing row, so B is unnecessary.
  For C compare the column's table with the tables the declaring entity's parent writes, including
  secondary tables. A default or database generator can fill another type's row on a shared table.
  There it needs A or D. On a separate table it follows the plain column rule, including in a filter.
  JOINED has no matching subtype row for other types. TABLE_PER_CLASS supplies null in the other
  branches of the union. An intermediate declaration still has rows outside the requested subtype.
  Values generated in memory are plain. Only a shared table can require the defaults snapshot.
  Check all aliases of the physical table and column. A type name with optional length or precision
  and scale is safe. Treat any suffix in `columnDefinition` or nonblank column options as a
  possible source of values.
  Parsing arbitrary SQL, including quotes and nested comments, is unreliable and can exhaust the stack.
  The adopter must keep other types' rows null, including historical data, triggers and defaults
  or generated values absent from the mapping.
  A formula or custom read without D needs A and B because it can supply a value for a missing row.
  Any RIGHT in the statement, including a sibling, can defeat the guarantee of a present row.
  A filter requiring a non-null column can prove the subtype through C or through D when the
  test names that subtype or a more specific one on the same step. For example, a positive
  defaulted Post column read through Big can restrict grade to big depots. A direct untreated
  read can widen a shared to-one just like a wider treat.
  On JOINED a LEFT association below Big or Big's own plain column can keep the subtype table
  without excluding ordinary depots. Refuse unsafe reads with `MQ4016`. Offline checks lack the statement.
- **Migration.** Give the independent to-one read an alias unused in the statement. For a subtype association
  or calculation beside RIGHT, query the subtype separately and match by id. Fetch all children
  separately without treating them. A second collection join multiplies rows. Use INNER or a
  required plain subtype column for matching elements only. Move a check constraint to `@Check`.
  Read grade through the wider treat for all depots. Separate disjoint INNER reads by type.
- **Compatibility.** A filter through an association declared between the start and requested type
  can return correct rows when its join condition tests the subtype. We decline to infer that condition.
  Require a plain column of the subtype too, or use INNER for that association if unmatched rows may drop.
  In the original matrix, 165 previously correct reads also fail. For 21 root reads already
  restricted by `ofType`, keep the restriction and read grade through Depot. In 144 null-safe column
  comparisons (`distinctFromColumn` and `notDistinctFromColumn`), the other value happened to differ from
  the leaked value. Equality reverses the answer, including for counts. An INNER step drops unmatched
  rows. Reading an untreated root column gives values for every type.
- **Evidence.** Across 21,435 cases on each Hibernate line, 3,577 ran correctly and 402 previously
  correct cases were refused. SQL for surviving reads was unchanged. Three existing TABLE_PER_CLASS
  formula errors remain. The 18 wrong results all violated the stored-value assumption above
  (five generated, five historical, four defaults and four triggers).
  The conservative checks also cost harmless definition suffixes, correlations, unrelated RIGHT
  joins, descendants and entity expressions. The collection check alone cost 79 correct reads
  with one child per parent (39 alone, 20 narrower, ten wider and ten sibling). It blocked 92
  wrong reads. Asking once per join preserved eleven filtered reads. An OR requiring a different
  type on each arm still lacks a single proven type.
- **Rejected.** No new rendering or SQL changes. A new SPI member to pass the entire filter would duplicate
  the statement check. Admitting `ofType` on its own would require attributing the restriction to the exact
  treated path, which D-431 does not establish.

R-COL-35, R-VND-26, R-QA-19, R-ERR-06, AC-COL-80, AC-COL-81, AC-ERR-04, AC-ERR-05, AC-QA-16, AC-QA-17.


**D-433 — Check a to-one against the width of its mapped foreign key (M52.37, 2026-12-28).**
The JPA metamodel can report a type variable's bound or no parts for a generic embedded id. Counting the
member's join columns misses an association override or a mapping file. With a composite key mistaken for
one column, Hibernate 6 copied the first column into each. A value split into no parts could be dropped.

- **M52.37 supplies the answer only.** The provider reports the width of a key held on this side when every
  part is a physical column. Shared and read-only columns count. Hibernate's JDBC count includes formulas
  and counts the opposite side's columns for an inverse one-to-one, so neither proves a width. An `@Any`
  has no single target key. All three give the same empty answer as a provider without this mapping fact.
- **Copy check.** M52.47 allows a to-one copied as one expression only for a reported width of one.
  This refuses some copies Hibernate 7 gets right on its own and allows an override to one column.
- **Planned checks.** M52.48 will require a split value to supply exactly the reported number of parts and use that
  width for the `where` check of R-WRT-34. An entity value bound by the provider supplies the whole key.
- **No answer.** A copy as one expression is refused before any statement. Other writes keep D-421's rule.
  M52.48 will also refuse a value split into no parts.
- **Rejected.** Extending the annotation reader would still miss XML. Refusing every entity-form copy would
  exclude valid single-column keys. Changing `severalColumns` would change rendering.

R-VND-13, AC-VND-31, `delivery/61`. M52.48 is planned for R-WRT-14, R-WRT-30 and R-WRT-34.

**M52.47 (AC-WRT-63, R-WRT-14, R-WRT-34).** The copy check now runs on both Hibernate lines before any statement,
after assignment checks including expression errors across the list. For `setExpression` in a bulk update
(`MQ1609`) and `setExpression` or `setFromRow` in a conflict update (`MQ1804`), an assignment to the to-one itself
needs a reported count of exactly one. The paths chosen by the renderer decide this, including for an `Object`
column. A target id path and a list of id paths keep the previous checks. An override to one physical column can
therefore still copy. For a to-one in the target's id held by the local foreign key, Hibernate reports the
width of that part alone. The limit is the first target's own key. Hibernate gives no count two keys deep,
so a copy of `parent.line.order` as one expression is refused.
Only basic and embedded attributes bypass the check for a copy rendered as one expression. An `@Any` lacks a count.
Recommend `set` only for a reported width with no intervening to-one. A bulk update of a root to-one can bind
the id only when all its paths get `LOCAL_COLUMN`. For a bulk update inside an embeddable, recommend the
loaded target entity only when the reported target class matches the column's entity class exactly. Hibernate
can report a type variable's bound instead. A conflict update can still bind the loaded target where it accepts
an entity-typed column. An unloaded reference can bind null for other attributes. Otherwise advise a
parameterized native update of every foreign key column.
Value splitting and the `where` check remain planned for M52.48.

*Amended by D-434:* One mapping answer supplies the width and the other facts needed for values.
A key inside an aggregate has a member count for values. The copy restriction still applies.

*Amended by D-438:* A missing count alone allows a direct value. The single-expression copy check stays for M52.64.

*Amended by D-440:* For several columns only a bulk entity expression meeting R-WRT-57 can run as one
expression. An unreported width adds no refusal.

**D-434 — A value must supply the whole local foreign key (M52.48, 2026-12-29).**
A column declared as `Object` could yield no parts. An insert omitted the key and a conflict update could
write nothing. A generic id could count as one column in a predicate. A joined association inside an id
could redirect an assignment to the row's own id. See `OrdinaryValueTest`, `TypeVariableWriteTest` and
`NestedKeyTest` on both lines.

*Amended by D-439:* The destination of each rendered insert or conflict path through a to-one
decides this check. An unanswered destination adds no refusal.

- Ask once for width, reference to the primary key, overlap with the owner's primary key and storage in
  an aggregate (R-VND-13). Check the parts the renderer already uses. No parts always fails. Without a
  provider answer require only nonempty parts. With a known to-one require a count, exact coverage and
  local paths through the key. A bulk update cannot change the row's own key.
- Refuse a composite key in JSON or another document even for NULL. A single member keeps its existing rules.
  Only a confirmed SQL struct allows several members. Check their count like ordinary columns for values.
  A member is still unavailable for a copy as one expression. Count the mapped columns for a conflict
  predicate, leaving bind counts alone (`AggregateValueTest`, `OrdinaryValueTest`).
- For several columns referencing other attributes, check each non-null instance in the executing persistence
  context (R-WRT-14). Accept a loaded managed entity or a managed proxy when all persistent attributes use
  getters. Include inherited and embedded attributes. The owner confirmed the proxy case on 2026-12-29.
  A generic bound can admit an id. Refuse non-entities with the write's code before asking whether they
  are managed. Never cache this check on the definition or factory.
- A `JOINED` parent's id part still supplies a local column below the first association. In contrast, an
  `@IdClass` part referencing a code bound id 8 instead of code 1 on both lines. Follow the id through
  associations and embeddables at every depth. Refuse that part for non-null values unless the id class
  property accepts the entity itself. An entity can supply a local primary key even when its single derived
  id joins for a code or `@NotFound`. A null id also works for the latter when the part references the primary
  key (`NestedKeyTest`). NULL supplies all columns regardless of the depth of an unsplit part (`ValueKeyTest`).
  Check shared keys against the actual table, including secondary tables (`SpecialValueTest`).
- For several alternate columns, recommend a managed entity only inside an embeddable. At the root
  recommend native SQL. When Hibernate resolves all referenced columns to one embedded attribute, it looks
  for the attribute's fields on the entity itself. Refuse non-null values in this case. A synthetic group
  spanning several attributes can read the entity, even when a read-only view overlaps the columns.
  NULL needs no target fields (`ValueKeyTest`).
  Hibernate misorders a whole embeddable followed by an attribute sorting before it, even on `persist`. Allow it.
- Use the provider's mapping for updateability, inverse sides and formulas, including XML and overrides.
  Recommend entity mode only for a writable, separate key. Write an inverse association on its owning side.
  A formula-only key has no column. For a mixed key use native SQL for the actual columns (`SpecialValueTest`).

Bulk updates were measured on H2 before the check. The native row started at (3, 4).
Target 8 supplied (1, 2). Each cell gives the stored pair. `ValueKeyTest` checks the decision on both lines.

| Instance | Hibernate 6.6.58 fields | 6.6.58 getters | Hibernate 7.4.14 fields | 7.4.14 getters |
|---|---|---|---|---|
| Managed `find` | 1, 2 | 1, 2 | 1, 2 | 1, 2 |
| Uninitialized managed proxy | NULL, NULL | 1, 2 | NULL, NULL | 1, 2 |
| Initialized managed proxy | NULL, NULL | 1, 2 | NULL, NULL | 1, 2 |
| Transient, both attributes set | 1, 2 | 1, 2 | 1, 2 | 1, 2 |
| Transient, id only | NULL, NULL | NULL, NULL | NULL, NULL | NULL, NULL |
| Detached after `find` | 1, 2 | 1, 2 | 1, 2 | 1, 2 |

Initialization alone cannot distinguish the proxy cases. Both transient instances reported loaded.
The enhanced lazy-attribute case is unmeasured. We assume the provider's loaded check for mapped instances.

Some writes that stored the right key now fail, on both lines. Of 998 such executions, 730
missed a conflict whose hit failed or wrote incorrectly, 104 omitted a null column that could have a default,
92 read several assigned columns and 72 wrote a composite key inside JSON. PostgreSQL writes SQL struct
members separately and preserves the other members on both lines (`AggregateValueTest`). All 36 working
composite struct writes remain available. For several columns referencing other attributes,
detached loaded and fully populated transient instances also lose a working write. Use the managed result
of `find` in the same transaction. Otherwise bind every key column in native SQL.

The checks leave `persist` with `insertable = false` and single-key inserts inside JSON unchanged.
R-WRT-14, R-WRT-30, R-WRT-34, R-VND-13, AC-WRT-64, AC-VND-32.

*Amended by D-436:* For supplied entities the referenced attributes decide. Where the provider reads a composite
alternate key directly from a proxy, require management and getter access throughout, at any depth.

*Amended by D-438:* Check a reported mapping even with unanswered paths. A missing count or unanswered
path alone does not refuse a direct value. Zero parts and reported mismatches still fail.
Keep the check for entity paths past a to-one pending M52.67.

*Amended by D-440:* A composite key in a document is refused only in a bulk update or a conflict assignment, where the
provider reports that one member takes the whole key. Inserts and Hibernate 6 reach the provider.

**D-435 — Ask for mapping facts once per write (M52.54, 2026-12-30).**
An insert into a concrete `TABLE_PER_CLASS` parent with subclasses reported one row but stored only
the id. Both named nullable columns were null on H2 and MySQL with Hibernate 7.4. PostgreSQL on 7.4
and all three databases on 6.6 stored both values. `MultiTableInsertTest` checks the provider's
count and reads the stored columns over JDBC on both lines.

- A write promises what it names (INV-11, R-WRT-54). Keep the existing metamodel, value and type
  checks. Ask once per write before a flush, key draw or statement. For inserts ask after metamodel
  validation, immediately before checking the target, including on a repeat execution where the
  surrounding checks are cached. Advice about ids, overlap, conflicts or to-one values cannot fix
  a refused root. Other forms ask after their existing checks.
  Cache the reading per factory and entity. One table in `core` decides for every kind and form.
  An unlisted pair is refused. Keep the same entries across databases and provider versions.
- Use a list of traits so a new kind needs no new SPI method or record component. A present empty
  list reports no traits. Until M52.58, no answer preserves the existing write behaviour and adds
  no refusal. Existing providers inherit that default (R-VND-13). Keep the original `JOINED` and
  table-name checks in `InsertTarget.unsupportedMappings` until M52.58 for providers that delegate
  inserts alone. When both report the mapping, the gate's message wins (`InsertVendorFactsTest`
  and `WriteTraitsTest` on both Hibernate lines).
- Ask `AbstractEntityPersister.isMultiTable()` on 6.6 and `AbstractEntityPersister.hasMultipleTables()`
  on 7.4 in the Hibernate module. This includes `JOINED`, a single-table mapping spanning several tables and an
  abstract `TABLE_PER_CLASS` entity or one with subclasses.
- Refuse bulk inserts and both conflict actions on these targets with `MQ1805`. This deliberately
  gives up correct inserts into concrete parents on some databases. Use `persist` for a concrete parent,
  or insert a concrete leaf when that is the intended type. `MultiTableInsertTest` exercises both.
  For a secondary table or a to-one join table, the table-count answer does not distinguish the two.
  Name both possibilities (see `JoinedTargetWriteTest` on 6.6 and 7.4).
- Require both `AbstractEntityPersister.isAbstract()` and an abstract Java class on 6.6 and 7.4.
  A concrete class marked abstract in `hbm.xml` can still be persisted and loaded (`WriteTraitsTest`).
  Refuse all inserts and `persist` on an abstract target with `MQ1805`. Give this reason
  first even if the root also writes several tables. Insert a concrete subclass written through one
  table or use `persist` on the concrete subclass. `MultiTableInsertTest` checks all three inheritance
  strategies and both rewrites on both lines. Updates and deletes by either route keep running.
  An abstract root with `@DiscriminatorFormula` stays refused even when a given row would work,
  because its values determine which concrete class owns it.
- For `doUpdate`, update the concrete subclass first, then insert or persist it if no row changed
  (`MultiTableInsertTest`). On Hibernate 6.6 and 7.4, `BaseSqmToSqlAstConverter.visitConflictClause`
  supplies no predicate consumer for the discriminator of a `SINGLE_TABLE` subclass.

R-WRT-26, R-WRT-54, R-ERR-07, AC-WRT-65, AC-VND-33, AC-INS-43, AC-ERR-06.

*Amended by D-438:* A missing answer adds no refusal, without a time limit. Skip an unlisted pair at
execution and check the remaining traits. Keep the completeness test.

*Amended by D-440:* "An unlisted pair is refused" no longer holds (D-438). A concrete `TABLE_PER_CLASS` parent is
refused only for the columns this Hibernate would lose or skip, and an abstract root with `@DiscriminatorFormula`
takes a bulk insert. Root facts stay cached. Facts about paths are not.

**D-436 — Check the attributes the foreign key reads (M52.55, 2026-12-30).**

R-WRT-55 amends D-434. After checking the mapping, walk the supplied value through embedded attributes
(including ids) to each outermost to-one. Ask the provider for the missing attributes of that instance.
Cache the value routes and the mapped entity class list once per definition and factory
for both `ModelInsert` and `ModelUpdate`. Check the values again on every execution, before the first
chunk, including conflict actions that might never run. In the H2 matrix (`HeldValueTest`, Hibernate
6.6.58 and 7.4.14), this refuses 53 previously correct conflict misses per line. The same definition
can store a wrong key on a hit. Check the action before either outcome. Follow the runtime subtype
through generic associations, embedded subclasses and target id paths. For a bulk `set` on a root
to-one whose target has a single derived id (`@Id @OneToOne`), check and bind the supplied entity
directly instead of calling `em.getReference` on it (which reads null fields from an unloaded proxy).
Check the id of an `@Any` value. A write is refused only when it is known to store something wrong, so
no answer from the reader, or no reader, refuses nothing by itself. It falls back to the checks from
before this decision: the mapping checks, and the managed-instance check for direct assignments of
multi-column alternate keys, without which an instance with only its id stores nulls
(`HeldValueWriteTest`, both lines). Entity lifecycle writes keep their existing behaviour.

On Hibernate 6.6.58 and 7.4.14, `SqmUtil` binds an entity parameter using
`ForeignKeyDescriptor.getAssociationKeyFromSide`. For a to-one within a value,
`ToOneAttributeMapping.forEachJdbcValue` calls the same operation on the inverse side and visits the
disassembled JDBC values. Use this latter operation to see the whole key, including a to-one inside an
id. Name the missing attributes from the target mapping in JDBC order, prefixing real non-virtual
embedded attributes such as an `@EmbeddedId` (`AggregatedIdentifierMapping`, not `VirtualModelPart`)
so parts are named by their full path (`id.p`) while synthetic alternate keys
(`VirtualEmbeddedAttributeMapping`) and non-aggregated ids (`NonAggregatedIdentifierMapping`) keep
their own names. A detached or transient instance with every referenced attribute set works, even
without an id if the key references only other attributes. Resolve an unmapped subclass (anonymous or
user-defined) by walking up to its nearest mapped entity descriptor, and call `em.contains` only when
a referenced attribute is absent, treating `IllegalArgumentException` as not managed. A primitive zero
on an ordinary instance is indistinguishable from a deliberate zero and runs. An alternate attribute
read as null from an initialized managed instance represents the stored null (`HeldValueWriteTest`,
both lines). On detached and transient instances it counts as missing.

For a primary key or `@Any`, read the identifier with `EntityIdentifierMapping.getIdentifier` or the
proxy's `LazyInitializer.getInternalIdentifier()`, resolving a proxy's descriptor from
`LazyInitializer.getEntityName()` rather than `Hibernate.getClassLazy` (which initializes a proxy
whose entity has subclasses). This answers primary-key and `@Any` references with no select on
`JOINED`, `SINGLE_TABLE` and `TABLE_PER_CLASS` targets, including detached proxies. A transient-state
check can reject an id because of a null version, so the version is not asked. A null id
fails. Hibernate can still reject an ordinary parameter during binding (`SqmUtil`,
`EntityIdentifierMapping.getIdentifierIfNotUnsaved`). Do not report its id as missing. Apply the
following access checks again at every association inside a composite key.

- `SimpleForeignKeyDescriptor.getAssociationKeyFromSide` takes the identifier from a proxy without
  loading it. For an alternate key it reads the implementation. A managed proxy works with either
  access type and may initialize just as it would at bind time. An inaccessible attribute on a detached
  proxy counts as missing.
- For an alternate key with an embeddable target part, `EmbeddedForeignKeyDescriptor.getAssociationKeyFromSide`
  leaves the entity itself to be read. Proxy fields can still hold null or primitive defaults after loading.
  Require a managed proxy and getter access throughout for that shape. Treat an enhanced attribute
  reported unloaded as missing (assumed for bytecode-enhanced lazy attributes).
- `HeldValueTest` checks the stored keys against native SQL on both lines, including initialized field proxies,
  primitive fields and nested alternate keys. `ValueKeyTest` covers reuse after an attribute changes.

What a `setExpression` returns is not checked for the attributes the key references. Hibernate chooses the
columns it takes from an entity or a to-one by the place it has in the expression, and rules that
predicted this choice missed cases. Asking Hibernate instead is M52.61. Until then every
expression keeps the checks and the result it had before this decision
(`HeldObjectColumnTest`, `HeldValueWriteTest`, both lines).

A column whose declared type admits both the target and its id says nothing about its value, so each
value is read for what it is (`HeldObjectColumnTest`, both lines, `Object`, `Serializable` and
`Comparable`). An entity of the target's type, or a composite id holding one,
is checked like any other. A value that is neither is refused only where the key has several columns
not on the primary key, as before this decision; elsewhere it runs or fails in the provider as it did,
so a plain id in such a column still writes its to-one. The metamodel can report no id type for a
derived id. Take its parent's. Hibernate then has no type to reject the target's own entity by in a column of
the id's type, where an unchecked cast can put it. Walk the target there too and let the value decide.

A value that is no entity can reach a column of the target's type the same way. It fits a key on the id, as Hibernate
stores it or rejects it, so leave it alone. The same holds in a bulk `set` that turns the value into a
reference by id, as for a derived id. Where the key references another attribute, Hibernate can store the id in
its column, so refuse the value and name the attribute (`HeldObjectColumnTest`, both lines).

Advise what runs at that place, not one rewrite for all. A bulk `set` of a root to-one by an entity is
`MQ1001`, and an insert or a conflict action assigns the id of a root to-one, where an entity
fails in Hibernate. `HeldValueTest` and `HeldObjectColumnTest` run each advised rewrite in place, at
the root and in an embeddable: a loaded instance, the named attributes set, or the target's id.

R-WRT-55, R-VND-13, R-ERR-06, AC-WRT-66, AC-VND-34, AC-INS-44, AC-ERR-07.

*Amended by D-438:* The same rule applies to mapping answers. Keep the check of a known composite
alternate key when the instance reader gives no answer.

**D-438 — No answer is not a refusal (M52.63, owner, 2026-12-31).**

*Amended by D-439:* The destination of each rendered insert or conflict path through a to-one
decides this check. An unanswered destination adds no refusal. Two checks kept below are retired:
the `pairValue` check of an entity-valued path past a to-one whose association is answered without a
mapping, and the `UNKNOWN && !id` branch of `checkConflictColumn`. A path such as `buyer.name` with no
provider answer now runs instead of failing with `MQ1002`.

Refuse a write the provider would run only when the assignment is known to store a wrong value
every time it runs, nothing raises an error and the message gives a simple, tested rewrite.
Check a conflict action even when no row conflicts.
A missing provider answer alone never justifies refusal. Keep checks that protect an invariant.
A check may replace an inevitable failure with a coded error. Facts can differ by provider line and
storage and come from the provider module (INV-6). Document known risks of writes that run.

INV-11 is unreleased. The owner approved this change. R-REL-14 requires an RFC for a change to the
meaning of a released rule. Rejected the rule requiring proof for every write. In the owner's comparison
on Hibernate 7.4 it refused 63 correct copies to prevent one wrong copy.

Apply a partial answer where it was given. Never add `UNKNOWN` to `ID_HELD`. That would hide a
contradiction between two reported keys. The TCK checks stored keys on Hibernate 6.6 and 7.4.

- `PartialWriteTest` checks values with no mapping, split keys and mapped-superclass leaves with
  unanswered paths, including conflict hits and misses. A bulk assignment of `PairKey` to the
  mapped-superclass attribute typed as `PairKeyed` still fails the existing type check with `MQ1001`
  before the leaf check and leaves the row unchanged. `NestedKeyTest` checks a part inside an id.
- `ForeignKeyCopyWriteTest` copies both the reference and the whole embeddable with one side
  unanswered. `OneForeignKeyTest` checks both directions, differing column names and the case where
  one key holds the id and the other does not. `ToOneKeyWriteTest` runs the rewrites for `MQ1801`.
- The gate skips an unlisted trait and still applies a later refusal. `WriteGateTest` checks this
  separately from the completeness of the shipped table. `WriteTraitsTest` checks absent answers.

Keep the older `pairValue` check of a known wrong-column write (M52.67). For an entity-valued
insert or `doUpdate` path past a to-one, an answered association without a mapping still fails
with `MQ1801` or `MQ1804`. A `doUpdate` path for which the provider reports a join fails earlier
with `MQ1002`. Scalar paths keep their previous behaviour. An insert of `coded.order.id`
can write the root's generated id and leave the foreign key null. The same answer can also cover
correct writes. M52.67 needs the actual destination column from the provider to distinguish them.
On Hibernate 6.6 and 7.4 `NestedKeyTest` checks the refusal and writes the stored columns directly.
`PartialWriteTest` checks an XML override that changes the reference.

For a partial provider, a reported alternate key still excludes a split assignment by id even
with no path answers (`AssociationPathWriteTest`, both lines). Without a mapping a parent column
can hold a bulk value (`PartialWriteTest`). A reported join excludes a non-null bulk id (`MQ1004`)
but alone says nothing against `setNull` (`NestedKeyTest`, `ToOneKeyWriteTest`, both lines).
An unanswered part runs and can silently overwrite the row's own primary key. This risk remains
for custom modules. Check the stored columns or write them directly with bound parameters.

Keep four independent checks.

- `WriteRendering.checkForeignKeys` keeps `MQ1004` (D-136, INV-5). A filter that joins can lose
  rows with no target (`ForeignKeyColumnExecutionTest`, `ForeignKeyWriteTest`, both lines).
- `checkConflictColumn` keeps `UNKNOWN && !id` (D-421). An assignment through a to-one to a non-id
  attribute wrote the root's own column of that name (`AssociationPathWriteTest`, both lines).
- `checkUnanswered` keeps D-436's fallback for a known multi-column alternate key. An instance
  holding only an id can store nulls (`HeldValueWriteTest`, both lines).
- `localDerivedId` is an exception for a key already reported to join. Without the facts permitting
  that exception, keep the refusal. A joined part can redirect the assignment to the root's id
  (`NestedKeyTest`, both lines).

M52.64 owns `checkCopyWidth` and its reasons, document storage, `TABLE_PER_CLASS` and abstract targets.
Hibernate 6.6 can store wrong keys for `@Any` and composite copies (D-433, `ForeignKeyColumnCountTest`,
`ForeignKeyCopyWidthTest`). M52.65 owns conditional `setFromRow`, filters and the remaining copy
restrictions, including correct copies where both keys require joins to read the id. A reported
join alone does not establish that the references differ. `ToOneKeyWriteTest` exercises the LEFT
join rewrite for a join table. M52.58 owns the older table checks. These checks keep their current behaviour here.

INV-11, R-WRT-14, R-WRT-27, R-WRT-30, R-WRT-34, R-WRT-54 to R-WRT-56, R-VND-13, R-ERR-06,
AC-WRT-57, AC-WRT-58, AC-WRT-64, AC-WRT-65, AC-WRT-67.

**D-439 — Check where an insert or a conflict assignment writes a path (M52.67, 2026-12-31).**

A read join cannot distinguish a projected key from a write into the root's id. Ask the provider
about the rendered path and its use. Keep the outer key while walking each subpart. Match physical
slots in order, since a different slot of the same key can share the final attribute's name.
Refuse a known mismatch before SQL, including a target column that would fail at execution. An
unresolved destination adds no refusal. Keep the independent checks of copies, ownership, width,
storage and actual values, including entities below a type variable.

Report a mismatch where no key column of the row can hold the value: a formula slot, an inverse side,
a join table, a collection, or a target column outside the referenced key. Each table of a `JOINED`
target repeats the id under its own column names, so compare an id column by its position in the id
and any other by table and name (`NestedKeyTest`, `InsertDestinationTest`). Report unknown for a column
of a table the target does not list and for a key in another table of a multi-table root, which
`MQ1805` refuses. A conflict assignment can set a key member inside a JSON document or a SQL struct,
and an insert one inside a struct. An insert below a document stores the value as the whole document,
which H2 accepts on 7.4, so report a mismatch there. `AggregateValueTest` reads them back.

`InsertDestinationTest` compares Hibernate 6.6 and 7.4 mutation trees with the reported destinations.
On both lines an alternate key can take `coded.order` or `coded.order.code` while `coded.order.id`
can assign the generated root id. A nested `@NotFound` entity can write the right slot on a conflict
hit and the root id on insert. A nested `@SQLRestriction` key works on 6.6 and redirects on 7.4.
`NestedKeyTest` also reads back a projected entity assignment with no reported width.
Use `MQ1801` for inserts, `MQ1002` across a to-one on conflict and retain `MQ1804` for a joined
entity part of a local key. A parameterized statement can name every key column directly.

For a to-one past another to-one (`coded.order`), refuse a value only when it is certain not to bind:
one that is no entity, as a plain id, or whose own mapped class is outside the target's type. Use
`MQ1801` or `MQ1804`, or `MQ1002` where the path takes a join. A proxy has the class it was asked for,
which can be a superclass of its row's. One rule covers every to-one: where the mapped class of the proxy
is the target, a subtype or a supertype of it, leave it to Hibernate, and refuse a proxy of any other
class. Hibernate stores the key of a row of the target, also for a to-one in an embeddable, which was
refused before. On 6.6 a detached superclass proxy that was never loaded fails with Hibernate's
`LazyInitializationException` and stores nothing. An insert that assigns the id of the root's own to-one takes no entity, so it still
refuses the proxy (`InsertDestinationTest`, both lines).

The metamodel reports only the bound of a type variable. The target is the `targetEntity` of the
annotation, or else what the class declarations give the variable. Where that is no entity or embeddable,
as an interface or a mapped superclass, or where the to-one has no annotation because XML maps it, the
path is unsettled and goes to the provider. Below a type variable an insert never refuses a path for
naming no attribute: Hibernate rejects one itself, and XML can override an annotation unseen
(`InsertDestinationTest`, both lines).

Two accepted risks can store a wrong key. A superclass proxy can have a row that is not of the target
class: 6.6 fails in most forms and 7.4 stores the key. An entity can be of another class than a target
that only XML names, below a type variable whose declared class it fits. Where XML overrides an annotated
`targetEntity` there, the annotation decides: an entity of the XML target is refused and one of the
annotated class can be stored. A foreign key constraint
catches both where the target table has no row for the key. It misses a row of the wrong subclass in a
shared (`SINGLE_TABLE`) table.

In an insert-select's `set` the source select can hold no entity, so refuse one with `MQ1801`. Refuse an
id there only where the provider reports no foreign key for the path. Otherwise an id typed `Long`,
`Number` or `Object` goes to Hibernate, which stores it in the key column as given.

A `null` and `setNull` bind no value and write the slot. `setExpression` and `setFromRow` run only
where the provider reports a single key column that holds the target's id. For a key that references
another attribute only `setNull` does (`InsertDestinationTest`, both lines). The check of a to-one
typed by a variable (D-423) covers only a path that crosses no to-one below the variable. Past one, as
in `line.order` with `T line`, the superclass settles the type and the destination decides. An insert whose
rows all hold no value for a missed path writes nothing there and runs, except for a to-one written whole.

Give each reason its own rewrite (R-ERR-06): the attributes a join formula reads, the owning side of an
inverse one, the target entity itself for an ordinary attribute of it, also below a type variable, the
target or the collection's own table for a collection, a parameterized insert of the whole document for a
key inside one, and the key columns otherwise. Hibernate 6.6 and 7.4 cannot insert or persist a
document that holds a to-one from its Java object (`AggregateValueTest`).

INV-11, R-WRT-14, R-WRT-30, R-WRT-34, R-WRT-55, R-WRT-56, R-VND-13, R-ERR-06,
AC-WRT-56 to AC-WRT-58, AC-WRT-67, AC-WRT-68, AC-VND-35.

**D-440 — Refuse a write for what this Hibernate does with it (M52.64, 2027-01-01).**

Four refusals applied on every line and database although most of the writes stored the right row. Each now asks the
Hibernate module what the running provider does with this mapping and these attributes. Core refuses by
that effect and never sees a version, a strategy or a database (INV-6, INV-7, R-WRT-56).

**Causes in Hibernate.** None of them names a database, which only picks the insert strategy. Classes were read
in 6.6.58 and 7.4.14, and by bytecode in 7.0.10, 7.1.8, 7.2.0, 7.2.25 and 7.3.0. Only 6.6 and 7.4 were run. 7.0 has
neither `buildHandler` nor the lookup by table id, and already assigns a tuple, which is what `HibernateLine` answers
there. 7.1 to 7.3 match 7.4. That covers the first three causes. The last two were checked on 6.6.58 and 7.4.14 only,
so for 7.0 to 7.3 they are assumed, as is every patch release not named here.

- **A lost column.** From 7.1 `TableBasedInsertHandler` groups an insert's columns by the table id, which for a union
  parent is its sub-select, and looks them up by table name. Only the id survives.
  `HibernateLineTest.ac_vnd_36_the_table_handlers_look_a_union_column_up_under_the_wrong_name` shows it on H2 and
  MySQL and that 6.6 stores the value.
- **A skipped assignment.** `CteInsertHandler` keeps the conflict assignments whose columns are in the insert.
  `HibernateLineTest.ac_vnd_36_the_cte_handler_skips_an_assignment_of_a_column_not_inserted` shows it on PostgreSQL on
  both lines. 6.6 compares each column, so a whole embeddable assigned after one member was inserted keeps the
  other. 7 keeps an assignment if any of its columns is inserted (read in the class, assumed: the insert of a single
  member fails there).
- **One expression for several columns.** `BaseSqmToSqlAstConverter.visitSetClause` makes one assignment per column on
  6.6 and repeats the expression in each. 7 makes one per attribute, holding a tuple, which
  `AggregateColumnAssignmentHandler` stores under the first member of a document.
  `HibernateLineTest.ac_vnd_36_one_expression_repeats_its_first_column_or_copies_each` and
  `HibernateLineTest.ac_vnd_36_a_document_member_takes_the_whole_key` show both. Hibernate asserts against both, so
  they run without assertions, as an application does.
- **A copy that reads the id.** `EntityValuedPathInterpretation` copies a key's own columns only when both to-ones have
  the same target part object, and otherwise reads the target's primary key. Two keys of several alternate attributes
  never share one, even for the same attributes, unless one embeddable holds them. The write runs without an error
  (`HibernateLineTest.ac_vnd_36_a_copy_between_two_keys_reads_the_id`, and `ReferencedKeyCopyTest` has the shapes).
- **A document replaced.** On 6.6 a bulk `NULL` of a key of several columns, in a document inside a struct, replaces
  the whole document on PostgreSQL. Below an embeddable of a document it fails there. On 7.4 with H2 or MySQL a copy
  of one column below an embeddable of a document replaces its other members. MySQL rejects the copy unless the key is
  `NULL` (`HibernateLineTest.ac_vnd_36_a_nested_document_loses_its_other_members`). On PostgreSQL a `NULL` expression
  for one column does the same on 6.6. A document directly inside another is
  not nested in this sense: its members are written alone. `ReferencedKeyCopyTest` has every kind of expression in
  each of these places.

**Rules.**

- **Insert into a `TABLE_PER_CLASS` parent** (`MQ1805`). Refuse when a table strategy from 7.1 would lose a named
  column or the version's seed. `getSqmMultiTableInsertStrategy()` gives the strategy in use, also a configured one
  (`ParentWriteFactsTest.ac_vnd_36_the_configured_strategy_decides_the_insert`, every database). `buildHandler` on the
  strategy interface marks the lines that have the fault, closer than a major version. A `doUpdate` or `doNothing` is
  refused whole, since a hit would have been right but the statement cannot tell.
- **`doUpdate` there** (`MQ1804`). Refuse an assignment the CTE strategy would skip, an `UPDATE` write assignment
  included. A miss would have been right. The message offers adding the column, which changes what a new
  row stores, and updating first (`MultiTableInsertTest.ac_wrt_69_id_only_and_named_writes_share_no_path_facts`).
- **Abstract targets** (`MQ1805`). Refuse a bulk insert unless the discriminator of a `SINGLE_TABLE` root is a
  formula. Testing for a column instead would free an abstract class with no subclass, which has no discriminator and
  whose row no read accepts
  (`ParentWriteFactsTest.ac_wrt_69_a_missing_or_special_discriminator_does_not_pick_a_concrete_class`). On 7.4 a
  generated check constraint can reject the row, but the live schema is unknown. With a formula the row's values
  decide, and values that match no class store an unreadable row, which the guide says. `persist` cannot instantiate
  an abstract class and stays refused
  (`MultiTableInsertTest.ac_wrt_69_the_formula_selects_a_concrete_type_but_persist_needs_one_up_front`).
- **A copy as one expression** (`MQ1609`, `MQ1804`). Refuse where Hibernate repeats the first column: 6.x with several
  columns, an `@Any` and a key inside a key included (`KeyAssignmentTest`). The ownership check runs first. For an
  inverse one-to-one it is the only guard against overwriting the row's own primary key (`InverseCopyTest`, no
  database constraint).
- **Copy a multi-column key without a join.** For a to-one assigned whole by `setExpression`, keep the refusal
  (`MQ1609`, `MQ1804`) except for a bulk update into a primary key reference where the provider assigns each
  key part separately. The destination must hold the entity and the expression must return that type or a
  subtype. Allow non-path expressions of that type. For a path require
  a to-one of the updated root through embeddables only, referencing the id and reading every part locally.
  Hibernate 7.4.14 can join to read a parent's id and silently skip rows with a NULL source, including their
  other assignments. See `ReferencedKeyCopyTest.ac_wrt_69_only_a_local_id_copies_a_null_source_and_updates_both_rows`,
  `HibernateLineTest` and `EntityValuedPathInterpretation`. Comparing the translated statement is M52.65.
  Check each rendered bulk statement. A later chunk can return a different expression and fail after earlier
  chunks ran. A conflict function runs once per statement.
- **Wrong copies that still run as before.** A conflict assignment to a root to-one rendered through its
  `@EmbeddedId` still runs. Given the entity, Hibernate 6.6 can repeat the first column and 7.4 can copy
  an alternate key into the id columns (assumed until tested in the repo). On both lines an id copied into
  columns that reference other attributes can store the id in their place. A one-column copy between different
  references can store the wrong value. A one-column bulk copy that joins can skip rows with a NULL source
  on both lines (assumed until tested in the repo). These copies need the comparison in M52.65.
  So do three forms the copy without a join leaves open, all assumed until tested in the repo. Two foreign keys
  that share a column at different positions: MySQL assigns in order and can read the new value. Another
  assignment of the same update that joins: a row with a NULL source is skipped whole. An unsaved entity as
  the value: its missing id parts are stored as NULL.
  Assign each part explicitly or use a parameterized native update.
- **A composite key inside a document** (`MQ1004`, `MQ1609`, `MQ1804`). Refuse bulk and conflict assignments from 7
  where the dialect writes the aggregate member by member, on every database. Testing for a JSON descriptor would miss
  XML on PostgreSQL, which is wrong too (`AggregateValueTest.ac_wrt_69_an_xml_document_keeps_its_members`). On H2 and
  MySQL an executed assignment fails anyway, so there the refusal is a coded error and gives up a conflict miss that
  would have worked. `checkDocumentKey` is asked with the rendered path, so it also stops a `doUpdate` expression on a
  column typed as the target's `@EmbeddedId`, which renders `body.dest.id`. On 6.6 and for inserts Hibernate's own
  error stands, except in a `NESTED_DOCUMENT`. There no expression for a key of any width was right on either
  line, whatever the column's type, so each is refused, and so is an assignment of a whole
  key of several columns, `NULL` included (`AggregateValueTest`).

**Where width comes from.** Bulk expressions and the variable to-one check use the mapping and provider answers
under R-WRT-57. An unreported width alone adds no refusal there. Hibernate 6 can then store a wrong key with a
custom module. The expression branch of `checkConflictCopy` still checks the declared join columns or the
target's id attributes. It can refuse even without a provider answer.

**Rewrites.** Assigning each id attribute works on both lines at the root and in a document, in `doUpdate` and as a JPQL
update (`KeyAssignmentTest`, `AggregateValueTest`). Before, the message sent every such case to native SQL. Keys that
reference other attributes and `@Any` keep the native update. So does a `NESTED_DOCUMENT`, where assigning one
attribute fails or replaces the document as well. Advice for an abstract target names the concrete
subclass whatever else the provider reports, since `persist(...)` cannot create the target
(`ParentWriteFactsTest.ac_err_06_an_abstract_root_of_several_tables_names_its_concrete_subclass`).

**Given up.** A `doUpdate` refused for its copy is refused even when every row turns out to be inserted, where the
assignment would never have run.

**Other writes left to run.** For a one-column key in a `NESTED_DOCUMENT`, these can still store a wrong row
in addition to the copies above. They include a bulk `setNull` on PostgreSQL on both lines, and below an embeddable of the document
on 7.4 `setNull` on H2 and MySQL, and `set` on H2. A scalar sub-query of a to-one names no
path. A copy onto a `@MapsId` to-one changes the row's id, on every line for one column and from 7 for a composite one.
A custom or wrapping strategy gives no fact. On 6.6 with H2 or MySQL a `doUpdate` with a bound value into a
`TABLE_PER_CLASS` parent fails inside Hibernate and stores nothing
(`MultiTableInsertTest.ac_wrt_69_a_bound_conflict_value_fails_in_hibernate_6_where_it_uses_a_temporary_table`).

**Rejected.** A version or dialect name in core. Comparing conflict paths in core, which refuses `customer.id` after
`customer` was inserted. A width on `ForeignKeyMapping`, which cannot describe an `@Any` and does not separate the
lines. Treating two keys of the same alternate attributes as alike, which stored the id. Translating a trial
statement, which reads private classes on every factory.

If Hibernate fixes a fault, its fact refuses right writes, with an error and never a wrong row. `HibernateLineTest`
fails on that upgrade.

INV-6, INV-7, INV-11, R-WRT-14, R-WRT-34, R-WRT-54, R-WRT-56, R-WRT-57, R-VND-13, R-ERR-06, R-ERR-07, AC-WRT-56,
AC-WRT-57, AC-WRT-63, AC-WRT-65, AC-WRT-69, AC-VND-36, AC-INS-43.

## 2. Open questions

**Q-1 — Project name and coordinates.** Resolved by D-77.

**Q-2 — MySQL streaming default.** Resolved by D-91. `row-by-row` is faster but blocks other statements on the
connection until the result is read; `useCursorFetch` does not. The current default is `row-by-row` with the caveat
documented. Should the default flip? → `vendor/41` R-PRF-04, R-PRF-07.

**Q-3 — Minimum Hibernate version.** Resolved by D-78.

**Q-4 — Cursor serialisation.** Resolved by D-105. Was: `0.1-reserved` mentions a `Cursor` format for passing a keyset position to a client.
Should 0.1 ship an opaque encoded form (so a REST API can page without exposing column values), or leave it to callers?
→ SPEC.md §4.

**Q-5 — `Agg.of` scope.** Resolved by D-27.

**Q-6 — Bean Validation on change sets.** Resolved by D-15.

**Q-7 — Per-chunk commits without Spring.** Resolved by D-16.

**Q-8 — Per-page enrichment and to-many children.** Resolved by D-96. Was: A report model often needs more than its own row: a child
collection with its own columns (an order's lines), or a value computed per row by a lookup outside the query. Today the
caller does it: `export` hands each page to `pageTransformer` (`engine/21` R-PAG-09), but `page` and `list` have no
per-page hook, and `afterMap` runs per row, where a lookup is one query per row (D-11). A selection through a to-many
join is refused (R-PAG-13), so a child collection is a second query on the parents' keys, batched by hand within the
vendor's IN-list limit. Should 0.x add (a) a per-page hook on `page` and `list` matching `pageTransformer`, and/or
(b) a declared to-many child with its own `SelectSet`, loaded by the executor in batches on the parents' keys, reusing
the primary-key-first step-2 batching and clamp (R-PAG-07, D-32)? Either is new public API, and (b) must keep memory
bounded by one page (INV-4). → `api/11`, `engine/21`.

**Q-9 — The fetch-size hint in the built-in profiles.** Resolved by D-108. Was: The built-in profiles stream by passing the
`org.hibernate.fetchSize` hint, as `vendor/41` §2 mandates. That is provider behaviour inside a database profile,
against D-34's split, and under another provider the hint is ignored, so streaming may buffer. Should the hint move
to `ProviderSupport`? The resolver's warning on `hibernate.order_by.default_null_ordering` without
`model-query-hibernate` (`vendor/40` R-VND-07) reads a second Hibernate name in `jpa`, by necessity: it fires only
where no `ProviderSupport` exists to ask. → `vendor/41` §2, R-PRF-04, R-VND-07, D-34.

**Q-10 — A nested model from another module.** Resolved by D-45.

**Q-11 — Processor diagnostics hidden or missing (left from the M4 gate).** Resolved by D-107. Was: Two diagnostics wait for another to be
fixed, against R-DIAG-03: an `MQ3015` prefix clash is not reported while the clashing `@Join` fails its own check, and
an `MQ3014` is not reported while its path does not resolve. A model whose `root` is a type another processor generates
in the same round is skipped with no diagnostic and no QModel. Open: report the hidden codes in the same pass, and
defer such a model to a later round (reporting it if the type never appears), or document the gaps. → `processor/32`
R-DIAG-03.

**Q-12 — Detecting two entities mapped to one table.** Resolved by D-109. Was: A bulk write whose sub-query reads a second entity mapped to
the root's table is not detected (JPA exposes no table names, INV-7), so MySQL fails with error 1093 where the write
should have run key-first. Should `VendorProfile` or a jpa provider hook report an entity's table so that `jpa` can
detect it? → `api/14` R-WRT-11.

**Q-13 — Inspecting a fetch plan's child queries.** Resolved by D-104. Was: `conditions()` covers the query's own `where` and `having`
(D-101); a test cannot read a child query's filters, order or `maxPerParent`, which sit behind the `@EngineFacing`
`ChildLoad`. Should `FetchPlan` gain a public read-only view of its children, or should child queries be tested only
against a database? → `api/16` R-INS-06, `api/15`.

**Q-14 — Reading a to-one by id on a query model.** Resolved by D-136. Was: A query model reads a foreign key only
through the whole entity (`MQ3016`), a converter, or an entity that maps the column twice (D-124). Should
`@Column(attribute = "customer") Long customerId` read the id on a query model, as an update model writes it? Open:
whether it renders a LEFT join or the foreign-key column, and a TCK case with a `NULL` foreign key on every vendor.
Related: a `@GroupBy` on a whole-entity to-one column fails on PostgreSQL, since Hibernate groups by the foreign key but
selects every entity column; whether that is a diagnostic or a group by the id is open. → D-44, D-124.

**Q-15 — An opt-in returning emulation on MySQL.** Closed for 1.0 by D-221. Was: MySQL has no `RETURNING`, so D-129 refuses returning writes there
(`MQ4011`). A locked key read, a `whereKeys` write and a `byKeys` re-read give the same rows for an update and are
documented as a recipe; whether an explicit opt-in that does this inside the library is ever wanted is left open until
an adopter asks. → `rfc/0010`, D-129.

**Q-16 — A single-statement claim, and a typed `nextval`.** Closed for 1.0 by D-221. Was: D-131 keeps a claim to a locked key read and a `whereKeys`
write. On PostgreSQL one statement could do both (`WITH c AS (SELECT id … LIMIT n FOR UPDATE SKIP LOCKED) UPDATE … FROM
c … RETURNING …`), once a supported Hibernate API renders a locked CTE in DML; open whether to offer it. Also open: a
typed `nextval(String, Class<C>)` for a sequence read as an `Integer` or a `BigInteger` rather than a `Long`. →
`rfc/0010`, D-130, D-131.

**Q-17 — Refusals after a first statement.** Resolved by D-138.

**Q-18 — A `@RequiresFact` ArchUnit rule.** Not adopted by D-221. Was: Whether code that reads a profile fact must declare it, so the dry run's
coverage is checkable. → `rfc/0011` §5, D-133.

**Q-19 — Nested models bound in another module.** Closed for 1.0 by D-221. Was: Binding a nested model in a different persistence module from its
outer model. → `rfc/0012`, D-134.

**Q-20 — A to-one's id read without a join.** Closed for 1.0 by D-221. Was: Whether a read of the id form (D-136) renders the foreign-key column
with no join where the provider reports the foreign key references the target's basic id directly (owning side, no
`@NotFound`, no formula), a provider fact as D-117 and D-132 are. It reads the same rows as the `LEFT` join, so adding
it changes no result; it would let a locked read of the id form through instead of `MQ2211`, and lift `MQ3029`, since
the id would then come from the foreign-key column of the entity's own row. → D-136.

**Q-21 — Recursive sources counted as unique.** Resolved by D-147 (`tree(...)`, M26). Was: whether a duplicate-key check in the same statement (the spike's
`count(*)` against `count(distinct key)` over the CTE, counting the cycle-marked row too) lets a recursive source over
a tree count as unique, so fetch plans and keyset paging work on trees. It checks only the statement it runs in, so
export and keyset walks across statements need more. → `rfc/0013` §5, D-143; M26, `rfc/0014` (D-145), D-147.

**Q-22 — Sources over sources, and reading a source directly.** Resolved by D-150 (M27). Was: window and aggregate fields over the combined rows of
a set operation or a recursive source, and a source model's QModel also offering `query()`, so a source can be read
without a trivial outer model. → `rfc/0013` §3–§5, D-143; M27, `rfc/0015` (D-145).

**Q-23 — `generateChanges` on a model rooted at a source.** Resolved by D-145 (a code, M25.6). Was: a write needs an entity root, so a source model and a
model rooted at one generate no `changes()`, `update(...)`, `from(...)` or `delete()` today, and `generateChanges` is
ignored there. Should it instead be an `MQnnnn`, as a `@Child` or a `@Join` on such a model is? → D-144,
`processor/31` R-GEN-37, `processor/32`.

**Q-24 — Request-time values in a `@Computed` expression.** Resolved by D-198 (`QueryParam`, M34.3). Was: a
`@Computed` definition builds once into a constant, so a value known only per call ("count lines with the status the
request names", "days overdue relative to a date the caller passes") can't appear in it, correlated or not. A per-call
bound parameter node in any expression, bound when the query runs, would answer it without breaking INV-9. →
`rfc/0015` (Unresolved), D-150, `api/10` R-COL-17.

**Q-25 — `@Subtype`'s value type.** Closed for 1.0 by D-221. Was: `Class` only for now (D-154). A `String` (entity name or discriminator value) or
an enum through a converter is additive, once a use shows which; `JOINED` has no discriminator value to give, and a
`@Computed` CASE covers it today. → `rfc/0016` §4, D-154, `processor/30` R-PROC-43.

**Q-26 — `TABLE_PER_CLASS` id uniqueness.** Closed for 1.0 by D-221. Was: The concrete tables share no key, so `@Id` is unique by mapping, not by
the database, and is trusted as today; R-PAG-26's `MQ2213` is a partial guard on the reads that rely on a unique key,
while `list()` and offset pages stay unchecked. Revisited if a user needs keyset or export over such a root with ids
written outside JPA. → `rfc/0016` §6, D-154, `engine/21` R-PAG-26.

**Q-27 — Group keys and aggregates over treated fields.** Closed for 1.0 by D-221. Was: Refused in M28 (`MQ4016`): Hibernate narrows a grouped
statement to the treated subtype. The LEFT entity join on the id (spike S2.4) and a `min(root.id)` anchor beside the
original group key (S2.3) keep the NULL rule in every measured shape; a later release designs the rendering, measures
its cost and composition, and lifts the refusal, with `treat` on `@Aggregate`. → `rfc/0016` §2, §11, D-154, `api/10`
R-COL-35.

**Q-28 — The engine's value paths under `value_handling_mode=inline`.** Resolved by D-177. Was: RFC 0017's spike found
that `cb.equal(path, value)`-style binding, where Hibernate turns the value into a parameter itself, inlines the value
under `hibernate.criteria.value_handling_mode=inline`, while an explicit parameter never does. An operator's operand
is explicit (D-167); whether any engine value path (filters, writes, keyset cursors, sources) relies on Hibernate's
conversion, and so breaks R-FLT-08 under that setting, is unchecked. An audit and a TCK case under that setting would
answer it. An operator's value, typed by Hibernate's binder, stays `?` under it on both lines and Tier 1 (D-170,
AC-FLT-22); the other paths are still unchecked. → `rfc/0017` §1, D-167, D-170, `api/12` R-FLT-08, `rfc/0018` Part C
(M30, D-176).

**Q-29 — An inline count.** Resolved by D-177. Was: `CountMode.COUNT` runs a separate count statement (R-EXE-03);
Blaze-Persistence can instead inline `COUNT(*) OVER()` into the page query. That saves a round trip and takes the
total and the page from one snapshot without a transaction (cf. R-FCH-06), and counts groups on a grouped query.
Against it: the window evaluates the whole result before `LIMIT`, losing the top-N early stop, often slower than a
separate count on large sets; a page past the end returns no row and so no total, which needs a count fallback; keyset
pages carry no total (D-105); JPA Criteria has no window functions, so it sits behind `ProviderSupport` with `COUNT`
as the portable fallback (INV-7). If adopted, an opt-in `CountMode` constant, never the default; additive, so not
freeze-blocking. → `engine/20` R-EXE-03, D-34, D-51, D-105, `rfc/0018` Part A (M30, D-176).

**Q-30 — Case-insensitive string filters over a `@Convert` attribute.** Resolved by D-177. Was: on a JPA `@Convert`
`AttributeConverter`, `likeIgnoreCase` renders `lower(col) like ?` and Hibernate does not run the converter on the
bound value, so `EXACT` and `STARTS_WITH` return no rows with no error (`CONTAINS` happens to be right); converting
would not help, since `lower(col)` folds the stored value. `ConvertedLikeTest` pins this. `eqIgnoreCase` is probably
the same and is untested: confirm it first. Proposed direction: refuse `likeIgnoreCase` and `eqIgnoreCase` on a
`@Convert` attribute with `MQ1001` through a new `ProviderSupport` fact (core cannot see `@Convert` in the JPA
metamodel), by RFC, since it narrows shipped operators. Until then `api/12` R-FLT-07 documents the limitation. →
D-171, `api/12` R-FLT-07, INV-5, `rfc/0018` Part B (M30, D-176): proposes converting the value through the binder and
folding both sides in SQL instead of refusing; built so in M30.3 (`OperandBinder#converts`, `vendor/40` R-VND-24,
AC-FLT-33, AC-FLT-34).

**Q-31 — `COUNT` against a page over a predicate-only to-many join.** Resolved by D-177. Was: a filter through a
to-many join that selects no to-many column reaches `page` (R-PAG-13 lets it through), and its content statement has
no `DISTINCT`, so a root matching on several children is several rows, while `COUNT` reports `count(distinct root)`
(R-EXE-04). The total and the rows can then disagree (`warnOfContradictedTotal`). Found by RFC 0018's first review;
Part A falls back to `COUNT` here rather than inherit it. Whether the content statement should be distinct on the
root, or `COUNT` should count rows, is open; `Filters.exists` (R-FLT-12) avoids it today. `rfc/0018` Part D (M30,
D-176, user 2026-10-21) proposes a correlated semi-join holding the whole predicate. → `engine/20` R-EXE-02, R-EXE-04,
`engine/21` R-PAG-02, R-PAG-13, `rfc/0018` §A.3, Part D.

## 3. Risks

| Risk | Mitigation |
|---|---|
| Criteria API differences between Hibernate 6 and 7 | CI matrix on both. Version-specific code only in `model-query-hibernate`, behind small adapters. |
| Lombok naming rules drift | compile-testing cases per rule. A mismatch breaks compilation of the generated code loudly, not silently. |
| PostgreSQL streaming misuse (no transaction) | `checkStreamingPreconditions` fails fast; the Spring module opens a transaction automatically. |
| MySQL row-by-row streaming holds the connection for a whole export | Documented; keyset `export` is the recommended default for large exports. |
| `Optional` fields on models are unusual (not `Serializable`, need Jackson `jdk8`) | Documented. Only `@Join` fields use `Optional`; plain columns stay plain types. |
| `CASE WHEN … IS NULL` null-precedence fallback defeats index use | Used only without `model-query-hibernate`, and only when the requested precedence differs from the vendor default. |
| API churn before 1.0 | `@Incubating`, `0.x` versions, an explicit API review at M8, `japicmp` from 1.0. |
| Scope creep toward a general SQL builder | P-5 and `delivery/62` R-RDM-03. `QueryCustomizer`, `Agg.of`, `Filters.add` and, for bulk updates, `setExpression` are the only escape hatches, and each is documented as one. |
| Bulk writes surprise users who expect entity semantics (listeners, cascades, Envers and Bean Validation don't run) | Stated in the Javadoc of every write method and in the user guide. Flush and clear by default (`api/14` R-WRT-15), version increment by default (R-WRT-16). Clearing also detaches unrelated managed entities, whose later changes are then silently not written; stated in the same Javadoc, and `KEEP` is the alternative. The TCK pins down what the provider does for join tables and element collections. |
| A change set bound from a request lets clients write fields they shouldn't (mass assignment) | An update model lists exactly the writable fields, so the user guide recommends one per endpoint. `generateChanges` on a query model is documented as for internal use (`processor/30` R-PROC-19). |
| A timestamp `@Version` has the database's precision (one second on MySQL `DATETIME`), so two bulk updates in the same second leave the version unchanged and `expectVersion` misses the second | Documented; the user guide recommends a numeric `@Version` for rows that bulk updates touch. A TCK case pins the behaviour per vendor. |
| The spec drifting from the code | Every rule has an `AC-*` with a test named after it; the AC audit fails CI on an uncovered criterion (`delivery/60` R-QA-11). |
