package com.rey.modelquery.spring.data;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.FieldIndex;
import com.rey.modelquery.core.Filters;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.jpa.RequestFilters;
import java.util.Objects;
import java.util.function.UnaryOperator;
import org.springframework.core.convert.ConversionService;
import org.springframework.data.jpa.domain.Specification;

/**
 * Adapts request parameters and Spring Data specifications to filter terms. Both specification modes pass
 * {@code query == null}, so calling
 * {@code query.distinct(...)} or {@code query.subquery(...)} throws at the call site in the specification.
 *
 * @implSpec R-SPR-21, R-SPR-22, R-SPR-23
 */
@Incubating
public final class SpringFilters {
    private SpringFilters() {}

    /**
     * Binds allowed fields through Spring conversion, reserving {@code page}, {@code size} and {@code sort}.
     * Use {@link RequestFilters#reserving(String...)} to replace these names for a custom pageable resolver.
     *
     * @implSpec R-SPR-23
     */
    @Incubating
    public static <M> RequestFilters<M> request(FieldIndex<M> allowed, ConversionService conversion) {
        Objects.requireNonNull(allowed, "allowed");
        Objects.requireNonNull(conversion, "conversion");
        return RequestFilters.over(allowed, (raw, type) -> conversion.convert(raw, type))
                .reserving("page", "size", "sort");
    }

    /**
     * Isolates a specification using the table description as its label. As with
     * {@link #spec(String, TableField, Specification)}, build the same predicate on every render. Snapshot
     * mutable inputs and the time before execution. Depending on the call count can skip or repeat rows.
     *
     * @implSpec R-SPR-21
     */
    public static <M, E> UnaryOperator<Filters<M>> spec(TableField<E, E> root, Specification<E> spec) {
        return spec(Objects.requireNonNull(root, "root").describe(), root, spec);
    }

    /**
     * Renders the specification inside a correlated EXISTS with {@code query == null}.
     * Use {@code Specification.not} inside the term to preserve SQL negation for UNKNOWN.
     *
     * <p>One operation can call the specification several times. Build the same predicate on every render.
     * Snapshot mutable inputs and the current time before execution. Depending on the invocation count or
     * changing the predicate between pages can skip or repeat rows.
     *
     * @implSpec R-SPR-21
     */
    public static <M, E> UnaryOperator<Filters<M>> spec(String label, TableField<E, E> root, Specification<E> spec) {
        checkLabel(label);
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(spec, "spec");
        return f -> f.isolated("spring-specification:" + label, root, (r, cb) -> spec.toPredicate(r, null, cb));
    }

    /**
     * Renders on the statement root with {@code query == null}. As with {@link Filters#add}, callers must
     * prevent joins from duplicating rows, inflating totals or losing rows from another OR operand.
     *
     * <p>One operation can call the specification several times. Build the same predicate on every render.
     * Snapshot mutable inputs and the current time before execution. Depending on the invocation count or
     * changing the predicate between pages can skip or repeat rows.
     *
     * @implSpec R-SPR-22
     */
    public static <M, E> UnaryOperator<Filters<M>> direct(String label, TableField<E, E> root, Specification<E> spec) {
        checkLabel(label);
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(spec, "spec");
        return f -> f.add(label, (ctx, cb) -> spec.toPredicate(ctx.ownRoot(root), null, cb));
    }

    private static void checkLabel(String label) {
        if (label == null || label.isBlank()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1301,
                    "SpringFilters received a " + (label == null ? "null" : "blank") + " label");
        }
    }
}
