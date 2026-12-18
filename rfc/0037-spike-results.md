# RFC 0037 acceptance spike results

## Verdicts

1. **(a) A specification can silently duplicate rows and inflate the exact total (INV-5).** The ordinary S4
   matched all 96 entity-rooted cells, including 12 COUNT pages with three IDs despite six matching lines.
   With an existing plural join, all 18 list and page cells returned 12 rows instead of six. All nine COUNT
   totals were 12. A plural HAVING clause lost all three groups in nine more cells. An unrestricted adapter
   would therefore be unsafe. Model Query performs the protective rewrite for eligible queries. In
   [ModelQuery.java](../model-query-core/src/main/java/com/rey/modelquery/core/ModelQuery.java#L1353),
   `splitWhere` probes each term for plural joins (1353–1370). The caller adds the semi-join (1304–1310), and
   `semiJoin` correlates a second root and calls `cb.exists(sub)` (1385–1406). Hibernate receives that Criteria
   tree. Step 1 details the paths that bypass this rewrite.
2. **(b) Both customer paths added a second SQL join.** In all 12 S2 and 12 S3_JOINED list cells the model's
   LEFT join selected the name and a separate INNER join filtered it. S2 added zero explicit Criteria joins.
   S3 added one. With no customer selection S3 used one SQL join.
3. **(c) A null query fails at the specification call site.** All 81 S6 cells failed at `query.distinct(true)`
   and all 81 S7 cells at `query.subquery(Long.class)` with `NullPointerException`. Spring Data JPA 4.0.9
   retained the three-argument method. Its two-argument `PredicateSpecification` avoids passing a null query
   but still allows joins and fetches.
4. **(d) Each Criteria render produced a fresh predicate.** All 840 matching cells had as many distinct
   predicates as adapter invocations. For S1 and S4, COUNT paging made four calls for two SQL statements,
   primary-key-first eight for three, and standalone count two for one. At offset one the final S4 page
   contained IDs 2 and 3 with total three. S1 returned 2, 3 and 5 with total four. The harness captured
   the intermediate key SQL only. It cannot establish which IDs that statement returned independently
   of the final filter. Scratch renders contribute calls. Export reused a rendered query across batches.
5. **Prefer brackets for dotted names.** In both H2 runs, adding an allowed expression named `total.gte`
   changed `total.gte=10` from a range returning IDs 2, 3 and 4 to equality returning ID 1. The bracket request
   `total[gte]=10` kept the range. Both syntaxes still reserve comma for lists and cannot encode literal commas.
6. **Bind the Java field type.** All 92 successfully bound cases matched handwritten filters. Among the 48
   failures, 36 were validation errors, eight failed conversions and four missing converters. The JPA converter
   stores a String, while `type()` returned `Code`. Registering a Spring String-to-Code converter fixed all four
   missing-converter cases. The eleven ordinary types, including four ISO temporal values, needed no customization.
7. **Always wrap the specification in an ID-correlated EXISTS.** ALWAYS-WRAP matched 870 of 1,230
   cells and stopped in 360, with zero incorrect results. Unchecked DIRECT matched 792, stopped in
   the same 360 and returned incorrect results in 78. The proposed `@EngineFacing` method on
   `JoinContext` is `public <E> Predicate wrap(Root<E> root, Function<Root<E>, Predicate> render)`.

## Matrix

Each link opens a TSV. The nine adapter files cover 2,622 cells. The two binding files cover 140 additional
cases on H2 2.5.252. PostgreSQL 17 and MySQL 8.4 ran in Testcontainers.

| Step | Spring Data JPA | Hibernate | H2 | PostgreSQL | MySQL |
|---|---|---|---|---|---|
| 1, 4 | 3.4.13 | 6.6.58 | [h2][data1] | [postgresql][data2] | [mysql][data3] |
| 1, 4 | 3.4.13 | 7.4.14 | [h2][data4] | [postgresql][data5] | [mysql][data6] |
| 1, 4 | 4.0.9 | 7.4.14 | [h2][data7] | [postgresql][data8] | [mysql][data9] |
| 2 | 3.4.13 | 6.6.58 | [h2][data10] | — | — |
| 2 | 3.4.13 | 7.4.14 | [h2][data11] | — | — |

[data1]: 0037-spike-data/spring-3.4.13-h6.6.58.Final-h2.tsv
[data2]: 0037-spike-data/spring-3.4.13-h6.6.58.Final-postgresql.tsv
[data3]: 0037-spike-data/spring-3.4.13-h6.6.58.Final-mysql.tsv
[data4]: 0037-spike-data/spring-3.4.13-h7.4.14.Final-h2.tsv
[data5]: 0037-spike-data/spring-3.4.13-h7.4.14.Final-postgresql.tsv
[data6]: 0037-spike-data/spring-3.4.13-h7.4.14.Final-mysql.tsv
[data7]: 0037-spike-data/spring-4.0.9-h7.4.14.Final-h2.tsv
[data8]: 0037-spike-data/spring-4.0.9-h7.4.14.Final-postgresql.tsv
[data9]: 0037-spike-data/spring-4.0.9-h7.4.14.Final-mysql.tsv
[data10]: 0037-spike-data/binding-h6.6.58.Final-h2.tsv
[data11]: 0037-spike-data/binding-h7.4.14.Final-h2.tsv

## Step 1. Specification adapter

Verdicts 1–4 and the counts below describe the original DIRECT and PredicateSpecification controls.
Step 4 compares the new default with DIRECT and adds separate review cases.

The adapter runs inside the labelled `Filters.add` callback. It resolves the table for each render, checks
`Root` before invoking a three-argument specification, and accepts `From` for the Spring 4 predicate variant.
All six purchases have a customer. OPEN purchase 5 has no lines and the others have two each.
The reference reads ordered IDs using JPQL.
The nine routes cover list, COUNT page, primary-key-first page at offset one, a one-row keyset walk in both
directions, count, grouping by selected fields, a projected source, two-row export batches and stream.

The TSV gives the full reference before offset. Count has no content. Backward IDs are restored to ascending
order. The deltas show the resolved node, initial join/fetch counts and additions by attribute, type and
cardinality. SQL appears in execution order. Counts of nodes and predicates use object identity.

| Shape | Observation across configurations |
|---|---|
| S1 status | All 96 entity-rooted cells matched. |
| S2 implicit, S3 explicit with and without selection | All 288 entity-rooted cells matched. Join costs differed. |
| S4 lines | All 96 entity-rooted cells matched, including both keyset directions. |
| S5 fetch | All 96 entity-rooted cells raised SemanticException because the projection omitted the owner. |
| S6 distinct, S7 subquery | All 162 cells raised NullPointerException. |
| S8 correlated EXISTS | All 72 entity-rooted cells matched using a separate Criteria query to create the subquery. |
| S9 Spring composition | All 72 entity-rooted cells matched for where/and/or/not. |
| S10 OR and NOT | Both Filters groups matched in all 144 entity-rooted cells. |
| S11 EXISTS | All 72 entity-rooted cells matched. Hibernate returned a correlated Root. |

S9 selects IDs 2, 5 and 6. OPEN and Ann together supply ID 2, while NOT(id <= 4) supplies 5 and 6.
Removing OPEN admits 4 and removing Ann admits 1 and 3. S11 keeps 1, 2 and 3 and excludes OPEN purchase 5.

Of 135 source cells, 108 raised PathElementException on missing projected paths. These include all nine
S10_OR cells, which now use the projected ID and reach the adapter. Another 18 failed on null query access.
The nine source S11 cases are unsupported setup (MQ1003 before adapter invocation). A projected View
has no Purchase.lines association. Hibernate supplied a CTE Root where resolution reached the callback.
The non-Root guard never fired.

Across 1,242 cells, 720 Specification and 120 PredicateSpecification cells matched, 375 recorded exceptions
and 27 returned wrong rows. Nine of those 27 also reported wrong totals.

S8 used `cb.createQuery().subquery(Long.class)`, correlated the supplied root, then returned `cb.exists(sub)`.
This worked on the two Hibernate lines tested. Portability to other providers remains open.

### When the S4 rewrite does not run

The following two controls ran with the three-argument Specification in all nine configurations. Both JPQL
references filter purchases with an independent EXISTS and retain the model's own line join.

- **Existing plural join, measured.** Selecting line ID makes a collection join before the filter renders.
  The specification adds a second independent line join. Two selected lines times two qualifying lines give
  four rows per purchase. S4_PLURAL returned each ID four times in list and page, twice the expected
  multiplicity. COUNT counted the same 12 rows. A plural order term or group key can also trigger the guard
  at ModelQuery.java:1375. Grouping can conceal duplicate inputs.
- **Plural HAVING, measured.** A HAVING term joining lines prevents splitting (ModelQuery.java:1367).
  In S4_HAVING the specification multiplied aggregate inputs from two to four per purchase. Grouping by
  purchase ID prevents duplicate output IDs, but HAVING count(line ID) = 2 then dropped all three groups.

The remaining cases depend on the resolved node and join cardinality.

- **Source, measured for S4.** All 12 S4 source cells failed on the missing lines path before SQL execution,
  so none duplicated rows. Sources bypass splitting at ModelQuery.java:1375. A reachable plural join on a
  source would have no protection from this rewrite.
- **Treated definition, code inspection.** ModelQuery.java:1376 excludes treated nodes. With a usable entity
  Root and two matching children, an ordinary ungrouped projection would repeat the parent twice. This
  path concerns a treated model definition. Step 4 treats a root inside the specification.
- **Child loaded through a join, code inspection.** ModelQuery.java:702–709 and 1303–1305 bypass splitting
  when a parent key is present and the child is uncorrelated. The child node is a Join, so the three-argument
  adapter refuses it before adding a join. A From-based predicate could multiply association rows if multiple
  children match. The extra collection guard for element loads raises MQ1713. Correlated child loads remain
  eligible for splitting. The spike has no child fetch plan.

### S4 COUNT page

Spring Data JPA 3.4.13, Hibernate 6.6.58.Final, H2. Both statements test quantity greater than one.
The page returned IDs 1, 2 and 3 with total three.

```sql
select count(*) from Purchase p1_0
where exists(select 1 from Purchase p2_0 join PurchaseLine l1_0 on p2_0.id=l1_0.purchase_id
             where p2_0.id=p1_0.id and l1_0.qty>?);

select p1_0.id from Purchase p1_0
where exists(select 1 from Purchase p2_0 join PurchaseLine l1_0 on p2_0.id=l1_0.purchase_id
             where p2_0.id=p1_0.id and l1_0.qty>?)
order by 1 offset ? rows fetch first ? rows only
```

### S3_JOINED and S2 list

On the same configuration both cells emitted this identical SQL for Ann, returning IDs 2, 4 and 6.

```sql
select p1_0.id,c1_0.name from Purchase p1_0
left join Customer c1_0 on c1_0.id=p1_0.customer_id
join Customer c2_0 on c2_0.id=p1_0.customer_id
where c2_0.name=? order by 1
```

## Step 2. Request-parameter binding

Each Hibernate line ran 35 probes per syntax with Spring Data JPA 3.4.13. The H2 files are identical.
Each row records the parameter, raw values, resolved Java type, outcome and ordered IDs from binding and
a handwritten where clause. The variant identifies the narrowed vocabulary or additional converter.

The suffix parser takes the longest allowed field name, giving an exact match precedence over an operator.
Brackets reserve a terminal bracket pair for the operator. Both forms resolved `customer.name` and matched
only `ann%_` for literal `%_`. The controls `ann%X` and `annX_` distinguish the two escapes. Searching for
`ann` matched all three and excluded `bob`. Both also bound the expression `next`, the filter-only
column `memo`, enum, Integer, Long, BigDecimal, Boolean, UUID, LocalDate, LocalDateTime, Instant and OffsetDateTime.
A repeated key or comma list defaults to IN. Explicit IN, equality, inequality, all four range comparisons and
both isNull values matched their controls.

The binder uses `FieldIndex.only` and `filter`, then captures the field type before calling typed Filters methods.
Unknown and excluded names produce the same error. It rejects empty values and list elements, invalid operators,
multiple range values, non-Comparable ranges and non-String LIKE. Literal `null` matched the String in row 2,
failed enum conversion and was invalid for isNull. Only `isNull=true` found the SQL NULL in row 1.
The TSV records exception classes and messages for a controller to map to HTTP 400. No HTTP mapping was installed.

On both lines, one handler resolved page 2, size 4 and descending ID through Spring's Pageable resolver.
The filter resolver ignored those keys and the configured `trace` parameter. Combining CLOSED with units below
three returned only ID 2. This test checks argument resolution independently of applying pagination.


## Step 4. Always wrap

`spec` runs the three-argument Specification with a null query once per adapter call on a fresh
subquery root, even for S1. The explicit `direct` variant is unchecked, like `Filters.add`. Its caller
vouches for cardinality and for the effects of joins on other branches. We dropped join detection because
implicit plural paths, treated roots and entity joins can escape inspection, replay can change the joins,
and even a to-one join can eliminate another OR branch.

The spike keeps production sources unchanged. The test-only static `SpikeWrap.wrap` takes the proposed
receiver as its first argument, followed by the typed root and renderer from Verdict 7. Both adapters
validate the resolved From before dispatch. The hook checks root identity, excludes projected sources
via the context source key and checks the Java type of the JPA root metamodel. The XML control maps
XmlPurchase solely through spike-orm.xml. Both modes returned ID 5 in every configuration.
The hook opens the subquery on the context statement using the context builder. A standalone
`JoinContext.of(root, cb)` raised `IllegalStateException` with the message
`Specification wrapping requires a statement-bearing JoinContext` in all nine runs.

The metamodel supplies a single path for a simple or embedded ID and each IdClass attribute separately.
S4_IDCLASS and S4_EMBEDDED joined purchase then lines. Key (1, 1) shares one component with each
decoy (2, 1) and (1, 2). Both modes returned only marker 1, once, across all nine configurations.

### Rows and totals

The original 120 cells per configuration ran in both modes. The additional COUNT pages below ran in all
nine configurations except ENTITY, which uses JPA 3.2 on Hibernate 7.4 in six. The fixture uses
SpecialPurchase instances throughout. Purchase 5 loses its customer before OR_PATH and its status before
S10_NULL. Its status is restored before the timing runs.

| Shape | DIRECT | ALWAYS-WRAP |
|---|---|---|
| S4_PLURAL list and page | Four rows per purchase, total 12 | Two rows each, total 6 |
| S4_HAVING | No groups | IDs 1, 2, 3 |
| IMPLICIT, TREATED, ENTITY | IDs 1, 2, 3 twice each, total 6 | IDs 1, 2, 3 once each, total 3 |
| REPLAY | Four rows each for 1, 2, 3, 4, 6, total 20 | Two each for 1, 2, 3, total 6 |
| OR_PATH, OR_JOIN | IDs 2, 4, 6, total 3 | IDs 2, 4, 5, 6, total 4 |
| CONFLICT | ID 1, total 1 | ID 1, total 1 |
| S9_NULL | IDs 2, 6 | IDs 2, 6 |
| S9_LEFT | IDs 2, 5, 6 | IDs 2, 5, 6 |
| S10_NULL | IDs 4, 6 | IDs 4, 5, 6 |
| INNER_NOT | IDs 4, 6 | IDs 4, 6 |

IMPLICIT navigates `lines.qty` through get, TREATED joins lines after treating the root as SpecialPurchase,
and ENTITY joins Line with an explicit purchase equality. On a fresh root REPLAY requires OPEN status
and nonempty lines, excluding purchases 4 and 6 even though the selection joins their lines. Dropping the
predicate would return ten rows. DIRECT joins lines again when a selection join already exists.

OR_PATH and OR_JOIN use implicit and explicit
customer navigation respectively inside `Filters.or`. With a null customer the outer INNER join removes
purchase 5 before the database evaluates the alternative `id = 5`. EXISTS confines that join to its branch.

**Spring composition.** Isolation applies between separate `Filters.or` operands. Within one Spring
Specification, S9_NULL combines OPEN and Ann with the alternative `id > 4`. Its implicit INNER join
eliminates purchase 5 inside the specification in both modes. The caller controls those joins.
S9_LEFT uses an explicit LEFT join and keeps purchase 5. Both controls use matching JPQL join semantics.

**Negation and NULL (R-FLT-05).** S10_NULL applies `Filters.not` to the OPEN test. Plain SQL NOT
preserves UNKNOWN for purchase 5, so DIRECT excludes it. EXISTS is two-valued. No inner row qualifies
for that purchase, so NOT EXISTS keeps it. Each mode uses its corresponding JPQL reference.
INNER_NOT negates the specification before wrapping. That keeps SQL NOT inside the subquery, excluding
purchase 5 in both modes.

**Child scope.** CONFLICT requires category 1 in the enclosing `Filters.exists` and category 2 in the
specification. Purchase 1 has one line of each category. Purchase 2 has only category 1 and purchase 3
only category 2. Removing the outer test admits 3. Removing the inner test or its parent correlation
admits 2. The wrapped specification independently filters the parent, so different children can qualify.
Callers needing both conditions on one child must put both on the same child binding.

**Treated branches.** JPA exposes no enumeration of treated branches. The spike walks Hibernate's
`SqmFrom.getSqmTreats()` alongside ordinary joins, reading the list as `List<?>` and visiting each
branch as a JPA From. The 6.6 run started with an empty spike target. Bytecode inspection on both
lines confirmed no link to the 7.x-only SqmTreatedFrom class.

### Stops in each mode

- 117 projected source cells stopped. ALWAYS-WRAP requires an entity root, and S11 fails validation with MQ1003.
- 72 entity S5 and nine TREATED_FETCH cells attempted a fetch. DIRECT raised a projection SemanticException.
  In ALWAYS-WRAP the adapter refused the subquery fetch before SQL with `IllegalStateException` and the message
  `Specification fetches are unsupported`.
- 144 entity S6 and S7 cells dereferenced the null query.
- Nine NULL_RESULT cells joined lines then returned null. Both modes propagated null to custom predicate
  validation (MQ1305, AC-FLT-02). The wrapper never converted it to a test for any line.
- Nine NON_ROOT cells resolved a customer join. Both modes refused it with `IllegalArgumentException`
  before the specification could run against a different entity.

### PostgreSQL 17 list timing

Median elapsed milliseconds over 20 executions per mode, alternating which ran first after the matrix.
Timing includes model construction, rendering, execution and result collection on six purchases.
S1 returned 1, 2, 3, 5 and S4 returned 1, 2, 3 each time. DIRECT uses the engine rewrite for S4.
These fixture measurements are informational only.

| Spring Data JPA | Hibernate | Shape | DIRECT | ALWAYS-WRAP |
|---|---|---|---:|---:|
| 3.4.13 | 6.6.58 | S1 | 1.990625 | 2.283312 |
| 3.4.13 | 6.6.58 | S4 | 1.943896 | 2.029375 |
| 3.4.13 | 7.4.14 | S1 | 2.372875 | 2.656000 |
| 3.4.13 | 7.4.14 | S4 | 2.608500 | 2.569895 |
| 4.0.9 | 7.4.14 | S1 | 1.611916 | 1.683604 |
| 4.0.9 | 7.4.14 | S4 | 1.693104 | 1.681645 |

### ALWAYS-WRAP SQL by route

From [PostgreSQL 17, Hibernate 7.4, Spring Data 3.4][data5], with line breaks added. The COUNT page
shows both statements. Primary-key-first repeats that count and paged select for keys, then runs
the ID-restricted fetch shown here. Keyset shows the forward seek. The TSV includes first and reverse
pages. DIRECT uses a plain status predicate for S1 and the engine's semi-join for S4.

#### List

```sql
-- S1
select p1_0.id from Purchase p1_0 where exists(
    select 1 from Purchase p2_0
    where p2_0.id=p1_0.id and p2_0.status=?
) order by 1;
-- S4
select p1_0.id from Purchase p1_0 where exists(
    select 1 from Purchase p2_0 join PurchaseLine l1_0 on p2_0.id=l1_0.purchase_id
    where p2_0.id=p1_0.id and l1_0.qty>?
) order by 1;
```

#### COUNT page

```sql
-- S1
select count(*) from Purchase p1_0 where exists(
    select 1 from Purchase p2_0
    where p2_0.id=p1_0.id and p2_0.status=?
);
select p1_0.id from Purchase p1_0 where exists(
    select 1 from Purchase p2_0
    where p2_0.id=p1_0.id and p2_0.status=?
) order by 1 offset ? rows fetch first ? rows only;
-- S4
select count(*) from Purchase p1_0 where exists(
    select 1 from Purchase p2_0 join PurchaseLine l1_0 on p2_0.id=l1_0.purchase_id
    where p2_0.id=p1_0.id and l1_0.qty>?
);
select p1_0.id from Purchase p1_0 where exists(
    select 1 from Purchase p2_0 join PurchaseLine l1_0 on p2_0.id=l1_0.purchase_id
    where p2_0.id=p1_0.id and l1_0.qty>?
) order by 1 offset ? rows fetch first ? rows only;
```

#### Primary-key-first fetch

```sql
-- S1
select p1_0.id from Purchase p1_0 where exists(
    select 1 from Purchase p2_0
    where p2_0.id=p1_0.id and p2_0.status=?
) and p1_0.id in (?,?,?) order by 1;
-- S4
select p1_0.id from Purchase p1_0 where exists(
    select 1 from Purchase p2_0 join PurchaseLine l1_0 on p2_0.id=l1_0.purchase_id
    where p2_0.id=p1_0.id and l1_0.qty>?
) and p1_0.id in (?,?) order by 1;
```

#### Keyset seek

```sql
-- S1
select p1_0.id from Purchase p1_0 where exists(
    select 1 from Purchase p2_0
    where p2_0.id=p1_0.id and p2_0.status=?
) and (p1_0.id>?) order by 1 fetch first ? rows only;
-- S4
select p1_0.id from Purchase p1_0 where exists(
    select 1 from Purchase p2_0 join PurchaseLine l1_0 on p2_0.id=l1_0.purchase_id
    where p2_0.id=p1_0.id and l1_0.qty>?
) and (p1_0.id>?) order by 1 fetch first ? rows only;
```
