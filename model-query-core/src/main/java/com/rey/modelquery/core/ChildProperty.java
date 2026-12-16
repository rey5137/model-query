package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;

/**
 * A keyed, correlated, value or map child of model {@code M} (R-GEN-29).
 *
 * @param <M> the parent model
 */
@Incubating
public sealed interface ChildProperty<M> permits ChildField, CorrelatedChildField, ValueChildField, MapChildField {

    /** The name of the child property on the parent model (R-COL-22). */
    @Incubating
    String name();
}
