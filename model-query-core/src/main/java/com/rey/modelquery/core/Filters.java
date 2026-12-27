package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

/**
 * The {@code WHERE} builder a {@link ModelQuery.Builder#where} operator receives: every filter added to it is ANDed.
 * Each method adds its filter to this builder and returns it, for chaining.
 *
 * <p>A method taking a value has two forms. The value form always applies, and a {@code null} value throws
 * {@code MQ1301} (but for {@link #notDistinctFrom} and {@link #distinctFrom}, where {@code null} is the value NULL),
 * because "no filter" must be explicit (P-3). The {@code Optional} form skips the filter when the
 * value is empty, and a skipped filter joins nothing (R-FLT-03). Every value is a bind parameter (R-FLT-08).
 *
 * <p>Only {@link ScalarField}s (a {@link ColumnField} or an {@link ExpressionField}) are accepted, so an aggregate in
 * {@code where} does not compile (R-COL-06).
 *
 * @param <M> the model the query maps to
 * <p>A nested {@code Filters} (an {@code or} branch, a {@code not}, {@code when} or {@code apply} group, an
 * {@code exists} inner group) is valid only inside its own operator, and the enclosing one cannot be used while it
 * runs: add the nested filters to the {@code Filters} the operator receives. Either misuse throws {@code MQ1303}.
 *
 * @implSpec api/12 §1, R-FLT-01..08, R-FLT-10, R-FLT-11, R-FLT-13, R-FLT-14, R-FLT-28, R-FLT-29
 */
@Incubating
public sealed interface Filters<M> permits FilterGroup {

    /** {@code column = value}. */
    <C> Filters<M> eq(ScalarField<M, C> column, C value);

    /** {@code column = value}, skipped when {@code value} is empty. */
    <C> Filters<M> eq(ScalarField<M, C> column, Optional<? extends C> value);

    /** {@code column <> value OR column IS NULL}: NULL rows match (R-FLT-04). Add {@link #isNotNull} to drop them. */
    <C> Filters<M> ne(ScalarField<M, C> column, C value);

    /** {@link #ne(ScalarField, Object)}, skipped when {@code value} is empty. */
    <C> Filters<M> ne(ScalarField<M, C> column, Optional<? extends C> value);

    /**
     * {@code column} equals {@code value}, a NULL column matching a {@code null} value (R-FLT-29). Unlike the other
     * value forms a {@code null} here is a value, not {@code MQ1301}: it renders {@code column IS NULL}, and a
     * non-null value {@code column = ? AND column IS NOT NULL}; write the null as {@code (String) null}, since a bare
     * {@code null} fits the {@code Optional} overload too. Both are two-valued, so they hold under
     * {@link #not} where {@code not(eq(...))} would drop a NULL row (R-FLT-05).
     */
    @Incubating
    <C> Filters<M> notDistinctFrom(ScalarField<M, C> column, C value);

    /** {@link #notDistinctFrom(ScalarField, Object)}, skipped when {@code value} is empty (R-FLT-13). */
    @Incubating
    <C> Filters<M> notDistinctFrom(ScalarField<M, C> column, Optional<? extends C> value);

    /**
     * {@code column} equals {@code other}, two NULLs matching. It renders the portable
     * {@code (a = b AND a IS NOT NULL AND b IS NOT NULL) OR (a IS NULL AND b IS NULL)}, or the database's native
     * {@code IS NOT DISTINCT FROM} where the vendor and the provider have it (R-FLT-29, R-VND-29, R-VND-30). The
     * columns must store their values alike, else {@code MQ1001}, as in {@link #compare(ScalarField, Op, ScalarField)}.
     */
    @Incubating
    <C> Filters<M> notDistinctFromColumn(ScalarField<M, C> column, ScalarField<M, C> other);

    /**
     * {@code column} differs from {@code value}, a NULL column differing from a non-null one: {@code column IS NULL OR
     * column <> ?}, or {@code column IS NOT NULL} for a {@code null} value. Two-valued, as
     * {@link #notDistinctFrom(ScalarField, Object)}, and a {@code null} is a value, not {@code MQ1301} (R-FLT-29).
     */
    @Incubating
    <C> Filters<M> distinctFrom(ScalarField<M, C> column, C value);

    /** {@link #distinctFrom(ScalarField, Object)}, skipped when {@code value} is empty (R-FLT-13). */
    @Incubating
    <C> Filters<M> distinctFrom(ScalarField<M, C> column, Optional<? extends C> value);

    /** The negation of {@link #notDistinctFromColumn}: two-valued, so it holds under {@link #not} (R-FLT-29). */
    @Incubating
    <C> Filters<M> distinctFromColumn(ScalarField<M, C> column, ScalarField<M, C> other);

    /** {@code column > value}. */
    <C extends Comparable<? super C>> Filters<M> gt(ScalarField<M, C> column, C value);

    /** {@code column > value}, skipped when {@code value} is empty. */
    <C extends Comparable<? super C>> Filters<M> gt(ScalarField<M, C> column, Optional<? extends C> value);

    /** {@code column >= value}. */
    <C extends Comparable<? super C>> Filters<M> gte(ScalarField<M, C> column, C value);

    /** {@code column >= value}, skipped when {@code value} is empty. */
    <C extends Comparable<? super C>> Filters<M> gte(ScalarField<M, C> column, Optional<? extends C> value);

    /** {@code column < value}. */
    <C extends Comparable<? super C>> Filters<M> lt(ScalarField<M, C> column, C value);

    /** {@code column < value}, skipped when {@code value} is empty. */
    <C extends Comparable<? super C>> Filters<M> lt(ScalarField<M, C> column, Optional<? extends C> value);

    /** {@code column <= value}. */
    <C extends Comparable<? super C>> Filters<M> lte(ScalarField<M, C> column, C value);

    /** {@code column <= value}, skipped when {@code value} is empty. */
    <C extends Comparable<? super C>> Filters<M> lte(ScalarField<M, C> column, Optional<? extends C> value);

    /**
     * The half-open range {@code column >= fromInclusive AND column < toExclusive}. Each bound is skipped on its own
     * when empty; with both empty the filter is skipped.
     */
    <C extends Comparable<? super C>> Filters<M> range(
            ScalarField<M, C> column, Optional<? extends C> fromInclusive, Optional<? extends C> toExclusive);

    /** {@code column BETWEEN fromInclusive AND toInclusive}. */
    <C extends Comparable<? super C>> Filters<M> between(ScalarField<M, C> column, C fromInclusive, C toInclusive);

    /**
     * {@code column >= fromInclusive AND column <= toInclusive}. Each bound is skipped on its own when empty; with
     * both empty the filter is skipped.
     */
    <C extends Comparable<? super C>> Filters<M> between(
            ScalarField<M, C> column, Optional<? extends C> fromInclusive, Optional<? extends C> toInclusive);

    /**
     * {@code column IN (values)}. An empty collection matches no row, because an empty selection means "none of
     * these" (R-FLT-02); pass {@code Optional.empty()} to skip. A {@code null} element throws {@code MQ1301}. A list
     * longer than the database's IN-list limit renders as an OR of {@code IN} chunks; one with more values than a
     * statement binds throws {@code MQ1306} when the query is built (R-FLT-09).
     */
    <C> Filters<M> in(ScalarField<M, C> column, Collection<? extends C> values);

    /** {@link #in(ScalarField, Collection)}, skipped when {@code values} is empty. */
    <C> Filters<M> in(ScalarField<M, C> column, Optional<? extends Collection<? extends C>> values);

    /**
     * {@code column NOT IN (values) OR column IS NULL}: NULL rows match (R-FLT-04). An empty collection matches every
     * row (R-FLT-02). A {@code null} element throws {@code MQ1301}. A long list renders as an AND of {@code NOT IN}
     * chunks, still ORed with {@code IS NULL}, and throws {@code MQ1306} as {@code in} does (R-FLT-09).
     */
    <C> Filters<M> notIn(ScalarField<M, C> column, Collection<? extends C> values);

    /** {@link #notIn(ScalarField, Collection)}, skipped when {@code values} is empty. */
    <C> Filters<M> notIn(ScalarField<M, C> column, Optional<? extends Collection<? extends C>> values);

    /**
     * Rows whose {@code table} node is an instance of {@code type} or of one of {@code more}: its exact entity class
     * is a listed type or one of their entity subtypes, read from the persistence unit's metamodel, so a grandchild
     * and a subtype mapped in {@code orm.xml} count (R-FLT-28). It renders {@code TYPE(table) IN (...)} over those
     * classes; {@code eq(Expr.typeOf(...), type)} matches the exact class only. A row whose discriminator value no
     * entity maps is dropped. A type that is not the node's entity or one of its subtypes does not compile.
     *
     * <p>No {@code @SafeVarargs}: an interface method cannot carry it, so a call may warn of an unchecked generic
     * array; the implementation reads the array only (D-158).
     *
     * @throws ModelQueryDefinitionException {@code MQ1301} for a null type; {@code MQ1106} at first resolution for a
     *     type the metamodel does not map as an entity, and for a source root
     * @throws ModelQueryConfigurationException {@code MQ4014} without the provider's {@code TreatRenderer}
     */
    @Incubating
    <T> Filters<M> ofType(TableField<?, T> table, Class<? extends T> type, Class<? extends T>... more);

    /**
     * {@link #ofType(TableField, Class, Class[])} over a collection. An empty collection means "none of these types"
     * and keeps no row, as {@link #in(ScalarField, Collection)} does.
     */
    @Incubating
    <T> Filters<M> ofType(TableField<?, T> table, Collection<? extends Class<? extends T>> types);

    /** {@link #ofType(TableField, Collection)}, skipped when {@code types} is empty (P-3). */
    @Incubating
    <T> Filters<M> ofType(TableField<?, T> table, Optional<? extends Collection<? extends Class<? extends T>>> types);

    /**
     * The negation of {@link #ofType(TableField, Class, Class[])}: rows whose {@code table} node is an instance of
     * none of the listed types, {@code TYPE(table) NOT IN (...)}. Over a node reached through a LEFT join it also keeps
     * rows where the join is absent, {@code OR TYPE(table) IS NULL}, as {@code notIn} keeps NULL (R-FLT-04). A row
     * whose discriminator value no entity maps is kept, since the list does not name it (R-FLT-28).
     *
     * @throws ModelQueryDefinitionException {@code MQ1301} for a null type; {@code MQ1106} at first resolution for a
     *     type the metamodel does not map as an entity, and for a source root
     * @throws ModelQueryConfigurationException {@code MQ4014} without the provider's {@code TreatRenderer}
     */
    @Incubating
    <T> Filters<M> notOfType(TableField<?, T> table, Class<? extends T> type, Class<? extends T>... more);

    /**
     * {@link #notOfType(TableField, Class, Class[])} over a collection. An empty collection keeps every row, as
     * {@link #notIn(ScalarField, Collection)} does.
     */
    @Incubating
    <T> Filters<M> notOfType(TableField<?, T> table, Collection<? extends Class<? extends T>> types);

    /** {@link #notOfType(TableField, Collection)}, skipped when {@code types} is empty (P-3). */
    @Incubating
    <T> Filters<M> notOfType(TableField<?, T> table,
            Optional<? extends Collection<? extends Class<? extends T>>> types);

    /**
     * {@code column IN (first, second)} over scalar fields of the column's own model and type, so an
     * {@link Expr#constant} operand puts the literal a planner must see in the set; an operand of another model or
     * type does not compile (R-FLT-19). A null operand throws {@code MQ1301}, and one that does not store its values
     * as the column does {@code MQ1001}, as in {@link #compare(ScalarField, Op, ScalarField)}.
     */
    <C> Filters<M> in(ScalarField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second);

    /** {@link #in(ScalarField, ScalarField, ScalarField)} with a third operand. */
    <C> Filters<M> in(ScalarField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second,
            ScalarField<M, C> third);

    /**
     * {@code column NOT IN (first, second) OR column IS NULL}: rows whose column is NULL match, as the value form
     * does (R-FLT-04, R-FLT-19). A null operand throws {@code MQ1301}, and one that does not store its values as the
     * column does {@code MQ1001}, as in {@link #compare(ScalarField, Op, ScalarField)}.
     */
    <C> Filters<M> notIn(ScalarField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second);

    /** {@link #notIn(ScalarField, ScalarField, ScalarField)} with a third operand. */
    <C> Filters<M> notIn(ScalarField<M, C> column, ScalarField<M, C> first, ScalarField<M, C> second,
            ScalarField<M, C> third);

    /**
     * {@code column IN (SELECT s.c FROM ... WHERE ...)} over a {@link SubSelect} (R-FLT-15, R-FLT-16). The sub-select
     * is never correlated and is never skipped, even when every one of its own filters was skipped; skip it with
     * {@link #when}. An empty sub-select matches no row. A {@code Long} column against an {@code Integer} sub-select
     * does not compile; two columns that do not store their values alike are {@code MQ1001} at definition, as in
     * {@link #compare(ScalarField, Op, ScalarField)}.
     *
     * @throws ModelQueryDefinitionException {@code MQ1312} for an embeddable-valued column on either side
     * @throws ModelQueryDefinitionException {@code MQ1909} for a sub-select rooted at a source
     */
    <C> Filters<M> in(ScalarField<M, C> column, SubSelect<?, C> values);

    /**
     * {@code (column NOT IN (SELECT s.c FROM ... WHERE ... AND s.c IS NOT NULL) OR column IS NULL)} over a
     * sub-select (R-FLT-16): a NULL among the sub-select's values never empties the result, and rows whose column is
     * NULL match, the same rows as a {@code notExists} correlated on equality. An empty sub-select matches every row.
     *
     * @throws ModelQueryDefinitionException {@code MQ1312} for an embeddable-valued column on either side
     * @throws ModelQueryDefinitionException {@code MQ1909} for a sub-select rooted at a source
     */
    <C> Filters<M> notIn(ScalarField<M, C> column, SubSelect<?, C> values);

    /**
     * {@code EXISTS (SELECT 1 FROM <sub's root> s WHERE <sub's filters> AND <correlation>)} over a {@link SubSelect}
     * (R-FLT-17). {@code correlation} reads the sub-select's columns and, through {@link Outer#column}, columns of the
     * outer query's root, so it goes wherever a column of the sub-select does. The sub-select's own column is not
     * rendered. The correlation must lift at least one outer column, else {@code MQ1309}.
     * If a branch reads the same RIGHT step below INNER through a different join, execution fails with
     * {@code MQ1326}. Declare the step LEFT if the unmatched targets are unnecessary.
     *
     * @throws ModelQueryDefinitionException {@code MQ1309} when the correlation lifts no outer column
     * @throws ModelQueryDefinitionException {@code MQ1310} for a lifted column resolved outside its correlation
     * @throws ModelQueryDefinitionException {@code MQ1311} for an outer column that is not on the outer root or a
     *         to-one path from it, or that is an entity join's own column rather than one of a path below it
     * @throws ModelQueryDefinitionException {@code MQ1909} for a sub-select rooted at a source
     */
    <S> Filters<M> exists(SubSelect<S, ?> rows, BiFunction<Filters<S>, Outer<M, S>, Filters<S>> correlation);

    /** {@code NOT EXISTS (...)}, as {@link #exists(SubSelect, BiFunction)} with the same rules. */
    <S> Filters<M> notExists(SubSelect<S, ?> rows, BiFunction<Filters<S>, Outer<M, S>, Filters<S>> correlation);

    /** {@code column LIKE pattern ESCAPE '\'}, the pattern built from {@code value} by {@code mode} (R-FLT-06). */
    Filters<M> like(ScalarField<M, String> column, String value, LikeMode mode);

    /** {@link #like(ScalarField, String, LikeMode)}, skipped when {@code value} is empty. */
    Filters<M> like(ScalarField<M, String> column, Optional<String> value, LikeMode mode);

    /**
     * {@code lower(column) LIKE pattern}, the pattern lower-cased with {@code Locale.ROOT} (R-FLT-07). Over an
     * attribute whose JPA {@code AttributeConverter} the provider's operand binder converts by,
     * {@code lower(column) LIKE lower(?)} instead, the pattern bound through the converter. Fast only with a functional
     * index on {@code lower(column)}; plain {@code like} follows the column's collation instead.
     */
    Filters<M> likeIgnoreCase(ScalarField<M, String> column, String value, LikeMode mode);

    /** {@link #likeIgnoreCase(ScalarField, String, LikeMode)}, skipped when {@code value} is empty. */
    Filters<M> likeIgnoreCase(ScalarField<M, String> column, Optional<String> value, LikeMode mode);

    /**
     * {@code lower(column) = value}, the value lower-cased with {@code Locale.ROOT}; {@code lower(column) = lower(?)}
     * over a converted attribute, as {@link #likeIgnoreCase(ScalarField, String, LikeMode)} (R-FLT-07).
     */
    Filters<M> eqIgnoreCase(ScalarField<M, String> column, String value);

    /** {@link #eqIgnoreCase(ScalarField, String)}, skipped when {@code value} is empty. */
    Filters<M> eqIgnoreCase(ScalarField<M, String> column, Optional<String> value);

    /** {@code column IS NULL}. */
    Filters<M> isNull(ScalarField<M, ?> column);

    /** {@code column IS NOT NULL}. */
    Filters<M> isNotNull(ScalarField<M, ?> column);

    /**
     * A tri-state request flag: {@code true} is {@link #isNull(ScalarField)}, {@code false} is
     * {@link #isNotNull(ScalarField)}, empty skips the filter.
     */
    Filters<M> isNull(ScalarField<M, ?> column, Optional<Boolean> isNull);

    /**
     * {@code left op right}, column against column. This is plain SQL comparison: a row where either side is NULL
     * never matches, {@link Op#NE} included. The database compares stored values, so both columns need the same model
     * converter, the same {@code @Convert} class and the same {@code @Enumerated} mode (R-COL-14); an expression is
     * checked by its type alone. A column is read by its attribute's annotations. One without any is refused against
     * an annotated one even when {@code orm.xml} or a converter registered with the provider stores both alike: put
     * the matching annotation on it, or {@code @Converter(autoApply = true)} on the converter. To compare columns
     * stored differently on purpose, write the predicate with {@link #add(BiFunction)}.
     *
     * @throws ModelQueryDefinitionException {@code MQ1001} for two columns that do not store their values alike
     */
    <C> Filters<M> compare(ScalarField<M, C> left, Op op, ScalarField<M, C> right);

    /**
     * {@code operator} applied to {@code column} and {@code value}, as its renderer builds it (R-FLT-20). The value is
     * converted, for a {@code FilterOperator<C, C>}, then prepared, when the filter is added, and bound as a statement
     * parameter on every statement that renders it; the renderer gets that parameter, never the value (R-FLT-21). No
     * NULL handling is added: a row whose column is NULL never matches, under {@code not} too (R-FLT-22).
     *
     * @throws ModelQueryDefinitionException {@code MQ1301} for a null value; {@code MQ1502} for an {@code Optional},
     *     a {@code Collection} or a {@code Map}, and when built, before any statement, for a value whose binding
     *     depends on the column's mapping (an enum, an array) when the provider has no operand binder;
     *     {@code MQ1001} on a column whose attribute is not the operator's {@code requiringAttribute} type, and for a
     *     {@code FilterOperator<C, C>} with a {@code prepare} on a converted column whose attribute is not a {@code C};
     *     {@code MQ1313} when its {@code prepare} or, when built, its renderer returns {@code null} or throws
     * @throws ModelQueryConfigurationException {@code MQ4014} when built for an operator that {@code requires} a
     *     feature, with no operator gate
     */
    @Incubating
    <C, V> Filters<M> op(FilterOperator<C, V> operator, ScalarField<M, C> column, V value);

    /** {@link #op(FilterOperator, ScalarField, Object)}, skipped, with no join, when {@code value} is empty. */
    @Incubating
    <C, V> Filters<M> op(FilterOperator<C, V> operator, ScalarField<M, C> column, Optional<? extends V> value);

    /**
     * {@code operator} applied to two fields of this model, either of which may be an expression (R-FLT-20). For a
     * {@code FilterOperator<C, C>} two columns that do not store their values alike are {@code MQ1001}, as in
     * {@link #compare(ScalarField, Op, ScalarField)}.
     *
     * @throws ModelQueryDefinitionException {@code MQ1001} as above, and on a {@code left} whose attribute is not the
     *     operator's {@code requiringAttribute} type; {@code MQ1313} when built, as above
     * @throws ModelQueryConfigurationException {@code MQ4014} when built, as above
     */
    @Incubating
    <C, V> Filters<M> op(FilterOperator<C, V> operator, ScalarField<M, C> left, ScalarField<M, V> right);

    /**
     * {@code (branch1) OR (branch2) ...}, each branch an AND group. A branch whose filters were all skipped is dropped,
     * and with every branch dropped the {@code or} is skipped rather than matching nothing (R-FLT-01). An INNER
     * join first needed inside a branch is LEFT, so a row without the joined row can still match another branch; a path
     * joined INNER elsewhere in the query keeps that join, and one declared RIGHT that a branch reads itself stays
     * RIGHT (R-FLT-10). Two or three branches take this overload or the next; a branch list built at run time takes
     * {@link #or(List)}.
     */
    Filters<M> or(UnaryOperator<Filters<M>> first, UnaryOperator<Filters<M>> second);

    /** {@code (first) OR (second) OR (third)}, as {@link #or(UnaryOperator, UnaryOperator)} renders it. */
    Filters<M> or(UnaryOperator<Filters<M>> first, UnaryOperator<Filters<M>> second, UnaryOperator<Filters<M>> third);

    /**
     * {@code (branch1) OR (branch2) ...} over a list, each branch dropped or kept as
     * {@link #or(UnaryOperator, UnaryOperator)} does. Three cases:
     * <ul>
     *   <li>an <b>empty list</b> renders {@code FALSE} and matches no row, as {@code in(col, List.of())} does
     *       (R-FLT-02, D-92): an empty "allowed tenants" list must return no rows, not every row;</li>
     *   <li>a <b>non-empty list whose branches were all skipped</b> (every filter in them skipped through
     *       {@code Optional.empty()}) is itself skipped (R-FLT-01);</li>
     *   <li>a <b>single branch</b> is that branch's AND group.</li>
     * </ul>
     */
    Filters<M> or(List<? extends UnaryOperator<Filters<M>>> branches);

    /**
     * {@code NOT (group)}, plain SQL negation (R-FLT-05): a row where the group is UNKNOWN, because a column it reads
     * is NULL, matches neither the group nor its negation. Skipped when every filter in the group was skipped
     * (R-FLT-01); its joins resolve as they do inside {@link #or} (R-FLT-10).
     */
    Filters<M> not(UnaryOperator<Filters<M>> group);

    /** The filters {@code group} adds, ANDed into this builder when {@code condition} holds; else nothing. */
    Filters<M> when(boolean condition, UnaryOperator<Filters<M>> group);

    /** The filters {@code fragment} adds, ANDed into this builder: a way to reuse a shared fragment. */
    Filters<M> apply(UnaryOperator<Filters<M>> fragment);

    /**
     * {@code EXISTS} a row of {@code path}, correlated to the query's root (inside another {@code exists}, to that
     * one's path), for which every filter of {@code inner} holds (R-FLT-11). It joins nothing on the outer query,
     * except a to-one path below an entity join as {@code LEFT}, so it multiplies no row (R-FLT-12). Columns in
     * {@code inner} must sit on {@code path} or below it, else {@code MQ1302}; an alias and an {@code on(...)}
     * condition on {@code path} are kept. Skipped when every filter of {@code inner} was skipped (R-FLT-01); use
     * {@link #exists(TableField)} for "has at least one". A nested {@code exists} on
     * exactly the enclosing path tests the same child row, not another row of that path, whatever its filters read.
     *
     * <p>{@code MQ1325} rejects joins that could lose rows or read a different collection entry.
     * Test an element's attribute directly, and test its collections on their own paths without repeating the element.
     *
     * @throws ModelQueryDefinitionException {@code MQ1302} for a column of {@code inner} outside {@code path}
     * @throws ModelQueryDefinitionException {@code MQ1304} when {@code path} is a root rather than a join
     */
    Filters<M> exists(TableField<?, ?> path, UnaryOperator<Filters<M>> inner);

    /**
     * Tests whether the root has at least one row of {@code path} (R-FLT-11).
     * A Criteria join on the parent inside {@code on(...)} can lose rows and cause {@code MQ1325}.
     * Declare that join with {@link TableField#join} and filter the parent directly.
     */
    Filters<M> exists(TableField<?, ?> path);

    /**
     * {@code NOT EXISTS} a row of {@code path} for which every filter of {@code inner} holds; the rules of
     * {@link #exists(TableField, UnaryOperator)} apply, including the skip when every inner filter was skipped.
     * Repeating an element to read its collection can remove outer rows and cause {@code MQ1325}.
     * Use {@code notExists} on the collection path inside the first element test.
     */
    Filters<M> notExists(TableField<?, ?> path, UnaryOperator<Filters<M>> inner);

    /**
     * The escape hatch: a predicate built by {@code custom}, ANDed like any other filter. It runs once per query
     * build with that build's {@link JoinContext} and {@code CriteriaBuilder} (D-24), so resolve joins through
     * {@link TableField#resolve} or {@link ScalarField#expression} with that context to share the query's joins; inside
     * {@link #or} or {@link #not} they resolve as there (R-FLT-10), and inside {@link #exists} the context is the
     * sub-query's. Values should be bind parameters, never concatenated into SQL (R-FLT-08).
     *
     * <p>Inside {@code exists}, {@code MQ1325} rejects an optional join when Hibernate could lose rows
     * without a match. Test the element's own attribute or use an {@code INNER} to-one for a required match.
     *
     * <p>{@code custom} must return a predicate: returning {@code null} throws {@code MQ1305} when the query is built,
     * because by then a skip could no longer promise to create no join (R-FLT-03). Skip explicitly with
     * {@link #when}.
     */
    Filters<M> add(BiFunction<JoinContext, CriteriaBuilder, Predicate> custom);

    /**
     * {@link #add(BiFunction)}, recorded under {@code label} so a test or a log can name it (R-INS-03). The label is
     * printed in logs and failure messages: make it a constant, never a value.
     * Inside {@code exists}, a Criteria join on the parent can lose rows and cause {@code MQ1325}.
     * Declare the path with {@link TableField#join} and filter it on the parent.
     *
     * @throws ModelQueryDefinitionException {@code MQ1301} when {@code label} is null or blank
     * @implSpec R-INS-03
     */
    Filters<M> add(String label, BiFunction<JoinContext, CriteriaBuilder, Predicate> custom);

    /**
     * Adds a labelled condition on a fresh root inside a correlated EXISTS (R-FLT-32, R-SPR-19).
     * Under {@code not}, NOT EXISTS keeps rows where the condition is UNKNOWN. Put any joins that must share
     * a row in the same condition. Without model-query-hibernate a fetch under a treat and a raw Criteria
     * treat in a write go unchecked.
     *
     * <p>One operation can render the condition several times, including on later pages. Build the same predicate
     * each time. Snapshot mutable inputs and the current time before execution, and never depend on the invocation
     * count. Changing the predicate between pages can skip or repeat rows.
     *
     * @throws ModelQueryConfigurationException {@code MQ4016} for a detected treat in an update or delete filter
     *
     * @throws ModelQueryDefinitionException {@code MQ1316} for a non-root table or a forbidden render site,
     *     {@code MQ1317} for a fetch, {@code MQ1305} for a null predicate
     * @implSpec R-FLT-32
     */
    @Incubating
    <E> Filters<M> isolated(String label, TableField<E, E> root,
            BiFunction<Root<E>, CriteriaBuilder, Predicate> condition);
}
