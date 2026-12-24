package com.rey.modelquery.tck.gql.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.graphql.GraphQlModel;
import com.rey.modelquery.graphql.ModelQueryGraphQlErrors;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderItemEntity;
import com.rey.modelquery.tck.gql.GqlLine;
import com.rey.modelquery.tck.gql.QGqlLine;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import graphql.GraphQL;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.graphql.execution.DataFetcherExceptionResolver;
import org.springframework.graphql.execution.DefaultExecutionGraphQlService;
import org.springframework.graphql.execution.GraphQlSource;
import org.springframework.graphql.support.DefaultExecutionGraphQlRequest;

class GqlSpringParityTest {
    private static final String SDL = """
            type Query { lines: [Line!]!, page(first: Int, last: Int): Connection }
            type Connection { edges: [Edge!]! }
            type Edge { node: Line! }
            type Line { id: ID!, sku: String! }
            """;
    private static final String DOCUMENT = """
            {
              lines { id sku }
              page(last: 1) { edges { node { id } } }
              invalid: page(first: 2, last: 1) { edges { node { id } } }
            }
            """;

    @TckTest
    void ac_gql_14_same_fetchers_return_identical_data_and_errors(TckDatabase db) {
        try (var factory = JoinTestSupport.sessionFactory(db);
                var session = factory.openSession()) {
            var executor = ModelQueryExecutor.create(session, OrderItemEntity.class, ModelQueryConfig.defaults());
            GraphQlModel<OrderItemEntity, Long, GqlLine> model = GraphQlModel.of("Line", QGqlLine.fields());
            var list = QGqlLine.query().select(QGqlLine.ALL).where(f -> f.eq(QGqlLine.ID, 1L)).build();
            var page = QGqlLine.query().select(QGqlLine.ALL).where(f -> f.lte(QGqlLine.ID, 3L))
                    .keyset().orderBy(QGqlLine.ID.asc()).build();
            var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type
                    .dataFetcher("lines", env -> executor.list(model.select(env, list), Limit.unlimited()))
                    .dataFetcher("page", env -> model.connection(env, executor, page, 100))).build();
            var schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring);
            var plain = GraphQL.newGraphQL(schema).defaultDataFetcherExceptionHandler(ModelQueryGraphQlErrors.handler())
                    .build().execute(DOCUMENT);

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

            Map<String, Object> data = plain.getData();
            assertThat((List<?>) data.get("lines")).hasSize(1);
            assertThat(data.get("page")).isEqualTo(Map.of("edges", List.of(Map.of("node", Map.of("id", "3")))));
            assertThat(data).isEqualTo(spring.getData());
            assertThat(plain.getErrors()).singleElement().satisfies(error -> {
                assertThat(error.getExtensions()).containsEntry("code", "MQ1322");
                assertThat(spring.getErrors()).singleElement().satisfies(other -> {
                    assertThat(other.getMessage()).isEqualTo(error.getMessage());
                    assertThat(other.getExtensions()).containsEntry("code", "MQ1322");
                });
            });
        }
    }
}
