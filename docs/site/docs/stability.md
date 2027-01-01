# API stability

model-query is at 0.21.0. Until 1.0.0 the public API may change in any minor release, and the commit that does it is
marked breaking. From 1.0.0 the project follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## Today: everything is `@Incubating`

In 0.x every public top-level type is marked `@Incubating`, the annotations, `@EngineFacing`, the processor class and
the `jpa.vendor` types included; only `@Incubating` itself is not. The API is complete and tested, but it may still
change.
`japicmp` is configured in the build, but it is skipped until a 1.0.0 baseline exists. The API review for 1.0 already
changed some signatures in 0.2.0; see "Upgrading from 0.1" in the
[changelog](https://github.com/rey5137/model-query/blob/main/CHANGELOG.md).

## Planned to freeze at 1.0

At 1.0 the following is planned to freeze, so that it changes incompatibly only in a new major release and `japicmp`
fails the build on such a change:

- every annotation except `@UpdateModel`, `@InsertModel` and `QueryModel.generateChanges`;
- every public type of `model-query-core` except the bulk-write and insert types and `NullPrecedenceRenderer`;
- in `model-query-jpa`, `ModelQueryExecutor`, `ModelQueryConfig`, `KeysetNullKeys`, `MysqlStreamingMode` and
  `DatabaseVendor`, apart from their bulk-write and insert members;
- the Spring modules, including the starter's property keys, apart from `ModelQueryRepository.update`, `delete`,
  `insert`, `insertReturningKeys` and `persist`, `ModelQueryExecutorDecorator` and `ExecutorContext`, and the
  `modelquery.bulk-write.*` properties;
- `OrderedColumnConverter` and the two built-in timestamp converters, because generated code links them;
- the shape of the generated code, except `changes()`, `update(...)`, `delete()`, `insert(...)`, `insertFrom(...)`
  and `persist(...)`.

`Filters` and `Having` are already `sealed`, so a new operator can be added without breaking implementers.

## Still incubating after 1.0

These stay `@Incubating` at 1.0, and freeze in a later 1.x minor once one minor ships with no change to them:

- the bulk-write types in `core`: `ModelUpdate`, `ModelDelete`, `Changes`, `Assignment`, `ChunkOptions`,
  `ChunkedWriteException` and `PersistenceContextMode`, and the bulk-write members of the types above;
- `@UpdateModel`, `@InsertModel`, `QueryModel.generateChanges` and the generated `changes()`, `update(...)`, `delete()`,
  `insert(...)`, `insertFrom(...)` and `persist(...)`;
- the vendor SPI in `jpa.spi`: `VendorProfile`, `ProviderSupport` and `ChunkTransactions`;
- `HibernateProviderSupport`, `NullPrecedenceRenderer`, and the bean-validation constraint `ValidChanges` with its
  `ValidChangesValidator`.

Bulk writes are described in [Bulk writes](bulk-writes.md).

The insert types are new in 0.3.0 and `@Incubating` (D-116), and join the bulk-write types in that list. The freeze
review moves to the milestone after 0.4.0, which waits for the adopter to run 0.4.0 in production (D-111, D-118). The
incubating insert types are:

- in `core`: `ModelInsert`, `ValuesInsert`, `ModelPersist`, `InsertColumns` and `ConflictUpdate`;
- the `@InsertModel` annotation, and the generated `insert`, `insertFrom` and `persist` builders;
- in `model-query-jpa`: the executor's `insert`, `insertReturningKeys` and `persist` methods, the
  `conflictUpdateWhereOnAssignedColumns` option of `ModelQueryConfig`, and in `jpa.spi` `InsertSupport`,
  `InsertTarget`, `IdGeneration` and `ConflictClause`, with `VendorProfile.maxValuesRows()` and
  `conflictTargetHonoured()`;
- in the Spring modules: `ModelQueryRepository.insert`, `insertReturningKeys` and `persist`.

Inserts are described in [Inserts](inserts.md).

The entity-write types are new in 0.4.0 and `@Incubating` (D-118), and join the bulk-write types in that list. They are:

- in `core`: `throughEntities()` on the options stage and each resumable stage of `ModelUpdate` and `ModelDelete`;
- in `model-query-jpa`: `ModelQueryExecutor.persist(persist, returning)`, `WriteAssignment`, `WriteKind` and
  `ModelQueryConfig.writeAssignments`;
- in the Spring modules: `ModelQueryRepository.persist(persist, returning)`, and the starter's hand-over of every
  `WriteAssignment` bean to the config.

`ModelUpdate.entityMode`, `buildEntityLoad`, `assignedAttributes` and `assignedValues`, `ModelDelete.entityMode` and
`buildEntityLoad`, `ModelQuery.checkReturning` and `mapReturning`, and `ModelInsert.conflictUpdateAdds` are
`@EngineFacing`, so not API. Entity writes are described in
[Bulk writes](bulk-writes.md#entity-mode).

The selected-field members are new in 0.5.0 and `@Incubating` (D-120), and join the list above. They are the
`@Selected` annotation, `SelectSet.contains` and `SelectSet.selectedIn`; `SelectSet`'s set-semantics `equals`, `hashCode`
and `toString` are not marked and freeze with `SelectSet`. The freeze review moves to the milestone after 0.5.0. See
[Selected fields](models.md#selected-fields).

The field-index members are new in 0.6.0 and `@Incubating` (D-121), and join the list above. They are `FieldIndex`, its
`Builder` and `Resolution`, `AggregateField.named`, and the generated `fields()` method of every query model. See
[Client-chosen fields](recipes.md#client-chosen-fields).

The single-row and insert-from-query-model members are new in 0.7.0 and `@Incubating` (D-123), and join the list above.
They are `ModelQueryExecutor.one`, `first` and `one(q, key)`, `@QueryModel.generateInserts` with the generated
`INSERT_COLUMNS`, `insert`, `insertFrom` and `persist` it adds to a query model, and `ModelQueryRepository.findOne`,
`findFirst` and `findByKey`. The executor methods are abstract, not defaults, so a class that implements
`ModelQueryExecutor` itself must add them. See
[One model for reading and creating](models.md#one-model-for-reading-and-creating) and
[Reading one row](queries.md#reading-one-row).

The insert-column and multi-key members are new in 0.8.0 and `@Incubating` (D-125, D-126), and join the list above.
They are the `@ExcludeFromInserts` annotation and the `generateInserts` rules that leave out a non-writable
`@Generated` column, `ModelQueryExecutor.byKeys` and `ModelQueryRepository.findAllByKeys`. `byKeys` is abstract, not a
default, so a class that implements `ModelQueryExecutor` itself must add it. `PrimaryKey.attributeKey` is
`@EngineFacing`, so it is not API. See
[One model for reading and creating](models.md#one-model-for-reading-and-creating) and
[Reading many keys](reading-keys.md).

The row-lock members are new in 0.9.0 and `@Incubating` (D-127), and join the list above. They are `RowLock` and its
`Wait`, `ModelQuery.Builder#lock`, `ModelQuery#lock()` and `ModelQuery#withLock`; `ProviderSupport#locks()` returns an
`Optional<LockSupport>`, and both are in `jpa.spi`, `@Incubating` and not `@EngineFacing`, so a provider implements
them as an extension point. See [Row locks](row-locks.md).

The literal-filter and bound-argument members are new in 0.9.0 and `@Incubating` (D-128), and join the list above.
They are the fixed-arity `Filters#in` and `#notIn` field forms, `Condition#operands()` with `Condition.Kind#IN_FIELDS` and `#NOT_IN_FIELDS`, the two- and three-operand
`FilterMatchers#in` and `#notIn` overloads of `model-query-test`, `Expr.constant(ColumnField, Object)` and
`Expr.value(Object)`, and `ConstantRenderer`, the capability `ProviderSupport#constants(EntityManagerFactory)` returns
in `jpa.spi`; `ConstantRenderer` sits in `core`, is not `@EngineFacing`, and a provider implements it as an extension
point. The public `ModelUpdate.Rendered` and `ModelDelete.Rendered` records, `EntityLoad` (what `buildEntityLoad` returns)
and `JoinContext#statementParameters()` are
`@EngineFacing`, so not API. See [Literal filters](filters.md#literal-filters).

The returning-write and conflict-extension members are new in 0.9.0 and `@Incubating` (D-129), and join the list above.
They are the three returning writes, `updateReturning`, `deleteReturning` and `insertReturning`, on `ModelQueryExecutor`
and on `ModelQueryRepository`; `ConflictUpdate#setExpression` with `ConflictExpression` and `Assignment.Conflict`; the
`KeyedConflict` stage with its arbiter `where`, and `ValuesInsert#onConstraint`; `Expr.nextval` with the
`SequenceRenderer` capability `ProviderSupport#sequences(EntityManagerFactory)` returns; `ReturningSupport`,
`ReturningShape` and `WriteStatement` in `jpa.spi` with `ProviderSupport#returning()` and
`VendorProfile#returning(WriteStatement)`; and the `VendorProfile` facts `conflictOnConstraint()`,
`conflictArbiterPredicate()` and `sequences()`. The `jpa.spi` capabilities are extension points of a provider and a
vendor profile, not `@EngineFacing`. See [Returning the changed rows](bulk-writes.md#returning-the-changed-rows),
[Conflict clauses](inserts.md#conflict-clauses) and [Sequence values](filters.md#sequence-values).

The write-expression members are new in 0.9.0 and `@Incubating` (D-130), and join the list above: the
`setExpression(column, ExpressionField)` overloads on `ModelUpdate.Builder`, `ConflictUpdate`,
`ConflictUpdate.Assigned`, `ValuesInsert.Rows` and `ModelInsert.Mapping`, the `Assignment.Computed` permit, and
`InsertSupport`'s six-argument `insertValues` in `jpa.spi`, a default that refuses a computed value with `MQ1613`
where a provider does not override it. The new permit means an exhaustive `switch` over `Assignment` needs another
case. `ModelUpdate#checkSequences`, `ModelInsert#checkSequences` and `ModelInsert#computedValues` are `@EngineFacing`.
See [Sequence values](inserts.md#sequence-values).

The `modelquery.jspecify` processor option and the JSpecify annotations it puts on generated code are new in 0.9.0
and incubating (D-135): the option name, the set of annotations and where they go may change in a minor release. The `modelquery.aggregating` processor option is new in 0.9.0 and incubating too (D-140). See
[Processor options](models.md#processor-options).

`ProviderSupport.foreignKeyColumn`, the `ForeignKeyColumn` enum in `com.rey.modelquery.jpa.spi` and core's
`ForeignKeyLookup` are new in 0.9.0 and incubating (D-136): the answers `LOCAL_COLUMN`, `TARGET_JOINED`,
`PARENT_COLUMN`, `JOINS` and `UNKNOWN` may change in a minor release. A provider module that does not override the
method answers `UNKNOWN`. An unanswered id path in an assignment or insert-select copy does not by
itself prevent the write. A filter reading a to-one by id still needs a local column (`MQ1004`).
`ProviderSupport.foreignKeyMapping` and `ForeignKeyLookup.mapping` are also incubating (D-434).
Both return an empty `Optional<ForeignKeyMapping>` by default. A missing mapping alone allows
a direct value. `ProviderSupport.foreignKeyDestination`, `ForeignKeyLookup.destination` and the
nested `WriteUse` and `Destination` enums are incubating (D-439). Both methods default to `UNKNOWN`.
Providers can report a different destination for an insert target and a conflict assignment.
With no answer, verify the stored columns because a path can overwrite the root's id.
`ProviderSupport.foreignKeyAssignment`, `ForeignKeyLookup.assignment` and the nested `KeyAssignment` enum are
incubating (D-440). They say what the provider writes when one expression or value assigns a whole key. Both methods
default to `UNKNOWN`. Where the mapping reports several columns, only `WHOLE` can allow
[a bulk copy of the association](bulk-writes.md#when-a-parent-key-cannot-be-copied).
`ProviderSupport.writeTraits`, `WriteTrait` and `WriteTrait.Kind` are incubating (D-435, D-440). It takes the written
attributes and a conflict update's assignments apart. New kinds may be added
in a minor release. The default empty optional means the provider gives no answer.
The write checks still apply any facts the module reports. A missing entry for one trait leaves
the other checks in force.

The portability module is new in 0.9.0 and incubating (D-133, D-139): `model-query-portability` with `Target` (`Target.of`)
and `PortabilityCheck` and the kinds of result it reports, and `ProviderSupport#offlineProperties(DatabaseVendor)` in
`jpa.spi`. The target-vendor members are incubating too: `ModelQueryConfig.targetVendors(...)`, `targetVendors()` and
`checkTargets(EntityManagerFactory)`, and `ProviderSupport.factoryName(EntityManagerFactory)`. See
[Portability](portability.md).

The source-model members are new in 0.10.0 and incubating (D-143, D-144, D-145, D-147), and join the list above: the
`@SourceModel`, `@Window`, `@Discriminator` and `@Depth` annotations with `WindowFunction` and `WindowFrame`, core's
`SourceQuery` with its `Builder` (including `tree(...)`), `WindowField` and the `RecursiveStep`, `StepBuilder`
and `RecursiveKeys` a recursive step is written with, plus the `TableField.source`, `ColumnField.over`,
`ModelQuery#source()` and three-argument `ModelQuery.builder` members and the generated `source()`,
`query(SourceQuery<S>)` and `WindowField` constants. `SourceFeature` in `jpa.spi` is an extension point for providers
and vendor profiles, alongside `ProviderSupport#sources()`, `VendorProfile#sources(SourceFeature)`
and `VendorProfile#maxRecursionDepth()`. `SetOperation`, `WindowSpec`, `SourceRenderer`, `RecursiveCte`, `RecursiveSpec`
and `RecursiveTerm` are `@EngineFacing`, so not API. `RecursiveSpec.tree` and `RecursiveCte.duplicateKey` (D-147)
are `@Incubating`; `RecursiveCte` is a record a provider constructs, and a tree needs its `duplicateKey`.
`SourceFeature.RECURSIVE_COMPOSITE_KEY` (D-149) is also `@Incubating`. See [Source models](source-models.md).

The report-SQL and entity-join members are new in 0.11.0 and `@Incubating` (D-185 to D-196), and join the list above:
`SourceJoin` with `ModelQuery.Builder#joinSource`, `EntityJoin` with `joinEntity`, `ModelQuery.Builder#joinFilter`,
the `@JoinSource`, `@JoinSources`, `@SourceColumn`, `@JoinEntity` and `@JoinEntities` annotations, `FilterDefinition`
with `AggregateField#filter`, `Agg.firstBy`, `Agg.avgExact`, `Agg.round` and `Expr.round`, and the `notDistinctFrom`,
`distinctFrom`, `notDistinctFromColumn` and `distinctFromColumn` filters. `SourceRenderer#join`, `EntityJoinRenderer`,
`AggregateRenderer`, `AggregateFeature`, `AggregateGate`, `NullSafeEqualityRenderer`, `RowCounts` and
`JoinContext#readsThroughOuterJoin` are `@EngineFacing`, so not API.

The column-anchored entity-join and request-bound value members are new in 0.11.0 and `@Incubating` (D-197 to D-202),
and join the list above: `QueryParam`, `Expr.param`, `bind` on `ModelQuery.Builder` and `SourceQuery.Builder`,
`EntityJoin#when`, the widened `EntityJoin.on(column, idAttribute)`, `@JoinEntity.When` and `@JoinEntity.On#column`,
and `@Aggregate#entityJoin`. `ModelQuery#definitionKey()` is `@Incubating` and `@EngineFacing`: for executors, not
applications. See
[Joining an entity](source-models.md#joining-an-entity),
[request-bound values](subqueries-expressions.md#request-bound-values) and
[aggregating a joined entity](grouped-queries.md#aggregating-a-joined-entity).

The key-group members are new in 0.12.0 and `@Incubating` (D-204 to D-212), and join the list above: `KeyGroups`
with `by`, `byComposite`, `bind`, `groupWhen`, `verifyMissing` and `assumeInRange`, `GroupingRule`,
`ChildQuery#keyGroups` and `ModelQuery.Builder#keyGroups`. `ModelQuery#buildQuery(cb, phase, options, perRound)` is
now public and `@EngineFacing`, so not API. See
[child loads over partitioned tables](fetch-plans.md) and [key groups on a partitioned table](reading-keys.md).

The nested-join members are new in 0.13.0 and `@Incubating` (D-213 to D-220), and join the list above:
`@Join#entityJoin`, `JoinScope` with `of`, `entity` and `source`, `Row.scoped(JoinScope)`, `EntityJoin#within` and
`SourceJoin#within`, and `TableField#presentBy` on a joined-entity root. See
[entity-join chains](source-models.md#joining-an-entity) and
[nested models with their own joins](models.md#nested-models-with-their-own-joins).

The recorded-call members are new in 0.14.0 and `@Incubating` through 1.0 (D-222 to D-226): in
`model-query-portability`, `CallRecorder`, `RecordedCall`, `TransactionState`, `PortabilityCheck#replay` and
`#leaveOut`, and `PortabilityCheck.of(PersistenceUnitInfo, ModelQueryConfig)`; in `model-query-spring-data`,
`ModelQueryExecutorDecorator` and `ExecutorContext`; in `model-query-jpa`, `ForwardingModelQueryExecutor` and the
`ProviderSupport` default `dialectVersion(EntityManagerFactory)`. A method added to `ModelQueryExecutor` gets a
forwarder in `ForwardingModelQueryExecutor` in the same release, so a decorator that extends it keeps compiling. See
[record and replay calls](portability.md#record-and-replay-calls).

The select-audit module is new in 0.15.0, test-scope and `@Incubating` (D-228 to D-244): `AuditAgent`, `AuditObserver`,
`AuditLauncherSessionListener`, `UnselectedColumnRead`, `SelectAuditReport` and the `modelquery.selectAudit.*`
properties. `ReadAccess` is public only because hooked model classes call it and is not API. See
[Select audit](select-audit.md).

The element-collection members are new in 0.16.0 and `@Incubating` (D-245 to D-263): `ValueChildField`,
`MapChildField`, `ValueChildQuery`, `MapChildQuery`, `FetchPlan#values` and `FetchPlan#map`, the `@ElementModel`
annotation, `ColumnField.element` and, in `model-query-test`, `QueryAssert#values`, `QueryAssert#map`,
`ValueChildAssert` and `MapChildAssert`. The
executor-facing `ValueLoad` and `MapLoad` are `@EngineFacing`. See [Values and maps](fetch-plans.md#values-and-maps).

The key-join members are new in 0.18.0 and `@Incubating` (D-275 to D-278). The model API includes `KeyOn`,
the factories `EntityJoin.onKey(...)` and `EntityJoin.ofKey(...)`, and the `EntityJoin` accessors `onKey()`,
`uniqueKey()` and `keyValidation()`. It also includes `@JoinEntity.On#attribute`, `@JoinEntity#uniqueness`,
`@JoinEntity#keyValidation`, `Uniqueness`, `KeyJoinValidation`, `UniqueKey`, `TrustedKeyAudit` and
`ModelQueryConfig#trustedKeyAudit`. The provider SPI includes `ProviderSupport#uniqueKeys`, `#physicalKey`,
`#withReadSavepoint`, `ProviderSupport.PhysicalKey` and `ProviderSupport.ReadProbe`. The vendor SPI includes
`VendorProfile#keyCatalog`, `#statementKeyChecks`, `VendorProfile.KeyCatalog` and `VendorProfile.KeyCatalog.Target`.
`EntityJoinRenderer#keyGuardBinds`, `#keyGuardPaddingBinds` and `#checkedKeyStatement` are `@EngineFacing`. See
[Joining on a unique non-id key](source-models.md#joining-on-a-unique-non-id-key).

The fetch-plan types are new in 0.2.0, `@Incubating`, and not yet placed in the 1.0 freeze list above:
`FetchPlan`, `ChildField`, `JoinField`, `ChildQuery`, `Enricher` and the `@Child` annotation. The executor-facing
`ChildLoad` and `JoinPlan` are `@EngineFacing`. See [Fetch plans](fetch-plans.md).

Also new in 0.2.0, `@Incubating` and not yet in the freeze list: `ModelQueryException`, the two-way keyset
page (`KeysetSpec`, `KeysetSlice`), sub-selects (`SubSelect`, `Outer`), expressions (`Expr`, `ExpressionField`,
`ScalarField`, `ExpressionDefinition` and the `@Computed` annotation), `ModelQueryRepositoryFragmentFactoryBean` and
`ChildQueryAssert`. The keyset cursor's `KeysetCursorCodec` is `@EngineFacing`. See
[Sub-queries and expressions](subqueries-expressions.md).

The model-binding annotations are new in 0.9.0 and `@Incubating` (D-134, D-140, D-141, D-142), and join the list above.
They are `@BindQueryModel`, `@BindUpdateModel`, `@BindInsertModel` and `@BindExpression`, and the containers of the repeatable three, with `@Computed.value`
defaulting to `void.class`, and the `MQ3023` to `MQ3026` diagnostics. Their members, the names of the generated
classes and the bound-model rules may change in a minor release. See
[Models in an API module](models.md#models-in-an-api-module).

## Not API

Two things are not API, whatever their visibility, and may change in any release:

- Everything in `com.rey.modelquery.jpa.vendor`: the built-in vendor profiles, `VendorResolver` and `ResolvedVendor`.
  To support another database, implement the `jpa.spi` extension points instead.
- Types and methods marked `@EngineFacing`, which only an executor calls: `BuiltQuery`, `RowSelection`,
  `RenderOptions`, `ChildLoad`, `JoinPlan`, `KeysetCursorCodec`, `JoinContext.of` and `OrderField.toOrders`.

`japicmp` ignores `@Incubating`, `@EngineFacing` and `jpa.vendor`.
