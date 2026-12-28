# Inheritance roots

!!! warning "Incubating"
    Inheritance roots, and every type and member on this page — `TableField#treat`, `Expr.typeOf`, `Filters.ofType`,
    `notOfType`, `@Subtype`, the `treat` member on `@Column`, `@FilterColumn` and `@Join`, and the generated
    `<SUBTYPE>_TREAT` constants — are new in 0.10.0 and annotated `@Incubating`, as the rest of the API in 0.x is
    (see [API stability](stability.md)). They are complete and tested, but their API may still change in a minor
    release.

When entity hierarchies use JPA inheritance (`SINGLE_TABLE`, `JOINED`, or `TABLE_PER_CLASS`), a query can read rows
polymorphically from the hierarchy root. You can project subtype attributes through treated fields, filter or sort by
concrete subtype, or query a subtype entity directly.

This page explains how treated nodes work, how nulls and counts behave on polymorphic hierarchies, how to filter by
entity type, and the safety guards the library enforces before running queries.

## Treated nodes and projections

A **treated node** downcasts an entity root or join to a specific entity subtype in your hierarchy. When a query model
is rooted at a base entity, fields declared on concrete subtypes are read by specifying `treat = <Subtype>.class`.

Consider a payment hierarchy where `Payment` is the base entity, extended by `CardPayment` and `BankPayment`:

```java
@Entity
@Inheritance(strategy = InheritanceType.JOINED)
public abstract class Payment {
    @Id private Long id;
    private BigDecimal amount;
    private String status;
    // getters and setters
}

@Entity
public class CardPayment extends Payment {
    private String last4;
    @ManyToOne(fetch = FetchType.LAZY)
    private Issuer issuer;
    // getters and setters
}

@Entity
public class BankPayment extends Payment {
    private String iban;
    // getters and setters
}
```

A `@QueryModel` over `Payment` reads subtype attributes and joins using the `treat` parameter:

```java
@QueryModel(root = Payment.class)
public record PaymentView(
        @PrimaryKey Long id,
        BigDecimal amount,
        String status,
        @Column(treat = CardPayment.class) String last4,
        @Column(treat = BankPayment.class) String iban,
        @Join(treat = CardPayment.class) Optional<IssuerView> issuer,
        @Subtype Class<? extends Payment> kind) {}

@QueryModel(root = Issuer.class)
public record IssuerView(@PrimaryKey Long id, String name) {}
```

The processor generates downcast constants and table fields on the generated `QPaymentView`:

```java
public static final TableField<Payment, Payment> ROOT = TableField.root(Payment.class);
public static final TableField<Payment, CardPayment> CARD_PAYMENT_TREAT = ROOT.treat(CardPayment.class);
public static final TableField<Payment, BankPayment> BANK_PAYMENT_TREAT = ROOT.treat(BankPayment.class);
public static final TableField<CardPayment, Issuer> ISSUER_TABLE =
        TableField.join(CARD_PAYMENT_TREAT, "issuer", JoinType.LEFT).presentBy(QIssuerView.KEY);
public static final OrderedColumnField<PaymentView, CardPayment, String> LAST4 =
        ColumnField.of(PaymentView.class, CARD_PAYMENT_TREAT, "last4", String.class).named("last4");
public static final OrderedColumnField<PaymentView, BankPayment, String> IBAN =
        ColumnField.of(PaymentView.class, BANK_PAYMENT_TREAT, "iban", String.class).named("iban");
public static final ExpressionField<PaymentView, Class<? extends Payment>> KIND =
        Expr.typeOf(PaymentView.class, ROOT).named("kind");
```

In programmatic query definitions, `TableField#treat(Class<S> subtype)` returns a `TableField<T, S>` downcast to the
subtype. Columns, joins, and `exists` paths hang off this treated table.

A treated root rejects `as(...)`, `on(...)`, and `presentBy(...)` with `MQ1104`. On a treated join, `as` and `on` are
rejected with `MQ1106` because join modifiers must be applied before downcasting; `presentBy` on a treated join is
allowed. Calling `treat(...)` with an improper subtype (such as a sibling class, an unmapped class, a source root, or
an already treated node) is rejected with `MQ1106`.

A `treat` applies to the query's root or to an association, not to a joined entity's own table. Treating the root of
an [entity join](source-models.md#joining-an-entity) is `MQ1106`, and a model nested with `@Join(entityJoin = ...)`
whose own field treats its root is `MQ3047` at compile time. Join the subtype itself instead. A to-one below the entity
join may be treated.

## NULL on other subtypes

When a query model reads an attribute of a specific subtype, rows representing other subtypes or the base entity read
`null` for that field. A treat in the projection never drops rows:

- **In the select list**: Subtype columns read `null` on rows of different subtypes. The row is retained in the result.
- **In predicates**: A treated column evaluates against `null` for other subtypes. Conditions like `eq`, `lt`, `like`,
  `in`, and `isNotNull` evaluate to false; `isNull` evaluates to true. Consistent with SQL ternary logic, `ne` and
  `notIn` include other subtypes through their `IS NULL` branch (see [Filters](filters.md)),
  whereas `not(eq(...))` excludes them (`NOT(UNKNOWN)` remains false).
- **In ordering**: A treated column is nullable. Nulls sort according to the column's null precedence (`nullsFirst()`
  or `nullsLast()`). Keyset paging over a treated column hits `null` on other subtypes, failing with `MQ2202` unless
  explicit null precedence is configured with `nullsFirst()` or `nullsLast()`.
- **In counts** the query keeps `LEFT` collection joins needed by selected or ordered paths.
  Each matching element contributes a row. A parent with no match still contributes one row.

```java
var query = QPaymentView.query()
        .where(f -> f.or(
                f.eq(QPaymentView.STATUS, "COMPLETED"),
                f.isNotNull(QPaymentView.LAST4)))
        .orderBy(QPaymentView.ID.asc())
        .build();
```

=== "Plain JPA"

    ```java
    List<PaymentView> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<PaymentView> rows = payments.findAll(query, Limit.unlimited());
    ```

## Counts over the root ID

For an ungrouped statement with a treated node, `executor.count(query)` and page totals with
`CountMode.COUNT` count the untreated root ID once per result row. Grouped totals keep their group
count, and plain polymorphic queries without treated nodes keep the normal count.

For example, take six parents in a JOINED hierarchy. Two have three children each and four have
none. Select a treated child's width through a `LEFT` collection join, or use that width only to
order the parents. Both queries return ten rows and count ten. The six children contribute six
rows even where the width is null, and the four other parents contribute one row each.

## Entity type: `typeOf`, `ofType`, and `notOfType`

You can inspect and filter by the exact concrete entity type of each row:

- **`Expr.typeOf(model, table)`**: Reads JPA's `TYPE(table)` expression, returning `Class<? extends T>`. On a query
  model, declaring `@Subtype Class<? extends Root> kind` generates an expression field named after the property. It
  can be selected, grouped, and used in offset page ordering. Keyset paging on `typeOf` is rejected with `MQ1208`
  because expression values cannot serve as keyset cursor keys. Reading `typeOf` over a LEFT-joined node (in a
  select, order, or group key), ordering by `typeOf` on a `JOINED` root without a discriminator column, or reading
  `typeOf` over a treated node is refused before any statement with `MQ4016`.
- **`Filters.ofType(table, Subtype.class, ...)`**: Generates `TYPE(table) IN (...)` matching the specified entity
  class and all concrete entity subclasses mapped in the persistence unit.
- **`Filters.notOfType(table, Subtype.class, ...)`**: Generates `TYPE(table) NOT IN (...)`. Over a node reached
  through a `LEFT` join, it also preserves rows where the join target is absent (`OR TYPE(table) IS NULL`).

Both `ofType` and `notOfType` provide varargs, `Collection`, and `Optional<Collection>` overloads:

- An empty `Optional` skips the filter.
- An empty collection represents an empty set: `ofType` matches no rows, while `notOfType` matches all rows. Neither
  requires a provider treat renderer.

```java
var query = QPaymentView.query()
        .select(SelectSet.of(QPaymentView.ID, QPaymentView.STATUS))
        .where(f -> f.ofType(QPaymentView.ROOT, CardPayment.class))
        .orderBy(QPaymentView.ID.asc())
        .build();
```

=== "Plain JPA"

    ```java
    List<PaymentView> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<PaymentView> rows = payments.findAll(query, Limit.unlimited());
    ```

Selecting treated columns (such as `LAST4` or `IBAN`) alongside an `ofType` filter on a `JOINED` hierarchy is
refused with `MQ4016` on Hibernate 6.6, where the provider cannot attribute the resulting narrowing. To project
subtype-specific fields, either root the model directly at the subtype entity or select only untreated root attributes
when filtering by type.

## One model per subtype

Instead of reading all subtypes through a polymorphic model with nullable treated columns, you can root a
`@QueryModel` directly at a concrete subtype:

```java
@QueryModel(root = CardPayment.class)
public record CardPaymentView(
        @PrimaryKey Long id,
        BigDecimal amount,
        String status,
        String last4,
        @Join Optional<IssuerView> issuer) {}
```

The processor inherits all persistent attributes from `Payment`. The engine roots the statement at `CardPayment`, and
the JPA provider automatically restricts the query to `CardPayment` and its entity subtypes.

Nested models can also navigate relationships between subtypes and supertypes. Upcast and downcast joins (R-PROC-42)
come from the nested model's root, not `treat`. When an entity has a `@ManyToOne Payment payment` association,
reading it with a nested model rooted at a subtype downcasts the target:

```java
@QueryModel(root = Holder.class)
public record HolderDetail(
        @PrimaryKey Long id,
        // Downcast: entity attribute is Payment, nested model is CardPaymentView
        @Join(attribute = "payment") Optional<CardPaymentView> card,
        // Upcast: entity attribute is CardPayment, nested model is PaymentView
        @Join(attribute = "card") Optional<PaymentView> payment) {}
```

A downcast `LEFT` join returns empty when the parent references a sibling or base payment, while an `INNER` join drops
those parents. Conversely, reading a `@ManyToOne CardPayment card` association as
`@Join(attribute = "card") Optional<PaymentView> payment` upcasts the association to the base model.

## Union of subtype models through a source shape

When each subtype has distinct fields and you want to avoid wide polymorphic tables containing sparse nulls, combine
subtype models into a uniform shape using [source models](source-models.md):

```java
@SourceModel(root = CardPayment.class)
public record PaymentItem(
        @Discriminator("CARD") @PrimaryKey String kind,
        @PrimaryKey Long id,
        @Column(attribute = "last4") String reference,
        BigDecimal amount) {}

@SourceModel(root = BankPayment.class, shape = PaymentItem.class)
public record BankPaymentItem(
        @Discriminator("BANK") @PrimaryKey String kind,
        @PrimaryKey Long id,
        @Column(attribute = "iban") String reference,
        BigDecimal amount) {}

@QueryModel(root = PaymentItem.class)
public record PaymentFeed(@PrimaryKey String kind, @PrimaryKey Long id, String reference, BigDecimal amount) {}
```

Combine the subtype sources with `unionAll`:

```java
SourceQuery<PaymentItem> items = QPaymentItem.source().build()
        .unionAll(QBankPaymentItem.source().build());
var feed = QPaymentFeed.query(items).select(QPaymentFeed.ALL)
        .orderBy(QPaymentFeed.KIND.asc(), QPaymentFeed.ID.asc())
        .build();
```

=== "Plain JPA"

    ```java
    List<PaymentFeed> rows = executor.list(feed, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    ModelQueryExecutor<PaymentItem> sources = ModelQueryExecutor.create(em, PaymentItem.class, config);
    List<PaymentFeed> rows = sources.list(feed, Limit.unlimited());
    ```

Each branch reads only its subtype's table. Including `@Discriminator` ensures compound primary keys `(kind, id)`
remain unique across the combined result set.

Treated and `@Subtype` fields can also appear in a source model's body. If the source body does not project the
untreated root entity ID, the engine automatically selects a hidden anchor column (`mq_0id`) so polymorphic rows are
not pruned. Grouping or aggregating over a treated column inside a source body is rejected with `MQ4016`. The same rules
apply to the body of a [joined source](source-models.md#joining-a-source), even when the outer query reads no subtype
column.

## Paging and export over treated keys

Paging and export over polymorphic roots enforce strict key and cursor validation:

- **Keyset fingerprint**: Keyset pagination incorporates the full treat chain of each key column into the cursor's
  canonical fingerprint. A cursor generated for `QPaymentView.LAST4.asc().nullsFirst()` cannot be applied to
  `QPaymentView.IBAN.asc().nullsFirst()`; a mismatch is rejected with `MQ2209`.
- **Duplicate key detection (`MQ2213`)** applies to every root, including `TABLE_PER_CLASS` hierarchies, views
  and assigned IDs. Keyset pages check adjacent primary keys. Ungrouped exports check the entire page before
  delivery. `byKeys`, `one(q, key)` and fetch-plan parent rows also check for duplicates. A filter-only to-many
  join normally renders as a semi-join (`R-EXE-16`). When a customizer or an excluded shape keeps the join,
  exports drop repeated roots and `byKeys` and `one(q, key)` raise `MQ2003` with a `Filters.exists` hint.
- **Offset page contradiction warning (`MQ2214`)**: If an offset page with a total (`CountMode.TOTAL`) returns at
  least one row and more rows than `total - offset`, the executor logs one `WARNING` `MQ2214` per `ModelQuery`. It
  never throws: under `READ COMMITTED`, concurrent transactions committing rows between the count and content queries
  can produce this mismatch. The warning recommends running under `REPEATABLE READ` or taking a snapshot.

```java
var pageQuery = QPaymentView.query()
        .orderBy(QPaymentView.ID.asc())
        .build();
```

=== "Plain JPA"

    ```java
    Slice<PaymentView> page = executor.page(pageQuery, PageSpec.of(0, 25), CountMode.TOTAL);
    ```

=== "Spring repository"

    ```java
    ModelPage<PaymentView> page = payments.findPage(pageQuery, PageRequest.of(0, 25), CountMode.TOTAL);
    ```

## Refusals and statement preflight

JPA leaves the semantics of `TREAT` in selections and joins implementation-dependent. To prevent silent data loss or
engine errors, the library checks treat operations against an allow-list before executing any statement.

### Provider refusal (`MQ4014`)

Execution fails with `MQ4014` before any query runs when:

- The JPA provider does not provide a `TreatRenderer` (via `ProviderSupport#treats(emf)`).
- The Hibernate version is outside the supported minor lines: only **Hibernate 6.6.x** and **7.4.x** are supported.
- `hibernate.jpa.compliance.query=true` is enabled, which disables proprietary treat handling.

### When a treated column is refused

A treated column should give you null outside the requested subtype. If the statement cannot guarantee
the right value, execution fails with `MQ4016` before sending SQL. An offline check cannot see this
problem. Look for the affected path in the message. The subtype rule applies to the SQL value.
A converter that maps null to a Java value can still give you that value outside the subtype.

Suppose `Depot` extends `Post`, `Big` extends `Depot`, and `Leaf` extends `Big`. Each post points to
another post through `next`. Only a depot has a grade. A leaf counts as a big depot.

| Post id | Type | Code | Grade | Next id |
|---|---|---|---|---|
| 1 | Post | 1 | — | 6 |
| 2 | Other | 2 | — | 5 |
| 3 | Depot | 3 | 4 | 4 |
| 4 | Big | 4 | 34 | 3 |
| 5 | Leaf | 5 | 35 | 2 |
| 6 | Depot | 6 | 36 | 1 |

Start with this two-column query. The first value always identifies the starting post.

```java
record Row(Long id, Integer value) {}

static final TableField<Post, Post> ROOT = TableField.root(Post.class);
static final TableField<Post, Big> BIG = ROOT.treat(Big.class);
static final TableField<Post, Post> NEXT = TableField.join(ROOT, "next", LEFT);
static final OrderedColumnField<Row, Post, Long> ID = ColumnField.of(Row.class, ROOT, "id", Long.class);

static OrderedColumnField<Row, ?, Integer> column(TableField<?, ?> path, String name) {
    return ColumnField.of(Row.class, path, name, Integer.class);
}

static ModelQuery<Post, ?, Row> query(SelectField<Row, Integer> field, UnaryOperator<Filters<Row>> where) {
    return ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(field)))
            .select(SelectSet.of(ID, field)).primaryKey(PrimaryKey.of(ID)).where(where).orderBy(ID.asc()).build();
}
```

Hibernate checks the type around a direct column available where the path starts, including an
inherited one. For instance, if the query starts at `Depot`, reading grade through `Big` works.
The same applies to a column with a default, a generated value or a custom read. A filter such as
`treat(Big).startDefault > 0` can therefore restrict a grade read to big depots. A required value
through `Leaf` works too. The JOINED LEFT exception below applies to all these direct columns.

#### The root reads a grade through Big

A plain depot can supply its grade too. A query already restricted by `ofType` could return exactly
the right rows before this check. The column check cannot use that filter as proof. On SINGLE_TABLE, read
the grade through its declaring entity and keep the filter.

```java
var failing = query(column(BIG, "grade"), f -> f.ofType(ROOT, Big.class));
var query = query(column(ROOT.treat(Depot.class), "grade"), f -> f.ofType(ROOT, Big.class));
```

=== "Plain JPA"

    ```java
    List<Row> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<Row> rows = repository.findAll(query, Limit.unlimited());
    ```

Both definitions intend the same two rows, `(4, 34)` and `(5, 35)`. Adding this filter to a query that
didn't have it would remove the other posts. On JOINED without a discriminator an earlier type-filter
check can itself refuse the query on Hibernate 6.6.

#### The next post supplies a grade through LEFT

On JOINED, post 4 points to a plain depot. Its treated grade should be null. Reading 4 instead would
even make the grade equal to post 4's code. A `distinctFromColumn` or `notDistinctFromColumn` filter
may have returned the right rows and count as long as every leaked grade differed from the code.
Equality reverses the answer, so both comparisons are refused too. Use INNER if you only want posts
whose next post is a Big or a Leaf.

```java
var failing = query(column(NEXT.treat(Big.class), "grade"), f -> f);
var inner = TableField.<Post, Post>join(ROOT, "next", INNER).treat(Big.class);
var query = query(column(inner, "grade"), f -> f);
```

=== "Plain JPA"

    ```java
    List<Row> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<Row> rows = repository.findAll(query, Limit.unlimited());
    ```

INNER returns `(2, 35)` and `(3, 34)`. It drops posts 1, 4, 5 and 6, which LEFT would keep with null grades.

#### The next post supplies a code through LEFT

On JOINED without a discriminator, selecting only the inherited code through this LEFT step can lose
the code even for a Big. If you want the next post's code for every type, remove the treat.

```java
var failing = query(column(NEXT.treat(Big.class), "code"), f -> f);
var query = query(column(NEXT, "code"), f -> f);
```

=== "Plain JPA"

    ```java
    List<Row> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<Row> rows = repository.findAll(query, Limit.unlimited());
    ```

All six posts remain. Their values are `6, 5, 4, 3, 2, 1` instead of `null, 5, 4, null, null, null`.
If you need those nulls and also want a plain column from Big's own table, selecting it through
the same treat keeps the subtype table in the query. This cannot fix the grade example above.

On JOINED, a LEFT association below the same treat can keep the subtype table needed for the code. That preserves
the original rows and nulls when you already need the association. It cannot limit grade to Big.

#### Two treats share a join

Hibernate combines the types requested on one join. An untreated read of the joined entity's
id or another attribute can also lift the restriction, even in a filter or order key.
A plain column can still work if it gives null on other types and absent targets.
For example, you can read the next post's code alongside the width declared by Big.

Even with INNER, asking for the next depot's code
alongside the next big depot's grade can show a plain depot's grade. If you want the grades of **all**
depots, use the wider treat for both columns. Here the extra selection requests code too.

```java
var next = TableField.<Post, Post>join(ROOT, "next", INNER);
var depot = next.treat(Depot.class);
var grade = column(depot, "grade");
var code = column(depot, "code");
var query = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(grade)))
        .select(SelectSet.of(ID, grade, code)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc()).build();
```

The same four posts remain. Posts 1 and 4 now get grades 36 and 4 where a Big-only read wanted null.
For disjoint types on JOINED, a shared INNER join can even keep unrelated posts. Run one INNER query
per type, for example `query(column(next.treat(Big.class), "width"), f -> f)` for posts 2 and 3
and `query(column(next.treat(Other.class), "otherNo"), f -> f)` for post 5.

#### When the same join has two jobs

On SINGLE_TABLE and TABLE_PER_CLASS, Hibernate can limit a treated LEFT join to the requested
types even where you need the original join. A further join or a test on the entity itself
can then miss other posts. Give the second to-one read an alias unused anywhere in the statement.
In this SINGLE_TABLE example the treated join already uses `"independent"`, so choose `"fresh"`.

```java
var next = NEXT.as("independent");
var width = column(next.treat(Big.class), "width");
var fresh = NEXT.as("fresh");
var unsafeCode = column(TableField.join(next, "next", LEFT), "code");
var code = column(TableField.join(fresh, "next", LEFT), "code");

var query = ModelQuery.<Post, Row>builder(ROOT, r -> new Row(r.get(ID), r.get(width)))
        .select(SelectSet.of(ID, width, code)).primaryKey(PrimaryKey.of(ID)).orderBy(ID.asc()).build();
```

Selecting `unsafeCode` instead of `code` is refused. The independent join keeps all six posts.
For an entity test, change `cb.isNotNull(next.resolve(j))` to
`cb.isNotNull(fresh.resolve(j))` inside `customize`. This keeps all six here because every
post has a next post. A missing next post would fail the test.

The same risk applies when a subquery reads the untreated outer join, even on INNER.
Give the outer reference its own to-one join too.

```java
var unsafe = query(width, f -> f.exists(SubSelect.of(ID),
        (a, o) -> a.compare(column(ROOT, "code"), Op.EQ, o.column(column(next, "code")))));
var safe = query(width, f -> f.exists(SubSelect.of(ID),
        (a, o) -> a.compare(column(ROOT, "code"), Op.EQ, o.column(column(fresh, "code")))));
```

Here every code has a match. LEFT keeps all six posts, with widths only for posts 2 and 3.
Starting both paths with INNER keeps just posts 2 and 3.

If the association belongs to Big, a second untreated join cannot reach it. There is no
equivalent single read for this LEFT path. Start a second query at Big.

```java
var unsafe = query(column(TableField.join(NEXT.treat(Big.class), "via", LEFT), "code"), f -> f);
var big = TableField.root(Big.class);
var key = ColumnField.of(Row.class, big, "id", Long.class);
var via = column(TableField.join(big, "via", LEFT), "code");
var values = ModelQuery.<Big, Row>builder(big, r -> new Row(r.get(key), r.get(via)))
        .select(SelectSet.of(key, via)).primaryKey(PrimaryKey.of(key)).orderBy(key.asc()).build();
```

With `via` pointing back to the same Big, this returns only `(4, 4)` and `(5, 5)`.
Match the next post's id to the first value and leave unmatched posts empty.

#### When one parent has children of several types

Suppose instead that all six posts point to post 1 and `children` is the inverse of `next`.
On SINGLE_TABLE and TABLE_PER_CLASS a treated LEFT collection can hide children. A parent
with only one child can conceal this problem. The filter must need a non-null value from
one of the types the join is treated as. With two treats, either one suffices. An OR that
requires a different type on each arm is still refused. Other checks still apply, including
the TABLE_PER_CLASS check for extra tables in the union.

```java
var children = TableField.<Post, Post>join(ROOT, "children", LEFT);
var width = column(children.treat(Big.class), "width");
var unsafe = query(width, f -> f);
var matching = query(width, f -> f.isNotNull(width));
var child = TableField.<Post, Post>join(ROOT, "children", INNER);
var onlyBig = query(column(child.treat(Big.class), "width"), f -> f);
var all = query(column(child, "code"), f -> f);
```

On SINGLE_TABLE the filter keeps the two non-null widths, 54 and 55. INNER keeps both Big
children even if a width is null. To get all six children, run `all` separately. Adding a
second collection join can multiply the rows. For paging, include a child key in the order
to break ties between children of the same parent.

#### When a default can appear on another type’s row

Suppose `Big.active` has a database default. With JOINED, a plain depot has no row in the Big
table. With TABLE_PER_CLASS the other branches supply null. In both cases read `active` just as
you would a plain column of Big. A default on `Depot.grade` still belongs to all depots.

With SINGLE_TABLE, a plain depot can get the default too. Require Big rows, for example with
`Big.width > 0` if only positive widths count. A missing target gives null even with a default.
A wider read on the same join can remove the restriction.

These rules also apply to database-generated values and embedded fields. A timestamp set in
memory by `@CreationTimestamp` follows the plain column rules. Map schema defaults explicitly.
If the message says defaults could not be read, restore the Model Query integration when building
the session factory or start at `Big` if only big depots are wanted.

Check every mapping of the same physical table and column, even a read-only alias. If the
mapping promises nulls on other types' rows, keep those nulls in old data, triggers and any
defaults or generated values the mapping doesn't declare.

A simple type such as `integer`, `varchar(20)` or `numeric(19,2)` can establish that the mapping
sets no default. Nonblank `@Column(options = …)` on Hibernate 7 or any suffix in `columnDefinition`
can supply values on other types' rows. Even a harmless suffix blocks this proof. Move a check
constraint out of the definition on SINGLE_TABLE.

```java
// Before
@Column(name = "safe_no", columnDefinition = "integer check (safe_no > 0)")
Integer safeNo;
```

```java
// After
@org.hibernate.annotations.Check(constraints = "safe_no > 0")
@Column(name = "safe_no")
Integer safeNo;
```

This keeps all six posts with nulls outside Big. If you only want matching rows instead,
use `query(column(BIG, "safeNo"), f -> f.isNotNull(column(BIG, "width")))` for posts 4 and 5.

#### Calculations can give a value for a missing row

Unless Hibernate checks the type around the whole read, formulas and custom reads require
a matching row of the requested type. A LEFT join can miss its target. Even a RIGHT join
on a separate path can leave the calculation without a row. For example, on JOINED the
following fields cannot be selected together.

```java
var required = TableField.<Post, Post>join(ROOT, "next", INNER).treat(Big.class);
var right = TableField.<Post, Post>join(ROOT, "next", RIGHT).as("unmatched");
var unsafe = column(required, "calculated");
var code = column(right, "code");
```

Keep the RIGHT join and the target id in the first read. Use the Big root and key above
in a separate query and match by target id. Leave missing values empty.

```java
var value = column(big, "calculated");
var values = ModelQuery.<Big, Row>builder(big, r -> new Row(r.get(key), r.get(value)))
        .select(SelectSet.of(key, value)).primaryKey(PrimaryKey.of(key)).orderBy(key.asc()).build();
```

The second query returns only `(4, 54)` and `(5, 55)`.

A filter through an association declared on Depot can give the right rows today yet be refused.
For example, if `onward` points back to the same depot, a LEFT join through Big followed by
`onward.code > 0` keeps posts 4 and 5. Require `Big.width > 0` too, or join `onward` with INNER.
Both keep those same two posts here. The width filter drops nonpositive and null widths in other
data. INNER drops unmatched rows, which the code filter already excludes.

A formula such as `coalesce(width, 0)` can give you zero for an absent Big. A custom SQL read on a
column can do the same. If you only need big depots with positive width, require their plain width.

```java
var query = query(column(BIG, "calculated"), f -> f.gt(column(BIG, "width"), 0));
```

Only posts 4 and 5 remain, with values 54 and 55. Run either query as follows.

=== "Plain JPA"

    ```java
    List<Row> rows = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<Row> rows = repository.findAll(query, Limit.unlimited());
    ```

### Capability refusal (`MQ4016`)

Execution fails with `MQ4016` when a query asks for a shape or use set that cannot be reliably rendered:

- **Writes**: Bulk updates (`ModelUpdate`) or deletes (`ModelDelete`) with treated conditions in `where`, or returning
  models with treated attributes.
- **Grouping and aggregation**: Group keys or aggregate function arguments over treated columns (`GROUP_BY` or
  `AGGREGATE`), except for correlated counts over their own treated root.
- **Child statements**: Treated attributes in fetch-plan child queries (`CHILD`).
- **Set operations**: `distinct()` or non-ALL set operations that require the hidden `mq_0id` anchor. A branch requires
  it only when it reads a treated column itself and does not select the root ID; a branch over another source does not.
- **`exists` through a subtype's join-table to-one**: on a `JOINED` hierarchy, `exists` over a to-one that a subtype
  maps with `@JoinTable` is rejected. Join that to-one with `LEFT` and put a condition on its id instead, such as
  `isNotNull` on the joined `id` column.
- **Embeddables through a subtype**: Hibernate does not limit what is read inside an embeddable to the subtype's rows.
  On a `SINGLE_TABLE` hierarchy, a collection there and a one-to-one without its own foreign key column are rejected,
  unless the other side of the one-to-one is typed as the subtype. So are an embeddable that a supertype declares, and
  every embeddable of a `TABLE_PER_CLASS` hierarchy. Use an entity join, map the association on the entity, or read a
  supertype's embeddable through the supertype.
- **Mapping restrictions**: Hierarchies mapped with `@SQLRestriction` on a subtype in Hibernate 6.6, hierarchies with
  `@DiscriminatorValue("null")` or `("not null")`, or hierarchies using composite IDs (`@IdClass` or `@EmbeddedId`).
  A null or not-null discriminator value in a mapping file is refused too, and so is a secondary table or a forced
  discriminator there on a `JOINED` hierarchy.

Some mapping-file facts are not detected, so check them yourself: a restriction on a subtype (6.6 ignores it, 7.4 fails
at startup), a secondary table on a `TABLE_PER_CLASS` entity, one on a `JOINED` entity that holds a single to-one and
nothing else, and `insert="false"` on a discriminator.

### Statement preflight

On supported Hibernate lines, before the first statement executes, the library runs a statement preflight. It translates
the criteria query into Hibernate's SQL AST without executing JDBC calls and inspects table references and joins.

If the AST reveals that Hibernate has narrowed the query unintentionally (for example, pruning outer joins or
restricting base rows), or if an unknown AST structure is encountered, the preflight fails closed with `MQ4016`. Keyset
and export page shapes are also preflighted before page 1 executes.

The preflight also runs when only a source the query reads or joins has a treated body. Untreated joins and `exists`
conditions beside it, to-one, to-many or over an element collection, are recognized and keep their rows on every
inheritance strategy. An untreated `SINGLE_TABLE` or `JOINED` join that Hibernate narrows by its discriminator is not
checked.

## What to check before deploying

Before deploying queries with inheritance roots:

1. **Verify your Hibernate version**: Ensure you are running a supported minor release: **Hibernate 6.6.x** or
   **7.4.x**. A newer or unmeasured minor line refuses treated paths by design with `MQ4014`.
2. **Run offline portability checks**: Use `model-query-portability` in unit tests:

=== "Plain JPA"

    ```java
    PortabilityCheck.of("shop", ModelQueryConfig.defaults())
            .sweep(PaymentQueries.class)
            .assertPortable();
    ```

=== "Spring repository"

    ```java
    PortabilityCheck.of(entities, ModelQueryConfig.defaults())
            .sweep(PaymentQueries.class)
            .assertPortable();
    ```

   `PortabilityCheck` verifies all treat sites against the allow-list offline without requiring a live database,
   detecting `MQ4014` and `MQ4016` configuration issues before deployment.
3. **Use single-column IDs**: Polymorphic hierarchies should use a single `@Id` attribute rather than `@IdClass` or
   `@EmbeddedId`.
4. **Check `TABLE_PER_CLASS` downcast joins**: An `INNER` join that downcasts a `TABLE_PER_CLASS` base entity and
   reads an inherited attribute is refused with `MQ4016` by the statement preflight, because the union keeps a branch
   for base rows the join cannot exclude (D-161). Make the base entity abstract, declare the join `LEFT` (base rows
   then read `Optional.empty()`), or read only subtype-own columns.
