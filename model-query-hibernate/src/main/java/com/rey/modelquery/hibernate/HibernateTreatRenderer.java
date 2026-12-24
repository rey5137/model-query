package com.rey.modelquery.hibernate;

import com.rey.modelquery.annotations.Incubating;
import com.rey.modelquery.core.ExpectedNarrowing;
import com.rey.modelquery.core.StatementShape;
import com.rey.modelquery.core.TreatRenderer;
import com.rey.modelquery.core.TreatSite;
import com.rey.modelquery.core.TreatUse;
import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.EntityManager;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.SecondaryTables;
import jakarta.persistence.criteria.CollectionJoin;
import jakarta.persistence.criteria.CommonAbstractCriteria;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.ListJoin;
import jakarta.persistence.criteria.MapJoin;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.SetJoin;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hibernate.Session;
import org.hibernate.Version;
import org.hibernate.annotations.DiscriminatorOptions;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.metamodel.mapping.AttributeMapping;
import org.hibernate.metamodel.mapping.DiscriminatedAssociationModelPart;
import org.hibernate.metamodel.mapping.EmbeddableValuedModelPart;
import org.hibernate.metamodel.mapping.EntityAssociationMapping;
import org.hibernate.metamodel.mapping.EntityMappingType;
import org.hibernate.metamodel.mapping.ManagedMappingType;
import org.hibernate.metamodel.mapping.PluralAttributeMapping;
import org.hibernate.persister.entity.AbstractEntityPersister;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.persister.entity.JoinedSubclassEntityPersister;
import org.hibernate.persister.entity.SingleTableEntityPersister;
import org.hibernate.persister.entity.UnionSubclassEntityPersister;
import org.hibernate.query.spi.QueryImplementor;
import org.hibernate.query.spi.SqmQuery;
import org.hibernate.query.sqm.spi.BaseSemanticQueryWalker;
import org.hibernate.query.sqm.tree.domain.SqmPath;
import org.hibernate.query.sqm.tree.domain.SqmTreatedPath;
import org.hibernate.query.sqm.tree.from.SqmFrom;
import org.hibernate.query.sqm.tree.predicate.SqmPredicate;
import org.hibernate.query.sqm.tree.select.SqmQuerySpec;
import org.hibernate.query.sqm.tree.select.SqmSelectStatement;
import org.hibernate.type.ComponentType;
import org.hibernate.type.EntityType;
import org.hibernate.type.OneToOneType;
import org.hibernate.type.Type;

/**
 * Hibernate's {@link TreatRenderer} (R-VND-26): {@code treat} through {@code CriteriaBuilder#treat}, and
 * {@code refusal} from the cells RFC 0016's spike measured on 6.6 and 7.4, all three Tier-1 vendors and every
 * strategy, keyed by shape, anchoring, use set, strategy, mapping variant and, on {@code SINGLE_TABLE}, whether the
 * attribute's column is shared (AC-COL-51). The mapping gates of AC-VND-18 refuse a whole hierarchy. Anything the
 * table doesn't name is refused. {@code preflight} translates a select statement to Hibernate's SQL AST through the
 * line's adapter ({@link PreflightTranslation}), with no JDBC call, and refuses it when {@link TreatPreflight} finds a
 * node it reads untreated narrowed, a sub-select root narrowed that the engine did not declare, or a shape it does not
 * recognise. It never widens the table: {@code refusal} runs
 * first, and the preflight after it.
 *
 * <p>The mapping is read from the entity persisters once, when the renderer is built; it is immutable and holds no
 * reference to the factory, so one instance serves every thread and is cached per factory. On {@code SINGLE_TABLE} a
 * dotted path's column is its first segment's, and a join or path through a shared column is refused. Nothing a
 * preflight computes is kept: each call translates and walks its statement again.
 *
 * @implSpec R-VND-26, AC-VND-17, AC-VND-18, AC-VND-21, AC-COL-51
 */
final class HibernateTreatRenderer implements TreatRenderer {

    /** The anchored {@code CONTENT} cells: {@code READ} rows of {@code rfc/0016-spike-data/renderer-allowlist.tsv}. */
    private static final Set<Set<TreatUse>> CONTENT = cells(predicates(), List.of(
            "SELECT", "ORDER", "SELECT+EXPRESSION", "ORDER+EXPRESSION", "PREDICATE+EXPRESSION",
            "SELECT+LEFT_JOIN", "ORDER+LEFT_JOIN", "PREDICATE+LEFT_JOIN", "NULL_TEST+LEFT_JOIN",
            "NULL_TEST+NEGATED+LEFT_JOIN", "PREDICATE+NULL_TEST+DISJUNCTION+LEFT_JOIN",
            "SELECT+INNER_JOIN", "ORDER+INNER_JOIN", "PREDICATE+INNER_JOIN", "NULL_TEST+INNER_JOIN",
            "NULL_TEST+NEGATED+INNER_JOIN", "PREDICATE+NULL_TEST+DISJUNCTION+INNER_JOIN",
            // A correlated count's column over its own treated root (R-COL-31). The spike's LEFT-joined count read
            // its target from an untreated sub-select root, which the engine reports unanchored; an anchored site
            // with LEFT_JOIN treats twice, which nobody ran, so that set is refused (D-156).
            "SELECT+AGGREGATE+SUBQUERY"));

    /**
     * The anchored {@code COUNT} cells: the spike's count rows, the three null-accepting sets measured as
     * {@code count(root.id)} ({@code S2_FRESH_COUNT_ID}), and a treated join a count keeps ({@code COUNT_DERIVED}).
     */
    private static final Set<Set<TreatUse>> COUNT = cells(predicates(), List.of(
            "PREDICATE+LEFT_JOIN", "NULL_TEST+LEFT_JOIN", "NULL_TEST+NEGATED+LEFT_JOIN",
            "PREDICATE+NULL_TEST+DISJUNCTION+LEFT_JOIN",
            "PREDICATE+INNER_JOIN", "NULL_TEST+INNER_JOIN", "NULL_TEST+NEGATED+INNER_JOIN",
            "PREDICATE+NULL_TEST+DISJUNCTION+INNER_JOIN"));

    /**
     * A treated join's own site in a count ({@code COUNT_DERIVED FROM_*_JOIN}): its attribute is the path the count
     * joins below the treat, if any (D-407).
     */
    private static final Set<Set<TreatUse>> COUNT_JOINS = cells(List.of(), List.of("INNER_JOIN", "LEFT_JOIN"));

    /**
     * The {@code TYPE} cells of a content statement: the {@code READ} rows the spike's table marks {@code ALLOW}, the
     * order only where the persister maps a discriminator, and a type predicate under an {@code or}, measured in the
     * {@code COMBINED_TYPE_TREAT/OR} rows, which RFC 0016 §10 admits per site (D-158).
     */
    private static final Set<Set<TreatUse>> TYPE_CONTENT = cells(List.of(), List.of("TYPE+SELECT", "TYPE+ORDER",
            "TYPE+PREDICATE", "TYPE+PREDICATE+DISJUNCTION",
            "TYPE+PREDICATE+NEGATED+NULL_TEST+DISJUNCTION+LEFT_JOIN"));

    /** The {@code TYPE} cells of a count: its {@code COUNT} rows marked {@code ALLOW}, and the {@code or} above. */
    private static final Set<Set<TreatUse>> TYPE_COUNT = cells(List.of(), List.of("TYPE+PREDICATE",
            "TYPE+PREDICATE+DISJUNCTION", "TYPE+PREDICATE+NEGATED+NULL_TEST+DISJUNCTION+LEFT_JOIN"));

    /** The {@code TYPE} cells of a grouped statement: a type group key, selected or not ({@code GROUP_BY+TYPE}). */
    private static final Set<Set<TreatUse>> TYPE_GROUPED = cells(List.of(), List.of("TYPE+GROUP_BY",
            "TYPE+SELECT+GROUP_BY"));

    /**
     * The anchored {@code SOURCE_BODY} cells, on the core mappings and an unshared column only: the {@code READ}
     * rows {@code SELECT+SOURCE} and {@code NULL_TEST+SOURCE}, measured with the body reading the root id
     * ({@code S2_SOURCE_ID_ANCHOR=true}); the aggregate row is refused (R-SRC-20).
     */
    private static final Set<Set<TreatUse>> SOURCE_BODY = cells(List.of(), List.of("SELECT", "NULL_TEST"));

    /**
     * A {@code typeOf} field in an anchored source body, on the core mappings with a physical discriminator or a
     * union's type column: on {@code JOINED} without one it reads the root's class on every row (R-SRC-20, D-162).
     */
    private static final Set<Set<TreatUse>> TYPE_SOURCE_BODY = cells(List.of(), List.of("TYPE+SELECT"));

    /** The null-accepting count sets, measured as a root-id count on the core mappings only. */
    private static final Set<Set<TreatUse>> ROOT_ID_COUNTED =
            cells(List.of(), List.of("NULL_TEST", "NULL_TEST+NEGATED", "PREDICATE+NULL_TEST+DISJUNCTION"));

    /**
     * The shared-column {@code CONTENT} cells: the shared probes' select, order and predicate rows (AC-COL-51). None
     * with {@code SUBQUERY}: a path {@code exists} reads only columns on its path, an outer one inside it is
     * {@code MQ1302}, and a path through a shared column is refused, so no TCK case reaches them (D-156).
     */
    private static final Set<Set<TreatUse>> SHARED_CONTENT = cells(predicates(), List.of("SELECT", "ORDER",
            "SELECT+EXPRESSION")).stream().filter(cell -> !cell.contains(TreatUse.SUBQUERY))
            .collect(Collectors.toUnmodifiableSet());

    /**
     * The shared-column {@code COUNT} cells: only the {@code or} contexts that passed on the spike's count path (a
     * {@code DISJUNCTION}), less the null-accepting {@code ne} set a standalone predicate also reports; no root-id
     * count was measured on a shared column (RFC 0016 §10). The {@code exists} sets are refused, as in content.
     */
    private static final Set<Set<TreatUse>> SHARED_COUNT = minus(cells(predicates(), List.of()).stream()
            .filter(cell -> cell.contains(TreatUse.DISJUNCTION) && !cell.contains(TreatUse.SUBQUERY))
            .collect(Collectors.toUnmodifiableSet()), ROOT_ID_COUNTED);

    /** The count cells a mapping variant measured: its runs had no root-id count; its content cells are the core's. */
    private static final Set<Set<TreatUse>> VARIANT_COUNT = minus(COUNT, ROOT_ID_COUNTED);

    /** The preflight's line adapters, the newest first: at most one probes true on a Hibernate line (R-VND-26). */
    private static final List<PreflightTranslation> LINES = List.of(new Hibernate7Preflight(),
            new Hibernate6Preflight());

    private static final String IMPLICIT_FOR_JOINED = "hibernate.discriminator.implicit_for_joined";

    private static final String IGNORE_EXPLICIT_FOR_JOINED = "hibernate.discriminator.ignore_explicit_for_joined";

    private static final String FORCE_IN_SELECT = "hibernate.discriminator.force_in_select";

    /**
     * Each mapped entity class's hierarchy and attributes, read once from the persisters. It holds no reference to
     * the factory, so a renderer cached per factory doesn't keep a closed one reachable.
     */
    private final Map<Class<?>, Mapped> entities;

    /** The line adapter whose probe passed on the factory, or {@code null}, when every preflight is refused. */
    private final PreflightTranslation translation;

    /** Whether the factory is the portability dry run's offline boot, whose statements are not preflighted (D-163). */
    private final boolean offline;

    HibernateTreatRenderer(SessionFactoryImplementor factory) {
        this.translation = LINES.stream().filter(line -> line.probes(factory)).findFirst().orElse(null);
        Map<String, Object> properties = factory.getProperties();
        this.offline = properties.get(HibernateProviderSupport.OFFLINE_BOOT) == HibernateProviderSupport.offlineToken();
        boolean joinedSettings = on(properties.get(IMPLICIT_FOR_JOINED))
                || on(properties.get(IGNORE_EXPLICIT_FOR_JOINED));
        boolean forcing = on(properties.get(FORCE_IN_SELECT));
        Map<String, List<EntityPersister>> byRoot = new HashMap<>();
        factory.getMappingMetamodel().forEachEntityDescriptor(persister ->
                byRoot.computeIfAbsent(persister.getRootEntityName(), name -> new ArrayList<>()).add(persister));
        Map<Class<?>, Mapped> mapped = new HashMap<>();
        byRoot.forEach((name, members) -> {
            EntityPersister root = factory.getMappingMetamodel().getEntityDescriptor(name);
            Hierarchy hierarchy = hierarchy(root, members, joinedSettings, forcing);
            for (EntityPersister member : members) {
                // An entity class mapped under two entity names can't be told apart from a site: refused.
                mapped.merge(member.getMappedClass(), new Mapped(hierarchy, attributes(member), inherited(member)),
                        (first, second) -> new Mapped(Hierarchy.refused(member.getMappedClass().getName()
                                + " is mapped by more than one entity name"), Map.of(), Set.of()));
            }
        });
        this.entities = Map.copyOf(mapped);
    }

    @Override
    @Incubating
    @SuppressWarnings("unchecked")
    public <T, S extends T> From<?, S> treat(CriteriaBuilder cb, From<?, T> from, Class<S> subtype) {
        if (from instanceof Root<?>) {
            return cb.treat((Root<T>) from, subtype);
        }
        if (from instanceof ListJoin<?, ?>) {
            return cb.treat((ListJoin<?, T>) from, subtype);
        }
        if (from instanceof SetJoin<?, ?>) {
            return cb.treat((SetJoin<?, T>) from, subtype);
        }
        if (from instanceof CollectionJoin<?, ?>) {
            return cb.treat((CollectionJoin<?, T>) from, subtype);
        }
        if (from instanceof MapJoin<?, ?, ?>) {
            return cb.treat((MapJoin<?, ?, T>) from, subtype);
        }
        return cb.treat((Join<?, T>) from, subtype);
    }

    @Override
    @Incubating
    public boolean hasTreats(From<?, ?> node) {
        return node instanceof SqmFrom<?, ?> from && (!from.getSqmTreats().isEmpty()
                || treatedPath(from, Collections.newSetFromMap(new IdentityHashMap<>())));
    }

    // A treat of get("association") is registered on its parent as a reusable path, not a join (D-326).
    private static boolean treatedPath(SqmPath<?> path, Set<SqmPath<?>> seen) {
        return seen.add(path) && (path instanceof SqmTreatedPath<?, ?>
                || path.getReusablePaths().stream().anyMatch(child -> treatedPath(child, seen)));
    }

    @Override
    @Incubating
    public boolean hasPredicateTreats(Predicate predicate) {
        if (!(predicate instanceof SqmPredicate sqm)) {
            return true;
        }
        var walker = new BaseSemanticQueryWalker() {
            private boolean found;

            @Override
            public Object visitQuerySpec(SqmQuerySpec<?> spec) {
                // A callback-created subquery owns a separate FROM tree, outside the wrapper's root.
                if (spec.getFromClause().getRoots().stream().anyMatch(this::treatedTree)) {
                    found = true;
                    return spec;
                }
                return super.visitQuerySpec(spec);
            }

            private boolean treatedTree(SqmFrom<?, ?> from) {
                return hasTreats(from) || from.getSqmJoins().stream().anyMatch(this::treatedTree);
            }
        };
        try {
            sqm.accept(walker);
        } catch (UnsupportedOperationException unsupported) {
            return true; // A write cannot admit a predicate Hibernate cannot inspect (D-326).
        }
        return walker.found;
    }

    /** Hibernate exposes treated branches separately from JPA joins (R-SPR-20, D-322). */
    @Override
    @Incubating
    public List<From<?, ?>> treatedBranches(From<?, ?> node) {
        if (!(node instanceof SqmFrom<?, ?> from)) {
            return List.of();
        }
        // Keep the element type out of the bytecode: it differs between Hibernate 6 and 7.
        List<?> treats = from.getSqmTreats();
        List<From<?, ?>> branches = new ArrayList<>();
        treats.forEach(treat -> branches.add((From<?, ?>) treat));
        // Hibernate 7 also omits entity joins from getJoins(). They can carry treats and fetches too.
        var visible = node.getJoins();
        for (var join : from.getSqmJoins()) {
            if (!visible.contains(join)) {
                branches.add(join);
            }
        }
        return List.copyOf(branches);
    }

    @Override
    @Incubating
    public Optional<String> refusal(TreatSite site) {
        Set<TreatUse> uses = site.uses();
        if (uses.contains(TreatUse.CORRELATION)) {
            return Optional.of("a sub-select correlated on a treated outer node is not measured");
        }
        if (uses.contains(TreatUse.TYPE)) {
            return typeRefusal(site);
        }
        if (site.shape() != StatementShape.CONTENT && site.shape() != StatementShape.COUNT
                && site.shape() != StatementShape.SOURCE_BODY) {
            return Optional.of("no " + site.shape() + " cell is measured");
        }
        if (!site.anchored()) {
            return Optional.of("a statement that reads the root only through the treat is not measured");
        }
        Mapped entity = entities.get(site.entity());
        if (entity == null) {
            return Optional.of(site.entity().getName() + " is not a mapped entity");
        }
        Hierarchy hierarchy = entity.hierarchy();
        if (hierarchy.refusal().isPresent()) {
            return hierarchy.refusal();
        }
        boolean count = site.shape() == StatementShape.COUNT;
        boolean joined = count && COUNT_JOINS.contains(uses);
        if (site.attribute().isEmpty()) {
            return joined ? Optional.empty()
                    : Optional.of("an unmeasured use set for a treated join");
        }
        // A dotted path's columns are the first association's, its foreign key, or an embeddable's component's.
        String attribute = site.attribute().get();
        int dot = attribute.indexOf('.');
        String first = dot < 0 ? attribute : attribute.substring(0, dot);
        Mapped subtype = entities.get(site.subtype());
        Property read = subtype == null ? null : subtype.property(attribute);
        Optional<String> unrestricted = unrestricted(site.subtype(), attribute, hierarchy);
        if (unrestricted.isPresent()) {
            return unrestricted;
        }
        boolean shared = false;
        if (hierarchy.singleTable()) {
            if (read == null || !subtype.attributes().get(first).readable()) {
                return Optional.of(site.subtype().getSimpleName() + "." + first + " maps no column the renderer "
                        + "read, so whether another entity of the hierarchy maps it is unknown");
            }
            // A join of an embeddable itself goes through no column: what it holds is the entity's own row.
            boolean embeddable = joined && read.embeddable()
                    && read == subtype.attributes().get(attribute);
            shared = !embeddable && hierarchy.shared(read.columns());
            if (shared && (joined || dot >= 0 || read.association())) {
                return Optional.of("a join or path through a column another entity of the hierarchy maps is not "
                        + "measured");
            }
        }
        if (joined) {
            return read == null || read.joinable() ? Optional.empty()
                    : Optional.of("an unmeasured use set for a column no join goes through");
        }
        Set<Set<TreatUse>> cells;
        if (site.shape() == StatementShape.SOURCE_BODY) {
            if (shared || hierarchy.variant()) {
                return Optional.of("a source body was measured on the core mappings over an unshared column only");
            }
            cells = SOURCE_BODY;
        } else if (shared && hierarchy.variant()) {
            return Optional.of("a shared column in a mapping variant is not measured");
        } else if (shared) {
            cells = count ? SHARED_COUNT : SHARED_CONTENT;
        } else if (hierarchy.variant()) {
            cells = count ? VARIANT_COUNT : CONTENT;
        } else {
            cells = count ? COUNT : CONTENT;
        }
        if (cells.contains(uses)) {
            return Optional.empty();
        }
        return Optional.of(shared ? "an unmeasured use set for a column another entity of the hierarchy maps"
                : hierarchy.variant() ? "an unmeasured use set for this mapping variant" : "an unmeasured use set");
    }

    /**
     * Why {@code attribute}, a path below a treat to {@code subtype}, reads rows of types that don't have it (D-407).
     * Hibernate restricts to the subtype only what the treat itself is the left side of, and an embeddable's own join,
     * which would be, is never rendered. So a read below one is right only where every other row has {@code null}: in a
     * column that the subtype adds, and no other entity maps, or on {@code JOINED}, where the subtype's own table has
     * the id too. An embeddable of a supertype has the values of its rows, and an association on the id finds what
     * refers to them. An attribute that only a deeper subtype declares, which 6.6 joins, is restricted to
     * {@code subtype} and not to that one; on {@code SINGLE_TABLE} it is refused as one the renderer didn't read.
     */
    private Optional<String> unrestricted(Class<?> subtype, String attribute, Hierarchy hierarchy) {
        int dot = attribute.indexOf('.');
        String first = dot < 0 ? attribute : attribute.substring(0, dot);
        boolean union = !hierarchy.singleTable() && !hierarchy.ownTables();
        Mapped treated = entities.get(subtype);
        boolean deeper = treated != null && !treated.attributes().containsKey(first);
        List<Mapped> mapping = treated == null ? List.of() : !deeper ? List.of(treated) : entities.entrySet().stream().filter(entry -> subtype.isAssignableFrom(entry.getKey()))
                        .map(Map.Entry::getValue).filter(entity -> entity.attributes().containsKey(first)
                                && !entity.inherited().contains(first)).toList();
        for (Mapped entity : mapping) {
            Property top = entity.attributes().get(first);
            if (!top.embeddable()) {
                if (deeper && union && (top.onId() || hierarchy.shared(top.columns()))) {
                    return Optional.of("only a subtype of " + subtype.getSimpleName() + " maps " + first
                            + ", and Hibernate doesn't restrict the join to that one: treat to it");
                }
                continue;
            }
            if (dot < 0) {
                continue;
            }
            if (entity.inherited().contains(first)) {
                return Optional.of(first + " is an embeddable of a supertype of " + subtype.getSimpleName()
                        + ", and Hibernate doesn't restrict what is read below it to the subtype: read it through the "
                        + "supertype");
            }
            if (union) {
                return Optional.of("what is read below an embeddable of a TABLE_PER_CLASS hierarchy is not proved to "
                        + "be the subtype's own");
            }
            Property read = entity.property(attribute);
            if (!read.embeddable() && !read.readable()) {
                return Optional.of(attribute + " maps no column the renderer read, and Hibernate doesn't restrict what "
                        + "is read inside an embeddable to " + subtype.getSimpleName());
            }
            if (read.onId() && !hierarchy.ownTables()) {
                return Optional.of(attribute + " reads the id or joins on it from inside an embeddable, and Hibernate "
                        + "doesn't restrict it to " + subtype.getSimpleName() + ": use an entity join, or map the "
                        + "association on the entity");
            }
        }
        return Optional.empty();
    }

    /**
     * A {@code typeOf} or {@code ofType} site's refusal: its shape's measured {@code TYPE} cells, and an order over a
     * {@code JOINED} root without a discriminator, which renders {@code order by case ... end}, invalid on every
     * vendor and line (R-COL-36); and a count of type groups over such a root, which {@code createCountQuery} counts
     * without the subtype joins, so the engine counts those groups client-side (D-159).
     */
    private Optional<String> typeRefusal(TreatSite site) {
        Set<Set<TreatUse>> cells = switch (site.shape()) {
            case CONTENT -> TYPE_CONTENT;
            case COUNT -> TYPE_COUNT;
            case GROUPED, GROUPED_COUNT -> TYPE_GROUPED;
            case SOURCE_BODY -> TYPE_SOURCE_BODY;
            default -> null;
        };
        if (cells == null) {
            return Optional.of("no " + site.shape() + " cell is measured for a type read");
        }
        boolean grouped = site.shape() == StatementShape.GROUPED || site.shape() == StatementShape.GROUPED_COUNT;
        if (!grouped && !site.anchored()) {
            return Optional.of("a type read in a statement that doesn't read its root is not measured");
        }
        Mapped entity = entities.get(site.entity());
        if (entity == null) {
            return Optional.of(site.entity().getName() + " is not a mapped entity");
        }
        if (entity.hierarchy().refusal().isPresent()) {
            return entity.hierarchy().refusal();
        }
        if (site.shape() == StatementShape.SOURCE_BODY && entity.hierarchy().variant()) {
            return Optional.of("a type read in a source body was measured on the core mappings only");
        }
        if (!cells.contains(site.uses())) {
            return Optional.of("an unmeasured use set for a type read");
        }
        if (site.shape() == StatementShape.SOURCE_BODY && !entity.hierarchy().typeOrdered()) {
            return Optional.of("a typeOf in a source body over a JOINED root without a discriminator reads the "
                    + "root's class on every row; map a discriminator column or read it in the outer model");
        }
        if (site.shape() == StatementShape.GROUPED_COUNT && !entity.hierarchy().typeOrdered()) {
            return Optional.of("the provider's count of type groups on a JOINED root without a discriminator drops "
                    + "the subtype joins (createCountQuery), so the groups are counted client-side");
        }
        if (site.uses().contains(TreatUse.ORDER) && !entity.hierarchy().typeOrdered()) {
            return Optional.of("a typeOf order on a JOINED root without a discriminator renders an invalid "
                    + "order by case ... end; map a discriminator column or order by another column");
        }
        return Optional.empty();
    }

    @Override
    @Incubating
    public Optional<String> preflight(EntityManager em, CommonAbstractCriteria statement, StatementShape shape,
            List<ExpectedNarrowing> expected) {
        Objects.requireNonNull(em, "em");
        Objects.requireNonNull(statement, "statement");
        Objects.requireNonNull(shape, "shape");
        Objects.requireNonNull(expected, "expected");
        if (shape == StatementShape.WRITE || !(statement instanceof CriteriaQuery<?> select)) {
            return Optional.of("only a select statement is preflighted");
        }
        if (offline) {
            // The preflight was measured only at execution: offline the report is the table's answer alone (D-163).
            return Optional.empty();
        }
        if (translation == null) {
            return Optional.of("no preflight adapter translates statements on Hibernate " + Version.getVersionString());
        }
        try {
            QueryImplementor<?> query = em.unwrap(Session.class).createQuery(select).unwrap(QueryImplementor.class);
            if (!(query.unwrap(SqmQuery.class).getSqmStatement() instanceof SqmSelectStatement<?> sqm)) {
                return Optional.of("the statement is not translated as a select");
            }
            return TreatPreflight.walk(translation.translate(query.getSession().getFactory(), query, sqm),
                    List.copyOf(expected), sqm, query.getSession().getFactory());
        } catch (RuntimeException | LinkageError failed) {
            // Fails closed: a statement the adapter can't translate, or a line whose internals moved, is refused.
            return Optional.of("the statement could not be translated for the preflight: " + failed);
        }
    }

    /**
     * Reads a hierarchy's strategy, gates, variant and column owners from its persisters, which hold a mapping file's
     * facts as they hold an annotation's (AC-VND-18), and from the classes' annotations where a persister doesn't: a
     * subtype's restriction, a {@code TABLE_PER_CLASS} secondary table and {@code @DiscriminatorOptions(insert)}.
     * {@code forcing} is the setting that forces every discriminator, which a persister doesn't tell from a mapping's
     * own.
     */
    private static Hierarchy hierarchy(EntityPersister root, List<EntityPersister> members, boolean joinedSettings,
            boolean forcing) {
        Class<?> rootClass = root.getMappedClass();
        if (!root.hasIdentifierProperty() || root.getIdentifierType().isComponentType()) {
            return Hierarchy.refused("an @IdClass or @EmbeddedId hierarchy's composite id is not measured");
        }
        for (EntityPersister member : members) {
            if (member instanceof AbstractEntityPersister p && unclassified(p.getDiscriminatorSQLValue())) {
                return Hierarchy.refused("a null or not-null discriminator value misclassifies treated rows");
            }
            for (Class<?> type = member.getMappedClass(); type != null && type != Object.class;
                    type = type.getSuperclass()) {
                DiscriminatorValue value = type.getDeclaredAnnotation(DiscriminatorValue.class);
                if (value != null && ("null".equalsIgnoreCase(value.value())
                        || "not null".equalsIgnoreCase(value.value()))) {
                    return Hierarchy.refused("a null or not-null discriminator value misclassifies treated rows");
                }
                if (type != rootClass && rootClass.isAssignableFrom(type) && restricted(type)) {
                    return Hierarchy.refused("a subtype @SQLRestriction is ignored by Hibernate 6.6 (7.4 refuses it "
                            + "at bootstrap)");
                }
            }
        }
        boolean secondary = members.stream().anyMatch(member -> secondary(member.getMappedClass())
                || member instanceof SingleTableEntityPersister single && single.getTableSpan() > 1
                || member instanceof JoinedSubclassEntityPersister joined && secondary(joined));
        DiscriminatorOptions options = rootClass.getAnnotation(DiscriminatorOptions.class);
        boolean formula = root instanceof AbstractEntityPersister p && p.getDiscriminatorFormulaTemplate() != null;
        // A root inherits nothing, so it needs its discriminator only when that is forced.
        boolean forced = !forcing && root instanceof AbstractEntityPersister p && p.needsDiscriminator();
        if (root instanceof SingleTableEntityPersister) {
            if (options != null && !(options.force() && options.insert())) {
                return Hierarchy.refused("@DiscriminatorOptions other than force = true is not measured");
            }
            return new Hierarchy(Optional.empty(), true, options != null || forced || formula || secondary, true,
                    false, owners(members));
        }
        if (options != null || forced || formula || secondary) {
            return Hierarchy.refused("a discriminator option, formula or secondary table is measured on "
                    + "SINGLE_TABLE only");
        }
        if (root instanceof JoinedSubclassEntityPersister joined) {
            // Without a physical discriminator Hibernate reads the type from a CASE over the subtype tables.
            boolean discriminator = joined.getDiscriminatorMapping() != null
                    && joined.getDiscriminatorMapping().hasPhysicalColumn();
            return new Hierarchy(Optional.empty(), false, joinedSettings || discriminator, discriminator, true,
                    Map.of());
        }
        if (root instanceof UnionSubclassEntityPersister) {
            return new Hierarchy(Optional.empty(), false, false, true, false, owners(members));
        }
        return Hierarchy.refused("an unrecognised persister " + root.getClass().getSimpleName());
    }

    /**
     * Each attribute {@code member} maps, its id included, and each component of an embeddable by its dotted path,
     * with its physical columns and whether it is an association. One whose columns can't be read is marked so, and a
     * {@code SINGLE_TABLE} site over it is refused.
     */
    private static Map<String, Property> attributes(EntityPersister member) {
        if (!(member instanceof AbstractEntityPersister p)) {
            return Map.of();
        }
        Map<String, Property> attributes = new HashMap<>();
        if (p.getIdentifierPropertyName() != null) {
            attributes.put(p.getIdentifierPropertyName(), new Property(columns(p.getIdentifierColumnNames()), true,
                    false, false, false));
        }
        String[] names = p.getPropertyNames();
        Type[] types = p.getPropertyTypes();
        for (int i = 0; i < names.length; i++) {
            attribute(p, names[i], types[i], attributes);
        }
        return Map.copyOf(attributes);
    }

    /** Adds the attribute at {@code path}, and those below it when it is an embeddable, and returns it. */
    private static Property attribute(AbstractEntityPersister p, String path, Type type,
            Map<String, Property> attributes) {
        List<String> columns = new ArrayList<>();
        boolean readable = true;
        boolean onId = false;
        if (type.isCollectionType() || type instanceof OneToOneType) {
            // Neither maps a column of the hierarchy; for a one-to-one's inverse side Hibernate names the id's (D-407).
            onId = !(type instanceof OneToOneType one && referredByOwnType(p, one));
        } else if (type instanceof ComponentType component) {
            for (int i = 0; i < component.getPropertyNames().length; i++) {
                Property below = attribute(p, path + "." + component.getPropertyNames()[i],
                        component.getSubtypes()[i], attributes);
                columns.addAll(below.columns());
                readable &= below.readable();
            }
        } else {
            try {
                columns.addAll(columns(p.getPropertyColumnNames(path)));
                onId = columns.contains(discriminator(p)) || columns(p.getIdentifierColumnNames()).stream()
                        .anyMatch(columns::contains);
            } catch (RuntimeException unreadable) {
                // A formula, say: refused on SINGLE_TABLE, where it might share a column, and inside an embeddable.
                readable = false;
            }
        }
        var attribute = new Property(List.copyOf(columns), readable, type.isAssociationType(), type.isComponentType(),
                onId);
        attributes.put(path, attribute);
        return attribute;
    }

    /** The discriminator column, or {@code ""} for a formula or none. */
    private static String discriminator(AbstractEntityPersister p) {
        return p.getDiscriminatorColumnName() == null ? "" : normalise(p.getDiscriminatorColumnName());
    }

    /**
     * Whether the inverse side {@code one} names is typed as the entity {@code p} maps, or as a subtype: its foreign
     * key then refers to no row of another type.
     */
    private static boolean referredByOwnType(AbstractEntityPersister p, OneToOneType one) {
        String inverse = one.getRHSUniqueKeyPropertyName();
        if (inverse == null) {
            return false; // it shares the id
        }
        var entities = p.getFactory().getMappingMetamodel();
        try {
            return entities.getEntityDescriptor(one.getAssociatedEntityName()).getPropertyType(inverse)
                    instanceof EntityType referring && p.getMappedClass().isAssignableFrom(entities
                            .getEntityDescriptor(referring.getAssociatedEntityName()).getMappedClass());
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    /** The attributes the entity {@code member} extends has, which the two share. */
    private static Set<String> inherited(EntityPersister member) {
        return member instanceof AbstractEntityPersister p && p.getSuperMappingType() != null
                ? Set.of(p.getSuperMappingType().getEntityPersister().getPropertyNames()) : Set.of();
    }

    private static List<String> columns(String[] names) {
        return Arrays.stream(names).map(HibernateTreatRenderer::normalise).toList();
    }

    /**
     * Each physical column a {@code SINGLE_TABLE} hierarchy's table has, or a {@code TABLE_PER_CLASS} one's union, and
     * the entities declaring it (AC-COL-51).
     */
    private static Map<String, Set<String>> owners(List<EntityPersister> members) {
        Map<String, Set<String>> owners = new HashMap<>();
        for (EntityPersister member : members) {
            if (!(member instanceof AbstractEntityPersister p)) {
                continue;
            }
            Set<String> inherited = inherited(p);
            Map<String, Property> attributes = attributes(p);
            for (String property : p.getPropertyNames()) {
                if (inherited.contains(property)) {
                    continue;
                }
                for (String column : attributes.get(property).columns()) {
                    owners.computeIfAbsent(column, name -> new HashSet<>()).add(p.getEntityName());
                }
            }
        }
        owners.replaceAll((column, entities) -> Set.copyOf(entities));
        return Map.copyOf(owners);
    }

    /** Whether {@code type} itself carries {@code @SQLRestriction} or 6.6's deprecated {@code @Where}. */
    private static boolean restricted(Class<?> type) {
        for (Annotation annotation : type.getDeclaredAnnotations()) {
            String name = annotation.annotationType().getName();
            if (annotation instanceof SQLRestriction || "org.hibernate.annotations.Where".equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code discriminator}, as a persister gives it in SQL, is the {@code null} or {@code not null} of a value
     * that names no literal; a string value renders quoted, one that reads "null" too.
     */
    private static boolean unclassified(String discriminator) {
        return "null".equals(discriminator) || "not null".equals(discriminator);
    }

    /** The entities {@code entity} is and inherits from, each with one table of its own on {@code JOINED}. */
    private static int depth(EntityMappingType entity) {
        int depth = 0;
        for (EntityMappingType type = entity; type != null; type = type.getSuperMappingType()) {
            depth++;
        }
        return depth;
    }

    /**
     * Whether a table of {@code joined} beyond its entities' own is a secondary table, not the join table of a to-one,
     * which Hibernate maps alike: a join table holds the columns of its to-one and of no other attribute.
     */
    private static boolean secondary(JoinedSubclassEntityPersister joined) {
        List<String> extra = new ArrayList<>();
        for (int i = depth(joined); i < joined.getTableSpan(); i++) {
            extra.add(joined.getTableName(i));
        }
        if (extra.isEmpty()) {
            return false;
        }
        List<String> toOnes = new ArrayList<>();
        Set<String> others = new HashSet<>();
        attributeTables(joined, toOnes, others);
        return extra.stream().anyMatch(table -> others.contains(table)
                || Collections.frequency(extra, table) != Collections.frequency(toOnes, table));
    }

    /** Adds the table of each to-one of {@code type}, an embeddable's included, and those of its other attributes. */
    private static void attributeTables(ManagedMappingType type, List<String> toOnes, Set<String> others) {
        for (int i = 0; i < type.getNumberOfAttributeMappings(); i++) {
            AttributeMapping attribute = type.getAttributeMapping(i);
            if (attribute instanceof EmbeddableValuedModelPart embedded) {
                attributeTables(embedded.getEmbeddableTypeDescriptor(), toOnes, others);
            } else if (!(attribute instanceof PluralAttributeMapping)) {
                Set<String> tables = new HashSet<>();
                attribute.forEachSelectable((index, column) -> tables.add(column.getContainingTableExpression()));
                (attribute instanceof EntityAssociationMapping
                        || attribute instanceof DiscriminatedAssociationModelPart ? toOnes : others).addAll(tables);
            }
        }
    }

    private static boolean secondary(Class<?> type) {
        return type.isAnnotationPresent(SecondaryTable.class) || type.isAnnotationPresent(SecondaryTables.class);
    }

    private static boolean on(Object value) {
        return value != null && Boolean.parseBoolean(value.toString());
    }

    private static String normalise(String column) {
        return column.replaceAll("[\"`\\[\\]]", "").toLowerCase(Locale.ROOT);
    }

    /**
     * {@code PREDICATE} alone or with any of {@code NEGATED}, {@code DISJUNCTION} and {@code SUBQUERY},
     * {@code NULL_TEST} alone or with any of {@code NEGATED} and {@code DISJUNCTION}, and the null-accepting
     * {@code ne} shape with and without {@code SUBQUERY}.
     */
    private static List<String> predicates() {
        List<String> sets = new ArrayList<>();
        for (String operand : List.of("PREDICATE", "NULL_TEST")) {
            // A null test under a path exists also reports that exists' PREDICATE, so it never runs as NULL_TEST
            // with SUBQUERY alone; every admitted cell is a TCK case (AC-VND-19), so those sets are refused.
            for (int mask = 0; mask < (operand.equals("PREDICATE") ? 8 : 4); mask++) {
                StringBuilder set = new StringBuilder(operand);
                set.append((mask & 1) != 0 ? "+NEGATED" : "").append((mask & 2) != 0 ? "+DISJUNCTION" : "")
                        .append((mask & 4) != 0 ? "+SUBQUERY" : "");
                sets.add(set.toString());
            }
        }
        sets.add("PREDICATE+NULL_TEST+DISJUNCTION");
        sets.add("PREDICATE+NULL_TEST+DISJUNCTION+SUBQUERY");
        return sets;
    }

    private static Set<Set<TreatUse>> cells(List<String> first, List<String> second) {
        return Stream.concat(first.stream(), second.stream())
                .map(cell -> Arrays.stream(cell.split("\\+")).map(TreatUse::valueOf)
                        .collect(Collectors.toCollection(() -> EnumSet.noneOf(TreatUse.class))))
                .map(Set::copyOf)
                .collect(Collectors.toUnmodifiableSet());
    }

    private static Set<Set<TreatUse>> minus(Set<Set<TreatUse>> cells, Set<Set<TreatUse>> removed) {
        return cells.stream().filter(cell -> !removed.contains(cell)).collect(Collectors.toUnmodifiableSet());
    }

    /** An entity class's hierarchy and the attributes it maps, by name, an embeddable's components by dotted path. */
    private record Mapped(Hierarchy hierarchy, Map<String, Property> attributes, Set<String> inherited) {

        /** The attribute whose columns {@code path} goes through, or {@code null} when the renderer read none. */
        Property property(String path) {
            int dot = path.indexOf('.');
            Property property = attributes.get(dot < 0 ? path : path.substring(0, dot));
            while (property != null && dot >= 0) {
                dot = path.indexOf('.', dot + 1);
                Property component = attributes.get(dot < 0 ? path : path.substring(0, dot));
                if (component == null) {
                    break;
                }
                property = component;
            }
            return property;
        }
    }

    /**
     * An attribute's physical columns, normalised, whether all could be read, whether it is an association a path
     * joins through, whether it is an embeddable, and whether it reads or joins on the id, where another type's row
     * has a value too (D-407).
     */
    private record Property(List<String> columns, boolean readable, boolean association, boolean embeddable,
            boolean onId) {

        /** Whether a join of any kind goes through it, a collection's or an embeddable's included. */
        boolean joinable() {
            return association || embeddable;
        }
    }

    /**
     * A hierarchy's gate refusal, whether it is {@code SINGLE_TABLE}, whether it is a measured mapping variant,
     * whether a {@code typeOf} order over it renders (a discriminator column, a formula or {@code clazz_}),
     * whether an entity's columns are in a table of its own, and which entities map each column of the one table.
     */
    private record Hierarchy(Optional<String> refusal, boolean singleTable, boolean variant, boolean typeOrdered,
            boolean ownTables, Map<String, Set<String>> owners) {

        static Hierarchy refused(String reason) {
            return new Hierarchy(Optional.of(reason), false, false, false, false, Map.of());
        }

        /** Whether any of {@code columns} is mapped by more than one entity, where entities share a table or union. */
        boolean shared(List<String> columns) {
            return columns.stream().anyMatch(column -> owners.getOrDefault(column, Set.of()).size() > 1);
        }
    }
}
