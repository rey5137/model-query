# 52 — Selection-aware JSON

**Covers:** Opt-in Jackson serialization of query results (RFC 0040, D-353..D-355, D-360..D-365).
**Read when:** changing registration, property resolution, selection scopes or access requirements.
**Owns:** `R-JSN-*`, `AC-JSN-*`. See also `processor/31` R-GEN-32 and `api/10` R-COL-24.

**R-JSN-01 The module.** `model-query-jackson` holds `com.rey.modelquery.jackson.ModelQueryJacksonModule` (Jackson 2,
a `com.fasterxml.jackson.databind.Module` with a `BeanSerializerModifier`) and
`com.rey.modelquery.jackson3.ModelQueryJacksonModule` (Jackson 3, a `tools.jackson.databind.JacksonModule` with a
`ValueSerializerModifier`), both `@Incubating`, built from immutable registrations. Jackson 2 and 3 are `optional`
dependencies; no class shared by both references either line in a signature. The module depends on `core` only
(INV-7) and has no Spring dependency. Spring Boot 3 and 4 install a `Module` / `JacksonModule` bean on the mappers
their Jackson auto-configuration manages; an application building its own mapper or HTTP provider registers the
module on it (Jackson 3 through the builder, before the mapper is built). A second module instance on the same
mapper fails setup with `IllegalArgumentException`, even after factory replacement. Refuse it before changing
the factory, its modifiers or the introspector chain. Combine registrations in one builder (D-362).
Register the module before the mapper serialises or creates an `ObjectWriter`. Jackson 2 setup throws
`IllegalStateException` if the serializer cache is not empty. An `ObjectWriter` created earlier but not used yet
cannot be detected. It keeps the earlier factory and fills the mapper's shared cache unguarded (D-363).

If Jackson 2 setup throws, discard the mapper and configure a fresh one before first use (D-365). The module
keeps its type id for Spring deduplication. By default Jackson has already recorded it and skips setup on a
retry with the same instance, so the mapper can still write unselected fields. Reuse the module on the fresh
mapper. If Jackson 3 build fails, discard the builder. A second build can skip module setup and write
unselected fields (D-365). Jackson 2 support starts at 2.18, the compile line. Both that line and the current
Jackson 2 release run in verification (D-361).

**R-JSN-02 Registration.** `builder().model(FieldIndex<M>)` registers one model. A duplicate model class fails at
`model` and a root without `@Selected` fails at `build`, both with `IllegalArgumentException`. The generated `fields()`
carries what the writer needs, all `@Incubating`:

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
Narrowing retains a join index only while a retained exposure reaches that join (R-COL-24). A filter-only key
cannot retain it. A child index follows the retained child declaration.
Building `fields()` performs no reflective lookup. A record's reader is an instance lambda; a class uses an accessible
getter, including inherited getters and those declaring only unchecked exceptions.
A class whose `@Selected` field is private with only a setter gets a reader that resolves a `VarHandle`
on its first read (see *Access across modules*).

When a registered root serializer resolves, validate its reachable joins and selected children, including empty
edges. Carry one set of active pairs of a model and its contextual writer set through contextual serializer
copies. Check each edge's contextual serializer, the one assigned to the edge if any, for configuration errors
before stopping descent at a repeated pair, so a model reached again with other writers is validated for the edges
those writers expose. Validate nested paths against the enclosing index using only the nested guard's resolved
writers after contextual exclusions. An ignored property or a whole-value serializer needs no column. Ambiguous
or unresolved properties, and a join whose index definitions conflict, fail resolution. Repeat configuration
failures on later calls without affecting uncontrolled uses of nested types. Serializer refusals are Jackson mapping
exceptions naming the model, path and offending class,
serializer or property. Cache immutable mappings only (INV-9). Equal scalar sets can carry different load marks
(R-COL-22), so eligibility cannot be cached by set equality.

**R-JSN-03 Which properties.** Resolve each writer to a declared model property by the union of exact,
case-sensitive matches (R-GEN-33) on Jackson's logical name before renaming under any accessor naming strategy,
the field or record accessor, and the processor's getter convention (`get`, `is`, both acronym spellings).
A lowercase letter following `get` or `is` keeps the prefix, so `island()` does not match `land`. For accessors
Jackson delegates separately, including an any-getter without a property definition, recover the logical
name with the mapper's accessor naming strategy. The wire name never participates. Two different matches are
ambiguous (R-GEN-10/11). Several writers can map to one property. No match means a derived property, even
if it reuses a model property's wire name (R-JSN-07).
The module wraps Jackson's own property writer and delegates the selected ones to it, so selected nulls,
`@JsonInclude`, views, converters and custom value serializers behave as today; the guard runs before the delegate
reads the value. With `s` the selection in scope:

- a select field (column, joined column, `@Computed`, `@Aggregate`) is written when `s.contains(field)`;
- a `@Join` at path `p` is eligible only when every component of the index's `presenceKey(p)` is selected (R-QRY-18,
  R-COL-24), applied at every intermediate join; once eligible, its value (an empty `Optional` for a selected LEFT
  miss included) goes to Jackson unchanged;
- a keyed, correlated, value or map child is written when the selection of the child's declaring model reports it
  loaded (`loaded`, R-GEN-29); an empty loaded child is written, loading is never inferred from the value;
- the `@Selected` property itself is never written;
- a property the model does not declare (a derived getter, a virtual property or a derived `@JsonAnyGetter`)
  is written as Jackson would, including when Jackson delegates the any-getter separately.

**Supported boundary** (D-360). Gate the final bean serializer after all modifiers, in either registration
order, and every other bean-family serializer that can receive a value: one named by `@JsonSerialize`
(`using`, `contentUsing`) on a class or property, and one a modifier assigns to a property. Jackson 2 setup
requires a serializer factory that exposes the modifier order (`BasicSerializerFactory`). The dropped-guard check needs
`MapperFeature.USE_ANNOTATIONS` enabled. The module's annotation introspector adds a first virtual property
to serializers for registered models and their subtypes. For other supertypes, including interfaces, it adds
the property only if there is already a writer. Empty supertypes keep Jackson's empty-bean behaviour.
The module's modifier removes only its own
synthetic writer by a registration marker that survives writer copies. An application property named
`@modelQueryGuard` follows the usual selection rules. When the modifier is no longer active (for example,
`setSerializerFactory(...)` after registration), the virtual property checks the runtime value (D-363).
It refuses a registered model or its subtype with a mapping exception before any read. For an unrelated
instance of the supertype it writes no field or array element. Once the guard is lost, refusal before any read
depends on the virtual property remaining first and active. If the application also excludes, drops or moves it,
unselected fields can be written (D-364, R-JSN-07).
Decide control at the value using the registered root or the enclosing edge, even for an interface view
introduced only by a subtype. An edge keeps every value its declared Java type, or element type, admits: a value
of another class is refused, not released. Only a value outside that type, which a non-bean serializer produced,
leaves the edge. Delegate uncontrolled values unchanged, keeping the original serializer's emptiness check.
For a controlled value require identity of the runtime class, serializer's target class and declared model, and
exactly Jackson's standard object-shaped bean serializer after contextualisation. Refuse mismatches before any
read, including empty subclasses, supertype views, array shapes and substitute, annotated or assigned bean
serializers. Serializer copies retain the gate. Refuse `@JsonUnwrapped`, mapped `@JsonAnyGetter` and
`@JsonTypeId`, and property-based object identity, named from the identity metadata. Non-bean serializers on a class
or property, including `@JsonValue`, custom and converting serializers, own
their output even on subtypes (R-JSN-07).

**R-JSN-04 Scopes.** Control only exact registered roots outside edges, joins of guarded beans and elements
of children declaring `@Selected`. The declared edge model determines the scope even if a subtype has its own
index. An unmarked child stays uncontrolled even if its class also occurs on a join.

| Reached as | Scalar and join eligibility | Child loads |
|---|---|---|
| A registered root | its own set | its own set |
| Join with `@Selected` | enclosing path intersected with its own set | its own set |
| Join without `@Selected` | enclosing path | none. A controlled child fails serializer construction |
| A child element with `@Selected` | its own set (a new scope) | its own set |
| A child element without `@Selected` | Jackson as today | Jackson as today |

The scope travels with the serialisation call, not the cached writer, so two joins of the same Java type, nested
collections and concurrent writes stay apart.

**R-JSN-05 Missing or rebuilt selections.** A controlled model that declares `@Selected` and whose set is `null`
fails before any property read with a Jackson mapping exception naming the model and path. An empty set writes no mapped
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

Serializers, serializer modifiers, writers and annotation introspectors the application installs itself own their
output, like `@JsonValue` and custom serializers (D-363). Known cases the guard does not see:
- a bean serializer another modifier assigns to a property writer that is not Jackson's plain one (`@JsonAppend`
  virtual writers), or assigns in `updateBuilder` or `orderProperties`, or puts inside a container serializer it
  builds;
- an annotation introspector registered after the module that supplies a bean serializer;
- `setAnnotationIntrospector` or `setConfig` replacing the module's introspector, which also removes the
  dropped-guard check (R-JSN-03);
- disabling `MapperFeature.USE_ANNOTATIONS` and replacing the factory, which leaves no dropped-guard check;
- after factory replacement loses the guard, a property filter or `@JsonIncludeProperties` excluding the
  synthetic property, or another modifier moving or dropping it. The application owns that output (D-364);
- an `ObjectWriter` created before registration (R-JSN-01).

An edge declared `Object` or as a raw container keeps every value, so a pass-through serializer's bean output there
is refused (fail-closed).

**Access across modules.** A generated reader in the model's own module needs no opening. When `@BindQueryModel`
sits in another JPMS module, column lookup and a public getter work with the package only exported, but a setter-only
class's private `@Selected` field is read through `MethodHandles.privateLookupIn`: the model's package must be
`opens`ed to the binding module, or the model must give the member a getter. Otherwise the first read throws
`IllegalStateException` naming the model and member (cause `IllegalAccessException`, or `SecurityException` under a
policy that denies private lookup). Jackson's own reflection needs are separate.

**JAX-RS.** Not a separate piece: an application whose JAX-RS stack serialises through a Jackson provider that uses
the configured mapper (a `ContextResolver<ObjectMapper>`) registers the module there. The docs page shows it.

## Acceptance criteria

| AC | Evidence |
|---|---|
| AC-JSN-01 | Records, classes, selected nulls, hidden initialisers, renames and ambiguous boolean getters rejected |
| AC-JSN-02 | Two join depths, implicit/composite keys, LEFT miss, all-null payload and partial-key copy |
| AC-JSN-03 | Keyed, correlated, value and map children, loaded-empty and unloaded, unknown and conflicting marks |
| AC-JSN-04 | Join and child scopes, child-only discovery, repeated child names, same-type joins and unmarked joins |
| AC-JSN-05 | Generated and application copies, `null`, empty and rebuilt sets, finishers and enrichers |
| AC-JSN-06 | Counters prove no skipped read. Real audit agent retains derived getter read behaviour. |
| AC-JSN-07 | M50.3. Jackson 2 and 3 alone and together, Boot 3.4 and 4 HTTP responses, unregistered types unchanged |
| AC-JSN-08 | Concurrent reuse, changing rows, nested recovery, repeat refusals, late setup, retry, replaced factory |
| AC-JSN-09 | A joined model with `@Selected` and a `null` set is a mapping exception naming model and path (D-417). |
