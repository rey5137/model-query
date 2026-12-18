# RFC 0038 — A GraphQL adapter: selections as fetch plans, Relay connections, typed `where`

- **Status:** accepted (2026-12-18, D-327 to D-334).
- **Gate amendment (D-339, D-340).** Typed child fields replace string registration. Both lists and connections
  project application loads recursively. See R-GQL-01/03/05 and R-FCH-26 for the final rules.
- **Affects:**
  - **New `integration/51-graphql.md`:** area `GQL`, R-GQL-01 to R-GQL-12, AC-GQL-01 to AC-GQL-14. `SPEC.md` routes
    to it and lists `GQL` among the areas.
  - **`SPEC.md` INV-7:** `graphql` depends on `jpa` only (public types) plus graphql-java; no module depends on it.
    **`delivery/61`:** the module list and the BOM gain `model-query-graphql`.
  - **`engine/21`:** R-PAG-16 gains `KeysetSpec#withRowCursors()`; new R-PAG-28 (a cursor per row); R-PAG-21 is
    unchanged (the adapter's Relay flags are R-GQL-07's, not the engine's).
  - **`api/12`:** new R-FLT-33 (`RequestFilters#bindValues`, typed values with `and`/`or`/`not` groups);
    R-FLT-30/31's codes and allow-list are reused.
  - **`api/15`:** R-FCH-26 adds `FetchPlan.project` for application restrictions on selected loads.
  - **`reference/90`:** new `MQ1322` (connection arguments), `MQ1323` (an unmappable selection), `MQ4020` (schema
    check).
  - **`reference/92`:** D-327 to D-334.
  - **`delivery/62`:** M47 is this RFC, shipping in 0.21.0 with M46; the freeze moves to M48.
  - **`model-query-core`:** `@Incubating KeysetSpec#withRowCursors()`, `@Incubating KeysetSlice#cursors()`.
  - **`model-query-jpa`:** the per-row encoding in `Keyset`; `@Incubating RequestFilters#bindValues`.
  - **New `model-query-graphql`:** `GraphQlModel`, `GraphQlConnection`, `ModelQueryGraphQlErrors` (all
    `@Incubating`).
  - **`model-query-tck`:** the tests below, on every Tier-1 target and both Hibernate lines.
  - **Docs:** new `graphql.md` (plain graphql-java and Spring for GraphQL tabs, CC-DOC-01); `comparison.md` gains
    a GraphQL row.
  - No `INV-*` meaning changes (INV-7 gains a module), no change to any existing signature, no `VendorProfile` method,
    no SQL snapshot change for a query that asks for no row cursors.
- **Discussion:** roadmap candidate #4 (GraphQL adapter). Spike: `rfc/0038-spike-results.md` (180 selection
  executions, 36 full Relay traversals over 12,720 pages, 264 filter cells, 19 schema-check occurrences; H2,
  PostgreSQL 17, MySQL 8.4; Hibernate 6.6 and 7.4; graphql-java 26.2; Spring for GraphQL 2.1.1).

## Summary

A GraphQL server over JPA either loads entities field by field (one statement per parent and per association), or
hand-writes a projection per query shape. This RFC turns the client's selection into the model query's columns and
fetch plan, so one GraphQL request runs the statements a hand-written fetch plan would, and nothing the client did not
ask for is read:

```java
// Once, at startup: a hand-written SDL type per model, checked against the model's fields (MQ4020)
static final GraphQlModel<Order, Long, OrderView> ORDERS =
        GraphQlModel.<Order, Long, OrderView>of("Order", QOrderView.fields())
        .child(QOrderView.LINES, GraphQlModel.of("Line", QLineView.fields()));
ORDERS.check(schema);

// The root DataFetcher: the application's query (tenant filter, order) + the client's selection and where
DataFetcher<GraphQlConnection<OrderView>> orders = env -> ORDERS.connection(env, executor,
        QOrderView.query()
                .where(f -> f.eq(QOrderView.TENANT, tenant(env))
                             .apply(FILTERABLE.bindValues(env.getArgumentOrDefault("where", Map.of()))))
                .orderBy(QOrderView.CREATED.desc())
                .build(),
        100);                                              // the largest page a client may ask for
```

```graphql
{ orders(first: 20, after: "…", where: { status: { eq: OPEN }, total: { gte: 10 } }) {
    totalCount
    edges { cursor node { id status customer { name } lines { sku quantity } } }
    pageInfo { hasNextPage endCursor } } }
```

That request runs three statements: the keyset page (selecting `id`, `status`, the customer's `name` through the
model's `@Join`, and the order keys), one keyed round for the 20 orders' lines, and a count because `totalCount` was
selected. Graphql-java's default field-by-field fetching took 101 statements for 50 orders (spike Step 1). The module
holds no Spring code; Spring for GraphQL runs the same `DataFetcher` (INV-8).

## Motivation

- **N+1 by default.** Graphql-java resolves each field on its own. With entities behind it, 50 orders with their
  lines took 101 statements from a fresh persistence context, against 2 for the same selection through a fetch plan
  (spike Step 1, every Tier-1 target).
- **Over-fetching.** A projection fixed per endpoint reads every column a client could ask for. A selection-driven
  `SelectSet` read exactly the selected columns plus the keys the engine needs, in all 156 supported executions.
- **A second cursor format.** Relay connections need a cursor per edge. Hand-written adapters usually encode an
  offset (a moving target under inserts) or a private keyset format; ours already has a versioned, fingerprinted,
  length-capped codec (R-PAG-17 to R-PAG-19), but only for a page's two ends.
- **String binding loses values.** Reusing `RequestFilters.bind` by flattening GraphQL input to strings split the
  literal `"a,b"` and turned a one-row equality into 999 rows; an offset timestamp without seconds failed to parse
  (spike Step 2, binding x). Binding the values graphql-java already coerced lost nothing.

## Design

### The mapping (D-327, D-328, D-329)

```java
// model-query-graphql, @Incubating; depends on model-query-jpa and com.graphql-java:graphql-java only
public final class GraphQlModel<E, K, M> {
    public static <E, K, M> GraphQlModel<E, K, M> of(String objectType, FieldIndex<M> fields);
    public <C> GraphQlModel<E, K, M> child(ChildField<M, C> field, GraphQlModel<?, ?, C> mapping);
    public GraphQlModel<E, K, M> scalar(Class<?> javaType, String graphQlType);      // beyond the built-in pairs
    public void check(GraphQLSchema schema);                                          // MQ4020, every mismatch at once
    public ModelQuery<E, K, M> select(DataFetchingEnvironment env, ModelQuery<E, K, M> application);
    public GraphQlConnection<M> connection(DataFetchingEnvironment env, ModelQueryExecutor<E> executor,
                                           ModelQuery<E, K, M> application, int maxSize);
}
```

**R-GQL-01** `select` reads `env.getSelectionSet()` and keeps the application query's `where`, order, grouping,
locking and source. It projects the application plan onto the selection before calling `withFetch`, retaining
child filters, order and bounds and value bounds. A scalar field resolves through
`FieldIndex.resolve`; a nested object over a `@Join` model resolves as its dotted property path (`customer { name }`
is `customer.name`); a field registered with `child` becomes a child plan built recursively from the child's own
mapping. Aliases of one field merge, and so do several sub-selections of one child; fragments, inline fragments and
`@include`/`@skip` are applied by graphql-java before the walk. `__typename` adds no column at the root; a nested
`@Join` object selected only for `__typename` selects the join's presence key, so it stays non-null when the row
exists (spike review finding 1).

**R-GQL-02** A selected field the mapping cannot answer is `MQ1323` at request time, before any statement: a field
with arguments on a child (`lines(first: 2)`; per-parent paging is not a fetch-plan feature, D-329) and a field that
`check` would have refused but the schema changed since. The spike's 24 such executions failed before SQL on
every target.

**R-GQL-03** `check` walks the SDL object type named in `of` and every child mapping's type, and throws one
`MQ4020` listing every mismatch: a field the `FieldIndex` lacks; a scalar whose GraphQL type does not match the Java
type (the built-in pairs: `String`, `Int` over `int`/`Integer`/`short`, `Float` over `double`/`float`, `Boolean`,
`ID` over `String`/`Long`/`Integer`/`UUID`, an enum type over a Java enum by name; anything else through `scalar`); a
non-null object over an `Optional` `@Join`; a list over a scalar or a `@Join`; a non-list (or a connection) over a
child. It does **not** check column nullability: the `FieldIndex` does not know it, and the spike's five
non-null-over-nullable cases passed the check. Such a field fails at request time with graphql-java's own non-null
error naming it (documented).

### Relay connections (D-330, D-331)

```java
// model-query-core, @Incubating
public KeysetSpec withRowCursors();          // on KeysetSpec: also encode a cursor for every row of the page
public List<String> cursors();               // on KeysetSlice: one per content element, in content order; empty
                                             // unless the spec asked for them

// model-query-graphql, @Incubating
public record GraphQlConnection<M>(List<Edge<M>> edges, PageInfo pageInfo, OptionalLong totalCount) {
    public record Edge<M>(String cursor, M node) {}
    public record PageInfo(boolean hasPreviousPage, boolean hasNextPage,
                           Optional<String> startCursor, Optional<String> endCursor) {}
}
```

**R-PAG-28** A keyset page whose spec says `withRowCursors()` encodes each returned row's keyset values with the
page's fingerprint through `KeysetCursorCodec`, before mapping, so hidden order keys need not be selected into the
model. Cursor `i` positions exactly as the end cursor of a page ending at row `i` would: `after(cursors().get(i))`
starts at row `i + 1`, `before(...)` ends at row `i - 1`. The look-ahead row gets none. `MQ2210` applies per row. A
spec without it encodes only the ends, as today.

**R-GQL-04** `connection` reads `first`/`after` or `last`/`before` from the field's arguments. Exactly one of
`first` and `last`, between 1 and `maxSize`, else `MQ1322` before any statement (Relay allows zero and both; this
adapter refuses them, documented). `after` with `last`, or `before` with `first`, is `MQ1322`. A cursor decodes as a
keyset cursor: `MQ2208` malformed, `MQ2209` another order (R-PAG-19). The application query must be orderable by
keyset (R-PAG-*'s refusals apply unchanged: grouped, NULL key, to-many selection).

**R-GQL-05** `connection` runs `select` on the `edges { node }` selection, then one keyset page with
`withRowCursors()` when the selection includes `edges { cursor }`, `pageInfo.startCursor` or `pageInfo.endCursor`.
D-337 supersedes D-331's edge-only rule. Use the first and last row cursors for page ends and leave unselected
edge cursors null. Run `count` only for a selected `totalCount`. A row cursor for 1,000 edges cost
73.5–104.7 µs and about 577 KB per page in the spike; 20 edges, under 4 µs.

**R-GQL-06** Traversal is the keyset page's: forward and backward walks over 1,000 rows at sizes 1, 20 and 100
returned every row exactly once on every target (36 of 36). A deleted boundary row keeps its position (R-PAG-24): the
next page starts after where it was, rather than Relay's "ignore an unknown cursor".

**R-GQL-07** **Flags.** In the requested direction, the flag is the engine's (`first`: `hasNextPage = read > size`;
`last`: `hasPreviousPage = read > size`). The opposite flag is always `false`, which the Relay specification permits
when it cannot be determined efficiently. R-PAG-21's `after → hasPrevious() == true` is not exposed: after edge 1 of
the whole list it claimed a previous page that does not exist (spike Step 2).

### Typed `where` (D-332)

```java
// model-query-jpa, on RequestFilters<M>, @Incubating
public UnaryOperator<Filters<M>> bindValues(Map<String, ?> input);
```

**R-FLT-33** `bindValues` binds a tree of already typed values over the same allow-list, operators and codes as
`bind` (R-FLT-30, R-FLT-31): `{ name: { op: value } }` with the operators of R-FLT-30 (`in`/`notIn` take a list,
`isNull` a Boolean), plus `and: [...]`, `or: [...]` and `not: {...}` groups. Terms of one object are ANDed; the whole
fragment is one group for `Filters.apply`, so a client `or` can neither replace nor widen the application's terms
(both branch orders tested, spike review finding 3). A value that is an instance of the field's `type()` binds as
is; a `String` goes through the `ValueConverter`; an integral or decimal number converts to a numeric `type()` only
if exact, else `MQ1320`. No comma splitting and no reserved keys. Depth over 8 or more than 64 terms is `MQ1319`. A
GraphQL input type the application declares (`OrderWhere`) is checked by graphql-java first: an unknown name or a bad
enum literal is a validation error before binding; an excluded name that the input type allows is `MQ1318`.

### Errors (D-333)

**R-GQL-08** `ModelQueryGraphQlErrors.handler()` is a graphql-java `DataFetcherExceptionHandler` that turns a
`ModelQueryException` into a `GraphQLError` with `extensions.code` = the `MQ` code. A code in
`RequestFilters.requestErrors()`, `MQ1322`, `MQ1323`, `MQ2208` or `MQ2209` is classified `BAD_REQUEST` with its
message (client input truncated as R-FLT-31 says); any other code is `INTERNAL_ERROR` with the code and no message.
Other exceptions go to graphql-java's default handler. `ModelQueryGraphQlErrors.toError(ModelQueryException,
DataFetchingEnvironment)` is the same mapping for a Spring for GraphQL `DataFetcherExceptionResolver`.

### What does not change

- `ModelQueryExecutor`, `ForwardingModelQueryExecutor` and the Spring repository: no new method; row cursors are a
  `KeysetSpec` option, so every route to a keyset page has them.
- R-PAG-21's flags for `KeysetSlice` callers, the cursor format (R-PAG-17 to R-PAG-19) and its version byte.
- `RequestFilters.bind`'s string syntax and its comma rule.

## New ids

| Id | Statement |
|---|---|
| R-GQL-01 to R-GQL-08, R-PAG-28, R-FLT-33 | as above |
| R-GQL-09 | `model-query-graphql` imports neither `org.springframework` nor `org.hibernate` (ArchUnit). |
| R-GQL-10 | graphql-java 26.x is the compiled baseline; the nightly runs the TCK's GraphQL suite against the graphql-java version of the current Spring for GraphQL release. |
AC-GQL-10 also checks that only edge cursor or page end selections request row cursors (D-337).
AC-GQL-11 applies R-FLT-31 and R-FLT-33. Each conjunct excludes its own counterexample.

| R-GQL-11 | A `GraphQlModel` is immutable (INV-9): `child` and `scalar` return a new mapping, so one is a `static final`. |
| R-GQL-12 | The docs show each runnable snippet with plain graphql-java and Spring for GraphQL (CC-DOC-01). |
| AC-GQL-01 | q1–q8 and q10 of the spike: the response equals the JPQL reference and the SQL selects only the selected columns plus engine keys, on list and keyset routes. |
| AC-GQL-02 | 50 parents with their children: two statements (statement inspector), every target. |
| AC-GQL-03 | A nested `@Join` selected only for `__typename` is non-null for an existing row and null for a missing one. |
| AC-GQL-04 | `MQ1323` for child arguments, before any statement. |
| AC-GQL-05 | `check` reports each mismatch of R-GQL-03 in one `MQ4020`, and accepts the matching SDL; asserted per occurrence. |
| AC-GQL-06 | On a stable set of 1,000 rows, both walks visit each once at sizes 1, 20, 100 on all targets and lines. |
| AC-GQL-07 | Every edge cursor, used as `after` and as `before`, starts or ends at the next or previous row (R-PAG-28), including a composite and a hidden order key. |
| AC-GQL-08 | `MQ1322` for both, neither, zero, negative and over-`maxSize` sizes and mixed directions; `MQ2208`, `MQ2209` for a malformed and a foreign cursor. |
| AC-GQL-09 | R-GQL-07's flags at both ends of the list, in both directions, and after a deleted boundary row. |
| AC-GQL-10 | Without child loads, one statement. Selecting `totalCount` adds one count and returns the exact total. |
| AC-GQL-11 | `bindValues` matches manual filters per term for AC-FLT-40 types, conversion, one `"a,b"` and offset time. |
| AC-GQL-12 | A client `or` in either branch order and a client `not` stay inside the application's tenant filter (ids and counts). |
| AC-GQL-13 | `ModelQueryGraphQlErrors` maps each request code to `BAD_REQUEST` with `extensions.code`, and an internal code without its message. |
| AC-GQL-14 | The same `DataFetcher` under Spring for GraphQL 2.1 returns the plain graphql-java response (nightly). |

## Milestone sketch (M47, 0.21.0 with M46; freeze moves to M48)

| Slice | Content | Tier |
|---|---|---|
| M47.1 | `KeysetSpec#withRowCursors`, `KeysetSlice#cursors`, per-row encoding in `Keyset`; R-PAG-28; `RequestFilters#bindValues`, R-FLT-33; `MQ1322`, `MQ1323`, `MQ4020` in `MqCode`; AC-GQL-07 (engine side), AC-GQL-11, AC-GQL-12 through `bindValues` | `opus` / `high` (paging correctness, public API) |
| M47.2 | New module `model-query-graphql` (POM, BOM, ArchUnit R-GQL-09), `GraphQlModel` `of`/`child`/`scalar`/`select`/`check`; AC-GQL-01 to AC-GQL-05 | `sonnet` / `high` |
| M47.3 | `connection`, `GraphQlConnection`, R-GQL-04 to R-GQL-07; `ModelQueryGraphQlErrors`; AC-GQL-06 to AC-GQL-10, AC-GQL-13 on every target | `sonnet` / `high` |
| M47.4 | Docs page with both tabs, `comparison.md`, a `samples/` GraphQL app; the Spring for GraphQL nightly leg, AC-GQL-14 | `sonnet` / `medium` |

Model: `architect-review` at the M47 gate (new module boundary, `@Incubating` surface, cursor positioning).

## Acceptance spike

Done before this draft: `rfc/0038-spike-results.md`, data in `rfc/0038-spike-data/`. The spike module stays on its
local branch. Its `EdgeCodec` encodes only the fixture's single `Long` key with the package-private fingerprint; the
shipped row cursors come from `Keyset.encode` before mapping (R-PAG-28). Its proposed `pageWithCursors` executor
method became a `KeysetSpec` option here (D-330), so no executor interface grows.

## Compatibility

Additive. A new module, two `@Incubating` methods on core types, one on `RequestFilters`. The cursor format and every
existing signature are unchanged. graphql-java is a dependency of the new module only. No `japicmp` impact before 1.0.

## Alternatives

- **Spring for GraphQL glue** (auto-configuration, `@SchemaMapping` helpers). Not needed: the spike ran the plain
  `DataFetcher` under Spring for GraphQL 2.1.1 with no Spring code in the adapter. Can come later on top (D-327).
- **SDL generation from `@QueryModel` models.** Out of scope (user, 2026-12-18): a generated schema is a second public
  contract per model; schema-first keeps the client-facing names the application's.
- **Flattening GraphQL input into `RequestFilters.bind`.** Lossy: the comma rule split `"a,b"` (999 rows instead of
  one) and the ISO parser refused graphql-java's shortened offset timestamp. Rejected for `bindValues` (D-332).
- **A `pageWithCursors` method on `ModelQueryExecutor`** (the spike's proposal). Grows an interface every forwarding
  executor and the repository must follow; a `KeysetSpec` option reaches every route already (D-330).
- **Exposing R-PAG-21's flags as Relay's.** Claims a previous page that does not exist after the list's first edge;
  an `EXISTS` probe for an exact flag is a second statement R-PAG-21 already rejects (D-331).
- **Per-parent child paging** (`lines(first: 2)`). A correlated child's `maxPerParent(n)` (R-FCH-25) caps without
  paging, and plain children have no per-parent limit; refused as `MQ1323` (D-329) until a fetch-plan feature exists.
- **Checking column nullability at startup.** Needs the provider's mapping at `check` time (an `EntityManagerFactory`
  argument and `SingularAttribute.isOptional()`, which misses `@Column(nullable)`); left to graphql-java's request-time
  non-null error (D-328).
- **Offset connections.** An offset cursor moves under inserts and deletes; keyset only.

## Unresolved questions

None. D-327 to D-334 were proposed in the draft and accepted by the user (2026-12-18):

- **D-327** `model-query-graphql` on `jpa` + graphql-java 26.x only; INV-7 gains it; no Spring, no Hibernate.
- **D-328** Schema-first: `GraphQlModel` per SDL object, `check` → one `MQ4020`; column nullability not checked.
- **D-329** Selection rules of R-GQL-01/02; per-parent child arguments are `MQ1323`.
- **D-330** Row cursors as `KeysetSpec#withRowCursors()` + `KeysetSlice#cursors()`, same codec, encoded before mapping.
- **D-331** Relay arguments and flags of R-GQL-04 to R-GQL-07: one of `first`/`last` in 1..`maxSize`; the opposite
  flag is `false`; keyset positions for deleted cursors.
- **D-332** The `where` argument binds typed values through `RequestFilters#bindValues` (amends the user's
  "through `RequestFilters`" scope choice: same allow-list, operators and codes, no string round trip), with
  `and`/`or`/`not` groups inside one `apply` group.
- **D-333** `ModelQueryGraphQlErrors`: `MQ` code in `extensions.code`; request codes `BAD_REQUEST`, others
  `INTERNAL_ERROR` without message.
- **D-334** M47 ships in 0.21.0 together with M46 (0.21.0 held, user 2026-12-18); the freeze moves to M48.
