package com.rey.modelquery.tck.col;

import static org.assertj.core.api.Assertions.assertThat;

import com.rey.modelquery.core.BuiltQuery;
import com.rey.modelquery.core.ModelQuery;
import com.rey.modelquery.core.Phase;
import com.rey.modelquery.core.RenderOptions;
import com.rey.modelquery.core.TreatRenderer;
import com.rey.modelquery.hibernate.HibernateProviderSupport;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.metamodel.PluralAttribute;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * The joins of a root-id count beside those of the statement {@code list} runs (R-EXE-05, D-407). The count is built
 * apart from it, and may omit only a {@code LEFT} to-one join, which changes no row.
 */
public final class CountJoins {

    private CountJoins() {}

    /** Asserts that both statements of {@code query} make the same row-changing joins, path by path, by type. */
    public static void assertAsListed(EntityManagerFactory factory, ModelQuery<?, ?, ?> query) {
        // Hibernate's own renderer lists the treated branches, and the counting one refuses no treat.
        var provider = new HibernateProviderSupport();
        var renderer = provider.treats(factory).orElseThrow();
        var options = RenderOptions.portable().withTreatRenderer(new TreatTestSupport.CountingRenderer())
                .withEntityJoinRenderer(provider.entityJoins().orElseThrow()).withMetamodel(factory.getMetamodel());
        var cb = factory.getCriteriaBuilder();
        List<String> listed = rowChanging(query, query.buildQuery(cb, Phase.MODEL, options), renderer);
        assertThat(rowChanging(query, query.buildRootIdCount(cb, options), renderer))
                .as("row-changing joins of the count").containsExactlyInAnyOrderElementsOf(listed);
    }

    private static List<String> rowChanging(ModelQuery<?, ?, ?> query, BuiltQuery<?> built, TreatRenderer renderer) {
        var joins = new ArrayList<String>();
        Set<From<?, ?>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        // Hibernate 7 doesn't list an entity join among its root's joins.
        query.entityJoins().forEach(join -> rowChanging(join.root().resolve(built.joins()),
                join.kind() + " " + join.name(), renderer, seen, joins));
        built.query().getRoots().forEach(root -> rowChanging(root, "", renderer, seen, joins));
        return joins;
    }

    private static void rowChanging(From<?, ?> from, String path, TreatRenderer renderer, Set<From<?, ?>> seen,
            List<String> into) {
        if (!seen.add(from)) {
            return;
        }
        for (Join<?, ?> join : from.getJoins()) {
            if (seen.contains(join)) {
                continue;
            }
            String below = path + "/" + join.getJoinType() + " " + join.getAttribute().getName();
            if (join.getJoinType() != JoinType.LEFT || join.getAttribute() instanceof PluralAttribute<?, ?, ?>) {
                into.add(below);
            }
            rowChanging(join, below, renderer, seen, into);
        }
        renderer.treatedBranches(from).forEach(branch -> rowChanging(branch,
                path + " as " + branch.getJavaType().getSimpleName(), renderer, seen, into));
    }
}
