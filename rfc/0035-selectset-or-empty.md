# RFC 0035 — `SelectSet.orEmpty`: audit-safe reads of optional selections

- **Status:** accepted (2026-12-17, D-310..D-313).
- **Affects:**
  - **`api/11`:** new R-QRY-18 next to R-QRY-05 (`SelectSet#orEmpty`); new AC-QRY-17 to AC-QRY-19.
  - **`api/15`:** R-FCH-08's "loaded or empty" note points to `orEmpty` for a child read.
  - **`api/16`:** new AC-INS-30 (a read through `orEmpty` is never an unselected read under the select audit).
  - **`processor/31`:** R-GEN-26 gains one line: a value child declared as a `Set<E>` overrides
    `ValueChildField#isSet()`, and the mapper's empties for value and map children (`Set.of()`, `Map.of()`) are
    written down next to the keyed ones.
  - **`reference/92`:** D-310..D-313.
  - **`model-query-core`:** three `@Incubating` `SelectSet#orEmpty` overloads; `@EngineFacing default boolean
    ValueChildField#isSet()` (false).
  - **`model-query-processor`:** the `isSet()` override on a `Set` value child.
  - **`model-query-tck`**, **`model-query-select-audit`:** the tests below.
  - **Docs:** `models.md`, `fetch-plans.md` (§Loaded or empty?), `select-audit.md` (§Guarding a child read).
  - No `INV-*` changes, no SQL, no new `MQnnnn` code, no select-audit change, no change to any existing signature.
- **Discussion:** requested 2026-12-17 after M44: guards around optional `@Join` and `@Child` reads under the select
  audit are written by hand at every call site.

## Summary

A model with a `@Selected SelectSet<M>` can already tell what its query filled: `contains(column)` for a column,
`loaded(child)` for a child. Code that reads an optional part of the model still has to spell out the guard each
time, and a guard that is forgotten fails the select audit (RFC 0026) at the read. This RFC adds one helper on
`SelectSet` that takes the model's constant and a method reference to the accessor, runs the accessor only when the
part was selected or loaded, and otherwise returns the empty value of that part's type:

```java
List<Line> lines = order.selected().orEmpty(QOrder.LINES, order::lines);        // List.of() when not loaded
Optional<Customer> c = order.selected().orEmpty(QOrder.CUSTOMER_JOIN, order::customer); // empty when not selected
Optional<String> notes = order.selected().orEmpty(QOrder.NOTES, order::notes);  // empty when not selected
```

Because the unselected accessor never runs, the select audit never sees the read: no audit change is needed.

## Motivation

R-GEN-06 and R-GEN-15 fill an unselected part with a harmless value (`null`, `Optional.empty()`, `List.of()`), so
code that reads it gets a silent wrong answer: "no lines" when the plan never loaded them, "no customer" when the
join was not selected. The select audit turns that into a test failure, which is the point, but the fix it leads to
is the same three-line guard each time:

```java
List<Line> lines = order.selected().loaded(QOrder.LINES) ? order.lines() : List.of();
Optional<Customer> c = order.selected().contains(QOrder.CUSTOMER_ID) ? order.customer() : Optional.empty();
```

The second line is also wrong in a way nothing catches: a `@Join` is selected when its **presence key** is
(`api/16` R-INS-18, R-GEN-15), and the key re-rooted under the join (`QOrder.CUSTOMER_ID` here) is a generated
column the reader has to know to pick. Picking another of the join's columns compiles and usually works, until a
select set keeps the key (the engine adds it, `api/11` R-QRY-04) without that column.

Two larger shapes were considered and rejected before this draft (see Alternatives): a generated reader class per
model, and guarded getters on the generated constants.

## Design

R-QRY-18 *(`@Incubating`)*. `SelectSet<M>` gains three overloads. Each takes the model's generated constant and an
accessor, and calls the accessor at most once, only when the set says the part is filled.

```java
@Incubating
public <V> V orEmpty(ChildProperty<M> child, Supplier<V> accessor);

@Incubating
public <N> Optional<N> orEmpty(JoinField<M, N> join, Supplier<Optional<N>> accessor);

@Incubating
public <V> Optional<V> orEmpty(SelectField<M, V> column, Supplier<V> accessor);
```

The set is meant to be the model's own `@Selected` set, as `loaded` is. Used on a hand-built set it answers for
that set's contents.

### Part A — children

`orEmpty(child, accessor)` returns `accessor.get()` when `loaded(child)` is true, and otherwise the empty value of the
child's declared type:

| Child | Declared type | Empty |
|---|---|---|
| `ChildField`, `CorrelatedChildField`, `isToMany()` | `List<C>` | `List.of()` |
| `ChildField`, `CorrelatedChildField`, to-one | `Optional<C>` | `Optional.empty()` |
| `ValueChildField`, `isSet()` | `Set<E>` | `Set.of()` |
| `ValueChildField`, otherwise | `List<E>` | `List.of()` |
| `MapChildField` | `Map<K, V>` | `Map.of()` |

These are the values the generated mapper already assigns to an unloaded child, so `orEmpty` returns what
the field holds, without reading it (R-GEN-26 states the keyed ones; this RFC adds the value and map ones). `V` is unchecked: the method reference fixes it to the field's type, and the
table matches it for every field the processor accepts (R-PROC-20).

**D-312 — a value child says whether it is a `Set`.** `ValueChildField` cannot tell a `List<E>` field from a
`Set<E>` one today, so a `Set` field would get `List.of()` and fail with a `ClassCastException` at the call site. It
gains `@EngineFacing default boolean isSet()` returning `false`; the processor overrides it for a `Set<E>` field. A
`Q` class generated before this change answers `false`, which is wrong only for its `Set` value children; the
processor and core ship together, so a rebuild regenerates it. This is the RFC's only processor change.

`orEmpty` inherits `loaded`'s rules unchanged: `IllegalArgumentException` for a null child, `MQ1703` for an
ambiguous unnamed load mark (D-294), `IllegalStateException` when the row could not report its load marks. In
`afterMap` and finishers `loaded` is already true before the child is filled (R-FCH-08), so `orEmpty` there returns
the not-yet-filled field; the docs say so next to the existing `loaded` note.

### Part B — `@Join`

**D-311 — a `@Join` is selected when its presence key is, in this set.** `orEmpty(join, accessor)` takes the join's
presence key from `join.table().presenceKey()` (the `@EngineFacing` accessor R-COL-15 names for executors and the
select audit), re-roots each key column under `join.table()` for `join.model()` (the package-private
`ColumnField#under`, the way the processor builds the parent's nested columns), and returns `accessor.get()` when the
set contains every re-rooted column; otherwise `Optional.empty()`.

This is the select audit's rule (R-INS-18) evaluated on the set rather than the row, and it agrees with it because
the set is built by `selectedIn(row)` over the same re-rooted columns: the generated parent's `SELECTED_FIELDS`
holds every joined column constant at any depth (R-GEN-29), the join's key columns among them (`QSelOrder.REFERRER_ID` is `QSelCustomer.ID.withTable(SelOrder.class,
REFERRER_TABLE)`), and `ColumnField` equality is model, table key, attribute, type and converter. The re-rooted
columns are built per call: one `ColumnField` copy per key column, next to a mapper that already built the model.

A `JoinField` whose table has no presence key (none is generated: a `@Join`'s nested model must have a
`@PrimaryKey`, `MQ3006`) throws `IllegalArgumentException` naming the join. A grouped query must group by the key
(`MQ1409`), so a grouped model answers the same way. A `@Join` with a downcast or a joined root registered `within`
it (D-154, D-216) carries its key on that join, so the rule is unchanged; both get a test.

### Part C — columns

`orEmpty(column, accessor)` returns `Optional.ofNullable(accessor.get())` when `contains(column)` is true, otherwise
`Optional.empty()`. A selected `NULL` and an unselected column both come back empty: a caller that must tell them
apart keeps using `contains`, which the Javadoc says. This overload exists so one helper covers every optional part;
it adds no rule.

### What does not change

**D-310 — `orEmpty` is a guard, not an audit exemption.** The select audit (RFC 0026) hooks model accessors. An
accessor passed to `orEmpty` runs only when the part is filled, so an audited test sees either a selected read or no
read; nothing in `model-query-select-audit` changes and no ignore rule is added. A read of the field itself outside
`orEmpty` is still checked as today. The accessor is any `Supplier`: a method reference is the documented form, a
lambda that reads several parts is audited read by read as usual.

No overload changes what a query selects or loads, and none touches the mapper, the executor or SQL.

## New ids

| Id | Content |
|---|---|
| R-QRY-18 | `SelectSet#orEmpty` for children, `@Join` fields and columns (Parts A–C) |
| AC-QRY-17 | Per child kind (keyed list and to-one, correlated, value list and set, map): loaded returns the accessor's value, even when empty; not loaded returns the table's empty without calling the accessor; `MQ1703` and the unmarked-row `IllegalStateException` as `loaded` |
| AC-QRY-18 | A `LEFT` `@Join`: selected and matched returns the nested model, selected and missed returns empty, not selected (a column set without the join) returns empty without calling the accessor; also for a downcast join, a joined root `within` the field, and a grouped model; a `JoinField` without a presence key throws |
| AC-QRY-19 | A column: selected returns its value, selected `NULL` and unselected return empty; the accessor runs only when selected |
| AC-INS-30 | Under the select audit agent, a test that reads unloaded children, an unselected `@Join` and an unselected column through `orEmpty` passes, and the same reads without it fail (R-INS-18) |
| D-310 | `orEmpty` is a guard: no audit change (above) |
| D-311 | `@Join` selection is its re-rooted presence key in the set (above) |
| D-312 | `ValueChildField#isSet()` (above) |

## Milestone sketch (M45)

M45 goes to 0.20.0 with M44; the freeze moves to M46 (D-313). Model: one `architect-review` at the gate, scoped to the
`SelectSet` signatures and the `isSet()` engine seam (public API shape).

| Slice | Content | Tier |
|---|---|---|
| M45.1 | Parts A–C in core, `isSet()` in core and the processor; core unit tests; AC-QRY-17 to AC-QRY-19 TCK tests on H2; R-QRY-18, R-GEN-26, D-310..D-312 | `sonnet` / `medium` |
| M45.2 | AC-INS-30 in `model-query-select-audit`; docs (`models.md`, `fetch-plans.md`, `select-audit.md`) with JPA and Spring tabs; CHANGELOG | `sonnet` / `medium` |

## Acceptance spike

None. No execution path, SQL or allocation on the read path changes; the overloads cost one `contains` or `loaded`
call, and the `@Join` check one `ColumnField` copy per key column. The acceptance evidence is the tests above.

## Compatibility

Additive: three `@Incubating` methods and one `@EngineFacing` default method. A `Q` class generated by an older
processor still compiles and runs; only its `Set` value children report `isSet() == false` until regenerated (D-312).
A type implementing both `ChildField` and `JoinField` would make `orEmpty(constant, ...)` ambiguous; no generated
constant does.

## Alternatives

- **A generated reader per model** (`QOrder.reader(order).lines()`): one class per model, a second name for every
  property, and a processor change for every model; rejected by the user before this draft.
- **Guarded getters on the constants** (`QOrder.LINES.orEmpty(order)`): needs every constant to know its accessor,
  which changes every generated constant and the `ChildProperty`/`JoinField` contracts; rejected as too large.
- **Caller-supplied empty** (`orElse(child, accessor, Set.of())`): works without D-312 but restates the field's type
  at every call, which is the boilerplate this RFC removes.
- **Read the empty from the model by reflection**: the set does not hold the model's class when nothing was selected,
  and reflecting on the declared type per call is slower than one engine-facing boolean.
- **Exempt guarded reads in the audit**: the audit cannot see a guard; a read that does not happen needs no
  exemption.

## Unresolved questions

None. D-310..D-312 settle the shape, the `@Join` rule and the value-child empty; D-313 the milestone.
