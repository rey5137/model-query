# RFC 0040 — Startup cost measured, and JSON that skips unselected fields

- **Status:** draft (2026-12-21). Claims for both parts are set below, before any run.
- **Affects:**
  - **`delivery/60`:** new R-QA rule for the startup benchmark (cold first use against model count) and its
    thresholds; the benchmark joins the manual `benchmarks.yml` routes, not a CI gate.
  - **`integration/52` (new file):** the selection-aware JSON writer, new R-JSN-01 to R-JSN-06 and AC-JSN-01 to
    AC-JSN-08.
  - **`SPEC.md`:** §5 gains the `model-query-jackson` component; INV-7 gains `jackson` as a leaf on `core` plus
    Jackson (R-REL-01).
  - **`api/16`:** R-INS-20's serializer bullet notes that the module's writer reads only selected properties, so a
    model it writes raises no serializer warning.
  - **`delivery/61`:** the new artifact (R-REL-09, R-REL-10 `.jackson`), its `@Incubating` surface, publishing and
    `reproducible_build.py`.
  - **`reference/92`:** D-352 onward.
  - **`model-query-jackson` (new):** a Jackson 2 module and a Jackson 3 module, both optional dependencies.
  - **`model-query-tck`:** the startup benchmark, its generated models, the JSON parity tests on both Jackson lines.
  - **`samples/spring-boot`:** registers the module (Boot 3.4, and Boot 4 under the existing profile).
  - **Docs:** a "Startup cost" section with the measured figures; a "JSON output" page (Spring MVC, plain
    `ObjectMapper`, JAX-RS through its Jackson provider).
  - No `INV-*` meaning changes, no change to `core`, `jpa` or `processor` behaviour; no SQL snapshot changes.
- **Discussion:** candidates #9 and #10 (`docs/plan/candidates.md`, Blaze-Persistence source review, 2026-12-06).

## Summary

Two small, independent parts.

**Part A — startup cost, measured.** A benchmark of what model-query adds to an application's first requests: class
initialisation of the generated `Q<M>` classes plus every first-run check (R-QRY-01, D-21), against model count
(10, 100, 500). It ships as a manual benchmark route and a documented claim, if the claim holds. No runtime change is
proposed; a miss leads to its own RFC'd fix, never a weaker claim.

**Part B — JSON that skips unselected fields.** A new `model-query-jackson` artifact with a Jackson module (Jackson 2
and Jackson 3). For a model that declares a `@Selected SelectSet<M>` (R-PROC-25), the writer skips every property
the row did not select and every child it did not load, and never writes the `@Selected` set itself:

```java
@QueryModel(entity = Book.class)
public record BookView(Long id, String title, Optional<String> summary, AuthorView author,
                       @Child List<ReviewView> reviews, @Selected SelectSet<BookView> selected) {}

mapper.registerModule(new ModelQueryJacksonModule());   // Spring Boot: picked up as a Module bean
// BookView.LIST selects id, title only →  {"id":1,"title":"Dune"}
// today:                                   {"id":1,"title":"Dune","summary":null,"author":null,
//                                            "reviews":[],"selected":{...}}
```

A model without `@Selected` serialises exactly as today.

## Motivation

**Startup.** Blaze-Persistence's `EntityViewManagerImpl` checks views pairwise and builds runtime proxies at boot, and
an adopter weighing the two asks what each costs at startup. model-query has no figure to give. Its design suggests
the cost is small and linear: no reflection on models (generated constructors, R-GEN-06), a lazy `FieldIndex`
(R-GEN-32), and per-definition first-run checks keyed on the definition (D-21, D-201) held in weak static caches in
`DefaultModelQueryExecutor`. But the first run also builds every child statement once (`checkBuilds`), reads the
factory's metamodel once and resolves the vendor profile once per factory, and nothing measures any of it. A claim
without data is the kind R-QA-17 forbids.

**JSON.** Partial selection is the library's point (`BookView.LIST` selects two columns, the detail screen selects
ten), and the result type is a plain record that Spring MVC hands straight to Jackson. Today every unselected
component goes out as `null` (or `[]`, or `Optional.empty()` as `null` with `jdk8`), so a client cannot tell "not
selected" from "null in the database". A model that declares `@Selected` also leaks the set itself as a `selected`
property. The application's only fixes are a DTO per screen, which the models exist to avoid, or `@JsonInclude
(NON_NULL)`, which also hides real nulls. The select audit already flags serializer reads of unselected properties
as warnings (R-INS-20); this module removes their cause.

## Design

### Part A — the startup benchmark (new R-QA rule in `delivery/60`)

**Fixture.** A generator in the TCK's benchmark sources writes `N` `@QueryModel` records over a fixed set of 20
entities, so the persistence unit and its boot cost are the same at every `N`. The models mix the shapes that carry
first-run work: plain columns, a `@Join`, a `@Child` with its own plan, a filter, a page. `N` is 10, 100 and 500;
the processor runs on all of them in the benchmark build.

**Measure.** JMH `SingleShotTime`, one fork per sample (at least 20 forks per point), on Hibernate 7.4 against H2
and PostgreSQL 17 (6.6 reported, no claim). Each fork boots the factory first, outside the timed region, then times:

- **T(N):** from the factory ready to the first execution of all `N` definitions done: `Q<M>` class init, the
  definition build, the first-run checks and one execution each.
- **W(N):** the same `N` executions again, warm.
- **first-run overhead per model:** `(T(N) − W(N)) / N`.

A JFR recording at `N = 500` names the top frames of the first-run cost, so a miss points at code, not a guess.
Spring Boot context start with `N` repositories is reported beside it, with no claim.

**Claims, set 2026-12-21 before any run:**

1. **Linear (hard).** `T(500) ≤ 6 × T(100)` on both databases: no pairwise or quadratic term. A miss sends the cause
   to its own RFC before Part A ships a claim.
2. **Bounded (soft).** The median first-run overhead per model is at most 2 ms on Hibernate 7.4. A miss is reported
   with the JFR frames; the documented claim then states the measured figure instead.

**What ships.** The benchmark as a manual `benchmarks.yml` route (`startup`), the data under
`rfc/0040-spike-data/`, and a docs section stating the measured cost per model and its linearity.

### Part B — the selection-aware writer (`integration/52`)

**R-JSN-01 The module.** `model-query-jackson` holds `com.rey.modelquery.jackson.ModelQueryJacksonModule` (Jackson 2,
`com.fasterxml.jackson.databind.Module`) and `com.rey.modelquery.jackson3.ModelQueryJacksonModule` (Jackson 3,
`tools.jackson.databind.JacksonModule`), both `@Incubating`. Jackson 2 and 3 are `optional` dependencies; the
module depends on `core` only (INV-7). Spring Boot 3 and 4 register a `Module` / `JacksonModule` bean on their own;
no auto-configuration is added.

**R-JSN-02 Which types.** The writer applies to a type whose generated `Q<M>` exists and that declares a `@Selected`
field or component. Any other type, including a model with no `@Selected`, keeps Jackson's own serializer unchanged.
The type is resolved once per `ObjectMapper` (Jackson caches serializers), through the model's `fields()`
(R-GEN-32).

**R-JSN-03 Which properties.** Per instance, with `s` the instance's `@Selected` set:

- a property backed by a select field (column, joined column, `@Computed`, `@Aggregate`) is written when
  `s.contains(field)`;
- a `@Join` object is written when `s` holds any of its columns at any depth; inside it, each property follows the
  same rule against `s` by its dotted path (D-338), whether or not the joined model declares `@Selected`;
- a child, value child or map child is written when `s.loaded(child)` (R-GEN-29 load marks);
- the `@Selected` property itself is never written;
- a property the model does not declare (a getter-only derived value, a `@JsonProperty` method) is always written.

Properties are matched by their member (component, field or accessor) name, so `@JsonProperty` renames and naming
strategies keep working. `@JsonInclude`, `@JsonIgnore` and views apply on top, as Jackson already does.

**R-JSN-04 No set.** An instance whose `@Selected` set is `null` (a copy built with `null`, R-GEN-29) is written in
full, as today. A copy built with `SelectSet.of(...)` reports no loads, so its children are skipped; the docs say so.

**R-JSN-05 Reads only selected values.** The writer never calls the accessor of a skipped property, so the select
audit (R-INS-20) sees no unselected serializer read from it.

**R-JSN-06 Deserialisation.** Unchanged: reading JSON back into a model is Jackson's own and leaves `@Selected`
`null`. The module adds no deserializer.

**JAX-RS.** Not a separate piece: JAX-RS applications serialise through a Jackson provider, and registering the
module on that provider's `ObjectMapper` (a `ContextResolver<ObjectMapper>`) is all they need. The docs page shows it.

**Tests (AC-JSN-01 to AC-JSN-08, numbers placeholders).** On Jackson 2.22 and Jackson 3, each against the TCK
fixture: a list selection writes only its columns; a real `null` in a selected column is still written; joined
objects at two depths; each child kind loaded and not loaded; `null` and `SelectSet.of` copies; a model without
`@Selected` byte-identical to plain Jackson; `@JsonProperty` and a naming strategy; the select audit reports no
serializer warning for a module-written model. The Spring Boot sample asserts the response body on Boot 3.4 and 4.

## New ids (numbers placeholders)

R-QA-18 (startup benchmark), R-JSN-01 to R-JSN-06, AC-QA-xx (benchmark route validates), AC-JSN-01 to AC-JSN-08,
D-352 onward. No new `MQ` codes: the processor already guarantees the `@Selected` type (`MQ3020`).

## Proposed decisions

- **D-352** The startup claims of Part A, as set above, with their miss rules.
- **D-353** Selection-aware JSON is a Jackson module in a new leaf artifact `model-query-jackson` (Jackson 2 and 3,
  optional), keyed on `@Selected`; no query-level writer, no JAX-RS artifact.
- **D-354** R-JSN-03's property rules, including "joined objects follow the parent's set" and "undeclared
  properties are always written".

## Milestone sketch (M49; freeze moves to M50)

| Slice | Scope |
|---|---|
| M49.1 | The startup benchmark route, its model generator and the docs section (Part A data from the spike). |
| M49.2 | `model-query-jackson`: the Jackson 2 module, R-JSN-01 to R-JSN-06, its TCK tests; INV-7 and ArchUnit. |
| M49.3 | The Jackson 3 module and its tests; the Spring Boot sample on Boot 3.4 and 4; the JSON docs page. |

## Acceptance spike

On a local `spike/rfc-0040` branch, results in `rfc/0040-spike-results.md`, data in `rfc/0040-spike-data/`
(scrubbed). Part A runs as designed above against claims 1 and 2. Part B builds the Jackson 2 module only, with one
claim, set before its run:

3. **Cheap (soft).** Writing a 50-row page of a ten-column model with a two-column selection costs at most 1.3× plain
   Jackson writing the same rows (JMH, Jackson 2, Afterburner off), measured on the module's skip path and on a
   full selection.

Claim 1 missed sends Part A back; claim 2 or 3 missed is reported and stated in the docs, not hidden.

## Compatibility

Additive. A new artifact and a new benchmark; no existing signature, rule or SQL changes. An application that does
not register the module sees no change. Registering it changes JSON output for models with `@Selected` only (fewer
properties), which is the point; the docs say so.

## Alternatives

- **Do nothing.** Part A leaves the startup question unanswered against Blaze; Part B leaves `null`-for-unselected
  in every response.
- **A query-level writer from the `ColumnSet` or fetch plan** for models without `@Selected`. Covers more models,
  but the caller must hand the selection to the writer, which Spring MVC's return-value handling has no place for.
  Rejected (D-353); `@Selected` is one component to add.
- **`@JsonInclude(NON_NULL)`.** Hides real nulls in selected columns; cannot tell "not loaded" from "empty".
- **Jackson 2 only.** Spring Boot 4 is Jackson 3; the build already has a Boot 4 profile and the select audit
  already speaks both.
- **A JAX-RS `MessageBodyWriter`.** Duplicates the Jackson provider every JAX-RS stack already has.
- **Measuring startup with Spring context start as the claim.** Spring's own boot dominates and varies by starter
  set; it is reported, not claimed.

## Unresolved questions

- Release: M49 in 0.21.0 (held, with M46–M48) or in 0.22.0. The user decides at acceptance.
