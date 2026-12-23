# 50 — Spring Data and Boot Integration

**Covers:** `ModelQueryRepository`, the repository factory, `Pageable`/`Sort` adapters, and every `modelquery.*`
property.
**Read when:** changing the Spring surface or adding a property.
**Owns:** `R-SPR-*`, `AC-SPR-*`. Core behaviour is `engine/20..21`; nothing here may add behaviour the plain-JPA path
lacks (INV-8).

---

## 1. Repository

```java
public interface ModelQueryRepository<E> {
    <M> ModelPage<M> findPage(ModelQuery<E, ?, M> q, Pageable pageable, CountMode mode);   // total null under NO_COUNT
    <M> KeysetSlice<M> findKeysetPage(ModelQuery<E, ?, M> q, KeysetSpec keyset, Sort sort);   // sort unsorted: definition's order
    <M> List<M> findAll(ModelQuery<E, ?, M> q, Limit limit);
    long count(ModelQuery<E, ?, ?> q);
    <M> Optional<M> findOne(ModelQuery<E, ?, M> q);                // M14, R-SPR-15
    <M> Optional<M> findFirst(ModelQuery<E, ?, M> q);              // M14, R-SPR-15
    <K, M> Optional<M> findByKey(ModelQuery<E, K, M> q, K key);    // M14, R-SPR-15
    <K, M> Map<K, M> findAllByKeys(ModelQuery<E, K, M> q, Collection<? extends K> keys);   // M15, R-SPR-15
    <M, R> R stream(ModelQuery<E, ?, M> q, Limit limit, Function<Stream<M>, R> body);
    <M, S> long export(ModelQuery<E, ?, M> q, ExportOptions options, Function<List<M>, List<S>> t, Consumer<S> sink);
    long update(ModelUpdate<E, ?> u);                // Future (M6), transactional per R-SPR-10
    long delete(ModelDelete<E, ?> d);                // Future (M6), transactional per R-SPR-10
    long insert(ModelInsert<E, ?> i);                // M10, transactional per R-SPR-10
    <R> List<R> updateReturning(ModelUpdate<E, ?> u, ModelQuery<E, ?, R> returning);   // M20, per R-SPR-10
    <R> List<R> deleteReturning(ModelDelete<E, ?> d, ModelQuery<E, ?, R> returning);   // M20, per R-SPR-10
    <R> List<R> insertReturning(ModelInsert<E, ?> i, ModelQuery<E, ?, R> returning);   // M20, per R-SPR-10
    <K> List<K> insertReturningKeys(ValuesInsert<E, K, ?> i);   // M10, transactional per R-SPR-10
    <K> K persist(ModelPersist<E, K, ?> p);          // M10, transactional per R-SPR-10
    <R> R persist(ModelPersist<E, ?, ?> persist, ModelQuery<E, ?, R> returning);   // M11, transactional per R-SPR-10
}

interface OrderRepository extends JpaRepository<OrderEntity, Long>, ModelQueryRepository<OrderEntity> {}
```

**R-SPR-12** `ModelQueryRepository<E>` is a repository fragment, not a base interface: a repository extends it next to
`JpaRepository` or any other Spring Data interface, and keeps its own `repositoryBaseClass` (D-50). Its `E` is the
repository's domain type: a repository of `Book` declaring `ModelQueryRepository<Author>` fails startup with `MQ4007`. `Slice` and `Pageable`
in this file are Spring Data's types; `Limit` and `ExportOptions` are `core`'s.

**R-SPR-01** Every method delegates to `ModelQueryExecutor` and adds no semantics of its own (INV-8). A behaviour that
only works under Spring is a bug.

**R-SPR-02** `ModelQueryRepositoryFactoryBean` is set through
`@EnableJpaRepositories(repositoryFactoryBeanClass = …)`. The starter swaps it in for every repository registered
with exactly `JpaRepositoryFactoryBean`, Boot's own and any `@EnableJpaRepositories` that names no factory bean class,
and leaves a repository with a factory bean class of its own alone (D-50). It re-registers each swapped definition
rather than mutating it, so a repository type-checked before the swap is still built with it (D-83). A repository
extending `ModelQueryRepository` without the factory bean fails at startup, as any repository with an unimplemented
method does. For any other `JpaRepositoryFactoryBean` subclass, Spring Data Envers' or the application's, the starter
keeps the class and, when the repository extends `ModelQueryRepository`, re-registers the definition (as above) with
its `customImplementation` set to an inner `ModelQueryRepositoryFragmentFactoryBean` (`model-query-spring-data`,
INV-7), which builds the fragment as `ModelQueryRepositoryFactoryBean` does, from the definition's `entityManager`,
`transactionManager` and lazy-init settings, so `MQ4007` and the configuration hold alike; Spring Data appends it after
the repository's own fragments. A definition that already sets `customImplementation` fails with `MQ4008`. A subclass
of `ModelQueryRepositoryFactoryBean` is left alone, so the fragment is never added twice. A `repositoryBaseClass` and
the subclass's own overrides are untouched. Without the starter, a subclass extends `ModelQueryRepositoryFactoryBean`
(AC-SPR-15). `setCustomImplementation` is public and not deprecated in Spring Data 3.4 to 4.0; Spring Data 4.0's
`RepositoryFragmentsContributor` is the later route (D-113).

**R-SPR-03** `stream(...)` opens a read-only transaction when none is active, which PostgreSQL needs for cursor
streaming (`vendor/41` R-PRF-03), and joins an active one. The transaction ends when `stream` returns, and `body`
runs inside it. It comes from the transaction manager of the repository's own `@EnableJpaRepositories` (D-54).

**R-SPR-10** `update(...)`, `delete(...)` (`Future`, M6), `insert(...)`, `insertReturningKeys(...)` and `persist(...)`
(M10; `updateReturning`, `deleteReturning` and `insertReturning` M20, always in one transaction, since a returning write
refuses `commitEachChunk()` with `MQ1809`, `api/14` R-WRT-50; `persist(persist, returning)` M11) join the current
transaction or open one, like the modifying methods of `SimpleJpaRepository`, except for a
`commitEachChunk()` write, which opens none, because each chunk commits on its own (`api/14` R-WRT-19). Because that
depends on the argument, the methods are not annotated `@Transactional`; they use a `TransactionTemplate`
(`PROPAGATION_REQUIRED`) unless the write is `commitEachChunk()`. `insertReturningKeys` and both `persist` overloads always run in one,
since neither can commit per chunk (`api/14` R-WRT-33, R-WRT-39): called with no transaction on the repository, they
succeed where the executor's own methods fail with `MQ2501` (`api/14` R-WRT-18). The methods add no semantics to the
executor's (R-SPR-01). Change sets bind from request bodies with no extra configuration (`api/14` R-WRT-03).
`persist(persist, returning)` (M11, `api/14` R-WRT-48) runs in one transaction as `persist` does.

**R-SPR-11** The starter registers a `ChunkTransactions` that finds, for the `EntityManagerFactory` it is given, the
`JpaTransactionManager` bound to that factory (once per factory, then cached), and runs the chunk in a
`TransactionTemplate` with `REQUIRES_NEW` on it, on that factory's transactional `EntityManager`. So
`ChunkOptions.commitEachChunk()` works with no configuration and with several datasources (`api/14` R-WRT-19). No
matching transaction manager, or more than one, throws `MQ4004`. A user-defined `ChunkTransactions` bean replaces it. An application's own `ModelQueryConfig` does not receive it
implicitly; it injects the `ChunkTransactions` bean and passes it to `chunkTransactions(...)`.
This is the plain-JPA callback with a Spring default, not a Spring-only feature (R-SPR-01).

**R-SPR-18** *(D-223, D-225)* `model-query-spring-data` has an executor decorator SPI, both interfaces `@Incubating`:

```java
public interface ModelQueryExecutorDecorator {
    <E> ModelQueryExecutor<E> decorate(ModelQueryExecutor<E> executor, ExecutorContext<E> context);
}

public interface ExecutorContext<E> {
    Class<E> rootEntity();
    Class<?> repositoryInterface();              // @Incubating: tells two repositories of one root apart
    EntityManager entityManager();               // the shared, transaction-bound EntityManager
    EntityManagerFactory entityManagerFactory();
    ModelQueryConfig config();                   // after the ModelQueryConfigurer
}
```

The fragment, built by `ModelQueryRepositoryFactoryBean` or the starter's `ModelQueryRepositoryFragmentFactoryBean`
(R-SPR-02), wraps its executor in every `ModelQueryExecutorDecorator` bean of the context on the repository's first
call, once, through `ObjectProvider.orderedStream()`: in `@Order`/`Ordered` order, the first decorator wraps the
executor itself (innermost) and the last is the one the repository calls. A decorator extends `jpa`'s `@Incubating` `ForwardingModelQueryExecutor` and overrides the calls it wraps, or is a JDK proxy: a class implementing `ModelQueryExecutor` directly breaks, with `AbstractMethodError`, on a method a later release adds (`delivery/61`). With no decorator bean the repository calls
the executor as `ModelQueryExecutor.create` built it. Creating the fragment looks up no decorator bean, so a decorator
bean that needs a repository makes no creation cycle (D-133); an eager repository still creates its executor, and so
resolves its vendor, when it is created, and a `LAZY` or `DEFERRED` bootstrap creates neither the executor nor the
decorators before the first call (D-139). The context names the repository's domain type and interface, the `EntityManager` the
executor runs on, its factory, and the config after the `ModelQueryConfigurer` (R-SPR-13). A decorator that returns
`null` fails that first call with a `NullPointerException` naming its class and the root. A failed decoration (a
decorator returning `null` or throwing, or a decorator bean failing to be created) is kept: every later call of that
repository rethrows the same throwable and runs no decorator again, and concurrent first calls decorate once (a
`VirtualMachineError` is not kept, nor is the executor's own creation failing (D-139)). A decorator delegates every call
and rethrows the delegate's throwable unchanged, so Spring's exception translation and the application see what they see
without it; the fragment adds no wrapping or translation of its own. Only repository executors are decorated: an
executor the application creates with `ModelQueryExecutor.create` is the application's to wrap. The method is generic,
so a lambda cannot implement it (JLS 15.27.3) and the interface is not `@FunctionalInterface`; the signature keeps a
decorator from returning an executor of another root. Uses beyond recording (`api/16` R-INS-14) are metrics and tracing;
a recorder takes the application's caller as the call site unless a decorator ordered outside it delegates through a
helper of a third-party library, whose frame is then the site (`api/16` R-INS-14). A decorator sees the
executor's calls after `SpringPaging` has translated the `Pageable` (R-SPR-04), so no package-private Spring type
becomes public. There is no starter property, and the starter does not depend on `model-query-portability` (INV-7).

**R-SPR-19** *(D-317, D-322)* `@EngineFacing JoinContext#wrap(TableField<E, E> root,
BiFunction<Root<E>, CriteriaBuilder, Predicate> render)` resolves the outer root in the current context. On every
render it creates a fresh sub-query on the enclosing statement, with an inner root of the same entity type. It
returns `EXISTS` over the conjunction of `cb.equal(innerRoot, outerRoot)` and the predicate rendered on the inner
root. Entity equality covers every id part, including embedded and `@IdClass` ids. No Criteria node survives a render
(INV-9). The sub-query reads the root and every entity its join tree reaches (R-WRT-11). When a sibling term joins
a to-many, the wrapped term goes into the semi-join (R-EXE-16).
One operation may render the term several times. RFC 0037 observed four renders for a `COUNT` page and
eight for primary-key-first. These counts can change. A keyset export can render again on each page.
Build the same predicate on every render. Snapshot mutable inputs and the time before execution, and never
depend on the invocation count. Changing the predicate can skip or repeat rows across pages (R-FLT-32).

**R-SPR-20** *(D-319, D-322)* A wrapped term may appear in the `where` of a query, a `SubSelect`, a source
query body or a bulk update or delete. At render time `MQ1316` names the term and the reason in the following cases.

- The table does not resolve to the statement's own entity root. This includes a join, a path through a join,
  a different entity type, a projected source and a recursive CTE root.
- The root is correlated, including inside a path `exists` or a child correlation. The correlation callback of
  `exists(SubSelect, ...)` or `notExists(SubSelect, ...)` also refuses a wrapped term. The `SubSelect`'s own
  `where` still accepts one.
- There is no enclosing statement, as in `JoinContext.of(root, cb)` or an `ON CONFLICT` where.
- The term is in an `Expr.when` condition or an aggregate filter, where the root id may be ungrouped.

After rendering, a fetch anywhere on the inner root or its join tree is `MQ1317`. The walk also follows
`@Incubating TreatRenderer#treatedBranches(From)` from the render options. Its default is an empty list.
`model-query-hibernate` supplies treated branches and entity joins Hibernate omits from `From.getJoins()`, so
the walk checks fetches and records reads there too. Without it a fetch under `treat` goes unchecked, and
joins hidden from JPA escape both checks.
For update and delete filters the walk also checks `@Incubating TreatRenderer#hasTreats(From)`, which defaults
to `false`. The Hibernate renderer reports actual treats separately from hidden entity joins. A detected treat
is `MQ4016` before any statement, including in a `SubSelect` filter (R-WRT-11, D-326). Without
`model-query-hibernate` raw Criteria treats in wrapped filters go undetected.
The render-site checks apply on every render (R-SPR-19). A null predicate reaches the same `MQ1305` guard
as `Filters.add`.

**R-SPR-21** *(D-317, D-319, D-324)* `SpringFilters.spec` adapts a Spring Data `Specification` through
`Filters.isolated` (R-FLT-32), labelled `spring-specification:` plus the supplied label or `root.describe()`.
Both `spec` and `direct` follow the replay contract in R-SPR-19 and call `spec.toPredicate(root, null, cb)`.
Calling `query.distinct(...)` or
`query.subquery(...)` throws `NullPointerException` at the call site in the Specification. Build a sub-query
from `cb.createQuery()` instead. A null predicate is `MQ1305`. Use `Specification.not` inside the wrapped
term for SQL negation. Joins within a composed Specification retain their own join semantics.

**R-SPR-22** *(D-24, D-324)* `SpringFilters.direct` uses `Filters.add(label, ...)` on the resolved root itself.
It refuses a table that does not resolve to the statement's own entity root with `MQ1316`. It performs no
other isolation checks. The same predicate must be built on every call (R-SPR-19).
Use it for root-local predicates when the extra `EXISTS` hurts plan quality. As with
`Filters.add`, the caller bears the risk of duplicate rows, inflated totals and lost rows from another OR operand.

**R-SPR-23** *(D-320, D-321)* `SpringFilters.request` adapts the supplied `ConversionService` (in Boot,
`mvcConversionService`) and reserves `page`, `size` and `sort`. Apps that rename or prefix Spring's `Pageable`
parameters pass the resulting names to `reserving(...)` or receive `MQ1318` for unknown keys. *Amended by D-374:*
`request` does not raise `MQ1324`; `bind` does when the allow-list holds a filter named like a reserved key
(`api/12` R-FLT-30). *Amended by D-392:* clients send ISO text for `java.time` values; other text is read by the
service, so by the request's locale unless the application configures formats, and a configured format may refuse ISO
text.

## 2. `Pageable` and `Sort`

**R-SPR-04** A `Pageable` converts to a `PageSpec` and its `Sort` to a `SortSpec`, applied with
`ModelQuery.orderedBy` (`api/11` R-QRY-14), so the same sort is available without Spring (INV-8). A sorted `Sort`
replaces the definition's `orderBy`; an unsorted one keeps it, and the result's `getSort()` then reports unsorted
although the definition's own `orderBy` applies. `Pageable.unpaged()` is `MQ2001`.

**R-SPR-05** `Sort.Order.nullsFirst()`/`nullsLast()`/`nullsNative()` map to `NullPrecedence.FIRST`/`LAST`/`DEFAULT`
(`api/10` R-COL-12).

**R-SPR-06** A sort property that does not resolve to exactly one selected column, on every matching tier, throws
`MQ2301` naming the property, rather than being silently dropped (INV-5). So does `Sort.Order.ignoreCase()`, which the
engine can't honour, a sort on an ungrouped definition without a primary key, which has no tie-breaker, and a sorted
copy that fails the checks of `build()`, with that failure as the cause (`api/11` R-QRY-14, D-58).

**R-SPR-07** `findPage` returns a `ModelPage<M>`, a Spring Data `Slice` that adds `Long getTotalElements()` and
`Integer getTotalPages()`. Both are the exact values when `CountMode` counted (`COUNT`, `ONLY_COUNT`) and `null` under
`NO_COUNT`; a total is never fabricated from the current page. A caller passes the mode through and returns the
result as is. It is not a Spring Data `Page`, whose total is a primitive `long` and can't be unknown (D-51). Because
the totals are `null` under `NO_COUNT`, unboxing them throws, so a caller serializes a DTO of its own rather than the
page. A counted page's COUNT and content run as separate statements and are one snapshot only when the caller holds a
transaction.

**R-SPR-14** `findKeysetPage(q, KeysetSpec, Sort)` returns the executor's `KeysetSlice<M>` and adds no semantics of
its own (R-SPR-01). `Sort.unsorted()` keeps the definition's order, and a sorted `Sort` applies through
`orderedBy` (R-SPR-04); either way the order decides the cursor's fingerprint (`engine/21` R-PAG-19). Its name keeps
it apart from the `Pageable` `findPage`, so a mock matching `any()` is unambiguous. The query still needs `keyset()`,
or the call is `MQ2207` (`engine/21` R-PAG-16).

**R-SPR-15** `findOne(q)`, `findFirst(q)`, `findByKey(q, key)` and `findAllByKeys(q, keys)` return the executor's
`one(q)`, `first(q)`, `one(q, key)` and `byKeys(q, keys)` (`engine/20` R-EXE-12, R-EXE-13) and add no semantics of
their own (R-SPR-01). `findAllByKeys` returns the executor's unmodifiable map unchanged, in the keys'
first-occurrence order with a key of no row absent; an `MQ2003` or `MQ2005` it raises is the executor's
`ModelQueryExecutionException`, not translated into a Spring exception (D-126, INV-8). They are abstract and
`@Incubating` (`delivery/61` R-REL-07). `findOne(ModelQuery)` overloads Spring Data's `findOne(Example)` and
`findOne(Specification)`, which a repository may also extend: the erasures differ and `ModelQuery` is a final class,
so each call resolves to one method (a lambda still goes to `Specification`), and only a bare `null` is ambiguous.
Fragment methods are not derived queries, so `findFirst`, `findByKey` and `findAllByKeys` are not parsed as query
names. *(D-207, D-210)* A query with key groups (`api/15` R-FCH-18, `engine/20` R-EXE-18) passes through `findByKey`
and `findAllByKeys` unchanged, one round per group; every other repository read of it (`findOne`, `findFirst`,
`findAll`, `count`, `findPage`, `findKeysetPage`, `stream`, `export` and the four returning writes) is the executor's
`MQ2215` before any statement, not translated. `findPage` and `findKeysetPage` apply the `Sort` to the query first, so
a sort property that resolves to no column is `MQ2301` before `MQ2215`; both run no statement.

**R-SPR-16** *(D-127)* The reads that take a row lock take the query's lock (`api/11` R-QRY-17, `engine/20` R-EXE-14),
and add no lock semantics of their own (R-SPR-01). `findAll(q, Limit)`, `findOne(q)`, `findFirst(q)`,
`findByKey(q, key)` and `findAllByKeys(q, keys)` lock as the executor's `list`, `one`, `first`, `one(q, key)` and
`byKeys` do, including over a query with key groups, whose rounds lock in the key-order runs of `engine/20` R-EXE-14
(D-210). `findPage` and `findKeysetPage` throw the executor's `MQ2211`: paging refuses every lock, and the
`Pageable`/`Sort` → `orderedBy` conversion keeps it, so the refusal is before any statement. A locked read with no
ambient transaction is the executor's `MQ2102`, because the repository opens none for it (unlike `stream`, R-SPR-03);
a lock the provider cannot render is the executor's `MQ4010`. Under an ambient `@Transactional(readOnly = true)` the
transaction check passes, then PostgreSQL and MySQL reject the locking `SELECT` with a provider exception while H2
takes the lock (a vendor difference, verified in the TCK on PostgreSQL 17 and MySQL 8.4, both Hibernate lines). Library and provider exceptions pass through unchanged
(D-50).

**R-SPR-17** *(D-133)* `modelquery.target-vendors` is read into `ModelQueryConfig.targetVendors(String...)` (`vendor/40`
R-VND-19). The starter registers a static `BeanPostProcessor` whose `postProcessAfterInitialization` checks each
`EntityManagerFactory` bean against the property's list only, parsed as `ModelQueryConfig.targetVendors(String...)`
does, with `modelquery.vendor` applied when set so an explicit vendor is what is compared and `MQ4012` reports it as set (an empty list is `MQ4003`, an unknown name `MQ4001`). It is enabled by the property alone: a
`ModelQueryConfigurer` or an application `ModelQueryConfig` bean does not enable it, and it never resolves the
`ModelQueryConfig` bean or calls a configurer, so it looks up no bean and cannot meet a creation cycle (decided
2026-10-14, D-133). Target vendors declared in code, by a configurer or a config bean, are enforced only by
`ModelQueryExecutor.create` (R-VND-19) when a repository is created. With the property and a configurer, the property's
list is what the startup check enforces and the configurer still receives the property-built config: a configurer can
narrow the list, which `ModelQueryExecutor.create` catches, but cannot widen it past the startup check. When a factory
fails, the processor creates and checks every other eager factory before throwing, so one `MQ4012` names every failing
factory by its bean name, each with R-VND-19's detail; one whose creation fails for another reason is left out, its
exception suppressed on the `MQ4012`. A lazy or non-singleton factory is skipped: `ModelQueryExecutor.create` checks it
on first use. A repository created over the factory before then still checks it on its own creation, so its executor's
`MQ4012` can fail startup first. Beans created before the factory, such as a migration run on the `DataSource`, still
run before the check. An application `ModelQueryConfig` bean with the property set is `MQ4006` (R-SPR-13), and it is
reported before any `MQ4012`: the processor looks for the bean definition without creating the bean. A factory whose
factory bean has a bootstrap executor (`spring.data.jpa.repositories.bootstrap-mode` `deferred` or `lazy`) is a proxy
over a background build, so checking it would wait for that build; the processor only records it, and a
`SmartInitializingSingleton` checks every recorded factory after the singletons are instantiated, with one `MQ4012`
naming every failing recorded factory; an eager factory's `MQ4012` ends startup first, without them (D-139).

**R-SPR-24** *(D-383, D-401)* Where `jakarta.validation.Validator` is on the class path, a static `BeanPostProcessor`
gives each `ValidChangesValidator` that Spring creates in the context that context's `Validator`, so field constraints
use the application's constraint validators and messages. The bean is looked up on the first validation, so registering
creates nothing early, and nothing is kept process-wide: two contexts stay apart. No lock of the starter's own is held
during the lookup. The context's own beans decide first: a parent's count only when the context has none, and the same
holds at each level above. With no `Validator` bean anywhere the default factory is used; with several and no primary at
the deciding level it is used too, never a parent's, and one warning names them.
A `Validator` bean that does not create its constraint validators through Spring, such as a plain
`Validation.buildDefaultValidatorFactory()`, is not reached. Without Bean Validation the application starts as before.

## 3. Properties

| Property | Default | Meaning |
|---|---|---|
| `modelquery.vendor` | auto | Override detection (`vendor/40` R-VND-04); R-SPR-13 with several factories |
| `modelquery.target-vendors` | undeclared | Vendors every eager factory must be on, checked at startup from this property only (R-SPR-17, `vendor/40` R-VND-19) |
| `modelquery.export.page-size` | 1000 | Default export page size |
| `modelquery.primary-key-first.batch-size` | the whole page | Step-2 batch size, clamped per vendor (`engine/21` R-PAG-07) |
| `modelquery.stream.fetch-size` | 500 | Ignored by MySQL in row-by-row mode |
| `modelquery.mysql.streaming-mode` | `row-by-row` | or `cursor-fetch` (`vendor/41` R-PRF-07) |
| `modelquery.query-timeout` | none | Default per-query timeout |
| `modelquery.entity-joins.trusted-key-audit` | `none` | `first-use` enables the trusted-key audit via `ModelQueryConfig#trustedKeyAudit` (R-SRC-28, incubating). |
| `modelquery.keyset.null-keys` | `fail` | `fail` or `honour-null-precedence` (`engine/21` R-PAG-05) |
| `modelquery.bulk-write.persistence-context` | `clear` | `clear` or `keep` after a bulk write (`api/14` R-WRT-15) |
| `modelquery.bulk-write.chunk-size` | 1000 | default size for `chunked(...)`, clamped per vendor (`api/14` R-WRT-17) |
| `modelquery.bulk-write.conflict-update-where-on-assigned-columns` | false | allow a conflict update's `where` to read two or more assigned columns where the vendor reads the stored row (`api/14` R-WRT-34) |

**R-SPR-08** Every property has a plain-JPA equivalent on `ModelQueryConfig`; the starter only reads properties into it
(INV-8).

**R-SPR-09** A property that would weaken a correctness rule — currently only `keyset.null-keys` — is documented as a
migration aid with the failure it re-enables, and logged at `WARN` once on startup when set.

**R-SPR-13** One `ModelQueryConfig` bean serves every `EntityManagerFactory`; each repository's executor uses the
`EntityManager` of its own factory, so a profile is still resolved per factory (`vendor/40` R-VND-02). A
`ModelQueryConfigurer` bean may return a different config for a given factory. `modelquery.vendor` set in a context
with more than one `EntityManagerFactory` and no `ModelQueryConfigurer` fails startup with `MQ4005`: it would force
one vendor on every database (D-54). A `ModelQueryConfig` bean of the application's own replaces the starter's, so
startup fails with `MQ4006`, naming what it drops, when a `VendorProfile` or `ChunkTransactions` bean is not the one it
holds, or a `modelquery.*` property is set. The starter's own `ChunkTransactions` is not counted: such a config's
`commitEachChunk()` writes throw `MQ4004` (D-74). A `ModelQueryConfigurer` adjusts the starter's config instead. From
M11 the starter hands every `WriteAssignment` bean to its config, as it does `VendorProfile` beans (`api/14`
R-WRT-49), and an application's own `ModelQueryConfig` bean that does not hold every `WriteAssignment` bean fails
startup with `MQ4006`, as one dropping a `VendorProfile` bean does. The configurer is not checked: its
`writeAssignments(...)` or `vendorProfiles(...)` replaces the shared config's list rather than appending to it, so a
configurer that sets either keeps the shared entries only by passing them along.

## 4. Acceptance criteria

| ID | Criterion |
|---|---|
| AC-SPR-01 | Each repository method produces the same SQL and results as the plain-JPA executor (R-SPR-01). |
| AC-SPR-02 | A Boot application with three datasources (H2, PostgreSQL, MySQL) resolves one profile per factory (R-SPR-02, `vendor/40` AC-VND-03). |
| AC-SPR-03 | `stream` without an ambient transaction succeeds on PostgreSQL through the repository (R-SPR-03). |
| AC-SPR-04 | `Sort` by a selected column's property path (`customer.name`) and by its attribute path both work (D-55); `nullsFirst`/`nullsLast`/`nullsNative` map correctly (R-SPR-04, R-SPR-05). |
| AC-SPR-05 | An unresolvable or ambiguous sort property, one naming different columns on two tiers, `ignoreCase`, and a sort on an ungrouped query without a primary key throw `MQ2301` naming the property or the reason (R-SPR-06). |
| AC-SPR-06 | Under `NO_COUNT` the result's `getTotalElements()` and `getTotalPages()` are `null` and `hasNext()` is right; under `COUNT` they are exact (R-SPR-07). |
| AC-SPR-07 | Every property in §3 is settable on `ModelQueryConfig` without Spring. The trusted-key audit binds `first-use` and defaults to `none` (R-SPR-08, R-SRC-28). |
| AC-SPR-08 | `modelquery.keyset.null-keys=honour-null-precedence` logs one startup warning (R-SPR-09). |
| AC-SPR-10 | `modelquery.vendor` with two factories and no `ModelQueryConfigurer` fails startup with `MQ4005` (R-SPR-13). |
| AC-SPR-11 | A `ModelQueryConfig` bean of the application with a `modelquery.*` property set, or without a `VendorProfile` bean among its profiles or a `WriteAssignment` bean among its assignments, fails startup with `MQ4006`; one holding every profile and assignment bean starts (R-SPR-13). |
| AC-SPR-13 | A post-processor that type-checks the repositories before the swap leaves them built with `ModelQueryRepositoryFactoryBean`: the context starts and `findPage` works; a `RootBeanDefinition` keeps its `targetType`, now over `ModelQueryRepositoryFactoryBean` with the old generics (R-SPR-02, D-83). |
| AC-SPR-12 | A repository declaring `ModelQueryRepository` of an entity other than its domain type fails startup with `MQ4007` (R-SPR-12). |
| AC-SPR-09 | (`Future`, M6) `update`/`delete`, `insert`, `insertReturningKeys` and `persist` (M10), `updateReturning`, `deleteReturning` and `insertReturning` (M20) and `persist(persist, returning)` (M11), without an ambient transaction succeed through the repository, the inserted rows committed; `commitEachChunk` commits each chunk separately on the primary and on a secondary datasource of the multi-datasource sample, and a failed third chunk leaves the first two committed (R-SPR-10, R-SPR-11). `findOne`, `findFirst` and `findByKey` (M14) and `findAllByKeys` (M15) without an ambient transaction return the executor's row, empty or map through the repository, and `findOne` over two rows throws the executor's `MQ2003` (R-SPR-15). |
| AC-SPR-14 | `findKeysetPage(q, KeysetSpec, Sort)` returns the same rows as the executor; a sorted `Sort` changes the fingerprint (R-SPR-14). |
| AC-SPR-15 | A context whose `@EnableJpaRepositories` names a factory bean class extending `ModelQueryRepositoryFactoryBean` and a `repositoryBaseClass`: the context starts, both repositories are built with that factory bean, the base class's own method works on both, `findPage` and `findAll` work on the repository extending `ModelQueryRepository`, and the other stays a plain repository without the fragment (R-SPR-02, R-SPR-12, D-50, D-83). |
| AC-SPR-16 | A context naming a `JpaRepositoryFactoryBean` subclass that does not extend `ModelQueryRepositoryFactoryBean`, plus a `repositoryBaseClass`: it starts; both repositories are built by that class (its override is observed); the base class's method works on both; `findPage` and `findAll` work on the `ModelQueryRepository` one; the other has no fragment; a repository type-checked before the post-processor still gets the fragment (R-SPR-02, D-83, D-113). |
| AC-SPR-17 | AC-SPR-15's subclass keeps an unchanged definition and its composition holds exactly one `ModelQueryRepository` implementation; a subclass definition already setting `customImplementation` fails with `MQ4008`; `MQ4007` holds on the new route (R-SPR-02, R-SPR-12, D-113). |
| AC-SPR-18 | A repository extending `JpaRepository`, `JpaSpecificationExecutor`, `QueryByExampleExecutor` and `ModelQueryRepository` starts, `findFirst` and `findByKey` not parsed as derived queries, and routes `findOne(Example)`, `findOne(Specification)` and `findOne(ModelQuery)` each to its own implementation (R-SPR-15). |
| AC-SPR-19 | Through a Spring Data repository, `findAllByKeys` returns the same map as the executor's `byKeys` (key order, missing keys absent), and an `MQ2003`/`MQ2005` failure surfaces as the `ModelQueryException` unchanged (R-SPR-15, D-126). Over a query with key groups, `findAllByKeys` and `findByKey` return what the ungrouped query does, one statement per group; every other repository read of it is `MQ2215` with no statement (the reads' `MQ2215` is AC-EXE-26, tested through the repository), and `findPage` and `findKeysetPage` with an unresolvable sort property are `MQ2301` first (D-207, D-210). |
| AC-SPR-20 | In a read-write transaction, each locked repository read (`findAll(q, Limit)`, `findOne`, `findFirst`, `findByKey`, `findAllByKeys`) renders the same SQL as the executor (lock clause included) and returns its rows; `findPage` and `findKeysetPage` on a locked query throw `MQ2211` before any statement; a locked `findOne` with no transaction throws `MQ2102`; a locked `findAllByKeys` and `findByKey` over a query with key groups return the ungrouped rows (R-SPR-16, D-210). |
| AC-SPR-21 | With `modelquery.target-vendors=postgresql`, two eager factories on H2 fail startup with one `MQ4012` naming both beans before any repository is checked; a `ModelQueryConfigurer` declaring the list fails at the repository's `ModelQueryExecutor.create` with `MQ4012`, and is not called by the startup check; with no repository over a factory, a configurer's list does not fail startup; a list holding H2 starts and the repositories work; a lazy factory is skipped and `ModelQueryExecutor.create` over it is `MQ4012`; an unknown name is `MQ4001` and an empty value `MQ4003`; an application `ModelQueryConfig` bean with the property set is `MQ4006`; with an application `ChunkTransactions` bean on the factory's `PlatformTransactionManager`, a list holding H2 starts and a failing list fails startup with `MQ4012`; a second factory created early by a bean and failing is named in the same `MQ4012`; with `spring.data.jpa.repositories.bootstrap-mode=deferred` the wrong-vendor factory is checked after the singletons are instantiated, startup does not wait for its background build before then, and the failure is `MQ4012`; an application `ModelQueryConfig` bean with a wrong-vendor factory is `MQ4006`, not `MQ4012`; these contexts hold no repository, which would check the factory on its own creation (R-SPR-17). |
| AC-SPR-22 | Two `ModelQueryExecutorDecorator` beans declared against their `@Order` wrap the executor of each of two repositories of different roots on its first call, the first in order innermost over the executor `ModelQueryExecutor.create` builds, and each repository call passes the last first; each decorator is given the repository's root, the shared `EntityManager` bound to the repository's transaction, its factory and the config the `ModelQueryConfigurer` returned; a fragment the starter adds to a plain `JpaRepositoryFactoryBean` subclass is decorated alike. A decorator that rethrows leaves the application the exception, as Spring translated it, that it gets with no decorator. An eager repository creates no `@Lazy` decorator bean at startup and decorates on its first call, once per repository, and off the target vendors still fails startup with `MQ4012`; a decorator bean that needs a repository makes no creation cycle; under a `LAZY` or `DEFERRED` bootstrap neither the executor nor a decorator is created before the first call, and off the target vendors that call is `MQ4012`; a decorator returning `null` fails the first call with a `NullPointerException` naming its class and the root; with a decorator returning `null`, one throwing, or a decorator bean failing to be created, eight concurrent first calls and a later one all fail with the same throwable and each decorator, and the failing bean's creation, runs once (R-SPR-18, D-223). |
| AC-SPR-23 | A wrapped Specification over a plural join returns the same ids and total as the JPQL `EXISTS` reference on list, COUNT page, primary-key-first page, keyset both directions, count, grouped, export and stream (S4_PLURAL, S4_HAVING). |
| AC-SPR-24 | IMPLICIT, TREATED and REPLAY Specifications return each id once and the reference total; ENTITY (a JPA 3.2 entity join) on the Hibernate 7.4 line. |
| AC-SPR-25 | A Specification navigating a nullable to-one inside one `Filters.or` operand keeps the other operand's rows (OR_PATH, OR_JOIN). |
| AC-SPR-26 | `Filters.not` over a wrapped term keeps UNKNOWN rows; `Specification.not` inside it drops them. |
| AC-SPR-27 | A simple, embedded and `@IdClass` id correlate on every id part (S4_IDCLASS, S4_EMBEDDED decoys). |
| AC-SPR-28 | `MQ1316` on a join field (at definition), a projected source, a term inside `Filters.exists`, a statement-less context, an `ON CONFLICT` where, a `CASE` condition and an aggregate filter; `MQ1317` on a fetch, and on a fetch under `treat` with `model-query-hibernate`; `MQ1305` on a null result. |
| AC-SPR-29 | `direct` renders on the root without a sub-query (SQL snapshot) and refuses a join with `MQ1316`. |
| AC-SPR-30 | On MySQL, a bulk update and a bulk delete with a wrapped term run key-first and change exactly the rows `list` returns (R-WRT-11, mirroring AC-FLT-16). |
| AC-SPR-31 | A wrapped term in a `SubSelect`'s and a source query's `where` filters that statement's own root. |
| AC-SPR-32 | `SpringFilters.request` binds with the `ConversionService`, including a registered converter for a JPA-converted column's Java type, and ignores `page`, `size`, `sort` next to a resolved `Pageable`. |
| AC-SPR-33 | ISO text for each `java.time` type `standard()` reads binds alike under every available locale with Spring's formatting conversion service (R-SPR-23). |
| AC-SPR-34 | A change set validated by the context's `Validator` runs a constraint validator with an injected bean and the context's interpolator; two open contexts with different validators stay apart, validated interleaved; a parent's validator counts, but not where the context has several of its own; the first lookup doesn't deadlock with a thread holding Spring's singleton lock; the validator bean is not created at startup; with none the default factory is used silently, with two and no primary it is used and one warning names them; without `jakarta.validation` on the class path the context starts (R-SPR-24). Tested by `ValidChangesStarterTest`. |
