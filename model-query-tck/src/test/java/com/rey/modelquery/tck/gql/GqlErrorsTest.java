package com.rey.modelquery.tck.gql;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.graphql.ModelQueryGraphQlErrors;
import com.rey.modelquery.jpa.RequestFilters;
import graphql.ExceptionWhileDataFetching;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.execution.DataFetcherResult;
import graphql.schema.DataFetcher;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

class GqlErrorsTest {

    private static GraphQLError execute(DataFetcher<?> fetcher) {
        var registry = new SchemaParser().parse("type Query { lines: String }");
        var wiring = RuntimeWiring.newRuntimeWiring().type("Query", type -> type.dataFetcher("lines", fetcher));
        var schema = new SchemaGenerator().makeExecutableSchema(registry, wiring.build());
        var graph = GraphQL.newGraphQL(schema)
                .defaultDataFetcherExceptionHandler(ModelQueryGraphQlErrors.handler()).build();
        var result = graph.execute("{ items: lines }");
        assertThat(result.getErrors()).hasSize(1);
        return result.getErrors().get(0);
    }

    private static void check(ModelQueryException failure, String classification, String message) {
        var handled = execute(env -> {
            throw failure;
        });
        var resolved = execute(env -> DataFetcherResult.newResult()
                .error(ModelQueryGraphQlErrors.toError(failure, env)).build());
        assertThat(handled.toSpecification()).isEqualTo(resolved.toSpecification());
        assertThat(handled.getPath()).containsExactly("items");
        assertThat(handled.getLocations()).hasSize(1);
        assertThat(handled.getMessage()).isEqualTo(message);
        assertThat(handled.getErrorType().toString()).isEqualTo(classification);
        assertThat(handled.toSpecification()).containsEntry("extensions",
                Map.of("code", failure.code().code(), "classification", classification));
    }

    @Test
    void ac_gql_13_each_request_code_exposes_the_message_and_code() {
        var codes = EnumSet.copyOf(RequestFilters.requestErrors());
        codes.addAll(List.of(MqCode.MQ1322, MqCode.MQ1323, MqCode.MQ2208, MqCode.MQ2209));
        for (var code : codes) {
            ModelQueryException failure = code == MqCode.MQ2208 || code == MqCode.MQ2209
                    ? new ModelQueryExecutionException(code, "bad cursor")
                    : new ModelQueryDefinitionException(code, "bad input %s");
            check(failure, "BAD_REQUEST", failure.getMessage());
        }
    }

    @Test
    void ac_gql_13_filter_messages_keep_the_binders_input_limit_and_escaping() {
        var filters = RequestFilters.over(QGqlLine.fields(), RequestFilters.ValueConverter.standard());
        var error = execute(env -> filters.bind(Map.of("x\n" + "a".repeat(62) + "suffix", List.of("1"))));
        assertThat(error.getErrorType().toString()).isEqualTo("BAD_REQUEST");
        assertThat(error.getExtensions()).containsEntry("code", "MQ1318");
        assertThat(error.getMessage()).contains("x\\u000a" + "a".repeat(62)).doesNotContain("suffix", "\n");
    }

    @Test
    void ac_gql_13_internal_failures_hide_the_message_even_from_async_fetchers() {
        var failure = new ModelQueryExecutionException(MqCode.MQ2210, "private column name");
        check(failure, "INTERNAL_ERROR", "");
        assertHidden(execute(env -> CompletableFuture.failedFuture(new CompletionException(failure))));
    }

    @Test
    void ac_gql_13_execution_exception_from_future_get_hides_the_internal_message() {
        var failure = new ModelQueryExecutionException(MqCode.MQ2210, "private column name");
        assertHidden(execute(env -> CompletableFuture.failedFuture(failure).get()));
    }

    @Test
    void ac_gql_13_plain_wrappers_hide_the_internal_message() {
        var failure = new ModelQueryExecutionException(MqCode.MQ2210, "private column name");
        assertHidden(execute(env -> {
            throw new IllegalStateException(new RuntimeException(failure));
        }));
    }

    private static void assertHidden(GraphQLError error) {
        assertThat(error.getErrorType().toString()).isEqualTo("INTERNAL_ERROR");
        assertThat(error.getExtensions()).containsEntry("code", "MQ2210");
        assertThat(error.getMessage()).isEmpty();
        assertThat(error.toSpecification().toString()).doesNotContain("private column name");
    }

    @Test
    void ac_gql_13_cyclic_causes_without_a_model_query_failure_delegate_to_the_default_handler() {
        var failure = new IllegalStateException("unrelated");
        failure.initCause(new RuntimeException(failure));
        var error = execute(env -> {
            throw failure;
        });
        assertThat(error).isInstanceOfSatisfying(ExceptionWhileDataFetching.class,
                e -> assertThat(e.getException()).isSameAs(failure));
    }

    @Test
    void ac_gql_13_other_failures_use_the_default_handler() {
        var failure = new IllegalArgumentException("unrelated");
        var error = execute(env -> {
            throw failure;
        });
        assertThat(error).isInstanceOfSatisfying(ExceptionWhileDataFetching.class,
                e -> assertThat(e.getException()).isSameAs(failure));
    }
}
