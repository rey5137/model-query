# 12 — Filters DSL

**Covers:** every `Filters` operator, the `Optional` skip contract, `or`/`not`/`when`/`apply`, `exists`, `like`
escaping, and `IN`-list splitting.
**Read when:** adding an operator, or explaining why a filter did or did not narrow a query.
**Owns:** `R-FLT-*`, `AC-FLT-*`. Aggregate conditions are `api/13` (`having`).
What a built query records of its filters (`conditions()`, `add(label, …)`) is `api/16`.

---

## 1. Shape

`where(UnaryOperator<Filters<M>>)` receives a builder that ANDs every filter added to it. Every method that takes a
value has two overloads:

- `(column, C value)` — the filter always applies; `null` throws `MQ1301`, because "no filter" must be explicit (P-3).
  The one exception is `notDistinctFrom` / `distinctFrom` (R-FLT-29), where `null` is the value NULL.
  A predicate from `add(...)` that returns `null` throws `MQ1305` (D-24). A `Filters` used outside its own operator,
  or while a nested operator runs, throws `MQ1303` (D-23).
- `(column, Optional<? extends C> value)` — `Optional.empty()` skips the filter, and no join is created for it.

Only the value-form signatures are listed below; each has an `Optional` twin.

```java
public interface Filters<M> {
    // Equality and comparison
    <C> Filters<M> eq(ScalarField<M, C> column, C value);
    <C> Filters<M> ne(ScalarField<M, C> column, C value);                  // NULL rows match, see R-FLT-04
    <C extends Comparable<? super C>> Filters<M> gt (ScalarField<M, C> column, C value);
    <C extends Comparable<? super C>> Filters<M> gte(ScalarField<M, C> column, C value);
    <C extends Comparable<? super C>> Filters<M> lt (ScalarField<M, C> column, C value);
    <C extends Comparable<? super C>> Filters<M> lte(ScalarField<M, C> column, C value);
    <C extends Comparable<? super C>> Filters<M> range(ScalarField<M, C> column,
                                                       Optional<? extends C> fromInclusive,
                                                       Optional<? extends C> toExclusive);
    <C extends Comparable<? super C>> Filters<M> between(ScalarField<M, C> column, C fromInclusive, C toInclusive);

    // Null-safe equality (R-FLT-29, @Incubating)
    <C> Filters<M> notDistinctFrom(ScalarField<M, C> column, C value);     // null value: is null
    <C> Filters<M> notDistinctFromColumn(ScalarField<M, C> column, ScalarField<M, C> other);
    <C> Filters<M> distinctFrom(ScalarField<M, C> column, C value);
    <C> Filters<M> distinctFromColumn(ScalarField<M, C> column, ScalarField<M, C> other);

    // Sets
    <C> Filters<M> in(ScalarField<M, C> column, Collection<? extends C> values);
    <C> Filters<M> notIn(ScalarField<M, C> column, Collection<? extends C> values);

    // Strings
    Filters<M> like(ScalarField<M, String> column, String value, LikeMode mode);   // EXACT | CONTAINS | STARTS_WITH | ENDS_WITH
    Filters<M> likeIgnoreCase(ScalarField<M, String> column, String value, LikeMode mode);
    Filters<M> eqIgnoreCase(ScalarField<M, String> column, String value);

    // Nulls
    Filters<M> isNull(ScalarField<M, ?> column);
    Filters<M> isNotNull(ScalarField<M, ?> column);
    Filters<M> isNull(ScalarField<M, ?> column, Optional<Boolean> isNull);         // tri-state request flag

    // Column against column
    <C> Filters<M> compare(ScalarField<M, C> left, Op op, ScalarField<M, C> right);   // EQ, NE, LT, LTE, GT, GTE

    // Composition
    Filters<M> or(UnaryOperator<Filters<M>> a, UnaryOperator<Filters<M>> b);    // each branch is an AND group
    Filters<M> or(UnaryOperator<Filters<M>> a, UnaryOperator<Filters<M>> b, UnaryOperator<Filters<M>> c);
    Filters<M> or(List<? extends UnaryOperator<Filters<M>>> branches);           // built at run time (D-87)
    Filters<M> not(UnaryOperator<Filters<M>> group);
    Filters<M> when(boolean condition, UnaryOperator<Filters<M>> group);
    Filters<M> apply(UnaryOperator<Filters<M>> fragment);    // reuse a shared fragment, e.g. NOT_DELETED

    // Correlated sub-queries
    Filters<M> exists(TableField<?, ?> path, UnaryOperator<Filters<M>> inner);
    Filters<M> exists(TableField<?, ?> path);                 // "has at least one"
    Filters<M> notExists(TableField<?, ?> path, UnaryOperator<Filters<M>> inner);

    // Sub-selects, no Optional twins (R-FLT-15 to R-FLT-17, D-112)
    <C> Filters<M> in(ScalarField<M, C> column, SubSelect<?, C> values);
    <C> Filters<M> notIn(ScalarField<M, C> column, SubSelect<?, C> values);
    <S> Filters<M> exists(SubSelect<S, ?> rows, BiFunction<Filters<S>, Outer<M, S>, Filters<S>> correlation);
    <S> Filters<M> notExists(SubSelect<S, ?> rows, BiFunction<Filters<S>, Outer<M, S>, Filters<S>> correlation);

    // Escape hatch
    Filters<M> add(BiFunction<JoinContext, CriteriaBuilder, Predicate> custom);    // D-24
    Filters<M> add(String label, BiFunction<JoinContext, CriteriaBuilder, Predicate> custom); // api/16 R-INS-03
}
```

```java
.where(f -> f
        .eq(QOrderView.STATUS, status)                                   // Optional<String>
        .range(QOrderView.CREATED_AT, from, to)
        .or(g -> g.likeIgnoreCase(QOrderView.CUSTOMER_NAME, q, CONTAINS),
            g -> g.eq(QOrderView.CUSTOMER_EMAIL, q))
        .exists(QOrderView.ITEMS_TABLE, i -> i.eq(QOrderView.ITEM_SKU, sku).gt(QOrderView.ITEM_QTY, 0))
        .when(!includeCancelled, g -> g.ne(QOrderView.STATUS, "CANCELLED")))
```

## 2. Skipping

**R-FLT-01** **Skipping is local.** A skipped filter disappears from its group. An `or(...)` branch whose filters were
all skipped is dropped. If every branch was dropped, the whole `or` is skipped rather than becoming `FALSE` and
matching nothing; an `or(List)` with a single branch is that branch's group. An `or(List)` with an empty list is not
that case: it is "none of these" and renders `FALSE`, as an empty `in` (R-FLT-02, D-92); an allowed-list that is empty
must not return every row. The same holds for `not`, and for `exists` with an inner group: when all its inner filters were
skipped, the `exists` is skipped too. Use `exists(path)` to ask for "has at least one" explicitly.

**R-FLT-02** **Empty collections are not "skip".** `in(col, List.of())` renders `FALSE` and `notIn(col, List.of())`
renders nothing, because an empty selection in a UI means "none of these". `Optional.empty()` is the way to skip
(P-3).

**R-FLT-03** A skipped filter creates no join. A filter-only column whose filter was skipped must not appear in the
rendered SQL at all (`api/10` AC-COL-07).

## 3. Negation and NULLs

**R-FLT-04** `ne` and `notIn` over a nullable column render `col <> ? OR col IS NULL`, which is what a report filter
means by "not X"; plain SQL `<>` drops NULL rows silently. For the strict SQL meaning, combine with `isNotNull(col)`.

**R-FLT-05** `not(group)` is plain SQL `NOT (…)`, because three-valued logic over an arbitrary group cannot be
rewritten portably. The Javadoc states that rows where the group is UNKNOWN are excluded. `notDistinctFrom` and `distinctFrom` (R-FLT-29)
are two-valued, so a NULL column does not make them UNKNOWN under `not`.
A wrapped term (R-FLT-32) is also two-valued. Its negation is `NOT EXISTS` and keeps rows for which the
inner predicate is UNKNOWN.

## 4. Strings

**R-FLT-06** `CONTAINS`, `STARTS_WITH` and `ENDS_WITH` escape `%`, `_` and the escape character in the value and render
`ESCAPE '\'`, so a search for `50%` finds that literal text. `EXACT` passes the pattern through as given. On a column
with a `ColumnConverter` the value is converted first and the pattern is built from the attribute value (R-COL-14), as
an operator's `prepare` is (R-FLT-21, D-171). On a JPA `@Convert` attribute, Hibernate runs the `AttributeConverter` on
the finished pattern, wildcards and escapes included, for `like` (under `value_handling_mode=inline` too, through
Hibernate's binder, R-FLT-08: only a `like` a user's own Criteria code renders is inlined there) and for
`HibernateOperators.ilike` through Hibernate's binder (`vendor/40` R-VND-24, D-170), and for `likeIgnoreCase`
through the same binder (R-FLT-07, D-177). `like`, `ilike` and `likeIgnoreCase` thus match a model value only through
a converter that turns a pattern into the stored form's pattern, such as one adding a prefix (AC-FLT-21, AC-FLT-33,
D-171).

**R-FLT-07** `likeIgnoreCase` renders `lower(col) LIKE ?` and `eqIgnoreCase` `lower(col) = ?`; the value (or its
pattern) is lower-cased in Java with `Locale.ROOT` and bound (R-FLT-08, D-22). `Having.likeIgnoreCase` and
`Having.eqIgnoreCase` render the same over the aggregate. A database whose `lower()` folds only ASCII, such as
PostgreSQL with C collation, can disagree on non-ASCII text. The user guide notes that this needs a functional index to
be fast, and that case sensitivity otherwise follows collation (`vendor/40` §4).

Over a column whose mapping converts a value (a JPA `AttributeConverter`, `@Convert` or auto-applied), the value goes
through the provider's binder instead (D-177): where an `OperandBinder` exists, `typesBy(col)` is `true` and
`converts(col)` is `true` (`vendor/40` R-VND-24), asked of the column's own expression (or the aggregate's), never of
`lower(col)`, the filter renders `lower(col) = lower(?)` or `lower(col) LIKE lower(?)` (with `ESCAPE '\'` but for
`EXACT`), the parameter typed by the column's mapping and bound to the value, or `mode`'s pattern of it, not
lower-cased. A `ColumnConverter` runs first (R-FLT-06, R-COL-14); the provider then runs the mapping's converter on the
value, wildcards and escapes included, and the database folds both sides with the same `lower`. The parameter stays
`?` under `hibernate.criteria.value_handling_mode=inline`, as every binder parameter does (D-170). Every other column,
and every run without a binder, renders as above, unchanged (AC-FLT-33, AC-FLT-34). An enum's built-in conversion is
no `AttributeConverter`, and `likeIgnoreCase` takes `String` attributes only.

Known limitations: the rendering is right exactly when `lower(conv(x)) = lower(conv(y))` holds if and only if
`lower(x) = lower(y)`, true of a converter that adds a prefix or suffix, changes case or trims, not of one that
encrypts (a deterministic encryption then matches only the exact case, silently) or encodes (base64 can collide under
`lower()` and return extra rows); `converts` can't tell converters apart, so none is refused. Without a binder (no
`model-query-hibernate`, or a Hibernate line outside the binder's, `vendor/40` R-VND-24), the value is lowered in Java
and compared unconverted, and can miss rows on a converted attribute without an error (INV-5's exposure narrowed, not
closed; D-171, D-177).

## 5. Bind parameters and large sets

**R-FLT-08** *(D-177)* Every value is a bind parameter. The engine never inlines a value into SQL, for any operator.
A comparison, range or membership test against an attribute path binds a `java.util.Date` operand as `api/14`
R-WRT-14 stores it (D-424). This also covers keys, `having` on a column's `min`, `max` or `firstBy`, custom operators
without a value type and comparisons with `coalesce` or `nullIf` whose result columns share a stored type.
Inside an expression, values bind as `api/10` R-COL-18 states; `Expr.constant` is definition text, not a value, and so
is a validated `fullTextMatch` configuration (D-173, `MQ1315`), which renders as an inline literal.

This holds under a factory that renders a criteria value given without a parameter as a literal, Hibernate's
`hibernate.criteria.value_handling_mode=inline`, which `ProviderSupport#inlinesValues` reports (`vendor/40` R-VND-28).
There every filter value binds as an explicit statement parameter by R-FLT-21's operator rule, through the same
`@EngineFacing` helper: the comparisons (`eq`, `ne`, `gt`, `gte`, `lt`, `lte`), `between` and `range` bounds, every
`in` and `notIn` element in every chunk (R-FLT-09), the `like` pattern, the `eqIgnoreCase` and `likeIgnoreCase` value
(lower-cased in Java as R-FLT-07 states, or the binder's `lower(?)`), and the filters of a sub-select or `EXISTS`
(R-FLT-17), whichever group (`where`, `having`) holds them, the raw operands of `coalesce`, `nullIf`, the arithmetic
nodes and `concat` (typed as `api/10` R-COL-18 says) and the values of the null-safe forms included (D-402). A value
compared with a `coalesce`, `nullIf`, `round` or aggregate over a column is typed by the column the provider infers
from (D-402 says which). A value compared with, or given beside, an expression that is or holds a `CASE` (reachable
through `coalesce`, `nullIf`, `round`, `CASE` or an aggregate) is `MQ1502` where a column the expression reads in a
result or a fallback, a `when` condition's aside, converts (D-402).
Where the provider's `OperandBinder` types by the column's
expression the parameter is the binder's, typed by the column's mapping, so a `@Convert` value, an enum and a mapped
`Boolean` bind as stored (D-170); with no binder, or where it declines, only a `String`, a `java.lang` or `java.math`
number or a `java.time` value binds, and anything else (an enum, a `Boolean`, a `UUID`, an array, a `@Convert` value)
is `MQ1502` before any statement, naming the filter and the column. `MQ1502` is a `ModelQueryDefinitionException`; for
a value given at call time it reports input the installation can't bind rather than a bad definition (D-177). The
engine's own inputs bind by the same rule, `MQ1502` naming the key, cursor, fetch key or assignment and its column: each
key of `one(q, key)`, `byKeys` and a primary-key-first page, each fetch-plan round key, each keyset cursor value
(`engine/21` R-PAG-17), and each value an update assigns, a configured write assignment's (`R-WRT-49`) and the expected
version included. A to-one written by id binds its reference as a parameter typed by the target entity, whose class
alone gives its mapping, not through the binder (D-178). A path whose later statements bind keys or cursors read from
its own rows, a primary-key-first page's step 2, a fetch plan's child rounds, a keyset export or a chunked write, checks
their types by the rule before its first statement, so it refuses before any statement and whatever the rows. Under the
default setting a filter renders as before, `cb.equal(path, v)` and its kin, which already bind `?`: no SQL changes and
the binder is not asked. The filters of a delete and of an insert-select's source bind by the same rule, as does a
conflict update's `where`, whose parameters the executor binds on each insert statement, and a source's CTE body, whose
parameters the statement registering it binds (`api/17` R-SRC-12, D-179); an insert's typed values and an
insert-select's assignment columns already bind. Structural literals are not input values and stay as rendered:
`like`'s `ESCAPE '\'`, a discriminator restriction, SQL `NULL`, a user's own `cb.literal` or `Expr.constant`, a source
branch's tag and a conflict arbiter's predicate, whose text a partial unique index must match (`api/14` R-WRT-52); a
tag compared by a keyset cursor is input and binds (AC-FLT-35, AC-FLT-36).

**R-FLT-09** Lists longer than `VendorProfile.maxInListSize()` render as `col IN (…) OR col IN (…)`, in chunks of at
most that many values in the given order, and `notIn` as an AND of `NOT IN` chunks, ORed once with `col IS NULL` so
NULLs still match (R-FLT-04). An empty list keeps its R-FLT-02 meaning. A query's own statement is never split across
statements, which would merge their rows in memory: a list with more values than `maxBindParameters()` throws `MQ1306`
naming the column when the query is built, and a statement whose binds only together pass that limit, through several
filters, `having`, keyset or `SET` values or a `QueryCustomizer`'s, throws `MQ1307` naming the model, or a write's
entity, before it runs, asking for a narrower filter (INV-5, D-80). The statement check counts the query parameters JPA
reports, as the `vendor/41` R-PRF-11 clamp does: a literal the provider renders inline takes none, an embeddable-valued
parameter counts once though it binds several, and a row limit or offset the provider binds is not counted, so a
statement at the limit can still fail in the database. A keyset statement, which is a keyset page, an export page or a
key-first write round, is checked up front for the worst cursor it can meet: its own binds plus k(k+1)/2 binds for k
keyset keys (all non-null) must fit `maxBindParameters()`, on the first page or round and on a `startAfter` round too,
so a run never fails after rows reached a sink or a round committed. That `MQ1307` says how many binds the statement
has of its own, how many the cursor can add, and that the query's own filters must narrow by at least that much or use
fewer keyset columns (D-82). Only library-built key lists are spread over several statements:
primary-key-first step 2 (`engine/21` R-PAG-07), bulk-write key chunks (`api/14` R-WRT-08) and the keys of
`byKeys(q, keys)` (`engine/20` R-EXE-13; chunked as step 2 without `primaryKeyFirstBatchSize`), each chunk at most the
largest power of two within the limits. The engine counts one bind per value; a provider that pads IN lists, such as
Hibernate with `hibernate.query.in_clause_parameter_padding`, binds up to the next power of two, which keeps a key chunk
within the limits but which a user's own lists must leave room for (`vendor/41`). A statement's chunk sizing counts an
expression's binds too, once per rendering (an `Expr.value` binds one, R-COL-26; a memoised expression renders once,
R-COL-19).

*Amended by D-348:* In a `firstPerParent` round the library also counts provider padding of the caller's
lists in both copies of the child filter, including any padding already counted by a key guard (R-FCH-27).

## 6. Joins created inside `or` and `not`

**R-FLT-10** *(was R14)* A join first needed inside `or` or `not` is resolved as LEFT. An INNER join created for one
branch would remove rows another branch should match. If the same path is already joined as INNER elsewhere in the
query, that join is reused, because those rows are already required. *(D-419)* A path declared `RIGHT` that a
term of the `or`/`not` reads itself keeps its type, so a row without a target is not listed, whichever branch it
matches: declare the path `LEFT` to keep it. A lifted one is `LEFT` (R-FLT-27).
If these reads would use different joins for the same step below an `INNER` step, refuse before execution
with `MQ1326` (R-FLT-27, D-431).
Use this resolved type for R-COL-04 and R-FLT-11 too. An `INNER` declaration alone cannot make a target
required under `or` or `not`. Move a read that requires the target outside the group. Put a condition on an
embeddable in the filter unless R-FLT-11 puts it in the sub-query's `WHERE`.

`notExists(subSelect, correlation)` is a negation like `not(g -> g.exists(subSelect, correlation))`: its lifted
outer joins follow this LEFT rule, including through nested path-exists scopes (R-FLT-27).

## 7. `exists` and sub-selects

**R-FLT-11** `exists(ITEMS_TABLE, inner)` renders `EXISTS (SELECT 1 FROM order_items i WHERE i.order_id = o.id AND
<inner>)`. Columns inside `inner` must sit on `path` or below it and are re-rooted to the sub-query; any other column
throws `MQ1302` naming the column. Aliased paths and `on(...)` conditions are carried into the sub-query. `path` must
be a join, else `MQ1304`. An `INNER` join directly off the correlated row, including through an
embeddable or a treat, keeps its condition in the sub-query's `WHERE` (R-FLT-10, D-426).

For each path `exists`, look for a custom predicate or operator through `and`, `or` and `not`, stopping
at the next sub-query. On a **proven route**, a custom scope finds the correlated row again before
any join (D-429). The route runs from the statement root through every enclosing path to that row.
Include the link from a parent to its `through` child. Every step must be a to-one, an embeddable,
a one-to-many, or a many-to-many mapped as `SetAttribute`, `CollectionAttribute` or a plain
`ListAttribute`. A list qualifies only if `Attribute.getJavaMember()` returns a readable
`AnnotatedElement` without `@OrderColumn`. A many-to-many map, an indexed list, a list with an
unreadable member, an element collection or a treat breaks the proof. D-429 describes the limit
for ordering supplied only by XML or a provider setting.

Equate another root to the enclosing root, follow the same path and match the reached row and every
entity reached by a to-many step. A callback reading a join's parent must see that same parent.
This keeps optional joins and their conditions, including below an embeddable or beside an entity
join. If the statement treats its root in a filter, selection or order, keep the original correlation
regardless of term order. A sub-select inherits this flag and checks its own filters, including
the correlation. The preflight needs that root. Also keep the original correlation when
the route is unproven. D-406's lazy lookup still serves outer reads of a repeated entity. Match the
intermediate entities there only for a conditioned join on a proven route. An unconditioned typed
read keeps its SQL.

Refuse the following with `MQ1325` before SQL, after earlier errors have had precedence. Name the path or
column and what to change.

- In a custom scope on an unproven route, refuse a non-`INNER` side join left on the correlated row
  itself. On an element allow only a path step, an `INNER` to-one or an embeddable subject to R-COL-04.
  Require the target with `INNER` if it must exist, or test the element's own column. If `or` or `not`
  made an `INNER` join `LEFT`, advise moving the read outside that group.
- On an unproven route, refuse a conditioned join anywhere under the lazy lookup. Even in a typed
  test, `on(...)` can read a different link through a parent. Put the condition in the filter that
  reads the key or position. Keep unconditioned reads on the lookup.
- In any repeated test of the same element, a to-many read below it would join the collection on the
  enclosing statement. Drop the repeated test and name the path directly in the first element test,
  for example `exists(marks.pin.tagged, ...)`.
- After rendering the filters, reject a Criteria join the library did not make when its parent is
  the correlated row, an embeddable or a treat of it. This includes joins inside `on(...)` with
  only typed filters. Declare the path instead. A join below the path's own table is local and allowed.

A nested `exists` correlates to the enclosing `exists` path: on a path below it, to rows of
that child; on exactly the same path, to the **same child row**, so its filters narrow the row the enclosing `exists`
found rather than asking for another row of that path, whatever they read: an embeddable, a custom predicate, or a path
below it joined `LEFT` *(D-406)*. An `exists` that joins no table, nested so or on an embeddable, has the enclosing
query's root entity as its `from`, `exists (select 1 from orders o2 where o2.id = o.id and <inner>)`. A nested `exists`
under an `exists` whose path holds a treat correlates on a treated node and is `MQ4016` (D-164).
A wrapped term inside `exists` is `MQ1316` (R-SPR-20). Put an independent parent condition outside `exists`.

**R-FLT-12** `exists` and sub-selects join nothing on the outer query, except a to-one path below an entity join, which
is a `LEFT` join there and repeats no row (`engine/20` R-EXE-16, D-405). So `count` and export need no distinct or
dedupe work (`engine/20` R-EXE-04). `exists` is the preferred form for "has a child matching X".

**R-FLT-15** *(D-112)* **A sub-select is one column of another root.** `SubSelect.of(column)` selects `column` from
the root its path starts at, any entity, the outer root's own included; `where(filters)` adds filters on that root,
recorded once, and each of their columns must start at that root, else `MQ1003` at definition. A `SubSelect<S, C>` is
immutable and may be a constant (INV-9). It has no order, limit, grouping, second column or aggregate, and is never
skipped, even when every one of its own filters was skipped; skip it with `when`. It is not named `SubQuery`, which
differs from `jakarta.persistence.criteria.Subquery` only by case.

```java
static final SubSelect<RefundView, Long> REFUNDED = SubSelect.of(QRefundView.ORDER_ID)
        .where(f -> f.eq(QRefundView.STATUS, "DONE"));

.where(f -> f.notIn(QOrderView.ID, REFUNDED))
```

`in(column, sub)` and `notIn(column, sub)` take a `ScalarField<M, C>` and a `SubSelect<?, C>` with the same,
invariant `C`, so a `Long` column against an `Integer` sub-select does not compile; two columns that do not store
their values alike (`api/10` R-COL-14) are `MQ1001` at definition, as for `compare`.

```java
public final class SubSelect<S, C> {                                   // @Incubating, immutable
    public static <S, C> SubSelect<S, C> of(ColumnField<S, ?, C> column);  // FROM the column's path root
    public SubSelect<S, C> where(UnaryOperator<Filters<S>> filters);      // replaces; recorded once, here
    public ColumnField<S, ?, C> column();
    public TableField<?, ?> root();
    public List<Condition> conditions();                                  // its own where
}
public final class Outer<M, S> {                                       // @Incubating, built by the DSL only
    public <T, C> ColumnField<S, T, C> column(ColumnField<M, T, C> outerColumn);
    public static Optional<ColumnField<?, ?, ?>> referenced(SelectField<?, ?> column);   // api/16 R-INS-08
}
```

`S` is the inner column vocabulary: a generated model's columns, or the entity class for hand-written columns
(`ColumnField.of(Entity.class, …)`). `exists` infers `S` from `rows` before it types the lambda, so implicit lambdas
work, and an outer column passed where an inner one is expected does not compile unless `S` is `M`; then `MQ1309`
catches a correlation that lifts nothing.

**R-FLT-16** *(D-112)* **`in` and `notIn` over a sub-select.** `in` renders `col IN (SELECT s.c FROM … WHERE …)`.
`notIn` renders `(col NOT IN (SELECT s.c FROM … WHERE … AND s.c IS NOT NULL) OR col IS NULL)`: a NULL among the
sub-select's values never empties the result, and rows whose column is NULL match (R-FLT-04), the same rows as a
`notExists` correlated on equality. An empty sub-select keeps R-FLT-02's meaning: `in` matches nothing, `notIn` every
row. An embeddable-valued column on either side throws `MQ1312` at first resolution, because row-value `IN` is not
portable (INV-6). On PostgreSQL the user guide advises `notExists` for a large sub-select.

**R-FLT-17** *(D-112)* **Correlated `exists`.** `exists(sub, (s, outer) -> …)` and `notExists(...)` render
`EXISTS (SELECT 1 FROM <root> s WHERE <sub's filters> AND <correlation>)`; the sub-select's column is not rendered.
`outer.column(c)` lifts a column of the enclosing query's model into the sub-select's vocabulary, so it goes wherever
a column of `S` goes (`compare` against an inner column, `eq` against a value) and `or`/`not` mix inner and outer
conditions; an `add(...)` resolves it through its `JoinContext`, and a
nested `exists(path, …)` inside the correlation may use it (exempt from `MQ1302`).

```java
// AuditEntry has no association to Order
.where(f -> f.exists(SubSelect.of(QAuditView.ID), (s, outer) -> s
        .compare(QAuditView.ENTITY_ID, EQ, outer.column(QOrderView.ID))
        .or(g -> g.compare(QAuditView.ACTOR, EQ, outer.column(QOrderView.OWNER)),
            g -> g.isNull(QAuditView.ACTOR))))
```

- The lifted column may sit on the outer root or a to-one join path below it (R-FLT-27, D-150), a `through` child's
  join included as a base (D-100). A path starting at another root is `MQ1311` at definition, and so is an entity
  join's own column, which no sub-query can correlate portably *(D-406)*: lift a column of a to-one path below the
  entity join, or of the root. Cardinality is checked at first resolution.
- The correlation must record at least one lifted column, else `MQ1309`, so R-FLT-01 skipping never empties it.
- A lifted column resolved outside the correlation it was made in, or lifted through two sub-select levels, throws
  `MQ1310`.
- `named(...)` on a lifted column keeps the lift. `withTable(...)` on one throws `MQ1310`, since a lift reads the outer
  query's own table: re-root the outer column before lifting it (D-403).
- Lifted columns resolve through the sub-select's link to its outer query, so a sub-select over the outer root's own
  entity is unambiguous.

`in` and `notIn` are never correlated (use `exists`); a sub-select is never compared as a scalar and never used in
`having` (R-FLT-14).

**R-FLT-18** *(D-115)* **An expression is an operand.**
- Every operator takes a `ScalarField` where it took a column, and `compare` one on each side.
- The skip, NULL (R-FLT-04: `expr <> ? OR expr IS NULL`), escaping, chunking and join rules apply unchanged. An
  expression has no converter, so values bind as given.
- Its columns are checked as columns are: `MQ1302` outside an `exists` path, `MQ1003` in a sub-select's `where`; a
  lifted column inside it counts for `MQ1309`.
- A sub-select still selects a column only.

**R-FLT-19** *(D-128)* **`in` and `notIn` against operands.** Fixed-arity field forms put an expression in the set:

```java
<C> Filters<M> in(ScalarField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second);
<C> Filters<M> in(ScalarField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second,
        ScalarField<M, C> third);
// and the same two for notIn
```

- `in` renders `column IN (first, second[, third])`; `notIn` renders `column NOT IN (first, second[, third]) OR column
  IS NULL`, so rows whose column is NULL match, exactly as the value form does (R-FLT-04, R-FLT-02).
- An operand is a `ScalarField` of the column's own model and type, so an `Expr.constant` puts the literal the
  planner must see in the set (`api/10` R-COL-18, R-COL-27) and a mismatched operand, or one of another model, does
  not compile. The operands record as the condition's `operands()` under `IN_FIELDS`/`NOT_IN_FIELDS`, and `values()`
  is empty (`api/16` R-INS-09).
- Each operand must store its values as the column does (R-COL-14), and if either field has a converter, also match
  the column's underlying boxed attribute type. The factory raises `MQ1001` on a mismatch even without a
  `QueryParam`. Use fields stored alike.
- For `notIn`: (a) a NULL-valued operand makes `NOT IN` unknown for every row, so only rows whose column is NULL
  match; (b) the `OR column IS NULL` can stop a partial index's predicate from matching, so for a plain `NOT IN` use
  `not(g -> g.in(col, a, b))`.
- There is no `Optional` form and no `List` form: a raw `List` would bind to `in(column, Collection)` (R-FLT-02), and
  an `in(column, List.of(a, b))` of fields reads as the value form's `Collection<? extends C>`. There is no varargs
  form, because an interface method cannot carry `@SafeVarargs` (D-87).

**R-FLT-27** *(D-150)* **Lifted to-one paths.** In `exists`/`notExists` and `Correlated` columns, a lifted column may
sit on the outer root or a to-one path at any depth. A path crossing a to-many join is `MQ1311` at first resolution,
before any statement executes (INV-5). A `through` child's join is the base, so only joins below that base are checked.
The outer query's `JoinContext` resolves the path and reuses the join a selected column would use, including its
`ON` and join type, except that a `RIGHT` step is a `LEFT` join: a lift drops and adds no row of the outer query
*(D-406)*. When the outer query's own selection, order, grouping or filters need that `RIGHT` join, the lift shares it,
whichever comes first, and so it does when the outer query is itself a correlated or an `in(...)` sub-select, or an
insert-select's source *(D-407)*. In a path `exists` the order makes no difference either: its sub-query keeps the
enclosing row alone, never a row a `RIGHT` join adds. A count, a page or an export reads a selected or ordered value's
path, of any depth, by the join `list` reads it by, and adds none (`engine/20` R-EXE-05). Beside a `joinFilter`
on the same path declared `LEFT`, a lifted `RIGHT` path is `MQ1912` (D-194). Joins needed only inside `or`/`not` or
sub-select `notExists` are LEFT (R-FLT-10), including when the lift is inside nested path-exists scopes. The
sub-query calls `Subquery#correlate(outerJoin)` and reads the column from the correlated join. It never joins off a
correlated root or reads a bare outer join path: either can lose the outer `ON` (D-112, D-150).

*(D-431)* A lifted column must see the same value as a direct read of the step. Refuse with `MQ1326` when
an `or` or `not` reads a `RIGHT` step below an `INNER` step and the lift resolves that same step as `LEFT`,
in either order. A shared join remains valid. This applies to selected counts and sub-query filters, also
inside a sub-select or insert-select source. A direct read can separately require the root proof of R-EXE-16.

Equality with a NULL lifted value matches no row: correlated count is zero and exists is false.
`isNull(outer.column(...))` matches as written. An outer root that is a source is allowed and renders
`correlate(cteRoot)` (R-SRC-10). A sub-select whose own root is a source is `MQ1909` at first resolution.

**R-FLT-28** *(D-154, D-158)* **Filtering by entity type.** `Filters` gains, all `@Incubating`:

```java
<T> Filters<M> ofType(TableField<?, T> table, Class<? extends T> type, Class<? extends T>... more);
<T> Filters<M> ofType(TableField<?, T> table, Collection<? extends Class<? extends T>> types);
<T> Filters<M> ofType(TableField<?, T> table, Optional<? extends Collection<? extends Class<? extends T>>> types);
// and notOfType with the same three forms
```

- **Instance-of.** `ofType(ROOT, CardPayment.class)` keeps rows whose node is a `CardPayment` or one of its entity
  subtypes. It renders `TYPE(table) IN (...)` over every concrete entity the persistence unit's
  `Metamodel#getEntities()` maps whose Java type is assignable to a listed type, in class-name order, so a grandchild
  and a subtype mapped in `orm.xml` count, and an abstract type keeps its concrete subtypes. The engine reads the list,
  not the provider (`vendor/40` R-VND-26); the executor hands the metamodel to the build through
  `RenderOptions#withMetamodel`. `eq(Expr.typeOf(...), type)` (`api/10` R-COL-36) matches the exact class only.
- **`notOfType`** is its negation, `TYPE(table) NOT IN (...)`. Over a node reached through a LEFT join it also keeps
  rows whose join is absent, as `notIn` keeps NULL (R-FLT-04, D-5): it renders
  `CASE WHEN TYPE(table) IN (...) THEN 1 ELSE 0 END = 0`, whose unknown `IN` falls to the `ELSE`, not an `OR` (D-203).
- **Empty forms.** An empty `Optional` skips the filter (P-3, R-FLT-03). An empty collection is "none of these
  types" (R-FLT-02): `ofType` keeps no row and `notOfType` keeps every row, and neither reads a type, so neither needs
  a renderer. A null type, collection or varargs array is `MQ1301`.
- **Typing and refusals.** A type that is not the node's entity or one of its subtypes does not compile. A type the
  metamodel doesn't map as an entity, or (through a raw call) one outside the node's hierarchy, is `MQ1106` before
  any statement and at first resolution. Without the provider's `TreatRenderer` a non-empty form is `MQ4014`. Over a
  treated node, a treat of the root or a downcast join, a non-empty form is `MQ4016` before any statement, as `typeOf`
  over it is (R-COL-36). Inside
  `exists(path, ...)` or a sub-select's `where`, the node must sit on the path or the sub-select's root (`MQ1302`,
  `MQ1003`), as a column must.
- **An unmapped discriminator value.** A row whose discriminator value no entity maps is kept by `notOfType`, whose
  `NOT IN` doesn't name it, and dropped by `ofType`.
- **No `@SafeVarargs`.** An interface method cannot carry it (D-87), so a varargs call may warn of an unchecked
  generic array; the implementation only reads the array (D-158).
- **Recorded.** Each records `Condition.Kind#OF_TYPE` or `#NOT_OF_TYPE` (`api/16`), its `column` the node's
  `Expr.typeOf` and its `values` the types as passed.
- **Sites and narrowing.** Each is a `TYPE` site (R-VND-26): `{PREDICATE, TYPE}`, and over a LEFT-joined node
  `notOfType`'s `{PREDICATE, NEGATED, NULL_TEST, DISJUNCTION, LEFT_JOIN, TYPE}`. A non-empty `ofType` that is a
  top-level conjunct of a select statement's own `where` (not under `or`, `not`, a `CASE`, `add(...)` or in a
  sub-select) declares a `TYPE_RESTRICTION` `ExpectedNarrowing` of its node to the rendered classes, a narrowing that
  loses no row the filter keeps (D-157, D-158). `typeOf` and `ofType` alone make no treated statement
  (`api/10` R-COL-35).

**R-FLT-29** *(D-185, `@Incubating`)* **Null-safe equality.** `notDistinctFrom(column, value)`,
`notDistinctFromColumn(column, other)`, `distinctFrom(column, value)` and `distinctFromColumn(column, other)`, each
value form with an `Optional` twin.

- **Names.** A bare `notDistinctFrom(COL, null)` fits the `(ScalarField, C)` and the `Optional` overload alike, as
  `eq(COL, null)` does, so the null literal is written `(String) null` (or any typed `null`); the column forms are
  `...Column` so a `ScalarField` operand never competes with a value.
- **A value operand resolves when the filter is added.** A non-null value renders `col = ? AND col IS NOT NULL`, a
  `null` one `col IS NULL`; `distinctFrom` renders `col IS NULL OR col <> ?` and `col IS NOT NULL`. All four are
  two-valued, so they stay correct under `not(...)` (R-FLT-05, INV-5), where `not(eq(...))` drops a NULL row. The §1
  `MQ1301` rule and AC-FLT-02 do not apply to a `null` here; an empty `Optional` still skips (R-FLT-13). The value is
  converted as `eq`'s is (R-FLT-06).
- **Two operands** render the two-valued portable form
  `(a = b AND a IS NOT NULL AND b IS NOT NULL) OR (a IS NULL AND b IS NULL)`, and `distinctFrom` its `NOT`. Columns
  that do not store their values alike are `MQ1001` (R-COL-14), as `compare`.
- **Native form.** Where `VendorProfile#nativeNullSafeEquality()` (R-VND-29) is `true` (MySQL, H2) and the provider has
  `ProviderSupport#nullSafeEquality()` (R-VND-30), the two-operand form renders the database's own operator
  (`<=>`, `IS NOT DISTINCT FROM`); PostgreSQL and a provider without the hook render the portable form, and a vendor
  answering `true` with no hook is not an error. The value form is the same everywhere.
- **Recorded.** `Condition.Kind#NOT_DISTINCT_FROM`, `#DISTINCT_FROM`, `#NOT_DISTINCT_FROM_COLUMN` and
  `#DISTINCT_FROM_COLUMN` (`api/16`): `column` and the value as passed, none for a `null`, or `right` for the column
  forms.

**R-FLT-32** *(D-319, D-322)* `@Incubating Filters.isolated(label, root, condition)` adds one labelled
`CUSTOM` term with the label rules of `add` (R-INS-03). It takes a `TableField<E, E>` and a
`BiFunction<Root<E>, CriteriaBuilder, Predicate>`. A non-root table field is `MQ1316` when the term is added.
The term renders through `JoinContext.wrap` (R-SPR-19, R-SPR-20). Its joins cannot multiply the outer rows
or remove another `or` operand's rows. Joins within one condition keep their usual semantics. Put conditions
that must match the same joined row in one term. A `not` inside the condition drops UNKNOWN rows, while
`Filters.not` around the term keeps them (R-FLT-05).
One executor call can render the callback several times, including on later pages of a keyset export.
Build the same predicate on each render. Snapshot mutable and time-dependent inputs before execution and
never branch on the invocation count. A predicate that changes across pages can skip or repeat rows.
Each render builds fresh Criteria nodes (INV-9, D-24, R-SPR-19).

**R-FLT-30** *(D-318, D-320)* **Request syntax.** In `model-query-jpa`,
`@Incubating RequestFilters.over(allowed, converter)` binds names from `allowed.filterNames()` (R-COL-24).
`bind(Map<String, ? extends List<String>>)` returns a fragment for `Filters.apply` that ANDs all terms.
It skips `page`, `size` and `sort` by default. `reserving(String... keys)` returns a new binder replacing those
keys. *Amended by D-374:* when the allow-list holds a filter named like a reserved key, `bind` raises `MQ1324` on
every call, an empty map included, naming the filter and both fixes, `reserving(...)` and `FieldIndex.only(...)`.
`over` and `reserving` do not raise it. It is an application error, not in `requestErrors()`. `bindValues` reserves
nothing. Every other key must bind. Unknown and excluded names get the same message without a list of allowed names.

A key is `name` or `name[op]`. Only a final bracketed operator qualifies the name, so `total.gte` is a name and
`total[gte]` a comparison. Clients can percent-encode brackets as `%5B` and `%5D` where raw brackets are rejected.
Operators are `eq` (default), `ne`, `in`, `notIn`, `gt`, `gte`, `lt`, `lte`, `like` and `isNull`. Repeated values or
comma lists turn `eq` and `in` into `in`, and `ne` and `notIn` into `notIn`. A literal comma cannot be expressed.
Other operators take one value. `like` matches a substring with literal `%` and `_` (R-FLT-06). `isNull=true`
tests for NULL and `isNull=false` for a non-null value.

**R-FLT-31** *(D-318, D-320, D-321)* **Request types and errors.** Except for the flag of `isNull`, each value
passes through `RequestFilters.ValueConverter.convert(raw, type)` with the column's boxed Java `type()`. For a
JPA-converted column this is the attribute type. The binder checks the result with `type.isInstance` and calls
the corresponding typed `Filters` method so the fragment renders exactly as the hand-written filter.
`ValueConverter.standard()` handles strings, enum names, primitive and boxed numbers, Boolean (`true` or `false`),
UUID, BigDecimal and ISO values for `LocalDate`, `LocalDateTime`, `LocalTime`, `Instant`, `OffsetDateTime`,
`OffsetTime` and `ZonedDateTime`. Other non-enum `java.time` types (such as `Duration` or `YearMonth`) raise
`MQ1320` with the standard converter; `java.time` enums such as `DayOfWeek` and `Month` convert by name.
A lambda can supply application conversions.

*Amended by D-380:* a `BigDecimal` or `BigInteger` with more than 1,000 digits, or a scale outside -1,000..1,000, is
`MQ1320`, whether a converter returns it, `bindValues` receives it or an exact conversion makes it. For a column of
either type, a text longer than 2,100 characters is `MQ1320` before the converter is called.

`bind` raises `ModelQueryDefinitionException` before execution. `RequestFilters.requestErrors()` contains exactly
the following codes. Messages quote at most 64 characters of client input and escape control characters.

- `MQ1318` for an unknown or excluded name.
- `MQ1319` for malformed brackets, trailing junk, an unknown operator, an empty value or list element, multiple
  values for a single-value operator or an `isNull` flag other than `true` or `false`.
- `MQ1320` for a missing converter, a conversion failure, a null result or a result of the wrong type.
- `MQ1321` for `like` on a non-String or a range comparison on a non-`Comparable` type.

**R-FLT-33** *(D-332)* **Typed request filters.** `@Incubating RequestFilters#bindValues(Map<String, ?>)`
binds a tree eagerly over the same allow-list and operators as R-FLT-30. A field entry is
`{ name: { op: value } }`. `in` and `notIn` take non-empty lists, `isNull` takes a Boolean and other operators take
one scalar. Nulls and empty strings are invalid operands and list elements (`MQ1319`). Strings keep literal
commas. No key is reserved by default or by `reserving`.
Each of `and`, `or` and `not` names a group unless it remains on the allow-list after exclusions, in which case
it names a field and requires an operator object.

Terms in one object are ANDed. `and` and `or` take lists of objects and `not` takes one object. The resulting
fragment is one group for `Filters.apply`, ANDed with the application's terms even when the client supplies
an `or`. More than eight nested groups or more than 64 operator terms across the tree raises `MQ1319`.

An instance of the field's boxed `type()` binds unchanged. Otherwise a String goes through the configured
`ValueConverter` and an integral or decimal number converts to a numeric type only when exact. R-FLT-31's
message limits and codes apply. Unknown or excluded names raise `MQ1318`, malformed shapes `MQ1319`, failed
or inexact conversions `MQ1320` and operators incompatible with the field type `MQ1321`.

## 8. Custom operators

**R-FLT-20** *(D-167, D-168, `@Incubating`)* **`FilterOperator` and `op`.** A `FilterOperator<C, V>` is a named,
immutable `core` definition (INV-9) built by `FilterOperator.of(name, renderer)`, whose value is of the column's own
type (`FilterOperator<C, C>`), or `of(name, valueType, renderer)`, whose value is a `V` (`rfc/0017` §1) and is never converted, unlike
`of(name, renderer)`'s (R-FLT-21): on a `String`-to-`String` `ColumnConverter` column the two bind differently, so use
`of(name, renderer)` when the value is a column value. An array value is copied when the filter is added
(`api/16` R-INS-13). Each of
`requiringAttribute(type)`, `requires(feature)` and `preparing(prepare)` returns a new instance that replaces that
setting, so an operator belongs in a constant, never built at a call site. A null or blank name is `MQ1301`; the name
is for logs, inspection and messages only, and two definitions with one name are two operators.

```java
<C, V> Filters<M> op(FilterOperator<C, V> operator, ScalarField<M, C> column, V value);
<C, V> Filters<M> op(FilterOperator<C, V> operator, ScalarField<M, C> column, Optional<? extends V> value);
<C, V> Filters<M> op(FilterOperator<C, V> operator, ScalarField<M, C> left, ScalarField<M, V> right);
// Having gains the same three over AggregateField (api/13)
```

- **The renderer** (`OperatorRenderer`) gets an `OperatorContext` (its `cb()`), the column's expression as `left` (of
  the attribute's type on a converted column, D-37) and the operand as `right`: the engine's bind parameter in the
  value form, the right field's expression in the field form. It never sees the value, and must use the `right` it is
  given and never capture a value (`cb.equal(left, someValue)`, `cb.literal`), which a provider may inline (R-FLT-08). The one
  exception is the catalogue's `fullTextMatch` configuration, a validated identifier and definition text (D-173).
  It runs at build time; returning `null` or throwing a `RuntimeException` is `MQ1313` naming the operator and the
  column, the exception as the cause, before any statement. A `ModelQueryException` it throws keeps its own code.
- **`requiringAttribute(type)`** refuses, with `MQ1001` when the filter is added, a column whose attribute type (the
  converter's attribute type on a converted column, R-COL-14; the aggregate's type in `having`, R-AGG-04) is not a
  `type`.
- **`requires(feature)`** names an `OperatorFeature` (`ILIKE`, `REGEX_MATCH`, `ARRAY_CONTAINMENT`,
  `JSONB_CONTAINMENT`, `FULL_TEXT`) the vendor and the provider must both serve (`vendor/40` R-VND-23). When the filter
  is rendered, before any statement, the vendor's answer is checked first (`MQ4015`), then the provider's (`MQ4014`);
  rendered with no operator gate, such an operator is `MQ4014`. An operator that requires none is never gated.
- **Field form.** Both sides are fields of the query's model, as in `compare` (R-FLT-18); an expression on either side
  is an operand. For a `FilterOperator<C, C>`, two columns that do not store their values alike are `MQ1001`
  (R-COL-14), as `compare` refuses them. It has no `Optional` twin.
- **`Optional` form.** Empty skips the filter, with no join (R-FLT-01, R-FLT-03).
- **Scope.** Inside `or`, `not`, `exists` and a sub-select an `op` behaves like any operator: a join it first needs
  inside `or` is LEFT (R-FLT-10), and a column outside an `exists` path is `MQ1302`.
- **Recorded** as `Condition.Kind#OPERATOR` (`api/16` R-INS-13).

**R-FLT-21** *(D-167, D-168, D-171)* **An operator's value.** In order, when the filter is added:
1. `null` is `MQ1301` naming the column; an `Optional`, a `Collection` or a `Map` is `MQ1502` naming the operator and
   the column (a `Collection` operand is an `IN`, and a `Map` has no portable binding).
2. For a `FilterOperator<C, C>` the value goes through a converted column's converter to the attribute's type
   (R-COL-14, D-37); for a `FilterOperator<C, V>` it is not converted.
3. `prepare` runs, if the operator has one, on the value step 2 gives, so on a converted column it builds on the
   attribute value, as `like` builds its pattern (R-FLT-06, D-171). Returning `null` or throwing a `RuntimeException`
   is `MQ1313`. A `FilterOperator<C, C>` with a `prepare` on a converted column whose attribute type is not the
   column's type `C` is `MQ1001`, since `prepare` takes a `C`.

Then, each time the filter is rendered, the engine binds it as a statement parameter through `JoinContext`, so every
statement that renders the filter binds it (the content query, the count, each export and keyset page, a sub-select
merged into its outer query) and it counts toward R-FLT-09's bind limit. The parameter is typed by the column's
attribute type (the `<C, C>` form) or by the declared `valueType` (the `<C, V>` form), never by the value's class
alone. With no `OperandBinder` (`vendor/40` R-VND-24), only a value whose binding doesn't depend on the column's
mapping binds: a `String`, a `java.lang` or `java.math` number, or a `java.time` value (D-168). An enum is not one of
them, `java.time`'s own `DayOfWeek` and `Month` included (D-402). Anything else, such as
an enum, an array, a `Boolean` or a `UUID`, is `MQ1502` naming the operator and the column, before any statement: a
parameter typed by class binds a `STRING` enum by ordinal and a `@Convert` value not at all (`rfc/0017` spike finding
1), and a `Boolean` mapped to `'Y'`/`'N'` or a `UUID` stored as `char(36)` matches nothing.
With a binder, the `<C, C>` form's parameter is the binder's, typed by the column's mapping, so an enum, an array or a
converted value binds; the `<C, V>` form, which no column types, keeps the no-binder rule (D-169), and so does a column
expression the binder declines to type by, unless R-FLT-08 types it by a column or refuses it (D-402)
(`OperandBinder#typesBy`; Hibernate's types a path or an aggregate over one,
not a function of a column, D-170). The rule is one `@EngineFacing` helper, `ValueOperands#valueOperand`, which
R-FLT-08's filters share under inline value handling (D-177).

**R-FLT-22** *(D-167)* **NULLs and negation.** An operator renders as its renderer builds it, with no `OR col IS NULL`
added: a NULL column or operand makes it unknown, so the row doesn't match. `not(g -> g.op(...))` is plain `NOT (…)`
(R-FLT-05) and also drops the NULL rows. R-FLT-04's NULL rule for `ne` and `notIn` doesn't apply.

## 9. Scope

**R-FLT-13** *(was R15)* Filter values never change a query's meaning by accident: empty `Optional` skips; an empty
collection means "none"; negation includes NULLs; `like` input is escaped; long `IN` lists are split.

**R-FLT-14** `Filters` builds `WHERE` predicates only. Conditions on aggregates go through `having(...)`
(`api/13` §3), never through `Filters` and never through `QueryCustomizer`.

## 10. Acceptance criteria

| ID | Criterion |
|---|---|
| AC-FLT-01 | Every operator behaves identically in value and `Optional` form on every Tier-1 vendor. |
| AC-FLT-02 | A value-form filter with `null` throws `MQ1301` naming the column (but for `notDistinctFrom` and `distinctFrom`, AC-FLT-37); an `add(...)` predicate returning `null` throws `MQ1305` (§1). |
| AC-FLT-03 | An `or` whose every branch was skipped disappears; the query returns the same rows as one without it (R-FLT-01). An `or(List.of())` renders `FALSE` and returns no rows (R-FLT-01, D-92). |
| AC-FLT-04 | `exists(path, inner)` with every inner filter skipped is skipped; `exists(path)` still renders (R-FLT-01). |
| AC-FLT-05 | `in(col, List.of())` returns no rows; `notIn(col, List.of())` returns every row (R-FLT-02). |
| AC-FLT-06 | `ne` and `notIn` include rows where the column is NULL (R-FLT-04). |
| AC-FLT-07 | `like` with `%`, `_` and `\` in the value matches those characters literally (R-FLT-06). |
| AC-FLT-08 | An `IN` list above the vendor limit is split and returns the same rows as an unsplit one (R-FLT-09). |
| AC-FLT-09 | An `or` branch over a LEFT-joined column keeps rows that have no joined row (R-FLT-10). |
| AC-FLT-10 | A column outside the `exists` path throws `MQ1302`; a root as the path throws `MQ1304`; an aliased path works inside `exists`; a nested `exists` on the same path tests the same child row (R-FLT-11). |
| AC-FLT-11 | `count` over a query using `exists` equals `count` over the equivalent join query with distinct (R-FLT-12). |
| AC-FLT-12 | `in(col, sub)` returns the rows whose column is among the sub-select's filtered values; an empty sub-select returns none; a sub-select over the outer root's own entity works (R-FLT-15, R-FLT-16, D-112). |
| AC-FLT-13 | `notIn(col, sub)` keeps the rows whose column is NULL, is not emptied by a NULL value of the sub-select, and returns every row for an empty sub-select (R-FLT-16). |
| AC-FLT-14 | `exists` and `notExists` over an entity with no association to the outer root, correlated on an outer-root column; an `or` mixing an inner and a lifted condition matches through either branch; a `through` child's query correlates to its join (R-FLT-17). |
| AC-FLT-15 | Sub-select typing and refusals, including a to-many lifted path (R-FLT-15..17, R-FLT-27). |
| AC-FLT-16 | With `in(sub)` and `exists(sub, …)`, `count` equals the list size, and keyset page, primary-key-first and export visit every row once; a bulk delete whose sub-select reads its target runs key-first on MySQL (R-FLT-12, R-WRT-11, INV-4). |
| AC-FLT-17 | Every operator, value and `Optional` form, over an expression operand, and `compare` between an expression and a column, return on every Tier-1 vendor the rows the same predicate written over a column computed in a view or in Java returns. `ne` and `notIn` over a nullable expression include its NULL rows. A skipped filter over an expression adds no join (R-FLT-18, R-FLT-04, R-FLT-03). |
| AC-FLT-18 | An expression over a column outside the `exists` path throws `MQ1302`. One in a sub-select's `where` over another root throws `MQ1003`. A correlation whose only lifted column sits inside an expression is not `MQ1309` (R-FLT-18). |
| AC-FLT-19 | A bulk update and a bulk delete whose `where` compares an expression change exactly the rows `list` returns for that filter, key-first on MySQL too (R-FLT-18, `api/14` R-WRT-11). |
| AC-FLT-20 | On every Tier-1 vendor, `in(col, a, b)`, `in(col, a, b, c)` and the same two for `notIn` return the rows whose column equals one of the operands, `notIn` also returns the rows whose column is NULL, and a `'` and a `\` in a constant operand round-trip. The statement inlines the operand literals, e.g. `in ('PENDING','FAILED')`. `var` infers the call, and operands of another model or type do not compile (R-FLT-19, R-COL-27). |
| AC-FLT-21 | A user operator and `ilike(mode)` filter on PostgreSQL and H2 on both lines: in value, `Optional` and field form, and inside `or`, `not`, `exists` and a sub-select; an empty `Optional` creates no join; the value is a bind parameter (SQL snapshot); on a `ColumnConverter` column `ilike` returns the rows `like` returns with the same mode, and a `FilterOperator<C, C>` with a `prepare` on a converted column whose attribute is not a `C` is `MQ1001`; on a `@Convert` attribute `like`, `ilike` and `likeIgnoreCase` bind the patterns R-FLT-06 states, on Tier 1 (R-FLT-06, R-FLT-20, R-FLT-21). |
| AC-FLT-22 | An operator's value is typed and converted correctly: with Hibernate's binder, on each served line, an enum (`STRING` and `ORDINAL`), a `@Convert` attribute, an array and a converted value bind typed by the column's mapping, the statement shows `?` with the default value handling and under `hibernate.criteria.value_handling_mode=inline`, and on MySQL a `STRING` enum over a `varchar` column and over a native `enum(...)` column each returns exactly its matching rows, never every row or none; `Having.op` over an aggregate of a path binds typed by the column's mapping, while over a function of a column, which Hibernate's binder declines (`typesBy`), an enum is `MQ1502` before any statement and a `String` binds by its class and returns exactly its rows; the binder refuses a node type its line doesn't expect with `MQ1502` (a test double for the node type), and `operands(emf)` is empty outside 6.6.x and 7.4.x; with no binder, an enum or an array value is `MQ1502`, a `Boolean` or `UUID` value is `MQ1502`, and a `String`, number or `java.time` value binds; a `FilterOperator<C, V>` binds `V` unconverted, and one with `requiringAttribute` over the wrong attribute is `MQ1001` (R-COL-14); a field form over two converted columns of different attribute types is `MQ1001`; a `null` through a typed variable is `MQ1301`, and a `Collection` value is `MQ1502` (R-FLT-21, `vendor/40` R-VND-24). |
| AC-FLT-23 | A renderer returning `null` and one throwing are `MQ1313` naming the operator and column, before any statement; a `ModelQueryException` thrown from a renderer keeps its own code (R-FLT-20). |
| AC-FLT-24 | The catalogue's `regexMatch`, `arrayContains`, `arrayOverlaps` and `jsonbContains` return the right rows on PostgreSQL. On H2 and MySQL each is refused before any statement: `MQ4015` with H2's and MySQL's profiles (the vendor check runs first); `MQ4014` with a custom profile that answers true and Hibernate's provider, which has no `mq_*` function there, and for `arrayOverlaps` on H2 never `Unknown data type`; an operator that requires a feature is `MQ4014` with no gate (`RenderOptions.portable()`), and a query with an `op` and a customizer passes `checkPhases`; `ilike` is `MQ4015` on MySQL with its profile, and `MQ4014` with a custom profile answering true there (the provider answers `ILIKE` by dialect), never the `lower(col) like lower(?)` emulation; `PortabilityCheck` reports each per target when the value is present, and an `op` with an empty `Optional` is not reported (R-FLT-20, `vendor/40` R-VND-23). |
| AC-FLT-25 | Inspection and matching: inspection records `OPERATOR` with the operator, column and unprepared value; `FilterMatchers.op` matches it, and a different operator with the same name doesn't; two queries sharing the constant are equal; `toString` prints no value (`api/16` R-INS-13). |
| AC-FLT-26 | `not(op(...))` and `op(...)` both drop rows whose column is NULL (R-FLT-22); `Having.op` filters groups; any `op` in an arbiter's `where` is `MQ1804` naming the operator at `build()`, a value-form `op` in a conflict update's `where` is `MQ1804` naming the operator on first execution, and a field-form one runs there; an `op` in `Expr.cases().when(...)` is `MQ1505` (R-FLT-22, `api/14` R-WRT-34, R-WRT-52, `api/10` R-COL-17). |
| AC-FLT-27 | Compile failures (P-2, as AC-FLT-15 and AC-FLT-20 have): a value of the wrong type; a field of another model; a `FilterOperator<String, String>` on an `Integer` column (R-FLT-20). |
| AC-FLT-28 | Lifted to-one paths in exists/notExists (R-FLT-27). |
| AC-FLT-29 | Lifted to-one paths in correlated columns and count statements (R-FLT-27, R-EXE-05). |
| AC-FLT-30 | Per strategy, `ofType` keeps a grandchild and an `orm.xml` subtype, accepts an abstract type, skips on an empty `Optional` and keeps no row for an empty collection; beside a treated read in one statement it runs, except on 6.6 `JOINED`, whose preflight refuses it (`MQ4016`) (R-FLT-28, D-158). |
| AC-FLT-31 | Per strategy, `notOfType` includes the rows of an absent LEFT join and, on `SINGLE_TABLE`, of a discriminator value no entity maps, which `ofType` drops and `typeOf` fails on; an empty collection keeps every row (R-FLT-28). |
| AC-FLT-32 | `fullTextMatch(config)` on PostgreSQL, both lines: returns the right rows for request text with spaces and punctuation (`acme corp`, a quote), with no database error; the statement renders the configuration as a literal and the text as `?` (SQL snapshot); a null, blank or non-identifier configuration (`english'`, `a b`) is `MQ1315` at the factory call, and two calls with one configuration return the same instance; it is `MQ4015` on H2 and MySQL with their profiles, and `MQ4014` with a custom profile answering `FULL_TEXT` true there; `PortabilityCheck` reports it per target (`vendor/40` R-VND-23). |
| AC-FLT-33 | Over a JPA `AttributeConverter` with Hibernate's binder, on both lines and Tier 1, under the default value handling and `hibernate.criteria.value_handling_mode=inline`: `eqIgnoreCase` and `likeIgnoreCase` in every `LikeMode` over the `SKU:` prefixing `@Convert` return the rows `like` with the same case returns (`ConvertedLikeTest`'s `likeIgnoreCase` misses become matches), the statement shows `lower(?)` and binds the converted value or pattern; the same over a path through a join and through an embeddable, over an auto-applied converter, and `Having.eqIgnoreCase` and `Having.likeIgnoreCase` over `min` and `max` of a converted column; Hibernate's `converts` is `true` there and `false` for a plain `String`, an `@Enumerated` enum and a declined expression (R-FLT-07, `vendor/40` R-VND-24, D-177). |
| AC-FLT-34 | `eqIgnoreCase` and `likeIgnoreCase` on a column without a converter, and on any column with no `OperandBinder`, render today's SQL, `lower(col) = ?` and `lower(col) like ?` with the value lower-cased in Java (SQL snapshots unchanged), and under the default value handling never ask the binder for a parameter (under inline value handling the lowered value binds by R-FLT-08); without a binder a converted column keeps R-FLT-07's limitation (R-FLT-07, D-177). |
| AC-FLT-35 | Under `hibernate.criteria.value_handling_mode=inline`, on both lines and Tier 1, with a `StatementInspector` that fails on a marker input value anywhere in the SQL text, a `between` bound, a function's argument and a later `in` element included, and classifies structural literals (`ESCAPE`, a discriminator, SQL `NULL`, a user's `cb.literal` or `Expr.constant`, a source branch's tag, a conflict arbiter's predicate) separately: the filter paths `comparison-eq`, `-ne`, `-gt`, `-ge`, `-lt`, `-le` (`distinctFrom` and `notDistinctFrom`, `R-FLT-29`, under `-ne` and `-eq`), `comparison-range` (`between`), `filter-membership` (`in`, later elements and chunked `in` included), `eq-ignore-case`, `like`, `ignore-case`, `subquery-filter`, `converted-enum` and `converted-Boolean` each bind their value and return the rows they return under the default setting (R-FLT-08, `vendor/40` R-VND-28, D-177). So do the key paths (`byKeys-chunk`: `one(q, key)`, `byKeys` chunks and primary-key-first pages over a `UUID`, decimal, timestamp and converted key), the fetch-plan round keys (`fetch-key`), the keyset cursors after and before (`keyset-UUID`, and decimal, timestamp, binary and a composite primary key's equality-prefix cursors, AC-PAG-28) and the update paths (`update-assignment`: assigned values, a to-one written by id, a configured write assignment and the expected version check), which return the rows, or write the rows, the default setting does. With no operand binder a mapping-independent key, cursor or assigned value, a `byte[]` cursor, a to-one reference and a numeric or `java.time` expected version still bind, while a `UUID` or converted key, a `UUID` or timestamp cursor, a `UUID` assignment and a `java.sql.Timestamp` expected version are `MQ1502` before any statement, a keyset export's before its first page reaches the consumer, and a primary-key-first page's `UUID` keys and a `UUID` fetch-plan round key before the first statement even when no row matches. So do the write and source paths: a delete's filters and key selection (`delete-filter`) and an insert-select's source predicate (`insert-select-filter`) bind and delete or write the default setting's rows, while typed insert values and insert-select assignment columns keep binding (`typed-insert-binds`); a conflict update's `where` value binds on every insert statement, a chunked insert's included, and writes the default's rows, an `Expr.value` or an operator's value form in it staying `MQ1804`, and an arbiter predicate stays the literal a partial unique index matches (`conflict-condition`); a source's CTE body values, a chained source's inner and outer bodies and a recursive walk's seed included, bind on the statement registering it, a list's and a count's alike, and a keyset page over a set-operation feed binds its cursor, the computed branch tag by a class-typed parameter (a keyset refuses an expression key, `MQ1208`) and the id, while the branches' own tags stay structural (`source-keyset`). So does a filter-only to-many join's semi-join (`semi-join-filter`, `engine/20` R-EXE-16), whose values bind on the statement that keeps its sub-query. So does an expression's raw operand (`expression-operand`, D-402): a `coalesce` fallback, a `nullIf` sentinel, a `plus`, `minus` or `times` operand and a `concat` operand on either side, selected, filtered, ordered by and grouped by with a `having`, returning the default setting's rows. Each of the 23 audited paths (RFC 0018 §C.2), the semi-join path and the expression-operand path names an existing covering test, which the inventory test checks. |
| AC-FLT-36 | Under the setting with a test `ProviderSupport` answering `inlinesValues` `true` and serving no `OperandBinder`: a `String` filter binds as `?`, and an enum filter is `MQ1502` naming the filter and the column before any statement; under the default setting both run as today (R-FLT-08, R-FLT-21, `vendor/40` R-VND-28). |
| AC-FLT-37 | `notDistinctFrom(col, (T) null)` renders `is null` and a non-null value `= ? and is not null`; `distinctFrom` renders both ways; each is two-valued, so under `not(...)` over a column with NULLs they return the rows the opposite operator returns, on every Tier-1 target and both lines (R-FLT-29). |
| AC-FLT-38 | Two operands match NULL to NULL and treat a one-sided NULL as distinct, on every vendor, in `where`, under `not(...)` and in a correlated `exists`; MySQL and H2 render the native operator, PostgreSQL the portable form, and a provider without the hook, or a vendor without the fact, the portable form with no error (R-FLT-29, `vendor/40` R-VND-29, R-VND-30). |
| AC-FLT-39 | An empty `Optional` still skips the null-safe filters and a null value throws no `MQ1301`; inspection records each operator with its value; a converter mismatch between two operands is `MQ1001` (R-FLT-29). |
| AC-FLT-40 | Every operator over String, enum, `int`, Integer, Long, BigDecimal, Boolean, UUID, LocalDate, LocalDateTime, Instant and OffsetDateTime matches its hand-written filter. |
| AC-FLT-41 | `customer.name[like]=ann%_` matches only the literal; `total[gte]=10` stays a range next to a field named `total.gte`. |
| AC-FLT-42 | `MQ1318` for unknown and excluded names alike; `MQ1319`, `MQ1320`, `MQ1321` for each listed malformed case; every code in `requestErrors()`. |
| AC-FLT-44 | A filter named like a reserved key makes `bind` raise `MQ1324` for every map, an empty one included, after `reserving(...)` too; `over`, `reserving`, `only(...)` without it and `bindValues` do not; `MQ1324` is not in `requestErrors()`. |
| AC-FLT-45 | A `BigDecimal` or `BigInteger` of exactly 1,000 digits, or scale ±1,000, binds; one past either bound is `MQ1320` from `standard()`, a custom converter, a typed `bindValues` value of the column's type or another, and `1e1000000000` and `1e-1000000000` as well; a text over 2,100 characters never reaches the converter (R-FLT-31). |
| AC-FLT-46 | Two columns that do not store their values alike are `MQ1001` in `compare`, both column forms of null-safe equality, `in` and `notIn` over fields and over a sub-select, a `FilterOperator<C, C>` and `having` over `min`/`max`: a model converter or `@Convert` against none or another, and `ORDINAL` against `STRING`, over embedded, to-one, element, treated and source columns. The same mapping, an expression and each case R-COL-14 lists as unseen pass; on every Tier-1 vendor and both lines two columns of one `@Convert` or model converter return the right rows, a sub-select's included (R-COL-14, D-373, D-397). |
| AC-FLT-47 | A `java.time` value that is an enum (`DayOfWeek`, `Month`) is `MQ1502`, with no operand binder and with one that declines the column, at the value and at a type-only check alike, while a `LocalDate` still binds (R-FLT-21, D-402). |
| AC-FLT-48 | `named` on a lifted column keeps the lift, so a self-correlated `exists` over a renamed lift returns the rows the correlation chooses; `withTable` and re-rooting under a join throw `MQ1310` naming what to do (R-FLT-17, D-403). |
| AC-FLT-49 | Under inline value handling, on both lines and Tier 1, a raw operand beside a nested `coalesce`, `nullIf`, `round`, `concat` or arithmetic expression over a converted `String`, `Boolean` or number, a `Boolean` and a `UUID` returns the default setting's rows and binds its values, in a `where` of a read and of an update. `eq`, `ne`, `in`, `notIn`, `like`, `between` and the null-safe forms comparing such an expression with no `CASE`, and a `having` over an aggregate of one, do the same. A value compared with, or beside, a `CASE`, or a `coalesce`, `nullIf`, `round` or aggregate over one, where a column the expression reads in a result or a fallback converts, is `MQ1502` on both lines: a `coalesce` of a converted column and a `CASE` over a plain one, a `CASE` in a `CASE`, a `CASE` with a raw first result, and a `having` over an aggregate of a `CASE` included. Over plain columns a `CASE` binds by class and returns the default rows, whatever its conditions read; a `Boolean` beside a `CASE` is `MQ1502` and a `String` beside a sub-query binds. With no operand binder a value over a nested expression reading a column is `MQ1502`, and a binder that throws from `converts` is `MQ1502` with the cause kept (R-COL-18, R-FLT-08, D-402). |
| AC-FLT-50 | On every Tier-1 vendor and both Hibernate lines, a lift restricts no row of the enclosing query and a nested `exists` reads the enclosing row, compared with native SQL. An entity join's own column is `MQ1311` where it is lifted, by `column` and `reference`; a to-one and an embeddable below it lift. A lifted `RIGHT` path keeps every row and adds none, from the root, below an entity join, in either step of a two-level path, with an `on(...)`, in a `through` child, a correlated child and a correlated column, and shares the `RIGHT` join the statement, a source body or a correlated sub-select reads itself, in either order; a `joinFilter` beside it is `MQ1912`. An `exists` nested on the enclosing path, to-one, to-many, embeddable or element, at two and three levels, returns the rows of its terms on that row: an embeddable's attribute, a nested one, a custom predicate, `or`, `not`, no terms, an `on(...)`, a `LEFT`, `INNER` or `RIGHT` path below, a treat and a `LEFT` path below the treat, in a `through` child and with an enabled `@Filter`. `list`, `first`, `one`, `byKeys`, `stream`, `count`, offset, keyset and primary-key-first pages and exports agree, the count over a treated root included, also when the selection reads as `LEFT` a path that a lift or an `or` inside a selected value declares `RIGHT` or `INNER`, of one, two or three steps, whose first steps a filter or another selected column reads `INNER`, and `count`, offset and keyset pages and exports when it is a treat or below one, and a write changes the rows the read returns (R-FLT-11, R-FLT-17, R-FLT-27, D-406). |
| AC-FLT-51 | On every Tier-1 vendor and both Hibernate lines, a lift and a filter reading one `RIGHT` path return the rows native SQL with one `RIGHT` join returns, in either order, in an `in(...)` sub-select under `or` and a plain `not`, in an insert-select's source, written unchunked and by keys, in the keys of an update and a delete, and in an `exists` and `notExists` on a path, from the root and below an entity join (R-FLT-27, D-407). |
| AC-FLT-52 | A custom predicate in `exists` keeps the enclosing row's `INNER` join conditions (R-FLT-11, D-426). |
| AC-FLT-53 | Custom predicates and operators keep the enclosing row and optional aliases (R-FLT-11). |
| AC-FLT-54 | A custom side read on an element obeys R-FLT-11 or fails with `MQ1325`. |
| AC-FLT-55 | A repeated element over a collection fails with `MQ1325`. The direct path works. |
| AC-FLT-56 | Raw joins on the correlation fail with `MQ1325`. Those below a path table work even in `on(...)`. |
| AC-FLT-58 | Typed repeated tests retain the rows and refusals of R-FLT-11, including rows through a plain many-to-many list. |
| AC-FLT-59 | Rejoining preserves association visibility and both parts of a composite key. |
| AC-FLT-60 | Updates, deletes and insert-selects with a custom `exists` affect the keys SQL finds (R-WRT-11). |
| AC-FLT-61 | The whole route, including a `through` link, distinguishes plain from indexed many-to-many lists and preserves each parent or refuses an unsafe join with `MQ1325`. |
| AC-FLT-62 | A root treat preserves the correlation in statements and sub-selects. |
| AC-FLT-63 | Refuse conflicting reads and unsafe collection filters before SQL. Proven cases keep their rows. |
| AC-FLT-43 | `RequestFilters` with `ValueConverter.standard()` and with a lambda converter, no Spring on the class path (INV-8). |

AC-FLT-52 compares reads and writes with native SQL on every Tier-1 vendor and both Hibernate lines. In a to-many
`exists` and `notExists`, a custom predicate reads an `INNER` to-one with an `on(...)`. Cases include two conditioned
steps (`INNER` then `INNER` or `LEFT`), an embeddable, a nested `exists`, a correlated sub-select, the same path in a
root filter, an `exists` under `or` and a custom predicate under `or` or `not`. The keys returned by `list`, both keyset
walks and exports, the count, and the rows updated and deleted agree with SQL (`CustomPredicateJoinConditionTest`).

AC-FLT-53 compares `isNull` and `isNotNull` with native SQL, including aliased and conditioned joins, nested
tests, an entity join, a sub-select, an embeddable, a `through` child, a fetch round, a correlated child's
correlation and an active `joinFilter`. AC-FLT-54 to 56, 61 and AC-COL-78 check `list` and
`count` before SQL and keep earlier errors. AC-FLT-58 crosses two and three levels, `INNER` and `LEFT`,
plain and conditioned targets, and `or`, `not` and `notExists` on H2. Of 144 cases, 96 compare rows with
native SQL (entity, embeddable, element and `through`) and 48 keep `MQ4016` (two tests of a treat).
AC-FLT-59 compares typed and custom filters with an enabled `@Filter`, an `@SQLRestriction`, an `IdClass`
and an `EmbeddedId`. AC-FLT-61 covers `exists` and `notExists` on indexed and plain links.
Compare nested custom null and presence tests with SQL for one-to-many maps, plain and indexed lists.
Check keys and parent columns, deep conditions and both null tests with a custom predicate inside,
outside or in both scopes. Include a to-one below a collection and the parent's link to a fetched
child. Link the same target twice on both plain and indexed many-to-many lists, directly and
through a child. On H2 the 768 combinations give 660 SQL matches, 60 `MQ1325` and 48 `MQ4016`.
Keep the 96 typed comparisons with rows, including the ten conditioned lookups through the
plain many-to-many list.
AC-FLT-55 checks typed and custom refusals and compares the direct collection path with SQL.
AC-FLT-56 compares raw joins below a path table with SQL for `LEFT` and `INNER`, null and presence
tests, `exists` and `notExists`, including a join made inside a path condition.
AC-FLT-62 covers both orders on `SINGLE_TABLE` and `JOINED`, including the preflight's existing
`MQ4016` for a disjunction on `JOINED` with the untreated path first, and either order on 7.4.
With the treated path first, check correlated `exists` and `notExists` over a sub-select and a treat
in both scopes. Keep the existing `MQ4016` for this disjunction on `JOINED` on 7.4.
AC-FLT-53 to 56 and 59 to 62 run on both Hibernate lines and all Tier-1 vendors.

AC-FLT-15 includes compile-failure cases for a mismatched `C` and another model's lifted column, and cases for
`MQ1309`, `MQ1310`, `MQ1311` (a path crossing a to-many join, checked at first resolution), `MQ1312` and `MQ1001`
(converted attribute types). A source-rooted sub-select is `MQ1909`, with no statement executed.

AC-FLT-21..27 are reserved by RFC 0017. AC-FLT-28 and 29 run on every Tier-1 vendor and both Hibernate lines.
AC-FLT-28 covers exists/notExists, a to-one path of depth two, a through child's join as the base, NULL equality
and an explicit lifted isNull, and LEFT joins inside or/not. AC-FLT-29 covers a correlated column lifting a to-one
path, zero count and false exists for a NULL lifted value, and a source outer root. Its count statements omit
select-only correlated values while retaining an INNER lifted join, retain correlated WHERE predicates, and use
LEFT lifted joins inside or/not (R-FLT-10, R-EXE-05).
