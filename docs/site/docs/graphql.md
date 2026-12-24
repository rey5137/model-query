# GraphQL

Add `io.github.rey5137:model-query-graphql` to a JPA application using graphql-java 26.x.
The adapter is `@Incubating`. You own the schema and the application query. The adapter reads the
selection set to decide which columns and children to fetch.

Run `./mvnw -q -pl samples/graphql -am package -DskipTests -Prun-graphql` from the repository root.
The H2 shop prints five orders with their items and a separate page containing the last order, ID 5.
See `samples/graphql/src/main/java/com/rey/modelquery/sample/graphql/GraphQlShop.java` for the SDL and wiring.

## Map and check the schema

Start with the SDL object name and the generated field index. On both stacks, pass the generated child field
to `child`. Its element type must match the mapping at compile time. Use the same constant in the application
fetch plan so the fields compare equal. The shop maps `Order.items: [Item!]!` as follows.

```java
var model = GraphQlModel.<OrderEntity, Long, OrderWithItems>of("Order", QOrderWithItems.fields())
        .child(QOrderWithItems.ITEMS, GraphQlModel.of("Item", QItemView.fields()));
```

Mappings are immutable. Keep the return value of `child` or `scalar`. For example, if the schema declares
a custom decimal scalar, use `model.scalar(BigDecimal.class, "Decimal")` and register the scalar implementation
in graphql-java. Built-in pairs include Java `Long` for `ID` and `Integer` for `Int`.

Call `model.check(schema)` at startup after building the executable schema. It collects mismatches in one
`MQ4020`, including a child field missing from or different from the indexed field of that name.
An SDL enum matches a Java enum of the same simple name only when it declares every Java constant. It may declare
more values. The diagnostic names the missing constants.

Map a to-one relationship as a nullable join with a presence key. A to-one child, a connection
over a child and child arguments other than `first` are unsupported. Unmappable selections fail with
`MQ1323` before SQL. Check column nullability separately.

## Wire the same fetchers on both stacks

These excerpts use the line model and SDL in `GqlSpringParityTest` under
`model-query-tck/src/test/java/com/rey/modelquery/tck/gql/spring/`. Its `list` query restricts results to ID 1.
Its keyset query `page` orders IDs 1 through 3 ascending. The request asks for the last line and includes
an invalid page to exercise the error handler. Use a request-scoped executor with a live entity manager.

=== "graphql-java"

    ```java
    GraphQlModel<OrderItemEntity, Long, GqlLine> model = GraphQlModel.of("Line", QGqlLine.fields());
    var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type
            .dataFetcher("lines", env -> executor.list(model.select(env, list), Limit.unlimited()))
            .dataFetcher("page", env -> model.connection(env, executor, page, 100))).build();
    var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring);
    var plain = GraphQL.newGraphQL(schema).defaultDataFetcherExceptionHandler(ModelQueryGraphQlErrors.handler())
            .build().execute(DOCUMENT);
    ```

=== "Spring for GraphQL"

    ```java
    GraphQlModel<OrderItemEntity, Long, GqlLine> model = GraphQlModel.of("Line", QGqlLine.fields());
    var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type
            .dataFetcher("lines", env -> executor.list(model.select(env, list), Limit.unlimited()))
            .dataFetcher("page", env -> model.connection(env, executor, page, 100))).build();
    var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring);
    var resolver = DataFetcherExceptionResolver.forSingleError((ex, env) -> {
        if (!(ex instanceof ModelQueryException mq)) {
            return null;
        }
        var error = ModelQueryGraphQlErrors.toError(mq, env);
        // toError logs nothing, and the client gets only the code of an internal error.
        if ("INTERNAL_ERROR".equals(error.getErrorType().toString())) {
            System.getLogger("graphql").log(System.Logger.Level.ERROR,
                    mq.code().code() + " at " + env.getExecutionStepInfo().getPath(), ex);
        }
        return error;
    });
    var source = GraphQlSource.builder(schema).exceptionResolvers(List.of(resolver)).build();
    var service = new DefaultExecutionGraphQlService(source);
    var request = new DefaultExecutionGraphQlRequest(DOCUMENT, null, Map.of(), Map.of(), "1", Locale.ROOT);
    var spring = service.execute(request).block(Duration.ofSeconds(10)).getExecutionResult();
    ```

The blocking call above is for the test. A Spring application can return the service's reactive result.

## Which application restrictions apply

Both `select` and `connection` keep the root query's filters, order, grouping, locking and source.
Repeated selections and aliases merge. GraphQL chooses the columns and loads, and the engine adds required keys.

- For a selected child already in the application plan, its filters, order and bounds still apply. This repeats
  at every level. Selecting `items { id }` cannot bring back an item excluded by the application's item filter.
- For a selected child absent from the plan, the mapping loads it with default settings. Include every child
  that needs a visibility filter in the application plan. Selected value collections keep their application bounds.
- Unselected loads do not run. GraphQL cannot select correlated children or maps.
- An explicit `FetchPlan.join` or enricher anywhere in the application plan gives `MQ1323` before SQL because
  it may read omitted columns. You can still select nested properties mapped with `@Join`.

## Limit items per order

Declare `items(first: Int): [Item!]!` on `Order`. Both stacks use the same selection. Each order gets up to
three items in the child query's order. Nested lists can have their own limits.

=== "graphql-java"

    ```graphql
    { orders { items(first: 3) { id } } }
    ```

=== "Spring for GraphQL"

    ```graphql
    { orders { items(first: 3) { id } } }
    ```

A smaller application `firstPerParent` wins quietly. With `maxPerParent(5)`, requesting three replaces the
maximum with a cap of three. Requesting six fails with `MQ1323` before SQL. So do nonpositive limits and
aliases that disagree on the limit, including one alias omitting it when the other supplies a cap.

Omitting `first` uses the schema default if declared. Otherwise omission and explicit `null` keep the application
bound. Use `first: Int!` to require a non-null limit. Startup checks report any other child argument in `MQ4020`.

## Page in either direction

Give `connection` a keyset query with a stable order and a maximum page size. Request exactly one size
from 1 through that maximum, capped at `Integer.MAX_VALUE - 1`. Invalid combinations and sizes give `MQ1322`.

| Request | Where the page starts |
|---|---|
| `first: 10` | Beginning of the result |
| `first: 10, after: $end` | After the previous page's `endCursor` |
| `last: 10` | Final ten rows, in query order, without a boundary |
| `last: 10, before: $start` | Ten rows immediately preceding `startCursor` |

A connection reads only `edges`, `pageInfo`, `totalCount` and, under `edges`, `cursor` and `node`. Selecting
any other field there, such as `nodes`, gives `MQ1323` before SQL, even when that field has its own data fetcher.
An argument of another scalar type, such as `first: Long`, gives `MQ1322`.

Treat cursors as opaque. A malformed cursor gives `MQ2208` and a cursor for another order gives `MQ2209`.
A number in a request filter or a cursor may have at most 1,000 digits and a scale from -1,000 to 1,000.
The adapter encodes row cursors only when you select `edges { cursor }`, `pageInfo { startCursor }` or
`pageInfo { endCursor }`. Selecting only nodes and page flags skips that work. Both ends are null for an
empty page. Selecting `totalCount` runs a separate count over the filtered query.

## Keep tenant filters in the application

Declare a typed `where` input in SDL. Build `RequestFilters.over(allowed, converter)` with an index of
client-visible fields. Keep tenant identity outside that index. Pass the coerced input map to
`binder.bindValues(input)` and apply the result inside the application's predicate, for example
`f.eq(TENANT_ID, tenantId).apply(binder.bindValues(input))`. The client tree forms one group, so even
a top-level `or` stays inside the tenant restriction. With no input, keep the tenant predicate alone.
See `RequestFiltersTest` for both branch orders and typed values.

## Handle errors

The plain handler and Spring resolver above put the MQ code in `extensions.code`. Request filter errors,
`MQ1322`, `MQ1323`, `MQ2208` and `MQ2209` produce `BAD_REQUEST` with a client message. Other MQ exceptions
produce `INTERNAL_ERROR` with only the code. Leave unrelated exceptions to the framework.

The handler logs each internal error once at `ERROR`, through `System.Logger` under the name
`com.rey.modelquery.graphql.ModelQueryGraphQlErrors`, with the code, the field's result path and the exception.
`toError` logs nothing, so a Spring resolver must log internal errors itself, as the example above does.
