package com.rey.modelquery.hibernate;

import com.rey.modelquery.core.ExpectedNarrowing;
import jakarta.persistence.criteria.Predicate.BooleanOperator;
import jakarta.persistence.criteria.Selection;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.IdentifiableType;
import jakarta.persistence.metamodel.PluralAttribute;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.metamodel.mapping.AttributeMapping;
import org.hibernate.metamodel.mapping.BasicValuedModelPart;
import org.hibernate.metamodel.mapping.DiscriminatorConverter;
import org.hibernate.metamodel.mapping.EmbeddableValuedModelPart;
import org.hibernate.metamodel.mapping.EntityAssociationMapping;
import org.hibernate.metamodel.mapping.EntityDiscriminatorMapping;
import org.hibernate.metamodel.mapping.EntityMappingType;
import org.hibernate.metamodel.mapping.EntityValuedModelPart;
import org.hibernate.metamodel.mapping.ModelPart;
import org.hibernate.metamodel.mapping.PluralAttributeMapping;
import org.hibernate.metamodel.mapping.SingularAttributeMapping;
import org.hibernate.persister.entity.AbstractEntityPersister;
import org.hibernate.persister.entity.JoinedSubclassEntityPersister;
import org.hibernate.persister.entity.SingleTableEntityPersister;
import org.hibernate.persister.entity.UnionSubclassEntityPersister;
import org.hibernate.query.sqm.ComparisonOperator;
import org.hibernate.query.sqm.spi.BaseSemanticQueryWalker;
import org.hibernate.query.sqm.tree.SqmJoinType;
import org.hibernate.query.sqm.tree.SqmVisitableNode;
import org.hibernate.query.sqm.tree.domain.SqmBasicValuedSimplePath;
import org.hibernate.query.sqm.tree.domain.SqmDerivedRoot;
import org.hibernate.query.sqm.tree.domain.SqmEntityValuedSimplePath;
import org.hibernate.query.sqm.tree.domain.SqmPath;
import org.hibernate.query.sqm.tree.domain.SqmTreatedPath;
import org.hibernate.query.sqm.tree.from.SqmAttributeJoin;
import org.hibernate.query.sqm.tree.from.SqmDerivedJoin;
import org.hibernate.query.sqm.tree.from.SqmFrom;
import org.hibernate.query.sqm.tree.from.SqmJoin;
import org.hibernate.query.sqm.tree.predicate.SqmBetweenPredicate;
import org.hibernate.query.sqm.tree.predicate.SqmComparisonPredicate;
import org.hibernate.query.sqm.tree.predicate.SqmGroupedPredicate;
import org.hibernate.query.sqm.tree.predicate.SqmInListPredicate;
import org.hibernate.query.sqm.tree.predicate.SqmJunctionPredicate;
import org.hibernate.query.sqm.tree.predicate.SqmLikePredicate;
import org.hibernate.query.sqm.tree.predicate.SqmNegatedPredicate;
import org.hibernate.query.sqm.tree.predicate.SqmNullnessPredicate;
import org.hibernate.query.sqm.tree.predicate.SqmPredicate;
import org.hibernate.query.sqm.tree.select.SqmQuerySpec;
import org.hibernate.query.sqm.tree.select.SqmSelectStatement;
import org.hibernate.sql.Template;
import org.hibernate.sql.ast.SqlAstJoinType;
import org.hibernate.sql.ast.spi.AbstractSqlAstWalker;
import org.hibernate.sql.ast.tree.cte.CteTableGroup;
import org.hibernate.sql.ast.tree.expression.CaseSearchedExpression;
import org.hibernate.sql.ast.tree.expression.CaseSimpleExpression;
import org.hibernate.sql.ast.tree.expression.ColumnReference;
import org.hibernate.sql.ast.tree.expression.EntityTypeLiteral;
import org.hibernate.sql.ast.tree.expression.Expression;
import org.hibernate.sql.ast.tree.expression.QueryLiteral;
import org.hibernate.sql.ast.tree.expression.SelfRenderingExpression;
import org.hibernate.sql.ast.tree.expression.SqlSelectionExpression;
import org.hibernate.sql.ast.tree.from.FromClause;
import org.hibernate.sql.ast.tree.from.FunctionTableReference;
import org.hibernate.sql.ast.tree.from.NamedTableReference;
import org.hibernate.sql.ast.tree.from.PluralTableGroup;
import org.hibernate.sql.ast.tree.from.QueryPartTableGroup;
import org.hibernate.sql.ast.tree.from.TableGroup;
import org.hibernate.sql.ast.tree.from.TableGroupJoin;
import org.hibernate.sql.ast.tree.from.TableReferenceJoin;
import org.hibernate.sql.ast.tree.from.UnionTableReference;
import org.hibernate.sql.ast.tree.from.ValuesTableReference;
import org.hibernate.sql.ast.tree.predicate.ComparisonPredicate;
import org.hibernate.sql.ast.tree.predicate.ExistsPredicate;
import org.hibernate.sql.ast.tree.predicate.GroupedPredicate;
import org.hibernate.sql.ast.tree.predicate.InListPredicate;
import org.hibernate.sql.ast.tree.predicate.Junction;
import org.hibernate.sql.ast.tree.predicate.NegatedPredicate;
import org.hibernate.sql.ast.tree.predicate.Predicate;
import org.hibernate.sql.ast.tree.select.QuerySpec;
import org.hibernate.sql.ast.tree.select.SelectStatement;
import org.hibernate.spi.NavigablePath;

/**
 * The statement preflight's walk of a translated select (R-VND-26, RFC 0016 §11 guard 3): every query spec of the
 * statement, its CTE bodies, derived tables and sub-selects included, has each {@code from} root checked against the
 * rows its own entity holds. A root is the node the statement reads untreated, so a narrowing there loses rows: a
 * {@code SINGLE_TABLE} root read from a derived table restricted to some discriminator values, a
 * {@code TABLE_PER_CLASS} root read from a union that lacks one of its entity's tables, an {@code INNER} join from a
 * root to a table that holds only some of its subtypes' rows ({@code JOINED}), or a discriminator restriction in the
 * {@code where} that leaves out one of its entity's concrete subtypes, the discriminator a column, a formula,
 * {@code TABLE_PER_CLASS}'s {@code clazz_} or {@code JOINED}'s {@code CASE}. A subtype root is expected to hold only
 * its subtype's rows, and is checked against them. A treated {@code TABLE_PER_CLASS} join must exclude rows outside
 * its subtype: each extra union branch must have a null join key or an effective discriminator restriction (D-161).
 * Guarding selected values with a {@code CASE} does not exclude a matching {@code INNER} row. A to-one {@code LEFT}
 * join may keep it when all target reads, its presence key included, are null for that row.
 *
 * <p>A sub-select root the engine declares narrowed ({@link ExpectedNarrowing}, D-157) is expected rather than
 * refused: the correlated root of an {@code exists} that is a direct operand of its parent's {@code where} or
 * {@code having} (under {@code OR} and {@code NOT} too) and is correlated to an untreated parent root by a top-level
 * {@code =} of their single id columns. Neither line narrows a correlated count's own sub-select root, so none is
 * declared and one that narrows is refused. Each such root consumes one unused declaration of its kind and entity
 * whose subtype renders the same narrowing: the derived table's discriminator values on {@code SINGLE_TABLE} (a
 * column or a formula discriminator), the tables it is {@code INNER} joined to on {@code JOINED}, the union's tables
 * on {@code TABLE_PER_CLASS}, where the union may also keep the root entity's own table when none of its rows can
 * match ({@link #rendered}); a discriminator restriction on it must admit that subtype. A narrowed root that
 * consumes none, a declaration left unconsumed, an unknown kind, a declaration of several subtypes, or two
 * declarations of one kind and entity naming different subtypes are refusals.
 *
 * <p>A top-level {@code ofType} of the statement's own {@code where} is declared as a type restriction of its node
 * (D-158): the statement's single root of that entity may then be narrowed, in its table expression, its joins or by
 * a top-level discriminator restriction, to any set of rows that holds every declared type's, and need not be. Such a
 * declaration is consumed by nothing; it never describes a sub-select's root or another narrowing, which stay refused.
 *
 * <p>A joined source's treated body sends an outer query with no treat of its own here, so two untreated shapes are
 * recognised by what they are proved to read (D-399). A {@code TABLE_PER_CLASS} join the statement declares no treat
 * of must read the union of every table of its entity, restricted by no discriminator. A sub-select root that is a
 * collection, as an {@code exists} over a to-many renders, is looked through to its element: an entity element passes
 * a root's checks, never a declared narrowing, and a collection table is read whole. A treated collection is refused.
 *
 * <p>Both lines hide the {@code SINGLE_TABLE} and {@code TABLE_PER_CLASS} narrowing in the root's table expression,
 * an opaque SQL string, so those are compared with the persister's own table expression: lexically, never parsed. A
 * shape the walk does not recognise (a root that is neither an entity, a CTE nor a derived table, a function or values
 * table, an unknown persister, a discriminator read outside a {@code CASE} that is no top-level restriction) is a
 * refusal: the walk fails closed. One walker serves one statement; it keeps no state between statements and no verdict.
 *
 * @implSpec R-VND-26
 */
final class TreatPreflight extends AbstractSqlAstWalker {

    /** A branch of a {@code TABLE_PER_CLASS} union, its table the first token after {@code from}. */
    private static final Pattern UNION_BRANCH = Pattern.compile(" from (\\S+?)(?=\\)|\\s|$)");

    /** One branch of a {@code TABLE_PER_CLASS} union split on {@code union all}: its select list and its table. */
    private static final Pattern UNION_SELECT = Pattern.compile("select (.+) from (\\S+)");

    /** A discriminator read the walk cannot attribute to a single root of its query. */
    private static final Discriminated UNATTRIBUTED = new Discriminated(null, null);

    /**
     * A {@code SINGLE_TABLE} root's derived table restricted to some discriminator values, as both lines render it:
     * the table, the discriminator column, and the values of an {@code in} list or of one {@code =}.
     */
    private static final Pattern DERIVED = Pattern.compile(
            "\\(select \\* from (\\S+) t where t\\.(\\S+?)(?: in \\((.+)\\)|=(.+))\\)");

    /** The {@code exists} declarations no sub-select root has consumed yet, in build order. */
    private final List<ExpectedNarrowing> unused;

    /**
     * The statement's {@code ofType} restrictions (D-158): the provider may narrow their node to the declared types,
     * in its root or by its discriminator, but need not, so none has to be consumed.
     */
    private final List<ExpectedNarrowing> restrictions;

    /** The statement's own query spec, the only one whose roots a {@link #restrictions} declaration describes. */
    private QuerySpec top;

    private final Map<NavigablePath, List<TreatedJoin>> treatedJoins = new HashMap<>();

    /** The path of every node the statement treats, a join or an implicit path of any strategy's entity. */
    private final Set<NavigablePath> treatedPaths = new HashSet<>();

    /** Whether the statement's treats were read, without which no node is known to be untreated. */
    private boolean treatsRead;

    private final Set<NavigablePath> checkedJoins = new HashSet<>();

    private final List<JoinRoot> joinRoots = new ArrayList<>();

    /** The sub-selects a declaration can narrow, found in their parent's clauses before they are walked. */
    private final Map<QuerySpec, Candidate> candidates = new IdentityHashMap<>();

    private String refusal;
    private String rightTreat;
    private String treatedColumn;

    private TreatPreflight(List<ExpectedNarrowing> expected) {
        this.unused = new ArrayList<>(expected.stream()
                .filter(each -> each.kind() != ExpectedNarrowing.Kind.TYPE_RESTRICTION).toList());
        this.restrictions = expected.stream()
                .filter(each -> each.kind() == ExpectedNarrowing.Kind.TYPE_RESTRICTION).toList();
    }

    /**
     * The reason {@code statement} narrows a node it reads untreated, or empty when it narrows none but the
     * sub-select roots {@code expected} declares, each consumed once (R-VND-26, D-157).
     */
    static Optional<String> walk(SelectStatement statement, List<ExpectedNarrowing> expected) {
        return walk(statement, expected, null, null);
    }

    /** Adds the statement's declared treated joins, without relying on the selected expressions to identify them. */
    static Optional<String> walk(SelectStatement statement, List<ExpectedNarrowing> expected,
            SqmSelectStatement<?> sqm, SessionFactoryImplementor factory) {
        TreatPreflight walk = new TreatPreflight(expected);
        if (sqm != null) {
            walk.treatsRead = true;
            sqm.accept(new BaseSemanticQueryWalker() {
                @Override
                public Object visitQuerySpec(SqmQuerySpec<?> spec) {
                    Set<SqmFrom<?, ?>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
                    spec.getFromClause().getRoots().forEach(root ->
                            walk.treatedJoins(root, factory, seen, this, spec));
                    return super.visitQuerySpec(spec);
                }
            });
        }
        walk.declarations(expected);
        walk.top = HibernateKeyJoinStatement.payloadSpec(sqm, statement);
        if (walk.refusal == null) {
            statement.accept(walk);
        }
        if (walk.refusal == null && !walk.unused.isEmpty()) {
            ExpectedNarrowing left = walk.unused.get(0);
            walk.refuse("the engine declared a " + left.kind() + " narrowing of " + left.entity().getSimpleName()
                    + " as " + simpleNames(left.types()) + " that no sub-select root of the statement renders");
        }
        if (walk.refusal == null) {
            for (JoinRoot root : walk.joinRoots) {
                walk.joins(root.group(), root.spec());
                if (walk.refusal != null) {
                    break;
                }
            }
        }
        if (walk.refusal == null && !walk.checkedJoins.containsAll(walk.treatedJoins.keySet())) {
            walk.refuse("a treated TABLE_PER_CLASS join has no recognised SQL table group");
        }
        if (walk.refusal != null) {
            return Optional.of(walk.refusal);
        }
        return Optional.ofNullable(walk.rightTreat == null ? walk.treatedColumn : walk.rightTreat);
    }

    private void treatedJoins(SqmFrom<?, ?> from, SessionFactoryImplementor factory, Set<SqmFrom<?, ?>> seen,
            BaseSemanticQueryWalker walker, SqmQuerySpec<?> spec) {
        if (!seen.add(from)) {
            return;
        }
        if (from instanceof SqmTreatedPath<?, ?> path && path.getWrappedPath() instanceof SqmJoin<?, ?> step
                && step.getSqmJoinType() == SqmJoinType.RIGHT
                && factory.getMappingMetamodel().getEntityDescriptor(step.getJavaType())
                        instanceof JoinedSubclassEntityPersister
                && !requiresSubtype(from, factory, spec)) {
            String name = step.getNavigablePath().getLocalName();
            rightTreat = pathName(step) + " declared RIGHT and treated as " + from.getJavaType().getSimpleName()
                    + " could include rows of other subtypes. Declare '" + name
                    + "' LEFT, which can change the rows. To keep unmatched rows, start the query from the other "
                    + "entity.";
        }
        if (from instanceof SqmTreatedPath<?, ?> treated && treatedColumn == null) {
            checkColumns(from, treated.getWrappedPath(), factory, spec);
        }
        treatedPaths(from, Collections.newSetFromMap(new IdentityHashMap<>()));
        if (from instanceof SqmTreatedPath<?, ?> treated && treated.getWrappedPath() instanceof SqmJoin<?, ?> join
                && factory.getMappingMetamodel().getEntityDescriptor(join.getJavaType())
                        instanceof UnionSubclassEntityPersister entity) {
            if (join.getSqmJoinType() != SqmJoinType.INNER && join.getSqmJoinType() != SqmJoinType.LEFT) {
                refuse("a treated TABLE_PER_CLASS join has an unrecognised join type");
            }
            treatedJoins.computeIfAbsent(join.getNavigablePath(), ignored -> new ArrayList<>())
                    .add(new TreatedJoin(entity, treated.getTreatTarget().getJavaType()));
        }
        // Hibernate's semantic walker does not descend into these FROM nodes on either supported line.
        if (from instanceof SqmDerivedRoot<?> derived) {
            derived.getQueryPart().accept(walker);
        } else if (from instanceof SqmDerivedJoin<?> derived) {
            derived.getQueryPart().accept(walker);
        } else if (from.getClass().getSimpleName().equals("SqmFunctionRoot")
                || from.getClass().getSimpleName().equals("SqmFunctionJoin")) {
            // Set-returning FROM functions exist only on 7.4; keep the module compilable against 6.6.
            try {
                Object function = from.getClass().getMethod("getFunction").invoke(from);
                if (function instanceof SqmVisitableNode node) {
                    node.accept(walker);
                } else {
                    refuse("a FROM function has no recognised semantic query part");
                }
            } catch (ReflectiveOperationException failed) {
                refuse("a FROM function has no accessible semantic query part");
            }
        }
        from.getSqmJoins().forEach(join -> treatedJoins(join, factory, seen, walker, spec));
        if (treatedColumn == null && from instanceof SqmJoin<?, ?> step && !step.getSqmTreats().isEmpty()) {
            treatedColumn = sharedUse(spec, step, factory);
        }
        from.getSqmTreats().forEach(treat -> treatedJoins(treat, factory, seen, walker, spec));
    }

    private static String pathName(SqmPath<?> path) {
        return path.getLhs() == null ? path.getJavaType().getSimpleName()
                : pathName(path.getLhs()) + "." + path.getNavigablePath().getLocalName();
    }

    /**
     * D-432. Hibernate can move the type limit to the whole join or drop it. Check uses in the finished
     * statement, including outer references in nested queries. Outside JOINED, a treated LEFT collection can lose
     * siblings even when no other column is read. The join admits the union of its treated types, so requiring
     * any one of them in WHERE suffices. Each column still needs its own check.
     */
    private static String sharedUse(SqmQuerySpec<?> spec, SqmJoin<?, ?> step,
            SessionFactoryImplementor factory) {
        var mapping = factory.getMappingMetamodel().getEntityDescriptor(step.getJavaType());
        boolean optional = step.getSqmJoinType() == SqmJoinType.LEFT
                && !(mapping instanceof JoinedSubclassEntityPersister);
        boolean collection = step.getModel() instanceof PluralAttribute<?, ?, ?>;
        boolean losesElements = optional && collection && step.getSqmTreats().stream()
                .noneMatch(use -> filterRequiresSubtype(use, step, factory, spec));
        class Uses extends BaseSemanticQueryWalker {
            SqmPath<?> conflict;
            int depth;

            @Override
            public Object visitQuerySpec(SqmQuerySpec<?> current) {
                depth++;
                Object result = super.visitQuerySpec(current);
                depth--;
                return result;
            }

            private void read(SqmPath<?> path) {
                for (SqmPath<?> part = path; part != null; part = part.getLhs()) {
                    if (part == step || part instanceof SqmFrom<?, ?> from
                            && from.isCorrelated() && from.getCorrelationParent() == step) {
                        conflict = path;
                        return;
                    }
                }
            }

            @Override
            public Object visitBasicValuedPath(SqmBasicValuedSimplePath<?> path) {
                if (depth > 1) {
                    read(path);
                }
                return path;
            }

            @Override
            public Object visitEntityValuedPath(SqmEntityValuedSimplePath<?> path) {
                if (depth > 1) {
                    read(path);
                }
                return path;
            }

            @Override
            public Object visitQualifiedAttributeJoin(SqmAttributeJoin<?, ?> join) {
                if (depth > 1 || optional) {
                    read(join);
                }
                return join;
            }
        }
        var uses = new Uses();
        spec.accept(uses);
        var below = step.getSqmTreats().stream().filter(use -> !use.getSqmJoins().isEmpty()).findFirst();
        boolean furtherJoin = optional && (!step.getSqmJoins().isEmpty() || below.isPresent());
        if (uses.conflict == null && !furtherJoin && !losesElements) {
            return null;
        }
        String path = pathName(step);
        var treated = below.isPresent() ? below.get() : step.getSqmTreats().get(0);
        String type = treated.getJavaType().getSimpleName();
        String read = path + ".treat(" + type + ".class)";
        if (optional && below.isPresent()) {
            String association = treated.getSqmJoins().get(0).getNavigablePath().getLocalName();
            return read + "." + association + " can hide rows of other types. No equivalent single read is "
                    + "supported. Start a second query at " + type + " for its " + association + " values.";
        }
        List<SqmPath<?>> columns = new ArrayList<>();
        collectColumns(treated, columns);
        if (!columns.isEmpty()) {
            read += "." + attributePath(columns.get(0));
        }
        if (collection) {
            String only = furtherJoin || uses.conflict != null ? ""
                    : " For matching elements only, use INNER or filter on a non-null plain column of " + type + ".";
            return read + " can hide other elements of " + path + "." + only
                    + " Read all elements in a second query without treat.";
        }
        String other = furtherJoin ? pathName(step.getSqmJoins().get(0)) : pathName(uses.conflict);
        return read + " can hide rows needed by " + other + ". Use " + path
                + ".as(newAlias) with an unused alias for that read.";
    }

    /** D-432. Check independent uses before relying on a restriction to present subtype rows. */
    private void checkColumns(SqmFrom<?, ?> from, SqmPath<?> base, SessionFactoryImplementor factory,
            SqmQuerySpec<?> spec) {
        var mapping = factory.getMappingMetamodel().getEntityDescriptor(base.getJavaType());
        Class<?> wider = widerType(base, from.getJavaType());
        boolean limited = rowsLimited(from, base, factory, spec, wider);
        if (limited && targetPresent(from, base, factory, spec)) {
            return;
        }
        // An INNER join of disjoint JOINED tables can retain rows matching none of the treats.
        if (!limited && mapping instanceof JoinedSubclassEntityPersister && base instanceof SqmJoin<?, ?> step
                && step.getSqmJoinType() == SqmJoinType.INNER && wider != null
                && step.getSqmTreats().stream().noneMatch(use -> requiresSubtype(use, factory, spec)
                        || step.getSqmTreats().stream().allMatch(other ->
                                use.getJavaType().isAssignableFrom(other.getJavaType())))) {
            String path = pathName(base);
            treatedColumn = path + " with INNER can include rows matching none of its treated types. "
                    + "Read " + path + " with INNER in a separate query for each type.";
            return;
        }
        List<SqmPath<?>> columns = new ArrayList<>();
        collectColumns(from, columns);
        for (SqmPath<?> column : columns) {
            if (column.getModel() instanceof Attribute<?, ?> attribute && coveredPath(attribute)) {
                continue;
            }
            treatedColumn = columnRefusal(column, base, from, factory, spec, limited, wider);
            if (treatedColumn != null) {
                return;
            }
        }
    }

    private static String columnRefusal(SqmPath<?> column, SqmPath<?> base, SqmFrom<?, ?> from,
            SessionFactoryImplementor factory, SqmQuerySpec<?> spec, boolean limited, Class<?> wider) {
        EntityType<?> subtype = factory.getJpaMetamodel().entity(from.getJavaType());
        Class<?> target = subtype.getJavaType();
        boolean joined = base instanceof SqmJoin<?, ?>;
        String path = pathName(base);
        String type = target.getSimpleName();
        String name = attributePath(column);
        String read = path + ".treat(" + type + ".class)." + name;
        if (!(column instanceof SqmBasicValuedSimplePath<?>)
                || !(column.getModel() instanceof Attribute<?, ?> attribute)
                || attribute.getPersistentAttributeType() != Attribute.PersistentAttributeType.BASIC) {
            return read + " may show values from other types. Start the query at " + type
                    + " if only those rows are needed.";
        }
        Class<?> owner = declaringEntity(subtype, attribute);
        var physical = physicalColumn(factory, column);
        if (physical != null && physical.guardedByType(base, column, owner)) {
            if (limited || retainsTypeTest(base, from, subtype, column, factory, spec)) {
                return null;
            }
            return read + " through LEFT can lose the value even on " + type + " rows. Join " + path
                    + " with INNER if only matching rows are needed, or read " + path + "." + name
                    + " without treat for values of every type.";
        }
        if (physical == null || physical.customRead()) {
            if (hasRightJoin(spec)) {
                return read + " can give a value where RIGHT leaves no " + type + " row. Read " + name
                        + " in a second query starting at " + type + " and match by id.";
            }
            return read + " is calculated even on rows outside " + type + ". For only " + type
                    + " rows, require a non-null plain column of " + type + " through this treat.";
        }
        // A stored value vanishes with its row, even when the database supplied it.
        if (limited) {
            return null;
        }
        var defaults = physical.defaults(factory);
        if (defaults == HibernateColumnRules.Defaults.UNKNOWN) {
            return read + " could show a value outside " + type
                    + " because the mapping's column defaults could not be read. Restore Hibernate's "
                    + "Model Query integration or start the query at " + type + " for only those rows.";
        }
        if (defaults == HibernateColumnRules.Defaults.DEFINITION) {
            return read + " may have a value outside " + type + " because of columnDefinition. For only " + type
                    + " rows, require a non-null plain column of " + type + ". For a check constraint, use @Check"
                    + " instead of columnDefinition.";
        }
        if (defaults == HibernateColumnRules.Defaults.FILLED) {
            return read + " can have a database-supplied value on rows outside " + type + ". For only " + type
                    + " rows, require a non-null plain column of " + type + " through this treat.";
        }
        // C. The renderer already checked the declaring entity of embedded paths (D-407).
        if (embeddedParent(column) || owner == target
                || target.isAssignableFrom(owner) && factory.getMappingMetamodel()
                        .getEntityDescriptor(base.getJavaType()) instanceof JoinedSubclassEntityPersister) {
            return null;
        }
        if (joined && wider != null) {
            String other = wider.getSimpleName();
            String declaring = owner.getSimpleName();
            return read + " can also show " + name + " on rows outside " + type + " because "
                    + path + " also reads " + other + ". For " + name + " values of all " + declaring
                    + " rows, read " + path + ".treat(" + declaring + ".class)." + name + ".";
        } else {
            return read + " can also show " + name + " on " + owner.getSimpleName() + " rows outside "
                    + type + (joined ? ". Join " + path + " with INNER if only matching rows are needed."
                            : ". For only " + type + " rows, read " + path + ".treat("
                                    + owner.getSimpleName() + ".class)." + name + " and keep ofType("
                                    + type + ").");
        }
    }

    /** A. No other type supplies a row here. A lower RIGHT can still leave the parent absent. */
    private static boolean rowsLimited(SqmFrom<?, ?> from, SqmPath<?> base, SessionFactoryImplementor factory,
            SqmQuerySpec<?> spec, Class<?> wider) {
        if (wider == null && base instanceof SqmJoin<?, ?> join) {
            var mapping = factory.getMappingMetamodel().getEntityDescriptor(base.getJavaType());
            if (join.getSqmJoinType() == SqmJoinType.INNER || join.getSqmJoinType() == SqmJoinType.RIGHT
                    || mapping instanceof SingleTableEntityPersister
                    || mapping instanceof UnionSubclassEntityPersister) {
                return true;
            }
        }
        return requiresSubtype(from, factory, spec);
    }

    private static boolean hasRightJoin(SqmQuerySpec<?> spec) {
        return spec.getFromClause().getRoots().stream().anyMatch(root -> hasJoinBelow(root, SqmJoinType.RIGHT));
    }

    /** B. An INNER match or a null-rejecting filter requires a present target. */
    private static boolean targetPresent(SqmFrom<?, ?> from, SqmPath<?> base, SessionFactoryImplementor factory,
            SqmQuerySpec<?> spec) {
        if (hasRightJoin(spec)) {
            return false;
        }
        if (filterRequiresSubtype(from, base, factory, spec)) {
            return true;
        }
        if (!(base instanceof SqmFrom<?, ?> step)) {
            return false;
        }
        return step instanceof SqmJoin<?, ?> join && join.getSqmJoinType() == SqmJoinType.INNER
                || step.getSqmTreats().stream().anyMatch(candidate ->
                        from.getJavaType().isAssignableFrom(candidate.getJavaType())
                                && hasJoinBelow(candidate, SqmJoinType.INNER));
    }

    /** D. The type test around a start column can lose the table it needs on JOINED. */
    private static boolean retainsTypeTest(SqmPath<?> base, SqmFrom<?, ?> from, EntityType<?> subtype,
            SqmPath<?> column, SessionFactoryImplementor factory, SqmQuerySpec<?> spec) {
        var mapping = factory.getMappingMetamodel().getEntityDescriptor(base.getJavaType());
        return !(base instanceof SqmJoin<?, ?> step) || step.getSqmJoinType() != SqmJoinType.LEFT
                || !(mapping instanceof JoinedSubclassEntityPersister)
                || base.getModel() instanceof PluralAttribute<?, ?, ?>
                || mapping.getDiscriminatorMapping().hasPhysicalColumn()
                || !from.getSqmJoins().isEmpty() || readsOwnColumn(from, subtype, factory, spec)
                || spec.getSelectClause().getSelections().stream()
                        .noneMatch(selection -> selects(selection.getSelectableNode(), column));
    }

    /** Direct reads widen a to-one. A lower LEFT to-one, including a foreign key read, keeps its restriction. */
    private static Class<?> widerType(SqmPath<?> base, Class<?> target) {
        if (base instanceof SqmJoin<?, ?> join) {
            if (!(join.getModel() instanceof PluralAttribute<?, ?, ?>)
                    && (!join.getReusablePaths().isEmpty() || join.getSqmJoins().stream().anyMatch(child ->
                            child.getSqmJoinType() != SqmJoinType.LEFT
                                    || child.getModel() instanceof PluralAttribute<?, ?, ?>))) {
                return base.getJavaType();
            }
            for (var sibling : join.getSqmTreats()) {
                if (!target.isAssignableFrom(sibling.getJavaType())) {
                    return sibling.getJavaType();
                }
            }
        }
        return null;
    }

    private static void collectColumns(SqmPath<?> path, List<SqmPath<?>> columns) {
        for (var child : path.getReusablePaths()) {
            if (embedded(child)) {
                collectColumns(child, columns);
            } else {
                columns.add(child);
            }
        }
    }

    private static boolean embedded(SqmPath<?> path) {
        return path.getModel() instanceof Attribute<?, ?> attribute
                && attribute.getPersistentAttributeType() == Attribute.PersistentAttributeType.EMBEDDED;
    }

    private static boolean embeddedParent(SqmPath<?> path) {
        return path.getLhs() != null && embedded(path.getLhs());
    }

    private static String attributePath(SqmPath<?> path) {
        String name = path.getNavigablePath().getLocalName();
        return embeddedParent(path) ? attributePath(path.getLhs()) + "." + name : name;
    }

    private record PhysicalColumn(BasicValuedModelPart basic, ModelPart top, Class<?> entity, String name,
            Class<?> owner) {
        // Hibernate wraps the entire read (even a custom read) only immediately below the treat.
        boolean guardedByType(SqmPath<?> base, SqmPath<?> column, Class<?> owner) {
            return !embeddedParent(column) && owner.isAssignableFrom(base.getJavaType());
        }

        boolean customRead() {
            String read = basic.getCustomReadExpression();
            return read != null && !read.equals(Template.TEMPLATE + "." + basic.getSelectionExpression());
        }

        boolean plain(SessionFactoryImplementor factory) {
            return !customRead() && defaults(factory) == HibernateColumnRules.Defaults.NONE;
        }

        HibernateColumnRules.Defaults defaults(SessionFactoryImplementor factory) {
            // Only a table written by the declaring entity's parent can fill this column for other types.
            // Inspect the parent's write tables, not a union of the tables it can read.
            var parent = factory.getMappingMetamodel().getEntityDescriptor(owner).getSuperMappingType();
            if (parent != null) {
                Set<String> tables = new HashSet<>();
                parent.getEntityPersister().forEachMutableTable(table -> tables.add(table.getTableName()));
                if (!tables.contains(basic.getContainingTableExpression())) {
                    return HibernateColumnRules.Defaults.NONE;
                }
            }
            // Generator positions index the entity's state array, even for an embedded attribute.
            if (top instanceof AttributeMapping attribute) {
                var generator = attribute.getGenerator();
                if (generator != null && generator.generatedOnExecution()) {
                    return HibernateColumnRules.Defaults.FILLED;
                }
            }
            return HibernateColumnRules.defaults(factory, entity, name);
        }
    }

    private static PhysicalColumn physicalColumn(SessionFactoryImplementor factory, SqmPath<?> path) {
        var first = path;
        while (embeddedParent(first)) {
            first = first.getLhs();
        }
        if (!(first.getModel() instanceof Attribute<?, ?> attribute)) {
            return null;
        }
        Class<?> declaring = attribute.getDeclaringType().getJavaType();
        Class<?> source = first.getLhs().getJavaType();
        var type = source.isAssignableFrom(declaring) ? declaring : source;
        var entity = factory.getMappingMetamodel().findEntityDescriptor(type);
        String name = attributePath(path);
        if (entity == null) {
            return null;
        }
        ModelPart part = attribute.getName().equals(entity.getIdentifierMapping().getAttributeName())
                ? entity.getIdentifierMapping() : entity.findAttributeMapping(attribute.getName());
        ModelPart top = part;
        int dot = name.indexOf('.');
        while (dot >= 0 && part instanceof EmbeddableValuedModelPart component) {
            name = name.substring(dot + 1);
            dot = name.indexOf('.');
            part = component.getEmbeddableTypeDescriptor()
                    .findAttributeMapping(dot < 0 ? name : name.substring(0, dot));
        }
        if (!(part instanceof BasicValuedModelPart basic) || basic.isFormula()) {
            return null;
        }
        Class<?> owner = declaringEntity(factory.getJpaMetamodel().entity(type), attribute);
        return new PhysicalColumn(basic, top, type, attributePath(path), owner);
    }

    private static boolean coveredPath(Attribute<?, ?> attribute) {
        return switch (attribute.getPersistentAttributeType()) {
            // A to-one (including its id), collection or element join has its own restriction in ON.
            case ONE_TO_ONE, MANY_TO_ONE, ONE_TO_MANY, MANY_TO_MANY, ELEMENT_COLLECTION -> true;
            default -> false;
        };
    }

    /** A direct selection or null test forces this very treat's table into the type test, even for a null value. */
    private static boolean readsOwnColumn(SqmFrom<?, ?> from, EntityType<?> subtype,
            SessionFactoryImplementor factory, SqmQuerySpec<?> spec) {
        var entity = factory.getMappingMetamodel().getEntityDescriptor(subtype.getJavaType());
        for (SqmPath<?> path : from.getReusablePaths()) {
            if (!(path instanceof SqmBasicValuedSimplePath<?>)
                    || !(path.getModel() instanceof Attribute<?, ?> attribute)
                    || declaringEntity(subtype, attribute) != subtype.getJavaType()) {
                continue;
            }
            var physical = physicalColumn(factory, path);
            if (physical != null && physical.plain(factory)
                    && entity.getMappedTableDetails().getTableName()
                            .equals(physical.basic().getContainingTableExpression())
                    && (spec.getSelectClause().getSelections().stream()
                            .anyMatch(selection -> selects(selection.getSelectableNode(), path))
                            || spec.getWhereClause() != null
                                    && testsNull(spec.getWhereClause().getPredicate(), path))) {
                return true;
            }
        }
        return false;
    }

    private static boolean testsNull(SqmPredicate predicate, SqmPath<?> path) {
        if (predicate instanceof SqmGroupedPredicate group) {
            return testsNull(group.getSubPredicate(), path);
        }
        if (predicate instanceof SqmJunctionPredicate junction && junction.getOperator() == BooleanOperator.AND) {
            return junction.getPredicates().stream().anyMatch(part -> testsNull(part, path));
        }
        return predicate instanceof SqmNullnessPredicate test && test.getExpression() == path;
    }

    private static boolean selects(Selection<?> selection, SqmPath<?> column) {
        return selection instanceof SqmPath<?> path && path.getNavigablePath().equals(column.getNavigablePath())
                || selection.isCompoundSelection()
                        && selection.getCompoundSelectionItems().stream().anyMatch(item -> selects(item, column));
    }

    /** A mapped superclass contributes its attributes to the first entity below it. */
    private static Class<?> declaringEntity(EntityType<?> subtype, Attribute<?, ?> attribute) {
        Class<?> entity = subtype.getJavaType();
        for (IdentifiableType<?> type = subtype; type != null; type = type.getSupertype()) {
            if (type instanceof EntityType<?>) {
                entity = type.getJavaType();
            }
            if (type.getJavaType() == attribute.getDeclaringType().getJavaType()) {
                return entity;
            }
        }
        return attribute.getDeclaringType().getJavaType();
    }

    private static boolean hasJoinBelow(SqmFrom<?, ?> from, SqmJoinType type) {
        return from.getSqmJoins().stream().anyMatch(join -> join.getSqmJoinType() == type || hasJoinBelow(join, type))
                || from.getSqmTreats().stream().anyMatch(treat -> hasJoinBelow(treat, type));
    }

    private static boolean requiresSubtype(SqmFrom<?, ?> from, SessionFactoryImplementor factory,
            SqmQuerySpec<?> spec) {
        var treated = (SqmTreatedPath<?, ?>) from;
        var base = treated.getWrappedPath();
        if (base instanceof SqmFrom<?, ?> step && step.getSqmTreats().stream()
                .anyMatch(candidate -> from.getJavaType().isAssignableFrom(candidate.getJavaType())
                        && (hasJoinBelow(candidate, SqmJoinType.INNER)
                                || hasJoinBelow(candidate, SqmJoinType.RIGHT)))) {
            return true;
        }
        return filterRequiresSubtype(from, base, factory, spec);
    }

    private static boolean filterRequiresSubtype(SqmFrom<?, ?> from, SqmPath<?> base,
            SessionFactoryImplementor factory, SqmQuerySpec<?> spec) {
        return spec.getWhereClause() != null && new RequiredValue(base, from.getJavaType(), factory)
                .requiresTreat(spec.getWhereClause().getPredicate(), true);
    }

    private record RequiredValue(SqmPath<?> base, Class<?> target, SessionFactoryImplementor factory) {
        /** Can the predicate have the required truth value only for a row of the subtype? */
        boolean requiresTreat(SqmPredicate predicate, boolean truth) {
            if (predicate instanceof SqmNegatedPredicate not) {
                return requiresTreat(not.getWrappedPredicate(), !truth);
            }
            if (predicate instanceof SqmGroupedPredicate group) {
                return requiresTreat(group.getSubPredicate(), truth);
            }
            if (predicate instanceof SqmJunctionPredicate junction) {
                boolean and = junction.getOperator() == BooleanOperator.AND;
                var parts = junction.getPredicates();
                return !parts.isEmpty() && (and == truth
                        ? parts.stream().anyMatch(part -> requiresTreat(part, truth))
                        : parts.stream().allMatch(part -> requiresTreat(part, truth)));
            }
            if (predicate instanceof SqmNullnessPredicate test) {
                return test.isNegated() == truth && requiresValue(test.getExpression());
            }
            // Ordinary comparisons with NULL are neither true nor false. DISTINCT FROM can return either.
            if (predicate instanceof SqmComparisonPredicate comparison) {
                return switch (comparison.getSqmOperator()) {
                    case EQUAL, NOT_EQUAL, GREATER_THAN, GREATER_THAN_OR_EQUAL, LESS_THAN, LESS_THAN_OR_EQUAL ->
                        requiresValue(comparison.getLeftHandExpression())
                                || requiresValue(comparison.getRightHandExpression());
                    default -> false;
                };
            }
            return predicate instanceof SqmInListPredicate<?> in && !in.getListExpressions().isEmpty()
                            && requiresValue(in.getTestExpression())
                    || predicate instanceof SqmBetweenPredicate range && requiresValue(range.getExpression())
                    || predicate instanceof SqmLikePredicate like && requiresValue(like.getMatchExpression());
        }

        /** Only a bare column proves anything. Check the first attribute below the treat, including a LEFT hop. */
        private boolean requiresValue(Object expression) {
            if (!(expression instanceof SqmBasicValuedSimplePath<?> column)) {
                return false;
            }
            var physical = physicalColumn(factory, column);
            if (physical == null) {
                return false;
            }
            for (SqmPath<?> part = column; part != null; part = part.getLhs()) {
                if (part instanceof SqmJoin<?, ?> join && join.getSqmJoinType() == SqmJoinType.RIGHT) {
                    return false;
                }
                if (part.getLhs() instanceof SqmTreatedPath<?, ?> treated && treated.getWrappedPath() == base
                        && target.isAssignableFrom(treated.getJavaType())
                        && part.getModel() instanceof Attribute<?, ?> attribute) {
                    var subtype = factory.getJpaMetamodel().entity(treated.getJavaType());
                    Class<?> owner = declaringEntity(subtype, attribute);
                    if (part == column && physical.guardedByType(base, column, owner)) {
                        return true;
                    }
                    return (owner.isAssignableFrom(base.getJavaType()) || owner == subtype.getJavaType())
                            && physical.plain(factory);
                }
            }
            return false;
        }
    }

    /** Records {@code path} and the paths read through it that are treats, by the path each one treats. */
    private void treatedPaths(SqmPath<?> path, Set<SqmPath<?>> seen) {
        if (seen.add(path)) {
            if (path instanceof SqmTreatedPath<?, ?> treated) {
                treatedPaths.add(treated.getWrappedPath().getNavigablePath());
            }
            path.getReusablePaths().forEach(child -> treatedPaths(child, seen));
        }
    }

    /**
     * Refuses a declaration the walk cannot attribute: an unknown kind, an {@code exists} root of several subtypes or
     * two {@code exists} roots of one entity apart. A type restriction may name several types, and two may differ.
     */
    private void declarations(List<ExpectedNarrowing> expected) {
        for (ExpectedNarrowing each : expected) {
            String entity = each.entity().getSimpleName();
            if (each.kind() == ExpectedNarrowing.Kind.TYPE_RESTRICTION) {
                continue;
            }
            if (each.kind() != ExpectedNarrowing.Kind.EXISTS_ROOT) {
                refuse("a " + each.kind() + " narrowing of " + entity + " is a kind the preflight does not recognise");
                return;
            }
            if (each.types().size() != 1) {
                refuse("a " + each.kind() + " narrowing of " + entity + " as " + simpleNames(each.types())
                        + " at once is one no sub-select root renders");
                return;
            }
            for (ExpectedNarrowing other : expected) {
                if (other.kind() == each.kind() && other.entity() == each.entity()
                        && !other.types().equals(each.types())) {
                    refuse("two " + each.kind() + " narrowings of " + entity + " declare different subtypes, "
                            + simpleNames(each.types()) + " and " + simpleNames(other.types())
                            + ", which the preflight cannot attribute");
                    return;
                }
            }
        }
    }

    @Override
    public void visitQuerySpec(QuerySpec spec) {
        if (refusal != null) {
            return;
        }
        Candidate candidate = candidates.remove(spec);
        Map<String, Discriminated> discriminated = new HashMap<>();
        Map<String, Read> roots = new HashMap<>();
        for (TableGroup root : spec.getFromClause().getRoots()) {
            root(root, discriminated, roots, spec, candidate);
            joinRoots.add(new JoinRoot(root, spec));
        }
        if (refusal == null && spec.getWhereClauseRestrictions() != null && !discriminated.isEmpty()) {
            where(spec.getWhereClauseRestrictions(), discriminated, spec);
        }
        if (refusal == null) {
            exists(spec.getWhereClauseRestrictions(), roots);
            exists(spec.getHavingClauseRestrictions(), roots);
            super.visitQuerySpec(spec);
        }
    }

    /** Checks the actual join target, including nested joins, after the root and declaration checks have passed. */
    private void joins(TableGroup owner, QuerySpec spec) {
        for (TableGroupJoin join : joinsOf(owner)) {
            TableGroup group = join.getJoinedGroup();
            List<TreatedJoin> declared = treatedJoins.get(group.getNavigablePath());
            if (declared == null && group.isInitialized()
                    && group.getPrimaryTableReference() instanceof UnionTableReference union
                    && !untreatedUnion(join, union, spec)) {
                return;
            }
            if (declared != null) {
                checkedJoins.add(group.getNavigablePath());
                for (TreatedJoin treated : declared) {
                    treatedJoin(join, spec, treated);
                }
            }
            if (group.isInitialized()) {
                joins(group, spec);
            }
        }
    }

    /**
     * Whether the {@code TABLE_PER_CLASS} {@code join} no treat was recorded for is proved to be untreated and to keep
     * every row of its entity: {@code union} is that entity's own, which reads each of its tables, and no condition of
     * {@code spec} restricts its discriminator to some of its concrete entities; refuses the statement otherwise.
     */
    private boolean untreatedUnion(TableGroupJoin join, UnionTableReference union, QuerySpec spec) {
        TableGroup group = join.getJoinedGroup();
        if (!treatsRead || treatedPaths.contains(group.getNavigablePath())
                || !(entity(group) instanceof UnionSubclassEntityPersister entity)) {
            refuse("a TABLE_PER_CLASS join has no recorded treated declaration");
            return false;
        }
        if (!ownUnion(union.getTableExpression(), entity)) {
            Set<String> missing = new TreeSet<>(branches(entity.getTableName()));
            missing.removeAll(branches(union.getTableExpression()));
            refuse("the untreated " + name(entity) + " join reads a union that is not its entity's own"
                    + (missing.isEmpty() ? "" : ", without the tables " + missing)
                    + ", so its rows are not proved to be kept");
            return false;
        }
        if (restricted(spec, union.getIdentificationVariable(), entity)) {
            refuse("the untreated " + name(entity) + " join is restricted by its discriminator, so its rows are not "
                    + "proved to be kept");
            return false;
        }
        return true;
    }

    /** The entity {@code group} reads: a joined or root entity, a to-one's target or a collection's element. */
    private static AbstractEntityPersister entity(TableGroup group) {
        Object part = group instanceof PluralTableGroup plural && plural.getElementTableGroup() != null
                ? plural.getElementTableGroup().getModelPart() : group.getModelPart();
        return part instanceof EntityValuedModelPart valued
                && valued.getEntityMappingType().getEntityPersister() instanceof AbstractEntityPersister entity
                ? entity : null;
    }

    /**
     * Whether a conjunct of {@code spec}'s {@code where}, or of any join's condition in it, {@link #restricts} the
     * node {@code alias} of {@code entity}: a collection's join holds the conditions on its element.
     */
    private static boolean restricted(QuerySpec spec, String alias, AbstractEntityPersister entity) {
        List<Predicate> conditions = new ArrayList<>();
        conditions.add(spec.getWhereClauseRestrictions());
        spec.getFromClause().getRoots().forEach(root -> conditions(root, conditions));
        return conditions.stream().anyMatch(condition -> restricts(condition, alias, entity));
    }

    private static void conditions(TableGroup group, List<Predicate> into) {
        for (TableGroupJoin join : joinsOf(group)) {
            into.add(join.getPredicate());
            if (join.getJoinedGroup().isInitialized()) {
                conditions(join.getJoinedGroup(), into);
            }
        }
    }

    private static List<TableGroupJoin> joinsOf(TableGroup group) {
        return Stream.concat(group.getTableGroupJoins().stream(), group.getNestedTableGroupJoins().stream()).toList();
    }

    /**
     * Whether a conjunct of {@code predicate} reads the discriminator of {@code entity}'s node {@code alias} other than
     * as a restriction that admits each of its concrete entities; an entity without inheritance has none.
     */
    private static boolean restricts(Predicate predicate, String alias, AbstractEntityPersister entity) {
        if (predicate == null || entity.getDiscriminatorMapping() == null) {
            return false;
        }
        Map<String, Discriminated> node = Map.of(alias, new Discriminated(entity, entity));
        class Reads extends AbstractSqlAstWalker {
            private boolean found;

            @Override
            public void visitColumnReference(ColumnReference column) {
                found |= column(column, node) != null;
            }

            // JOINED's discriminator names no node that is sure to be its own: a CASE over its tables on 7.4, an
            // expression without columns on 6.6. Any read of one of the hierarchy's counts.
            @Override
            public void visitSelfRenderingExpression(SelfRenderingExpression expression) {
                typed(expression);
            }

            @Override
            public void visitCaseSearchedExpression(CaseSearchedExpression expression) {
                typed(expression);
                super.visitCaseSearchedExpression(expression);
            }

            private void typed(Expression expression) {
                found |= expression.getExpressionType() instanceof EntityDiscriminatorMapping mapping
                        && mapping.findContainingEntityMapping().getRootEntityDescriptor()
                                == entity.getRootEntityDescriptor();
            }
        }
        for (Predicate conjunct : conjuncts(predicate, new ArrayList<>())) {
            Reads reads = new Reads();
            conjunct.accept(reads);
            if (reads.found) {
                Restriction restriction = restriction(conjunct, node);
                if (restriction == null || restriction.admitted() == null
                        || !restriction.admitted().containsAll(concrete(entity, new TreeSet<>()))) {
                    return true;
                }
            }
        }
        return false;
    }

    private void treatedJoin(TableGroupJoin join, QuerySpec spec, TreatedJoin treated) {
        TableGroup group = join.getJoinedGroup();
        if (!group.isInitialized() || !(group.getPrimaryTableReference() instanceof NamedTableReference table)
                || (join.getJoinType() != SqlAstJoinType.INNER && join.getJoinType() != SqlAstJoinType.LEFT)) {
            refuse("a treated TABLE_PER_CLASS join has an unrecognised SQL shape");
            return;
        }
        String expression = table.getTableExpression();
        Set<String> observed = branches(expression);
        Set<String> allowed = narrowing(treated.entity(), treated.subtype());
        EntityMappingType subtype = subtype(treated.entity(), treated.subtype());
        if (allowed == null || subtype == null || observed.isEmpty()
                || !branches(treated.entity().getTableName()).containsAll(observed)
                || !knownUnion(expression)) {
            refuse("a treated TABLE_PER_CLASS join has an unrecognised union shape");
            return;
        }
        Set<String> outside = new TreeSet<>(observed);
        outside.removeAll(allowed);
        if (outside.isEmpty() || restrictedTo(spec, group, table.getIdentificationVariable(), treated.entity(),
                subtype, join.getPredicate())) {
            return;
        }
        if (join.getJoinType() == SqlAstJoinType.LEFT
                && nullLeftReads(spec, group, table.getIdentificationVariable(), treated, outside, expression)) {
            return;
        }
        List<Predicate> conjuncts = new ArrayList<>();
        if (join.getPredicate() != null) {
            conjuncts(join.getPredicate(), conjuncts);
        }
        for (String branch : outside) {
            boolean nullKey = conjuncts.stream().anyMatch(predicate -> {
                if (predicate instanceof ComparisonPredicate equal && equal.getOperator() == ComparisonOperator.EQUAL
                        && equal.getLeftHandExpression() instanceof ColumnReference left
                        && equal.getRightHandExpression() instanceof ColumnReference right) {
                    String alias = table.getIdentificationVariable();
                    ColumnReference key = alias.equals(left.getQualifier()) && !alias.equals(right.getQualifier())
                            ? left : alias.equals(right.getQualifier()) && !alias.equals(left.getQualifier())
                            ? right : null;
                    return key != null && nullId(expression, branch, key.getColumnExpression());
                }
                return false;
            });
            if (!nullKey) {
                refuse("the treated " + name(treated.entity()) + " join as " + treated.subtype().getSimpleName()
                        + " keeps the union branch " + branch + " without a null join key or subtype restriction;"
                        + " make the base entity abstract, declare the join LEFT, or read only subtype-own columns");
            }
        }
    }

    /** A to-one LEFT match is indistinguishable from a miss only when every target read is null or guarded. */
    private static boolean nullLeftReads(QuerySpec spec, TableGroup group, String alias, TreatedJoin treated,
            Set<String> outside, String expression) {
        if (!(group.getModelPart() instanceof EntityAssociationMapping)
                || !(group.getModelPart() instanceof SingularAttributeMapping)) {
            return false;
        }
        Set<String> aliases = new HashSet<>();
        targetAliases(group, aliases);
        class Reads extends AbstractSqlAstWalker {
            private boolean safe = true;

            @Override
            public void visitColumnReference(ColumnReference column) {
                String qualifier = column.getQualifier();
                if (aliases.contains(qualifier) && (!alias.equals(qualifier) || outside.stream()
                        .anyMatch(branch -> !nullId(expression, branch, column.getColumnExpression())))) {
                    safe = false;
                }
            }

            @Override
            public void visitCaseSearchedExpression(CaseSearchedExpression value) {
                Set<String> concrete = concrete(subtype(treated.entity(), treated.subtype()), new TreeSet<>());
                Map<String, Discriminated> target =
                        Map.of(alias, new Discriminated(treated.entity(), treated.entity()));
                boolean nullElse = value.getOtherwise() == null
                        || value.getOtherwise() instanceof QueryLiteral<?> literal && literal.getLiteralValue() == null;
                if (nullElse && !value.getWhenFragments().isEmpty()
                        && value.getWhenFragments().stream().allMatch(when -> {
                    Restriction restriction = restriction(when.getPredicate(), target);
                    return restriction != null && restriction.root() != UNATTRIBUTED
                            && restriction.admitted() != null && concrete.containsAll(restriction.admitted());
                })) {
                    return;
                }
                super.visitCaseSearchedExpression(value);
            }

            @Override
            public void visitFromClause(FromClause fromClause) {
                // Join equalities are checked separately; inspect expressions in every query clause.
            }

            @Override
            public void visitSqlSelectionExpression(SqlSelectionExpression selection) {
                // The select clause already checks the referenced expression, which may refer to itself.
            }
        }
        Reads reads = new Reads();
        spec.accept(reads);
        return reads.safe;
    }

    private static void targetAliases(TableGroup group, Set<String> aliases) {
        if (!group.isInitialized()) {
            return;
        }
        aliases.add(group.getPrimaryTableReference().getIdentificationVariable());
        group.getTableReferenceJoins().forEach(join ->
                aliases.add(join.getJoinedTableReference().getIdentificationVariable()));
        Stream.concat(group.getTableGroupJoins().stream(), group.getNestedTableGroupJoins().stream())
                .forEach(join -> targetAliases(join.getJoinedGroup(), aliases));
    }

    /**
     * Whether the union {@code read} reads each table of {@code entity}'s own and every column as that one does: 7.4
     * renders a joined subtype's in another column and branch order, and both lines leave out a column only its
     * supertype's mapping has. A narrowed one lacks a table, or reads the columns of one as nulls.
     */
    private static boolean ownUnion(String read, UnionSubclassEntityPersister entity) {
        String own = entity.getTableName();
        if (read.equals(own)) {
            return true;
        }
        if (!knownUnion(read) || !knownUnion(own)) {
            return false;
        }
        Map<String, Set<String>> columns = selects(own);
        Map<String, Set<String>> kept = selects(read);
        return kept.keySet().equals(columns.keySet())
                && kept.entrySet().stream().allMatch(each -> columns.get(each.getKey()).containsAll(each.getValue()));
    }

    /** The select items of each branch of a {@link #knownUnion}, by its table. */
    private static Map<String, Set<String>> selects(String expression) {
        if (!expression.startsWith("(")) {
            return Map.of(expression, Set.of());
        }
        Map<String, Set<String>> selects = new HashMap<>();
        Matcher branch = UNION_SELECT.matcher("");
        for (String each : expression.substring(1, expression.length() - 1).split(" union all ")) {
            if (branch.reset(each).matches()) {
                selects.put(branch.group(2), new HashSet<>(List.of(branch.group(1).split(", "))));
            }
        }
        return selects;
    }

    /** The same lexical union shape understood by {@link #nullId}; anything else fails closed. */
    private static boolean knownUnion(String expression) {
        return !expression.startsWith("(") ? !expression.contains(" ")
                : expression.endsWith(")") && Stream.of(expression.substring(1, expression.length() - 1)
                        .split(" union all ")).allMatch(branch -> UNION_SELECT.matcher(branch).matches());
    }

    /**
     * An order or group item that refers to a select item, which the select clause's walk reads: the base walker
     * follows it to the item's expression, which can be the reference itself, and never returns.
     */
    @Override
    public void visitSqlSelectionExpression(SqlSelectionExpression expression) {
    }

    @Override
    public void visitFunctionTableReference(FunctionTableReference reference) {
        refuse("a function table is a shape the preflight does not recognise");
    }

    @Override
    public void visitValuesTableReference(ValuesTableReference reference) {
        refuse("a values table is a shape the preflight does not recognise");
    }

    /**
     * Checks one {@code from} root of {@code spec} against its own entity's rows, records it in {@code roots} and its
     * discriminator column in {@code discriminated}. A narrowed root is refused, unless {@code spec} is a
     * {@code candidate} and the root consumes a declaration (D-157).
     */
    private void root(TableGroup root, Map<String, Discriminated> discriminated, Map<String, Read> roots,
            QuerySpec spec, Candidate candidate) {
        if (root instanceof CteTableGroup || root instanceof QueryPartTableGroup) {
            return; // the CTE body and the derived table's query are walked as statements of their own
        }
        if (root instanceof PluralTableGroup plural
                && root.getModelPart() instanceof PluralAttributeMapping collection) {
            collection(plural, collection, discriminated, spec);
            return;
        }
        if (!(root.getModelPart() instanceof AbstractEntityPersister entity)) {
            refuse("a " + root.getClass().getSimpleName() + " root is a shape the preflight does not recognise");
            return;
        }
        root(root, entity, discriminated, roots, spec, candidate);
    }

    /**
     * Checks a {@code from} root of {@code spec} that is an untreated {@code collection}: its element and index
     * entities each pass a root's checks, which no declaration relaxes in a sub-select of no candidate, and a table of
     * its own is read whole. An element is not recorded as a root, so no declared narrowing is correlated to it.
     */
    private void collection(PluralTableGroup root, PluralAttributeMapping collection,
            Map<String, Discriminated> discriminated, QuerySpec spec) {
        String as = "the collection " + collection.getAttributeName();
        if (!treatsRead || spec == top || treatedPaths.contains(root.getNavigablePath())) {
            refuse(as + " is read by a " + root.getClass().getSimpleName() + " root the preflight does "
                    + "not know to be untreated");
            return;
        }
        String table = collection.getSeparateCollectionTable();
        TableGroup element = root.getElementTableGroup();
        if (table == null ? element == null || !element.isInitialized()
                : !(root.getPrimaryTableReference() instanceof NamedTableReference read
                        && table.equals(read.getTableExpression()) && root.getTableReferenceJoins().isEmpty())) {
            refuse(as + " is read by a " + root.getClass().getSimpleName() + " root in a shape the preflight does not "
                    + "recognise");
            return;
        }
        for (TableGroup part : new TableGroup[] {element, root.getIndexTableGroup()}) {
            if (refusal != null || part == null || !part.isInitialized()
                    || part.getModelPart() instanceof EmbeddableValuedModelPart) {
                // A basic part or an entity the statement reads no column of, or an embeddable, whose columns are the
                // collection table's: what its to-ones join is checked as each join of the root is.
                continue;
            }
            AbstractEntityPersister entity = entity(part);
            if (entity == null) {
                refuse(as + " is read through a " + part.getClass().getSimpleName() + ", a shape the preflight does "
                        + "not recognise");
                return;
            }
            root(part, entity, discriminated, new HashMap<>(), spec, null);
            if (refusal == null && !(part.getPrimaryTableReference() instanceof NamedTableReference read
                    && (!(entity instanceof UnionSubclassEntityPersister union)
                            || ownUnion(read.getTableExpression(), union))
                    && !restricted(spec, read.getIdentificationVariable(), entity))) {
                refuse(name(entity) + ", read through " + as + ", is restricted by its discriminator or read from a "
                        + "union that is not its own, so its rows are not proved to be kept");
            }
        }
    }

    /** As above, for a root that reads {@code entity}. */
    private void root(TableGroup root, AbstractEntityPersister entity, Map<String, Discriminated> discriminated,
            Map<String, Read> roots, QuerySpec spec, Candidate candidate) {
        if (!(root.getPrimaryTableReference() instanceof NamedTableReference table)) {
            refuse(name(entity) + " is read from a " + root.getPrimaryTableReference().getClass().getSimpleName()
                    + ", a shape the preflight does not recognise");
            return;
        }
        String read = table.getTableExpression();
        Set<String> own;
        // How the root is narrowed, and what it reads then, compared with what a declared subtype renders.
        String lost = null;
        Set<String> narrowing = null;
        if (entity instanceof SingleTableEntityPersister single) {
            own = tables(single);
            Set<String> values = read.equals(single.getTableName()) ? null : derivedValues(single, read);
            // A subtype an exists joins is read from a derived table of its own values, which holds each of its rows.
            if (!read.equals(single.getTableName())
                    && (values == null || !values.equals(narrowing(entity, entity.getMappedClass())))) {
                lost = name(entity) + " is read from a derived table restricted to some of its subtypes, so its "
                        + "other rows are lost";
                narrowing = values;
            }
        } else if (entity instanceof JoinedSubclassEntityPersister) {
            own = tables(entity);
            if (!own.contains(read)) {
                refuse(name(entity) + " is read from the table " + read + ", which holds only some of its rows");
                return;
            }
        } else if (entity instanceof UnionSubclassEntityPersister union) {
            own = branches(union.getTableName());
            Set<String> missing = new TreeSet<>(own);
            missing.removeAll(branches(read));
            // A branch that reads a null id is kept in name only.
            own.stream().filter(each -> nullId(read, each, idColumn(entity))).forEach(missing::add);
            if (!missing.isEmpty()) {
                lost = name(entity) + " is read from a union without the tables " + missing + ", so their rows are "
                        + "lost";
                narrowing = branches(read);
            }
        } else {
            refuse(name(entity) + " has a " + entity.getClass().getSimpleName() + ", a persister the preflight does "
                    + "not recognise");
            return;
        }
        Set<String> joined = new LinkedHashSet<>();
        for (TableReferenceJoin join : root.getTableReferenceJoins()) {
            String other = join.getJoinedTableReference().getTableExpression();
            if (join.getJoinType() != SqlAstJoinType.LEFT && !own.contains(other)) {
                joined.add(other);
            }
        }
        if (!joined.isEmpty()) {
            String inner = name(entity) + " is INNER joined to the table " + joined.iterator().next() + ", so the "
                    + "rows of its other subtypes are lost";
            if (lost != null || !(entity instanceof JoinedSubclassEntityPersister)) {
                refuse(inner); // a narrowing no strategy renders for one treat
                return;
            }
            lost = inner;
            narrowing = joined;
        }
        if (lost == null && candidate != null && candidate.kind() == ExpectedNarrowing.Kind.EXISTS_ROOT) {
            // Hibernate 7.4.14 (HHH-20818) may render an exists root's treat as a restriction of its discriminator
            // in its where or an INNER join's condition, instead of narrowing what the root reads (a derived table,
            // an INNER join to the subtype's tables, a union of its tables only): the same rows, narrowed there.
            for (ExpectedNarrowing declared : unused) {
                EntityMappingType subtype = subtype(entity, declared.types().iterator().next());
                if (declared.entity() == entity.getMappedClass() && subtype != null && subtype != entity
                        && restrictedTo(spec, root, table.getIdentificationVariable(), entity, subtype)) {
                    lost = name(entity) + " is restricted to some of its subtypes, so its other rows are lost";
                    narrowing = narrowing(entity, declared.types().iterator().next());
                    break;
                }
            }
        }
        EntityMappingType readAs = entity;
        if (lost != null) {
            if (candidate == null) {
                if (spec != top || !typeRestricted(entity, narrowing)) {
                    refuse(lost);
                    return;
                }
            } else {
                readAs = attribute(candidate, entity, root, narrowing, spec, lost);
                if (readAs == null) {
                    return;
                }
            }
        }
        roots.put(table.getIdentificationVariable(), new Read(entity, lost != null));
        if (entity.getDiscriminatorMapping() != null) {
            discriminated.put(table.getIdentificationVariable(), new Discriminated(entity, readAs));
        }
    }

    /**
     * The subtype a narrowed root of a {@code candidate} sub-select is read as once it consumes a declaration, or
     * {@code null} after refusing it, {@code lost} saying how it was narrowed: an {@code exists} root must be
     * correlated to an untreated parent root by their ids, and the declaration must be of the candidate's kind and
     * the root's entity, with a subtype that renders {@code narrowing}.
     */
    private EntityMappingType attribute(Candidate candidate, AbstractEntityPersister entity, TableGroup group,
            Set<String> narrowing, QuerySpec spec, String lost) {
        NamedTableReference table = (NamedTableReference) group.getPrimaryTableReference();
        String root = name(entity) + "'s " + candidate.kind() + " sub-select root";
        if (candidate.kind() == ExpectedNarrowing.Kind.EXISTS_ROOT) {
            String uncorrelated = correlation(candidate, entity, table, spec);
            if (uncorrelated != null) {
                refuse(root + " " + uncorrelated + ": " + lost);
                return null;
            }
        }
        if (narrowing == null) {
            refuse(root + " is read from a derived table the preflight does not recognise: " + lost);
            return null;
        }
        for (Iterator<ExpectedNarrowing> each = unused.iterator(); each.hasNext(); ) {
            ExpectedNarrowing declared = each.next();
            Class<?> type = declared.types().iterator().next();
            String alias = table.getIdentificationVariable();
            if (declared.kind() == candidate.kind() && declared.entity() == entity.getMappedClass()
                    && narrowing.equals(rendered(entity, type, narrowing, table.getTableExpression(),
                            () -> restrictedTo(spec, group, alias, entity, subtype(entity, type))))) {
                each.remove();
                return subtype(entity, type);
            }
        }
        refuse(root + " is narrowed as no narrowing the engine declared renders it: " + lost);
        return null;
    }

    /**
     * Why an {@code exists} root read from {@code table} is not correlated to its parent's root, or {@code null}: a
     * top-level {@code =} of its single id column and the id column of an untreated parent root of its hierarchy.
     */
    private static String correlation(Candidate candidate, AbstractEntityPersister entity, NamedTableReference table,
            QuerySpec spec) {
        String id = idColumn(entity);
        if (id == null) {
            return "has no single id column to correlate";
        }
        if (spec.getWhereClauseRestrictions() == null) {
            return "is not correlated to its parent's root";
        }
        for (Predicate conjunct : conjuncts(spec.getWhereClauseRestrictions(), new ArrayList<>())) {
            if (conjunct instanceof ComparisonPredicate equal && equal.getOperator() == ComparisonOperator.EQUAL
                    && equal.getLeftHandExpression() instanceof ColumnReference left
                    && equal.getRightHandExpression() instanceof ColumnReference right) {
                for (ColumnReference[] sides : new ColumnReference[][] {{left, right}, {right, left}}) {
                    String why = correlation(candidate, entity, table, id, sides[0], sides[1]);
                    if (why == null || !why.isEmpty()) {
                        return why;
                    }
                }
            }
        }
        return "is not correlated to its parent's root by their ids";
    }

    /**
     * {@code null} when {@code own = parent} correlates the root read from {@code table} to an untreated parent root
     * by their ids, a reason when the parent root is narrowed, else empty.
     */
    private static String correlation(Candidate candidate, AbstractEntityPersister entity, NamedTableReference table,
            String id, ColumnReference own, ColumnReference parent) {
        Read outer = candidate.parentRoots().get(parent.getQualifier());
        if (own.isColumnExpressionFormula() || parent.isColumnExpressionFormula() || outer == null
                || !table.getIdentificationVariable().equals(own.getQualifier())
                || !id.equals(own.getColumnExpression())
                || outer.entity().getRootEntityDescriptor() != entity.getRootEntityDescriptor()
                || !parent.getColumnExpression().equals(idColumn(outer.entity()))) {
            return "";
        }
        return outer.narrowed() ? "is correlated to a parent root that is itself narrowed" : null;
    }

    /** {@code entity}'s single id column, or {@code null} when its id spans several. */
    private static String idColumn(AbstractEntityPersister entity) {
        String[] columns = entity.getIdentifierColumnNames();
        return columns.length == 1 ? columns[0] : null;
    }

    /**
     * What a root of {@code entity} treated as {@code type} reads when it is narrowed: the discriminator values of the
     * concrete entities of {@code type}'s on {@code SINGLE_TABLE}, the tables beyond {@code entity}'s it is joined to
     * on {@code JOINED}, its union's tables on {@code TABLE_PER_CLASS}; {@code null} for a type outside the hierarchy.
     */
    private static Set<String> narrowing(AbstractEntityPersister entity, Class<?> type) {
        EntityMappingType subtype = subtype(entity, type);
        if (subtype == null) {
            return null;
        }
        if (entity instanceof SingleTableEntityPersister) {
            Set<String> values = new HashSet<>();
            concreteTypes(subtype, new ArrayList<>()).forEach(each ->
                    values.add(((AbstractEntityPersister) each.getEntityPersister()).getDiscriminatorSQLValue()));
            return values;
        }
        if (entity instanceof JoinedSubclassEntityPersister) {
            Set<String> tables = tables(subtype);
            tables.removeAll(tables(entity));
            return tables;
        }
        return subtype.getEntityPersister() instanceof UnionSubclassEntityPersister union
                ? branches(union.getTableName()) : null;
    }

    /**
     * What a sub-select root of {@code entity} reads when the engine treats it as {@code type}, given what it was
     * {@code observed} reading from the table {@code expression}: its {@link #narrowing}, and on
     * {@code TABLE_PER_CLASS} also
     * {@code entity}'s own table when the union keeps it and none of that table's rows can match. Both lines keep the
     * correlated root's own table in the union of a treat as a subtype with subtypes of its own (D-157); its rows are
     * then left out only when that branch reads a null id, which the id correlation never matches, or when
     * {@code restricted}: a restriction of the root's {@code clazz_} to exactly {@code type}'s concrete entities is a
     * top-level conjunct of the {@code where} or of an {@code INNER} join's condition from the root. A branch whose
     * rows keep their id and are only read through a {@code CASE} guard is not: an {@code is null} test of the
     * guarded column matches them.
     */
    static Set<String> rendered(AbstractEntityPersister entity, Class<?> type, Set<String> observed,
            String expression, BooleanSupplier restricted) {
        Set<String> narrowing = narrowing(entity, type);
        if (narrowing == null || !(entity instanceof UnionSubclassEntityPersister union)
                || !observed.contains(union.getTableName(0)) || narrowing.contains(union.getTableName(0))) {
            return narrowing;
        }
        EntityMappingType subtype = subtype(entity, type);
        if (subtype.getSubMappingTypes().isEmpty()
                || !(nullId(expression, union.getTableName(0), idColumn(entity)) || restricted.getAsBoolean())) {
            return narrowing;
        }
        Set<String> kept = new HashSet<>(narrowing);
        kept.add(union.getTableName(0));
        return kept;
    }

    /**
     * Whether the {@code TABLE_PER_CLASS} union {@code expression} reads {@code table}'s rows with a null {@code id},
     * as {@code null as id} or, on some dialects, {@code cast(null as bigint) as id} in that table's branch;
     * {@code false} for a union of another shape.
     */
    private static boolean nullId(String expression, String table, String id) {
        if (id == null || !expression.startsWith("(") || !expression.endsWith(")")) {
            return false;
        }
        for (String branch : expression.substring(1, expression.length() - 1).split(" union all ")) {
            Matcher select = UNION_SELECT.matcher(branch);
            if (select.matches() && select.group(2).equals(table)) {
                Pattern nullId = Pattern.compile("(?:null|cast\\(null as [^,]+\\)) as " + Pattern.quote(id));
                return Stream.of(select.group(1).split(", ")).anyMatch(item -> nullId.matcher(item).matches());
            }
        }
        return false;
    }

    /**
     * Whether a top-level conjunct of {@code spec}'s {@code where}, or of the condition of an {@code INNER} join from
     * {@code group}, which drops the root's rows it fails as the {@code where} does, restricts the discriminator of
     * the root read as {@code alias} to exactly the concrete entities of {@code subtype}.
     */
    private static boolean restrictedTo(QuerySpec spec, TableGroup group, String alias,
            AbstractEntityPersister entity, EntityMappingType subtype) {
        return restrictedTo(spec, group, alias, entity, subtype, null);
    }

    private static boolean restrictedTo(QuerySpec spec, TableGroup group, String alias,
            AbstractEntityPersister entity, EntityMappingType subtype, Predicate on) {
        List<Predicate> conjuncts = new ArrayList<>();
        if (on != null) {
            conjuncts(on, conjuncts);
        }
        if (spec.getWhereClauseRestrictions() != null) {
            conjuncts(spec.getWhereClauseRestrictions(), conjuncts);
        }
        for (TableGroupJoin join : group.getTableGroupJoins()) {
            if (join.getJoinType() == SqlAstJoinType.INNER && join.getPredicate() != null) {
                conjuncts(join.getPredicate(), conjuncts);
            }
        }
        Map<String, Discriminated> root = Map.of(alias, new Discriminated(entity, entity));
        Set<String> concrete = concrete(subtype, new TreeSet<>());
        for (Predicate conjunct : conjuncts) {
            Restriction restriction = restriction(conjunct, root);
            if (restriction != null && restriction.root() != UNATTRIBUTED
                    && concrete.equals(restriction.admitted())) {
                return true;
            }
        }
        return false;
    }

    /** {@code entity} or the subtype of it whose class is {@code type}, or {@code null}. */
    private static EntityMappingType subtype(EntityMappingType entity, Class<?> type) {
        if (entity.getEntityPersister().getMappedClass() == type) {
            return entity;
        }
        for (EntityMappingType sub : entity.getSubMappingTypes()) {
            EntityMappingType found = subtype(sub, type);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /**
     * The discriminator values a {@code SINGLE_TABLE} root's derived table {@code read} restricts its table to, or
     * {@code null} for a derived table of another shape.
     */
    private static Set<String> derivedValues(SingleTableEntityPersister entity, String read) {
        Matcher derived = DERIVED.matcher(read);
        EntityDiscriminatorMapping discriminator = entity.getDiscriminatorMapping();
        if (!derived.matches() || !derived.group(1).equals(entity.getTableName()) || discriminator == null) {
            return null;
        }
        // A formula discriminator renders its template over the derived table's alias, a column one qualified by it.
        String column = discriminator.isFormula()
                ? discriminator.getSelectionExpression().replace(Template.TEMPLATE, "t")
                : "t." + discriminator.getSelectionExpression();
        if (!column.equals("t." + derived.group(2))) {
            return null;
        }
        return derived.group(3) != null ? Set.of(derived.group(3).split(", ")) : Set.of(derived.group(4));
    }

    /**
     * Whether an {@code ofType} the engine declared keeps no row a root of {@code entity} narrowed to
     * {@code narrowing} loses (D-158): every declared type's rows are read, in the derived table's discriminator
     * values on {@code SINGLE_TABLE}, the union's tables on {@code TABLE_PER_CLASS}, and on {@code JOINED} every
     * table the root is {@code INNER} joined to holds them. Only the statement's own single root of that entity.
     */
    private boolean typeRestricted(AbstractEntityPersister entity, Set<String> narrowing) {
        if (narrowing == null || top.getFromClause().getRoots().stream()
                .filter(root -> root.getModelPart() == entity).count() != 1) {
            return false;
        }
        for (ExpectedNarrowing declared : restrictions) {
            if (declared.entity() != entity.getMappedClass()) {
                continue;
            }
            boolean kept = true;
            for (Class<?> type : declared.types()) {
                Set<String> rows = narrowing(entity, type);
                kept &= rows != null && (entity instanceof JoinedSubclassEntityPersister ? rows.containsAll(narrowing)
                        : narrowing.containsAll(rows));
            }
            if (kept) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code restriction}, a top-level conjunct of {@code spec}'s {@code where}, admits every type an
     * {@code ofType} the engine declared on its root keeps, so it loses no row that {@code ofType} keeps (D-158).
     */
    private boolean typeRestricted(Restriction restriction, Map<String, Discriminated> discriminated,
            QuerySpec spec) {
        AbstractEntityPersister entity = restriction.root().entity();
        if (spec != top || discriminated.values().stream().filter(root -> root.entity() == entity).count() != 1) {
            return false;
        }
        for (ExpectedNarrowing declared : restrictions) {
            if (declared.entity() == entity.getMappedClass() && declared.types().stream().allMatch(type -> {
                EntityMappingType subtype = subtype(restriction.root().readAs(), type);
                return subtype != null && restriction.admitted().contains(name(subtype));
            })) {
                return true;
            }
        }
        return false;
    }

    /**
     * Marks each {@code exists} that is a direct operand of {@code predicate}, under {@code AND}, {@code OR} and
     * {@code NOT}, as a sub-select whose correlated root a declaration can narrow.
     */
    private void exists(Predicate predicate, Map<String, Read> roots) {
        if (predicate instanceof GroupedPredicate grouped) {
            exists(grouped.getSubPredicate(), roots);
        } else if (predicate instanceof NegatedPredicate negated) {
            exists(negated.getPredicate(), roots);
        } else if (predicate instanceof Junction junction) {
            junction.getPredicates().forEach(each -> exists(each, roots));
        } else if (predicate instanceof ExistsPredicate exists
                && exists.getExpression().getQueryPart() instanceof QuerySpec sub) {
            candidates.put(sub, new Candidate(ExpectedNarrowing.Kind.EXISTS_ROOT, roots));
        }
    }

    /**
     * Checks the discriminator restrictions of a {@code where}: a top-level {@code in} or {@code =} on a root's
     * discriminator must admit each concrete entity of the entity the root is read as (its own, or the subtype a
     * declaration narrowed it to), and any other read of it outside a {@code CASE} guard is a narrowing the walk
     * cannot attribute. A discriminator is a column, a formula, {@code TABLE_PER_CLASS}'s {@code clazz_} or
     * {@code JOINED}'s {@code CASE} over the root's tables.
     */
    private void where(Predicate where, Map<String, Discriminated> discriminated, QuerySpec spec) {
        List<Predicate> others = new ArrayList<>();
        for (Predicate conjunct : conjuncts(where, new ArrayList<>())) {
            Restriction restriction = restriction(conjunct, discriminated);
            if (restriction == null) {
                others.add(conjunct);
                continue;
            }
            if (restriction.root() == UNATTRIBUTED) {
                refuse("a discriminator restriction reads no root of its query the preflight can attribute it to");
                return;
            }
            String entity = name(restriction.root().entity());
            if (restriction.admitted() == null) {
                refuse(entity + "'s discriminator is restricted to a value that names no entity, a narrowing the "
                        + "preflight cannot attribute");
                return;
            }
            Set<String> lost = concrete(restriction.root().readAs(), new TreeSet<>());
            lost.removeAll(restriction.admitted());
            if (!lost.isEmpty() && !typeRestricted(restriction, discriminated, spec)) {
                refuse(entity + " is restricted by its discriminator, so the rows of " + lost + " are lost");
                return;
            }
        }
        DiscriminatorReads reads = new DiscriminatorReads(discriminated);
        others.forEach(other -> other.accept(reads));
        if (reads.entity != null) {
            refuse(reads.entity + "'s discriminator is tested outside a top-level restriction, a narrowing the "
                    + "preflight cannot attribute");
        }
    }

    /**
     * The discriminator restriction {@code conjunct} is, a non-negated {@code in} or {@code =} on a root's
     * discriminator, with the names of the entities its values admit ({@code null} when one names none); or
     * {@code null} when it is none.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Restriction restriction(Predicate conjunct, Map<String, Discriminated> discriminated) {
        Expression tested;
        List<Expression> values;
        if (conjunct instanceof InListPredicate in && !in.isNegated()) {
            tested = in.getTestExpression();
            values = in.getListExpressions();
        } else if (conjunct instanceof ComparisonPredicate comparison
                && comparison.getOperator() == ComparisonOperator.EQUAL) {
            tested = comparison.getLeftHandExpression();
            values = List.of(comparison.getRightHandExpression());
        } else {
            return null;
        }
        Discriminated root = discriminator(tested, discriminated);
        if (root == null || root == UNATTRIBUTED) {
            return root == null ? null : new Restriction(root, null);
        }
        DiscriminatorConverter converter = root.entity().getDiscriminatorMapping().getValueConverter();
        Set<String> admitted = new HashSet<>();
        for (Expression value : values) {
            EntityMappingType indicated = null;
            if (value instanceof QueryLiteral<?> literal) {
                try {
                    indicated = converter.getDetailsForRelationalForm(literal.getLiteralValue()).getIndicatedEntity();
                } catch (RuntimeException unknown) {
                    // Left null: a value no entity of the hierarchy has.
                }
            } else if (value instanceof EntityTypeLiteral type) {
                indicated = type.getEntityTypeDescriptor();
            }
            if (indicated == null) {
                return new Restriction(root, null);
            }
            admitted.add(name(indicated));
        }
        return new Restriction(root, admitted);
    }

    /**
     * The root whose discriminator {@code tested} reads, {@link #UNATTRIBUTED} when it reads a discriminator of no
     * single root of {@code discriminated}, or {@code null} when it reads none. A {@code type(...)} read is typed by
     * its discriminator mapping and names its root's alias in its columns; 6.6 renders {@code JOINED}'s without
     * columns, so that one is never attributed.
     */
    private static Discriminated discriminator(Expression tested, Map<String, Discriminated> discriminated) {
        List<ColumnReference> columns = new ArrayList<>();
        tested.accept(new AbstractSqlAstWalker() {
            @Override
            public void visitColumnReference(ColumnReference column) {
                columns.add(column);
            }
        });
        if (tested.getExpressionType() instanceof EntityDiscriminatorMapping mapping) {
            EntityMappingType hierarchy = mapping.findContainingEntityMapping().getRootEntityDescriptor();
            Discriminated found = null;
            for (Map.Entry<String, Discriminated> each : discriminated.entrySet()) {
                if (each.getValue().entity().getRootEntityDescriptor() == hierarchy
                        && columns.stream().anyMatch(column -> each.getKey().equals(column.getQualifier()))) {
                    if (found != null) {
                        return UNATTRIBUTED;
                    }
                    found = each.getValue();
                }
            }
            return found == null ? UNATTRIBUTED : found;
        }
        return columns.size() == 1 && columns.get(0) == tested ? column(columns.get(0), discriminated) : null;
    }

    /**
     * The root that reads {@code column} as its discriminator column, formula or {@code clazz_}, or {@code null}.
     */
    private static Discriminated column(ColumnReference column, Map<String, Discriminated> discriminated) {
        Discriminated root = discriminated.get(column.getQualifier());
        if (root == null) {
            return null;
        }
        EntityDiscriminatorMapping discriminator = root.entity().getDiscriminatorMapping();
        String expected = discriminator.isFormula()
                ? discriminator.getSelectionExpression().replace(Template.TEMPLATE, column.getQualifier())
                : discriminator.getSelectionExpression();
        return column.isColumnExpressionFormula() == discriminator.isFormula()
                && column.getColumnExpression().equals(expected) ? root : null;
    }

    private static List<Predicate> conjuncts(Predicate predicate, List<Predicate> into) {
        if (predicate instanceof GroupedPredicate grouped) {
            return conjuncts(grouped.getSubPredicate(), into);
        }
        if (predicate instanceof Junction junction && junction.getNature() == Junction.Nature.CONJUNCTION) {
            junction.getPredicates().forEach(each -> conjuncts(each, into));
            return into;
        }
        into.add(predicate);
        return into;
    }

    /** {@code entity}'s concrete entities, itself included. */
    private static List<EntityMappingType> concreteTypes(EntityMappingType entity, List<EntityMappingType> into) {
        if (!entity.isAbstract()) {
            into.add(entity);
        }
        entity.getSubMappingTypes().forEach(sub -> concreteTypes(sub, into));
        return into;
    }

    private static String simpleNames(Set<Class<?>> types) {
        return types.stream().map(Class::getSimpleName).toList().toString();
    }

    /** The names of {@code entity}'s concrete entities, itself included. */
    private static Set<String> concrete(EntityMappingType entity, Set<String> into) {
        concreteTypes(entity, new ArrayList<>()).forEach(each -> into.add(name(each)));
        return into;
    }

    /** The tables holding each row of {@code entity}: its own and its supertypes', secondary tables included. */
    private static Set<String> tables(EntityMappingType entity) {
        Set<String> tables = new HashSet<>();
        for (EntityMappingType type = entity; type != null; type = type.getSuperMappingType()) {
            if (type.getEntityPersister() instanceof SingleTableEntityPersister single) {
                for (int i = 0; i < single.getTableSpan(); i++) {
                    tables.add(single.getTableName(i));
                }
            } else if (type.getEntityPersister() instanceof JoinedSubclassEntityPersister joined) {
                for (int i = 0; i < joined.getTableSpan(); i++) {
                    tables.add(joined.getTableName(i));
                }
            }
        }
        return tables;
    }

    /** The tables a {@code TABLE_PER_CLASS} table expression reads: a plain table, or each branch of its union. */
    private static Set<String> branches(String expression) {
        if (!expression.startsWith("(")) {
            return Set.of(expression);
        }
        Set<String> tables = new HashSet<>();
        Matcher branch = UNION_BRANCH.matcher(expression);
        while (branch.find()) {
            tables.add(branch.group(1));
        }
        return tables;
    }

    /** The entity's class, as the renderer's other reasons name it. */
    private static String name(EntityMappingType entity) {
        return entity.getEntityPersister().getMappedClass().getSimpleName();
    }

    private void refuse(String reason) {
        if (refusal == null) {
            refusal = reason;
        }
    }

    /** A root a query spec reads, and whether a declaration let it be narrowed. */
    private record Read(AbstractEntityPersister entity, boolean narrowed) {
    }

    private record TreatedJoin(UnionSubclassEntityPersister entity, Class<?> subtype) {
    }

    private record JoinRoot(TableGroup group, QuerySpec spec) {
    }

    /** A sub-select a declaration of {@code kind} can narrow, and the roots of its parent query spec. */
    private record Candidate(ExpectedNarrowing.Kind kind, Map<String, Read> parentRoots) {
    }

    /** A root with a discriminator, and the entity its rows are expected to be: its own, or a declared subtype. */
    private record Discriminated(AbstractEntityPersister entity, EntityMappingType readAs) {
    }

    /** A top-level discriminator restriction of {@code root}, admitting the entities named, or {@code null}. */
    private record Restriction(Discriminated root, Set<String> admitted) {
    }

    /** Finds a read of a root's discriminator outside a {@code CASE} guard, which only picks a shared column. */
    private static final class DiscriminatorReads extends AbstractSqlAstWalker {

        private final Map<String, Discriminated> discriminated;

        private String entity;

        DiscriminatorReads(Map<String, Discriminated> discriminated) {
            this.discriminated = discriminated;
        }

        @Override
        public void visitColumnReference(ColumnReference column) {
            Discriminated root = column(column, discriminated);
            if (entity == null && root != null) {
                entity = name(root.entity());
            }
        }

        /**
         * A sub-select's joins, whose conditions test a treated join's discriminator: a join is not checked, as in
         * the outer walk, and the sub-select's {@code where} is walked here and again as a statement of its own.
         */
        @Override
        public void visitFromClause(FromClause fromClause) {
        }

        /** 6.6 renders a {@code JOINED} discriminator as an expression of its own, typed by its mapping. */
        @Override
        public void visitSelfRenderingExpression(SelfRenderingExpression expression) {
            discriminator(expression);
        }

        @Override
        public void visitCaseSearchedExpression(CaseSearchedExpression expression) {
            // A CASE guard reads the discriminator to pick a column, and keeps every row; 7.4 renders a JOINED
            // discriminator as a CASE typed by its mapping, which is a read.
            discriminator(expression);
        }

        private void discriminator(Expression expression) {
            if (entity == null && expression.getExpressionType() instanceof EntityDiscriminatorMapping mapping) {
                entity = name(mapping.findContainingEntityMapping());
            }
        }

        @Override
        public void visitSqlSelectionExpression(SqlSelectionExpression expression) {
            // A select item's reference, as in the outer walk.
        }

        @Override
        public void visitCaseSimpleExpression(CaseSimpleExpression expression) {
            // As above.
        }
    }
}
