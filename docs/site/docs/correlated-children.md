# Correlated children

For each order, find the same customer's orders with a higher id. A key alone can't express both tests.
A **correlated child** uses a predicate that compares child columns with parent columns. Each parent gets
its own list, even when several parents match the same order.

All new types and members for correlated children are `@Incubating` (R-FCH-25).

## Declare the result

```java
@QueryModel(root = OrderEntity.class)
public record OrderPeers(@PrimaryKey Long id, @Child(correlated = true) List<OrderRef> later) {}

@QueryModel(root = OrderEntity.class)
public record OrderRef(@PrimaryKey Long id) {}
```

Use `List<C>` for many matches or `Optional<C>` for at most one. The processor generates a
`CorrelatedChildField<OrderPeers, OrderRef>` for `LATER` and leaves it out of the keyed child index.
It reports `MQ3409` if you supply `key`, `foreignKey` or `through`, or if the child model is grouped or
lacks a `@PrimaryKey`. The same error applies to a parent rooted at a `@SourceModel` or lacking a single
plain entity `@Id`. Composite, embedded and association-valued ids don't qualify.

## Match orders and choose a bound

The two models read the same entity. Define a customer id column for each side so the compiler can
check which one belongs to the parent.

```java
var root = TableField.root(OrderEntity.class);
TableField<OrderEntity, CustomerEntity> customer = TableField.join(root, "customer", JoinType.LEFT);
var parentCustomer = ColumnField.of(OrderPeers.class, customer, "id", Long.class);
var childCustomer = ColumnField.of(OrderRef.class, customer, "id", Long.class);

var plan = FetchPlan.of(QOrderPeers.ALL)
        .child(QOrderPeers.LATER, FetchPlan.of(QOrderRef.ALL), (f, outer) -> f
                .compare(childCustomer, Op.EQ, outer.column(parentCustomer))
                .compare(QOrderRef.ID, Op.GT, outer.column(QOrderPeers.ID)),
                q -> q.orderBy(QOrderRef.ID.desc()).maxPerParent(4));

var query = QOrderPeers.query().where(f -> f.between(QOrderPeers.ID, 995L, 1004L))
        .orderBy(QOrderPeers.ID.asc()).fetch(plan).build();
```

`FetchPlan#child(field, plan, correlation, query)` takes all four arguments. The correlation runs once
as you build the immutable plan. `Outer.column` lifts a parent column into the child's predicate, where
`Filters#compare` compares the two columns. Naming the same child twice fails with `MQ1703`.

For a preview, replace `.maxPerParent(4)` with [`.firstPerParent(4)`](fetch-plans.md#first-n-children-per-parent).
Each parent keeps its first four distinct matches in child order. The database ranks them after applying the
correlation. This requires a keyed list, the Hibernate renderer and window functions.

**Choose a bound that every parent should satisfy.** With `maxPerParent(4)`, a fifth match fails the load
with `MQ2603`. You never get a truncated list. A round with ten parent keys also has a safety cap of 41 rows
(`keys × n + 1`). Reaching that cap raises `MQ2603` even if a to-many order produced repeats that would later
collapse. To read every match, replace `.maxPerParent(4)` with `.unbounded()`. This clears any earlier bound.
A broad predicate can match every child to every parent.

=== "Plain JPA"

    ```java
    List<OrderPeers> orders = executor.list(query, Limit.of(10));
    ```

=== "Spring repository"

    ```java
    List<OrderPeers> orders = orderRepository.findAll(query, Limit.of(10));
    ```

## Entity joins on child models

A generated correlated child can use `@JoinEntity` directly and through a nested `@Join`. Here the inner join
keeps only lines with a matching detail. The previous line has its own entity join. These models show the
`checkedMatched` part of the order.

```java
@QueryModel(root = OrderLine.class)
@FilterColumn(name = "ORDER_ID", path = "orderId")
@JoinEntity(name = "detail", entity = Detail.class, keyValidation = KeyJoinValidation.TRUST,
        on = @JoinEntity.On(column = "id", attribute = "lineId"))
public record TrustedLine(@PrimaryKey Long id,
        @Column(entityJoin = "detail", attribute = "id") Long detailId) {}

@QueryModel(root = OrderLine.class)
@FilterColumn(name = "ORDER_ID", path = "orderId")
@JoinEntity(name = "checked", entity = CheckedDetail.class, type = JoinKind.INNER,
        uniqueness = Uniqueness.ASSERTED, keyValidation = KeyJoinValidation.CHECK,
        on = @JoinEntity.On(column = "id", attribute = "lineId"))
public record CheckedLine(@PrimaryKey Long id,
        @Column(entityJoin = "checked", attribute = "id") Long detailId,
        @Join Optional<TrustedLine> previous) {}

@QueryModel(root = Order.class)
public record JoinedOrder(@PrimaryKey Long id,
        @Child(correlated = true) List<CheckedLine> checkedMatched) {}
```

Set `ranked` to `false` to load every matching line or `true` to keep the highest line ID per order.
An order without a match gets an empty list. With checked validation, a duplicate match on a loaded line
fails with `MQ2213`. A ranked load doesn't check lines below the limit. Child key groups fail with `MQ1711`.

```java
boolean ranked = false;
var plan = FetchPlan.of(SelectSet.of(QJoinedOrder.ID))
        .child(QJoinedOrder.CHECKED_MATCHED, FetchPlan.of(QCheckedLine.ALL.with(QCheckedLine.PREVIOUS)),
                (f, outer) -> f.compare(QCheckedLine.ORDER_ID, Op.EQ, outer.column(QJoinedOrder.ID)),
                q -> ranked ? q.orderBy(QCheckedLine.ID.desc()).firstPerParent(1) : q.unbounded());
var query = QJoinedOrder.query().fetch(plan).orderBy(QJoinedOrder.ID.asc()).build();
```

=== "Plain JPA"

    ```java
    List<JoinedOrder> orders = executor.list(query, Limit.unlimited());
    ```

=== "Spring repository"

    ```java
    List<JoinedOrder> orders = orderRepository.findAll(query, Limit.unlimited());
    ```

## What the second statement sees

The parent query finishes its own statements first, including any primary-key-first selection or inline
count. Children load for the returned parents on offset and keyset pages, on each export batch and with
`byKeys`. The executor uses the parent entity's raw `@Id`, selected even when hidden or different from the
model's `@PrimaryKey`.

**Use a snapshot transaction when both reads must agree.** The child statement reads the parent again.
A parent deleted between reads gets no children. Even in a snapshot, a function such as a statement clock
can change between reads. Supply a fixed value when both predicates need the same time.

Each round has two roots with separate aliases and joins. The child customizer can replace the child's
filters. The engine then adds the correlation and the parent key restriction once each. The customizer sees
the parent's entity in `query.getRoots()` as well, so it must resolve the child's paths through its
`JoinContext`, as for a `through` child. A predicate put on the parent's root filters parents and silently
drops children, and under a self-correlation both roots have the same Java type. Every lifted join
uses `LEFT`, preserving its `ON` and replaying the parent's non-parameterized `joinFilter`. That keeps a
missing association visible to `isNull` and `or`. A correlation through a child collection uses a semi-join
so the child's own filters can match a different element.

Correlation binds reduce the number of keys per round. If even one key won't fit, `MQ1307` fails before
any statement. The loader groups by parent id, removes duplicate child primary keys within each group and
uses the child order with its primary key as a tie-breaker. Each copy of a shared child gets its own nested
loads. Two distinct matches for an `Optional` raise `MQ2601`. A returned parent key outside the round raises
`MQ2604`.

### Limits checked before the parent runs

The plan rejects invalid correlations even for an empty page. Checks needing provider mappings or a
customizer run when building the child statement.

- `MQ1309` means the predicate lifts no parent column.
- `MQ1310` means a lift escaped its correlation or crossed a second subquery level. A path `exists` may
  read the lift. A nested sub-select `exists` or scalar subquery may not.
- `MQ1311` covers a path starting at another root or crossing a to-many association.
- `MQ1711` rejects key groups and a missing bound. Lift only from the parent root or its plain to-one
  associations. Embedded steps, entity joins, source joins, treated parent nodes and joins whose bound
  `joinFilter` reads a `QueryParam` all fail this check; the last fails when the parent query is built.
- `MQ1711` also rejects a correlation that reads a `QueryParam`, even inside a sub-select: a parent
  call's bindings don't reach the child's statement, and a parameter in the correlation is not a supported shape. Write the value as a literal instead.
  A hand-written field whose child query is grouped or has no primary key fails too.
- `MQ1711` also rejects another correlation's lift and reuse of a lift in the child's own `where`, order,
  selection, join filters, customizer or nested plans at any depth. A correlated grandchild may define
  its own correlation with its own lifts.
- `MQ4016` rejects a treated node on the child side of the correlation, regardless of renderer support.

## Test the plan and snapshot the SQL

Use the [testing API](testing.md) to check both comparisons independently of SQL aliases. With
`compare` and `outer` from `FilterMatchers`, the plan assertion is

```java
assertThatQuery(query).child(QOrderPeers.LATER).hasCorrelation(
        compare(childCustomer, Op.EQ, outer(parentCustomer)),
        compare(QOrderRef.ID, Op.GT, outer(QOrderPeers.ID)));
```

Capture the parent statement and each child round separately. For a focused snapshot, the project uses
`ChildStatements.run` (not-API, `jpa.vendor`) with the child load and two known parent ids. The portability dry run
uses two placeholder keys and the actual parent root, even for nested loads. Check both predicates, the key list
and the raw parent id selected last. A simplified round for the example looks like this.

```sql
select c.id, p.id
from orders c, orders p
where c.customer_id = p.customer_id and c.id > p.id and p.id in (?, ?)
order by c.id desc
```

The project's differential tests compare batched rounds with an internal engine reference path. It loads
one parent at a time using a correlated `exists` sub-select with its own parent key bind. The tests check
that both paths return the same rows in the same order.
