package com.rey.modelquery.hibernate;

import jakarta.persistence.EntityManager;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SessionImplementor;
import org.hibernate.persister.entity.AbstractEntityPersister;
import org.hibernate.sql.ast.tree.predicate.FilterPredicate;

/** Read the predicates of this persister, including inherited and XML mappings (D-428). */
final class HibernateDeleteRestrictions {
    private static final Map<SessionFactoryImplementor, Map<Class<?>, Map<String, String>>> MAPPINGS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private HibernateDeleteRestrictions() {}

    static Optional<Map<String, String>> read(SessionFactoryImplementor sf, Class<?> type) {
        var descriptor = sf.getMappingMetamodel().findEntityDescriptor(type);
        if (!(descriptor instanceof AbstractEntityPersister persister)) {
            return Optional.empty();
        }
        return Optional.of(MAPPINGS.computeIfAbsent(sf, ignored -> new ConcurrentHashMap<>())
                .computeIfAbsent(type, ignored -> mapping(sf, persister)));
    }

    static Map<String, String> filters(SessionFactoryImplementor sf, EntityManager em, Class<?> type) {
        String source = "enabled filter";
        // A shared EntityManager may point at a different session on the next call.
        try {
            var session = em.unwrap(SessionImplementor.class);
            var influencers = session.getLoadQueryInfluencers();
            if (!influencers.hasEnabledFilters()) {
                return Map.of();
            }
            source = "filter " + influencers.getEnabledFilterNames();
            if (!(sf.getMappingMetamodel().findEntityDescriptor(type) instanceof AbstractEntityPersister persister)) {
                return Map.of(source, "");
            }
            var fragments = new LinkedHashMap<String, String>();
            persister.applyFilterRestrictions(predicate -> {
                if (predicate instanceof FilterPredicate filters) {
                    for (var fragment : filters.getFragments()) {
                        String label = "filter " + fragment.getFilterName();
                        fragments.put(fragments.containsKey(label) ? label + " #" + fragments.size() : label,
                                fragment.getSqlFragment());
                    }
                } else {
                    fragments.put("filter " + influencers.getEnabledFilterNames(), "");
                }
            }, null, false, influencers.getEnabledFilters(), false, null);
            return fragments;
        } catch (RuntimeException | LinkageError unreadable) {
            return Map.of(source, "");
        }
    }

    private static Map<String, String> mapping(SessionFactoryImplementor sf, AbstractEntityPersister persister) {
        var fragments = new LinkedHashMap<String, String>();
        String source = "restriction";
        try {
            if (persister.hasWhereRestrictions()) {
                // No table group is needed for the unqualified SQL fragment. Missing text stays unsafe.
                fragments.put(source, "");
                HibernateMutations.line(sf).ifPresent(line -> persister.applyWhereRestrictions(
                        predicate -> fragments.put("restriction", line.restriction(predicate)), null, false, null));
            }
            source = "discriminator formula";
            if (persister.needsDiscriminator()) {
                String formula = persister.getDiscriminatorFormulaTemplate();
                if (formula != null) {
                    fragments.put(source, formula);
                }
            }
            source = "id read";
            var id = persister.getIdentifierMapping();
            int count = id.forEachSelectable((index, selectable) -> {
                String read = selectable.getCustomReadExpression();
                if (read != null || selectable.isFormula()) {
                    fragments.put("id read " + index, read == null ? selectable.getSelectionExpression() : read);
                }
            });
            if (count == 0 || count != id.getJdbcTypeCount()) {
                fragments.put(source, "");
            }
        } catch (RuntimeException | LinkageError unreadable) {
            fragments.put(source, "");
        }
        return Collections.unmodifiableMap(fragments);
    }
}
