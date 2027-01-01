# 16 — Query Inspection and Test Support

**Covers:** the read-only view of what a built `ModelQuery` filters on, in `where` and `having` (`ModelQuery.conditions()`),
labelled custom filters, and the `model-query-test` module that asserts on that view in a unit test with no database.
**Read when:** a test checks which filters a request turned into, or a log needs to say more than "2 filters".
**Owns:** `R-INS-*`, `AC-INS-*`. The `Filters` DSL itself is `api/12`; `having` is `api/13`; the module rules are
`delivery/61`.

---

## 1. Shape

```java
// Service under test: turns a request into a query and hands it to a mocked repository.
ArgumentCaptor<ModelQuery<OrderEntity, ?, OrderView>> query = ArgumentCaptor.forClass(ModelQuery.class);
service.search(new OrderSearch(Optional.of(OPEN), Optional.empty()));
verify(repository).findPage(query.capture(), any(), any());

assertThatQuery(query.getValue())
        .hasFilters(eq(QOrderView.STATUS, OPEN))              // exactly these, in any order; the skipped one is absent
        .isOrderedBy(QOrderView.CREATED_AT.desc());

assertThatQuery(q).hasNoFilters();
assertThatQuery(q).containsFilter(or(eq(QOrderView.STATUS, OPEN), isNull(QOrderView.CLOSED_AT)));
assertThatQuery(q).containsFilter(exists(QOrderView.ITEMS_TABLE, gt(QOrderView.ITEM_QTY, 0)));
assertThatQuery(q).containsFilter(custom("region visible to user"));      // a labelled add(...)
```

```java
// core, @Incubating
QueryConditions conditions = q.conditions();     // where and having; immutable. Order stays q.orderBy().
List<Condition> where = conditions.where();      // top-level AND, in the order the filters were added
Condition c = where.get(0);
c.kind();      // Condition.Kind.EQ
c.column();    // Optional<SelectField<?, ?>>: QOrderView.STATUS
c.values();    // List<Object>: [OPEN], as passed, before any converter
c.children();  // List<Condition>: the operands of AND, OR, NOT, EXISTS, NOT_EXISTS
c.right();     // Optional<SelectField<?, ?>>: the other column of a compare(...)
c.op();        // Optional<Op>: the operator of a compare(...)
c.likeMode();  // Optional<LikeMode>: LIKE and LIKE_IGNORE_CASE
c.path();      // Optional<TableField<?, ?>>: the join path of EXISTS and NOT_EXISTS
c.label();     // Optional<String>: a labelled add(...)
c.subSelect(); // Optional<SubSelect<?, ?>>: the sub-select of the four *_SUBSELECT kinds (R-INS-08)
c.operands();  // List<ScalarField<?, ?>>: the operand fields of IN_FIELDS and NOT_IN_FIELDS (R-INS-09)
c.operator();  // Optional<FilterOperator<?, ?>>: the operator of OPERATOR (R-INS-13)
```

`Condition` and `QueryConditions` are final classes, not records, with no public constructor or factory: only the DSL
builds them (D-101). `Condition.Kind` is an enum that may gain constants in a later release, so a `switch` on it needs
a `default`:

| Kind | Recorded by | Fields set |
|---|---|---|
| `EQ`, `NE`, `GT`, `GTE`, `LT`, `LTE` | the comparison of that name, and a one-sided `range` or `between` | `column`, one value |
| `RANGE`, `BETWEEN` | `range` and `between` with both bounds | `column`, `[from, to]` |
| `IN`, `NOT_IN` | `in`, `notIn` | `column`, the values (none for an empty collection) |
| `LIKE`, `LIKE_IGNORE_CASE` | `like`, `likeIgnoreCase` | `column`, one value, `likeMode` |
| `EQ_IGNORE_CASE` | `eqIgnoreCase` | `column`, one value |
| `IS_NULL`, `IS_NOT_NULL` | `isNull`, `isNotNull` | `column` |
| `COMPARE` | `compare(left, op, right)` | `column`, `op`, `right` |
| `AND` | an `or` branch of two or more filters | `children` |
| `OR` | `or` | `children`, one per branch |
| `NOT` | `not` | `children` (an implicit AND) |
| `EXISTS`, `NOT_EXISTS` | `exists`, `notExists` | `path`, `children` (an implicit AND) |
| `CUSTOM` | `add` | `label` when given |
| `IN_SUBSELECT`, `NOT_IN_SUBSELECT` | `in`, `notIn` over a sub-select | `column`, `subSelect` |
| `IN_FIELDS`, `NOT_IN_FIELDS` | `in`, `notIn` against operand fields (`api/12` R-FLT-19) | `column`, `operands()` |
| `EXISTS_SUBSELECT`, `NOT_EXISTS_SUBSELECT` | `exists`, `notExists` over a sub-select | `subSelect`, `children` (the correlation, an implicit AND) |
| `OF_TYPE`, `NOT_OF_TYPE` | `ofType`, `notOfType` (`api/12` R-FLT-28) | `column` (the node's `Expr.typeOf`), `values` (the types as passed) |
| `NOT_DISTINCT_FROM`, `DISTINCT_FROM` | `notDistinctFrom`, `distinctFrom` with a value (`api/12` R-FLT-29) | `column`, one value (none for a `null`) |
| `NOT_DISTINCT_FROM_COLUMN`, `DISTINCT_FROM_COLUMN` | `notDistinctFromColumn`, `distinctFromColumn` | `column`, `right` |
| `OPERATOR` | `op` (`api/12` R-FLT-20) | `column`, `operator`, and one value or `right` (R-INS-13) |

`having` records the same kinds over aggregate columns, except `EXISTS`, `NOT_EXISTS`, `CUSTOM`, the four
`*_SUBSELECT` kinds, `OF_TYPE`/`NOT_OF_TYPE` and the four `*DISTINCT_FROM*` kinds, which it has no operator for.

## 2. Rules

**R-INS-01** **Every filter records what it is.** Each `Filters` operator (`api/12` §1) and each `having` operator
(`api/13`) records a `Condition` at the one point where it records its predicate, so no predicate can be added without
its condition. The view is the logical tree of the `where` and `having` calls: the kind, the column or path, the bound
values as passed (before any converter, and not lower-cased for the `IgnoreCase` operators), and the children. A
one-sided `range` or `between` records the comparison it renders (`GTE`, `LT` or `LTE`). Rendering may simplify the
tree (`ne` adds `OR IS NULL`, a long `IN` is chunked, an `or` left with one branch renders that branch); predicates
from a `QueryCustomizer` and those the executor adds (keyset, child keys) are not in it.

**R-INS-02** **Skipping is visible as absence.** A filter skipped by an empty `Optional` (R-FLT-01, R-FLT-03) records
nothing; an `or`, `not` or `exists` whose inner filters were all skipped records nothing, exactly as it renders
nothing. `in(col, List.of())` records `IN` with no values and `or(List.of())` records an `OR` with no children, since
both render `FALSE` (R-FLT-02, D-92); `notIn(col, List.of())` records `NOT_IN` with no values, though it renders
nothing.

**R-INS-03** **Custom filters are opaque but nameable.** `add(custom)` records `Condition.Kind.CUSTOM` with no label;
the new overload `add(String label, custom)` records the label, and a null or blank label is `MQ1301`. Labels are
printed in logs and failure messages, so a label is a constant, never a value. Nothing else about a custom predicate
is inspected.

**R-INS-04** **The view is a value.** `conditions()` returns an immutable, thread-safe tree (INV-9), equal for two
queries built from equal calls; `withFetch` and `orderedBy` copies share it. Columns compare as `ColumnField` does,
expressions structurally (`api/10` R-COL-20), paths by their key, `CUSTOM` conditions by label alone, and
`OPERATOR` conditions by their operator's identity with their columns and values (R-INS-13).
For either aggregate operand in `having`, condition equality and hashing use the recorded filter structure.
An isolated term compares by label even in a sub-select or below `Agg.round`. The aggregate itself keeps its
isolated-call identity for selection (D-325). Values are held by reference. A mutable value changed after the
call (a `java.util.Date`) changes the view.

**R-INS-05** **Logs name conditions, never values.** `QueryConditions.toString()`, `Condition.toString()`, the D-95
build log and the D-95 `update` and `delete` logs list each condition's kind and column, with values shown as `?`, since
bound values can be personal data; only the accessors expose the values. `ModelQuery.toString()` stays the model's name.
The text format is not API.

**R-INS-06** **The test module reads the public view and a plan's child loads.** `model-query-test` depends on `core`
and AssertJ and nothing else (INV-7); its assertions use `conditions()`, `select()`, `orderBy()` and
`fetch().map(FetchPlan::select)`, never an internal type. It needs no `EntityManager`, metamodel or database.
`conditions()` covers the query's own `where` and `having` only; a fetch plan's child queries are asserted through
`assertThatQuery(q).child(field)`, which reads `FetchPlan.childLoads()` and each `ChildLoad`'s field, query,
`maxPerParent` and `firstPerParent` (`@EngineFacing`, D-104, D-341). Each bound reads zero when absent.
Another engine read is `Outer.reference`, through which `outer(col)` builds the
lifted column it matches (R-INS-08, D-112). It asserts the child query's filters and order
(the `ChildQuery`'s, without the key match or the primary-key tie-breaker), its selection (the child plan's own, then
the child's `foreignKey` unless already selected, then its join plans', R-FCH-05; a `through` child adds no
`foreignKey`, R-FCH-14) and its bound. `hasFirstPerParent(n)` (`@Incubating`) asserts the cap and names the actual
bound or its absence on failure. Both `hasMaxPerParent` and `hasNoMaxPerParent` fail on a capped child, naming
the cap. A field the plan doesn't load fails, naming the
children it loads. `child(field)` also takes a correlated child's `CorrelatedChildField` (`@Incubating`), whose
`ChildQueryAssert#hasCorrelation` (`@Incubating`) asserts the correlation `ChildLoad#correlation` reads, another
`@EngineFacing` read, as a multiset with each lift matched by `outer(col)`; a keyed child has none (`api/15` R-FCH-25,
D-287). A value child and a map child (`api/15` R-FCH-19, R-FCH-20) are asserted through
`assertThatQuery(q).values(field)` and `map(field)`, which read `FetchPlan.valueLoads()` and `mapLoads()`, each load's
field and `maxPerParent`, also `@EngineFacing`; `ValueChildAssert` and `MapChildAssert` assert the bound. A field the
plan doesn't load fails, naming the children, values and maps it loads (D-257, D-263).
*(D-418, `@Incubating`)* Navigation goes on below what it reaches: `ChildQueryAssert` has `child`, `values` and `map`
as `QueryAssert` does, over the child query's own fetch plan. A load applied through a `@Join`ed model's plan belongs to
that model, so `joinPlan(joinField)` on either returns a `JoinPlanAssert` over the joined model's plan, with the same
three and its own `joinPlan`, and no assertion of its own; it reads `FetchPlan.joinPlans()` and each `JoinPlan`'s
`field` and `plan`, also `@EngineFacing`. A join the plan applies no plan to fails, naming the join plans it has. When
`child`, `values` or `map` doesn't find its field, the loads under join plans are listed too, each after its join
fields. Descriptions, overriding messages and soft-assertion state carry through every step.
`selectionContains()` and `fetchSelectionContains()` given no field fail, as they would assert nothing, naming
`hasSelection()` or `hasFetchSelection()`;
`hasSelection()`, `hasFilters()`, `isOrderedBy()` and `hasCorrelation()` given nothing still assert that there is none.

**R-INS-07** **Matchers mirror `Filters`.** `FilterMatchers` has one factory per `Filters` operator, with the same
name and the value form of its parameters (`eq`, `ne`, `in`, `like`, `isNull`, `between`, `compare`, `op`, `or`,
`not`, `exists`, …), plus `and(...)` for an `or` branch and `custom(label)`; no `Optional` overloads, and no `when` or
`apply`, which record nothing of their own. A matcher is a test-module type that matches a `Condition`; core exposes no way to
build one. `IN` and `NOT_IN` values match as multisets, and so do the types of `ofType` and `notOfType` *(D-418)*: their
order does not matter, a repeated type counts, and an empty collection matches only an empty one. A `null` given to
`distinctFrom` or `notDistinctFrom` matches only a filter given `null`. Every operator has its factory, which a test
checks against `Filters`' public methods by shape. `hasFilters` matches the top-level conditions exactly, as a
multiset, in any order; `containsFilter` matches one of them; a failure message prints the whole condition tree,
values included.

**R-INS-08** *(D-112)* **Sub-selects are recorded apart from value sets.** `in`/`notIn` over a sub-select record
`IN_SUBSELECT`/`NOT_IN_SUBSELECT` with the column and `subSelect()`; `exists`/`notExists` over one record
`EXISTS_SUBSELECT`/`NOT_EXISTS_SUBSELECT` with `subSelect()` and the correlation as `children`. They are not `IN` or
`EXISTS`, so code reading `values()` of an `IN` never mistakes a sub-select for an empty set. A sub-select equals one
built from equal calls (its column, root and conditions). A lifted column equals another lift of the same outer column,
whatever `S` or `Outer` made it; `Outer.referenced(column)` returns the outer column it lifts, and `toString` marks it
`outer.` with values shown as `?` (R-INS-05). `FilterMatchers` gains `in(col, sub)`, `notIn(col, sub)`,
`exists(sub, matchers…)`, `notExists(sub, matchers…)` and `outer(col)`.

**R-INS-09** *(D-115)* **Expressions are recorded as operands.** A filter over an expression records the operator's kind
with the expression as `column()` (or `right()`); no kind is added. An expression's own CASE conditions are not query
conditions. `toString` prints its structure with values as `?` (R-INS-05). `FilterMatchers` take a `ScalarField`
wherever `Filters` does.

*(D-128)* The field forms of `in`/`notIn` (`api/12` R-FLT-19) record `IN_FIELDS`/`NOT_IN_FIELDS` with the column and
`operands()`, and `values()` is empty for them, as for `IN_SUBSELECT` (R-INS-08). Both are `@Incubating`. They bind
nothing, so `toString` prints no `? x n` placeholder.

**R-INS-10** *(D-133, `@Incubating`)* **The portability dry run's factory.** `model-query-portability` (on `jpa` only,
INV-7; test scope is the consumer POM's choice) boots one factory per persistence unit and `Target`, with jakarta
types only and no database. `Target.of(vendor)` or `Target.of(vendor, "2.3.232")`: the full version string sets the
product version, major and minor; with none, the provider line's minimum dialect version applies (Hibernate 6.6 and
7.4: H2 2.1.214; PostgreSQL 12.0 and 14.0; MySQL 8.0; MariaDB 10.4 and 10.6), so name the version deployed. The product
name is the reverse of detection's (`vendor/40` R-VND-04 step 3), so a target is H2, PostgreSQL, MySQL or MariaDB;
any other vendor, or a version not starting with a major number, is `MQ4013`.

- **Property values.** The factory is cached by unit, target and properties, compared with `equals`: give strings,
  class names, numbers or booleans (a naming strategy as its class name); an instance value without value equality
  boots a fresh factory per check, held until the JVM exits.
- **Unit fidelity.** A named unit boots through `Persistence.createEntityManagerFactory(name, overrides)`; a class list
  through the provider's `createContainerEntityManagerFactory`, with the mapping files and properties (a naming
  strategy, converters, `orm.xml`) a class list does not carry. Mapping files belong to the class-list form alone: a
  named unit lists its own. The class list's provider is the one its `jakarta.persistence.provider` property names,
  else the single `PersistenceProvider` on the class path; none or several is `MQ4013`. The class-list unit is
  `RESOURCE_LOCAL`, excludes unlisted classes, and has shared cache and validation mode `NONE`. A Spring Boot
  application supplies the class list from Boot's `PersistenceManagedTypes`, its `spring.jpa.properties` as properties
  and `spring.jpa.mapping-resources` as mapping files.
- **Overrides**, last wins: the unit's properties, then the provider's `offlineProperties(vendor)` (`vendor/40`
  R-VND-20), then the dry run's own: `jakarta.persistence.transactionType` `RESOURCE_LOCAL`, the stub `DataSource` as
  `jakarta.persistence.nonJtaDataSource`, shared cache `NONE`, `schema-generation.database.action` and `scripts.action`
  `none`, and `database-product-name` with, for a versioned target, `database-product-version`, `-major-version` and
  `-minor-version`. The first `ProviderSupport` on `ServiceLoader` with offline properties for the vendor is used; none
  is `MQ4013`, naming those found, and so is one that does not serve the factory booted.
- **The stub `DataSource`** denies by default and writes to a per-call recording, a `ThreadLocal` the boot or call
  opens. It hands out a connection only to a call. `createStatement`, `prepareStatement` and `prepareCall`, every
  overload, record their SQL and throw an `SQLException`; transaction calls do nothing; `DatabaseMetaData` answers the
  product name and the target's version alone; any other call, `unwrap` to a vendor type among them, is recorded and
  throws. The recording, never the exception, decides: a provider may swallow the stub's failure, and Hibernate wraps a
  statement's in its own exception.
- **A boot that reaches JDBC is `MQ4013`**, read from the boot's recording, naming the unit, the target, the provider
  support and the calls recorded; the factory is closed.
- **Factory cache.** Keyed on the unit name or sorted class list, the mapping files, the properties, the provider
  support, the target's vendor and full version, and the thread's context `ClassLoader`. A factory boots once, on the
  first requesting thread, through a memoised `FutureTask`, never inside `computeIfAbsent`; a failed boot is not kept.
  No per-call state lives on the factory or the `DataSource`. Factories close in a JVM shutdown hook.

**R-INS-11** *(D-133, D-138, D-222, D-277, `@Incubating`)* **A portability check call.**
`PortabilityCheck.of(unit, config)` or `PortabilityCheck.of(List<Class<?>>, config)`, with `properties(Map<String, ?>)`
and, for a class list or a `PersistenceUnitInfo`, `mappingFiles(String...)` (R-INS-10), runs calls on every target:
`targets(Target...)`,
by default each of `config.targetVendors()` at the line's minimum dialect version. A target outside a declared
`targetVendors()` is `MQ4012` when `targets` is called, since production would refuse that factory. `call(Class<E>,
Function<ModelQueryExecutor<E>, ?>)` and `call(String label, Class<E>, Function<...>)` take the real executor
signature; `callOutsideTransaction(...)`, in the same two forms, runs the call with no transaction, as the application
runs a `commitEachChunk()` write or a call R-QRY-17 checks. Calls collect, and `assertPortable()` runs each on each
target with one `EntityManager` and one recording per pass, in a stub transaction unless outside one. After
the function returns, a lazy result (`Stream`, `Iterator`) is drawn by one element, an `AutoCloseable` one is closed,
and a call in a transaction is flushed, all as part of the call; the transaction then rolls back.

- **Harness configuration.** An explicit `config.vendor(...)` is left out, so each target's vendor is detected rather
  than every target running one vendor's profile; every other setting is kept. A configured `ChunkTransactions` is
  replaced by the harness's own, which runs each chunk on its own `EntityManager` of the offline factory, flushed and
  rolled back, since the application's cannot serve that factory (a false `MQ4004`); with none configured,
  `commitEachChunk()` stays the application's `MQ4004`.
- **Trusted key audits (D-277).** The harness keeps `trustedKeyAudit`. It answers each `FIRST_USE` scan as clean
  without running a statement or making a cache entry, and reports the model statement the call reaches
  (R-SRC-28).
- **Classification** reads the call's recording first and the cause chain second, never the top-level exception type,
  since the library wraps a chunk's failure in `ChunkedWriteException` and the provider wraps the stub's stop. A JDBC
  call other than a statement before the first statement is `HARNESS_ERROR`. With no statement recorded: a return is
  `NO_STATEMENT`; a `ModelQueryException` in the chain is `REFUSED`, with the innermost one's code and message; else the stub's own
  stop in the chain (a denial or a reached statement on another thread), JDBC reached on a thread the recording does
  not follow, is `HARNESS_ERROR`; else a
  throwable of the provider's package (`org.hibernate`), a translation error, is `REFUSED` with its class name; else
  `HARNESS_ERROR`. With a statement recorded: a return, or the stub's stop in the chain, is `REACHED` with the first
  statement's SQL; else a `ModelQueryException` in the chain is `REFUSED_AFTER_STATEMENT`, an INV-5 or spec bug or a
  call that swallowed the stop then refused; else `HARNESS_ERROR`.
- **COUNT pages (D-222).** A per-run `java.lang.reflect.Proxy` over `ModelQueryExecutor` observes whether the first
  statement came from `page(q, spec, COUNT|INLINE_COUNT)`. Default methods use `InvocationHandler.invokeDefault`;
  `Object` methods use the proxy's identity (`equals`, `hashCode` and `toString`) without delegation or recording;
  a delegated throwable is rethrown unchanged, unwrapping
  `InvocationTargetException`. When the first pass is `REACHED` from that page's count statement, the same call runs
  again with a fresh `EntityManager` and recording, rewriting that page to `NO_COUNT`. Its first statement is the
  content select, or step 1's keys under `primaryKeyFirst`; each pass is classified independently. The not-API
  `jpa.vendor.InlineCountFallback.observe` entry reports the executor's actual pre-statement fallback decision:
  an `INLINE_COUNT` fallback before any statement gets both passes; a kept window gets one. `ONLY_COUNT` gets one
  pass. A first statement issued before entering the page, even when its stop was swallowed, gets no second pass.
- **Portable** means `REACHED` (D-133): `assertPortable()` throws the JDK's `AssertionError` when any result is not,
  `REFUSED` reporting the target unserved. `REACHED(sql)` certifies the refusals placed before the first statement and
  that statement's rendering only; a COUNT page certifies both passes, with later statements still outside the check
  (R-INS-12's limits list).

**R-INS-12** *(D-133, D-138, D-222, D-223, D-224, D-418, D-427, `@Incubating`)* **The sweep, the skip and the report.**
`sweep(Class<?>... holders)` reads each holder's `static final` fields that hold a definition, in field-name order,
and runs one default operation per definition, labelled `Holder.FIELD operation`: `list(query, Limit.unlimited())`
for a `ModelQuery`, `update` or `delete` for a `ModelUpdate` or `ModelDelete`, `insert` for a `ModelInsert` or
`ValuesInsert`, and `persist` for a `ModelPersist`, since every library refusal of a persist precedes `em.persist`.
Paging, export, stream, returning writes and argument-dependent calls need `call`. Holders are explicit; there is no
package scan (P-7). `skip(holder, "FIELD", reason)` leaves one definition out; the reason is required.

- **Limits list: first statement only.** The check sees the first statement of each pass, the refusals before it,
  a fetch plan's child statements (R-INS-17) and the write of a multi-table delete (D-427), one round each on
  placeholder keys. What follows is not checked:
  a `byKeys` round after the first and the re-read of `one(q, key)`; each further statement of a keyed `update` or
  `delete` or of a values insert split by size (R-EXE-13, R-WRT-29); each further key-group round and `verifyMissing` re-read of a child, and the group, value and rule calls on real
  keys (`api/15` R-FCH-18); a child whose key type has no placeholder; the second step of primary-key-first paging;
  fallback 5 of `INLINE_COUNT` (a page past the end, which needs the result to decide to count); each round of a
  chunked, key-first or `throughEntities()` write on real keys, and their returning or conflict-arbiter translation;
  a values insert or persist whose id is drawn from a sequence or table (the reached statement is the draw);
  export pages after the first. Vendor-dependent library refusals precede the first statement (D-138). What
  follows one depends on data (`MQ2201`, `MQ2202`, `MQ2003`, `MQ2005`, `MQ2205`, `MQ2210`, `MQ2601`, `MQ2603`,
  `MQ2604`, `MQ2002`, `MQ2503`, and a key group's `MQ1502` and `MQ2607` on a key the placeholders' group doesn't
  reach) or on the provider translating a later statement.
- **Limits list: replay fidelity** (R-INS-15). Replay reruns the call, not the request, so it does not reproduce: a
  `QueryCustomizer` or config-level customizer reading thread-local state (a tenant, a security context) at build
  time; Hibernate session filters or a tenant id on the production `EntityManager`; a per-factory config from a
  `ModelQueryConfigurer` that differs from the check's; row models mutated after the call.
- **Marks.** The sweep marks a `REACHED` definition "first statement only" from its public facts, per target, erring
  towards marking: a query with a `primaryKeyFirst(...)`; an update or delete with chunk options,
  `throughEntities()`, or on a profile without `targetTableInSubquery()` (key-first, R-WRT-11), or with more distinct
  keys than may fit one statement. A bulk delete that selects keys before multi-table cleanup (R-WRT-11, D-427)
  is marked on every profile. The sweep also marks an insert with chunk options; a values insert of more rows than
  one statement takes, the profile's `maxValuesRows()` or its bind limit at the value columns, the configured write
  assignments, the version seed and a drawn id per row, the conflict clause's binds once; a values insert, or a
  persist not writing its id, whose root's id has a `@GeneratedValue` of `SEQUENCE`,
  `TABLE` or `AUTO` (one declared in `orm.xml` is missed). A query loading children is not marked: its child
  statements get lines of their own (R-INS-17). A `call` prints its reached SQL with no mark: the caller chose the
  operation. A replayed write is marked by the same facts, one rule per definition, and a replayed read by what its
  method can send *(D-418)*: `page` with a `PageSpec` whose offset is above the `primaryKeyFirst` threshold, unless
  `ONLY_COUNT`; `export` always (its later pages are not reached); `updateReturning`, `deleteReturning`, `insertReturning`
  and `persist` with a returning query always (the returning step may be a later statement, by vendor and version);
  `one(q, key)` when the query's key groups `verifyMissing` (the key may be read again); `byKeys` when the query has key
  groups or may take a further statement. "May take", for those keys and a keyed write's, is more distinct keys than
  half the largest power of two within the profile's IN-list and bind limits per key column, the other half left for
  the statement's own binds: keys over it can fit one statement, and a statement whose own binds pass half the budget
  can split fewer (1,800 binds of 2,000 split 200 keys), which is missed. `list`, `stream`, `one(q)`, `first`, a keyset
  `page`, a `[count]` pass, a `page` with `ONLY_COUNT` and `count` are never marked, a `primaryKeyFirst` query or not.
  An executor method with no rule fails the check rather than printing no mark.
- **Report.** A call may give several lines per target, call by call, each call's targets in the order given,
  with the count before the content (or keys):
  `label on TARGET VERSION: OUTCOME[ (first statement only)] detail`, the detail being the SQL reached, the refusal's
  message (`... after SQL` for `REFUSED_AFTER_STATEMENT`), or the throwable. A COUNT page adds `[count]` and
  `[content]` (or `[keys]`) after the label; an `INLINE_COUNT` keeping its window adds `[content+count]`, and one
  falling back before any statement adds `[count]` and `[content]` (or `[keys]`). `ONLY_COUNT` has no such label.
  For a swept or replayed bulk delete that selects keys before multi-table cleanup, a reached `[keys]` pass is
  followed by `[delete by keys]` in a separate stub transaction. Use placeholder attribute values as for a child
  load (R-INS-17), by column for a composite id. A missing placeholder is a `HARNESS_ERROR`. Mark both reached
  lines "first statement only": the second pass can reach a collection, subclass or secondary table before the owner
  delete, and later chunks are not checked. A direct `call` still reports only the statement it reaches.
  A fetch plan's child statements follow the call's on that target, each on a line of its own,
  `label child PATH on TARGET VERSION: OUTCOME detail` (R-INS-17), with no mark.
  An unlabelled call is
  `call N (Entity)`. Before the results, the report's head prints each target given without a version (when the dialect
  version is known, `TARGET checked at the dialect minimum VERSION; name the deployed version with Target.of(TARGET,
  "VERSION")`; when unknown, `TARGET checked at the provider's dialect minimum; name the deployed version with
  Target.of(TARGET, "VERSION")`), then each dropped property key outside connection keys (`dropped property: KEY`), on
  both failing and passing reports (logged at `INFO`). After the results, one line per skipped definition, in sweep
  order: `Holder.FIELD skipped: reason`; a skip is not a result and is not counted. A failing check's `AssertionError`
  starts with `Not portable: F of N results failed`; a passing report is logged at `INFO`.
- **Loud failures.** Before any call runs, `assertPortable()` throws an `AssertionError` listing every setup problem:
  no target, no call, a swept holder with no definition, a `skip` of an unknown field, of a field that is not a
  `static final` definition, with a blank reason or of a holder no sweep reads, mapping files for a named unit, and a
  class list with no class. A check never passes vacuously.

**R-INS-13** *(D-167, `@Incubating`)* **Operators.** `op(...)` (`api/12` R-FLT-20) records `Condition.Kind#OPERATOR`
with `column()`, `operator()` (an `Optional<FilterOperator<?, ?>>`, empty for every other kind) and either one value
in `values()`, as passed (an array value is copied, shallow per element as INV-9 states for inserts, so a later change to the caller's array doesn't change the condition, and `values()` returns a fresh copy), before `prepare` and any converter (R-INS-01), or the right operand in `right()`. Two
`OPERATOR` conditions are equal when their operators are the same instance and their columns and values or right
operands are equal (R-INS-04), so two queries built from equal calls stay equal when they share the operator constant,
and an operator built at each call site makes them unequal. `toString` prints the operator's name with each value as
`?` (R-INS-05). `FilterMatchers.op(operator, column, value)` and `op(operator, left, right)` match it, by the same
identity; a different operator of the same name doesn't match.

**R-INS-14** *(D-223, `@Incubating`)* **Recording calls.** `CallRecorder.create()` keeps at most 10,000 distinct
calls and `create(maxCalls)` at most `maxCalls` (0 keeps none; a negative bound is an `IllegalArgumentException`).
`wrap(root, executor)` and `wrap(root, executor, em)` return a `ModelQueryExecutor` proxy that records each invocation,
then delegates, rethrowing what the executor throws unchanged; like R-INS-11's page proxy, it answers `Object` methods
by its identity, without recording, and runs a default method through `invokeDefault`. `calls()` returns a snapshot
in first-seen order; `clear()` forgets the calls and both counts. Each call is a `RecordedCall`, a final class with no
public constructor: `root()`, `method()` (the `ModelQueryExecutor` `Method`, which tells overloads apart),
`arguments()` (unmodifiable, nulls kept), `callSite()`, `times()` (a `long`; the recorder and the collapse of
identical result lines add with `Math.addExact`, so an overflow is a recording failure in the recorder and an
`ArithmeticException` out of the check in the collapse, never a wrapped count), `inTransaction()` (a
`TransactionState`: `IN`, `OUTSIDE`, or `UNKNOWN` when recorded without an `EntityManager`) and `label()`
(`callSite method`, then ` xN` when `times() > 1`). The recorder is shared and thread-safe, not thread-local, so calls on server threads
are recorded too.

- **Arguments.** A `Collection` or `Map` is copied (a `Set` to a `LinkedHashSet`, any other collection to an
  `ArrayList`, a map to a `LinkedHashMap`), unmodifiable, nulls kept, so the application changing it later does not
  change the record. Definitions are kept as they are (INV-9), so a row model mutated after the call is recorded as
  mutated. A non-null argument of a functional-interface parameter (`stream`'s body, `export`'s `pageTransformer` and
  sink) is recorded as a marker of its parameter, printed `<Function argument 2>`, never as the object.
- **Call site:** the first stack frame, read with `StackWalker`, outside `com.rey.modelquery`, `org.springframework`
  and the JDK's reflection and proxy frames, and not of a class implementing `ModelQueryExecutor` or
  `InvocationHandler`, as the class name without its package, the method and the line: `OrderService.search:142`.
  So an application's own decorator wrapping the recording executor, by delegation or as a JDK proxy, is never the
  call site (`integration/50` R-SPR-18). A decorator ordered outside the recorder that delegates through a helper
  outside the application and the library, such as a metrics timer's `record(Supplier)`, makes that helper's frame
  the call site, and every call recorded through it is labelled with it; the rule does not guess which frame is the
  application's, as servlet and MVC frames further out would be taken for it. The order is a trade-off: outermost,
  the recorder records the arguments before an argument-rewriting decorator; innermost, it records what the
  executor sees.
- **Transaction state.** The three-argument `wrap` records `em.isJoinedToTransaction()` per invocation; with the
  two-argument one, `inTransaction()` is empty.
- **Deduplication.** Calls with the same root, method, call site, transaction state and arguments equal by `equals`
  (a function marker by its parameter) are one record, its `times` incremented. The transaction state is part of the
  key because one call can be refused outside a transaction and served in one. `ModelQuery` and `KeysetSpec` have no
  value equality, so a query built per request is a record per call: no structural key is invented, since one too
  coarse would silently skip a distinct SQL shape.
- **Loud failures.** Past `maxCalls` distinct calls, a new call is counted, not kept; a kept one still counts its
  `times`. A recording that fails (an argument it cannot copy, a call site it cannot read, a `StackOverflowError` from
  an argument's recursive `hashCode` or `equals`) is counted and never fails the application's call, which still
  delegates; any other `VirtualMachineError` propagates. The snapshot carries both counts to the check that replays it, where
  each non-zero count is a failing report line (R-INS-15), so a truncated or partial recording never passes.

**R-INS-15** *(D-223, `@Incubating`)* **Replay.** `PortabilityCheck.replay(Collection<RecordedCall>)` adds each
recorded call as a call (R-INS-11) that invokes the recorded method with the recorded arguments on the harness's
executor, the COUNT page proxy included, labelled with its `label()`, and marked as R-INS-12 marks a replayed call
*(D-418)*.

- **Function markers** are replaced by the harness's own functions: a `Function` that draws one element of a stream
  and returns `null`, and returns any other value unchanged (the identity transformer), and a `Consumer` that does
  nothing. The stub stops at the first statement, so none changes what is rendered; replaying the application's
  closures would rerun their side effects. A marker of any other functional type is `HARNESS_ERROR`.
- **Transaction.** A call recorded with its transaction state replays in or outside a stub transaction to match
  (`callOutsideTransaction`). One recorded without it replays outside a transaction when an argument is a
  `ModelUpdate`, `ModelDelete` or `ModelInsert` with `commitEachChunk()`, and in one otherwise.
- **Roots.** `leaveOut(Class<?> root, String reason)` leaves the recorded calls on `root` out; the reason is required.
  Before any call runs, `assertPortable()` reads the unit's entities from the first target's booted factory and
  throws an `AssertionError` listing each setup problem (R-INS-12): a replayed root the unit does not manage, unless
  left out; a left-out root the unit manages, whose calls would otherwise go unchecked; a `leaveOut` with a blank
  reason; and a `replay` of no call, followed by the recording's count lines, so an empty replay whose recording
  dropped or failed every call says so. An application with two units writes two checks, each leaving out the other
  unit's roots; a root both manage is checked in both. A `leaveOut` of a root no call recorded is allowed.
- **Report.** Identical replayed result lines (call site, method, child path, target, outcome, page statement label and detail)
  are one line, in the first one's place, labelled with their summed `times` as `xN`. After the results come the
  recording's lines, `recording: N calls past the bound of M not kept; ...` and `recording: N calls failed to record,
  the first with <throwable>`, each counted as a failed result in `Not portable: F of N results failed`; then the
  skipped definitions (R-INS-12); then one line per left-out root, `Root left out: reason`, which is not a result.
  A recorder's counts are reported once, from its latest replayed snapshot, however many of its snapshots a check
  replays.

**R-INS-16** *(D-223, `@Incubating`)* **A check from the booted unit.** `PortabilityCheck.of(PersistenceUnitInfo unit,
ModelQueryConfig config)` boots a container-managed unit taking the managed class names (converters and embeddables
included), the managed packages when the unit exposes `getManagedPackages()` (a Spring unit; passed with the classes,
and a failure to read them, or a non-collection result, fails the check as a setup problem, while a unit without the
method has none), the mapping files the unit declares, the unit's own properties (under the drop-and-list rule below)
and its provider class name, under `config`. Application properties are passed through
`properties(Map<String, ?>)` (such as from `emf.getProperties()`). It renders identical SQL to
`of(List<Class<?>>, config)` with the same mapping files and properties. Values the factory cache cannot compare
(an instance, such as a naming-strategy bean) are dropped from the unit's properties; the report's head lists each
dropped key outside the connection keys `offlineProperties` returns as blanked (`vendor/40` R-VND-20), sorted
alphabetically, so a check that boots with a different naming strategy says so without repeating data source keys.

**R-INS-17** *(D-224, `@Incubating`)* **Child statements on placeholder keys.** When every statement of a call is
reached on a target (both of a `COUNT` page), the check renders the child statements of the fetch plan the call runs
on the rows it reads: a `list`, `page`, `one`, `first`, `byKeys`, `export` or `stream` call whose first argument is a
query. `count`, an `ONLY_COUNT` page and a returning write run none. The walk is depth first: each of the plan's
`childLoads()` in order, a reached child's own children right after it, then each `joinPlans()` plan's children under
the join's path (`customer.orders`). Each child load runs through the engine entry `ChildStatements.run` (the not-API
`jpa.vendor` member D-139 allow-lists) on its own `EntityManager` and recording, classified as a call (R-INS-11), and
is reported under the call as `label child PATH on TARGET VERSION: ...` (R-INS-12), counted as a result.

- **Placeholder keys.** Two distinct values of the child key's declared Java type (`0` and `1`, `"a"` and `"b"`, two
  dates, two UUIDs, an enum's first two constants), so the key match has production's multi-key shape, `in (?,?)`; a
  child's own children take placeholders of the child's key. An enum with one constant uses it once, the only key
  production can send. A key type with no placeholder (an empty enum, a value object behind a converter, `byte[]`)
  is a failing `HARNESS_ERROR` line naming the type (`the checker can't build a placeholder key of TYPE for ...`),
  not a skip, and walks no child below it. Under `value_handling_mode=inline` (D-177) each key stays a parameter.
  Every child statement has the same text as in bound mode except for a capped round's rank bound.
- **Capped rounds (R-FCH-27).** Render one ranked round on the same placeholders. Both the ranked body and the
  outer query match the keys and apply the correlation or group filter where present. The rank bound may be
  inlined, while both key matches stay parameterized.
- **Key groups.** A key-grouped child renders one round on both placeholders, with the catch-all's values where one
  exists (`groupWhen`, `verifyMissing`), else with the first placeholder's group, asked with the child load as owner;
  a group no placeholder falls in is never asked. A group or value function failing on a placeholder (`MQ2607`,
  `MQ1502`, or the function's own exception, its class and message kept) is a failing `HARNESS_ERROR` line saying it
  is the checker's limit, not the application's error, since real parents never send that key; that child's children
  are not walked.
- **A refused parent walks no children.** A call refused on a target (a source-rooted parent on MariaDB is `MQ4015`),
  or a child refused or failing, reports no statement below it there.

**R-INS-18** *(D-228, D-229, D-233, D-234, D-235, `@Incubating`)* **The hand-off observer.** `jpa.vendor` holds
`HandOffObserver`, a not-API service type (D-139) whose one call receives the query a result was read by, the child
load that read it (empty
for the models the call itself returns), the models and the row each was mapped from, `rows[i]` for `result[i]`. It is
looked up once per class loader, in a static lazy holder, through `ServiceLoader` on its own class loader, on the first
executor call that reads rows, never while an executor is built, and touching no `EntityManagerFactory`, so lazy and
deferred bootstraps stay lazy (D-133). At most one provider is used: a provider that does not load, or a second one, is
logged once as a `WARNING` and leaves the no-op default in place, never thrown. `active()` (default `true`) lets a provider decline: an inactive
provider is treated as absent and `installed()` returns the no-op default, so the executor keeps no rows for it
(D-242). Under the default the executor reads
one field per call and uses the no-op call scope without other hand-off work, so no result and no SQL change
(AC-INS-24). Flat reads, returning writes and child loads whose plan has no fetch work (selection only) keep
no model rows while no observer is installed; the default `NONE` observer costs no retained rows on these paths
(D-228).

Only the executor applies load marks, once per built query and plan through a marked `RowSelection`.
`buildQuery` and `BuiltQuery.map` apply none. Each row carries the immutable marks interned lazily and
thread-safely on its `FetchPlan` (INV-9). The root uses the query plan, child rows use their own plan and a
scoped row follows the full join path by join field name, including levels skipped by a subtype adapter.
If the scope has no property path, its table matches only unnamed joins. Conflicting load marks on equal
unnamed tables travel with the scope until `loaded` or the child overload of `orEmpty` throws `MQ1703`
(R-COL-22, D-294).
The `@EngineFacing` default `Row.loadMarks()` answers `UNKNOWN` for adapters that do not forward it.
A known unplanned row carries `NONE`. No plan, direct stream mapping and `persist` return rows therefore
answer false. `loaded` reads only the marks, so it records no model read under the audit (R-COL-22).

- **Where it is called.** The model a caller receives is not always the one the mapper built: a fetch plan's join
  plans and child loads replace a model through the generated `with` (R-GEN-25, R-GEN-26), and enrichers return new
  instances by position (R-FCH-08). The executor therefore calls the observer from one hand-off, **after** the fetch
  plan and the enrichers ran, with each model's row by position (enrichers keep positions), once per result and never
  for an empty one. Every path returning models goes through it: `models()` (`list`, `page`, `one`, `first`, `byKeys`
  and each `export` page, before its transformer), the flat-row `list`, `stream` as each model is mapped and before
  the body sees it, the three `*Returning` writes and `persist(…, returning)`, whose rows the executor reads through
  the `@EngineFacing` `ModelQuery.returningRow` and `mapReturning(Row)`. Reads the engine makes before the hand-off
  (the mapper, `with`, enrichers) are therefore never attributed to a handed-off model. The portability dry run's
  child run (R-INS-17) returns nothing and hands nothing off.
- **The call site** is not passed by the executor: the observer captures it **once**, when the outermost
  `ModelQueryExecutor` call opens its scope, under R-INS-14's rule in full: the first frame outside
  `com.rey.modelquery`, the JDK's reflection, proxy and `java.util.stream` frames, `org.springframework`, classes
  implementing
  `ModelQueryExecutor` or `InvocationHandler` (an application's own decorator, D-225), and generated Q classes. Each
  model of that call shares one tag holding the call site, the method, the query's `select()`, and a selection bit
  set measured from the actual row per call, query and model path; different actual selections, including
  engine-added keys in a nested call on the same query, get distinct tags. A tag never references its model or row.
  The not-API `openCall()` scope spans the executor invocation, including all stream rows and export pages;
  nested invocations share its capture and tags for equal selections. The stream mapping lambda carries that
  scope to other threads through `Scope.enter()`, which restores the worker's previous context when closed.
  Closing the call scope releases all call state even on failure (D-235). Generated Q frames are recognised by
  runtime `fields(): FieldIndex` structure, never by class name. Calls
  whose stack contains a `com.rey.modelquery.portability` frame (a `PortabilityCheck` replay, R-INS-15) are not
  tagged, except the frames of a live recorded call (`CallRecorder` and its nested classes, `internal.ExecutorHandler`):
  a `CallRecorder.wrap` decorator runs the application's own query, which is audited (D-264).
- **Which properties are selected.** The observer reads `Q<M>.fields()` (D-121, R-GEN-32), which holds every field
  the mapper reads keyed by property path (`join.field` at any depth) and every child, so scoped join constants
  resolve by path (AC-GEN-42). It finds `Q<M>` through `MAPPER`'s nest host (the `Q::map` method reference is a hidden
  nestmate of `Q<M>`), which also covers bound models whose Q class lives in the binding's package (R-GEN-35). A
  generated Q's mapper whose `fields()` cannot be read fails loudly, never skips. A mapper whose nest host is
  not a generated Q is not audited, whether its model is annotated, bound or plain: its models remain untagged,
  with one `WARNING` per model class naming it, never an exception, even when the model's class file is unreadable.
  This verdict is cached per mapper nest host and model class, without parsing the model's class file (D-233).
  Metadata caches permit application class unloading; warnings are remembered by class name (D-236).
  Metadata is keyed by Q class and property path, not just model class. A **column property** is
  selected when `Row.isSelected` accepts its constant; engine-added keys count, since the model holds them.
- **`@Join` and `@Child`.** A `@Join` property is selected when its presence key is (R-GEN-15); the nested model is
  tagged from the parent's row scoped to the join, and an empty `Optional` tags nothing, so a join plan's models are
  not handed off by themselves. A join is read through its public getter or, a class having none, its declared field,
  made accessible; a package-private model is therefore audited. Where reflection is refused the call still succeeds,
  the nested model is not tagged and `Owner.join` is listed under `MODELS NOT OBSERVED` (D-394); an exception the getter
  itself throws still fails the call. A `@Child` property is selected only when the query's fetch plan loads it; reading
  an unloaded `@Child` is an unselected read. Each child load hands its children off once, after the child's own plan
  ran and before they are set on their parents, from the child query's own rows, with the child load named; they are
  reported under the parent's call site as `child LINES select …`.

**R-INS-19** *(D-232, `@Incubating`)* **Read hooks.** The agent recognises models from `CLASS`-retention
model-query annotations on the type, fields, methods or record components and hooks their accessors as they load.
Its retransform-capable transformer preserves hooks through later reinstrumentation; it hooks superclasses too,
retransforming an already loaded superclass on a helper thread. It does not retransform a model itself: the cached
original class file avoids malformed annotated record bytes on JDK 17 and 21. Hook status is tracked per class;
at hand-off an unhooked or lost model is reported as not observed. An agent registered later can drop a hook without
this being detectable.

*Engine seams (D-241).* The agent also instruments private engine members by name: `ModelQuery.toModel(Row)`,
`DefaultModelQueryExecutor.run(FetchPlan, String, List)`, and `get`, `raw` and `alias(SelectField)` on the `Row`
implementation `RowSelection.ValueRow`; `ReadAccess` keys on a frame named `raw`. They are a named contract with
`core` and `jpa` (comment at each declaration, a TCK test asserting each signature). A hand-off with the agent
attached fails with `IllegalStateException` naming each seam whose type loaded without its hook, so a rename shows
as a failing test, not as engine reads counted as unselected reads.

- Record accessors, class getters and field reads inside a model's instance methods, accessors and computed getters
  included, count against `fields()` properties; computed reads are attributed to the first frame outside the model. An
  accessor's read of its own property's field counts once (D-393). A class model's mapped field is a property with or
  without a getter. An inherited getter's unmapped field is a warning.
- A model's own `equals`, `hashCode`, `toString`, generated withers, `@Selected` reads, engine reads during mapping,
  fetch plans and enrichers, and reads of untagged instances do not count.
- `Row.get` and `Row.raw` reads in `afterMap` or a finisher count as reads and never fail.
- The hooks do not see: a direct read of a non-private field from another class; a read of a private field by a
  nestmate; a read in a method returning the model's own type (all are skipped as withers, a hand-written
  `merge(other)` included); a read in a `static` method or a non-capturing lambda of the model; a reflective field
  read, including Gson and field-visibility Jackson or JSON-B (D-238); any read on a model with no model-query
  annotation in its class file, such as one under a hand-written query class (D-232). A private field read only by a
  nestmate can therefore be listed as unread. A non-private field with no public getter never is: it is still a
  property, so an unselected read of it in a model method throws.

**R-INS-20** *(D-232, D-237, D-238, `@Incubating`)* **Unselected reads.** A read of an unselected property throws
`UnselectedColumnRead`, an `AssertionError`, at the reading line. Its message names the property, reading line,
query call site and selection, and suggests adding the property or ignoring the reader. Each unselected read is
recorded; a read on a different thread is labelled as possibly not having failed a test (D-237).
A join remedy names the property. For a `@Child` read the remedy names the property to load in the fetch plan
and suggests checking `selected().loaded(...)` before reading it. This includes inherited child properties.
If the class file cannot be read to identify the child, the ordinary select-set suggestion applies and the
failure policy stays the same.

- Serializer reads of unselected properties warn and never fail; serializer reads of selected properties count.
  Classification skips JDK, hidden and generated frames and recognises Jackson 2 and 3 and JSON-B getter packages.
- `modelquery.selectAudit.ignore` accepts comma-separated package prefixes or `Class#method` frames. An ignored
  reader never fails, and its reads of selected columns count as reads (D-240). Frame rules match only the
  reading frame used for serializer classification (D-238).
  A `Class#method` rule also matches synthetic lambda frames declared in that method. A method reference invoked by
  a library is attributed to the library's reading frame and requires a package rule for that library.
- Each `Class#method` rule also acts as a `Model#property` rule. At read time the property name (not the getter)
  must match exactly, and the binary name of the model class or a superclass must match `Model`. Interfaces do
  not count. Parsing rules loads no classes. An ignored unselected read neither fails nor is recorded.
  Selected reads count without an ignore lookup (D-240).
- `modelquery.selectAudit.failOn` is `unselected` by default; `none` records reads without failing.

**R-INS-21** *(D-228, D-232, D-237, D-239, `@Incubating`)* **The select-audit report.** The module's JUnit
`LauncherSessionListener`, registered through `ServiceLoader`, writes the report when the session closes to
`target/model-query/select-audit-fork-<n>-<pid>.txt` under Surefire or Failsafe, else `select-audit-<pid>.txt` (the directory is `modelquery.selectAudit.dir`) and logs its summary at
`INFO` (if writing fails, it logs a `WARNING` with the cause and does not fail the session, D-239). The report lists:

- **Unselected reads** (`UNSELECTED READS (N)`), with property, reading frame ( labelled `(may not have failed a test)`
  when on another thread, D-237), call site, method and count (`xN` when greater than 1);
- **Serializer reads of unselected columns** (`SERIALIZER READS OF UNSELECTED COLUMNS (warning)`), with property,
  serializer name (`Jackson`, `JSON-B`), call site, method and count;
- **Unread columns** (`UNREAD COLUMNS (warning)`), counted per query call site and `SelectSet` (and per child load,
  `child <name> select <set>`): a column of the query's own `select()` that no read of any model from that call site,
  and no mapping-time `Row` read, touched. The report counts the tests that called each call site by the test
  method the JUnit listener recorded for the calling thread, else by the outermost application frame (D-240).
  Engine-added keys (a child load's `foreignKey` among them, even where its plan names it, R-FCH-05) and
  `PortabilityCheck` replays are excluded. Unread
  columns are a warning, never a failure. A call site whose model was not observed, in any fork, has no unread line and
  does not count in the summary's unread number (D-394); a join's nested model is judged by its own class;
- **Reads of unmapped inherited fields** (`READS OF UNMAPPED INHERITED FIELDS (warning)`);
- **Models not observed** (`MODELS NOT OBSERVED (hook missing)`), for tagged models whose class was not hooked at load
  time (D-232) and joins reflection could not read, each with its cause, found once per class at hand-off (D-394):
  `loaded before the agent` (its class file carries a model-query annotation), `no model-query annotation in its class
  file` (`-javaagent` does not help), `its hook failed or was removed`, `not accessible by reflection`, or, for a class
  file that cannot be read, `hook missing`; each followed by `; reads not recorded`. The log warning names the same
  cause.

Each JVM fork writes its own file; `SelectAuditReport.main(dir)` (and `SelectAuditReport.merge(Path)`) merges a
directory's fork files into `select-audit.txt`, unioning read columns per call site and select set so a column is
reported unread only when no fork read it (AC-INS-22). Each file starts with a run header (`# RUN`, a run id and the
fork's start instant): the run id is `modelquery.selectAudit.run` when set, else the parent process and its start
instant, so the forks of one build share it. The merge keeps only the newest run's files and logs one `WARNING` naming
how many older files it skipped; a fork or file with an unknown run is never skipped (D-244). A fork's call-site record
carries whether the model was observed, and joins test names with `\u001f`, since a name may hold a comma. The module's
public classes are `AuditAgent`, `AuditObserver`, `AuditLauncherSessionListener`, `ReadAccess` (not API: called by
injected code), `UnselectedColumnRead` and `SelectAuditReport`, and a TCK test holds the list (D-243).

**R-INS-22** *(D-228, D-230, D-265, `@Incubating`)* **The select-audit module and agent setup.**
`model-query-select-audit` depends on `model-query-jpa` at its exact version and Byte Buddy (with its agent attacher),
shaded and relocated into the agent jar so it never clashes with a user's dependencies. No production module depends
on it; the TCK has a test-only ordering dependency excluded from its test runtime (D-230). The jar is its own agent,
packaged with `Premain-Class`, `Agent-Class` and `Can-Retransform-Classes: true`, and carries no module descriptor.
It attaches at JVM startup via `-javaagent:`, or, with none given, the JUnit session attaches it when it opens, before
discovery and the first executor call (D-265). An attach after the first executor call would leave the audit off for
that class loader (D-242), so nothing attaches later.

- **Settings.** `modelquery.selectAudit.attach` (`auto`, the default, or `startup`) and
  `modelquery.selectAudit.missingAgent` (`fail`, the default, `warn` or `off`) are read when the session opens, from a
  system property (a blank one counts as unset), else from `junit-platform.properties` on the class path; another
  value fails the session naming the allowed ones, with or without an agent.
- **Self-attach.** With `attach=auto` and no agent, the module's JUnit `LauncherSessionListener` attaches its own jar
  through Byte Buddy's attacher (in process when the JVM allows it, else an external attach process), with
  `System.err` pointed at the process's stderr for the JDK's JEP 451 warning. Models loaded before it are never
  retransformed (D-232) and are reported under `MODELS NOT OBSERVED`. The listener logs, and the report summary
  ends with, a note that the agent was attached at session open and that `-javaagent` or
  `-XX:+EnableDynamicAgentLoading` avoids the JDK's warning.
- **Missing agent.** With no agent after that step (`attach=startup`, classes not loaded from the jar or not by the
  system class loader, checked before attaching, an attach refused, or engine seam types already loaded when the
  agent started, so their hooks are missing), `missingAgent=fail` fails the JUnit session
  when it opens, naming the reason, the `-javaagent:` argument to add to `argLine` and the setting; `warn` logs one
  warning and runs the session unaudited; `off` attaches nothing and runs it unaudited without a warning. An agent
  that started too late stays inactive, writes no report, and a later session in the JVM does not attach again. Outside a JUnit session (e.g. if the jar is on the runtime classpath by mistake), the observer is inactive
  (`HandOffObserver.active()`, D-242): it logs one warning, `installed()` is the no-op default, the executor keeps no
  rows for it, and production code never throws. No `MQ` error code: the failure is a test-session failure.
- **JPA default is a no-op.** On the classpath with no observer registered, `jpa` defaults to a no-op observer that
  changes no SQL and no result (AC-INS-24).

## 3. Acceptance criteria

| ID | Criterion |
|---|---|
| AC-INS-01 | Each `Filters` and `having` operator records its kind, column and values; `or`, `not` and `exists` record their children, and an `or` branch of two filters records an `AND`; a one-sided `range` records `GTE` (R-INS-01). |
| AC-INS-02 | A request with one of two `Optional` filters empty yields one condition; an `or` with every branch skipped yields none; an empty `in` yields `IN` and an empty `notIn` yields `NOT_IN`, each with no values (R-INS-02). |
| AC-INS-03 | `add(label, …)` records its label and `add(…)` none; a blank label is `MQ1301` (R-INS-03). |
| AC-INS-04 | `conditions().toString()` and the build log of a query with an `eq` on a string column contain the column and `?`, not the value (R-INS-05). |
| AC-INS-05 | A unit test in `model-query-test` asserts a query captured from a mocked `ModelQueryExecutor`, with no persistence provider on its test classpath (R-INS-06, R-INS-07). |
| AC-INS-06 | A failing `hasFilters` names the missing and the unexpected conditions (R-INS-07). |
| AC-INS-07 | `assertThatQuery(q).child(field)` asserts that child query's filters, order, selection and bound (`maxPerParent` or `firstPerParent`), and a failure names the child; a field the plan doesn't load fails, naming the children the plan loads; a correlated child's `hasCorrelation` matches its correlation apart from its filters, and a keyed child has none (R-INS-06, D-104, D-287). |
| AC-INS-08 | Each of the four `*_SUBSELECT` kinds records its column, `subSelect()` and correlation; `Outer.referenced` returns the lifted column; sub-selects built from equal calls are equal; the new matchers match them and a failure prints the tree (R-INS-08, D-112). |
| AC-INS-09 | A filter over an expression records its kind with the expression as `column()`. `toString` and the build log show `?` for its values. An `eq` matcher built from equal `Expr` calls matches, and a failing one prints the tree (R-INS-09, R-INS-04, R-INS-05). |
| AC-INS-10 | On both Hibernate lines with no container, the TCK unit boots offline for H2, PostgreSQL, MySQL and MariaDB, with no version and with a full one (the dialect then at that version), recording no JDBC call, booted once per unit and target however many threads ask, a failed boot booted again on the next request; a unit's `hibernate.hbm2ddl.auto=create` and `scripts.action=create` are overridden (no script written), an explicit `hibernate.dialect` is overridden by the target's, and a unit `hibernate.connection.provider_class` is overridden so a call reaches the stub; a reached statement is recorded once through Hibernate's exception wrapping; a `ProviderSupport` without `offlineProperties`, and a boot that reaches JDBC (the metadata flag or H2's temporary-table settings dropped), are `MQ4013`, and so is a class list naming a provider not on the class path (R-INS-10, `vendor/40` R-VND-20). |
| AC-INS-11 | On both Hibernate lines with no container, the dry run on H2, PostgreSQL and MySQL reproduces every vendor-dependent refusal of M18 to M22 before any statement: a lock the provider would drop is `MQ4010` per line (H2's shared waits on both lines, its exclusive ones on 6.6 only) and a root on two tables is `MQ4010` everywhere (AC-VND-13); a returning update, delete, insert and upsert is `MQ4011` on MySQL (AC-VND-14, AC-WRT-42, AC-WRT-43); an arbiter or a named constraint is `MQ1804` on H2 and MySQL (AC-WRT-45); `nextval` is `MQ1509` in a select and at every write site on MySQL and in a filter, a having, an order, a group key or a distinct query everywhere (AC-COL-33, AC-WRT-46); a write filtering on a non-key reference is `MQ1004` everywhere and a returning write reading it `MQ1809`, or `MQ4011` on MySQL (AC-COL-34). Conversely, on each target that serves a call (the returning writes on H2 and PostgreSQL, a conflict `setExpression` everywhere (AC-WRT-44), the arbiter and named constraint on PostgreSQL, `nextval` selected, and written by a chunked update, a values insert and an insert-select, on H2 and PostgreSQL, an exclusive lock, a returning write reading a to-one id), the first statement equals that call's statement in the TCK's committed SQL snapshot for that vendor and Hibernate line (R-INS-11, D-133). With `FIRST_USE`, a trusted join reaches the call's model statement without an audit statement or cache entry (R-SRC-28, D-277). |
| AC-INS-12 | On both Hibernate lines with no container: a sweep runs each `static final` definition of a holder once per target and reports one line each, marking a primary-key-first query, a drawn-id persist and, on MySQL, an update and a delete "first statement only", and an identity persist, a plain list and a child-loading query not, its child statement reported on a line of its own; `skip` leaves a definition out and the report prints it once, `Holder.FIELD skipped: reason`; a call may give several report lines per target, with each outcome: `REACHED` with the SQL, `REFUSED` with the code, `REFUSED_AFTER_STATEMENT` when the lambda swallows the stop then refuses, `NO_STATEMENT` and `HARNESS_ERROR`; a lazy `Stream` and `Iterator` are drawn by one element and the stream closed; a `commitEachChunk()` call outside a transaction runs on the harness's `ChunkTransactions` where the application's fails `checkServes`, and is `MQ4004` with none; an explicit `vendor(...)` is left out; the targets default to `targetVendors()` and one outside them is `MQ4012`; no target, no call, a holder with no definition and a bad `skip` fail loudly before any call runs; the harness keeps every configuration setting but the vendor and `ChunkTransactions` (R-INS-11, R-INS-12, D-138). |
| AC-INS-13 | On both Hibernate lines with no container, on H2, PostgreSQL and MySQL: a `COUNT` page reports `[count]` and `[content]`, the content SQL matching the TCK's committed snapshot of COUNT's content statement for that vendor and line; `[keys]` under `primaryKeyFirst`; `INLINE_COUNT` keeping its window reports one `[content+count]` line and a fallback before any statement reports two lines; `ONLY_COUNT` reports one unlabelled line; a swallowed earlier stop gets no second pass (R-INS-11, R-INS-12, D-222). |
| AC-INS-14 | On both Hibernate lines with no container, calls recorded on H2 through a wrapped executor (`CallRecorder.wrap`) and replayed on H2, PostgreSQL and MySQL: `one(q)` and `one(q, key)` are two records told apart by `Method`; a function argument is recorded as a marker and replay passes the harness's own, never rerunning the application's closure; equal calls are one record with its `times`, and identical result lines collapse into one labelled `xN`; the bound's and a failed recording's lines fail the check while the application's call still runs; the transaction state recorded with an `EntityManager` is replayed (an update recorded outside a transaction is `MQ2501`), and without one a `commitEachChunk()` write replays outside a transaction and a plain one in one; a root outside the unit fails before any call runs unless left out, and a left-out root the unit manages, a blank reason and an empty replay fail too, each setup problem listed with the recording's count lines; two snapshots of one recorder count its recording once, at the latest; a `StackOverflowError` while recording is counted, an `OutOfMemoryError` propagates (R-INS-14, R-INS-15, D-223). Through a Spring repository, a recording `ModelQueryExecutorDecorator` bean (`integration/50` R-SPR-18, AC-SPR-22) records each repository call as its executor's call, `findPage(q, Pageable)` as `page(q, PageSpec, CountMode)` after the `Pageable`'s page and sort are applied, with the application's caller as the call site (no Spring or proxy frame, nor an application decorator's ordered outside the recording one, by delegation or as a JDK proxy) and the repository's transaction as the transaction state, and the records replay on each target as a wrapped executor's do. |
| AC-INS-15 | On both Hibernate lines with no container: a Boot-configured unit (`PersistenceUnitInfo`) renders the same SQL as `of(classList)` with the same properties; an unversioned target prints a head line with the provider line's dialect minimum and an example deployed version; a dropped instance property outside connection keys is listed in the head; data-source keys are not listed (R-INS-12, R-INS-16, D-223). |
| AC-INS-16 | On both Hibernate lines with no container: a unit naming a multi-tenant connection provider (`hibernate.multi_tenant_connection_provider` and `hibernate.connection.provider_class`), whether configured on `PersistenceUnitInfo` or in `persistence.xml`, reaches only the stub DataSource, recording calls on the stub and bypassing the configured connection providers (R-INS-16, `vendor/40` R-VND-20, D-223). |
| AC-INS-17 | On both Hibernate lines with no container, on H2, PostgreSQL, MySQL and MariaDB, with bound values and under `value_handling_mode=inline` (identical child statement text except that a capped round may inline its rank bound): a three-level plan reports its child statements depth first after the parent's, `label child orders.lines on TARGET: REACHED select ...`, each on two placeholder keys (`in (?,?)`) with no mark, a child through its association included; a child under a `@Join` nested model is walked under the join's path; a source-rooted parent refused on MariaDB (`MQ4015`) walks no child there and reaches it elsewhere; a key-grouped child renders one round on both placeholders with a `verifyMissing` or `groupWhen` catch-all (over a group function that knows only real keys too) and with the first placeholder's group without one, a group no placeholder falls in never asked; a group or value function failing on a placeholder (`MQ2607`, `MQ1502`, or its own exception, such as a `NullPointerException`, with its class and message) is a failing `HARNESS_ERROR` line naming the checker's limit, its child's children not walked; `Integer`, `String`, `UUID`, `LocalDate` and enum keys reach on two placeholders, a one-constant enum on one (`in (?)`), and an empty enum, a converted value object and `byte[]` give a failing line naming the type; a `COUNT` page walks its children once, after both statements, and `count` walks none; a correlated grandchild renders its two-root round on two placeholder parent keys, rooted at its parents, not the call's root (`api/15` R-FCH-25). On H2, PostgreSQL and MySQL, capped keyed, correlated and key-grouped children each reach one ranked statement with two placeholder keys in both matches (`ChildStatementPortabilityTest.ac_ins_17_capped_*`). The correlation and catch-all filter each appear twice in their respective statements. The rank limit is a parameter in bound mode and may be a literal in inline mode. MariaDB refuses the parent with `MQ4015` and walks no child. The check counts each child line as a result and fails on a failing one (R-INS-12, R-INS-17, D-224). |
| AC-INS-18 | Against H2, on both Hibernate lines: a record and a class model queried with a partial set, passed through two methods, fail the test at the reading line with the call site; a selected `NULL` column read passes; Lombok `equals` in an AssertJ assertion does not fail (R-INS-19, R-INS-20). |
| AC-INS-19 | A fetch plan's `with` copy and an enricher's instance are the tagged models, and the engine's own reads are not counted; a column read only by `afterMap` through the `Row` is not reported unread; each engine seam exists with the signature the agent matches (TCK reflection test), and a seam type seen without its hook fails the hand-off naming the seam (R-INS-18, R-INS-19, D-241). |
| AC-INS-20 | A `@Join` is selected by its presence key, an empty `Optional` tags nothing; a `@Child` loaded by the plan is tagged from the child query's rows and reported as `child`; a value child loaded by `FetchPlan#values` is selected, its values untagged (R-FCH-19); a correlated `@Child` is selected when the plan loads it, its rows reported under `child`, as a keyed one (D-287); a `@Join` model's keyed, correlated, value and map children are selected when its join plan loads them; reading an unloaded `@Child`, correlated or not, or value or map child fails (R-INS-18). |
| AC-INS-21 | A Jackson serialization (plain, Blackbird and Afterburner) of a partial model warns and does not fail; an `ignore`d reader never fails, and its reads of selected columns count (R-INS-19, R-INS-20, D-240). |
| AC-INS-22 | The report lists unread selected columns per call site and select set, names the real test methods and counts them (two `@Test` methods read "across 2 tests"), excludes engine-added keys and portability replays, and two forks' files merge to the union (R-INS-21). |
| AC-INS-23 | Every `ModelQueryExecutor` method returning models, enumerated by reflection, tags its result; a `stream` call and a call through an application decorator get the application's call site; a read on an unjoined pool thread is labelled; a caller inside `com.rey.modelquery.*` is its own call site, not a JUnit frame (R-INS-18, R-INS-20, D-237, D-240). |
| AC-INS-24 | With `attach=startup`, the jar without the agent fails the JUnit session when it opens; outside JUnit it logs once and changes no SQL and no result; the `jpa` default changes neither; without the agent `HandOffObserver.installed()` is the no-op default, outside JUnit and in the TCK, which has the audit jar on its class path (R-INS-18, R-INS-22, D-228, D-230, D-242, D-265). |
| AC-INS-25 | `values(field)` and `map(field)` pass for a value child (`List` and `Set`) and a map child the plan loads and assert their `maxPerParent` bounded and unbounded; a failure names the load (`the values of OrderView.tags`, `the map of OrderView.labels`) and its bound, keeps the query's description, and a field the plan doesn't load, or a query with no plan, fails naming the children, values and maps the plan loads (R-INS-06, D-257, D-263). Tested by `ValueChildAssertTest.ac_ins_25_*` and `MapChildAssertTest.ac_ins_25_*`. |
| AC-INS-26 | With no `-javaagent` and the default `attach=auto`, the JUnit session attaches the agent from the jar when it opens, and an unread selected column is reported (R-INS-22, D-265). Tested by `SelfAttachRun.ac_ins_26_*` in its own Failsafe execution. |
| AC-INS-27 | `attach` defaults to `auto` and `missingAgent` to `fail`; a system property wins over `junit-platform.properties`; another value fails naming the allowed ones; with `attach=startup` and no agent, `missingAgent=warn` and `missingAgent=off` run the session unaudited instead of failing (R-INS-22, D-265). Tested by `AuditSettingsTest.ac_ins_27_*`, `MissingAgentWarnRun` and `MissingAgentOffRun`. |
| AC-INS-28 | Under full and partial selection, each executor path taking a plan reports a planned child loaded even with no matches, an unplanned one unloaded, for keyed, correlated (by name), value and map children on roots, joined models (including a subtype scope) and child models. `afterMap` and the finisher see true while the field is empty. Each unplanned path in R-INS-18, R-FCH-08 and R-GEN-31 carries no loads. Each boolean result agrees with the AC-INS-20 selected bit and records no audit read. Equal unnamed tables allow mapping with a load and a selection-only plan in either order, two different loads, or a difference below a join. Only `loaded` and the child overload of `orEmpty` throw `MQ1703`, including in deeper scopes. Equal marks can share. Named paths and distinct aliases resolve independently. A scope without a path finds no loads from named joins alone. The mapped set equals `SelectSet.of(...)` of the same fields (R-COL-21, R-COL-22). |
| AC-INS-29 | A `Model#property` rule ignores an unselected read of that property (it neither fails nor is recorded, D-240) and leaves other properties' reads alone; an existing `Class#method` rule still ignores the frames it did. |
| AC-INS-30 | Under the select audit agent, a test that reads unloaded children, an unselected `@Join` and an unselected column through `orEmpty` passes, and the same reads without it fail (R-INS-18) |
| AC-INS-31 | Dry runs reach keyed, `through` and correlated children with entity joins on placeholder keys (D-358, D-366, R-INS-17). |
| AC-INS-32 | A computed getter's read of an unselected column, through a field with or without its own getter, fails at the reading line, and a record accessor reading another component does too; selected reads leave no unread line; each read counts once; a serializer reading a computed getter warns; `equals`, `hashCode` and `toString` calling one don't count (R-INS-19, D-393). Tested by `AcIns32Test.ac_ins_32_*`. |
| AC-INS-33 | A package-private record and class model are audited through a selected `@Join`, a join or child with no public getter is read through its field, and a join reflection may not reach is refused without an exception (R-INS-18, D-394). Tested by `AcIns33Test.ac_ins_33_*` and `AcIns34Test.ac_ins_33_*`. |
| AC-INS-34 | A model that was not observed, root or nested, has no unread line and is not counted, in one JVM or when any merged fork did not observe it; each cause is told apart and every cause and an `Owner.join` entry survive a merge (R-INS-21, D-394). Tested by `AcIns34Test.ac_ins_34_*`. |
| AC-INS-35 | A test name holding a comma counts once across two forks (R-INS-21, D-394). Tested by `AcIns34Test.ac_ins_35_*`. |
| AC-INS-36 | Every public `Filters` operator has a `FilterMatchers` factory of its name and shape, checked by a walk that fails when it finds none; the null-safe and entity-type matchers match, miss on each operand and name both in the failure (R-INS-07). |
| AC-INS-37 | `selectionContains()` and `fetchSelectionContains()` with no field fail as assertions, on a query and on a child, naming `hasSelection` and `hasFetchSelection` (R-INS-06). |
| AC-INS-38 | `child`, `values` and `map` of a child query assert its own loads, and a failure below a child names it and keeps the description (R-INS-06). |
| AC-INS-39 | `joinPlan(field)` reaches the loads under a join plan and a join under a join; a join the plan doesn't apply fails naming those it does, and a load found only under join plans is listed after its join fields (R-INS-06). |
| AC-INS-40 | On both Hibernate lines with no container: a replayed drawn-id `persist`, export, returning update, primary-key-first `[keys]` and MySQL `update` are marked, and `list`, an identity `persist`, a `[count]`, `ONLY_COUNT`, `count`, the same `update` on PostgreSQL and a `call` are not. A keyed `update` or `delete` and a values insert that may take, or take, a further statement by size are marked, swept and replayed, and those within it are not. Of a `primaryKeyFirst` query only an export and an offset `page` above the threshold are marked (R-INS-12, R-INS-15). |
| AC-INS-41 | On both Hibernate lines with no container: a replayed `byKeys` with key groups or distinct keys that may take a further round, and a `one(q, key)` that may read again, are marked, and the others, duplicated keys among them, are not; the key count is pinned to the executor's round (R-INS-12). |
| AC-INS-42 | Every `ModelQueryExecutor` method has a replay mark rule, and a method with none fails (R-INS-12). |
| AC-INS-43 | A dry run of an insert that would lose a column reports `REFUSED MQ1805` on those targets and no others (R-WRT-54, D-435, D-440). |
| AC-INS-44 | A dry run refuses an incomplete entity key before the first statement (R-WRT-55, D-436). |
