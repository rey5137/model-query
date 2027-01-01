package com.rey.modelquery.jpa;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.annotations.JoinKind;
import com.rey.modelquery.annotations.KeyJoinValidation;
import com.rey.modelquery.annotations.WindowFrame;
import com.rey.modelquery.annotations.WindowFunction;
import com.rey.modelquery.core.AggregateFeature;
import com.rey.modelquery.core.AggregateGate;
import com.rey.modelquery.core.BuiltQuery;
import com.rey.modelquery.core.ChildLoad;
import com.rey.modelquery.core.ChunkOptions;
import com.rey.modelquery.core.ColumnField;
import com.rey.modelquery.core.CountMode;
import com.rey.modelquery.core.Enricher;
import com.rey.modelquery.core.EntityLoad;
import com.rey.modelquery.core.ExpectedNarrowing;
import com.rey.modelquery.core.ExportOptions;
import com.rey.modelquery.core.ExpressionField;
import com.rey.modelquery.core.FetchPlan;
import com.rey.modelquery.core.ForeignKeyLookup;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyValues;
import com.rey.modelquery.core.JoinContext;
import com.rey.modelquery.core.JoinField;
import com.rey.modelquery.core.JoinPlan;
import com.rey.modelquery.core.KeyGroups;
import com.rey.modelquery.core.KeysetSlice;
import com.rey.modelquery.core.KeysetSpec;
import com.rey.modelquery.core.Limit;
import com.rey.modelquery.core.ModelDelete;
import com.rey.modelquery.core.ModelInsert;
import com.rey.modelquery.core.ModelPersist;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.NullPrecedence;
import com.rey.modelquery.core.OperatorFeature;
import com.rey.modelquery.core.OperatorGate;
import com.rey.modelquery.core.OrderField;
import com.rey.modelquery.core.PageSpec;
import com.rey.modelquery.core.ParameterSink;
import com.rey.modelquery.core.PersistenceContextMode;
import com.rey.modelquery.core.Phase;
import com.rey.modelquery.core.PrimaryKey;
import com.rey.modelquery.core.QueryParam;
import com.rey.modelquery.core.RecursiveCte;
import com.rey.modelquery.core.RecursiveSpec;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.TableField;
import com.rey.modelquery.core.TreatChecks;
import com.rey.modelquery.core.TrustedKey;
import com.rey.modelquery.core.StatementShape;
import com.rey.modelquery.core.StoredDates;
import com.rey.modelquery.core.UniqueKey;
import com.rey.modelquery.core.Row;
import com.rey.modelquery.core.RowCounts;
import com.rey.modelquery.core.RowLock;
import com.rey.modelquery.core.RowSelection;
import com.rey.modelquery.core.ScalarField;
import com.rey.modelquery.core.SelectField;
import com.rey.modelquery.core.ModelUpdate;
import com.rey.modelquery.core.SetOperation;
import com.rey.modelquery.core.Slice;
import com.rey.modelquery.core.MapLoad;
import com.rey.modelquery.core.ValueLoad;
import com.rey.modelquery.core.ValueOperands;
import com.rey.modelquery.core.ValuesInsert;
import com.rey.modelquery.core.SourceRenderer;
import com.rey.modelquery.core.SourceQuery;
import com.rey.modelquery.core.WindowField;
import com.rey.modelquery.core.WindowSpec;
import com.rey.modelquery.core.WriteGate;
import com.rey.modelquery.jpa.spi.ConflictClause;
import com.rey.modelquery.jpa.spi.EntityWriteSupport;
import com.rey.modelquery.jpa.spi.InsertSupport;
import com.rey.modelquery.jpa.spi.InsertTarget;
import com.rey.modelquery.jpa.spi.LockSupport;
import com.rey.modelquery.jpa.spi.ProviderSupport;
import com.rey.modelquery.jpa.spi.ReturningShape;
import com.rey.modelquery.jpa.spi.ReturningSupport;
import com.rey.modelquery.jpa.spi.SourceFeature;
import com.rey.modelquery.jpa.spi.VendorProfile;
import com.rey.modelquery.jpa.spi.WriteStatement;
import com.rey.modelquery.jpa.vendor.ChildStatements;
import com.rey.modelquery.jpa.vendor.HandOffObserver;
import com.rey.modelquery.jpa.vendor.InlineCountFallback;
import com.rey.modelquery.jpa.vendor.ResolvedVendor;
import com.rey.modelquery.jpa.vendor.TrustedKeyScans;
import com.rey.modelquery.jpa.vendor.VendorResolver;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.JoinTable;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.Parameter;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.PersistenceUnitUtil;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.Query;
import jakarta.persistence.QueryTimeoutException;
import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.CriteriaUpdate;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Fetch;
import jakarta.persistence.criteria.FetchParent;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.ParameterExpression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Selection;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.IdentifiableType;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.PluralAttribute;
import jakarta.persistence.metamodel.SingularAttribute;
import java.lang.reflect.AnnotatedElement;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.Spliterator;
import java.util.TreeSet;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * The executor {@link ModelQueryExecutor#create} returns.
 *
 * @implSpec R-EXE-01, R-EXE-02, R-EXE-03, R-EXE-04, R-EXE-05, R-EXE-06, R-EXE-07, R-EXE-09, R-QRY-09, R-PAG-01,
 *     R-PAG-02, R-PAG-03, R-PAG-04, R-PAG-05, R-PAG-06, R-PAG-07, R-PAG-08, R-PAG-09, R-PAG-10, R-PAG-11, R-PAG-12,
 *     R-PAG-13, R-PAG-14, R-AGG-09, R-EXE-08, R-EXE-11, R-WRT-07, R-WRT-08, R-WRT-14, R-WRT-15, R-WRT-16, R-WRT-17,
 *     R-WRT-18, R-WRT-19, R-WRT-20, R-WRT-23, R-FCH-04, R-FCH-05, R-FCH-06, R-FCH-09, R-FCH-11, R-FCH-12, D-61,
 *     D-62, D-63, D-99, R-WRT-26, R-WRT-33, R-VND-14
 */
final class DefaultModelQueryExecutor<E> implements ModelQueryExecutor<E>, ChildStatements.Runner {

    private static final System.Logger LOG = System.getLogger(DefaultModelQueryExecutor.class.getName());

    /** The prefix of the parameters an insert-select selects its write assignments' values as (R-WRT-49). */
    private static final String ASSIGNED = "mqAssigned";
    /**
     * The alias an {@code INLINE_COUNT} page selects its total as, after the model's columns and {@code mq_0id}, read
     * by alias only and outside D-146's {@code mq_<property>} space (R-EXE-15).
     */
    private static final String INLINE_TOTAL = "mq_0total";
    private static final System.Logger.Level DEBUG = System.Logger.Level.DEBUG;
    private static final System.Logger.Level TRACE = System.Logger.Level.TRACE;

    /** SQLState a provider reports for a statement its query timeout cancelled, PostgreSQL's {@code 57014}. */
    static final String CANCELLED_SQL_STATE = "57014";

    /** SQLState of a lock wait that expired, which H2 reports with the exception type of a query timeout. */
    static final String LOCK_WAIT_SQL_STATE = "HYT00";

    /**
     * The definitions whose phases and fetch-plan columns were checked, by {@code ModelQuery#definitionKey()}, which
     * the queries that differ in their bindings alone share. Each factory has its own metamodel, so check once
     * per definition and factory (D-21, D-201, D-389). Weak on both levels as in {@link #WRITES_CHECKED}.
     */
    private static final Map<EntityManagerFactory, Set<Object>> FIRST_RUN_CHECKED =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * The child loads and query definition keys that logged {@code MQ2608}, so each warns once (R-FCH-18, R-EXE-18).
     * Static, weak and synchronized: a load belongs to a fetch plan, and a query to its caller, shared across
     * executors and threads, and neither holds state of its own (INV-9).
     */
    private static final Set<Object> OUTSIDE_GROUP_WARNED = synchronizedWeakSet();

    /**
     * The write definitions whose metamodel checks passed, per factory (D-61): a definition is checked once for each
     * factory it runs on, since another factory may map the root differently. Weak on both levels, so neither a
     * closed factory nor a definition built per request stays reachable.
     */
    private static final Map<EntityManagerFactory, Set<Object>> WRITES_CHECKED =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** Only column routes, weak on both levels as in {@link #WRITES_CHECKED}. */
    private static final Map<EntityManagerFactory, Map<Object, Object>> VALUE_COLUMNS =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** Successful no-renderer scans, weak on both levels as {@link #WRITES_CHECKED} is. */
    private static final Map<EntityManagerFactory, Set<Object>> TREATS_CHECKED =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * The query definitions whose fetch plans' child statements were built and checked for a one-key round, per
     * factory and vendor profile, which together set the render options the builds depend on (D-138). Weak on every
     * level, as {@link #WRITES_CHECKED} is.
     */
    private static final Map<EntityManagerFactory, Map<VendorProfile, FetchBuildChecks>> FETCH_BUILDS_CHECKED =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** The factories {@code stream} warned of setting no fetch size on, so each is warned of once (R-VND-12). */
    private static final Set<EntityManagerFactory> FETCH_SIZE_UNSET = synchronizedWeakSet();

    /**
     * The calls, per definition key, that warned of an ignored {@code orderBy}, so each is warned of once (R-EXE-13,
     * D-201).
     */
    private static final Map<Object, Set<String>> ORDER_IGNORED =
            Collections.synchronizedMap(new WeakHashMap<>());

    /** The definition keys warned of a total contradicted by a treated offset page, once each (R-PAG-27, D-201). */
    private static final Set<Object> TOTAL_CONTRADICTED = synchronizedWeakSet();

    /** The mapped entity classes of each factory, read from its metamodel once; weak, so a closed factory is freed. */
    private static final Map<EntityManagerFactory, Set<Class<?>>> MAPPED_ENTITIES =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Parent key types whose SQL equality is Java equality, so a ranked partition holds one key (D-376). A column
     * boxes a primitive attribute type.
     */
    private static final List<Class<?>> RANKED_KEY_TYPES = List.of(Long.class, Integer.class, Short.class, Byte.class,
            BigInteger.class, Boolean.class, UUID.class);

    @Incubating
    private static final Map<EntityManagerFactory, Map<Class<?>, Optional<List<UniqueKey>>>> UNIQUE_KEYS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private final EntityManager em;
    private final Class<E> rootEntity;
    /** What a child load's executor is created with (R-FCH-06). */
    private final ModelQueryConfig config;
    private final EngineSwitches switches;
    private final FetchBuildChecks overriddenFetchBuildsChecked;
    @Incubating
    private final Map<Object, List<TrustedKey>> trustedFetchAudits;
    private final boolean keyJoinProofAvailable;
    /** The profile and provider support of {@code em}'s factory, resolved once per factory (R-VND-02). */
    private final ResolvedVendor vendor;
    /** The profile's facts as every query build of this executor renders by (D-34). */
    private final RenderOptions renderOptions;
    /** The profile's IN-list and bind-parameter limits, as key-based reads and writes clamp to them (D-63). */
    private final Keys keyLimits;
    /** The configured most keys per step-2 statement, or empty for the whole page within the clamp (R-PAG-07). */
    private final OptionalInt primaryKeyFirstBatchSize;
    /** The configured timeout for every statement, or empty for none (R-EXE-11). */
    private final Optional<Duration> queryTimeout;
    /** What keyset paging does with a NULL key ordered with {@code DEFAULT} precedence (R-PAG-05). */
    private final KeysetNullKeys keysetNullKeys;
    /** The configured page size of an {@code export} whose options leave it open (R-QRY-15). */
    private final int exportPageSize;
    /** The configured fetch size {@code stream} hands the profile (R-QRY-15). */
    private final int streamFetchSize;
    /**
     * Where the provider is configured to sort the NULLs of a bare order in both directions, or empty for the
     * database's default (R-PAG-05, D-36).
     */
    private final Optional<NullPrecedence> providerNulls;
    /** What a bulk write does to the persistence context unless it sets its own mode (R-WRT-15, D-62). */
    private final PersistenceContextMode persistenceContextMode;
    /** The configured keys per chunk of a chunked write whose options leave the size open (R-WRT-17, D-62). */
    private final int bulkWriteChunkSize;
    /** The configured callback for {@code commitEachChunk()}, or {@code null} for none (R-WRT-19, D-62). */
    private final ChunkTransactions chunkTransactions;
    /**
     * Whether a conflict update's {@code where} may read two or more of its assigned columns where the vendor reads
     * the stored row (R-WRT-34, D-117).
     */
    private final boolean conflictUpdateWhereOnAssignedColumns;
    /** The root's insert target, which the provider reads reflectively: read on first use, then kept. */
    private volatile InsertTarget insertTarget;
    /** Provider mapping facts for this root, computed on the first bulk delete (D-427). */
    private volatile DeleteMapping deleteMapping;
    /**
     * Whether the provider renders a window over the page statement: its {@code inlineCounts} answer, asked once,
     * and only where it also serves {@code sources()} (R-EXE-15 fallback 1, R-VND-27).
     */
    private final boolean inlineCounts;
    /**
     * The definition keys whose {@code INLINE_COUNT} fallback this executor logged, so each definition is logged once
     * per executor, whatever its bindings: the reason can depend on the factory, and a {@code static final} query is
     * shared between executors (R-EXE-15, INV-9, D-201). Weak, so a query built per request does not stay reachable.
     */
    private final Set<Object> inlineCountFallbacksLogged = synchronizedWeakSet();
    /**
     * The executors, by parent entity, that run this executor's correlated children whose parents aren't its root
     * entity: built on first use and kept, so their render options and first-run checks are not redone every page
     * (R-FCH-25). Per executor, never on a query (INV-9).
     */
    private final Map<Class<?>, DefaultModelQueryExecutor<?>> correlatedChildExecutors = new ConcurrentHashMap<>();

    DefaultModelQueryExecutor(EntityManager em, Class<E> rootEntity, ModelQueryConfig config) {
        this(em, rootEntity, config, EngineSwitches.defaults(), UnaryOperator.identity());
    }

    private DefaultModelQueryExecutor(EntityManager em, Class<E> rootEntity, ModelQueryConfig config,
            EngineSwitches switches, UnaryOperator<RenderOptions> renderOptionsOverride) {
        this.em = Objects.requireNonNull(em, "em");
        this.rootEntity = Objects.requireNonNull(rootEntity, "rootEntity");
        this.config = Objects.requireNonNull(config, "config");
        this.switches = Objects.requireNonNull(switches, "switches");
        EntityManagerFactory emf = em.getEntityManagerFactory();
        this.vendor = VendorResolver.withSupplied(emf, VendorResolver.resolve(emf, config.vendor(),
                config.mysqlStreamingMode()), config.vendorProfiles());
        if (config.targetVendors().isPresent()) {
            TargetVendors.check(config.targetVendors().get(), emf, vendor);
        }
        VendorProfile profile = vendor.profile();
        this.providerNulls = vendor.providerSupport()
                .flatMap(support -> support.defaultNullPrecedence(em.getEntityManagerFactory()));
        RenderOptions options = RenderOptions.of(profile.maxInListSize(), profile.maxBindParameters());
        options = vendor.providerSupport()
                .flatMap(ProviderSupport::nullPrecedence)
                .map(options::withNullPrecedenceRenderer)
                .orElse(options);
        options = vendor.providerSupport()
                .flatMap(support -> support.constants(emf))
                .map(options::withConstantRenderer)
                .orElse(options);
        options = !profile.sequences() ? options : vendor.providerSupport()
                .flatMap(support -> support.sequences(emf))
                .map(options::withSequenceRenderer)
                .orElse(options);
        options = !profile.nativeNullSafeEquality() ? options : vendor.providerSupport()
                .flatMap(ProviderSupport::nullSafeEquality)
                .map(options::withNullSafeEqualityRenderer)
                .orElse(options);
        options = vendor.providerSupport()
                .flatMap(ProviderSupport::subqueries)
                .map(options::withSubqueryRenderer)
                .orElse(options);
        options = vendor.providerSupport()
                .flatMap(support -> support.treats(emf))
                .map(options::withTreatRenderer)
                .orElse(options)
                .withMetamodel(emf.getMetamodel()); // ofType's subtypes (R-FLT-28)
        options = vendor.providerSupport()
                .flatMap(support -> support.operands(emf))
                .map(options::withOperandBinder)
                .orElse(options);
        options = vendor.providerSupport()
                .flatMap(ProviderSupport::aggregates)
                .map(options::withAggregateRenderer)
                .orElse(options);
        RenderOptions optionsBeforeEntityJoins = options;
        options = vendor.providerSupport()
                .map(support -> entityJoins(emf, support, optionsBeforeEntityJoins))
                .orElse(options);
        var catalog = switches.keyJoinProof() ? profile.keyCatalog() : Optional.<VendorProfile.KeyCatalog>empty();
        var provider = vendor.providerSupport();
        this.keyJoinProofAvailable = catalog.isPresent() && provider.isPresent();
        if (keyJoinProofAvailable) {
            options = options.withKeyJoinProof((entity, attributes) -> KeyJoinProofs.proves(em, emf,
                    provider.orElseThrow(), catalog.orElseThrow(), entity, attributes));
        }
        // Asked once, as the binder is; without a ProviderSupport no Hibernate key is read here (R-VND-28, INV-7).
        options = options.withInlinesValues(vendor.providerSupport()
                .map(support -> support.inlinesValues(emf))
                .orElse(false));
        RenderOptions defaults = sources(options.withOperatorGate(operatorGate(emf))
                .withAggregateGate(aggregateGate()));
        this.renderOptions = renderOptionsOverride.apply(defaults);
        // An override can change the statements (and bind counts) even on the same factory and vendor profile.
        boolean audit = config.trustedKeyAudit() == TrustedKeyAudit.FIRST_USE;
        this.overriddenFetchBuildsChecked = renderOptions == defaults && !audit ? null : new FetchBuildChecks();
        this.trustedFetchAudits = audit ? Collections.synchronizedMap(new WeakHashMap<>()) : null;
        this.keyLimits = new Keys(profile.maxInListSize(), profile.maxBindParameters());
        this.primaryKeyFirstBatchSize = config.primaryKeyFirstBatchSize();
        this.queryTimeout = config.queryTimeout();
        this.keysetNullKeys = config.keysetNullKeys();
        this.exportPageSize = config.exportPageSize();
        this.streamFetchSize = config.streamFetchSize();
        this.persistenceContextMode = config.persistenceContextMode();
        this.bulkWriteChunkSize = config.bulkWriteChunkSize();
        this.chunkTransactions = config.chunkTransactions().orElse(null);
        this.conflictUpdateWhereOnAssignedColumns = config.conflictUpdateWhereOnAssignedColumns();
        this.inlineCounts = vendor.providerSupport()
                .filter(support -> support.sources().isPresent())
                .map(support -> support.inlineCounts(emf))
                .orElse(false);
    }

    @Incubating
    private static RenderOptions entityJoins(EntityManagerFactory emf, ProviderSupport support, RenderOptions options) {
        return support.entityJoins().map(options::withEntityJoinRenderer).orElse(options)
                .withUniqueKeys(entity -> UNIQUE_KEYS.computeIfAbsent(emf, factory -> new ConcurrentHashMap<>())
                        .computeIfAbsent(entity, type -> support.uniqueKeys(emf, type).map(List::copyOf)));
    }

    DefaultModelQueryExecutor<E> withSwitches(EngineSwitches switches, UnaryOperator<RenderOptions> renderOptions) {
        return new DefaultModelQueryExecutor<>(em, rootEntity, config, switches, renderOptions);
    }

    private boolean directMapping() {
        return switches.directMapping() && !observing();
    }

    private boolean flatMapping(ModelQuery<?, ?, ?> q) {
        return switches.directMapping() && isFlatEligible(q);
    }

    /** The vendor's answer for every {@link AggregateFeature}, asked once so no render asks a profile (R-VND-29). */
    private AggregateGate aggregateGate() {
        Set<AggregateFeature> features = EnumSet.noneOf(AggregateFeature.class);
        for (AggregateFeature feature : AggregateFeature.values()) {
            if (vendor.profile().aggregates(feature)) {
                features.add(feature);
            }
        }
        return AggregateGate.of(String.valueOf(vendor.detectedVendor()), features);
    }

    /**
     * The vendor's and the provider's answer for every {@link OperatorFeature}, asked once here so no render asks a
     * profile; with no {@code ProviderSupport} the provider serves none (R-VND-23, D-169).
     */
    private OperatorGate operatorGate(EntityManagerFactory emf) {
        Set<OperatorFeature> vendorFeatures = EnumSet.noneOf(OperatorFeature.class);
        Set<OperatorFeature> providerFeatures = EnumSet.noneOf(OperatorFeature.class);
        for (OperatorFeature feature : OperatorFeature.values()) {
            if (vendor.profile().operators(feature)) {
                vendorFeatures.add(feature);
            }
            if (vendor.providerSupport().map(support -> support.operators(emf, feature)).orElse(false)) {
                providerFeatures.add(feature);
            }
        }
        return OperatorGate.of(String.valueOf(vendor.detectedVendor()), vendorFeatures, providerFeatures);
    }

    /**
     * {@code options} with the factory's CTE and window support for a query rooted at a source, when its provider has
     * one: every statement built over a source then registers the source's own CTE on itself (R-SRC-12) and renders
     * its windows (R-SRC-04). A target whose vendor lacks a feature the source uses — {@link SourceFeature#CTE},
     * {@link SourceFeature#WINDOW}, recursion, a set operation, or {@link SourceFeature#RECURSIVE_COMPOSITE_KEY} for
     * a recursive source over a multi-column node key — gets a renderer that refuses the query with {@code MQ4015} as
     * it is built, and a provider with no
     * {@link SourceRenderer} leaves the options without one, which {@code core} refuses with {@code MQ4014}; both are
     * before any statement (R-SRC-11, D-143).
     */
    private RenderOptions sources(RenderOptions options) {
        Optional<SourceRenderer> support = vendor.providerSupport().flatMap(ProviderSupport::sources);
        if (support.isEmpty()) {
            return options;
        }
        SourceRenderer renderer = support.get();
        Optional<String> databaseVersion = vendor.providerSupport()
                .flatMap(provider -> provider.dialectVersion(em.getEntityManagerFactory()));
        return options.withSourceRenderer(gatedSources(renderer, databaseVersion, query -> {}));
    }

    private interface GatedSources extends SourceRenderer {
        SourceRenderer observingChains(Consumer<AbstractQuery<?>> observer);
    }

    private GatedSources gatedSources(SourceRenderer renderer, Optional<String> databaseVersion,
            Consumer<AbstractQuery<?>> chainedRoot) {
        return new GatedSources() {
            @Override
            public SourceRenderer observingChains(Consumer<AbstractQuery<?>> observer) {
                return gatedSources(renderer, databaseVersion, observer);
            }

            @Override
            public void checkTreeRead() {
                if (vendor.profile().sources(SourceFeature.RECURSIVE)
                        && !vendor.profile().sources(SourceFeature.CHECKED_TREE_READ, databaseVersion)) {
                    throw new ModelQueryConfigurationException(MqCode.MQ4019, rootEntity.getSimpleName()
                            + ": " + vendor.detectedVendor() + " version " + databaseVersion.orElse("unknown")
                            + " cannot run a checked tree read (SourceFeature.CHECKED_TREE_READ); set "
                            + "jakarta.persistence.database-product-version or keep Hibernate JDBC metadata access "
                            + "enabled, or upgrade H2 to 2.3.232");
                }
            }

            @Override
            public void checkRecursiveSourceRead() {
                if (vendor.profile().sources(SourceFeature.RECURSIVE)
                        && !vendor.profile().sources(SourceFeature.RECURSIVE_DERIVED_READ, databaseVersion)) {
                    throw new ModelQueryConfigurationException(MqCode.MQ4018, rootEntity.getSimpleName()
                            + ": " + vendor.detectedVendor() + " version " + databaseVersion.orElse("unknown")
                            + " cannot read a recursive source through another source "
                            + "(SourceFeature.RECURSIVE_DERIVED_READ); set "
                            + "jakarta.persistence.database-product-version "
                            + "or keep Hibernate JDBC metadata access enabled");
                }
            }

            @Override
            public Root<Tuple> cte(CriteriaQuery<?> outer, CriteriaQuery<Tuple> body) {
                requireCte();
                return renderer.cte(outer, body);
            }

            @Override
            public CteHandle register(CriteriaQuery<?> top, CriteriaQuery<Tuple> body) {
                requireCte();
                return renderer.register(top, body);
            }

            @Override
            public RecursiveCte recursive(CriteriaQuery<?> outer, RecursiveSpec spec) {
                requireRecursive(spec);
                return renderer.recursive(outer, spec);
            }

            @Override
            public RecursiveHandle registerRecursive(CriteriaQuery<?> top, RecursiveSpec spec) {
                requireRecursive(spec);
                return renderer.registerRecursive(top, spec);
            }

            @Override
            public Root<Tuple> from(AbstractQuery<?> query, CteHandle inner) {
                chainedRoot.accept(query);
                return renderer.from(query, inner);
            }

            @Override
            public From<?, Tuple> join(From<?, ?> outer, CteHandle source, JoinKind kind,
                    Function<From<?, Tuple>, Predicate> on) {
                requireCte();
                return renderer.join(outer, source, kind, on);
            }

            private void requireCte() {
                if (!vendor.profile().sources(SourceFeature.CTE)) {
                    throw new ModelQueryConfigurationException(MqCode.MQ4015, rootEntity.getSimpleName()
                            + ": this query reads a source, and " + vendor.detectedVendor()
                            + " has no CTE support (VendorProfile#sources(SourceFeature.CTE))");
                }
            }

            private void requireRecursive(RecursiveSpec spec) {
                if (!vendor.profile().sources(SourceFeature.RECURSIVE)) {
                    throw new ModelQueryConfigurationException(MqCode.MQ4015, rootEntity.getSimpleName()
                            + ": this source recurses, and " + vendor.detectedVendor()
                            + " has no recursive CTE support (VendorProfile#sources(SourceFeature.RECURSIVE))");
                }
                // A node key of more than one column has to reach the cycle clause whole, which H2's emulation rejects
                // (RFC 0014 §7); the fact is the vendor's, so it is answered before any statement (R-VND-21).
                if (spec.keyAliases().size() > 1
                        && !vendor.profile().sources(SourceFeature.RECURSIVE_COMPOSITE_KEY)) {
                    throw new ModelQueryConfigurationException(MqCode.MQ4015, rootEntity.getSimpleName()
                            + ": this source's node key has " + spec.keyAliases().size() + " columns, and "
                            + vendor.detectedVendor() + " cannot recurse over a composite key "
                            + "(VendorProfile#sources(SourceFeature.RECURSIVE_COMPOSITE_KEY)); key the source on one "
                            + "column or target another vendor");
                }
                // The recursion needs a level past maxDepth and the final, empty iteration, which MySQL counts against
                // cte_max_recursion_depth as well; the spike measured maxDepth 998 served and 999 refused there
                // (RFC 0013 §5).
                int needed = spec.maxDepth() + 2;
                int ceiling = vendor.profile().maxRecursionDepth();
                if (needed > ceiling) {
                    throw new ModelQueryConfigurationException(MqCode.MQ4015, rootEntity.getSimpleName()
                            + ": maxDepth(" + spec.maxDepth() + ") recurses through " + needed + " levels, and "
                            + vendor.detectedVendor() + " allows " + ceiling
                            + " (VendorProfile#maxRecursionDepth()); lower maxDepth or target another vendor");
                }
            }

            @Override
            public Expression<?> window(CriteriaBuilder cb, WindowSpec spec) {
                checkWindow();
                return renderer.window(cb, spec);
            }

            @Override
            @Incubating
            public Expression<?> extendedWindow(CriteriaBuilder cb, WindowSpec spec) {
                checkWindow();
                return renderer.extendedWindow(cb, spec);
            }

            private void checkWindow() {
                if (!vendor.profile().sources(SourceFeature.WINDOW)) {
                    throw new ModelQueryConfigurationException(MqCode.MQ4015, rootEntity.getSimpleName()
                            + ": this source uses a window field, and " + vendor.detectedVendor()
                            + " has no window support (VendorProfile#sources(SourceFeature.WINDOW))");
                }
            }

            @Override
            public CriteriaQuery<Tuple> combine(CriteriaBuilder cb, SetOperation operation, CriteriaQuery<Tuple> left,
                    CriteriaQuery<Tuple> right) {
                SourceFeature feature = switch (operation) {
                    case UNION, UNION_ALL -> SourceFeature.UNION;
                    case INTERSECT -> SourceFeature.INTERSECT;
                    case EXCEPT -> SourceFeature.EXCEPT;
                };
                if (!vendor.profile().sources(feature)) {
                    throw new ModelQueryConfigurationException(MqCode.MQ4015, rootEntity.getSimpleName()
                            + ": this source combines branches with " + operation + ", and " + vendor.detectedVendor()
                            + " has no " + feature + " support (VendorProfile#sources(SourceFeature." + feature
                            + "))");
                }
                return renderer.combine(cb, operation, left, right);
            }
        };
    }

    @Override
    public <M> List<M> list(ModelQuery<E, ?, M> q, Limit limit) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return listInCall(q, limit);
        }
    }

    private <M> List<M> listInCall(ModelQuery<E, ?, M> q, Limit limit) {
        Objects.requireNonNull(q, "q");
        Objects.requireNonNull(limit, "limit");
        refuseKeyGroups(q, "list(query, limit)");
        checkFirstRun(q);
        LOG.log(DEBUG, () -> "list " + q + ": " + limit);
        if (zeroLimit(limit) && q.lock().isEmpty() && !preflights(q)) {
            return List.of(); // no statement runs for a zero limit (R-EXE-06)
        }
        BuiltQuery<M> built = checkedJoins(q.buildQuery(em.getCriteriaBuilder(), Phase.MODEL, renderOptions));
        Optional<LockSupport> lock = lockChecks(q, built, "list(query, limit)");
        var validation = limitedKeyCheck(q, built, limit);
        preflightRead(q, "list", built, validation);
        if (zeroLimit(limit)) {
            return List.of(); // no statement runs for a zero limit (R-EXE-06)
        }
        TypedQuery<Tuple> query = limited(q, built, limit, validation);
        applyLock(lock, q, query);
        if (flatMapping(q)) {
            return mapFlat(q, built, query, validation);
        }
        return directMapping() ? mapFetch(q, built, query, validation)
                : models(q, mapAll(q, built, query, validation));
    }

    // ---- single-row reads

    @Override
    public <M> Optional<M> one(ModelQuery<E, ?, M> q) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return oneInCall(q);
        }
    }

    private <M> Optional<M> oneInCall(ModelQuery<E, ?, M> q) {
        Objects.requireNonNull(q, "q");
        refuseKeyGroups(q, "one(query)");
        checkFirstRun(q);
        LOG.log(DEBUG, () -> "one " + q);
        q.lock().filter(lock -> lock.waitPolicy() == RowLock.Wait.SKIP_LOCKED).ifPresent(lock -> {
            throw new ModelQueryExecutionException(MqCode.MQ2211, q + ": one(query) cannot lock with SKIP_LOCKED, "
                    + "because it reads LIMIT 2 to check uniqueness and a locked second match would be invisible; "
                    + "use first(query) with SKIP_LOCKED to claim the next unlocked row");
        });
        warnOfIgnoredOrder(q, "one(query)");
        BuiltQuery<M> built = checkedJoins(q.buildQuery(em.getCriteriaBuilder(), Phase.MODEL, renderOptions));
        built.query().orderBy(List.<Order>of()); // at most one row is read, so no order (R-EXE-12)
        selectKeyJoinGuards(q, built);
        return atMostOne(q, built, "one(query)", null);
    }

    @Override
    public <M> Optional<M> first(ModelQuery<E, ?, M> q) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return firstInCall(q);
        }
    }

    private <M> Optional<M> firstInCall(ModelQuery<E, ?, M> q) {
        Objects.requireNonNull(q, "q");
        refuseKeyGroups(q, "first(query)");
        checkFirstRun(q);
        LOG.log(DEBUG, () -> "first " + q);
        List<? extends SelectField<M, ?>> tieBreakers = tieBreakers(q);
        // A grouped query without group keys only aggregates, so it has exactly one row to choose.
        if (q.orderBy().isEmpty() && tieBreakers.isEmpty() && !q.isGrouped()) {
            throw new ModelQueryExecutionException(MqCode.MQ2203, q + ": first(query) needs an orderBy or a "
                    + "primary key to choose the same row on every database");
        }
        CriteriaBuilder cb = em.getCriteriaBuilder();
        BuiltQuery<M> built = checkedJoins(q.buildQuery(cb, Phase.MODEL, renderOptions));
        if (needsEveryColumn(q) && !(q.isGrouped() && tieBreakers.isEmpty())) {
            // No key tells these rows apart: the order closes as an offset page's does, so both choose one row.
            appendStableOrder(q, built, true, "first(query)");
        } else {
            closeFirstOrder(q, built, tieBreakers);
        }
        selectKeyJoinGuards(q, built);
        Optional<LockSupport> lock = lockChecks(q, built, "first(query)");
        var validation = keyCheck(q, built, q.isGrouped(), OptionalInt.empty(), 1);
        preflightRead(q, "first(query)", built, validation);
        TypedQuery<Tuple> query = limited(q, built, Limit.of(1), validation);
        applyLock(lock, q, query);
        return modelOf(q, built, rows(q, built, query, validation));
    }

    /** The key closes the order; a column that can be NULL sorts NULLs last on every vendor (R-EXE-12, INV-6). */
    private <M> void closeFirstOrder(ModelQuery<E, ?, M> q, BuiltQuery<M> built,
            List<? extends SelectField<M, ?>> tieBreakers) {
        // An offset page closes with a plain asc, so where a tie-breaker holds a NULL (a nullable group key or declared
        // key) a vendor that sorts NULLs first gives a first page this row doesn't open: a known difference (D-395).
        List<Order> orders = new ArrayList<>(built.query().getOrderList());
        for (SelectField<M, ?> column : tieBreakers) {
            if (!isOrdered(q, column)) {
                OrderField<M, ?> order = mayBeNull(column, built.joins()) ? column.asc().nullsLast() : column.asc();
                orders.addAll(order.toOrders(built.joins(), em.getCriteriaBuilder(), q.isGrouped()));
            }
        }
        built.query().orderBy(orders);
    }

    @Override
    public <K, M> Optional<M> one(ModelQuery<E, K, M> q, K key) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return oneInCall(q, key);
        }
    }

    private <K, M> Optional<M> oneInCall(ModelQuery<E, K, M> q, K key) {
        Objects.requireNonNull(q, "q");
        if (key == null) {
            throw new IllegalArgumentException(q + ": one(query, key) needs a key, and it is null");
        }
        checkFirstRun(q);
        refuseNonUniqueSource(q, "one(query, key)");
        LOG.log(DEBUG, () -> "one " + q + " by key");
        PrimaryKey<M, K> primaryKey = q.primaryKey().orElseThrow(() -> new ModelQueryExecutionException(
                MqCode.MQ2203, q + ": one(query, key) needs a primary key to filter on, and " + (q.isGrouped()
                        ? "a grouped query has none" : "primaryKey(...) was not set")));
        CriteriaBuilder cb = em.getCriteriaBuilder();
        warnOfIgnoredOrder(q, "one(query, key)");
        // The key's group and its values, before any statement; one group, so groupWhen's rule isn't asked (D-208).
        KeyGroups<K, ?> groups = q.keyGroups().orElse(null);
        Map<QueryParam<?>, Object> values = groups == null ? Map.of()
                : groups.values(groups.groupOf(key, q), q + ", the group of key " + key);
        if (groups != null && !switches.keyGroups()) {
            values = groups.catchAll().orElseThrow();
        }
        BuiltQuery<M> built = byKey(q, primaryKey, cb, key, values);
        if (preflights(q)) {
            preflight(q, "one(query, key)", StatementShape.CONTENT, built);
        }
        Optional<M> found = atMostOne(q, built, "one(query, key)", primaryKey);
        if (found.isEmpty() && groups != null && groups.verifiesMissing() && switches.keyGroups()) {
            // The key found no row in its group: read again with the catch-all's values (R-EXE-18, D-206).
            LOG.log(DEBUG, () -> "one " + q + ": the key found no row in its group, re-read");
            found = atMostOne(q, byKey(q, primaryKey, cb, key, groups.catchAll().orElseThrow()), "one(query, key)",
                    primaryKey);
            found.ifPresent(model -> warnOfRowOutsideGroup(q, q.definitionKey(), groups, key));
        }
        return found;
    }

    /**
     * The statement of {@code one(q, key)}: {@code q} built with {@code values}, a key group's, bound, filtered to
     * {@code key} and unordered, as at most one row is read (R-EXE-12, R-EXE-18).
     */
    private <K, M> BuiltQuery<M> byKey(ModelQuery<E, K, M> q, PrimaryKey<M, K> primaryKey, CriteriaBuilder cb, K key,
            Map<QueryParam<?>, Object> values) {
        BuiltQuery<M> built = checkedJoins(q.buildQuery(cb, Phase.MODEL, renderOptions, values));
        built.query().orderBy(List.<Order>of());
        Predicate byKey = primaryKey.equal(key, built.joins(), cb);
        Predicate own = built.query().getRestriction();
        built.query().where(own == null ? byKey : cb.and(own, byKey));
        selectKeyJoinGuards(q, built);
        return built;
    }

    /**
     * {@code MQ2215} before any statement: {@code q}'s key groups give its group params a value only in the rounds of
     * {@code byKeys} and {@code one(q, key)}, so {@code call}, any other read, can't run it (R-EXE-18, D-207).
     */
    private static void refuseKeyGroups(ModelQuery<?, ?, ?> q, String call) {
        q.keyGroups().ifPresent(groups -> {
            throw new ModelQueryExecutionException(MqCode.MQ2215, q + ": " + call + " can't read a query with key "
                    + "groups, which bind " + groups.params().stream().map(String::valueOf).sorted().toList()
                    + " only per group of byKeys(query, keys) and one(query, key); read it by key, or build a "
                    + "query without keyGroups(...) and bind those params");
        });
    }

    /** Warns once per query and call that {@code call} ignores {@code q}'s {@code orderBy} (R-EXE-05, R-EXE-13). */
    private void warnOfIgnoredOrder(ModelQuery<?, ?, ?> q, String call) {
        if (q.orderBy().isEmpty()) {
            return;
        }
        boolean first;
        synchronized (ORDER_IGNORED) {
            first = ORDER_IGNORED.computeIfAbsent(q.definitionKey(), key -> new HashSet<>()).add(call);
        }
        if (first) {
            LOG.log(System.Logger.Level.WARNING, "{0}: {1} ignores the query''s orderBy{2}", q, call,
                    call.startsWith("byKeys") ? "; the map is in key order" : "");
        }
    }

    /**
     * Why {@code q}'s {@code INLINE_COUNT} page reads its total from {@code COUNT}'s statements instead of a window on
     * {@code first}, its page statement or step 1's key query, or empty where {@code first} carries the window: only
     * where {@code counting}, the count {@code COUNT} would run, is {@code first}'s own rows counted (R-EXE-15
     * fallbacks 1–4). Decided after {@code buildQuery}, so a customizer's {@code distinct()} or join is seen. Where
     * {@code keysFirst}, {@code first} is the {@code PRIMARY_KEY} statement and {@code counting} the {@code MODEL} one,
     * so a to-many join in {@code first} alone, a customizer's {@code LEFT} join that R-PAG-15 admits, repeats keys
     * {@code COUNT} counts once.
     */
    private Optional<String> inlineCountFallback(Counting<?> counting, BuiltQuery<?> first, boolean keysFirst) {
        if (!inlineCounts) {
            return Optional.of("the provider renders no window over the page statement (no ProviderSupport, or its "
                    + "inlineCounts(emf) is false or its sources() is empty)");
        }
        if (first.query().isDistinct() || counting.built().query().isDistinct()) {
            return Optional.of("the statement is DISTINCT, which applies after the window counts");
        }
        if (counting.notWindowed().isPresent()) {
            return counting.notWindowed();
        }
        if (keysFirst && first.query().getRoots().stream().anyMatch(DefaultModelQueryExecutor::hasToManyJoin)) {
            return Optional.of("step 1's key query carries a to-many join, which repeats a key COUNT counts once");
        }
        return Optional.empty();
    }

    /**
     * Selects {@code count(1) over ()} as {@link #INLINE_TOTAL} after {@code built}'s own selection, through the
     * provider's window renderer: after {@code buildQuery}, so the customizer can't drop it, and before any preflight,
     * so the statement checked is the one run (R-EXE-15, R-VND-27).
     */
    private int selectInlineTotal(BuiltQuery<?> built) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        // inlineCounts holds only where the provider serves sources() (R-EXE-15 fallback 1).
        SourceRenderer renderer = vendor.providerSupport().flatMap(ProviderSupport::sources).orElseThrow();
        Expression<?> total = renderer.window(cb, new WindowSpec(WindowFunction.COUNT, cb.literal(1), List.of(),
                List.of(), WindowFrame.NONE, 0, null));
        CriteriaQuery<Tuple> query = built.query();
        var selected = new ArrayList<Selection<?>>(selected(query));
        Set<String> aliases = new HashSet<>();
        selected.forEach(selection -> aliases.add(selection.getAlias()));
        String alias = INLINE_TOTAL;
        for (int suffix = 1; aliases.contains(alias); suffix++) {
            alias = INLINE_TOTAL + "_" + suffix;
        }
        int slot = selected.size();
        selected.add(total.alias(alias));
        query.multiselect(selected);
        return slot;
    }

    /** {@code query}'s selected items, whatever a customizer made of them. */
    private static List<Selection<?>> selected(CriteriaQuery<?> query) {
        Selection<?> own = query.getSelection();
        return own.isCompoundSelection() ? own.getCompoundSelectionItems() : List.of(own);
    }

    /** The total {@code tuple}'s window read, by its position in the final projection (R-EXE-15). */
    private static long inlineTotal(Tuple tuple, int slot) {
        return ((Number) tuple.get(slot)).longValue();
    }

    /** Logs {@code reason} at {@code DEBUG} the first time this executor falls back for {@code q} (R-EXE-15). */
    private void logInlineCountFallback(ModelQuery<?, ?, ?> q, String reason) {
        if (inlineCountFallbacksLogged.add(q.definitionKey())) {
            LOG.log(DEBUG, () -> "page " + q + ": INLINE_COUNT runs COUNT's statements for the total, because "
                    + reason + " (R-EXE-15)");
        }
    }

    private void logInlineCountPastEnd(ModelQuery<?, ?, ?> q, int offset) {
        logInlineCountFallback(q, "the page is past the end: it read no row at offset " + offset);
    }

    private void warnOfContradictedTotal(ModelQuery<?, ?, ?> q, long offset, int rows, long total) {
        if (rows == 0 || rows <= total - offset || !TreatChecks.treated(q)) {
            return;
        }
        boolean first;
        synchronized (TOTAL_CONTRADICTED) {
            first = TOTAL_CONTRADICTED.add(q.definitionKey());
        }
        if (first) {
            LOG.log(System.Logger.Level.WARNING, "MQ2214: {0}: offset {1} returned {2} rows with total {3}; "
                    + "a row may have committed between the count and content; use REPEATABLE READ or a snapshot "
                    + "around page()", q, offset, rows, total);
        }
    }

    // ---- reads by many keys

    @Override
    public <K, M> Map<K, M> byKeys(ModelQuery<E, K, M> q, Collection<? extends K> keys) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return byKeysInCall(q, keys);
        }
    }

    private <K, M> Map<K, M> byKeysInCall(ModelQuery<E, K, M> q, Collection<? extends K> keys) {
        Objects.requireNonNull(q, "q");
        Objects.requireNonNull(keys, "keys");
        checkFirstRun(q);
        refuseNonUniqueSource(q, "byKeys(query, keys)");
        LOG.log(DEBUG, () -> "byKeys " + q + ": " + keys.size() + " keys");
        PrimaryKey<M, K> primaryKey = q.primaryKey().orElseThrow(() -> new ModelQueryExecutionException(
                MqCode.MQ2203, q + ": byKeys(query, keys) needs a primary key to filter on, and " + (q.isGrouped()
                        ? "a grouped query has none" : "primaryKey(...) was not set")));
        CriteriaBuilder cb = em.getCriteriaBuilder();
        // The statement's own binds, before any key is added; primaryKeyFirstBatchSize does not apply (R-EXE-13).
        BuiltQuery<M> counted = checkedJoins(q.buildQuery(cb, Phase.MODEL, renderOptions));
        // The lock refusals run before the no-keys short cut, so they fail the same way for any keys (R-EXE-14).
        Optional<LockSupport> lock = lockChecks(q, counted, "byKeys(query, keys)");
        // Each caller key to the attribute value it matches by (R-COL-11); keys converting to one value share a row.
        Map<K, Object> converted = new LinkedHashMap<>();
        // Match by stored key, but bind the attribute value: a JPA converter can depend on its class (D-424).
        Map<Object, Object> attributes = new LinkedHashMap<>();
        for (K key : keys) {
            if (!converted.containsKey(key)) {
                Object attribute = primaryKey.attributeKey(key);
                Object stored = primaryKey.storedKey(attribute, counted.joins());
                converted.put(key, stored);
                attributes.putIfAbsent(stored, attribute);
            }
        }
        boolean preflighted = preflights(q);
        if (converted.isEmpty()) {
            if (preflighted) {
                // Before the no-keys short cut too, so a refused statement fails the same way for any keys.
                preflight(q, "byKeys(query, keys)", StatementShape.CONTENT, counted);
            }
            return Map.of();
        }
        warnOfIgnoredOrder(q, "byKeys(query, keys)");
        Set<Object> requested = attributes.keySet();
        // A locked call sorts its Comparable keys, so concurrent callers lock in one order (R-EXE-14).
        Optional<List<Object>> sorted = lock.isPresent() ? sortedForLocking(requested) : Optional.empty();
        List<Object> distinct = sorted.orElseGet(() -> List.copyOf(requested));
        KeyGroups<K, ?> groups = q.keyGroups().orElse(null);
        // Each value is grouped by the first caller key converting to it, so it is read once (R-EXE-18).
        Map<Object, K> callers = new HashMap<>();
        converted.forEach((key, value) -> callers.putIfAbsent(value, key));
        List<KeyRun> byGroup = groups == null ? List.of(new KeyRun(distinct, Map.of()))
                : keyRuns(q, groups, distinct, callers::get);
        // Sorted keys run in runs of one group contiguous in the sorted order, so each round's keys lie above the
        // previous round's; groupWhen's rule still sees the per-group counts (R-EXE-14, R-EXE-18, D-210).
        List<KeyRun> lockOrdered = sorted.isPresent() ? lockOrderRuns(byGroup, distinct) : byGroup;
        // The first round sizes the rest, and under groupWhen with two groups or more the catch-all run sizes it, as
        // for a child load; the group's binds count against the limits (R-EXE-13, R-EXE-18, R-PAG-07, D-32).
        KeyRun ungrouped = groups == null || (groups.rule().isEmpty() && switches.keyGroups()) ? null
                : new KeyRun(distinct, groups.catchAll().orElseThrow()); // groupWhen and the reference require one
        var rounds = new KeyedRounds<>(q, primaryKey, cb, lock, preflighted, attributes);
        int size = rounds.size(ungrouped != null && (byGroup.size() > 1 || !switches.keyGroups())
                ? ungrouped : lockOrdered.get(0));
        boolean grouped = groups != null && grouped(groups, byGroup, distinct.size(), size) && switches.keyGroups();
        List<KeyRun> runs = groups == null || grouped ? lockOrdered : List.of(ungrouped);
        if (groups != null) {
            LOG.log(DEBUG, () -> "byKeys " + q + ": " + distinct.size() + " distinct key(s) in " + byGroup.size()
                    + " group(s), " + (grouped ? "grouped," : switches.keyGroups()
                            ? "ungrouped by groupWhen," : "ungrouped by reference,") + " in "
                    + runs.stream().mapToInt(run -> chunks(run.keys().size(), size)).sum() + " round(s)");
        }
        for (KeyRun run : runs) {
            rounds.read(run);
        }
        // The re-read locks after higher keys are held: the one exception to the lock order (D-210).
        if (grouped && groups.verifiesMissing()) {
            List<Object> missing = distinct.stream().filter(value -> !rounds.found.containsKey(value)).toList();
            if (!missing.isEmpty()) {
                LOG.log(DEBUG, () -> "byKeys " + q + ": " + missing.size() + " re-read key(s) that found no row in "
                        + "their group, in " + chunks(missing.size(), size) + " round(s)");
                rounds.read(new KeyRun(missing, groups.catchAll().orElseThrow())); // verifyMissing gives one
                missing.stream().filter(rounds.found::containsKey).findFirst().ifPresent(value ->
                        warnOfRowOutsideGroup(q, q.definitionKey(), groups, callers.get(value)));
            }
        }
        Map<Object, ReadRow<M>> found = rounds.found;
        // Every chunk is read and checked; only now are rows mapped, in key order, and the fetch plan run once.
        List<Object> foundValues = new ArrayList<>(found.size());
        List<Loaded<M>> rows = new ArrayList<>(found.size());
        for (Object value : distinct) {
            ReadRow<M> row = found.get(value);
            if (row != null) {
                foundValues.add(value);
                rows.add(new Loaded<>(row.built().map(row.row()), row.row()));
            }
        }
        List<M> models = models(q, rows);
        Map<Object, M> byValue = new HashMap<>();
        for (int i = 0; i < foundValues.size(); i++) {
            byValue.put(foundValues.get(i), models.get(i));
        }
        Map<K, M> result = new LinkedHashMap<>();
        converted.forEach((key, value) -> {
            M model = byValue.get(value);
            if (model != null) {
                result.put(key, model);
            }
        });
        return Collections.unmodifiableMap(result);
    }

    /**
     * One chunk of {@code byKeys}: the query built again with {@code values}, a key group's, bound, filtered to
     * {@code chunkKeys}, ordered for a lock (R-EXE-14, R-EXE-18).
     */
    private <M> BuiltQuery<M> byKeysChunk(ModelQuery<E, ?, M> q, PrimaryKey<M, ?> primaryKey, CriteriaBuilder cb,
            Optional<LockSupport> lock, List<Object> chunkKeys, Map<QueryParam<?>, Object> values) {
        BuiltQuery<M> built = checkedJoins(q.buildQuery(cb, Phase.MODEL, renderOptions, values));
        if (lock.isPresent()) {
            // The customizer runs again for each chunk and may join only then (R-EXE-14).
            refuseJoin(q, built, lock, "byKeys(query, keys)");
        }
        Predicate byKey = primaryKey.in(chunkKeys, built.joins(), cb, false);
        Predicate own = built.query().getRestriction();
        built.query().where(own == null ? byKey : cb.and(own, byKey));
        // A locked chunk is ordered by primary key, so concurrent callers lock in the same order; without a lock
        // chunks cannot be ordered across statements (R-EXE-13, R-EXE-14).
        built.query().orderBy(lock.isPresent() ? primaryKeyOrders(primaryKey, built, cb) : List.<Order>of());
        selectKeyJoinGuards(q, built);
        return built;
    }

    /**
     * One {@code byKeys} call's rounds over its distinct key values, and the rows they read by value. Every round is
     * read and checked before any row is mapped (R-EXE-13, R-EXE-18).
     */
    private final class KeyedRounds<M> {

        private final ModelQuery<E, ?, M> q;
        private final PrimaryKey<M, ?> primaryKey;
        private final CriteriaBuilder cb;
        private final Optional<LockSupport> lock;
        private final Map<Object, Object> attributes;
        private final int keyColumns;
        /** The rows read, by key value. */
        final Map<Object, ReadRow<M>> found = new HashMap<>();
        private int size;
        /** Whether the next statement built is preflighted: the first after a sizing round that didn't fit. */
        private boolean preflightNext;
        /** The run whose first round {@link #size} built, its statement and its probe, until that round reads. */
        private KeyRun probed;
        private BuiltQuery<M> probeBuilt;
        private TypedQuery<Tuple> probe;

        KeyedRounds(ModelQuery<E, ?, M> q, PrimaryKey<M, ?> primaryKey, CriteriaBuilder cb,
                Optional<LockSupport> lock, boolean preflighted, Map<Object, Object> attributes) {
            this.q = q;
            this.primaryKey = primaryKey;
            this.cb = cb;
            this.lock = lock;
            this.preflightNext = preflighted;
            this.attributes = attributes;
            this.keyColumns = primaryKey.columns().size();
        }

        private List<Object> attributeKeys(List<Object> stored) {
            return stored.stream().map(attributes::get).toList();
        }

        /**
         * The most keys a round takes, from {@code first}'s first round, built with the most keys any statement
         * could, so no statement is compiled only to be counted (R-EXE-13, R-PAG-07, D-32); that round is kept to
         * read when it fits, and built again smaller when it doesn't. The first build is preflighted, before any
         * statement; the others differ only in how many keys their IN holds and the values they bind.
         */
        int size(KeyRun first) {
            List<Object> roundKeys = first.keys().subList(0, Math.min(first.keys().size(),
                    keyLimits.clamp(0, keyColumns, OptionalInt.empty())));
            BuiltQuery<M> built = byKeysChunk(q, primaryKey, cb, lock, attributeKeys(roundKeys),
                    first.values());
            if (preflightNext) {
                preflight(q, "byKeys(query, keys)", StatementShape.CONTENT, built);
            }
            TypedQuery<Tuple> query = em.createQuery(built.query());
            bindValues(query, built.joins(), built.query().getParameters());
            int ownBinds = Math.max(0, query.getParameters().size() + built.joins().repeatedExpressionBinds()
                    - roundKeys.size() * keyColumns);
            size = keyLimits.clamp(ownBinds, keyColumns, OptionalInt.empty());
            if (roundKeys.size() <= size) {
                probed = first;
                probeBuilt = built;
                probe = query;
                preflightNext = false;
            }
            return size;
        }

        /** Reads {@code run}'s keys in rounds of {@link #size} keys, each with the run's values bound. */
        void read(KeyRun run) {
            for (int from = 0; from < run.keys().size(); from += size) {
                List<Object> roundKeys = run.keys().subList(from, Math.min(run.keys().size(), from + size));
                BuiltQuery<M> built;
                TypedQuery<Tuple> statement;
                if (run == probed && from == 0) {
                    built = probeBuilt;
                    statement = checked(q, probe, null, null, built.joins());
                    probed = null;
                } else {
                    built = byKeysChunk(q, primaryKey, cb, lock, attributeKeys(roundKeys), run.values());
                    if (preflightNext) {
                        // The first round that runs, built smaller than the sizing round, is preflighted too.
                        preflight(q, "byKeys(query, keys)", StatementShape.CONTENT, built);
                        preflightNext = false;
                    }
                    statement = create(q, built);
                }
                applyLock(lock, q, statement);
                read(built, statement);
            }
        }

        private void read(BuiltQuery<M> built, TypedQuery<Tuple> statement) {
            RowSelection selection = mappingSelection(q, built);
            for (Tuple tuple : rows(q, built, statement)) {
                Row row = selection.row(tuple);
                Object rowKey = primaryKey.storedKey(Keys.keyOf(q, primaryKey, row), built.joins());
                if (!attributes.containsKey(rowKey)) {
                    throw new ModelQueryExecutionException(MqCode.MQ2005, q + ": byKeys(query, keys) read a row whose "
                            + "key " + rowKey + " equals none of the requested keys, as a case-insensitive or padding "
                            + "collation, or a BigDecimal scale, can match; compare the key as the database does");
                }
                if (found.putIfAbsent(rowKey, new ReadRow<>(built, row)) != null) {
                    if (filterOnlyToManyJoin(built).isEmpty()) {
                        throw duplicateKey(q, rowKey);
                    }
                    throw new ModelQueryExecutionException(MqCode.MQ2003, q + ": byKeys(query, keys) found more than "
                            + "one row for key " + rowKey + filterOnlyToManyJoin(built).map(join -> "; if the to-many "
                                    + "join " + joinName(join) + ", which no selected column reads, repeats the row "
                                    + "once per matching child, filter with Filters.exists(...) instead").orElse(""));
                }
            }
        }
    }

    /**
     * The model of {@code built}'s one row, or empty. It reads at a limit of 2 and checks a second row before mapping,
     * so neither {@code afterMap} nor the fetch plan sees it (R-EXE-12, R-PAG-26, D-160).
     */
    private <M> Optional<M> atMostOne(ModelQuery<E, ?, M> q, BuiltQuery<M> built, String call,
            PrimaryKey<M, ?> uniqueKey) {
        var validation = keyCheck(q, built, q.isGrouped(), OptionalInt.empty(), 2);
        if (uniqueKey == null) {
            preflightRead(q, call, built, validation);
        }
        Optional<LockSupport> lock = lockChecks(q, built, call);
        TypedQuery<Tuple> query = limited(q, built, Limit.of(2), validation);
        applyLock(lock, q, query);
        List<Tuple> tuples = rows(q, built, query, validation);
        if (tuples.size() > 1) {
            if (uniqueKey != null && filterOnlyToManyJoin(built).isEmpty()) {
                throw duplicateKey(q, Keys.keyOf(q, uniqueKey, built.selection().row(tuples.get(0))));
            }
            throw new ModelQueryExecutionException(MqCode.MQ2003, q + ": " + call + " found more than one row"
                    + filterOnlyToManyJoin(built).map(join -> "; if the to-many join " + joinName(join) + ", which no "
                            + "selected column reads, repeats the row once per matching child, filter with "
                            + "Filters.exists(...) instead").orElse(""));
        }
        return modelOf(q, built, tuples);
    }

    /**
     * The model of the first of {@code tuples}, with {@code q}'s fetch plan run on it, or empty for none. The rows
     * come from {@link #rows(Object, BuiltQuery, TypedQuery)}, whose check site has read the source's checks before
     * returning them (R-SRC-08, AC-SRC-25).
     */
    private <M> Optional<M> modelOf(ModelQuery<E, ?, M> q, BuiltQuery<M> built, List<Tuple> tuples) {
        if (tuples.isEmpty()) {
            return Optional.empty();
        }
        Row row = mappingSelection(q, built).row(tuples.get(0));
        return Optional.of(models(q, List.of(loaded(built, row, filterOnlyToManyJoin(built).isPresent()))).get(0));
    }

    /**
     * The R-EXE-14 refusals for a locking read of {@code q}, before any statement and in order: a source's CTE, read
     * or joined, which a locking clause cannot follow ({@code MQ1903}, R-SRC-11, R-SRC-22), a join in {@code built}
     * ({@code MQ2211}), a provider that cannot render the lock or a root on several tables ({@code MQ4010}), and no
     * active transaction ({@code MQ2102}). Returns the support to apply on the statement, or empty when {@code q}
     * takes no lock; {@code built} is the statement's criteria, built by the caller and never executed here.
     */
    private <M> Optional<LockSupport> lockChecks(ModelQuery<E, ?, M> q, BuiltQuery<M> built, String read) {
        Optional<RowLock> lock = q.lock();
        if (lock.isEmpty()) {
            return Optional.empty();
        }
        RowLock rowLock = lock.get();
        if (q.source().isPresent() || q.joinsSource()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1903,
                    q + ": " + read + " cannot lock a query that " + (q.source().isPresent() ? "reads" : "joins")
                    + " a source: its rows come from a common table expression, which a locking clause cannot "
                    + "follow; drop withLock(...) (R-SRC-11, R-SRC-22)");
        }
        Optional<LockSupport> rendered = vendor.providerSupport().flatMap(ProviderSupport::locks);
        refuseJoin(q, built, rendered, read);
        if (rendered.isEmpty()) {
            throw cannotLock(q, read, rowLock, lockSupportAbsence());
        }
        LockSupport support = rendered.get();
        if (!support.rendered(em.getEntityManagerFactory(), rowLock)) {
            throw cannotLock(q, read, rowLock,
                    "provider " + support.getClass().getSimpleName() + " would not render it");
        }
        if (severalTables()) {
            throw cannotLock(q, read, rowLock, "root entity " + rootEntity.getSimpleName()
                    + " is mapped to more than one table and only the root table would be locked");
        }
        if (!em.isJoinedToTransaction()) {
            throw new ModelQueryExecutionException(MqCode.MQ2102, q + ": " + read + " locks " + rowLock
                    + " and needs an active transaction, and the EntityManager is not joined to one");
        }
        return Optional.of(support);
    }

    /** The {@code MQ4010} refusal of {@code read} locking {@code rowLock}, for the reason {@code because}. */
    private ModelQueryExecutionException cannotLock(ModelQuery<?, ?, ?> q, String read, RowLock rowLock,
            String because) {
        return new ModelQueryExecutionException(MqCode.MQ4010, q + ": " + read + " cannot lock " + rowLock + " on "
                + vendor.detectedVendor() + ", because " + because);
    }

    /**
     * Applies {@code q}'s lock to {@code statement} through {@code support}, which is empty when {@code q} takes none.
     */
    private static void applyLock(Optional<LockSupport> support, ModelQuery<?, ?, ?> q, TypedQuery<?> statement) {
        support.ifPresent(locks -> locks.apply(statement, q.lock().get()));
    }

    /** {@code MQ2211} when the locked read of {@code q} has a join in {@code built} (R-EXE-14). */
    private <M> void refuseJoin(ModelQuery<E, ?, M> q, BuiltQuery<M> built, Optional<LockSupport> support,
            String read) {
        if (hasJoin(built, support)) {
            throw new ModelQueryExecutionException(MqCode.MQ2211, q + ": " + read + " cannot lock a query whose "
                    + "statement has a join, which a locking clause would follow on or lock every table of; filter "
                    + "with Filters.exists(...) instead of a join");
        }
    }

    /**
     * Refuses a lock on a read that takes none ({@code MQ2211}, R-EXE-14): paging, which would lock the rows it skips
     * or read them out of order, {@code count}, which returns no row, and {@code stream} and export, which hold a
     * cursor across user code.
     */
    private static void refuseLock(ModelQuery<?, ?, ?> q, String call) {
        if (q.lock().isPresent()) {
            throw new ModelQueryExecutionException(MqCode.MQ2211, q + ": " + call + " cannot run a locked query; "
                    + "only list, first, one and byKeys take a lock (R-EXE-14)");
        }
    }

    /**
     * Whether {@code built}'s statement reads more than its root's table, through a join or a second root a customizer
     * added, which a locked read refuses (R-EXE-14, D-127). Fetches and, where the provider lists them apart, entity
     * joins count too.
     */
    private static boolean hasJoin(BuiltQuery<?> built, Optional<LockSupport> support) {
        Set<Root<?>> roots = built.query().getRoots();
        return roots.size() > 1
                || roots.stream().anyMatch(root -> !root.getJoins().isEmpty() || !root.getFetches().isEmpty())
                || support.map(locks -> locks.hasUnreportedJoins(built.query())).orElse(false);
    }

    /** Whether {@code rootEntity} is mapped to more than one table, where only the root table would be locked. */
    private boolean severalTables() {
        Set<String> tables = vendor.providerSupport()
                .map(support -> support.tablesOf(em.getEntityManagerFactory(), rootEntity)).orElse(Set.of());
        return tables.size() > 1;
    }

    /** Why {@code MQ4010} names for a factory whose provider offers no {@link LockSupport}. */
    private String lockSupportAbsence() {
        return vendor.providerSupport()
                .map(support -> "provider " + support.getClass().getName() + " has no LockSupport "
                        + "(ProviderSupport#locks())")
                .orElse("no ProviderSupport serves this factory; add a ProviderSupport for its provider "
                        + "(model-query-hibernate for Hibernate)");
    }

    /**
     * {@code keys} in their natural order when they are all mutually comparable, so concurrent locked callers lock
     * their chunks in one order, and empty otherwise: chunks keep the order given. The result keeps the caller's
     * order regardless (R-EXE-13).
     */
    private static Optional<List<Object>> sortedForLocking(Collection<Object> keys) {
        List<Object> sorted = new ArrayList<>(keys);
        try {
            sorted.sort(null);
        } catch (ClassCastException | NullPointerException e) {
            return Optional.empty();
        }
        return Optional.of(List.copyOf(sorted));
    }

    /**
     * {@code sorted}, a locked call's keys in their natural order, in runs of keys contiguous in that order that
     * share a group of {@code byGroup}, each with its group's values: a new run starts whenever the group changes, so
     * every run's keys lie above the previous run's (R-EXE-14, R-EXE-18, D-210).
     */
    private static List<KeyRun> lockOrderRuns(List<KeyRun> byGroup, List<Object> sorted) {
        if (byGroup.size() == 1) {
            return byGroup;
        }
        Map<Object, KeyRun> groupOf = new HashMap<>();
        byGroup.forEach(run -> run.keys().forEach(key -> groupOf.put(key, run)));
        List<KeyRun> runs = new ArrayList<>();
        int from = 0;
        for (int i = 1; i <= sorted.size(); i++) {
            if (i == sorted.size() || groupOf.get(sorted.get(i)) != groupOf.get(sorted.get(from))) {
                runs.add(new KeyRun(sorted.subList(from, i), groupOf.get(sorted.get(from)).values()));
                from = i;
            }
        }
        return runs;
    }

    /** {@code primaryKey}'s columns ascending, the order a locked {@code byKeys} chunk locks its rows in. */
    private static <M> List<Order> primaryKeyOrders(PrimaryKey<M, ?> primaryKey, BuiltQuery<M> built,
            CriteriaBuilder cb) {
        List<Order> orders = new ArrayList<>();
        for (ColumnField<M, ?, ?> column : primaryKey.columns()) {
            orders.addAll(column.asc().toOrders(built.joins(), cb, false));
        }
        return orders;
    }

    /**
     * A to-many join of {@code built} that no selected column is read through, the one that repeats a root row once
     * per matching child when only a filter reads it (R-EXE-04, R-EXE-12); empty when there is none. A filter-only
     * join the engine makes renders as a semi-join and leaves none (R-EXE-16), so this finds a customizer's join, or
     * one a statement keeps for an order term, a group key or a shape R-EXE-16 excludes.
     */
    private static Optional<Join<?, ?>> filterOnlyToManyJoin(BuiltQuery<?> built) {
        Set<Join<?, ?>> selectedThrough = Collections.newSetFromMap(new IdentityHashMap<>());
        selectedThrough.addAll(selectedToManyJoins(built));
        return toManyJoinOutside(built.query().getRoots().iterator().next(), selectedThrough);
    }

    private static Optional<Join<?, ?>> toManyJoinOutside(From<?, ?> from, Set<Join<?, ?>> selectedThrough) {
        for (Join<?, ?> join : from.getJoins()) {
            if (join.getAttribute() instanceof PluralAttribute<?, ?, ?> && !selectedThrough.contains(join)) {
                return Optional.of(join);
            }
            Optional<Join<?, ?>> nested = toManyJoinOutside(join, selectedThrough);
            if (nested.isPresent()) {
                return nested;
            }
        }
        return Optional.empty();
    }

    @Override
    public <M, R> R stream(ModelQuery<E, ?, M> q, Limit limit, Function<Stream<M>, R> body) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return streamInCall(q, limit, body, scope);
        }
    }

    private <M, R> R streamInCall(ModelQuery<E, ?, M> q, Limit limit, Function<Stream<M>, R> body,
            HandOffObserver.Scope scope) {
        Objects.requireNonNull(q, "q");
        Objects.requireNonNull(limit, "limit");
        Objects.requireNonNull(body, "body");
        refuseKeyGroups(q, "stream(...)");
        refuseLock(q, "stream(...)");
        if (q.fetch().filter(plan -> !plan.isSelectionOnly()).isPresent()) {
            // A plan runs once per page, and a stream has none (R-FCH-09, D-96).
            throw new ModelQueryExecutionException(MqCode.MQ2605, q + ": stream(...) cannot run the fetch plan, whose "
                    + "children, join plans and enrichers run once per page, and a stream has no page; use "
                    + "export(...), which runs the plan on each page");
        }
        checkFirstRun(q);
        LOG.log(DEBUG, () -> "stream " + q + ": " + limit);
        if (zeroLimit(limit) && !preflights(q)) {
            try (Stream<M> none = Stream.empty()) {
                return body.apply(none);
            }
        }
        BuiltQuery<M> built = checkedJoins(q.buildQuery(em.getCriteriaBuilder(), Phase.MODEL, renderOptions));
        var validation = limitedKeyCheck(q, built, limit);
        preflightRead(q, "stream", built, validation);
        if (zeroLimit(limit)) {
            try (Stream<M> none = Stream.empty()) {
                return body.apply(none); // no statement runs for a zero limit (R-EXE-06)
            }
        }
        TypedQuery<Tuple> query = limited(q, built, limit, validation);
        // Precondition first, so a refusal runs no statement. The profile decides the size from the configured one,
        // and the provider's support opens the stream with it (R-EXE-08, R-QRY-15, R-VND-12).
        vendor.profile().checkStreamingPreconditions(em);
        if (vendor.providerSupport().isEmpty()) {
            warnOfUnsetFetchSize();
        }
        int fetchSize = vendor.profile().streamingFetchSize(streamFetchSize);
        // Rows are mapped one at a time as body pulls them; closing the mapped stream closes the result stream under
        // it, whether body returns, stops early or throws (R-EXE-07, R-EXE-09). The check site reads a recursive
        // source's checks from the first row before that row is handed on (R-SRC-08, AC-SRC-25). Each model is
        // handed off as it is mapped, before body sees it (R-INS-18).
        BuiltQuery<M> mapping = built;
        RowSelection selection = mappingSelection(q, built);
        Function<Tuple, M> map = directMapping() ? built::map : tuple -> {
            try (HandOffObserver.Scope entered = scope.enter()) {
                Row row = selection.row(tuple);
                M model = mapping.map(row);
                handOff(q, null, Collections.singletonList(model), List.of(new Loaded<>(model, row)));
                return model;
            }
        };
        try (Stream<Tuple> tuples = resultStream(q, built, query, fetchSize, validation);
                Stream<M> models = tuples.map(map)) {
            return body.apply(models);
        }
    }

    /**
     * {@code built}'s rows, streamed by the factory's provider support, or portably when none, its
     * source's checks read from the first row before that row is handed on (R-SRC-08, AC-SRC-25). A statement its
     * timeout cancels, as the stream opens or while a row is read, is a {@link QueryTimeoutException} (R-EXE-11).
     */
    private <M> Stream<Tuple> resultStream(Object label, BuiltQuery<M> built, TypedQuery<Tuple> query,
            int fetchSize, CheckedKeyStatement validation) {
        auditTrustedKeys(built, null);
        Optional<ProviderSupport> support = vendor.providerSupport();
        Consumer<Tuple> each = validation == null && built.hasKeyJoinChecks()
                ? tuple -> built.checkKeyJoinRow(label, tuple) : null;
        Consumer<List<Tuple>> checkFirst = built.recursionChecks().isEmpty() && validation == null ? null : first -> {
            if (validation != null && !hasCheckedPayload(label, validation, first)) {
                first.clear();
            }
            SourceChecks.checkRecursion(label, built, first);
        };
        Stream<Tuple> provider;
        try {
            provider = support.isPresent()
                    ? support.get().resultStream(query, fetchSize) : query.getResultStream();
        } catch (PersistenceException e) {
            throw timeoutCancellation(e);
        }
        return checkedStream(queryTimeout.isPresent() ? TimedRows.over(provider) : provider, each, checkFirst);
    }

    /**
     * A provider's rows, read under a query timeout: only the provider's own read is translated, so an exception the
     * caller's code throws on a row it was handed, or from another statement it runs, reaches the caller as thrown.
     */
    private static final class TimedRows implements Spliterator<Tuple> {
        private final Spliterator<Tuple> rows;
        private final Consumer<Tuple> hold = row -> this.next = row;
        private Tuple next;

        private TimedRows(Spliterator<Tuple> rows) {
            this.rows = rows;
        }

        /** {@code provider}'s rows; closing the stream closes {@code provider}, which a failure here closes too. */
        static Stream<Tuple> over(Stream<Tuple> provider) {
            try {
                return StreamSupport.stream(new TimedRows(provider.spliterator()), false).onClose(provider::close);
            } catch (RuntimeException | Error failure) {
                try (provider) {
                    throw failure;
                }
            }
        }

        @Override
        public boolean tryAdvance(Consumer<? super Tuple> action) {
            boolean read;
            try {
                read = rows.tryAdvance(hold);
            } catch (PersistenceException e) {
                throw timeoutCancellation(e, true);
            }
            if (read) {
                Tuple row = next;
                next = null;
                action.accept(row);
            }
            return read;
        }

        /** Never splits: a result set is read in order by one thread. */
        @Override
        public Spliterator<Tuple> trySplit() {
            return null;
        }

        @Override
        public long estimateSize() {
            return rows.estimateSize();
        }

        @Override
        public int characteristics() {
            return rows.characteristics() & ~SORTED;
        }
    }

    /** The caller takes ownership only once all checks and close handlers have been installed (R-SRC-08). */
    static Stream<Tuple> checkedStream(Stream<Tuple> provider, Consumer<Tuple> each, Consumer<List<Tuple>> checkFirst) {
        try {
            // A filter prevents count() on a sized stream from skipping validation of consumed rows.
            Stream<Tuple> tuples = each == null ? provider : provider.filter(tuple -> {
                each.accept(tuple);
                return true;
            });
            if (checkFirst == null) {
                return tuples;
            }
            // Check the first row before any terminal operation can skip it, then put the payload back in front.
            Spliterator<Tuple> rest = tuples.spliterator();
            List<Tuple> first = new ArrayList<>(1);
            rest.tryAdvance(first::add);
            checkFirst.accept(first);
            return Stream.concat(first.stream(), StreamSupport.stream(rest, false)).onClose(provider::close);
        } catch (RuntimeException | Error failure) {
            try (provider) {
                throw failure;
            }
        }
    }

    /** Warns once per factory that, with no provider support to set the fetch size, the driver may buffer. */
    private void warnOfUnsetFetchSize() {
        EntityManagerFactory emf = em.getEntityManagerFactory();
        if (FETCH_SIZE_UNSET.add(emf)) {
            LOG.log(System.Logger.Level.WARNING, "stream sets no fetch size on {0}, because no ProviderSupport serves "
                    + "its persistence provider, so the JDBC driver may read the whole result into memory; add a "
                    + "ProviderSupport for its provider (model-query-hibernate for Hibernate), or use keyset export "
                    + "(R-VND-12, D-108)", emf);
        }
    }

    private static boolean zeroLimit(Limit limit) {
        return limit.maxRows().isPresent() && limit.maxRows().getAsInt() == 0;
    }

    /**
     * A statement of {@code query} for {@code label}, the model or entity a refusal names, within the bind limit and
     * with the configured timeout applied through the profile (R-FLT-09, R-EXE-11).
     */
    private <T> TypedQuery<T> create(Object label, CriteriaQuery<T> query) {
        return create(label, em, query, null, null, null);
    }

    /** A statement of {@code built} on {@code em}, counting the binds its repeated expression nodes add back. */
    private <M> TypedQuery<Tuple> create(Object label, BuiltQuery<M> built) {
        return create(label, em, built.query(), null, null, built.joins());
    }

    @Incubating
    private void auditTrustedKeys(BuiltQuery<?> built, ModelQuery<?, ?, ?> fetchQuery) {
        if (trustedFetchAudits != null && !TrustedKeyScans.answeredOffline()) {
            built.trustedKeys().forEach(this::auditTrustedKey);
            fetchAudits(fetchQuery).forEach(this::auditTrustedKey);
        }
    }

    @Incubating
    private void auditTrustedKey(TrustedKey key) {
        var factory = em.getEntityManagerFactory();
        TrustedKeys.audit(factory, key, scanned -> {
            // The result outlives this transaction, so resource-local audits use their own persistence context.
            var scanning = factory.createEntityManager();
            try {
                var audit = scanned.audit(scanning.getCriteriaBuilder());
                var query = create(scanned, scanning, audit.query(), null, null, audit.joins()).setMaxResults(1);
                return rows(scanned, query).stream().findFirst().map(row -> Arrays.toString(row.toArray()));
            } finally {
                scanning.close();
            }
        });
    }

    private CheckedKeyStatement keyCheck(Object label, BuiltQuery<?> built, boolean perStatement, OptionalInt offset,
            int maxRows) {
        return perStatement && built.hasKeyJoinChecks() ? checkedKeyStatement(label, built, offset, maxRows) : null;
    }

    /** Builds the one-row check and payload as one statement, with bounds applied inside the payload (R-SRC-27). */
    private CheckedKeyStatement checkedKeyStatement(Object label, BuiltQuery<?> built, OptionalInt offset,
            int maxRows) {
        var renderer = renderOptions.entityJoinRenderer().orElseThrow(() -> new ModelQueryConfigurationException(
                MqCode.MQ4014, label + ": the provider has no statement key check renderer"));
        if (!vendor.profile().statementKeyChecks()) {
            throw new ModelQueryConfigurationException(MqCode.MQ4015,
                    label + ": the vendor cannot join a statement key check to its payload");
        }
        CriteriaQuery<Tuple> source = em.getCriteriaBuilder().createTupleQuery();
        var checks = built.statementKeyChecks(source);
        var flags = new ArrayList<Selection<?>>(checks.size());
        for (int index = 0; index < checks.size(); index++) {
            flags.add(checks.get(index).flag().alias("mq_key_flag_" + index));
        }
        source.multiselect(flags);
        CriteriaQuery<Tuple> query = renderer.checkedKeyStatement(built.query(), source, offset, maxRows)
                .orElseThrow(() -> new ModelQueryConfigurationException(MqCode.MQ4014,
                        label + ": the provider cannot join a statement key check to this payload"));
        int padding = renderer.keyGuardPaddingBinds(query)
                .orElseThrow(() -> new ModelQueryConfigurationException(MqCode.MQ4014,
                        label + ": the provider cannot bound bind padding for this statement key check"));
        Selection<?> selection = built.query().getSelection();
        int marker = selection.isCompoundSelection() ? selection.getCompoundSelectionItems().size() : 1;
        int repeatedBinds = checks.stream().mapToInt(check -> check.joins().repeatedExpressionBinds()).sum()
                + padding + built.joins().repeatedExpressionBinds();
        return new CheckedKeyStatement(query, checks, marker, repeatedBinds);
    }

    private record CheckedKeyStatement(CriteriaQuery<Tuple> query, List<BuiltQuery.KeyCheck> checks, int marker,
            int repeatedBinds) {

        boolean hasPayload(Object label, Tuple first) {
            for (int index = 0; index < checks.size(); index++) {
                checks.get(index).check(label, (Number) first.get(marker + index + 1));
            }
            return first.get(marker) != null;
        }
    }

    private TypedQuery<Tuple> create(Object label, BuiltQuery<?> built, CheckedKeyStatement validation) {
        return checked(label, bindKeyStatement(built, validation), null, null, validation.repeatedBinds());
    }

    private int keyCheckBinds(CheckedKeyStatement validation) {
        return em.createQuery(validation.query()).getParameters().size() + validation.repeatedBinds();
    }

    private TypedQuery<Tuple> bindKeyStatement(BuiltQuery<?> built, CheckedKeyStatement validation) {
        TypedQuery<Tuple> typed = em.createQuery(validation.query());
        Set<ParameterExpression<?>> kept = validation.query().getParameters();
        bindValues(typed, built.joins(), kept);
        validation.checks().forEach(check -> bindValues(typed, check.joins(), kept));
        return typed;
    }

    /** A statement of {@code query} on {@code on}, a chunk's own {@code EntityManager} or the caller's. */
    private <T> TypedQuery<T> create(Object label, EntityManager on, CriteriaQuery<T> query) {
        return create(label, on, query, null, null, null);
    }

    /**
     * As above, for a keyset statement, {@code cursor} being the one it was built after or {@code null} for the first
     * page or round, and {@code keyset} {@code null} for a statement without one (a run of distinct keys). It is
     * refused up front when its own binds plus the worst cursor {@code keyset} can add pass the limit, on every page,
     * so a run never fails after rows reached a sink or a round committed (D-82). {@code joins} adds back the binds a
     * repeated expression node contributes beyond the one JPA reports (R-COL-19), or {@code null} when unknown.
     */
    private <T> TypedQuery<T> create(Object label, EntityManager on, CriteriaQuery<T> query, Keyset<?> keyset,
            Object[] cursor, JoinContext joins) {
        TypedQuery<T> typed = on.createQuery(query);
        bindValues(typed, joins, query.getParameters());
        return checked(label, typed, keyset, cursor, joins);
    }

    /**
     * {@code typed}, already compiled and bound, once it is within the bind limit, with the timeout applied: the checks
     * of {@link #create(Object, EntityManager, CriteriaQuery, Keyset, Object[], JoinContext)} on a statement compiled
     * before them.
     */
    private <T> TypedQuery<T> checked(Object label, TypedQuery<T> typed, Keyset<?> keyset, Object[] cursor,
            JoinContext joins) {
        return checked(label, typed, keyset, cursor, joins == null ? 0 : joins.repeatedExpressionBinds());
    }

    private <T> TypedQuery<T> checked(Object label, TypedQuery<T> typed, Keyset<?> keyset, Object[] cursor,
            int repeatedBinds) {
        int binds = typed.getParameters().size() + repeatedBinds;
        int cursorBinds = keyset == null || cursor == null ? 0 : keyset.cursorBinds(cursor);
        if (keyset != null) {
            withinCursorBindLimit(label, binds - cursorBinds, keyset);
        }
        withinBindLimit(label, binds, cursorBinds);
        queryTimeout.ifPresent(timeout -> vendor.profile().applyTimeout(typed, timeout));
        LOG.log(TRACE, () -> label + ": statement binds " + binds + " of " + renderOptions.maxBindParameters()
                + (cursorBinds > 0 ? ", " + cursorBinds + " of them the keyset cursor's" : ""));
        return typed;
    }

    /**
     * Sets on {@code query} the {@code Expr.value} parameters {@code joins} recorded and {@code kept} holds, so the
     * statement binds the values the build rendered as parameters (R-COL-26). {@code kept} is the parameters of the
     * final statement: a count clears the order and replaces the select, a {@code one(...)} clears the order, an
     * {@code or} that holds for every row leaves its branches out, each after the build rendered them, and a provider
     * refuses a parameter its statement no longer holds. A {@code null} {@code joins} renders none.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void bindValues(Query query, JoinContext joins, Set<?> kept) {
        if (joins != null) {
            joins.statementParameters().forEach((parameter, value) -> {
                if (kept.contains(parameter)) {
                    query.setParameter((Parameter) parameter, value);
                }
            });
        }
    }

    /**
     * As {@link #bindValues}, for an update or delete, whose criteria statement lists no parameters and whose
     * {@code Query} lists wrappers of its own: each recorded one is asked of {@code statement}, which refuses one it
     * does not hold with {@code IllegalArgumentException} (JPA {@code getParameterValue}).
     */
    private static void bindHeldValues(Query statement, JoinContext joins) {
        bindValues(statement, joins, joins.statementParameters().keySet().stream()
                .filter(parameter -> holds(statement, parameter))
                .collect(Collectors.toSet()));
    }

    private static boolean holds(Query statement, ParameterExpression<?> parameter) {
        try {
            statement.getParameterValue(parameter);
            return true;
        } catch (IllegalStateException unbound) {
            return true;
        } catch (IllegalArgumentException absent) {
            return false;
        }
    }

    /** {@code load}'s query on {@code on}, its {@code Expr.value} parameters bound (R-COL-26). */
    private static <E> TypedQuery<E> loadStatement(EntityManager on, EntityLoad<E> load) {
        TypedQuery<E> query = on.createQuery(load.query());
        bindValues(query, load.joins(), load.query().getParameters());
        return query;
    }

    /** {@code rendered}'s update with {@code added} assigned, its {@code Expr.value} parameters bound (R-COL-26). */
    private static <E> Query updateStatement(EntityManager on, ModelUpdate.Rendered<E> rendered,
            List<WriteAssignments.Written> added) {
        Map<ParameterExpression<?>, Object> assigned = new LinkedHashMap<>();
        Query statement = on.createQuery(assigning(rendered.update(), added, rendered.joins(),
                on.getCriteriaBuilder(), assigned));
        bindHeldValues(statement, rendered.joins());
        assigned.forEach((parameter, value) -> bind(statement, parameter, value));
        return statement;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void bind(Query query, ParameterExpression<?> parameter, Object value) {
        query.setParameter((Parameter) parameter, value);
    }

    /** {@code rendered}'s delete statement, its {@code Expr.value} parameters bound (R-COL-26). */
    private static Query deleteStatement(EntityManager on, ModelDelete.Rendered<?> rendered) {
        Query statement = on.createQuery(rendered.delete());
        bindHeldValues(statement, rendered.joins());
        return statement;
    }

    /** {@code tree}'s key-select statement, its {@code Expr.value} parameters bound (R-COL-26). */
    private static Query keySelectStatement(EntityManager on, BuiltQuery<?> tree) {
        Query statement = on.createQuery(tree.query());
        bindValues(statement, tree.joins(), tree.query().getParameters());
        return statement;
    }

    /**
     * {@code query}'s entities, with their count and time in the trace log (D-95). It takes only an entity query, so
     * a {@code Tuple} read has no unchecked overload to call (P-2, AC-SRC-25).
     */
    private List<E> rows(Object label, TypedQuery<E> query) {
        long start = System.nanoTime();
        List<E> rows;
        try {
            rows = query.getResultList();
        } catch (PersistenceException e) {
            throw timeoutCancellation(e);
        }
        traceTimed(label, rows.size() + (rows.size() == 1 ? " row" : " rows"), start);
        return rows;
    }

    /**
     * {@code built}'s rows, with their count and time in the trace log (D-95), its source's checks read from the
     * first row before any row is returned (R-SRC-08, AC-SRC-25). Every {@code Tuple} list read goes through here.
     */
    private <M> List<Tuple> rows(Object label, BuiltQuery<M> built, TypedQuery<Tuple> query) {
        return rows(label, built, query, null);
    }

    private <M> List<Tuple> rows(Object label, BuiltQuery<M> built, TypedQuery<Tuple> query,
            CheckedKeyStatement validation) {
        ModelQuery<?, ?, ?> fetchQuery = null;
        if (label instanceof ModelQuery<?, ?, ?> queryModel) {
            fetchQuery = queryModel;
        } else if (label instanceof ChildLoad<?, ?> load) {
            fetchQuery = load.query();
        }
        return rows(label, built, query, validation, fetchQuery);
    }

    @Incubating
    private <M> List<Tuple> rows(Object label, BuiltQuery<M> built, TypedQuery<Tuple> query,
            CheckedKeyStatement validation, ModelQuery<?, ?, ?> fetchQuery) {
        auditTrustedKeys(built, fetchQuery);
        long start = System.nanoTime();
        List<Tuple> rows;
        try {
            rows = query.getResultList();
        } catch (PersistenceException e) {
            throw timeoutCancellation(e);
        }
        if (validation != null && !hasCheckedPayload(label, validation, rows)) {
            rows = List.of();
        }
        traceTimed(label, rows.size() + (rows.size() == 1 ? " row" : " rows"), start);
        SourceChecks.checkRecursion(label, built, rows);
        built.checkKeyJoinRows(label, rows);
        return rows;
    }

    private static boolean hasCheckedPayload(Object label, CheckedKeyStatement validation, List<Tuple> rows) {
        if (rows.isEmpty()) {
            throw new ModelQueryConfigurationException(MqCode.MQ4014, label + ": the statement lost its key checks");
        }
        return validation.hasPayload(label, rows.get(0));
    }

    /** Reads the target-only trusted-key scan through the check site (R-SRC-28, AC-SRC-25). */
    @Incubating
    private List<Tuple> rows(TrustedKey key, TypedQuery<Tuple> query) {
        long start = System.nanoTime();
        try {
            List<Tuple> rows = query.getResultList();
            traceTimed(key, rows.size() + (rows.size() == 1 ? " row" : " rows"), start);
            return rows;
        } catch (PersistenceException e) {
            throw timeoutCancellation(e);
        }
    }

    /**
     * {@code query}'s one count, with its time in the trace log (D-95). It takes only a count query, so a
     * {@code Tuple} read has no unchecked overload to call (P-2, AC-SRC-25).
     */
    private long single(Object label, TypedQuery<Long> query) {
        long start = System.nanoTime();
        Long row;
        try {
            row = query.getSingleResult();
        } catch (PersistenceException e) {
            throw timeoutCancellation(e);
        }
        traceTimed(label, "1 row", start);
        return row;
    }

    /**
     * {@code built}'s one row, with its time in the trace log (D-95), its source's checks read before the row is
     * returned (R-SRC-08, AC-SRC-25). The count over a source is the one caller: it selects the checks beside the
     * count and reads them here (R-SRC-07).
     */
    private <M> Tuple single(Object label, BuiltQuery<M> built, TypedQuery<Tuple> query) {
        auditTrustedKeys(built, null);
        long start = System.nanoTime();
        Tuple row;
        try {
            row = query.getSingleResult();
        } catch (PersistenceException e) {
            throw timeoutCancellation(e);
        }
        traceTimed(label, "1 row", start);
        SourceChecks.checkRecursion(label, built, List.of(row));
        return row;
    }

    /** {@link #timeoutCancellation(PersistenceException, boolean)} for this executor's configured timeout. */
    private PersistenceException timeoutCancellation(PersistenceException e) {
        return timeoutCancellation(e, queryTimeout.isPresent());
    }

    /**
     * {@code e} as JPA's {@link QueryTimeoutException} when {@code timeoutConfigured} and its cause chain holds the
     * driver's cancellation of a statement the query timeout ended, else {@code e} unchanged. Hibernate 6.6 already
     * reports the cancellation of a list as a {@code QueryTimeoutException}; Hibernate 7 on PostgreSQL reports it as a
     * plain {@link PersistenceException}, and on every version a stream leaves Hibernate's own exception, so the
     * executor translates it for callers (R-EXE-11).
     */
    static PersistenceException timeoutCancellation(PersistenceException e, boolean timeoutConfigured) {
        if (!timeoutConfigured || e instanceof QueryTimeoutException || !cancelledByTimeout(e)) {
            return e;
        }
        return new QueryTimeoutException(e.getMessage(), e);
    }

    /**
     * Whether {@code e}'s cause chain holds a {@link SQLException} with SQLState {@code 57014}, or a driver's
     * {@link SQLTimeoutException}, which MySQL's throws with no SQLState. One with {@code HYT00} is a lock wait that
     * expired, not a cancelled statement.
     */
    private static boolean cancelledByTimeout(Throwable e) {
        // At most 32 causes deep, so a cyclic cause chain cannot loop forever.
        Throwable cause = e;
        for (int depth = 0; cause != null && depth < 32; cause = cause.getCause(), depth++) {
            if (cause instanceof SQLException sql && (CANCELLED_SQL_STATE.equals(sql.getSQLState())
                    || sql instanceof SQLTimeoutException && !LOCK_WAIT_SQL_STATE.equals(sql.getSQLState()))) {
                return true;
            }
        }
        return false;
    }

    private static void traceTimed(Object label, String what, long start) {
        long millis = (System.nanoTime() - start) / 1_000_000;
        LOG.log(TRACE, () -> label + ": " + what + " in " + millis + " ms");
    }

    /** The debug line of a write, with how it runs (R-WRT-08, R-WRT-11, D-95). */
    private void logWrite(String operation, Object write, Optional<ChunkOptions> chunk, boolean keyFirst) {
        // The write's toString names its rows and where conditions, never a key or a value (D-95, R-INS-05).
        LOG.log(DEBUG, () -> operation + " " + write + ": "
                + (chunk.isPresent() ? "chunked" : keyFirst ? "key-first" : "direct"));
    }

    /**
     * {@code statement}, unless the query parameters JPA reports for it pass the profile's bind limit: a query's own
     * statement is never split across statements, so it throws {@code MQ1307} before it runs rather than failing in
     * the database (R-FLT-09, D-80). Library-built key lists are clamped below the limit (D-32, D-63), so only the
     * query's own binds can pass it.
     */
    private <Q extends Query> Q withinBindLimit(Object label, Q statement) {
        withinBindLimit(label, statement.getParameters().size(), 0);
        return statement;
    }

    /**
     * As above, for a statement of {@code binds} values, {@code cursorBinds} of them the keyset cursor's, which the
     * refusal counts (D-82).
     */
    private void withinBindLimit(Object label, int binds, int cursorBinds) {
        int max = renderOptions.maxBindParameters();
        if (binds > max) {
            String why = cursorBinds > 0
                    ? "; " + cursorBinds + " of them are the keyset cursor's values, so narrow the query's own "
                            + "filters by at least " + (binds - max) + " or use fewer keyset columns"
                    : "; narrow its filters, since a query's own statement is never split across statements";
            throw new ModelQueryDefinitionException(MqCode.MQ1307, label + ": a statement binds " + binds
                    + " values, more than the " + max + " bind parameters one statement takes" + why);
        }
    }

    /** Throws {@code MQ1307} when a statement's {@code own} binds and the worst keyset cursor pass the limit (D-82). */
    private void withinCursorBindLimit(Object label, int own, Keyset<?> keyset) {
        int worst = keyset.maxCursorBinds();
        int max = renderOptions.maxBindParameters();
        if (own + worst > max) {
            throw new ModelQueryDefinitionException(MqCode.MQ1307, label + ": a keyset statement binds " + own
                    + " values of its own, and the keyset cursor's values can add up to " + worst + " more, over the "
                    + max + " bind parameters one statement takes; narrow the query's own filters by at least "
                    + (own + worst - max) + " or use fewer keyset columns");
        }
    }

    private <M> CheckedKeyStatement limitedKeyCheck(ModelQuery<?, ?, M> q, BuiltQuery<M> built, Limit limit) {
        if (!q.isGrouped() && limit.maxRows().isPresent()) {
            selectKeyJoinGuards(q, built);
            return null;
        }
        var validation = keyCheck(q, built, true, OptionalInt.empty(), limit.maxRows().orElse(Integer.MAX_VALUE));
        if (validation != null && q.lock().isPresent()) {
            throw new ModelQueryConfigurationException(MqCode.MQ4014,
                    q + ": the statement key check cannot carry a payload lock");
        }
        return validation;
    }

    /** {@code built}'s statement for {@code q}, capped at {@code limit}'s rows if it has any. */
    private <M> TypedQuery<Tuple> limited(ModelQuery<E, ?, M> q, BuiltQuery<M> built, Limit limit,
            CheckedKeyStatement validation) {
        if (validation != null) {
            return create(q, built, validation);
        }
        TypedQuery<Tuple> query = create(q, built);
        limit.maxRows().ifPresent(query::setMaxResults);
        return query;
    }

    @Override
    public <M> Slice<M> page(ModelQuery<E, ?, M> q, PageSpec page, CountMode mode) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return pageInCall(q, page, mode);
        }
    }

    private <M> Slice<M> pageInCall(ModelQuery<E, ?, M> q, PageSpec page, CountMode mode) {
        Objects.requireNonNull(q, "q");
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(mode, "mode");
        refuseKeyGroups(q, "page(query, PageSpec, CountMode)");
        refuseLock(q, "page(query, PageSpec, CountMode)");
        // INLINE_COUNT builds, checks and preflights COUNT's statements as COUNT does, whether or not the window is
        // used, since the window path only discovers a past-end page after its content statement (R-EXE-15).
        boolean withCount = mode == CountMode.COUNT || mode == CountMode.INLINE_COUNT;
        Optional<String> clientSide = checkFirstRun(q, mode != CountMode.ONLY_COUNT,
                mode == CountMode.ONLY_COUNT ? StatementShape.COUNT : StatementShape.CONTENT,
                false, withCount, true);
        int offset = page.offset();
        int size = page.pageSize();
        // A non-unique source needs every selected column to close the order; a tree's key suffices when the query
        // declares one (R-SRC-09).
        boolean everyColumn = needsEveryColumn(q);
        LOG.log(DEBUG, () -> "page " + q + ": offset " + offset + " size " + size + ", " + mode
                + (mode != CountMode.ONLY_COUNT && twoStep(q, offset) ? ", primary-key-first" : ""));
        BuiltQuery<M> byKeys = null;
        if (mode != CountMode.ONLY_COUNT && primaryKeyFirst(q, offset)) {
            byKeys = checkedJoins(q.buildQuery(em.getCriteriaBuilder(), Phase.MODEL_BY_KEYS, renderOptions));
            refuseToManySelection(q, byKeys, "primary-key-first paging");
        }
        if (mode != CountMode.ONLY_COUNT) {
            checkFetchBuilds(q);
        }
        int batch = 0; // the step-2 batch of a primary-key-first page
        if (byKeys != null) {
            // Size the final shape before the count or step 1 (R-PAG-07, R-PAG-13, D-138).
            selectKeyJoinGuards(q, byKeys);
            batch = keyBatchSize(q, q.primaryKey().orElseThrow(), byKeys); // primaryKeyFirst(...) needs one (MQ1201)
            preflightRowsByKeys(q, byKeys);
        }
        // With a treated node, every statement the page runs is built and preflighted before the first of them runs,
        // and then run as built (R-VND-26).
        Counting<M> counting = mode != CountMode.NO_COUNT ? preflightedCounting(q, clientSide) : null;
        BuiltQuery<M> first = null;
        boolean checkedKeyJoin = q.entityJoins().stream()
                .anyMatch(join -> join.keyValidation().orElse(null) == KeyJoinValidation.CHECK);
        if (mode != CountMode.ONLY_COUNT
                && (preflights(q) || mode == CountMode.INLINE_COUNT && inlineCounts || checkedKeyJoin)) {
            first = twoStep(q, offset) ? keyQuery(q) : offsetPage(q, everyColumn);
        }
        // Fallbacks 1-4 are decided on the statements as built, after the customizer; the window is selected before
        // the preflight, so the statement checked is the one run (R-EXE-15).
        Optional<String> inlineFallback = mode == CountMode.INLINE_COUNT
                ? inlineCountFallback(counting, first, twoStep(q, offset)) : Optional.empty();
        boolean useInlineCount = mode == CountMode.INLINE_COUNT && switches.inlineCount() && inlineFallback.isEmpty();
        if (mode == CountMode.INLINE_COUNT) {
            InlineCountFallback.decided(!useInlineCount);
        }
        int inlineTotalSlot = useInlineCount ? selectInlineTotal(first) : -1;
        int contentSize = mode == CountMode.NO_COUNT && size < Integer.MAX_VALUE ? size + 1 : size;
        CheckedKeyStatement validation = first == null ? null
                : keyCheck(q, first, useInlineCount || q.isGrouped(), OptionalInt.of(offset), contentSize);
        if (validation != null) {
            withinBindLimit(q, keyCheckBinds(validation), 0);
        }
        if (first != null && validation == null && selectKeyJoinGuards(q, first) && withCount && !useInlineCount) {
            // A guarded page's bind refusal precedes its separate count (R-PAG-13).
            int binds = em.createQuery(first.query()).getParameters().size() + first.joins().repeatedExpressionBinds();
            withinBindLimit(q, binds, 0);
        }
        if (first != null && preflights(q)) {
            preflight(q, twoStep(q, offset) ? "primary-key-first page's keys" : "page", StatementShape.CONTENT,
                    validation == null ? first.query() : validation.query(), first.expectedNarrowings());
        }
        switch (mode) {
            case ONLY_COUNT: {
                long total = countRows(q, counting);
                return new Slice<>(List.of(), page.pageNumber(), size, offset + (long) size < total,
                        OptionalLong.of(total));
            }
            case INLINE_COUNT:
                if (useInlineCount) {
                    return inlineCounted(q, page, batch, first, counting, inlineTotalSlot, validation);
                }
                // A fallback reads the total from COUNT's statements, exactly as COUNT does (R-EXE-15).
                inlineFallback.ifPresent(reason -> logInlineCountFallback(q, reason));
                // fall through
            case COUNT: {
                long total = countRows(q, counting);
                if (mode == CountMode.INLINE_COUNT && inlineFallback.isEmpty() && offset > 0 && offset >= total) {
                    logInlineCountPastEnd(q, offset);
                }
                List<M> content = offset >= total ? List.of()
                        : models(q, fetch(q, offset, size, batch, everyColumn, first, validation));
                warnOfContradictedTotal(q, offset, content.size(), total);
                return new Slice<>(content, page.pageNumber(), size, offset + (long) content.size() < total,
                        OptionalLong.of(total));
            }
            default: {
                // One row beyond the page tells whether another follows, so an exact multiple of the page size
                // does not report a next page that is empty (R-EXE-02).
                List<Loaded<M>> rows = fetch(q, offset, contentSize, batch, everyColumn, first, validation);
                boolean hasNext = rows.size() > size;
                // The plan runs after the probe row is dropped, so that row's children are never read (R-FCH-09).
                return new Slice<>(models(q, hasNext ? rows.subList(0, size) : rows), page.pageNumber(), size,
                        hasNext, OptionalLong.empty());
            }
        }
    }

    /**
     * An {@code INLINE_COUNT} page whose {@code first} statement, the page or step 1's key query, carries the window:
     * the total is read off its first row; with no row, it is 0 on the first page, and past it {@code COUNT}'s
     * statement runs, as a page past the end can't tell an empty result from an offset beyond it (R-EXE-15 fallback 5).
     */
    private <M> Slice<M> inlineCounted(ModelQuery<E, ?, M> q, PageSpec page, int batch, BuiltQuery<M> first,
            Counting<M> counting, int totalSlot, CheckedKeyStatement validation) {
        int offset = page.offset();
        int size = page.pageSize();
        TypedQuery<Tuple> query = window(q, first, validation, offset, size);
        List<Tuple> tuples = rows(q, first, query, validation);
        long total;
        if (!tuples.isEmpty()) {
            total = inlineTotal(tuples.get(0), totalSlot);
        } else if (offset == 0) {
            total = 0;
        } else {
            logInlineCountPastEnd(q, offset);
            total = countRows(q, counting);
        }
        List<Loaded<M>> rows;
        if (twoStep(q, offset)) {
            PrimaryKey<M, ?> key = q.primaryKey().orElseThrow(); // primaryKeyFirst(...) needs one (MQ1201)
            boolean uniqueParents = q.fetch().filter(DefaultModelQueryExecutor::hasFetchWork).isPresent();
            rows = readByKeys(q, key, keysOf(q, key, first, tuples), batch, uniqueParents, true);
        } else {
            rows = mapOffsetWindow(q, offset, first, tuples);
        }
        List<M> content = models(q, rows);
        warnOfContradictedTotal(q, offset, content.size(), total);
        return new Slice<>(content, page.pageNumber(), size, offset + (long) content.size() < total,
                OptionalLong.of(total));
    }

    @Override
    public <M> KeysetSlice<M> page(ModelQuery<E, ?, M> q, KeysetSpec keyset) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return pageInCall(q, keyset);
        }
    }

    private <M> KeysetSlice<M> pageInCall(ModelQuery<E, ?, M> q, KeysetSpec keyset) {
        Objects.requireNonNull(q, "q");
        Objects.requireNonNull(keyset, "keyset");
        refuseKeyGroups(q, "page(query, KeysetSpec)");
        refuseLock(q, "page(query, KeysetSpec)");
        if (!q.isKeyset()) {
            // R-PAG-16: a keyset page needs a keyset() query, before any query runs (MQ2207).
            throw new ModelQueryExecutionException(MqCode.MQ2207, q + ": page(query, KeysetSpec) needs a keyset() "
                    + "query; add keyset() or page by PageSpec");
        }
        CriteriaBuilder cb = em.getCriteriaBuilder();
        BuiltQuery<M> built = checkedJoins(q.buildQuery(cb, Phase.MODEL, renderOptions));
        // Before any query, in R-PAG-16/R-PAG-23's order: the to-many selection, then the first-run phase check
        // (R-PAG-15) and the fetch plan's own check, so MQ2207 and MQ2204 precede MQ2206 as the design orders them.
        refuseToManySelection(q, built, "keyset paging");
        checkFirstRun(q, true, StatementShape.CONTENT, true, false, true);
        PrimaryKey<M, ?> key = q.primaryKey().orElseThrow(() -> new ModelQueryExecutionException(MqCode.MQ2203,
                q + ": a keyset page needs a primary key to order and identify its rows"));
        Keyset<M> forward = keyset(q, key, built);
        forward.unsupportedColumn().ifPresent(column -> {
            // A key type no codec carries is refused before any query runs (R-PAG-17, MQ2210).
            throw new ModelQueryExecutionException(MqCode.MQ2210, q + ": keyset column " + column.path() + " of type "
                    + column.attributeType().getName() + " cannot be carried in a cursor");
        });
        if (keyset.hasCursor() && !Arrays.equals(forward.fingerprint(), keyset.fingerprint())) {
            // Another sort, treat, direction, precedence, entity or deployment: refused before querying (R-PAG-19).
            throw new ModelQueryExecutionException(MqCode.MQ2209, q + ": the keyset cursor belongs to another order "
                    + "(sort, treat, direction, null precedence, entity or deployment changed); start again with "
                    + "KeysetSpec.first");
        }
        Object[] cursor = keyset.hasCursor() ? forward.resolve(keyset.values(), q) : null;
        Object cursorKey = cursor == null ? null : forward.primaryKeyOf(cursor);
        checkFetchBuilds(q);
        // Both backward reads keep the forward order for cursor encoding (R-PAG-20, R-PAG-29).
        boolean backward = keyset.direction() == KeysetSpec.Direction.BEFORE
                || keyset.direction() == KeysetSpec.Direction.LAST;
        Keyset<M> readKeyset = backward ? forward.reversed() : forward;
        Keyset.Beyond after = null;
        if (cursor != null) {
            // The cursor predicate joins the query's own restriction.
            after = readKeyset.after(cursor, built.joins(), cb);
            Predicate own = built.query().getRestriction();
            built.query().where(own == null ? after.predicate() : cb.and(own, after.predicate()));
        }
        readKeyset.applyOrder(built, cb);
        selectKeyJoinGuards(q, built);
        if (preflights(q)) {
            // This page, then the shape of each later page it can lead to, either way, before this page runs.
            preflight(q, "keyset page", StatementShape.CONTENT, built);
            preflightLaterPages(q, forward, Seek.AFTER, "later keyset page", keyset.size() + 1);
            preflightLaterPages(q, forward.reversed(), Seek.BEFORE, "later keyset page read before its cursor",
                    keyset.size() + 1);
        }
        int size = keyset.size();
        // One row beyond the page tells whether another follows (R-PAG-21); size + 1 fits an int (KeysetSpec).
        TypedQuery<Tuple> query = create(q, em, built.query(), readKeyset, cursor, built.joins());
        if (after != null) {
            after.bindTo(query);
        }
        query.setMaxResults(size + 1);
        List<Tuple> rows = rows(q, built, query);
        List<Row> decoded = new ArrayList<>(rows.size());
        RowSelection selection = mappingSelection(q, built);
        for (Tuple tuple : rows) {
            decoded.add(selection.row(tuple));
        }
        // The null rule is read on every row, the look-ahead included (R-PAG-05, R-PAG-22).
        for (Row row : decoded) {
            forward.cursor(row);
        }
        boolean lookAhead = decoded.size() > size;
        if (lookAhead) {
            // Explicit precedence and honour mode leave NULL identities to MQ2201, even on the row dropped below.
            Keys.keyOf(q, key, decoded.get(size));
        }
        List<Row> kept = lookAhead ? decoded.subList(0, size) : decoded;
        if (backward) {
            // Drop the furthest look-ahead row, then reverse the rest into the query's order (R-PAG-20).
            kept = new ArrayList<>(kept);
            Collections.reverse(kept);
        }
        if (filterOnlyToManyJoin(built).isEmpty()) {
            checkAdjacentKeys(q, kept.stream().map(row -> Keys.keyOf(q, key, row)).toList());
        }
        Set<Object> seen = new HashSet<>();
        List<Loaded<M>> fresh = new ArrayList<>(kept.size());
        List<String> cursors = keyset.rowCursorsRequested() ? new ArrayList<>(kept.size()) : List.of();
        for (Row row : kept) {
            Object rowKey = Keys.keyOf(q, key, row);
            if (cursorKey != null && cursorKey.equals(rowKey)) {
                throw new ModelQueryExecutionException(MqCode.MQ2205, q + ": a keyset page holds the cursor's own "
                        + "primary key: a cursor value did not survive being bound, the boundary row moved, "
                        + "or the source has a duplicate key");
            }
            // A customizer's to-many join, or one R-EXE-16 leaves in the statement, repeats its root within the page,
            // and that repeat is dropped (R-PAG-02).
            if (seen.add(rowKey)) {
                if (keyset.rowCursorsRequested()) {
                    // Hidden order columns are available on the raw row, even on a reversed page (R-PAG-28).
                    cursors.add(forward.encode(q, row));
                }
                fresh.add(new Loaded<>(built.map(row), row));
            }
        }
        List<M> content = models(q, fresh);
        // The flags need no second statement (R-PAG-21); an empty page has neither cursor (R-PAG-21).
        Optional<String> previous = Optional.empty();
        Optional<String> next = Optional.empty();
        if (!content.isEmpty()) {
            boolean hasPrevious = backward ? lookAhead : cursor != null;
            boolean hasNext = backward ? cursor != null : lookAhead;
            if (hasPrevious) {
                previous = Optional.of(cursors.isEmpty() ? forward.encode(q, fresh.get(0).row()) : cursors.get(0));
            }
            if (hasNext) {
                int last = fresh.size() - 1;
                next = Optional.of(cursors.isEmpty() ? forward.encode(q, fresh.get(last).row()) : cursors.get(last));
            }
        }
        return KeysetSlice.of(content, size, previous, next, cursors);
    }

    @Override
    public long count(ModelQuery<E, ?, ?> q) {
        Objects.requireNonNull(q, "q");
        refuseKeyGroups(q, "count(query)");
        refuseLock(q, "count(query)");
        Optional<String> clientSide = checkFirstRun(q, false);
        LOG.log(DEBUG, () -> "count " + q);
        warnOfIgnoredOrder(q, "count(query)");
        return countRows(q, clientSide);
    }

    @Override
    public <M, S> long export(ModelQuery<E, ?, M> q, ExportOptions options,
            Function<List<M>, List<S>> pageTransformer, Consumer<S> sink) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return exportInCall(q, options, pageTransformer, sink);
        }
    }

    private <M, S> long exportInCall(ModelQuery<E, ?, M> q, ExportOptions options,
            Function<List<M>, List<S>> pageTransformer, Consumer<S> sink) {
        Objects.requireNonNull(q, "q");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(pageTransformer, "pageTransformer");
        Objects.requireNonNull(sink, "sink");
        refuseKeyGroups(q, "export(...)");
        refuseLock(q, "export(...)");
        checkFirstRun(q, true, StatementShape.CONTENT, q.isKeyset(), false, true);
        refuseNonUniqueSource(q, "export(...)");
        long limit = options.limit().maxRows().isPresent() ? options.limit().maxRows().getAsInt() : Long.MAX_VALUE;
        int pageSize = options.pageSize().orElse(exportPageSize);
        LOG.log(DEBUG, () -> "export " + q + ": " + (q.isGrouped() ? "grouped offset" : q.isKeyset() ? "keyset"
                : "offset") + ", pageSize " + pageSize + ", " + options.limit());
        if (q.isGrouped()) {
            // A group has no row identity, so its group keys order and dedupe the pages in place of a primary key,
            // which a grouped query never has; keyset() and primaryKeyFirst(...) were refused at build (MQ1402), so
            // the export is offset-only (R-PAG-11, R-PAG-12, R-AGG-09). A group-key tuple is unique per result row
            // even through a to-many join, so a grouped export skips the MQ2204 refusal (R-PAG-13).
            BuiltQuery<M> built = checkedJoins(q.buildQuery(em.getCriteriaBuilder(), Phase.MODEL, renderOptions));
            checkFetchBuilds(q);
            appendStableOrder(q, built);
            return exportByOffset(q, built, null, null, row -> groupKeyOf(q, row), pageSize, limit, pageTransformer,
                    sink);
        }
        // A keyset query always has a primary key (MQ1201 at build time), so only offset export can fail here.
        PrimaryKey<M, ?> key = q.primaryKey().orElseThrow(() -> new ModelQueryExecutionException(MqCode.MQ2203,
                q + ": offset export needs a primary key to order and dedupe its pages, and primaryKey(...) was "
                        + "not set"));
        BuiltQuery<M> built = checkedJoins(q.buildQuery(em.getCriteriaBuilder(), Phase.MODEL, renderOptions));
        refuseToManySelection(q, built, q.isKeyset() ? "keyset paging" : "offset export");
        if (q.isKeyset()) {
            checkFetchBuilds(q);
            return exportByKeyset(q, built, key, pageSize, limit, pageTransformer, sink);
        }
        BuiltQuery<M> byKeys = null;
        if (q.primaryKeyFirst().map(pkFirst -> limit > pkFirst.offsetThreshold()).orElse(false)) {
            byKeys = checkedJoins(q.buildQuery(em.getCriteriaBuilder(), Phase.MODEL_BY_KEYS, renderOptions));
            refuseToManySelection(q, byKeys, "primary-key-first paging");
        }
        checkFetchBuilds(q);
        appendStableOrder(q, built);
        return exportByOffset(q, built, byKeys, key, row -> Keys.keyOf(q, key, row), pageSize, limit, pageTransformer,
                sink);
    }

    @Override
    public long update(ModelUpdate<E, ?> u) {
        return update(u, null);
    }

    @Override
    public <R> List<R> updateReturning(ModelUpdate<E, ?> u, ModelQuery<E, ?, R> returning) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return updateReturningInCall(u, returning);
        }
    }

    private <R> List<R> updateReturningInCall(ModelUpdate<E, ?> u, ModelQuery<E, ?, R> returning) {
        Objects.requireNonNull(u, "u");
        Objects.requireNonNull(returning, "returning");
        if (u.entityMode()) {
            throw returningRefused(WriteStatement.UPDATE, "throughEntities()");
        }
        Returning<R> rows = returning(u.chunkOptions(), returning, WriteStatement.UPDATE);
        update(u, rows);
        return rows.models();
    }

    @Override
    public <R> List<R> insertReturning(ModelInsert<E, ?> i, ModelQuery<E, ?, R> returning) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return insertReturningInCall(i, returning);
        }
    }

    private <R> List<R> insertReturningInCall(ModelInsert<E, ?> i, ModelQuery<E, ?, R> returning) {
        Objects.requireNonNull(i, "i");
        Objects.requireNonNull(returning, "returning");
        // The insert has no throughEntities() form, so R-WRT-50's refusal of it does not arise here
        Returning<R> rows = returning(i.chunkOptions(), returning, WriteStatement.INSERT);
        insert(i, rows);
        return rows.models();
    }

    private Optional<ForeignKeyValues> foreignKeyValues() {
        return vendor.providerSupport().flatMap(support -> support.foreignKeyValues(em));
    }

    private ModelUpdate.ValueColumns updateValueColumns(ModelUpdate<E, ?> u) {
        var plans = VALUE_COLUMNS.computeIfAbsent(em.getEntityManagerFactory(),
                factory -> Collections.synchronizedMap(new WeakHashMap<>()));
        return (ModelUpdate.ValueColumns) plans.computeIfAbsent(u,
                ignored -> u.valueColumns(em.getMetamodel(), foreignKeys()));
    }

    private ModelInsert.ValueColumns insertValueColumns(ModelInsert<E, ?> i) {
        var plans = VALUE_COLUMNS.computeIfAbsent(em.getEntityManagerFactory(),
                factory -> Collections.synchronizedMap(new WeakHashMap<>()));
        return (ModelInsert.ValueColumns) plans.computeIfAbsent(i,
                ignored -> i.valueColumns(em.getMetamodel(), foreignKeys()));
    }

    /** {@link #update(ModelUpdate)}, collecting the changed rows into {@code returning} when it is given (R-WRT-50). */
    private long update(ModelUpdate<E, ?> u, Returning<?> returning) {
        Objects.requireNonNull(u, "u");
        checkWriteOnce(u, metamodel -> {
            u.checkMetamodel(metamodel);
            // A to-one read by its id anywhere in the statement: MQ1004 unless its foreign key renders with no join
            // (D-136)
            u.checkForeignKeys(em.getCriteriaBuilder(), renderOptions, em::getReference, foreignKeys());
        });
        // Each run: the renderer is this executor's, and the refusal comes before the flush or a key select (R-WRT-53)
        u.checkSequences(renderOptions);
        u.checkForeignKeyValues(em, updateValueColumns(u), foreignKeyValues().orElse(null));
        WriteAssignments assignments = writeAssignments();
        requireTransaction(u.entityMode() ? "an entity-mode update" : "a bulk update", u.chunkOptions());
        if (u.writesNothing()) {
            return 0; // never a write just for the write assignments (R-WRT-49)
        }
        Set<String> set = u.assignments().stream().map(assignment -> assignment.column().name())
                .collect(Collectors.toSet());
        List<WriteAssignments.Written> added = assignments.execution().values(WriteKind.UPDATE, set);
        var paths = new HashSet<String>();
        u.assignments().forEach(a -> paths.add(a.column().identityPath()));
        added.forEach(a -> paths.add(a.path()));
        if (!u.keepsVersion()) {
            includeVersion(paths);
        }
        checkWriteTraits(u.entityMode() ? WriteGate.Form.UPDATE_ENTITIES : WriteGate.Form.UPDATE, paths);
        if (u.entityMode()) {
            return updateEntities(u, added); // never a returning write: it refused throughEntities() already
        }
        long written = updateRows(u, added, returning);
        if (written == 0 && u.expectedVersion().isPresent()) {
            throw new OptimisticLockException(rootEntity.getSimpleName() + ": no row was written with version "
                    + u.expectedVersion().get() + "; its version moved, or it no longer exists or matches");
        }
        return written;
    }

    /** Runs a bulk update, each statement setting {@code added}, the write assignments, after its own (R-WRT-49). */
    private <M> long updateRows(ModelUpdate<E, M> u, List<WriteAssignments.Written> added, Returning<?> returning) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        BiFunction<Class<?>, Object, ?> references = em::getReference;
        int repeated = u.repeatedExpressionBinds(cb, renderOptions, references);
        ForeignKeyLookup lookup = foreignKeys();
        Supplier<Query> whole = () -> updateStatement(em,
                u.buildCheckedWrite(cb, renderOptions, references, lookup, null), added);
        Function<List<Object>, Query> byKeys = chunk -> updateStatement(em,
                u.buildCheckedWrite(cb, renderOptions, references, lookup, chunk), added);
        boolean rootTermsOnly = keyFirst(() -> u.entitiesReadInSubquery(cb, renderOptions));
        logWrite("update", u, u.chunkOptions(), rootTermsOnly);
        if (!rootTermsOnly && u.chunkOptions().isEmpty()) {
            return write(u.persistenceContext(),
                    () -> direct(u.distinctKeys(), whole, byKeys, repeated, run(returning)));
        }
        var keyed = new KeysetWrite.Keyed<>(rootEntity.getSimpleName(), u.primaryKey(), u.distinctKeys(),
                (on, run) -> writeKeySelect(u.primaryKey(), cb, run == null ? u.buildKeySelect(cb, renderOptions)
                        : u.buildKeySelect(cb, renderOptions, run), vendor.providerSupport()),
                (on, keys) -> execute(updateStatement(on,
                        u.buildCheckedWrite(cb, renderOptions, on::getReference, lookup, keys, rootTermsOnly), added),
                        repeated, returning),
                u.startAfter(), u::modelKey);
        return write(u.persistenceContext(), () -> keyset(keyed, whole, byKeys, u.chunkOptions(), cb, repeated));
    }

    /**
     * {@code update} with a plain {@code set} of each of {@code added}'s values, after its own (R-WRT-49). Under
     * inline value handling a value other than {@code null} is an explicit parameter by the value rule, typed by the
     * attribute's mapping, else by its class, which only a mapping-independent value takes, else {@code MQ1502} naming
     * the assignment, before the statement runs; each such parameter is recorded in {@code assigned} for the
     * statement to bind (R-FLT-08, D-177).
     */
    private static <E> CriteriaUpdate<E> assigning(CriteriaUpdate<E> update, List<WriteAssignments.Written> added,
            JoinContext joins, CriteriaBuilder cb, Map<ParameterExpression<?>, Object> assigned) {
        ParameterSink sink = new ParameterSink() {
            @Override
            public boolean binds(ParameterExpression<?> parameter) {
                return assigned.containsKey(parameter) || joins.statementParameters().containsKey(parameter);
            }

            @Override
            public void add(ParameterExpression<?> parameter, Object value) {
                assigned.put(parameter, value);
            }
        };
        for (WriteAssignments.Written written : added) {
            Path<?> path = path(update.getRoot(), written.path());
            if (written.value() == null || !joins.renderOptions().inlinesValues()) {
                setValue(update, path, written.value());
            } else {
                setTo(update, path, ValueOperands.valueOperand(joins.renderOptions(), cb, path, written.type(),
                        written.value(), update.getRoot().getJavaType().getSimpleName() + "." + written.path()
                                + ": the configured write assignment under inline value handling", sink));
            }
        }
        return update;
    }

    @SuppressWarnings("unchecked")
    private static <Y> void setTo(CriteriaUpdate<?> update, Path<Y> path, Expression<?> value) {
        update.set(path, (Expression<? extends Y>) value);
    }

    @SuppressWarnings("unchecked")
    private static <Y> void setValue(CriteriaUpdate<?> update, Path<Y> path, Object value) {
        update.set(path, (Y) value);
    }

    /** The path of {@code attribute}, dotted through embeddables, below {@code root}. */
    private static Path<?> path(Path<?> root, String attribute) {
        Path<?> path = root;
        for (String segment : attribute.split("\\.")) {
            path = path.get(segment);
        }
        return path;
    }

    /**
     * Runs an update {@code throughEntities()}: each round selects its keys as a chunked update does, then loads,
     * assigns and flushes the round's entities (R-WRT-41, R-WRT-42, R-WRT-17), as {@link #entityRounds} runs them.
     * Each entity gets {@code added}, the write assignments, after the definition's values, so every matched row is
     * dirty and an entity callback setting the same attribute at the flush wins (R-WRT-49). The values are set through
     * the provider's {@link EntityWriteSupport} when it has one, on the instance behind a proxy the load returned
     * (R-WRT-42, D-119).
     */
    private <M> long updateEntities(ModelUpdate<E, M> u, List<WriteAssignments.Written> added) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        List<String> attributes = u.assignedAttributes();
        List<Object> values = u.assignedValues();
        if (!added.isEmpty()) {
            attributes = new ArrayList<>(attributes);
            values = new ArrayList<>(values);
            for (WriteAssignments.Written written : added) {
                attributes.add(written.path());
                values.add(written.value());
            }
        }
        List<String> assigned = attributes;
        List<Object> assignedTo = values;
        EntityType<E> root = em.getMetamodel().entity(rootEntity);
        EntityWriteSupport writes = vendor.providerSupport().flatMap(ProviderSupport::entityWrites).orElse(null);
        return entityWrite("update", u, u.primaryKey(), u.distinctKeys(), u.chunkOptions(), u.persistenceContext(),
                u.startAfter(), u::modelKey, run -> run == null ? u.buildKeySelect(cb, renderOptions)
                        : u.buildKeySelect(cb, renderOptions, run),
                keys -> u.buildEntityLoad(cb, renderOptions, keys),
                (on, entities) -> unproxied(on, entities, writes).forEach(entity ->
                        PersistedEntity.assign(on, root, entity, assigned, assignedTo, writes)));
    }

    /**
     * Runs a delete {@code throughEntities()}: each round selects its keys as a chunked delete does, then loads the
     * round's entities, removes each through the {@code EntityManager} and flushes, so cascades ({@code REMOVE},
     * {@code orphanRemoval}) and the mapping's {@code @SQLDelete} run, and a delete may remove more rows than the
     * entities it counts (R-WRT-41, R-WRT-42, R-WRT-43), as {@link #entityRounds} runs them.
     */
    private <M> long deleteEntities(ModelDelete<E, M> d) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        return entityWrite("delete", d, d.primaryKey(), d.distinctKeys(), d.chunkOptions(), d.persistenceContext(),
                d.startAfter(), d::modelKey, run -> run == null ? d.buildKeySelect(cb, renderOptions)
                        : d.buildKeySelect(cb, renderOptions, run),
                keys -> d.buildEntityLoad(cb, renderOptions, keys),
                (on, entities) -> entities.forEach(on::remove));
    }

    /**
     * The setup an update or delete {@code throughEntities()} shares: the {@code keySelect} tree, the binds its load
     * repeats, the persistence-context mode and the log line, then {@link #entityRounds} with {@code perRound}
     * applied to each round's loaded entities on that round's {@code EntityManager}.
     */
    private <M> long entityWrite(String operation, Object write, PrimaryKey<M, ?> key,
            Optional<List<Object>> distinctKeys, Optional<ChunkOptions> chunk,
            Optional<PersistenceContextMode> context, Optional<Object> startAfter, UnaryOperator<Object> modelKey,
            Function<List<Object>, BuiltQuery<M>> keySelect, Function<List<Object>, EntityLoad<E>> load,
            BiConsumer<EntityManager, List<E>> perRound) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        BuiltQuery<M> tree = keySelect.apply(null);
        // The load renders the tree the key select renders, so it repeats the same memoised expression binds.
        int repeated = tree.joins().repeatedExpressionBinds();
        PersistenceContextMode mode = context.orElse(persistenceContextMode);
        logWrite(operation + " throughEntities()", write, Optional.of(chunk.orElse(ChunkOptions.defaultSize())),
                false);
        var keyed = new KeysetWrite.Keyed<>(rootEntity.getSimpleName(), key, distinctKeys,
                (on, run) -> writeKeySelect(key, cb, keySelect.apply(run), vendor.providerSupport()),
                (on, keys) -> throughEntities(on, load.apply(keys), repeated, mode,
                        entities -> perRound.accept(on, entities)),
                startAfter, modelKey);
        return entityRounds(keyed, tree, load, chunk, mode, cb, repeated);
    }

    /** The Java classes of {@code on}'s factory's entity types, cached per factory. */
    private static Set<Class<?>> mappedEntities(EntityManager on) {
        return MAPPED_ENTITIES.computeIfAbsent(on.getEntityManagerFactory(), factory -> on.getMetamodel()
                .getEntities().stream().map(EntityType::getJavaType).collect(Collectors.toUnmodifiableSet()));
    }

    /**
     * {@code entities}, a round's load on {@code on}, with each whose class is no mapped entity class, a proxy the
     * persistence context held for its row, replaced by the instance behind it through {@code writes}, all checked
     * before any is changed (R-WRT-42, D-119).
     *
     * @throws ModelQueryExecutionException {@code MQ2503} for a proxy when {@code writes} is null
     */
    private List<Object> unproxied(EntityManager on, List<E> entities, EntityWriteSupport writes) {
        Set<Class<?>> mapped = null;
        List<Object> targets = new ArrayList<>(entities.size());
        for (E entity : entities) {
            Class<?> type = entity.getClass();
            if (type != rootEntity) {
                if (mapped == null) {
                    mapped = mappedEntities(on);
                }
                if (!mapped.contains(type)) {
                    if (writes == null) {
                        throw new ModelQueryExecutionException(MqCode.MQ2503,
                                rootEntity.getSimpleName() + ": an update throughEntities() loaded a "
                                        + type.getName() + ", a proxy the persistence context held for the row, and "
                                        + "no ProviderSupport serving this persistence provider has an "
                                        + "EntityWriteSupport to unwrap it; add one (model-query-hibernate for "
                                        + "Hibernate), or write under PersistenceContextMode.CLEAR");
                    }
                    targets.add(writes.unproxy(entity));
                    continue;
                }
            }
            targets.add(entity);
        }
        return targets;
    }

    /**
     * Runs the rounds of an entity write: always chunked, in rounds of the {@code chunked} size, else the configured
     * {@code bulkWriteChunkSize}, within the profile's clamp, each round {@code keyed}'s key select and then its
     * {@link #throughEntities} write (R-WRT-41, R-WRT-42). Pending entity changes are flushed first and, under
     * {@code CLEAR}, the context cleared, so the first load returns no proxy it held (D-119); the second-level
     * cache is the provider's to maintain, so nothing is evicted (R-WRT-15, R-WRT-43). The query timeout applies to
     * the key selects and the loads, not to the flushes, which have no portable per-statement hint (R-WRT-45). A
     * failure, an {@code OptimisticLockException} included, reaches the caller as is, or, committing each chunk,
     * wrapped in {@code ChunkedWriteException} (R-WRT-46). Committing each chunk under {@code CLEAR}, the caller's
     * {@code EntityManager} is cleared once at the end, whether or not a round failed (R-WRT-45).
     *
     * @param tree the key select over every row the write chooses, whose binds {@code repeated} counts
     * @param load the load of one round's entities, which sizes the rounds within the bind limit
     */
    private <M> long entityRounds(KeysetWrite.Keyed<M> keyed, BuiltQuery<M> tree,
            Function<List<Object>, EntityLoad<E>> load, Optional<ChunkOptions> chunk, PersistenceContextMode mode,
            CriteriaBuilder cb, int repeated) {
        int size = chunk.map(options -> options.size().orElse(bulkWriteChunkSize)).orElse(bulkWriteChunkSize);
        if (em.isJoinedToTransaction()) {
            em.flush();
        }
        if (mode == PersistenceContextMode.CLEAR) {
            em.clear();
        }
        try {
            return keyset(keyed, () -> keySelectStatement(em, tree), keys -> loadStatement(em, load.apply(keys)), chunk,
                    OptionalInt.of(size), cb, repeated);
        } finally {
            // Each chunk ran on its own EntityManager, so the caller's copies of the written rows are stale: cleared
            // once, as a bulk write clears after its last statement (R-WRT-45).
            if (mode == PersistenceContextMode.CLEAR && chunk.map(ChunkOptions::commitsEachChunk).orElse(false)) {
                em.clear();
            }
        }
    }

    /**
     * One round of an entity write on {@code on}: loads the entities of {@code load} with one statement, applies
     * {@code write} to them, flushes, and returns how many it loaded, the rows matched; the provider writes only
     * those that changed (R-WRT-42, R-WRT-44). Afterwards, whether or not it threw, clears {@code on} under
     * {@code CLEAR}, so at most one round of entities is managed; under {@code KEEP} they stay managed (R-WRT-45).
     */
    private long throughEntities(EntityManager on, EntityLoad<E> load, int repeated, PersistenceContextMode mode,
            Consumer<List<E>> write) {
        String label = rootEntity.getSimpleName();
        try {
            TypedQuery<E> query = loadStatement(on, load);
            withinBindLimit(label, query.getParameters().size() + repeated, 0);
            queryTimeout.ifPresent(timeout -> vendor.profile().applyTimeout(query, timeout));
            List<E> entities = rows(label, query);
            write.accept(entities);
            on.flush();
            return entities.size();
        } finally {
            if (mode == PersistenceContextMode.CLEAR) {
                on.clear();
            }
        }
    }

    @Override
    public long delete(ModelDelete<E, ?> d) {
        return delete(d, null);
    }

    @Override
    public <R> List<R> deleteReturning(ModelDelete<E, ?> d, ModelQuery<E, ?, R> returning) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return deleteReturningInCall(d, returning);
        }
    }

    private <R> List<R> deleteReturningInCall(ModelDelete<E, ?> d, ModelQuery<E, ?, R> returning) {
        Objects.requireNonNull(d, "d");
        Objects.requireNonNull(returning, "returning");
        if (d.entityMode()) {
            throw returningRefused(WriteStatement.DELETE, "throughEntities()");
        }
        Returning<R> rows = returning(d.chunkOptions(), returning, WriteStatement.DELETE);
        delete(d, rows);
        return rows.models();
    }

    /** {@link #delete(ModelDelete)}, collecting the changed rows into {@code returning} when it is given (R-WRT-50). */
    private long delete(ModelDelete<E, ?> d, Returning<?> returning) {
        Objects.requireNonNull(d, "d");
        checkWriteOnce(d, metamodel -> {
            d.checkMetamodel(metamodel);
            // A to-one read by its id in the filter: MQ1004 unless its foreign key renders with no join (D-136)
            d.checkForeignKeys(em.getCriteriaBuilder(), renderOptions, foreignKeys());
        });
        requireTransaction(d.entityMode() ? "an entity-mode delete" : "a bulk delete", d.chunkOptions());
        if (d.writesNothing()) {
            return 0;
        }
        checkWriteTraits(d.entityMode() ? WriteGate.Form.DELETE_ENTITIES : WriteGate.Form.DELETE, Set.of());
        return d.entityMode() ? deleteEntities(d) : deleteRows(d, returning);
    }

    /** The same decision and bound statement for the keyset loop and the offline check (D-427). */
    Optional<Function<List<?>, Query>> multiTableDeleteStatement(ModelDelete<?, ?> d) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        // The portability harness runs this statement on its own manager even for commitEachChunk().
        return d.entityMode() || d.writesNothing() ? Optional.empty() : multiTableRead(d, cb, false).map(mapping ->
                keys -> deleteStatement(em, d.buildMultiTableWrite(cb, renderOptions, keys, mapping.opaquePaths())));
    }

    private Optional<DeleteMapping> multiTableRead(ModelDelete<?, ?> d, CriteriaBuilder cb, boolean deferFilters) {
        DeleteMapping mapping = deleteMapping();
        if (!mapping.multipleTables()) {
            return Optional.empty();
        }
        var restrictions = vendor.providerSupport()
                .flatMap(provider -> provider.deleteRestrictions(em.getEntityManagerFactory(), rootEntity))
                .orElseGet(() -> DeleteRestrictions.annotated(em.getMetamodel(), rootEntity));
        DeleteRestrictions.check(rootEntity, restrictions);
        if (!deferFilters) {
            checkDeleteFilters(em);
        }
        return d.hasOpaqueFilter(mapping.opaquePaths()) || !d.entitiesReadInSubquery(cb, renderOptions).isEmpty()
                ? Optional.of(mapping) : Optional.empty();
    }

    private void checkDeleteFilters(EntityManager on) {
        vendor.providerSupport().ifPresent(provider ->
                DeleteRestrictions.check(rootEntity, provider.deleteFilters(on, rootEntity)));
    }

    private <M> long deleteRows(ModelDelete<E, M> d, Returning<?> returning) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        int repeated = d.repeatedExpressionBinds(cb, renderOptions);
        Supplier<Query> whole = () -> deleteStatement(em, d.buildWrite(cb, renderOptions));
        Function<List<Object>, Query> byKeys = chunk -> deleteStatement(em, d.buildWrite(cb, renderOptions, chunk));
        // A later delete can see the rows removed by an earlier one (D-427).
        boolean perChunk = d.chunkOptions().map(ChunkOptions::commitsEachChunk).orElse(false);
        var multiTable = multiTableRead(d, cb, perChunk);
        boolean rootTermsOnly = multiTable.isPresent() || keyFirst(() -> d.entitiesReadInSubquery(cb, renderOptions));
        logWrite("delete", d, d.chunkOptions(), rootTermsOnly);
        if (!rootTermsOnly && d.chunkOptions().isEmpty()) {
            return write(d.persistenceContext(),
                    () -> direct(d.distinctKeys(), whole, byKeys, repeated, run(returning)));
        }
        var keyed = new KeysetWrite.Keyed<>(rootEntity.getSimpleName(), d.primaryKey(), d.distinctKeys(),
                (on, run) -> {
                    if (perChunk && deleteMapping().multipleTables()) {
                        checkDeleteFilters(on);
                    }
                    return writeKeySelect(d.primaryKey(), cb, run == null ? d.buildKeySelect(cb, renderOptions)
                            : d.buildKeySelect(cb, renderOptions, run), vendor.providerSupport());
                },
                (on, keys) -> execute(deleteStatement(on, multiTable.isPresent()
                        ? d.buildMultiTableWrite(cb, renderOptions, keys, multiTable.get().opaquePaths())
                        : d.buildWrite(cb, renderOptions, keys, rootTermsOnly)), repeated, returning),
                d.startAfter(), d::modelKey);
        return write(d.persistenceContext(), () -> keyset(keyed, whole, byKeys, d.chunkOptions(), cb, repeated));
    }

    /**
     * The rows a returning write collects, after R-WRT-50's refusals, all before any statement: {@code
     * commitEachChunk()} (MQ1809), the returning query's clauses, which are checked as R-WRT-48 checks them, the
     * factory's ability to return rows for {@code kind} at all (MQ4011), and the returning columns against the
     * written table (MQ1809, D-132). A {@code throughEntities()} write is refused
     * by its own caller, before this.
     */
    private <R> Returning<R> returning(Optional<ChunkOptions> chunk, ModelQuery<E, ?, R> returning,
            WriteStatement kind) {
        refuseKeyGroups(returning, kind.name().toLowerCase(Locale.ROOT) + "Returning(..., returning)");
        if (chunk.map(ChunkOptions::commitsEachChunk).orElse(false)) {
            throw returningRefused(kind, "commitEachChunk()");
        }
        checkWriteOnce(returning, metamodel -> returning.checkReturning(em.getCriteriaBuilder(), renderOptions));
        ReturningShape shape = vendor.profile().returning(kind).orElse(null);
        ReturningSupport support = vendor.providerSupport().flatMap(ProviderSupport::returning).orElse(null);
        if (shape == null) {
            throw cannotReturn(kind,
                    "the vendor profile reports no returning shape for it (VendorProfile#returning)");
        }
        if (support == null) {
            throw cannotReturn(kind, returningSupportAbsence());
        }
        if (!support.rendered(em.getEntityManagerFactory(), rootEntity, shape, kind)) {
            String advice = kind == WriteStatement.DELETE
                    ? ". For a root mapped to more than one table, or soft delete or a separate collection table in "
                            + "the hierarchy, read the rows, then delete."
                    : "";
            throw cannotReturn(kind, "provider " + support.getClass().getName() + " cannot return rows for "
                    + rootEntity.getSimpleName() + " (ReturningSupport#rendered)" + advice);
        }
        List<String> asked = returning.returningPaths();
        List<String> paths = throughIds(asked);
        // A column off the written table is MQ1809 now, not when the statement runs after the flush (D-132)
        support.check(em.getEntityManagerFactory(), rootEntity, paths);
        return new Returning<>(support, rootEntity, returning, asked, paths, shape);
    }

    /**
     * {@code asked}, each root to-one, which {@code checkReturning} accepts only read by its id, as the path to its
     * target's id ({@code referrer.id}), which the provider maps to the foreign-key column (R-WRT-48, R-COL-29). It
     * relies on {@code checkReturning} having run first, which refused every other to-one.
     */
    private List<String> throughIds(List<String> asked) {
        EntityType<E> root = em.getMetamodel().entity(rootEntity);
        return asked.stream().map(path -> path.indexOf('.') < 0
                && root.getAttribute(path) instanceof SingularAttribute<?, ?> toOne && toOne.isAssociation()
                && toOne.getType() instanceof IdentifiableType<?> target
                ? path + "." + target.getId(target.getIdType().getJavaType()).getName() : path).toList();
    }

    /** Both provider answers for writes through this executor (R-VND-13, D-433). */
    ForeignKeyLookup foreignKeys() {
        return new ForeignKeyLookup() {
            @Override
            public Answer answer(Class<?> entity, String toOne) {
                return vendor.providerSupport()
                        .map(support -> switch (support.foreignKeyColumn(em.getEntityManagerFactory(), entity, toOne)) {
                            case LOCAL_COLUMN -> Answer.LOCAL_COLUMN;
                            case TARGET_JOINED -> Answer.TARGET_JOINED;
                            case PARENT_COLUMN -> Answer.PARENT_COLUMN;
                            case JOINS -> Answer.JOINS;
                            case UNKNOWN -> Answer.UNKNOWN;
                        }).orElse(Answer.UNKNOWN);
            }

            @Override
            public Destination destination(Class<?> entity, String path, WriteUse use) {
                return vendor.providerSupport()
                        .map(support -> support.foreignKeyDestination(em.getEntityManagerFactory(), entity, path, use))
                        .orElse(Destination.UNKNOWN);
            }

            @Override
            public KeyAssignment assignment(Class<?> entity, String path) {
                return vendor.providerSupport()
                        .map(support -> support.foreignKeyAssignment(em.getEntityManagerFactory(), entity, path))
                        .orElse(KeyAssignment.UNKNOWN);
            }

            @Override
            public Optional<ForeignKeyMapping> mapping(Class<?> entity, String toOne) {
                return vendor.providerSupport()
                        .flatMap(support -> support.foreignKeyMapping(em.getEntityManagerFactory(), entity, toOne));
            }
        };
    }

    /** The {@code MQ1809} refusal of a returning write of {@code kind} combined with {@code clause} (R-WRT-50). */
    private static ModelQueryDefinitionException returningRefused(WriteStatement kind, String clause) {
        return new ModelQueryDefinitionException(MqCode.MQ1809, kind + " returning cannot combine with " + clause
                + ": the rows of a callback's own writes, or of a committed chunk, are not this statement's");
    }

    /** The {@code MQ4011} refusal of a returning write of {@code kind}, for the reason {@code because} (R-VND-17). */
    private ModelQueryExecutionException cannotReturn(WriteStatement kind, String because) {
        return new ModelQueryExecutionException(MqCode.MQ4011, rootEntity.getSimpleName() + ": " + kind
                + " returning cannot run on " + vendor.detectedVendor() + ", because " + because);
    }

    /** Why {@code MQ4011} names for a factory whose provider offers no {@link ReturningSupport}. */
    private String returningSupportAbsence() {
        return vendor.providerSupport()
                .map(support -> "provider " + support.getClass().getName() + " has no ReturningSupport "
                        + "(ProviderSupport#returning())")
                .orElse("no ProviderSupport serves this factory; add a ProviderSupport for its provider "
                        + "(model-query-hibernate for Hibernate)");
    }

    /**
     * The rows one returning write's statements returned, concatenated in statement order, and the models they map to
     * (R-WRT-50). The provider runs each statement and decides its column order; the executor holds the paths it asked
     * for and maps every row back by path, as R-WRT-48's returning query maps a row.
     */
    private static final class Returning<R> {

        private final ReturningSupport support;
        private final Class<?> entity;
        private final ModelQuery<?, ?, R> query;
        private final List<String> paths;
        private final Map<String, Integer> indexes = new HashMap<>();
        private final ReturningShape shape;
        private final List<Object[]> rows = new ArrayList<>();

        /**
         * {@code paths} are the provider's, each in place of the query's path at its index in {@code asked}, by which
         * a row maps back (R-COL-29).
         */
        Returning(ReturningSupport support, Class<?> entity, ModelQuery<?, ?, R> query, List<String> asked,
                List<String> paths, ReturningShape shape) {
            this.support = support;
            this.entity = entity;
            this.query = query;
            this.paths = paths;
            this.shape = shape;
            for (int p = 0; p < asked.size(); p++) {
                indexes.putIfAbsent(asked.get(p), p);
            }
        }

        /** The rows {@code statement} changed, through the provider, counted for the write's own totals. */
        long run(Query statement) {
            List<Object[]> returned = support.rows(statement, entity, paths, shape);
            rows.addAll(returned);
            return returned.size();
        }

        /** The models of every row collected so far, one per row, in the statements' order, handed off (R-INS-18). */
        List<R> models() {
            List<R> models = new ArrayList<>(rows.size());
            List<Loaded<R>> loaded = observing() ? new ArrayList<>(rows.size()) : null;
            for (Object[] values : rows) {
                Row row = query.returningRow(path -> value(path, values));
                R model = query.mapReturning(row);
                models.add(model);
                if (loaded != null) {
                    loaded.add(new Loaded<>(model, row));
                }
            }
            return List.copyOf(loaded == null ? models : handOff(query, null, models, loaded));
        }

        /**
         * {@code path}'s value in {@code row}.
         *
         * @throws IllegalStateException for a path the returning query did not ask the provider for
         */
        private Object value(String path, Object[] row) {
            Integer index = indexes.get(path);
            if (index == null) {
                throw new IllegalStateException(path + " is not among the returning paths " + paths);
            }
            return row[index];
        }
    }

    @Override
    public long insert(ModelInsert<E, ?> i) {
        Objects.requireNonNull(i, "i");
        return insert(i, null);
    }

    /** {@link #insert(ModelInsert)}, collecting the written rows into {@code returning} when it is given (R-WRT-50). */
    private long insert(ModelInsert<E, ?> i, Returning<?> returning) {
        checkTreats(i);
        InsertSupport support = insertSupport(i);
        WriteAssignments assignments = writeAssignments();
        Map<String, Function<CriteriaBuilder, Expression<?>>> computed = checkInsertOnce(i, support, assignments);
        requireTransaction("a bulk insert", i.chunkOptions());
        if (i.sourceEntity().isPresent()) {
            return insertSelect(i, support, assignments, returning);
        }
        return insertValues(i, support, null, assignments, computed, returning);
    }

    /**
     * Runs an insert-select: its source select built as the read path builds it, then written as one statement, or
     * with {@code chunked} key-first over the distinct source-root ids, so each source row is read once; the
     * persistence context is flushed before and cleared after, as for any bulk write (R-WRT-27, R-WRT-28, R-WRT-38).
     * The write assignments the definition leaves are selected as constants after its own (R-WRT-49).
     */
    private long insertSelect(ModelInsert<E, ?> i, InsertSupport support, WriteAssignments assignments,
            Returning<?> returning) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        List<String> attributes = i.selectedAttributes(em.getMetamodel());
        Map<String, Object> constants = i.selectParameters(em.getMetamodel());
        List<WriteAssignments.Written> added = assignments.execution().values(WriteKind.INSERT, attributes);
        if (!added.isEmpty()) {
            attributes = new ArrayList<>(attributes);
            constants = new LinkedHashMap<>(constants);
            for (int a = 0; a < added.size(); a++) {
                attributes.add(added.get(a).path());
                constants.put(ASSIGNED + a, added.get(a).value());
            }
        }
        List<String> inserted = attributes;
        Metamodel metamodel = em.getMetamodel();
        BuiltQuery<?> select = checkedJoins(i.buildSelect(cb, renderOptions, metamodel));
        Map<String, Object> bound = asParameterTypes(constants, select.query());
        int repeated = select.joins().repeatedExpressionBinds();
        // The select's Expr.value parameters bind on the statement too (R-COL-26).
        InsertStatement statement = (on, built, source) -> {
            Query insert = support.insertSelect(on, rootEntity, inserted, source, bound);
            bindValues(insert, built.joins(), source.getParameters());
            return insert;
        };
        CriteriaQuery<Tuple> wholeSource = selecting(select.query(), cb, added);
        Supplier<Query> whole = () -> statement.apply(em, select, wholeSource);
        logWrite("insert", i, i.chunkOptions(), false);
        if (i.chunkOptions().isEmpty()) {
            return write(i.persistenceContext(), () -> execute(whole.get(), repeated, returning));
        }
        PrimaryKey<Object, ?> key = i.sourceKey(metamodel);
        BiFunction<EntityManager, List<Object>, Query> byKeys = (on, keys) -> {
            BuiltQuery<?> chunk = checkedJoins(i.buildSelect(cb, renderOptions, metamodel, key, keys));
            return statement.apply(on, chunk, selecting(chunk.query(), cb, added));
        };
        // The source keys are attribute values of plain id columns, which is what the exception reports (R-WRT-32).
        var keyed = new KeysetWrite.Keyed<>(rootEntity.getSimpleName(), key, Optional.empty(),
                (on, run) -> i.buildKeySelect(cb, renderOptions, key),
                (on, keys) -> execute(byKeys.apply(on, keys), repeated, returning), Optional.empty(),
                sourceKey -> sourceKey);
        return write(i.persistenceContext(), () -> keyset(keyed, whole, keys -> byKeys.apply(em, keys),
                i.chunkOptions(), cb, repeated));
    }

    /** An insert-select statement over a built select and its source query. */
    @FunctionalInterface
    private interface InsertStatement {
        Query apply(EntityManager on, BuiltQuery<?> built, CriteriaQuery<Tuple> source);
    }

    /**
     * {@code constants} with each plain {@code java.util.Date} made the {@code java.sql} type its parameter in
     * {@code select} is typed as, which a provider may require of the value it binds (Hibernate 7 does, D-122).
     */
    private static Map<String, Object> asParameterTypes(Map<String, Object> constants, CriteriaQuery<?> select) {
        var bound = new LinkedHashMap<>(constants);
        for (ParameterExpression<?> parameter : select.getParameters()) {
            if (bound.get(parameter.getName()) instanceof Date date) {
                bound.put(parameter.getName(), StoredDates.asStored(date, parameter.getParameterType()));
            }
        }
        return bound;
    }

    /**
     * {@code source}, a new source select, selecting each of {@code added} last, as a parameter named after its index,
     * not a literal, which a provider may inline (R-WRT-14, R-WRT-49).
     */
    private static CriteriaQuery<Tuple> selecting(CriteriaQuery<Tuple> source, CriteriaBuilder cb,
            List<WriteAssignments.Written> added) {
        if (added.isEmpty()) {
            return source;
        }
        Selection<?> own = source.getSelection();
        var selected = new ArrayList<Selection<?>>(own.isCompoundSelection() ? own.getCompoundSelectionItems()
                : List.of(own));
        for (int a = 0; a < added.size(); a++) {
            selected.add(cb.parameter(added.get(a).type(), ASSIGNED + a));
        }
        return source.multiselect(selected);
    }

    @Override
    public <K> List<K> insertReturningKeys(ValuesInsert<E, K, ?> i) {
        Objects.requireNonNull(i, "i");
        checkTreats(i);
        i.checkKeysReturnable();
        InsertSupport support = insertSupport(i);
        WriteAssignments assignments = writeAssignments();
        Map<String, Function<CriteriaBuilder, Expression<?>>> computed = checkInsertOnce(i, support, assignments);
        InsertChecks.checkKeysGenerated(i, insertTarget(support).id());
        requireTransaction("a bulk insert", i.chunkOptions());
        var keys = new ArrayList<Object>(i.rowCount());
        insertValues(i, support, keys, assignments, computed, null);
        return keys.stream().map(i.keyType()::cast).toList();
    }

    /**
     * Runs an insert-values: its rows in list order, in statements of the most rows that stay within the bind limit
     * and the profile's {@code VALUES} limit, capped by the chunk size; each in the caller's transaction, or with
     * {@code commitEachChunk()} in its own. A sequence, table or UUID id is drawn from the generator before each
     * statement, written as a value and added to {@code keys} when given. A conflict clause goes in every statement.
     * An empty list runs no SQL, not even the flush; otherwise the persistence context is flushed before and cleared
     * after, as for any bulk write (R-WRT-26, R-WRT-29, R-WRT-32, R-WRT-33, R-WRT-34, R-WRT-38). Each row writes the
     * {@code INSERT} write assignments the definition leaves after its own values, and a {@code doUpdate} the
     * {@code UPDATE} ones, each supplier called once for the whole insert (R-WRT-49). {@code computed} is the
     * definition's computed values, built by {@link #checkInsertOnce} for this execution (R-WRT-53).
     */
    private long insertValues(ModelInsert<E, ?> i, InsertSupport support, List<Object> keys,
            WriteAssignments assignments, Map<String, Function<CriteriaBuilder, Expression<?>>> computed,
            Returning<?> returning) {
        int rows = i.rowCount();
        if (rows == 0) {
            return 0;
        }
        EntityManagerFactory emf = em.getEntityManagerFactory();
        List<String> attributes = new ArrayList<>(i.valueAttributes(em.getMetamodel()));
        // computed: rendered in each row by the provider, binding nothing, so not among the attributes a row fills
        WriteAssignments.Execution execution = assignments.execution();
        List<Object> added = new ArrayList<>();
        var own = new ArrayList<>(attributes);
        own.addAll(computed.keySet());
        for (WriteAssignments.Written written : execution.values(WriteKind.INSERT, own)) {
            attributes.add(written.path());
            added.add(written.value());
        }
        Map<String, Object> updated = Map.of();
        if (conflictUpdates(i)) {
            // Only those the clause does not assign itself, so no other supplier is called
            List<String> paths = assignments.paths(WriteKind.UPDATE);
            if (!paths.isEmpty()) {
                Set<String> set = new HashSet<>(paths);
                i.conflictUpdateAdds(set).forEach(set::remove);
                updated = WriteAssignments.byPath(execution.values(WriteKind.UPDATE, set));
            }
        }
        boolean drawn = InsertChecks.drawsKeys(insertTarget(support).id());
        if (drawn) {
            attributes.add(idAttribute());
        }
        int providerBinds = support.providerBindsPerRow(emf, rootEntity);
        int conflictRepeatedBinds = i.conflictRepeatedBinds(em.getMetamodel(), updated.keySet());
        int perStatement = rowsPerStatement(i, attributes.size() + providerBinds,
                i.conflictBinds(em.getMetamodel(), updated.keySet()));
        Map<String, Object> written = updated;
        ValuesWrite.Statement statement = (on, from, to) -> {
            // A clause per statement: it keeps the parameters of the where it renders for this statement alone.
            InsertConflict<E> clause = i.hasConflict()
                    ? new InsertConflict<>(i, renderOptions, written) : null;
            Optional<ConflictClause<E>> conflict = Optional.ofNullable(clause);
            List<List<Object>> values = i.valueRows(em.getMetamodel(), from, to);
            values.forEach(row -> row.addAll(added));
            if (drawn) {
                List<Object> drawnKeys = support.generateKeys(on, rootEntity, to - from);
                for (int r = 0; r < values.size(); r++) {
                    values.get(r).add(drawnKeys.get(r));
                }
                if (keys != null) {
                    keys.addAll(drawnKeys);
                }
            }
            Query insert = support.insertValues(on, rootEntity, attributes, values, computed, conflict);
            if (clause != null) {
                clause.bind(insert); // the where's values, statement parameters under inline value handling
            }
            return Math.toIntExact(execute(insert, providerBinds * (to - from) + conflictRepeatedBinds, returning));
        };
        boolean perChunk = i.chunkOptions().map(ChunkOptions::commitsEachChunk).orElse(false);
        logWrite("insert", i, i.chunkOptions(), false);
        return write(i.persistenceContext(), () -> new ValuesWrite(rootEntity.getSimpleName(), em,
                perChunk ? chunkTransactions : null).run(rows, perStatement, statement));
    }

    /**
     * The most rows one insert-values statement takes: as many as stay within the bind limit at {@code bindsPerRow}
     * each, the columns, the {@code set} constants, the write assignments, a drawn id and the provider's own binds
     * such as the version seed, once the conflict clause's {@code conflictBinds} are bound, and within the profile's
     * {@code maxValuesRows()}, capped by the chunk size, the given or else the configured one, when chunked; at least
     * one, which {@code execute} refuses with {@code MQ1307} should it alone pass the bind limit (R-WRT-29, R-WRT-49,
     * D-80).
     */
    private int rowsPerStatement(ModelInsert<E, ?> i, int bindsPerRow, int conflictBinds) {
        int free = Math.max(0, renderOptions.maxBindParameters() - conflictBinds);
        int rows = Math.min(free / Math.max(1, bindsPerRow), vendor.profile().maxValuesRows());
        if (i.chunkOptions().isPresent()) {
            rows = Math.min(rows, i.chunkOptions().get().size().orElse(bulkWriteChunkSize));
        }
        return Math.max(1, rows);
    }

    /** The root's one id attribute, which a drawn key is written to: a generated id is never composite (R-WRT-26). */
    private String idAttribute() {
        List<String> ids = em.getMetamodel().entity(rootEntity).getSingularAttributes().stream()
                .filter(SingularAttribute::isId).map(Attribute::getName).toList();
        if (ids.size() != 1) {
            throw new IllegalStateException(rootEntity.getSimpleName() + ": a drawn key needs one id attribute, "
                    + "and the metamodel reports " + ids);
        }
        return ids.get(0);
    }

    @Override
    public <R> R persist(ModelPersist<E, ?, ?> persist, ModelQuery<E, ?, R> returning) {
        try (HandOffObserver.Scope scope = HandOffObserver.installed().openCall()) {
            return persistInCall(persist, returning);
        }
    }

    private <R> R persistInCall(ModelPersist<E, ?, ?> persist, ModelQuery<E, ?, R> returning) {
        Objects.requireNonNull(persist, "persist");
        Objects.requireNonNull(returning, "returning");
        refuseKeyGroups(returning, "persist(persist, returning)");
        // Keyed by the query itself, which the caller holds, so the weak set keeps the entry while it lives
        checkWriteOnce(returning, metamodel -> returning.checkReturning(em.getCriteriaBuilder(), renderOptions));
        // Read from the managed entity, a to-one's id without initializing it: through an INNER join field whose
        // foreign key is null the column is null, where a read would drop the row (R-WRT-48)
        PersistenceUnitUtil util = em.getEntityManagerFactory().getPersistenceUnitUtil();
        EntityType<E> root = em.getMetamodel().entity(rootEntity);
        return persisted(persist, entity -> {
            Row row = returning.returningRow(path -> PersistedEntity.get(util, root, entity, path));
            R model = returning.mapReturning(row);
            return !observing() ? model
                    : handOff(returning, null, Collections.singletonList(model), List.of(new Loaded<>(model, row)))
                            .get(0);
        });
    }

    @Override
    public <K> K persist(ModelPersist<E, K, ?> p) {
        Objects.requireNonNull(p, "p");
        return persisted(p, entity -> p.keyType().cast(em.getEntityManagerFactory().getPersistenceUnitUtil()
                .getIdentifier(entity)));
    }

    /**
     * Writes {@code p}'s row (R-WRT-39) and returns {@code result} of the created entity, called after the flush and
     * before the {@code detach}.
     */
    private <T> T persisted(ModelPersist<E, ?, ?> p, Function<E, T> result) {
        WriteAssignments assignments = writeAssignments();
        checkWriteOnce(p, metamodel -> {
            p.checkMetamodel(metamodel);
            // Only where the provider reports the root's generator: persist works without insert support (R-WRT-39)
            vendor.providerSupport().flatMap(ProviderSupport::inserts).ifPresent(support ->
                    InsertChecks.checkIdNotGenerated(p, insertTarget(support), p.writesId(metamodel)));
        });
        if (!em.isJoinedToTransaction()) {
            throw new ModelQueryExecutionException(MqCode.MQ2501, p + ": persist needs an active transaction, and "
                    + "the EntityManager is not joined to one");
        }
        // The write assignments the definition leaves, set before persist(...), so a @PrePersist setting the same
        // attribute wins (R-WRT-49)
        List<String> attributes = p.attributes();
        List<Object> values = p.attributeValues();
        List<WriteAssignments.Written> added = assignments.execution().values(WriteKind.INSERT, attributes);
        if (!added.isEmpty()) {
            attributes = new ArrayList<>(attributes);
            values = new ArrayList<>(values);
            for (WriteAssignments.Written written : added) {
                attributes.add(written.path());
                values.add(written.value());
            }
        }
        var writtenPaths = new LinkedHashSet<>(attributes);
        includeVersion(writtenPaths);
        checkWriteTraits(WriteGate.Form.PERSIST, writtenPaths);
        E entity = PersistedEntity.create(em, em.getMetamodel().entity(rootEntity), attributes, values);
        LOG.log(DEBUG, () -> "persist " + p);
        em.persist(entity);
        try {
            em.flush();
            return result.apply(entity);
        } finally {
            em.detach(entity);
        }
    }

    /**
     * The {@link InsertSupport} serving this executor's factory, else {@code MQ4009}, before any statement and before
     * the flush (R-VND-14).
     */
    private InsertSupport insertSupport(ModelInsert<E, ?> i) {
        return vendor.providerSupport().flatMap(ProviderSupport::inserts).orElseThrow(() ->
                new ModelQueryConfigurationException(MqCode.MQ4009, i + ": a bulk insert needs the persistence "
                        + "provider's InsertSupport, and no ProviderSupport on the class path supplies one for this "
                        + "EntityManagerFactory; add model-query-hibernate for Hibernate, or use persist(...)"));
    }

    private InsertTarget insertTarget(InsertSupport support) {
        InsertTarget target = insertTarget;
        if (target == null) {
            target = insertTarget = support.target(em.getEntityManagerFactory(), rootEntity);
        }
        return target;
    }

    /**
     * Checks {@code i} the first time it runs on this executor's factory, before any statement: against the metamodel,
     * then against the generator and the mappings {@code support} reports for the root (D-61, R-WRT-26); and on each
     * run, a conflict clause's target and its update's {@code where} against this executor's configuration and
     * profile (R-WRT-34, R-WRT-36), and its arbiter predicate against {@code support} (R-WRT-52, D-132). Returns an
     * insert-values' computed values, built once for this execution, or none for an insert-select (R-WRT-53).
     */
    private Map<String, Function<CriteriaBuilder, Expression<?>>> checkInsertOnce(ModelInsert<E, ?> i,
            InsertSupport support, WriteAssignments assignments) {
        // Each run, as the profile checks below, and before the checks that render a chunked insert-select's source,
        // so a missing sequence renderer is refused as such; then an InsertSupport that would refuse a computed value
        // only once the flush has run (R-WRT-53, R-VND-14, D-132)
        i.checkSequences(renderOptions);
        Map<String, Function<CriteriaBuilder, Expression<?>>> computed = Map.of();
        if (i.sourceEntity().isEmpty()) {
            computed = i.computedValues(em.getMetamodel(), renderOptions);
            InsertChecks.checkComputedRendered(i, computed.keySet(), support, em.getEntityManagerFactory());
        }
        List<String> updated = conflictUpdates(i) ? assignments.paths(WriteKind.UPDATE) : List.of();
        var paths = new LinkedHashSet<>(i.writtenPaths(em.getMetamodel()));
        paths.addAll(assignments.paths(WriteKind.INSERT));
        var conflict = new LinkedHashSet<>(i.conflictPaths(em.getMetamodel()));
        conflict.addAll(updated);
        WriteGate.Form form = i.conflictSkips() ? WriteGate.Form.DO_NOTHING
                : conflictUpdates(i) ? WriteGate.Form.DO_UPDATE
                : i.sourceEntity().isPresent() ? WriteGate.Form.SELECT : WriteGate.Form.VALUES;
        Runnable gate = () -> checkWriteTraits(form, paths, conflict);
        checkWriteOnce(i, metamodel -> {
            EntityManagerFactory emf = em.getEntityManagerFactory();
            i.checkMetamodel(metamodel);
            gate.run();
            InsertChecks.checkTarget(i, insertTarget(support), i.sourceEntity().isPresent(),
                    i.writesId(metamodel));
            // A to-one written by an id its foreign key does not hold (D-422), and one the doUpdate where reads by its
            // id: MQ1004 unless its foreign key renders with no join (D-136)
            i.checkForeignKeys(em.getCriteriaBuilder(), renderOptions, metamodel, foreignKeys());
            if (!i.conflictKeys().isEmpty()) {
                InsertChecks.checkConflict(i, i.conflictKeys(), support.uniqueKeys(emf, rootEntity),
                        !i.conflictSkips() || support.doNothingRendered(emf), i.conflictArbiter().isEmpty());
            }
            if (i.chunkOptions().isPresent() && i.sourceEntity().isPresent()) {
                checkNoOverlap(i, selected(i, metamodel), metamodel);
            }
        }, gate);
        // Each run, not once per factory: the option and the profile are this executor's, and another executor on
        // the same factory may run i too. A form the vendor takes at all is checked before what its key columns mean
        // (R-WRT-52), so a conflict arbiter or a constraint name the profile refuses is refused as such.
        i.conflictConstraint().ifPresent(name ->
                InsertChecks.checkConstraint(i, name, vendor.profile().conflictOnConstraint()));
        if (!i.conflictArbiter().isEmpty()) {
            InsertChecks.checkArbiter(i, vendor.profile().conflictArbiterPredicate());
            // The provider renders the predicate's literals now, not when the statement is built after the flush
            // and a chunked insert-select's key select (INV-5, D-132)
            InsertChecks.checkArbiterRendered(i, support.arbiterRendered(em.getEntityManagerFactory(), rootEntity,
                    i.conflictArbiter()), support);
        }
        if (!i.conflictKeys().isEmpty()) {
            InsertChecks.checkConflictTarget(i, i.conflictKeys(),
                    vendor.profile().conflictTargetHonoured() || i.conflictAnyUniqueKey());
        }
        InsertChecks.checkConflictWhere(i, i.conflictWhereReadsAssigned(em.getMetamodel(), updated,
                foreignKeys()), conflictUpdateWhereOnAssignedColumns,
                vendor.profile().conflictWhereSeesEarlierAssignments());
        i.checkForeignKeyValues(em, insertValueColumns(i), foreignKeyValues().orElse(null));
        return computed;
    }

    private void includeVersion(Set<String> paths) {
        var entity = em.getMetamodel().entity(rootEntity);
        if (entity.hasVersionAttribute()) {
            entity.getSingularAttributes().stream().filter(SingularAttribute::isVersion).findFirst()
                    .ifPresent(a -> paths.add(a.getName()));
        }
    }

    /** Even a cached definition asks once per execution. No provider answer adds no refusal (D-435). */
    private void checkWriteTraits(WriteGate.Form form, Collection<String> paths) {
        checkWriteTraits(form, paths, Set.of());
    }

    private void checkWriteTraits(WriteGate.Form form, Collection<String> paths, Set<String> conflict) {
        vendor.providerSupport()
                .flatMap(provider -> provider.writeTraits(em.getEntityManagerFactory(), rootEntity,
                        Collections.unmodifiableSet(new LinkedHashSet<>(paths)), Collections.unmodifiableSet(conflict)))
                .ifPresent(traits -> WriteGate.check(rootEntity, form, traits));
    }

    /** Whether {@code i} has a {@code doUpdate} clause, which applies the {@code UPDATE} write assignments. */
    private static boolean conflictUpdates(ModelInsert<?, ?> i) {
        return i.hasConflict() && !i.conflictSkips();
    }

    /**
     * The entity types {@code i}'s source select reads through its FROM: the source root, then each entity a
     * {@code map} or {@code where} column joins, at any depth, in join order. A row a chunk writes into any of them
     * could change a later chunk's rows, a to-many join's repeats or its {@code where} (R-WRT-28).
     *
     * @throws ModelQueryDefinitionException {@code MQ1806} when a join goes through a collection table
     */
    private Set<Class<?>> selected(ModelInsert<E, ?> i, Metamodel metamodel) {
        Set<Class<?>> entities = mappedEntities(em);
        var selected = new LinkedHashSet<Class<?>>();
        var froms = new ArrayDeque<From<?, ?>>(i.buildSelect(em.getCriteriaBuilder(), renderOptions, metamodel)
                .query().getRoots());
        while (!froms.isEmpty()) {
            From<?, ?> from = froms.poll();
            Class<?> type = from instanceof Join<?, ?> join ? joinedType(join.getAttribute()) : from.getJavaType();
            if (from instanceof Join<?, ?> join && readsCollectionTable(join.getAttribute())) {
                throw new ModelQueryDefinitionException(MqCode.MQ1806, i + ": a chunked insert-select joins through "
                        + "the collection table of " + join.getAttribute().getName() + ", which the chunked write "
                        + "cannot check for overlap with the target; the unchunked statement is allowed, since the "
                        + "database reads the whole select before it inserts");
            }
            if (entities.contains(type)) {
                selected.add(type);
            }
            froms.addAll(from.getJoins());
        }
        return selected;
    }

    /**
     * Whether a join over {@code attribute} reads a link or collection table, which {@code tablesOf} does not name: a
     * many-to-many, an element collection, or a one-to-many not shown to be a foreign key on the target by
     * {@code mappedBy} or a join column, which is a join table by default.
     */
    private static boolean readsCollectionTable(Attribute<?, ?> attribute) {
        return switch (attribute.getPersistentAttributeType()) {
            case MANY_TO_MANY, ELEMENT_COLLECTION -> true;
            case ONE_TO_MANY -> !isForeignKeyOnTarget(attribute);
            default -> false;
        };
    }

    private record DeleteMapping(boolean multipleTables, Set<String> opaquePaths) {}

    private DeleteMapping deleteMapping() {
        DeleteMapping cached = deleteMapping;
        if (cached == null) {
            var support = vendor.providerSupport();
            var emf = em.getEntityManagerFactory();
            boolean multiple = support.flatMap(provider -> provider.multiTableDelete(emf, rootEntity))
                    .orElseGet(() -> inHierarchy() || hasSecondaryTable(rootEntity)
                            || hasCollectionTables(em.getMetamodel().entity(rootEntity), new HashSet<>()));
            Set<String> opaquePaths = multiple ? support.flatMap(provider -> provider.opaqueReadPaths(emf, rootEntity))
                    .orElseGet(() -> annotatedOpaqueReads(em.getMetamodel().entity(rootEntity))) : Set.of();
            cached = new DeleteMapping(multiple, Set.copyOf(opaquePaths));
            deleteMapping = cached;
        }
        return cached;
    }

    private static boolean hasSecondaryTable(Class<?> type) {
        try {
            return type.getAnnotationsByType(SecondaryTable.class).length > 0;
        } catch (RuntimeException | LinkageError unreadable) {
            return true;
        }
    }

    private static boolean hasJoinTable(Attribute<?, ?> attribute) {
        try {
            return !(attribute.getJavaMember() instanceof AnnotatedElement member)
                    || member.isAnnotationPresent(JoinTable.class);
        } catch (RuntimeException | LinkageError unreadable) {
            return true;
        }
    }

    private static boolean hasCollectionTables(ManagedType<?> type, Set<ManagedType<?>> seen) {
        if (!seen.add(type)) {
            return false;
        }
        for (Attribute<?, ?> attribute : type.getAttributes()) {
            var kind = attribute.getPersistentAttributeType();
            if ((kind == Attribute.PersistentAttributeType.ONE_TO_ONE
                    || kind == Attribute.PersistentAttributeType.MANY_TO_ONE) && hasJoinTable(attribute)) {
                return true;
            }
            if (readsCollectionTable(attribute) || childJoinTable(attribute)) {
                return true;
            }
            if (attribute.getPersistentAttributeType() == Attribute.PersistentAttributeType.EMBEDDED) {
                // A superclass type variable can expose only Object, hiding every collection in the component.
                if (!(attribute instanceof SingularAttribute<?, ?> embedded)
                        || !(embedded.getType() instanceof ManagedType<?> nested) || nested.getAttributes().isEmpty()
                        || hasCollectionTables(nested, seen)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean childJoinTable(Attribute<?, ?> attribute) {
        if (attribute.getPersistentAttributeType() != Attribute.PersistentAttributeType.ONE_TO_MANY
                || !(attribute.getJavaMember() instanceof AnnotatedElement member)) {
            return false;
        }
        OneToMany collection = member.getAnnotation(OneToMany.class);
        if (collection == null || collection.mappedBy().isEmpty()) {
            return false;
        }
        if (!(attribute instanceof PluralAttribute<?, ?, ?> plural)
                || !(plural.getElementType() instanceof ManagedType<?> child)) {
            return true;
        }
        return child.getAttributes().stream().filter(a -> a.getName().equals(collection.mappedBy()))
                .noneMatch(a -> !hasJoinTable(a));
    }

    private static Set<String> annotatedOpaqueReads(ManagedType<?> root) {
        var paths = new HashSet<String>();
        annotatedOpaqueReads(root, "", paths, new HashSet<>());
        return paths;
    }

    private static void annotatedOpaqueReads(ManagedType<?> type, String prefix, Set<String> paths,
            Set<ManagedType<?>> visiting) {
        if (!visiting.add(type)) {
            return;
        }
        for (Attribute<?, ?> attribute : type.getAttributes()) {
            String path = prefix + attribute.getName();
            if (opaqueMember(attribute)) {
                paths.add(path);
            }
            if (attribute.getPersistentAttributeType() == Attribute.PersistentAttributeType.EMBEDDED) {
                if (attribute instanceof SingularAttribute<?, ?> embedded
                        && embedded.getType() instanceof ManagedType<?> nested && !nested.getAttributes().isEmpty()) {
                    annotatedOpaqueReads(nested, path + ".", paths, visiting);
                } else {
                    paths.add(path);
                }
            }
        }
        visiting.remove(type);
    }

    private static boolean opaqueMember(Attribute<?, ?> attribute) {
        try {
            if (!(attribute.getJavaMember() instanceof AnnotatedElement member)) {
                return true;
            }
            return Arrays.stream(member.getAnnotations()).anyMatch(annotation -> switch (
                    annotation.annotationType().getName()) {
                case "org.hibernate.annotations.Formula", "org.hibernate.annotations.JoinFormula",
                        "org.hibernate.annotations.JoinColumnsOrFormulas",
                        "org.hibernate.annotations.JoinColumnOrFormula",
                        "org.hibernate.annotations.ColumnTransformer", "org.hibernate.annotations.ColumnTransformers"
                        -> true;
                default -> false;
            });
        } catch (RuntimeException | LinkageError unreadable) {
            return true;
        }
    }

    private static boolean isForeignKeyOnTarget(Attribute<?, ?> attribute) {
        if (!(attribute.getJavaMember() instanceof AnnotatedElement member)
                || member.isAnnotationPresent(JoinTable.class)) {
            return false;
        }
        OneToMany oneToMany = member.getAnnotation(OneToMany.class);
        return oneToMany != null && !oneToMany.mappedBy().isEmpty()
                || member.isAnnotationPresent(JoinColumn.class) || member.isAnnotationPresent(JoinColumns.class);
    }

    /** The type a join over {@code attribute} reaches: a collection's element, else the attribute's own type. */
    private static Class<?> joinedType(Attribute<?, ?> attribute) {
        return attribute instanceof PluralAttribute<?, ?, ?> plural ? plural.getElementType().getJavaType()
                : ((SingularAttribute<?, ?>) attribute).getType().getJavaType();
    }

    /**
     * Checks that a chunked insert-select's target overlaps none of the {@code selected} entities its source select
     * reads, the source root and every entity it joins: rows a chunk writes could match the next chunk's key select,
     * or change the rows its joins return, and the engine only gets a count back. An entity overlaps the target when
     * they are one entity or one hierarchy, or when the tables the provider names for them intersect, ignoring case;
     * an entity or target whose tables the provider does not name fails closed, since rows written with generated ids
     * above the cursor would otherwise be re-read silently (R-WRT-28, R-VND-13, INV-5).
     *
     * @throws ModelQueryDefinitionException {@code MQ1806} when one overlaps or a table set is unknown
     */
    private void checkNoOverlap(ModelInsert<E, ?> i, Set<Class<?>> selected, Metamodel metamodel) {
        String chunked = i + ": a chunked insert-select";
        String unchunked = "; the unchunked statement is allowed, since the database reads the whole select before "
                + "it inserts";
        EntityManagerFactory emf = em.getEntityManagerFactory();
        ProviderSupport support = vendor.providerSupport().orElseThrow();
        Set<String> targetTables = lowerCase(support.tablesOf(emf, rootEntity));
        for (Class<?> source : selected) {
            if (hierarchyRoot(metamodel, source) == hierarchyRoot(metamodel, rootEntity)) {
                throw new ModelQueryDefinitionException(MqCode.MQ1806, chunked + " reads " + source.getSimpleName()
                        + ", of the target's own entity hierarchy, so a chunk's key select could read the rows an "
                        + "earlier chunk wrote" + unchunked);
            }
            Set<String> sourceTables = lowerCase(support.tablesOf(emf, source));
            if (targetTables.isEmpty() || sourceTables.isEmpty()) {
                throw new ModelQueryDefinitionException(MqCode.MQ1806, chunked + " cannot tell whether "
                        + source.getSimpleName() + " and " + rootEntity.getSimpleName() + " share a table, since the "
                        + "provider names no tables for "
                        + (targetTables.isEmpty() ? rootEntity : source).getSimpleName() + unchunked);
            }
            sourceTables.retainAll(targetTables);
            if (!sourceTables.isEmpty()) {
                throw new ModelQueryDefinitionException(MqCode.MQ1806, chunked + " reads " + source.getSimpleName()
                        + ", which shares the table " + String.join(", ", new TreeSet<>(sourceTables))
                        + " with the target, so a chunk's key select could read the rows an earlier chunk wrote"
                        + unchunked);
            }
        }
    }

    /** The topmost entity type above {@code entity}, itself when it has no entity supertype. */
    private static Class<?> hierarchyRoot(Metamodel metamodel, Class<?> entity) {
        Class<?> top = entity;
        for (IdentifiableType<?> type = metamodel.entity(entity).getSupertype(); type != null;
                type = type.getSupertype()) {
            if (type instanceof EntityType<?> supertype) {
                top = supertype.getJavaType();
            }
        }
        return top;
    }

    /**
     * Whether a write runs key-first: the profile says the database cannot read a write's target table in a
     * sub-query, and the write's rendering would, because the root shares its table hierarchy with another entity, or
     * because a sub-query reads an entity of the root's hierarchy or touching one of its tables ({@code subqueryReads})
     * (R-WRT-11, R-VND-11, D-109). The metamodel shows the hierarchy but not its inheritance strategy, so every
     * hierarchy counts: key-first is always correct, only slower.
     */
    private boolean keyFirst(Supplier<Set<Class<?>>> subqueryReads) {
        if (vendor.profile().targetTableInSubquery()) {
            return false;
        }
        if (inHierarchy()) {
            return true;
        }
        Set<Class<?>> read = subqueryReads.get();
        return read.stream().anyMatch(this::sharesRootHierarchy) || readsRootTable(read);
    }

    private boolean sharesRootHierarchy(Class<?> entity) {
        return entity.isAssignableFrom(rootEntity) || rootEntity.isAssignableFrom(entity);
    }

    /**
     * Whether reading one of {@code entities} touches a table reading the root does, by the tables the provider names,
     * ignoring case; false for an entity whose set or the root's is unknown, so two entities on one table then go
     * undetected (R-VND-13, D-109).
     */
    private boolean readsRootTable(Set<Class<?>> entities) {
        Optional<ProviderSupport> support = vendor.providerSupport();
        if (entities.isEmpty() || support.isEmpty()) {
            return false;
        }
        EntityManagerFactory emf = em.getEntityManagerFactory();
        Set<String> rootTables = lowerCase(support.get().tablesOf(emf, rootEntity));
        return !rootTables.isEmpty() && entities.stream()
                .flatMap(entity -> support.get().tablesOf(emf, entity).stream())
                .anyMatch(table -> rootTables.contains(table.toLowerCase(Locale.ROOT)));
    }

    private static Set<String> lowerCase(Set<String> tables) {
        Set<String> lower = new HashSet<>();
        tables.forEach(table -> lower.add(table.toLowerCase(Locale.ROOT)));
        return lower;
    }

    /** Whether the root has an entity supertype or subtype in the metamodel. */
    private boolean inHierarchy() {
        Metamodel metamodel = em.getMetamodel();
        for (IdentifiableType<?> type = metamodel.entity(rootEntity).getSupertype(); type != null;
                type = type.getSupertype()) {
            if (type instanceof EntityType<?>) {
                return true;
            }
        }
        return mappedEntities(em).stream()
                .anyMatch(type -> type != rootEntity && rootEntity.isAssignableFrom(type));
    }

    /**
     * Throws {@code MQ2501} naming {@code operation}, the write with its article ({@code "a bulk update"}), when
     * {@code em} is not joined to a transaction, before any statement, instead of the provider's
     * {@code TransactionRequiredException} at the end (R-WRT-18). A write whose
     * {@code chunk} options commit each chunk needs no transaction but a {@link ChunkTransactions} that serves the
     * factory, else it throws {@code MQ4004} before any statement, the flush included (R-WRT-19, D-62).
     */
    private void requireTransaction(String operation, Optional<ChunkOptions> chunk) {
        if (chunk.map(ChunkOptions::commitsEachChunk).orElse(false)) {
            requireChunkTransactions(operation);
            return;
        }
        if (!em.isJoinedToTransaction()) {
            throw new ModelQueryExecutionException(MqCode.MQ2501, rootEntity.getSimpleName() + ": " + operation
                    + " needs an active transaction, and the EntityManager is not joined to one");
        }
    }

    private void requireChunkTransactions(String operation) {
        String write = rootEntity.getSimpleName() + ": " + operation + " with commitEachChunk()";
        if (chunkTransactions == null) {
            throw new ModelQueryConfigurationException(MqCode.MQ4004, write + " runs each chunk through a "
                    + "ChunkTransactions, and none is set on ModelQueryConfig.chunkTransactions(...)");
        }
        try {
            chunkTransactions.checkServes(em.getEntityManagerFactory());
        } catch (RuntimeException e) {
            if (e instanceof ModelQueryConfigurationException configuration
                    && configuration.code() == MqCode.MQ4004) {
                throw configuration;
            }
            throw new ModelQueryConfigurationException(MqCode.MQ4004, write + ": the configured "
                    + chunkTransactions.getClass().getName() + " cannot serve this EntityManagerFactory: "
                    + e.getMessage(), e);
        }
    }

    /**
     * Runs one write: flushes the pending entity changes first, so they are written and not overwritten afterwards,
     * then {@code statements}, and returns the rows they affected (R-WRT-15). Afterwards, whether or not it threw,
     * clears the persistence context unless the write's own mode, else the configured one, is {@code KEEP}, and evicts
     * the root from the second-level cache (D-62).
     */
    private long write(Optional<PersistenceContextMode> ownMode, LongSupplier statements) {
        if (em.isJoinedToTransaction()) {
            em.flush();
        }
        try {
            return statements.getAsLong();
        } finally {
            if (ownMode.orElse(persistenceContextMode) == PersistenceContextMode.CLEAR) {
                em.clear();
            }
            em.getEntityManagerFactory().getCache().evict(rootEntity);
        }
    }

    /**
     * The {@code whole} statement, or with {@code keys} the {@code byKeys} statements over runs of the keys sized to
     * the profile's limits, counting each statement's own binds, {@code SET} values included, plus {@code repeated},
     * the values the whole statement's memoised expressions repeat (R-WRT-08, R-COL-19, D-63); returns the summed rows
     * affected.
     */
    private long direct(Optional<List<Object>> keys, Supplier<Query> whole, Function<List<Object>, Query> byKeys,
            int repeated, StatementRun run) {
        if (keys.isEmpty()) {
            return run.run(whole.get(), repeated);
        }
        List<Object> all = keys.get();
        int chunk = all.size() == 1 ? 1 : keyChunkSize(byKeys.apply(all.subList(0, 1)), all.get(0),
                OptionalInt.empty(), repeated);
        long written = 0;
        for (int from = 0; from < all.size(); from += chunk) {
            written += run.run(byKeys.apply(all.subList(from, Math.min(all.size(), from + chunk))), repeated);
        }
        return written;
    }

    /**
     * Runs {@code keyed} through the keyset loop, key-first or chunked: in rounds of the {@code chunk} size, else the
     * configured {@code bulkWriteChunkSize} for a chunked write, else the profile's clamp, always within the clamp;
     * with the keys selected under a lock when the options say {@code lockKeys()}, and each round in a new
     * transaction when they say {@code commitEachChunk()} (R-WRT-11, R-WRT-17, R-WRT-19, D-63). The clamp counts
     * the binds of the {@code whole} statement, or of {@code byKeys} over one key, less that key's, plus the whole
     * statement's memoised expression repeats (R-COL-19): the whole tree's binds are at least those of the root terms
     * the write keeps and of the tree the key select renders, so neither passes the limit.
     */
    private <M> long keyset(KeysetWrite.Keyed<M> keyed, Supplier<Query> whole, Function<List<Object>, Query> byKeys,
            Optional<ChunkOptions> chunk, CriteriaBuilder cb, int repeated) {
        OptionalInt size = chunk.isEmpty() ? OptionalInt.empty()
                : OptionalInt.of(chunk.get().size().orElse(bulkWriteChunkSize));
        return keyset(keyed, whole, byKeys, chunk, size, cb, repeated);
    }

    /** As above, in rounds of {@code size} keys, or of the profile's clamp when empty, always within the clamp. */
    private <M> long keyset(KeysetWrite.Keyed<M> keyed, Supplier<Query> whole, Function<List<Object>, Query> byKeys,
            Optional<ChunkOptions> chunk, OptionalInt size, CriteriaBuilder cb, int repeated) {
        int n = keyed.distinctKeys()
                .map(all -> all.size() == 1 ? 1
                        : keyChunkSize(byKeys.apply(all.subList(0, 1)), all.get(0), size, repeated))
                .orElseGet(() -> keyLimits.clamp(whole.get().getParameters().size() + repeated,
                        keyed.key().columns().size(), size));
        boolean perChunk = chunk.map(ChunkOptions::commitsEachChunk).orElse(false);
        var loop = new KeysetWrite(cb, (on, built, keyset, cursor) ->
                create(rootEntity.getSimpleName(), on, built.query(), keyset, cursor, built.joins()),
                this::timeoutCancellation, em, perChunk ? chunkTransactions : null, vendor.providerSupport());
        // Entity mode always supplies a size, even without explicit chunk options (R-WRT-42).
        return size.isEmpty() ? loop.runKeyFirst(keyed, n)
                : loop.run(keyed, n, chunk.map(ChunkOptions::locksKeys).orElse(false));
    }

    /**
     * The most keys one write statement takes, {@code configured} if any, from {@code oneKey}, the statement over a
     * single key: its binds less the key's own, plus the {@code repeated} the whole statement's memoised expressions
     * add, are the statement's (D-63, R-COL-19).
     */
    private int keyChunkSize(Query oneKey, Object key, OptionalInt configured, int repeated) {
        int keyColumns = key instanceof List<?> components ? components.size() : 1;
        int ownBinds = Math.max(0, oneKey.getParameters().size() + repeated - keyColumns);
        return keyLimits.clamp(ownBinds, keyColumns, configured);
    }

    /** Runs one write statement: the rows it wrote, collected into a returning write's rows when it has some. */
    @FunctionalInterface
    private interface StatementRun {
        long run(Query statement, int repeated);
    }

    /** {@code returning}'s run, else the count-only run every plain write uses (R-WRT-50). */
    private StatementRun run(Returning<?> returning) {
        return returning == null ? this::execute : (statement, repeated) -> execute(statement, repeated, returning);
    }

    /**
     * Runs a write statement within the bind limit, with the configured timeout applied through the profile
     * (R-FLT-09, R-EXE-11). {@code repeated} counts the bind values the statement's memoised expressions repeat beyond
     * what JPA reports (R-COL-19, D-80).
     */
    private int execute(Query statement, int repeated) {
        return Math.toIntExact(execute(statement, repeated, null));
    }

    /**
     * As above. With {@code returning} it hands the statement to the provider instead of calling
     * {@code executeUpdate()}, and counts the rows the provider read back (R-WRT-50); every other write, and every
     * statement of a returning write that carries none, counts the rows it wrote.
     */
    private long execute(Query statement, int repeated, Returning<?> returning) {
        withinBindLimit(rootEntity.getSimpleName(), statement.getParameters().size() + repeated, 0);
        queryTimeout.ifPresent(timeout -> vendor.profile().applyTimeout(statement, timeout));
        LOG.log(TRACE, () -> rootEntity.getSimpleName() + ": statement binds "
                + (statement.getParameters().size() + repeated) + " of " + renderOptions.maxBindParameters());
        long start = System.nanoTime();
        long written;
        try {
            written = returning == null ? statement.executeUpdate() : returning.run(statement);
        } catch (PersistenceException e) {
            throw timeoutCancellation(e);
        }
        traceTimed(rootEntity.getSimpleName(), written + (written == 1 ? " row" : " rows") + " written", start);
        return written;
    }

    /**
     * The configured write assignments that apply to the root, checked the first time per root on this executor's
     * factory, before any statement (R-WRT-49, D-61).
     */
    private WriteAssignments writeAssignments() {
        return WriteAssignments.of(em.getEntityManagerFactory(), em.getMetamodel(), rootEntity,
                config.writeAssignments());
    }

    private void checkTreats(Object definition) {
        if (renderOptions.treatRenderer().isPresent()) {
            TreatChecks.check(definition, renderOptions, em.getMetamodel(), StatementShape.WRITE, false, false);
            return;
        }
        Set<Object> checked = TREATS_CHECKED.computeIfAbsent(em.getEntityManagerFactory(),
                factory -> Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>())));
        synchronized (checked) {
            if (!checked.contains(scanKey(definition))) {
                // Its fetch children's scans too, by the keys they run under, so a child does not scan again.
                TreatChecks.check(definition).forEach(scanned -> checked.add(scanKey(scanned)));
            }
        }
    }

    /** A query's other bindings share its scan, which reads no bound value (D-201); a write is its own key. */
    private static Object scanKey(Object definition) {
        return definition instanceof ModelQuery<?, ?, ?> q ? q.definitionKey() : definition;
    }

    /** Runs {@code check} the first time {@code definition} runs on this executor's factory, before any statement. */
    private void checkWriteOnce(Object definition, Consumer<Metamodel> check) {
        checkWriteOnce(definition, check, () -> {});
    }

    /** On a repeat insert the gate still runs, in place of the checks that surrounded it (R-WRT-54). */
    private void checkWriteOnce(Object definition, Consumer<Metamodel> check, Runnable onRepeat) {
        checkTreats(definition);
        Set<Object> checked = WRITES_CHECKED.computeIfAbsent(em.getEntityManagerFactory(),
                factory -> Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>())));
        if (checked.contains(definition)) {
            onRepeat.run();
        } else {
            check.accept(em.getMetamodel());
            checked.add(definition); // only once it passed, so a check that threw runs again next time
        }
    }

    /**
     * Runs the R-QRY-09 phase check and the R-FCH-02 fetch-plan check the first time any executor runs {@code q}
     * (D-21).
     */
    private <E2> void checkFirstRun(ModelQuery<E2, ?, ?> q) {
        checkFirstRun(q, true);
    }

    /**
     * As {@link #checkFirstRun(ModelQuery)}; without {@code fetchesModels}, as for {@code count}, which loads no
     * children and runs no enricher, a failed fetch-plan check logs a {@code WARNING} instead of throwing
     * {@code MQ1702}, and is not remembered, so the next call that returns models throws it. Returns
     * {@link #checkCount}'s reason to count the groups client-side.
     */
    private <E2> Optional<String> checkFirstRun(ModelQuery<E2, ?, ?> q, boolean fetchesModels) {
        return checkFirstRun(q, fetchesModels, fetchesModels ? StatementShape.CONTENT : StatementShape.COUNT, false,
                false);
    }

    private <E2> Optional<String> checkFirstRun(ModelQuery<E2, ?, ?> q, boolean fetchesModels, StatementShape shape,
            boolean laterPages, boolean withCount) {
        return checkFirstRun(q, fetchesModels, shape, laterPages, withCount, false);
    }

    private <E2> Optional<String> checkFirstRun(ModelQuery<E2, ?, ?> q, boolean fetchesModels, StatementShape shape,
            boolean laterPages, boolean withCount, boolean deferFetchBuilds) {
        // A column-anchored entity join needs no database fact; only one off a joined source needs CTEs (D-197).
        if (q.joinsSource() && !q.entityJoins().isEmpty() && !vendor.profile().sources(SourceFeature.CTE)) {
            throw new ModelQueryConfigurationException(MqCode.MQ4015, rootEntity.getSimpleName()
                    + ": this query joins an entity off a source, and " + vendor.detectedVendor()
                    + " has no CTE support (VendorProfile#sources(SourceFeature.CTE))");
        }
        Optional<String> clientSide = Optional.empty();
        if (renderOptions.treatRenderer().isPresent()) {
            if (shape == StatementShape.COUNT) {
                clientSide = checkCount(q, laterPages, fetchesModels);
            } else {
                TreatChecks.check(q, renderOptions, em.getMetamodel(), shape, laterPages, fetchesModels);
            }
            if (withCount) {
                clientSide = checkCount(q, false, false);
            }
        } else {
            checkTreats(q);
        }
        // An orderedBy copy is covered by the check of its definition, and a query by that of another binding of it,
        // so neither a per-request sort nor a per-request binding repeats it (D-201).
        Object definition = q.definition().definitionKey();
        Set<Object> checked = FIRST_RUN_CHECKED.computeIfAbsent(em.getEntityManagerFactory(),
                factory -> synchronizedWeakSet());
        if (!checked.contains(definition)) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            q.checkPhases(cb, renderOptions);
            try {
                q.checkFetch(cb, renderOptions);
            } catch (ModelQueryDefinitionException e) {
                if (fetchesModels) {
                    throw e;
                }
                LOG.log(System.Logger.Level.WARNING, "count runs, but the fetch plan of the query is invalid, and "
                        + "every call that returns models throws: {0}", e.getMessage());
                return clientSide;
            }
            checked.add(definition); // only once they passed, so a check that threw runs again next time
        }
        if (fetchesModels) {
            // A plan that fills children, join plans or an enricher addresses rows by their keys, which a
            // non-unique source has none of (R-SRC-09). A selection-only plan reads the row itself, so it runs.
            if (q.fetch().filter(plan -> !plan.isSelectionOnly()).isPresent()) {
                refuseNonUniqueSource(q, "a fetch plan with a child, a join plan or an enricher");
            }
            if (!deferFetchBuilds) {
                checkFetchBuilds(q);
            }
        }
        if (!switches.keyGroups()) {
            checkReferenceKeyGroups(q, q.keyGroups().orElse(null));
            if (fetchesModels) {
                q.fetch().ifPresent(this::checkReferenceKeyGroups);
            }
        }
        return clientSide;
    }

    private void checkReferenceKeyGroups(Object definition, KeyGroups<?, ?> groups) {
        if (groups != null && groups.catchAll().isEmpty()) {
            throw new IllegalStateException(definition + ": the always-ungrouped reference needs catch-all bindings "
                    + "from verifyMissing(all) or groupWhen(..., all); assumeInRange() alone is not applicable");
        }
    }

    private void checkReferenceKeyGroups(FetchPlan<?> plan) {
        for (ChildLoad<?, ?> load : plan.childLoads()) {
            checkReferenceKeyGroups(load, load.keyGroups().orElse(null));
            checkReferenceKeyGroups(load.query(), load.query().keyGroups().orElse(null));
            load.query().fetch().ifPresent(this::checkReferenceKeyGroups);
        }
        for (JoinPlan<?, ?> join : plan.joinPlans()) {
            checkReferenceKeyGroups(join.plan());
        }
    }

    /**
     * Checks the sites of {@code q}'s count. A grouped query's count of groups is a {@code GROUPED_COUNT} statement;
     * when that shape is refused and the same sites pass as {@code GROUPED}, the groups are counted client-side and
     * the refusal is returned as the reason. A site refused as {@code GROUPED} too throws its {@code MQ4016}. Decided
     * per call: no verdict is kept (R-EXE-03, R-VND-26, D-159, INV-9).
     */
    private Optional<String> checkCount(ModelQuery<?, ?, ?> q, boolean laterPages, boolean fetchesModels) {
        try {
            TreatChecks.check(q, renderOptions, em.getMetamodel(), StatementShape.COUNT, laterPages, fetchesModels);
            return Optional.empty();
        } catch (ModelQueryConfigurationException e) {
            if (!q.isGrouped() || e.code() != MqCode.MQ4016) {
                throw e;
            }
            TreatChecks.check(q, renderOptions, em.getMetamodel(), StatementShape.GROUPED, laterPages, fetchesModels);
            // The renderer's refusal without its code: the count runs, so no MQ4016 is raised (D-159).
            return Optional.of(e.getMessage().substring(e.code().code().length() + 2));
        }
    }

    /**
     * Whether {@code q}'s statements go to the renderer's preflight: with a renderer, when its own statement or its
     * source's body, inner sources or branches hold a treated node. Without one, no statement is built for it and the
     * renderer is not called (R-VND-26).
     */
    private boolean preflights(ModelQuery<?, ?, ?> q) {
        return renderOptions.treatRenderer().isPresent() && TreatChecks.reachesTreat(q);
    }

    /**
     * Hands {@code query}, a select statement the call runs, to the renderer's preflight, before the call's first
     * statement and after its sites passed {@code refusal}, with the narrowings its build declared ({@code expected},
     * D-157); {@code MQ4016} names the model, the statement, its shape and the renderer's reason. Each call preflights
     * again: no verdict is kept (R-VND-26, INV-9).
     */
    private void preflight(ModelQuery<?, ?, ?> q, String statement, StatementShape shape, BuiltQuery<?> built) {
        preflight(q, statement, shape, built.query(), built.expectedNarrowings());
    }

    private void preflightRead(ModelQuery<?, ?, ?> q, String statement, BuiltQuery<?> built,
            CheckedKeyStatement validation) {
        if (preflights(q)) {
            preflight(q, statement, StatementShape.CONTENT, validation == null ? built.query() : validation.query(),
                    built.expectedNarrowings());
        }
    }

    /** As {@link #preflight(ModelQuery, String, StatementShape, BuiltQuery)}, for {@code query} built by another. */
    private void preflight(ModelQuery<?, ?, ?> q, String statement, StatementShape shape, CriteriaQuery<?> query,
            List<ExpectedNarrowing> expected) {
        // A grouped statement is GROUPED, as its sites are (TreatChecks); the count of its groups is preflighted as
        // GROUPED too, whether the provider builds it or it runs client-side (D-159).
        StatementShape actual = q.isGrouped() ? StatementShape.GROUPED : shape;
        renderOptions.treatRenderer().orElseThrow().preflight(em, query, actual, expected).ifPresent(reason -> {
            throw new ModelQueryConfigurationException(MqCode.MQ4016, q + ": the preflight refuses the " + statement
                    + " (" + actual + " statement): " + reason);
        });
    }

    /** Check while the build still has both roots, before a count, key read or insert can run. */
    private <M> BuiltQuery<M> checkedJoins(BuiltQuery<M> built) {
        built.joins().checkCollectionJoins(root -> vendor.providerSupport()
                .flatMap(provider -> provider.hasRightOrFullJoin(root)).orElse(false));
        return built;
    }

    private enum Seek { AFTER, BEFORE, EXPORT }

    /**
     * Preflights the cursor-predicate shape with the largest bind count. Treat preflight also checks each
     * combination of NULLs at the keys that can hold one (R-VND-26). Page reads replace the order with
     * the keyset's. Exports append the tie-breakers to the query's own order.
     */
    private <M> void preflightLaterPages(ModelQuery<E, ?, M> q, Keyset<M> first, Seek seek, String read,
            int maxRows) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        boolean treat = preflights(q);
        for (var cursors = first.laterPageCursors(cb).iterator(); cursors.hasNext();) {
            Object[] cursor = cursors.next();
            BuiltQuery<M> built = checkedJoins(q.buildQuery(cb, Phase.MODEL, renderOptions));
            Keyset<M> keyset = keyset(q, q.primaryKey().orElseThrow(), built);
            if (seek == Seek.BEFORE) {
                keyset = keyset.reversed();
            }
            Predicate after = keyset.after(cursor, built.joins(), cb).predicate();
            Predicate own = built.query().getRestriction();
            built.query().where(own == null ? after : cb.and(own, after));
            boolean reorder = seek != Seek.EXPORT;
            if (reorder) {
                keyset.applyOrder(built, cb);
                selectKeyJoinGuards(q, built);
            } else {
                keyset.appendOrder(built, cb);
            }
            var validation = keyCheck(q, built, !reorder, OptionalInt.empty(), maxRows);
            if (validation != null) {
                int cursorBinds = keyset.cursorBinds(cursor);
                int binds = keyCheckBinds(validation);
                withinCursorBindLimit(q, binds - cursorBinds, keyset);
                withinBindLimit(q, binds, cursorBinds);
            }
            if (!treat) {
                return;
            }
            long nulls = Arrays.stream(cursor).filter(Objects::isNull).count();
            preflightRead(q, read + ", over a cursor with " + (nulls == 0 ? "no NULL value"
                    : nulls == 1 ? "a NULL value" : nulls + " NULL values"), built, validation);
        }
    }

    /**
     * {@code MQ2212} for a read that identifies one row by the source's key, which a non-unique source has none of
     * (R-SRC-09): {@code byKeys}, {@code one(query, key)}, {@code export}, and a fetch plan that fills children
     * through a child, a join plan or an enricher. Raised at the call, before any statement.
     */
    private <E2> void refuseNonUniqueSource(ModelQuery<E2, ?, ?> q, String read) {
        SourceQuery<?> source = q.source().filter(each -> !each.unique()).orElse(null);
        if (source != null) {
            throw new ModelQueryDefinitionException(MqCode.MQ2212, q + ": " + read + " needs one row per key, and "
                    + "the source it reads has no unique key; list, count, first, stream and offset page read it"
                    + (source.recursive() ? "; use tree(...) for a checked recursive walk" : ""));
        }
    }

    /**
     * Builds each child statement of {@code q}'s fetch plan, through its join plans and the children's own plans, and
     * checks a one-key round of it against the bind limit, before any statement of the call: a child's refusals
     * ({@code MQ1306}, {@code MQ1307}, the {@code MQ15xx} codes) depend on the vendor, and a page that finds no
     * parent never builds its children (R-FCH-02, R-FCH-04, D-138). Once passed, not again on this factory and
     * profile, or on this executor when its render options are overridden.
     */
    private <E2> void checkFetchBuilds(ModelQuery<E2, ?, ?> q) {
        if (q.fetch().isEmpty()) {
            return;
        }
        Object definition = q.definition().definitionKey();
        FetchBuildChecks checks = overriddenFetchBuildsChecked == null ? defaultFetchBuildsChecked()
                : overriddenFetchBuildsChecked;
        Set<Object> checked = keyJoinProofAvailable && em.isJoinedToTransaction()
                ? checks.withProof() : checks.withoutProof();
        var plan = q.fetch().orElseThrow();
        // Keyed by the definition, not the plan: a correlated child's plan is rebound per bind() build (R-FCH-25).
        if (!checked.contains(definition)
                || trustedFetchAudits != null && !trustedFetchAudits.containsKey(definition)) {
            var audits = new ArrayList<TrustedKey>();
            checkBuilds(plan, audits);
            if (trustedFetchAudits != null) {
                // Concurrent first uses may both build. Publish one complete list before marking the plan checked.
                trustedFetchAudits.putIfAbsent(definition, List.copyOf(audits));
            }
            checked.add(definition); // only once it passed, so a check that threw runs again next time
        }
    }

    @Incubating
    private List<TrustedKey> fetchAudits(ModelQuery<?, ?, ?> query) {
        return query == null ? List.of()
                : query.fetch().isEmpty() ? List.of()
                : trustedFetchAudits.getOrDefault(query.definition().definitionKey(), List.of());
    }

    private FetchBuildChecks defaultFetchBuildsChecked() {
        synchronized (FETCH_BUILDS_CHECKED) {
            return FETCH_BUILDS_CHECKED.computeIfAbsent(em.getEntityManagerFactory(),
                    factory -> new WeakHashMap<>()).computeIfAbsent(vendor.profile(),
                    profile -> new FetchBuildChecks());
        }
    }

    private static <T> Set<T> synchronizedWeakSet() {
        return Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    }

    // Outside a transaction child preflight must also succeed with the checks present.
    private record FetchBuildChecks(Set<Object> withProof, Set<Object> withoutProof) {
        private FetchBuildChecks() {
            this(synchronizedWeakSet(), synchronizedWeakSet());
        }
    }

    /** Checks the roots and joins left by R-EXE-16 and the customizer before any parent statement (R-FCH-27). */
    private <C> BuiltQuery<C> checkedChild(ChildLoad<?, C> load) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        if (load.firstPerParent() == 0) {
            return checkedJoins(load.build(cb, renderOptions));
        }
        var child = load.query();
        if (!load.field().isToMany()) {
            throw cannotRank(load, "an Optional child");
        }
        // A SQL partition can merge keys that are distinct in the parent map (D-347, D-376).
        Class<?> keyType = load.field().key().attributeType();
        if (!RANKED_KEY_TYPES.contains(keyType)) {
            throw cannotRank(load, unsafeRankedKey(keyType));
        }
        if (child.source().isPresent() || child.joinsSource()) {
            throw cannotRank(load, "a source model or a source join");
        }
        TreatChecks.check(load); // Includes the correlation even for a direct ChildStatements.run.

        BuiltQuery<C> built = checkedJoins(load.build(cb, renderOptions));
        Set<Join<?, ?>> keyPath = Collections.newSetFromMap(new IdentityHashMap<>());
        var foreignKey = load.field().foreignKey();
        Path<?> key = foreignKey.isPresent()
                ? foreignKey.orElseThrow().path(built.joins())
                : TableField.root(child.rootEntity()).resolve(built.joins());
        for (Path<?> path = key; path != null; path = path.getParentPath()) {
            if (path instanceof Join<?, ?> join) {
                keyPath.add(join);
            }
        }
        var roots = built.query().getRoots();
        if (roots.size() > (load.correlated() ? 2 : 1)) {
            throw cannotRank(load, "an extra root added by the child customizer");
        }
        for (Root<?> root : roots) {
            toManyJoinOutside(root, keyPath).ifPresent(join -> {
                throw cannotRank(load, "a to-many join outside the key path: " + joinName(join));
            });
        }
        if (ranksDistinct(built)) {
            for (var order : child.orderBy()) {
                if (order.nullTestOutsideDistinct(built, cb, configuredNulls())) {
                    throw cannotRank(load, "an order by " + order.column() + " across a collection: its "
                            + (order.nulls() == NullPrecedence.DEFAULT ? "configured default" : "explicit")
                            + " null precedence renders as a separate null test, which SELECT DISTINCT can reject; "
                            + "drop that null precedence, or match the list by a key that crosses no collection");
                }
            }
        }
        if (renderOptions.sourceRenderer().isEmpty()) {
            throw new ModelQueryConfigurationException(MqCode.MQ4014,
                    load + ": firstPerParent needs a provider SourceRenderer");
        }
        if (renderOptions.entityJoinRenderer().map(renderer -> renderer.keyGuardPaddingBinds(built.query()))
                .orElseGet(OptionalInt::empty).isEmpty()) {
            throw new ModelQueryConfigurationException(MqCode.MQ4014,
                    load + ": the provider cannot bound bind padding for a ranked child");
        }
        if (!vendor.profile().sources(SourceFeature.WINDOW)) {
            throw new ModelQueryConfigurationException(MqCode.MQ4015, load + ": firstPerParent needs window "
                    + "support (VendorProfile#sources(SourceFeature.WINDOW)) on " + vendor.detectedVendor());
        }
        return built;
    }

    private static String unsafeRankedKey(Class<?> type) {
        if (type == String.class || type == BigDecimal.class) {
            return "a " + type.getSimpleName() + " parent key";
        }
        if (type == Float.class || type == Double.class) {
            return "a floating-point parent key";
        }
        return "a parent key of type " + type.getSimpleName();
    }

    private static ModelQueryDefinitionException cannotRank(ChildLoad<?, ?> load, String reason) {
        return new ModelQueryDefinitionException(MqCode.MQ1715, load + ": firstPerParent cannot rank " + reason);
    }

    /** {@link #checkFetchBuilds(ModelQuery)} over {@code plan}'s children and join plans. */
    private <M> void checkBuilds(FetchPlan<M> plan, List<TrustedKey> audits) {
        for (ChildLoad<M, ?> load : plan.childLoads()) {
            childExecutor(load).checkChildBuild(load, audits);
        }
        for (ValueLoad<M, ?> load : plan.valueLoads()) {
            checkValueBuild(load);
        }
        for (MapLoad<M, ?, ?> load : plan.mapLoads()) {
            checkMapBuild(load);
        }
        for (JoinPlan<M, ?> join : plan.joinPlans()) {
            checkBuilds(join.plan(), audits);
        }
    }

    /**
     * Builds {@code load}'s statement as {@link #valuesOf} does, which throws {@code MQ1713} for a second collection
     * join, and checks it binds one key within the limit (R-FCH-19, D-247).
     */
    private void checkValueBuild(ValueLoad<?, ?> load) {
        ValueLoad.Statement statement = load.build(em.getCriteriaBuilder(), renderOptions);
        load.requireBindableKeys(statement);
        withinBindLimit(load, valueOwnBinds(load, statement) + 1, 0);
    }

    /** A value statement's own binds, before any key is added, as {@link #childOwnBinds} counts a child's. */
    private int valueOwnBinds(ValueLoad<?, ?> load, ValueLoad.Statement statement) {
        return statementOwnBinds(statement.query(), statement.joins(), load.maxPerParent());
    }

    /**
     * Builds {@code load}'s statement as {@link #mapsOf} does, which throws {@code MQ1713} for a second collection
     * join, and checks it binds one key within the limit (R-FCH-20, D-248).
     */
    private void checkMapBuild(MapLoad<?, ?, ?> load) {
        MapLoad.Statement statement = load.build(em.getCriteriaBuilder(), renderOptions);
        load.requireBindableKeys(statement);
        withinBindLimit(load, mapOwnBinds(load, statement) + 1, 0);
    }

    /** A map statement's own binds, before any key is added, as {@link #childOwnBinds} counts a child's. */
    private int mapOwnBinds(MapLoad<?, ?, ?> load, MapLoad.Statement statement) {
        return statementOwnBinds(statement.query(), statement.joins(), load.maxPerParent());
    }

    private int statementOwnBinds(CriteriaQuery<Tuple> query, JoinContext joins, int maxPerParent) {
        return em.createQuery(query).getParameters().size() + joins.repeatedExpressionBinds()
                + (maxPerParent > 0 ? 1 : 0);
    }

    /**
     * A {@code through} child's statement builds first, so a field whose {@code isElement()} disagrees with its join is
     * {@code MQ1713} before {@code checkFirstRun}, which the flag also decides (D-259).
     */
    private void checkElementFlag(ChildLoad<?, ?> load) {
        if (load.field().through().isPresent()) {
            load.build(em.getCriteriaBuilder(), renderOptions);
        }
    }

    /** Builds {@code load}'s statement as {@link #childrenOf} does and checks it binds one key within the limit. */
    private <M, C> void checkChildBuild(ChildLoad<M, C> load, List<TrustedKey> audits) {
        // Built first, so a field whose isElement() disagrees with its join is refused before anything else (D-259).
        BuiltQuery<C> built = checkedChild(load);
        if (load.field().isElement()) {
            // An element has no entity root for checkFirstRun, but its nested loads still need preflight.
            load.query().fetch().ifPresent(plan -> checkBuilds(plan, audits));
        } else {
            checkFirstRun(load.query()); // the child's own phases and plan, its nested children included
        }
        load.requireBindableKeys(built); // the keys bind after the parent statement ran (R-FLT-08)
        if (load.query().isGrouped() && built.hasKeyJoinChecks()) {
            restrictChildRound(load, built, em.getCriteriaBuilder(), Collections.singletonList(null));
            var validation = childKeyCheck(load, built, 1);
            withinBindLimit(load, keyCheckBinds(validation), 0);
            preflightRead(load.query(), "child load", built, validation);
        } else {
            if (load.firstPerParent() > 0) {
                rankChildRound(load, built, em.getCriteriaBuilder(), List.of(), Map.of(), false);
            } else {
                selectKeyJoinGuards(load.query(), built);
            }
            int ownBinds = em.createQuery(built.query()).getParameters().size() + childExtraBinds(load, built, null);
            withinBindLimit(load, ownBinds + childKeyBinds(load), 0);
        }
        if (trustedFetchAudits != null) {
            // A key group's round may supply bindings unavailable during shape preflight.
            if (load.keyGroups().isEmpty()) {
                audits.addAll(built.trustedKeys());
            }
            audits.addAll(fetchAudits(load.query()));
        }
    }

    private static int childKeyBinds(ChildLoad<?, ?> load) {
        return load.firstPerParent() > 0 ? 2 : 1;
    }

    private static int childBound(ChildLoad<?, ?> load) {
        return load.firstPerParent() > 0 ? load.firstPerParent() : load.maxPerParent();
    }

    // Only the provider's maxResults is clamped to an int. MQ2603 checks the full cap.
    private static long childRowCap(int keyCount, int bound) {
        return (long) keyCount * bound + 1;
    }

    private CheckedKeyStatement childKeyCheck(ChildLoad<?, ?> load, BuiltQuery<?> built, int keyCount) {
        int bound = childBound(load);
        int maxRows = bound <= 0 ? Integer.MAX_VALUE
                : (int) Math.min(childRowCap(keyCount, bound), Integer.MAX_VALUE);
        return keyCheck(load, built, load.query().isGrouped(), OptionalInt.empty(), maxRows);
    }

    private static int childExtraBinds(ChildLoad<?, ?> load, BuiltQuery<?> built, CheckedKeyStatement validation) {
        // The wrapper includes bounds in its criteria. Otherwise reserve a bind for the provider's LIMIT.
        return validation == null ? built.joins().repeatedExpressionBinds() + (childBound(load) > 0 ? 1 : 0)
                : validation.repeatedBinds();
    }

    // ---- page content

    /**
     * The rows of a page, mapped, before its fetch plan runs; {@code batch} is the step-2 batch of a primary-key-first
     * page, which {@code page} sized before any statement.
     */
    private <M> List<Loaded<M>> fetch(ModelQuery<E, ?, M> q, int offset, int maxRows, int batch) {
        return fetch(q, offset, maxRows, batch, false, null, null);
    }

    /**
     * As {@link #fetch(ModelQuery, int, int, int)}; {@code everyColumn} closes the order with every selected column,
     * which an offset page over a non-unique source does (R-SRC-09). {@code first}, when set, is the page's first
     * statement, which the caller built and preflighted (R-VND-26).
     */
    private <M> List<Loaded<M>> fetch(ModelQuery<E, ?, M> q, int offset, int maxRows, int batch,
            boolean everyColumn, BuiltQuery<M> first, CheckedKeyStatement validation) {
        if (twoStep(q, offset)) {
            PrimaryKey<M, ?> key = q.primaryKey().orElseThrow(); // primaryKeyFirst(...) needs one (MQ1201)
            // Read the page's keys in the stable order, then their rows: the same rows as the one-step page, a key
            // read twice through a customizer's to-many join, or one R-EXE-16 leaves in the statement, included.
            List<Object> keys = readKeys(q, key, first != null ? first : keyQuery(q), offset, maxRows, null);
            boolean uniqueParents = q.fetch().filter(DefaultModelQueryExecutor::hasFetchWork).isPresent();
            return readByKeys(q, key, keys, batch, uniqueParents, true);
        }
        BuiltQuery<M> built = first != null ? first : offsetPage(q, everyColumn);
        TypedQuery<Tuple> query = window(q, built, validation, offset, maxRows);
        return mapAll(q, offset, built, query, validation);
    }

    // Reads the window inside mapAll: the TCK's differential hooks tell the mapping paths apart by this frame.
    private <M> List<Loaded<M>> mapAll(ModelQuery<E, ?, M> q, int offset, BuiltQuery<M> built,
            TypedQuery<Tuple> query, CheckedKeyStatement validation) {
        return mapOffsetWindow(q, offset, built, rows(q, built, query, validation));
    }

    private <M> List<Loaded<M>> mapOffsetWindow(ModelQuery<E, ?, M> q, int offset, BuiltQuery<M> built,
            List<Tuple> tuples) {
        RowSelection selection = mappingSelection(q, built);
        if (!switches.primaryKeyFirst() && primaryKeyFirst(q, offset)) {
            // Step 1 checks the whole window before mapping, including NO_COUNT's probe row (R-QA-14).
            PrimaryKey<M, ?> key = q.primaryKey().orElseThrow(); // primaryKeyFirst(...) needs one (MQ1201)
            for (Tuple tuple : tuples) {
                Keys.keyOf(q, key, selection.row(tuple));
            }
        }
        return mapAll(built, selection, tuples);
    }

    /** An offset page's one-step statement, in the stable order (R-PAG-01, R-SRC-09). */
    private <M> BuiltQuery<M> offsetPage(ModelQuery<E, ?, M> q, boolean everyColumn) {
        BuiltQuery<M> built = checkedJoins(q.buildQuery(em.getCriteriaBuilder(), Phase.MODEL, renderOptions));
        appendStableOrder(q, built, everyColumn, "an offset page");
        return built;
    }

    /** Bounded flat reads add their guard after customizers and any other projection changes (R-SRC-27). */
    private static <M> boolean selectKeyJoinGuards(ModelQuery<?, ?, M> q, BuiltQuery<M> built) {
        return !q.isGrouped() && built.selectKeyJoinGuards(q.primaryKey().map(PrimaryKey::columns).orElseGet(List::of));
    }

    /**
     * Preflights step 2 of a primary-key-first read from {@code byKeys}, its {@code MODEL_BY_KEYS} statement as built
     * to size the batch, which it then orders as each step-2 statement is. Each step-2 statement adds the batch's
     * {@code IN} over the primary key, whose columns the order already reads (R-PAG-07, R-VND-26).
     */
    private <M> void preflightRowsByKeys(ModelQuery<E, ?, M> q, BuiltQuery<M> byKeys) {
        if (preflights(q)) {
            appendStableOrder(q, byKeys);
            preflight(q, "primary-key-first page's rows", StatementShape.CONTENT, byKeys);
        }
    }

    /**
     * Offset pages of an order with ties overlap or skip rows, so the primary key (the group keys of a grouped query)
     * closes the order (api/11 §5, R-PAG-01, R-PAG-11).
     */
    private <E2, M> void appendStableOrder(ModelQuery<E2, ?, M> q, BuiltQuery<M> built) {
        appendStableOrder(q, built, false, "");
    }

    /**
     * As {@link #appendStableOrder(ModelQuery, BuiltQuery)}, with every selected outer column appended after the key
     * when {@code everyColumn} is set: the key of a non-unique source can't break ties, so two rows equal in every
     * column would otherwise swap between the statements of two offset pages, or of two {@code first} calls
     * (R-SRC-09, R-EXE-12). {@code read} names the read in a refusal.
     *
     * @throws ModelQueryDefinitionException {@code MQ2212} for a selected column that can't be ordered
     */
    private <E2, M> void appendStableOrder(ModelQuery<E2, ?, M> q, BuiltQuery<M> built, boolean everyColumn,
            String read) {
        List<SelectField<M, ?>> closing = new ArrayList<>(tieBreakers(q));
        if (everyColumn) {
            for (SelectField<M, ?> column : q.select().fields()) {
                if (!orderable(column)) {
                    if (unkeyedTree(q)) {
                        throw new ModelQueryDefinitionException(MqCode.MQ2212, q + ": the query has no primary key, "
                                + "so every selected column closes the order of " + read + ", and the selected "
                                + "column '" + column.name() + "' can't be ordered; deselect it or declare "
                                + ".primaryKey(...) on the query");
                    }
                    throw new ModelQueryDefinitionException(MqCode.MQ2212, q + ": the source has no unique key, so "
                            + "every selected column closes the order of " + read + ", and the selected column '"
                            + column.name() + "' can't be ordered; deselect it or make the source unique"
                            + (q.source().orElseThrow().recursive() ? ", or use tree(...)" : ""));
                }
                if (!closing.contains(column)) {
                    closing.add(column);
                }
            }
        }
        List<Order> orders = null;
        for (SelectField<M, ?> column : closing) {
            if (!isOrdered(q, column)) {
                if (orders == null) {
                    orders = new ArrayList<>(built.query().getOrderList());
                }
                orders.add(em.getCriteriaBuilder().asc(column.expression(built.joins())));
            }
        }
        if (orders != null) {
            built.query().orderBy(orders);
        }
    }

    /** The columns that close a stable order: the primary key, or the group keys of a grouped query (R-PAG-01). */
    private static <M> List<? extends SelectField<M, ?>> tieBreakers(ModelQuery<?, ?, M> q) {
        return q.isGrouped()
                ? q.groupBy()
                : q.primaryKey().<List<? extends SelectField<M, ?>>>map(key -> key.columns()).orElse(List.of());
    }

    /**
     * Whether {@code column} can order. A column of a LOB or JSON type can't: its Java type has no natural order,
     * which {@code byte[]} and the JSON node types both lack (R-SRC-09). DECIDE: the database type is not read here,
     * so a {@code String}-mapped JSON column stays orderable.
     */
    private static boolean orderable(SelectField<?, ?> column) {
        return !(column instanceof ColumnField<?, ?, ?> named)
                || Comparable.class.isAssignableFrom(named.type());
    }

    /**
     * Whether an offset page and {@code first} order by every selected column: a non-unique source, or an ungrouped
     * source query with no primary key, over a {@code tree(...)}, which has no declared key to close the order
     * (R-PAG-01, R-SRC-09).
     */
    private static boolean needsEveryColumn(ModelQuery<?, ?, ?> q) {
        return nonUniqueSource(q) || unkeyedTree(q);
    }

    /** Whether {@code q} is an ungrouped query over a {@code tree(...)} with no primary key of its own (R-SRC-09). */
    private static boolean unkeyedTree(ModelQuery<?, ?, ?> q) {
        return !q.isGrouped() && q.primaryKey().isEmpty() && q.source().filter(SourceQuery::tree).isPresent();
    }

    /** Whether {@code q} reads a source whose rows have no unique key (R-SRC-09). */
    private static boolean nonUniqueSource(ModelQuery<?, ?, ?> q) {
        return q.source().filter(source -> !source.unique()).isPresent();
    }

    private <M> Keyset<M> keyset(ModelQuery<?, ?, M> q, PrimaryKey<M, ?> key, BuiltQuery<?> built) {
        return Keyset.of(q, key, vendor.profile().defaultAscendingNullOrdering(), providerNulls, keysetNullKeys,
                q.source().isPresent() ? Set.of() : provenNonNullKeys(key, built, vendor.providerSupport()));
    }

    /**
     * A RIGHT or FULL join can add rows without a root to update or delete. Exclude them before the limit so they
     * cannot take a chunk slot. Keep partly null keys for MQ2201. An insert-select can project an added row, so
     * its source key select skips this guard (D-425). Hibernate's entity joins can be hidden from {@code getJoins()},
     * so the check also consults the provider.
     */
    static <M> BuiltQuery<M> writeKeySelect(PrimaryKey<M, ?> key, CriteriaBuilder cb, BuiltQuery<M> built,
            Optional<ProviderSupport> provider) {
        if (nullsRoot(built, provider)) {
            restrictToKeys(built, cb, cb.or(key.columns().stream()
                    .map(column -> cb.isNotNull(column.expression(built.joins()))).toArray(Predicate[]::new)));
        }
        return built;
    }

    /** A sibling RIGHT or FULL join can null even an INNER entity join whose path ends before the root (D-306). */
    static <M> Set<ColumnField<M, ?, ?>> provenNonNullKeys(PrimaryKey<M, ?> key, BuiltQuery<?> built,
            Optional<ProviderSupport> provider) {
        var candidates = idCandidates(key, built.joins());
        if (candidates.isEmpty()) {
            return Set.of();
        }
        Set<FetchParent<?, ?>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var root : built.query().getRoots()) {
            if (hasRightOrFullJoin(root, seen)
                    || provider.flatMap(support -> support.hasRightOrFullJoin(root))
                            .orElse(built.joins().hasCustomCriteria())) {
                return Set.of();
            }
        }
        return candidates;
    }

    /** Only an id path can qualify. Optionality and primitive types do not prove a tuple value non-null (D-35). */
    static <M> Set<ColumnField<M, ?, ?>> idCandidates(PrimaryKey<M, ?> key, JoinContext joins) {
        Set<ColumnField<M, ?, ?>> proven = new HashSet<>();
        for (ColumnField<M, ?, ?> column : key.columns()) {
            Path<?> path = column.path(joins);
            if (path.getModel() instanceof SingularAttribute<?, ?> attribute
                    && (attribute.isId() || embeddedIdComponent(path))
                    && !hasNullableParent(path, joins, true)) {
                proven.add(column);
            }
        }
        return proven;
    }

    private static boolean embeddedIdComponent(Path<?> path) {
        Path<?> parent = path.getParentPath();
        return parent != null && parent.getModel() instanceof SingularAttribute<?, ?> attribute
                && attribute.isId()
                && attribute.getPersistentAttributeType() == Attribute.PersistentAttributeType.EMBEDDED;
    }

    /**
     * Whether {@code column} can read NULL: false only for a path to an id, a non-optional or a primitive attribute
     * with no outer join, embedded or optional to-one parent, or TREAT above it, so the common key orders plainly and
     * an index can satisfy it. A join is outer when the provider's join type or the statement's record for a joined
     * source or entity join says so, either one sufficing (R-EXE-12).
     */
    static boolean mayBeNull(SelectField<?, ?> column, JoinContext joins) {
        if (!(column.expression(joins) instanceof Path<?> path)
                || !(path.getModel() instanceof SingularAttribute<?, ?> attribute)) {
            return true;
        }
        return hasNullableParent(path, joins, false)
                || !(attribute.isId() || !attribute.isOptional() || attribute.getJavaType().isPrimitive());
    }

    private static boolean hasNullableParent(Path<?> path, JoinContext joins, boolean provingKey) {
        for (Path<?> up = path.getParentPath(); up != null; up = up.getParentPath()) {
            if (up instanceof From<?, ?> node) {
                if (joins.readsThroughOuterJoin(node)) {
                    return true;
                }
                if (provingKey && node instanceof Join<?, ?> join
                        && join.getAttribute() instanceof SingularAttribute<?, ?> association
                        && association.isOptional()) {
                    return true;
                }
            } else if (up.getModel() instanceof SingularAttribute<?, ?> parent && !parent.isId()
                    && (parent.isOptional()
                            || parent.getPersistentAttributeType() == Attribute.PersistentAttributeType.EMBEDDED)) {
                // A NULL embedded component or to-one reads its leaves as NULL, whatever the leaf declares; the
                // metamodel does not say whether a component is always present, so an embedded parent counts.
                return true;
            }
        }
        return false;
    }

    private static boolean hasRightOrFullJoin(FetchParent<?, ?> parent, Set<FetchParent<?, ?>> seen) {
        if (!seen.add(parent)) {
            return false;
        }
        if (parent instanceof From<?, ?> from) {
            for (Join<?, ?> join : from.getJoins()) {
                if (nullsParent(join.getJoinType()) || hasRightOrFullJoin(join, seen)) {
                    return true;
                }
            }
        }
        for (Fetch<?, ?> fetch : parent.getFetches()) {
            if (nullsParent(fetch.getJoinType()) || hasRightOrFullJoin(fetch, seen)) {
                return true;
            }
        }
        return false;
    }

    private static boolean nullsParent(JoinType type) {
        return type != JoinType.INNER && type != JoinType.LEFT;
    }

    /** Whether {@code q}'s own {@code orderBy} already orders by {@code column}. */
    private static <M> boolean isOrdered(ModelQuery<?, ?, M> q, SelectField<M, ?> column) {
        return q.orderBy().stream().map(OrderField::column).anyMatch(column::equals);
    }

    // ---- primary-key-first

    /** Whether a read at {@code offset} goes primary keys first (R-PAG-07); never without {@code primaryKeyFirst}. */
    private static boolean primaryKeyFirst(ModelQuery<?, ?, ?> q, long offset) {
        return q.primaryKeyFirst().map(pkFirst -> offset > pkFirst.offsetThreshold()).orElse(false);
    }

    private boolean twoStep(ModelQuery<?, ?, ?> q, long offset) {
        return switches.primaryKeyFirst() && primaryKeyFirst(q, offset);
    }

    /** The {@code PRIMARY_KEY} statement, in the stable order the one-step read uses (R-PAG-01). */
    private <M> BuiltQuery<M> keyQuery(ModelQuery<E, ?, M> q) {
        BuiltQuery<M> built = checkedJoins(q.buildQuery(em.getCriteriaBuilder(), Phase.PRIMARY_KEY, renderOptions));
        appendStableOrder(q, built);
        return built;
    }

    private <M> TypedQuery<Tuple> window(Object label, BuiltQuery<M> built, CheckedKeyStatement validation,
            int offset, int maxRows) {
        if (validation != null) {
            return create(label, built, validation);
        }
        TypedQuery<Tuple> query = create(label, built);
        query.setFirstResult(offset);
        query.setMaxResults(maxRows);
        return query;
    }

    /** Step 1: the primary keys of {@code maxRows} rows from {@code offset}, in {@code keyQuery}'s order. */
    private <M> List<Object> readKeys(ModelQuery<E, ?, M> q, PrimaryKey<M, ?> key, BuiltQuery<M> keyQuery,
            int offset, int maxRows, CheckedKeyStatement validation) {
        TypedQuery<Tuple> query = window(q, keyQuery, validation, offset, maxRows);
        return keysOf(q, key, keyQuery, rows(q, keyQuery, query, validation));
    }

    /** The primary keys of {@code rows}, step 1's rows of {@code keyQuery}, in order. */
    private static <M> List<Object> keysOf(ModelQuery<?, ?, M> q, PrimaryKey<M, ?> key, BuiltQuery<M> keyQuery,
            List<Tuple> rows) {
        List<Object> keys = new ArrayList<>(rows.size());
        for (Tuple tuple : rows) {
            keys.add(Keys.keyOf(q, key, keyQuery.selection().row(tuple)));
        }
        return keys;
    }

    /**
     * Step 2: the models of {@code keys}, one per position in {@code keys}, in that order. Each statement takes at
     * most {@code batch} keys, with the query's own predicate and order (R-PAG-07, R-PAG-08). {@code IN}
     * keeps neither the step-1 order nor the order across statements, so rows are placed by their key's position. A
     * key whose row no longer matches between the two steps is skipped.
     */
    private <M> List<Loaded<M>> readByKeys(ModelQuery<E, ?, M> q, PrimaryKey<M, ?> key, List<Object> keys,
            int batch, boolean unique, boolean bounded) {
        if (keys.isEmpty()) {
            return List.of();
        }
        CriteriaBuilder cb = em.getCriteriaBuilder();
        // A customizer's to-many join, or one R-EXE-16 leaves in the statement, repeats a key in step 1; its row is
        // read once and placed at every position.
        List<Object> distinct = List.copyOf(new LinkedHashSet<>(keys));
        Map<Object, Found<M>> found = new HashMap<>();
        for (int from = 0; from < distinct.size(); from += batch) {
            List<Object> batchKeys = distinct.subList(from, Math.min(distinct.size(), from + batch));
            BuiltQuery<M> built = checkedJoins(q.buildQuery(cb, Phase.MODEL_BY_KEYS, renderOptions));
            boolean filterOnly = filterOnlyToManyJoin(built).isPresent();
            restrictRowsByKeys(q, key, built, cb, batchKeys);
            if (bounded) {
                selectKeyJoinGuards(q, built);
            }
            var validation = keyCheck(q, built, !bounded, OptionalInt.empty(), Integer.MAX_VALUE);
            var query = validation == null ? create(q, built) : create(q, built, validation);
            RowSelection selection = mappingSelection(q, built);
            for (Tuple tuple : rows(q, built, query, validation)) {
                Row row = selection.row(tuple);
                Object rowKey = Keys.keyOf(q, key, row);
                if (found.putIfAbsent(rowKey, new Found<>(built, row, filterOnly)) != null && unique
                        && !filterOnly) {
                    throw duplicateKey(q, rowKey);
                }
            }
        }
        List<Loaded<M>> models = new ArrayList<>(keys.size());
        for (Object rowKey : keys) {
            Found<M> row = found.get(rowKey);
            if (row != null) {
                // Mapped per position, so afterMap runs once per row.
                models.add(loaded(row.built(), row.row(), row.filterOnly()));
            }
        }
        return models;
    }

    /** A step-2 row, with the statement that read it. */
    private record Found<M>(BuiltQuery<M> built, Row row, boolean filterOnly) {}

    /** A {@code byKeys} row, decoded, with the statement that read it. */
    private record ReadRow<M>(BuiltQuery<M> built, Row row) {}

    /**
     * The most keys one step-2 statement takes: the configured batch size, if any, within the largest power of two
     * that fits the profile's IN-list limit and its bind-parameter limit once the statement's own binds are bound, at
     * one bind per key column (R-PAG-07, D-32, D-80). At least one, so a query that alone passes the bind limit is
     * refused here with {@code MQ1307}, before any statement, as its one-step page would be (D-138). {@code byKeys}
     * is the query's {@code MODEL_BY_KEYS} statement, compiled here without running, so a caller computes it once per
     * {@code page} or {@code export} call, before step 1. Under inline value handling a key column that would not bind
     * is {@code MQ1502} here, before step 1 (R-FLT-08).
     */
    private <M> int keyBatchSize(ModelQuery<E, ?, M> q, PrimaryKey<M, ?> key, BuiltQuery<M> byKeys) {
        return keyBatchSize(q, key, byKeys, null);
    }

    private <M> int keyBatchSize(ModelQuery<E, ?, M> q, PrimaryKey<M, ?> key, BuiltQuery<M> byKeys,
            CheckedKeyStatement validation) {
        key.requireBindable(byKeys.joins());
        // The statement's own binds, the query's values and the customizer's, before any key is added. JPA reports a
        // literal the provider binds as a parameter of the query; one it renders inline takes no bind. A memoised
        // expression used twice reports once, so its repeated renderings are added back (R-COL-19).
        int ownBinds = validation == null
                ? em.createQuery(byKeys.query()).getParameters().size() + byKeys.joins().repeatedExpressionBinds()
                : keyCheckBinds(validation) - key.columns().size(); // the checked sizing probe includes one key
        withinBindLimit(q, ownBinds + key.columns().size(), 0);
        return keyLimits.clamp(ownBinds, key.columns().size(), primaryKeyFirstBatchSize);
    }

    /**
     * Whether {@code q} is eligible for flat-row mapping: it has no fetch plan. Only a fetch plan reads
     * {@link Loaded#row()} or {@link Loaded#filterOnlyToManyJoin()}, so without one the flat path equals the general
     * one, whatever the customizer or the statement's joins (D-184).
     */
    static boolean isFlatEligible(ModelQuery<?, ?, ?> q) {
        return q.fetch().isEmpty();
    }

    /**
     * Maps {@code query}'s tuples directly to models without {@link Loaded} or {@link Row} retention (P-B.2, D-184),
     * unless an observer is installed (R-INS-18).
     * Presizes the list to the materialized result size (exact, never from {@code Limit.of(Integer.MAX_VALUE)}).
     */
    private <M> List<M> mapFlat(ModelQuery<?, ?, M> q, BuiltQuery<M> built, TypedQuery<Tuple> query,
            CheckedKeyStatement validation) {
        List<Tuple> tuples = rows(q, built, query, validation);
        List<M> result = new ArrayList<>(tuples.size());
        // The rows are kept only for an installed observer, to hand off with their models (R-INS-18).
        List<Loaded<M>> loaded = observing() ? new ArrayList<>(tuples.size()) : null;
        for (Tuple tuple : tuples) {
            Row row = built.selection().row(tuple);
            M model = built.map(row);
            result.add(model);
            if (loaded != null) {
                loaded.add(new Loaded<>(model, row));
            }
        }
        return loaded == null ? result : handOff(q, null, result, loaded);
    }

    /** Keep the built query's own selection unmarked for callers mapping without the executor (D-290). */
    private static <M> RowSelection mappingSelection(ModelQuery<?, ?, M> q, BuiltQuery<M> built) {
        RowSelection selection = built.selection();
        return q.fetch().map(selection::withPlan).orElse(selection);
    }

    // As for offset windows, the TCK observes this frame to distinguish the retained mapping path.
    private <M> List<Loaded<M>> mapAll(ModelQuery<?, ?, M> q, BuiltQuery<M> built, TypedQuery<Tuple> query,
            CheckedKeyStatement validation) {
        return mapAll(built, mappingSelection(q, built), rows(q, built, query, validation));
    }

    private static <M> List<Loaded<M>> mapAll(BuiltQuery<M> built, RowSelection selection, List<Tuple> tuples) {
        var models = new ArrayList<Loaded<M>>(tuples.size());
        boolean filterOnly = filterOnlyToManyJoin(built).isPresent();
        for (Tuple tuple : tuples) {
            models.add(loaded(built, selection.row(tuple), filterOnly));
        }
        return models;
    }

    /** Maps fetch rows once, retaining only raw keys needed after mapping (R-FCH-05, R-COL-11). */
    private <M> List<M> mapFetch(ModelQuery<?, ?, M> q, BuiltQuery<M> built, TypedQuery<Tuple> query,
            CheckedKeyStatement validation) {
        List<Tuple> tuples = rows(q, built, query, validation);
        FetchPlan<M> plan = q.fetch().orElseThrow();
        PrimaryKey<M, ?> key = hasFetchWork(plan) ? q.primaryKey().orElse(null) : null;
        var captured = new FetchRows<>(plan, key == null ? List.of() : key.columns(), tuples.size());
        List<M> models = new ArrayList<>(tuples.size());
        RowSelection selection = mappingSelection(q, built);
        for (Tuple tuple : tuples) {
            Row row = selection.row(tuple);
            M model = built.map(row);
            models.add(model);
            captured.append(row, model);
        }
        if (key != null) {
            boolean filterOnly = filterOnlyToManyJoin(built).isPresent();
            Set<Object> seen = new HashSet<>();
            for (int i = 0; i < models.size(); i++) {
                Object rowKey = captured.keyOf(q, key, i);
                if (!filterOnly && !seen.add(rowKey)) {
                    throw duplicateKey(q, rowKey);
                }
            }
        }
        return models.isEmpty() ? models : runCaptured(plan, q.toString(), models, captured);
    }

    private <M> List<M> runCaptured(FetchPlan<M> plan, String owner, List<M> models, FetchRows<?> rows) {
        if (models.isEmpty()) {
            return models;
        }
        for (ChildLoad<M, ?> load : plan.childLoads()) {
            capturedChild(load, rows, models);
        }
        for (ValueLoad<M, ?> load : plan.valueLoads()) {
            capturedValues(load, rows, models);
        }
        for (MapLoad<M, ?, ?> load : plan.mapLoads()) {
            capturedMap(load, rows, models);
        }
        for (int i = 0; i < plan.joinPlans().size(); i++) {
            capturedJoin(plan.joinPlans().get(i), owner, rows, i, models);
        }
        List<M> result = models;
        for (Enricher<M> enricher : plan.enrichers()) {
            result = enricher.enrich(owner, result);
        }
        return result;
    }

    private <M, C> void capturedChild(ChildLoad<M, C> load, FetchRows<?> rows, List<M> models) {
        var executor = childExecutor(load);
        fillCaptured(load, load.field().key(), rows, models, "child",
                keys -> executor.childrenOf(load, load.query(), keys), load.field()::with);
    }

    private <M, V> void capturedValues(ValueLoad<M, V> load, FetchRows<?> rows, List<M> models) {
        fillCaptured(load, load.field().key(), rows, models, "value", keys -> valuesOf(load, keys),
                load.field()::with);
    }

    private <M, K, V> void capturedMap(MapLoad<M, K, V> load, FetchRows<?> rows, List<M> models) {
        fillCaptured(load, load.field().key(), rows, models, "entry", keys -> mapsOf(load, keys),
                load.field()::with);
    }

    private <M, C> void fillCaptured(Object load, ColumnField<?, ?, ?> key, FetchRows<?> rows, List<M> models,
            String noun, Function<List<Object>, Map<Object, C>> fetch, BiFunction<M, C, M> with) {
        if (!rows.isSelected(key)) {
            throw new IllegalStateException(load + ": the parent key " + key + " is not selected, so no " + noun
                    + " can be matched to a parent");
        }
        List<Object> keys = rows.values(key);
        var distinct = new LinkedHashSet<Object>();
        for (Object value : keys) {
            if (value != null) {
                distinct.add(value);
            }
        }
        if (distinct.isEmpty()) {
            LOG.log(DEBUG, () -> noun + " child " + load + ": no key on the page, so no child query");
            return;
        }
        Map<Object, C> found = fetch.apply(List.copyOf(distinct));
        for (int i = 0; i < keys.size(); i++) {
            Object keyValue = keys.get(i);
            C child = keyValue == null ? null : found.get(keyValue);
            if (child != null) {
                models.set(i, with.apply(models.get(i), child));
            }
        }
    }

    private <M, N> void capturedJoin(JoinPlan<M, N> join, String owner, FetchRows<?> rows, int position,
            List<M> models) {
        JoinField<M, N> field = join.field();
        List<Integer> parents = new ArrayList<>();
        List<N> nested = new ArrayList<>();
        for (int i = 0; i < models.size(); i++) {
            Optional<N> present = field.get(models.get(i));
            if (present.isPresent()) {
                parents.add(i);
                nested.add(present.get());
            }
        }
        if (nested.isEmpty()) {
            return;
        }
        List<N> filled = runCaptured(join.plan(), owner + "." + field.name(), nested, rows.joined(position, parents));
        for (int i = 0; i < parents.size(); i++) {
            int parent = parents.get(i);
            models.set(parent, field.with(models.get(parent), filled.get(i)));
        }
    }

    // ---- export

    /** Only a filter-only to-many join can legitimately repeat a root within an export page (R-PAG-26). */
    private static boolean addExportKey(Object label, Set<Object> pageKeys, Object rowKey, boolean strict) {
        boolean added = pageKeys.add(rowKey);
        if (!added && strict) {
            throw duplicateKey(label, rowKey);
        }
        return added;
    }

    /**
     * The export loop of engine/21 §4 in offset mode; {@code built} is already in its stable order, which
     * {@code keyOfRow} identifies a row of: its primary key, or its group key tuple for a grouped query (R-PAG-11),
     * for which {@code key} is {@code null}. A page past the {@code primaryKeyFirst} offset reads its keys first and
     * only the fresh keys' rows (R-PAG-07).
     */
    private <M, S> long exportByOffset(ModelQuery<E, ?, M> q, BuiltQuery<M> built, BuiltQuery<M> byKeys,
            PrimaryKey<M, ?> key,
            Function<Row, Object> keyOfRow, int pageSize, long limit, Function<List<M>, List<S>> pageTransformer,
            Consumer<S> sink) {
        long passed = 0;
        int offset = 0;
        BuiltQuery<M> keyQuery = null;
        int batch = 0;
        if (byKeys != null) {
            // Step 1's statement, and step 2's batch checked against the bind limit, before the first page, so a
            // refused step 2 runs no statement at all; only when the export can pass the offset threshold, so an
            // export that stays within it is not refused for binds it never runs (R-PAG-07, R-PAG-13, D-138).
            keyQuery = keyQuery(q);
            batch = preflightExportRowsByKeys(q, key, byKeys, pageSize);
            // Step 1 has this shape at any nonzero offset.
            var keysCheck = keyCheck(q, keyQuery, true, OptionalInt.of(1), pageSize);
            preflightExport(q, "primary-key-first export page's keys", keyQuery, keysCheck);
        }
        // Every page runs one of these statements, at another offset (R-VND-26).
        var firstCheck = keyCheck(q, built, true, OptionalInt.of(offset), pageSize);
        preflightExport(q, "export page", built, firstCheck);
        RowSelection selection = mappingSelection(q, built);
        // The only state carried from page to page, so memory stays bounded by one page (R-PAG-02, INV-4).
        Set<Object> previousKeys = Set.of();
        while (passed < limit) {
            Set<Object> keys = new HashSet<>();
            List<Loaded<M>> fresh;
            int read;
            if (keyQuery != null && twoStep(q, offset)) {
                // Only an ungrouped query with a primary key gets here (MQ1201, MQ1402); keyQuery is unset only when
                // the limit cannot reach the threshold, where a duplicate-thinned page may still cross it.
                var validation = keyCheck(q, keyQuery, true, OptionalInt.of(offset), pageSize);
                List<Object> pageKeys = readKeys(q, key, keyQuery, offset, pageSize, validation);
                boolean strict = filterOnlyToManyJoin(keyQuery).isEmpty();
                List<Object> freshKeys = new ArrayList<>(pageKeys.size());
                for (Object rowKey : pageKeys) {
                    if (addExportKey(q, keys, rowKey, strict) && !previousKeys.contains(rowKey)) {
                        freshKeys.add(rowKey);
                    }
                }
                // Only the fresh keys' rows are read (R-PAG-07).
                fresh = readByKeys(q, key, freshKeys, batch, true, false);
                read = pageKeys.size();
            } else {
                var validation = offset == 0 ? firstCheck : keyCheck(q, built, true, OptionalInt.of(offset),
                        pageSize);
                var query = window(q, built, validation, offset, pageSize);
                List<Tuple> rows = rows(q, built, query, validation);
                boolean strict = key != null && filterOnlyToManyJoin(built).isEmpty();
                fresh = new ArrayList<>(rows.size());
                for (Tuple tuple : rows) {
                    Row row = selection.row(tuple);
                    Object rowKey = keyOfRow.apply(row);
                    if (key == null) {
                        // Distinct SQL groups can decode to the same key. Keep it only for the next page (R-PAG-11).
                        keys.add(rowKey);
                    } else if (!addExportKey(q, keys, rowKey, strict)) {
                        continue;
                    }
                    if (!previousKeys.contains(rowKey)) {
                        fresh.add(new Loaded<>(built.map(row), row));
                    }
                }
                read = rows.size();
            }
            // After the dedupe, so the plan runs on exactly the rows passed on (R-FCH-09).
            passed = pass(models(q, fresh), passed, limit, pageTransformer, sink);
            if (read < pageSize) {
                break;
            }
            previousKeys = keys;
            if (offset > Integer.MAX_VALUE - read) {
                throw new ModelQueryExecutionException(MqCode.MQ2002, q + ": offset export went past "
                        + Integer.MAX_VALUE + " rows, the largest offset JPA takes; use keyset() for a result this "
                        + "large");
            }
            offset += read;
        }
        return passed;
    }

    /** Preflights the largest Step 2 batch and every possible shorter batch before reading any export page. */
    private <M> int preflightExportRowsByKeys(ModelQuery<E, ?, M> q, PrimaryKey<M, ?> key, BuiltQuery<M> single,
            int pageSize) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        boolean checked = single.hasKeyJoinChecks();
        if (!checked && !preflights(q)) {
            appendStableOrder(q, single);
            return keyBatchSize(q, key, single);
        }
        int uncheckedBatch = checked ? 0 : keyBatchSize(q, key, single);
        Object value = key.columns().size() == 1 ? null : Collections.nCopies(key.columns().size(), null);
        restrictRowsByKeys(q, key, single, cb, Collections.singletonList(value));
        var validation = keyCheck(q, single, true, OptionalInt.empty(), Integer.MAX_VALUE);
        int batch = checked ? keyBatchSize(q, key, single, validation) : uncheckedBatch;
        String statement = "primary-key-first export page's rows";
        preflightExport(q, statement, single, validation);
        for (int count = Math.min(batch, pageSize); count > 1; count--) {
            BuiltQuery<M> rows = checkedJoins(q.buildQuery(cb, Phase.MODEL_BY_KEYS, renderOptions));
            restrictRowsByKeys(q, key, rows, cb, Collections.nCopies(count, value));
            preflightExport(q, statement, rows, keyCheck(q, rows, true, OptionalInt.empty(), Integer.MAX_VALUE));
        }
        return batch;
    }

    private <M> void restrictRowsByKeys(ModelQuery<E, ?, M> q, PrimaryKey<M, ?> key, BuiltQuery<M> built,
            CriteriaBuilder cb, List<Object> keys) {
        restrictToKeys(built, cb, key.in(keys, built.joins(), cb, false));
        appendStableOrder(q, built);
    }

    private static void restrictToKeys(BuiltQuery<?> built, CriteriaBuilder cb, Predicate byKey) {
        Predicate own = built.query().getRestriction();
        built.query().where(own == null ? byKey : cb.and(own, byKey));
    }

    private void preflightExport(ModelQuery<?, ?, ?> q, String statement, BuiltQuery<?> built,
            CheckedKeyStatement validation) {
        if (validation != null) {
            withinBindLimit(q, keyCheckBinds(validation), 0);
        }
        preflightRead(q, statement, built, validation);
    }

    /**
     * The export loop of engine/21 §4 in keyset mode: each page is the rows after the last row of the page before, so
     * no offset is skipped and no page overlaps the last (R-PAG-04, R-PAG-06). {@code first} is the unrestricted first
     * page's statement; each later page is built afresh with the keyset predicate added to the query's own. A page
     * holding a key of the page before throws {@code MQ2205} (R-PAG-14).
     */
    private <M, S> long exportByKeyset(ModelQuery<E, ?, M> q, BuiltQuery<M> first, PrimaryKey<M, ?> key,
            int pageSize, long limit, Function<List<M>, List<S>> pageTransformer, Consumer<S> sink) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        Keyset<M> keyset = keyset(q, key, first);
        long passed = 0;
        BuiltQuery<M> built = first;
        // The last row's keyset values and the page's keys: the only state carried from page to page, bounded by one
        // page (INV-4).
        Object[] cursor = null;
        Set<Object> previousKeys = Set.of();
        keyset.appendOrder(first, cb);
        // Each later page binds a cursor read from the page before: refuse one that can't bind before any page runs.
        keyset.requireBindableCursors(first.joins());
        // The first page, then each later page's shape, before the first page runs (R-VND-26, R-SRC-27).
        var firstCheck = keyCheck(q, first, true, OptionalInt.empty(), pageSize);
        preflightRead(q, "keyset export page", first, firstCheck);
        if (firstCheck != null || preflights(q)) {
            preflightLaterPages(q, keyset, Seek.EXPORT, "later keyset export page", pageSize);
        }
        while (passed < limit) {
            Keyset.Beyond after = null;
            if (cursor != null) {
                built = checkedJoins(q.buildQuery(cb, Phase.MODEL, renderOptions));
                // A predicate or customizer may introduce a join only on this page (D-306).
                keyset = keyset(q, key, built);
                after = keyset.after(cursor, built.joins(), cb);
                Predicate own = built.query().getRestriction();
                built.query().where(own == null ? after.predicate() : cb.and(own, after.predicate()));
                keyset.appendOrder(built, cb);
            }
            var validation = cursor == null ? firstCheck : keyCheck(q, built, true, OptionalInt.empty(), pageSize);
            TypedQuery<Tuple> query;
            if (validation == null) {
                query = create(q, em, built.query(), keyset, cursor, built.joins());
                query.setMaxResults(pageSize);
            } else {
                query = checked(q, bindKeyStatement(built, validation), keyset, cursor, validation.repeatedBinds());
            }
            if (after != null) {
                after.bindTo(query);
            }
            List<Tuple> rows = rows(q, built, query, validation);
            RowSelection selection = mappingSelection(q, built);
            // D-298: validate every cursor before extracting identities.
            List<Row> decoded = rows.stream().map(selection::row).toList();
            for (Row row : decoded) {
                cursor = keyset.cursor(row);
            }
            boolean strict = filterOnlyToManyJoin(built).isEmpty();
            Set<Object> keys = new HashSet<>();
            List<Loaded<M>> fresh = new ArrayList<>(rows.size());
            for (Row row : decoded) {
                Object rowKey = Keys.keyOf(q, key, row);
                if (previousKeys.contains(rowKey)) {
                    // A repeated tie group filling a page would loop forever (R-PAG-14, D-31).
                    throw new ModelQueryExecutionException(MqCode.MQ2205, q + ": a keyset export page repeated a key "
                            + "of the page before: a cursor value did not survive being bound, a row's keyset "
                            + "value changed during the export, or the source has a duplicate key");
                }
                if (addExportKey(q, keys, rowKey, strict)) {
                    fresh.add(new Loaded<>(built.map(row), row));
                }
            }
            passed = pass(models(q, fresh), passed, limit, pageTransformer, sink);
            if (rows.size() < pageSize) {
                break;
            }
            previousKeys = keys;
        }
        return passed;
    }

    /**
     * Passes a page's models to {@code pageTransformer} and its items to {@code sink} until {@code limit}; neither is
     * called for an empty page (R-PAG-09). Returns the items passed so far (R-PAG-10).
     */
    private static <M, S> long pass(List<M> fresh, long passed, long limit,
            Function<List<M>, List<S>> pageTransformer, Consumer<S> sink) {
        if (fresh.isEmpty()) {
            return passed;
        }
        List<S> items = Objects.requireNonNull(pageTransformer.apply(fresh), "pageTransformer result");
        long total = passed;
        for (int i = 0; i < items.size() && total < limit; i++) {
            sink.accept(items.get(i));
            total++;
        }
        return total;
    }

    /**
     * The row's group: its group-by values in {@code groupBy} order, unique per row of a grouped query (R-PAG-11). SQL
     * groups NULLs together, so a NULL is a value of the tuple like any other; a whole-table aggregate's is empty.
     */
    private static <M> GroupKey groupKeyOf(ModelQuery<?, ?, M> q, Row row) {
        List<ScalarField<M, ?>> groupBy = q.groupBy();
        Object[] values = new Object[groupBy.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = row.raw(groupBy.get(i));
        }
        return new GroupKey(values);
    }

    // Separate statements return separate array instances for the same stored value.
    record GroupKey(Object[] values) {
        @Override
        public boolean equals(Object other) {
            return other instanceof GroupKey key && Arrays.deepEquals(values, key.values);
        }

        @Override
        public int hashCode() {
            return Arrays.deepHashCode(values);
        }

        @Override
        public String toString() {
            return Arrays.deepToString(values);
        }
    }

    /**
     * Throws {@code MQ2204} when a column of {@code built}'s selection is read through a to-many join, before any
     * query runs: one primary key then spans several rows, so the stable order is not unique and the boundary dedupe
     * would drop real rows (R-PAG-13). An expression reads every column it is built from, so one of them through a
     * to-many join is refused too (R-COL-17).
     */
    private static void refuseToManySelection(ModelQuery<?, ?, ?> q, BuiltQuery<?> built, String operation) {
        for (SelectField<?, ?> field : built.selection().fields()) {
            boolean expression = field instanceof ExpressionField<?, ?>;
            for (ColumnField<?, ?, ?> column : selectedColumns(field)) {
                Join<?, ?> join = toManyJoin(column, built.joins());
                if (join != null) {
                    throw new ModelQueryExecutionException(MqCode.MQ2204, q + ": " + operation + " "
                            + (expression ? "reads a column of an expression" : "selects a column")
                            + " through the to-many join " + joinName(join) + ", so one primary key spans several "
                            + "rows; select from the child side, or filter with Filters.exists(...)");
                }
            }
        }
    }

    /** {@code join}'s attribute as a message names it: {@code Owner.attribute}. */
    private static String joinName(Join<?, ?> join) {
        Attribute<?, ?> attribute = join.getAttribute();
        return attribute.getDeclaringType().getJavaType().getSimpleName() + "." + attribute.getName();
    }

    /** Whether {@code built}'s selection reads any column through a to-many join (R-PAG-13). */
    private static boolean readsThroughToMany(BuiltQuery<?> built) {
        return !selectedToManyJoins(built).isEmpty();
    }

    /** The to-many joins {@code built}'s selected columns are read through, one per such column (R-PAG-13). */
    private static List<Join<?, ?>> selectedToManyJoins(BuiltQuery<?> built) {
        List<Join<?, ?>> joins = new ArrayList<>();
        for (SelectField<?, ?> field : built.selection().fields()) {
            for (ColumnField<?, ?, ?> column : selectedColumns(field)) {
                Join<?, ?> join = toManyJoin(column, built.joins());
                if (join != null) {
                    joins.add(join);
                }
            }
        }
        return joins;
    }

    /** The columns a selected field reads: a column itself, an expression's operands, or none for an aggregate. */
    @SuppressWarnings("unchecked")
    private static List<ColumnField<?, ?, ?>> selectedColumns(SelectField<?, ?> field) {
        if (field instanceof ColumnField<?, ?, ?> column) {
            return List.of(column);
        }
        if (field instanceof ExpressionField<?, ?> expression) {
            return (List<ColumnField<?, ?, ?>>) (List<?>) expression.columns();
        }
        return List.of();
    }

    /**
     * The nearest to-many join the built statement of {@code joins} reads {@code column} through, or {@code null}
     * (R-PAG-13, R-COL-19). A column it reads through no node, the one of an empty {@code in(...)}, repeats no row
     * (D-407).
     */
    private static Join<?, ?> toManyJoin(ColumnField<?, ?, ?> column, JoinContext joins) {
        return joins.builtNode(column).map(DefaultModelQueryExecutor::toManyJoin).orElse(null);
    }

    /** The nearest to-many join at or above {@code read}, or {@code null}. */
    private static Join<?, ?> toManyJoin(Path<?> read) {
        for (Path<?> path = read; path != null; path = path.getParentPath()) {
            if (path instanceof Join<?, ?> join && join.getAttribute() instanceof PluralAttribute<?, ?, ?>) {
                return join;
            }
        }
        return null;
    }

    /** One comparison per row, within this page only (R-PAG-26). */
    private static void checkAdjacentKeys(Object label, List<Object> keys) {
        for (int i = 1; i < keys.size(); i++) {
            if (Objects.equals(keys.get(i - 1), keys.get(i))) {
                throw duplicateKey(label, keys.get(i));
            }
        }
    }

    private static ModelQueryExecutionException duplicateKey(Object label, Object key) {
        return new ModelQueryExecutionException(MqCode.MQ2213, label + ": more than one row has primary key " + key);
    }

    private static boolean hasFetchWork(FetchPlan<?> plan) {
        return !plan.isSelectionOnly();
    }

    // ---- fetch plans

    /** A mapped row and the row it was read from, whose raw values a child load keys on (R-FCH-05). */
    private record Loaded<M>(M model, Row row, boolean filterOnlyToManyJoin) {
        private Loaded(M model, Row row) {
            this(model, row, false);
        }
    }

    /**
     * {@code row} as a {@link Loaded}. {@code filterOnly} is {@code built}'s
     * {@link #filterOnlyToManyJoin}, constant per query, so a caller computes it once.
     */
    private static <M> Loaded<M> loaded(BuiltQuery<M> built, Row row, boolean filterOnly) {
        return new Loaded<>(built.map(row), row, filterOnly);
    }

    /** The models of {@code rows}, in order. */
    private static <M> List<M> modelsOf(List<Loaded<M>> rows) {
        List<M> models = new ArrayList<>(rows.size());
        rows.forEach(loaded -> models.add(loaded.model()));
        return models;
    }

    /**
     * The models of {@code rows}, in order, with {@code q}'s fetch plan, if any, run once over them: on exactly the
     * rows a call returns or passes on, never on what paging only reads (R-FCH-09).
     */
    private <M> List<M> models(ModelQuery<?, ?, M> q, List<Loaded<M>> rows) {
        Optional<FetchPlan<M>> plan = q.fetch();
        if (plan.isPresent() && !rows.isEmpty()) {
            if (hasFetchWork(plan.get()) && q.primaryKey().isPresent()) {
                PrimaryKey<M, ?> key = q.primaryKey().orElseThrow();
                Set<Object> seen = new HashSet<>();
                for (Loaded<M> loaded : rows) {
                    Object rowKey = Keys.keyOf(q, key, loaded.row());
                    if (!loaded.filterOnlyToManyJoin() && !seen.add(rowKey)) {
                        throw duplicateKey(q, rowKey);
                    }
                }
            }
            return handOff(q, null, run(plan.get(), q.toString(), rows), rows);
        }
        return handOff(q, null, modelsOf(rows), rows);
    }

    /** Whether a {@link HandOffObserver} is installed, so a path that keeps no rows by default keeps them. */
    private static boolean observing() {
        return HandOffObserver.installed() != HandOffObserver.NONE;
    }

    /**
     * Hands {@code models}, after the fetch plan and the enrichers ran, on to the installed {@link HandOffObserver},
     * {@code rows.get(i)} the row {@code models.get(i)} was read from (enrichers keep positions), and returns
     * {@code models}. Every path returning models calls it once per result, and a child load once per load, with
     * {@code child} set; under the default it reads one field and does nothing else (R-INS-18, D-228).
     */
    private static <M> List<M> handOff(ModelQuery<?, ?, M> q, ChildLoad<?, ?> child, List<M> models,
            List<Loaded<M>> rows) {
        HandOffObserver observer = HandOffObserver.installed();
        if (observer != HandOffObserver.NONE && !models.isEmpty()) {
            List<Row> byPosition = new ArrayList<>(rows.size());
            rows.forEach(loaded -> byPosition.add(loaded.row()));
            observer.handedOff(q, Optional.ofNullable(child), Collections.unmodifiableList(models),
                    Collections.unmodifiableList(byPosition));
        }
        return models;
    }

    /**
     * Runs {@code plan} once over {@code rows}, a non-empty page: its children, then its join plans, each running its
     * nested plan whole, then its enrichers in order, so a nested plan's enrichers run before this one's (R-FCH-08).
     * {@code owner} names the plan's model, or its join path, in a message.
     */
    // Select-audit seam (D-241, R-INS-19): the agent instruments this method by name and arity; keep its signature.
    private <M> List<M> run(FetchPlan<M> plan, String owner, List<Loaded<M>> rows) {
        List<M> models = modelsOf(rows);
        for (ChildLoad<M, ?> load : plan.childLoads()) {
            loadChild(load, rows, models);
        }
        for (ValueLoad<M, ?> load : plan.valueLoads()) {
            loadValues(load, rows, models);
        }
        for (MapLoad<M, ?, ?> load : plan.mapLoads()) {
            loadMaps(load, rows, models);
        }
        for (JoinPlan<M, ?> join : plan.joinPlans()) {
            runJoin(join, owner, rows, models);
        }
        List<M> result = models;
        for (Enricher<M> enricher : plan.enrichers()) {
            result = enricher.enrich(owner, result);
        }
        return result;
    }

    /**
     * Runs {@code join}'s nested plan once over the nested models present in {@code models}, one entry per parent,
     * duplicates included, each read from its parent's row under the join, and sets each result back on its parent.
     * A parent whose join found nothing is skipped (R-FCH-07).
     */
    private <M, N> void runJoin(JoinPlan<M, N> join, String owner, List<Loaded<M>> rows, List<M> models) {
        JoinField<M, N> field = join.field();
        List<Integer> parents = new ArrayList<>();
        List<Loaded<N>> nested = new ArrayList<>();
        for (int i = 0; i < models.size(); i++) {
            Optional<N> present = field.get(models.get(i));
            if (present.isPresent()) {
                parents.add(i);
                nested.add(new Loaded<>(present.get(), rows.get(i).row().scoped(field.table())));
            }
        }
        if (nested.isEmpty()) {
            return;
        }
        List<N> filled = run(join.plan(), owner + "." + field.name(), nested);
        for (int k = 0; k < parents.size(); k++) {
            int i = parents.get(k);
            models.set(i, field.with(models.get(i), filled.get(k)));
        }
    }

    /**
     * Loads {@code load}'s children for the distinct non-null keys of {@code rows}, and sets them on the parent at the
     * same position of {@code models}. A parent whose key is null, or that has no child, keeps the empty value it was
     * mapped with (R-FCH-03).
     */
    private <M, C> void loadChild(ChildLoad<M, C> load, List<Loaded<M>> rows, List<M> models) {
        ColumnField<M, ?, ?> key = load.field().key();
        if (!rows.isEmpty() && !rows.get(0).row().isSelected(key)) {
            // raw(...) is null for an unselected column, which would read as "no key" and leave every child empty.
            throw new IllegalStateException(load + ": the parent key " + key + " is not selected, so no child can be "
                    + "matched to a parent");
        }
        Object[] keys = new Object[rows.size()];
        var distinct = new LinkedHashSet<Object>();
        for (int i = 0; i < keys.length; i++) {
            // The attribute value, before any converter, as the child's foreign key is read (R-FCH-05, R-COL-11).
            keys[i] = rows.get(i).row().raw(key);
            if (keys[i] != null) {
                distinct.add(keys[i]);
            }
        }
        if (distinct.isEmpty()) {
            LOG.log(DEBUG, () -> "child " + load + ": no key on the page, so no child query");
            return;
        }
        Map<Object, List<C>> children = childExecutor(load).childrenOf(load, load.query(), List.copyOf(distinct));
        for (int i = 0; i < keys.length; i++) {
            List<C> found = keys[i] == null ? null : children.get(keys[i]);
            if (found != null) {
                models.set(i, load.field().with(models.get(i), found));
            }
        }
    }

    /**
     * Loads {@code load}'s values for the distinct non-null keys of {@code rows}, and sets them on the parent at the
     * same position of {@code models}; a parent whose key is null, or that has no value, keeps the empty value it was
     * mapped with (R-FCH-19). Basic values have no getter, so nothing is handed off (RFC 0027 Part A).
     */
    private <M, V> void loadValues(ValueLoad<M, V> load, List<Loaded<M>> rows, List<M> models) {
        ColumnField<M, ?, ?> key = load.field().key();
        if (!rows.isEmpty() && !rows.get(0).row().isSelected(key)) {
            throw new IllegalStateException(load + ": the parent key " + key + " is not selected, so no value can be "
                    + "matched to a parent");
        }
        Object[] keys = new Object[rows.size()];
        var distinct = new LinkedHashSet<Object>();
        for (int i = 0; i < keys.length; i++) {
            keys[i] = rows.get(i).row().raw(key);
            if (keys[i] != null) {
                distinct.add(keys[i]);
            }
        }
        if (distinct.isEmpty()) {
            LOG.log(DEBUG, () -> "value child " + load + ": no key on the page, so no value query");
            return;
        }
        Map<Object, List<V>> values = valuesOf(load, List.copyOf(distinct));
        for (int i = 0; i < keys.length; i++) {
            List<V> found = keys[i] == null ? null : values.get(keys[i]);
            if (found != null) {
                models.set(i, load.field().with(models.get(i), found));
            }
        }
    }

    /**
     * The values of {@code keys}, by key in row order, every row kept, {@code NULL}s and repeats included (D-247).
     * The keys go in rounds of at most the largest power of two within the profile's limits, as a child's do; with
     * {@code maxPerParent}, a round reads at most keys × n + 1 rows, and a key over the bound is {@code MQ2603}
     * (R-FCH-05, R-FCH-11, R-FCH-19).
     */
    @SuppressWarnings("unchecked")
    private <V> Map<Object, List<V>> valuesOf(ValueLoad<?, V> load, List<Object> keys) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        int size = keyLimits.clamp(valueOwnBinds(load, load.build(cb, renderOptions)), 1, OptionalInt.empty());
        LOG.log(DEBUG, () -> "value child " + load + ": " + keys.size() + (keys.size() == 1 ? " key" : " keys")
                + " in " + chunks(keys.size(), size) + " round(s)");
        Map<Object, List<V>> values = new HashMap<>();
        for (int from = 0; from < keys.size(); from += size) {
            List<Object> roundKeys = keys.subList(from, Math.min(keys.size(), from + size));
            ValueLoad.Statement statement = load.build(cb, renderOptions);
            statement.query().where(load.keyIn(statement, roundKeys));
            TypedQuery<Tuple> query = create(load, em, statement.query(), null, null, statement.joins());
            long cap = (long) roundKeys.size() * load.maxPerParent() + 1;
            if (load.maxPerParent() > 0) {
                query.setMaxResults((int) Math.min(cap, Integer.MAX_VALUE));
            }
            List<Tuple> tuples = rows(load, query);
            Set<Object> wanted = new HashSet<>(roundKeys);
            Map<Object, Integer> read = new HashMap<>();
            for (Tuple tuple : tuples) {
                Object parent = tuple.get(0);
                if (!wanted.contains(parent)) {
                    throw new ModelQueryExecutionException(MqCode.MQ2604, load + ": a value row's "
                            + load.field().key() + " is " + parent + ", which equals none of the " + roundKeys.size()
                            + " keys of the statement that matched it; the column's collation equates values Java "
                            + "tells apart, by case or trailing spaces, so key the parent on a column with a binary "
                            + "collation");
                }
                read.merge(parent, 1, Integer::sum);
                values.computeIfAbsent(parent, k -> new ArrayList<>()).add((V) tuple.get(1));
            }
            if (load.maxPerParent() > 0) {
                checkPerParentBound(load, load.maxPerParent(), "values", roundKeys.size(), tuples.size() >= cap,
                        read);
            }
        }
        return values;
    }

    /**
     * {@code load}'s rows, with their count and time in the trace log (D-95). A value child's statement is rooted at
     * an entity, never a source (MQ3406), so it has no source check to read from its first row (AC-SRC-25).
     */
    private List<Tuple> rows(ValueLoad<?, ?> load, TypedQuery<Tuple> query) {
        Object label = load;
        long start = System.nanoTime();
        List<Tuple> rows;
        try {
            rows = query.getResultList();
        } catch (PersistenceException e) {
            throw timeoutCancellation(e);
        }
        traceTimed(label, rows.size() + (rows.size() == 1 ? " row" : " rows"), start);
        return rows;
    }

    /**
     * {@code MQ2603} when a key of a round read more rows ({@code noun}) than {@code bound}, before a {@code Set} field
     * collapses equal values, or the round read its cap of keys × n + 1 rows (R-FCH-11, D-247, D-248).
     */
    private static void checkPerParentBound(Object load, int bound, String noun, int keys, boolean capped,
            Map<Object, Integer> read) {
        Object most = null;
        for (Map.Entry<Object, Integer> entry : read.entrySet()) {
            if (most == null || entry.getValue() > read.get(most)) {
                most = entry.getKey();
            }
        }
        if (most != null && read.get(most) > bound) {
            throw new ModelQueryExecutionException(MqCode.MQ2603, load + ": key " + most + " has " + read.get(most)
                    + " " + noun + ", more than maxPerParent(" + bound + "); raise the bound");
        }
        if (capped) {
            throw new ModelQueryExecutionException(MqCode.MQ2603, load + ": a round of " + keys + " keys read its "
                    + "cap of " + keys + " x maxPerParent(" + bound + ") + 1 rows; raise the bound");
        }
    }

    /**
     * {@code load}'s statement of {@code keys} in one run, for the portability dry run, as {@link #runChildLoad} runs
     * a child's: the statement's own check, then its rounds; the values read are dropped (RFC 0025 Part C, D-224).
     *
     * @throws IllegalArgumentException when {@code keys} is empty, holds a null or holds a key twice
     */
    @Override
    public void runValueLoad(ValueLoad<?, ?> load, List<Object> keys) {
        if (keys.isEmpty() || keys.stream().anyMatch(Objects::isNull) || new HashSet<>(keys).size() != keys.size()) {
            throw new IllegalArgumentException(load + ": a value run takes one or more distinct keys, none null, not "
                    + keys);
        }
        checkValueBuild(load);
        valuesOf(load, keys);
    }

    /**
     * Loads {@code load}'s entries for the distinct non-null keys of {@code rows}, and sets them on the parent at the
     * same position of {@code models}; a parent whose key is null, or that has no entry, keeps the empty map it was
     * mapped with (R-FCH-20). Element model values pass through the select-audit hand-off; basic values have no
     * getter, so nothing is handed off (RFC 0027 Part B).
     */
    private <M, K, V> void loadMaps(MapLoad<M, K, V> load, List<Loaded<M>> rows, List<M> models) {
        ColumnField<M, ?, ?> key = load.field().key();
        if (!rows.isEmpty() && !rows.get(0).row().isSelected(key)) {
            throw new IllegalStateException(load + ": the parent key " + key + " is not selected, so no entry can be "
                    + "matched to a parent");
        }
        Object[] keys = new Object[rows.size()];
        var distinct = new LinkedHashSet<Object>();
        for (int i = 0; i < keys.length; i++) {
            keys[i] = rows.get(i).row().raw(key);
            if (keys[i] != null) {
                distinct.add(keys[i]);
            }
        }
        if (distinct.isEmpty()) {
            LOG.log(DEBUG, () -> "map child " + load + ": no key on the page, so no map query");
            return;
        }
        Map<Object, Map<K, V>> entries = mapsOf(load, List.copyOf(distinct));
        for (int i = 0; i < keys.length; i++) {
            Map<K, V> found = keys[i] == null ? null : entries.get(keys[i]);
            if (found != null) {
                models.set(i, load.field().with(models.get(i), found));
            }
        }
    }

    /**
     * The entries of {@code keys}, by key in unspecified row order (D-248). The keys go in rounds of at most the
     * largest power of two within the profile's limits, as a child's do; with {@code maxPerParent}, a round reads at
     * most keys × n + 1 rows, and a key over the bound is {@code MQ2603} (R-FCH-05, R-FCH-11, R-FCH-20).
     */
    @SuppressWarnings("unchecked")
    private <K, V> Map<Object, Map<K, V>> mapsOf(MapLoad<?, K, V> load, List<Object> keys) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        int size = keyLimits.clamp(mapOwnBinds(load, load.build(cb, renderOptions)), 1, OptionalInt.empty());
        LOG.log(DEBUG, () -> "map child " + load + ": " + keys.size() + (keys.size() == 1 ? " key" : " keys")
                + " in " + chunks(keys.size(), size) + " round(s)");
        Map<Object, Map<K, V>> maps = new HashMap<>();
        List<V> elementModels = load.field().isElementModel() ? new ArrayList<>() : null;
        List<Loaded<V>> elementLoaded = load.field().isElementModel() ? new ArrayList<>() : null;
        ModelQuery<?, ?, V> elementQuery = null;
        for (int from = 0; from < keys.size(); from += size) {
            List<Object> roundKeys = keys.subList(from, Math.min(keys.size(), from + size));
            MapLoad.Statement statement = load.build(cb, renderOptions);
            if (load.field().isElementModel() && elementQuery == null) {
                elementQuery = (ModelQuery<?, ?, V>) statement.elementQuery();
            }
            Predicate mapFilter = statement.query().getRestriction();
            Predicate keyMatch = load.keyIn(statement, roundKeys);
            statement.query().where(mapFilter == null ? keyMatch : cb.and(mapFilter, keyMatch));
            TypedQuery<Tuple> query = create(load, em, statement.query(), null, null, statement.joins());
            long cap = (long) roundKeys.size() * load.maxPerParent() + 1;
            if (load.maxPerParent() > 0) {
                query.setMaxResults((int) Math.min(cap, Integer.MAX_VALUE));
            }
            List<Tuple> tuples = rows(load, query);
            Set<Object> wanted = new HashSet<>(roundKeys);
            Map<Object, Integer> read = new HashMap<>();
            for (Tuple tuple : tuples) {
                Object parent = tuple.get(0);
                if (!wanted.contains(parent)) {
                    throw new ModelQueryExecutionException(MqCode.MQ2604, load + ": a map row's "
                            + load.field().key() + " is " + parent + ", which equals none of the " + roundKeys.size()
                            + " keys of the statement that matched it; the column's collation equates values Java "
                            + "tells apart, by case or trailing spaces, so key the parent on a column with a binary "
                            + "collation");
                }
                read.merge(parent, 1, Integer::sum);
                K mapKey = (K) tuple.get(1);
                V mapVal;
                if (load.field().isElementModel()) {
                    Row row = statement.rowSelection().row(tuple);
                    mapVal = (V) statement.mapper().apply(row);
                    elementModels.add(mapVal);
                    elementLoaded.add(new Loaded<>(mapVal, row));
                } else {
                    mapVal = (V) tuple.get(2);
                }
                Map<K, V> parentMap = maps.computeIfAbsent(parent, k -> new LinkedHashMap<>());
                if (parentMap.containsKey(mapKey)) {
                    throw new ModelQueryExecutionException(MqCode.MQ2609, load + ": parent key " + parent
                            + " has duplicate entries for map key " + mapKey
                            + "; two entries share the same Java key");
                }
                parentMap.put(mapKey, mapVal);
            }
            if (load.maxPerParent() > 0) {
                checkPerParentBound(load, load.maxPerParent(), "entries", roundKeys.size(), tuples.size() >= cap,
                        read);
            }
        }
        if (load.field().isElementModel() && elementModels != null && !elementModels.isEmpty()) {
            handOff(elementQuery, null, elementModels, elementLoaded);
        }
        return maps;
    }

    /**
     * {@code load}'s rows, with their count and time in the trace log (D-95). A map child's statement is rooted at
     * an entity, never a source (MQ3406), so it has no source check to read from its first row (AC-SRC-25).
     */
    private List<Tuple> rows(MapLoad<?, ?, ?> load, TypedQuery<Tuple> query) {
        Object label = load;
        long start = System.nanoTime();
        List<Tuple> rows;
        try {
            rows = query.getResultList();
        } catch (PersistenceException e) {
            throw timeoutCancellation(e);
        }
        traceTimed(label, rows.size() + (rows.size() == 1 ? " row" : " rows"), start);
        return rows;
    }

    /**
     * {@code load}'s statement of {@code keys} in one run, for the portability dry run, as {@link #runChildLoad} runs
     * a child's: the statement's own check, then its rounds; the entries read are dropped (RFC 0025 Part C, D-224).
     *
     * @throws IllegalArgumentException when {@code keys} is empty, holds a null or holds a key twice
     */
    @Override
    public void runMapLoad(MapLoad<?, ?, ?> load, List<Object> keys) {
        if (keys.isEmpty() || keys.stream().anyMatch(Objects::isNull) || new HashSet<>(keys).size() != keys.size()) {
            throw new IllegalArgumentException(load + ": a map run takes one or more distinct keys, none null, not "
                    + keys);
        }
        checkMapBuild(load);
        mapsOf(load, keys);
    }

    /**
     * The children of {@code keys}, grouped by key in child order. The keys go in rounds of at most the largest power
     * of two within the profile's limits, each one statement {@code where foreignKey IN keys} with the child filters
     * and the child order closed by the child's primary key; a child read twice for one key is kept once. The child
     * plan then runs once over all the rows read. A {@code through} child's statement is rooted at the parent's
     * entity and matches the parent's key instead, which {@link ChildLoad} builds (R-FCH-04, R-FCH-05, R-FCH-14,
     * D-99, D-100).
     *
     * <p>With key groups, every key's group and every group's values are computed first, so their refusals follow
     * no child statement; each group then runs its own rounds with its values bound, unless the {@code groupWhen}
     * rule, asked only when grouping adds statements, runs every key with the catch-all's values. Grouped, the keys
     * that found no row are read again with the catch-all's values under {@code verifyMissing} (R-FCH-18, D-204,
     * D-206, D-208).
     */
    private <E2, C> Map<Object, List<C>> childrenOf(ChildLoad<?, C> load, ModelQuery<E2, ?, C> q,
            List<Object> keys) {
        checkElementFlag(load);
        if (!load.field().isElement()) {
            checkFirstRun(q);
        }
        KeyGroups<?, ?> groups = load.keyGroups().orElse(null);
        List<KeyRun> byGroup = groups == null ? List.of(new KeyRun(keys, Map.of()))
                : keyRuns(load, groups, keys, UnaryOperator.identity());
        // The first round takes the most keys any statement could and sizes the rest from its own binds, so it is
        // compiled once, to be read, not only to be counted (R-PAG-07, D-32); a group's binds are among them. Under
        // groupWhen with two groups or more, the rule needs that size before the call knows its first run: the
        // catch-all run, which an ungrouped call reads, sizes it, and a call left grouped drops that one statement.
        KeyRun ungrouped = groups == null || (groups.rule().isEmpty() && switches.keyGroups()) ? null
                : new KeyRun(keys, groups.catchAll().orElseThrow()); // groupWhen and the reference require one
        boolean reference = load.correlated() && (!switches.correlatedChildRounds()
                || load.firstPerParent() > 0 && !switches.firstPerParentRounds());
        var rounds = new ChildRounds<>(load, q, em.getCriteriaBuilder(), reference);
        int size = rounds.size(ungrouped != null && (byGroup.size() > 1 || !switches.keyGroups())
                ? ungrouped : byGroup.get(0));
        boolean grouped = groups != null && grouped(groups, byGroup, keys.size(), size) && switches.keyGroups();
        List<KeyRun> runs = groups == null || grouped ? byGroup : List.of(ungrouped);
        int statements = runs.stream().mapToInt(run -> chunks(run.keys().size(), size)).sum();
        // Logged before the statement is checked, so a refusal still follows its line.
        LOG.log(DEBUG, () -> "child " + load + ": " + keys.size() + (keys.size() == 1 ? " key" : " keys")
                + (groups == null ? "" : " in " + byGroup.size() + " group(s), "
                        + (grouped ? "grouped," : switches.keyGroups()
                                ? "ungrouped by groupWhen," : "ungrouped by reference,"))
                + " in " + statements + " round(s)");
        for (KeyRun run : runs) {
            rounds.read(run);
        }
        if (grouped && groups.verifiesMissing()) {
            List<Object> missing = rounds.missing(keys);
            if (!missing.isEmpty()) {
                LOG.log(DEBUG, () -> "child " + load + ": " + missing.size() + " re-read key(s) that found no row in "
                        + "their group, in " + chunks(missing.size(), size) + " round(s)");
                rounds.read(new KeyRun(missing, groups.catchAll().orElseThrow())); // verifyMissing gives one
                rounds.foundAmong(missing).ifPresent(key -> warnOfRowOutsideGroup(load, load, groups, key));
            }
        }
        return rounds.children();
    }

    /**
     * {@code load}'s statement of {@code keys} in one run, for the portability dry run (RFC 0025 Part C, D-224): the
     * keys' check, the child's own checks, then one {@link KeyRun} of every key, in rounds of the size
     * {@link ChildRounds#size} gives.
     * With key groups the run binds the catch-all's values, or else those of the first key's group, asked with
     * {@code load} as the owner as {@link #keyRuns} asks: grouping keys of no real parent would split them into
     * rounds of one key, which is not a page's shape. The child's own children are not loaded, and the rows read are
     * dropped: under another group's values they are not a page's.
     *
     * @throws IllegalArgumentException when {@code keys} is empty, holds a null or holds a key twice
     */
    @Override
    public <C> void runChildLoad(ChildLoad<?, C> load, List<Object> keys) {
        var executor = childExecutor(load);
        if (load.firstPerParent() > 0 || load.field().isElement()) {
            executor.checkChildBuild(load, new ArrayList<>());
        }
        executor.childRun(load, load.query(), keys);
    }

    /**
     * The executor that runs {@code load}: this one, or for a correlated child whose parents aren't this executor's
     * root entity, one rooted at the parents' entity, since its statement's second root is the parent's, built once
     * per entity (R-FCH-06, R-FCH-25). Package-private for tests.
     */
    DefaultModelQueryExecutor<?> childExecutor(ChildLoad<?, ?> load) {
        if (!load.correlated()) {
            return this;
        }
        Class<?> parent = load.parentEntity();
        return parent != rootEntity ? correlatedChildExecutors.computeIfAbsent(parent,
                entity -> new DefaultModelQueryExecutor<>(em, entity, config, switches, ignored -> renderOptions))
                : this;
    }

    private <E2, C> void childRun(ChildLoad<?, C> load, ModelQuery<E2, ?, C> q, List<Object> keys) {
        if (keys.isEmpty() || keys.stream().anyMatch(Objects::isNull) || new HashSet<>(keys).size() != keys.size()) {
            throw new IllegalArgumentException(load + ": a child run takes one or more distinct keys, none null, not "
                    + keys);
        }
        checkElementFlag(load);
        if (load.correlated()) {
            checkTreats(load);
        }
        if (!load.field().isElement()) {
            checkFirstRun(q);
        }
        KeyGroups<?, ?> groups = load.keyGroups().orElse(null);
        if (!switches.keyGroups()) {
            checkReferenceKeyGroups(load, groups);
        }
        Map<QueryParam<?>, Object> values = groups == null ? Map.of() : groups.catchAll().orElseGet(() -> groups
                .values(groups.groupOf(keys.get(0), load), load + ", the group of key " + keys.get(0)));
        var run = new KeyRun(keys, values);
        var rounds = new ChildRounds<>(load, q, em.getCriteriaBuilder(), false);
        int size = rounds.size(run);
        LOG.log(DEBUG, () -> "child " + load + ": a child run of " + keys.size() + " key(s) in "
                + chunks(keys.size(), size) + " round(s)");
        rounds.read(run);
    }

    /**
     * {@code keys} by {@code groups}' group: groups in the first-seen order of their keys, keys in first-seen order
     * within a group, each group with its values. The group function runs once per key, on {@code callerKey}'s key
     * for it (for {@code byKeys}, the first caller key converting to it), and each value once per group, all before
     * any round (R-FCH-18, R-EXE-18, D-204).
     *
     * @throws ModelQueryExecutionException {@code MQ2607} when a group is {@code null}
     * @throws ModelQueryDefinitionException {@code MQ1502} when a value is {@code null} or mistyped
     */
    private static List<KeyRun> keyRuns(Object owner, KeyGroups<?, ?> groups, List<Object> keys,
            UnaryOperator<Object> callerKey) {
        var byGroup = new LinkedHashMap<Object, List<Object>>();
        for (Object key : keys) {
            byGroup.computeIfAbsent(groups.groupOf(callerKey.apply(key), owner), group -> new ArrayList<>()).add(key);
        }
        var runs = new ArrayList<KeyRun>(byGroup.size());
        byGroup.forEach((group, groupKeys) -> runs.add(new KeyRun(List.copyOf(groupKeys),
                groups.values(group, owner + ", the group of key " + callerKey.apply(groupKeys.get(0))))));
        return runs;
    }

    /**
     * Whether a call of {@code keys} keys in {@code runs}, its groups, runs grouped: always without a rule, and
     * without asking it when the grouped rounds don't outnumber the ungrouped ones, as with one group (D-208). The
     * rule's exception propagates unwrapped.
     */
    private static boolean grouped(KeyGroups<?, ?> groups, List<KeyRun> runs, int keys, int size) {
        KeyGroups.GroupingRule rule = groups.rule().orElse(null);
        if (rule == null) {
            return true;
        }
        long groupedRounds = runs.stream().mapToLong(run -> chunks(run.keys().size(), size)).sum();
        return groupedRounds <= chunks(keys, size) || rule.group(keys, runs.size());
    }

    /** The rounds of at most {@code size} keys that {@code keys} keys take. */
    private static int chunks(int keys, int size) {
        return (keys + size - 1) / size;
    }

    /**
     * {@code MQ2608} as a {@code WARNING}, once per {@code once}, a child load or a query's definition key:
     * {@code key}'s row lies outside its key's group, found only by the {@code verifyMissing} re-read. It names
     * {@code load}, the load or query, and the key, never a bound value (R-FCH-18, R-EXE-18, D-95), the key as a
     * string so that {@code MessageFormat} gives a number no locale grouping.
     */
    private static void warnOfRowOutsideGroup(Object load, Object once, KeyGroups<?, ?> groups, Object key) {
        if (OUTSIDE_GROUP_WARNED.add(once)) {
            LOG.log(System.Logger.Level.WARNING, "MQ2608: {0} ({1}): the row of key {2} was found only by the "
                    + "verifyMissing re-read, outside its key group; such a key costs a re-read on every call, so "
                    + "check the group function or the rows that disagree with it", load, groups, String.valueOf(key));
        }
    }

    /** Some keys of a call and the values their rounds bind: one group's, the catch-all's, or none (R-FCH-18). */
    private record KeyRun(List<Object> keys, Map<QueryParam<?>, Object> values) {
    }

    /** One child load's rounds over one call's keys, and the children they read (R-FCH-05, R-FCH-11, R-FCH-18). */
    private final class ChildRounds<C> {

        private final ChildLoad<?, C> load;
        private final ModelQuery<?, ?, C> q;
        private final CriteriaBuilder cb;
        private final PrimaryKey<C, ?> childKey;
        private final boolean reference;
        /**
         * With no fetch work in the child's plan and no observer, the children by key as read, and no row is kept;
         * otherwise {@code null}, and each child is kept with its row and its key in {@link #loaded} and
         * {@link #parents} until {@link #children()} (R-INS-18, D-228).
         */
        private final Map<Object, List<C>> byParent;
        private final List<Loaded<C>> loaded = new ArrayList<>();
        private final List<Object> parents = new ArrayList<>();
        private final FetchRows<C> directRows;
        private final List<C> directModels = new ArrayList<>();
        /** The keys the rounds found a child for, to size {@link #children()}'s map. */
        private int parentsFound;
        private int size;
        /** The run whose first round {@link #size} built, its statement and its probe, until that round reads. */
        private KeyRun probed;
        private BuiltQuery<C> probeBuilt;
        private TypedQuery<Tuple> probe;
        private CheckedKeyStatement probeValidation;
        private ParameterExpression<?> probeKeyParameter;

        ChildRounds(ChildLoad<?, C> load, ModelQuery<?, ?, C> q, CriteriaBuilder cb, boolean reference) {
            this.load = load;
            this.q = q;
            this.cb = cb;
            this.reference = reference;
            this.childKey = q.primaryKey().orElse(null);
            boolean retainRows = !directMapping();
            this.byParent = q.fetch().filter(DefaultModelQueryExecutor::hasFetchWork).isEmpty() && !retainRows
                    ? new HashMap<>() : null;
            this.directRows = byParent == null && !retainRows
                    ? new FetchRows<>(q.fetch().orElseThrow(), List.of(), 0) : null;
        }

        /**
         * The most keys a round takes, from {@code first}'s first round, built with the most keys any statement could;
         * that round is kept to read when it fits, and built again smaller when it doesn't.
         */
        int size(KeyRun first) {
            int perKey = childKeyBinds(load);
            boolean single = reference || load.firstPerParent() > 0 && !switches.firstPerParentRounds();
            int maxKeys = single ? 1 : keyLimits.clamp(0, perKey, OptionalInt.empty());
            List<Object> roundKeys = first.keys().subList(0, Math.min(first.keys().size(), maxKeys));
            BuiltQuery<C> built = childRound(load, cb, roundKeys, first.values(), reference);
            var validation = childKeyCheck(load, built, roundKeys.size());
            TypedQuery<Tuple> query = bindChild(built, validation);
            int ownBinds = Math.max(0, query.getParameters().size() + childExtraBinds(load, built, validation)
                    - roundKeys.size() * perKey);
            size = keyLimits.clamp(ownBinds, perKey, OptionalInt.empty());
            if (single) {
                size = 1;
            }
            if (roundKeys.size() <= size) {
                probed = first;
                probeBuilt = built;
                probe = query;
                probeValidation = validation;
                probeKeyParameter = keyParameter(built, roundKeys);
            }
            return size;
        }

        /** Reads {@code run}'s keys in rounds of {@link #size} keys, each with the run's values bound. */
        void read(KeyRun run) {
            BuiltQuery<C> built = null;
            RowSelection selection = null;
            TypedQuery<Tuple> query = null;
            ParameterExpression<?> keyParameter = null;
            CheckedKeyStatement validation = null;
            int roundSize = 0;
            for (int from = 0; from < run.keys().size(); from += size) {
                List<Object> roundKeys = run.keys().subList(from, Math.min(run.keys().size(), from + size));
                // Reuse only within this key group, at the same bind count; a short tail is built separately.
                if (keyParameter != null && roundKeys.size() == roundSize) {
                    bind(query, keyParameter, roundKeys);
                } else if (run == probed && from == 0) {
                    built = probeBuilt;
                    selection = mappingSelection(q, built);
                    validation = probeValidation;
                    query = probe;
                    keyParameter = probeKeyParameter;
                    probed = null;
                } else {
                    built = childRound(load, cb, roundKeys, run.values(), reference);
                    selection = mappingSelection(q, built);
                    validation = childKeyCheck(load, built, roundKeys.size());
                    query = bindChild(built, validation);
                    keyParameter = keyParameter(built, roundKeys);
                }
                roundSize = roundKeys.size();
                checked(load, query, null, null, childExtraBinds(load, built, validation));
                read(roundKeys, built, selection, query, validation);
            }
        }

        private TypedQuery<Tuple> bindChild(BuiltQuery<C> built, CheckedKeyStatement validation) {
            if (validation != null) {
                return bindKeyStatement(built, validation);
            }
            TypedQuery<Tuple> query = em.createQuery(built.query());
            bindValues(query, built.joins(), built.query().getParameters());
            return query;
        }

        private ParameterExpression<?> keyParameter(BuiltQuery<C> built, List<Object> keys) {
            return built.joins().statementParameters().entrySet().stream()
                    .filter(entry -> entry.getValue() == keys)
                    .map(Map.Entry::getKey).findFirst().orElse(null);
        }

        private void read(List<Object> roundKeys, BuiltQuery<C> built, RowSelection selection,
                TypedQuery<Tuple> query, CheckedKeyStatement validation) {
            int bound = childBound(load);
            long cap = childRowCap(roundKeys.size(), bound);
            if (bound > 0 && validation == null) {
                query.setMaxResults((int) Math.min(cap, Integer.MAX_VALUE));
            }
            List<Tuple> tuples = rows(load, built, query, validation);
            // Requested keys start empty: one lookup validates membership and finds the child dedupe set. Under a
            // bound, count every row read as well, for MQ2603's diagnostic.
            Map<Object, Set<Object>> kept = new HashMap<>(Math.max(16, roundKeys.size() * 4 / 3 + 1));
            for (Object key : roundKeys) {
                kept.put(key, Set.of());
            }
            int matched = 0;
            Map<Object, Integer> read = bound > 0 ? new HashMap<>() : null;
            for (Tuple tuple : tuples) {
                Row row = selection.row(tuple);
                // The reference's parent key is inside EXISTS. The caller read it raw from the parent statement.
                Object parent = reference ? roundKeys.get(0) : load.key(built, tuple, row);
                Set<Object> children = kept.get(parent);
                if (children == null) {
                    throw new ModelQueryExecutionException(MqCode.MQ2604, load + ": a child row's "
                            + load.field().foreignKey().<Object>map(column -> column).orElseGet(load.field()::key)
                            + " is " + parent + ", which equals none of the " + roundKeys.size() + " keys of the "
                            + "statement that matched it; the column's collation equates values Java tells apart, "
                            + "by case or trailing spaces, so key the child on a column with a binary collation");
                }
                if (read != null) {
                    read.merge(parent, 1, Integer::sum);
                }
                if (children.isEmpty()) {
                    children = new ChildKeys();
                    kept.put(parent, children);
                    matched++;
                }
                // A child filter through a to-many join repeats a child, and a many-to-many child belongs to several
                // keys, so a child is kept once per key (R-FCH-04, D-99). Without a primary key, every row is one.
                Object rowKey = childKey == null ? new Object() : Keys.keyOf(load, childKey, row);
                boolean fresh = children.add(rowKey);
                if (fresh) {
                    if (children.size() > 1 && !load.field().isToMany()) {
                        throw new ModelQueryExecutionException(MqCode.MQ2601, load + ": the to-one child found two "
                                + "distinct rows for key " + parent + "; key it on a column unique per child, or "
                                + "declare the field a List");
                    }
                    if (byParent != null) {
                        byParent.computeIfAbsent(parent, k -> new ArrayList<>()).add(built.map(row));
                    } else {
                        if (directRows != null) {
                            C model = built.map(row);
                            directModels.add(model);
                            directRows.append(row, model);
                        } else {
                            retainChild(built, row);
                        }
                        parents.add(parent);
                    }
                }
            }
            parentsFound += matched;
            if (bound > 0) {
                checkBound(load, roundKeys.size(), tuples.size() >= cap, kept, read);
            }
        }

        private void retainChild(BuiltQuery<C> built, Row row) {
            loaded.add(new Loaded<>(built.map(row), row));
        }

        /** The keys of {@code keys} no round found a row for, in order. */
        List<Object> missing(List<Object> keys) {
            Set<Object> found = found();
            return keys.stream().filter(key -> !found.contains(key)).toList();
        }

        /** The first key of {@code keys} a round found a row for. */
        Optional<Object> foundAmong(List<Object> keys) {
            Set<Object> found = found();
            return keys.stream().filter(found::contains).findFirst();
        }

        private Set<Object> found() {
            return byParent != null ? byParent.keySet() : new HashSet<>(parents);
        }

        /**
         * The children read, by key in child order, once the child plan ran over all of them and they were handed off
         * (R-FCH-05, R-INS-18).
         */
        Map<Object, List<C>> children() {
            if (byParent != null) {
                return byParent;
            }
            // Children are deduplicated per parent; a many-to-many child can still belong to several (R-FCH-04).
            // Handed off from the child query's own rows, once its plan ran (R-INS-18, D-228).
            List<C> children = directRows != null
                    ? runCaptured(q.fetch().orElseThrow(), q.toString(), directModels, directRows)
                    : loaded.isEmpty() ? List.of() : handOff(q, load, q.fetch()
                            .map(plan -> run(plan, q.toString(), loaded)).orElseGet(() -> modelsOf(loaded)), loaded);
            Map<Object, List<C>> grouped = new HashMap<>(Math.max(16, parentsFound * 4 / 3 + 1));
            for (int i = 0; i < children.size(); i++) {
                grouped.computeIfAbsent(parents.get(i), k -> new ArrayList<>()).add(children.get(i));
            }
            return grouped;
        }
    }

    /**
     * One round of {@link #childrenOf}: {@code load}'s statement built again, filtered to {@code roundKeys}, with
     * {@code values}, a key group's, bound (R-FCH-04, R-FCH-18).
     */
    private <C> BuiltQuery<C> childRound(ChildLoad<?, C> load, CriteriaBuilder cb,
            List<Object> roundKeys, Map<QueryParam<?>, Object> values, boolean reference) {
        BuiltQuery<C> built = buildChildStatement(load, cb, roundKeys, values, reference);
        if (load.firstPerParent() > 0) {
            rankChildRound(load, built, cb, roundKeys, values, reference);
        } else if (reference) {
            finishChildRound(load, built);
        } else {
            restrictChildRound(load, built, cb, roundKeys);
        }
        return built;
    }

    private <C> BuiltQuery<C> buildChildStatement(ChildLoad<?, C> load, CriteriaBuilder cb,
            List<Object> keys, Map<QueryParam<?>, Object> values, boolean reference) {
        return checkedJoins(reference ? load.buildReference(cb, renderOptions, keys.get(0))
                : load.build(cb, renderOptions, values));
    }

    /** An empty key list is shape preflight, which charges both occurrences of one key separately (D-138). */
    private <C> void rankChildRound(ChildLoad<?, C> load, BuiltQuery<C> outer, CriteriaBuilder cb,
            List<Object> keys, Map<QueryParam<?>, Object> values, boolean reference) {
        SourceRenderer renderer = renderOptions.sourceRenderer().orElseThrow();
        // Each reference binds its one parent inside EXISTS. Only a batched round shares a key list (R-FCH-25).
        BuiltQuery<C> body = buildChildStatement(load, cb, keys, values, reference);
        if (!reference && !keys.isEmpty()) {
            var match = load.keyMatch(outer, keys);
            restrictToKeys(outer, cb, match.apply(load.keyExpression(outer)));
            restrictToKeys(body, cb, match.apply(load.keyExpression(body)));
        }
        finishChildRound(load, outer);
        appendStableOrder(load.query(), body);
        body.query().getRoots().forEach(root -> requireRankTargets(root, cb));
        Expression<?> parent = reference ? null : load.keyExpression(body);
        var rank = new WindowSpec(WindowFunction.DENSE_RANK, null, reference ? List.of() : List.of(parent),
                body.query().getOrderList(), WindowFrame.NONE, 0, null);
        var columns = load.query().primaryKey().orElseThrow().columns();
        var selected = new ArrayList<Selection<?>>();
        String parentAlias = null;
        for (int i = 0; i < columns.size(); i++) {
            var path = columns.get(i).path(body.joins());
            String alias = "child" + i;
            selected.add(path.alias(alias));
            if (path == parent) {
                parentAlias = alias; // A second alias would rename the first selection.
            }
        }
        if (parent != null && parentAlias == null) {
            parentAlias = "parentKey";
            selected.add(parent.alias(parentAlias));
        }
        selected.add(renderer.window(cb, rank).alias("childRank"));
        body.query().orderBy(List.of()).multiselect(selected);
        outer.joins().addRankedBinds(body, load.query().orderBy(), reference ? 0 : keys.size(),
                configuredNulls());

        // checkedChild refused each order whose null test DISTINCT can reject (D-396).
        if (ranksDistinct(outer)) {
            outer.query().distinct(true);
        }
        Root<Tuple> ranked = renderer.from(outer.query(), renderer.register(outer.query(), body.query()));
        var predicates = new ArrayList<Predicate>();
        for (int i = 0; i < columns.size(); i++) {
            // A null model key must reach Keys.keyOf (MQ2201), even when the entity id is non-null.
            var left = ranked.get("child" + i);
            var right = columns.get(i).path(outer.joins());
            predicates.add(renderOptions.nullSafeEqualityRenderer()
                    .map(rendererForKey -> rendererForKey.notDistinctFrom(cb, left, right))
                    .orElseGet(() -> cb.or(cb.equal(left, right), cb.and(cb.isNull(left), cb.isNull(right)))));
        }
        if (parentAlias != null) {
            predicates.add(cb.equal(ranked.get(parentAlias), load.keyExpression(outer)));
        }
        predicates.add(cb.le(ranked.<Long>get("childRank"), load.firstPerParent()));
        restrictToKeys(outer, cb, cb.and(predicates.toArray(Predicate[]::new)));
    }

    // A provider can read an id from the link table alone once the other selections are gone.
    // Keep the INNER join so a dangling link cannot take a rank (R-FCH-27).
    private static void requireRankTargets(From<?, ?> from, CriteriaBuilder cb) {
        for (Join<?, ?> join : from.getJoins()) {
            if (join.getJoinType() == JoinType.INNER && join.getOn() == null
                    && join.getAttribute() instanceof PluralAttribute<?, ?, ?>) {
                join.on(cb.isNotNull(join));
            }
            requireRankTargets(join, cb);
        }
    }

    private <C> void restrictChildRound(ChildLoad<?, C> load, BuiltQuery<C> built, CriteriaBuilder cb,
            List<Object> roundKeys) {
        restrictToKeys(built, cb, load.keyIn(built, roundKeys));
        finishChildRound(load, built);
    }

    private <C> void finishChildRound(ChildLoad<?, C> load, BuiltQuery<C> built) {
        appendStableOrder(load.query(), built);
        selectKeyJoinGuards(load.query(), built);
    }

    /**
     * Throws {@code MQ2603} when a key has more distinct children than its bound or the round read its cap of
     * keys × bound + 1 rows, and names the key with the most rows read (R-FCH-11, R-FCH-27).
     */
    static void checkBound(ChildLoad<?, ?> load, int keys, boolean capped, Map<Object, Set<Object>> kept,
            Map<Object, Integer> read) {
        int bound = childBound(load);
        Object over = null;
        Object most = null;
        for (Map.Entry<Object, Integer> entry : read.entrySet()) {
            Object key = entry.getKey();
            if (kept.get(key).size() > bound && (over == null || entry.getValue() > read.get(over))) {
                over = key;
            }
            if (most == null || entry.getValue() > read.get(most)) {
                most = key;
            }
        }
        if (load.firstPerParent() > 0 && (over != null || capped)) {
            String detail = over != null ? "key " + over + " has " + kept.get(over).size() + " distinct children"
                    : "a round of " + keys + " keys read its cap of " + keys + " x " + bound + " + 1 rows, key "
                            + most + " the most, " + read.get(most);
            throw new ModelQueryExecutionException(MqCode.MQ2603, load + ": firstPerParent(" + bound
                    + ") exceeded: " + detail);
        }
        if (over != null) {
            throw new ModelQueryExecutionException(MqCode.MQ2603, load + ": key " + over + " has "
                    + kept.get(over).size() + " children, more than maxPerParent(" + bound + "); raise the bound or "
                    + "narrow the child filters");
        }
        if (capped) {
            throw new ModelQueryExecutionException(MqCode.MQ2603, load + ": a round of " + keys + " keys read its "
                    + "cap of " + keys + " x maxPerParent(" + bound + ") + 1 rows, key " + most + " the most, "
                    + read.get(most) + "; raise the bound or narrow the child filters");
        }
    }

    // ---- count

    /**
     * Counts {@code q}'s rows, its count statement preflighted first when it holds a treated node (R-VND-26), and a
     * grouped one's groups client-side when {@code clientSide} holds a reason (D-159).
     */
    private <M> long countRows(ModelQuery<E, ?, M> q, Optional<String> clientSide) {
        return countRows(q, preflightedCounting(q, clientSide));
    }

    /**
     * {@code q}'s count statement, preflighted when it holds a treated node (R-VND-26); a grouped one counts its rows
     * client-side when {@code clientSide} holds the reason its sites were refused as {@code GROUPED_COUNT} (D-159).
     */
    private <M> Counting<M> preflightedCounting(ModelQuery<E, ?, M> q, Optional<String> clientSide) {
        Counting<M> counting = counting(q, clientSide);
        if (counting.built().hasKeyJoinChecks()) {
            var validation = checkedKeyStatement(q, counting.built(), OptionalInt.empty(),
                    counting.groupTotalSlot() >= 0 ? 1 : Integer.MAX_VALUE);
            counting = counting.withValidation(validation);
        }
        if (preflights(q)) {
            // A DISTINCT statement counted by its rows is the content statement, whose reads it keeps (R-EXE-05).
            preflight(q, "count", counting.distinctRows() ? StatementShape.CONTENT : StatementShape.COUNT,
                    counting.statement(),
                    counting.built().expectedNarrowings());
        }
        return counting;
    }

    /** Runs {@code counting}, the count statement {@link #counting} built for {@code q}. */
    private <M> long countRows(ModelQuery<E, ?, M> q, Counting<M> counting) {
        BuiltQuery<M> built = counting.built();
        CheckedKeyStatement validation = counting.validation();
        if (counting.groupTotalSlot() >= 0) {
            var totals = rows(q, built, create(q, built, validation), validation, null);
            return totals.isEmpty() ? 0 : inlineTotal(totals.get(0), counting.groupTotalSlot());
        }
        if (counting.rows() != null) {
            var query = create(q, em, counting.rows(), null, null, built.joins());
            auditTrustedKeys(built, null);
            return single(q, query);
        }
        if (counting.route() != CountRoute.DATABASE) {
            if (counting.refusal().isPresent()) {
                LOG.log(System.Logger.Level.WARNING, "count over the grouped query on {0} runs it and counts its "
                        + "rows in memory, because the treat renderer refuses the count of its groups: {1} (R-EXE-03)",
                        rootEntity.getSimpleName(), counting.refusal().get());
            } else if (counting.route() == CountRoute.MISSING_PROVIDER) {
                LOG.log(System.Logger.Level.WARNING, counting.distinctRows()
                        ? "count over the DISTINCT query on {0} runs it and counts its rows in memory, because no "
                                + "ProviderSupport counts distinct rows for this persistence provider; "
                                + "add model-query-hibernate for a count in the database (R-EXE-05)"
                        : "count over the grouped query on {0} runs it and counts its "
                                + "rows in memory, because no ProviderSupport counts groups for this persistence "
                                + "provider; add model-query-hibernate for a count in the database (R-EXE-03)",
                        rootEntity.getSimpleName());
            }
            // Read through the check site: the counted rows carry the checks, and no row carries none (R-SRC-08).
            var query = validation == null ? create(q, built) : create(q, built, validation);
            int fetchSize = vendor.profile().streamingFetchSize(streamFetchSize);
            long start = System.nanoTime();
            try (Stream<Tuple> tuples = resultStream(q, built, query, fetchSize, validation)) {
                long count = tuples.count();
                traceTimed(q, count + (count == 1 ? " row" : " rows"), start);
                return count;
            }
        }
        if (validation != null) {
            return ((Number) rows(q, built, create(q, built, validation), validation, null).get(0).get(0)).longValue();
        }
        return ((Number) single(q, built, create(q, built)).get(0)).longValue();
    }

    private enum CountRoute {
        DATABASE, STREAM, MISSING_PROVIDER
    }

    /**
     * A count's statement, built and not run: {@code built}'s own, or {@code rows}, the provider's count over the rows
     * of a grouped statement, or of a {@code DISTINCT} one where {@code distinctRows} is set (R-EXE-05). The route says
     * whether to stream those rows and whether provider support would help. The treat
     * renderer's {@code refusal} explains its fallback (D-159). {@code notWindowed} says why a
     * window on the content statement would not count what this counts, and is empty where it would: the content
     * statement with its selection replaced by {@code count(root)} or {@code count(1)}, or the database's count of its
     * groups or the groups of a plain chain (R-EXE-15).
     */
    private record Counting<M>(BuiltQuery<M> built, CriteriaQuery<Long> rows, boolean distinctRows, CountRoute route,
            Optional<String> refusal, Optional<String> notWindowed, int groupTotalSlot,
            CheckedKeyStatement validation) {

        /** A count of roots, joined rows or groups. */
        Counting(BuiltQuery<M> built, CriteriaQuery<Long> rows, CountRoute route, Optional<String> refusal,
                Optional<String> notWindowed, int groupTotalSlot, CheckedKeyStatement validation) {
            this(built, rows, false, route, refusal, notWindowed, groupTotalSlot, validation);
        }

        Counting<M> withValidation(CheckedKeyStatement checked) {
            return new Counting<>(built, rows, distinctRows, route, refusal, notWindowed, groupTotalSlot, checked);
        }

        /** The statement the count runs. */
        CriteriaQuery<?> statement() {
            if (validation != null) {
                return validation.query();
            }
            return rows != null ? rows : built.query();
        }
    }

    /**
     * The statement that counts {@code q}'s rows, or its groups for a grouped query (R-EXE-05), client-side when
     * {@code clientSide} holds the renderer's refusal of the count of the groups (D-159). A statement the customizer
     * made {@code DISTINCT} counts its distinct rows where no key tells them apart (D-375).
     */
    private <M> Counting<M> counting(ModelQuery<E, ?, M> q, Optional<String> clientSide) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        if (!q.isGrouped() && q.source().isEmpty() && TreatChecks.treated(q)) {
            // The content statement decides what DISTINCT returns, and refuses what list refuses (MQ4016, R-COL-35).
            BuiltQuery<M> content = checkedJoins(q.buildQuery(cb, Phase.MODEL, renderOptions));
            if (countsDistinctRows(q, content)) {
                return distinctCounting(q, content);
            }
            // Built fresh and counting the root id: the content statement with its selection replaced would lose the
            // rows a select-only or order-only treat narrows away, and count(root) those a null-accepting predicate
            // keeps (R-COL-35, R-EXE-05). A grouped query keeps its count of groups below.
            return new Counting<>(checkedJoins(q.buildRootIdCount(cb, renderOptions)), null, CountRoute.DATABASE,
                    Optional.empty(),
                    Optional.of("COUNT counts a treated, ungrouped root on a freshly built statement"), -1, null);
        }
        // A single CTE uses cte(); a chained root uses from() on the outer statement (R-SRC-18).
        // Observe only this build, and ignore roots in the CTE bodies themselves.
        RenderOptions options = renderOptions;
        List<AbstractQuery<?>> chains = new ArrayList<>();
        if (inlineCounts && q.isGrouped() && q.source().isPresent()
                && options.sourceRenderer().orElse(null) instanceof GatedSources sources) {
            options = options.withSourceRenderer(sources.observingChains(chains::add));
        }
        BuiltQuery<M> built = checkedJoins(q.buildQuery(cb, Phase.MODEL, options));
        CriteriaQuery<Tuple> query = built.query();
        query.orderBy(List.<Order>of()); // the count needs no order (R-EXE-05)
        if (q.isGrouped()) {
            return groupCounting(q, built, clientSide, chains.stream().anyMatch(root -> root == query));
        }
        if (countsDistinctRows(q, built)) {
            return distinctCounting(q, built);
        }
        // Every predicate and join stays, since one can change the number of rows; only the selection is replaced.
        // This drops select-only correlated sub-queries but keeps those in WHERE (R-EXE-05).
        From<?, ?> root = query.getRoots().iterator().next();
        // A source's root is the CTE's, whose derived model part has no identifying parts to count or expand, so the
        // rows are counted by a constant (R-SRC-12); a source root has no to-many join, which needs no dedup.
        boolean source = q.source().isPresent();
        boolean readThroughToMany = !source && readsThroughToMany(built);
        boolean distinctRoots = !source && hasToManyJoin(root) && !readThroughToMany;
        // Counting the root is the row count where R-AGG-19 holds; a source's constant stays count(1).
        Expression<Long> count = distinctRoots ? cb.countDistinct(root)
                : RowCounts.count(built.joins(), source ? cb.literal(1) : root);
        // The count replaces the selection, so a recursive source's checks are selected beside it, and the count's own
        // statement is the one that reads them (R-SRC-07).
        List<Selection<?>> selections = new ArrayList<>();
        selections.add(count);
        selections.addAll(built.recursionChecks());
        query.multiselect(selections);
        // A recursive source's checks beside the count fall back too: COUNT's one row reads them even over no row,
        // where an empty page would leave them unread (R-SRC-08).
        Optional<String> notWindowed = distinctRoots
                ? Optional.of("COUNT counts distinct roots over a to-many join no selected column reads")
                : !built.recursionChecks().isEmpty()
                        ? Optional.of("COUNT selects the recursive source's checks beside its count")
                        : Optional.empty();
        return new Counting<>(built, null, CountRoute.DATABASE, Optional.empty(), notWindowed, -1, null);
    }

    /**
     * Whether {@code built}, {@code q}'s ungrouped content statement, is {@code DISTINCT} over rows no root's key tells
     * apart, so equal rows of several roots collapse and a count of roots or joined rows is not what {@code list}
     * returns (R-EXE-05, D-375, D-395): without a key, with one a source doesn't keep unique, a customizer's selection
     * dropped or a NULL can reach, or where one root gives several rows: a second root, a window, whose reads are not
     * walked, or a column read through a to-many join.
     */
    private <M> boolean countsDistinctRows(ModelQuery<?, ?, M> q, BuiltQuery<M> built) {
        if (!built.query().isDistinct()) {
            return false;
        }
        if (q.primaryKey().isEmpty() || nonUniqueSource(q) || built.query().getRoots().size() > 1
                || built.selection().fields().stream().anyMatch(field -> field instanceof WindowField<?, ?>)
                || readsThroughToMany(built) || nullsRoot(built, vendor.providerSupport())) {
            return true;
        }
        List<Selection<?>> selected = selected(built.query());
        // A key is always selected beside the model's columns (R-QRY-04), but a customizer can replace the selection.
        for (ColumnField<M, ?, ?> key : q.primaryKey().orElseThrow().columns()) {
            Selection<?> path = key.expression(built.joins());
            if (mayBeNull(key, built.joins()) || selected.stream().noneMatch(item -> item == path)) {
                return true;
            }
        }
        return selected.stream().anyMatch(item -> item instanceof Path<?> path && toManyJoin(path) != null);
    }

    /** Whether a RIGHT or FULL join of {@code built} can give a row whose root, and so its key, is NULL (D-306). */
    private static boolean nullsRoot(BuiltQuery<?> built, Optional<ProviderSupport> provider) {
        Set<FetchParent<?, ?>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        return built.query().getRoots().stream().anyMatch(root -> hasRightOrFullJoin(root, seen)
                || provider.flatMap(support -> support.hasRightOrFullJoin(root)).orElse(false));
    }

    /**
     * {@code count(*)} over {@code built}'s distinct rows, its selection kept and its order dropped: in the database
     * when the provider support can, else by reading the rows. The provider's copy would hide the checks of a source or
     * a key join or lose a source's common table expression, as for groups (R-EXE-03), may drop a treated read, and
     * leaves out the join a selected entity is read through, so those statements are read.
     */
    private <M> Counting<M> distinctCounting(ModelQuery<E, ?, M> q, BuiltQuery<M> built) {
        CriteriaQuery<Tuple> query = built.query();
        query.orderBy(List.<Order>of()); // the count needs no order (R-EXE-05)
        boolean treated = preflights(q);
        if (treated) {
            // The count was checked as COUNT, which leaves out reads only the content statement makes (R-VND-26).
            TreatChecks.check(q, renderOptions, em.getMetamodel(), StatementShape.CONTENT, false, false);
        }
        boolean plain = !treated && q.source().isEmpty() && !q.joinsSource() && built.recursionChecks().isEmpty()
                && !built.hasKeyJoinChecks() && !selectsEntity(query);
        CriteriaQuery<Long> rows = plain ? distinctRowCount(query) : null;
        CountRoute route = rows != null ? CountRoute.DATABASE
                : plain ? CountRoute.MISSING_PROVIDER : CountRoute.STREAM;
        return new Counting<>(built, rows, true, route, Optional.empty(),
                Optional.of("COUNT counts the rows of a DISTINCT statement"), -1, null);
    }

    /**
     * The provider's count over {@code query}'s rows, or {@code null}. An item selected twice is one node, which
     * Hibernate 6.6 names twice in its copy and then refuses, so the copy is made without repeats, which don't change
     * which rows are distinct; {@code query} keeps its own selection.
     */
    private CriteriaQuery<Long> distinctRowCount(CriteriaQuery<Tuple> query) {
        List<Selection<?>> selected = List.copyOf(selected(query));
        List<Selection<?>> once = new ArrayList<>();
        for (Selection<?> item : selected) {
            if (once.stream().noneMatch(added -> added == item)) {
                once.add(item);
            }
        }
        boolean repeats = once.size() < selected.size();
        if (repeats) {
            query.multiselect(once);
        }
        CriteriaQuery<Long> rows =
                vendor.providerSupport().flatMap(support -> support.countQuery(query)).orElse(null);
        if (repeats) {
            query.multiselect(selected);
        }
        return rows;
    }

    /** Whether {@code query} selects a whole entity, as a customizer's {@code root.get("customer")} does. */
    private boolean selectsEntity(CriteriaQuery<?> query) {
        Set<Class<?>> types = new HashSet<>();
        selected(query).forEach(item -> types.add(item.getJavaType()));
        return em.getMetamodel().getEntities().stream().anyMatch(entity -> types.contains(entity.getJavaType()));
    }

    /**
     * {@code count(*)} over the groups: in the database when the provider support can, else client-side, as when
     * {@code clientSide} holds the renderer's refusal of the count of the groups (D-159).
     */
    private <M> Counting<M> groupCounting(ModelQuery<E, ?, M> q, BuiltQuery<M> built, Optional<String> clientSide,
            boolean chained) {
        CriteriaQuery<Tuple> query = built.query();
        // A source's own checks are part of every statement's selection and a count keeps them (R-EXE-05, R-SRC-08).
        List<Selection<?>> checks = built.recursionChecks();
        if (!q.groupBy().isEmpty()) {
            // The group keys identify a group; the checks are selected beside them, which is what the count needs
            // (R-EXE-05).
            List<Selection<?>> keys = new ArrayList<>();
            for (ScalarField<M, ?> key : q.groupBy()) {
                // Two keys over one attribute can resolve to one aliased path, which is selected once (R-COL-10).
                Selection<?> path = key.expression(built.joins());
                if (keys.stream().noneMatch(added -> added == path)) {
                    keys.add(path);
                }
            }
            keys.addAll(checks);
            query.multiselect(keys);
        }
        boolean source = q.source().isPresent();
        if (built.hasKeyJoinChecks()) {
            // Count the groups within the payload, so even an erased last group leaves the key flags readable.
            if (!source && !q.joinsSource() && inlineCounts && checks.isEmpty() && clientSide.isEmpty()
                    && switches.groupedCount() && !query.isDistinct()) {
                return new Counting<>(built, null, CountRoute.DATABASE, Optional.empty(), Optional.empty(),
                        selectInlineTotal(built), null);
            }
            return new Counting<>(built, null, CountRoute.STREAM, clientSide,
                    Optional.of("COUNT reads groups with a statement key check"), -1, null);
        }
        // The count copy hides the checks' CTE (R-EXE-03) or loses a source CTE (D-192, D-299, D-307).
        // Only a plain chain still admits the window on the original statement.
        boolean plain = checks.isEmpty() && clientSide.isEmpty() && !q.joinsSource();
        GroupCount count = plain && (!source || chained && inlineCounts)
                ? GroupCount.plan(vendor.providerSupport(), query, chained) : new GroupCount(null, false);
        if (!switches.groupedCount() && count.window()) {
            return new Counting<>(built, null, CountRoute.STREAM, clientSide,
                    Optional.of("the reference switch counts the group rows client-side"), -1, null);
        }
        CountRoute route = count.statement() != null ? CountRoute.DATABASE
                : plain && !source && !count.window() ? CountRoute.MISSING_PROVIDER : CountRoute.STREAM;
        Optional<String> notWindowed = count.window() ? Optional.empty()
                : Optional.of("COUNT counts the groups client-side: " + (clientSide.isPresent()
                        ? "the treat renderer refuses their count" : !checks.isEmpty()
                        ? "the source carries checks" : q.joinsSource()
                        ? "the query joins a source" : source
                        ? "the query reads a source" : "no ProviderSupport counts groups"));
        return new Counting<>(built, count.statement(), route, clientSide, notWindowed, -1, null);
    }

    /** A plain chain needs grouped-count support for the window, but cannot run the count copy (D-299). */
    record GroupCount(CriteriaQuery<Long> statement, boolean window) {
        static GroupCount plan(Optional<ProviderSupport> support, CriteriaQuery<?> query, boolean chained) {
            var copy = support.flatMap(p -> p.countQuery(query));
            return new GroupCount(chained ? null : copy.orElse(null), copy.isPresent());
        }
    }

    /** Repeated pairs share one rank. DISTINCT keeps their copies out of the round limit (R-FCH-27). */
    private static boolean ranksDistinct(BuiltQuery<?> outer) {
        return outer.query().getRoots().stream().anyMatch(DefaultModelQueryExecutor::hasToManyJoin);
    }

    private boolean configuredNulls() {
        return providerNulls.orElse(NullPrecedence.DEFAULT) != NullPrecedence.DEFAULT;
    }

    private static boolean hasToManyJoin(From<?, ?> from) {
        for (Join<?, ?> join : from.getJoins()) {
            if (join.getAttribute() instanceof PluralAttribute<?, ?, ?> || hasToManyJoin(join)) {
                return true;
            }
        }
        return false;
    }

}
