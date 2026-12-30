# Candidates — not scheduled

Ideas worth an RFC later, none of them a milestone yet. A candidate becomes work only through an accepted RFC
(`delivery/61` R-REL-14) and a milestone in `mvp-plan.md`. This file holds no progress: when one is scheduled, its row
moves to the milestone and leaves here.

## From the Blaze-Persistence source review (2026-12-06)

A review of Blaze-Persistence's source (main, November 2026) against 0.17.0, looking for techniques to adopt, adapt or
beat. Ranked by leverage. Cost: **S** local, **M** several components, **L** a subsystem. Every candidate keeps the
`INV-*` invariants, the R-PAG-* refusals and the exact-total contract (INV-5).

| # | Candidate | Blaze reference | Fit and edge | Cost / risk |
|---|---|---|---|---|
| 1 | **Exact counts in the database** for every grouped shape, and count joins pruned only where the row count provably can't change. [RFC 0028](../../rfc/0028-grouped-counts-in-the-database.md) not adopted (D-268): the windowed count was slower than the client-side count. | `AbstractFullQueryBuilder` count building, `JoinManager` join elimination, `CountQueryTest` | Today a grouped count over a source with checks, a joined source, a refused treat or no provider support reads every group row into memory (R-EXE-03). Bounded ("at least N") counts would need a result type of their own. | M–L / high |
| 2 | **Fetch strategies to choose from** under the fetch-plan contract: `SUBSELECT` (the parent query as the child filter), later `MULTISET` (children aggregated into the parent row). The separate keyed child read stays the portable default. | `@BatchFetch`, `FetchStrategy`, `ToMultisetFunction`, `MultisetTupleTransformer` | A strategy changes cost, never content: per-parent identity, bag and map semantics, order, raw keys and refusal caps hold (R-FCH-*). Choose by measured round trips, payload and allocation. | L / high |
| 3 | **Faster keyset predicates**: a range-plus-exclusion form and row-value comparison `(a, b) > (?, ?)`, chosen per vendor in `VendorProfile` and by key nullability. [RFC 0030](../../rfc/0030-faster-keyset-predicates.md) not adopted (D-274): the hard claim (order 2 on PostgreSQL 17) failed at 1.01×, and the row-value form regressed MySQL. A narrower RFC (bounded form only with no NULL branch, PostgreSQL only) may follow. | `KeysetManager`, `KeysetPaginationHelper` | The portable predicate stays; a renderer is admitted only after forward and backward traversals return the same rows and failures (R-PAG-04–06/20/25). | M / high |
| 4 | **GraphQL adapter**: selection to column sets and fetch plans, Relay connections over the existing cursor codec. | `GraphQLEntityViewSupport` (its cursor drops high bits of large offsets and page sizes, `:840–866`) | Reuses `FieldIndex` and the typed cursor; no second cursor format; application filters are never replaced by the client's selection (P-3). | M / medium |
| 5 | **More window functions**: `NTILE`, `PERCENT_RANK`, `CUME_DIST`, `NTH_VALUE`, `LEAD`/`LAG` with any offset and default. | `core/impl/.../function/window/` (`ntile`, `percentrank`, …) | Closed, typed descriptors with defined result types and tie behaviour; removes a "choose Blaze instead" line from the comparison page. | M / medium |
| 6 | **Differential tests and optimisation gates**: each optimisation (count pruning, keyset forms, fetch strategies) checked against a plain reference rendering over generated data, plus a benchmark that must show the gain. | `CountQueryTest`, `KeysetPaginationTest`, the view test suites | Makes the correctness claims of 1–3 cheap to keep. | M / low |
| 7 | **Batch correlation generalised from key groups**: correlated values and child loads for many parents in one statement, by key batches. | `AbstractCorrelatedBatchTupleListTransformer` and `@BatchFetch` | Builds on D-204..D-208; Blaze restricts batch correlation at runtime where we could refuse at compile time. | M–L / medium |
| 8 | **Spring Data interoperability**: `Specification`-style filters and `Pageable`/`Sort` mapping onto models, without a second repository framework. | `integration/spring-data` | Smaller than Blaze's repositories; keeps the explicit query definition. | M / medium |
| 9 | **Startup and metamodel cost measured and kept small**: a benchmark of first-query time against model count. | `EntityViewManagerImpl` pairwise view checks and runtime proxy setup (`:205–260, 337–364`) | Evidence for a startup claim we can't make yet. | S to measure, M to change / low |
| 10 | **Jackson and JAX-RS**: plain records already serialise; an optional writer that skips unselected fields. | `integration/jackson`, `integration/jaxrs` | Ordinary serialisation is the edge; only the selection-aware writer is new. | S–M / low |
| 11 | **Join elimination beyond counts**: drop a to-one `LEFT` join whose target nothing reads, where row equivalence is proved. Closed without an RFC (D-315): Hibernate already omits the unread join, and AC-EXE-31 pins it. | `JoinManager` | Only with proofs; never on an assumed foreign-key or nullability default. | M / high |
| 12 | **Typed CTE and recursion hardened across providers**: provider composition tests for sources over sources and joined sources. | `CTEManager`, `CTEBuilder` | Keep our typed sources; close provider gaps such as D-192. | S–M / high |
| 13 | **Set operations**: keep the typed design and its uniqueness proofs; document and test, no general replacement. | `SetOperationManager`, `SetOperationTest` | Documentation and tests only. | S / medium |
| 14 | **Parameter diagnostics**: clearer errors for missing, duplicated or mistyped bound values; not Blaze's SQL rewriting. | `ParameterManager`, `CustomQuerySpecification` | New `MQ` codes only, no execution change. | S–M / low |
| 15 | **Polymorphic projections** (a model per subtype from one read). | entity-view inheritance | Defer until an adopter needs it; large API surface. | L / high |
| 16 | **Dirty tracking or updatable views**: skip. Explicit writes and the provider's own entity updates stay. | `entity-view` updatable views, flush strategies | A second ORM inside the library is the cost we exist to avoid. | — |

### Spec upkeep found by the same review

- Grouped keyset paging is not wholly missing: a direct grouped query refuses it (R-AGG-10, R-PAG-12), but a grouped
  source with a proven unique group key already pages by key (AC-SRC-03). An RFC on it must name the remaining gap.

## From the 0.21.1 unread-join work (2026-12-31)

**Create an entity join on its first read** (D-437, R-SRC-24). Today the engine builds the statement once to learn
which entity joins are read, then again without the unread ones. An internal holder could keep the join's definition
and create the provider's join, after any join it is anchored on, when a table or column first resolves through it.
One build would then be enough, and filter callbacks would run fewer times. No public API changes. Consider it after
0.22.0, if the second build proves to matter: it costs at most about 0.04 ms per page
([benchmark](unread-joins-benchmark.md)). Cost / risk: M / high. An RFC must settle:

- **Join order.** SQL would follow the order of first reads instead of registration, even when every join is read.
- **Late joins.** Row counting and the semi-join split inspect the joins that exist at that point. A join created
  afterwards must not escape them, or totals can be wrong.
- **Checks.** Validation that runs when a join is created must still run for a join nobody reads.
- **Joins that never wait.** `INNER`, `CHECK`, filtered and path-anchored joins are still created up front.
