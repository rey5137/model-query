# Portability

!!! note "Incubating"
    Portability checking and target vendors are annotated `@Incubating` (see [API stability](stability.md)).

A query or write that runs on your development database can still be refused on the one you deploy: a row lock the
provider would drop, a returning write on MySQL, a conflict arbiter outside PostgreSQL, `Expr.nextval` without
sequences. The library refuses these before any statement, so they can be found without a database. Two tools do it:
declared target vendors, checked at startup, and the portability check, a dry run of your calls on every target in a
unit test.

## Declare your target vendors

Declare the databases the application runs on, and a factory on any other one fails before its first query with
`MQ4012`. See [Vendor notes](vendors.md#declaring-target-vendors) for the setting, `modelquery.target-vendors` in the
starter. The portability check runs on the same list unless you name targets yourself.

## The dry run

Add the module in test scope; the version comes from the BOM. The module uses members of `model-query-jpa` that are not
API, so it must resolve at `model-query-jpa`'s exact version: take it from the BOM rather than pinning it.

```xml
<dependency>
    <groupId>io.github.rey5137</groupId>
    <artifactId>model-query-portability</artifactId>
    <scope>test</scope>
</dependency>
```

`PortabilityCheck` boots your persistence unit once per target with no database (`model-query-hibernate` provides
the offline boot for Hibernate 6.6 and 7.4): Hibernate gets the target's dialect, and its connections come from a
stub that records the first statement a call prepares and runs nothing. Each call runs on the real executor, so every
refusal the library makes before a statement is made here too, on the Hibernate line on your test class path.

=== "Plain JPA"

    ```java
    PortabilityCheck.of("shop", ModelQueryConfig.defaults())
            .targets(Target.of(DatabaseVendor.H2), Target.of(DatabaseVendor.POSTGRESQL, "16.4"),
                    Target.of(DatabaseVendor.MYSQL, "8.4.0"))
            .sweep(CustomerQueries.class)
            .skip(CustomerQueries.class, "RENAME_NOBODY", "whereKeys of no key runs no statement")
            .call("claim next", CustomerEntity.class,
                    x -> x.first(CustomerQueries.NEXT_PENDING.withLock(RowLock.exclusive())))
            .call("rename returning", CustomerEntity.class,
                    x -> x.updateReturning(CustomerQueries.RENAME, CustomerQueries.RENAMED))
            .assertPortable();
    ```

=== "Spring repository"

    ```java
    // Spring Boot has no persistence.xml: pass its booted PersistenceUnitInfo and properties directly from the
    // EntityManagerFactory. getPersistenceUnitInfo() provides the managed classes, converters and mapping files;
    // emf.getProperties() provides naming strategies and JPA settings.
    PersistenceUnitInfo unit = ((EntityManagerFactoryInfo) emf).getPersistenceUnitInfo();
    PortabilityCheck.of(unit, ModelQueryConfig.defaults().targetVendors("postgresql", "h2"))
            .properties(emf.getProperties())
            .sweep(CustomerQueries.class)
            .skip(CustomerQueries.class, "RENAME_NOBODY", "whereKeys of no key runs no statement")
            .call("claim next", CustomerEntity.class,
                    x -> x.first(CustomerQueries.NEXT_PENDING.withLock(RowLock.exclusive())))
            .call("rename returning", CustomerEntity.class,
                    x -> x.updateReturning(CustomerQueries.RENAME, CustomerQueries.RENAMED))
            .assertPortable();
    ```

    In a test without a running Spring context, pass entity classes explicitly using
    `PortabilityCheck.of(entities, config)` with Spring's `PersistenceManagedTypesScanner`, along with
    `properties(...)` for naming strategies and `mappingFiles(...)`.

- `sweep(holder)` runs each `static final` definition of the class once: `list` for a query, the write for an update,
  delete or insert, `persist` for a `ModelPersist`. A returning write, a page, an export, a stream or a call that needs
  arguments is not inferred: add it with `call`. `skip` leaves a definition out, and its reason is printed.
- `callOutsideTransaction` runs a call with no transaction, for a `commitEachChunk()` write.
- An explicit `vendor(...)` in the config is ignored, so each target is detected. A target outside the declared
  `targetVendors` is `MQ4012`: production would refuse that factory.
- A target without a version uses the dialect's minimum version, which is not the same on every Hibernate line, so
  its results can differ between lines. The report head warns once per unversioned target:
  ```text
  MYSQL checked at the dialect minimum 8.0; name the deployed version with Target.of(MYSQL, "8.4.3")
  ```
  Name the version you deploy with `Target.of(vendor, version)` to ensure reproducible checks.
- Non-comparable instance values in properties (such as bean instances) cannot be cached and are dropped. The report
  head lists each dropped key outside connection keys:
  ```text
  dropped property: hibernate.physical_naming_strategy
  ```
  Connection properties (data sources, JDBC URLs, connection providers, multi-tenant connection providers) are blanked
  (R-VND-20) so that only the offline stub is reached, and data source properties are excluded from the dropped list.

`assertPortable()` fails unless every call reached a statement with no refusal on every target. It prints one line
per call and target, the named calls first, then the swept definitions labelled `Holder.FIELD operation`, then each
skipped definition with its reason:

```text
Not portable: 1 of 15 results failed
claim next on H2 (dialect minimum): REACHED select ce1_0.id,ce1_0.name from customers ce1_0 order by 1 ... for update
claim next on POSTGRESQL 16.4: REACHED select ce1_0.id,ce1_0.name from customers ce1_0 order by 1 ... for no key update
claim next on MYSQL 8.4.0: REACHED select ce1_0.id,ce1_0.name from customers ce1_0 order by 1 limit ? for update
rename returning on H2 (dialect minimum): REACHED select id, name from final table (update customers ce1_0 set ...)
rename returning on POSTGRESQL 16.4: REACHED update customers ce1_0 set name=? where ... returning id,name
rename returning on MYSQL 8.4.0: REFUSED MQ4011: CustomerEntity: UPDATE returning cannot run on MYSQL, ...
CustomerQueries.NEXT_PENDING list on H2 (dialect minimum): REACHED select ce1_0.id,ce1_0.name from customers ce1_0 ...
...
CustomerQueries.RENAME_NOBODY skipped: whereKeys of no key runs no statement
```

| Outcome | Meaning |
|---|---|
| `REACHED` | The call reached its first statement with no refusal; the line shows it. "First statement only" marks a call whose later statements (a primary-key-first second step, a chunk) could still be refused. |
| `REFUSED` | The library, or the provider translating the call, refused it before any statement: target cannot serve it. |
| `REFUSED_AFTER_STATEMENT` | A refusal came after a statement, which the library's own refusals never do: lambda caught the stop and went on. |
| `NO_STATEMENT` | The call returned without reaching a statement, so nothing was checked. |
| `HARNESS_ERROR` | Anything else, such as your lambda throwing, or a call reaching JDBC other than through a statement. |

A unit that cannot boot offline for a target is `MQ4013`: no provider support for the target's vendor, a vendor with
no offline boot (Oracle, SQL Server, `OTHER`), or a version that is not numeric.

A query over a [source model](source-models.md) is checked per target too, and both of its codes are raised before any
statement: `MQ4014` is the target's provider having no `SourceRenderer` (`ProviderSupport#sources()` empty, or no
`ProviderSupport` at all), and `MQ4015` is the target's `VendorProfile` answering `false` for a `SourceFeature` the
source uses (`CTE`, `RECURSIVE`, `WINDOW`, `UNION`, `INTERSECT`, `EXCEPT`) or a `maxDepth + 2` above its
`maxRecursionDepth()`. The dry run therefore reports `REFUSED` for a target that cannot serve the source and `REACHED`
for one that can, with no database attached.

### Child statements

A query with a [fetch plan](fetch-plans.md) runs its child loads on the rows it reads, so with no database there are
no parent keys. Once a call has reached every statement of its own on a target (both of a counted page), the check
renders each child load on two placeholder keys of the child key's declared Java type (`0` and `1`, `"a"` and `"b"`,
two dates, two UUIDs, two enum constants), which gives the multi-key shape production sends, `in (?,?)`. It walks the
plan depth first, a child's own children on placeholders of its key, and reports each child on a line of its own
under the call, labelled with the child's path:

```text
CustomerQueries.WITH_ORDERS list on POSTGRESQL 16.4: REACHED select ce1_0.id,ce1_0.name from customers ce1_0 ...
CustomerQueries.WITH_ORDERS list child orders on POSTGRESQL 16.4: REACHED select ... where oe1_0.customer_id in (?,?)
CustomerQueries.WITH_ORDERS list child orders.lines on POSTGRESQL 16.4: REACHED select ... in (?,?)
```

- An enum with one constant is used once (`in (?)`). A key type the check can't build a placeholder for (an empty
  enum, a value object behind a converter, `byte[]`) is a failing `HARNESS_ERROR` line naming the type: the statement
  is reachable with real keys, so the line says the checker can't build one rather than skipping it.
- A [key-grouped](fetch-plans.md#child-loads-over-partitioned-tables) child renders one round on both placeholders,
  with the catch-all's values when there is one (`groupWhen` or `verifyMissing`), otherwise with the first
  placeholder's group. Without a catch-all, a group or value function that only knows real keys and fails on a
  placeholder (`MQ1502`, `MQ2607`, or its own exception, such as a `NullPointerException`) gives a failing line saying
  it is the checker's limit, not your error.
- A call refused on a target (a source-rooted parent on MariaDB is `MQ4015`) walks no children there, and neither does
  a child that failed.
- `count`, an `ONLY_COUNT` page and a returning write load no children, so they walk none.

### Muting dry-run log noise

During the dry run, Hibernate prepares statements against the offline stub connection and halts execution before JDBC.
Hibernate's `SqlExceptionHelper` logs each stopped statement at `ERROR` level as an unexpected JDBC exception. To mute
this noise in test runs without hiding genuine application errors, mute `SqlExceptionHelper` in your test logging:

=== "Logback (`logback-test.xml`)"

    ```xml
    <logger name="org.hibernate.engine.jdbc.spi.SqlExceptionHelper" level="OFF"/>
    ```

=== "Log4j2 (`log4j2-test.xml`)"

    ```xml
    <Logger name="org.hibernate.engine.jdbc.spi.SqlExceptionHelper" level="off"/>
    ```

## Record and replay calls

Writing every call by hand with `call(...)` or relying on `sweep(...)` can miss query arguments, dynamic filters, or
repository calls made by application services. Instead, `CallRecorder` records calls executed during integration tests
and replays them across all declared targets.

`CallRecorder.create()` bounds the recording (default 10,000 calls). Identical calls (same method, arguments, and
transaction state) collapse into a single line in the report with a count (e.g.
`OrderController.list:28 page x2 [count]`). If a recorded call touches an entity outside the persistence unit, exclude
it with `.leaveOut(UnmanagedEntity.class, "reason")`.

A replayed line is marked "first statement only" when the recorded call may send a later statement that no line shows.
A write is marked as a `sweep` of the same definition would be: a chunked write, a key-first write on MySQL, a drawn
id, a keyed `update` or `delete` with enough distinct keys that it may take a further statement, and a values insert
with more rows than one statement takes. A read is marked for what its method can send: `export` always, an offset
`page` above the `primaryKeyFirst` threshold, a `byKeys` with key groups or with enough distinct keys that it may take
a further round, and a `one(q, key)` that can read its key again (`verifyMissing`). The returning writes are always
marked. `list`, `stream`, `one`, `first`, a keyset `page`, a `[count]` line, a `page` with `ONLY_COUNT` and `count`
are one statement and are never marked. The key count is an estimate: a query or write binding very many values of its
own can split fewer keys without a mark.

=== "Plain JPA"

    ```java
    CallRecorder recorder = CallRecorder.create();
    ModelQueryExecutor<CustomerEntity> executor = recorder.wrap(CustomerEntity.class, plainExecutor, em);

    // Calls executed by application or test code are recorded:
    executor.first(CustomerQueries.NEXT_PENDING.withLock(RowLock.exclusive()));

    // Replay the recorded calls against all targets:
    PortabilityCheck.of("shop", ModelQueryConfig.defaults())
            .targets(Target.of(DatabaseVendor.H2), Target.of(DatabaseVendor.POSTGRESQL, "16.4"))
            .replay(recorder.calls())
            .assertPortable();
    ```

=== "Spring repository"

    ```java
    // Register a ModelQueryExecutorDecorator bean to record calls from every repository:
    @Configuration(proxyBeanMethods = false)
    static class TestRecordingConfig {
        @Bean
        CallRecorder recorder() {
            return CallRecorder.create();
        }

        @Bean
        @Order(1)
        ModelQueryExecutorDecorator recording(CallRecorder recorder) {
            return new ModelQueryExecutorDecorator() {
                @Override
                public <E> ModelQueryExecutor<E> decorate(ModelQueryExecutor<E> executor, ExecutorContext<E> ctx) {
                    return recorder.wrap(ctx.rootEntity(), executor, ctx.entityManager());
                }
            };
        }
    }

    // Repository calls made during test execution are recorded:
    customerRepository.findFirst(CustomerQueries.NEXT_PENDING.withLock(RowLock.exclusive()));

    // Replay recorded calls on the declared targets using the booted unit:
    PersistenceUnitInfo unit = ((EntityManagerFactoryInfo) emf).getPersistenceUnitInfo();
    PortabilityCheck.of(unit, ModelQueryConfig.defaults().targetVendors("postgresql", "h2"))
            .properties(emf.getProperties())
            .replay(recorder.calls())
            .assertPortable();
    ```

## Vendor error matrix

The table below lists every feature whose built-in `VendorProfile` or Hibernate dialect raises an error on specific
databases. `OTHER` is the conservative profile used when no profile is registered for the detected database (including
MariaDB, Oracle, SQL Server, and unrecognised databases; see [Vendor notes](vendors.md)). Unless noted as runtime-only,
every refusal happens before any SQL statement runs and is caught offline by `PortabilityCheck`.

| Feature | H2 | PostgreSQL | MySQL | `OTHER` (MariaDB, …) |
|---|---|---|---|---|
| [`RowLock.exclusive(NO_WAIT)` / `SKIP_LOCKED`](row-locks.md) | **`MQ4010`** on Hibernate 6.6; OK on 7.x | OK | OK | Dialect-dependent (`MQ4010` if unrendered) |
| [`RowLock.shared(NO_WAIT)` / `SKIP_LOCKED`](row-locks.md) | **`MQ4010`** | OK | OK | Dialect-dependent (`MQ4010` if unrendered) |
| [`stream(...)` outside a transaction](queries.md) | OK | **`MQ2101`** (via `callOutsideTransaction`) | OK | OK |
| [Keyset over `NULL` key without `nullsFirst()`/`nullsLast()`](paging-export.md) (`HONOUR_NULL_PRECEDENCE`, no provider default) | OK | OK | OK | **`MQ2202`** at runtime on `NULL` row (`FAIL` mode raises `MQ2202` on all vendors) |
| [Single `in` / `notIn` filter over `maxBindParameters()`](filters.md) | **`MQ1306`** (> 100,000) | **`MQ1306`** (> 65,535) | **`MQ1306`** (> 65,535) | **`MQ1306`** (> 2,000) |
| [Statement or keyset + worst cursor over `maxBindParameters()`](filters.md) | **`MQ1307`** (> 100,000) | **`MQ1307`** (> 65,535) | **`MQ1307`** (> 65,535) | **`MQ1307`** (> 2,000) |
| [`HibernateOperators.ilike`](custom-operators.md) | OK | OK | **`MQ4015`** | **`MQ4015`** |
| [`regexMatch`, `arrayContains`, `arrayOverlaps`, `jsonbContains`, `fullTextMatch`](custom-operators.md) | **`MQ4015`** | OK | **`MQ4015`** | **`MQ4015`** |
| [`Expr.nextval` in `select` or write `setExpression`](subqueries-expressions.md) | OK | OK | **`MQ1509`** | **`MQ1509`** |
| [`Agg.firstBy` / `@Aggregate(fn = FIRST_BY)`](grouped-queries.md) | OK | OK | **`MQ4015`** | **`MQ4015`** |
| [`@SourceModel`, `joinSource`, or entity join anchored on a joined source](source-models.md) (`CTE`, `RECURSIVE`, `WINDOW`, `UNION`, `INTERSECT`, `EXCEPT`) | OK | OK | OK | **`MQ4015`** |
| [Recursive source or joined walk over a composite `@PrimaryKey`](source-models.md) | **`MQ4015`** | OK | OK | **`MQ4015`** |
| [Reading a recursive source through another source](source-models.md) | **`MQ4018`** before 2.3; OK on 2.3+ | OK | OK | **`MQ4015`** |
| [Recursive source with `maxDepth > 998`](source-models.md) (`maxDepth + 2 > maxRecursionDepth()`) | OK | OK | **`MQ4015`** | **`MQ4015`** |
| [Returning writes (`updateReturning`, `deleteReturning`, `insertReturning`)](bulk-writes.md) | OK | OK | **`MQ4011`** | **`MQ4011`** |
| [`onConflict(...)` without `.anyUniqueKey()`](inserts.md#anyuniquekey) | OK | OK | **`MQ1804`** | **`MQ1804`** |
| [`onConflict(...).doNothing()`](inserts.md#donothing) (with `.anyUniqueKey()` where required) | **`MQ1804`** on Hibernate 6.6; OK on 7.x | OK | OK | OK on MariaDB; **`MQ1804`** on 6.6 `MERGE` dialects |
| [`onConstraint(name)`](inserts.md#onconstraint-and-the-arbiter-where) | **`MQ1804`** | OK | **`MQ1804`** | **`MQ1804`** |
| [Conflict arbiter `onConflict(...).where(...)`](inserts.md#onconstraint-and-the-arbiter-where) | **`MQ1804`** | OK | **`MQ1804`** | **`MQ1804`** |
| [`doUpdate(...).where(...)` reading 2+ assigned columns](inserts.md#conflictupdatewhereonassignedcolumns) (with `conflictUpdateWhereOnAssignedColumns(true)`) | OK | OK | **`MQ1804`** | **`MQ1804`** |
| `PortabilityCheck` offline boot (`Target.of(vendor)`) | OK | OK | OK | OK on `MARIADB`; **`MQ4013`** on `ORACLE`, `SQLSERVER`, `OTHER` |

Checks that depend on the persistence provider or entity mapping rather than the database vendor fail on every target
alike: `MQ4012` when a target or factory vendor is outside `targetVendors`, `MQ4010` and `MQ4011` on a root entity
mapped to multiple tables, `MQ4009` and `MQ4014` when a required `ProviderSupport` renderer is absent (or disabled by
`hibernate.jpa.compliance.query=true`), and `MQ4016` on an unsupported [inheritance `treat`](inheritance-roots.md)
site. Hibernate also refuses `deleteReturning` with `MQ4011` when any entity in the hierarchy uses `@SoftDelete`
or a separate collection table. See [Diagnostics](diagnostics.md) for every code.

## A fast net, not a database

The dry run is a fast check in the unit-test phase. It does not replace running your tests on the databases that
matter, with Testcontainers, for example. It cannot decide:

- **what the database refuses:** an unknown function or sequence, a missing partial index or named constraint for a
  conflict arbiter, SQL the server version rejects, a driver URL setting such as MySQL's `useCursorFetch`;
- **what depends on data:** `NULL` keyset keys (`MQ2201`, `MQ2202`), a nullable column mapped as non-null, `in` lists
  longer than the values the call was given, and an `Optional.empty()` branch the call did not take (add a second call
  for it);
- **statements after the first:** export pages after the first, the second primary-key-first step, each later round
  of a chunked write, and a child load's further key-group rounds. The checks the library runs up front for these are
  covered; the SQL itself is not;
- **other Hibernate lines and providers** than the one on the test class path.

The library's own suite runs the dry run on H2, PostgreSQL and MySQL on both Hibernate lines with no container, and
checks that it reproduces every vendor-dependent refusal the live suite asserts, and that the statements it reaches
equal the SQL the live suite captured on a real database.
