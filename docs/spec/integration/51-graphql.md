# 51 — GraphQL adapter

**Covers:** Schema-first mapping over graphql-java, Relay connections and error handling (RFC 0038).
**Read when:** changing the adapter or its selection and paging contracts.
**Owns:** `R-GQL-*`, `AC-GQL-*`. See also `api/12` R-FLT-33 and `engine/21` R-PAG-28.

## 1. Mapping (D-328, D-329, D-339, D-340)

**R-GQL-01** `GraphQlModel<E, K, M>.select(env, application)` reads `env.getSelectionSet()` and calls
`application.withFetch(plan)` (R-FCH-13), preserving root filters, order, grouping, locking and source.
The selection determines columns and loads, plus required engine keys. Project any application plan onto it
(R-FCH-26). Keep matching child filters, order and bounds recursively, and matching value bounds. A selected
child absent from the application plan uses its mapping and the identity operator. Omit unselected loads.
*Amended by D-344:* For registered child lists at each depth, map a supplied `first: n` to `firstPerParent(n)`
and use `projectCapped` (R-FCH-28). A smaller application cap wins quietly. Replace `maxPerParent(m)` only
when `n <= m`. Apply schema defaults as supplied by graphql-java. Absent or null values keep application bounds.
Correlated children and maps have no GraphQL selection path and never run. Reject an application join plan or
enricher anywhere in the plan, even under an unselected child, with `MQ1323` before SQL (D-340).
Before projection, reject a change to `isGrouped()` at the root or any matching child (R-AGG-07) with
`MQ1323` and `<path>: selection would change grouping` before SQL. The dotted path starts at the root object type.

Resolve scalars with `FieldIndex.resolve`, nested `@Join` properties by complete dotted path (including entity joins
such as `customer.label`, D-338) and registered children recursively with their own mapping. Merge aliases and
repeated child selections. graphql-java applies fragments, inline fragments,
`@include` and `@skip` before the walk. Root `__typename` adds no column. For a join selected only for `__typename`,
fetch only its complete `FieldIndex.presenceKey(path)` to distinguish missing and present rows (D-335).
A join without an exposed presence key is unmappable (R-GQL-02, R-GQL-03).

**R-GQL-02** Reject an unmappable selection with `MQ1323` before any statement, including a schema change after
startup. *Amended by D-344:* Reject child arguments other than R-GQL-01's `first`, values below one, values above
an application maximum (name the field path and maximum), and conflicting values across merged selections,
including a supplied cap alongside no cap. Equal caps merge into one load. Child fields remain lists.
*Amended by D-350:* On each selected child, reject a declared `first` other than `Int` or `Int!` with `MQ1323`
even when omitted. On a value child, reject any declaration of `first` with `MQ1323`, including `Int` and `Int!`.
A child without a `first` declaration still accepts a selection without arguments.

**R-GQL-03** `of(objectType, fields)` maps a hand-written SDL object to a model's `FieldIndex`. Register a child
with `child(ChildField<M, C> field, GraphQlModel<?, ?, C> mapping)`. The shared type parameter checks the
element model at compile time. At startup, `check(schema)` walks that object and every child mapping.
Report all mismatches together in one `MQ4020`, identifying each occurrence, including a registered field
missing from or unequal to the indexed child under that name.
*Amended by D-344:* Accept only `first: Int` or `first: Int!` on registered child lists. Include each unsupported
child argument and its field path in the same diagnostic.
Selecting such a registration gives `MQ1323` before SQL (D-339).

- Report fields absent from the index and scalar type mismatches. Built-ins pair String with String, Int with
  int/Integer/short, Float with double/float, Boolean with Boolean, ID with String/Long/Integer/UUID and enums by
  name. Register other pairs with `scalar(javaType, graphQlType)`.
  *Amended by D-417:* an SDL enum matches a Java enum when the simple names are equal and every Java constant's name
  is an SDL value; more SDL values are fine. The mismatch names the missing constants. Value children follow suit.
- Reject a non-null object over any model join (all are optional under R-PROC-08), an object without a presence
  key, a list over a scalar or join, and a non-list or connection over a child. Hand-built mappings opt into these
  nullable join semantics. The index cannot establish that a custom mapper always returns an object (D-335).
- The index lacks column nullability. Leave that check to graphql-java, whose request-time error names the field.

## 2. Connections and errors (M47.3, D-330 to D-333)

**R-GQL-04** `connection` accepts exactly one of `first` and `last` in 1..`maxSize`. Reject other sizes, both or
neither argument, `after` with `last` and `before` with `first` with `MQ1322` before SQL. This excludes zero and
both sizes even where Relay permits them. Apply keyset restrictions unchanged, including grouping, null keys and
to-many selections. Malformed cursors give `MQ2208` and another order gives `MQ2209` (R-PAG-19).

*Amended by D-417:* a `first` or `last` that is not an `Integer`, or an `after` or `before` that is not a `String`,
is also `MQ1322`, naming the argument.

**R-GQL-05** Apply `select` to `edges { node }` and execute one keyset page. The same application restrictions,
load projection and refusals apply (R-GQL-01). Correlated children and maps remain unselectable and never run.
Use `KeysetSpec.last(size)` for `last` without `before` (R-PAG-29).
Request `withRowCursors()` only for a selected `edges { cursor }` or either
`pageInfo` end (`startCursor`, `endCursor`). Take the ends from the first and last row cursors, empty on an empty
page (R-PAG-28, D-337). Unselected edge cursors are null. Run `count` only for a selected `totalCount`.
Typed client filters use `RequestFilters.bindValues` (R-FLT-33, D-332).
*Amended by D-417:* before any SQL, refuse with `MQ1323` every selected field directly under the connection other
than `edges`, `pageInfo`, `totalCount` and `__typename`, and every field under `edges` other than `cursor`, `node`
and `__typename`, by schema field name and whatever its data fetcher. The message names the field path and what is
read. `nodes` is not mapped; a later release may map it. `pageInfo` sub-fields are not checked.

**R-GQL-06** Traverse in keyset order in either direction, visiting each row once. A deleted boundary retains its
position (R-PAG-24). Resume beyond that position even if the row no longer exists.

**R-GQL-07** For `first`, set `hasNextPage` from the engine's look-ahead (`read > size`). For `last`, set
`hasPreviousPage` the same way. Always return false for the opposite flag, including after a cursor (R-PAG-21).

**R-GQL-08** `ModelQueryGraphQlErrors.handler()` maps a `ModelQueryException` to a `GraphQLError` with its MQ code
in `extensions.code`. Classify `RequestFilters.requestErrors()`, `MQ1322`, `MQ1323`, `MQ2208` and `MQ2209` as
`BAD_REQUEST` with the message and R-FLT-31 truncation. Return `INTERNAL_ERROR` with only the code for other MQ
errors. Delegate other exceptions to graphql-java's default handler. `toError(exception, env)` provides the same
mapping for a Spring for GraphQL `DataFetcherExceptionResolver`.
*Amended by D-417:* the handler logs an error whose code is not one of the request codes above exactly once, at
`ERROR`, through a `System.Logger` named after the class, with the code, the field's result path and the data
fetcher's exception. A request code logs nothing. `toError` never logs, so a resolver logs internal codes itself.

Cursor opacity is a client convention. Clients can recover hidden order values from a cursor. Keep sensitive keys
out of the ordering and authorize every request independently of the cursor.

## 3. Module contract

**R-GQL-09** ArchUnit forbids imports from `org.springframework` and `org.hibernate` in `model-query-graphql`
(D-327, INV-7, R-REL-03).
*Amended by D-417:* the module uses the public types of `jpa` and `core`, no `jpa.vendor` type, and of the
`@EngineFacing` surface only `FetchPlan.childLoads`, `joinPlans` and `enrichers` and `ChildLoad` with `correlated`,
`field`, `query` and `maxPerParent`, so it runs at `jpa`'s exact version.

**R-GQL-10** Compile against graphql-java 26.x. The nightly runs the GraphQL TCK against the graphql-java version
used by the current Spring for GraphQL release.

**R-GQL-11** All public types are `@Incubating`. A `GraphQlModel` is immutable and safe as a `static final`
(INV-9). Both `child` and `scalar` return new mappings.

**R-GQL-12** The docs show each runnable snippet with plain graphql-java and Spring for GraphQL (CC-DOC-01).

## 4. Acceptance criteria

AC-GQL-06 assumes a stable eligible set. Adding or removing a row-eliminating `INNER` join through a later
request's projection can change that set. Keep eligibility restrictions in application predicates across requests.
Cursor validation remains as specified in R-PAG-19.

For AC-GQL-10, request row cursors only for edge cursors or either page end (D-337).
AC-GQL-11 uses the AC-FLT-40 type matrix and the binding rules in R-FLT-31 and R-FLT-33.

| Id | Criterion |
|---|---|
| AC-GQL-01 | q1–q8 and q10 on list and keyset match JPQL. SQL selects only requested columns and engine keys. |
| AC-GQL-02 | The statement inspector sees two statements for 50 parents with children on every target. |
| AC-GQL-03 | A join selected only for `__typename` is non-null exactly when the joined row exists. |
| AC-GQL-04 | Unsupported arguments or an invalid `first` declaration, even if omitted, give `MQ1323` before SQL. |
| AC-GQL-05 | Check child typing at compile time. Accept matching SDL and collect all R-GQL-03 errors in one `MQ4020`. |
| AC-GQL-06 | On a stable set of 1,000 rows, both walks visit each once at sizes 1, 20, 100 on all targets and lines. |
| AC-GQL-07 | Each cursor resumes at its neighbour either way, including composite and hidden keys (R-PAG-28). |
| AC-GQL-08 | All R-GQL-04 size and direction errors (`MQ1322`), malformed (`MQ2208`) and foreign (`MQ2209`) cursors. |
| AC-GQL-09 | Check R-GQL-07 flags at both ends in both directions and after deleting a boundary row. |
| AC-GQL-10 | Without child loads, one statement. Selecting `totalCount` adds one count and returns the exact total. |
| AC-GQL-11 | `bindValues` matches manual filters per term for AC-FLT-40 types, conversion, one `"a,b"` and offset time. |
| AC-GQL-12 | Client `or` in either order and `not` preserve tenant restrictions on IDs and counts. |
| AC-GQL-13 | Each request code gives `BAD_REQUEST` with `extensions.code`. Internal errors hide the message. |
| AC-GQL-14 | Nightly checks the same fetcher returns identical data under Spring for GraphQL 2.1 and graphql-java. |
| AC-GQL-15 | List and connection keep child filters and order. Keep selected value bounds and omit other loads. |
| AC-GQL-16 | Application join plans and enrichers, even beneath unselected children, give `MQ1323` before SQL. |
| AC-GQL-17 | Child `first` obeys R-GQL-01 bounds, defaults and nulls. R-GQL-02 refusals give `MQ1323` before SQL. |
| AC-GQL-18 | `check` accepts `first: Int` and `Int!` on child lists. Other child arguments join one `MQ4020`. |
| AC-GQL-19 | Keyed and `through` child fields resolve entity joins with and without `first` (R-GQL-03, D-358). |
| AC-GQL-20 | Unread connection and `edges` fields are `MQ1323` and wrong argument types `MQ1322`, with no SQL. |
| AC-GQL-21 | The handler logs an internal error once with the fetcher's exception; request codes and `toError` none. |
| AC-GQL-22 | An SDL enum lacking a Java constant is `MQ4020`, `MQ1323` when selected, naming it. |
