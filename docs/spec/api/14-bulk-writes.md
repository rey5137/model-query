# 14 — Writes

**Covers:** `ModelUpdate`, `ModelDelete`, change sets (`Changes<M>`), how a bulk write renders and runs, and the
executor's `update`/`delete`; from M10 the inserts (`ModelInsert`, `ValuesInsert`, `ModelPersist`, §10); from M11
entity mode, `persist` returning a model and write assignments (§11).
**Read when:** working on M6, M10 or M11, or deciding whether a write belongs in this library at all.
**Owns:** `R-WRT-*`, `AC-WRT-*`. **Status: M6, before 0.1.0; §10 M10, 0.3.0; §11 M11, 0.4.0.** `@Incubating` until
the M8 API review; the insert types and §11's surface stay `@Incubating` (D-85, D-116, D-118). Update models are
generated as in `processor/31` §6; the reasoning is D-14 and D-17, for inserts D-116 and D-117, and for entity writes
D-118.

---

## 1. Scope

**R-WRT-01** A bulk update or delete is "change the rows these filters match", rendered as one JPA `CriteriaUpdate` or
`CriteriaDelete`, or a chunked series of them (R-WRT-17); a bulk insert is detailed in §10. It reuses the `Filters` DSL
(`api/12`), join resolution (`api/10`), converters and the vendor's limits. It never loads an entity, and runs no
lifecycle callback, cascade, Bean Validation or Envers audit: those stay with JPA entity writes (INV-1, D-14). Every
write method's Javadoc says so. The exception is an update or delete built with `throughEntities()` (§11, D-118): it
reuses the same filters and chunking, but loads the matched entities chunk by chunk and writes them through the
`EntityManager`, so callbacks, listeners and audits run.

## 2. Change sets

Writing `set(...)` once per field is tedious for a wide entity, and cannot express "only the fields the client sent".
An update model lists the writable attributes once:

```java
@UpdateModel(root = OrderEntity.class)
@FilterColumn(name = "CREATED_AT", path = "createdAt")                 // filter-only, as on query models
@FilterColumn(name = "CUSTOMER_COUNTRY", path = "customer.country")
public record OrderPatch(                       // a class works too; it is only read by the processor
        @PrimaryKey Long id,                    // the entity id; never written; used by whereKey(...)
        OrderStatus status,                     // converter from @Column or the entity mapping, as for queries
        BigDecimal total,
        Instant deliveredAt,
        String note,
        @Column(attribute = "customer") Long customerId) {}   // to-one by id: writes the foreign key

OrderPatchChanges c = QOrderPatch.changes()
        .status(OrderStatus.SHIPPED)
        .deliveredAt(null);                     // explicitly NULL; total, note, customerId not set

c.isSet(QOrderPatch.TOTAL);                     // false
c.unset(QOrderPatch.STATUS);                    // drop a field again

long n = executor.update(QOrderPatch.update(c).whereKey(id).build());
// UPDATE orders SET delivered_at = NULL, version = version + 1 WHERE id = ?
```

**R-WRT-02** A change set records which setters were called. "Set to NULL" and "not set" are different states and
stay different through `assignments()` (R-WRT-13).

**R-WRT-03** A change set also has a no-arg constructor and JavaBean setters, so it binds straight from a PATCH request
body. Binders such as Jackson call only the setters of properties that are present, so `{"note": null}` clears `note`
and a body without `note` leaves it alone. `core` needs no Jackson dependency for this.

```java
@PatchMapping("/orders/{id}")
void patch(@PathVariable long id, @RequestBody OrderPatchChanges changes) {
    orders.update(QOrderPatch.update(changes).whereKey(id).build());
}
```

**R-WRT-04** `OrderViewChanges.from(view, QOrderView.EDITABLE)` (a query model with `generateChanges = true`,
`processor/30` R-PROC-19) copies the named columns from a model instance, NULLs included. There is deliberately no
"ignore nulls" copy, because that is how a PATCH endpoint loses the ability to clear a field.

## 3. Update definition

```java
// A column the server sets stays out of the update model bound from requests (R-WRT-13).
static final ColumnField<OrderPatch, OrderEntity, Instant> UPDATED_AT =
        ColumnField.of(OrderPatch.class, QOrderPatch.ROOT, "updatedAt", Instant.class);

// QOrderPatch.update(changes) is ModelUpdate.builder(QOrderPatch.ROOT).primaryKey(QOrderPatch.PK).set(changes).
// Each stage returns a new immutable builder; the order is assignments, one row choice, options (D-60).
ModelUpdate<OrderEntity, OrderPatch> u = QOrderPatch.update(changes)
        .set(UPDATED_AT, now)                              // extra assignment
        .setNull(QOrderPatch.NOTE)                         // NULL must be explicit
        .setExpression(QOrderPatch.TOTAL, (path, cb) -> cb.prod(path, rate))   // escape hatch
        .where(f -> f.lt(QOrderPatch.CREATED_AT, cutoff)
                     .eq(QOrderPatch.CUSTOMER_COUNTRY, country))   // joined: the tree renders in one EXISTS (R-WRT-10);
                                                                   // a second where, or all(), doesn't compile
        .keepVersion()                                     // opt out of the version increment (R-WRT-16)
        .chunked(ChunkOptions.size(1_000))                 // optional: key-first chunks (R-WRT-17)
        .build();

ModelUpdate<OrderEntity, OrderPatch> v = QOrderPatch.update(changes)
        .whereKey(id)
        .expectVersion(version)                            // AND version = ? (R-WRT-16)
        .build();

ModelDelete<OrderEntity, OrderPatch> purge = QOrderPatch.delete()
        .all()                                             // every row; no where after this (R-WRT-12)
        .build();
```

**R-WRT-05** `build()` returns an immutable `ModelUpdate` (INV-9), as `ModelQuery` does. `set(Changes)` copies the
change set's `assignments()` when it is called, so changing the change set afterwards changes neither the builder nor
an update already built.

**R-WRT-06** `set` accepts only `ColumnField<M, E, C>` whose table is the root entity type `E`, so most joined columns
do not compile (P-2). A join back to the same entity type (a self-reference) passes the type check and throws `MQ1604`
at `build()`. `set(col, null)` throws `MQ1603`: NULL is written only through `setNull` or a change set.

**R-WRT-07** `set(Changes<M>)` adds every column the change set marked. An update whose assignment list is empty —
typically an empty change set — is a no-op: `update` returns 0 without running SQL. With `expectVersion` it still runs
and increments the version, so a stale version still throws; with `keepVersion` as well there is nothing to write and
`build()` throws `MQ1606`. A caller that must tell "nothing to write" from "no row matched" checks
`Changes#isEmpty()` first.

**R-WRT-08** `whereKey(key)` and `whereKeys(keys)` filter by the root entity's id, single or composite. A definition's
`@PrimaryKey` must name exactly the id attributes of the JPA metamodel, else the definition's first execution throws
`MQ1608` before any statement, the flush included (`build()` sees no metamodel, INV-7; the processor reports `MQ3306`
earlier when it can see the entity; D-61): a key that is not the id could match several rows. `whereKeys` drops
duplicate keys, so each distinct key is written once, then splits the list across statements to the vendor's limits
(`engine/21` R-PAG-07), counting one bind parameter per key component plus the statement's own binds, `SET` values
included, at most the largest power of two of keys within them, and returns the summed count (D-63, D-80).

## 4. Delete definition

```java
long d = executor.delete(QOrderView.delete()
        .where(f -> f.eq(QOrderView.STATUS, "DRAFT").lt(QOrderView.CREATED_AT, cutoff))
        .chunked(ChunkOptions.size(5_000))
        .build());
```

**R-WRT-09** `ModelDelete` has the same `where`, `whereKey(s)`, `all()` and `chunked(...)` options as `ModelUpdate`,
and is immutable. A soft delete is an update (`set(DELETED, true)`); an entity mapped with Hibernate's `@SoftDelete`
gets that from Hibernate itself on a plain `delete`, which flags the rows and leaves them in the table.
`deleteReturning` refuses such a mapping before the flush (R-WRT-50, D-371).

## 5. Correctness

A bulk write affects exactly the rows the equivalent read returns (D-17). The rules below are how.

**R-WRT-54** *(INV-11, D-435, D-438)* **A write promises what it names.** Each named attribute is stored as the
mapping stores it, in rows the entity can address, and a row the write creates is one the mapping could
have created. What the mapping does besides is skipped and listed in the guide.

Before a flush, key draw or statement, the executor asks for the target's mapping facts once and
passes them to one gate in `core` (R-VND-13). For inserts, run it after metamodel validation and
immediately before the target checks. A refusal of the root takes precedence over advice about the
generator or id, overlap, conflict or to-one values. Other forms reach the gate after their existing
checks. Keep all metamodel, value and type checks. Ask once per execution, including a cached write
or one returning rows or keys, regardless of row or chunk count. A dry run uses the same gate.

For each reported kind and write form the table says to run, refuse with a diagnostic, or run with a
side effect named in the guide. Skip a missing entry and check the remaining traits. A later refusal
still applies. A test requires an explicit entry for every pair.
The entries are the same for every provider version and database. The facts are not: the provider module
reports what the running provider does with this mapping and these attributes (D-440).

| Write form | Several tables | Abstract | Abstract, row names no concrete class | Insert loses a column | Conflict skips a column |
|---|---|---|---|---|---|
| Bulk update | Run | Run | Run | Run | Run |
| Bulk delete | Run | Run | Run | Run | Run |
| Update `throughEntities()` | Run | Run | Run | Run | Run |
| Delete `throughEntities()` | Run | Run | Run | Run | Run |
| Insert-values, including `insertReturningKeys` | `MQ1805` | Run, documented | `MQ1805` | `MQ1805` | Run |
| Insert-select, including `chunked` | `MQ1805` | Run, documented | `MQ1805` | `MQ1805` | Run |
| Insert with `doUpdate` | `MQ1805` | Run, documented | `MQ1805` | `MQ1805` | `MQ1804` |
| Insert with `doNothing` | `MQ1805` | Run, documented | `MQ1805` | `MQ1805` | Run |
| `persist` | Run | `MQ1805` | `MQ1805` | Run | Run |

R-ERR-07 gives the messages. The columns follow `WriteTrait.Kind`:

- **Several tables** (`MULTIPLE_TABLES`): `JOINED`, a secondary table or a to-one's join table. A
  `TABLE_PER_CLASS` parent is not one.
- **Abstract** (`ABSTRACT`): `persist` cannot instantiate it. A bulk insert runs only when the discriminator is a
  formula on a `SINGLE_TABLE` root, where the row's values give the class. Values that give none store a row no
  read accepts, which the guide says.
- **Row names no concrete class** (`UNREADABLE_ROW`): every other abstract target, including one
  with no subclass. Report the abstract reason first whatever the order of the facts. The target alone
  decides this, even if a conflict would skip the row.
- **Insert loses a column** (`INSERT_LOSES_COLUMN`): a concrete `TABLE_PER_CLASS` parent with subclasses whose insert
  strategy stores only the id. Report the first attribute named besides the id, a version included, since
  the provider seeds it in the same insert. An insert of the id alone without a version runs. Refuse both conflict
  actions whole, since the statement cannot tell a hit from a miss beforehand.
- **Conflict skips a column** (`CONFLICT_SKIPS_COLUMN`): the same kind of parent where the provider drops a conflict
  assignment whose columns the insert leaves out. Compare columns, not paths: `customer` inserted covers
  `customer.id` assigned. Write assignments of an `UPDATE` count as assigned and the version always counts as inserted.

A concrete leaf written through one table is eligible (R-WRT-26).

**R-WRT-56** *(INV-11, D-438)* **When to refuse a write.**
Refuse a write the provider would run only when the assignment is known to store a wrong value
every time it runs, nothing raises an error and the message gives a simple, tested rewrite.
Check a conflict action even when no row conflicts.
Keep checks that protect an invariant. A check may give a coded error for a write that always fails.
Document known risks of writes that run. See D-438 for the checks still under review.

Use each reported fact independently. An absent provider, an empty answer or an unanswered part of
a key adds no refusal. Never count an unanswered part as holding the id. Keep checking the other
parts and apply existing checks of known defects. R-WRT-57 decides a copy as one expression and a key
inside a document.

**R-WRT-57** *(INV-11, D-440)* **Assigning a whole key.** Before SQL, ask the provider what one assignment of the
rendered path does to the key's columns (`ForeignKeyLookup.assignment`, R-VND-13). A key here is a to-one, an `@Any` or
the id below a to-one.

| Answer | A value or `null` | An expression or a row copy |
|---|---|---|
| `WHOLE` | Run | Apply the copy rules below |
| `REPEATS_FIRST`: a value is split, an expression is repeated in every column | Run | Refuse |
| `FIRST_MEMBER`: one member of a document takes the whole key | Refuse | Refuse |
| `REPLACES_DOCUMENT`: other members of the document are lost | Refuse a whole key of several columns | Refuse |
| `UNKNOWN` | Run | Apply the copy rules below |

- Use `MQ1609` for a bulk `setExpression`, `MQ1004` for a bulk `set` or `setNull` and `MQ1804` for a conflict
  assignment. An insert never asks: the provider's error for a composite key inside a document stands.
- Ask after the existing checks of the expression, and with the path the renderer uses. `body.dest` typed as the
  target's `@EmbeddedId` renders `body.dest.id`.
- First check that the root owns the key. A copy onto an inverse side overwrites the row's own primary key, and a
  formula or mixed key has no column of its own to fill. Refuse both with the same codes whatever the answer.
- Decide a conflict copy from the assignment and the mapping before the flush or any key draw. For
  `setExpression` on a to-one with several columns refuse a dotted name or a name that renders unchanged
  (`MQ1804`). A root to-one rendered through its `@EmbeddedId` keeps running. Call the conflict function once
  per statement. Keep the split assignments for `setFromRow` (R-WRT-34).
- For a to-one still assigned as one expression whose mapping reports several columns, refuse unless this is a
  bulk update, the provider answers `WHOLE`, the key references the target's primary key, the column is typed as
  the target entity and the expression's Java type is assignable to that type. A bulk column declared as the
  composite id still fails the earlier type check (`MQ1001`, AC-WRT-57). An entity column given an id, an
  embeddable or `fk(path)` fails with `MQ1609`.
- Accept a non-path expression of that type. For a path require a to-one of the update's own root, reached
  through embeddables only. Walk its parents to that root. Refuse another `From`, a treat, a collection element
  or an unknown parent. Require a reported reference to the target's primary key and `LOCAL_COLUMN` for every
  id part. A join table, secondary table, inverse side, `@NotFound` or missing answer fails this check. An
  inner join can skip a row whose source is NULL, losing every other assignment to that row too.
- Check the bulk expression rendered for each execution, including each chunk and run of selected keys, without
  calling its function again. If a later chunk returns another kind of expression, its refusal can follow
  earlier chunks that have already run.
- One column or an unreported width adds no refusal. The provider's answer above still applies, including to
  an `@Any`. A copy between keys that reference different attributes can still store the wrong key (D-440).
- For a bulk copy or a document assignment name the path, the effect and the rewrite. Where the key references the
  primary key and does not share the root's, recommend assigning each id attribute separately in `doUpdate` or in
  a JPQL update. Otherwise recommend a
  parameterized native update of every foreign key column. That is the only rewrite below an embeddable of a document
  or for a document inside a struct, where a separate assignment replaces the document too.
- A copy onto a composite `@MapsId` to-one runs where the answer is `WHOLE` and changes the row's id, as one of a single
  column does. The guide says so.

**R-WRT-55** *(INV-11, D-436)* **Check what the supplied value holds.** After the mapping checks, before a
flush, key draw or statement, check each non-null entity value against the attributes referenced by its
foreign key. Check on every execution, across every row before the first chunk, even on a conflict miss.
Walk through whole embeddables at any depth, including the root's id and a target id supplied as a value.
Follow the actual value, including subtype members, generic associations and paths through a target id.
Ask the provider about each non-null association, including those in the key itself (R-VND-13). A
discriminated association needs an id. Refuse only a value the provider reports as lacking what the key
references. No answer, for a value or because there is no reader, is no reason to refuse: the value is
left to the provider. One check then stays, for a to-one the column assigns directly whose key is
reported to have several columns that reference other attributes than the id. There an id is refused, and
so is an instance that is not managed and loaded, or a proxy whose target is not mapped on getters throughout.

- A complete detached or transient instance works, including an unmapped subclass resolved through its
  nearest mapped entity. An id is required only if referenced. Never save an instance to obtain its id.
  An ordinary reference by id or `@Any` stays unloaded with no select, including with subclasses and
  when detached. A bulk `set` on a root to-one whose target has a single derived id (`@Id @OneToOne`)
  checks and binds the supplied instance directly. A primitive zero is a value. A null alternate
  attribute read from a loaded, managed instance is a real null. On a detached or transient instance
  it is missing. A null version alone does not invalidate an id the statement binds.
- A proxy for a single alternate attribute can supply it through its implementation. Where the mapping
  reads a composite alternate key directly, require a managed proxy and getter access throughout the
  mapped type, including embedded and inherited attributes. Treat a known unloaded enhanced attribute
  or an inaccessible detached proxy attribute as missing.
- A column is open when its declared type admits both the target and its id: `Object`, or a type both
  share such as `Serializable` or `Comparable`. The value then decides, not the column. Check an
  entity of the target's type, and a composite id that holds one, as any other. Refuse a value that is
  not one ("not an entity") only where the key has several columns that do not reference the primary
  key. Otherwise leave it to the provider unchanged: an id written through such a column keeps running.
  Check a composite id as well in a column declared by any other type it extends.
- Where the metamodel reports no type for the target's id (a derived id), nothing stops an unchecked cast
  from putting the target in a column of the id's type. The value decides there too.
- A value that is no entity in a column of the target's type, also after an unchecked cast, is left to the
  provider where the key references only the id, or where a bulk `set` turns it into a reference. Refuse it
  where the key references another attribute, and name that attribute. Refuse an entity the to-one cannot
  reference.
- **What an expression returns is not checked.** A `setExpression`, in a bulk update or a conflict action, can
  return an entity that lacks an attribute the key references, or another to-one whose key references
  other attributes, and store a wrong or null key. The caller chooses a result that gives what the
  assigned key references. The width and mapping checks of R-WRT-14 and R-WRT-51 still apply.
- A missing value is `MQ1004` for a bulk update, `MQ1801` for insert rows and constants (including
  insert-select), or `MQ1804` for a conflict action. Name the column, path and full path of each
  missing attribute (such as `id.p` inside an `@EmbeddedId`). Never print attribute values.
- Advise only what runs at that place: an instance loaded by `find`, or setting the named attributes.
  Where an insert or a conflict action assigns the target's id (a root to-one, or an open column that
  takes the id), the id instead, through a column of the id's type unless the column is open.
- This rule leaves `persist` and `throughEntities()` to the entity lifecycle.

**R-WRT-10** **Bulk writes never join.** `CriteriaUpdate` and `CriteriaDelete` have a root and no joins. A filter tree
that needs no join renders directly. If any predicate in the tree needs a join, the **whole tree** renders inside one
correlated sub-query over the root, built with the same `JoinContext` as the read path:
`EXISTS (SELECT 1 FROM orders o2 LEFT JOIN … WHERE o2.pk = o.pk AND <tree>)`, which works for composite keys too. The
tree is never split per predicate, because that changes what `not` and `or` mean: `not(eq(CUSTOMER_COUNTRY, "X"))`
excludes an order with no customer on the read path, while `NOT EXISTS (…)` would include it. `exists(...)` filters
stay correlated sub-queries inside the tree. *(D-177, D-181)* A read renders a `where` through a to-many join that
nothing else in its statement keeps the same way (`engine/20` R-EXE-16), correlated by entity equality instead of key
columns, since a read need not declare a primary key, and leaves the tree's top-level root terms (R-WRT-11) on its
root: a top-level `and` is split, never an `or` or `not`, so no meaning changes. The two agree on the rows a tree
chooses (AC-WRT-07).

**R-WRT-11** **Key-first bulk writes.** The rendering reads
the target table in a sub-query when R-WRT-10 builds one, when an `exists(...)` path or a sub-select (`api/12`
R-FLT-15) leads back to the root entity type, or when the root uses `SINGLE_TABLE` or `JOINED` inheritance.
This includes finding the enclosing row again for a custom predicate or operator in a path `exists`, even
when the path only goes away from the root (R-FLT-11, D-429). If the rendering reads the target and
`VendorProfile.targetTableInSubquery()` is false (MySQL, error 1093; `vendor/40` R-VND-11), the engine runs key-first:
select the matching keys with the query engine, then write `WHERE pk IN (…) AND <root predicates>` in chunks sized by
R-WRT-08. The root predicates are the top-level `AND` terms that need no join and no sub-query; re-applying them means
a row that stopped matching on its own columns between the two steps is not written. A change to a joined row in
between is not re-checked; `ChunkOptions.lockKeys()` selects the keys with `LockModeType.PESSIMISTIC_WRITE`, which on
MySQL also makes the select read current rows rather than the transaction's snapshot. The Javadoc states both. A
sub-query also reads the target table when it reads a second entity that shares one of the root's tables: `jpa`
intersects, ignoring case, the tables `ProviderSupport.tablesOf` reports for the root and for each entity an
`exists(...)` sub-query or sub-select reads, and where either set is empty, as without `model-query-hibernate`, compares the entities
alone, so two entities on one table then go undetected and MySQL fails loudly with error 1093 (`vendor/40` R-VND-13,
D-109). `core` reports the entities a sub-query reads, never a table (INV-7).
A wrapped term's sub-query reads its root entity and every entity its join tree reaches (R-SPR-19, D-322).
An implicit association path in the opaque predicate can also read the target without a visible join. Count the
target as a possible read whenever the write's `where` renders a wrapped term, even inside a `SubSelect`. Where
`targetTableInSubquery()` is false the write therefore runs key-first.

Without `chunked(...)`, a key-first update or delete completes every key select before its first write, including
all runs of `whereKeys`. It holds all selected keys in memory, discards each round's tuples and writes the keys
in the same runs within the R-WRT-08 clamp. Deduplicate by the keys returned from the database across all runs.
Two inputs can name the same row under the database collation. Compare binary keys and binary components
of composite keys by content, binding the original values. Apply relative assignments and the version increment
once per selected key. Skip empty runs. The result is the sum of the rows written. An earlier write cannot
change which rows a later select sees. Concurrent changes still depend on transaction isolation (D-427).

**Multi-table deletes (D-427).** On every vendor a bulk delete also selects keys first when both hold:

- The provider can evaluate the filter again after changing rows. Count hierarchy and secondary tables,
  separate collection and join tables, and a soft-delete plan that may repeat the filter. Ask
  `ProviderSupport.multiTableDelete` (R-VND-13). Include inherited and embedded collections, either side of a
  many-to-many and a one-to-many whose child maps its `mappedBy` association through a join table. A foreign
  key on the child alone needs no cleanup. Without an answer, count every entity hierarchy, annotated secondary
  tables, collection tables found through the metamodel and unresolved embedded types. Count a to-one whose
  member declares a join table or cannot be read.
- The filter renders any sub-query or contains an opaque term. A custom or isolated predicate, a filter operator,
  an `Expr.function(...)` call or a path reported by `ProviderSupport.opaqueReadPaths` (R-VND-13) can read a table
  without a visible join. Check both operands, nested expressions and groups. Built-in arithmetic and `coalesce`
  remain typed when their operands are typed. Only a mapping whose every selectable is a plain column is safe.
  Hibernate's exact alias-and-column templates count as plain (R-VND-13). A formula, any other custom read
  expression or an unknown mapping makes the path opaque. Match a reported path, its ancestors and descendants
  by whole segments.

The key select applies the whole filter before any cleanup. The delete re-applies only independent top-level root
predicates. Omit the entire term containing an opaque read, including an enclosing `or` or `not`. Use `lockKeys()`
to guard against a concurrent change to an owner. Updates keep their existing rule and entity mode loads the
matching entities (R-WRT-17).

For a multi-table bulk delete, a sub-query in a predicate the provider adds again can change its result
during cleanup, even on a delete by key (D-428). After the empty-write shortcut, check class restrictions,
discriminator formulas rendered for this root and id reads (including composite parts) before any flush or SQL.
Normally check enabled filters on the caller's manager at the same time. With `commitEachChunk()`, flush
the caller's manager if it is joined to a transaction, then check filters only on each chunk's own manager
before that chunk issues any SQL.
Refuse with `MQ4022`. A filter refusal inside a chunk is the cause of `ChunkedWriteException` (`MQ2502`) with
the usual committed count and resume key (R-WRT-20). Earlier chunks stay committed.

Refuse unreadable SQL or filter state. Remove the exact Hibernate prefixes `$PlaceHolder$.` and `{@}.`.
A fragment without the word `select` or `table` in any case is safe. If either word occurs anywhere, refuse
when the text contains a backslash, `$`, `#`, `--`, `/*` or `[`, or a single quote opens a literal immediately
after a letter, digit, `_` or `&`. Otherwise skip only single, double and backtick quotes, allowing doubled
delimiters. Refuse a word outside quotes or an unterminated quote.
The message names the root and source (including the filter name) and suggests `throughEntities()` or a mapping
without the sub-query. The rule includes chunking, locked keys and per-chunk commits. It leaves single-table
deletes, entity mode and the existing `deleteReturning` refusals unchanged. A function can hide a table read
that this check cannot detect.

*(D-154)* A treated node in an update's or delete's `where`, or in a returning write's returning model, is `MQ4016`
before this path choice and before any statement, so a key-first and a single-statement write are refused alike on
every vendor (`vendor/40` R-VND-26, AC-VND-20).
With `model-query-hibernate` this includes a Criteria treat in a wrapped update or delete filter, even in a
`SubSelect`'s own `where` (D-326). Both a treat on an implicit association path and a treated root of a
Criteria subquery in the returned predicate count. The restriction follows the filter into probes, key selects
and entity loads. An isolated write predicate that Hibernate cannot inspect is also refused. Plain predicates,
joins and callback subqueries without treats remain eligible. Insert-select source filters remain read filters.

**R-WRT-12** **No accidental full-table writes.** A builder chooses its rows with `where(...)` and `whereKey(s)(...)`,
which combine with `AND`, or with `all()`, which excludes both: `all()` returns a stage with no `where`, and neither
`where` nor `whereKey(s)` returns one with `all()`, so `where(...).all()` does not compile (P-2). If no predicate is
left after skipping empty `Optional`s (`api/12` R-FLT-01), `build()` throws `MQ1601`; `all()` is the only way to write
every row. `whereKeys` with an empty collection affects nothing and runs no SQL; it never counts as "no predicate".
`in(col, List.of())` still renders `FALSE` and affects nothing (`api/12` R-FLT-02); `notIn(col, List.of())` is an
explicit predicate that matches every row and never throws `MQ1601` (D-64). The builders take a root `TableField`;
a join throws `MQ1203`.

**R-WRT-13** **Only what was set is written.** The `SET` clause holds exactly the columns marked in the change set plus
the explicit `set`/`setNull`/`setExpression` calls. "Set to NULL" writes NULL; "not set" writes nothing. A column
assigned twice throws `MQ1602` at `build()`; so does, on the definition's first execution, before any statement, a
to-one and its target's id (`customer` and `customer.id`), which are one foreign key, and any two columns of which one
writes part of the other: a to-one inside an embeddable by both names, a to-one and one component of its target's
composite id (`@EmbeddedId` or `@IdClass`), an embeddable and one of its attributes. Two components or two attributes
are two columns (D-389, D-420). A path below a to-one is `MQ1002` in an update, the attribute a `referencedColumnName`
references included, so that attribute needs no comparison here; a `doUpdate` writes it (R-WRT-34, D-421). Primary-key
columns and the `@Version` attribute are never assignable; a hand-written column naming one throws `MQ1605`, at
`build()` when it is a column of the definition's `@PrimaryKey`, otherwise on the definition's first execution, before
any statement, from the JPA metamodel (D-61). A column the server sets, such as an audit timestamp, stays out of any
update model bound from a request and is assigned with a hand-written `ColumnField` (`api/10` §3); otherwise a client
that sends it turns a normal request into `MQ1602`.
`setExpression` assignments render first, then the others in declaration order, so an expression reading a column that a
plain assignment writes sees the old value on every vendor. An expression reading a column that another `setExpression`
writes is vendor-dependent (MySQL reads the new value, PostgreSQL and H2 the old one) and the Javadoc says so.
`setExpression` is an escape hatch like `Agg.of` (`reference/92` §3).
`setExpression` with a correlated value (`Correlated.sum`, R-COL-31) is `MQ1613`, since it reads the root's
lifted columns (D-153).

**R-WRT-14** **Assigned values are typed and bound.** Values pass through the column's converter and are always bind
parameters, never inlined.

A `java.util.Date` model column or write assignment uses the attribute's stored type on every write, including inside
an embeddable (D-424). After the column's converter runs, at execution, use the `java.sql` type the provider reports.
Where it reports `java.util.Date`, use the type the member's `@Temporal` names, leaving the value unchanged without
one. In the JVM's time zone a `DATE` takes the start of the given day and a `TIME` takes the given time of day on
1970-01-01. A `TIMESTAMP` takes the given instant. A null or a value already of the stored type passes through, so
a supplied `Timestamp` keeps its nanoseconds. Neither the definition nor the caller's row changes.
The provider handles an attribute mapped with a JPA `AttributeConverter<Date, ...>`.

A value assignment to a to-one must cover its whole foreign key (D-434). This includes NULL, insert rows and
constants and conflict assignments. Refuse before SQL with `MQ1004` for a bulk update, `MQ1801` for an insert
and `MQ1804` for a conflict assignment.

- Require at least one rendered part. Without a mapping, skip width and storage checks.
- For each insert target and conflict assignment through a to-one, ask for the destination of the
  rendered path for that use (R-VND-13, D-439). Check each split part, even below a type variable.
  Refuse a reported mismatch before SQL. A read classification or an absent mapping cannot decide
  this check. An unknown destination adds no refusal and can leave a wrong-column write undetected.
  A to-one of the root itself, written whole, keeps its own checks.
  Keep ownership, storage, width, copy and supplied-value checks independent.
  A plain column of an insert-values with no value in any row writes nothing and needs no destination.
- For a to-one past another to-one (`coded.order`), refuse a value only when it certainly does not
  bind: one that is no entity, or whose own mapped class is outside the target's type. An annotated
  `targetEntity`, or else the class declarations, settles a target typed by a variable. Where neither
  names an entity or embeddable, or XML maps the to-one, leave the path to the provider. XML that
  overrides an annotated `targetEntity` below a type variable is not seen (D-439). Leave a proxy
  of a superclass of the target to it too, also for a to-one in an embeddable. Refuse a proxy of any
  other class. In
  an insert-select's `set`, refuse an entity, and an id only where the provider reports no foreign key.
  A `null` and `setNull` follow the destination alone. `setExpression` and `setFromRow` also need a
  single reported key column that holds the target's id (D-439).
- Name the write that does what the mismatched path can have meant: change the attributes a join formula
  reads, write the owning side of an inverse one, update the target entity to change its own attribute,
  change a collection on its owner or in its own table, insert a whole JSON document, or bind the key
  columns (R-ERR-06, D-439).
- For a bulk value by id without a mapping, a reported `JOINS` or `TARGET_JOINED` on an id part
  refuses a non-null value with `MQ1004`. A parent column is allowed. A join alone does not exclude
  `setNull`. An unanswered part can let the write overwrite the row's own key (D-438).
- A reported reference to a non-primary key still excludes a split assignment by id, including
  null, even if the provider leaves every id path unanswered.
  With a mapping, apply the checks below. Keep checking split keys, mapped-superclass
  leaves and nested ids when an individual path is unanswered (R-VND-13, R-WRT-56).
- Count the whole association or its single unsplit id as the reported width, the latter only for a reference
  to the primary key. Count each other part once. Require the exact width for a non-null value. NULL supplies
  every column even when an embedded id several levels down binds as one part.
  Refuse a reported non-local path. Below the first to-one, a part held in a `JOINED`
  parent table qualifies. Follow associations through embedded ids too. For a non-null value, refuse an
  `@IdClass` part referencing a non-id attribute at any depth unless its property accepts the entity itself.
  An entity can supply a local primary key even when reading its single derived id would join for a code
  or `@NotFound`. For the latter, a null id also clears the key when that part references the primary key.
  Refuse an always-joined target even at the end of a part.
- Count the members of a SQL struct or a document like ordinary key columns. R-WRT-57 decides a key of several
  members inside a document, including for NULL. A bulk update also refuses a key sharing any column
  with the row's primary key, including in a secondary table or any table in a `JOINED` hierarchy.
- For several columns referencing other attributes, supply the attributes themselves (R-WRT-55).
  An id alone cannot supply these values.
  Use an entity-typed column inside an embeddable. At the root, use a parameterized native statement.
  Refuse a non-null value when the provider resolves all those columns to one embedded attribute of the
  target, even for a loaded entity. Recommend a parameterized native statement. A null supplies every column
  without reading the target.
  Reject a non-entity before asking the persistence context about it, even under a generic bound.
  Check every such value on each execution before the first statement or chunk, even on a conflict miss.
  Skip this scan for no rows or no such column.

A bulk update setting a to-one by id, at the root or inside embeddables (`place.buyer`), binds
`EntityManager#getReference(target, id)`. No row is loaded for a reference to the primary key. For a single
column referencing another top-level attribute the provider reads that attribute from the target
(`ValueKeyTest.ac_wrt_64_a_single_alternate_column_is_still_read_by_the_provider`).
Inside an embeddable a column typed as the target's entity binds
that entity. Any other type is `MQ1001`, on every write, before any statement (D-422), and a column through a collection
(`lines.sku`) `MQ1002`, since its rows are another table's and the provider writes the root's own column of that name.
So is, on every write, a column the root's metamodel does not have, one that only a subclass declares included. A path
below an embeddable that a type variable declares (`@Embedded S spot`) is left to the provider in an insert, since the
metamodel reports the variable's bound, a bulk update cannot write it, and a `doUpdate` holds it to R-WRT-34 (D-423).
An id that a mapped superclass declares by a type variable (`@Id ID id`) has the type the target's class gives it. A
bulk update refuses with `MQ1004` a to-one whose target the provider always joins (`@SoftDelete`, on Hibernate 7.x
`@SQLRestriction`), whatever its foreign key references and in whichever table it is, which it would render as the
root's id or not at all. Recommend `throughEntities()` only for a writable association with a separate key
(`JoinedTargetWriteTest`, D-422, D-423). For a shared primary key or read-only join recommend a native
statement. Direct inverse writes to the owning side. A formula has no writable column. Apply this advice
to `MQ1004`, `MQ1801` and `MQ1804`. A `setExpression` of
a to-one whose foreign key has several columns is `MQ1609` on an insert's first execution, since an expression is one
value. On a bulk update R-WRT-57 decides, also for a column declared as `Object` and for an `@Any`. A bulk
`setExpression` takes a composite to-one declared as its entity. Declared as its id it is `MQ1001`.
Only basic and embedded attributes skip the question.
A `doUpdate` is subject to R-WRT-34 (D-440). Types are
checked as for queries (INV-3, `api/10` R-COL-08). `setExpression` on a column with a converter throws `MQ1609` at
`build()`, because the expression's path has the entity attribute's type, not the model's; so does the `ExpressionField`
form of R-WRT-53, whose value is the attribute's type too, on an update, a conflict update and an insert alike.

**R-WRT-15** **The persistence context is not left stale.** Once per write, before its first statement, the engine calls
`flush()` when the `EntityManager` is joined to a transaction, so pending entity changes are written first and not
overwritten afterwards; outside one (only possible with `commitEachChunk()`, R-WRT-19) there is nothing it could flush.
After the write's last statement, `clear()` by default (`PersistenceContextMode.CLEAR`), or nothing with `KEEP`. `CLEAR`
detaches every managed entity, not only the root type's, so a later change to any of them is silently not written; the
Javadoc and the user guide say so. With `KEEP` the root's entities stay managed but stale. Flushing a stale versioned
one fails loudly because its version moved (R-WRT-16); with `keepVersion()`, or on a root with no `@Version` attribute,
nothing moved, so the flush silently writes the stale values back over the bulk write, and the Javadoc of `KEEP` says
so. Either way the engine evicts the root entity from the second-level cache with
`EntityManagerFactory#getCache().evict(root)`, which is portable. An entity-mode write keeps the flush before its
first chunk but clears per chunk and skips the eviction (R-WRT-43, R-WRT-45).

**R-WRT-16** **Bulk updates respect optimistic locking.** When the root has a `@Version` attribute, every update renders
`version = version + 1` (or the current timestamp for a timestamp version) unless `keepVersion()` is set.
A row whose version is `NULL` keeps it `NULL`, after a bulk update and a `doUpdate` alike, so optimistic locking does
not see that write: fill the column first (D-420).
`expectVersion(v)` adds `AND version = ?`. It is offered only after `whereKey`, so without one it doesn't compile
(D-60); on a root with no `@Version` attribute, or with a value of the wrong type, or (without `keepVersion()`) with a
`@Version` of a type an update cannot increment, the definition's first execution throws `MQ1606` before any statement
(D-61).
Zero affected rows then throws JPA's `OptimisticLockException`. In entity mode the provider checks and increments the
version, and `keepVersion()` and `expectVersion(v)` are `MQ1610` at `build()` (R-WRT-46).

**R-WRT-17** **Chunked writes write no row twice and terminate.** Keyset over the root id: select the next `n` matching
keys `WHERE <tree> AND pk > :last ORDER BY pk` (a composite id uses the OR-expansion of `vendor/41` §5), write
`WHERE pk IN (…) AND <tree>`, and repeat until a key select returns fewer than `n` keys, counted from the select,
never from the rows the write affected. A key select that repeats a key of the preceding select throws, as
R-PAG-14 does (`MQ2205`). The cursor only moves forward, so an update that leaves rows matching cannot loop.
A delete never re-reads what it removed. A row that matches for the whole call is written exactly once.
An earlier chunk or another transaction can change whether a later row matches. The chunk size is clamped to
the vendor's limits as in R-WRT-08. An unchunked key-first write uses the same selection and cursor checks at
that clamp, but finishes all selects before writing the first run of keys (R-WRT-11, D-427).
An entity-mode write (R-WRT-42) runs the same key select, then loads the
chunk's entities over `pk IN (…) AND <tree>` instead of writing with it; it is always chunked.

Where R-WRT-11 applies, each bulk write re-applies only the root predicates, including with `lockKeys()`,
`commitEachChunk()` or `startAfter`. For multi-table deletes this excludes opaque terms even when they report no
join or sub-query. The key select in each round still tests the whole tree.

For updates and deletes, including key-first and entity mode, a key select with a `RIGHT` or `FULL` join
requires at least one root key column to be non-null in its `WHERE` (D-425). This excludes rows the join adds
without a root before the limit applies. A partly null key still fails with `MQ2201`. With only `INNER` or
`LEFT` joins every matching row reaches key validation.

An insert-select can write a row without a source root (R-WRT-28). Its key select keeps that row, so a
chunked insert-select fails with `MQ2201` when the source id is missing. Skipping it would lose a target row.

## 6. Transactions

**R-WRT-18** A bulk write needs an active transaction, except with `commitEachChunk()` (R-WRT-19). The executor checks
`EntityManager#isJoinedToTransaction` and throws `MQ2501` naming the operation, instead of the provider's
`TransactionRequiredException` at the end.

**R-WRT-19** A chunked write runs every chunk in the caller's transaction by default. `ChunkOptions.commitEachChunk()`
runs each chunk in a new transaction instead, which keeps locks and undo logs short at the cost of atomicity. The
library never starts a transaction itself: it calls the `ChunkTransactions` callback on `ModelQueryConfig`,

```java
public interface ChunkTransactions {
    // open an EntityManager on emf in a new transaction, run the chunk, commit, close, return its result
    <T> T inNewTransaction(EntityManagerFactory emf, Function<EntityManager, T> chunk);

    // throw if this callback cannot serve emf; called before the flush (D-62)
    default void checkServes(EntityManagerFactory emf) {}
}
```

passing the executor's own `EntityManagerFactory`, so one callback serves every datasource. A chunk's key select and its
write both run on the callback's `EntityManager`. `commitEachChunk()` with no callback, or with one that cannot serve
that factory (`checkServes` throws), throws `MQ4004` before any statement runs, the flush included. The Spring starter provides one (`integration/50` R-SPR-11); a
plain-JPA caller writes their own, usually `begin`/`commit` on a resource-local `EntityManager` (INV-8, D-16). The
caller's `EntityManager` is flushed first when it is in a transaction (R-WRT-15); there, the row locks that flush takes
are held until that transaction ends, and a chunk writing one of those rows waits on them until the lock timeout.
`commitEachChunk()` is therefore meant to run outside a transaction, and the Javadoc says so.

**R-WRT-20** A per-chunk write that fails throws `ChunkedWriteException` (`MQ2502`) with the provider's exception as the
cause, even when the first chunk fails. It carries `committedRows()` and `lastCommittedKey()` (empty when nothing
committed), and `inDoubtKeys()`: when the commit of a chunk itself failed, that chunk's outcome is unknown, its rows are
not counted, and this lists its keys; otherwise it is empty. Committed chunks stay committed,
and the message says so, because a caller who assumed atomicity would otherwise misread the table's state (INV-5).
`lastCommittedKey()`, `inDoubtKeys()` and the `startAfter` key use the model key, the type `whereKey` takes
(D-63). `chunked(options, startAfter)`, offered after `where` or `all()`, resumes after `lastCommittedKey()` (D-68). For
a `whereKey` or `whereKeys` write, `lastCommittedKey()` is the last key of the last committed run in the order given,
after deduplication: every key up to and including it, in that order, was written or matched no row (D-73).
Re-running the whole write is safe only when it is
idempotent: `total * 1.1` would apply again to rows already committed. The same holds for resuming after an in-doubt
chunk, which may in fact have committed: a non-idempotent caller checks `inDoubtKeys()` against the table first, and
resumes after the last of them if the chunk did commit. The Javadoc says both.

## 7. Validation

**R-WRT-21** A change set is validated field by field: a field that was set is checked against the Bean Validation
constraints declared on the update model's field; a field that was not set is not checked, so `@NotNull` means "may not
be cleared", not "must be sent". The processor never copies constraint annotations onto the change set (D-15). The
generated class carries one class-level constraint, `@ValidChanges`, whose validator calls
`Validator.validateValue(OrderPatch.class, property, value)` for each set field, so `@Valid @RequestBody
OrderPatchChanges` works with no configuration (`processor/31` R-GEN-23). Each violation is re-reported on its own
property node (`addPropertyNode(property)`), so Spring maps it to a field error. The already-interpolated message is
escaped (`\`, `{`, `}`, `$`) before `buildConstraintViolationWithTemplate`, so a rejected value that appears in a
message is never evaluated as an expression.

*(D-401)* A constraint in validation groups is checked in those groups. `@ValidChanges` is repeatable: the plain
instance, and one with `groups` for each distinct set the constraints declare (`processor/31` R-GEN-23). **Where a
change set carries two or more distinct sets**, an instance with groups reports only the constraints declaring exactly
its set, and the plain one leaves out a constraint whose set holds `Default` and has its own instance, so one call
reports a constraint once. **Where it carries a single set, every violation of its groups is reported.** A hand-written
change set that repeats the annotation names every set. A model whose `@GroupSequence` redefines `Default` reports a
constraint of its sequence twice when `Default` and that constraint's group are both asked for. The field constraints
are checked by the `Validator` given to `ValidChangesValidator.validator(Supplier)` (`integration/50` R-SPR-24), or
else by the default factory's.

**R-WRT-22** `@ValidChanges` and its validator live in `model-query-jpa` behind an optional `jakarta.validation`
dependency (`delivery/61` R-REL-03). The processor emits `@ValidChanges` only when both it and
`jakarta.validation.Constraint` resolve on the model module's compile classpath, so a model module without either
compiles and references neither. The engine itself never validates: `update` writes what it is given.

## 8. Executor surface

```java
public interface ModelQueryExecutor<E> {
    // … the read methods of api/11 §6
    long update(ModelUpdate<E, ?> u);               // rows affected
    long delete(ModelDelete<E, ?> d);               // rows affected
}
```

**R-WRT-23** Both methods return the rows affected, summed over chunks, and are reachable with a plain `EntityManager`
(INV-8).

## 9. Acceptance criteria

| ID | Criterion |
|---|---|
| AC-WRT-01 | A change set writes only its set columns; a column set to NULL writes NULL and an unset one is absent from the `SET` clause (R-WRT-02, R-WRT-13). |
| AC-WRT-02 | A change set bound by Jackson from `{"note": null}` clears `note`; a body without `note` leaves it unchanged (R-WRT-03). |
| AC-WRT-03 | `from(model, columns)` copies NULLs; a non-writable column in `columns` throws `MQ1607` (R-WRT-04). |
| AC-WRT-04 | `set` on a self-referencing join throws `MQ1604`; `set(col, null)` throws `MQ1603`; a column assigned twice throws `MQ1602` (R-WRT-06, R-WRT-13). |
| AC-WRT-05 | An empty change set runs no SQL and returns 0; with `expectVersion` it runs and a stale version throws `OptimisticLockException`; with `keepVersion` as well `build()` throws `MQ1606`. Changing a change set after `set(...)` leaves the built update unchanged (R-WRT-05, R-WRT-07). |
| AC-WRT-06 | `whereKeys` with more keys than the vendor's limits, single and composite, updates every key once; `whereKeys` with no keys runs no SQL; duplicate keys are written once; a `@PrimaryKey` that is not the entity id throws `MQ1608` on first execution, before the flush (R-WRT-08). |
| AC-WRT-07 | For every fixture of the TCK Filters group, including `not` and `or` over a LEFT-joined column whose association is missing, the keys a write affects equal the keys the matching read returns: as one statement on H2 and PostgreSQL, key-first on MySQL, and chunked on all three (R-WRT-10, R-WRT-11, R-WRT-17). |
| AC-WRT-08 | A write with every filter skipped throws `MQ1601`; `all()` writes every row; `where(...).all()` does not compile (R-WRT-12). |
| AC-WRT-09 | Converters apply to assigned values, and a to-one set by id loads no row; `setExpression` on a converted column throws `MQ1609` (R-WRT-14). |
| AC-WRT-10 | Pending entity changes are flushed first inside a transaction, and a `commitEachChunk()` write outside one runs without flushing; the persistence context is cleared by default and kept with `KEEP`; the root's second-level cache entries are evicted (R-WRT-15). |
| AC-WRT-11 | Updates increment the version; `keepVersion` does not; an `expectVersion` mismatch throws `OptimisticLockException`; `expectVersion` on a root with no `@Version` throws `MQ1606` on first execution, before any statement; `expectVersion` without `whereKey` doesn't compile (R-WRT-16, D-60, D-61). |
| AC-WRT-12 | A chunked update that leaves rows matching terminates and touches each row once; a chunked delete crosses the vendor's IN limits, single and composite key (R-WRT-17). |
| AC-WRT-13 | A write with no transaction throws `MQ2501`; a delete blocked by a foreign key surfaces the provider's constraint exception (R-WRT-18). |
| AC-WRT-14 | `commitEachChunk()` with no `ChunkTransactions` throws `MQ4004` and runs no SQL; with a plain-JPA resource-local callback each chunk commits separately (R-WRT-19). |
| AC-WRT-15 | A per-chunk write whose third chunk fails throws `ChunkedWriteException` (`MQ2502`) reporting the first two chunks' rows and last key, and those rows stay written; a first-chunk failure also throws it, with zero rows; `startAfter` resumes after the last key; a failed chunk commit lists that chunk's keys in `inDoubtKeys()` (R-WRT-20). |
| AC-WRT-16 | With `@NotNull` and `@Size` on update-model fields: an unset field passes, a field set to NULL fails, a set field over the size fails; `@Valid @RequestBody` reports each as a field error in the Spring sample; a value containing `${…}` is not evaluated (R-WRT-21). |
| AC-WRT-17 | Without `jakarta.validation` on the classpath, generated change sets compile, carry no `@ValidChanges`, and nothing is validated (R-WRT-22). |
| AC-WRT-18 | On MySQL, a row that stops matching on a root column between the key select and the write is not written; with `lockKeys()` a concurrent change to a matched row waits for the write (R-WRT-11). |
| AC-WRT-19 | `setExpression` reading a column that a plain assignment writes gives the same result on every Tier-1 vendor (R-WRT-13). |
| AC-WRT-20 | On MySQL with `model-query-hibernate`, a write whose `exists(...)` sub-query reads a second entity that shares the root's table runs key-first and writes the rows the read returns; on H2 and PostgreSQL it runs as one statement (R-WRT-11, D-109). |
| AC-WRT-21 | On every Tier-1 vendor, an insert-select writes exactly the rows the equivalent `list` returns, with joined and to-many source columns; chunked over a non-overlapping target it writes each source row once; chunked over an overlapping one, or one whose `tablesOf` is empty, it throws `MQ1806` before the flush (R-WRT-27, R-WRT-28). |
| AC-WRT-22 | Insert-values with an assigned id, a pooled sequence, a converter, a to-one by id and a `set` constant round-trips; `IDENTITY` round-trips with `insert` and throws `MQ1807` with `insertReturningKeys` (R-WRT-26, R-WRT-29, R-WRT-30, R-WRT-33). |
| AC-WRT-23 | `insertReturningKeys` returns keys that read back each row by index; with `commitEachChunk()` it throws `MQ1801` before the flush (R-WRT-33). |
| AC-WRT-24 | Rows per statement never exceed the bind or `VALUES` row limit, the version seed counted (SQL snapshots per vendor); an empty list runs no SQL (R-WRT-29). |
| AC-WRT-25 | `doNothing` skips a conflicting row; `doUpdate` with `setFromRow` and `where` updates only the matching rows and increments `@Version`; MySQL without `anyUniqueKey()` throws `MQ1804`, and with it counts as R-WRT-35 states; `doNothing` where the provider does not render it throws `MQ1804` on first execution; a `where` reading two or more assigned columns, the version increment included unless `keepVersion()`, throws `MQ1804` on every vendor by default, and with `conflictUpdateWhereOnAssignedColumns(true)` updates as the stored row matches where `conflictWhereSeesEarlierAssignments()` is false and throws `MQ1804` where it is true, while one such column runs everywhere; an `Expr.value` in the `where` throws `MQ1804` on first execution (R-WRT-34, R-WRT-35, R-WRT-36). |
| AC-WRT-26 | A `commitEachChunk` insert-values failure reports `committedRows()`, `nextRowIndex()` and `inDoubtRowCount()`; a failed insert-select reports source keys (R-WRT-32). |
| AC-WRT-27 | After any bulk insert the persistence context is cleared by default and kept with `KEEP`, and the root is evicted from the second-level cache (R-WRT-38). |
| AC-WRT-28 | `persist` with `IDENTITY` returns the key, runs `@PrePersist` and leaves the created entity detached, on Hibernate and on a second provider if the TCK has one; with a `CascadeType.ALL` to-one it detaches the caller's managed target, as documented; an unnamed nullable attribute with a database default is written as NULL (R-WRT-39, R-WRT-40). |
| AC-WRT-29 | Insert-select with a pooled sequence or a `JOINED` root throws `MQ1805`; insert-values or `persist` with a `K` that is not the id's type throws `MQ1807`; on first execution, before the flush, a model naming a generated id, lacking an assigned one or writing part of a composite one throws `MQ1802`, and an insert-select `map` between attributes of different types, or a `map` or `where` column off the source root, `MQ1801` (R-WRT-26, R-WRT-27, §10.1). |
| AC-WRT-30 | `ModelQueryRepository.insert`, `insertReturningKeys` and `persist` succeed without an ambient transaction (§10.1, `integration/50`). |
| AC-WRT-31 | A bulk insert on a provider with no insert support throws `MQ4009` and runs no flush; `persist` runs on it (R-WRT-39, `vendor/40`). |
| AC-WRT-32 | `build()` and `ModelPersist.of` check the definition before any statement: a `where` whose every filter is skipped throws `MQ1601`; a column unmapped, mapped twice or with another converter class, a `set` on a model column, a column set twice, a column not on the root, or `lockKeys()` on insert-values throws `MQ1801`; a `null` row throws `MQ1803`; a `null` assigned id `MQ1802`; two rows sharing a conflict-key tuple with no `null` in it `MQ1808`; a conflict column or assignment that R-WRT-34 refuses, or `exists` in the update's `where`, `MQ1804`. Changing a row or the list after `build()` leaves the definition unchanged (R-WRT-27, R-WRT-29, R-WRT-30, R-WRT-32, R-WRT-34, R-WRT-37, INV-9). |
| AC-WRT-33 | The insert stages compile in the documented orders and reject the rest: a source column of another model than the first `map`'s, a join as `insertFrom`'s source, `onConflict` on an insert-select or after `chunked`, keys from an insert-select or a conflict-clause insert, `keepVersion()` after `doNothing()`, a `doUpdate` assigning nothing, a `where` after `onConstraint` or a second one on an arbiter, and `set` or chunking on `persist` do not compile (R-WRT-27, R-WRT-29, R-WRT-33, R-WRT-34, R-WRT-40, R-WRT-52, D-60). |
| AC-WRT-34 | An entity-mode update fires `@PreUpdate`, `@PostUpdate` and a registered Hibernate `PostUpdateEventListener` once per changed row, with the old state, and, for a root with no `UPDATE` assignment, none for an unchanged row; the count is the rows matched. The Hibernate listener test lives in `model-query-hibernate` or the integration tests, not in `model-query-jpa` (INV-7); a row the context held as an uninitialised proxy is written, with its `UPDATE` and `@PreUpdate`, under `CLEAR` and `KEEP`, and so is a bytecode-enhanced entity; under `KEEP`, without a provider's `EntityWriteSupport`, such a proxy is `MQ2503` before the chunk changes (R-WRT-41, R-WRT-42, R-WRT-43, R-WRT-44, R-WRT-45, D-119). |
| AC-WRT-35 | An entity-mode delete fires `@PreRemove` and `PostDeleteEventListener` per row and cascades `REMOVE` and `orphanRemoval` (R-WRT-42, R-WRT-43). |
| AC-WRT-36 | An entity-mode write loads one select per chunk, holds at most one chunk of entities under `CLEAR`, and resumes from `ChunkedWriteException` after an `OptimisticLockException` (R-WRT-42, R-WRT-45, R-WRT-46, R-WRT-47). |
| AC-WRT-37 | `throughEntities()` with `setExpression`, `keepVersion()` or `expectVersion(v)` is `MQ1610` at `build()`, whatever the call order; a delete accepts `throughEntities()` with any option (R-WRT-41, R-WRT-46). |
| AC-WRT-38 | `persist(persist, returning)` returns the generated id, `@PrePersist` values and constructor defaults with one insert and no select; a `returning` query with a `where` (or another R-WRT-48 clause) or an unfillable column is `MQ1809` before any statement (R-WRT-48). |
| AC-WRT-39 | A write assignment is applied by each write in the R-WRT-49 table, skipped where the definition sets the attribute or an embeddable that holds it (not a sibling, nor one nested beside it), called once per execution (again on resume), and overridden by an entity callback under `persist`; an empty update stays a no-op; an assignment on a superclass applies to a subclass root, and a `Timestamp` one is written by insert-select and `doUpdate`; `MQ1611` (including two overlapping kinds for one path, and an assignment on a strict subclass of the root), `MQ1612` (including a supplier returning `null`); `WriteAssignment.of` rejects a `null` argument, a primitive or array entity class and a blank or malformed path (R-WRT-49). |
| AC-WRT-40 | On a `generateInserts` query model, `insert(rows).set(CREATED_AT, now)` on an `@ExcludeFromInserts` field writes the set value on every row (not `MQ1801`: an excluded field's constant is no model column), and an excluded `DEFAULT` column gets its database default through `insert` and the no-arg constructor's value through `persist` (R-PROC-27, D-125). |
| AC-WRT-41 | `ModelUpdate.setExpression(COL, (path, cb) -> cb.sum(path, 1))` on an integer column adds one to exactly the filtered rows on every Tier-1 vendor, and no other row changes (R-WRT-13, R-WRT-14). |
| AC-WRT-42 | `updateReturning` and `deleteReturning` return one model per changed row in the shapes of `vendor/41` §7 on every Tier-1 vendor (H2's `FINAL TABLE`/`OLD TABLE`, PostgreSQL's `RETURNING`), with a chunked write's chunks concatenated and no row twice; a selected column on a table other than the written one, `throughEntities()`, `commitEachChunk()` or a returning query clause R-WRT-48 refuses is `MQ1809`, and MySQL, an unrendered shape, a provider without `ReturningSupport` or a multi-table root is `MQ4011`, all before any statement; `expectVersion` with zero rows still throws `OptimisticLockException`. A plain delete flags soft-deleted rows and cleans collection tables. For either mapping anywhere in the hierarchy, `deleteReturning` is `MQ4011` before the flush or any statement. `updateReturning` changes and returns only live rows, and `insertReturning` remains available (R-WRT-09, R-WRT-50, R-VND-17, D-129, D-371). |
| AC-WRT-43 | `insertReturning` returns one model per row the insert wrote — a plain insert-values, a chunked one concatenating its chunks, and an upsert through `onConflict(...).doUpdate(...)` returning the inserted and the updated rows, not those a `doNothing()` skipped — in the shapes of `vendor/41` §7 (H2's `FINAL TABLE`, PostgreSQL's `RETURNING`), and refuses it with `MQ4011` before any statement on a vendor whose profile has no insert shape, MySQL among them; into a `@SoftDelete` entity it behaves as the plain insert does, so a missing indicator column without a database default is the database's own constraint error, never `MQ4011` (R-WRT-50, R-VND-17, D-129, D-371). |
| AC-WRT-44 | `ConflictUpdate.setExpression(COL, (stored, incoming, cb) -> cb.sum(stored, 1))` increments the stored row's column and renders before the clause's other assignments on every Tier-1 vendor, counted as an assigned column by R-WRT-34's `where` rule, with `MQ1609` for a converted column and `MQ1804` for a key column or one assigned twice (R-WRT-13, R-WRT-51, R-WRT-34). |
| AC-WRT-45 | `onConflict(COL).where(f -> f.ne(COL2, v))` renders the arbiter predicate after the conflict target with its value as a literal, a text holding a backslash as an escape string that matches the index under either `standard_conforming_strings` setting, so on PostgreSQL an upsert updates a row the partial unique index holds and inserts a new one whose key matches only a row outside it; `onConstraint("name")` detects the conflict on a named unique constraint and `doNothing` skips the row conflicting on it; `insertReturning` with an arbiter returns the upserted row; an arbiter with an `Expr.value`, an expression, `exists` or a sub-select, and a blank `onConstraint` name, are `MQ1804` at `build()` and an arbiter whose every filter was skipped is `MQ1601`; H2 and MySQL, whose profile facts are false, throw `MQ1804` on first execution for both, and a translated statement whose conflict target is missing or occurs twice, or a Hibernate line no adapter serves, throws `MQ4011` before execution while a plain upsert still runs (R-WRT-52, R-WRT-34, R-WRT-50, D-128). |
| AC-WRT-46 | On H2 and PostgreSQL, on both Hibernate lines, `setExpression(COL, Expr.nextval("seq"))` writes a distinct value per row: a chunked update's values increase across chunks, a chunked insert-values gives each row its own value with no bind for it, and an insert-select one per source row; `insertReturning` of a counter upsert writing `nextval` as the insert value and `setExpression(N, (s, i, cb) -> cb.sum(s, 1))` on conflict returns the sequence value, then the stored value plus one. `MQ1613` for an expression reading a column or binding a value, `MQ1609` for a converted column, `MQ1610` with `throughEntities()`, `MQ1802` for an insert's id, `MQ1804` in an arbiter, `MQ1809` selected by a returning query, `MQ1509` in a conflict update's `where`; on MySQL `MQ1509` with no statement run (R-WRT-53, R-COL-28). |
| AC-WRT-47 | Two workers, each in its own transaction, run the claim of R-WRT-50 at once: each reads the next two pending rows' keys with `RowLock.exclusive(SKIP_LOCKED)`, an order and a limit, the second passing the first's locked rows over, then claims them by `whereKeys` and reads them back, by `updateReturning` on PostgreSQL and on H2 with Hibernate 7.x, by `update` then `byKeys` on MySQL; the two claims are disjoint, both commit, and an unclaimed row stays pending. The same claim runs through `ModelQueryRepository` (`findAll`, `updateReturning` or `update` then `findAllByKeys`) in one Spring transaction. On H2 with Hibernate 6.6, which drops `SKIP_LOCKED`, the locked read is `MQ4010` before any statement (`vendor/41` §6) (R-WRT-50, R-WRT-08, R-EXE-14, D-131). |
| AC-WRT-48 | `setExpression(COL, Correlated.sum(..))` is `MQ1613` at the call, before any statement (R-WRT-13, D-153). |
| AC-WRT-49 | A `map` between columns that do not store their values alike is `MQ1801` at `build()`, with no statement run: `ORDINAL` against `STRING` both ways, different `@Convert` classes or one against none, different model converters, and `DATE` against `TIMESTAMP`. Each case R-COL-14 lists as unseen builds. On every Tier-1 vendor and both lines, a `map` between two attributes of one `@Convert` class and one between two `STRING` enums copy the stored values and read back equal (R-WRT-27, D-373, D-397). |
| AC-WRT-50 | A change set whose model puts constraints in validation groups reports each violation once in its group and in no other: `Default`, one group, two at once, a group extending `Default` or another group, a `@GroupSequence`, a constraint in two groups, an unset field and a NULL assignment (R-WRT-21, D-401). Tested by `ChangeSetGroupsTest` and `ValidChangesValidatorTest`. |
| AC-WRT-51 | An update, a delete and a key-first write whose `or` holds for every row after a branch bound a value run, in default mode and under inline value handling, and bind only the parameters their statement holds (R-COL-26, D-403). |
| AC-WRT-52 | Two rows of an insert-values with a conflict clause are `MQ1808` when their keys are equal after conversion, differ only in a `BigDecimal`'s scale, or are arrays of one content, a to-one key compared by its converted id; the message names positions, never values; a key that is `null` after conversion is left out, one its converter refuses is `MQ1308`, and the rows keep their own values (R-WRT-37, D-389, D-420). |
| AC-WRT-53 | A to-one and its target's id assigned by one update (`set`, `setNull`, `setExpression`, a change set, entity mode) are `MQ1602`, and by one `doUpdate`, or one of them with the other a key column, `MQ1804`, in either order and before any statement; the same holds for a to-one inside an embeddable, nested or not, for a to-one and a component of its target's `@EmbeddedId` or `@IdClass`, and for an embeddable and its attribute; two to-ones, two parts of an embeddable, two components of one id, and names that share only a text prefix stay distinct; a path past the target's id and a to-one mapped by `referencedColumnName` to another column are AC-WRT-56's; a `doUpdate`'s `where` on the to-one reads the stored row on every vendor when its target's id, or one component of it, is assigned, and is `MQ1804` when two of its components are, by two assignments or by one, whose message names that assignment; an embeddable's attributes assigned one by one under a `where` reading one of them are right on every vendor (R-WRT-13, R-WRT-34, R-WRT-35, D-389, D-420). |
| AC-WRT-54 | A write assignment declared `java.util.Date` writes a `DATE`, a `TIME` and a `TIMESTAMP` attribute through a bulk update, chunked or not, an entity-mode update, insert-values, an insert-select, chunked or not, a `doUpdate` and `persist`, on both Hibernate lines; a row that holds the values is not written again in entity mode; a supplied `Timestamp` keeps its fraction; a `Timestamp` declared on an attribute reported as a `java.sql.Date`, and any other type, stays `MQ1612` (R-WRT-49, D-122, D-389, D-420). |
| AC-WRT-55 | A bulk update and a `doUpdate` leave a `NULL` version `NULL` and increment another row's (R-WRT-16, D-420). |
| AC-WRT-56 | A `doUpdate` assignment (`set`, `setNull`, `setFromRow`, `setExpression`) through a to-one checks each destination. A path the provider reports no key column holds (`parent.status`, `parent.owner`, `owner.name`, and the id below a to-one mapped by `referencedColumnName` to another column, at the root or in an embeddable) is `MQ1002`, and a to-one by its target's id where the foreign key does not hold that id (`referencedColumnName`, `@NotFound`, a `@SoftDelete` target, on Hibernate 7.x only an `@SQLRestriction` target, the inverse side), at the root or in an embeddable, is `MQ1804`, both before any statement; the `MQ1804` names the attribute the foreign key references, which is written, a converted one in its stored form; a to-one in an embeddable assigned as an entity is `MQ1804` where its target is one of the two kinds the provider always joins (`@SoftDelete`, on 7.x `@SQLRestriction`); on Hibernate 6.x a to-one to an `@SQLRestriction` target is written; `setFromRow` of a to-one with a composite key (`@IdClass`, `@EmbeddedId`, a part that is itself such a to-one; at the root or in an embeddable) stores every column of the incoming key, and `setExpression` of one follows AC-WRT-69, while a path to its `@EmbeddedId` takes either; `setFromRow` of a to-one by a composite reference to other columns than the id is `MQ1804`, which `set` and `setNull` write, though under a `where` that reads it they are `MQ1804`; a to-one of one column whose target has a composite id counts as one in that `where`; a to-one that a `TABLE_PER_CLASS` subtype inherits, from a concrete or an abstract base, is written; that attribute and its to-one assigned together, or one of them a key column, are `MQ1804`, and a `where` on the to-one reads the stored row on every vendor when that attribute is assigned; every other to-one, by itself or by its target's id, stays written, and an unanswered destination adds no refusal (R-WRT-34, `vendor/40` R-VND-13, D-421, D-439). |
| AC-WRT-57 | A to-one written by its target's id, a plain id, an `@IdClass`, an `@EmbeddedId` or an id with a to-one part, at the root or inside an embeddable, nested or not, stores that key in the root's own columns, and one inside an embeddable written by its entity stores the attribute its foreign key references: through a bulk update (`set`, a change set, `setNull`, `setExpression` of a single-column key, a sequence included), an update `throughEntities()`, insert-values (a column, a `null` among them, `set`, `setExpression`), an insert-select (`map`, `set` by id), a `doUpdate` (`set`, `setNull`, `setFromRow`, `setExpression` of either row's single-column key, under a `where` that reads it) and `persist`, each reading a composite key's parts by its access type and taking an id declared by a type variable of a mapped superclass, also under inline value handling where the write binds values; a composite key is a conflict key, and its columns are counted one by one against the bind limit. Before any statement: a column through a collection (`needs.buyer`) is `MQ1002` on every path, and changes no row where the root has a column of that name; a type that is neither the id's nor, inside an embeddable, the entity's is `MQ1001` on every path, as an `@EmbeddedId` declared by a type variable is in an insert; an insert's `setExpression` of a to-one with several foreign key columns is `MQ1609`, and a bulk one is `MQ1001` by its id and follows AC-WRT-69 by its entity; a bulk update of a to-one whose target the provider always joins is `MQ1004`, while `throughEntities()` writes it; an insert through a to-one with a reported wrong destination, an insert by an id the foreign key does not hold, an insert-select `set` by entity, a `map` between to-ones by entity whose references disagree under R-WRT-27, and one from a to-one whose target the provider joins, where a source row without one would be lost, are `MQ1801`, both also for a source past to-one and collection joins. A provider that cannot tell follows AC-WRT-69 for copies as one expression (R-WRT-13, R-WRT-14, R-WRT-27, R-WRT-30, R-WRT-34, R-WRT-39, D-422, D-439). |
| AC-WRT-58 | On both Hibernate lines and every Tier-1 vendor, before any statement: a filter of a bulk update or delete, `throughEntities()` or not, or of a `doUpdate`, on a to-one whose target the provider always joins (`@SoftDelete`, on 7.x `@SQLRestriction`), by its id or by its entity, at the root or in an embeddable, is `MQ1004`, whatever the key references (`referencedColumnName`), whichever table holds it (a `@JoinTable`) and inside `or`, `not`, a custom predicate or an `exists` over another entity too, while a basic attribute of the key's column finds the rows whose key is `null` or of a hidden target, and one on a `@NotFound` to-one by its entity runs and finds those; an assignment of such a to-one never writes the root's id: a bulk `set` or `setNull` is `MQ1004` and `throughEntities()` stores the key, a `doUpdate`'s `set`, `setNull` or `setFromRow` is `MQ1804`; `setFromRow` of a to-one in an embeddable by its entity, under a `where`, stores the incoming key where the foreign key holds the target's id and is `MQ1804` elsewhere; a write of a column that the root does not declare, one through a collection of its subclass included, is `MQ1002` on every write and changes no row, while an insert and a `doUpdate` write a basic column of an embeddable that a type variable declares; a `doUpdate` below one, through a to-one with a reported wrong destination or through a collection, of a to-one by another type than its entity, or of one whose target the provider always joins (one typed by a type variable itself too), changes no row, the primary key included, and is `MQ1002` or `MQ1804`, as is every path below a variable that no superclass settles, while such a to-one by its entity, its target's id or a referenced alternate attribute by its path, stores the right key. An insert-select copies every row, a `null` key included, from a to-one that a `JOINED` parent declares, at its root or in an embeddable, and from one that is part of an `@EmbeddedId` or an `@IdClass` id; a `map` of a whole embeddable, a whole `@EmbeddedId` included, is `MQ1801` where a to-one in it, at any depth, has incompatible references under R-WRT-27, as with an `@AssociationOverride` that changes the key on either side, on the attribute, an outer embeddable or the entity's class, as is one between an `@EmbeddedId` and a to-one by that id, from the id to the to-one or, past a join of the to-one, from its target's id to the `@EmbeddedId`, and otherwise copies every row, those of a `@NotFound`, `@SoftDelete` or `@SQLRestriction` to-one included; the filter of a write on a to-one of such an id renders no join (`api/10` R-COL-29, R-WRT-14, R-WRT-27, R-WRT-34, `vendor/40` R-VND-13, D-423, D-439). |
| AC-WRT-59 | On both Hibernate lines and each Tier-1 vendor, in a zone whose offset differs from 1970-01-01, a `java.util.Date` column writes the same `DATE`, `TIME` or `TIMESTAMP` in insert-values rows, insert constants, a `doUpdate`'s `set`, bulk updates, `throughEntities()` and `persist`, including in embeddables and across chunks. A matching entity stays clean. The same value compares as stored for `DATE` and `TIME` in queries, bulk updates and deletes and a `doUpdate`'s `where`, under default and inline handling. Keys, column-valued aggregates and operators without a value type follow R-FLT-08. Callbacks can call `toInstant()` on a member declared as `java.util.Date`. |
| AC-WRT-60 | Updates and deletes (entity mode too) skip rootless `RIGHT` and `FULL` rows. See below. |
| AC-WRT-61 | A multi-table delete removes exactly the chosen owners and their rows (D-427). |
| AC-WRT-62 | Refuse a repeated mapping sub-query before a multi-table bulk delete (D-428). |
| AC-WRT-63 | A bulk update or conflict update copying a to-one as one expression stores every column or is refused with `MQ1609` before the affected bulk statement or `MQ1804` before any conflict statement, after existing expression errors. Change the kind of expression between chunks and check that the first chunk ran before the second was refused. For a reported multi-column to-one assigned whole, only a bulk entity expression into an entity column referencing the primary key with `WHOLE` passes, and a path must name a to-one whose id the updated row holds locally (Hibernate 7.4, R-WRT-57). Check the root embedded-id exception separately. An unreported width adds no refusal. Check `@Any`, generic and nested composite ids, shared keys, `Object` columns and overrides in both directions by stored columns. Check copies by id and split assignments separately. Values and nulls follow AC-WRT-64. Exercise the suggested rewrites (R-WRT-14, R-WRT-34, R-WRT-57, D-433, D-440). |
| AC-WRT-64 | Write every local key column. Refuse zero parts and reported mismatches before SQL (R-WRT-14, R-WRT-30, R-WRT-34, D-434, D-438). |
| AC-WRT-65 | Check every kind and write form. A missing entry skips only its own trait (R-WRT-54, D-435, D-438). |
| AC-WRT-66 | Compare direct and nested keys with native SQL for each state, form and access type (R-WRT-55). |
| AC-WRT-67 | Apply reported facts to value assignments and insert-select copies, checking destinations separately (R-WRT-56, D-438, D-439). |
| AC-WRT-68 | Check each insert and conflict destination independently before SQL (R-WRT-14, R-WRT-30, R-WRT-34, D-439). |
| AC-WRT-69 | Refuse a lost column, a skipped assignment, a repeated key and a key in one member only where the provider reports it (R-WRT-54, R-WRT-57, D-440). |

For AC-WRT-69, run each form on both Hibernate lines with H2, PostgreSQL and MySQL and read the stored
columns over JDBC. Into a `TABLE_PER_CLASS` parent insert the id alone, then named columns, then the id again on one
factory. Skip each of `set`, `setNull`, `setExpression` and an `UPDATE` write assignment on PostgreSQL and run both
rewrites on a hit and a miss. Insert key parts and one member of an embeddable. For abstract roots cover no subclass,
an integer discriminator with its check constraint dropped, `"null"`, `"not null"` and a formula whose
values match and miss. Copy keys of two and three columns, an `@Any`, a key inside a key and an inverse side without a
database constraint. Inside JSON and XML assign a key by its entity, its id and its id path. Refuse every form on 7.4
with its sibling members unchanged and run each rewrite, from a NULL document too. Clear a key in a JSON document
inside a struct and below an embeddable of a document. Check bulk copies of plain, treated and subclass
entities, an entity parameter and a typed null. Read back distinct values for every key part. Include a NULL
source and a second assignment. Check both rows and the count for a local id. Refuse a treat, an alternate
source at the root or in an embeddable, a path through a parent, an explicit join, a join table, `@NotFound`
and an inverse source. Refuse an alternate destination, a type variable,
an embeddable below a to-one, an id path and `fk(path)`. Check the earlier error for an id-typed column. Change
the expression's type on the next execution. For a refused conflict check no SQL, a pending entity still managed
and portability with a sequence id. For a running conflict require one function call per statement. In a document
at each depth assign a path, an id and a `NULL` of either type.

For AC-WRT-68, read back the root id, a same-named scalar and the key by native SQL. Cover generated
and assigned ids, rows, constants, expressions, maps, conflict hits and misses, nulls and row copies.
Check alternate and nested keys, a type variable hiding a missing referenced value, a provider reporting
only destinations and one reporting none. Execute the parameterized replacements.
Past a to-one, with and without a type variable, give a to-one its entity, an id, a `null`, an expression
and a row copy. Only the id is refused, and an insert-select's `set`. Each refusal names its own rewrite,
and the test runs that write: the key path of the id, the target entity, the owning side, the formula's
attributes and the whole document.
Below a type variable given an interface or a superclass, write a path that only the `targetEntity` of the
annotation or of XML resolves. Give a to-one past another and one in an embeddable a proxy of a
superclass, of a sibling and of an unrelated entity. Only the first is stored.

For AC-WRT-67, use a provider that reports only the classification, only the mapping or only the outer
key. On both Hibernate lines read back every stored key column with native SQL for rows, constants,
insert-select, bulk updates and conflict hits and misses, including nulls where applicable. Check split
keys, mapped-superclass leaves and nested ids. The mapped-superclass bulk type mismatch stays `MQ1001`
and leaves the row unchanged. Copy a reference and a whole embeddable with an unanswered source,
including a null key. Check the reverse comparison and known contradictions separately in core.
Check a joined parent column, a joined id part with a null and a non-null bulk value, an XML
override of the reference and an explicit alternate key with no path answers on conflict hit and miss.

For AC-WRT-65, require a complete table. Test a gap followed by an explicit refusal. A concrete
`TABLE_PER_CLASS` parent is refused only where AC-WRT-69 reports a lost column and otherwise stores every value.
On Hibernate 6.6 and 7.4 with H2, PostgreSQL and MySQL,
check insert-values, `insertReturningKeys`, plain and chunked insert-select and both conflict actions
with a missing and an existing row. For a concrete `TABLE_PER_CLASS` parent and middle class with
subclasses on 7.4 with H2 and MySQL, a `JOINED` root and leaf and a root with a secondary table,
expect `MQ1805`, no flush, no statement and unchanged rows.
Check all these forms on the concrete single-table leaf against
native SQL. Check `persist` of parent and leaf, bulk and entity updates and deletes of the parent
including subclass rows, and an ordinary `SINGLE_TABLE` hierarchy the same way.
For abstract `SINGLE_TABLE`, `JOINED` and `TABLE_PER_CLASS` roots, check the same refusals plus
`persist`, with no flush, no statement and unchanged rows. Check the concrete subclass rewrite
and both routes for updating and deleting through the abstract root against native SQL. Check a
to-one join table and that root refusals precede id, overlap, conflict and to-one diagnostics.
Read every table after persisting roots with a secondary or to-one join table. Check the `doUpdate`
rewrite on a concrete subclass for a missing and an existing row.

For AC-WRT-64, on both lines check the SQL and native keys for ordinary and generic ids, overrides,
parts in parent tables, shared columns in primary and secondary tables, aggregates and alternate keys.
Check alternate keys resolved to one embeddable, split across attributes and exposed through read-only views.
Exercise ids, entities, proxies and nulls, hits and misses, a code two levels deep, the reported width in a
predicate and the recommended rewrites. A bad last row
must leave every row untouched even with chunks. Reuse a definition across persistence contexts.
Check that values run both without a provider and for a direct to-one without a count.
Compare fixture refusals with the expected list.

For AC-WRT-60, plain and chunked updates and deletes affect the same roots. A partial key raises `MQ2201`.
A plain insert-select writes the rootless row when the joined columns supply its values. A chunked insert-select
raises `MQ2201` for the missing source id to prevent silent loss of that row (R-WRT-17, R-WRT-28).

For AC-WRT-62, on both Hibernate lines and all Tier-1 vendors, verify that a mapping refusal means
`MQ4022`, no statement or flush and unchanged owner and collection rows. Exercise inherited restrictions,
discriminator formulas, session filters, id reads and chunk options on H2. Compare entity mode with the
listed owners and check the SQL of unaffected deletes against the provider. For per-chunk commits,
vary the filters on the caller and on successive chunk managers. Check the cause and resume information,
and that the refused round issued no SQL. The dry run reports `REFUSED` with `MQ4022` for both a mapping
refusal and an auto-enabled filter on a chunk's manager.

For AC-WRT-61, on both Hibernate lines and all Tier-1 vendors, compare the count, surviving owners and rows of
every collection with native SQL run before the delete. Cover element and join tables, both many-to-many sides,
a child-side join table, embedded collections (including a generic component), inheritance and composite keys.
Check subclass and secondary rows, including a `TABLE_PER_CLASS` hierarchy. Exercise mixed, nested and opaque
predicates, keyed and chunked deletes, locks, separate commits and resume. Cover inherited and embedded formulas,
join formulas, transformed reads, whole components, operators, either comparison operand, expressions,
groups and sub-selects. On H2 exercise an `Expr.function(...)` that counts the owner's collection rows.
A plain non-id predicate keeps the direct delete SQL and remains on a chunked or key-first delete.
Entity mode and updates still work.
Returning a delete on an unsupported root fails with `MQ4011` before SQL. Without another key-first rule, a plain
root column on a joined or secondary-table root, a sub-query on a single-table root and foreign-key collections
alone keep their SQL. Sweep and replay show the key select and the write on placeholder keys (R-INS-12).

On H2 with a four-key clamp, pair owners across runs by equal scores. An unchunked key-first delete or update,
with or without `whereKeys`, affects every owner with a peer in the initial native SQL result. With `chunked`,
a subsequent select sees the first chunk's changes (R-WRT-11, R-WRT-17). Split case variants of one key across
runs on a case-insensitive column. Check the count, a relative assignment and the version increment with native
SQL. Repeat the count and relative assignment check with a binary id and a composite id with a binary part.
Check `expectVersion` separately with `whereKey` (R-WRT-16).

## 10. Inserts

Added by RFC 0004 (D-116); the API shape is D-117. Three ways to write new rows, all from models, so the caller never
handles the entity: insert-select (§10.3) and insert-values (§10.4), which are bulk writes, and `persist` (§10.6),
which is an entity write. Every type and method here is `@Incubating` (D-85).

### 10.1 Scope and types

**R-WRT-24** A bulk insert writes either the rows a filter over a source model matches (insert-select) or rows given as
insert-model instances (insert-values), as one provider insert statement or a chunked series of them. It loads no
entity and runs no lifecycle callback, cascade, Bean Validation or Envers audit (R-WRT-01). Every bulk `insert`
Javadoc says so, and says that `persist` (§10.6) is the method that runs them.

The definitions are immutable (INV-9). `ModelInsert<E, M>` is a sealed class permitting only `ValuesInsert`; an
insert-select, and an insert-values with a conflict clause, build to it. An insert-values without a conflict clause
builds to the final `ValuesInsert<E, K, M>`, and `persist` takes the final `ModelPersist<E, K, M>` (type parameters
in `ModelQuery`'s order). `E` is the written root, `K` its id type, `M` the insert model; an insert-select's source is
unconstrained. The executor offers, beside `update` and `delete`:

```java
long insert(ModelInsert<E, ?> i);                              // rows affected (R-WRT-35)
<K> List<K> insertReturningKeys(ValuesInsert<E, K, ?> i);      // generated keys, in row order (R-WRT-33)
<K> K persist(ModelPersist<E, K, ?> p);                        // the created row's key (R-WRT-39)
```

so keys from an insert-select or a conflict-clause insert, and `set`, a conflict clause or chunking on `persist`, do
not compile (P-2). `ModelQueryRepository` gains the same three (`integration/50`).

`K` is fixed by the generated `insert(rows)` and `persist(row)` from the root's id as the processor sees it (the boxed
`@Id`, the `@EmbeddedId`, the `@IdClass`, or a `@MappedSuperclass` type variable resolved on the root), which passes
`Class<K>` into the definition. A composite `K` is the `@IdClass` or the embeddable, what
`PersistenceUnitUtil#getIdentifier` returns. On the definition's first execution (D-61) `K` must equal the boxed Java
type of `IdentifiableType#getIdType()`, else `MQ1807` naming `orm.xml`, which the processor cannot see; with no id
visible to the processor `K` is `Object`, which passes, and it warns `MQ3504` (`processor/32`). Where the metamodel
reports no id type, as Hibernate 6 does for an `@IdClass`, nothing is compared. A per-call `Class<K>` is not offered:
a wrong class would compile (D-117).

### 10.2 Insert models and `InsertColumns`

**R-WRT-25** Every component of an insert model (`@InsertModel`, `processor/30` R-PROC-23) is a column of every row it
writes, and `null` writes NULL. A column the database or the server fills (a default, an audit timestamp) stays out of
the model; a server value goes in with `set(column, value)`, one bind per row. One column list per definition is what
lets rows share a statement (R-WRT-29). An attribute the model does not name takes the database default under
`insert`, but under `persist` it is written as the no-arg constructor leaves it (R-WRT-39): the same model can write
different rows through the two.

`InsertColumns<M, E>` is the column list, the type of the generated `INSERT_COLUMNS` and the processor-free entry point
(INV-8): `InsertColumns.of(root)` takes the root `TableField<E, E>`, and each `<C> add(ColumnField<M, E, C>,
Function<? super M, ? extends C>)` (or `addKey`, for a column of the model's `@PrimaryKey`) appends one column, in
declaration order, with the function that reads its value from a row. Each call returns a new immutable list. A column
added twice, or not on the root (a self-referencing join), throws `MQ1801`. The definitions start from it:
`ModelInsert.select(columns, sourceRoot)`, `ValuesInsert.builder(columns, keyType, rows)` and
`ModelPersist.of(columns, keyType, row)`; the generated `insertFrom`, `insert` and `persist` call them.

**R-WRT-26** The id. When the root's `@Id` has a generator, the model leaves it out; when it has none, the model names
it with `@PrimaryKey`, and a row with a `null` id throws `MQ1802` at `build()`. Naming a generated id is `MQ1802` too:
H2, PostgreSQL and Oracle accept an explicit `IDENTITY` value without advancing the identity, so a later generated key
collides. The processor checks what the annotations show (`MQ3501`); the generator itself is reported by the provider
(`vendor/40` R-VND-14) on the definition's first execution (D-61), since the JPA metamodel does not expose it. A root
`@Version` is never in the model; the provider writes its seed value, one bind per row.

Supported generators are an allowlist, checked on first execution against the generator the provider reports; any
other generator, or an unsupported root, throws `MQ1805` naming the generator class or the mapping:

- **Insert-values:** assigned, `IDENTITY`, a sequence (`SequenceStyleGenerator` with any optimizer, MySQL's
  table-backed sequence included), a table generator and UUID. For all but `IDENTITY` and assigned the engine draws the
  keys from the provider's generator before the statement and writes them as values (Hibernate accepts an explicit id
  and then skips its own generator), so the keys are known (R-WRT-33).
- **Insert-select:** assigned (mapped from the source), `IDENTITY`, and a sequence over a physical sequence with
  increment 1. Rows of a select cannot be pre-generated: a pooled sequence runs a statement per row (except one CTE on
  PostgreSQL), Hibernate rejects a table or UUID generator, and any sequence on MySQL writes wrong keys on 6.6.
- **Either:** a composite id with generated parts and `@MapsId` in either form (D-116) are `MQ1805`, as is a
  subclass of `SequenceStyleGenerator`. An insert-select reads the sequence inside the statement, so
  the subclass's own key code would never run (D-117). R-WRT-54 first refuses an abstract target, a
  target written through several tables or an insert that would lose a column with `MQ1805` on each execution.

### 10.3 Insert-select

```java
long archived = executor.insert(QOrderArchiveRow.insertFrom(QOrderView.ROOT)
        .map(QOrderArchiveRow.ORDER_ID, QOrderView.ID)              // the first map fixes the source model
        .map(QOrderArchiveRow.STATUS, QOrderView.STATUS)
        .map(QOrderArchiveRow.TOTAL, QOrderView.TOTAL)
        .map(QOrderArchiveRow.CUSTOMER_ID, QOrderView.CUSTOMER_ID)
        .set(ARCHIVED_AT, now)
        .where(f -> f.eq(QOrderView.STATUS, OrderStatus.CLOSED).lt(QOrderView.CLOSED_AT, cutoff))
        .chunked(ChunkOptions.size(5_000))
        .build());
```

**R-WRT-27** `<S> insertFrom(TableField<S, S> sourceRoot)` takes the source query model's root, so a join `TableField`
does not compile (a self-referencing join of the root's type throws `MQ1203`). Stages follow D-60: `<Q, C> map(
ColumnField<M, E, C> target, ColumnField<Q, ?, C> source)`, whose first call fixes the source model `Q`, so a source
column of another model, an aggregate or a grouped source does not compile (P-2); then more `map`s and
`set(ColumnField<?, E, C>, C)`; then `where(UnaryOperator<Filters<Q>>)` or `all()` (R-WRT-12, `MQ1601`); then the
options `chunked(...)` and `persistenceContext(...)`, and `build()`. There is no conflict clause (D-116), no
`keepVersion` and no `startAfter`: a resumed copy narrows the `where` on the source key. No converter runs inside the
statement (the database copies stored values), so `build()` requires both columns of a `map` to store their values alike
(`api/10` R-COL-14), and the first execution (D-61) requires equal entity attribute types. Either failure is `MQ1801`,
as is, at `build()`, a column of `columns` not mapped, a column mapped twice or not in `columns`, a `set` on a column
the model has, a column set twice, or a `set` column not on the root. On first execution so is a `set` of a to-one by
its entity, which no select can hold as one value: set it by its target's id (D-422). So is a `map` between to-ones,
both typed as their entity, whose keys fail the following checks. The database copies the stored key even if
it identifies a different row on the other side (D-422, D-438).

Ignore `UNKNOWN` answers in each set of id paths. With neither side answered the reference check passes.
Otherwise require the same target type. Matching explicit `referencedColumnName`s suffice, compared
exactly in any order on the attribute's own `@JoinColumn`s without an `@AssociationOverride`, `@JoinTable`,
formula or `@PropertyRef`. Otherwise, with one side unanswered, refuse two different explicit column lists
or a reported `TARGET_JOINED`. With both sides answered require both to hold the id (`LOCAL_COLUMN` or
`PARENT_COLUMN`, R-VND-13).

Say that the keys identify different attributes only where one holds the id and the other names
a different reference. Otherwise name the join reported for the id or the conflicting
column names. For `TARGET_JOINED`, the provider always joins the target of the association
or one inside its key. Advise a parameterized native insert-select that copies every foreign key
column directly from the source row. For other reference failures, advise a LEFT join of the
source association only when the provider identifies a single basic attribute that the target
key references. Name its path and map its value from the joined row. Otherwise give the same
native insert-select advice.

For a whole embeddable apply this check to each nested to-one. Also accept the same path on the same
entity, or the same embedded mapping without an override on either path unless one side reports it
holds the id and the other reports it does not (D-423). A `map` of an `@EmbeddedId` to a to-one by that id
is one of an embeddable: the to-one's side is the id of its target. The other way round the id is read past a join of
the to-one (`a.id`), since reading a to-one as its target's `@EmbeddedId` is `MQ1001` (`api/10` R-COL-08). `MQ1801` too
is a `map` from a to-one by its entity whose target the provider joins to read it (`@NotFound`, the inverse side of a
one-to-one, a target it always joins), at any depth of embeddables or past a join, since a source row whose key is
`null` or of no target would not be written: map a basic attribute of the foreign key's own column, where the source has
one (D-422). An embeddable that holds such a to-one is read with no join, so a `map` of it writes every source row
(D-423). Both hold past any number of to-one and collection joins, an element collection of embeddables included. A
source column may be joined: the select is built with the same `JoinContext` as the read path.

**R-WRT-28** **An insert-select writes exactly the rows the equivalent read returns** (D-17), duplicates from a to-many
join included: seeding child rows from a parent's matches is that multiplication. `chunked(...)` pages key-first over
the distinct source-root ids with R-WRT-17's guarantees, so each source row is read once. When the target overlaps
the source root or an entity the select joins (the same entity, the same hierarchy, or intersecting `tablesOf`,
R-VND-13), `chunked` throws `MQ1806` on first execution, before the flush: rows a chunk writes could match the next
chunk's key select or change what its joins return, and the engine only gets a count back. A source or target whose
`tablesOf` is empty fails closed with `MQ1806` as well, since rows written with generated ids above the cursor would
otherwise be re-read silently (INV-5). A join through a link or collection table (`@ManyToMany`, `@ElementCollection`, or an `@OneToMany` not shown by
`mappedBy` or a join column to be a foreign key on its target) is not checked for overlap, since `tablesOf` names
entity tables only; `chunked` fails closed with `MQ1806` on it (M10 gate). A foreign-key `@OneToMany` and a to-one join
are named by their entity's table, so they stay allowed. The unchunked statement
stays allowed, since the database reads the whole select before it inserts. A guard against rows already in the target is a correlated `notExists` filter over the
target (R-FLT-17): portable, not atomic. A sub-query is not part of the select's FROM, so such a guard does not make
`chunked` throw `MQ1806`. Chunked, it gives the same rows as the unchunked statement only when it is correlated on a
value unique among the source rows, such as the source id, whose rows a chunk takes together; correlated on a value
several source rows share, a later chunk skips rows an earlier chunk inserted, which a single statement would not.

### 10.4 Insert-values

```java
long n = executor.insert(QNewOrder.insert(rows)          // List<NewOrder>, read once at build() (INV-9)
        .set(CREATED_AT, now)
        .chunked(ChunkOptions.size(500))
        .build());

List<Long> ids = executor.insertReturningKeys(QNewOrder.insert(rows).build());   // ids.get(i) is rows.get(i)'s
```

**R-WRT-29** `insert(rows)` writes every row in list order, as multi-row `VALUES` statements. Every row of a chunk goes
in one statement on every built-in vendor (D-116). Rows per statement are the largest count whose statement stays
within the vendor's bind-parameter limit, counted from the parameters one row takes (columns, `set` constants, the
binds the provider adds per row such as the version seed, and a conflict clause's binds as an upper bound, as D-80
counts; a `setExpression` value of R-WRT-53 binds nothing and counts 0), and within `VendorProfile.maxValuesRows()`,
capped by the `chunked` size when given. `maxValuesRows()`
defaults to 1,000 and the built-in profiles raise it (`vendor/40`). An empty list runs no SQL and returns 0 (or an
empty list). Stages follow D-60: `insert(rows)` returns `ValuesInsert.Rows`, which offers `set` (a `null` value is
`MQ1603`; there is no `setNull`, since a model column writes NULL), `onConflict` (§10.5), `chunked`,
`persistenceContext` and `build()`; after `chunked` or `persistenceContext` the stage is `ValuesInsert.Options`, where
`onConflict` is gone. A `set` on a column the model has, a column set twice, or a `set` column not on the root throws
`MQ1801` at `build()`.

**R-WRT-30** Insert-values rows, `set` constants (including an insert-select's) and a `doUpdate`'s `set` follow
R-WRT-14 for conversion, the stored type of a `java.util.Date`, binding and the complete key check.
Apply R-WRT-56 to partial answers for rows and constants, including conflict hits and misses.
Apply R-WRT-55 to the values before the first chunk.
Apply the R-WRT-14 destination check to each insert path, including an insert-select target, an
expression and an insert with either conflict action. A mismatch is `MQ1801`. For example, when
`coded.order` references the customer's code, `coded.order.code` writes its slot and
`coded.order.id` can write the root id instead (D-439).
For rows and constants, count key members inside a SQL struct and refuse composite keys inside documents.
Check insert values even when the conflict action would copy a column or skip the row.

A `setExpression` value (R-WRT-53) is
SQL the provider renders, which binds nothing. A to-one column binds its target's id
to the target's id attribute (`customer.id`), as an insert-select copies it (R-WRT-27), so no reference is loaded or
created; so does one inside embeddables, unless its column is typed as the target's entity, which binds that entity's
key. A composite id (`@IdClass` or `@EmbeddedId`, a part that is itself such a to-one's id included) is split into its
attributes where the renderer exposes them, one bind per part. A `null` key clears every column, including
when an `@EmbeddedId` is bound whole. Each part
is read by the key's access type, a field or a getter, as the provider reads it, so every write stores one key. An
`@EmbeddedId` declared by a type variable of a mapped superclass, whose attributes the provider does not report, is
`MQ1001`. A to-one by an id its foreign key does not hold (`referencedColumnName` of another column, `@NotFound`, a
target the provider always joins), and one by its entity where the provider joins the target (the last two), is `MQ1801`
on first execution, before any statement; the message names the path that works where there is one (`place.agent.code`)
(D-422). `build()` reads each row once, through `InsertColumns`, into an immutable array of its column values, and never
reads the model instance again; the copy is shallow, so a mutable value inside a row is the caller's (INV-9). A `null`
row therefore throws `MQ1803` at `build()`, as do `MQ1802` (R-WRT-26) and `MQ1808` (R-WRT-37).

**R-WRT-31** The library does not validate rows (R-WRT-24). Because every field of an insert-model row is present, a
plain `@Valid List<NewOrder>` on the caller's method checks them with the model's own constraints, `@NotNull`
included. D-15's field-by-field rule is for change sets and does not apply.

**R-WRT-32** By default the statements run in the caller's transaction (R-WRT-18). `ChunkOptions.commitEachChunk()`
commits each statement (R-WRT-19); `lockKeys()` on insert-values throws `MQ1801` at `build()`, since no key is
selected. A failed chunk throws `ChunkedWriteException` (`MQ2502`, R-WRT-20). For insert-select it carries source keys:
`lastCommittedKey()` and `inDoubtKeys()` hold source-root ids, a composite id as the list of its component values
ordered by attribute name. For insert-values it carries `OptionalInt nextRowIndex()`, the first row not committed, and
`int inDoubtRowCount()`, the rows of the chunk whose commit failed, contiguous from `nextRowIndex` (0 when the chunk
rolled back); `nextRowIndex()` is empty and `inDoubtRowCount()` 0 for every other write. `committedRows()` stays the
rows affected (R-WRT-35), which with a conflict clause is not the rows processed. Resume with
`rows.subList(nextRowIndex, size)`, after checking the in-doubt rows against the table.

**R-WRT-33** `insertReturningKeys(insert)` returns the generated keys in row order. It takes a `ValuesInsert`, so a
definition with a conflict clause or an insert-select does not compile: a skipped row would leave a key with no row.
The keys come from R-WRT-26's pre-generation: `IDENTITY` and an assigned id throw `MQ1807` on first execution, the
message pointing to `persist` (§10.6) and to the rows themselves respectively. With `commitEachChunk()` it throws
`MQ1801` at that call, before the flush, since a failure would lose the committed rows' keys; `build()` cannot know
which method the definition is given to. A `K` that is not the id's type is `MQ1807` (§10.1).

### 10.5 Conflict clauses: the conditional insert

```java
executor.insert(QNewOrder.insert(rows).onConflict(QNewOrder.EXTERNAL_REF).doNothing().build());

executor.insert(QNewOrder.insert(rows)
        .onConflict(QNewOrder.EXTERNAL_REF)
        .doUpdate(u -> u.setFromRow(QNewOrder.STATUS, QNewOrder.TOTAL)   // = the incoming row's values
                        .set(UPDATED_AT, now)
                        .where(f -> f.ne(QNewOrder.STATUS, OrderStatus.CLOSED)))
        .build());
```

**R-WRT-34** A conflict clause is offered on insert-values only (D-116: Hibernate cannot render one on an insert-select,
which guards with `notExists`, R-WRT-28). `onConflict(ColumnField<M, E, ?> first, ColumnField<M, E, ?>... rest)` names
the unique key the conflict is detected on; zero columns does not compile, and a column named twice or not in the
model's `InsertColumns` throws `MQ1804` at `build()`. The columns must be exactly the root's id, its natural id, or a
declared unique constraint, checked on first execution (`MQ1804`) from the mapping: `@Id`, `@NaturalId`, `@Column(unique
= true)`, `@JoinColumn(unique = true)` and `@Table(uniqueConstraints)` on the entity or a superclass entity, the
constraint's columns matched to the attributes' columns. A unique index that exists only in a migration, or only in
`orm.xml`, is not seen and is rejected; the Javadoc says to declare it in the mapping. The check stays because on a
`MERGE` vendor a non-unique match updates several rows. The key is trusted from the mapping: the database must enforce
it, since `MERGE` vendors (H2, Oracle, SQL Server) and MySQL with `anyUniqueKey()` do not detect a key the schema
does not enforce, and would update every matching row or insert duplicates.

`onConflict` returns `KeyedConflict`, a `Conflict` adding one `where(UnaryOperator<Filters<M>>)` that returns the bare
`Conflict` (R-WRT-52); `onConstraint(String)` returns `Conflict` directly, its stage taking no `where`. `Conflict`
offers only `doNothing()`, which returns `ConflictOptions`, and
`doUpdate(Function<ConflictUpdate<E, M>, ConflictUpdate.Action<E, M>>)`, which returns `Upserting`; so a clause without
an action does not compile. `ConflictUpdate` offers `setFromRow(first, rest...)` (the incoming row's value), `set`
(`null` is `MQ1603`), `setNull` and `setExpression(column, ConflictExpression)`, which writes what the expression
computes from the stored row's path, the incoming row's path and the `CriteriaBuilder` and renders before the other
assignments (R-WRT-13, R-WRT-51); each returns `Assigned`, an `Action` offering more assignments and one
`where(UnaryOperator<Filters<M>>)` that returns a bare `Action`; so an update assigning nothing does not compile. The `where` renders inside the provider's insert, so it takes no `Expr.value` (R-COL-26), which no
executor could bind there: that is `MQ1804` on first execution, as is a value-form `op` (`api/12` R-FLT-20), whose
value is such a parameter, naming the operator; a field-form `op`, `Expr.constant` and plain values work.
`ConflictOptions` offers `anyUniqueKey()` (R-WRT-36), `chunked`, `persistenceContext` and `build()`, which returns a
`ModelInsert`; `Upserting` adds `keepVersion()`. The assignments follow R-WRT-13: a key column (the conflict columns or
the model's `@PrimaryKey`), a column assigned twice or a column not on the root is `MQ1804` at `build()`, as is a
`setFromRow` column not in the model's `InsertColumns`; an id or `@Version` attribute is `MQ1804` on first execution,
and so are a to-one and its target's id (`customer` and `customer.id`), one foreign key, and the other pairs of
R-WRT-13 that share a column, when both are assigned or when one is a key column and the other is assigned (D-389,
D-420).

Check each rendered assignment through a to-one, including `setNull`, `setExpression` and
`setFromRow`, using the conflict destination independently of the insert (R-WRT-14, D-439).
- A reported wrong slot, root column or target column is `MQ1002` before any statement. Keep
  `MQ1804` for a joined entity part of a local key. An unanswered destination adds no refusal.
  Bind all key columns in a parameterized native update when the assignment cannot reach them.
- A to-one assigned by its target's id is `MQ1804` where the provider answers that no foreign key column holds that
  id: a `referencedColumnName` of another column, a `@NotFound` action, a `@SoftDelete` target, on Hibernate 7 an
  `@SQLRestriction` target (Hibernate 6 writes its key, `AssociationPathWriteTest`) or the inverse side.
  It is by its id unless the column's type is
  the target's, inside an embeddable too (`place.agent` as a `Long`). The message names the attribute the foreign key
  references, if there is one: assign that one (`place.agent.code`). An inverse side assigned as an entity is `MQ1804`
  too, and so is a to-one whose target the provider always joins, a `@SoftDelete` one and on Hibernate 7 an
  `@SQLRestriction` one; any other to-one inside an embeddable assigned as an entity is written.
- A to-one whose foreign key has several columns, assigned from the row as an entity (`setFromRow`), is written by its
  target's id attributes, one assignment each. This avoids repeating the first column (D-421). R-WRT-57 decides
  a `setExpression`, also below a type variable. By the target's
  `@EmbeddedId` (`part.id`, or `part` by its id's type) both are written, as an embeddable is. A foreign key of several
  columns that reference other attributes than the id has no such paths, so `setFromRow` is `MQ1804` too; `set` and
  `setNull` follow R-WRT-14 and R-WRT-56. Inside an embeddable supply a complete target (R-WRT-55).
  For a non-null value at the root or when all alternate columns resolve to one target embeddable,
  use a parameterized native update.
  On both hits and misses, check values inside a SQL struct by member count. R-WRT-57 decides composite keys in
  documents.
- After the assignment checks, including expression errors anywhere in the list, apply R-WRT-57 to a `setFromRow` or
  `setExpression` assigning the to-one itself as one expression. Only basic and embedded attributes
  skip it, so it also covers an `@Any`. A key inside a document is asked by its id path too. A separate
  id attribute of one column is `WHOLE` (D-440).
- Under a `where`, `setFromRow` of a to-one inside an embeddable, typed as its entity, is written by its target's id
  attributes where the provider answers `LOCAL_COLUMN` for them, and is `MQ1804` for any other foreign key, on every
  vendor: MySQL has no form for the entity in the `CASE` that carries the condition. `set` and `setNull` write it, as
  does `setFromRow` without a `where` (D-423).
- Below an embeddable that a type variable declares (`@Embedded S spot`), the embeddable is the one that the superclass
  declarations give the variable (`Shelf extends Placed<Spot>`), at any depth. Its basic attributes, its to-ones by
  their entity, a `null` and referenced paths such as `spot.owner.id` and `spot.byCode.code` are written.
  A collection is `MQ1002`. A value of a to-one by its id is
  `MQ1804`, as are a to-one whose target the provider always joins, the inverse side, and one with several foreign key
  columns, or under a `where`, from the row. Where no superclass settles the variable (`@Embedded T item` in a generic
  embeddable `Box<T>`), every path below it is `MQ1002` (D-423).
- A to-one that is itself typed by a variable (`@ManyToOne P parent`) is written by its entity and by its target's id
  (`parent.id`), at the root and in embeddables. Other paths follow the same destination rule (D-439).
  These value rules of a variable's own to-one end at it. A path that crosses it (`line.order` with
  `T line`, `spot.lp.order`) takes the entity, an id by `setExpression`, and `setFromRow` with or
  without a `where`, as the same path without a variable does.
- A to-one and the attribute its foreign key references (`byCode` and `byCode.code`) are one column to the checks
  above and to the `where` rules below.

A `setExpression` column with a converter is `MQ1609` at `build()`, since its path has the entity attribute's type, not
the model's.
The `where` filters the stored row on root columns only: the conflict action has no join context, so a joined column,
`exists` or a sub-select is `MQ1804` at `build()`. If every filter in it is skipped, the update applies to every
conflicting row (not `MQ1601`). A `where` that reads two or more of the columns the update assigns, a to-one and its
target's id counted as one column, the version increment counted unless `keepVersion()`, and an assignment of several
columns (a to-one whose foreign key has several, an embeddable) counted as each of them where the `where` reads any, is
`MQ1804` on execution, before any statement, on every vendor, unless the executor is configured with
`ModelQueryConfig.conflictUpdateWhereOnAssignedColumns(true)`
(`modelquery.bulk-write.conflict-update-where-on-assigned-columns`, default false); with it, it is still `MQ1804` where
the profile's `conflictWhereSeesEarlierAssignments()` is true (`vendor/40` R-VND-14), since there the `where` would
filter on the values the earlier assignments wrote (R-WRT-35). For one assignment of several columns the message names
it and says to assign its columns one by one, or only to filter on another column where no path reaches them. The check
runs on each execution, after the first-execution checks, because the option is the executor's; so does R-WRT-36's,
because the profile is. Count a to-one by the provider's reported width where available, including overrides
and generic targets. This affects only the predicate check. Bind counts still follow the rendered parts.
A `where` reading at most one assigned column runs on every vendor. A root `@Version` is
incremented unless `keepVersion()`; `MQ1606` applies to a version type it cannot increment. `onConstraint(String)` names
a unique constraint or index instead of columns, so a partial or expression index no column set names can be targeted;
its stage has no `where`, so `onConstraint(...).where(...)` does not compile, and a blank name is `MQ1804` at `build()`.
Its columns are unknown to the engine, so only the model's `@PrimaryKey` is checked by R-WRT-34's key-column rule, not
the mapping's declared keys; the database checks the name. `doNothing()` throws `MQ1804` on first execution where the
provider reports that it does not render it for the dialect (Hibernate 6 on a `MERGE` vendor writes a plain insert,
`InsertConflictTest.ac_wrt_25_do_nothing_the_provider_does_not_render_throws_mq1804_on_first_execution`),
rather than failing per row (D-116).

**R-WRT-35** Rendering is the provider's: `ON CONFLICT` on PostgreSQL; `ON DUPLICATE KEY UPDATE` with a row alias on
MySQL and MariaDB, `doNothing` rendered as a self-assignment and a `doUpdate`'s `where` as a `CASE` per assignment;
`MERGE` on H2, Oracle and SQL Server, with the `where` on `WHEN MATCHED`. MySQL assigns in order and each `CASE`
reads the columns earlier assignments wrote, so an assignment to a column the `where` reads renders after the others,
the version increment included; two or more such columns cannot all come last, which R-WRT-34 refuses there.
`insert` returns the provider's count, rows inserted plus rows updated, where `conflictTargetHonoured()`. Elsewhere a
conflict clause already needs
`anyUniqueKey()`, whose Javadoc states that it accepts the vendor's count: on MySQL every conflicting row counts 1 when
skipped, filtered out or left unchanged and 2 when changed (Connector/J's default found rows), so `doNothing` counts
the rows it skipped. `ChunkedWriteException.committedRows()` follows the same count. The Javadoc says so and the TCK
pins it per vendor. Under concurrency a `MERGE` vendor raises a unique violation for a key another transaction inserts
at the same time, rather than skipping it; the Javadoc says so.

**R-WRT-36** **The named key is honoured or the call fails.** MySQL and MariaDB detect a conflict on any unique key, so
`doUpdate` could update, and `doNothing` skip, a row that matched a different key. `VendorProfile` gains
`conflictTargetHonoured()`, false by default so a third-party profile fails safe, true in the built-in `H2` and
`POSTGRESQL` profiles and false in `MYSQL` and `MYSQL_CURSOR_FETCH` (`vendor/41`). Where it is false, a conflict clause
throws `MQ1804` on first execution unless the builder says `anyUniqueKey()`, whose Javadoc states that it accepts
any-unique-key detection, the vendor's count (R-WRT-35) and the vendor's key collation.

**R-WRT-37** **Duplicate conflict keys within one call.** Vendors disagree (PostgreSQL skips them for `doNothing` and
fails for `doUpdate`; MySQL writes the first or the last; `MERGE` vendors fail), and the outcome would depend on the
chunk size. An insert-values with a conflict clause throws `MQ1808` at `build()`, before any statement, when two rows
share a conflict-key tuple, compared as the values written: each passes through its column's converter, a `BigDecimal`'s
scale is ignored (`1.0` is `1.00`) and an array is compared by content (D-389, D-420). The rows written
keep their own values. A converter that refuses a key's value is `MQ1308`, at `build()` too. A text key's collation is
not seen: `ab` and `AB` are two keys here, though a case-insensitive database takes them for one. A tuple holding a
`null`, before or after conversion, is left out of the check: SQL `NULL`s never conflict, and a unique index that treats
them as equal (PostgreSQL's `NULLS NOT DISTINCT`) reports its own constraint error.

**R-WRT-38** Persistence context: every bulk insert applies R-WRT-15 unchanged (flush before; `CLEAR` by default,
`KEEP` available; the root evicted from the second-level cache). An insert without `doUpdate` still leaves managed
state stale, for example an initialized `Order.lines` of a managed parent, or a `@Formula`.

### 10.6 `persist`: one row, any generator

```java
Long id = executor.persist(QNewOrder.persist(newOrder));
```

**R-WRT-39** `persist` writes one insert-model row through JPA. `ModelPersist.of` reads the row once, as `build()`
does (R-WRT-30: `MQ1803`, `MQ1802`). The engine instantiates the root entity with its no-arg constructor and sets each
model column through the attribute's metamodel member: the field, or for property access the setter paired with the
getter `Attribute#getJavaMember` returns, after the column's converter. An embeddable path instantiates the embeddable
with its no-arg constructor where the root's constructor left it `null`; a record or constructor-only embeddable is
`MQ1805`, on first execution (D-117). A to-one column binds `EntityManager#getReference` of its target's id, and one
inside an embeddable typed as the entity a reference by that entity's id, so nothing cascades to the instance given
(D-422). For a `@MapsId` id the model names the to-one association (and
`@PrimaryKey` the id) for `persist` to work. It then calls `persist`
and `flush`, reads `PersistenceUnitUtil#getIdentifier`, and calls `detach` on the entity, in that order.
Constructors and fields are reached with `setAccessible`, so a modular application `opens` its entity package to the
library; the Javadoc says so. `persist` needs no provider SPI and works with every generator, `IDENTITY` included,
`@MapsId` included, and every provider. It needs an active transaction (`MQ2501`). A model that writes part of a
composite id is `MQ1802`, and, where the provider reports the root's generator (`InsertSupport`), so is one that names
an id the generator generates, which `persist` would otherwise refuse as a detached entity; an assigned id the model
does not name is not checked, since a constructor or `@PrePersist` may set it. A `null` set on a primitive attribute is
`MQ1308`, before the statement.

It is an entity write: `@PrePersist`/`@PostPersist`, Bean Validation, Envers and the provider's insert run, and the
provider maintains the second-level cache, so R-WRT-15's eviction does not apply. The first paragraph of its Javadoc
says that entity attributes the model does not name are written as the no-arg constructor leaves them, often NULL, not
as the database default (unless the mapping is `insertable = false`, generated, or the provider's dynamic insert), and
that a domain constructor's invariants do not run. The `flush` writes the caller's pending changes too, as R-WRT-15's
flush does. `detach` cascades as the mapping says: a to-one with `CascadeType.ALL` or `DETACH` detaches the instance
`getReference` returned, which is the caller's own managed entity when there is one, and an entity persisted by a
callback stays managed; the Javadoc documents this as R-WRT-15 documents `CLEAR`. A `K` that is not the id's type is
`MQ1807` (§10.1). `persist(persist, returning)` returns a query model built from the flushed entity instead of the key
(R-WRT-48); write assignments with an `INSERT` kind are set on the entity before the flush (R-WRT-49).

**R-WRT-40** `persist` takes no `set`, conflict clause or chunking: server values belong in the entity's callbacks or
in the model. Many rows with `IDENTITY` keys are a loop over `persist`, one statement each, which is what the provider
does for `IDENTITY` anyway; the Javadoc points to `insert`/`insertReturningKeys` for anything else.

## 11. Entity writes

Added by RFC 0005 (D-118). Entity mode lets an update or delete reach the entity listeners, callbacks and audits that
a bulk statement skips, `persist` can return a query model, and write assignments fill server-set columns on every
write. Every type and method here is `@Incubating` (D-85, D-118). The acceptance criteria are in §9 (AC-WRT-34 to
AC-WRT-39).

### 11.1 Entity mode for update and delete

```java
repository.update(QPaymentReportServiceDelete.update(changes)
        .where(f -> f.eq(REPORT_TYPE_ID, reportTypeId).in(SERVICE_ID, serviceIds).eq(IS_DELETED, false))
        .throughEntities()
        .chunked(ChunkOptions.size(500))
        .build());

repository.delete(QExportRoleConfiguration.delete().whereKey(id).throughEntities().build());
```

**R-WRT-41** `throughEntities()` is offered on the options stage of `ModelUpdate` and `ModelDelete`, beside `chunked`
and `persistenceContext`, and on each `Resumable` stage; `entityMode()` is `@EngineFacing`. `build()` throws `MQ1610`
for an update that combines `throughEntities()` with `keepVersion()`, `expectVersion(v)` or any `setExpression`,
the `ExpressionField` form of R-WRT-53 included, whatever the call order; a delete has no incompatible option. The
Javadoc of `throughEntities()` says the error comes when the definition is built (for a `static final` constant, at
class initialization), not at compile time. An entity-mode write is always chunked: without `chunked(...)` it uses
`ModelQueryConfig.bulkWriteChunkSize()`, so memory is bounded by one chunk of entities.

**R-WRT-42** Each chunk selects its keys exactly as R-WRT-17 does (`WHERE <tree> AND pk > :last ORDER BY pk`), then
loads the chunk's entities with one `CriteriaQuery<E>` over the R-WRT-17 predicate (`pk IN (…) AND <tree>`), never one
`find` per key; a composite id uses the `vendor/41` §5 expansion, and for `whereKey(s)` the chunk is the given keys. A
row that stops matching the filter between the key select and the load is not written. An update applies each
assignment to the managed entity, after the column's converter, through the provider's attribute access when
`ProviderSupport#entityWrites()` supplies an `EntityWriteSupport` (`vendor/40` R-VND-14), so bytecode-enhanced dirty
tracking sees it; else through the same metamodel member R-WRT-39 uses (field, or the setter paired with the getter),
whose plain field write a provider's enhanced or woven change tracking does not see. A to-one by id binds
`EntityManager#getReference`, so its target is not loaded. A loaded instance whose class is no mapped entity class, a
proxy the persistence context held for the row, is first replaced by the instance behind it through the same
`EntityWriteSupport`; with none, the update throws `MQ2503` before it changes any entity of the chunk, rather than
count a row it did not write (D-119). A delete calls `EntityManager#remove`, which takes a proxy. The chunk is then
flushed. The provider writes only the entities that changed,
so an assignment that leaves a row as it was writes nothing and fires no update listener.

**R-WRT-43** It is an entity write: `@PreUpdate`/`@PostUpdate`, `@PreRemove`/`@PostRemove`, the provider's event
listeners, Envers, Bean Validation, cascades (`REMOVE`, `orphanRemoval`) and the mapping's `@SQLDelete` run, and the
provider maintains the second-level cache, so R-WRT-15's eviction does not apply. A delete may therefore remove more
rows than it counts, and the Javadoc says so. The provider's own write rules hold as well: a `@Column(updatable =
false)` attribute or a Hibernate `@Immutable` entity, an `UPDATE` write assignment on one included, is written by a
bulk update but not by entity mode, while the count still says matched (R-WRT-44); the Javadoc of `throughEntities()`
and the user guide say so (D-119).

**R-WRT-44** The return value is the number of distinct entities loaded, which is the number of rows matched, not the
number the provider wrote.

**R-WRT-45** The persistence context follows `PersistenceContextMode`. R-WRT-15's flush before the first chunk stays.
With `CLEAR` (the default) the engine also clears right after that flush, which a caller cannot tell from the clear
after the first chunk, so the first load returns no proxy the context held (D-119); and it clears after each chunk's
flush, which is what keeps memory to one chunk; with
`commitEachChunk()` each chunk clears its own `EntityManager`, and the caller's is also cleared once after the last
chunk, whether or not it failed, as a bulk write clears it after its last statement, since its managed copies of the
written rows are stale. With `KEEP` nothing is detached: the loaded entities stay managed and current, since they were
written through the context, and the Javadoc of `KEEP` says an update's context then grows with every matched row; a
proxy the caller held for a matched row is unwrapped as R-WRT-42 says, or is `MQ2503`; a
delete leaves no removed entity managed, since the flush detaches it. The engine
never detaches only "what it loaded": a row the caller already had managed is the same instance, and detaching it
would surprise the caller. The configured query timeout (R-EXE-11) applies to the key select and the load; the
flush's statements get none, since JPA has no portable per-statement hint for them.

**R-WRT-46** Optimistic locking is the provider's: a `@Version` attribute is checked and incremented by the flush.
`keepVersion()` and `expectVersion(v)` cannot be honoured, and `setExpression` cannot be computed in Java, in either
form (R-WRT-53's `ExpressionField` one would advance a sequence in a statement of its own per entity), so `build()`
throws `MQ1610` for a definition that combines any of them with `throughEntities()`. An `OptimisticLockException` from
a chunk's flush is a failed chunk like any other. In the caller's transaction (no `commitEachChunk()`) it reaches the
caller unwrapped, as any failure of a write that does not commit per chunk does, and the provider marks the caller's
transaction for rollback; only a `commitEachChunk()` write wraps it, as R-WRT-20 says, in `ChunkedWriteException` with
the key to resume after.

**R-WRT-47** An entity-mode write needs an active transaction (`MQ2501`); with `commitEachChunk()` each chunk loads,
writes and clears inside its own transaction (R-WRT-19). Each resume after a `ChunkedWriteException` is a new
execution, so it calls every write assignment's supplier again (R-WRT-49). It runs on every provider; only an update
needs the provider's `EntityWriteSupport` (R-WRT-42), to write a bytecode-enhanced entity so its change tracking sees
the change and to unwrap a proxy the context held, which without one is `MQ2503` (D-119). Inserts have no entity
mode: an insert that must fire listeners is `persist`, in a loop for many rows, which costs the same as `saveAll` with
an `IDENTITY` id.

### 11.2 `persist` returning a model

```java
static final ModelQuery<ExportJobEntity, Long, ExportJob> JOB = QExportJob.query().select(QExportJob.ALL).build();

ExportJob job = repository.persist(QNewExportJob.persist(row), JOB);
```

**R-WRT-48** `@Incubating <R> R persist(ModelPersist<E, ?, ?> persist, ModelQuery<E, ?, R> returning)` on
`ModelQueryExecutor<E>` and `ModelQueryRepository<E>` runs R-WRT-39 up to the flush, then builds the model from the
managed entity before it is detached, with no further statement. The query supplies only the root, the selection, the
mapper, `afterMap` and the finisher; a `SelectSet` alone carries neither the root nor the mapper. Each selected column
is read through its attribute's metamodel member and the column's converter, and the model is instantiated as the read
path does. It can fill root attributes, embeddable paths and the id of a to-one association (read without initializing
the target; through an `INNER` join field whose foreign key is null it fills `null`, and the Javadoc says so), also a
root to-one read by its id (`api/10` R-COL-29, D-136), which a returning write (R-WRT-50) sends to the provider as the
path through it to the target's id (`referrer.id`), the foreign-key column, refused with `MQ1809` where the foreign key
does not reference the target's primary key. The root
is fixed by `E`, so a query on another entity does not compile. A query with `where`, `having`, `groupBy`, a fetch plan,
`customize`, `orderBy`, `keyset`, `primaryKeyFirst`, a lock (`api/11` R-QRY-17) or a `joinSource(...)`, `INNER` or
`LEFT` (`api/17` R-SRC-21), or a selected column it cannot fill
from the entity alone (a join beyond a to-one id, a join with `on(...)`, an expression, an aggregate, a collection
attribute, or an association attribute itself, whose message says to select the target's id), is `MQ1809` on its first
execution per factory, before any statement; there is no silent fallback to a select. A `where` or `having` counts only
when it recorded a filter, so one whose filters were all skipped is accepted (D-118). The Javadoc says the model holds
what JPA knows after the flush: a value the database fills (a column default, a trigger) is present only where the
mapping has the provider read it back (`@Generated`). The overload is separate rather than a `returning(...)` stage,
which would change the builder's key type `K` into `M`. R-WRT-50's returning writes reuse this check and its clause
list, and add one refusal of their own: a selected column on a table other than the written one, which the provider
reports and the message names.

### 11.3 Write assignments

```java
ModelQueryConfig.defaults()
        .writeAssignments(List.of(
                WriteAssignment.of(AuditedEntity.class, "lastUpdatedTimestamp", Timestamp.class,
                        WriteKind.INSERT_AND_UPDATE, () -> Timestamp.from(clock.instant())),
                WriteAssignment.of(AuditedEntity.class, "createdTimestamp", Timestamp.class,
                        WriteKind.INSERT, () -> Timestamp.from(clock.instant()))));
```

**R-WRT-49** `WriteAssignment` (`@Incubating` final class) and `WriteKind` (`@Incubating enum { INSERT, UPDATE,
INSERT_AND_UPDATE }`) live in `com.rey.modelquery.jpa`. `static <A> WriteAssignment of(Class<?> entity, String
attribute, Class<A> type, WriteKind kind, Supplier<? extends A> value)` names an entity class, an attribute path of it,
the attribute's type and a supplier of its value; `entity()`, `attribute()`, `type()` and `kind()` read them back. `of`
throws `NullPointerException` for a `null` argument and `IllegalArgumentException` for a primitive or array entity class
or an attribute that is not dot-separated Java identifiers. An assignment applies to the named class and its subclasses
(`isAssignableFrom`), so one on a `@MappedSuperclass` covers every entity extending it. One naming a strict subclass of
a write's root (`CardPayment` under a `Payment` root, whose writes reach every subclass's rows) is `MQ1611` on that
root's first write rather than skipped; one naming an unrelated class is skipped (D-119).
`ModelQueryConfig.writeAssignments(Collection<? extends WriteAssignment>)` holds them and `writeAssignments()` returns
them, empty by default; under Spring Boot the starter hands every `WriteAssignment` bean to the config, as it does
`VendorProfile` beans. The path names a basic singular attribute of the root, possibly through embeddables. It is
checked on the first write per root per `EntityManagerFactory` (D-61's `checkWriteOnce`), before any statement, not when
the config is built, since one config can serve several factories: an unknown path, an id, a `@Version`, a collection, a
to-one, a whole embeddable, two assignments of overlapping kinds for one root and path, or an assignment naming a
strict subclass of the root, is `MQ1611`; a type the
attribute cannot take (after boxing) is `MQ1612`. An assignment declared `java.util.Date` is taken where the provider
reports `java.sql.Date`, `Time` or `Timestamp`, as a model column is (D-122, D-389); no other type is widened. Its value
follows R-WRT-14 (D-420, D-424). A supplier that returns `null` or a value of the wrong type is
`MQ1612` at execution, before any statement. The supplier is called once per write execution, so every chunk and every
row of one write gets the same value; it may be called from several threads at once and must be thread-safe, and a
`Clock` keeps tests deterministic.

They apply to:

| Write | Kind applied |
|---|---|
| bulk update, chunked or not, and entity mode | `UPDATE` |
| insert-values and insert-select | `INSERT` |
| the `doUpdate` branch of a conflict clause | `UPDATE` |
| `persist` | `INSERT` |
| delete, `doNothing` | none |

In a bulk update an assignment is rendered as a plain `set` of a bound value, after the definition's own assignments;
insert-values counts its extra bind per row in `rowsPerStatement` (R-WRT-29). An explicit `set`, `setNull` or
change-set field for the same attribute, or for an embeddable that holds it, wins and the assignment is skipped, which
is not `MQ1602`, so a backfill can still set the column on purpose; keeping the column out of a change set bound from a
request stays the model's job
(R-WRT-13). An update with nothing to write stays a no-op: assignments never turn an empty update into a write. Under
`persist` and entity mode the value is set on the entity through the metamodel member before the flush, so an entity
callback that sets the same attribute runs after it and wins. In entity mode an `UPDATE` assignment dirties a matched
row only where its value differs from the loaded one: the provider compares by value, so a row already holding the
supplied value is not written and fires no update callback, and the count stays the distinct entities loaded.

### 11.4 Returning the changed rows

```java
// ModelQueryExecutor<E>, ModelQueryRepository<E>; @Incubating
<R> List<R> updateReturning(ModelUpdate<E, ?> update, ModelQuery<E, ?, R> returning);
<R> List<R> deleteReturning(ModelDelete<E, ?> delete, ModelQuery<E, ?, R> returning);
<R> List<R> insertReturning(ModelInsert<E, ?> insert, ModelQuery<E, ?, R> returning);

// The rows a write changed, in the order the database returned them (unspecified).
List<ExportJob> done = repository.updateReturning(
        QExportJob.update().set(QExportJob.STATUS, Status.DONE).where(QExportJob.STATUS.eq(Status.QUEUED)),
        QExportJob.query().select(QExportJob.ALL).build());
```

**R-WRT-50** `@Incubating <R> List<R> updateReturning(ModelUpdate<E, ?> update, ModelQuery<E, ?, R> returning)`,
`deleteReturning(ModelDelete<E, ?> delete, ModelQuery<E, ?, R> returning)` and
`insertReturning(ModelInsert<E, ?> insert, ModelQuery<E, ?, R> returning)` on `ModelQueryExecutor<E>` and
`ModelQueryRepository<E>` run the write as R-WRT-06 does and return the rows it changed, one `R` per row, in an
unspecified order, held in memory. The write and its options are the ones the update, delete or insert already carries,
so for an update or delete assignments (R-WRT-49), version handling (R-WRT-16), `setExpression`, filters and the timeout
of R-EXE-11 all apply unchanged. So for an insert do the insert-values' conflict clause (R-WRT-34) and chunking: an
upsert's rows are the rows it inserted and the rows it updated, never those a `doNothing()` skipped, since the vendor
returns one row per row the statement wrote. The `returning` query supplies the root, the selection and the mapper as
R-WRT-48's does, and `E` fixes it;
its clauses are checked by the same `MQ1809` rule, on the first execution per factory and before any statement, with
`Row` covering the untyped case. A to-one's id, which R-WRT-48 allows, is read from the written row's foreign key. A
selected column whose table is not the written one — a secondary table's, a joined supertable's, or the id of a to-one
whose key is on its target's table, which the provider reports — is also `MQ1809`, and the message names that table.

Plain chunking is allowed: R-WRT-17 never writes a row twice, so the chunks' rows are concatenated and every changed
row is returned exactly once. An entity-mode write (`throughEntities()`) and `commitEachChunk()` are `MQ1809`: an entity
callback's own writes are not this statement's rows, and a committed chunk's rows are out of reach; an insert has no
`throughEntities()` form, so only `commitEachChunk()` arises there. The rows come from
the write statement itself, never from a select after it, and a returning write adds no lock of its own and no paging
rule: the result is a `List`, not an export (INV-4 does not apply). `expectVersion(v)` with zero changed rows still
throws `OptimisticLockException` (R-WRT-16).

The provider renders and runs the statement (R-VND-17): `ReturningSupport#rows` translates what the executor built, with
its parameters already bound, binds the statement with the provider's own binders, and reads each column through its
attribute's mapping, before that column's converter, as a tuple of a read query holds it. Where the vendor has no shape
for the statement kind (`VendorProfile#returning(WriteStatement)` empty), the provider has no `ReturningSupport`, the
provider cannot render the shape, or the root entity is mapped to more than one table, the call is `MQ4011` at method
entry, before any statement, naming the provider, the vendor and the statement kind; so is a `LinkageError` from a
moved Hibernate type. For a delete, Hibernate also refuses if any entity in the hierarchy, including a superclass or
subclass, has a soft-delete mapping or a separate collection table, even inside an embeddable (D-371). This includes
either side of a many-to-many, even with cascading foreign keys, and excludes a plain mapped-by one-to-many. The
`MQ4011` message names the entity, the possible causes and the alternative of reading the rows, then calling `delete`.
A returning bulk insert into a `@SoftDelete` entity follows the provider's plain bulk insert. Hibernate (6.6 and
7.4) omits the indicator column from both, so it needs a database default.
The executor then asks `ReturningSupport.check(emf, entity, attributes)`, an `@Incubating` default
(a no-op), on each execution before the flush, where the Hibernate one refuses `MQ1809` for a selected attribute that is
not on the written table (D-132). The `MQ4011` refusal is a fail-safe, as R-VND-15's is: every other write, insert and
upsert is unaffected. The Javadoc says the rows hold what the database
returned, so a column the database fills in a trigger is present only where that vendor returns it.

**Claiming rows** (D-131). A worker claims the next rows in two statements in one transaction, never in one locked
sub-select write: (1) a locked key read, a query with an order and a limit under
`withLock(RowLock.exclusive(SKIP_LOCKED))` (`engine/20` R-EXE-14), which passes rows another worker holds over; (2) the
claim, `updateReturning(update.whereKeys(keys), returning)` where the vendor returns the rows of an update (PostgreSQL,
H2 where its `SKIP_LOCKED` renders), else `update(update.whereKeys(keys))` then `byKeys(returning, keys)` (MySQL)
(R-WRT-08). The read's locks hold until the commit, so two workers claim disjoint rows. A `whereKeys` sub-select under
a lock is not offered (D-131): a Criteria subquery carries no lock, and chunking would release or re-run it.

**R-WRT-51** `ConflictUpdate.setExpression(ColumnField column, ConflictExpression<C> expression)` writes what
`ConflictExpression#apply(Path<C> stored, Path<C> incoming, CriteriaBuilder cb)` returns for the column: an escape hatch
like `ModelUpdate`'s `setExpression` (R-WRT-13) with the incoming row added, where `stored` is the stored row's column,
`incoming` the conflicting insert's row, `excluded` in the rendering of R-WRT-35. `ConflictExpression` is
`@Incubating` and functional, in `model-query-core`. The assignment renders before the clause's other assignments, so it
reads the stored row as the insert left it (R-WRT-13), and it counts as an assigned column for R-WRT-34's `where` rule:
one to a column the `where` reads still renders after the others, as R-WRT-35 orders it.
Its column has the entity attribute's type, so a converter is `MQ1609` at `build()`, exactly as R-WRT-09 refuses one;
R-WRT-34's key-column and assigned-twice checks apply to it unchanged. An update has no incoming row, so a
`Changes` whose assignments include one is `MQ1804` at `ModelUpdate.Builder.set(changes)`. It reaches the provider as
`ConflictClause.Assignments#expression` (`vendor/40` R-VND-14, `vendor/41` §7).

**R-WRT-52** `KeyedConflict.where(UnaryOperator<Filters<M>> arbiter)` narrows the conflict target to the rows
`arbiter`'s predicate holds, as a partial unique index declares them: PostgreSQL infers the index from the predicate and
applies the conflict action only to the rows it holds, so a row whose key matches a stored row outside the predicate
inserts rather than updating. The predicate names root columns and plain comparisons only — `eq`, `ne`, `lt`, `le`,
`gt`, `ge`, `isNull` and `isNotNull`, `in` and `notIn` with constants, and `and`/`or`/`not`; an `Expr.value` or
`Expr.constant`, an expression, `exists`, a sub-select, an `op` in any form (`api/12` R-FLT-20, naming the operator),
or an empty `in`, `notIn` or `or` is `MQ1804` at `build()`, and
a predicate whose every filter was skipped is `MQ1601` there rather than a plain conflict target. With a predicate,
R-WRT-34's check of the key columns against the mapping's declared unique keys is skipped: a partial unique index has no
JPA mapping, and PostgreSQL itself refuses a target that no unique index matches. The values render as literals through
M19's `ConstantRenderer` (D-128), never as bind parameters, since a bind keeps PostgreSQL from inferring the partial
index; a value with no literal rendering through its attribute's mapping is `MQ1508` at execution. A text holding a
backslash renders as an escape string (`E'...'`, its backslashes doubled), so it reads the same whatever
`standard_conforming_strings` is.
`onConstraint(String)` names the unique constraint or index instead of columns, its stage taking no `where`. Both are
PostgreSQL only, behind the profile facts `conflictArbiterPredicate()` and `conflictOnConstraint()` (`vendor/40`
R-VND-14); where the fact is false the insert throws `MQ1804` on first execution. An arbiter predicate and a returning
insert (R-WRT-50) compose into one statement on PostgreSQL. The provider splices the predicate after the translated
statement's conflict target, and refuses with `MQ4011` before execution unless it finds that target exactly once
(INV-5). Where no adapter serves the Hibernate line the insert is `MQ4011` before the flush: the executor asks
`InsertSupport.arbiterRendered(emf, entity, conditions)`, an `@Incubating` default (false), on each execution before the
flush and any statement, and the Hibernate one also renders the arbiter's literals, so `MQ1508` fires there (D-132). A
plain upsert still runs.

### 11.5 Write expressions

**R-WRT-53** *(D-130)* A write takes an `ExpressionField` that reads no column and binds nothing, such as
`Expr.nextval` (`api/10` R-COL-28), through a `setExpression` overload at four sites, each `@Incubating`:

```java
// ModelUpdate.Builder<E, K, M>
<C> Builder<E, K, M> setExpression(ColumnField<M, E, C> column, ExpressionField<M, ? extends C> value);
// ConflictUpdate<E, M> and ConflictUpdate.Assigned<E, M>
<C> Assigned<E, M> setExpression(ColumnField<?, E, C> column, ExpressionField<M, ? extends C> value);
// ValuesInsert.Rows<E, K, M>
<C> Rows<E, K, M> setExpression(ColumnField<?, E, C> column, ExpressionField<M, ? extends C> value);
// ModelInsert.Mapping<E, M, Q>: the source query model's
<C> Mapping<E, M, Q> setExpression(ColumnField<?, E, C> column, ExpressionField<Q, ? extends C> value);
```

- The assignment is the new `Assignment.Computed<M, C>(ColumnField<M, ?, C> column, ExpressionField<?, ? extends C>
  value)` permit, which an exhaustive switch over `Assignment` must now handle (`delivery/61`). Its constructor
  refuses, with `MQ1613` at the `setExpression` call, an expression that reads a column or binds a parameter
  (`Expr.plus(COL, 1)`, `Expr.value(x)`, a raw value as an operand): it renders where the stored row is not in
  scope (an insert's `VALUES`) or repeats per row, and a column read would differ between the sites.
  `Expr.constant` binds nothing and is taken.
  `? extends C` admits a `Long` `nextval` for a `Long` or `long` column only; a typed `nextval` is not in 1.0 (D-221).
- An update writes the value in each row it writes, as the `BiFunction` form's expression renders, before the other
  assignments (R-WRT-13): chunked, each chunk's statement evaluates it per row, so the rows hold distinct values that
  increase across chunks. A conflict update writes it only for the rows the update writes, so a sequence advances only
  for them. An insert-values evaluates it once per row (a sequence gives each row its own value): the provider renders
  it in each row's `VALUES` through `InsertSupport`'s six-argument `insertValues` (`vendor/40` R-VND-14), once
  `InsertSupport.computedValuesRendered(emf)`, an `@Incubating` default (false, `MQ1613`), has answered true on that
  execution before the flush (D-132), so it is not among the row's attributes, binds nothing and counts 0 toward
  R-WRT-29's rows per statement. An insert-select renders
  it in the source select, once per source row, between the mapped columns and the `set` constants.
- On H2 a sequence renders `next value for s`, on PostgreSQL `nextval('s')`. Where the vendor evaluates the incoming row
  before it detects the conflict, an upsert consumes a value for a row the update then writes or skips: H2's `MERGE …
  USING (VALUES …)` and PostgreSQL's `ON CONFLICT` both do. A returning write (R-WRT-50) composes as each shape does:
  H2's `FINAL TABLE`, PostgreSQL's `RETURNING`; on MySQL the returning write is R-WRT-50's `MQ4011` at method entry,
  and any other write `MQ1509`.
- Refusals: `MQ1509` for a vendor or provider without sequences, before the flush, a chunk's key select or any
  statement (INV-5), and for `nextval` in a filter, an order, a group key or a conflict update's `where` (`api/10`
  R-COL-28); `MQ1609` for a converted column (R-WRT-14), `MQ1610` with `throughEntities()` (R-WRT-41, R-WRT-46), at
  `build()`; R-WRT-13's `MQ1602` and `MQ1605`, R-WRT-34's `MQ1804` and R-WRT-25's `MQ1801` as for the site's other
  assignments; `MQ1802` on first execution for an insert's id attribute, whose keys must be known before the statement
  (R-WRT-33), also when `setExpression` writes an insert's id; `MQ1804` at `build()` for a `nextval` in a conflict
  arbiter (R-WRT-52); `MQ1809` for a `nextval` selected by a returning query (R-WRT-48).
