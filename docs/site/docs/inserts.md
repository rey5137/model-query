# Inserts

!!! warning "Incubating"
    Inserts are new in 0.3.0 and `@Incubating`, like the other [bulk writes](bulk-writes.md): complete and tested, but
    their API may still change in a minor release. See [API stability](stability.md).

Four calls write new rows, each one statement per chunk and none of them an entity write except `persist`:

| Call | Use it for |
|---|---|
| `insert(ModelInsert)` with a select source | Insert-select: write the rows a query returns, into another table. |
| `insert(ModelInsert)` with rows | Insert-values: write rows you hold, as multi-row `VALUES` statements. |
| `insertReturningKeys(ValuesInsert)` | Insert-values that gives back the generated keys, in row order. |
| `persist(ModelPersist)` | One row through JPA, with its lifecycle callbacks; the only portable way to get an `IDENTITY` key. |

Every example below is copied from a test that runs; each block names its test. Like update and delete, an insert
never loads an entity, and the persistence-context rules are those of [Bulk writes](bulk-writes.md): the context is
flushed first and cleared afterwards unless you ask for `PersistenceContextMode.KEEP`.

## Insert models

An **insert model** lists the attributes of an entity a row writes (`@InsertModel`, with the processor generating
`QNewBook.insert(rows)` and `QNewBook.persist(row)`; see the processor guide). Attributes it leaves out take the
database default under `insert`, and the value the no-argument constructor gives under `persist`. When the entity's id
has no generator the model names it; when it has one the model leaves it out. Values pass through the column's
converter and are always bind parameters.

A screen that also reads the row can skip the second model: see
[One model for reading and creating](models.md#one-model-for-reading-and-creating).

## When an insert would lose values

A bulk insert into a concrete `TABLE_PER_CLASS` parent with subclasses can report one row and
store only its id. Hibernate 7 does this where it inserts through a temporary table, its default on H2
and MySQL. Both `code` and `description` in the parent row below were null there. Model Query refuses
such an insert with `MQ1805` before flushing and names a column that would be lost. The same check
covers insert-select and both conflict actions, even if the row already exists. An entity with a
`@Version` is refused even when the insert names only the id, because the version would be lost too.

Hibernate 6.6 stores every value, and so does Hibernate 7 on PostgreSQL by default, so the insert runs there.
The check follows the strategy Hibernate uses, including one you set with `hibernate.query.insert_strategy`.
It cannot tell for a strategy class of your own or without `model-query-hibernate`. Check the stored columns then.
On Hibernate 6.6 with H2 or MySQL, a `doUpdate` into such a parent that sets a value of yours fails inside
Hibernate ("not bound") and stores nothing. Update first and insert if no row changed, as
[below](#when-an-upsert-would-skip-a-column).

Here `PARENT` and `LEAF` are insert columns for the same row model on the parent and a concrete leaf.

```java
var row = new Row(1L, "A", "first");
var insert = ValuesInsert.builder(PARENT, Long.class, List.of(row)).build();
```

=== "Plain JPA"

    ```java
    parents.insert(insert); // MQ1805 on Hibernate 7 with H2 or MySQL
    ```

=== "Spring repository"

    ```java
    parentRepository.insert(insert); // MQ1805 on Hibernate 7 with H2 or MySQL
    ```

To store a concrete parent, use `persist`. If the intended entity is a leaf written through one table,
insert that leaf directly. These examples store two distinct rows.

=== "Plain JPA"

    ```java
    Long key = parents.persist(ModelPersist.of(PARENT, Long.class, row));
    var leaf = new Row(2L, "B", "second");
    leaves.insert(ValuesInsert.builder(LEAF, Long.class, List.of(leaf)).build());
    ```

=== "Spring repository"

    ```java
    Long key = parentRepository.persist(ModelPersist.of(PARENT, Long.class, row));
    var leaf = new Row(2L, "B", "second");
    leafRepository.insert(ValuesInsert.builder(LEAF, Long.class, List.of(leaf)).build());
    ```

For a concrete entity written through several tables (`JOINED`, a secondary table or a to-one
join table), a bulk insert is refused on every setup. Use `persist`. A bulk insert writes the attributes
you name and skips entity callbacks and cascades.

See `MultiTableInsertTest.ac_wrt_65_persist_the_parent_or_insert_the_leaf_to_store_every_named_value`.

### When an upsert would skip a column

On PostgreSQL, `doUpdate` into the same `TABLE_PER_CLASS` parent fails with `MQ1804` when it assigns a column the
insert leaves out. Hibernate 6.6 and 7 keep only the assignments of inserted columns, so the existing row would keep
its old `description` with no error. This includes a [write assignment](bulk-writes.md#write-assignments) the executor
adds on updates. The version increment is never skipped.

Here `PARTIAL` holds `ID` and `CODE`, and `PARENT` holds `DESCRIPTION` too.

```java
var refused = ValuesInsert.builder(PARTIAL, Long.class, List.of(row))
        .onConflict(ID).doUpdate(u -> u.set(DESCRIPTION, "on update")).build();
```

There are two rewrites. If a new row may store a value in that column, add it to the insert with the value
a new row should have. **This changes what a new row stores.** A column filled by a database default would get
your value instead. With `row = new Row(12L, "other", "on insert")`, an existing row 12 gets
`on update` and a new one gets `on insert`.

=== "Plain JPA"

    ```java
    parents.insert(ValuesInsert.builder(PARENT, Long.class, List.of(row))
            .onConflict(ID).doUpdate(u -> u.set(DESCRIPTION, "on update")).build());
    ```

=== "Spring repository"

    ```java
    parentRepository.insert(ValuesInsert.builder(PARENT, Long.class, List.of(row))
            .onConflict(ID).doUpdate(u -> u.set(DESCRIPTION, "on update")).build());
    ```

Otherwise update the row first and insert it if no row changed. A missing row takes two statements, so
concurrent writers can race to insert it.

=== "Plain JPA"

    ```java
    var update = ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID))
            .set(DESCRIPTION, "on update").where(f -> f.eq(ID, row.id())).build();
    if (parents.update(update) == 0) {
        parents.insert(ValuesInsert.builder(PARTIAL, Long.class, List.of(row)).build());
    }
    ```

=== "Spring repository"

    ```java
    var update = ModelUpdate.builder(PARENTS).primaryKey(PrimaryKey.of(ID))
            .set(DESCRIPTION, "on update").where(f -> f.eq(ID, row.id())).build();
    if (parentRepository.update(update) == 0) {
        parentRepository.insert(ValuesInsert.builder(PARTIAL, Long.class, List.of(row)).build());
    }
    ```

See `MultiTableInsertTest.ac_wrt_69_id_only_and_named_writes_share_no_path_facts`.

### When the target is abstract

An abstract class cannot have instances, so `persist` always refuses it with `MQ1805`. A bulk insert is
refused too where the stored row would name no concrete class: every later read of that row would fail.

```java
var insert = ValuesInsert.builder(ABSTRACT_COLUMNS, Long.class, List.of(row)).build(); // the abstract root
```

=== "Plain JPA"

    ```java
    roots.insert(insert); // MQ1805
    leaves.insert(ValuesInsert.builder(LEAF_COLUMNS, Long.class, List.of(row)).build());
    ```

=== "Spring repository"

    ```java
    rootRepository.insert(insert); // MQ1805
    leafRepository.insert(ValuesInsert.builder(LEAF_COLUMNS, Long.class, List.of(row)).build());
    ```

Choose the concrete subclass that should own the row.
Insert that subclass if it writes one table, or call `persist` on that subclass if it writes several.

**A `SINGLE_TABLE` root with `@DiscriminatorFormula` can be inserted**, because the row's own values pick the
class. The library does not evaluate the formula. If your values give no mapped class, the row is stored and
every read of it fails. With `case when code='kid' then 'leaf' else 'unknown' end`, a row with code `kid` reads
back as the leaf and one with code `other` cannot be read.

Hibernate 6.6 and 7.4 fail on `doUpdate` for a `SINGLE_TABLE` subclass. Update the concrete subclass
by key first. If no row changed, insert the new row or use `persist` on the subclass. This takes
two statements for a missing row, so concurrent writers can race to insert it.

See `ac_wrt_65_ac_err_06_create_the_concrete_subclass_and_modify_it_through_the_abstract_root` and
`ac_wrt_69_the_formula_selects_a_concrete_type_but_persist_needs_one_up_front` in `MultiTableInsertTest`.

## Insert-select

`ModelInsert.select(columns, sourceRoot)` maps source columns, which may sit on joins and to-many paths, onto the
target's columns. It writes exactly the rows the equivalent `list` would return, duplicates from a to-many join
included. Test: `InsertSelectTest.ac_wrt_21_an_insert_select_writes_the_rows_the_list_returns_with_joined_and_to_many_columns`.

```java
var insert = ModelInsert.select(ARCHIVE_COLUMNS, ORDERS)
        .map(ARCHIVE_ID, LINE_ITEM_ID)
        .map(ARCHIVE_ORDER_ID, LINE_ORDER_ID)
        .map(ARCHIVE_CUSTOMER, LINE_CUSTOMER_ID)
        .map(ARCHIVE_STATUS, LINE_STATUS)
        .map(ARCHIVE_CUSTOMER_NAME, LINE_CUSTOMER_NAME)
        .map(ARCHIVE_PRODUCT, LINE_PRODUCT)
        .set(ARCHIVED_BY, "tck")            // a constant for a column the model leaves out
        .where(PAID_IN_DE)
        .build();
```

=== "Plain JPA"

    ```java
    long written = executor.insert(insert);
    ```

=== "Spring repository"

    ```java
    long written = archives.insert(insert);
    ```

#### Copying a foreign key

An insert-select `map` between two to-ones typed as their entity copies the stored foreign key.
In `ToOneKeyWriteTest`, `agent` stores the buyer's code and `place.buyer` stores the buyer's id.
Mapping `agent` to `place.buyer` fails with `MQ1801`. Using the code as an id can select a different
buyer. Map `buyer` to `place.buyer` to copy the ids `2`, `null` and `99`, or map `agent` to
`place.agent` to copy the codes `1`, `null` and `99`.

You can also map basic columns that hold the same key. The id may be in a `JOINED` parent's table.
Matching explicit `referencedColumnName`s on the attributes' own `@JoinColumn`s also work.
The names must match exactly, including case and quotes.

When the provider reports a join for the id, the check refuses a `@JoinTable` or `@JoinFormula`
source or a source whose `@AssociationOverride` changes the reference. The same applies to a
secondary table without matching explicit names. These copies can fail with `MQ1801` even when
both sides store the same value. A join to read the id does not tell you whether the keys differ.

When the message names a basic attribute the target key references, LEFT join the source
association and map that attribute from the joined row. This works even with a join table.
In `ToOneKeyWriteTest`, joining `Draft.tabled` and mapping the joined buyer's `id` to
`place.buyer` inserts all three rows with keys `2`, `null` and `null`. A missing target gives
a null key. Use this only when that is the intended result.

If the provider always joins the target or one inside its key, or cannot identify a single
basic attribute to map, use a parameterized native insert-select that copies every foreign key
column directly from the source row. In `NestedKeyTest`, this preserves both a customer code
of `108` in a derived key and a key of `9` pointing to a soft-deleted row.

A missing answer from the provider alone does not block the copy. With partial answers, check
that the stored keys mean the same thing. Two different explicit column lists can still fail.
A whole embeddable is checked at each nested to-one. An override that changes the reference can
make the copy unsafe. Map the attributes individually in that case. These checks also apply to
a `map` of an `@EmbeddedId` to a to-one by that id. For the other direction, read the id past a
join of the to-one. See `ToOneKeyWriteTest` and `ForeignKeyCopyWriteTest`.

An insert-select `map` from a `@NotFound` to-one, or from the inverse side of a one-to-one, fails with `MQ1801` when
both columns are typed as the entity: the provider joins the target, so the rows without one would not be copied. Map a
basic attribute of the same column instead. Test:
`ToOneKeyWriteTest.ac_wrt_57_an_insert_select_from_the_foreign_key_column_itself_copies_every_row`.

### Chunked

Add `chunked(ChunkOptions)` to write in key-first chunks over the distinct source ids, so each source row is written
once. Test: `InsertSelectTest.ac_wrt_21_a_chunked_insert_select_over_a_separate_target_writes_each_source_row_once`.

=== "Plain JPA"

    ```java
    var chunked = insertSelect.chunked(ChunkOptions.size(5)).build();   // the builder above, before build()
    long written = executor.insert(chunked);
    ```

=== "Spring repository"

    ```java
    var chunked = insertSelect.chunked(ChunkOptions.size(5)).build();   // the builder above, before build()
    long written = archives.insert(chunked);
    ```

If the target overlaps the source (the same entity or a shared table), the provider cannot name the tables, or the
source joins through a link or collection table (a `@ManyToMany`, an `@ElementCollection`, or a `@OneToMany` over a
join table), a chunked insert-select fails with `MQ1806` before the flush; guard such a copy with `notExists` over the
target, or leave it unchunked. A `@OneToMany` with `mappedBy` or a join column, and any to-one join, stay allowed. Test: `InsertSelectTest.ac_wrt_21_a_chunked_insert_select_over_its_own_entity_or_a_shared_table_throws_mq1806_before_the_flush`.
The database copies stored values, so both columns of a `map` must be
[stored alike](filters.md#columns-stored-alike), their `@Temporal` type included, or `build()` fails with `MQ1801`. Map
a column stored alike instead; a copy has no escape hatch. Test:
`InsertSelectTest.ac_wrt_49_columns_stored_alike_copy_and_read_back_and_a_refused_map_runs_no_statement`.

An insert-select needs a generator Hibernate renders inline: a pooled sequence or a `JOINED` root fails with `MQ1805`.

## Insert-values

`ValuesInsert.builder(columns, keyType, rows)` writes the rows you hold, in list order. Rows per statement stay within
the vendor's bind and `VALUES` limits. An empty list runs no SQL. Test:
`InsertValuesTest.ac_wrt_22_insert_values_with_an_assigned_id_a_converter_a_to_one_by_id_and_a_set_constant_round_trips`.

=== "Plain JPA"

    ```java
    var insert = ValuesInsert.builder(NEW_ARCHIVE, Long.class, rows).set(ARCHIVED_BY, "tck").build();
    long written = executor.insert(insert);
    ```

=== "Spring repository"

    ```java
    var insert = ValuesInsert.builder(NEW_ARCHIVE, Long.class, rows).set(ARCHIVED_BY, "tck").build();
    long written = archives.insert(insert);
    ```

For a to-one written by id, the insert binds the id directly. A composite id
(`@IdClass` or `@EmbeddedId`) normally binds one value per part. An unsplit id counts as one bind.
A to-one written by id with a `referencedColumnName` outside the id fails with `MQ1801`.
Write the attribute it references
(`byCode.code`). Test: `ToOneByIdWriteTest.ac_wrt_57_an_insert_writes_a_to_one_by_id_or_by_its_entity`.

### Supplying the whole parent key

Rows, constants and `doUpdate` can supply a composite parent key inside a SQL struct. Hibernate cannot insert one
inside JSON or another document, and the database rejects the statement. In `doUpdate`,
[assign each id attribute](diagnostics.md#the-key-is-inside-json-or-another-document) there.

The insert checks every value before the first chunk, even if a conflict would skip the insert.
This includes a constant in an insert-select. In this example `rows` supplies the order id alone.
A generic parent declared as `Object` can leave no writable parts (`MQ1801`). Bind the actual id type
to write both columns. Use the same typed column in `doUpdate` (`MQ1804`), including for `setNull`.

=== "Plain JPA"

    ```java
    var key = new PairKey(1L, 2L);
    executor.insert(rows.set(UNTYPED_PARENT, key).build()); // refused
    executor.insert(rows.set(PARENT_ID, key).build());
    ```

=== "Spring repository"

    ```java
    var key = new PairKey(1L, 2L);
    orders.insert(rows.set(UNTYPED_PARENT, key).build()); // refused
    orders.insert(rows.set(PARENT_ID, key).build());
    ```

For a key made of several other attributes, use an entity-typed column inside an embeddable.
Here `PARENT` is declared with `"spot.parent"` and `Parent.class`. Pass a parent that **holds a value for
every attribute the key references**. An instance with only its id set (`idOnly`) lacks the other
attributes. Use `find` or set those attributes yourself. A complete detached or transient instance works.
Hibernate accepts a null alternate attribute read from a loaded, managed parent. On a detached or
transient parent it counts as missing. This applies even inside an embedded id or another whole value.
An ordinary reference to a primary key needs no load. See the [limits for proxies, primitive zero and
lazy attributes](bulk-writes.md#setting-a-parent-by-value).

A missing attribute fails with `MQ1801` in a row or constant and `MQ1804` in `doUpdate`. What
`setExpression` returns [is not checked](bulk-writes.md#setting-a-parent-by-value) for this. For a
to-one of the root on the parent's id, an insert and `doUpdate` assign the id, so pass the id through
a column of its type and not a loaded parent. The check runs before SQL even if the incoming row would insert without a conflict. The same definition could
store the wrong key on a conflict. In the examples below, skip the refused call and run the replacement.
A null needs no target. For a non-null value at the root, or if all referenced columns resolve to one
embedded attribute of the target, supply all key columns in a parameterized native statement.

=== "Plain JPA"

    ```java
    var conflict = rows.onConflict(ID);
    executor.insert(conflict.doUpdate(u -> u.set(PARENT, idOnly)).build()); // refused
    var parent = em.find(Parent.class, 8L);
    executor.insert(conflict.doUpdate(u -> u.set(PARENT, parent)).build());
    ```

=== "Spring repository"

    ```java
    var conflict = rows.onConflict(ID);
    orders.insert(conflict.doUpdate(u -> u.set(PARENT, idOnly)).build()); // refused
    var parent = em.find(Parent.class, 8L);
    orders.insert(conflict.doUpdate(u -> u.set(PARENT, parent)).build());
    ```

See [key checks and native rewrites](diagnostics.md#writing-a-to-one-by-value),
`OrdinaryValueTest`, `ValueKeyTest` and `HeldValueWriteTest`.

### Returning keys

`insertReturningKeys` takes a `ValuesInsert` and returns the keys in row order. The keys are drawn before the insert,
so it works for pooled and database sequences, tables and UUIDs; an `IDENTITY` or assigned id, or a `K` that is not
the id's type, fails with `MQ1807` (use `persist` for `IDENTITY`). It cannot be combined with a conflict clause (it does not
compile) or `commitEachChunk()` (`MQ1801`). Test:
`InsertValuesTest.ac_wrt_23_insert_returning_keys_returns_drawn_keys_that_read_back_each_row_by_index`.

=== "Plain JPA"

    ```java
    var insert = ValuesInsert.builder(CODED, Long.class, rows).chunked(ChunkOptions.size(2)).build();
    List<Long> keys = executor.insertReturningKeys(insert);
    ```

=== "Spring repository"

    ```java
    var insert = ValuesInsert.builder(CODED, Long.class, rows).chunked(ChunkOptions.size(2)).build();
    List<Long> keys = coded.insertReturningKeys(insert);
    ```

### Chunks and failures

`ChunkOptions.commitEachChunk()` commits each chunk on its own. When one fails, `ChunkedWriteException` reports
`committedRows()`, `nextRowIndex()` to resume from, and `inDoubtRowCount()`. Test:
`InsertValuesTest.ac_wrt_26_a_per_chunk_insert_values_failure_reports_committed_rows_and_the_next_row_index`.

```java
var insert = ValuesInsert.builder(BARE_ARCHIVE, Long.class, bareRows(7))
        .chunked(ChunkOptions.size(2).commitEachChunk()).build();
// the third chunk fails:
assertThat(failure[0].committedRows()).isEqualTo(4);
assertThat(failure[0].nextRowIndex()).hasValue(4);
```

## Conflict clauses

`onConflict(columns...)` makes an insert-values conditional: one statement per chunk, and a conflict is detected on the
named key, which must be the id, a natural id or a declared unique constraint in the mapping (`MQ1804` otherwise).
The key is trusted from the mapping, so the database must enforce it: `MERGE` vendors (H2, Oracle, SQL Server) and MySQL with `anyUniqueKey()` do not detect a key the schema does not enforce, and would update every matching row or insert duplicates. It is offered on insert-values only; an insert-select guards with `notExists`. Two rows of one call that share a conflict key throw `MQ1808` at `build()`; keys are compared after conversion, and `1.0` is the same key as `1.00`. The count returned
is the vendor's:
MySQL counts a skipped or changed row differently from PostgreSQL and H2, and the tests pin each.

### `doNothing`

Test: `InsertConflictTest.ac_wrt_25_do_nothing_skips_a_conflicting_row_counting_as_the_vendor_does`.

```java
var insert = ValuesInsert.builder(NAMED, Long.class, List.of(new Named(2L, "c2", "X2"),
        new Named(3L, "c3", "N3"))).onConflict(ID).doNothing().anyUniqueKey().build();
```

Where the provider does not render `doNothing` (H2 on Hibernate 6.6), the first execution fails with `MQ1804`.

### `doUpdate`

`doUpdate` assigns with `setFromRow` (the incoming value), `set`, or `setNull`, optionally limited by one `where`; the
`@Version` is incremented unless `keepVersion()`, and one that is `NULL` stays `NULL`
([optimistic locking](bulk-writes.md#optimistic-locking)). A to-one and its target's id (`customer` and `customer.id`)
are one column: assigning both, or one when the other is a key column, is `MQ1804`, and so is an embeddable with one of
its attributes. An assignment through a to-one must name a foreign key column of the written table: `parent.status` is
`MQ1002`, as is a column that only a subclass of the entity declares, and a to-one mapped by `referencedColumnName` to
another column than the id is `MQ1804` when assigned by id. Assign the referenced attribute (`byCode.code`).
On both versions, a `setExpression` of a to-one with several key columns is `MQ1804` unless the assignment
renders through a root embedded id. [Assign the id attributes one by one](#when-a-parent-key-cannot-be-copied).
With a `where`,
`setFromRow` of a to-one inside an embeddable, typed as its entity, is `MQ1804` unless its foreign key holds the
target's id: use `set`. A `where` may read one assigned column. Assigning a whole embeddable, or a to-one whose foreign
key has several columns, writes several columns, so a `where` that reads any of them is `MQ1804`: assign the attributes
one by one (`spot.x` and `spot.y`, not `spot`) and read at most one of them, or filter on another column.
In an embeddable that a mapped superclass declares by a type variable (`@Embedded S spot`), assign a to-one by its
entity or name the referenced attribute, such as `spot.owner.id` or `spot.byCode.code`.

The provider checks each path through a to-one twice when it appears on both sides of an upsert.
For example, a nested `@NotFound` order can write the correct key in `doUpdate` but the root id
on insert. The destination check covers rows, constants, expressions, `map`, `setFromRow` and
`setNull`, even on a conflict miss or with `doNothing`. A plain row column with no value in any row
writes nothing and is not refused. A reported mismatch fails before SQL with
`MQ1801` for inserts or `MQ1002` across a to-one on conflict. A joined entity part of a local key
keeps `MQ1804`. See [writing through a to-one](diagnostics.md#writing-through-a-to-one).
A key held by a join formula, a join table or the target's side has no column in the row, so a path
through it is refused too. In a JSON embeddable `doUpdate` can set one key member. An insert cannot.
If the provider cannot tell, the destination check allows the path. Verify the id and key columns
on both a hit and a miss.
Past a to-one, pass a to-one's entity, not its id
([examples](diagnostics.md#a-to-one-past-another-to-one)).

Test:
`InsertConflictTest.ac_wrt_25_do_update_from_the_row_where_the_stored_row_matches_increments_the_version`.

```java
var insert = ValuesInsert.builder(NAMED, Long.class, List.of(new Named(1L, "c1", "Y1"),
                new Named(2L, "c2", "Y2"), new Named(3L, "c3", "N3")))
        .onConflict(ID).doUpdate(u -> u.setFromRow(NAME).where(f -> f.eq(NAME, "N2"))).anyUniqueKey().build();
```

Test: `InsertConflictTest.ac_wrt_25_do_update_sets_a_value_or_null_on_a_unique_column_conflict_and_keep_version_keeps_it`.

```java
var kept = ValuesInsert.builder(NAMED, Long.class, rows)
        .onConflict(CODE).doUpdate(u -> u.set(NAME, "Z")).keepVersion().anyUniqueKey().build();
var nulled = ValuesInsert.builder(NAMED, Long.class, rows.subList(0, 1))
        .onConflict(CODE).doUpdate(u -> u.setNull(NAME)).anyUniqueKey().build();
```

### `anyUniqueKey()`

MySQL and MariaDB detect a conflict on any unique key, not the one you named. So the named key is honoured or the call
fails: on those vendors a conflict clause without `anyUniqueKey()` throws `MQ1804` before any statement, and with it
you state that any unique key may trigger the clause. Test:
`InsertConflictTest.ac_wrt_25_mysql_without_any_unique_key_throws_mq1804_before_any_statement`.

### `conflictUpdateWhereOnAssignedColumns`

A `where` that reads two or more columns the update assigns is refused with `MQ1804` by default, because vendors
disagree on whether the filter sees the stored or the new value. The executor option
`ModelQueryConfig.conflictUpdateWhereOnAssignedColumns(true)` allows it where the filter reads the stored row, and a
vendor that cannot (MySQL) still throws `MQ1804`. Tests:
`InsertConflictTest.ac_wrt_25_a_where_reading_two_assigned_columns_throws_mq1804_by_default_on_every_vendor` and
`InsertConflictTest.ac_wrt_25_with_the_option_a_where_reading_two_assigned_columns_reads_the_stored_row_or_throws_mq1804`.

The predicate counts the actual key columns even for a generic parent or an association override.
Here the parent uses two columns. Reading it while clearing it raises `MQ1804` by default.
If the actual condition is that the conflict belongs to order 7, filter on the unassigned id.
To preserve a condition on the stored parent use the option above on a supported vendor.

=== "Plain JPA"

    ```java
    var conflict = rows.onConflict(ID);
    executor.insert(conflict.doUpdate(u -> u.setNull(PARENT)
            .where(f -> f.isNotNull(PARENT))).build()); // refused
    executor.insert(conflict.doUpdate(u -> u.setNull(PARENT)
            .where(f -> f.eq(ID, 7L))).build());
    ```

=== "Spring repository"

    ```java
    var conflict = rows.onConflict(ID);
    orders.insert(conflict.doUpdate(u -> u.setNull(PARENT)
            .where(f -> f.isNotNull(PARENT))).build()); // refused
    orders.insert(conflict.doUpdate(u -> u.setNull(PARENT)
            .where(f -> f.eq(ID, 7L))).build());
    ```

See `OrdinaryValueTest.ac_wrt_64_where_counts_the_key_columns_without_changing_the_bind_budget`.

```java
var config = ModelQueryConfig.defaults().conflictUpdateWhereOnAssignedColumns(true);
var insert = ValuesInsert.builder(NAMED, Long.class, List.of(new Named(1L, "c1x", "Y1"),
                new Named(2L, "c2x", "X2"), new Named(3L, "c3", "N3")))
        .onConflict(ID).doUpdate(u -> u.setFromRow(CODE, NAME).where(f -> f.eq(CODE, "c2").eq(NAME, "N2")))
        .anyUniqueKey().build();
```

### `setExpression`

`setExpression(column, (stored, incoming, cb) -> ...)` computes an assigned value from the stored row and the incoming
(`excluded`) row, as `ModelUpdate.setExpression` does for one path (R-WRT-51, `@Incubating`). Your function is called
once for each statement, not for each row. It renders before the other assignments, so the expression reads the stored
value rather than one an earlier assignment wrote; a column with a `ColumnConverter` is `MQ1609`. Test: `ac_wrt_44_a_conflict_set_expression_renders_before_the_other_assignments` in
`InsertConflictTest`.

```java
var insert = ValuesInsert.builder(NAMED, Long.class, List.of(new Named(1L, "c1", "IN")))
        .onConflict(ID).doUpdate(u -> u.set(CODE, "x")
                .setExpression(NAME, (stored, incoming, cb) -> cb.concat(stored, incoming)))
        .anyUniqueKey().build();
```

#### When a parent key cannot be copied

I got `MQ1804` on `setExpression(DEST, ...)` in a conflict update. How do I keep every part of the key?

Suppose a holder has two parents of one type, `dest` and `source`, and the key has the parts `a`, `b` and `c`.
On a conflict the row should take `source` as its new `dest`. Hibernate 6 writes the first part of `source` into
every column of `dest`, so a `source` of `(4, 5, 6)` would link the row to `(4, 4, 4)`. The library refuses the
assignment on both versions before it flushes pending changes or draws a sequence value. The mapping
determines the refusal. The function runs once per statement for an accepted assignment.

```java
var values = ValuesInsert.builder(columns, Long.class, List.of(7L)).onConflict(ID);
var refused = values.doUpdate(u -> u.setExpression(DEST,
        (stored, incoming, cb) -> stored.getParentPath().get("source"))).build(); // MQ1804 on both versions
```

Assign each id attribute. This works on both versions. `DEST_A` to `DEST_C` name `dest.a` to `dest.c`, and
`source("a")` is `(stored, incoming, cb) -> stored.getParentPath().getParentPath().get("source").get("a")`.

```java
var insert = values.doUpdate(u -> u.setExpression(DEST_A, source("a"))
        .setExpression(DEST_B, source("b"))
        .setExpression(DEST_C, source("c"))).build();
```

=== "Plain JPA"

    ```java
    ModelQueryExecutor.create(em, Holder.class, ModelQueryConfig.defaults()).insert(insert);
    ```

=== "Spring repository"

    ```java
    holders.insert(insert);
    ```

`setFromRow(PARENT)` already writes each id attribute of an ordinary composite key. It is refused where
the attributes are out of reach:

- A generic parent (`@ManyToOne P parent`) with a reported multi-column key that cannot be split. Use
  `set(PARENT, parent)` with the parent's entity. It applies to every conflict in the call, so group rows by
  parent when their parents differ.
- A key whose columns reference other attributes than the id, on both versions. Inside an embeddable use
  `set(PARENT, parent)` with a parent that holds a value for every attribute the key references. Use `find` or supply
  the attributes yourself. At the root, or if the columns resolve to one embedded attribute of the target,
  [set every foreign key column in a parameterized native
  update](bulk-writes.md#when-a-parent-key-cannot-be-copied).

At the root an `@EmbeddedId` can also be copied whole on both versions. Declare the column as the id, with `DEST_ID` naming
`dest.id`, and take the id of the copied parent. Without `.get("id")`, Hibernate 6
can silently repeat the first column. Hibernate 7 can copy the source's alternate key into the id columns
when the source references other attributes.

```java
var whole = values.doUpdate(u -> u.setExpression(DEST_ID, (stored, incoming, cb) ->
        stored.getParentPath().getParentPath().get("source").get("id"))).build();
```

See `ReferencedKeyCopyTest.ac_wrt_69_a_conflict_assigns_the_embedded_id_only_at_the_root`.

Check which columns the key references. Copying an id into columns meant for different attributes can still store
the wrong values on either version. So can a copy between single-column keys that reference different attributes.
[Use a native update](bulk-writes.md#when-a-parent-key-cannot-be-copied) for those keys.

An `@Any` has two columns and is refused on Hibernate 6 in the same way. Use the native update.
Without `model-query-hibernate` only the metamodel checks apply. Read the stored columns back.

See `KeyAssignmentTest.ac_wrt_69_an_expression_copies_every_key_part_or_names_the_rewrite`,
`TypeVariableWriteTest.ac_wrt_63_a_copy_needs_each_part_of_the_parent_key` and
[bulk updates of a parent](bulk-writes.md#when-a-parent-key-cannot-be-copied).

### `onConstraint` and the arbiter `where`

PostgreSQL can detect a conflict on a named constraint, or on a partial unique index. `onConstraint(name)` names a
unique constraint or index of the table instead of key columns and takes `doNothing()` or `doUpdate(...)`, but no
`where`; an arbiter `where` on `onConflict(columns)` adds the predicate that selects the partial index
(`ON CONFLICT (sku) WHERE status <> 'CLOSED'`, R-WRT-52, `@Incubating`). The arbiter renders its values as literals,
because a bound parameter would keep PostgreSQL from inferring the partial index; it takes plain comparisons of root
columns only (`Expr.value`, `exists` and sub-selects are `MQ1804`, an unrenderable value `MQ1508`). Both are `MQ1804`
on every vendor but PostgreSQL. Tests, in `InsertConflictTest`:
`ac_wrt_45_a_conflict_arbiter_updates_the_open_row_and_inserts_past_the_closed_one` and
`ac_wrt_45_on_constraint_do_nothing_skips_the_row_conflicting_on_the_named_constraint`.

```java
var arbiter = ValuesInsert.builder(ARBITER_COLUMNS, Long.class, List.of(
                new ArbiterRow(3L, "k3", "s1", "OPEN", "X1"),
                new ArbiterRow(4L, "k4", "s2", "OPEN", "X2")))
        .onConflict(ARBITER_SKU).where(f -> f.ne(ARBITER_STATUS, "CLOSED"))
        .doUpdate(u -> u.setFromRow(ARBITER_NAME)).build();
var byConstraint = ValuesInsert.builder(ARBITER_COLUMNS, Long.class, List.of(
                new ArbiterRow(3L, "k1", "sX", "OPEN", "X1"),
                new ArbiterRow(4L, "k4", "s4", "OPEN", "X2")))
        .onConstraint("ins_arbiter_code_key").doNothing().build();
```

### Returning the written rows

`insertReturning(insert, returning)` runs a plain insert-values, an upsert or an insert-select and returns the models of
the rows written (R-WRT-50, `@Incubating`); an upsert returns its inserted and updated rows, never one `doNothing()`
skipped. The rules are those of
[returning the changed rows](bulk-writes.md#returning-the-changed-rows). Test:
`BulkWriteTest.ac_wrt_44_a_conflict_set_expression_increments_the_stored_row_and_the_upsert_returns_the_new_value`.

```java
var insert = ValuesInsert.builder(COUNTER_COLUMNS, Long.class, List.of(new CounterRow(1L, 1L)))
        .onConflict(COUNTER_ID).doUpdate(u -> u.setExpression(COUNTER_NEXT,
                (stored, incoming, cb) -> cb.sum(stored, 1L))).anyUniqueKey().build();
```

=== "Plain JPA"

    ```java
    List<CounterValue> counters = executor.insertReturning(insert, COUNTER_VALUE_RETURNING.build());
    ```

=== "Spring repository"

    ```java
    List<CounterValue> counters = counterRows.insertReturning(insert, COUNTER_VALUE_RETURNING.build());
    ```

## Sequence values

`setExpression(column, ExpressionField)` writes an expression that reads no column and binds nothing, such as
`Expr.nextval`, at each insert site (R-WRT-53, `@Incubating`): `ValuesInsert.Rows` evaluates it once per row, so each
row gets its own value, and it is no bind, so it does not count toward a statement's rows; an insert-select renders it
in the source select, once per source row; a conflict update writes it only for the rows the update writes. The
column is one the insert model leaves out, as for `set`.

```java
var insert = ValuesInsert.builder(KEYS, Long.class, rows)          // KEYS holds the id only
        .setExpression(NEXT, SEQUENCE)                            // SEQUENCE = Expr.nextval("tck_seq")
        .chunked(ChunkOptions.size(2))
        .build();
var copy = ModelInsert.select(KEYS, ITEMS).map(ID, ITEM_ID)
        .setExpression(NEXT, Expr.nextval("tck_seq"))
        .where(f -> f.in(ITEM_ID, List.of(3L, 5L)))
        .build();
```

=== "Plain JPA"

    ```java
    long inserted = executor.insert(insert);
    long copied = executor.insert(copy);
    ```

=== "Spring repository"

    ```java
    long inserted = counterRows.insert(insert);
    long copied = counterRows.insert(copy);
    ```

A counter row created from a sequence and incremented on conflict, returned in the same statement:

```java
var upsert = ValuesInsert.builder(KEYS, Long.class, List.of(new Counter(1L, null)))
        .setExpression(NEXT, SEQUENCE)
        .onConflict(ID).doUpdate(u -> u.setExpression(NEXT, (stored, incoming, cb) -> cb.sum(stored, 1L)))
        .build();
```

=== "Plain JPA"

    ```java
    List<CounterValue> counters = executor.insertReturning(upsert, RETURNING.build());
    ```

=== "Spring repository"

    ```java
    List<CounterValue> counters = counterRows.insertReturning(upsert, RETURNING.build());
    ```

The first call returns the sequence's value, the second the stored value plus one. H2 (`MERGE ... USING (VALUES ...)`)
and PostgreSQL (`ON CONFLICT`) evaluate the incoming row before they detect the conflict, so a sequence value is
consumed for a row the update then writes or skips.

- `MQ1613` at the `setExpression` call for an expression that reads a column or binds a value; `MQ1609` at `build()`
  for a converted column; `MQ1801` for a column the model writes or one set twice, as for `set`.
- `MQ1802` on first execution for the root's id: an insert knows its keys before the statement.
- `MQ1804` at `build()` for a sequence in an arbiter `where`, `MQ1509` for one in a conflict update's `where`, and
  `MQ1809` for one selected by a returning query.
- On MySQL every insert with a sequence is `MQ1509` before any statement (`insertReturning` is `MQ4011` first).

Tests, in `SequenceWriteTest` in the TCK (AC-WRT-46):
`ac_wrt_46_a_chunked_insert_values_gives_each_row_its_own_value_and_binds_none_for_it`,
`ac_wrt_46_an_insert_select_writes_one_sequence_value_per_source_row` and
`ac_wrt_46_insert_returning_of_a_counter_upsert_returns_the_sequence_value_then_the_stored_value_plus_one`.

## `persist`

`persist` writes one row through JPA: it instantiates the entity, sets each attribute, persists, flushes and detaches
only the entity it created. Lifecycle callbacks such as `@PrePersist` run, and `IDENTITY` keys come back. It needs a
transaction (`MQ2501` without one) and takes no `set`, conflict clause or chunking. It also runs on a provider with no
insert support. Test: `PersistTest.ac_wrt_28_persist_with_identity_returns_the_key_runs_pre_persist_and_leaves_the_entity_detached`.

=== "Plain JPA"

    ```java
    var persist = ModelPersist.of(COLUMNS, Long.class,
            new NewPersist("p1", InsPersistEntity.Status.PAID, true, "#42", "Hanoi", "100000", 2L));
    Long key = executor.persist(persist);
    ```

=== "Spring repository"

    ```java
    var persist = ModelPersist.of(COLUMNS, Long.class,
            new NewPersist("p1", InsPersistEntity.Status.PAID, true, "#42", "Hanoi", "100000", 2L));
    Long key = persisted.persist(persist);
    ```

A `CascadeType.ALL` to-one detaches the caller's managed target as well, as the mapping's cascade says.

The entity is detached even when the flush fails. Before any statement, a model writing part of a composite id is
`MQ1802`, and so, on Hibernate, is one naming an id its generator generates; a `null` set on a primitive attribute is
`MQ1308`. An embeddable with no no-argument constructor is `MQ1805` under `persist`; `insert` writes it. Tests:
`PersistTest.ac_wrt_26_persist_naming_a_generated_id_or_part_of_a_composite_id_throws_mq1802_before_any_statement`,
`PersistTest.ac_wrt_28_persist_of_null_to_a_primitive_attribute_throws_mq1308_before_any_statement`.

### Returning a model

`persist(persist, returning)` gives back a query model instead of the key. The model is built from the flushed entity
before it is detached, with no second select: the generated id, what `@PrePersist` and the entity's constructor set,
and any [write assignment](bulk-writes.md#write-assignments) value are in it. The query supplies only the selection,
the mapper, `afterMap` and the finisher, and it can fill root attributes, embeddable paths and the id of a to-one
association, which it reads without initializing the target. A query with a `where` or `having` that recorded a
filter, `groupBy`, a fetch plan, `customize`, `orderBy`, `keyset` or `primaryKeyFirst`, or a column the entity cannot
fill alone (an expression, an aggregate, a join beyond a to-one id or with `on(...)`, a collection), is `MQ1809` on its
first execution per factory, before any statement. A value the database fills, such as a column default or a trigger,
is in the model only where the mapping has the provider read it back (`@Generated`). Test:
`PersistReturningTest.ac_wrt_38_persist_returning_fills_the_generated_id_pre_persist_and_constructor_values_with_one_insert`.

```java
private static final ModelQuery<InsPersistEntity, Long, InsPersistView> VIEW = QInsPersistView.query()
        .select(QInsPersistView.ALL.with(QInsPersistView.SOURCE)).build();

var persist = ModelPersist.of(COLUMNS, Long.class,
        new NewPersist("p1", InsPersistEntity.Status.PAID, true, "#42", "Hanoi", 2L));
```

=== "Plain JPA"

    ```java
    // Needs an active transaction (MQ2501 without one).
    InsPersistView view = executor(em).persist(persist, VIEW);
    ```

=== "Spring repository"

    ```java
    // Joins the current transaction, or opens one and commits it before returning.
    InsPersistView view = repository.persist(persist, VIEW);
    ```

The same overload is on `ModelQueryRepository` (see below). There is no `returning(...)` builder stage, and no
entity-mode insert: `persist` in a loop is the way to fire listeners for many rows.

## With Spring Data

`ModelQueryRepository` has `insert`, `insertReturningKeys` and `persist`, with `persist(persist, returning)` as its
second form. Each opens a transaction on the repository's transaction manager when none is active, so the rows are
committed when the call returns, and joins an active one (R-SPR-10). Test:
`ModelQueryRepositoryTest.ac_wrt_30_insert_insert_returning_keys_and_persist_without_a_transaction_commit_through_the_repository`.

```java
ModelInsert<InsUuidEntity, ?> values = ValuesInsert.builder(CODED_UUIDS, UUID.class,
        List.of(new Coded("a", "A"), new Coded("b", "B"))).build();
assertThat(uuids.insert(values)).isEqualTo(2);
List<UUID> keys = uuids.insertReturningKeys(ValuesInsert.builder(CODED_UUIDS, UUID.class,
        List.of(new Coded("c", "C"), new Coded("d", "D"), new Coded("e", "E"))).build());
Long key = persisted.persist(ModelPersist.of(CODED_PERSIST, Long.class, new Coded("p", null)));
```

The Spring Boot sample has both endpoints. A `POST` creating one book through `persist` and answering with the
persisted model, tested by
`SampleApplicationTest.ac_spr_09_the_post_endpoint_persists_one_book_without_a_surrounding_transaction`:

```java
private static final ModelQuery<BookEntity, Long, SavedBook> SAVED = QSavedBook.query()
        .select(QSavedBook.ALL)
        .build();

@PostMapping("/books")
ResponseEntity<SavedBook> create(@RequestBody NewBook book) {
    SavedBook saved = books.persist(QNewBook.persist(book), SAVED);
    return ResponseEntity.created(URI.create("/books/" + saved.id())).body(saved);
}
```

and an import that skips rows whose id exists, tested by
`SampleApplicationTest.ac_spr_09_the_import_endpoint_inserts_films_skipping_existing_ids`:

```java
@PostMapping("/films/import")
Imported importFilms(@RequestBody List<NewFilm> rows) {
    var insert = QNewFilm.insert(rows).onConflict(QNewFilm.ID).doNothing().build();
    return new Imported(films.insert(insert));
}
```
