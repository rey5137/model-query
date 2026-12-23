package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One window definition at render time: the function, its argument ({@code null} for a ranking function), the
 * partition terms, the order terms and the frame (R-SRC-04, R-PROC-36). Built by {@link WindowField} from a source
 * model's constants and handed to {@link SourceRenderer#window} or {@link SourceRenderer#extendedWindow} to render
 * the provider's {@code OVER (...)} clause (D-293).
 *
 * @param function the window function
 * @param argument the expression the function reads, or {@code null} for a ranking function
 * @param partitionBy the expressions that split the rows, in order; empty for one partition
 * @param orderBy the order terms, in order; empty for an unordered window
 * @param frame the frame, or {@link WindowFrame#NONE} for the database's default
 * @param term the offset, bucket count or position, zero for none
 * @param fallback the LAG or LEAD default expression, null for none
 * @implSpec R-SRC-04, R-PROC-36
 */
@EngineFacing
@Incubating
public record WindowSpec(WindowFunction function, Expression<?> argument, List<Expression<?>> partitionBy,
        List<Order> orderBy, WindowFrame frame, @Incubating int term, @Incubating Expression<?> fallback) {

    /** Validates the components. */
    @Incubating
    public WindowSpec {
        Objects.requireNonNull(function, "function");
        partitionBy = List.copyOf(partitionBy);
        orderBy = List.copyOf(orderBy);
        Objects.requireNonNull(frame, "frame");
        boolean ranking = switch (function) {
            case ROW_NUMBER, RANK, DENSE_RANK, NTILE, PERCENT_RANK, CUME_DIST -> true;
            default -> false;
        };
        boolean offset = function == WindowFunction.LAG || function == WindowFunction.LEAD;
        boolean indexed = offset || function == WindowFunction.NTILE || function == WindowFunction.NTH_VALUE;
        if (ranking != (argument == null)) {
            throw new IllegalArgumentException(function + (ranking ? " takes no argument" : " needs an argument"));
        }
        if (indexed ? term < 1 : term != 0) {
            throw new IllegalArgumentException(function + ": invalid integer term " + term);
        }
        if (!offset && fallback != null) {
            throw new IllegalArgumentException(function + " takes no fallback");
        }
        if (ranking || offset) {
            if (frame != WindowFrame.NONE) {
                throw new IllegalArgumentException(function + " takes no frame");
            }
        } else if (function == WindowFunction.FIRST_VALUE || function == WindowFunction.LAST_VALUE
                || function == WindowFunction.NTH_VALUE) {
            if (!frame.name().startsWith("ROWS_")) {
                throw new IllegalArgumentException(function + " requires a ROWS frame");
            }
        } else if (!orderBy.isEmpty() && frame == WindowFrame.NONE) {
            throw new IllegalArgumentException(function + " needs an explicit frame with orderBy");
        }
    }

    /**
     * Whether the window's order must be made total before it runs, so that every run of the source gives a row the
     * same value (R-SRC-04): {@code ROW_NUMBER}, {@code LAG}, {@code LEAD}, {@code FIRST_VALUE}, {@code LAST_VALUE},
     * {@code NTILE}, {@code NTH_VALUE} and an aggregate over a {@code ROWS} frame. Peer ranks and an aggregate over a
     * {@code RANGE} frame or no frame are deterministic as written, and keep their order unchanged: appending the key
     * would turn {@code RANK} into {@code ROW_NUMBER}.
     */
    public boolean orderSensitive() {
        return orderSensitive(function, frame);
    }

    /** {@link #orderSensitive()} of a window that is not resolved yet. */
    static boolean orderSensitive(WindowFunction function, WindowFrame frame) {
        return switch (function) {
            case ROW_NUMBER, LAG, LEAD, FIRST_VALUE, LAST_VALUE, NTILE, NTH_VALUE -> true;
            case RANK, DENSE_RANK, PERCENT_RANK, CUME_DIST -> false;
            case SUM, AVG, MIN, MAX, COUNT -> switch (frame) {
                case ROWS_UNBOUNDED_PRECEDING_TO_CURRENT_ROW,
                        ROWS_UNBOUNDED_PRECEDING_TO_UNBOUNDED_FOLLOWING,
                        ROWS_CURRENT_ROW_TO_UNBOUNDED_FOLLOWING -> true;
                case NONE, RANGE_UNBOUNDED_PRECEDING_TO_CURRENT_ROW,
                        RANGE_UNBOUNDED_PRECEDING_TO_UNBOUNDED_FOLLOWING -> false;
            };
        };
    }

    /** A renderer written before D-293 could silently omit an offset or fallback through the original hook. */
    Expression<?> render(CriteriaBuilder cb, SourceRenderer renderer) {
        boolean extended = switch (function) {
            case NTILE, PERCENT_RANK, CUME_DIST, NTH_VALUE -> true;
            case LAG, LEAD -> term != 1 || fallback != null;
            case ROW_NUMBER, RANK, DENSE_RANK, FIRST_VALUE, LAST_VALUE, SUM, AVG, MIN, MAX, COUNT -> false;
        };
        return extended ? renderer.extendedWindow(cb, this) : renderer.window(cb, this);
    }

    /** A copy with {@code extra} appended after the declared order terms (R-SRC-04). */
    public WindowSpec withOrder(List<Order> extra) {
        var all = new ArrayList<>(orderBy);
        all.addAll(extra);
        return new WindowSpec(function, argument, partitionBy, all, frame, term, fallback);
    }
}
