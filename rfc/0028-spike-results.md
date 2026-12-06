# RFC 0028 acceptance spike results

Completed on 2026-12-06 on a local spike branch, kept local and not merged: the `spike-rfc0028` test
module and the executor prototype guarded by `mq.spike.windowCount=true` (property-off behavior is
the baseline) named below are not in this repository. Outcome: RFC 0028 is not adopted (D-268), and
the H2 defect found here is refused with `MQ4018` (D-269).

| Gate | Verdict | Evidence / decision |
| --- | --- | --- |
| Correctness | PASS | 480/480 parity cases; all (a)–(l) built on all ten cells; no blocked cells. |
| Performance A | FAIL | 10/30 size comparisons pass; 0/10 at 1M groups meet the required 2× speedup. |
| Timeout | PASS | All eight PostgreSQL/MySQL lanes cancel a 1-second window count in 1,012–1,083 ms. |
| createCountQuery replacement | FAIL | 4/30 comparisons meet the ≤1.10× provider threshold. Keep the existing provider preference. |
| Part B | FAIL / DROP | 159–241 MB allocated for 1M groups, versus a strict <5 MB limit, in every lane. |
| Part C | PASS / none | No admissible remaining LEFT join; inventory and existing SQL behavior pinned. |

Part A fails its latency gate despite exact count parity. Do not promote this window-count prototype
or replace `createCountQuery()` on this evidence. Part B also fails its acceptance gate. Part C requires
no new pruning implementation. The RFC owner owns those acceptance decisions; this branch remains a spike.

The matrix is Hibernate 6.6.58.Final and 7.4.11.Final × H2 2.2.224, PostgreSQL 14/17, and MySQL
8.0.31/8.4. PostgreSQL 14 uses the newly cached `postgres:14-alpine` image and now has 48/48 passes
on both lines. Optional MariaDB was not run. No required shape or cell remains unbuilt.
The run used JDK 21.0.8, Maven offline, Docker 27.4, and the project's Testcontainers 2.0.5.

Correctness and H2 investigation
------------------------------

The prototype appends `count(1) over ()` to today's client-side grouped count selection before the
renderer preflight, then reads at most one Tuple; no row yields zero. The provider-count branch and
unsupported-window fallback remain controls. All six diagnostics cases for H2 shape (i) are now
classified as baseline defects with exact parity, rather than Part A failures. Baseline and window
match totals and full MQ2701/MQ2702/MQ4016 diagnostics everywhere else. The probes repeat counts to
check request independence, check SQL shape, and compare INLINE_COUNT pages to COUNT pages.
The standalone window path adds no derived table and executes one statement. H2 already inlines some
sources in the baseline. A past-end INLINE_COUNT page still executes its page statement plus the
existing count fallback; it is not claimed as a one-statement page.

**H2 verdict: library defect on main** (since refused on H2 below 2.3, D-269). It is not a fixture error or covered by a recorded D-n.
On both Hibernate lines, the same healthy source-over-source query returns `[]` from `list()` and
transactional `stream()` on H2; PostgreSQL 17 returns four groups from both operations. Both count
paths on H2 return zero, and the depth/cycle variants return zero without MQ2701/MQ2702. There are
six affected count cases across the two lines. The baseline list/stream paths are unchanged relative
to `main`; the only production diff is the guarded count prototype. No library fix was attempted.
This establishes the library-visible baseline defect, not which provider/database component causes it.

Minimal reproduction: use `Fixture.chained(1, 8)` in `ChainedReadTest`, with these fixture rows:
`(id,parentId) = (1,null),(2,1),(3,1),(4,2),(5,4),(100,101),(101,100)`.
The healthy seed excludes the disconnected cycle. The query has a plain source rooted on a recursive
source, projecting id and level, then groups the outer source by level and counts id:

```java
var id = ColumnField.over(Chained.class, TREE, NODE_ID).named("id");
var level = ColumnField.over(Chained.class, TREE, DEPTH).named("level");
var source = SourceQuery.builder(Chained.class, TREE, SelectSet.of(id, level), PrimaryKey.of(id),
        tree(1, 8, false)).build();
var root = TableField.source(Chained.class);
var key = ColumnField.over(Group.class, root, level);
var n = Agg.<Group>count(ColumnField.over(Group.class, root, id));
var query = ModelQuery.builder(root, row -> new Group(row.get(key), row.get(n)), source)
        .select(SelectSet.of(key, n)).groupBy(key).build();
```

Expected groups, disregarding order: `(level,n) = (0,1),(1,2),(2,1),(3,1)`; expected count 4.
Actual H2: no rows and count 0 on both lines. Actual PostgreSQL 17: all four rows and count 4.
`Fixture` supplies the complete entity/field/source definitions; `ChainedReadTest` is the executable
reproduction. Full list/stream SQL for both lines is in the four `*-reads.tsv` files.

The differing clause is the plain outer source: H2 renders
`FROM (SELECT ... FROM var_1 ... ) cte11_0(mq_id,mq_level)`, while PostgreSQL 17 retains
`, cte1 (...) AS (SELECT ... FROM var_1 ...)` and `FROM cte1 cte11_0`.
H2 also emulates `CYCLE` with array path expressions; PostgreSQL uses native `CYCLE ... USING path`.
Both SQL statements include their recursive anchor and select depth-check columns before cycle-check
columns. Those two proposed explanations do not describe the observed SQL. Here is the complete
Hibernate 7.4 list SQL (placeholders preserved):

H2:

```sql
with recursive var_1 (mq_id,mq_parentId,mq_tag,mq_level,mqCycleMark,path) as (select
n1_0.id,n1_0.parentId,n1_0.tag,0,false,array[n1_0.id] from spike_nodes n1_0 where n1_0.id=? union all select
n2_0.id,n2_0.parentId,n2_0.tag,(var_11_0.mq_level+cast(? as integer)),case when
array_contains(var_11_0.path,n2_0.id) then true else false end,var_11_0.path||array[n2_0.id] from var_1
var_11_0,spike_nodes n2_0 where n2_0.parentId=var_11_0.mq_id and var_11_0.mq_level<? and
not(var_11_0.mqCycleMark)) select cte11_0.mq_level c0,count(cte11_0.mq_id) c1,(select min(var_13_0.mq_id) from
var_1 var_13_0 where var_13_0.mq_level>?) c2,(select min(var_14_0.mq_id) from var_1 var_14_0 where
var_14_0.mqCycleMark) c3 from (select var_12_0.mq_id,var_12_0.mq_level from var_1 var_12_0 where
var_12_0.mq_level<=? and not(var_12_0.mqCycleMark)) cte11_0(mq_id,mq_level) group by c0
```

PostgreSQL 17:

```sql
with recursive var_1 (mq_id,mq_parentId,mq_tag,mq_level) as (select n1_0.id,n1_0.parentId,n1_0.tag,0 from
spike_nodes n1_0 where n1_0.id=? union all select n2_0.id,n2_0.parentId,n2_0.tag,(var_11_0.mq_level+cast(? as
integer)) from var_1 var_11_0,spike_nodes n2_0 where n2_0.parentId=var_11_0.mq_id and var_11_0.mq_level<?) cycle
mq_id set mqCycleMark to true default false using path,cte1 (mq_id,mq_level) as (select
var_12_0.mq_id,var_12_0.mq_level from var_1 var_12_0 where var_12_0.mq_level<=? and not(var_12_0.mqCycleMark))
select cte11_0.mq_level,count(cte11_0.mq_id),(select min(var_13_0.mq_id) from var_1 var_13_0 where
var_13_0.mq_level>?),(select min(var_14_0.mq_id) from var_1 var_14_0 where var_14_0.mqCycleMark) from cte1
cte11_0 group by 1
```

Decision review: D-147 describes per-row recursive check reevaluation and H2 composite-cycle
limitations; D-185 describes joined CTE inlining/check evaluation; D-192 concerns provider
`createCountQuery()` losing joined-source CTEs. None permits an empty healthy list/stream result for
this query. D-150 explicitly admits a plain source over a recursive source and propagates its checks.
The reproduction is left for a separate baseline defect investigation, owned by the library maintainer.

Performance and spill evidence
------------------------------

Each lane loads 1,000,000 distinct primary-key groups once using set-based SQL, reuses that table for
1k/100k/1M, and measures the real executor count paths in the same JVM. The stub forces today's client
fallback or the window prototype; the third path enables the provider's actual `createCountQuery()`.
Every measured count is checked against the exact group count. Every SQL is captured; the evidence
test distinguishes client keys from provider-derived counts and checks the window clause.

Each path has two untimed warmups and ten warm measured runs. Reported medians average the middle
two samples. Performance A requires window/client ≤1.20 at 1k and ≤0.50 at 100k/1M on every cell.
Replacement requires window/provider ≤1.10 at every size. Milliseconds below; smaller ratios are better.

| Hibernate | Vendor | Groups | Window ms | Client ms | Provider ms | W/C; A | W/P; replacement |
| --- | --- | ---: | ---: | ---: | ---: | --- | --- |
| 6.6 | h2 | 1,000 | 1.780 | 1.161 | 1.415 | 1.533 FAIL | 1.258 FAIL |
| 6.6 | h2 | 100,000 | 33.075 | 11.866 | 9.206 | 2.787 FAIL | 3.593 FAIL |
| 6.6 | h2 | 1,000,000 | 418.082 | 135.680 | 108.613 | 3.081 FAIL | 3.849 FAIL |
| 6.6 | postgresql14 | 1,000 | 2.508 | 2.178 | 2.245 | 1.152 PASS | 1.117 FAIL |
| 6.6 | postgresql14 | 100,000 | 18.233 | 50.254 | 10.834 | 0.363 PASS | 1.683 FAIL |
| 6.6 | postgresql14 | 1,000,000 | 163.203 | 219.431 | 89.632 | 0.744 FAIL | 1.821 FAIL |
| 6.6 | postgresql17 | 1,000 | 2.769 | 2.234 | 2.518 | 1.239 FAIL | 1.100 PASS |
| 6.6 | postgresql17 | 100,000 | 15.601 | 19.526 | 10.019 | 0.799 FAIL | 1.557 FAIL |
| 6.6 | postgresql17 | 1,000,000 | 145.705 | 227.749 | 88.354 | 0.640 FAIL | 1.649 FAIL |
| 6.6 | mysql8.0.31 | 1,000 | 3.774 | 4.325 | 3.800 | 0.873 PASS | 0.993 PASS |
| 6.6 | mysql8.0.31 | 100,000 | 23.251 | 35.480 | 18.326 | 0.655 FAIL | 1.269 FAIL |
| 6.6 | mysql8.0.31 | 1,000,000 | 911.898 | 304.997 | 257.249 | 2.990 FAIL | 3.545 FAIL |
| 6.6 | mysql8.4 | 1,000 | 2.037 | 2.425 | 1.763 | 0.840 PASS | 1.155 FAIL |
| 6.6 | mysql8.4 | 100,000 | 15.000 | 32.468 | 10.260 | 0.462 PASS | 1.462 FAIL |
| 6.6 | mysql8.4 | 1,000,000 | 584.534 | 264.766 | 203.623 | 2.208 FAIL | 2.871 FAIL |
| 7.4 | h2 | 1,000 | 1.403 | 0.983 | 1.382 | 1.427 FAIL | 1.015 PASS |
| 7.4 | h2 | 100,000 | 34.385 | 14.285 | 11.920 | 2.407 FAIL | 2.885 FAIL |
| 7.4 | h2 | 1,000,000 | 386.792 | 162.059 | 91.369 | 2.387 FAIL | 4.233 FAIL |
| 7.4 | postgresql14 | 1,000 | 2.746 | 2.810 | 2.006 | 0.977 PASS | 1.369 FAIL |
| 7.4 | postgresql14 | 100,000 | 17.238 | 20.913 | 10.286 | 0.824 FAIL | 1.676 FAIL |
| 7.4 | postgresql14 | 1,000,000 | 142.779 | 208.675 | 86.772 | 0.684 FAIL | 1.645 FAIL |
| 7.4 | postgresql17 | 1,000 | 2.704 | 3.271 | 2.884 | 0.827 PASS | 0.938 PASS |
| 7.4 | postgresql17 | 100,000 | 20.058 | 24.217 | 10.004 | 0.828 FAIL | 2.005 FAIL |
| 7.4 | postgresql17 | 1,000,000 | 150.006 | 194.760 | 90.155 | 0.770 FAIL | 1.664 FAIL |
| 7.4 | mysql8.0.31 | 1,000 | 4.792 | 4.722 | 3.971 | 1.015 PASS | 1.207 FAIL |
| 7.4 | mysql8.0.31 | 100,000 | 23.253 | 41.121 | 17.630 | 0.565 FAIL | 1.319 FAIL |
| 7.4 | mysql8.0.31 | 1,000,000 | 855.220 | 305.159 | 270.932 | 2.803 FAIL | 3.157 FAIL |
| 7.4 | mysql8.4 | 1,000 | 2.586 | 2.526 | 1.693 | 1.024 PASS | 1.527 FAIL |
| 7.4 | mysql8.4 | 100,000 | 15.348 | 36.307 | 10.879 | 0.423 PASS | 1.411 FAIL |
| 7.4 | mysql8.4 | 1,000,000 | 586.166 | 249.856 | 221.867 | 2.346 FAIL | 2.642 FAIL |

Loads took 0.580–3.158 seconds per lane (info only), well below ten minutes.
No shared cross-lane schema or reduced-size substitution was needed.

Spill deltas are informational and span ten measured runs, after warmups. Every MySQL 1M window
and provider path creates 10 disk temporary tables per lane; client paths create zero. Smaller
MySQL sizes create zero. PostgreSQL 14 reports 18,000,000 temp bytes at 100k and 180,000,000 at 1M
for the window path on both lines. PostgreSQL 17 reports 3,600,000 and 162,000,000 respectively.
Other measured PostgreSQL paths report zero. PostgreSQL's statistics are asynchronous, so the observed
delta may lag the work despite idle flush intervals; do not treat it as exact per-statement attribution.
H2 spill accounting is outside the requested counters. All raw counter deltas are retained in TSVs.

Timeout and Part B
------------------

Cancellation uses the AC-EXE-09 pattern: a prohibitively expensive cross join over the full table,
a non-indexed impossible expression predicate, a grouped window count, and a one-second query timeout.
The probe requires JPA `QueryTimeoutException`, a single SQL with the window clause, and return within
15 seconds. All eight PostgreSQL/MySQL cases pass; H2 cancellation is not a requested gate.

Part B streams a keys-only grouped Tuple query through `ProviderSupport.resultStream` inside an active
transaction, with a positive PostgreSQL fetch size and MySQL row-by-row streaming. It consumes 1M
rows without model mapping and uses ThreadMXBean allocated bytes on the consuming thread; driver/provider
allocations on that thread are included. One warmup precedes three measured allocations. Each must be
strictly below 5,000,000 bytes. This is the isolated SPI allocation probe; no engine Part B implementation
is claimed. The separate outside-transaction stream succeeds in every lane without MQ2101.

| Hibernate | Vendor | Three allocations (decimal MB) | Part B | Cancellation ms |
| --- | --- | --- | --- | --- |
| 6.6 | h2 | 180.614, 180.614, 180.614 | FAIL | not required |
| 6.6 | postgresql14 | 159.127, 159.127, 159.127 | FAIL | 1017.960 PASS |
| 6.6 | postgresql17 | 159.127, 159.127, 159.127 | FAIL | 1019.956 PASS |
| 6.6 | mysql8.0.31 | 240.927, 240.927, 240.927 | FAIL | 1025.934 PASS |
| 6.6 | mysql8.4 | 240.927, 240.927, 240.927 | FAIL | 1038.813 PASS |
| 7.4 | h2 | 180.615, 180.617, 180.615 | FAIL | not required |
| 7.4 | postgresql14 | 159.127, 159.127, 159.128 | FAIL | 1011.991 PASS |
| 7.4 | postgresql17 | 159.127, 159.127, 159.128 | FAIL | 1028.860 PASS |
| 7.4 | mysql8.0.31 | 241.077, 241.077, 241.077 | FAIL | 1047.675 PASS |
| 7.4 | mysql8.4 | 241.077, 241.077, 241.077 | FAIL | 1083.326 PASS |

Part C inventory and proof rules
-------------------------------

The inventory pins all 669 TCK SQL lines containing a count selection or GROUP BY, plus 265 Java
count call-site candidates. These are conservative supersets: they include aggregate field factories
and value/list reads near count shapes. Each SQL candidate is pinned by path, line, SHA-256, and a
nonempty exclusion reason. No candidate list is allowed to be empty; changes require reinspection.

An admissible join must be owning-side, single-valued LEFT, join only the target primary key, have no
TREAT/source/entity/customizer origin, and have no target SQLRestriction/filter/soft-delete/tenant
restriction. WHERE/GROUP BY/HAVING must not read it. Count/group row multiplicity, including HAVING
`count(*) > 2`, must remain unchanged. INNER joins remain ineligible even with `optional=false`.
No remaining candidate satisfies the full rule. The remaining LEFT families are:

| TCK family | Reason no join is admissible |
| --- | --- |
| agg-28-identity-count | Aggregate value reads target identity; it is not an unused count join. |
| agg-29-filtered-left-count | Aggregate value reads target id; the separate count-group projection is already pruned. |
| col-34-reads | WHERE reads target identity, including dangling-reference behavior. |
| col-35-group-by-id | GROUP BY reads target identity; substituting an FK can alter dangling-reference semantics. |
| col-52-joined | JOINED subtype/TREAT and subtype predicates exclude the join. |
| exe-30-element-filters | Element collection is not a single-valued join; correlated predicates read it. |
| flt-28-lifted-nested-or | Lifted correlated predicate/value read uses the target name. |
| flt-29-lifted-count-statement | WHERE reads the target name through a lifted subquery. |
| flt-29-lifted-values | Restricted ON/lifted value read uses the target name. |
| src-42-left-joins | Source join is excluded from the rule. |
| src-48-joined-tree | Recursive source join and propagated checks are excluded. |
| src-50-grouped-walk | Recursive source join/grouping and propagated checks are excluded. |

The ordinary owning-side FK example is `OrderEntity.referrer` → `CustomerEntity.id`; its owning FK
and target PK mappings were checked, along with absence of target restrictions. Its remaining count
candidates read the target or are already pruned. No INNER join is proposed for removal.
`PartCInventoryTest` pins a harmless unused LEFT as already absent from baseline SQL, a filtering
INNER as retained, and a grouped target-reading LEFT as retained, with counts 7, 6, and 4 respectively.
No TCK golden was rewritten and no new pruning behavior was added.

Validation and rerun
--------------------

All ten correctness probes, both list/stream reproductions, all ten benchmark probes, the evidence
check, and the Part C inventory/pinning checks were run. Benchmark tests deliberately fail on their
acceptance gates: five failing benchmark tests per Hibernate line, zero execution errors. Evidence
and Part C checks pass on both lines. A negative control removed the window clause from one recorded
window SQL: `BenchmarkEvidenceTest` failed with exit 1; original bytes were restored and it passed.
Compile errors encountered while adding the spike harness were fixed before these completed runs.

From the repository root, with JDK 21, cached dependencies and images, rerun:

```sh
python3 spike-rfc0028/run.py 6.6 'Rfc0028*,ChainedReadTest,PartCInventoryTest' --log target/rfc0028-logs/matrix-6.6.log
python3 spike-rfc0028/run.py 7.4 'Rfc0028*,ChainedReadTest,PartCInventoryTest' --log target/rfc0028-logs/matrix-7.4.log
python3 spike-rfc0028/run.py 6.6 BenchmarkEvidenceTest,PartCInventoryTest --log target/rfc0028-logs/evidence-6.6.log
python3 spike-rfc0028/run.py 7.4 BenchmarkEvidenceTest,PartCInventoryTest --log target/rfc0028-logs/evidence-7.4.log
```

The first two commands should end `EXIT_CODE=1` for the recorded gate failures. The last two should
end `EXIT_CODE=0`. The watchdog caps each Maven process and propagates every nonzero exit.
Its underlying command is `./mvnw -o -q verify -pl spike-rfc0028 -am -Dtest=<selector>
-Dsurefire.failIfNoSpecifiedTests=false`; Hibernate 7.4 adds
`-Dhibernate.version=7.4.11.Final -Djakarta-persistence.version=3.2.0`.
Use `Rfc0028HibernatePostgreSql14Test` to rerun just PG14 correctness,
`ChainedReadTest` for the H2/PG17 reproduction, or `Rfc0028BenchmarkPostgreSql14Test` for one full-size lane.
No full-project or two-line verify was run; no JPA test class was changed.

Files: root module registration; guarded executor prototype; the test-only `spike-rfc0028` module;
this report and `0028-spike-data` correctness/read/benchmark/allocation/inventory evidence.
AC-EXE-09 cancellation and R-EXE-03/R-EXE-05/R-EXE-15 count/INLINE_COUNT/timeout behavior are probed
in this spike. This does not add permanent TCK acceptance coverage or change the spec.

Commands actually completed in round 2 (last output line verbatim):

- PG14, 6.6:

  ```sh
  ./mvnw -o -q verify -pl spike-rfc0028 -am -Dtest=Rfc0028HibernatePostgreSql14Test -Dsurefire.failIfNoSpecifiedTests=false
  ```

  Last line: `EXIT_CODE=0`.

- PG14, 7.4:

  ```sh
  ./mvnw -o -q verify -pl spike-rfc0028 -am -Dtest=Rfc0028HibernatePostgreSql14Test -Dsurefire.failIfNoSpecifiedTests=false -Dhibernate.version=7.4.11.Final -Djakarta-persistence.version=3.2.0
  ```

  Last line: `EXIT_CODE=0`.

- Reads, 6.6:

  ```sh
  ./mvnw -o -q verify -pl spike-rfc0028 -am -Dtest=ChainedReadTest -Dsurefire.failIfNoSpecifiedTests=false
  ```

  Last line: `EXIT_CODE=0`.

- Reads, 7.4:

  ```sh
  ./mvnw -o -q verify -pl spike-rfc0028 -am -Dtest=ChainedReadTest -Dsurefire.failIfNoSpecifiedTests=false -Dhibernate.version=7.4.11.Final -Djakarta-persistence.version=3.2.0
  ```

  Last line: `EXIT_CODE=0`.

- H2 benchmark + parity, 6.6:

  ```sh
  python3 spike-rfc0028/run.py 6.6 Rfc0028BenchmarkH2Test,Rfc0028HibernateH2Test --log target/rfc0028-logs/benchmark-h2-6.6.log
  ```

  Last line: `EXIT_CODE=1`.

- Other benchmarks + parity, 6.6:

  ```sh
  python3 spike-rfc0028/run.py 6.6 Rfc0028BenchmarkPostgreSql14Test,Rfc0028BenchmarkPostgreSql17Test,Rfc0028BenchmarkMySql8031Test,Rfc0028BenchmarkMySql84Test,Rfc0028HibernatePostgreSql14Test,Rfc0028HibernatePostgreSql17Test,Rfc0028HibernateMySql8031Test,Rfc0028HibernateMySql84Test,ChainedReadTest --log target/rfc0028-logs/matrix-6.6.log
  ```

  Last line: `EXIT_CODE=1`.

- Full spike matrix, 7.4:

  ```sh
  python3 spike-rfc0028/run.py 7.4 'Rfc0028*,ChainedReadTest,PartCInventoryTest' --log target/rfc0028-logs/matrix-7.4.log
  ```

  Last line: `EXIT_CODE=1`.

- Evidence + inventory, 6.6:

  ```sh
  python3 spike-rfc0028/run.py 6.6 BenchmarkEvidenceTest,PartCInventoryTest --log target/rfc0028-logs/evidence-6.6.log
  ```

  Last line: `EXIT_CODE=0`.

- Evidence + inventory, 7.4:

  ```sh
  python3 spike-rfc0028/run.py 7.4 BenchmarkEvidenceTest,PartCInventoryTest --log target/rfc0028-logs/evidence-7.4.log
  ```

  Last line: `EXIT_CODE=0`.

- Missing-window negative control:

  ```sh
  python3 spike-rfc0028/run.py 6.6 BenchmarkEvidenceTest --log target/rfc0028-logs/evidence-negative.log
  ```

  Last line: `EXIT_CODE=1`.

- Restored evidence:

  ```sh
  python3 spike-rfc0028/run.py 6.6 BenchmarkEvidenceTest --log target/rfc0028-logs/evidence-final-6.6.log
  ```

  Last line: `EXIT_CODE=0`.

- Final checks, 6.6:

  ```sh
  python3 spike-rfc0028/run.py 6.6 BenchmarkEvidenceTest,PartCInventoryTest,ChainedReadTest --log target/rfc0028-logs/final-6.6.log
  ```

  Last line: `EXIT_CODE=0`.

- Final checks, 7.4:

  ```sh
  python3 spike-rfc0028/run.py 7.4 BenchmarkEvidenceTest,PartCInventoryTest,ChainedReadTest --log target/rfc0028-logs/final-7.4.log
  ```

  Last line: `EXIT_CODE=0`.

The negative-control wrapper itself ended `NEGATIVE_CONTROL=PASS (missing window rejected; EXIT_CODE=1; original data restored)`.
The benchmark exits of 1 are acceptance failures; the negative-control exit of 1 is intentional.
An initial formatting audit flagged empty final TSV fields as trailing whitespace; those fields are
valid TSV and are preserved. Two Java lines were wrapped without changing their expressions.
The corrected portability/whitespace audit passes. Tracked-file `git diff --check` commands for
`pom.xml` and `DefaultModelQueryExecutor.java` both produced no output and exited 0.
