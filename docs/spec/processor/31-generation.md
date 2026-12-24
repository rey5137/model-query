# 31 — Code Generation

**Covers:** the shape of a generated `QModel`, how the processor reads the entity metamodel, records versus classes,
nested models, and incremental-build behaviour.
**Read when:** changing what the processor emits, or debugging why generated code does not compile.
**Owns:** `R-GEN-*`, `AC-GEN-*`. The annotations are `processor/30`; the diagnostics are `processor/32`.

---

## 1. Generated `QOrderView`

```java
@Generated("com.rey.modelquery.processor.ModelQueryProcessor")
public final class QOrderView {
    public static final TableField<OrderEntity, OrderEntity> ROOT = TableField.root(OrderEntity.class);
    public static final TableField<OrderEntity, CustomerEntity> CUSTOMER_TABLE =
            TableField.<OrderEntity, CustomerEntity>join(ROOT, "customer", JoinType.LEFT).presentBy(QCustomerView.KEY);

    public static final OrderedColumnField<OrderView, OrderEntity, Long> ID =
            ColumnField.of(OrderView.class, ROOT, "id", Long.class);
    // @Column(converter = OrderStatusConverter.class): the entity attribute is a String; a converter that is not an
    // OrderedColumnConverter gives a plain ColumnField, so Agg.min/max/countDistinct do not take it (D-93)
    public static final ColumnField<OrderView, OrderEntity, OrderStatus> STATUS =
            ColumnField.of(OrderView.class, ROOT, "status", OrderStatus.class, String.class, OrderStatusConverter.INSTANCE);
    public static final OrderedColumnField<OrderView, OrderEntity, BigDecimal> TOTAL = …;

    public static final OrderedColumnField<OrderView, CustomerEntity, Long> CUSTOMER_ID =
            QCustomerView.ID.withTable(OrderView.class, CUSTOMER_TABLE);
    public static final OrderedColumnField<OrderView, CustomerEntity, String> CUSTOMER_NAME = …;

    // @FilterColumn(name = "CUSTOMER_COUNTRY", path = "customer.country"): reuses CUSTOMER_TABLE, not mapped
    public static final OrderedColumnField<OrderView, CustomerEntity, String> CUSTOMER_COUNTRY =
            ColumnField.of(OrderView.class, CUSTOMER_TABLE, "country", String.class);

    public static final SelectSet<OrderView> ALL      = SelectSet.of(ID, STATUS, TOTAL, CREATED_AT);
    public static final SelectSet<OrderView> DEFAULT  = ALL.without(/* @ExcludeFromDefaults */);
    public static final SelectSet<OrderView> CUSTOMER = SelectSet.of(CUSTOMER_ID, CUSTOMER_NAME);

    public static final PrimaryKey<OrderView, Long> KEY = PrimaryKey.of(ID);
    public static final RowMapper<OrderView> MAPPER = QOrderView::map;

    public static ModelQuery.Builder<OrderEntity, Long, OrderView> query() {
        return ModelQuery.builder(ROOT, MAPPER).primaryKey(KEY);
    }

    private static OrderView map(Row row) {
        Row customer = row.scoped(CUSTOMER_TABLE);
        return new OrderView(
                row.get(ID),
                row.get(STATUS),                       // converted by the column
                row.get(TOTAL),
                row.get(CREATED_AT),
                customer.get(QCustomerView.ID) == null
                        ? Optional.empty()
                        : Optional.of(QCustomerView.MAPPER.map(customer)));
    }

    private QOrderView() {}
}
```

**R-GEN-01** The processor reads the `root` entity's `TypeElement`, from source in the same compilation or from the
classpath. It does not consume `hibernate-jpamodelgen` output, so processor ordering does not matter.

**R-GEN-02** It understands `@Id`, `@EmbeddedId`, `@IdClass`, `@Column`, `@Embedded`, `@ManyToOne`, `@OneToOne`,
`@OneToMany`, `@ManyToMany`, `@Access(FIELD|PROPERTY)` and `@MappedSuperclass` inheritance.

**R-GEN-03** Attribute names are emitted as string literals that the processor validated against the metamodel. A
literal the processor could not validate is a diagnostic, never a guess (INV-3).

**R-GEN-41** Each distinct `treat` target of a model generates one `<SUBTYPE>_TREAT` constant, named as R-PROC-13
names `ITEMS_TABLE`, through `ROOT.treat(Subtype.class)`. Columns, joins and filter paths share that node; a generated
name clash is `MQ3015`. The treated tables precede columns that read them. Treated columns are ordinary ordered
columns under R-PROC-07 and appear in `DEFAULT`, `ALL` and `fields()` as other columns do. A downcast `@Join` emits
`.named("field").treat(Subtype.class).presentBy(NestedQModel.KEY)` (D-166), so presence follows the treated join
(D-154).

**R-GEN-42** A `@Subtype` field generates an `ExpressionField` through `Expr.typeOf(Model.class, ROOT)`, named as any
field. It is in the default sets, and the mapper reads a `Class` through that constant. With JSpecify enabled it
requires no additional nullness handling (`R-GEN-36`). The key, mapper, query builder and source otherwise keep their
existing shape (D-154).

**R-GEN-43** *(D-214, D-215, D-216, D-217, D-218, D-227, `@Incubating`)* **Nested joins are registered under the `@Join`
prefix.** A nested model's own `@JoinSource` and `@JoinEntity` are declared again by every model that nests it under a
`@Join` over an association, at any depth, as fresh constants (INV-9); both are also declared under a
`@Join(entityJoin)` naming a column-anchored join (R-PROC-48 rule 5, D-218), anchored on the entity join's columns
(`P_<ANCHOR>` for an entity join, `ColumnField.of(Outer.class, P_TABLE, "id", ...)` over `P_TABLE = <JOIN>.root()...`
for a source) and declared after it. Per `@Join` field with prefix `P` the outer QModel emits, in this order: the nested
model's plain columns, then each of its source joins and entity joins as `P_<JOIN>` (`SourceJoin.of("customerTotals",
...)`, `EntityJoin.of("customerRegion", ...)`) declared with `.within(P_TABLE)` and anchored on the outer's own columns
of the `@Join` (`ColumnField.of(Outer.class, P_TABLE, "id", ...)` for a source, `P_<ANCHOR>` for an entity join), each
followed by the columns read through it, `<Nested>.X.withTable(Outer.class, P_<JOIN>.root().named("<field path>"))`:
built from the `root()` after `within`, named by the field path (`customer.address` below two levels). A join anchored
on an earlier one so reads columns already set (a chain, D-215). A model below another `@Join` is registered by the same
rule with the inner prefix (`CUSTOMER_ADDRESS_TOTALS`), so a two-level map lists the inner joins too. When a `@Join`
field's nested model, or one below it, has joins, the QModel also generates `P_SCOPE = JoinScope.of(P_TABLE)
.source(<Nested>.<JOIN>, P_<JOIN>)...entity(...)` (per table in depth-first order: that table's sources, then its
entities) and the mapper reads `row.scoped(P_SCOPE)`; without joins it reads `row.scoped(P_TABLE)` as before.
`JoinScope` checks the anchors, so a generated map that would read another join's row is refused when the class loads,
never read as a wrong value (INV-5). A subtype adapter composes a scope with a name map onto the view it wraps. The
outer `query(...)` takes the model's own `SourceQuery` parameters first, then one per nested source join in the order
above, named like the join (`query(SourceQuery<Spend> customerSpend, SourceQuery<Spend> referrerSpend)`), and registers
every source before every entity join; a missing or mistyped source is a compile error. Every new generated public
member is `@Incubating`. A re-rooted anchor renders as the FK column, so a dangling FK still matches its source or
entity row for filters, sorts and groups on the prefixed column while the nested read is empty (the FK-anchor note,
`docs/site/docs/models.md`). Under a `@Join(entityJoin)` naming a source-anchored join, nested joins are refused
(`MQ3044`, R-PROC-48 rule 5, D-217, D-218); a nested source under a column-anchored one is bound in `query(...)` before
the entity joins like any other, and every statement still creates it after them (`api/17` R-SRC-24 phase 3). A nested
`@Join(entityJoin)` is generated as `<P>_<FIELD>_TABLE = <P>_<JOIN>.root().named(...).presentBy(Q<Nested>.KEY)`,
declared after `<P>_<JOIN>` and its parent's joined constants in depth-first order, and its select set takes `_SET`
when it would equal the join constant, as at top level (D-227). The joined root takes the complete model-relative
field path in `named`, e.g. `customer.regionRow` in the outer model and `regionRow` in the customer model (D-338).

**R-GEN-04** A joined `SelectSet` is derived from the nested model (`CustomerView`), so a column added to
`CustomerView` appears in `QOrderView.CUSTOMER` with no list to update by hand. The processor reads the nested model's
own fields and refers to its QModel by name only, so the order in which models are processed does not matter (D-39).
A nested model is mapped through its `MAPPER`, which is public, so it may live in another package, and it may be a
source of the compilation or a compiled class on its classpath, provided its QModel is there too (D-45). A nested model
bound in the compilation has its QModel in its binding's package, which the outer QModel names (`processor/30`
R-PROC-31).

**R-GEN-05** One model produces exactly one file, whose only originating element is that model's type, or for a bound
model its binding's type or `package-info` (R-GEN-35), and the processor is registered with Gradle as a **dynamic** incremental processor that reports itself
**isolating**, or **aggregating** when `modelquery.aggregating` is set (R-PROC-34) (D-39, D-140). JavaPoet is shaded into the processor jar (INV-7).

**R-GEN-35** *(D-134, D-140, D-141, D-142)* **A bound model's QModel.** A model bound by `@BindQueryModel`,
`@BindUpdateModel` or `@BindInsertModel` (`processor/30` R-PROC-28) has its QModel, and its change set when it has one,
generated in the **binding's package**, the package of the type or `package-info` carrying the binding, named by the
binding's `prefix` and `suffix` (D-44 rules unchanged) and the model's simple name: `com.acme.persistence.QOrderView`,
`com.acme.persistence.OrderPatchChanges`. Their content is the annotated model's, imports apart: the model and its root
are imported when they are in another package. Generating into the model's package would split that package across two
modules. A converter or `ExpressionDefinition` without a public static `INSTANCE` needs a no-arg constructor visible
from the binding's package (`MQ3014`, `MQ3018`). When that package is not the model's, the QModel reaches the model from
outside it, so `MQ3024` is reported on the binding, and no QModel generated, when the model type or a type enclosing it
is not public, or the model a `@Join` nests or a `@Child` holds, or a type enclosing it, is not (R-PROC-31), or, for a
class, a member the generated classes call is declared and not public: a query model's no-arg constructor, setter or
`@Join` getter, and the getter of a column a change set's `from` or the insert members read (`generateChanges`,
`generateInserts`, an insert model). An update model's class needs no more than its type: nothing generated calls it.
This check runs once the model has validated, since the columns read are those the writers find; one that is missing is
left to `MQ3008` or to javac, as on an annotated model (R-GEN-11, `processor/32` R-DIAG-06). A record needs only its
type: the JLS makes a public record's canonical constructor and accessors public. A binding whose `model` is not a class
or record is `MQ3024` too. In practice javac refuses a binding in another package that names a non-public model, except
from a subclass's body for a `protected` member type.

**R-GEN-24** Every QModel with a `@PrimaryKey` declares `KEY`, a `PrimaryKey` over its key columns
(`PrimaryKey.composite` for several), which `query()` and an outer model's `presentBy` both use. A generated class
whose `KEY` is composite, a source model's nested `Rows` included, also declares the incubating
`public static List<Object> key(A a, B b, ...)`: the boxed component types of `KEY`, parameters named after the fields,
in `@PrimaryKey` order. A `null` component throws the `IllegalArgumentException` that `KEY` throws for a `null` in the
list.

## 2. Records

**R-GEN-06** A record model is mapped through its canonical constructor, with components passed in declaration order.
Unselected components get `null`, and `Optional` components get `Optional.empty()`.

**R-GEN-07** A compact constructor that rejects `null` will fail on a partial `SelectSet`. The user guide says to keep
validation out of query models; this is not something the processor can check.

## 3. Classes

**R-GEN-08** A class model needs a no-arg constructor, which may be non-public as long as it is visible from the
QModel's package.

**R-GEN-09** Setters are called only for selected columns, so field initialisers survive for unselected ones:

```java
OrderView m = new OrderView();
if (row.isSelected(ID)) m.setId(row.get(ID));
…
Row customer = row.scoped(CUSTOMER_TABLE);
m.setCustomer(customer.get(QCustomerView.ID) == null ? Optional.empty() : Optional.of(QCustomerView.MAPPER.map(customer)));
return m;
```

A primitive field, in a class mapper, a record's key component or a `Rows` mapper, is read with
`row.required(COLUMN, "OrderView.paid")` in place of `row.get(COLUMN)` (D-391). It throws
`ModelQueryExecutionException` `MQ2216` when the value is `NULL`; an unselected class field still keeps its
initialiser.

**R-GEN-10** Generated code calls setters by name, and the getter of a `@Join` field (R-GEN-25). Those calls are
resolved when javac attributes the code, after every annotation processor — Lombok included — has run, so
Lombok-generated accessors work provided the processor follows Lombok's naming rules: a `Boolean isX` field gets
`setIsX`, a primitive `boolean isX` gets `setX`, and an `Optional<X> customer` gets `getCustomer`.

**R-GEN-11** A missing setter or getter is therefore not a processor diagnostic. javac reports it when compiling the
generated class, pointing at the call (`processor/32` §3).

## 4. Nested models

**R-GEN-12** **Empty means "no data".** A `@Join` field is `Optional.empty()` when none of the nested model's columns
were selected, or when a LEFT join found no matching row. It is never `null`, and never a nested model whose every field
is `null`.

**R-GEN-13** **Presence follows the joined primary key.** The generated join carries the nested model's `KEY`
(`presentBy`, `api/10` R-COL-15), so when any column of a join is selected, the engine also selects
that join's `@PrimaryKey` columns — as `engine/21` R-PAG-03 does for the root. A composite key is present when any
of its components is non-null. A LEFT-join miss makes every joined column
`NULL`, so the nested model stays empty; a matched row has a non-null key, so the nested model is present even when all
its other selected columns are `NULL`.

When the nested root is a strict subtype of the association target, `treat` precedes `presentBy` on the generated
join. A nested root identical to or a supertype of the target uses a plain join (R-PROC-42, R-GEN-41, D-154).

For `@Join(entityJoin = "...")`, generation emits
`<PREFIX>_TABLE = <JOIN>.root().named("<joinFieldName>").presentBy(<Nested>.KEY)`, re-roots nested columns through
`withTable(Outer.class, <PREFIX>_TABLE)`, to-one joins below through `withParent(<PREFIX>_TABLE)`, and maps through
`row.scoped(<PREFIX>_TABLE)` (R-PROC-48, D-213).

**R-GEN-14** Nesting composes. `OrderView.customer → CustomerView.address` yields `Optional<CustomerView>` containing
`Optional<AddressView>`; classes and records may be nested in each other freely, because each QModel's `map(Row)` builds
its own model. The outer QModel declares the joins below its `@Join` too, each with its columns and
`SelectSet` (`CUSTOMER_ADDRESS_TABLE`, `CUSTOMER_ADDRESS_CITY`, `CUSTOMER_ADDRESS`), read from the nested QModel (D-45).

**R-GEN-15** The generated mapper always assigns a `@Join` field, to `Optional.empty()` or `Optional.of(...)`, so even a
class field with no initialiser is never `null` after mapping.

**R-GEN-16** `Optional` fields need Jackson's `jdk8` module, registered by default in Spring Boot. Stated in the user
guide, not enforced.

**R-GEN-25** Each `@Join` of the model itself also generates `CUSTOMER_JOIN`, a `JoinField<OrderView, CustomerView>`
named after the join's prefix, which a fetch plan names (`api/15` R-FCH-07). Its `table()` is `CUSTOMER_TABLE`; `get`
reads the field, through a record's accessor or a class's getter; `with` returns the parent with the field set to
`Optional.of(nested)`: a record rebuilt through its canonical constructor, every other component read through its
accessor, and a class through its setter, called on the parent itself, which is returned. A join below the `@Join`
has its `JoinField` in its own nested QModel.

**R-GEN-26** Each `@Child` generates a `ChildField<OrderView, LineView>` named as a column of the field would be
(`LINES`), which a fetch plan names (`api/15` R-FCH-03). Its `key()` and `foreignKey()` are columns read as the
attribute's type, without converter (R-FCH-05), on `ROOT` and on the child root's `TableField.root`, or on the
`LEFT` joins their paths cross from there. Only `query()` names the child's QModel, so neither QModel's static
initialiser reads the other's: a `@Child` and a back-`@Join` initialise in either order. `with` sets the field to
`List.copyOf(children)`, or to the first child or `Optional.empty()`, as R-GEN-25's `with` does. The mapper sets a
`@Child` field to `List.of()` or `Optional.empty()`, a record's in its constructor and a class's through its setter.
For a value child the mapper assigns `Set.of()` for a set and `List.of()` otherwise. For a map it assigns
`Map.of()`. The `@EngineFacing` default `ValueChildField#isSet()` returns false. The processor overrides it
to return true for a `Set<E>` field. Older generated classes answer false until regenerated (D-312).

## 5. Aggregate models

**R-GEN-17** An `@Aggregate` field generates an `AggregateField` constant and is mapped like any other column. `@GroupBy`
fields form `GROUP_KEYS` in declaration order, and `query()` is emitted with `.groupBy(GROUP_KEYS)` already applied
(`processor/30` R-PROC-16).

**R-GEN-18** For a `singleGroup` model, `query()` is emitted without a `groupBy` and without a `primaryKey`, since a
whole-table aggregate has neither (`api/13` R-AGG-07, R-AGG-09).

**R-GEN-27** *(D-115)* A `@Computed` field generates `<NAME> = Def.INSTANCE.expression().named("name")` (or
`new Def().expression()...`). The generated constants come in a fixed order: the root columns, the joined columns, the
filter-only columns, the `@Computed` constants in declaration order, then the `@Aggregate` constants last. A definition
builds its expression inside `expression()` and may read any constant of its own `Q<Model>` declared earlier in that
order, so those fields are already set when the generated class initialises it: a `@Computed` definition reads the
column constants and earlier `@Computed` constants (never a later one), and an `@Aggregate(expression = …)` definition
reads all of them. It must not cache the built expression in a static field of its own, which would initialise before
the `Q<Model>` constants it reads. It is mapped like a column (`processor/30` R-PROC-21).

## 6. Generated update models

For `@UpdateModel OrderPatch` (`api/14` §2) the processor generates two files, both in the model's package.

```java
@Generated("com.rey.modelquery.processor.ModelQueryProcessor")
public final class QOrderPatch {
    public static final TableField<OrderEntity, OrderEntity> ROOT = TableField.root(OrderEntity.class);
    public static final OrderedColumnField<OrderPatch, OrderEntity, Long> ID = …;              // @PrimaryKey: whereKey only
    public static final OrderedColumnField<OrderPatch, OrderEntity, String> STATUS = …;
    public static final OrderedColumnField<OrderPatch, OrderEntity, Long> CUSTOMER_ID = …;     // to-one by id
    public static final OrderedColumnField<OrderPatch, OrderEntity, Instant> CREATED_AT = …;   // @FilterColumn
    public static final OrderedColumnField<OrderPatch, CustomerEntity, String> CUSTOMER_COUNTRY = …;
    // …

    public static OrderPatchChanges changes() { return new OrderPatchChanges(); }

    public static ModelUpdate.Builder<OrderEntity, Long, OrderPatch> update(Changes<OrderPatch> changes) {
        return ModelUpdate.builder(ROOT).primaryKey(PrimaryKey.of(ID)).set(changes);
    }

    public static ModelDelete.Builder<OrderEntity, Long, OrderPatch> delete() {
        return ModelDelete.builder(ROOT).primaryKey(PrimaryKey.of(ID));
    }

    private QOrderPatch() {}
}

@Generated("com.rey.modelquery.processor.ModelQueryProcessor")
public final class OrderPatchChanges implements Changes<OrderPatch> {
    private final BitSet set = new BitSet();          // one bit per writable column, in declaration order
    private OrderStatus status;
    // …

    public OrderPatchChanges() {}                     // for Jackson and other binders

    public OrderPatchChanges status(OrderStatus value) { this.status = value; set.set(0); return this; }
    public void setStatus(OrderStatus value) { status(value); }     // JavaBean form: binders call it only when present
    public OrderStatus getStatus() { return status; }
    // … one fluent setter, JavaBean setter and getter per writable field

    @Override public boolean isSet(ColumnField<OrderPatch, ?, ?> column) { … }
    @Override public OrderPatchChanges unset(ColumnField<OrderPatch, ?, ?> column) { … }
    @Override public boolean isEmpty() { return set.isEmpty(); }
    @Override public List<Assignment<OrderPatch, ?>> assignments() {
        // set columns only, in declaration order, as model values: the engine converts once (D-37, D-60)
    }
}
```

**R-GEN-19** Writable are root attributes, including embedded ones as a dotted `@Column(attribute = "address.city")`,
and to-one associations written by id, on an `@UpdateModel` and on a query model's column of the target's id
(R-PROC-33, D-136); a query model's change set leaves a whole-entity to-one column out (D-124). `@PrimaryKey` fields get a column constant but no setter. `@FilterColumn` works
as on query models; a joined filter column renders through `api/14` R-WRT-10.

**R-GEN-20** A change set is mutable by design and is never a `static final` constant; INV-9 covers definitions, not
change sets.

**R-GEN-21** For `@QueryModel(generateChanges = true)`, `QOrderView` gains `changes()` and `update(changes)`, and
`OrderViewChanges` gains `static OrderViewChanges from(OrderView model, SelectSet<OrderView> columns)`, which reads the
model's getters or record accessors (`api/14` R-WRT-04). A whole-entity to-one column gets no setter, as with
`generateInserts` (R-GEN-34), and the change set's Javadoc names it with the reason (D-124); a to-one column of the
target's id (R-PROC-33) gets a setter like any column, and `from` copies it (D-136), except over a `@MapsId` to-one,
which is left out and named in the Javadoc.

**R-GEN-22** `QOrderView.delete()` is generated for every query model whose `@PrimaryKey` is the root entity's id,
since a delete writes no columns. A query model whose key is not the id (a unique column on a view, say) gets no
`delete()`; on an `@UpdateModel`, or with `generateChanges = true`, such a key is `MQ3306` (`api/14` R-WRT-08).
The generated `changes()`, `update(changes)` and `delete()` carry `@Incubating`, as the bulk-write API does (D-85).

**R-GEN-23** A generated change set is annotated `@ValidChanges(OrderPatch.class)`, naming the model whose field
constraints apply (`api/14` R-WRT-21), when `@ValidChanges` and `jakarta.validation.Constraint` both resolve on the
compile classpath; otherwise it carries no annotation (`api/14` R-WRT-22). Constraint annotations on the model's fields
are never copied to the change set. A field whose generated members would clash with `Changes<M>`'s own (`isEmpty`,
`isSet`, `unset`, `assignments`) is `MQ3307`.

*(D-401)* Beside the plain annotation, the processor emits `@ValidChanges(value = M.class, groups = …)` once for each
distinct **set** of groups the written fields' constraints declare, other than `Default` alone, in field then
declaration order; without grouped constraints the source is unchanged. It reads what `validateValue` checks: fields
(and record components) and `get`/`is`/`has` getters of the property anywhere in the class hierarchy (`is` and `has`
only for a `boolean`), the type arguments of their declared types, `X.List`, repeated and composed constraints. An
array's component and a wildcard's bound are not checked by the provider and not read. Constraints declared in XML or
programmatically are not seen. **javac limit, seen on JDK 21:** a group on a type argument
(`List<@NotBlank(groups = A.class) String>`) of a class compiled separately and read from the class path is not visible to the processor, so no instance is emitted
for it and the constraint is not checked in that group. It covers inherited members and every member of a bound model
compiled in another module; compiling that class with the model or binding, or a constraint naming the same groups on a
written field itself, restores the instance. A group the change set, in the model's package (the binding's for a bound
model), cannot name is `MQ3308`.

## 7. Generated insert models

For `@InsertModel NewOrder` (`api/14` §10.2, `processor/30` R-PROC-23) the processor generates one file in the model's
package. Every type it links against is in core and `@Incubating` (D-85, D-116).

```java
@Generated("com.rey.modelquery.processor.ModelQueryProcessor")
public final class QNewOrder {
    public static final TableField<OrderEntity, OrderEntity> ROOT = TableField.root(OrderEntity.class);
    public static final OrderedColumnField<NewOrder, OrderEntity, String> EXTERNAL_REF = …;
    public static final ColumnField<NewOrder, OrderEntity, OrderStatus> STATUS = …;          // converter
    public static final OrderedColumnField<NewOrder, OrderEntity, Long> CUSTOMER_ID = …;      // to-one by id
    // …

    @Incubating
    public static final InsertColumns<NewOrder, OrderEntity> INSERT_COLUMNS =
            InsertColumns.<NewOrder, OrderEntity>of(ROOT)
            .add(EXTERNAL_REF, NewOrder::externalRef)          // a class model's getter: OrderRow::getStatus, ::isPaid
            .add(STATUS, NewOrder::status)
            .add(CUSTOMER_ID, NewOrder::customerId);           // a @PrimaryKey column: addKey(ORDER_ID, …)

    private QNewOrder() {}

    @Incubating
    public static <S> ModelInsert.SelectStart<OrderEntity, NewOrder> insertFrom(TableField<S, S> sourceRoot) {
        return ModelInsert.select(INSERT_COLUMNS, sourceRoot);
    }

    @Incubating
    public static ValuesInsert.Rows<OrderEntity, Long, NewOrder> insert(List<? extends NewOrder> rows) {
        return ValuesInsert.builder(INSERT_COLUMNS, Long.class, rows);
    }

    @Incubating
    public static ModelPersist<OrderEntity, Long, NewOrder> persist(NewOrder row) {
        return ModelPersist.of(INSERT_COLUMNS, Long.class, row);
    }
}
```

**R-GEN-28** *(D-117)* The column constants are generated as an update model's (R-GEN-19), in declaration order, with
no `KEY`, `MAPPER`, `query()`, `SelectSet`, join or collection `TableField`: an insert reads no row of its root.
`INSERT_COLUMNS` is an `InsertColumns<M, E>` holding every column in declaration order, each with the record accessor,
or the getter as Lombok names it (R-GEN-10), that reads its value from a row, and added with `addKey` when it is a
`@PrimaryKey`. `ROOT` and `INSERT_COLUMNS` are reserved constant names (`MQ3015`). `insertFrom` is generic in the
source root's entity, so a join `TableField` does not compile (`api/14` R-WRT-27). `insert` and `persist` fix `K` to
the root's id as the processor sees it, boxed: the `@Id` attribute's type, the `@IdClass`, the `@EmbeddedId`'s type,
or a `@MappedSuperclass` type variable resolved on the root; and pass `K.class` (`api/14` §10.1). With no id visible
`K` is `Object`, and `MQ3504` warns (`processor/32`). `INSERT_COLUMNS`, `insertFrom`, `insert` and `persist` carry
`@Incubating`.

**R-GEN-34** *(D-123)* For `@QueryModel(generateInserts = true)` (`processor/30` R-PROC-26) the query model's
`Q<Model>` also declares `INSERT_COLUMNS`, `insertFrom`, `insert` and `persist` as R-GEN-28 generates them, each
`@Incubating`, beside its query members and over the root columns R-PROC-26 writes, in declaration order. A column is
added with `addKey` when it maps to the root's id (the `@Id` attribute, an `@IdClass` attribute, or the `@EmbeddedId`
whole or by a component), whatever `@PrimaryKey` says: a `@PrimaryKey` on a non-id unique column (R-GEN-22) is added
with `add`. `insert` and `persist` fix `K` to the root's id as R-GEN-28 does, not to `KEY`'s type, so for a composite
key `KEY` is a `PrimaryKey<M, List<Object>>` while `persist` returns the `@IdClass` or `@EmbeddedId` type. The
`INSERT_COLUMNS` Javadoc lists each field and filter column left out, with the reason: "filled by the database:
`@Generated`" for a database-generated column and "`@ExcludeFromInserts`" for an excluded one (R-PROC-26, R-PROC-27,
D-125). An insert model's generated code is unchanged.

**R-GEN-29** *(D-120, D-295)* **The `@Selected` set.** A `@QueryModel` with a `@Selected` field (R-PROC-25)
generates one more constant, `private static final SelectSet<M> SELECTED_FIELDS`, holding every column constant of the
model, every joined column constant at any depth, every `@Computed` constant and every `@Aggregate` constant, which are
the constants its mapper reads; filter-only columns are not in it, and neither is the `@Selected` field. It is declared
after every other constant of the generated class, since it holds them and a class initialiser that reached it earlier
would read them `null`. `SELECTED_FIELDS` is reserved for such a model only (`MQ3015`), so a model without
`@Selected` loses no constant name. A model with no `@Selected` field generates no `SELECTED_FIELDS`.
Each generated keyed, correlated, value or map child constant implements the corresponding `non-sealed` child
interface. Those four interfaces are the permitted subtypes of the sealed `ChildProperty<M>` of the declaring
model (D-295, R-COL-22).
The subtype scope's `Row` adapter forwards `loadMarks()` from the scoped row, including when it skips an
intermediate join (R-INS-18).

**R-GEN-30** *(D-120)* **Filling it.** The mapper fills the `@Selected` field from the row through the generated class by
name, `Q<M>.SELECTED_FIELDS.selectedIn(row)` (`api/10` R-COL-22), never by a bare name: a `@Join` field's scoped-row
local is named after the field, and could shadow a bare constant. A record component takes it as an argument; a class
model's setter is always called, never conditionally, so the field is never `null` and never left at its initialiser
(R-GEN-09). A nested `@Join` or `@Child` model with its own `@Selected` field fills it in its own mapper, from its own
row (the scoped row for a `@Join`); an empty `Optional` builds no nested model, so nothing is filled.

**R-GEN-31** *(D-120)* **A record `finisher` carries the set over.** The set is a component like any other, so a
`finisher` (`api/11` R-QRY-05) that rebuilds a record through its canonical constructor passes the mapped `selected()`
along, as it passes every component it does not change. The library neither wraps the finisher nor fills the set a
second time, so a copy built with `null` or another set holds that. A class model's setter-filled field survives a
finisher that returns the same instance. A child load copies a record through the canonical constructor,
passing the same selected set and its load marks. A copy built with `SelectSet.of(...)` reports no loads and a
copy built with `null` has no set to ask.

**R-GEN-32** *(D-121)* Every `@QueryModel` generates a `public static FieldIndex<M> fields()` method that returns one
instance, held in a private nested holder class and initialised on the first `fields()` call. It is a method and not
a constant, so it can't clash with a column constant (a model field named `fields` generates the constant `FIELDS`,
which Java keeps apart from the method `fields()`), and the holder is lazy, so a `Q<M>` that is never asked for its
index never builds one. Calling `fields()` from `Q<M>`'s own static initialiser (for example from a converter's or an
`ExpressionDefinition`'s initialiser) fails with `ExceptionInInitializerError`, not a silent `null`. Update and insert
models generate no `fields()`.

*Amended by D-353:* The incubating index exposes the model class, actual `@Selected` member and typed reader,
direct join and model child indexes by lazy references to their resolved generated classes (including bindings
and cycles), and correlated children separately from keyed resolution. The builder accepts `selected`,
`nestedIndex` and `correlatedChild`. Narrowing retains the reader and filters nested and correlated names.
It keeps a named correlated child and its nested index and drops both when omitted (D-367).
`selectedIn` returns the original set, empty without a reader, and fails on a null set. Use an instance lambda
for records and an accessible getter for classes. Otherwise cache a `VarHandle` via `privateLookupIn` on first
read. Access failure throws `IllegalStateException` naming model and member. Building the index performs no lookup.

**R-GEN-33** *(D-121)* For selectable, filterable and keyed-child resolution, generated code passes constants,
never key strings. It may pass the reserved set names `ALL` and `DEFAULT` and processor-resolved member names
for selection readers and nested or correlated metadata (`selected`, `nestedIndex`, `correlatedChild`).
`FieldIndex` derives each key from the constant itself, with tier 1 of the rule `orderedBy` uses
(R-QRY-14), through one helper both share. Selectable columns expose model join presence keys even
when select sets are disabled (R-COL-24, D-335). Nested entity-join objects and their columns use the same complete
dotted paths as association joins (D-338). The index holds the following, in declaration order:

| Kind | Key, derived by core | Included |
|---|---|---|
| Select | A column's property path (the field name, or `join.field` for a `@Join` model's column at any depth), else its attribute path. An expression's `named` property, else its name. An aggregate's `named` property, else its name | Every field the mapper reads (R-GEN-29): mapped columns, `@Computed` and `@Aggregate` constants |
| Filter-only column | Its attribute path (`@FilterColumn.path`): a filter-only column has no property (D-55). The alias isn't part of the key | `@FilterColumn` constants. They can be filtered on but not selected |
| Column set | `ALL` and `DEFAULT` as passed; a join set by its join's property path (`TableField.propertyPath()`) | `ALL`, `DEFAULT` and each `@Join` set, when the model generates sets. Not `GROUP_KEYS`, not `SELECTED_FIELDS` |
| Child | `ChildField.name()`, the `@Child` field's name | Every `ChildField` |
| Value child | `ValueChildField.name()`, the `@Child` field's name | Every `ValueChildField` (D-262) |
| Map child | `MapChildField.name()`, the `@Child` field's name | Every `MapChildField` (D-262) |

Keys are exact and case-sensitive, as in R-QRY-14. A select key and a set key can be the same string (`customer` is a
set; `customer.name` is a column), because they are looked up by kind. Within one kind, the same key with an equal
field keeps one entry; the same key with a different field makes `build()` throw `IllegalStateException`. The processor
never passes such a pair: a filter-only column whose key a mapped column or a `@Computed` field already holds
(`@FilterColumn(name = "STATUS_RAW", path = "status")`), or a second filter-only column on one path, is left out of the index with the
warning `MQ3022`, and stays a constant. It isn't an error, because such models compile on 0.5.

The vocabulary is tier 1 only, a subset of the names a sort accepts: an attribute path that differs from the property
path (`customer.fullName` for the property `customer.name`) is unknown to the index. A name that resolves through
`fields()` names the same field as the same name used as a sort property whenever the sort resolves it. The sort can
still refuse a name that is ambiguous across its tiers, for example two `@Join`s on one attribute, both selected.

**Aggregate names.** An aggregate's `name()` is the canonical text of its function (`sum(total)`, `count(OrderEntity)`
for `COUNT(*)`), which would become a client-facing key and leak entity names. The processor emits `.named(field)` for
every `@Aggregate` constant (`AggregateField.named`, `api/13` R-AGG-01), outside `equals`, and R-QRY-14's aggregate
tier matches the `named` property first, then the name, so existing sorts keep working.

**R-GEN-36** *(D-135)* **Nullness annotations.** With `modelquery.jspecify` on (`processor/30` R-PROC-32) every
generated `Q<Model>` and change-set class is `@org.jspecify.annotations.NullMarked`. In a change set the backing fields,
the setter and fluent-setter parameters, the getter return types and the value parameter of the private `assignment`
method are `@Nullable`, as type-use annotations on the type (`java.lang.@Nullable String`, `Outer.@Nullable Inner`,
`byte @Nullable []`), since a change set holds `null` to write a NULL. The private mapper method and the `with` methods
of the generated `JoinField` and `ChildField` bodies are `@NullUnmarked`, since they pass `row.get(...)` values of
columns the row may not select. The type arguments of `ColumnField` and the other fields stay unannotated. Off, no
annotation is added.

## 8. Generated source models

**R-GEN-37** *(D-143)* **`source()` and `query(SourceQuery<S>)`.** A source model's QModel declares `ROOT`,
`ALL`, `DEFAULT`, `GROUP_KEYS` and `KEY` as a query model's does, and `source()` in place of `query()`. A source's
`ALL` carries **every** field of the model, the `@Aggregate` fields included, because a source's `ALL` is the projection
of its CTE body, which carries every field an outer model reads by name (R-PROC-10, `api/17` R-SRC-10, R-SRC-12), so
R-PROC-17's reason for leaving aggregates out of a query model's `ALL` — that every query of the model would be grouped
— does not apply to a source:

```java
public static SourceQuery.Builder<OrderEntity, OrderTotals, OrderTotals> source() {
    return SourceQuery.builder(OrderTotals.class, ROOT, ALL, KEY, GROUP_KEYS);        // no GROUP_KEYS when ungrouped
}
```

A model that declares a `@Discriminator` field emits `.discriminator(CONSTANT, "value")` for it, in declaration order,
so the shape's own source is its first branch and every branch fixes its own constant; a branch — a model whose
`@SourceModel` names a `shape` — emits `.shape(Shape.class)` as well and returns
`SourceQuery.Builder<Root, Branch, Shape>`, which is what makes a branch of another shape fail to compile (R-PROC-38,
`api/17` R-SRC-05).

A recursive model — one that declares a `@Depth` field (R-PROC-37) — emits `.depth(LEVEL)` for it, in the position the
field is declared in, so its builder is the one `recursive(...)` is legal on and a `@Depth` model built without its step
is `MQ1902` at `build()`:

```java
public static SourceQuery.Builder<FolderEntity, FolderNode, FolderNode> source() {
    return SourceQuery.builder(FolderNode.class, ROOT, ALL, KEY).depth(LEVEL);
}
```

The step itself is the caller's: which pair of columns a row is a child of another by is data, not a model, so the
generated `source()` stops at naming the level column (`api/17` R-SRC-07).

Its own constants declare no `MAPPER` or `map(Row)`; a non-branch's nested `Rows` maps direct reads (R-GEN-40).
It declares no write method, since no write reads a source. A source model the root names in a `@QueryModel`
(R-PROC-39) generates the outer QModel:

```java
public static final TableField<OrderTotals, OrderTotals> ROOT = TableField.source(OrderTotals.class);
public static final OrderedColumnField<CustomerTotals, OrderTotals, Long> CUSTOMER_ID =
        ColumnField.over(CustomerTotals.class, ROOT, QOrderTotals.CUSTOMER_ID).named("customerId");

public static ModelQuery.Builder<OrderTotals, Long, CustomerTotals> query(SourceQuery<OrderTotals> source) {
    return ModelQuery.builder(ROOT, MAPPER, source).primaryKey(KEY);
}
```

An outer column is `ColumnField.over(<outer model>.class, ROOT, <source QModel>.<CONSTANT>)`, which reads the CTE
column the source constant names and keeps its type and converter; the outer constant is an `OrderedColumnField`
exactly when the source's is. `ROOT` is a source root, so `TableField.root(...)` is never emitted for it and a
hand-written `ColumnField.of(...)` over it is `MQ1905` (`api/17` R-SRC-10). An outer model declares no `changes()`,
`update(...)`, `from(...)` or `delete()`, however its `generateChanges` is set: a write needs an entity root, and the
source model itself is not writable (R-PROC-39). Setting `generateChanges` on it is `MQ3040` rather than ignored,
message and all (`processor/32`, D-145).

A source rooted at another source uses R-GEN-39's `source(SourceQuery<X> inner)` factory instead of `source()`.

**R-GEN-38** *(D-143)* **`WindowField`.** A `@Window` field of a source (`processor/30` R-PROC-36, `api/17` R-SRC-04)
generates a `WindowField<S, T>`, a `SelectField` and neither a `ColumnField` nor an `AggregateField`, named after the
field and carrying the window's terms:

```java
public static final WindowField<RankedOrder, Long> RANK = WindowField.of(RankedOrder.class,
        WindowFunction.ROW_NUMBER, Long.class, null, List.of(CUSTOMER), List.of(CREATED_AT.desc()),
        WindowFrame.NONE).named("rank");
```

`WindowField.of(model, function, type, argument, partitionBy, orderBy, frame)` takes the source model's own constants
as its terms, each built in place as a column when the model declares none, exactly as an `@Aggregate` field names its
attribute. For functions without an argument (R-PROC-36), `argument` is `null`. Before `named(...)`, emit
`withOffset(int)`, `withBuckets(int)` and `withNth(int)` only for written members, including `offset = 1`.
A written `fallback` supplies a field to `withFallback`, resolved like the argument before projection conversion.
A single `fallbackValue` supplies a typed literal to the other overload. Omitted terms generate no calls (D-290).

The constant is in `ALL` and in `DEFAULT`, since a
source's `ALL` is its CTE's projection (R-GEN-37), it is aliased by the field's own name through `named(...)` as every
source field is, and `fields()` indexes it by that name (R-GEN-32). It is not a `ScalarField`: `where` and `having`
take no `WindowField`, and neither does an `orderBy`, so a window's value is filtered and ordered through the outer
model that reads it (R-PROC-36).

**R-GEN-39** *(D-150)* **Source over a source.** For `@SourceModel(root = X.class)` where `X` is a
`@SourceModel`, generate `ROOT = TableField.source(X.class)` and columns with `ColumnField.over(...)`, exactly as
for an outer query (R-GEN-37). Replace the zero-argument factory with an `@Incubating`
`source(SourceQuery<X> inner)` returning `SourceQuery.Builder<X, S, S>` for source model `S`. Its body returns
`SourceQuery.builder(S.class, ROOT, ALL, KEY, inner)` for an ungrouped source, or
`SourceQuery.builder(S.class, ROOT, ALL, KEY, GROUP_KEYS, inner)` for a grouped one. Mapped column constants and
window/filter terms refer to `X`'s CTE columns. No zero-argument source factory or write method is generated.
Its own constants have no mapper; direct reads use `Rows.MAPPER` (R-GEN-40).
The typed argument accepts a combined shape, recursive walk, checked tree, grouped source or another built chain;
missing or wrongly typed arguments fail compilation. Raw-type/cast misuse is `MQ1907` in core. A correlated
`@Computed` is refused by the builder (`MQ1908`), never during the generated constants' initialization (R-SRC-16).
A `@QueryModel` over `S` keeps its existing `query(SourceQuery<S>)` factory, which accepts the built chain.

**R-GEN-40** *(D-150)* **Direct source rows.** Every source QModel that is not a branch generates an `@Incubating`
`public static final class Rows` with a private constructor. A shape's own QModel is not a branch and generates it;
a branch generates neither `Rows` nor `query`. Every type name inside `Rows` is fully qualified, including the source
model, core types, JDK types and annotations, so a user model named `Rows` cannot be shadowed by the nested class.

`Rows` declares immutable `public static final` constants (INV-9):

- `ROOT = TableField.source(S.class)` for source model `S`.
- One column per mapped source field, including window and aggregate fields, written with the same outer-model
  column writer as R-GEN-37: `ColumnField.over(S.class, ROOT, QX.FOO)`, retaining the field's name, type and converter.
  An ordered field is an `OrderedColumnField` exactly as in an outer model.
- `ALL`, `DEFAULT` and, when keyed, `KEY`, following the ordinary model's select-set exclusions and key order.
- `MAPPER`, mapping the source model itself, including its window and aggregate values.

A private `map(Row)` has the same record/class, partial-selection and nullability behavior as an outer model.

The source QModel also declares `@Incubating query(SourceQuery<S> source)`, returning
`ModelQuery.Builder<S, K, S>` over `Rows.ROOT` and `Rows.MAPPER`, with `.primaryKey(Rows.KEY)` when keyed. A source over
a source takes the outer `SourceQuery<S>` built from `source(inner)`. The source QModel's own constants still have
no mapper or write method (R-GEN-37); the two vocabularies are checked at `build()` (R-SRC-17).

## 9. Acceptance criteria

| ID | Criterion |
|---|---|
| AC-GEN-01 | Golden-file tests pin the generated source for a class model, a record model, a nested pair and a summary model (R-GEN-01). |
| AC-GEN-02 | Every metamodel feature in R-GEN-02 has a generating case, including a composite `@IdClass` and a `@MappedSuperclass` parent. |
| AC-GEN-03 | Adding a column to a nested model changes the outer model's joined `SelectSet` with no edit to the outer model (R-GEN-04). |
| AC-GEN-04 | A partial `SelectSet` leaves unselected class fields at their initialiser and unselected record components `null` (R-GEN-06, R-GEN-09). |
| AC-GEN-05 | Lombok on and off both compile, including `Boolean isX` and `boolean isX` (R-GEN-10). |
| AC-GEN-06 | A LEFT-join miss yields `Optional.empty()`; a match whose non-key columns are all NULL yields a present model (R-GEN-12, R-GEN-13). |
| AC-GEN-07 | Two-level nesting maps correctly with a class nested in a record and vice versa (R-GEN-14). |
| AC-GEN-08 | Each generated file has exactly one originating element, its model's type, and the processor reports itself isolating unless `modelquery.aggregating` is set, so a changed model regenerates its own file and those of models nesting it (R-GEN-05). |
| AC-GEN-09 | The processor jar contains no unshaded JavaPoet package (R-GEN-05). |
| AC-GEN-10 | Golden files pin `QOrderPatch` and `OrderPatchChanges` for a record and a class update model, with a converter, a to-one by id and a composite key (R-GEN-19). |
| AC-GEN-11 | `generateChanges = true` adds `changes()`, `update(...)` and `from(...)` covering root non-key columns only; a query model gets `delete()` exactly when its `@PrimaryKey` is the root entity's id (R-GEN-21, R-GEN-22). |
| AC-GEN-12 | The generated change set carries `@ValidChanges` naming its model when Bean Validation is on the classpath, no annotation when it is not, and never the model's field constraints (R-GEN-23). |
| AC-GEN-13 | Golden files pin `QNewOrder` and `QOrderArchiveRow` for a record insert model over a generated id (a converter, a to-one by id, an embedded path) and a class one over an assigned id (`addKey`, getters, `isX`); the generated `insert`, `insertFrom` and `persist` compile and build against core, and all four members are `@Incubating` (R-GEN-28). |
| AC-GEN-14 | `K` is the boxed `@Id` type, the `@IdClass`, the `@EmbeddedId`'s type or a `@MappedSuperclass` variable resolved on the root, and `Object` with `MQ3504` when no id is visible (R-GEN-28, D-117). |
| AC-GEN-15 | A model with a `@Selected` field generates a private `SELECTED_FIELDS` after every other constant, holding its columns, its joined columns of every depth, its `@Computed` and `@Aggregate` constants and no filter-only column; a model without one generates none (R-GEN-29). |
| AC-GEN-16 | The mapper gives a record component `Q<M>.SELECTED_FIELDS.selectedIn(row)` and always calls a class model's setter; the set holds the selected columns, a selected `NULL` one included; a nested `@Join` model fills its own `@Selected` from its scoped row and an empty `Optional` builds none; a `@Join` local named like the constant doesn't shadow it (R-GEN-30). |
| AC-GEN-17 | Against H2: a partial select leaves an unselected column out of the set and keeps a selected `NULL` one, one instance serving every row; a key the engine adds is in it; a join selected by one column also holds the generated joined key constant, and a LEFT-join miss builds no nested model; a to-one `@Child` loaded by a fetch plan fills its own set (R-GEN-29, R-GEN-30, R-GEN-12, R-GEN-13). A `@Join` is always `Optional<X>` (`MQ3005`), so there is no plain-object join. |
| AC-GEN-18 | Against H2: a grouped query's set holds its group keys and the aggregates it selected; a keyset export ordered by a filter-only column keeps that column out of the set; `withFetch` keeps the set and counts an enricher's column as selected (R-GEN-29, R-GEN-30). |
| AC-GEN-19 | A record `finisher` that rebuilds the record with `selected()` leaves the set as the mapper filled it (R-GEN-31). |
| AC-GEN-20 | `persist(persist, returning)` on every Tier-1 vendor fills the set with the selected columns, a `NULL` one included (R-GEN-30, `api/14` R-WRT-48). |
| AC-GEN-21 | `fields()` holds every select field, set, filter column, child, value child and map child of a model with a `@Join`, a nested `@Join`, a `@Child` (an entity, `@ElementModel`, basic-value or `Map` one), a `@FilterColumn`, a `@Computed` and an `@Aggregate`, keyed as R-GEN-33 says; the generated source passes constants by kind in declaration order, and an aggregate is keyed by its field name (R-GEN-32, R-GEN-33). |
| AC-GEN-22 | A model with a field named `fields` compiles, and its `FIELDS` constant and `fields()` method both work (R-GEN-32). |
| AC-GEN-23 | A property path resolved through `fields()` and the same path used as a sort property name the same field, for a column, a nested `@Join` column, an expression and a `named` aggregate (R-GEN-33). |
| AC-GEN-24 | Update and insert models generate no `fields()` (R-GEN-32). |
| AC-GEN-25 | A model whose entity and converter are named `Index` compiles, and its `fields()` works (R-GEN-32). |
| AC-GEN-26 | On a `generateInserts` query model `addKey` follows the root's id: an `@IdClass` id is added with `addKey` by its attributes and types `insert` and `persist` by the id class while `KEY` stays composite, and a `@PrimaryKey` on a non-id unique column over a generated id is added with `add`, `K` being the id's type (R-GEN-34). |
| AC-GEN-27 | On every Tier-1 vendor a `generateInserts` query model inserts rows, insert-selects rows from another root and persists a row, its `@Version` left to the provider, and the same model reads them back (R-GEN-34). |
| AC-GEN-28 | A `generateChanges` query model with a to-one column, whole or converted, generates no setter for it and names it in the change set's Javadoc; on every Tier-1 vendor `update(Changes.from(view, columns))` over the root non-key columns writes them, `from` naming the to-one column is `MQ1607`, and a row whose foreign key is `NULL` reads back through the whole-entity column with `null` (R-GEN-21, D-124). A to-one column of the target's id is not left out: the change set has its setter and `from` copies it, with no `MQ1607` (D-136, AC-GEN-33). |
| AC-GEN-29 | The `INSERT_COLUMNS` Javadoc of a `generateInserts` query model names a `@Generated` column with "filled by the database: `@Generated`" and an `@ExcludeFromInserts` one with "`@ExcludeFromInserts`" (R-GEN-34, D-125). |
| AC-GEN-30 | A class model compiled into an earlier class directory and bound in another package generates `golden/bound/QOrderView.java`, which equals `golden/QOrderView.java` once its package line is the model's and the imports of the model and its root are dropped, and whose only originating element is the binding (R-GEN-05, R-GEN-35, D-140). |
| AC-GEN-31 | With `modelquery.jspecify=true`, `QOrderView`, `QInvoiceView`, `QCustomerViewWithInvoices`, `OrderPatchChanges` and `QNewOrder` match their golden files under `golden/jspecify/`, and a change set over a nested type, a type whose simple name is `Nullable` and an array type compiles with the annotation on the type (R-GEN-36, D-135). |
| AC-GEN-32 | The shop, update and insert fixtures compiled with `-Amodelquery.jspecify=true` under Error Prone and NullAway in JSpecify mode (`AnnotatedPackages` covering the fixture and generated packages) report no NullAway error, and a dereferenced `@Nullable` change-set getter in an extra fixture is reported, which shows NullAway ran (R-GEN-36, D-135). |
| AC-GEN-33 | A `generateChanges` and `generateInserts` query model with a to-one column of the target's id, one converted from it and a whole-entity to-one matches its golden files `IdFormRowChanges` and `QIdFormRow`: the id forms have a setter, a `from` branch and an `INSERT_COLUMNS` entry, the whole-entity one is named in both Javadocs; on every Tier-1 vendor the change set and the insert write the foreign key (a `NULL` one too), a returning write returns it, and a `NULL`-foreign-key row reads back (R-PROC-33, R-GEN-19, R-GEN-21, D-136). |
| AC-GEN-34 | Generated `<SUBTYPE>_TREAT` constants, columns over them and downcast `.treat(...).presentBy(...)` joins follow R-GEN-41; a generated name clash is `MQ3015` (D-154). |
| AC-GEN-35 | The `@Subtype` constant is generated through `Expr.typeOf`, included in the default sets and mapped as a `Class` (R-GEN-42, D-154). |
| AC-GEN-36 | `@Join(entityJoin)` generates `<PREFIX>_TABLE` as the entity join constant's `root().named(...).presentBy(KEY)`, nested columns re-rooted with `withTable` and joins below with `withParent`, mapped through `row.scoped(<PREFIX>_TABLE)`. Empty means key columns are `NULL`, presence follows the key (even when all other selected columns are `NULL`), an `INNER` entity join drops misses, nested to-one `@Join`s map correctly, and `buyer.name` resolves for sorts and filters (R-GEN-12, R-GEN-13, R-PROC-48, D-213). Tested by `JoinEntityModelTest.ac_gen_36_*` (`ac_gen_36_table_constant_nested_columns_and_mapper`, `ac_gen_36_nested_model_with_to_one_join_below`, `ac_gen_36_repeated_entity_joins_keep_separate_table_constants_rule_6`, `ac_gen_36_coexisting_flat_and_nested_entity_join_fields_rule_7`, `ac_gen_36_filter_column_over_association_alongside_nested_entity_join`, `ac_gen_36_filter_column_over_association_without_alias_collides_with_nested_entity_join_table`, `ac_gen_36_column_anchored_late_entity_join_places_table_constant_after_join_constant`, `ac_gen_36_inner_nested_join_two_levels_below_inner_entity_join_generates_without_refusal`, `ac_gen_36_grouped_model_with_entity_join_throws_mq1409_when_group_keys_lack_presence_key`) and `GeneratedEntityJoinExecutionTest.ac_gen_36_generated_entity_joins_run_nested_reads_and_presence_semantics`. |
| AC-GEN-37 | Two `@Join` fields of one nested type that declares a `@JoinSource` and a `@JoinEntity` generate `<PREFIX>_<JOIN>` constants `.within(<PREFIX>_TABLE)` with columns built from their `root()`, a `<PREFIX>_SCOPE` per field, `row.scoped(<PREFIX>_SCOPE)`, and `query(...)` parameters `customerSpend`, `referrerSpend` with the sources registered before the entity joins (R-GEN-43, D-214). Tested by `NestedJoinModelTest.ac_gen_37_*` and `JoinSourceModelTest.ac_gen_37_*`. |
| AC-GEN-38 | A nested model with no joins of its own generates no scope and no parameter, and maps through `row.scoped(<PREFIX>_TABLE)` (R-GEN-43). Tested by `NestedJoinModelTest.ac_gen_38_*`. |
| AC-GEN-39 | Two levels: the middle model declares the inner join as `ADDRESS_TALLY` in its own QModel, and the outer registers it as `CUSTOMER_ADDRESS_TALLY` `.within(CUSTOMER_ADDRESS_TABLE)`, mapped by `CUSTOMER_SCOPE` (R-GEN-43). Tested by `NestedJoinModelTest.ac_gen_39_*`. |
| AC-GEN-40 | A grouped outer model keeps its `GROUP_KEYS` and `.groupBy(...)` and takes the nested `SourceQuery` parameters (R-GEN-43). Tested by `NestedJoinModelTest.ac_gen_40_*`. |
| AC-GEN-41 | On H2, PostgreSQL and MySQL, two `@Join` fields of one nested type, each with its own entity and source join, read their own rows: an entity-join hit and miss, a source hit and miss with a different `SourceQuery` per field, and an absent referrer, equal to native SQL (R-GEN-43, AC-COL-68). Tested by `GeneratedNestedJoinExecutionTest.ac_gen_41_*`. |
| AC-GEN-42 | Two-level nesting executes: the inner customer's joins are read through `ORDER_CUSTOMER_*`, resolve for `fields()` as `order.customer.labelName`, and sort and filter by those paths, equal to native SQL (R-GEN-43). Tested by `GeneratedNestedJoinExecutionTest.ac_gen_42_*`. |
| AC-GEN-43 | A column set of only nested joined columns keeps each `@Join` field present (R-GEN-43, AC-COL-70). Tested by `GeneratedNestedJoinExecutionTest.ac_gen_43_*`. |
| AC-GEN-44 | Keyset paging, `list` and `export` over the outer root agree row for row with each other and with native SQL (R-GEN-43). Tested by `GeneratedNestedJoinExecutionTest.ac_gen_44_*`. |
| AC-GEN-45 | A nested `@Subtype` column two levels down, in a model with a source join, compiles with the subtype adapter composing the scope instead of refusing a name map (`NestedJoinModelTest.ac_gen_45_*`), and on H2, PostgreSQL and MySQL, with the subtype column left out of the select (a selected `typeOf` over a joined node is `MQ4016`, R-COL-36), the composed scope reads the registered source rows, a missing source row and an absent holder, equal to native SQL (R-GEN-43). Tested by `GeneratedNestedSubtypeJoinTest.ac_gen_45_*`. |
| AC-GEN-46 | A nested entity join anchored on a column of the nested model's own source join is generated with the anchor built in place on the registered source's `root()`, and executes equal to native SQL, following the source row (R-GEN-43). Tested by `NestedJoinModelTest.ac_gen_46_*` and `GeneratedNestedJoinExecutionTest.ac_gen_46_*`. |
| AC-GEN-47 | Entity joins anchored on joins declared before them, through a model column, a to-one `@FilterColumn(entityJoin)` path and a chain of three, generate each join's columns before the next join and register them in declaration order; a nested model's own `@JoinEntity` under `@Join(entityJoin)` (`INNER` under `INNER` included) generates `P_<JOIN>` anchored on the entity join's columns after it. On H2, PostgreSQL and MySQL both match native SQL, with `count` equal to the rows (R-PROC-46, R-PROC-48 rule 5, R-GEN-43, D-215). Tested by `EntityJoinChecksTest.ac_proc_60_an_anchor_on_an_earlier_entity_join_*`, `ac_proc_60_an_inner_join_on_an_inner_join_generates`, `NestedJoinModelTest.ac_gen_47_*` and `GeneratedEntityJoinExecutionTest.ac_gen_47_*`. |
| AC-GEN-48 | A nested model whose second entity join reads its first is registered under the `@Join` prefix in that order, each join followed by its columns, and executes equal to native SQL (R-GEN-43, D-215, D-216). Tested by `NestedJoinModelTest.ac_gen_48_*` and `GeneratedNestedJoinExecutionTest.ac_gen_48_*`. |
| AC-GEN-49 | A nested `@JoinSource` under a `@Join(entityJoin)` naming a column-anchored join generates `P_<JOIN> = SourceJoin.of(...)` over `ColumnField.of(Outer.class, P_TABLE, ...)` `.within(P_TABLE)` after the entity join and its table, its columns from `P_<JOIN>.root()`, a `.source(...)` pair in `P_SCOPE`, and a `query(...)` parameter in D-214's order; the generated model reads the native SQL's rows in content, count, keyset pages and export, every statement creating the source after the entity join and its own entity join (R-GEN-43, R-PROC-48, D-218). Tested by `NestedJoinModelTest.ac_proc_61_ac_gen_49_*` and `GeneratedNestedJoinExecutionTest.ac_gen_49_*`. |
| AC-GEN-50 | A nested model's own `@Join(entityJoin)` under a `@Join` (over an entity join or an attribute join, at any depth) generates `<P>_<FIELD>_TABLE = <P>_<JOIN>.root().named(...).presentBy(Q<Nested>.KEY)` declared after `<P>_<JOIN>` and its parent's joined constants in depth-first order, and mapped through `row.scoped(<P>_SCOPE)` with `.entity(...)` in depth-first order; at runtime on H2, PostgreSQL and MySQL, rows with both levels present, inner missing and outer missing read equal to native SQL (R-GEN-43, D-227). Tested by `EntityJoinBelowJoinModelTest.ac_gen_50_*` (`ac_gen_50_an_entity_join_below_an_entity_join_is_generated_on_its_root`, `ac_gen_50_an_entity_join_below_an_attribute_join_is_generated_on_its_root`, `ac_gen_50_three_levels_of_entity_joins_are_generated_in_declaration_order`) and `GeneratedNestedJoinExecutionTest.ac_gen_50_an_entity_join_below_a_join_reads_through_its_scope`. |
| AC-GEN-51 | A nested `@Join(entityJoin)` field named like its entity join generates its `SelectSet` constant suffixed with `_SET` (`<P>_<JOIN>_SET`) without colliding with the entity join constant `<P>_<JOIN>` or raising `MQ3015` (R-GEN-43, D-227). Tested by `EntityJoinBelowJoinModelTest.ac_gen_51_a_nested_field_named_like_its_entity_join_generates_set_constant_without_collision`. |
| AC-GEN-52 | Goldens without a subtype scope stay byte-identical. Those with one differ only by the forwarded `loadMarks()`. A field writing `offset`, `nth`, `buckets`, `fallback` or `fallbackValue` generates the wither. `QOrder.LINES` is a `ChildProperty<Order>`. All four generated child kinds compile in `loaded`. A child of another model, a lambda and a direct implementation of `ChildProperty` fail to compile (D-290, D-295). |
| AC-GEN-53 | Flat joins retain presence at two levels after narrowing. Sibling paths resolve and sort (D-338). |
| AC-GEN-54 | Selection readers preserve identity through narrowing and distinguish absent, empty and null sets. |
| AC-GEN-55 | Nested indexes resolve lazily. Correlated children stay outside keyed resolution (D-353). |
| AC-GEN-56 | `NULL` read into a primitive field of a class model is `MQ2216`, as itself, from `list`, `page`, `one` and `export` (R-GEN-09, D-378, D-391). Tested by `PrimitiveReadTest.ac_gen_56_*` on H2. |
| AC-GEN-57 | A composite key has `key(...)` in `KEY`'s order and a single key has none; it reads the row with `one`, and a `null` component is refused as `KEY` refuses it (R-GEN-24). Tested by `CompositeKeyMethodTest.ac_gen_57_*` and `FirstPerParentLoadTest.ac_gen_57_*`. |
| AC-GEN-58 | A change set carries the plain `@ValidChanges` and one per distinct set of declared groups, read from fields, getters, superclass and interface members, type arguments, `X.List`, repeated and composed constraints, including a group another processor generates (R-GEN-23). Tested by `ChangeSetGroupsTest` and `RoundDeferralTest`. |
| AC-GEN-59 | A generated class name Java refuses, the model's own qualified name, its change set's or a source class's, is `MQ3015` on the model, bound ones included, and no class is written; a prefix or suffix option with no `=` is treated as absent (R-PROC-04, D-416). |
| AC-GEN-60 | Two annotated models generating one QModel or change set name are `MQ3023` on each, and on the later one when it comes in a later round or was deferred; a deferred model read again is no clash with itself (D-416). |
