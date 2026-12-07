package com.rey.modelquery.core;

import jakarta.persistence.criteria.CriteriaBuilder;
import java.util.Map;

/** Same-package access to D-266's reference rendering for the RFC 0029 spike. */
public final class DifferentialRenderHooks {

    private DifferentialRenderHooks() {}

    public static RenderOptions joinParent(RenderOptions options) {
        return options.withChildKeyWithoutJoin(false);
    }

    public static <M> BuiltQuery<M> childQuery(ModelQuery<?, ?, M> query, CriteriaBuilder cb, RenderOptions options,
            ColumnField<?, ?, ?> associationKey, ColumnField<?, ?, ?> parentKey) {
        return query.buildQuery(cb, Phase.MODEL, options, Map.of(), associationKey, parentKey);
    }
}
