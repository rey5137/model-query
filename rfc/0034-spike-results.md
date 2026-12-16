# RFC 0034 acceptance spike results

## Verdicts

1. **Unchecked parameters.** A.3 would reject 148 expressions that execute today. Of those, 146 matched JDBC and two
   silently truncated a fractional result on MySQL. All 60 successful converter controls should remain valid.
2. **Compositions.** Hibernate 6.6 cannot separately count groups over the unchecked chain. The 12 joined shapes and
   both fetch plans behaved as specified. AC-SRC-80 observations include a short read on PostgreSQL. D-298..D-302
   settle these cases.
3. **H2 2.2.224 TCK.** Each line had nine MQ4018 errors, AC-SRC-19 and one additional H2 failure in AC-SRC-28’s
   handwritten SQL. An explicit-alias reference matched the library on both lines.
4. **Tree moves.** Both lines silently lost three nodes inside one statement at both isolation levels. REPEATABLE READ
   also lost nodes across statements. The duplicate direction raised MQ2703. B.3’s version-keyed refusal condition is
   met.

## Matrix

Each link opens one tab-separated file. Item 1 gives parameter and column types, operation, outcome, exception class
and detail. Item 2 uses the same columns for shape and statement family. The last three columns separate JDBC matches,
expected guards and divergences from **draft B.1**. Of the 96 divergences, 72 match the accepted expectations.
D-300 accounts for 48 explicit-precedence keyset cells and D-301 for 24 primary-key-first `NULLS FIRST` cells.
The remaining 24 cover implicit keyset reads (D-298) and separate grouped counts (D-299).
A probe that records a failure can itself pass.

| Hibernate | Database | 1 match | 1 wrong | 1 provider | 1 MQ | 2 match | 2 guard | 2 divergent vs draft B.1 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| 6.6.58.Final | [h2 2.2.224](0034-spike-data/6.6.58.Final-h2-2.2.224.tsv) | 15 | 0 | 7 | 10 | 259 | 17 | 9 |
| 6.6.58.Final | [h2 2.5.252](0034-spike-data/6.6.58.Final-h2-2.5.252.tsv) | 15 | 0 | 7 | 10 | 266 | 10 | 9 |
| 6.6.58.Final | [mysql 8.0.31](0034-spike-data/6.6.58.Final-mysql-8.0.31.tsv) | 15 | 0 | 7 | 10 | 266 | 10 | 9 |
| 6.6.58.Final | [mysql 8.4.13](0034-spike-data/6.6.58.Final-mysql-8.4.13.tsv) | 15 | 0 | 7 | 10 | 266 | 10 | 9 |
| 6.6.58.Final | [postgresql 14.25](0034-spike-data/6.6.58.Final-postgresql-14.25.tsv) | 14 | 0 | 8 | 10 | 266 | 10 | 9 |
| 6.6.58.Final | [postgresql 17.12](0034-spike-data/6.6.58.Final-postgresql-17.12.tsv) | 14 | 0 | 8 | 10 | 266 | 10 | 9 |
| 7.4.14.Final | [h2 2.2.224](0034-spike-data/7.4.14.Final-h2-2.2.224.tsv) | 21 | 0 | 3 | 8 | 261 | 17 | 7 |
| 7.4.14.Final | [h2 2.5.252](0034-spike-data/7.4.14.Final-h2-2.5.252.tsv) | 21 | 0 | 3 | 8 | 268 | 10 | 7 |
| 7.4.14.Final | [mysql 8.0.31](0034-spike-data/7.4.14.Final-mysql-8.0.31.tsv) | 20 | 1 | 3 | 8 | 268 | 10 | 7 |
| 7.4.14.Final | [mysql 8.4.13](0034-spike-data/7.4.14.Final-mysql-8.4.13.tsv) | 20 | 1 | 3 | 8 | 268 | 10 | 7 |
| 7.4.14.Final | [postgresql 14.25](0034-spike-data/7.4.14.Final-postgresql-14.25.tsv) | 18 | 0 | 6 | 8 | 268 | 10 | 7 |
| 7.4.14.Final | [postgresql 17.12](0034-spike-data/7.4.14.Final-postgresql-17.12.tsv) | 18 | 0 | 6 | 8 | 268 | 10 | 7 |
| Both | All 12 targets | 206 | 2 | 68 | 108 | 3,190 | 134 | 96 |

## Step 1 · Unchecked parameters

ParamTypeSpikeTest compares ordered IDs and computed values for the first 12 fixture rows with JDBC using the
attribute type. Decimal results keep their fractions. Date-time results use local timestamps. Nullable inputs exercise
both branches of coalesce. Each sub-select has a match. Each database in the tables below includes both measured
versions.

### Breaking section for R-REL-08

These are all the **146 JDBC matches that would become MQ1514**. The column headings give the parameter type followed
by the column type. “All” covers both Hibernate lines on all six databases. Each operator takes a field operand.

| Operation | Integer → Long | String → Integer | LocalDate → LocalDateTime | Matches lost |
|---|---|---|---|---:|
| compare | All | None | 7.4 all databases | 18 |
| in | All | None | 7.4 all databases | 18 |
| sub-select in | All | None | All | 24 |
| coalesce | All | Both lines on H2 and MySQL | All | 32 |
| plus | All | 7.4 on H2 and MySQL | None | 16 |
| dividedBy | None | 7.4 on H2 | None | 2 |
| Operator with valueType() | All | None | 7.4 all databases | 18 |
| Operator with null valueType() | All | None | 7.4 all databases | 18 |

Two more executions would break. Hibernate 7.4 with MySQL 8.0.31 and 8.4.13 returned 0 for row 1 instead of JDBC’s 0.5
for division by string `"2"` against an integer column. Include both in the breaking notes. R-COL-40 is incubating
(D-198). Use a breaking commit marker under R-REL-08.

### Existing failures and decision

| Parameter → column | Operation | Affected targets and current outcome |
|---|---|---|
| Integer → Long | dividedBy | All 12 raise MQ1503 |
| String → Integer | compare, in, sub-select in | All 12 raise SemanticException at each site |
| String → Integer | Both field operators | All 12 raise MQ1313 at each site, wrapping provider exceptions |
| String → Integer | coalesce | PostgreSQL on both lines raises SQLGrammarException |
| String → Integer | plus, dividedBy | 6.6 raises MQ1507 everywhere. 7.4 raises SQLGrammarException on PostgreSQL. MySQL division on 7.4 gives the wrong value above |
| LocalDate → LocalDateTime | compare, in, both field operators | 6.6 raises QueryArgumentException everywhere |
| LocalDate → LocalDateTime | plus, dividedBy | All 12 raise MQ1507 at each site |
| Integer → converted Long with Integer attribute | coalesce, plus, dividedBy | All 12 raise MQ1501 at each site |

**D-305 · Validate tied bare parameters at the factory.** Apply A.3 uniformly to the three mismatches, including the
sites now raising MQ1503, MQ1507 and MQ1313. Specify MQ1514’s precedence over those diagnostics. Preserve MQ1001
priority for converted operands and R-COL-14’s attribute-type check. The converted Integer control matches JDBC for
compare, in, sub-select in and both operators across all targets. Keep MQ1501 for its other sites.

## Step 2 · Source compositions

CompositionSpikeTest uses an independent ordered SQL reference per shape and a fresh transaction per statement family.
Each cell covers the traversal until completion or first failure. Page size and the byKeys IN limit are two. Each
detail includes the SQL statement count. Nineteen inline requests per target emitted a count window.

- **AC-SRC-77.** The outer group uses status on a plain chain and depth on a checked recursive chain. Separate count
  and offset COUNT on the plain chain fail before SQL on every Hibernate 6.6 target (12 cells). The provider raises
  `InterpretationException` with `Could not find CTE for name 'cte0'!`. Both operations match on 7.4. The checked
  chain uses a separate count for inline requests where supported. On H2 2.2.224 both lines refuse all seven checked
  sites before SQL with MQ4018 (14 cells, D-269). The grouped outer queries have no row key.
- **AC-SRC-78.** LEFT and INNER joins over plain, grouped and discriminated UNION ALL chains, each filtered and
  unfiltered, match JDBC at all 15 sites. The set branches share IDs. The probes cover content, count, all three
  offset modes, stream, three export modes, keyed one, byKeys chunks and both directions of keyset and
  primary-key-first traversal.
- **AC-SRC-79.** Both the chained parent and the entity joining a chain load the keyed order child, its joined
  customer and enrichment derived from both. The child carries the join plan because the source root has no mapped
  associations. Every admitted site matches JDBC. The two stream sites refuse the plan before SQL with MQ2605 on each
  target (24 cells).

**D-299 · Count grouped outer queries over chained sources through the checked stream.** For AC-SRC-77’s failing
separate count shape, use B.2’s client-side route on both lines. Derive the missing-provider warning guard from the
same condition, retain result-stream validation and close the stream. Amend R-EXE-15 for the working plain-chain
inline window. Apply the existing D-269 gate first.

### AC-SRC-80 observations

The non-null quantity and discriminated set shapes match the same ordered JDBC list for offset, forward and backward
keyset, and both directions of primary-key-first traversal. See D-298 and D-300..D-302.

| Shape and operation | Observed result | Accepted decision |
|---|---|---|
| Direct computed group key | The processor rejected `@PrimaryKey @GroupBy @Computed(Band.class) Integer band` with MQ3019 and MQ3031, then MQ3036 on the consumer. R-SRC-02 describes runtime handling. | D-302, reject direct keys and test inherited projections |
| Implicit precedence, PostgreSQL 14 and 17, both lines | Keyset returned nine rows for ten groups without MQ2202 (4 cells). | D-298, retain the NULL branch and raise MQ2202 |
| Implicit precedence, both H2 and MySQL versions, both lines | Keyset raised MQ2201 on the first read (8 cells). | D-298, validate before identity extraction (MQ2202) |
| Explicit NULLS FIRST and LAST with the null-keys option, all targets | MQ2201 on read 1 or 5 respectively. The backward attempt failed during forward cursor acquisition (48 cells across both orders and directions). | D-300, retain MQ2201 |
| NULLS FIRST primary-key-first, all targets | Both directions returned all ten rows. With `whenOffsetAbove(0)`, offset zero uses ordinary content and the two-step reads never see NULL (24 cells). | D-301, ordinary content at offset zero |
| NULLS LAST primary-key-first and all three export modes in both null orders | MQ2201 across all targets (96 guard cells). | D-301 for key steps, D-300 for keyset export. Keep MQ2201 |

The runtime fixture projects `sortInt + sortInt` in an inner source and groups that column in the next source. Eleven
rows produce ten groups, including one NULL group with two members. Key lookups use the non-null subset. The offset
reference contains every group.

## Step 3 · Full TCK on H2 2.2.224

One run of the standard TCK per Hibernate line, 204 test classes each. Counts come from the Surefire XML produced by
each invocation. Both runs exited 1. The two lines have the same **11 H2 errors**.

| Hibernate | Tests | Passed | Skipped | Assertion failures | Errors | H2 errors |
|---|---:|---:|---:|---:|---:|---:|
| 6.6.58.Final | 1,684 | 1,565 | 105 | 2 | 12 | 11 |
| 7.4.14.Final | 1,681 | 1,566 | 104 | 0 | 11 | 11 |

### H2 failures on each line

| Case | Failing site | Accepted answer |
|---|---|---|
| ChainedSourceExecutionTest AC-SRC-26 / AC-FLT-35 | Inline binding in a recursive chain | D-269, expect MQ4018 |
| AC-SRC-27 | Grouped source over a source | D-269, expect MQ4018 |
| AC-SRC-28 | JDBC reference for ranked UNION, column `BRANCH` missing | D-304, explicit aliases in the reference |
| AC-SRC-29 | Uniqueness of a chained walk | D-269, expect MQ4018 |
| AC-SRC-30 | Checked tree under a source | D-269, expect MQ4018 |
| AC-SRC-32 | Top-level checks including filtered groups | D-269, expect MQ4018 |
| AC-SRC-32 | Top-level key predicates and full-source ranks | D-269, expect MQ4018 |
| AC-SRC-32 | Next-body walk filter before windowing | D-269, expect MQ4018 |
| SourceReadExecutionTest AC-SRC-38 | Grouped chain aggregates and paging | D-269, expect MQ4018 |
| SourceReadExecutionTest AC-SRC-38 | Keyed reads and export over full-source ranks | D-269, expect MQ4018 |
| RecursiveSourceExecutionTest AC-SRC-19 | REPEATABLE READ export, MQ2703 for id 200 at line 680 | D-303 in Step 4 |

**D-304 · Name the reference projections on H2 before 2.3.** AC-SRC-28’s library UNION list was nonempty and
its count
agreed. The independent SQL at `ChainedSourceExecutionTest.java:188` failed while reading a second CTE through the
first CTE’s column list. On the 2.2 leg, name `branch` and `label` in the branch SELECTs and omit that column list.
The H2SourceSpikeTest control verified every ordered row and count for both UNION and single-branch queries on both
Hibernate lines. A production refusal here would disable a working query. Amend B.3 to distinguish failures in the
handwritten oracle from failures of a library statement. Keep the existing positive coverage for other versions.

**Three harness outcomes on 6.6 only.** Two PostgreSQL-only `DifferentialDatabasesTest` methods
(`ac_qa_08_create_failure_after_commit_reclaims_database` and `ac_qa_08_create_failure_preserves_cleanup_error`)
caught the H2-only assumption in their exception assertions. The restricted-index argument source for
`KeyJoinProofTest.ac_src_75_partial_expression_prefix_and_wider_indexes_keep_the_checks` has zero H2 inputs, causing a
JUnit configuration error. The 7.4 invocation excluded these three methods. D-304 · On the H2-only leg exclude the
three methods at discovery, before argument generation or exception assertions. Keep them on their container targets.
These outcomes require no H2 profile capability.

## Step 4 · Concurrent tree moves on H2 2.2.224

H2SourceSpikeTest recorded 24 observations per line. All 24 agreed across Hibernate versions. Before each list or
count experiment the same reader transaction saw IDs **1, 2, 3, 4, 5, 6, 200** and count **7**. The roots are 1 and
200. The reader connection explicitly sets and checks its isolation. A second connection commits exactly once.

- **Inside one statement**, an H2 alias returns the seed ID unchanged and commits the writer on first evaluation of
  the anchor projection. The probe counts one inspected statement for the measured list or count. The oracle is the
  seven rows at statement entry.
- **Between statements**, the writer commits after the baseline reads and before one unmodified list or count. At READ
  COMMITTED the next statement may recompute the walk. REPEATABLE READ must preserve it.
- **Between export pages**, the first page holds 1 and 2. Its transformer commits before the next page. The SQL is
  unmodified. Both exports use page size two. Each timing starts with restored data in an isolated in-memory database.

### Move 200 under 2, making 200 reachable twice

| Isolation | Inside list and count | Between reads, list and count | Offset export | Keyset export |
|---|---|---|---|---|
| READ COMMITTED | Both MQ2703 | Both MQ2703 | 1, 2 then MQ2703 | 1, 2 then MQ2703 |
| REPEATABLE READ | Both MQ2703 | Both MQ2703 | 1, 2 then MQ2703 | 1, 2 then MQ2703 |

The duplicate check names **200** in every case. No duplicate row was delivered. Each export stopped on statement two.
Pages already delivered remained delivered. Only the between-statement READ COMMITTED cases agree with the expected
change of snapshot.

### Detach 2 and its children 4 and 5 from the walk

| Isolation | Inside list / count | Between reads, list / count | Offset export | Keyset export |
|---|---|---|---|---|
| READ COMMITTED | 1, 3, 6, 200 / 4 | 1, 3, 6, 200 / 4 | 1, 2, 6, 200 | 1, 2, 3, 6, 200 |
| REPEATABLE READ | 1, 3, 6, 200 / 4 | 1, 3, 6, 200 / 4 | 1, 2, 6, 200 | 1, 2, 3, 6, 200 |

Both single-statement lists silently lost **2, 4, 5** and both counts fell short by three. The unmodified between-read
control lost those same IDs. Each export ran three statements, delivering no duplicates. Offset skipped **3, 4, 5**
relative to the original walk. Keyset skipped **4, 5**. At READ COMMITTED the changes between statements are permitted
by R-SRC-15. Inside either single statement and across REPEATABLE READ statements the missing rows violate the oracle.

**D-303 · Refuse checked tree reads on H2 before 2.3.** Add `SourceFeature.CHECKED_TREE_READ` to the version-aware
profile check for `tree(...)`, including joined trees. Refuse before SQL with MQ4019. Use the same H2 version
predicate and unknown-version answer (false) as D-269’s `RECURSIVE_DERIVED_READ`. Existing custom profiles inherit
their `RECURSIVE` answer. Preserve the existing MQ4018 route for recursive derived reads. Keep the H2 floor at 2.2 and
document upgrading to 2.3.232 for this feature. The threshold and upgrade target follow B.3. This experiment measured
2.2.224 only.

## Accepted routes

D-305 covers A.3 and the breaking notes. D-298..D-302 cover B.1 and B.2. D-303 and D-304 cover B.3.

## Reproduction
The three probe classes stayed on the local spike branch. These commands record that environment.


Run Maven commands serially. For Hibernate 7.4 append `-Dhibernate.version=7.4.14.Final
-Djakarta-persistence.version=3.2.0` to the corresponding 6.6 command. For Steps 1 and 2 run each class first with
`-Dtck.full-matrix=true` and then with `-Dh2.version=2.2.224 -Dspike.h2Only=true`. The matrix selector omits
PostgreSQL 15 and 16. Run Step 1 before Step 2 because Step 1 initializes each TSV.

```sh
./mvnw -o -q verify -pl model-query-tck -am -Dtest=ParamTypeSpikeTest -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -o -q verify -pl model-query-tck -am -Dtest=CompositionSpikeTest -Dsurefire.failIfNoSpecifiedTests=false
```

For Step 3 only, two temporary test-harness guards were installed and then removed. To reproduce the H2-only
selection, when `Boolean.getBoolean("spike.h2Only")` is true, return `List.of(h2())` from `TckTarget.selected()` and
apply `Assumptions.assumeTrue(target.vendor() == TckVendor.H2)` at the start of `TckDatabases.get`. The following
commands record the exact two invocations. They predate the additional H2 probe class. Exclude that class too when
reproducing the original class counts.

```sh
./mvnw -o -q verify -pl model-query-tck -am -Dsurefire.failIfNoSpecifiedTests=false \
  -Dh2.version=2.2.224 -Dspike.h2Only=true \
  '-Dtest=**/tck/**/*Test,TreatResolutionTest,!ParamTypeSpikeTest,!CompositionSpikeTest'
./mvnw -o -q verify -pl model-query-tck -am -Dsurefire.failIfNoSpecifiedTests=false \
  -Dh2.version=2.2.224 -Dspike.h2Only=true \
  '-Dtest=**/tck/**/*Test,TreatResolutionTest,!ParamTypeSpikeTest,!CompositionSpikeTest,!DifferentialDatabasesTest#ac_qa_08_create_failure*,!KeyJoinProofTest#ac_src_75_partial_expression*' -Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0
```

For Step 4 and the AC-SRC-28 reference control, use the following command on each line with the normal harness. Expect
two passing probe methods and 24 `TREE` lines per invocation. The tree test records outcomes, including defects.

```sh
./mvnw -o -q verify -pl model-query-tck -am -Dsurefire.failIfNoSpecifiedTests=false \
  -Dh2.version=2.2.224 -Dspike.h2Only=true -Dtest=H2SourceSpikeTest
```

## Not run

- The direct computed group-key fixture did not compile. The backward nullable keyset probes could not acquire a
  starting cursor. The alternate fixture and observations appear in Step 2.
- Step 3 used the standard TCK selection with its normal assumptions and disabled tests, including 66 opt-in
  differential skips on each line. Container-only cases were outside the H2 leg. Neither accepted spike was repeated
  in those runs.
- No test on 2.3.232, concurrent moves on other database versions, implementation of the accepted routes,
  streamed-count heap test or benchmark. The acceptance measurements stop at the four requested steps.
