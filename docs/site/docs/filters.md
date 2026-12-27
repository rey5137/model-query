# Filters

`where` hands you a `Filters` builder that ANDs every filter you add. Every method that takes a value has two forms:

- `eq(COLUMN, value)` always applies. A `null` value fails with `MQ1301`, because "no filter" should be explicit.
- `eq(COLUMN, Optional<value>)` applies only when the `Optional` is present. An empty `Optional` skips the filter
  and creates no join for it.

That makes search forms easy to write, with every field optional:

```java
.where(f -> f
        .eq(QOrderView.STATUS, status)                        // Optional<String>
        .range(QOrderView.CREATED_AT, from, to)               // Optional bounds
        .or(g -> g.likeIgnoreCase(QOrderView.CUSTOMER_NAME, q, LikeMode.CONTAINS),
            g -> g.eq(QOrderView.CUSTOMER_EMAIL, q))
        .exists(QOrderView.ITEMS_TABLE, i -> i.eq(QOrderView.ITEM_SKU, sku))
        .when(!includeCancelled, g -> g.ne(QOrderView.STATUS, "CANCELLED")))
```

The available filters:

| Group | Methods |
|---|---|
| Equality and comparison | `eq`, `ne`, `gt`, `gte`, `lt`, `lte`, `range`, `between` |
| Sets | `in`, `notIn` |
| Strings | `like`, `likeIgnoreCase`, `eqIgnoreCase`, with a `LikeMode` of `EXACT`, `CONTAINS`, `STARTS_WITH` or `ENDS_WITH` |
| Nulls | `isNull`, `isNotNull`, and a tri-state `isNull(column, Optional<Boolean>)` |
| Null-safe equality | `notDistinctFrom`, `distinctFrom`, `notDistinctFromColumn`, `distinctFromColumn` (see [below](#null-safe-equality)) |
| Column against column | `compare(left, Op, right)` |
| Entity type | `ofType`, `notOfType` (see [Inheritance roots](inheritance-roots.md#entity-type-typeof-oftype-and-notoftype)) |
| Composition | `or` (two or three branches, or a `List` of them), `not`, `when`, `apply` (reuse a shared fragment) |
| Sub-queries | `exists`, `notExists` |
| Escape hatch | `add((joinContext, criteriaBuilder) -> predicate)` or [`Filters.isolated`](spring-data-filters.md) |
| Logging | `add("label", ...)` names a predicate for logs and [tests](testing.md). Use a constant label. |

## What the rules mean for you

- **Skipping is local.** A skipped filter disappears from its group. An `or` whose branches were all skipped is
  skipped, rather than turning into `FALSE` and matching nothing — whereas an empty `or(List.of())` *does* render
  `FALSE` and match no row (like `in(COLUMN, List.of())`), so an empty "allowed tenants" list never returns every row.
  Use `exists(path)` with no inner group to ask for "has at least one" explicitly.
- **An empty collection is not "skip".** `in(COLUMN, List.of())` matches nothing, and `notIn(COLUMN, List.of())`
  adds no condition, because an empty selection in a UI means "none of these". To skip, pass `Optional.empty()`.
- **Negation includes NULLs.** `ne` and `notIn` on a nullable column also match rows where the column is NULL, which
  is what a report filter means by "not X". Add `isNotNull` for the strict SQL meaning. `not(group)` is plain
  `NOT (...)`, so rows where the group is unknown are excluded. `compare(left, Op, right)` is also plain SQL
  comparison: a `NULL` on either side never matches, `Op.NE` included (use `notDistinctFromColumn` / `distinctFromColumn`
  for null-safe column comparison).
- **Compared columns are stored alike.** See [Columns stored alike](#columns-stored-alike).
- **Strings are escaped.** `CONTAINS`, `STARTS_WITH` and `ENDS_WITH` escape `%`, `_` and the escape character, so a
  search for `50%` finds that literal text. `EXACT` passes the pattern through unchanged.
- **Filtering by entity type.** `ofType(table, Subtype.class)` restricts rows to the named entity subtype and its
  subclasses, and `notOfType` negates it; see
  [Inheritance roots](inheritance-roots.md#entity-type-typeof-oftype-and-notoftype).
- **`likeIgnoreCase` and `eqIgnoreCase` lower-case the column**, so they need a functional index on `lower(column)` to
  be fast. Without it, `like` follows the column's collation; see [Vendor notes](vendors.md).
- **Every value is a bind parameter.** The library never inlines a value into SQL.
- **Inline value handling (`hibernate.criteria.value_handling_mode=inline`).** Under this factory setting, Hibernate
  normally renders criteria values without an explicit parameter as inline SQL literals. ModelQuery detects this mode
  (`ProviderSupport#inlinesValues`, `R-VND-28`) and binds every filter value, comparison, membership chunk, range,
  ignore-case parameter, call-time key (`one(q, key)`, `byKeys`, primary-key-first pages), keyset cursor, fetch-plan
  round key, and update assignment as an explicit statement parameter (`R-FLT-08`). Where the provider's operand
  binder can type the parameter by the column mapping, a mapped parameter is used; where no binder is available or it
  declines, only mapping-independent types (`String`, `java.lang` or `java.math` numbers, and `java.time` types) bind
  by class, and a value of a mapping-dependent type (an enum, `Boolean`, `UUID`, array, or a converter's non-JDK
  attribute type) fails with `MQ1502` before any statement runs.
- **Long `IN` lists are split** into chunks of the vendor's limit, within one statement. A query's own statement is
  never split across statements, so one filter with more values than the vendor's bind parameter limit fails with
  `MQ1306` when the query is built, and filters that only together pass it fail with `MQ1307` before the statement
  runs, instead of failing in the database. A keyset export page or write round binds the previous row's sort keys on
  top of the query's own, so a query that fits the first page can pass the limit on a later one; that `MQ1307` says
  how many of the binds are the cursor's.
- **An `INNER` join first needed inside `or` or `not` is a LEFT join**, so one branch cannot remove rows another branch
  should match. A path declared `RIGHT` that a branch reads itself stays `RIGHT` and lists no row without a target;
  declare it `LEFT` to keep them.
- **Filter-only to-many joins render as a semi-join.** When a statement's `where` makes a to-many join that nothing
  else in the statement keeps, its terms that join or nest a sub-query render inside one correlated sub-query over a
  second root of the same entity: `exists (select 1 from <entity> r2 <joins> where r2 = r and <terms>)` (`R-EXE-16`,
  `D-180`). Root terms (those that make no join and no sub-query) stay on the outer statement (`D-181`), so an index
  on the root table can narrow the outer scan. Each root is returned once however many children match: `list`, `stream`
  and offset pages never duplicate root rows, keyset paging and export do not end early with short pages, `one()`,
  `one(q, key)` and `byKeys()` return the root rather than throwing `MQ2003`, and `count` agrees with `list` without
  needing `count(distinct root)`. Where a customizer adds a join, or a shape the semi-join excludes is present (a
  treated node, a having, or a selected column, order or group key that keeps the to-many join, or a fetch-plan through
  load), the query retains the outer join as before and continues to duplicate rows.
  *Performance caveat:* In benchmarks, PostgreSQL ran the semi-join roughly 2–3.5x faster than a join or DISTINCT,
  while MySQL 8.0 was 1.4–3.6x slower due to duplicate weedout and a second root lookup. These are single-laptop
  EXPLAIN observations; check real execution plans and indexes. There is no unique-per-root escape hatch to force a
  join.

## `range` vs. `between`

Both `range` and `between` filter a `Comparable` column against lower and upper bounds, but differ in upper-bound
inclusivity and overloads:

- **`range(column, fromInclusive, toExclusive)`** is **half-open** (`[from, to)`): it renders
  `column >= fromInclusive AND column < toExclusive`, with an exclusive upper bound. It takes `Optional` bounds only;
  each bound is skipped independently when empty, and with both empty the filter is skipped. Prefer `range` for
  timestamp or date windows (such as `[startOfDay, startOfNextDay)`).
- **`between(column, fromInclusive, toInclusive)`** is **closed** (`[from, to]`): both bounds are inclusive. It has
  two overloads:
  - `between(column, fromInclusive, toInclusive)` with required values renders `column BETWEEN fromInclusive AND toInclusive`.
  - `between(column, Optional<fromInclusive>, Optional<toInclusive>)` delegates to `BETWEEN` when both bounds are
    present, renders `column >= fromInclusive` or `column <= toInclusive` when only one is present, and skips the
    filter when both are empty.

## Null-safe equality

`eq` and `ne` leave a `NULL` column unknown. The `@Incubating` null-safe forms treat `NULL` as a value, and are
two-valued, so they stay correct under `not(...)`, where `not(eq(...))` would drop a `NULL` row:

- `notDistinctFrom(COLUMN, value)` matches rows equal to the value, and a `null` value matches `NULL` rows
  (`col is null`). A non-null value renders `col = ? and col is not null`, which keeps an index on the column usable.
- `distinctFrom(COLUMN, value)` is its negation: a row whose column differs from the value, including a `NULL` one.
- `notDistinctFromColumn(COLUMN, OTHER)` and `distinctFromColumn(COLUMN, OTHER)` compare two columns, both `NULL`
  counting as equal. H2 and MySQL render their own operator (`is not distinct from`, `<=>`); PostgreSQL, and a provider
  without the hook, render the portable two-valued `or` form. Two columns
  that are not [stored alike](#columns-stored-alike) are `MQ1001`.

Each value form has an `Optional` twin, and an empty `Optional` still skips the filter. A literal `null` is a value
here, not `MQ1301`, but a bare `null` is ambiguous with the `Optional` overload and does not compile, so type it:

```java
.where(f -> f
        .notDistinctFrom(QOrderView.COUPON, (String) null)                  // coupon is null
        .notDistinctFrom(QOrderView.REGION, region)                         // Optional<String>: skipped when empty
        .distinctFromColumn(QOrderView.TOTAL, QOrderView.PAID_TOTAL))   // differs, NULL counted as a value
```

## Columns stored alike

The database compares stored values and applies no converter to a column. An enum stored by its ordinal never equals
one stored by its name, and MySQL returns wrong rows for the comparison instead of failing. So two columns you
compare must have the same model converter (`@Column(converter = ...)`), the same `@Convert` class and the same
`@Enumerated` mode, or none on both sides; otherwise the filter fails with [`MQ1001`](diagnostics.md) when you add it,
naming both columns and how each is stored. The rule covers `compare`, `notDistinctFromColumn`, `distinctFromColumn`,
`in` and `notIn` over columns or a [sub-select](subqueries-expressions.md), and `op` between two columns. Test:
`ConvertedColumnTest`.

The same rule holds for the pairs of a [source or entity join](source-models.md#joining-a-source) (`MQ1910`, `MQ1911`),
the two keys of a recursive source's step (`MQ1902`) and the pairs of an [insert-select](inserts.md#insert-select) `map`
(`MQ1801`), which also need the same `@Temporal` type. A date without `@Temporal` counts as its `java.sql` type, or as a
timestamp for `java.util.Date` and `Calendar`.

The library reads the mapping from the attribute's annotations only. It does not see `orm.xml`, or a converter you
register with the provider, such as Hibernate's `addAttributeConverter(X.class, true)`. So an attribute without
annotations is refused against one with `@Convert(converter = X.class)` or `@Enumerated(EnumType.STRING)`, even when
such a mapping stores both alike. To pair them, for a copy too, put the matching annotation on that attribute (where a
mapping file overrides it, it changes nothing), or declare `X` with `@Converter(autoApply = true)`. Two attributes
without annotations are allowed, so a difference that only a mapping file makes between them is not caught.

When the annotations cannot tell how a column is stored, the pair is allowed and you must make sure that it matches:

- an attribute without annotations against a `@Convert` whose converter is declared `@Converter(autoApply = true)`;
- a provider annotation, such as Hibernate's `@Type` or `@JdbcTypeCode`;
- an attribute whose type is a type variable, such as `T id` in a mapped superclass;
- an enum that marks its stored value with JPA 3.2's `@EnumeratedValue`;
- a map with a `@Convert`, on the attribute or on its entity, and the components of its key or value;
- a whole embeddable, which is compared as one attribute: a converter on one of its components is not seen.

An expression is checked by its type only. To pair columns stored differently on purpose, the way out depends on where:

| Pair | Way out |
|---|---|
| A comparison | Write the predicate with `Filters.add`, converting one side yourself. |
| A join | Write it in a [customizer](queries.md), or join a column stored alike. |
| A recursive step | None: recurse over columns stored alike. |
| An insert-select `map` | None: map a column stored alike. |

## Literal filters

A filter can compare against a value the planner must see as a literal instead of a bind parameter. `Filters#in` and
`#notIn` take a fixed set of operand fields — `in(col, a, b)`, `in(col, a, b, c)` and the same two for `notIn` — and
each operand is a `ScalarField` of the column's own model and type, so an `Expr.constant` puts its literal in the set
(R-FLT-19, `@Incubating`):

```java
private static final ColumnField<Row, ConstantRowEntity, ConstantStatus> STATUS =
        ColumnField.of(Row.class, ROWS, "status", ConstantStatus.class);
private static final ExpressionField<Row, ConstantStatus> PENDING = Expr.constant(STATUS, ConstantStatus.PENDING);
private static final ExpressionField<Row, ConstantStatus> FAILED = Expr.constant(STATUS, ConstantStatus.FAILED);

// status in ('PENDING','FAILED')
.where(f -> f.in(STATUS, PENDING, FAILED))
// status not in ('PENDING','FAILED') or status is null
.where(f -> f.notIn(STATUS, PENDING, FAILED))
```

`notIn` adds `OR col IS NULL`, so rows whose column is NULL match, exactly as the value form does (R-FLT-04). There is
no `Optional` form; a `List` of values uses the value form `in(col, Collection)`, which binds. The operands are inlined
into the statement as SQL text, so use them only for values defined in code — never request input (R-COL-18).
Inlining relies on the server's default quoting mode: MySQL without `NO_BACKSLASH_ESCAPES` (as Hibernate knows it at
boot) and PostgreSQL with `standard_conforming_strings=on`.

Two cautions for the `notIn` field form. A NULL-valued operand makes `NOT IN` unknown for every row, so only rows whose
column is NULL match. And the added `OR col IS NULL` can stop a partial index's predicate from matching; for a plain
`NOT IN`, use `not(g -> g.in(col, a, b))`.

`Expr.constant(typedBy, value)` types the literal by a column. The value goes through the column's converter (`MQ1308`
when it refuses) and then the attribute's JPA mapping, so an `@Enumerated(STRING)` enum inlines its name, an `ORDINAL`
its ordinal, and an `AttributeConverter` its converted database value. The stored value must be a `String`, `Number` or
`Boolean`, `typedBy` must be a basic attribute of a root table's entity (a joined column is none), and the provider must
offer a constant renderer, else `MQ1508`; the message names which of the three applies. A column-typed constant is
operand-only: a comparison or `in`/`notIn` operand. As a model column, projection, order or group key it fails at
definition with `MQ1508`. `typedBy` is a type witness: it is part of the expression's equality, but adds
no column to `columns()` and no join.

**Plan cache.** Each distinct constant is a distinct statement text, so it gets its own plan-cache entry in the
database. Use `Expr.constant` for a small fixed set — enum states, the predicate of a partial index — and
[`Expr.value`](#bound-function-arguments) for a value that changes per request.

Tested by `TypedConstantTest` in the TCK (AC-FLT-20, AC-COL-32).

## Bound function arguments

`Expr.value(value)` renders a value as a statement parameter, for a function argument or an operand the planner must
not see as a literal (R-COL-26, `@Incubating`). It is typed by `value.getClass()`, reads no column and adds no join,
and the executor binds it on every statement that renders it — a `list`, `count`, page, export, `exists` or sub-select
body, a CASE condition, and a bulk update or delete — one bind per rendering:

```java
ExpressionField<Hour, CustomerEntity, LocalDateTime> hour = Expr.function("timezone", LocalDateTime.class,
        Expr.value(zone), CREATED_AT);
```

A `null`, an `Optional`, a `Collection` or a `Map` value is `MQ1502`: a collection is never a single bound value. On
PostgreSQL a bound argument reaches a function whose parameter type is text with no cast — `timezone(?, created_at)`
and `jsonb_exists(tags, ?)` both bind and run — but a jsonb column compared to a bound `String` needs an explicit cast
the library does not emit, so cast syntax stays unsupported (RFC 0002 §Outcome).

**Volatile functions.** A function reading a bound argument is evaluated by each statement that renders it, so the
pages of a paged read or an export, or the two steps of a primary-key-first page, may see different values of e.g.
`now()` (INV-4). A value that must be stable across a run is read from a column, not bound.

Both build on the `Expr` surface on [Sub-queries and expressions](subqueries-expressions.md); the
[Call a function with literal arguments](recipes.md#call-a-function-with-literal-arguments) recipe covers function
arguments that never bind.

Tested by `BoundArgumentTest` and `BoundValueFunctionTest` in the TCK (AC-COL-31).

## Sequence values

`Expr.nextval(sequence)` reads a database sequence's next value as a `Long` column of a read (R-COL-28,
`@Incubating`). It reads no column and adds no join; the provider renders the dialect's own call, `nextval('tck_seq')`
on PostgreSQL and `next value for tck_seq` on H2:

```java
private static final ExpressionField<Numbered, Long> NEXT = Expr.nextval("tck_seq");

var query = ModelQuery.builder(ROWS, row -> new Numbered(row.get(ID), row.get(NEXT)))
        .select(SelectSet.of(ID, NEXT))
        .orderBy(ID.asc())
        .build();
```

=== "Plain JPA"

    ```java
    List<Numbered> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<Numbered> rows = rowsRepository.findAll(query, Limit.unlimited());
    ```

The name is a plain SQL identifier, optionally schema-qualified (`schema.name`); any other text is `MQ1509` as soon as
`nextval` is called. `MQ1509` also refuses a sequence value in a filter, a `having`, an order or a group key, however
deeply it sits in an expression (a sequence advances on every evaluation, so none of them would be stable), and on
MySQL, which has no sequences, or with a provider that renders none; each refusal comes before any statement runs. A
value is consumed on every evaluation: a re-run of the query takes new values, and `one(q)`, which reads with
`LIMIT 2`, takes a second value when a second row matches.

A write takes a sequence value through `setExpression(column, ExpressionField)`: an update or conflict assignment, an
insert-values value or an insert-select column, each evaluated per written row (R-WRT-53). See
[Bulk writes](bulk-writes.md#sequence-values-and-other-write-expressions) and [Inserts](inserts.md#sequence-values).

Tested by `SequenceNextvalTest` in the TCK (AC-COL-33).

## `exists`

`exists(ITEMS_TABLE, inner)` renders a correlated sub-query. It joins nothing on the outer query, so `count` and
export need no de-duplication, which makes it the preferred form for "has a child matching X". The one exception is a
to-one path below a `joinEntity` join: that is a `LEFT` join on the outer query, which repeats no row. Columns inside
`inner` must sit on the given path or below it.
See [Sub-queries and expressions](subqueries-expressions.md#exists-and-notexists).

### When a RIGHT join is refused

A `RIGHT` join from orders to customers keeps Cam even though Cam has no order.
The order id in that row is null. Switching to `LEFT` keeps order 2 instead.
Check which rows you want before changing the join. To keep every customer, you can
start from `Customer` and join orders with `LEFT`.

| Order | Reference | Customer | Sponsor | Line quantity | Member points |
|---|---|---|---|---:|---:|
| 1 | A1 | Ana | Bo | 6 | — |
| 2 | A2 | — | — | 6 | — |
| 3 | A3 | Bo | — | — | 7 |
| — | — | Cam | — | — | — |

These examples use `Order.customer`, `Customer.sponsor`, an element collection `Order.lines`
and `Member extends Customer` with `JOINED` inheritance. The helper prints each pair as a string.
Use the standard `JoinType` constants. Each example runs separately. Calling either API with
`failing` instead of `query` throws before SQL, even for a count that skips the selected value.

```java
static final TableField<Order, Order> orders = TableField.root(Order.class);
static final ColumnField<Object, Order, Long> id = ColumnField.of(Object.class, orders, "id", Long.class);
static final TableField<Order, Line> lines = TableField.join(orders, "lines", LEFT);
static final ColumnField<Object, Line, Integer> quantity =
        ColumnField.of(Object.class, lines, "quantity", Integer.class);

static ModelQuery<Order, Long, Object> rows(ColumnField<Object, ?, ?> column,
        UnaryOperator<Filters<Object>> filter) {
    return ModelQuery.<Order, Object>builder(orders, r -> Arrays.asList(r.get(id), r.get(column)).toString())
            .select(SelectSet.of(id, column)).primaryKey(PrimaryKey.of(id)).where(filter).build();
}
```

#### I got `MQ1326` about a collection filter

Find Cam or a customer with an order for at least five units on a line. Looking up the
whole alternative by order id would lose Cam. Ask about the line inside `exists` so the
name alone can still qualify.

```java
var customer = TableField.<Order, Customer>join(orders, "customer", RIGHT);
var name = ColumnField.of(Object.class, customer, "name", String.class);
var failing = rows(name, f -> f.or(a -> a.eq(name, "Cam"), b -> b.gte(quantity, 5)));
var query = rows(name, f -> f.or(a -> a.eq(name, "Cam"),
        b -> b.exists(lines, i -> i.gte(quantity, 5))));
```

=== "Plain JPA"

    ```java
    List<Object> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<Object> rows = repository.findAll(query, Limit.unlimited());
    ```

The rows are `[1, Ana]` and `[null, Cam]`. In tests this change recovered the missing rows in
800 of 826 queries. In the other 26 a subquery also read the same step as an alternative.
Those queries still fail for the [second reason](#i-got-mq1326-about-a-second-read).

For a `LEFT` join, `isNull(quantity)` can mean no lines **or** a line with a null quantity.
Use `f.or(a -> a.not(i -> i.exists(lines)), b -> b.exists(lines, i -> i.isNull(quantity)))`.
When a separate `notExists` already rules out every line (for example by testing a
non-null line id on an entity collection), only absence matters. Write
`f.not(i -> i.exists(lines))`. This includes customers without an order and orders
without lines. An empty filter like `i -> i` in `notExists` skips the test.

You may get this message even if every customer currently has an order. A custom predicate
or operator can also hide a guarantee from the library. Write `f.isNotNull(id)` for a required
order or `f.gte(quantity, 5)` for a required line when that is the intended test. These typed
tests can establish that no customer without an order should match.

#### I got `MQ1326` about a second read

Find orders sponsored by Bo or numbered 3, and check that the sponsor's name appears in
the customer table. The `or` and the subquery can see different values for a sponsor
without a matching order. The subquery can then miss a match or count zero. This can go
unnoticed when no unmatched sponsor qualifies.

```java
static ModelQuery<Order, Long, Object> sponsor(JoinType type) {
    var customer = TableField.<Order, Customer>join(orders, "customer", INNER);
    var sponsor = TableField.<Customer, Customer>join(customer, "sponsor", type);
    var name = ColumnField.of(Object.class, sponsor, "name", String.class);
    var other = ColumnField.of(String.class, TableField.root(Customer.class), "name", String.class);
    var reference = ColumnField.of(Object.class, orders, "reference", String.class);
    return rows(reference, f -> f.or(a -> a.eq(name, "Bo"), b -> b.eq(id, 3L))
            .exists(SubSelect.of(other), (i, outer) -> i.compare(other, Op.EQ, outer.column(name))));
}
```

Here we want orders, so use `LEFT` for `sponsor`. Both reads now see Bo for order 1.
Order 3 has no sponsor. The only row is `[1, A1]`.

```java
var failing = sponsor(RIGHT);
var query = sponsor(LEFT);
```

=== "Plain JPA"

    ```java
    List<Object> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<Object> rows = repository.findAll(query, Limit.unlimited());
    ```

#### I got `MQ4016` about other subtypes

Only Bo is a member. Treating a `RIGHT` customer join as `Member` can still include
customers of other types. A filter on an earlier step can hide this in today's data.
To list all orders with points where available, use `LEFT`.

```java
static ModelQuery<Order, Long, Object> members(JoinType type) {
    var member = TableField.<Order, Customer>join(orders, "customer", type).treat(Member.class);
    var points = ColumnField.of(Object.class, member, "points", Integer.class);
    return rows(points, f -> f);
}
```

```java
var failing = members(RIGHT);
var query = members(LEFT);
```

=== "Plain JPA"

    ```java
    List<Object> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<Object> rows = repository.findAll(query, Limit.unlimited());
    ```

The rows are `[1, null]`, `[2, null]` and `[3, 7]`. Cam drops out. To keep members without orders,
start from `Member`. If you only want positive points, a required `f.gt(points, 0)` on the treated
path excludes other subtypes because `Member` declares `points`. A field declared by an intermediate
entity may still have a value for another subtype. A null-safe comparison or a function such as
`coalesce` can also match a row without a member.
See [other subtype refusals](inheritance-roots.md#capability-refusal-mq4016).


### Custom predicates in `exists`

If you see `MQ1325` or `MQ1108`, start with the path and alias in the exception. Hibernate can
turn an optional match into a required one, use the wrong collection entry or ignore a condition.
The library throws the exception to your caller while building or running the query, before sending
any SQL. It does not log the refusal.

#### I got `MQ1325`

| Words in the message | What to change |
|---|---|
| `would require a match` | [Optional buyer](#optional-buyer) |
| `made INNER optional` and `without a target` | [Buyer inside a group](#optional-buyer) |
| `Joining a collection here` | [Two collections](#two-collections) |
| `outer query` and `use exists` | [Repeated line, positive test](#repeated-line) |
| `made INNER optional` and `outer query` | [Repeated line inside a group](#repeated-line) |
| `outer query` and `use notExists` | [Repeated line, negative test](#repeated-line) |
| `Criteria join` | [Join made by hand](#join-made-by-hand) |
| `other link's key or position` | [Map key or list position](#map-key-or-list-position) |

#### I got `MQ1108`

| Words in the message | What to change |
|---|---|
| `embeddable has no table` | [Address condition](#address-condition) |
| `made INNER optional` and `embeddable` | [Address condition inside a group](#address-condition) |

#### Am I affected?

Search inside `exists` and `notExists` for `add((ctx, cb)` and custom operators passed to `op`.
Check callbacks passed to `.on(` for `getParent()` or a Criteria `join`. Check every `.on(` on
an embeddable, even outside a filter. Also look for two tests of the same path, particularly
when the inner test reads a collection or the position of a list entry.

Ordinary typed filters such as `eq` and `isNull`, plain lists without an index and straightforward
`exists` tests without custom predicates need no change. The repeated tests, hand-written joins and
conditions described below can fail even with typed filters. Some positive tests, presence checks,
conditions inside `or` or `not`, and tests that happened to use the right list position worked before.
Other queries silently returned wrong rows. Recheck saved reports and the keys affected by past writes.

#### Find the query and try the examples

For `Order.exists(lines.seller INNER)`, find the `Order` query that tests the seller on a line.
The next join name and its alias (the name given to `as`) identify the expression to change.
`INNER` requires a match. `LEFT` keeps the row even without one. In an `or` or `not` group an
`INNER` read can become optional so other terms can still match.

These examples use four orders. Each line is an `OrderLine` embeddable in an `@ElementCollection`.
Its seller and optional buyer are customers. Each order also has an optional customer, an embedded
address and a many-to-many list of customer reviewers with `@OrderColumn`. Positions start at zero.
Customer 1 sponsors customer 2, so 2 is a referral of 1. There are no other sponsors or referrals.
All three customers have names.

| Order | Customer | Line (seller, buyer) | Reviewers in order | Address (city, country) |
|---|---|---|---|---|
| 1 | 2 | 1, 2 | 2, 2 | Paris, FR |
| 2 | none | 3, none | 2 | Paris, US |
| 3 | 3 | 1, 3 | 3 | Nice, FR |
| 4 | none | no line | none | Paris, FR |

Start each example with these declarations. Import `INNER` and `LEFT` from `jakarta.persistence.criteria.JoinType`.
The examples use `java.util.function.UnaryOperator` for filters and return the order id as text in
an `Object` model. That is why a column in an exception can start with `Object.`.

```java
var orders = TableField.root(Order.class);
var lines = TableField.<Order, OrderLine>join(orders, "lines", INNER);
var seller = TableField.<OrderLine, Customer>join(lines, "seller", INNER);
```

Choose one example below. After declaring its filters, substitute the name you want to try for
`absent` in this query. Rebuild the query with each replacement.

```java
var id = ColumnField.of(Object.class, orders, "id", Long.class);
var query = ModelQuery.builder(orders, row -> (Object) row.get(id).toString())
        .select(SelectSet.of(id)).primaryKey(PrimaryKey.of(id)).where(absent).orderBy(id.asc()).build();
```

=== "Plain JPA"

    ```java
    List<Object> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<Object> rows = repository.findAll(query, Limit.unlimited());
    ```

To pin a refusal in a test, use the failing filter (for instance `missing`) and check `e.code()`.
The following AssertJ test expects `MQ1325`. Use `MQ1108` for the address example.

=== "Plain JPA"

    ```java
    assertThatThrownBy(() -> executor.list(query, Limit.unlimited()))
            .isInstanceOfSatisfying(ModelQueryException.class,
                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ1325));
    ```

=== "Spring repository"

    ```java
    assertThatThrownBy(() -> repository.findAll(query, Limit.unlimited()))
            .isInstanceOfSatisfying(ModelQueryException.class,
                    e -> assertThat(e.code()).isEqualTo(MqCode.MQ1325));
    ```

The earlier results below are from H2 with Hibernate 6.6 and 7.4 and Java assertions off.
With assertions enabled Hibernate can stop before returning rows.

#### Optional buyer

Find a line with a seller but no buyer. Only order **2** qualifies. Hibernate required a buyer
before checking whether it was missing, so the old query returned **no orders**.

```java
var buyer = TableField.<OrderLine, Customer>join(lines, "buyer", LEFT).as("purchaser");
UnaryOperator<Filters<Object>> missing = f -> f.exists(lines, i -> i.exists(seller,
        j -> j.add((ctx, cb) -> cb.isNull(buyer.resolve(ctx)))));
```

```text
MQ1325: Order.exists(lines.seller INNER): join 'buyer' (LEFT, alias 'purchaser'). Hibernate would require a match and lose rows without a target. Use INNER for lines.buyer if required, or test the attribute on lines directly.
```

If missing buyers count, read the line's own `buyer` attribute. This returns **2**.
If you need both people, require the buyer with `INNER`. That returns **1, 3**.

```java
UnaryOperator<Filters<Object>> absent = f -> f.exists(lines, i -> i.exists(seller,
        j -> j.add((ctx, cb) -> cb.isNull(lines.resolve(ctx).get("buyer")))));
var required = TableField.<OrderLine, Customer>join(lines, "buyer", INNER);
UnaryOperator<Filters<Object>> present = f -> f.exists(lines, i -> i.exists(seller,
        j -> j.add((ctx, cb) -> cb.isNotNull(required.resolve(ctx)))));
```

Wrapping the presence test in `not` also asks for **2**. Hibernate returned **no orders**.
The group makes the join optional even though the declaration says `INNER`.

```java
UnaryOperator<Filters<Object>> negated = f -> f.exists(lines, i -> i.exists(seller,
        j -> j.not(n -> n.add((ctx, cb) -> cb.isNotNull(required.resolve(ctx))))));
```

```text
MQ1325: Order.exists(lines.seller INNER): join 'buyer' (INNER). An or/not group made INNER optional (LEFT). Hibernate would lose rows without a target. Test lines.buyer outside the group if required, or test the attribute on lines directly.
```

Use `absent` for this negative test. Use `present` outside the group only if a buyer really is
required. If you need columns of an optional target, testing the line's attribute only tells you
whether the reference is set. For a condition that must keep an unmatched target and cannot be
expressed on the line, use an explicit left join in a separate query or native SQL.

#### Two collections

Find a reviewer who has a sponsor but no referrals. Orders **1, 2** qualify. Joining referrals
beside the sponsor test lost both orders. A reviewer with several referrals could also appear
more than once.

```java
var reviewers = TableField.<Order, Customer>join(orders, "reviewers", INNER);
var sponsor = TableField.<Customer, Customer>join(reviewers, "sponsor", INNER);
var referrals = TableField.<Customer, Customer>join(reviewers, "referrals", LEFT);
var referralId = ColumnField.of(Object.class, referrals, "id", Long.class);
UnaryOperator<Filters<Object>> side = f -> f.exists(reviewers, i -> i.exists(sponsor,
        j -> j.add((ctx, cb) -> cb.isNull(referrals.resolve(ctx).get("id")))));
```

```text
MQ1325: Order.exists(reviewers.sponsor INNER): join 'referrals' (LEFT). Joining a collection here could repeat or lose rows. Test membership with exists(reviewers.referrals, ...) or absence with notExists.
```

Test the two relationships separately on the same reviewer. This returns **1, 2**.

```java
UnaryOperator<Filters<Object>> separate = f -> f.exists(reviewers,
        i -> i.exists(sponsor).notExists(referrals, j -> j.isNotNull(referralId)));
```

#### Repeated line

Find a line whose seller has at least one referral (`positive`, orders **1, 3**) or none
(`repeated`, order **2**). Both happened to work here. So did `grouped`, which negates a null test
and returned **1, 3**. The second test of `lines` means the
same line. Hibernate can join referrals in the outer query before the inner test runs. A negative
test can then miss a seller without referrals, and two tests can accidentally share one referral.

```java
var referrals = TableField.<Customer, Customer>join(seller, "referrals", INNER);
var referralId = ColumnField.of(Object.class, referrals, "id", Long.class);
UnaryOperator<Filters<Object>> positive = f -> f.exists(lines,
        i -> i.exists(lines, j -> j.isNotNull(referralId)));
UnaryOperator<Filters<Object>> grouped = f -> f.exists(lines,
        i -> i.exists(lines, j -> j.not(n -> n.isNull(referralId))));
UnaryOperator<Filters<Object>> repeated = f -> f.exists(lines,
        i -> i.notExists(lines, j -> j.isNotNull(referralId)));
```

```text
MQ1325: Order.exists(lines INNER): Object.id: join 'referrals' (INNER). This would join the collection on the outer query and repeat or lose rows. Drop the repeated test and use exists(lines.seller.referrals, ...) directly.
MQ1325: Order.exists(lines INNER): Object.id: join 'referrals' (INNER). An or/not group made INNER optional (LEFT). This would join the collection on the outer query and repeat or lose rows. Drop the repeated test and use exists(lines.seller.referrals, ...) directly.
MQ1325: Order.notExists(lines INNER): Object.id: join 'referrals' (INNER). This would join the collection on the outer query and repeat or lose rows. Drop the repeated test and use notExists(lines.seller.referrals, ...) directly.
```

Keep any line conditions in the first test. Go straight to `lines.seller.referrals` from there.
Use `referred` for either positive form (**1, 3**) or `direct` for **2**.

```java
UnaryOperator<Filters<Object>> referred = f -> f.exists(lines,
        i -> i.exists(referrals, j -> j.isNotNull(referralId)));
UnaryOperator<Filters<Object>> direct = f -> f.exists(lines,
        i -> i.notExists(referrals, j -> j.isNotNull(referralId)));
```

#### Join made by hand

Find orders with a line but no order customer. Order **2** qualifies. The earlier SQL returned
**2** here, but a Criteria join on the enclosing order can change which orders survive the test.
This also applies to a join on an embeddable or a subtype view (`treat`) of that order.

```java
var manual = lines.as("unassigned").on((line, cb) -> {
    var client = ((Join<?, ?>) line).getParent().join("customer", LEFT);
    client.alias("client");
    return cb.isNull(client.get("id"));
});
UnaryOperator<Filters<Object>> raw = f -> f.exists(manual);
```

```text
MQ1325: Order.exists(lines INNER, alias 'unassigned'): Criteria join 'customer' (LEFT, alias 'client'). Hibernate can drop its condition or change which rows match. Declare customer with TableField.join and filter it on the parent.
```

Declare the customer with `TableField.join` and check its id on the order. The separate line test
excludes order 4, so the result is **2**. A Criteria join below a table already joined by the path
itself remains available, including inside `on(...)`.

```java
var customer = TableField.<Order, Customer>join(orders, "customer", LEFT);
var customerId = ColumnField.of(Object.class, customer, "id", Long.class);
UnaryOperator<Filters<Object>> declared = f -> f.isNull(customerId).exists(lines);
```

#### Map key or list position

Find orders whose first reviewer has no sponsor. Only order **3** qualifies. The earlier SQL
returned **1, 3**. Order 1 lists customer 2 twice. Both entries have the same customer id.
When the test of `reviewers` runs again, the condition on the sponsor can read position 1
instead of 0. The sponsor then looks missing. A many-to-many map can have this problem when
two keys point to the same customer.

```java
var reviewers = TableField.<Order, Customer>join(orders, "reviewers", INNER)
        .as("first").on((row, cb) -> cb.equal(((ListJoin<?, ?>) row).index(), 0));
var selected = TableField.<Customer, Customer>join(reviewers, "sponsor", LEFT)
        .as("selected").on((row, cb) ->
                cb.equal(((ListJoin<?, ?>) ((Join<?, ?>) row).getParent()).index(), 0));
var selectedId = ColumnField.of(Object.class, selected, "id", Long.class);
UnaryOperator<Filters<Object>> twice = f -> f.exists(reviewers,
        i -> i.exists(reviewers, j -> j.isNull(selectedId)));
```

```text
MQ1325: Order.exists(reviewers INNER, alias 'first'): Object.id: join 'sponsor' (LEFT, alias 'selected'). The same row can be linked twice. on(...) could read the other link's key or position. Move the condition into the filter that tests reviewers.
```

Keep the position test on the original list entry and check the sponsor there. This returns **3**.
For a map, test the key of the original `MapJoin` in that first filter. Even a condition farther
down the path can read the wrong key. This restriction applies to typed filters too, including
cases where both tests happened to pick the same entry. If the link itself must be joined again
and has no unique identity, there is no reliable second test inside `exists`. Map the link as an
entity with its own key or use SQL that compares both the owner and the key or position.

```java
var sponsor = TableField.<Customer, Customer>join(reviewers, "sponsor", LEFT);
var sponsorId = ColumnField.of(Object.class, sponsor, "id", Long.class);
UnaryOperator<Filters<Object>> once = f -> f.exists(reviewers, i -> i.isNull(sponsorId));
```

#### Address condition

Find orders in Paris, France. Expect **1, 4**. Hibernate had no table on which to put the
country condition. The earlier SQL checked just the city and returned **1, 2, 4**.

```java
var address = TableField.<Order, Address>join(orders, "address", INNER);
var french = address.as("french").on((a, cb) -> cb.equal(a.get("country"), "FR"));
var place = ColumnField.of(Object.class, french, "city", String.class);
UnaryOperator<Filters<Object>> conditioned = f -> f.eq(place, "Paris");
```

```text
MQ1108: Object.city: join 'address' (INNER, alias 'french'). An embeddable has no table of its own, so Hibernate drops its on(...) condition. Remove on(...) and filter address directly.
```

A negated null test for a populated French city should return **1, 3, 4**. It returned
**1, 2, 3, 4**. The same issue can occur inside `or`.

```java
UnaryOperator<Filters<Object>> widened = f -> f.not(n -> n.isNull(place));
```

```text
MQ1108: Object.city: join 'address' (INNER, alias 'french'). An or/not group made INNER optional (LEFT). An embeddable has no table of its own, so Hibernate drops its on(...) condition. Remove on(...) and filter address directly.
```

Move the country check into the filter. Use `filtered` for Paris in France (**1, 4**) or
`populated` for any populated French city (**1, 3, 4**). This rule applies in any statement,
even with `INNER`, unless the library can put the condition in the sub-query's `WHERE`.
To keep every order and only change the displayed address, filter the displayed value with
a conditional expression instead of filtering orders.

```java
var city = ColumnField.of(Object.class, address, "city", String.class);
var country = ColumnField.of(Object.class, address, "country", String.class);
UnaryOperator<Filters<Object>> filtered = f -> f.eq(country, "FR").eq(city, "Paris");
UnaryOperator<Filters<Object>> populated = f -> f.eq(country, "FR").isNotNull(city);
```

#### What changed without an error?

A custom predicate or operator in a path `exists` may now add a join and a comparison of keys
to the SQL. This lets Hibernate match the same order, customer or collection member again before
applying the optional join. Each nested test makes this choice separately.

For example, find orders with a sponsored customer but no sponsor other than customer 1.
The alias `alternate` excludes customer 1. Its missing name should satisfy `isNull`.
Previously the optional join required a match, so the query returned **no orders**.
The same query now returns **1**. Order 3's customer has no sponsor at all.

```java
var customer = TableField.<Order, Customer>join(orders, "customer", LEFT);
var sponsor = TableField.<Customer, Customer>join(customer, "sponsor", INNER);
var alternate = TableField.<Customer, Customer>join(customer, "sponsor", LEFT)
        .as("alternate").on((row, cb) -> cb.notEqual(row.get("id"), 1L));
UnaryOperator<Filters<Object>> custom = f -> f.exists(customer, i -> i.exists(sponsor,
        j -> j.add((ctx, cb) -> cb.isNull(alternate.resolve(ctx).get("name")))));
```

A bulk update or delete with such a filter can now read the table it changes. MySQL forbids that
in a sub-query of the write. The library selects the matching keys first, holds them in memory and
writes them in chunks. Expect extra statements. See [bulk writes](bulk-writes.md#joins-in-the-filter).

#### Which mappings let the library match the same row again?

Check every step from the query root to the row the test starts from. Include the parent link of a
child loaded with `through`. The library can match the row again when every step is one of these.

- A to-one association (`@OneToOne` or `@ManyToOne`) or an embeddable.
- A `@OneToMany`, including a map or ordered list. The child identifies the link.
- A `@ManyToMany` mapped as a `Set`, a plain `Collection` or a plain `List` without an order column.

A many-to-many list qualifies only if the mapped field or getter is readable and has no
`@OrderColumn`. If only `orm.xml` or a provider setting supplies the index, the library sees a
plain list. A callback could then read a different position for the same target. Declare
`@OrderColumn` on the mapped member when positions distinguish links.

A many-to-many map, an element collection, an entity join or a path narrowed with `treat` does
not qualify. The library also keeps the original row when a statement narrows its root with
`treat` in a filter, selection or order. A sub-select inherits that choice and checks its own
filters too, including the filter that connects it to the outer query. A plain list later in the
path cannot make an earlier element collection identifiable.

## Sub-selects

`in` and `notIn` also take a `SubSelect` — one column of another root with its own filters — instead of a list:

```java
var p007Items = SubSelect.of(ITEM_ORDER_ID).where(f -> f.eq(ITEM_PRODUCT, "P007"));
.where(f -> f.in(ID, p007Items))
.where(f -> f.notIn(ID, p007Items))
```

`notIn` over a sub-select adds `IS NOT NULL` inside and `OR col IS NULL` outside, so a `NULL` among the sub-select's
values never empties the result and rows whose own column is `NULL` are kept — the same rows as a `notExists`
correlated on equality (R-FLT-16). An empty sub-select keeps the empty-list rule: `in` matches nothing, `notIn`
every row.

A sub-select is never correlated; for "a row the sub-select matches" use `exists`, and where there is no association
between the roots, lift the outer column with `outer.column(...)`. The lifted column must sit on the outer root, so
the outer query joins nothing. On PostgreSQL, prefer `notExists` over a large `notIn` sub-select. The full surface,
and the expressions that plug into a filter, is on [Sub-queries and expressions](subqueries-expressions.md).

`Filters` builds `WHERE` predicates only. Conditions on aggregates go through `having`; see
[Grouped queries](grouped-queries.md).
