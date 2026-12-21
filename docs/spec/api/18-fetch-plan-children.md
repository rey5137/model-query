# 18 — Fetch Plan Children

**Covers:** child models loaded by a fetch plan: `@Child` and `ChildField`, to-one and to-many children, `through`
children, value and map children, key groups on a child, correlated children and ranked (`firstPerParent`) children.
**Read when:** declaring or loading a `@Child`, or changing how the processor checks it or the executor loads it.
**Owns:** the child rules of `R-FCH-*` (R-FCH-03..06, R-FCH-14, R-FCH-18..21, R-FCH-25), moved here from `api/15` §2
with their ids unchanged. The plan itself, joins, enrichers and every `AC-FCH-*` stay in `api/15`.

---

## 1. Children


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

