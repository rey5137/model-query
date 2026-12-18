package com.rey.modelquery.sample.graphql;

import com.rey.modelquery.core.Limit;
import com.rey.modelquery.graphql.GraphQlModel;
import com.rey.modelquery.graphql.ModelQueryGraphQlErrors;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.sample.plainjpa.OrderEntity;
import com.rey.modelquery.sample.plainjpa.OrderWithItems;
import com.rey.modelquery.sample.plainjpa.QItemView;
import com.rey.modelquery.sample.plainjpa.QOrderWithItems;
import com.rey.modelquery.sample.plainjpa.ShopTour;
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;

/** A local GraphQL request over the plain JPA shop. */
public final class GraphQlShop {
    private static final String SDL = """
            type Query { orders: [Order!]!, page(first: Int, after: String, last: Int, before: String): Connection }
            type Order { id: ID!, status: String!, items: [Item!]! }
            type Item { id: ID!, sku: String!, quantity: Int! }
            type Connection { edges: [Edge!]!, pageInfo: PageInfo!, totalCount: Int }
            type Edge { cursor: String!, node: Order! }
            type PageInfo {
              hasNextPage: Boolean!
              hasPreviousPage: Boolean!
              startCursor: String
              endCursor: String
            }
            """;

    private GraphQlShop() {
    }

    public static void main(String[] args) {
        System.out.println(run().toSpecification());
    }

    static ExecutionResult run() {
        try (var factory = ShopTour.sessionFactory("graphql");
                var session = factory.openSession()) {
            ShopTour.seed(session);
            var executor = ModelQueryExecutor.create(session, OrderEntity.class, ModelQueryConfig.defaults());
            var model = GraphQlModel.<OrderEntity, Long, OrderWithItems>of("Order", QOrderWithItems.fields())
                    .child(QOrderWithItems.ITEMS, GraphQlModel.of("Item", QItemView.fields()));
            var list = QOrderWithItems.query().select(QOrderWithItems.ALL).orderBy(QOrderWithItems.ID.asc()).build();
            var page = QOrderWithItems.query().select(QOrderWithItems.ALL).keyset()
                    .orderBy(QOrderWithItems.ID.asc()).build();
            var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type
                    .dataFetcher("orders", env -> executor.list(model.select(env, list), Limit.unlimited()))
                    .dataFetcher("page", env -> model.connection(env, executor, page, 20))).build();
            var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring);
            model.check(schema);
            return GraphQL.newGraphQL(schema).defaultDataFetcherExceptionHandler(ModelQueryGraphQlErrors.handler())
                    .build().execute("""
                            {
                              orders { id items { sku } }
                              page(last: 1) { edges { node { id } } pageInfo { endCursor } totalCount }
                            }
                            """);
        }
    }
}
