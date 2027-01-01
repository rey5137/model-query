# 91 — Coverage Map

**Covers:** where each section of the original plan document went, how its `R1`–`R18` numbering maps to the new rule
ids, and where later additions to `docs/plan.md` went.
**Read when:** you have a reference to the old plan and need the current owner.
**Owns:** nothing. This file is a redirect table.

---

## 1. Plan sections → spec files

The original single-document plan (`docs/plan.md`, 1054 lines, kept in the source project's history) was split as
follows. Nothing was dropped.

| Plan § | Content | Now in |
|---|---|---|
| §1 | Goals and non-goals, positioning | SPEC.md §1, §3, §4 |
| §2 | Concepts table, worked example | SPEC.md §2, `api/10`, `processor/31` §1 |
| §3 | Modules, dependency rules, baselines | `delivery/61` §1–§2, SPEC.md §5 |
| §4.1 | Columns, tables, row mapping, null precedence, join sharing | `api/10` |
| §4.2 | Column sets | `api/10` §4 |
| §4.3 | Query definition builder | `api/11` §1–§5 |
| §4.4 | Filters DSL and its semantics | `api/12` |
| §4.5 | Executor signatures | `api/11` §6, `engine/20` |
| §4.6 | Aggregates, `SelectField`, grouping, `having`, `afterMap` | `api/13`, `api/10` §2, `api/11` §3 |
| §5 | Correctness requirements R1–R18 | distributed, see §2 below |
| §6.1 | Annotations | `processor/30` |
| §6.2 | Generated QModel | `processor/31` §1 |
| §6.3 | Processing model, records, classes, nested models | `processor/31` §2–§4 |
| §6.4 | Compile-time diagnostics | `processor/32` |
| §7.1 | Support tiers | `vendor/41` §1 |
| §7.2 | `VendorProfile` SPI | `vendor/40` §1 |
| §7.3 | Tier-1 profile values | `vendor/41` §2 |
| §7.4 | Vendor detection | `vendor/40` §2 |
| §7.5 | Keyset predicate generation | `vendor/41` §5 |
| §7.6 | What isn't abstracted | `vendor/40` §4 |
| §8.1 | Spring Data | `integration/50` §1–§2 |
| §8.2 | Configuration properties | `integration/50` §3 |
| §9.1 | Unit tests | `delivery/60` §1 |
| §9.2 | TCK | `delivery/60` §2 |
| §9.3 | CI | `delivery/60` §3 |
| §10 | Open-source project setup | `delivery/61` §4–§6 |
| §11 | Milestones | `delivery/62` §1, `docs/plan/mvp-plan.md` |
| §12 | Adopting from hand-written columns | — (not carried over) |
| §13 | Risks | `reference/92` §3 |
| §14 | Open questions | `reference/92` §2 |

## 2. Old `Rn` → new rule ids

| Old | New | File |
|---|---|---|
| R1 | R-PAG-01 | `engine/21` |
| R2 | R-PAG-02 | `engine/21` |
| R3 | R-PAG-03 | `engine/21` |
| R4 | R-PAG-04 | `engine/21` |
| R5 | R-PAG-05 | `engine/21` |
| R6 | R-EXE-03 | `engine/20` |
| R7 | R-EXE-04 | `engine/20` |
| R8 | R-EXE-02 | `engine/20` |
| R9 | R-EXE-06 | `engine/20` |
| R10 | R-EXE-07 | `engine/20` |
| R11 | R-COL-08 | `api/10` |
| R12 | R-PAG-07 | `engine/21` |
| R13 | R-COL-05 | `api/10` |
| R14 | R-FLT-10 | `api/12` |
| R15 | R-FLT-13 | `api/12` |
| R16 | R-AGG-03 | `api/13` |
| R17 | R-AGG-08, R-AGG-10 | `api/13` |
| R18 | R-PAG-11 | `engine/21` |

**Note.** Old R17 covered two separate obligations — group-by validity and the keyset refusal — so it became two rules.
Old numbering is never reused.

## 3. Later plan additions

Two PRs changed `docs/plan.md` on `main` after the spec was split from the original plan. They used that file's own
numbering, which collides with the original plan's: their §4.6 and R16–R18 are not the ones in §1 and §2 above.
RFC 0004 (rey5137/model-query#29) is mapped the same way, by its own sections, as D-116 and D-117 amended it.

| PR | Plan § / rule | Now in |
|---|---|---|
| rey5137/model-query#4 | "what to build, never progress" | CONTRIBUTING, `docs/plan/mvp-plan.md` header |
| rey5137/model-query#4 | §11.1 Milestone status | `delivery/61` R-REL-06 |
| rey5137/model-query#5 | §1 goal 7, non-goals | SPEC.md §2 INV-1, §4; D-14 |
| rey5137/model-query#5 | §2 concepts (update model, `Changes`, `ModelUpdate`/`ModelDelete`) | `api/14`, `reference/90` §6 |
| rey5137/model-query#5 | §4.5 `update`/`delete` | `api/14` §8 |
| rey5137/model-query#5 | §4.6 Bulk updates and deletes | `api/14` §1–§6 |
| rey5137/model-query#5 | R16 → R-WRT-10, R17 → R-WRT-11, R18 → R-WRT-12, R19 → R-WRT-13, R20 → R-WRT-14, R21 → R-WRT-15, R22 → R-WRT-16, R23 → R-WRT-17 | `api/14` §5 |
| rey5137/model-query#5 | §6.1 `@UpdateModel`, `generateChanges` | `processor/30` §7 |
| rey5137/model-query#5 | §6.4 update-model diagnostics | `processor/32` `MQ3301`–`MQ3305` |
| rey5137/model-query#5 | §6.5 Generated update models | `processor/31` §6 |
| rey5137/model-query#5 | §7.2–§7.3 `targetTableInSubquery` | `vendor/40` R-VND-11, `vendor/41` §2 |
| rey5137/model-query#5 | §8.1–§8.2 repository methods, properties | `integration/50` R-SPR-10, R-SPR-11, §3 |
| rey5137/model-query#5 | §9.2 Mutations group | `delivery/60` §2 |
| rey5137/model-query#5 | §11 M8 | `delivery/62` §1, R-RDM-01 |
| rey5137/model-query#5 | §13 risks, §14 question 4 | `reference/92` §3, Q-6 (resolved by D-15) |
| rey5137/model-query#29 | RFC 0004 §1 scope, `INV-1`, `INV-9`, `P-5`; R-WRT-24 | SPEC.md §2 INV-1, INV-9, §3 P-5; `api/14` §10.1 |
| rey5137/model-query#29 | RFC 0004 §2 insert models; R-WRT-25, R-WRT-26 | `api/14` §10.2 |
| rey5137/model-query#29 | RFC 0004 §2 `@InsertModel`, one model annotation per type; R-PROC-23, R-PROC-24 | `processor/30` §8, `processor/31` §7 R-GEN-28 |
| rey5137/model-query#29 | RFC 0004 §3 insert-select; R-WRT-27, R-WRT-28 | `api/14` §10.3 |
| rey5137/model-query#29 | RFC 0004 §4 insert-values; R-WRT-29 to R-WRT-33 | `api/14` §10.4 |
| rey5137/model-query#29 | RFC 0004 §5 conflict clauses; R-WRT-34 to R-WRT-38 | `api/14` §10.5 |
| rey5137/model-query#29 | RFC 0004 §6 `persist`; R-WRT-39, R-WRT-40 | `api/14` §10.6 |
| rey5137/model-query#29 | RFC 0004 §7 executor methods | `api/14` §10.1 |
| rey5137/model-query#29 | RFC 0004 §7 `InsertSupport`, `VendorProfile.maxValuesRows()`, `conflictTargetHonoured()`; R-VND-14, `MQ4009` | `vendor/40` R-VND-14, `vendor/41` §2, `reference/90` §2 |
| rey5137/model-query#29 | RFC 0004 §8 codes `MQ1801`–`MQ1808` | `reference/90` §2 |
| rey5137/model-query#29 | RFC 0004 §8 codes `MQ3501`–`MQ3503`; `MQ3504` (D-117) | `processor/32` §1 |
| rey5137/model-query#29 | RFC 0004 §8 acceptance criteria | `api/14` §9 AC-WRT-21 to AC-WRT-33 |
| rey5137/model-query#30 | RFC 0005 §1 scope, `INV-1`, `P-5`, D-118 | SPEC.md §2 INV-1, §3 P-5; `reference/92` D-118 |
| rey5137/model-query#30 | RFC 0005 §2 entity mode; R-WRT-41 to R-WRT-47 | `api/14` §11.1 |
| rey5137/model-query#30 | RFC 0005 §3 `persist` returning a model; R-WRT-48 | `api/14` §11.2, `integration/50` R-SPR-10 |
| rey5137/model-query#30 | RFC 0005 §4 write assignments; R-WRT-49 | `api/14` §11.3, `integration/50` R-SPR-13 |
| rey5137/model-query#30 | RFC 0005 §5 codes `MQ1610`–`MQ1612`, `MQ1809` | `reference/90` §2 |
| rey5137/model-query#30 | RFC 0005 §5 acceptance criteria | `api/14` §9 AC-WRT-34 to AC-WRT-39 |
| RFC 0009 (D-127) | §1 row lock and builder; R-QRY-17, AC-QRY-16 | `api/11` R-QRY-17 |
| RFC 0009 (D-127) | §2 which reads lock; R-EXE-14, AC-EXE-16, AC-EXE-17 | `engine/20` R-EXE-14, `engine/21` |
| RFC 0009 (D-127) | §4 provider surface; R-VND-15, AC-VND-13; rendering table, AC-PRF-10 | `vendor/40` R-VND-15, `vendor/41` §6–§7 |
| RFC 0009 (D-127) | §5 repository reads honour the lock; R-SPR-16, AC-SPR-20 | `integration/50` R-SPR-16 |
| RFC 0009 (D-127) | codes `MQ1209`, `MQ2102`, `MQ2211`, `MQ4010`; `MQ1809` gains a lock; INV-1 | `reference/90` §2, `api/14` R-WRT-48, SPEC.md §2 INV-1 |
| RFC 0018 (D-177) | Part A `CountMode.INLINE_COUNT`, its fallbacks, preflight and logging; R-EXE-15, AC-EXE-18 to AC-EXE-21 | `engine/20` R-EXE-15 |
| RFC 0018 (D-177) | Part A rendering, `ProviderSupport#inlineCounts`; R-VND-27 | `vendor/40` R-VND-27 |
| RFC 0018 (D-177) | Part B converted ignore-case filters, `OperandBinder#converts`; R-FLT-07 amended, R-VND-24, AC-FLT-33, AC-FLT-34 | `api/12` R-FLT-07, `vendor/40` R-VND-24 |
| RFC 0018 (D-177) | Part C.1 `ProviderSupport#inlinesValues`; R-VND-28 | `vendor/40` R-VND-28 |
| RFC 0018 (D-177) | Part C.2 the shared value helper and every value path under inline value handling (filter, key, cursor, fetch-plan, update, delete, insert-select, conflict and source, D-178, D-179); R-FLT-06, R-FLT-08, R-FLT-21, R-SRC-12, R-VND-24, AC-FLT-35 (all 23 audited paths, the path inventory), AC-FLT-36, code `MQ1502` widened | `api/12` R-FLT-08, `reference/90` §2 |
| RFC 0018 (D-177) | Part D a filter-only to-many join as a semi-join, its eligibility and exclusions (D-180), root terms kept on the statement (D-181); R-EXE-16, R-EXE-04, R-EXE-14 amended, AC-EXE-22 to AC-EXE-24 | `engine/20` R-EXE-16, `api/14` R-WRT-10 |
| RFC 0020 (D-185) | Part E null-safe equality, `nativeNullSafeEquality`, `NullSafeEqualityRenderer`; R-FLT-29, R-VND-29, R-VND-30, AC-FLT-37 to AC-FLT-39, AC-FLT-02 amended | `api/12` R-FLT-29, `vendor/40` R-VND-29, R-VND-30 |
| RFC 0020 (D-185, D-186) | Part C filtered aggregates, `AggregateRenderer#filtered`, `AggregateFeature`, `VendorProfile#aggregates`, `ProviderSupport#aggregates`; R-AGG-17, R-VND-29, R-VND-30, AC-AGG-20 to AC-AGG-22, code `MQ1412`; Part F row counts, `AggregateRenderer#rowCount`; R-AGG-19, AC-AGG-27 to AC-AGG-29; Part B first by, `Agg.firstBy`, `AggregateRenderer#firstBy`, `AggregateFeature.FIRST_BY`; R-AGG-16, AC-AGG-18, AC-AGG-19, AC-AGG-30, codes `MQ1412`, `MQ4014`, `MQ4015`; Part D exact average and rounding, `Agg.avgExact`, `Agg.round`, `Expr.round`, `AggregateRenderer#exactAverage`; R-AGG-18, R-COL-37, AC-AGG-23 to AC-AGG-25, code `MQ1411` | `api/13` R-AGG-16, R-AGG-17, R-AGG-18, R-AGG-19, `api/10` R-COL-37, `vendor/40` R-VND-29, R-VND-30, `engine/20` R-EXE-05 |
| RFC 0020 (D-185, D-187) | Part A joined sources, `SourceJoin`, `ModelQuery.Builder#joinSource`, the joined-source table-field kind, `SourceRenderer#join`, a joined walk's filter and checks (D-187), `Agg.count` over a joined source, `Agg.firstBy` over a source root; R-SRC-21, R-SRC-22, AC-SRC-42 to AC-SRC-52, D-191, D-192 (grouped count client-side), codes `MQ1910`, `MQ1903`, `MQ1905`, `MQ4014`, `MQ4015` widened; `@JoinSource`, `@SourceColumn`, `MQ3039`'s check and `MQ3044` (R-PROC-44, AC-PROC-46, D-189, D-190); `@Aggregate`'s `orderBy`, `filter`, `scale`, `FIRST_BY`, `BigDecimal` `AVG`, `FilterDefinition` and `MQ3045` (R-PROC-45, AC-AGG-26, AC-PROC-47, D-188) | `api/17` R-SRC-08, R-SRC-11, R-SRC-12, R-SRC-14, R-SRC-15, R-SRC-18, R-SRC-21, R-SRC-22, `api/13` R-AGG-16, `vendor/40` R-VND-21, R-VND-30 |
| RFC 0022 (D-199) | Part D joined-entity row counts, recorded INNER hop to the attached root, filtered COUNT coalesced over empty input, and `@Aggregate.entityJoin`; R-AGG-17, R-AGG-19, R-PROC-47, MQ3046 widened, AC-AGG-31, AC-AGG-32, AC-PROC-50 | `api/13` R-AGG-17, R-AGG-19, `api/17` R-SRC-23, `processor/30` R-PROC-47, `processor/32` MQ3046 |
| RFC 0023 (D-204, D-205, D-206, D-208, D-209) | Key groups on child loads, `KeyGroups`, `GroupingRule`, `ChildQuery#keyGroups`, `groupWhen`; R-FCH-18, AC-FCH-19 to AC-FCH-25, codes `MQ1708`, `MQ2607`, `MQ2608`, `MQ1512` narrowed | `api/15` R-FCH-18, `reference/90` §2 |
| RFC 0023 (D-204, D-206, D-207, D-208, D-210) | Key groups on keyed reads, `ModelQuery.Builder#keyGroups`, `ModelQuery#keyGroups`, `ModelQuery#buildQuery(cb, phase, options, perRound)` public `@EngineFacing`, locked rounds in sorted key order; R-EXE-18, R-EXE-14 key-groups bullet, AC-EXE-25 to AC-EXE-29, code `MQ2215` | `engine/20` R-EXE-18, R-EXE-14 |
| RFC 0023 (D-207) | Spring `findAllByKeys` and `findByKey` over a grouped query pass through; R-SPR-15 | `integration/50` R-SPR-15 |
| RFC 0002 (D-128) | §Outcome 1 literal filters; R-FLT-19, AC-FLT-20 | `api/12` R-FLT-19, `api/16` R-INS-09 |
| RFC 0002 (D-128) | §Outcome 2 constants; R-COL-27, AC-COL-32 | `api/10` R-COL-27, `vendor/40` R-VND-16 |
| RFC 0002 (D-128) | §Outcome 3 bound arguments; R-COL-26, AC-COL-31 | `api/10` R-COL-26 |
| RFC 0002 (D-128) | §Outcome 3 plan cache, volatile function; R-FLT-09 binds | `api/12` R-FLT-09 |
| RFC 0002 (D-128) | §Outcome 4 deferred cast; codes `MQ1502`, `MQ1508` | `reference/90` §2 |
| RFC 0010 (D-131) | §1 the claim pattern, a locked key read then a `whereKeys` write; AC-WRT-47 | `api/14` R-WRT-50 |
| RFC 0010 (D-129) | §4 `Expr.nextval`; R-COL-28, R-VND-18, AC-COL-33, code `MQ1509` | `api/10` R-COL-28, `vendor/40` R-VND-18, `reference/90` §2 |
| RFC 0010 (D-130) | §4 amended, `nextval` in writes through `setExpression(column, ExpressionField)`; R-WRT-53, AC-WRT-46, code `MQ1613`; `Assignment.Computed` | `api/10` R-COL-28, `api/14` R-WRT-53, `reference/90` §2, `delivery/61` |
| RFC 0010 (D-130) | §4 amended, computed insert values through `InsertSupport`'s six-argument `insertValues` | `vendor/40` R-VND-14 |
| Adopter gaps §3 M17 | docs and TCK for what already works (Gradle tab, view root, runtime `groupBy`, `date_trunc`, counter update) | `docs/site`, `delivery/60` |
| Adopter gaps §3 M18 | row locks on reads (rows 1, 2); D-127 | `api/11` R-QRY-17, `engine/20` R-EXE-14 |
| Adopter gaps §3 M19 | literal filters and bound arguments (rows 6, 9, 11); D-128 | `api/12` R-FLT-19, `api/10` R-COL-26, R-COL-27 |
| Adopter gaps §3 M20 | `RETURNING` and conflict extensions (rows 3, 4, 5, 8); D-129, D-130, D-131 | `api/10` R-COL-28, `api/14` R-WRT-50, R-WRT-53 |
| Adopter gaps §3 M21 | F4 generated-code nullness; D-135 | `processor/30` R-PROC-32, `processor/31` R-GEN-36 |
| Adopter gaps §1, §3 M22 | F2 / sugg. 10, scalar FK (Q-14); D-136, D-137 | `api/10` R-COL-29, `processor/30` R-PROC-33, `api/13` R-AGG-15, `reference/90` §2 |
| RFC 0011 (D-133) | §1-§2 declared target vendors, checked per factory and at Spring startup; R-VND-19, R-SPR-17, AC-VND-15, AC-SPR-21, code `MQ4012` | `vendor/40` R-VND-19, `integration/50` R-SPR-17, `reference/90` §5 |
| RFC 0011 (D-133, D-138, D-139) | §3 the offline boot and the dry run, `PortabilityCheck`, the sweep; R-VND-20, R-INS-10..12, AC-INS-10, AC-INS-12, code `MQ4013` | `api/16` R-INS-10..12, `vendor/40` R-VND-20, `delivery/61` |
| RFC 0011 (D-133) | §3-§4 the TCK conformance run on both lines, what the dry run cannot decide; AC-INS-11 | `api/16` AC-INS-11, `delivery/60` §2, `docs/site` portability page |
| RFC 0025 Part A (D-222) | COUNT page content via a second NO_COUNT pass, inline fallback and report line labels; AC-INS-13, amended AC-INS-12 | `api/16` R-INS-11, R-INS-12, AC-INS-12, AC-INS-13 |
| RFC 0025 Part B, Part D (D-223) | record and replay: `CallRecorder`, `RecordedCall`, `replay`, `leaveOut`, replay fidelity on the limits list; AC-INS-14 (a wrapped executor and a Spring repository); the Spring `ModelQueryExecutorDecorator` SPI, AC-SPR-22; `of(PersistenceUnitInfo)` and dropped properties, R-INS-16, AC-INS-15; blanked connection keys (R-VND-20, AC-INS-16); unversioned-target head lines, log-line docs, JUL reset note | `api/16` R-INS-12, R-INS-14..16, AC-INS-14..16, `vendor/40` R-VND-20, `integration/50` R-SPR-18, AC-SPR-22, `delivery/61` |
| RFC 0025 Part C (D-224) | child statements on placeholder keys: the depth-first walk after a reached call, two placeholders by declared key type, one key-group round, a refused parent walks no children, the not-API engine entry `ChildStatements.run` on D-139's allow-list; AC-INS-17, amended AC-INS-12 and the limits list | `api/16` R-INS-12, R-INS-17, AC-INS-12, AC-INS-17, `SPEC.md` INV-7, `delivery/61`, `reference/92` D-139 |
| RFC 0026 Parts A, B, C, D (D-228..D-244) | select audit: module, shaded agent, call-site capture, tagging, read hooks, unselected reads, serializer and ignore rules, thread label, report, fork files and merge, session failure on missing agent, engine seam contract and inactive observer (D-241, D-242), public allow-list (D-243), newest-run merge (D-244); R-INS-18..22, AC-INS-18..24 | `api/16` R-INS-18..22, AC-INS-18..24, `SPEC.md` INV-7, `delivery/61`, `docs/site` select-audit page |
| RFC 0027 Part C (D-249, D-258) | Filters through an element collection: the table constant only with such a filter (D-46 amended), `ColumnField.element`, paths into embeddable elements, the semi-join; R-PROC-13, R-COL-08, R-EXE-16 "When", AC-PROC-68, AC-EXE-30 | `processor/30` R-PROC-13, `api/10` R-COL-08, `engine/20` R-EXE-16 |
| D-257 | `QueryAssert#values`, `QueryAssert#map`, `ValueChildAssert` and `MapChildAssert`; R-INS-06, AC-INS-25 | `api/16` R-INS-06 |
| D-263 | Map child value filters, filtered bounds and `MQ1714`; R-FCH-20, AC-FCH-47 to AC-FCH-49 | `api/15` R-FCH-20, `api/16` R-INS-06 |
| RFC 0034 Part A (D-296, D-305) | Parameter diagnostics `MQ1512`, `MQ1513` and `MQ1514`, AC-COL-61 and AC-COL-74 | `api/10` R-COL-40, `api/15` R-FCH-18, `reference/90` §2 |
| RFC 0034 B (D-299..D-302) | Source compositions, AC-SRC-77..80 | `api/17` R-SRC-02/12/16/21, `engine/20` R-EXE-03/15 |
| RFC 0037 | Part B request filters, AC-FLT-40 and AC-FLT-41 (TCK `RequestFiltersTest`, Tier 1 on both Hibernate lines), AC-FLT-42 and AC-FLT-43 (JPA) | `api/12` R-FLT-30, R-FLT-31 |
| M52.14 (D-402, D-403) | Bound values and scratch builds, AC-FLT-47 to AC-FLT-49, AC-WRT-51, AC-EXE-34 | `api/10` R-COL-18, `api/12` R-FLT-08, R-FLT-17, R-FLT-21, `engine/20` R-EXE-16, `vendor/40` R-VND-24 |
| M52.24 (D-404) | A to-one below an entity join in a semi-join, AC-EXE-35 (TCK `EntityJoinSemiJoinTest`, Tier 1 on both Hibernate lines) | `engine/20` R-EXE-16 |
| M52.25 (D-405) | A to-one below an entity join in a sub-query of the filter's own, AC-EXE-36 (TCK `EntityJoinSemiJoinTest`, `EntityJoinTargetIdTest`, `JoinedTreatShapesTest`, Tier 1 on both Hibernate lines) | `engine/20` R-EXE-16, `api/12` R-FLT-11, R-FLT-12 |
| M52.26 (D-406) | Lifted columns and an `exists` nested on its own path, AC-FLT-50 (core `SubSelectTest`; TCK `LiftedRightPathTest`, `NestedExistsSamePathTest`, `LiftedColumnTest`, `TreatStatementsTest`, `TreatCellsTest`, `EntityJoinSemiJoinTest`, `BulkWriteTest`, Tier 1 on both Hibernate lines) | `api/12` R-FLT-11, R-FLT-17, R-FLT-27, `engine/20` R-EXE-16 |
| M52.27 (D-407) | A built statement gains no join, AC-EXE-37 (core `BuiltStatementTest`; TCK `BuiltContextsTest`, `BuiltStatementJoinsTest`, `LiftedRightPathTest`), AC-EXE-38 (`TreatStatementsTest`, `TreatMappingVariantsTest`, `LiftedRightPathTest`) and AC-FLT-51 (`LiftedRightPathTest`), Tier 1 on both Hibernate lines | `engine/20` R-EXE-05, `engine/21` R-PAG-13, `api/12` R-FLT-27, `delivery/60` |
| M52.15 (D-420) | Write guards: converted conflict keys, one foreign key under two names, `java.util.Date` assignments and a `NULL` version, AC-WRT-52 to AC-WRT-55 (core `InsertDefinitionTest`, `OneForeignKeyTest`; jpa `WriteAssignmentTest`; TCK `OneForeignKeyWriteTest`, `SharedColumnWriteTest`, `DateAssignmentTest`, `NullVersionWriteTest`, Tier 1 on both Hibernate lines) | `api/14` R-WRT-13, R-WRT-16, R-WRT-34, R-WRT-37, R-WRT-49 |
| M52.34 (D-421) | `doUpdate` paths across an association, AC-WRT-56 (core `OneForeignKeyTest`; TCK `AssociationPathWriteTest`, Tier 1 on both Hibernate lines) | `api/14` R-WRT-13, R-WRT-34, `vendor/40` R-VND-13 |
| M52.35 (D-422) | To-ones written by id, AC-WRT-57 (core `OneForeignKeyTest`, `KeyPartTest`; TCK `ToOneByIdWriteTest`, `ToOneKeyWriteTest`, Tier 1 on both Hibernate lines) | `api/14` R-WRT-14, R-WRT-27, R-WRT-30, R-WRT-39 |
| M52.36 (D-423) | Foreign keys the provider joins or cannot place, AC-WRT-58 (core `OneForeignKeyTest`, `ForeignKeyCheckTest`; jpa `ForeignKeyColumnExecutionTest`; TCK `ForeignKeyWriteTest`, `JoinedTargetWriteTest`, `ForeignKeyCopyWriteTest`, `TypeVariableWriteTest`, Tier 1 on both Hibernate lines) | `api/10` R-COL-29, `api/14` R-WRT-14, R-WRT-27, R-WRT-34, `vendor/40` R-VND-13 |
| M52.29 (D-424) | `java.util.Date` model columns in writes and filters, AC-WRT-59 (TCK `DateModelWriteTest`, Tier 1 on both Hibernate lines) | `api/12` R-FLT-08, `api/14` R-WRT-14, R-WRT-30, R-WRT-49 |
| M52.30 (D-425) | `RIGHT` and `FULL` in write key selects, AC-WRT-60 (TCK `RightPathWriteTest`) | `api/14` R-WRT-17 |
| M52.31 (D-426) | `on(...)` in `exists`, AC-FLT-52 (TCK `CustomPredicateJoinConditionTest`) | `api/12` R-FLT-11 |
| M52.32 (D-431) | RIGHT joins, AC-FLT-63, AC-COL-79, AC-ERR-03, AC-QA-15 | R-FLT-27, R-EXE-16, R-VND-26, R-QA-19 |
| M52.37 (D-433) | Physical foreign key width, AC-VND-31 | `vendor/40` R-VND-13 |
| M52.47 (D-433) | Copies of a to-one, AC-WRT-63 (core `OneForeignKeyTest`, `DiagnosticRowsTest`, jpa `ForeignKeyColumnExecutionTest`, TCK `TypeVariableWriteTest`, `ForeignKeyCopyWidthTest`, `ForeignKeyColumnCountTest`) | `api/14` R-WRT-14, R-WRT-34 |
| M52.48 (D-434) | To-one values and mapping, AC-WRT-64, AC-VND-32 (TCK `OrdinaryValueTest`, `ValueKeyTest`, `SpecialValueTest`, `AggregateValueTest`, `NestedKeyTest`, `ForeignKeyColumnCountTest`, `TypeVariableWriteTest`) | `api/14` R-WRT-14, R-WRT-30, R-WRT-34, `vendor/40` R-VND-13 |
| M52.54 (D-435) | The write gate, AC-WRT-65, AC-VND-33, AC-INS-43, AC-ERR-06 (core `WriteGateTest`, TCK `MultiTableInsertTest`, `WriteTraitsTest`) | INV-11, `api/14` R-WRT-54, `vendor/40` R-VND-13, R-ERR-07 |
| M52.55 (D-436) | AC-WRT-66, AC-VND-34, AC-INS-44, AC-ERR-07 | INV-11, R-WRT-55, R-VND-13, R-ERR-06 |
| M52.63 (D-438) | Partial mapping answers and reported key parts, AC-WRT-57, AC-WRT-58, AC-WRT-64, AC-WRT-65, AC-WRT-67 (core `OneForeignKeyTest`, `WriteGateTest`, jpa `ForeignKeyColumnExecutionTest`, TCK `PartialWriteTest`, `AssociationPathWriteTest`, `NestedKeyTest`, `ForeignKeyCopyWriteTest`, `OrdinaryValueTest`, `TypeVariableWriteTest`, `ToOneKeyWriteTest`) | INV-11, R-WRT-14, R-WRT-27, R-WRT-30, R-WRT-34, R-WRT-54 to R-WRT-56, R-VND-13, R-ERR-06 |
| M52.67 (D-439) | Destinations of inserts and conflict assignments, AC-WRT-68, AC-VND-35 (core `OneForeignKeyTest`, TCK `InsertDestinationTest`, `AggregateValueTest`, `ForeignKeyColumnCountTest`, `NestedKeyTest`, `TypeVariableWriteTest`) | INV-11, R-WRT-14, R-WRT-30, R-WRT-34, R-VND-13 |
| M52.64 (D-440) | Refusals by what this Hibernate stores, AC-WRT-69, AC-VND-36, amended AC-WRT-56, AC-WRT-57, AC-WRT-63, AC-WRT-65, AC-INS-43 (core `WriteGateTest`, `OneForeignKeyTest`, TCK `HibernateLineTest`, `ParentWriteFactsTest`, `MultiTableInsertTest`, `KeyAssignmentTest`, `ReferencedKeyCopyTest`, `InverseCopyTest`, `AggregateValueTest`, `ForeignKeyCopyWidthTest`, `TypeVariableWriteTest`) | INV-6, INV-11, R-WRT-14, R-WRT-34, R-WRT-54, R-WRT-57, R-VND-13, R-ERR-07 |
| M52.44 (D-432) | AC-COL-80–81, AC-ERR-04–05, AC-QA-16–17 | R-COL-35, R-VND-26, R-ERR-06, R-QA-19 |
| M52.40 (D-427) | Multi-table deletes, AC-WRT-61 (TCK `OwnCollectionDeleteTest`) | `api/14` R-WRT-11, R-WRT-17 |
| M52.42 (D-428) | Restrictions, AC-WRT-62 (TCK `RestrictedDeleteTest`) | `api/14` R-WRT-11, `vendor/40` R-VND-13 |
| M52.28 (D-419) | Every read of a path agrees, by enumeration, AC-QA-13 (TCK `ToOneReadsAgreeTest`, `EmbeddableReadsAgreeTest`, `EntityJoinReadsAgreeTest`, `TreatedRootReadsAgreeTest`, `TreatedPathReadsAgreeTest` on H2; `WrittenReadsAgreeTest`, Tier 1; both Hibernate lines) | `delivery/60` R-QA-19 |
| M52.18 (D-418) | Matchers for every `Filters` operator, nested and join-plan child assertions, empty assertions and the replay mark, AC-INS-36 to AC-INS-42 (`model-query-test` `FilterMatchers*Test`, `NestedQueryAssertTest`, `QueryAssertTest`, `ChildQueryAssertTest`; `portability` `ReplayMarksTest`; TCK `RecordedCallPortabilityTest`) | `api/16` R-INS-06, R-INS-07, R-INS-12, R-INS-15 |
