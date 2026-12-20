package com.rey.modelquery.jpa;

import com.rey.modelquery.core.BuiltQuery;
import com.rey.modelquery.core.DifferentialRenderHooks;
import com.rey.modelquery.core.RenderOptions;
import jakarta.persistence.Tuple;
import java.lang.StackWalker.StackFrame;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Objects;
import java.util.function.UnaryOperator;

/** Same-package access to the executor's reference paths (R-QA-14). */
public final class DifferentialHooks {

    public enum Reference {
        INLINE_COUNT, GROUPED_COUNT, FLAT_AND_DIRECT_MAPPING, PRIMARY_KEY_FIRST, KEY_GROUPS, CHILD_KEY_WITHOUT_JOIN,
        KEY_JOIN_PROOF, CORRELATED_CHILD, FIRST_PER_PARENT
    }

    public enum Mapping {
        FLAT_LIST, DIRECT_FETCH, GENERAL_LIST, DIRECT_STREAM, GENERAL_STREAM, DIRECT_CHILD, RETAINED_CHILD
    }

    private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private DifferentialHooks() {}

    public static <E> ModelQueryExecutor<E> reference(ModelQueryExecutor<E> executor, Reference... references) {
        var disabled = EnumSet.noneOf(Reference.class);
        disabled.addAll(Arrays.asList(references));
        UnaryOperator<RenderOptions> renderOptions = disabled.contains(Reference.CHILD_KEY_WITHOUT_JOIN)
                ? DifferentialRenderHooks::joinParent : UnaryOperator.identity();
        return ((DefaultModelQueryExecutor<E>) executor).withSwitches(new EngineSwitches(
                !disabled.contains(Reference.INLINE_COUNT), !disabled.contains(Reference.GROUPED_COUNT),
                !disabled.contains(Reference.FLAT_AND_DIRECT_MAPPING), !disabled.contains(Reference.PRIMARY_KEY_FIRST),
                !disabled.contains(Reference.KEY_GROUPS), !disabled.contains(Reference.KEY_JOIN_PROOF),
                !disabled.contains(Reference.CORRELATED_CHILD), !disabled.contains(Reference.FIRST_PER_PARENT)),
                renderOptions);
    }

    /** Called by the row mapper itself, after the executor has entered the mapping path. */
    public static Mapping mappingInProgress() {
        return STACK.walk(frames -> frames.map(DifferentialHooks::mappingFrame).filter(Objects::nonNull)
                .findFirst().orElseThrow());
    }

    private static Mapping mappingFrame(StackFrame frame) {
        if (frame.getDeclaringClass() == BuiltQuery.class && frame.getMethodName().equals("map")
                && frame.getMethodType().parameterType(0) == Tuple.class) {
            return Mapping.DIRECT_STREAM;
        }
        if (frame.getDeclaringClass() == DefaultModelQueryExecutor.class) {
            return switch (frame.getMethodName()) {
                case "mapFlat" -> Mapping.FLAT_LIST;
                case "mapFetch" -> Mapping.DIRECT_FETCH;
                case "mapAll" -> Mapping.GENERAL_LIST;
                case "streamInCall" -> Mapping.GENERAL_STREAM;
                default -> null;
            };
        }
        if (frame.getDeclaringClass().getEnclosingClass() == DefaultModelQueryExecutor.class
                && frame.getDeclaringClass().getSimpleName().equals("ChildRounds")) {
            return switch (frame.getMethodName()) {
                case "retainChild" -> Mapping.RETAINED_CHILD;
                case "read" -> Mapping.DIRECT_CHILD;
                default -> null;
            };
        }
        return null;
    }
}
