package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.metamodel.Metamodel;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;

/**
 * The facts about the target database a query build may render by: IN-list and bind-parameter limits and an
 * optional native null-precedence renderer. Vendor-neutral, so {@code core} names no vendor
 * (INV-6); the executor makes one from its resolved {@code VendorProfile} (D-34). Immutable.
 *
 * @implSpec R-VND-01, R-VND-06
 */
@EngineFacing
@Incubating
public final class RenderOptions {

    /** The limits of the {@code OTHER} profile, which are safe on any database (R-VND-06). */
    private static final RenderOptions PORTABLE =
            new RenderOptions(1_000, 2_000, null, null, null, null, null, null, null, null, null, false, null, null,
                    null, null, Map.of(), true, null, null);

    final boolean childKeyWithoutJoin;

    private final int maxInListSize;
    private final int maxBindParameters;
    private final NullPrecedenceRenderer nullPrecedenceRenderer;
    private final ConstantRenderer constantRenderer;
    private final SequenceRenderer sequenceRenderer;
    private final SourceRenderer sourceRenderer;
    private final EntityJoinRenderer entityJoinRenderer;
    private final SubqueryRenderer subqueryRenderer;
    private final TreatRenderer treatRenderer;
    private final Metamodel metamodel;
    @Incubating
    private final Function<Class<?>, Optional<List<UniqueKey>>> uniqueKeys;
    private final BiPredicate<Class<?>, Set<String>> keyJoinProof;
    private final OperatorGate operatorGate;
    private final OperandBinder operandBinder;
    private final boolean inlinesValues;
    private final NullSafeEqualityRenderer nullSafeEquality;
    private final AggregateRenderer aggregateRenderer;
    private final AggregateGate aggregateGate;
    /**
     * The values the query being rendered binds its {@link QueryParam}s to, by param identity: a request value, not a
     * database fact, carried here so every context of one build reads it. A source body renders with its own
     * {@link SourceQuery}'s (R-COL-40).
     */
    private final Map<QueryParam<?>, Object> bindings;

    private RenderOptions(int maxInListSize, int maxBindParameters, NullPrecedenceRenderer nullPrecedenceRenderer,
            ConstantRenderer constantRenderer, SequenceRenderer sequenceRenderer, SourceRenderer sourceRenderer,
            SubqueryRenderer subqueryRenderer, TreatRenderer treatRenderer, Metamodel metamodel,
            OperatorGate operatorGate, OperandBinder operandBinder, boolean inlinesValues,
            NullSafeEqualityRenderer nullSafeEquality, AggregateRenderer aggregateRenderer,
            AggregateGate aggregateGate, EntityJoinRenderer entityJoinRenderer, Map<QueryParam<?>, Object> bindings,
            boolean childKeyWithoutJoin, Function<Class<?>, Optional<List<UniqueKey>>> uniqueKeys,
            BiPredicate<Class<?>, Set<String>> keyJoinProof) {
        this.maxInListSize = maxInListSize;
        this.maxBindParameters = maxBindParameters;
        this.nullPrecedenceRenderer = nullPrecedenceRenderer;
        this.constantRenderer = constantRenderer;
        this.sequenceRenderer = sequenceRenderer;
        this.sourceRenderer = sourceRenderer;
        this.entityJoinRenderer = entityJoinRenderer;
        this.subqueryRenderer = subqueryRenderer;
        this.treatRenderer = treatRenderer;
        this.metamodel = metamodel;
        this.uniqueKeys = uniqueKeys;
        this.keyJoinProof = keyJoinProof;
        this.operatorGate = operatorGate;
        this.operandBinder = operandBinder;
        this.inlinesValues = inlinesValues;
        this.nullSafeEquality = nullSafeEquality;
        this.aggregateRenderer = aggregateRenderer;
        this.aggregateGate = aggregateGate;
        this.bindings = bindings;
        this.childKeyWithoutJoin = childKeyWithoutJoin;
    }

    /** The options of an unknown database: the {@code OTHER} limits and no renderer. */
    public static RenderOptions portable() {
        return PORTABLE;
    }

    /**
     * Options with the given limits and no native null-precedence renderer.
     *
     * @throws IllegalArgumentException when a limit is not positive, since chunking by it could never advance
     */
    public static RenderOptions of(int maxInListSize, int maxBindParameters) {
        if (maxInListSize < 1 || maxBindParameters < 1) {
            throw new IllegalArgumentException("maxInListSize and maxBindParameters must be positive, got "
                    + maxInListSize + " and " + maxBindParameters);
        }
        return new RenderOptions(maxInListSize, maxBindParameters, null, null, null, null, null, null, null, null,
                null, false, null, null, null, null, Map.of(), true, null, null);
    }

    /** These options with {@code renderer} rendering explicit null precedence. */
    public RenderOptions withNullPrecedenceRenderer(NullPrecedenceRenderer renderer) {
        return new RenderOptions(maxInListSize, maxBindParameters, Objects.requireNonNull(renderer, "renderer"),
                constantRenderer, sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel,
                operatorGate, operandBinder, inlinesValues, nullSafeEquality,
                aggregateRenderer, aggregateGate, entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /** These options with {@code renderer} rendering a column-typed constant (R-COL-27). */
    public RenderOptions withConstantRenderer(ConstantRenderer renderer) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer,
                Objects.requireNonNull(renderer, "renderer"), sequenceRenderer, sourceRenderer, subqueryRenderer,
                treatRenderer, metamodel, operatorGate, operandBinder, inlinesValues, nullSafeEquality,
                aggregateRenderer, aggregateGate, entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /** These options with {@code renderer} rendering a sequence's next value (R-COL-28). */
    public RenderOptions withSequenceRenderer(SequenceRenderer renderer) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                Objects.requireNonNull(renderer, "renderer"), sourceRenderer, subqueryRenderer, treatRenderer,
                metamodel, operatorGate, operandBinder, inlinesValues, nullSafeEquality,
                aggregateRenderer, aggregateGate, entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /** These options with {@code renderer} registering a source's CTE on every statement that reads it (R-SRC-12). */
    public RenderOptions withSourceRenderer(SourceRenderer renderer) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, Objects.requireNonNull(renderer, "renderer"), subqueryRenderer, treatRenderer,
                metamodel, operatorGate, operandBinder, inlinesValues, nullSafeEquality,
                aggregateRenderer, aggregateGate, entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /** Sets the renderer for entity joins anchored at the statement root (R-VND-32). */
    @Incubating
    public RenderOptions withEntityJoinRenderer(EntityJoinRenderer renderer) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel, operatorGate,
                operandBinder, inlinesValues, nullSafeEquality, aggregateRenderer, aggregateGate,
                Objects.requireNonNull(renderer, "renderer"), bindings, childKeyWithoutJoin, uniqueKeys, keyJoinProof);
    }

    /** These options with {@code renderer} limiting an ordered scalar sub-query to one row (R-VND-25). */
    @Incubating
    public RenderOptions withSubqueryRenderer(SubqueryRenderer renderer) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, Objects.requireNonNull(renderer, "renderer"), treatRenderer,
                metamodel, operatorGate, operandBinder, inlinesValues, nullSafeEquality,
                aggregateRenderer, aggregateGate, entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /** These options with the provider's treated-path renderer (R-VND-26). */
    @Incubating
    public RenderOptions withTreatRenderer(TreatRenderer renderer) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, Objects.requireNonNull(renderer, "renderer"),
                metamodel, operatorGate, operandBinder, inlinesValues, nullSafeEquality,
                aggregateRenderer, aggregateGate, entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /**
     * These options with the persistence unit's {@code metamodel}, from which {@code ofType} reads the entity subtypes
     * of each type it lists (R-FLT-28, D-158).
     */
    @Incubating
    public RenderOptions withMetamodel(Metamodel metamodel) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer,
                Objects.requireNonNull(metamodel, "metamodel"), operatorGate, operandBinder, inlinesValues,
                nullSafeEquality,
                aggregateRenderer, aggregateGate, entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /** These options with the persistence provider's declared unique-key lookup (R-VND-33). */
    @Incubating
    public RenderOptions withUniqueKeys(Function<Class<?>, Optional<List<UniqueKey>>> lookup) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel, operatorGate,
                operandBinder, inlinesValues, nullSafeEquality, aggregateRenderer, aggregateGate, entityJoinRenderer,
                bindings, childKeyWithoutJoin, Objects.requireNonNull(lookup, "lookup"), keyJoinProof);
    }

    @Incubating
    Optional<List<UniqueKey>> uniqueKeys(Class<?> entity) {
        return uniqueKeys == null ? Optional.empty() : uniqueKeys.apply(entity);
    }

    /** These options with a catalog proof for mapped key joins (R-VND-34). */
    @Incubating
    public RenderOptions withKeyJoinProof(BiPredicate<Class<?>, Set<String>> proof) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel, operatorGate,
                operandBinder, inlinesValues, nullSafeEquality, aggregateRenderer, aggregateGate, entityJoinRenderer,
                bindings, childKeyWithoutJoin, uniqueKeys, Objects.requireNonNull(proof, "proof"));
    }

    boolean provesKeyJoin(Class<?> entity, Set<String> attributes) {
        return keyJoinProof != null && keyJoinProof.test(entity, attributes);
    }

    /**
     * These options with the operator {@code gate} an operator that requires a feature is checked against, the vendor's
     * fact first ({@code MQ4015}), then the provider's ({@code MQ4014}) (R-VND-23).
     */
    @Incubating
    public RenderOptions withOperatorGate(OperatorGate gate) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel,
                Objects.requireNonNull(gate, "gate"), operandBinder, inlinesValues, nullSafeEquality,
                aggregateRenderer, aggregateGate, entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /** These options with the provider's {@code binder}, typing an operator's value by its column (R-VND-24). */
    @Incubating
    public RenderOptions withOperandBinder(OperandBinder binder) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel, operatorGate,
                Objects.requireNonNull(binder, "binder"), inlinesValues, nullSafeEquality,
                aggregateRenderer, aggregateGate, entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /**
     * These options with the provider's answer to whether the factory inlines a criteria value given without a
     * parameter: {@code true} binds every filter value as a parameter (R-VND-28, R-FLT-08).
     */
    @Incubating
    public RenderOptions withInlinesValues(boolean inlines) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel, operatorGate,
                operandBinder, inlines, nullSafeEquality,
                aggregateRenderer, aggregateGate, entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /**
     * These options with the provider's native renderer of a two-operand null-safe equality, folded in only where the
     * vendor has the fact (R-VND-29, R-VND-30).
     */
    @Incubating
    public RenderOptions withNullSafeEqualityRenderer(NullSafeEqualityRenderer renderer) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel, operatorGate,
                operandBinder, inlinesValues, Objects.requireNonNull(renderer, "renderer"), aggregateRenderer,
                aggregateGate,
                entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /** These options with the provider's aggregate renderer, which shapes an aggregate's SQL (R-VND-30, R-AGG-17). */
    @Incubating
    public RenderOptions withAggregateRenderer(AggregateRenderer renderer) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel, operatorGate,
                operandBinder, inlinesValues, nullSafeEquality, Objects.requireNonNull(renderer, "renderer"),
                aggregateGate,
                entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /** These options with the vendor's answers for every {@link AggregateFeature} (R-VND-29). */
    @Incubating
    public RenderOptions withAggregateGate(AggregateGate gate) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel, operatorGate,
                operandBinder, inlinesValues, nullSafeEquality, aggregateRenderer,
                Objects.requireNonNull(gate, "gate"),
                entityJoinRenderer, bindings, childKeyWithoutJoin,
                uniqueKeys, keyJoinProof);
    }

    /** The most values one {@code IN} list takes before it is split (R-FLT-09). */
    public int maxInListSize() {
        return maxInListSize;
    }

    /** The most bind parameters one statement takes. */
    public int maxBindParameters() {
        return maxBindParameters;
    }

    /** The provider's native null-precedence renderer, or empty to render the portable form (R-COL-12). */
    public Optional<NullPrecedenceRenderer> nullPrecedenceRenderer() {
        return Optional.ofNullable(nullPrecedenceRenderer);
    }

    /** The provider's column-typed constant renderer, or empty: a typed constant is then {@code MQ1508} (R-COL-27). */
    public Optional<ConstantRenderer> constantRenderer() {
        return Optional.ofNullable(constantRenderer);
    }

    /** The renderer of a sequence's next value, or empty: {@code Expr.nextval} is then {@code MQ1509} (R-COL-28). */
    public Optional<SequenceRenderer> sequenceRenderer() {
        return Optional.ofNullable(sequenceRenderer);
    }

    /**
     * The provider's CTE support for a query rooted at a source, or empty: such a query is then {@code MQ4014},
     * raised at build time, before any statement (R-SRC-11, R-SRC-12).
     */
    public Optional<SourceRenderer> sourceRenderer() {
        return Optional.ofNullable(sourceRenderer);
    }

    /** The renderer for entity joins, or empty when the provider cannot attach them to a root (R-VND-32). */
    @Incubating
    public Optional<EntityJoinRenderer> entityJoinRenderer() {
        return Optional.ofNullable(entityJoinRenderer);
    }

    /** The ordered scalar sub-query renderer, or empty: {@code Correlated.first} is then {@code MQ4014} (R-VND-25). */
    @Incubating
    public Optional<SubqueryRenderer> subqueryRenderer() {
        return Optional.ofNullable(subqueryRenderer);
    }
    /** The treated-path renderer, or empty: every treated node is then {@code MQ4014} (R-VND-26). */
    @Incubating
    public Optional<TreatRenderer> treatRenderer() {
        return Optional.ofNullable(treatRenderer);
    }

    /** The operator gate, or empty: an operator that requires a feature is then {@code MQ4014} (R-VND-23). */
    @Incubating
    public Optional<OperatorGate> operatorGate() {
        return Optional.ofNullable(operatorGate);
    }

    /** The provider's operand binder, or empty: only a mapping-independent value then binds (R-VND-24, R-FLT-21). */
    @Incubating
    public Optional<OperandBinder> operandBinder() {
        return Optional.ofNullable(operandBinder);
    }

    /** The native null-safe equality renderer, or empty: the portable OR form renders (R-VND-29, R-FLT-29). */
    @Incubating
    public Optional<NullSafeEqualityRenderer> nullSafeEqualityRenderer() {
        return Optional.ofNullable(nullSafeEquality);
    }

    /** The provider's aggregate renderer, or empty: the engine's own standard-Criteria forms render (R-AGG-17). */
    @Incubating
    public Optional<AggregateRenderer> aggregateRenderer() {
        return Optional.ofNullable(aggregateRenderer);
    }

    /** The aggregate gate, or empty: no vendor fact is known (R-VND-29). */
    @Incubating
    public Optional<AggregateGate> aggregateGate() {
        return Optional.ofNullable(aggregateGate);
    }

    /**
     * Whether the factory inlines a criteria value given without a parameter, so every filter value binds as an
     * explicit parameter; {@code false} by default, every filter value then rendering as before (R-VND-28, R-FLT-08).
     */
    @Incubating
    public boolean inlinesValues() {
        return inlinesValues;
    }

    /**
     * These limits with each renderer, the operator gate, the operand binder, the metamodel and the inline setting
     * {@code other} has, keeping this one's where {@code other} has none, and {@code other}'s bindings: a scratch build
     * renders as the executor's real build does, under its own limits.
     */
    RenderOptions withRenderersOf(RenderOptions other) {
        return new RenderOptions(maxInListSize, maxBindParameters,
                orElse(other.nullPrecedenceRenderer, nullPrecedenceRenderer),
                orElse(other.constantRenderer, constantRenderer), orElse(other.sequenceRenderer, sequenceRenderer),
                orElse(other.sourceRenderer, sourceRenderer), orElse(other.subqueryRenderer, subqueryRenderer),
                orElse(other.treatRenderer, treatRenderer), orElse(other.metamodel, metamodel),
                orElse(other.operatorGate, operatorGate), orElse(other.operandBinder, operandBinder),
                other.inlinesValues || inlinesValues, orElse(other.nullSafeEquality, nullSafeEquality),
                orElse(other.aggregateRenderer, aggregateRenderer), orElse(other.aggregateGate, aggregateGate),
                orElse(other.entityJoinRenderer, entityJoinRenderer), other.bindings, other.childKeyWithoutJoin,
                orElse(other.uniqueKeys, uniqueKeys), orElse(other.keyJoinProof, keyJoinProof));
    }

    RenderOptions withChildKeyWithoutJoin(boolean enabled) {
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel, operatorGate,
                operandBinder, inlinesValues, nullSafeEquality, aggregateRenderer, aggregateGate, entityJoinRenderer,
                bindings, enabled, uniqueKeys, keyJoinProof);
    }

    /** These options with {@code bindings}, the param values of the query or source body they render (R-COL-40). */
    RenderOptions withBindings(Map<QueryParam<?>, Object> bindings) {
        if (bindings == this.bindings) {
            return this;
        }
        return new RenderOptions(maxInListSize, maxBindParameters, nullPrecedenceRenderer, constantRenderer,
                sequenceRenderer, sourceRenderer, subqueryRenderer, treatRenderer, metamodel, operatorGate,
                operandBinder, inlinesValues, nullSafeEquality, aggregateRenderer, aggregateGate, entityJoinRenderer,
                bindings, childKeyWithoutJoin, uniqueKeys, keyJoinProof);
    }

    /** The param values of the query or source body rendered with these options; empty outside one (R-COL-40). */
    Map<QueryParam<?>, Object> bindings() {
        return bindings;
    }

    private static <T> T orElse(T value, T fallback) {
        return value != null ? value : fallback;
    }

    /** The persistence unit's metamodel, or empty: an {@code ofType} then cannot render (R-FLT-28). */
    Optional<Metamodel> metamodel() {
        return Optional.ofNullable(metamodel);
    }
}
