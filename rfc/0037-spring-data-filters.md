# RFC 0037 — Spring Data `Specification`s and request-parameter filters

- **Status:** accepted (2026-12-18, D-316 to D-323).
- **Affects:**
  - **`integration/50-spring.md`:** new §4 "Filters from Spring" (the AC table becomes §5): R-SPR-19 to R-SPR-23,
    AC-SPR-23 to AC-SPR-32.
  - **`api/12`:** R-FLT-05 gains one note (a wrapped term is two-valued under `not`); R-FLT-11 gains one (a wrapped
    term inside `exists` is refused); new `Filters.isolated` (R-FLT-32); new R-FLT-30, R-FLT-31 for request-parameter
    binding (`RequestFilters`). R-FLT-30 was reserved by RFC 0019 and released by D-184; it is reused here.
    AC-FLT-40 to AC-FLT-43.
  - **`api/10`:** R-COL-24 gains one line: `FieldIndex.only(...)` is the allow-list a `RequestFilters` binds over.
  - **`engine/20`:** R-EXE-16 gains one note: a wrapped term reads its root entity in a sub-query.
  - **`api/14`:** R-WRT-11 gains one note: a wrapped term in a bulk update or delete counts as reading the target.
  - **`reference/90`:** new `MQ1316`, `MQ1317` (Specification wrapping), `MQ1318` to `MQ1321` (request binding).
  - **`reference/92`:** D-316 to D-323 (user, 2026-12-18); D-18 and D-24 amended
    (`JoinContext`'s public surface grows by `wrap`).
  - **`delivery/62`:** M46 is this RFC, the freeze moves to M47.
  - **`model-query-core`:** `@EngineFacing JoinContext#wrap`; `@Incubating Filters#isolated`; `@Incubating
    TreatRenderer#treatedBranches` (default: none).
  - **`model-query-jpa`:** `@Incubating RequestFilters<M>` and `RequestFilters.ValueConverter`.
  - **`model-query-hibernate`:** `HibernateTreatRenderer#treatedBranches` over `SqmFrom#getSqmTreats()`.
  - **`model-query-spring-data`:** `@Incubating SpringFilters` (Specification adapter and `ConversionService`
    binding).
  - **`model-query-tck`:** the tests below; a nightly leg on Spring Data JPA 4.0 with Hibernate 7.4.
  - **Docs:** new `spring-data-filters.md`; `spring.md` links it; `filters.md` §Escape hatch names `isolated` and
    `direct`.
  - No `INV-*` changes, no change to any existing signature, no `VendorProfile` method. One SQL snapshot class may
    move: a wrapped term next to a to-many filter joins R-EXE-16's semi-join (still correct).
- **Discussion:** roadmap candidate #8 (Spring Data interop). Spike: `rfc/0037-spike-results.md` (2,622 adapter
  cells and 140 binding cases; H2, PostgreSQL 17, MySQL 8.4; Hibernate 6.6 and 7.4; Spring Data JPA 3.4 and 4.0).

## Summary

Teams moving to Model Query from Spring Data JPA already have filters written as `Specification<E>`s, and controllers
that turn query parameters into filters by hand. This RFC lets both feed a model query's `where`, as fragments for
`Filters.apply`:

```java
// Part A: an existing Specification on the query's root entity
var query = QOrderView.query()
        .where(f -> f.eq(QOrderView.TENANT, tenant)
                     .apply(SpringFilters.spec(QOrderView.ORDER, OrderSpecs.hasLineOver(10))))
        .build();

// Part B: ?status=OPEN&total[gte]=10&customer.name[like]=ann over an explicit allow-list
private static final RequestFilters<OrderView> FILTERABLE = SpringFilters.request(
        QOrderView.FIELDS.only(List.of("status", "total", "customer.name")), conversionService);

@GetMapping("/orders")
ModelPage<OrderView> orders(@RequestParam MultiValueMap<String, String> params, Pageable pageable) {
    var bound = FILTERABLE.bind(params);                         // MQ1318..MQ1321 -> HTTP 400
    return repo.findPage(QOrderView.query().where(f -> f.eq(QOrderView.TENANT, tenant).apply(bound)).build(),
            pageable, CountMode.COUNT);
}
```

`where` replaces any predicate set before it (`ModelQuery.Builder#where`), so the fragments go through `apply` inside
the one `where` that also holds the query's fixed filters.

A Specification is rendered inside an `EXISTS` correlated on the root, so whatever joins it makes can neither
duplicate rows, inflate a total, nor remove rows from another `or` branch. An explicit `SpringFilters.direct(...)`
renders it on the root itself, unchecked, for callers who vouch for its joins as they would for `Filters.add`.

## Motivation

`Filters.add(label, (ctx, cb) -> spec.toPredicate(...))` already compiles, and the spike shows why it should not be
the answer (Verdicts 1, 7). A Specification is free to join; the joins land on the model query's own root:

- **Duplicates and inflated totals (INV-5).** A Specification joining `lines` over a query that already selects a line
  column returned four rows per purchase instead of two, and `COUNT` reported 12 for 6 (S4_PLURAL). The engine's
  semi-join rewrite (`engine/20` R-EXE-16, D-181) protects only an eligible plain query; a plural `HAVING`, a plural
  order or group term, a treated root, an implicit `get` through a collection, an entity join and a replayed render
  all bypass it. IMPLICIT, TREATED and ENTITY returned each id twice with the total doubled; REPLAY returned four rows
  each for ids 1, 2, 3, 4 and 6 (total 20), two of which match nothing.
- **Row loss across `or`.** A Specification navigating `customer.name` inside one `Filters.or` operand adds an inner
  join that removes the rows the other operand would have kept (OR_PATH, OR_JOIN: purchase 5 lost).
- **Silent group loss.** With a plural `HAVING`, the extra join doubled aggregate inputs and every group failed its
  `count = 2` test (S4_HAVING).

Across the matrix, the unchecked form returned wrong results in 78 cells; the wrapped form in none of 870 that ran.
Detecting the dangerous joins instead was tried and dropped: implicit plural paths, treated roots and entity joins
escape inspection, a replayed render can change its joins, and even a to-one join can eliminate an `or` branch.

Request binding is written by hand today, and the obvious hand-written version has three traps the spike measured:
the suffix syntax `total.gte` collides with a dotted field name (a field named `total.gte` turned a range into an
equality, Verdict 5); a JPA-converted column's `type()` is the Java type, so binding needs a converter for that type,
not the database's (Verdict 6); and an unchecked name lets a client filter on any column.

## Design

### Part A — the wrap in core (D-317, D-322)

```java
// JoinContext, model-query-core
@EngineFacing
public <E> Predicate wrap(TableField<E, E> root, BiFunction<Root<E>, CriteriaBuilder, Predicate> render);

// Filters, model-query-core: the same wrap without Spring (INV-8)
@Incubating
Filters<M> isolated(String label, TableField<E, E> root, BiFunction<Root<E>, CriteriaBuilder, Predicate> condition);

// TreatRenderer, model-query-core; implemented by model-query-hibernate
@Incubating
default List<From<?, ?>> treatedBranches(From<?, ?> node) { return List.of(); }
```

**R-SPR-19** `wrap` resolves `root` through the context and opens a sub-query on the context's statement with a fresh
root of the same entity, correlated by entity equality, `cb.equal(inner, outer)`, the idiom R-EXE-16's semi-join
already uses on every id shape (simple, embedded, `@IdClass`). It conjoins `render`'s predicate on the fresh root and
returns `cb.exists(sub)`. Each render builds a fresh sub-query (the spike saw four renders for a COUNT page, eight for
primary-key-first; Verdict 4), so no state survives between renders (INV-9). It records the root entity, and every
entity the sub-query's join tree reaches, as read in a sub-query, so a bulk update or delete carrying a wrapped term
runs key-first on MySQL (R-WRT-11) and its re-applied root predicates keep the term inside the key-first sub-query. A
wrapped term next to a to-many filter is moved into R-EXE-16's semi-join with the other terms; the result is the same.

**R-SPR-20** `wrap` refuses with `MQ1316`, naming the label:
- a `root` that does not resolve to the statement's own root (a join, a projected or recursive source's CTE root, a
  root whose JPA model type differs from the query's root type, a child loaded through a join);
- a correlated root, i.e. a term inside `Filters.exists` or a correlated child's correlation. Moving the term out of
  the `exists` gives the same rows (`EXISTS c: A(c) ∧ P` is `P ∧ EXISTS c: A(c)`), so refusing costs nothing and avoids
  a wrapped term silently testing a different child than the enclosing `exists` binds (spike CONFLICT);
- a context without a statement (`JoinContext.of(root, cb)`, an `ON CONFLICT` where);
- a render inside a `CASE` condition (`Expr.when`) or an aggregate's `filter`: in a grouped select the `EXISTS` would
  read the ungrouped root id, an error on PostgreSQL and H2 and silently wrong on MySQL without `ONLY_FULL_GROUP_BY`.

It is allowed in a query's, a `SubSelect`'s and a source query's `where`, and in a bulk update's or delete's `where`.
After `render` returns, it refuses with `MQ1317` a fetch anywhere in the fresh root's join tree, including under a
`treat`, which it walks through `ctx.renderOptions().treatRenderer().treatedBranches(...)` (D-322). Without
`model-query-hibernate` the default sees no treated branches, so a fetch under a `treat` reaches the provider
unchecked (documented). A `render` that returns `null` gives `null` to `Filters.add`, which raises `MQ1305` as today.

**R-FLT-32** `Filters.isolated(label, root, condition)` adds one labelled term (R-INS-03) that renders
`ctx.wrap(root, condition)`. A `root` that is not a root table of its model throws `MQ1316` when the term is added, so
a `static final` query fails at class initialization. Under `not(...)` it is `NOT EXISTS (...)`: two-valued, so it
keeps a row whose condition is UNKNOWN, unlike R-FLT-05's plain `NOT` (S10_NULL keeps purchase 5).

### Part A — the Spring adapter (D-316, D-317, D-319)

```java
public final class SpringFilters {                              // model-query-spring-data, @Incubating
    /** Filters.isolated over spec.toPredicate(root, null, cb), labelled "spring-specification:" + label. */
    public static <M, E> UnaryOperator<Filters<M>> spec(TableField<E, E> root, Specification<E> spec);
    public static <M, E> UnaryOperator<Filters<M>> spec(String label, TableField<E, E> root, Specification<E> spec);
    /** Rendered on the query's own root, unchecked: the caller vouches for its joins (as for Filters.add). */
    public static <M, E> UnaryOperator<Filters<M>> direct(String label, TableField<E, E> root, Specification<E> spec);
}
```

Spring Data 4.0's `PredicateSpecification<E>` needs no overload: `Filters.isolated(label, root, ps::toPredicate)`
(its `From<?, E>` parameter accepts the `Root<E>`), so the module keeps compiling against Spring Data 3.4.

**R-SPR-21** A three-argument Specification is called with `query == null`. `query.distinct(...)` and
`query.subquery(...)` inside it throw `NullPointerException` at the Specification's own call site (S6, S7). A
Specification that needs a sub-query builds it from `cb.createQuery()` (S8). Documented; not caught.

**R-SPR-22** `direct` calls the Specification on the resolved root itself, refusing anything but the statement's own
root with `MQ1316`, and checks nothing else: duplicates, inflated totals and lost `or` rows are the caller's risk,
documented next to `Filters.add` (D-24). It exists for a Specification the caller knows to be root-local and whose
extra `EXISTS` costs plan quality (the spike's timings, informational only, were within 15% on six rows).

**D-319, semantics of a wrapped term:**

- Two-valued under `not` (R-FLT-32). `spec(root, Specification.not(s))` keeps SQL `NOT` inside the sub-query and drops
  UNKNOWN rows, as Spring Data does (INNER_NOT); the docs point there for Spring's behaviour. Pushing `not` inside the
  `EXISTS` automatically would be wrong over a plural join.
- Refused inside `Filters.exists` (R-SPR-20), rather than filtering the parent independently.
- The wrap isolates separate `Filters` terms only. Joins inside one composed Specification (`where(a).or(b)`) keep
  their inner-join semantics, as in Spring Data (S9_NULL loses purchase 5 in both modes; S9_LEFT keeps it).

### Part B — request-parameter filters (D-318, D-320, D-321)

```java
// model-query-jpa, @Incubating: no Spring, reachable with a plain EntityManager (INV-8)
public final class RequestFilters<M> {
    public static <M> RequestFilters<M> over(FieldIndex<M> allowed, ValueConverter converter);
    public RequestFilters<M> reserving(String... keys);           // replaces the default: page, size, sort
    public UnaryOperator<Filters<M>> bind(Map<String, ? extends List<String>> params);   // a fragment for apply
    public static Set<MqCode> requestErrors();                     // MQ1318..MQ1321

    @FunctionalInterface
    public interface ValueConverter {
        Object convert(String raw, Class<?> type);                 // a lambda can target it
        static ValueConverter standard();                          // String, enums, boxed and primitive numbers,
    }                                                              // Boolean, UUID, BigDecimal, java.time ISO types
}

// model-query-spring-data
public static <M> RequestFilters<M> request(FieldIndex<M> allowed, ConversionService conversion);
```

**R-FLT-30** **Syntax.** A key is a filter name of `allowed.filterNames()`, optionally followed by one bracketed
operator: `name=v`, `name[op]=v`. Operators: `eq` (default), `ne`, `in`, `notIn`, `gt`, `gte`, `lt`, `lte`, `like`
(String only: a contains match with `%` and `_` escaped, R-FLT-06), `isNull` (`true` or `false`). A repeated key or a
comma list under `eq`/`in` is `in`, and under `ne`/`notIn` is `notIn`. A literal comma cannot be expressed
(documented). The reserved keys are skipped; every other key must bind. Terms are ANDed. A name not in `allowed` gets
the same `MQ1318` as an unknown name, so the error does not reveal which columns exist. `bind` returns a fragment for
`Filters.apply`. Servlet containers reject raw `[` and `]` in a query string unless allowed (Tomcat's
`relaxed-query-chars`) or percent-encoded by the client; the docs show both.

**R-FLT-31** **Types.** A value converts to the field's Java `type()` (for a JPA-converted column, the attribute's Java
type, not the database type; a primitive `type()` boxes) through the `ValueConverter`, and the binder checks the result
with `isInstance`. The term then calls the typed `Filters` method, so a bound filter renders exactly as the
hand-written one (92 of 92 in the spike). Errors, raised at `bind`, are `ModelQueryDefinitionException`s whose code is
in `requestErrors()`: `MQ1318` unknown or excluded name; `MQ1319` malformed key or value (unknown operator, empty value
or list element, several values for a range, `isNull` not `true`/`false`); `MQ1320` a value that does not convert, or
no converter for the type; `MQ1321` an operator that does not apply to the type (`like` on a non-String, a range on a
non-`Comparable`). A message quotes client input truncated to 64 characters with control characters escaped.

**R-SPR-23** `SpringFilters.request` adapts the given `ConversionService` (a Boot app passes its
`mvcConversionService`) and reserves `page`, `size` and `sort`. An app that renames Spring's `Pageable` parameters or
sets a prefix passes the same names to `reserving(...)`; otherwise a paged request gets `MQ1318`.

D-320: the public shape is a plain helper in `model-query-jpa` (request parsing is not query definition, so core
stays minimal before the freeze; INV-8 still holds), not a `HandlerMethodArgumentResolver` with an annotation. The
helper needs no `spring-web` dependency in `model-query-spring-data`, works in WebFlux and in non-web code, and keeps
the allow-list a visible constant. A resolver can be added later on top of it.

D-321: errors are `ModelQueryDefinitionException`s with the four codes above, not a new exception type:
R-ERR-05 seals `ModelQueryException` over its three subclasses. The docs page gives a `@ControllerAdvice` that maps a
code in `RequestFilters.requestErrors()` to 400.

D-322 (widens D-317): `JoinContext#wrap` takes a `TableField<E, E>`, owns the `MQ1316` and `MQ1317` checks,
walks treated branches through `TreatRenderer#treatedBranches`, and records the entities it reads for R-WRT-11; core's
`Filters.isolated` exposes it without Spring, so the safe form is reachable with a plain `EntityManager` (INV-8). D-317
named only the `@EngineFacing` hook; `isolated` adds one `@Incubating` method to `Filters`.

### What does not change

- Repository methods: no overload takes a Specification (D-316). A Specification enters only through `where`.
- `Filters.add`, `Filters.not`, `Filters.exists` and R-EXE-16's semi-join rewrite keep their meaning for every other
  term; no SQL changes for a query that uses none of the new terms.
- `Pageable` and `Sort` binding (R-SPR-04 to R-SPR-07).

## New ids

| Id | Statement |
|---|---|
| R-SPR-19 to R-SPR-23, R-FLT-30 to R-FLT-32 | as above |
| AC-SPR-23 | A wrapped Specification over a plural join returns the same ids and total as the JPQL `EXISTS` reference on list, COUNT page, primary-key-first page, keyset both directions, count, grouped, export and stream (S4_PLURAL, S4_HAVING). |
| AC-SPR-24 | IMPLICIT, TREATED and REPLAY Specifications return each id once and the reference total; ENTITY (a JPA 3.2 entity join) on the Hibernate 7.4 line. |
| AC-SPR-25 | A Specification navigating a nullable to-one inside one `Filters.or` operand keeps the other operand's rows (OR_PATH, OR_JOIN). |
| AC-SPR-26 | `Filters.not` over a wrapped term keeps UNKNOWN rows; `Specification.not` inside it drops them. |
| AC-SPR-27 | A simple, embedded and `@IdClass` id correlate on every id part (S4_IDCLASS, S4_EMBEDDED decoys). |
| AC-SPR-28 | `MQ1316` on a join field (at definition), a projected source, a term inside `Filters.exists`, a statement-less context, an `ON CONFLICT` where, a `CASE` condition and an aggregate filter; `MQ1317` on a fetch, and on a fetch under `treat` with `model-query-hibernate`; `MQ1305` on a null result. |
| AC-SPR-29 | `direct` renders on the root with no sub-query (SQL snapshot). |
| AC-SPR-30 | On MySQL, a bulk update and a bulk delete with a wrapped term run key-first and change exactly the rows `list` returns (R-WRT-11, mirroring AC-FLT-16). |
| AC-SPR-31 | A wrapped term in a `SubSelect`'s and a source query's `where` filters that statement's own root. |
| AC-SPR-32 | `SpringFilters.request` binds with the `ConversionService`, including a registered converter for a JPA-converted column's Java type, and ignores `page`, `size`, `sort` next to a resolved `Pageable`. |
| AC-FLT-40 | Every operator over String, enum, `int`, Integer, Long, BigDecimal, Boolean, UUID, LocalDate, LocalDateTime, Instant and OffsetDateTime matches its hand-written filter. |
| AC-FLT-41 | `customer.name[like]=ann%_` matches only the literal; `total[gte]=10` stays a range next to a field named `total.gte`. |
| AC-FLT-42 | `MQ1318` for unknown and excluded names alike; `MQ1319`, `MQ1320`, `MQ1321` for each listed malformed case; every code in `requestErrors()`. |
| AC-FLT-43 | `RequestFilters` with `ValueConverter.standard()` and with a lambda converter, no Spring on the class path (INV-8). |

## Milestone sketch (M46, 0.21.0; freeze moves to M47)

| Slice | Content | Tier |
|---|---|---|
| M46.1 | `JoinContext#wrap`, `Filters.isolated`, `TreatRenderer#treatedBranches` and its Hibernate implementation, `MQ1316`, `MQ1317`, the R-WRT-11 read record; AC-SPR-23 to AC-SPR-28, AC-SPR-30, AC-SPR-31 through `isolated` | `opus` / `high` (paging correctness, `@EngineFacing`) |
| M46.2 | `SpringFilters.spec`/`direct`; AC-SPR-29 and the Specification forms of AC-SPR-23 to AC-SPR-25; nightly Spring Data 4.0 leg | `sonnet` / `medium` |
| M46.3 | `RequestFilters` in `model-query-jpa`, `MQ1318` to `MQ1321`; AC-FLT-40 to AC-FLT-43 | `sonnet` / `medium` |
| M46.4 | `SpringFilters.request`, AC-SPR-32; docs page with the `@ControllerAdvice` sample and the bracket-encoding note | `sonnet` / `medium` |

Model: `architect-review` at the M46 gate (public API, `@EngineFacing` hook, paging correctness).

## Acceptance spike

Done before this draft: `rfc/0037-spike-results.md`, data in `rfc/0037-spike-data/`. The spike module stays on its
local branch. Its `SpikeWrap` is the prototype of `wrap`, not the shipped code: it imports `org.hibernate` (which core
may not, INV-7), throws `IllegalStateException`, and correlates on id attributes by hand.

## Compatibility

Additive. `model-query-spring-data` keeps compiling against Spring Data JPA 3.4; the three-argument `Specification`
keeps its signature in 4.0 (Verdict 3). No `japicmp` impact before 1.0.

## Alternatives

- **Unchecked by default, wrap on request.** 78 wrong results in the spike, several silent (doubled totals). Rejected
  by INV-5; kept as the `direct` opt-in.
- **Detect dangerous joins and wrap only then.** Dropped in the spike: implicit paths, treated roots, entity joins and
  replayed renders escape inspection, and a to-one join still loses `or` rows.
- **Wrap only in Spring.** Leaves plain-JPA users with only the unchecked `Filters.add` (INV-8); D-322 puts the wrap in
  core.
- **Repository overloads taking a Specification** (`findAll(q, spec)`). Out of scope (D-316): `where` already composes,
  and an overload would hide the wrap from the query's inspection.
- **Suffix operators** (`total.gte`). Collides with dotted names (Verdict 5).
- **Binding the database type.** A converted column's `type()` is its Java type; binding anything else would need the
  `AttributeConverter` at bind time.
- **An argument resolver and `@ModelFilters` annotation.** Needs `spring-web` and a second place to declare the
  allow-list; deferred (D-320).
- **`ProviderSupport` for treated branches.** Chosen per `EntityManagerFactory`, unreachable from a filter render;
  `TreatRenderer` already reaches filters through `RenderOptions`.

## Unresolved questions

None. D-319 to D-322 were proposed in the draft and accepted by the user (2026-12-18); D-323 schedules M46.
