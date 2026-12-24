package com.rey.modelquery.tck.gql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.KeysetCursorCodec;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.SelectSet;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.graphql.ModelQueryGraphQlErrors;
import com.rey.modelquery.jpa.ModelQueryConfig;
import com.rey.modelquery.jpa.ModelQueryExecutor;
import com.rey.modelquery.jpa.RequestFilters;
import com.rey.modelquery.tck.col.JoinTestSupport;
import com.rey.modelquery.tck.col.OrderEntity;
import com.rey.modelquery.tck.col.OrderStatus;
import com.rey.modelquery.tck.harness.TckDatabase;
import com.rey.modelquery.tck.harness.TckTest;
import graphql.ExceptionWhileDataFetching;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.execution.DataFetcherResult;
import graphql.schema.DataFetcher;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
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

    private record OrderKey(Long id) {}

    @TckTest
    void ac_gql_13_both_error_paths_omit_the_decoded_invalid_enum_name(TckDatabase db) {
        var root = TableField.root(OrderEntity.class);
        var id = ColumnField.of(OrderKey.class, root, "id", Long.class);
        var status = ColumnField.of(OrderKey.class, root, "statusCode", OrderStatus.class);
        var query = ModelQuery.builder(root, row -> new OrderKey(row.get(id)))
                .select(SelectSet.of(id)).primaryKey(PrimaryKey.of(id)).keyset().orderBy(status.asc()).build();
        try (var factory = JoinTestSupport.sessionFactory(db);
                var session = factory.openSession()) {
            var executor = ModelQueryExecutor.create(session, OrderEntity.class, ModelQueryConfig.defaults());
            var first = executor.page(query, KeysetSpec.first(1));
            var valid = KeysetSpec.after(first.nextCursor().orElseThrow(), 1);
            String token = "untrusted\n\u0001" + "x".repeat(1024);
            var values = valid.values();
            values[0] = token;
            String cursor = KeysetCursorCodec.encode(valid.fingerprint(), values);
            var malformed = KeysetSpec.after(cursor, 1);
            assertThat(malformed.values()[0]).isEqualTo(token);
            var failure = assertThrows(ModelQueryExecutionException.class, () -> executor.page(query, malformed));
            assertThat(failure.code()).isEqualTo(MqCode.MQ2208);
            assertThat(failure.getMessage()).contains("is not a valid OrderStatus name")
                    .doesNotContain("untrusted", "\n", "\u0001", "xxx");
            check(failure, "BAD_REQUEST", failure.getMessage());
        }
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
    void ac_flt_44_a_reserved_filter_name_is_not_a_client_error() {
        check(new ModelQueryDefinitionException(MqCode.MQ1324, "private filter name"), "INTERNAL_ERROR", "");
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

    private static List<LogRecord> logged(Runnable request) {
        var records = new ArrayList<LogRecord>();
        var capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        var logger = Logger.getLogger(ModelQueryGraphQlErrors.class.getName());
        logger.addHandler(capture);
        logger.setUseParentHandlers(false);
        try {
            request.run();
        } finally {
            logger.removeHandler(capture);
            logger.setUseParentHandlers(true);
        }
        return records;
    }

    @Test
    void ac_gql_21_an_internal_failure_is_logged_once_with_the_fetchers_exception() {
        var failure = new ModelQueryExecutionException(MqCode.MQ2210, "private column name");
        var wrapper = new IllegalStateException(new RuntimeException(failure));
        for (RuntimeException raised : List.of(failure, wrapper)) {
            var records = logged(() -> execute(env -> {
                throw raised;
            }));
            assertThat(records).singleElement().satisfies(record -> {
                assertThat(record.getLevel()).isEqualTo(Level.SEVERE);
                assertThat(record.getMessage()).contains("MQ2210", "/items");
                assertThat(record.getThrown()).isSameAs(raised);
            });
        }
    }

    @Test
    void ac_gql_21_request_codes_and_to_error_log_nothing() {
        var request = new ModelQueryDefinitionException(MqCode.MQ1323, "selected field");
        var internal = new ModelQueryExecutionException(MqCode.MQ2210, "private column name");
        assertThat(logged(() -> execute(env -> {
            throw request;
        }))).isEmpty();
        assertThat(logged(() -> execute(env -> DataFetcherResult.newResult()
                .error(ModelQueryGraphQlErrors.toError(internal, env)).build()))).isEmpty();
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
