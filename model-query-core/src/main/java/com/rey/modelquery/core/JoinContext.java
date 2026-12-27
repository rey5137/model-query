package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.criteria.CommonAbstractCriteria;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.ParameterExpression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.CollectionAttribute;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.ListAttribute;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.PluralAttribute;
import jakarta.persistence.metamodel.SetAttribute;
import jakarta.persistence.metamodel.SingularAttribute;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Per-query join state: caches the joins created for one Criteria query by {@link JoinKey}. The only mutable holder
 * of join state (CC-IMM-02); create one per query build and never share it.
 *
 * @implSpec R-COL-02, R-FLT-10, R-FLT-11
 */
@Incubating
public final class JoinContext {

    private record Resolved(From<?, ?> from, Object condition) {}

    /** A cached rendering with the field that produced it, whose joins a later equal field must agree with. */
    private record RenderedExpression(Expression<?> node, ExpressionField<?, ?> field) {}

    /**
     * The memo key of {@link #expression}: the expression and whether the context was left-joining when it rendered.
     */
    private record ExpressionKey(ExpressionField<?, ?> field, boolean leftJoining) {}

    /** A custom exists can replace its correlation with the same row before resolving the path (D-429). */
    private From<?, ?> root;
    /**
     * The entity {@link #root} stands for, which a root column must sit on: its Java type, or the child's root entity
     * when the root is a {@code through} join (D-100), whose type a provider may report otherwise for a collection.
     */
    private final Class<?> rootType;
    private final CriteriaBuilder cb;
    /**
     * Where an {@code exists} sub-query is created; {@code null} for a context made with {@link #of}. Not final: a
     * correlated child's reference points its child context at the parent sub-select while the correlation renders
     * there (R-FCH-25).
     */
    private CommonAbstractCriteria query;
    /** In a nested {@code exists}, the key of the enclosing path that {@link #root} stands for; else {@code null}. */
    private final JoinKey rootKey;
    /** In an {@code exists}, its path and the path's parents up to {@link #root}: always INNER there. */
    private final Set<JoinKey> required;
    /** The database facts this build renders by; the same object in every nested {@code exists}. */
    private final RenderOptions renderOptions;
    private final Map<JoinKey, Resolved> joins = new HashMap<>();
    /**
     * One Criteria node per equal expression and per join mode, so a select item is shared by GROUP BY and ORDER BY
     * (R-COL-19), while an expression first rendered inside {@code or}/{@code not} is not reused outside it, where its
     * columns join as plain columns would instead of as LEFT (R-COL-19, R-FLT-10).
     */
    private final Map<ExpressionKey, RenderedExpression> expressions = new HashMap<>();
    /** Shared by the nested contexts rendering one statement, including sub-queries and through children. */
    private static final class StatementState {
        /** Extra binds from repeated renderings of a memoised expression, reported once by JPA (D-80). */
        int repeatedExpressionBinds;
        boolean customCriteria;
        boolean wrappedFilter;
        boolean writeWhere;
        boolean probingFilters;
        int filterDepth;
        String unsafeCorrelation;
        String unsafeRight;
        final List<CollectionCheck> collectionChecks = new ArrayList<>();
    }

    private final StatementState statementState;
    private RightJoins rightJoins;
    private record CollectionCheck(From<?, ?> outer, From<?, ?> inner, String message) {}

    private From<?, ?> collectionRoot;
    private String collectionPath;
    /**
     * The statement parameters this build's {@code Expr.value} expressions render, and the value each binds, which the
     * executor sets on the {@code TypedQuery} it creates (R-COL-26). Shared with the build's nested contexts, since a
     * sub-query, an {@code exists} and a {@code through} child are one statement.
     */
    private final Map<ParameterExpression<?>, Object> parameters;
    /**
     * The to-one attributes a write's path read by their foreign-key column, each with the column that read it, keyed
     * by the entity owning the attribute so a column resolved against two entity types keeps both, in rendering
     * order: the executor asks the provider whether each foreign key references its target's primary key (R-COL-29,
     * D-136). Shared with the build's nested contexts, as {@link #parameters} is.
     */
    private final Map<ForeignKeyRead, ColumnField<?, ?, ?>> foreignKeyReads;
    /**
     * The sub-select roots this build narrowed through a treat on purpose, in build order, which the provider's
     * preflight expects (R-VND-26, D-157). Shared with the build's nested contexts, as {@link #parameters} is.
     */
    private final List<Declared> narrowings;
    /**
     * The join to each joined source's CTE this statement made, by its table's key (R-SRC-21). Shared with the build's
     * nested contexts, as {@link #parameters} is, so a sub-query reads the statement's join.
     */
    private final Map<JoinKey, JoinedSource> joinedSources;

    @Incubating
    private final List<TrustedKey> trustedKeys = new ArrayList<>();
    private final List<KeyJoinGuard> keyJoinGuards = new ArrayList<>();
    private List<KeyJoinGuard> unprovedKeyJoinGuards;
    private KeyJoinGuard.Projection keyGuardProjection = KeyJoinGuard.Projection.EMPTY;
    /** The narrowing a treat of {@link #root} declares: a path {@code exists}'s correlated root, else none. */
    private ExpectedNarrowing.Kind declares;
    /** This context's entry in {@link #narrowings}, made by the first treat of {@link #root}; else {@code null}. */
    private Declared declared;
    /** The columns read so far on a treat of {@link #root} that declares a narrowing (D-157). */
    private int treatedReads;
    /** The key each join was cached under, which is not the declared key when its type was changed. */
    private final Map<From<?, ?>, JoinKey> keys = new IdentityHashMap<>();
    /** The joins below an entity join that this sub-query reads, by their correlation in it (R-EXE-16). */
    private final Map<From<?, ?>, StatementJoin> correlated = new IdentityHashMap<>();
    /** The sub-query renders the statement's own {@code where} terms over a second root (R-EXE-16). */
    private boolean semiJoin;
    /** The joins of {@link #correlated} whose target this sub-query's WHERE already asks for (D-405). */
    private final Set<From<?, ?>> restricting = Collections.newSetFromMap(new IdentityHashMap<>());
    /**
     * What a sub-query's joins require, rendered in its WHERE instead: the {@code on(...)} conditions of an
     * {@code exists}'s path and INNER joins off its correlated row, and the targets required below an entity join.
     * Read it once the sub-query's terms have rendered, since each may add to it.
     */
    private final List<Predicate> requiredConditions = new ArrayList<>();
    /** In an {@code exists}, its path and the join it resolved to, for a nested {@code exists} to correlate with. */
    private TableField<?, ?> existsPath;
    private boolean negatedExists;
    private From<?, ?> existsFrom;
    private boolean treatsRoot;
    private boolean provenRoute;
    private boolean parentsEquated;
    /** A custom filter on a route without a unique link must use the actual correlated row. */
    private boolean restrictSideJoins;
    /** Joins below a repeated element are made on the enclosing statement, where two tests could share a join. */
    private boolean repeatedElement;
    /** In an {@code exists}, the root of the statement or sub-select it is in, a join for a {@code through} child. */
    private From<?, ?> enclosingRoot;
    /** In an {@code exists} whose path joins no table, the enclosing query's node that holds the row it reads. */
    private From<?, ?> correlatedRow;
    /**
     * That row once more, in the sub-query's own FROM, for an outer join: Hibernate renders every join below a
     * correlated join as {@code INNER} (D-406). By {@link #root}, and by each treat of it that has such a join; empty
     * until one needs it.
     */
    private final Map<From<?, ?>, From<?, ?>> rowAgain = new IdentityHashMap<>();
    /** The node each treat this context made reads, by the treated node. */
    private final Map<From<?, ?>, From<?, ?>> treatedOf = new IdentityHashMap<>();
    /** The attributes from {@link #enclosingRoot} to {@link #root}. */
    private List<String> rootPath = List.of();
    private int leftJoining;
    /**
     * Whether a sub-query's lifted column resolves its path here: a {@code RIGHT} join is then read as {@code LEFT},
     * since it would drop and add rows of this statement (R-FLT-27, D-406).
     */
    private boolean lifting;
    /** A lift through a treat already fails its site check, including when the last step is itself treated. */
    private boolean liftingTreat;
    /**
     * Renders this statement's own reads, for {@link #resolveOwnReads} to learn their {@code RIGHT} joins before a
     * lift makes one of them {@code LEFT}; {@code null} once asked, or for a context no lift shares joins with.
     */
    private Consumer<JoinContext> ownReads;
    /**
     * By declared key, the node each join path and treat was read by: outside every {@code or(...)}, {@code not(...)}
     * and lift, where its declared type holds, or else where it was read first (D-406). It is all a built statement
     * resolves a path by (D-407).
     */
    private final Map<JoinKey, Resolved> readAs = new HashMap<>();
    /** The statement is built: a path resolved now is its node of {@link #readAs}, and no join is made (D-407). */
    private boolean finished;
    /** In the probe of {@link #reads}, each path read, in order; {@code null} everywhere else. */
    private Set<Read> reads;

    /**
     * A join path or a treat read on a root: whether as {@code LEFT}, in an {@code or}/{@code not}, by a lift, and
     * whether its last step is a to-many join. Each step above it is a read of its own, before it.
     */
    record Read(TableField<?, ?> table, boolean left, boolean lifted, boolean toMany) {}

    /** The current {@code add(...)} predicate, whose reads no {@code TreatSite} records (D-156). */
    private Condition custom;
    /** Only the correlation callback of a SubSelect exists, never the sub-select's own where. */
    private boolean existsCorrelation;
    /** Above zero while a CASE condition renders, where an {@code ofType} restricts no row of the statement. */
    private int cases;
    /** Enclosing path-exists scopes preserve OR/NOT semantics when a descendant reads a lifted outer column. */
    private boolean enclosingLeftJoining;
    private int sequencesRefused;
    private int aggregating;
    /**
     * The types every {@code exists} sub-query of this build joined, nested ones included: shared with each nested
     * context, so a bulk write learns whether a sub-query reads its own table (R-WRT-11).
     */
    private final Set<Class<?>> existsJoined;
    /**
     * Inside a correlated sub-select, the enclosing context whose joins a lifted column reuses; {@code null}
     * everywhere else (R-FLT-27).
     */
    private final JoinContext outer;
    /**
     * While a correlated child's correlation renders in its two-root statement, the {@link Outer} it lifted with and
     * the parent root's context its lifts resolve on; {@code null} everywhere else (R-FCH-25).
     */
    private ChildCorrelation childCorrelation;
    /** As {@link #childCorrelation}, while the correlation renders in the engine's per-parent reference. */
    private ChildCorrelation referenceCorrelation;
    /**
     * In a correlated child's parent context: every join renders {@code LEFT}, keyed by its declared join so the
     * parent query's join filter on it replays, and a correlation never changes which parents there are (R-FCH-25).
     */
    private boolean leftJoinsOnly;
    /** In a correlated child's parent context, the join plan table its parents sit under; else {@code null}. */
    private TableField<?, ?> correlationScope;

    /** A correlation's {@link Outer} and the parent context its lifts resolve on (R-FCH-25). */
    private record ChildCorrelation(Outer<?, ?> owner, JoinContext parent) {}

    private boolean readsToOneLeft;
    /** The child load's foreign key that reads by its association's id, or {@code null} (D-266). */
    private ColumnField<?, ?, ?> associationKey;
    /** The parent's key column whose values that foreign key is matched against, or {@code null} (D-266, D-271). */
    private ColumnField<?, ?, ?> associationParentKey;
    private Map<JoinKey, List<Filter>> joinFilters = Map.of();
    /** The filtered keys whose ON this statement (or a semi-join sub-query of it) built (R-COL-39, D-194). */
    private final Set<JoinKey> appliedFilters = new HashSet<>();
    /** A join filter's terms are being rendered: a join created now hangs below the filtered join. */
    private boolean buildingFilter;
    /** The statement runs a {@code QueryCustomizer}, which could add a RIGHT or FULL join (R-AGG-19). */
    private boolean customized;
    /** For a {@link #rootedAt} context, the context its root was joined in; {@code null} everywhere else. */
    private JoinContext rootedIn;
    /**
     * For a {@link #sourceOf} context, the source its root reads; {@code null} everywhere else. A {@code firstBy} over
     * the source root appends its key to break ties, and is refused when the key does not (R-AGG-16).
     */
    private SourceQuery<?> source;
    /**
     * The to-many joins this context itself made, in resolution order: a source's {@code where} predicate that
     * crosses one is {@code MQ1906} (R-SRC-03). A nested {@code exists} joins on a context of its own, so the paths
     * an {@code exists} may legitimately cross are not counted here.
     */
    private final List<Join<?, ?>> toManyJoins = new ArrayList<>();
    /** Where {@link #recordingToMany} collects the plural joins a render reads, or {@code null}. */
    private List<Join<?, ?>> touchedToMany;
    private ChildLoad<?, ?> rankedChild;
    private boolean selectingRankKey;

    private JoinContext(From<?, ?> root, Class<?> rootType, CriteriaBuilder cb, CommonAbstractCriteria query,
            JoinKey rootKey, Set<JoinKey> required, RenderOptions renderOptions, Set<Class<?>> existsJoined) {
        this(root, rootType, cb, query, rootKey, required, renderOptions, existsJoined, null, new StatementState(),
                new LinkedHashMap<>(), new LinkedHashMap<>(), new ArrayList<>(), new HashMap<>());
    }

    private JoinContext(From<?, ?> root, Class<?> rootType, CriteriaBuilder cb, CommonAbstractCriteria query,
            JoinKey rootKey, Set<JoinKey> required, RenderOptions renderOptions, Set<Class<?>> existsJoined,
            JoinContext outer, StatementState statementState, Map<ParameterExpression<?>, Object> parameters,
            Map<ForeignKeyRead, ColumnField<?, ?, ?>> foreignKeyReads, List<Declared> narrowings,
            Map<JoinKey, JoinedSource> joinedSources) {
        this.root = root;
        this.rootType = rootType;
        this.cb = cb;
        this.query = query;
        this.rootKey = rootKey;
        this.required = required;
        this.renderOptions = renderOptions;
        this.existsJoined = existsJoined;
        this.outer = outer;
        this.statementState = statementState;
        this.parameters = parameters;
        this.foreignKeyReads = foreignKeyReads;
        this.narrowings = narrowings;
        this.joinedSources = joinedSources;
    }

    /** A context over {@code root}, the query's root table, rendering with {@link RenderOptions#portable()}. */
    @EngineFacing
    public static JoinContext of(Root<?> root, CriteriaBuilder cb) {
        return new JoinContext(root, root.getJavaType(), cb, null, null, Set.of(), RenderOptions.portable(),
                new HashSet<>());
    }

    /** A context over the root of {@code query}, which can also render {@code exists} sub-queries. */
    static JoinContext of(Root<?> root, CriteriaBuilder cb, CommonAbstractCriteria query, RenderOptions options) {
        return new JoinContext(root, root.getJavaType(), cb, query, null, Set.of(), options, new HashSet<>());
    }

    /**
     * A context with no root, for a write expression that reads no column: an insert's computed value, rendered in a
     * row's {@code VALUES} (R-WRT-53). Resolving a column through it throws {@link IllegalStateException}, which the
     * {@code MQ1613} check of {@code Assignment.Computed} keeps from happening.
     */
    static JoinContext rootless(CriteriaBuilder cb, RenderOptions options) {
        return new JoinContext(null, null, cb, null, null, Set.of(), options, new HashSet<>());
    }

    /**
     * A context of the same query whose root is {@code join}, a join of this context reaching {@code entity}: a
     * {@code through} child's model resolves against it, its columns, joins, filters, {@code exists} and order all
     * under the join, while this context keeps the joins up to it (R-FCH-14, D-100). It shares the render options and
     * the {@code exists} bookkeeping, but not the join cache, so the joins it makes sit below {@code join}.
     */
    /**
     * A context of a read: a column over a to-one association resolves through a {@code LEFT} join, so a row whose
     * foreign key is {@code NULL} is kept (D-124). A write's context keeps the implicit path, as a bulk statement
     * takes no join.
     */
    static JoinContext readOf(Root<?> root, CriteriaBuilder cb, CommonAbstractCriteria query, RenderOptions options) {
        JoinContext ctx = of(root, cb, query, options);
        ctx.readsToOneLeft = true;
        return ctx;
    }

    /**
     * A read context over {@code cte}, the root of a source's columns, for the source model {@code model}: its
     * {@link TableField#source} root resolves to it and its columns read the CTE's field-named elements (R-SRC-10).
     * The {@code model} is the context's root type, so a column's {@code MQ1003} check passes for the source root;
     * {@code source} is what the CTE holds.
     */
    static JoinContext sourceOf(Root<?> cte, Class<?> model, SourceQuery<?> source, CriteriaBuilder cb,
            CommonAbstractCriteria query, RenderOptions options) {
        JoinContext ctx = new JoinContext(cte, model, cb, query, JoinKey.root(model), Set.of(), options,
                new HashSet<>());
        ctx.readsToOneLeft = true;
        ctx.source = Objects.requireNonNull(source, "source");
        return ctx;
    }

    /** The source this context's root reads, or {@code null} for any other root. */
    SourceQuery<?> source() {
        return source;
    }

    JoinContext rootedAt(From<?, ?> join, Class<?> entity) {
        JoinContext ctx = new JoinContext(join, entity, cb, query, null, Set.of(), renderOptions, existsJoined, null,
                statementState, parameters, foreignKeyReads, narrowings, joinedSources);
        ctx.readsToOneLeft = readsToOneLeft;
        ctx.customized = customized;
        ctx.rootedIn = this;
        return ctx;
    }

    /**
     * The context of a correlated child's parent root, {@code parent}, a second root of {@code statement}: it shares
     * this context's bindings but keeps its own join cache, so a self-correlation never resolves a child column on the
     * parent's root. Its joins render {@code LEFT} and replay {@code filters}, the parent query's join filters on the
     * lifted paths; {@code scope} is where the parents sit in the parent query, or {@code null} at its root (R-FCH-25).
     */
    JoinContext correlationParent(Root<?> parent, CommonAbstractCriteria statement, TableField<?, ?> scope,
            Map<JoinKey, List<Filter>> filters) {
        JoinContext ctx = new JoinContext(parent, parent.getJavaType(), cb, statement,
                scope == null ? null : scope.key(), Set.of(), renderOptions, existsJoined, null,
                statementState, parameters, foreignKeyReads, narrowings, new HashMap<>());
        ctx.readsToOneLeft = true;
        ctx.asCorrelationParent(scope, filters);
        return ctx;
    }

    /** A correlated child's parent context: {@code LEFT} joins, under {@code scope}, replaying {@code filters}. */
    private void asCorrelationParent(TableField<?, ?> scope, Map<JoinKey, List<Filter>> filters) {
        leftJoinsOnly = true;
        correlationScope = scope;
        joinFilters = filters;
    }

    /**
     * {@code filters}, a correlated child's correlation, rendered on this child context, with the lifts {@code owner}
     * made resolved on {@code parent}, the parent root's context from {@link #correlationParent} (R-FCH-25).
     */
    List<Predicate> childCorrelation(Outer<?, ?> owner, JoinContext parent, List<Filter> filters) {
        childCorrelation = new ChildCorrelation(owner, parent);
        try {
            return ConditionGroup.toPredicates(filters, this);
        } finally {
            childCorrelation = null;
        }
    }

    /**
     * The per-parent reference of a correlated child: {@code EXISTS} over a sub-select of {@code parentKey}'s root
     * entity, correlated as R-FLT-17's sub-query lift is, with {@code correlation}'s terms and its own bind of the
     * raw parent {@code key}. The sub-select's joins render {@code LEFT} and replay {@code filters}, as
     * {@link #correlationParent}'s do; {@code MQ1311} or {@code MQ1711} for a lift {@code lifts} names that the
     * provider's mapping refuses (R-FCH-25).
     */
    Predicate referenceChildExists(ColumnField<?, ?, ?> parentKey, Object key, List<ColumnField<?, ?, ?>> lifts,
            TableField<?, ?> scope, Map<JoinKey, List<Filter>> filters,
            Function<JoinContext, List<Predicate>> correlation) {
        Subquery<Integer> reference = correlatedSubSelect(SubSelect.of(parentKey), List.of(), Integer.class,
                parent -> cb.literal(1), false, scope == null ? null : scope.key(), parent -> {
                    Root<?> parentRoot = (Root<?>) parent.root;
                    for (ColumnField<?, ?, ?> column : lifts) {
                        column.table().checkToOneLift(parentRoot.getModel(), column);
                    }
                    parent.asCorrelationParent(scope, filters);
                    Path<?> id = parentKey.path(parent);
                    var terms = new ArrayList<>(correlation.apply(parent));
                    terms.add(renderOptions.inlinesValues()
                            ? cb.equal(id, ValueOperands.attributeOperand(parent, parentKey, id, key,
                                    parentKey.toString()))
                            : cb.equal(id, key));
                    return terms;
                });
        return cb.exists(reference);
    }

    /** The statement or sub-query this context's paths and sub-queries belong to. */
    CommonAbstractCriteria statement() {
        return query;
    }

    /**
     * In the reference's parent sub-select, {@code filters} rendered on the child context it is correlated to, with
     * {@code owner}'s lifts resolved on this parent context. While they render, the child context creates its
     * sub-queries here, so a path {@code exists} in the correlation nests under the parent sub-select (R-FCH-25).
     */
    List<Predicate> renderReferenceCorrelation(Outer<?, ?> owner, List<Filter> filters) {
        // The child's paths still resolve on the enclosing query while nested EXISTS renders under the parent.
        CommonAbstractCriteria statement = outer.query;
        outer.query = query;
        try {
            return outer.referenceCorrelation(owner, this, filters);
        } finally {
            outer.query = statement;
        }
    }

    /** As {@link #childCorrelation}, for the per-parent reference. */
    List<Predicate> referenceCorrelation(Outer<?, ?> owner, JoinContext parent, List<Filter> filters) {
        referenceCorrelation = new ChildCorrelation(owner, parent);
        try {
            return ConditionGroup.toPredicates(filters, this);
        } finally {
            referenceCorrelation = null;
        }
    }

    boolean readsToOneLeft() {
        return readsToOneLeft;
    }

    /**
     * Arms this statement's {@code key}, a child load's foreign key matched against the values of the parent's
     * {@code parentKey}, to read through its association's id without joining the association, when it can (D-266):
     * only when {@code parentKey} proves the keys are ids of the association's entity as the parent read saw them
     * (D-271). Per-build state, never part of a definition (INV-9).
     */
    void keyByAssociation(ColumnField<?, ?, ?> key, ColumnField<?, ?, ?> parentKey) {
        this.associationKey = renderOptions.childKeyWithoutJoin ? key : null;
        this.associationParentKey = parentKey;
    }

    /** The parent's key column {@link #keyByAssociation} armed with its foreign key, or {@code null}. */
    ColumnField<?, ?, ?> associationParentKey() {
        return associationParentKey;
    }

    /** Whether {@code column} is the key {@link #keyByAssociation} armed. */
    boolean isAssociationKey(ColumnField<?, ?, ?> column) {
        return associationKey != null && associationKey.equals(column);
    }

    /** Request-bound ON terms, kept on the statement rather than its shared definitions (R-COL-39). */
    void joinFilters(Map<TableField<?, ?>, List<Filter>> filters) {
        var bound = new HashMap<JoinKey, List<Filter>>();
        filters.forEach((table, terms) -> bound.put(table.key(), terms));
        joinFilters = Map.copyOf(bound);
    }

    List<Predicate> joinFilter(JoinKey key) {
        List<Filter> terms = joinFilters.get(key);
        if (terms == null) {
            return List.of();
        }
        appliedFilters.add(key);
        return renderJoinFilter(terms);
    }

    private List<Predicate> renderJoinFilter(List<Filter> terms) {
        boolean previous = buildingFilter;
        buildingFilter = true;
        try {
            return ConditionGroup.toPredicates(terms, this);
        } finally {
            buildingFilter = previous;
        }
    }

    /** {@code key}, or the nearest join above it, that a {@code joinFilter(...)} binds; {@code null} for none. */
    JoinKey filteredAtOrAbove(JoinKey key) {
        for (JoinKey node = key; node != null; node = node.parent()) {
            if (joinFilters.containsKey(node)) {
                return node;
            }
        }
        return null;
    }

    /** The filters {@code inner}, a semi-join sub-query of this statement, applied count for this statement. */
    void adoptJoinFilters(JoinContext inner) {
        appliedFilters.addAll(inner.appliedFilters);
    }

    /** Content must actually apply every filtered join key, including its type and alias (R-COL-39, D-194). */
    void checkJoinFilters() {
        for (JoinKey key : joinFilters.keySet()) {
            if (!appliedFilters.contains(key)) {
                throw JoinFilterChecks.refused("joinFilter(...): the content statement never creates the "
                        + key.describe());
            }
        }
    }

    void checkJoinFilterId(ColumnField<?, ?, ?> column, JoinKey key) {
        if (joinFilters.containsKey(key)) {
            throw JoinFilterChecks.refused(column + ": an id-form column reads this joinFilter(...) join; "
                    + "map the foreign key as a basic column instead");
        }
    }

    /** Records that the statement this context renders runs a {@code QueryCustomizer} (R-AGG-19). */
    void customized(boolean customized) {
        this.customized = customized;
        statementState.customCriteria |= customized;
    }

    boolean customized() {
        return customized;
    }

    /** Whether a customizer or a user predicate could have added provider-only joins (R-VND-36). */
    @EngineFacing
    @Incubating
    public boolean hasCustomCriteria() {
        return statementState.customCriteria;
    }

    /**
     * Whether {@code node} is a treated node this context, an enclosing one, or the one a {@link #rootedAt} root was
     * joined in, made (R-COL-35).
     */
    boolean treatedNode(From<?, ?> node) {
        for (JoinContext ctx = this; ctx != null; ctx = ctx.outer != null ? ctx.outer : ctx.rootedIn) {
            JoinKey key = ctx.keys.get(node);
            if (key != null) {
                return key.type() == null;
            }
        }
        return false;
    }

    /** Records that {@code column}, a to-one of {@code entity}, rendered as its foreign-key column (R-COL-29). */
    void readByForeignKey(ColumnField<?, ?, ?> column, Class<?> entity) {
        foreignKeyReads.putIfAbsent(new ForeignKeyRead(entity, column.name(), true), column);
    }

    /**
     * Records that {@code column}, a to-one of {@code entity}, itself or through embeddables, rendered by its entity,
     * which the provider reads from the foreign key unless it always joins the target (D-423).
     */
    void readByEntity(ColumnField<?, ?, ?> column, Class<?> entity) {
        foreignKeyReads.putIfAbsent(new ForeignKeyRead(entity, column.name(), false), column);
    }

    /** Records the foreign-key reads {@code other}, a context of a scratch sub-query of this statement, made. */
    void adoptForeignKeyReads(JoinContext other) {
        other.foreignKeyReads.forEach(foreignKeyReads::putIfAbsent);
    }

    /**
     * A to-one attribute of an entity that a build rendered as its foreign-key column, by its target's id (R-COL-29)
     * or by its entity (D-423).
     */
    record ForeignKeyRead(Class<?> entity, String attribute, boolean byId) {
    }

    /** The to-one attributes this build rendered as their foreign-key column, each with its column (R-COL-29). */
    Map<ForeignKeyRead, ColumnField<?, ?, ?>> foreignKeyReads() {
        return Collections.unmodifiableMap(foreignKeyReads);
    }

    /**
     * A sub-select root a build narrowed on purpose, gaining each subtype a treat of it reads, unless an {@code or}
     * read a column of the treated root in only some of its branches (D-157).
     */
    private static final class Declared {
        final ExpectedNarrowing.Kind kind;
        final Class<?> entity;
        final Set<Class<?>> types = new LinkedHashSet<>();
        boolean whole;

        Declared(ExpectedNarrowing.Kind kind, Class<?> entity) {
            this.kind = kind;
            this.entity = entity;
        }
    }

    /**
     * The sub-select roots this build narrowed through a treat on purpose so far, in build order, each with every
     * subtype it was treated as: only the correlated root of a path {@code exists}, and not one an {@code or} keeps
     * whole. Nothing else is declared, so the preflight refuses any other narrowing (R-VND-26, D-157).
     */
    List<ExpectedNarrowing> expectedNarrowings() {
        return narrowings.stream().filter(each -> !each.whole)
                .map(each -> new ExpectedNarrowing(each.kind, each.entity, each.types)).toList();
    }

    /** The columns read so far on a treat of this context's root that declares a narrowing (D-157). */
    int treatedReads() {
        return treatedReads;
    }

    /**
     * Withdraws the narrowing a treat of this context's root declared: an {@code or} read a column of the treated
     * root in some of its branches only, and Hibernate, measured on 6.6 and 7.4, then reads the root whole. A
     * provider that narrows it anyway is refused by the preflight, which expects nothing of it (D-157).
     */
    void readsTreatedRootUnevenly() {
        if (declared != null) {
            declared.whole = true;
        }
    }

    /** Whether an {@code exists} sub-query of this build rendered so far, at any depth (R-WRT-11). */
    boolean renderedExists() {
        return !existsJoined.isEmpty();
    }

    /** The types the {@code exists} sub-queries of this build joined so far, at any depth (R-WRT-11). */
    Set<Class<?>> existsJoined() {
        return Collections.unmodifiableSet(existsJoined);
    }

    From<?, ?> root() {
        if (root == null) {
            throw new IllegalStateException("a write expression's context has no root, so it resolves no column");
        }
        return root;
    }

    /**
     * The to-many joins this context itself made, in resolution order. A source's {@code where} predicate that made
     * one is {@code MQ1906}: two conditions on one joined line would match different lines, so the predicate is
     * refused and the user points it at {@code Filters.exists(path, inner)} (R-SRC-03).
     */
    List<Join<?, ?>> toManyJoins() {
        return Collections.unmodifiableList(toManyJoins);
    }

    /** The entity the root stands for, which a column on a root must sit on. */
    Class<?> rootType() {
        return rootType;
    }

    JoinKey rootKey() {
        return rootKey;
    }

    CriteriaBuilder cb() {
        return cb;
    }

    /**
     * The Criteria node for {@code field}, rendering it once per equal expression and join mode in this statement
     * (R-COL-19): selection, group key, order key and filters of one statement share the node, so a provider that
     * references select items by identity renders {@code GROUP BY} and {@code ORDER BY} as references. An expression
     * rendered while left-joining (inside {@code or}/{@code not}, {@link #leftJoining}) is not shared with one rendered
     * outside it: the columns inside it must join as plain columns outside and as LEFT inside (R-COL-19, R-FLT-10).
     */
    Expression<?> expression(ExpressionField<?, ?> field, Supplier<Expression<?>> render) {
        // Not computeIfAbsent: render() renders the field's nested expressions through this same map, and HashMap
        // forbids a mapping function that modifies the map (R-COL-19).
        ExpressionKey key = new ExpressionKey(field, leftJoining > 0);
        RenderedExpression existing = expressions.get(key);
        if (existing != null) {
            // An equal field may sit on a join of the same key but another on(...) that never resolves here.
            JoinFilterChecks.sameOnConditions(existing.field(), field);
            // The node repeats in the statement, so its values bind once more each; JPA reports the shared node once.
            statementState.repeatedExpressionBinds += field.binds();
            return existing.node();
        }
        Expression<?> rendered = java.util.Objects.requireNonNull(render.get(), "rendered");
        expressions.put(key, new RenderedExpression(rendered, field));
        return rendered;
    }

    /** The ranked body binds its own values and repeats the statement's key parameters (R-FCH-27). */
    @EngineFacing
    public void addRankedBinds(BuiltQuery<?> body, List<? extends OrderField<?, ?>> orders, int keys,
            boolean configuredNulls) {
        addSubqueryBinds(body.joins());
        int extra = keys;
        // The outer order references a position and the window drops its selection (D-80).
        // An emulated null test renders the operand again in both orders (D-348).
        var seen = new HashSet<ExpressionField<?, ?>>();
        for (var order : orders) {
            if (order.column() instanceof ExpressionField<?, ?> expression) {
                extra -= expression.binds();
                if (seen.add(expression)) {
                    extra -= expression.binds();
                }
                if (order.repeatsOperand(renderOptions, body.query(), configuredNulls)) {
                    extra += 2 * expression.binds();
                }
            }
        }
        extra += rankedPadding(body.query());
        // KeyJoinGuard.select already charged the outer filters when it added the guard columns.
        if (keyGuardProjection.checks().isEmpty()) {
            extra += rankedPadding((CriteriaQuery<?>) query);
        }
        statementState.repeatedExpressionBinds += extra;
    }

    private int rankedPadding(CriteriaQuery<?> statement) {
        return renderOptions.entityJoinRenderer().map(renderer -> renderer.keyGuardPaddingBinds(statement))
                .orElseGet(OptionalInt::empty)
                .orElseThrow(() -> new ModelQueryConfigurationException(MqCode.MQ4014,
                        "the provider cannot bound bind padding for a ranked child"));
    }

    /** The additional binds from repeated expressions and collection parameter expansion (R-COL-19, D-80). */
    @EngineFacing
    public int repeatedExpressionBinds() {
        return statementState.repeatedExpressionBinds + keyGuardProjection.repeatedBinds();
    }

    /** Resolves the node and reports its bind charge separately, in case the projection already holds it. */
    <T> T uncharged(Supplier<T> resolve, int[] charged) {
        int before = statementState.repeatedExpressionBinds;
        T node = resolve.get();
        charged[0] = statementState.repeatedExpressionBinds - before;
        statementState.repeatedExpressionBinds = before;
        return node;
    }

    /**
     * A statement parameter of {@code type} for an {@code Expr.value} of {@code value}, recorded for the executor to
     * bind on the statement that renders it (R-COL-26). The value never reaches SQL as a literal.
     */
    ParameterExpression<?> parameter(Class<?> type, Object value) {
        ParameterExpression<?> parameter = cb.parameter(type);
        parameters.put(parameter, value);
        return parameter;
    }

    /** A key list is one Criteria parameter, but still binds one SQL value per key (R-FCH-05). */
    ParameterExpression<?> collectionParameter(List<?> values) {
        statementState.repeatedExpressionBinds += Math.max(0, values.size() - 1);
        return parameter(List.class, values);
    }

    /** A statement parameter of {@code type} nothing binds: a key-group param of a check build (R-FCH-18). */
    ParameterExpression<?> unboundParameter(Class<?> type) {
        return cb.parameter(type);
    }

    /**
     * The value the query or source body this context renders binds {@code param} to (R-COL-40). {@code build()}
     * refuses a query that reads a param it doesn't bind, so only a statement the engine renders with no query's
     * bindings gets here without one.
     *
     * @throws ModelQueryDefinitionException {@code MQ1512} when nothing this statement renders for binds
     *     {@code param}
     */
    Object bound(QueryParam<?> param) {
        Object value = renderOptions.bindings().get(param);
        if (value == null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1512, "the param " + param + " is read by a statement "
                    + "that carries no binding of it: only a ModelQuery or a SourceQuery binds a param, and a write or "
                    + "an engine-built statement over neither cannot");
        }
        return value;
    }

    /**
     * Where {@link ValueOperands#valueOperand} records the parameters it makes, an {@code OperandBinder}'s included,
     * to bind on the statement that renders them, as {@link #parameter(Class, Object)} records its own (R-FLT-08,
     * R-FLT-21).
     */
    ParameterSink sink() {
        return new ParameterSink() {
            @Override
            public boolean binds(ParameterExpression<?> parameter) {
                return parameters.containsKey(parameter);
            }

            @Override
            public void add(ParameterExpression<?> parameter, Object value) {
                parameters.put(parameter, value);
            }
        };
    }

    /**
     * The statement parameters this build's {@code Expr.value} expressions rendered and the value each binds, which
     * the executor sets on the {@code Query} it creates, every clause of the statement and its sub-queries included
     * (R-COL-26). Empty for a build that renders none.
     *
     * @return an unmodifiable view, in rendering order
     */
    @EngineFacing
    public Map<ParameterExpression<?>, Object> statementParameters() {
        return Collections.unmodifiableMap(parameters);
    }

    /**
     * Adds the repeats and the statement parameters {@code rendered} counted, a context of its own whose sub-query
     * this statement keeps, such as a write's {@code EXISTS} (R-COL-19, R-COL-26, D-80).
     */
    void addSubqueryBinds(JoinContext rendered) {
        addBodyParameters(rendered);
        statementState.repeatedExpressionBinds += rendered.statementState.repeatedExpressionBinds;
    }

    /**
     * Records {@code join}, this statement's join to the CTE of the source whose table's key is {@code key}, made from
     * {@code outer} as an INNER join or not; {@code firstKey} names the CTE column of the source's first key field,
     * which a count of the joined table counts (R-SRC-21, R-AGG-19).
     */
    void joinSource(JoinKey key, From<?, ?> join, From<?, ?> outer, boolean inner, String firstKey) {
        joinedSources.put(key, new JoinedSource(this, join, outer, inner, join.get(firstKey), false));
    }

    /**
     * The join this statement made to the joined source whose table's key is {@code key} (R-SRC-21).
     *
     * @throws ModelQueryDefinitionException {@code MQ1003} when the query binds no such join: a column of
     *     {@code owner} sits on a table the statement does not read
     */
    From<?, ?> joinedSource(JoinKey key, String owner) {
        return bound(key, owner).join();
    }

    /**
     * What a count of the joined source whose table's key is {@code key} counts: the CTE column of the source's first
     * key field, null exactly where a LEFT join matched no source row, so an unmatched row counts 0 (R-AGG-19).
     *
     * @throws ModelQueryDefinitionException {@code MQ1003} when the query binds no such join
     */
    Path<?> joinedSourceKey(JoinKey key, String owner) {
        return bound(key, owner).key();
    }

    /**
     * The joined source whose first key column {@code counted} is, as {@link #joinedSourceKey} returned it, or
     * {@code null} for any other expression (R-AGG-19).
     */
    JoinedSource joinedSourceCounted(Expression<?> counted) {
        for (JoinedSource joined : joinedSources.values()) {
            if (joined.key() == counted) {
                return joined;
            }
        }
        return null;
    }

    /** Registers an entity join, its attached root, kind and first id path (R-AGG-19). */
    void joinEntity(JoinKey key, From<?, ?> join, From<?, ?> outer, boolean inner, Path<?> firstId) {
        joinedSources.put(key, new JoinedSource(this, join, outer, inner, firstId, true));
    }

    void guardKeyJoin(KeyJoinGuard guard) {
        keyJoinGuards.add(guard);
        unprovedKeyJoinGuards = null;
    }

    List<KeyJoinGuard> keyJoinGuards() {
        if (keyJoinGuards.isEmpty()) {
            return List.of();
        }
        // Building the criteria may be part of structural preflight, which cannot run a catalog statement.
        if (unprovedKeyJoinGuards == null) {
            unprovedKeyJoinGuards = keyJoinGuards.stream()
                    .filter(guard -> guard.join().needsKeyCheck(renderOptions)).toList();
        }
        return unprovedKeyJoinGuards;
    }

    KeyJoinGuard.Projection keyGuardProjection() {
        return keyGuardProjection;
    }

    void keyGuardProjection(KeyJoinGuard.Projection projection) {
        this.keyGuardProjection = projection;
    }

    KeyJoinGuard.Count rowKeyGuard(KeyJoinGuard guard) {
        EntityJoin<?, ?> join = guard.join();
        Subquery<Long> subquery = query.subquery(Long.class);
        Root<?> target = subquery.from(join.entity());
        var terms = new ArrayList<>(guard.matches().apply(target));
        var filters = joinFilters.getOrDefault(join.root().key(), List.of());
        if (!filters.isEmpty()) {
            var inner = keyGuardContext(join, target, subquery);
            terms.addAll(inner.renderJoinFilter(filters));
            addSubqueryBinds(inner);
        }
        subquery.select(cb.count(cb.literal(1))).where(terms.toArray(Predicate[]::new));
        return new KeyJoinGuard.Count(subquery, () -> {
            if (filters.isEmpty() && join.when().isEmpty()) {
                return 0;
            }
            return renderOptions.entityJoinRenderer().orElseThrow().keyGuardBinds(subquery).orElseThrow(
                    () -> new ModelQueryConfigurationException(MqCode.MQ4014,
                            join + ": the provider cannot count binds of a repeated filtered key guard"));
        });
    }

    BuiltQuery.KeyCheck statementKeyGuard(CriteriaQuery<?> checks, KeyJoinGuard guard) {
        EntityJoin<?, ?> join = guard.join();
        Subquery<Integer> duplicate = checks.subquery(Integer.class);
        Root<?> target = duplicate.from(join.entity());
        JoinContext inner = keyGuardContext(join, target, duplicate);
        var terms = new ArrayList<>(inner.renderJoinFilter(joinFilters.getOrDefault(join.root().key(), List.of())));
        List<Expression<?>> keys = join.onKey().stream()
                .<Expression<?>>map(pair -> ModelQuery.entityId(target, pair.attribute())).toList();
        if (keys.size() == 1) {
            Expression<?> key = keys.get(0);
            duplicate.select(cb.<Integer>selectCase().when(cb.notEqual(cb.countDistinct(key), cb.count(key)), 1)
                    .otherwise(0)).where(terms.toArray(Predicate[]::new));
            return new BuiltQuery.KeyCheck(join, duplicate, inner);
        }
        keys.forEach(key -> terms.add(cb.isNotNull(key)));
        duplicate.select(cb.literal(1)).where(terms.toArray(Predicate[]::new)).groupBy(keys)
                .having(cb.gt(cb.count(cb.literal(1)), 1L));
        Expression<Integer> flag = cb.<Integer>selectCase().when(cb.exists(duplicate), 1).otherwise(0);
        return new BuiltQuery.KeyCheck(join, flag, inner);
    }

    @Incubating
    List<TrustedKey> trustedKeys() {
        return List.copyOf(trustedKeys);
    }

    @Incubating
    void trustKey(String model, EntityJoin<?, ?> join, UniqueKey resolved) {
        var key = new TrustedKey(model, join, resolved, joinFilters.getOrDefault(join.root().key(), List.of()),
                renderOptions);
        key.warn();
        trustedKeys.add(key);
    }

    @Incubating
    List<Predicate> keyAuditFilter(EntityJoin<?, ?> join, Root<?> target, List<Filter> terms) {
        joinEntity(join.root().key(), target, target, false, null);
        return renderJoinFilter(terms);
    }

    private JoinContext keyGuardContext(EntityJoin<?, ?> join, Root<?> target, Subquery<?> subquery) {
        var inner = JoinContext.of(target, cb, subquery, renderOptions);
        inner.joinEntity(join.root().key(), target, target, false, null);
        return inner;
    }

    /** Resolves a registered entity join, never falling back to the statement root (R-SRC-23). */
    From<?, ?> joinedEntity(JoinKey key, String owner) {
        JoinedSource joined = joinedSources.get(key);
        if (joined == null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1003, owner + ": the query binds no entity joined as '"
                    + key.alias() + "'; bind it with joinEntity(...)");
        }
        return joined.join();
    }

    /** Whether this statement has an entity join. */
    boolean joinsEntity() {
        return joinedSources.values().stream().anyMatch(JoinedSource::entity);
    }

    /** Whether this statement registered the node as an entity join (R-AGG-19). */
    boolean isJoinedEntity(From<?, ?> node) {
        JoinedSource joined = joinedSourceNode(node);
        return joined != null && joined.entity();
    }

    /** The statement record for a joined source or entity node, independent of its provider type (R-AGG-19). */
    JoinedSource joinedSourceNode(From<?, ?> node) {
        for (JoinedSource joined : joinedSources.values()) {
            if (joined.join() == node) {
                return joined;
            }
        }
        return null;
    }

    /**
     * Whether a column read through {@code node} may read NULL for want of a joined row: the node is a LEFT joined
     * source or entity join by its statement record, a provider {@link Join} that is not INNER, or a treated node.
     * Either the record or the provider's join type saying outer is enough, because the record decides for a joined
     * source and the node type for any other join (R-AGG-19, R-EXE-12, INV-6).
     */
    @EngineFacing
    public boolean readsThroughOuterJoin(From<?, ?> node) {
        JoinedSource joined = joinedSourceNode(node);
        if (joined != null && !joined.inner()) {
            return true;
        }
        return treatedNode(node) || node instanceof Join<?, ?> join && join.getJoinType() != JoinType.INNER;
    }

    private JoinedSource bound(JoinKey key, String owner) {
        JoinedSource joined = joinedSources.get(key);
        if (joined == null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1003, owner + ": the query binds no source joined as '"
                    + key.alias() + "'; bind it with joinSource(...)");
        }
        return joined;
    }

    /**
     * A bound source or entity join, its attached root and count identity. INNER joins continue the row-count walk
     * through the attached root; LEFT joins stop it (R-AGG-19). {@code statement} is the context it was joined in,
     * which a sub-query makes the to-one joins below an entity join on (R-EXE-16).
     */
    record JoinedSource(JoinContext statement, From<?, ?> join, From<?, ?> outer, boolean inner, Path<?> key,
            boolean entity) {}

    /**
     * Makes the joined sources of {@code statement} readable here, a context of its own over a second root of the same
     * statement, such as a semi-join's sub-query, which reads the statement's joins (R-SRC-21) and makes the to-one
     * joins its terms need below an entity join there too (R-EXE-16).
     */
    void adoptJoinedSources(JoinContext statement) {
        semiJoin = true;
        joinedSources.putAll(statement.joinedSources);
    }

    /**
     * As {@link #adoptJoinedSources}, for a throwaway statement that only renders filters: each entity join gets the
     * stand-in {@code standIn} makes of its entity, under the join's key, so a to-one path below it is not joined on
     * the statement's own node (R-EXE-16). A joined CTE source stays the statement's, since nothing joins below it.
     */
    void adoptForProbe(JoinContext statement, Function<Class<?>, From<?, ?>> standIn) {
        statement.joinedSources.forEach((key, joined) -> joinedSources.put(key,
                joined.entity() ? standInFor(joined, standIn.apply(joined.join().getJavaType())) : joined));
    }

    private JoinedSource standInFor(JoinedSource joined, From<?, ?> entity) {
        var ids = EntityJoin.idAttributes(((Root<?>) entity).getModel());
        return new JoinedSource(this, entity, root(), joined.inner(),
                ModelQuery.entityId(entity, ids.keySet().iterator().next()), true);
    }

    /**
     * Adds the statement parameters {@code rendered} recorded, the context of a body this statement registers, such
     * as a source's CTE body, to bind on this statement (R-COL-26, R-FLT-08).
     */
    void addBodyParameters(JoinContext rendered) {
        if (statementState.unsafeRight == null) {
            statementState.unsafeRight = rendered.statementState.unsafeRight;
        }
        if (statementState != rendered.statementState) {
            statementState.collectionChecks.addAll(rendered.statementState.collectionChecks);
        }
        statementState.customCriteria |= rendered.hasCustomCriteria();
        for (ParameterExpression<?> parameter : rendered.parameters.keySet()) {
            if (parameters.containsKey(parameter)) {
                // Only a provider's operand binder reusing a parameter gets here: cb.parameter is new on every call.
                throw new ModelQueryDefinitionException(MqCode.MQ1502, "a sub-query binds a parameter its statement "
                        + "already binds: the provider's operand binder must make a new parameter on every call");
            }
        }
        parameters.putAll(rendered.parameters);
        trustedKeys.addAll(rendered.trustedKeys);
    }

    /**
     * The options this build renders by: how an engine path outside {@code core} that adds its own values to the
     * statement, such as a keyset cursor, binds them by {@link ValueOperands#valueOperand}'s rule (R-FLT-08, D-177).
     */
    @EngineFacing
    public RenderOptions renderOptions() {
        return renderOptions;
    }

    /**
     * The provider's column-typed constant renderer this build renders by, or empty when it has none and a typed
     * constant is then {@code MQ1508} (R-COL-27). How {@code core}'s expressions reach the provider capability, so
     * {@code core} names no provider (INV-7).
     */
    Optional<ConstantRenderer> constantRenderer() {
        return renderOptions.constantRenderer();
    }

    /**
     * The provider's renderer of a sequence's next value this build renders by, or empty when the vendor or the
     * provider has none and {@code Expr.nextval} is then {@code MQ1509} (R-COL-28). How {@code core}'s expressions
     * reach the provider capability, so {@code core} names no provider (INV-7).
     */
    Optional<SequenceRenderer> sequenceRenderer() {
        return renderOptions.sequenceRenderer();
    }

    /** Whether the clause being rendered refuses a sequence value: a filter, an order or a group key (R-COL-28). */
    boolean sequencesRefused() {
        return sequencesRefused > 0;
    }

    void treatsRoot(boolean treated) {
        treatsRoot = treated;
    }

    /** A term rendered alone cannot establish which error takes precedence in the whole clause. */
    void probeFilters() {
        statementState.probingFilters = true;
    }

    /** Let existing diagnostics in any term of the filter tree take precedence over MQ1325 (D-429). */
    <R> R renderFilters(Supplier<R> render) {
        statementState.filterDepth++;
        try {
            R result = withoutSequences(render);
            if (statementState.filterDepth == 1 && statementState.unsafeCorrelation != null) {
                throw new ModelQueryDefinitionException(MqCode.MQ1325, statementState.unsafeCorrelation);
            }
            return result;
        } finally {
            if (--statementState.filterDepth == 0) {
                statementState.unsafeCorrelation = null;
            }
        }
    }

    /** Runs {@code render} as a clause that refuses {@code Expr.nextval}: a filter, an order or a group key. */
    <R> R withoutSequences(Supplier<R> render) {
        sequencesRefused++;
        try {
            return render.get();
        } finally {
            sequencesRefused--;
        }
    }

    /**
     * Runs {@code render} with every INNER join it is the first to need resolved as LEFT, because an INNER join made
     * for one {@code or} branch would remove rows another branch matches. An INNER join made before is reused, since
     * its rows are already required (R-FLT-10).
     */
    <R> R leftJoining(Supplier<R> render) {
        leftJoining++;
        try {
            return render.get();
        } finally {
            leftJoining--;
        }
    }

    /**
     * Runs {@code render}, an {@code add(...)} predicate, refusing any subtype treat it reaches: its condition records
     * no column, so no {@code TreatSite} reports the read and the provider's table never checked it (D-156).
     */
    <R> R custom(Condition condition, Supplier<R> render) {
        statementState.customCriteria = true;
        Condition previous = custom;
        custom = condition;
        try {
            return render.get();
        } finally {
            custom = previous;
        }
    }

    /** Runs {@code render}, a CASE condition, whose {@code ofType} declares no restriction (D-158). */
    <R> R inCase(Supplier<R> render) {
        cases++;
        try {
            return render.get();
        } finally {
            cases--;
        }
    }

    /**
     * {@code TYPE(table)}, the exact entity class of its rows (R-COL-36).
     *
     * @throws ModelQueryConfigurationException {@code MQ4014} without the provider's {@code TreatRenderer}: JPA
     *     leaves a type read outside {@code WHERE} to the provider, so it renders only where the provider's table
     *     checks it (R-VND-26)
     */
    Expression<?> type(TableField<?, ?> table, String description) {
        requireTreatRenderer(description);
        return table.resolve(this).type();
    }

    /**
     * {@code TYPE(table) IN (...)} over every concrete mapped entity assignable to one of {@code types}, read from the
     * metamodel so a grandchild and an {@code orm.xml} subtype count, or its negation, ORed with
     * {@code TYPE(table) IS NULL} over a node reached through a LEFT join (R-FLT-28). A top-level {@code ofType} of
     * the statement over its untreated root declares its restriction for the preflight (D-158).
     *
     * @throws ModelQueryDefinitionException {@code MQ1106} for a type the metamodel does not map as an entity, or one
     *     that is not the node's entity or a subtype of it
     * @throws ModelQueryConfigurationException {@code MQ4014} without the provider's {@code TreatRenderer} or the
     *     persistence unit's metamodel
     */
    Predicate ofType(TableField<?, ?> table, List<Class<?>> types, boolean negated, String description) {
        requireTreatRenderer(description);
        Metamodel metamodel = renderOptions.metamodel().orElseThrow(() -> new ModelQueryConfigurationException(
                MqCode.MQ4014, description + ": an ofType needs the persistence unit's metamodel, which the executor "
                        + "gives with its renderers (RenderOptions#withMetamodel)"));
        From<?, ?> from = table.resolve(this);
        Class<?> node = from.getJavaType();
        var mapped = new HashSet<Class<?>>();
        for (EntityType<?> entity : metamodel.getEntities()) {
            mapped.add(entity.getJavaType());
        }
        for (Class<?> type : types) {
            if (!mapped.contains(type) || !node.isAssignableFrom(type)) {
                throw new ModelQueryDefinitionException(MqCode.MQ1106, description + ": " + type.getName()
                        + (mapped.contains(type) ? " is not " + node.getSimpleName() + " or a subtype of it"
                                : " is not a mapped entity"));
            }
        }
        // By name, so the IN list is the same on every run (R-COL-36).
        var expanded = new TreeSet<Class<?>>(Comparator.comparing(Class::getName));
        for (Class<?> entity : mapped) {
            if (!Modifier.isAbstract(entity.getModifiers())
                    && types.stream().anyMatch(type -> type.isAssignableFrom(entity))) {
                expanded.add(entity);
            }
        }
        if (expanded.isEmpty()) {
            // An abstract type with no concrete subtype: no row has it.
            return negated ? cb.conjunction() : cb.disjunction();
        }
        Expression<?> type = from.type();
        // Type literals, not binds: the provider's preflight reads them to attribute the restriction (D-158).
        Predicate in = type.in(expanded.stream().map(cb::literal).toArray(Expression<?>[]::new));
        if (negated) {
            // An absent LEFT join's unknown IN falls to the ELSE, so its row is kept. Not an OR: Hibernate 7.4.14
            // prunes the subtype joins of a LEFT-joined node's type read under one (D-203).
            return TreatChecks.joinUse(table.key()) == TreatUse.LEFT_JOIN
                    ? cb.equal(cb.selectCase().when(in, 1).otherwise(0), 0)
                    : cb.not(in);
        }
        // Only the statement's untreated root declares: the preflight matches the declaration to the single root of
        // its entity, so a joined node of the same entity, such as a self-join, must not vouch for it (D-158).
        if (query instanceof CriteriaQuery<?> criteria && table.rootEntity() != null
                && criteria.getRoots().contains(from) && leftJoining == 0 && !enclosingLeftJoining && custom == null
                && cases == 0) {
            var declaration = new Declared(ExpectedNarrowing.Kind.TYPE_RESTRICTION, table.rootEntity());
            declaration.types.addAll(expanded);
            narrowings.add(declaration);
        }
        return in;
    }

    private void requireTreatRenderer(String description) {
        if (renderOptions.treatRenderer().isEmpty()) {
            throw new ModelQueryConfigurationException(MqCode.MQ4014, description
                    + ": a type read needs the provider's TreatRenderer (ProviderSupport#treats(emf))");
        }
    }

    /**
     * Renders one filter on a fresh entity root correlated to the statement's root (R-SPR-19, R-SPR-20).
     * Returns {@code null} for a null predicate so {@link Filters#add} can report {@code MQ1305}.
     */
    @EngineFacing
    public <E> Predicate wrap(TableField<E, E> table, BiFunction<Root<E>, CriteriaBuilder, Predicate> render) {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(render, "render");
        String label = filterLabel(table);
        if (query == null) {
            throw cannotWrap(label, "there is no enclosing statement");
        }
        if (existsCorrelation || existsPath != null || childCorrelation != null || referenceCorrelation != null
                || root.isCorrelated()) {
            throw cannotWrap(label, "the root is correlated");
        }
        if (cases > 0 || aggregating()) {
            throw cannotWrap(label, "a CASE condition or aggregate filter cannot read the ungrouped root");
        }
        Root<E> outerRoot = ownRoot(table, label);
        Subquery<Integer> sub = query.subquery(Integer.class);
        Root<E> inner = sub.from(table.rootEntity());
        statementState.wrappedFilter = true;
        Predicate condition = render.apply(inner, cb);
        recordWrappedReads(inner, label, Collections.newSetFromMap(new IdentityHashMap<>()));
        if (condition == null) {
            return null;
        }
        if (statementState.writeWhere
                && renderOptions.treatRenderer().filter(r -> r.hasPredicateTreats(condition)).isPresent()) {
            throw wrappedTreat(label, inner);
        }
        sub.select(cb.literal(1)).where(cb.equal(inner, outerRoot), condition);
        return cb.exists(sub);
    }

    /**
     * Resolves only the statement's own entity root for a direct filter.
     *
     * @implSpec R-SPR-22
     */
    @EngineFacing
    public <E> Root<E> ownRoot(TableField<E, E> table) {
        Objects.requireNonNull(table, "table");
        return ownRoot(table, filterLabel(table));
    }

    private String filterLabel(TableField<?, ?> table) {
        return custom == null ? table.describe() : custom.label().orElseGet(table::describe);
    }

    @SuppressWarnings("unchecked") // The entity class matches the root model and resolution is identical.
    private <E> Root<E> ownRoot(TableField<E, E> table, String label) {
        Class<E> entity = table.rootEntity();
        if (entity == null || table.isJoinedEntity() || table.isSource() || source != null
                || !(root instanceof Root<?> outerRoot) || !entity.equals(rootType)
                || !entity.equals(outerRoot.getModel().getJavaType()) || table.resolve(this) != outerRoot) {
            throw cannotWrap(label, table.describe() + " is not the statement's own entity root");
        }
        return (Root<E>) outerRoot;
    }

    /** A write's filter keeps its restrictions in probes, key selects and nested sub-queries (R-WRT-11). */
    List<Predicate> writeWhere(List<Filter> where) {
        boolean previous = statementState.writeWhere;
        statementState.writeWhere = true;
        try {
            return ConditionGroup.toPredicates(where, this);
        } finally {
            statementState.writeWhere = previous;
        }
    }

    /** An opaque predicate can navigate associations invisible to From.getJoins() (R-WRT-11). */
    boolean hasWrappedFilter() {
        return statementState.wrappedFilter;
    }

    private static ModelQueryDefinitionException cannotWrap(String label, String reason) {
        return new ModelQueryDefinitionException(MqCode.MQ1316, label + ": cannot isolate filter because " + reason);
    }

    private static ModelQueryConfigurationException wrappedTreat(String label, From<?, ?> node) {
        return new ModelQueryConfigurationException(MqCode.MQ4016, label + ": a wrapped filter treats a path under "
                + node.getJavaType().getSimpleName() + " in a WRITE where clause (R-WRT-11)");
    }

    /** A wrapped term reads the target even with no joins (R-WRT-11, R-EXE-16). */
    private void recordWrappedReads(From<?, ?> node, String label, Set<From<?, ?>> seen) {
        if (!seen.add(node)) {
            return;
        }
        if (statementState.writeWhere && renderOptions.treatRenderer().filter(r -> r.hasTreats(node)).isPresent()) {
            throw wrappedTreat(label, node);
        }
        if (!node.getFetches().isEmpty()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1317,
                    label + ": an isolated filter cannot fetch an association; use a join instead");
        }
        if (!(node instanceof Join<?, ?> join) || join.getAttribute() == null || join.getAttribute().isAssociation()) {
            existsJoined.add(node.getJavaType());
        }
        node.getJoins().forEach(join -> recordWrappedReads(join, label, seen));
        renderOptions.treatRenderer().ifPresent(renderer ->
                renderer.treatedBranches(node).forEach(branch -> recordWrappedReads(branch, label, seen)));
    }

    /**
     * {@code EXISTS (SELECT 1 ... WHERE <inner>)} over {@code path}, correlated to this context's root, or to its own
     * {@code exists} path when this context is itself an {@code exists}. The sub-query joins {@code path} from there,
     * as INNER, and {@code inner} renders against the sub-query's own context, so the outer query joins nothing
     * (R-FLT-11, R-FLT-12), except a to-one below an entity join, a {@code LEFT} join there (D-405).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    Predicate exists(TableField<?, ?> path, boolean custom, boolean negated,
            Function<JoinContext, List<Predicate>> inner) {
        if (query == null) {
            throw new IllegalStateException("exists(...) needs the JoinContext of a ModelQuery build");
        }
        Subquery<Integer> sub = query.subquery(Integer.class);
        JoinContext ctx;
        if (existsPath == null) {
            // The root of a through child's context is a join, which the sub-query correlates as a join (D-100).
            From<?, ?> correlated = root instanceof Root<?> ? sub.correlate((Root) root) : sub.correlate((Join) root);
            ctx = new JoinContext(correlated, rootType, cb, sub, null, path.keysUpTo(null), renderOptions,
                    existsJoined, outer, statementState, parameters, foreignKeyReads, narrowings,
                    joinedSources);
            ctx.readsToOneLeft = readsToOneLeft;
            ctx.customized = customized;
            ctx.declares = ExpectedNarrowing.Kind.EXISTS_ROOT; // a treat of the correlated root narrows the sub-select
        } else {
            // A treat of the root, which an exists path may be (R-FLT-11), resolves to a root that no nested
            // sub-select correlates as a join; TreatChecks refuses that correlation first for a measured renderer.
            if (!(existsFrom instanceof Join<?, ?>)) {
                throw new ModelQueryConfigurationException(MqCode.MQ4016, path.describe() + ": an exists(...) nested "
                        + "in exists(...) on " + existsPath.describe() + " would correlate on its treated root, which "
                        + "the TreatRenderer resolves to no join; filter the subtype with ofType(...), or make it a "
                        + "sibling exists(...)");
            }
            From<?, ?> correlated = sub.correlate((Join) existsFrom);
            ctx = new JoinContext(correlated, correlated.getJavaType(), cb, sub, existsPath.key(),
                    path.keysUpTo(existsPath.key()), renderOptions, existsJoined, outer, statementState,
                    parameters, foreignKeyReads, narrowings, joinedSources);
            ctx.readsToOneLeft = readsToOneLeft;
            ctx.customized = customized;
        }
        StatementJoin onStatement = this.correlated.get(existsFrom);
        if (onStatement != null) {
            ctx.repeatedElement = repeatedElement;
            ctx.correlated.put(ctx.root, onStatement); // a path below this exists' own joins on the statement too
        }
        ctx.enclosingLeftJoining = enclosingLeftJoining || leftJoining > 0;
        ctx.childCorrelation = childCorrelation;
        ctx.referenceCorrelation = referenceCorrelation;
        ctx.enclosingRoot = existsPath == null ? root : enclosingRoot;
        ctx.existsPath = path;
        ctx.negatedExists = negated;
        From<?, ?> correlatedFrom = existsPath == null ? root : existsFrom;
        From<?, ?> row = correlatedRow != null ? correlatedRow : tableOf(correlatedFrom);
        TableField<?, ?> entityJoin = path.entityJoin();
        ctx.treatsRoot = treatsRoot || path.treatsRoot();
        ctx.provenRoute = onStatement == null && (existsPath == null || !existsPath.isTreated())
                && provenRoute(correlatedFrom);
        ctx.restrictSideJoins = custom && onStatement == null && !ctx.provenRoute;
        boolean findAgain = custom && ctx.provenRoute && !ctx.treatsRoot;
        if (findAgain) {
            // A callback can read a side join unseen. Start on the real row before even the path's first join.
            ctx.rootPath = existsPath == null ? List.of() : existsPath.attributes();
            ctx.root = ctx.findRowAgain(row);
            ctx.equateParents(ctx.root, row);
        }
        ctx.existsFrom = path.resolve(ctx);
        if (!findAgain && entityJoin == null && !path.isTreated() && joinsNoTable(ctx.root)) {
            if (elementRow(row)) {
                // An element has no id to find its row by again. Lifting a to-one repeats no enclosing row.
                ctx.correlated.put(ctx.root, new StatementJoin(this, correlatedFrom));
                ctx.repeatedElement = true;
            } else {
                ctx.correlatedRow = row;
                ctx.rootPath = existsPath == null ? List.of() : existsPath.attributes();
            }
        }
        sub.select(cb.literal(1));
        List<Predicate> terms = inner.apply(ctx);
        ctx.checkCorrelations(sub);
        var where = new ArrayList<>(ctx.requiredConditions);
        if (!findAgain && !terms.isEmpty() && (entityJoin != null
                || !path.isTreated() && ctx.rowAgain.isEmpty() && joinsNoTable(ctx.root))) {
            // Nothing but correlations is no FROM, which Hibernate renders empty once a term reads an embeddable, as a
            // custom predicate may unseen. The entity join again, or the enclosing root, equal to itself, is one, and
            // is there if the path is. Not the path's target: an enabled Hibernate filter hides a root's row, but no
            // to-one's (D-405, D-406).
            if (entityJoin == null) {
                where.add(ctx.enclosingRootAgain().equality());
            } else {
                From<?, ?> joined = entityJoin.resolve(ctx);
                where.add(cb.equal(sub.from((Class) joined.getJavaType()), joined));
            }
        }
        where.addAll(terms);
        if (!where.isEmpty()) {
            sub.where(where.toArray(Predicate[]::new));
        }
        return cb.exists(sub);
    }

    /** Walk all the way to the statement root, including a through child's own link (D-429). */
    private static boolean provenRoute(From<?, ?> node) {
        while (node instanceof Join<?, ?> join) {
            if (join.isCorrelated()) {
                node = join.getCorrelationParent();
                continue;
            }
            var step = join.getAttribute();
            if (step == null || !switch (step.getPersistentAttributeType()) {
                case MANY_TO_ONE, ONE_TO_ONE, EMBEDDED, ONE_TO_MANY -> true;
                case MANY_TO_MANY -> step instanceof SetAttribute<?, ?> || step instanceof CollectionAttribute<?, ?>
                        || step instanceof ListAttribute<?, ?> list && plainList(list);
                default -> false;
            }) {
                return false;
            }
            node = join.getParent();
        }
        return node instanceof Root<?>;
    }

    /** Only the mapped member can show an order column here. XML and provider defaults are invisible (D-429). */
    static boolean plainList(ListAttribute<?, ?> list) {
        try {
            return list.getJavaMember() instanceof AnnotatedElement member
                    && !member.isAnnotationPresent(OrderColumn.class);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** The last table is already equated. A callback can also read the parent of any intervening to-one. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void equateParents(From<?, ?> copy, From<?, ?> original) {
        if (parentsEquated) {
            return;
        }
        parentsEquated = true;
        From<?, ?> node = tableOf(copy);
        while (node instanceof Join<?, ?> joined && original instanceof Join<?, ?> outer) {
            if (outer.isCorrelated()) {
                original = outer.getCorrelationParent();
                continue;
            }
            node = joined.getParent();
            original = outer.getParent();
            if (node instanceof Join<?, ?> parent && parent.getAttribute() instanceof PluralAttribute<?, ?, ?>
                    && original instanceof Join<?, ?> link) {
                requiredConditions.add(cb.equal(parent, ((Subquery<?>) query).correlate((Join) link)));
            }
        }
    }

    private boolean belowLookup(From<?, ?> node) {
        From<?, ?> lookup = rowAgain.get(root);
        while (lookup != null && node instanceof Join<?, ?> join) {
            if (node == lookup) {
                return true;
            }
            node = join.getParent();
        }
        return node == lookup;
    }

    private static boolean elementRow(From<?, ?> row) {
        return row instanceof Join<?, ?> join && join.getAttribute() instanceof PluralAttribute<?, ?, ?> elements
                && !(elements.getElementType() instanceof EntityType<?>);
    }

    /** An on(...) callback can add a Criteria join even when every filter is typed (D-429). */
    private void checkCorrelations(Subquery<?> sub) {
        Set<From<?, ?>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (root.isCorrelated()) {
            checkJoins(root, seen);
        }
        sub.getCorrelatedJoins().forEach(node -> checkJoins(node, seen));
        sub.getRoots().stream().filter(From::isCorrelated).forEach(node -> checkJoins(node, seen));
    }

    private void checkJoins(From<?, ?> node, Set<From<?, ?>> seen) {
        if (!seen.add(node)) {
            return;
        }
        for (Join<?, ?> join : node.getJoins()) {
            if (!join.isCorrelated() && !keys.containsKey(join)) {
                String name = join.getAttribute() == null ? join.getJavaType().getSimpleName()
                        : join.getAttribute().getName();
                String parent = joinPath(keys.getOrDefault(node, rootKey));
                String path = parent.isEmpty() ? name : parent + "." + name;
                unsafeCorrelation("Criteria join '" + name + "' (" + join.getJoinType() + aliasText(join.getAlias())
                        + "). Hibernate can drop its condition or change which rows match. Declare " + path
                        + " with TableField.join and filter it on the parent.");
            }
            // A real table belongs to this sub-query. Only components and treats share their parent's row.
            if (join.isCorrelated() || isEmbeddable(join)) {
                checkJoins(join, seen);
            }
        }
        renderOptions.treatRenderer().ifPresent(renderer ->
                renderer.treatedBranches(node).forEach(branch -> checkJoins(branch, seen)));
    }

    private static String aliasText(String alias) {
        return alias == null || alias.isEmpty() ? "" : ", alias '" + alias + "'";
    }

    void semiJoined(JoinContext inner) {
        collectionRoot = inner.root();
        if (inner.toManyJoins.size() == 1) {
            collectionPath = joinPath(inner.keys.get(inner.toManyJoins.get(0)));
        }
        if (inner.rightJoins != null && inner.rightJoins.first != null) {
            if (rightJoins == null) {
                rightJoins = new RightJoins();
            }
            rightJoins.first = inner.rightJoins.first;
        }
    }

    void checkRightJoins(List<Condition> where, List<Condition> correlation) {
        if (collectionRoot == null || RightJoins.requiresRoot(where) || RightJoins.requiresRoot(correlation)) {
            return;
        }
        String rootName = rootType.getSimpleName();
        String reason = "the collection filter could drop matching rows that have no " + rootName
                + ". For a positive collection test, try exists("
                + (collectionPath == null ? "collection" : collectionPath)
                + ", ...) in place of the column test unless a subquery also reads this step from the outer row";
        if (rightJoins != null && rightJoins.first != null) {
            unsafeRight(rightJoins.first, reason);
        } else if (hasCustomCriteria()) {
            Set<From<?, ?>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            Join<?, ?> step = rightStep(collectionRoot, seen);
            if (step == null) {
                step = rightStep(root(), seen);
            }
            if (step != null && step.getAttribute() != null) {
                String name = step.getAttribute().getName();
                unsafeRight(name, name, reason);
            } else {
                // An entity join made by custom Criteria may be invisible to From.getJoins().
                String message = rootName + " custom RIGHT or FULL join: " + reason
                        + ". Otherwise declare the custom join LEFT, which can change the rows." + unmatched();
                if (step == null) {
                    statementState.collectionChecks.add(new CollectionCheck(root(), collectionRoot, message));
                } else if (statementState.unsafeRight == null) {
                    statementState.unsafeRight = message;
                }
            }
        }
    }

    /** Checks both roots of each split WHERE for joins visible only to the executor's provider (R-FLT-27). */
    @Incubating
    public void checkCollectionJoins(java.util.function.Predicate<From<?, ?>> hasRightOrFullJoin) {
        for (CollectionCheck check : statementState.collectionChecks) {
            if (hasRightOrFullJoin.test(check.outer()) || hasRightOrFullJoin.test(check.inner())) {
                throw new ModelQueryDefinitionException(MqCode.MQ1326, check.message());
            }
        }
    }

    private Join<?, ?> rightStep(From<?, ?> node, Set<From<?, ?>> seen) {
        if (!seen.add(node)) {
            return null;
        }
        if (node instanceof Join<?, ?> join && rightJoin(join)) {
            return join;
        }
        List<From<?, ?>> branches = new ArrayList<>(node.getJoins());
        renderOptions.treatRenderer().ifPresent(renderer -> branches.addAll(renderer.treatedBranches(node)));
        for (From<?, ?> branch : branches) {
            Join<?, ?> step = rightStep(branch, seen);
            if (step != null) {
                return step;
            }
        }
        return null;
    }

    private static boolean rightJoin(Join<?, ?> join) {
        try {
            return join.getJoinType() == JoinType.RIGHT;
        } catch (IllegalArgumentException unsupported) {
            // FULL has no JPA JoinType. Leave provider-only directions to the executor.
            return false;
        }
    }

    private void unsafeRight(JoinKey step, String reason) {
        unsafeRight(joinPath(step) + aliasText(step.alias()), step.attribute(), reason);
    }

    private void unsafeRight(String path, String step, String reason) {
        if (statementState.unsafeRight == null) {
            statementState.unsafeRight = rootType.getSimpleName() + "." + path + " declared RIGHT: " + reason
                    + ". Declare '" + step + "' LEFT, which can change the rows." + unmatched();
        }
    }

    private String unmatched() {
        return " To keep rows without a matching " + rootType.getSimpleName()
                + ", start the query from the other entity.";
    }

    private static String joinPath(JoinKey key) {
        var path = new ArrayList<String>();
        for (JoinKey step = key; step != null; step = step.parent()) {
            if (step.type() != null) {
                path.add(0, step.attribute());
            } else if (step.parent() == null && step.isJoinedRoot()) {
                path.add(0, step.alias());
            }
        }
        return String.join(".", path);
    }

    private String existsOperation() {
        return negatedExists ? "notExists" : "exists";
    }

    private String existsPrefix() {
        if (existsPath == null) {
            return "";
        }
        JoinKey key = existsPath.key();
        while (key.type() == null && key.parent() != null) {
            key = key.parent();
        }
        String step = key.type() == null ? existsPath.describe()
                : joinPath(key) + " " + key.type() + aliasText(key.alias());
        return key.root().simpleName() + "." + existsOperation() + "(" + step + "): ";
    }

    private static String optionalReason(JoinType declared, JoinType resolved) {
        return declared == JoinType.INNER && resolved == JoinType.LEFT
                ? "An or/not group made INNER optional (LEFT). " : "";
    }

    private void unsafeCorrelation(String reason) {
        if (!statementState.probingFilters && statementState.unsafeCorrelation == null) {
            statementState.unsafeCorrelation = existsPrefix() + reason;
        }
    }

    /** A root of this sub-query for the enclosing statement's or sub-select's root entity, and that it is its row. */
    private record RootAgain(Root<?> root, Predicate equality) {}

    @SuppressWarnings({"unchecked", "rawtypes"})
    private RootAgain enclosingRootAgain() {
        From<?, ?> node = enclosingRoot;
        while (node instanceof Join<?, ?> join) {
            node = join.getParent();
        }
        Subquery<?> sub = (Subquery<?>) query;
        Root<?> correlatedRoot = sub.correlate((Root) node);
        Root<?> again = sub.from((Class) correlatedRoot.getJavaType());
        existsJoined.add(correlatedRoot.getJavaType()); // so a write knows the sub-query reads its target (R-WRT-11)
        return new RootAgain(again, cb.equal(again, correlatedRoot));
    }

    /**
     * {@code parent}, {@link #root} or an embeddable or a treat of it, on the row found again from the enclosing root
     * along the path it was found by, so that every join below it keeps its type. Each join of that path is there and
     * repeats the enclosing one, whose {@code on(...)} the row passed.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private From<?, ?> onRowAgain(From<?, ?> parent) {
        From<?, ?> found = rowAgain.get(parent);
        if (found != null) {
            return found;
        }
        From<?, ?> untreated = treatedOf.get(parent);
        if (untreated != null) {
            From<?, ?> row = onRowAgain(untreated);
            From<?, ?> treated = renderOptions.treatRenderer().orElseThrow()
                    .treat(cb, (From) row, (Class) parent.getJavaType());
            rowAgain.put(parent, treated);
            if (!treatedOf.containsKey(untreated)) {
                // Read as a treat alone, the row would be narrowed to the subtype, and lost when it is another.
                requiredConditions.add(cb.isNotNull(ModelQuery.entityId(row,
                        EntityJoin.idAttributes(entityOf(row)).keySet().iterator().next())));
            }
            return treated;
        }
        if (parent != root) {
            Join<?, ?> embeddable = (Join<?, ?>) parent;
            return onRowAgain(embeddable.getParent()).join(embeddable.getAttribute().getName());
        }
        From<?, ?> node = findRowAgain(correlatedRow);
        rowAgain.put(root, node);
        return node;
    }

    /** The same route for a callback's first join and a typed filter's first outer join (D-406, D-429). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private From<?, ?> findRowAgain(From<?, ?> enclosingRow) {
        RootAgain again = enclosingRootAgain();
        From<?, ?> node = rejoined(enclosingRoot, again.root());
        for (String attribute : rootPath) {
            node = node.join(attribute);
        }
        requiredConditions.add(again.equality());
        if (enclosingRow instanceof Join<?, ?> row) {
            requiredConditions.add(cb.equal(tableOf(node), ((Subquery<?>) query).correlate((Join) row)));
        }
        return node;
    }

    private static EntityType<?> entityOf(From<?, ?> node) {
        return node instanceof Root<?> root ? root.getModel()
                : (EntityType<?>) (((Join<?, ?>) node).getAttribute() instanceof PluralAttribute<?, ?, ?> elements
                        ? elements.getElementType() : ((SingularAttribute<?, ?>) ((Join<?, ?>) node).getAttribute())
                                .getType());
    }

    /** Whether {@code from} is {@link #root}, or an embeddable or a treat of it. */
    private boolean isOnRoot(From<?, ?> from) {
        From<?, ?> untreated = treatedOf.get(from);
        return from == root || untreated != null && isOnRoot(untreated)
                || from instanceof Join<?, ?> join && isEmbeddable(join) && isOnRoot(join.getParent());
    }

    /** {@code from} joined again from {@code root}, the same entity as its own root. */
    private static From<?, ?> rejoined(From<?, ?> from, From<?, ?> root) {
        return from instanceof Join<?, ?> join
                ? rejoined(join.getParent(), root).join(join.getAttribute().getName()) : root;
    }

    /** {@code from}, or for an embeddable the nearest node above it that is a table's. */
    private static From<?, ?> tableOf(From<?, ?> from) {
        From<?, ?> node = from;
        while (node instanceof Join<?, ?> join && isEmbeddable(join)) {
            node = join.getParent();
        }
        return node;
    }

    /** Whether {@code from} has no join but of embeddables, whose columns are its own. */
    private static boolean joinsNoTable(From<?, ?> from) {
        return from.getJoins().stream().allMatch(join -> isEmbeddable(join) && joinsNoTable(join));
    }

    private static boolean isEmbeddable(Join<?, ?> join) {
        return join.getAttribute() instanceof SingularAttribute<?, ?> attribute
                && attribute.getPersistentAttributeType() == Attribute.PersistentAttributeType.EMBEDDED;
    }

    /**
     * The outer path a lifted column reads, resolved through this context's correlation. {@code lift} is the
     * column an {@link Outer#column} built; resolving it here rather than outside any correlation is {@code MQ1310}
     * (R-FLT-17). A correlated child's lift resolves on the parent root's context while its correlation renders, in
     * the same statement or the reference's sub-select (R-FCH-25).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    <T, C> Path<C> liftedColumn(ColumnField<?, T, C> lift) {
        ColumnField<?, T, C> source = (ColumnField<?, T, C>) lift.liftedFrom().orElseThrow();
        if (lift.childCorrelation() != null) {
            ChildCorrelation correlation = referenceCorrelation != null
                    && referenceCorrelation.owner() == lift.childCorrelation()
                    ? referenceCorrelation : childCorrelation;
            if (correlation == null || correlation.owner() != lift.childCorrelation()) {
                // Only the correlated child's own statement may read it, through its correlation (R-FCH-25).
                throw new ChildLiftOutsideCorrelation(lift.toString());
            }
            // On the parent's root in the same statement, or correlated into a sub-query of it; LEFT either way.
            JoinContext parent = correlation.parent();
            ColumnField<?, T, C> column = parent.scopedLift(source);
            return query == parent.query ? parent.leftJoining(() -> column.path(parent))
                    : liftedSubqueryColumn(column, parent, true);
        }
        if (outer == null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1310, lift
                    + " was resolved outside the correlation it was made in; lift it again inside exists(...)");
        }
        return liftedSubqueryColumn(source, outer, enclosingLeftJoining || leftJoining > 0);
    }

    /** {@code source}, a lifted parent column, under this context's {@link #correlationScope}. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private <T, C> ColumnField<?, T, C> scopedLift(ColumnField<?, T, C> source) {
        return correlationScope == null ? source
                : (ColumnField<?, T, C>) source.under(source.model(), correlationScope);
    }

    /**
     * {@code column} resolved on {@code origin}, the enclosing context, and correlated into this context's sub-query,
     * its joins {@code LEFT} when {@code left}, and a {@code RIGHT} one {@code LEFT} always, unless {@code origin}'s
     * own reads make it: {@code MQ1311} for a path crossing a collection (R-FLT-17, R-FLT-27, D-406).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private <T, C> Path<C> liftedSubqueryColumn(ColumnField<?, T, C> column, JoinContext origin, boolean left) {
        TableField<?, ?> table = column.table();
        From<?, ?> from = left ? origin.leftJoining(() -> origin.lifted(table)) : origin.lifted(table);
        for (From<?, ?> node = from; node != origin.root && node instanceof Join<?, ?> join;
                node = join.getParent()) {
            if (join.getAttribute() instanceof PluralAttribute<?, ?, ?>) {
                throw new ModelQueryDefinitionException(MqCode.MQ1311, column
                        + ": the lifted path crosses a to-many join; lift a root or to-one column");
            }
        }
        Subquery<?> sq = (Subquery<?>) query;
        From<?, ?> correlated = from instanceof Root<?> ? sq.correlate((Root) from) : sq.correlate((Join) from);
        JoinContext ctx = new JoinContext(correlated, origin.rootType, cb, sq, column.table().key(), Set.of(),
                renderOptions, existsJoined, null, statementState, parameters, foreignKeyReads, narrowings,
                joinedSources);
        ctx.readsToOneLeft = origin.readsToOneLeft;
        ctx.customized = origin.customized;
        return column.path(ctx);
    }

    /**
     * {@code table} resolved for a lifted column: a {@code RIGHT} step is the join this statement's own reads make, or
     * else a {@code LEFT} one, whichever of them resolves first (R-FLT-27, D-406).
     */
    From<?, ?> lifted(TableField<?, ?> table) {
        if (!leftJoinsOnly && table.hasStep(JoinType.RIGHT)) {
            TableField<?, ?> entityJoin = table.entityJoin();
            JoinedSource joined = entityJoin == null ? null : joinedSources.get(entityJoin.key());
            (joined == null ? this : joined.statement()).resolveOwnReads();
        }
        boolean enclosing = lifting;
        boolean enclosingTreat = liftingTreat;
        lifting = true;
        liftingTreat = table.isTreated();
        try {
            return table.resolve(this);
        } finally {
            lifting = enclosing;
            liftingTreat = enclosingTreat;
        }
    }

    /**
     * Tells this context its statement is built. An executor resolves an order term's or a key's column again, out of
     * the {@code or(...)} or the lift that read it {@code LEFT}. A path the build read is then the node it was read by
     * (D-406), and any other throws: a join made now could change the rows of a statement already checked (D-407). To
     * learn whether the statement reads a column at all, ask {@link #builtNode}.
     */
    void finish() {
        if (statementState.unsafeRight != null && !statementState.probingFilters) {
            throw new ModelQueryDefinitionException(MqCode.MQ1326, statementState.unsafeRight);
        }
        finished = true;
    }

    /**
     * The node the built statement read {@code column}'s table by, or empty when it never did: an expression lists the
     * column of an empty {@code in(...)}, which renders without it (R-FLT-02). A lookup, which makes no join (D-407).
     */
    @EngineFacing
    public Optional<From<?, ?>> builtNode(ColumnField<?, ?, ?> column) {
        if (!finished) {
            throw new IllegalStateException(column + ": the statement on " + rootType.getSimpleName()
                    + " is not built yet, so the paths it reads are not known");
        }
        TableField<?, ?> table = column.table();
        From<?, ?> node = table.builtNode(this);
        // A child's key read as its association's id joins only what is above the association (D-266).
        return Optional.ofNullable(node == null && isAssociationKey(column) ? table.parent().builtNode(this) : node);
    }

    /** The node of {@link #readAs} for {@code key}, a join path's or a treat's; {@code null} when never read. */
    From<?, ?> readNode(JoinKey key) {
        Resolved read = readAs.get(key);
        return read == null ? null : read.from();
    }

    /** The source or entity join bound as {@code key}, or {@code null}. */
    From<?, ?> joinedNode(JoinKey key) {
        JoinedSource joined = joinedSources.get(key);
        return joined == null ? null : joined.join();
    }

    /** What the built statement read {@code key} by: it gains no join or treat, so any other path throws (D-407). */
    private Resolved builtRead(JoinKey key, String description) {
        Resolved read = readAs.get(key);
        if (read == null) {
            throw new IllegalStateException(description + ": the statement on " + rootType.getSimpleName()
                    + " is built and never read this path, so its join would change a statement already checked");
        }
        return read;
    }

    /** {@code render} renders every read of this statement's own that joins on it, for {@link #lifted}. */
    void ownReads(Consumer<JoinContext> render) {
        ownReads = render;
    }

    /**
     * Makes the joins this statement's own reads need when one is {@code RIGHT}: a lift that came first would make it
     * {@code LEFT}, and the read would join the path again, so the lift would miss the rows the {@code RIGHT} join
     * adds.
     */
    private void resolveOwnReads() {
        Consumer<JoinContext> render = ownReads;
        if (render == null) {
            return;
        }
        ownReads = null;
        Set<Read> own = reads(render);
        own.removeIf(Read::lifted);
        if (own.stream().noneMatch(read -> read.table().hasStep(JoinType.RIGHT))) {
            return;
        }
        // The lift being resolved belongs to a term in progress, which these joins are no part of.
        int left = leftJoining;
        List<Join<?, ?>> touched = touchedToMany;
        ChildLoad<?, ?> ranked = rankedChild;
        boolean filtering = buildingFilter;
        Condition predicate = custom;
        leftJoining = 0;
        touchedToMany = null;
        rankedChild = null;
        buildingFilter = false;
        custom = null;
        try {
            own.forEach(read -> {
                // A path of LEFT joins alone changes no row and no other join, and may read a node a count omits.
                if (read.table().hasStep(JoinType.RIGHT) || read.table().hasStep(JoinType.INNER)) {
                    resolve(read, read.table());
                }
            });
        } finally {
            leftJoining = left;
            touchedToMany = touched;
            rankedChild = ranked;
            buildingFilter = filtering;
            custom = predicate;
        }
    }

    /**
     * The join paths {@code render} reads on this root, in order. Since a filter is a lambda, they are learnt by
     * rendering into a throwaway sub-query.
     */
    Set<Read> reads(Consumer<JoinContext> render) {
        Subquery<Integer> scratch = query.subquery(Integer.class);
        Root<?> stand = source == null ? scratch.from(rootType) : scratch.correlate((Root<?>) root);
        JoinContext probe = new JoinContext(stand, rootType, cb, scratch, rootKey, Set.of(), renderOptions,
                new HashSet<>(), outer, new StatementState(), new LinkedHashMap<>(), new LinkedHashMap<>(),
                new ArrayList<>(), new HashMap<>());
        probe.readsToOneLeft = readsToOneLeft;
        probe.customized = customized;
        probe.source = source;
        probe.associationKey = associationKey;
        probe.associationParentKey = associationParentKey;
        probe.joinFilters = joinFilters;
        probe.adoptForProbe(this, scratch::from);
        probe.reads = new LinkedHashSet<>();
        render.accept(probe);
        return probe.reads;
    }

    /** {@code table}, the path {@code read} reads or a part of it, joined as that read joins it. */
    From<?, ?> resolve(Read read, TableField<?, ?> table) {
        Supplier<From<?, ?>> join = () -> read.lifted() ? lifted(table) : table.resolve(this);
        return read.left() ? leftJoining(join) : join.get();
    }

    /** Records {@code table}, a join path or a treat resolved on this root to {@code node}, in a probe. */
    void read(TableField<?, ?> table, From<?, ?> node) {
        if (reads != null) {
            boolean joins = table.key().type() != null; // else it is a treat, of a join read before it
            reads.add(new Read(table, leftJoining > 0, lifting, joins && node instanceof Join<?, ?> join
                    && join.getAttribute() instanceof PluralAttribute<?, ?, ?>));
        }
    }

    /**
     * {@code MQ1310} for a correlated child's lift resolved outside its correlation, which the child load reports as
     * {@code MQ1711} when its own query read it (R-FCH-25).
     */
    static final class ChildLiftOutsideCorrelation extends ModelQueryDefinitionException {
        private static final long serialVersionUID = 1L;
        private final String lift;

        ChildLiftOutsideCorrelation(String lift) {
            super(MqCode.MQ1310, lift + " was resolved outside the correlation it was made in");
            this.lift = lift;
        }

        ModelQueryDefinitionException childRefusal() {
            return TreatChecks.misplacedChildLift(lift);
        }
    }

    /**
     * {@code column IN (SELECT s.c FROM <sub's root> WHERE <sub's filters>)} (R-FLT-16); {@code negated} is the
     * null-safe {@code notIn}: {@code NOT IN (... AND s.c IS NOT NULL) OR column IS NULL}.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    <C> Predicate inSubSelect(ScalarField<?, C> column, SubSelect<?, C> sub, boolean negated) {
        checkSubSelectRoot(sub);
        if (query == null) {
            throw new IllegalStateException("in(...) over a sub-select needs the JoinContext of a ModelQuery build");
        }
        // Typed by the attribute, as the path it selects is, so a converted column compares attribute values (D-37).
        @SuppressWarnings("unchecked")
        Subquery<C> sq = (Subquery<C>) query.subquery(sub.column().attributeType());
        Root<?> inner = sq.from(sub.rootEntity());
        JoinContext ctx = new JoinContext(inner, sub.rootEntity(), cb, sq, null, Set.of(), renderOptions,
                existsJoined, null, statementState, parameters, foreignKeyReads, narrowings, joinedSources);
        ctx.treatsRoot = treatsRoot || TreatChecks.treatsRoot(sub, List.of());
        ctx.readsToOneLeft = readsToOneLeft;
        ctx.customized = customized;
        ctx.ownReads(probe -> {
            sub.column().path(probe);
            ConditionGroup.toPredicates(sub.filters(), probe);
        });
        Path<C> selected = sub.column().path(ctx);
        // A lifted column reads the outer root, so its embeddable check runs against the outer context, not this one.
        boolean embeddable = column instanceof ColumnField<?, ?, ?> outerColumn
                && outerColumn.isLifted() && outer != null
                ? outerColumn.liftedFrom().orElseThrow().embeddableValued(outer)
                : column instanceof ColumnField<?, ?, ?> plain && plain.embeddableValued(this);
        if (embeddable || sub.column().embeddableValued(ctx)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1312, "in(...) over " + sub
                    + ": an embeddable-valued column has no portable row-value IN (INV-6)");
        }
        sq.select(selected);
        List<Predicate> terms = ConditionGroup.toPredicates(sub.filters(), ctx);
        var where = new ArrayList<>(ctx.requiredConditions);
        where.addAll(terms);
        if (negated) {
            where.add(cb.isNotNull(selected));
        }
        if (!where.isEmpty()) {
            sq.where(where.toArray(Predicate[]::new));
        }
        existsJoined.add(sub.rootEntity());
        Expression<C> outerColumn = column.expression(this);
        Predicate in = cb.in(outerColumn).value(sq);
        return negated ? cb.or(cb.not(in), cb.isNull(outerColumn)) : in;
    }

    /**
     * {@code EXISTS (SELECT 1 FROM <sub's root> s WHERE <sub's filters> AND <correlation>)}, correlated to this
     * context's root through which a lifted outer column resolves (R-FLT-17). The sub-select's column is not rendered.
     */
    Predicate existsSubSelect(SubSelect<?, ?> sub, List<Filter> correlation, boolean negated) {
        Supplier<Subquery<Integer>> render = () -> correlatedSubSelect(sub, correlation, Integer.class,
                ctx -> cb.literal(1), false, null, ctx -> {
                    ctx.existsCorrelation = true;
                    try {
                        return ConditionGroup.toPredicates(correlation, ctx);
                    } finally {
                        ctx.existsCorrelation = false;
                    }
                });
        Predicate exists = cb.exists(negated ? leftJoining(render) : render.get());
        return negated ? cb.not(exists) : exists;
    }

    /** The scalar sub-query of a correlated column; EXISTS is a non-null Boolean CASE (R-COL-31). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    Expression<?> correlatedValue(SubSelect<?, ?> sub, List<Filter> correlation, Correlated.Terminal terminal,
            Class<?> type, List<OrderField<?, ?>> orderBy) {
        checkSubSelectRoot(sub);
        SubqueryRenderer renderer = terminal == Correlated.Terminal.FIRST
                ? renderOptions.subqueryRenderer().orElseThrow(() -> new ModelQueryConfigurationException(MqCode.MQ4014,
                        sub + ": Correlated.first needs the provider's SubqueryRenderer; "
                                + "add model-query-hibernate for Hibernate (ProviderSupport#subqueries())"))
                : null;
        if (terminal == Correlated.Terminal.EXISTS) {
            return cb.<Boolean>selectCase().when(existsSubSelect(sub, correlation, false), cb.literal(true))
                    .otherwise(cb.literal(false));
        }
        var orders = new ArrayList<Order>();
        var sq = correlatedSubSelect(sub, correlation, type, ctx -> {
            Expression<?> column = sub.column().expression(ctx);
            if (terminal == Correlated.Terminal.FIRST) {
                List<Order> rendered = ctx.reads == null ? orders : new ArrayList<>(); // a probe's are thrown away
                orderBy.forEach(order -> rendered.addAll(order.toOrders(ctx, cb)));
                SubqueryOrders.appendId((Root<?>) ctx.root, cb, rendered);
            }
            return ExpressionField.raw(switch (terminal) {
                case COUNT -> RowCounts.count(ctx, column);
                case MIN -> cb.least(ExpressionField.<Comparable>raw(column));
                case MAX -> cb.greatest(ExpressionField.<Comparable>raw(column));
                case SUM -> cb.sum(ExpressionField.<Number>raw(column));
                case FIRST -> column;
                case EXISTS -> throw new AssertionError("EXISTS renders as a Boolean CASE");
            });
        }, terminal == Correlated.Terminal.COUNT || terminal == Correlated.Terminal.SUM
                || terminal == Correlated.Terminal.FIRST);
        return renderer == null ? sq : renderer.firstRow(cb, sq, List.copyOf(orders));
    }

    /** A fresh statement-local sub-query over the inner root and its correlated outer root (R-FLT-17, INV-9). */
    private <C> Subquery<C> correlatedSubSelect(SubSelect<?, ?> sub, List<Filter> correlation, Class<C> type,
            Function<JoinContext, Expression<C>> selection, boolean refuseToMany) {
        return correlatedSubSelect(sub, correlation, type, selection, refuseToMany, null,
                ctx -> ConditionGroup.toPredicates(correlation, ctx));
    }

    private <C> Subquery<C> correlatedSubSelect(SubSelect<?, ?> sub, List<Filter> correlation, Class<C> type,
            Function<JoinContext, Expression<C>> selection, boolean refuseToMany,
            JoinKey innerRootKey, Function<JoinContext, List<Predicate>> restrictions) {
        checkSubSelectRoot(sub);
        if (query == null) {
            throw new IllegalStateException("a correlated sub-select needs the JoinContext of a ModelQuery build");
        }
        Subquery<C> sq = query.subquery(type);
        Root<?> inner = sq.from(sub.rootEntity());
        JoinContext ctx = new JoinContext(inner, sub.rootEntity(), cb, sq, innerRootKey, Set.of(), renderOptions,
                existsJoined, this, statementState, parameters, foreignKeyReads, narrowings, joinedSources);
        ctx.treatsRoot = treatsRoot || TreatChecks.treatsRoot(sub, correlation);
        ctx.readsToOneLeft = readsToOneLeft;
        ctx.customized = customized;
        ctx.ownReads(probe -> {
            selection.apply(probe);
            ConditionGroup.toPredicates(sub.filters(), probe);
            restrictions.apply(probe);
        });
        sq.select(selection.apply(ctx));
        var terms = new ArrayList<>(ConditionGroup.toPredicates(sub.filters(), ctx));
        terms.addAll(restrictions.apply(ctx));
        var where = new ArrayList<>(ctx.requiredConditions);
        where.addAll(terms);
        if (refuseToMany && !ctx.toManyJoins.isEmpty()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1511, sub
                    + ": correlated count/sum/first crosses a to-many join, which can multiply the inner rows; "
                    + "filter with Filters.exists(path, inner) instead");
        }
        if (!where.isEmpty()) {
            sq.where(where.toArray(Predicate[]::new));
        }
        existsJoined.add(sub.rootEntity());
        return sq;
    }

    private static void checkSubSelectRoot(SubSelect<?, ?> sub) {
        if (sub.root().isSource()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1909, sub + ": the sub-select's root is a source");
        }
    }

    /**
     * Runs {@code body} and adds to {@code touched} every plural join it reads, one already in the statement included
     * (R-AGG-16): {@link #toManyJoins()} only grows by the joins {@code body} creates.
     */
    <T> T recordingToMany(Supplier<T> body, List<Join<?, ?>> touched) {
        List<Join<?, ?>> previous = touchedToMany;
        touchedToMany = touched;
        try {
            return body.get();
        } finally {
            touchedToMany = previous;
        }
    }

    boolean aggregating() {
        return aggregating > 0;
    }

    <R> R aggregating(Supplier<R> render) {
        aggregating++;
        try {
            return render.get();
        } finally {
            aggregating--;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    From<?, ?> join(
            JoinKey key,
            From<?, ?> parent,
            String attribute,
            JoinType type,
            BiFunction<? extends From<?, ?>, CriteriaBuilder, ?> condition,
            String description) {
        StatementJoin outerNode = statementJoin(parent);
        if (outerNode != null) {
            return joinOnStatement(outerNode, key, attribute, type, condition, description);
        }
        if (finished) {
            return sameCondition(builtRead(key, description), condition, description);
        }
        // The parent's own cache key, so a join below a join whose type changed is keyed under it.
        JoinKey parentKey = keys.getOrDefault(parent, key.parent());
        JoinType resolvedType = resolvedType(key, parentKey, type);
        if (type == JoinType.RIGHT && readsToOneLeft && !liftingTreat) {
            if (rightJoins == null) {
                rightJoins = new RightJoins();
            }
            if (rightJoins.readTwice(key, resolvedType, lifting, leftJoining > 0)) {
                unsafeRight(key, "a second read of this step could see a missing value in rows without a "
                        + "matching " + rootType.getSimpleName() + ", changing counts and which rows match");
            }
        }
        // A lifted path's ON belongs to its declared join, even if its SQL join type changes.
        JoinKey cacheKey = leftJoinsOnly ? key : new JoinKey(parentKey, attribute, resolvedType, key.alias());
        if (!key.equals(cacheKey) && joinFilters.containsKey(cacheKey)) {
            // Another join key resolves to the filtered join: it would read it, or cache it before the filter (D-194).
            throw JoinFilterChecks.refused(description + ": resolves to the join of a joinFilter(...) as "
                    + resolvedType + " " + cacheKey.describe() + "; the filtered join is read only through its own "
                    + "key");
        }
        if (resolvedType == JoinType.INNER) {
            // A filter only blanks columns, so an INNER join below it, as rendered, would drop the row (D-195).
            for (JoinKey above = parentKey; above != null; above = above.parent()) {
                if (joinFilters.containsKey(above)) {
                    throw JoinFilterChecks.refused(description + ": renders INNER below the joinFilter(...) join '"
                            + (above.parent() == null ? above.alias() : above.attribute()) + "'; declare it LEFT, "
                            + "since a join filter only blanks columns and never removes rows");
                }
            }
        }
        Resolved cached = joins.get(cacheKey);
        if (cached != null) {
            readAs(key, cached);
            return sameCondition(cached, condition, description);
        }
        if (buildingFilter) {
            throw JoinFilterChecks.refused(description + ": a joinFilter(...) column reads a path below the filtered "
                    + "join, which its ON cannot reach");
        }
        boolean lookup = resolvedType != JoinType.INNER && correlatedRow != null && isOnRoot(parent);
        Join<?, ?> join;
        try {
            join = (lookup ? onRowAgain(parent) : parent).join(attribute, resolvedType);
        } catch (IllegalArgumentException e) {
            throw new ModelQueryDefinitionException(MqCode.MQ1002, description + ": "
                    + parent.getJavaType().getSimpleName() + " has no attribute '" + attribute + "'", e);
        }
        boolean inWhere = existsPath != null && resolvedType == JoinType.INNER
                && (required.contains(key) || isOnRoot(parent));
        if (condition != null && !inWhere && isEmbeddable(join)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1108, existsPrefix() + description + ". "
                    + optionalReason(type, resolvedType)
                    + "An embeddable has no table of its own, so Hibernate drops its on(...) condition. "
                    + "Remove on(...) and filter " + joinPath(key) + " directly.");
        }
        if (condition != null && correlatedRow != null && (lookup || belowLookup(parent))) {
            if (provenRoute) {
                equateParents(rowAgain.get(root), correlatedRow);
            } else {
                unsafeCorrelation(description + ". " + optionalReason(type, resolvedType)
                        + "The same row can be linked twice. on(...) could read the other link's key or position. "
                        + "Move the condition into the filter that tests " + joinPath(rootKey) + ".");
            }
        }
        if (restrictSideJoins && !lookup && !required.contains(key) && isOnRoot(parent) && !isEmbeddable(join)
                && (resolvedType != JoinType.INNER || elementRow(tableOf(root))
                && !(join.getAttribute() instanceof SingularAttribute<?, ?> step && step.isAssociation()))) {
            String path = joinPath(key);
            String parentPath = joinPath(key.parent());
            String parentName = parentPath.isEmpty() ? key.root().simpleName() : parentPath;
            String change = optionalReason(type, resolvedType);
            if (join.getAttribute() instanceof PluralAttribute<?, ?, ?>) {
                unsafeCorrelation(description + ". " + change + "Joining a collection here could repeat or lose rows. "
                        + "Test membership with exists(" + path + ", ...) or absence with notExists.");
            } else {
                String advice = change.isEmpty()
                        ? "Hibernate would require a match and lose rows without a target. Use INNER for " + path
                        : "Hibernate would lose rows without a target. Test " + path + " outside the group";
                unsafeCorrelation(description + ". " + change + advice + " if required, or test the attribute on "
                        + parentName + " directly.");
            }
        }
        // The filter's own columns must resolve this join while its ON is being built (R-COL-39).
        Resolved made = new Resolved(join, condition);
        joins.put(cacheKey, made);
        readAs(key, made);
        keys.put(join, cacheKey);
        var predicates = new ArrayList<Predicate>();
        if (condition != null) {
            statementState.customCriteria = true;
            predicates.add((Predicate) ((BiFunction) condition).apply(join, cb));
        }
        predicates.addAll(joinFilter(key));
        if (!predicates.isEmpty()) {
            Predicate on = predicates.size() == 1 ? predicates.get(0) : cb.and(predicates.toArray(Predicate[]::new));
            if (inWhere) {
                // Hibernate can render a join off the correlated row as FROM and drop its ON, even for a
                // custom predicate beside the exists path. For INNER it means the same in WHERE (D-426).
                requiredConditions.add(on);
            } else {
                join.on(on);
            }
        }
        if (join.getAttribute() instanceof PluralAttribute<?, ?, ?>) {
            toManyJoins.add(join);
        }
        touch(join);
        if (existsPath != null) {
            existsJoined.add(join.getJavaType());
        }
        return join;
    }

    /** {@code cached}'s node, whose condition {@code condition} must be. */
    private From<?, ?> sameCondition(Resolved cached, Object condition, String description) {
        // Lambdas cannot be compared, so an equal key must carry the very same condition instance (R-COL-04).
        if (cached.condition() != condition) {
            throw new ModelQueryDefinitionException(
                    MqCode.MQ1101, description + " is defined twice with different on(...) conditions");
        }
        touch(cached.from());
        return cached.from();
    }

    private void readAs(JoinKey key, Resolved node) {
        if (leftJoining == 0 && !lifting) {
            readAs.put(key, node);
        } else {
            readAs.putIfAbsent(key, node);
        }
    }

    /** An entity join, or a to-one join below it, and the context of the statement it is made on. */
    private record StatementJoin(JoinContext statement, From<?, ?> join) {}

    /**
     * Whether the join {@code key} restricts this sub-query's rows alone: an {@code exists} path, or an {@code INNER}
     * join of a sub-query with terms of its own. Below an entity join it is made on the statement as {@code LEFT}, and
     * the sub-query's {@code WHERE} asks for its target (R-EXE-16, D-405). A semi-join holds the statement's terms, so
     * a join they need there keeps the type it would have on the statement.
     */
    private boolean restrictsSubquery(JoinKey key, JoinType type) {
        return required.contains(key) || !semiJoin && type == JoinType.INNER && leftJoining == 0;
    }

    /**
     * What {@code parent} is on the statement, when this context renders a sub-query and {@code parent} is an entity
     * join of the statement or a join below one; else {@code null}.
     */
    private StatementJoin statementJoin(From<?, ?> parent) {
        StatementJoin made = correlated.get(parent);
        if (made != null) {
            return made;
        }
        JoinedSource joined = joinedSourceNode(parent);
        return joined == null || !joined.entity() || joined.statement() == this || joined.statement().query == query
                ? null : new StatementJoin(joined.statement(), parent);
    }

    /**
     * The join below {@code parent} made on, or shared with, its statement, and correlated into this sub-query once.
     * Read from the sub-query without the correlation, a provider may render the join there, as an inner table: a row
     * without a target is lost (R-EXE-16, D-404). A join that restricts this sub-query restricts it alone, never the
     * statement (D-405). So a {@code RIGHT} join of a sub-query's own is read as {@code INNER}: on the statement it
     * would drop the rows without a target and add one for each target no row has.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private From<?, ?> joinOnStatement(StatementJoin parent, JoinKey key, String attribute, JoinType type,
            BiFunction<? extends From<?, ?>, CriteriaBuilder, ?> condition, String description) {
        JoinContext statement = parent.statement();
        JoinType kept = type != JoinType.RIGHT || lifting || semiJoin ? type : JoinType.INNER;
        Supplier<From<?, ?>> join = () ->
                statement.join(key, parent.join(), attribute, kept, condition, description);
        boolean restricts = restrictsSubquery(key, kept);
        boolean enclosing = statement.lifting;
        statement.lifting = lifting;
        From<?, ?> made;
        try {
            made = restricts || leftJoining > 0 ? statement.leftJoining(join) : join.get();
        } finally {
            statement.lifting = enclosing;
        }
        From<?, ?> inner = null;
        for (Map.Entry<From<?, ?>, StatementJoin> known : correlated.entrySet()) {
            if (known.getValue().join() == made) {
                inner = known.getKey();
            }
        }
        if (inner == null) {
            inner = ((Subquery<?>) query).correlate((Join) made);
            correlated.put(inner, new StatementJoin(statement, made));
            keys.put(inner, statement.keys.get(made));
            if (existsPath != null) {
                existsJoined.add(made.getJavaType());
            }
        }
        if (repeatedElement && made instanceof Join<?, ?> joined
                && joined.getAttribute() instanceof PluralAttribute<?, ?, ?>) {
            unsafeCorrelation(description + ". " + (leftJoining > 0 ? optionalReason(type, joined.getJoinType()) : "")
                    + "This would join the collection on the outer query and repeat or "
                    + "lose rows. Drop the repeated test and use " + existsOperation() + "(" + joinPath(key)
                    + ", ...) directly.");
        }
        if (restricts && restricting.add(inner)) {
            requireTarget(inner, ((Join<?, ?>) made).getAttribute(), parent.join());
        }
        return inner;
    }

    /**
     * Asks in this sub-query's WHERE for the target of {@code join}, along {@code attribute} of {@code parent}: the
     * joined entity, not a path to its id. A provider may read an embedded or a derived id as the foreign key, which
     * can be partly set without a target, or name a target that an {@code on(...)} refuses.
     */
    private void requireTarget(From<?, ?> join, Attribute<?, ?> attribute, From<?, ?> parent) {
        if (attribute instanceof SingularAttribute<?, ?> toOne && toOne.getType() instanceof EntityType<?>) {
            requiredConditions.add(cb.isNotNull(join));
        } else if (isJoinedEntity(parent)) {
            // An embeddable is there when its entity is. A to-many is refused once its join is made (MQ1911).
            requiredConditions.add(cb.isNotNull(joinedSourceNode(parent).key()));
        }
    }

    void rankedKey(ChildLoad<?, ?> child) {
        rankedChild = child;
    }

    /** Only reading the foreign key itself may cross a collection in a ranked keyed load (R-FCH-27). */
    Expression<?> selection(SelectField<?, ?> column) {
        if (rankedChild == null || !column.equals(rankedChild.field().foreignKey().orElseThrow())) {
            return column.expression(this);
        }
        selectingRankKey = true;
        try {
            return column.expression(this);
        } finally {
            selectingRankKey = false;
        }
    }

    private void touch(From<?, ?> from) {
        if (rankedChild != null && !selectingRankKey && from instanceof Join<?, ?> join
                && join.getAttribute() instanceof PluralAttribute<?, ?, ?>) {
            throw new ModelQueryDefinitionException(MqCode.MQ1715, rankedChild + ": firstPerParent cannot rank "
                    + "a read through the collection " + join.getAttribute().getName() + " outside the key match");
        }
        if (touchedToMany != null && from instanceof Join<?, ?> join
                && join.getAttribute() instanceof PluralAttribute<?, ?, ?> && !touchedToMany.contains(join)) {
            touchedToMany.add(join);
        }
    }

    /**
     * {@code parent} read as {@code subtype}, the node shared per statement. {@code read} says a column of the treated
     * node is read, rather than a join made from it or the node itself reached as a path (D-157).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    <T> From<?, T> treat(JoinKey key, From<?, ?> parent, Class<T> subtype, String description, boolean read) {
        Class<?> reached = parent.getJavaType();
        if (!reached.isAssignableFrom(subtype) && !subtype.isAssignableFrom(reached)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1106, description + ": cannot treat "
                    + reached.getSimpleName() + " as " + subtype.getSimpleName());
        }
        if (custom != null && !subtype.isAssignableFrom(reached)) {
            throw new ModelQueryConfigurationException(MqCode.MQ4016, description + ": a treated node read inside "
                    + "add(...) has no site the provider's table can check; filter it with a typed condition");
        }
        if (finished) {
            return (From<?, T>) builtRead(key, description).from();
        }
        JoinKey cacheKey = new JoinKey(keys.getOrDefault(parent, key.parent()), subtype.getName(), null, "");
        Resolved cached = joins.get(cacheKey);
        From<?, T> treated;
        if (cached != null) {
            treated = (From<?, T>) cached.from();
        } else {
            TreatRenderer renderer = renderOptions.treatRenderer().orElseThrow(() ->
                    new ModelQueryConfigurationException(MqCode.MQ4014, description
                            + ": a treated path needs the provider's TreatRenderer (ProviderSupport#treats(emf))"));
            treated = subtype.isAssignableFrom(reached) ? (From<?, T>) parent
                    : renderer.treat(cb, (From) parent, subtype);
            cached = new Resolved(treated, null);
            joins.put(cacheKey, cached);
            if (treated != parent) {
                keys.put(treated, cacheKey);
                treatedOf.put(treated, parent);
            }
        }
        readAs(key, cached);
        if (treated != parent && parent == root && declares != null) {
            if (declared == null) {
                declared = new Declared(declares, reached);
                narrowings.add(declared);
            }
            declared.types.add(subtype);
            if (read) {
                treatedReads++;
            }
        }
        return treated;
    }

    private JoinType resolvedType(JoinKey key, JoinKey parentKey, JoinType type) {
        if (leftJoinsOnly) {
            return JoinType.LEFT;
        }
        if (required.contains(key)) {
            return JoinType.INNER; // a LEFT join would make every row "exist"
        }
        if (joins.containsKey(new JoinKey(parentKey, key.attribute(), type, key.alias()))) {
            return type;
        }
        boolean left = leftJoining > 0 && type == JoinType.INNER || lifting && type == JoinType.RIGHT;
        return left ? JoinType.LEFT : type;
    }
}
