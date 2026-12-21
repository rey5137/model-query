# Hot paths

## What a read costs

The measurements below are medians on PostgreSQL 16 with Hibernate 6.6 / 7.4, in that order. The dataset models
a year of point-of-sale activity: stores, terminals, cashiers, about 86,000 sales and 3–6 lines per sale. The small
"today" read returns about 50 rows with one join and two filters. These timings describe that dataset, rather than
a latency guarantee for other queries or databases.

Compared with Spring's `JdbcClient` running the same SQL, the executor adds tens of microseconds to the small read:
0.71 / 0.71 ms becomes 0.74 / 0.75 ms. A `page` with a separate count runs two statements and adds about 0.3 ms
over the equivalent JDBC calls.

`buildQuery` takes about 3 µs on the small read. Building a query per call is fine; an immutable `ModelQuery` can
also be shared when its definition is fixed. There is no compiled or cached query API, and these measurements show
no need for one.

On Hibernate 7.4, enabling `hibernate.criteria.plan_cache_enabled` produced zero cache hits in 100 calls for
model-query's queries, including a test that reused the same criteria tree. Enabling it bought no saving in these
measurements.

## Startup cost

On Hibernate 7.4, the first pass cost about 17–19 ms extra per definition at 10 definitions. That fell to
2.8–2.9 ms at 100 and 1.4–1.5 ms at 500. The 2 ms target was met only at 500. Class loading accounted for
much of the fixed cost. Constructing executors took about 40 ms per fork.

These measurements cover a mix of paged reads with joins, keyed children, enrichment and filters over 20 entities.
Each point used 20 fresh JVMs on one JDK 21 machine. After seeding, the first pass constructed executors and
definitions and ran each definition once. The second reused them with a cleared persistence context. The premium
is the median paired difference divided by the definition count. It includes Hibernate query compilation, JIT
and connection and database cache effects.

The incremental first-pass time per definition from 100 to 500 divided by that from 10 to 100 was **0.60 on H2**
and **0.88 on PostgreSQL 17**. Both met the 1.5 limit for this workload and range.

Select `startup` in the manual Reference benchmarks workflow, or run from the repository root with a fresh
output directory. Use `pg` for PostgreSQL 17 with Docker. The last two arguments default to all three sizes
and 20 forks. A single size gives a premium only. Full runs write the slope ratio and paired results to
`paired.json` and class counts to `classes.json`.

If the Hibernate 7.4 slope ratio is inconclusive, repeat once with 40 forks in a fresh directory.
Set `startup_rerun` to `h2`, `pg` or `both` for the inconclusive databases only. Leave it at `none` for a first run.
Locally, pass `--rerun` before the output directory and omit the size and
fork arguments. A second inconclusive result counts as a miss.

```bash
bench=model-query-tck/src/test/java/com/rey/modelquery/tck/benchmarks/startup
bash "$bench/run-startup.sh" target/startup-h2 7.4 h2 10,100,500 20
```

## Large flat reads

Since 0.11.0, `list` maps each tuple straight to its model. Since 0.17.0 this includes `list` with a fetch plan and
each of its child reads. Paging, export, single-row reads and calls watched by a [select audit](select-audit.md) or a
`CallRecorder` keep the general mapping path. The choice is automatic; SQL, results and the public API are unchanged.

The large read projects all 86,000 sales into 12 columns: numbers, strings, timestamps, decimals and an enum read
through a converter.

| Read path | Hibernate 6.6 | Hibernate 7.4 |
|---|---|---|
| `JdbcClient` + `RowMapper` | 76.2 ms | 77.8 ms |
| Hibernate tuples read by index | 87.6 ms | 105.9 ms |
| model-query `list`, since 0.11.0 | 92.2 ms | 107.9 ms |
| model-query `list`, before 0.11.0 | 193.5 ms | 203.2 ms |

The direct mapping path is within a few milliseconds of Hibernate's tuple path. Allocation per call falls from
393 / 429 MB to 109 / 155 MB.

Use `JdbcClient` for very large flat reads where saving the last roughly 15–30% of read time matters, or for SQL
model-query cannot express. For ordinary lists, choose a limit that fits the caller's needs; `list` holds the result
in memory.

=== "Plain JPA"

    ```java
    List<OrderView> rows = executor.list(query, Limit.of(100));
    ```

=== "Spring repository"

    ```java
    List<OrderView> rows = orders.findAll(query, Limit.of(100));
    ```

## Fetch plans

A [fetch plan](fetch-plans.md) reads the parents in one statement, then each child level in rounds of `in (...)`
statements keyed on the child's foreign-key column. Since 0.17.0, a child keyed on the id of a plain to-one join reads
that column without joining back to the parent, so the database can use the index on it.

The measurement reads all 86,140 sales with their 387,653 lines into nested models. These figures are Hibernate 7.4
only:

| Read path | Time | Allocation |
|---|---|---|
| JDBC, two hand-written statements | 357 ms | 467 MB |
| JPQL projection with a second `in` query, composed by hand | 435 ms | 636 MB |
| model-query `list` with a fetch plan | 568 ms | 675 MB |
| JPQL flat join, grouped by hand | 803 ms | 757 MB |
| Entities with `JOIN FETCH` | 1,692 ms | 880 MB |

The first page of 100 sales with their lines takes 1.8 ms with JDBC, 2.5 ms with the JPQL projection, 3.7 ms with
model-query and 18.7 ms with `JOIN FETCH`. In 0.16.0 the full read took about 1.5× the JPQL projection; in 0.17.0 it
takes about 1.3×.

For pages and reports of a few thousand parents the difference is a few milliseconds. For a read of
every row where saving up to about a third of the read time matters, write the two statements by hand. For exports,
use keyset export below.

## Large exports

Use [`keyset()` for large exports](paging-export.md#keyset-export). An offset loop re-reads earlier rows as the
offset grows. Keyset export resumes after the last row seen and runs short queries with bounded memory. See the
[export examples and consistency requirements](paging-export.md#export).

[`stream`](paging-export.md#stream) is available for one pass inside a single transaction. It holds the connection
for that pass; prefer keyset export for millions of rows.
