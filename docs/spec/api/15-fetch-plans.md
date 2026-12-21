# 15 — Fetch Plans

**Covers:** `FetchPlan`, child models loaded by the library (`@Child`, `ChildField`), plans through a `@Join`
(`JoinField`), and per-page enrichers for fields the caller fills.
**Read when:** a model carries data its own row cannot select: a to-many child, a to-one child by key, or a value
looked up outside the query.
**Owns:** `R-FCH-*`, `AC-FCH-*`. The executor's page loops are `engine/20..21`; the generated constants are
`processor/31`; the codes are `reference/90`.

---

## 1. Shape

```java
@QueryModel(root = LenderEntity.class)
public record Lender(
        @PrimaryKey Integer id,
        String name,
        @Child(foreignKey = "lender.id") List<LenderSpiUrlConfig> spiUrlConfigs) {}   // to-many, on the child's FK

@QueryModel(root = LoanEntity.class)
public record Loan(
        @PrimaryKey Integer id,
        Integer catalogId,
        Integer artistId,
        @Join Optional<Lender> lender,
        @Transient Optional<ArtistProfile> artistProfile) {} // filled by the caller

static final FetchPlan<LenderSpiUrlConfig> SPI = FetchPlan.of(QLenderSpiUrlConfig.ALL);
static final FetchPlan<Lender> LENDER = FetchPlan.of(QLender.ALL)
        .child(QLender.SPI_URL_CONFIGS, SPI, c -> c.orderBy(QLenderSpiUrlConfig.NAME.asc()));

FetchPlan<Loan> loan = FetchPlan.of(QLoan.DEFAULT)
        .join(QLoan.LENDER_JOIN, LENDER)               // the same plan, re-rooted under the join
        .enrich(Enricher.byKey(
                l -> new ArtistKey(l.catalogId(), l.artistId()),
                keys -> profiles.find(keys, fields),   // caller code: one lookup per page
                (l, p) -> l.withArtistProfile(Optional.of(p)),
                QLoan.CATALOG_ID, QLoan.ARTIST_ID));

ModelQuery<LoanEntity, Integer, Loan> q = QLoan.query().fetch(loan).where(f -> ...).build();
ModelPage<Loan> page = loanRepository.findPage(q, pageable, CountMode.COUNT);   // children and profiles filled
ModelPage<Loan> other = loanRepository.findPage(q.withFetch(exportPlan), pageable, CountMode.NO_COUNT);
```

**R-FCH-01** A `FetchPlan<M>` is immutable (INV-9). It holds a `SelectSet<M>`, the children to load, the plans of
`@Join`ed models and the enrichers, each in the order added. `child`, `join` and `enrich` return copies. A plan nests to
any depth: a child's or join's plan has its own children, joins and enrichers. It is built bottom-up from immutable
parts, so it cannot contain itself; a self-referencing model (a tree) nests as deep as its plans are written. Naming
the same child or join twice in one plan throws `MQ1703`.

**R-FCH-02** `ModelQuery.Builder.fetch(FetchPlan<M>)` selects the plan's `SelectSet`, with its join plans' re-rooted
under their joins (R-FCH-07), and attaches the plan. `fetch` and `select` replace each other, last call wins as a
whole: `select` after `fetch` drops the plan, and logs a `WARNING` naming the model that it did. `build()` with
neither throws `MQ1202`. The query also selects every column the plan needs: each child's parent-side key and each
enricher's declared columns, recursively through joins (R-FCH-07). Those columns count as selected for every rule:
presence keys (R-QRY-04, `MQ1409`), phase consistency (R-QRY-09), to-many joins (R-PAG-13), grouping (R-AGG-08,
`MQ1401`) and counting (R-EXE-04). One that is read through a to-many join throws `MQ1702` on first execution, checked
once per definition as the phases are (D-21, D-201), since `build()` has no metamodel to tell a to-many join from a to-one.
`count`, which loads no children and runs no enricher, logs that check's failure as a `WARNING` and counts; the failure
is not remembered, so the next call that returns models throws `MQ1702`. Every call that returns models (`list`,
`one`, `first`, `one(query, key)`, `byKeys`, `page`, `export`) also builds each child statement of the plan, through its
join plans and the children's own plans, and checks a one-key round of it against the bind limit before its first
statement, a zero limit, no keys and an empty page included, so a child's refusals (`MQ1306`, `MQ1307`, the `MQ15xx`
codes, the child's own `MQ1702`) never follow a statement (INV-5, D-138). That check depends on the vendor's limits and
renderers, so it is remembered per factory and profile once passed.
*(D-154)* A treated node in a child statement, in a child's parent-side key, in a join plan's selection or in an
enricher's declared columns is a `CHILD` site, `MQ4016` before any statement of every call that returns models,
whatever the provider's `TreatRenderer` says (`vendor/40` R-VND-26); `count` loads no children and does not check it.
`select()` returns the selection without them, as it does without the primary key, so `orderedBy` cannot sort on
them; a join plan's re-rooted selection is part of `select()`. They stay filled on the returned models.

**R-FCH-13** `ModelQuery.withFetch(FetchPlan<M>)` returns a copy with the plan's selection and plan: a new definition
(D-21), checked as `build()` checks one. A (query, plan) pair that passed is remembered, by identity, in a static set
weak on both, not on the query (CC-IMM-01): a later `withFetch` of the pair returns the copy
already built, without the checks and the `DEBUG` build log, so a constant plan is checked once per query. The copy for a repeated (query, plan) pair is the same instance, so
D-21's first-run check runs once. A pair that threw is checked again. An
`orderedBy` copy keeps the plan. Use it when the plan depends on the call, such as an export's chosen columns,
or holds a bean the query definition must not.

**R-FCH-26** *(D-340)* `application.project(selection)` on `FetchPlan<M>` takes the selection's columns and
loads in selection order. For matching ordinary child fields, keep the application's compiled query, including
filters, order, key groups and bound. Recursively project its fetch plan onto the selected child's plan. For
matching value fields keep the application's bound. Match by field equality. A load only in the selection stays
unchanged. Omit loads only in the application. Map loads, correlated children, join plans and enrichers come
solely from the selection. Neither input changes. The resulting plan is checked as usual (R-FCH-02/13).
GraphQL checks grouping at the root and each matching child before projection (R-GQL-01).

**R-FCH-28** *(D-346)* `@Incubating public FetchPlan<M> projectCapped(FetchPlan<M> selection)` follows R-FCH-26
with one exception at every depth. For a matching ordinary child with a selected `firstPerParent(n)`, take
`firstPerParent(min(k, n))` over an application `firstPerParent(k)`, or `firstPerParent(n)` over an unbounded
child or `maxPerParent(m)`. Without a selected cap keep the application bound.
Selection-only children retain their queries. Neither input changes.
*Amended by D-349:* At every depth, reject `n > m` with `MQ1716` before returning a plan. Name the full path
from the root model through all enclosing children, the requested cap and the application maximum.
Equal and smaller caps pass. Ordinary `project` ignores selected caps.

**R-FCH-27** *(D-341, D-342, D-343)* A child with `firstPerParent(n)` needs a ranked round. At plan build,
before the parent statement even on an empty page (D-138), refuse with `MQ1715` for any of the following.

- A to-many join remaining after R-EXE-16, including one for an order term, selected column, filter or fetch-plan key.
  The `foreignKey` or `through` path matching the parent is allowed, including across multiple collections.
  The exemption covers only the match. A term reusing the same collection still counts as a read through it.
- A to-many join or an extra root added by the child customizer.
- A child without a primary key or an `Optional` child.
- A grouped child query.
- A treated node in the ranked body.
- A child over a source model or with a source join.
- A `String` parent key, since a collation can put distinct keys in the same partition.
- *Amended by D-347:* A `BigDecimal`, `Float`, `Double`, `float` or `double` parent key. A partition can merge
  Java keys that differ in decimal scale or the sign of zero.

The round requires `SourceFeature.WINDOW` (`MQ4015`) and a provider `SourceRenderer` (`MQ4014`), checked at the
same point as for window sources (R-SRC-11). There is no in-memory fallback.

Build the child twice by the same round path, including its joins, filters, customizer, key match and stable order.
The ranked CTE selects every child primary-key column, the parent key and `DENSE_RANK()` partitioned by the parent
key in that body's order, including null precedence (D-9) and the child key tie-breakers. The partition key is the
`foreignKey` or the raw parent key for a `through` child. Read the CTE as a second top-level root, matching the
parent key and every child key column and requiring rank at most `n`. Project shared key paths once. Compare child
key components null-safely so a null still reaches `MQ2201`. Keep the target join so a missing target takes no
rank. A repeated pair shares one rank. Across a collection the outer statement uses `SELECT DISTINCT` so copies
cannot consume the round limit. R-COL-28 applies to that selection (`MQ1509`).

Rebind the shared key parameter in both matches on every equal-size round (R-FCH-05). Charge both occurrences of
each key and all fixed JDBC binds, including provider padding on checked joins in both statements, filter and
order operands where rendered, the rank bound and the provider's limit bind. A positional order adds no bind.
Size the round at two binds per key after fixed binds, retaining the IN-list limit. The
one-key check adds two binds before the parent statement (`MQ1307`, D-138).

*Amended by D-348:* Both the one-key check and round sizing charge the order expression again in the window
and the outer order when the provider emulates explicit or configured null precedence. Both copies of the
child filter include provider padding on ordinary lists too, counting each copy once even with a key guard.
Preflight requires a provider padding bound even without an `IN` filter (`MQ4014` before the parent statement).

At most `keys × n` rows may come back. Set `setMaxResults(keys × n + 1)` and count distinct children per parent
as in R-FCH-11. Reaching that limit or reading more than `n` distinct children for a parent is `MQ2603` naming
`firstPerParent(n)`.

*Amended by D-342:* In a correlated two-root round (R-FCH-25), partition and match on the parent key selected
last. Build the lifted correlation in both the ranked body and the outer query and charge its binds in both.
With `correlatedChildRounds` off, each statement has one parent. Keep the ranked root, with the correlation and
parent key inside both copies of the `EXISTS`. The rank needs no partition and the root matches on the child key
alone. The round limit remains `n + 1`.

For a keyed or `through` child with key groups (R-FCH-18), each key belongs to one round. Bind the group's
values in every copy of the filter, including the ranked body. Size a `groupWhen` catch-all round at the same
two binds per key. `assumeInRange` keeps its meaning. Key groups on a correlated child remain `MQ1711`.

## 2. Children

**R-FCH-03** `@Child` marks a field of a `@QueryModel` filled from another `@QueryModel`'s rows. `key`, an attribute
path on the parent's root (default: its `@PrimaryKey` attribute), equals `foreignKey`, an attribute path on the child's
root (default: its `@PrimaryKey` attribute); both are validated against the entities, need not be model fields, and are
declared `String[]` but take one path in 0.2.0 (composite keys are `MQ3404`). The two attribute types are equal and not
arrays (INV-3, R-QRY-12). `foreignKey` may cross a collection, a many-to-many seen from the child's side (one child
row per parent it belongs to); `key` may not, since the parent would get a row per element (`MQ3402`, D-99). A
many-to-many mapped only on the parent's side uses `through` instead (R-FCH-14). The field is `List<C>` (to-many: `foreignKey` required, and `C` has a `@PrimaryKey`) or
`Optional<C>` (to-one); a `through` path ending at an `@ElementCollection` makes it a value child instead, a `List<E>`
or `Set<E>` of the element type, for which the processor generates a `ValueChildField<M, E>` (R-FCH-19). The processor
generates a `ChildField<M, C>` per other `@Child` that returns a copy of the parent with
the field set for a record (its canonical constructor), and the same instance with the field set for a class (its
setter), and refers to the child's generated class lazily,
so a `@Child` and a back-`@Join` between two models initialise in either order. A mapped row holds `List.of()`,
`Set.of()` or `Optional.empty()` until its child is loaded.

**R-FCH-04** `child(ChildField<M, C>, FetchPlan<C>)` loads a child; one not in the plan stays empty. An optional
`ChildQuery` adds child filters (`where`), an order (`orderBy`, closed by the child's primary key; the primary key alone
by default) and a bound (`maxPerParent`, `firstPerParent` or `unbounded`, R-FCH-11). Child rows are deduplicated on the
child's primary key per parent key, since a child filter through a to-many join can repeat them where the statement
keeps that join, as an order term through it does (`engine/20` R-EXE-16), while a many-to-many child
belongs to several parents (D-99); a value child's rows are never deduplicated (R-FCH-19, D-247). A to-one child that
finds two distinct rows
for one key throws `MQ2601` naming the child field. A to-one child without a `@PrimaryKey` is not deduplicated, so one
reached through a to-many path (a child filter or `foreignKey` crossing a collection) throws `MQ2601` on the repeated
rows unless it has a `@PrimaryKey`. A child's own refusals, of its filters, order, selection or a one-key round over
the bind limit, are thrown before the parent's statement, even when the page finds no parent (R-FCH-02, D-138).
A `foreignKey` that is the id of a plain to-one join (no `on(...)`, no treat) is matched on the association's id
path, `child.sale_id`, with no join unless another clause of the child statement uses that join (D-266), when the
parent's key column is the integral or `UUID` root `@Id` of the joined entity, read at the parent statement's root; a
key carried by any other column, read through a join plan's or a `through` child's join, or of another type keeps the
join (D-271).

**R-FCH-05** Keys match on attribute values before any converter, as primary keys do (R-COL-11): the parent's key is
read from its row when it is mapped, the child's `foreignKey` from the child's row, and the `IN` binds those values.
Per page, the distinct non-null parent keys are split into rounds of at most the largest power of two within the
vendor's limits (R-PAG-07, D-32; `primaryKeyFirstBatchSize` does not apply), each round one child query
`where foreignKey IN keys` with the `ChildQuery` filters and order; with key groups, within each group (R-FCH-18).
A child row whose key equals none of its round's keys (a case-insensitive or padding collation) throws `MQ2604` naming
the field and the value. The child plan then runs once
over all the page's child rows (its children, joins and enrichers), and the children are grouped by key and set on each
parent in child order. A page with no keys runs no child query. "Per page" includes the result of `byKeys`, whose
fetch plan runs once over every row of every chunk (`engine/20` R-EXE-13).

**R-FCH-06** A child query runs on the parent's `EntityManager`, inside the caller's transaction if any, through an
executor for the child's root entity (rooted at the parent's for `through`) with the parent executor's
`ModelQueryConfig`. It reads no entity (INV-2). Without a transaction (a Spring repository call outside one), a page and
its children are separate reads, as R-PAG-07's two steps are; run in a read-only transaction for one snapshot.

**R-FCH-14** `@Child(through = "path")` loads a child the parent's root reaches through an association path ending at
the child's root entity, typically a unidirectional `@ManyToMany` whose target has no way back. The child query is
rooted at the parent's root entity and joined INNER along `through`; the child model's selection, `@Join`s, filters
(`exists` and `add` included), order and customizer resolve against a `JoinContext` whose root is that join, so the
child's generated columns serve unchanged, and the parent's `key`, which must be its root's `@Id`, is read on the root
as the raw key (D-100). A customizer must resolve paths through its `JoinContext`; `query.getRoots()` holds the
parent's entity. `through` excludes `foreignKey` (`MQ3401`). A `through` path that crosses a non-association or an
embedded value, or ends at another type than the child's root, a `key` that is not the parent root's single `@Id`, or a
grouped child model, is `MQ3406`. Grouping, dedupe, bounds and rounds are as R-FCH-04/-05/-11. A path ending at an
`@ElementCollection` loads a value child (R-FCH-19, D-245) or a map child (R-FCH-20, D-248); `MQ3406` refuses a
path that crosses a collection before it, an embedded step, a path that goes on past the collection, or a parent root
with a composite `@Id` (D-253 lifted by R-FCH-20).

**R-FCH-18** *(D-204, D-205, D-206, D-208, D-209, D-212, `@Incubating`)* **Key groups.** `ChildQuery#keyGroups(KeyGroups<?,
?>)` reads a child's keys in rounds per group, each round binding its group's values into the same filter. A `KeyGroups`
is built by `KeyGroups.by(keyType, group)`, then `bind(param, value)` per `QueryParam` (a second `bind` of one param
replaces the first) and `groupWhen(GroupingRule, all)` (a second replaces the first), and is finished by one of two
endings, which the builder types make compulsory (D-206): `verifyMissing(all)` re-reads the keys that found no row with
`all`'s values, and `assumeInRange()` doesn't, so a row outside its key's group may not be read. It is immutable, may be
a `static final` constant (INV-9), and is compared by identity, as its functions and its rule are. `group` and each
`value` must be pure.

- **The terminal call.** `verifyMissing` or `assumeInRange` evaluates every `value(all)` once and keeps it: a `null` or
  mistyped catch-all value is `MQ1502` there, and a value function's exception propagates from it. `verifyMissing(all)`
  after `groupWhen(rule, all2)` with `!all.equals(all2)` is `MQ1708`. `GroupingRule.minKeysPerGroup(n)` (`keys >= n ×
  groups`, in long arithmetic) and `maxGroups(n)` (`groups <= n`) throw `IllegalArgumentException` for `n < 1`.
- **At the plan build**, with every other child refusal, before the parent's statement even on an empty page (R-FCH-04,
  D-138): `MQ1708` when `keyType` isn't the attribute type of the child's `foreignKey`, or of the parent's `key` for
  `through`, naming both; when a param the groups bind is read by nothing the child renders, or is also bound by the
  child model's own `bind`; and when `verifyMissing` binds nothing. A param the child reads that neither its model nor
  the groups bind raises `MQ1512` at plan build (R-COL-40). The message names the child model, param, read site and
  the child model's `ModelQuery.Builder#bind`, with `ChildQuery#keyGroups` as an option for eligible predicates.
  The child model's own `ModelQuery.Builder#keyGroups` applies only to its `byKeys` and
  `one(q, key)`. If those groups bind the missing param, the message also explains that scope (D-212).
  A to-many child (one matched on its `foreignKey`, or a `List` child loaded
  `through`, D-209) has no key unique per row, so a short list never shows as a missing key: `verifyMissing` there is
  `MQ1708`, and a group param may be read only bare on one side of a `compare` against a column in the child's `where`,
  as that column's lower bound (`GT` / `GTE` with the param on the right, `LT` / `LTE` with it on the left) or with
  `EQ`. Under a catch-all (`groupWhen` or `verifyMissing`, D-211) a group param may be read only so with `GT`, `GTE`,
  `LT` or `LTE`, and in one direction per param (`MQ1708` for one param bounding both ways), since one catch-all value
  can't stand for every group of an `EQ` or be the widest bound both ways. Under either restriction any other read (an upper bound on a to-many child, `NE`,
  under `NOT` or `EXISTS`, in a sub-select, `having` or join filter, inside an expression or a `@Computed` column) is
  `MQ1708`, naming the param. A to-one `through` child, with at most one row per key, takes either ending, and any read
  only under `assumeInRange()` without `groupWhen`. A value child (R-FCH-19) has no key unique per row either, so
  `verifyMissing` is refused for every value child (D-247, extending D-209); a basic value child's `ValueChildQuery`
  has no `keyGroups`, so neither ending can be written for it.
- **Before the first round.** Per load (a page, a `byKeys` result, an export batch), the engine calls `group` once per
  distinct non-null key and each `value` once per distinct group, all after the parent's statement and before the
  child's first round, so a refusal follows no child statement: a `null` group is `MQ2607` naming the key, a `null` or
  mistyped value `MQ1502` naming the param and a key of its group, and either function's exception propagates
  unwrapped (D-138's list). The groups are in the first-seen order of their keys, the keys in first-seen order within a
  group.
- **Rounds** (R-FCH-05). Each group is split into R-FCH-05's rounds, whose size counts the statement's own binds, the
  group's params once each; each round renders `key IN (…)` and the child filters with the group's values bound, so
  there is one statement text per definition and `IN` length. Each distinct key is in exactly one round, so R-FCH-04's
  dedupe, `MQ2601`, `MQ2604`, `maxPerParent` and the child order per parent are unchanged, and the child plan still
  runs once over all the load's rows. There is no cap on the number of groups.
- **`groupWhen(rule, all)`.** After every group and value ran, and only when the grouped rounds would outnumber
  R-FCH-05's ungrouped rounds for the same keys (never for one group or no keys), the engine calls
  `rule.group(keys, groups)` once per load, with the distinct keys and groups. `true` runs per group; `false` runs the
  ungrouped rounds with `all`'s values bound and no re-read. The rule's exception propagates unwrapped, before the
  child's first round. Without `groupWhen` every load runs grouped.
- **`verifyMissing(all)`.** After a grouped load's rounds, the keys that found no row are read again in R-FCH-05's
  rounds with `all`'s values bound, the statement text unchanged; rows found are returned as if the first round had
  found them, and `MQ2608` is logged as a `WARNING` once per child load, naming it and a sample key, never a bound
  value (D-95). When every key finds a row it adds no statement.
- The engine routes nothing, runs no round in parallel, and derives no group itself (D-205); enricher lookups
  (R-FCH-16) are not grouped.

**R-FCH-19** *(D-245, D-247, D-251, D-252, D-253, `@Incubating`)* **Value children.** A `@Child(through = "path")` whose
path ends at an `@ElementCollection` of basic elements (a converted type included), on the parent's root or after to-one
associations only (R-FCH-14), is a value child: a `List<E>` or `Set<E>` field of the element type, for which the
processor generates a `ValueChildField<M, E>` whose `with` sets the field as R-FCH-03's does. Its parent key is the
root's single `@Id`, read on the root whatever the model's `@PrimaryKey` names (an empty `key` defaults to it, any other
`key` is `MQ3406`), and the value child itself needs no `@PrimaryKey`. A parent rooted at a `@SourceModel` has no entity
to join along, so a `through` child there is `MQ3406` (R-FCH-14). `FetchPlan#values(field)` loads it,
`values(field, q -> q.maxPerParent(n))` bounds it, and one not in the plan stays empty. `ValueChildQuery` carries only
`maxPerParent` (`MQ2001` below 1): a basic value has no column for a `where`, an `orderBy` or a key group to read, so
none of them compiles. A value child named twice, or beside a child of its name, is `MQ1703`, and one on a grouped query
`MQ1704`; the parent's key is selected as a child's is (R-FCH-02).

- **The statement**, per round, is rooted at the parent's root entity and joined `INNER` along the path's to-one steps,
  then to the collection, with `joinList` for an `@OrderColumn` attribute; it selects the parent's key and the value,
  with `key IN (…)` in R-FCH-05's rounds (a value row whose key equals none of its round's keys is `MQ2604`). A
  parent whose path finds no owner (a `null` to-one) gets no value.
- **Bags.** Rows are never deduplicated, since there is no key to deduplicate on: two equal elements are two rows,
  and a `NULL` element is kept, never skipped. A `List` field holds them in row order; a `Set` field collects them
  into a `LinkedHashSet` in row order, keeping the first of equal values. That is safe only while the statement joins
  no other collection: a plural join besides the element collection (possible only through a hand-written field,
  since the processor refuses such a path with `MQ3406`) is `MQ1713` at the plan build, before the parent's statement
  even on an empty page, with a one-key round over the bind limit (`MQ1307`) and R-FCH-04's other refusals (D-138).
  The field also declares its element class, `elementType()` (a map child's `keyType()` and `valueType()`), which the
  plan build compares, boxed, with the join's Java type: another type is `MQ1001` naming the load (INV-3, D-260). An
  `@ElementModel` value's `valueType()` is the model class and is not compared; its columns are checked instead.
- **Order.** Per parent: the `@OrderColumn`'s `index()` if there is one, then the value itself for a basic element
  that is not a LOB; otherwise the order is unspecified. `NULL` sorts last on every vendor, an explicit `nullsLast`
  rendered as R-COL-12 does (D-261). A basic element type the database cannot order fails the load; mark it `@Lob`. Gaps in an `@OrderColumn` are not filled with `null`s, and an
  `@OrderBy` on the mapping is not read.
- **Bound.** `maxPerParent(n)` counts rows, before a `Set` field collapses equal values: a parent with more than `n`
  is `MQ2603`, and a round reads at most keys × n + 1 rows (R-FCH-11).
- **Field checks**, at compile time: a basic value child that is not a `List` or `Set` (an `Optional` included) is
  `MQ3407` (D-251); an element type the field doesn't hold, a converted type compared as
  its attribute type, is `MQ3002` (D-252, INV-3); `foreignKey` beside `through` stays `MQ3401`.
- **Seams.** `ChildStatements.run` renders a value load on chosen keys as a page's value stage does, and the
  portability dry run renders each value load of a plan on placeholder keys (R-INS-17). Basic values have no getter, so
  the select audit counts a loaded value child's field as selected and its elements as no read (RFC 0026).

**R-FCH-20** *(D-248, D-263)* **Map children.** A `through` path ending at an `@ElementCollection Map<K, V>` fills a
`Map<K, V>` field through `MapChildField<M, K, V>` and `FetchPlan#map`; `K` is a basic key (`@MapKeyColumn`,
`@MapKeyEnumerated`, `@MapKeyTemporal`), and `V` is a basic element or an `@ElementModel` of an embeddable. An entity
or embeddable map key, or a `Map<K, Entity>` association, is `MQ3408` at compile time (the latter naming the working
form `@Child(through = "…") List<…>`); an unmapped shape (List/Set over Map or Map over List/Set) is `MQ3407`.

- **Statement and order.** The statement joins `INNER` from the parent's root along the to-one path, joins the element
  collection map, and selects the parent key, `MapJoin.key()` and `value()` (or the element model's columns over
  `value()`), never `entry()`. The statement orders by the parent key only: no order by key, and the field is a
  `LinkedHashMap` in unspecified row order (D-248). A second collection join is `MQ1713`.
- **Duplicate keys.** Two entries with the same Java key for one parent throw run-time `MQ2609`, naming the field, the
  parent key and the map key (realistic with a lossy key converter).
- **Query and filter.** `map(field, q -> ...)` takes an immutable `MapChildQuery<K, V>` with `where` and
  `maxPerParent`. `where` uses the same `Filters<V>` and refusals as R-FCH-21, over the element model's columns on
  `value()`. A non-empty filter on a basic-valued map is `MQ1714` at the plan build, naming the field. There is no
  child ordering, key ordering or key filter.
- **Bound and rounds.** `maxPerParent(n)` bounds filtered entries counted in rows; exceeding it is `MQ2603`. Parent keys split
  into rounds over the vendor limit as other child stages do.
- **Seams.** `ChildStatements.run`, portability dry runs, treat checks and select audit include map loads.
  Element-model map values pass through the select-audit hand-off as other child models do, counting getter reads
  (R-INS-18); basic map values stay as basic value children (not counted per getter).

**R-FCH-21** *(D-246, D-247, D-251)* **Embeddable value children.** A `through` ending at an element collection of
embeddables fills a `List<C>` where `C` is an `@ElementModel` of that embeddable; the processor generates a
`ChildField<M, C>`. Other field shapes, a different element model or a non-element model are `MQ3407`. The element
model has columns over its embeddable, `ALL` and `MAPPER`, but no public `ROOT`, `query()`, `@PrimaryKey`, `@Child`,
`@Join`, `@FilterColumn`, `@GroupBy`, `@Aggregate`, `@JoinSource`, `@JoinEntity` or `QueryCustomizer`.
The child plan uses `FetchPlan.of` with the element model's select set; unselected fields keep their ordinary mapped
defaults (D-255).

- **Statement and bags.** The statement joins `INNER` from the parent's root over the to-one path, joins the element
  collection, and selects the parent key and the element columns. Every row is kept: duplicates and an all-null
  element, mapped to a model with null fields, included. A second plural join is `MQ1713` before the parent statement. The load is an element load when the resolved join
  is an element collection, whatever `isElement()` says: a field whose flag disagrees is `MQ1713` naming the load, on
  every path that builds the statement, `ChildStatements.run` included (D-259).
- **Order and filters.** `@OrderColumn` uses `joinList` and orders by `index()` before the child query's `orderBy`;
  otherwise order is unspecified. Child query filters and ordering may read element columns.
- **Bound and keys.** R-FCH-05's rounds and R-FCH-11's bound apply; the bound counts rows. `verifyMissing` on child
  key groups is `MQ1708` (D-209).
- **Seams.** `ChildStatements.run`, portability dry runs, treat checks and model-property walks include the load.
  Its models pass through the select-audit hand-off as other child models do, counting getter reads.

Keyed and `through` children may carry direct and nested entity joins. A generated correlated child with entity
joins is `MQ3039`. Hand-written correlated loads retain their entity joins (D-356, D-358).

**R-FCH-25** *(D-283, D-284; RFC 0032 Part B)* **Correlated children.** `@Child(correlated = true)` on a `List<C>` or
`Optional<C>` field names no `key`, `foreignKey` or `through` (`MQ3409`, processor/32); the processor generates a
`CorrelatedChildField<M, C>`, a sibling of `ChildField` kept out of the keyed child index. The children's match is
part of the call that loads them: `FetchPlan#child(CorrelatedChildField<M, C>, FetchPlan<C>, BiFunction<Filters<C>,
Outer<M, C>, Filters<C>>, UnaryOperator<ChildQuery<C>>)`, with no form that leaves the child query out (D-285), so the
bound is written in the call. The correlation runs once,
when the plan names the child, and the immutable plan records what it adds (INV-9); `outer.column(...)` lifts a parent
model column as R-COL-31 and R-FLT-17 do. A correlated child writes one of `maxPerParent(n)`,
`firstPerParent(n)` or `unbounded()` (R-FCH-11, D-341).
Refused at the plan build, before the parent's statement (D-138):

- `MQ1309` when the correlation lifts no parent column (its existing meaning, widened from `exists`).
- `MQ1310` for a sub-select `exists`, or an R-COL-31 scalar sub-query (`Correlated.count`, `exists`, `min`, ...),
  inside the correlation that lifts a parent column, as two levels are in R-FLT-17; a path `exists` inside it may read
  the lift. A lift resolved outside any correlation keeps `MQ1310`.
- `MQ1311` for a lift whose path crosses a to-many association, found from the provider's mapping when the child is
  built and checked, still before the parent's statement.
- `MQ1711` for a lift off the parent root's plain to-one associations (an entity join, a source join or a treated
  node); a lift read in the child's own `where`, order, selection, join filters or nested children (their queries and
  join plans, at any depth), or another correlated child's lift in this correlation; no bound
  written; key groups; a correlation that reads a `QueryParam` anywhere, its sub-selects included, even
  one the child query binds, since the correlation reads no `QueryParam` (a parent call's bindings don't reach the
  child's statement, and a parameter in the correlation is not a supported shape); a
  child query that is grouped or has no primary key, whatever the processor checked (`MQ3409`), since the per-parent
  dedupe keys rows by the primary key and the two-root statement groups by the child's keys alone (D-288). A lift
  through an embedded step, and one read in the child's customizer, are `MQ1711` found as `MQ1311` is: from the
  provider's mapping or the customizer when the child is built, still before the parent's statement. A lift crossing
  a join whose bound `joinFilter` reads a `QueryParam` is `MQ1711` at the parent query's `build()`, still before its
  statement, since the child's statement can't bind it (D-198; a `TableField#on` condition is Criteria code and reads
  none).

A lift scan of the child's own query leaves a nested correlated child's correlation alone: each correlated load
checked its own lifts when its plan named it, so a correlated grandchild is not `MQ1711` (D-286). The lift scan reads
on past a treated node of the child's own query, so a nested child's lift read after one is still `MQ1711`.

*Around the load.* A treated node read in the correlation is a `CHILD` site of the child's statement, refused with
`MQ4016` before the parent's statement as every child statement's treated node is (R-COL-35, `vendor/40` R-VND-26),
whatever the renderer answers; a lift off a treated parent node stays `MQ1711`. The select audit counts a correlated
child as it counts a keyed one: loaded, it is selected and its rows are handed off under the child select; unloaded,
reading it fails (R-INS-18, R-INS-20). `ChildStatements.run` and the portability dry run render its two-root round on
two placeholder parent keys, rooted at its parents whatever the executor's root (R-INS-17). `assertThatQuery(q)
.child(field)` asserts its child query and `hasCorrelation(...)` its correlation (R-INS-06, D-287).

*Execution.* Per round the child's statement has two roots, the child's entity and the parent's, in plain Criteria:
`from Child c, Parent p where <child filters> and <correlation> and p.id in (:keys)`, selecting the parent's raw key
last (D-100). The child root is passed by reference, never found by root order. The child's selection, joins,
filters, order and customizer resolve on `c`; the correlation's lifts resolve on `p` in the same statement, with
their own join cache, so a self-correlation never reads a child column on `p`. Every join a lift crosses renders
`LEFT`, keeps its `ON` and replays the parent query's non-parameterized `joinFilter` on that join, so a correlation
never changes the parent's rows and `isNull` or `or` on a lifted column matches as written (R-FLT-27). A customizer
replaces only the child's own filters; the correlation, then the key match, are ANDed once after what it left. A
child customizer sees the parent's entity in `query.getRoots()` and must resolve the child's paths through its
`JoinContext`, as for a `through` child: a predicate put on the parent's root filters parents and drops children. A
correlation through a to-many join of the child renders in a semi-join on the child's root, so it matches an element
independently of the child's filters through the same path and a child row comes once per parent (D-286). A
correlated child's executor is rooted at the parent's entity (R-FCH-06). Rounds are R-FCH-05's: the correlation's
binds count in R-FCH-02's one-key bind check and in each round's size. Rows are grouped by the parent key, deduplicated
on the child's primary key per parent, ordered per parent by the child order closed by that key, and bounded as
R-FCH-11 bounds a keyed child (`keys × n + 1` rows a round; a to-many order's repeats count before dedupe; `MQ2603`).
A to-one correlated child with two distinct rows is `MQ2601`; a parent key read back equal to no requested key is
`MQ2604`. A child matched to many parents gets its children set on each instance. The engine's reference,
`EngineSwitches#correlatedChildRounds` off, loads each parent alone: `from Child c where exists (select 1 from Parent p
where <correlation> and p.id = :key)`, through R-FLT-17's correlated sub-query lift with its own key bind, the
lifted joins `LEFT` with the same join filters. The rendered shapes are unit-tested over H2 in the JPA module, where
a Criteria provider exists; the vendor runs are TCK (AC-FCH-57).

## 3. Joins

**R-FCH-07** `join(JoinField<M, N>, FetchPlan<N>)` applies a nested plan to the models a `@Join` produced. The nested
plan's selection and needed columns are re-rooted under the join, as the generated join constants are, and added to the
parent's selection, so one plan serves on its own and nested. A join plan whose join ends up with no column of the
query's selection at or below it, at any depth, throws `MQ1701`; one whose nested plan selects an `AggregateField` or an
`ExpressionField`, which cannot be re-rooted under a join, throws `MQ1705`. A join plan whose nested plan selects
or enriches a named-source or entity-join column throws `MQ1003`. These checks run at `build()` and `withFetch`.
The processor generates a `JoinField<M, N>` per `@Join`, carrying the join's `TableField` and returning a parent copy
with the nested model replaced; an empty `Optional` (a LEFT join that found nothing) is skipped. An INNER `@Join`
narrows the rows
exactly as selecting it does.

## 4. Enrichers

**R-FCH-08** An `Enricher<M>` is caller code run once per page, declaring the columns it reads (selected per
R-FCH-02). `Enricher.byKey(key, lookup, with, columns...)` reads a key per model, looks the distinct keys up in one call
and copies each model with its value (a model whose key is absent or `null` is left as is), so size and order cannot
change; it is the one-key case of `byKeys` (R-FCH-15), and a lookup returning `null` throws `MQ2606`. `Enricher.of(page -> ..., columns...)` takes the page and returns it filled, one model per position, in the page's
order: position `i` of the result replaces position `i` of the page (a plan serves a query alone and nested, and a
nested model is put back by position, D-102). A result of another size, or with a `null` element, throws `MQ2602`. Exceptions propagate unwrapped. Within a plan,
children, joins and enrichers run in R-FCH-17's order; a nested plan's enrichers run before the outer plan's, and a
join plan's enricher gets one entry per present nested model, duplicates included. The library never
fills a `@Transient` field. `afterMap` and the mapper's finisher run per row before any plan, so they cannot see
children (R-QRY-05). Both already see `selected().loaded(child)` as true for a planned child, while the
field is still empty. Calling `selected().orEmpty(child, accessor)` then reads that still-empty field (R-QRY-18).
A child filled only by an enricher through `with` answers false (R-COL-22).

**R-FCH-15** *(D-114)* **An enricher over several keys per model.** `byKeys` routes each key's value to its own
field:

```java
public static <M, K, V> Enricher.Keys<M, K, V> byKeys(Function<? super Set<K>, ? extends Map<K, ? extends V>> lookup);

public static final class Keys<M, K, V> {                  // @Incubating; immutable, each call returns a copy
    public Keys<M, K, V> key(Function<? super M, ? extends K> key, BiFunction<? super M, ? super V, ? extends M> with);
    public Keys<M, K, V> batchSize(int maxKeysPerLookup);  // at least 1, else MQ1707; unset = one lookup per run
    @SafeVarargs public final Enricher<M> reading(ColumnField<M, ?, ?>... columns);   // MQ1706 with no key
}
```

```java
Enricher<DeliveryView> parties = Enricher.<DeliveryView, PartyKey, Profile>byKeys(
                keys -> profiles.find(keys, fields))
        .key(DeliveryView::senderKey, DeliveryView::withSender)
        .key(DeliveryView::recipientKey, DeliveryView::withRecipient)
        .key(DeliveryView::courierKey, DeliveryView::withCourier)
        .key(DeliveryView::approverKey, DeliveryView::withApprover)   // null when absent: skipped
        .batchSize(1000)
        .reading(QDeliveryView.SENDER_PARTY_TYPE, QDeliveryView.SENDER_PARTY_ID, /* … all 8 */);
```

Java cannot infer `M` through a builder chain of implicit lambdas, so `byKeys` takes explicit type witnesses.

- For each model in page order and each key in the order declared, a `null` key is skipped and never looked up.
- The distinct non-null keys across models and keys go to **one** lookup call per run (a page, or an export batch,
  R-FCH-09), as an unmodifiable set in first-seen order. With `batchSize(n)`, they go in consecutive chunks of at most
  `n` keys in that order, one call per chunk, one after another on the calling thread; a key is in exactly one chunk,
  and only the values for a chunk's own keys are used.
- Each value found is set through its key's `with`, in key order; a value shared by several keys or models is passed to
  each. An absent key, or a `null` map value, leaves the model as is. Size and order cannot change.
- A lookup returning `null` throws `MQ2606`; `reading` with no `key` throws `MQ1706`, and `batchSize` below 1
  throws `MQ1707`, both at definition. Exceptions from the lookup propagate unwrapped.

**R-FCH-16** *(D-114)* **The library chunks keys only by `batchSize`, and never partitions them.** A lookup over
several sources (one datasource per party type, say) splits the keys of its call itself. With `batchSize(n)` set to the
smallest source's limit, each source gets at most one call per chunk, never with more than `n` keys; a source with a
smaller limit, or one called in parallel, is the lookup's own concern.

**R-FCH-17** *(D-114)* **The order within a run, and per-call state.** Within a run, the plan's children run in the
order added, each child plan whole, its enrichers included; then its join plans in the order added; then its enrichers
in the order added. Each step completes, its effects visible, before the next starts; the thread is not promised.
Per-call inputs (the profile fields a request asks for, a cache shared with a child's enricher) are captured by
building the enricher and its plan per call and applying it with `withFetch` (R-FCH-13), which runs no statement of its
own. Such a plan holds caller state and must not be shared across calls (INV-9); a cache it captures spans export
batches and is the caller's memory, outside INV-4.

## 5. Where a plan runs

**R-FCH-09** A plan runs on the models a call returns or passes on, once per page: `list` (one page), `page`
after the `hasNext` probe row is dropped (offset, keyset and primary-key-first), `export` on each page after grouped
dedupe and before `pageTransformer`, and their Spring forms (`findAll`, `findPage`, `export`). It never runs for
`count` or under `ONLY_COUNT`. Paging state (cursor, keys, dedupe) is read from rows, never from what a plan returns. The last `export` page is the
exception to "exactly the returned models": the plan runs on the whole page and `limit` cuts after, since
`pageTransformer` can change the item count, so a plan may load children for models the sink never sees.
`stream` with a plan that has a child, join plan or enricher throws `MQ2605` before any statement, naming `export`.

**R-FCH-10** A child on a grouped query, at any join depth, throws `MQ1704` at `build()`, before `MQ1401`: a grouped
row has no single key. An enricher's columns on a grouped query must be group keys (`MQ1401`).

**R-FCH-11** INV-4's page includes its children. `maxPerParent(n)` bounds them: each round reads at most
`keys × n + 1` rows (`setMaxResults`), and reaching that, or a parent with more than `n` distinct children, throws
`MQ2603` naming the key with the most rows read.
`firstPerParent(n)` (`@Incubating`) keeps the first `n` distinct children per parent in child order without failing
on extra children. The last of `maxPerParent(n)`, `firstPerParent(n)` and `unbounded()` replaces any earlier bound
(D-341). Both numeric bounds throw `MQ2001` at the call for `n < 1`. A keyed child defaults to unbounded,
as the user guide explains. A correlated child requires an explicit choice (R-FCH-25).

**R-FCH-12** At `DEBUG`, each child load logs the child field, the number of keys and of rounds; with key groups
(R-FCH-18) also the number of groups and whether it ran grouped, and a second line the number of keys a
`verifyMissing` re-read takes; at `TRACE`, each round's statement logs as any statement does (D-95).

## 6. Acceptance criteria

| ID | Criterion |
|---|---|
| AC-FCH-01 | A three-level plan (parent → to-many child → its to-many child) loads every level on `list`, offset `page`, keyset `page`, primary-key-first `page` and `export`, with the parent page's rows, order and totals unchanged (R-FCH-01, R-FCH-05, R-FCH-09). |
| AC-FCH-02 | A to-one child by key loads; two distinct rows for one key throw `MQ2601`; repeated child rows from a to-many child filter are deduplicated (R-FCH-03, R-FCH-04). |
| AC-FCH-03 | Child keys above the vendor's limit split into rounds; a page with no keys runs no child statement; a converted key column matches on its attribute value; a case-insensitive collation's unmatched child row throws `MQ2604`; a child whose one-key round passes the bind limit (`MQ1307`), or whose own filter is refused at build (`MQ1306`), is refused before any statement by `list` (a zero limit included), `first`, `one(query, key)`, `byKeys` with no keys, `page` and `export` over an empty result (R-FCH-05, R-FCH-02, D-138). |
| AC-FCH-04 | Child filters and order apply, closed by the child's primary key; the default order is the primary key (R-FCH-04). |
| AC-FCH-05 | One plan fills a model on its own and through a `@Join`, including two aliased joins to one entity and a LEFT join that found nothing; the re-rooted columns equal the generated join constants; a join plan with nothing selected throws `MQ1701`, and one selecting an aggregate throws `MQ1705`; a join plan whose nested plan selects or enriches a named-source or entity-join column throws `MQ1003` (R-FCH-07). |
| AC-FCH-06 | `byKey` and `of` enrichers see their columns selected and run once per page after children, nested first; `of` returning another size or `null` throws `MQ2602` (R-FCH-08). |
| AC-FCH-07 | `stream` with a plan throws `MQ2605`; a child on a grouped query throws `MQ1704`; a plan column through a to-many join throws `MQ1702` on first execution, except on `count`, which logs a `WARNING`; a duplicate child throws `MQ1703`; `count` and `ONLY_COUNT` run no child query; the probe row's children are never loaded (R-FCH-01, R-FCH-02, R-FCH-09, R-FCH-10). |
| AC-FCH-08 | `maxPerParent` throws `MQ2603` within one round's cap, and `MQ2001` below 1 (R-FCH-04, R-FCH-11). |
| AC-FCH-09 | `withFetch` returns a definition with the plan's selection, `orderedBy` keeps it, the original is unchanged, and a (query, plan) pair is checked once; `select` after `fetch` drops the plan with a warning (R-FCH-02, R-FCH-13). |
| AC-FCH-10 | The processor generates `ChildField` and `JoinField` for records and setter classes, a mutual `@Child`/back-`@Join` pair initialises in either order, a nested model from another module works (D-45), and each of `MQ3401`–`MQ3405` has a compile-failure case (R-FCH-03). |
| AC-FCH-11 | A many-to-many child loads both ways on Tier 1: through a `foreignKey` crossing the child's collection, and through `through` on a unidirectional `@ManyToMany`; a child shared by two parents appears under both; a child filter and order apply through `through`; `MQ3406` has a compile-failure case (R-FCH-03, R-FCH-04, R-FCH-14). |
| AC-FCH-12 | A nested plan's enricher, applied through `join`, fills a `@Transient` field of the joined model: each joined model is enriched and the lookup runs once per page (R-FCH-07, R-FCH-08, D-111). |
| AC-FCH-13 | An `Enricher.byKey` with a composite record key looks the page's distinct keys up in one call, leaves a model whose key is absent unchanged, and is reused across a root query and a nested plan (R-FCH-08, D-111). |
| AC-FCH-14 | A `byKeys` with sender, recipient, courier and a nullable approver of a `(partyType, partyId)` record: one lookup per page with the distinct non-null keys across models and keys; a party in two roles or two models is looked up once and its value lands in every role's field; a null approver is never in the set and leaves `approver` as mapped; the 8 declared key columns are selected while the model's selection omits them (R-FCH-02, R-FCH-15, D-114). |
| AC-FCH-15 | `byKeys` runs on `list`, offset, keyset and primary-key-first pages and once per `export` batch, through a join plan and a child plan; a `null` lookup result throws `MQ2606` for `byKey` and `byKeys`; no key throws `MQ1706` and `batchSize(0)` `MQ1707` (R-FCH-09, R-FCH-15). |
| AC-FCH-16 | `batchSize(n)` over `d` distinct keys makes `ceil(d / n)` lookup calls of at most `n` keys each, in first-seen order, no key in two calls; with recipe 8's lookup split by party type, each type's source is called at most once per chunk (R-FCH-15, R-FCH-16). |
| AC-FCH-17 | In a plan built per call, a party the movements `@Child` enricher loaded is not looked up again by the order's enricher; applying the per-call plan with `withFetch` adds no statement (R-FCH-13, R-FCH-17). |
| AC-FCH-18 | A join plan selecting an expression throws `MQ1705` (R-FCH-07). |
| AC-FCH-19 | Per vendor and line, a child load over keys of three groups runs one round per group with each group's values bound, one SQL text per `IN` length, children per parent in child order (R-FCH-05, R-FCH-18). |
| AC-FCH-20 | A group over the bind limit is split within the group; the group's binds count against the budget (R-FCH-05, R-FCH-18). |
| AC-FCH-21 | At the plan build, before the parent statement, even on an empty page: `MQ1708` for a key-type mismatch, an unread group param, `verifyMissing` with no `bind`, and on a to-many child (a `List` `through` child included, D-209) `verifyMissing` or a group param read as an upper bound, and on a to-one child with `verifyMissing` or `groupWhen` a group param read as `EQ`, `NE`, under `NOT`, inside an expression or bounding both ways (D-211); `MQ1512` for a param no group binds, and for one only the child model's own `keyGroups` bind, whose message says that `ChildQuery#keyGroups` is the one a child load takes, with no such hint for a param they don't bind (R-FCH-18, D-138, D-212). |
| AC-FCH-22 | `MQ2607` on a `null` group, `MQ1502` on a `null` or mistyped value, and a group function's unwrapped exception all occur after the parent statement and before the child's first round, with no child round run (R-FCH-18, D-204). |
| AC-FCH-23 | A to-many child with a lower bound only loads a line created in the month after its order's month: the list is complete (R-FCH-18, D-206). |
| AC-FCH-24 | A to-one `through` child with `verifyMissing` loads a child whose range column lies outside its key's group through the re-read and logs `MQ2608` once per definition; when every key finds a row, no re-read runs (statement count) (R-FCH-18, D-206). |
| AC-FCH-25 | With `groupWhen`: a child load whose rule returns `false` runs R-FCH-05's chunks with `all`'s values bound and no re-read, and one whose rule returns `true` runs per group (statement count; children equal for rows inside their group); under `assumeInRange()` a row outside its group is found on the `false` branch only; the rule isn't called for one group, for keys whose ungrouped chunks equal the grouped rounds, or for no keys; a `null` value of any group is `MQ1502` on either branch and the rule's exception propagates unwrapped, both before the child's first round; `MQ1708` at the plan build for a group param read with `EQ` (R-FCH-18, D-208). |
| AC-FCH-26 | The processor generates a `ValueChildField` for a `List` and a `Set` field through an element collection on the parent's root, an `@OrderColumn` one included, and after a to-one association, matching its golden file; a parent whose `@PrimaryKey` is not its `@Id` keys on the root's `@Id`; the record copy keeps `null`s and repeats in a `List` and the first of equal values in a `Set` (R-FCH-03, R-FCH-19). |
| AC-FCH-27 | Compile failures: `MQ3406` for a value child's path crossing a collection, through an embedded value, past the collection, a `key` not the parent's `@Id`, a composite parent `@Id`, and a parent rooted at a `@SourceModel`; `MQ3407` for an `Optional` or `Collection` field, a `List` or `Set` over a `Map` collection, and for embeddable elements without a matching `List` element model; `MQ3408` for an entity or embeddable map key and for a `Map<K, Entity>` association; `MQ3002` for a mistyped basic element; `MQ3401` with `foreignKey` and for a `Set` of a model; `MQ3406` for a model child whose `through` ends at a basic element collection (R-FCH-14, R-FCH-19, R-FCH-20, D-248, D-251, D-252). |
| AC-FCH-28 | `FetchPlan#values` returns a copy, leaves the original selection-only, selects the parent's key, and carries `maxPerParent` as the load's bound (R-FCH-02, R-FCH-19). A hand-written `ValueChildField` declaring another element type than the collection's is `MQ1001` naming the load, before the parent's statement; a converted element (`STATES`) passes (D-260; `ValueChildTest.ac_fch_28_*`). |
| AC-FCH-29 | `MQ1703` for a value child named twice or beside a child of its name, `MQ2001` for `maxPerParent` below 1, and `MQ1704` for a value child on a grouped query (R-FCH-10, R-FCH-19). |
| AC-FCH-30 | On Tier 1 and both lines, value children load as bags: a repeated element twice and a `NULL` element kept in a `List`, a `Set` keeping one of each, a converted element read back converted, the `@OrderColumn` order with its `NULL` at its index, values otherwise ordered by value with `NULL` last on every vendor (D-261), and a parent with no element empty (R-FCH-19, D-247). |
| AC-FCH-31 | A holder's values load through a to-one association, a parent with no holder getting none; keys over the vendor's limit load in rounds with the same values (R-FCH-05, R-FCH-19). |
| AC-FCH-32 | `maxPerParent(3)` over four rows of three distinct values is `MQ2603` for a `List` and a `Set` field, and `maxPerParent(4)` holds; a value statement joining another collection is `MQ1713`, and a one-key round over the bind limit `MQ1307`, both before any statement on an empty page; `ChildStatements.run` on a value load prepares the statement a page of those parents prepares, and refuses another executor and no, repeated or `null` keys; the portability dry run renders each value child of a plan on two placeholder keys, bound and inline (R-FCH-19, `api/16` R-INS-17, D-138, D-247). |
| AC-FCH-33 | Element children keep duplicate and all-null rows, nested and converted attributes, order-column order and empty parents; a to-one path reaches its holder's elements (R-FCH-21). |
| AC-FCH-34 | Element child filters, ordering and partial selection apply to element columns, with unselected fields at their defaults (R-FCH-21, D-255). |
| AC-FCH-35 | The element child's bound counts duplicates and all-null rows and throws `MQ2603` when exceeded (R-FCH-21). |
| AC-FCH-36 | An additional collection join is `MQ1713` before the parent statement; element-child `verifyMissing` is `MQ1708`, and an element-child customizer is `MQ1704` (R-FCH-21, D-255). An element child whose `isElement()` disagrees with its join, over an association path or not, is `MQ1713` naming the load on `list` and on `ChildStatements.run` alike (D-259; `ElementModelChildTest.ac_fch_36_a_field_whose_flag_*`). |
| AC-FCH-37 | Element child loads split over the vendor key limit; `ChildStatements.run` and portability dry runs render their statements (R-FCH-21). |
| AC-FCH-38 | Element child models pass through select-audit, which counts their getter reads (R-FCH-21, R-INS-18). |
| AC-FCH-39 | Map children load into a `Map<K, V>` field through `FetchPlan#map` in unspecified row order, with basic elements, enum map keys and embeddable element models, empty parents keeping an empty map (R-FCH-20, D-248). |
| AC-FCH-40 | A to-one association reaches a holder's map; keys over the vendor key limit split into rounds with identical entries (R-FCH-20). |
| AC-FCH-41 | Duplicate map keys for one parent throw `MQ2609`, naming the field, parent key and map key; realistic with a lossy key converter (R-FCH-20, D-248). |
| AC-FCH-42 | `maxPerParent` counts rows and throws `MQ2603` when exceeded (R-FCH-11, R-FCH-20). |
| AC-FCH-43 | A map statement joining an additional collection is `MQ1713`; `ChildStatements.run` and portability dry run render map loads on chosen keys and refuse another executor, no, repeated or null keys (R-FCH-20). |
| AC-FCH-44 | An association of type `Map<K, Entity>` loads as a list of models through `@Child(through = "...") List<Model>` (D-248). |
| AC-FCH-45 | `MQ1703` for a map child named twice or beside a child or value child of its name, `MQ2001` for `maxPerParent` below 1, and `MQ1704` for a map child on a grouped query; `FetchPlan#map` returns a copy and selects the parent key (R-FCH-10, R-FCH-20). A `MapChildField` declaring another key or value type than the map's is `MQ1001` before the parent's statement, and a converted key (`CASE_LABELS`) passes (D-260; `MapChildTest.ac_fch_45_*`). |
| AC-FCH-46 | Element-model map values pass through select-audit, which counts their getter reads (R-FCH-20, R-INS-18). |
| AC-FCH-47 | A map value filter loads only matching element-model entries and leaves other parents' maps empty; `maxPerParent` counts the filtered rows and throws `MQ2603` when those exceed the bound. The filtered statement matches the vendor snapshot and is rendered by `ChildStatements.run` and portability dry runs (R-FCH-20, D-263). |
| AC-FCH-48 | A non-empty filter on a basic-valued map fails with `MQ1714` naming the field at plan build; an empty filter is allowed. An element-model filter with an unbound parameter is `MQ1512` at plan build (R-FCH-20, D-263). |
| AC-FCH-49 | `MapChildQuery` keeps its original filters and bound when copied, and `where` replaces earlier filters (R-FCH-20, INV-9). |
| AC-FCH-50 | Without observers, fetch-plan list reads and nested child rounds retain mapped models and captured raw/scoped keys instead of a `Row`/`Loaded` per row, with alias-based `Tuple` access. Models, child order, dedupe (including filter-only to-many joins), key groups with `verifyMissing`, bounds, nested/value/map children and diagnostics match retained-row execution; observer calls and parent paging keep retained rows and cursor values (R-COL-10, INV-9, D-184, D-241; `HandOffTest`, `FetchPlanDirectTest`). |
| AC-FCH-53 | Each `CORRELATED_CHILD` catalogue case equals its per-parent reference (`correlatedChildRounds` off) on the generated fixture, in rows, values, children per parent, order, failures and rows read: range, equality, mixed and custom-operator correlations, a path `exists`, lifts through an `INNER` and a `LEFT` `@Join` whose target is missing with `eq`, `isNull` and `or`, a self-correlation, a parent `@PrimaryKey` other than its `@Id`, to-many and to-one (`MQ2601`), a shared child with its own correlated children, a child filter through a to-many join, `maxPerParent` (`MQ2603`) and `unbounded()`, rounds at the bind limit, a parent reached through a join plan, a correlated grandchild, `list`, offset and keyset pages, primary-key-first, inline count, export and `byKeys`; `MQ1711`, `MQ1309`, `MQ1310` and `MQ1311` on empty pages. The five planted faults are each caught (R-FCH-25, R-QA-12, R-QA-15; RFC 0032 Part E). Run `CorrelatedChildDifferentialTest.ac_fch_53_*`. |
| AC-FCH-56 | A correlated child's correlation runs once into a new plan; `unbounded()` replaces a bound; `MQ1703` when named twice. Refused at the plan build: `MQ1711` for no bound written, key groups, a correlation reading a `QueryParam` (directly, in a sub-select `exists`, or one the child query binds), a hand-written child query with no primary key or a grouped one, a lift through an entity join, a source join or a treated node, a lift read in the child's `where`, order, selection, join filter or a nested child's `where`, and another child's lift; at the parent query's `build()`, `MQ1711` for a lift crossing a join whose `joinFilter` reads a `QueryParam`; `MQ1309` for a correlation lifting nothing; `MQ1310` for a sub-select or a scalar sub-query lifting the parent column, while a path `exists` may. Before the parent's statement: `MQ1311` for a lift crossing a to-many join, `MQ1711` for one through an embedded step and for one read in the child's customizer; a lift read outside any correlation keeps `MQ1310`. A nested child's lift read after a treated node of the child's query is still `MQ1711`; a treated node read in the correlation is `MQ4016` before the parent's statement, with the provider's renderer and with one admitting every site (R-FCH-25, D-138, D-287, D-288). Run `CorrelatedChildRefusalTest.ac_fch_56_*`. |
| AC-FCH-57 | A correlated child loads in two-root rounds: the parent's raw key selected last; the child's filters (or what its customizer left), then the correlation, then the key match, ANDed once; a self-correlation on two aliases; every lifted join `LEFT` with its `ON` and the parent query's join filter, so a parent with no associated row keeps its children by `isNull`; a correlation through a child collection in a semi-join. The correlation's binds count in the one-key check (`MQ1307` before any statement) and split the rounds. Children are kept per parent, in the child order, on each parent a child matches; `maxPerParent` caps a round at `keys × n + 1` rows with a to-many order's repeats counted before dedupe (`MQ2603`), `unbounded()` reads every row; `MQ2601` for a to-one child with two rows, `MQ2604` for a key read back equal to none requested. With `correlatedChildRounds` off, each parent loads through a correlated sub-select with its own key bind and gives the same rows. On every Tier 1 vendor a page and a list give the children an independent SQL join finds, in rounds or one key a round, switch on or off (R-FCH-25, R-FCH-11, D-286). Run `CorrelatedChildStatementTest.ac_fch_57_*` and `CorrelatedChildExecutionTest.ac_fch_57_*`. |

**AC-FCH-58.** Project two levels of children, preserving filters, order and bounds while changing columns.
Check value bounds, selection order, added and omitted loads, joins, enrichers and unchanged inputs (R-FCH-26).
Check recursive capped projection over each bound and unchanged inputs (R-FCH-28, `FetchPlanTest.ac_fch_58_*`).
Check `MQ1716` at the root and under a child, equality, smaller caps and an unbounded application child.
Run `FetchPlanTest.ac_fch_58_*`.

**AC-FCH-59.** `firstPerParent` keeps the first `n` distinct children per parent in the child order, replaces and is
replaced by `maxPerParent`/`unbounded`, `MQ2001` below 1. R-FCH-27 closes ties by the whole child key and respects
null precedence. Parents with fewer than `n` children keep them all, including an empty list. A repeated pair in a
many-to-many bag or two paths through two collections to the same child take only one rank.
Run `FetchPlanTest.ac_fch_59_*` and `FirstPerParentLoadTest`.

**AC-FCH-60.** The keyed and `through` rounds match the ranked SQL per vendor, including the filtered body and
the collection round's `DISTINCT`. A capped load also runs inside an element plan. Each round returns at most
`keys × n` rows, charges the fixed binds and both key matches, and fails with `MQ1307` before the parent statement
when one key cannot fit. Reaching the round limit or exceeding the per-parent count raises `MQ2603` naming the cap.
Three equal rounds at the bind limit rebind the keys in both the ranked body and the outer query.
The correlated two-root round and the one-parent reference match the ranked SQL per vendor, including the lifted
correlation in both copies. Both close ties by the child key and keep short and empty lists. A key-grouped round
matches the ranked SQL per vendor and applies the group's filter in both copies. Check `assumeInRange` through
an association and the `groupWhen` catch-all at the bind limit. The three-round rebind check covers both the
two-root round and the catch-all. The one-key check charges both copies of the correlation or group filter.
For one key, ordering by a one-bind `coalesce` with the Hibernate renderer costs six binds in total, eight
when it emulates null precedence (explicit or configured). The portable `CASE` fixture uses twelve. A padded
three-value filter costs twelve in the ordinary fixture and sixteen in the checked join fixture. Each fits
its JDBC placeholder count and fails one below with `MQ1307`.

Run `FirstPerParentStatementTest`, `FirstPerParentBindTest`, `FirstPerParentLoadTest.ac_fch_60_*`,
`KeyJoinExecutionTest.ac_fch_60_*`, `ElementChildTest.ac_fch_60_*`, `CorrelatedChildStatementTest.ac_fch_60_*`
and `ChildStatementPortabilityTest.ac_ins_17_capped_*`.

**AC-FCH-61.** Each refusal in R-FCH-27 raises `MQ1715`, a missing provider renderer raises `MQ4014` and a
profile without windows raises `MQ4015`, all before the parent statement even on an empty page.
Check `MQ1715` for a correlated child with a to-many order term, an optional result, a string parent key or a
treated node in the correlation, and for a key-grouped child reading through a collection outside the match.
Check that an extra root added by a child customizer raises `MQ1715` on a keyed child and on a correlated child
with `correlatedChildRounds` on and off. Check the renderer requirement on direct, nested and key-grouped loads.
Correlated rounds reject decimal and floating-point parent keys before SQL. A source renderer without a
padding bound fails even for an unfiltered child. The dry run also reports the decimal and missing-bound cases.

Run `FetchPlanTest.ac_fch_61_*`, `CorrelatedChildStatementTest.ac_fch_61_*`, `FirstPerParentLoadTest.ac_fch_61_*`,
`FirstPerParentKeyTest`, `FirstPerParentRefusalTest.ac_fch_61_*` and `ChildStatementPortabilityTest.ac_ins_17_capped_*`.

**AC-FCH-62.** Compare capped loads with one ranked statement per parent in rows, child order, membership
and failures. Check a keyed load against a source with `ROW_NUMBER` partitioned by parent and filtered by rank.
Cover ties, null precedence, short and empty lists, repeated pairs, multiple collections, correlation, key groups
and their fallback, a filter-only join, a customizer predicate, composite keys, grandchildren, repeated rounds,
offset and keyset pages, primary-key-first, export and `byKeys`. Compare `MQ2201` for a null child key.
Detect each planted fault independently.
Omit the child key on ties, drop the parent partition, take one extra rank, use `ROW_NUMBER` on a repeated
pair or reuse the first round's keys in the CTE.
Run `FirstPerParentDifferentialTest`.

**AC-FCH-02.** Generated and hand-written keyed and `through` children fail before child mapping and
deduplication on a duplicate checked key (D-358).
A grouped child fails even when `HAVING` eliminates the group (R-SRC-27).
Run `KeyJoinExecutionTest.ac_fch_02_*`, `ac_src_73_grouped_child_checks_an_erased_group` and
`GeneratedChildEntityJoinTest.ac_proc_73_*`.

**AC-FCH-03.** A grouped child whose key check cannot render is refused with `MQ4014` or `MQ4015` before the
parent statement, including when the renderer refuses its collection-valued key parameter. `PortabilityCheck`
reports the refusal (R-SRC-27). Run `KeyJoinExecutionTest.ac_fch_03_*`.
