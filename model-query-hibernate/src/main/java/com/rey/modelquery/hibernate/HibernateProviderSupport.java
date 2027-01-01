package com.rey.modelquery.hibernate;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.AggregateField;
import com.rey.modelquery.core.AggregateRenderer;
import com.rey.modelquery.core.ConstantRenderer;
import com.rey.modelquery.core.EntityJoinRenderer;
import com.rey.modelquery.core.ForeignKeyLookup.Destination;
import com.rey.modelquery.core.ForeignKeyLookup.KeyAssignment;
import com.rey.modelquery.core.ForeignKeyLookup.WriteUse;
import com.rey.modelquery.core.ForeignKeyMapping;
import com.rey.modelquery.core.ForeignKeyValues;
import com.rey.modelquery.core.ModelQueryConfigurationException;
import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.core.NullPrecedence;
import com.rey.modelquery.core.NullPrecedenceRenderer;
import com.rey.modelquery.core.NullSafeEqualityRenderer;
import com.rey.modelquery.core.OperandBinder;
import com.rey.modelquery.core.OperatorFeature;
import com.rey.modelquery.core.SequenceRenderer;
import com.rey.modelquery.core.SourceRenderer;
import com.rey.modelquery.core.SubqueryRenderer;
import com.rey.modelquery.core.TreatRenderer;
import com.rey.modelquery.core.UniqueKey;
import com.rey.modelquery.core.WriteTrait;
import com.rey.modelquery.jpa.spi.DatabaseVendor;
import com.rey.modelquery.jpa.spi.EntityWriteSupport;
import com.rey.modelquery.jpa.spi.ForeignKeyColumn;
import com.rey.modelquery.jpa.spi.InsertSupport;
import com.rey.modelquery.jpa.spi.LockSupport;
import com.rey.modelquery.jpa.spi.ProviderSupport;
import com.rey.modelquery.jpa.spi.ReturningSupport;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Subquery;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.SingularAttribute;
import java.io.Serializable;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Version;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.boot.model.relational.SqlStringGenerationContext;
import org.hibernate.boot.spi.SessionFactoryOptions;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.dialect.Dialect;
import org.hibernate.dialect.H2Dialect;
import org.hibernate.dialect.MariaDBDialect;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.dialect.OracleDialect;
import org.hibernate.dialect.PostgreSQLDialect;
import org.hibernate.dialect.SQLServerDialect;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.jpa.HibernateHints;
import org.hibernate.persister.entity.UnionSubclassEntityPersister;
import org.hibernate.sql.Template;
import org.hibernate.query.SortDirection;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaCriteriaQuery;
import org.hibernate.query.criteria.JpaSubQuery;
import org.hibernate.query.criteria.JpaExpression;
import org.hibernate.query.criteria.JpaOrder;
import org.hibernate.query.criteria.JpaPredicate;
import org.hibernate.query.criteria.ValueHandlingMode;
import org.hibernate.query.sqm.function.SqmFunctionRegistry;
import org.hibernate.query.sqm.tree.expression.SqmOrderedSetAggregateFunction;
import org.hibernate.query.sqm.tree.select.SqmSelectStatement;
import org.hibernate.query.sqm.tree.select.SqmSortSpecification;

/**
 * Hibernate's {@link ProviderSupport}: the vendor from the dialect, without a connection, and the grouped count with
 * {@code JpaCriteriaQuery#createCountQuery()}, which renders {@code select count(*) from (<grouped query>)}, null
 * precedence with {@code HibernateCriteriaBuilder#sort}, which the dialect renders natively or emulates, and the
 * configured {@code hibernate.order_by.default_null_ordering}, a cursor stream with its fetch-size hint, and the
 * tables an entity reads from its persister's query spaces, bulk inserts through {@link HibernateInsertSupport}, and
 * entity-mode updates through {@link HibernateEntityWriteSupport}. Registered with {@code ServiceLoader}.
 *
 * @implSpec R-VND-04, R-VND-05, R-EXE-03, R-COL-12, R-PAG-05, R-VND-12, R-VND-13, R-VND-14, R-VND-20, R-VND-23, D-119
 */
@Incubating
public final class HibernateProviderSupport implements ProviderSupport {

    /**
     * The tables an entity reads, per factory and entity class (R-VND-13, D-109): walking every entity descriptor is
     * too costly to repeat per bulk-write statement, so the result is cached. Weak on the factory, so a closed one
     * does not stay reachable; the entity classes stay reachable as long as their class loader.
     */
    private static final Map<EntityManagerFactory, Map<Class<?>, Set<String>>> TABLES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final System.Logger LOG = System.getLogger(HibernateProviderSupport.class.getName());

    /**
     * The treat renderer per factory: its mapping is read once, not per executor (R-VND-26). Weak on the factory,
     * and the renderer keeps no reference to it, so a closed one does not stay reachable.
     */
    private static final Map<EntityManagerFactory, TreatRenderer> TREATS =
            Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * Set by {@link #offlineProperties} alone: the factory is the portability dry run's, so the treat renderer gives
     * the table's answer alone and skips the statement preflight, never run over an offline boot (R-VND-26, D-163).
     */
    static final String OFFLINE_BOOT = "com.rey.modelquery.hibernate.offline_boot";

    /**
     * The value {@link #offlineProperties} sets {@link #OFFLINE_BOOT} to: compared by identity, so no setting a user
     * writes, {@code "true"} included, skips the preflight (D-163).
     */
    private static final Object OFFLINE_TOKEN = new Object();

    /** The factories already warned about a disabled treated path, so one WARN per factory (R-VND-26). */
    private static final Set<EntityManagerFactory> TREATS_WARNED =
            Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>()));

    /** The factories already warned about operator values bound without an operand binder, one WARN each. */
    private static final Set<EntityManagerFactory> OPERANDS_WARNED =
            Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>()));

    /**
     * The binder for the running Hibernate, its constructor found once rather than per executor; in a holder, as
     * {@link Inserts} is, so the provider stays loadable without Hibernate.
     */
    private static final class Operands {
        static final Optional<HibernateOperandBinder> INSTANCE = HibernateOperandBinder.of(Version.getVersionString());
    }

    /** In a holder, as {@link DefaultNullPrecedence} is, so the provider stays loadable without Hibernate. */
    private static final class Inserts {
        static final InsertSupport INSTANCE = new HibernateInsertSupport();
    }

    /** In a holder, as {@link Inserts} is, so the provider stays loadable without Hibernate. */
    private static final class EntityWrites {
        static final EntityWriteSupport INSTANCE = new HibernateEntityWriteSupport();
    }

    /** In a holder, as {@link Inserts} is, so the provider stays loadable without Hibernate. */
    private static final class Locks {
        static final LockSupport INSTANCE = new HibernateLockSupport();
    }

    /**
     * {@code SessionFactoryOptions.getDefaultNullPrecedence()}, whose return type differs between Hibernate 6 and 7.
     * In a holder so the provider stays loadable without Hibernate on the class path (R-VND-04).
     */
    private static final class DefaultNullPrecedence {
        static final Method METHOD;

        static {
            try {
                METHOD = SessionFactoryOptions.class.getMethod("getDefaultNullPrecedence");
            } catch (NoSuchMethodException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    @Override
    public boolean supports(EntityManagerFactory emf) {
        return sessionFactory(emf).isPresent();
    }

    @Override
    public Optional<DatabaseVendor> detectVendor(EntityManagerFactory emf) {
        return sessionFactory(emf).map(sf -> vendorOf(sf.getJdbcServices().getDialect()));
    }

    /** The vendor of {@code dialect}, most specific class first: MariaDB's dialect extends MySQL's. */
    static DatabaseVendor vendorOf(Dialect dialect) {
        if (dialect instanceof MariaDBDialect) {
            return DatabaseVendor.MARIADB;
        } else if (dialect instanceof MySQLDialect) {
            return DatabaseVendor.MYSQL;
        } else if (dialect instanceof PostgreSQLDialect) {
            return DatabaseVendor.POSTGRESQL;
        } else if (dialect instanceof H2Dialect) {
            return DatabaseVendor.H2;
        } else if (dialect instanceof OracleDialect) {
            return DatabaseVendor.ORACLE;
        } else if (dialect instanceof SQLServerDialect) {
            return DatabaseVendor.SQLSERVER;
        }
        return DatabaseVendor.OTHER;
    }

    @Override
    public Optional<CriteriaQuery<Long>> countQuery(CriteriaQuery<?> query) {
        // Another provider's query: the executor counts client-side.
        return query instanceof JpaCriteriaQuery<?> counted
                ? Optional.of(counted.createCountQuery())
                : Optional.empty();
    }

    @Override
    public Optional<NullPrecedenceRenderer> nullPrecedence() {
        return Optional.of(NullOrders.INSTANCE);
    }

    /**
     * Hibernate's {@code hibernate.order_by.default_null_ordering}, which it applies to every order rendered without a
     * null precedence, in both directions; empty when it is not set, or set to {@code none}.
     */
    @Override
    public Optional<NullPrecedence> defaultNullPrecedence(EntityManagerFactory emf) {
        return sessionFactory(emf).map(sf -> configuredNullPrecedence(sf.getSessionFactoryOptions()))
                .flatMap(HibernateProviderSupport::precedenceOf);
    }

    /**
     * {@code options}' default null precedence, read reflectively: Hibernate 6 returns
     * {@code org.hibernate.query.NullPrecedence}, Hibernate 7 {@code jakarta.persistence.criteria.Nulls}, so a direct
     * call compiled against one fails to link on the other.
     */
    private static Enum<?> configuredNullPrecedence(SessionFactoryOptions options) {
        try {
            return (Enum<?>) DefaultNullPrecedence.METHOD.invoke(options);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read Hibernate's default null precedence", e);
        }
    }

    /** {@code configured} as a precedence; empty for {@code NONE} or no setting at all. Both enums name the same. */
    private static Optional<NullPrecedence> precedenceOf(Enum<?> configured) {
        if (configured == null) {
            return Optional.empty();
        }
        return switch (configured.name()) {
            case "FIRST" -> Optional.of(NullPrecedence.FIRST);
            case "LAST" -> Optional.of(NullPrecedence.LAST);
            default -> Optional.empty();
        };
    }

    /**
     * {@code query}'s result stream, read by cursor {@code fetchSize} rows at a time through Hibernate's
     * {@code org.hibernate.fetchSize} hint (R-VND-12, D-108).
     */
    @Override
    public <T> Stream<T> resultStream(TypedQuery<T> query, int fetchSize) {
        return query.setHint(HibernateHints.HINT_FETCH_SIZE, fetchSize).getResultStream();
    }

    /**
     * The query spaces in {@code emf} of {@code entity} and of each entity subtype: every table reading it touches,
     * its joined supertables, secondary tables and subclass tables included, as {@link #normalised} names; empty for a
     * type that is not an entity there (R-VND-13, D-109).
     */
    @Override
    public Set<String> tablesOf(EntityManagerFactory emf, Class<?> entity) {
        return sessionFactory(emf).filter(sf -> sf.getMappingMetamodel().findEntityDescriptor(entity) != null)
                .map(sf -> TABLES.computeIfAbsent(emf, factory -> new ConcurrentHashMap<>())
                        .computeIfAbsent(entity, type -> tablesOf(sf, type)))
                .orElse(Set.of());
    }

    @Override
    @Incubating
    public Optional<Boolean> multiTableDelete(EntityManagerFactory emf, Class<?> entity) {
        try {
            return sessionFactory(emf).map(sf -> HibernateMutations.multiTableDelete(sf, entity));
        } catch (LinkageError moved) {
            return Optional.empty();
        }
    }

    @Override
    @Incubating
    public Optional<Set<String>> opaqueReadPaths(EntityManagerFactory emf, Class<?> entity) {
        try {
            return sessionFactory(emf).map(sf -> HibernateMutations.opaqueReadPaths(sf, entity));
        } catch (LinkageError moved) {
            return Optional.empty();
        }
    }

    @Override
    @Incubating
    public Optional<Map<String, String>> deleteRestrictions(EntityManagerFactory emf, Class<?> entity) {
        try {
            return emf == null ? Optional.empty() : sessionFactory(emf)
                    .flatMap(sf -> HibernateDeleteRestrictions.read(sf, entity));
        } catch (PersistenceException | LinkageError unavailable) {
            return Optional.empty();
        }
    }

    @Override
    @Incubating
    public Map<String, String> deleteFilters(EntityManager em, Class<?> entity) {
        try {
            var emf = em == null ? null : em.getEntityManagerFactory();
            return emf == null ? Map.of() : sessionFactory(emf)
                    .map(sf -> HibernateDeleteRestrictions.filters(sf, em, entity)).orElseGet(Map::of);
        } catch (LinkageError unavailable) {
            return Map.of();
        } catch (RuntimeException unreadable) {
            return Map.of("enabled filter", "");
        }
    }

    /**
     * {@link ForeignKeyColumn#LOCAL_COLUMN} when {@code toOne} of {@code entity} is a to-one whose foreign key is on
     * the entity's own table, in columns and not a formula, references its target's primary key, has no not-found
     * action and does not force a join of the target, from Hibernate's mapping: then {@code toOne.id} in a bulk
     * statement renders that column with no join, where a {@code referencedColumnName} of another column, a join
     * table, a secondary table, a formula or a not-found action renders a join (the M22.1 spike).
     * {@link ForeignKeyColumn#TARGET_JOINED} when Hibernate always joins the target ({@code @SoftDelete}, or on
     * Hibernate 7 {@code @SQLRestriction}), whatever the foreign key references and whichever table holds it, but not
     * for a not-found action, whose join is {@code LEFT}; {@link ForeignKeyColumn#PARENT_COLUMN} when the foreign key
     * is on a {@code JOINED} supertype's table and references the primary key without forcing a target join. For a path
     * below the to-one, {@code LOCAL_COLUMN} when its foreign key is on the entity's own table, whatever it references,
     * and Hibernate reads the path from it without joining: {@code toOne.code} for a {@code referencedColumnName} of
     * {@code code}, and not {@code toOne.id}. A to-one that is part of an {@code @EmbeddedId} or an {@code @IdClass} id
     * is answered by the same rules. {@code UNKNOWN} for a type that is not an entity in {@code emf}, or a path that
     * meets no to-one (R-COL-29, D-136, D-421, D-423).
     */
    @Override
    public ForeignKeyColumn foreignKeyColumn(EntityManagerFactory emf, Class<?> entity, String toOne) {
        return sessionFactory(emf).map(sf -> HibernateForeignKeys.column(sf, entity, toOne))
                .orElse(ForeignKeyColumn.UNKNOWN);
    }

    @Override
    public Destination foreignKeyDestination(EntityManagerFactory emf, Class<?> entity, String path, WriteUse use) {
        return sessionFactory(emf).map(sf -> HibernateForeignKeys.destination(sf, entity, path, use))
                .orElse(Destination.UNKNOWN);
    }

    /** The width of a physical foreign key on the owning side of a to-one (R-VND-13, D-433). */
    @Override
    public Optional<ForeignKeyMapping> foreignKeyMapping(EntityManagerFactory emf, Class<?> entity,
            String toOne) {
        return sessionFactory(emf).flatMap(sf -> HibernateForeignKeys.mapping(sf, entity, toOne));
    }

    @Override
    public KeyAssignment foreignKeyAssignment(EntityManagerFactory emf, Class<?> entity, String path) {
        return sessionFactory(emf).map(sf -> HibernateForeignKeys.assignment(sf, entity, path))
                .orElse(KeyAssignment.UNKNOWN);
    }

    @Override
    public Optional<ForeignKeyValues> foreignKeyValues(EntityManager em) {
        return sessionFactory(em.getEntityManagerFactory()).map(sf -> new HibernateForeignKeyValues(sf, em));
    }

    /** The root mapping and the paths of this write (R-VND-13). */
    @Override
    public Optional<List<WriteTrait>> writeTraits(EntityManagerFactory emf, Class<?> entity,
            Set<String> written, Set<String> conflictAssigned) {
        return sessionFactory(emf).flatMap(sf -> HibernateWriteTraits.of(sf, entity, written, conflictAssigned));
    }

    /** The query spaces of {@code entity} and its subtypes in {@code sf}, as {@link #normalised} names. */
    static Set<String> tablesOf(SessionFactoryImplementor sf, Class<?> entity) {
        SqlStringGenerationContext context = sf.getSqlStringGenerationContext();
        Set<String> tables = new LinkedHashSet<>();
        sf.getMappingMetamodel().forEachEntityDescriptor(persister -> {
            if (entity.isAssignableFrom(persister.getMappedClass())) {
                for (Serializable space : persister.getQuerySpaces()) {
                    normalised(space.toString(), context.getDefaultCatalog(), context.getDefaultSchema())
                            .ifPresent(tables::add);
                }
            }
        });
        return Set.copyOf(tables);
    }

    /**
     * {@code table} with each part unquoted ({@code "}, {@code `} or {@code []}) and, when it names one part, qualified
     * with {@code catalog} and {@code schema} where configured; empty for a sub-select, which names no table.
     */
    static Optional<String> normalised(String table, Identifier catalog, Identifier schema) {
        String trimmed = table.strip();
        if (trimmed.isEmpty() || trimmed.startsWith("(")) {
            return Optional.empty();
        }
        List<String> parts = parts(trimmed);
        if (parts.size() == 1) {
            if (schema != null) {
                parts.add(0, schema.getText());
            }
            if (catalog != null) {
                parts.add(0, catalog.getText());
            }
        }
        return Optional.of(String.join(".", parts));
    }

    /** The dot-separated parts of {@code name}, unquoted; a dot inside quotes does not separate. */
    private static List<String> parts(String name) {
        List<String> parts = new ArrayList<>();
        StringBuilder part = new StringBuilder();
        char close = 0;
        for (char c : name.toCharArray()) {
            if (close != 0) {
                if (c == close) {
                    close = 0;
                } else {
                    part.append(c);
                }
            } else if (c == '"' || c == '`') {
                close = c;
            } else if (c == '[') {
                close = ']';
            } else if (c == '.') {
                parts.add(part.toString());
                part.setLength(0);
            } else {
                part.append(c);
            }
        }
        parts.add(part.toString());
        return parts;
    }

    private enum NullOrders implements NullPrecedenceRenderer {
        INSTANCE;

        @Override
        public Optional<Order> order(CriteriaBuilder cb, Expression<?> expression, boolean ascending,
                NullPrecedence precedence) {
            if (!(cb instanceof HibernateCriteriaBuilder hibernate)
                    || !(expression instanceof JpaExpression<?> sorted)) {
                return Optional.empty();
            }
            return Optional.of(hibernate.sort(sorted, ascending ? SortDirection.ASCENDING : SortDirection.DESCENDING,
                    hibernatePrecedence(precedence)));
        }

        @Override
        @Incubating
        public boolean emulates(CriteriaQuery<?> query, boolean ascending, NullPrecedence precedence) {
            if (!(query instanceof SqmSelectStatement<?> sqm)) {
                return precedence != NullPrecedence.DEFAULT;
            }
            var factory = sqm.nodeBuilder().getTypeConfiguration().getSessionFactory();
            Dialect dialect = factory.getJdbcServices().getDialect();
            if (dialect.supportsNullPrecedence()) {
                return false;
            }
            // Hibernate omits even an explicit precedence when it matches the dialect's ordering (D-348).
            if (precedence == NullPrecedence.DEFAULT) {
                precedence = precedenceOf(configuredNullPrecedence(factory.getSessionFactoryOptions()))
                        .orElse(NullPrecedence.DEFAULT);
            }
            var direction = ascending ? SortDirection.ASCENDING : SortDirection.DESCENDING;
            return !hibernatePrecedence(precedence).isDefaultOrdering(direction, dialect.getNullOrdering());
        }

        private static org.hibernate.query.NullPrecedence hibernatePrecedence(NullPrecedence precedence) {
            return switch (precedence) {
                case DEFAULT -> org.hibernate.query.NullPrecedence.NONE;
                case FIRST -> org.hibernate.query.NullPrecedence.FIRST;
                case LAST -> org.hibernate.query.NullPrecedence.LAST;
            };
        }
    }

    /** {@link HibernateInsertSupport}: the generator from the persister, and the insert statements (R-VND-14). */
    @Override
    public Optional<InsertSupport> inserts() {
        return Optional.of(Inserts.INSTANCE);
    }

    /**
     * {@link HibernateEntityWriteSupport}: {@code Hibernate.unproxy}, and the persister's property access, which
     * enhanced dirty tracking sees (R-WRT-42, D-119).
     */
    @Override
    public Optional<EntityWriteSupport> entityWrites() {
        return Optional.of(EntityWrites.INSTANCE);
    }

    /** {@link HibernateLockSupport}: the dialect decides what renders, and {@code followOnLocking=false} (R-VND-15). */
    @Override
    public Optional<LockSupport> locks() {
        return Optional.of(Locks.INSTANCE);
    }

    /** {@link HibernateConstantRenderer}: the attribute's mapping in {@code emf}'s metamodel (R-VND-16). */
    @Override
    public Optional<ConstantRenderer> constants(EntityManagerFactory emf) {
        return sessionFactory(emf).map(HibernateConstantRenderer::new);
    }

    /**
     * {@link HibernateTreatRenderer} on the 6.6.x and 7.4.x lines, outside compliance mode (R-VND-26, AC-VND-16).
     * Empty, so every treated node is {@code MQ4014}, on any other minor line or under
     * {@code hibernate.jpa.compliance.query=true}; a WARN names the reason, once per factory. The renderer is built
     * once per factory and shared.
     */
    @Override
    @Incubating
    public Optional<TreatRenderer> treats(EntityManagerFactory emf) {
        return treats(emf, Version.getVersionString());
    }

    /** {@link #treats(EntityManagerFactory)} for the Hibernate {@code version} given, a test seam. */
    static Optional<TreatRenderer> treats(EntityManagerFactory emf, String version) {
        Optional<SessionFactoryImplementor> factory = sessionFactory(emf);
        if (factory.isEmpty()) {
            return Optional.empty();
        }
        if (!treatsLine(version)) {
            return warn(emf, "Hibernate " + version + " is outside the measured 6.6.x and 7.4.x lines");
        }
        if (factory.get().getSessionFactoryOptions().getJpaCompliance().isJpaQueryComplianceEnabled()) {
            return warn(emf, "hibernate.jpa.compliance.query=true");
        }
        return Optional.of(TREATS.computeIfAbsent(emf, key -> new HibernateTreatRenderer(factory.get())));
    }

    /** Whether {@code version} is on the 6.6.x or 7.4.x line, the CI matrix's minor lines (R-VND-26, R-VND-24). */
    static boolean treatsLine(String version) {
        if (version == null) {
            return false;
        }
        String[] parts = version.split("\\.");
        return parts.length > 2 && ("6".equals(parts[0]) && "6".equals(parts[1])
                || "7".equals(parts[0]) && "4".equals(parts[1]));
    }

    /**
     * {@link HibernateOperandBinder} on the 6.6.x and 7.4.x lines, the ones its two line differences were measured on
     * (R-VND-24, D-170). Empty on any other minor line, so an operator's value binds only where its binding doesn't
     * depend on the mapping, the rest {@code MQ1502}; a WARN names the reason, once per factory.
     */
    @Override
    @Incubating
    public Optional<OperandBinder> operands(EntityManagerFactory emf) {
        return operands(emf, Version.getVersionString(), () -> Operands.INSTANCE);
    }

    /** {@link #operands(EntityManagerFactory)} for the Hibernate {@code version} given, a test seam. */
    static Optional<OperandBinder> operands(EntityManagerFactory emf, String version) {
        return operands(emf, version, () -> HibernateOperandBinder.of(version));
    }

    /** {@code binders}' binder, asked for only on a measured line, or empty with the WARN naming why. */
    private static Optional<OperandBinder> operands(EntityManagerFactory emf, String version,
            Supplier<Optional<HibernateOperandBinder>> binders) {
        if (sessionFactory(emf).isEmpty()) {
            return Optional.empty();
        }
        if (!treatsLine(version)) {
            return warnOperands(emf, "Hibernate " + version + " is outside the measured 6.6.x and 7.4.x lines");
        }
        Optional<OperandBinder> binder = binders.get().map(OperandBinder.class::cast);
        return binder.isPresent() ? binder
                : warnOperands(emf, "Hibernate " + version + " has no JpaCriteriaParameter(String, BindableType,"
                        + " boolean, NodeBuilder)");
    }

    /**
     * Whether Hibernate renders {@code feature} on {@code emf} (R-VND-23): {@code ILIKE} by the dialect, true when
     * its {@code supportsCaseInsensitiveLike()} (PostgreSQL, H2, CockroachDB), whose {@code ilike} is
     * native, and false elsewhere, where
     * Hibernate emulates it as {@code lower(col) like lower(?)}; a pattern feature by looking its {@code mq_*}
     * functions up in the factory's registry, so it is true exactly where {@link HibernateOperatorFunctions}
     * registered them, whatever a custom profile says. False for another provider's factory.
     */
    @Override
    @Incubating
    public boolean operators(EntityManagerFactory emf, OperatorFeature feature) {
        Optional<SessionFactoryImplementor> factory = sessionFactory(emf);
        if (factory.isEmpty()) {
            return false;
        }
        if (feature == OperatorFeature.ILIKE) {
            Dialect dialect = factory.get().getJdbcServices().getDialect();
            return dialect.supportsCaseInsensitiveLike();
        }
        List<String> functions = HibernateOperatorFunctions.functions(feature);
        SqmFunctionRegistry registry = factory.get().getQueryEngine().getSqmFunctionRegistry();
        return !functions.isEmpty()
                && functions.stream().allMatch(name -> registry.findFunctionDescriptor(name) != null);
    }

    /**
     * Whether the dialect renders a window function, its {@code supportsWindowFunctions()}, so the page statement can
     * carry {@code count(1) over ()} (R-VND-27, R-EXE-15); {@link #sources()} is unconditional, so the two facts agree.
     * False for another provider's factory.
     */
    @Override
    @Incubating
    public boolean inlineCounts(EntityManagerFactory emf) {
        return sessionFactory(emf).map(sf -> sf.getJdbcServices().getDialect().supportsWindowFunctions())
                .orElse(false);
    }

    /**
     * Whether the session factory's options inline a criteria value,
     * {@code hibernate.criteria.value_handling_mode=inline} (R-VND-28), on either line, whether or not
     * {@link #operands} serves it. False for another provider's factory.
     */
    @Override
    @Incubating
    public boolean inlinesValues(EntityManagerFactory emf) {
        return sessionFactory(emf)
                .map(sf -> sf.getSessionFactoryOptions().getCriteriaValueHandlingMode() == ValueHandlingMode.INLINE)
                .orElse(false);
    }

    /** {@link HibernateSequenceRenderer}: the dialect's own sequence call (R-VND-18). */
    @Override
    public Optional<SequenceRenderer> sequences(EntityManagerFactory emf) {
        return sessionFactory(emf).map(sf -> new HibernateSequenceRenderer(sf.getJdbcServices().getDialect()));
    }

    /** {@link HibernateMutations}: Hibernate's own mutation translation and execution (R-WRT-50, R-VND-17). */
    @Override
    public Optional<ReturningSupport> returning() {
        return Optional.of(HibernateMutations.INSTANCE);
    }

    /** {@link HibernateSourceRenderer}: {@code with(...)} and {@code from(cte)}, identical on both lines (R-SRC-12). */
    @Override
    public Optional<SourceRenderer> sources() {
        return Optional.of(HibernateSourceRenderer.INSTANCE);
    }

    @Override
    @Incubating
    public Optional<EntityJoinRenderer> entityJoins() {
        return Optional.of(HibernateEntityJoinRenderer.INSTANCE);
    }

    @Override
    @Incubating
    public Optional<List<UniqueKey>> uniqueKeys(EntityManagerFactory emf, Class<?> entity) {
        return sessionFactory(emf).flatMap(factory -> HibernateUniqueKeys.uniqueKeys(factory, entity));
    }

    @Override
    public Optional<PhysicalKey> physicalKey(EntityManagerFactory emf, Class<?> entity, Set<String> attributes) {
        var mapping = sessionFactory(emf).map(factory -> factory.getMappingMetamodel().findEntityDescriptor(entity));
        if (mapping.isEmpty() || mapping.get() instanceof UnionSubclassEntityPersister) {
            return Optional.empty();
        }
        String table = null;
        Set<String> columns = new LinkedHashSet<>();
        for (String attribute : attributes) {
            try {
                var column = HibernateMutations.selectable(mapping.get(), attribute);
                String read = column.getCustomReadExpression();
                if (column.isFormula() || (read != null && !read.equals(Template.TEMPLATE
                        + "." + column.getSelectionExpression()))
                        || hasColumnReadTransform(emf.getMetamodel().managedType(entity), attribute)
                        || (table != null && !table.equals(column.getContainingTableExpression()))) {
                    return Optional.empty();
                }
                var jdbc = column.getJdbcMapping();
                Class<?> mappedType = jdbc.getMappedJavaType().getJavaTypeClass();
                var jdbcType = jdbc.getJdbcType();
                if (jdbc.getValueConverter() == null && (!mappedType.equals(jdbc.getJdbcJavaType().getJavaTypeClass())
                        || (Number.class.isAssignableFrom(mappedType) && jdbcType.isString())
                        || (CharSequence.class.isAssignableFrom(mappedType) && jdbcType.isNumber()))) {
                    return Optional.empty();
                }
                table = column.getContainingTableExpression();
                columns.add(column.getSelectionExpression());
            } catch (ModelQueryDefinitionException | IllegalArgumentException unavailable) {
                return Optional.empty();
            }
        }
        return table == null || columns.size() != attributes.size()
                ? Optional.empty() : Optional.of(new PhysicalKey(table, columns));
    }

    // An explicit identity read can have the same Hibernate template as the default column read.
    private static boolean hasColumnReadTransform(ManagedType<?> type, String path) {
        for (String segment : path.split("\\.")) {
            SingularAttribute<?, ?> attribute = type.getSingularAttribute(segment);
            if (attribute.getJavaMember() instanceof AnnotatedElement member) {
                for (ColumnTransformer transform : member.getAnnotationsByType(ColumnTransformer.class)) {
                    if (!transform.read().isEmpty()) {
                        return true;
                    }
                }
            }
            if (!(attribute.getType() instanceof ManagedType<?> nested)) {
                return false;
            }
            type = nested;
        }
        return false;
    }

    @Override
    public <T> Optional<T> withReadSavepoint(EntityManager em, ReadProbe<T> probe) throws SQLException {
        if (!em.isJoinedToTransaction()) {
            return Optional.empty();
        }
        try {
            return em.unwrap(Session.class).doReturningWork(connection -> {
                try {
                    return probeAtSavepoint(connection, probe);
                } catch (SQLException failed) {
                    // The probe owner logs the failure after recovery, once for this mapped key.
                    throw new ReadProbeFailure(failed);
                }
            });
        } catch (ReadProbeFailure failed) {
            throw (SQLException) failed.getCause();
        }
    }

    private static final class ReadProbeFailure extends RuntimeException {
        private ReadProbeFailure(SQLException cause) {
            super(cause);
        }
    }

    private static <T> Optional<T> probeAtSavepoint(Connection connection, ReadProbe<T> probe) throws SQLException {
        if (connection.getAutoCommit()) {
            return Optional.empty();
        }
        var savepoint = connection.setSavepoint();
        try {
            T result = probe.run(connection);
            connection.releaseSavepoint(savepoint);
            return Optional.ofNullable(result);
        } catch (SQLException | RuntimeException failed) {
            try {
                connection.rollback(savepoint);
                connection.releaseSavepoint(savepoint);
            } catch (SQLException recovery) {
                failed.addSuppressed(recovery);
            }
            throw failed;
        }
    }

    /** Ordered scalar sub-queries through the same Criteria methods on both Hibernate lines (R-VND-25). */
    @Override
    @Incubating
    public Optional<SubqueryRenderer> subqueries() {
        return Optional.of(new SubqueryRenderer() {
            @Override
            @Incubating
            public <C> Expression<C> firstRow(CriteriaBuilder cb, Subquery<C> sub, List<Order> order) {
                JpaSubQuery<C> query = (JpaSubQuery<C>) sub;
                try {
                    query.orderBy(order);
                    return query.fetch(1);
                } catch (IllegalStateException e) {
                    throw new ModelQueryConfigurationException(MqCode.MQ4014,
                            "ordered scalar sub-queries require hibernate.jpa.compliance.query=false", e);
                }
            }
        });
    }

    /** SQM includes entity joins and joins below treated paths that JPA can omit (R-VND-36). */
    @Override
    @Incubating
    public Optional<Boolean> hasRightOrFullJoin(From<?, ?> parent) {
        return HibernateHiddenJoins.hasRightOrFullJoin(parent);
    }

    /** Hibernate's {@code notDistinctFrom} and {@code distinctFrom}, on both lines (R-VND-30). */
    @Override
    @Incubating
    public Optional<NullSafeEqualityRenderer> nullSafeEquality() {
        return Optional.of(new NullSafeEqualityRenderer() {
            @Override
            @Incubating
            public Predicate notDistinctFrom(CriteriaBuilder cb, Expression<?> a, Expression<?> b) {
                return ((HibernateCriteriaBuilder) cb).notDistinctFrom(a, b);
            }

            @Override
            @Incubating
            public Predicate distinctFrom(CriteriaBuilder cb, Expression<?> a, Expression<?> b) {
                return ((HibernateCriteriaBuilder) cb).distinctFrom(a, b);
            }
        });
    }

    /**
     * Hibernate's {@code FILTER (WHERE ...)} aggregates, on both lines (R-VND-30, R-AGG-17): rendered natively where
     * the dialect has the clause and as Hibernate's own CASE emulation elsewhere. A {@code countDistinct} has no
     * filtered overload, so it keeps the engine's CASE form. A row count renders {@code count(*)} (R-AGG-19).
     */
    @Override
    @Incubating
    public Optional<AggregateRenderer> aggregates() {
        return Optional.of(new AggregateRenderer() {
            @Override
            @Incubating
            @SuppressWarnings({"unchecked", "rawtypes"})
            public Expression<?> filtered(CriteriaBuilder cb, AggregateField.Kind kind, Expression<?> argument,
                    Predicate condition) {
                var hcb = (HibernateCriteriaBuilder) cb;
                var filter = (JpaPredicate) condition;
                return switch (kind) {
                    case COUNT -> hcb.count(argument, filter);
                    case SUM, SUM_AS_LONG -> hcb.sum((Expression) argument, filter);
                    case AVG -> hcb.avg((Expression) argument, filter);
                    case MIN -> hcb.functionAggregate("min", argument.getJavaType(), filter, argument);
                    case MAX -> hcb.functionAggregate("max", argument.getJavaType(), filter, argument);
                    default -> AggregateRenderer.super.filtered(cb, kind, argument, condition);
                };
            }

            @Override
            @Incubating
            public Expression<?> firstBy(CriteriaBuilder cb, Expression<?> value, List<Order> orders) {
                return firstElement(cb, value, orders, null);
            }

            @Override
            @Incubating
            public Expression<?> firstBy(CriteriaBuilder cb, Expression<?> value, List<Order> orders,
                    Predicate filter) {
                return firstElement(cb, value, orders, (JpaPredicate) filter);
            }

            /**
             * {@code array_agg(value order by ...)[1]}: the ordered array, then the registered first-element pattern
             * called with no result type, so Hibernate types it as the array's element and a converter applies. The
             * first key goes to {@code arrayAgg}, the rest, the root's id among them, onto its within-group order.
             */
            @SuppressWarnings({"unchecked", "rawtypes"})
            private Expression<?> firstElement(CriteriaBuilder cb, Expression<?> value, List<Order> orders,
                    JpaPredicate filter) {
                var hcb = (HibernateCriteriaBuilder) cb;
                var head = (JpaOrder) orders.get(0);
                JpaExpression<Object[]> array = filter == null
                        ? hcb.arrayAgg(head, (Expression<Object>) value)
                        : hcb.arrayAgg(head, filter, (Expression<Object>) value);
                var within = ((SqmOrderedSetAggregateFunction<?>) array).getWithinGroup();
                for (Order rest : orders.subList(1, orders.size())) {
                    within.addSortSpecification((SqmSortSpecification) rest);
                }
                return hcb.function(HibernateOperatorFunctions.FIRST_ELEMENT, null, array);
            }

            /**
             * {@code sum(x) / count(x)} with the numerator typed {@code BigDecimal} (R-AGG-18): every vendor divides
             * exactly. An integer input is cast to {@code numeric} first, since integer division truncates on
             * PostgreSQL and H2; a {@code BigDecimal} is not, as the cast's default scale would round it.
             */
            @Override
            @Incubating
            @SuppressWarnings({"unchecked", "rawtypes"})
            public Expression<BigDecimal> exactAverage(CriteriaBuilder cb, Expression<? extends Number> argument) {
                var hcb = (HibernateCriteriaBuilder) cb;
                Class<?> type = argument.getJavaType();
                Expression<? extends Number> input = argument;
                if (type != BigDecimal.class) {
                    input = hcb.cast((JpaExpression<?>) argument, BigDecimal.class);
                }
                Expression<BigDecimal> sum = hcb.sum((Expression<BigDecimal>) input);
                return hcb.quot(sum, hcb.count(argument)).as(BigDecimal.class);
            }

            /** {@code count(*)} on both lines, from 6.4 (R-AGG-19). */
            @Override
            @Incubating
            public Expression<Long> rowCount(CriteriaBuilder cb, Expression<?> current) {
                return ((HibernateCriteriaBuilder) cb).count();
            }
        });
    }

    /**
     * Hibernate's offline boot, for any vendor but {@code OTHER} (R-VND-20, D-133, D-223): no JDBC metadata read and
     * no schema export at boot; the dialect resolved from the target's product name, so a unit's explicit
     * {@code hibernate.dialect} is overridden while its {@code hibernate.dialect_resolvers} still apply; the
     * provider's connection keys blanked (data source, URL/user/password, connection provider and multi-tenant
     * connection provider), so the stub DataSource stays the only connection; no global temporary tables created or
     * dropped at boot, whose failure H2's strategy swallows; and {@link #OFFLINE_BOOT}, so no treat preflight runs.
     */
    @Override
    public Optional<Map<String, Object>> offlineProperties(DatabaseVendor vendor) {
        if (vendor == DatabaseVendor.OTHER) {
            return Optional.empty();
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(AvailableSettings.ALLOW_METADATA_ON_BOOT, "false");
        properties.put(AvailableSettings.HBM2DDL_AUTO, "none");
        properties.put(AvailableSettings.DIALECT, "");
        properties.put(AvailableSettings.CONNECTION_PROVIDER, "");
        properties.put(AvailableSettings.MULTI_TENANT_CONNECTION_PROVIDER, null);
        properties.put(AvailableSettings.DATASOURCE, null);
        properties.put(AvailableSettings.URL, "");
        properties.put(AvailableSettings.USER, "");
        properties.put(AvailableSettings.PASS, "");
        properties.put(AvailableSettings.DRIVER, "");
        properties.put(AvailableSettings.JAKARTA_JDBC_URL, "");
        properties.put(AvailableSettings.JAKARTA_JDBC_USER, "");
        properties.put(AvailableSettings.JAKARTA_JDBC_PASSWORD, "");
        properties.put(AvailableSettings.JAKARTA_JDBC_DRIVER, "");
        properties.put("jakarta.persistence.nonJtaDataSource", null);
        properties.put("jakarta.persistence.jtaDataSource", null);
        properties.put("javax.persistence.nonJtaDataSource", null);
        properties.put("javax.persistence.jtaDataSource", null);
        properties.put("javax.persistence.jdbc.url", "");
        properties.put("javax.persistence.jdbc.user", "");
        properties.put("javax.persistence.jdbc.password", "");
        properties.put("javax.persistence.jdbc.driver", "");
        // GlobalTemporaryTableStrategy's keys; the type itself is internal (D-132), the keys are settings.
        properties.put("hibernate.query.mutation_strategy.global_temporary.create_tables", "false");
        properties.put("hibernate.query.mutation_strategy.global_temporary.drop_tables", "false");
        properties.put(OFFLINE_BOOT, OFFLINE_TOKEN);
        return Optional.of(Collections.unmodifiableMap(properties));
    }

    /**
     * The database version of the dialect {@code emf} boots with, such as {@code "8.0"} or {@code "2.1.214"},
     * read from Hibernate's {@link org.hibernate.dialect.Dialect#getVersion()}.
     */
    @Override
    public Optional<String> dialectVersion(EntityManagerFactory emf) {
        return sessionFactory(emf).map(sf -> {
            var version = sf.getJdbcServices().getDialect().getVersion();
            int major = version.getDatabaseMajorVersion();
            int minor = version.getDatabaseMinorVersion();
            int micro = version.getDatabaseMicroVersion();
            return micro > 0 ? major + "." + minor + "." + micro : major + "." + minor;
        });
    }

    /** The value {@link #OFFLINE_BOOT} holds on the portability dry run's offline boot alone (D-163). */
    static Object offlineToken() {
        return OFFLINE_TOKEN;
    }

    /**
     * The session factory name of {@code emf}, or empty when it has none or is blank. Read from the factory's options,
     * the only way {@link SessionFactory} gives it on 6.6, where it has no {@code getName()}.
     */
    @Override
    public Optional<String> factoryName(EntityManagerFactory emf) {
        try {
            String name = emf.unwrap(SessionFactory.class).getSessionFactoryOptions().getSessionFactoryName();
            return Optional.ofNullable(name).filter(named -> !named.isBlank());
        } catch (PersistenceException notHibernate) {
            return Optional.empty();
        }
    }

    /** {@code emf} as Hibernate's factory, or empty when it is not Hibernate's (R-VND-14, R-WRT-50). */
    static Optional<SessionFactoryImplementor> sessionFactory(EntityManagerFactory emf) {
        try {
            return Optional.ofNullable(emf.unwrap(SessionFactoryImplementor.class));
        } catch (PersistenceException notHibernate) {
            return Optional.empty();
        }
    }

    /** Empty, and one WARN naming why operator values bind without the column's mapping (R-VND-24). */
    private static Optional<OperandBinder> warnOperands(EntityManagerFactory emf, String reason) {
        if (OPERANDS_WARNED.add(emf)) {
            LOG.log(System.Logger.Level.WARNING, "MQ1502: operator values are not typed by their column: " + reason);
        }
        return Optional.empty();
    }

    /** Empty, and one WARN naming why a treated path is disabled (R-VND-26). */
    private static Optional<TreatRenderer> warn(EntityManagerFactory emf, String reason) {
        if (TREATS_WARNED.add(emf)) {
            LOG.log(System.Logger.Level.WARNING, "MQ4014: treated paths are disabled: " + reason);
        }
        return Optional.empty();
    }
}
