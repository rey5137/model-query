package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;

/**
 * Raised for an invalid query definition at build or first resolution ({@code MQ1xxx}, or {@code MQ3032} for
 * a hand-written window).
 *
 * @implSpec R-ERR-01, R-ERR-05
 */
@Incubating
public non-sealed class ModelQueryDefinitionException extends ModelQueryException {

    private static final long serialVersionUID = 1L;

    /** Creates an exception whose message is the code followed by {@code detail}. */
    public ModelQueryDefinitionException(MqCode code, String detail) {
        super(code, detail);
    }

    /** Creates an exception whose message is the code followed by {@code detail}, caused by {@code cause}. */
    public ModelQueryDefinitionException(MqCode code, String detail, Throwable cause) {
        super(code, detail, cause);
    }
}
