# RFC 0040 — Startup cost measured, and JSON that skips unselected fields

- **Status:** accepted (2026-12-21, D-352 to D-355; M50 in 0.22.0, D-359), after one architect review and the
  acceptance spike (`rfc/0040-spike-results.md`). Claims were set before any run: claim 1 (hard) passes; claims 2 and 3 (soft) miss
  and are stated in the docs as measured, with no second optimisation round (user, 2026-12-21).
- **Affects:**
  - **`delivery/60`:** new R-QA-18 (cold first-use characterisation, its protocol and thresholds), independent of
    R-QA-17 (which still governs any later optimisation); the benchmark joins the manual `benchmarks.yml` routes,
    not a CI gate. New AC-QA (the route validates its fixture paths and cold/warm boundaries before timing).
  - **`integration/52` (new file):** the selection-aware JSON writer, new R-JSN-01 to R-JSN-07, AC-JSN-01 to
    AC-JSN-08.
  - **`processor/31`:** R-GEN-32: the generated `fields()` also carries the model class, its `@Selected` member
    name and typed reader (when it declares one), lazy suppliers of its joined and child models' indexes, and its
    correlated children. R-GEN-16: Jackson 3 needs no `jdk8` module for `Optional`.
  - **`api/10` or `core`:** `FieldIndex` gains `model()`, `selectedMember()`, `selectedIn(M)`,
    `nestedIndex(String)` and `correlatedChild(String)` (`@Incubating`); the builder gains `selected(member, reader)`,
    `nestedIndex(name, supplier)` and `correlatedChild(...)` for generated code.
  - **`SPEC.md`:** §5 gains the `model-query-jackson` component; INV-7 gains `jackson` as a leaf on `core` plus
    optional Jackson 2 and 3 (R-REL-01).
  - **`delivery/61`:** the new artifact and its packages `.jackson` and `.jackson3` (R-REL-09, R-REL-10), BOM
    membership, allowed optional dependencies, `@Incubating` surface, publishing and `reproducible_build.py`.
  - **`api/16`:** none to R-INS-20 itself; the docs note what the module's writer does and does not read
    (R-JSN-06).
  - **`reference/92`:** D-352 to D-355.
  - **`model-query-jackson` (new):** a Jackson 2 module and a Jackson 3 module.
  - **`model-query-tck`:** the startup benchmark and its generated models; the JSON tests on both Jackson lines and
    three dependency-isolation smoke tests.
  - **`samples/spring-boot`:** registers the module and asserts a real HTTP response on Boot 3.4, and on Boot 4
    under the existing profile.
  - **Docs:** a "Startup cost" section with the measured figures; a "JSON output" page (Spring Boot, a plain
    mapper, JAX-RS through a Jackson provider that uses the configured mapper).
  - No `INV-*` meaning changes, no query, SQL or mapping behaviour change; no SQL snapshot changes.
- **Discussion:** candidates #9 and #10 (`docs/plan/candidates.md`, Blaze-Persistence source review, 2026-12-06).

## Summary

Two small, independent parts.

**Part A: startup cost, measured.** A benchmark of what model-query adds to an application's first requests: executor
construction, class initialisation of the generated `Q<M>` classes, definition construction, the applicable
first-execution checks (R-QRY-01, D-21) and one execution each, against definition count (10, 100, 500). It ships as
a manual benchmark route and a documented, range-limited claim. No runtime change is proposed; a hard-claim miss leads
to its own RFC'd fix before any claim ships.

**Part B: JSON that skips unselected fields.** A new `model-query-jackson` artifact with a Jackson 2 and a Jackson 3
module. For each registered model, the writer skips every property the row did not select and every child it did
not load, without calling its accessor, and never writes the `@Selected` set itself:

```java
@QueryModel(root = Book.class)
public record BookView(
        @PrimaryKey Long id,
        String title,
        String summary,
        @Join Optional<AuthorView> author,
        @Child(foreignKey = "book.id") List<ReviewView> reviews,
        @Selected SelectSet<BookView> selected) {}

@Bean ModelQueryJacksonModule modelQueryJson() {        // Boot registers it on its managed mapper
    return ModelQueryJacksonModule.builder().model(QBookView.fields()).model(QAuthorView.fields()).build();
}
// select SelectSet.of(QBookView.ID, QBookView.TITLE), no children loaded:
//   module:  {"id":1,"title":"Dune"}
//   today:   {"id":1,"title":"Dune","summary":null,"author":null,"reviews":null,"selected":{...}}
```

Unregistered types serialise exactly as today.

## Motivation

**Startup.** Blaze-Persistence's `EntityViewManagerImpl` checks views pairwise and builds runtime proxies at boot,
and an adopter weighing the two asks what each costs at startup. model-query has no figure to give. Its design
suggests a small cost: no reflection on models (generated constructors, R-GEN-06), a lazy `FieldIndex` (R-GEN-32),
first-run checks cached per definition (D-21, D-201). But first use also includes class initialisation (per class
loader, nested models transitively), executor construction (vendor resolution, cached per factory and
configuration, R-VND-02; the metamodel read), and checks cached by other keys: the fetch preflight `checkBuilds`
by factory, vendor profile, definition and transaction-proof availability, the treat checks only where a renderer
and a query shape call for them. Nothing measures any of it, and which paths a workload exercises is itself unknown.

**JSON.** Partial selection is the library's point, and the result type is a plain record that Spring MVC hands
straight to Jackson. Today every unselected component goes out as `null` (an unloaded child as `null` or `[]`, an
`Optional` as `null` with `jdk8`), so a client cannot tell "not selected" from "null in the database". A model that
declares `@Selected` also leaks the set itself as a `selected` property. The application's fixes are a DTO per
screen, which models exist to avoid, or `@JsonInclude(NON_NULL)`, which also hides real nulls. The select audit
flags serializer reads of unselected properties as warnings (R-INS-20); the module removes that cause for the
properties it writes.

## Design

### Part A: the startup benchmark (new R-QA-18 in `delivery/60`)

**R-QA-18** is characterisation, not an optimisation: it borrows R-QA-17's discipline (thresholds stated before the
run, data committed) without its reference-path requirements. Any later change made to meet it is an optimisation
under R-QA-17.

**Fixture.** A generator in the TCK's benchmark sources writes `N` `@QueryModel` records over a fixed set of 20
entities, so the persistence unit and its boot cost are the same at every `N`. The models repeat a ten-definition
workload with fixed shape proportions: plain columns, a `@Join`, a nested `@Join`, a keyed child with its own plan
and populated rows, a phase-consistent customizer on a keyed query, fetch-required columns, a filter, and a
deterministic page of fixed size and count policy. Every definition is a distinct identity (no rebinding one builder,
which D-201 would make warm). `N` counts root definitions; the number of generated classes initialised is reported
beside it, verified by class-initialisation logging outside the timed runs.

**Protocol.** JMH `SingleShotTime`, one thread, zero warm-up iterations, one measurement iteration and one invocation
per fork, at least 20 fresh JVM forks per point, on Hibernate 7.4 against H2 and PostgreSQL 17 (provisioned for this
route; the existing fixture is PostgreSQL 16), with 6.6 reported without a claim. The existing benchmarks warm their
workload on purpose; this route does not reuse their setup. Factory bootstrap and seeding finish before timing; setup
initialises no generated `Q<M>`, constructs no executor and resolves no vendor profile. Within one invocation:

- **T(N)**, the first pass: executor construction (also recorded on its own), first access to the generated
  definitions, their construction and one execution of each;
- **W(N)**, the second pass: the same retained definitions executed again under the same transaction,
  persistence-context and database conditions.

The pair is kept per fork. Definitions and factory are held strongly across the pair, so weak-cache reclamation
cannot repeat a check in `W`. **First-pass premium** `P(N) = median over forks of (T − W) / N`; `T`, `W`,
dispersion and fork-level data are all reported, negative differences included. The premium includes Hibernate
query compilation, JIT, connection and database caches, not model-query alone, and is labelled so. Informational
runs, no claim: a second factory in the same JVM, and recreated definitions, to separate JVM-wide, per-factory and
per-definition costs; Spring Boot context start with `N` repositories. A JFR recording at `N = 500`, made in separate
runs, names the top frames of the first-pass cost.

**Claims, set 2026-12-21 before any run:**

1. **Linear (hard).** On each database, with `T` the median first pass, the incremental cost per definition
   `s1 = (T(100) − T(10)) / 90` and `s2 = (T(500) − T(100)) / 400` satisfy `s2 ≤ 1.5 × s1`. If the bootstrap 95%
   interval of `s2 / s1` contains 1.5, the result is inconclusive and the point reruns once with 40 forks; still
   inconclusive counts as a miss. A miss sends its cause to its own RFC before Part A ships a claim. `T(500) / T(100)`
   is reported beside it.
2. **Bounded (soft).** On Hibernate 7.4, `P(N) ≤ 2 ms` at every database and `N`. Every miss, small `N` included, is
   reported with the JFR frames; no point is discarded. The docs then state the measured figures.

**What ships.** The benchmark as a manual `benchmarks.yml` route (`startup`), the data under
`rfc/0040-spike-data/`, and a docs section stating the measured premium and scaling, limited to the measured range
and workload.

### Part B: the selection-aware writer (`integration/52`)

**R-JSN-01 The module.** `model-query-jackson` holds `com.rey.modelquery.jackson.ModelQueryJacksonModule` (Jackson 2,
a `com.fasterxml.jackson.databind.Module` with a `BeanSerializerModifier`) and
`com.rey.modelquery.jackson3.ModelQueryJacksonModule` (Jackson 3, a `tools.jackson.databind.JacksonModule` with a
`ValueSerializerModifier`), both `@Incubating`, built from immutable registrations. Jackson 2 and 3 are `optional`
dependencies; no class shared by both references either line in a signature. The module depends on `core` only
(INV-7) and has no Spring dependency. Spring Boot 3 and 4 install a `Module` / `JacksonModule` bean on the mappers
their Jackson auto-configuration manages; an application building its own mapper or HTTP provider registers the
module on it (Jackson 3 through the builder, before the mapper is built).

**R-JSN-02 Registration.** `builder().model(FieldIndex<M>)` registers one model. The generated `fields()` (R-GEN-32)
now carries what the writer needs, all `@Incubating`:

```java
Class<M> model()
Optional<String> selectedMember()                        // the @Selected member, not any SelectSet field
Optional<SelectSet<M>> selectedIn(M instance)
Optional<FieldIndex<?>> nestedIndex(String name)         // a join's or child's index, resolved lazily
Optional<CorrelatedChildField<M, ?>> correlatedChild(String name)   // the keyed child index excludes these (R-FCH-25)

Builder<M> selected(String member, Function<M, SelectSet<M>> reader)
Builder<M> nestedIndex(String name, Supplier<FieldIndex<?>> supplier)
final Builder<M> correlatedChild(CorrelatedChildField<M, ?>... children)
```

The processor names the actual selection member and emits method references to the resolved nested indexes, so
custom `Q<M>` prefixes, suffixes and binding packages (R-PROC-04, R-GEN-35), cycles and parameterized child
declarations need no guessed class name; a registered model's nested models need no registration of their own.
Building `fields()` performs no reflective lookup. A record's reader is an instance lambda; a class uses an accessible
getter, and a class whose `@Selected` field is private with only a setter gets a reader that resolves a `VarHandle`
on its first read (see *Access across modules*). Only types registered, or reached as a join of a registered model
(R-JSN-04), change; every other type keeps Jackson's own serializer. Registrations are validated when a serializer is built: a
property whose model property is ambiguous (for example `boolean isActive` against `boolean active`, R-GEN-10/11) or
unresolved fails serializer construction naming the model and property. A mapped property never silently falls back
to an unguarded write. The writer caches immutable property mappings only, never a per-instance selection or path
(INV-9), and never caches eligibility by `SelectSet.equals` (equal scalar sets can carry different load marks,
R-COL-22).

**R-JSN-03 Which properties.** Each Jackson property is resolved to its declared model property before JSON naming
applies: by the exact, case-sensitive property path of the model's index (R-GEN-33), record components and fields
directly, getters through an unambiguous association. So `@JsonProperty` renames, naming strategies and mix-ins keep
working. The module wraps Jackson's own property writer and delegates the selected ones to it, so selected nulls,
`@JsonInclude`, views, converters and custom value serializers behave as today; the guard runs before the delegate
reads the value. With `s` the selection in scope:

- a select field (column, joined column, `@Computed`, `@Aggregate`) is written when `s.contains(field)`;
- a `@Join` at path `p` is eligible only when every component of the index's `presenceKey(p)` is selected (R-QRY-18,
  R-COL-24), applied at every intermediate join; once eligible, its value (an empty `Optional` for a selected LEFT
  miss included) goes to Jackson unchanged;
- a keyed, correlated, value or map child is written when the selection of the child's declaring model reports it
  loaded (`loaded`, R-GEN-29); an empty loaded child is written, loading is never inferred from the value;
- the `@Selected` property itself is never written;
- a property the model does not declare (a derived getter, a virtual property) is written as Jackson would.

**Supported boundary** (fixed by the spike):

- object-shaped beans go through Jackson's own property writers; logical names (acronym getters included) resolve
  before wire naming;
- `@JsonUnwrapped` and array-shaped beans are refused at serializer construction: flattening loses the path boundary
  and omitting an array entry moves the others;
- a mapped `@JsonAnyGetter`, property-based `@JsonIdentityInfo` and a mapped `@JsonTypeId` are refused at serializer
  construction, naming the model and property: each reads outside the ordinary property writers;
- on a join, a runtime subclass inherits the declared selection; one that adds Jackson properties (through an
  intermediate superclass too) fails at serialisation, before any read. An unmarked child element keeps plain Jackson
  behaviour even when its class also occurs on a join;
- `@JsonValue` and custom whole-bean serializers pass through: they own their output and can write unselected values
  (R-JSN-07).

**R-JSN-04 Scopes.**

| Reached as | Scalar and join eligibility | Child loads |
|---|---|---|
| A registered root | its own set | its own set |
| A join, model declares `@Selected` | the enclosing set under the join's path prefix, further restricted by its own set | its own set |
| A join, no `@Selected` | the enclosing set under the join's path prefix | none: a selection-controlled child property on it fails serializer construction |
| A child element with `@Selected` | its own set (a new scope) | its own set |
| A child element without `@Selected` | Jackson as today | Jackson as today |

The scope travels with the serialisation call, not the cached writer, so two joins of the same Java type, nested
collections and concurrent writes stay apart.

**R-JSN-05 Missing or rebuilt selections.** A registered model that declares `@Selected` and whose set is `null`
fails serialisation with a Jackson mapping exception naming the model and path. An empty set writes no mapped
property. A set rebuilt with `SelectSet.of`, `with` or `without` keeps its scalar membership and reports no loads,
so its children are skipped. A generated child-loading wither keeps the marked set; an application copy (a finisher,
an enricher, a manual wither) must pass the original set through to keep its loads. An `MQ1703` or
`IllegalStateException` from an ambiguous load mark stays the cause. The module serialises completed results:
`afterMap` and finishers see planned marks before children are filled (R-FCH-08), and a child filled only by an
enricher reports unloaded.

**R-JSN-06 What it reads.** For the object-shaped serializers it supports, the module never calls the accessor of,
or reads the value of, a mapped property it excludes. The select audit's rules are unchanged: reads by
application-derived getters, custom serializers or other application code keep their normal audit behaviour, and a
clean audit alone is not taken as proof (reflective reads are invisible to it, D-238).

**R-JSN-07 Not a projection or an authorization boundary.** The writer follows the effective mapped selection,
including the keys the engine adds and the columns a fetch plan requires (R-GEN-13, R-FCH-02): selecting
`author.name` can write `author.id`. It does not reproduce the caller's requested projection. Sensitive fields need
Jackson visibility rules or a response model. The module adds no deserializer and promises nothing about the
selection of a deserialised instance.

**Access across modules.** A generated reader in the model's own module needs no opening. When `@BindQueryModel`
sits in another JPMS module, column lookup and a public getter work with the package only exported, but a setter-only
class's private `@Selected` field is read through `MethodHandles.privateLookupIn`: the model's package must be
`opens`ed to the binding module, or the model must give the member a getter. Otherwise the first read throws
`IllegalStateException` naming the model and member (cause `IllegalAccessException`, or `SecurityException` under a
policy that denies private lookup). Jackson's own reflection needs are separate.

**JAX-RS.** Not a separate piece: an application whose JAX-RS stack serialises through a Jackson provider that uses
the configured mapper (a `ContextResolver<ObjectMapper>`) registers the module there. The docs page shows it.

**Tests (numbers placeholders).**

| AC | Evidence |
|---|---|
| AC-JSN-01 | Record and class mapping, selected nulls written, class initialisers not leaked, renamed JSON, the `boolean` accessor ambiguity failing at construction |
| AC-JSN-02 | Joins at two depths, implicit and composite presence keys, a selected LEFT miss, an all-NULL selected payload, a copy with a partial key |
| AC-JSN-03 | Keyed, correlated, value and map children, loaded-empty and unloaded, unknown and conflicting marks |
| AC-JSN-04 | Join and child scopes, the same child name at two levels, two joins of one type, a join model without `@Selected` |
| AC-JSN-05 | Generated and application copies, `null`, empty and rebuilt sets, finishers and enrichers |
| AC-JSN-06 | Accessor counters prove no skipped read; the real audit agent; a derived getter's read keeps its audit behaviour |
| AC-JSN-07 | Both Jackson lines; dependency isolation (Jackson 2 only, 3 only, both); a managed Boot 3.4 and Boot 4 HTTP response; an unregistered model unchanged |
| AC-JSN-08 | Concurrent reuse of one serializer, selections changing row to row, reuse after a failed nested write, unsupported configurations refused |

## New ids (numbers placeholders)

R-QA-18 and one AC-QA, R-JSN-01 to R-JSN-07, AC-JSN-01 to AC-JSN-08, D-352 to D-355. No new `MQ` codes: the
processor already checks the `@Selected` type (`MQ3020`), and the module's configuration errors are Jackson's own
exceptions.

## Proposed decisions

- **D-352** Part A characterises cold first use with paired fresh-fork measurements against the two claims above,
  set before the run; the published claim is limited to the measured range and workload; it falls under R-QA-18,
  not R-QA-17. Claim 1 passes (Hibernate 7.4 `s2 / s1` 0.60 on H2, 0.88 on PostgreSQL 17). Claim 2 misses at
  N = 10 and 100 (`P` about 17-19 ms and 2.8-2.9 ms, 1.4-1.5 ms at N = 500): a fixed first-use cost, mostly class
  loading plus about 40 ms of executor construction, spread over few definitions. The docs state the measured
  figures and their causes; no optimisation round follows.
- **D-353** Selection-aware JSON is opt-in Jackson 2 and 3 modules in a `core`-only leaf artifact, configured by
  immutable registrations of generated `FieldIndex`es, which gain (`@Incubating`) the model class, the `@Selected`
  member name with its typed reader, lazy nested-index suppliers and the correlated children; the spike superseded a
  reader-only builder method. A setter-only `@Selected` class bound from another JPMS module needs a getter or a
  qualified `opens`. The supported Jackson boundary is R-JSN-03's list. Claim 3 misses against identical JSON
  (full run: 1.57× at two columns, 1.52× at ten; 1.44× against the same models at ten, while the two-column page is
  3.6× faster than writing the same models in full); the docs state these figures. No automatic discovery, no
  query-level writer, no JAX-RS artifact.
- **D-354** R-JSN-03 and R-JSN-04: exact property paths, joins gated by their full presence key, child loads read in
  their declaring scope, a new scope at each child element.
- **D-355** R-JSN-05 and R-JSN-07: a `null` set fails, a rebuilt set has no loads, copies must keep the set, and the
  writer follows the effective selection with no authorization guarantee.

## Milestone sketch (M50 in 0.22.0, D-359; freeze moves to M51)

| Slice | Scope |
|---|---|
| M50.1 | The startup benchmark route, its model generator, the AC-QA path checks and the docs section with the measured figures. |
| M50.2 | The five `FieldIndex` additions and their builder methods, generated by the processor (nested-index suppliers, the selection member, the `VarHandle` reader); `model-query-jackson`'s Jackson 2 module, R-JSN-01 to R-JSN-07 with the supported boundary, its TCK tests; INV-7 and ArchUnit. |
| M50.3 | The Jackson 3 module and its tests (`UnrolledBeanSerializer` recognised); the dependency-isolation smoke tests; the JPMS access test; the Spring Boot sample on Boot 3.4 and 4; the JSON docs page with claim 3's figures. |

## Acceptance spike

On a local `spike/rfc-0040` branch, results in `rfc/0040-spike-results.md`, data in `rfc/0040-spike-data/`
(scrubbed). Part A runs as designed above against claims 1 and 2. Part B builds the Jackson 2 module with the
registration API and the `FieldIndex` additions, plus a minimal Jackson 3 feasibility test before the shared API is
frozen. One more claim, set before its run:

3. **Cheap (soft).** Writing a 50-row page of a ten-column model costs at most 1.3× each baseline, measured
   separately for a two-column and a full selection (JMH, Jackson 2, `jdk8` registered, Afterburner off, the same
   output sink, `selected` hidden in every baseline): against plain Jackson writing the same models, and against a
   plain Jackson writer emitting the same JSON (so the module is not credited for writing fewer bytes). Output and
   accessor counts are asserted before timing.

A miss on claim 1 sends Part A back; a miss on claim 2 or 3 is reported and stated in the docs, not hidden.

**Outcome** (`rfc/0040-spike-results.md`, data in `rfc/0040-spike-data/`): claim 1 passes on both databases; claim 2
misses at N = 10 and 100 (fixed cost, see D-352); claim 3 misses three of its four limits in every run, after one
revision that precomputes field positions and visits only selected bits (D-353). The functional spike works on
Jackson 2.22.3 and 3.1.8, and isolated classpaths with only one Jackson line each emit `{"id":1}`. The informational
second-factory and recreated-definition modes were only smoke-tested, and the Spring Boot context with `N`
repositories was not built; neither carries a claim. A strictly parameterized child setter or record constructor
still fails to compile in the generated wither (a processor limit that predates this RFC); a raw-list setter works.

## Compatibility

Additive for the library: a new artifact, five `@Incubating` `FieldIndex` methods with three builder methods, and a
benchmark; no existing signature, rule, SQL or mapping changes. One access requirement is new: a setter-only
`@Selected` class read from another JPMS module needs a getter or a qualified `opens` (*Access across modules*). For an application, adding a `@Selected` component changes its record's
canonical constructor, and registering the module changes its JSON contract (fewer properties, at every nested
level a registered model reaches); the docs say so.

## Alternatives

- **Do nothing.** Part A leaves the startup question unanswered against Blaze; Part B leaves `null`-for-unselected
  in every response.
- **Automatic discovery** (a generated descriptor and a `ServiceLoader` entry). Zero configuration, but reopens the
  processor's contract (R-GEN-05, incremental processing), and `@Selected`'s CLASS retention and the configurable
  `Q<M>` name and package (R-PROC-04, R-GEN-35) rule out a runtime lookup. Rejected for now (D-353); registration is
  one line per model.
- **Full manual registration** (`model(BookView.class, QBookView.fields(), BookView::selected)`). No processor change,
  but more boilerplate and a second place for correlated-child metadata.
- **A query-level writer from the `ColumnSet` or fetch plan** for models without `@Selected`. The caller must hand the
  selection to the writer per response, which Spring MVC's return-value handling has no place for.
- **Write a `null`-set instance in full.** Leaks unselected values, class initialisers included, the moment a
  finisher drops the set; fail-closed matches INV-5.
- **`@JsonInclude(NON_NULL)`.** Hides real nulls in selected columns; cannot tell "not loaded" from "empty".
- **Jackson 2 only.** Spring Boot 4 is Jackson 3; the build already has a Boot 4 profile.
- **A JAX-RS `MessageBodyWriter`.** Duplicates the Jackson provider every such stack already has.
- **`T(500) ≤ 6 × T(100)` as the hard claim.** A large fixed cost hides a quadratic term (50,000 + N² gives 5×);
  the slope ratio removes the constant.

## Unresolved questions

- None. D-352 to D-355 were proposed in the draft and accepted by the user (2026-12-21); placement is D-359.
