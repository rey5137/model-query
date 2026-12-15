package com.rey.modelquery.core;

import jakarta.persistence.criteria.CriteriaBuilder;
import java.util.Map;

/** Same-package access to D-266's reference rendering (R-QA-14). */
public final class DifferentialRenderHooks {

    private DifferentialRenderHooks() {}

    /** A correlated child's lift resolved outside its correlation: {@code MQ1310} (R-FCH-25). */
    public static Class<? extends ModelQueryDefinitionException> escapedChildLift() {
        return JoinContext.ChildLiftOutsideCorrelation.class;
    }

    public static RenderOptions joinParent(RenderOptions options) {
        return options.withChildKeyWithoutJoin(false);
    }

    public static <M> BuiltQuery<M> childQuery(ModelQuery<?, ?, M> query, CriteriaBuilder cb, RenderOptions options,
            ColumnField<?, ?, ?> associationKey, ColumnField<?, ?, ?> parentKey) {
        return query.buildQuery(cb, Phase.MODEL, options, Map.of(), associationKey, parentKey);
    }
}
