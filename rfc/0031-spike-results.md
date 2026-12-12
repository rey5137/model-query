# RFC 0031 acceptance spike

S1 exercises key discovery and key-pair rendering. The fixtures and assertions are in
`KeyDiscoveryExecutionTest`, `EntityKeyChecksTest`, and `KeyJoinExecutionTest`.

## Step 1 — key discovery

| Database | Hibernate 6.6.58.Final | Hibernate 7.4.14.Final |
| --- | --- | --- |
| H2 | Pass; XML natural id absent | Pass; XML natural id present |
| PostgreSQL 14 | Pass; XML natural id absent | Pass; XML natural id present |
| PostgreSQL 17 | Pass; XML natural id absent | Pass; XML natural id present |
| MySQL 8.0 | Pass; XML natural id absent | Pass; XML natural id present |
| MySQL 8.4 | Pass; XML natural id absent | Pass; XML natural id present |

- An annotated natural id appears as `NATURAL_ID` in Hibernate and in generated query metadata. Portable reflection
  has no natural-id annotation. The Hibernate XML fixture declares a natural id and a unique basic column under
  `metadata-complete`. Reflection and the processor read the Java declarations, including its annotation-only key.
  Hibernate reports the XML column and drops that annotation-only key. The generated join works when the SPI has no
  answer and raises `MQ1911` with both views when Hibernate supplies the effective keys.
- A plain `@Column(unique = true)` and the unique column added by an embedded `@AttributeOverride` are recognised
  by all three discovery paths. An override that removes `unique` removes the evidence for that embedded path.
- An explicit `@Table` constraint or unique index resolves in all three paths. For the corresponding implicit
  column names, Hibernate resolves the key from physical bindings. Portable reflection and the processor require
  explicit column names. The processor and runtime reject a partial composite key. The portable probe supplies
  the full key in reverse declaration order. On a `JOINED` target, the constraint or index matches columns on
  its own table. An identically named column on the parent table provides no evidence for that constraint.
- Hibernate reports separate covers for basic attributes that share a physical column, including read-only aliases.
  A composite cover still needs one attribute for each distinct column. Two implicit boot keys on the same
  column retain their original name lookups after the integrator captures their evidence.
- A `SINGLE_TABLE` subclass with `@Table` fails Hibernate bootstrap. The rejection test registers the subclass
  through an explicit XML mapping that retains its Java `@Table`. A separate metadata-complete mapping of the
  same class supplies an empty key list. Reflection and the processor refuse the subclass table as evidence.
  For `TABLE_PER_CLASS`, the provider reports an empty list on the non-leaf union. Reflection requires a
  metamodel that establishes the target is a leaf. The processor refuses the target when a descendant is visible.
- The processor refuses mixed pairs and an explicit `uniqueness` on an id join. An assertion bypasses discovery,
  records `ASSERTED` for inspection, and still requires distinct, type-matched basic non-id attributes. Every
  path rooted at an embedded id is an id path.

Both Hibernate lines use the same accessors:

- `SessionFactoryImplementor.getMappingMetamodel()` → `getEntityDescriptor(Class)` → `getNaturalIdMapping()`.
  `NaturalIdMapping.getNaturalIdAttributes()` and `isMutable()` provide the paths and mutability. Embeddables use
  `getEmbeddableTypeDescriptor()`, `getNumberOfAttributeMappings()`, and `getAttributeMapping(int)`.
- `Integrator.integrate(Metadata, BootstrapContext, SessionFactoryImplementor)` captures
  `Metadata.getEntityBindings()` and `PersistentClass.getPropertyClosure()`. Physical bindings come from
  `Property.getValue()`, `BasicValue.getSelectables()`, and `Table.getColumn(Column)`. Key evidence comes from
  `Column.isUnique()`, the boot `Table.uniqueKeys` field, and `Table.getIndexes()` with `Index.isUnique()`.
  Both versions clean the boot map in `Table.getUniqueKeys()`. The integrator reads the field without changing it
  and the SPI returns no provider answer if the field is inaccessible. Constraints and indexes expose their
  columns through `getColumns()`.

## Step 2 — rendering

| Database | Hibernate 6.6.58.Final | Hibernate 7.4.14.Final |
| --- | --- | --- |
| H2 | Pass | Pass |
| PostgreSQL 14 | Pass | Pass |
| PostgreSQL 17 | Pass | Pass |
| MySQL 8.0 | Pass | Pass |
| MySQL 8.4 | Pass | Pass |

The rendering test compares native SQL with column- and source-anchored `LEFT` and `INNER` list queries and
counts. It also compares generated queries with a `when` condition, a chain, a nested `@Join(entityJoin)` whose
presence uses its primary key, and a source-anchored `INNER` join. The fixture includes null and orphan anchors.
For executor paths, the SQL probe checks the key equality in the `ON` clause of each statement and compares the
returned rows with native SQL. It covers offset and keyset pages, every page of offset and keyset exports, list,
stream, `first`, both `one` overloads, `byKeys`, both primary-key-first statements, and the parent and child reads
for both plain and through fetch-plan children. The child probes use programmatic definitions because the
processor's existing MQ3039 rule rejects entity joins in generated child models.
On H2, replacing the second primary-key-first statement's captured key equality with `1=1` failed the
statement-2 `ON` assertion.
Steps 3 and 5 cover the match-count guard.

Each database and Hibernate version ran five discovery cases and four rendering cases. Run the two matrix test
classes from the repository root:

```sh
./mvnw -q verify -pl model-query-tck -am \
  -Dtest='KeyDiscoveryExecutionTest,KeyJoinExecutionTest' -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtck.differential=true -Dtck.differential.vendors='H2,PostgreSQL 14,PostgreSQL 17,MySQL 8.0,MySQL 8.4'
```

For Hibernate 7.4, add `-Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0`.

## Step 3 — violated key (AC-SRC-73)

`KeyJoinExecutionTest` seeded two `Sku` rows with one code and required `MQ2213` on the first affected statement:

- Row reads through list, stream, first, both one overloads, by-keys, offset and resumed keyset pages, and export.
  The tests exercise orders that read the joined side, descending and nullable sort keys, page sizes 1 and 2,
  selected and customized to-many joins, and a model without a primary key. A keyset page over a customizer's
  filter-only to-many join returns each line once on valid keys and raises `MQ2213` before its dedup on a duplicate.
  A second keyset case declares a model key three lines share: the page keeps the clean first line and drops a
  later one whose key is violated, and still raises `MQ2213`, so the guard reads every copy before the dedup.
- Each primary-key-first step, the fetch parent, and both through and plain child loads. The tests isolate the
  offending statement so a check in another phase cannot satisfy the assertion.
- Counts, page totals, inline counts, and grouped counts, both windowed and counted client-side. The inline case
  places the offending key outside the page. The client-side case reads its groups in group-key order, so a clean
  group comes first and the violated one later.
- Grouped content and export, a whole-set aggregate, and `firstBy` where served by the vendor. The grouped fixture
  leaves the `LEFT` key join unread by the user projection, and the diagnostic includes the group key.

The PostgreSQL stream cases require an active transaction under R-PRF-03. The initial 6.6 run hit `MQ2101` in
both the violated-key and trusted-shape stream tests. Both tests now use the same transaction setup as the stream
rendering test. All four violated-key cases passed on each combination in step 5.

## Step 4 — cost

The fixed claim missed on Hibernate 7.4.14.Final. The 1.25× median bound was exceeded in 5 of 6 timing comparisons
at 50 SKUs, 5 of 6 at 10,000 and 4 of 6 at 100,000. Count and export missed on both servers at every size.
PostgreSQL 14 and 17 used sequential scans for the guard at 50 SKUs and unique-index probes at both larger sizes.

Each fixture uses the RFC 0029 scale of 387,653 sale lines. The 50-SKU repeat keeps the original POS distribution.
At 10,000 and 100,000 SKUs, consecutive sale-line ranks cycle through the full catalogue. Each line pairs with
the same SKU by unique `code` for GUARDED and TRUSTED and by primary key for ID. The tables and unique index
are seeded and committed before statistics are collected. The transaction commits again after `ANALYZE`.

Page returns 50 lines and probes for a next page without running the count. Count visits the full input. Export
groups the input by SKU and sends the groups to the sink. The JDBC fetch size is 1,000. The export page limit is
1,000, 10,001 or 100,001 so one statement can return every group at each scale. Preflight compares rows across
the three forms, compares TRUSTED and ID after normalizing the paired column, and compares GUARDED with TRUSTED
after removing the page's guard and diagnostic projections or the count/export guard maximum.
Before the GUARDED comparison was added, the extra-join regression failed because a planted cross join passed
preflight. The same regression now passes and also checks changes to ordering, the limit and the join predicate.

JMH uses one thread, four fresh JVM forks per route and form, three two-second warmup iterations and four
two-second measurement iterations per fork. The median uses the 16 measurement iteration means in ms/op.
The servers and catalogue sizes ran sequentially in local Testcontainers with OpenJDK 21.0.8 on macOS x86-64.
The fixed bound is 1.25× for GUARDED/TRUSTED on each route on PostgreSQL 17 and MySQL 8.4 with Hibernate
7.4.14.Final. The one-sided 99.9% Welch upper ratio uses one mean per independent fork for reference.
The ratio is unbounded when the TRUSTED mean's one-sided lower limit is at or below zero.

### Median timings

#### 50 SKUs

| Run | Server | Route | GUARDED ms/op | TRUSTED ms/op | ID ms/op | Guarded/Trusted | At most 1.25× | Guard plan |
|---|---|---|---:|---:|---:|---:|---|---|
| Repeat | PostgreSQL 17.11 | Page | 1.425 | 1.139 | 1.085 | 1.2516× | Miss | Sequential scan |
| Repeat | PostgreSQL 17.11 | Count | 732.486 | 31.427 | 24.630 | 23.3072× | Miss | Sequential scan |
| Repeat | PostgreSQL 17.11 | Export | 1,033.597 | 59.354 | 50.867 | 17.4140× | Miss | Sequential scan |
| Repeat | MySQL 8.4.13 | Page | 2.258 | 2.065 | 1.984 | 1.0937× | Pass | `eq_ref` |
| Repeat | MySQL 8.4.13 | Count | 484.186 | 233.985 | 166.255 | 2.0693× | Miss | `eq_ref` |
| Repeat | MySQL 8.4.13 | Export | 663.003 | 367.292 | 194.152 | 1.8051× | Miss | `eq_ref` |
| Original | PostgreSQL 17.11 | Page | 0.950 | 0.763 | 0.735 | 1.244× | Pass | Sequential scan |
| Original | PostgreSQL 17.11 | Count | 742.233 | 30.801 | 24.161 | 24.097× | Miss | Sequential scan |
| Original | PostgreSQL 17.11 | Export | 1,030.703 | 58.546 | 49.573 | 17.605× | Miss | Sequential scan |
| Original | MySQL 8.4.13 | Page | 2.701 | 2.112 | 1.958 | 1.279× | Miss | Unique-index probe |
| Original | MySQL 8.4.13 | Count | 490.714 | 232.044 | 121.433 | 2.115× | Miss | Unique-index probe |
| Original | MySQL 8.4.13 | Export | 657.548 | 364.792 | 183.913 | 1.803× | Miss | Unique-index probe |

#### 10,000 SKUs

| Server | Route | GUARDED ms/op | TRUSTED ms/op | ID ms/op | Guarded/Trusted | At most 1.25× | Guard plan |
|---|---|---:|---:|---:|---:|---|---|
| PostgreSQL 17.11 | Page | 2.005 | 2.346 | 3.345 | 0.8550× | Pass | Index-only probe |
| PostgreSQL 17.11 | Count | 516.291 | 38.254 | 27.820 | 13.4965× | Miss | Index-only probe |
| PostgreSQL 17.11 | Export | 653.334 | 98.608 | 70.605 | 6.6256× | Miss | Index-only probe |
| MySQL 8.4.13 | Page | 3.860 | 2.146 | 1.926 | 1.7984× | Miss | `eq_ref` |
| MySQL 8.4.13 | Count | 864.532 | 407.732 | 169.193 | 2.1203× | Miss | `eq_ref` |
| MySQL 8.4.13 | Export | 1,067.052 | 588.829 | 302.684 | 1.8122× | Miss | `eq_ref` |

#### 100,000 SKUs

| Server | Route | GUARDED ms/op | TRUSTED ms/op | ID ms/op | Guarded/Trusted | At most 1.25× | Guard plan |
|---|---|---:|---:|---:|---:|---|---|
| PostgreSQL 17.11 | Page | 1.033 | 0.970 | 0.962 | 1.0650× | Pass | Index-only probe |
| PostgreSQL 17.11 | Count | 484.065 | 44.228 | 34.689 | 10.9447× | Miss | Index-only probe |
| PostgreSQL 17.11 | Export | 734.412 | 358.966 | 349.535 | 2.0459× | Miss | Index-only probe |
| MySQL 8.4.13 | Page | 2.363 | 2.122 | 1.872 | 1.1138× | Pass | `eq_ref` |
| MySQL 8.4.13 | Count | 872.962 | 438.635 | 179.953 | 1.9902× | Miss | `eq_ref` |
| MySQL 8.4.13 | Export | 2,135.561 | 872.741 | 517.289 | 2.4470× | Miss | `eq_ref` |

The [Markdown summary](0031-spike-data/summary.md) and [TSV](0031-spike-data/summary.tsv) include the ID ratio and
the informational Welch bounds. Scrubbed JMH samples for the repeat and the larger catalogues are linked below.

- 50 SKUs — [PostgreSQL](0031-spike-data/postgresql-17-skus-50.json), [MySQL](0031-spike-data/mysql-8.4-skus-50.json)
- 10,000 SKUs — [PostgreSQL](0031-spike-data/postgresql-17-skus-10000.json),
  [MySQL](0031-spike-data/mysql-8.4-skus-10000.json)
- 100,000 SKUs — [PostgreSQL](0031-spike-data/postgresql-17-skus-100000.json),
  [MySQL](0031-spike-data/mysql-8.4-skus-100000.json)

The original PostgreSQL run took 9m 19s and the MySQL run took 9m 36s. The 50-SKU page verdict changed on both
servers between the original run and the repeat. Count and export missed on both servers in both runs.
The original scrubbed JMH samples are available for [PostgreSQL](0031-spike-data/postgresql-17.json)
and [MySQL](0031-spike-data/mysql-8.4.json).

### Guard plans

| SKUs | Server | Page guard | Count guard | Export guard | Unique-index probes |
|---:|---|---|---|---|---:|
| 50 | [PostgreSQL 14.25][pg14-50] | Sequential scan | Sequential scan | Sequential scan | 0/3 |
| 50 | [PostgreSQL 17.11][pg17-50] | Sequential scan | Sequential scan | Sequential scan | 0/3 |
| 50 | [MySQL 8.0.34][my80-50] | `eq_ref` | `eq_ref` | `eq_ref` | 3/3 |
| 50 | [MySQL 8.4.13][my84-50] | `eq_ref` | `eq_ref` | `eq_ref` | 3/3 |
| 10,000 | [PostgreSQL 14.25][pg14-10k] | Index-only probe | Index-only probe | Index-only probe | 3/3 |
| 10,000 | [PostgreSQL 17.11][pg17-10k] | Index-only probe | Index-only probe | Index-only probe | 3/3 |
| 10,000 | [MySQL 8.0.34][my80-10k] | `eq_ref` | `eq_ref` | `eq_ref` | 3/3 |
| 10,000 | [MySQL 8.4.13][my84-10k] | `eq_ref` | `eq_ref` | `eq_ref` | 3/3 |
| 100,000 | [PostgreSQL 14.25][pg14-100k] | Index-only probe | Index-only probe | Index-only probe | 3/3 |
| 100,000 | [PostgreSQL 17.11][pg17-100k] | Index-only probe | Index-only probe | Index-only probe | 3/3 |
| 100,000 | [MySQL 8.0.34][my80-100k] | `eq_ref` | `eq_ref` | `eq_ref` | 3/3 |
| 100,000 | [MySQL 8.4.13][my84-100k] | `eq_ref` | `eq_ref` | `eq_ref` | 3/3 |

Both PostgreSQL versions ran the correlated guard subplan 51 times for page and 387,653 times for each of
count and export, at every size. At 50 SKUs each loop selected one row and filtered out 49. At 10,000 and
100,000 SKUs each loop probed `uk_benchmark_key_sku_code` with an equality condition on the outer SKU code.
Both MySQL versions used `eq_ref` on the same unique index at each size. `EXPLAIN ANALYZE` shows the single-row
covering lookup on page and count. The grouped export verdict uses `EXPLAIN FORMAT=JSON`, which places the
dependent guard under `select_list_subqueries`. The cached `mysql:8.0.31` tag reports server version 8.0.34.

[pg14-50]: 0031-spike-data/postgresql-14-skus-50-plans.txt
[pg17-50]: 0031-spike-data/postgresql-17-skus-50-plans.txt
[my80-50]: 0031-spike-data/mysql-8.0.31-skus-50-plans.txt
[my84-50]: 0031-spike-data/mysql-8.4-skus-50-plans.txt
[pg14-10k]: 0031-spike-data/postgresql-14-skus-10000-plans.txt
[pg17-10k]: 0031-spike-data/postgresql-17-skus-10000-plans.txt
[my80-10k]: 0031-spike-data/mysql-8.0.31-skus-10000-plans.txt
[my84-10k]: 0031-spike-data/mysql-8.4-skus-10000-plans.txt
[pg14-100k]: 0031-spike-data/postgresql-14-skus-100000-plans.txt
[pg17-100k]: 0031-spike-data/postgresql-17-skus-100000-plans.txt
[my80-100k]: 0031-spike-data/mysql-8.0.31-skus-100000-plans.txt
[my84-100k]: 0031-spike-data/mysql-8.4-skus-100000-plans.txt

### Cold trusted-key scan

With `checkTrustedKeys(true)`, five fresh factories per server and size each issued one duplicate-check
scan over the SKU catalogue before the first page. The second page reused that factory's result. The measured
interval starts when Hibernate inspects the scan SQL and stops when it inspects the page SQL. It includes the
scan round trip, result handling and any remaining preparation of the page SQL. The factories share the seeded
database and pool.

| SKUs | Server | Scans per factory | Median ms | Min–max ms |
|---:|---|---:|---:|---:|
| 50 | [PostgreSQL 17.11](0031-spike-data/postgresql-17-skus-50-scan.tsv) | 1 | 1.473 | 1.285–2.852 |
| 50 | [MySQL 8.4.13](0031-spike-data/mysql-8.4-skus-50-scan.tsv) | 1 | 2.148 | 1.981–2.642 |
| 10,000 | [PostgreSQL 17.11](0031-spike-data/postgresql-17-skus-10000-scan.tsv) | 1 | 2.920 | 2.902–4.553 |
| 10,000 | [MySQL 8.4.13](0031-spike-data/mysql-8.4-skus-10000-scan.tsv) | 1 | 8.274 | 7.890–8.737 |
| 100,000 | [PostgreSQL 17.11](0031-spike-data/postgresql-17-skus-100000-scan.tsv) | 1 | 17.055 | 16.923–18.184 |
| 100,000 | [MySQL 8.4.13](0031-spike-data/mysql-8.4-skus-100000-scan.tsv) | 1 | 13.920 | 13.653–14.165 |

The original 50-SKU scan medians were 2.380 ms on [PostgreSQL](0031-spike-data/postgresql-17-scan.tsv)
and 2.227 ms on [MySQL](0031-spike-data/mysql-8.4-scan.tsv).

### Reproduce the cost run

With the benchmark dependencies and container images cached locally, run the targeted selectors from the repo
root. Each size gets a separate directory under `model-query-tck/target/benchmarks/`.

```sh
key_join_verify() {
  ./mvnw -o -q verify -pl model-query-tck -am -Pbenchmarks \
    -Dsurefire.failIfNoSpecifiedTests=false \
    -Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0 "$@"
}
key_join_verify -Dtest=KeyJoinBenchmarkHarnessChecks,KeyJoinPlansChecks
benchmarks=model-query-tck/src/test/java/com/rey/modelquery/tck/benchmarks
(cd "$benchmarks" && python3 -m unittest test_key_join_summarize)
set --
for skus in 50 10000 100000; do
  out="$(pwd)/model-query-tck/target/benchmarks/$skus"
  key_join_verify -Dtest=KeyJoinPlans -Dbenchmarks.keyjoin.plans=true \
    -Dbenchmarks.keyjoin.skus="$skus" -Dbenchmarks.out.dir="$out"
  key_join_verify -Dtest=KeyJoinBenchmarkRunner -Dbenchmarks.vendor=postgresql -Dbenchmarks.db.version=17 \
    -Dbenchmarks.keyjoin.skus="$skus" -Dbenchmarks.out.dir="$out"
  key_join_verify -Dtest=KeyJoinBenchmarkRunner -Dbenchmarks.vendor=mysql -Dbenchmarks.db.version=8.4 \
    -Dbenchmarks.keyjoin.skus="$skus" -Dbenchmarks.out.dir="$out"
  set -- "$@" "$out/postgresql-17.json" "$out/mysql-8.4.json"
done
python3 "$benchmarks/summarize.py" --key-join "$@"
```

Add `--tsv` after `--key-join` for the machine-readable summary. A median miss prints the full table and exits
with status 1. Compare each plan's correlated guard subquery with the table above.

## Step 5 — portability

The Criteria projections use a correlated count column for rows and `max((select count(...) ...))` for grouped
content and standalone counts. An ungrouped inline total uses a window maximum over the row guards. Windowed
grouped totals count the groups and take a window maximum of the per-group guard maxima on the same rows.
The mixed-join SQL assertion checks for one scalar count column, and the total assertions check for the scalar
subquery inside the windowed maximum. The violated-key assertions exercise the projected values.

Each cell is the number of passing `KeyJoinExecutionTest` cases, including steps 2, 3 and 6:

| Database | Hibernate 6.6.58.Final | Hibernate 7.4.14.Final |
|---|---:|---:|
| H2 | 18/18 | 18/18 |
| PostgreSQL 14 | 18/18 | 18/18 |
| PostgreSQL 17 | 18/18 | 18/18 |
| MySQL 8.0.31 | 18/18 | 18/18 |
| MySQL 8.4 | 18/18 | 18/18 |

The table counts 18 cases. Three later cases cover a reused unaliased anchor, a customizer's total alias and a
dropped keyset copy. They passed on H2 and PostgreSQL 17 on both lines.

The three later cases also passed on the remaining database targets in the targeted rerun.

| Server | Hibernate 6.6.58.Final | Hibernate 7.4.14.Final |
|---|---:|---:|
| PostgreSQL 14.25 | 3/3 | 3/3 |
| MySQL 8.0.34 (`mysql:8.0.31` tag) | 3/3 | 3/3 |
| MySQL 8.4.13 | 3/3 | 3/3 |

Both lines rendered and executed the guard projections on every target. The matrix needs no portability refusal
for those projections. The `firstBy` assertions ran on H2 and PostgreSQL. Both MySQL targets lack the existing
`firstBy` aggregate capability. The grouped-total case uses the windowed path throughout the matrix.

```sh
./mvnw -q verify -pl model-query-tck -am \
  -Dtest=KeyJoinExecutionTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtck.differential=true -Dtck.differential.vendors='H2,PostgreSQL 14,PostgreSQL 17,MySQL 8.0,MySQL 8.4'
```

For Hibernate 7.4, add `-Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0`.

## Step 6 — trusted key (AC-SRC-74)

The TCK compares captured SQL and statement counts against an id join across the Part C paths. It normalizes only
the paired target column name. Repeated resolutions cover one warning per join definition, inspection with
`TRUSTED (unguarded)` and the resolved origin, and the default of no target scan. With checking enabled, the test
captures one bounded grouped target query and `MQ2213` before the first model statement. It repeats resolution
after both a passing scan and a duplicate, exercises separate factories and joins, and checks a composite child
key before the parent statement. A mixed statement projects one guard for its one guarded join. The trusted-key
cases passed on all ten combinations in step 5.

Step 4 measured one cold scan per factory. Median scan-to-page intervals at 50, 10,000 and 100,000 SKUs
were 1.473, 2.920 and 17.055 ms on PostgreSQL 17.11 and 2.148, 8.274 and 13.920 ms on MySQL 8.4.13.

The scan reads its `Tuple` rows through a check-site `rows` overload that takes the trusted key. The AC-SRC-25
ArchUnit rule flagged the first version, which read the result directly. The fixture also drops the `code` unique
constraint with `drop constraint` on every vendor, so the TCK test needs no vendor branch under AC-QA-02.

The scan's answer is cached for the factory, so it runs on an entity manager of its own, outside the caller's
transaction. A first version ran it on the caller's entity manager: a caller that deleted one copy of a duplicate,
resolved the join and rolled back left every later entity manager unchecked. The TCK now checks that sequence.

## Proposed RFC edits

- Part C: describe guard cost by catalogue size, plan and route. Both PostgreSQL versions used sequential scans at
  50 SKUs and unique-index probes at 10,000 and 100,000. Both MySQL versions used unique-index probes at each size.
  Count and grouped export can evaluate the guard across the whole input even with a probe plan. Replace the
  universal cost and plan claim with the observed Step 4 results and keep the guard's correctness requirements.
- Part C: specify how totals carry the guard. An inline total takes a window maximum over the row guards.
  A grouped total takes a window maximum over the per-group maxima when the windowed path is available. The
  client-side count fallback reads every group's guard before tallying the groups. A provider's scalar count
  rewrite drops the guarded projection, so that rewrite is ineligible for a guarded grouped count. The
  TCK covers both the windowed and the client-side path.
- Part C: allow guards on a `DISTINCT` projection to normalize valid rows' auxiliary values. Include the
  diagnostic values on a violation so the projection preserves the ordinary deduplication and still fails.
- Part D: scope the warning to the join definition instance, even when it is reused across factories. Scope
  the optional scan and its cached outcome separately, per factory and join definition. Say “before any model
  statement” so the required target scan itself is explicit. The scan checks the whole target key, including
  when the join has a `when` predicate. Include the measured scan cost by catalogue size.
- Part D: say the scan reads committed rows on its own entity manager, outside the caller's transaction, so a
  rolled-back change cannot clear the cached answer. It holds a second connection for that one statement. Under
  JTA a new entity manager still joins the caller's global transaction, so there the scan sees that transaction's
  changes; the RFC should state that limit or require the scan at factory start.
- Part C: choose the hidden columns' aliases against the final projection, a customizer's selections included,
  and charge a group key's diagnostic bind only when it adds another SQL occurrence of the key. A value the
  projection already holds is read by its position and left unchanged. The window total beside a page or a
  grouped count takes a free alias against the final projection too.
- Part D and R-SPR-08: the starter binds `modelquery.entity-joins.check-trusted-keys` to `checkTrustedKeys`, and
  the portability dry run keeps the setting like every other one. The spike chose the property name.
- Part D and R-INS-*: the offline portability check has no rows to scan, so it answers each trusted-key scan as
  finding no duplicate, runs no statement and caches nothing, and goes on to the call's own statement. A
  not-API `jpa.vendor` seam, `TrustedKeyScans.offline`, carries that answer, as `InlineCountFallback` does for
  inline counts (D-139).
- AC-SRC-25: name the trusted-key scan as a third read without a `BuiltQuery`. The executor's overload takes a
  `TrustedKey`, so a model statement's `Tuple` query still has no unchecked overload to call.
- In A.2, state that provider XML discovery reflects what Hibernate maps. The JPA schema has no natural-id element.
  With Hibernate's extended mapping schema and `metadata-complete`, 7.4 exposes the XML natural id. In 6.6,
  Hibernate accepts the XML and exposes the unique column but omits the natural id.
- In A.2, say that Hibernate rejects `@Table` on a `SINGLE_TABLE` subclass at bootstrap. The portable and processor
  rules still refuse that table as evidence. Qualify the processor's union check by subtype visibility and require
  provider evidence or a metamodel that establishes leaf status for declared `TABLE_PER_CLASS` keys.
- In A.2, match constraints and indexes by effective table as well as column. If basic attributes alias a physical
  column, each path can cover that column individually. In Part B, exclude every path rooted at an id attribute.
- In A.2 and Part B, distinguish processor-recorded or asserted evidence, which inspection can read from a query
  definition, from hand-written `DECLARED` evidence resolved per factory.
- In Part C's statement table, clarify that the child paths use programmatic fetch plans. Generated child models
  remain subject to MQ3039.

## Round 2

### Filtered row guard bind limit

A filtered LEFT key join now charges each repeated guard's filter binds on a distinct offset page and on both
primary-key-first statements. The regression compares the executor's limit with the number of query bind
positions in the generated SQL, excluding the dialect's pagination binds. The exact limit returns the page and
one below it gives `MQ1307` before sending SQL. Zeroing the repeated bind count made the H2 regression fail
because the below-limit request ran.

### Step 3 — violated key (AC-SRC-73)

Bounded flat reads retain the correlated row guard. Count, windowed totals, grouped reads, unbounded list and
stream, and each export statement select one target-only `EXISTS` flag per CHECK join. Each flag groups by the
non-NULL key tuple under the target's ON filter. The one-row check source left-joins the payload in the same SQL
statement. A projected presence marker distinguishes the check-only row from a payload that contains NULL values.
Paging bounds apply inside the payload. The executor reads the flag before materializing or delivering payloads.

The H2 regression `ac_src_73_statement_check_survives_a_having_that_erases_the_only_group` failed on the handoff:
grouped count returned normally after `HAVING count(*) = 1` erased the duplicated group. With the one-row source
the same grouped count, grouped page and grouped export raise `MQ2213`.

The tests also exercise ordinary empty results, NULL key tuples, unreachable duplicate keys, filtered LEFT joins,
`when`, mixed CHECK and TRUST joins, alias collisions, and a duplicate inserted after the first export page.

### Step 4 — cost rerun

The fixed claim is at most **1.25×** the median cost of the same unchecked `TRUST` key join in every cell. The
id-paired join is a reference. The route, transaction, fixture and sink are the same for all three forms.
The page returns 50 rows with a next-page probe. Inline total returns that page and the exact line count.
Count visits the joined lines, grouped count counts the SKU groups, and paged export delivers all groups
in order with a page size of `floor(SKUs / 2) + 1`. Export timing includes every page statement.

Each run seeds 387,653 lines and uses Hibernate 7.4.14.Final, OpenJDK 21.0.8, and JMH 1.37 in average-time
mode with one thread.
Each route and form uses eight fresh JVM forks, two one-second warmup iterations and three one-second
measurement iterations per fork. The verdict uses the median of the 24 measured iteration means. The
fork ranges and one-sided 99.9% Welch upper ratio use one mean per fork and are informational (D-270).
When the TRUST mean's one-sided lower limit reaches zero, the upper ratio is unbounded.

#### Median timings

**Claim missed in three of 30 cells** at the fixed 1.25× median limit.

- MySQL paged export at 50 target rows (1.2951×).
- PostgreSQL paged export at 100,000 target rows (1.3287×).
- PostgreSQL inline total at 100,000 target rows (1.3600×).

Times are milliseconds per operation. The verdict uses the unrounded CHECK/TRUST median ratio.
The Welch upper ratio is informational. The MySQL 8.4 fixture at 100,000 rows comes from a complete
rerun after the first invocation was interrupted. The other five fixtures retain their original samples.

| Server | SKUs | Route | CHECK ms | TRUST ms | ID ms | CHECK/TRUST | Welch upper | Verdict |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| PG 17.11 | 50 | Page | 1.249 | 1.110 | 1.076 | 1.1253 | 2.680 | pass |
| PG 17.11 | 50 | Paged export | 108.337 | 112.123 | 97.687 | 0.9662 | 0.983 | pass |
| PG 17.11 | 50 | Count | 31.034 | 41.586 | 23.957 | 0.7463 | 1.140 | pass |
| PG 17.11 | 50 | Inline total | 92.695 | 90.906 | 83.595 | 1.0197 | 1.179 | pass |
| PG 17.11 | 50 | Grouped count | 55.250 | 54.371 | 51.047 | 1.0162 | 1.138 | pass |
| MySQL 8.4.13 | 50 | Page | 3.437 | 2.888 | 2.909 | 1.1902 | 2.469 | pass |
| MySQL 8.4.13 | 50 | Paged export | 1068.663 | 825.131 | 429.806 | 1.2951 | 1.654 | miss |
| MySQL 8.4.13 | 50 | Count | 222.547 | 218.262 | 135.812 | 1.0196 | 1.235 | pass |
| MySQL 8.4.13 | 50 | Inline total | 546.524 | 545.723 | 364.174 | 1.0015 | 1.026 | pass |
| MySQL 8.4.13 | 50 | Grouped count | 343.519 | 350.917 | 162.963 | 0.9789 | 1.063 | pass |
| PG 17.11 | 10,000 | Page | 5.839 | 5.047 | 5.658 | 1.1568 | 1.352 | pass |
| PG 17.11 | 10,000 | Paged export | 229.398 | 241.080 | 219.822 | 0.9515 | 1.128 | pass |
| PG 17.11 | 10,000 | Count | 36.685 | 34.432 | 28.782 | 1.0654 | 1.138 | pass |
| PG 17.11 | 10,000 | Inline total | 157.083 | 176.592 | 115.775 | 0.8895 | 1.247 | pass |
| PG 17.11 | 10,000 | Grouped count | 92.573 | 88.595 | 88.906 | 1.0449 | 1.605 | pass |
| MySQL 8.4.13 | 10,000 | Page | 14.818 | 13.750 | 18.486 | 1.0777 | 2.005 | pass |
| MySQL 8.4.13 | 10,000 | Paged export | 1575.589 | 1330.004 | 558.497 | 1.1846 | 1.619 | pass |
| MySQL 8.4.13 | 10,000 | Count | 485.450 | 723.753 | 291.417 | 0.6707 | 0.943 | pass |
| MySQL 8.4.13 | 10,000 | Inline total | 932.946 | 944.161 | 526.678 | 0.9881 | 1.079 | pass |
| MySQL 8.4.13 | 10,000 | Grouped count | 1127.796 | 1175.585 | 341.288 | 0.9593 | 1.223 | pass |
| PG 17.11 | 100,000 | Page | 3.932 | 4.423 | 4.456 | 0.8890 | 1.255 | pass |
| PG 17.11 | 100,000 | Paged export | 868.135 | 653.393 | 643.505 | 1.3287 | 1.488 | miss |
| PG 17.11 | 100,000 | Count | 135.323 | 113.285 | 77.558 | 1.1945 | 2.220 | pass |
| PG 17.11 | 100,000 | Inline total | 160.493 | 118.011 | 108.471 | 1.3600 | 1.696 | miss |
| PG 17.11 | 100,000 | Grouped count | 123.857 | 106.779 | 193.553 | 1.1599 | 2.612 | pass |
| MySQL 8.4.13 | 100,000 | Page | 2.442 | 2.295 | 2.262 | 1.0639 | 1.512 | pass |
| MySQL 8.4.13 | 100,000 | Paged export | 1521.789 | 1450.836 | 646.603 | 1.0489 | 1.077 | pass |
| MySQL 8.4.13 | 100,000 | Count | 487.802 | 420.635 | 155.675 | 1.1597 | 1.329 | pass |
| MySQL 8.4.13 | 100,000 | Inline total | 801.645 | 786.472 | 396.791 | 1.0193 | 1.036 | pass |
| MySQL 8.4.13 | 100,000 | Grouped count | 660.182 | 629.901 | 232.297 | 1.0481 | 1.073 | pass |

#### Fork ranges

Each range is the minimum and maximum of the eight fork means in milliseconds per operation.

| Server | SKUs | Route | CHECK min–max | TRUST min–max | ID min–max |
| --- | --- | --- | --- | --- | --- |
| PG 17.11 | 50 | Page | 1.184–1.591 | 0.907–2.136 | 0.905–3.540 |
| PG 17.11 | 50 | Paged export | 108.360–110.775 | 112.000–113.526 | 96.710–99.775 |
| PG 17.11 | 50 | Count | 30.201–31.637 | 31.365–57.664 | 23.740–25.167 |
| PG 17.11 | 50 | Inline total | 91.896–96.324 | 86.624–111.975 | 81.151–98.342 |
| PG 17.11 | 50 | Grouped count | 53.175–56.674 | 52.844–67.137 | 48.308–68.311 |
| MySQL 8.4.13 | 50 | Page | 2.439–7.606 | 2.478–3.920 | 2.300–6.616 |
| MySQL 8.4.13 | 50 | Paged export | 899.814–1277.813 | 756.627–1214.115 | 356.145–525.085 |
| MySQL 8.4.13 | 50 | Count | 218.746–279.735 | 214.552–245.882 | 111.179–197.383 |
| MySQL 8.4.13 | 50 | Inline total | 537.233–551.560 | 536.521–561.108 | 355.875–367.292 |
| MySQL 8.4.13 | 50 | Grouped count | 338.774–359.596 | 337.222–404.438 | 157.595–253.034 |
| PG 17.11 | 10,000 | Page | 5.332–6.921 | 4.667–5.872 | 5.011–6.284 |
| PG 17.11 | 10,000 | Paged export | 172.364–263.169 | 231.790–286.269 | 201.924–243.193 |
| PG 17.11 | 10,000 | Count | 34.613–39.140 | 33.617–35.457 | 28.103–31.760 |
| PG 17.11 | 10,000 | Inline total | 129.310–214.613 | 131.772–200.911 | 96.615–148.113 |
| PG 17.11 | 10,000 | Grouped count | 89.477–96.252 | 85.191–154.653 | 83.501–105.201 |
| MySQL 8.4.13 | 10,000 | Page | 12.078–26.712 | 12.374–22.324 | 10.602–30.617 |
| MySQL 8.4.13 | 10,000 | Paged export | 1496.907–1993.739 | 1189.969–1906.632 | 508.947–743.025 |
| MySQL 8.4.13 | 10,000 | Count | 376.476–548.310 | 461.970–752.701 | 226.273–338.719 |
| MySQL 8.4.13 | 10,000 | Inline total | 897.057–1009.751 | 897.951–1064.514 | 499.396–750.409 |
| MySQL 8.4.13 | 10,000 | Grouped count | 588.740–1313.250 | 1045.324–1422.472 | 287.212–473.497 |
| PG 17.11 | 100,000 | Page | 2.413–4.585 | 3.045–5.658 | 3.546–6.398 |
| PG 17.11 | 100,000 | Paged export | 758.797–970.034 | 641.787–749.615 | 631.985–685.284 |
| PG 17.11 | 100,000 | Count | 113.930–306.659 | 103.913–128.344 | 60.745–97.606 |
| PG 17.11 | 100,000 | Inline total | 131.388–210.115 | 109.199–131.160 | 102.233–128.169 |
| PG 17.11 | 100,000 | Grouped count | 106.753–226.533 | 92.533–205.039 | 109.370–223.764 |
| MySQL 8.4.13 | 100,000 | Page | 2.347–2.630 | 2.195–3.757 | 2.120–2.553 |
| MySQL 8.4.13 | 100,000 | Paged export | 1462.438–1549.186 | 1418.296–1497.826 | 615.598–699.737 |
| MySQL 8.4.13 | 100,000 | Count | 447.369–574.992 | 415.121–464.026 | 154.096–162.036 |
| MySQL 8.4.13 | 100,000 | Inline total | 799.905–819.547 | 783.216–805.032 | 395.745–401.974 |
| MySQL 8.4.13 | 100,000 | Grouped count | 648.101–667.690 | 622.423–644.557 | 226.870–247.494 |

#### Supplementary run: indexed anchor columns

Requested after the rerun, this run tests whether the misses depend on the line table's missing indexes. It does not
change the verdict above, which stays on the fixture the claim was set for. The two missed cells were rerun with
`-Dbenchmarks.keyjoin.anchorIndex=true`, which adds plain indexes on the line table's `sku_code` and `sku_id`
before `ANALYZE`. The target's unique index on `code` was present in every run. Same harness, forks and
iterations as above, Hibernate 7.4.14.Final. Raw data: `rfc/0031-spike-data/round-2-anchor-index/`.

| Server | SKUs | Route | CHECK ms | TRUST ms | ID ms | CHECK/TRUST | Unindexed run |
| --- | --- | --- | --- | --- | --- | --- | --- |
| PG 17.11 | 100,000 | Page | 1.768 | 1.274 | 1.539 | 1.3871 | 0.8890 |
| PG 17.11 | 100,000 | Paged export | 941.025 | 869.240 | 765.670 | 1.0826 | 1.3287 |
| PG 17.11 | 100,000 | Count | 112.572 | 79.073 | 68.643 | 1.4236 | 1.1945 |
| PG 17.11 | 100,000 | Inline total | 126.173 | 107.529 | 101.608 | 1.1734 | 1.3600 |
| PG 17.11 | 100,000 | Grouped count | 111.760 | 88.587 | 82.943 | 1.2616 | 1.1599 |
| MySQL 8.4.13 | 50 | Page | 2.768 | 2.529 | 5.825 | 1.0945 | 1.1902 |
| MySQL 8.4.13 | 50 | Paged export | 167.568 | 166.172 | 144.365 | 1.0084 | 1.2951 |
| MySQL 8.4.13 | 50 | Count | 37.813 | 38.312 | 28.299 | 0.9870 | 1.0196 |
| MySQL 8.4.13 | 50 | Inline total | 565.139 | 567.573 | 361.841 | 0.9957 | 1.0015 |
| MySQL 8.4.13 | 50 | Grouped count | 66.199 | 66.914 | 54.560 | 0.9893 | 0.9789 |

- **PostgreSQL never uses the anchor indexes.** No plan names them, because every route reads the whole line table.
  This cell is effectively a repeat of the same fixture. Its ratios moved by up to 0.5 between the two runs, and
  pass and miss swapped in four of five routes. A single run at this cell can't settle a 1.25× limit with the
  current fork count. Count and grouped count are slower with the check in both runs (1.16-1.42×): this is the
  cost of the per-statement scan of 100,000 target keys.
- **MySQL uses them.** Its plans name them on 12 lines. Every route falls within 1.10×, and paged export at 50 SKUs drops
  from 1.30× to 1.01×. The index shortens the payload of both forms: export runs about 6× faster, count and
  grouped count about 5× faster. The check's fixed cost is then a smaller share of the statement.

#### PostgreSQL check cost: why no index helps, and the variants tried

The PostgreSQL 17 count plan explains the misses. The payload is a parallel hash join over sequential scans of both
tables, which is the cheapest plan when every line is read, so an anchor index has nothing to shorten. The check is
`InitPlan 1`: an index-only scan of the target's unique index feeding a sorted `GroupAggregate` over all 100,000 keys.
In the captured plan it made 100,000 heap fetches (20,113 buffers, against 4,367 for the whole payload), because the
fixture runs `ANALYZE` but never `VACUUM`, so the visibility map was not set yet.

Proving that no key repeats reads every target key. No SQL form avoids that, so the cost scales with the target size,
not with the rows returned. Each variant was timed in a standalone PostgreSQL 17 container: the same 100,000 SKUs and
387,652 lines, database collation `en_US.utf8`, median of 15 runs after 3 warm-ups. The before and after
columns come from two container runs; the share column uses the second run's vacuumed TRUST count. The script is
`rfc/0031-spike-data/round-2-check-variants/check-variants.sql`.

| Check form | Before `VACUUM` ms | After `VACUUM` ms | Share of a TRUST count (61 ms) |
| --- | --- | --- | --- |
| Current: `group by key having count(*) > 1` | 28.6 | 18.5 | +30% |
| `count(distinct key) <> count(key)` | 25.3 | 13.7 | +22% |
| `count(distinct key collate "C")` | — | 17.0 | +28% |
| `group by key collate "C"` (hash) | — | 40.1 | +66% |
| `lag(key) over (order by key) = key` | 48.3 | 36.8 | +60% |
| Self semi-join on key and `id <>` | 44.8 | 41.6 | +68% |
| Forced hash aggregate (current form) | — | 49.0 | +80% |
| Catalog probe: unique, non-partial index on exactly the key | 0.26 | 0.17 | about 0 (once per factory) |

- `VACUUM` removes the heap fetches and cuts the check by about a third. A production table is normally vacuumed, so
  the fixture overstates the PostgreSQL check. The benchmark should run `VACUUM ANALYZE` before a future round.
- The best scan form, `count(distinct)`, saves a quarter of the check. That still leaves a count at about 1.2× on
  this target, so it is a tuning step, not a fix.
- Only a proof that skips the scan removes the cost. If the database already enforces the key with a unique,
  non-partial constraint or index on exactly those columns, the check can only return false. One catalog read per
  factory and join would establish that. The fixture's target has such an index, so with that proof every measured
  cell would skip the check. It would not be free where the check matters: a target without a database constraint
  still pays one key scan per statement.

#### Statement plans and raw samples

Each fixture captured one checked statement for page, count, inline total and grouped count, and two for
paged export. Every count, inline-total, grouped-count and export statement contains one uncorrelated
duplicate-key check over the target. PostgreSQL reports one check `InitPlan` with `Actual Loops: 1` in
each of those plans. MySQL reports one cacheable, nondependent grouped subquery in
`optimized_away_subqueries` and one row for `Rows fetched before execution` with `loops=1`.

The bounded flat page has one correlated check in its SQL. PostgreSQL reports that check as a
`SubPlan` with `Actual Loops: 51`. MySQL reports a dependent projection aggregate with `loops=51`.
The extra evaluation is the next-page probe. The audit samples time the gap from the `FIRST_USE` scan
statement to the first page statement on five fresh factories per fixture.

| Server | Target rows | Timing samples | Plans | Audit samples |
|---|---:|---|---|---|
| PostgreSQL 17.11 | 50 | [JMH JSON][pg-50] | [Plans][pg-50-plans] | [Audit TSV][pg-50-scan] |
| MySQL 8.4.13 | 50 | [JMH JSON][my-50] | [Plans][my-50-plans] | [Audit TSV][my-50-scan] |
| PostgreSQL 17.11 | 10,000 | [JMH JSON][pg-10000] | [Plans][pg-10000-plans] | [Audit TSV][pg-10000-scan] |
| MySQL 8.4.13 | 10,000 | [JMH JSON][my-10000] | [Plans][my-10000-plans] | [Audit TSV][my-10000-scan] |
| PostgreSQL 17.11 | 100,000 | [JMH JSON][pg-100000] | [Plans][pg-100000-plans] | [Audit TSV][pg-100000-scan] |
| MySQL 8.4.13 | 100,000 | [JMH JSON][my-100000] | [Plans][my-100000-plans] | [Audit TSV][my-100000-scan] |

[pg-50]: 0031-spike-data/round-2/postgresql-17-skus-50.json
[pg-50-plans]: 0031-spike-data/round-2/postgresql-17-skus-50-plans.txt
[pg-50-scan]: 0031-spike-data/round-2/postgresql-17-skus-50-scan.tsv
[my-50]: 0031-spike-data/round-2/mysql-8.4-skus-50.json
[my-50-plans]: 0031-spike-data/round-2/mysql-8.4-skus-50-plans.txt
[my-50-scan]: 0031-spike-data/round-2/mysql-8.4-skus-50-scan.tsv
[pg-10000]: 0031-spike-data/round-2/postgresql-17-skus-10000.json
[pg-10000-plans]: 0031-spike-data/round-2/postgresql-17-skus-10000-plans.txt
[pg-10000-scan]: 0031-spike-data/round-2/postgresql-17-skus-10000-scan.tsv
[my-10000]: 0031-spike-data/round-2/mysql-8.4-skus-10000.json
[my-10000-plans]: 0031-spike-data/round-2/mysql-8.4-skus-10000-plans.txt
[my-10000-scan]: 0031-spike-data/round-2/mysql-8.4-skus-10000-scan.tsv
[pg-100000]: 0031-spike-data/round-2/postgresql-17-skus-100000.json
[pg-100000-plans]: 0031-spike-data/round-2/postgresql-17-skus-100000-plans.txt
[pg-100000-scan]: 0031-spike-data/round-2/postgresql-17-skus-100000-scan.tsv
[my-100000]: 0031-spike-data/round-2/mysql-8.4-skus-100000.json
[my-100000-plans]: 0031-spike-data/round-2/mysql-8.4-skus-100000-plans.txt
[my-100000-scan]: 0031-spike-data/round-2/mysql-8.4-skus-100000-scan.tsv

#### Reproduce the cost rerun

Use the `key_join_verify` function from the first round. Run the six fixture cells in sequence with locally
cached benchmark dependencies and database images. Each runner invocation saves the checked SQL and plans
for its seeded fixture, then measures all five routes for the three forms.

```sh
out="$(pwd)/model-query-tck/target/benchmarks/round-2"
benchmarks=model-query-tck/src/test/java/com/rey/modelquery/tck/benchmarks
set --
for skus in 50 10000 100000; do
  for target in postgresql:17 mysql:8.4; do
    vendor=${target%:*}
    version=${target#*:}
    key_join_verify -Dtest=KeyJoinBenchmarkRunner -Dbenchmarks.vendor="$vendor" -Dbenchmarks.db.version="$version" \
      -Dbenchmarks.keyjoin.skus="$skus" -Dbenchmarks.out.dir="$out/$skus" || exit
    set -- "$@" "$out/$skus/$vendor-$version.json"
  done
done
python3 "$benchmarks/summarize.py" --key-join --round-2 "$@"
```

The summary command prints every cell and exits 1 if any median exceeds the fixed limit. The checked-in
samples use `$JAVA_HOME/bin/java` for the JVM field and omit the temporary fixture JDBC URL.

### Step 5 — portability

The Hibernate adapter preserves the payload's ordering, projection aliases and paging bounds. It registers a
source-backed payload as a top-level CTE and retains Hibernate's generated keys for existing unnamed CTEs.
On H2, putting that payload in a derived table made Hibernate translate
the joined source as lateral and move its filter to `WHERE`, dropping a row from a LEFT join. The targeted H2
regression compares both source and root anchors, and both LEFT and INNER joins, to native SQL.

The executor refuses a profile without statement-check support with `MQ4015`. It uses `MQ4014` when the provider
cannot construct the wrapper, for example for a collection fetch or a DISTINCT payload ordered by an unselected
expression. `KeyJoinExecutionTest` checks that the profile refusal sends no SQL. The `firstBy` cases run on H2 and
PostgreSQL. MySQL's existing aggregate capability gate refuses `firstBy` with `MQ4015`.

### Step 6 — trusted key (AC-SRC-74)

`ac_src_74_trusted_and_id_joins_have_the_same_statement_shape` compares captured SQL and statement counts across
the read routes. It normalizes only the paired target column name. A mixed statement selects one flag for its
CHECK join. With `FIRST_USE`, the audit tests exercise the target filter, NULL key components, and independence
from the caller's transaction. With `NONE`, the TRUST and id-join SQL comparison includes every export statement.

### Tier 1 results for steps 3, 5 and 6

Each cell reports the passing database cases in `KeyJoinExecutionTest`. One additional provider-offline case
passed on each Hibernate line. The matrix had no failures or skipped tests.

| Target | Hibernate 6.6.58.Final | Hibernate 7.4.14.Final |
|---|---:|---:|
| H2 | 28 | 28 |
| PostgreSQL 14 | 28 | 28 |
| PostgreSQL 17 | 28 | 28 |
| MySQL 8.0 | 28 | 28 |
| MySQL 8.4 | 28 | 28 |

An initial 7.4 run failed the source-anchor paths because the wrapper lost the generated CTE keys. They passed
on all five targets after the wrapper retained the copied CTE registry. The companion paging, by-key, single-row,
starter, configuration, processor and portability tests passed on both lines.

### Reproduce steps 3, 5 and 6

The targeted differential run on Hibernate 6.6.58.Final passed 137 cases on H2 and PostgreSQL 17, including
the inline-count, grouped-count, mapping, primary-key-first and keyset checks.

To rerun only the Tier 1 key-join matrix, set `mq_modules=model-query-tck` and `mq_cases=KeyJoinExecutionTest`
after the variable assignments below. Run the Python summary checks from the TCK's `benchmarks` directory.

```sh
mq_modules=model-query-tck,model-query-portability,model-query-processor,model-query-jpa
mq_cases=KeyJoinExecutionTest,DuplicateKeyPagingTest,StarterTest
mq_cases=$mq_cases,ModelQueryConfigTest,EntityKeyChecksTest,ByKeysTest,SingleRowReadTest,DryRunTest
mq_vendors='H2,PostgreSQL 14,PostgreSQL 17,MySQL 8.0,MySQL 8.4'
./mvnw -q verify -pl "$mq_modules" -am -Dtest="$mq_cases" -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtck.differential=true -Dtck.differential.vendors="$mq_vendors"
./mvnw -q verify -pl "$mq_modules" -am -Dtest="$mq_cases" -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtck.differential=true -Dtck.differential.vendors="$mq_vendors" \
  -Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0
./mvnw -q verify -pl model-query-tck -am -Dtest='*Differential*Test' -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtck.differential=true -Dtck.differential.vendors='H2,PostgreSQL 17'
./mvnw -o -q verify -pl model-query-tck -am -Pbenchmarks -Dtest=KeyJoinBenchmarkHarnessChecks,KeyJoinPlansChecks \
  -Dsurefire.failIfNoSpecifiedTests=false -Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest test_key_join_summarize
```

### CHECK collation contract

The user decision on 2026-12-12 makes matching collations a caller contract for `CHECK`, like the uniqueness
contract for `@Id`. Each anchor and its paired target key column must compare under the same collation.
The statement check groups by the target column's collation. On MySQL, a `latin1_bin` target can separate values
that `ON` equates under the `utf8mb4_0900_ai_ci` anchor's collation. The statement check can miss that duplicate.
On a bounded read, the row guard uses the `ON` comparison and catches the duplicate when the anchor reaches it.
The caller is responsible for the contract. The library performs no collation introspection.

### Proposed RFC edits after Round 2

- Part C should apply the target-side join filter in the correlated row guard. Keep the statement-level flag
  readable when the payload is empty, including a grouped count or export whose `HAVING` removes all groups.
- Part C should document the `CHECK` contract that each anchor and its paired target key column compare under the
  same collation. A key unique only under the target collation can pass the statement check. The bounded row guard
  uses the `ON` comparison and still raises for a duplicate it reaches. The library performs no introspection.
- Part C should validate each grouped child statement and export page. Preflight an unsupported child or export key
  statement before the parent read or first sink delivery, respectively.
- Part D should scope `FIRST_USE` to the persistence factory, join definition, and effective bound target filter.
  Validate statement-check support before running any audit SQL for that statement.
- Part C and the user docs should state the `CHECK` cost before a user picks the mode. A bounded read (page, first,
  one, by keys) adds an indexed probe per returned row. Every count, total, grouped read, unbounded list and export
  page adds one read of every target key, so its cost grows with the target table, not with the result. Measured:
  up to 1.42× on a PostgreSQL 17 count over 100,000 target keys, and within 1.10× when the target has 50 keys.
  `TRUST` removes that cost and makes the user responsible for the key.
- The RFC should state that a mapped `referencedColumnName` association (AC-COL-15) already joins on a non-id key
  without any check, as `TRUST` does. A duplicate target key repeats rows in both cases. A `CHECK` entity join
  raises `MQ2213` instead.
- Record the Step 4 miss in the spike plan. The statement plans confirm one check per statement
  for the statement-check routes, and 3 of 30 measured medians exceed the 1.25× limit.

## Round 3

Round 3 follows the round-2 miss and the PostgreSQL check-cost findings. It makes three design changes:

- **Catalog proof.** Before the first checked statement, the library looks for a database proof that the target key
  is unique: a unique, non-partial constraint or index on exactly the key columns, with no expression or prefix
  columns. Through a `VendorProfile` probe, it resolves the target on the read transaction's connection and
  caches the uniqueness answer per persistence factory, resolved relation and key columns. The provider bounds
  probe failures with a JDBC savepoint. PostgreSQL and MySQL get probes. Without an active transaction, savepoint,
  or proof, the runtime check stays in place. A proof omits the statement check and row guard under the same
  collation contract. A cached proof assumes the resolved relation retains its enforcing index for the lifetime
  of the factory.
- **Cheaper check.** A single-column key checks with `count(distinct key) <> count(key)` instead of
  `group by ... having count(*) > 1`. A composite key keeps the grouped form.
- **No default validation.** A key join must name `CHECK` or `TRUST`, in the annotation and in the builder API.
  An id join takes neither.

The benchmark fixture runs `VACUUM ANALYZE` on PostgreSQL instead of `ANALYZE`.

### Claim (set before the run)

The routes, sizes, servers, harness, forks, iterations and verdict statistic are the same as round 2, step 4.

1. **Constrained target.** The target keeps its unique index on `code`. The `CHECK`/`TRUST` median is at most
   **1.05×** in all 30 route, server and size cells. A miss changes the RFC, never the limit.
2. **Unconstrained target.** The unique index is replaced by a plain index on `code`, so the check runs. The
   `CHECK`/`TRUST` median of all 30 cells is measured and published in the cost note. It is not gated.

### Reproduce round 3

Run from the repository root. Each fixture writes to its own directory under the benchmark output.

```sh
key_join_verify() {
  ./mvnw -o -q verify -pl model-query-tck -am -Pbenchmarks -Dsurefire.failIfNoSpecifiedTests=false \
    -Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0 "$@"
}
benchmarks=model-query-tck/src/test/java/com/rey/modelquery/tck/benchmarks
set --
for constraint in true false; do
  for skus in 50 10000 100000; do
    out="$(pwd)/model-query-tck/target/benchmarks/round-3/$constraint/$skus"
    for server in postgresql:17 mysql:8.4; do
      vendor=${server%:*}
      version=${server#*:}
      key_join_verify -Dtest=KeyJoinBenchmarkRunner -Dbenchmarks.vendor="$vendor" -Dbenchmarks.db.version="$version" \
        -Dbenchmarks.keyjoin.skus="$skus" -Dbenchmarks.keyjoin.targetConstraint="$constraint" \
        -Dbenchmarks.out.dir="$out" || exit 1
      set -- "$@" "$out/$vendor-$version.json"
    done
  done
done
python3 "$benchmarks/summarize.py" --key-join --round-3 "$@"
```

### Round 3 results: claim 1 missed

Hibernate 7.4.14.Final, PostgreSQL 17.11 and MySQL 8.4.13, 387,653 lines, 8 forks per form. Median
`CHECK`/`TRUST` ratio per cell; the full table with fork ranges and Welch bounds is the summarizer output of the
reproduce block above.

**Constrained target (claim 1, limit 1.05×): 22 of 30 cells pass, 8 miss.**

| Server | SKUs | page | export | count | inline total | grouped count |
|---|---:|---:|---:|---:|---:|---:|
| PostgreSQL 17 | 50 | **2.28** | 0.98 | **1.06** | 1.04 | 1.04 |
| MySQL 8.4 | 50 | **1.63** | 1.02 | 0.98 | 1.02 | 1.00 |
| PostgreSQL 17 | 10,000 | **1.99** | 1.01 | 1.04 | 1.02 | 1.04 |
| MySQL 8.4 | 10,000 | **1.60** | 0.99 | 0.98 | 0.99 | 0.91 |
| PostgreSQL 17 | 100,000 | **1.91** | 0.97 | 1.04 | 0.98 | **1.12** |
| MySQL 8.4 | 100,000 | **1.69** | 1.00 | 0.99 | 0.96 | 1.00 |

**Unconstrained target (claim 2, published, not gated).**

| Server | SKUs | page | export | count | inline total | grouped count |
|---|---:|---:|---:|---:|---:|---:|
| PostgreSQL 17 | 50 | 2.21 | 0.99 | 1.06 | 1.01 | 1.03 |
| MySQL 8.4 | 50 | 1.64 | 1.00 | 0.90 | 1.01 | 1.02 |
| PostgreSQL 17 | 10,000 | 2.15 | 1.08 | 1.08 | 1.10 | 1.07 |
| MySQL 8.4 | 10,000 | 1.81 | 1.00 | 0.96 | 1.02 | 1.05 |
| PostgreSQL 17 | 100,000 | 1.95 | 1.09 | 1.15 | 1.15 | 1.12 |
| MySQL 8.4 | 100,000 | 1.76 | 1.15 | 1.20 | 1.12 | 1.09 |

The preflight confirmed that every proved `CHECK` statement in the constrained fixture is the same SQL as
`TRUST`, so the proof removed the check and row guard as designed. The misses come from the probe path,
not from the SQL:

- **Page (6 misses).** `CHECK` adds a fixed 1.0–1.4 ms per page on PostgreSQL and 1.4–1.7 ms on MySQL, the
  same at 50, 10,000 and 100,000 keys and in both fixtures. A cached answer still costs three round trips per
  statement: `KeyJoinProofs` sets a savepoint, re-resolves the target relation (`to_regclass` on PostgreSQL,
  `select database()` on MySQL) and releases the savepoint before it reads the cache. The resolve runs per
  statement because the cache is keyed by the resolved relation, so that a connection with a different
  `search_path` or default schema gets its own answer. Against a 0.8–2.3 ms page read, three round trips
  dominate.
- **PostgreSQL count at 50 keys (1.06×).** The same fixed cost, about 2 ms against a 32 ms count.
- **PostgreSQL grouped count at 100,000 keys (1.12×).** 9.5 ms over `TRUST` on identical SQL, larger than the
  probe alone. The fork ranges do not overlap (Welch upper bound 1.18×); the cause is not established.

The unconstrained fixture shows the check itself: once the fixed probe cost is set aside, statement-check routes
stay within 1.11× through 10,000 keys and reach 1.09–1.20× at 100,000 keys, down from round 2's 1.42×
PostgreSQL count after the `count(distinct)` form and `VACUUM ANALYZE`. Its page ratios carry both the probe
and the row guard.

Per the claim, the limit stays at 1.05× and the miss changes the design. The probe must cost nothing on a
cached answer: resolve the relation once per factory (from the mapped schema, or the connection's resolution
at first use, with the `search_path` caveat documented), and run no savepoint once an answer is cached. That
is a round-4 change with its own claim, set before the run.

### Round 3 data

| Fixture | Server | Target rows | Timing samples | Plans | Audit samples |
|---|---|---:|---|---|---|
| Constrained | PostgreSQL 17.11 | 50 | [JMH JSON][r3-c-pg-50] | [Plans][r3-c-pg-50-plans] | [Audit TSV][r3-c-pg-50-scan] |
| Constrained | MySQL 8.4.13 | 50 | [JMH JSON][r3-c-my-50] | [Plans][r3-c-my-50-plans] | [Audit TSV][r3-c-my-50-scan] |
| Constrained | PostgreSQL 17.11 | 10,000 | [JMH JSON][r3-c-pg-10000] | [Plans][r3-c-pg-10000-plans] | [Audit TSV][r3-c-pg-10000-scan] |
| Constrained | MySQL 8.4.13 | 10,000 | [JMH JSON][r3-c-my-10000] | [Plans][r3-c-my-10000-plans] | [Audit TSV][r3-c-my-10000-scan] |
| Constrained | PostgreSQL 17.11 | 100,000 | [JMH JSON][r3-c-pg-100000] | [Plans][r3-c-pg-100000-plans] | [Audit TSV][r3-c-pg-100000-scan] |
| Constrained | MySQL 8.4.13 | 100,000 | [JMH JSON][r3-c-my-100000] | [Plans][r3-c-my-100000-plans] | [Audit TSV][r3-c-my-100000-scan] |
| Unconstrained | PostgreSQL 17.11 | 50 | [JMH JSON][r3-u-pg-50] | [Plans][r3-u-pg-50-plans] | [Audit TSV][r3-u-pg-50-scan] |
| Unconstrained | MySQL 8.4.13 | 50 | [JMH JSON][r3-u-my-50] | [Plans][r3-u-my-50-plans] | [Audit TSV][r3-u-my-50-scan] |
| Unconstrained | PostgreSQL 17.11 | 10,000 | [JMH JSON][r3-u-pg-10000] | [Plans][r3-u-pg-10000-plans] | [Audit TSV][r3-u-pg-10000-scan] |
| Unconstrained | MySQL 8.4.13 | 10,000 | [JMH JSON][r3-u-my-10000] | [Plans][r3-u-my-10000-plans] | [Audit TSV][r3-u-my-10000-scan] |
| Unconstrained | PostgreSQL 17.11 | 100,000 | [JMH JSON][r3-u-pg-100000] | [Plans][r3-u-pg-100000-plans] | [Audit TSV][r3-u-pg-100000-scan] |
| Unconstrained | MySQL 8.4.13 | 100,000 | [JMH JSON][r3-u-my-100000] | [Plans][r3-u-my-100000-plans] | [Audit TSV][r3-u-my-100000-scan] |

[r3-c-pg-50]: 0031-spike-data/round-3/constrained-postgresql-17-skus-50.json
[r3-c-pg-50-plans]: 0031-spike-data/round-3/constrained-postgresql-17-skus-50-plans.txt
[r3-c-pg-50-scan]: 0031-spike-data/round-3/constrained-postgresql-17-skus-50-scan.tsv
[r3-c-my-50]: 0031-spike-data/round-3/constrained-mysql-8.4-skus-50.json
[r3-c-my-50-plans]: 0031-spike-data/round-3/constrained-mysql-8.4-skus-50-plans.txt
[r3-c-my-50-scan]: 0031-spike-data/round-3/constrained-mysql-8.4-skus-50-scan.tsv
[r3-c-pg-10000]: 0031-spike-data/round-3/constrained-postgresql-17-skus-10000.json
[r3-c-pg-10000-plans]: 0031-spike-data/round-3/constrained-postgresql-17-skus-10000-plans.txt
[r3-c-pg-10000-scan]: 0031-spike-data/round-3/constrained-postgresql-17-skus-10000-scan.tsv
[r3-c-my-10000]: 0031-spike-data/round-3/constrained-mysql-8.4-skus-10000.json
[r3-c-my-10000-plans]: 0031-spike-data/round-3/constrained-mysql-8.4-skus-10000-plans.txt
[r3-c-my-10000-scan]: 0031-spike-data/round-3/constrained-mysql-8.4-skus-10000-scan.tsv
[r3-c-pg-100000]: 0031-spike-data/round-3/constrained-postgresql-17-skus-100000.json
[r3-c-pg-100000-plans]: 0031-spike-data/round-3/constrained-postgresql-17-skus-100000-plans.txt
[r3-c-pg-100000-scan]: 0031-spike-data/round-3/constrained-postgresql-17-skus-100000-scan.tsv
[r3-c-my-100000]: 0031-spike-data/round-3/constrained-mysql-8.4-skus-100000.json
[r3-c-my-100000-plans]: 0031-spike-data/round-3/constrained-mysql-8.4-skus-100000-plans.txt
[r3-c-my-100000-scan]: 0031-spike-data/round-3/constrained-mysql-8.4-skus-100000-scan.tsv
[r3-u-pg-50]: 0031-spike-data/round-3/unconstrained-postgresql-17-skus-50.json
[r3-u-pg-50-plans]: 0031-spike-data/round-3/unconstrained-postgresql-17-skus-50-plans.txt
[r3-u-pg-50-scan]: 0031-spike-data/round-3/unconstrained-postgresql-17-skus-50-scan.tsv
[r3-u-my-50]: 0031-spike-data/round-3/unconstrained-mysql-8.4-skus-50.json
[r3-u-my-50-plans]: 0031-spike-data/round-3/unconstrained-mysql-8.4-skus-50-plans.txt
[r3-u-my-50-scan]: 0031-spike-data/round-3/unconstrained-mysql-8.4-skus-50-scan.tsv
[r3-u-pg-10000]: 0031-spike-data/round-3/unconstrained-postgresql-17-skus-10000.json
[r3-u-pg-10000-plans]: 0031-spike-data/round-3/unconstrained-postgresql-17-skus-10000-plans.txt
[r3-u-pg-10000-scan]: 0031-spike-data/round-3/unconstrained-postgresql-17-skus-10000-scan.tsv
[r3-u-my-10000]: 0031-spike-data/round-3/unconstrained-mysql-8.4-skus-10000.json
[r3-u-my-10000-plans]: 0031-spike-data/round-3/unconstrained-mysql-8.4-skus-10000-plans.txt
[r3-u-my-10000-scan]: 0031-spike-data/round-3/unconstrained-mysql-8.4-skus-10000-scan.tsv
[r3-u-pg-100000]: 0031-spike-data/round-3/unconstrained-postgresql-17-skus-100000.json
[r3-u-pg-100000-plans]: 0031-spike-data/round-3/unconstrained-postgresql-17-skus-100000-plans.txt
[r3-u-pg-100000-scan]: 0031-spike-data/round-3/unconstrained-postgresql-17-skus-100000-scan.tsv
[r3-u-my-100000]: 0031-spike-data/round-3/unconstrained-mysql-8.4-skus-100000.json
[r3-u-my-100000-plans]: 0031-spike-data/round-3/unconstrained-mysql-8.4-skus-100000-plans.txt
[r3-u-my-100000-scan]: 0031-spike-data/round-3/unconstrained-mysql-8.4-skus-100000-scan.tsv

### Proposed RFC edits after Round 3

- Keep the catalog proof, the `count(distinct)` check and the required `keyValidation`; round 3 confirmed that a
  proved `CHECK` renders the same SQL as `TRUST`.
- The proof lookup must add no round trip once answered: resolve the target relation once per persistence
  factory and drop the per-statement savepoint. Document that a proof follows the relation resolved at first use.
- The `CHECK` cost note should use the unconstrained round-3 figures: within 1.11× through 10,000 target keys and
  up to 1.20× at 100,000 keys on the statement-check routes, measured with the probe cost included.
- Record the Round 3 miss (8 of 30 constrained cells over 1.05×) in the spike plan.

## Round 4

Round 4 follows the round-3 miss. Round 3 showed that a proved `CHECK` renders the same SQL as `TRUST` and that the
misses came from the proof lookup: three round trips per statement before the cache is read. Round 4 changes only
that lookup:

- **Resolve once per factory.** The cache is keyed by persistence factory and mapped key (entity and key
  attributes), not by the resolved relation. The first checked statement for a mapped key resolves the target
  relation and probes its unique index on the read transaction's connection, under a savepoint, as in round 3. The
  answer, positive or negative, a failed probe included, is kept for the factory's lifetime.
- **No round trip once answered.** A statement whose mapped key has a cached answer takes no savepoint, runs no
  resolve query and touches no JDBC connection for the proof.
- **First-use resolution.** A proof follows the relation resolved at first use. An unqualified table resolves
  through the connection's `search_path` (PostgreSQL) or default schema (MySQL) at that moment; a later connection
  that resolves the same mapping to another relation reuses the first answer. The RFC documents this alongside the
  collation contract; a schema-qualified mapping has no such caveat.

The routes, sizes, servers, fixtures, harness, forks, iterations and verdict statistic are the same as round 3.

### Claim (set before the run)

1. **Constrained target.** The `CHECK`/`TRUST` median is at most **1.05×** in all 30 route, server and size cells.
   A miss changes the RFC, never the limit.
2. **No added JDBC calls.** A test on PostgreSQL and MySQL counts the JDBC calls a read makes. After the first
   checked read of a mapped key, a `CHECK` read on a proved key makes exactly the calls of the same read with
   `TRUST`: no savepoint, no release and no extra statement. This gate is deterministic; a failure is a miss.
3. **A/A control.** In both fixtures, a second `TRUST` form runs with the same interleaving as `CHECK`. Its
   `TRUST`/`TRUST` median per cell is published next to the `CHECK` ratios. It is not gated and does not excuse a
   miss under claim 1; it measures how far identical SQL drifts on this harness.
4. **Unconstrained target.** As in round 3: all 30 `CHECK`/`TRUST` medians are measured and published in the cost
   note, not gated.

### Reproduce round 4

Run from the repository root. Each fixture writes to its own directory under the benchmark output.

```sh
key_join_verify() {
  ./mvnw -o -q verify -pl model-query-tck -am -Pbenchmarks -Dsurefire.failIfNoSpecifiedTests=false \
    -Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0 "$@"
}
benchmarks=model-query-tck/src/test/java/com/rey/modelquery/tck/benchmarks
set --
for constraint in true false; do
  for skus in 50 10000 100000; do
    out="$(pwd)/model-query-tck/target/benchmarks/round-4/$constraint/$skus"
    for server in postgresql:17 mysql:8.4; do
      vendor=${server%:*}
      version=${server#*:}
      key_join_verify -Dtest=KeyJoinBenchmarkRunner -Dbenchmarks.vendor="$vendor" -Dbenchmarks.db.version="$version" \
        -Dbenchmarks.keyjoin.skus="$skus" -Dbenchmarks.keyjoin.targetConstraint="$constraint" \
        -Dbenchmarks.out.dir="$out" || exit 1
      set -- "$@" "$out/$vendor-$version.json"
    done
  done
done
python3 "$benchmarks/summarize.py" --key-join --round-4 "$@"
```

### Round 4 results: claim met

Hibernate 7.4.14.Final, PostgreSQL 17.11 and MySQL 8.4.13, 387,653 lines, 8 forks per form, four forms
(`CHECK`, `TRUST`, `TRUST` A/A, id join). Median ratios per cell; the full table with fork ranges and Welch bounds is
the summarizer output of the reproduce block above (exit 0).

**Claim 1, constrained target (limit 1.05×): 30 of 30 cells pass.** The highest is PostgreSQL page at 50 keys,
1.048×. Round 3's unexplained PostgreSQL grouped count at 100,000 keys (1.12×) is 1.001×.

| Server | SKUs | page | export | count | inline total | grouped count |
|---|---:|---:|---:|---:|---:|---:|
| PostgreSQL 17 | 50 | 1.048 | 0.966 | 0.999 | 1.001 | 0.997 |
| MySQL 8.4 | 50 | 0.999 | 1.002 | 0.998 | 1.000 | 0.998 |
| PostgreSQL 17 | 10,000 | 1.010 | 1.000 | 1.000 | 0.990 | 1.003 |
| MySQL 8.4 | 10,000 | 1.008 | 1.000 | 1.003 | 1.002 | 0.995 |
| PostgreSQL 17 | 100,000 | 1.007 | 0.956 | 0.999 | 0.998 | 1.001 |
| MySQL 8.4 | 100,000 | 0.965 | 0.996 | 0.999 | 1.000 | 1.004 |

**Claim 2, no added JDBC calls: met.** `KeyJoinJdbcCallsTest` passes on PostgreSQL and MySQL: after the first checked
read, a warm `CHECK` read on a proved key prepares the same SQL and makes the same JDBC calls as `TRUST`, with no
savepoint. On the round-3 cache it failed with `setSavepoint`, a resolve statement and `releaseSavepoint` before every
read.

**Claim 3, A/A control (`TRUST`/`TRUST`, published, not gated).**

| Fixture | Server | SKUs | page | export | count | inline total | grouped count |
|---|---|---:|---:|---:|---:|---:|---:|
| Constrained | PostgreSQL 17 | 50 | 1.032 | 1.002 | 1.001 | 1.003 | 0.999 |
| Constrained | MySQL 8.4 | 50 | 1.017 | 1.003 | 1.013 | 1.003 | 1.000 |
| Constrained | PostgreSQL 17 | 10,000 | 0.995 | 1.000 | 1.009 | 0.997 | 0.997 |
| Constrained | MySQL 8.4 | 10,000 | 1.029 | 1.000 | 1.002 | 1.002 | 0.993 |
| Constrained | PostgreSQL 17 | 100,000 | 0.992 | 1.003 | 1.002 | 1.001 | 1.003 |
| Constrained | MySQL 8.4 | 100,000 | 0.997 | 1.007 | 1.001 | 0.999 | 1.004 |
| Unconstrained | PostgreSQL 17 | 50 | 0.993 | 1.000 | 1.002 | 0.999 | 1.000 |
| Unconstrained | MySQL 8.4 | 50 | 0.967 | 0.997 | 1.060 | 0.996 | 1.002 |
| Unconstrained | PostgreSQL 17 | 10,000 | 1.099 | 1.045 | 0.994 | 1.017 | 1.004 |
| Unconstrained | MySQL 8.4 | 10,000 | 0.700 | 0.994 | 1.002 | 1.001 | 0.997 |
| Unconstrained | PostgreSQL 17 | 100,000 | 0.948 | 1.023 | 1.076 | 1.062 | 1.130 |
| Unconstrained | MySQL 8.4 | 100,000 | 0.989 | 1.006 | 1.044 | 1.008 | 0.990 |

Identical SQL stays within 0.99–1.03× in the constrained fixture. The unconstrained fixture drifts further: up to
1.13× (PostgreSQL grouped count at 100,000 keys) and 0.70× (MySQL page at 10,000 keys, where one `TRUST` fork ran
2.2–4.3 ms/op). A single unconstrained cell's ratio therefore carries about ±0.1 of harness noise.

**Claim 4, unconstrained target (`CHECK`/`TRUST`, published, not gated).**

| Server | SKUs | page | export | count | inline total | grouped count |
|---|---:|---:|---:|---:|---:|---:|
| PostgreSQL 17 | 50 | 1.274 | 0.991 | 1.031 | 1.023 | 1.019 |
| MySQL 8.4 | 50 | 0.971 | 1.000 | 0.984 | 1.001 | 1.004 |
| PostgreSQL 17 | 10,000 | 1.090 | 1.034 | 1.021 | 1.065 | 1.032 |
| MySQL 8.4 | 10,000 | 0.732 | 1.038 | 0.966 | 1.001 | 1.006 |
| PostgreSQL 17 | 100,000 | 1.197 | 1.140 | 1.182 | 1.114 | 1.127 |
| MySQL 8.4 | 100,000 | 1.075 | 1.136 | 1.180 | 1.118 | 1.159 |

With the probe cost gone, the statement-check routes stay within 1.07× through 10,000 target keys and reach
1.11–1.18× at 100,000. The page route carries the row guard: 1.27× at 50 keys on PostgreSQL (2.21× in round 3),
within noise elsewhere except PostgreSQL at 100,000 keys (1.20×).

### Round 4 data

Files follow round 3's naming under [`0031-spike-data/round-4/`](0031-spike-data/round-4/): per fixture, server and
target size, the JMH JSON (`<fixture>-<server>-skus-<n>.json`), the plans (`…-plans.txt`) and the audit samples
(`…-scan.tsv`).

### Proposed RFC edits after Round 4

- Adopt the round-4 proof lookup: one resolve and probe per persistence factory and mapped key, at the first checked
  read inside a transaction, outside any lock; a cached answer makes no JDBC call; a read outside a transaction keeps
  the runtime check and caches nothing; a failed probe caches a negative answer.
- Document that a proof follows the relation resolved at first use (an unqualified table under a later
  `search_path` or default-schema change reuses it), next to the collation contract.
- `CHECK` cost note from the unconstrained round-4 figures: within 1.07× through 10,000 target keys and 1.11–1.18× at
  100,000 on the statement-check routes; the row-guarded page up to 1.27×; a proved key costs the same as `TRUST`.
- Record round 3's miss and round 4's pass (30 of 30 at 1.05×) in the spike plan.
