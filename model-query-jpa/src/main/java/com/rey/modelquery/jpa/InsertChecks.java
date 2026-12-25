package com.rey.modelquery.jpa;

import com.rey.modelquery.core.ModelQueryDefinitionException;
import com.rey.modelquery.core.ModelQueryExecutionException;
import com.rey.modelquery.core.MqCode;
import com.rey.modelquery.jpa.spi.IdGeneration;
import com.rey.modelquery.jpa.spi.InsertSupport;
import com.rey.modelquery.jpa.spi.InsertTarget;
import jakarta.persistence.EntityManagerFactory;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The checks of a bulk insert against what the provider reports of its root: the generator allowlist of api/14
 * R-WRT-26, the mappings no bulk insert writes, the id the model names, and a conflict clause's key, action and
 * {@code where}. Run on the definition's first execution, before any statement (D-61, D-116, D-117).
 */
final class InsertChecks {

    private static final String ALLOW_WHERE = "ModelQueryConfig.conflictUpdateWhereOnAssignedColumns(true) "
            + "(modelquery.bulk-write.conflict-update-where-on-assigned-columns) where the database reads the stored "
            + "row";

    private InsertChecks() {
    }

    /**
     * Checks an insert of {@code insert}, an insert-select when {@code select}, against {@code target}, given whether
     * the insert {@code writesId}.
     *
     * @throws ModelQueryDefinitionException {@code MQ1805} for a mapping the target reports unsupported or a
     *     generator outside the form's allowlist; {@code MQ1802} for an id the model names against its generator
     */
    static void checkTarget(Object insert, InsertTarget target, boolean select, boolean writesId) {
        if (!target.unsupportedMappings().isEmpty()) {
            throw new ModelQueryDefinitionException(MqCode.MQ1805, insert + ": the root is mapped with "
                    + String.join(", ", target.unsupportedMappings()) + ", which a bulk insert cannot write; "
                    + "persist(...) writes one row through JPA");
        }
        String refused = refusal(target.id(), select);
        if (refused != null) {
            throw new ModelQueryDefinitionException(MqCode.MQ1805, insert + ": the root's id has " + refused);
        }
        boolean assigned = target.id() instanceof IdGeneration.Assigned;
        if (assigned && !writesId) {
            throw new ModelQueryDefinitionException(MqCode.MQ1802, insert + ": the root's id has no generator, and "
                    + "the insert does not write it; name it in the model with @PrimaryKey"
                    + (select ? " and map it from the source" : ""));
        }
        checkIdNotGenerated(insert, target, writesId);
    }

    /**
     * Checks that {@code insert}, an insert or a {@code persist}, does not write an id that {@code target}'s generator
     * generates.
     *
     * @throws ModelQueryDefinitionException {@code MQ1802} for an id the model names against its generator
     */
    static void checkIdNotGenerated(Object insert, InsertTarget target, boolean writesId) {
        if (writesId && !(target.id() instanceof IdGeneration.Assigned)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1802, insert + ": writes the root's id, which "
                    + describe(target.id()) + " generates; leave it out of the model, since an explicit value would "
                    + "not advance the generator and a later generated key could collide");
        }
    }

    /**
     * Checks an insert's conflict clause, detected on {@code keys}, against the {@code uniqueKeys} the mapping
     * declares and whether the provider renders the clause's action (R-WRT-34, R-WRT-52). {@code mappingDeclares} is
     * false where an arbiter predicate or an {@code onConstraint(name)} supplies the conflict target: a partial unique
     * index only a migration declares is no mapping unique key, so {@code keys} is not checked against them there.
     *
     * @throws ModelQueryDefinitionException {@code MQ1804} for keys that are not exactly one declared unique key, or a
     *     {@code doNothing()} the provider does not render
     */
    static void checkConflict(Object insert, List<String> keys, List<Set<String>> uniqueKeys, boolean rendered,
            boolean mappingDeclares) {
        if (mappingDeclares && !uniqueKeys.contains(Set.copyOf(keys))) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, insert + ": onConflict" + keys + " names no "
                    + "unique key of the mapping, which declares " + uniqueKeys + "; declare it with @Id, "
                    + "@NaturalId, @Column(unique = true), @JoinColumn(unique = true) or @Table(uniqueConstraints), "
                    + "since a unique index only a migration or orm.xml declares is not seen");
        }
        if (!rendered) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, insert + ": the persistence provider does not "
                    + "render doNothing() for this database and would write a plain insert, which fails on the first "
                    + "conflicting row; use doUpdate(...), or a provider version that renders it");
        }
    }

    /**
     * Checks an insert's {@code onConstraint(name)} against what the vendor takes (R-WRT-52).
     *
     * @throws ModelQueryDefinitionException {@code MQ1804} where the profile's {@code conflictOnConstraint()} is false
     */
    static void checkConstraint(Object insert, String name, boolean honoured) {
        if (!honoured) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, insert + ": this database takes no "
                    + "onConstraint(\"" + name + "\"): VendorProfile#conflictOnConstraint() is false for it, so the "
                    + "conflict could not be detected on the named constraint or index");
        }
    }

    /**
     * Checks an insert's arbiter predicate against what the vendor takes (R-WRT-52).
     *
     * @throws ModelQueryDefinitionException {@code MQ1804} where the profile's {@code conflictArbiterPredicate()} is
     *     false
     */
    static void checkArbiter(Object insert, boolean honoured) {
        if (!honoured) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, insert + ": this database takes no arbiter "
                    + "predicate on a conflict target: VendorProfile#conflictArbiterPredicate() is false for it, so "
                    + "onConflict(...).where(...) could not be detected on a partial unique index");
        }
    }

    /**
     * Checks an insert's conflict clause on {@code keys} given whether the vendor honours the named key or the insert
     * accepts any unique key (R-WRT-36).
     *
     * @throws ModelQueryDefinitionException {@code MQ1804} for a vendor that detects a conflict on any unique key
     *     without {@code anyUniqueKey()}
     */
    static void checkConflictTarget(Object insert, List<String> keys, boolean keyHonoured) {
        if (!keyHonoured) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, insert + ": this database detects a conflict on "
                    + "any unique key, not only " + keys + ", so a row could skip or update a row it matches on "
                    + "another key; anyUniqueKey() accepts that and the vendor's count");
        }
    }

    /**
     * Checks a conflict update whose {@code where} reads columns the update also assigns, given whether the executor's
     * configuration {@code allows} two or more and whether the vendor's {@code where} {@code seesEarlierAssignments}
     * (R-WRT-34, D-117).
     *
     * @param assigned the columns each such assignment writes, by the name it assigns; several for a whole embeddable
     *     or a to-one whose foreign key has several, each by its path, or by its own name where no path reaches it
     * @throws ModelQueryDefinitionException {@code MQ1804} for two or more such columns unless allowed, and where the
     *     vendor's {@code where} reads the values earlier assignments wrote even then
     */
    static void checkConflictWhere(Object insert, Map<String, List<String>> assigned, boolean allows,
            boolean seesEarlierAssignments) {
        List<String> columns = assigned.values().stream().flatMap(List::stream).toList();
        if (columns.size() < 2 || allows && !seesEarlierAssignments) {
            return;
        }
        if (assigned.size() == 1) {
            String name = assigned.keySet().iterator().next();
            // A foreign key column that no path reaches cannot be assigned by itself
            boolean split = columns.stream().allMatch(column -> column.startsWith(name + "."));
            throw new ModelQueryDefinitionException(MqCode.MQ1804, insert + ": the doUpdate(...) assigns " + name
                    + " as a whole, which writes several columns, " + columns + ", and its where reads " + name
                    + " or part of it; " + (allows ? "this database" : "some databases") + " would filter on the "
                    + "values already written to the earlier columns. " + (split ? "Assign those columns one by one "
                    + "and filter on at most one of them, or filter" : "Filter") + " on another column"
                    + (allows ? "" : ", or set " + ALLOW_WHERE));
        }
        if (!allows) {
            throw new ModelQueryDefinitionException(MqCode.MQ1804, insert + ": the doUpdate(...) where reads "
                    + columns + ", which the update also assigns; on some databases it would filter on the values "
                    + "the earlier assignments wrote. Filter on at most one of them, or set " + ALLOW_WHERE);
        }
        throw new ModelQueryDefinitionException(MqCode.MQ1804, insert + ": the doUpdate(...) where reads "
                + columns + ", which the update also assigns, and this database evaluates it per assignment, "
                + "after the earlier assignments, so it would filter on the values they wrote; filter on at most "
                + "one of them");
    }

    /**
     * Checks that {@code id}'s keys are drawn before the statement, so {@code insertReturningKeys} can return them
     * (R-WRT-33).
     *
     * @throws ModelQueryDefinitionException {@code MQ1807} for an {@code IDENTITY} or assigned id
     */
    static void checkKeysGenerated(Object insert, IdGeneration id) {
        if (id instanceof IdGeneration.Identity) {
            throw new ModelQueryDefinitionException(MqCode.MQ1807, insert + ": insertReturningKeys(...) on an "
                    + "IDENTITY id, whose keys only the database knows after each row; persist(...) returns one "
                    + "row's key, and insert(...) writes the rows");
        }
        if (id instanceof IdGeneration.Assigned) {
            throw new ModelQueryDefinitionException(MqCode.MQ1807, insert + ": insertReturningKeys(...) on an "
                    + "assigned id, so the keys are the rows' own ids; read them from the rows and use insert(...)");
        }
    }

    /**
     * Checks that {@code support} renders {@code computed}, an insert-values' {@code setExpression} attributes, on
     * {@code emf}: an implementation whose {@code computedValuesRendered} is false would refuse them when the
     * statement is built, after the flush, so the refusal comes here instead, before any statement (R-WRT-53,
     * R-VND-14, D-132).
     *
     * @throws ModelQueryDefinitionException {@code MQ1613} when {@code computed} is not empty and {@code support}'s
     *     {@code computedValuesRendered(emf)} is false
     */
    static void checkComputedRendered(Object insert, Collection<String> computed, InsertSupport support,
            EntityManagerFactory emf) {
        if (!computed.isEmpty() && !support.computedValuesRendered(emf)) {
            throw new ModelQueryDefinitionException(MqCode.MQ1613, insert + ": setExpression(...) on " + computed
                    + ", which this provider's InsertSupport (" + support.getClass().getName() + ") cannot render in "
                    + "an insert's VALUES: InsertSupport#computedValuesRendered is false for it");
        }
    }

    /**
     * Checks that {@code support} renders an insert's conflict arbiter predicate, given what its
     * {@code arbiterRendered} answered, before the flush and any statement (R-WRT-52, INV-5, D-132).
     *
     * @throws ModelQueryExecutionException {@code MQ4011} when {@code rendered} is false
     */
    static void checkArbiterRendered(Object insert, boolean rendered, InsertSupport support) {
        if (!rendered) {
            throw new ModelQueryExecutionException(MqCode.MQ4011, insert + ": this provider's InsertSupport ("
                    + support.getClass().getName() + ") renders no arbiter predicate on a conflict target "
                    + "(InsertSupport#arbiterRendered), so onConflict(...).where(...) is refused (R-WRT-52)");
        }
    }

    /**
     * Whether an insert-values draws {@code id}'s keys from the generator before its statement and writes them as
     * values: for a sequence, a table or a UUID generator (R-WRT-26).
     */
    static boolean drawsKeys(IdGeneration id) {
        return id instanceof IdGeneration.Sequence || id instanceof IdGeneration.Table
                || id instanceof IdGeneration.Uuid;
    }

    /** Why the form refuses {@code id}, or {@code null} when it takes it (R-WRT-26). */
    private static String refusal(IdGeneration id, boolean select) {
        if (id instanceof IdGeneration.Other) {
            return describe(id) + ", which no bulk insert supports";
        }
        if (!select || id instanceof IdGeneration.Assigned || id instanceof IdGeneration.Identity) {
            return null;
        }
        if (id instanceof IdGeneration.Sequence sequence) {
            return sequence.physical() && sequence.increment() == 1 ? null : describe(id) + ", whose keys an "
                    + "insert-select cannot write in one statement; only a database sequence with increment 1 renders "
                    + "inline";
        }
        return describe(id) + ", which an insert-select cannot draw from";
    }

    private static String describe(IdGeneration id) {
        if (id instanceof IdGeneration.Assigned) {
            return "no generator";
        } else if (id instanceof IdGeneration.Identity) {
            return "an IDENTITY column";
        } else if (id instanceof IdGeneration.Sequence sequence) {
            return (sequence.physical() ? "a sequence" : "a table-backed sequence") + " with increment "
                    + sequence.increment();
        } else if (id instanceof IdGeneration.Table) {
            return "a table generator";
        } else if (id instanceof IdGeneration.Uuid) {
            return "a UUID generator";
        }
        return "the generator " + ((IdGeneration.Other) id).generatorClass();
    }
}
