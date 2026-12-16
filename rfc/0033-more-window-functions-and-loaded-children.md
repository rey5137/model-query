# RFC 0033 — More window functions, and a loaded-child check for the select audit

- **Status:** accepted (2026-12-16) as D-290 and D-291, after two architect reviews of the public shape and the
  acceptance spike ([Spike results](0033-spike-results.md)), whose three changes are folded in below; built as M43 in
  0.19.0 (D-291). Scope set by D-289: 0.19.0 ships RFC 0032 and this RFC.
- **Affects:**
  - **`processor/30`:** R-PROC-36 (`@Window`'s new functions and members: conditions 1 to 8, the fallback term
    included in 1 and 8); the `@Window` row.
  - **`processor/31`:** R-GEN-38 (the new terms through withers on `WindowField`); R-GEN-29 and R-GEN-30 (the
    `@Selected` set carries the plan's load marks); R-GEN-31 and AC-GEN-19 (a finisher's copy carries them); the
    generated subtype-scope `Row` adapter forwards the marks.
  - **`processor/32`:** `MQ3032` (the new conditions); AC-PROC-32 extended.
  - **`api/17`:** R-SRC-04 (the value, determinism and frame rules for the new functions; `LAG`/`LEAD` offset and
    fallback); AC-SRC-05 extended; new AC-SRC-76.
  - **`api/10`:** R-COL-21 and AC-COL-21 (marks stay out of equality), R-COL-22 and AC-COL-22 (`selectedIn` carries
    the marks), R-COL-35 (a fallback term's treats); new `ChildProperty<M>`.
  - **`api/15`:** R-FCH-03 (an unloaded child holds an empty value, and `@Selected` tells it from a loaded empty one);
    R-FCH-08 (`loaded` in `afterMap`, a finisher and an enricher); R-FCH-17, R-FCH-19, R-FCH-20 (join-plan, value and
    map children answer as keyed ones).
  - **`engine/20`:** R-EXE-05 (a fallback term is a read field).
  - **`api/16`:** R-INS-20 (a `Model#property` rule for `modelquery.selectAudit.ignore`; a read of an unloaded child
    points at `loaded`); AC-INS-20 extended (value and map children loaded through a join plan); new AC-INS-28,
    AC-INS-29.
  - **`vendor/40`:** the `SourceRenderer#window` contract: render every `WindowSpec` component or throw.
  - **`delivery/61`:** the new `@Incubating` members.
  - **`reference/92`:** D-289 (scope, recorded with this draft), D-290 (this RFC's decision), D-291 (milestone).
    D-240 stands unchanged.
  - **`model-query-annotations`:** `WindowFunction`'s four constants; `Window#offset`, `#buckets`, `#nth`, `#fallback`,
    `#fallbackValue`.
  - **`model-query-core`:** `WindowSpec` gains the integer term and the fallback (its old constructor goes);
    `WindowField#withOffset`, `#withBuckets`, `#withNth`, `#withFallback(SelectField)`, `#withFallback(C)`;
    `ChildProperty<M>`, extended by `ChildField`, `CorrelatedChildField`, `ValueChildField` and `MapChildField`;
    `SelectSet#loaded(ChildProperty<M>)`; the engine-facing `Row#loadMarks()`.
  - **`model-query-hibernate`:** `HibernateSourceRenderer#window` renders the new functions.
  - **`model-query-jpa`:** the executor marks every row it maps under a plan, through a marked `RowSelection`.
  - **`model-query-select-audit`:** property rules, matched at read time; value and map children loaded through a join
    plan count as loaded (a fix); `SelectSet#loaded` reads nothing the audit tags.
  - **`model-query-processor`:** `MQ3032`'s new checks; the withers in generated code; the subtype-scope adapter
    forwards `loadMarks()`; `SELECTED_FIELDS` unchanged.
  - **`model-query-tck`:** the window fixtures and hand-written SQL per vendor; the loaded-child cases.
  - **Docs:** the source-models, fetch-plan and select-audit pages; `comparison.md`'s "choose Blaze-Persistence for
    `NTILE` or `PERCENT_RANK`" line goes.
  - No `INV-*` changes. Every existing definition renders the same SQL; no snapshot changes. Generated code changes
    only for a `@Join` with a subtype scope (its adapter forwards one more method).
- **Discussion:** `docs/plan/candidates.md` #5 (the Blaze-Persistence source review, 2026-12-06), and a select-audit
  report from an adopter whose shared builder reads a child that some plans don't load.

## Summary

Two independent parts, both small and both `@Incubating`.

**Part A — more window functions.** `@Window` (R-PROC-36, R-SRC-04) gains `NTILE`, `PERCENT_RANK`, `CUME_DIST` and
`NTH_VALUE`, and `LAG`/`LEAD` gain an offset and a fallback. Each stays a closed, typed descriptor: the processor
checks the argument, the integer term, the fallback, the result type, the order and the frame (`MQ3032`), and the
engine closes the order of every function whose value depends on position (R-SRC-04's determinism rule). No new vendor
fact is expected: every Tier-1 database runs all of them, which the acceptance spike confirms per version and
Hibernate line.

**Part B — "will the plan fill this child?".** A mapped row holds `List.of()` for a child its plan doesn't load
(R-FCH-03), so a builder shared by several plans can't tell "no lines" from "lines not loaded", and reading the child
to find out is an unselected read the select audit fails (R-INS-20). The audit stays as it is. The `@Selected` set
gains `loaded(child)`, which answers from the plan and reads no property, and `modelquery.selectAudit.ignore` gains a
`Model#property` rule for readers that can't be changed.

## Motivation

**Part A.** The comparison page tells readers to pick Blaze-Persistence for `NTILE` or `PERCENT_RANK`
(`comparison.md`, "When to choose something else"). The cases are common in reports: quartiles (`NTILE(4)`), a
percentile column (`PERCENT_RANK`, `CUME_DIST`), "the second-highest sale per region" (`NTH_VALUE`), "the value four
weeks ago, or zero" (`LAG(total, 4, 0)`). Today `LAG` and `LEAD` read one row only and return `NULL` at the edge, and
the rest can't be written at all, short of a `QueryCustomizer` that can't reach a source's CTE.

**Part B.** An adopter's report service builds one DTO from an `Order` model in a shared method. Two plans load the
`lines` child; a third, for a summary screen, doesn't. The shared method reads `order.lines()` to sum them:

```java
static OrderDto toDto(Order order) {
    BigDecimal total = order.lines().stream().map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    ...
}
```

Under the summary plan the sum is silently zero. The select audit catches this (D-232): the read of an unloaded
`@Child` throws `UnselectedColumnRead`, which is the audit's purpose and stays. But the fix has nowhere to go. The
method can't ask whether the child was loaded without reading it, the `@Selected` set holds columns, joined columns,
computed and aggregate values only (R-GEN-29), and `modelquery.selectAudit.ignore` matches reading frames
(`Class#method`), so ignoring the shared method would hide its column reads as well.

## Design

### Part A — Window functions (R-PROC-36, R-SRC-04, R-GEN-38)

```java
@SourceModel(root = SaleEntity.class)
public record SaleStats(
        @PrimaryKey Long id,
        String region,
        BigDecimal total,
        @Window(function = NTILE, buckets = 4, partitionBy = "region", orderBy = "total desc") Long quartile,
        @Window(function = PERCENT_RANK, partitionBy = "region", orderBy = "total") Double percentile,
        @Window(function = CUME_DIST, partitionBy = "region", orderBy = "total") Double cumulative,
        @Window(function = NTH_VALUE, argument = "total", nth = 2, partitionBy = "region", orderBy = "total desc",
                frame = ROWS_UNBOUNDED_PRECEDING_TO_UNBOUNDED_FOLLOWING) BigDecimal secondHighest,
        @Window(function = LAG, argument = "total", offset = 4, fallbackValue = "0", partitionBy = "region",
                orderBy = "soldAt") BigDecimal fourBack) {}
```

**New annotation members.** Whether a member is written is read from the annotation mirror's explicit values
(`AnnotationMirror#getElementValues`), not from its default, so any member written on a function that doesn't take it
is refused (`MQ3032`), `offset = 1` on `NTILE` included:

| Member | Type, default | Taken by | Rule |
|---|---|---|---|
| `offset` | `int`, `1` | `LAG`, `LEAD` | at least 1 |
| `buckets` | `int`, none | `NTILE` (required) | at least 1 |
| `nth` | `int`, none | `NTH_VALUE` (required) | at least 1 |
| `fallback` | `String`, none | `LAG`, `LEAD` | a term, resolved as `argument` is (R-PROC-36 conditions 1 and 8): an attribute path, or in a grouped source a `@GroupBy` key or an `@Aggregate` field; its type is the argument's (INV-3) |
| `fallbackValue` | `String[]`, none | `LAG`, `LEAD` | at most one element, a literal of the argument's type (grammar below); `{""}` is the empty string. Not with `fallback` |

**`fallbackValue`'s grammar,** checked at compile time against the argument's Java type (a primitive as its boxed
type); anything else is `MQ3032`:

- `Byte`, `Short`, `Integer`, `Long`, `BigInteger`: an optional `-` and decimal digits, in the type's range;
- `Float`, `Double`, `BigDecimal`: an optional `-`, digits, and an optional `.` and digits; no exponent, `NaN` or
  `Infinity` (MySQL has no `NaN`), and a `Float` or `Double` value must be finite;
- `String`: the element as written;
- `Boolean`: `true` or `false`;
- an attribute with a converter, an enumerated or temporal attribute, or any other type: refused (use `fallback`).
  A statically visible mapping (`@Convert` honouring `attributeName` scoping and `disableConversion`, enumerated,
  temporal) is `MQ3032` at compile time; an auto-applied converter, knowable only from the provider, is refused at
  rendering through `OperandBinder.converts` (after `typesBy`, R-VND-24) with `MQ1508`.

The stored value is one of `String`, a boxed primitive, `BigDecimal` or `BigInteger`, all immutable (INV-9).

**What the fallback means.** It is SQL's default: it replaces the value only where the offset row lies outside the
partition, never a `NULL` the offset row holds, which stays `NULL`. A `fallback` term is read from the current row,
not from the offset row. The docs say both.

**The `fallback` term's restriction (spike).** A `fallback` term is refused when either the argument or the fallback
converts, or their enumerated or temporal mappings differ: statically (`MQ3032`; `withFallback(SelectField)` throws)
and, for an auto-applied converter, at rendering (`MQ1508`). A window expression is never a fallback. Relaxing the rule
to equal converters is left open as a later compatible change.

**The functions** (R-PROC-36 gets a table in place of the prose lists of conditions 2, 3, 4, 5 and 7):

| Function | Argument | Integer term | Result type | `orderBy` | Frame | Order closed by the key (R-SRC-04) |
|---|---|---|---|---|---|---|
| `NTILE` | none | `buckets` | `Long` | required | none | yes: a bucket edge splits ties by position |
| `PERCENT_RANK` | none | — | `Double` | required | none | no: peers share a value, as with `RANK` |
| `CUME_DIST` | none | — | `Double` | required | none | no: peers share a value |
| `NTH_VALUE` | required | `nth` | the argument's | required | a `ROWS` frame, required | yes, as `FIRST_VALUE` |
| `LAG`, `LEAD` | required | `offset` | the argument's | required (as today) | none (as today) | yes (as today) |

Why each rule:

- **`orderBy` required** for all five: without one every row is a peer, so `PERCENT_RANK` is 0, `CUME_DIST` 1 and
  `NTILE` and `NTH_VALUE` arbitrary. R-PROC-36 condition 4 already says an order-dependent function names its order.
- **No frame** on `NTILE`, `PERCENT_RANK` and `CUME_DIST`: SQL defines them over the partition, and the databases
  ignore or reject a frame; condition 7 refuses rather than drops it.
- **A `ROWS` frame on `NTH_VALUE`**, as on `FIRST_VALUE` (conditions 5 and 6): its default frame ends at the current
  row, so without one the second value of the partition is `NULL` on the first row, which reads as a bug.
- **`NTH_VALUE` renders neither `FROM LAST` nor `IGNORE NULLS`**: neither MySQL nor PostgreSQL 14 to 17 supports
  them, and a closed descriptor carries only what every Tier-1 database runs. Under the whole-partition frame and with
  no ties, `FROM LAST` is `NTH_VALUE` over the reversed order; with ties it isn't, since the appended key stays
  ascending (R-SRC-04).
- **Result types.** `NTILE` is `Long`, as the ranking functions are, whatever integer width the database returns
  (Hibernate 6.6 has no `ntile` descriptor, so the Hibernate provider's function contributor registers a private
  `mq_ntile` that renders `ntile` with a `Long` result: an implementation note, no API change);
  `PERCENT_RANK` and `CUME_DIST` are `Double` on every database (PostgreSQL `double precision`, MySQL and H2 `DOUBLE`).

**The integer terms are `Integer` Criteria literals**, never `Long` (PostgreSQL's `lag`, `lead`, `ntile` and
`nth_value` take `integer`: an `int8` term fails with "function ntile(bigint) does not exist") and never an SQL
fragment (P-5). They are compile-time constants, so a literal carries no injection risk. Vendors disagree on where a
bound `?` is accepted (MySQL takes one for `LAG`'s offset only from 8.0.22; H2 wants a constant), and Hibernate may
bind a Criteria literal, so the spike pins whether the provider inlines or binds them on each line. If a vendor
rejects a bound term, `model-query-hibernate` first forces the term inline; only if that can't be done does the
function get a `SourceFeature` fact and `MQ4015`, recorded as a D-n before the build.

**Rendering.** `WindowSpec` (core, `@EngineFacing`, so japicmp excludes it) gains `int term` (the offset, buckets or
position; `0` where none) and `Expression<?> fallback` (`null` where none). Its old five-argument constructor is
removed, not kept as an overload, so the compiler finds every caller: `WindowSpec#withOrder` (which every
order-sensitive window goes through, so a kept overload would silently render `lag(x, 4, 0)` as `lag(x)`),
`WindowField`, and the executor's inline-count window.

`WindowField` takes the new terms through withers named after the annotation members, as it takes `named(...)`:
`withOffset(int)`, `withBuckets(int)`, `withNth(int)`, `withFallback(SelectField<M, C>)` and `withFallback(C value)`.
`C` is the field's result type, which R-PROC-36 condition 3 makes the argument's type for `LAG` and `LEAD`; generated
code is held to it, and hand-written code is checked at the call. Each wither throws `IllegalArgumentException` on a
function that doesn't take its member, an integer below 1, or a fallback beside the other kind of fallback;
`withFallback(C)` also throws unless the value's class is one of the grammar's kinds (a `Float` or `Double` finite)
and the argument has no statically visible converter and is neither enumerated nor temporal, since `cb.literal` would
skip the converter and MySQL could coerce the value silently; an auto-applied converter is refused at rendering
(`MQ1508`, above). The processor calls a wither only for a field that writes the member, so
no existing generated window changes.

An unwritten `offset` is stored as 1, and `lag(x)` is rendered when the offset is 1 and there is no fallback, so
`LAG(total)` and `LAG(total, offset = 1)` are one field and no snapshot changes. The term and the fallback are part
of `WindowField`'s `equals` and `hashCode`, and of its `name()` (`lag(total, 4)`), as value semantics; a fallback term
joins the window's read fields (R-EXE-05, which also feed the parameter and join-filter checks), its
source-vocabulary check, and its treat check under the argument's `TreatUse`, `AGGREGATE` (R-COL-35).

`HibernateSourceRenderer#window` renders the new functions on both lines, with Hibernate's typed methods where both
lines have them and `windowFunction` by name otherwise, as today. No `SourceRenderer` signature changes; its
contract gains "render every `WindowSpec` component, or throw", since today's `LAG`/`LEAD` cases would compile while
ignoring the offset and the fallback (AC-SRC-05 is the guard).

**What stays out.** `PERCENTILE_CONT`/`PERCENTILE_DISC` (ordered-set aggregates, MySQL has neither), `IGNORE NULLS`,
`FROM LAST`, `GROUPS` frames and numeric frame offsets (`ROWS 3 PRECEDING`): a later RFC if asked for. A window stays
a select item of a source's CTE (R-PROC-36's `MQ3033` and R-SRC-04's predicate rule are unchanged).

### Part B — `SelectSet#loaded` and a property ignore rule (R-GEN-29, R-COL-22, R-INS-20)

```java
@QueryModel(root = OrderEntity.class)
public record Order(@PrimaryKey Long id, @Child(foreignKey = "orderId") List<Line> lines,
                    @Selected SelectSet<Order> selected) {}

static OrderDto toDto(Order order) {
    BigDecimal total = order.selected().loaded(QOrder.LINES)
            ? order.lines().stream().map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add)
            : null;
    ...
}
```

**`ChildProperty<M>`** (core, `@Incubating`) is a sealed interface with `String name()`. Its four permitted subtypes
are `ChildField<M, C>`, `CorrelatedChildField<M, C>`, `ValueChildField<M, E>` and `MapChildField<M, K, V>`. Each is
`non-sealed` so generated code and the engine can implement it. Passing a lambda to `loaded` or implementing
`ChildProperty` directly fails at compile time (D-295).
Marks key on the child's `name()`, as the audit's bits do: the engine wraps a `CorrelatedChildField` in a
`ChildField`, so identity or equality would answer `false` for correlated children.

**`SelectSet#loaded(ChildProperty<M> child)`** (`@Incubating`): `true` when the plan this row was mapped under fills
the child, whether or not it finds any rows; `false` otherwise. It never reads the model, so the select audit sees no
read. "Fills" is the plan's promise, not the field's state at the moment of the call:

- **In `afterMap` and a finisher** (R-FCH-08), which run per row before any plan round, `loaded` already answers
  `true` while the field still holds its empty value. The docs say so; AC-INS-28 pins it.
- **After the executor returns**, `loaded(c)` is `true` exactly when the field holds what the plan loaded.

It answers `false` by design for: a model mapped with no plan or by a stream's direct mapping (which refuses a plan
that loads children); a child an enricher fills through `with` (R-FCH-08), which no plan names; a copy rebuilt with
`SelectSet.of(...)` or `null` (R-GEN-31); and rows a `persist` returns (R-WRT-48). The primary-key-first page, keyset
pages and the export loop answer right, since each page maps its full rows under the query's plan. A recorded call's
replay (R-INS-15) maps no row (the stub stops at the first statement), so `loaded` never meets one.

**Where the marks come from.** Only the executor marks a row, never `buildQuery` or `BuiltQuery#map`, which a caller
can run without the plan. Rows are built at about a dozen executor sites, and missing one would answer a silent
`false`, so the marks don't go in per site: the executor derives one marked `RowSelection` per (built query, plan),
and every row built from it carries the marks. The marks object is immutable and names, per join path, the children
the plan loads for the model mapped there: the query's own plan for the root, a child plan for a child's rows, and the
join plan for a `@Join` model's scoped row (matched by the join's field name, as the audit matches it). A scoped row
resolves its join's full path, not one scope per call, since the subtype adapter below skips a level. Marks objects
are interned lazily on the immutable `FetchPlan` (or per execution where a plan is built per call), never in a global
map, which would leak with plans built per request.

For a hand-written scope without a property path, only unnamed joins with the same join key supply marks.
Two properties can share that key when their nested marks agree. If they differ, even when one plan only
selects columns, the scope and its descendants carry the ambiguity. Both plans remain usable. Calling
`loaded` on the scoped set throws `MQ1703` and names the properties that need distinct aliases or paths (D-294).

**`Row#loadMarks()`** is `@EngineFacing`, a default answering `UNKNOWN`; `ValueRow` overrides it (an audit seam whose
signatures stay; it gains a component). The processor's generated `Row` adapter for a `@Join` with subtype columns
forwards only the methods it names, so it would answer `UNKNOWN` for a marked row: it now forwards `loadMarks()` too,
which changes the goldens with a subtype scope. `raw` can't carry the marks instead, since the audit instruments it.
A set mapped from an `UNKNOWN` row (an adapter compiled before this change) throws `IllegalStateException`
("regenerate") from `loaded`, never a silent `false`; an unmarked row the executor knowingly maps with no plan answers
`NONE`, which is `false`.

**Carrying the marks.** `selectedIn(row)` on an unmarked row behaves as today, `this` on a full selection included.
For a marked row the set is memoised in the marks object, keyed by the selection mask, so two rows of the same
selection under the same plan share one instance and concurrent queries under different plans don't overwrite one
slot on the static `SELECTED_FIELDS` (R-COL-22 and AC-COL-22 are amended to say so).
The memo also checks source set identity because the mask indexes that set's order. It holds the source weakly
and the mask and result strongly so successive marked selections can release earlier sets (D-292).

**Marks stay out of equality.** `equals`, `hashCode` and `toString` ignore them, so a mapped record still equals one
built with `SelectSet.of(...)` (R-COL-21), and the audit's selection labels, keyed by set equality, don't split.
`with` and `without` return a set without marks, since a changed set no longer describes what the mapped row
holds, and a set used as a selection ignores them. A record child load
copies the parent through its canonical constructor and passes the set along (R-GEN-31), so the copy answers as the
original; a class model keeps its instance.

**One source of truth with the audit.** The audit already computes "this child was loaded by the plan" for a tag's
selected bit. `loaded` and that bit must agree; AC-INS-28 checks `loaded(c)` against the audit's bit for every
AC-INS-20 case. They disagree today on one path: a join plan loads value and map children (the executor runs them for
`join.plan()`), but the audit sets their bits only at the root, so it wrongly fails a read of a value or map child
loaded through a join plan. This RFC fixes the audit (AC-INS-20 extended). The audit's failure for a `@Child` read
also names `selected().loaded(...)` as the check to use.

**`modelquery.selectAudit.ignore` gains `Model#property`.** It is matched at read time: on a read of `property` of a
model whose class, or a superclass, has the binary name the rule names (a string check, no class loading when the
rules are parsed; interfaces don't count), the read is ignored as a frame rule's would be. Under D-240, unchanged, an ignored read neither
fails nor is recorded, and a selected read takes no lookup. The rule names the property, not the getter. Both
meanings of `X#name` apply: a frame rule never matched a model's own accessor (the reading frame skips classes the
model is assignable to), so the property meaning only adds. It does add: an existing `X#p` frame rule now also
ignores model `X`'s property `p`, which could hide a real miss; the changelog says so.

**Docs.** The fetch-plan page gains a "loaded or empty?" section with the example above and the `afterMap` caveat,
and the select-audit page gains the property rule.

## New ids (numbers placeholders)

- **AC-SRC-05** (extended) each new function reads the values its hand-written SQL reads, on every Tier-1 vendor and
  both lines, its SQL pinned per vendor; `LAG`/`LEAD` with an offset, a term fallback and a literal fallback of each
  accepted kind.
- **AC-SRC-76** `NTILE` and `NTH_VALUE` give every run the same value over tied orders (the key appended);
  `PERCENT_RANK` and `CUME_DIST` give peers one value (no key appended); `LAG(total)` and `LAG(total, 4)` are two
  fields with two names, and `LAG(total)` equals `LAG(total, offset = 1)`; each wither's refusals.
- **AC-PROC-32** (extended) one compile-testing case per new `MQ3032` condition, a written default (`offset = 1` on
  `NTILE`) and each `fallbackValue` refusal included.
- **AC-GEN-52** every existing golden without a subtype scope stays byte-identical, and those with one differ only by
  the forwarded `loadMarks()`; a field writing `offset`, `nth`, `buckets`, `fallback` or `fallbackValue` generates the
  wither; `QOrder.LINES` is a `ChildProperty<Order>`, and another model's child doesn't compile in `loaded`.
- **AC-INS-28** `loaded` answers `true` for a planned child with no rows and `false` for an unplanned one, for keyed,
  correlated, value and map children, on the root, a `@Join` model (one with a subtype scope included) and a
  child model, under select-all and a partial selection, through each executor entry point that takes a plan; `true` in `afterMap` and a finisher while the field is still empty; `false` for each by-design path
  above; equal to the audit's selected bit for every AC-INS-20 case; calling it under the audit records no read; a
  mapped set still equals `SelectSet.of(...)` of the same fields; a correlated child answers by name.
- **AC-INS-29** a `Model#property` rule ignores an unselected read of that property (it neither fails nor is recorded,
  D-240) and leaves other properties' reads alone; an existing `Class#method` rule still ignores the frames it did.
- **Codes:** none new; `MQ3032`'s text grows.

## Proposed decision

**D-290 — More window functions and a loaded-child check adopted (RFC 0033).** Recorded on acceptance (2026-12-16). `@Window`
gains `NTILE`, `PERCENT_RANK`, `CUME_DIST`, `NTH_VALUE` and `LAG`/`LEAD` offsets and fallbacks as closed typed
descriptors (the tables above): the integer terms are `Integer` Criteria literals, the fallback is part of the field's
identity, name and read fields, a member written where its function takes none is refused, and `withFallback(C)`
refuses outside the literal grammar. Spike changes: a statically visible converter, enumerated or temporal mapping is
refused at compile time (`MQ3032`) and in `withFallback(C)`, an auto-applied converter at rendering (`MQ1508`); a
`fallback` term is refused when either side converts or their mappings differ, and a window expression is never a
fallback; `mq_ntile` renders `NTILE` on Hibernate 6.6. M43's coverage slice adds database tests for `Integer`, `Long`
and `Boolean` literal fallbacks (the spike ran `BigDecimal` and `String` only). `SelectSet#loaded(ChildProperty<M>)` answers "the plan fills this child" from
marks only the executor applies through a marked `RowSelection`, keyed on the child's name, interned on the plan and
outside equality; the generated subtype adapter forwards them, and a row that can't answer throws rather than says
`false`; in `afterMap` and a finisher the child is not yet filled. The ignore list gains
`Model#property`, matched at read time and additive to frame rules, under D-240. **D-291** places it as M43 in
0.19.0 and moves the freeze to M44.

## Acceptance spike

Done (2026-12-16): see [Spike results](0033-spike-results.md).

Part A only (Part B adds no rendering). On a local branch, before acceptance:

1. Render each new function on Hibernate 6.6 and 7.4 × H2 2.2 and 2.5, PostgreSQL 14 to 17, MySQL 8.0.31 and 8.4,
   and read the values against hand-written SQL: confirms no vendor gap, the result Java types, and whether the
   `Integer` terms and literal fallbacks are inlined or bound on each line, and that each vendor accepts what it gets.
2. A literal fallback on PostgreSQL: that `lag(x, 4, ?)` (if bound) types from `x` and needs no cast.
3. `NTILE` and `NTH_VALUE` over a tied order, run twice per vendor: the appended key gives equal values.

No benchmark and no differential catalogue: neither part is an optimisation (R-REL-16).

## Compatibility

New `@Incubating` members only, plus changes to `@EngineFacing` `WindowSpec`. Source-level effects, all on
`@Incubating` or `@EngineFacing` types: an exhaustive `switch` over `WindowFunction` (a third-party `SourceRenderer`)
needs the four new cases; `WindowSpec`'s canonical constructor gains two components and loses the old one, which also
breaks a record deconstruction pattern over it. No existing definition changes its SQL or snapshot; generated code
changes only for a `@Join` with a subtype scope, which must be recompiled (a stale one throws on `loaded`, never
answers wrong). A mapped `@Selected` set equals what it equalled before.

## Alternatives

- **Do nothing.** Part A leaves the comparison page's "choose Blaze-Persistence" line; Part B leaves the adopter
  either loading the child in every plan or wrapping the read in a frame rule that hides real column misses.
- **One `int n` member** for offset, buckets and position. Shorter, but `n = 4` reads differently per function and an
  `offset` default of 1 can't share a member with `NTILE`'s required count.
- **A typed literal fallback** (`long fallbackLong()`, `double fallbackDouble()`, …). Typed at the annotation, but a
  member per kind, and `BigDecimal` would still be a string. The single parsed `String[]` is checked at compile time
  against the argument's type, and the wither is typed by `C`, which is the same guarantee.
- **One `WindowField.of` overload with both new terms,** or one `withTerm(int)`. The overload can't take both a term
  fallback and a literal one with a type; a single `withTerm` is the `int n` member rejected above.
- **Bound parameters for the integer terms.** Rejected: vendors disagree on where `?` is accepted, and the values are
  constants.
- **An audit-only exemption** (reading an empty child never fails). Rejected: it hides exactly the bug the audit
  exists to catch, a silently empty child.
- **A separate `LoadedChildren` value or a `@Loaded` field** instead of `SelectSet#loaded`. A second generated field
  per model, and a second place to look. The `@Selected` set already means "what this row holds"; a loaded child is
  part of that.
- **Marks inside `equals`.** Rejected: a mapped record would stop equaling one built with `SelectSet.of(...)`
  (R-COL-21), and the audit's labels would split by plan.
- **Four `loaded` overloads** (one per child field type) instead of `ChildProperty<M>`. No new supertype, but four
  members for one question, and a fifth child kind would need a fifth.
- **A separate `modelquery.selectAudit.ignoreProperties`** instead of a form of `ignore`. Unambiguous, but a second
  property for one list. Since a frame rule never matched a model's own accessor, the two meanings of `X#name` don't
  conflict, and one list is simpler.
- **Recording ignored reads under "ignored".** Rejected by D-240, which keeps an ignored read out of the report; this
  RFC doesn't reopen it.

## Unresolved questions

None. Both architect reviews' findings are folded in above; the acceptance spike (Part A) is what remains before
acceptance.
