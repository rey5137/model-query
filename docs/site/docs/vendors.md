# Vendor notes

The library is vendor-aware for the databases it is tested on and conservative for the rest. A **vendor profile**
holds the database-specific facts the engine needs: how to stream, which limits to respect, how NULLs sort. The profile
is resolved once per `EntityManagerFactory` and logged once at `INFO` with how it was resolved, because a wrong profile
gives correct-looking results with the wrong limits.

## Support tiers

| Tier | Database | Versions | Tested |
|---|---|---|---|
| 1 | H2 | 2.2+, native mode; 2.3.232 recommended | 2.5.252 every PR; 2.2.224 nightly |
| 1 | PostgreSQL | 14, 15, 16, 17 | 17 every PR; 14 to 17 nightly |
| 1 | MySQL | 8.0.31, 8.4 | 8.4 every PR; 8.0.31 and 8.4 nightly |
| 3 (community) | Oracle, SQL Server, others | | profile contributions welcome |

A Tier-1 release needs the whole compatibility suite to pass on every Tier-1 version. A Tier-3 profile is
community-supported and never gates a release.

## What a profile decides

| Concern | H2 | PostgreSQL | MySQL |
|---|---|---|---|
| Streaming | positive fetch size | positive fetch size; the driver uses a cursor only when **autocommit is off**, so run in a transaction | `row-by-row` by default, or cursor fetch by configuration |
| Query timeout | `jakarta.persistence.query.timeout` | the same | the same |
| `IN` list size (soft limit) | 10 000 | 10 000 | 10 000 |
| Bind parameters (max) | 100 000 | 65 535 | 65 535 |
| NULLs in ascending order | first | **last** | first |
| Explicit `NULLS FIRST/LAST` | native | native | emulated by Hibernate |
| Target table in an `UPDATE`/`DELETE` sub-query | yes | yes | **no** (error 1093); such writes run key-first |

The streaming fetch size reaches the driver through the provider's `ProviderSupport`, which opens the stream itself:
`model-query-hibernate` for Hibernate. Without one, the library sets none, so the driver's default applies, which on
PostgreSQL and MySQL reads the whole result into memory, and the first `stream` on each `EntityManagerFactory` logs a
warning saying so.

Longer `IN` lists are split into chunks automatically. One filter with more values than the bind-parameter limit fails
with `MQ1306` when the query is built, and a statement whose values only together pass it fails with `MQ1307` before it
runs. Only the key lists the library builds itself, for primary-key-first paging and bulk writes, are spread over
several statements, each holding the largest power of two of keys within the limits, so Hibernate's
`hibernate.query.in_clause_parameter_padding` cannot push one over.

See the [vendor error matrix](portability.md#vendor-error-matrix) for every feature that raises an error per database
vendor.

## How the vendor is detected

1. `ModelQueryConfig.vendor(...)` or `modelquery.vendor`, if set. Nothing is detected.
2. With `model-query-hibernate` on the classpath, the Hibernate dialect. This needs no connection and is correct per
   `EntityManagerFactory`, so an application with several datasources on different databases resolves each one.
3. Otherwise `DatabaseMetaData#getDatabaseProductName()`, read once per factory from the factory's
   `jakarta.persistence.nonJtaDataSource` property.

Both ways assume a genuine PostgreSQL, MySQL, MariaDB or H2 server. A wire-compatible one, such as CockroachDB, is
detected as the database it imitates: set `ModelQueryConfig.vendor(DatabaseVendor.OTHER)` for it.

An unrecognised database, or a recognised one without a profile (MariaDB, Oracle, SQL Server), resolves to the
`OTHER` profile. It is deliberately conservative: fetch size 500, `IN` lists of 1 000, 2 000 bind parameters, unknown
null ordering and no target table in sub-queries. Under `OTHER`, keyset paging over a nullable column without explicit
null precedence is refused. If your database is one of the Tier-1 vendors but resolves to `OTHER`, add
`model-query-hibernate` or set the vendor explicitly.

## Declaring target vendors

An application can declare the databases it is meant to run on. A factory on any other database then fails before
its first query with `MQ4012`, instead of running with another vendor's limits and SQL. Nothing is checked until a
list is declared.

=== "Plain JPA"

    ```java
    ModelQueryConfig config = ModelQueryConfig.defaults()
            .targetVendors(DatabaseVendor.POSTGRESQL, DatabaseVendor.H2);
    config.checkTargets(entityManagerFactory);   // optional: fail at bootstrap, not at the first executor
    ModelQueryExecutor<Order> executor = ModelQueryExecutor.create(em, Order.class, config);   // checks too
    ```

=== "Spring repository"

    ```yaml
    modelquery:
      target-vendors: postgresql, h2   # every EntityManagerFactory bean is checked at startup
    ```

- The vendor checked is the one configured with `vendor(...)` or detected as above, not the profile's. MariaDB is
  therefore a valid target although it uses the `OTHER` profile, `OTHER` passes only when it is listed, and an
  explicit `vendor(...)` outside the list fails too.
- The message names the factory (by its session factory name where the provider reports one, `ProviderSupport.factoryName`), its vendor, how the vendor was found and the list.
- `targetVendors(String...)` takes the names a property carries, matched as `modelquery.vendor` is; an unknown name is
  `MQ4001`. An empty `Collection` or name list is `MQ4003`: leave the list undeclared to check nothing.
- The list is a fact about your application, not about the database, so it is not part of a `VendorProfile`.

## Hibernate bulk deletes

On any vendor, a multi-table bulk delete fails with `MQ4022` before any SQL if the installed Hibernate
version repeats a mapping sub-query during cleanup. Normally the same check covers enabled filters.
With `commitEachChunk()`, the caller's session flushes first if it has joined a transaction. Each chunk
then checks its own filters before issuing SQL. Earlier chunks stay committed if a filter prevents the
next chunk from running. See [Deletes](bulk-writes.md#deletes).

## H2

H2 before 2.3 cannot reliably read a recursive source through another source. Those queries, including a joined
grouped source over a recursive walk, fail before execution with `MQ4018`. A checked `tree(...)` read,
including a directly joined tree, fails before SQL with `MQ4019` when H2 is older than 2.3 or its version is unknown.
The derived-read check runs first. Plain `recursive(...)` walks need no checked-tree support.

On H2 2.2.224, moving node 200 under node 2 made it reachable twice and triggered `MQ2703`. Detaching node 2
silently dropped nodes 2, 4 and 5 from a single list or count statement at both READ COMMITTED and REPEATABLE READ.
Upgrade to H2 2.3.232 or later.

If Hibernate JDBC metadata access is disabled, set `jakarta.persistence.database-product-version` or keep metadata
access enabled: otherwise Hibernate reports its H2 dialect minimum and may refuse a newer database.

- **Custom operators.** `HibernateOperators.ilike(LikeMode)` is served; the other catalogue operators are refused
  with `MQ4015` (R-VND-23). See [Custom operators](custom-operators.md).
- **Keep H2's default null ordering.** With `DEFAULT_NULL_ORDERING` set to anything else, Hibernate's H2 dialect
  assumes NULLs sort smallest and leaves an explicit `nullsFirst()`/`nullsLast()` bare where it is needed. NULLs are
  then misplaced, and keyset paging may skip them even with explicit precedence. The library cannot detect this without
  a connection.

## PostgreSQL

- **Driver version.** The limit of 65 535 bind parameters needs pgjdbc 42.4.0 or later; older drivers stop at 32 767.
- **Custom operators.** The Hibernate catalogue serves `ilike`, `regexMatch`, `arrayContains`, `arrayOverlaps`,
  `jsonbContains` and `fullTextMatch` (R-VND-23). The array operators take boxed
  arrays (`Integer[]`, not `int[]`, D-172). See [Custom operators](custom-operators.md) for index advice
  and the generic-plan caveat. Regex `~` (`regexMatch`) and `ILIKE` on a column with a nondeterministic collation
  raise a database error; choose a deterministic collation for those operations.
- **Streaming needs a transaction.** The PostgreSQL driver only uses a cursor when autocommit is off. Outside a
  transaction, `stream` fails fast with `MQ2101` instead of buffering the whole result. With Spring Data, the
  repository opens a read-only transaction for you, so this mostly guards plain-JPA code.
- Text comparison is **case-sensitive** and follows column collation. `likeIgnoreCase` lower-cases the column and the
  value; a database whose `lower()` folds only ASCII, such as PostgreSQL with `C` collation, can disagree on non-ASCII
  text, and the filter needs a functional index to be fast.
- NULLs sort **last** in ascending order. Keyset paging over a nullable column therefore wants an explicit
  `nullsFirst()` or `nullsLast()`.

## MySQL

- **Custom operators.** None of the Hibernate catalogue operators is served; the vendor check refuses them with
  `MQ4015`, before any statement (R-VND-23). See [Custom operators](custom-operators.md).
- **Streaming default (`row-by-row`).** MySQL streams with `fetchSize = Integer.MIN_VALUE` by default. It is the
  fastest mode, but it **holds the connection until the whole result has been read and blocks other statements on
  that connection** until then. This is why keyset `export`, which runs a short query per page, is the recommended way
  to read large results. If blocking the connection does not suit you, switch to cursor fetch.
- **Cursor fetch.** Set `modelquery.mysql.streaming-mode=cursor-fetch` (or
  `ModelQueryConfig.mysqlStreamingMode(MysqlStreamingMode.CURSOR_FETCH)`) and add **`useCursorFetch=true` to the JDBC
  URL**. The library cannot set the URL for you: without it, Connector/J ignores the fetch size and buffers the whole
  result. Cursor fetch uses `modelquery.stream.fetch-size` and does not block the connection. The mode is read once when
  the profile is created; it is never decided per query.
- **Timeouts.** `jakarta.persistence.query.timeout` becomes `Statement.setQueryTimeout`, which has one-second
  granularity, so a sub-second timeout is rounded up. Connector/J cancels a query by opening a second connection to run
  `KILL QUERY`, which costs one extra connection per cancelled query. Count this in your pool size if your timeouts are
  short.
- **`*_ci` collations are case-insensitive**, so `eq` matches `'a'` and `'A'`.
- NULLs sort **first** in ascending order, and explicit `NULLS FIRST/LAST` is emulated by Hibernate with an `ISNULL`
  sort key.
- **Time comparisons in `having`.** On a `TIME(6)` column, MySQL can miss a group in
  `having min(time_column) = ?` even when the bound time and the minimum are the same whole second.
- **Bulk writes and error 1093.** MySQL cannot read the table being updated in a sub-query. When a bulk write's filter
  needs a join, goes through inheritance, or has an `exists(...)` reading the root's table, even through another entity
  mapped to it, the library selects the matching keys first and writes them in chunks. A change to a joined row
  between the two steps is not re-checked; `ChunkOptions.lockKeys()` selects the keys with a pessimistic write lock,
  which on MySQL also reads current rows instead of the transaction's snapshot. Telling two entities on one table apart
  needs `model-query-hibernate`, which reports the tables each entity reads, joined supertables and secondary tables
  included; without it, such a write fails with error 1093.
  See [custom predicates in `exists`](filters.md#custom-predicates-in-exists) for writes that now read the target table.

## What the library leaves to the database

These are not abstracted, and the library never silently emulates them:

- **String comparison and case sensitivity** follow the column's collation: MySQL `*_ci` is case-insensitive, PostgreSQL
  is case-sensitive.
- **JSON, array and enum column types** follow your entity mapping.
- **Boolean storage and date/time precision** follow Hibernate and the JDBC driver. Time zones follow
  `hibernate.jdbc.time_zone`.
- **A default null ordering configured on the provider.** Hibernate's `hibernate.order_by.default_null_ordering` is only
  honoured with `model-query-hibernate`. Without it, the library logs a warning once at startup when it sees the
  setting; add the module, or give your nullable keyset columns explicit null precedence.

If a use case needs uniform behaviour across databases, ask for it explicitly: for example use `eqIgnoreCase`
and an index, instead of relying on a collation.
