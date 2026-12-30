# 11 — Query Definition

**Covers:** the `ModelQuery` builder, primary keys, `afterMap`, `QueryCustomizer`, and the `ModelQueryExecutor`
signatures a query is handed to.
**Read when:** adding a builder method, changing what a query carries, or deciding where something belongs that the
`Filters` DSL cannot express.
**Owns:** `R-QRY-*`, `AC-QRY-*`. Execution behaviour is `engine/20..21`; filters are `api/12`.

---

## 1. The builder

```java
ModelQuery<OrderEntity, Long, OrderView> q = ModelQuery.builder(QOrderView.ROOT, QOrderView.MAPPER)
        .primaryKey(PrimaryKey.of(QOrderView.ID))     // composite: PrimaryKey.composite(A, B)
        .select(QOrderView.DEFAULT)
        .where(f -> f.eq(QOrderView.STATUS, status))
        .groupBy(...)                                 // optional; api/13
        .having(h -> ...)                             // optional, aggregates only; api/13
        .orderBy(QOrderView.CREATED_AT.desc())
        .keyset()                                     // optional: allow keyset paging
        .primaryKeyFirst(PrimaryKeyFirst.whenOffsetAbove(10_000))   // optional: two-step deep paging
        .afterMap((model, row) -> ...)                // optional: derived fields
        .customize(QueryCustomizer)                   // escape hatch: raw CriteriaBuilder access
        .build();
```

**R-QRY-01** `build()` returns an immutable `ModelQuery` (INV-9). A builder holds no per-query state; nothing is
resolved against a `CriteriaBuilder` until the query is executed.

**R-QRY-02** `ModelQuery.builder(root, mapper)` is the only required input besides `select`. Everything else is
optional, and every optional part has a defined behaviour when absent, listed in §5. `build()` without `select`, or a
fetch plan that carries one (`api/15` R-FCH-02), throws `MQ1202`.

The `@EngineFacing` `ModelQuery.mapper()` accessor returns this definition's immutable `RowMapper<M>`.
The select audit uses its nest host to resolve generated Q metadata, including bound models; it is not
application API (D-229, D-234).
The `@EngineFacing` `ModelQuery.returningRow(Function)` and `mapReturning(Row)` map a returning write's row to its
model and let the select audit read that row as a `Row` (R-INS-18, D-234); they are not application API.

## 2. Primary keys

**R-QRY-03** `primaryKey(...)` is required for `keyset()`, `primaryKeyFirst(...)`, offset `export`, `byKeys(q, keys)`
(`MQ2203` otherwise, `engine/20` R-EXE-13) and `@Join` presence
(`processor/31`). It is optional for `list`, `page` and `count`, and optional for every grouped query
(`api/13` R-AGG-07). `keyset()` without a primary key is a build-time error, `MQ1201`. A keyset page
(`engine/21` R-PAG-16) also needs `keyset()`: `page(query, KeysetSpec)` on a query without it throws `MQ2207` before
any query runs, while `keyset()` puts `export` into keyset mode as well (`engine/21` R-PAG-14). `one(q, key)` needs
a primary key, and `first(q)` needs one or an `orderBy`, a grouped query's key being its group keys and an
aggregate-only query needing neither; without, each throws `MQ2203` before any statement (`engine/20` R-EXE-12).

**R-QRY-04** The primary-key columns are added to the selection automatically whenever they are needed. A caller never
has to put them in a `SelectSet` to make paging work. `MODEL` and `MODEL_BY_KEYS` therefore select the key of every
ungrouped query that defines one, and every ordering and group key, whether or not the `SelectSet` names them (D-29). On an ungrouped query they also select
the presence key of each `presentBy` join a selected column is read through, and of every such join above it
(`api/10` R-COL-15, D-38).

**R-QRY-12** A primary-key column cannot have an array type (`byte[]`, for one). An array equals only itself, so the
key read from one row never equals the same key read from another: export's page-boundary dedupe and primary-key-first
paging, which place rows by key, would drop every row without a word. `build()` with such a key column throws
`MQ1206` naming the column.

**R-QRY-13** `keyset()` refuses a `Float` or `Double` keyset column: an order column, or a primary-key column appended
as the tie-breaker (`engine/21` R-PAG-04). A cursor on a binary floating-point value need not compare equal to the
stored one once bound (MySQL binds a `Float` as a decimal literal): a value stored above its decimal form makes the
next page repeat its tie group, and one stored below it makes the next page skip the rest of the group without a word.
`build()` throws `MQ1207` naming the column. Order by an exact type such as `BigDecimal`, or export by offset.

**R-QRY-16** *(D-115)* `keyset()` refuses an expression order key. Its cursor, fingerprint and bind budget are defined
over attribute values (`engine/21` R-PAG-17, R-PAG-19, D-82). `build()` throws `MQ1208` naming it, and an `orderedBy`
copy rethrows it as `MQ2301`'s cause. Offset paging, export and `primaryKeyFirst` accept it (`engine/21` R-PAG-25).

**R-QRY-17** *(D-127)* `RowLock` is part of the query definition: a strength (`exclusive` or `shared`) and a wait policy
(`WAIT`, `NO_WAIT`, `SKIP_LOCKED`; the no-argument factories wait), read by `strength()` and `waitPolicy()` (not
`wait()`, which `Object` declares). `RowLock.exclusive(Wait)` and `shared(Wait)` refuse a `null` wait.
`Builder#lock(RowLock)` stores it, `ModelQuery#lock()` returns it as an `Optional`, and `ModelQuery#withLock(RowLock)`
returns a locking copy as `orderedBy` does (R-QRY-14): it refuses `null`, returns `this` for an equal lock, and keeps
the fetch plan (R-FCH-13). `ModelQuery` stays identity-equal. A lock on a grouped query has no row to lock: `build()`
throws `MQ1209` naming the model, and `withLock` throws it too. Every copy, including `withFetch` and `orderedBy`, keeps
the lock. Applying the lock is `engine/20` R-EXE-14 and `vendor/40` R-VND-15. A to-one read by its id (`api/10`
R-COL-29, D-136) reads through a `LEFT` join, so a locked query selecting, filtering or ordering by it has a join and is
`MQ2211` (R-EXE-14); a join-free read is not in 1.0 (D-221).

**R-QRY-18** *(D-310..312)* The three `@Incubating` overloads on a model's `@Selected SelectSet<M>` read a
part through its own accessor at most once. A null field or accessor throws `IllegalArgumentException`.

- `<V> V orEmpty(ChildProperty<M> child, Supplier<V> accessor)` reads only when `loaded(child)` returns true.
  It propagates `MQ1703` and the unknown-marks `IllegalStateException` (R-COL-22). Otherwise it returns the
  mapper's empty value (R-GEN-26). The accessor determines the unchecked return type. In `afterMap` and
  finishers the mark precedes filling the child (R-FCH-08).
- `<N> Optional<N> orEmpty(JoinField<M, N> join, Supplier<Optional<N>> accessor)` reads only when the set
  contains every column of `join.table().presenceKey()` re-rooted under that table for `join.model()`.
  Otherwise it returns `Optional.empty()`. A missing key throws `IllegalArgumentException` naming the join.
- `<V> Optional<V> orEmpty(SelectField<M, V> column, Supplier<V> accessor)` returns
  `Optional.ofNullable(accessor.get())` when `contains(column)`, otherwise `Optional.empty()`. Use `contains`
  to distinguish a selected `NULL` from an unselected column.

## 3. `afterMap` and derived fields

**R-QRY-05** `afterMap(BiConsumer<M, Row>)` runs once per row, after the `RowMapper`, and may read any selected column
from the `Row`. It is the documented home for a field computed from other mapped values — an order status, a
percentage, a label. Records use `finisher(UnaryOperator<M>)` instead, since their components are final.
A model that must tell an unselected column from a selected `NULL` one declares a `@Selected SelectSet<M>` field the
mapper fills (D-120, `processor/30` R-PROC-25); `afterMap` and a `finisher` see it already filled, and a record's
`finisher` passes it along (`processor/31` R-GEN-31).

**R-QRY-06** `afterMap` must not query, mutate shared state or throw for ordinary data. It runs inside the export loop,
so work proportional to anything but the single row belongs in the caller's `pageTransformer` (`engine/21`).

## 4. `QueryCustomizer` — the escape hatch

```java
public interface QueryCustomizer {
    void customize(QuerySpec spec, JoinContext joins, CriteriaQuery<?> query, CriteriaBuilder cb, Phase phase);
}

public enum Phase { MODEL, PRIMARY_KEY, MODEL_BY_KEYS }
```

**R-QRY-07** `QueryCustomizer` replaces subclassing hooks. It can add predicates, joins and selections for each phase
the engine runs (P-6). It cannot change the ordering or the grouping (R-QRY-11).

**R-QRY-08** A selection added by a customizer has no `SelectField` key, so it cannot be read back through `Row`. A
value that must reach the model goes through a `ColumnField`, an `ExpressionField` (`api/10` R-COL-17) or an
`AggregateField`. `Agg.of` remains for aggregate expressions `Agg` over an `ExpressionField` cannot express, such as a
ratio of two aggregates. A value derived in Java belongs in `afterMap` (R-QRY-05). A customizer-added selection still
cannot be read through `Row` (D-115 reverses D-27). The Javadoc says so explicitly, because this is the trap the escape
hatch sets.

**R-QRY-09** The three phases must stay consistent: a predicate that narrows `MODEL` but not `PRIMARY_KEY` makes
primary-key-first paging return rows the caller filtered out. Every phase has the same joins, predicate, grouping and
ordering (D-26), except that each phase applies R-SRC-24 to its own entity-join reads (D-437). The key step still
resolves the model selection for its joins even though it selects only keys. AC-QRY-09 includes a nullable join
made only by the selection and checks that every phase returns the same keys in the same order.
A customizer that adds a predicate or an
INNER join in only some phases logs a warning naming the phases, once per definition, when it is first executed
(D-21): the queries one builder builds through `bind` alone are one definition (`api/10` R-COL-40, D-201), and each
`keyGroups(...)` call, a builder change as any other but `bind`, makes another, even with the same `KeyGroups`
instance (`engine/20` R-EXE-18). On a query with
`primaryKeyFirst(...)` the mismatch skips rows, so it throws `MQ2206` instead (`engine/21` R-PAG-15).

**R-QRY-11** A customizer never changes the ordering or the grouping. Paging and export order, dedupe and read cursors
by the definition's `orderBy` and `groupBy` (`engine/21` R-PAG-01, R-PAG-04, R-PAG-11), so a group-by the customizer
adds makes grouped export drop rows, and an order it changes makes keyset and offset pages skip rows. Every statement
the engine builds, in every phase and for grouped queries too, compares the `ORDER BY` and `GROUP BY` lists
(`CriteriaQuery.getOrderList()`, `getGroupList()`) before and after the customizer runs, and throws `MQ1205` naming the
model and the phase when either differs (D-33). The engine's own tie-breakers are appended after the customizer, so
they do not count. On a locked query the guard also compares `distinct` and the `HAVING` restriction (`isDistinct()`,
`getGroupRestriction()`): a customizer that turns on `distinct` or adds a `having` makes a statement that is no longer
the row-locking read the lock is applied to, so it throws `MQ1205` too (R-QRY-17, D-127). An unlocked query is not
compared on either. On a recursive or tree source, replacing the selection must retain every source check
column by alias; a missing check throws `MQ1205` before any statement runs (D-147).

## 5. Defaults when a part is absent

| Absent | Behaviour |
|---|---|
| `orderBy` | Unordered for `list` and `count`. Offset paging and export append the primary key (or the group keys) to get a stable order (`engine/21` R-PAG-01). |
| `primaryKey` | Allowed except where R-QRY-03 requires one. |
| `groupBy` | The query is not grouped; selecting an `AggregateField` makes it a single-group query (`api/13` R-AGG-07). |
| `keyset()` | Paging and export use offset mode; `page(query, KeysetSpec)` throws `MQ2207` (`engine/21` R-PAG-16). |
| `primaryKeyFirst` | Never used, whatever the offset. |
| `afterMap` | The `RowMapper`'s result is returned as is. |
| `where` | No predicate. `count` then counts the whole table. |

**R-QRY-14** `ModelQuery.orderedBy(SortSpec)` returns a copy of the definition ordered by the spec's keys, each a
property name, a direction and a `NullPrecedence`; an empty spec returns the definition unchanged. A property names
one of the query's selected columns, expressions or aggregates, never an attribute the query doesn't select: first by
the column's property path, the model field names from the root model (`customer.name` for field `name` of the nested
model under the `@Join` field `customer`), then by its attribute path from the root; an aggregate matches by its
`named` property first, then by its name (D-121), an expression by its `named` property. A bare
attribute name never matches a joined column. A to-one column below an entity join (`api/17` R-SRC-23) matches by its
model field name, as a root's does, unless the joined root has a property (`named`, D-213): then its columns' property
paths and attribute paths both start with that property (`purchaser.name`), so a bare name never matches them and
the join name never appears. A column without a property (hand-written, not given one with
`named(String)`) matches by attribute path only (D-55). Matching is exact and case-sensitive, and every tier is
tried: a property matching no column, or different columns on one tier or on different tiers, throws `MQ2301` naming it
and every candidate with the tier it matched (INV-5); one column matched on two tiers is not ambiguous. The engine
still appends the primary key or the group keys (`engine/21` R-PAG-01), so an ungrouped definition without a primary
key, which has no tie-breaker, refuses a non-empty spec with `MQ2301`. The copy passes the same checks as `build()`;
a failure there (`MQ1207`) is rethrown as `MQ2301` with it as the cause, because the sort comes from the request
(D-58). This is how a sort chosen per request reaches a `static final` definition (INV-9, D-52).

**R-QRY-15** `ExportOptions` carries an optional page size: `ExportOptions.defaults()` leaves it to
`ModelQueryConfig.exportPageSize()` (default 1000), `ExportOptions.of(int)` sets it. `stream` always uses
`ModelQueryConfig.streamFetchSize()` (default 500). Either config value below 1 is `MQ4003` (D-53).

## 6. Executor surface

```java
public interface ModelQueryExecutor<E> {
    <M> List<M> list(ModelQuery<E, ?, M> q, Limit limit);
    <M> Slice<M> page(ModelQuery<E, ?, M> q, PageSpec page, CountMode mode);        // COUNT, NO_COUNT, ONLY_COUNT
    <M> KeysetSlice<M> page(ModelQuery<E, ?, M> q, KeysetSpec keyset);              // keyset page, @Incubating
    long count(ModelQuery<E, ?, ?> q);
    <M, R> R stream(ModelQuery<E, ?, M> q, Limit limit, Function<Stream<M>, R> body);
    <M, S> long export(ModelQuery<E, ?, M> q, ExportOptions options,
                       Function<List<M>, List<S>> pageTransformer, Consumer<S> sink);
    <M> Optional<M> one(ModelQuery<E, ?, M> q);                                     // @Incubating, MQ2003
    <M> Optional<M> first(ModelQuery<E, ?, M> q);                                   // @Incubating, orderBy then key
    <K, M> Optional<M> one(ModelQuery<E, K, M> q, K key);                           // @Incubating, filter AND key
}
```

**R-QRY-10** `ModelQueryExecutor.create(EntityManager, Class<E>, ModelQueryConfig)`, both in `com.rey.modelquery.jpa`,
is enough to use the library without Spring (INV-8). The executor resolves the factory's `VendorProfile` once and passes
its facts to every build as `RenderOptions` (D-34). Semantics of each method are `engine/20`. The bulk `update` and
`delete` methods are `api/14` §8 (`Future`, M6). A query that carries a `FetchPlan` (`api/15`) loads its children, join
plans and enrichers on `list`, `page`, `export`, `one`, `first` and `byKeys`, and `stream` refuses it (`api/15` R-FCH-09).

## 7. Acceptance criteria

| ID | Criterion |
|---|---|
| AC-QRY-01 | A built `ModelQuery` exposes no mutator; two queries built from one builder instance are independent (R-QRY-01). |
| AC-QRY-02 | `keyset()` without `primaryKey` throws `MQ1201` naming the model (R-QRY-03). |
| AC-QRY-03 | A `SelectSet` omitting the primary key still pages and exports correctly (R-QRY-04). |
| AC-QRY-04 | `afterMap` runs exactly once per row, sees every selected column, and its effect survives `export` (R-QRY-05). |
| AC-QRY-05 | A customizer-added selection is not readable through `Row`; the Javadoc example uses `afterMap` instead (R-QRY-08). |
| AC-QRY-06 | A customizer adding a predicate only in `Phase.MODEL` logs a warning naming the phase (R-QRY-09). |
| AC-QRY-07 | Every row of §5 is covered by a test that omits exactly that part (R-QRY-02). |
| AC-QRY-08 | `builder` on a join throws `MQ1203`; `whenOffsetAbove` with a negative offset throws `MQ1204`; the `PRIMARY_KEY` phase of a query without a primary key throws `MQ2203` (R-QRY-02, R-QRY-03). |
| AC-QRY-09 | Phases agree on predicates, order, keys and all joins except D-437 omissions (R-QRY-09, D-26). |
| AC-QRY-10 | A customizer that adds a `GROUP BY` or changes the `ORDER BY` throws `MQ1205` naming the model and the phase, on a grouped query and on one without a primary key too; replacing a recursive/tree source selection and dropping any check column also throws `MQ1205` before any statement runs (R-QRY-11, D-147). |
| AC-QRY-11 | `build()` with a primary-key column of array type throws `MQ1206` naming the column (R-QRY-12). |
| AC-QRY-12 | `build()` of a `keyset()` query ordered by a `Float` or `Double` column, or keyed by one, throws `MQ1207` naming the column; the same query without `keyset()` builds (R-QRY-13). |
| AC-QRY-13 | `orderedBy` sorts by a selected column's property path, by its attribute path and by an aggregate's name, including a renamed nested field and two `@Join`s on one attribute; a bare name of a joined column, an unknown or an ambiguous property, a property naming different columns on two tiers, a sort on an ungrouped query without a primary key, and a sorted copy `build()` refuses (as the cause) throw `MQ2301` (R-QRY-14). |
| AC-QRY-14 | `ExportOptions.defaults()` exports with the config's page size, and `stream` uses the config's fetch size (R-QRY-15). |
| AC-QRY-15 | `build()` of a `keyset()` query ordered by an expression throws `MQ1208` naming it, and the same query without `keyset()` builds. `orderedBy` naming an expression's property sorts by it, and on a `keyset()` query throws `MQ2301` caused by `MQ1208` (R-QRY-16, R-QRY-14). |
| AC-QRY-16 | `RowLock`'s factories produce equal locks for equal strength and wait, and `RowLock.exclusive(null)` throws; `Builder#lock` shows in `lock()`; `withLock` refuses `null`, returns `this` for an equal lock, keeps the fetch plan, and every copy keeps the lock; `MQ1209` for a lock on a grouped query at `build()` and in `withLock`; `MQ1205` for a customizer's `distinct` or `having` on a locked query, and no error for the same customizer on an unlocked one (R-QRY-17, R-QRY-11). |
| AC-QRY-17 | Per child kind (keyed list and to-one, correlated, value list and set, map): loaded returns the accessor's value, even when empty; not loaded returns the mapper's empty value without calling the accessor; `MQ1703` and the unmarked-row `IllegalStateException` as `loaded` |
| AC-QRY-18 | A `LEFT` `@Join`: selected and matched returns the nested model, selected and missed returns empty, not selected (a column set without the join) returns empty without calling the accessor; also for a downcast join, a joined root `within` the field, and a grouped model; a `JoinField` without a presence key throws |
| AC-QRY-19 | A column: selected returns its value, selected `NULL` and unselected return empty; the accessor runs only when selected |
