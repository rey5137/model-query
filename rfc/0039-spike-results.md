# RFC 0039 acceptance spike — first children per parent

**Current decision.** The [re-spike](#re-spike) selects the ranked root without a Java fallback.
The first run below retains its original thresholds and verdicts.

**Return the draft for revision.** The ranked CTE as a top-level root gives the right page on all six
combinations. The cost targets failed, and the original semi-join loses rows on H2. Keep the root for
correctness and portability. The measured benefit is a bound on rows transferred and mapped.

## Verdicts

1. **Correct — met for the revised root.** Eight capped cases × 12 parents × six combinations gave
   576 ordered parent results equal to the one-parent reference. The keyed query also matched the standalone
   window source on all 72 parents.
2. **Bounded — met.** All 288 capped rounds returned exactly the sum of the per-parent minima, 936 rows
   altogether. In the cost fixture the cap returned 500 rows against 200,000 unbounded. All ranked forms
   still fed 200,000 rows into their window.
3. **Cost — missed.** Speedup over unbounded was 1.196–2.357× against a required 5×. Root time divided
   by source time was 1.024–1.727×. Only indexed MySQL met the 1.1× ceiling. Unindexed MySQL missed
   even though its ratio rounds to 1.10 at two decimal places.
4. **Rendering choice — alternative threshold missed.** Against the revised root, the semi-join's best
   speedup was 1.068× and inner-only's was 1.100×. Neither reached 1.2× on both vendors. The change from
   the draft semi-join to the root was a portability decision made before timing.
5. **Original rendering — missed.** On H2 both 6.6 and 7.4 returned zero of two filtered children and
   used seven binds for a six-bind budget with the semi-join. The root returned both children and used six
   binds in the two-key probe. Both lines expanded the shared key list and rebound it across rounds.

## Matrix

| Hibernate | H2 2.5.252 | PostgreSQL 17 | MySQL 8.4 |
|---|---|---|---|
| 6.6.58.Final | [H2][1] | [PG][2] | [MySQL][3] |
| 7.4.14.Final | [H2][4] | [PG][5] | [MySQL][6] |

[1]: 0039-spike-data/6.6.58.Final-h2-2.5.252.tsv
[2]: 0039-spike-data/6.6.58.Final-postgresql-17.tsv
[3]: 0039-spike-data/6.6.58.Final-mysql-8.4.tsv
[4]: 0039-spike-data/7.4.14.Final-h2-2.5.252.tsv
[5]: 0039-spike-data/7.4.14.Final-postgresql-17.tsv
[6]: 0039-spike-data/7.4.14.Final-mysql-8.4.tsv

Each TSV has form, case, metric and value. `matrix_root` and `matrix_source` are the generated fixture.
The H2 files also retain the earlier two-key and semi-join probes. The two server files on 7.4 include
all nine observations in nanoseconds, SQL with placeholders, and the plans in execution order.

### Correctness and returned rows

Twelve parents, two keys per round, cap two. An independent SQL read orders all eligible IDs for each parent.
The test takes the first two distinct IDs, checks each ordered list, then compares the whole page with
a one-parent-at-a-time load. The correlated reference lifts one parent's key into an `EXISTS`, with no
partition needed. The batched correlation uses two roots. Both paths rank before limiting.
The reference uses the batch capacity for the `groupWhen` decision, then reads one parent per statement.

The test replays each captured child statement with its actual JDBC binds and counts rows before Java
deduplication. All six combinations gave these results. Each number is the sum of the two parents'
individual minima for that round, including a one-child parent and an empty parent in rounds 3 and 6
of the ordinary keyed load.

| Case | Expected and actual rows by round | Total |
|---|---|---:|
| Keyed, tied scores and NULLs in database order | 4, 4, 1, 4, 4, 1 | 18 |
| Standalone window source | 4, 4, 1, 4, 4, 1 | 18 |
| Descending `nullsFirst`, including MySQL | 4, 4, 1, 4, 4, 1 | 18 |
| Correlated, explicit `nullsFirst` | 4, 4, 1, 4, 4, 1 | 18 |
| Customizer excludes nonpositive scores and NULLs | 4, 4, 1, 4, 4, 1 | 18 |
| Two groups with different lower bounds | 4, 3, 3, 4, 2, 2 | 18 |
| Twelve groups, `groupWhen` false uses the catch-all | 4, 4, 1, 4, 4, 1 | 18 |
| Many-to-many bag with a repeated pair | 4, 4, 4, 4, 4, 4 | 24 |
| `through` two collections, shared labels | 4, 4, 4, 4, 4, 4 | 24 |

The annotation processor rejects a source-backed `@Child` with `MQ3039`. The comparison reads the same
parent page, runs a standalone `@SourceModel` query over `ROW_NUMBER() OVER (PARTITION BY parent_id
ORDER BY score, id)` with the page keys and `ranking <= n` outside the window, and attaches the results
in Java. Its complete page equals the keyed page, including IDs, scores, parent keys and order. The source
annotation takes paths and directions. The explicit NULL precedence has a separate SQL oracle.
The MySQL probes require a `CASE WHEN score IS NULL` key inside the descending window. The TSVs
retain the actual expression.

## Timing method

Hibernate 7.4.14.Final. Each scratch database has 400,000 lines, 2,000 per parent. The first 100 of 200
parents with lines form the page. The remaining 100 make pushdown observable. The child order is ascending score
then ID, with ties, and the cap is five. The plain run has the primary key. The indexed run adds
`(parent_id, score, id)`. Both runs commit statistics collection before warm-up.

Each form gets three warm-ups and nine observations, rotating the starting form. Wall time covers the
parent and child loads through mapping and attachment, with SQL capture enabled for every form. Each
observation checks all 100 list sizes and the first five IDs per parent outside the timer. The unbounded
time ends after loading all children, before trimming. Plans replay the final child SQL and binds after
all samples for that index condition. The two alternative renderings change just the ranked match.
The semi-join reads the CTE in `EXISTS`. The inner-only root omits the outer key list.

### Observed milliseconds

Median [minimum–maximum]. Plain and indexed differ only in the additional child index and refreshed statistics.

| Vendor | Index | Form | Median [range], ms |
|---|---|---|---:|
| PostgreSQL | Plain | Root | 112.00 [109.85–114.14] |
| PostgreSQL | Plain | Unbounded | 133.95 [130.24–155.46] |
| PostgreSQL | Plain | Source | 87.26 [85.32–97.93] |
| PostgreSQL | Plain | Semi-join | 111.06 [109.83–112.83] |
| PostgreSQL | Plain | Inner only | 119.65 [115.70–121.40] |
| PostgreSQL | Indexed | Root | 60.32 [57.31–73.25] |
| PostgreSQL | Indexed | Unbounded | 142.19 [137.06–156.90] |
| PostgreSQL | Indexed | Source | 34.93 [34.58–42.32] |
| PostgreSQL | Indexed | Semi-join | 62.48 [60.59–68.46] |
| PostgreSQL | Indexed | Inner only | 70.37 [66.14–82.60] |
| MySQL | Plain | Root | 97.42 [92.13–101.67] |
| MySQL | Plain | Unbounded | 161.17 [154.96–178.76] |
| MySQL | Plain | Source | 88.18 [86.14–92.94] |
| MySQL | Plain | Semi-join | 91.22 [88.86–96.12] |
| MySQL | Plain | Inner only | 88.54 [85.73–95.09] |
| MySQL | Indexed | Root | 76.73 [74.86–87.14] |
| MySQL | Indexed | Unbounded | 146.31 [142.00–153.04] |
| MySQL | Indexed | Source | 74.89 [72.57–80.91] |
| MySQL | Indexed | Semi-join | 79.08 [76.36–81.05] |
| MySQL | Indexed | Inner only | 74.62 [73.63–81.01] |

Ratios use the unrounded medians. The last two columns measure the alternatives' speedups over the root.

| Vendor | Index | Unbounded / root ≥ 5 | Root / source ≤ 1.1 | Root / semi | Root / inner |
|---|---|---:|---:|---:|---:|
| PostgreSQL | Plain | 1.196 | 1.284 | 1.008 | 0.936 |
| PostgreSQL | Indexed | 2.357 | 1.727 | 0.966 | 0.857 |
| MySQL | Plain | 1.654 | 1.105 | 1.068 | 1.100 |
| MySQL | Indexed | 1.907 | 1.024 | 0.970 | 1.028 |

## EXPLAIN ANALYZE

Both vendors pushed the 100-key restriction below the source window, with and without the index.
The window received 200,000 of 400,000 lines. These are actual row counts for both index conditions.
The outer column counts rows delivered to the join or point lookups, separately from window input.

| Form | Window input | PostgreSQL window output | MySQL materialized | PostgreSQL outer | MySQL outer | Returned |
|---|---:|---:|---:|---:|---:|---:|
| Root | 200,000 | 500 | 200,000 | 200,000 | 500 | 500 |
| Unbounded | — | — | — | — | — | 200,000 |
| Source | 200,000 | 500 | 200,000 | — | — | 500 |
| Semi-join | 200,000 | 500 | 200,000 | 200,000 | 500 | 500 |
| Inner only | 200,000 | 500 | 200,000 | 400,000 | 500 | 500 |

**PostgreSQL 17.** The plain scan rejects 200,000 rows and sorts the other 200,000 before the window.
The index supplies that order via an index-only scan, with 200,000 heap fetches in this freshly loaded
fixture. The window run condition emits only five rows per partition. The standalone source finishes
without a second scan. The root and semi-join scan the table again and pass 200,000 rows into a hash
join or hash semi-join. Removing the outer key list doubles this input. Unbounded uses a sequential
scan and sorts 200,000 matches in both runs.

**MySQL 8.4.** The plain scan reads 400,000 rows. With the index a covering range scan reads 200,000.
MySQL still sorts for the window, materializes its 200,000 rows and filters them to 500. Each join
form then makes 500 primary-key lookups. The semi-join also removes duplicate matches with a temporary
table. Unbounded sorts and returns 200,000 rows.

### Collection DISTINCT

The extra probe takes the real many-to-many SQL over 100 orders, cap two, and replays its plan with only
the outer `DISTINCT` removed. Four copies of the first pair plus one of the second per order produce 500
join rows. Without deduplication the limit stops at 201 copies. With it the query returns all 200 pairs.
The timings below are individual EXPLAIN observations. They measure this small bag fixture only.

- PostgreSQL replaces a top-N heapsort on label ID with a quicksort on the projected columns followed by
  `Unique`. The estimated top cost stays 79.00. Execution time moves from 0.729 to 0.868 ms.
- MySQL replaces streaming with a temporary table that deduplicates before the final sort. The estimate
  moves from 1,394 for streaming to 1,403 for the temporary scan. The limit's last row arrives at
  0.839 ms with deduplication versus 0.788 ms without it.

## Bind limits and rebinds

The two-key test captures the actual JDBC SQL. Each of the three rounds has two expanded two-key matches,
one rank bind and one outer limit bind. With a budget of six, each statement fits exactly. Lowering the budget
to five splits two keys into two four-bind statements. A one-key statement fails preflight at three, even for
an empty page. A single child filter adds two binds. That one-key round fits at six and fails at five. Both
preflight failures raise `MQ1307` with zero statements captured.

A temporary fault on 7.4 gave the body an independent copy of the first key list and rebound only the outer
list. Order 3, the first parent of round two, received `[]` instead of `[9287, 14287]`. Restoring the shared
node restored all twelve items.

## Repeated pairs and the row limit

One order has label 1 twice in its bag. A different customer reaches label 1 through two orders. Each parent
also has labels 2 and 3. With `firstPerParent(2)`, the first pair appears twice in each input to the join,
yielding four copies. Before adding outer `DISTINCT`, both probes hit the three-row limit on 6.6 and raised
`MQ2603`. Java deduplication runs too late to recover label 2.

`DENSE_RANK` assigns the copies one position. For a collection join, the outer `SELECT DISTINCT` removes
copies of the same projected parent and child before the database applies the limit. Both probes returned
labels 1 and 2 on each line with the limit still present.

## Original semi-join failure on H2

The original probe registers one plain CTE and reads it only from a subquery in `WHERE EXISTS`. Both lines render
that reference on H2 as a derived table. Its first `DENSE_RANK` ranks **all** items. A second `EXISTS` uses
`INTERSECT` to compare the child ID, parent ID and that rank with a second window over the filtered rows.

For order 1 the quantities in descending order are 8, 7, 3 and 2. The last two items have ranks 3 and 4 in
the first window and ranks 1 and 2 in the second. Neither passes the first window's rank check. Matching
only on parent keys masked this issue because removing whole partitions preserves the ranks within each one.

Both copies of the two-key list expand to `IN (?,?)`. The outer `setMaxResults(5)` renders a final
`fetch first ? rows only`. The inner intersection adds another such limit. This produces **seven** JDBC
binds against a budget of six for two keys, rank and the outer limit. The engine's one-key preflight rejects
a three-bind budget with `MQ1307` before any parent SQL, but misses this extra bind.

The top-level root retains the filter in its sole window. Order 1 now returns IDs `[10001, 1]` on both lines.

## Proposed RFC edits before acceptance

1. **D-342 and Design.** Register the ordinary round's filtered query as a ranked CTE and add it as a
   top-level root through `SourceRenderer.register` and `from`. Join to the projecting child by parent key
   and every child key column. Keep `childRank <= n` outside. Partition by the round's parent expression
   and close the window order with the child key. Reuse the round builder for correlation, filters,
   customizers, key groups and order. Keep the same list parameter on both sides. No new SPI is needed.
2. **D-342 limits.** Apply outer `DISTINCT` for collection joins before `setMaxResults(keys × n + 1)`.
   Charge actual binds in preflight and sizing. Count both key expansions, both copies of filter and
   order binds, the rank bound and the provider's limit. Size from the budget remaining after fixed binds.
   Preserve `MQ1307` before parent SQL and the runtime `MQ2603` guard.
3. **Reference and acceptance.** Describe the one-parent ranked root and retain the lifted correlation
   inside `EXISTS` for that reference. Replace the required semi-join rendering probe with a filtered root
   probe on both lines. Keep the H2 failure as a regression case. Record the portability reason for the
   switch separately from claim 4. Claim 3 remains missed under its original thresholds.
4. **Motivation.** Suggested wording follows.

> A cap bounds the rows transferred and mapped. On this page it returned 500 children instead of 200,000.
> PostgreSQL 17 and MySQL 8.4 both pushed the page keys into a standalone window source. Both still
> processed 200,000 window inputs. A standalone source needs a separate query and application code to
> attach its results because a fetch plan cannot take a source-backed child. The ranked round supports
> collection paths and correlations directly. Its extra join can cost more than the standalone source.

## Reproduction

Use a fresh temporary output directory. The first command runs the default line, the second runs 7.4,
and the third enables timing on the two server vendors. The emitted matrix and timing fragments share
the four-column TSV layout above. The published files prefix the generated fixture forms with `matrix_`
to distinguish them from the earlier H2 probes.

```sh
out=$(mktemp -d)
run_spike() {
  ./mvnw -o -q verify -pl model-query-core,model-query-jpa,model-query-tck -am \
    -Dsurefire.failIfNoSpecifiedTests=false -Dspike.out="$out" "$@"
}
tests=FirstPerParentMatrixTest,FirstPerParentSpikeTest,FirstPerParentBenchTest
run_spike -Dtest="$tests"
run_spike -Dtest="$tests" -Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0
run_spike -Dtest=FirstPerParentBenchTest -Dspike.bench=true \
  -Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0
```

## Re-spike

**Select the ranked CTE root for M48, with no Java fallback.** Both SQL forms cleared the indexed speed
threshold against streamed Java trim. CTE-read saved substantial time on PostgreSQL, but its MySQL gain fell
short of the replacement threshold. Keep the top-level root, its two key lists, provider requirements and
rank-specific checks in the revised design. The original semi-join remains unsuitable on H2.

### Verdicts against the revised claims

1. **Correct — met.** Each of the three forms matched all 576 ordered parent results from the one-parent
   reference. Each SQL form returned exactly 936 children over 288 rounds. The keyed case also matched the
   standalone window source for all 72 parents.
2. **SQL against Java — met.** The threshold was 1.5× on both indexed vendors. Dividing stream median by
   the faster SQL median (CTE-read) gives **11.618× on PostgreSQL** and **1.669× on MySQL**.
   The ranked root independently clears the same bar at **5.352×** and **1.637×**, respectively.
3. **Java memory — met.** Actual mappings matched the expected distinct counts in all 288 rounds, at most
   four per two-key round with `n = 2`. Every timing and warm-up call mapped 500 children for 100 keys
   with `n = 5`. This measures child models built. It places no bound on driver buffering or total heap.
4. **CTE-read replacement — missed.** The root median divided by the CTE-read median was 1.371× plain
   and 2.171× indexed on PostgreSQL, 1.021× plain and 1.019× indexed on MySQL. MySQL missed 1.2× in both
   conditions. All ratios use the unrounded nanosecond medians.

### Matrix and SQL checks

| Hibernate | H2 2.5.252 | PostgreSQL 17 | MySQL 8.4 |
|---|---|---|---|
| 6.6.58.Final | [H2][r6h] | [PostgreSQL][r6p] | [MySQL][r6m] |
| 7.4.14.Final | [H2][r7h] | [PostgreSQL][r7p] | [MySQL][r7m] |

[r6h]: 0039-spike-data/respike-6.6.58.Final-h2-2.5.252.tsv
[r6p]: 0039-spike-data/respike-6.6.58.Final-postgresql-17.tsv
[r6m]: 0039-spike-data/respike-6.6.58.Final-mysql-8.4.tsv
[r7h]: 0039-spike-data/respike-7.4.14.Final-h2-2.5.252.tsv
[r7p]: 0039-spike-data/respike-7.4.14.Final-postgresql-17.tsv
[r7m]: 0039-spike-data/respike-7.4.14.Final-mysql-8.4.tsv

The ranked root passed its own SQL and result checks on both lines. In a negative control the stream switch
still executed the ranked root. The stream-only assertions caught its window and row limit. A separate
negative control for CTE-read caught the root's second table reference. Both checks failed as intended on
all three vendors. The root checks require the window and both references.

Each case uses 12 parents and six rounds of two keys. The matrix checks the root against independently
ordered IDs and the one-parent reference, then compares the complete CTE-read and stream pages to that root.
It replays SQL to count both ranked results and counts stream mappings inside the executor. The cases cover
keyed loads with ties and short or empty lists, explicit NULL precedence, correlation, a customizer predicate,
grouped and catch-all bindings, a repeated many-to-many pair and a path crossing two collections.

CTE-read expressed all eight cases. The ordinary round supplies the projected columns and raw parent key
under their existing aliases. Its stable order feeds `DENSE_RANK` partitioned by parent key. The outer
query reads the CTE alone, filters rank, and orders by rank, which preserves each parent's order. For
collection paths, outer `DISTINCT` collapses duplicate tuples before the limit. This works for the joined
paths tested because copies of a pair have the same projection and rank. A selected column varying across
a separate to-many join would defeat that deduplication. Such a projection falls outside this matrix and
the proposed design. The MySQL descending NULLs-first cases check the emulated `CASE` in both windows.

### Benchmark

The [first run's fixture and timing method](#timing-method) apply. Hibernate 7.4.14.Final ran each form
three times to warm up, then nine times in rotating order. Each index condition used one transaction
for all four forms after committing ANALYZE, so PostgreSQL could fetch in batches of 500. MySQL used
Connector/J row-by-row streaming. The stream and unbounded loads emitted identical ordered child SQL.
The stream discarded excess rows before child mapping and closed each result stream at the end of its round.

Times are median milliseconds [minimum–maximum] for loading and assembling the page. Plain uses the primary
key alone. Indexed adds `(parent_id, score, id)`.

| Database | Index | Ranked root | CTE-read | Streamed trim | Unbounded |
|---|---|---:|---:|---:|---:|
| PostgreSQL|Plain|98.08 [97.18–110.19]|71.56 [70.74–72.34]|263.00 [253.57–301.41]|126.07 [118.53–134.42] |
| PostgreSQL|Indexed|47.82 [46.78–49.65]|22.03 [20.91–23.80]|255.93 [243.06–340.37]|127.06 [121.00–129.89] |
| MySQL|Plain|76.99 [75.27–84.59]|75.43 [74.18–78.44]|118.39 [116.18–122.32]|152.22 [147.02–158.18] |
| MySQL|Indexed|65.84 [63.37–78.44]|64.59 [62.58–66.55]|107.81 [104.72–112.18]|136.06 [127.95–142.74] |

### EXPLAIN ANALYZE and implications for the RFC

The two 7.4 server TSVs include every sample, SQL, bind count and child plan. The `rows` metric counts
child rows delivered by SQL. Both ranked plans returned 500, the stream and unbounded plans 200,000.
CTE-read used 102 binds for 100 keys, the rank threshold and the limit. The root used 202 with its second
key match. Both ordinary plans used 100.

- **PostgreSQL 17.** Plain CTE-read scanned 400,000 rows, removed 200,000 by parent key and used an
  external merge sort for the window. Indexed CTE-read supplied 200,000 ordered rows from an index-only
  scan with 200,000 heap fetches. In both plans the window run condition emitted 500 rows for a final
  rank sort. Removing the second child access saved more than half the indexed root time.
- **MySQL 8.4.** Plain CTE-read scanned 400,000 rows and filtered to 200,000. The covering index range
  scan read 200,000. Both plans sorted, ranked and materialized all 200,000 before applying the rank
  predicate and sorting the remaining 500. Removing the rejoin left that work in place.

Keep the first run's proposed edits for the ranked root. The Motivation should distinguish model count
from transfer and database work. Suggested wording follows.

> A cap of five for 100 parents returned and mapped 500 children. Streaming the same ordered query and
> trimming before mapping also built 500 models, but transferred 200,000 child rows. Both databases
> still fed 200,000 rows into the SQL window. The index removed the window sort on PostgreSQL. MySQL
> still sorted and materialized the window input.

### Reproduce the re-spike

Use the [reproduction helper](#reproduction) above with a fresh output directory.
The benchmark requires both properties to select the four-form comparison.

```sh
run_spike -Dtest=FirstPerParentMatrixTest
run_spike -Dtest=FirstPerParentMatrixTest,FirstPerParentBenchTest -Dspike.bench=true -Dspike.respike=true \
  -Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0
```

For each combination the published TSV prefixes the matrix form names with `matrix_` and appends the
matching `respike` timing fragment where present. The first run's six TSVs remain separate.
