package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.util.Objects;
import java.util.Optional;

/**
 * The enclosing query's vocabulary, handed to the correlation of a correlated {@code exists} so a filter on the
 * sub-select can read a column of the outer root or a to-one path (R-FLT-17). Built by the DSL only; an application
 * never constructs one.
 *
 * <p>{@link #column(ColumnField)} lifts an outer column into the sub-select's vocabulary, so it goes wherever a
 * column of {@code S} goes, {@code or} and {@code not} mix inner and outer conditions, and a nested
 * {@code exists(path, ...)} inside the correlation may use it. A lifted column may sit on the outer root or a to-one
 * path below it; a path crossing a to-many join raises {@code MQ1311} at first resolution. The outer context resolves
 * the path, and the sub-query correlates that root or join (R-FLT-27, D-150).
 *
 * @param <M> the outer query's model
 * @param <S> the sub-select's inner vocabulary
 * @implSpec api/12 R-FLT-17, api/16 R-INS-06, R-INS-08, D-112
 */
@Incubating
public final class Outer<M, S> {

    /** The root entity of the enclosing query, or {@code null} when the group building this Outer has no root. */
    private final Class<?> rootEntity;
    /** Whether this is a correlated child's correlation, whose lifts the child load checks (R-FCH-25). */
    private final boolean childCorrelation;

    Outer(Class<?> rootEntity) {
        this(rootEntity, false);
    }

    Outer(Class<?> rootEntity, boolean childCorrelation) {
        this.rootEntity = rootEntity;
        this.childCorrelation = childCorrelation;
    }

    /**
     * {@code outerColumn} read from the enclosing query, as a column of the sub-select's vocabulary.
     *
     * In a correlated child's correlation the child load checks the path instead, when the plan names the child:
     * {@code MQ1711} for a path off the parent root's plain to-one associations (R-FCH-25).
     *
     * @throws ModelQueryDefinitionException {@code MQ1311} when {@code outerColumn}'s path starts at another root, or
     *     when it is a joined source's column or an entity join's own column rather than one below it, which no
     *     sub-query can correlate portably
     * @throws ModelQueryDefinitionException {@code MQ1310} when {@code outerColumn} is itself a lift
     */
    public <T, C> ColumnField<S, T, C> column(ColumnField<M, T, C> outerColumn) {
        Objects.requireNonNull(outerColumn, "outerColumn");
        if (childCorrelation) {
            refuseLiftOfLift(outerColumn);
        } else {
            checkLiftable(outerColumn, rootEntity);
        }
        return ColumnField.lifted(outerColumn, childCorrelation ? this : null);
    }

    /**
     * The outer column {@code column} lifts, or empty for a column of a query's own vocabulary (R-INS-08). A test
     * reads it to tell a lifted column from a plain one.
     */
    public static Optional<ColumnField<?, ?, ?>> referenced(SelectField<?, ?> column) {
        return column instanceof ColumnField<?, ?, ?> c ? c.liftedFrom() : Optional.empty();
    }

    /**
     * {@code outerColumn} as the lifted column {@code column(outerColumn)} builds, so a test matcher can name it
     * (@EngineFacing: the {@code model-query-test} matcher {@code outer(col)}, R-INS-06). It refuses the columns
     * {@link #column(ColumnField)} refuses without an enclosing root, MQ1310 and a column of an entity join or a
     * joined source itself; cardinality is checked at resolution.
     *
     * @throws ModelQueryDefinitionException {@code MQ1310} when {@code outerColumn} is itself a lift, {@code MQ1311}
     *     when it is an entity join's own column or a joined source's
     */
    @EngineFacing
    public static <S, T, C> ColumnField<S, T, C> reference(ColumnField<S, T, C> outerColumn) {
        Objects.requireNonNull(outerColumn, "outerColumn");
        checkLiftable(outerColumn, null);
        return ColumnField.lifted(outerColumn);
    }

    /**
     * Refuses a lift of a lift (MQ1310), a path starting at another root, or a column of an entity join or a joined
     * source itself (MQ1311).
     * An embeddable of the entity join is a join below it, which correlates as a to-one does. Cardinality is checked
     * at first resolution (R-FLT-27); {@code rootEntity} is null when the caller has no enclosing root to check.
     */
    private static void checkLiftable(ColumnField<?, ?, ?> outerColumn, Class<?> rootEntity) {
        refuseLiftOfLift(outerColumn);
        Class<?> columnRoot = outerColumn.table().pathRoot();
        if (rootEntity != null && columnRoot != rootEntity) {
            throw new ModelQueryDefinitionException(MqCode.MQ1311, outerColumn
                    + " sits on " + outerColumn.table().describe() + ", not on the outer query's root "
                    + rootEntity.getSimpleName() + "; lift a column of that root or a to-one path below it");
        }
        if (outerColumn.table().isJoinedEntity()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1311, outerColumn + " is " + outerColumn.table().describe()
                    + "'s own column, and a sub-query cannot correlate an entity join; lift a column of a to-one path "
                    + "below the entity join, or a column of the outer query's root");
        }
        if (outerColumn.table().isJoinedSource()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1311, outerColumn + " is a column of "
                    + outerColumn.table().describe() + ", and a sub-query cannot correlate a joined source; lift a "
                    + "column of the outer query's root or of a to-one path below it");
        }
    }

    private static void refuseLiftOfLift(ColumnField<?, ?, ?> outerColumn) {
        if (outerColumn.isLifted()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1310,
                    outerColumn + " is a lifted outer column; a column cannot be lifted through two sub-selects");
        }
    }
}
