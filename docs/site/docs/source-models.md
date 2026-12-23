# Source models

!!! warning "Incubating"
    Source models, and every type on this page — `@SourceModel`, `SourceQuery`, `@Window`, `@Depth`,
    `@Discriminator`, `SourceRenderer` and the generated `source()`, `query(source)`, `Rows` and `WindowField`
    members — are new in 0.10.0 and annotated `@Incubating`, as the rest of the API in 0.x is
    (see [API stability](stability.md)). They are complete
    and tested, but their API may still change in a minor release.

A **source model** is a query you name once and read directly or through another model. The library renders it as a
common table expression (CTE) and reads the CTE's columns by field name, so the same query can be an outer model's
rows, a window over them or one branch of a set operation. This is how CTEs, window functions, set operations and
recursion become reachable through a model instead of hand-written SQL:

```java
@SourceModel(root = OrderEntity.class)                     // the entity the source reads
public record OrderSource(@PrimaryKey Long id, String status, BigDecimal total) {}

@QueryModel(root = OrderSource.class)                      // the root is the source, not an entity
public record OrderFeed(@PrimaryKey Long id, String status, BigDecimal total) {}
```

`OrderSource` is an ordinary model otherwise: `@Column`, a to-one `@Join`, `@Computed`, `@Aggregate`, `@GroupBy` and
`@FilterColumn` work as they do on a `@QueryModel`, and the processor validates the source against its entity with the
same checks and codes. The source's `@PrimaryKey` is either the root entity's id, or the full `@GroupBy` set of a
grouped source; anything else is `MQ3031`, because a source's key has to identify one row (see
[Non-unique sources](#non-unique-sources)).

The generated `QOrderSource.source()` builds the source body: `where` and `having`, no `select` (a source always
carries every field of its model), and `build()` giving an immutable `SourceQuery<OrderSource>`. Its
[`query(source)` factory](#reading-a-source) reads the completed source:

```java
public static SourceQuery.Builder<OrderEntity, OrderSource, OrderSource> source() {
    return SourceQuery.builder(OrderSource.class, ROOT, ALL, KEY);
}

public static ModelQuery.Builder<OrderSource, Long, OrderFeed> query(SourceQuery<OrderSource> source) {
    return ModelQuery.builder(ROOT, MAPPER, source).primaryKey(KEY);
}
```

The outer model's `query(SourceQuery<...>)` takes the source, so an outer query without one does not compile. An outer
column is read from the CTE by field name and keeps the source column's type and converter; `@Column(converter = ...)`
on an outer column, a `@FilterColumn` and a `@Join` are refused (`MQ3014`, `MQ3011`, `MQ3035`), as is a `@Child` whose
child model is rooted at a source (`MQ3039`).

Because a source is a CTE, it is one statement: it is read through the executor created for the source model. A Spring
Data repository runs queries rooted at its own entity and a source-rooted query's root is the source model, which is no
entity, so reach the executor from Spring for these queries (`ModelQueryExecutor.create(em, OrderSource.class,
config)`), as the Spring tabs below do.

## Plain and grouped sources

<!-- from SourceQueryExecutionTest#ac_src_01_a_plain_source_reads_the_rows_its_hand_written_sql_reads -->

```java
var feed = QOrderFeed.query(QOrderSource.source().build()).select(QOrderFeed.ALL)
        .orderBy(QOrderFeed.ID.asc()).build();
```

=== "Plain JPA"

    ```java
    List<OrderFeed> rows = executor.list(feed, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    ModelQueryExecutor<OrderSource> sources = ModelQueryExecutor.create(em, OrderSource.class, config);
    List<OrderFeed> rows = sources.list(feed, Limit.unlimited());
    ```

A grouped source follows [`@GroupBy` and `@Aggregate`](grouped-queries.md) as a grouped `@QueryModel` does; `where`
filters the rows the group is computed over and `having` the groups. An ungrouped outer model over a grouped source is
how you page groups by keyset.

<!-- from SourceQueryExecutionTest#ac_src_02_a_grouped_source_builds_the_cte_its_hand_written_sql_builds -->

```java
@SourceModel(root = OrderItemEntity.class)
public record QuantitySource(
        @PrimaryKey @GroupBy Integer quantity,
        @Aggregate(fn = AggregateFunction.COUNT) Long lineCount,
        @Aggregate(fn = AggregateFunction.SUM, attribute = "unitPrice") BigDecimal revenue) {}

SourceQuery<QuantitySource> source = QQuantitySource.source()
        .where(f -> f.gte(QQuantitySource.QUANTITY, 5))
        .having(h -> h.gt(QQuantitySource.LINE_COUNT, 100L))
        .build();
var feed = QQuantityFeed.query(source).select(QQuantityFeed.ALL).orderBy(QQuantityFeed.QUANTITY.asc())
        .build();
```

=== "Plain JPA"

    ```java
    List<QuantityFeed> rows = executor.list(feed, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    ModelQueryExecutor<QuantitySource> sources = ModelQueryExecutor.create(em, QuantitySource.class, config);
    List<QuantityFeed> rows = sources.list(feed, Limit.unlimited());
    ```

A CTE's column names are owned by the engine (an `mq_` prefix on the field's name), so a field named like a vendor's
reserved word (`rank`, `year`, `key`) is safe.

A keyset walk over a source registers the CTE again on every page, so each page reads the whole CTE body:

<!-- from SourceQueryExecutionTest#ac_src_03_a_keyset_export_over_a_grouped_source_visits_every_group_exactly_once -->

```java
var feed = QQuantityFeed.query(QQuantitySource.source().build()).select(QQuantityFeed.ALL)
        .orderBy(QQuantityFeed.QUANTITY.asc()).keyset().build();
```

=== "Plain JPA"

    ```java
    long rows = executor.export(feed, ExportOptions.of(4), page -> page, exported::add);
    ```

=== "Spring repository"

    ```java
    ModelQueryExecutor<QuantitySource> sources = ModelQueryExecutor.create(em, QuantitySource.class, config);
    long rows = sources.export(feed, ExportOptions.of(4), page -> page, exported::add);
    ```

A source over a polymorphic entity root can also declare treated columns and `@Subtype` fields in its body; see
[Inheritance roots](inheritance-roots.md#union-of-subtype-models-through-a-source-shape).

## Window fields

`@Window` puts a window function in the source's CTE, so an outer model reads its value as a plain column. The field's
type is the function's result type (`Long` for `ROW_NUMBER`, `RANK`, `DENSE_RANK` and `COUNT`, the argument's type
for `LAG`, `LEAD`, `FIRST_VALUE`, `LAST_VALUE`, `MIN` and `MAX`, and `@Aggregate`'s rule for `SUM` and `AVG`).
A mismatch is `MQ3032`, at compile time and when a hand-written `WindowField.of(...)` is constructed. There an argument
with a converter may be declared as its model type or its attribute's.

<!-- from WindowFieldExecutionTest#ac_src_05_every_window_function_reads_the_values_its_hand_written_sql_reads -->

```java
@SourceModel(root = OrderEntity.class)
public record WindowSource(
        @PrimaryKey Long id,
        String status,
        @Window(function = WindowFunction.ROW_NUMBER, partitionBy = "status", orderBy = "placedAt") Long rowIndex,
        @Window(function = WindowFunction.RANK, partitionBy = "status", orderBy = "placedAt") Long ranking,
        @Window(function = WindowFunction.LAG, argument = "total", partitionBy = "status",
                orderBy = "placedAt") BigDecimal previousTotal,
        @Window(function = WindowFunction.SUM, argument = "total", partitionBy = "status", orderBy = "placedAt",
                frame = WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW) BigDecimal runningTotal) {}

@QueryModel(root = WindowSource.class)
public record WindowFeed(
        @PrimaryKey Long id, String status, Long rowIndex, Long ranking, BigDecimal previousTotal,
        BigDecimal runningTotal) {}

var feed = QWindowFeed.query(QWindowSource.source().build()).select(QWindowFeed.ALL)
        .orderBy(QWindowFeed.ID.asc()).build();
```

=== "Plain JPA"

    ```java
    List<WindowFeed> rows = executor.list(feed, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    ModelQueryExecutor<WindowSource> sources = ModelQueryExecutor.create(em, WindowSource.class, config);
    List<WindowFeed> rows = sources.list(feed, Limit.unlimited());
    ```

### Buckets, relative ranks and positions

These incubating functions all require `orderBy`. The first three take no `argument` or frame.

- `NTILE` divides each partition into roughly equal groups. With `buckets = 4`, the first group gets
  `1L`, the second gets `2L`, and so on. The result is a `Long`.
- `PERCENT_RANK` returns the rank minus one divided by the partition size minus one, or zero for a single row.
  `CUME_DIST` returns the fraction of rows up to and including the current row's peers. Both return `Double`.
- `NTH_VALUE` reads `argument` at a one-based position in an explicit `ROWS` frame. With `nth = 2` and a frame
  from the partition start through the current row, the first row gets null and subsequent rows get the
  second row's value. The result has the argument's type.

### Offsets and fallbacks

`LAG` looks back and `LEAD` looks ahead by `offset` rows (default 1). Both require `argument` and `orderBy`.
If the target row falls outside the partition, the result is null unless you supply one of these fallbacks.
A null in an existing row stays null.

- `fallback = "total"` reads the **current row's** total. Choose a non-window term of the argument's type
  with matching enum and temporal mappings.
- `fallbackValue = "0"` supplies a literal for an `Integer` or `Long` argument, for example. Use `"true"` or
  `"false"` for `Boolean`. The array accepts at most one string. `{}` omits the fallback and `{""}` supplies
  an empty `String`. Strings pass through unchanged. Integer types (including `Byte`, `Short` and `BigInteger`)
  accept decimal digits with an optional minus sign in range. `Float`, `Double` and `BigDecimal` also accept a
  fractional part. Exponents and non-finite values are invalid. Enum and temporal mappings cannot take literals.

Use positive integers for `buckets`, `nth` and `offset`. Supply each only on its own function, even when
writing a default explicitly. On a `WindowField`, use `withBuckets(4)`, `withNth(2)` or `withOffset(2)`.
For a `Long` argument, `withFallback(0L)` supplies a typed literal. The `SelectField` overload accepts only a
`ColumnField` or an `AggregateField` with a matching type and compatible mapping.

With either fallback, a converter on the argument or fallback is invalid, even if both use the same converter.
Visible conversions fail at compile time (`MQ3032`) or when calling `withFallback` (`IllegalArgumentException`).
A converter known only to the provider fails at rendering (`MQ1508`).

### Ties and frames

For `ROW_NUMBER`, `NTILE`, `LAG`, `LEAD`, `FIRST_VALUE`, `LAST_VALUE`, `NTH_VALUE` and aggregates under `ROWS`,
the engine appends missing source key columns in ascending order, so tied rows keep their positions on every run.
Over a source whose key does not identify a row, such as a `UNION ALL` without a discriminator, that settles nothing,
and these functions are `MQ1901` when the query or source is built. Give the branches a `@Discriminator`, walk with
`tree(...)`, or group the source first. See [Non-unique sources](#non-unique-sources).

`RANK`, `DENSE_RANK`, `PERCENT_RANK`, `CUME_DIST` and other aggregates keep the written order so peers stay together.

`FIRST_VALUE`, `LAST_VALUE` and `NTH_VALUE` require a `ROWS` frame. Only aggregates accept `RANGE`.
Ranking functions, `NTILE`, `PERCENT_RANK`, `CUME_DIST`, `LAG` and `LEAD` take no frame. A missing required frame
or a misplaced frame is `MQ3032`. In a grouped source each term, including a fallback field, names a `@GroupBy`
key or an `@Aggregate` field.

## Set operations

A set operation combines branches of one **shape**. A branch is a source model that names the shared shape with
`@SourceModel(shape = ...)` and maps the shape's fields onto its own root: same names, in the same order, with the same
Java type, converter and [stored form](filters.md#columns-stored-alike), or `MQ3034`. The shape is not itself a branch.

<!-- from
SetOperationExecutionTest#ac_src_07_a_union_renders_the_distinct_sql_and_removes_the_rows_both_branches_yield -->

```java
@SourceModel(root = OrderEntity.class)
public record DispatchFeed(
        @Discriminator("live") @PrimaryKey String branch,
        @PrimaryKey Long id,
        @Column(attribute = "status") String label) {}

@SourceModel(root = NullableSortEntity.class, shape = DispatchFeed.class)
public record ShelvedDispatchFeed(
        @Discriminator("shelved") @PrimaryKey String branch,
        @PrimaryKey Long id,
        @Column(attribute = "sortText") String label) {}
```

The outer model keeps both key components when it projects the combined rows.

```java
@QueryModel(root = DispatchFeed.class)
public record DispatchRow(@PrimaryKey String branch, @PrimaryKey Long id, String label) {}
```

### Export a discriminated feed

The key is the pair of branch and id. Order 7 and shelved row 7 can both appear, even on opposite sides of a
page boundary. Use both columns in the keyset order. Here `exported` collects the rows for inspection (AC-SRC-08).

=== "Plain JPA"

    ```java
    SourceQuery<DispatchFeed> live = QDispatchFeed.source().build();
    SourceQuery<DispatchFeed> shelved = QShelvedDispatchFeed.source().build();
    var feed = QDispatchRow.query(live.union(shelved)).select(QDispatchRow.ALL)
            .orderBy(QDispatchRow.BRANCH.asc(), QDispatchRow.ID.asc()).keyset().build();
    List<DispatchRow> exported = new ArrayList<>();
    long count = executor.export(feed, ExportOptions.of(500), page -> page, exported::add);
    ```

=== "Spring repository"

    ```java
    var executor = ModelQueryExecutor.create(em, DispatchFeed.class, config);
    SourceQuery<DispatchFeed> live = QDispatchFeed.source().build();
    SourceQuery<DispatchFeed> shelved = QShelvedDispatchFeed.source().build();
    var feed = QDispatchRow.query(live.union(shelved)).select(QDispatchRow.ALL)
            .orderBy(QDispatchRow.BRANCH.asc(), QDispatchRow.ID.asc()).keyset().build();
    List<DispatchRow> exported = new ArrayList<>();
    long count = executor.export(feed, ExportOptions.of(500), page -> page, exported::add);
    ```

### Which results have unique keys?

Model Query checks each node of a nested expression separately (R-SRC-05, R-SRC-06). A proven unique key
allows keyset paging, export, `byKeys`, `one(q, key)`, child fetch plans and joining the result with `joinSource`.
A non-unique result refuses those operations. See [Non-unique sources](#non-unique-sources) for the diagnostics.

| Operator | Branches | Result |
|---|---|---|
| `union`, `unionAll` | Both unique with disjoint discriminator values in the key | Unique |
| `union` | Both unique, one ungrouped, window-free model and the same discriminator if present | Unique |
| `union`, `unionAll` | Other accepted combinations | Non-unique |
| `intersect` | At least one unique side | Unique |
| `intersect` | Neither side unique | Non-unique |
| `except` | Unique left side | Unique |
| `except` | Non-unique left side | Non-unique |

SQL `UNION` removes duplicate **whole rows**. Two rows with id 7 and different labels survive, so deduplication
alone cannot prove a unique application key. Reusing a discriminator value across a union raises `MQ1904` at
construction, except for a distinct `union` of one ungrouped, window-free branch model with the same
discriminator value.

The discriminator is a constant of its branch, not an attribute of the entity. Filter it in the query over the source.
A branch whose own `where`, `having` or window reads it is `MQ1904`. To filter the entity's own attribute of that name,
declare a `@FilterColumn` for it. A `@Window` term of an ungrouped branch already names the entity's attribute.

The select list is not checked. An aggregate or an expression over the discriminator, such as `Agg.max(KIND)` or
`Expr.concat(KIND, NAME)`, reads the entity's attribute of that name instead of the constant, or fails when there is
none. An expression over a `@Depth` field does the same. Build such a value in the query over the source.

### Keys of hand-built sources

The processor checks a generated source's key. A source built with `SourceQuery.builder(...)` is checked when it is
built or combined:

- A grouped source's key is every group key and nothing else, in any order (`MQ1904`).
- An ungrouped source over another source keeps the inner key's fields, in order (`MQ1904`).
- Both sides of a set operation have the same key fields, in order (`MQ1904`).
- A field of an ungrouped source can't cross a to-many join (`MQ1906`, before any statement), because the row would
  repeat once per joined line. Group the source, or read the lines in the outer query.

The key of an ungrouped source over an **entity** is not checked: use the entity's id or a column that is unique in the
rows the source reads. With any other key, joining the source repeats rows, and keyset pages and exports can skip or
repeat them.

### Combine filters on one model

Build each branch from the same plain model. A paid order in the first ten ids has identical projected values in
both branches, so their `union` can page by id. Their `intersect` keeps that overlap. Their `except` keeps paid
orders outside the first ten ids. Both operators compare every column, including NULLs (AC-SRC-07).

=== "Plain JPA"

    ```java
    var paid = QOrderSource.source().where(f -> f.eq(QOrderSource.STATUS, "PAID")).build();
    var early = QOrderSource.source().where(f -> f.lte(QOrderSource.ID, 10L)).build();
    var shared = paid.intersect(early);
    var remaining = paid.except(early);
    var nested = paid.except(early).union(shared);
    var query = QOrderFeed.query(paid.union(early)).select(QOrderFeed.ALL)
            .orderBy(QOrderFeed.ID.asc()).keyset().build();
    var page = executor.page(query, KeysetSpec.first(50));
    ```

=== "Spring repository"

    ```java
    var executor = ModelQueryExecutor.create(em, OrderSource.class, config);
    var paid = QOrderSource.source().where(f -> f.eq(QOrderSource.STATUS, "PAID")).build();
    var early = QOrderSource.source().where(f -> f.lte(QOrderSource.ID, 10L)).build();
    var shared = paid.intersect(early);
    var remaining = paid.except(early);
    var nested = paid.except(early).union(shared);
    var query = QOrderFeed.query(paid.union(early)).select(QOrderFeed.ALL)
            .orderBy(QOrderFeed.ID.asc()).keyset().build();
    var page = executor.page(query, KeysetSpec.first(50));
    ```

Calls nest left to right. The nested example adds the shared orders back after subtraction. To subtract a union,
pass it as the argument, as in `a.except(b.union(c))`. Explicit grouping covers both cases without precedence rules.

### Limit each branch with a window

A branch has no local `ORDER BY` or `LIMIT`. Each page recomputes the source, so a cutoff through tied rows could
change membership between pages. Use the window model above to rank rows within each status, then filter the
rank in the outer query (R-SRC-04). The source key breaks ties in the window order.

=== "Plain JPA"

    ```java
    var top = QWindowFeed.query(QWindowSource.source().build()).select(QWindowFeed.ALL)
            .where(f -> f.lte(QWindowFeed.ROW_INDEX, 5L)).orderBy(QWindowFeed.ID.asc()).build();
    var rows = executor.list(top, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    var executor = ModelQueryExecutor.create(em, WindowSource.class, config);
    var top = QWindowFeed.query(QWindowSource.source().build()).select(QWindowFeed.ALL)
            .where(f -> f.lte(QWindowFeed.ROW_INDEX, 5L)).orderBy(QWindowFeed.ID.asc()).build();
    var rows = executor.list(top, Limit.unlimited());
    ```

### Provider limits

MySQL requires **8.0.31** for `INTERSECT` and `EXCEPT`. A profile refusing either operation raises `MQ4015`
before SQL. If a treated branch needs a hidden root id, adding it would change whole-row comparisons.
Hibernate refuses that combination with `MQ4016` before SQL when any node uses `union`, `intersect` or `except`.
A pure `unionAll` does no such comparison. A branch that selects its root id, or that only reads another source with a
treated body, needs no hidden id.

A union can also combine models rooted at different subtypes of a polymorphic entity hierarchy into a single shape;
see [Inheritance roots](inheritance-roots.md#union-of-subtype-models-through-a-source-shape).

### Non-unique sources

A source is **non-unique** when its key does not identify a row: a `unionAll` of one model with itself, an `except`
whose left branch is non-unique, a `union` of branches that are not disjoint by key, or a plain `recursive(...)` source.
On a query over one, every feature that identifies a row by its key is refused before any statement:

| Feature | Refused at | Code |
|---|---|---|
| `keyset()`, `primaryKeyFirst(...)` | the outer `build()` | `MQ1901` |
| `export`, `byKeys`, `one(q, key)`, a fetch plan with a child, join plan or enricher | the executor call | `MQ2212` |
| A window that [breaks ties by the key](#ties-and-frames), such as `ROW_NUMBER` or `LAG` | `build()` of the query or source over it | `MQ1901` |
| [`Agg.firstBy`](grouped-queries.md#first-value-in-a-group) | `build()` of the query or source over it | `MQ1412` |

The last two could pick a different row on each run. A window over the groups of a grouped source is fine, because
each group is one row, and so are `RANK`, `DENSE_RANK`, `PERCENT_RANK` and `CUME_DIST`.

`list`, `count`, `first`, `stream` and offset `page` work. On a non-unique source the key cannot break ties, so offset
paging appends every selected outer column, ascending, as tie-breakers after the definition's `orderBy` and the key: two
rows equal in every column cannot be told apart, but no row is visibly lost. `first` uses the same order, so it returns
the first page's first row. A selected column that cannot be ordered (a LOB, a JSON type) is `MQ2212` in both.

## Recursive sources

A source model is **recursive** when it declares a `@Depth` field: its rows are the nodes of a tree or a graph, the CTE
assigns each row its level, and `source()` requires the step that walks it.

<!-- from RecursiveSourceExecutionTest#ac_src_12_a_tree_read_by_a_recursive_source_returns_every_node_at_its_level -->

```java
@SourceModel(root = FolderNodeEntity.class)
public record FolderNode(@PrimaryKey Long id, Long parentId, String name, @Depth Integer level) {}

SourceQuery<FolderNode> tree = QFolderNode.source().where(f -> f.eq(QFolderNode.ID, root))
        .recursive(step -> step.childKey(QFolderNode.PARENT_ID).parentKey(QFolderNode.ID), maxDepth).build();
var rows = QFolderRow.query(tree).select(QFolderRow.ALL).orderBy(QFolderRow.ID.asc()).build();
```

=== "Plain JPA"

    ```java
    List<FolderRow> nodes = executor.list(rows, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    ModelQueryExecutor<FolderNode> folders = ModelQueryExecutor.create(em, FolderNode.class, config);
    List<FolderRow> nodes = folders.list(rows, Limit.unlimited());
    ```

The rows `where` keeps are level 0 and each step adds one, so `maxDepth = 20` returns levels 0 to 20. `recursive(step,
maxDepth)` names the two columns a row is a child of another by, both of the source's root entity, so a swapped pair
reads wrong at the call site rather than at run time. A recursive model must call `recursive(...)` or `tree(...)`
before `build()`:
without it the source would quietly return the seed rows alone, which is `MQ1902`, as is a `maxDepth` below 1 or above
`Integer.MAX_VALUE - 2`. The walk joins each level to the one before by those two columns, so they must be [stored
alike](filters.md#columns-stored-alike), or the step is `MQ1902` too. The level is not an attribute of the entity, so
filter it in the query over the source; the source's own `where` on it is `MQ1902`.

A recursive source takes no `@Window`, `@Aggregate` or `@GroupBy` — every database forbids all three in the recursive
term — and exactly one `@Depth`, an `Integer` (`MQ3037`).

The CTE steps to level `maxDepth + 1`, and the cycle clause marks the row that closes a cycle; the outer query filters
both out. The statement reads the smallest key past `maxDepth` and the smallest marked key from its own first row and
refuses the whole result: a row too deep is `MQ2701` and a cycle is `MQ2702`, each naming the model and the first
offending key. Nothing is refused on an empty result, which carries no row to read.

### Trees

Use `tree(...)` when the walk should reach each node once. It takes the same step and depth limit as
`recursive(...)`, and checks that no node key repeats across the whole walk in each statement (R-SRC-13..15).

<!-- from RecursiveSourceExecutionTest#ac_src_17_every_key_identified_read_visits_each_tree_node_once -->

```java
var source = QFolderNode.source().where(f -> f.in(QFolderNode.ID, List.of(1L)))
        .tree(step -> step.childKey(QFolderNode.PARENT_ID).parentKey(QFolderNode.ID), 3).build();
var keyset = QFolderRow.query(source).select(QFolderRow.ALL).orderBy(QFolderRow.ID.asc()).keyset().build();
```

The checked source is unique, so keyset and primary-key-first paging, `byKeys`, `one(q, key)`, both export modes and
fetch plans work over it. Offset `page` adds only the key as a tie-breaker to the definition's order. A plain
`recursive(...)` source keeps its `MQ1901` and `MQ2212` refusals and its every-column offset tie-breakers.

<!-- from RecursiveSourceExecutionTest#ac_src_17_every_key_identified_read_visits_each_tree_node_once -->

=== "Plain JPA"

    ```java
    List<FolderRow> exported = new ArrayList<>();
    executor.export(keyset, ExportOptions.of(2), page -> page, exported::add);
    ```

=== "Spring repository"

    ```java
    ModelQueryExecutor<FolderNode> folders = ModelQueryExecutor.create(em, FolderNode.class, config);
    List<FolderRow> exported = new ArrayList<>();
    folders.export(keyset, ExportOptions.of(2), page -> page, exported::add);
    ```

Overlapping seeds (a node and one of its descendants) or a link-table diamond can reach a node twice. That is
[`MQ2703`](diagnostics.md), naming the model and the first column of the smallest duplicated key: narrow the seeds,
or use `recursive(...)` if repeated paths are intended. The engine checks depth (`MQ2701`), then cycles (`MQ2702`),
then duplicates, before delivering a row. An outer filter cannot hide duplicates when the statement returns a row;
an empty result carries no check value. Each statement checks the whole walk again, with no state carried between
pages or export chunks.

## Sources over sources

A `@SourceModel` can read another source model's completed rows and add windows, aggregates, groups, computed
fields or filter columns. For example, the TCK's `RankedOrderSource` ranks the `OrderSource` rows within each status:

```java
@SourceModel(root = OrderSource.class)
@FilterColumn(name = "ORDER_TOTAL", path = "total")
public record RankedOrderSource(
        @PrimaryKey Long id,
        String status,
        BigDecimal total,
        @Window(function = WindowFunction.ROW_NUMBER, partitionBy = "status", orderBy = "total desc") Long rank) {}
```

The generated `@Incubating` factory is `source(SourceQuery<X> inner)` instead of `source()`. Pass the completed
inner definition, then filter the rows the next level will rank. This is the shape used by
`ChainedSourceExecutionTest#ac_src_26_a_source_over_a_plain_source_executes_and_matches_hand_written_sql`:

```java
SourceQuery<OrderSource> inner = QOrderSource.source()
        .where(f -> f.in(QOrderSource.STATUS, List.of("PAID", "SHIPPED")))
        .build();
SourceQuery<RankedOrderSource> ranked = QRankedOrderSource.source(inner)
        .where(f -> f.gte(QRankedOrderSource.ORDER_TOTAL, new BigDecimal("50.00")))
        .build();
var query = QRankedOrderFeed.query(ranked).select(QRankedOrderFeed.ALL)
        .where(f -> f.lte(QRankedOrderFeed.RANK, 3L))
        .orderBy(QRankedOrderFeed.STATUS.asc(), QRankedOrderFeed.RANK.asc()).build();
```

=== "Plain JPA"

    ```java
    List<RankedOrderFeed> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    ModelQueryExecutor<RankedOrderSource> executor =
            ModelQueryExecutor.create(em, RankedOrderSource.class, config);
    List<RankedOrderFeed> rows = executor.list(query, Limit.unlimited());
    ```

A root may be a plain or grouped source, a set-operation **shape**, a recursive walk or a checked tree. Root at the
shape to read a branch's rows; a branch model itself cannot be the root (`MQ3041`). A source over a source cannot
itself be recursive, a branch or a shape (`MQ3041`). Fields name single columns of the inner model; association
joins remain unavailable (`MQ3035`). A missing or wrong inner definition is `MQ1907` at the builder/build boundary,
including misuse through raw types or casts. The generated factory requires the inner argument at compile time.
A correlated expression in a source's fields is `MQ1908` when the source definition is built; select it in the
[outer query](subqueries-expressions.md#correlated-columns) instead.

An ungrouped level keeps exactly the inner source's key fields, in order, and inherits its uniqueness. A grouped
level uses the full non-null group key and establishes uniqueness even over a non-unique inner source. Over a plain
recursive walk, aggregates count paths; use a checked `tree(...)` source to count nodes instead.

Each level becomes an engine-named CTE in the same statement, from the innermost source out. Chains have no fixed
depth limit, and each content, count, key-phase or export-page statement rebuilds its own chain. If an inner source
is recursive, the next level applies its depth/cycle walk filter **before** computing windows and aggregates.
Depth, cycle and duplicate-key checks still read the inner walk from the top statement. As with a single source,
a row-returning statement that produces no rows carries no check value, including when an intermediate HAVING
removes every group; an ungrouped count still returns a check row.

Key predicates also stay in the top statement: `byKeys`, the keyset cursor, `primaryKeyFirst`'s second step and
`one(query, key)` filter the finished result. They do not narrow a CTE before its ranks or aggregates are computed,
so a rank always counts the full source defined by its own filters.

## Joining a source

A query rooted at an entity can join a unique source on the source's full key, which reads the source's completed
rows (a group's total, a rank, a first value) as columns of the outer row. This is the report shape: one row per day,
with the day's sales alongside. `@JoinSource` joins it, and `@SourceColumn` reads one of its fields. This is adapted
from `JoinSourceModelTest` and `SourceJoinExecutionTest`:

```java
@SourceModel(root = SaleEntity.class)
public record DaySales(
        @PrimaryKey @GroupBy LocalDate businessDate,
        @Aggregate(fn = AggregateFunction.SUM, attribute = "cashTotal") BigDecimal cash) {}

@QueryModel(root = DayEntity.class)
@JoinSource(name = "sales", source = DaySales.class,
        on = @JoinSource.On(column = "businessDate", key = "businessDate"))
public record UnreconciledDay(
        @PrimaryKey Long id, LocalDate businessDate, BigDecimal countedCash,
        @SourceColumn(join = "sales", field = "cash") BigDecimal salesCash) {}
```

The generated `QUnreconciledDay.query(...)` takes one `SourceQuery` for each join, in declaration order, so the
caller supplies the completed source definition (with its own `where`) and the compiler checks that none is missing.
The joined column is an ordinary column of the model: select it, filter it, order by it or page by it.

```java
SourceQuery<DaySales> sales = QDaySales.source().build();
var query = QUnreconciledDay.query(sales)
        .select(QUnreconciledDay.ALL)
        .where(f -> f.distinctFromColumn(QUnreconciledDay.COUNTED_CASH, QUnreconciledDay.SALES_CASH))
        .orderBy(QUnreconciledDay.BUSINESS_DATE.asc()).build();
```

=== "Plain JPA"

    ```java
    List<UnreconciledDay> days = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<UnreconciledDay> rows = days.findAll(query, Limit.unlimited());
    ```

A hand-written query does the same with `SourceJoin.of(name, Source.class, kind, List.of(SourceJoin.on(outer, key)))`,
`ModelQuery.Builder#joinSource(join, sourceQuery)` and `ColumnField.over(Model.class, join.root(), SOURCE_FIELD)`. Two
joins of one source model (a high band and a low band, say) stay apart by name.

- **`LEFT` or `INNER`.** The default, `JoinKind.LEFT`, keeps an outer row the source has no row for and reads its
  joined columns as `NULL`, so a joined field is a boxed type. `JoinKind.INNER` drops that outer row.
- **The full key, once.** `on` must pair every key field of the source exactly once, so the join adds at most one row
  per outer row and the outer key, cursors, counts and export pages keep their guarantees. A missing, extra or
  repeated pair is [`MQ3044`](diagnostics.md) at compile time for `@JoinSource` and [`MQ1910`](diagnostics.md) when a
  hand-written query is built. A hand-written `on(...)` pair is also `MQ1910` when the source key field has a
  converter or the two attribute types differ (`Long` against `Integer`; `int` against `Integer` is fine), since the join
  compares database values. For the same reason the two columns must be
  [stored alike](filters.md#columns-stored-alike): a `STRING` enum against an `ORDINAL` one, or two different `@Convert`
  classes, is `MQ1910` too, and `MQ3044` when the processor reads it from `@JoinSource`.
- **What `on` reads.** An outer column reads the root, a to-one path from it, or a column-anchored entity join the query
  binds ([below](#joining-an-entity)) and its to-one paths; every statement creates such a source after the entity
  joins, whatever the binding order. A column of another joined source or of a source-anchored entity join, an entity
  join the query does not bind, and an `INNER` source on a `LEFT` entity join are `MQ1910` when the query is built. So
  is a column read through a `treat`, which is `NULL` on other subtypes: pair an untreated column, or root the query at
  the subtype. An `INNER` source whose outer column reads through a `joinFilter(...)` join is
  [`MQ1912`](diagnostics.md) before any statement; declare it `LEFT`.
- **The source must be unique.** `SourceQuery#unique()` decides: a plain or grouped source, a `tree(...)` source, an
  ungrouped source over a tree and a grouped source over any walk qualify. A set operation, a plain `recursive(...)`
  source and an ungrouped source over one do not, because a node reached by two paths would repeat its outer row. They
  are `MQ1910` when the query is built, and the message names `tree(...)` when the source recurses. The generated
  `query(...)` takes the caller's `SourceQuery`, so this check is at build time, never in the processor.
- **One walk per statement.** A statement reads one walk's checks, so joined chains that walk more than once are
  `MQ1910`. A `LEFT` join to a walk keeps an outer row whose node is past the depth limit, marked or never reached,
  with `NULL` columns; an outer row is checked whether or not the walk reached it. A grouped entity query that joins
  a walk counts its groups client-side through the same check site.
- **Subtype columns in the source.** A source whose body reads a subtype's column can be joined under the rules of
  [Inheritance roots](inheritance-roots.md#refusals-and-statement-preflight): grouping by such a column or aggregating
  it is `MQ4016` before any statement.
- **The join is in every statement.** Content, count, both primary-key-first steps, every export page, every `byKeys`
  chunk and the fetch plan's parent reads carry the CTE and the join, even a `LEFT` join no filter reads.
  Each statement binds the source's parameters once.
- **No locks, no writes.** `withLock(...)` on a query that joins a source is `MQ1903`, as for any source. A
  returning write (`persist(persist, returning)` and the other returning forms) over a query that joins one is
  `MQ1809`. `ModelUpdate`, `ModelDelete`, `InsertColumns` and `ModelInsert.select` take no source, and
  `generateInserts` and `generateChanges` leave a `@SourceColumn` field out. A `@Child` whose child model joins a
  source is `MQ3039`, since a fetch plan has no `SourceQuery` to pass it; a parent that joins one carries it on its
  parent reads.
- **Same vendor needs as a source root.** A joined source needs `CTE`, which `OTHER` lacks (`MQ4015`), and a provider
  whose `SourceRenderer` has the `join` hook (`MQ4014`). `model-query-hibernate` has it on both lines.

### Joining an entity

An entity join reads one row of an entity per outer row, the join a read-only association would express. Its outer
side is either a joined source (RFC 0021) or columns of the root and its to-one paths (RFC 0022 Part B). The
incubating `@JoinEntity` declares either kind; `@Column(entityJoin = ...)` and `@FilterColumn(entityJoin = ...)` read
its entity rather than the root.

**Off a joined source.** A joined source can supply the full id of an entity that the outer model also needs to read.
This generated form is adapted from `JoinEntityModelTest` and `GeneratedEntityJoinExecutionTest`:

```java
@SourceModel(root = OrderEntity.class)
public record EntityJoinKeys(
        @PrimaryKey Long id, @Column(attribute = "customer") Long customerId) {}

@QueryModel(root = OrderEntity.class)
@JoinSource(name = "keys", source = EntityJoinKeys.class,
        on = @JoinSource.On(column = "id", key = "id"))
@JoinEntity(name = "manager", entity = CustomerEntity.class, source = "keys",
        on = @JoinEntity.On(field = "id"))
@JoinEntity(name = "customer", entity = CustomerEntity.class, source = "keys",
        on = @JoinEntity.On(field = "customerId"))
@JoinEntity(name = "copy", entity = OrderEntity.class, source = "keys",
        on = @JoinEntity.On(field = "id"))
@FilterColumn(name = "MANAGER_VIP", entityJoin = "manager", path = "vip")
@FilterColumn(name = "CUSTOMER_VIP", entityJoin = "customer", path = "vip")
public record EntityJoinDetail(
        @PrimaryKey Long id,
        @Column(entityJoin = "manager", attribute = "name") String managerName,
        @Column(entityJoin = "customer", attribute = "name") String customerName,
        @Column(entityJoin = "copy", attribute = "customer.name") String viaOrder) {}
```

The generated factory still takes one completed `SourceQuery` per source join; it registers the entity joins itself.
This read is adapted from `GeneratedEntityJoinExecutionTest`:

```java
var keys = QEntityJoinKeys.source()
        .where(f -> f.gte(QEntityJoinKeys.ID, 990L).lte(QEntityJoinKeys.ID, 1020L)).build();
var query = QEntityJoinDetail.query(keys).select(QEntityJoinDetail.ALL)
        .where(f -> f.gte(QEntityJoinDetail.ID, 990L).lte(QEntityJoinDetail.ID, 1030L))
        .orderBy(QEntityJoinDetail.ID.asc()).build();
```

=== "Plain JPA"

    ```java
    List<EntityJoinDetail> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<EntityJoinDetail> rows = orders.findAll(query, Limit.unlimited());
    ```

The hand-written form uses an immutable `EntityJoin` and `ModelQuery.Builder#joinEntity`. With `SOURCE`, `KEYS`,
`S_ID` and `ID` defined as in `EntityJoinExecutionTest`, this excerpt joins a customer by the source's id:

```java
ColumnField<Detail, Keys, Long> anchor = ColumnField.over(Detail.class, SOURCE.root(), S_ID);
EntityJoin<Detail, CustomerEntity> manager = EntityJoin.of("manager", CustomerEntity.class,
        JoinKind.LEFT, List.of(EntityJoin.on(anchor, "id")));
var name = ColumnField.of(Detail.class, manager.root(), "name", String.class).named("manager");
var query = ModelQuery.builder(ORDERS,
        row -> new Detail(row.get(ID), row.get(name), null, null))
        .joinSource(SOURCE, KEYS).joinEntity(manager)
        .select(SelectSet.of(ID, name)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc()).build();
```

=== "Plain JPA"

    ```java
    List<Detail> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<Detail> rows = orders.findAll(query, Limit.unlimited());
    ```

**Off the root's columns.** With `source = ""` (the default), each `@JoinEntity.On` names a model column or a
`@FilterColumn` over the root or a to-one path from it. The join needs no joined source, and the generated
`query(...)` adds no source parameter. This model is adapted from `GeneratedEntityJoinExecutionTest`:

```java
@QueryModel(root = OrderEntity.class)
@JoinEntity(name = "manager", entity = CustomerEntity.class, type = JoinKind.LEFT,
        on = @JoinEntity.On(column = "id"),
        when = @JoinEntity.When(column = "STATUS", value = "PAID"))
@JoinEntity(name = "copy", entity = OrderEntity.class, type = JoinKind.INNER,
        on = @JoinEntity.On(column = "id"))
@FilterColumn(name = "STATUS", path = "status")
public record ColumnEntityJoinDetail(
        @PrimaryKey Long id,
        @Column(entityJoin = "manager", attribute = "name") String managerName,
        @Column(entityJoin = "copy", attribute = "customer.name") String viaOrder) {}
```

```java
var query = QColumnEntityJoinDetail.query().select(QColumnEntityJoinDetail.ALL)
        .where(f -> f.gte(QColumnEntityJoinDetail.ID, 990L).lte(QColumnEntityJoinDetail.ID, 1030L))
        .orderBy(QColumnEntityJoinDetail.ID.asc()).build();
```

=== "Plain JPA"

    ```java
    List<ColumnEntityJoinDetail> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<ColumnEntityJoinDetail> rows = orders.findAll(query, Limit.unlimited());
    ```

The hand-written form uses the same `EntityJoin` and `joinEntity` with a column anchor. With `ORDERS`, `ID` and
`STATUS` defined as in `ColumnEntityJoinExecutionTest`, this excerpt joins a customer on the root's id and adds the
static term:

```java
record Row(Long id, String manager, String referred, String referrer) {}

var manager = EntityJoin.of("manager", CustomerEntity.class, JoinKind.LEFT,
        List.of(EntityJoin.on(ID, "id"))).when(STATUS, "PAID");
var name = ColumnField.of(Row.class, manager.root(), "name", String.class).named("manager");
var query = ModelQuery.builder(ORDERS, row -> new Row(row.get(ID), row.get(name), null, null))
        .joinEntity(manager).select(SelectSet.of(ID, name)).primaryKey(PrimaryKey.of(ID))
        .where(f -> f.gte(ID, 990L).lte(ID, 1030L)).orderBy(ID.asc()).build();
```

=== "Plain JPA"

    ```java
    List<Row> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<Row> rows = orders.findAll(query, Limit.unlimited());
    ```

- **LEFT by default.** `@JoinEntity.type` defaults to `JoinKind.LEFT`; the hand-written forms above supply it
  explicitly. An unmatched source, anchor or entity leaves the outer row with null joined values. `JoinKind.INNER`
  drops either kind of unmatched row, including one whose column anchor is NULL because its own LEFT to-one path was
  unmatched. Separate names joining the same entity remain independent.
- **One anchor kind per join.** Each `@JoinEntity.On` names a `field` of the joined source named by
  `@JoinEntity#source`, or a `column` over the root or a to-one path from it when `source = ""`. All pairs use the same
  anchor kind. For id joins, `id` defaults to the sole basic id. Composite ids need explicit pairs for every attribute,
  including flattened embedded paths such as `id = "key.part"`. Hand-written `EntityJoin.on(anchor, "id")` names
  the id explicitly. Use `attribute` to [join on a unique non-id key](#joining-on-a-unique-non-id-key).
  Converted anchors, partial or extra ids, association ids and differing boxed types are refused, and so is an anchor
  not [stored alike](filters.md#columns-stored-alike) with the attribute it equals. `int` and `Integer` agree. Names
  must be unique across source and entity joins.
- **What an anchor may read.** A column anchor is the root or a to-one path from it (`customer.legacyRepCode`), or an
  earlier entity join (see the chains below), not a joined source (use `field`), a to-many or treated path, an
  expression, a correlated column, or a to-one read by its id (anchor on the foreign key's basic column). Pairs over
  two anchor kinds, a converted anchor, one not stored alike, a refused chain and a query rooted at a source are
  [`MQ1911`](diagnostics.md) at build; the id rules and a to-many path are `MQ1911` at first resolution, before any
  statement. A generated declaration is [`MQ3046`](diagnostics.md) instead.
- **Chains.** A column-anchored join may read the columns of an entity join created before it, or a to-one path below
  that join: the joins render in creation order, so each `ON` reads only tables joined before it. Generated joins are
  created in declaration order, hand-written ones in `joinEntity` registration order. This model, adapted from
  `GeneratedEntityJoinExecutionTest`, reads an order's referrer, the order whose id is the referrer's, and that
  order's own referrer and customer:

    ```java
    @QueryModel(root = OrderEntity.class)
    @JoinEntity(name = "referred", entity = CustomerEntity.class, on = @JoinEntity.On(column = "referrerId"))
    @JoinEntity(name = "twin", entity = OrderEntity.class, on = @JoinEntity.On(column = "referredId"))
    @JoinEntity(name = "twinReferred", entity = CustomerEntity.class,
            on = @JoinEntity.On(column = "twinReferrerId"))
    @JoinEntity(name = "twinCustomer", entity = CustomerEntity.class,
            on = @JoinEntity.On(column = "TWIN_CUSTOMER_ID"))
    @FilterColumn(name = "TWIN_CUSTOMER_ID", path = "customer.id", entityJoin = "twin")
    public record ChainedEntityJoinDetail(
            @PrimaryKey Long id,
            Long referrerId,
            @Column(entityJoin = "referred", attribute = "id") Long referredId,
            @Column(entityJoin = "referred", attribute = "name") String referredName,
            @Column(entityJoin = "twin", attribute = "referrerId") Long twinReferrerId,
            @Column(entityJoin = "twinReferred", attribute = "name") String twinReferredName,
            @Column(entityJoin = "twinCustomer", attribute = "name") String twinCustomerName) {}
    ```

    A join read before it is created, a join reading itself, an `INNER` join reading a `LEFT` one (it would drop
    every row the `LEFT` join misses; make it `LEFT`, or the first `INNER`) and a join reading a source-anchored entity
    join are refused, `MQ1911` at build and `MQ3046` from the processor. A source-anchored join's `when` reads the
    root only. A `joinFilter` on the first join renders in its `ON`, and the joins after it miss where it blanks their
    anchor.
- **The static `when` term.** `@JoinEntity.When(column, value)` and `EntityJoin#when(column, value)` AND one constant
  equality into the join's one `ON`, for a polymorphic reference whose ids collide across tables. The column follows
  the anchor rule, and the value must have the column's boxed type and be bindable (a `java.time` value binds; an
  enum, `Date`, `Calendar`, `Optional`, collection, array or entity value does not, and a `null` value is refused
  too). It is a definition constant, so the shared `EntityJoin` or `@JoinEntity` retains the value, as INV-9 allows;
  each statement binds it as a parameter, so the SQL text holds no literal. A second `when` is `MQ3046` from the
  processor or `MQ1911` when a hand-written join is built.
- **Basic columns and to-one paths.** Joined columns can follow to-one paths, as `customer.name` does above, with
  their declared join kind (`@FilterColumn#joinType` applies to the associations on the path; the entity join's own kind is `@JoinEntity#type`). A to-one column below an entity join resolves by its model field name (`viaOrder` here).
  To-many paths, a joined-column `@PrimaryKey`, `@JoinEntity` on `@SourceModel`, and `treat` combined
  with `entityJoin` are refused. Keyed, `through` and correlated children may declare entity joins directly or in
  a nested `@Join` model at any depth. A source root or source join on a child still fails with `MQ3039`.
  A nested `@Join` model's own joins are
  registered under the `@Join` prefix ([nested models with their own joins](models.md#nested-models-with-their-own-joins)),
  also under a `@Join(entityJoin)` naming a column-anchored join; one naming a source-anchored join is `MQ3044`.
  Generated declarations fail with [`MQ3046`](diagnostics.md); invalid hand-written
  definitions fail with [`MQ1911`](diagnostics.md), at build or first resolution before SQL; an entity class the render
  options' metamodel rejects as unmapped is `MQ1911` too (without a metamodel, the provider decides). A column over an entity join the query does not bind is `MQ1003`.
  A cursor over an entity-join column carries the join in its identity path, so it cannot collide with a root attribute.
- **Root-anchored in every statement.** The engine creates each entity join immediately after the joined sources and
  their entity joins, attached to the statement's root. This includes unused joins, content and count, both
  primary-key-first steps, keyset pages, `byKeys`, both `one` calls, export pages, streams, fetch-parent reads and
  through-child loads. An INNER entity join therefore drops outer rows from content and count alike; an INNER one
  whose anchor or `when` column reads through a `joinFilter` join is `MQ1912`, so declare it `LEFT`. Grouped queries
  with column-anchored entity joins count their groups through the provider's copy, which keeps the join; one that
  joins a source still counts client-side. A count of a joined entity or a descendant follows R-AGG-19: an eligible
  INNER entity join counts `count(*)`, a LEFT one counts its first basic id attribute, so an unmatched or
  filter-blanked entity counts zero, including with composite ids. A filtered `COUNT` over no rows is 0 on both
  provider lines.
- **CTE support for source anchors.** A join anchored on a joined source needs vendor CTE support (`MQ4015` on
  `OTHER`). Column anchors can render on `OTHER`. A key join's statement check has its own support requirement.

Use a [join filter](models.md#join-filters) to blank a LEFT-joined entity's columns for one request while keeping
its outer row. A `where` on a blanked column can still filter that row out.

### Joining on a unique non-id key

A key join pairs anchor columns or joined-source fields with one unique non-id key of the target entity, such as an
order line's `skuCode` and a SKU's `code`. In a generated model, set `@JoinEntity.On(attribute = "code")` and leave
`id` empty. In a hand-written definition, `EntityJoin.onKey(anchor, "code")` returns a `KeyOn` pair for
`EntityJoin.ofKey(...)`. All pairs in a join must be key pairs or all must be id pairs.

Pair each distinct basic key attribute once, in any order. Basic paths through embeddables are allowed. Paths
through associations or rooted at the id are refused. Each anchor has no model converter and the same boxed type as
its target attribute, and the two are [stored alike](filters.md#columns-stored-alike): a target attribute with a
`@Convert` needs an anchor attribute with the same one. Equality uses the stored value. SQL equality leaves NULL
keys and anchors unmatched. A `LEFT` join keeps the outer row with null joined values, and an `INNER` join drops it.

`Uniqueness` describes the evidence for the key (R-SRC-26, R-VND-33):

- **`DECLARED`** is the annotation default. The provider's mapping is authoritative when it answers, including
  when it finds zero keys. The answer is read once per persistence factory and entity. Hibernate on 6.6 and 7.4
  can see basic natural ids and unique columns, constraints or indexes from annotations or XML, including columns
  named by the provider. When the provider cannot answer, reflection uses `@Column(unique = true)` or `@Table`
  unique constraints and indexes over explicitly named `@Column`s. It honours overrides and matches aliases on
  the same effective table. Quoted names match case-sensitively, and unquoted names match case-insensitively.
  Under `JOINED`, an ancestor's declaration covers the columns on its own table. A `SINGLE_TABLE` subclass's
  `@Table` supplies no evidence, and uniqueness on each table of a non-leaf `TABLE_PER_CLASS` hierarchy cannot
  prove a key across the hierarchy.
- **`ASSERTED`** lets you supply the pairs when the mapping cannot show the key, for example when a migration
  creates the unique index. The basic-attribute and anchor requirements still apply.

Generated joins retain the processor's evidence when the provider cannot answer, subject to the inheritance rules.
For a declared `CHECK` join, the pairs must cover exactly one discovered key. A provider answer without a complete
matching key raises `MQ1911` before SQL and reports both views when processor evidence exists. Hand-written
declared joins look up the key at first resolution. Inspection shows the uniqueness choice and the key's origin
when known.

**Cost.** With a catalog proof, `CHECK` costs the same as `TRUST` after the first probe because it renders the same
SQL. Without a proof, bounded flat statements without an inline total that use a row guard add one probe per
returned row. Counts, separate and inline totals, grouped reads, unbounded reads and export pages read the
filtered target keys once per checked join, even when the payload is empty. Their cost grows with the size of
the target table (RFC 0031, Part C).

#### Choose a validation mode

Every key join must explicitly set `keyValidation` to `KeyJoinValidation.CHECK` or `KeyJoinValidation.TRUST` in
`@JoinEntity` or supply the mode to `ofKey(...)`. There is no default. The annotation accepts exactly one mode for
a key join. An id join omits both `keyValidation` and `uniqueness`. Invalid annotation forms raise `MQ3046`, and
`ofKey(...)` raises `MQ1911` for missing validation.

**`CHECK`** validates declared and asserted keys (R-SRC-27). Without a catalog proof, the statement shape determines
the check:

- **Bounded flat reads without an inline total** carry a hidden correlated count per returned row and checked join.
  This covers bounded lists and streams, offset and keyset page content, `first`, both forms of `one`, `byKeys`, both
  primary-key-first page steps and plain and through fetch-plan child loads. The row step still gets a guard when
  the key step carries an inline total. The count uses the join's key equality, target-side `joinFilter` and `when`
  term. The executor reads it before mapping or deduplication, including on lookahead rows. A count above one raises
  `MQ2213` with the join, anchor values and model key if declared. The guard's binds, repeated filter binds and an
  allowance for provider IN-list padding count against the statement budget in offset page preflight and
  primary-key-first row-batch sizing. `MQ1307` refuses an over-limit statement before SQL. Hidden aliases account
  for customizer selections, and valid rows retain their `DISTINCT` semantics.
- **Counts, separate and inline totals, unbounded lists and streams, grouped reads and every export statement**
  carry one duplicate flag per checked join. Grouped reads include `Agg.*`, `firstBy` and grouped child loads. The
  check uses the target-side `joinFilter` and excludes keys with a NULL part. It compares the distinct and total
  key counts for a single column, or looks for a duplicate group for a composite key. It checks the whole filtered
  target, even if an anchor can never reach a duplicate or `when` disables every match. The flag travels in the
  same SQL as the payload. The check left-joins the payload with paging bounds inside it. A presence marker
  distinguishes an empty result, including a group removed by `HAVING`, from a row with all NULL selections.
  Hibernate uses a top-level CTE for a source-backed payload and preserves its generated CTE keys. Subtype
  restrictions still apply to the payload. The executor raises `MQ2213` with the join and key attributes before
  mapping, deduplication or delivery.

An unsupported provider rendering or payload shape raises `MQ4014`, and an unsupported vendor raises `MQ4015`.
Both are refused before SQL and reported by [PortabilityCheck](portability.md). Grouped child loads preflight before
the parent statement, and exports preflight their statement shapes before the first page.

PostgreSQL and MySQL can prove a key from an enforcing unique index or constraint on exactly the mapped columns
(R-VND-34). The provider must resolve ordinary columns of one physical table. Partial, expression and prefix
indexes do not qualify. PostgreSQL requires an immediately enforcing index with the default operator class and
the mapped column's collation for each key column. MySQL checks the permanent table's indexes. The first checked
read in a transaction probes on its connection under a savepoint after structural paging preflight. Positive and
negative results are cached per persistence factory, entity and set of key attributes. A failed probe rolls back
to the savepoint, logs once for the key and keeps validation. Reads outside a transaction keep the check and cache
nothing. A proved key skips both check forms.

For `CHECK`, the caller ensures these contracts:

- Each anchor and target column compare with the same type and collation, with no read transform. Uniqueness under
  the target's collation alone may pass the catalog and statement checks even when two keys compare equal in the
  join. A bounded guard uses the join's comparison and catches a duplicate it reaches.
- An unqualified mapping keeps resolving to the relation seen on first use. The proof uses that connection's
  PostgreSQL `search_path` or MySQL default schema and reuses the result on later connections. A qualified mapping
  resolves against its named schema.
- The relation keeps its enforcing index for the life of the persistence factory.

**`TRUST`** accepts either uniqueness value even when evidence is absent, records any evidence it finds, and
still requires valid pairs and anchors (R-SRC-28). It renders the same SQL shape as an id join with the paired
columns in the `ON`, omitting both the row guard and the statement check. A statement with both modes validates
only its `CHECK` joins. First resolution logs one `WARN` per join definition instance, even when shared across
factories, with the model, join and key attributes.
Duplicate target keys can duplicate or skip rows. Inspection records the mode and evidence separately, for example
`DECLARED, TRUST (unguarded)`.

To audit trusted joins, set `ModelQueryConfig#trustedKeyAudit(TrustedKeyAudit.FIRST_USE)` in plain JPA or
[`modelquery.entity-joins.trusted-key-audit=first-use` in the Spring starter](spring.md#properties). The default is
`NONE`. Before the first statement carrying a trusted join, after support preflight, the audit scans the entire
target, ignoring the join's filter, `when` and rows with NULL key parts. A clean result is kept per factory and
definition instance and holds for every filter value. If the target has a duplicate, a read with a `joinFilter` scans
again with its own filter, so a duplicate outside the filter does not fail it. The last 64 such results per definition
are kept. On a large target, index the key columns: the first scan reads all of them. A duplicate raises `MQ2213` with
the join, key attributes and duplicate tuple, including when a later read uses the cached result. Later writes can
invalidate a clean result, also for a filter first used after them. Each scan uses a separate entity manager and one
extra connection for its statement.
With resource-local transactions it sees committed data outside the caller's transaction. Under JTA it joins the
caller's global transaction and can see the caller's changes. The portability dry run skips audit SQL and leaves
the audit cache empty.

#### Generated and hand-written key joins

This generated declaration is adapted from `EntityKeyChecksTest` and `KeyDiscoveryExecutionTest`. In this example,
`OrderLine.skuCode` is the anchor and `Sku.code` is mapped with `@Column(unique = true)` on the entity.

```java
@QueryModel(root = OrderLine.class)
@FilterColumn(name = "skuCode", path = "skuCode")
@JoinEntity(name = "sku", entity = Sku.class,
        on = @JoinEntity.On(column = "skuCode", attribute = "code"),
        keyValidation = KeyJoinValidation.CHECK)
public record SkuLine(@PrimaryKey Long id, @Column(entityJoin = "sku", attribute = "name") String skuName) {}
```

This hand-written definition and read are adapted from `KeyJoinExecutionTest`:

```java
record SkuLine(Long id, String skuName) {}

var lines = TableField.root(OrderLine.class);
var id = ColumnField.of(SkuLine.class, lines, "id", Long.class);
var code = ColumnField.of(SkuLine.class, lines, "skuCode", String.class);
var sku = EntityJoin.ofKey("sku", Sku.class, JoinKind.LEFT, Uniqueness.DECLARED, KeyJoinValidation.CHECK,
        List.of(EntityJoin.onKey(code, "code")));
var name = ColumnField.of(SkuLine.class, sku.root(), "name", String.class);
var query = ModelQuery.builder(lines, row -> new SkuLine(row.get(id), row.get(name)))
        .joinEntity(sku).select(SelectSet.of(id, name)).primaryKey(PrimaryKey.of(id)).orderBy(id.asc()).build();
```

=== "Plain JPA"

    ```java
    var executor = ModelQueryExecutor.create(entityManager, OrderLine.class, ModelQueryConfig.defaults());
    List<SkuLine> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<SkuLine> rows = orderLines.findAll(query, Limit.unlimited());
    ```

#### When to use a mapped association

If your entity already maps a reusable to-one relationship with `@JoinColumn(referencedColumnName = "code")`, use
[`@Join` on the nested model](models.md#joins). It follows the mapped column for selection, filtering, sorting and
fetch plans (AC-COL-15, `NonKeyJoinTest`). Duplicate keys can repeat rows in a mapped association or a `TRUST` join.
Use a key entity join when the anchor comes from a joined source, the entity mapping cannot be changed, or the
relationship belongs only to the query. Choose `CHECK` to have the library detect duplicate target keys. A nested
model can use the named key join via `@Join(entityJoin = "sku")`.

### Nested models over entity joins

`@Join(entityJoin = "name")` projects an entity join into a nested `@QueryModel`:

```java
@QueryModel(root = CustomerEntity.class)
public record BuyerCustomerView(@PrimaryKey Long id, String name, String email) {}

@QueryModel(root = OrderEntity.class)
@JoinEntity(name = "buyer", entity = CustomerEntity.class, type = JoinKind.LEFT,
        on = @JoinEntity.On(column = "referrerId"))
public record OrderWithBuyer(
        @PrimaryKey Long id,
        Long referrerId,
        @Join(entityJoin = "buyer") Optional<BuyerCustomerView> buyer) {}
```

The named `@JoinEntity` must exist and its target entity must match the nested model's root. The join kind is
inherited from `@JoinEntity` (`type` cannot be explicitly written on `@Join`). If the entity join is `LEFT`, any
nested `@Join` with `type = INNER` below it is refused ([`MQ3047`](diagnostics.md)). A nested field that uses `treat`
on the nested model's own root is `MQ3047` too; join the subtype instead. The nested model is
`Optional.empty()` on a miss and present on a match; presence follows the nested model's `@PrimaryKey`. When the
`@Join` field's prefix matches the entity join's constant (`BUYER`), its column set is named `BUYER_SET` to avoid
colliding with the `BUYER` entity-join constant.

```java
var query = QOrderWithBuyer.query()
        .select(QOrderWithBuyer.ALL.with(QOrderWithBuyer.BUYER_SET))
        .orderBy(QOrderWithBuyer.ID.asc()).build();
```

=== "Plain JPA"

    ```java
    List<OrderWithBuyer> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<OrderWithBuyer> rows = orders.findAll(query, Limit.unlimited());
    ```

### What a joined source costs

A grouped source aggregates every row its `where` admits, on every statement, including the count behind a page, not
just the 20 rows you display. The measured costs differ by vendor:

- **PostgreSQL** drops an unreferenced `LEFT` join from the count by itself, but only while no filter reads the
  source. A filter on a joined column runs the source (0.38 ms unfiltered against 3.2 ms filtered in the spike).
- **MySQL** runs the source in full in every count, filtered or not: about 13 times the plain count in the spike.
- **H2** runs the source in full in every count too, and Hibernate inlines the joined CTE as a derived table, which H2
  evaluates once per outer row. Without an index on the join key a grouped source over 365 outer rows took about
  265 ms, and a window source tens of seconds. H2 is a test database: give the join key an index and keep the outer
  rows to a few dozen.

Join a source for a page, export or report that **filters or sorts on the aggregate**: in the spike the joined source
won every such page, export and count on all three vendors. Keep [`Correlated.*`](subqueries-expressions.md#correlated-columns)
for **unfiltered** pages of a few rows over an indexed child, where its probe per row is cheap. Either way, narrow the
source's own `where` to the rows the report needs, so the aggregate does less work.

Attaching an entity join adds a smaller cost than computing the source. RFC 0021's spike measured an attached,
unreferenced LEFT entity join against no entity join on Hibernate 6.6 and 7.4:

| Statement | PostgreSQL | MySQL | H2 |
|---|---|---|---|
| Page of 20, one hierarchy | 2.83 vs 2.84 ms | 8.07 vs 8.01 ms | 6.17 vs 5.51 ms |
| Count, one hierarchy | 2.53 vs 2.42 ms | 12.5 vs 11.8 ms | 6.09 vs 5.42 ms |
| Export, 4,734 rows | 4.77 vs 4.90 ms | 14.4 vs 13.9 ms | 6.27 vs 5.59 ms |
| Count, all hierarchies | 0.90 vs 0.88 ms | 52.1 vs 49.6 ms | 16.5 vs 14.3 ms |
| Export, 14,207 rows | 13.0 vs 14.1 ms | 61.5 vs 59.9 ms | 17.9 vs 15.8 ms |

These are workload measurements, not latency guarantees. PostgreSQL removes the unreferenced LEFT entity join
from count, page and export, even with its ON filter. MySQL and H2 do one primary-key index lookup per outer row:
MySQL added about 3–5% to count/export and H2 about 12–15% in this fixture. Referencing entity columns requires
reading the entity. An INNER entity join affects which rows qualify even when no selected column reads it;
paging content and totals both retain that restriction.

## Reading a source

A separate outer model is optional. Every non-branch source QModel generates the `@Incubating` `Rows` vocabulary
and `query(SourceQuery<S>)` factory, returning rows of source model `S` itself. Shapes generate both; branches are
read through their shape. A source over a source takes its completed **outer** definition in `query(...)`.

`Rows` supplies a column for every field, including windows and aggregates, plus `DEFAULT`, `ALL`, `MAPPER` and,
when keyed, `KEY`. The factory sets that key automatically. Its columns read the completed CTE: a predicate on
`Rows.RANK` filters the window result, rather than the rows entering the window.

<!-- from SourceReadExecutionTest#ac_src_34_a_window_filter_and_keyset_cursor_read_the_completed_source -->

```java
SourceQuery<OrderSource> inner = QOrderSource.source().where(f -> f.lte(QOrderSource.ID, 8L)).build();
SourceQuery<RankedOrderSource> source = QRankedOrderSource.source(inner).build();
var query = QRankedOrderSource.query(source)
        .select(QRankedOrderSource.Rows.DEFAULT)
        .where(f -> f.eq(QRankedOrderSource.Rows.RANK, 1L))
        .orderBy(QRankedOrderSource.Rows.ID.asc()).keyset().build();
```

=== "Plain JPA"

    ```java
    KeysetSlice<RankedOrderSource> first = executor.page(query, KeysetSpec.first(2));
    ```

=== "Spring repository"

    ```java
    ModelQueryExecutor<RankedOrderSource> executor =
            ModelQueryExecutor.create(em, RankedOrderSource.class, config);
    KeysetSlice<RankedOrderSource> first = executor.page(query, KeysetSpec.first(2));
    ```

Keep the two vocabularies separate. `QRankedOrderSource`'s own constants define the source body;
`QRankedOrderSource.Rows` constants read its result. Mixing them is `MQ1905` before any statement:

- A source's own constant in a direct read's selection, WHERE or order is refused at `ModelQuery.Builder.build()`.
- A `Rows` column in the source body's fields, WHERE, group keys, HAVING or order is refused at
  `SourceQuery.Builder.build()`.

The error names the matching constant to use. For example, select `QRankedOrderSource.Rows.DEFAULT` in the direct
read, and use `QRankedOrderSource.ID` in the source body's filters.

Key-based features follow the source's uniqueness, just as with a separate outer model. A non-unique source
refuses keyset and primary-key-first paging with `MQ1901`, and key-identifying execution with `MQ2212`; the
[table above](#non-unique-sources) lists the rest.
Grouping or a checked tree can establish uniqueness. Key predicates stay above the full source as described
[above](#sources-over-sources), and direct reads have no fetch plans because a source cannot declare `@Child`.

## What a source needs to run: the provider and the vendor

The engine reaches the provider only through `SourceRenderer` (`@Incubating`), the jakarta-typed hook that registers the
CTE and returns the root the outer statement reads:

- `ProviderSupport#sources()` (`@Incubating`) returns the factory's `SourceRenderer`, empty by default. Empty, or a
  factory whose provider has no `ProviderSupport` at all, is `MQ4014` before any statement.
  A renderer that returns no duplicate-key check for `tree(...)` is `MQ4014` too.
- `ProviderSupport#entityJoins()` (`@Incubating`) supplies the root-anchored entity-join renderer. The Hibernate
  provider serves it on both 6.6 and 7.4. An absent hook, or a provider unable to attach the join to the root, is
  `MQ4014` before any statement, after the vendor and source-renderer checks.
- `VendorProfile#sources(SourceFeature)` (`@Incubating`) answers per feature — `CTE`, `RECURSIVE`, `WINDOW`, `UNION`,
  `INTERSECT` and `EXCEPT` — and is `false` by default, so a profile written before a constant was added fails safe. A
  `false` is `MQ4015`, naming the feature and the vendor, before any statement.
- `VendorProfile#maxRecursionDepth()` (`@Incubating`) is the vendor's recursion ceiling. A `maxDepth` whose
  `maxDepth + 2` (the extra level and the final, empty iteration) exceeds it is `MQ4015` too: MySQL's default of 1000
  serves `maxDepth` 998 and refuses 999, while H2 and PostgreSQL accept any depth up to `Integer.MAX_VALUE`.
- A row lock over a source is `MQ1903`: the rows come from a CTE, which a locking clause cannot follow.

`model-query-hibernate` serves Hibernate on both lines, and the Tier-1 profiles answer for all three databases. This is
why Tier-1 MySQL's floor is 8.0.31 rather than 8.0: it is the first version with `intersect` and `except`, so no
Tier-1 answer depends on a server version. The [portability check](portability.md) reports `MQ4014` and `MQ4015` per
declared target with no database attached, because both codes are raised before any statement.

## Known limits

- **Windows see other transactions' writes.** A window value is computed again on every statement, so a write to another
  row between two pages can change a row's `rank`, and a keyset walk ordered by a window value can then skip or repeat a
  row without `MQ2205`. Run the walk in a `REPEATABLE READ` transaction or stronger: one snapshot is the guard.
- **Tree order values can move a subtree.** A concurrent change to a node's parent can change `@Depth` for every node
  below it. A keyset or offset walk ordered by such derived values can skip or repeat a subtree while every statement
  still sees a valid tree; `MQ2205` catches a repeat only on the very next page. Use `REPEATABLE READ` or a snapshot
  around a walk (an export, or keyset or offset paging) ordered by derived values. Ordering by the node key alone
  is unaffected by moves within the walk.
  If a write instead makes a node reachable twice, a later page raises `MQ2703` when it reads a check row; pages
  already delivered stay delivered. Each statement checks its own snapshot, with no check state between pages.
- **MySQL's export cost is quadratic.** Each export page recomputes the whole CTE, and MySQL materializes CTEs, so an
  export over a source costs work quadratic in the source's size. Keyset paging with a small page size has the same
  shape; prefer a narrow source for large exports.
- **Tree checks scan the whole walk per statement.** An export of `N` nodes in pages of `P` runs about `N/P`
  statements, each walking and checking `N` nodes: quadratic work at a fixed page size. The measured vendor costs
  below include the duplicate-key check.
- **The emulated `cycle` cost on H2 and MySQL.** PostgreSQL renders `cycle` natively. On H2 and MySQL Hibernate emulates
  it with a path that grows by one key per level and is searched on every row, so the work grows quadratically with
  depth: in the spike a 999-level chain took about 14 s on H2 against about 85 ms on PostgreSQL, even with the parent
  column indexed. MySQL's path is a fixed-width column, so long keys fill it at the default ceiling.
- **The empty-result race under READ COMMITTED.** Depth, cycle and duplicate checks read from the statement's own
  first row, so an empty result carries nothing to read them from: under READ COMMITTED (PostgreSQL's default) a
  statement can return an empty page while the data has gone too deep, formed a cycle or reached a node twice in the
  meantime. A REPEATABLE READ transaction around the call is the full guarantee.

The tree-check spike measured these costs (RFC 0014 §6):

- **PostgreSQL** computes the recursive CTE once per statement; the duplicate check adds a scan, not another walk.
  A 100k-node content statement took 253 ms with the check against 209 ms without it.
- **MySQL 8.0.31** materializes the recursive CTE once per statement and shares it with the checks: 376 ms against
  315 ms at 100k nodes. A 10k-node keyset export in pages of 100 took 2.4 s against 2.1 s.
- **H2's check cost is a test-database limit.** It re-walks for each check and each outer row: work grows as rows ×
  tree size × checks. A 1k-node content read took 2 ms with no checks, 1.1 s with depth and cycle checks, and 1.8 s
  with the duplicate check too; doubling the tree quadrupled the time. A count has one outer row and avoids that
  multiplier. Keep trees in H2 tests small.

See [Diagnostics](diagnostics.md) for every code, and [Portability](portability.md) for what is refused per target.
