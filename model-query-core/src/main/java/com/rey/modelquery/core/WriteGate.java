package com.rey.modelquery.core;

import com.rey.modelquery.annotations.Incubating;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** The decision for each mapping fact and write form, independent of provider and database (R-WRT-54). */
@EngineFacing
@Incubating
public final class WriteGate {

    /** The operation being checked, independent of chunking and returning (R-WRT-54). */
    public enum Form {
        UPDATE, DELETE, UPDATE_ENTITIES, DELETE_ENTITIES, VALUES, SELECT, DO_UPDATE, DO_NOTHING, PERSIST
    }

    enum Decision {
        RUN, REFUSE, DOCUMENTED
    }

    private static final Map<WriteTrait.Kind, Map<Form, Decision>> RULES = Map.of(
            WriteTrait.Kind.ABSTRACT, Map.of(
                    Form.UPDATE, Decision.RUN,
                    Form.DELETE, Decision.RUN,
                    Form.UPDATE_ENTITIES, Decision.RUN,
                    Form.DELETE_ENTITIES, Decision.RUN,
                    Form.VALUES, Decision.DOCUMENTED,
                    Form.SELECT, Decision.DOCUMENTED,
                    Form.DO_UPDATE, Decision.DOCUMENTED,
                    Form.DO_NOTHING, Decision.DOCUMENTED,
                    Form.PERSIST, Decision.REFUSE),
            WriteTrait.Kind.UNREADABLE_ROW, Map.of(
                    Form.UPDATE, Decision.RUN,
                    Form.DELETE, Decision.RUN,
                    Form.UPDATE_ENTITIES, Decision.RUN,
                    Form.DELETE_ENTITIES, Decision.RUN,
                    Form.VALUES, Decision.REFUSE,
                    Form.SELECT, Decision.REFUSE,
                    Form.DO_UPDATE, Decision.REFUSE,
                    Form.DO_NOTHING, Decision.REFUSE,
                    Form.PERSIST, Decision.REFUSE),
            WriteTrait.Kind.MULTIPLE_TABLES, Map.of(
                    Form.UPDATE, Decision.RUN,
                    Form.DELETE, Decision.RUN,
                    Form.UPDATE_ENTITIES, Decision.RUN,
                    Form.DELETE_ENTITIES, Decision.RUN,
                    Form.VALUES, Decision.REFUSE,
                    Form.SELECT, Decision.REFUSE,
                    Form.DO_UPDATE, Decision.REFUSE,
                    Form.DO_NOTHING, Decision.REFUSE,
                    Form.PERSIST, Decision.RUN),
            WriteTrait.Kind.INSERT_LOSES_COLUMN, Map.of(
                    Form.UPDATE, Decision.RUN,
                    Form.DELETE, Decision.RUN,
                    Form.UPDATE_ENTITIES, Decision.RUN,
                    Form.DELETE_ENTITIES, Decision.RUN,
                    Form.VALUES, Decision.REFUSE,
                    Form.SELECT, Decision.REFUSE,
                    Form.DO_UPDATE, Decision.REFUSE,
                    Form.DO_NOTHING, Decision.REFUSE,
                    Form.PERSIST, Decision.RUN),
            WriteTrait.Kind.CONFLICT_SKIPS_COLUMN, Map.of(
                    Form.UPDATE, Decision.RUN,
                    Form.DELETE, Decision.RUN,
                    Form.UPDATE_ENTITIES, Decision.RUN,
                    Form.DELETE_ENTITIES, Decision.RUN,
                    Form.VALUES, Decision.RUN,
                    Form.SELECT, Decision.RUN,
                    Form.DO_UPDATE, Decision.REFUSE,
                    Form.DO_NOTHING, Decision.RUN,
                    Form.PERSIST, Decision.RUN));

    private WriteGate() {}

    static Decision decision(WriteTrait.Kind kind, Form form) {
        return RULES.getOrDefault(kind, Map.of()).get(form);
    }

    /** Checks every listed decision before the first flush or statement, skipping gaps (R-WRT-54, R-ERR-07). */
    public static void check(Class<?> entity, Form form, List<WriteTrait> traits) {
        check(entity, form, traits, kind -> decision(kind, form));
    }

    static void check(Class<?> entity, Form form, List<WriteTrait> traits,
            Function<WriteTrait.Kind, Decision> decisions) {
        WriteTrait refused = null;
        boolean isAbstract = false;
        for (WriteTrait trait : traits) {
            Decision decision = decisions.apply(trait.kind());
            isAbstract |= decision != null && (trait.kind() == WriteTrait.Kind.ABSTRACT
                    || trait.kind() == WriteTrait.Kind.UNREADABLE_ROW);
            if (refused == null && decision == Decision.REFUSE) {
                refused = trait;
            }
        }
        // An abstract root cannot be persisted either, so no advice for another fact fits it, whatever refused.
        if (refused != null && isAbstract) {
            String fix = form == Form.DO_UPDATE
                    ? "Update the concrete subclass. If no row changed, insert it or use persist(...)"
                    : "Insert a concrete subclass written through one table, or use persist(...) "
                            + "on the concrete subclass";
            throw new ModelQueryDefinitionException(MqCode.MQ1805, entity.getSimpleName()
                    + ": the target is abstract. The mapping cannot create an instance of it. " + fix);
        }
        if (refused != null) {
            String target = entity.getSimpleName();
            if (refused.kind() == WriteTrait.Kind.CONFLICT_SKIPS_COLUMN) {
                throw new ModelQueryDefinitionException(MqCode.MQ1804, target + "." + refused.path()
                        + ": doUpdate(...) silently skips columns missing from the insert. Add the missing columns "
                        + "to the insert with the values a new row should store (this changes what a new row stores), "
                        + "or update the row first and insert it if no row changed");
            }
            if (refused.kind() == WriteTrait.Kind.INSERT_LOSES_COLUMN) {
                throw new ModelQueryDefinitionException(MqCode.MQ1805, target + "." + refused.path()
                        + ": the insert writes only the id and loses the other values. Insert the concrete leaf "
                        + "if that is the intended type, or use persist(...)");
            }
            throw new ModelQueryDefinitionException(MqCode.MQ1805, target
                    + ": the root is mapped with " + refused.detail() + " and written through several tables. "
                    + "A bulk insert can report success while losing named values. To store the row, use persist(...)");
        }
    }
}
