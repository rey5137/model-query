# 60 — Testing and Quality

**Covers:** unit-test scope per module, the TCK's groups, SQL snapshots, and the CI gates a change must pass.
**Read when:** adding tests for a rule, or changing what CI runs.
**Owns:** `R-QA-*`, `AC-QA-*`. Every `AC-*` in this spec tree is realised by a test named here.

---

## 1. Unit tests per module

**R-QA-01** `core`: join resolution, column sets, filter rendering. `jpa`: keyset predicate trees (`Keyset`). Tests run
against Hibernate's `CriteriaBuilder` over an in-memory H2 metamodel. JPA internals are never mocked — a mock cannot
tell you that a predicate tree is wrong.

**R-QA-02** `processor`: a `compile-testing` case per diagnostic (`processor/32` R-DIAG-05), plus golden files for the
generated sources (`processor/31` AC-GEN-01).

**R-QA-03** Rendered-SQL snapshots: a test-only JDBC proxy (`datasource-proxy`) captures the SQL of about 30 reference
queries per vendor into `src/test/resources/sql/<vendor>/*.sql`. A PR that changes generated SQL shows it as a diff.

**R-QA-04** A snapshot change is reviewed, never blessed blindly: the PR says which snapshots changed and why.

## 2. The TCK (`model-query-tck`)

A JUnit 5 suite parameterized by vendor, over a shared fixture schema: `customers`, `orders` (with a nullable second
reference to `customers` and a `@Version` column), `order_items`, a table with a composite key, a table with nullable
sort columns, labels many-to-many with orders (`OrderEntity.labels` is the inverse side), a read-only `PatronEntity`
over the existing `customers` table with a self-referential unidirectional `referrers` many-to-many through `orders`,
customer notes keyed on a case-insensitive column, and about 20 000 seeded rows.

| Group | Tests |
|---|---|
| Mapping | every `ColumnField` type, converters, nested joins, LEFT vs INNER, `withTable`, nested `Optional` empty on a LEFT-join miss and present on a match with all-NULL columns; every case for a class model and an equivalent record model; filter-only columns filter, add no join when skipped, and never reach the model |
| Joins | select + filter + order on one path render one join; `as(...)` renders two; children of an aliased join stay separate; `on(...)` keeps LEFT semantics; same key with different `on` throws; `exists` over an aliased path |
| Filters | every operator in both value and `Optional` form on every vendor; skipping inside `or`/`not`/`exists`; empty `in` matches nothing; `ne`/`notIn` include NULLs; `like` with `%`, `_` and `\`; IN lists above the vendor limit; an `or` branch over a LEFT-joined column keeps rows without the join |
| Aggregates | every `Agg` function; result types; `sum` over zero rows is NULL; identical `Agg` constants render one selection; duplicate `Agg.of` names throw; aggregate-in-`where` and column-in-`having` do not compile; `having` skip semantics |
| Grouped queries | a selected column outside the group-by throws; `.keyset()` and `primaryKeyFirst` throw; grouped offset export visits every group once with duplicated order keys; a grouped query with no `primaryKey` exports; `afterMap` runs once per group |
| Paging | page / `NO_COUNT` / `ONLY_COUNT`, limit and page-size validation |
| Count | plain, grouped, collection join |
| Export, offset | every row exactly once with duplicated sort keys, bounded dedupe, missing primary key throws |
| Export, keyset | ties, ordering by a filter-only or unselected column, NULL keys fail by default, NULL keys with explicit precedence across all combinations |
| Primary-key first | single and composite keys, batches crossing the vendor's limits |
| Streaming | 20 000 rows with a bounded-heap assertion, early exit releases the connection (checked against the pool's active count), PostgreSQL without a transaction fails fast |
| Timeout | a slow query is cancelled (`SLEEP()` / `pg_sleep()` / an H2 user function) |
| Detection | each container resolves to the expected profile |
| Treated paths | on both Hibernate lines, every Tier-1 vendor and each of `SINGLE_TABLE`, `JOINED` and `TABLE_PER_CLASS`: every admitted treat cell a definition reaches, asserting its ids, values, row count and total, each `COUNT` cell as `count(root.id)` (AC-VND-19); the mapping gates and variants (AC-VND-18); the `SINGLE_TABLE` shared-column cells (AC-COL-51) |
| Bulk writes | the `api/14` acceptance criteria AC-WRT-01..19 on every Tier-1 vendor, including the write/read parity check over every Filters fixture (AC-WRT-07) |
| Portability conformance | with no container, on both Hibernate lines: the dry run (`api/16` R-INS-11) reproduces on H2, PostgreSQL and MySQL every vendor-dependent refusal the live TCK asserts for M18 to M22, and on each target that serves a call its first statement equals the live run's SQL snapshot for that vendor and line (AC-INS-11) |
| Differential | check switches and stated oracles on seeded fixtures on each vendor and Hibernate line (R-QA-12) |

**R-QA-05** A test method name starts with the criterion id in snake case:
`ac_pag_07_null_keyset_requires_explicit_precedence`. A test covering several criteria names the main one and lists the
rest in a one-line comment.

**R-QA-06** Every rule that rejects something has a test asserting the exact `MQnnnn` code, not merely that an exception
was thrown.

**R-QA-07** A correctness rule is never verified by a single-page assertion. Paging and export tests page through the
whole fixture and assert the multiset of visited keys.

### Differential

| Catalogue | Spec ids | Reference switch or oracle | Owned refusals | Planted faults |
|---|---|---|---|---|
| Inline count | R-EXE-15, D-177 | `INLINE_COUNT` uses separate count and page statements | MQ2206 for a conflicting customizer. The cross-call stream checks MQ2101 on PostgreSQL. | total off by one, `hasNext` from the wrong page |
| Grouped count | R-EXE-03 | `GROUPED_COUNT` counts group rows on the client | None | count rows instead of groups |
| Flat and direct mapping | D-184, D-267, AC-COL-53, AC-FCH-50 | `FLAT_AND_DIRECT_MAPPING` uses the general mapper | MQ2101 for PostgreSQL streaming outside a transaction | shift a direct mapping tuple slot |
| Key groups | D-204–D-208 | `KEY_GROUPS` uses ungrouped rounds with a catch-all; a third leg omits groups under `verifyMissing` | MQ1708 for a to-many foreign key with `verifyMissing` | drop a tie at a grouped round's edge |
| Primary-key-first | R-PAG-07, R-PAG-08, R-PAG-15 | `PRIMARY_KEY_FIRST` uses one-step reads | MQ2206 for a conflicting customizer, MQ1307 for missing binds | truncate a key batch at the vendor clamp |
| Child key without the join | R-FCH-04, D-266, D-271 | `CHILD_KEY_WITHOUT_JOIN` or the same-package render hook keeps the parent join | None | invert the child key predicate |
| Key-join proof | R-VND-34, D-276 | `KEY_JOIN_PROOF` keeps checks | MQ2213 on duplicates | drop the unproved row guard |
| Correlated children | R-FCH-25, D-283, D-286 | `CORRELATED_CHILD` loads each parent alone through a correlated sub-select | MQ1711, MQ1309, MQ1310 and MQ1311 on empty pages; MQ3409 at compile time | group rows without the per-parent dedupe, drop one correlation conjunct, key a round on the model's `@PrimaryKey`, resolve a self-correlation's lift on the child root, render a lifted join `INNER` |
| First n per parent | R-FCH-27/28, D-341–D-343, D-349 | `FIRST_PER_PARENT` | MQ1715, MQ1716, MQ4014, MQ4015, MQ2201 | See AC-FCH-62 |
| Source chains | R-SRC-09 | List, count and full page sequences in one run | MQ1901, MQ2212 | repeat an offset row |

A statement's joins are compared as well as its rows *(D-407)*: `BuiltStatementJoinsTest` compares them before and after
every read, and `CountJoins` those of a root-id count with `list`'s. Both catch a join that a fixture's rows can't show.

## 3. CI

**R-QA-08** Gates on every PR: build, unit tests, TCK on H2 + PostgreSQL 17 + MySQL 8.4, on JDK 17 and 21, ArchUnit
layering (INV-7), and SQL-snapshot diff; JDK 21 also runs it against the latest Hibernate 7.x.
The Hibernate 6.6 line compiles and tests Jackson 2 at the 2.18 floor. The 7.x line runs the current Jackson 2
release, including in the nightly matrix (D-361).

**R-QA-09** Nightly: the full matrix — PostgreSQL 14–17, MySQL 8.0.31/8.4, Hibernate 6.6 and latest 7.x, JDK 17/21/25 —
plus any Tier-2/3 profiles present. The treated-path cells (`vendor/40` R-VND-26) run on the measured minors, 6.6.x and
7.4.x, and are `MQ4014` on any other minor; adopting a Hibernate minor adds it to `ProviderSupport#treats(emf)` and to
this matrix in one change, once every admitted cell (AC-VND-19) passes on it. A patch bump on a measured line,
Dependabot's included, runs the cells on that line, and a failing cell blocks the bump; the nightly canary on a newer
minor fails them with `MQ4014` until that minor is adopted. A release runs the same matrix on the tag commit and publishes only when it passes.

**R-QA-10** Also in CI: JaCoCo coverage, mutation testing (PIT) on the `jpa` keyset predicate builder (`Keyset`),
dependency and CVE scanning, and from 1.0 `japicmp` binary-compatibility checks (`delivery/61`).

**R-QA-11** A PR that changes a rule id must change the tests naming it in the same commit; an `AC-*` with no test is a
CI failure (the AC audit). A criterion tagged `Future` — in its row, or by its file's status line — is exempt until
the milestone that owns it starts (`delivery/62` R-RDM-02).

**R-QA-12** List every optimisation with an equivalent reference path in the Differential table, with its spec ids,
switch, owned refusals and planted faults. Test it with the generated fixture under RFC 0029 Part B's comparison
contract. Declare the expected path per case and require evidence from SQL or dispatch.

A catalogue without a reference switch must state its oracle. Generate chains of one to three levels over plain,
grouped, set-operation and recursive inners, plus joined sources and walks. Compare count with list size
and all offset pages in total order with the list, including keys and values, without duplicates. Apply the same
comparison to keyset and export pages for unique sources. For non-unique sources require MQ1901 at keyset build
and MQ2212 at keyed export. On eligible plain chains, compare the streamed group count with each
nonempty `INLINE_COUNT` page total and require a single SQL statement containing the count window per page.
Skip unsupported cases by capability and report their number. These checks hold within one run.
RFC 0034 B.1 compares against hand-written SQL for agreement across Hibernate lines and vendors.
The path and optimised coverage requirements in AC-QA-06 and AC-QA-09 apply only to switched catalogues.

**R-QA-13** The generated fixture is seeded and reproducible, and a failure names its seed and scale. Part A's
shapes are part of the rule: removing one is a spec change (RFC 0029). SQL checks the shapes at scale S using
the same plural seed selection as the differential comparisons.

**R-QA-14** Reference switches are immutable, package-private values on one executor or one `RenderOptions`, set
through the TCK's same-package hooks. Public API construction defaults to the optimised paths. A switch chooses
the execution path after the refusals and preflights the paths share. `EngineSwitches` has no public members, and
only classes in the exact `com.rey.modelquery.jpa` package may reference it.

**R-QA-15** Plant faults in test code. ArchUnit rejects a production class, field or method whose name starts with
`fault`, contains `Fault`, or contains `FAULT` at the start or after an underscore.

**R-QA-16** PRs run three pinned seeds at scale S on JDK 21 for each Hibernate line, on H2 and PostgreSQL 17.
Include stated-oracle catalogues in the same seed runs when the PR budget permits (D-308).
All planted faults run on H2. The seeds add at most ten minutes to each PR build job (D-351). Release tags run the
pinned seeds on all R-QA-08 targets and both the pinned and regression seeds on the R-QA-09 matrix. Nightly adds ten
rotating seeds at S and one at M and prints them in the run summary. Run the Part A shape assertions for all ten
rotating scale-S seeds. Pin the seed of a nightly mismatch with its fix.

**R-QA-19** *(D-419)* Beside the seeded runs and outside their budget, a plain TCK test on H2 enumerates the reads of a
path: each kind of path (to-one, embeddable, entity join, treat of the root and of a path), join type per step, depth of
one to three and pair of reading sites, less what D-419 leaves out by rule. Every read returns `list`'s rows, and `list`
satisfies relations between queries and is sorted as asked, since all reads can be wrong alike. The rows a `RIGHT` join
adds are worked out from the fixture. State each refusal by shape, code and rule, and hold every read to it. Give the
cases that agree a floor and the refusals an exact count. A few shapes also match SQL written by hand on every vendor.
D-419 defect 1 must agree (D-426). Defect 3 retains 390 refused alternatives on a treated JOINED root.
For defects 2, 4 and 5 require refusals by shape (D-431). Do not accept extra or missing rows. If removing
a term for a comparison would leave an unsafe collection test, use an explicit path `exists` for that arm.

D-429 adds a thirteenth site, a custom `isNull` beside the existing `isNotNull` in a to-many `exists`.
Derive the missing targets from the fixture, including rejected conditions and required steps. A required
step with no target cannot match even a null test. An empty answer here must match that reference. Keep
the existing empty-result limit for the original sites. Compare 25 shapes with hand-written SQL on each
vendor. Both Hibernate lines have these floors (47,342 agreeing in all) and exact list refusals.
The two `MQ1326` columns count conflicting reads first, then unproven collection filters (R-FLT-27, R-EXE-16).

| Kind | Agree | Two reads | Collection | Other refusals |
|---|---:|---:|---:|---|
| To-one | 10,846 | 18 | 368 | 0 |
| Embeddable | 10,846 | 18 | 368 | 0 |
| Entity join | 18,456 | 8 | 656 | `MQ1302` 294, `MQ1304` 3,294, `MQ1311` 2,412, `MQ1911` 698 |
| Treat of the root, each strategy | 1,890 | 0 | 0 | `MQ4016` 5,000 |
| Treat of a path, `SINGLE_TABLE` | 1,437 | 0 | 0 | `MQ4016` 24,147 |
| Treat of a path, `JOINED` | 1,977 | 0 | 0 | `MQ4016` 23,607 |

Of the last row, 162 lists now refuse under R-VND-26. Exactly 117 previously refused lists now also
refuse their formerly admitted count. Count those separately without adding them to the list total.

D-432 moves 702 SINGLE_TABLE paths with a descendant below a treated LEFT join to `MQ4016`.
For the rooted comparison use INNER on a required treated step where the all-LEFT reference is
refused. A count that retains a required path retains its LEFT suffix too. Compare every surviving
count with the rows of the retained terms. In the written shapes, test both the rejected LEFT step
and its equivalent INNER step where an INNER descendant already requires the treated row.

*Treated column coverage (D-432, R-QA-19).* The following inventory counts permanent assertions.
`TreatedColumnTest` is the test unless named otherwise. Untested means no dedicated D-432 assertion.

- **Join type and node.** AC-QA-16 crosses root, LEFT, INNER, RIGHT, LEFT to-many and a second treat
  after an association below a treat. `TreatDefinitionTest` checks `MQ1106` for a treat directly on
  a treat or on an entity join (AC-COL-48, AC-COL-77).
  AC-COL-80 includes missing targets, repeated children, a null on a matching row and two associations.
- **Strategy and declaring class.** AC-QA-16 takes the metamodel's own, root, intermediate (one and two
  levels, including abstract), mapped superclass above and between, and deeper declarations for a leaf and
  a non-leaf target. For 252 select, filter and count requests per mapping, correct totals on 6.6 / 7.4
  are SINGLE_TABLE 191 / 191, JOINED 141 / 129, JOINED with discriminator 134 / 123 and TABLE_PER_CLASS
  142 / 133. The rest get `MQ4016` or, for a deeper attribute unavailable on the target, also `MQ1002`.
- **Start, sibling and expression.** AC-QA-16 also crosses a hierarchy root, intermediate root and
  LEFT, INNER and RIGHT joins with no sibling, narrower, wider and disjoint treats. It checks plain
  own and intermediate columns, a formula and a custom SQL read. On both lines SINGLE_TABLE admits
  28 of 80 and each JOINED variant admits 21 of 80. TABLE_PER_CLASS admits 11 of 60, omitting the
  formula that would refer to an unavailable column in other union branches. The rest get `MQ4016`.
- **Start columns.** AC-QA-16 checks select, order, filter, count and proof for an intermediate
  column across root, LEFT, INNER, RIGHT and LEFT to-many, including a missing target. Plain,
  defaulted, generated and custom reads each admit 23, 21, 23 and 9 of 25 on SINGLE_TABLE,
  JOINED, JOINED with discriminator and TABLE_PER_CLASS respectively. The rest get `MQ4016`.
  AC-COL-80 checks a subtype default on a root and LEFT join against a parent row inserted
  without the column, including the shared table's actual default and the other mappings without
  a defaults snapshot. It covers timestamps generated in memory and on execution and quoted column
  definitions.
  AC-ERR-04 checks missing defaults. AC-VND-27 checks independent capture of keys and defaults.
- **Other reads on the same step.** AC-QA-16 rotates start, intermediate and subtype attributes
  across eleven companions, three clauses (select, filter, order) and five nodes (root, LEFT,
  INNER, RIGHT and to-many). It checks plain, calculated, custom, generated and default values,
  including embedded paths. Of 165 cases per mapping, SINGLE_TABLE admits 38, JOINED 58, JOINED
  with a discriminator 60 and TABLE_PER_CLASS 16. The others get `MQ4016` or the earlier `MQ1002`
  for an embedded path that cannot be resolved on the step.
- **Shared joins and storage.** AC-QA-17 checks mixed children with wider, narrower and disjoint
  treats, a filter on either and an OR across both. Of 27 reads per strategy on each line,
  SINGLE_TABLE compares 18. TABLE_PER_CLASS compares six counts. Ordering by the untreated code
  keeps a concrete branch in the union, so the list and page fail an earlier check. All other
  reads in these 54 cases get `MQ4016`.
  AC-ERR-05 checks list, page and total for INNER,
  filtered LEFT and separate child reads. It also covers a second to-one alias for a further join,
  an entity predicate and an outer reference in EXISTS, a subtype association and a RIGHT sibling.
  AC-COL-81 checks aliases, a long quoted default at boot, nested comments and a check moved to
  `@Check`. `HibernateColumnRulesTest` checks plain types and rejects suffixes for the null proof.
- **Attribute kind.** AC-COL-80 checks a mapped superclass with an attribute override, an embedded
  id (earlier composite-id refusal) and a default on a subtype secondary table on
  SINGLE_TABLE (earlier secondary-table refusal on JOINED).
  AC-QA-16 tests basic values. `GeneratedTreatJoinTest` covers inherited id beside
  an own column (AC-COL-47). `TreatMappingVariantsTest` covers embeddable and to-one key paths.
  AC-COL-80 covers to-one and collection joins. **Untested** across declaring entities are version,
  enum, converted, component, foreign key as id, element collection and unknown mappings.
- **Use.** AC-COL-80 tests own and root values in OR, NOT, coalesce, order, keyset order and source
  projections. Its CASE condition, exists and sub-select filters get `MQ4016`. AC-ERR-04 covers
  `ofType` and both null-safe column comparisons. **Untested** as a cross-product are other operators
  (including ne, notIn, range and pattern filters). AC-ERR-04 checks wider and disjoint siblings,
  calculated reads and rewrites. AC-COL-80 checks inherited and deeper filter proofs and a LEFT
  association below the same treat.
- **Statement and count mode.** AC-ERR-04 checks list, count, offset (COUNT, NO_COUNT, ONLY_COUNT,
  INLINE_COUNT), keyset and export, including a pruned count projection. **Untested** in this
  permanent matrix are insert-select and chunked update and delete keys with treated columns.
- **Hibernate line and database.** H2 on 6.6 and 7.4. **Untested** for this matrix on PostgreSQL and MySQL.

**R-QA-17** Apply RFC 0029 Part C to every optimisation. Its adoption decision records the reference switch, the
catalogue with path assertions and fault tests, the benchmark result, and the supported reference path (R-REL-16).
The catalogue must pass on pinned seeds across the R-QA-08 targets. State thresholds before running the TCK
benchmark and commit the data showing the claimed gain under `rfc/NNNN-spike-data/`, or `docs/plan/` for an
optimisation without an RFC. Subsequent catalogue failures block release.

The manual fetch-plan comparison validates the selected time route against every requested reference switch before
timing. It runs that route against the benchmark fixture and requires SQL or mapping dispatch to change as expected
when each requested switch is toggled. With multiple switches, each expected change must also hold between the
fully optimised and all-requested-reference configurations. For the child-key switch, child SQL joins the parent
in the reference configuration and omits the join in the optimised configuration. The reference and optimised
timings run back-to-back in the same job.

| Time route | Supported reference switches |
|---|---|
| `full_b_parentOnlyNoPlan`, `full_c_parentPlanNoChild`, `page_b_parentOnlyNoPlan` | `FLAT_AND_DIRECT_MAPPING` |
| `full_d_planWithLines`, `page_d_planWithLines` | `FLAT_AND_DIRECT_MAPPING`, `CHILD_KEY_WITHOUT_JOIN`, or both |

**R-QA-18** The manual `startup` route characterises first use for 10, 100 and 500 distinct root definitions
over the same 20 entities. Repeat a ten-definition mix of plain, joined, nested, keyed, customised, enriched and
filtered pages. Before timing, execute seeded pages, check child contents and totals, and verify class initialisation
logs in separate forks. Reject early generated classes, executor or vendor setup, and builds outside the first pass.
Report generated class counts alongside root counts.

Use JMH single-shot time, one thread, no warm-up and one pair per fresh JVM, at least 20 forks per point on H2
and PostgreSQL 17. After factory bootstrap and seeding, T includes executor construction (also measured separately),
definition construction and one execution each. W repeats the same retained definitions with a cleared context and
the same transaction policy. Report fork pairs, medians, median absolute deviations and P = median((T − W) / N),
including negative differences. Hibernate compilation, JIT and database and connection caches contribute to P.

For Hibernate 7.4, report T(500)/T(100) and test s2 ≤ 1.5 × s1 using median T, s1 = (T(100) − T(10)) / 90 and
s2 = (T(500) − T(100)) / 400. If the bootstrap 95% interval for s2/s1 includes 1.5 or is undefined, repeat once
with 40 forks. A second inconclusive result counts as a miss. Report every miss of the soft P ≤ 2 ms target.
Hibernate 6.6 is informational. Optimisations remain subject to R-QA-17.

**R-QA-20** *(D-430)* For each new code or new reason test the exact code (R-QA-06), the whole
message once per reason and each documented rewrite against its stated rows. Check every `MqCode`
for a row in both `reference/90` and `diagnostics.md`. The guide row has a **Fix** followed by an
action. Only the pinned older codes in `DiagnosticRowsTest` may lack it. Remove a code when it meets
R-ERR-06. Never add one. Check processor messages under `processor/32` R-DIAG-05.

## 4. Acceptance criteria

| ID | Criterion |
|---|---|
| AC-QA-01 | The AC audit lists every `AC-*` in `docs/spec` and fails on one with no matching test name, skipping `Future` criteria until their milestone starts (R-QA-11). |
| AC-QA-02 | The TCK runs unchanged against every Tier-1 vendor, with vendor-specific expectations only where a rule allows a difference (R-PRF-01). |
| AC-QA-03 | Removing a keyset tie-breaker makes an export test fail, not merely a unit test (R-QA-07). |
| AC-QA-04 | Mutating a comparison operator in the keyset predicate builder is caught by PIT (R-QA-10). |
| AC-QA-05 | ArchUnit fails on a `core → org.hibernate` or `jpa → org.hibernate` edge (R-QA-08). |
| AC-QA-06 | Release-tag pinned seeds pass on the R-QA-08 targets, including Hibernate 7.x on JDK 21, with at least 60% optimised cases per catalogue (R-QA-12/16). On H2, both primary-key-first switch settings raise the same `MQ2201` before mapping for a NULL content key in a qualifying offset `NO_COUNT`, `COUNT`, native `INLINE_COUNT`, or `INLINE_COUNT` fallback page, and for a NULL probe key in a qualifying `NO_COUNT` page. |
| AC-QA-07 | Every listed planted fault makes the comparison fail with its seed, definition and binding (R-QA-15). |
| AC-QA-08 | Same seed and scale yield identical rows. SQL confirms every Part A shape at scale S (R-QA-13). |
| AC-QA-09 | With no hook set, each catalogue case takes its declared path (R-QA-14). On H2, a plain offset `NO_COUNT` page at the primary-key-first threshold returns a row with a NULL declared key with either switch setting. Native `INLINE_COUNT` with either setting returns the content window when the same bounds would probe a NULL key in `NO_COUNT`. |
| AC-QA-10 | ArchUnit rejects a public switch member, an external dependency on it, or a fault name (R-QA-14/15). The public-member check covers the `RenderOptions.childKeyWithoutJoin` field and `RenderOptions.withChildKeyWithoutJoin` copy method. |
| AC-QA-11 | Seeded chains of depth 1–3, joins and walks satisfy R-QA-12/16, including eligible count windows. |
| AC-QA-12 | Startup rejects unresolved paths and cold/warm violations before timing and reports paired P and s2/s1. |
| AC-QA-13 | Every read of an enumerated path returns `list`'s rows, `list` holds the relations of D-419, refusals are the stated ones, and the written shapes match native SQL on every Tier-1 vendor, on both Hibernate lines (R-QA-19). |
| AC-QA-14 | Every `MqCode` has both rows and every code outside the frozen older set has a guide action (R-QA-20). |
| AC-QA-15 | Pin each D-431 refusal by shape and code, including the count-only cases, on both lines (R-QA-19). |
| AC-QA-16 | Cross declaration, target, node and strategy for selects, filters and counts on both lines (R-QA-19). |
| AC-QA-17 | Check both treats of a mixed collection against Java rows, pages and totals (D-432). |
