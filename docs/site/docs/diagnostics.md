# Diagnostics

Every failure the library raises carries a stable code of the form `MQnnnn`, the model's simple name where one
applies, and the column or property involved. The meaning of a released code never changes, so you can search for it.
Messages say what to change, for example `OrderView.totl: no attribute 'totl' on OrderEntity`.

| Range | When | How it surfaces |
|---|---|---|
| `MQ1xxx` | A query or write definition is invalid, found when `build()` or the first resolution runs | `ModelQueryDefinitionException` |
| `MQ2xxx` | Execution, paging, export and bulk writes | `ModelQueryExecutionException` |
| `MQ3xxx` | Your models, at compile time | a compiler error from the annotation processor |
| `MQ4xxx` | Configuration and vendor resolution, usually at startup | `ModelQueryConfigurationException` |

The three exceptions extend `ModelQueryException`, so one clause catches every failure the library raises, and its
`code()` says which one it was. The one exception is the JPA `OptimisticLockException` an `expectVersion` update
throws when it affects no rows (see [Bulk writes](bulk-writes.md)).

=== "Plain JPA"

    ```java
    try {
        return executor.page(query, PageSpec.of(0, 50), CountMode.NO_COUNT);
    } catch (ModelQueryException e) {
        log.warn("query failed with {}", e.code(), e);
        throw e;
    }
    ```

=== "Spring repository"

    ```java
    try {
        return orders.findPage(query, PageRequest.of(0, 50), CountMode.NO_COUNT);
    } catch (ModelQueryException e) {
        log.warn("query failed with {}", e.code(), e);
        throw e;
    }
    ```

## `MQ1xxx`: query and write definitions

For `MQ1325` or `MQ1108`, [match the message to a working query](filters.md#custom-predicates-in-exists).

| Code | What went wrong |
|---|---|
| `MQ1001` | A column's declared type does not match the entity attribute; a to-one is written by a type that is not its target's id type; two compared columns are not [stored alike](filters.md#columns-stored-alike); a value or map child field's declared element, key or value type is not the element collection's, at the plan build. |
| `MQ1002` | A [conflict assignment through a to-one](#writing-through-a-to-one) misses its key column. An attribute named by a column or join does not exist on its entity, or a write assigns a column through a collection (`lines.sku`), whose rows are in another table, or one that only a subclass of the written entity declares. |
| `MQ1003` | A column or table sits on a root entity the query is not rooted at. |
| `MQ1004` | [Unsafe to-one value](#writing-a-to-one-by-value). A write reads a to-one by its id in its filter, set clause or an upsert's `doUpdate(...).where(...)`, but the provider does not report the foreign key as a column of the entity's own table referencing the target's primary key. The message says "the provider reports that it is not" or "the provider cannot tell". Also a write that filters on a to-one, by its id or its entity, inside an `exists` too, whose target is soft-deleted, or on Hibernate 7 has an `@SQLRestriction`: filter on a basic attribute of the foreign key's column. Also a bulk update that sets a composite key [inside a document](#the-key-is-inside-json-or-another-document), on Hibernate 7, or a to-one whose target is soft-deleted. Use `throughEntities()` only for a writable association with a separate key. A bulk value by id can also fail when the provider reports a join to read an id part without a mapping. |
| `MQ1101` | Two TableFields share a join key but carry different `on(...)` conditions. |
| `MQ1102` | `on(...)` used without `as(...)`. |
| `MQ1103` | Two `Agg.of` fields share a name with different expressions. |
| `MQ1104` | `as(...)` or `on(...)` on a root TableField, which is not a join; `presentBy(...)` on a root that is not a joined entity (the query's root, a source root, a joined source's root, a treated root). |
| `MQ1105` | `FieldIndex.only` leaves a kept set empty or names a key absent from `names()`, `filterNames()` and `correlatedNames()`. The last group lists accepted correlated children. |
| `MQ1106` | `treat(...)` misused: not a strict mapped subtype, a treat of a treat or of a source root, `as(...)` or `on(...)` on a treated join, a treat of the root of an entity join, or an `ofType`/`notOfType` type the entity hierarchy doesn't map. |
| `MQ1107` | A nested model's join is mapped wrongly, or not at all, to the outer join it stands for under a `@Join`: a `JoinScope` pair of another entity, source or kind, mapped twice or not registered `within` the field's own table, or a scoped row asked for a column on a joined root its scope does not map. |
| `MQ1108` | An embeddable has no table for `on(...)`, so the condition would disappear. **Fix** Move it to the [filter](filters.md#custom-predicates-in-exists). |
| `MQ1201` | `keyset()` or `primaryKeyFirst(...)` without a primary key. |
| `MQ1202` | `build()` without `select(...)` or `fetch(...)`. |
| `MQ1203` | Builder given a join instead of a root TableField. |
| `MQ1204` | `PrimaryKeyFirst.whenOffsetAbove` with a negative offset. |
| `MQ1205` | QueryCustomizer changed the `ORDER BY` or `GROUP BY` of a phase, or added `distinct` or `having` to a locked query. |
| `MQ1206` | A primary-key column of array type. |
| `MQ1207` | `keyset()` with a Float or Double order or primary-key column. |
| `MQ1208` | A keyset order uses an expression instead of an attribute. |
| `MQ1209` | A lock on a grouped query, which has no row to lock. |
| `MQ1301` | A value-form filter received `null`. |
| `MQ1302` | A column or nested `exists(...)` path inside `exists(...)` is not on or below the given path. |
| `MQ1303` | A Filters or Having used after its operator returned, or while a nested operator runs. |
| `MQ1304` | `exists(...)` given a root instead of a join path. |
| `MQ1305` | A Filters.add predicate returned `null`. |
| `MQ1306` | One `in` or `notIn` filter has more values than `maxBindParameters()`. |
| `MQ1307` | A statement binds more values than `maxBindParameters()` together; narrow its filters. A keyset page, export page or write round is refused before it runs when its own binds plus the worst cursor would pass the limit; the message says how many binds each side has. |
| `MQ1308` | A value cannot be converted to its column's attribute type, for example an `Instant` beyond the range of `Timestamp`; `persist` setting a primitive attribute to `null`. |
| `MQ1309` | A sub-select `exists` or `notExists` lifts no outer column, or a correlated child lifts no parent column when the plan is built. |
| `MQ1310` | An `Outer.column` is resolved outside its correlation or lifted through two sub-select levels. |
| `MQ1311` | A lifted path starts at another root or is an entity join's own column, at definition time, or crosses a to-many join at first resolution. |
| `MQ1312` | An IN or NOT IN sub-select compares an embeddable on either side. |
| `MQ1313` | A custom operator renderer or preparation returned null or threw; see below. |
| `MQ1314` | A grouped query uses a sub-query as a group key or reads an outer column outside the group keys. |
| `MQ1315` | Invalid full-text configuration identifier at the factory call; see below. |
| `MQ1316` | A wrapped filter needs the statement's own entity root and a supported render site. |
| `MQ1317` | A wrapped filter fetched an association in its sub-query. |
| `MQ1318` | A request names an unknown or excluded filter. |
| `MQ1319` | A request filter key or value is malformed. |
| `MQ1320` | A request value cannot be converted, exceeds 1,000 digits or has a scale outside ±1,000. |
| `MQ1321` | A request operator does not apply to the column type. |
| `MQ1322` | GraphQL connection arguments are invalid. |
| `MQ1323` | The GraphQL selection cannot be mapped. |
| `MQ1324` | A filter name is reserved for paging, sorting or another request key. |
| `MQ1325` | A join in `exists` could lose or repeat rows or test another link. **Fix** Declare the path and [test the element or link directly](filters.md#custom-predicates-in-exists). |
| `MQ1326` | A collection test can lose rows without a root, or two reads of a `RIGHT` join can disagree. **Fix** Try [`exists` for the collection or a `LEFT` join](filters.md#when-a-right-join-is-refused). |
| `MQ1401` | Grouped query: selected non-aggregate column is not in the group-by. |
| `MQ1402` | Grouped query: keyset paging or primary-key-first not allowed. |
| `MQ1403` | Grouped query: Agg.sum or Agg.sumAsLong over a column whose SQL sum type differs from the result type. |
| `MQ1404` | Grouped query: aggregate passed to `groupBy`, which takes columns only. |
| `MQ1405` | Grouped query: Agg.of expression returned `null`, or Java type does not match declared type. |
| `MQ1406` | Grouped query: orderBy key does not fit the grouping (non-group-key column on grouped query, or aggregate on ungrouped one). |
| `MQ1407` | Grouped query: `having(...)` on an ungrouped query. |
| `MQ1408` | Grouped query: aggregate function over a column with a ColumnConverter (`sum`, `sumAsLong`, `avg` and `avgExact`, and `round` over a `min` or `max` of a converted column; `min`, `max` and `countDistinct` take an `OrderedColumnField` and do not compile over any other converted column). |
| `MQ1409` | Grouped query: column selected under a `presentBy` join whose key columns are not all group keys. |
| `MQ1410` | Runtime `groupBy` or group key over a column that selects a whole to-one entity. Group by the id form instead. |
| `MQ1411` | `Agg.avgExact` over a `Double`, `Float` or another input with no exact rendering, or `Agg.round` / `Expr.round` with a scale below 0 or above 30. Use `Agg.avg` for an approximate average, and a scale from 0 to 30. |
| `MQ1412` | `filter(...)` on a rounded aggregate (filter the aggregate it rounds), an `Agg.of` field or an already filtered aggregate, with a condition that leaves no filter, reads a correlated value, or is a filtered `count(table)` over an embedded or composite id with no usable first id attribute, or adds a to-many join; or an `Agg.firstBy` whose order key is an aggregate or window field, or whose value or order key is read through a to-many join, or that reads a [source without a unique key](source-models.md#non-unique-sources). |
| `MQ1501` | An expression reads a converted column whose converter cannot run in SQL. |
| `MQ1502` | An expression, operator, key, cursor or assignment value cannot bind, or binder failed; see below. |
| `MQ1503` | Division of two integers can truncate differently across databases. |
| `MQ1504` | An empty CASE condition would always match. |
| `MQ1505` | A CASE condition uses `add`, `exists`, a sub-select, a correlated value or `op`. |
| `MQ1506` | A function name is invalid or names a built-in aggregate. |
| `MQ1507` | The declared expression type differs from the type the provider reports. |
| `MQ1508` | An `Expr.constant` cannot be rendered as a literal: its value is not a `String`, `Number` or `Boolean` after the column's converter, the column is not a basic attribute of a root table, the provider has no constant renderer, or it is used other than as a comparison or `in` operand. The message names the cause. Rendering `LAG` or `LEAD` with a fallback also fails if the provider converts the argument or fallback. |
| `MQ1509` | `Expr.nextval` misused: a name that is not a plain, optionally schema-qualified identifier, use in a filter, `having`, order or group key, or a vendor with no sequences (MySQL). |
| `MQ1510` | An aggregate reads a value from a sub-query that uses the outer row. |
| `MQ1511` | A count, sum or first-row sub-query reads across a to-many association. |
| `MQ1512` | A statement reads a `QueryParam` without a binding. Check the scope named in the message. |
| `MQ1513` | Two different params read in one scope share a name. Reuse one param or give each a distinct name. |
| `MQ1514` | A bare `Expr.param` has the wrong boxed attribute type for its operand. The factory rejects the call. |
| `MQ1701` | A fetch plan's join plan whose join has no column of the query's selection at or below it. |
| `MQ1702` | A column a fetch plan needs (a child's key, an enricher's column) is read through a to-many join; checked on first execution, and `count` logs a warning instead. |
| `MQ1703` | A fetch plan names the same child or join twice. |
| `MQ1704` | A fetch plan with a child, at any join depth, on a grouped query. |
| `MQ1705` | A join plan selects an aggregate, which cannot be re-rooted under the join. |
| `MQ1706` | A batched enrichment reads columns without declaring its key. |
| `MQ1707` | The enrichment batch size is below one. |
| `MQ1708` | A key-group definition that does not fit its child or query, at the plan build for a child and at `build()` for a query, before any statement: a key type unequal to the key's attribute type, a group param nothing reads or that the model also binds, `verifyMissing` with no `bind` or on a to-many child, or a group param read in a way the child or query does not allow. See [Child loads over partitioned tables](fetch-plans.md#child-loads-over-partitioned-tables) and [Key groups](reading-keys.md#key-groups-on-a-partitioned-table). |
| `MQ1711` | A [correlated child](correlated-children.md#limits-checked-before-the-parent-runs) omits a bound (`maxPerParent(n)`, `firstPerParent(n)` or `unbounded()`), uses key groups, lifts through an entity join, source join, treated node or join whose `joinFilter` reads a `QueryParam`, uses a lift in another correlation or the child's own filters, order, selection, join filters or nested plans, reads a `QueryParam` in its correlation, or has a hand-written child query that is grouped or has no primary key. A join whose `joinFilter` reads a `QueryParam` fails when the parent query is built. Embedded steps and lifts in the customizer are detected when building the child statement, still before the parent runs. |
| `MQ1713` | A value, map or element child's statement joins a collection besides its element collection, which would repeat its values; an element child whose `isElement()` disagrees with its join, or a map child whose `isElementModel()` and `elementQuery()` disagree; at the plan build, before the parent's statement. |
| `MQ1714` | A map child's non-empty filter needs an `@ElementModel` value; the map has basic values. Refused when the fetch plan is built, before any statement. |
| `MQ1715` | The child cannot be [ranked per parent](fetch-plans.md#first-n-children-per-parent). |
| `MQ1716` | The selected child cap exceeds the application maximum in `projectCapped`. |
| `MQ1601` | Bulk write: no predicate left after skipping rows, or a conflict arbiter's `where(...)` whose filters were all skipped. |
| `MQ1602` | Bulk write: column is assigned twice, or a to-one and its target's id both are, or an embeddable and its attribute. |
| `MQ1603` | Bulk write: `set(column, null)` called; NULL must be written with `setNull`. |
| `MQ1604` | Bulk write: assigned column is not on the root (self-referencing join). |
| `MQ1605` | Bulk write: primary-key or `@Version` column is assigned. |
| `MQ1606` | Bulk write: `expectVersion` used incorrectly or on a root with wrong type. |
| `MQ1607` | Bulk write: `Changes.from(...)` names a column that is not writable. |
| `MQ1608` | Bulk write: `@PrimaryKey` is not the root entity's id. |
| `MQ1609` | A write expression uses a converter or cannot write a whole foreign key. For several reported columns a bulk copy needs Hibernate 7, a destination referencing the primary key, and a column and expression of the entity type. A source path must copy a to-one whose id is held locally by the updated row. A composite key in a document is refused. An insert's expression for a to-one of several key columns fails on both. **Fix** Bind converted values with `set`, or [assign each id attribute](bulk-writes.md#when-a-parent-key-cannot-be-copied). |
| `MQ1610` | Bulk write: an update `throughEntities()` combined with `keepVersion()`, `expectVersion(v)` or `setExpression`, whatever the call order. |
| `MQ1611` | Write assignment: an unknown path, an id, a `@Version`, a collection, a to-one or a whole embeddable, overlapping kinds for one path, or an entity class that is a subclass of the write's root. |
| `MQ1612` | Write assignment: a type the attribute cannot take, or a supplier returning `null` or the wrong type. |
| `MQ1613` | Write assignment: a `setExpression(column, ExpressionField)` whose expression reads a column or binds a parameter, or an insert-values with one on a provider that cannot render it. |
| `MQ1801` | [Unsafe to-one value](#writing-a-to-one-by-value). Insert: a column is not mapped, is mapped or set twice, is not on the written root, or is not in the model's `InsertColumns`; a `map` between columns of different types or not [stored alike](filters.md#columns-stored-alike), or between to-ones by entity, or embeddables that hold one, an `@EmbeddedId` and a to-one by that id included, whose keys fail the reference check because of a join to read an id, an unconditional join to the target or one inside its key, different references or conflicting column names (see [copying a foreign key](inserts.md#copying-a-foreign-key)), or from a `@NotFound` to-one or the inverse side of a one-to-one, which would lose the rows without a target; a to-one written by an id its foreign key does not hold, or set by its entity in an insert-select; `lockKeys()` on insert-values; `insertReturningKeys` with `commitEachChunk()`. An [insert through a to-one](#writing-through-a-to-one) misses its key column. A split id assignment can conflict with a reported alternate key even with no path answers. |
| `MQ1802` | Insert: the model names a generated id, lacks an id that has no generator, a `setExpression` writes the id, or a row has a `null` assigned id; `persist` names a generated id (where the provider reports the generator) or part of a composite id. |
| `MQ1803` | Insert: a `null` row. |
| `MQ1804` | [Unsafe to-one value](#writing-a-to-one-by-value). Invalid conflict clause, unsupported filter, or an assignment that would store a wrong value or none. **Fix** Check the conflict columns and filter below or [assign each id attribute](inserts.md#when-a-parent-key-cannot-be-copied). A [joined entity part](#writing-through-a-to-one) misses its key column on conflict. A split id assignment can conflict with a reported alternate key even with no path answers. |
| `MQ1805` | Unsupported generator or mapping, abstract target, multi-table insert or an insert that would lose values. See below. |
| `MQ1806` | Insert: a `chunked` insert-select whose source and target overlap, or whose tables the provider cannot name, or whose source joins through a link or collection table (`@ManyToMany`, `@ElementCollection`, a `@OneToMany` over a join table). |
| `MQ1807` | Insert: keys requested for an `IDENTITY` or assigned id, or a key type that is not the id's type. |
| `MQ1808` | Insert: two rows of one insert-values call with a conflict clause share a conflict-key tuple. |
| `MQ1809` | `persist(persist, returning)`: a query with a `where` or `having` that recorded a filter, `groupBy`, a fetch plan, `customize`, `orderBy`, `keyset` or `primaryKeyFirst`, a lock, a `joinSource(...)`, or a column the flushed entity cannot fill. A returning write also refuses a column on a table other than the written one, `throughEntities()` and `commitEachChunk()`. |
| `MQ1901` | `keyset()` or `primaryKeyFirst(...)` on a query over a [non-unique source](source-models.md#non-unique-sources), whose key does not identify a row; or a window over one that breaks ties by the key, such as `ROW_NUMBER` or `LAG`. Add a `@Discriminator`, use `tree(...)`, or group the source first. |
| `MQ1902` | A recursive source built wrongly: a `maxDepth` below 1 or above `Integer.MAX_VALUE - 2`, `recursive(...)` on a model with no `@Depth`, a `@Depth` model built without `recursive(...)`, a `depth(...)` column that is not among the fields, a source `where` that reads its own depth field (filter it in the query over the source), or a step whose two keys are not [stored alike](filters.md#columns-stored-alike). |
| `MQ1903` | A row lock on a query that reads or joins a source: a locking clause cannot follow through a common table expression. |
| `MQ1904` | Two branches of one set operation fix the same `@Discriminator` value, two combined sources read different shapes or fields in a different order, type or converter, a `discriminator` column is not a key column, or a side of the operation is a recursive source. Also a source whose own `where`, `having` or window reads its discriminator (filter it in the query over the source), and a [hand-built source](source-models.md#keys-of-hand-built-sources) with a wrong key. |
| `MQ1905` | A hand-written `ColumnField.of` or `TableField.join` over a source root, or `joinSource` on a query rooted at a source; a generated outer column is `ColumnField.over(model, root, sourceConstant)`. |
| `MQ1906` | A source's `where` predicate whose path crosses a to-many join, which no join inside the CTE can express; use `Filters.exists(path, inner)`. Also a field of an ungrouped source that crosses one; group the source. |
| `MQ1907` | A nested source lacks a matching inner query or also declares recursion. |
| `MQ1908` | A source field reads a value from a sub-query that uses the outer row. |
| `MQ1909` | A sub-select uses a source as its root. |
| `MQ1910` | A `joinSource` binding refused when the query is built, before any statement: its `SourceJoin` pairs miss a key field of the source, name a field that is not a key field or pair one twice; the source is not unique (a set operation, a plain `recursive(...)` source or an ungrouped source over one; the message names `tree(...)` when it recurses); one join is bound twice, by name; a source of another model is bound through a raw type; the joined chains walk more than one recursive source; a hand-written `on(...)` pair has a converted source key field or differing attribute types, or its columns are not [stored alike](filters.md#columns-stored-alike); an outer column is read through a `treat`; or an outer column reads an entity join the query does not bind, one anchored on a joined source, another joined source's columns, or, for an `INNER` source, a `LEFT` entity join; at first resolution, an outer column read through a to-many path, which would repeat an outer row. See [Joining a source](source-models.md#joining-a-source). |
| `MQ1911` | Invalid hand-written entity join; see the checks below. |
| `MQ1912` | Invalid request-bound join filter; see the checks below. |

For `MQ1805`, choose a concrete subclass when [the target is abstract](inserts.md#when-the-target-is-abstract),
including for `persist`. For a multi-table insert (`JOINED`, `@SecondaryTable` or a to-one join table) use `persist`.
For a `TABLE_PER_CLASS` parent where
[the insert would lose values](inserts.md#when-an-insert-would-lose-values), use `persist` or insert
the concrete leaf. Other causes include a generator the call cannot
use (a pooled sequence or a table or UUID generator on an insert-select), a composite id with generated
parts, `@MapsId` or a constructor-only embeddable under `persist`.

For `MQ1512`, bind the named param on the builder that reads it. Use `ModelQuery.Builder#bind` for a root query
and `SourceQuery.Builder#bind` for each source body or set-operation branch. A query's key groups can supply a
per-round value. For a child load, use the child model's own binding or, for eligible predicates,
`ChildQuery#keyGroups`. The child model's key groups apply only to its own keyed reads. Direct rendering and custom
callbacks can also read an unbound param at render time.

A bulk update, delete or insert cannot bind a param. Pass the value directly to the write. A param in `where` or
a conflict update's `where` raises `MQ1512` at build. A conflict arbiter raises `MQ1804` and `setExpression`
raises `MQ1613` for a param read.

For `MQ1513`, compare both read sites in the message. The builder checks names before missing bindings, even if
both params are bound. Binding the same param again replaces its value. An unused binding is allowed. Diagnostics
identify params by name and type and never show a bound value.

For `MQ1514`, match the boxed attribute type exactly. For example, use a `QueryParam<Long>` with a `Long`
attribute. For mixed numeric arithmetic, use the three-argument overload that declares the result type.
A converted column uses its underlying attribute type. Existing `MQ1001` checks take priority.

`MQ1911` rejects a converted anchor, one not [stored alike](filters.md#columns-stored-alike) with its attribute, pairs
over two joined sources or an unbound source, pairs mixing a joined source's columns with the root's, a refused chain (a
column anchor over an entity join bound after it, its own root, one the query does not bind or one anchored on a joined
source, or an `INNER` join anchored on a `LEFT` one), a treated node, a source or an `Outer` lift, a query rooted at a
source, a duplicate name, or a bad `when` term (a second one, a converted column, one a chain could not read, or on a
source-anchored join one off the root and its to-one paths, or a value that is null, not of the column's boxed type or
not bindable) at build. At first resolution before SQL it rejects partial, extra, repeated, non-id or association-id
pairs, boxed-type mismatches, to-many paths, and a column anchor through a to-many path or reading a to-one by its id;
an entity class the render options' metamodel rejects as unmapped (without a metamodel, the provider decides: Hibernate
may throw its own exception). A column over an entity join the query does not bind is `MQ1003`. See [Entity
joins](source-models.md#joining-an-entity).

For a [key join](source-models.md#joining-on-a-unique-non-id-key), `MQ1911` also covers a missing mode in
`ofKey(...)`, invalid key pairs and declared `CHECK` pairs that fail to match one complete key at resolution.
If the provider's answer lacks a complete matching key and processor evidence exists, the message names both
the processor and provider views.

`MQ1912` rejects a root or INNER join, a filter on an entity join the query does not bind, another table or descendant path, `exists`, an aggregate, window or
correlated value, or a sub-query crossing the join at build. At first resolution before SQL it rejects id-form
access, a join key whose filter is never applied, another key resolving to the same join, or filter columns
creating a descendant join. It also rejects a join that renders `INNER` (declared, and not turned `LEFT`) below a
filtered join, an `INNER` entity join whose column anchor or `when` column reads through a filtered join, and an
`INNER` joined source whose outer column reads through a filtered join, at the first statement that resolves it;
declare it `LEFT`.

For `MQ1313`, the message names the operator and column; a thrown `RuntimeException` is the cause. Preparation fails
when adding the filter, rendering when building the statement. A `ModelQueryException` keeps its own code.
`MQ1315` requires ASCII letters, digits and underscores, starting with a letter or underscore, with at most one schema
qualifier (`english`, `public.my_config`). Null, blank, quoted, `$` and non-ASCII names are refused (AC-FLT-32).

For `MQ1316`, pass the query's own root table to `Filters.isolated` and put the term in its `where`. Move it
out of `exists`, a CASE condition, an aggregate filter or an `ON CONFLICT` where. A projected source has no
entity root to correlate. Apply the filter in the source query's own `where` instead.

For `MQ1317`, replace `fetch` with `join` in the isolated condition. A fetch cannot load an association from
an `EXISTS` sub-query. Without `model-query-hibernate`, the check cannot see fetches under `treat`.

For `MQ1502`, expression values exclude null, `Optional`, arrays, `Collection`, `Map`, `Date`, `Calendar`, enums and
entities. Operator values always exclude `Optional`, `Collection` and `Map`. Without a mapping-aware binder, only
strings, `java.lang` or `java.math` numbers and `java.time` values bind: a value of a mapping-dependent type (an
enum, `Boolean`, `UUID`, array, or a converter's non-JDK attribute type) fails with `MQ1502`. That restriction also
applies to a `<C, V>` operator and an expression the binder declines through `typesBy`, even with a binder
installed. Under inline value handling (`hibernate.criteria.value_handling_mode=inline`,
`ProviderSupport#inlinesValues`), every filter value, call-time key (`one(q, key)`, `byKeys`, primary-key-first
pages), keyset cursor, fetch-plan round key, and update assignment binds as an explicit statement parameter: where
no binder types the column, a value of a mapping-dependent type (an enum, `Boolean`, `UUID`, array, or a
converter's non-JDK attribute type) fails with `MQ1502` naming the operation and column before any statement runs
(`R-FLT-08`). For call-time inputs, `MQ1502` indicates input the environment cannot bind rather than an invalid query
definition (`D-177`). A binder throwing, returning null or reusing a parameter already bound by the statement also
fails with `MQ1502`, naming the operator and column, before any statement runs (`R-FLT-21`, `R-VND-24`).

For `MQ1804`, conflict columns must be the id, a natural id or a declared unique constraint. Other causes include
`doNothing` the provider cannot render; a vendor detecting any unique key without `anyUniqueKey()`; a `doUpdate`
assigning a key column, or a to-one and its target's id both, or an embeddable and its attribute, or reading two or more
assigned columns in its `where` without `conflictUpdateWhereOnAssignedColumns(true)`; a blank `onConstraint` name; or an
`onConstraint` or arbiter `where` the vendor does not support. Any `op` in an arbiter's `where` fails at `build()`; a
value-form `op` in a conflict update's `where` fails on first execution, naming the operator. Field-form `op` is allowed
there (R-WRT-34, R-WRT-52).

A conflict update also raises `MQ1804` in these cases.

- It assigns a multi-column to-one with `setExpression`, except through a root embedded id. On Hibernate 6
  a copy of an `@Any` also fails because it repeats the first column.
  [Assign each id attribute](inserts.md#when-a-parent-key-cannot-be-copied).
- It assigns a composite key inside a document on Hibernate 7.
  [Assign each id attribute](#the-key-is-inside-json-or-another-document).
- It uses `setFromRow` for a multi-column key that references other attributes than the id.
  [Use a native update](bulk-writes.md#when-a-parent-key-cannot-be-copied).
- It assigns a column the insert leaves out, into a `TABLE_PER_CLASS` parent on PostgreSQL. Hibernate skips it.
  [Add the column or update first](inserts.md#when-an-upsert-would-skip-a-column).

See [Running queries](queries.md), [Filters](filters.md), [Grouped queries](grouped-queries.md),
[Bulk writes](bulk-writes.md) and [Inserts](inserts.md).

### Writing through a to-one

Suppose `coded.order` refers to a customer's code, and `c_a` and `c_b` hold that code and the
line number. For customer id `8` with code `108`, the column `wrong` below names `coded.order.id`.
The provider can write `8` to the root id and leave `c_a` empty. A different slot in the same
key also fails this check. The insert and its conflict assignment can have different destinations.

| Failing call | Why it fails | Parameterized replacement |
|---|---|---|
| `rows.set(wrong, 8L).build()` | `MQ1801` on execution. The key holds the code. | `insert into mq_ni_auto(id,mark,code,c_a,c_b) values(901,7,52,?1,?2)` |
| `rows.onConflict(mark).doUpdate(u -> u.setNull(wrong)).build()` | `MQ1002` on execution. Clearing this path can clear the root id. | `update mq_ni_auto set c_a=?1,c_b=?2 where id=?3` |
| `rows.onConflict(mark).doUpdate(u -> u.set(softOrder, order)).build()` | `MQ1804` for a joined entity part of the local key. | `update mq_ni_auto set f_a=?1,f_b=?2 where id=?3` |

Bind `108` and `2` for the first key. To clear the key, bind two nulls. For the last update bind
the referenced order id and sequence. Bind the stored row's id as the third parameter of each
update. These statements replace the individual insert or update in a transaction. They do not
choose the conflict branch for you. See `InsertDestinationTest`.

#### When no key column holds the attribute

The message gives the reason. Each needs a different write.

| Failing call | Reason in the message | Write that works |
|---|---|---|
| `u.set(pairedStatus, 4L)` with `paired.status` | It is stored with the target. | Update the target entity, `ModelUpdate.builder(PAIRED)...set(STATUS, 4L)`. To reference another row, assign the to-one, `u.set(paired, 6L)`. |
| `u.set(holder, 902L)` with `paired.holder.id` | The inverse side has no foreign key column. | Write the owning side: `u.set(paired, 5L)` on the row that holds the key. |
| `u.set(formula, 8L)` with `formula.id` | A join formula has no writable column. | Set the attribute the formula reads, `u.set(num, 8L)`. |
| `rows.set(tags, 4L)` with `paired.tags` | A collection keeps its rows in another table. | Change it on the loaded target, `em.find(Paired.class, 5L).tags.add(4L)`, or write its table. |
| `rows.set(code, 12L)` with `payload.coded.code` in a JSON embeddable | An insert writes the whole document. | `insert into orders(id,payload) values(?1,?2)` with the whole document as the second value, cast as your database needs. |
| `rows.set(wrong, 8L)` with `coded.order.id` | None of these. | Bind the key columns as above. |

See `InsertDestinationTest` and `AggregateValueTest`.

#### A to-one past another to-one

Pass the entity to write `pair.order`. A plain id or an entity of another class is refused before SQL,
with `MQ1801` on an insert and `MQ1804` or `MQ1002` on conflict. An insert-select's `set` takes the
entity through no column.

Two values go to Hibernate unchecked, and each can store a wrong key:

- **A reference obtained as a superclass of the target**, as `em.getReference(Party.class, 8L)` for a
  `Customer` key, here and for a to-one in an embeddable. When row `8` is another kind of `Party`,
  Hibernate can store its key. Request the reference as the target's class. On Hibernate 6.6 a detached
  reference of this kind that was never loaded fails with a `LazyInitializationException`, and nothing is stored.
- **An entity for a target that no Java declaration settles.** When a mapped superclass declares the
  to-one by a type variable (`T order`) and only `orm.xml` names its `target-entity`, an entity of
  another class that fits the declared type can be stored. Name the class in `@ManyToOne(targetEntity = ...)`.
  Keep the two the same: when `orm.xml` names another class than the annotation there, the check follows
  the annotation.

A foreign key constraint rejects such a key when the target table has no row for it. It does not
reject a row of the wrong subclass in a shared `SINGLE_TABLE` table.

| Failing call | Write that works |
|---|---|
| `u.set(orderAsLong, 8L)` with `pair.order` typed `Long` | Type the column as the entity and pass it, or set the path of its id, `pair.order.id`, when the message names it. |
| `ModelInsert.select(...).set(order, customer)` with `pair.order` | Set the path of its id, `set(orderId, 9L)`. With no such path in the message, use a parameterized `insert into ... select` that binds every key column. |

`setNull` runs for each of these keys. `setExpression` and `setFromRow` run only where the provider
reports a single key column that holds the target's id, as `pair.order` does. For a key that
references another attribute, as `coded.order` can, use a parameterized native update. See
`InsertDestinationTest`.

### Writing a to-one by value

Check the operation first. A bulk update reports `MQ1004`, an insert reports `MQ1801` and a conflict
assignment reports `MQ1804`. Check nested values too. What `setExpression` returns
[is not checked](bulk-writes.md#setting-a-parent-by-value) for the attributes the key references.
The insert can fail before its conflict action. These examples show the
refused call and its replacement as alternatives. Run the replacement in a transaction with your own
table names, row filters, version checks and tenant restrictions.

| Message or symptom | Reason and example |
|---|---|
| No foreign key column holds that attribute for this write | [Use the write for its reason](#when-no-key-column-holds-the-attribute). |
| A to-one past another to-one | [Pass its entity or write its id path](#a-to-one-past-another-to-one). |
| The provider joins to read part of the target id | [Bind the stored key parts](bulk-writes.md#setting-a-parent-by-value). |
| The foreign key references attributes other than the primary key | Supply the referenced values with a parameterized statement. |
| No writable parts | An `Object` column can omit the key. [Declare the id type](inserts.md#supplying-the-whole-parent-key). |
| A shared primary key or a read-only join | Use a parameterized native statement on the owning table. |
| An inverse association | [Write it on the owning side](#the-inverse-side-has-no-local-key). |
| Only join formulas | There is no writable column. Change the attributes the formulas read. |
| Columns and formulas | Use a parameterized native statement for the columns. |
| One embedded attribute supplies all alternate columns | For a non-null value, use a parameterized native statement. |
| The id part … references another attribute than the id | Bind the referenced value in a parameterized native statement. |
| An id cannot supply other attributes | [Bind the stored pair](bulk-writes.md#setting-a-parent-by-value). |
| … is not an entity and cannot supply … | [Pass the parent itself](bulk-writes.md#setting-a-parent-by-value), or bind the named attributes in a parameterized native statement. |
| … holds no value for … | [Use `find` or set the named attributes](inserts.md#supplying-the-whole-parent-key), or give the id if the message says so. |
| The instance may bind missing values (when the provider cannot read the parent, or without `model-query-hibernate`) | Use a managed parent loaded by `find` in this transaction. |
| The predicate reads several assigned columns | [Check the filter](inserts.md#conflictupdatewhereonassignedcolumns). |

#### The inverse side has no local key

On the inverse side there is no local key to update. Set the owning row's column instead.
Here order 7 refers back to owner 66. See `SpecialValueTest`.

=== "Plain JPA"

    ```java
    executor.update(update.set(OWNER_ID, 66L).whereKey(7L).build()); // refused
    em.createNativeQuery("update owners set order_id=:o where id=:id")
            .setParameter("o", 7L)
            .setParameter("id", 66L).executeUpdate();
    ```

=== "Spring repository"

    ```java
    // In the transactional service
    orders.update(update.set(OWNER_ID, 66L).whereKey(7L).build()); // refused
    orders.attachOrder(7L, 66L); // rewrite

    // In the repository
    @Modifying
    @Query(value = "update owners set order_id=:o where id=:id", nativeQuery = true)
    int attachOrder(@Param("o") long o,
            @Param("id") long id);
    ```

#### The key shares the primary key

Changing or clearing a shared part can change the row's identity. If you intend to move the row to a
new key and its constraints allow that, explicitly update the key with the old identity in the filter.
Here owner and sequence form the key. See `SpecialValueTest.ac_wrt_64_key_ownership_comes_from_the_mapping`.

=== "Plain JPA"

    ```java
    executor.update(update.set(OWNER_ID, 11L).whereKey(oldKey).build()); // refused
    em.createNativeQuery("update orders set owner=:o where owner=:old and seq=:s")
            .setParameter("o", 11L)
            .setParameter("old", 10L)
            .setParameter("s", 1L).executeUpdate();
    ```

=== "Spring repository"

    ```java
    // In the transactional service
    orders.update(update.set(OWNER_ID, 11L).whereKey(oldKey).build()); // refused
    orders.moveOrder(11L, 10L, 1L); // rewrite

    // In the repository
    @Modifying
    @Query(value = "update orders set owner=:o where owner=:old and seq=:s", nativeQuery = true)
    int moveOrder(@Param("o") long o,
            @Param("old") long old,
            @Param("s") long s);
    ```

#### The key is inside JSON or another document

Suppose `payload` is a JSON column that holds a composite parent key in its members `fa` and `fb`, and a stamp. On
PostgreSQL with Hibernate 7, setting the parent as a whole stores both parts in the first member and leaves the second
unchanged: `{"fa": {...}, "fb": 4}`. The same happens inside an XML column. The library refuses `set`, `setNull` and
`setExpression` of such a key before SQL, in a bulk update (`MQ1004`, or `MQ1609` for an expression) and in `doUpdate`
(`MQ1804`). It refuses them for every database on Hibernate 7.
H2 and MySQL raise an error of their own when such an assignment runs.

One level deeper the document itself is at stake: a key below an embeddable of the document, or in a JSON document
inside a SQL struct. There Hibernate can replace the whole document with the key. Every `setExpression` of a key
there is refused, and so is setting or clearing a key of several columns as a whole. Setting or clearing a key of a
single column there is not refused and can lose the other members too. Assigning one id attribute has the same
problem, so for any of these use a native update of the document column. A JSON document directly inside another one is
not affected.

Otherwise assign each id attribute. The other members keep their values. In a bulk update use JPQL with the same row
filter. To clear the key, bind two nulls.

=== "Plain JPA"

    ```java
    executor.update(update.set(PARENT, parent).whereKey(7L).build()); // MQ1004 on Hibernate 7
    em.createQuery("update Order o set o.payload.parent.id.a = :a, o.payload.parent.id.b = :b where o.id = :id")
            .setParameter("a", 1L)
            .setParameter("b", 2L)
            .setParameter("id", 7L).executeUpdate();
    ```

=== "Spring repository"

    ```java
    // In the transactional service
    orders.update(update.set(PARENT, parent).whereKey(7L).build()); // MQ1004 on Hibernate 7
    orders.changeParent(7L, 1L, 2L); // rewrite

    // In the repository
    @Modifying
    @Query("update Order o set o.payload.parent.id.a = :a, o.payload.parent.id.b = :b where o.id = :id")
    int changeParent(@Param("id") long id,
            @Param("a") long a,
            @Param("b") long b);
    ```

In `doUpdate`, name the same attributes. `PARENT_A` is the column `payload.parent.id.a` and `PARENT_B` is
`payload.parent.id.b`.

=== "Plain JPA"

    ```java
    executor.insert(rows.onConflict(ID).doUpdate(u -> u.set(PARENT, parent)).build()); // MQ1804 on Hibernate 7
    executor.insert(rows.onConflict(ID).doUpdate(u -> u.set(PARENT_A, 1L).set(PARENT_B, 2L)).build());
    ```

=== "Spring repository"

    ```java
    orders.insert(rows.onConflict(ID).doUpdate(u -> u.set(PARENT, parent)).build()); // MQ1804 on Hibernate 7
    orders.insert(rows.onConflict(ID).doUpdate(u -> u.set(PARENT_A, 1L).set(PARENT_B, 2L)).build());
    ```

If the key references other attributes than the id, there is no id path. Replace the whole document in a native update.
Here `document` holds the new key members and the original stamp.

=== "Plain JPA"

    ```java
    em.createNativeQuery("update orders set payload=cast(:doc as jsonb) where id=:id")
            .setParameter("doc", document)
            .setParameter("id", 7L).executeUpdate();
    ```

=== "Spring repository"

    ```java
    // In the transactional service
    orders.replacePayload(document, 7L);

    // In the repository
    @Modifying
    @Query(value = "update orders set payload=cast(:doc as jsonb) where id=:id", nativeQuery = true)
    int replacePayload(@Param("doc") String doc,
            @Param("id") long id);
    ```

An insert that names a composite key inside a document, and on Hibernate 6.6 an update that sets nothing else, go to
Hibernate and fail with the database's own error. A single key member keeps its existing checks. In a SQL struct, you
can set or clear a composite key directly. PostgreSQL updates its members separately and preserves the stamp.
See `AggregateValueTest`.

#### The parts cover fewer or more columns than the key

The declared id can split differently from the actual mapping. Supply all mapped key columns explicitly.
This also works when a known association lacks a count and you know the owning columns.
See `OrdinaryValueTest` and `ForeignKeyColumnExecutionTest`.

=== "Plain JPA"

    ```java
    executor.insert(rows.set(PARENT_ID, key).build()); // refused
    em.createNativeQuery("insert into orders(id,fa,fb) values (:id,:a,:b)")
            .setParameter("id", 7L)
            .setParameter("a", 1L)
            .setParameter("b", 2L).executeUpdate();
    ```

=== "Spring repository"

    ```java
    // In the transactional service
    orders.insert(rows.set(PARENT_ID, key).build()); // refused
    orders.addOrder(7L, 1L, 2L); // rewrite

    // In the repository
    @Modifying
    @Query(value = "insert into orders(id,fa,fb) values (:id,:a,:b)", nativeQuery = true)
    int addOrder(@Param("id") long id,
            @Param("a") long a,
            @Param("b") long b);
    ```

#### A key part requires a join

An id can itself contain a to-one whose target always requires a join. Writing `parent.order` can then
write the root id. Bind both local columns directly. See `NestedKeyTest`.

=== "Plain JPA"

    ```java
    executor.insert(rows.onConflict(ID).doUpdate(u -> u.set(PARENT_ID, key)).build()); // refused
    em.createNativeQuery("update orders set fa=:a,fb=:b where id=:id")
            .setParameter("a", 1L)
            .setParameter("b", 2L)
            .setParameter("id", 7L).executeUpdate();
    ```

=== "Spring repository"

    ```java
    // In the transactional service
    orders.insert(rows.onConflict(ID).doUpdate(u -> u.set(PARENT_ID, key)).build()); // refused
    orders.changeParent(1L, 2L, 7L); // rewrite

    // In the repository
    @Modifying
    @Query(value = "update orders set fa=:a,fb=:b where id=:id", nativeQuery = true)
    int changeParent(@Param("a") long a,
            @Param("b") long b,
            @Param("id") long id);
    ```

This update assumes the row already exists. For an upsert use the database's conflict clause and bind
both columns on both branches. An insert-select copying the joined key also needs both local columns.

=== "Plain JPA"

    ```java
    executor.insert(select.map(ID, SOURCE_ID).map(PARENT, SOURCE_PARENT)
            .where(f -> f.eq(SOURCE_ID, 7L)).build()); // refused
    em.createNativeQuery("insert into orders(id,fa,fb) "
            + "select id,fa,fb from source_orders where id=:id")
            .setParameter("id", 7L).executeUpdate();
    ```

=== "Spring repository"

    ```java
    // In the transactional service
    orders.insert(select.map(ID, SOURCE_ID).map(PARENT, SOURCE_PARENT)
            .where(f -> f.eq(SOURCE_ID, 7L)).build()); // refused
    orders.copyOrder(7L); // rewrite

    // In the repository
    @Modifying
    @Query(value = "insert into orders(id,fa,fb) "
            + "select id,fa,fb from source_orders where id=:id", nativeQuery = true)
    int copyOrder(@Param("id") long id);
    ```

## `MQ2xxx`: execution

| Code | What went wrong |
|---|---|
| `MQ2001` | A page, export, chunk or child size is not positive, or a limit is negative. |
| `MQ2002` | The offset is negative. |
| `MQ2003` | A single-row read found multiple rows, or a collection join repeated a requested key. |
| `MQ2005` | `byKeys` read a row whose key equals none of the requested values: the column's collation is case-insensitive or ignores trailing spaces, or a `BigDecimal` key's scale differs. |
| `MQ2101` | Streaming needs a transaction on this database (PostgreSQL). |
| `MQ2102` | A locked read ran without an active transaction. |
| `MQ2201` | A row's primary key mapped to `null` during export or primary-key-first paging. |
| `MQ2202` | A keyset column is NULL and has no explicit `nullsFirst()`/`nullsLast()`. |
| `MQ2203` | An operation that needs a primary key was used on a query without one. |
| `MQ2204` | Key-based paging or offset export over a selection read through a to-many join. |
| `MQ2205` | A keyset page, keyset export or chunked write repeated a key (see below). |
| `MQ2206` | A `QueryCustomizer` narrows the phases of a primary-key-first query differently. |
| `MQ2207` | A keyset page was requested without enabling `keyset()`. |
| `MQ2208` | A cursor is malformed or has been edited. |
| `MQ2209` | The cursor belongs to another ordering. |
| `MQ2210` | A key value cannot be encoded or makes the cursor too long. |
| `MQ2211` | A lock on a read that refuses one: `page`, `count`, `stream` and `export` refuse any lock, `one(q)` refuses `SKIP_LOCKED`, and a locked query whose statement has a join, such as a to-one id read, is refused. Filter the related rows with `Filters.exists(...)` instead of joining. |
| `MQ2212` | A read that identifies a row by its key on a query over a non-unique source: `export`, `byKeys`, `one(q, key)`, a fetch plan with a child, a join plan or an enricher, or an offset `page` or a `first(q)` whose selected column cannot be ordered. |
| `MQ2213` | More than one row has the model's key, or key-join validation found a duplicate target key. |
| `MQ2214` | An offset page with a treated type disagrees with its total. This is a warning. |
| `MQ2215` | A query with key groups read by anything but `byKeys` or `one(q, key)`: `list`, `page`, `count`, `one(q)`, `first(q)`, `export`, `stream`, or as the `returning` query of a write; before any statement, naming the call and the params the groups bind. See [Key groups](reading-keys.md#key-groups-on-a-partitioned-table). |
| `MQ2216` | A row holds `NULL` for a model's primitive field, which can't hold it; use the boxed type. The message names the field and the column. |
| `MQ2301` | A sort property resolves to no column or to several, asks for `ignoreCase`, or names a sort on a query without a primary key. |
| `MQ2501` | A bulk write ran without an active transaction. |
| `MQ2502` | A chunk of a chunked write failed; `ChunkedWriteException` says what was committed. |
| `MQ2503` | An entity-mode update loaded a proxy your persistence context held for a row, and no `ProviderSupport` can unwrap it; add `model-query-hibernate` for Hibernate, or write under `CLEAR`. Nothing in the chunk was changed. |
| `MQ2601` | A to-one `@Child` found two distinct rows for one key. |
| `MQ2602` | An `Enricher.of` returned `null`, or a page of another size than it was given. |
| `MQ2603` | A parent has more children than `maxPerParent`, or a round reaches its row cap. Value children count rows before a `Set` collapses equal values. |
| `MQ2604` | A child row's key equals none of the keys it was matched to: the column's collation is case-insensitive or ignores trailing spaces. |
| `MQ2605` | `stream` with a fetch plan that loads children, join plans or enrichers; use `export`. |
| `MQ2606` | An enrichment by key returned `null`. |
| `MQ2607` | A key-group function returned `null`; the message names the key. After the parent's statement and before the child's first round; for `byKeys` and `one(q, key)`, before any statement. |
| `MQ2608` | A key's row was found only by the `verifyMissing` re-read of a child load, `byKeys` or `one(q, key)`; logged at `WARNING` once per definition, naming it and a sample key, never a bound value, never thrown. |
| `MQ2609` | Two entries with the same Java key for one parent in a map child, which a lossy key converter can cause; names the field, the parent key and the map key. |
| `MQ2701` | A recursive source's tree is deeper than its `maxDepth`. The message names the model, the limit and the key of the first row past it. |
| `MQ2702` | A recursive source's graph closed a cycle. The message names the model and the first key the cycle clause marked. |
| `MQ2703` | A [tree](source-models.md#trees) reached a key twice; narrow the seeds or use `recursive(...)`. The message names the model and the first column of the smallest duplicated key. |

For `MQ2205` during [keyset paging or export](paging-export.md), a page repeated the cursor's primary key or
an export repeated a key from the immediately preceding page. A cursor value may have changed on binding,
a row may have moved past the cursor, or the source may have a duplicate key. A chunked write raises the same
error if its key select returns a key written in the preceding round.

For `MQ2213` on a [key join](source-models.md#joining-on-a-unique-non-id-key), a bounded row guard names the join,
anchor values and model key if declared. A statement check names the join and key attributes. A first-use audit
of a `TRUST` join names the model, join, key attributes and duplicate tuple, including from a cached audit result.

See [Paging and export](paging-export.md) and [Bulk writes](bulk-writes.md).

## `MQ3xxx`: your models, at compile time

The processor reports these as compiler errors (a few as warnings) pointing at the field.

| Code | What went wrong |
|---|---|
| `MQ3001` | Unknown attribute, or a dotted `@Column(attribute)` that leaves embedded values. |
| `MQ3002` | Model type is not the entity attribute's type, and no converter provided or built in (`Instant` or `Date` over a `Timestamp`). On a to-one, a column that is not the target's id type, or whose mapping cannot be read by id (the message names the reason). An `@ElementCollection` element or map key type that cannot be read (D-260). |
| `MQ3003` | `@Join` attribute is not a to-one association, or the nested model's root does not match the target. |
| `MQ3004` | Missing `@PrimaryKey` on a model with no `@Aggregate` field. |
| `MQ3005` | `@Join` field is not `Optional<X>`, or `X` is neither a `@QueryModel` nor bound by a `@BindQueryModel`, or `X` has an `@Aggregate` or `@Computed` field. |
| `MQ3006` | Nested model has no `@PrimaryKey`, so presence cannot be decided. |
| `MQ3007` | Join cycle between nested models. |
| `MQ3008` | Class model has no no-arg constructor visible from its package, is abstract, or is an inner class (make it `static`). |
| `MQ3009` | Record component is primitive and not `@PrimaryKey`, or a primitive field's column can be `NULL`: a nullable attribute, a `treat` column or a `LEFT` entity or source join ([Models](models.md)). |
| `MQ3010` | Record has only a non-canonical constructor, or is generic. |
| `MQ3011` | `@FilterColumn` path does not resolve, crosses a collection with no explicit `joinType`, ends at an element collection's embeddable elements, or reaches an association inside them. |
| `MQ3012` | Two `@FilterColumn`s with the same `alias` and path prefix but different `joinType`. |
| `MQ3013` | `@FilterColumn` name clashes with a generated constant, is reserved, or is not a legal Java name. |
| `MQ3014` | `converter` is not a `ColumnConverter` between the field type and the attribute type. |
| `MQ3015` | Two generated constants would have the same name, or a constant clashes with a reserved one; or a generated class name is not a legal Java name, or is the model's own qualified name, its change set's name or a source class's qualified name. |
| `MQ3016` | A warning, not an error: a column on a to-one association selects the whole entity and has no converter. The message shows the `@Column(attribute = …)` id form that reads only the foreign key. |
| `MQ3017` | A class the model names (its `root`, a `shape`, a `@JoinSource` source, a `@JoinEntity` entity, a converter, a `treat` type or another class in its annotations), or one that a source model it reads or a model it nests names, does not exist, and no annotation processor generated it. A class another processor generates is fine: the model waits for it. Also reported on a `@BindQueryModel` binding in the same situation. |
| `MQ3018` | A `@Computed` or `@Aggregate(expression)` class is not a usable `ExpressionDefinition<Model, FieldType>`: its type arguments are not the model and the field's boxed type, or it has neither a public `INSTANCE` nor a visible no-arg constructor. |
| `MQ3019` | `@Computed` combined with `@PrimaryKey`, `@Column`, `@Join`, `@Child`, `@Aggregate` or `@Transient`, or on a primitive field. |
| `MQ3020` | `@Selected` field that is not exactly `SelectSet<Model>`, or a second `@Selected` field in the model. |
| `MQ3021` | `@Selected` combined with another field annotation of the library. |
| `MQ3022` | Warning: a `@FilterColumn` whose key in `fields()` a mapped column, a `@Computed` field or another `@FilterColumn` already holds is left out of `fields()` and stays a constant. |
| `MQ3023` | A model bound twice for one kind (in any round or package), or bound and annotated; or two bindings, a binding and an annotated model, or two annotated models, that would generate one class name. Keep one, or give one a `prefix` or another package. |
| `MQ3024` | A model, or a type enclosing it, that is private; a bound model, or a type enclosing it, that is not public; or a constructor, setter or getter the generated classes call from the binding's package that is not public; or a `model` that is no class or record. |
| `MQ3025` | A `@Computed` with no `value` and no `@BindExpression`, or on an annotated model; or a `@BindExpression` naming an unknown field, a field that is neither computed nor aggregate, one that already names a definition, or a field twice. |
| `MQ3026` | A `@Join` or `@Child` model of a bound model that is neither annotated nor bound in the same compilation. Bind it as well. |
| `MQ3027` | The `modelquery.jspecify` option is set but JSpecify is not on the classpath. Add `org.jspecify:jspecify` to the module that compiles the models. |
| `MQ3028` | `@GroupBy` on a column that selects a whole to-one entity. Group by the id form instead: `@Column(attribute = "customer") Long customerId`. |
| `MQ3029` | The id form of a to-one whose target has `@SQLRestriction` or `@Where`: a read would take a `null` id from a restricted row while the foreign key holds a value. Read it through a `@Join`. |
| `MQ3030` | `@Child` on a `@SourceModel`: a source is one statement, so it has no parent query to fill a child from. |
| `MQ3031` | A source model's `@PrimaryKey` is neither the root entity's id nor the full `@GroupBy` set, a group key is nullable in its mapping, or a `@FilterColumn` path crosses a to-many join. Filter it with `Filters.exists(...)` instead. |
| `MQ3032` | Invalid `@Window`. Check term paths, grouped keys or aggregates, required or forbidden arguments, result type, order and frame. Check for missing, misplaced or nonpositive `buckets`, `nth` or `offset`, conflicting or misplaced fallbacks, invalid literals, fallback type or mapping mismatches and visible converters with a fallback. `WindowField.of` raises it too, for a wrong result type or a missing order. |
| `MQ3033` | `@Window` on a model that is not a `@SourceModel`. |
| `MQ3034` | A `shape` that is no `@SourceModel`, leads back to the model or is itself a branch; or a branch that does not map its shape: a field of another name, type, converter or [stored form](filters.md#columns-stored-alike), a missing or extra field, a `@PrimaryKey` that is not the shape's, or a `@Discriminator` that is missing, doubled or misplaced, on a model that is no `@SourceModel`, or combined with `@Transient` or an ignored `@Column`. |
| `MQ3035` | `@Join` on a model rooted at a source, which has no associations: an outer model reads its source's columns by field name. |
| `MQ3036` | An outer model's `@PrimaryKey` is not exactly its source's key. |
| `MQ3037` | A recursive source is not well written: a `@Depth` that is not one `Integer`, a second one, a `@Depth` outside a `@SourceModel`, `@Window`, `@Aggregate` or `@GroupBy` beside it, or `@Transient`, `@Computed` or an ignored `@Column` on it. |
| `MQ3038` | A model's `root` is neither an `@Entity` nor a `@SourceModel`, or both. |
| `MQ3039` | A `@Child` model has a source root or a source join. |
| `MQ3040` | `generateChanges` on a model rooted at a source. A write needs an entity root; read the source through an outer model instead ([Source models](source-models.md)). |
| `MQ3044` | `@JoinSource` or `@SourceColumn` written wrongly: `on` misses or exceeds the source's key, pairs a key twice or mismatches a type, an unknown root attribute, source field or join, a class that is no `@SourceModel`, a repeated join name, a key field with a converter, a pair whose columns are not [stored alike](filters.md#columns-stored-alike), a `@SourceColumn` beside `@PrimaryKey` or an annotation that makes the field no column, a model that is not a `@QueryModel` rooted at an entity, or a nested `@Join` model's own joins that sit below a `@Join(entityJoin)` naming a join anchored on a joined source, are `INNER` below a `LEFT` `@Join`, anchored on a `@FilterColumn`, read an entity join through an association or `treat`, are anchored on the nested model's root below a `@Join` that uses `treat` or downcasts, or clash with a declared join's constant or name. |
| `MQ3045` | `@Aggregate` with `orderBy` but not `FIRST_BY` (or `FIRST_BY` without one), an unknown or malformed `orderBy` key, a `filter` class that is no public `FilterDefinition` of the model with an `INSTANCE` or no-arg constructor, a `scale` outside 0 to 30 or on a field that is not a `BigDecimal`, or an `AVG` field typed `BigDecimal` over a `Double` or `Float` attribute. |
| `MQ3046` | Invalid `@JoinEntity`, joined-entity column or joined-entity aggregate; see the checks below. |
| `MQ3047` | Invalid `@Join(entityJoin)`: named join not found, entity mismatch with nested root, `type`, `attribute` or `treat` written with `entityJoin`, a nested field that treats the joined root, or an `INNER` join below a `LEFT` entity join ([Source models](source-models.md)). |
| `MQ3048` | A model inherits a field that carries a model-query annotation or names a root attribute, and would lose it; declare it on the model or annotate it `@Transient` ([Models](models.md#shared-accessors-across-models)). |
| `MQ3201` | Aggregate model: field is primitive. |
| `MQ3202` | Aggregate model: field type does not match the function's result type. |
| `MQ3203` | Aggregate model: no `@GroupBy` field and is not `singleGroup`. |
| `MQ3204` | An annotation that would be ignored: `@GroupBy` with `@Aggregate`, `@Join`, `@Transient` or `@Window`; `@Aggregate` with `@PrimaryKey`, `@Column`, `@Join` or `@Transient`; `@Join` with `@Column` or `@PrimaryKey`; `@Transient` with `@Column`, `@PrimaryKey`, `@Join`, `@ExcludeFromDefaults` or `@Subtype`. |
| `MQ3205` | Aggregate model: `@Aggregate(fn = SUM)` over a 32-bit attribute. |
| `MQ3206` | Aggregate model: `@Aggregate(distinct = true)` on `SUM`, `AVG`, `MIN` or `MAX`. |
| `MQ3207` | Aggregate model: `@QueryModel(singleGroup = true)` combined with `@GroupBy` fields. |
| `MQ3208` | Aggregate model: `@Aggregate` takes `attribute` or `expression`, not both. |
| `MQ3301` | Update model: field maps through a join or a collection. |
| `MQ3302` | Update model: `@Join`, `@Aggregate`, `@GroupBy`, `@Computed` or `@Selected` not allowed. |
| `MQ3303` | Update model: field maps to the primary key or `@Version` attribute. |
| `MQ3304` | Update model: field maps to an attribute that can't be written. |
| `MQ3305` | Update model: to-one attribute written by id with the wrong id type. |
| `MQ3306` | Update model: `@PrimaryKey` is not the root entity's id. |
| `MQ3307` | Update model: field generates a change-set member that clashes with `Changes<M>`. |
| `MQ3308` | Update model: a field's constraint names a validation group the generated change set cannot name. |
| `MQ3401` | `@Child` field is not a `List` or `Optional` of a `@QueryModel` or bound model, carries another model annotation, is on an update model, or sets both `through` and `foreignKey`. |
| `MQ3402` | `@Child` `key` or `foreignKey` names no attribute of its root, names an association rather than one of its attributes, or crosses a collection in `key`. A `foreignKey` may cross one, for a many-to-many child. |
| `MQ3403` | `@Child` `key` and `foreignKey` attributes have different types. |
| `MQ3404` | `@Child` key of several attributes, an embedded value or an array: it takes one attribute each side. |
| `MQ3405` | A keyed `List` `@Child` without `foreignKey` (unless it has `through`), or whose model has no `@PrimaryKey`; or an `Optional` `@Child` whose `through` crosses a collection, on a model with no `@PrimaryKey`. |
| `MQ3406` | `@Child(through)` whose path is blank, crosses something other than an association, or ends at another type than the child model's root; whose `key` is not the parent root's single `@Id`; whose child model is grouped; or whose parent is rooted at a source, which has no entity to join along. Use `foreignKey`. |
| `MQ3407` | A value child that is not a `List` or `Set` of the element type (an `Optional` or a `Collection` included), a `Map` field over a collection that is not a map or the other way round, or a field over embeddable elements that is not a `List` of their `@ElementModel`. |
| `MQ3408` | `@Child` on a `Map` element collection whose key is an entity or an embeddable, or on a `Map<K, Entity>` association; read the association as `@Child(through = "...") List<...>`. |
| `MQ3409` | A correlated `@Child` names `key`, `foreignKey` or `through`, its model is grouped or lacks a `@PrimaryKey`, or its parent is rooted at a `@SourceModel` or lacks a single plain entity `@Id` (composite, embedded and derived ids are unsupported). |
| `MQ3501` | Insert model: names a generated id, or does not name all of an id that has no generator with `@PrimaryKey`. On a `generateInserts` query model, an assigned id that no written column covers, including one an `@ExcludeFromInserts` field is. |
| `MQ3502` | Insert model: `@Join`, `@FilterColumn`, `@Aggregate`, `@GroupBy`, `@Computed`, `@Child`, `@Selected` or `@Transient` field. |
| `MQ3503` | A type carries more than one of `@QueryModel`, `@UpdateModel` and `@InsertModel`. To read and create one row shape with one model, use [`@QueryModel(generateInserts = true)`](models.md#one-model-for-reading-and-creating). |
| `MQ3504` | Warning: the insert model's root shows the processor no id type, so the generated `insert` and `persist` type their keys as `Object`. |
| `MQ3506` | `@ExcludeFromInserts` on a model without `generateInserts`, on an update or insert model, or on a field `generateInserts` already leaves out. |

`MQ3046` rejects an invalid entity or name, constant collision, partial, extra, repeated, non-id or association-id
pairs, converted anchor, boxed-type mismatch, an anchor not [stored alike](filters.md#columns-stored-alike) with the id or key
attribute it equals, unknown source field, a `source` that names no `@JoinSource` of this
model, duplicate join name, unknown `@Column.entityJoin`, `@FilterColumn.entityJoin` or `@Aggregate.entityJoin`, both or
neither of `field` and `column` on one pair, pairs mixing the two, a `column` with a `source` or a `field` without one,
an anchor over a joined source, a refused chain (an anchor over an entity join declared after it, itself, one anchored
on a source, or an `INNER` join anchored on a `LEFT` one), a to-many or treated path, an expression or a to-one read by
its id, a `when` column that is converted or enum-typed, a value that does not bind or parse as its boxed type, or a
second `when`, to-many path below the entity, nested `@Join`, joined-column `@PrimaryKey`, declaration on
`@SourceModel`, `treat` combined with `entityJoin`, or a nonempty `@Aggregate.entityJoin` combined with `expression`
(including `@BindExpression`), for any function.

For [key joins](source-models.md#joining-on-a-unique-non-id-key), `MQ3046` also covers invalid or mixed key pairs,
missing or multiple validation modes, and either `uniqueness` or `keyValidation` written on an id join.

See [Models and QModels](models.md).

## `MQ4xxx`: configuration

| Code | What went wrong |
|---|---|
| `MQ4001` | `modelquery.vendor` or `modelquery.target-vendors` names an unknown vendor. |
| `MQ4002` | Two vendor profiles are registered for the same vendor with no precedence rule. |
| `MQ4003` | A property value, or its `ModelQueryConfig` setting, is out of range. |
| `MQ4004` | `commitEachChunk()` with no `ChunkTransactions` that serves the write's `EntityManagerFactory`. |
| `MQ4005` | `modelquery.vendor` set with more than one `EntityManagerFactory` and no `ModelQueryConfigurer`. |
| `MQ4006` | A `ModelQueryConfig` bean of your own drops a `VendorProfile`, `WriteAssignment` or `ChunkTransactions` bean, or a set `modelquery.*` property. |
| `MQ4007` | A repository declares `ModelQueryRepository` of an entity other than its domain type. |
| `MQ4008` | A repository factory already defines a custom implementation. |
| `MQ4009` | A bulk insert on a factory whose persistence provider has no insert support, before any statement. `persist` still runs. |
| `MQ4010` | A locked read whose provider cannot render the lock: no lock support, a strength or wait it does not render, or a root entity mapped to more than one table. |
| `MQ4011` | A returning write the factory cannot return rows for, such as any returning write on MySQL. |
| `MQ4012` | A factory is not on one of the declared target vendors; the message names the factory, its vendor, how it was found and the list. |
| `MQ4013` | The [portability check](portability.md) cannot boot your unit offline for a target: no provider support for its vendor, a vendor with no offline boot (Oracle, SQL Server, `OTHER`), or a version that is not numeric. |
| `MQ4014` | Missing provider renderer, source check or custom operator feature support; see below. |
| `MQ4015` | The vendor lacks a source, operator or aggregate feature, an entity join anchored on a joined source lacks `CTE`, or a recursive source exceeds its depth limit. |
| `MQ4016` | Unsafe treat. **Fix** Check [reads][treat-fix] or [RIGHT](filters.md#when-a-right-join-is-refused). |
| `MQ4018` | The profile supports recursion but lacks `RECURSIVE_DERIVED_READ` at this version. |
| `MQ4019` | The profile supports recursion but lacks `CHECKED_TREE_READ` at this version. |
| `MQ4020` | The GraphQL schema does not match the model mapping. |
| `MQ4022` | A multi-table delete risks losing rows to a repeated sub-query. Use `throughEntities()`. |

For `firstPerParent`, `MQ4014` means the source renderer is missing. Add `model-query-hibernate`.
`MQ4015` means the database profile lacks window functions. Both checks precede the parent statement.

For `MQ4014`, `ProviderSupport#sources()` is empty, there is no `ProviderSupport`, or the provider's `SourceRenderer`
returned no duplicate-key check for `tree(...)`. An operator requiring a feature also needs an operator gate and a
provider that serves that feature (`ProviderSupport#operators`), after the vendor check passes. A query that joins a source whose `SourceRenderer` has no `join` hook, an `Agg.avgExact` with no `AggregateRenderer#exactAverage`, and an `Agg.firstBy` with no `AggregateRenderer#firstBy` (or no native `FILTER` form when filtered) are also `MQ4014`, as is an entity-join renderer that does not call `on` exactly once, returns another join than the one it passed to `on` or returns one with no `ON` (the message names the renderer class). All are refused before
any statement; the [portability check](portability.md) reports them per declared target with no database attached.

For `MQ4015`, `VendorProfile#operators` refuses an operator's required feature before the provider check (`MQ4014`), and `VendorProfile#aggregates` does the same for an `Agg.firstBy`: false on MySQL and `OTHER`. A joined source needs the same source features as a source root, so it is `MQ4015` where `CTE` is false (`OTHER`). An entity join anchored on a joined source needs `CTE` too; one anchored on the root's columns needs no vendor fact and renders on `OTHER`.
The message names the feature, vendor, operator and column. For sources it names the unsupported feature or depth:
`maxDepth + 2` must fit `VendorProfile#maxRecursionDepth()` (R-VND-23).

For `MQ4016`, follow the named paths in the message. A treated join can hide rows needed
by another read. Give a correlated to-one read its own join with an unused alias (`next.as(newAlias)`),
even on INNER. Outside JOINED do the same for a further join or an entity expression on a
treated LEFT step. Read an association on the downcast separately from the subtype.
A treated LEFT collection outside JOINED needs a filter requiring a non-null value from
one of its treated types. To keep every element, fetch the collection separately without
treating it. A second join can multiply rows.

A wider treat or untreated read can expose values from other types. Check every mapping of
the physical column for defaults, generators and nonblank column options. Move constraints out of `columnDefinition`
to `@Check`. Keep other types' rows null where the mapping promises that. If defaults could
not be read, restore the Model Query integration or start at the subtype. An unguarded
calculation needs a present subtype row. Even a sibling RIGHT can leave that row missing.
Read the calculation separately from the subtype and match by id.

See [Spring Data and the starter](spring.md) and [Vendor notes](vendors.md).

For a [checked key join](source-models.md#choose-a-validation-mode), `MQ4014` covers a missing statement check
renderer or a provider that cannot attach the check to the query's payload. `MQ4015` means the vendor cannot attach
the check to its payload. Both refusals occur before SQL.

## Logging

model-query logs through `System.Logger`, which reaches SLF4J, Logback or Log4j through their `System.Logger`
bridges, and `java.util.logging` without one (where `DEBUG` is `FINE` and `TRACE` is `FINER`).

| Logger | Level | What it logs |
|---|---|---|
| `com.rey.modelquery.core.ModelQuery` | `DEBUG` | Each query definition `build()` returns: model, entity, selected fields, primary key, filters (kind and column, each value shown as `?`), group-by, order and paging mode. |
| `com.rey.modelquery.jpa.DefaultModelQueryExecutor` | `DEBUG` | Each `list`, `stream`, `page`, `count`, `export`, `update` and `delete` call, with its limit, page or export options; a write also lists how it chose its rows (the number of keys or all rows) and its filters, each value shown as `?`, and how it runs. |
| `com.rey.modelquery.jpa.DefaultModelQueryExecutor` | `TRACE` | Each statement's bind count against the vendor's limit, then its rows read or written and the time it took. |
| `com.rey.modelquery.jpa.DefaultModelQueryExecutor` | `WARNING` | `MQ2214`: an offset page over a treated statement that returns more rows than `total - offset`, logged once per `ModelQuery` (never thrown). |

```
DEBUG com.rey.modelquery.core.ModelQuery - built OrderView over OrderEntity: select [id, status, total], primaryKey [id], where [EQ(OrderView.status, ?), GT(OrderView.total, ?)], orderBy [total DESC NULLS LAST], paging keyset
DEBUG com.rey.modelquery.jpa.DefaultModelQueryExecutor - page OrderView: offset 100 size 50, NO_COUNT
DEBUG com.rey.modelquery.jpa.DefaultModelQueryExecutor - update OrderEntity (where [EQ(OrderView.status, ?)]): direct
TRACE com.rey.modelquery.jpa.DefaultModelQueryExecutor - OrderView: statement binds 3 of 65535
TRACE com.rey.modelquery.jpa.DefaultModelQueryExecutor - OrderView: 51 rows in 12 ms
```

Filter values (the build log shows each as `?`), bind values and keyset cursors are never logged, since they often hold personal data, and neither is
the statement text. Turn on your provider's SQL and bind logging for those, for example Hibernate's `org.hibernate.SQL`
and `org.hibernate.orm.jdbc.bind`. With Spring Boot:

```properties
logging.level.com.rey.modelquery=DEBUG
logging.level.com.rey.modelquery.jpa.DefaultModelQueryExecutor=TRACE
```

This works with `spring-boot-starter-logging`, Spring Boot's default: its `jul-to-slf4j` bridge carries the records to
Logback, and Spring Boot keeps the `java.util.logging` levels in step with Logback's, at startup and on every later
change, such as a Spring Cloud refresh or the `loggers` endpoint. Through that bridge, a `TRACE` line prints as
`DEBUG`.

If you exclude `spring-boot-starter-logging` and add Logback yourself, nothing carries the records to it, and anything
below `INFO` is dropped. Add `org.slf4j:slf4j-jdk-platform-logging`, which Spring Boot manages: it sends `System.Logger`
straight to SLF4J, keeps `TRACE` as `TRACE`, and follows level changes, since SLF4J reads them from Logback each time.

!!! warning "MockServer and `java.util.logging` reset"
    MockServer 5.x resets the `java.util.logging` (JUL) configuration on startup, which detaches handlers and resets
    log levels. Set the `java.util.logging.config.file` system property before MockServer starts, or route
    `System.Logger` directly through SLF4J with `org.slf4j:slf4j-jdk-platform-logging`.

## Reporting a problem

If you meet a failure without a code, that is a bug: please report it with the stack trace and the model involved.

[treat-fix]: inheritance-roots.md#when-a-treated-column-is-refused
