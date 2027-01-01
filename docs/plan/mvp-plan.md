# Model Query — MVP Plan

The working plan: how each milestone breaks into slices. `docs/spec/delivery/62-roadmap.md` owns the milestone
definitions and exit criteria. This file holds what to build, never progress: status is read from git
(`delivery/61` R-REL-06).

---

## 1. M0 — Bootstrap

**Goal:** a build that can host M1 with every gate already wired, so no later milestone has to add CI plumbing.

| Slice | Contents | Done when |
|---|---|---|
| M0.1 | Maven multi-module skeleton, BOM, wrapper, `.editorconfig` | `./mvnw verify` green from a clean checkout |
| M0.2 | ArchUnit layering rules for INV-7, with a deliberately bad fixture proving each fails | AC-REL-02 |
| M0.3 | TCK harness: Testcontainers for H2/PostgreSQL/MySQL, fixture schema, 20 000-row seed, vendor parameterization | CI green on an empty TCK |
| M0.4 | CI workflows: PR gate, nightly matrix, AC audit skeleton | `delivery/60` R-QA-08, R-QA-09 |
| M0.5 | SQL-snapshot harness (`datasource-proxy`) with one reference query | `delivery/60` R-QA-03 |

**Exit:** CI green on an empty TCK; every gate a later milestone needs already runs.

## 2. M1 — Core

Spec: `api/10`, `api/11`, `api/12`, `api/13`. Model: `architect-review` required for the `SelectField` hierarchy and the
`Filters`/`Having` split, since both are public generic signatures (D-3).

| Slice | Contents | Done when |
|---|---|---|
| M1.1 | `TableField`, `JoinContext`, join keys, `as`, `on`, `withParent` | AC-COL-01..03 |
| M1.2 | `SelectField`, `ColumnField`, type checking, `withTable`, `SelectSet` | AC-COL-04, AC-COL-05 |
| M1.3 | `Row`, `RowMapper`, `SetterMapper`, `OrderField`, null precedence | AC-COL-06, AC-COL-08 without `model-query-hibernate` |
| M1.4 | `ModelQuery` builder, `PrimaryKey`, `afterMap`, `QueryCustomizer` | AC-QRY-01..09 at definition level (see note), AC-COL-09 |
| M1.5 | `Filters`: comparison, sets, strings, nulls, `compare` | AC-FLT-01, 02, 05..07, AC-COL-07, AC-QRY-07 `where` row |
| M1.6 | `Filters`: `or`/`not`/`when`/`apply`, `exists`, join resolution inside `or`, `add` | AC-FLT-03, 04, 09..11 |
| M1.7 | `Agg`, `AggregateField`, `groupBy`, `having`, grouped build-time checks | AC-AGG-01..12, AC-QRY-07 `groupBy` row |

M1.4 tests AC-QRY-03 and AC-QRY-04 on the built selection and mapping. Their paging and `export` halves need the
executor and are owed by M2.3, which also calls the R-QRY-09 phase check on first execution. Likewise M1.7 tests
AC-AGG-09 at build time; that a grouped query with no `primaryKey` exports is owed by M2.6.

**Exit:** every `AC-COL/QRY/FLT/AGG-*` covered by a named test; H2 SQL snapshots committed.

## 3. M2 — Engine

Spec: `engine/20`, `engine/21`. Model: `architect-review` required for the export loop and the keyset predicate builder
(the two places where a bug loses rows silently).

| Slice | Contents | Done when |
|---|---|---|
| M2.1 | `ModelQueryExecutor.create`, `list`, `page`, `count` incl. grouped and collection-join counting | AC-EXE-01..05, AC-EXE-10 |
| M2.2 | `stream` with the closing contract | AC-EXE-06, AC-EXE-07 |
| M2.3 | Offset export: stable order, boundary dedupe, primary-key check, to-many refusal | AC-PAG-01..04, AC-PAG-12, AC-QRY-03/04 export halves |
| M2.4 | Keyset paging: cursors, ties, NULL handling | AC-PAG-05..07 |
| M2.5 | Primary-key-first paging with vendor clamping | AC-PAG-08, AC-PAG-09 |
| M2.6 | Grouped export | AC-PAG-10, AC-PAG-11, AC-AGG-09 export half |

A column selected through a to-many join repeats the primary key on several rows. Decided: key-based paging refuses it
with `MQ2204` (`engine/21` R-PAG-13, AC-PAG-12, owed by M2.3), and `count` counts its rows (`engine/20` R-EXE-04,
AC-EXE-10, owed by M2.1).

**Exit:** TCK green on Tier-1 databases.

## 4. M3 — Vendors

Spec: `vendor/40`, `vendor/41`, plus the vendor halves carried from M1 and M2 (`api/10` R-COL-12/13, `api/12` R-FLT-09,
`engine/20` R-EXE-08/11, `engine/21` R-PAG-05/07). Model: `architect-review` required for the `VendorProfile` surface
and for how vendor limits and null ordering reach `core` without a vendor name there (INV-6, INV-7), decided in M3.1
before any profile is written.

| Slice | Contents | Done when |
|---|---|---|
| M3.1 | `VendorProfile`, `DatabaseVendor`, `NullOrdering`; the H2, PostgreSQL, MySQL and `OTHER` profiles with the `vendor/41` §2 values; `ServiceLoader` discovery; resolution once per `EntityManagerFactory` (explicit config, Hibernate dialect, `DatabaseMetaData`) with the `INFO` log; the ArchUnit rule; the executor holds the resolved profile. Decides the mechanism by which limits and null ordering reach `core`, and whether `GroupedCountStrategy` folds into `VendorProfile` | AC-VND-01..04 |
| M3.2 | Each Tier-1 profile value asserted against the running database, on every Tier-1 version under the full matrix | AC-PRF-01, AC-PRF-06 |
| M3.3 | Vendor limits: `IN`/`NOT IN` chunking in `core` by `maxInListSize()` and `maxBindParameters()`; primary-key-first's step-2 clamp read from the profile in place of D-32's constants; `primary-key-first.batch-size` on `ModelQueryConfig` | AC-FLT-08, AC-PRF-02, AC-PRF-03 |
| M3.4 | Streaming and timeouts: `checkStreamingPreconditions` (`MQ2101`) and `applyStreaming` in `stream`; `mysql.streaming-mode`; `query-timeout` on `ModelQueryConfig` through `applyTimeout` | AC-EXE-08, AC-EXE-09, AC-PRF-04, AC-PRF-05, AC-PRF-08 |
| M3.5 | Null precedence through profiles: `HibernateCriteriaBuilder#sort` in `model-query-hibernate`; no null sort key when the vendor default already matches; `keyset.null-keys=honour-null-precedence` on `ModelQueryConfig` and its engine half, refused under `OTHER` | AC-COL-08, AC-PRF-07, AC-VND-05 |

AC-VND-06 (a Spring-registered profile bean overrides the `ServiceLoader` one) needs the Spring module and is owed by
M5. AC-VND-07 is `Future` (M6).

**Exit:** TCK green on the full nightly matrix.

## 5. M4 — Processor

Spec: `processor/30`, `processor/31`, `processor/32`. Model: the M4.1 `architect-review` is done; its outcome is D-37
(a column carries its `ColumnConverter`), D-38 (a join carries its presence key), D-39 (isolating processor, `CLASS`
retention), D-40 (Lombok in the processor's tests only), D-41 (dotted paths through embedded values) and Q-10.

| Slice | Contents | Done when |
|---|---|---|
| M4.1a | Every non-`Future` annotation of `processor/30` §1 at `CLASS` retention, with `@FilterColumns` and `suffix`; Lombok as a test-only dependency of the processor, with the ban kept elsewhere (D-40); dotted attribute paths in `ColumnField` (D-41) | AC-PROC-01, AC-COL-10 |
| M4.1b | `ColumnConverter`, the converted `ColumnField`, `Row.raw` and the executor's key and cursor reads through it, `MQ1408` (D-37); `TableField.presentBy`, the presence key in the model phases, `MQ1409` (D-38); their criteria added to `api/10` §7 | the new `AC-COL` rows for D-37 and D-38 |
| M4.2 | Processor base: the entity metamodel reader (R-GEN-01..03), flat class and record models (`@PrimaryKey`, `@Column(attribute)` through `@Embedded`, `@Transient`, `@ExcludeFromDefaults`), `ALL`/`DEFAULT`, `MAPPER`, `query()`, `map(Row)` for both shapes, `KEY`, `prefix`/`suffix` and their `-A` options, the collect-every-error reporter (R-DIAG-02, R-DIAG-03) with `MQ3001`, `MQ3002`, `MQ3004`, `MQ3008`..`MQ3010`, `MQ3015`; one file and one originating element per model, and the isolating registration | AC-PROC-02, AC-PROC-03, AC-GEN-01 (class, record), AC-GEN-02, AC-GEN-04, AC-GEN-05, AC-GEN-08, AC-GEN-09, AC-DIAG-02..04 |
| M4.3 | `@Column(converter)`; `@Join` and nested models: joined constants and `SelectSet`, automatic aliases, `Optional` mapping by the joined key, two-level nesting; `MQ3003`, `MQ3005`..`MQ3007`, `MQ3014`; the database criteria run in `model-query-tck` | AC-PROC-04, AC-PROC-05, AC-GEN-01 (nested pair), AC-GEN-03, AC-GEN-06, AC-GEN-07 |
| M4.4 | `@FilterColumn`: path resolution, join reuse, aliases; a `TableField` for every collection association on the root; `MQ3011`..`MQ3013` | AC-PROC-06..08 |
| M4.5 | `@Aggregate`, `@GroupBy`, `singleGroup`: `AggregateField` constants, `GROUP_KEYS`, the pre-configured `query()`; `MQ3201`..`MQ3205` | AC-PROC-09, AC-PROC-10, AC-GEN-01 (summary) |
| M4.6 | The diagnostic matrix completed (each code with Lombok on and off, class and record where both apply) and checked against `reference/90`; `samples/plain-jpa` moved to generated QModels only | AC-DIAG-01, AC-DIAG-05 |

The generated-code criteria run on H2 only: what a QModel renders is already covered per vendor by the TCK. AC-GEN-10..12
and `MQ3301`..`MQ3307` are `Future` (M6).

**Exit:** compile-testing suite green; `samples/plain-jpa` uses only generated QModels.

## 6. M5 — Spring

Spec: `integration/50`, `vendor/40` R-VND-03 (AC-VND-06), `api/11` R-QRY-14, R-QRY-15. Model: the `architect-review`
is done; its outcome is D-50 (fragment repository), D-51 (one paging method, total `null` when not counted), D-52 (per-call sort
in `core`), D-53 (profiles and defaults on `ModelQueryConfig`) and D-54 (per-factory binding, the `stream`
transaction).

| Slice | Contents | Done when |
|---|---|---|
| M5.0 | `model-query-core`: `SortSpec` and `ModelQuery.orderedBy`, resolving a property against the selected columns, `MQ2301` (matching rules now D-55 and D-58); `ExportOptions` with an optional page size (D-52, D-53) | AC-QRY-13 |
| M5.0b | Sort by model property path: a property on generated columns and `@Join` tables, `named(String)` on `ColumnField` and `TableField`, `orderedBy` matching property path then attribute path, no bare-name match for joined columns (D-55) | AC-QRY-13 |
| M5.1 | `model-query-jpa`: `exportPageSize` and `streamFetchSize` on `ModelQueryConfig`, applied by the executor; `vendorProfiles(...)` ahead of the `ServiceLoader` profiles (R-VND-03, D-53) | AC-QRY-14, AC-SPR-07 |
| M5.2 | `model-query-spring-data`: the `ModelQueryRepository` fragment without `findPage`, its implementation over `ModelQueryExecutor`, `ModelQueryRepositoryFactoryBean`; `stream` in a read-only transaction (R-SPR-01..03, R-SPR-12) | AC-SPR-01, AC-SPR-03 |
| M5.3 | `findPage`: `Pageable` and `Sort` adapters to `PageSpec` and `SortSpec`, null handling, `MQ2301`, `ModelPage` with a `null` total under `NO_COUNT` (R-SPR-04..07) | AC-SPR-04..06 |
| M5.4 | `model-query-spring-boot-starter`: `modelquery.*` properties read into `ModelQueryConfig`, the factory bean set for the default `@EnableJpaRepositories`, `VendorProfile` beans passed to the config, `ModelQueryConfigurer` and `MQ4005`, the startup `WARN` of R-SPR-09 | AC-SPR-08, AC-SPR-10, AC-VND-06 |
| M5.5 | `samples/spring-boot`: one application with three datasources (H2, PostgreSQL, MySQL), one profile per factory, run against Testcontainers; `M5` added to the audit's started scope | AC-SPR-02 |

`update`, `delete`, `ChunkTransactions` (R-SPR-10, R-SPR-11), the two `bulk-write` properties and AC-SPR-09 are `Future`
(M6).

**Exit:** the Boot sample green on H2, PostgreSQL and MySQL; `integration/50` and AC-VND-06 covered, except `Future`
criteria.

## 7. M6 — Bulk writes

Spec: `api/14`, `processor/30` R-PROC-18, R-PROC-19, `processor/31` §6, `processor/32` `MQ3301`–`MQ3307`, `vendor/40`
R-VND-11, `integration/50` R-SPR-10, R-SPR-11 and the `bulk-write` properties, `reference/90` `MQ1601`–`MQ1609`,
`MQ2501`, `MQ2502`, `MQ4004`. Every new public type is `@Incubating` (D-59). Model: `architect-review` required before
M6.1. It covers the public shapes, the `VendorProfile` method and bulk-write correctness. Questions:
(a) the staged builder types that make `where(...).all()` fail to compile (R-WRT-12), and the generics of `Changes<M>`
and `Assignment`;
(b) where `MQ1608` is checked, since `build()` in `core` sees no metamodel;
(c) where the `PersistenceContextMode` and default chunk-size settings live, since the spec names only the starter
properties;
(d) how the key-first path and the chunk loop reuse the export keyset, the R-PAG-07 clamp and composite OR-expansion
(R-WRT-11, R-WRT-17).
Record each answer as a `D-n`.

| Slice | Contents | Done when |
|---|---|---|
| M6.1 | `model-query-core`: `Changes<M>`, `Assignment` (sealed: value, null, expression), `ModelUpdate`, `ModelDelete` and their staged builders (D-60: `Start` → `primaryKey` → assignments → one row choice → `Options`), `set`/`setNull`/`setExpression`, `keepVersion`/`expectVersion`, `PersistenceContextMode`, `ChunkOptions` (D-62); the build-time checks `MQ1601`–`MQ1604`, the key part of `MQ1605`, `MQ1606`'s `keepVersion` case, `MQ1609`, `MQ1203` for a join root | AC-WRT-04, AC-WRT-08, the `build()` part of AC-WRT-05 |
| M6.2 | `model-query-jpa`: `ModelQueryExecutor.update`/`delete`; `core` write rendering (`buildWrite`, D-63) to one `CriteriaUpdate`/`CriteriaDelete`: no-join tree direct, joined tree in one correlated `EXISTS` over the root (R-WRT-10); first-execution metamodel checks per factory (D-61): `MQ1608`, metamodel `MQ1605`, `MQ1606`; converters and to-one by `getReference` (R-WRT-14); version increment and `expectVersion` (R-WRT-16); `setExpression` ordering (R-WRT-13). Tests on H2 and PostgreSQL only until M6.4 | AC-WRT-01, AC-WRT-05, AC-WRT-09, AC-WRT-11, AC-WRT-19 |
| M6.3 | Refactor first, no behaviour change: `Keyset.ofKey(PrimaryKey)`, `Keys` helper with the pure clamp (D-63). Then `whereKey(s)` with composite keys, dedup and splitting to the vendor's limits counting the write's own binds (R-WRT-08); `MQ2501` (R-WRT-18); flush before, `CLEAR`/`KEEP` after in a `finally` with `ModelQueryConfig.persistenceContextMode`, second-level cache eviction (R-WRT-15, D-62) | AC-WRT-06, AC-WRT-10, AC-WRT-13 |
| M6.4 | The shared keyset write loop (D-63): `buildKeySelect`, stop on the selected-key count, repeated key throws; `VendorProfile.targetTableInSubquery()` (default `false`; H2/PostgreSQL `true`); key-first path with root predicates re-applied, `lockKeys()` (R-WRT-11); M6.2's tests on MySQL | AC-VND-07, AC-WRT-18 |
| M6.5 | Chunked mode on the M6.4 loop: `chunked(ChunkOptions)`, `ModelQueryConfig.bulkWriteChunkSize`, composite OR-expansion, clamp (R-WRT-17); `commitEachChunk`, `ChunkTransactions` on `ModelQueryConfig` with `checkServes`, `MQ4004` before the flush (R-WRT-19, D-62); `ChunkedWriteException` `MQ2502`, `startAfter`, `inDoubtKeys` as model keys (R-WRT-20) | AC-WRT-12, AC-WRT-14, AC-WRT-15 |
| M6.6 | `model-query-annotations` and processor: `@UpdateModel`, `generateChanges`; generated `QOrderPatch` (returning `Builder<E,K,M>`, D-60), `OrderPatchChanges` (model values in `assignments()`) (fluent and JavaBean setters, `isSet`/`unset`/`assignments`), `changes()`, `update(...)`, `from(...)`, `delete()` (R-GEN-19..22); `MQ1607` | AC-GEN-10, AC-GEN-11, AC-WRT-02, AC-WRT-03 |
| M6.7 | Processor diagnostics `MQ3301`–`MQ3307` with compile-testing cases; the AC-DIAG-05 matrix extended | `processor/32` `MQ33xx` cases |
| M6.8 | `@ValidChanges` and its validator in `model-query-jpa` behind optional `jakarta.validation`; processor emits it only when both resolve (R-WRT-21, R-WRT-22, R-GEN-23) | AC-WRT-17, AC-GEN-12, AC-WRT-16 except the Spring part |
| M6.9 | TCK bulk-write group: AC-WRT-01..19 on every Tier-1 vendor, and write/read parity over every Filters fixture as one statement, key-first and chunked | AC-WRT-07, `delivery/60` bulk-write group green |
| M6.10 | `model-query-spring-data`: `update`/`delete` on the repository via `TransactionTemplate` except `commitEachChunk` (R-SPR-10); starter `ChunkTransactions` per factory with `checkServes`, `MQ4004` (R-SPR-11); the `MQ4006` startup check (D-54) covers the `ChunkTransactions` bean | AC-SPR-09 |
| M6.11 | Starter `modelquery.bulk-write.*` properties, checked at startup like the others (`MQ4006`, D-54); Spring Boot sample PATCH endpoint with `@Valid @RequestBody` field errors; `M6` added to the audit's started scope | AC-WRT-16 Spring part, `delivery/62` M6 sample criterion |

**Exit:** `api/14` covered, TCK bulk-write group green on H2, PostgreSQL and MySQL, AC-VND-07, AC-SPR-09,
AC-GEN-10..12, the `MQ33xx` compile-testing cases, and a PATCH endpoint in the Spring Boot sample.

## 8. M7 — 0.1.0

Spec: `delivery/61` R-REL-02, R-REL-07..R-REL-09, R-REL-12, R-REL-13, AC-REL-04, AC-REL-05; `delivery/62` §1 M7, §3;
`vendor/40` R-VND-09 (the vendor notes page); D-76 (docs site built in CI, not deployed; samples keep their names on
disk). Already there from M0: `release.yml` (`v*` tag → Central), the `release` profile (sources, javadoc, GPG,
`central-publishing-maven-plugin`), the BOM, CI's `release-check` job, `CHANGELOG.md`. Model: no `architect-review`;
M7 changes no public API, `INV-*`, module boundary or `VendorProfile`. Publishing the `v0.1.0` tag is the user's step
after the gate, never a slice's.

| Slice | Contents | Done when |
|---|---|---|
| M7.1 | Reproducible build: `project.build.outputTimestamp` in the parent, set by `versions:set` in `release.yml` alongside the version; every build plugin's version pinned (enforcer `requirePluginVersions`); a script under `.github/scripts/` that builds the `release` profile twice into separate local repos and compares the published artifacts' SHA-256, run by a CI job | AC-REL-05 |
| M7.2 | Release dry run: `samples/spring-boot` added to `excludeArtifacts` next to the other sample; a dry-run path for the `release` profile (`-Dcentral.skipPublishing`, signing with a throwaway key generated in the job) and a check script that every published module has a signed main, `-sources` and `-javadoc` jar, that the BOM lists exactly the published modules, and that no sample or the TCK is published. CI's `release-check` job runs it | AC-REL-04 |
| M7.3 | Docs site source (D-76): MkDocs under `docs/site` with `mkdocs.yml`, a pinned `requirements.txt`, and a strict build in CI. Pages: getting started (no Spring, then Spring Boot), models and QModels, queries and `Filters`, paging and export, grouped queries, bulk writes (`@Incubating`), Spring Data and the starter's properties, vendor notes (R-VND-09: the Tier-1 table and each profile's caveats, the MySQL streaming default from Q-2), diagnostics (pointing at the `MQnnnn` codes). Content comes from `api/*`, `engine/*`, `vendor/*`, `integration/*`, written for users; `docs/spec` itself is not published (R-REL-13) | `mkdocs build --strict` green in CI; every page linked from the nav |
| M7.4 | Samples and README: both samples import the BOM and use only generated QModels; `samples/plain-jpa` shows the define-model, generate, page flow in under 20 lines without Spring; `README` cut to the quick start with links into the site (R-REL-13); `CHANGELOG.md` `0.1.0` section from the Conventional Commits since the start, with D-53's hand entry kept; `M7` added to the audit's started scope | `delivery/62` §1 M7 samples, R-REL-08 changelog, AC audit green with M7 started |

**Exit:** AC-REL-04 and AC-REL-05 pass in CI, the docs site builds strictly in CI, both samples build against the BOM,
and the `CHANGELOG.md` `0.1.0` section is ready, so the user can push the `v0.1.0` tag. Q-1 (artifact prefix) and Q-3
(minimum Hibernate) are raised at the gate: the coordinates and the Hibernate floor become public with this release.

## 9. M8 — Hardening → 0.2.0

Spec: `delivery/62` §1 M8; `delivery/61` R-REL-07, R-REL-10, R-REL-11, AC-REL-06; `vendor/41` AC-PRF-02, AC-PRF-03;
`api/12` R-FLT-09, AC-FLT-08; `engine/21` R-PAG-07; `integration/50` R-SPR-02, D-50; D-59 (bulk writes `@Incubating`
until this review); D-81 (MariaDB after 1.0); D-82. Fetch plans, M8.12–M8.16: `api/15`, D-96 (Q-8), reviewed by `architect-review` before the slices; many-to-many children (D-99), `through` in M8.15b after its own `architect-review`. Query inspection and `model-query-test`, M8.17–M8.18: `api/16`, D-98, its `conditions()` shape reviewed by `architect-review` before M8.17 and settled in D-101. Early-adopter feedback is issues #6 and #7 (#7 closed against
D-37) and a private trial (the starter swap, M8.2; `Date` values on `Timestamp` columns, M8.4–M8.5, D-84). RFCs 0001–0003 stay out of M8: they are additive `@Incubating` work after 1.0. Model: `architect-review` at the
gate (public API shape, paging correctness). M8 ships as 0.2.0, not 1.0.0 (D-90): the API changes stay, nothing is
frozen yet, and D-85–D-89 become the plan for the 1.0 freeze. Tagging `v0.2.0` is the user's step after the gate, never
a slice's.

| Slice | Contents | Done when |
|---|---|---|
| M8.1 | Issue #6: R-FLT-09 keeps `IN … OR IN …` for `maxInListSize()` only; a user statement whose binds exceed `maxBindParameters()` is refused before execution with a new code (in `reference/90` first); only library-built key lists (R-PAG-07 step 2) are split across statements, chunked at the largest power of two within the budget; AC-PRF-02/03 reworded and re-cited to R-FLT-09 and the new rule | reworded AC-PRF-03 green on Tier 1 |
| M8.2 | Starter: the repository factory bean swap (R-SPR-02, D-50) re-registers each swapped definition (copy with `ModelQueryRepositoryFactoryBean`, then remove and register under the same name) instead of calling `setBeanClassName`, so a merged definition or an early `JpaRepositoryFactoryBean` instance cached by an earlier type check is dropped; recorded as D-83 | a context test where a post-processor type-checks the repositories before the swap fails before the fix and passes after, with `findPage` working |
| M8.3 | `MQ1307` names the keyset cursor's binds: a keyset page, an export page or a key-first round that carries a cursor (a page or round after the first, or a write's `startAfter`) and passes the bind limit says how many of its binds the cursor adds and that its own filters must drop that many; no bind reserve (D-82) | a test of each path at the limit asserts the message |
| M8.4 | Ordered converters in `core` (D-84): `OrderedColumnConverter<C, F> extends ColumnConverter<C, F>` (strictly order-preserving both ways, so injective); built-in ordered converters `Instant`↔`Timestamp` and `Date`↔`Timestamp` (the `Date` is the `Timestamp` itself, so no precision is lost); `Agg.min`/`max`/`countDistinct` accept a column whose converter is ordered and convert the result with `toModel`, others keep `MQ1408`; `sum`/`avg` keep `MQ1408`; R-COL-14, R-AGG-04 and the `MQ1408` row updated | a `Timestamp` attribute read, filtered (`eq`, `gt`, `lte`, `between`, with sub-millisecond stored values), sorted, keyset-paged and `min`/`max`/`countDistinct`-aggregated through each built-in, green on Tier 1 |
| M8.5 | Processor picks a built-in converter (D-84): a model field of `Instant` or `Date` over a `Timestamp` attribute, with no `converter` given, generates the column with the built-in instead of `MQ3xxx` type mismatch; `@Aggregate` `min`/`max`/`countDistinct` over an ordered-converter field is accepted; R-PROC-07 and `processor/32` updated | compile-testing cases for both pairs and an aggregate over each; a sample model filters a `Timestamp` column with a `Date` |
| M8.6 | API review: an `architect-review` of every public type, deciding per type frozen at 1.0 or still `@Incubating` (bulk writes per D-59, `jpa.spi`), and every signature to change before the freeze; recorded as `D-n`. Review only, no code | every public type has a recorded decision |
| M8.7 | Apply M8.6: signature changes (marked `!`), `@Incubating` removed from the frozen types, CHANGELOG entries | build and TCK green |
| M8.8 | `japicmp` in the parent: excludes `@Incubating`, `jpa.vendor` and `@EngineFacing` (R-REL-10); skipped while no baseline version is set; a fixture that removes a public method of a frozen type fails the check | AC-REL-06 |
| M8.9 | 1.0.0 prep: `CHANGELOG.md` `1.0.0` section, docs site updated for frozen vs `@Incubating` types, `M8` added to the audit's started scope | AC audit green with M8 started |
| M8.10 | 0.2.0 instead of 1.0.0 (D-90): `@Incubating` put back on every type and member M8.7 unmarked (the API changes of M8.7 stay); D-85–D-89 reworded as the planned 1.0 freeze; D-91 records Q-2 (row-by-row stays the MySQL default), D-78 (Hibernate 6.6+ for 0.2, a Hibernate 7 CI leg before deciding), `or(List)` below two branches (R-FLT-01) and `@Aggregate.converter` (deferred, additive); CHANGELOG section, README, docs site and stability page say 0.2.0; `JapicmpExclusionsTest` still proves a removed method of a non-`@Incubating` type fails | build and TCK green; AC audit green |
| M8.11 | Duplicate alias: a model selecting two `ColumnField`s over the same entity attribute (e.g. an `Instant` and a `Date` view of one `Timestamp`) runs on every path (`list`, `page`, keyset, `count`, `export`, aggregates) instead of failing in Hibernate | a TCK case selecting one attribute twice, read and keyset-paged, green on Tier 1 |
| M8.12 | Fetch plans, core (`api/15`, D-96): `FetchPlan`, `ChildField`, `JoinField`, `Enricher` (`of`, `byKey`), `ChildQuery`; `Builder.fetch` and `ModelQuery.withFetch`; the plan's needed columns joined to the selection, re-rooted under joins, counted as selected (R-FCH-02) and left out of `select()`; `MQ1202` reworded; `MQ1701`–`MQ1704` | unit tests of the R-FCH-02 columns, re-rooting equal to the generated join constants, `withFetch`/`orderedBy`, and each `MQ17xx` |
| M8.12b | One-dependency starter (D-97): `model-query-spring-boot-starter` depends on `spring-boot-starter-data-jpa` (compile, replacing the `provided` `spring-boot-autoconfigure` and `spring-data-jpa`) and on `model-query-hibernate`; `model-query-hibernate`'s provider support stays inert when Hibernate is absent; the Spring Boot sample declares only the starter (plus the processor in `annotationProcessorPaths`, which no dependency can add); getting-started, `spring.md` and README say so, and that `model-query-annotations` is needed only in a module without the starter; D-97 recorded; CHANGELOG entry | the sample builds and its tests pass with only the starter declared; a test that the hibernate module's provider support is not picked without Hibernate on the classpath |
| M8.13 | Processor: `@Child` (`key`/`foreignKey` attribute paths as `String[]`, one path each), generated `ChildField` and `JoinField` for records and setter classes, referring to other QModels lazily; `MQ3401`–`MQ3405`; `processor/30..31` updated | golden files for a record, a class, a mutual `@Child`/back-`@Join` pair and a nested model from another module (D-45); a compile-failure case per code |
| M8.14 | Executor child loading: raw keys carried with mapped rows, key rounds through the R-PAG-07 clamp, dedupe per (parent key, child primary key) (D-99), a `foreignKey` crossing the child's collection (many-to-many), `maxPerParent` round cap, plan run only on returned or passed-on rows (after the probe row and grouped dedupe), `stream` refused; `MQ2601`, `MQ2603`–`MQ2605`; `engine/20..21` back-references | AC-FCH-01–04, -07, -08 green on Tier 1, with a case-insensitive collation case for `MQ2604` and a probe-row case |
| M8.15 | Join plans and enrichers: nested plans applied through `JoinField`, enricher order (nested first), `MQ2602` | AC-FCH-05, -06, -09 green on Tier 1, with a LEFT join that found nothing and two aliased joins to one entity |
| M8.15b | `@Child(through)` (D-99, R-FCH-14), after an `architect-review` of re-rooting `ChildQuery` filters: the annotation attribute, processor checks (`MQ3406`, `through` with `foreignKey` is `MQ3401`), generated `ChildField` carrying the path, and the executor's child query rooted at the parent's entity with the child model re-rooted under the join | AC-FCH-11 green on Tier 1, with a unidirectional `@ManyToMany` and a bidirectional one; golden file and compile-failure case |
| M8.16 | Spring, docs, CHANGELOG: repository pass-through (`findAll`, `findPage` in each `CountMode`, `export`), a user-guide page on fetch plans (unloaded children read as empty, unbounded without `maxPerParent`, one snapshot only in a transaction), sample, `api/11` back-reference | AC-FCH-01 through the repository green on Tier 1; AC-FCH-10 covered by M8.13; `japicmp` report reviewed |
| M8.17 | Query inspection, core (`api/16`, D-98): each `Filters` and `having` operator records a `Condition` through the single point that records its predicate (skipped filters record nothing, R-INS-02); `Condition` with its `Kind` enum and `QueryConditions` (where, having) as final classes, `ModelQuery.conditions()` (`@Incubating`, D-101); `add(String label, …)`, `MQ1301` on a blank label; `QueryConditions.toString()` and the D-95 debug log list conditions with values as `?`; `api/12` and `api/13` back-references | AC-INS-01–04 as unit tests in `core` |
| M8.18 | `model-query-test` module (D-98): depends on `core` and AssertJ only, added to the parent and the BOM; `assertThatQuery` (filters, having, order, selection, the fetch plan's selection) and `FilterMatchers` mirroring each `Filters` operator in its value form, plus `and(...)`; its INV-7 rule added to the TCK's `LayeringRules`; `delivery/61` module list, a user-guide page on testing queries without a database (capturing the query from a mocked executor or repository), the Spring Boot sample's service test, CHANGELOG entry | AC-INS-05, -06 green; the sample's test runs with no datasource |

**Exit:** AC-REL-06 passes in CI (skipped until a 1.0 baseline exists), the API review's signature changes are applied,
and the `0.2.0` CHANGELOG section is ready, so the user can push the `v0.2.0` tag.

## 10. M9 — Adoption → 0.2.0

Spec: D-104–D-109 (Q-4, Q-9, Q-11, Q-12, Q-13 resolved), D-85 (the freeze split, amended by D-106), D-86, D-90;
`vendor/40` §2, `vendor/41` §2, `api/14` R-WRT-11, `engine/21` §2, `api/11`, `integration/50`, `api/16` R-INS-06,
`processor/32` R-DIAG-03, `reference/90`; D-111 (the adoption features, the freeze moved to M10, now M11 per D-116). Each slice writes its rules, `AC-*` rows and `MQ` codes into the owning spec
file first, then builds. Model: `architect-review` required before M9.3 (public API, paging correctness), for M9.1
(`VendorProfile` and `ProviderSupport` surface), before M9.11 (sub-queries and correlation, M9.11a) and before M9.13 (expressions, M9.13a). New vendor profiles (MariaDB, D-81) come
after M9, on the M9.1 SPI. Nothing is frozen in M9 (D-111): every new type is `@Incubating`. Tagging `v0.2.0` is the user's step after the gate, never a slice's.

**Examples for every adoption case (D-111).** Each slice that ships a D-111 item adds that item's recipe to a new
user-guide page, `docs/site/docs/recipes.md` ("Migration recipes", in the nav after "Fetch plans"): the adopter's
case stated in one line, the model or repository code, the query, and the SQL shape it renders. Every code block is
copied from a test that runs (the Spring Boot sample for items 1, 2, 3, 4 and 8; the TCK for the rest), and the recipe
names that test. The nine recipes: (1) a custom `JpaRepositoryFactoryBean` and base class next to `ModelQueryRepository`,
migrating one repository at a time; (2) `in`/`notIn` over a sub-query on an entity the model does not map; (3) an
expression in a filter, an aggregate argument, a group key and a selected column (`coalesce`, `CASE`, arithmetic, a
function call); (4) ordering a page by an expression, offset and keyset; (5) a correlated `exists` reading outer
columns, with `or` across inner and outer; (6) an enricher on a nested `@Join` model; (7) a `@Join` through a
non-key `referencedColumnName` and through `@JoinFormula`, and an ad-hoc `TableField.on(...)` join for the `@Join(on)`
case D-111 declines; (8) a cross-datasource artist-profile enricher keyed by a `(artistId, catalogId)` record, reused
across models, chunked; (9) keyset paging and `primaryKeyFirst` over a String and an `@EmbeddedId` key. A slice is not
done until its recipes are in.

Slices run in table order, not id order: M9.2, M9.5 and M9.6 are decided and independent, so they go first and may
run unattended; M9.1 and M9.3a are attended (their reviews may need the user's decision); M9.3–M9.4 may run
unattended once M9.3a is recorded; M9.9 and M9.10 are decided and may run unattended; M9.11a and M9.13a are attended, and the slices after each may run unattended once its decision is recorded.

| Slice | Contents | Done when |
|---|---|---|
| M9.2 | `ModelQueryException` (D-106): abstract, protected constructors, `code()`; the three exceptions extend it; `reference/90` §1, `diagnostics.md`, CHANGELOG | a test catching each kind as `ModelQueryException` and reading its code |
| M9.5 | Child-query assertions (D-104): `QueryAssert.child(ChildField)` returning an assertion over its conditions, order, selection and `maxPerParent`, reading `childLoads()` inside `model-query-test`; `api/16` R-INS-06 and its `AC-INS` row; `testing.md` example | the new `AC-INS` row green; a missing child names the plan's children |
| M9.6 | Processor round deferral (D-107): a model whose root type is not yet generated is retried in a later round and reported with a new `MQ30xx` in the last; R-DIAG-03 documents the `MQ3015`/`MQ3014` order | compile-testing cases: a root generated by a second processor in the same round, and one never generated |
| M9.1 | SPI split (D-108, D-109): `VendorProfile.streamingFetchSize(int)` replaces `applyStreaming`'s hint, the built-in profiles stop naming `org.hibernate.fetchSize`; `ProviderSupport.<T> Stream<T> resultStream(TypedQuery<T>, int)` and `default Set<String> tablesOf(EntityManagerFactory, Class<?>)`, both implemented in `model-query-hibernate`; the once-per-factory `WARN` when no provider support opens the stream; key-first chosen by intersecting tables for a sub-query over a second entity sharing one of the root's tables; `vendor/40`, `vendor/41` §2, `api/14` R-WRT-11 updated; `vendors.md` drops the 1093 gap | a TCK case on MySQL with two entities on one table runs key-first; the fetch size reaches the statement on PostgreSQL; a unit test of the warning |
| M9.3a | Keyset page design: `architect-review` of D-105 (signatures, the cursor's content and fingerprint, `before` with null rules, grouped and fetch-plan queries, the new `MQ` codes); the outcome recorded as `D-n` and written into `engine/21` §2, `api/11`, `integration/50`, `reference/90` and SPEC.md's paging row. Review only, no code | every open point of D-105 has a recorded decision and the new `AC-PAG` rows exist |
| M9.3 | Keyset page in `core` and `jpa`: `KeysetSpec`, `KeysetSlice`, the cursor encoder and decoder (fingerprint check, typed values through converters), `ModelQueryExecutor.page(query, KeysetSpec)` with `after` and `before`, fetch plans run on the slice | the new `AC-PAG` rows green on Tier 1, ties, null precedences and a tampered cursor among them |
| M9.4 | Keyset page in Spring and docs: `ModelQueryRepository` pass-through; `paging-export.md` gets a "Keyset page" section (a REST endpoint passing the cursor) and its current "Keyset paging" heading renamed to keyset export; the Spring Boot sample uses it; CHANGELOG | the repository case green on Tier 1; `mkdocs build --strict` green |
| M9.9 | Keys and joins (D-111 items 7, 9): TCK entities with a String `@Id`, an `@EmbeddedId`, a `@ManyToOne` through `@JoinColumn(referencedColumnName)` on a non-key column and a Hibernate `@JoinFormula`; `keyset()` page, keyset export and `primaryKeyFirst` over the String and `@EmbeddedId` keys; a generated `@Join` through each association, filtered, sorted and fetched; new `AC-PAG` and `AC-COL` rows; `paging-export.md` and the joins page say what is supported; recipes 7 and 9. A failure is fixed if the rule is clear, otherwise reported | the new rows green on Tier 1 |
| M9.10 | Spring and fetch recipes (D-111 items 1, 6): a context test with a `JpaRepositoryFactoryBean` subclass that extends `ModelQueryRepositoryFactoryBean` and a custom `repositoryBaseClass`, holding one repository that extends `ModelQueryRepository` and one that does not; `spring.md` says how to migrate one repository at a time this way; `fetch-plans.md` gets a recipe for an enricher on a nested join model (R-FCH-08); recipes 1 (today's subclass route) and 6, and 8 as it works today (an unchunked `byKey` with a record key) | the context test green; `mkdocs build --strict` green |
| M9.11a | Sub-query design: `architect-review` of D-111 items 1, 2, 5 and 8: a public sub-query type (root, one selected column, filters, correlation to the outer query), `in`/`notIn`/`exists`/`notExists` over it, the outer root in the `exists` lambda and `or` across inner and outer, conditions recorded for inspection (`api/16`) and mirrored in `model-query-test`, the starter adding the fragment to any `JpaRepositoryFactoryBean` subclass (amending R-SPR-02/D-50), the D-111 item 8 enrichers (several keys per row routed to role fields with one deduplicated lookup, chunking, a lookup split by a key part, the null-key skip, values shared across enrichers of one fetch including a child's, request-time parameters; for each: build, or document a workaround and defer), with the adopter's checks as `AC-FCH` rows (one lookup per user type per chunk, a user shared across roles or rows fetched once, a null approver never looked up, the key columns auto-selected); new `MQ` codes; recorded as `D-n` and written into `api/12`, `api/15`, `api/16`, `integration/50`, `reference/90`. Review only, no code | every point has a recorded decision and the new `AC-*` rows exist |
| M9.11 | Sub-queries in `core` and `jpa`: the M9.11a type and filter operators, correlation, the outer root in `exists`, inspection and `model-query-test` mirrors; recipes 2 and 5 | the new `AC-FLT` rows green on Tier 1 |
| M9.12 | Spring and enrichers per M9.11a: the starter's fragment registration for factory bean subclasses, the item 8 enrichers, repository and docs; recipe 1 updated and recipe 8 rewritten as the four-party delivery, on the final API | the new `AC-SPR` and `AC-FCH` rows green on Tier 1 |
| M9.13a | Expression design: `architect-review` of D-111 items 3 and 4, reversing D-27: one expression type (columns, literals, `coalesce`, `CASE`, arithmetic, `concat`, a named function call with a result type), where it plugs in (aggregate argument, group key, filter operand, selected column, order key), its place in the sealed `SelectField`, how `keyset()` and `primaryKeyFirst` treat an expression order (supported or a new `MQ` code), vendor rendering, the processor's annotation surface, inspection; recorded as `D-n` and written into `api/10..13`, `engine/21`, `processor/30`, `reference/90`. Review only, no code | every point has a recorded decision and the new `AC-*` rows exist |
| M9.13 | Expressions in `core` and `jpa`, part 1: the expression type, as a filter operand and an aggregate argument; the `byte[]` keyset cursor value bound (AC-PAG-28); recipe 3 for filters and aggregates | `AC-COL-18`, `AC-COL-19`, `AC-FLT-17` to `AC-FLT-19`, `AC-AGG-14`, `AC-INS-09` and `AC-PAG-28` green on Tier 1 |
| M9.14 | Expressions, part 2: selected columns, group keys and order keys, with the M9.13a paging rule on every paging path; recipe 3 completed, recipe 4 | `AC-COL-20`, `AC-QRY-15`, `AC-AGG-15`, `AC-PAG-26`, `AC-PAG-27` and `AC-FCH-18` green on Tier 1 |
| M9.15 | Processor: the M9.13a annotations for computed fields, expression aggregates and grouping by a computed field; diagnostics | `AC-PROC-13`, `AC-PROC-14` and `AC-DIAG-08`: compile-testing cases for each annotation and each new code |
| M9.16 | Adoption docs and sample: a user-guide page on sub-queries and expressions, the Spring Boot sample covering recipes 1, 2, 3, 4 and 8 end to end (an endpoint each, tested over HTTP), `recipes.md` checked against the nine cases with every code block matching its named test, CHANGELOG entries for M9.9–M9.15 | `mkdocs build --strict` green; the sample's tests pass; all nine recipes present |
| M9.17 | 0.2.0 release prep: `[Unreleased]` folded into the `0.2.0` CHANGELOG section, README, docs site and stability page say 0.2.0, `M9` added to the audit's started scope | AC audit green with M9 started |

**Exit:** the M9 rows' criteria green on Tier 1, nothing frozen, and the `0.2.0` CHANGELOG section ready, so the user
can push the `v0.2.0` tag.

## 11. M10 — Inserts → 0.3.0

Spec: RFC 0004 (accepted, `rfc/0004-bulk-inserts.md`), D-116 (its §9; amends D-14, D-85, P-5), `api/14` (retitled
"Writes", new §10 R-WRT-24…R-WRT-40, `AC-WRT-21`…; R-WRT-15, -18, -19, -20 extended), `processor/30` R-PROC-23,
R-PROC-24, `processor/31` §7, `processor/32` (`MQ35xx`), `vendor/40` R-VND-14, `integration/50` R-SPR-10 and
AC-SPR-09, `reference/90` (`MQ18xx`, `MQ4009`), `reference/92`. Each slice writes its rules, `AC-*` rows and `MQ` codes
into the owning spec file first, then builds. Model: `architect-review` at M10.2a (key typing, RFC 0004 "Resolved" 1;
the `ModelInsert`/`ValuesInsert`/`ModelPersist` generics and stages; the `InsertSupport` and `VendorProfile` surface),
before any public type is written. Nothing is frozen: every new public type and method is `@Incubating` and D-85
exempts it from the 1.0 freeze (D-116). The D-111 adopter migrates onto 0.3.0, not 0.2.0, before M11. Tagging
`v0.3.0` is the user's step after the gate, never a slice's.

M10.1 and M10.2a are attended (their results may need the user's decision); M10.2 onwards may run unattended once
M10.2a's `D-n` is recorded.

| Slice | Contents | Done when |
|---|---|---|
| M10.1 | Vendor spike (RFC 0004 "Resolved" 3): the generator × vendor × conflict matrix on every Tier 1 vendor, as TCK probes on Hibernate 6.6 and 7.x: `IDENTITY`, assigned, pooled sequence, table, UUID; pre-generated ids in insert-values; the temporary-table plan for insert-select with pooled and table generators; `@MapsId`; multi-row `VALUES` on Oracle before and after 23; the update count and the conflict rendering per vendor; `persist` on bytecode-enhanced entities written by field. Results fix R-WRT-26, R-WRT-29, R-WRT-35 and the `MQ1805` allowlist, recorded in D-116; probes that pin vendor behaviour stay as TCK cases | every matrix cell has a recorded result; D-116 final |
| M10.2a | Insert API design: `architect-review` of key typing (`Class<K>` checked at run time or a processor-generated key type), the `ModelInsert`/`ValuesInsert`/`ModelPersist` generics and D-60 stages (`map`/`set`, `where`/`all()`, `onConflict` → `doNothing`/`doUpdate` → `keepVersion`/`anyUniqueKey`, options), `InsertSupport` (INV-7) and the two `VendorProfile` methods (INV-6), against the M10.1 results; recorded as D-117. Review only, no code | every point has a recorded decision |
| M10.2 | Spec and `core` types: `api/14` §10, INV-1/INV-9/P-5 wording, D-116, `MQ18xx` in `reference/90`; `ModelInsert`, `ValuesInsert`, `ModelPersist` and their staged builders over `ColumnField`, with the `build()` checks (`MQ1601`, `MQ1801` set twice / converter mismatch / `lockKeys` / keys with `commitEachChunk`, `MQ1803`), the shallow row copy (INV-9); `ChunkedWriteException` `nextRowIndex()` and in-doubt range | `core` unit tests for every `build()` check green; ArchUnit green |
| M10.3 | Processor: `@InsertModel` (R-PROC-23), one model annotation per type (R-PROC-24), generated `Q<Model>` with `INSERT_COLUMNS` and the `@Incubating` `insert`, `insertFrom`, `persist` builders (`processor/31` §7), `MQ3501`–`MQ3504` | compile-testing cases for the generated shape and each new code green |
| M10.4 | Provider SPI and executor: `ProviderSupport#inserts()`/`InsertSupport` (R-VND-14) implemented by `HibernateProviderSupport` (generator kind, `n` pre-generated keys), `VendorProfile.maxValuesRows()` and `conflictTargetHonoured()` with the built-in overrides, the three `ModelQueryExecutor` methods, first-execution checks (D-61: `MQ1801` attribute types, `MQ1802`, `MQ1805`, `MQ1807`), `MQ4009` before the flush on a provider without the SPI | `AC-WRT` rows for `MQ1802`, `MQ1805`, `MQ1807`, `MQ4009` green on Tier 1 |
| M10.5 | Insert-select: the source select on the read path's `JoinContext`, unchunked and `chunked` key-first over distinct source ids (R-WRT-28), `MQ1806` on overlap, R-WRT-38 context handling, `ChunkedWriteException` with source keys | insert-select `AC-WRT` rows (rows = `list`, joined and to-many sources, chunked once each, `MQ1806`, `CLEAR`/`KEEP`) green on Tier 1 |
| M10.6 | Insert-values: rows per statement from the bind limit (D-80 counting), `maxValuesRows()` and the `chunked` cap, converters and to-one `getReference`, pre-generated keys, `insertReturningKeys` (R-WRT-33), `commitEachChunk` with `nextRowIndex()` | insert-values and keys `AC-WRT` rows green on Tier 1; SQL snapshots per vendor with the version seed |
| M10.7 | Conflict clauses: `onConflict` stages, `doNothing`, `doUpdate` with `setFromRow`/`set`/`setNull`/`where`/`keepVersion`, the mapping unique-key check and R-WRT-13 (`MQ1804`), `conflictTargetHonoured()`/`anyUniqueKey()` (R-WRT-36), duplicate keys (`MQ1808`), on insert-values only (D-116); `doNothing` `MQ1804` where `doNothingRendered()` is false (H2 on Hibernate 6.6); counts pinned per vendor | conflict `AC-WRT` rows green on Tier 1, MySQL `MQ1804` included |
| M10.8 | `persist` (R-WRT-39, R-WRT-40): instantiate, set through the metamodel member, `persist`, `flush`, `getIdentifier`, `detach`; `MQ2501` without a transaction; `MQ1805` for a constructor-only embeddable | `persist` `AC-WRT` rows green on Hibernate and on a second provider if the TCK has one |
| M10.9 | Spring: `ModelQueryRepository.insert`, `insertReturningKeys`, `persist` (R-SPR-10, AC-SPR-09); the Spring Boot sample gains a `POST` endpoint over `persist` and an import endpoint over insert-values with `doNothing`, tested over HTTP | AC-SPR-09 for the three methods green; the sample's tests pass |
| M10.10 | Docs and 0.3.0 release prep: a user-guide page "Inserts" (every code block copied from a test that runs, the test named), the stability page listing the D-116 incubating types, `japicmp` exclusions for the executor and repository methods added to the interface, `[Unreleased]` folded into the `0.3.0` CHANGELOG section, README, docs site and stability page say 0.3.0, `M10` added to the audit's started scope | `mkdocs build --strict` green; `JapicmpExclusionsTest` green; AC audit green with M10 started |

**Exit:** the M10 rows' criteria green on Tier 1, nothing frozen, and the `0.3.0` CHANGELOG section ready, so the user
can push the `v0.3.0` tag.

## 12. M11 — Entity writes → 0.4.0

Spec: RFC 0005 (accepted, `rfc/0005-entity-writes.md`), D-118 (its §6; amends D-14, D-85, D-116, P-5), `api/14`
(new §11 R-WRT-41…R-WRT-49, `AC-WRT-34`…`AC-WRT-39`; R-WRT-01, -15, -16, -17, -39 extended), INV-1 and P-5 wording,
`integration/50` R-SPR-10 and AC-SPR-09, `reference/90` (`MQ1610`…`MQ1612`, `MQ1809`), `reference/92`. Each slice
writes its rules, `AC-*` rows and `MQ` codes into the owning spec file first, then builds. Model: `architect-review` at
M11.1 (RFC 0005 "Unresolved" 1 and 2; the `persist` overload generics; the `WriteAssignment` surface), before any
public type is written. Nothing is frozen: every new public type and method is `@Incubating` and D-85 exempts it from
the 1.0 freeze (D-118). Tagging `v0.4.0` is the user's step after the gate, never a slice's.

M11.1 is attended (its result may need the user's decision); M11.2 onwards may run unattended once M11.1's decisions
are recorded in D-118.

| Slice | Contents | Done when |
|---|---|---|
| M11.1 | Entity-write API design: `architect-review` of `throughEntities()` placement (options stage checked at `build()` with `MQ1610`, or its own stage so `setExpression`, `keepVersion` and `expectVersion` don't compile after it), `WriteAssignment` paths (a string checked at first execution or a typed field), `WriteAssignment`/`WriteKind` and `ModelQueryConfig.writeAssignments` shape, and the `persist` overload returning a model on executor and repository; recorded in D-118 and folded into RFC 0005. Review only, no code. Decided: options stage with `MQ1610` at `build()`; a string path plus `Class<A>` checked on the first write per root per factory; `WriteAssignment`/`WriteKind` in `jpa`; `<R> R persist(ModelPersist<E, ?, ?>, ModelQuery<E, ?, R>)` (a `SelectSet` carries neither root nor mapper) | every point has a recorded decision |
| M11.2 | Spec and API types: `api/14` §11 and the R-WRT-01/-15/-16/-17/-39 extensions, INV-1/P-5 wording, D-118 (and the D-14, D-85, D-116, P-5 amendment notes), `MQ1610`–`MQ1612` and `MQ1809` in `reference/90`; `throughEntities()` and `@EngineFacing entityMode()` on `ModelUpdate` and `ModelDelete` (options and `Resumable` stages) in `core` with the `MQ1610` checks whatever the call order (AC-WRT-37); `WriteAssignment`, `WriteKind` and `ModelQueryConfig.writeAssignments` in `jpa`; the `<R> R persist(ModelPersist<E, ?, ?>, ModelQuery<E, ?, R>)` overload on `ModelQueryExecutor` | `core` unit tests for AC-WRT-37 and `jpa` unit tests for the `WriteAssignment` construction checks green; ArchUnit green |
| M11.3 | Entity-mode update (R-WRT-41, -42, -44, -45, -46, -47): always chunked, the R-WRT-17 key select, one `IN` load per chunk, assignments and change sets through the metamodel member after the converter, to-one `getReference`, flush, `CLEAR` per chunk or `KEEP`, count = rows matched, `OptimisticLockException` as a failed chunk in `ChunkedWriteException`, `commitEachChunk`, `MQ2501` | AC-WRT-34 and AC-WRT-36 green on Tier 1 |
| M11.4 | Entity-mode delete (R-WRT-42, -43): `remove` per loaded entity, cascades `REMOVE` and `orphanRemoval`, `@SQLDelete`, no R-WRT-15 eviction, Javadoc on rows removed beyond the count | AC-WRT-35 green on Tier 1 |
| M11.5 | `persist` returning a model (R-WRT-48): build the `ModelQuery`'s model from the managed entity after the flush and before the detach through the metamodel members and converters (root attributes, embeddable paths, to-one ids without initializing), the read path's mapper, `afterMap` and finisher, `MQ1809` on first execution per factory before any statement for a query clause other than the selection or an unfillable column | AC-WRT-38 green on Hibernate and on a second provider if the TCK has one |
| M11.6 | Write assignments (R-WRT-49): first-execution checks (`MQ1611`, `MQ1612`), the supplier called once per execution, applied per the RFC table to bulk update (chunked and entity mode), insert-values, insert-select, `doUpdate` and `persist`, skipped where the definition sets the attribute, set on the entity before the flush under `persist` and entity mode | AC-WRT-39 green on Tier 1; SQL snapshots per vendor for an update and an insert with an assignment |
| M11.7 | Spring: `ModelQueryRepository.persist(persist, returning)` with its fragment delegate (R-SPR-10, AC-SPR-09), the starter hands every `WriteAssignment` bean to the config per datasource; the Spring Boot sample's `POST` endpoint returns the persisted model and an updated-at column moves to a `WriteAssignment` | AC-SPR-09 for the overload green; a starter test for the beans green; the sample's tests pass |
| M11.8 | Docs and 0.4.0 release prep: "Bulk writes" gains entity mode and write assignments, "Inserts" gains `persist` returning a model (every code block copied from a test that runs, the test named), the stability page lists the D-118 incubating types, `japicmp` exclusions for the overload added to the interfaces, `[Unreleased]` folded into the `0.4.0` CHANGELOG section, README, docs site and stability page say 0.4.0, `M11` added to the audit's started scope | `mkdocs build --strict` green; `JapicmpExclusionsTest` green; AC audit green with M11 started |

**Exit:** the M11 rows' criteria green on Tier 1, nothing frozen, and the `0.4.0` CHANGELOG section ready, so the user
can push the `v0.4.0` tag.

## 13. M12 — Selected fields → 0.5.0

Spec: D-120 (amends D-85 and D-118), `api/10` (new R-COL-21 `contains` and value equality, R-COL-22 `selectedIn`,
`AC-COL` rows), `api/11` R-QRY-05, `processor/30` (annotation table, new R-PROC-25, `AC-PROC` rows), `processor/31`
(new R-GEN-29…R-GEN-31, `AC-GEN` rows), `processor/32` and `reference/90` (`MQ3020`, `MQ3021`, `MQ3302` and `MQ3502`
extended), `delivery/61` (`@Incubating` note). Each slice writes its rules, `AC-*` rows and `MQ` codes into the owning
spec file first, then builds. Model: the design was reviewed by `architect-review` before D-120; none at a slice.
Nothing new is frozen: `@Selected`, `contains` and `selectedIn` are `@Incubating` (D-120). Tagging `v0.5.0` is the
user's step after the gate, never a slice's.

| Slice | Contents | Done when |
|---|---|---|
| M12.1 | Core: `SelectSet.contains(SelectField<M, ?>)` (exact, no converter look-through), `selectedIn(Row)` (subset in set order, `this` when all selected, single-entry memo on a `long[]` mask in a `volatile` immutable holder), set-semantics `equals`/`hashCode` and a `toString` like `[OrderView.id, OrderView.status]`; R-COL-21/22 | `core` unit tests green: a scoped `RowSelection`, more than 64 fields, concurrent different selections, equality ignoring order |
| M12.2 | Processor and annotation: `@Selected` (`FIELD`, `RECORD_COMPONENT`, no members, `@Incubating`); the reader marks it `column=false` and checks the type by qualified name; `MQ3020`, `MQ3021`, `MQ3302` and `MQ3502` extended; the generated private set of every field the mapper reads, declared after all constants and referenced qualified; a record component gets `Q<M>.selected.selectedIn(row)`, a class setter is always called; R-PROC-25, R-GEN-29, R-GEN-30 | compile-testing for every new diagnostic and for record, class and nested emission green |
| M12.3 | Integration and docs: `jpa` tests for a partial select, an engine-added key and a presence key equal to the generated joined constant, a nested LEFT-join miss, a grouped query, keyset export ordered by a filter-only column, fetch-plan `with` keeping the set, and `persist` returning; user guide section (selected vs `NULL`, `@JsonIgnore`, a record `finisher` carries the set over; R-GEN-31), R-QRY-05 names `@Selected`; stability page lists the D-120 incubating members; `[Unreleased]` folded into the `0.5.0` CHANGELOG section, README, docs site and stability page say 0.5.0, `M12` added to the audit's started scope | AC rows green on Tier 1; `mkdocs build --strict` green; `JapicmpExclusionsTest` green; AC audit green with M12 started |

**Exit:** the M12 rows' criteria green on Tier 1, nothing new frozen, and the `0.5.0` CHANGELOG section ready, so the
user can push the `v0.5.0` tag.

## 14. M13 — Field index → 0.6.0

Spec: RFC 0006 (rev 2) and D-121, `api/10` (new R-COL-23 `resolve`, R-COL-24 `only`, `AC-COL` rows), `processor/31`
(new R-GEN-32 `fields()`, R-GEN-33 what the index holds, AC-GEN-21…AC-GEN-24), `reference/90` (`MQ1105`),
`delivery/61` (`@Incubating` note). Each build slice writes its rules, `AC-*` rows and `MQ` code into the owning spec
file first, then builds. Model: `architect-review` at M13.1 (public API shape and the generated-code contract); none
at a build slice. Nothing new is frozen: `FieldIndex` and `fields()` are `@Incubating`. Tagging `v0.6.0` is the user's
step after the gate, never a slice's.

| Slice | Contents | Done when |
|---|---|---|
| M13.1 | Design review: `architect-review` of RFC 0006 rev 2; decisions folded into the RFC (rev 3, accepted) and recorded as D-121. Review only, no code | done: RFC 0006 accepted; D-121 in `reference/92` |
| M13.2 | Core: `FieldIndex<M>` and its public `@Incubating` builder (`select`, `filterOnly`, `set`, `joinSet`, `child`; varargs `final` `@SafeVarargs`), keys derived by kind (R-GEN-33 table) through one helper shared with `orderedBy`'s tier 1 (property path, else attribute path), `AggregateField.named` outside `equals` and matched first by the sort's aggregate tier, the duplicate-key rule (equal field kept once, different field `IllegalStateException`), `select`, `filter`, `set`, `child`, `resolve` (R-COL-23: kinds in order, input order, sets expanded in place, distinct children and unknowns, `Resolution` copies), `only` (R-COL-24: narrows sets, `MQ1105` on an unknown name or an emptied set), `names()`, `filterNames()`; R-COL-23/24, `MQ1105` | done: `FieldIndex`, `AggregateField.named`, `MQ1105`; AC-COL-23..26 green in `core` |
| M13.3 | Processor: `fields()` and its lazy holder on every `@QueryModel` (not on update or insert models), constants passed by kind in declaration order, join sets by their `TableField`, nested `@Join` columns, `@Child`, `@FilterColumn`, `@Computed`, `@Aggregate` with `.named(field)`; a shadowed filter-only column left out with warning `MQ3022`; R-GEN-32/33 | done: generated `fields()`, `.named(field)` on every `@Aggregate`, `MQ3022`; AC-GEN-21, AC-GEN-22, AC-GEN-24, AC-GEN-25 and AC-DIAG-11 green in `processor`; AC-GEN-23 green in `tck` (the generated models live there, not in `jpa`) |
| M13.4 | Integration and docs: a `jpa` test resolving `?fields=` names into a query whose joins follow the selection, with `@Selected` leaving unselected fields out; user-guide recipe "Client-chosen fields" (whitelist with `only`, `resolve`, a response writer, the `eqValue` capture helper, children matched by identity, aliases kept in the app); stability page lists `FieldIndex` and `fields()` as incubating; `[Unreleased]` folded into the `0.6.0` CHANGELOG section (noting that `MQ3022` now warns on a 0.5 model with two filter columns on one path, aliased joins included), README, docs site and stability page say 0.6.0, `M13` added to the audit's started scope | done: AC-COL-27 green in `tck` (`tck/sel/ClientChosenFieldsTest`: the generated models live there, not in `jpa`); recipe "Client-chosen fields", stability page, `0.6.0` CHANGELOG section and version, `M13` in the audit's started scope |

**Exit:** the M13 rows' criteria green on Tier 1, nothing new frozen, and the `0.6.0` CHANGELOG section ready, so the
user can push the `v0.6.0` tag.

## 15. M14 — Fewer models → 0.7.0

Spec: RFC 0007 and D-123, D-122 (already on `main`, ships in this release), `engine/20` (new R-EXE-12, `AC-EXE`
rows), `api/11` R-QRY-03 (the new `MQ2203` triggers), `processor/30` (annotation table, new R-PROC-26, `AC-PROC`
row), `processor/31` (new R-GEN-34, `AC-GEN` rows), `processor/32` and `reference/90` (new `MQ2003` and `MQ3505`,
`MQ2203`, `MQ3501`, `MQ3504` and `MQ3015` extended), `integration/50` (new R-SPR-15, AC-SPR-18), `delivery/61`
R-REL-07 (abstract methods on the `@Incubating` interfaces). Each build slice writes its rules, `AC-*` rows and `MQ`
codes into the owning spec file first, then builds; new rows continue from AC-EXE-11, AC-PROC-19, AC-GEN-26 and
AC-DIAG-12. Model: the design was reviewed by `architect-review` before D-123; none at a slice. Nothing new is
frozen: `generateInserts`, its generated members and the six single-row methods are `@Incubating`. Tagging `v0.7.0`
is the user's step after the gate, never a slice's.

| Slice | Contents | Done when |
|---|---|---|
| M14.1 | Engine: `one(q)`, `first(q)` and `one(q, key)` abstract and `@Incubating` on `ModelQueryExecutor`, built in `DefaultModelQueryExecutor` on `list`'s statement. `one`: limit 2, `MQ2003` on a second row before the fetch plan runs, the message naming a predicate-only to-many join and pointing at `Filters.exists`. `first`: limit 1, `orderBy` then the key (group keys for a grouped query) where the `orderBy` doesn't cover it, implicit columns `nullsLast` explicitly; neither is `MQ2203`. `one(q, key)`: key converted as `whereKey`, ANDed with `q`'s filter; `null` key or component, or a wrong component count, `IllegalArgumentException`; keyless or grouped `MQ2203`. Fetch plans and customizers as `list`; any other `ModelQueryExecutor` implementor in the repo (test doubles) gains the three methods; R-EXE-12, R-QRY-03, `MQ2003`, `MQ2203`, R-REL-07 | `jpa` unit tests and the TCK single-row group green on Tier 1: an enricher never sees the extra row, `first` on a nullable non-id `@PrimaryKey` gives the same row on every vendor, grouped `first` by group keys, contradictory filters give empty; `JapicmpExclusionsTest` green |
| M14.2 | Processor: `@QueryModel.generateInserts` (default `false`); on `true` the query model gets `INSERT_COLUMNS`, `insert`, `insertFrom` and `persist` as an `@InsertModel` does (R-GEN-28), each `@Incubating`, over root columns only, leaving out the R-PROC-26 list without a diagnostic and naming each left-out field and why in the `INSERT_COLUMNS` Javadoc; `addKey` and the `insert`/`persist` key type follow the root's id, a non-id `@PrimaryKey` written with `add`; `MQ3505` (grouped, or no writable root column), `MQ3501` only when the model's `@PrimaryKey` fields don't cover an assigned id, `MQ3504` as on an insert model, `INSERT_COLUMNS` reserved under `MQ3015`; `generateChanges` combines; R-PROC-26, R-GEN-34 | compile-testing green for every new and extended diagnostic, the left-out list, a composite id and a non-id `@PrimaryKey`; a TCK case inserting, insert-selecting and persisting through a `generateInserts` query model green on Tier 1 (the generated models live in `tck`) |
| M14.2b | Processor (D-124): `generateChanges` on a query model leaves a to-one column out, whole-entity or converted, sharing `InsertedColumns`' to-one rule, and the change set's Javadoc names it with the reason; `@UpdateModel` unchanged; engine: a whole-entity to-one column reads through a LEFT join of the association, not `root.get`'s inner join; R-PROC-19, R-GEN-19, R-GEN-21, AC-PROC-20, AC-GEN-28 | compile-testing green for AC-PROC-20; TCK AC-GEN-28 green on Tier 1 (`update(Changes.from(view, columns))` over the root non-key columns of a model with a to-one column, and a `NULL`-foreign-key row read through a whole-entity column with `null`); existing change-set golden files unchanged or updated with the reason |
| M14.3 | Spring: `findOne`, `findFirst` and `findByKey` on `ModelQueryRepository`, abstract and `@Incubating`, delegate-only (R-SPR-01); R-SPR-15, AC-SPR-18 (a repository extending `JpaRepository`, `JpaSpecificationExecutor`, `QueryByExampleExecutor` and `ModelQueryRepository` routes each `findOne` to the right one), AC-SPR-09 for the three methods | `spring` tests green, AC-SPR-18 and AC-SPR-09 for the new methods |
| M14.4 | Docs and release: user-guide sections "One model for reading and creating" (`generateInserts`, the left-out list, `MQ3503` points here, a public create endpoint keeps its own `@InsertModel`, foreign keys need an `@InsertModel`, `one(q, persist(...))` doesn't compile for a composite key) and "Reading one row" (`one`, `first`'s tie-breaker, `one(q, key)`, `MQ2003` and `Filters.exists`); stability page lists the D-123 incubating members; `[Unreleased]` folded into the `0.7.0` CHANGELOG section with D-122's fix and the note that a class implementing `ModelQueryExecutor` must add the three methods (`AbstractMethodError` if compiled before 0.7.0); README, docs site and stability page say 0.7.0; `M14` added to the audit's started scope | AC rows green on Tier 1; `mkdocs build --strict` green; `JapicmpExclusionsTest` green; AC audit green with M14 started |

**Exit:** the M14 rows' criteria green on Tier 1, nothing new frozen, and the `0.7.0` CHANGELOG section ready, so the
user can push the `v0.7.0` tag.

## 16. M15 — Insert columns and many keys → 0.8.0

Spec: RFC 0008, D-125 and D-126, `processor/30` (R-PROC-26 extended, new R-PROC-27, `AC-PROC` rows), `processor/31`
R-GEN-34 (the `INSERT_COLUMNS` Javadoc reasons), `processor/32` (new `MQ3506`, `MQ3501` and `MQ3021` extended),
`api/14` (AC-WRT-40), `engine/20` (new R-EXE-13, R-EXE-05 and R-EXE-12 amended, `AC-EXE` rows), `api/11` R-QRY-03
and R-QRY-10, `api/12` R-FLT-09, `api/15` R-FCH-05, `reference/90` (new `MQ2005`, `MQ2003` and `MQ2203` extended),
`integration/50` (R-SPR-15, AC-SPR-19), `delivery/61` (the behaviour changes). Each build slice writes its rules,
`AC-*` rows and `MQ` codes into the owning spec file first, then builds; new rows are the ids RFC 0008 §New ids
names (AC-PROC-21/22, AC-GEN-29, AC-DIAG-13, AC-WRT-40, AC-EXE-14/15, AC-SPR-19). Model: the design was reviewed by
`architect-review` before D-125 and D-126; none at a slice. Nothing new is frozen: `@ExcludeFromInserts`, `byKeys`
and `findAllByKeys` are `@Incubating`. Tagging `v0.8.0` is the user's step after the gate, never a slice's.

| Slice | Contents | Done when |
|---|---|---|
| M15.1 | Processor (D-125): R-PROC-26 also leaves out a non-id root column whose attribute carries `org.hibernate.annotations.Generated` with `writable = false`, an empty `sql` and `INSERT` among its events (`value` when present and not `INSERT`, Hibernate 6, else `event`), read by full name with `getElementValuesWithDefaults`, an unresolved type left written, every timestamp annotation written; `@ExcludeFromInserts` in `model-query-annotations` (`@Incubating`, field and record-component target, `CLASS` retention, no elements), honoured by `INSERT_COLUMNS`, `insert`, `insertFrom` and `persist` while the query members keep the field; the `INSERT_COLUMNS` Javadoc names each left-out field and its reason; `MQ3506` (no `generateInserts`, an `@UpdateModel` or `@InsertModel`, a field R-PROC-26 already leaves out), `MQ3021` on a `@Selected` field, only `MQ3505` on a grouped model or when every column is excluded, `MQ3501`'s excluded-assigned-id message; R-PROC-26, R-PROC-27, R-GEN-34 | compile-testing green for AC-PROC-21, AC-PROC-22 (each `@Generated` shape of Hibernate 6.6 and 7.x, written and left out), AC-GEN-29 and AC-DIAG-13; TCK on Tier 1: AC-WRT-40 (`insert(rows).set(CREATED_AT, now)`) and an excluded `DEFAULT` column through `insert` (default read back) and `persist` (constructor's value); existing golden files unchanged or updated with the reason |
| M15.2 | Engine (D-126): `byKeys(q, keys)` abstract and `@Incubating` on `ModelQueryExecutor`, built in `DefaultModelQueryExecutor`: checks `NullPointerException`, `MQ2203`, key conversion as `whereKey`, then the empty-keys shortcut (no SQL); chunks as R-PAG-07 step 2 without `primaryKeyFirstBatchSize` (R-FLT-09's third key list), each statement in `Phase.MODEL`, no `ORDER BY`; every chunk read and checked (`MQ2003` on a key matching two rows, `MQ2005` on a row matching no requested value) before mapping; rows matched back by converted attribute value, an unmodifiable `Map<K, M>` in first-occurrence key order, keys converting to one value sharing one model with `afterMap` once, the fetch plan run once; an `orderBy` ignored with one `WARNING` per `ModelQuery`, which `count`, `one(q)` and `one(q, key)` now log too when called directly (not `page`'s count, not `first`), both `one` statements rendering no `ORDER BY`; test-double executors gain the method; R-EXE-13, R-EXE-05, R-EXE-12, R-QRY-03, R-QRY-10, R-FLT-09, R-FCH-05, `MQ2003`, `MQ2005`, `MQ2203`, R-REL-07 | `jpa` unit tests and the TCK group green on Tier 1 for AC-EXE-14 (incl. `MQ2005` on a case-insensitive string key on MySQL and SQL Server, and a configured `primaryKeyFirstBatchSize` not changing the chunks) and AC-EXE-15; `JapicmpExclusionsTest` green |
| M15.3 | Spring: `findAllByKeys(q, keys)` on `ModelQueryRepository`, abstract and `@Incubating`, delegate-only (R-SPR-01); R-SPR-15, AC-SPR-19, AC-SPR-09 for the new method | `spring` tests green, AC-SPR-19 and AC-SPR-09 for `findAllByKeys` |
| M15.4 | Docs and release: `models.md` §One model for reading and creating gains the `@Generated` left-out rule, `@ExcludeFromInserts`, the server-time recipe (`insert(rows).set(CREATED_AT, now)`) and `persist`'s constructor value; `queries.md` "Reading many keys" (`byKeys`, key order, missing keys absent, `MQ2005`, the ignored `orderBy` and its `WARNING`); `spring.md` `findAllByKeys` and a user-side `PersistenceExceptionTranslator` on `code()` for `MQ2003`; stability page lists the D-125/D-126 incubating members; `delivery/61` and `[Unreleased]` folded into the `0.8.0` CHANGELOG section naming the behaviour changes (a 0.7.0 model stops writing a non-writable `@Generated` column, a value set on it under `insert` dropped; a `GENERATED ALWAYS AS` column now works; `count` and `one` warn on an `orderBy` and the `one` statements lose their `ORDER BY`); README, docs site and stability page say 0.8.0; `M15` added to the audit's started scope | AC rows green on Tier 1; `mkdocs build --strict` green; `JapicmpExclusionsTest` green; AC audit green with M15 started |

**Exit:** the M15 rows' criteria green on Tier 1, nothing new frozen, and the `0.8.0` CHANGELOG section ready, so the
user can push the `v0.8.0` tag.

## 17. M17 — Docs for what already works

Spec: `docs/plan/adopter-gaps.md` §1 and §3 (M17), `api/10` (new `AC-COL` rows from AC-COL-29), `api/13` (new
`AC-AGG` rows from AC-AGG-16), `api/14` (new `AC-WRT` rows from AC-WRT-41), CC-DOC-01 (every runnable snippet gets the
Plain JPA and Spring tabs). Runs before the freeze, M34 (D-193), then M35 (D-197), then M36 (D-204), then M37 (D-213), then M38 (D-222), then M39 (D-231), then M40 (D-250), then M41 (D-272), then M42 (D-278), then M43 (D-284), then M44 (D-291), then to M45 (D-297), then to M46 (D-313), then to M47 (D-323), then to M48 (D-334), then to M49 (D-345), which stays last. No API change; ships in 0.9.0 with M18–M22 (the
docs site still publishes from `main` as it merges). Model: none; the M17.1 cases may each fail, and a failing case is recorded as a gap
in `adopter-gaps.md` and left out of M17.2's docs rather than fixed here.

| Slice | Contents | Done when |
|---|---|---|
| M17.1 | TCK cases, each with its `AC-*` row in the owning spec: a SQL-view root (an `@Immutable` entity over a view created in the TCK schema, and an `@Immutable @Subselect` entity) read, filtered, paged and grouped through a query model; `Expr.function("date_trunc", …, Expr.constant("day"), col)` on PostgreSQL and a per-vendor date-truncation equivalent elsewhere, plus `timezone` with a fixed zone on PostgreSQL; runtime `groupBy(ScalarField...)` on a model whose other `@GroupBy` fields are left unselected (they read `null`) and `groupBy(SelectSet)`; `ModelUpdate.setExpression` incrementing a counter column | the new AC rows green on Tier 1, or each failing case written up as a gap with its vendor and error |
| M17.2 | Docs: `getting-started/plain-jpa.md` and `spring-boot.md` gain a Gradle tab beside Maven (`annotationProcessor`, the BOM through `platform(...)`, the processor being `isolating`); `recipes.md` gains SQL views as roots, functions with literal arguments (`date_trunc`, `timezone`, `jsonb_exists`, and that a bound argument is not supported yet), and a counter update through `setExpression`; `grouped-queries.md` shows runtime `groupBy` as the way to serve several groupings from one model. Every snippet comes from an M17.1 case and has both tabs | `mkdocs build --strict` green; every snippet traceable to a green M17.1 test |

**Exit:** the M17 rows' criteria green on Tier 1 and the docs published from `main`.

## 18. M18 — Row locks on reads

Spec: RFC 0009, D-127, `SPEC.md` INV-1 (one sentence), `api/11` (new R-QRY-17, R-QRY-11's guard), `engine/20` (new
R-EXE-14), `engine/21` (paging and export refuse a lock), `vendor/40` (new R-VND-15), `vendor/41` (the Tier-1
rendering table), `api/14` (`MQ1809`), `reference/90` (new `MQ1209`, `MQ2102`, `MQ2211`, `MQ4010`), `integration/50`
(the repository reads). Each slice writes its rules, `AC-*` rows and `MQ` codes into the owning spec file first, then
builds; new rows are the ids RFC 0009 §New ids names (AC-QRY-16, AC-EXE-16/17, AC-VND-13, AC-PRF-10). Tier 1 only;
MariaDB stays Tier 2. Model: the design was reviewed by `architect-review` before D-127; none at a slice. Everything
new is `@Incubating`. Ships in 0.9.0 with M17 and M19–M22.

| Slice | Contents | Done when |
|---|---|---|
| M18.1 | Core and rendering spike: `RowLock` (`exclusive()`, `exclusive(Wait)`, `shared()`, `shared(Wait)`, `Wait { WAIT, NO_WAIT, SKIP_LOCKED }`, `equals`/`hashCode`), `ModelQuery.Builder#lock`, `ModelQuery#lock()`, `ModelQuery#withLock` (no `null`, `this` for an equal lock, keeps the fetch plan); `MQ1209` for a grouped query at `build()` and in `withLock`; `MQ1205` for a customizer's `distinct` or `having` on a locked query; TCK SQL snapshots of what Hibernate 6.6 and 7.x render for `PESSIMISTIC_WRITE/READ` × wait × joined/unjoined on H2, PostgreSQL 17 and MySQL 8.4; R-QRY-17, R-QRY-11 | `core` unit tests green for AC-QRY-16; the spike snapshots match RFC 0009 §1, §3 and §4, or the slice stops and the RFC is amended before M18.2 |
| M18.2 | Executor and provider: `ProviderSupport#locks()`, `LockSupport` (`rendered`, `apply`) and its Hibernate implementation (`followOnLocking=false`); the R-EXE-14 table (lock applied after `create` in `list`, `list(Limit)`, `first`, `one`, `one(q, key)`, `byKeys` with each chunk ordered by key; refusals at method entry, before any SQL; fetch-plan statements unlocked); `MQ2102`, `MQ2211`, `MQ4010`, `MQ1809`; INV-1's sentence; R-EXE-14, R-VND-15, `engine/21`, `vendor/41` | `jpa` and `hibernate` unit tests and the TCK group green on Tier 1 for AC-EXE-16, AC-EXE-17 (two connections on PostgreSQL and MySQL: blocked, skipped, no-wait error), AC-VND-13 and AC-PRF-10 on both Hibernate lines; `JapicmpExclusionsTest` green |
| M18.3 | Spring and docs: `findAll(q, Limit)`, `findOne`, `findFirst`, `findByKey`, `findAllByKeys` honour the lock, `findPage` and `findKeysetPage` refuse it (`integration/50`); `queries.md` §Row locks; a "claim the next job" recipe with `SKIP_LOCKED` (the out-of-order caveat for `first`, the PostgreSQL transaction-abort and Spring read-only notes, `Filters.exists` instead of a join); stability page lists the D-127 incubating members; `[Unreleased]` CHANGELOG entry. Both tabs (CC-DOC-01) | `spring` tests green; `mkdocs build --strict` green; every snippet traceable to a green test |

**Exit:** the M18 rows' criteria green on Tier 1 and nothing new frozen.

## 19. M19 — Literal filters and bound function arguments

Spec: RFC 0002 (trimmed), D-128, `api/10` (new R-COL-26 `Expr.value`, R-COL-27 column-typed `Expr.constant`,
`MQ1502` widened), `api/12` (new R-FLT-19, field-form `in`/`notIn`; R-FLT-09 counts an expression's binds),
`vendor/40` (the optional `ProviderSupport` constant-rendering capability), `reference/90` (new `MQ1508`; `MQ1509`
only if the escaping spike needs it), `delivery/61`. Each slice writes its rules, `AC-*` rows and `MQ` codes into the
owning spec file first, then builds; new rows are AC-COL-31, AC-COL-32 and AC-FLT-20. Tier 1 only. Model: the design
was reviewed by `architect-review` before D-128; none at a slice. Everything new is `@Incubating`. Ships in 0.9.0
with M17, M18 and M20–M22.

| Slice | Contents | Done when |
|---|---|---|
| M19.1 | Literal filters: `Filters#in`/`notIn` field forms (two and three expressions, same model, no `Optional`, `notIn` includes `NULL` rows); `Expr.constant(ColumnField<M, ?, C> typedBy, C value)` (converter then attribute mapping; `typedBy` in equality, not in `columns()`); the optional `ProviderSupport` capability and its Hibernate implementation (the attribute's JDBC mapping from the metamodel), reached through a `JoinContext` hook; `MQ1508`; compile-testing cases for `var` and a mixed-model call; escaping spike: a `'` and `\` constant round-trips on every Tier-1 vendor (`MQ1509` if MySQL cannot); R-COL-27, R-FLT-19 | `core`, `jpa` and `hibernate` unit tests and the TCK group green on Tier 1 for AC-FLT-20 and AC-COL-32 (a STRING and an ORDINAL enum, an `AttributeConverter`, a `ColumnConverter`); SQL snapshots show the inlined `in ('PENDING','FAILED')` and `status <> 'CLOSED'`; `JapicmpExclusionsTest` green |
| M19.2 | Bound arguments: `Expr.value(C)` (typed by its class), a statement-level parameter registry on `JoinContext`, the executor binding it on every query it creates (list, `count`, offset page, primary-key-first, keyset, grouped and offset export, `exists` and sub-select bodies, CASE conditions, bulk update and delete); `MQ1502` widened (`null`, `Optional`, `Collection`, `Map`); R-FLT-09 chunk sizing counts the expression's binds; cast spike (`Expr.function` casts, e.g. `jsonb`); R-COL-26 | AC-COL-31 green on Tier 1 for each statement path; PostgreSQL groups by `timezone(?, created_at)` and filters by `jsonb_exists(tags, ?)`; snapshots show a bind marker where a constant would be text; the cast spike's outcome recorded in RFC 0002 §Outcome |
| M19.3 | Docs: `queries.md` (literal filters, `Expr.value`, the plan-cache note, the volatile-function note), recipes for an enum `in` filter and a `timezone(?, col)` group, stability page lists the D-128 incubating members, `delivery/61`, `[Unreleased]` CHANGELOG entry. Both tabs (CC-DOC-01) | `mkdocs build --strict` green; spec checks green; every snippet traceable to a green test |

**Exit:** the M19 rows' criteria green on Tier 1 and nothing new frozen.

## 20. M20 — Returning writes and conflict extensions

Spec: RFC 0010, D-129 (amended by D-130 and D-131), `api/14` (new R-WRT-50 returning writes, R-WRT-51 conflict
`setExpression`, R-WRT-52 arbiter predicate and `onConstraint`; R-WRT-34 amended; R-WRT-48's `MQ1809` widened), `api/10`
(new R-COL-28 `Expr.nextval`), `engine/20` (the returning branch at the statement seam), `vendor/40` (new R-VND-17),
`vendor/41` (the Tier-1 returning and conflict table), `reference/90` (new `MQ4011`, `MQ1509`; `MQ1804`, `MQ1809`
widened), `integration/50`, `delivery/61`. Each slice writes its rules, `AC-*` rows and `MQ` codes into the owning spec
file first, then builds; new rows are AC-WRT-42..47, AC-COL-33 and AC-VND-14. Tier 1 only; MariaDB stays Tier 2. Model:
the design was reviewed by `architect-review` before D-129; none at a slice. Everything new is `@Incubating`. Ships in
0.9.0 with M17–M19, M21 and M22.

| Slice | Content | Done when |
|---|---|---|
| M20.1 | Spike, then update and delete returning: the per-line Hibernate adapters (`Hibernate6Mutations`, `Hibernate7Mutations`) chosen by probing, with the declared tested range and its `WARN`; translation with Hibernate's binders, `StatementInspector` and query-space invalidation; multi-table refusal; H2 `FINAL TABLE`/`OLD TABLE`; the first-use SQL check; the ArchUnit rule confining `org.hibernate..internal..`; `ProviderSupport#returning()`, `ReturningSupport`, `VendorProfile#returning(WriteStatement)`; `updateReturning`/`deleteReturning` on the executor; `MQ1809` widened; `MQ4011`; the non-blocking nightly canary job (newest 7.x and next snapshot); R-WRT-50, R-VND-17 | spike snapshots match RFC 0010 §1's table on both Hibernate lines, or the slice stops and the RFC is amended before M20.2; `jpa` and `hibernate` unit tests and the TCK group green on Tier 1 for AC-WRT-42 and AC-VND-14; `JapicmpExclusionsTest` green |
| M20.2 | `insertReturning` (plain and upsert, including H2 over `MERGE`); `ConflictUpdate.setExpression` with `ConflictExpression`; the counter-upsert TCK case on PostgreSQL and H2; R-WRT-51 (MariaDB rows wait for its profile, D-81) | TCK green on Tier 1 for AC-WRT-43 and AC-WRT-44; SQL snapshots show `… RETURNING next_value` on PostgreSQL |
| M20.3 | `onConstraint(name)` (stage without `where`) and the arbiter predicate `onConflict(cols).where(…)` rendered with literals through the translated-SQL path; R-WRT-34 amended; `MQ1804` widened; R-WRT-52 | TCK green on PostgreSQL for AC-WRT-45 against a partial unique index; refusals on H2 and MySQL; snapshot shows `on conflict (sku) where status<>'CLOSED'` |
| M20.4 | `Expr.nextval` in a select only (profile fact `sequences()`, provider renderer through a `JoinContext` hook, `MQ1509`; write positions are M20.5, D-130); repository returning writes (`integration/50`); docs: returning writes, conflict extensions and `nextval` in `queries.md`/recipes, a "claim the next job" recipe (D-131): a locked key read, then `updateReturning` over `whereKeys` on PostgreSQL and H2 7.x, or `update` then `byKeys` on MySQL, in one transaction, stability page lists the D-129 incubating members, `delivery/61`, `[Unreleased]` CHANGELOG entry. Both tabs (CC-DOC-01); R-COL-28, AC-WRT-47 | AC-COL-33 green on Tier 1; AC-WRT-47 green on Tier 1 (two concurrent workers claim disjoint rows; H2 on 6.6 `MQ4010`); `spring` tests green; `mkdocs build --strict` green; every snippet traceable to a green test |
| M20.5 | `setExpression(column, ExpressionField)` at the update, conflict, insert-values and insert-select sites (D-130), restricted to column-free bind-free expressions (new `MQ1613`); per-row `InsertSupport.insertValues` default with computed factories; MQ1509 before any statement on a write; spike first: `HibernateCriteriaBuilder.sql` inside DML `VALUES`/`SET` on 6.6 and 7.4 and H2 `FINAL TABLE` over `MERGE` with `NEXT VALUE FOR`; R-WRT-53; adopter row 8 counter upsert with a sequence value | AC-WRT-46 green on Tier 1 on both Hibernate lines; refusals for MQ1509/MQ1613/MQ1609/MQ1610/MQ1802/MQ1804/MQ1809 tested; MySQL MQ1509 with zero statements executed |

**Exit:** the M20 rows' criteria green on Tier 1 and nothing new frozen.

## 21. M21 — Generated-code nullness

Spec: `docs/plan/adopter-gaps.md` (F4), D-135, `processor/30` (new R-PROC-32, the `modelquery.jspecify` option),
`processor/31` (new R-GEN-36, where the generated code carries JSpecify annotations), `processor/32` (new `MQ3027`),
`reference/90`, `docs/site` (`models.md` processor options, NullAway setup), `delivery/61`. New rows are AC-PROC-27,
AC-GEN-31 and AC-GEN-32; ids R-PROC-28..31, R-GEN-35, `MQ3023`..`MQ3026`, AC-PROC-23..26 and AC-GEN-30 stay reserved
for M24 (RFC 0012). Model: no `architect-review`; no public Java API changes, the option is `@Incubating` in the
stability list. Compile-testing only, no TCK. Ships in 0.9.0 with M17–M20 and M22–M24.

D-135 (the design): with `-Amodelquery.jspecify=true` every generated QModel and change-set class is `@NullMarked`;
change-set backing fields, setter and fluent parameters, getters and the private `assignment` value are `@Nullable`
(type-use, so `Outer.@Nullable Inner` and `java.lang.@Nullable String` on qualified names); the private mapper and the
`JoinField`/`ChildField` `with` methods are `@NullUnmarked`, because they pass unselected or NULL values into the
user's model by design (R-GEN-07) and the user's own components decide their nullness; `ColumnField` type arguments
stay unannotated while `core` is unannotated. JSpecify is not a dependency of any model-query artifact: the processor
names the annotations by string, and the user adds `org.jspecify:jspecify`; the option set without JSpecify on the
compile classpath is `MQ3027`. Default off: output with the option unset is byte-identical to today's golden files.

| Slice | Content | Done when |
|---|---|---|
| M21.1 | `modelquery.jspecify` in `@SupportedOptions` and read once into `QModelWriter`, `ChangesWriter` and `FetchFieldWriter`; class-level `@NullMarked`, `@Nullable` change-set positions and `@NullUnmarked` mapper/`with` methods per D-135; `MQ3027` when `org.jspecify.annotations.NullMarked` is not resolvable; an options overload on `ProcessorHarness.compile`; `org.jspecify:jspecify` 1.0.0 in `dependencyManagement` and processor test scope; R-PROC-32, R-GEN-36, `MQ3027` in `processor/32` and `reference/90` | golden files `QOrderView`, `QInvoiceView`, `QCustomerViewWithInvoices`, `OrderPatchChanges` and `QNewOrder` under `golden/jspecify/` equal; every existing golden unchanged; a nested-type and an import-clash case render type-use annotations correctly and compile; AC-PROC-27, AC-GEN-31 green |
| M21.2 | A NullAway compatibility test: the shop, update and insert fixtures compiled with the option on under Error Prone + NullAway (`AnnotatedPackages` covering the fixture and generated packages, JSpecify mode) report no NullAway error, and a deliberately unannotated change-set use in a fixture does (the test proves NullAway ran); Error Prone and NullAway test-scope only, with the surefire `--add-exports` they need; docs: `models.md` "Processor options" (prefix, suffix, jspecify) and a NullAway setup with Maven and Gradle tabs, each snippet traceable to the M21.2 test; stability page and `delivery/61` incubating list; `[Unreleased]` CHANGELOG entry | AC-GEN-32 green; `mkdocs build --strict` green |

**Exit:** the M21 rows' criteria green in the compile-testing suite; nothing new frozen.

## 22. M22 — Scalar foreign key

Spec: `docs/plan/adopter-gaps.md` (F2), Q-14, D-136, `api/10` (new R-COL-29, a to-one read by its id), `api/14`
(R-WRT-48 amended), `jpa` `ProviderSupport` (the foreign-key fact), `reference/90` (`MQ1004`), `processor/30`
(new R-PROC-33; R-PROC-26 amended), `processor/31` (R-GEN-19, R-GEN-21 amended), `processor/32` (new `MQ3028`; `MQ3002`
and `MQ3016` messages), `reference/90`, `docs/site`, `delivery/61`. New rows are AC-COL-34, AC-COL-35, AC-PROC-28 and
AC-GEN-33; the M24 reservations (R-PROC-28..31, R-GEN-35, `MQ3023`..`MQ3026`, AC-PROC-23..26, AC-GEN-30) stay
untouched. Model: an `architect-review` of D-136 before M22.1 and at the gate (processor attribute resolution,
`MQ3016`, a read path's join shape). Ships in 0.9.0 with M17–M21, M23 and M24.

D-136 (the design, amended by the design review): `@Column(attribute = "referrer") Long referrerId` on a query model
reads the to-one's foreign key; its type, or its converter's attribute type, must be the target's single basic id type
(else `MQ3002` naming it). `MQ3002` with the reason also refuses the inverse side, a non-primary-key
`referencedColumnName`, `@JoinColumns`, `@JoinFormula`/`@JoinColumnOrFormula`, `@NotFound`, a derived-identity target,
an `@IdClass`/`@EmbeddedId` target and an embedded-value to-one; `referrer.id` stays `MQ3001`. Every read clause reads
the id through a `LEFT` join and its id, keeping `NULL`-foreign-key rows (a locked read is `MQ2211`); a write's filter
renders the foreign-key column, refused as `MQ1004` before any statement unless the provider reports that the foreign
key references the target's primary key (else Hibernate joins); a returning write sends `referrer.id`, which the
Hibernate module maps to the foreign-key column (else `MQ1809`). A hand-written `ColumnField` of the id type reads the
same (core requires a `BASIC` single id; `MQ1001` names the id type). `generateChanges` and `generateInserts` write the
id form and `from` copies it; the whole-entity form keeps D-124. `MQ3016` names the id form; `@GroupBy` on a
whole-entity to-one is `MQ3028`. Q-20 keeps the no-join read open.

| Slice | Content | Done when |
|---|---|---|
| M22.1 | Spike first: SQL snapshots on Hibernate 6.6 and 7.4 of the `LEFT` join and its id over the TCK's nullable `referrer` (select, filter, order, group, keyset; select and group render the same column on PostgreSQL), and of `from.get(toOne).get(id)` in a bulk update/delete filter and a returning write over the owning, primary-key `referrer`, plus `SkuOrderLineEntity` (non-primary-key `referencedColumnName`), `FormulaLineEntity` (`@JoinFormula`) and `vnd/ins/InsMapsIdEntity` (`@OneToOne`) to record what Hibernate renders; stop and amend D-136 if a write form joins (it did: D-136 amended with `MQ1004`). Then `ColumnField.path` reads a to-one of the id type (or a converter from it) through `leftJoined(ctx).get(id)` in a read and the foreign-key column in a write, in place of `MQ1001` (message names the id type; `BASIC` single id required); a write filter's id form asks `ProviderSupport` whether the foreign key references the target's primary key (the Hibernate support answers from `isReferenceToPrimaryKey()`), else `MQ1004` before any statement; `ReturningColumns` accepts the id form on the root and sends `referrer.id` (R-WRT-48 amended); new inverse `@OneToOne` and `@NotFound` TCK fixtures read through hand-written columns with no row dropped; R-COL-29 in `api/10`, R-WRT-48 in `api/14`, `MQ1004` in `reference/90`, R-QRY-17 note (`MQ2211`); D-44/D-124/Q-14 cross-references | the spike's snapshots are in the slice on both Hibernate lines; AC-COL-34 (NULL-foreign-key rows kept in select, filter, order, offset paging, `count`, keyset with `nullsFirst`/`nullsLast` and `MQ2202` without, primary-key-first two phases with a collection filter, export visiting each row once, an `@Join`ed table, a child root, the inverse and `@NotFound` fixtures; a locked read `MQ2211`; a bulk-write filter and a returning write by the id; a write filter and a returning write on `SkuOrderLineEntity` `MQ1004` and `MQ1809` before any statement) and AC-COL-35 (runtime `groupBy` on the id with a `NULL` group, grouped export, PostgreSQL included) green on Tier 1 on both Hibernate lines |
| M22.2 | Processor: the id form accepted on a query model, converter from the id type included (`MQ3002` naming the id for another type, and with the reason for each excluded mapping, annotations named as strings), `MQ3016` message, `MQ3028` for `@GroupBy` on a whole-entity to-one, `generateChanges` and `generateInserts` include the id form (R-PROC-26's insertable rule) and `from` copies it (AC-GEN-28 amended); R-PROC-33, R-GEN-19/21, R-PROC-26 amended, `MQ3028` in `processor/32` and `reference/90`; a TCK query model reading `referrerId`, writing it through its change set and insert, and returning it from a write; docs: a "foreign key by id" section in `models.md` (locked read `MQ2211`, the naming beside a `@Join` that avoids `MQ3015`, the id form over the D-124 double mapping) and a recipe, JPA and Spring tabs (CC-DOC-01); `[Unreleased]` CHANGELOG entry noting `MQ3028` can break an existing `@GroupBy` | AC-PROC-28 (each exclusion separately, wrong type naming the id, `referrer.id` `MQ3001`, the `MQ3016` and `MQ3028` messages, converter parity with core) and AC-GEN-33 green; every existing golden unchanged; the TCK case green on Tier 1; `mkdocs build --strict` green |

**Exit:** the M22 rows' criteria green on Tier 1 on both Hibernate lines; nothing new frozen.

## 23. M23 — Target vendors and portability check

Spec: `rfc/0011`, D-133, Q-17, Q-18, `SPEC.md` (INV-7 names `model-query-portability`, test scope, on `jpa` only),
`vendor/40` (new R-VND-19 declared targets, R-VND-20 `ProviderSupport#offlineProperties`), `integration/50` (new
R-SPR-17 `modelquery.target-vendors`, §3 table), `api/16` (new R-INS-10..12), `delivery/60` (the INV-5 conformance
run), `delivery/61` (module list, incubating list), `reference/90` (new `MQ4012`, `MQ4013`; confirm both unused,
INV-10), `docs/site` (a "portability" page). New rows are AC-VND-15, AC-SPR-21 and AC-INS-10..12. Model: an
`architect-review` of D-133 before M23.1 (done 2026-10-14, applied to RFC 0011 and D-133; the new module's boundary, the `ProviderSupport` surface, the stub
`DataSource` contract) and at the gate. Ships in 0.9.0 with M17–M22 and M24.

| Slice | Content | Done when |
|---|---|---|
| M23.1 | Spike first, as its own stop point: boot Hibernate 6.6 and 7.4 per H2, PostgreSQL, MySQL and MariaDB offline over the TCK unit (`hibernate.boot.allow_jdbc_metadata_access=false` honoured on both lines, the `jakarta.persistence.database-product-name`/`-major-version` properties, sequences, `@Formula`, schema generation off), confirm the recorder sees a reached statement through Hibernate's exception wrapping, decide how a Spring Boot app supplies its unit; record the findings and amend D-133 if a line cannot boot. Then `@Incubating ProviderSupport#offlineProperties(DatabaseVendor)` (`Optional<Map<String,Object>>`, default empty = `MQ4013`; Hibernate: `allow_jdbc_metadata_access=false`, `hbm2ddl.auto=none`, `hibernate.connection.url` ignored, an explicit `hibernate.dialect` overridden), the vendor-to-product-name map in `jpa.vendor` (reverse of `VendorResolver.vendorOf`), `Target.of(vendor[, "2.3.232"])` with the full version (none: the line's minimum dialect version), the new `model-query-portability` module (on `jpa`; ArchUnit INV-7 rule for `..portability..`: no `org.hibernate`, `org.springframework`, `org.junit`, `org.assertj`, no jpa hibernate/spring/spring.data/test packages or non-public jpa types, no main module depends on it; the INV-6 rule in `LayeringRules` allows the package; BOM entry; `delivery/61` says "test scope" is the consumer POM's), the recording deny-by-default stub `DataSource` (per-call `ThreadLocal` recorder; records and throws at `createStatement`, `prepareStatement`, `prepareCall`, `unwrap` to a vendor type and `DatabaseMetaData` beyond product name/version; `getConnection` during boot `MQ4013`), the offline factory (name form through `Persistence.createEntityManagerFactory(name, overrides)`, class-list form through a container call; overrides `RESOURCE_LOCAL`, stub `DataSource`, shared cache `NONE`, schema generation none; cache keyed on unit or sorted class list, mapping files, overrides, provider, full Target version and `ClassLoader`, booted through a memoised `FutureTask`, closed in a shutdown hook) and `MQ4013`; R-VND-20 in `vendor/40`, R-INS-10 in `api/16`, `MQ4013` in `reference/90`, INV-7 in `SPEC.md`, module list in `delivery/61` | the spike's findings recorded (D-133 amended if a line cannot boot); AC-INS-10 green on both Hibernate lines with no container: zero JDBC calls recorded during boot for H2, PostgreSQL, MySQL and MariaDB, and negative cases (`hibernate.hbm2ddl.auto=create` and an explicit `hibernate.dialect` are overridden or refused with `MQ4013`/`MQ4012`, never booted silently; `MQ4013` for a `ProviderSupport` without `offlineProperties`) |
| M23.2 | Declared targets: `ModelQueryConfig.targetVendors(DatabaseVendor first, DatabaseVendor... more)`, `targetVendors(Collection)` and `targetVendors(String...)` and `Optional<Set<DatabaseVendor>> targetVendors()` (`@Incubating`; an empty `Collection`/`String...` list `MQ4003`, an unknown name `MQ4001` with its text extended), checked against the detected vendor (`ResolvedVendor#detectedVendor` or the explicit `vendor(...)`; `MARIADB` valid while it resolves to `OTHER`, `OTHER` only when listed) in `ModelQueryExecutor.create` and `ModelQueryConfig.checkTargets(EntityManagerFactory)`; `MQ4012` names the factory, the vendor, how it was detected and the list; Spring: `modelquery.target-vendors`, a `BeanPostProcessor#postProcessAfterInitialization` on `EntityManagerFactory` beans (collaborators through `ObjectProvider`; the per-factory config built as `ModelQueryRepositoryFragmentFactoryBean` does, `configurer.configure(shared, emf)`; lazy factories skipped with the `ModelQueryExecutor.create` check as backstop; several failing factories in one `MQ4012`; docs note that migrations may run first and the `@DataJpaTest`-on-embedded-H2 trap), `MQ4006` for an application config with the property set; R-VND-19, R-SPR-17 and the §3 table, `MQ4012`, `MQ4001` text | AC-VND-15 (per factory, detected vendor, explicit vendor outside the list, `MQ4003`, `MQ4001`, `MQ4012` message) and AC-SPR-21 (startup failure with two factories in one `MQ4012`, a lazy factory skipped, `MQ4006`) green on both Hibernate lines |
| M23.3 | Q-17 audit first, as a stop point: which refusals run only after a first statement; answer or narrow Q-17 in `reference/92`, update R-INS-11/12 and the sweep's `persist` default (operations on the limits list are reported "first statement only"). Then `PortabilityCheck.of(unit | List<Class<?>>, config)`, `.properties(Map<String,?>)`, `.mappingFiles(...)`, `.targets(...)` (default `config.targetVendors()`), `.call(Class<E>, Function<ModelQueryExecutor<E>, ?>)`, `.call(String label, Class<E>, Function<...>)` and `.callOutsideTransaction(...)` run per target in a stub transaction with one `EntityManager` per call (`em.flush()` and closing any `AutoCloseable` result before rollback; a lazy result drained by one element), classification by the recorder first then the cause chain, never the top-level type, into `REACHED(sql)`, `REFUSED(code)`, `REFUSED_AFTER_STATEMENT` (an INV-5/spec bug, fails), `NO_STATEMENT` (fails) and `HARNESS_ERROR` (fails); harness sanitising (an explicit `config.vendor(...)` stripped or refused, targets outside a declared `targetVendors()` refused up front, the harness's own `ChunkTransactions`); `.sweep(Class<?>...)` over `static final` definitions, `skip(holder, field, reason)` (reason required), loud failure for no targets, a sweep holder with no definitions and a skip of an unknown or non-definition field, `.assertPortable()` with one line per call x target; R-INS-11, R-INS-12 | AC-INS-12 (sweep, `skip`, report format, a lazy result, `REFUSED_AFTER_STATEMENT` where the lambda swallows the stop then throws, `NO_STATEMENT`, `HARNESS_ERROR`, a `commitEachChunk` call, the loud empty cases) green on both Hibernate lines with no container |
| M23.4 | The TCK conformance run: every vendor-dependent refusal AC of M18-M22 (AC-VND-13, AC-VND-14, AC-WRT-42..45, AC-COL-33, the M22 `MQ1004`/`MQ1809` rows) reproduced under the dry run on every Tier-1 target on both lines, and the converse: on each target that serves a call, the captured SQL equals the TCK's existing SQL snapshot for that vendor and line; `delivery/60` row; docs: a "Portability" page (declared targets, the dry run as a fast net beside a Testcontainers matrix, what it cannot decide, results depending on the line for a version-less target), JPA and Spring tabs (CC-DOC-01), `reference/90`, the incubating list in `delivery/61`; `[Unreleased]` CHANGELOG | AC-INS-11 green on both Hibernate lines with no container; `mkdocs build --strict` green |

**Exit:** the M23 rows' criteria green on both Hibernate lines with no container; nothing new frozen.

## 24. M24 — External model bindings

Spec: `rfc/0012`, D-134, Q-19, `processor/30` (new R-PROC-28..31), `processor/31` (new R-GEN-35), `processor/32` (new
`MQ3023`..`MQ3026`, AC-PROC-23..26), `reference/90` (the four codes; confirm all unused, INV-10), `delivery/61`
(incubating list), `docs/site` (`models.md`, "Models in an API module"). New rows are AC-PROC-23..26 and AC-GEN-30, the
ids M21 and M22 kept reserved. Model: an `architect-review` at the gate (the published incubating annotations, the
`@Computed.value` default and the processor's classpath-read and round contract); no runtime change, INV-7 holds.
Compile-testing only, no TCK. Ships in 0.9.0 with M17–M23.

| Slice | Content | Done when |
|---|---|---|
| M24.1 | Spike first, as its own stop point (RFC 0012 "Unresolved"): on JDK 17 and 21, javac exposes a classpath record's component annotations (`CLASS` retention, `RECORD_COMPONENT` and `FIELD` targets) and a classpath class's field annotations with their values through the `Element` API; whether the processor's Gradle `isolating` declaration still recompiles the persistence module when a bound model changes, or bindings need `aggregating`; recorded as D-140. Then `@BindQueryModel` (`@Incubating`, `CLASS`, repeatable with its container, on a type or `package-info`) mirroring `@QueryModel` plus `model`; the processor collects bindings, reads the model from the classpath and runs the existing reader and checks against the bound root; QModel in the binding's package (prefix/suffix per D-44); `MQ3023` (bound twice per kind, or bound and annotated), `MQ3024` (model, constructor or accessors not public); a `ProcessorHarness` step compiling the model to a class path first; R-PROC-28 (query part), R-PROC-30, R-GEN-35, `MQ3023`, `MQ3024` in `processor/30..32` and `reference/90` | golden `bound/QOrderView` equals `QOrderView` apart from the package line; AC-GEN-30, AC-PROC-23, AC-PROC-24 green; every existing golden unchanged |
| M24.2 | `@BindUpdateModel`, `@BindInsertModel`; `generateChanges`/`generateInserts` on `@BindQueryModel`; `@BindExpression` and `@Computed.value` defaulting to `void.class`; a `@BindExpression` on an `@Aggregate` makes it an expression aggregate; `MQ3025` (valueless `@Computed` unbound or on an annotated model, `@BindExpression` naming an unknown field, a non-computed/aggregate field, or one already naming a definition); R-PROC-28 (rest), R-PROC-29 | bound `OrderPatchChanges`, `QOrderPatch` and `QNewOrder` equal their annotated goldens apart from the package; a bound valueless `@Computed` and an expression `@Aggregate` generate what the annotated forms do; AC-PROC-25 green |
| M24.3 | Nested models of a bound model (D-45): annotated, or bound in the same compilation, the outer QModel naming the nested QModel in its binding's package; round deferral (D-107) across bindings; `MQ3026`; R-PROC-31; Q-19 left open | bound `QCustomerViewWithInvoices` with an annotated and with a bound nested model equals its golden apart from packages; AC-PROC-26 green |
| M24.4 | Docs: `models.md` "Models in an API module" (module layout, a binding, `@BindExpression`, Maven and Gradle tabs, each snippet traceable to an M24 test; the Gradle compile-avoidance limit and its `compileJava` classpath input, D-140), stability page and `delivery/61` incubating list, `reference/90` rows, `[Unreleased]` CHANGELOG entry | `mkdocs build --strict` green |

**Exit:** the M24 rows' criteria green in the compile-testing suite; nothing new frozen.

## 25. M25 — Source models → 0.10.0

Spec: `rfc/0013`, D-143, Q-21, Q-22; new `api/17-query-sources.md` (R-SRC-01..12, AC-SRC-01..16), `SPEC.md` (`SRC 17`
in §1, `SourceQuery` and `WindowField` in INV-9), `api/10` (the source root kind), `processor/30` (new R-PROC-35..39),
`processor/31` (new R-GEN-37, R-GEN-38), `processor/32` (new `MQ3030`..`MQ3039`, AC-PROC-30..39), `vendor/40` (new
R-VND-21, R-VND-22), `vendor/41` (the Tier-1 MySQL floor 8.0 → 8.0.31), the `jpa` SPI (`ProviderSupport#sources()`,
`SourceSupport`, `SourceFeature`), `reference/90` (the `MQ19xx` sub-range; `MQ1901`..`MQ1906`, `MQ2212`, `MQ2701`,
`MQ2702`, `MQ4014`, `MQ4015`; confirm all unused, INV-10), `delivery/61` (incubating list), `docs/site` (a "Source
models" page; the comparison page's Reach row). The acceptance spike is done (`rfc/0013-spike-results.md`). Model: an
`architect-review` at the gate (public API and generics of `SourceQuery`/`WindowField`, paging and export over sources,
the `VendorProfile` and `SourceSupport` surface, INV-6 and INV-7). Every new public type and member is `@Incubating`.
Ships in 0.10.0 with M26–M30 (D-145, D-148, D-176), before the freeze, M34 (D-193), then M35 (D-197), then M36 (D-204), then M37 (D-213), then M38 (D-222), then M39 (D-231), then M40 (D-250), then M41 (D-272), then M42 (D-278), then M43 (D-284), then M44 (D-291), then to M45 (D-297), then to M46 (D-313), then to M47 (D-323), then to M48 (D-334), then to M49 (D-345), which stays last. Spec rows land with the slice that implements them; AC-SRC
and AC-PROC numbers are taken in slice order. The `spike/rfc-0013` branch (unpushed, `model-query-tck/.../tck/spike/`)
is the reference for the Hibernate hooks.

| Slice | Content | Done when |
|---|---|---|
| M25.1 | Processor and core shape, no runtime. New `api/17-query-sources.md` (R-SRC-01..03, R-SRC-10), `SRC 17` in `SPEC.md` §1, `SourceQuery` in INV-9, the source root kind in `api/10`. Core: `@SourceModel(root, shape)` (`shape` reserved for M25.4, default `void.class`), `@Incubating` immutable `SourceQuery<S>`, `TableField`'s source root kind, `MQ1905` for a hand-written `ColumnField` over a source root. Processor: a source model read and validated against its root with the `@QueryModel` checks; its QModel's `source()` builder (`where`, `having`, no `select`, `build()`) in place of `query()` (R-GEN-37); the root kind read from `@QueryModel.root`'s annotation (R-PROC-39, also through `@BindQueryModel.root`); outer column checks by field name and type, single-segment `@Column` paths; the outer `query(SourceQuery<S>)`; `MQ3030`, `MQ3031` (key is the root id or the full non-nullable group set, no to-many reads), `MQ3035`, `MQ3036`, `MQ3038`, `MQ3039`; R-PROC-35, R-PROC-39, R-GEN-37 and the codes in `processor/30..32` and `reference/90` (`MQ19xx` sub-range; every new code confirmed unused, INV-10) | goldens for an ungrouped and a grouped source model and an outer model over each; AC-PROC-30, -31, -35, -36, -38, -39 and the `@SourceModel` positive case green; every existing golden unchanged |
| M25.2 | Plain CTE sources at run time. `jpa.spi`: `@Incubating SourceSupport` (`cte` first; the other hooks land with their slice), `ProviderSupport#sources()`, `SourceFeature` (`CTE`, `RECURSIVE`, `WINDOW`, `UNION`, `INTERSECT`, `EXCEPT`; Javadoc: `true` only for known constants), `VendorProfile#sources(SourceFeature)` (default `false`) and `maxRecursionDepth()` (default `Integer.MAX_VALUE`) with the Tier-1 values; `jpa` builds the CTE body as a standard `CriteriaQuery<Tuple>` aliased by field name and re-registers it on every statement it builds over a source (R-SRC-12: content, count, both primary-key-first steps, each export page, `byKeys`, fetch-plan parent reads); the Hibernate `cte` hook on both lines; `MQ4014` (no `SourceSupport`) and `MQ4015` (missing feature) before any statement, and `PortabilityCheck` reporting both per target; `MQ1906` at the source's `build()` pointing at `Filters.exists`; `MQ1903` for a row lock over a source; the MySQL Tier-1 floor 8.0 → 8.0.31 (`vendor/41`, TCK image, `delivery/60`); R-SRC-03, R-SRC-11, R-SRC-12, R-VND-21, R-VND-22, `MQ1903`, `MQ1906`, `MQ4014`, `MQ4015` in `api/17`, `vendor/40`, `reference/90` | AC-SRC rows for a plain and a grouped CTE (SQL snapshots per vendor and line), a keyset export over a grouped source, and `MQ1906` with the explicit `exists` form returning the hand-written SQL's rows, green on Tier 1 on both lines; `MQ4014`/`MQ4015` unit and dry-run cases green; INV-7 ArchUnit rules unchanged and green |
| M25.3 | Window fields. `@Window(function, argument, partitionBy, orderBy, frame)`, `WindowFunction`, `WindowFrame` (five frames and `NONE`), `WindowField<S, T>` constants not accepted by the source's `where`/`having`/`orderBy` (R-GEN-38), read as plain `ColumnField`s by the outer model; `MQ3032` (paths, result type, order-sensitive without `orderBy`, missing `frame`, `RANGE` on `FIRST_VALUE`/`LAST_VALUE`, any frame on `LAG`/`LEAD`, grouped-source terms neither group key nor aggregate), `MQ3033`; the source key appended ascending to order-sensitive windows only (R-SRC-04; `RANK`, `DENSE_RANK`, `RANGE`/unordered aggregates unchanged); `SourceSupport#window` on Hibernate (`LAG`, `LEAD`, `MIN`, `MAX` through `windowFunction`; no frame ever rendered on `LAG`/`LEAD`); `WindowField` in INV-9; R-PROC-36, R-SRC-04 | AC-PROC-32, -33 and the `@Window` positive case green; AC-SRC rows for each function and frame (SQL snapshots) and the top-N example paged by keyset and by primary-key-first over tied timestamps with no row lost or repeated, green on Tier 1 on both lines |
| M25.4 | Set operations and non-unique sources. `shape`, `@Discriminator`, `MQ3034` (field, type, converter, `EnumType`, temporal type and key match in declaration order; no `@Window` or recursive branch or shape; discriminator placement); `SourceQuery#union`, `unionAll`, `intersect`, `except`, nesting in call order; discriminator rendered with `cb.literal`; `MQ1904` at the operation; uniqueness per R-SRC-05/06 (by discriminator, by one branch model under `union`); non-unique refusals (R-SRC-09): `MQ1901` at the outer `build()`, `MQ2212` at the executor call (`export`, `byKeys`, `one(q, key)`, a fetch plan with a child, join plan or enricher, an unorderable tie-breaker column), offset `page` appending every selected outer column as tie-breakers; `SourceSupport#combine` through the `(boolean, CriteriaQuery, CriteriaQuery…)` overloads; R-PROC-38, R-SRC-05, R-SRC-06, R-SRC-09, `MQ1901`, `MQ1904`, `MQ2212` in `api/17`, `engine/21`, `reference/90` | AC-PROC-34 and the `@Discriminator`/`shape` positive cases green; AC-SRC rows for each operation (SQL snapshots), a discriminated feed exported by keyset, an "owned `union` shared" list paged by keyset, offset pages over a non-unique `unionAll` with duplicate keys and tied order values losing no row, and each `MQ1901`/`MQ2212` refusal before any statement, green on Tier 1 on both lines |
| M25.5 | Recursive sources. `@Depth`; the builder's `recursive(step -> step.childKey(..).parentKey(..), maxDepth)` with the shared `T`; `MQ1902`; `MQ3037`; `SourceSupport#recursive` (`with recursive` to `maxDepth + 1`, Hibernate's `cycle` mark; `search` ordering type hidden per line) and the outer filter `level <= maxDepth and not mark`; the `max(level)` and mark sub-selects through `JpaSubQuery.from(cte)` on the content and count statements, read from the first row, `MQ2701`/`MQ2702` naming the model and first offending key; `MQ4015` at `maxDepth + 2 > maxRecursionDepth()`; a recursive source is non-unique (M25.4's refusals); R-PROC-37, R-SRC-07, R-SRC-08, `MQ1902`, `MQ2701`, `MQ2702`; Q-21 left open | AC-PROC-37 and the `@Depth` positive case green; AC-SRC rows for a tree (SQL snapshots), `MQ2701` on a deep tree and `MQ2702` on a cyclic graph with no marked row returned, and MySQL `maxDepth` 998 served / 999 `MQ4015`, green on Tier 1 on both lines |
| M25.6 | Q-23 resolved (D-145): `generateChanges` on a source model or a model rooted at one is a new `MQ30xx` (confirmed unused, INV-10) in place of being ignored, with an AC-PROC compile-testing case and `processor/31` R-GEN-37, `processor/32`, `reference/90` rows. Docs and release prep: a "Source models" page (each feature with JPA and Spring tabs per CC-DOC-01, each snippet traceable to an M25 test; the known limits: windows see other writes and REPEATABLE READ, MySQL's quadratic export cost, emulated `cycle` cost on H2/MySQL, the empty-result race under READ COMMITTED), the comparison page's Reach row, the "Portability" page's `MQ4014`/`MQ4015`, stability page and `delivery/61` incubating list, `reference/90` rows checked against the code, `[Unreleased]` CHANGELOG (with the MySQL 8.0.31 floor) | `mkdocs build --strict` green; AC audit green with M25 started |

**Exit:** the M25 rows' criteria green on Tier 1 on both Hibernate lines; nothing new frozen.

## 26. M26 — Trees as unique sources → 0.10.0

Spec: Q-21, D-143, D-145, a new `rfc/0014` (written in M26.0). A recursive source over a tree counts as unique, so
keyset paging, primary-key-first, `byKeys`, `one(q, key)` and fetch plans work on trees: a duplicate-key probe in the
same statement (the M25 spike's `count(*)` against `count(distinct key)` over the CTE, the cycle-marked row counted
too) raises a new `MQ27xx` where it finds one, instead of M25.4/M25.5's non-unique refusal. Export and keyset walks
across statements (Q-21's open half) are decided by the RFC. Model: an `architect-review` of the RFC and at the gate
(paging and export correctness over recursive sources, INV-4, INV-5). Every new public type and member is
`@Incubating`. Accepted as D-147: the opt-in is `Builder#tree(step, maxDepth)`, the check is per statement with no
state between statements, and the count over groups over a source counts client-side.

| Slice | Content | Done when |
|---|---|---|
| M26.0 | `rfc/0014` and its acceptance spike on both Hibernate lines and Tier 1 (`rfc/0014-spike-results.md`) | RFC accepted as D-147; slice rows written here and in `AGENTS.md`'s model table |
| M26.1 | One check site and two M25 fixes (`rfc/0014` §3, §7): the `BuiltQuery` overloads of `rows`, `single` and `resultStream` read a source's checks before any row, and every `Tuple` read goes through them (ArchUnit, AC-SRC-25); a count over groups over a recursive source counts client-side with the check columns, no R-EXE-03 warning (the M25.5 fix); `SourceFeature.RECURSIVE_COMPOSITE_KEY`, false on H2, so a composite node key is `MQ4015` there before any statement and `PortabilityCheck` reports it; `engine/20` R-EXE-03, R-EXE-05 and `vendor/40` R-VND-21 amended | Grouped count over a too-deep or cyclic `recursive(...)` source is `MQ2701`/`MQ2702` on every Tier-1 vendor and both lines; H2 composite key is `MQ4015`; ArchUnit rule green; M25 SQL snapshots unchanged |
| M26.2 | The tree source and its check (§1, §2, §7): `Builder#tree`, `RecursiveSpec.tree` and `RecursiveCte.duplicateKey` with kept constructors, `model-query-hibernate`'s third sub-select, `MQ2703` read after `MQ2701`/`MQ2702`, `MQ4014`'s no-check reason; R-SRC-13, R-SRC-14, `MQ2703` in `reference/90`, `delivery/61` incubating list | AC-SRC-22, AC-SRC-24, AC-SRC-21's check half, and AC-SRC-18 on the content query, the count and the count over groups; SQL snapshot per vendor |
| M26.3 | Trees as unique (§3, §4, §5): `SourceQuery.unique()` true for a tree; `MQ1901`, `MQ2212` and `MQ1902` messages name `tree(...)`; offset `page` drops R-SRC-09's every-column tie-breakers for a tree; keyset, primary-key-first, `byKeys`, `one(q, key)`, export and fetch plans over a tree; R-SRC-08, R-SRC-09 amended, R-SRC-15, `engine/21`'s R-PAG-01 pointer and `@Depth` known limit | AC-SRC-17, AC-SRC-18's remaining statement kinds, AC-SRC-19, AC-SRC-20, AC-SRC-23 on every Tier-1 vendor and both lines |
| M26.4 | Docs: the "Source models" page's "Trees" section (both tabs, CC-DOC-01), the cost per vendor with H2's as a test-database limit, the snapshot advice for walks ordered by derived values | `mkdocs build --strict` green; every snippet mirrors a test |

## 27. M27 — Correlated columns and sources over sources → 0.10.0

Spec: D-150, `rfc/0015` (accepted), D-112, D-145. Per-row correlated sub-query columns on a query model (a count, a
latest value or an `exists` per row), rendered as a scalar sub-query everywhere (the spike's cost finding); a source over sources (window and
aggregate fields over a set operation's or a recursive source's rows, chained CTEs); a source QModel also offering
`query()`, so a source reads without a trivial outer model (Q-22's second half). Model: an `architect-review` of the
RFC and at the gate (public generics of the new column shapes, INV-9, the `SourceSupport` surface). Every new public
type and member is `@Incubating`. Slices are written once the RFC is accepted (§4).

| Slice | Content | Done when |
|---|---|---|
| M27.0 | `rfc/0015` and its acceptance spike on both Hibernate lines and Tier 1 (`rfc/0015-spike-results.md`) | Done: D-150 |
| M27.1 | `Correlated` `count`, `exists`, `min`, `max`, `sum` (R-COL-31, R-COL-33): equality, one node per statement, the refusals (`MQ1505`, `MQ1510`, `MQ1314`, `MQ1511`, `keyset()` `MQ1208`), the count statement keeping a row-changing lifted join (R-EXE-05) | AC-COL-36..39, 41, 42 green on both lines and Tier 1 |
| M27.2 | A lifted to-one column (R-FLT-27, R-FLT-17 amended): `MQ1311` narrowed and moved to first resolution, `Subquery#correlate` of the outer join, a source outer root, a sub-select rooted at a source refused | AC-FLT-15 amended, AC-FLT-28, 29 green |
| M27.3 | `Correlated.first` (R-COL-32): required order, appended id, NULLS LAST for `DEFAULT`; `SubqueryRenderer` and `ProviderSupport#subqueries()` (R-VND-25); `MQ4014` widened, `SourceRenderer`'s provider-gap defaults moved from `MQ4015`; `PortabilityCheck` | AC-COL-40 green, `reference/90` rows amended |
| M27.4 | Source over source in the processor and generator (R-SRC-16, R-PROC-35, R-PROC-39 amended, R-PROC-40, R-GEN-39): root kinds, key and nullability, `MQ3031`'s new branch, `MQ3041`, `source(SourceQuery<X> inner)`, `SourceQuery`'s inner source, `MQ1907`, `MQ1908` | AC-PROC-41 and the compile-time AC-SRC cases green |
| M27.5 | A chain's statement (R-SRC-18): `CteHandle`, `register`, `registerRecursive`, `from`; the walk filter in the next body; walk checks and key predicates in the top statement on every statement kind; uniqueness carried | AC-SRC-26..32 green on both lines and Tier 1 |
| M27.6 | Reading a source directly (R-SRC-17, R-GEN-40, R-GEN-37 amended): `Rows` with fully qualified names, `query(SourceQuery<S>)`, `MQ1905` both ways | AC-SRC-33..36, 38 green |
| M27.7 | Docs: "Correlated columns" on the Columns page (index advice and the cost table, concurrent writes), "Sources over sources" and "Reading a source" on the Source models page, the comparison page's Reach row; R-SRC-19 | `mkdocs build --strict` green, every runnable snippet with JPA and Spring tabs |

## 28. M28 — Inheritance roots → 0.10.0

Spec: D-154, `rfc/0016` (accepted), D-145. Query models over a polymorphic entity root: subtype fields read through
`cb.treat`, reading NULL on other subtypes (counts over the root id), one model per subtype, and a discriminated union
of subtype models through M25.4's `shape`; refusals, before any statement, for what a Hibernate line can't render (a
strict `TreatRenderer` allow-list and a per-line statement preflight). Model: an `architect-review` of the RFC and at
the gate (processor contracts, the generated shape, INV-6, INV-7). Every new public type and member is `@Incubating`.
Slices are written once the RFC is accepted (§4).

| Slice | Content | Done when |
|---|---|---|
| M28.0 | `rfc/0016` and its acceptance spike of `cb.treat` on both Hibernate lines and Tier 1 (`rfc/0016-spike-results.md`) | Done: D-154 |
| M28.1 | A treated node in `core` (R-COL-34, R-COL-03 and R-COL-08 amended): `TableField#treat`, a downcast join, `MQ1106` at definition and first resolution, `MQ1104` on a treated root, `MQ1003`'s message; the SPI `TreatRenderer`, `TreatSite`, `StatementShape`, `TreatUse`, `RenderOptions#withTreatRenderer`, `ProviderSupport#treats(emf)` empty by default, so every treated node is `MQ4014` (widened) | AC-COL-48 and AC-VND-16's no-renderer case green |
| M28.2 | The engine's treated statements (R-COL-35, R-EXE-05 amended, R-VND-26's engine half): a count built fresh as `count(root.<id>)`, a grouped `@Subtype` total kept; the untreated root id in content and the hidden `mq_0id` anchor; `distinct()` and non-ALL set operations needing it `MQ4016`; `TreatSite`s with shape, anchoring and uses for every statement of a call, an export's and keyset's later page shapes and the count included, checked before the first statement (`MQ4016`); group keys and aggregates over treated fields, `CHILD` statements and a treated update or delete `where` (before R-WRT-11's path choice) `MQ4016` | AC-COL-52's SQL snapshots, AC-VND-17's execution half and AC-VND-20 green with a test renderer |
| M28.3 | The Hibernate `TreatRenderer` (R-VND-26): `treats(emf)` for 6.6.x and 7.4.x only (`org.hibernate.Version`), compliance mode `MQ4014`; the allow-list by shape, anchoring and use set; the mapping gates (subtype `@SQLRestriction` on 6.6, null/not-null discriminator values, composite ids, keyed variants); TCK `SINGLE_TABLE`, `JOINED` and `TABLE_PER_CLASS` fixtures, a TCK case per admitted cell; `delivery/60`'s minor-line pin | AC-COL-44..46, 50..52 (their source cases with M28.8), AC-VND-16, 18, 19 green on both lines and Tier 1 |
| M28.4 | The statement preflight (R-VND-26, guard 3): a per-line SQL-AST adapter in `model-query-hibernate` (6.6 and 7.4), called for each derived select statement with a treated node before the first statement, every later keyset and export page shape with a non-NULL and a NULL cursor, failing closed on an unattributed narrowing or an unknown AST shape; no verdict cache | AC-VND-21 green on both lines and Tier 1 |
| M28.5 | The row's entity type (R-COL-36, R-FLT-28): `Expr.typeOf`, `Filters.ofType` and `notOfType` with `Optional` and empty-set forms, the `TYPE` cells and the preflight's expected `ofType` restriction (a new `ExpectedNarrowing.Kind`, D-157), `keyset()` `MQ1208`, `MQ4016` for a `JOINED` order without a discriminator and over a LEFT-joined node, `MQ1106` for an unmapped type, `MQ4014` without a renderer | AC-COL-49, AC-FLT-30, 31 green on both lines and Tier 1 |
| M28.6 | Paging over treated keys (R-PAG-19 amended, R-PAG-26, R-PAG-27): the fingerprint carries each key's treat chain (`MQ2209`'s message); `MQ2213` for a duplicate key on keyset and export pages, `byKeys`, `one(q, key)` and fetch-plan parents on every root; one `WARNING` `MQ2214` per `ModelQuery` (warn-once state kept in the executor, as `count`'s ignored-`orderBy` warning does, INV-9) for an offset page past its total, no bound values (D-95) | AC-PAG-29..32 green on both lines and Tier 1 |
| M28.7 | `treat` in the processor and generator (R-PROC-41..43, R-PROC-08 amended, R-GEN-41, R-GEN-42): `treat` on `@Column`, `@FilterColumn` and `@Join`, `MQ3042`, `MQ3001` naming the subtype; a nested root that is a subtype or supertype of the target (`MQ3003` narrowed and extended to treat targets); `@Subtype` (`MQ3043`); `<SUBTYPE>_TREAT` constants, downcast joins, `MQ3015` on a clash | AC-PROC-42..45, AC-GEN-34, 35 green; AC-COL-47 green on both lines and Tier 1 |
| M28.8 | Subtypes in sources (R-SRC-20): treated and `@Subtype` fields in a source body (`SOURCE_BODY`, anchored on the root id or `mq_0id`), no group or aggregate over a treated field, a union of subtype models under R-SRC-06 unchanged; `PortabilityCheck`'s treat report from the table alone (`MQ4014`, `MQ4016`) | AC-SRC-39..41 and AC-COL-46's and 52's source cases green on both lines and Tier 1; AC-VND-17's offline report green |
| M28.9 | Docs: a new "Inheritance roots" page (NULL on other subtypes, counts, one model per subtype, a union of subtype models, the refusals and what to check before deploying), pointers from the Columns, Filters and Source models pages, Diagnostics §Logging lists `MQ2214`, the comparison page's Reach row; `delivery/61`'s incubating list, the treat SPI's `ExpectedNarrowing` and its `Kind` included (D-157) | `mkdocs build --strict` green, every runnable snippet with JPA and Spring tabs |

## 29. M29 — Custom filter operators → 0.10.0

Spec: D-167, `rfc/0017` (accepted as D-167), D-148. A typed, named `FilterOperator<C, V>` applied with
`Filters.op(operator, column, value)` and `Having.op`, its value bound by the engine (R-FLT-08) and typed by the
column's mapping through the provider's `OperandBinder`, recorded for inspection as `Condition.Kind.OPERATOR`; a
`model-query-hibernate` catalogue (`ilike(LikeMode)`, regex match, array and `jsonb` containment, PostgreSQL full
text) whose reach is a `VendorProfile` fact and a provider fact (`OperatorFeature`, `MQ4015`, `MQ4014`,
`PortabilityCheck`). The
extension point for operators once D-85 seals `Filters` and `Having` at the freeze. Model: an `architect-review` of the
RFC and at the gate (public API and generics, the `VendorProfile` surface, INV-6, INV-7). Every new public type and
member is `@Incubating`. M29.8 wrote the 0.10.0 `CHANGELOG.md` section; M30's last slice finishes the release prep (D-176).
Slices are written once the RFC is accepted (§4).

| Slice | Content | Done when |
|---|---|---|
| M29.0 | `rfc/0017`'s two `architect-review` passes and its acceptance spike on both Hibernate lines and Tier 1 (`rfc/0017-spike-results.md`), PostgreSQL index use included | Done: D-167 |
| M29.1 | Operators in `core` (R-FLT-20, R-FLT-21's portable half, R-FLT-22, R-INS-13, R-INS-04 and R-INS-07 amended): `FilterOperator` (`of`, `requiringAttribute`, `requires`, `preparing`), `OperatorRenderer`, `OperatorContext`, `OperatorFeature` and its five constants; `Filters.op` and `Having.op` in value, `Optional` and field form; `MQ1301`, `MQ1001`, `MQ1313`; the value prepared, converted and bound per statement through `JoinContext` (R-FLT-09's limit included); with no binder only mapping-independent values bind, the rest `MQ1502`; an operator that `requires` a feature `MQ4014` (no gate yet); `Condition.Kind.OPERATOR`, `Condition#operator()`, identity equality, `toString`, `FilterMatchers.op` | AC-FLT-23, 25, 27, AC-FLT-22's no-binder and argument cases and AC-FLT-26's NULL and `Having.op` cases (a user operator) green on both lines and Tier 1 |
| M29.2 | The engine's gate and binder seam (R-VND-23, R-VND-24's engine half, R-FLT-21 step 4, R-COL-17, R-WRT-34, R-WRT-52): `OperandBinder`; `ProviderSupport#operands(emf)` and `#operators(emf, feature)` empty and false by default; `VendorProfile#operators(feature)` false by default, PostgreSQL's all five, H2's `ILIKE`, MySQL's none; the executor resolving both once, carried by `RenderOptions.withOperatorGate` and `withOperandBinder` to queries, counts, writes, child loads and conflict clauses; the vendor check first (`MQ4015`), then the provider's (`MQ4014`), no gate `MQ4014`, `checkPhases`' stand-in gate (D-132); `MQ4014`, `MQ4015` and `MQ1502` widened; `MQ1505` in `Expr.cases().when(...)`; `MQ1804` for an `op` in an arbiter's `where` and a value-form one in a conflict update's `where` | AC-FLT-24's check-order, no-gate and `checkPhases` cases (a test provider and binder) and AC-FLT-26's `MQ1804` and `MQ1505` cases green on both lines and Tier 1 |
| M29.3 | Hibernate's `OperandBinder` (R-VND-24): a `JpaCriteriaParameter` typed by the column's node type (`ANTICIPATED_PATH`), `operands(emf)` on 6.6.x and 7.4.x only (`org.hibernate.Version`); one reflective adapter with the two line differences (the constructor's `BindableType` package, the `getSqmPathType()` unwrap on 6.6 only); a node type the line doesn't expect `MQ1502`, never `cb.parameter(class)` or `SqmCriteriaNodeBuilder#value`; TCK fixtures for `STRING` and `ORDINAL` enums, `@Convert`, arrays and a converted value, MySQL's `varchar` and native `enum(...)` columns, and a run under `value_handling_mode=inline` | AC-FLT-22 green on both lines and Tier 1 |
| M29.4 | The provider check and the first catalogue operators (R-VND-23's Hibernate half): the `FunctionContributor` (`META-INF/services`) registering `mq_*` pattern functions for PostgreSQL's dialect only; Hibernate's `ProviderSupport#operators(emf, f)`, a registry lookup per pattern feature and `ILIKE` by dialect (PostgreSQL, H2); `HibernateOperators.ilike(LikeMode)` through `HibernateCriteriaBuilder#ilike` with R-FLT-06's preparation, and `regexMatch()` through `mq_regex_match`, cached factories | AC-FLT-21 and AC-FLT-24's `ilike` and `regexMatch` cases green on both lines and Tier 1 |
| M29.5 | Array and `jsonb` containment: `arrayContains()` and `arrayOverlaps()` through `mq_array_contains` and `mq_array_overlaps` (not Hibernate's array functions), `jsonbContains()` through `mq_jsonb_contains`, all for PostgreSQL's dialect only; TCK `String[]`, `Integer[]` and `jsonb` fixtures | AC-FLT-24's array and `jsonb` cases green on both lines and Tier 1, H2's `arrayOverlaps` `MQ4014` with a custom profile, never a database error |
| M29.6 | Full text (`MQ1315`): first a probe on both lines picking `plainto_tsquery` or `websearch_to_tsquery` for request text, recorded as a `D-n`; then `fullTextMatch(String configuration)`, the configuration a validated identifier rendered as a literal, through `mq_ts_match` for PostgreSQL's dialect only, and `FULL_TEXT`'s provider answer | AC-FLT-32 green on both lines and Tier 1, its `PortabilityCheck` case with M29.7 |
| M29.7 | `PortabilityCheck` over operators (`rfc/0011`): each target's vendor and provider checks reached through the calls it renders, the report naming the operator, its feature and the target; an `op` with an empty `Optional` not reported | AC-FLT-24's and AC-FLT-32's `PortabilityCheck` cases green on both lines |
| M29.8 | Docs and release prep: the Filters page's "Custom operators" (defining an operator, the catalogue, NULLs and `not`, a renderer uses the `right` it is given and captures no value, operators kept in constants, `PortabilityCheck` given a present value, `rfc/0017` §6's index advice with its generic-plan caveat); Diagnostics for `MQ1313` and `MQ1315`; `delivery/61`'s incubating list; the 0.10.0 `CHANGELOG.md` section | `mkdocs build --strict` green, every runnable snippet with JPA and Spring tabs |

## 30. M30 — Inline count, converted ignore-case filters, inline value handling, filter-only to-many joins → 0.10.0

Spec: D-177, `rfc/0018` (accepted as D-177), D-176; Q-28 to Q-31 resolved. Four independent parts, all accepted.
Part A: `CountMode.INLINE_COUNT`, a page's exact total read from the page statement as a `count(...) over ()` window
rendered through `SourceRenderer#window` where `ProviderSupport#inlineCounts` says the dialect has windows
(R-VND-27), falling back to `COUNT`'s statements wherever the page statement doesn't return exactly the rows `COUNT`
counts (R-EXE-15). The user chooses the mode; there is no automatic performance fallback. Part B: `likeIgnoreCase`
and `eqIgnoreCase` over a JPA `@Convert` attribute convert the value through the operand binder and fold both sides
in SQL (`OperandBinder#converts`, R-FLT-07 amended), correcting the observed equality, `EXACT` and `STARTS_WITH`
misses where the binder serves the line (INV-5); `CONTAINS` and `ENDS_WITH` succeeded accidentally over `SKU:`.
Part C: under Hibernate's `value_handling_mode=inline` (`ProviderSupport#inlinesValues`, R-VND-28), every engine
value path binds through the operator path's rule (R-FLT-21), so R-FLT-08 holds; the default setting renders as today.
Part D: a filter through a to-many join renders, where the outer statement keeps no to-many join and the root isn't
treated, as a correlated `exists` semi-join holding the whole predicate, as bulk writes do (R-EXE-16, R-WRT-10), so
each root is one row and `count`, pages and aggregates agree. Model: an `architect-review` of the RFC and at the gate
(public API, the `ProviderSupport` surface, INV-5, INV-7, paging correctness). Every new public type and member is
`@Incubating`. M30.1–M30.7 require Opus / high for those surfaces and invariants; M30.8 and M30.9 use the default
tier. M30.8 finishes the 0.10.0 release prep (`CHANGELOG.md`), moved from M29 (D-176); M30.9 restructures the
documentation site.

| Slice | Content | Done when |
|---|---|---|
| M30.0 | RFC review and acceptance spike (`rfc/0018-spike-results.md`) | Done: D-177 |
| M30.1 | R-EXE-15, R-VND-27: API and portable fallback | AC-EXE-21 green on both lines and Tier 1 |
| M30.2 | R-EXE-15, R-VND-27: window execution | AC-EXE-18–20 green on both lines and Tier 1 |
| M30.3 | R-FLT-07, R-VND-24: converted ignore-case | AC-FLT-33–34 green on both lines and Tier 1 |
| M30.4 | R-FLT-08, R-VND-28: binding | AC-FLT-35 (part), AC-FLT-36 green on both lines and Tier 1 |
| M30.5 | R-FLT-08: executor inputs | AC-FLT-35 (part), AC-PAG-28 green on both lines and Tier 1 |
| M30.6 | R-FLT-08: insert, conflict, sources and profile | AC-FLT-35 green on both lines and Tier 1 |
| M30.7 | R-EXE-16: semi-joins | AC-EXE-11/13/22–24, `integration/50` AC-SPR-19 green on both lines and Tier 1 |
| M30.8 | Docs and release prep | Docs and `CHANGELOG.md` complete; `mkdocs build --strict` green |
| M30.9 | Docs site structure and how it's built | Nav regrouped, queries.md split, comparison current, how-its-built page; mkdocs build --strict green |

**M30.1 — Part A's API and portable route.** Add `CountMode.INLINE_COUNT` and the default-false
`ProviderSupport#inlineCounts(emf)` (R-VND-27). Treat the new mode as `COUNT` for execution and preflight until the
window route is available (R-EXE-02, R-EXE-15 fallback 1), including per-executor/query DEBUG logging. AC-EXE-21
covers the same `Slice` without `model-query-hibernate`; default capability and no-renderer cases are tested too.

**M30.2 — Part A's window route.** Implement Hibernate's dialect answer (R-VND-27), `SourceRenderer#window` over
`count(1)`, `mq_0total` appended after customizers and read by alias, and primary-key-first step 1 (R-EXE-15).
AC-EXE-18 covers flat, grouped/HAVING and key-first pages; AC-EXE-19 covers empty first/past-end pages and refused
treat sites before statements; AC-EXE-20 covers all shape fallbacks, customizer DISTINCT/to-many joins, and logging
once per executor/query. Keep `COUNT`'s preflight even when the window runs; AC-EXE-21 stays green. No performance
fallback, and `NO_COUNT`, `ONLY_COUNT`, keyset and exports keep their contracts.

**M30.3 — Part B.** Add `OperandBinder#converts` and Hibernate's mapped-node answer (R-VND-24), then render
`lower(?)` on the converted ignore-case branch, including `Having.likeIgnoreCase` (R-FLT-06–07). AC-FLT-33 covers
equality and every `LikeMode` over `SKU:`, joined/embedded and min/max mappings, auto-applied converters and inline
handling. AC-FLT-34 keeps plain-column and no-binder SQL unchanged; builtin enum conversion answers false.
Retain the folding-property and missing-binder limitations.

**M30.4 — Part C's seam and filters.** Add the default-false `ProviderSupport#inlinesValues(emf)` and Hibernate's
factory-option answer, resolved once into `RenderOptions` (R-VND-28). Extract the operator rule into the shared
`@EngineFacing` helper with a parameter sink; move filter comparisons, ranges, membership, patterns, ignore-case,
subqueries and mapped enum/Boolean inputs onto it only under the setting (R-FLT-08, R-FLT-21). AC-FLT-35's filter
cases cover §C.2's named paths; AC-FLT-36 covers a test provider without a binder (String binds, enum `MQ1502`
before any statement, both unchanged under the default). Widen `MQ1502`'s message, retaining its exception type.

**M30.5 — Part C's executor inputs.** Apply the helper to `PrimaryKey`, `Keyset`, `byKeys` chunks, key-first pages,
fetch-plan key rounds and executor update assignments (R-FLT-08). Preserve each statement's parameter ownership,
mapping types, padding, bind limits and chunking; cursor placeholders already explicit stay so. AC-FLT-35's key,
cursor, fetch and update cases include UUID, decimal, timestamp, binary and equality prefixes, plus a computed
cursor using a class-typed parameter. Amend AC-PAG-28 and `Keyset`'s javadoc; its cursor cases stay green on both
lines and Tier 1. Unsupported mapped key/cursor inputs refuse per path before any statement.

**M30.6 — Part C's remaining families and ongoing profile.** Cover delete, insert-select predicates, conflict
conditions and source cursors; retain the typed insert-values and insert-select assignment binding successes
(R-FLT-08). Finish AC-FLT-35's profile across filter, paging, keyset, byKeys, fetch, write, insert, conflict and
source suites, wired into the two-line verify. Its inspector covers all 23 observed paths and classifies structural
literals separately, including the spike regex's BETWEEN/function/later-IN gaps. Exact rows and mapped DML round
trips agree with the default; default SQL snapshots stay unchanged. Amend R-FLT-06's inline-value wording too.

**M30.7 — Part D's read, paging and aggregate contracts.** In `ModelQuery.assemble`, scratch-render with a fresh
`JoinContext`, compare to-many join paths independently of join type, and render the whole WHERE in a second-root
EXISTS with entity equality; keep HAVING outside and bind each input once (R-EXE-16, R-WRT-10). Respect every §D.1
exclusion. AC-EXE-22's list/count/one/locked-read cases and AC-EXE-23's OR, same-child, NOT and kept-join cases cover
single/embedded ids, nested correlation and no outer join; update R-EXE-14's lock eligibility. Move AC-EXE-11,
AC-EXE-13 and AC-SPR-19's `MQ2003` cases to a customizer join or excluded shape and keep them green on both lines
and Tier 1. Cover AC-EXE-22's offset-page totals/last-page cases and AC-EXE-24's grouped root sums (R-EXE-04,
R-EXE-16), keyset/export traversal without short pages and strict `one(q, key)`/`byKeys` duplicate handling.
Scope R-PAG-02's within-page drop and R-PAG-21's short-page note to the
remaining excluded shapes and customizer joins, preserving their guards. Verify Part A uses the window where the
rewrite removes its fallback 4 while a customizer's join or a §D.1-excluded shape still falls back
(AC-EXE-18–20). Only the newly eligible shape's SQL snapshots change.

**M30.8 — Docs and 0.10.0 prep.** Update paging/count modes with selective-filter advice: selective flat first
pages tie, grouped middle/deep pages improve to ~0.53–0.71x, unselective flat first pages cost 8–20x and middle/deep
roughly 2–8x (deep PostgreSQL ~1.3–1.4x), grouped selective first pages cost 14–32x in the fixture (grouped
unselective first pages ~1.04–1.20x), with an inferred offset-0 planner cause. The user chooses the mode; check real
plans, no automatic performance fallback. Explain Part D's MySQL 8.0 semi-join cost (1.4–3.6x slower versus
PostgreSQL roughly 2–3.5x faster, single laptop EXPLAINs), without a unique-per-root escape hatch. Filters documents
the accidental CONTAINS/ENDS_WITH successes, folding property and
missing-binder limitation; explain inline handling and per-path `MQ1502` in Diagnostics. Finish the 0.10.0
`CHANGELOG.md` prep moved from M29 (D-176), naming the result changes and new incubating API. `mkdocs build --strict`
is green and every runnable snippet has tested JPA and Spring tabs (CC-DOC-01).

**M30.9 — Docs site structure and how it's built.** Regroup the nav into clear sections (Start here, Models,
Reading data, Writing data, Operating, Cookbook, Reference) and drop `(incubating)` labels in favor of page-top
admonitions. Split `queries.md` into `reading-keys.md`, `filters.md`, `custom-operators.md` and `row-locks.md`, keeping
`queries.md` for running queries and reading one row; rewrite all inbound links across the documentation. Move
`comparison.md` right under Home as "Why Model Query" and update it with current capabilities (source models, trees,
`byKeys`, `generateInserts`, `CountMode.INLINE_COUNT`, semi-join `EXISTS`, custom operators and portability checks).
Add `how-its-built.md` under Reference describing the AI-assisted methodology under human maintainer direction and
the evidence-backed quality process (spec rules, ArchUnit invariants, TCK, SQL snapshots, verified milestone tags).

## 31. M31 — Flat-row mapping and the hot-paths page → 0.11.0

Spec: D-184, `rfc/0019` (accepted as D-184). RFC 0019's Part A (compiled queries) is not adopted; Part B ships P-B.2
alone: a read with no fetch plan maps each tuple straight to
its model in `DefaultModelQueryExecutor#mapAll`, without a `Loaded` and `Row` kept per row. Behaviour-identical: no
public API, no `MQnnnn` code, no SQL snapshot change. Default tier; no `architect-review` (no public API, `INV-*` or
module-boundary change). The freeze moved to M32 (D-184), then to M33 (D-185), then to M34 (D-193), then to M35 (D-197), then to M36 (D-204), then to M37 (D-213), then to M38 (D-222), then to M39 (D-231), then to M40 (D-250), then to M41 (D-272), then to M42 (D-278), then to M43 (D-284), then to M44 (D-291), then to M45 (D-297), then to M46 (D-313), then to M47 (D-323), then to M48 (D-334), then to M49 (D-345), and stays last.

| Slice | Content | Done when |
|---|---|---|
| M31.0 | RFC review and acceptance spike (`rfc/0019-spike-results.md`) | Done: D-184 |
| M31.1 | P-B.2: flat-row `mapAll` | AC-COL-06/11/14/20 unchanged and AC-COL-53 green on both lines and Tier 1; SQL snapshots unchanged |
| M31.2 | Hot-paths docs page and release prep | Page with both tabs (CC-DOC-01), `CHANGELOG.md` 0.11.0 section; `mkdocs build --strict` green |

**M31.1 — Flat rows.** Decide eligibility once per call: no fetch plan (D-184 amendment). An eligible read maps each tuple to its model directly,
reading keys and cursors from the `Row` before mapping where the call needs them (R-COL-11), and presizes the list
from the result, never from `Limit.of(Integer.MAX_VALUE)`. Every other read keeps today's path. Add AC-COL-53 to
`api/10`: eligible reads match the general path's models, keys and cursors; ineligible reads take the general path.

**M31.2 — Hot paths.** A docs page on what a read costs: the executor's overhead over `JdbcClient` (tens of
microseconds on PostgreSQL) and `buildQuery`'s (about 3 µs); that 7.4's `hibernate.criteria.plan_cache_enabled` got no
hits for model-query's queries; when `JdbcClient` is the better tool for a large flat read; and that a large export
should use `keyset()`, since the offset loop re-reads earlier rows. `CHANGELOG.md` gains the 0.11.0 section.

**Exit:** the M31 rows' criteria green on Tier 1 and both lines.

## 32. M32 — Report SQL: joins to sources, ordered and filtered aggregates, exact averages, null-safe equality → 0.11.0

Spec: D-185, `rfc/0020` (accepted as D-185). Six parts. Part A: a model rooted at an entity joins a unique source on
its full key (`@JoinSource`, `SourceJoin`, `joinSource`), rendered as a join to the source's CTE on every statement
(R-SRC-21, R-SRC-22). Part B: `Agg.firstBy`, gated by `AggregateFeature.FIRST_BY` (R-AGG-16). Part C:
`AggregateField#filter`, FILTER or the CASE form (R-AGG-17). Part D: `Agg.avgExact`, `Agg.round`, `Expr.round`
(R-AGG-18, R-COL-37). Part E: `Filters.notDistinctFrom` / `distinctFrom`, two-valued, the native two-operand form
behind a provider hook on MySQL and H2 (R-FLT-29). Part F: a count of a row's identity renders `count(*)` on the
Hibernate provider (R-AGG-19). SPI: `VendorProfile#aggregates`, `#nativeNullSafeEquality` (R-VND-29),
`ProviderSupport#aggregates`, `#nullSafeEquality`, `SourceRenderer#join` (R-VND-30). Every new type, member and
annotation member is `@Incubating`. Model: `architect-review` at the gate (public API, the `VendorProfile` and
`ProviderSupport` surface, paging correctness of a joined source and of the page total); M32.3 and M32.6 run at
`opus` / `high`. Ships in 0.11.0 with M31; the freeze moves to M33 and stays last.

| Slice | Content | Done when |
|---|---|---|
| M32.0 | RFC review and acceptance spike (`rfc/0020-spike-results.md`) | Done: D-185 |
| M32.1 | Part E: null-safe equality, `nativeNullSafeEquality`, `NullSafeEqualityRenderer` | AC-FLT-37 to AC-FLT-39 green on both lines and Tier 1; SQL snapshots unchanged |
| M32.2 | Part C and the aggregate SPI: `AggregateField#filter`, `AggregateRenderer` (`filtered`), `ProviderSupport#aggregates`, `VendorProfile#aggregates`, the `RenderOptions` gate, `PortabilityCheck` | AC-AGG-20 to AC-AGG-22 green; SQL snapshots unchanged |
| M32.3 | Part F: the R-AGG-19 helper at every counting site, `AggregateRenderer#rowCount`, the filtered row count, the processor's `@Aggregate(fn = COUNT)` emitting `Agg.count(column)` | AC-AGG-27 to AC-AGG-29 green; every changed SQL snapshot listed in the slice commit |
| M32.4 | Part D: `Agg.avgExact`, `Agg.round`, `Expr.round` | AC-AGG-23 to AC-AGG-25 green; SQL snapshots unchanged |
| M32.5 | Part B: `Agg.firstBy`, `AggregateFeature.FIRST_BY`, the Hibernate function pattern | AC-AGG-18, AC-AGG-19 green; SQL snapshots unchanged |
| M32.6 | Part A: `SourceJoin`, `joinSource`, the joined-source table-field kind, `SourceRenderer#join`, `MQ1910`, `MQ1903` and `MQ3039` widened | AC-SRC-42 to AC-SRC-47 (engine cases) green; SQL snapshots unchanged |
| M32.7 | Processor: `@JoinSource`, `@SourceColumn` (R-PROC-44, `MQ3044`); `@Aggregate`'s `orderBy`, `filter`, `scale` and an `AVG` field typed `BigDecimal` (R-PROC-45, `MQ3045`) | AC-AGG-26 and AC-SRC-45's processor cases green |
| M32.8 | Docs and release prep: the sources, aggregates and filters pages (both tabs, CC-DOC-01), `vendor/41`'s Tier-1 answers, `CHANGELOG.md` 0.11.0 section extended | `mkdocs build --strict` green |

**M32.1 — Null-safe equality.** A value operand resolves when the filter is added (`col = ? and col is not null`, or
`col is null`); two operands render the two-valued OR form, or the native form where `nativeNullSafeEquality()` is
`true` and the provider has the hook (Hibernate's `notDistinctFrom` / `distinctFrom`). §1's `MQ1301` rule gains its
null-value exception; an empty `Optional` still skips.

**M32.2 — Filtered aggregates.** The filter's first join resolves `LEFT`; a to-many filter path, a filter reading an
aggregate, window or correlated value, or one on `Agg.of`, is `MQ1412`. Without a renderer the engine's CASE form
runs. This slice adds the SPI types later slices extend.

**M32.3 — Row counts.** One core helper decides R-AGG-19 eligibility (a criteria `Root` or INNER chain from one, no
treated node, the `From`'s own id, no customizer; a joined source by its `SourceJoin` kind once M32.6 lands) and
builds the count at every site in rfc/0020 F.1, including the page total and the source-root `count(1)` sites.
`rowCount(cb, current)` defaults to `cb.count(current)`; Hibernate returns `count()`. Regenerate the snapshots (about
106 plus about 30 source-root files) and list them.

**M32.4 — Exact average.** `sum(x) / count(x)` with the numerator typed `BigDecimal`; integer inputs cast with
`HibernateCriteriaBuilder#cast(x, BigDecimal.class)`, `BigDecimal` inputs uncast; `Double` / `Float` and a scale
outside 0 to 30 are `MQ1411`.

**M32.5 — First by.** The renderer registers its own pattern (`(?1)[1]` PostgreSQL, `?1[1]` H2) and calls it with no
Java result type, so the value's converter applies; the root's id is appended ascending. MySQL and `OTHER` are
`MQ4015` before any statement; a value read through a to-many join is `MQ1412`; a filtered `firstBy` needs native
FILTER, else `MQ4014`.

**M32.6 — Joined sources.** The join is in every statement of R-SRC-12's list, with the body's parameters bound once
per statement; `OTHER` is `MQ4015`; a provider without `join` is `MQ4014`. Both lines' `on` types (A.5). Adds the
`SourceJoin` case to M32.3's helper.

**M32.8 — Docs.** Name the count's cost on MySQL and H2, the H2 inlining, and narrow "keep `Correlated.*`" to
unfiltered pages of a few rows over an indexed child; give the ranked-source route next to `firstBy`; recommend
`round` for money.

**Exit:** the M32 rows' criteria green on Tier 1 and both lines.

## 33. M33 — Entity joins off joined sources and request-bound join filters → 0.11.0

Spec: D-193, `rfc/0021` (accepted as D-193). Two parts, both extending M32's Part A. Part A: a model that joins a
source joins an entity on that entity's full id, equal to fields of the joined source (`@JoinEntity`, `EntityJoin`,
`joinEntity`), `LEFT` by default or `INNER`, attached to the statement's root right after its anchor source join, so
it is on every statement of R-SRC-22's list (R-SRC-23, R-SRC-24). Part B: `joinFilter`, a request-bound filter ANDed
into one LEFT join's `ON`, over that join's own columns only (R-COL-39). SPI: `ProviderSupport#entityJoins()`
returning a `core.EntityJoinRenderer` (R-VND-32); the Hibernate provider calls `JpaFrom#join(Class, SqmJoinType)` and
looks up `on` reflectively, once per join. New codes `MQ1911`, `MQ1912`, `MQ3046`; `MQ4014` widened. Every new type,
member and annotation member is `@Incubating`. Model: `architect-review` at the gate (public API, the `ProviderSupport`
surface, paging correctness of an `INNER` entity join and of a filtered `ON` in every phase); M33.1 and M33.3 run at
`opus` / `high`. Ships in 0.11.0 with M31 and M32; the freeze moves to M34 (then to M35, D-197, then to M36, D-204, then to M37, D-213, then to M38, D-222, then to M39, D-231, then to M40, D-250, then to M41, D-272, then to M42, D-278, then to M43, D-284, then to M44, D-291, then to M45, D-297, then to M46, D-313, then to M47, D-323, then to M48, D-334, then to M49, D-345, then to M50, D-357, then to M51, D-359, then to M52, D-366, then to M53, D-368) and stays last.

| Slice | Content | Done when |
|---|---|---|
| M33.0 | RFC review and acceptance spike (`rfc/0021-spike-results.md`) | Done: D-193 |
| M33.1 | Part A, engine and provider: `EntityJoin`, `joinEntity`, the joined-entity table-field kind, `EntityJoinRenderer`, `ProviderSupport#entityJoins()`, the Hibernate renderer, `MQ1911`, `MQ4014` widened, R-AGG-19's walk stopping at a joined entity, inspection | AC-SRC-53 to AC-SRC-55, AC-SRC-56's `MQ1911` and `MQ1003` cases, AC-SRC-57, AC-SRC-58 green on both lines and Tier 1; SQL snapshots unchanged |
| M33.2 | Processor: `@JoinEntity`, `@JoinEntity.On`, `@Column#entityJoin`, `@FilterColumn#entityJoin`, with `@JoinEntity#source` (R-PROC-46, `MQ3046`; reshaped at the gate, D-196) | AC-SRC-56's `MQ3046` cases green; a generated model runs AC-SRC-53's query |
| M33.3 | Part B: `joinFilter`, R-COL-39, `MQ1912`, the filter in every phase's `ON` | AC-COL-54 to AC-COL-57 green on both lines and Tier 1; SQL snapshots unchanged. Gate additions: AC-COL-58 (D-195), AC-PAG-33 (D-196), AC-VND-22 |
| M33.4 | Docs: the sources page (an entity joined off a joined source, its cost per vendor), the joins page (join filters), both tabs (CC-DOC-01), `CHANGELOG.md` 0.11.0 section extended | `mkdocs build --strict` green |

**M33.1 — Entity joins.** The engine builds the key predicate over standard Criteria and passes the root as the
anchor; the provider calls `on` exactly once, since Hibernate 6.6 ANDs successive `on` calls and 7.4 replaces the
first. `Agg.count` over a joined entity and every join below it renders `count(<first id attribute>)`, never the
entity (a composite id would render `count((a, b))` and count unmatched rows). A grouped query takes D-192's
client-side group count. Checks split by what they need: the metamodel-free ones at build, the rest at first
resolution (D-193, Resolution 8).

**M33.3 — Join filters.** One filter per join per query; a second replaces the first. The filter is ANDed into the
join's one `on` call with the entity join's key predicate or a static `TableField.on`. A join key the content
statement never creates is `MQ1912` at first resolution, as is an `INNER` join below a filtered join at its first statement (D-195); a filter on an entity join the query does not bind and every other refusal is at build.

**Exit:** the M33 rows' criteria green on Tier 1 and both lines.

## 34. M34 — Outer-column entity joins, request-bound expression values, joined-entity row counts → 0.11.0

Spec: D-197 to D-200, `rfc/0022` (accepted as D-197 to D-200; Part A is deferred, D-200). Three parts. Part B: an entity
join anchored on columns of the root or of its to-one paths, with no joined source (`@JoinEntity.On(column)`,
`EntityJoin.on`, the static `when` term), `LEFT` by default or `INNER`, on every statement of R-SRC-22's list
(R-SRC-25, R-PROC-46). Part C: `QueryParam`, `Expr.param` and `Builder#bind` on `ModelQuery` and `SourceQuery`,
resolving Q-24 (R-COL-40, `MQ1512`). Part D: R-AGG-19's walk continues through an `INNER` joined entity to the root it
is attached to, read from the statement's join record, and `@Aggregate#entityJoin` (R-PROC-47). New codes `MQ1512`;
`MQ1911`, `MQ1912`, `MQ3046` widened; the `MQ4015` gate narrows to source-anchored entity joins. Every new type, member
and annotation member is `@Incubating`. Model: `architect-review` at the gate (INV-7 and INV-9, paging correctness of
a column-anchored `INNER` join in every phase, the `QueryParam` public API); M34.1, M34.3 and M34.4 run at `opus` /
`high`. Ships in 0.11.0 with M31 to M33; the freeze moves to M35 (then to M36, D-204, then to M37, D-213, then to M38, D-222, then to M39, D-231, then to M40, D-250, then to M41, D-272, then to M42, D-278, then to M43, D-284, then to M44, D-291, then to M45, D-297, then to M46, D-313, then to M47, D-323, then to M48, D-334, then to M49, D-345, then to M50, D-357, then to M51, D-359, then to M52, D-366, then to M53, D-368) and stays last.

| Slice | Content | Done when |
|---|---|---|
| M34.0 | RFC review and acceptance spike (`rfc/0022-spike-results.md`) | Done: D-197 to D-200 |
| M34.1 | Part B engine: anchor rule widened in `EntityJoin`, the creation step, the static `when`, `MQ4015` gate narrowed, `MQ1911`/`MQ1912` cases, locks, children, writes, the group count through `countQuery`'s copy | AC-SRC-59 to AC-SRC-62 green on both lines and Tier 1; SQL snapshots unchanged |
| M34.2 | Part B processor: `@JoinEntity.On#column`, `@JoinEntity.When`, defaults on `source` and `On#field`, `MQ3046` cases (R-PROC-46) | AC-PROC-49 green |
| M34.3 | Part C: `QueryParam`, `Expr.param`, `bind` on both builders, `MQ1512`, every phase, the engine-built query list. Settles the spike's open C.2 item: on 7.4 the captured binds in a source-body cell (7 and 9) disagree with the set values (8 and 10), so check it with a per-statement test on both lines | AC-COL-59 to AC-COL-62 green on both lines and Tier 1 |
| M34.4 | Part D: the join record and R-AGG-19's hop, `@Aggregate#entityJoin` (R-PROC-47). A filtered count over an empty input keeps 0 on both lines: 7.4 renders `sum(case … else 0)`, NULL over no rows (D-199) | AC-AGG-31, AC-AGG-32, AC-PROC-50 green; changed snapshots listed |
| M34.5 | Docs: the joins page (outer-column anchors, `when`), the expressions page (`QueryParam`), both tabs (CC-DOC-01), `CHANGELOG.md` 0.11.0 section extended | `mkdocs build --strict` green |

M34.3 and M34.4 may run in either order after M34.1 (M34.4's tests use column-anchored `INNER` joins).

**Exit:** the M34 rows' criteria green on Tier 1 and both lines.

## 35. M35 — Key groups: per-group bound values for child loads and `byKeys` → 0.12.0

Spec: D-204 to D-208, `rfc/0023` (accepted as D-204 to D-208). `KeyGroups.by(keyType, group)` maps a key to a group
value and `bind`s `QueryParam`s from it; `ChildQuery#keyGroups` (R-FCH-18) and `ModelQuery.Builder#keyGroups`
(R-EXE-18) form a child load's or a `byKeys` / `one(q, key)` call's rounds per group, split by the bind limits within
each group (R-FCH-05, R-EXE-13). Every declaration ends in `verifyMissing(all)` or `assumeInRange()` (D-206);
`groupWhen(GroupingRule, all)` lets the caller run a call ungrouped (D-208). A grouped `ModelQuery` is read only by
`byKeys` and `one(q, key)` (D-207). New codes `MQ1708`, `MQ2215`, `MQ2607`, `MQ2608`; `MQ1512` narrowed to params no
key group binds. Every new type and member is `@Incubating`. Model: `architect-review` at the gate (public API of
`KeyGroups` and `GroupingRule`, INV-5 and INV-9, child-load correctness under D-138 and D-206); M35.1 and M35.2 run at
`opus` / `high`. Ships in 0.12.0; the freeze moves to M36 (then to M37, D-213, then to M38, D-222, then to M39, D-231, then to M40, D-250, then to M41, D-272, then to M42, D-278, then to M43, D-284, then to M44, D-291, then to M45, D-297, then to M46, D-313, then to M47, D-323, then to M48, D-334, then to M49, D-345, then to M50, D-357, then to M51, D-359, then to M52, D-366, then to M53, D-368) and stays last. No SQL snapshot changes for a query or plan
without key groups.

| Slice | Content | Done when |
|---|---|---|
| M35.0 | RFC review and acceptance spike (`rfc/0023-spike-results.md`) | Done: D-204 to D-208 |
| M35.1 | Child loads: `KeyGroups` and its builder in `core`, `GroupingRule`, `ChildQuery#keyGroups`, plan-build checks (`MQ1708` incl. the to-many rules and the range-bound-only rule under `groupWhen`, `MQ1512` narrowed), per-group rounds with every group and value run before the first round, the `verifyMissing` re-read and `MQ2608`, `MQ2607`, the rule-call conditions, the catch-all checks at the terminal call, R-FCH-12's `DEBUG` line, R-INS-12's limits list | AC-FCH-19 to AC-FCH-25 green on both lines and Tier 1; SQL snapshots unchanged |
| M35.2 | Keyed reads: `ModelQuery.Builder#keyGroups`, `byKeys` (dedupe on the converted value, then group) and `one(q, key)` per group, `withLock` / `withFetch` / `orderedBy` copies keep the groups, `groupWhen` on `byKeys`, `MQ2215` on every other read, the definition key (`GroupingRule` by identity, D-201), R-COL-40's bullets | AC-EXE-25 to AC-EXE-29 green on both lines and Tier 1 |
| M35.3 | TCK partitioned fixtures (PostgreSQL, MySQL), Spring `findAllByKeys` / `findByKey` tests (locked included), the fetch-plans page (child loads over partitioned tables) and the `byKeys` section with both tabs (CC-DOC-01) and the spike's cost guidance, `CHANGELOG.md` 0.12.0 section | `mkdocs build --strict` green; the Spring tests green |

M35.2 follows M35.1 (it reuses `KeyGroups` and the round former).

**Exit:** the M35 rows' criteria green on Tier 1 and both lines.

## 36. M36 — Nested models over declared joins → 0.13.0

Spec: D-213 to D-215, `rfc/0024` (accepted as D-213 to D-215), `rfc/0024-spike-results.md`. Part A: `@Join(entityJoin = "name")`
(R-PROC-48, `MQ3047`), `TableField#presentBy` on a joined-entity root, `propertyPath` = the `@Join` field path. Part B: a nested
model declares its own `@JoinEntity` / `@JoinSource` under `@Join` over an association, registered under the `@Join` field prefix
with a checked name map; `Row.scoped` stops at joined roots and never falls back to the root's column; the outer `query(...)`
takes the nested `SourceQuery`s (R-GEN-43); `MQ3044` narrowed, `MQ3039` walks nested joins. Part C: R-SRC-25 relaxed to chained
column anchors, creation order `MQ1911`, `MQ1912`'s message names the join. Every new type and member is `@Incubating`. Model:
`architect-review` at the gate (public API, INV-5 name-map failure, R-SRC-25); M36.1, M36.3, M36.5 and M36.6 run at `opus` / `high`.
Ships in 0.13.0; the freeze moves to M37 (then to M38, D-222, then to M39, D-231, then to M40, D-250, then to M41, D-272, then to M42, D-278, then to M43, D-284, then to M44, D-291, then to M45, D-297, then to M46, D-313, then to M47, D-323, then to M48, D-334, then to M49, D-345, then to M50, D-357, then to M51, D-359, then to M52, D-366, then to M53, D-368) and stays last.

| Slice | Content | Done when |
|---|---|---|
| M36.0 | RFC review and acceptance spike (`rfc/0024-spike-results.md`) | Done: D-213 to D-215 |
| M36.1 | `presentBy` on a joined-entity root (join name kept), `propertyPath` = the `@Join` field path | AC rows green on both lines |
| M36.2 | `@Join(entityJoin)`: annotation, R-PROC-48 / `MQ3047`, generated code, `MQ3039` over nested joins, docs | AC-PROC / AC-GEN rows green; docs build |
| M36.3 | Part B core: `Row.scoped` stopping at joined roots with the checked name map, prefixed registration, presence key added | AC rows green; a mis-mapped name fails loudly |
| M36.4 | Part B generated: the outer factory's nested `SourceQuery` parameters, `MQ3044` narrowed, TCK, docs incl. the FK-anchor note | TCK green on Tier 1 and both lines |
| M36.5 | Part C: chained column anchors in R-SRC-25, creation order `MQ1911`, `INNER`-under-`LEFT` refusal, `MQ1912` message | AC rows green on both lines; `CHANGELOG.md` 0.13.0 section |
| M36.6 | Nested `@JoinSource` under `@Join(entityJoin)`: spike first (a joined source whose `ON` reads a root-anchored entity join, both lines), a third rendering phase off the statement root, build-time `MQ1910` anchor checks, `MQ1912` for an `INNER` joined source through a `joinFilter` join (closes an existing gap), D-218 | spike green or the shape refused per D-218; AC rows green on both lines |

M36.2 follows M36.1; M36.4 follows M36.3 and M36.2; M36.5 follows M36.2; M36.6 follows M36.5.

**Exit:** the M36 rows' criteria green on Tier 1 and both lines.

## 37. M37 — Portability from recorded calls → 0.14.0

Spec: D-222 to D-224, `rfc/0025` (accepted as D-222 to D-224), `rfc/0025-spike-results.md`. Part A: a `COUNT` page's
content statement (and an `INLINE_COUNT` fallback's) checked by a second `NO_COUNT` pass, `[count]` / `[content]` /
`[keys]` / `[content+count]` lines. Part B: `CallRecorder`, `RecordedCall`, `PortabilityCheck.replay(...)` and
`leaveOut(...)`; the Spring `ModelQueryExecutorDecorator` / `ExecutorContext`; `PortabilityCheck.of(PersistenceUnitInfo,
config)`. Part C: child statements on placeholder keys, key groups as one round. Part D: the unversioned-target note
and the logging docs. Every new type and member is `@Incubating`; INV-7 and D-139's allow-list gain two not-API `jpa`
entries. Model: `architect-review` at the gate (public API, the Spring SPI, INV-7); M37.2, M37.3 and M37.5 run at
`opus` / `high`. Ships in 0.14.0; the freeze moves to M38 (then to M39, D-231, then to M40, D-250, then to M41, D-272, then to M42, D-278, then to M43, D-284, then to M44, D-291, then to M45, D-297, then to M46, D-313, then to M47, D-323, then to M48, D-334, then to M49, D-345, then to M50, D-357, then to M51, D-359, then to M52, D-366, then to M53, D-368) and stays last.

| Slice | Content | Done when |
|---|---|---|
| M37.0 | RFC review and acceptance spike (`rfc/0025-spike-results.md`) | Done: D-222 to D-224 |
| M37.1 | Part A: the proxy executor's `NO_COUNT` pass, the `INLINE_COUNT` fallback entry on D-139's allow-list, the report's line labels, R-INS-11/12 and AC-INS-12 amended | AC-INS-13 green on both lines |
| M37.2 | Part B core: `CallRecorder`, `RecordedCall` (function markers, call site, transaction state, dedup, bound, loud failures), `replay(...)`, `leaveOut(...)`, replay fidelity on the limits list | AC-INS-14 green on both lines (plain wrap) |
| M37.3 | Part B Spring: `ModelQueryExecutorDecorator`, `ExecutorContext`, lazy ordered application in the fragment factory, `LAZY` bootstrap kept | AC-SPR-22 and AC-INS-14's repository case green |
| M37.4 | `of(PersistenceUnitInfo, config)`, dropped-key listing, connection keys blanked (R-VND-20), Part D note and docs, the portability page | AC-INS-15, AC-INS-16 green; docs build |
| M37.5 | Part C: placeholder keys by declared type, key-group run, refused parent walks no children, the engine entry on the allow-list, INV-7 wording, `CHANGELOG.md` 0.14.0 section | AC-INS-17 green on Tier 1 and both lines |

M37.2 follows M37.1; M37.3 and M37.4 follow M37.2; M37.5 follows M37.1.

**Exit:** the M37 rows' criteria green on Tier 1 and both lines.

## 38. M38 — Select audit → 0.15.0

Spec: D-228 to D-232, `rfc/0026` (accepted as D-228 to D-232, Spike results). A test-time agent in a new module,
`model-query-select-audit`: rows tagged at the executor's hand-off (Part A), reads recorded by hooks installed as
each model class loads (Part B), an unselected read failing the test and a report of unread columns per call site
(Part C), the `-javaagent` setup with Maven and Gradle and a session failure when the agent is missing (Part D).
`api/16` gains R-INS-18 to R-INS-22 and AC-INS-18 to AC-INS-24; `SPEC.md` INV-7 gains the module's own clause
(D-230); `delivery/61` the module and its BOM entry. Every new type and member is `@Incubating`. Model:
`architect-review` at the gate (INV-7, the `jpa` observer type); M38.1 and M38.3 run at `opus` / `high`. Ships in
0.15.0; the freeze moves to M39 (then to M40, D-250, then to M41, D-272, then to M42, D-278, then to M43, D-284, then to M44, D-291, then to M45, D-297, then to M46, D-313, then to M47, D-323, then to M48, D-334, then to M49, D-345, then to M50, D-357, then to M51, D-359, then to M52, D-366, then to M53, D-368) and stays last. Spec rows land with the slice that implements them.

| Slice | Content | Done when |
|---|---|---|
| M38.0 | RFC review and acceptance spike (RFC 0026 Spike results) | Done: D-228 to D-232 |
| M38.1 | `jpa` observer type, its lazy lookup and the hand-off helper on every result path; the `mapReturning` `Row` read (AC-INS-24 no-op half) | AC-INS-24's no-op half green on both lines; no SQL snapshot changes |
| M38.2 | Module, shaded agent, call-site capture, tagging from `fields()`, `@Join`/`@Child` selection, the session failure | AC-INS-20, AC-INS-23, AC-INS-24 green on both lines |
| M38.3 | Load-time read hooks with superclasses and hook-missing tracking (D-232), own-`Object`-method suppression, mapping-time reads, `UnselectedColumnRead`, serializer and `ignore` rules | AC-INS-18, AC-INS-19, AC-INS-21 green on JDK 17, 21 and 25, with Mockito and a coverage agent |
| M38.4 | Report, fork files and merge; docs page with Maven and Gradle tabs; `CHANGELOG.md` 0.15.0 section | AC-INS-22 green; docs build |

M38.2 follows M38.1; M38.3 follows M38.2; M38.4 follows M38.3.

**Exit:** the M38 rows' criteria green on Tier 1 and both lines.

## 39. M39 — Element collections and maps → 0.16.0

Spec: D-245 to D-250, `rfc/0027` (accepted as D-245 to D-250, Spike results). `@ElementCollection` attributes read as
value children through `@Child(through = …)`: basic elements into `List`/`Set` fields through `ValueChildField` and
`FetchPlan#values` (Part A), embeddable elements through an `@ElementModel` (Part A), maps through `MapChildField` and
`FetchPlan#map` with the processor modelling element and map-key converters (Part B), and filter columns and `exists`
through an element collection, rendered as R-EXE-16's semi-join (Part C). `api/15` gains R-FCH-19 to R-FCH-21 and
AC-FCH rows from AC-FCH-26; R-FCH-03, -04, -14, -18, R-PROC-13, R-PROC-39, R-GEN-18 and D-46, D-209 are amended; new
codes `MQ1713`, `MQ2609`, `MQ3407`, `MQ3408`. Every new type, member and annotation is `@Incubating`. Model:
`architect-review` at the gate (public API of the value-child types and `@ElementModel`, INV-3 for converted elements
and keys, INV-5 for bag rows, R-EXE-16 over an element-collection join); M39.1, M39.2 and M39.4 run at `opus` /
`high`. Ships in 0.16.0; the freeze moves to M40 (then to M41, D-272, then to M42, D-278, then to M43, D-284, then to M44, D-291, then to M45, D-297, then to M46, D-313, then to M47, D-323, then to M48, D-334, then to M49, D-345, then to M50, D-357, then to M51, D-359, then to M52, D-366, then to M53, D-368) and stays last. Spec rows land with the slice that implements them.

| Slice | Content | Done when |
|---|---|---|
| M39.0 | RFC review and acceptance spike (RFC 0027 Spike results) | Done: D-245 to D-250 |
| M39.1 | Basic value children: `through` ending at an element collection (`MQ3406` for a to-many before it, an embedded step, a path past it, a composite parent id), `ValueChildField`, `ValueChildQuery`, `FetchPlan#values`, `List`/`Set` fields, `joinList` and `index()` order, no dedupe, `MQ1713`, `verifyMissing` refused (D-209 amended), `MQ3405` exception | value-child AC-FCH rows green on Tier 1 and both lines, converted and `NULL` elements included |
| M39.2 | `@ElementModel`: processor kind, generated columns on an engine-internal element table with no `ROOT` or `query()`, `MQ3407`, embeddable value children through `ChildField`; select audit hand-off for element-model rows | element-model AC-FCH and AC-PROC rows green on both lines |
| M39.3 | Maps: `MapChildField`, `FetchPlan#map`, `key()`/`value()` statement, `MQ2609`, `MQ3408` (entity or embeddable key, entity value naming `@Child(through) List<…>`), element and map-key converter modelling in the processor (INV-3) | map AC-FCH rows green on Tier 1 and both lines |
| M39.4 | Filters: a `@FilterColumn` path ending at an element collection, the table constant generated only for those (D-46 amended), the attribute-less `ColumnField` for a basic element, `exists` over it, R-EXE-16's "When" list; docs "Values and maps" section with JPA and Spring tabs; `CHANGELOG.md` 0.16.0 section | filter AC rows green on Tier 1 and both lines; docs build |
| M39.5 | Map child queries (gate finding, D-263): `FetchPlan.map` takes a `MapChildQuery<K, V>` (the per-parent bound and value filters when the value is an `@ElementModel`), `MapLoad` applies them; `QueryAssert.map` returns a `MapChildAssert` | map-query AC-FCH rows green on Tier 1 and both lines |

M39.2 follows M39.1; M39.3 follows M39.2; M39.4 follows M39.1; M39.5 follows M39.3 and runs inside the gate's step 1.

**Exit:** the M39 rows' criteria green on Tier 1 and both lines.

## 40. M40 — Differential tests and optimisation gates → 0.18.0

Spec: D-270, `rfc/0029` (accepted as D-270, Spike results). Each engine optimisation with a plainer path that gives
the same answer keeps that path as its reference behind a package-private per-executor switch (`EngineSwitches` in
`jpa`; a package-private `RenderOptions` field in `core` for the D-266 child key), and the TCK's `Differential` group
checks the two over a seeded generated fixture under Part B's comparison contract, with planted faults from test code
only. The JMH fetch-plan harness moves into the TCK's `-Pbenchmarks` profile and a manual `benchmarks.yml` CI job
(Part D). `delivery/60` gains the Differential table and R-QA-12 to R-QA-17, AC-QA-06 to AC-QA-10; `delivery/61`
R-REL-14 and R-REL-16 gain the optimisation lines. No public signature, `INV-*` or rendered-SQL change. The spike's
`src/main` switches are what ships; they reach `main` only through these slices. Model: `architect-review` at the gate
(INV-7 for the `core` switch and the TCK hooks, the rows-read bound against R-PAG-02 and INV-4); M40.1 runs at
`opus` / `high`. Ships in 0.18.0; the freeze moves to M41 (D-272), then to M42 (D-278), then to M43 (D-284), then to M44 (D-291), then to M45 (D-297), then to M46 (D-313), then to M47 (D-323), then to M48 (D-334), then to M49 (D-345), then to M50 (D-357), then to M51 (D-359), then to M52 (D-366), then to M53 (D-368). Spec rows land with the slice that implements them.

| Slice | Content | Done when |
|---|---|---|
| M40.0 | RFC review and acceptance spike (RFC 0029 Spike results) | Done: D-270 |
| M40.1 | Reference switches: `EngineSwitches` (per-executor final field, package-private copy factory, never static or `ThreadLocal`), the `RenderOptions` child-key switch, the TCK's same-package hooks, defaults on the optimised paths for executors built through public API; ArchUnit rules (AC-QA-10); the per-case path assertion run without switches (AC-QA-09) | AC-QA-09 and AC-QA-10 green on both lines; select audit and portability unchanged |
| M40.2 | Generated fixture: `GeneratedFixture.of(seed, scale)` over `SplittableRandom`, scales `S` and `M`, JDBC batch inserts into a database per vendor, every Part A shape, seed and scale in every failure (R-QA-13, AC-QA-08) | AC-QA-08 green on H2, PostgreSQL and MySQL; the `M` load under 10 s per vendor |
| M40.3 | Differential suite: the `Differential` group, the six optimisations' catalogues with the contract details the spike settled, owned refusals, the planted faults of Part B, the pinned regression seeds; CI per R-QA-16 (PR seeds on JDK 21 with H2 and PostgreSQL 17 under 7 minutes, release tag on all R-QA-08 targets, nightly rotating seeds); `delivery/60` §2 table and R-QA-12 to R-QA-17 | AC-QA-06 and AC-QA-07 green; each optimisation ≥ 60% on its optimised path; PR jobs within 7 minutes on the CI runners |
| M40.4 | Benchmark profile: the fetch-plan harness, `BenchmarkDatabase`, its persistence unit and the summariser move into the TCK under `-Pbenchmarks`; `benchmarks.yml` (`workflow_dispatch`, switch on vs off in one job, Welch bound for time, allocation ≤ 1.02 × reference); the `spike-rfc0019` benchmark classes dropped; R-REL-14 and R-REL-16 lines; docs (testing and contributing pages); `CHANGELOG.md` 0.18.0 section | a `benchmarks.yml` run on the branch passes the old-vs-new comparison; docs build |

M40.2 follows M40.1; M40.3 follows M40.2; M40.4 follows M40.1.

**Exit:** the M40 rows' criteria green on Tier 1 and both lines.

## 41. M41 — Entity joins on a unique non-id key → 0.18.0

Spec: D-275 to D-277, `rfc/0031` (accepted, Spike results). An entity join pairs its anchors with one unique key of
the target (`@JoinEntity.On#attribute`, `EntityJoin.onKey`/`ofKey`, `KeyOn`), found by the provider
(`ProviderSupport#uniqueKeys`, R-VND-33) or reflection, or asserted (`Uniqueness.ASSERTED`). `KeyJoinValidation`
is required on every key join: `CHECK` carries a per-row guard on bounded reads and a per-statement duplicate-key
check elsewhere (`MQ2213`), unless a per-factory catalog proof (R-VND-34, D-276) shows a unique index; `TRUST`
renders no check, warns, and has the optional `trustedKeyAudit(FIRST_USE)` scan. `api/17` gains R-SRC-26 to R-SRC-28
and AC-SRC-71 to AC-SRC-75; `vendor/40` R-VND-33 and R-VND-34; `delivery/60` §2 the proof's differential row. The
spike's `src/main` code (`spike/rfc-0031`, unpushed) is the reference; it reaches `main` only through these slices,
and the reflective `Table.uniqueKeys` read is replaced or pinned (D-277). Every new type, member and annotation
member is `@Incubating`. Model: `architect-review` at the gate (public API of `KeyOn`/`ofKey` and the annotation
members, INV-4 and INV-5 under a violated key on every paging and export path, the `VendorProfile` and
`ProviderSupport` surface, INV-6 and INV-7 for the proof and the offline seam); every slice runs at `opus` / `high`.
Ships in 0.18.0; the freeze moves to M42 (D-278), then to M43 (D-284), then to M44 (D-291), then to M45 (D-297), then to M46 (D-313), then to M47 (D-323), then to M48 (D-334), then to M49 (D-345), then to M50 (D-357), then to M51 (D-359), then to M52 (D-366), then to M53 (D-368). Spec rows land with the slice that implements them.

| Slice | Content | Done when |
|---|---|---|
| M41.0 | RFC review and acceptance spike (RFC 0031 Spike results, rounds 1 to 4) | Done: D-275 to D-278 |
| M41.1 | Key pairs and discovery: `On#attribute`, `JoinEntity#uniqueness` and `#keyValidation` (required on a key join), `Uniqueness`, `KeyJoinValidation`, `KeyOn`, `EntityJoin.onKey`/`ofKey`, `UniqueKey`, `ProviderSupport#uniqueKeys` and the Hibernate answer without the reflective `Table.uniqueKeys` read (or pinned per line), the reflection fallback (effective table, id-rooted paths, `TABLE_PER_CLASS`, `SINGLE_TABLE`), the processor's discovery and recorded origin, `MQ3046`/`MQ1911`, the inspection sentence; R-SRC-26, R-VND-33 | AC-SRC-72, the AC-PROC and AC-VND rows green on both lines |
| M41.2 | Rendering and row guard: the key `ON` on every R-SRC-24 statement; the row guard on bounded reads (pages, `first`, `one`, `byKeys`, both primary-key-first steps, child loads) with the target-side filter, aliases against the final projection, the bind charge (`MQ1307`), `DISTINCT` normalization; `MQ2213` naming join, anchor values and model key | AC-SRC-71 and the bounded-read rows of AC-SRC-73 green on Tier 1 and both lines |
| M41.3 | Statement check: the one-row check source (`count(distinct)` or grouped `exists`), the Hibernate CTE wrapper keeping generated CTE keys, counts, totals, grouped reads, `Agg.*`, `firstBy`, unbounded reads and every export page, preflight of grouped child and export statements, `MQ4014`/`MQ4015` refusals before SQL; R-SRC-27 | AC-SRC-73 green (empty result, erased only group, `NULL` tuples, `when`, filtered `LEFT`), the AC-EXE, AC-FCH and AC-AGG rows; one validation per checked join per statement in the plans |
| M41.4 | Catalog proof: `VendorProfile#keyCatalog` (PostgreSQL, MySQL), `ProviderSupport#physicalKey` and `#withReadSavepoint`, the per-factory per-mapped-key cache (negative on a failed probe, one log line, no JDBC call once answered, no cache outside a transaction); the `EngineSwitches` reference switch and the differential catalogue (D-270); the key-join benchmark routes in `-Pbenchmarks`; R-VND-34, the `CHECK` contracts in R-SRC-27 | AC-SRC-75 green; `KeyJoinJdbcCallsTest` on PostgreSQL and MySQL; differential suite green with the proof on and off |
| M41.5 | `TRUST` and the audit: no check rendered, one `WARN` per join definition instance, `DECLARED, TRUST (unguarded)` in inspection, `ModelQueryConfig#trustedKeyAudit` and the `FIRST_USE` scan, `TrustedKeyScans.offline` and its LayeringRules entry, the dry run, the starter property, AC-SRC-25's third read, the JTA note; R-SRC-28 | AC-SRC-74, the AC-SPR and AC-INS rows green on both lines |
| M41.6 | Docs (the key-join page with the cost note before the mode choice, the `CHECK` contracts, the AC-COL-15 comparison; JPA and Spring tabs per CC-DOC-01), `reference/90` texts, `CHANGELOG.md` 0.18.0 entries | docs build; AC audit green |

M41.2 follows M41.1; M41.3 follows M41.2; M41.4 and M41.5 follow M41.3; M41.6 follows M41.4 and M41.5.

**Exit:** the M41 rows' criteria green on Tier 1 and both lines.

## 42. M42 — Correlated children → 0.19.0

Spec: D-283, D-284, `rfc/0032` (accepted, Spike results). A `@Child(correlated = true)` is a generated
`CorrelatedChildField<M, C>` loaded by `FetchPlan#child(field, plan, correlation[, query])`: the correlation is a
predicate over the child's columns and lifted parent columns (`Outer`, compared through `Filters#compare`), so a
missing or misplaced one fails to compile. Each round is two JPA roots keyed on the parent root's single plain `@Id`
read raw (D-100), lifted joins `LEFT` and replaying the parent's non-parameterized `joinFilter`, deduplicated per
parent, bounded by a required `maxPerParent(n)` or `unbounded()`. `api/15` gains R-FCH-25 and AC-FCH-53, AC-FCH-56,
AC-FCH-57; `reference/90` `MQ1711` and `MQ3409` and the `MQ1309` row; `delivery/60` §2 the `CORRELATED_CHILD` row.
Parts C and D (`MULTISET`, batched values) and Part A's `ChildStrategy` surface are not adopted (D-283): the spike's
`src/main` code (`spike/rfc-0032`, unpushed) is the reference for Part B only and reaches `main` through these slices
without the C, D and strategy code. Every new type, member and annotation member is `@Incubating`. Model:
`architect-review` at the gate (the `CorrelatedChildField`/`FetchPlan#child` shape, the same-statement lift and its
refusals, the bound under every paging and export path); every slice runs at `opus` / `high` except M42.4. Ships in
0.19.0 with RFC 0033's milestone; the freeze moves to M43 (D-284), then to M44 (D-291), then to M45 (D-297), then to M46 (D-313), then to M47 (D-323), then to M48 (D-334), then to M49 (D-345), then to M50 (D-357), then to M51 (D-359), then to M52 (D-366), then to M53 (D-368). Spec rows land with the slice that implements them.

| Slice | Content | Done when |
|---|---|---|
| M42.0 | RFC review and acceptance spike (RFC 0032 Spike results, equivalence matrix) | Done: D-283, D-284 |
| M42.1 | Declaration and refusals: `Child#correlated`, the processor's `CorrelatedChildField` and `MQ3409` (`key`/`foreignKey`/`through` beside `correlated`, no single child `@PrimaryKey`, a source-rooted parent, no single plain or a derived parent `@Id`), `FetchPlan#child` correlated overloads, `ChildQuery#unbounded`, correlated fields kept out of the keyed child index; plan-build `MQ1711` (a lift off a non-plain path or a `@Join` whose `on(...)` or bound `joinFilter` reads a `QueryParam`, a lift outside the correlation, no bound, key groups), `MQ1309`, `MQ1310`, `MQ1311` | AC-FCH-56 and the AC-PROC rows green on both lines |
| M42.2 | Execution: two-root rounds (child root by reference, `p.id` selected last), the lift's same-statement mode with its own join cache, lifted joins `LEFT` with their `ON` and the parent's non-parameterized `joinFilter`, the customizer's filters then the correlation and parent keys ANDed once, the correlation's binds in the round size, per-parent dedupe, order and `maxPerParent` (`MQ2603`, repeats before dedupe), `MQ2601`, `MQ2604`; the reference path behind `EngineSwitches#correlatedChildRounds` through the correlated sub-query lift with its own parent-key bind; R-FCH-25 | AC-FCH-57 and the R-FCH-25 unit rows green on Tier 1 and both lines |
| M42.3 | Coverage: the `CORRELATED_CHILD` differential catalogue and the five planted faults (D-270), the select audit, treat checks (`MQ4016`), `ChildStatements.run`, inspection and the dry run on placeholder keys, the `page_p` benchmark route | AC-FCH-53 green; differential suite green with the switch on and off; faults caught on the PR seeds |
| M42.4 | Docs (the correlated-children page: bound choice, the second-statement limits, snapshot advice; JPA and Spring tabs per CC-DOC-01), `reference/90` texts, `CHANGELOG.md` 0.19.0 entries | docs build; AC audit green |

M42.2 follows M42.1; M42.3 follows M42.2; M42.4 follows M42.3.

**Exit:** the M42 rows' criteria green on Tier 1 and both lines.

## 43. M43 — More window functions and loaded children → 0.19.0

Spec: D-290, D-291, `rfc/0033` (accepted, Spike results). Part A adds `NTILE`, `PERCENT_RANK`, `CUME_DIST`,
`NTH_VALUE` and `LAG`/`LEAD` offsets and fallbacks to `@Window` and `WindowField` (closed typed descriptors, `Integer`
Criteria-literal terms, the fallback part of the field's identity, `MQ3032` conditions, the converter refusals
`MQ3032` and `MQ1508`, Hibernate's private `mq_ntile`). Part B adds `ChildProperty<M>` and `SelectSet#loaded`, load
marks applied by the executor through a marked `RowSelection` and outside equality, and a `Model#property` rule for
`modelquery.selectAudit.ignore` (read-time, D-240). The spike's `src/main` code (`spike/rfc-0033`, unpushed, commit
`c43d6281`) is the reference for Part A. Every new public type and member is `@Incubating`. Model: `architect-review`
at the gate (the `WindowField` withers and `@Window` members, the `ChildProperty`/`SelectSet#loaded` shape, load marks
under every paging and export path, INV-9); M43.3 runs at `opus` / `high`, the rest at the default tier. Ships in
0.19.0 with M42, released once M43 is verified; the freeze moves to M44 (D-291), then to M45 (D-297), then to M46 (D-313), then to M47 (D-323), then to M48 (D-334), then to M49 (D-345), then to M50 (D-357), then to M51 (D-359), then to M52 (D-366), then to M53 (D-368). Spec rows land with the slice that
implements them.

| Slice | Content | Done when |
|---|---|---|
| M43.0 | RFC review and acceptance spike (RFC 0033 Spike results) | Done: D-290, D-291 |
| M43.1 | Part A declaration and rendering: `WindowFunction`/`@Window` members, `MQ3032` conditions, `WindowField` withers and refusals, `WindowSpec` terms and frame rules, Hibernate rendering with `mq_ntile`, the converter refusals (`MQ3032` at compile time and in `withFallback(C)`, `MQ1508` at rendering) | AC-PROC-32 and the R-SRC-04 unit rows green on both lines |
| M43.2 | Part A coverage: TCK on Tier 1 (values against hand-written SQL, tied-order determinism, SQL snapshots per vendor), database tests for `Integer`, `Long` and `Boolean` literal fallbacks, AC-SRC-05 extended, AC-SRC-76 | AC-SRC-05 and AC-SRC-76 green on Tier 1 and both lines |
| M43.3 | Part B: `ChildProperty<M>`, `SelectSet#loaded`, executor-applied load marks through a marked `RowSelection`, `Row#loadMarks()`, the subtype adapter forwarding them, marks outside equality | AC-GEN-52 and AC-INS-28 green on both lines |
| M43.4 | Part B audit: `Model#property` in `modelquery.selectAudit.ignore` (read-time, D-240), the join-plan value/map child audit fix | AC-INS-29 and the extended AC-INS-20 green |
| M43.5 | Docs (window functions page, fetch-plan "loaded or empty?" section; JPA and Spring tabs per CC-DOC-01), `reference/90` texts, `CHANGELOG.md` 0.19.0 entries | docs build; AC audit green |

M43.2 follows M43.1; M43.3 is independent of M43.1 and M43.2; M43.4 follows M43.3; M43.5 follows M43.2 and M43.4.

**Exit:** the M43 rows' criteria green on Tier 1 and both lines.

## 44. M44 — Parameter diagnostics and source hardening → 0.20.0

Spec: D-296..D-305, `rfc/0034` (accepted, Spike results). D-298 ships separately on `main` before M44.
Model: `architect-review` at the gate (INV-4/5/6, checked trees, grouped counts and keyset expectations).
M44.3 runs at `opus` / `high`, the rest at the default tier. The freeze moves to M45 (D-297), then to M46 (D-313), then to M47 (D-323), then to M48 (D-334), then to M49 (D-345), then to M50 (D-357), then to M51 (D-359), then to M52 (D-366), then to M53 (D-368).
Spec rows land with the slice that implements them.

| Slice | Content | Done when |
|---|---|---|
| M44.0 | RFC review and acceptance spike | Done: D-296..D-305 |
| M44.1 | Part A, `MQ1512` messages, `MQ1513`, `MQ1514`, breaking notes and commit (D-305) | AC-COL-61 and AC-COL-74 green |
| M44.2 | B.3, nightly and release H2 2.2.224 leg, R-SRC-11 and AC-SRC-70 amendments for checked trees versus plain walks, `MQ4019`, oracle and discovery fixes, `vendors.md`, `vendor/41` (D-303/304) | AC-SRC-19, AC-SRC-28, AC-SRC-70 and version gates green on both lines |
| M44.3 | B.1/B.2, validated streamed count, inline window and keyset fixtures (D-299..D-302) | AC-SRC-77..80, processor refusal and PostgreSQL small-heap count green |
| M44.4 | B.4, seeded source differential catalogue and stated oracle | R-QA-12/16 green, PR or nightly per seed budget |
| M44.5 | Part C, set-operation tests and docs, `comparison.md` | AC-SRC-07 and AC-SRC-81 green, docs build |

**Exit:** the M44 rows' criteria green on Tier 1 and both Hibernate lines.

## 45. M45 — `SelectSet.orEmpty` → 0.20.0

Spec: D-310..D-313, `rfc/0035` (accepted; no spike: no execution path changes). Model: `architect-review` at the gate
(the `SelectSet#orEmpty` signatures and the `ValueChildField#isSet()` seam). Both slices at the default tier. Ships in
0.20.0 with M44; the freeze moves to M46 (D-313), then to M47 (D-323), then to M48 (D-334), then to M49 (D-345), then to M50 (D-357), then to M51 (D-359), then to M52 (D-366), then to M53 (D-368). Spec rows land with the slice that implements them.

| Slice | Content | Done when |
|---|---|---|
| M45.1 | Parts A–C in core (`orEmpty` overloads, D-311 presence-key check), `ValueChildField#isSet()` in core and the processor; core unit tests; TCK tests on every Tier-1 target; R-QRY-18, R-GEN-26 | AC-QRY-17..19 green on both lines |
| M45.2 | AC-INS-30 under the select-audit agent; docs (`models.md`, `fetch-plans.md` §Loaded or empty?, `select-audit.md`) with JPA and Spring tabs (CC-DOC-01); `CHANGELOG.md` entries | AC-INS-30 green; docs build; AC audit green |

M45.2 follows M45.1.

**Exit:** AC-QRY-17..19 green on every Tier-1 target and AC-INS-30 green under the select-audit agent
on H2, all on both Hibernate lines (D-314). Docs build and AC audit green.

## 46. M46 — Spring Data `Specification`s and request-parameter filters → 0.21.0

Spec: D-316..D-323, `rfc/0037` (accepted; spike `rfc/0037-spike-results.md`). Model: `architect-review` at the gate
(the public API, the `@EngineFacing` `JoinContext#wrap` hook, paging correctness). M46.1 at `opus` / `high`, the rest
at the default tier. Ships in 0.21.0; the freeze moves to M47 (D-323), then to M48 (D-334), then to M49 (D-345), then to M50 (D-357), then to M51 (D-359), then to M52 (D-366), then to M53 (D-368). Spec rows land with the slice that implements
them.

| Slice | Content | Done when |
|---|---|---|
| M46.1 | `JoinContext#wrap` (entity-equality correlation, `MQ1316`, `MQ1317`, the R-WRT-11 read record), `@Incubating Filters#isolated`, `TreatRenderer#treatedBranches` and its Hibernate implementation; R-SPR-19, R-SPR-20, R-FLT-32, R-FLT-05/R-FLT-11 notes | AC-SPR-23..28, AC-SPR-30, AC-SPR-31 green through `isolated` on every Tier-1 target and both lines |
| M46.2 | `SpringFilters.spec`/`direct` in `model-query-spring-data`; R-SPR-21, R-SPR-22; nightly leg on Spring Data JPA 4.0 with Hibernate 7.4 | AC-SPR-29 and the Specification forms of AC-SPR-23..25 green on both lines |
| M46.3 | `RequestFilters` and `ValueConverter` in `model-query-jpa`, `MQ1318`..`MQ1321`, `requestErrors()`; R-FLT-30, R-FLT-31 | AC-FLT-40..43 green |
| M46.4 | `SpringFilters.request` over a `ConversionService`; R-SPR-23; docs `spring-data-filters.md` (JPA and Spring tabs where runnable, CC-DOC-01), the `@ControllerAdvice` sample and the bracket-encoding note; `CHANGELOG.md` entries | AC-SPR-32 green; docs build; AC audit green |

M46.2 follows M46.1; M46.4 follows M46.3.

**Exit:** the M46 rows' criteria green on Tier 1 and both Hibernate lines.

## 47. M47 — GraphQL adapter → 0.21.0

Spec: D-327..D-334, `rfc/0038` (accepted; spike `rfc/0038-spike-results.md`). Model: `architect-review` at the gate
(the new module boundary and INV-7, the `@Incubating` surface, row-cursor positioning under R-PAG-28). M47.1 at
`opus` / `high`, M47.2 and M47.3 at `sonnet` / `high`, M47.4 at the default tier. Ships in 0.21.0 with M46 (D-334);
the freeze moves to M48 (D-334), then to M49 (D-345), then to M50 (D-357), then to M51 (D-359), then to M52 (D-366), then to M53 (D-368). Spec rows land with the slice that implements them; `integration/51-graphql.md` is created by
M47.2.

| Slice | Content | Done when |
|---|---|---|
| M47.1 | `@Incubating KeysetSpec#withRowCursors()` and `KeysetSlice#cursors()`, per-row encoding in `Keyset` before mapping; R-PAG-28; `@Incubating RequestFilters#bindValues` with `and`/`or`/`not` groups, R-FLT-33; `MQ1322`, `MQ1323`, `MQ4020` in `MqCode` and `reference/90` | the engine side of AC-GQL-07 (composite and hidden order keys), AC-GQL-11, AC-GQL-12 through `bindValues` green on every Tier-1 target and both lines |
| M47.2 | New module `model-query-graphql` (POM, BOM, `delivery/61`, INV-7, ArchUnit R-GQL-09), `GraphQlModel` `of`/`child`/`scalar`/`select`/`check`; `integration/51-graphql.md` with R-GQL-01..03, R-GQL-09..11; `SPEC.md` routing and the `GQL` area | AC-GQL-01..05 green on both lines |
| M47.3 | `connection`, `GraphQlConnection`, R-GQL-04..07; `ModelQueryGraphQlErrors`, R-GQL-08 | AC-GQL-06..10, AC-GQL-13 green on every Tier-1 target and both lines |
| M47.4 | Docs `graphql.md` (plain graphql-java and Spring for GraphQL tabs, CC-DOC-01, R-GQL-12), `comparison.md` GraphQL row, a `samples/` GraphQL app; the Spring for GraphQL nightly leg; `CHANGELOG.md` entries | AC-GQL-14 green in the nightly; docs build; AC audit green |

M47.2 follows M47.1; M47.3 follows M47.2; M47.4 follows M47.3.

**Exit:** the M47 rows' criteria green on Tier 1 and both Hibernate lines.

## 48. M48 — The first n children per parent → 0.21.0

Spec: D-341..D-345, `rfc/0039` (accepted; spike `rfc/0039-spike-results.md`, first run and re-spike). Model:
`architect-review` at the gate (the ranked round's paging correctness and bind sizing, the `ChildQuery` public API, the
GraphQL amendment of D-329). M48.2 and M48.3 at `opus` / `high`, the rest at the default tier. Ships in 0.21.0 with
M46 and M47 (D-345); the freeze moves to M49, then to M50 (D-357), then to M51 (D-359), then to M52 (D-366), then to M53 (D-368). Spec rows land with the slice that implements them; R-FCH-27 and
AC-FCH-59..62, AC-GQL-17/18 take their numbers in slice order.

| Slice | Content | Done when |
|---|---|---|
| M48.1 | `@Incubating ChildQuery#firstPerParent(n)`, the bound replacement rules with `maxPerParent` and `unbounded`, `MQ2001` below 1, the inspection read and `ChildAssert` | AC-FCH-59 green on every Tier-1 target and both lines |
| M48.2 | The ranked round for keyed and `through` children, bind accounting and the one-key check; `MQ1715`, `MQ4014`, `MQ4015`; the statement's SQL per vendor | AC-FCH-60, AC-FCH-61 for keyed and `through` children green on every Tier-1 target and both lines |
| M48.3 | Correlated children and key groups (the two-root round, the per-parent reference); the portability dry run | AC-FCH-60, AC-FCH-61 for correlated children and key groups green on every Tier-1 target and both lines |
| M48.4 | The `FIRST_PER_PARENT` differential case and its planted faults; docs (plain JPA and Spring tabs, CC-DOC-01); `CHANGELOG.md` entries | AC-FCH-62 green; docs build; AC audit green |
| M48.5 | GraphQL `first` on child list fields; `check` accepts `first: Int` and `Int!` only | AC-GQL-17, AC-GQL-18 green on Tier 1 and both lines |

M48.2 follows M48.1; M48.3 follows M48.2; M48.4 follows M48.3; M48.5 follows M48.1 and M48.2.

**Exit:** the M48 rows' criteria green on Tier 1 and both Hibernate lines.

## 49. M49 — Entity joins on keyed child models → 0.21.0

Spec: D-356 as amended by D-358, D-357. The processor accepts keyed and `through` children over models with
`@JoinEntity`. It still reports `MQ3039` for generated correlated children over those models.
Tier: M49.1 at `sonnet` / `high`, M49.2 at the default tier; the gate runs a
code review, no `architect-review`. Ships in 0.21.0 with M46, M47 and M48, released once M49 is verified; the freeze
moves to M50 (D-357), then to M51 (D-359), then to M52 (D-366), then to M53 (D-368). Spec rows land with the slice that implements them; new AC rows take their numbers in slice
order. Fixtures use neutral models (an `Order` parent, `OrderLine` children with one-to-one detail tables joined by
`@JoinEntity` on a unique `line_id` column).

| Slice | Content | Done when |
|---|---|---|
| M49.1 | `ChildChecks` narrowed: a keyed `@Child` whose child model declares `@JoinEntity` (root, `@Join(entityJoin)` fields, column-anchored, chained and `when` forms), directly or in a nested `@Join` model, is generated, and so is a `through` child (D-358); a correlated child over such a model and any source join stay `MQ3039`, each message naming the child kind; hand-written `through` and correlated children keep loading with entity joins (D-358); spec rows (R-PROC-44, the `@Child` rules, `MQ3039`, AC-PROC-52 amended, new AC rows); TCK: keyed child loads with `LEFT` and `INNER` entity joins, `TRUST` and checked key validation (a duplicate joined row fails, never multiplies children), a nested `@Join` model with its own entity join | processor tests and the new AC rows green on every Tier-1 target and both lines |
| M49.2 | The rest of the child-load surface over an entity-joined child: `firstPerParent`, child key groups, the portability dry run, GraphQL child fields; docs (plain JPA and Spring tabs, CC-DOC-01); `CHANGELOG.md` 0.21.0 entry; `M49` in the AC audit's started scope | the M49.2 AC rows green on Tier 1 and both lines; docs build; AC audit green |

M49.2 follows M49.1.

**Exit:** the M49 rows' criteria green on Tier 1 and both Hibernate lines.

## 50. M50 — Startup cost measured, and JSON that skips unselected fields → 0.22.0

Spec: RFC 0040 (`rfc/0040-startup-cost-and-selection-aware-json.md`, results `rfc/0040-spike-results.md`), D-352 to
D-355, D-359. Part A ships a manual `startup` benchmark route and a docs section with the measured figures (R-QA-18);
Part B ships `model-query-jackson`, a Jackson 2 and a Jackson 3 module that skip unselected properties and unloaded
children (`integration/52`, new). Tier: default (`sonnet` / `medium`) for every slice. Model: the gate runs an
`architect-review` of the new `@Incubating` surface (the `FieldIndex` additions, the module API, INV-7) before its code
review. Ships in 0.22.0 with M51 and M52, released once M52 is
verified (D-368); the freeze moves to M51 (D-359), then to M52 (D-366), then to M53 (D-368). The spike's code on local `spike/rfc-0040` is a reference, not a merge source. Spec rows
land with the slice that implements them; new AC rows take their numbers in slice order. Fixtures use neutral models
(`Book`, `Author`, `Review`).

| Slice | Content | Done when |
|---|---|---|
| M50.1 | Part A: the `startup` benchmark route in the TCK's benchmark sources, its model generator (N root definitions over 20 entities), `run-startup.sh` and `summarize_startup.py`, the `benchmarks.yml` route, R-QA-18 and its AC-QA (the route validates its fixture paths and cold/warm boundaries before timing); a docs "Startup cost" section with D-352's figures and causes | the AC-QA row green; a smoke run of the route at N = 10; docs build |
| M50.2 | `FieldIndex` gains `model()`, `selectedMember()`, `selectedIn(M)`, `nestedIndex(String)`, `correlatedChild(String)` and the builder methods, generated by the processor (R-GEN-32, nested-index suppliers, the `VarHandle` reader for a setter-only class); `model-query-jackson` with the Jackson 2 module, R-JSN-01 to R-JSN-07 and the supported boundary; INV-7, ArchUnit and `delivery/61` (artifact, BOM, publishing, `reproducible_build.py`); TCK AC-JSN-01 to AC-JSN-06 and AC-JSN-08 on Jackson 2 | the M50.2 AC rows green on both Hibernate lines; `LayeringTest` green |
| M50.3 | The Jackson 3 module and its tests; AC-JSN-07: the dependency-isolation smoke tests (Jackson 2 only, 3 only, both), the JPMS access test (`opens` or a getter), `samples/spring-boot` on Boot 3.4 and under the Boot 4 profile; the "JSON output" docs page (plain JPA and Spring tabs, CC-DOC-01) with claim 3's figures; `CHANGELOG.md` 0.22.0 entry; `M50` in the AC audit's started scope | the M50.3 AC rows green; docs build; AC audit green |

M50.2 follows M50.1; M50.3 follows M50.2.

**Exit:** the M50 rows' criteria green on Tier 1 and both Hibernate lines.

## 51. M51 — Entity joins on generated correlated children → 0.22.0

Spec: D-366, D-367. The processor accepts a generated correlated child over a model with `@JoinEntity`, as D-356 and
D-358 did for keyed and `through` children, and `FieldIndex.only(...)` keeps a named correlated child. Tier: default
(`sonnet` / `medium`) for both slices; the gate runs a code review, no `architect-review`. Ships in 0.22.0 with M50 and M52,
released once M52 is verified (D-368); the freeze moves to M52 (D-366), then to M53 (D-368). Spec rows land with the slice that implements them; new
AC rows take their numbers in slice order. Fixtures use neutral models (an `Order` parent, `OrderLine` children with
one-to-one detail tables joined by `@JoinEntity` on a unique `line_id` column).

| Slice | Content | Done when |
|---|---|---|
| M51.1 | The correlated branch of the entity-join check in `ChildChecks` removed: a `@Child(correlated = true)` whose child model declares `@JoinEntity` (root, `@Join(entityJoin)` fields, column-anchored, chained and `when` forms), directly or in a nested `@Join` model, is generated; source roots and source joins stay `MQ3039`; spec rows (R-PROC-39, R-PROC-44, `MQ3039`, R-SRC-10 and the lines beside it, `api/18`, AC-PROC-52 amended, new AC rows); TCK: plain correlated loads with `LEFT` and `INNER` entity joins, `TRUST` and checked key validation (a duplicate joined row fails, never multiplies children), a nested model's own entity join, `firstPerParent`, the portability dry run; child key groups stay `MQ1711` | processor tests and the new AC rows green on every Tier-1 target and both lines |
| M51.2 | `FieldIndex.only(names)` accepts correlated child names and keeps their nested index; `@Incubating` `correlatedNames()`, listed in the `MQ1105` message; `names()` and `resolve` unchanged; R-COL-24 and R-GEN-32 agree; docs for both slices (plain JPA and Spring tabs, CC-DOC-01); `CHANGELOG.md`; `M51` in the AC audit's started scope | the M51.2 AC rows green; docs build; AC audit green |

M51.2 follows M51.1. If a ranked correlated load over an entity join misbehaves in M51.1, stop for an
`architect-review` before changing the executor.

**Exit:** the M51 rows' criteria green on Tier 1 and both Hibernate lines.

## 52. M52 — Hardening before the freeze → 0.22.0

Spec: D-368..D-389. A review of the code base found places that lose or change data without a message, or accept a shape
they cannot serve. M52 fixes them before the public API freezes. Tier: default (`sonnet` / `medium`); slices marked
`opus` / `high` run there. The gate runs an `architect-review` (paging, public API, INV-7). M50, M51 and M52 release
together as 0.22.0 once M52 is verified; the freeze moves to M53 (D-368).

Nearly every finding comes from reading the code, so each slice starts from a failing test, and a finding that does not
reproduce ends as "no change". Spec rows land with their slice; new AC rows take their numbers in slice order. New codes:
`MQ1211`, `MQ1324`, `MQ2216`, `MQ3048`, `MQ4021`. Fixtures use neutral models.

A finding keeps the id given here, with its meaning in brackets.

| Slice | Content | Done when |
|---|---|---|
| M52.1 Export duplicates and executor caches (`opus` / `high`) | A-H1 (export drops a non-adjacent duplicate key), A-M1 (unsynchronized audit cache), A-M2 (untested primary-key-first boundary dedupe), A-L1 (first-run checks global to the JVM), A-L2 (array group keys compared by identity), 2-L2 (bind limit untested with padding on) | A non-adjacent duplicate on one export page is `MQ2213` before the sink, for offset, primary-key-first and keyset; a shifted row past the threshold is exported once; padding-on chunks stay within the limit |
| M52.2 Returning and conflict writes in Hibernate (`opus` / `high`) | 6-H1 (returning delete removes soft-delete rows), 6-M1 (returning delete leaves collection rows), 6-L3 (checked-SQL cache grows without bound), 2-L4 (conflict literal quoting ignores backslashes) | `@SoftDelete` and collection-owning roots are `MQ4011` with no statement and no flush; plain `delete` on `@SoftDelete` flags rows; the first-use set stays bounded |
| M52.3 Model fields the processor misses | 1-H1 (inherited fields silently not columns), 1-M1 (NULL into a primitive field), 1-L3 (composite key is an untyped list) | `MQ3048`, widened `MQ3009` and `MQ2216` tested; QModel goldens regenerated once |
| M52.4 Request filters and cursors | 3-H1 (filter named like a paging key dropped), 9-M2 (unbounded client numbers), 3-M4 (dates read by locale) | `MQ1324` at the first bind; oversized numbers refused before the driver; ISO dates bind alike in two locales |
| M52.5 Select audit | 3-H2 (reads inside computed getters unseen), 12-M2 (non-public model with a selected `@Join` fails), 12-L1 (unhooked model reported as unread), 12-L4 (merged report splits names on commas), 3-L5 (spec and docs differ on blind spots) | A computed getter's unselected read throws; package-private models are audited; the report does not call an unhooked model's columns unread |
| M52.6 Hibernate boot and provider edges | 12-M1 (unique functional index fails boot), 6-L2 (missing internal not coded), 2-L1 (bind-count mirrors pinned on two lines only), 2-L5 (unrun key probe cached as failed), 2-L3 (wire-compatible database taken for PostgreSQL), A-L3 (bind limit assumes a driver version) | A unit with a unique functional index boots on both lines; a missing internal is `MQ4014`; a probe that did not run is not cached |
| M52.7 Counts, streams and `first` (`opus` / `high`) | 9-M1 (totals ignore `DISTINCT`), 9-L1 (stream timeout not translated), 9-L2 (`first` leaves its order open) | `count(q)` equals `list(q).size()` for keyless `DISTINCT` in every `CountMode`; a stream timeout is `QueryTimeoutException`; `first` equals the offset page's first row |
| M52.8 Ranked children and fetch checks (`opus` / `high`) | 2-M1 (text-backed parent keys lose child rows), 2-M2 (unselected order term fails in the database), 7-M1 (entity-join key column gives a misleading `MQ1003`) | Unsafe keys and unselected order terms are `MQ1715` even for an empty page and in the dry run; a plan keyed on an entity-join column runs on every vendor |
| M52.9 Stored form, core (`opus` / `high`) | 8-M2 (column comparisons accept different converters), 11-M2 (insert-select copies compare Java types only), and the hand-written half of 4-M2 (join pairs compare Java types only) | One predicate used by comparisons, copies, `SourceJoin` and `EntityJoin`; an unseen mapping still passes |
| M52.10 Stored form and deferral, processor | 4-M1 (generated source root not deferred), 4-M2 (join pairs compare Java types only), 4-M4 (`shape` crashes the processor), 13-L1 (self-naming join source overflows the stack) | `MQ3044`, `MQ3046` and `MQ3034` for differing storage; no stack overflow or NPE; four deferral cases generate correct code |
| M52.11 Treated paths (`opus` / `high`) | 10-M1 (joined source bodies not scanned for treats), 10-M2 (treat of an entity-join root), 10-L1 (uncoded exception over nested sources), 6-L1 (hierarchy checks read annotations only) | A treated aggregate in a joined source is `MQ4016`; `treat` on an entity-join root is `MQ1106`; an `orm.xml` hierarchy with a null discriminator is refused |
| M52.12 Source keys and windows (`opus` / `high`) | 11-M1 (`firstBy` over a non-unique source), 10-L2 (hand-built source keys trusted), 10-L3 (discriminator filter resolves an entity attribute), 10-L4 (audit scans once per filter value), 11-L1 (hand-written window result type unchecked) | `firstBy` and order-sensitive windows over a non-unique source are refused; 1,000 filter values cause one audit scan |
| M52.13 Change-set validation | 5-M1 (grouped constraints never checked), 5-M2 (the application's `Validator` unused) | A grouped constraint is reported in its group; a starter test sees the context's `Validator`; two contexts stay separate |
| M52.14 Bound values and scratch builds | 8-M1 (raw operands inlined as literals), 8-L1 (always-true `or` leaves parameters), 8-L2 (`java.time` enums pass the value rule), 8-L3 (renamed lifted column loses the lift), 8-L4 (untested null-safe bind), 7-L1 (scratch probe adds real joins) | No marker value reaches SQL text in inline mode; no extra join below an entity join; default-mode SQL changes only for 7-L1 |
| M52.24 To-one below an entity join in a semi-join (`opus` / `high`) | A filter-only to-many `where` moved into `EXISTS` (R-EXE-16) renders a `LEFT` to-one below an entity join as an inner join, so a row whose to-one is null is lost without an error | The rows equal the plain join's on both Hibernate lines and every vendor, for `list`, count, paging, export, update and delete; other semi-joins keep their SQL |
| M52.25 Sub-queries reading a to-one below an entity join (`opus` / `high`) | `exists(path)`/`notExists(path)` whose path starts below an entity join, and an `INNER` to-one below one that a nested sub-query reads, put an inner join on the statement, so rows are lost without an error, with and without a semi-join; the per-parent reference of a correlated child loses the same rows when its correlation joins no collection | The rows equal native SQL's on both Hibernate lines and every vendor, under `or`, `not` and `notExists` too, for reads, counts, paging and export; other sub-queries keep their SQL |
| M52.26 Lifted columns and a repeated `exists` path (`opus` / `high`) | `outer.column(...)` on a column of the entity join itself throws `ClassCastException` on Hibernate 6.6 when the joined entity is the query's root type, and runs on 7.4 with rows nobody checked; a lifted path declared `RIGHT` from the query root loses rows without an error; an `exists` nested on exactly the enclosing path that filters on an embeddable's attribute is invalid SQL | The lift of an entity join's own column is `MQ1311` on both lines, by definition (R-FLT-17); a lifted `RIGHT` path is read as `LEFT` from every root; the nested `exists` returns native SQL's rows; both Hibernate lines and every vendor; other sub-queries keep their SQL |
| M52.27 A built statement gains no join (`opus` / `high`) | A count, page or export check resolves columns again after the build and can add a join `list` does not have; the treated-root count keeps its own copy of the reads; three lifts still depend on which term resolves first (D-406) | Creating a join or treat after the build throws, except through one named extension; the treated-root count's row-changing joins are a subset of `list`'s; no result depends on term order; D-407 |
| M52.28 Every read agrees, by enumeration (`opus` / `high`) | No test combines join types with the places a path is read, and none finds a wrong `list` | Every combination of path kind, join type, depth and two reading sites returns the same rows by every read and holds the listed relations; run on the code before M52.24 to M52.26, it finds their defects |
| M52.15 Write guards (`opus` / `high`) | 5-L1 (conflict keys compared before conversion), 5-L2 (one foreign key set twice), 5-L3 (NULL `@Version` stays NULL), 9-L3 (`Date` assignment refused) | Converted duplicate keys are `MQ1808`; one foreign key set twice is refused; `Date` assignments run through every write path |
| M52.34 `doUpdate` paths across an association (`opus` / `high`) | A `doUpdate` assignment whose path crosses an association writes the root's own column of the same name: a to-one mapped by `referencedColumnName` to a non-id column overwrites the row's id, `parent.status` overwrites `status`; the guard of M52.15 misses such a to-one too | No `doUpdate` writes a column it does not name; what cannot be written is refused by a code before any statement, on both lines and every vendor |
| M52.35 To-ones written by id (`opus` / `high`) | A to-one inside an embeddable, or one with an `@IdClass` target, written by id fails with an uncoded provider error or a `NullPointerException` | Each write path either stores the right key or is refused by a code before any statement |
| M52.36 Foreign keys the provider joins or cannot place (`opus` / `high`) | `isNull(toOne)` in a bulk update or delete misses the rows with a null key where the target is `@SoftDelete` (7.4: `@SQLRestriction`); `setFromRow` of an entity-typed to-one in an embeddable under a `where` is a raw `ClassCastException` on MySQL; four copies and writes of D-422's "Not covered" store a wrong key or refuse a right one | No bulk write misses such a row; each of the others stores the right key or is refused by a code before any statement; a plain to-one of a `JOINED` parent is copied again |
| M52.29 `Date` model columns on Hibernate 7.4 (`opus` / `high`) | Insert-values into a `DATE` or `TIME` attribute declared `java.util.Date` fails with an uncoded error; `ModelUpdate.set` on a `TIME` one can store an hour off | Every write path stores the same value on both lines, in a time zone whose offset has changed since 1970 |
| M52.30 Chunked delete over a `RIGHT` path (`opus` / `high`) | A chunked `ModelDelete` whose own filter reads a `RIGHT` path can fail with `MQ2201` after it deleted rows: the join adds a row without a key, which the next key select reads | The delete ends normally with exactly the matching rows gone, chunked or not; the update and key-first paths are checked for the same |
| M52.31 A condition lost in a nested `exists` (`opus` / `high`) | Defect 1 of D-419: a custom predicate inside a to-many `exists` that reads an `INNER` to-one of the root loses its `on(...)` | `list` and every other read return the right rows; `losesCondition` is gone from the enumeration |
| M52.32 Rows a `RIGHT` join adds, and one to a treat on `JOINED` (`opus` / `high`; M52.33 is merged into it) | Defects 2, 4 and 5 of D-419: rows of another subtype are kept; a step joined twice beside a lift gives a wrong value; the semi-join of an `or` beside a to-many column drops an added row | Refusals only: the treat is `MQ4016`, the other two are refused by a code before any statement, with a message that says to declare the step `LEFT`; the three rules in the enumeration become exact counts of refusals |
| M52.37 The width of a foreign key (`opus` / `high`) | The engine counts the columns of a to-one's foreign key from annotations and the JPA metamodel, which miss a type variable's target, a generic id, a to-one inside an id and an `@AssociationOverride` | `ProviderSupport` reports the number of columns, no answer by default; `ForeignKeyLookup` carries it. A test compares it with the mapped columns for every shape. No write changes yet |
| M52.38 `lockKeys()` over an outer join (`opus` / `high`) | A key select with a `LEFT` or `RIGHT` join sends no lock clause on PostgreSQL (both lines) and on H2 with 7.4, so `lockKeys()` locks nothing, against R-WRT-11 | Where the database can lock the root's rows the statement does, proven by a concurrent change that waits; elsewhere the write is refused before any statement |
| M52.40 A bulk delete that reads the owner's own collection (`opus` / `high`) | Hibernate removes an element collection's or a join table's rows first, then runs the filter again to delete the owners. A bulk delete with `exists(...)` on that collection, locked bulk chunks included, removes the collection rows, deletes no owner and returns 0, on H2 and PostgreSQL with both lines | The delete removes exactly the rows `list` returns, with their collection rows, on every vendor and both lines, by keys selected first; a form that cannot is refused by a code before any statement |
| M52.42 Refuse a multi-table delete whose mapping reads its own tables (`opus` / `high`) | Hibernate adds the root's `@SQLRestriction` and `@DiscriminatorFormula` to every statement, a delete by key included. When one holds a sub-query on a table the delete empties first, the delete returns 0, the owner stays and its collection rows are gone, even with a filter on a plain column. A root id with an opaque read has the same risk | Such a bulk delete is refused by a code before any statement, and the message names `throughEntities()`. A delete on one table, and a restriction with no sub-query, run as today |
| M52.43 Refuse an array-typed id in a write (`opus` / `high`) | Reads refuse an array-typed key (`MQ1206`, R-QRY-12), writes accept it and compare such ids by identity, so a repeated key is written twice | A write by keys, chunked or not, on an entity whose id has a type the reads refuse is refused by `MQ1206` before any statement |
| M52.44 Refuse a treated column that a class in between declares (`opus` / `high`) | Hibernate restricts a treat to the subtype only for the subtype's own columns and the root class's. A column of an entity between them shows other types' values, from a treated root on every strategy and through a `LEFT` treat on `JOINED`, in selections, filters and counts. D-407 closed this for embeddables only. On `JOINED` a `LEFT` treat's selected root-class column fails with an SQL error and no code | A treated column is admitted only where its declaring class is measured, else `MQ4016` before any statement (R-ERR-06); a treat that would hide rows another use of the same join needs is refused too, even where the data makes it right today (D-432). Tests take every column from the mapping, with its declaring class, and compare with rows computed in plain Java. A list states each way a read can vary as tested, refused or untested |
| M52.46 A count beside a `RIGHT` join and a treat (`opus` / `high`) | `count(root.id)` skips the rows a `RIGHT` join adds without a root, so a total can be lower than the rows its list returns when a treat stands beside the join | Measured first over both Hibernate lines, and the owner picks the rule from the counts; then a total equals its list's rows, or the query is refused by a code before any statement |
| M52.47 Copies of a to-one (`opus` / `high`) | On Hibernate 6.6 a `setFromRow` or `setExpression` of such a to-one, in a `doUpdate` or a bulk update, writes the first key column into each | Refusal only: a copy as one expression runs only where the provider reports one key column; else `MQ1804` or `MQ1609` before any statement, alike on both lines |
| M52.48 Values of a to-one (`opus` / `high`) | A value whose column is declared as `Object` splits into no parts: an insert stores `NULL` keys, a `doUpdate` on Hibernate 7.4 writes nothing. A `where` that reads such a to-one counts it as one column. A `set` stores a `NULL` key where the foreign key references other attributes than the target's id, and a wrong key for a key part whose own target is `@SoftDelete`. On Hibernate 7.4 a `set` or `setNull` of a composite-key to-one inside a JSON column corrupts the document | Value writes are measured first over what the key references. A value must account for each key column the provider reports, or is refused before any statement; the `where` rule of R-WRT-34 uses the reported count. A `set` or `setNull` of a composite-key to-one below a JSON column is refused; one with a single key column stays |
| M52.53 Trial: prove a write in its statement (`opus` / `high`) | The engine predicts which columns the provider assigns and which values it binds, and each wrong prediction was one of D-420 to D-434 | Test code only. Each probed write is translated without running it, and its columns and bound keys are compared with what runs, on both lines. The pass marks are set beforehand (note below). The owner sees the result before anything is built. **Result: mark 3b failed, the design is dropped** (note below) |
| M52.52 Entities nested in a value (`opus` / `high`) | The value check of M52.48 looks at the to-one that is written. One inside the target's id, or inside an embeddable written whole, stores a `NULL` key from an unloaded reference or an instance with only its id set; so may an id-only instance given for a key of one column that references another attribute | A to-one runs only when the entity given holds a value for every attribute its key references, at any depth, checked before any statement. Detached and fully set transient entities then run, which M52.48 refuses. Taken in by M52.50 |
| M52.49 Writes to a JSON or struct embeddable (`opus` / `high`) | An insert target below a JSON column is rendered as the whole column, and an embeddable stored as one JSON or struct column and written as one value binds only its first member. H2 stores both without an error on Hibernate 7.4, MySQL the second | Refusal only: both are refused by a code before any statement, alike on both lines. Updates member by member and members of a struct stay. The guide says that H2 reads a `byte[]` member of a JSON document wrongly. Taken in by M52.50 |
| M52.51 Copies of an incoming row's array, JSON or serialized value (`opus` / `high`) | On H2 a `doUpdate` with `setFromRow` or `setExpression` of such a column stores a corrupted value: `{"b","c"}` becomes one element, `"[b, c]"` | PostgreSQL and MySQL are measured first, on both lines. Such a copy is refused by a code before any statement where the database stores a wrong value; every stored value is read by native SQL |
| M52.50 Writes pass one gate of asked mapping facts (`opus` / `high`; built as M52.54 to M52.59) | Each check works out what Hibernate will do instead of asking for the fact it acts on, and where no check exists the write runs: D-420 to D-423, D-433, M52.49, M52.52, and an insert into a `TABLE_PER_CLASS` parent with subclasses, which on Hibernate 7.4 stores only the id on H2 and MySQL and reports success | INV-11, for writes only. Today's checks on values and types stay. Each write passes one gate before any statement: the provider reports mapping facts, and one table in `core` says for each fact and form that the write runs, is refused with a text, or runs with a side effect the guide documents. Skip a fact without an entry and apply the remaining checks. Facts may differ by provider line and storage. The list of safe writes measured first is not adopted (note below) |
| M52.54 The gate, and roots in several tables (`opus` / `high`) | `HibernateInsertSupport.target` tests for two kinds of root, where Hibernate asks whether it writes several tables, which is also true for a `TABLE_PER_CLASS` parent with subclasses | INV-11 and the principle below go into the spec with their decision. One `@Incubating` method on `ProviderSupport` reports the facts of a write, as kinds of an enum in `core`; the gate asks it once per write, for every form. First fact: the root is written through several tables, which refuses inserts and upserts. Second fact: the target is abstract, which refuses inserts, upserts and `persist`. Tests cover row inserts, insert-select and upserts on H2, PostgreSQL and MySQL, both lines |
| M52.55 What a value holds (`opus` / `high`; takes in M52.52) | An entity without an id, or one that does not hold what its key references, stores `NULL` | An entity value runs only when it holds a value for every attribute its key references, at any depth. What an expression returns moved to M52.61. `persist` is measured and brought to the owner before any refusal there |
| M52.61 What a statement assigns to a key (not in 0.22.0) | An expression can give a foreign key column another attribute than the one it references, or an entity that does not hold it, and stores a wrong or `NULL` key, as plain Hibernate does | Left to the provider and documented. Reopened only when a user meets it; it then starts with the trial of reading the provider's own translation |
| M52.62 Write checks that only warn (`opus` / `high`) | An application that meets a write refusal on an upgrade has no way to go on | One application-wide setting, `fail` by default or `warn`, on the executor and as a Spring property, like the keyset null-keys option. `warn` logs the code, the attribute and the rewrite once per write definition, never the value, and runs the statement the provider would have run. It covers only refusals of writes the provider would run and store wrong; a write that can't be built and the paging and export checks always fail. No setting per write. Every refusal it covers says, in this order: the attribute, what would be stored wrong and why, the rewrite that works, and how to let it run with a warning, naming the setting and that the wrong value is then stored. A refusal it doesn't cover never names the setting. The ending comes from one place, and a test checks it for every covered code; the diagnostics page says per code whether `warn` applies |
| M52.63 No answer is not a refusal (`opus` / `high`) | INV-11, R-WRT-54 and D-435 refuse a write when the provider can't tell, which blocks right writes | The refusal rule replaces them as a decision. Without an answer the write runs, or the older check of a known defect decides. A coded error for a write that always fails stays. Keep the older check for an entity path past a to-one until M52.67 |
| M52.67 Insert paths past a to-one (`opus` / `high`) | An insert of `coded.order.id`, where `order` references a code, stores the value as the root's generated id and leaves the key `NULL`. The provider gives one answer for paths stored right and wrong, so the engine guesses | The provider module reports which column of the root a path writes. Inserts and `doUpdate` run when it is the foreign key's column and are refused when it is not. The right paths refused today run |
| M52.64 Refusals per Hibernate line and storage (`opus` / `high`) | Inserts into a `TABLE_PER_CLASS` parent or an abstract entity, copies of a key of several columns and composite keys inside JSON are refused on lines and databases that store them right | Each is refused only where a test shows the wrong row. Whether Hibernate's insert strategy tells the `TABLE_PER_CLASS` cases apart is tested first |
| M52.65 Refusals of filters and copies (`opus` / `high`; takes in M52.43) | `deleteReturning` with a collection table, `setFromRow` under a `where`, filters on a soft-deleted target, `map` between columns or to-ones, type-variable paths and an inserted `null` through `Object` are refused where they are right. A `setFromRow` under a `where` on a to-one past another may fail without a code on MySQL (by reading, to be measured). Key copies are judged by the mapping, not by what is copied (D-440): right copies of several columns are refused, and copies between keys that reference different attributes, copies that join past a NULL source, keys sharing a column on MySQL and unsaved entities store a wrong key | Dropped or narrowed to the forms known to go wrong, each with a test of the rows (reverses D-371). A `doUpdate` condition that reads a to-one of several columns it also assigns is refused only on databases that read the new value. Array keys are compared by content instead of refused. First a decision says what a right key copy is. Then the translated statement is compared before the flush, for one column too (owner, 2027-01-01) |
| M52.68 Constants of an insert-select, and inserts that fail without a code (`opus` / `high`) | An insert-select binds a `set` constant by its Java class: a column with `@Convert` stores the unconverted value without an error, a `Long` through an `Object` column can store a wrong key, and an embeddable fails without a code. So does `map` onto a to-one past another, and every insert into a root whose only id is a to-one without `@IdClass` | A constant is bound by the column's mapping and stores what an insert of values stores, on every database. What the provider can't bind or insert is refused by a code. Each cause is measured over all column kinds first |
| M52.66 Refusals of reads, counts and exports (`opus` / `high`) | The refusals of treated columns, joins in `exists`, `RIGHT` joins, unlike column pairs and sources without a proven key also stop right queries, and filters of bulk writes | Reviewed against the same rule after the write slices, and brought to the owner before any change. A check that prevents missing or repeated rows stays |
| M52.56 Documents, and assignments dropped through entities (`opus` / `high`; takes in M52.49) | See M52.49; an insert into a plain member or a to-one of a JSON embeddable stores the value as the whole document on H2 with 7.4; and `throughEntities()` reports success for an assignment to a column that is not updatable or to the inverse side, and writes nothing. A write of a nested embeddable in a document, or of a member or to-one below it, can replace the other members or the whole document (D-440) | All are refused by a code before any statement |
| M52.57 Mapping features a write skips (`opus` / `high`) | Bulk writes and upserts bypass write expressions, accessors, custom SQL, immutability, history rows, restrictions and generated values without a word | The principle below, one entry and one text per kind. A persister, attribute mapping, id mapping or converter class the module does not know is refused. A test fails when a kind has no text, spec row or fixture. Two kinds found while reviewing M52.54: `persist` of a class with `@DiscriminatorValue("not null")` stores a row that is not of that class, and every `doUpdate` on a subclass of a `SINGLE_TABLE` hierarchy, a root with a forced discriminator or a `@SoftDelete` root fails inside Hibernate after the flush, without a code |
| M52.58 No provider module, and new annotations (`opus` / `high`) | Without `model-query-hibernate` no fact can be asked, and a Hibernate upgrade can add a feature nobody has classified | A bulk `set` is refused by a new code when the provider is Hibernate and the module is missing; with another provider it runs as today, documented as unproven. A test lists the mapping annotations of the Hibernate on the class path and fails on one that is not classified. The guide gets a page on what a statement skips. The two table checks kept in `HibernateInsertSupport.target` for providers that give no answer go (D-435) |
| M52.59 The write matrix again (`opus` / `high`) | The rules were written with every measured case open | The matrix of M52.50 is rerun on both lines, with new mappings no rule was written against, and compared with the marks below. The owner gets the table of open defects for writes |
| M52.60 Unread joins left out, ported from 0.21.1 (`opus` / `high`) | 0.21.1 leaves a `LEFT` entity join by id or by a `TRUST` key out of a statement that reads nothing from it, and `LEFT` to-one paths only the dropped columns read out of the ordinary count (D-437 there); 0.22.0 still renders them | The 0.21.1 changes, its two fixes of older defects (a window over a to-many path, the lift of a joined source's own column), their tests, spec and docs are here, adapted to the reads and counts of this milestone; the read matrix of M52.45 gives the same rows before and after |
| M52.45 Compare generated reads with rows computed in Java (`opus` / `high`) | The enumeration mostly compares reads with each other and the differential suite the library with itself, so reads that are wrong alike pass | The cases of M52.44's test cover to-one, embeddable and entity join paths, all join types, filters and counts, as a fixed and repeatable set; a sample also matches hand-written SQL. A coverage test built from the code's own enumerations fails on a kind no case has. The cases also vary how a path is mapped: a key of several columns, a key that references other attributes, a JSON or struct embeddable. The probe queries of the M52 reviews that no test repeats become permanent tests |
| M52.39 Joins off a correlated row: admit what is proven, refuse the rest (`opus` / `high`; M52.41 is merged into it) | Hibernate renders a join off a sub-query's correlated row as an inner table with its condition in `WHERE`, and joins no table for an embeddable, so a `LEFT` one loses its `on(...)`. Each fix so far covered one combination (M52.24 to M52.26, M52.31) and left its neighbours wrong, the two open cases of D-426 among them | The rule the owner accepted after the trial (2026-12-27). An `exists` with typed filters only renders as today. One whose own filters hold a custom predicate or operator finds its row again first (D-406). Refused before any statement: `MQ1325` for a read off its correlated row that Hibernate cannot join, `MQ1108` for a non-`INNER` embeddable with its own `on(...)`. Every probe of the trial gives native SQL's rows or a code; no agreeing case of the enumeration is refused; no SQL snapshot of a typed query changes |
| M52.16 Annotation pairs and model shape | 4-M3 (`@Discriminator` outside a source model), 13-M2 (annotation pairs silently ignored), 13-L2 (generated class name unchecked), 13-L3 (model type kinds only javac refuses), 4-L3 (two models generate one name) | One matrix row per pair and per shape, class and record; no uncoded processor failure |
| M52.17 GraphQL and Jackson | 3-M1 (connection `nodes` returns key-only rows), 3-M2 (error handler drops internal failures), 3-M3 (`graphql` uses engine members unlisted), 3-L1 (enum check compares names only), 6-L4 (null selection on a join-scoped model) | `nodes` is `MQ1323` with no SQL; an internal failure is logged once with its cause; the ArchUnit allowlist has a bad fixture |
| M52.18 Test and portability modules | 12-M3 (six filter operators without a matcher), 6-M2 (replay lacks the "first statement only" mark), 12-L3 (child assertions reach the root plan only), 3-L7 (assertions pass with no arguments) | Every `Filters` operator has a matcher, checked by a test; a replayed `persist` line carries the mark |
| M52.19 Error contract | 1-M2 (uncoded exceptions in `core`), 5-L4 (uncoded exceptions in `jpa`), 11-L2 (code messages lag their rows) | `MQ1211` for null and wrong-sized keys; the ArchUnit list of allowed throws is green; every `MqCode` has a `reference/90` row; every refusal new in 0.22.0 meets R-ERR-06 (its message says what, why and what to do; a docs entry with a tested rewrite) and leaves the list of older codes; a raw join in an `on(...)` that Hibernate cannot resolve ends in a code |
| M52.20 Starter, samples and Spring docs | 13-M1 (sample keyset over a nullable column), 13-L5 (sample habits adopters copy), 3-L2 (prototype config bean bypasses `MQ4006`), 12-L2 (unitless query timeout), 3-L3 (AOT, native and devtools unstated) | The sample pages books with a null `released` both ways; a bad cursor is 400; `MQ4021` at startup |
| M52.21 Processor terms and diagnostic tests | 4-L1 (checks depend on the round's elements), 4-L2 (aggregate types only the database refuses), 13-L4 (two `orderBy` grammars), 1-L1 (`@Child` default key with id-form `@PrimaryKey`), 1-L2 (untested diagnostic branches), 4-L4 (untested local error branches) | Matrix rows for every listed branch; the vendor test for `MIN` and `MAX` types is recorded |
| M52.22 Renames and growable types (`opus` / `high`) | A-L5 (names shared with Spring Data), 11-L3 (option records cannot grow), 8-L5 (`compare`, `notExists` and `OrderField` shapes), 13-L7 (annotation member names), 3-L6 (GraphQL public shapes) | Build, samples and docs use the new names; `equals` and `hashCode` tests for each former record; changelog migration table |
| M52.23 Closing | 1-L4 (Javadoc on writing every row), 13-L6 (stale annotation Javadoc), A-L4 (no structural test for INV-9) | INV-9 ArchUnit rule green; Javadoc matches the spec; `M52` in the AC audit's started scope; docs build |

Four fixes can surface in an upgrade and go in the changelog: 3-H2 (audit tests may newly fail, correctly), 8-L2
(`DayOfWeek` and `Month` are refused, as R-FLT-21 already says), 11-L1 (mistyped hand-written windows are refused) and
6-L4 (a null selection on a hand-built nested JSON model is refused, as R-JSN-05 says).

### Order and independence

One commit per slice, in table order (R-REL-04).

- Executor file: M52.1, then M52.7, then M52.8. Core: M52.9 before M52.14 (`ConditionGroup`); M52.8, M52.11, M52.14
  in that order (`ModelQuery`); M52.9 before M52.12 (`WindowMapping`).
- M52.24 was found while building M52.14 and follows it directly (`ModelQuery.semiJoin`, `JoinContext`).
- M52.25 was found while building M52.24 and follows it directly, before M52.15 (`JoinContext`).
- M52.26 was found while building M52.25 and follows it directly, before M52.15 (`JoinContext`).
- M52.27 and M52.28 come from the count defects of M52.24 to M52.26 and follow M52.26 directly, before M52.15 (`JoinContext`).
  Random nightly shapes, a nightly run without Hibernate's assertions and mutation tests of `JoinContext` wait until after 0.22.0.
- M52.29 to M52.35 were found by M52.15 and by M52.28's enumeration, and accepted on 2026-12-25. They follow M52.15 in this
  order: M52.34, M52.35, M52.36, M52.29, M52.30, M52.31, M52.32, M52.33. Defect 3 of D-419
  stays a documented refusal, and a treated root's count keeps leaving out rows without a root (R-AGG-19, D-407).
- M52.36 was found while building M52.34 and M52.35, and accepted on 2026-12-25 (`HibernateForeignKeys`, `InsertMetamodel`).
- M52.37 was found while building M52.36, and accepted on 2026-12-26. Its rule was changed on 2026-12-28: the engine checks each write of a to-one
  against the key the provider reports, in place of counting better. M52.47 and M52.48, accepted the same day, apply it.
- M52.38 was found while building M52.30, and accepted on 2026-12-26. It follows M52.37.
- M52.40 was found while building M52.39, and accepted on 2026-12-27. It comes first and is never postponed: it loses data silently.
- M52.42 was found while reviewing M52.40, and accepted on 2026-12-27. It follows M52.40 directly.
- M52.39 was found while reviewing M52.31. Its first form, a fix of the two cases, was dropped on 2026-12-27 after three reviews that each
  found shapes it broke. The refusal rule replaces it and starts with a trial of the rule over the enumeration and the probe queries; the
  owner sees what it would refuse before it is built. A later release can admit a refused shape without breaking anyone.
- M52.32 takes over M52.33, and M52.32 and M52.37 only refuse (2026-12-27). From here to the release `JoinContext` gains refusals, never a new rendering;
  the owner made one exception, the row found again in M52.39.
- M52.43 was found while reviewing M52.40, and accepted on 2026-12-27.
- M52.44 was found while reviewing M52.32, and accepted on 2026-12-27. It follows M52.32 directly.
- M52.46 was found while reviewing M52.44, and accepted on 2026-12-28.
- M52.45 was accepted on 2026-12-27. It brings forward part of the generated shapes that were to wait until after 0.22.0, as a fixed set. Random
  shapes still wait. Ordering, sub-queries, grouping and writes are not part of it. It comes right after M52.50
  (moved up on 2026-12-29), so that it finds old defects early; a later slice that changes a read adds its cases.
- M52.49 and M52.50 were found while building M52.47, M52.51 while reviewing it, and all three were accepted on 2026-12-29. INV-11 covers
  writes; reads are measured before any rule for them.
- M52.52 was found while building M52.48, and accepted on 2026-12-29. Cause: the check asks whether the persistence context manages the
  instance, not whether it holds the key. `persist` is measured and brought to the owner before any refusal there.
- M52.53 was accepted on 2026-12-29. Cause of the write defects since D-420: the engine predicts the provider's translation instead of reading it.
  Marks, set before the trial: (1) no wrong or silent write outside JSON passes the comparison; (2) at most 770 right writes of M52.48's
  matrix are refused, each a missed conflict or an omitted null beside a refused hit; (3a) the translated columns equal the executed SQL's
  for a root in one table, and (3b) for a root in several; (4) the right writes of M52.48's reviews pass, their wrong ones do not; (5) both lines
  agree and no extra statement runs; (6) no write passes and stores another row than wanted, outside documents, `persist` of a read-only
  member and M52.51. Bound keys come from the provider's own function, never from stored rows. Failing 1, 3a, 3b or 6 drops the design: two sets
  of checks are not kept side by side. If it holds, the owner decides on the build. M52.50 then becomes the proof and takes in M52.52 and M52.49.
  If it is dropped, M52.52, M52.49, M52.51 and M52.50 follow as written. M52.48 adds the last prediction to `InsertMetamodel` until then.
  Result (2026-12-29): 3b failed, so the design is dropped. The converter that needs no JDBC matched 726 of 738 executed writes; it also gives every
  column for an insert into a `TABLE_PER_CLASS` parent, of which Hibernate 7.4.14 on H2 and MySQL writes only the id. Marks 1 to 6 on roots in one
  table were not run.
- M52.50 was turned around on 2026-12-29 (owner): it lists what is safe and takes in M52.52, M52.49 and that insert. Step 1 measures, with no
  production code: the list, the right writes it refuses, and the wrong ones it lets through, over M52.48's matrix, the review probes and new cases
  for the storage kinds they lack. Marks, set before it: (1) no wrong or silent write is allowed, except `persist` under D-119 and the copies of
  M52.51; (2) no ordinary write is refused: a basic column, an embeddable in columns, a to-one as null, by id or as a loaded entity; (3) both lines
  are covered. The owner then decides; many ordinary writes refused means the list is the wrong design. Step 2 builds it.
  Result (2026-12-30): marks 1 and 2 failed on the cases held back. The list let 6 wrong writes through, refused 6.0 % of the writes counted as ordinary
  and 11.5 % of the writes the TCK makes, and missed 20 of 29 mapping features when the fact naming them was hidden. Not adopted.
- M52.50 became the gate on 2026-12-30 (owner, after a design review), split into M52.54 to M52.59, all in 0.22.0.
  A write promises what it names. Check the stored row for the provider line and storage in use. Apply D-438
  to write expressions, custom accessors, `@Immutable`, `updatable = false`, `@SQLInsert`, `@SQLUpdate`, history
  rows, `doUpdate` with `@SQLRestriction` or an enabled filter and omitted attributes generated on insert.
  Document skipped features including generated values, timestamps, audit rows and `@OptimisticLock(excluded = true)`.
  State what a custom Java or JDBC type must do. An unknown annotation alone never refuses a write.
  M52.59 checks the following marks on each provider line and database.

  1. Every remaining wrong write is on the documented list, including those found on new mappings.
  2. Every skipped mapping feature is documented.
  3. No write that stores the right row on that line and database is refused except by the checks D-438 keeps.
     Check ordinary mappings, the TCK and new mappings. Evaluate the conflict action even when the
     measured insert did not conflict. List each exception with the check that decided it.
  4. For every refusal of a write the provider would run, show the known wrong result, absence of an error
     and the result of running the simple rewrite in its message. Check invariant protections separately.
  5. The design is wrong if a day of new mappings finds a silent wrong write of an ordinary value on a plain mapping
     that no asked fact separates from a right one.
- After M52.45 and before the release, a benchmark compares M51 with the branch on H2 in memory: reads with fixed and per-call definitions, single
  writes and a large insert. Anything more than 5% slower is looked into.
- After M52.45's first full run, the owner gets one table of open defects for reads (M52.45) and writes (M52.48's matrix, rerun in M52.59),
  and decides which later slices stay in 0.22.0. From then on a new finding joins M52 only if it silently returns or stores wrong data in a
  plain typed query or write. For a corner case in a write, apply D-438 and document any risk that remains.
  A corner case in a read gets a refusal if cheap, otherwise a documented limit and a later release.
- The note of a defect slice states its cause in one sentence and every place the cause applies: fixed here, not affected (why), or left (where).
- When a write is refused (owner, 2026-12-31, D-438).
  Refuse a write the provider would run only when the assignment is known to store a wrong value
  every time it runs, nothing raises an error and the message gives a simple, tested rewrite.
  Check a conflict action even when no row conflicts.
  Keep invariant checks and coded errors for inevitable failures. Check M50 through M52.55 and the plans
  for M52.56 to M52.59 against this rule before M52.56.
- Order from here: M52.54, M52.55, M52.63, M52.67, M52.64, M52.65, M52.68, M52.62, M52.56 to M52.59 (M52.50, with M52.52 and M52.49), M52.51, M52.45, M52.43, M52.38, M52.46, M52.60, M52.66, M52.20, M52.21, M52.19, M52.22, M52.23. M52.43 is part of M52.65; M52.57 and M52.58 are cut to what the refusal rule leaves and built as one slice; the marks of M52.59 are rewritten for that rule.
- Before 0.22.0, one review runs at least 100 new queries over admitted shapes against native SQL on both lines. It targets what
  M52.44's list and M52.45's coverage test leave untested. A wrong row in a custom
  predicate, `RIGHT`, element or embeddable shape gets a refusal; one in a plain typed query over entity rows stops the release.
- Processor: M52.3, M52.10, M52.16, M52.21 in that order. M52.10 also needs M52.9's rule text (D-373).
- M52.15 follows M52.9 (`InsertMetamodel`) and M52.7 (executor). M52.19 follows every slice that adds or removes a
  throw (M52.1 to M52.18).
- M52.22 follows all others, since it touches about 200 files. M52.23 is last.
- M52.2, M52.4, M52.5, M52.6, M52.13, M52.17, M52.18 and M52.20 are independent of each other. All of them land before
  M52.19 and M52.22.

### Entry points, spec and traps per slice

Path prefixes: `core/` = `model-query-core/src/main/java/com/rey/modelquery/core/`, `jpa/` =
`model-query-jpa/src/main/java/com/rey/modelquery/jpa/`, `hib/` =
`model-query-hibernate/src/main/java/com/rey/modelquery/hibernate/`, `proc/` =
`model-query-processor/src/main/java/com/rey/modelquery/processor/`. `DMQE` = `jpa/DefaultModelQueryExecutor.java`.
Line numbers are as of the start of M52.

**M52.1** `DMQE:4552-4590` (offset loop), `:4695-4724` (keyset loop), `:4833` (`checkAdjacentKeys`), `:386`
(`trustedFetchAudits`), `:196` and `:3538` (`FIRST_RUN_CHECKED`), `:4755` (`groupKeyOf`). Tests: `DuplicateKeyPagingTest`,
`OffsetExportTest`, `PrimaryKeyFirstTest`, `VendorLimitsTest`, `FirstPerParentBindTest`. Spec: `engine/21` R-PAG-26,
R-PAG-11, AC-PAG-31, D-160, D-21, AC-PRF-03.
- Only the strict path (no filter-only to-many join) refuses. The other path keeps its dedupe (AC-PAG-12/13/23).
- A key seen on the previous offset page is still dropped: it cannot be told from a shifted row. `ExportOptions.of(1)`
  in the existing test still returns 1. R-PAG-26 must say such a row is not delivered.
- Keyset, next page: `MQ2205` names a duplicate key as a third cause. `page()` keeps the adjacent check.
- A-L2: compare array group keys by content; do not refuse them, since `list` and `page` work.

**M52.2** `hib/HibernateMutations.java:118` (`rendered`), `:222-244`, `:97`, `:319`; `hib/ArbiterSql.java:79`;
`jpa/spi/ReturningSupport.java:27`; `DMQE:2612`. Spec: `api/14` R-WRT-09, R-WRT-50, AC-WRT-42; `vendor/40` R-VND-17;
`reference/90` `MQ4011`.
- Check soft delete and collection tables on the whole hierarchy, subclasses included.
- Test that `updateReturning` skips rows already soft-deleted.
- 2-L4: prefer a PostgreSQL escape string for text holding a backslash. First confirm PostgreSQL is the only vendor
  serving the predicate; otherwise refuse with `MQ1508`.

**M52.3** `proc/QueryModelReader.java:150`, `proc/ModelValidator.java:312`, `proc/QModelWriter.java:140`, `:354`, `:761`,
`proc/EntityMetamodel.java:367` (`nullable`). Spec: `processor/30` (new R-PROC), `processor/31` R-GEN-09,
`processor/32`, `reference/90`; `docs/site/docs/models.md:63`, `:467`.
- Existing fixtures with fieldless or unrelated base classes must still compile (`SelectedModelTest`, `GuardJsonTest`).

**M52.4** `jpa/RequestFilters.java:47` (constructor), `:76` (`bind`), `:251`, `:264-271`, `:351`;
`core/KeysetCursorCodec.java:353`; `SpringFilters.java:33` in `model-query-spring-data`. Spec: `api/12` R-FLT-30,
R-FLT-31; `engine/21` R-PAG-18; `integration/50` R-SPR-23, AC-SPR-32; `docs/site/docs/spring-data-filters.md:72`.
- Check the bound before `toBigIntegerExact`, and on a custom converter's result too.
- `over(...)` cannot throw, because `reserving(...)` is chained after it.

**M52.5** In `model-query-select-audit`: `ReadTransformer.java:317-356`, `ReadAccess.java:44-69`,
`ModelProperties.java:423`, `AuditObserver.java:159`, `SelectAuditReport.java:286`, `:339`, `:353`, `:367`. Test:
`AcIns19Test`. Spec: `api/16` R-INS-18, R-INS-19, R-INS-21; `docs/site/docs/select-audit.md:354`.
- A plain getter must not count twice. Static methods and nestmate reads stay documented limits.

**M52.6** `hib/HibernateUniqueKeys.java:58`, `:167`; `hib/HibernateKeyJoinStatement.java:42`;
`hib/HibernateEntityJoinRenderer.java:47`, `:71`; `hib/HibernateProviderSupport.java:409`, `:667`;
`jpa/KeyJoinProofs.java:43-60`; `jpa/vendor/VendorResolver.java:162`. Spec: `vendor/40` R-VND-33, `vendor/41` §2,
`api/17` R-SRC-26, R-SRC-27, D-276.
- 2-L1: document the measured lines and test the unreachable branch. Do not gate it: on Hibernate 7.0 to 7.3 that would
  switch off checked key joins that work today, and an undercount already fails loudly in the driver.
- 2-L3: documentation only. A version-string check is not known to identify CockroachDB.

**M52.7** `DMQE:5919` (`counting`), `:5974` (`groupCounting`), `:1396`, `:1406` (`resultStream`), `:688`
(`firstInCall`). Test: `StreamingAndTimeoutTest`, new count test in `tck/exe`. Spec: `engine/20` R-EXE-03/04/05, R-EXE-11,
R-EXE-12, R-EXE-15; `api/17` R-SRC-09.
- Decide per statement: distinct, and either the key is not fully selected or a to-many column is read.
- The treated branch returns before the statement is built, so it needs the check as well.
- Cover a model that has a key but does not select it: `count` must match what `page` delivers.

**M52.8** `DMQE:3763` (`checkedChild`), `:5735` (`distinct(true)`); `core/ModelQuery.java:1644` (`checkFetch`). Tests:
`FirstPerParentKeyTest`, `FirstPerParentRefusalTest`, `EntityJoinTest`. Spec: `api/15` R-FCH-27, AC-FCH-61, R-FCH-02;
`api/17` beside AC-SRC-43.
- 7-M1 skips only columns whose path starts at a joined entity. A to-many below one is still `MQ1911`; test that.

**M52.9** `core/WindowMapping.java:15`, `core/ConditionGroup.java:535`, `:629`, `core/FilterGroup.java:404`,
`core/InsertMetamodel.java:88`, `core/InsertDraft.java:120`, `core/SourceJoin.java:181`, `core/EntityJoin.java:534`. Tests:
both `ConvertedColumnTest`s, `InsertDefinitionTest`, a TCK `map` case on three vendors. Spec: `api/10` R-COL-14;
`api/12` R-FLT-15/19/20/29; `api/14` R-WRT-27; `api/17` R-SRC-21, R-SRC-25.
- `WindowMapping` treats an unresolved path as converted. The shared rule needs a third answer, "unknown", that passes.
- It must carry the converter class: two columns with the same converter stay comparable.
- An expression operand stays typed by its attribute (R-FLT-18).

**M52.10** `proc/NestedModels.java:86`, `proc/QueryModelReader.java:199-211`, `:275`, `proc/JoinSourceChecks.java:109`,
`proc/EntityJoinChecks.java:200`, `:222`, `proc/ModelValidator.java:674`, `proc/EntityMetamodel.java:731`. Tests:
`RoundDeferralTest`, `SetOperationModelTest`, `JoinSourceModelTest`, `EntityKeyChecksTest`. Spec: `processor/30`
R-PROC-38, R-PROC-46; `processor/32` R-DIAG-03, `MQ3017`, `MQ3034`, `MQ3044`, `MQ3046`.

**M52.11** `core/ModelQuery.java:1777` (`checkTreats`), `core/TreatChecks.java:427`, `:798`, `:813`,
`core/TableField.java:115`, `core/SourceJoin.java:181`; `hib/HibernateTreatRenderer.java:449`, `:544`. Tests:
`TreatSitesTest`, `TreatSourceTest`, `EntityJoinTest:541`, `PresenceKeyTest:137`. Spec: `api/10` R-COL-34, `api/17`
R-SRC-21, `vendor/40` R-VND-26, AC-VND-18.

**M52.12** `core/AggregateField.java:328`, `core/SourceQuery.java:131`, `:352`, `:491`, `:599`, `:1127`, `:1153`, `:1179`,
`core/WindowField.java:86`, `core/TrustedFilter.java:49`, `jpa/TrustedKeys.java:20`. Tests: both `FirstByTest`s,
`SourceQueryTest`, `WindowFieldTest`. Spec: `api/13` R-AGG-16; `api/17` R-SRC-02, R-SRC-04, R-SRC-06, R-SRC-09, R-SRC-28;
`reference/90` §4.
- `RANK`, `DENSE_RANK`, `PERCENT_RANK` and `CUME_DIST` do not depend on ties and stay allowed.
- Add the missing `else throw` for an unknown root in `firstBy`.

**M52.13** `jpa/ValidChanges.java`, `jpa/ValidChangesValidator.java:33`, `:51`, `:81`; `proc/ChangesWriter.java:38`; a
static `BeanPostProcessor` in the starter. Tests: `ValidChangesValidatorTest`, `ValidChangesTest`. Spec: `api/14`
R-WRT-21, `processor/31` R-GEN-23, `integration/50`.
- No process-wide `Validator`: Spring test suites hold several contexts. Spring 6.2.7's
  `SpringConstraintValidatorFactory` creates validators with `createBean`, which should run post-processors; the starter
  test proves it on Boot 3 and 4.
- Read groups from getter, container-element and `.List` constraints too.

**M52.14** `core/ExpressionField.java:544`, `:570`, `:621`, `:694`; `core/ConditionGroup.java:563`, `:864`;
`core/ValueOperands.java:101`; `core/ColumnField.java:738`, `:758`; `core/ModelQuery.java:1426`;
`core/JoinContext.java:965`; `DMQE:1641`, `:1654`, `:1661`. Tests: `InlineValueFiltersTest`, `ValueOperandsTest`,
`EntityJoinExecutionTest`. Spec: `api/10` R-COL-18, `api/12` R-FLT-08, R-FLT-21, AC-FLT-35, `engine/20` R-EXE-16.

**M52.24** `core/ModelQuery.java` (`semiJoin`, `canSplitWhere`), `core/JoinContext.java` (`adoptJoinedSources`). Tests:
`EntityJoinExecutionTest`, the semi-join tests. Spec: `engine/20` R-EXE-16, D-403.
- Failing case: `joinEntity(copy)` with `or(eq(<to-many column>), isNull(<column on a LEFT to-one below copy>))`; only the rows
  matching the to-many branch come back, on 6.6 and 7.4 and all three databases.
- Two fixes to weigh: correlate the entity-join root into the sub-query and join below it, or keep such a statement off
  the semi-join, as treated nodes are. The second brings back duplicate rows, so paging and export must stay correct.

**M52.25** `core/JoinContext.java` (`restrictsSubquery`, `joinOnStatement`, `statementJoin`), `core/ModelQuery.java`
(`buildCorrelatedChildReference`). Tests: `EntityJoinSemiJoinTest`. Spec: `engine/20` R-EXE-16, D-404
(Still open), AC-EXE-35.
- Failing cases, `copy` = `LEFT` entity join on id: `or(gt(ID), exists(<to-one referrer below copy>))` and its `notExists`;
  `gte(QUANTITY, 1).notExists(ITEMS, i -> i.gte(QUANTITY, 1).add(isNotNull(<INNER referrer name below copy>)))` gives 0 rows,
  native 27;
  `or(gt(ID, 1025), exists(ITEMS, <same terms>))` gives 14, native 17 (orders 990 to 1030).
- Fix to weigh first: make the join `LEFT` on the statement, correlate it, and test "target id is not null" in the
  sub-query. Hibernate 6.6 can't correlate an entity join itself (`SqmEntityJoin` is no JPA `Join`).

**M52.26** `core/JoinContext.java` (`exists`, `liftedSubqueryColumn`, `resolvedType`, `joinOnStatement`), `core/Outer.java`.
Tests: `EntityJoinSemiJoinTest`, the `SubSelect` and path `exists` classes. Spec: `api/12` R-FLT-11, R-FLT-17, D-405.
- Entity join's own column: `exists(SubSelect.of(CUSTOMER_ID), (s, outer) -> s.compare(CUSTOMER_ID, EQ, outer.column(COPY_ID)))`,
  `copy` an entity join of the query's own root type. Refuse with `MQ1311` where the lift is defined, if its table shows it;
  check the to-one of an entity join read by id too, and that a to-one path below one still lifts.
- Lifted `RIGHT` from the root: `notExists` over a lifted `RIGHT` `referrer` path gives 166 orders, native 3500 (whole table).
  M52.25 reads it as `LEFT` only below an entity join (`liftingBelowEntityJoin`): make that the rule for every lift. A
  `RIGHT` join the statement already has for its own reads stays shared.
- Nested `exists` on the enclosing path: `exists(PATH, i -> i.exists(PATH, j -> j.eq(<embeddable attribute>, x)))` renders
  `from  where`, since the sub-query holds only a correlation. Below an entity join M52.25 fixed it with a root equal to the
  entity join. From the query root, weigh the same with the path's own entity, and what an enabled `@Filter` does to it.

**M52.27** `core/JoinContext.java` (`finish`, `readAs`, `join`, `treat`, `resolvedType`), `core/ModelQuery.java` (`buildRootIdCount`),
`jpa/DefaultModelQueryExecutor.java` (`toManyJoin` and its callers, each `built.joins()`). Tests: a structural test beside
`LiftedRightPathTest`. Spec: D-407 amends D-406; R-FLT-27, R-EXE-05, `delivery/60` §Differential.
- Trial first, never committed: once finished, creating a join or treat node throws. One TCK run lists every site that still does it.
- Then an inspection (`toManyJoin`) looks up the recorded node and never resolves. A read a page or key needs after the build
  goes through one named extension; any other creation throws. A snapshot that changes is a new case of the defect: explain it.
- The treated-root count is still built apart from `list`: for each shape, its row-changing joins are a subset of the content
  statement's, with equal types. A subset, since a count may omit a `LEFT` to-one (R-EXE-05).
- D-406 leaves three places where a lift shares a `RIGHT` join only if that resolves first: a path `exists`, an `in(...)`
  sub-select, an insert-select's source. Make each independent of the order, or refuse the shape.

**M52.28** Tests only, a plain TCK test on H2 outside the differential seed budget (R-QA-16, D-351); a few shapes per vendor.
- Enumerate, don't sample: path kind (to-one, entity join, treat of the root, treat of a path, embeddable) x join type per step x
  depth 1 to 3 x two reading sites (selection, `or`, `CASE`, filter, order, lift, `exists`, nested `exists`), a site on a prefix of
  the path included. The case id names the query. Split the cases over classes, so that they run within the build's caps.
- Fixture: small, with a null, an unreferenced and a condition-refused target at each step; no `@Filter` or `@SQLRestriction`.
- Agreement: every count mode, offset and keyset pages, primary-key-first and each export return `list`'s rows.
- Relations, for a wrong `list`: a selected lift or `CASE` changes no key; `exists(P)` and `notExists(P)` split the rows;
  `exists(P, or(a, b))` equals `or(exists(P, a), exists(P, b))`; `INNER` equals `LEFT` with the target not null; term order changes nothing.
- A refusal is expected by its code, per shape, with a floor on the cases that run, so a new refusal can't pass unseen.
- About a dozen shapes also compare with SQL written by hand (`LiftedRightPathTest`'s every-read helper, shared).
- Proof: run the suite once on the commits before M52.24, M52.25 and M52.26; the slice's commit message names what each run found.
- A defect it finds is fixed in its own slice, unless the fix is small.

**M52.15** `core/InsertDraft.java:259`, `:274`; `core/WriteRendering.java:44`; `core/ModelUpdate.java:131`, `:586`,
`:746`; `core/ModelInsert.java:204`, `:506`; `jpa/WriteAssignments.java:91`. Tests: `InsertDefinitionTest`, both
`WriteAssignmentTest`s. Spec: `api/14` R-WRT-13, R-WRT-16, R-WRT-34, R-WRT-37, R-WRT-49, D-64, D-122.
- 5-L3 is a sentence and a pinning test. `coalesce(version, 0) + 1` would change SQL for every versioned write.

**M52.34** `core/ModelInsert.java` (`buildConflictUpdate`, `checkConflictUpdate`), `core/InsertMetamodel.java` (`columnPaths`,
`toOneIdPath`). Spec: `api/14` R-WRT-13, R-WRT-34, AC-WRT-53, D-420 (it names both shapes as not covered; amend it).
- A bulk update writes a to-one by `referencedColumnName` right and refuses a path across an association (`MQ1002`): match it.
- Check the same two shapes in insert-values, insert-select and `setFromRow`, and the conflict key itself.

**M52.35** `core/InsertMetamodel.java`, `core/ModelUpdate.java` (`checkToOneId`, the bind by reference). Spec: `api/14` R-WRT-14,
R-WRT-34. Work where the provider allows it, else a code; the two Hibernate lines differ, so test each path on both.

**M52.36** `hib/HibernateForeignKeys.java` (`column`, `holdsTable`), `core/InsertMetamodel.java` (`alwaysJoined`, `checkCopiedForeignKey`,
`sameReference`, `checkNoCollection`). Spec: `api/10` R-COL-29, `vendor/40` R-VND-13, `api/14` R-WRT-27, R-WRT-34, D-136, D-421, D-422.
- `foreignKeyColumn` answers `JOINS` for a to-one by name whose target the provider always joins, so `MQ1004` refuses the filter.
  `alwaysJoined` relies on today's pair of answers and needs another signal first.
- `setFromRow` of an entity-typed to-one in an embeddable, in a `doUpdate` with a `where`: a code; `set` and `setNull` stay.
- D-422's "Not covered": a to-one of a `JOINED` parent is copied again, without calling the parent's table the entity's own
  elsewhere; a `map` of a whole embeddable checks each to-one in it; one between two to-ones of an `@EmbeddedId` is checked (its
  `MQ1004` answers change too); a `doUpdate` path through a collection only a subclass declares is `MQ1002`.

**M52.37** `jpa/spi/ProviderSupport.java` (`foreignKeyColumn`), `core/ForeignKeyLookup.java`, `hibernate/HibernateForeignKeys.java`: `grep -n` them.
Spec: `vendor/40` R-VND-13, `delivery/61`, D-421 to D-423. Where the provider has no answer, only a to-one copied as one expression and a value of
no parts are refused; the rest keeps D-421's rule.

**M52.47** `core/InsertMetamodel.java` (`checkConflictCopy`, `checkVariableToOne`, `checkExpressionColumn`), `core/ModelInsert.java` and
`core/ModelUpdate.java` (`checkForeignKeys`). Spec: `api/14` R-WRT-14, R-WRT-34. The plan of a write comes from the functions that render it
(`rowPaths`, `toOneIdPath`); `severalColumns` stays, since it decides what is rendered. A key overridden to one column keeps its copy.

**M52.48** `core/InsertMetamodel.java` (`addKeyParts`, `assignedColumns`), `core/ModelInsert.java` (`checkWrittenForeignKeys`). Spec: `api/14`
R-WRT-14, R-WRT-30, R-WRT-34.

**M52.53** Test code in `model-query-tck` only. `hib/HibernateMutations.java` (`translate`, `requireLine`), `hib/Hibernate6Mutations.java`,
`hib/Hibernate7Mutations.java`: `grep -n` them. Spec: `api/14` R-WRT-13, R-WRT-14, R-WRT-30, R-WRT-34. Start with 3b, the likeliest to fail.

**M52.52** `core/InsertMetamodel.java`, `jpa/DefaultModelQueryExecutor.java` (`suppliesKey`), `jpa/spi/ProviderSupport.java`. Spec: D-434, `api/14`
R-WRT-14, R-WRT-30, R-WRT-34, `vendor/40` R-VND-13. Needs the names of the referenced attributes in the provider's answer.

**M52.49** `core/InsertMetamodel.java`, `core/ModelInsert.java`, `core/ModelUpdate.java`, `jpa/spi/ProviderSupport.java`,
`hibernate/HibernateForeignKeys.java`: `grep -n` the target checks. Spec: `api/14` R-WRT-14, R-WRT-30, `vendor/40` R-VND-13. Read the stored
document by native SQL, on H2, PostgreSQL and MySQL.

**M52.51** `core/ConflictUpdate.java` (`setFromRow`, `setExpression`), `core/ModelInsert.java`. Spec: `api/14` R-WRT-34, `vendor/40`. A plain insert,
a bulk `set` and a `set` in a `doUpdate` store these values right and stay.

**M52.50** `core/InsertMetamodel.java`, `core/ForeignKeyLookup.java`, `jpa/spi/ProviderSupport.java`, `hibernate/HibernateInsertSupport.java`
(`target`, which counts the root's tables instead of asking whether Hibernate runs its multi-table insert). Spec: the invariants in `SPEC.md`, `vendor/40`
R-VND-13, `delivery/60`. Tests: `LayeringTest` for the shape of the architecture test. No rendered SQL changes.

**M52.38** `core/WriteRendering.java` (`keySelect`), `jpa/KeysetWrite.java`, `jpa/DefaultModelQueryExecutor.java` (`lockKeys`: `grep -n` it).
Spec: `api/14` R-WRT-11, AC-WRT-18. Tests: `ChunkedWriteTest`, `RightPathWriteTest` (snapshot `wrt-17-right-lock`).

**M52.40** `core/ModelDelete.java`, `core/WriteRendering.java`, `jpa/DefaultModelQueryExecutor.java`, `jpa/KeysetWrite.java`: `grep -n` the key-first
decision (`targetTableInSubquery`, `existsJoined`). Spec: `api/14` R-WRT-11. Check MySQL, a one-to-many with a join table, a collection inside an
embeddable, an owner in a `JOINED` tree, and whether an update is affected. Tests: `BulkWriteTest`, `ChunkedWriteTest`.

**M52.42** `jpa/DefaultModelQueryExecutor.java` (`deleteRows`), `jpa/spi/ProviderSupport.java` (`multiTableDelete`, `opaqueReadPaths`), `hib/HibernateMutations.java`:
`grep -n` them. Spec: `api/14` R-WRT-11, D-427 (last bullet), `vendor/40` R-VND-13. Tests: `OwnCollectionDeleteTest`.

**M52.39** `core/JoinContext.java` (`join`, `onRowAgain`, `requiredConditions`, `exists`: `grep -n` them). Spec: `api/10`, `api/12` R-FLT-10, R-FLT-11,
D-406, D-426, `delivery/60` R-QA-19. Tests: `CustomPredicateJoinConditionTest`, `NestedExistsSamePathTest`, `*ReadsAgreeTest`.

**M52.43** `jpa/DefaultModelQueryExecutor.java` (the key-first writes), `jpa/WriteRendering.java` (`distinctKeys`): `grep -n` them. Spec:
R-QRY-12, `api/14` R-WRT-11. Tests: `BulkWriteTest`, `ChunkedWriteTest`.

**M52.29** `jpa/WriteAssignments.java` (the conversion of M52.15), `hib/HibernateInsertSupport.java`, `core/ModelUpdate.java`.
Spec: `api/14` R-WRT-14, D-122, D-420. Reuse the conversion rather than add a second one; a filter bind on such a column is
checked too.

**M52.30** `DMQE` (the chunked delete's key select). Spec: `api/14` R-WRT-17, `api/12` R-FLT-10. A row without a key is not a row
to delete, but dropping it must not hide a null key that is a real defect (`MQ2201`), nor end the walk early.

**M52.31 to M52.33** `core/JoinContext.java`, `core/ModelQuery.java` (`semiJoin`). Spec: D-419, `delivery/60` R-QA-19, `api/12`
R-FLT-10 and R-FLT-27, `engine/20` R-EXE-16.
- Run `*ReadsAgreeTest` on both lines. The fix fails the pinned counts: remove the defect's rule and state the new counts in D-419.

**M52.16** `proc/ModelValidator.java:291-311`, `:1136`, `:1839`; `proc/ChildChecks.java:27`;
`proc/QueryModelReader.java:135`, `:492`; `proc/ModelQueryProcessor.java:361`, `:393`. Tests: `DiagnosticMatrixTest`,
`GenerationTest`, `SetOperationModelTest`. Spec: `processor/30` R-PROC-04, R-PROC-20; `processor/32` `MQ3008`,
`MQ3015`, `MQ3023`, `MQ3024`, `MQ3032`, `MQ3034`, `MQ3204`, `MQ3401`.

**M52.17** In `model-query-graphql`: `GraphQlModel.java:129`, `:153`, `:290`, `:395`, `ModelQueryGraphQlErrors.java:28`;
`LayeringRules.java:442`; `model-query-jackson` `internal/Selections.java:210`, `:240`. Tests: `GqlConnectionTest`,
`GqlErrorsTest`, `LayeringTest`, `SelectionJsonTest`. Spec: `integration/51` R-GQL-03/05/08/09, `integration/52`
R-JSN-05, `delivery/61:59`, `SPEC.md` INV-7.
- 6-L4: a generated nested mapper fills its own `@Selected` (AC-GEN-16), so only hand-built instances are refused.
- `toError` used from a Spring resolver does not log; document that.

**M52.18** In `model-query-test`: `FilterMatchers.java`, `QueryAssert.java:96`, `:127-203`; in `model-query-portability`:
`internal/DryCall.java:41`, `PortabilityCheck.java:313`, `:335`, `Sweep.java:86-102`. Test: `DryRunConformanceTest`. Spec:
`api/16` R-INS-07, R-INS-12, R-INS-15.

**M52.19** `core/PrimaryKey.java:140`, `core/WriteRendering.java:44`, `jpa/PersistedEntity.java:147-250`, `DMQE:916`,
`core/MqCode.java`; `LayeringRules`. Spec: `reference/90` R-ERR-01 with new AC-ERR-01.
- Start by listing all 83 sites as coded, exempt argument check or exempt invariant.

**M52.20** `samples/spring-boot` `BookSearchService.java:33`, `:46`, `BookController.java:67`, `:104`, `:118`,
`FilmReportController.java:51`, `:63`, `MusicService.java:34`; `samples/graphql` `GraphQlShop.java:53`; starter
`ModelQueryAutoConfiguration.java:261`, `:316`, `TargetVendorCheck.java:113`, `ModelQueryProperties.java:26`. Test:
`SampleApplicationTest`. Spec: `integration/50` §3, R-SPR-13; `docs/site/docs/spring.md:126`.
- 3-L3: state that AOT, native image and devtools restarts are untested and unsupported.

**M52.21** `proc/ModelQueryProcessor.java:137`, `:148`; `proc/EntityKeyDiscovery.java:86`; `proc/ModelValidator.java:1030`,
`:1072`, `:1260`, `:1411`, `:1470`; `proc/QueryModelReader.java:358`; `proc/ChildChecks.java:414`. Tests:
`DiagnosticMatrixTest`, `FetchFieldTest`, `WindowModelTest`, `GenerationTest`. Spec: `processor/30` R-PROC-34, R-PROC-36,
R-PROC-45; `api/13` R-AGG-03; D-140.
- Run the vendor cases for embedded and `Boolean` terms before refusing them. A `UUID` difference is only recorded.

**M52.22** `core/Limit.java:12`, `core/Slice.java:23`, `core/ChunkOptions.java:19`, `core/SortSpec.java:15`, `:45`,
`core/OrderField.java:23`, `core/ConditionGroup.java:629`; `Window.java`, `FilterColumn.java` in
`model-query-annotations`; `GraphQlConnection.java:10-23`. Spec: `api/10`, `api/12` §1, `engine/20` R-EXE-02,
`processor/30`, `integration/51`, D-62, D-88, `delivery/61`; docs site; `CHANGELOG.md`.
- Former records need hand-written `equals` and `hashCode`: the engine compares `OrderField` values.
- Confirm graphql-java still reads the converted connection types through their accessors.
- 3-L6's options overload for `connection(...)` is additive and is left for later.

**M52.23** `core/ModelDelete.java:412`, `core/ModelUpdate.java:902`, `core/ModelInsert.java:955`; annotation Javadoc
listed in 13-L6; `LayeringRules`. Spec: `SPEC.md` INV-9, `api/14` R-WRT-12, `delivery/62`.

### No change

- 7-M2 (`FieldIndex.only` cannot keep a correlated child): done in M51.2 (D-367).
- A-L6 (the japicmp gate compares nothing before the freeze, and D-85's type list predates most of the API): the gate
  works as D-90 designed it. The freeze review (M53.1) rebuilds the type list.
- 3-L4 (a model the Jackson module was not given is written whole): the documented scope of the module, and the select
  audit already warns. A strict option can be added after 1.0 without breaking anyone (D-389).

Parts of findings also left as they are: 2-L1 is documented, not gated; 2-L3 is documentation only; 5-L3 keeps the SQL;
the second note of 8-L5 gets a Javadoc line, not a `notExists(path)` overload; 3-L6 gets no options overload;
`@ElementModel(value)` keeps its name.

**Exit:** the M52 rows' criteria green on Tier 1 and both Hibernate lines, and the AC audit green with `M52` started.

## 53. M53 — Freeze → 1.0.0

Spec: D-85 (amended by D-106, D-116 and D-118), D-86, D-111, D-116, D-118. Starts only when the user says the D-111 adopter has migrated onto 0.5.0 or later
and run it in production long enough. Model: `architect-review` at M53.1. Both slices are attended. Tagging `v1.0.0`
is the user's step after the gate, never a slice's.

| Slice | Contents | Done when |
|---|---|---|
| M53.1 | Freeze review: `architect-review` of every public type against D-85, placing the fetch-plan (`api/15`), inspection (`api/16`), M9, adoption, M10 insert and M11 entity-write and M12 selected-field, M13 field-index, M14 single-model and M15 insert-column and multi-key types frozen or `@Incubating`, with the adopter's production feedback; recorded as `D-n`. The review first rebuilds D-85's list of public types from the sources, since the list predates most of the API. Review only, no code | every public type has a recorded placement |
| M53.2 | Apply the freeze: `@Incubating` removed from the frozen types, `Filters` and `Having` `sealed` (D-85), `CHANGELOG.md` `1.0.0` section, docs site and stability page say 1.0.0, `M53` added to the audit's started scope | build and TCK green; `JapicmpExclusionsTest` green; AC audit green with M53 started |

**Exit:** the M53 rows' criteria green on Tier 1 and the freeze applied per D-85 and the M53.1 decision, so the user can
push the `v1.0.0` tag.
