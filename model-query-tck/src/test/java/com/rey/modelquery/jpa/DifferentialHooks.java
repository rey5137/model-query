package com.rey.modelquery.jpa;

import com.rey.modelquery.core.ModelQuery;
import java.util.Arrays;
import java.util.EnumSet;

/** Same-package access to the RFC 0029 spike's per-executor reference paths. */
public final class DifferentialHooks {

    public enum Reference {
        INLINE_COUNT, GROUPED_COUNT, FLAT_AND_DIRECT_MAPPING, PRIMARY_KEY_FIRST, KEY_GROUPS
    }

    private DifferentialHooks() {}

    public static <E> ModelQueryExecutor<E> reference(ModelQueryExecutor<E> executor, Reference... references) {
        var disabled = EnumSet.noneOf(Reference.class);
        disabled.addAll(Arrays.asList(references));
        return ((DefaultModelQueryExecutor<E>) executor).withSwitches(new EngineSwitches(
                !disabled.contains(Reference.INLINE_COUNT), !disabled.contains(Reference.GROUPED_COUNT),
                !disabled.contains(Reference.FLAT_AND_DIRECT_MAPPING),
                !disabled.contains(Reference.PRIMARY_KEY_FIRST), !disabled.contains(Reference.KEY_GROUPS)));
    }

    public static boolean flatMapping(ModelQueryExecutor<?> executor, ModelQuery<?, ?, ?> query) {
        return ((DefaultModelQueryExecutor<?>) executor).flatMapping(query);
    }

    public static boolean directMapping(ModelQueryExecutor<?> executor) {
        return ((DefaultModelQueryExecutor<?>) executor).directMapping();
    }
}
