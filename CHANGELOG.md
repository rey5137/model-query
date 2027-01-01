# Changelog

All notable changes are recorded here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and
the project follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html); the public API may change in any `0.x`
release (`docs/spec/delivery/61-repo-release-governance.md` R-REL-07).

## [Unreleased]

### Added

- The manual `startup` benchmark route measures cold first use and warm requests (RFC 0040, M50).

### Added (incubating)

- Providers can inspect supplied keys with `ProviderSupport.foreignKeyValues` (default empty).
- Providers can report mapping facts for writes with `ProviderSupport.writeTraits` (default empty).
- Providers can report how one assignment reaches the columns of a to-one's key with
  `ProviderSupport.foreignKeyAssignment` (default unknown).

- Providers can report a to-one's key storage with `ProviderSupport.foreignKeyMapping` (default empty).
- `FilterMatchers` covers every `Filters` operator: `distinctFrom`, `notDistinctFrom`, `distinctFromColumn`,
  `notDistinctFromColumn`, `ofType` and `notOfType` are new.
- `ChildQueryAssert` has `child`, `values` and `map`, and `joinPlan(field)` on it and on `QueryAssert` reaches the loads
  under a join plan through the new `JoinPlanAssert`.
- `ReturningSupport.rendered` now accepts a `WriteStatement` kind in a default overload that delegates to
  the existing three-argument method.
- Generated correlated children support direct and nested entity joins, including checked key validation
  and `firstPerParent`.
- `FieldIndex.only` accepts correlated child names and keeps their nested indexes. `correlatedNames()` lists
  them in declaration order and `MQ1105` includes them among the accepted names.
- Generated `FieldIndex` metadata exposes the selection reader and nested model indexes.
- A generated class with a composite key has `key(a, b, ...)`, the key with its component types checked, and
  `Row.required` reads a generated mapper's primitive field.
- The optional `model-query-jackson` adapter follows mapped selections and child loads when writing JSON
  with Jackson 2 (2.18 or later) or Jackson 3. Register the module before using the mapper. See
  [JSON output](docs/site/docs/json-output.md) for the supported serializers and access requirements.

### Changed

- **Breaking change** — Inserts and conflict assignments through a to-one check the destination of
  each rendered path. A path that would write the root id, another key slot or a target column now
  fails before SQL (`MQ1801` on insert, `MQ1002` across a to-one on conflict, `MQ1804` for a joined
  entity key part). So does one through a join formula or a join table, which has no key column in
  the row. Passing a nested order entity or its referenced code now works where Hibernate
  writes the right slot, including through type variables. A nested `@NotFound` entity can work on a
  conflict hit alone. A to-one past another to-one takes its entity. A plain id or an entity of another
  class there is refused, and so is the entity in an insert-select's `set`. A reference obtained as a
  superclass of the target, such as `getReference(Party.class, id)` for a `Customer`, is now accepted
  there and for a to-one in an embeddable, which refused it before. It can store the key of
  a row of another class, which only a foreign key constraint then stops. Providers may implement
  the incubating `ProviderSupport.foreignKeyDestination`.
  The default adds no refusal. Check stored keys with providers that give no answer (D-439).

- **Breaking change** — Bulk inserts, insert-selects and upserts into a `TABLE_PER_CLASS` parent with
  subclasses now fail before SQL with `MQ1805` where Hibernate would report success and store only the id:
  on Hibernate 7 with its temporary table strategy, the default on H2 and MySQL.
  Use `persist` for a concrete parent, or insert a concrete leaf if that is the intended entity.
  On PostgreSQL a `doUpdate` into such a parent fails with `MQ1804` when it assigns a column the insert leaves
  out, which Hibernate skips. Add the column to the insert, or update first and insert if no row changed.
  An abstract target now fails with `MQ1805` for `persist`, and for inserts unless a `SINGLE_TABLE` root picks the
  class with `@DiscriminatorFormula`.
  Insert a concrete subclass written through one table or use `persist` on the concrete subclass.
  For `doUpdate`, update the concrete subclass first and insert or persist it if no row changed.

- **Breaking change** — Unsafe to-one values now fail before SQL with `MQ1004`, `MQ1801` or `MQ1804`.
  On Hibernate 7 this includes setting a composite key inside a JSON or other document in a bulk update or
  `doUpdate`. Assign each id attribute instead. On Hibernate 6 it includes setting or
  clearing one where the document is inside a SQL struct or the key is below an embeddable of the document, which
  could erase the document. There `setExpression` of any key is refused on both versions. Use a native update. SQL
  struct members remain writable.
  A supplied entity must hold every attribute the key references, including an id when referenced.
  A null alternate attribute counts as present on a loaded, managed instance. The check applies
  inside embeddables and ids and to `doUpdate` even when there is no conflict. Load the target with
  `find` or supply the missing attributes. Complete detached and fully set transient instances now
  work for multi-column alternate keys. What a `setExpression` returns is not checked for this.
- **Breaking change** — Some reads through `treat` now fail with `MQ4016` before SQL. Hibernate can
  hide rows another use of the join needs. Build a correlated to-one read from `next.as("independent")`,
  even on INNER. Outside JOINED, use that independent path for a further join or entity expression
  on a treated LEFT step. For an association on the downcast, start a second query at the subtype.
  A treated LEFT collection outside JOINED now requires a filter that needs a non-null value from
  one of the treated types. Use INNER for matching elements only. Read all elements in a second
  query without treating them. A second collection join can multiply the rows.
  A wider treat or untreated read can also remove the type restriction. On shared tables, defaults
  and generators on any mapping of a column matter. Move check constraints out of `columnDefinition`
  to `@Check`. Keep other types' stored values null where the mapping promises that. A direct column
  available at the start retains its type check. For an unguarded calculation beside RIGHT, read
  the subtype separately and match by id. A plain subtype column required by the filter can also
  restrict the rows when only matching values are wanted.
  A column declared between the path's type and the requested subtype can expose other rows' values in a
  filter or count. This includes `distinctFromColumn` and `notDistinctFromColumn` comparisons whose
  results happened to be correct. A root column selected through a LEFT to-one on JOINED without a
  discriminator can lose matching values. Look for the treated path in the error. For a root restricted by `ofType`,
  keep the filter and read through the declaring entity. Use INNER if unmatched rows can drop, or read
  a root column without `treat` for values of every type. See the
  [examples and resulting rows](docs/site/docs/inheritance-roots.md#when-a-treated-column-is-refused).

- **Breaking change** Some reads with `RIGHT` now fail before SQL, including counts. Look for
  `MQ1326` when a collection filter can match without the root or a subquery and an `or` or `not`
  read the same `RIGHT` step below `INNER`. Try `exists` for a positive collection test. Express
  a required root with a typed filter if a custom predicate hides it. On `JOINED`, `MQ4016` also
  covers a treated `RIGHT` step that could include other subtypes. Use `LEFT` if you can drop
  unmatched targets or start from the other entity to keep them. See the
  [examples and resulting rows](docs/site/docs/filters.md#when-a-right-join-is-refused).

- **Breaking:** A custom predicate or operator in `exists` or `notExists` can now return orders
  that were lost when a related row was missing. Recheck saved results and bulk write filters.
  MySQL may now select matching keys into memory before updating or deleting.
  `MQ1325` rejects optional or collection joins beside an element's path, reads of a collection
  through a repeated element test, Criteria joins made by hand on the enclosing row and
  `on(...)` conditions that could read another map key or list position. `MQ1108` rejects an
  embeddable's `on(...)` when Hibernate would drop it, even on a declared `INNER` join.
  Some of these queries previously returned the right rows. Test the element's attribute directly,
  use `INNER` for a required match, declare the join with `TableField.join`, test the collection
  in its own `exists` or move the condition into the filter on the original row.
  See [Custom predicates in `exists`](docs/site/docs/filters.md#custom-predicates-in-exists).
- **Breaking:** `selectionContains()` and `fetchSelectionContains()` with no field now fail; they asserted nothing.
- A replayed call's `REACHED` line is now marked "first statement only" where a later statement is not shown, as a
  swept definition's is: for `export`, an offset `page` above the `primaryKeyFirst` threshold, the returning writes,
  some key reads, and keyed writes and values inserts that may split by size. A sweep marks those splits too. Report
  text changes.
- **Breaking:** a GraphQL connection now refuses, with `MQ1323` before SQL, a selected field it does not read, such
  as `nodes` or an extra field under `edges`. These answered from rows holding only keys, or failed later.
- **Breaking:** `GraphQlModel.check` and selection now refuse an SDL enum that lacks a constant of its Java enum.
- A GraphQL connection argument of another scalar type is `MQ1322`, not a `ClassCastException`.
- `ModelQueryGraphQlErrors.handler()` logs each internal error once at `ERROR`; before, the failure was dropped.
  `toError` logs nothing.
- `model-query-graphql` reads a few `@EngineFacing` members, so use it at the same version as `model-query-jpa`.
- **Breaking:** an annotation that was silently ignored is now a compile error, for example `@Join` with `@Column`,
  `@Transient` with `@Column` (`MQ3204`), a `@Window` column with `@Column` (`MQ3032`), or `@Discriminator` outside a
  `@SourceModel` (`MQ3034`). Delete the ignored annotation.
- **Breaking:** a `DayOfWeek` or `Month` value compared with a column that no operand binder types is now `MQ1502`. It
  bound by ordinal. Give the column a converter, or bind the number yourself.
- **Breaking:** under inline value handling, a value other than a `String`, number or `java.time` one, such as a
  `Boolean`, given to `coalesce`, `nullIf` or `concat` beside a `CASE`, a function, a sub-query or an `Expr.value` is
  now `MQ1502`. It bound as inlined text. Put a column first, or use the default value handling.
- **Breaking:** under inline value handling, a value compared with, or given beside, a `CASE` (or a `coalesce`,
  `nullIf`, `round` or aggregate over one) that reads a converted column in a result or a fallback is now `MQ1502`, on
  Hibernate 6.6 too, where some such comparisons returned the right rows. Compare the columns instead, or put the
  `CASE`'s condition in the filter.
- **Breaking:** under inline value handling on a Hibernate line with no operand binder (not 6.6 or 7.4), a value given
  to, or compared with, a `coalesce`, `nullIf`, `round` or `CASE` that reads a column is now `MQ1502`.
- **Breaking:** `outer.column(...)` over a `joinEntity` join's own column is now `MQ1311` where it is written. When the
  joined entity was the query's own root type, it failed with a `ClassCastException` on Hibernate 6.6 and ran unchecked
  on 7.4. Lift a column of the query's root, or of a to-one path below the joined entity.
- **Breaking:** a `joinFilter` on a path declared `LEFT` beside an `outer.column(...)` over the same path declared
  `RIGHT` is now `MQ1912`; it returned wrong rows. Declare the lifted path `LEFT` too.
- A bulk write with an `exists` nested on the enclosing `exists`' own path now selects its keys first on MySQL, which
  cannot read the written table in a sub-query.
- A binder that throws from `OperandBinder#converts` (`@Incubating`) is now `MQ1502`, the cause kept.
- **Breaking:** a count of a query that selects or orders by a column joined through a subtype's foreign key now fails
  with `MQ4016` when another subtype of the `SINGLE_TABLE` hierarchy maps the same foreign key column and the count
  keeps the join: an `INNER` one, or one that leads to a to-many join. So does one that joins through an embeddable that
  also holds a formula, or, on Hibernate 6.6, through an attribute that only a deeper subtype declares. `list` of such
  a query already failed so. Map the formula on the entity, or treat to the subtype that declares the attribute.
- **Breaking:** a query that reads a subtype of a `SINGLE_TABLE` hierarchy through a collection inside an embeddable,
  through a one-to-one there without a foreign key column of its own, or through the id or discriminator column mapped
  there, now fails with `MQ4016`. Hibernate does not restrict such a read to the subtype, so rows of other subtypes
  showed its values, or were listed and counted. A one-to-one whose other side is typed as the subtype still works. Use
  an entity join, or map the association on the entity instead of the embeddable.
- **Breaking:** a query that reads an embeddable through a subtype when a supertype declares the embeddable now fails
  with `MQ4016`, on `SINGLE_TABLE` and `JOINED`. Rows of other types showed its values. Read it through the supertype,
  and filter with `ofType(...)` if only the subtype's rows are wanted.
- **Breaking:** on Hibernate 6.6, a query that joins, through a subtype, an attribute that more than one of that
  subtype's own subtypes declares now always fails with `MQ4016`. Through a one-to-one without a foreign key column of
  its own, it read one of them and lost the other's rows or values. So does one that a single such subtype of a
  `TABLE_PER_CLASS` hierarchy declares, when it has no foreign key column of its own or another subtype maps the same
  column: other rows showed values. Treat to the subtype that declares the attribute.
- **Breaking:** a query that reads a formula inside an embeddable of a `JOINED` subtype now fails with `MQ4016`,
  because rows of other subtypes can show its value. Map the formula on the entity.
- A query that reads a subtype of a `SINGLE_TABLE` hierarchy through a one-to-one without a foreign key column of its
  own, or through a column of an embeddable that no other subtype maps, no longer fails with `MQ4016` because another
  subtype declares such a one-to-one or maps another column of the embeddable.
- **Breaking:** a change set now checks constraints in validation groups, and the Spring Boot starter checks field
  constraints with the context's `Validator`, so a request that passed unchecked can now be rejected and its messages
  may become your application's own. A model whose constraint names a group the generated change set cannot name is a
  new compile error, `MQ3308`; make the group visible to the model's package.
- The select audit counts field reads inside a model's accessors, so an audited test may newly fail because a computed
  getter (such as `getDisplayName()`) read an unselected column. Select the column or ignore the reader.
- The select audit report gives no unread columns for a model it did not observe, names why each was not observed, and
  audits package-private models through their joins instead of failing the query.
- **Breaking change** — `RequestFilters.bind` now fails with `MQ1324` on every call when an allowed filter has a
  reserved name (`page`, `size`, `sort` or a `reserving` key); it was silently ignored. Reserve other keys with
  `reserving(...)` or drop the field with `FieldIndex.only(...)`.
- **Breaking change** — Hibernate refuses `deleteReturning` with `MQ4011` before flushing if any entity in
  the hierarchy uses `@SoftDelete` or a separate collection table. Read the rows first, then call `delete`.
- **Breaking change** — An ungrouped export now fails with `MQ2213` when a source repeats a primary key
  within one page, even if other rows separate the duplicates. Repeats from filter-only to-many joins still
  export once.
- **Breaking change** — A model that inherits a field carrying a model-query annotation, or named as an attribute of
  its root, no longer compiles (`MQ3048`); it was silently left out. Declare the field on the model, or annotate it
  `@Transient` on the base class.
- **Breaking change** — A primitive field whose column can be `NULL` no longer compiles (`MQ3009`, on class models
  too); use the boxed type, or declare `nullable = false` or `optional = false` on the entity. A `NULL` the processor
  can't see now throws `MQ2216` instead of a `NullPointerException`.

- A `BigDecimal` or `BigInteger` from a request filter or a cursor is bounded to 1,000 digits and a scale from -1,000
  to 1,000 (`MQ1320`, `MQ2208`, and `MQ2210` when a page would issue such a cursor), and a longer text than 2,100
  characters is not parsed.
- **Breaking change** — `count` and page totals of a query a customizer made `DISTINCT` now count the distinct rows
  `list` returns, unless its selected primary key makes every row distinct; they counted roots or joined rows, so
  `hasNext` could stay true. That covers a query without a primary key or with one that can be NULL, a source, a second
  root, a selected window and a column selected through a to-many join. These counts can be slower, and read the rows
  over a source or without `model-query-hibernate`. Other queries that select their key keep their count.
- **Breaking change** — `first` over a non-unique source, or a `tree(...)` query without a primary key, orders by
  every selected column after the key, as an offset page does, and fails with `MQ2212` when one can't be ordered, such
  as a LOB or JSON column. Deselect it or make the source unique.
- **Breaking change** — `firstPerParent` fails with `MQ1715`, before any SQL, unless the parent key is an integer type,
  `Boolean` or `UUID`. A key held as text could silently lose child rows. For a parent keyed by a converted id class,
  an enum, `Character` or a date type, use `maxPerParent` or read the children as a keyed list instead.
  Across a collection it also fails for an order whose emulated null precedence `SELECT DISTINCT` can reject: on an
  expression with a provider renderer, and on a column too without one. A few such forms ran on MySQL before. Drop the
  null precedence there. Ordering by a column the child does not select still works.

- **Breaking change** — Two columns that a comparison, a join or an insert-select pairs must store their values alike:
  the same model converter, `@Convert` class and `@Enumerated` mode, and for joins and copies the same `@Temporal`
  type. An `ORDINAL` enum against a `STRING` one, or a converted column against a plain one, matched wrong rows or
  stored wrong values, silently on MySQL. `compare`, the null-safe column forms, `in` and `notIn` over columns or a
  sub-select and a two-column `op` now fail with `MQ1001`, an insert-select `map` with `MQ1801`, a source join with
  `MQ1910`, an entity join with `MQ1911`, generated joins included, and the two keys of a `recursive(...)` or
  `tree(...)` step with `MQ1902`. For a comparison meant that way, use
  `Filters.add`; for a join, use a customizer or a column stored alike; for a copy, map a column stored alike. A
  provider annotation or a converter declared `autoApply` is still allowed. The library reads annotations only: an
  attribute without any is refused against an annotated one even when `orm.xml` or a converter registered with the
  provider stores both alike. Put the matching annotation on it, or `@Converter(autoApply = true)` on the converter.
- **Breaking change** — The annotation processor applies the same rule, built-in converters included: a model no longer
  compiles when a `@JoinSource` pair (`MQ3044`), a `@JoinEntity` anchor (`MQ3046`) or a set-operation branch column,
  `MIN`, `MAX` or `FIRST_BY` (`MQ3034`) is stored unlike the column it is matched with. A branch may now leave out the
  `TIMESTAMP` its shape spells out, and a provider-mapped attribute is no longer compared.
- **Breaking change** — A `shape` that names a branch or a class that is no `@SourceModel` no longer compiles
  (`MQ3034`); nothing else is reported on that model until it is fixed.

- **Breaking change** — `treat` on the root of an entity join now fails with `MQ1106`, and a source join whose outer
  column is read through a `treat` with `MQ1910`; neither was measured to keep its rows. Join the subtype itself, or
  pair an untreated column.
- **Breaking change** — The generated forms no longer compile: `MQ3047` for a field that treats the root of its model
  when that model is nested with `@Join(entityJoin = ...)`, and `MQ3044` for a nested model's own `@JoinSource` or
  `@JoinEntity` anchored below a `@Join` that uses `treat` or downcasts.
- **Breaking change** — A joined source whose body reads a subtype's column is now checked as a source root is. Grouping
  by such a column or aggregating it is `MQ4016`, any such read is `MQ4014` without a provider that supports `treat`,
  and the whole statement goes through the Hibernate preflight, which refuses with `MQ4016` a shape it does not know.
- **Breaking change** — Hibernate hierarchies declared in a mapping file are checked as annotated ones are when a query
  reads a subtype's column: a null or not-null discriminator value, and a secondary table or forced discriminator on
  `JOINED`, are `MQ4016`. On `SINGLE_TABLE` the last two allow fewer forms, as with the annotations.
- **Breaking change** — The preflight refuses with `MQ4016` a `TABLE_PER_CLASS` root when Hibernate reads a null id from
  one of its tables, since that table's rows would be lost.

- **Breaking change** — Over a source without a unique key, such as a `unionAll` without a `@Discriminator` or a plain
  `recursive(...)`, `Agg.firstBy` now fails with `MQ1412` and a window that depends on the order of tied rows
  (`ROW_NUMBER`, `NTILE`, `LAG`, `LEAD`, `FIRST_VALUE`, `LAST_VALUE`, `NTH_VALUE` and aggregates under `ROWS`) with
  `MQ1901`, before any statement; they could pick another row on each run. Add a `@Discriminator`, use `tree(...)`, or
  group the source first. `RANK`, `DENSE_RANK`, `PERCENT_RANK` and `CUME_DIST` still work.
- **Breaking change** — `WindowField.of` fails with `MQ3032` when `LAG`, `LEAD`, `FIRST_VALUE`, `LAST_VALUE`,
  `NTH_VALUE`, `MIN` or `MAX` is declared with a type other than its argument's, or `SUM` with one other than `Long`
  over an integer type, `BigDecimal` or `Double`. A `SUM` over any other type, such as `Float` or `BigInteger`, is
  refused, as the processor does. Generated windows are unchanged.
- **Breaking change** — A hand-built `SourceQuery` is checked for its key and fails with `MQ1904` when a grouped
  source's key is not its full group set, when an ungrouped source over a source is not keyed by the inner key in
  order, or when the sides of a set operation have different keys. An ungrouped source with a field across a to-many
  join, which repeated its rows, fails with `MQ1906`. The key of an ungrouped source over an entity is not checked.
- **Breaking change** — A source whose own `where`, `having` or window reads its discriminator fails with `MQ1904`,
  and one whose `where` reads its `@Depth` field with `MQ1902`; it read an entity attribute of that name. Filter them
  in the query over the source.
- The `FIRST_USE` audit of trusted keys scans the whole target first instead of the filtered one, so the first scan can
  take longer. A clean result now also covers filters first used after later writes.
- **Breaking change** — An insert with a conflict clause now fails with `MQ1808` when two rows' conflict keys are equal
  after conversion, or differ only in the scale of a `BigDecimal` (`1.0` and `1.00`); databases disagreed on which row
  they kept. Merge such rows before the call. A key that its converter refuses is now `MQ1308` at `build()`.
- **Breaking:** an insert with `setExpression` on a to-one whose foreign key has several columns is now `MQ1609`. Write
  the key with `set(column, id)`. So is a bulk update on Hibernate 6, where it stored the first key column in
  every column. On Hibernate 7 a bulk copy of a reported multi-column key can now run where the destination
  references the primary key and both column and expression have the parent entity type. A path must
  copy a to-one whose id the updated row holds locally, through embeddables only. A composite id
  column still raises `MQ1001`. A conflict expression assigning a multi-column to-one remains `MQ1804`
  except through a root embedded id. Assign each id attribute separately, or use a parameterized native
  update for a key that references other attributes.
- **Breaking:** a bulk update that assigns a to-one to a `@SoftDelete` entity, or on Hibernate 7 to an `@SQLRestriction`
  one, is now `MQ1004`; it stored the updated row's own id, or with a `referencedColumnName` set the row's primary key.
  Use `throughEntities()`.
- **Breaking:** a write of a column through a collection (`lines.sku`) is now `MQ1002` before any statement. A
  `doUpdate` set the root's own column of the same name, or failed in the database; an insert and `persist` failed with
  an uncoded error.
- **Breaking:** an insert-select `map` between to-ones that fail the reference check raises
  `MQ1801`. Copying an id into a column that holds a code can select a different row. Map basic
  columns holding the same key or two associations holding the target id. Matching explicit
  `referencedColumnName`s also work. Names are compared exactly, including case and quotes.
  The check applies past joins and inside whole embeddables, including embedded ids. An override
  can change the reference. Map the attributes individually in that case.
  Some valid copies still fail, including keys on secondary tables without matching explicit
  column names. Where the message names a basic attribute the target key references, LEFT join
  the source association and map that attribute from the joined row. For a key that requires
  a target join or lacks a single basic attribute, use a parameterized native insert-select
  that copies all foreign key columns directly.
  A missing provider answer alone no longer blocks these copies or a direct value assignment.
  A copy as one expression can also run without a reported width.
- **Breaking:** a filter of a bulk update, a delete or a `doUpdate` on a to-one to a `@SoftDelete` entity, or on
  Hibernate 7 to an `@SQLRestriction` one, is now `MQ1004`, by its id or its entity, inside an `exists` too, and with
  `throughEntities()` too. The provider joins the target, so `isNull` and others missed the rows whose foreign key is
  `null` or of a deleted row; an `eq` that was right is refused with them. Map a basic attribute of the foreign key's
  column and filter on that; for a `@JoinTable`, read the keys with a query and write by those. An optional one-to-one
  by `@PrimaryKeyJoinColumn` is refused likewise: filter on the id.
- **Breaking:** a `doUpdate` with a `where` and a `setFromRow` of a to-one inside an embeddable, typed as its entity, is
  now `MQ1804` unless the foreign key holds the target's id in the written table; use `set`. It failed on MySQL with a
  `ClassCastException`, where one that does hold it is now written.
- **Breaking:** a write of a column that the written entity does not have, as one only a subclass declares, is now
  `MQ1002` on every write before any statement. On Hibernate 6 a `doUpdate` through a subclass's collection set the
  entity's own column of the same name.
- **Breaking:** a `doUpdate` below an embeddable that a mapped superclass declares by a type variable (`@Embedded S
  spot`) is now `MQ1002` through a collection or a to-one, except to the target's id, and where no superclass settles
  the variable; a to-one there by its id, or to a `@SoftDelete` entity, is `MQ1804`. It wrote the row's own column of
  the last name, its primary key included, as `set` of a `@SoftDelete` to-one typed by a variable did. Assign the to-one
  by its entity, which also replaces a path to the attribute its `referencedColumnName` names; that path (`parent.code`)
  is refused for a to-one that is itself typed by a variable (`@ManyToOne P parent`) at the root too, and so is the id
  path of an `@Any` attribute typed by a variable or below one.
- **Breaking:** an insert-select `map` from a `@NotFound` to-one typed as its entity is now `MQ1801`. The provider joins
  the target, so source rows with a `null` or dangling key were not copied; those with a target were. Map a basic
  attribute of the foreign key's column. The inverse side of a one-to-one is refused likewise.
- **Breaking:** the `@EngineFacing` methods `valueRows`, `selectParameters`, `conflictBinds` and `conflictRepeatedBinds`
  of `ModelInsert` take the JPA `Metamodel` first.
- **Breaking change** — A `doUpdate` that assigns a to-one and its target's id (`customer` and `customer.id`), or that
  assigns the conflict key by its other name, now fails with `MQ1804` before any statement. MySQL ran the first and the
  last assignment won; the second rewrote the key on every database. Assign the foreign key once. An update that sets
  both already failed, and now does so with `MQ1602` instead of `MQ1002`. The same holds for a to-one inside an
  embeddable, for a to-one and a component of its target's composite id, and for an embeddable and one of its
  attributes, which an update ran on MySQL too (now `MQ1602`).
- **Breaking change** — A `doUpdate` that assigns an attribute of a to-one's target (`parent.status`) now fails with
  `MQ1002`, and one that assigns a to-one whose foreign key does not hold its target's id (`referencedColumnName` of
  another column, `@NotFound`, a `@SoftDelete` target, on Hibernate 7 an `@SQLRestriction` target, or the inverse
  side) with `MQ1804`, both before any statement.
  They wrote the written table's own column of that name, its primary key included. For `referencedColumnName`, assign
  the attribute it references (`customer.code`).
- **Breaking change (incubating)** — `ProviderSupport.foreignKeyColumn` is now also asked for a dotted path
  (`customer.code`). A provider that answers `UNKNOWN` keeps `doUpdate` to a to-one and its target's id.
- **Breaking change (incubating)** — `ForeignKeyColumn` and `ForeignKeyLookup.Answer` have two more answers,
  `TARGET_JOINED` and `PARENT_COLUMN`, so an exhaustive `switch` needs both. A provider should answer `TARGET_JOINED`
  for a to-one whose target it always joins, whatever the foreign key references. A to-one in an `@EmbeddedId` or
  `@IdClass` id is no longer `UNKNOWN` on Hibernate, so a bulk update or delete can filter on an `@IdClass` one by its
  id.
- **Breaking change** — A `doUpdate` that assigns a to-one whose foreign key has several columns, or an embeddable, and
  whose `where` reads it or part of it now fails with `MQ1804`, as for any two assigned columns: MySQL could store half
  of the value. Assign its attributes one by one with a `where` that reads at most one of them, which runs on every
  database, filter on another column, or set `conflictUpdateWhereOnAssignedColumns(true)` where the database reads the
  stored row.

### Fixed

- A bulk delete could remove collection rows and leave their owners behind. Multi-table deletes now stop
  before any SQL when the mapping repeats a sub-query. With `commitEachChunk()`, each chunk checks its own
  filters after any caller flush and before its own SQL. Earlier chunks stay committed. Use `throughEntities()`
  to delete those owners.

- A bulk delete could lose collection, subclass or secondary-table rows while leaving the owners in place and
  reporting zero deletions. It now selects matching keys before Hibernate removes rows a sub-query, custom
  predicate, database function, formula or custom column read may access.
- An unchunked key-first update or delete could skip rows when an earlier write changed which rows matched a
  later key select. It now holds all matching keys in memory before writing and writes each once, even when
  distinct `whereKeys` inputs match the same row under the database collation.
- A custom predicate in a to-many `exists` could match extra rows when it read an `INNER` to-one of the enclosing
  row. Reads, updates and deletes now apply that join's `on(...)` condition.
- Updates and deletes, including entity mode, now skip rows added by a `RIGHT` or `FULL` join without a root.
  A chunked delete could fail with `MQ2201` after removing the last matching row. A chunked insert-select
  still raises `MQ2201` for a missing source key because the joined row may supply a target row.
- A plain `java.util.Date` now writes and filters by the same local day or time of day. When the JVM's offset
  differed from 1970-01-01, Hibernate 6.6 and 7.4 could both store a `TIME` an hour off in bulk updates,
  `throughEntities()` and a `doUpdate`'s `set`. Insert-values rows and constants could do the same on 6.6, as
  could `persist` on 7.4. On 7.4 insert-values also refused a `Date` for a `DATE` or `TIME` column. Existing
  rows keep their stored times. An equality filter binding the same `Date` no longer finds a row stored an hour off.
  The same conversion applies to `one`, `byKeys`, `whereKey`, custom filter operators without a value type,
  `having` on `min`, `max` and `firstBy`, and comparisons with `coalesce` or `nullIf` whose result columns share
  a stored type. MySQL can still miss a match for `min` of a `TIME(6)` column compared
  with a bound time. `byKeys` returns the caller's keys even when Hibernate reads a plain `Date` as a `Timestamp`.
- A to-one inside an embeddable, or one whose target has an `@IdClass`, can be written by its target's id in an update,
  an insert, a `doUpdate` and `persist`; these failed with `MQ1001`, a provider error or a `NullPointerException`. An
  insert by an id that the foreign key does not hold (`referencedColumnName`, `@NotFound`, `@SoftDelete`) and an
  insert-select `set` by an entity are now `MQ1801`, and a value of another type is `MQ1001`, before any statement.
- A to-one whose target's id is declared by a type variable of a mapped superclass (`@Id ID id`) can be written by its
  id in a bulk update, an insert on Hibernate 7 and an insert-select `set`; these failed with `MQ1001` or a provider
  error.
- An insert counts each column of a composite to-one key against the bind limit.
- A `WriteAssignment` declared `java.util.Date` works on a `Date` attribute. Hibernate 6.6 refused it with `MQ1612`; 7.4
  failed on inserts into a `DATE` or `TIME` column, and could store a `TIME` an hour off.
- On MySQL, a `doUpdate` whose `where` reads `customer` and that assigns `customer.id` no longer loses its later
  assignments and the version increment.
- **Breaking change** — On both Hibernate lines a `doUpdate` with `setExpression` on a multi-column to-one
  fails with `MQ1804` before any statement except through a root embedded id. On Hibernate 6 this also applies
  to an `@Any`, where Hibernate repeated the first column. Assign the id attributes one by one (`lot.a`, `lot.b`),
  or use a native update for an `@Any`.
- On Hibernate 6, `setFromRow` of a to-one with a composite key no longer stores the first key column in every column.
  Where the foreign key's columns reference other attributes than the target's id, it is now `MQ1804`.
- On MySQL, a `doUpdate` whose `where` reads a to-one and that assigns the attribute its `referencedColumnName`
  references no longer loses its later assignments and the version increment.
- A write assignment on an attribute of an embeddable that the write sets as a whole is skipped, as for the attribute
  itself. Such an update overwrote the value set or failed, by database; an insert failed.
- A generated class name that is not legal Java, or is the qualified name of the model or of another source
  class (`MQ3015`), two annotated models generating one
  name (`MQ3023`), and an abstract, inner (`MQ3008`) or private (`MQ3024`) model are reported on the model. They failed
  inside the processor or in the generated code. `-Amodelquery.prefix` with no `=` no longer names classes `null...`.
- Under inline value handling, a raw value given to `coalesce`, `nullIf`, an arithmetic method or `concat` no longer
  reaches the SQL text.
- Under inline value handling on Hibernate 7.4, a filter or `having` comparing a `coalesce`, `nullIf`, `round` or
  aggregate over a converted column binds the value through the converter. It bound unconverted.
- An update or delete whose `or` holds for every row no longer fails on a parameter its statement does not hold.
- `named` on an `Outer.column` keeps the lift. It returned a column of the inner query, which could match other rows.
  `withTable` on a lift now throws `MQ1310`.
- A filter on a to-one path below a `joinEntity` join no longer adds a second join of that path to the statement.
- A query filtering on both a to-many path and a to-one path below a `joinEntity` join no longer loses the rows whose
  to-one is null, or whose `LEFT` entity join found nothing. Lists, counts, pages, exports, grouped totals and correlated
  children were all affected.
- An `exists` or `notExists` whose path starts below a `joinEntity` join, and a sub-query that reads an `INNER` or
  `RIGHT` to-one path below one, no longer lose the rows whose to-one is null, or whose `LEFT` entity join found
  nothing. They were dropped even under `or` and `notExists`. A sub-query that reads the path as `INNER` while a
  `joinFilter` binds it as `LEFT` now fails with `MQ1912`; read the path as `LEFT`.
- `outer.column(...)` over a path declared `RIGHT` no longer drops the outer rows without a target, nor adds a row for
  each target without an outer row. The path is read as `LEFT`, unless the outer query reads the `RIGHT` join itself.
- Counts, page totals, pages and exports no longer drop or add rows that `list` doesn't when a selected or ordered
  correlated value lifts a `RIGHT` path, or an `INNER` one inside an `or`, beside a selected `LEFT` path or not, nor
  when only an `or` inside a selected value, a `CASE` for example, reads an `INNER` path, also below a step that the
  query reads outside the `or` too.
- An `exists` nested on the enclosing `exists`' own path, and one on an embeddable, no longer fails with a SQL syntax
  error when it reads an embeddable's attribute. One that read a `LEFT` path, in an `or` for example, no longer treats
  the path as `INNER`, which lost rows.
- Counts, pages and exports no longer lose or repeat rows when a selected or ordered `CASE` or correlated value holds an
  empty `in` or `notIn` over a joined column. Over a to-many column, such a value no longer fails with `MQ2204`.
- A count of a query that reads a subtype's column no longer counts too few rows when a selected or ordered column is
  read through a `LEFT` to-many join of the subtype. Over a hierarchy that `list` refuses with `MQ4016`, such a count
  is now `MQ4016` too.
- `outer.column(...)` over a path declared `RIGHT` no longer returns or writes other rows by the order of the filters in
  a sub-select given to `in`, in an insert-select or in the keys of a write.

- A constraint in a validation group was never checked on a change set. `@ValidChanges` is now repeatable and generated
  once per distinct set of groups.
- `@ValidChanges` ignored the application's `Validator`, so constraint validators got no injected beans. The Spring
  Boot starter now passes each context's own.
- The `FIRST_USE` audit of trusted keys no longer scans once per filter value: a target without duplicates is scanned
  once per join definition and `EntityManagerFactory`. The results it keeps for a target with duplicates are bounded.
- A query that reads a subtype's column may now also join an untreated `TABLE_PER_CLASS` association or entity, and test
  `exists` over a to-many association, an element collection or a to-one of a `SINGLE_TABLE` subtype. The Hibernate
  preflight refused these with `MQ4016` although their rows were right.
- A `union`, `intersect` or `except` with a branch that is itself a set operation, or that reads a source with a treated
  body, now runs when no branch needs the hidden root id. It failed with `MQ4016` or an uncoded exception.
- `in` and `notIn` over a sub-select of a column whose converter changes the attribute type now run. Hibernate
  refused the statement.
- A model that names a class another annotation processor generates, as a source root, `@JoinSource` source, `shape`,
  `@JoinEntity` entity, converter or `treat` type, now waits for it instead of generating wrong code or failing. A
  class that never appears is `MQ3017`.
- A `shape` or `@JoinSource` that leads back to its own model is now a diagnostic; it crashed the compiler.
- A stream cancelled by the query timeout now fails with `QueryTimeoutException`, as other reads do, instead of the
  provider's own exception.
- A persistence unit with a functional unique index, such as `@Index(columnList = "(lower(email))", unique = true)`,
  now starts. Such an index is not treated as a key, and a failure to read the keys at boot logs a warning.
- A Hibernate version whose internals for the key-join statement check moved is refused with `MQ4014` before any SQL.
- A key-join catalog probe that could not run is no longer cached as "not proved".
- A fetch plan whose child key or enricher reads a column of an entity join the query binds now runs. It failed with
  `MQ1003`, which said that the join was not bound.
- An arbiter predicate (`onConflict(...).where(...)`) whose text value holds a backslash now matches its partial
  index when PostgreSQL runs with `standard_conforming_strings` off.
- The record of checked returning and arbiter statements is bounded per `EntityManagerFactory`. It previously grew
  with every distinct inlined literal.
- First-run checks run once per query definition and `EntityManagerFactory`. A failed check runs again on retry.
- Grouped export compares array keys by content, so a group shifted across a page boundary is delivered once.
- Grouped export keeps distinct groups on one page even when a converter decodes their keys to the same value.

## [0.21.0] - 2026-12-21

0.21.0 adds isolated Criteria and Spring Data filters with request binding (RFC 0037, M46), a GraphQL adapter
(RFC 0038, M47), the first `n` children per parent (RFC 0039, M48) and entity joins on generated keyed and `through`
child models (M49). It breaks nested entity-join lookups in regenerated code: read the breaking entry under Changed.

### Added (incubating)

- `ChildQuery#firstPerParent(n)` keeps up to `n` distinct children per parent in child order (RFC 0039).
  `MQ1715` flags unsupported ranked children, `MQ4014` a missing source renderer and `MQ4015` missing window functions.
  `MQ1716` rejects a selected cap above the application maximum in `projectCapped`.
- GraphQL child lists accept `first`. `FetchPlan#projectCapped` preserves stricter application caps (RFC 0039).
- `model-query-graphql` maps GraphQL selections to fetch plans with `GraphQlModel`, serves Relay connections
  with `GraphQlModel#connection` and maps exceptions to GraphQL errors with `ModelQueryGraphQlErrors` (RFC 0038).
- `KeysetSpec#withRowCursors` requests one cursor per row in `KeysetSlice#cursors`. `KeysetSpec.last` starts
  traversal at the end without a boundary cursor.
- `RequestFilters#bindValues` binds typed input trees. `FieldIndex.presenceKey` exposes the columns that
  establish whether a joined object exists.
- `Filters.isolated` renders a Criteria predicate inside a correlated `EXISTS` so its joins cannot multiply outer
  rows (RFC 0037, M46, R-FLT-32). `MQ1316` reports an invalid root or context and `MQ1317` a fetch in the predicate.
- The `@EngineFacing` methods `JoinContext#wrap`, `JoinContext#ownRoot` and `TableField#describe` support wrapped
  predicates. `TreatRenderer#treatedBranches` lets providers expose branches hidden from JPA for fetch checks and
  read tracking (R-SPR-19, R-SPR-20).
- `SpringFilters.spec` isolates a Spring Data specification. `SpringFilters.direct` runs it on the outer root
  for predicates that need no isolation (R-SPR-21, R-SPR-22).
- `RequestFilters` binds request parameters against an explicit field index using `RequestFilters.ValueConverter`.
  `SpringFilters.request` uses Spring's `ConversionService`. `MQ1318` through `MQ1321` distinguish unknown names,
  malformed input, conversion failures and incompatible operators (R-FLT-30, R-FLT-31, R-SPR-23).

### Added

- Generated keyed and `through` children support `@JoinEntity` on the child model and its nested models.
- The nightly TCK now also runs against Spring Data JPA 4.0 with Hibernate 7.4.

### Changed

- `MQ3039` now rejects entity joins only on generated correlated children. It still rejects child models
  rooted at or joining a source.
- **Breaking change** — Regenerated code indexes nested entity-join objects by their full dotted property path.
  Update field lookups, join sets and property sorts from `label` and `label.name` to `customer.label` and
  `customer.label.name`, for example. A sibling uses its own path, such as `referred.label`. Top-level names,
  `identityPath()` and cursor fingerprints stay unchanged.
- Bulk updates and deletes with a wrapped predicate select keys first on databases that cannot read the target
  table in a sub-query (R-WRT-11).

## [0.20.0] - 2026-12-17

0.20.0 adds parameter diagnostics and source hardening (RFC 0034, M44) and `SelectSet#orEmpty` for audit-safe reads
of optional selections (RFC 0035, M45). It breaks incubating query parameters, field-form `in`/`notIn` over
converted types and checked tree reads on old H2: read the breaking entries under Changed.

### Added (incubating)

- `SelectSet#orEmpty` reads a loaded child, selected join or selected column through its accessor and otherwise
  returns the corresponding empty value without calling the accessor (RFC 0035, D-310..D-312, R-QRY-18).
- `ValueChildField#isSet()` reports whether a value child uses a set, so `orEmpty` can return an empty set
  for an unloaded set (D-312, R-GEN-26). **Regenerate your Q classes when upgrading.** With an older generated
  Q class, `orEmpty` returns `List.of()` for an unloaded `Set<...>` value child. This can cause
  `ClassCastException` at the call site until you regenerate the Q class.

### Changed

- **Breaking change for H2 before 2.3 or with an unknown version (D-303).** A checked `tree(...)` read, including
  a directly joined tree, now raises `MQ4019` before SQL if H2 is too old or version metadata is unavailable.
  Upgrade to H2 2.3.232 or later and ensure the provider reports the database version.

- **Breaking change to field-form `in` and `notIn` (R-FLT-19).** When a converter makes two different attribute
  types look like the same model type, the filter factory now raises `MQ1001` even without a `QueryParam`.
  Use operand fields whose underlying attribute types match the compared column's attribute type.

- **Breaking change to incubating query parameters (RFC 0034 Part A, D-305).** Factories now raise `MQ1514`
  when a bare `Expr.param` and its tied operand have different boxed attribute types. This can fail during static
  initialization. Use a typed `QueryParam<C>` matching the attribute type, or use the typed three-argument
  arithmetic overloads for mixed numeric operands. Existing `MQ1001` checks on converted operands take priority.
  Duplicate parameter names in one read scope now raise `MQ1513`. `MQ1512` remains for unbound reads.

  The [compatibility spike](rfc/0034-spike-results.md#breaking-section-for-r-rel-08) found **146 executions**
  that matched JDBC and now fail at the factory.

  | Operation | Previous JDBC matches |
  |---|---:|
  | `compare` | 18 |
  | Field-list `in` | 18 |
  | Sub-select `in` | 24 |
  | `coalesce` | 32 |
  | `plus` | 16 |
  | `dividedBy` | 2 |
  | Field operator with declared `valueType()` | 18 |
  | Field operator with null `valueType()` | 18 |

  The check also prevents two wrong results. On Hibernate 7.4 with MySQL 8.0.31 and again with MySQL 8.4.13,
  dividing the first row's integer value by the unchecked `String` param `"2"` returned `0` instead of JDBC's
  `0.5`.

- Grouped queries over chained sources now return the correct separate count on Hibernate 6.6. Plain chains
  still support inline counts. Client-side group counts now stream validated rows without building a list of
  groups. The driver may still buffer rows, including on PostgreSQL outside a transaction.

## [0.19.0] - 2026-12-16

0.19.0 adds correlated children (RFC 0032 Part B, M42) and more window functions with a loaded-child check
(RFC 0033, M43). It breaks the incubating `WindowSpec` record and `SourceRenderer` contract for providers: read the
migration entries under Changed.

### Added

- Incubating window functions (RFC 0033, D-290, R-SRC-04, R-PROC-36). `@Window` and `WindowField` support
  `NTILE`, `PERCENT_RANK`, `CUME_DIST` and `NTH_VALUE`, plus offsets and literal or field fallbacks for
  `LAG` and `LEAD`.
- `ChildProperty` and `SelectSet#loaded` (D-290, R-COL-22, R-GEN-29, `@Incubating`) distinguish a child
  loaded with no matches from one omitted by the fetch plan.
- `modelquery.selectAudit.ignore` accepts `Model#property` to ignore unselected reads of a property
  across readers (D-290, R-INS-20).
- Correlated children (R-FCH-25, `@Incubating`). Declare `@Child(correlated = true)` and supply a predicate over
  child and parent columns plus `maxPerParent(n)` or `unbounded()` in `FetchPlan#child`. New diagnostics cover
  invalid declarations (`MQ3409`) and unsupported plans (`MQ1711`). `MQ1309` also covers a missing parent lift.
  The test API adds `QueryAssert#child(CorrelatedChildField)` and `ChildQueryAssert#hasCorrelation`.
  The `CORRELATED_CHILD` differential catalogue compares batched rounds with per-parent loads.

### Changed

- **Migration to 0.19.0 (breaking change).** The canonical `WindowSpec` constructor now has seven components
  instead of five. Providers compiled against the previous constructor can fail with `NoSuchMethodError`.
  Append `term` and `fallback` and recompile. For the original windows, use `1` for `LAG` and `LEAD`, `0` for
  the other functions and `null` for the fallback. Update record deconstruction patterns and handle `NTILE`,
  `PERCENT_RANK`, `CUME_DIST` and `NTH_VALUE` in exhaustive `WindowFunction` switches.
- Implement `SourceRenderer#extendedWindow` for those four functions and for `LAG` or `LEAD` with an offset
  other than one or a fallback. Its default raises `MQ4014` before SQL. The existing `window` hook still handles
  offset one without a fallback and the other original windows (D-293).
- `WindowField.of` now raises `ModelQueryDefinitionException` with `MQ3032` at runtime for a wrong fixed result
  type or missing required order. The processor already reports `MQ3032` at compile time. Use `Long` for
  `ROW_NUMBER`, `RANK`, `DENSE_RANK`, `NTILE` and `COUNT` and `Double` for `PERCENT_RANK`, `CUME_DIST` and `AVG`
  (primitive equivalents work). Supply an order for all non-aggregates and for aggregates with a `ROWS` frame.
- Regenerate subtype adapters before relying on `SelectSet#loaded`.
- An existing `X#p` frame rule in `modelquery.selectAudit.ignore` now also ignores model `X`'s property
  `p` (D-290, R-INS-20). Review these rules for reads you still want the audit to catch.

### Fixed

- The select audit now counts value and map children loaded through a join plan as loaded (R-INS-20).
- Equal fields over joins of one key whose `on(...)` conditions are different instances (including capturing lambdas
  built per call) now raise `MQ1101` instead of silently sharing one rendering or being dropped.
- The select audit now skips a type when it cannot read a supertype's class file. This avoids a
  "Select-audit hook failed" warning for each affected class, such as Groovy call-site classes (#124).

## [0.18.0] - 2026-12-13

0.18.0 adds entity joins on a unique non-id key and the differential tests that gate engine optimisations
(D-282). The fetch-strategy, window-function and other Blaze-review RFCs move to 0.19.0.

### Added

- Internal reference switches for engine optimisations and a TCK differential suite over generated fixtures with
  pinned CI seeds. The TCK's `benchmarks` profile and manual `benchmarks.yml` workflow measure the reference
  and optimised paths on the same runner. The optimised path may allocate at most 2% more per operation than
  the reference. The public API is unchanged.

- Entity joins can pair anchors with a unique non-id target key in generated models and hand-written queries
  (0.18.0, D-275, D-276, D-277, D-278). Choose `CHECK` to detect duplicate keys, with a catalog proof on
  PostgreSQL and MySQL where available, or `TRUST` to use the key as supplied. Plain JPA and the Spring starter
  can opt in to an audit of trusted keys on first use.

### Fixed

- A fetch-plan child keyed on a to-one join's id skipped the join (0.17.0, D-266) even when the parent's key came
  from another column carrying that id; on Hibernate 6.6 such a key whose row an entity `@SQLRestriction` hides, or a
  dangling key, returned children the joined read excludes. The join is now skipped only when the parent's key
  column is the integral or `UUID` root id of the joined entity, read at the parent statement's root; children of join-plan
  models and of `through` children keep the join (D-271).
- The select audit listed a fetch-plan child's foreign key under `UNREAD COLUMNS` when no code read it through the
  child model. The engine selects that key to group children whether or not the plan names it, so removing it from
  the plan could not clear the warning. It is now excluded like the other engine-added keys.

## [0.17.0] - 2026-12-05

0.17.0 is a performance release for fetch plans (D-266, D-267, AC-FCH-50). There is no API change, and every
read returns the same rows as before.

### Changed

- Fetch-plan child statements key on the child's own foreign-key column (D-266, R-FCH-04): a child whose
  `foreignKey` is the `@Id` of a plain to-one join no longer renders a `left join` to the parent and a filter on the
  parent's id, so PostgreSQL can use the index on the child's key column. The join stays when another clause of the
  child statement needs it, or when the join has an `on(...)`, a treat or a bound `joinFilter(...)`. Rows are the same.
- A child load whose plan has no fetch work keeps no model rows while no hand-off observer is installed, and groups its
  children by parent as it reads them (R-INS-18, D-228). In the project's benchmark (86,000 parents with their lines,
  PostgreSQL, Hibernate 7.4) such a fetch plan reads 1.27× faster and allocates about 4% less.
- Fetch-plan reads take less work per row: rows read their values from the result tuple by alias directly, row
  objects are built with less per-row work, a child round binds its keys as one collection parameter (the vendor bind
  limit still counts every key), a child statement is reused across rounds of one read with the same key count, and
  children are grouped by parent with cheaper key lookups. Every check on child rows (MQ2601, MQ2603, MQ2604) and the
  per-key de-duplication are unchanged. In the same benchmark, the fetch plan's CPU per read falls about 22%, and its
  time goes from 1.50× to 1.28× that of a hand-written JPQL projection with a second `in` query.
- Without a hand-off observer, a fetch-plan `list` read and its child rounds map each result tuple straight to its
  model and keep only the key values the children need, instead of a row object per model (D-267, AC-FCH-50); paging,
  export, single-row reads and observed calls keep their rows. Results are the same. In the same benchmark the fetch
  plan's CPU per read falls a further 23%.

## [0.16.0] - 2026-11-23

0.16.0 covers milestone M39 (RFC 0027, D-245 to D-263): `@ElementCollection`s read as value children, element models
and map children through `@Child(through)`, and filters through an element collection, plus a select-audit setup
without `-javaagent` (D-264, D-265). Every API addition below is `@Incubating`.

### Added (incubating)

- Value children (R-FCH-19, D-247, D-251 to D-253): a `@Child(through = "...")` `List<E>` or `Set<E>` whose path ends
  at an element collection of basic values, after to-one associations only, generates a `ValueChildField<M, E>`;
  `FetchPlan#values(field)` loads it, and `values(field, q -> q.maxPerParent(n))` bounds it (`ValueChildQuery`). Each
  round's statement is rooted at the parent's entity and selects its `@Id` and the value. The values are a bag: repeats
  and `NULL` elements are kept, and a `Set` keeps the first of equal values. They are ordered by `index()` under
  `@OrderColumn`, then by the value unless it is a LOB. A converted element reads back converted.
  The values' own order puts `NULL` last on every vendor (an explicit `nullsLast`, D-261); a basic element type the
  database cannot order fails the load, so mark it `@Lob`.
- Element and map child fields declare their classes (D-259, D-260, D-261): `ValueChildField#elementType()` and
  `MapChildField#keyType()` and `#valueType()` are compared, boxed, with the element collection's, and a mismatch is
  `MQ1001` at the plan build; an element or map-key type the processor cannot read is `MQ3002`. An element child is
  recognised from its join, and a field whose `isElement()` disagrees with it, or a map field whose `isElementModel()`
  and `elementQuery()` disagree, is `MQ1713`.
- Element models (R-FCH-21, D-246, D-254, D-255): `@ElementModel(Embeddable.class)` generates columns, `ALL` and
  `MAPPER` over an embeddable, with no public `ROOT` or `query()`. A `List<C>` of it through an element collection of
  that embeddable is a `ChildField` whose query may filter, order and bound by the element's columns.
- Map children (R-FCH-20, D-248, D-256): a `Map<K, V>` field through an element collection `Map` generates a
  `MapChildField<M, K, V>`, loaded by `FetchPlan#map`, with a basic key and a basic or `@ElementModel` value. It reads
  `key()` and `value()`, never `entry()`, into a `LinkedHashMap` with no key order. Key and value converters are
  modelled for INV-3; a key converter works on Hibernate only, since EclipseLink refuses the mapping at startup.
  `MapChildQuery` filters element-model values with `where` and bounds matching rows with `maxPerParent` (D-263).
  A non-empty filter on a basic value is `MQ1714` at plan build.
- Filters through an element collection (RFC 0027 Part C, R-PROC-13, R-EXE-16, D-249, D-258): a `@FilterColumn` path
  may end at an element collection of basic values or a map's values (`path = "tags"`), or go into an embeddable
  element's attributes (`"stops.city"`), with a written `joinType`. The collection gets its `TAGS_TABLE` constant only
  when a filter column goes through it, so existing models gain no member. `exists(TAGS_TABLE, ...)` and a bare
  `exists(TAGS_TABLE)` use it, and a filter-only element join renders as R-EXE-16's semi-join, each root once.
- `ColumnField.element(model, table, type)` and its two converted overloads (R-COL-08, D-258): the value of a join
  along an element collection of basic values, the column a basic element filter reads; on anything but such a join
  it is `MQ1002`.
- `QueryAssert#values(ValueChildField)` and `QueryAssert#map(MapChildField)`, returning `ValueChildAssert` and
  `MapChildAssert` with `hasMaxPerParent` and `hasNoMaxPerParent` (R-INS-06, D-257, D-263): assert that a fetch plan
  loads a value or map child. A failure lists the children, values and maps the plan does load.
- `FieldIndex` and `FieldIndex.Resolution` carry value and map children (R-COL-23, R-GEN-33, D-262): `valueChild(name)`,
  `mapChild(name)` and their builder methods, and `Resolution` gains `values` and `maps`; the select audit reports an
  unloaded map child read as an unselected read.
- Diagnostics: `MQ3407` (a value-child or element-model field the load can't fill), `MQ3408` (an entity or embeddable
  map key, or a `Map<K, Entity>` association), `MQ1713` (a value or map statement joining another collection, at the
  plan build) and `MQ2609` (one map key twice for one parent). `MQ3011` covers a filter path ending at embeddable
  elements or reaching an association inside them.
- User guide: [Values and maps](docs/site/docs/fetch-plans.md#values-and-maps) in the fetch-plans page, with JPA and
  Spring tabs, and the value and map assertions in [Testing](docs/site/docs/testing.md).

- Select audit setup (R-INS-22, D-265): with no `-javaagent`, the JUnit session attaches the audit agent itself when it
  opens, so the test-scope dependency is the whole setup, IDE runs included. JDK 21 prints its dynamic-agent warning
  (JEP 451); the report summary names `-javaagent` or `-XX:+EnableDynamicAgentLoading` to avoid it.
  `modelquery.selectAudit.attach=auto|startup` (default `auto`) and `modelquery.selectAudit.missingAgent=fail|warn|off`
  (default `fail`), read from a system property or `junit-platform.properties`: `startup` keeps the startup-only rule,
  `warn` runs a session with no agent unaudited after one warning, and `off` runs it unaudited silently, replacing
  `classpathDependencyExcludes` for an execution that is not audited. See
  [Select audit](docs/site/docs/select-audit.md#settings).

### Fixed

- The select audit reported nothing when a `CallRecorder.wrap` decorator recorded the same calls: every recorded live
  call was taken for a portability replay because `CallRecorder` frames were on the stack, so unread columns and
  unselected reads went unreported. Only replay and dry-run frames now skip a call; a recorded call is audited (D-264).
- The `model-query-select-audit` jar no longer carries Byte Buddy's `module-info.class`, which made it read as module
  `net.bytebuddy` on a module path (D-265).

## [0.15.0] - 2026-11-18

0.15.0 covers milestone M38 (RFC 0026, D-228 to D-244): a test-scope Java agent (`model-query-select-audit`) that fails
a read of an unselected column at the reading line and reports selected columns no test ever read. Every API addition
below is `@Incubating`.

### Added (incubating)

- `model-query-select-audit` (RFC 0026 Part D, R-INS-22, D-230, D-232): a test-scope Java agent module (shading Byte
  Buddy) that hooks model record accessors, class getters and intra-model field reads as model classes load, with
  superclasses retransformed on a helper thread. When the jar is on the JUnit classpath without `-javaagent:`,
  `AuditLauncherSessionListener` fails the test session when it opens, naming the `argLine` to add; outside JUnit it
  logs one warning and does nothing.
- Hand-off observer seam in `model-query-jpa` (`HandOffObserver`, not API, R-INS-18, D-228, D-233 to D-236) and the
  `@EngineFacing` `ModelQuery.returningRow`, `ModelQuery.mapper()` and `TableField.presenceKey()`: every executor path
  returning models (`list`, `page`, `one`, `first`, `byKeys`, `export`, `stream`, the `*Returning` writes and
  `persist(..., returning)`) hands returned models and their `Row`s to the observer after the fetch plan and enrichers
  run, with a no-op default when the audit module is absent. `AuditObserver` captures the application call site once
  per outermost call, resolves selected properties from `Q<M>.fields()`, `@Join` presence keys and `@Child` fetch
  plans, and skips `PortabilityCheck` replays and hand-written mappers.
- `UnselectedColumnRead` (`AssertionError`, RFC 0026 Part C, R-INS-19, R-INS-20, D-237, D-238): thrown at the reading
  line when an unselected property is read, naming the property, reading frame (labelled `(may not have failed a test)`
  when on another thread), query call site, selection and suggested constant. Own `equals`, `hashCode`, `toString`,
  generated withers, `@Selected` reads and engine mapping/enricher reads do not count; `Row.get` and `Row.raw` reads in
  `afterMap` or a finisher count as reads. Serializer reads (Jackson 2 and 3, Blackbird, Afterburner, JSON-B getters)
  warn and never fail; `modelquery.selectAudit.ignore` suppresses matching reading frames and their synthetic lambdas;
  `modelquery.selectAudit.failOn=none` switches to report-only mode. An ignored reader never fails, but its reads of
  selected columns still count toward the unread report (D-240).
- `SelectAuditReport` (RFC 0026 Part C, R-INS-21, AC-INS-22): written on JUnit session close to
  `target/model-query/select-audit-<fork>.txt` (`modelquery.selectAudit.dir`), listing unselected reads, serializer
  reads of unselected columns, unread selected columns per call site, select set and child load (excluding engine-added
  keys and portability replays), reads of unmapped inherited fields, and unhooked models (`MODELS NOT OBSERVED`).
  `SelectAuditReport.main` / `merge` merges per-fork files into `select-audit.txt`. Each fork file records a run id
  (`modelquery.selectAudit.run`, else the parent process), and the merge keeps only the newest run and warns about
  older files; a file without a known run always merges (D-244). Test names come from a JUnit
  `TestExecutionListener`, so "across N tests" counts real tests under Surefire forks.
- The agent's engine seams (`ModelQuery.toModel(Row)`, the executor's run method and `RowSelection.ValueRow` reads)
  are a declared contract pinned by a TCK signature test; a hand-off throws when a loaded seam type was not hooked
  (D-241). With the audit jar present but no agent attached, the hand-off observer is inactive and keeps no rows
  (D-242). The module's public surface is `AuditAgent`, `AuditObserver`, `AuditLauncherSessionListener`, `ReadAccess`
  (not API), `UnselectedColumnRead` and `SelectAuditReport`, checked by an ArchUnit rule (D-243).
- User guide: [Select audit](docs/site/docs/select-audit.md) with Maven and Gradle setup tabs, Mockito and JaCoCo agent
  ordering, and the JDK 17/21 record `ClassFormatError` note.

## [0.14.1] - 2026-11-17

### Fixed

- A `@Join(entityJoin)` inside a model that was itself nested under a `@Join` crashed compilation with a
  `NullPointerException` in `QModelWriter.joinedTable`: it is now generated as `<P>_<FIELD>_TABLE =
  <P>_<JOIN>.root().named(...).presentBy(Q<Nested>.KEY)`, declared after `<P>_<JOIN>` and its parent's joined
  constants in depth-first order, and mapped through `row.scoped(<P>_SCOPE)` (R-GEN-43, D-227).
- A nested `@Join(entityJoin)` field whose name matched its entity join was wrongly refused with
  `MQ3015: constant <P>_<JOIN> is also generated for join '<join>' of <parent>`: its `SelectSet` constant now takes
  the `_SET` suffix (`<P>_<JOIN>_SET`) as at top level, avoiding collision with the entity join constant (D-227).

## [0.14.0] - 2026-11-12

0.14.0 covers milestone M37 (RFC 0025, D-222 to D-226): the portability check sees more than a call's first
statement and checks calls an application recorded. Every API addition below is `@Incubating`.

### Added (incubating)

- A `COUNT` page's content statement is checked (RFC 0025 Part A, R-INS-11, D-222): `page(..., COUNT)`, and an
  `INLINE_COUNT` page that falls back to a separate count, runs a second time as `NO_COUNT`, and the report gives
  `[count]` and `[content]` lines (`[keys]` under `primaryKeyFirst`, one `[content+count]` line for a windowed inline
  count).
- `CallRecorder` and `RecordedCall` (RFC 0025 Part B, R-INS-14, D-223): `CallRecorder.wrap(root, executor)` (with an
  `EntityManager` for the transaction state) records each executor call with its method, copied arguments (functions
  as markers), the application's call site and a count, deduplicated and bounded; a dropped or failed recording is a
  failing report line, never a failed application call.
- `PortabilityCheck.replay(...)` and `leaveOut(root, reason)` (R-INS-15, D-223): recorded calls run on every target
  with the harness's own functions, identical result lines collapse into one labelled `xN`, and a root outside the unit
  fails the check unless left out. Replay fidelity joins the limits list.
- `ModelQueryExecutorDecorator` and `ExecutorContext` in `model-query-spring-data` (RFC 0025 Part D, R-SPR-18,
  D-223): every decorator bean wraps each repository's executor, in `@Order` order, on the repository's first call,
  so a recording decorator records repository calls with the application's caller as the call site.
- `PortabilityCheck.of(PersistenceUnitInfo, config)` and `properties(...)` (R-INS-16, D-223) check a
  container-managed unit, such as Spring Boot's, from its managed classes and mapping files; values the boot cache
  can't compare are dropped and listed in the report head, connection keys excepted.
- `ProviderSupport#dialectVersion(EntityManagerFactory)`: the report head names each target checked at its dialect
  minimum and how to name the deployed version.
- A fetch plan's child statements are checked on placeholder keys (RFC 0025 Part C, R-INS-17, D-224): after a call's
  statements, each child load renders depth first on two placeholder keys of its declared key type (`in (?,?)`) and
  is reported on its own line, `label child orders.lines on TARGET: ...`. A key-grouped child renders one round; a
  key type with no placeholder, or a group function failing on one, is a failing line naming the checker's limit;
  a parent refused on a target walks no children.
- `ExecutorContext#repositoryInterface()` (R-SPR-18): the repository interface a decorator's executor serves, so two
  repositories of one root can be told apart.
- `TransactionState` (`IN`, `OUTSIDE`, `UNKNOWN`) in `model-query-portability` (R-INS-14, D-226): what
  `RecordedCall.inTransaction()` returns, instead of an `Optional<Boolean>`; `RecordedCall.times()` is a `long`, and
  `CallRecorder.create(int)` throws `IllegalArgumentException` for a negative bound.
- `ForwardingModelQueryExecutor` in `model-query-jpa` (R-SPR-18, D-225): an abstract base that forwards every
  `ModelQueryExecutor` method to a delegate, for an executor decorator to extend and override the calls it wraps. A
  method added to `ModelQueryExecutor` is added to it in the same release, so such a decorator stays compatible; a
  class implementing the interface directly breaks on a new method.
- User guide: [child statements](docs/site/docs/portability.md#child-statements) and
  [record and replay calls](docs/site/docs/portability.md#record-and-replay-calls).

### Changed

- `ChildStatements.run` (not API) renders a child load's statement and returns nothing, and every way into the
  child run checks for one or more distinct keys (D-224).
- The sweep no longer marks a query loading children "first statement only": its child statements get report lines
  of their own (D-224).
- The offline boot blanks the provider's connection keys over every unit source, named `persistence.xml` units and a
  multi-tenant connection provider included, so the stub stays the only connection (R-VND-20).
- `model-query-portability` also calls the not-API `InlineCountFallback.observe` and `ChildStatements.run` of
  `jpa.vendor` (D-139), so it still resolves at `model-query-jpa`'s exact version through the BOM.

## [0.13.0] - 2026-11-12

0.13.0 covers milestone M36 (RFC 0024, D-213 to D-220): nested models over declared joins. A `@Join` may
nest a model over an entity join, a nested model may declare its own joins, and an entity join or a joined source may
be anchored on an earlier entity join. Every API addition below is `@Incubating`.

### Added (incubating)

- `@Join(entityJoin = "name")` (RFC 0024 Part A, R-PROC-48, D-213) nests a `@QueryModel` over a `@JoinEntity` of the
  same model whose entity is the nested root; the join kind is the `@JoinEntity`'s, the nested `@PrimaryKey` decides
  presence, and flat `@Column(entityJoin)` fields may sit beside it. The new `MQ3047` refuses an unknown or mismatched
  join, `type`, `attribute` or `treat` written with it, and an `INNER` nested `@Join` below a `LEFT` entity join.
- `TableField#presentBy` accepts a joined-entity root, and a joined root named with `named(...)` starts its columns'
  property paths (`purchaser.name`) for sorts and `FieldIndex.joinSet` (R-COL-15, R-QRY-14, D-213).
- Nested models with their own `@JoinEntity` and `@JoinSource` (RFC 0024 Part B, R-GEN-43, D-214, D-217): the outer
  QModel registers each as `<PREFIX>_<JOIN>` within the `@Join` field's table, maps them through a `<PREFIX>_SCOPE`,
  and its `query(...)` takes the nested `SourceQuery` parameters depth-first.
- `JoinScope` (`of`, `entity`, `source`), `Row.scoped(JoinScope)`, `EntityJoin#within` and `SourceJoin#within`
  (R-COL-41, D-216): a scoped row reads a nested model's joined columns through the outer joins they map to, each
  pair checked when the scope is built.
- Chained entity joins (RFC 0024 Part C, R-SRC-25, R-PROC-46, D-215): a column-anchored entity join may read the
  columns of an entity join created before it, or a to-one path below that join. Joins are created in registration
  order (generated: declaration order); 2- and 3-join chains in every allowed `LEFT` / `INNER` mix match native SQL on
  H2, PostgreSQL and MySQL. Under `@Join(entityJoin)`, a nested model's own `@JoinEntity` is such a chain.
- Joined sources anchored on a column-anchored entity join (R-SRC-21, R-SRC-24, D-218): a `SourceJoin`'s outer column
  may read such a join or a to-one path below it. Every statement creates these sources after the column-anchored
  entity joins, attached to the statement root, so binding order doesn't matter and queries without one render
  unchanged. Under `@Join(entityJoin)` naming a column-anchored join, a nested model's own `@JoinSource` is generated
  on the join's root.
- User guide: [entity-join chains](docs/site/docs/source-models.md#joining-an-entity) and
  [nested models with their own joins](docs/site/docs/models.md#nested-models-with-their-own-joins).

### Changed

- `Row.scoped` stops at joined roots: a joined-root column the scope does not map throws `MQ1107` instead of reading
  the scope's own column (INV-5, D-214).
- `MQ1911` now also refuses, at build, a chain read before its join is created (previously a misleading run-time
  `MQ1003`), a join reading its own root, an `INNER` join anchored on a `LEFT` one, and a chain over a source-anchored
  join (D-215). `MQ1912` and the other join-filter messages name the join instead of printing its internal key.
- `MQ1910` now also refuses, at build, a joined source whose outer column reads an entity join the query does not bind
  (previously a run-time `MQ1003`), a source-anchored entity join, another joined source's columns (previously
  accepted only when bound in a lucky order), or, for an `INNER` source, a `LEFT` entity join (D-218).
- `MQ1912` now also refuses an `INNER` joined source whose outer column reads through a `joinFilter(...)` join,
  root-anchored ones included: such a query used to drop the outer rows the filter blanked instead of reading the
  source as absent (D-218).
- `MQ3044` narrows: a nested model's own joins under an association `@Join` are generated; it now covers name clashes
  with a declared join, an `INNER` nested join below a `LEFT` `@Join`, a nested entity join anchored on a
  `@FilterColumn` or reading its join through an association or `treat`, and a nested `@JoinEntity` or `@JoinSource`
  below a `@Join(entityJoin)` naming a source-anchored join (D-215, D-217, D-218).
- `MQ1910` also refuses, at first resolution, a joined source whose outer column reads through a to-many path from the
  root: the join used to repeat each outer row in content and export pages (D-219).
  `MQ3044` words the compile-time form of an `@On` outer column through a to-many attribute the same way.
- `MQ3046` accepts an anchor or `when` column over an earlier column-anchored entity join, and refuses one over a join
  declared after it, itself, a source-anchored join, or a `LEFT` join from an `INNER` one (D-215).
- `MQ3039` walks a child's nested `@Join` models and their own joins. `MQ1104` no longer refuses `presentBy` on a
  joined-entity root.

## [0.12.0] - 2026-11-10

0.12.0 covers milestone M35 (RFC 0023, D-204 to D-212): key groups, which read the keys of a child load or a `byKeys`
call in rounds per group so each round binds its group's range and reads one partition of a partitioned table. Every
API addition below is `@Incubating`.

### Added (incubating)

- `KeyGroups` (RFC 0023, R-FCH-18, R-EXE-18, D-204 to D-206): `KeyGroups.by(keyType, group)`, `bind(param, value)` per
  `QueryParam`, and a compulsory ending, `verifyMissing(all)` (a key with no row is re-read with `all`'s values;
  `MQ2608` is logged once per definition) or `assumeInRange()` (a row outside its key's range is not read).
- `ChildQuery#keyGroups` loads a child's keys in rounds per group, and `ModelQuery.Builder#keyGroups` makes `byKeys` and
  `one(q, key)` read their keys the same way. Spring's `findAllByKeys` and `findByKey` take such a query unchanged. A locked
  grouped `byKeys` forms its rounds in sorted key order (D-210).
- `KeyGroups.byComposite(group)` groups a composite primary key, read as the list of its columns' values, without a
  raw cast (D-212).
- `KeyGroups.Builder#groupWhen(GroupingRule, all)` and `GroupingRule` with `minKeysPerGroup(n)` and `maxGroups(n)` let
  each call decide from its distinct keys and groups whether to group (D-208).
- New codes: `MQ1708` (a key-group definition that does not fit its child or query, or a group param read in a way
  the child does not allow, D-209; under `verifyMissing` or `groupWhen` also a group param read as `EQ`, `NE`, under
  `NOT`, inside an expression or as a bound in both directions, which the catch-all re-read could miss, D-211),
  `MQ2215` (a query with key groups read by anything but `byKeys` or `one(q, key)`, D-207), `MQ2607` (a group function returned `null`) and the logged `MQ2608`.
- `ModelQuery#buildQuery(cb, phase, options, perRound)` is now public, `@EngineFacing`.
- User guide: [child loads over partitioned tables](docs/site/docs/fetch-plans.md) and
  [key groups on a partitioned table](docs/site/docs/reading-keys.md), with the measured cost guidance.

### Changed

- `MQ1512` is narrowed: a param a child model reads that the child's key groups bind is no longer `MQ1512`; one that
  neither the model nor the groups bind still is. When the child model's own `keyGroups` bind it, the `MQ1512` says
  to set `ChildQuery#keyGroups`: a child load does not use the child model's groups.

## [0.11.1] - 2026-10-25

### Fixed

- On Hibernate 7.4.14, `notOfType` over a LEFT-joined `JOINED` node kept the excluded subtypes' rows: Hibernate
  (HHH-20818) dropped the subtype joins its type read needs under the `OR` that keeps an absent join. It now renders
  `CASE WHEN TYPE(...) IN (...) THEN 1 ELSE 0 END = 0`, which keeps the same rows on every line (D-203).
- On Hibernate 7.4.14, an `exists` over a treated root under `or` was refused with `MQ4016`: Hibernate renders the
  treat as a discriminator restriction in a join condition, a shape the preflight now recognises (D-203).
- The tested 7.x line is now Hibernate 7.4.14.Final (was 7.4.11.Final).

## [0.11.0] - 2026-10-25

0.11.0 covers milestones M31 (D-184), M32 (D-185), M33 (D-193) and M34 (D-197 to D-202): faster flat reads, with no
compiled or cached query API; report SQL from RFC 0020 (joined sources, aggregates, null-safe equality and
`count(*)`); RFC 0021's entity joins off joined sources and request-bound join filters; and RFC 0022 Parts B to D:
entity joins anchored on outer columns with a static `when`, request-bound values in expressions, and joined-entity
row counts. RFC 0022 Part A, the portable entity-join renderer on Jakarta Persistence 3.2, is deferred (D-200). Every
API addition below is `@Incubating`.

### Added (incubating)

- Entity joins anchored on outer columns (RFC 0022 Part B, D-197, R-SRC-25, R-PROC-46): `@JoinEntity.On(column = ...)`
  and `EntityJoin.on(column, idAttribute)` join an entity with no joined source, on the root's columns or a to-one
  path from it, LEFT or INNER; `@JoinEntity.When(column, value)` and `EntityJoin#when` AND one static equality into
  the join's `ON`, for a polymorphic reference. `MQ1911` and processor `MQ3046` cover the refusals, an `INNER` join
  whose anchor or `when` column reads through a join filter is `MQ1912`, and the `MQ4015` CTE gate now applies only to
  a join anchored on a joined source (AC-SRC-59 to AC-SRC-62, AC-PROC-49). A grouped query counts its groups through
  the provider's copy, which keeps the join (D-197).
- Request-bound expression values (RFC 0022 Part C, R-COL-40, D-198, D-201): `QueryParam.of(name, type)` and
  `Expr.param` read a typed placeholder anywhere an expression goes, and `bind(param, value)` on
  `ModelQuery.Builder` and `SourceQuery.Builder` holds its value on the built query. A param a rendered expression
  reads and the query does not bind, or two params sharing a name, are `MQ1512` at build; a null, mistyped or
  unbindable value is `MQ1502` at bind. Every statement binds what it renders, the builder copies carry the bindings,
  and a definition bound per request is checked once per definition key (AC-COL-59 to AC-COL-63).
- Joined-entity aggregates and row counts (RFC 0022 Part D, R-AGG-19, R-PROC-47, D-199, D-202):
  `@Aggregate(entityJoin = ...)` reads `attribute` and `FIRST_BY`'s `orderBy` relative to a named entity join, and an
  eligible INNER entity join makes a count of that entity or a join below it `count(*)`; a LEFT one keeps the first
  basic id attribute. A filtered COUNT over no rows is 0 on every line. A nonempty `entityJoin` combined with
  `expression` is `MQ3046` (AC-AGG-31, AC-AGG-32, AC-PROC-50).
- Entity joins off joined sources (RFC 0021, D-193, R-SRC-23, R-SRC-24, R-PROC-46, R-VND-32): `EntityJoin` and
  `ModelQuery.Builder#joinEntity`, plus `@JoinEntity(name, entity, source, type, on = @JoinEntity.On(field, id))`,
  `@Column(entityJoin = ...)` and `@FilterColumn(entityJoin = ...)`, join an entity's full id to one joined source, LEFT or INNER, root-anchored in every read statement
  (AC-SRC-53 to AC-SRC-58, AC-PROC-48). Invalid definitions are `MQ1911` or processor `MQ3046`.
  `ProviderSupport#entityJoins()` serves Hibernate 6.6 and 7.4; `MQ4014` now also refuses a missing hook, a
  provider unable to attach the entity join to the root, or a renderer that breaks the one-`on` contract, before SQL.
  An entity class the render options' metamodel rejects as unmapped is `MQ1911`; without a metamodel the provider
  decides.
- Request-bound join filters (R-COL-39, D-194, AC-COL-54 to AC-COL-58): `ModelQuery.Builder#joinFilter` ANDs
  a filter into one LEFT join's ON alongside its key predicate or static `TableField.on`, in one provider call.
  A second filter replaces the first; all-skipped terms remove it. Invalid filters are `MQ1912`, at build or
  first resolution as D-194 specifies (also on every treated root-id count); so is an `INNER` join below a filtered join, at its first statement (D-195,
  declare it `LEFT`).

- Joined sources (RFC 0020 Part A, D-185, D-187, R-SRC-21, R-SRC-22, R-PROC-44): `SourceJoin` and
  `ModelQuery.Builder#joinSource` join a unique `SourceQuery` on its full key, `LEFT` or `INNER`, in every statement
  (content, count, paging, export, `byKeys` and fetch-plan reads). `@JoinSource` and `@SourceColumn` generate
  `query(...)` taking each joined source (AC-SRC-42 to AC-SRC-51, AC-PROC-46). `SourceRenderer#join` is the provider
  hook, served by `model-query-hibernate` on both lines. A non-unique source, a partial key, a second walk or a converted or differently typed hand-written key is
  `MQ1910`, a lock is `MQ1903`, a returning write is `MQ1809`, and a misdeclared annotation is `MQ3044`; a `@Child`
  model that joins a source is `MQ3039`. See [Source models](docs/site/docs/source-models.md#joining-a-source) for the
  cost of a joined source.
- First value in a group (Part B, R-AGG-16, AC-AGG-18, AC-AGG-19): `Agg.firstBy(value, order, more...)` appends the
  root's id so ties pick the same row everywhere, on PostgreSQL and H2. MySQL and `OTHER` are `MQ4015`
  (`AggregateFeature.FIRST_BY`, `VendorProfile#aggregates`), a provider without `AggregateRenderer#firstBy` is `MQ4014`,
  and a to-many value or an aggregate order key is `MQ1412`. The docs give the portable ranked-source route.
- Filtered aggregates (Part C, R-AGG-17, AC-AGG-20 to AC-AGG-22): `AggregateField#filter` and
  `@Aggregate(filter = ...)` with the new `FilterDefinition`, rendered with `FILTER (WHERE ...)` or an equal `CASE`;
  `MQ1412` for the refused shapes.
- Exact averages and rounding (Part D, R-AGG-18, R-COL-37, AC-AGG-23 to AC-AGG-26): `Agg.avgExact` as
  `sum / count` over `BigDecimal`, `Agg.round` and `Expr.round` (half away from zero, scale 0 to 30), and
  `@Aggregate(scale = ...)`; an `AVG` field typed `BigDecimal` is the exact average. `MQ1411` for a `Double` or `Float`
  input or a scale out of range; `AggregateRenderer#exactAverage` is the provider hook. `@Aggregate(orderBy = ...)` and
  the `FIRST_BY` function complete the annotation (R-PROC-45, AC-PROC-47, `MQ3045`).
- Null-safe equality (Part E, R-FLT-29, AC-FLT-37 to AC-FLT-39): `notDistinctFrom`, `distinctFrom`,
  `notDistinctFromColumn` and `distinctFromColumn`, the column forms native on H2 and MySQL
  (`VendorProfile#nativeNullSafeEquality`) and a two-valued portable form otherwise. A `null` value is a value, not `MQ1301`; write it as a typed `null`.

### Added (docs)

- [Entity joins](docs/site/docs/source-models.md#joining-an-entity):
  generated and hand-written forms off a joined source and off the root's columns, the static `when` term, INNER
  column anchors, the narrowed vendor gate, statement rendering and cost per vendor;
  [join filters](docs/site/docs/models.md#join-filters): request values in ON, replacement, skipping and refusals;
  [request-bound values](docs/site/docs/subqueries-expressions.md#request-bound-values): `QueryParam`, `Expr.param`
  and `bind`; [aggregating a joined entity](docs/site/docs/grouped-queries.md#aggregating-a-joined-entity):
  `@Aggregate#entityJoin` and the row-count rule.

- [Joining a source](docs/site/docs/source-models.md#joining-a-source) and the report aggregates in
  [Grouped queries](docs/site/docs/grouped-queries.md): the cost of a joined source, `firstBy` and its portable
  ranked-source route, filtered and exact aggregates.
- [Hot paths](docs/site/docs/performance.md): measured read costs, when to use `JdbcClient`, and guidance on large
  flat reads and keyset exports.

### Changed

- The `MQ4015` CTE gate on entity joins narrows to joins anchored on a joined source: a column-anchored join needs no
  database fact and renders on `OTHER` (R-SRC-25, D-197).
- A filtered COUNT over no rows is 0 on both provider lines: Hibernate 7.4 renders it as `sum(case … else 0 end)`,
  which is NULL over no rows, so the engine wraps it in `coalesce(..., 0)` (R-AGG-17, R-AGG-19, D-199). Non-count
  filtered aggregates keep their existing empty-input result. The `agg-20`, `agg-22` and `agg-29` SQL snapshots
  changed.
- Entity-join and joined-source columns now carry their join in `identityPath` (`entity(<join>).<attr...>`,
  `source(<name>).<field>`; roots stay unprefixed), so a joined column never shares a root attribute's cursor
  identity (AC-PAG-33, D-196). This changes cursor fingerprints for those columns only. A to-one column below an entity join resolves by its model field name. A `JoinPlan` (fetch plan)
  over a named source or entity-join column is refused with `MQ1003` (AC-FCH-05).

- A count of a table's identity renders `count(*)` where no row the statement reads can leave the identity null
  (Part F, R-AGG-19, AC-AGG-27 to AC-AGG-29): `Agg.count(table)`, a count of the id column, `@Aggregate(fn = COUNT)`,
  a correlated count and the page total. The SQL text changes, the results do not; a test that matches the statement's
  text sees `count(*)` where it saw `count(t.id)`. A `LEFT` hop, a treated node or a statement with a customizer keeps
  counting the identity.
- `list` reads with no fetch plan map tuples straight to models. On the PostgreSQL 16 benchmark's 86k-row,
  12-column read, median time roughly halves
  (194 / 203 → 92 / 108 ms on Hibernate 6.6 / 7.4), and allocation falls from 393 / 429 to 109 / 155 MB per call.
  Behaviour, SQL and the public API are unchanged.
- Immutable builders (`ModelQuery`, `SourceQuery`, `FetchPlan`, the write models and others) carry a
  `@CheckReturnValue`, so Error Prone flags an ignored `select(...)` or `where(...)` result at compile time instead of
  `MQ1202` at run time (D-183).
- The `LikeMode.EXACT` javadoc says the pattern is rendered with `escape ''`, so a `\` in it cannot escape a wildcard.
- The custom-operators page explains how pgjdbc's `prepareThreshold` leads to generic plans that skip a trigram
  index, and how to avoid it.
- `first(q)` and `one(q)` order a column that may be NULL with the vendor's null precedence also when an outer join
  (the provider's join type or the statement's record for a joined source or entity join), an embedded parent or a
  `TREAT` sits above it; only a column with none of these sorts plain ascending (R-EXE-12). This can add the null
  precedence to a statement that sorted plain ascending before.

### Upgrade notes
- A count of a table's identity renders `count(*)` where no row the statement reads can leave the identity null. The
  results are the same; a test matching the statement's text sees `count(*)` where it saw `count(t.id)`.
- Under inline value handling, a plain CASE result in an expression is a bind parameter, not an inlined literal, so a
  statement-text assertion on it sees a placeholder.
- Where `first(q)` now renders the null precedence, an index may no longer satisfy `ORDER BY ... LIMIT 1`; check the
  plans of such queries.

## [0.10.0] - 2026-10-22

Nothing is frozen yet: every public type stays `@Incubating`, and the additions below are all `@Incubating`.
0.10.0 covers milestones M25–M30 (D-176). Several behaviour changes (see the upgrade notes) can change the SQL, the
rows or the diagnostics of a 0.9.0 model.

### Added (incubating)
- Custom filter operators (RFC 0017, D-167, R-FLT-20..22): immutable `FilterOperator` definitions with
  `OperatorRenderer` and `OperatorContext`, attribute checks, feature requirements and value preparation;
  `Filters.op` and `Having.op` accept values, optional values or fields. Values bind for every statement;
  both an operator and its negation drop NULL-column rows. Renderer or preparation failures are `MQ1313`.
  Reuse constants for identity equality; inspection records `Condition.Kind.OPERATOR` and `FilterMatchers.op`
  matches the definition (AC-FLT-21, AC-FLT-23, AC-FLT-25..27).
  See [Custom operators](docs/site/docs/custom-operators.md).
- Mapping-aware operator operands (D-168..D-170, R-FLT-21, R-VND-24): `OperandBinder` and
  `ProviderSupport#operands` let Hibernate 6.6.x and 7.4.x bind enums, converted attributes and arrays by the column's
  mapping. Without a mapping-aware binder, only strings, `java.lang` or `java.math` numbers and `java.time` values
  bind; other operator values, including `Boolean` and `UUID`, are `MQ1502`. A binder returning null, throwing or
  reusing a bound parameter is also `MQ1502` (AC-FLT-22).
- Operator feature gates (R-VND-23): `OperatorFeature`, `VendorProfile#operators`, `ProviderSupport#operators` and
  `RenderOptions#withOperatorGate` check the vendor first (`MQ4015`), then the provider (`MQ4014`), before any
  statement. `RenderOptions#withOperandBinder` supplies the mapping-aware binder. `PortabilityCheck` reports missing
  features per target when an operator's value is present; an empty `Optional` is skipped (AC-FLT-24, AC-FLT-32).
- Hibernate pattern operators (D-171, R-VND-23): `HibernateOperators.ilike(LikeMode)` serves PostgreSQL and H2,
  and `regexMatch()` serves PostgreSQL, taking its pattern unconverted (D-174). `ilike` prepares patterns like `like`,
  and Hibernate answers it by the dialect's `supportsCaseInsensitiveLike()` (D-175), so CockroachDB's dialect is served
  by the provider (still `MQ4015` from the vendor check) and 7.4's Spanner PostgreSQL dialect is `MQ4014`; MySQL is
  refused rather than emulated (AC-FLT-21, AC-FLT-24). Case-insensitive string filters over JPA `@Convert` attributes
  now convert through the operand binder (D-177, Q-30 resolved; see below).
- Hibernate containment operators (D-172, R-VND-23): `arrayContains()`, `arrayOverlaps()` and `jsonbContains()`
  serve PostgreSQL's array `@>`, array `&&` and jsonb `@>` predicates (the array operators take boxed arrays, D-172); H2 and MySQL are refused before execution
  (AC-FLT-24).
- Hibernate full-text operator (D-173, R-VND-23): `fullTextMatch(configuration)` serves PostgreSQL with
  `plainto_tsquery`, binding request text and rendering the validated configuration as a literal to match expression
  indexes. An invalid configuration is `MQ1315`; blank or stop-word-only text matches nothing (AC-FLT-32).
- Inline count mode (RFC 0018 Part A, D-177, R-EXE-15): `CountMode.INLINE_COUNT` reads a page's exact total and
  `hasNext` from a `count(1) over ()` window on the page statement (or step-1 key query) when that statement returns
  exactly the rows `COUNT` counts; falls back to `COUNT`'s statements otherwise, producing the same total and
  `Slice` (`AC-EXE-21`). Gated by `ProviderSupport#inlineCounts(EntityManagerFactory)` (R-VND-27, default false),
  answered from Hibernate's dialect window function support. See [Paging and export](docs/site/docs/paging-export.md).
- Converted ignore-case binding (RFC 0018 Part B, D-177, R-FLT-07, R-VND-24): `OperandBinder#converts` (default false)
  reports whether an expression's mapping applies a JPA `AttributeConverter`. Where true, `likeIgnoreCase` and
  `Having.likeIgnoreCase` render `lower(col) LIKE lower(?)` and `eqIgnoreCase` and `Having.eqIgnoreCase` render
  `lower(col) = lower(?)`, binding the converted pattern or value through the binder and folding both sides in SQL.
- Explicit binding under inline value handling (RFC 0018 Part C, D-177, R-FLT-08, R-VND-28):
  `ProviderSupport#inlinesValues(EntityManagerFactory)` (default false) and `RenderOptions#withInlinesValues` and
  `#inlinesValues` detect Hibernate's `hibernate.criteria.value_handling_mode=inline`. Under this setting, every filter
  comparison, membership chunk, range, ignore-case parameter, call-time key (`one(q, key)`, `byKeys`,
  primary-key-first pages), keyset cursor, fetch-plan round key, and update assignment binds explicitly as a statement
  parameter via `@EngineFacing` `ValueOperands` and `ParameterSink`. Where no binder types the column, a value of a
  mapping-dependent type (an enum, `Boolean`, `UUID`, array, or a converter's non-JDK attribute type) fails with
  `MQ1502` before any statement runs.
- Source models (RFC 0013, D-143): `@SourceModel(root = OrderItemEntity.class)` declares a model read as a common
  table expression rather than a select, so a read the Criteria API cannot express becomes one generated model with
  the compile-time checks an entity root gets. `QQuantitySource.source()` builds a `SourceQuery`, which carries the
  `where` and `having` of the CTE body, and `QQuantityFeed.query(source)` roots an outer model at it, generated with
  `TableField.source(...)` and `ColumnField.over(...)` columns: the CTE is rendered before the outer select, so an
  outer query filters, sorts, pages, keysets or exports the rows a plain, grouped, windowed, combined or recursive
  source produces. `QQuantitySource` has `source()` in place of `query()`, `ALL`, `KEY` and `GROUP_KEYS` where the
  source groups, and no `MAPPER` and no write method; `ModelQuery#source()` and the three-argument
  `ModelQuery.builder(root, mapper, source)` root a hand-written query at one. A source is one statement, so a `@Child` on
  it is `MQ3030`, a `@Join` on a model rooted at one is `MQ3035`, a `@Child` whose child model is rooted at one is
  `MQ3039`, and a field naming no source field is `MQ3001`; a source key that is neither the root entity's id, for an
  ungrouped source, nor the full `@GroupBy` set, for a grouped one, and a group key nullable in its mapping, are
  `MQ3031`; a `root` that is neither an `@Entity` nor a `@SourceModel`, or both, is `MQ3038`, and an outer
  `@PrimaryKey` that is not exactly the source's key is `MQ3036` (R-PROC-35, R-PROC-39). `generateChanges` on a model
  rooted at a source is the new `MQ3040` rather than ignored: a write needs an entity root, and neither a source nor
  an outer model over one generates a change set (R-GEN-37, D-145). See [Source models](source-models.md).
- Window fields (RFC 0013, R-SRC-04): `@Window(function = ..., argument = ..., partitionBy = ..., orderBy = ...,
  frame = ...)` on a `@SourceModel` field selects a `WindowFunction` over the CTE — `ROW_NUMBER`, `RANK`,
  `DENSE_RANK`, `LAG`, `LEAD`, `FIRST_VALUE`, `LAST_VALUE`, `SUM`, `AVG`, `MIN`, `MAX` or `COUNT` — with
  `WindowFrame` for the framed aggregates, and `WindowField` as the generated constant the field is read through, so
  an outer query filters and sorts on the result like on any column. `@Window` outside a source model is `MQ3033`,
  and a term naming no attribute, an argument where the function takes none or none where it needs one, a result type
  that is not the function's, or an order-sensitive function without `orderBy` is `MQ3032` (R-PROC-36).
- Set operations and `@Discriminator` (RFC 0013, R-SRC-06, R-PROC-38): `SourceQuery#union`, `#unionAll`, `#intersect`
  and `#except` combine two sources that read the same shape, and a branch — a `@SourceModel(shape = ...)` — fixes its
  key column to a constant with `@Discriminator(value = "...")`, which is what makes the combined rows unique by key.
  Two branches of one `union` or `unionAll` sharing a value are `MQ1904`, and a branch whose fields differ from its
  shape's by name, position, Java type, converter, `@Enumerated` or temporal mapping, or in number, is `MQ3034`. A
  source with no unique key — one whose `@PrimaryKey` is not unique in the source, or a combination whose keys
  collide — is refused where a read identifies a row by its key, with `MQ1901` for a `keyset()` or
  `primaryKeyFirst(...)` over one and `MQ2212` for an `export`, `byKeys`, `one(q, key)` or fetch plan over one; an
  offset page over a non-unique source orders by every selected column as a tie-breaker.
- Recursive sources (RFC 0013, R-SRC-07, D-144): a `@Depth Integer` field makes a source recursive, and its
  `source()` requires the step and the limit before it is built: `recursive(step -> step.childKey(...).parentKey(...),
  maxDepth)` names the two key columns, while `where(...)` selects the seed rows. A `maxDepth` below 1 or above
  `Integer.MAX_VALUE - 2`, a `recursive(...)` on a model with no `@Depth`, a `@Depth` model built without
  `recursive(...)`, and a `@Depth` that is not exactly one `Integer` field are `MQ1902` or `MQ3037`; a recursive
  source carrying `@Window`, `@Aggregate` or `@GroupBy` is `MQ3037`, which every database forbids in the recursive
  term. A tree deeper than `maxDepth` is refused with `MQ2701`, naming the model, the limit and the key of the first
  row past it, and a graph that closes a cycle with `MQ2702`, naming the model and the first key the cycle clause
  marked; both are read from the statement's own first row, so a too-deep tree is refused before any page is
  returned, with no extra query.
- Running a source (RFC 0013, R-SRC-10, D-143): a query over a source is a CTE, so the provider needs the new
  `@Incubating SourceRenderer` of `core`, which `ProviderSupport#sources()` returns (empty by default; `window`, `combine` and `recursive` default to `MQ4015`), and the
  target's `VendorProfile` has to answer `true` for every `SourceFeature` the source uses — `CTE`, `RECURSIVE`,
  `WINDOW`, `UNION`, `INTERSECT` or `EXCEPT` — and to leave room above its `maxRecursionDepth()` for a recursive
  one's `maxDepth + 2`. A factory whose provider has no `SourceRenderer` is `MQ4014`, a target that lacks a feature
  or the depth is `MQ4015`, and both are raised at build time, before any statement, so the portability dry run
  refuses the target with no database attached. H2 2.2+, PostgreSQL 14+ and MySQL 8.0.31+ have all six (`vendor/41`).
  `MQ1903` refuses a row lock on a query that reads a source, because a locking clause cannot follow the CTE;
  `MQ1905` refuses a hand-written `ColumnField.of` or `TableField.join` over a source root, which the processor's
  metamodel cannot check, in favour of the generated `ColumnField.over(...)`; and `MQ1906` refuses a source `where`
  predicate whose path crosses a to-many join, which no join inside the CTE can express, and points at
  `Filters.exists(path, inner)`.
- A [Source models](source-models.md) docs page covers the source, its key, the outer model and set, window and
  recursive sources, with the provider and vendor facts they need, the vendors each feature runs on, and what does
  not work yet: a window reading rows another transaction wrote, MySQL's export cost, an emulated `cycle`, the
  empty-result race under `READ COMMITTED`, and a CTE column name that is a reserved word.

### Changed
- The Tier-1 MySQL floor rises from 8.0 to 8.0.31 (`vendor/41`, RFC 0013, D-143): `intersect` and `except` arrive in
  8.0.31, so the version the Tier-1 matrix runs drops to the first release with the whole of the source feature set
  listed above. `VendorProfile` carries no server version, so an older 8.0.x is unsupported rather than refused;
  8.0.0 to 8.0.30 are past end of life.

- A source CTE's columns are named `mq_<property>` by the engine (D-146), so a field named `year` or `order` cannot
  collide with a vendor reserved word; properties, sort matching and generated code are unchanged. `ProviderSupport#sources()`
  returns the one hook, `core.SourceRenderer`. `Builder#discriminator` takes a key column and `Builder#depth` a column of
  the fields, a recursive step's `childKey` and `parentKey` share one column type, and `combine` over sources whose
  fields differ in order, type or converter is `MQ1904`.
- `WindowField` joins `SelectField`'s sealed permits (RFC 0013), so an exhaustive `switch` over `SelectField` needs a
  new case and already-compiled code meets a `MatchException`.
- `MQ3031` checks an ungrouped source's `@PrimaryKey` against the root entity's id as a whole (D-149, RFC 0014): a
  source over an `@IdClass` or `@EmbeddedId` entity now compiles with every id column as its key, where it was refused
  for keying more than one column, and the message no longer calls the key "one row's key".
- Filter-only to-many joins render as correlated `exists` semi-joins (RFC 0018 Part D, D-177, D-180, D-181, R-EXE-16):
  where a statement's `where` makes a to-many join that nothing else in the outer statement keeps, its terms that join
  or nest a sub-query render inside one correlated sub-query over a second root of the same entity:
  `exists (select 1 from <entity> r2 <joins> where r2 = r and <terms>)`. Root terms (those that make no join and no
  sub-query) stay on the outer statement (`D-181`). Result rows and aggregates change to match:
  1. `list`, `stream` and offset pages return each root entity once rather than repeating it per matching child; export
     and keyset pages stop ending prematurely with short pages;
  2. `one(q)`, `one(q, key)` and `byKeys` return the root entity where they previously threw `MQ2003`;
  3. Grouped aggregates count each root entity once instead of multiplying by matched children;
  4. Locked reads (`LockModeType`) run where they previously threw `MQ2211`, leaving sub-query tables unlocked;
  5. A customizer that resolves the filter's child path through `built.joins()` creates a separate outer join rather
     than reusing the filter's join, multiplying rows by all children (not only matching), and `query.getRestriction()`
     is now the `exists`.
  A customizer's join, or a shape the semi-join excludes (a treated node, a having, or a selected column, order or
  group key that keeps the to-many join, or a fetch-plan through load), retains the outer join as before and continues
  to duplicate rows.
  PostgreSQL semi-joins ran ~2–3.5x faster in benchmarks, whereas MySQL 8.0 was 1.4–3.6x slower due to duplicate
  weedout and a second root lookup; check real plans, as no unique-per-root bypass is provided.
- Unsupported mapping-dependent inputs fail under inline value handling (RFC 0018 Part C, D-177, R-FLT-08): under
  `hibernate.criteria.value_handling_mode=inline`, where no binder types a column, every value of an enum, `Boolean`,
  `UUID` or converted column that previously ran with an inlined literal now fails with `MQ1502` before any statement
  runs: not only filters, but primary keys in `one(q, key)`, `byKeys` and primary-key-first pages, keyset cursors and
  fetch-plan child loads.
- Case-insensitive filters over converted attributes return matching rows (RFC 0018 Part B, D-177, R-FLT-07):
  `eqIgnoreCase`, `EXACT` and `STARTS_WITH` over JPA `@Convert` attributes (such as `SKU:`) now return matching rows
  where they previously missed; `CONTAINS` and `ENDS_WITH` previously succeeded only by accident of their leading `%`.
  Matches require converters with the folding property (`lower(conv(x)) = lower(conv(y))` iff `lower(x) = lower(y)`).
  Without a mapping-aware binder, values remain compared unconverted.
- Primitive basic attribute binding under Hibernate 6.6 (D-179): Hibernate 6.6 reports primitive node types (`int`,
  `boolean`) as JPA basic types; the operand binder accepts them so typed inserts and filters bind rather than failing
  with `MQ1502`.
- Source `where` parameter binding (D-179): an `Expr.value` in a source's `where` now binds under the default setting,
  where before its parameter was never bound and the statement could not run.

### Upgrade notes
- The Tier-1 MySQL floor is 8.0.31; 8.0.0 to 8.0.30 are unsupported.
- An exhaustive `switch` over `SelectField` needs a `WindowField` case.
- A filter-only to-many join now renders as a correlated `exists` semi-join, so `list`, pages and grouped aggregates
  return each root once. A customizer that resolves the filter's child path through `built.joins()` now gets its own
  outer join, and `query.getRestriction()` is the `exists`. On MySQL, check the plans of such queries.
- Under `hibernate.criteria.value_handling_mode=inline`, an enum, `Boolean`, `UUID` or converted value with no binder
  for its column now fails with `MQ1502` before any statement runs, keys, cursors and fetch-plan child loads included.
- `eqIgnoreCase`, `EXACT` and `STARTS_WITH` over a `@Convert` attribute now compare converted values, which is correct
  only for a converter that keeps case folding.

## [0.9.0] - 2026-10-14

Nothing is frozen yet: every public type stays `@Incubating`. The additions below are all `@Incubating`. Four
behaviour changes (see the upgrade notes) can change the SQL or the diagnostics of a 0.8.0 model.

### Added
- `@BindQueryModel(model = OrderView.class, root = OrderEntity.class)` (D-134, R-PROC-28, R-GEN-35), repeatable and
  allowed on a type or a `package-info`, binds a query model compiled without its entity, in a module that depends on
  `model-query-annotations` only. The processor reads the model from the classpath, runs every check against the bound
  root and generates its QModel in the binding's package. `@BindUpdateModel` and `@BindInsertModel` bind update and
  insert models the same way, and `@BindQueryModel` takes `generateChanges` and `generateInserts` (D-141). A model bound
  twice for one kind, or bound and annotated, is `MQ3023`, and so is a binding that would generate one class name with
  another binding, of any model, or with an annotated model in the compilation (which still generates its own); a model,
  no-arg constructor, setter, `@Join` getter or column getter the generated classes can't reach from that package is
  `MQ3024`.
- A bound model may nest, through `@Join` or `@Child`, a model that is annotated or bound in the same compilation, and
  its QModel names the nested QModel in that binding's package (R-PROC-31, D-142); any model may nest a bound one. On a
  bound model, a nested model that is neither is the new `MQ3026`, and one that is not public is `MQ3024`. A binding
  whose root, or a nested model's, another processor generates is retried in a later round as an annotated model is
  (D-107), and reports `MQ3017` on the binding if the class never appears. The processor option
  `-Amodelquery.aggregating=true` (R-PROC-34, D-140) makes Gradle treat it as aggregating, which a module needs when a
  model nests a bound model whose binding is in another source file; it is isolating otherwise.
- `@Computed.value` defaults to `void.class` (source and binary compatible), and `@BindQueryModel(expressions =
  @BindExpression(field = "net", value = RowNet.class))` supplies the `ExpressionDefinition` of a bound model's
  valueless `@Computed`, or turns an `@Aggregate` into an expression aggregate, since the model's module cannot compile
  a definition over the entity (R-PROC-29). A valueless `@Computed` with no `@BindExpression`, or on an annotated model,
  and a `@BindExpression` that matches no such field, are the new `MQ3025`.
- The "Models in an API module" docs section covers the module layout, a binding, `@BindExpression` and the Maven and
  Gradle setup, with the Gradle `compileJava` input that an annotation-only edit to a bound model needs (D-140).
- The new `model-query-portability` artifact, on `model-query-jpa` only (resolve it at `model-query-jpa`'s exact
  version, through the BOM: D-139) and meant for test scope, boots a factory per
  target vendor with no database (D-133, R-INS-10): `Target.of(vendor)` or `Target.of(vendor, "15.4")`, a recording
  deny-by-default stub `DataSource`, and `ProviderSupport#offlineProperties(DatabaseVendor)`, which
  `model-query-hibernate` implements for Hibernate 6.6 and 7.4; a provider without it, or a boot that reaches JDBC,
  is the new `MQ4013`. `PortabilityCheck.of(unit or classes, config)` runs the real executor on it per target
  (R-INS-11, R-INS-12): `call(...)` and `callOutsideTransaction(...)` with the real signatures, `sweep(holders...)`
  over `static final` definitions with `skip(holder, field, reason)`, and `assertPortable()`, which reports one line per
  call and target, `REACHED` with the SQL (marked "first statement only" where a later statement is not checked),
  `REFUSED`, `REFUSED_AFTER_STATEMENT`, `NO_STATEMENT` or `HARNESS_ERROR`, then one line per skipped definition with
  its reason, and fails unless every result is `REACHED`.
  The targets default to `config.targetVendors()`, and one outside them is `MQ4012`.
  The TCK runs the dry run on H2, PostgreSQL and MySQL on both Hibernate lines with no container (AC-INS-11): it
  reproduces every vendor-dependent refusal of the row-lock, returning, conflict, `nextval` and to-one-id criteria,
  and a first statement it reaches equals the live run's SQL snapshot wherever the live run committed one. A new
  "Portability" docs page covers declared targets, the dry run beside a Testcontainers matrix, and what it cannot
  decide.
- Declared target vendors (D-133, R-VND-19, R-SPR-17): `ModelQueryConfig.targetVendors(DatabaseVendor first,
  DatabaseVendor... more)`, `targetVendors(Collection)` and `targetVendors(String...)`, read by `targetVendors()`, and
  the property `modelquery.target-vendors`. A factory whose configured or detected vendor (not its profile's, so
  MariaDB is a valid target) is not listed is the new `MQ4012`, naming the factory, the vendor, how it was found and
  the list: from `ModelQueryExecutor.create`, from the new `ModelQueryConfig.checkTargets(EntityManagerFactory)`, and
  in Spring at startup, where a `BeanPostProcessor` enabled by `modelquery.target-vendors` alone checks every eager
  `EntityManagerFactory` bean against that list and reports every failing one in one `MQ4012` (a lazy factory is
  checked when its first executor is built; targets declared by a configurer or config bean are checked when a
  repository is created; a factory bootstrapped in the background, `bootstrap-mode=deferred` or `lazy`, is checked once
  the singletons exist, so the check never waits on its build). An empty list is `MQ4003`,
  an unknown name `MQ4001`, whose message now names `modelquery.target-vendors` too; an application `ModelQueryConfig`
  bean with the property set is `MQ4006`, reported before any `MQ4012`. The startup check never calls a `ModelQueryConfigurer`. The factory's name in `MQ4012` comes from the new `@Incubating`
  `ProviderSupport.factoryName(EntityManagerFactory)`, empty by default, which Hibernate answers with the session
  factory name; with no name, the factory's class and identity.
- A to-one read by its id (D-136, R-COL-29): a column of the target's single basic id type over a to-one
  (`ColumnField.of(Order.class, ORDERS, "referrer", Long.class)`), or with a converter from it, reads the foreign key
  instead of `MQ1001`, whose message now names the id type:
  - Every clause of a read reads it through a `LEFT` join and the target's id, so a `NULL` foreign key reads back
    `null` and no row is dropped; a locked read of it is `MQ2211`.
  - A write's filter renders the foreign-key column with no join. The new code `MQ1004` refuses it before any
    statement unless the provider answers `LOCAL_COLUMN` (a column of the entity's own table, no join or formula,
    referencing the target's primary key) through the new `ProviderSupport.foreignKeyColumn` and its `ForeignKeyColumn`
    enum, which `model-query-hibernate` answers; core receives the answer as `ForeignKeyLookup`. It checks the
    `where`, the set clause and an upsert's `doUpdate(...).where(...)`, and the message says whether the provider
    reports it is not or cannot tell. A write of a `@JoinFormula` or `@SecondaryTable` to-one's id is therefore
    `MQ1004`; a `@JoinFormula` write was accepted before.
  - A sub-query of a read (`exists`, `in(subSelect)`, `exists(subSelect)`) reads it through the same join.
  - A returning write and `persist(..., returning)` fill it from the written row (R-WRT-48).
- A to-one read by its id on a generated model (D-136, R-PROC-33, R-GEN-19): `@Column(attribute = "referrer") Long
  referrerId`, or a converter from the id type, is accepted on a `@QueryModel`; another type is `MQ3002` naming the
  target's id type, and `MQ3002` with a reason refuses the inverse side, a `referencedColumnName`, `@JoinColumns`,
  `@JoinFormula`, `@JoinColumnOrFormula`, `@NotFound`, a `@MapsId`, `@IdClass` or `@EmbeddedId` target and a to-one in an
  embedded value. `generateChanges` and `generateInserts` write the id form and the generated `from` copies it; the
  whole-entity form stays read-only (D-124). `MQ3016` names the id form. See "Foreign key by id" in the user guide.
  - `@JoinTable` and `@JoinColumn(table = "...")` are also `MQ3002` reasons.
  - The new code `MQ3029` refuses the id form over a target with `@SQLRestriction` or `@Where`, whose restriction
    would make a read return `null` for a foreign key that holds a value (until Q-20 resolves); `MQ3016` does not
    suggest the id form there. A runtime `@Filter` on the target is a documented caveat.
  - The new code `MQ1410` refuses a runtime `groupBy` or group key over a whole-entity to-one column before any
    statement (D-137), as `MQ3028` refuses `@GroupBy`; the id form stays allowed.
- Generated-code nullness (D-135, R-PROC-32, R-GEN-36), described in "Processor options":
  - `-Amodelquery.jspecify=true` puts JSpecify `@NullMarked` on generated `Q` classes and change sets, type-use
    `@Nullable` on a change set's fields, setter and fluent parameters, getters and assignment values, and
    `@NullUnmarked` on the mapper and the `JoinField`/`ChildField` `with` methods. The annotations are named by string,
    so no artifact depends on JSpecify; output with the option off is unchanged.
  - The new code `MQ3027`, reported once per compilation when the option is set and JSpecify is not on the classpath.
  - A NullAway setup for Maven and Gradle, checked by a compile test of the shop, update and insert fixtures.
- Row locks on reads (D-127, RFC 0009), described in "Row locks" and the "Claim the next job" recipe:
  - `RowLock` names a strength (`exclusive` or `shared`) and a wait policy (`Wait.WAIT`, `NO_WAIT` or `SKIP_LOCKED`).
    `ModelQuery.Builder#lock` sets it, `ModelQuery#lock()` reads it back, and `ModelQuery#withLock` returns a locking
    copy as `orderedBy` does, keeping the fetch plan.
  - `list`, `list(q, Limit)`, `first`, `one`, `one(q, key)` and `byKeys` take the lock; `byKeys` locks each chunk's
    statement ordered by primary key. `page`, keyset `page`, `count`, `stream` and `export` refuse a locked query with
    `MQ2211`, as does a joined query and `one(q)` with `SKIP_LOCKED`; `persist(..., returning)` refuses one with
    `MQ1809`. A fetch plan's own statements stay unlocked.
  - A locked read needs an active transaction, else `MQ2102`. A lock on a grouped query is `MQ1209`, and `MQ1205` now
    covers a customizer that adds `distinct` or `having` to a locked query.
  - `ModelQueryRepository.findAll(q, Limit)`, `findOne`, `findFirst`, `findByKey` and `findAllByKeys` take the lock;
    `findPage` and `findKeysetPage` throw `MQ2211`, and a locked read with no ambient transaction is `MQ2102`.
  - The new codes `MQ1209`, `MQ2102`, `MQ2211` and `MQ4010`; `MQ1809` gained the lock case and `MQ1205` the two
    customizer clauses. A lock the provider cannot render — a wait the running Hibernate's dialect drops, or a root
    mapped to more than one table — is `MQ4010`. Rendering is verified on the Tier-1 vendors (H2, PostgreSQL and
    MySQL) on both Hibernate lines.
- Literal filters and bound function arguments (D-128, RFC 0002), described in "Literal filters" and "Bound function
  arguments" and the "Filter by a fixed set of enum states" and "Group by a time zone the caller picks" recipes:
  - `Filters#in` and `#notIn` take a fixed set of operand fields — `in(col, a, b)`, `in(col, a, b, c)` and the same
    for `notIn` — with the value forms' semantics, so `notIn` also keeps rows whose column is NULL. Each operand is a
    field of the column's own model and type, and `Expr.constant` inlines its literal, e.g. `in ('PENDING','FAILED')`.
    They record as the new `Condition.Kind` values `IN_FIELDS` and `NOT_IN_FIELDS`, with `Condition#operands()`.
  - `Expr.constant(ColumnField typedBy, Object value)` types a constant by a column: the value goes through the
    column's `ColumnConverter` (`MQ1308` on failure) and then the attribute's JPA mapping — an `@Enumerated(STRING)`
    enum's name, an `ORDINAL` one's ordinal, an `AttributeConverter`'s stored value — inlined as the provider's
    literal text. The stored value must be a `String`, `Number` or `Boolean`, else `MQ1508`. `typedBy` is a type
    witness, part of the expression's equality but no column of it and no join. It is operand-only (a comparison or
    `in`/`notIn` operand); as a model column, an order or a group key it is `MQ1508`.
  - `Expr.value(Object)` renders a value as a statement parameter, bound by the executor on every statement that
    renders it: `list`, `count`, an offset page, primary-key-first (both steps), a keyset page, a grouped or offset
    export, an `exists` or sub-select body, a CASE condition, and a chunked bulk update and delete. A `null`, an
    `Optional`, a `Collection` or a `Map` value is `MQ1502`.
  - The new code `MQ1508`; `MQ1502` gained a case. R-FLT-09's statement check counts an `Expr.value` expression's
    binds, as it counts a filter's. Every change is additive and `@Incubating`.
- Returning writes and conflict extensions (D-129, RFC 0010), described in "Returning the changed rows", "Conflict
  clauses", "Sequence values" and the "Claim the next job" and "Number rows from a sequence" recipes:
  - `updateReturning`, `deleteReturning` and `insertReturning` on `ModelQueryExecutor` and `ModelQueryRepository` run a
    write and return the changed or written rows as the models of a `ModelQuery`, in one statement: H2 through
    `FINAL TABLE` and `OLD TABLE`, PostgreSQL through `RETURNING`; MySQL is `MQ4011`. `MQ1809` covers the new refusals
    (a column on another table, `throughEntities()`, `commitEachChunk()`). The Hibernate mutation translation sits
    behind one adapter per line, chosen by probe, with a `WARN` outside its tested range; the SPI is
    `ReturningSupport`, `ReturningShape` and `WriteStatement`, with `ProviderSupport#returning()`.
  - `ConflictUpdate#setExpression(column, ConflictExpression)` computes a conflict assignment from the stored and the
    incoming row; `ValuesInsert#onConstraint(name)` and an arbiter `where` on `onConflict(columns)` name a constraint or
    a partial unique index (PostgreSQL only, `MQ1804` elsewhere); `MQ1601` for an arbiter that every filter skipped.
  - `Expr.nextval(sequence)` reads a sequence's next value as a `Long` select column through
    `ProviderSupport#sequences(EntityManagerFactory)`, behind the profile fact `VendorProfile#sequences()` (true on H2
    and PostgreSQL). The new code `MQ1509` refuses it in a filter, a `having`, an order or a group key, on a name
    that is not an identifier, and on MySQL, before any statement. New `VendorProfile` facts: `conflictOnConstraint()`,
    `conflictArbiterPredicate()` and `sequences()`.
  - Write expressions (D-130), described in "Sequence values and other write expressions" and "Sequence values" of
    Inserts: `setExpression(column, ExpressionField)` on `ModelUpdate.Builder`, `ConflictUpdate`,
    `ConflictUpdate.Assigned`, `ValuesInsert.Rows` and `ModelInsert.Mapping` writes an expression that reads no column
    and binds nothing, such as `Expr.nextval`, evaluated per written row: a chunked update's chunks take increasing
    values, each insert-values row its own value with no bind for it, an insert-select one per source row, a conflict
    update one per row it writes. The new `Assignment.Computed` permit means an exhaustive `switch` over `Assignment`
    needs another case. The new code `MQ1613` refuses an expression that reads a column or binds a value; a
    sequence on a vendor without sequences is `MQ1509` before a write's flush or any statement; `MQ1802` refuses one
    on an insert's id. `InsertSupport` gains a six-argument `insertValues` default taking per-row expression
    factories, which `model-query-hibernate` implements; where a provider leaves it to the default, the insert is
    `MQ1613` before the flush.
  - The "Claim the next job" recipe claims rows with a locked key read, then `updateReturning` over `whereKeys`, or
    `update` and `byKeys` on MySQL, in one transaction; two concurrent workers claim disjoint rows (AC-WRT-47). No
    locked sub-select write is offered (D-131).
  - Every change is additive and `@Incubating`.

### Changed
- A fetch plan's child statements are now built and checked for a one-key round before any statement of a call that
  returns models, so a child refused with `MQ1306`, `MQ1307` or an `MQ15xx` code fails on an empty page, a zero limit
  or `byKeys` with no keys too, where it used to fail only once a page found a parent (D-138, R-FCH-02). A
  primary-key-first `page` or `export` likewise sizes step 2 and refuses it with `MQ1307` before step 1 and the
  count, not after step 1 read keys (R-PAG-07).
- `MQ1502` now also refuses an `Optional`, a `Collection` and a `Map` value from every `Expr` factory, including the
  new `Expr.value`: a collection is never a single bound value.
- `@GroupBy` on a column that selects a whole to-one entity is now the error `MQ3028` (D-136): the database groups by
  the foreign key but the select lists every column of the entity, which PostgreSQL refuses. This can break an
  existing `@GroupBy CustomerEntity customer`; group by the id form, `@Column(attribute = "customer") Long customerId`,
  instead. `MQ3016`'s message also names the id form.

### Upgrade notes
- A model with `@GroupBy` on a column that selects a whole to-one entity now fails with `MQ3028` at compile time. Group
  by the id form, `@Column(attribute = "customer") Long customerId`, instead.
- A fetch plan's child statements are built and checked before any statement of a call that returns models, so a
  child refused with `MQ1306`, `MQ1307` or an `MQ15xx` code now fails on an empty page, a zero limit or `byKeys` with
  no keys too, and a primary-key-first `page` or `export` refuses `MQ1307` before step 1 and the count.
- `MQ1502` now also refuses an `Optional`, a `Collection` and a `Map` passed to an `Expr` factory.
- `@Computed.value` defaults to `void.class`: source and binary compatible, but a `@Computed` without a value now needs
  a `@BindExpression`, else `MQ3025`.

## [0.8.0] - 2026-10-09

Nothing is frozen yet: every public type stays `@Incubating`, and the freeze review moves to a later milestone. The
additions below are all `@Incubating`. Two behaviour changes (see the upgrade notes) change the SQL a 0.7.0 model
writes.

### Added
- Insert columns a database fills (D-125, RFC 0008), described in "One model for reading and creating":
  - `@QueryModel(generateInserts = true)` leaves out a non-id root column whose attribute carries Hibernate's
    `@Generated` with `writable = false`, an empty `sql` and `INSERT` among its events: the database fills it, and a
    computed `GENERATED ALWAYS AS` column refuses a value. `@Generated(writable = true)`, `@Generated(sql = …)`,
    `@Generated(event = UPDATE)` and every timestamp annotation stay written.
  - The new `@ExcludeFromInserts` annotation leaves any other column — a plain `DEFAULT` clause — out of
    `INSERT_COLUMNS`, `insert`, `insertFrom` and `persist` while the model still reads it, so a server-set column uses
    `insert(rows).set(CREATED_AT, now)`. `MQ3506` refuses it where it does nothing.
- Reading many keys (D-126, RFC 0008), described in "Reading many keys":
  - `ModelQueryExecutor.byKeys(q, keys)` reads many primary keys into an unmodifiable `Map<K, M>` in the keys'
    first-occurrence order, with a missing key absent. Keys are chunked as `whereKeys` spreads its keys; a key matching
    two rows is `MQ2003`, and the new `MQ2005` names a row that matches no requested value.
  - `ModelQueryRepository.findAllByKeys(q, keys)` delegates to it.
- `MQ2005` and `MQ3506`, and `MQ3501`'s message for an `@ExcludeFromInserts` field that is an assigned id.

### Changed
- A 0.7.0 `generateInserts` model whose entity has a non-writable `@Generated` insert column stops writing that column:
  under `insert` a value the caller set on it is dropped, as `persist` already dropped it; a `GENERATED ALWAYS AS`
  column that failed loudly under 0.7.0 now works.
- `count(q)`, `one(q)` and `one(q, key)` on an ordered query log one `WARNING` per `ModelQuery`, which they did not
  before, and both `one` statements render no `ORDER BY`.

### Upgrade notes
- `byKeys(q, keys)` is abstract on `ModelQueryExecutor`, like `one` and `first`. A class that implements
  `ModelQueryExecutor` itself (a decorator or test double) must add it; one compiled before 0.8.0 throws
  `AbstractMethodError` only when `byKeys` is called.
- A model whose entity maps a non-writable `@Generated` insert column now drops that column from its inserts, so a
  value set on it under `insert` no longer reaches the database. Name the column in an `@InsertModel` if it must be
  written.

## [0.7.0] - 2026-10-09

Nothing is frozen yet: every public type stays `@Incubating`. No existing API changes incompatibly except for classes
that implement `ModelQueryExecutor` themselves (see the upgrade notes); the additions below are all `@Incubating`.

### Added
- Fewer models, fewer calls (D-123, RFC 0007), described in "One model for reading and creating" and "Reading one row":
  - `@QueryModel(generateInserts = true)` generates `INSERT_COLUMNS`, `insert`, `insertFrom` and `persist` on a query
    model, over its root columns. It leaves out joins, children, computed, selected and transient fields, filter-only
    columns, to-one columns, version columns, columns an insert cannot write and generated ids, and the `INSERT_COLUMNS`
    Javadoc names each. `addKey` follows the root's id. `MQ3505` for a grouped model or one with no writable root
    column.
  - `ModelQueryExecutor.one(q)`, `first(q)` and `one(q, key)`, each an `Optional`. `one` reads at a limit of 2 and
    throws `MQ2003` on a second row before the fetch plan runs; through a predicate-only to-many join the message
    points at `Filters.exists`. `first` orders by the `orderBy`, then the key (group keys for a grouped query) with
    `nullsLast` where the key can be `NULL`, so every database returns the same row. `one(q, key)` ANDs the key with the filter.
  - `ModelQueryRepository.findOne`, `findFirst` and `findByKey`, delegating to the three executor methods.

### Changed
- A query model's generated change set and inserts leave a to-one column out (D-124): a query model cannot name a
  foreign key as a scalar, so the setter could never succeed. The change set's Javadoc names the column and the reason.
  `@UpdateModel` and `@InsertModel` still write a to-one by id.
- A whole-entity or converted to-one column on the root reads through a `LEFT` join of the association, so a row
  with a `NULL` foreign key comes back with `null` instead of being dropped. A filter on a to-one column now adds that
  `LEFT` join, and a keyset export ordered by a to-one column now sees the `NULL`-foreign-key rows, so it throws
  `MQ2202` unless the order sets `nullsFirst` or `nullsLast` (they used to be silently dropped).

### Fixed

- A model field declared `java.util.Date` over an entity attribute declared `java.util.Date` compiled and then failed
  `MQ1001` at first use on Hibernate, which reports such an attribute as `java.sql.Date`, `Time` or `Timestamp`. A
  `Date` column now matches all three (D-122), as do a `Date` `Expr.coalesce` (`MQ1507`) and `Agg.of` (`MQ1405`), and
  each of the three codes names both types in full when their simple names are equal.
  An insert-select `set` of a `Date` on a `DATE` or `TIME` attribute now binds as that attribute's type rather than a
  timestamp, which Hibernate refused.

### Upgrade notes
- `one`, `first` and `one(q, key)` are abstract on `ModelQueryExecutor`, as a default built on `list` would run the
  fetch plan on the extra row. A class that implements `ModelQueryExecutor` itself (a decorator or test double) must add
  the three methods; one compiled before 0.7.0 throws `AbstractMethodError` when a new method is called.
- A query model with `generateChanges = true` and a to-one column no longer gets a setter for it, so a call to that
  setter stops compiling. Write the foreign key through an `@UpdateModel`.

## [0.6.0] - 2026-10-08

Nothing is frozen yet: every public type stays `@Incubating`, and the freeze review stays after this release (M14).
No existing API changes incompatibly; the additions below are all `@Incubating`.

### Added
- Field lookup by name (D-121, RFC 0006), described in the "Client-chosen fields" recipe:
  - `FieldIndex<M>`, an immutable index of a model's fields by the names a sort already uses (`customer.name`):
    `select`, `filter`, `set` and `child` look a name up by kind, `resolve` turns a list of names into a `SelectSet`,
    the children named and the unknown names without throwing, `only` narrows the index to an application's whitelist
    (`MQ1105` for an unknown name or an emptied set), and `names()` and `filterNames()` list the keys. Its public
    `Builder` (`select`, `filterOnly`, `set`, `joinSet`, `child`) is what generated code calls.
  - A generated `Q<Model>.fields()` on every query model, built on first use.
  - `AggregateField.named`, the aggregate's key in the index, outside `equals` and `hashCode`.
  - `MQ1105` (core) and the warning `MQ3022` (processor).

### Changed
- Generated `@Aggregate` constants now carry `.named(field)`, and a sort property name matches a `named` aggregate
  first (R-QRY-14).

### Upgrade notes
- `MQ3022` can now warn on a model that compiled cleanly on 0.5: two `@FilterColumn`s on one path (aliased joins
  included, such as a buyer's and a payer's email), or a filter column on a path a mapped column or a `@Computed` field
  already holds. Only the first is in `fields()`; the others stay constants and keep working. A build with `-Werror`
  fails until one of them is renamed.

## [0.5.0] - 2026-10-07

Nothing is frozen yet: every public type stays `@Incubating`, and the freeze review moves to the next milestone (D-120).
No existing API changes incompatibly; the additions below are all `@Incubating` except `SelectSet`'s equality.

### Added
- Selected fields (D-120), described in the "Selected fields" section of the "Models and QModels" page:
  - `@Selected` on one `SelectSet<Model>` field or record component: the generated mapper fills it on every row, never
    with `null`, with the columns, expressions and aggregates of `Q<Model>` the row selected, joined columns of any depth
    and the keys the engine adds included, so a selected `NULL` column can be told from an unselected one. A nested
    `@Join` or `@Child` model fills its own. `MQ3020` for a wrong type or a second field, `MQ3021` for another field
    annotation on it, and `MQ3302` and `MQ3502` for an update or insert model that declares one.
  - `SelectSet.contains(SelectField)`, exact as `Row.isSelected` is, and `SelectSet.selectedIn(Row)`, the subset the row
    selected, in set order, sharing one instance across the rows of a query.
  - A record `finisher` passes `selected()` along like any component (R-GEN-31).

### Changed
- `SelectSet` has set-semantics `equals` and `hashCode` (same fields, any order) and a `toString` like
  `[OrderView.id, OrderView.status]`, so a record holding one stays comparable.
- A release publishes only after the full nightly matrix passes on the tag commit, and every push also builds against
  Hibernate 7.x.

### Fixed
- A values `insert` on Hibernate 7 failed with `QueryArgumentException` ("int is not assignable to
  java.lang.Integer") when a column targets a primitive attribute.

## [0.4.0] - 2026-10-07

Nothing is frozen yet: every public type stays `@Incubating`, and the freeze review moves to the next milestone, after an
adopter runs 0.4.0 in production (D-111, D-118). No existing API changes incompatibly; the additions below are all
`@Incubating`.

### Added
- Entity writes (RFC 0005, D-118), described in the "Bulk writes" and "Inserts" pages of the user guide:
  - `throughEntities()` on a `ModelUpdate` or `ModelDelete`: each chunk loads its entities by key and writes them
    through the metamodel, so entity callbacks, the provider's listeners, audit libraries, Bean Validation, cascades
    and `@SQLDelete` run. Always chunked; the count is the entities matched. `MQ1610` for `keepVersion()`,
    `expectVersion(...)` or `setExpression` combined with it, whatever the call order. An update writes attributes
    through the provider's `EntityWriteSupport` (`ProviderSupport#entityWrites()`, Hibernate's included), so a proxy
    already in the persistence context and a bytecode-enhanced entity are written; without one, a proxy is `MQ2503`
    (D-119).
  - `persist(persist, returning)` on `ModelQueryExecutor` and `ModelQueryRepository`: returns a query model built from
    the flushed entity with no second select; `MQ1809` for a query clause or column it cannot fill.
  - `WriteAssignment`, `WriteKind` and `ModelQueryConfig.writeAssignments`: a server-set column named once per
    entity and applied by bulk update (chunked and entity mode), insert-values, insert-select, `doUpdate` and
    `persist`, skipped where the write sets the attribute itself. `MQ1611` and `MQ1612` for a path or value that
    does not fit, or on a strict subclass of the write's root. In an entity-mode update an assignment dirties a
    row only where its value differs (R-WRT-49).
  - The Spring Boot starter hands every `WriteAssignment` bean to the config of each datasource; an application's own
    `ModelQueryConfig` bean that drops one fails startup with `MQ4006`.
  - The Spring Boot sample's `POST /books` returns the persisted `SavedBook`, and its updated-at column is a
    `WriteAssignment` bean.
- `MQ1610` to `MQ1612`, `MQ1809` and `MQ2503`; see the diagnostics reference.

### Changed
- `ModelQueryExecutor`, `ModelQueryRepository`, `ModelUpdate`, `ModelDelete` and `ModelQueryConfig` gain the methods
  above. They are `@Incubating` or `@EngineFacing`, so `japicmp` ignores them.

## [0.3.0] - 2026-10-07

Nothing is frozen yet: every public type stays `@Incubating`, and the freeze review moves to the next milestone (D-111,
D-116). No existing API changes incompatibly; the additions below are all `@Incubating`.

### Added
- Inserts (RFC 0004, D-116, D-117), described in the "Inserts" page of the user guide:
  - `@InsertModel`, and generated `QModel.insert(rows)`, `insertFrom(...)` and `persist(row)` builders, with
    `MQ3501` to `MQ3504` for definition errors.
  - Insert-select, unchunked and chunked key-first over the source's distinct ids (`ModelInsert.select`), which writes
    exactly the rows the equivalent read returns; `MQ1806` when a chunked copy overlaps its target or joins
    through a link or collection table.
  - Insert-values (`ValuesInsert`) as multi-row `VALUES` statements within the vendor's bind and row limits, with
    converters, to-one columns by id and `commitEachChunk` with `nextRowIndex()` to resume.
  - `insertReturningKeys`, returning keys drawn before the insert, in row order; `MQ1807` for an `IDENTITY` id.
  - Conflict clauses on insert-values: `onConflict(...).doNothing()` and `doUpdate(...)` with `setFromRow`, `set`,
    `setNull`, `where` and `keepVersion()`, `anyUniqueKey()` for MySQL, and the
    `ModelQueryConfig.conflictUpdateWhereOnAssignedColumns` option; `MQ1804` when a vendor cannot honour the clause.
  - `persist(ModelPersist)`, one row through JPA with its lifecycle callbacks, the portable way to get an `IDENTITY`
    key; `MQ1802` for a model writing part of a composite id or, where the provider reports the generator, a generated
    id, and `MQ1308` for a `null` set on a primitive attribute, both before any statement.
  - `ModelQueryExecutor.insert`, `insertReturningKeys` and `persist`, and the same three on `ModelQueryRepository`,
    which opens a transaction when none is active (R-SPR-10).
  - Provider SPI: `ProviderSupport.inserts()` with `InsertSupport`, `InsertTarget`, `IdGeneration` and
    `ConflictClause`, implemented by `HibernateProviderSupport`; `VendorProfile.maxValuesRows()` and
    `conflictTargetHonoured()`. A provider without it throws `MQ4009` from a bulk insert; `persist` still runs.
  - The Spring Boot sample gains a `POST /books` endpoint over `persist` and a `POST /films/import` endpoint over
    insert-values with `doNothing`.
- `MQ1801` to `MQ1808`, `MQ3501` to `MQ3504` and `MQ4009` for insert definitions and execution; `MQ2501` now also
  covers `persist` without a transaction. See the diagnostics reference.

### Changed
- `ModelQueryExecutor`, `ModelQueryRepository`, `VendorProfile` and `ProviderSupport` gain the methods above. They are
  `@Incubating`, and the new `VendorProfile` and `ProviderSupport` methods have defaults, so existing implementations
  compile unchanged.

### Fixed
- An update setting `null` on an attribute with a JPA `AttributeConverter` now writes what the converter gives for
  `null`, instead of a SQL `NULL` that bypassed it (R-WRT-01).

## [0.2.0] - 2026-10-06

Nothing is frozen yet: every public type stays `@Incubating` until the 1.0 freeze (D-90).

### Upgrading from 0.1

Breaking changes, each under Changed below:

- `Filters` and `Having` are sealed (D-85).
- `Filters.or` and `Having.or` take two or three branches or a `List`, not varargs (D-87).
- `PageSpec` and `ExportOptions` have no public constructor; use `PageSpec.of` or `PageSpec.ofOffset` (D-88).
- `SetterMapper.bind` takes a column of the mapper's own model (D-88).
- `ColumnSet` is `SelectSet`, with `fields()` for `columns()`; the builder's `columns(...)` and the query's `columns()`
  are `select(...)` and `select()`, and `@QueryModel(generateColumnSets)` is `generateSelectSets` (D-94).
- A statement whose binds pass the vendor's limit throws `MQ1307` before it runs (D-80).
- A class model with a `@Join` field needs that field's getter, named as Lombok names it (D-96).
- `VendorProfile.applyStreaming` is replaced by `streamingFetchSize`, and `ProviderSupport` gains
  `resultStream`; a plain `model-query-jpa` application streams by cursor only with `model-query-hibernate` (D-108).
- The `Filters` operators, `FilterMatchers`, `groupBy` and `QuerySpec.groupBy()` take a `ScalarField`: source compiles
  as before, but code compiled against 0.1 must be recompiled (D-115).

Behaviour to know when moving from hand-written Criteria code:

- `LikeMode.CONTAINS`, `STARTS_WITH` and `ENDS_WITH` escape `%`, `_` and the escape character in the value, so a `%`
  in user input is no longer a wildcard. `EXACT` passes the pattern through as given.
- Offset paging and export append the primary key to the order you give as a tie-breaker, so rows with equal sort
  values come back in a stable order; keyset paging appends it as the last keyset column.
- An `Optional<Date>` filter on a `Timestamp` column compiles when the model field is a `Date`, through the built-in
  converter (D-84).

### Added
- `ModelQuery.conditions()` (incubating, D-98, D-101): a read-only view of the filters a built query records in `where`
  and `having`, as `QueryConditions` and `Condition` (kind, column, values as passed, children, label). A filter skipped
  by an empty `Optional` is absent. `conditions().toString()` and the build log list each condition's kind and column
  with every value shown as `?`; only the accessors expose values.
- `Filters.add(String label, ...)` names a custom filter, so it shows in logs and can be matched in a test; a null or
  blank label is `MQ1301`.
- `model-query-test` (incubating, D-98), in the BOM: depends on `model-query-core` and AssertJ only.
  `assertThatQuery(query)` asserts on filters, `having`, order, selection and a fetch plan's selection with no database,
  and `FilterMatchers` has one matcher per `Filters` operator, plus `and(...)` and `custom(label)`. See "Testing queries
  without a database" in the user guide.
  `QueryAssert<M>` is typed by the query's model, so `isOrderedBy` and the selection methods refuse a column of another
  model, and a filter on a join matches only the same join path (D-103).
- `japicmp` runs in `verify` against the baseline release named by `japicmp.baseline`, and fails the build on a
  binary- or source-incompatible change to API; it is skipped while no baseline is set, and ignores `@Incubating`,
  `@EngineFacing` and `jpa.vendor`.
- The user guide is published to GitHub Pages from main.
- `MQ1307`: a statement whose binds only together pass the vendor's `maxBindParameters()` is refused before it runs,
  rather than failing in the database (#6). On a keyset export page or key-first round after a cursor, the message
  names how many of its binds are the cursor's.
- `OrderedColumnConverter`, a `ColumnConverter` that preserves order both ways, and the built-in
  `InstantTimestampConverter` and `DateTimestampConverter` over a `Timestamp` attribute. `Agg.min`, `Agg.max` and
  `Agg.countDistinct` take a column with an ordered converter, and `min` and `max` return the model type; other
  aggregates over a converted column still throw `MQ1408`.
- `OrderedColumnField`, a `ColumnField` subclass for a column with no converter or an `OrderedColumnConverter`:
  `Agg.min`, `max` and `countDistinct` take it, so they no longer compile over a column with any other converter instead
  of throwing `MQ1408` (D-93). `ColumnField` is `sealed`. A variable typed `ColumnField` passed to those three must
  become `OrderedColumnField`; the processor declares generated columns with the narrower type.
- `Filters.or(List)` and `Having.or(List)` with an empty list render `FALSE`, "none of these", as an empty `in`; a
  non-empty list whose branches were all skipped stays skipped (D-92).
- The `MQ1307` bind check runs up front for a keyset page, export page or key-first write round, first one and
  `startAfter` round included: it counts the worst cursor, k(k+1)/2 binds for k keyset keys, so a run never fails after
  rows reached a sink or a round committed (D-82).
- `MQ1308`: a value that its column's converter cannot convert, such as an `Instant` beyond the range of `Timestamp`,
  is refused with a message naming the column; `InstantTimestampConverter` now round-trips the converted value, since
  `Timestamp.from(Instant.MAX)` returned a wrong instant on JDK 21 (D-84).
- `Limit.of(Integer)` takes `null` for "unlimited".
- `SelectSet.isEmpty()`, true when the set selects nothing.
- `DEBUG` logging of each query definition built and each executor call, naming the filters of a query, an update or
  a delete, and `TRACE` logging of each statement's bind count, rows and time, through `System.Logger`; values and
  keys are never logged (D-95, R-INS-05). See Diagnostics §Logging.
- Fetch plans (D-96, D-99, D-100): `FetchPlan` loads, once per page, the children of each model (`@Child`, with a
  generated `ChildField` and an optional `ChildQuery` for filters, order and `maxPerParent`), nested plans through a
  `@Join` (`JoinField`), and caller-supplied `Enricher`s. A query takes one with `fetch(plan)` or `withFetch(plan)`, and
  `list`, `page` (each `CountMode`), `export` and the Spring repository's `findAll`, `findPage` and `export` run it;
  `stream` refuses it. Codes `MQ1701`-`MQ1705`, `MQ2601`-`MQ2605` and `MQ3401`-`MQ3406`. See the user guide's Fetch
  plans page.
- `@Child(through = "path")` loads a many-to-many child that only the parent's entity maps (unidirectional, the inverse
  side, or through a join entity), by joining along an association path from the parent's `@Id` (D-100).
- The processor gives an `Instant` or `Date` field over a `Timestamp` attribute the built-in converter when no
  `converter` is named, so the column filters with values of the field's type; `@Aggregate` `MIN` and `MAX` into such
  a field read through it.
- `ModelQueryException`, the sealed abstract superclass of `ModelQueryDefinitionException`,
  `ModelQueryExecutionException` and `ModelQueryConfigurationException` (the three are `non-sealed`): one catch clause
  handles every library failure and reads its `code()`, and a foreign exception cannot carry an `MqCode` (D-106).
- `assertThatQuery(q).child(field)` in `model-query-test` asserts a fetch plan's child query: its filters, order,
  selection and `maxPerParent`, with the same matchers; a child the plan doesn't load fails, naming the ones it does
  (D-104).
- `MQ3017`: a model whose `root` is generated by another annotation processor is now generated in a later round
  instead of being skipped with no diagnostic; a root that is never generated reports `MQ3017` on the model (D-107).
- `ProviderSupport.tablesOf(emf, entity)`, implemented by `model-query-hibernate` with every table reading the entity
  touches (joined supertables, secondary tables, subclass tables): on MySQL, a bulk write whose `exists(...)` reads a
  second entity that shares one of the root's tables now runs key-first instead of failing with error 1093 (D-109).
- `ModelQueryExecutor.page(q, KeysetSpec)` returns a `KeysetSlice` — one keyset page with the cursors that reach its
  neighbours and no total — built with `KeysetSpec.first/after/before`; its checks report `MQ2207`–`MQ2210` (D-110).
- `ModelQueryRepository.findKeysetPage(q, KeysetSpec, Sort)` exposes that keyset page through Spring Data, passing the
  order and the cursor fingerprint it decides straight through (R-SPR-14).
- String and `@EmbeddedId` primary keys are covered by the TCK on the keyset page, keyset export and primary-key-first
  paging, and a generated `@Join` through a non-key `referencedColumnName` or a Hibernate `@JoinFormula`; the
  hand-written `TableField.as(...).on(...)` join is documented as the replacement for the declined `@Join(on = ...)`
  (D-111). `docs/site/docs/recipes.md` starts the migration recipes with the keyset-key and join cases.
- An application keeps its own `repositoryFactoryBeanClass` and `repositoryBaseClass` by extending
  `ModelQueryRepositoryFactoryBean`: the subclass adds the model-query fragment only to the repositories that declare
  `ModelQueryRepository`, and the custom base class keeps working for all of them, so a repository migrates one at a
  time (R-SPR-02, R-SPR-12, D-50, D-83). The migration recipes add the custom factory bean, a nested-join enricher and
  a composite-key artist-profile enricher (D-111).
- `Filters.in` and `notIn` take a `SubSelect` — one column of another root with its own filters — and `exists` and
  `notExists` take one with an explicit correlation: `Outer.column(...)` lifts a column of the enclosing query's root
  into the sub-select, where `or` and `not` may mix inner and lifted conditions, and a `notIn` never lets a `NULL`
  value of the sub-select empty the result (R-FLT-15, R-FLT-16, R-FLT-17, D-112). A bulk delete whose sub-select reads
  its target table now runs key-first on MySQL (R-WRT-11), and the migration recipes add the sub-select and
  correlated-`exists` cases.
- A `JpaRepositoryFactoryBean` subclass that does not extend `ModelQueryRepositoryFactoryBean` keeps its class, its
  overrides and its `repositoryBaseClass`, and the starter re-registers each of its repositories that declares
  `ModelQueryRepository` with an inner `ModelQueryRepositoryFragmentFactoryBean` as its `customImplementation`,
  through the new `ModelQueryRepositoryFragmentFactoryBean` in `model-query-spring-data`; a definition that already
  sets `customImplementation` fails with `MQ4008`, and `MQ4007` holds on the new route (R-SPR-02, D-113). The
  migration recipes and the Spring guide cover both routes.
- `Enricher.byKeys(lookup).key(key, with)….batchSize(n).reading(columns)` fills several fields of one model from one
  lookup over the distinct non-null keys across models and keys, in first-seen order, in one call per run or one per
  chunk of at most `n`; a null key is skipped, an absent key or a null map value leaves the model as is, a lookup
  returning `null` fails with `MQ2606`, no `key(...)` with `MQ1706` and `batchSize(0)` with `MQ1707`; `byKey` is its
  one-key case, and a `null` lookup result there now throws `MQ2606` too, where it was a `NullPointerException`
  (R-FCH-15, R-FCH-16, D-114). The fetch-plan guide and the migration recipes add the
  four-party delivery, a lookup splitting its keys by a key part, a cache shared with a child's enricher and
  request-time parameters applied with `withFetch`.
- `Expr` builds an `ExpressionField`, a typed, immutable value over one vocabulary's columns that is equal by
  structure: `coalesce`, `nullIf`, `cases`, `plus`/`minus`/`times`/`dividedBy`, `negate`, `concat`, `function` and
  `constant` (SQL definition text). A `ScalarField` is a `ColumnField` or an expression, so every `Filters` operator,
  `Filters.compare` and `groupBy` take either, and `Agg` gains overloads over an expression (`Agg.count` over a
  column included), while an aggregate as a filter operand still does not compile. A converted column (`MQ1501`), a
  null, array, enum, `Date`, `Calendar` or entity value (`MQ1502`), an integral `dividedBy` (`MQ1503`), a CASE
  condition left with no filter or one using `add`/`exists`/a sub-select (`MQ1504`, `MQ1505`), and a non-identifier or
  aggregate function name (`MQ1506`) are refused at the factory; `cases` exposes only `when`, so a CASE with no WHEN
  does not compile; a declared type the provider does not resolve (`MQ1507`) is refused at first resolution, when the
  query is built against a provider. An expression also stands as a selected column, a group key or an order key: it
  is read back by `Row.get`, reused across `select`, `group by` and `order by`, and accepted by offset paging, offset
  export and `primaryKeyFirst`; `keyset()` refuses one with `MQ1208` (D-115, R-COL-20, R-AGG-14, R-PAG-25). A join plan
  selecting one is refused with `MQ1705` (R-FCH-07), and an expression reading a column through a to-many join is
  refused for offset export, keyset paging and `primaryKeyFirst` with `MQ2204` (R-PAG-13). On a grouped query, an
  expression order key with an explicit null precedence renders the portable null key inside `MIN(...)`, with and
  without `model-query-hibernate` (R-COL-12, D-115).
- `FilterMatchers` take a `ScalarField` wherever `Filters` does, and `ModelQuery.conditions()` records a filter over
  an expression with the expression as its `column()`; `toString` and the build log show its values as `?` (R-INS-09).
- The `byte[]` keyset cursor value binds as a parameter instead of being inlined as a hex literal, so R-FLT-08 holds
  for every cursor value (AC-PAG-28).
- `@Computed` and `@Aggregate(expression = ...)` map a model field to an `ExpressionDefinition<Model, FieldType>`: the
  generated constant is an `ExpressionField` named after the field, emitted after every column constant so a definition
  reading `Q<Model>`'s own constants finds them set, and selected by `ALL` and `DEFAULT` unless `@ExcludeFromDefaults`;
  a `@GroupBy` on a `@Computed` field joins `GROUP_KEYS`, and the definition is built from a public `INSTANCE` or a
  visible no-arg constructor (`MQ3018`, `MQ3019`, `MQ3208`, and `MQ3005` when a `@Join` model has a `@Computed` field,
  D-115, R-PROC-21, R-PROC-22, R-GEN-27).
- `docs/site/docs/subqueries-expressions.md` is the reference for `SubSelect`, `in`/`notIn`/`exists`/`notExists` and
  `Outer.column` correlation, the `Expr` vocabulary and where an expression fits, the expression paging rule
  (`MQ1208`, `MQ2204`), `@Computed`/`@Aggregate(expression)` (`MQ3018`, `MQ3019`, `MQ3208`) and the `MQ15xx` factory
  codes. The Spring Boot sample runs the adoption recipes 1, 2, 3, 4 and 8 end to end, one tested HTTP endpoint per
  recipe across its H2, PostgreSQL and MySQL datasources (D-111).

### Changed
- `model-query-spring-boot-starter` is the one dependency of a Spring Boot application: it pulls
  `spring-boot-starter-data-jpa` and `model-query-hibernate`, where Spring was `provided` and an application declared
  four or more artifacts. `model-query-annotations` is needed only in a module without the starter, and the processor
  still goes in `annotationProcessorPaths`. A `ProviderSupport` whose provider library is missing is skipped (D-97).
- Every public annotation, `@EngineFacing` and `ModelQueryProcessor` carries `@Incubating`, as every other public
  type does (D-90).
- The starter's repository factory bean swap copies a `RootBeanDefinition` with `cloneBeanDefinition()` and keeps its
  target type over `ModelQueryRepositoryFactoryBean`; a swapped repository moves to the end of the registration order,
  which changes singleton creation order and `List<Repository>` injection order (D-83).
- The API review for 1.0 (D-85 to D-89) changed the signatures listed under Upgrading from 0.1. No type is frozen:
  every public type stays `@Incubating` and may still break in a minor release (D-90).
- `@EngineFacing` may mark a type: `BuiltQuery`, `RowSelection` and `RenderOptions` carry it, as do `JoinContext.of`
  and `OrderField.toOrders`. They are not API and may change in any release (D-86).
- **Breaking:** `Filters` and `Having` are `sealed`, so they cannot be implemented outside `core` (D-85).
- **Breaking:** `Filters.or` and `Having.or` take two or three branches, or a `List` of them, in place of varargs, so a
  call no longer warns `unchecked generic array creation` and an `or` of one branch does not compile. An `or` whose
  branches are built at run time, or a one-branch `or` kept as is, takes the list (D-87).
- **Breaking:** `PageSpec` is a final class with no public constructor: `PageSpec.of(pageNumber, pageSize)` as before,
  and `PageSpec.ofOffset(offset, pageSize)` in place of `new PageSpec(offset, pageSize)` (D-88).
- **Breaking:** `ExportOptions` is a final class with no public constructor; `defaults()`, `of(int)`, `withLimit` and
  the `pageSize()` and `limit()` accessors are unchanged (D-88).
- **Breaking:** `SetterMapper.bind` takes a `SelectField<M, C>` of the mapper's own model; another model's column,
  which set `null` on every row, no longer compiles (D-88).
- **Breaking:** `ColumnSet` is renamed `SelectSet`, after the `SelectField`s it holds, aggregates included; its
  `columns()` is `fields()`. `ModelQuery.Builder.columns(...)` is `select(...)`, `ModelQuery.columns()` is `select()`,
  `@QueryModel(generateColumnSets)` is `generateSelectSets`, and `MQ1202` names `select(...)` or `fetch(...)`. The
  generated `ALL`, `DEFAULT`, join and `GROUP_KEYS` constants keep their names (D-94).
- `DateTimestampConverter` documents that the `Date` it reads is a `Timestamp`, whose `equals` is asymmetric with a
  plain `Date` (D-89).
- Primary-key-first step-2 batches and bulk-write key chunks hold at most the largest power of two of keys within the
  vendor's limits, so IN-list padding cannot pass them (#6).
- **Breaking:** the processor generates a `JoinField` constant per `@Join` (`CUSTOMER_JOIN`) and a `ChildField` per
  `@Child`, which fetch plans name. A class model's `JoinField` reads the field through its getter (`getCustomer()`,
  as Lombok names it), so a class model with a `@Join` field and no getter no longer compiles; javac reports the call
  in the generated class (D-96).
- `TableField` has `equals` and `hashCode` by its join key, and its `toString` is path-qualified, as in
  `Order.customer.address (INNER)` (D-103). `Enricher.of` is documented as positional, and a `null` element in its
  result is `MQ2602` like a wrong size (D-102).
- **Breaking (vendor SPI):** `VendorProfile.applyStreaming(Query, int)` is replaced by
  `int streamingFetchSize(int requested)`, which decides the size without touching the query (by default, the
  configured size), and `ProviderSupport` gains `<T> Stream<T> resultStream(TypedQuery<T>, int)`, which opens the
  stream with that size and has no default; `model-query-hibernate` does so with `org.hibernate.fetchSize`, and the
  built-in profiles no longer name that hint. Without a `ProviderSupport`, `stream` sets no fetch size and warns once
  per factory that the driver may buffer the whole result (D-108). A plain `model-query-jpa` application on Hibernate
  therefore loses cursor streaming, and gets that warning, until it adds `model-query-hibernate`, which the Spring Boot
  starter already pulls in.
- **Breaking (binary):** the `Filters` operators and `Filters.compare`, the `FilterMatchers` factories, `ModelQuery`'s
  `groupBy` and `QuerySpec.groupBy()` take a `ScalarField` where they took a `ColumnField`. A `ColumnField` is one, so
  source stays compatible, but a caller or a binary compiled against the old parameter descriptors must recompile
  (D-115).

### Fixed
- The starter's repository factory bean swap re-registers each definition, so a repository type-checked before the swap
  no longer starts without `findPage`.
- A model selecting one attribute through two columns, such as an `Instant` and a `Date` field over one `Timestamp`,
  or a plain column beside a converted one, no longer fails with a duplicate-alias error: the attribute is selected
  once and each column reads it through its own converter, on every read path and in a grouped count (R-COL-10).
- Hibernate 7: the default null precedence is read on both 6.6 and 7, and a statement cancelled by the query timeout
  is reported as `QueryTimeoutException` on both.

## [0.1.0] - 2026-10-01

First release.

### Added
- Typed query definitions: `ColumnField`, `TableField`, column sets, immutable `ModelQuery` builders with primary keys
  and customizers, and portable null precedence.
- A filters DSL: comparison, set, string and null filters, `or`, `not`, `when`, `apply`, `exists` and custom filters;
  IN lists are chunked to the vendor's limit.
- Aggregates, `groupBy` and `having`, with checks at build time.
- Column converters, join presence keys, and per-call or by-property-path sorting (`orderedBy`).
- Query engine on JPA: `list`, `page`, `count`, `stream` with a closing contract, and configurable page, fetch and
  query-timeout settings.
- Offset and keyset export, primary-key-first paging and grouped export deduplicated by group key, all with a stable
  order and NULL-key handling.
- Vendor profiles resolved per `EntityManagerFactory` for H2, PostgreSQL and MySQL, with supplied profiles and a
  Hibernate module for dialect detection and null ordering.
- Annotation processor that generates `QModel` classes for class and record models: `@QueryModel`, `@PrimaryKey`,
  `@Join`, `@FilterColumn`, converters, `@Aggregate` and `@GroupBy`, with coded diagnostics (`MQ*`).
- Bulk update and delete (`@Incubating`) driven by the same filters, with generated update models and change sets,
  chunked writes with per-chunk transactions and resume, and `@ValidChanges` field-by-field validation.
- Spring Data `ModelQueryRepository` with `Pageable`/`Sort` adapters, and a Spring Boot starter with
  auto-configuration, per-factory configuration and `modelquery.*` properties.
- Samples: plain JPA on H2, and Spring Boot with H2, PostgreSQL and MySQL datasources.
- A TCK that runs the same cases against H2, PostgreSQL and MySQL.
- A user guide under `docs/site`, a BOM, signed release artifacts and a reproducible build.
- Specification tree under `docs/spec/`, with the routing index at `docs/spec/SPEC.md`.
- Working plan at `docs/plan/mvp-plan.md` and code conventions at `docs/code-conventions.md`.
- RFC process for public API changes (`rfc/`).

### Changed
- **Breaking:** `ExportOptions.pageSize` is an `OptionalInt`; `ExportOptions.defaults()` leaves the page size to
  `ModelQueryConfig.exportPageSize` (1000 by default). Callers of `ExportOptions.of(int)` are unaffected (D-53).
