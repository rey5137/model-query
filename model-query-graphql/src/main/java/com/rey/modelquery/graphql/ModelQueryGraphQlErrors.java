package com.rey.modelquery.graphql;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.ModelQueryException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.jpa.RequestFilters;
import graphql.ErrorClassification;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.execution.DataFetcherExceptionHandler;
import graphql.execution.DataFetcherExceptionHandlerResult;
import graphql.execution.SimpleDataFetcherExceptionHandler;
import graphql.schema.DataFetchingEnvironment;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Maps Model Query failures to GraphQL errors with a stable MQ code (R-GQL-08). */
@Incubating
public final class ModelQueryGraphQlErrors {

    private enum Classification implements ErrorClassification {
        BAD_REQUEST, INTERNAL_ERROR
    }

    private static final System.Logger LOG = System.getLogger(ModelQueryGraphQlErrors.class.getName());

    private ModelQueryGraphQlErrors() {}

    /**
     * Handles Model Query failures and delegates other failures to graphql-java's default handler (R-GQL-08). A code
     * that is not a request error is logged once at {@code ERROR} with the data fetcher's exception, since the client
     * receives only the code.
     */
    @Incubating
    public static DataFetcherExceptionHandler handler() {
        var fallback = new SimpleDataFetcherExceptionHandler();
        return parameters -> {
            var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
            Throwable cause = parameters.getException();
            while (cause != null && seen.add(cause)) {
                if (cause instanceof ModelQueryException exception) {
                    if (!isRequestCode(exception.code())) {
                        LOG.log(System.Logger.Level.ERROR, exception.code().code() + " at " + parameters.getPath(),
                                parameters.getException());
                    }
                    var error = toError(exception, parameters.getDataFetchingEnvironment());
                    var result = DataFetcherExceptionHandlerResult.newResult(error).build();
                    return CompletableFuture.completedFuture(result);
                }
                cause = cause.getCause();
            }
            return fallback.handleException(parameters);
        };
    }

    /**
     * Maps one exception for a data fetcher or Spring for GraphQL resolver, hiding internal details (R-GQL-08). It
     * logs nothing: a resolver must log the internal codes itself.
     */
    @Incubating
    public static GraphQLError toError(ModelQueryException exception, DataFetchingEnvironment env) {
        var code = exception.code();
        boolean request = isRequestCode(code);
        // graphql-java requires a non-null message even when only the code is public.
        return GraphqlErrorBuilder.newError(env)
                .errorType(request ? Classification.BAD_REQUEST : Classification.INTERNAL_ERROR)
                .message("%s", request ? exception.getMessage() : "")
                .extensions(Map.of("code", code.code()))
                .build();
    }

    private static boolean isRequestCode(MqCode code) {
        return RequestFilters.requestErrors().contains(code) || code == MqCode.MQ1322
                || code == MqCode.MQ1323 || code == MqCode.MQ2208 || code == MqCode.MQ2209;
    }
}
