# 90 — Codes, Exceptions and Glossary

**Covers:** every `MQnnnn` code, which exception carries it, and the vocabulary the spec and the code both use.
**Read when:** adding a failure, or naming a type.
**Owns:** the code registry. A code's meaning is fixed once released (INV-10).

---

## 1. Code ranges

| Range | Phase | Raised by |
|---|---|---|
| `MQ1xxx` | Query definition — when `build()` or the first resolution runs | `ModelQueryDefinitionException` |
| `MQ2xxx` | Execution, paging and export | `ModelQueryExecutionException` |
| `MQ3xxx` | Annotation processing | javac `ERROR`. `MQ3032` also applies at runtime (see §4). |
| `MQ4xxx` | Configuration and vendor resolution | `ModelQueryConfigurationException` |

**R-ERR-01** Every exception the library throws carries a code, the model's simple name where one applies, and the
column or property name. A bare `IllegalArgumentException` from library code is a bug.

**R-ERR-02** A code is added here before the code that raises it (`delivery/61` R-REL-15).

**R-ERR-05** The three exceptions above extend the abstract `ModelQueryException extends RuntimeException`, which
holds `MqCode code()`, so a caller catches every library failure in one clause and reads its code; the one exception
is R-ERR-04's `OptimisticLockException`. Its constructors are protected; no other direct subclass is planned (D-106).
*Amended at the M9 gate:* sealed over its three subclasses, which are `non-sealed`, so a foreign exception cannot
carry an `MqCode`; sealing after 1.0 would break subclasses.

**R-ERR-06** *(D-430, D-438)* A library exception tells the reader three things.

1. Identify what was refused. Name the model where applicable, the user's path, column or alias and
   the declared setting. Never include a filter value or other data (CC-ERR-02).
2. Explain the consequence for the result, for example that rows without a target would be lost.
   Avoid implementation classes and fields, rule ids and internal terms such as “correlated” or “route”.
3. Give a concrete change using the reader's names. If none works, say so and point to an alternative.

A write refusal rests on a known fact. A check may replace an inevitable failure with a coded error.
For a write the provider would run, apply R-WRT-56 and give a simple rewrite that a test runs.
A missing mapping answer alone is no reason to refuse.

A new code or a new reason for an existing code ships with its glossary row, a cause and fix in
`diagnostics.md` and Javadoc at the method that leads to it. For a plausible query that fails, link
the guide row to an example with the failing query, reason, rewrite and expected rows. When a formerly
accepted query can fail, explain how to recognise it and migrate in the changelog. If even a previously
correct query can fail, identify that shape in both the decision and the guide. Apply the same wording
to processor messages where javac allows, keeping `processor/32`'s locations and severities.
R-QA-20 covers the checks.

**R-ERR-07** *(D-435, D-440)* For an abstract target, `MQ1805` names the target and explains that the mapping cannot
create an instance of it. Recommend inserting a concrete subclass written through one table or using
`persist(...)` on the concrete subclass. For `doUpdate`, recommend updating the concrete subclass,
then inserting or persisting it if no row changed. This advice takes precedence over every other fact, the table
count included, since `persist(...)` of the abstract target fails.

For a concrete target written through several tables, `MQ1805` names the target and
mapping and explains that a bulk insert can report success while losing named values. Recommend
`persist(...)`. Name both table mappings if the provider cannot distinguish a secondary table from a join table.

For an insert the provider reports would lose a column, `MQ1805` names the target and the first such
attribute and says that only the id is stored. Recommend `persist(...)`, or inserting the concrete leaf when that is
the intended entity. For a conflict assignment it would skip, `MQ1804` names the attribute and offers both
adding the column to the insert, saying that this changes what a new row stores, and updating first and
inserting if no row changed.

| Id | Acceptance criterion |
|---|---|
| AC-ERR-02 | Each reason for `MQ1108` and `MQ1325` has an exact code and full message test. The rewrites in the guide return the stated rows against native SQL (R-ERR-06). |
| AC-ERR-03 | Both `MQ1326` reasons and the new `MQ4016` reason give exact messages and tested fixes (R-ERR-06). |
| AC-ERR-04 | Diagnose an unsafe treated column or missing subtype table before SQL (R-ERR-06). |
| AC-ERR-05 | Name the affected paths, row loss or value risk and tested rewrite for shared uses (D-432). |
| AC-ERR-06 | Assert the exact `MQ1805` text per mapping and check the rewrites against native SQL (R-ERR-07). |
| AC-ERR-07 | Name the missing key attributes without values and run both rewrites (R-ERR-06, D-436). |

## 2. `MQ1xxx` — query definition

The sub-ranges are `MQ10xx` columns and joins, `MQ11xx` definitions, `MQ12xx` the query builder, `MQ13xx` filters, `MQ14xx`
aggregates, `MQ15xx` expressions (D-115), `MQ16xx` bulk writes, `MQ17xx` fetch plans, `MQ18xx` inserts (D-116) and
`MQ19xx` query sources (D-143), `MQ1901`–`MQ1912`.

| Code | Meaning | Owner |
|---|---|---|
| `MQ1001` | A column's declared type does not match the entity attribute, or two columns that are compared, matched in a set or against a sub-select, or paired by a field-form `op`, do not store their values alike (R-COL-14), or an operator's `requiringAttribute` type is not the column's attribute type, or a `FilterOperator<C, C>` with a `prepare` on a converted column whose attribute type is not `C`, or a write of a to-one by a type that is not its target's id type, nor inside an embeddable its entity's, or an insert's write of one by an `@EmbeddedId` whose attributes the provider does not report, or a bulk update's or an insert's `setExpression` on one whose id it reports as a type variable's bound (on first execution, D-422); takes priority over `MQ1514` on a converted operand | `api/10` R-COL-08, R-COL-14, `api/12` R-FLT-15, R-FLT-19, R-FLT-20, R-FLT-21, R-FLT-29, D-373 |
| `MQ1002` | An attribute named by a column or join does not exist on its entity; the provider's exception is the cause. A `doUpdate` assigning a path below a to-one that the provider reports misses its foreign key slot, or a value that is not its entity to a to-one past another one that takes a join (D-439), or one below an embeddable of a type variable that no superclass settles, or any write assigning a column through a collection (`lines.sku`) or one that the root does not declare, before any statement (on first execution) | `api/10` R-COL-01, R-COL-08, `api/14` R-WRT-14, R-WRT-34, D-422, D-423 |
| `MQ1003` | A column or table sits on a root entity the query is not rooted at; a subtype root points to `ROOT.treat(<Subtype>.class)`; also a column over an entity join the query does not bind, and a named source or entity-join column under a join plan (R-FCH-07, AC-FCH-05) | `api/10` R-COL-01, `api/17` R-SRC-23, `api/15` R-FCH-07 |
| `MQ1004` | A write reads a to-one by its id in a clause it renders (the `where`, the set clause, an upsert's `doUpdate(...).where(...)`) where the provider does not answer that the foreign key is a local column referencing the target's primary key, so the statement would join it; the message says "the provider reports that it is not" or "the provider cannot tell"; or a write filters on a to-one, by its id or its entity, inside an `exists` too, whose target the provider always joins (D-423); or a bulk update assigns a to-one whose target the provider always joins (`@SoftDelete`, on 7.x `@SQLRestriction`), which `throughEntities()` writes only for a writable, separate key; before any statement. A bulk update value also fails if it cannot safely supply the whole local foreign key, or if the provider would write a composite key into one member of a document (R-WRT-57). SQL struct members count like ordinary columns for values (R-WRT-14). A bulk update value lacks an attribute the key references, even inside an embedded value. A bulk value by id can also fail when the provider reports a join to read an id part without a mapping. | `api/10` R-COL-29, `api/14` R-WRT-14, D-422, D-434, R-WRT-55, D-436, D-438, D-440 |
| `MQ1101` | Two `TableField`s share a join key but carry different `on(...)` conditions | `api/10` R-COL-04 |
| `MQ1102` | `on(...)` used without `as(...)` | `api/10` R-COL-04 |
| `MQ1103` | Two `Agg.of` fields share a name with different expressions | `api/13` R-AGG-02 |
| `MQ1104` | `as(...)` or `on(...)` on a root `TableField`, which is not a join; `presentBy(...)` on a root other than a joined-entity root (the query's root, a source root, a joined source's root, a treated root) | `api/10` R-COL-03, R-COL-04 |
| `MQ1105` | `FieldIndex.only` misses a key or empties a set. Lists all three name groups | `api/10` R-COL-24 |
| `MQ1106` | `treat` misused: an improper root subtype at definition or join subtype at first resolution; treating a treat or source root; `as`/`on` on a treated join; treating the root of an entity join, directly or by moving a treated node onto it; an unmapped subtype or a sibling target; `typeOf`/`ofType` over a source root; an `ofType`/`notOfType` type the metamodel doesn't map as an entity or outside the node's hierarchy, before any statement and at first resolution | `api/10` R-COL-34, R-COL-36, `api/12` R-FLT-28, D-154, D-158, D-379, D-399 |
| `MQ1107` | A nested model's join mapped wrongly or not at all under a `@Join`: a `JoinScope` pair of another entity, source or kind, mapped twice, not registered `within` the field's own table (an equal-keyed copy without its `presentBy` key included), or whose pairs or `when` term are not the nested join's re-rooted under it; `EntityJoin`/`SourceJoin.within` on a join already registered or whose anchors are not at or below the field; `EntityJoin.when` on a join registered `within` a field, whose column is not at or below it; a scoped row asked for a column on a joined root its scope does not map, never read as the scope's own column | `api/10` §5, R-COL-15, R-COL-41, D-214, D-216 |
| `MQ1108` | An embeddable has no table for `on(...)`, so the condition would disappear. [Move it to the filter](../../site/docs/filters.md#custom-predicates-in-exists). | `api/10` R-COL-04, D-429 |
| `MQ1201` | `keyset()` or `primaryKeyFirst(...)` without a primary key | `api/11` R-QRY-03 |
| `MQ1202` | `build()` without `select` or `fetch` | `api/11` R-QRY-02 |
| `MQ1203` | `ModelQuery.builder`, `ModelUpdate.builder` or `ModelDelete.builder` given a join instead of a root `TableField`, a source root to `ModelQuery.builder(root, mapper)` or `ModelUpdate.builder`/`ModelDelete.builder`, an entity root or a join to `ModelQuery.builder(root, mapper, source)`, or `InsertColumns.of`/`ModelInsert.select` a source root | `api/11` R-QRY-02, `api/14` R-WRT-12, `api/17` R-SRC-10 |
| `MQ1204` | `PrimaryKeyFirst.whenOffsetAbove` with a negative offset | `api/11` R-QRY-03 |
| `MQ1205` | A `QueryCustomizer` changed the `ORDER BY` or `GROUP BY` of a phase, added `distinct`/`having` to a locked query, or dropped a recursive/tree source check column from the selection | `api/11` R-QRY-11 |
| `MQ1206` | A primary-key column of array type | `api/11` R-QRY-12 |
| `MQ1207` | `keyset()` with a `Float` or `Double` order or primary-key column | `api/11` R-QRY-13 |
| `MQ1208` | `keyset()` with an expression order key, `Expr.typeOf` included, whose cursor and fingerprint are defined over attribute values | `api/11` R-QRY-16, `api/10` R-COL-36 |
| `MQ1209` | A lock on a grouped query, which has no row to lock | `api/11` R-QRY-17 |
| `MQ1301` | A value-form filter received `null` (not `notDistinctFrom` or `distinctFrom`, R-FLT-29), or `add(label, …)` a null or blank label, or a `FilterOperator` a null or blank name | `api/12` §1, R-FLT-20 |
| `MQ1302` | A column or nested `exists(...)` path inside `exists(...)` is not on or below the given path | `api/12` R-FLT-11 |
| `MQ1303` | A `Filters` or `Having` used after its operator returned, or while a nested operator runs | `api/12` §1, D-23 |
| `MQ1304` | `exists(...)` given a root instead of a join path | `api/12` R-FLT-11 |
| `MQ1305` | A `Filters.add` predicate returned `null` | `api/12` §1, D-24 |
| `MQ1306` | One `in` or `notIn` filter has more values than `maxBindParameters()` | `api/12` R-FLT-09 |
| `MQ1307` | A statement binds more values than `maxBindParameters()` together, though no one `in` or `notIn` filter does; a keyset statement (page, export page, key-first round) is refused up front when its own binds plus the worst cursor, k(k+1)/2 for k keyset keys, would pass it: `<label>: a keyset statement binds <own> values of its own, and the keyset cursor's values can add up to <worst> more, over the <max> bind parameters one statement takes; narrow the query's own filters by at least <n> or use fewer keyset columns` | `api/12` R-FLT-09, D-80, D-82 |
| `MQ1308` | A value cannot be converted to its column's attribute type: a value filter or a write converts it through `ColumnField.toAttribute` and the converter throws `IllegalArgumentException`, for example `InstantTimestampConverter` with an `Instant` beyond `Timestamp`'s range; `persist` setting a primitive attribute to `null` | `api/10` R-COL-14, D-84 |
| `MQ1309` | `exists` or `notExists` over a sub-select, or a correlated child (`@Child(correlated = true)`), whose correlation lifts no outer column; the child's at the plan build | `api/12` R-FLT-17, D-112, `api/15` R-FCH-25 |
| `MQ1310` | An `Outer.column` resolved outside the correlation it was made in, lifted through two sub-select levels, or given another table by `withTable` | `api/12` R-FLT-17 |
| `MQ1311` | Lifted path starts at another root, or is an entity join's own column, at definition; crosses a to-many join at first resolution | `api/12` R-FLT-17, R-FLT-27 |
| `MQ1312` | `in` or `notIn` over a sub-select with an embeddable-valued column on either side; checked at first resolution | `api/12` R-FLT-16 |
| `MQ1313` | An operator's renderer returned `null` or threw a `RuntimeException`, or its `prepare` did; the message names the operator and the column, and a thrown exception is the cause. The renderer's at build time, before any statement; `prepare`'s when the filter is added. A `ModelQueryException` thrown from either is rethrown unwrapped, keeping its own code | `api/12` R-FLT-20, D-168 |
| `MQ1314` | Correlated group key or grouped selection/order lifting non-keys; at definition | `api/10` R-COL-33 |
| `MQ1315` | A `fullTextMatch` configuration that is null, blank or not a plain, optionally schema-qualified SQL identifier (`english`, `public.my_config`), when the factory is called: ASCII letters, digits and `_`, not starting with a digit, optionally one schema qualifier; quoted, `$` and non-ASCII names are refused. The message names the configuration | `api/12` AC-FLT-32, `vendor/40` R-VND-23, D-173 |
| `MQ1316` | Wrapped and direct filters require the statement's own entity root. Wrapped filters also require a supported render site. | `integration/50` R-SPR-20, R-SPR-22, `api/12` R-FLT-32, D-322 |
| `MQ1317` | A wrapped filter fetched an association in its sub-query. | `integration/50` R-SPR-20, `api/12` R-FLT-32, D-322 |
| `MQ1318` | Unknown or excluded request filter name. | `api/12` R-FLT-30, R-FLT-31, D-321 |
| `MQ1319` | Malformed request filter key or value. | `api/12` R-FLT-30, R-FLT-31, D-321 |
| `MQ1320` | Request value cannot convert to the attribute type, or is a `BigDecimal` or `BigInteger` over 1,000 digits or a scale beyond ±1,000 (also a text over 2,100 characters for such a column). | `api/12` R-FLT-30, R-FLT-31, D-321, D-380 |
| `MQ1321` | Request operator incompatible with the column type. | `api/12` R-FLT-30, R-FLT-31, D-321 |
| `MQ1322` | Invalid GraphQL connection arguments. | `integration/51` R-GQL-04, D-331 |
| `MQ1323` | GraphQL selection cannot be mapped. | `integration/51` R-GQL-02, D-329 |
| `MQ1324` | A filter on a binder's allow-list has a reserved name (`page`, `size`, `sort` or the `reserving` keys); raised by `bind` on every call. An application error, not a request error. | `api/12` R-FLT-30, D-374 |
| `MQ1325` | A join in `exists` could lose or repeat rows or test another link. Declare the path and [test the element or link directly](../../site/docs/filters.md#custom-predicates-in-exists). | `api/12` R-FLT-11, D-429 |
| `MQ1326` | Two reads of a RIGHT step disagree or a collection test risks lost rows. | R-FLT-27, R-EXE-16, D-431 |
| `MQ1401` | A selected non-aggregate column or expression does not fit the group-by | `api/13` R-AGG-08, R-AGG-14 |
| `MQ1402` | Keyset paging or primary-key-first on a grouped query | `api/13` R-AGG-10 |
| `MQ1403` | `Agg.sum` or `Agg.sumAsLong` over a column whose SQL sum type differs from the declared result type | `api/13` R-AGG-03 |
| `MQ1404` | An aggregate passed to `groupBy`, which takes columns only | `api/13` R-AGG-05 |
| `MQ1405` | An `Agg.of` expression returned `null`, or an expression whose Java type is not the declared type | `api/13` R-AGG-02 |
| `MQ1406` | An `orderBy` key that does not fit the grouping: a non-group-key column or an expression that does not fit on a grouped query, or an aggregate on an ungrouped one | `api/13` R-AGG-08, R-AGG-14 |
| `MQ1407` | `having(...)` on an ungrouped query, one with neither a `groupBy` nor a selected aggregate | `api/13` R-AGG-07 |
| `MQ1408` | `sum`, `sumAsLong` or `avg` over a column that has a `ColumnConverter`; `min`, `max` and `countDistinct` over a column with a converter that is not ordered do not compile (D-93); `Agg.round` over a `min` or `max` of a converted column, and `avgExact` over one | `api/13` R-AGG-04 |
| `MQ1409` | A grouped query selects a column under a `presentBy` join whose key columns are not all group keys | `api/13` R-AGG-09 |
| `MQ1410` | A runtime `groupBy` or group key over a whole-entity to-one column (the D-124 form); the id form is allowed; before any statement | `api/13` R-AGG-15 |
| `MQ1411` | `Agg.avgExact` over a `Double`, `Float` or other input with no exact rendering; `Agg.round` or `Expr.round` with a scale below 0 or above 30; when the factory is called | `api/13` R-AGG-18, `api/10` R-COL-37 |
| `MQ1412` | `AggregateField#filter` on a rounded aggregate (`Agg.round`), an `Agg.of` field, on an already filtered field, with a condition that leaves no filter or reads a correlated value, or a filtered `count(table)` over an embedded or composite id with no usable first id attribute, or (at build) one whose condition adds a to-many join; an `Agg.firstBy` whose order key is an aggregate or window field, or (at build) whose value or order key is read through a to-many join, or that reads the rows of a non-unique source or of a root that is neither an entity nor a source | `api/13` R-AGG-16, R-AGG-17 |
| `MQ1501` | An expression reads a column with a `ColumnConverter`, which the database computes over without applying the converter | `api/10` R-COL-17 |
| `MQ1502` | An expression is given a null value, or a value of a type it cannot bind (`Optional`, arrays, `Collection`, `Map`, `Date`, `Calendar`, enums, entities); or an operator's value that can't be bound, naming the operator and the column: an `Optional`, a `Collection` or a `Map` always, when the filter is added, and with no `OperandBinder` anything but a `String`, a `java.lang` or `java.math` number or a `java.time` value (so also a `Boolean`, a `UUID` and an array), and in the `<C, V>` form, which the binder never types, or over a column expression the binder declines (`OperandBinder#typesBy`), the same with one; or an `OperandBinder` that can't type the parameter by the column (it throws, or returns `null`) or returns a parameter the statement already binds; or, under inline value handling (`ProviderSupport#inlinesValues`), a filter value the same rule can't bind, naming the filter and the column, for a value given at call time input the installation can't bind rather than a bad definition; at build time before any statement | `api/10` R-COL-18, R-COL-26, `api/12` R-FLT-08, R-FLT-21, `vendor/40` R-VND-24, R-VND-28, D-169, D-177 |
| `MQ1503` | `dividedBy` over two integral operands, which truncates on PostgreSQL and H2 and not on MySQL | `api/10` R-COL-17 |
| `MQ1504` | A CASE condition has no filter left, so it would always match | `api/10` R-COL-17 |
| `MQ1505` | CASE condition uses add, exists, a sub-select, a correlated value or an `op` | `api/10` R-COL-17, `api/12` R-FLT-20 |
| `MQ1506` | `function(name, …)` with a name that is not a plain SQL identifier, or is a built-in aggregate | `api/10` R-COL-17 |
| `MQ1507` | An expression's declared type is not the type the provider resolves; checked at first resolution | `api/10` R-COL-17 |
| `MQ1508` | A column-typed `Expr.constant` cannot be rendered as a literal: the value after its column's converter and the attribute's JPA mapping is not a `String`, `Number` or `Boolean`, the witness is not a basic attribute of a root table's entity (a joined column is none), the provider has no constant renderer, or the constant is used other than as a comparison or `in`/`notIn` operand (a model column, projection, order or group key); the message names which cause applies; for an arbiter predicate's value, on first execution before any statement (D-132). Rendering `LAG` or `LEAD` with a fallback also fails if the provider converts the argument or fallback. | `api/10` R-COL-27, `vendor/40` R-VND-16, `api/17` R-SRC-04 |
| `MQ1509` | `Expr.nextval` with a name that is not a plain, optionally schema-qualified SQL identifier (at definition); used in a filter (a CASE condition included), a `having`, an order or a group key, a `distinct()` query selecting it, at any depth of an expression, on a vendor whose profile's `sequences()` is false, or without a provider sequence renderer (at first resolution, before any statement; on a write, before the flush, a chunk's key select or any statement) | `api/10` R-COL-28, `api/14` R-WRT-53, `vendor/40` R-VND-18 |
| `MQ1510` | Aggregate over a correlated value; use `@Computed` | `api/10` R-COL-33 |
| `MQ1511` | Correlated count/sum/first crosses to-many; use `Filters.exists(path, inner)` | `api/10` R-COL-33 |
| `MQ1512` | A query reads a `QueryParam` it doesn't bind (at `build()`, naming the param and where it is read); a bulk update, delete or insert reads a `QueryParam` in its `where` or conflict update's `where` (at the write's build); a fetch plan's child model reads one that neither it nor the child's key groups bind (at the plan build); a query with key groups reads one that neither `bind` nor the groups bind (at `build()`); an engine-built statement renders a param that no binding it carries covers | `api/10` R-COL-40, D-198, `api/15` R-FCH-18, `engine/20` R-EXE-18 |
| `MQ1513` | Two distinct params read in one scope share a name, even if both are bound (checked before unbound reads) | `api/10` R-COL-40 |
| `MQ1514` | A bare param's boxed type differs from its tied attribute type at the factory call | `api/10` R-COL-40 |
| `MQ1601` | A bulk write chose its rows with `where(...)` and no predicate is left, or a conflict arbiter's `where(...)` left none | `api/14` R-WRT-12, R-WRT-52 |
| `MQ1602` | A column is assigned twice in one update (at `build()`), or two that share a column are: a to-one and its target's id or a component of it, or an embeddable and its attribute (on first execution, before any statement) | `api/14` R-WRT-13, D-389, D-420 |
| `MQ1603` | `set(column, null)`; NULL must be written with `setNull` | `api/14` R-WRT-06 |
| `MQ1604` | An assigned column is not on the update's root (a self-referencing join) | `api/14` R-WRT-06 |
| `MQ1605` | A primary-key or `@Version` column is assigned; checked at `build()` for the definition's key, else on first execution | `api/14` R-WRT-13 |
| `MQ1606` | `expectVersion` on a root with no `@Version` or with a value of the wrong type, or a `@Version` of a type a bulk update cannot increment unless `keepVersion` (on first execution), or `expectVersion` with `keepVersion` and nothing to write (at `build()`) | `api/14` R-WRT-16, R-WRT-07, D-60, D-61 |
| `MQ1607` | `Changes.from(...)` names a column that is not writable | `api/14` R-WRT-04 |
| `MQ1608` | A bulk write's `@PrimaryKey` is not the root entity's id; checked on first execution, before the flush | `api/14` R-WRT-08, D-61 |
| `MQ1609` | `setExpression` on a column with a converter, in either form (a `CriteriaBuilder` function or an `ExpressionField`), on an update, a conflict update or an insert; at `build()`; or on a to-one whose foreign key has several columns, on an insert (on first execution); or a bulk expression assigning a to-one or `@Any` where the provider reports that it does not write the whole key, or a reported key of several columns without a whole entity copy into an entity column referencing the primary key (a source path must read a local id under R-WRT-57), or one with no foreign key column of its own (a `doUpdate` is `MQ1804`) | `api/14` R-WRT-14, R-WRT-51, R-WRT-53, R-WRT-57, D-422, D-440 |
| `MQ1610` | An update `throughEntities()` combined with `keepVersion()`, `expectVersion(v)` or any `setExpression`, the `ExpressionField` form included, whatever the call order; at `build()` | `api/14` R-WRT-41, R-WRT-46, R-WRT-53, D-118 |
| `MQ1611` | A write assignment whose path is unknown, an id, a `@Version`, a collection, a to-one or a whole embeddable, two assignments of overlapping kinds for one root and path, or an assignment naming a strict subclass of the root; on the first write per root per factory, before any statement | `api/14` R-WRT-49, D-118, D-119 |
| `MQ1612` | A write assignment whose type the attribute cannot take after boxing, a declared `java.util.Date` fitting an attribute the provider reports by its `java.sql` type (on the first write per root per factory), or whose supplier returns `null` or a value of the wrong type (at execution); before any statement | `api/14` R-WRT-49, D-118, D-389 |
| `MQ1613` | A write's `setExpression(column, ExpressionField)` whose expression reads a column or binds a parameter, or is a `Correlated.*` value (at the call); or an insert-values with one where `InsertSupport.computedValuesRendered` is false (on each execution, before the flush, D-132; the default of the six-argument `insertValues` throws it instead of building the statement) | `api/14` R-WRT-53, `vendor/40` R-VND-14, D-130, D-132 |
| `MQ1701` | A join plan whose join ends up with no selected column | `api/15` R-FCH-07 |
| `MQ1702` | A column a fetch plan needs (a child's key, an enricher's column) is read through a to-many join; checked on first execution (`count` logs a `WARNING` instead) | `api/15` R-FCH-02 |
| `MQ1703` | A fetch plan names the same child or join twice, or `loaded` or the child overload of `orEmpty` is called through an unnamed join shared by properties with different load marks | `api/15` R-FCH-01, `api/10` R-COL-22 |
| `MQ1704` | A fetch plan with a child, at any join depth, on a grouped query | `api/15` R-FCH-10 |
| `MQ1705` | A join plan selects an `AggregateField` or an expression, which cannot be re-rooted under the join | `api/15` R-FCH-07 |
| `MQ1706` | `Enricher.byKeys(…).reading(…)` with no `key(…)` | `api/15` R-FCH-15, D-114 |
| `MQ1707` | `Enricher.Keys.batchSize(n)` with `n` below 1 | `api/15` R-FCH-15 |
| `MQ1708` | A key-group definition that doesn't match its child or query: a key type unequal to the matched key's attribute type (for a query, its primary key's type, or no primary key), a param the groups bind that nothing reads or that the model's or query's own `bind` also binds, `verifyMissing` with no `bind` or on a to-many child (a `List` `through` child and every value child included), or a group param read as the child or query doesn't allow (on a to-many child anything but a lower bound or `EQ`; under a catch-all, `groupWhen` or `verifyMissing`, anything but a `GT`/`GTE`/`LT`/`LTE` compare against a column, one direction per param); at the plan build for a child, at `ModelQuery.Builder#build()` for a query. Also `verifyMissing(all)` unequal to `groupWhen`'s `all`, at the `KeyGroups` terminal call | `api/15` R-FCH-18, `engine/20` R-EXE-18, D-206, D-208, D-209, D-211, D-247 |
| `MQ1711` | A correlated child that doesn't fit its correlation, at the plan build, before the parent's statement (D-138): a lift whose path isn't the parent root or its plain to-one associations (an entity join, a source join or a treated node); a lift the correlation made read in the child's own `where`, order, selection, join filters or nested children (`MQ1310` stays for a lift read outside any correlation); no bound written; key groups; a correlation that reads a `QueryParam`, its sub-selects included; a child query that is grouped or has no primary key (D-288). A lift crossing a join whose bound `joinFilter` reads a `QueryParam` is refused at the parent query's `build()`, still before its statement (D-198). A lift through an embedded step, and one read in the child's customizer, are found as `MQ1311` is, when the child is built from the provider's mapping, still before the parent's statement | `api/15` R-FCH-25 |
| `MQ1713` | A value, map or element child's statement joins a collection besides its element collection, which would repeat its values; or an element child's `isElement()` disagrees with its join (D-259), or a `MapChildField`'s `isElementModel()` and `elementQuery()` disagree (D-261) (a hand-written `ValueChildField` whose owner path crosses a collection); at the plan build, before the parent's statement | `api/15` R-FCH-19, R-FCH-20, R-FCH-21, D-247, D-259, D-261 |
| `MQ1714` | A map child's non-empty filter needs an `@ElementModel` value; the map has basic values. At the plan build, before any statement | `api/15` R-FCH-20, D-263 |
| `MQ1715` | Unsafe `firstPerParent` before SQL, including a parent key that is not an integer type, `Boolean` or `UUID`, and, across a collection, an order whose separate null test `DISTINCT` can reject | `api/15` R-FCH-27, D-343, D-347, D-376, D-396 |
| `MQ1716` | Selected `firstPerParent` exceeds the application `maxPerParent` | `api/15` R-FCH-28, D-349 |
| `MQ1801` | An insert column not mapped, mapped twice, or not in the model's `InsertColumns`; a `map` whose columns do not store their values alike (at `build()`, R-COL-14) or have different entity attribute types, or are to-ones by entity, or embeddables that hold a to-one, an `@EmbeddedId` and a to-one by that id included, whose reference check fails because of a join to read an id, an unconditional join to the target or one inside its key, different references or conflicting column names (R-WRT-27), or whose source is one the provider joins the target of to read, as with `@NotFound` (on first execution); a to-one written by an id its foreign key does not hold, or an insert-select `set` of one by its entity (on first execution, D-422); a to-one past another to-one given a value that is no entity of it, or its entity in an insert-select (on first execution, D-439); a `set` on a column the model has, a column set twice, or a column added or set that is not on the written root; `lockKeys()` on insert-values (at `build()`); `insertReturningKeys` on a definition with `commitEachChunk()` (at that call, before the flush). An insert value also fails if it cannot safely supply the whole local foreign key. SQL struct members count like ordinary columns for values (R-WRT-14). An insert row or constant (including insert-select) lacks a referenced attribute, even inside an id. A rendered insert path through a to-one misses its intended key column (D-439). A split id assignment can conflict with a reported alternate key even with no path answers. | `api/14` R-WRT-25, R-WRT-27, R-WRT-29, R-WRT-30, R-WRT-32, R-WRT-33, D-117, D-434, R-WRT-55, D-436, D-438 |
| `MQ1802` | An insert model naming a generated id, lacking an id that has no generator, or writing part of a composite id, or a `setExpression` writing an insert's id (R-WRT-53), also under `persist`, which checks a generated id only where the provider reports the generator (on first execution); a row with a `null` assigned id (at `build()` or `ModelPersist.of`) | `api/14` R-WRT-26, R-WRT-30, R-WRT-53, D-117 |
| `MQ1803` | A `null` insert row, at `build()` or `ModelPersist.of` | `api/14` R-WRT-30, D-117 |
| `MQ1804` | Conflict columns that are not the root's id, natural id or a declared unique constraint, a `doUpdate` assigning an id or `@Version` attribute, one column by two names (a to-one and its target's id or a component of it, or the attribute its foreign key references, or an embeddable and its attribute), or a key column's by another name, or a to-one by its target's id where the foreign key does not hold that id (`referencedColumnName` of another column, `@NotFound`, a `@SoftDelete` target, on Hibernate 7.x only an `@SQLRestriction` target, the inverse side), or one as an entity whose target the provider always joins (`@SoftDelete`, on 7.x `@SQLRestriction`), or `setFromRow` of a to-one whose foreign key has several columns where they do not hold the target's id, or under a `where` of one inside an embeddable by its entity where the foreign key does not (D-423), or a to-one below an embeddable of a type variable by another type than its entity (D-423), a conflict target the vendor does not honour without `anyUniqueKey()`, an `onConstraint` or an arbiter predicate where the profile's `conflictOnConstraint()` or `conflictArbiterPredicate()` is false, or `doNothing` the provider does not render for the dialect (on first execution); a `doUpdate` `where` reading two or more assigned columns without `conflictUpdateWhereOnAssignedColumns(true)`, or where the profile's `conflictWhereSeesEarlierAssignments()` (on execution); an `Expr.value` or a value-form `op` in a `doUpdate` `where`, naming the operator for an `op` (on first execution); a conflict column named twice or not in `InsertColumns`, a `doUpdate` assigning a key column, a column twice or a column not on the root, a `setFromRow` column not in `InsertColumns`, a `doUpdate` `where` with a joined column, `exists` or a sub-select, a blank `onConstraint` name, or an arbiter predicate holding anything but a plain comparison of root columns — an `Expr.value`, an expression, `exists`, a sub-select, an `op` in any form (naming the operator), or an empty `in`, `notIn` or `or` (at `build()`); a conflict `setExpression` in an update's `Changes` (at `set(changes)`), or a conflict update assigning a to-one or `@Any` as one expression where the provider reports that it does not write the whole key, or a multi-column to-one expression outside the root embedded-id path (R-WRT-57). A `doUpdate` assigning a column missing from the insert, which the provider would skip without an error (R-WRT-54). A conflict update value also fails if it cannot safely supply the whole local foreign key, or if the provider would write a composite key into one member of a document (R-WRT-57). SQL struct members count like ordinary columns for values (R-WRT-14). A conflict value lacks an attribute the key references, even on a conflict miss. An entity part of a local key misses its intended column on conflict, or a to-one past another to-one is given a value that is no entity of it (D-439). A split id assignment can conflict with a reported alternate key even with no path answers. | `api/14` R-WRT-34, R-WRT-36, R-WRT-51, R-WRT-52, `api/12` R-FLT-20, D-116, D-117, D-434, R-WRT-55, D-436, D-438, D-440 |
| `MQ1805` | Unsupported insert generator or mapping (details below) | `api/14` R-WRT-26, R-WRT-39, R-WRT-54 |
| `MQ1806` | A `chunked` insert-select whose source and target overlap, or whose source or target has an empty `tablesOf`, or whose source joins through a link or collection table (a many-to-many, an element collection, a join-table one-to-many); on first execution, before the flush | `api/14` R-WRT-28, D-117 |
| `MQ1807` | Keys requested for an `IDENTITY` or assigned id, or a key type `K` that is not the boxed id type the provider reports (as an `orm.xml` mapping can make it; `Object` passes, and nothing is compared where the metamodel reports no id type); on first execution | `api/14` R-WRT-33, R-WRT-39, §10.1, D-117 |
| `MQ1808` | Two rows of one insert-values call with a conflict clause share a conflict-key tuple, compared after conversion and without a `BigDecimal`'s scale; at `build()` | `api/14` R-WRT-37, D-117, D-389, D-420 |
| `MQ1809` | A `persist(persist, returning)`, `updateReturning`, `deleteReturning` or `insertReturning` query with `where`, `having`, `groupBy`, a fetch plan, `customize`, `orderBy`, `keyset`, `primaryKeyFirst`, a lock or a `joinSource(...)`, or a selected column it cannot fill from the flushed entity (a join beyond a to-one id, a join with `on(...)`, an expression, an aggregate); for a returning write also a selected column on a table other than the written one (a secondary table's, a joined supertable's, or a to-one id whose key is on its target's table, named in the message), `throughEntities()` or `commitEachChunk()`; on first execution per factory, before any statement, the written-table check on each execution before the flush (`ReturningSupport.check`, D-132) | `api/14` R-WRT-48, R-WRT-50, `api/11` R-QRY-17, D-118, D-129, D-132 |

| `MQ1901` | `keyset()` or `primaryKeyFirst(...)` on a query over a non-unique source, whose key does not identify a row; at the outer `build()`. Also a window whose value depends on the order of tied rows (`ROW_NUMBER`, `NTILE`, `LAG`, `LEAD`, `FIRST_VALUE`, `LAST_VALUE`, `NTH_VALUE`, an aggregate under `ROWS`) over the rows of such a source; at `build()` of the query or source that declares it. For a recursive source, the message suggests `tree(...)` for a checked recursive walk | `api/17` R-SRC-04, R-SRC-09, R-SRC-13 |
| `MQ1902` | A recursive source built wrongly: `maxDepth` below 1 or above `Integer.MAX_VALUE - 2`, `recursive(...)` or `tree(...)` on a model with no `@Depth`, a `@Depth` model built without either call, a `depth(...)` column that is not among the fields, a `where` of the source that reads its own depth field, or a step whose child and parent key do not store their values alike (R-COL-14); where the source is built, before any statement. The message names `recursive(...)` and `tree(...)` | `api/17` R-SRC-07, R-SRC-13, R-PROC-37, `api/10` R-COL-14 |
| `MQ1903` | A row lock on a query that reads or joins a source: `withLock(...)` on an outer query over a source or on a query that joins one (`joinSource`), which a locking clause cannot follow through a common table expression; the message says which; before any statement | `api/17` R-SRC-11, R-SRC-22, D-221 |
| `MQ1904` | Two branches of one `union` or `unionAll` fix the same `@Discriminator` value, so the operation would quietly lose key uniqueness, or two combined sources read different shapes or fields in a different order, type or converter, or have different keys, or either side of a set operation is a recursive source; where the operation is built. Also, where a source is built: a `discriminator` column that is not a key column, a `where`, `having` or window of the source that reads its own discriminator, a grouped source whose key is not its full group set, or an ungrouped source over a source whose key is not the inner key in order | `api/17` R-SRC-02, R-SRC-06, R-SRC-07, R-PROC-38 |
| `MQ1905` | A hand-written `ColumnField.of` or `TableField.join` over a source root, which the processor's metamodel cannot check; a generated outer column is `ColumnField.over(model, root, sourceConstant)`. Also a source's own constant in its direct read, or a `Rows` column in its source definition; the message names the correct constant. Also `joinSource` on a query rooted at a source, at its `build()` | `api/17` R-SRC-10, R-SRC-17, R-SRC-21, `api/10` R-COL-30 |
| `MQ1906` | A source's `where` predicate whose path crosses a to-many join, which no join inside the CTE can express; the message points at `Filters.exists(path, inner)`, the explicit form. Also a field of an ungrouped source that crosses one, which would repeat the source's row; group the source instead. Before any statement | `api/17` R-SRC-02, R-SRC-03 |
| `MQ1907` | A source over a source has no inner `SourceQuery`, its inner's shape is not the root source model, or its builder also sets recursion or `shape(...)`; an entity-rooted source given an inner also fails. Checked at `SourceQuery.builder(...)`/`build()`, including raw types and casts | `api/17` R-SRC-16, `processor/31` R-GEN-39 |
| `MQ1908` | A correlated expression occurs directly or nested in a `SourceQuery` field list; at the builder/build boundary, never a generated QModel's static initializer. Select the correlated field in an outer query instead | `api/17` R-SRC-16 |
| `MQ1909` | A sub-select (`exists`, `in`, `Correlated`) whose own root is a source; at first resolution, no statement executed. Read the source in an outer query instead | `api/12` R-FLT-27 |
| `MQ1910` | A hand-written `joinSource` binding refused when the query is built, before any statement: its `SourceJoin` pairs miss a key field of the source, name a field that is not a key field or pair one twice; the source is not unique (a set operation R-SRC-09 treats as non-unique, a plain `recursive(...)` source or an ungrouped source over one; the message names `tree(...)` when it recurses); one join is bound twice, by name; a source of another model is bound through a raw type; the joined chains walk more than one recursive source (D-187); a hand-written `on(...)` pair has a converted source key field or differing attribute types (D-191), or two columns that do not store their values alike (R-COL-14); an outer column reads through a treated root or to-one (D-379); or an outer column reads an entity join the query does not bind (never the run-time `MQ1003`), one anchored on a joined source, another joined source's columns, or, for an `INNER` source, a `LEFT` entity join directly or through a to-one path below it (D-218); or, at first resolution, an outer column read through a to-many path from the root (D-219). `@JoinSource`'s compile-time form is `MQ3044` | `api/17` R-SRC-21, D-185, D-187, D-191, D-218, D-219, D-379 |
| `MQ1911` | Invalid entity join (key cases in R-SRC-26): at build, a converted anchor, an anchor that does not store its values as its attribute does (R-COL-14), pairs over two joined sources or an unbound source, pairs mixing a joined source's columns with the root's, a column anchor or `when` column over an entity join bound after it, not bound, its own, anchored on a source, or an `INNER` join anchored on a `LEFT` one (chains, D-215), a treated node, a source or an `Outer` lift, a query rooted at a source, a name registered twice, or a bad `when(...)` term (a second one, a converted column, a column off the root, earlier entity joins and their to-one paths, an entity join's column on a source-anchored join, or a value that is null, not of the column's boxed type or not bindable per R-COL-18); at first resolution before SQL, partial, extra, repeated, non-id or association-id pairs, boxed-type mismatch, a to-many path below the entity, a column anchor through a to-many path or reading a to-one by its id (R-COL-29), or an entity class the render options' metamodel rejects as unmapped (without a metamodel, the renderer or provider decides: Hibernate may throw its own `IllegalArgumentException`, and a joined `From` whose model is no `EntityType` is `MQ4014`). `int` and `Integer` agree. A column over an entity join the query does not bind is `MQ1003`; source-binding errors stay `MQ1910` | `api/17` R-SRC-23, R-SRC-25, R-SRC-26, D-191, D-193, D-196, D-197, D-215 |
| `MQ1912` | Invalid join filter: at build, another table or any descendant path regardless of cardinality, `exists`, an aggregate, window or correlated value, a sub-query crossing the filtered join, a root or INNER join, or a filter on an entity join the query does not bind; at first resolution before any statement, an id-form column reading the join (map the foreign key as a basic column instead), a join key whose filter the content statement never applies, another join key resolving to the filtered join, or a filter column reading a path below the filtered join; at statement build, on the first statement that resolves it in any phase, a join that renders `INNER` (declared, not turned `LEFT`) with a `joinFilter` ancestor, root or entity join (a declared `INNER` that `or(...)`, `not` or an aggregate filter renders `LEFT` is allowed; declare it `LEFT`), an `INNER` entity join whose column anchor or `when` column reads through a `joinFilter` join, and an `INNER` joined source whose outer column does, root-anchored or entity-anchored (D-218). Each message names the join (`join 'referrer' (LEFT)`, `joined entity 'c'`), not its internal key | `api/10` R-COL-39, AC-COL-58, `api/17` R-SRC-21, R-SRC-25, D-193, D-194, D-195, D-197, D-215, D-218 |

`MQ1805` covers a generator outside R-WRT-26's allowlist (name its class), a composite id with
generated parts, `@MapsId` or a constructor-only embeddable under `persist` on first execution (D-116).
On each execution it also covers a bulk insert or upsert into a target written through several tables
(`JOINED`, a secondary table or a to-one join table) or one that would lose a named column
(a `TABLE_PER_CLASS` parent on some setups), a `persist` of an abstract entity and an insert into one whose
row would name no concrete class (R-WRT-54, R-ERR-07).

For a checked key join, `MQ1307` counts every SQL occurrence of row-guard binds, including repeated filters and
an upper bound for provider IN-list padding. The budget is used in page preflight and primary-key-first step 2
sizing (`api/17` R-SRC-27).

For a hand-written key join, `MQ1911` at construction names the join and says it “requires key validation CHECK
or TRUST” when the mode is missing. At first resolution it covers repeated or invalid target paths, incompatible
boxed types and a checked declared key whose pairs fail to cover a discovered key. If the provider's answer lacks
a complete matching key and processor evidence exists, the message names both views (`api/17` R-SRC-26).

## 3. `MQ2xxx` — execution

| Code | Meaning | Owner |
|---|---|---|
| `MQ2001` | `pageSize`, `ExportOptions.pageSize`, `ChunkOptions.size`, `ChildQuery.maxPerParent` or `ChildQuery.firstPerParent` is not positive, a `KeysetSpec` size is outside `1..Integer.MAX_VALUE - 1`, or a `Limit` is negative | `engine/20` R-EXE-06, `engine/21` R-PAG-16, `api/15` R-FCH-04 |
| `MQ2002` | Negative offset | `engine/20` R-EXE-06 |
| `MQ2003` | `one(q)` reads a second row, or `one(q, key)` or `byKeys(q, keys)` repeats a key through a filter-only to-many join (D-160): `<Model>: one(query) found more than one row` (`byKeys`: `... found more than one row for key <k>`); through a predicate-only to-many join the message names the join and points at `Filters.exists`. Thrown before any row is mapped or the fetch plan runs | `engine/20` R-EXE-12, R-EXE-13 |
| `MQ2005` | `byKeys(q, keys)` read a row whose key equals none of the requested values (a case-insensitive or padding collation, a `BigDecimal` scale); the message names the value. Thrown before any row is mapped | `engine/20` R-EXE-13 |
| `MQ2101` | Streaming requires a transaction on this vendor | `engine/20` R-EXE-08 |
| `MQ2102` | A locked read ran without an active transaction: `<Model>: <call> locks <lock> and needs an active transaction, and the EntityManager is not joined to one`; checked before any statement | `engine/20` R-EXE-14, `api/11` R-QRY-17 |
| `MQ2201` | A row's primary key mapped to `null` during export or primary-key-first paging | `engine/21` R-PAG-03 |
| `MQ2202` | A keyset column is NULL and the column has no explicit null precedence | `engine/21` R-PAG-05 |
| `MQ2203` | An operation needing a primary key (offset export of an ungrouped query, the `PRIMARY_KEY` phase, `one(q, key)`, `byKeys(q, keys)`, `first(q)` without an `orderBy`) on a query without one; a grouped query never has one (`api/13` R-AGG-09), though `first` orders it by its group keys | `api/11` R-QRY-03, `engine/20` R-EXE-12, R-EXE-13 |
| `MQ2204` | Offset export of an ungrouped query, keyset paging or the primary-key-first phase over a selection, including an expression, read through a to-many join | `engine/21` R-PAG-13 |
| `MQ2205` | Repeated key (details below). | `engine/21` R-PAG-14, R-PAG-24, `api/14` R-WRT-17 |
| `MQ2206` | A customizer narrows the phases of a query with `primaryKeyFirst(...)` differently | `engine/21` R-PAG-15 |
| `MQ2207` | A keyset page on a query without `keyset()`: `<Model>: page(query, KeysetSpec) needs a keyset() query; add keyset() or page by PageSpec` | `api/11` R-QRY-03, `engine/21` R-PAG-16 |
| `MQ2208` | A malformed or edited cursor (null or blank, not base64, unknown version, bad checksum, truncated, a value that fails to decode, a number over 1,000 digits or a scale beyond ±1,000, a NULL in a refusing or primary-key column, over 8192 characters): `<Model>: the keyset cursor is not one this library issued: <reason>; start again with KeysetSpec.first`; the whole cursor is never echoed | `engine/21` R-PAG-18, D-380 |
| `MQ2209` | A cursor's fingerprint names another order; message below | `engine/21` R-PAG-19 |
| `MQ2210` | A key column cannot be carried in a cursor (its type, or a number over 1,000 digits or a scale beyond ±1,000), or makes it longer than 8192 characters: `<Model>: keyset column <col> of type <T> cannot be carried in a cursor` or `... makes the cursor longer than 8192 characters` | `engine/21` R-PAG-17, R-PAG-18 |
| `MQ2211` | A lock on a read that refuses one, or on a query whose built statement has a join: `page`, keyset `page`, `count`, `stream` and `export` refuse any lock; `one(q)` refuses `SKIP_LOCKED`; `list`, `list(q, Limit)`, `first`, `one(q)`, `one(q, key)` and `byKeys` refuse a joined query, whose message suggests `Filters.exists(...)`; at method entry, before any statement | `engine/20` R-EXE-14, `engine/21`, `api/11` R-QRY-17 |
| `MQ2212` | A read that identifies a row by its key on a query over a non-unique source: `export`, `byKeys`, `one(q, key)` and a fetch plan with a child, join plan or enricher; or an offset `page` over one whose selected column cannot be ordered, where the message names the column; at the executor call, before any statement. For a recursive source, the message suggests `tree(...)` for a checked recursive walk | `api/17` R-SRC-09, R-SRC-13, `engine/21` |
| `MQ2213` | Duplicate identity key or joined target key (details below). | `engine/21` R-PAG-26, `api/17` |
| `MQ2214` | A treated offset page contradicts its total; logged `WARNING`, never thrown | `engine/21` R-PAG-27 |
| `MQ2215` | A query with key groups read by anything but `byKeys` or `one(q, key)`: `list`, `page`, keyset `page`, `count`, `one(q)`, `first(q)`, `export`, `stream`, or as the `returning` query of `updateReturning`, `deleteReturning`, `insertReturning` or `persist`; at the executor call, before any statement and any lock refusal, naming the call and the params the groups bind | `engine/20` R-EXE-18, D-207 |
| `MQ2216` | A generated mapper read `NULL` into a primitive field: `<Model>.<field>: column <col> is NULL, and a primitive field can't hold it; use <Boxed>` | `processor/31` R-GEN-09, D-391 |
| `MQ2301` | A sort property resolves to no selected column or to more than one (on any tier), or asks for `ignoreCase`; a sort on an ungrouped query without a primary key; a sorted copy that fails `build()`, as the cause | `api/11` R-QRY-14, `integration/50` R-SPR-06 |
| `MQ2501` | A bulk write, other than `commitEachChunk()`, or `persist` ran without an active transaction | `api/14` R-WRT-18, R-WRT-39 |
| `MQ2502` | A per-chunk write failed; `ChunkedWriteException` carries the committed rows, the last committed key and the keys of a chunk in doubt | `api/14` R-WRT-20 |
| `MQ2503` | An entity-mode update loaded an instance whose class is no mapped entity class, a proxy the persistence context held for the row, and the factory's `ProviderSupport` has no `EntityWriteSupport` to unwrap it; before any entity of the chunk is changed | `api/14` R-WRT-42, R-WRT-45, D-119 |
| `MQ2601` | A to-one child finds two distinct rows for one key | `api/15` R-FCH-04 |
| `MQ2602` | An `Enricher.of` returns a page of another size, or `null` | `api/15` R-FCH-08 |
| `MQ2603` | A parent has more children than `maxPerParent` (a value child's counted in rows, before a `Set` collapses equal values), or a round reaches its row cap | `api/15` R-FCH-11, R-FCH-19 |
| `MQ2604` | A child row's key equals none of its round's keys (a case-insensitive or padding collation) | `api/15` R-FCH-05 |
| `MQ2605` | `stream` with a fetch plan that has a child, join plan or enricher | `api/15` R-FCH-09 |
| `MQ2606` | An `Enricher.byKey` or `byKeys` lookup returned `null` | `api/15` R-FCH-08, R-FCH-15 |
| `MQ2607` | A key-group function returned `null`; the message names the key. After the parent statement, before the child's first round; for `byKeys` and `one(q, key)`, before any statement | `api/15` R-FCH-18, `engine/20` R-EXE-18, D-204 |
| `MQ2608` | A key's row was found only by the `verifyMissing` re-read of a child load, `byKeys` or `one(q, key)`; logged `WARNING` once per definition, naming it and a sample key, never a bound value, never thrown | `api/15` R-FCH-18, `engine/20` R-EXE-18, D-206 |
| `MQ2609` | Two entries with the same Java key for one parent in a map element collection (realistic with a lossy key converter); names the field, the parent key and the map key | `api/15` R-FCH-20, D-248 |
| `MQ2701` | A recursive source's tree is deeper than its `maxDepth`; the message names the model, the limit and the key of the first row past it. Read from the statement's own first row, so a too-deep tree is refused whole rather than returned in part; nothing is refused on an empty result | `api/17` R-SRC-08, D-144 |
| `MQ2702` | A recursive source's graph closed a cycle: the message names the model and the first key the cycle clause marked, which is the row the source would read twice. Read as `MQ2701` is | `api/17` R-SRC-08, D-144 |
| `MQ2703` | A tree source's walk reaches a node key twice, through overlapping seeds or more than one path. The message names the model and the key's first column. Read from the statement's first row after `MQ2701` and `MQ2702`, over the whole CTE; nothing is refused on an empty result | `api/17` R-SRC-14, D-147 |

`MQ2214` is a logged `WARNING`, an exception to §1's exception mapping, as `MQ1702` on `count` is. Its message
names the model, offset, rows and total, never a bound value (D-95), and warns once per definition, which the queries one builder builds through `bind` alone share (D-201). A
concurrent commit between count and content can cause it; REPEATABLE READ or a snapshot around `page()` rules
that out. The page is returned unchanged.

`MQ2205` means a keyset page holds the cursor's own primary key or a keyset export page holds a key from the
previous page. A cursor value may have changed on binding, a row may have moved past the cursor, or the source may
contain a duplicate key. A bulk write also raises `MQ2205` if its key select returns a key the previous round wrote.

`MQ2213` for a duplicate model key reads `<Model>: more than one row has primary key <key>`, including for a non-id
model key. A filter-only to-many join keeps deduplication, or raises `MQ2003` with the `Filters.exists` hint for
`byKeys` and `one(q, key)` (D-160).

For `CHECK`, `MQ2213` from the bounded row guard names the join, anchor values and the model key where declared.
The statement check reports that it “found a duplicate for” the join and names the key attributes
(`api/17` R-SRC-27). A first-use audit reports “duplicate trusted key” with the model, join, key attributes and
duplicate tuple (`api/17` R-SRC-28).

A trusted key join logs a `WARN` once per definition with the model, join and key attributes. The message ends
with “a duplicate key duplicates or skips rows; no key check” (`api/17` R-SRC-28).

`MQ2209` names the changed order: `<Model>: the keyset cursor belongs to another order (sort, treat, direction, null
precedence, entity or deployment changed); start again with KeysetSpec.first`.

**R-ERR-04** One JPA exception is thrown deliberately instead of a library type: `OptimisticLockException` when an
`expectVersion` update affects no rows (`api/14` R-WRT-16), because callers already handle it for entity writes.

## 4. `MQ3xxx` — annotation processing

Catalogued with messages in `processor/32` §1: `MQ3001`–`MQ3048` for structural checks, options, bound models and
query sources and inheritance declarations (D-134, D-143, D-145, D-154, D-188, D-189, D-193, D-213). For joined-entity
aggregates, `MQ3046` includes an unknown join and a nonempty `entityJoin` combined with an explicit or bound
expression, for any function (R-PROC-47, D-202). For key joins, `MQ3046` covers mixed, malformed, repeated or
unrecognised pairs, converted anchors, unequal boxed types, and a checked declared key with missing or incomplete
uniqueness evidence. For missing or multiple modes the message is “keyValidation must name exactly one of CHECK
or TRUST”. The messages “uniqueness requires key pairs” and “keyValidation requires key pairs” cover settings
on id joins, including an explicitly empty `keyValidation` (R-PROC-46). A pair not stored alike (`api/10`
R-COL-14) is `MQ3044` on a source join, `MQ3046` on an entity join and `MQ3034` on a branch (D-398).
`MQ3032` includes invalid window terms, arguments, result types, orders, offsets, bucket counts, positions
and fallbacks (R-PROC-36, D-290). At runtime, `WindowField.of` raises `ModelQueryDefinitionException` with
`MQ3032` for a type that is not the function's result over its argument, a `SUM` over an unsupported type or a
missing required written order (`api/17` R-SRC-04).
Provider-only fallback conversion failures are `MQ1508`.
The remaining families are
`MQ3201`–`MQ3208` for aggregate models,
`MQ3301`–`MQ3308` for update models,
`MQ3401`–`MQ3409` for `@Child` (`api/15`; `MQ3407` for value children and element-model misuse, `MQ3408` for map
children, D-248, D-251, `MQ3409` for a correlated child's declaration, R-FCH-25), `MQ3501`–`MQ3506` for insert
models and `generateInserts` (D-116, D-117, D-123). The processor catalogue owns the compile-time checks.

The runtime check shares one processor code.

| Code | Cause and action | Rule |
|---|---|---|
| `MQ3032` | A window has an invalid result type, argument or order. Match the function's type and supply its required order. | `api/17` R-SRC-04, `processor/32` §1 |

## 5. `MQ4xxx` — configuration

| Code | Meaning | Owner |
|---|---|---|
| `MQ4001` | `modelquery.vendor` or `modelquery.target-vendors` (or `targetVendors(String...)`) names an unknown vendor | `vendor/40` R-VND-04 |
| `MQ4002` | Two `VendorProfile`s registered for the same vendor with no precedence rule | `vendor/40` R-VND-03 |
| `MQ4003` | A property value, or its `ModelQueryConfig` setting, is outside its allowed range | `integration/50` §3 |
| `MQ4005` | `modelquery.vendor` set with more than one `EntityManagerFactory` and no `ModelQueryConfigurer` | `integration/50` R-SPR-13 |
| `MQ4006` | A `ModelQueryConfig` bean of the application drops a `VendorProfile`, `WriteAssignment` or `ChunkTransactions` bean, or a set `modelquery.*` property | `integration/50` R-SPR-13 |
| `MQ4007` | A repository declares `ModelQueryRepository` of an entity other than its domain type | `integration/50` R-SPR-12 |
| `MQ4008` | The starter cannot add the repository fragment because the factory bean definition already sets `customImplementation` | `integration/50` R-SPR-02, D-113 |
| `MQ4004` | `commitEachChunk()` with no `ChunkTransactions` configured, or none that serves the write's `EntityManagerFactory` | `api/14` R-WRT-19 |
| `MQ4009` | A bulk insert on a factory whose persistence provider has no `InsertSupport` (`ProviderSupport#inserts()` empty or no `ProviderSupport`); before any statement and before the flush | `vendor/40` R-VND-14, `api/14` R-WRT-24, D-117 |
| `MQ4010` | A locked read whose provider cannot render the lock: the factory's `ProviderSupport#locks()` is empty, `LockSupport.rendered` is false for this strength × wait, or the root entity is mapped to more than one table (`tablesOf`); the message names the provider, the vendor and the lock; at method entry, before any statement | `vendor/40` R-VND-15, `engine/20` R-EXE-14, D-127 |
| `MQ4011` | A returning write the factory cannot return rows for: `VendorProfile#returning(WriteStatement)` is empty for the statement kind, the provider has no `ReturningSupport`, `ReturningSupport.rendered` is false (a Hibernate line whose translation calls moved, a root entity mapped to more than one table, or a delete with soft delete or a separate collection table anywhere in the hierarchy, before the flush per D-371), or the translated statement fails the first-use check, or a moved Hibernate type surfaces as a `LinkageError`; the message names the provider, the vendor and the statement kind; at method entry, before any statement. An arbiter upsert whose `InsertSupport.arbiterRendered` is false (no adapter serves the Hibernate line), on each execution before the flush and any statement (D-132), or whose translated statement does not hold the conflict target its predicate is spliced after exactly once, before the statement runs (INV-5) | `vendor/40` R-VND-17, `api/14` R-WRT-50, R-WRT-52, D-129, D-132 |
| `MQ4012` | A factory's vendor (`ResolvedVendor#detectedVendor`: the explicit `vendor(...)`, else the detected one) is not one of the declared target vendors; the message names the factory, the vendor, how it was found and the list; from `ModelQueryExecutor.create`, `ModelQueryConfig.checkTargets`, or at Spring startup naming every failing factory bean | `vendor/40` R-VND-19, `integration/50` R-SPR-17, D-133 |
| `MQ4013` | The portability dry run cannot boot a factory offline for a target: no `ProviderSupport` has `offlineProperties` for the target's vendor (a provider support without them keeps the empty default), the one used does not serve the factory booted, the boot reached JDBC, read from the stub's recording (a provider may swallow the failure), or a class list finds no single persistence provider (none named by its `jakarta.persistence.provider`, or not exactly one on the class path); also a `Target` whose vendor has no database product name (`ORACLE`, `SQLSERVER`, `OTHER`) or whose version does not start with a major number. The message names the unit, the target, the provider support and the calls recorded | `api/16` R-INS-10, `vendor/40` R-VND-20, D-133 |

| `MQ4014` | Ranked child preflight requires a provider padding bound even without an `IN` filter (`api/15` R-FCH-27, D-348). The persistence provider lacks a renderer the query needs: a source, an ordered sub-query, a source feature or a treated path. `ProviderSupport#sources()`, `subqueries()` or `treats(emf)` is empty — `treats(emf)` on a Hibernate minor outside 6.6.x and 7.4.x included — there is no `ProviderSupport`, Hibernate's `hibernate.jpa.compliance.query=true` refuses `first` or a treated path, a `typeOf` or a non-empty `ofType`/`notOfType` (no `TreatRenderer`; for `ofType`/`notOfType` also no metamodel from the executor), a `SourceRenderer` default refuses recursive CTEs, joined sources (`join`), windows or set operations, or a tree renderer returns no duplicate-key check (`RecursiveCte.duplicateKey` is `null`), or an operator that `requires` an `OperatorFeature` is rendered with no operator gate or with a gate whose provider fact (`ProviderSupport#operators(emf, feature)`, false by default and with no `ProviderSupport`) answers false, or an `Agg.avgExact` has no `AggregateRenderer#exactAverage`, or an `Agg.firstBy` has no `AggregateRenderer#firstBy` (or no native `FILTER` form when filtered), after the vendor check (`MQ4015`) passed. At build time, before any statement; `PortabilityCheck` reports the reason per declared target with no database; also a missing `ProviderSupport#entityJoins()` hook or one unable to attach to the root, after vendor `MQ4015` and the SourceRenderer `MQ4014` (R-SRC-24, R-VND-32, D-193); also an `EntityJoinRenderer` that does not call `on` exactly once, returns a join other than the one it passed to `on`, or returns one with no `ON` (read through `Join#getOn` or a public `getOn()` on a public type the returned object implements; none means unverified), or whose `getOn` throws or cannot be invoked, naming the renderer class (R-VND-32, AC-VND-22, D-196) | `api/10` R-COL-32, `api/17` R-SRC-11, R-SRC-14, R-SRC-22, `vendor/40` R-VND-21, R-VND-25, R-VND-26, R-VND-23, R-COL-36, R-FLT-28, R-FLT-20, R-AGG-16, R-AGG-18, R-VND-30, D-143, D-147, D-150, D-154, D-167 |
| `MQ4015` | A vendor fact only: the target's vendor lacks a source, operator or aggregate feature. `VendorProfile#sources(SourceFeature)` answers false for a source feature the query uses (a joined source's included: `CTE` on `OTHER`, `RECURSIVE_COMPOSITE_KEY` for a joined walk on H2; an entity join anchored on a joined source needs `CTE`, one anchored on the root's columns needs none, R-SRC-25), `VendorProfile#operators(OperatorFeature)` answers false for the feature an `op` requires (checked before the provider's `MQ4014`), `VendorProfile#aggregates(AggregateFeature)` answers false for `FIRST_BY` under an `Agg.firstBy` (checked before the provider's `MQ4014`), or a recursive source's `maxDepth + 2`, a joined walk's included, exceeds `VendorProfile#maxRecursionDepth()`. The message names the feature or the depth, the vendor and the query (for an `op`, the operator and the column); before any statement. Missing provider renderers, including `SourceRenderer` defaults, are MQ4014 | `api/17` R-SRC-08, R-SRC-11, R-SRC-21, R-SRC-25, `vendor/40` R-VND-21, R-VND-22, R-VND-23, D-143, D-150, D-167, D-197 |
| `MQ4016` | Unsafe subtype read or write, including shared joins and columns. | R-COL-35–36, R-VND-26, R-WRT-11 |
| `MQ4018` | Profile supports `RECURSIVE` but lacks `RECURSIVE_DERIVED_READ` at this version. | R-SRC-11, D-269 |
| `MQ4019` | Profile supports `RECURSIVE` but lacks `CHECKED_TREE_READ` at this version. | R-SRC-11, D-303 |
| `MQ4020` | GraphQL schema does not match the model mapping. | `integration/51` R-GQL-03, D-328 |
| `MQ4022` | A repeated mapping sub-query can lose rows in a multi-table delete. | `api/14` R-WRT-11, D-428 |

For a recursive source read through another source, `MQ4018` precedes the root or joined tree check (`MQ4019`).
Both precede `MQ4015` for a composite node key. A direct plain walk skips both version checks. These refusals
occur before SQL and portability reports them per target (`api/17` R-SRC-11).

For a window, `MQ4014` includes a missing `SourceRenderer#extendedWindow` even when the provider implements
`window`. The executor checks the vendor's `SourceFeature.WINDOW` first (`MQ4015`, R-VND-21, D-293).

When a key join needs a statement check, `MQ4014` means the provider has no statement key check renderer or
cannot join the check to the payload. `MQ4015` means the vendor cannot join the check to its payload
(`VendorProfile#statementKeyChecks()` is false). Preflight raises these refusals before SQL and `PortabilityCheck`
reports them per target (`api/17` R-SRC-27, `vendor/40` R-VND-34).

For `MQ4016` the provider checks shape, anchoring and uses for its line and inheritance strategy,
including joined source bodies. The engine also checks child statements, treated bulk filters and
returning models, group keys, aggregate and window arguments, `typeOf` on LEFT joins and `typeOf`
ordering on JOINED roots without a discriminator. Mapping variants and composite ids can restrict
support. A required hidden id anchor rules out `distinct()` and non-ALL set operations, including
nested ones, and branches with incompatible id types or grouped, recursive or source-over-source
branches that cannot project the anchor. Preflight rejects narrowed or unrecognised translations
and treated RIGHT steps that could keep other subtypes. A treated column that could expose a value
outside the requested type or lose a matching value names the path and suggests a rewrite (D-432).
Distinguish calculated reads from defaults and database-generated values on a shared table.
If the mapping's defaults cannot be read and are needed to exclude other values, name the
path and suggest restoring the integration. A shared INNER join that can keep rows matching
none of its treated types names the join and suggests separate reads.
If the type limit can hide rows another use needs, name both reads. Suggest an unused alias
for the untreated to-one read. For a subtype association explain why a second query is needed. For a
collection suggest reading all elements separately, or limiting the query to matching elements where
possible. Identify calculated values on absent RIGHT targets and shared column definitions that may
fill other types' rows. All checks precede SQL. A wrapped write
filter names the label and treated type. Site refusals identify model, attribute, shape, uses,
strategy and reason (R-EXE-05, R-SRC-20, R-SRC-21, D-154, D-326, D-399, D-431).

## 6. Glossary

| Term | Meaning |
|---|---|
| **Entity** | A JPA `@Entity`, used only as the mapping source. Never returned by this library. |
| **Model** | A plain class or record that receives query results. Needs no base class or interface. |
| **Column** | A `ColumnField`: one table attribute, typed, optionally converted. |
| **Aggregate** | An `AggregateField`: `count`, `sum`, `avg`, `min`, `max` or an `Agg.of` expression. |
| **Selectable** | A `SelectField`: a column or an aggregate. What can be selected, ordered and read from a `Row`. |
| **Filter-only column** | A column used in `where` or `orderBy` with no field on the model. |
| **Column set** | An immutable named group of selectables (`DEFAULT`, `ALL`, `GROUP_KEYS`). |
| **Join key** | Parent key + attribute + join type + alias. Decides join identity, never object identity. |
| **Row** | One result row, keyed by `SelectField`. |
| **Group** | One result row of a grouped query. Has no primary key. |
| **Cursor** | The last row's keyset values, used to fetch the next page. |
| **Page** | One fetch of at most `pageSize` rows. |
| **Slice** | A page plus its metadata: number, size, `hasNext`, and a total if one was counted. |
| **Export** | A bounded-memory walk over every row or group, in pages. |
| **Profile** | A `VendorProfile`: every database-specific behaviour, in one object. |
| **Provider support** | A `ProviderSupport`: what a persistence provider does better than portable JPA (dialect detection, grouped count, native null precedence). Varies by provider, not by database (D-34). |
| **Render options** | `RenderOptions`: the vendor-neutral facts about the database that a query build renders by, made from the profile (D-34). |
| **Type read** | `Expr.typeOf`, or a non-empty `ofType`/`notOfType`: a read of a node's exact entity class, `TYPE(...)`. A `TYPE` site of the provider's `TreatRenderer`, but not a treated node, so it adds no root-id count or id anchor (`api/10` R-COL-36, `api/12` R-FLT-28). |
| **QModel** | The generated companion class (`QOrderView`) holding a model's constants. |
| **Update model** | A class or record annotated `@UpdateModel` listing the attributes a bulk update may write. Holds no data. |
| **Change set** | A generated, mutable `Changes<M>` recording which columns were set, so "set to NULL" and "not set" differ. |
| **Bulk write** | A `ModelUpdate` or `ModelDelete`: one statement, or a chunked series, over the rows a filter matches. |
| **Target vendor** | A vendor the application declares it runs on (`ModelQueryConfig#targetVendors`, `modelquery.target-vendors`); a factory of any other vendor fails at startup with `MQ4012` (`vendor/40` R-VND-19). |
| **Dry run** | The portability check's run of a call on a factory booted offline for a target (`api/16` R-INS-10, R-INS-11): the real executor, over a stub `DataSource` that records the first statement and runs nothing. |

**R-ERR-03** Code and spec use these words and not synonyms: *column* not *field* for a `ColumnField`, *model* not *dto*
or *view object*, *selectable* not *expression*, *group* not *bucket*, *profile* not *dialect* (`dialect` means
Hibernate's).
