# 17 — Query Sources

**Covers:** `@SourceModel`, `SourceQuery` and its `Builder`, `TableField.source`, `ColumnField.over`, `@Discriminator`,
the outer `@QueryModel` that reads a source, and `SourceJoin` with `joinSource`, which joins one to an entity-rooted
query.
**Read when:** declaring a source model, reading one from an outer model or joining one to an entity-rooted query, or
changing what the processor generates for either. Windows and set operations are RFC 0013 §3–§6; recursion is
RFC 0013 §5, and §6 below.
**Owns:** `R-SRC-*`, `AC-SRC-*`. Rows `R-SRC-05`..`R-SRC-06` and `R-SRC-09` land with M25.4; `R-SRC-07`..`R-SRC-08`
land with M25.5; `R-SRC-04` lands with M25.3; the run-time half of `R-SRC-03` and all of `R-SRC-11`..`R-SRC-12` land
with M25.2. The M26.1 additions to `R-SRC-02`, `R-SRC-08` and `R-SRC-11` — a composite id as the source key, the one
check site, the grouped count and the composite node key — land with M26.1, as AC-SRC-21's H2 half and AC-SRC-25 do.
`R-SRC-13`..`R-SRC-14`, AC-SRC-21's composite-key check and AC-SRC-24 land with M26.2. M26.3 makes tree sources
unique, completes AC-SRC-18 and AC-SRC-22 for every statement kind, and adds `R-SRC-15` and AC-SRC-17, AC-SRC-19,
AC-SRC-20 and AC-SRC-23. A plain `recursive(...)` source keeps R-SRC-09's non-unique refusals. M32.6 adds `R-SRC-21`
and `R-SRC-22` with AC-SRC-42 to AC-SRC-50 (D-185 Part A, D-187), and names the joined source in `R-SRC-08`,
`R-SRC-11`, `R-SRC-12`, `R-SRC-14`, `R-SRC-15` and `R-SRC-18`; `@JoinSource` and `@SourceColumn` are `processor/30` R-PROC-44. D-192 adds R-SRC-22's count over groups and AC-SRC-52.

---

## 1. `@SourceModel` — a query an outer model reads

```java
@SourceModel(root = OrderEntity.class)                                     // the entity the source reads
public record OrderTotals(
        @PrimaryKey @GroupBy Long customerId,
        @Aggregate(fn = AggregateFunction.SUM, attribute = "total") BigDecimal total) {}

@QueryModel(root = OrderTotals.class)                                      // the root is the source, not an entity
public record CustomerTotals(@PrimaryKey Long customerId, BigDecimal total) {}
```

**R-SRC-01** A source model is declared with `@SourceModel(root = X.class)`. `X` is an `@Entity` or another
`@SourceModel` the source reads (R-SRC-16), and the source model is what an outer model reads by field name. A source
takes the same field and type annotations as
`@QueryModel` — `@Column`, a to-one `@Join`, `@Computed`, `@Aggregate`, `@GroupBy` and `@FilterColumn` — and the
processor validates it against `X` with the same checks and codes (`processor/30` R-PROC-35). A source is one
statement, so a `@Child` on it is `MQ3030`. A source that names a `shape` is a **branch** of that shape's set operations
(§4, R-PROC-38): the processor checks its fields against the shape's, `MQ3034`.

For an entity root, the generated QModel declares a `source()` builder in place of `query()`: `where` and `having`,
no `select` — a source
always carries every field of its model, which keeps an outer model's columns checkable at compile time — and
`build()` returning an immutable `SourceQuery<S>` (R-GEN-37, INV-9). A source QModel declares no `MAPPER` and no
write method, since nothing maps a source row and no write reads a source.

```java
public static SourceQuery.Builder<OrderEntity, OrderTotals, OrderTotals> source() {
    return SourceQuery.builder(OrderTotals.class, ROOT, ALL, KEY, GROUP_KEYS);
}
```

## 2. The source key is unique per row

Every key-based feature of the outer query needs the source's key to be unique in its result (INV-4), so the key is
unique by construction, or the source is non-unique and refused for those features (R-SRC-09, §4).

**R-SRC-02** A source model's `@PrimaryKey` is the root entity's id, or the inner source's key fields in order
(R-SRC-16), for an ungrouped source, or the full `@GroupBy` set, for a grouped source; anything else is `MQ3031`. The id
is checked as a whole, so a root entity with an `@IdClass`
or `@EmbeddedId` id gives the source one key column per id attribute, and a key holding part of the id alone is
`MQ3031` still (D-149). Each group-key column must be non-nullable in its own mapping
— an id, a primitive, `nullable = false` or `optional = false` — because a NULL group key surfaces as `MQ2201` or
`MQ2202` in the middle of an export. A group key read through a to-one is nullable by that rule, since its id form
reads the LEFT-joined row (MQ3029), and is `MQ3031` too. The processor rejects `@Computed` on a `@PrimaryKey`
field with `MQ3019` (R-PROC-21). A grouped source may instead map an inner source's computed projection and group
that column. Its nullability is checked at execution (`MQ2201`/`MQ2202`, R-SRC-16, D-302). A source model's fields
may not read through a to-many join, which is `MQ3031` too.

A hand-built `SourceQuery` is checked for its key as well (D-389, D-400). A discriminator the source fixes is a
constant, so the first two rules leave it out:

- **Grouped:** the key's columns are the group keys, all of them and nothing else, in any order, else `MQ1904` at
  `build()`. The discriminator is not a group key.
- **Ungrouped over a source:** the key reads the inner source's key fields, in order, else `MQ1904` at `build()`.
- **Combined:** both sides have the same key properties in the same order, else `MQ1904` where the operation is built.
- **To-many:** a field of an ungrouped source that crosses a to-many join is `MQ1906` when its body is built for a
  statement, before any runs, since the row would repeat once per joined line. A grouped source may aggregate over one.
- **Ungrouped over an entity:** the key is not checked. It is the caller's promise that no two rows share it, by the
  id or another unique column. A wrong one repeats outer rows where the source is joined, and skips or repeats rows in
  keyset pages and exports.

**R-SRC-03** What that uniqueness buys, and what keeps it:

- **A to-many filter inside a source is an explicit `exists`.** A `where` predicate whose path crosses a to-many join
  is `MQ1906`, pointing at `Filters.exists(path, inner)`, whose correlation R-FLT-11 and R-FLT-12 already define. The
  joins a predicate crosses are known only where it is resolved, so the code is raised while the source's CTE body is
  built for a statement over it — assembled, never executed (R-SRC-11), and so before any statement. The predicate is
  not rewritten silently: two conditions on one joined line
  would match different lines, `isNull` on a LEFT path would stop matching rows with no line, and `not` would become
  `not exists`. `select distinct` is no fix either, because window functions run before `distinct`. *(The code is
  raised from M25.2; the paths a source model may read are `MQ3031` at compile time today.)*
- **The outer key is the source's key.** An outer model's `@PrimaryKey` must be exactly the source's key fields
  (`MQ3036`), so the engine's tie-breakers and cursors use the unique key.

## 3. `SourceQuery` — the source an outer query carries

```java
@Incubating
public final class SourceQuery<S> {
    public static <E, M> Builder<E, M, M> builder(Class<M> model, TableField<E, E> root, SelectSet<M> fields,
            PrimaryKey<M, ?> key);
    public static <E, M> Builder<E, M, M> builder(Class<M> model, TableField<E, E> root, SelectSet<M> fields,
            PrimaryKey<M, ?> key, SelectSet<M> groupKeys);
    @Incubating
    public static <E, M> Builder<E, M, M> builder(Class<M> model, TableField<E, E> root, SelectSet<M> fields,
            PrimaryKey<M, ?> key, SourceQuery<E> inner);
    @Incubating
    public static <E, M> Builder<E, M, M> builder(Class<M> model, TableField<E, E> root, SelectSet<M> fields,
            PrimaryKey<M, ?> key, SelectSet<M> groupKeys, SourceQuery<E> inner);

    public static final class Builder<E, M, S> {
        public <S2> Builder<E, M, S2> shape(Class<S2> shape);
        public Builder<E, M, S> discriminator(ColumnField<M, ?, String> field, String value);
        public Builder<E, M, S> depth(ColumnField<M, ?, Integer> field);
        public Builder<E, M, S> recursive(Function<RecursiveStep<M>, RecursiveKeys<M, ?>> step, int maxDepth);
        public Builder<E, M, S> where(UnaryOperator<Filters<M>> filters);
        public Builder<E, M, S> having(UnaryOperator<Having<M>> filters);
        public SourceQuery<S> build();
    }

    public SourceQuery<S> union(SourceQuery<S> other);
    public SourceQuery<S> unionAll(SourceQuery<S> other);
    public SourceQuery<S> intersect(SourceQuery<S> other);
    public SourceQuery<S> except(SourceQuery<S> other);
}
```

**R-SRC-10** A model's source and root, including a source over a source (R-SRC-16).

- **`TableField.source(Class<S>)`.** The source root kind: the generated `ROOT` of a model rooted at a source. It
  resolves no `From` of its own; the outer query reads the CTE's columns by field name, and its `rootEntity()` is the
  source model. A hand-written `ColumnField.of(...)` or `TableField.join(...)` over it is `MQ1905`, because there is no
  metamodel for INV-3 to check it against; a generated outer column uses
  `ColumnField.over(model, sourceRoot, sourceConstant)`, which takes the CTE column alias from the source constant's
  property and copies its converter, so the outer column narrows and converts as the source's does.

- **`SourceQuery` holds the source's structure.** `model`, `fields`, `key` and the optional `groupKeys` are fixed where
  it is built; the builder adds `where` and `having`, and the generated `source()` also names `shape` (R-PROC-38),
  `discriminator` (a key column, else `MQ1904`), `depth` (a column of the fields, else `MQ1902`) and `recursive`
  (R-SRC-07). It holds no Criteria object and no per-query state, so one instance can be a `static final` constant
  shared by any number of threads (INV-9) — a combined one holds its two sides and is as immutable. `having` on an
  ungrouped source is `MQ1407`, as it is on `ModelQuery`.

- **`ModelQuery` carries it.** `ModelQuery.builder(TableField<E, E> root, RowMapper<M> mapper, SourceQuery<E> source)`
  starts a definition over a source, and `ModelQuery.source()` returns the `SourceQuery` it was given, empty for a
  query rooted at an entity. `ModelUpdate.builder`, `ModelDelete.builder`, `InsertColumns.of` and `ModelInsert.select`
  take no source. `MQ1203` is raised when a source root reaches the two-argument `ModelQuery.builder(root, mapper)`, or
  when an entity root or a join reaches the three-argument one; every builder copy — `withLock`, `withFetch`,
  `orderedBy` and the rest — carries the source with the other settings.

- **The root kind is read from the annotation.** `@QueryModel(root = X.class)` reads `X`'s kind from the annotation on
  `X`: an entity root when `X` is `@Entity`, a source root when `X` is `@SourceModel`; neither, or both, is `MQ3038`
  (R-PROC-39). `@BindQueryModel.root` may name a source model, as a model's own `root` does.

- **Every outer field is checked against the source model's fields:** the name first, then the type (INV-3), with
  `MQ3001` and `MQ3002`. Columns are read by field name, so a `@Column` path in an outer model is a single segment, and
  its converter is the source field's — `@Column(converter = ...)` on an outer column is `MQ3014`. A `@FilterColumn`
  of an outer model is `MQ3011`, since it aliases a CTE column of its own and the CTE's columns are the source's
  fields. A `@Join` on a model rooted at a source is `MQ3035`: a source root has no associations. A `@Child` whose
  model is rooted at or joins a source at any depth is `MQ3039` because the plan has no `SourceQuery` to pass it.
  All three child kinds accept direct and nested entity joins (D-366). On a parent
  rooted at a source, a `@Child`'s parent-side key names a source field, and a `through` child is `MQ3406`, since
  it joins along entity associations the source does not have.

- **The generated `query(SourceQuery<S>)` takes the source**, so an outer query without one does not compile:

```java
public static ModelQuery.Builder<OrderTotals, Long, CustomerTotals> query(SourceQuery<OrderTotals> source) {
    return ModelQuery.builder(ROOT, MAPPER, source).primaryKey(KEY);
}
```

A grouped outer model over a source follows `api/13` as an entity-rooted one does; an ungrouped outer model over a
grouped source is the way to page groups by keyset.

## 4. Set operations

A set operation combines branches of one shape. A branch is a source model that names the shared shape, and maps the
shape's fields onto its own root.

```java
@SourceModel(root = OrderEntity.class)
public record FeedItem(@Discriminator("ORDER") @PrimaryKey String kind, @PrimaryKey Long id, String title) {}

@SourceModel(root = RefundEntity.class, shape = FeedItem.class)
public record RefundFeedItem(@Discriminator("REFUND") @PrimaryKey String kind, @PrimaryKey Long id,
                             @Column(attribute = "reason") String title) {}

SourceQuery<FeedItem> feed = QFeedItem.source().build().unionAll(QRefundFeedItem.source().build());
```

**R-PROC-38** A branch and its shape (`processor/30`):

- **The shape is a branch.** The shape model is an ordinary source over its own root, and the first branch whenever its
  own `source()` is used, so every branch fixes a discriminator value of its own. The generated
  `QRefundFeedItem.source()` returns a `SourceQuery.Builder<RefundEntity, RefundFeedItem, FeedItem>`, whose `build()` is
  a `SourceQuery<FeedItem>`: no generated interface is needed, and a branch of another shape does not compile.
- **The field match (`MQ3034`).** A branch's fields match the shape's by name, in declaration order, by Java type, by
  what the database stores (the same converter class, `EnumType` and temporal type) and by key. Anything else would
  compile and produce rows that compare unequal.
- **`@Discriminator`.** `@Discriminator("REFUND")` on a field fixes the branch's value for that column; it must be part
  of the key (`MQ3034`), since the key is what keeps the branches apart, and a model declares at most one. A branch of a
  discriminated shape declares the shape's `@Discriminator` field.
- **What a branch is not.** A branch declares no `@Window` field, and neither does a shape with branches; a recursive
  model is neither a branch nor a shape (M25.5).

**R-SRC-05** `union`, `unionAll`, `intersect` and `except` are methods of a `SourceQuery<S>`: each takes another
`SourceQuery<S>`, so only branches of one shape combine, and returns the combined source. The operation is rendered
inside the source's CTE body through `SourceRenderer#combine` (R-SRC-12, D-143). A vendor whose profile answers `false`
for the operation's `SourceFeature` is `MQ4015`, before any statement (R-SRC-11).

- **Whole rows.** A row belongs to an `intersect` or an `except` result only if every column matches; a non-key column
  that differs changes membership.
- **Nesting.** Operations nest in the order they are called: `a.union(b).except(c)` is `(a union b) except c`.
- **Key uniqueness.** The result's key is unique when:
  - `except`: the left branch's key is unique, the result being a subset of its rows;
  - `intersect`: either branch's is, a row appearing at most as many times as in the branch where it is rarest;
  - `union` or `unionAll`: every branch's is, and the branches are disjoint by key (R-SRC-06).
  Anything else is a non-unique source (R-SRC-09).

**R-SRC-06** The branches are disjoint by key in one of two ways:

- **By discriminator.** The shape's key includes a `@Discriminator` field and every branch fixes it to a different
  constant, which the branch renders as a literal. Two branches of one `union` or `unionAll` that fix the same value are
  `MQ1904`, raised where the operation is built; without the error the union would quietly lose key uniqueness.
  `intersect` and `except` don't check the values, since their uniqueness follows R-SRC-05 alone. The values are
  computed per node of the combined source: a leaf holds {v}, `union` and `unionAll` hold L u R, `intersect` L n R and
  `except` L. The `MQ1904` clash check compares the two sides' sets, and uniqueness needs them disjoint; the clash check
  is skipped for a distinct `union` whose leaves all read one model. Two sides whose fields differ in order, property,
  type or converter are `MQ1904` where `combine` is built, since their rows would not compare as the same shape.
  In the source that fixes it, the discriminator is a constant and no attribute of the root. Its own `where`, `having`
  or a window's argument, fallback, partition or order that reads it is `MQ1904` at `build()`, wherever the column
  sits: under `not` or `or`, on the right-hand side, in an expression, in an aggregate's argument, order or filter, or
  lifted into an `exists` (D-389). Filter it in the query over the source. A column of that name on another table stays
  allowed, and so does another constant over the entity's own attribute (a `@FilterColumn`'s), also as an aggregate's
  argument. A `@Window` term of an ungrouped model is an attribute of the root (R-PROC-36), so it reads that attribute
  even when the discriminator has its name. Known limits (D-400): a custom predicate, a custom operator's own SQL and an
  `Agg.of` are opaque, and a selected aggregate or expression over the constant, such as `Agg.max(KIND)` or
  `Expr.concat(KIND, NAME)`, isn't refused. Each reads the entity's attribute, or fails when there is none. A selected
  expression over the `@Depth` field does the same.
- **By one branch model (D-309).** A distinct `union` of one model with the same discriminator value, if any,
  needs identical columns for each key the branches share. Only then does SQL collapse overlapping rows.
  Compare the projected field definitions in order across all leaves, recursively through inner sources.
  Expressions must be structurally equal and deterministic. Equal concatenations of a column and a literal qualify.
  Different literal suffixes fail the comparison. An opaque `Expr.function` anywhere in a projection, even in a
  CASE condition, rules out this shortcut because the library cannot establish determinism.
  A projected expression that reads a param in any branch or inner source also rules it out, even for equal
  bindings. Grouped and windowed projections at any level depend on each branch's own rows and also rule it out.
  Params used only to filter rows preserve the shortcut when the projections are identical, as in an
  "owned `union` shared" list. Disjoint discriminator keys qualify independently.

**R-SRC-09** A source over a source inherits uniqueness when ungrouped and establishes it on its group key when
grouped (R-SRC-16). A source without a unique key by construction or by R-SRC-05 is **non-unique**. This includes
a plain `recursive(...)` source and a one-model `union` with overlapping keys and branch-local projected params
(D-309). A `tree(...)` source is unique under R-SRC-13. On a query over a non-unique source, every feature that
identifies a row by its key is refused before any statement:

| Feature | Where | Code |
|---|---|---|
| `keyset()`, `primaryKeyFirst(...)` | the outer `build()` | `MQ1901` |
| `export`, `byKeys`, `one(q, key)`, a fetch plan with a child, join plan or enricher | the executor call | `MQ2212` |
| `joinSource` (R-SRC-21) | the outer `build()` | `MQ1910` |
| an order-sensitive window (R-SRC-04) | `build()` of the query or source over it | `MQ1901` |
| `Agg.firstBy` (`api/13` R-AGG-16) | `build()` of the query or source over it | `MQ1412` |

The last two pick a value by the order of the rows, which the key can't settle between tied rows (D-377). What counts is
the source whose rows the function reads. An ungrouped source over a non-unique one has its rows, so it is refused
too. A window over the groups of a grouped source is allowed, since the groups are unique, while a `firstBy` inside
that source reads the inner rows and is refused. A branch reads its own rows, whatever the combination's key. The
message names the source and the way out: `@Discriminator`, `tree(...)` for a walk, or grouping first.

`list`, `count`, `first`, `stream` and offset `page` work. For a recursive source, the `MQ1901` and `MQ2212` messages
name `tree(...)` as the opt-in for a checked recursive walk.

- **Offset paging.** On a non-unique source the outer key can't break ties: two rows with the same key and the same
  order values could swap between the statements of page 1 and page 2, and one row would show twice while the other
  never showed. Offset `page` therefore appends every selected outer column, ascending, as tie-breakers after the
  definition's `orderBy` and the key. A selected column that can't be ordered (a LOB, a JSON type) is `MQ2212`, and
  rows that compare equal under the vendor's ordering can't be told apart, so no row is visibly lost. Orderability
  is judged by Java type, so an `@Lob String` fails at the database rather than as `MQ2212`. Known limits (`engine/21`, M25 gate): the vendor's ordering is not always the Java one, namely a MySQL `_ai_ci` collation or trailing-space
  padding, MySQL `TEXT` sorted by its first `max_sort_length` bytes, and a `BigDecimal` of scale 1.0 against 1.00; rows
  the vendor calls equal are interchangeable to it, not to the caller. `first` closes its order the same way, so it is
  the first page's first row (`engine/20` R-EXE-12).
- **The tree exception.** A `tree(...)` source proves its node keys unique on each statement (R-SRC-14, R-SRC-15).
  Offset `page` therefore appends only the key after the definition's order, as R-PAG-01 does for a table. It adds no
  every-column tie-breakers and does not refuse an unorderable selected column on that ground. That holds when the
  query has a primary key (the generated `query(SourceQuery)` always sets one); an ungrouped tree query built without
  `.primaryKey(...)` orders by every selected column, as a non-unique source does, and likewise refuses an
  unorderable selected column with `MQ2212`, whose message points to declaring `.primaryKey(...)` on the query. A plain
  `recursive(...)` source keeps the every-column tie-breakers and the refusals above.

## 5. Window fields

```java
@SourceModel(root = OrderEntity.class)
public record RankedOrder(
        @PrimaryKey Long id,                                              // the source's key, as ever
        String customer,
        @Window(function = WindowFunction.ROW_NUMBER, partitionBy = "customer",
                orderBy = "createdAt desc") Long rank,                    // one row per order, ranked within its customer
        @Window(function = WindowFunction.SUM, argument = "total", orderBy = "createdAt",
                frame = WindowFrame.ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW) BigDecimal running) {}
```

**R-SRC-04** A `@Window` field of a source is a window function over the source's rows, rendered in the source's CTE
so an outer model reads its value as a plain column (R-GEN-38, R-PROC-36):

- **The value.** R-PROC-36 defines the result types (INV-3). `NTILE` returns a one-based `Long` bucket,
  `PERCENT_RANK` and `CUME_DIST` return `Double`, and `NTH_VALUE` reads the one-based position in the frame.
  `LAG` and `LEAD` look backward and forward by `offset` rows (default 1). A literal or current-row term replaces
  only an absent row outside the partition. A null in an existing row stays null.
- **The definition.** The integer and fallback participate in equality, hashing and the expression name.
  Offset 1 equals an omitted offset. A fallback field joins the read fields, source vocabulary and the argument's
  `AGGREGATE` treat check. Withers throw `IllegalArgumentException` for misplaced or nonpositive integers, misplaced
  or conflicting fallbacks, or violations of the type, literal and visible mapping rules in R-PROC-36.
- **Hand-written windows.** `WindowField.of` stores the boxed result class for validation, `type()`, equality,
  hashing and outer source reads. `ROW_NUMBER`, `RANK`,
  `DENSE_RANK`, `NTILE` and `COUNT` return `Long`. `PERCENT_RANK`, `CUME_DIST` and `AVG` return `Double`.
  Every non-aggregate and every aggregate with a `ROWS` frame requires a written order. A partition or the
  source key cannot supply it. An aggregate with no frame or a `RANGE` frame may omit the order. `LAG`, `LEAD`,
  `FIRST_VALUE`, `LAST_VALUE`, `NTH_VALUE`, `MIN` and `MAX` return the argument's type, boxed. `SUM` returns `Long` over
  an `Integer`, `Short`, `Byte` or `Long`, and a `BigDecimal` or `Double` as it is; it takes no other type. An argument
  with a `ColumnConverter` counts as its model type or its attribute's (D-400). A wrong type or a missing required
  order raises `ModelQueryDefinitionException` with `MQ3032` at construction (R-PROC-36 conditions 3 and 4).
- **The determinism.** Append missing source key columns ascending (R-SRC-02) for `ROW_NUMBER`, `NTILE`, `LAG`,
  `LEAD`, `FIRST_VALUE`, `LAST_VALUE`, `NTH_VALUE` and aggregates under `ROWS`. Keep the written order for `RANK`,
  `DENSE_RANK`, `PERCENT_RANK`, `CUME_DIST` and other aggregates so peers stay together. The functions that need the
  key are `MQ1901` over the rows of a non-unique source, and the others stay allowed (R-SRC-09, D-377).
- **The frame.** Render only the frames allowed by R-PROC-36. At construction `WindowSpec` rejects missing or
  extraneous arguments, invalid integer terms, misplaced fallbacks and incompatible frames.
- **The rendering.** `WindowSpec` retains its integer term (zero when absent) and fallback expression (null when
  absent) through `withOrder`. Render every component or throw. Use `Integer` Criteria literals for integer terms.
  Omit offset 1 when there is no fallback. Hibernate registers `mq_ntile` to render `ntile` with a `Long` result.
  With a fallback, check `OperandBinder.typesBy` before `converts` on each supported operand (R-VND-24).
  A provider-only converter on the argument or fallback term raises `MQ1508` (D-290).
- **The group.** In a grouped source a window term names a `@GroupBy` key or an `@Aggregate` field, and an aggregate
  term renders that aggregate's own expression, so a source can rank its groups (`rank() over (order by sum(total))`).
  A window is a select item of the CTE: `where` and `having` do not accept one, since SQL forbids a window function in
  a predicate (R-GEN-38).
- **The provider.** The source CTE and `WindowField.expression` use `SourceRenderer#extendedWindow(cb, spec)` for
  `NTILE`, `PERCENT_RANK`, `CUME_DIST`, `NTH_VALUE` and any `LAG` or `LEAD` with an offset other than one or a
  fallback. All other windows use `SourceRenderer#window(cb, spec)`, including an explicit offset of one without
  a fallback. The new hook defaults to `MQ4014` before SQL (D-293, R-VND-21). The executor checks
  `SourceFeature.WINDOW` first, so a vendor without window support still raises `MQ4015` (R-SRC-11).
  Both hooks keep provider types out of `jpa` (R-SRC-12, INV-7).

## 6. Recursive sources

A source model is **recursive** when it declares a `@Depth` field: its rows are the nodes of a tree or graph, and its
`source()` builder requires the step that walks it.

```java
@SourceModel(root = CategoryEntity.class)
public record CategoryNode(@PrimaryKey Long id, @Column(attribute = "parentId") Long parentId, String name,
                           @Depth Integer level) {}

SourceQuery<CategoryNode> tree = QCategoryNode.source()
        .where(f -> f.eq(QCategoryNode.ID, rootId))                                    // the seed rows, level 0
        .recursive(step -> step.childKey(QCategoryNode.PARENT_ID).parentKey(QCategoryNode.ID), 20)
        .build();
```

**R-SRC-07** How a recursive source is written and built:

- **The `@Depth` field.** It is where the CTE's level column is read from and written to: the CTE assigns it, and the
  model maps it from no attribute (R-PROC-37). The generated `source()` names it, `.depth(LEVEL)`, exactly as a branch's
  names its shape and discriminator (R-PROC-38), so no caller can leave the level column unnamed.
- **The step.** `Builder#recursive(step, maxDepth)` takes a `Function<RecursiveStep<M>, RecursiveKeys<M, ?>>`:
  `step.childKey(child).parentKey(parent)` names the two columns a row is a child of another by, both of the source's
  root entity and typed by one column type `C` (`RecursiveKeys<S, C>`), so a pair of different key types fails to
  compile and a swapped pair reads wrong at the call site.
- **The levels.** The seed is the rows `where` keeps, at level 0, and each step adds 1, so `maxDepth = 20` returns
  levels 0 to 20. A recursive model must call `recursive(...)` or `tree(...)` (R-SRC-13) before `build()`: without
  either the source would quietly return the seed rows alone.
- **`MQ1902`, before any statement:** a `maxDepth` below 1 or above `Integer.MAX_VALUE - 2` (whose `maxDepth + 2`
  ceiling check would overflow), `recursive(...)` or `tree(...)` on a source whose model declares no `@Depth`, a
  `@Depth` model built without its step, and a step whose two keys do not store their values alike, since the CTE joins
  each level to the one before by them (`api/10` R-COL-14, D-397). So is the source's own `where` that reads the
  `@Depth` field, which is the level of the walk and no attribute of the root, by the rules R-SRC-06 gives for a
  discriminator (D-389). Filter the level in the query over the source.
- **`MQ3037`, where the model is written:** a recursive source has no `@Window`, `@Aggregate` or `@GroupBy` (every
  database forbids all three in the recursive term), exactly one `@Depth`, and it is an `Integer`. A `@Depth` outside a
  `@SourceModel`, or on a branch or a shape, is `MQ3037` and `MQ3034` (`processor/30`, `processor/32`).
- **Never a branch.** A source with any walk (a recursive source, or one built over a walk), given to `union`, `unionAll`, `intersect` or `except`, on either side, is
  `MQ1904` where the operation is built, since a set operation would read it as its seed rows alone (R-SRC-05).
- **The source never writes.** Recursion is a read: the recursive model generates no `changes()`, `update(...)`,
  `from(...)` or `delete()`, as any source model does not.

**R-SRC-08** What a recursive source returns, and what it refuses:

- **The width.** A recursive CTE's rows are as wide as the non-recursive case: the source's fields, with the `@Depth`
  field carrying the level. A `@Window` or `@Aggregate` over a recursive result uses a source over that source
  (R-SRC-16, D-150). An order-sensitive window or a `firstBy` there needs a `tree(...)` (R-SRC-09).
- **The depth limit is loud.** The `with recursive` CTE steps to level `maxDepth + 1` and the cycle clause marks the
  row that closes a cycle; the outer query filters on `level <= maxDepth and not mark` (a statement that joins the
  walk puts that filter in the join's `on`, R-SRC-22), so neither reaches a result.
  Every statement that reads or joins the source (R-SRC-15) carries depth and cycle scalar sub-selects over the same
  CTE — the smallest key of the rows past `maxDepth` and the smallest marked key — read from the statement's first
  row. A row past `maxDepth` is `MQ2701` and a marked row is `MQ2702`, each naming the model and the first offending
  key. A too-deep tree and a cyclic graph are refused whole rather than returned in part (INV-5). An empty result
  carries no row to read, so the checks see nothing there. Under READ COMMITTED a concurrent write can deepen a tree
  after the statement read it; REPEATABLE READ around the call is the full guarantee (`engine/21`).
- **One check site.** Every model statement's `Tuple` read in `model-query-jpa` goes through the `BuiltQuery`
  overloads of `rows`, `single` and `resultStream`. They read the checks before returning any row or handing
  on a stream. The typed reads without a `BuiltQuery` are value and map children and the trusted-key scan
  (`rows(TrustedKey, TypedQuery<Tuple>)`, R-SRC-28). AC-SRC-25's ArchUnit rule reports a raw `getResultList`,
  `getSingleResult` or `getResultStream` outside those three methods (M26.1).
- **A plain `recursive(...)` source is non-unique.** In a tree each node is reached once; in a graph with two paths
  it is not, and the shape alone cannot tell which one the data is (R-SRC-09): `keyset()` and `primaryKeyFirst(...)` are
  `MQ1901` at the outer `build()`, and `export`, `byKeys`, `one(q, key)`, a fetch plan with a child and an enricher are
  `MQ2212` at the executor call, both before any statement. Offset paging, ordering, filters and the count work as they
  do on any source. `tree(...)` opts in to checked uniqueness (R-SRC-13), lifting these refusals and using only the
  key as the offset tie-breaker (R-SRC-09).
- **The vendor's ceiling.** A vendor whose profile answers `false` for `SourceFeature.RECURSIVE`, or whose
  `maxRecursionDepth()` is below `maxDepth + 2` (the extra level recursion needs and the final, empty iteration), is
  `MQ4015` before any statement (R-SRC-11, R-VND-22). MySQL's default of 1000 serves `maxDepth` 998 and refuses 999.
- **A composite node key.** The source's key is the node's key, so a root id of more than one column makes the node
  key composite, and the recursion's `cycle` clause has to carry every key column at once. That clause is a vendor
  fact: a profile that answers `false` for `SourceFeature.RECURSIVE_COMPOSITE_KEY` is `MQ4015` before any statement,
  naming the feature. H2's emulation is rejected there (`Column count does not match`), so H2 answers `false` and
  PostgreSQL and MySQL answer `true` (M26.1, D-149; R-VND-21, AC-SRC-21).
- **The provider's hook.** `core` builds the seed and the step and names the level and the checks; the provider
  registers the `with recursive` CTE, its cycle clause and its check sub-selects through
  `SourceRenderer#recursive(outer, spec)`, which returns the CTE's root with them, so no provider type leaks into `jpa`
  (INV-7, D-144). A `tree(...)` source adds the duplicate-key check of R-SRC-14.

**R-SRC-13** Opting in to a checked tree source (M26.2, D-147):

- **The call.** `SourceQuery.Builder#tree(step, maxDepth)` takes the same
  `Function<RecursiveStep<M>, RecursiveKeys<M, ?>>` as `recursive(...)`. It declares that the walk reaches each node
  once, checked by R-SRC-14. The seeds, step, `@Depth`, levels, depth bound, cycle clause, `MQ1902` validations and
  `MQ4015` vendor ceiling are the same as R-SRC-07 and R-SRC-08; a tree source cannot be a set-operation branch either.
- **The builder stays immutable.** Calling `tree(...)` or `recursive(...)` returns a new builder. The last call
  replaces the earlier recursion choice and its step and depth, as `where(...)` replaces the seed predicate (INV-9).
- **Checked uniqueness (M26.3).** `SourceQuery#unique()` answers `true` for a tree source. Keyset paging,
  primary-key-first paging, offset and keyset export, `byKeys`, `one(q, key)` and fetch plans with a child, join plan
  or enricher work under their usual rules. Every statement reads the tree's checks under R-SRC-15. Calling
  `recursive(...)` instead keeps the non-unique refusals of R-SRC-08 and R-SRC-09.

**R-SRC-14** The duplicate-key check (M26.2, D-147):

- **One scalar sub-select.** Only a `tree(...)` source carries a third check over its recursive CTE: group by every
  node-key column, keep groups with `count(*) > 1`, order by every key column and fetch the first row's first key
  column. The check is `null` when no key repeats; otherwise it names the smallest duplicated key's first column.
  A composite key is grouped and ordered whole. Hibernate uses the same form on every vendor and both supported
  lines (INV-6); a composite node key still requires `SourceFeature.RECURSIVE_COMPOSITE_KEY` (R-SRC-08).
- **The whole walk.** The sub-select reads the whole CTE, including the row past `maxDepth` and marked rows. An
  outer filter or page that drops the duplicate rows cannot hide them when the statement returns a row.
- **Read order.** The check site reads `MQ2701`, then `MQ2702`, then the duplicate check from the statement's first
  row, before mapping a row, taking its key or giving it to a stream consumer. A duplicate is `MQ2703`; a cycle
  stays `MQ2702`. `one(query)` reads the checks before its size test, so a doubled node is `MQ2703`, not `MQ2003`.
  `MQ2703` names the model and the first column of the smallest duplicated key, says that it names the first column
  for a composite key, and suggests narrowing the seeds or using `recursive(...)` for a graph.
- **No row, no check.** An empty result carries no check value and raises nothing. A plain count always returns a
  row and is checked, even when it counts zero. Under a `LEFT` join to a walk (R-SRC-22) an outer row the walk never
  reached is still a row, and is checked; an `INNER` join that keeps no row returns empty, unchecked. A count over
  groups over a source counts client-side through the check site (R-SRC-08): it is checked when a group is returned,
  and returns `0` unchecked when there is no group.
- **Canonical constructors only.** `RecursiveSpec` and `RecursiveCte` have only their canonical constructors;
  a recursive source passes `tree = false` and `duplicateKey = null` explicitly. A `recursive(...)`
  source selects and reads no duplicate check, even if its renderer returns one, so its SQL stays unchanged.
  `SourceRenderer#recursive` keeps its signature and `ProviderSupport` is unchanged (INV-7).
- **No unchecked tree.** A renderer returning `duplicateKey == null` for a tree is `MQ4014` before any statement:
  "the persistence provider's `SourceRenderer` returned no duplicate-key check for a `tree(...)` source".
  `PortabilityCheck` reports that reason per declared target with no database, as it reports the other R-SRC-11
  refusals. The same renderer still serves `recursive(...)`.

**R-SRC-15** Every statement reads the checks; no state is carried between statements (M26.3, D-147):

- **Every read.** The content query, plain count, count over groups, both `one(query)` and `one(q, key)`, each
  `byKeys` chunk, each keyset page, both primary-key-first steps, a deep offset page, each offset or keyset export
  page and a fetch plan's parent read carry and read the source's checks through R-SRC-08's check site. A
  primary-key-first read's second step re-walks the source with its `IN` list; it checks that whole walk too. A query
  that joins a walk (R-SRC-22) carries them on the same statements, and on two more: the root-id count of a query with
  a treated path (`ModelQuery#buildRootIdCount`, which selects the checks beside its count) and a `through` child load
  whose child query joins the walk. A grouped entity query that joins a walk counts its groups client-side through the
  check site, as a count over groups over a source does.
- **Before using a row.** The check site reads depth, cycle and duplicate-key checks before mapping, taking a key,
  deduping or delivering a row. `MQ2703` therefore precedes a keyset page or export's `MQ2202` or `MQ2205`,
  `byKeys`'s `MQ2005` or `MQ2003`, a primary-key-first second step's dedupe, and either `one` call's `MQ2003`.
  The empty-result limit in R-SRC-14 still applies.
- **Per statement.** Each statement checks the whole walk as of its own snapshot. With stable data and order
  values, export, keyset walks and primary-key-first pages visit every node exactly once. A concurrent write that
  makes a node reachable twice or creates a cycle is `MQ2703` or `MQ2702` on the next statement that reads a check
  row. Pages already delivered stay delivered, as with the depth check. No check state is kept between statements;
  REPEATABLE READ or a snapshot around the call is the full guarantee (`engine/21` R-PAG-01).
- **Fetch children.** Child rounds read the child entity, not the source, so they carry no recursive CTE or check.
  A generated child rooted at or joining a source at any depth is `MQ3039`. Generated correlated children retain
  direct and nested entity joins (D-366). A hand-written
  `ChildField` whose `query()` joins a walk is the one child round that carries it: its load joins the walk and reads
  its checks as any other statement. The checked parent keys identify the rows children attach to (R-FCH-05); a
  write between parent and child reads is the same race as a table-rooted fetch plan.

## 7. Building the CTE, and what a source needs to run

**R-SRC-11** What a statement over a source needs, all checked before any statement:

- **The provider's support.** `ProviderSupport#sources()` returns the factory's `SourceRenderer`. Empty — the default,
  and the only answer where the factory's provider has no `ProviderSupport` at all — is `MQ4014`, before any statement,
  the same fail-safe as `ProviderSupport#inserts()` (R-VND-14). `SourceRenderer`'s default `recursive`, `window`,
  `extendedWindow`, `join` and `combine` methods also refuse with `MQ4014`. A provider without `extendedWindow`
  refuses the extended forms in R-SRC-04 even if it implements `window` (D-293). A provider without `join`
  refuses a query that joins a source (D-150, R-SRC-22).
  `model-query-hibernate` serves Hibernate on both lines.
- **The vendor's features.** `VendorProfile#sources(SourceFeature)` answers for each feature the source uses, `false`
  by default so a profile written before a constant was added fails safe. A `false` is `MQ4015`, before any statement,
  naming the feature and the vendor. `RECURSIVE_COMPOSITE_KEY` is one of them, answered `false` by H2 alone, so a
  recursive source over a composite node key is refused on H2 (M26.1, D-149;
  AC-SRC-21). The refusals are database facts (R-VND-11, INV-6); `PortabilityCheck` reports `MQ4014` and `MQ4015` per
  declared target, with no database (AC-SRC-16), an H2 target's composite-key refusal included. A joined source
  (R-SRC-21) needs the same features as a source root: `CTE`, `false` on `OTHER` and so `MQ4015` there, and for a
  joined walk `RECURSIVE`, `RECURSIVE_COMPOSITE_KEY` and the `maxRecursionDepth()` ceiling of R-SRC-08, checked as its
  chain registers; `PortabilityCheck` reports each per target (AC-SRC-47, AC-SRC-50).
- **A recursive source read through another source.** On a profile supporting `RECURSIVE`, the executor checks
  `SourceFeature.RECURSIVE_DERIVED_READ` against the provider-reported database version. False is `MQ4018` before
  any statement, including for a joined grouped source over a walk. H2 requires a known version of at least 2.3
  (D-269).
- **Checked trees.** For a root or joined `tree(...)`, check `SourceFeature.CHECKED_TREE_READ` against the reported
  version. H2 before 2.3 or with an unknown version raises `MQ4019` before SQL. Portability reports it per target.
  Both version gates require `RECURSIVE` support and precede the composite key check. For a derived read,
  `MQ4018` takes precedence. Neither version gate applies to a direct `recursive(...)` walk.
  The join still requires a unique source under R-SRC-21 (D-303).
- **A row lock.** `withLock(...)` over a source, or on a query that joins one (R-SRC-21), is `MQ1903` before any
  statement: the source's rows come from a common table expression, which a locking clause cannot follow (kept for 1.0,
  D-221).

**R-SRC-12** The engine (`core`) builds the source's body, as a standard `CriteriaQuery<Tuple>` whose elements are the
source's fields, aliased by the engine-given column name `mq_<property>` (`SourceQuery.columnName`, D-146: no field name
can collide with a vendor reserved word, INV-6), filtered by its `where` and `having` and grouped by its `groupKeys`
(R-SRC-03, D-143). It reaches the provider only through `SourceRenderer#cte(outer, body)`, which registers the body as
`outer`'s CTE and returns the root the outer statement reads by those names (`ColumnField.over` uses the same `columnName`), so no provider type leaks into `jpa`
(INV-7). The CTE is registered on **every** statement built over the source or joining it (R-SRC-22): the content
query, the count, both primary-key-first steps, each export page, `byKeys` (every chunk) and the parent reads of a
fetch plan. A statement that reaches the database without its CTE is therefore a bug in the engine, not a state the
user can hold: the body is built per statement from the immutable `SourceQuery`, which itself carries no Criteria
object (INV-9). The body's parameters, its `where`'s and `having`'s values with an `Expr.value` included, are bound by
the statement that registers it, under either value-handling setting (`api/12` R-FLT-08, D-179).

## 8. Sources over sources

**R-SRC-16** *(D-150)* A `@SourceModel(root = X.class)` may read another `@SourceModel`: a plain or grouped
source, a set-operation shape, a recursive walk, or a checked tree. Its `ROOT` is `TableField.source(X.class)`.
Mapped fields name one CTE column of `X` by field name, with the same type and converter checks as an outer model
(R-SRC-10, R-PROC-39). No association exists on that root: `@Join` is `MQ3035`; a source's `@Child` stays `MQ3030`.
It may add `@Window`, `@Aggregate`, `@GroupBy`, `@Computed` and a `@FilterColumn` naming one column of `X`.
An outer `@QueryModel` rooted at a source still refuses `@FilterColumn` with `MQ3011`.
A source over a source cannot itself be recursive (`@Depth`), a branch, or a shape (`MQ3041`, R-PROC-40).
Its root cannot be a branch model either, nor can a `@QueryModel`'s: root at that branch's shape instead
(`MQ3041`, D-152). Shape/branch checks use
source models within the compilation, including deferred models, as R-PROC-38 does. A cyclic root chain is `MQ3038`.

An ungrouped source's `@PrimaryKey` fields must map exactly to `X`'s key fields, in order. A grouped source's key is
its full `@GroupBy` set. A mismatch is `MQ3031`, whose message names the inner source and its key. Group keys must be
non-nullable: a mapped field inherits the inner field's nullability; a shape field is nullable if any branch's
corresponding field is nullable, considering branches within the compilation, including deferred models.
`@Depth`, `@Discriminator`, ranking windows and `COUNT` are non-nullable. Other windows and aggregates are nullable.
When the mapped column comes from an inner `@Computed` field, the processor has no mapping to prove nullability.
The outer source can mark that column `@GroupBy @PrimaryKey`. Runtime checks apply to the projected value
(`MQ2201`/`MQ2202`, D-302). Declaring the key itself `@Computed` still raises `MQ3019` (R-SRC-02).
An ungrouped source inherits its inner source's uniqueness, including a non-unique `union` with different literal
suffixes for one key (D-309). When two ungrouped sources are combined by `union`, the one-model shortcut requires
equal deterministic projections at every inner level, including the leaves of an inner `intersect` (R-SRC-06).
Grouping establishes uniqueness on the whole group key even over a non-unique walk or set operation (R-SRC-09).
An aggregate counts paths over a walk and nodes over a checked tree.

The generated factory is `source(SourceQuery<X> inner)`, replacing `source()` (R-GEN-39). The ungrouped and grouped
`SourceQuery.builder(...)` overloads take the inner source after the key or group keys. Missing or wrong-shaped
inner sources, including through raw types or casts, are `MQ1907` at the builder/build boundary; an entity-rooted
source given an inner, or an inner-bearing builder that also sets recursion or `shape(...)`, is also `MQ1907` at
`build()`. A branch or combined source is checked by its shape, not its branch model. `SourceQuery` retains the
immutable inner definition through every builder copy (INV-9); a chain may have any number of levels. A `@QueryModel`
over the final source takes the built chain in its existing `query(SourceQuery<S>)` factory.

A correlated expression anywhere in a source's field list, including inside another expression, is `MQ1908` at
`SourceQuery.builder(...)`/`build()`. The message directs the caller to select it in an outer query. Generated
`@Computed` constants can initialize normally: the refusal occurs when `source(...)` is called, never in the
QModel's static initializer where it would become `ExceptionInInitializerError`.

**R-SRC-17** *(D-150)* **Reading a source directly.** Every non-branch source QModel declares an `@Incubating`
`Rows` class and `@Incubating query(SourceQuery<S> source)`, returning `ModelQuery.Builder<S, K, S>` for source model
`S` and its key type `K`. A branch declares neither; a shape's own QModel declares both. A source over a source takes
the outer `SourceQuery<S>` built by `source(inner)`, rather than that inner definition.

`Rows.ROOT` is `TableField.source(S.class)`. Each mapped field has a `ColumnField.over(...)` constant over that root,
including aggregate and window fields; ordered columns retain their ordered type. `Rows.DEFAULT`, `Rows.ALL`,
`Rows.KEY` when keyed, and `Rows.MAPPER` select and map the source model itself (R-GEN-40). The factory uses
`Rows.ROOT` and `Rows.MAPPER`, and sets `primaryKey(Rows.KEY)` when keyed. All constants are immutable `static final`
(INV-9). Selecting `Rows.DEFAULT` and filtering on `Rows.RANK`, for example, filters the completed source's window
result in the outer statement.

The two vocabularies cannot mix. At `ModelQuery.Builder.build()`, a source's own constant in the direct read's
select set, `where` or order keys is `MQ1905`, with a message naming the `QX.Rows.FOO` constant to use. At
`SourceQuery.Builder.build()`, a `Rows` column in the source's `where`, fields, group keys, `having` or orders is
`MQ1905`, naming `QX.FOO` instead. Both refusals precede any statement.

Everything in R-SRC-10 about an outer model holds for `Rows`. Its key is the source's key, and key-based features
follow the source's uniqueness (R-SRC-09, R-SRC-13): non-unique sources refuse keyset and primary-key-first with
`MQ1901`, and key-identifying execution with `MQ2212`. Key predicates stay in the top statement (R-SRC-18), preserving
the full source's window ranks and aggregates. There are no fetch plans, because a source model cannot have `@Child`.

**R-SRC-18** *(D-150)* A chain registers every level on the top statement from innermost to outermost, rebuilding its
CTE handles per statement (content, count, each key phase, each export page) with no state on `SourceQuery` or
`ModelQuery` (R-SRC-12, INV-9). A combined inner source registers as one CTE whose body combines its branches; a branch
that itself reads an inner source registers that inner first. Each next level builds its body as its own
`CriteriaQuery<Tuple>` selecting from the inner CTE handle via `SourceRenderer#from(AbstractQuery<?>, CteHandle)`.
`SourceRenderer` gains `@Incubating interface CteHandle {}`, `@Incubating record RecursiveHandle(CteHandle handle,
Expression<?> depthKey, Expression<?> cycleKey, Expression<?> duplicateKey)`,
`register(CriteriaQuery<?> top, CriteriaQuery<Tuple> body)`, `registerRecursive(CriteriaQuery<?> top, RecursiveSpec
spec)` and `from(AbstractQuery<?> query, CteHandle inner)`; the three methods default to `MQ4014` ("chained CTEs"),
leaving `cte` and `recursive` unchanged for single-level sources.

In a chain over a `recursive(...)` or `tree(...)` source:
- **The walk filter goes into the next body.** The next CTE body applies `level <= maxDepth and not mark` in its own
  `where` before its windows and aggregates, so a window never ranks a row past `maxDepth` or on a cycle.
- **Checks stay in the top statement.** The depth, cycle and duplicate-key checks (R-SRC-08, R-SRC-15) are scalar
  sub-selects over the inner recursive CTE returned on `RecursiveHandle` and placed in the top statement of every
  statement kind. R-SRC-14's "no row, no check" applies: `list`, `page` and every other row-returning statement whose
  outer or intermediate `having` drops every row returns empty with no check; a statement that always returns a row (an
  ungrouped `count`) still raises, because its checks read the inner CTE.
- **Key predicates stay in the top statement.** `byKeys`' `IN`, the keyset cursor, `primaryKeyFirst`'s step 2 and
  `one(q, key)` apply only to the top statement, never inside a CTE body with a window or aggregate, so ranks and
  counts are computed over the full source.
- **A chain under a join.** A joined source's chain (R-SRC-21) registers on the top statement the same way, innermost
  first, and the join reads its outermost level. A walk inside the chain keeps the next-body filter above; a joined
  source that is itself the walk is filtered in the join's `on` instead (R-SRC-22). Its checks stay in the top
  statement either way.

**R-SRC-19** *(D-150)* A correlated column renders as a scalar sub-query in every position: select, where and
order. There is no join lowering and no `VendorProfile` fact for choosing a different rendering. Index the
sub-select's correlated columns: without an index, each outer row may scan the inner table. RFC 0015 §6 records
indexed and unindexed costs; the Subqueries and expressions page, §Correlated columns, documents the cost table
and index advice.

**R-SRC-20** *(D-154, D-162)* **Subtypes in a source.** A source over a polymorphic root may declare treated and
`@Subtype` fields, and filter by a treated column, rendered in its CTE body (`vendor/40` R-VND-26 `SOURCE_BODY`):

- **The body selects the root id.** An ungrouped body over an entity root with a treated node keeps every root row
  only while it reads the root untreated (`api/10` R-COL-35). When none of its fields reads the untreated root id, it
  selects it last as the hidden `mq_0id`, which no outer column, `fields()`, mapper or `Rows` reads. In a combined
  source every branch selects it when one needs it, so the branches keep one arity; a `union`, `intersect` or `except`
  branch that would need it is `MQ4016`, and `unionAll` is unaffected. A combination that needs it is `MQ4016` while
  any of its operations, nested ones included, is a `union`, `intersect` or `except`, whose compared rows the anchor
  would change. A grouped, recursive or source-over-source branch can't select it, so a combination that needs it
  with such a branch is `MQ4016` before any statement, as is one whose branches' root ids differ in Java type. A body
  or branch with an `@IdClass` or `@EmbeddedId` root is `MQ4016`, as a content statement is. Only a branch's own
  treated nodes need the anchor (D-399): one in a source the branch reads is anchored in that source's body, and a
  branch that is itself a combination is judged by its plain branches. So a `union`, `intersect` or `except` over them
  runs when no plain branch needs the anchor.
- **No group or aggregate over a treated field.** A grouped source's sites are `GROUPED`: a treated group key, an
  aggregate argument and a window function's argument over a treated node are `MQ4016` before any statement. A
  recursive body and a body over another source are unanchored. A `@Subtype` field in a body over a `JOINED` root
  without a discriminator column is `MQ4016`: the provider reads the root's class on every row there.
- **A union of subtype models.** Any entity of the hierarchy may root a branch; R-SRC-05 and R-SRC-06 are unchanged.
  `(kind, id)` is unique by `@Discriminator`; without one, a union of two subtype roots is non-unique (R-SRC-09), even
  where their ids can't collide. Branches rooted at a subtype and its own subtype read a row of the latter twice under
  `unionAll`, with two `kind` values, so the keys stay unique.
- **Which form to use.** A base model reads one polymorphic statement, with NULL in fields that don't apply; a union
  maps each subtype's own attributes into one shape, one table read per branch.

## 9. Joining a source to an entity-rooted query

**R-SRC-21** *(D-185, D-187, D-218; `@Incubating`)* **A unique source, on its full key.** A query rooted at an entity
joins a source with `ModelQuery.Builder#joinSource(SourceJoin<M, S>, SourceQuery<S>)` (RFC 0020 A.1, A.2). `@JoinSource`
and `@SourceColumn` (`processor/30` R-PROC-44) generate a `query(...)` that takes each joined source; this rule is the
runtime API they generate against.

- **`SourceJoin`.** `SourceJoin<M, S>` (`core`) is immutable (INV-9): a name, the source model, a `JoinKind` (`LEFT`,
  or `INNER` to keep only the outer rows a source row matches; no other kind) and the key pairs
  `SourceJoin.on(outer column, source key field)`. `join.root()` is a table field of the *joined source* kind, keyed
  by the join's name and source model, so two joins of one source model stay apart; it resolves to that join in the
  statement's `JoinContext`. `ColumnField.over(model, join.root(), field)` reads a joined column by its `mq_<property>`
  name (R-SRC-12), so filters, orders and `Row.get` treat it as any column. A joined column is nullable under `LEFT`;
  a keyset over one follows the nullable-key rules of R-COL-12 and R-PAG-* unchanged. Every builder copy carries the
  bindings, as it carries a source.
- **The full key, once.** The pairs name every key field of the source once (R-SRC-02), so the join adds at most one
  row per outer row: the outer key, cursors, counts and export pages keep R-PAG-*'s guarantees.
- **What an outer column reads** *(D-218)*. Each pair's outer column reads the root or a to-one path from it, or a
  column-anchored entity join the query binds (R-SRC-25) and its to-one paths; pairs may span several of them. A
  to-many segment on the way is refused, `MQ1910` at first resolution (D-219): it would repeat each outer row, and
  below an entity join it is `MQ1911` where the path resolves (R-SRC-23).
  Binding order doesn't matter: such a source is created after every column-anchored entity join (R-SRC-24). It is
  never anchored on another joined source's columns, nor on a source-anchored entity join.
  An outer column reads no treated node, the root or a to-one on its path: it is `MQ1910` when the query is built,
  since it reads NULL on other subtypes (D-379). A generated join can be anchored there only when its nested model
  sits below a treated or downcast `@Join`, which the processor refuses (`MQ3044`, `processor/30` R-PROC-44, D-399).
- **A treated body.** A joined source's body has the treat sites a root source's has (R-SRC-20), checked for the
  content and the count before any statement, whatever the outer query reads: a treated group key or aggregate is
  `MQ4016`. The outer statement keeps its own anchor rule (`api/10` R-COL-35), and every statement of the call goes to
  the preflight (`vendor/40` R-VND-26, D-399).
- **A unique source.** The join is allowed exactly when `SourceQuery#unique()` holds (R-SRC-09, R-SRC-13): a plain or
  grouped source, a `tree(...)` source, an ungrouped source over a tree and a grouped source over any walk. A set
  operation R-SRC-09 treats as non-unique, a plain `recursive(...)` source and an ungrouped source over one are not
  joined, since a node reached by two paths would repeat its outer row in content, count and offset pages with no
  check to see it.
- **One walk per statement.** A statement reads one walk's checks (R-SRC-22), so a query whose joined chains walk more
  than once, a combined source's branches counted, is refused.
- **`MQ1910`** when the query is built, before any statement: a partial key, an extra pair or a key field paired
  twice; a non-unique source, whose message names `tree(...)` when it recurses; a join bound twice, by name; a source
  of another model bound through a raw type; a second walk; a hand-written `on(column, key)` pair whose source key
  field has a converter or whose outer column and key differ in boxed attribute type (a converted outer column, `Long`
  against `Integer`; `int` against `Integer` is the same type), since the join compares database values (D-191, as the
  processor's `MQ3044`); a hand-written or generated pair whose two columns do not store their values alike
  (`api/10` R-COL-14); an outer column reading an entity join the query does not bind (not the run-time `MQ1003`),
  one anchored on a joined source, another joined source's columns, or, for an `INNER` source, a `LEFT` entity join
  (directly or through a to-one path below it), which would drop every outer row that join misses (D-218).
  `joinSource` on a query rooted at a source is `MQ1905`:
  joining a source to a source-rooted model is not supported, and `MQ3035` (a `@Join` on such a model) is unchanged.
  A `join.root()` passed as the root of `ModelQuery.builder` or `SourceQuery.builder` is `MQ1203`. A query that joins
  a source, `INNER` or `LEFT`, is no returning query: `MQ1809` before any statement (`api/14` R-WRT-48). A fetch plan
  may key a child or an enricher by a joined column, which R-FCH-02's to-many check passes, since it is read through
  no join. A column over the root of a join the query does not bind is `MQ1003`, raised at first resolution; the
  generated `query(...)` takes every joined source, so only hand-written code reaches it.
- **`MQ1912`** at statement build, before any SQL: an `INNER` source whose outer column reads through a
  `joinFilter(...)` join (R-COL-39), root-anchored or entity-anchored, since the filter would blank the anchor and the
  `INNER` join would drop the row instead of reading the source as absent (D-195 extended, D-218); declare it `LEFT`.
- **`Agg.count` over a joined source.** Over a `LEFT` join it renders `count(x.mq_<first key field>)`, so an outer row
  the source does not match counts `0`; over an `INNER` join it is the row count where R-AGG-19's eligibility holds,
  an `INNER` join reached through a `LEFT` one excluded (R-AGG-19). A filtered count uses `1` when eligible, else the
  key, under its filter and wraps the count in `coalesce(<count>, 0)` (R-AGG-17).

**R-SRC-22** *(D-185, D-187)* **Rendering.** The engine builds the joined source's body as R-SRC-12 does, registers it
(and its chain, R-SRC-18) on the top statement with `SourceRenderer#register` or `#registerRecursive`, and joins it
with `SourceRenderer#join(outer, handle, type, on)` (`@Incubating`, default `MQ4014`): `core` builds the key predicate
over standard Criteria and the provider applies it to the join it creates, since the type a provider joins a CTE with
need not be a `Join` (RFC 0020 A.3, A.5). `model-query-hibernate` joins through `JpaFrom#join(JpaCteCriteria,
SqmJoinType)` on both lines, looked up by reflection; a line without it, or without `on(Predicate...)` on the join it
returns, refuses a joined source with `MQ4014` and still renders every other source.

- **Every statement.** The join is on every statement of R-SRC-12's list, even a `LEFT` join no filter reads, and on
  the root-id count of a query with a treated path and a `through` child load (R-SRC-15). Each statement binds the
  body's parameters once (`api/12` R-FLT-08, D-179).
- **Count over groups.** A grouped query that joins a source counts its groups client-side on every provider, since
  Hibernate's `createCountQuery()` loses the joined CTE on 6.6 and on 7.4 with H2 (`engine/20` R-EXE-03, D-192).
- **Inlining.** Hibernate inlines a joined non-recursive CTE as a derived table on H2, which evaluates it once per
  outer row; an index on the join key keeps that usable on a test database. A recursive CTE is never inlined: H2, too,
  receives a joined walk's `with recursive`.
- **A joined walk.** When the joined source is itself a walk, its filter `level <= maxDepth and not mark` goes into
  the join's `on`, which is the same as joining the filtered walk (with an `INNER` join the outer rows past `maxDepth` are
  dropped, and if that drops every row the result is empty and its checks are not read, as with a source root over no
  rows; the count statement still reads them): a `LEFT` join keeps an outer row whose node is past
  the limit, marked or never reached, with NULL columns, where the outer `where` would drop it. A walk inside the
  joined chain is filtered in the next body (R-SRC-18). The walk's depth, cycle and, for a tree, duplicate-key checks
  are uncorrelated sub-selects over the whole walk in the top statement's selection, read by the one check site in
  R-SRC-14's order; the message names the join (`join 'nodes' of FolderNode`). An outer row is checked whether or not
  the walk reached it; only an empty result is not (R-SRC-14).
- **Locks, children, writes.** A lock is `MQ1903` (R-SRC-11); a `@Child` whose child model joins a source is `MQ3039`
  (R-PROC-44); `ModelUpdate`, `ModelDelete`, `InsertColumns` and `ModelInsert.select` take no source.

**R-SRC-23** *(D-193, `@Incubating`)* **Entity joins off joined sources.** An immutable `EntityJoin<M, E>`
binds an entity's full id or a unique non-id key to fields of one registered joined source.
For id pairs, `EntityJoin.of(...)` takes a unique name,
the entity class, `annotations.JoinKind` (`LEFT` by default, or `INNER`) and immutable `EntityJoin.on(ColumnField<M, ?, ?> anchor, String idAttribute)`
pairs (the id attribute stays a `String`; the former key type parameter is gone, D-196); `Builder#joinEntity` registers it. Its `root()` is a joined-entity `TableField`, keyed by the name, safe to
share as a `static final` definition (INV-9). Columns read its basic attributes or to-one paths. A LEFT join keeps
an outer row when the source or entity is unmatched and yields null joined values; INNER drops either unmatched
row. Separate names joining the same entity remain separate. Inspection includes each entity join and its kind,
anchor and pairs, and each join filter in force (R-COL-39). For a key join it shows evidence (`DECLARED` with its
discovered origin, or `ASSERTED`) and validation separately, for example `DECLARED, TRUST (unguarded)`. Inspection
of a hand-written `DECLARED` join indicates that its origin is resolved per persistence factory.

Id pairs cover every basic id attribute exactly once, including all attributes of an `@IdClass` or the flattened
basic attributes of an `@EmbeddedId`. A pair's unconverted source attribute type equals the id attribute's type
after boxing (`int` and `Integer` agree, D-191), and the two store their values alike (`api/10` R-COL-14).
Association ids and to-many paths below a joined entity are refused.
`MQ1911` is raised at build, without a metamodel, for a converted anchor, a pair not stored alike, pairs spanning two
joined sources, an unbound source or a name registered twice (including a source join's name). At first resolution,
before any statement, it refuses partial or extra id pairs, repeated or non-id attributes, association id attributes,
boxed-type mismatches and to-many paths, and an entity class the render options' metamodel rejects as unmapped (without
a metamodel, the renderer or provider decides: Hibernate may throw its own `IllegalArgumentException`, and a joined
`From` whose model is no `EntityType` is `MQ4014`). A column over an entity join the query does not bind, or a named
source or entity-join column under a join plan (R-FCH-07, AC-FCH-05), is `MQ1003`; `MQ1910` stays the source-binding
code. A to-one column below an entity join resolves by its model field name, as the root's does. A cursor's identity
path for an entity-join column is `entity(<join>).<attr...>` (R-PAG-19, D-196). R-PROC-46 covers the processor forms and
`MQ3046`.

`Agg.count` over an INNER joined entity, its id column or an INNER to-one join below it renders the row count
`count(*)` when its attached root is eligible (R-AGG-19, D-199), for source and column anchors alike, including
composite and embedded ids. A LEFT join, plain or filtered, stops eligibility and counts the first basic id
attribute; an unmatched or filter-blanked row counts 0. Filtered counts use `1` under the condition when eligible,
else that identity, wrapped in `coalesce(<count>, 0)` so empty input returns 0 on both Hibernate lines.
`firstBy` may read a joined-entity column and returns one value per group. Nullable joined order keys follow the
existing keyset rules, including `nullsLast`.

**R-SRC-24** *(D-193, D-218, `@Incubating`)* **Entity-join rendering.** On every statement R-SRC-22 names, the engine
creates each entity join immediately after its anchor source join, including joins no selected column reads.
The provider attaches it to the statement's ROOT, never to the CTE join. Content, count, both primary-key-first
steps, keyset pages, `byKeys`, both `one` calls, every export page, streams, fetch-parent reads and through-child
loads all retain it. An INNER entity join therefore filters rows in content and totals alike. A grouped query
that joins a source and an entity takes D-192's client-side group count, with no warning; R-SRC-25 covers a
column-anchored join.

- **Three phases** *(D-218)*. Each statement creates its joins in three phases, each in registration order: (1) the
  joined sources read only through the root and its to-one paths, each followed by the entity joins anchored on it;
  (2) the column-anchored entity joins (R-SRC-25); (3) the joined sources whose outer column reads a column-anchored
  entity join (R-SRC-21), each followed by its own source-anchored entity joins. A query without phase-3 sources
  renders as before D-218. A phase-3 source's CTE join attaches to the statement's root, as entity joins do, so in a
  `through` child statement (R-SRC-15) it renders after the path's joins and the entity join it reads, never under
  the path's last join; the row count of R-AGG-19 follows it from that root. A statement walks once (R-SRC-21) over
  all three phases.

`EntityJoinRenderer`, exposed by `ProviderSupport#entityJoins()` (R-VND-32), receives the root, entity, join kind
and engine predicate factory. The engine builds the full predicate with standard Criteria, including id or key
pair equalities, the target-side join filter and the `when` term when present. The provider calls `on` exactly once
per join. Hibernate resolves `JpaFrom#join(Class, SqmJoinType)` for each supported line
and looks up `on` once per join: Hibernate 6.6 ANDs repeated calls while 7.4 replaces the earlier predicate.
A missing hook, or one unable to attach to the root, is `MQ4014` before any statement, after vendor `MQ4015` and
the `SourceRenderer` `MQ4014`. `PortabilityCheck` reports the refusal separately for every declared target. A
renderer that does not call `on` exactly once, returns a join other than the one it passed to `on` or returns one with
no `ON` is also `MQ4014` naming the renderer class (R-VND-32, AC-VND-22).
`EntityJoinRenderer#keyGuardBinds(Subquery<Long>)` is an `@Incubating` default SPI method that counts SQL parameter
occurrences in a match-count guard, including provider-created parameters. The default returns an empty result.
A repeated guard with a target-side filter or a `when` term requires this count and is refused with `MQ4014`
if the renderer cannot supply it (R-SRC-27).
`EntityJoinRenderer#keyGuardPaddingBinds(CriteriaQuery<?>)` returns an `OptionalInt` bound on the extra bind slots
added by provider padding to a row-guarded or statement-checked read. The default is empty. An empty bound raises
`MQ4014` before the checked SQL and is reported by `PortabilityCheck`. Hibernate reports zero when padding is disabled
(R-SRC-27, D-281).
Lock `MQ1903`, child-model `MQ3039` and the source-query write restrictions remain unchanged.

**R-SRC-25** *(D-197, D-215, D-218, `@Incubating`)* **Entity joins anchored on outer columns.** An `EntityJoin` whose
pairs read columns of the root, of a column-anchored entity join bound before it, or of a to-one path from either
(R-COL-25), joins with no joined source. Both `EntityJoin.on(anchor, idAttribute)` and
`EntityJoin.onKey(anchor, attribute)` take such a column, and `Builder#joinEntity` registers the join with no
`SourceQuery`. With id pairs the join adds at most one row per outer row, by R-SRC-23. Key pairs follow R-SRC-26.
All pairs of one join read one joined source, or all read the root, earlier entity joins and their to-one paths;
pairs may span several of them.

- **Anchor rule.** `MQ1911` at build, without a metamodel: pairs mixing a joined source's columns with the root's, an
  anchor over a treated node (R-COL-35), over a source, an `Outer` lift, a converted anchor, an anchor that does not
  store its values as the attribute it equals does (`api/10` R-COL-14), and any entity join on a query rooted at a
  source.
- **Chains** *(D-215)*. An anchor, or the `when` column, may read another entity join or a to-one path below it when
  that join is column-anchored and bound before this one: joins are created in registration order, so its table
  precedes this join's `ON`. `MQ1911` at build, naming both joins: an anchor reading a join bound after this one or not
  bound at all (never the run-time `MQ1003`), its own root, or a join anchored on a joined source (source-anchored
  chains stay refused; such a join's `when` column reading any entity join is `MQ1911` at `when`); and an `INNER` join
  reading a `LEFT` one, which would drop every outer row the `LEFT` join misses (declare it `LEFT`, as RFC 0024 Part A
  rule 4). `LEFT` on `INNER` and `INNER` on `INNER` are allowed, at any depth. At first resolution, before
  any statement: target checks in R-SRC-23 and R-SRC-26, an anchor through a to-many path, and an anchor that
  reads a to-one by its id (R-COL-29; anchor on the foreign key's basic column instead).
- **The static `when` term.** `EntityJoin#when(column, value)` returns a copy of the join whose one `ON` also ANDs
  `column = value`, for a polymorphic reference whose ids collide across tables. The value is a definition constant
  (INV-9), bound as a statement parameter, through the operand binder under inline value handling. Its column follows
  the anchor rule above on every entity join, a source-anchored one included: the root or a to-one path from it,
  unconverted, or on a column-anchored join an earlier entity join (Chains). A second `when`, or a value that is null,
  not of the column's boxed attribute type, or of a type R-COL-18 does not bind (an enum, `Optional`, a collection, an
  array, `Date`, `Calendar`, an entity), is `MQ1911`.
- **Rendering.** On every statement R-SRC-24 names, after the joined sources and their entity joins, the engine
  creates each column-anchored join in registration order (R-SRC-24 phase 2); the joined sources anchored on one
  follow in phase 3 (D-218). Each anchor's and the `when` column's own to-one joins
  resolve first, so the `ON` reads only tables before it, a chained join's earlier entity join included; a `count`
  keeps every join of a chain. Hibernate may read a to-one path's id as the foreign key and
  leave that path's join out. The join goes through `EntityJoinRenderer` as R-SRC-24 says (`MQ4014` unchanged).
- **Join kind and filters.** Under `LEFT` an orphan anchor reads NULL columns and keeps the row. `INNER` drops
  unmatched rows, including rows whose anchor is NULL because its own `LEFT` path was unmatched, in content and
  totals. An `INNER` join whose anchor or `when` column reads through a `joinFilter` join (R-COL-39) is `MQ1912` at
  statement build (D-195 extended); declare it `LEFT`. The message names the filtered join (`join 'referrer' (LEFT)`,
  `joined entity 'c'`), never its internal key. A `joinFilter` on the first join of a chain renders in that join's
  `ON`, and the joins after it miss where it blanks their anchor.
- **No CTE gate.** `MQ4015` for an entity join on a vendor without `SourceFeature.CTE` applies only to a query that
  joins a source; a column-anchored join renders on `OTHER`.
- **Count over groups.** A grouped query with column-anchored entity joins and no joined source counts its groups
  through `ProviderSupport#countQuery`'s copy, which keeps the join (spike B.3); one that joins a source stays
  client-side (D-192).
- **Locks.** A locked read of a query with an entity join is `MQ2211` before any statement (R-EXE-14): the provider
  reports the entity join as a join of the statement.
- **Children.** Keyed, `through` and correlated children load column-anchored entity joins (D-366).
  A `through` statement reads anchors on the path's last join (D-358).
- **Writes.** Columns over an entity join are read-only, as columns over a `@Join` path are:
  `ModelUpdate`'s `set` on one is `MQ1604` (a column of another entity type does not compile, R-WRT-06);
  `InsertColumns#add` on one is `MQ1801`; a `ModelUpdate` or `ModelDelete` `where` reading one is `MQ1003` at
  statement build, since a write binds no entity join; `persist` returning a model of a query with `joinEntity(...)`
  is `MQ1809`.

**R-SRC-26** *(D-275, `@Incubating`)* **Unique non-id keys of joined entities.** Each key pair names a distinct
basic attribute, including a basic path through embeddables. Paths rooted at an id and paths through associations
are refused. The anchor has no model converter and the same boxed type as the attribute, and the two store their
values alike (`api/10` R-COL-14), so a target attribute with a `@Convert` needs an anchor attribute with the same
one. Equality uses the database value. A checked, declared join's pairs cover exactly one unique key,
irrespective of pair order. A trusted join follows R-SRC-28. SQL equality never matches a null key or anchor.
A `LEFT` preserves the unmatched outer row and returns null joined columns. An `INNER` drops the row.

- `@JoinEntity.On(attribute = "...")` leaves `id` empty. A join cannot mix id and key pairs. In hand-written
  definitions, `EntityJoin.onKey(anchor, attribute)` returns a `KeyOn<M>` for
  `EntityJoin.ofKey(name, entity, kind, uniqueness, validation, pairs)`. `EntityJoin.of` takes only id pairs.
- Every key join supplies `KeyJoinValidation.CHECK` or `TRUST` explicitly. The annotation member is an array
  with an empty default and a key join requires exactly one entry. Spelling either `uniqueness` or
  `keyValidation` on an id join is `MQ3046`, as is missing or multiple validation on a key join. The factory
  reports missing validation as `MQ1911`. Key matching on the actual mapping occurs at first resolution, before
  any statement. `MQ1911` covers invalid attributes, repeated, partial, extra or unknown key pairs and incompatible
  types. The processor uses `MQ3046` for invalid annotation forms (R-PROC-46).
- A present provider answer, including an empty list, is authoritative (R-VND-33). It can recognise natural ids and
  constraints or unique indexes whose columns the provider names implicitly or maps through XML. An association
  natural id is not a basic key.
- When the provider cannot answer, reflection recognises `@Column(unique = true)`, honouring
  `@AttributeOverride`. A basic alias with the same explicit column name on the same effective table can use
  that column's uniqueness. Reflection matches unique constraints and indexes on each effective `@Table`
  to explicit `@Column(name)` values. Quoted column and table identifiers match other quoted identifiers
  case-sensitively. Unquoted identifiers match case-insensitively. Under `JOINED`, each ancestor's declarations
  apply to the attributes on its table. Each basic alias can cover its physical column on its own.
  An implicit column name supplies no evidence under reflection.
- A non-leaf `TABLE_PER_CLASS` target cannot prove a declared key by uniqueness on each table. First resolution
  checks leaf status against the effective provider mapping or, for the portable fallback, the metamodel.
  A `@Table` on a `SINGLE_TABLE` subclass cannot supply evidence. A refusal names the reason.
- Generated joins record the origin found by the processor through the `@EngineFacing` overload of `EntityJoin.ofKey`.
  That overload refuses `Origin.ASSERTED` with `MQ1911` for both `CHECK` and `TRUST`. Use the application overload
  with `Uniqueness.ASSERTED` to assert a key. Re-rooting a compiled model's join preserves the recorded origin and
  mutability. When the provider cannot answer at runtime, resolution accepts the recorded origin subject to the
  leaf-status check. For a checked, declared join, a provider answer that omits the key raises `MQ1911` and reports
  the two views, even when the processor recorded a key. A hand-written declared join looks up its key at first
  resolution.
- `Uniqueness.DECLARED` is the annotation default. With `CHECK`, `Uniqueness.ASSERTED` waives key discovery.
  Both uniqueness values retain the requirements for the pairs and anchor. Inspection records the chosen
  uniqueness value and any origin.

**R-SRC-27** *(D-275, D-276, D-277, D-278, D-279, `@Incubating`)* **Key-join validation.** With
`KeyJoinValidation.CHECK`, bounded flat read statements without an inline total carry a hidden correlated count
per checked key join. These include bounded `list` and `stream`, offset and keyset page content, `first`, both
forms of `one`, `byKeys`, both primary-key-first page steps, and plain and through fetch-plan child loads. The
row step of a primary-key-first page carries the guard even when the key step has an inline total. The count uses
the key pairs, target-side `joinFilter` and `when` term of the join's `ON`. Before mapping or deduplication, the
executor checks each count, including on lookahead rows. A count greater than one raises `MQ2213` naming the join,
the anchor values and the model key where declared (R-PAG-26).

The guard's hidden aliases are allocated against the final projection, including customizer selections. On a
`DISTINCT` projection, hidden guard values are constant on valid rows and carry diagnostics on
violations. Each SQL occurrence of a guard parameter counts toward the bind limit, including repeated filter
binds. The guard's statement budget includes an upper bound for provider IN-list padding on each filter occurrence,
including the join's `ON`. Page preflight and primary-key-first step-2 sizing use that budget. If the statement
exceeds the limit, `MQ1307` refuses it before SQL (R-FLT-09, R-PAG-07).

Each count, separate or inline page total, unbounded list or stream, grouped read (including `Agg.*`, `firstBy`
and grouped child loads), and every export statement carries one statement flag per `CHECK` join. A one-row
source compares `count(distinct key)` with `count(key)` for a single key column, or uses `exists` over non-NULL
target tuples grouped by the composite key and having `count(*) > 1`. Both forms apply the target-side
`joinFilter`. The statement check reads only the target, so a duplicate can raise even when no anchor reaches it
or every anchor's `when` is false. The flag and payload share one SQL statement: the one-row check source
left-joins the payload, with paging bounds inside it and a presence marker that distinguishes an empty payload
from a row whose selections are all NULL. Hibernate puts source-backed payloads in a top-level CTE and preserves
the generated CTE keys. Subtype restrictions declared on the read apply to its payload query spec during treat
preflight. Hidden aliases account for customizer selections and inline totals. The executor reads
the flag before mapping, deduplication or delivery and raises `MQ2213`
naming the join and the key attributes if it is set. A missing provider rendering is `MQ4014` and an unsupported
vendor is `MQ4015`, before SQL and reported by `PortabilityCheck`. A Hibernate whose members used to build the
statement moved is a missing rendering. Grouped child preflight uses the child load's key
parameter mode before the parent statement. Export preflights its statement shapes before the first page
(R-PAG-26). `KeyJoinValidation.TRUST` renders the key `ON` without either check.

The catalog proof renders the same SQL as `TRUST` for a proved key (R-VND-34, D-276). The first checked read
inside a transaction probes once per factory, entity and set of mapped key attributes, on that read's connection
under a savepoint and outside any lock. Structural paging refusals precede the probe (R-PAG-13). Both positive
and negative answers are cached for the factory's lifetime, so a cached answer adds no JDBC call. A failed probe
caches a negative answer and logs once for the key.
A probe that did not run, where the provider could open no savepoint (an autocommit connection, say), keeps the check
for that read and caches nothing, so a later read probes again. An unmapped key and a missing catalog target are
answers, and are cached.
Reads outside a transaction keep the check and cache nothing. A reference switch keeps the unproven checks.

**`CHECK` contracts.** The caller ensures the following, with no introspection:

- Each anchor and its paired target key column compare with the same type and collation, with no read transform.
  An index unique only under the target's collation can pass the proof and statement check. A bounded row guard
  compares as the join's `ON` does and raises for a duplicate it reaches.
- The proof follows the relation resolved at first use. An unqualified mapping uses the connection's PostgreSQL
  `search_path` or MySQL default schema at that point. A later resolution of the same mapping reuses that answer.
  A schema-qualified mapping resolves against its named schema.
- The relation retains its enforcing index for the factory's lifetime.

**R-SRC-28** *(D-275, D-277, `@Incubating`)* **Trusted key joins.** `KeyJoinValidation.TRUST` accepts either
uniqueness value. Resolution looks up the key and records its origin when known. Missing evidence is allowed.
The rules for valid pairs and anchors still apply (R-SRC-26, R-PROC-46). A statement with only trusted key joins
has the SQL shape of an id join, apart from the paired columns. A mixed statement checks only its `CHECK` joins.
Duplicate trusted keys can duplicate or skip rows.

- **Warning and inspection.** First resolution logs one `WARN` per join definition instance, including when the
  instance is reused across factories. The warning names the model, join and key attributes and says
  “a duplicate key duplicates or skips rows; no key check”. Inspection shows uniqueness and validation separately,
  for example `DECLARED, TRUST (unguarded)`.
- **First-use audit.** `ModelQueryConfig#trustedKeyAudit(TrustedKeyAudit)` defaults to `NONE`. `FIRST_USE`
  scans each trusted join before a model statement carrying it, after any statement-check support preflight.
  It groups the target by the paired attributes, excluding rows with any null key part, and fetches at most one
  group with a count above one. It scans the whole target first, without the `joinFilter` and even when the join has
  a `when`. A clean answer holds under every filter, so it is one scan per persistence factory and join definition
  instance whatever values the reads bind. Only when the whole target has a duplicate does a filtered read scan again,
  with its own effective bound target-side `joinFilter` and the join's comparison; a duplicate its filter leaves out
  does not fail it, and a read without a filter fails on the first answer (D-389).
  Filtered answers are cached per effective filter, 64 per factory and join definition; the least recently used goes
  first and is scanned again when next read (D-400). The cache holds the join definition weakly and expunges collected
  definitions as the cache is accessed. A later request may scan again if a cached signature's opaque filter operand
  has been collected. A failed scan of either kind leaves its answer open for retry. A duplicate raises `MQ2213`
  naming the join, key attributes and duplicate tuple, including on later reads using the cached result. Later writes
  can invalidate a clean result, also for a filter first used after them.
- **Transaction visibility.** The scan uses its own entity manager. With resource-local transactions it reads
  committed data outside the caller's transaction. Under JTA it joins the caller's global transaction and can
  see the caller's changes. Each scan takes one extra connection for one statement and adds no `jakarta.transaction`
  dependency.
- **Integrations.** Spring binds `modelquery.entity-joins.trusted-key-audit` (R-SPR-08). The portability dry run
  retains the setting and answers scans as clean through the internal `jpa.vendor.TrustedKeyScans.offline` seam.
  It executes no audit statement, creates no cache entry and reaches the call's own statement (R-INS-11).

## 10. Acceptance criteria

| ID | Criterion |
|---|---|
| AC-SRC-01 | A plain source model reads the rows its hand-written SQL reads, on every Tier-1 vendor and both Hibernate lines (R-SRC-01). |
| AC-SRC-02 | A grouped source model with a `where` and a `having` builds the CTE its hand-written SQL builds, pinned as an SQL snapshot per vendor (R-SRC-01). |
| AC-SRC-03 | A keyset export over a grouped source visits every group exactly once (R-SRC-02, INV-4). |
| AC-SRC-04 | A source whose `where` crosses a to-many join is `MQ1906`, and the `Filters.exists` form of the same predicate returns the rows the hand-written SQL returns (R-SRC-03). |
| AC-SRC-05 | All windows match hand-written SQL on Tier 1 and both lines, with vendor snapshots (R-SRC-04). |
| AC-SRC-06 | A top-N source paged by keyset and by primary-key-first over tied timestamps loses and repeats no row (R-SRC-04). |
| AC-SRC-07 | Set SQL per vendor, NULL matches, counts, nesting and feature refusal (R-SRC-05, R-SRC-06). |
| AC-SRC-08 | A discriminated feed is exported by keyset without a repeated key (R-SRC-05). |
| AC-SRC-09 | An "owned `union` shared" list read from one branch model is paged by keyset (R-SRC-06). |
| AC-SRC-10 | Offset pages over a non-unique `unionAll` with duplicate keys and tied order values lose no row (R-SRC-09). |
| AC-SRC-11 | Each `MQ1901` and `MQ2212` refusal is raised before any statement (R-SRC-09). |
| AC-SRC-12 | A tree read by a recursive source is pinned as an SQL snapshot and returns every node, as does its count (M25.5; R-SRC-07). |
| AC-SRC-13 | A tree deeper than `maxDepth` is `MQ2701` and a cyclic graph is `MQ2702`, on the content query, on the count and on a count over the source's groups — which counts client-side, keeps the check columns and logs no R-EXE-03 warning — with no marked row in the result (M25.5, the grouped count M26.1; R-SRC-08). |
| AC-SRC-14 | Every vendor serves `maxDepth` 998, and MySQL refuses 999 with `MQ4015` before any statement (M25.5; R-SRC-08). |
| AC-SRC-15 | Content, count and both primary-key-first steps of one source are registered on every statement (R-SRC-12). |
| AC-SRC-16 | `MQ4014` and `MQ4015` are reported per declared target without a database (R-SRC-11). |
| AC-SRC-17 | A tree exported by keyset and offset, paged by keyset and primary-key-first, read by `byKeys` and `one(q, key)`, and given a fetch-plan child returns every node exactly once; the check is pinned as an SQL snapshot per Tier-1 vendor and both Hibernate lines (R-SRC-13, R-SRC-15). |
| AC-SRC-18 | Overlapping seeds and a link-table diamond raise `MQ2703` on every R-SRC-15 statement kind: content, count, count over groups, `one(q, key)`, each `byKeys` chunk, keyset page, both primary-key-first steps, deep offset page, offset and keyset export pages, and fetch-plan parent read. It names the model and first column of the smallest duplicated key, precedes keyset's `MQ2202` or `MQ2205` and `byKeys`'s `MQ2005` or `MQ2003`, and is checked again on later chunks and primary-key-first step 2 after a concurrent break; a cycle stays `MQ2702` (R-SRC-14, R-SRC-15). `one(query)` is covered by AC-SRC-22; the `recursive(...)` count-over-groups depth and cycle checks are AC-SRC-13. |
| AC-SRC-19 | A duplicate made between two export pages on a second connection at READ COMMITTED is `MQ2703` on the next offset or keyset page, before any repeated-row `MQ2205`; pages already delivered stay delivered. At REPEATABLE READ the export visits every node once. H2 before 2.3 refuses the checked tree with `MQ4019` before SQL (R-SRC-15, D-303). |
| AC-SRC-20 | Offset `page` over a tree orders by the definition's order plus the key only, pinned as an SQL snapshot per vendor and both Hibernate lines. A plain `recursive(...)` source keeps `MQ1901`, `MQ2212` and the every-column tie-breakers; the messages name `tree(...)`. `MQ1902` for a `@Depth` model built without a step names `recursive(...)` and `tree(...)` (R-SRC-09, R-SRC-13). |
| AC-SRC-21 | Composite node keys follow the version checks below (R-SRC-07/11/14, R-VND-21, D-303). |
| AC-SRC-22 | `one(query)` and `one(q, key)` over a tree that reaches a node twice raise `MQ2703` before the single-row `MQ2003` check (R-SRC-14, R-SRC-15). |
| AC-SRC-23 | Over a tree that reaches a node twice, an outer filter matching no row gives an empty `list`, `MQ2703` from `page`'s count, and an empty count-free page. A count over groups matching no group returns `0`; one matching a group is `MQ2703` (R-SRC-14, R-SRC-15). |
| AC-SRC-24 | A `SourceRenderer` returning a `RecursiveCte` without a duplicate check for a tree source is `MQ4014` before any statement, and `PortabilityCheck` reports the no-check reason per declared target with no database. The same renderer still serves `recursive(...)`; a renderer returning a duplicate check for `recursive(...)` leaves its SQL snapshot unchanged (M26.2; R-SRC-14). |
| AC-SRC-25 | In `model-query-jpa`, `getResultList`, `getSingleResult` and `getResultStream` on a `Tuple` query are called only from methods named `rows`, `single` or `resultStream` — the check-site overloads — so no `Tuple` row reaches a caller before its source's checks are read (an ArchUnit rule, M26.1; R-SRC-08). The rule is stated **by method**, the RFC's fallback, because ArchUnit sees a call's erased target types and not the statement's `Tuple` element; the other half of that fallback, no untyped read of a `BuiltQuery`'s statement, is the compiler's: the executor's reads without a `BuiltQuery` take entity or `Long` queries, typed value and map child definitions, or a `TrustedKey` for the audit. A model payload still requires its `BuiltQuery`. `resultStream` reads the first row before it returns the stream, so a body's `count()` cannot skip it. |
| AC-SRC-26 | A source over a plain source compiles; its generated factory requires the correctly typed inner source, carries it through immutable builder copies, and rejects missing or wrong inner definitions with `MQ1907` (R-SRC-16, R-GEN-39). |
| AC-SRC-27 | A source over a grouped source compiles and its generated `source(inner)` builds; a grouped source over a source passes its group keys and inner to the builder (R-SRC-16, R-GEN-39). |
| AC-SRC-28 | A source over a union shape compiles and builds with the combined source or a branch of that shape; inner validation compares the shape rather than the branch model (R-SRC-16). |
| AC-SRC-29 | A source over a recursive walk compiles and builds; an ungrouped definition inherits non-uniqueness and refuses keyset and primary-key-first with `MQ1901`, while a grouped definition is unique (R-SRC-16, R-SRC-09). |
| AC-SRC-30 | A source over a checked tree compiles and builds, retaining uniqueness (R-SRC-16). |
| AC-SRC-31 | Three source levels compile, build and execute through generated factories; a `SourceRenderer` without `register`/`registerRecursive`/`from` refuses `MQ4014` ("chained CTEs") before any statement (R-SRC-16, R-SRC-18). |
| AC-SRC-32 | In a chain's statement on every statement kind, the walk filter (`level <= maxDepth and not mark`) runs inside the next CTE body before its windows and aggregates (so a window never ranks a row past `maxDepth` or on a cycle), depth/cycle/duplicate-key checks live in the top statement over the inner CTE (`list`, `page` and every other row-returning statement whose outer or intermediate `having` drops every row returns empty with no check, while an ungrouped `count` still raises because its checks read the inner CTE), and key predicates (`byKeys`, keyset cursor, `primaryKeyFirst` step 2, `one(q, key)`) apply only to the top statement so ranks and counts are computed over the full source (R-SRC-18). |
| AC-SRC-33 | `Rows`/`query` goldens: plain, grouped, window; neither on a branch; user `Rows` compiles (R-GEN-40). |
| AC-SRC-34 | Direct `Rows.DEFAULT`, window `where`, unique `Rows.KEY` keyset; non-unique is `MQ1901` (R-SRC-17). |
| AC-SRC-35 | Own constants in a direct read's select/where/order give `MQ1905`: use `QX.Rows.FOO` (R-SRC-17). |
| AC-SRC-36 | `Rows` in source fields, `where` or orders gives `MQ1905` naming `QX.FOO` (R-SRC-17). |
| AC-SRC-37 | Direct and nested correlated expressions in source fields are `MQ1908` at the builder boundary; a generated QModel with such a `@Computed` initializes successfully and refuses only when `source(...)` is called (R-SRC-16). |
| AC-SRC-38 | Direct chain/tree reads: count, `byKeys`, `one(q, key)` and every export page (R-SRC-17, R-SRC-18). |
| AC-SRC-39 | Per strategy, treated and `@Subtype` fields in a source body read as AC-COL-44 and AC-COL-49, with the root id selected in the body (R-SRC-20, D-162). |
| AC-SRC-40 | Per strategy, a `unionAll` of card and bank branches by `@Discriminator` returns each `(kind, id)` once with `reference` from `number` or `iban`; without the discriminator it is non-unique (`MQ2212` on export) (R-SRC-20). |
| AC-SRC-41 | Branches rooted at `CardPayment` and `PremiumCardPayment` return a premium row twice with two `kind` values and unique keys (R-SRC-20). |
| AC-SRC-42 | On every Tier-1 vendor and both Hibernate lines, two `LEFT` joins of one grouped source model return the hand-written SQL's rows, an outer row with no source row reading NULL and the joins staying apart; `Agg.count` over a `LEFT`-joined source is `0` for an unmatched row (R-SRC-21, AC-AGG-29). |
| AC-SRC-43 | The join is in every statement of R-SRC-12's list (content, count, both primary-key-first steps, keyset page, `byKeys`, `one(q, key)`, every export page) with each body's parameters bound once per statement; a provider without `SourceRenderer#join`, or a Hibernate line without `JpaFrom#join(JpaCteCriteria, SqmJoinType)`, is `MQ4014` before any statement; a fetch plan whose enricher reads a joined column runs (R-SRC-21, R-SRC-22). |
| AC-SRC-83 | On every Tier-1 vendor, a fetch plan whose child key or enricher reads a column of a bound entity join, or of a to-one path below it, passes the check of R-FCH-02 and runs: `list` loads the children and enriches the row, an unmatched `LEFT` row reading NULL and no children, and `count` counts and logs no invalid-plan `WARNING`. A re-rooted join plan (R-FCH-07) passes the same way. Such a column through a to-many below the join is `MQ1911`, and one of an entity join the query does not bind is `MQ1003`, before any statement of `list`, `page` and `export`. |
| AC-SRC-44 | `INNER` drops an unmatched outer row in content and count alike; keyset pages and a keyset export ordered by a joined column lose no row (R-SRC-21). |
| AC-SRC-45 | `MQ1910` for a partial key, an extra pair, a key field paired twice, a join bound twice, a non-unique source and a plain `recursive(...)` source (naming `tree(...)`), before any statement, whether hand-written or passed to a generated `query(...)` (the processor does not check uniqueness, D-190); the same join over a `tree(...)` source builds; a `join.root()` as a `ModelQuery` or `SourceQuery` builder root is `MQ1203`, and a returning query that joins a source, `INNER` or `LEFT`, is `MQ1809` before any statement (R-SRC-21, R-WRT-48). `MQ3044` for a malformed generated join is `processor/32` AC-PROC-46; a non-unique source is not a compile-time error, only `MQ1910` at build time (D-190, narrowing RFC 0020's compile-time check). |
| AC-SRC-46 | `withLock(...)` on a query that joins a source is `MQ1903` before any statement (R-SRC-11). `MQ3039` for a child model that joins a source (`processor/32` AC-PROC-46, R-PROC-44). |
| AC-SRC-47 | A profile without `SourceFeature.CTE` is `MQ4015` before any statement, and `PortabilityCheck` reports `MQ4015` on an `OTHER` target alone (R-SRC-11). |
| AC-SRC-48 | Per vendor and Hibernate line, a SQL snapshot of a `LEFT`-joined tree: `with recursive` on H2 too, the walk filter in the join's `on`, the depth, cycle and duplicate-key sub-selects in the selection, and every outer row kept (R-SRC-22). |
| AC-SRC-49 | Through a joined tree, `MQ2701`, `MQ2702` and `MQ2703` name the join on content, count, count over groups, offset, primary-key-first and keyset pages, both `one` calls, `byKeys`, every export, a stream, a fetch plan's parent read and a `through` child load; an unreached `LEFT` row still raises, an empty `INNER` read returns empty; `MQ2703` precedes `MQ2003`, `MQ2005` and `MQ2202`; `Agg.count` over the `LEFT` join is `0` for an unreached node (R-SRC-14, R-SRC-15, R-SRC-22). |
| AC-SRC-50 | Joined walks and version checks for joined composite trees below (R-SRC-11/18/21, D-303). |
| AC-SRC-51 | A hand-written `on(...)` pair whose source key field has a converter, or whose outer column and key differ in boxed attribute type (a converted outer column, `Long` against `Integer`), is `MQ1910` before any statement; `int` against `Integer` is accepted (R-SRC-21, D-191). |
| AC-SRC-52 | `count` and a counted page of a grouped query that joins a source return the number of groups on every vendor and Hibernate line, counted client-side with no warning (R-SRC-22, `engine/20` R-EXE-03, D-192). |
| AC-SRC-53 | On Tier 1, a LEFT entity join matches native SQL; unmatched source and entity rows yield null joined columns; two names joining the same entity remain independent; to-one paths below the entity retain their declared join kind (R-SRC-23). The processor-generated form is covered by `GeneratedEntityJoinExecutionTest.ac_src_53_ac_proc_48_generated_left_entity_joins_match_native_sql`. |
| AC-SRC-54 | Entity joins, including unused ones, occur after their anchor source join in every R-SRC-22 statement, including fetch-parent reads and hand-written through-child loads with source anchors (R-SRC-24). |
| AC-SRC-55 | INNER entity joins drop missing entity and LEFT-source rows in content and totals; nullable joined keyset ordering with `nullsLast` loses no row under the existing cursor rules; an unmatched LEFT entity count is 0 (R-SRC-23, R-SRC-24). |
| AC-SRC-56 | Hand-written forms raise `MQ1911` at build or first resolution as R-SRC-23 specifies, and an unregistered joined-entity column is `MQ1003`; an entity class the render options' metamodel rejects as unmapped is `MQ1911` (without a metamodel the renderer or provider decides). **M33.2 covered by `EntityJoinChecksTest.ac_src_56_*` and `JoinEntityModelTest.ac_proc_48_*` (AC-PROC-48):** processor `MQ3046` cases: partial or extra id pair, non-id or association id, converted field, boxed-type mismatch, unknown join or field, `source` not a joined source, to-many path, nested `@Join`, joined-column `@PrimaryKey`, `@SourceModel`, duplicate name shared with source joins, unknown `entityJoin` member, `treat` combined with `entityJoin`, and a `source` that names no `@JoinSource`, once per join. Joined-entity aggregate MQ3046 cases are covered by AC-PROC-50: unknown `entityJoin` and nonempty `entityJoin` combined with an expression (R-PROC-47, D-202). |
| AC-SRC-57 | Lock `MQ1903` and child-model `MQ3039` remain unchanged; entity joins to `@IdClass` and `@EmbeddedId` targets match every id attribute (R-SRC-23, R-SRC-24). |
| AC-SRC-58 | Missing `entityJoins()` is `MQ4014` before SQL, after vendor `MQ4015` and SourceRenderer `MQ4014`, reported per PortabilityCheck target. LEFT entity and descendant counts use the first id attribute on both Hibernate lines, including composite ids; eligible INNER entity joins use `count(*)` (R-AGG-19, AC-AGG-31); `on` is called once per entity join, and a renderer breaking that is `MQ4014` (AC-VND-22); `firstBy` returns one value per group (R-SRC-24, R-AGG-19, R-VND-32). |
| AC-SRC-59 | A `LEFT` entity join anchored on a root column, and one on a to-one path's column, match native SQL on Tier 1 and both Hibernate lines; orphan anchors read NULL and keep the row; two joins of one entity stay apart; a non-id anchor on a to-one path renders that path's join before the entity join, whose `ON` reads it; a vendor without `SourceFeature.CTE` renders it (R-SRC-25, D-197). |
| AC-SRC-60 | An `INNER` column-anchored join drops unmatched rows, including rows whose `LEFT` anchor path is unmatched, in content and totals; it and an unread `LEFT` join are in every R-SRC-24 statement (list, count, counted page, primary-key-first, keyset pages, `byKeys`, `one`, export, stream); keyset over a nullable joined column with `nullsLast` loses no row; `count` and a counted page of a grouped query with an `INNER` column-anchored join return the group count from the provider's count copy, which keeps the join (R-SRC-25, D-197). |
| AC-SRC-61 | `MQ1911` at build for mixed anchor kinds, reversed chains, treated, converted, lifted and source anchors and a source-rooted query, and at first resolution for a to-many or id-form anchor and the id rules, before SQL; `MQ1912` for an `INNER` join anchored through a `joinFilter` join; `MQ2211` for a lock; `MQ1604`, `MQ1801` and `MQ1003` for the writes, and `MQ1809` for a `persist` returning a query with `joinEntity(...)`, naming the clause, before any statement; a generated or hand-written `through` child load keeps the join and returns the rows its anchors match (R-SRC-25). |
| AC-SRC-62 | `when` turns the matches of other owner types into NULL columns, as the native `ON ... and o.status = 'PAID'` does; it binds as `?` with the same SQL on each run; a second term, a converted or off-root column and a null, mistyped or unbindable value are `MQ1911` (R-SRC-25). |
| AC-SRC-63 | Two- and three-join chains, each join column-anchored on the one before, in every allowed `LEFT` / `INNER` mix (`LL`, `IL`, `II`, `LLL`, `ILL`, `IIL`, `III`), read the native SQL's rows and `count` equals them, on every Tier-1 vendor and both Hibernate lines; the joins render in creation order with each `ON` reading the join before it, in content and count; a `joinFilter` on the first join renders in its `ON` and the joins after it miss with it; keyset pages over a chain lose and repeat no row; an anchor on a to-one path below an earlier entity join reads the native SQL's rows (R-SRC-25, D-215). |
| AC-SRC-64 | `MQ1911` at build, before any statement and naming both joins: a chain bound in reverse order (not `MQ1003`), an anchor or `when` column reading a later, unbound or its own join, an `INNER` join reading a `LEFT` one directly or through a to-one path below it (`LI`, `LLI`, `LIL`), a join anchored on a source-anchored entity join, and a treated node below an entity join; `MQ1911` at `when` for a source-anchored join's `when` column reading an entity join (R-SRC-25, D-215). |
| AC-SRC-65 | `MQ1912`'s and the other join-filter messages name the join (`join 'referrer' (LEFT)`, `joined entity 'first'`, `joined source 'sales'`, `root Day`, a `.treat(...)` suffix), never a `JoinKey[...]` record (R-SRC-25, D-215). |
| AC-SRC-66 | A joined source anchored on a column-anchored entity join reads the native SQL's rows on every Tier-1 vendor and both Hibernate lines: `LEFT` on `LEFT`; `INNER` on `INNER` in content, count, page total and export; an anchor on a to-one path below a two-join chain; an entity join anchored on that source after it; a `tree(...)` source walking once with its guards in its `ON`; grouped by a source column with `Agg.count` over it and a client-side group count; a `LEFT` source that misses where a `joinFilter` on the entity join blanks its anchor. Content, count, offset, primary-key-first and keyset pages, `byKeys`, `one` and every export page create the entity join before the source, whatever the binding order, and no existing SQL snapshot changes (R-SRC-21, R-SRC-24, R-SRC-25, D-218). |
| AC-SRC-67 | `MQ1910` at build, before any statement and never the run-time `MQ1003`: a source anchored on an entity join the query does not bind, on a source-anchored entity join, on another joined source's columns (in either binding order), and an `INNER` source on a `LEFT` entity join, directly or through a to-one path below it (R-SRC-21, D-218); an outer column through a to-many path from the root, on list, count, page, stream, export, keyset and a grouped query, and the same shape below an entity join as `MQ1911` (D-219). Tested by `SourceOnEntityJoinExecutionTest#ac_src_67_a_to_many_outer_column_is_refused_before_any_statement`. |
| AC-SRC-68 | An `INNER` joined source whose outer column reads through a `joinFilter` join is `MQ1912` before any statement, root-anchored and entity-anchored, on `list` and `count` (R-SRC-21, D-195, D-218). |
| AC-SRC-69 | A hand-written `through` child statement whose child query joins a source anchored on a column-anchored entity join attaches the source to the statement's root and renders it after the path's joins and the entity join, reading the native SQL's rows (R-SRC-24, D-218). |
| AC-SRC-70 | A source over a `tree(...)` or `recursive(...)`, including a joined grouped source, is `MQ4018` before any statement when H2 reports a version below 2.3; supported versions read the expected rows and retain depth and cycle checks. On H2 before 2.3 a direct joined `tree(...)` raises `MQ4019` before SQL. The version gates allow direct joined `recursive(...)` walks subject to AC-SRC-45. Portability reports both refusals per target (R-SRC-11, D-269, D-303). |
| AC-SRC-71 | LEFT and INNER key joins match native SQL on every R-SRC-24 statement on Tier 1 and both lines. |
| AC-SRC-72 | Recognised keys resolve. R-SRC-26 rejects invalid evidence, pairs and validation settings. |
| AC-SRC-73 | Row guards and statement checks validate key joins as detailed below (R-SRC-27). |
| AC-SRC-74 | Trusted joins retain the id-join SQL shape and log once per definition, including across factories. Inspection records evidence, when available, and unguarded validation. First-use audits cache clean and duplicate outcomes per factory and definition, and per bound target filter where the whole target has a duplicate. They exclude null keys, cover the whole target even with a `when`, and run after support preflight. The resource-local scan sees only committed data, and the offline dry run reaches the model statement without a scan or cache entry (R-SRC-28). |
| AC-SRC-75 | A catalog-proved key on PostgreSQL or MySQL needs neither check (R-SRC-27, R-VND-34). |
| AC-SRC-76 | Ties keep positions and peers. Check boxed reads, fixed types, written orders and withers (R-SRC-04). |
| AC-SRC-77 | Stream group counts over single and chained sources, including zero groups (R-EXE-03/15, D-299, D-307). |
| AC-SRC-78 | Read, filter, page and count LEFT and INNER joins over all three chain shapes below (R-SRC-21). |
| AC-SRC-79 | Fetch children, join and enrich both chain parents below. Streams refuse the plan with `MQ2605`. |
| AC-SRC-80 | Traverse grouped and discriminated source keys and check NULL handling below (D-298, D-300..D-302). |
| AC-SRC-81 | Keyed reads follow uniqueness and projection equivalence (R-SRC-05/06/09/16/21, D-309). |
| AC-SRC-82 | A probe that did not run is not cached; a moved member of the statement check is `MQ4014` with no statement (R-SRC-27). |
| AC-SRC-84 | A join pair that does not store its values alike is refused when the query is built, `MQ1910` for a source join and `MQ1911` for an id or key pair of an entity join; so is a recursive source's step, `MQ1902`, as detailed below (R-COL-14, D-373, D-397). |
| AC-SRC-85 | A source join's outer column read through a treat is `MQ1910` when the query is built, and a nested join anchored below a treated or downcast `@Join` is `MQ3044`, as detailed below (R-SRC-21, `processor/30` R-PROC-44, D-379, D-399). |
| AC-SRC-86 | A joined source's treated body is checked as a root source's and reads every row, as detailed below (R-SRC-20, R-SRC-21, D-399). |
| AC-SRC-87 | A set operation that compares rows needs the hidden anchor only for a plain branch's own treated node, as detailed below (R-SRC-20, D-399). |
| AC-SRC-88 | An order-sensitive window over the rows of a non-unique source is `MQ1901` when the query or source over it is built, as detailed below (R-SRC-04, R-SRC-09, D-377). |
| AC-SRC-89 | A hand-written window whose type is not what its function returns over the argument is `MQ3032` at construction, as detailed below (R-SRC-04, D-400). |
| AC-SRC-90 | A hand-built source with a wrong key is `MQ1904`, and an ungrouped one with a field over a to-many join `MQ1906` before any statement, as detailed below (R-SRC-02, D-389, D-400). |
| AC-SRC-91 | A source's own clause that reads its discriminator is `MQ1904`, and one that reads its depth `MQ1902`, at `build()`, as detailed below (R-SRC-06, R-SRC-07, D-389). |
| AC-SRC-92 | One audit scan of a clean target serves every filter, and a duplicate fails only the reads whose filter keeps it, as detailed below (R-SRC-28, D-389, D-400). |

- **AC-SRC-07** Each operator renders the SQL written, pinned per vendor. For equal rows with a NULL non-key
  column, `union` keeps one, `unionAll` both, `intersect` one and `except` neither. Direct `count` equals the list
  size for each, including non-unique `unionAll`. `a.unionAll(b).intersect(c)` and `a.except(b).union(c)` match
  left-nested SQL. A profile refusing `INTERSECT` or `EXCEPT` raises `MQ4015` before any statement for that operation.
  A database-free `PortabilityCheck` reports `MQ4015` only for the target refusing that operation.

- **AC-SRC-21** For a composite node key, check the following refusals before SQL and in `PortabilityCheck`
  without a database. On H2 before 2.3 or with an unknown version, a direct `tree(...)` raises `MQ4019` and a
  derived recursive read raises `MQ4018`. On H2 2.3.232 both reach `MQ4015` naming `RECURSIVE_COMPOSITE_KEY`.
  A direct plain `recursive(...)` walk reaches that composite key refusal on all three targets. PostgreSQL and
  MySQL check the whole tree key and `MQ2703` says it names the key's first column.
- **AC-SRC-50** A joined composite tree follows AC-SRC-21's direct tree precedence on H2 (`MQ4019` before
  `MQ4015`). PostgreSQL and MySQL read it. Check each target and MySQL's `maxDepth` 999 ceiling with
  `PortabilityCheck`. A joined grouped source over a `recursive(...)` walk aggregates levels 0 to `maxDepth`
  with its filter in the grouped body and raises `MQ2701` and `MQ2702`. A second walk raises `MQ1910`.

- AC-SRC-82 drives a provider whose first savepoint probe answers empty and whose second proves, then reads a third
  time without probing; a "no" and a failed probe stay cached. A checked join on a factory whose statement-check line
  is unserved runs no statement. Tests: `ac_src_82_*`.
- AC-SRC-84 refuses `ORDINAL` against `STRING`, different `@Convert` classes or one against none, and `DATE` against
  `TIMESTAMP`, over a root, source-anchored or chained anchor and an embedded id's component. Pairs stored alike and
  each case R-COL-14 lists as unseen build. On every Tier-1 vendor and both lines, a source join and a key join
  between two columns of one `@Convert` class match the seeded rows, and the same joins from a plain column run no
  statement. A step of `recursive(...)` or `tree(...)` refuses the same three differences between its keys, and builds
  when they share a `@Convert` or a model converter. Tests: `ac_src_84_*`.
- AC-SRC-85 refuses the root treated, a to-one treated and a to-one below either, also below a bound entity join; the
  untreated to-one still anchors. In the processor, a nested model's `@JoinSource`, and its `@JoinEntity` anchored on
  its own root, are refused below a `@Join` with a `treat` or a downcast one and generated below an untreated one.
  Tests: `ac_src_85_*`.
- AC-SRC-86 reads, on every Tier-1 vendor and strategy, the right rows of a treated body joined `LEFT` and `INNER`. A
  joined grouped source with a treated key or aggregate is `MQ4016` before any statement. The body reports its own
  anchored sites, once when it is joined twice, and leaves the outer statement untreated. Tests: `ac_src_86_*`.
- AC-SRC-87 runs each operation over a source whose inner body is treated, and a nested `union` over that and over
  treated branches that select the root id, with the right rows on every Tier-1 vendor and strategy. A branch that needs
  the anchor is `MQ4016` under `union`, `intersect` and `except` at any depth, one that reads the id through the treat
  included. Tests: `ac_src_87_*`.
- AC-SRC-88 runs every function and frame over a `unionAll` with repeated keys: the ones R-SRC-04 appends the key for
  are refused and the peer ones build. Over a plain `recursive(...)` the message names `tree(...)`. A window over the
  groups of such a source, one in a branch and one over a unique source build. Tests: `ac_src_88_*`.
- AC-SRC-89 refuses a type other than the argument's for `LAG`, `LEAD`, `FIRST_VALUE`, `LAST_VALUE`, `NTH_VALUE`, `MIN`
  and `MAX`, a wrong `SUM` type, and a `SUM` over a `String`, `Float` or `BigInteger`. Primitives count as their boxes,
  and a converted argument passes as either of its types. Tests: `ac_src_89_*`.
- AC-SRC-90 refuses a grouped key with a column missing or too many, a chained key that misses, reorders or replaces an
  inner key column, and each set operation over sides keyed differently, nested ones included. A grouped key in another
  order builds. A grouped source over a to-many and an ungrouped one over a to-one return the rows of hand-written SQL.
  Tests: `ac_src_90_*`.
- AC-SRC-91 reads the constant in each place R-SRC-06 lists, in `where`, `having` and a window. An outer filter on it, a
  column of that name in a sub-select, the entity's own attribute under another constant, also inside an aggregate, and
  a generated window over an attribute of the discriminator's name read what they name.
  Tests: `ac_src_91_*`.
- AC-SRC-92 reads through 1,000 filter values with one scan and no filtered entry. Over a target with a duplicate it
  caches 64 filtered answers and scans an evicted one again. Concurrent first reads of one join scan once and don't
  block another join. Tests: `ac_src_92_*`.

Compare AC-SRC-77..80 with independently ordered SQL on both Hibernate lines and each Tier-1 vendor. Exercise
each admitted R-SRC-12 read, including offset pages with and without counts, the inline request, streams, every
export page, keyed lookups, each `byKeys` chunk and both directions of keyset and primary-key-first paging.

- AC-SRC-77 compares separate and page totals with the groups listed. Single plain and grouped sources use
  the separate count, as does a checked chain where supported. A plain chain keeps the inline window.
  Apply the recursive derived-read gate first (D-269).
- AC-SRC-78 joins a chain over a plain source, a grouped source and a discriminated `UNION ALL` whose branches
  share ids. Check each join kind with and without a filter on the projected column.
- AC-SRC-79 reads a chain directly and through a join. Check offset and keyset parent pages, a keyed child with
  its own join plan, and enrichment from parent and child values. Both stream refusals precede SQL.
- AC-SRC-80 requires full traversal for non-null identities. Group an inner projection of `sortInt + sortInt`
  into ten groups from eleven rows, with two rows in the NULL group. Direct `@Computed @PrimaryKey` raises
  `MQ3019`. Implicit default-fail keyset reads raise `MQ2202` before identity extraction. Explicit `NULLS FIRST`
  and `NULLS LAST` order nullable values, but a NULL identity still raises `MQ2201` in keyset reads and exports
  even with null keys enabled. Primary-key-first raises `MQ2201` only when the key step reads NULL. With
  `whenOffsetAbove(0)` and `NULLS FIRST`, offset zero reads ordinary content and later key steps miss the NULL.
- AC-SRC-81 checks a keyset page, `byKeys`, `one(q, key)`, a fetch plan with a child and `joinSource` for each
  unique result: an `intersect`, an `except` with a unique left side, a discriminated `union`, a one-model
  `union` and a nested operation whose uniqueness is computed per node.
  Project two bound labels for one key. Check both rows by `list`, `count` and one-row offset pages, then
  `MQ1901` for keyset and primary-key-first, `MQ2212` for export, `byKeys`, keyed `one` and a child fetch plan,
  and `MQ1910` for `joinSource` before SQL. Check equal bindings, inner projections, grouped and windowed inputs,
  and inheritance through an ungrouped source. Filter-only params and disjoint discriminator keys retain keyed reads.
  Append different literal suffixes to the same status for one key. Check both rows by `list`, a non-unique
  result, `MQ1901` for keyset and `MQ2212` before export SQL. Check inheritance and comparison through an
  ungrouped source, including an inner `intersect`. Equal suffixes retain uniqueness. Identical `random`
  projections give a non-unique result and `MQ1901` for keyset. A CASE with a `coalesce` condition retains
  uniqueness, while an opaque function in the condition rules it out.

AC-SRC-05 includes `LAG` and `LEAD` with offsets, current-row terms and literal fallbacks for `Integer`, `Long`,
`Boolean`, `BigDecimal` and `String`. An existing row's null stays null. With only the original renderer hook,
plain `LAG` and explicit offset one work. An offset of four alone, either fallback alone and `NTILE` each
raise `MQ4014` before SQL. Hibernate renders all of them. With the same original hook and a vendor without
`WINDOW`, the offset case raises `MQ4015` first. Check direct expression dispatch too (D-293).

AC-SRC-71 covers column and source anchors, null and unmatched anchors, and the target-side filter and `when` in
the key join's `ON`. Content, count, offset totals, keyset pages, both primary-key-first steps, `byKeys`, `first`,
both `one` calls, streams, offset and keyset export pages, and fetch parents and children keep the key equality.

AC-SRC-72 covers each recognised key source, including the rules for effective tables and aliases, and refuses
unrecognised and partial keys, non-leaf `TABLE_PER_CLASS`, a `SINGLE_TABLE` subclass's `@Table`, id-rooted
attributes and mixed pairs. It also refuses `uniqueness` or `keyValidation` on an id join and missing validation
on a key join. The generated bridge refuses `Origin.ASSERTED` with either validation mode. A provider answer
that omits the compiled key raises `MQ1911` for `CHECK`, including when the answer is empty. When the provider
declines discovery, compiled evidence is used for the original and the re-rooted definition.

AC-SRC-73 covers bounded lists and streams, offset and keyset pages, `first`, `one(q)`, `one(q, key)`, `byKeys`,
both primary-key-first page steps, and generated and hand-written keyed and `through` child loads on Tier 1
and both lines. Two
target matches for an anchor raise `MQ2213` before mapping, naming the join, the anchor values and the model key.
A source anchor's guard accepts a row when the `ON` terms leave one match. Offset page preflight and step-2 sizing
refuse an over-limit bind count with `MQ1307` before SQL, including provider IN-list padding. A `DISTINCT` query
keeps its valid row count when hidden guard values differ before normalization. Guard aliases coexist with aliases
from a customizer.

Counts and totals, unbounded lists and streams, grouped reads and child loads, aggregates and `firstBy`, and
offset and keyset exports raise `MQ2213` before consuming a duplicate payload. The check survives an empty
result and a `HAVING` that erases the only group. NULL key tuples and a filtered `LEFT` target with one remaining
match pass, and a duplicate target key fails even when `when` disables every match. Exports validate after the
first page as well as on it, including when a duplicate appears between primary-key-first Steps 1 and 2.
Recorded SQL has exactly one row guard per checked join on bounded flat reads and one flag per checked join
on statement-checked reads, with neither for `TRUST`. Unsupported grouped child collection parameters,
later keyset cursor predicates, and primary-key-first
export batches and tails are refused before SQL. Portability reports unsupported statement shapes. An unlimited
read with a subtype restriction and a treated NULL test returns the same rows as the bounded read.
Run `KeyJoinExecutionTest.ac_src_73_*`, `ac_exe_03_*`, `ac_exe_04_*`, `ac_exe_18_*`, `ac_fch_02_*`,
`ac_fch_03_*`, `ac_agg_09_*`, `ac_agg_10_*` and `TreatCellsTest.ac_src_73_*`.

AC-SRC-74 covers collection of a short-lived join whose filter operand refers to it, while equal filters on a
live definition continue to reuse each answer. A failed audit statement, of the whole target or of the filtered one,
is retried and the successful answer is reused.

AC-SRC-75 compares the proved SQL and JDBC calls with `TRUST` and exercises the reference switch. A catalog probe
of a partial, expression or prefix index, or an index over a different set of columns, keeps both check forms.
A MySQL temporary table's unique index cannot prove the permanent table. A MySQL session temporary table shadowing
the mapped name at first use keeps `CHECK` (D-280). MySQL fails the checked statement with `Can't reopen table`
(1137) before returning any rows. A failed probe rolls back to its savepoint, logs once, and caches the negative
answer. H2 and reads outside a transaction keep the check. An
outside-transaction read leaves the next transactional read free to probe. Run
`KeyJoinProofTest.ac_src_75_*` and `KeyJoinJdbcCallsTest.ac_src_75_*`.

Run `EntityJoinTest.ac_src_72_*`, `EntityKeyChecksTest.ac_proc_69_*` and
`EntityKeyChecksTest.ac_src_72_*` for the factory and processor cases. Runtime coverage includes
`KeyDiscoveryExecutionTest.ac_src_72_effective_keys_and_reflection_fallback`,
`KeyDiscoveryExecutionTest.ac_src_72_reflection_discovers_ancestor_constraints_and_indexes_on_joined_targets`,
`KeyDiscoveryExecutionTest.ac_src_72_reflection_discovers_a_read_only_alias_of_an_explicit_unique_column`,
`KeyDiscoveryExecutionTest.ac_src_72_table_per_class_requires_evidence_of_leaf_status`,
`KeyDiscoveryExecutionTest.ac_src_72_provider_read_only_aliases_keep_all_physical_key_paths` and
`KeyJoinExecutionTest.ac_src_72_pairs_match_database_values_and_do_not_match_null`.

AC-SRC-76 checks that `NTILE` and `NTH_VALUE` repeat over tied orders with the key appended. `PERCENT_RANK` and
`CUME_DIST` omit the key and give peers one value. `LAG(total)` and `LAG(total, 4)` have distinct definitions and
names. An explicit offset of one preserves equality, hash code and name. Each wither rejects the invalid
combinations in R-SRC-04. Check `WindowField.of` for each fixed result type and required order (`MQ3032`),
including unordered aggregates with no frame or `RANGE` as controls. Run `WindowFieldExecutionTest.ac_src_76_*`
and `WindowFieldTest.ac_src_76_*`.
