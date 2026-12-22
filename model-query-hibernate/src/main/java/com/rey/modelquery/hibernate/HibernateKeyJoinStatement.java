package com.rey.modelquery.hibernate;

import com.rey.modelquery.annotations.JoinKind;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Selection;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.WeakHashMap;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.query.SortDirection;
import org.hibernate.query.sqm.NodeBuilder;
import org.hibernate.query.sqm.SqmQuerySource;
import org.hibernate.query.sqm.tree.SqmCopyContext;
import org.hibernate.query.sqm.tree.SqmJoinType;
import org.hibernate.query.sqm.tree.domain.SqmDerivedRoot;
import org.hibernate.query.sqm.tree.domain.SqmPath;
import org.hibernate.query.sqm.tree.expression.SqmExpression;
import org.hibernate.query.sqm.tree.from.SqmCteJoin;
import org.hibernate.query.sqm.tree.from.SqmDerivedJoin;
import org.hibernate.query.sqm.tree.select.SqmQuerySpec;
import org.hibernate.query.sqm.tree.select.SqmSelectClause;
import org.hibernate.query.sqm.tree.select.SqmSelectStatement;
import org.hibernate.query.sqm.tree.select.SqmSortSpecification;
import org.hibernate.query.sqm.tree.select.SqmSubQuery;
import org.hibernate.sql.ast.tree.cte.CteTableGroup;
import org.hibernate.sql.ast.tree.from.NamedTableReference;
import org.hibernate.sql.ast.tree.from.QueryPartTableReference;
import org.hibernate.sql.ast.tree.from.TableGroup;
import org.hibernate.sql.ast.tree.select.QuerySpec;
import org.hibernate.sql.ast.tree.select.SelectStatement;

/** One row of target-only flags, even if the paged payload has no row (R-SRC-27). */
final class HibernateKeyJoinStatement {

    private static final String PRESENT = "mq_payload_present";
    private static final Set<SessionFactoryImplementor> UNSERVED =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private HibernateKeyJoinStatement() {}

    /**
     * Makes {@code sf} fail as a line whose translation members moved, so the refusal can be exercised on the running
     * Hibernate. A test seam, as {@link HibernateMutations#unserved} is.
     */
    static void unserved(SessionFactoryImplementor sf) {
        UNSERVED.add(sf);
    }

    /** Empty when this Hibernate cannot supply the statement; a moved member throws {@link LinkageError}. */
    static Optional<CriteriaQuery<Tuple>> wrap(CriteriaQuery<Tuple> payload, CriteriaQuery<Tuple> checks,
            OptionalInt offset, int maxRows) {
        if (!(payload instanceof SqmSelectStatement<Tuple> original)
                || !(checks instanceof SqmSelectStatement<Tuple> flags)) {
            return Optional.empty();
        }
        if (!UNSERVED.isEmpty()
                && UNSERVED.contains(original.nodeBuilder().getTypeConfiguration().getSessionFactory())) {
            throw new NoSuchMethodError("unserved");
        }
        return Sorting.ACCESSORS.flatMap(accessors -> copied(accessors, original, flags, offset, maxRows));
    }

    private static Optional<CriteriaQuery<Tuple>> copied(Accessors accessors, SqmSelectStatement<Tuple> original,
            SqmSelectStatement<Tuple> flags, OptionalInt offset, int maxRows) {
        var top = original.copy(SqmCopyContext.noParamCopyContext());
        var spec = top.getQuerySpec();
        if (spec.containsCollectionFetches()) {
            return Optional.empty();
        }
        NodeBuilder cb = top.nodeBuilder();
        if (cb.isJpaQueryComplianceEnabled()) {
            return Optional.empty();
        }
        List<? extends Selection<?>> columns = items(top.getSelection());
        List<String> aliases = columns.stream().map(Selection::getAlias).toList();
        int width = columns.size();
        var projected = new ArrayList<Selection<?>>(columns);
        var orders = new ArrayList<Sort>();
        for (var order : top.getOrderList()) {
            var sort = (SqmSortSpecification) order;
            int slot = projected.indexOf(sort.getSortExpression());
            if (slot < 0) {
                if (top.isDistinct()) {
                    return Optional.empty();
                }
                slot = projected.size();
                projected.add(sort.getSortExpression());
            }
            orders.add(new Sort(slot, sort));
        }

        var select = new SqmSelectClause(top.isDistinct(), cb);
        for (int slot = 0; slot < projected.size(); slot++) {
            if (!(projected.get(slot) instanceof SqmExpression<?> expression)) {
                return Optional.empty();
            }
            select.add(expression, column(slot));
        }
        select.add(cb.literal(1), PRESENT);
        spec.setSelectClause(select);

        offset.ifPresent(value -> top.offset(cb.literal(value)));
        if (maxRows != Integer.MAX_VALUE) {
            top.fetch(cb.literal(maxRows));
        }
        if (top.getOffset() == null && top.getFetch() == null) {
            top.orderBy(List.<Order>of());
        }
        // Keep the copied CTE registry, including Hibernate's internal keys for unnamed CTEs.
        var outer = new SqmQuerySpec<Tuple>(cb);
        outer.setSelectClause(new SqmSelectClause(false, cb));
        top.setQueryPart(outer);
        var source = new SqmSubQuery<>(top, flags.getQueryPart(), Tuple.class, cb);
        var oneRow = top.from(source);
        From<?, Tuple> rows;
        if (top.getCteStatements().isEmpty()) {
            var data = new SqmSubQuery<>(top, spec, Tuple.class, cb);
            var joined = oneRow.join(data, SqmJoinType.LEFT);
            joined.on(cb.conjunction());
            rows = joined;
        } else {
            // H2 inlines CTEs inside a derived table as lateral, which moves a LEFT join's filter to WHERE.
            var data = new SqmSelectStatement<>(spec, Tuple.class, Map.of(), SqmQuerySource.CRITERIA, cb);
            var renderer = HibernateSourceRenderer.INSTANCE;
            rows = renderer.join(oneRow, renderer.register(top, data), JoinKind.LEFT, ignored -> cb.conjunction());
        }

        var selected = new ArrayList<Selection<?>>(width + 1);
        for (int slot = 0; slot < width; slot++) {
            selected.add(rows.get(column(slot)).alias(aliases.get(slot)));
        }
        selected.add(rows.get(PRESENT));
        for (Selection<?> flag : items(flags.getSelection())) {
            selected.add(oneRow.get(flag.getAlias()));
        }
        top.multiselect(selected);
        top.orderBy(orders.stream()
                .<Order>map(sort -> sort.on(accessors, (SqmExpression<?>) rows.get(column(sort.slot()))))
                .toList());
        return Optional.of(top);
    }

    /** Scope declared root restrictions to the payload while the caller walks the whole SQL statement. */
    static QuerySpec payloadSpec(SqmSelectStatement<?> sqm, SelectStatement statement) {
        if (!(statement.getQueryPart() instanceof QuerySpec outer)) {
            return null;
        }
        if (sqm == null || !(sqm.getQueryPart() instanceof SqmQuerySpec<?> spec)) {
            return outer;
        }
        var roots = spec.getFromClause().getRoots();
        if (roots.size() != 1 || !(roots.get(0) instanceof SqmDerivedRoot<?> root)
                || root.getSqmJoins().size() != 1) {
            return outer;
        }
        var rows = root.getSqmJoins().get(0);
        Selection<?> projection = sqm.getSelection();
        if (!(rows instanceof SqmDerivedJoin<?> || rows instanceof SqmCteJoin<?>)
                || projection == null || items(projection).stream().noneMatch(item -> item instanceof SqmPath<?> path
                        && path.getLhs() == rows && PRESENT.equals(path.getNavigablePath().getLocalName()))) {
            return outer;
        }
        return outer.getFromClause().getRoots().stream().flatMap(group -> group.getTableGroupJoins().stream())
                .map(join -> join.getJoinedGroup())
                .filter(group -> rows.getNavigablePath().equals(group.getNavigablePath()))
                .findFirst().map(group -> payloadSpec(statement, group)).orElse(null);
    }

    private static QuerySpec payloadSpec(SelectStatement statement, TableGroup rows) {
        var table = rows.getPrimaryTableReference();
        if (table instanceof QueryPartTableReference derived && derived.getQueryPart() instanceof QuerySpec spec) {
            return spec;
        }
        if (rows instanceof CteTableGroup && table instanceof NamedTableReference named) {
            var cte = statement.getCteStatement(named.getTableExpression());
            if (cte != null && cte.getCteDefinition() instanceof SelectStatement select
                    && select.getQueryPart() instanceof QuerySpec spec) {
                return spec;
            }
        }
        return null;
    }

    private static String column(int slot) {
        return "mq_col_" + slot;
    }

    private static List<? extends Selection<?>> items(Selection<?> selection) {
        return selection.isCompoundSelection() ? selection.getCompoundSelectionItems() : List.of(selection);
    }

    private record Sort(int slot, SqmSortSpecification order) {
        Order on(Accessors accessors, SqmExpression<?> expression) {
            try {
                return accessors.sort().newInstance(expression, order.getSortDirection(),
                        accessors.nullPrecedence().invoke(order), order.isIgnoreCase());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot copy the Hibernate sort's null precedence", e);
            }
        }
    }

    private record Accessors(Method nullPrecedence, Constructor<SqmSortSpecification> sort) {}

    /** Looked up on first use, so {@link #payloadSpec}, which treat preflight calls, needs no sort accessor. */
    private static final class Sorting {
        private static final Optional<Accessors> ACCESSORS = accessors();

        // Hibernate 6.6 uses its own NullPrecedence enum. Hibernate 7.4 uses the JPA Nulls enum.
        private static Optional<Accessors> accessors() {
            try {
                Method nullPrecedence = SqmSortSpecification.class.getMethod("getNullPrecedence");
                return Optional.of(new Accessors(nullPrecedence, SqmSortSpecification.class.getConstructor(
                        SqmExpression.class, SortDirection.class, nullPrecedence.getReturnType(), boolean.class)));
            } catch (NoSuchMethodException | LinkageError moved) {
                return Optional.empty();
            }
        }
    }
}
