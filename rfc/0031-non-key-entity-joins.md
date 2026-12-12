# RFC 0031 — Entity joins on a unique non-id key

- **Status:** accepted as D-275 to D-278 (2026-12-12), after its architect review and four spike rounds
  ([Spike results](0031-spike-results.md)); built as M41 in 0.18.0 (D-278)
- **Affects:**
  - **`api/17`:** R-SRC-23 (key pairs, the inspection sentence records the uniqueness origin) and R-SRC-25 (column
    anchors may pair with a key); R-SRC-24 (the key check renders on every statement it names); new R-SRC-26
    (what counts as a unique key, and the assertion), R-SRC-27 (the key check: a per-row guard or a per-statement
    duplicate check) and R-SRC-28 (a trusted key, no check), and AC-SRC-71 onwards.
  - **`api/13`:** R-AGG-16 (`firstBy` over a statement with a key join carries the check), R-AGG-19 (unchanged
    counting; the check is separate).
  - **`api/15`:** R-FCH-04 (a child statement with a key join carries the row guard before its per-parent dedup).
  - **`processor/30`:** R-PROC-46 and the annotation table row (`On#attribute`, `JoinEntity#uniqueness`); R-PROC-48
    (a nested `@Join(entityJoin)` over a key join).
  - **`processor/32`, `reference/90`, `SPEC.md`:** `MQ3046` and `MQ1911` gain the key cases; `MQ2213` gains "an entity
    join matched more than one row" with the join, the anchor values and the model key.
  - **`engine/20`:** R-EXE-03, R-EXE-05 and R-EXE-15 (the count statement and the inline count carry the statement
    check); R-EXE-07 (`stream`), R-EXE-12 (`first`, `one`) read the check flag or the row guard column.
  - **`engine/21`:** R-PAG-07/08 (both primary-key-first steps carry the row guard), R-PAG-20/21 and the §4 export loop
    (every page carries the statement check); R-PAG-26 is unchanged and no longer the safety net for key joins.
  - **`vendor/40`:** new R-VND-33 (`ProviderSupport#uniqueKeys(emf, Class<?>)` and the `UniqueKey` value) and R-VND-34
    (the catalog proof: `VendorProfile#keyCatalog()`, `ProviderSupport#physicalKey(...)` and
    `ProviderSupport#withReadSavepoint(...)`), all `@Incubating`; `VendorProfile` capability answers for the check
    renderings where vendors differ, and a portability refusal where neither form renders.
  - **`api/16`:** R-INS-* (the offline portability check answers a trusted-key scan as clean, D-277); AC-SRC-25's
    list of reads without a `BuiltQuery` gains the trusted-key scan.
  - **`delivery/60`:** the Differential table gains the catalog proof (reference: the unproven check, D-276).
  - **`delivery/61`:** the new `@Incubating` members.
  - **`reference/92`:** D-275 (this RFC), D-276 (the catalog proof and the `CHECK` contracts), D-277 (integration
    decisions), D-278 (M41 in 0.18.0; the freeze moves to M42).
  - **`docs/plan/mvp-plan.md`:** M41, slices M41.0 to M41.6.
  - **`model-query-annotations`:** `On#attribute`, `JoinEntity#uniqueness`, `JoinEntity#keyValidation`, the `Uniqueness` enum
    (`DECLARED`, `ASSERTED`) and the `KeyJoinValidation` enum (`CHECK`, `TRUST`), all new members `@Incubating`.
  - **`model-query-core`:** `EntityJoin.onKey(...)` returning `KeyOn<M>`, `EntityJoin.ofKey(...)` taking a
    `KeyJoinValidation`, `Uniqueness`, `KeyJoinValidation`; the row guard's hidden column and the statement check.
  - **`model-query-jpa`:** key resolution in the first-resolution checks, the guard and check reads in the executor, the
    per-factory catalog proof, `ModelQueryConfig#trustedKeyAudit(TrustedKeyAudit)` (`@Incubating`, `NONE` default,
    `FIRST_USE`), the trusted-key audit, and the not-API `jpa.vendor` seam `TrustedKeyScans.offline` with its
    LayeringRules entry (D-277).
  - **`model-query-portability`:** the dry run keeps `trustedKeyAudit` and answers each trusted-key scan offline.
  - **`model-query-spring-boot-starter`:** the property `modelquery.entity-joins.trusted-key-audit` (R-SPR-08).
  - **`model-query-hibernate`:** `uniqueKeys` from the natural-id mapping and the boot metadata, without the reflective
    `Table.uniqueKeys` read the spike used (D-277); `physicalKey` and `withReadSavepoint`.
  - **`model-query-tck`:** a unique-key entity fixture, the statement matrix, the violated-key matrix, the JDBC-call
    test and the key-join benchmark routes.
  - R-SRC-26 to R-SRC-28, AC-SRC-71 to AC-SRC-75 and R-VND-33/34 are assigned; the AC-PROC, AC-VND, AC-EXE, AC-FCH,
    AC-AGG, AC-SPR and AC-INS rows take their numbers in slice order.
  - No `INV-*` changes: the check keeps INV-4 and INV-5 for a violated key. A `TRUST` key join (Part D) is the
    user's own uniqueness contract, like the column a user maps as `@Id`, which the library also trusts unguarded; the
    invariants hold while that contract holds. Existing queries render the same SQL; only
    queries with a key join change.
- **Discussion:** follows a user question on `@Join(entityJoin)`. RFC 0021 A.1 and RFC 0022 §Alternatives B refused
  a unique natural key because "the metamodel cannot show uniqueness". This RFC does not rely on showing it: every
  statement checks, per row or per statement, that the key holds.

## Summary

An entity join (`@JoinEntity`, hand-written `EntityJoin`) today pairs its anchors with the target entity's **full
id** and nothing else (R-PROC-46, R-SRC-23, R-SRC-25). That keeps the join to at most one row per outer row, so keys,
cursors, counts and export pages stay correct. It also refuses the common reference by a unique business key: an
order line's `sku_code` against `Sku.code`, a ledger row's `currency` against `Currency.isoCode`. When the outer side
is an entity the user owns, a read-only `@ManyToOne @JoinColumn(referencedColumnName = "code")` covers it (AC-COL-15,
D-111). When the anchor is a joined source's field, the target entity can't be changed, or the value may be an
orphan, nothing does.

This RFC adds a **key join**: an entity join whose pairs name a unique key of the target instead of its id.

- **A. The pairs.** `@JoinEntity.On(column = "skuCode", attribute = "code")`, `EntityJoin.onKey(SKU_CODE, "code")`.
  They must cover exactly one unique key the library can see: the provider's answer (a Hibernate natural id, or a
  unique constraint from the boot metadata), a single `@Column(unique = true)`, or a `@Table` unique constraint or
  index over explicitly named columns.
- **B. The assertion.** `uniqueness = Uniqueness.ASSERTED` / `EntityJoin.ofKey(..., Uniqueness.ASSERTED, ...)`
  accepts a key that is unique only in the database. `Uniqueness` (`DECLARED`, `ASSERTED`) is **key evidence** only.
  Inspection shows it.
- **C. The check.** Evidence and validation are separate. `KeyJoinValidation { CHECK, TRUST }` says what runs, and
  every key join must name one; there is no default. Under `CHECK`, every statement carrying the key join checks the
  key unless the database proves it. Bounded flat pages and `first`/`one` carry a per-row guard, a hidden `(select
  count(*) from Sku s2 where s2.code = l.sku_code)`. Counts, grouped statements, inline totals, unbounded reads and
  exports carry a per-statement duplicate-key check (`count(distinct code) <> count(code)` for a single-column key),
  evaluated once and surfaced even when the result has no rows. A duplicate is `MQ2213`. A violated key is always an
  exception, never duplicated rows, an arbitrary joined value or an inflated total, whatever the order, page size or
  statement. A **catalog proof** (a unique, non-partial index on exactly the key columns, probed once per persistence
  factory and mapped key) removes both forms, so a proved `CHECK` renders the same SQL as `TRUST`. The first design
  (a per-row guard on every statement) missed its cost claim on counts and exports; see Spike outcome.
- **D. The opt-out.** `keyValidation = KeyJoinValidation.TRUST` renders no check for one join, for a user who
  knows the key is unique, can't add a constraint, and won't pay for the check. It logs a warning once per join
  definition and inspection shows `DECLARED, TRUST (unguarded)`. An optional
  `ModelQueryConfig#trustedKeyAudit(TrustedKeyAudit.FIRST_USE)` scans trusted joins once. Neither mode is the default.

## Motivation

A point-of-sale adopter's order-line report joins each line's `sku_code` (a plain column, written by an import job
that doesn't resolve ids) to the catalogue's `Sku` entity, whose id is a surrogate `Long` and whose `code` carries a
unique index. The report needs the SKU's name and category, keyset export over the lines, and a total.

- **`@Join` over a read-only association** needs `OrderLineEntity` to map
  `@ManyToOne @JoinColumn(name = "sku_code", referencedColumnName = "code", insertable = false, updatable = false)`.
  That works when the entity is the user's, but the same report reads a `@SourceModel` of grouped returns keyed by
  `sku_code`, and a source's field has no mapping to hang an association on (RFC 0021 A.2's gap).
- **`@JoinEntity`** is the right shape, but `on` must name `Sku`'s id, which neither the line nor the source holds.
- **A correlated column** (`select s.name from Sku s where s.code = l.skuCode`) is one sub-query per column and
  can't be filtered or ordered as cheaply as a join.
- **A native query** gives up keyset, export, the derived count and the generated mapper.

The rest of the entity-join machinery (source or column anchors, `when`, chains, nested `@Join(entityJoin)`, counts,
cursors) does not care which attributes the `ON` compares, as long as at most one target row matches. The earlier
RFCs refused key joins because nothing could promise that. This one checks it on every statement instead of
promising it.

## Design

### Part A — key pairs (R-SRC-23, R-SRC-25, R-PROC-46)

**A.1 The model.** `@JoinEntity.On` gains `attribute`, a non-id attribute path of the entity:

```java
@QueryModel(root = OrderLineEntity.class)
@JoinEntity(name = "sku", entity = SkuEntity.class,
        on = @JoinEntity.On(column = "skuCode", attribute = "code"),
        keyValidation = KeyJoinValidation.CHECK)
@FilterColumn(name = "skuCode", path = "skuCode")
public record OrderLineRow(
        @PrimaryKey Long id,
        Long orderId,
        @Column(entityJoin = "sku", attribute = "name") String skuName,
        @Column(entityJoin = "sku", attribute = "category.name") String category,
        BigDecimal amount) {}
```

renders `left join sku s on s.code = l.sku_code` on every statement R-SRC-24 names, plus Part C's check.

- **A key pair has a nonempty `attribute`, and then `id` must be `""`** (`MQ3046` otherwise). All pairs of one join
  are key pairs or none are (`MQ3046`).
- **The pairs cover exactly one unique key** (A.2), each attribute once. A partial key, an extra pair, a repeated
  attribute, an association attribute, a to-many path, a converted anchor and a boxed-type mismatch are refused with
  the existing codes and wording (`MQ3046`; `MQ1911` at first resolution for the hand-written form).
- **Basic attributes only**, including flattened `@Embedded` paths (`code.value`). A natural id that is an
  association can never be matched and says so in the diagnostic. The target attribute may carry an
  `AttributeConverter`; the anchor may not (D-191, unchanged): the join compares database values.
- **Everything else is R-PROC-46 unchanged**: source or column anchors, `when`, chains on earlier column-anchored
  joins, `LEFT` or `INNER`, columns over the entity and its to-one paths.

**A.2 What counts as a unique key.** Discovery only decides whether the pairs are accepted. It never skips Part C.

1. **The provider's answer is authoritative when present.** `ProviderSupport#uniqueKeys(emf, entityClass)` (R-VND-33)
   returns `Optional<List<UniqueKey>>`. Present means "these are all the unique keys the mapping declares", from
   whatever source (annotations, `orm.xml` with `metadata-complete`, overrides, the naming strategy applied). Empty
   means "can't tell", and the library falls back to reflection. The Hibernate module answers the natural id from the
   entity descriptor's natural-id mapping and unique constraints from the boot `Metadata` (through an `Integrator`),
   so on Hibernate an implicit column name, an `@AttributeOverride` and an `orm.xml` override are all handled.
2. **Reflection fallback** (`jakarta.persistence` only, INV-7): a single basic attribute with `@Column(unique = true)`
   honouring `@AttributeOverride` on the path, or a `@Table` unique constraint or unique index whose `columnNames` /
   `columnList` equal the attributes' **explicit** `@Column(name)` values, compared after removing quotes, case-
   insensitively. An implicit name is never matched.
3. **Refused as evidence, with a diagnostic naming the reason:** a non-leaf target under `TABLE_PER_CLASS` (each table
   is unique alone; the union is not, as R-PAG-26 already notes for ids); a `@Table` on a `SINGLE_TABLE` subclass,
   whose constraints never reach the DDL. Hibernate itself rejects that `@Table` at bootstrap; the portable and
   processor rules still refuse it as evidence. The processor qualifies its union check by subtype visibility: a
   declared key on a `TABLE_PER_CLASS` target needs provider evidence or a metamodel that establishes leaf status.
4. **Matching.** Constraints and indexes match by effective table as well as column. When basic attributes alias one
   physical column, each path can cover that column on its own. A path rooted at an id attribute is never a key
   pair (Part B as well).
5. **XML mappings** reflect what the provider maps. The JPA schema has no natural-id element. With Hibernate's
   extended mapping schema and `metadata-complete`, 7.4 exposes the XML natural id; 6.6 accepts the XML and exposes
   the unique column but omits the natural id (spike step 1).

Evidence comes in two kinds: processor-recorded or asserted evidence, which inspection reads from a query
definition, and hand-written `DECLARED` evidence, resolved per persistence factory at first resolution.

**`UniqueKey`** is a final class (not a record, so it can grow): the flattened attribute paths, the origin (natural
id, constraint, column, asserted) and whether the key is mutable. A mutable natural id is accepted; its value can
change during a keyset walk ordered by a joined column, which R-PAG-14 already describes for any mutable order key.

**The processor** reads `@org.hibernate.annotations.NaturalId` by name (no import, INV-7), `@Column(unique = true)`
and `@Table`, with the reflection rules above. The generated join records the origin it found. At first resolution
the runtime trusts that origin unless the provider gives a present answer that lacks the key, which is `MQ1911`
naming both views. A processor-accepted key on a provider without the SPI therefore keeps working.

**A.3 Nullable keys.** SQL `=` never matches `NULL`: a `NULL` anchor reads null joined columns under `LEFT` and drops
the row under `INNER`, as an orphan id does; target rows with a `NULL` key never match, and the check ignores a `NULL` key tuple (never a duplicate). No
new rule.

**A.4 Hand-written form.** `EntityJoin.onKey(ColumnField<M, ?, ?> anchor, String attribute)` returns a `KeyOn<M>`, a
type of its own, taken only by `EntityJoin.ofKey(name, entity, kind, uniqueness, validation, List<KeyOn<M>>)`, whose
`KeyJoinValidation` is required. A mix of id and
key pairs, and an assertion or validation setting on an id join, therefore don't compile. The key match of A.2 runs at first resolution
with the other metamodel checks R-SRC-23 lists.

**A.5 Everything downstream** is the entity-join behaviour of R-SRC-23 to R-SRC-25:

- **Counts.** `Agg.count` over the joined entity counts its first id attribute, or the row count where R-AGG-19 makes
  it eligible (D-199). The target row has an id even though the join didn't compare it.
- **Cursors.** A joined-entity column's identity path stays `entity(<join>).<attr...>` (R-PAG-19, D-196).
- **Nested models.** `@Join(entityJoin = "sku")` (R-PROC-48) works over a key join. Its presence is decided by the
  nested model's `@PrimaryKey` (R-PROC-48 rule 3), unchanged.
- **Chains.** A later join may anchor on a key join's columns (D-215). Its own check, if it is a key join too, follows Part C; its
  row guard counts against the anchor values read through the first join.
- **`when`.** An outer-side term only narrows the join; the row guard's sub-query carries the same term, the statement check ignores it (Part C §Scope).
- **Locks, writes.** Refused for every entity join today (`MQ2211`, `MQ1903`, the write codes); no change.

### Part B — an asserted key (R-SRC-26)

`@JoinEntity(uniqueness = Uniqueness.ASSERTED)` (default `Uniqueness.DECLARED`) and `ofKey(..., Uniqueness.ASSERTED,
...)` accept key pairs that A.2 can't match. The pairs must still name basic, type-matched attributes with an
unconverted anchor; only the lookup is skipped. Inspection records each join's uniqueness origin (R-SRC-23's
inspection sentence), so a review can list every asserted join.

The assertion exists because the commonest case for this RFC (an entity the user can't change, a unique index added
by a migration and never mirrored in the mapping) is exactly the one A.2 can't see. Since Part C checks declared and
asserted joins alike (unless `TRUST`, Part D), the assertion costs no safety; discovery catches a wrong attribute at build instead of at the
first duplicate in production. `uniqueness` on a join without key pairs is `MQ3046`. `Uniqueness` is evidence only; validation is Part C's
`KeyJoinValidation`.

### Part C — the key check (R-SRC-27)

A declared key can be violated (`@Column(unique = true)` only drives DDL generation; the schema may predate it; a
natural id is enforced only by the DDL Hibernate generated). A violated key multiplies outer rows, and no order- or
page-based check catches every copy: copies under an order that reads the joined side are not adjacent, a copy split
across a page boundary is silently skipped by the next cursor, and offset pages, `stream`, `first` and child loads
keep no state between rows. So the check does not look at results; it asks the database.

**Evidence and validation are separate.** `Uniqueness` (`DECLARED`, `ASSERTED`) records how the key was found.
`KeyJoinValidation { CHECK, TRUST }` (`@Incubating`) decides what runs: `@JoinEntity(keyValidation = ...)` and the
`ofKey` parameter. A key join must name exactly one (`MQ3046` in the processor; `ofKey` rejects a null; the
annotation member is `KeyJoinValidation[] keyValidation() default {}`, so an id join leaves it empty): the cost of `CHECK` depends on the
target's size and constraints (§Cost), and the user picks it knowingly. There is no `INHERIT` while no configuration
supplies a fallback. `ASSERTED + CHECK` covers a migration-only key; `DECLARED + TRUST` covers a mapped key the caller
vouches for (Part D). `keyValidation` on a join without key pairs is `MQ3046`.

**Two forms.** Both count actual target rows (also under `LEFT`), exclude key tuples with a `NULL` component, apply
the target-side `joinFilter` before grouping, and use the comparison the `ON` uses (collation and coercion).

*Row guard*, for a key join `j` with pairs `(anchor_i, attribute_i)`, target-side `joinFilter` `f` and `when` term `w`:

```sql
(select count(*) from sku s2 where s2.code = l.sku_code [and <f>] [and <w>])
```

*Statement check*, for a single-column key, and for a composite key:

```sql
(select case when count(distinct s2.code) <> count(s2.code) then 1 else 0 end from sku s2 [where <f>])
exists (select 1 from sku s2 where s2.code is not null and s2.size is not null [and <f>]
        group by s2.code, s2.size having count(*) > 1)
```

Both are built in `core` as Criteria sub-queries (the RFC 0015 machinery, D-150). The guard reads the join's own
anchors (a source field, a root column, or a column read through an earlier join) and applies the target-side
`joinFilter` the `ON` carries, so a key that matches once under the filter is never rejected. The statement check
reads the target only. Its flag comes from a one-row check source left-joined to the payload in the same SQL
statement, with a projected presence marker that tells the check-only row from a payload row holding `NULL`s; paging
bounds apply inside the payload. On Hibernate a source-backed payload is registered as a top-level CTE, keeping the
generated keys of existing CTEs (a derived table made H2 translate a joined source as lateral and drop a `LEFT` row,
spike round 2).

*Catalog proof.* Before the first checked statement for a mapped key (entity and key attributes) in a persistence
factory, the library asks the database whether the target key is unique: a unique, non-partial constraint or index on
exactly the key columns, with no expression or prefix column. The probe runs once per factory and mapped key, at the
first checked read inside a transaction, on that read's connection, under a savepoint, outside any lock. Its answer,
positive or negative, a failed probe included, is kept for the factory's lifetime; a failed probe logs one line. A
statement whose mapped key has a cached answer makes no JDBC call for the proof. A read outside a transaction keeps
the runtime check and caches nothing. A proved key renders no row guard and no statement check: the same SQL as
`TRUST`. The probe sits behind `VendorProfile#keyCatalog()` (PostgreSQL and MySQL answer; others keep the check)
and `ProviderSupport#physicalKey` / `#withReadSavepoint` (R-VND-34). The proof is an optimisation under D-270: its
reference is the unproven check, behind an `EngineSwitches` switch, with a differential catalogue over Part C's
table and the round-4 benchmark as its result (D-276).

**`CHECK` contracts.** Like the uniqueness of `@Id`, these are the caller's, with no introspection:

- **Collation.** Each anchor and its paired target key column compare under the same collation. A key unique only
  under the target's collation (a MySQL `latin1_bin` target against a `utf8mb4_0900_ai_ci` anchor) can pass the
  statement check and the proof; the bounded row guard uses the `ON` comparison and still raises for a duplicate it
  reaches.
- **First-use relation.** A proof follows the relation resolved at first use. An unqualified table resolves through
  the connection's `search_path` (PostgreSQL) or default schema (MySQL) at that moment; a later connection that
  resolves the same mapping to another relation reuses the first answer. A schema-qualified mapping has no such
  caveat.
- **Retained index.** A cached proof assumes the relation keeps its enforcing index for the factory's lifetime.

| Statement | Form | Raises |
|---|---|---|
| bounded flat reads: offset `page()`, keyset page, `first`, `one(q)`, `one(q, key)`, `byKeys`, both primary-key-first steps (the look-ahead row included), fetch-plan parent reads, through-child and plain child loads | row guard: one hidden selected column per key join, read by the executor before mapping or dedup | `MQ2213` on the first row whose count exceeds 1, naming the join, the anchor values and the model key |
| count, page total, inline total, count over groups, unbounded `list` and `stream`, every export statement | statement check: one hidden flag per key join, read before mapping, dedup or sink delivery | `MQ2213` when the flag is set |
| grouped content, grouped pages, grouped exports, `Agg.*`, `firstBy` | statement check | `MQ2213` naming the join and the key attributes |
| any statement whose key the catalog proof answered | none (same SQL as `TRUST`) | nothing |

The child paths in this table use programmatic fetch plans; generated child models remain subject to `MQ3039`. Each
grouped child statement and each export page is validated; an unsupported child or export key statement is refused
before the parent read or the first sink delivery.

- **Hidden columns.** The guard's and flag's aliases are chosen against the final projection, a customizer's
  selections included; so is the window total beside a page or a grouped count. A group key's diagnostic bind is
  charged only when it adds another SQL occurrence of the key; a value the projection already holds is read by its
  position and left unchanged. A filtered `LEFT` key join charges each repeated guard's filter binds against the bind
  limit (`MQ1307`) on offset pages and both primary-key-first statements.
- **`DISTINCT`.** On a `DISTINCT` projection the guard normalizes valid rows' auxiliary values, so deduplication is
  unchanged, and carries the diagnostic values on a violation, so the projection still fails.

- **Order- and page-independent.** Both forms read the target table, not the result, so a violated key fails on the
  first statement that reads it whatever the order, the page size or which copy the database returned first.
- **Surfaced without a row.** The statement check reaches the executor even when the result is empty: a duplicate can
  erase the only group (`HAVING count(*) = 1` over a doubled input), and a flag projected as an aggregate over the
  result would vanish with it. The flag is a one-row source joined to the payload, or a check and payload read that
  share visibility; two ordinary reads at `READ COMMITTED` race and are not accepted. It is checked before mapping,
  dedup or sink delivery, so an export fails before its first item.
- **Once per statement.** The target scan runs once per statement, not per row or per export page row; the plan
  evidence of step 4 shows one validation per checked join per statement. Each export page statement carries its own.
- **Scope.** The statement check is target-only: it can raise for a duplicate key no outer row reaches, or whose `when`
  is false for every row. That is a data defect either way, and `MQ2213` says which form raised. Matching duplicates
  back to eligible anchors would need outer-side work in every statement (Alternatives).
- **Before dedup.** Child loads (R-FCH-04), the page-total dedup (R-EXE-04) and R-PAG-26's filter-only to-many dedup
  all run after the flag is read, so none of them can hide a violation. A model with no `@PrimaryKey` is checked the
  same way: the check needs no key.
- **Unchanged counting.** The count statements count exactly what they count today; the check is an extra flag in
  the same statement, not a distinct count. A valid key never changes a total.
- **Declared and asserted keys alike** (a `TRUST` join opts out, Part D). Discovery decides acceptance, the check
  decides correctness.
- **Rendering.** Criteria stays the API. Provider rendering of either form sits behind `ProviderSupport` and database
  differences behind `VendorProfile` (INV-6, INV-7). A checked shape where neither form renders soundly on a vendor or
  Hibernate line is refused with a portability code before any statement, never run unchecked.
- **Cost** (spike round 4, Hibernate 7.4, PostgreSQL 17 and MySQL 8.4, median against the same `TRUST` join). With
  a catalog proof, `CHECK` costs the same as `TRUST` (30 of 30 cells within 1.05×, worst 1.048×). Without one, a
  bounded read adds an indexed probe per returned row (the page up to 1.27×), and every count, total, grouped read,
  unbounded read and export page adds one read of every target key, so its cost grows with the target table, not with
  the result: within 1.07× through 10,000 target keys and 1.11–1.18× at 100,000. User docs state this before a
  user picks the mode; `TRUST` removes the cost and makes the user responsible for the key.
- **Mapped associations.** A mapped `referencedColumnName` association (AC-COL-15) already joins on a non-id key
  without any check, as `TRUST` does: a duplicate target key repeats rows in both. A `CHECK` key join raises `MQ2213`
  instead.

### Part D — trusting a key (R-SRC-28)

`@JoinEntity(keyValidation = KeyJoinValidation.TRUST)` / the `ofKey` overload with `KeyJoinValidation.TRUST` accepts
the pairs under either `Uniqueness` value (A.2's lookup still runs, to record the origin, but a miss doesn't refuse)
and renders **no check at all**: every statement carrying only `TRUST` key joins renders the same SQL shape as an id
join, apart from the paired column. It exists for a user who can't change the schema (no unique constraint can be
added) and won't pay the check.

- **Not silent.** The user chose it, per join, as they choose the column mapped as `@Id`: the library trusts an id's
  uniqueness without a check too. A violated trusted key duplicates or skips rows exactly as a violated `@Id` does.
- **Warning.** First resolution logs one `WARN` per join definition instance, even when it is reused across
  factories, naming the model, the join, the key attributes and the consequence ("a duplicate key duplicates or skips
  rows; no key check"). Inspection shows evidence and effective validation separately, e.g. `DECLARED, TRUST
  (unguarded)`, so a review can list every unchecked join.
- **Optional audit.** `ModelQueryConfig#trustedKeyAudit(TrustedKeyAudit)` with `NONE` (default) and `FIRST_USE`; the
  Spring starter binds `modelquery.entity-joins.trusted-key-audit=first-use` (R-SPR-08), and the portability dry run
  keeps the setting like every other one. `FIRST_USE` runs one duplicate scan per persistence factory, join definition
  and effective bound target filter, before any model statement that carries the join:
  `select <key> from <target> where <key> is not null group by <key> having count(*) > 1`, fetching one row, over the
  statement check's domain (target-side `joinFilter`, the `ON`'s comparison), so a `NULL` key tuple, which the join
  can't match, is not a duplicate. It scans the whole target key, also when the join has a `when`. A hit is
  `MQ2213`. Statement-check support is validated before any audit SQL runs. The answer is cached, so a later write can
  invalidate it; it catches duplicates present at first use, not later ones. It audits `TRUST` joins only; a `CHECK`
  join never needs it. Measured scan cost by catalogue size: spike step 6 and round 2.
- **Visibility.** The scan reads committed rows on an entity manager of its own, outside the caller's transaction, so
  a caller's uncommitted or rolled-back change can't cache a wrong answer; it holds a second connection for that one
  statement. Under JTA a new entity manager joins the caller's global transaction, so the scan runs in it and sees its
  changes; that is documented, with no `jakarta.transaction` dependency (D-277). A later `STARTUP` value (scan at
  factory creation) is the possible remedy; it is not in this RFC.
- **Offline portability.** The portability dry run has no rows to scan: it answers each trusted-key scan as finding
  no duplicate, runs no statement, caches nothing and goes on to the call's own statement, through the not-API
  `jpa.vendor` seam `TrustedKeyScans.offline`, as `InlineCountFallback` does for inline counts (D-139).
- **AC-SRC-25.** The trusted-key scan is a third read without a `BuiltQuery`; the executor's overload takes a
  `TrustedKey`, so a model statement's `Tuple` query still has no unchecked overload.
- **Scope.** `TRUST` is per join: a statement with one checked and one trusted key join carries the check for the
  checked join only. `keyValidation` on a join without key pairs is `MQ3046`.

### Vendor and provider SPI

- **`ProviderSupport#uniqueKeys(EntityManagerFactory, Class<?>)`** (`@Incubating`):
  `Optional<List<UniqueKey>>`, default `Optional.empty()`. Read once per factory and entity at first resolution. The
  Hibernate module answers from the natural-id mapping and the boot metadata on 6.6 and 7.4 (the spike pins the
  accessors). `ProviderSupport` is the provider-facts SPI and the code stays in `model-query-hibernate` (INV-7).
- **Provider rendering of the two forms** (a scalar `count` sub-query, an `exists` over a grouped sub-query, the
  one-row check source of Part C) sits behind `ProviderSupport`, with a portable fallback in `jpa`.
- **`VendorProfile`:** a capability answer for each rendering where vendors differ; a profile without
  statement-check support refuses with `MQ4015` before any SQL, and a payload the provider can't wrap (a collection
  fetch, a `DISTINCT` payload ordered by an unselected expression) with `MQ4014` (spike step 5). Never branched at a
  call site (INV-6).
- **Catalog proof** (R-VND-34): `VendorProfile#keyCatalog()` resolves the target relation and reads its unique
  indexes (PostgreSQL, MySQL; empty elsewhere); `ProviderSupport#physicalKey(emf, entity, attributes)` maps the key
  attributes to the table and columns; `ProviderSupport#withReadSavepoint(em, probe)` runs the probe on the read's
  connection under a savepoint. All `@Incubating`, defaults empty.
- **Hibernate unique keys.** The spike read Hibernate's `Table.uniqueKeys` field reflectively, because
  `getUniqueKeys()` mutates boot metadata. That is internal API: the milestone replaces it or pins it per line with a
  test (D-277).

### Spike plan

On H2, PostgreSQL 14/17 and MySQL 8.0/8.4, both Hibernate lines, results in `rfc/0031-spike-results.md`:

1. **Key discovery.** Natural id by annotation and by `orm.xml` (`metadata-complete`), `@Column(unique = true)` with
   and without `@AttributeOverride`, `@Table` constraints and indexes with explicit and implicit names, a `SINGLE_TABLE`
   subclass `@Table`, a `TABLE_PER_CLASS` non-leaf target: what the provider answer, the reflection fallback and the
   processor each report; the Hibernate accessors on 6.6 and 7.4.
2. **Rendering.** The key `ON` and both check forms on every statement in Part C's table, source- and column-anchored,
   `LEFT` and `INNER`, with `when`, a target-side `joinFilter` and a chain; rows equal native SQL.
3. **Violated key.** One `code` shared by two `Sku` rows, across: orders that read the joined side (`skuName, id`),
   nullable and descending order keys, page sizes 1 and 2 that split the copies, `first`, `one`, `stream`, both
   primary-key-first steps, through and plain children, a selected to-many column, a customizer's to-many join, a model
   with no `@PrimaryKey`, a grouped `sum` with an unread `LEFT` key join, `firstBy`, a filtered `LEFT` join, `NULL` key
   tuples (no false positive), and a duplicate that erases the only group (`HAVING count(*) = 1`). Every violated one
   raises `MQ2213`, including on an empty result.
4. **Cost.** Each check form against the same key join without it (the id-paired join reported for reference) at the
   RFC 0029 benchmark's scale; plans show the check evaluated once per statement. Claim: see Spike outcome.
5. **Portability.** The scalar `count` sub-query, the grouped `exists` and the one-row check source in Criteria on both
   lines and every Tier-1 vendor; the `VendorProfile` list of Part C.
6. **Trusted key.** A `TRUST` join renders the same SQL shape as an id join on every statement of Part C's table, logs
   one `WARN` per join definition, shows `DECLARED, TRUST (unguarded)` in inspection; `trustedKeyAudit(FIRST_USE)`
   raises `MQ2213` on a pre-existing duplicate before that join's statement, excludes `NULL` tuples, caches per factory,
   and costs one target scan per factory (measured in step 4's run).

#### Spike outcome (first round)

The first design (a per-row guard on every statement, `Uniqueness.TRUSTED`) was spiked in steps 1-6. Step 4
**missed** the claim set before the run (user, 2026-12-11): on Hibernate 7.4, PostgreSQL 17 and MySQL 8.4 at 50,
10,000 and 100,000 target rows, the guard's median was at most 1.25× the same key join without it, and every vendor
plans the guard as a unique-index probe. Measured: count 2.0-23.3×, export 1.8-17.6×, page mostly within (1.25× on
PostgreSQL at 50 rows, 1.80× on MySQL at 10,000). PostgreSQL planned a sequential scan at 50 rows and a unique-index
probe at 10,000 and 100,000; MySQL probed at every size. The miss changes the design (the statement check of Part C
for counts, grouped statements, totals and exports), not the threshold.

The round also found two defects, to fix in the next round:

1. The row guard omits the target-side `joinFilter` that the `ON` carries, so it can reject a key that matches once.
2. A duplicate that erases the only group (`HAVING count(*) = 1`) leaves no row to carry the flag: export ends empty
   and a grouped count returns 0 instead of `MQ2213`.

**Claim for the rerun (set before the run, user 2026-12-11).** On Hibernate 7.4, PostgreSQL 17 and MySQL 8.4,
the median with the check is at most 1.25× the same unchecked key join in every route × vendor × size cell, with
routes page, paged export, count, inline total and grouped count, at 50, 10,000 and 100,000 target rows, every check
round trip included; the plans show one validation per checked join per statement on the per-statement path. Plus
differential correctness on both Hibernate lines across Tier 1, including `when`, a filtered `LEFT`, `NULL` key
tuples and a duplicate that erases the only group. The reference switch, plans and fork-level uncertainty are recorded
under R-REL-14/16, R-QA-17 and D-270.

#### Spike outcome (rounds 2 to 4)

- **Round 2** (the statement check, `KeyJoinValidation`, both defects fixed). Correctness held: the violated-key,
  portability and trusted-key matrices passed on H2, PostgreSQL 14/17 and MySQL 8.0/8.4 on both lines (28 cases per
  cell), and the plans showed one check per statement. The cost claim **missed** in 3 of 30 cells: PostgreSQL
  17/100,000 paged export 1.33× and inline total 1.36×, MySQL 8.4/50 paged export 1.30×. An indexed-anchor rerun
  showed PostgreSQL's ratios moving by up to 0.5 between runs, while count and grouped count stayed at 1.16–1.42×:
  the per-statement scan of 100,000 keys is a real cost. The `CHECK` collation contract was decided here (user,
  2026-12-12).
- **Round 3** (catalog proof, `count(distinct)`, required `keyValidation`; claim set before the run: a constrained
  target's `CHECK` within 1.05× of `TRUST` in all 30 cells). **Missed** in 8 of 30. A proved `CHECK` rendered the
  same SQL as `TRUST`; the misses came from the proof lookup, which still took a savepoint, a resolve query and a
  release before every statement (1.0–1.7 ms a page).
- **Round 4** (one probe per factory and mapped key, no JDBC call once answered; claim unchanged, plus a
  deterministic JDBC-call gate and an A/A control). **Met:** 30 of 30 cells within 1.05× (worst PostgreSQL 50-key
  page, 1.048×); `KeyJoinJdbcCallsTest` showed a warm proved `CHECK` read making exactly `TRUST`'s JDBC calls; the
  `TRUST`/`TRUST` control stayed within 0.99–1.03× on the constrained target. Unconstrained (the check runs, not
  gated): Part C §Cost.

### New ids

| Id | Statement |
|---|---|
| R-SRC-26 | What counts as a unique key of a joined entity (A.2), the assertion, and `Uniqueness` as evidence only (Part B) |
| R-SRC-27 | The key check: `KeyJoinValidation` required on a key join, the row guard, the statement check, the catalog proof and the `CHECK` contracts, refusal where neither form renders (Part C) |
| R-SRC-28 | `KeyJoinValidation.TRUST`: no check, the warning, the inspection text, `trustedKeyAudit` (Part D) |
| R-VND-33 | `ProviderSupport#uniqueKeys` and `UniqueKey`; the rendering capability answers of Part C |
| R-VND-34 | The catalog proof SPI: `VendorProfile#keyCatalog`, `ProviderSupport#physicalKey`, `ProviderSupport#withReadSavepoint` |
| AC-SRC-71 | Source- and column-anchored key joins match native SQL on Tier 1 and both lines, `LEFT` and `INNER`, with `when`, a target-side `joinFilter`, a chain and a nested `@Join(entityJoin)` |
| AC-SRC-72 | Each recognised key source accepts the pairs; an unrecognised key, a partial key, a non-leaf `TABLE_PER_CLASS` target, a `SINGLE_TABLE` subclass `@Table`, an id-rooted path, mixed pairs and `uniqueness` or `keyValidation` on an id join are refused; a key join without `keyValidation` is refused |
| AC-SRC-75 | A constrained target's `CHECK` renders the same SQL as `TRUST` after the first checked read; a warm read makes exactly `TRUST`'s JDBC calls (no savepoint); a read outside a transaction keeps the check and caches nothing; a failed probe caches a negative answer and logs once; the differential catalogue matches the unproven reference |
| AC-SRC-73 | A violated key raises `MQ2213` on every statement of Part C's table, under every order and page size of spike step 3, also on an empty result and when a duplicate erases the only group; the row guard applies the target-side `joinFilter`; `NULL` key tuples, a `when` and a filtered `LEFT` raise no false positive; each statement renders one validation per checked join |
| AC-SRC-74 | A `TRUST` key join renders no check on any statement (same SQL shape as an id join), logs one `WARN` per join definition, shows evidence and validation separately in inspection (`DECLARED, TRUST (unguarded)`); with `trustedKeyAudit(FIRST_USE)` it raises `MQ2213` before the join's first statement when the target holds a duplicate key (not for `NULL` tuples), once per factory and join |
| AC-PROC-n | The processor's key discovery, the recorded origin, and the runtime's `MQ1911` when the provider disagrees |
| AC-VND-n | The Hibernate `uniqueKeys` answers natural ids and unique constraints on 6.6 and 7.4, from annotations and `orm.xml` |
| AC-EXE-n, AC-FCH-n, AC-AGG-n | The check on counts, inline totals and exports, the row guard on child loads before dedup, and the check on grouped reads and `firstBy` |

## Other id-only restrictions, and why they stay

This RFC changes only the entity join and the nested model over it:

| Restriction | Rule | Stays because |
|---|---|---|
| `@JoinSource` pairs must be the source's full key | R-PROC-44 / `MQ3044`, R-SRC-21 / `MQ1910` | a source's key is its group key or declared `@PrimaryKey`; a source has no other unique key to match. Additive later with the same `attribute` shape |
| `@Join(entityJoin)` nests only over a full-id join | R-PROC-48 / `MQ3047` | lifted by A.5 |
| A to-one read by its id refuses `referencedColumnName` | R-PROC-33 / `MQ3002` | a different question (whether the foreign-key column holds the id); unaffected |
| Writes reading a to-one by id need a primary-key reference | R-COL-29 / `MQ1004` | a write keyed on a non-unique value changes rows nobody selected, and no guard can undo a write |
| `@Child(through)` and element-collection children key on the root `@Id` | R-FCH-14, R-FCH-19, R-FCH-20 / `MQ3406` (D-100) | a duplicate parent key merges two parents' children. A later RFC could reuse A.2 and a guard there |
| Bulk-write keys (`whereKey`, `generateChanges`) are the id | R-WRT-08 / `MQ3306`, R-GEN-22 | as the write row above |

Already non-id today: `@Join` through a mapped `referencedColumnName` association (AC-COL-15), plain `@Child` keys
(R-FCH-03), a `@PrimaryKey` on a unique non-id column (checked by `MQ2213`), enricher keys (R-FCH-15), and correlated
columns, whose scalar sub-query fails in the database on a second row.

## Compatibility

Additive. `On#attribute` and `JoinEntity#uniqueness` default to the current meaning; `onKey`, `KeyOn`, `ofKey`,
`Uniqueness`, `KeyJoinValidation`, `TrustedKeyAudit`, `UniqueKey` and `uniqueKeys` are new. No existing model,
query or SQL snapshot changes; the check renders only on statements carrying a key join.

## Alternatives

- **Do nothing: map a read-only association.** Works for an outer entity the user owns (AC-COL-15); fails for source
  anchors, entities the user can't change, and orphan values, which is the motivating report.
- **Guard by result inspection** (the first draft: R-PAG-26's adjacent-key check extended to `list()` and offset pages,
  a distinct page total, grouped queries over asserted keys refused). Rejected in architect review: copies are not
  adjacent under an order that reads the joined side, a copy split across a page boundary is skipped silently,
  `stream`, `first` and child loads have no check at all, a selected to-many column makes the `list()` check fire on
  valid data, a distinct total under-counts beside a to-many column, and declared keys are no safer than asserted ones.
- **Refuse every order that reads a key join**, keeping result inspection. Rejected: it closes only the first hole,
  and ordering by the joined name is the motivating report's main order.
- **A first-match join** (`on s.id = (select min(s2.id) from Sku s2 where s2.code = l.sku_code)`). Always at most one
  row with no discovery. Rejected: it hides duplicates (the library turns silent data problems into exceptions),
  needs a single basic id for `min`, and puts a correlated sub-query in every `ON`.
- **Discovery only, no assertion.** Leaves out the commonest real case (Part B); users would fall back to a native
  query with no guard at all.
- **A per-row guard on every statement** (the first design). Correct, but it missed the cost claim on counts and
  exports (Spike outcome); the statement check keeps the guarantee for those statements at a bounded cost.
- **No opt-out of the check.** The first draft refused one: a declared key can be violated as easily as an asserted
  one, and the check is what makes R-PAG-* hold. Changed (user, 2026-12-11): some users can't change the schema and
  won't pay for it; an explicit per-join `KeyJoinValidation.TRUST` with a warning is their contract, as `@Id` already
  is (Part D). Neither value is the default (round 3): the user picks one per key join.
- **`CHECK` as the default.** The rounds 1 to 3 design. Dropped in round 3: the unproven check's cost grows with the
  target table (Part C §Cost), and a default hides that choice; requiring `keyValidation` makes it at the join.
- **`Uniqueness.TRUSTED` as a third evidence value** (Part D of the first design). Rejected: it conflates how the key
  was found with whether it is validated. `ASSERTED + CHECK` (migration-only key) and `DECLARED + TRUST` (a mapped key
  the caller vouches for) are both meaningful and one enum can't say them.
- **Trust the key when a database constraint exists.** Rejected in the first draft, **adopted in round 3** as the
  catalog proof (Part C) after the unproven check missed its cost claim: a unique, non-partial index on exactly the
  key columns, probed on the read's own connection. Its limits are the `CHECK` contracts (collation, first-use
  relation, retained index), stated rather than introspected. Mapping metadata alone is still never proof.
- **Probe per statement, keyed by the resolved relation** (round 3). Exact under a changing `search_path`, but three
  round trips per statement before the cache is read missed the 1.05× claim; the per-factory, per-mapped-key cache of
  round 4 trades that exactness for the first-use contract.
- **Drop the check, or make it an unchecked default** with `CHECK` opt-in. Rejected: a mapping declaration shows which
  attributes form the key, not that the data obeys it, and every statement then fails silently when one anchor
  matches two target rows:

  | Statement | Silent effect of a duplicate key |
  |---|---|
  | Offset and keyset page | two slots for one root and a false `hasNext`; a tied copy skipped by a strict cursor; the same root on a nonadjacent page |
  | Count, totals, grouped | a flat count counts two rows for one root, even through an unread `LEFT` join; grouped aggregates inflate, split a group or change `HAVING` membership |
  | Export | offset dedup drops a joined variant; copies on separate pages both reach the sink; keyset skips a tied copy |
  | `first`, `one`, children | a wrong joined value; `one` succeeds when a later predicate leaves one copy; two copies collapse to one child key and keep one payload |
  | Primary-key-first | step 1 spends two slots on one key; step 2 replays one payload into both |

  That breaks INV-4 and INV-5; R-PAG-26 is explicitly partial. The trust precedent (Q-26, D-154) is a documented
  assumption about identity, which `TRUST` keeps as an explicit choice.
- **A statement check scoped to eligible anchors** (match duplicate keys back to the outer rows through the real `ON`,
  `when` included, before grouping and paging). Exact scope, but it needs outer-side work in every statement and
  defeats the once-per-statement scan; the target-only check is conservative and says so in `MQ2213`.
- **Detect a violated key without changing the SQL.** Result inspection misses copies that aren't adjacent, copies
  split across pages, `stream`, `first`, child loads and inflated counts (above). Only the optional first-use audit
  survives, for `TRUST` joins, as Part D's audit, not as a guarantee.
- **Check uniqueness against the database catalogue at startup.** Rejected: a factory-wide catalogue sweep at
  startup reads tables no query uses and needs a connection before any transaction. The adopted proof runs lazily, per
  mapped key, inside the first checked read's transaction; a vendor without a `keyCatalog` answer, or a probe that
  fails, keeps the data check.

## Resolutions recorded

Each is recorded in a D-n with the spike's evidence; no question stays open.

1. **D-275** (the design): key pairs name exactly one unique key, found by the provider's present answer, else
   reflection over `@Column(unique = true)` and explicitly named `@Table` constraints, refusing non-leaf
   `TABLE_PER_CLASS` targets, `SINGLE_TABLE` subclass `@Table`s and id-rooted paths (A.2); `Uniqueness.ASSERTED`
   covers keys the mapping can't show (Part B); `KeyJoinValidation { CHECK, TRUST }` is required on every key join,
   with no default (Part C); under `CHECK` bounded reads carry the row guard and every other statement the
   per-statement check, surfaced on an empty result, `MQ2213` on a violation, refused where neither renders (Part C);
   `TRUST` renders no check, warns once per join definition, and `trustedKeyAudit(FIRST_USE)` is its optional scan
   (Part D); the hand-written pairs are their own type (A.4); the other id-only restrictions stay.
2. **D-276** (the catalog proof and the `CHECK` contracts): one probe per persistence factory and mapped key, at the
   first checked read inside a transaction, a failed probe cached as negative with one log line, no JDBC call once
   answered, the unproven check as its D-270 reference; collation, first-use relation (`search_path`) and retained
   index are the caller's contracts, with no introspection.
3. **D-277** (integration): the starter property, the JTA note, the `TrustedKeyScans.offline` seam and its
   LayeringRules entry, AC-SRC-25's third read, and replacing or pinning the reflective `Table.uniqueKeys` read.
4. **D-278** (placement): M41 in 0.18.0, slices at `opus` / `high`; the freeze moves to M42.
