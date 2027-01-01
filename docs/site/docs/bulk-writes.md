# Bulk writes

!!! warning "Incubating"
    Bulk updates and deletes, entity mode and write assignments (new in 0.4.0) are annotated `@Incubating`, as is the
    rest of the API in 0.x (see [API stability](stability.md)). They are complete and tested, but their API may still
    change in a minor release; at 1.0 the rest of the API freezes, and bulk writes freeze in a 1.x minor once one minor
    ships with no change to them.

A bulk write is "change the rows these filters match". It is rendered as one JPA `CriteriaUpdate` or
`CriteriaDelete`, or as a series of them in chunks. It reuses the [`Filters`](filters.md) DSL, the same join
resolution and converters as reads, and the vendor's limits.

!!! important "What a bulk write does not do"
    It never loads an entity, and runs no lifecycle callback, cascade, Bean Validation (other than on a change set
    you validate yourself) or audit listener. Those stay with ordinary JPA entity writes, or with
    [entity mode](#entity-mode), which runs them for an update or a delete.

## Update models and change sets

An **update model** lists the attributes of an entity that may be written. The processor generates a **change set**
from it that tells "set to NULL" from "not set", which is what a PATCH endpoint needs.

```java
@UpdateModel(root = BookEntity.class)
public record BookPatch(
        @PrimaryKey Long id,
        @NotNull @Size(min = 1, max = 20) String title,
        @Max(2100) Integer released) {}
```

The processor generates `BookPatchChanges` and `QBookPatch`:

```java
BookPatchChanges c = QBookPatch.changes()
        .title("New title")
        .released(null);                // explicitly NULL; fields not called are not written

c.isSet(QBookPatch.TITLE);              // true
c.unset(QBookPatch.RELEASED);           // drop a field again
c.isEmpty();
```

=== "Plain JPA"

    ```java
    // Needs an active transaction (MQ2501 without one).
    long written = executor.update(QBookPatch.update(c).whereKey(id).build());
    ```

=== "Spring repository"

    ```java
    // Joins the current transaction, or opens one on the repository's transaction manager.
    long written = books.update(QBookPatch.update(c).whereKey(id).build());
    ```

A change set also has a no-argument constructor and JavaBean setters, so it binds from a request body: with Jackson,
`{"released": null}` clears `released` and a body without `released` leaves it alone. This is the PATCH endpoint of the
Spring Boot sample:

```java
@PatchMapping("/books/{id}")
ResponseEntity<Void> patch(@PathVariable long id, @Valid @RequestBody BookPatchChanges changes) {
    if (changes.isEmpty()) {
        return books.existsById(id) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }
    long written = books.update(QBookPatch.update(changes).whereKey(id).build());
    return written == 0 ? ResponseEntity.notFound().build() : ResponseEntity.noContent().build();
}
```

Declare one update model per endpoint: an endpoint that binds a change set can write every attribute the model lists.
A column the server sets, such as an audit timestamp, stays out of that model and is assigned with a hand-written
`ColumnField` and `set(...)` instead; otherwise a client that sends it causes `MQ1602`.

### Validation

A field that was set is checked against the Bean Validation constraints on the update model; a field that was not set
is not checked. So `@NotNull` means "may not be cleared", not "must be sent". The generated change set carries
`@ValidChanges`, so `@Valid @RequestBody BookPatchChanges` works with no configuration, and each violation is reported
on its own property. This needs `jakarta.validation` on the model module's classpath. The engine itself never
validates: `update` writes what it is given.

A constraint in a validation group, such as `@NotBlank(groups = Strict.class)`, is checked when that group is asked
for, for example by Spring's `@Validated(Strict.class)`. The change set carries `@ValidChanges` once more for each
distinct set of groups the model's constraints declare, and each violation is reported once. The generated class must be able
to name each group, or compilation fails with `MQ3308`: it is in the model's package, or in the binding's package for a
[bound model](models.md#models-in-an-api-module).

- A model whose `@GroupSequence` redefines `Default` already checks the sequence's groups under `Default`, so asking
  for `Default` and one of those groups reports that constraint twice.
- Constraints declared in XML or through a provider's programmatic API are not seen, so their groups get no instance.
- Seen on JDK 21: a group on a type argument, such as `List<@NotBlank(groups = Strict.class) String>`, is not visible
  to the annotation processor on a class **compiled separately** (from another module or a jar), so it is not checked
  in that group. This covers the members a model inherits from such a superclass or interface, and every member of a
  bound model compiled in another module. For an inherited member, declare the constraint on the model itself, or
  compile the base type in the same module. For a bound model, declare a constraint naming the same groups on a written
  field itself (not on a type argument), or compile the model in the same module as the binding.
- A hand-written change set repeats `@ValidChanges` with `groups` for every set its model declares. With a single
  `@ValidChanges`, every violation of its groups is reported.

The field constraints are checked by your own `Validator` with the
[Spring Boot starter](spring.md#validating-change-sets), and otherwise by one of the default `ValidatorFactory`.

## Update definitions

`QBookPatch.update(changes)` starts a `ModelUpdate` builder. Each stage returns a new immutable builder, in the order
assignments, then the row choice, then options.

```java
ModelUpdate<OrderEntity, OrderPatch> u = QOrderPatch.update(changes)
        .set(UPDATED_AT, now)                                   // an extra assignment
        .setNull(QOrderPatch.NOTE)                              // NULL must be explicit
        .setExpression(QOrderPatch.TOTAL, (path, cb) -> cb.prod(path, rate))
        .where(f -> f.lt(QOrderPatch.CREATED_AT, cutoff)
                     .eq(QOrderPatch.CUSTOMER_COUNTRY, country))
        .keepVersion()                                          // opt out of the version increment
        .chunked(ChunkOptions.size(1_000))                      // optional: write in key-ordered chunks
        .build();
```

=== "Plain JPA"

    ```java
    long rows = executor.update(u);
    ```

=== "Spring repository"

    ```java
    long rows = orders.update(u);
    ```

- `set(column, null)` fails with `MQ1603`: write NULL with `setNull` or a change set. On an attribute with a JPA
  `AttributeConverter`, `setNull` writes what the converter gives for `null`. Test:
  `UpdateNullConvertedTest.ac_wrt_01_null_on_a_jpa_converted_attribute_writes_what_the_converter_gives_null`.
- Primary-key and `@Version` columns cannot be assigned (`MQ1605`), and a column assigned twice fails with `MQ1602`, as
  do a to-one and its target's id (`customer` and `customer.id`), which are one foreign key, or an embeddable and one of
  its attributes.
- An update with nothing to write returns 0 without running SQL.
- Values are bound parameters and pass through the column's converter. A to-one association set by id, a composite one
  or one inside an embeddable included, binds a reference, so no row is loaded, unless its foreign key references
  a single other attribute. For several other attributes see [below](#setting-a-parent-by-value).
  A to-one to a soft-deleted entity fails with `MQ1004`. Use `throughEntities()` only for a writable
  association that does not share the row's primary key. For a multi-column to-one, `setExpression` on a column
  declared as the composite id fails with `MQ1001`. On an entity column it fails with `MQ1609` on Hibernate 6,
  and on Hibernate 7 unless the destination references the primary key and the expression returns that entity
  type or a subtype. A path must also read a local id without a join. For the full rule and a rewrite see
  [below](#when-a-parent-key-cannot-be-copied). Test:
  `ToOneByIdWriteTest.ac_wrt_57_a_bulk_update_writes_a_to_one_by_id_or_by_its_entity`.
- `setExpression` is an escape hatch for expressions over the entity's own columns. Expressions that read a column
  another `setExpression` writes behave differently on MySQL (new value) than on PostgreSQL and H2 (old value).

### Setting a parent by value

Suppose `spot.parent` stores the parent's region and number. Supply a parent that **holds a value for
every attribute the key references**. An id alone supplies neither region nor number (`MQ1004`).
Use `find` or set both attributes on the instance you pass. A complete detached or transient instance
works, including an unmapped subclass of the target. A null region or number is accepted when
Hibernate reads it from a loaded, managed parent. On a detached or transient parent it counts as
missing. The check also applies inside a whole embeddable or id.
For a column declared `Object`, or any type the parent shares with its id such as `Serializable`, the
value decides. An entity is checked as above. A value that is no entity is refused when the key has
several columns that reference attributes other than the id, and otherwise goes to Hibernate as given.
A missing id fails when the key references the id. A null version does not mean the id is missing.

A custom provider may report a direct association without its column count, or describe the key
but leave individual paths unanswered. These gaps alone allow the write. Zero writable parts and
reported mismatches still fail. If the provider reports an alternate key, a split assignment by id
in `doUpdate` still fails with `MQ1804`. Supply the referenced values. For a known multi-column
alternate key, the checks on the supplied instance still apply when the provider cannot read it.

**Check the stored columns with partial providers.** An unanswered id part can let a write silently
overwrite the row's own primary key. For an insert or `doUpdate`, the provider separately checks
[where each assignment writes](diagnostics.md#writing-through-a-to-one). For instance, a nested
order mapped by code may take the order entity even when the provider gives no width. The same
path ending in `.id` can overwrite the root id. A provider without a destination answer leaves that
risk to the caller. An insert or `doUpdate` can also store a wrong key from a reference obtained as a
superclass of the target, or for a target that only `orm.xml` names. See
[which values go unchecked](diagnostics.md#a-to-one-past-another-to-one). Bulk updates still use their
own mapping and filter checks.

Without a mapping, a bulk `set` by id can write a parent table's column. If the provider joins to
read part of the id, a non-null id still fails with `MQ1004`. The join alone allows `setNull`.
In `NestedKeyTest` the key needs order code `1` and sequence `2` for row `7`. Passing order id
`8` would store the wrong value. Bind the code, sequence and row id in that order.

```sql
update mq_part48_row set ca=?1,cb=?2 where id=?3
```

If Hibernate treats the instance as unsaved when binding a parameter, use `getReference` for a
primary key or load the parent with `find`.

**What `setExpression` returns is not checked for the attributes the key references.** An expression that
returns a parent without its region or number, or another to-one whose key references the parent's id,
can store a wrong or null key. The same goes for `setExpression` in `doUpdate`. Pass the parent to `set`
where you can. Otherwise return a value that you know gives those attributes.

For a primary key or `@Any`, `getReference` works without loading the target, including with
subclasses and when detached. For a single alternate attribute, Hibernate may load the target. When
Hibernate reads several alternate attributes directly from a proxy, the proxy must be managed and the
target must use getters throughout, including inherited and embedded attributes. A detached proxy
cannot supply an unloaded attribute. The check treats a primitive zero as a value. For
bytecode-enhanced lazy attributes we assume that an attribute reported unloaded is missing.

The check needs `model-query-hibernate`. Without it, or where it cannot read a value, your value goes to the
provider as given, right or wrong. Only a parent set directly for a key of several such columns must then be
managed and loaded, as `find` returns it.

For a non-null value at the root, or if all alternate columns resolve to one embedded attribute of the
target, use a parameterized native update of all key columns. A single top-level alternate column can
still be set by id. For a single alternate column inside an embeddable, Hibernate may fail before the write.

For a shared primary key or a read-only join, use a parameterized native update on the owning table.
Write an inverse association on its owning side. A key made entirely of formulas has no writable column.
If it combines columns and formulas, use a parameterized native update of the columns.

Inside a SQL struct, `set` and `setNull` can write a composite parent key while leaving other members intact.
Inside JSON or another document, [assign each id attribute](diagnostics.md#the-key-is-inside-json-or-another-document)
to change a composite key. A single key member keeps the usual checks.

Here `update` selects orders by primary key. The first two calls show separate failures.
`idOnly` is a parent with only its id set. Run the last two lines to write the full key.

=== "Plain JPA"

    ```java
    executor.update(update.set(PARENT_ID, 8L).whereKey(7L).build()); // refused
    executor.update(update.set(PARENT, idOnly).whereKey(7L).build()); // refused
    var parent = em.find(Parent.class, 8L);
    executor.update(update.set(PARENT, parent).whereKey(7L).build());
    ```

=== "Spring repository"

    ```java
    orders.update(update.set(PARENT_ID, 8L).whereKey(7L).build()); // refused
    orders.update(update.set(PARENT, idOnly).whereKey(7L).build()); // refused
    var parent = em.find(Parent.class, 8L);
    orders.update(update.set(PARENT, parent).whereKey(7L).build());
    ```

A root column that takes only an id needs a [native update](#when-a-parent-key-cannot-be-copied)
of both stored attributes. `setNull(PARENT)` needs no instance. It still has to clear the whole key.
See [other value refusals](diagnostics.md#writing-a-to-one-by-value) and
`ValueKeyTest.ac_wrt_64_non_identifier_keys_read_every_property_before_writing` and `HeldValueWriteTest`.

#### When a parent key cannot be copied

I got `MQ1609` when copying one parent to another. Why can that store the wrong parent?

A holder has two parents of one type, `dest` and `source`, whose key has the parts `a`, `b` and `c`.
This update copies `source` to `dest` in every row.

```java
var refused = ModelUpdate.builder(HOLDERS).primaryKey(PrimaryKey.of(ID))
        .setExpression(DEST, (current, cb) -> current.getParentPath().get("source")).all().build();
```

Hibernate 6 writes the first part of `source` into every column of `dest`, so a `source` of `(4, 5, 6)` would link the
row to `(4, 4, 4)`. Even copying a parent to itself can change it. The library refuses the update before SQL
(`MQ1609`). On Hibernate 7 this update runs when `DEST` takes the parent entity, references its id and
`source` holds that id in the updated row's own columns. The library checks each rendered update. If the
function returns a different kind of expression for a later chunk, earlier chunks may already have run when
that chunk fails. With `commitEachChunk()` the earlier chunks stay committed.

To keep one query for both versions, use a JPQL update that assigns each id attribute. Keep the same row filter.
It does not increment the version or apply your converters and tenant checks, so add what your write needs.

=== "Plain JPA"

    ```java
    em.createQuery("update Holder h set h.dest.a = h.source.a, h.dest.b = h.source.b, h.dest.c = h.source.c")
            .executeUpdate();
    ```

=== "Spring repository"

    ```java
    @Modifying
    @Query("update Holder h set h.dest.a = h.source.a, h.dest.b = h.source.b, h.dest.c = h.source.c")
    int copySource();
    ```

With an `@EmbeddedId` the paths are `h.dest.id.a` and so on. To set one known parent, `set(PARENT_ID, key)` or
`set(PARENT, parent)` [binds every part](#setting-a-parent-by-value).
See `KeyAssignmentTest.ac_wrt_69_an_expression_copies_every_key_part_or_names_the_rewrite`.

An `@Any`, or a key that references other attributes than the id, has no such paths. A generic parent, as `@ManyToOne
P parent` inside `@Embedded Place<Pair> spot`, can hide them from the query. Bind every foreign key column in a native
update in your transaction, with your mapped table and column names.

=== "Plain JPA"

    ```java
    em.createNativeQuery("update pair_holder set parent_a = :a, parent_b = :b where id = :id")
            .setParameter("a", 1L).setParameter("b", 2L).setParameter("id", 1L).executeUpdate();
    ```

=== "Spring repository"

    ```java
    @Modifying
    @Query(value = "update pair_holder set parent_a = :a, parent_b = :b where id = :id", nativeQuery = true)
    int changeParent(@Param("id") long id, @Param("a") long a, @Param("b") long b);

    // In the transactional service
    holders.changeParent(1L, 1L, 2L);
    ```

- **Check what the destination references.** Say `dest` joins the parent's unique columns `x` and `y` through
  `referencedColumnName`. A bulk copy can put the parent's id into those columns. Even copying from another
  association that joins `x` and `y` is refused. Use the native update.
- **Copy a local id.** On Hibernate 7 the source path must name a to-one of the updated row, directly or
  through embeddables only. Hibernate must report that it references the primary key and reads every id
  part from that row's own table. A join can skip a row with a NULL source and lose its other assignments.
  A treat, a path through another parent, an explicit join, a collection element, a join table, a secondary
  table, an inverse side, `@NotFound` or a missing source answer fails with `MQ1609`.
- **Return the parent entity.** An entity value (including a subclass), an entity parameter and a typed
  entity NULL also work on Hibernate 7. Other non-path expressions of that type pass the check, but Hibernate
  can reject a subquery, `coalesce`, `case`, `nullif` or a cast. Returning an id, another embeddable below
  the parent or `fk(path)` for a multi-column entity column is `MQ1609`.
- **Know what the check leaves to you.** If the two foreign keys share a column at different positions, MySQL can
  read the value it has just written. Write such a key with a native update. If another assignment of the same
  update joins, a row with a NULL source can be skipped whole. Return a stored entity: an unsaved one has no id
  to copy. With `JOINED` inheritance a key held by another table of the hierarchy can fail in the database.
- **Check single columns and unreported widths yourself.** Different references can store the wrong key.
  A one-column copy that joins can skip rows with a NULL source. See `ReferencedKeyCopyTest`.
- **Declare the column as the parent's entity.** A bulk `setExpression` of a composite parent declared by its id type
  is `MQ1001`.
- **An inverse side has no key to copy into.** It is `MQ1609` on both versions, since Hibernate would overwrite the
  row's own primary key. [Write the owning side](diagnostics.md#the-inverse-side-has-no-local-key).
- **A `@MapsId` parent is the row's own id.** Copying another parent onto it changes the row's id. This runs for
  a key of one column on every version, and for a composite one on Hibernate 7. Leave such a parent out of a copy
  unless you mean to move the row.
- **Without `model-query-hibernate` the copy is not checked.** Read the stored columns back.

See `TypeVariableWriteTest.ac_wrt_63_a_bulk_expression_cannot_repeat_one_part_of_the_key`, `InverseCopyTest` and
[conflict updates](inserts.md#when-a-parent-key-cannot-be-copied).

### Choosing rows

| Call | Meaning |
|---|---|
| `where(f -> ...)` | Rows matching the filters. If every filter is skipped, `build()` fails with `MQ1601`. |
| `whereKey(id)`, `whereKeys(ids)` | By the root entity's primary key. `whereKeys` drops duplicates and splits the list across statements to the vendor's limits. |
| `all()` | Every row. The only way to write the whole table; you cannot combine it with `where`. |

There is no accidental full-table write: a `where` that ends up empty is an error, never "everything".

### Joins in the filter

A bulk write has no joins, so when any filter needs one, the whole filter tree is rendered inside one correlated
`EXISTS` sub-query over the root. That keeps `not` and `or` meaning what they mean on a read. On MySQL, which cannot
read the target table of an `UPDATE` in a sub-query (error 1093), the engine selects the matching keys first and then
writes them in chunks; see [Vendor notes](vendors.md). `ChunkOptions.lockKeys()` selects those keys with a pessimistic
write lock.
For a custom predicate, see [which joins can change the matching keys](filters.md#custom-predicates-in-exists).

A filter on a to-one whose target is soft-deleted, or on Hibernate 7 has an `@SQLRestriction`, fails with `MQ1004`, by
its id or its entity, inside an `exists` too, and with `throughEntities()` too: Hibernate joins the target, so `isNull`
would miss the rows without one. Map a basic attribute of the same column (`insertable = false, updatable = false`) and
filter on that. A foreign key in a `@JoinTable` has no such attribute: read the keys with a query, then write with
`whereKeys`. Test:
`ForeignKeyWriteTest.ac_wrt_58_a_write_filter_on_a_soft_delete_to_one_is_mq1004_before_any_statement`.

### Optimistic locking

When the entity has a `@Version`, every update increments it unless you call `keepVersion()`. After `whereKey`, you
can call `expectVersion(version)` to add `AND version = ?`; zero affected rows then throws JPA's
`OptimisticLockException`. `expectVersion` on an entity without a `@Version` fails with `MQ1606`.

A row whose version is `NULL`, such as one written by a migration, keeps it `NULL` after a bulk update or a `doUpdate`,
so optimistic locking does not see that write. Fill the column first.

### Sequence values and other write expressions

`setExpression(column, ExpressionField)` writes an expression that reads no column and binds nothing, such as
`Expr.nextval` (R-WRT-53, `@Incubating`). It is evaluated per written row, so each row gets its own value, and a
chunked update's chunks take increasing values. The same overload exists on a conflict update, an insert-values and an
insert-select; see [Inserts](inserts.md#sequence-values).

```java
private static final ExpressionField<Counter, Long> SEQUENCE = Expr.nextval("tck_seq");

var numbered = ModelUpdate.builder(COUNTERS).primaryKey(PrimaryKey.of(ID))
        .setExpression(NEXT, SEQUENCE)
        .all()
        .chunked(ChunkOptions.size(2))
        .build();
```

=== "Plain JPA"

    ```java
    long rows = executor.update(numbered);
    ```

=== "Spring repository"

    ```java
    long rows = counterRows.update(numbered);
    ```

- An expression that reads a column or binds a value (`Expr.plus(COL, 1)`, `Expr.value(x)`, a raw operand such as the
  `1` of `Expr.plus(SEQUENCE, 1L)`) fails at the `setExpression` call with `MQ1613`; use `Expr.constant` for a fixed
  operand. A column-reading expression stays with the `(path, cb) -> ...` form.
- A converted column is `MQ1609` and `throughEntities()` is `MQ1610`, at `build()`, as for the other `setExpression`.
- On MySQL, which has no sequences, the update is `MQ1509` before the flush, a chunk's key select or any statement.

Test: `SequenceWriteTest.ac_wrt_46_a_chunked_update_writes_a_distinct_sequence_value_per_row_increasing_across_chunks`
in the TCK (AC-WRT-46).

## Deletes

```java
var drafts = QOrderView.delete()
        .where(f -> f.eq(QOrderView.STATUS, "DRAFT").lt(QOrderView.CREATED_AT, cutoff))
        .chunked(ChunkOptions.size(5_000))
        .build();
```

=== "Plain JPA"

    ```java
    long deleted = executor.delete(drafts);
    ```

=== "Spring repository"

    ```java
    long deleted = orders.delete(drafts);
    ```

`ModelDelete` has the same `where`, `whereKey(s)`, `all()` and `chunked(...)` options. A soft delete is an update
(`set(DELETED, true)`).

Suppose a restriction accepts only owners with a matching tag. Hibernate can remove the tags first, then
find no owners to delete. Even deleting by key repeats the restriction. For a multi-table bulk delete,
`MQ4022` stops the operation before any flush or SQL if a class restriction, discriminator formula or id
read includes a sub-query or its SQL is unavailable. Use `throughEntities()` or remove the sub-query.

Normally the same check covers enabled filters. With `commitEachChunk()`, the caller's manager flushes
first if it has joined a transaction. Each chunk checks its own filters before issuing SQL. A filter
refusal appears as the cause of `MQ2502` with the committed count and last key. Earlier chunks stay committed.

The check cannot see inside database functions. Without provider support it checks annotations, so it can
miss enabled filters and XML-only restrictions.

## Returning the changed rows

`updateReturning(update, returning)` and `deleteReturning(delete, returning)` run the write and hand back the rows it
changed as models, in one statement (R-WRT-50, `@Incubating`). `returning` is a `ModelQuery` over the same root that
supplies the selection and the mapper, exactly as for
[`persist(persist, returning)`](inserts.md#returning-a-model); its columns are read after the write, so an
update returns the new values and a delete the deleted rows.
If any entity in the hierarchy uses Hibernate's `@SoftDelete` or a separate collection table, `deleteReturning`
fails with `MQ4011` before flushing, so read the rows first and then call `delete`.
Bulk inserts into `@SoftDelete` entities follow the provider: Hibernate 6.6 and 7.4 leave the indicator column out,
so it needs a database default, with `insertReturning` as with `insert`.

```java
var update = ModelUpdate.builder(ITEM_ROWS).primaryKey(PrimaryKey.of(ITEM_ROW_ID))
        .set(ITEM_ROW_QUANTITY, 42).where(f -> f.eq(ITEM_ROW_ID, 3L)).build();
var delete = ModelDelete.builder(ITEM_ROWS).primaryKey(PrimaryKey.of(ITEM_ROW_ID))
        .where(f -> f.eq(ITEM_ROW_ID, 5L)).build();
```

=== "Plain JPA"

    ```java
    var returning = ITEM_ROW_RETURNING.build();
    List<ItemRow> updated = executor.updateReturning(update, returning);
    List<ItemRow> deleted = executor.deleteReturning(delete, returning);
    ```

=== "Spring repository"

    ```java
    var returning = ITEM_ROW_RETURNING.build();
    List<ItemRow> updated = items.updateReturning(update, returning);
    List<ItemRow> deleted = items.deleteReturning(delete, returning);
    ```

The order of the rows is unspecified, and they are held in memory, so this is not an export. H2 and PostgreSQL return
rows; MySQL does not, and a returning write there is `MQ4011` before any statement. A chunked write returns every row
once; `throughEntities()` and `commitEachChunk()` are `MQ1809`. `expectVersion` with no changed row still throws
`OptimisticLockException`. On the Spring repository a returning write always runs in one transaction, joined or opened.

Tested in the TCK (AC-WRT-42, AC-SPR-09) by
`ac_wrt_42_43_44_update_delete_and_insert_returning_return_the_written_rows_as_one_statement_each` in `BulkWriteTest`
and `ac_spr_09_update_returning_and_delete_returning_commit_through_the_repository_without_a_transaction` in
`ModelQueryRepositoryTest`.

## Transactions

A bulk write needs an active transaction: without one, `update` or `delete` fails with `MQ2501` naming the operation.
The exception is a write that commits each chunk itself.

### Chunked writes

`chunked(ChunkOptions.size(n))` selects the next `n` matching keys in primary-key order, writes them, and repeats
until a select returns fewer than `n` keys. The cursor only moves forward, so an update that leaves rows matching
cannot loop, and no row is written twice. The size is clamped to the vendor's limits; the default comes from
`ModelQueryConfig.bulkWriteChunkSize(int)` (`modelquery.bulk-write.chunk-size`, default 1000).

By default every chunk runs in your transaction. `ChunkOptions.size(n).commitEachChunk()` runs each chunk in a new
transaction, which keeps locks and undo logs short at the cost of atomicity. It is meant to run outside a transaction:
the row locks taken by the initial flush in your transaction would otherwise be held until it ends.

Committing each chunk needs a `ChunkTransactions` callback on `ModelQueryConfig` (`chunkTransactions(...)`), because the
library never starts a transaction itself. The Spring Boot starter provides one for every datasource. A plain-JPA
application writes its own: open an `EntityManager` on the given factory in a new transaction, run the chunk, commit.
Without one, `commitEachChunk()` fails with `MQ4004` before any statement runs.

If a chunk fails, a `ChunkedWriteException` (`MQ2502`) reports `committedRows()`, `lastCommittedKey()` and
`inDoubtKeys()` (the keys of a chunk whose commit outcome is unknown). Committed chunks stay committed. You can resume
with `chunked(options, startAfter)` after `lastCommittedKey()`. Re-running or resuming is only safe when the write is
idempotent: `total * 1.1` would apply again to rows already committed.

## The persistence context

Before its first statement a bulk write flushes the `EntityManager` when it is joined to a transaction, so pending
entity changes are written first and not overwritten later. After the last statement it clears the persistence
context by default (`PersistenceContextMode.CLEAR`, `modelquery.bulk-write.persistence-context=clear`).

!!! warning
    `CLEAR` detaches **every** managed entity, not just the root type, so a later change to any of them is silently
    not written. `KEEP` leaves the root's entities managed but stale; on an entity without a `@Version`, or with
    `keepVersion()`, flushing a stale entity writes its old values back over the bulk write. The root entity is also
    evicted from the second-level cache either way.

## Entity mode

`throughEntities()` on an update or a delete writes through the entities instead of one bulk statement, so the things a
bulk write skips run: `@PreUpdate`/`@PostUpdate`, `@PreRemove`/`@PostRemove`, the provider's event listeners (an audit
library such as Envers), Bean Validation, cascades (`REMOVE`, `orphanRemoval`), the mapping's `@SQLDelete`, and the
second-level cache, which the provider maintains, so nothing is evicted. The entity stays hidden: you still write a
model and filters, never the entity.

An entity-mode write is always chunked, with `ModelQueryConfig.bulkWriteChunkSize()` when you give no `chunked(...)`.
Each chunk selects its keys as a chunked write does, loads the chunk's entities with one query, sets the assignments (an
update) or calls `remove` (a delete), and flushes. The provider writes only the entities that changed. Test:
`EntityUpdateTest.ac_wrt_34_an_entity_mode_update_fires_callbacks_and_the_hibernate_listener_once_per_changed_row_only`:

```java
var update = ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(STATUS, "PAID")
        .where(f -> f.lte(ID, 4L)).throughEntities().build();
```

Row 2 of that test is already `PAID`, so it fires no callback and no statement, but it counts. Test:
`EntityDeleteTest.ac_wrt_35_an_entity_mode_delete_fires_remove_callbacks_and_the_hibernate_listener_once_per_row`:

```java
var delete = ModelDelete.builder(ROOT).primaryKey(PrimaryKey.of(ID)).where(f -> f.lte(ID, 3L))
        .throughEntities().build();
```

What differs from a bulk write:

- The returned count is the entities matched, not the rows the provider wrote; a delete may remove more rows than it
  counts, through a cascade.
- `keepVersion()`, `expectVersion(v)` and `setExpression` cannot be honoured on entities: an update combining one with
  `throughEntities()`, in any order, throws `MQ1610` at `build()`; a delete has no such option. The provider checks
  and increments a `@Version`, and an `OptimisticLockException` reaches you as it is, or inside a
  `ChunkedWriteException` under `commitEachChunk()`.
- It needs a transaction (`MQ2501` without one) unless it commits each chunk. A resume after a `ChunkedWriteException`
  works as for a chunked write. Test:
  `EntityUpdateTest.ac_wrt_36_commit_each_chunk_resumes_from_chunked_write_exception_after_an_optimistic_lock_failure`.
- Under `PersistenceContextMode.CLEAR` the context is cleared right after your pending changes are flushed and after
  each chunk, so it holds at most one chunk of entities; test:
  `EntityUpdateTest.ac_wrt_36_each_chunk_loads_with_one_select_and_clear_holds_at_most_one_chunk_of_entities`.
  Under `KEEP` an update leaves every entity it loaded managed and current, and the context grows with every matched
  row; a delete leaves none of its removed entities managed, since the flush detaches them.
- A row your context held as an uninitialised proxy, from `em.getReference` or a lazy to-one, is written like any
  other: under `CLEAR` the clear before the first chunk drops the proxy, and under `KEEP` the engine unwraps it through
  the provider. A provider with no `EntityWriteSupport` cannot unwrap it, and the update throws `MQ2503` before it
  changes the chunk. Test:
  `EntityUpdateTest.ac_wrt_34_an_entity_mode_update_writes_a_row_the_context_held_as_a_proxy_under_clear_and_keep`.
- Each attribute is set through the provider's own attribute access, `model-query-hibernate`'s with Hibernate, so a
  bytecode-enhanced entity's dirty tracking sees the change. Without one, the engine sets the field by reflection, which
  enhanced or woven change tracking does not see, so the flush may write nothing. Test:
  `EntityUpdateTest.ac_wrt_34_an_entity_mode_update_writes_a_bytecode_enhanced_entity_through_its_dirty_tracking`.
- The mapping's own write rules hold, as for any entity change: an attribute mapped `@Column(updatable = false)`, or
  any attribute of a Hibernate `@Immutable` entity, a write assignment's included, is written by a bulk update but not
  by entity mode, and the count still counts the row.
- The query timeout applies to the key select and the load, not to the flush.
- It costs a key select and a load per chunk, then one `UPDATE` or `DELETE` statement per changed or removed entity at
  the flush, so use it where the callbacks or audit matter, and a bulk write where they do not. There is no entity mode
  for inserts: `persist` in a loop fires the same listeners.

## Write assignments

A server-set column, such as an updated-at stamp or an audit user, is easy to forget on one write among many. A
`WriteAssignment` names the attribute once per entity, on the `ModelQueryConfig`, and every write of that entity applies
it. Test: `WriteAssignmentTest.ac_wrt_39_a_bulk_update_sets_its_update_assignments_after_its_own_values_and_no_insert_one`:

```java
ModelQueryConfig.defaults().writeAssignments(List.of(
        WriteAssignment.of(InsAuditedBase.class, "createdBy", String.class, WriteKind.INSERT, created),
        WriteAssignment.of(InsAuditedBase.class, "updatedBy", String.class, WriteKind.INSERT_AND_UPDATE,
                updated),
        WriteAssignment.of(InsAuditedEntity.class, "stamp.touchedBy", String.class, WriteKind.UPDATE,
                touched),
        WriteAssignment.of(InsAuditedEntity.class, "callbackBy", String.class,
                WriteKind.INSERT_AND_UPDATE, written),
        WriteAssignment.of(InsSourceEntity.class, "code", String.class, WriteKind.INSERT_AND_UPDATE,
                () -> "never")));
```

`WriteAssignment.of(entity, attribute, type, kind, supplier)` names an entity class, a dot-separated path to a basic
attribute (through embeddables), the attribute's type and a supplier. It applies to the class and its subclasses, so one
on a `@MappedSuperclass` covers every entity extending it. One naming a subclass of a write's root, such as
`CardPayment` under a `Payment` root, is `MQ1611`: that write reaches every subclass's rows, so name the root or a
superclass. Under Spring Boot, declare each as a bean and the starter
hands them to the config of every datasource.

| `WriteKind` | Applied by |
|---|---|
| `INSERT` | insert-values, insert-select, `persist` |
| `UPDATE` | bulk update (chunked and entity mode), the `doUpdate` branch of a conflict clause |
| `INSERT_AND_UPDATE` | both lists above |

Deletes and `doNothing` apply none.

- The supplier is called once per write execution, so every chunk and row of one write gets the same value, and again
  on a resume. It may be called from several threads, so keep it thread-safe; a `Clock` keeps tests deterministic.
- An explicit `set`, `setNull` or change-set field for the same attribute wins, and the assignment is skipped.
- In a bulk update an assignment is one more bound `set` after your own; an update with nothing else to write stays a
  no-op.
- Under `persist` and entity mode the value is set on the entity before the flush, so an entity callback that sets the
  same attribute runs after it and wins. In an entity-mode update an `UPDATE` assignment dirties a matched row only
  where its value differs from the loaded one: a row already holding the value is not written and fires no update
  callback, and the count still counts it.
- The path is checked on the first write per entity and factory, before any statement: an unknown path, an id, a
  `@Version`, a collection, a to-one, a whole embeddable, overlapping kinds for one path, or a strict subclass of the
  root is `MQ1611`; a type the
  attribute cannot take, or a supplier returning `null` or the wrong type, is `MQ1612`.
- Declare a `java.util.Date` attribute's assignment as `Date.class`: the value is written as the `DATE`, `TIME` or
  `TIMESTAMP` the attribute is stored as.
